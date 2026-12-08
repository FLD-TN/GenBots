package com.dex.genbots.net;

import com.dex.genbots.GenBotsApi;
import com.dex.genbots.GenBotsPlugin;
import com.dex.genbots.bot.Bot;
import com.dex.gencore.config.Cfg;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

/**
 * Lobby count (owner 08/12, B132): the Velocity part of LeDatClone adds only the "clone" count of each backend to
 * the server-list ping and Bungee PlayerCount; real players are counted by the proxy itself. GenBots bots never pass
 * through the proxy, so they were left out. This writes GenPvP's backend heartbeat (and roster) to Redis in
 * LeDatClone's own v2 format, with the bots as the clone count. LeDatClone-Backend on this server must not write the
 * same key (its {@code redis.enabled: false}), else the two overwrite each other every 2 s.
 * <p>
 * The Redis address is read from LeDatClone-Backend/config/network.yml unless {@code lobby-count.redis-uri} is set;
 * it is never logged or shown.
 */
public final class LobbyCount {

    private static final String BACKEND = "ledatclone:v2:backend:";
    private static final String ROSTER = "ledatclone:v2:roster:";

    private final GenBotsPlugin plugin;
    private final String instance = UUID.randomUUID().toString();
    private boolean enabled;
    private String uriSetting = "";
    private String serverIdSetting = "";
    private int interval = 2;
    private int ttl = 15;
    private boolean roster = true;
    private boolean ignoreLdc;

    private BukkitTask task;
    private volatile boolean busy;
    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private String connectedTo = "";

    private volatile String state = "tắt";
    private volatile String lastError = "";
    private volatile long sent;
    private volatile long failed;
    private volatile long lastSentAt;
    private volatile int lastReal;
    private volatile int lastBots;
    private volatile int lastGhosts;
    private volatile String serverId = "";

    public LobbyCount(GenBotsPlugin plugin) {
        this.plugin = plugin;
    }

    public void load(Cfg c) {
        enabled = c.bool("lobby-count.enabled", true);
        uriSetting = c.str("lobby-count.redis-uri", "");
        serverIdSetting = c.str("lobby-count.server-id", "");
        interval = Math.max(1, c.integer("lobby-count.interval-seconds", 2));
        ttl = Math.max(interval * 3, c.integer("lobby-count.ttl-seconds", 15));
        roster = c.bool("lobby-count.roster", true);
        ignoreLdc = c.bool("lobby-count.ignore-ledatclone-redis", false);
        if (task != null) task.cancel();
        task = null;
        if (!enabled) {
            state = "tắt (lobby-count.enabled: false)";
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> clear(true));
            return;
        }
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40L, interval * 20L);
    }

    /** On disable: the keys go at once, so the lobby drops the bots now, not after the TTL. */
    public void stop() {
        if (task != null) task.cancel();
        task = null;
        clear(true);
    }

    // ---- each tick ------------------------------------------------------------------------------------------------

    private record Snap(int real, List<Bot> bots) {
    }

    private void tick() {
        if (busy) return;
        Target t = target();
        if (t == null) return;
        int real = 0;
        for (Player p : Bukkit.getOnlinePlayers()) if (!GenBotsApi.isBot(p)) real++;
        List<Bot> bots = new ArrayList<>();
        for (Bot b : plugin.manager().bots()) if (b.body().placed()) bots.add(b);
        List<Ghosts.Ghost> ghosts = plugin.ghosts() == null ? List.of() : plugin.ghosts().list();
        Snap s = new Snap(real, bots);
        List<String[]> names = new ArrayList<>();
        if (roster) {
            for (Bot b : bots) names.add(new String[] {b.uuid().toString(), b.name()});
            for (Ghosts.Ghost g : ghosts) names.add(new String[] {g.uuid().toString(), g.name()});
        }
        int fake = bots.size() + ghosts.size();
        lastGhosts = ghosts.size();
        busy = true;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                publish(t, s.real(), fake, names);
            } finally {
                busy = false;
            }
        });
    }

    private record Target(String uri, String server) {
    }

    /** Where to write, or null (with the reason in {@link #state}). */
    private Target target() {
        File net = new File(plugin.getDataFolder().getParentFile(), "LeDatClone-Backend/config/network.yml");
        YamlConfiguration y = net.exists() ? YamlConfiguration.loadConfiguration(net) : null;
        if (y != null && y.getBoolean("redis.enabled", false) && !ignoreLdc
                && Bukkit.getPluginManager().isPluginEnabled("LeDatClone-Backend")) {
            state = "chờ: LeDatClone-Backend đang tự ghi Redis (đặt redis.enabled: false trong network.yml rồi restart)";
            return null;
        }
        String uri = uriSetting.isBlank() && y != null ? y.getString("redis.uri", "") : uriSetting;
        if (uri == null || uri.isBlank()) {
            state = "lỗi: không có địa chỉ Redis (LeDatClone-Backend/config/network.yml hoặc lobby-count.redis-uri)";
            return null;
        }
        String id = serverIdSetting.isBlank() && y != null ? y.getString("redis.server-id", "") : serverIdSetting;
        if (id == null || id.isBlank()) id = "genpvp";
        serverId = normId(id);
        return new Target(uri.trim(), serverId);
    }

    private synchronized void publish(Target t, int real, int bots, List<String[]> names) {
        long now = System.currentTimeMillis();
        long expires = now + ttl * 1000L;
        String hb = "2|" + t.server() + "|" + instance + "|" + real + "|" + bots + "|" + (real + bots) + "|" + bots + "|1|"
                + b64("DISPLAY_ONLY") + "|1|" + now + "|" + expires;
        try {
            connect(t.uri());
            call("PSETEX", BACKEND + t.server(), String.valueOf(ttl * 1000L), hb);
            if (roster) {
                StringBuilder sb = new StringBuilder(64 + names.size() * 64);
                sb.append(2).append('|').append(t.server()).append('|').append(instance).append('|').append(now).append('|')
                        .append(expires).append('\n');
                for (String[] n : names) {
                    int ping = 25 + Math.floorMod(n[0].hashCode(), 60);
                    sb.append(n[0]).append('|').append(b64(n[1])).append('|').append(ping).append('|').append(b64(""))
                            .append('\n');
                }
                call("PSETEX", ROSTER + t.server(), String.valueOf(ttl * 1000L), sb.toString());
            }
            sent++;
            lastSentAt = now;
            lastReal = real;
            lastBots = bots;
            lastError = "";
            state = "đang gửi";
        } catch (IOException | RuntimeException e) {
            failed++;
            lastError = safe(e);
            state = "lỗi kết nối Redis";
            close();
        }
    }

    /** Deletes this server's keys (only when they are ours). */
    private synchronized void clear(boolean quiet) {
        if (socket == null || serverId.isBlank()) {
            close();
            return;
        }
        try {
            String script = "local v=redis.call('get',KEYS[1]); if v and string.find(v,ARGV[1],1,true) then "
                    + "redis.call('del',KEYS[1]); redis.call('del',KEYS[2]); return 1 end; return 0";
            call("EVAL", script, "2", BACKEND + serverId, ROSTER + serverId, "|" + instance + "|");
        } catch (IOException | RuntimeException e) {
            if (!quiet) lastError = safe(e);
        }
        close();
    }

    // ---- a tiny Redis client (RESP) -------------------------------------------------------------------------------

    private void connect(String uri) throws IOException {
        if (socket != null && socket.isConnected() && !socket.isClosed() && connectedTo.equals(uri)) return;
        close();
        URI u;
        try {
            u = URI.create(uri);
        } catch (IllegalArgumentException e) {
            throw new IOException("địa chỉ Redis sai dạng");
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("redis")) throw new IOException("chỉ hỗ trợ redis:// (đang là " + scheme + "://)");
        Socket s = new Socket();
        s.connect(new InetSocketAddress(u.getHost(), u.getPort() > 0 ? u.getPort() : 6379), 4000);
        s.setSoTimeout(4000);
        s.setKeepAlive(true);
        socket = s;
        in = new BufferedInputStream(s.getInputStream());
        out = s.getOutputStream();
        String info = u.getRawUserInfo();
        if (info != null && !info.isEmpty()) {
            int c = info.indexOf(':');
            String user = c < 0 ? "" : decode(info.substring(0, c));
            String pass = decode(c < 0 ? info : info.substring(c + 1));
            if (user.isEmpty() || user.equals("default")) call("AUTH", pass);
            else call("AUTH", user, pass);
        }
        String path = u.getPath() == null ? "" : u.getPath().replace("/", "");
        if (!path.isEmpty() && !path.equals("0")) call("SELECT", path);
        connectedTo = uri;
    }

    private Object call(String... args) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append('*').append(args.length).append("\r\n");
        byte[][] parts = new byte[args.length][];
        for (int i = 0; i < args.length; i++) parts[i] = args[i].getBytes(StandardCharsets.UTF_8);
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        for (byte[] p : parts) {
            out.write(("$" + p.length + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(p);
            out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        }
        out.flush();
        return reply();
    }

    private Object reply() throws IOException {
        int type = in.read();
        if (type < 0) throw new IOException("Redis đóng kết nối");
        String line = readLine();
        switch (type) {
            case '+', ':' -> {
                return line;
            }
            case '-' -> throw new IOException("Redis: " + (line.length() > 60 ? line.substring(0, 60) : line));
            case '$' -> {
                int n = Integer.parseInt(line);
                if (n < 0) return null;
                byte[] b = in.readNBytes(n + 2);
                return new String(b, 0, n, StandardCharsets.UTF_8);
            }
            case '*' -> {
                int n = Integer.parseInt(line);
                for (int i = 0; i < n; i++) reply();
                return null;
            }
            default -> throw new IOException("Redis trả về lạ");
        }
    }

    private String readLine() throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\r') {
                in.read();
                break;
            }
            sb.append((char) c);
        }
        return sb.toString();
    }

    private void close() {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
            // closing anyway
        }
        socket = null;
        in = null;
        out = null;
        connectedTo = "";
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    private static String b64(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String s) {
        return java.net.URLDecoder.decode(s, StandardCharsets.UTF_8);
    }

    private static String normId(String s) {
        String n = s.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", "-");
        return n.isEmpty() ? "genpvp" : n;
    }

    /** An error text without the address (it holds the password). */
    private static String safe(Throwable e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        m = m.replaceAll("redis://\\S+", "redis://***");
        return m.length() > 120 ? m.substring(0, 120) : m;
    }

    /** For {@code /gb lobby}. */
    public List<String> status() {
        List<String> o = new ArrayList<>();
        o.add("&7Đếm số sảnh (Redis): &f" + state);
        o.add("&7Mã máy chủ: &f" + (serverId.isBlank() ? "-" : serverId) + " &8- &7gửi danh sách tên: &f" + (roster ? "có" : "không"));
        o.add("&7Lần gửi cuối: người thật &f" + lastReal + " &7+ BOT &f" + (lastBots - lastGhosts) + " &7+ ảo &f" + lastGhosts + " &8- &7"
                + (lastSentAt == 0 ? "chưa gửi" : ((System.currentTimeMillis() - lastSentAt) / 1000) + " giây trước"));
        o.add("&7Đã gửi: &a" + sent + " &8- &7lỗi: &c" + failed + (lastError.isBlank() ? "" : " &8- &c" + lastError));
        return o;
    }
}

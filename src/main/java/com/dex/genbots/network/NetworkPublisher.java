package com.dex.genbots.network;

import com.dex.genbots.GenBotsApi;
import com.dex.genbots.GenBotsPlugin;
import com.dex.genbots.bot.Bot;
import com.dex.gencore.config.Cfg;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import javax.net.ssl.SSLSocketFactory;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

/**
 * Puts the bots into the network's player count: every few seconds it writes the heartbeat (and the name list) the
 * proxy side of LeDatClone reads from Redis ({@code ledatclone:v2:backend:<server>}, {@code ledatclone:v2:roster:<server>},
 * format 2, unsigned, with a time to live), so the proxy adds the bots to its count. The plain Redis protocol over a
 * socket: no library. Snapshots are taken on the main thread, written from one background thread.
 * Only one plugin per server may write these keys: LeDatClone-Backend must not run its Redis part on the same server.
 */
public final class NetworkPublisher {

    private static final String BACKEND = "ledatclone:v2:backend:";
    private static final String ROSTER = "ledatclone:v2:roster:";
    private static final String MODE = "REAL_PLAYER";

    private final GenBotsPlugin plugin;
    private final Logger log;
    private final String runtimeId = UUID.randomUUID().toString().replace("-", "");
    private ExecutorService io;
    private BukkitTask task;
    private boolean enabled;
    private String uri = "";
    private String serverId = "genpvp";
    private int intervalSeconds = 2;
    private int ttlSeconds = 15;
    private boolean roster = true;
    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private long failingSince;
    private long lastErrorLog;

    public NetworkPublisher(GenBotsPlugin plugin) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
    }

    public void load(Cfg c) {
        stop(false);
        enabled = c.bool("network.enabled", false);
        uri = c.str("network.redis-uri", "").trim();
        serverId = normalize(c.str("network.server-id", "genpvp"));
        intervalSeconds = Math.max(1, c.integer("network.interval-seconds", 2));
        ttlSeconds = Math.max(intervalSeconds * 3, c.integer("network.ttl-seconds", 15));
        roster = c.bool("network.publish-roster", true);
        if (!enabled) return;
        if (uri.isEmpty() || serverId.isEmpty()) {
            log.warning("network.enabled is true but network.redis-uri / network.server-id is empty: bots are not "
                    + "added to the network count");
            return;
        }
        if (Bukkit.getPluginManager().isPluginEnabled("LeDatClone")) {
            log.warning("LeDatClone is running here too: both write " + BACKEND + serverId + ", turn its Redis off");
        }
        io = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "GenBots-Network");
            t.setDaemon(true);
            return t;
        });
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::publish, 20L, intervalSeconds * 20L);
        log.info("Network count: publishing to Redis as server '" + serverId + "' every " + intervalSeconds + "s");
    }

    /** Main thread: what to write. */
    private void publish() {
        List<Bot> bots = plugin.manager().bots();
        List<String> lines = new ArrayList<>();
        int fake = 0;
        for (Bot b : bots) {
            if (!b.body().placed()) continue;
            fake++;
            if (roster) {
                lines.add(b.uuid() + "|" + b64(b.name()) + "|" + Math.max(0, Math.min(1000, b.body().ping())) + "|"
                        + b64("default"));
            }
        }
        int online = Bukkit.getOnlinePlayers().size();
        int real = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!GenBotsApi.isBot(p)) real++;
        }
        boolean on = plugin.state().enabled();
        int target = on ? plugin.state().count() : 0;
        long now = System.currentTimeMillis();
        long expires = now + ttlSeconds * 1000L;
        String heartbeat = "2|" + serverId + "|" + runtimeId + "|" + real + "|" + fake + "|" + online + "|" + target
                + "|" + (on ? "1" : "0") + "|" + b64(MODE) + "|1|" + now + "|" + expires;
        StringBuilder r = new StringBuilder("2|" + serverId + "|" + runtimeId + "|" + now + "|" + expires + "\n");
        for (String l : lines) r.append(l).append('\n');
        String rosterValue = r.toString();
        long ttlMs = ttlSeconds * 1000L;
        ExecutorService ex = io;
        if (ex == null) return;
        ex.execute(() -> {
            try {
                command("PSETEX", BACKEND + serverId, Long.toString(ttlMs), heartbeat);
                command("PSETEX", ROSTER + serverId, Long.toString(ttlMs), rosterValue);
                if (failingSince != 0) log.info("Network count: Redis is back");
                failingSince = 0;
            } catch (IOException e) {
                close();
                long t = System.currentTimeMillis();
                if (failingSince == 0) failingSince = t;
                if (t - lastErrorLog > 60_000L) {
                    lastErrorLog = t;
                    log.warning("Network count: Redis write failed (" + e.getMessage() + "), retrying");
                }
            }
        });
    }

    /** Stops writing; {@code clear}: takes the bots out of the network count now (plugin off). */
    public void stop(boolean clear) {
        if (task != null) {
            task.cancel();
            task = null;
        }
        ExecutorService ex = io;
        io = null;
        if (ex == null) return;
        String id = serverId;
        ex.execute(() -> {
            if (clear) {
                try {
                    command("DEL", BACKEND + id, ROSTER + id);
                } catch (IOException ignored) {
                    // the keys run out on their own after ttl-seconds
                }
            }
            close();
        });
        ex.shutdown();
        try {
            ex.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---- Redis protocol ------------------------------------------------------------------------------------------

    private void connect() throws IOException {
        if (socket != null && socket.isConnected() && !socket.isClosed()) return;
        URI u;
        try {
            u = URI.create(uri);
        } catch (IllegalArgumentException e) {
            throw new IOException("bad network.redis-uri");
        }
        String scheme = u.getScheme() == null ? "redis" : u.getScheme().toLowerCase(Locale.ROOT);
        int port = u.getPort() > 0 ? u.getPort() : 6379;
        Socket s = scheme.equals("rediss") ? SSLSocketFactory.getDefault().createSocket() : new Socket();
        s.connect(new InetSocketAddress(u.getHost(), port), 5000);
        s.setSoTimeout(5000);
        s.setKeepAlive(true);
        socket = s;
        in = new BufferedInputStream(s.getInputStream());
        out = s.getOutputStream();
        String info = u.getRawUserInfo();
        if (info != null && !info.isEmpty()) {
            int colon = info.indexOf(':');
            String user = colon < 0 ? "" : decode(info.substring(0, colon));
            String pass = decode(colon < 0 ? info : info.substring(colon + 1));
            if (user.isEmpty()) send("AUTH", pass);
            else send("AUTH", user, pass);
        }
        String path = u.getPath();
        if (path != null && path.length() > 1) {
            String db = path.substring(1);
            if (!db.equals("0")) send("SELECT", db);
        }
    }

    private void command(String... args) throws IOException {
        connect();
        send(args);
    }

    private void send(String... args) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append('*').append(args.length).append("\r\n");
        List<byte[]> parts = new ArrayList<>(args.length);
        for (String a : args) parts.add(a.getBytes(StandardCharsets.UTF_8));
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        buf.writeBytes(sb.toString().getBytes(StandardCharsets.US_ASCII));
        for (byte[] p : parts) {
            buf.writeBytes(("$" + p.length + "\r\n").getBytes(StandardCharsets.US_ASCII));
            buf.writeBytes(p);
            buf.writeBytes("\r\n".getBytes(StandardCharsets.US_ASCII));
        }
        out.write(buf.toByteArray());
        out.flush();
        String reply = line();
        if (reply.startsWith("-")) throw new IOException("Redis: " + reply.substring(1));
    }

    /** One reply line (simple string, error or integer: all this publisher gets back). */
    private String line() throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\r') {
                in.read();
                return sb.toString();
            }
            sb.append((char) c);
        }
        throw new IOException("connection closed");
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
    }

    private static String decode(String s) {
        return URLDecoder.decode(s, StandardCharsets.UTF_8);
    }

    private static String b64(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
    }

    /** Like LeDatClone: lower case, only a-z 0-9 _ - kept (others dropped), at most 96 characters. */
    private static String normalize(String s) {
        String t = s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        for (char ch : t.toCharArray()) {
            if (sb.length() >= 96) break;
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-') sb.append(ch);
        }
        return sb.toString();
    }
}

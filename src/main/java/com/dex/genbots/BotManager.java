package com.dex.genbots;

import com.dex.genbots.bot.Bot;
import com.dex.genbots.brain.Brain;
import com.dex.genbots.core.Body;
import com.dex.genbots.names.NamePool;
import com.dex.genbots.names.Skins;
import java.io.File;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachment;

/**
 * The bots online: joins and leaves them (one at a time, at random intervals, each with a random session length,
 * keeping the count set by {@code /gb setcount}), ticks their minds and bodies, respawns them after a death.
 */
public final class BotManager {

    private final GenBotsPlugin plugin;
    private final Map<UUID, Bot> bots = new LinkedHashMap<>();
    /** Names between pre-login and join (lower case); read by the async pre-login listener. */
    private final Set<String> pending = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> lastLeft = new HashMap<>();
    private final Map<UUID, Integer> basePing = new HashMap<>();
    private final Random r = new Random();
    private int ticks;
    private long nextJoin;
    private long nextLeave;

    BotManager(GenBotsPlugin plugin) {
        this.plugin = plugin;
    }

    public Bot bot(UUID id) {
        return bots.get(id);
    }

    public Bot bot(String name) {
        for (Bot b : bots.values()) if (b.name().equalsIgnoreCase(name)) return b;
        return null;
    }

    public List<Bot> bots() {
        return new ArrayList<>(bots.values());
    }

    public boolean pending(String name) {
        return pending.contains(name.toLowerCase(Locale.ROOT));
    }

    public int pendingCount() {
        return pending.size();
    }

    /** The number wanted now (count x the hour's share, 0 when off). */
    public int target() {
        BotState s = plugin.state();
        if (!s.enabled()) return 0;
        int t = (int) Math.round(s.count() * plugin.settings().hourFactor(LocalTime.now().getHour()));
        return Math.min(t, plugin.names().names().size());
    }

    // ---- tick ---------------------------------------------------------------------------------------------------

    void tick() {
        ticks++;
        plugin.pathfinder().tick();
        plugin.routes().tick(Bukkit::getPlayer);
        int now = Bukkit.getCurrentTick();
        for (Bot b : bots()) {
            try {
                if (!b.body().placed()) {
                    forget(b);
                    continue;
                }
                Player p = b.player();
                if (p.isDead()) {
                    if (b.respawnAt() < 0) b.respawnAt(now + plugin.settings().respawnDelayTicks.roll(r));
                    else if (now >= b.respawnAt()) {
                        b.respawnAt(-1);
                        b.body().respawn();
                    }
                }
                b.brain().tick();
                b.body().tick(b.input());
            } catch (Throwable t) {
                plugin.getLogger().log(Level.WARNING, "Bot " + b.name() + " failed a tick: removed", t);
                remove(b, false);
            }
        }
        if (ticks % 20 == 0) population();
        if (ticks % 1200 == 0) {
            for (Bot b : bots.values()) plugin.chat().idle(b);
        }
        if (ticks % 600 == 0) drift();
    }

    private void drift() {
        for (Bot b : bots.values()) {
            int base = basePing.getOrDefault(b.uuid(), b.body().ping());
            b.body().ping(Math.max(5, base + r.nextInt(21) - 10));
        }
    }

    private void population() {
        Settings cfg = plugin.settings();
        long now = System.currentTimeMillis();
        int target = target();
        int online = bots.size() + pending.size();
        for (Bot b : bots.values()) if (!b.leaving() && now > b.sessionEnd()) b.leaving(true);
        if (now >= nextLeave) {
            Bot leaver = null;
            for (Bot b : bots.values()) {
                if (b.leaving() && !b.departing() && canLeave(b, cfg)) {
                    leaver = b;
                    break;
                }
            }
            if (leaver == null && online > target) {
                for (Bot b : bots.values()) {
                    if (!b.departing() && canLeave(b, cfg) && (leaver == null || b.joinedAt() < leaver.joinedAt())) leaver = b;
                }
            }
            if (leaver != null) {
                depart(leaver);
                long gap = cfg.leaveInterval.roll(r) * 1000L;
                nextLeave = now + (plugin.state().enabled() ? gap : gap / 4);
                return;
            }
        }
        if (online < target && now >= nextJoin) {
            String name = pickName(now, cfg);
            if (name != null) spawn(name);
            nextJoin = now + cfg.joinInterval.roll(r) * 1000L;
        }
    }

    private boolean canLeave(Bot b, Settings cfg) {
        if (b.player().isDead()) return false;
        Brain brain = b.brain();
        return brain == null || !brain.fighter().recentlyFought(cfg.noLeaveAfterFightSeconds);
    }

    /** Leaves after maybe saying bye (the line comes first, then the bot leaves). */
    private void depart(Bot b) {
        if (b.departing()) return;
        b.leaving(true);
        b.departing(true);
        plugin.chat().trigger(b, "quit");
        UUID id = b.uuid();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Bot now = bots.get(id);
            if (now != null) remove(now, true);
        }, 140L + r.nextInt(60));
    }

    private String pickName(long now, Settings cfg) {
        List<String> names = new ArrayList<>(plugin.names().names());
        Collections.shuffle(names, r);
        long cooldown = cfg.rejoinCooldownMinutes * 60_000L;
        for (String n : names) {
            String low = n.toLowerCase(Locale.ROOT);
            if (pending.contains(low) || bot(n) != null || Bukkit.getPlayerExact(n) != null) continue;
            if (Bukkit.getPlayer(NamePool.offlineUuid(n)) != null) continue;
            if (plugin.ghosts() != null && plugin.ghosts().has(n)) continue;
            Long left = lastLeft.get(low);
            if (left != null && now - left < cooldown) continue;
            return n;
        }
        return null;
    }

    // ---- join / leave -------------------------------------------------------------------------------------------

    /** Logs a bot in: pre-login off the main thread, then login + join on it. */
    public boolean spawn(String name) {
        String low = name.toLowerCase(Locale.ROOT);
        if (pending.contains(low) || bot(name) != null || Bukkit.getPlayerExact(name) != null) return false;
        UUID id = NamePool.offlineUuid(name);
        pending.add(low);
        GenBotsApi.add(id);
        InetSocketAddress address = fakeAddress(id);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            boolean ok;
            try {
                ok = Body.preLogin(name, id, address.getAddress());
            } catch (Throwable t) {
                plugin.getLogger().log(Level.WARNING, "Pre-login of bot " + name + " failed", t);
                ok = false;
            }
            boolean allowed = ok;
            Bukkit.getScheduler().runTask(plugin, () -> join(name, id, address, allowed));
        });
        return true;
    }

    private void join(String name, UUID id, InetSocketAddress address, boolean preLoginOk) {
        String low = name.toLowerCase(Locale.ROOT);
        try {
            if (!plugin.isEnabled()) return;
            if (!preLoginOk) {
                plugin.getLogger().info("A plugin refused the pre-login of bot " + name + ": skipped");
                return;
            }
            if (Bukkit.getPlayer(id) != null || Bukkit.getPlayerExact(name) != null) return;
            Settings cfg = plugin.settings();
            com.dex.genbots.bot.Role role = pickRole(cfg);
            Settings.WorldRule rule = cfg.pickWorld(r);
            World w = rule == null ? Bukkit.getWorlds().get(0) : Bukkit.getWorld(rule.name());
            // spawn afk and clan bots start in the spawn world (the base world with the cubes)
            if (role != com.dex.genbots.bot.Role.ROAM && Bukkit.getWorld(cfg.spawnWorld) != null) w = Bukkit.getWorld(cfg.spawnWorld);
            Location at = plugin.spawnOf(w);
            Location spot = plugin.pathfinder().randomSpot(at, 3, r);
            if (spot != null) {
                spot.setYaw(r.nextFloat() * 360f - 180f);
                at = spot;
            }
            Skins.Skin skin = plugin.skins().of(name);
            SplittableRandom seeded = new SplittableRandom(id.getLeastSignificantBits());
            int ping = cfg.ping.min() + seeded.nextInt(Math.max(1, cfg.ping.max() - cfg.ping.min() + 1));
            Body body = Body.create(id, name, skin == null ? null : skin.value(), skin == null ? null : skin.signature(),
                    at, address, ping);
            if (!body.login(cfg.hostname)) {
                plugin.getLogger().fine("A plugin refused the login of bot " + name + " (joins anyway)");
            }
            Player p = body.bukkit();
            PermissionAttachment att = p.addAttachment(plugin);
            att.setPermission(GenBotsApi.PERMISSION, true);
            for (String perm : cfg.permissions) {
                if (perm.startsWith("-")) att.setPermission(perm.substring(1), false);
                else att.setPermission(perm, true);
            }
            p.setMetadata(GenBotsApi.META, new org.bukkit.metadata.FixedMetadataValue(plugin, true));
            Bot bot = new Bot(name, id, body, cfg.persona(id));
            bot.role(role);
            bots.put(id, bot);
            basePing.put(id, ping);
            pending.remove(low);
            body.place(why -> {
                // kicked (another plugin, the same name logging in): leave next tick
                plugin.getLogger().warning("Bot " + name + " was kicked: " + why);
                if (!plugin.isEnabled()) return;
                Bukkit.getScheduler().runTask(plugin, () -> {
                    Bot b = bots.get(id);
                    if (b != null) remove(b, cfg.quitMessage);
                });
            });
            if (!body.placed() || !p.isOnline()) {
                plugin.getLogger().warning("Bot " + name + " left during its join (see the kick line above)");
                forget(bot);
                return;
            }
            bot.brain(new Brain(plugin, bot));
            bot.sessionEnd(System.currentTimeMillis() + cfg.sessionMinutes.roll(r) * 60_000L);
            plugin.chat().trigger(bot, "join");
            // owner 08/12: some bots have a rank (LuckPerms, fixed per name), shown by TAB / chat like a player's
            plugin.ranks().apply(p, bot.role());
            // owner 08/12: the kit a player has, rarely better gear, and a random bag
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                Bot b = bots.get(id);
                if (b != null && b.body().placed() && !b.player().isDead()) plugin.gear().onJoin(b.player(), b.random(), b.role());
            }, 30L);
            Location home = at;
            // a join plugin (spawn on join) may have moved it: back to the world it came for
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                Bot b = bots.get(id);
                if (b != null && b.player().getWorld() != home.getWorld() && !b.brain().fighter().recentlyFought(30)) {
                    b.player().teleport(home);
                }
            }, 40L);
        } catch (Throwable t) {
            plugin.getLogger().log(Level.WARNING, "Bot " + name + " could not join", t);
            Bot b = bots.get(id);
            if (b != null) remove(b, false);
        } finally {
            pending.remove(low);
            if (!bots.containsKey(id)) GenBotsApi.remove(id);
        }
    }

    /** The role furthest under its share among the bots online (roles: in config.yml). */
    private com.dex.genbots.bot.Role pickRole(Settings cfg) {
        java.util.Map<com.dex.genbots.bot.Role, Integer> have = new java.util.EnumMap<>(com.dex.genbots.bot.Role.class);
        for (Bot b : bots.values()) have.merge(b.role(), 1, Integer::sum);
        int total = 0;
        for (int w : cfg.roles.values()) total += w;
        if (total <= 0) return com.dex.genbots.bot.Role.ROAM;
        int n = bots.size() + 1;
        com.dex.genbots.bot.Role best = com.dex.genbots.bot.Role.ROAM;
        double bestGap = -1e9;
        for (java.util.Map.Entry<com.dex.genbots.bot.Role, Integer> e : cfg.roles.entrySet()) {
            if (e.getValue() <= 0) continue;
            double gap = (double) e.getValue() / total * n - have.getOrDefault(e.getKey(), 0) + r.nextDouble() * 0.1;
            if (gap > bestGap) {
                bestGap = gap;
                best = e.getKey();
            }
        }
        return best;
    }

    /** Takes a bot off the server now. */
    public void remove(Bot b, boolean quitMessage) {
        if (bots.remove(b.uuid()) == null) return;
        lastLeft.put(b.name().toLowerCase(Locale.ROOT), System.currentTimeMillis());
        try {
            b.body().remove(quitMessage);
        } finally {
            b.player().removeMetadata(GenBotsApi.META, plugin);
            GenBotsApi.remove(b.uuid());
            plugin.chat().forget(b.uuid());
            basePing.remove(b.uuid());
        }
        if (plugin.settings().cleanupFiles && plugin.isEnabled()) {
            UUID id = b.uuid();
            Bukkit.getScheduler().runTaskLater(plugin, () -> cleanup(id), 20L);
        }
    }

    /** A bot that left some other way (kick): drop it from the list. */
    void forget(Bot b) {
        if (bots.remove(b.uuid()) != null) {
            lastLeft.put(b.name().toLowerCase(Locale.ROOT), System.currentTimeMillis());
            b.player().removeMetadata(GenBotsApi.META, plugin);
            GenBotsApi.remove(b.uuid());
            basePing.remove(b.uuid());
        }
    }

    public void removeAll() {
        for (Bot b : bots()) remove(b, false);
    }

    /** The vanilla files of a bot (player data, stats, advancements): no reason to keep them. */
    private void cleanup(UUID id) {
        if (Bukkit.getPlayer(id) != null) return;
        File main = Bukkit.getWorlds().get(0).getWorldFolder();
        String u = id.toString();
        for (String f : new String[]{"playerdata/" + u + ".dat", "playerdata/" + u + ".dat_old",
                "stats/" + u + ".json", "advancements/" + u + ".json"}) {
            File file = new File(main, f);
            if (file.isFile()) file.delete();
        }
    }

    /** A Vietnamese-looking address for a bot (same bot, same address), from {@code fake-ip-ranges}. */
    private InetSocketAddress fakeAddress(UUID id) {
        SplittableRandom s = new SplittableRandom(id.getMostSignificantBits());
        List<String> ranges = plugin.settings().ipRanges;
        int port = 10240 + s.nextInt(55295);
        if (!ranges.isEmpty()) {
            String cidr = ranges.get(s.nextInt(ranges.size())).trim();
            try {
                int slash = cidr.indexOf('/');
                byte[] base = InetAddress.getByName(slash < 0 ? cidr : cidr.substring(0, slash)).getAddress();
                int bits = slash < 0 ? 32 : Integer.parseInt(cidr.substring(slash + 1).trim());
                if (base.length == 4) {
                    int ip = ((base[0] & 0xFF) << 24) | ((base[1] & 0xFF) << 16) | ((base[2] & 0xFF) << 8) | (base[3] & 0xFF);
                    int hostBits = 32 - Math.max(8, Math.min(32, bits));
                    int host = hostBits == 0 ? 0 : 1 + s.nextInt(Math.max(1, (1 << hostBits) - 2));
                    int v = (ip & (hostBits == 32 ? 0 : -1 << hostBits)) | host;
                    byte[] out = {(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
                    return new InetSocketAddress(InetAddress.getByAddress(out), port);
                }
            } catch (UnknownHostException | NumberFormatException ignored) {
                // a bad range: loopback below
            }
        }
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    }
}

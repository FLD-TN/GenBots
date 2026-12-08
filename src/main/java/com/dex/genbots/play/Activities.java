package com.dex.genbots.play;

import com.dex.genbots.GenBotsApi;
import com.dex.genbots.GenBotsPlugin;
import com.dex.genbots.bot.Bot;
import com.dex.gencore.config.Cfg;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * What bots do around the server's activities (owner 08/12):
 * <ul>
 * <li>map generators (GenEvents mapgens.yml): an idle bot walks to one near, farms there a while (drops picked up
 * like a player) and /sell all;</li>
 * <li>events (GenEvents: KOTH, Bang Hội Chiến, Treasure, boss zones, Cứ Điểm windows): some bots in the world go,
 * each its own way: in to fight for it, around the edge waiting, or a look then away;</li>
 * <li>supply crates (CrazyEnvoys): bots open a few, soft: at most a share of each wave, the far ones (no real player
 * close to it or closer to it than the bot), walking.</li>
 * </ul>
 * GenEvents / CrazyEnvoys are read by reflection: without them nothing happens.
 */
public final class Activities {

    private final GenBotsPlugin plugin;
    private final Random r = new Random();
    private boolean enabled = true;
    private double mapGenChance = 0.2;
    private int mapGenRadius = 90;
    private double eventShare = 0.4;
    private double envoyShare = 0.2;
    private final List<Location> mapGens = new ArrayList<>();
    private long mapGensReadAt;
    private final Set<String> seenEvents = new HashSet<>();
    private final Map<UUID, Long> busyUntil = new HashMap<>();
    private int envoyWave;
    private int envoyOpened;
    private int envoyTotal;
    private final Set<Block> envoyClaimed = new HashSet<>();

    public Activities(GenBotsPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 300L, 100L);
    }

    public void load(Cfg c) {
        enabled = c.bool("activities.enabled", true);
        mapGenChance = c.num("activities.map-gens.chance", 0.2);
        mapGenRadius = Math.max(16, c.integer("activities.map-gens.radius", 90));
        eventShare = c.num("activities.events.share", 0.4);
        envoyShare = c.num("activities.envoys.share", 0.2);
        mapGensReadAt = 0;
    }

    private boolean free(Bot b) {
        Long u = busyUntil.get(b.uuid());
        // spawn bots stay at the spawn (owner 08/12)
        if (b.role() == com.dex.genbots.bot.Role.SPAWN_AFK) return false;
        return b.body().placed() && b.brain() != null && !b.brain().busy() && (u == null || System.currentTimeMillis() > u);
    }

    private void tick() {
        if (!enabled) return;
        try {
            events();
            envoys();
            mapGens();
        } catch (Throwable t) {
            plugin.getLogger().fine("activities: " + t);
        }
    }

    // ---- map generators -------------------------------------------------------------------------------------------

    private void readMapGens() {
        if (System.currentTimeMillis() - mapGensReadAt < 300_000L) return;
        mapGensReadAt = System.currentTimeMillis();
        mapGens.clear();
        Plugin ge = Bukkit.getPluginManager().getPlugin("GenEvents");
        if (ge == null || !ge.isEnabled()) return;
        try {
            Object mg = ge.getClass().getMethod("mapGens").invoke(ge);
            for (Object g : (Collection<?>) mg.getClass().getMethod("all").invoke(mg)) {
                Class<?> k = g.getClass();
                World w = Bukkit.getWorld(String.valueOf(k.getMethod("world").invoke(g)));
                if (w == null) continue;
                mapGens.add(new Location(w, (double) k.getMethod("x").invoke(g), (double) k.getMethod("y").invoke(g),
                        (double) k.getMethod("z").invoke(g)));
            }
        } catch (ReflectiveOperationException | ClassCastException | LinkageError ignored) {
            // another GenEvents: no map gen trips
        }
    }

    private void mapGens() {
        readMapGens();
        if (mapGens.isEmpty()) return;
        for (Bot b : plugin.manager().bots()) {
            // clan bots farm the warzone map generators more than roaming fighters
            double chance = mapGenChance / 12 * (b.role() == com.dex.genbots.bot.Role.CLAN ? 2 : 1);
            if (!free(b) || r.nextDouble() >= chance) continue;
            if (farmMapGen(b)) return;
        }
    }

    /** To a map generator near (same world): farms there 50-150 s, picking up, then /sell all. */
    public boolean farmMapGen(Bot b) {
        readMapGens();
        if (!free(b)) return false;
        Player p = b.player();
        List<Location> near = new ArrayList<>();
        for (Location l : mapGens) {
            if (l.getWorld() == p.getWorld() && l.distanceSquared(p.getLocation()) < (double) mapGenRadius * mapGenRadius * 4) near.add(l);
        }
        if (near.isEmpty()) return false;
        Location gen = near.get(r.nextInt(near.size()));
        Location stand = plugin.pathfinder().randomSpot(gen, 2, r);
        if (stand == null) return false;
        UUID id = b.uuid();
        busyUntil.put(id, System.currentTimeMillis() + 5 * 60_000L);
        b.brain().travel(stand, 1.0, () -> {
            Bot nb = plugin.manager().bot(id);
            if (nb == null) return;
            int ticks = (50 + r.nextInt(100)) * 20;
            nb.brain().stay(ticks, true);
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                Bot nb2 = plugin.manager().bot(id);
                if (nb2 != null && !nb2.brain().busy()) nb2.player().performCommand("sell all");
            }, ticks + 20L);
        });
        return true;
    }

    // ---- events ---------------------------------------------------------------------------------------------------

    /** Centres of the GenEvents zones running now (events + open Cứ Điểm). */
    private Map<String, Location> runningZones() {
        Map<String, Location> out = new HashMap<>();
        Plugin ge = Bukkit.getPluginManager().getPlugin("GenEvents");
        if (ge == null || !ge.isEnabled()) return out;
        try {
            Object events = ge.getClass().getMethod("events").invoke(ge);
            Object zones = ge.getClass().getMethod("zones").invoke(ge);
            Method get = zones.getClass().getMethod("get", String.class);
            Map<?, ?> running = (Map<?, ?>) events.getClass().getMethod("running").invoke(events);
            for (Object id : running.keySet()) {
                Object z = get.invoke(zones, String.valueOf(id));
                if (z == null) continue;
                Location c = (Location) z.getClass().getMethod("center").invoke(z);
                if (c != null) out.put(String.valueOf(id), c);
            }
            Object outposts = ge.getClass().getMethod("outposts").invoke(ge);
            if ((boolean) outposts.getClass().getMethod("open").invoke(outposts)) {
                Collection<?> all = (Collection<?>) zones.getClass().getMethod("all").invoke(zones);
                for (Object z : all) {
                    Object type = z.getClass().getMethod("type").invoke(z);
                    if (!"OUTPOST".equals(String.valueOf(type))) continue;
                    Location c = (Location) z.getClass().getMethod("center").invoke(z);
                    String id = String.valueOf(z.getClass().getMethod("id").invoke(z));
                    if (c != null) out.put("outpost:" + id, c);
                }
            }
        } catch (ReflectiveOperationException | ClassCastException | LinkageError ignored) {
            // another GenEvents: no event trips
        }
        return out;
    }

    private void events() {
        Map<String, Location> zones = runningZones();
        seenEvents.retainAll(zones.keySet());
        for (Map.Entry<String, Location> e : zones.entrySet()) {
            if (!seenEvents.add(e.getKey())) continue;
            Location center = e.getValue();
            List<Bot> in = new ArrayList<>();
            for (Bot b : plugin.manager().bots()) if (free(b) && b.player().getWorld() == center.getWorld()) in.add(b);
            java.util.Collections.shuffle(in, r);
            int n = (int) Math.round(in.size() * eventShare);
            for (int i = 0; i < n; i++) send(in.get(i), center);
        }
    }

    /** One bot to an event: in for it (60%), round the edge (25%), a look and away (15%). */
    private void send(Bot b, Location center) {
        double roll = r.nextDouble();
        UUID id = b.uuid();
        long delay = 20L * (2 + r.nextInt(40));
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Bot nb = plugin.manager().bot(id);
            if (nb == null || nb.brain() == null || nb.brain().busy()) return;
            busyUntil.put(id, System.currentTimeMillis() + 4 * 60_000L);
            if (roll < 0.6) {
                Location to = plugin.pathfinder().randomSpot(center, 2, r);
                nb.brain().travel(to == null ? center : to, 2.0, () -> nbStay(id, 60 + r.nextInt(120)));
            } else if (roll < 0.85) {
                Location edge = edge(center, 12 + r.nextInt(10));
                if (edge != null) nb.brain().travel(edge, 2.0, () -> nbStay(id, 40 + r.nextInt(80)));
            } else {
                Location edge = edge(center, 18 + r.nextInt(8));
                if (edge != null) nb.brain().travel(edge, 2.0, () -> {
                    Bot b2 = plugin.manager().bot(id);
                    if (b2 == null) return;
                    b2.brain().stay(100 + r.nextInt(200), false);
                    Bukkit.getScheduler().runTaskLater(plugin, () -> {
                        Bot b3 = plugin.manager().bot(id);
                        if (b3 != null && !b3.brain().fighter().active()) b3.brain().flee(center, 8 + r.nextInt(6));
                    }, 120L + r.nextInt(160));
                });
            }
        }, delay);
    }

    private void nbStay(UUID id, int seconds) {
        Bot b = plugin.manager().bot(id);
        if (b != null) b.brain().stay(seconds * 20, false);
    }

    private Location edge(Location center, int dist) {
        double a = r.nextDouble() * Math.PI * 2;
        Location l = center.clone().add(Math.cos(a) * dist, 0, Math.sin(a) * dist);
        return plugin.pathfinder().randomSpot(l, 4, r);
    }

    // ---- supply crates (CrazyEnvoys) ---------------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private Collection<Block> activeEnvoys() {
        Plugin ce = Bukkit.getPluginManager().getPlugin("CrazyEnvoys");
        if (ce == null || !ce.isEnabled()) return List.of();
        try {
            Object mgr = ce.getClass().getMethod("getCrazyManager").invoke(ce);
            Object set = mgr.getClass().getMethod("getActiveEnvoys").invoke(mgr);
            return set instanceof Collection<?> c ? (Collection<Block>) c : List.of();
        } catch (ReflectiveOperationException | ClassCastException | LinkageError e) {
            return List.of();
        }
    }

    private void envoys() {
        Collection<Block> active = activeEnvoys();
        if (active.isEmpty()) {
            envoyTotal = 0;
            envoyOpened = 0;
            envoyClaimed.clear();
            return;
        }
        if (envoyTotal == 0 || active.size() > envoyTotal) {
            envoyWave++;
            envoyTotal = active.size();
            envoyOpened = 0;
            envoyClaimed.clear();
        }
        envoyClaimed.retainAll(active);
        int cap = (int) Math.floor(envoyTotal * envoyShare);
        if (envoyOpened + envoyClaimed.size() >= cap) return;
        for (Block crate : active) {
            if (envoyClaimed.contains(crate) || r.nextDouble() > 0.4) continue;
            Location c = crate.getLocation().add(0.5, 0, 0.5);
            Bot best = null;
            double bd = 60 * 60;
            for (Bot b : plugin.manager().bots()) {
                if (!free(b) || b.player().getWorld() != c.getWorld()) continue;
                double d = b.player().getLocation().distanceSquared(c);
                if (d < bd) {
                    bd = d;
                    best = b;
                }
            }
            if (best == null || playerCloser(c, bd)) continue;
            envoyClaimed.add(crate);
            UUID id = best.uuid();
            int wave = envoyWave;
            busyUntil.put(id, System.currentTimeMillis() + 2 * 60_000L);
            Location stand = plugin.pathfinder().randomSpot(c, 2, r);
            best.brain().travel(stand == null ? c : stand, 2.5, () -> {
                Bot nb = plugin.manager().bot(id);
                if (nb == null || wave != envoyWave || !activeEnvoys().contains(crate)) return;
                if (playerCloser(c, nb.player().getLocation().distanceSquared(c))) return;
                nb.body().clickBlock(crate, BlockFace.UP);
                envoyOpened++;
            });
            return;
        }
    }

    /** A real player near the crate (12 blocks) or nearer to it than the bot: leave it to them. */
    private static boolean playerCloser(Location crate, double botDist2) {
        for (Player p : crate.getWorld().getPlayers()) {
            if (GenBotsApi.isBot(p)) continue;
            double d = p.getLocation().distanceSquared(crate);
            if (d < 12 * 12 || d < botDist2) return true;
        }
        return false;
    }
}

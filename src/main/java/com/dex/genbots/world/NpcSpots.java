package com.dex.genbots.world;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

/**
 * Where the server's NPCs stand (ZNPCsPlus, by reflection; optional), so idle bots walk up to them now and then like
 * players do (shop, warp, quest NPCs). Read again every minute.
 */
public final class NpcSpots {

    public record Spot(String world, double x, double y, double z) {
        public Location location(World w) {
            return new Location(w, x, y, z);
        }
    }

    private List<Spot> spots = List.of();
    private long readAt;

    /** A random NPC within {@code radius} of {@code near}, null when none. */
    public Spot near(Location near, double radius, Random r) {
        refresh();
        if (near.getWorld() == null) return null;
        String w = near.getWorld().getName();
        List<Spot> in = new ArrayList<>();
        double max = radius * radius;
        for (Spot s : spots) {
            if (!s.world().equals(w)) continue;
            double dx = s.x() - near.getX(), dy = s.y() - near.getY(), dz = s.z() - near.getZ();
            if (dx * dx + dy * dy + dz * dz <= max) in.add(s);
        }
        return in.isEmpty() ? null : in.get(r.nextInt(in.size()));
    }

    private void refresh() {
        long now = System.currentTimeMillis();
        if (now - readAt < 60_000L) return;
        readAt = now;
        Plugin zn = Bukkit.getPluginManager().getPlugin("ZNPCsPlus");
        if (zn == null || !zn.isEnabled()) {
            spots = List.of();
            return;
        }
        try {
            ClassLoader l = zn.getClass().getClassLoader();
            Class<?> apiType = l.loadClass("lol.pyr.znpcsplus.api.NpcApi");
            Class<?> registryType = l.loadClass("lol.pyr.znpcsplus.api.npc.NpcRegistry");
            Class<?> entryType = l.loadClass("lol.pyr.znpcsplus.api.npc.NpcEntry");
            Class<?> npcType = l.loadClass("lol.pyr.znpcsplus.api.npc.Npc");
            Class<?> locType = l.loadClass("lol.pyr.znpcsplus.util.NpcLocation");
            Object api = l.loadClass("lol.pyr.znpcsplus.api.NpcApiProvider").getMethod("get").invoke(null);
            Object registry = apiType.getMethod("getNpcRegistry").invoke(api);
            Collection<?> all = (Collection<?>) registryType.getMethod("getAll").invoke(registry);
            List<Spot> out = new ArrayList<>();
            for (Object entry : all) {
                Object npc = entryType.getMethod("getNpc").invoke(entry);
                if (npc == null || !(boolean) npcType.getMethod("isEnabled").invoke(npc)) continue;
                String world = (String) npcType.getMethod("getWorldName").invoke(npc);
                Object loc = npcType.getMethod("getLocation").invoke(npc);
                if (world == null || loc == null) continue;
                out.add(new Spot(world, (double) locType.getMethod("getX").invoke(loc),
                        (double) locType.getMethod("getY").invoke(loc), (double) locType.getMethod("getZ").invoke(loc)));
            }
            spots = List.copyOf(out);
        } catch (Throwable t) {
            spots = List.of();
        }
    }
}

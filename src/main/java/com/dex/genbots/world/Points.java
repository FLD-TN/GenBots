package com.dex.genbots.world;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * {@code points.yml}, written by {@code /gb point} and {@code /gb zone}: spots where bots go (farm, afk, walk) and
 * boxes they never walk into (avoid) or never fight in (safe).
 */
public final class Points {

    public enum Type { FARM, AFK, WALK }

    public enum ZoneKind { AVOID, SAFE }

    public record Point(String name, String world, double x, double y, double z, float yaw, Type type) {
        public Location location(World w) {
            return new Location(w, x, y, z, yaw, 0f);
        }
    }

    public record Zone(String name, String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
            ZoneKind kind) {
        public boolean contains(String w, double x, double y, double z) {
            return world.equals(w) && x >= minX && x < maxX + 1 && y >= minY && y < maxY + 1 && z >= minZ
                    && z < maxZ + 1;
        }
    }

    private final File file;
    private final Logger log;
    private final Map<String, Point> points = new LinkedHashMap<>();
    private final Map<String, Zone> zones = new LinkedHashMap<>();

    public Points(File dataFolder, Logger log) {
        this.file = new File(dataFolder, "points.yml");
        this.log = log;
    }

    public void load() {
        points.clear();
        zones.clear();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection ps = y.getConfigurationSection("points");
        if (ps != null) {
            for (String k : ps.getKeys(false)) {
                ConfigurationSection s = ps.getConfigurationSection(k);
                if (s == null) continue;
                Type t = parse(Type.class, s.getString("type", "walk"), Type.WALK);
                points.put(k.toLowerCase(Locale.ROOT), new Point(k, s.getString("world", ""), s.getDouble("x"),
                        s.getDouble("y"), s.getDouble("z"), (float) s.getDouble("yaw"), t));
            }
        }
        ConfigurationSection zs = y.getConfigurationSection("zones");
        if (zs != null) {
            for (String k : zs.getKeys(false)) {
                ConfigurationSection s = zs.getConfigurationSection(k);
                if (s == null) continue;
                List<Integer> a = s.getIntegerList("min");
                List<Integer> b = s.getIntegerList("max");
                if (a.size() != 3 || b.size() != 3) continue;
                ZoneKind kind = parse(ZoneKind.class, s.getString("kind", "avoid"), ZoneKind.AVOID);
                zones.put(k.toLowerCase(Locale.ROOT), new Zone(k, s.getString("world", ""),
                        Math.min(a.get(0), b.get(0)), Math.min(a.get(1), b.get(1)), Math.min(a.get(2), b.get(2)),
                        Math.max(a.get(0), b.get(0)), Math.max(a.get(1), b.get(1)), Math.max(a.get(2), b.get(2)),
                        kind));
            }
        }
    }

    public static <E extends Enum<E>> E parse(Class<E> type, String s, E fallback) {
        if (s == null) return fallback;
        try {
            return Enum.valueOf(type, s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }

    public void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(List.of("GenBots: written by /gb point and /gb zone (hand edits are kept, reload with /gb reload)."));
        for (Point p : points.values()) {
            String k = "points." + p.name() + ".";
            y.set(k + "world", p.world());
            y.set(k + "x", round(p.x()));
            y.set(k + "y", round(p.y()));
            y.set(k + "z", round(p.z()));
            y.set(k + "yaw", round(p.yaw()));
            y.set(k + "type", p.type().name().toLowerCase(Locale.ROOT));
        }
        for (Zone z : zones.values()) {
            String k = "zones." + z.name() + ".";
            y.set(k + "world", z.world());
            y.set(k + "min", List.of(z.minX(), z.minY(), z.minZ()));
            y.set(k + "max", List.of(z.maxX(), z.maxY(), z.maxZ()));
            y.set(k + "kind", z.kind().name().toLowerCase(Locale.ROOT));
        }
        try {
            y.save(file);
        } catch (IOException ex) {
            log.warning("Cannot save " + file + ": " + ex.getMessage());
        }
    }

    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    public void put(Point p) {
        points.put(p.name().toLowerCase(Locale.ROOT), p);
        save();
    }

    public boolean removePoint(String name) {
        boolean r = points.remove(name.toLowerCase(Locale.ROOT)) != null;
        if (r) save();
        return r;
    }

    public Point point(String name) {
        return points.get(name.toLowerCase(Locale.ROOT));
    }

    public List<Point> points() {
        return new ArrayList<>(points.values());
    }

    public List<Point> points(String world, Type type) {
        List<Point> out = new ArrayList<>();
        for (Point p : points.values()) if (p.world().equals(world) && (type == null || p.type() == type)) out.add(p);
        return out;
    }

    public Point random(String world, Type type, Random r) {
        List<Point> l = points(world, type);
        return l.isEmpty() ? null : l.get(r.nextInt(l.size()));
    }

    public void put(Zone z) {
        zones.put(z.name().toLowerCase(Locale.ROOT), z);
        save();
    }

    public boolean removeZone(String name) {
        boolean r = zones.remove(name.toLowerCase(Locale.ROOT)) != null;
        if (r) save();
        return r;
    }

    public List<Zone> zones() {
        return new ArrayList<>(zones.values());
    }

    /** Inside a zone of this kind. */
    public boolean in(ZoneKind kind, String world, double x, double y, double z) {
        for (Zone zone : zones.values()) {
            if (zone.kind() == kind && zone.contains(world, x, y, z)) return true;
        }
        return false;
    }

    /** The first zone of this kind at the spot, or null. */
    public Zone zoneAt(ZoneKind kind, String world, double x, double y, double z) {
        for (Zone zone : zones.values()) {
            if (zone.kind() == kind && zone.contains(world, x, y, z)) return zone;
        }
        return null;
    }
}

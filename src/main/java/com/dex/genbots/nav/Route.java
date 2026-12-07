package com.dex.genbots.nav;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * A parkour way recorded by a staff member ({@code /gb route record}): where the player was every tick, and whether
 * it was on the ground, sprinting, sneaking or starting a jump. Bots run it when they cannot find a way themselves.
 * Ends at a point ({@code point}) the bots want to reach.
 */
public final class Route {

    public static final int GROUND = 1;
    public static final int SPRINT = 2;
    public static final int SNEAK = 4;
    public static final int JUMP = 8;

    public record Sample(double x, double y, double z, float yaw, int flags) {
        public boolean has(int f) {
            return (flags & f) != 0;
        }
    }

    private final String name;
    private final String world;
    private String point;
    private final List<Sample> samples;

    public Route(String name, String world, String point, List<Sample> samples) {
        this.name = name;
        this.world = world;
        this.point = point;
        this.samples = samples;
    }

    public String name() {
        return name;
    }

    public String world() {
        return world;
    }

    public String point() {
        return point;
    }

    public void point(String point) {
        this.point = point;
    }

    public List<Sample> samples() {
        return samples;
    }

    public Sample first() {
        return samples.get(0);
    }

    public Sample last() {
        return samples.get(samples.size() - 1);
    }

    void save(File file) throws IOException {
        YamlConfiguration y = new YamlConfiguration();
        y.set("world", world);
        y.set("point", point == null ? "" : point);
        List<String> lines = new ArrayList<>(samples.size());
        for (Sample s : samples) {
            lines.add(String.format(Locale.ROOT, "%.3f %.3f %.3f %.1f %d", s.x(), s.y(), s.z(), s.yaw(), s.flags()));
        }
        y.set("samples", lines);
        y.save(file);
    }

    static Route load(File file) {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        String n = file.getName().replaceFirst("\\.yml$", "");
        List<Sample> out = new ArrayList<>();
        for (String line : y.getStringList("samples")) {
            String[] p = line.trim().split("\\s+");
            if (p.length < 5) continue;
            try {
                out.add(new Sample(Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]),
                        Float.parseFloat(p[3]), Integer.parseInt(p[4])));
            } catch (NumberFormatException ignored) {
                // a broken line: skipped
            }
        }
        if (out.size() < 2) return null;
        String point = y.getString("point", "");
        return new Route(n, y.getString("world", ""), point == null || point.isBlank() ? null : point, out);
    }
}

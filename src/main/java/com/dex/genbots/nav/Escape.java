package com.dex.genbots.nav;

import com.dex.genbots.world.Points;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import org.bukkit.Location;
import org.bukkit.World;

/**
 * Where to run and how to keep moving without a path: reads the blocks around the bot (main thread).
 * <ul>
 * <li>{@link #spots}: places worth running to, away from a threat: tried in 16 directions and three distances,
 * scored by distance from the threat, open ground around (no dead end), no long fall, not passing by the threat;</li>
 * <li>{@link #steer}: the direction nearest to the wanted one in which the next two blocks can be walked (step up,
 * step down, flat), for moving at once while a path is searched or when none exists.</li>
 * </ul>
 */
public final class Escape {

    private Escape() {
    }

    public record Steer(float yaw, boolean jump) {
    }

    private static final float[] OFFSETS = {0f, 20f, -20f, 40f, -40f, 65f, -65f, 90f, -90f, 120f, -120f, 150f, -150f, 180f};

    /** Up to {@code max} spots to run to, best first. */
    public static List<Location> spots(Location me, Location threat, Points points, Random r, int max) {
        World w = me.getWorld();
        if (w == null) return List.of();
        Terrain t = new Terrain(w, points);
        double ax = me.getX() - threat.getX(), az = me.getZ() - threat.getZ();
        double away = Math.atan2(az, ax);
        record Cand(Location l, double score) {
        }
        List<Cand> out = new ArrayList<>();
        int y0 = me.getBlockY();
        for (int k = 0; k < 16; k++) {
            double ang = away + Math.toRadians(-112.5 + k * 15) + (r.nextDouble() - 0.5) * 0.15;
            for (int dist : new int[] {12, 20, 28}) {
                int x = (int) Math.floor(me.getX() + Math.cos(ang) * dist);
                int z = (int) Math.floor(me.getZ() + Math.sin(ang) * dist);
                if (!w.isChunkLoaded(x >> 4, z >> 4)) continue;
                int y = findY(t, x, y0, z, 6);
                if (y == Integer.MIN_VALUE || t.water(x, y, z)) continue;
                Location l = new Location(w, x + 0.5, y, z + 0.5);
                double fromThreat = l.distance(threat);
                int open = 0;
                for (int dx = -2; dx <= 2; dx += 2) for (int dz = -2; dz <= 2; dz += 2) if (t.stand(x + dx, y, z + dz)) open++;
                double fall = Math.max(0, y0 - y - 3);
                // passing close to the threat on the way: bad
                double side = segmentDistance(threat.getX(), threat.getZ(), me.getX(), me.getZ(), l.getX(), l.getZ());
                double score = fromThreat * 1.0 + open * 1.5 - fall * 4 - Math.abs(y - y0) * 0.5
                        - (side < 4 ? (4 - side) * 6 : 0) + r.nextDouble() * 3;
                out.add(new Cand(l, score));
            }
        }
        out.sort(Comparator.comparingDouble(c -> -c.score()));
        List<Location> res = new ArrayList<>();
        for (Cand c : out) {
            boolean near = false;
            for (Location l : res) if (l.distanceSquared(c.l()) < 36) near = true;
            if (!near) res.add(c.l());
            if (res.size() >= max) break;
        }
        return res;
    }

    /**
     * The walkable direction nearest to {@code want} (degrees, Minecraft yaw), checked two blocks ahead; null when
     * boxed in. {@code jump}: a block up right ahead.
     */
    public static Steer steer(Location me, float want, Points points) {
        World w = me.getWorld();
        if (w == null) return null;
        Terrain t = new Terrain(w, points);
        int y = (int) Math.floor(me.getY() + 0.01);
        for (float off : OFFSETS) {
            float a = Angles.wrap(want + off);
            double rad = Math.toRadians(a);
            double sx = -Math.sin(rad), sz = Math.cos(rad);
            int y1 = next(t, me.getX() + sx * 1.0, y, me.getZ() + sz * 1.0);
            if (y1 == Integer.MIN_VALUE) continue;
            int y2 = next(t, me.getX() + sx * 2.0, y1, me.getZ() + sz * 2.0);
            if (y2 == Integer.MIN_VALUE) continue;
            return new Steer(a, y1 > y);
        }
        return null;
    }

    /** Feet height after one block toward (x, z) from feet height y: same, one up, or down to 3; MIN_VALUE: no. */
    private static int next(Terrain t, double x, int y, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (t.stand(bx, y, bz)) return y;
        if (t.stand(bx, y + 1, bz) && t.pass(bx, y + 2, bz)) return y + 1;
        if (!t.room(bx, y, bz)) return Integer.MIN_VALUE;
        for (int k = 1; k <= 3; k++) {
            if (t.stand(bx, y - k, bz)) return y - k;
            if (!t.pass(bx, y - k, bz)) break;
        }
        return Integer.MIN_VALUE;
    }

    private static int findY(Terrain t, int x, int y0, int z, int range) {
        for (int dy = 0; dy <= range; dy++) {
            if (t.stand(x, y0 - dy, z)) return y0 - dy;
            if (dy > 0 && t.stand(x, y0 + dy, z)) return y0 + dy;
        }
        return Integer.MIN_VALUE;
    }

    private static double segmentDistance(double px, double pz, double ax, double az, double bx, double bz) {
        double vx = bx - ax, vz = bz - az;
        double len = vx * vx + vz * vz;
        double u = len == 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * vx + (pz - az) * vz) / len));
        double cx = ax + u * vx - px, cz = az + u * vz - pz;
        return Math.sqrt(cx * cx + cz * cz);
    }
}

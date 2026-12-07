package com.dex.genbots.nav;

import com.dex.genbots.world.Points;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;
import org.bukkit.Location;

/**
 * Runs path searches a little every tick: at most {@code budget} nodes per tick for all bots together, so 30 bots
 * looking for a way at once cost the same tick time as one.
 */
public final class Pathfinder {

    private final Points points;
    private final Deque<PathJob> jobs = new ArrayDeque<>();
    private int budget = 1500;
    private PathJob.Settings settings = new PathJob.Settings(6000, 3, 3, true, 2.0);

    public Pathfinder(Points points) {
        this.points = points;
    }

    public void configure(int budget, PathJob.Settings settings) {
        this.budget = Math.max(100, budget);
        this.settings = settings;
    }

    /**
     * Starts a search from {@code from} to within {@code reach} blocks of {@code to}. Null when either end has no
     * block to stand on near it. {@code done} runs on the main thread when the search ends.
     */
    public PathJob find(Location from, Location to, double reach, Consumer<PathJob> done) {
        if (from.getWorld() == null || from.getWorld() != to.getWorld()) return null;
        Terrain t = new Terrain(from.getWorld(), points);
        int[] s = standNear(t, from);
        int[] g = standNear(t, to);
        if (s == null || g == null) return null;
        PathJob job = new PathJob(t, s[0], s[1], s[2], g[0], g[1], g[2], reach, settings, done);
        jobs.add(job);
        return job;
    }

    /** The block the feet of a player at {@code at} count as: where it stands, or the nearest such block. */
    static int[] standNear(Terrain t, Location at) {
        int bx = at.getBlockX(), by = (int) Math.floor(at.getY() + 0.01), bz = at.getBlockZ();
        int[] dys = {0, 1, -1, 2};
        for (int dy : dys) {
            if (t.stand(bx, by + dy, bz)) return new int[]{bx, by + dy, bz};
        }
        for (int dy : dys) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (t.stand(bx + dx, by + dy, bz + dz)) return new int[]{bx + dx, by + dy, bz + dz};
                }
            }
        }
        return null;
    }

    /**
     * A random spot to stand on within {@code radius} blocks of {@code center} (same height +-8), outside avoid
     * zones; null when none found in a few tries.
     */
    public Location randomSpot(Location center, int radius, java.util.Random r) {
        if (center.getWorld() == null) return null;
        Terrain t = new Terrain(center.getWorld(), points);
        int cy = center.getBlockY();
        for (int tries = 0; tries < 12; tries++) {
            double a = r.nextDouble() * Math.PI * 2;
            double d = radius * Math.sqrt(r.nextDouble());
            int x = (int) Math.floor(center.getX() + Math.cos(a) * d);
            int z = (int) Math.floor(center.getZ() + Math.sin(a) * d);
            if (!center.getWorld().isChunkLoaded(x >> 4, z >> 4)) continue;
            for (int dy = 0; dy <= 8; dy++) {
                for (int s : new int[]{1, -1}) {
                    int y = cy + dy * s;
                    if (t.stand(x, y, z) && !t.water(x, y, z)) {
                        return new Location(center.getWorld(), x + 0.5, y, z + 0.5);
                    }
                    if (dy == 0) break;
                }
            }
        }
        return null;
    }

    /** One tick of searching. */
    public void tick() {
        int left = budget;
        int rounds = jobs.size();
        while (left > 0 && !jobs.isEmpty() && rounds-- > 0) {
            PathJob j = jobs.poll();
            if (j.cancelled()) continue;
            // share the budget: a slice per job per round
            int slice = Math.max(50, left / Math.max(1, jobs.size() + 1));
            left -= j.step(Math.min(slice, left));
            if (j.state() == PathJob.State.RUNNING) jobs.add(j);
        }
    }

    public int running() {
        return jobs.size();
    }

    public void clear() {
        jobs.clear();
    }
}

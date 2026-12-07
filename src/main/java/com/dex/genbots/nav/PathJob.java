package com.dex.genbots.nav;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.Consumer;

/**
 * An A* search on the block grid, run a few hundred nodes per tick by {@link Pathfinder} so a long search never
 * lags a tick. Moves: walk (8 directions), step up 1, drop up to {@code maxDrop}, ladders / vines, swimming, and
 * parkour jumps over 1-{@code maxGap} blocks of air (up 1, level or down), each checked against vanilla sprint-jump
 * physics (how far a jump carries at each height difference).
 */
public final class PathJob {

    /**
     * Horizontal distance (blocks) a sprint jump from full speed carries the player's centre while its feet are
     * still at or above a landing {@code dy} blocks higher (index dy + 3, dy = -3..+1). From a tick-by-tick run of
     * vanilla: sprint speed 0.13 / friction 0.546, +0.2 boost on the jump, vy 0.42, gravity 0.08, drag 0.98, air
     * acceleration 0.026, air drag 0.91.
     */
    private static final double[] REACH = {5.57, 4.95, 4.64, 4.0, 3.03};
    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    public enum State { RUNNING, FOUND, FAILED }

    private static final class Node implements Comparable<Node> {
        final int x, y, z;
        double g;
        double f;
        Node parent;
        Step.Move move = Step.Move.START;
        int gap;
        boolean hard;
        boolean closed;

        Node(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public int compareTo(Node o) {
            return Double.compare(f, o.f);
        }
    }

    private final Terrain t;
    private final int tx, ty, tz;
    private final double reach;
    private final int maxNodes;
    private final int maxDrop;
    private final int maxGap;
    private final boolean parkour;
    private final double jumpCost;
    private final Consumer<PathJob> done;
    private final PriorityQueue<Node> open = new PriorityQueue<>();
    private final Map<Long, Node> nodes = new HashMap<>();
    private Node best;
    private int expanded;
    private State state = State.RUNNING;
    private List<Step> result = List.of();
    private boolean cancelled;

    PathJob(Terrain t, int sx, int sy, int sz, int tx, int ty, int tz, double reach, Settings s,
            Consumer<PathJob> done) {
        this.t = t;
        this.tx = tx;
        this.ty = ty;
        this.tz = tz;
        this.reach = reach;
        this.maxNodes = s.maxNodes();
        this.maxDrop = s.maxDrop();
        this.maxGap = s.maxGap();
        this.parkour = s.parkour();
        this.jumpCost = s.jumpCost();
        this.done = done;
        Node start = new Node(sx, sy, sz);
        start.f = h(sx, sy, sz);
        nodes.put(Terrain.key(sx, sy, sz), start);
        open.add(start);
        best = start;
    }

    /** Search settings (from config.yml {@code navigation}). */
    public record Settings(int maxNodes, int maxDrop, int maxGap, boolean parkour, double jumpCost) {
    }

    public State state() {
        return state;
    }

    /** The steps from the start (excluded) to the goal. */
    public List<Step> path() {
        return result;
    }

    public void cancel() {
        cancelled = true;
    }

    boolean cancelled() {
        return cancelled;
    }

    private double h(int x, int y, int z) {
        double dx = x - tx, dz = z - tz;
        return Math.sqrt(dx * dx + dz * dz) + Math.abs(y - ty) * 0.6;
    }

    private boolean goal(Node n) {
        double dx = n.x - tx, dz = n.z - tz;
        return dx * dx + dz * dz <= reach * reach && Math.abs(n.y - ty) <= 1;
    }

    /** Works up to {@code budget} nodes; returns the nodes used. */
    int step(int budget) {
        int used = 0;
        while (state == State.RUNNING && used < budget) {
            Node n = open.poll();
            if (n == null) {
                finish(false);
                break;
            }
            if (n.closed) continue;
            n.closed = true;
            used++;
            if (goal(n)) {
                best = n;
                finish(true);
                break;
            }
            if (h(n.x, n.y, n.z) < h(best.x, best.y, best.z)) best = n;
            if (++expanded >= maxNodes) {
                finish(false);
                break;
            }
            expand(n);
        }
        return used;
    }

    private void finish(boolean found) {
        state = found ? State.FOUND : State.FAILED;
        if (found) {
            List<Step> out = new ArrayList<>();
            for (Node n = best; n != null && n.parent != null; n = n.parent) {
                out.add(new Step(n.x, n.y, n.z, n.move, n.gap, n.hard));
            }
            Collections.reverse(out);
            result = out;
        }
        nodes.clear();
        open.clear();
        if (done != null) done.accept(this);
    }

    private void add(Node from, int x, int y, int z, Step.Move move, double cost, int gap, boolean hard) {
        long k = Terrain.key(x, y, z);
        Node n = nodes.get(k);
        double g = from.g + cost;
        if (n == null) {
            n = new Node(x, y, z);
            nodes.put(k, n);
        } else if (n.closed || g >= n.g) {
            return;
        }
        n.g = g;
        n.f = g + h(x, y, z);
        n.parent = from;
        n.move = move;
        n.gap = gap;
        n.hard = hard;
        open.add(n);
    }

    private void expand(Node n) {
        int x = n.x, y = n.y, z = n.z;
        boolean inWater = t.water(x, y, z);
        // ladders and vines
        if (t.climb(x, y, z) || t.climb(x, y + 1, z)) {
            if (t.room(x, y + 1, z) && (t.climb(x, y + 1, z) || t.climb(x, y, z))) {
                add(n, x, y + 1, z, Step.Move.CLIMB_UP, 1.4, 0, false);
            }
        }
        if (t.climb(x, y - 1, z) && t.pass(x, y - 1, z)) add(n, x, y - 1, z, Step.Move.CLIMB_DOWN, 1.2, 0, false);
        // swimming up / down
        if (inWater && t.room(x, y + 1, z) && t.stand(x, y + 1, z)) add(n, x, y + 1, z, Step.Move.SWIM, 2.0, 0, false);
        if (inWater && t.water(x, y - 1, z) && t.pass(x, y - 1, z)) {
            add(n, x, y - 1, z, Step.Move.SWIM, 2.0, 0, false);
        }
        for (int i = 0; i < DIRS.length; i++) {
            int dx = DIRS[i][0], dz = DIRS[i][1];
            boolean diag = dx != 0 && dz != 0;
            int nx = x + dx, nz = z + dz;
            if (diag && !(t.room(x + dx, y, z) && t.room(x, y, z + dz))) {
                // no corner cutting: both sides must be open (also blocks diagonal steps up and jumps)
                continue;
            }
            double base = diag ? 1.414 : 1.0;
            boolean water = inWater || t.water(nx, y, nz);
            if (t.stand(nx, y, nz)) {
                add(n, nx, y, nz, water ? Step.Move.SWIM : Step.Move.WALK, water ? base * 2.0 : base, 0, false);
                continue;
            }
            // step up one block
            if (!diag && t.stand(nx, y + 1, nz) && t.pass(x, y + 2, z) && !t.pass(nx, y, nz)) {
                add(n, nx, y + 1, nz, Step.Move.UP, 2.2, 0, false);
                continue;
            }
            if (!t.room(nx, y, nz)) continue;
            // drop down
            for (int k = 1; k <= maxDrop; k++) {
                if (t.stand(nx, y - k, nz)) {
                    add(n, nx, y - k, nz, Step.Move.DROP, base + 0.4 * k, 0, false);
                    break;
                }
                if (!t.pass(nx, y - k, nz)) break;
            }
            // nothing to stand on next: a parkour jump over the gap
            if (parkour && !inWater) jumps(n, dx, dz, diag);
        }
    }

    private void jumps(Node n, int dx, int dz, boolean diag) {
        int x = n.x, y = n.y, z = n.z;
        if (!t.pass(x, y + 2, z) || t.climb(x, y, z)) return;
        // standing on something to jump from (not mid-ladder, not water)
        if (!t.floor(x, y - 1, z)) return;
        boolean runUp = t.stand(x - dx, y, z - dz);
        int gaps = diag ? 1 : maxGap;
        for (int g = 1; g <= gaps; g++) {
            int cx = x + dx * g, cz = z + dz * g;
            // the air jumped through: body and head room up to the top of the arc
            if (!(t.pass(cx, y, cz) && t.pass(cx, y + 1, cz) && t.pass(cx, y + 2, cz))) return;
            if (diag && !(t.pass(x + dx * g, y + 2, z + dz * (g - 1)) && t.pass(x + dx * (g - 1), y + 2, z + dz * g))) {
                return;
            }
            int lx = x + dx * (g + 1), lz = z + dz * (g + 1);
            if (diag && !(t.room(lx - dx, y, lz) && t.room(lx, y, lz - dz))) continue;
            double need = diag ? (g + 1) * 1.414 - 1.414 + 0.65 : g + 0.35;
            for (int dy = 1; dy >= -3; dy--) {
                double carry = REACH[dy + 3];
                // without a run-up only short jumps: the bot cannot reach full speed
                if (!runUp && (g >= 2 || dy > 0)) carry -= 1.2;
                if (carry < need) continue;
                int ly = y + dy;
                if (!t.stand(lx, ly, lz)) continue;
                if (dy > 0 && !t.pass(lx, ly + 1, lz)) continue;
                if (dy < 0) {
                    boolean clear = true;
                    for (int yy = ly; yy <= y + 1 && clear; yy++) clear = t.pass(lx, yy, lz);
                    if (!clear) continue;
                } else if (!t.pass(lx, y + 2, lz)) {
                    continue;
                }
                boolean hard = carry - need < 0.8;
                double cost = (g + 1) * (diag ? 1.414 : 1.0) + jumpCost + (hard ? jumpCost * 2.5 : 0) + (dy > 0 ? 1 : 0);
                add(n, lx, ly, lz, Step.Move.JUMP, cost, g, hard);
                break;
            }
        }
    }
}

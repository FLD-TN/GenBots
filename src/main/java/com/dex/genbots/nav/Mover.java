package com.dex.genbots.nav;

import com.dex.genbots.core.Body;
import com.dex.genbots.core.Input;
import java.util.List;
import java.util.Random;
import org.bukkit.Location;

/**
 * Walks a path the way a player would with keys: looks at the next block, holds forward, sprints on long stretches,
 * jumps on steps up and at the very edge of a parkour gap (backing up first when it is too slow for a long jump),
 * holds jump on ladders and in water. FAILED when it falls off the path or stops getting closer: the caller then
 * looks for a new way from where the bot is.
 */
public final class Mover {

    public enum Status { RUNNING, DONE, FAILED }

    private final List<Step> path;
    private final Random random;
    private final double failChance;
    private final float turnRate;
    private final boolean sprintLong;
    private int i;
    private double prevX, prevZ;
    private int prevY;
    private double bestDist = Double.MAX_VALUE;
    private int noProgress;
    private int backup;
    private boolean airborne;
    private boolean slip;
    private int slipRolledFor = -1;

    /**
     * @param start where the bot stood when the path was made
     * @param failChance chance to miss a hard jump on purpose (looks human)
     */
    public Mover(List<Step> path, Location start, double failChance, float turnRate, boolean sprintLong, Random random) {
        this.path = path;
        this.random = random;
        this.failChance = failChance;
        this.turnRate = turnRate;
        this.sprintLong = sprintLong;
        this.prevX = start.getBlockX() + 0.5;
        this.prevZ = start.getBlockZ() + 0.5;
        this.prevY = start.getBlockY();
    }

    public List<Step> path() {
        return path;
    }

    public int index() {
        return i;
    }

    public Step target() {
        return i < path.size() ? path.get(i) : null;
    }

    public Status tick(Body body, Location pos, Input in) {
        in.clearMove();
        if (i >= path.size()) return Status.DONE;
        Step cur = path.get(i);
        double x = pos.getX(), y = pos.getY(), z = pos.getZ();
        double dx = cur.cx() - x, dz = cur.cz() - z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        boolean ground = body.onGround();

        if (arrived(cur, x, y, z, dist, ground, body)) {
            prevX = cur.cx();
            prevZ = cur.cz();
            prevY = cur.y();
            i++;
            bestDist = Double.MAX_VALUE;
            noProgress = 0;
            backup = 0;
            airborne = false;
            if (i >= path.size()) return Status.DONE;
            cur = path.get(i);
            dx = cur.cx() - x;
            dz = cur.cz() - z;
            dist = Math.sqrt(dx * dx + dz * dz);
        }

        // fell below the path (missed a jump, pushed off): look again from here
        int low = Math.min(prevY, cur.y());
        if (ground && y < low - 1.2 && cur.move() != Step.Move.CLIMB_DOWN && cur.move() != Step.Move.SWIM) {
            return Status.FAILED;
        }
        if (dist > 6.0 && !airborne) return Status.FAILED;
        if (dist < bestDist - 0.05) {
            bestDist = dist;
            noProgress = 0;
        } else if (++noProgress > 50) {
            return Status.FAILED;
        }

        float wantYaw = Angles.yawTo(x, z, cur.cx(), cur.cz());
        in.forward = 1f;
        in.pitch = 8f + random.nextFloat() * 6f;
        int left = path.size() - i;
        in.sprint = sprintLong && left > 3;

        switch (cur.move()) {
            case UP -> {
                if (ground && dist < 1.4 && (body.horizontalCollision() || dist < 1.05)) in.jump = true;
                if (body.onClimbable()) in.jump = true;
            }
            case CLIMB_UP -> {
                in.jump = true;
                in.forward = dist > 0.25 ? 0.6f : 0f;
            }
            case CLIMB_DOWN -> in.forward = dist > 0.25 ? 0.4f : 0f;
            case SWIM -> {
                in.jump = body.inWater() || body.inLava();
                in.sprint = false;
            }
            case JUMP -> wantYaw = jump(cur, body, x, z, ground, in, wantYaw);
            default -> {
                if (body.inWater()) in.jump = true;
                if (ground && body.horizontalCollision() && dist > 0.3) in.jump = true;
                if (body.onClimbable() && cur.y() > y + 0.4) in.jump = true;
            }
        }
        // slow down for the last block of the path: no overshooting the spot
        if (left == 1 && dist < 1.0 && cur.move() != Step.Move.JUMP) {
            in.sprint = false;
            in.forward = (float) Math.max(0.3, dist);
        }
        in.yaw = Angles.approach(in.yaw, wantYaw, turnRate);
        return Status.RUNNING;
    }

    private boolean arrived(Step cur, double x, double y, double z, double dist, boolean ground, Body body) {
        int fy = (int) Math.floor(y + 0.01);
        switch (cur.move()) {
            case JUMP -> {
                return ground && Math.abs(fy - cur.y()) <= 0 && dist < 0.85;
            }
            case CLIMB_UP -> {
                return y >= cur.y() - 0.05 && dist < 0.7;
            }
            case CLIMB_DOWN, SWIM -> {
                return Math.abs(y - cur.y()) < 0.6 && dist < 0.6;
            }
            case DROP -> {
                return (ground || body.inWater()) && Math.abs(fy - cur.y()) <= 0 && dist < 0.7;
            }
            default -> {
                boolean sameLevel = Math.abs(y - cur.y()) < 0.75 || (cur.move() == Step.Move.UP && y >= cur.y() - 0.1);
                // walking on: a little early when the next step goes on the same way
                double r = 0.45;
                if (i + 1 < path.size()) {
                    Step next = path.get(i + 1);
                    if (next.move() == Step.Move.WALK && cur.move() == Step.Move.WALK) r = 0.75;
                }
                return sameLevel && dist < r && (ground || body.inWater() || body.onClimbable());
            }
        }
    }

    /** Parkour: sprint to the edge of the block, jump at the last moment, steer to the landing block in the air. */
    private float jump(Step cur, Body body, double x, double z, boolean ground, Input in, float wantYaw) {
        double dirX = Math.signum(cur.x() + 0.5 - prevX);
        double dirZ = Math.signum(cur.z() + 0.5 - prevZ);
        boolean diag = dirX != 0 && dirZ != 0;
        double len = diag ? Math.sqrt(2) : 1;
        double ux = dirX / len, uz = dirZ / len;
        double proj = (x - prevX) * ux + (z - prevZ) * uz;
        double lat = (x - prevX) * uz - (z - prevZ) * ux;
        double speed = body.velX() * ux + body.velZ() * uz;
        in.sprint = true;
        in.forward = 1f;
        if (!ground) {
            airborne = true;
            return Angles.yawTo(x, z, cur.cx(), cur.cz());
        }
        if (airborne) {
            // landed short or on the wrong block: arrived() did not take it, FAILED comes from the fall check
            airborne = false;
        }
        // keep on the line of the jump while running up to it
        float yaw = Angles.yawTo(x, z, prevX + ux * (proj + 2.0), prevZ + uz * (proj + 2.0));
        if (Math.abs(lat) < 0.15) yaw = Angles.yawTo(x, z, cur.cx(), cur.cz());

        boolean needSpeed = cur.gap() >= 2 || cur.y() > prevY;
        if (backup > 0) {
            backup--;
            in.forward = -1f;
            in.sprint = false;
            if (proj <= -0.55 || backup == 0) backup = 0;
            return Angles.yawTo(x, z, cur.cx(), cur.cz());
        }
        if (needSpeed && speed < 0.2 && proj > 0.05) {
            backup = 12;
            in.forward = -1f;
            in.sprint = false;
            return Angles.yawTo(x, z, cur.cx(), cur.cz());
        }
        if (slipRolledFor != i) {
            slipRolledFor = i;
            slip = cur.hard() && random.nextDouble() < failChance;
        }
        double edge = diag ? 1.05 : 0.75;
        double early = slip ? 0.45 : 0.0;
        if (proj >= 0.25 - early && proj + Math.max(speed, 0.1) >= edge - early) in.jump = true;
        return yaw;
    }
}

package com.dex.genbots.nav;

import com.dex.genbots.core.Body;
import com.dex.genbots.core.Input;
import java.util.List;
import java.util.Random;
import org.bukkit.Location;

/**
 * Walks a path the way a player would with keys and mouse:
 * <ul>
 * <li>aims at the farthest point of the path it can walk to in a straight line (2 to 7 blocks), not at the centre of
 * each block, so it walks smooth curves;</li>
 * <li>the head turns through the bot's {@link Turner} (speeds up, slows down, a little past and back), and the keys
 * follow the head: when the head is not yet on the way, W and A/D are mixed so the body still goes the right way;</li>
 * <li>slabs and stairs are walked up (vanilla steps 0.6); it jumps only for a real block up or when blocked;</li>
 * <li>on long straight flat stretches it sprint-jumps, jumping again as it lands, as often as its {@link Style}
 * says (more when in a hurry), and stops before turns, steps and edges;</li>
 * <li>parkour jumps: sprints to the edge, jumps at the last moment (backs up first when too slow).</li>
 * </ul>
 * FAILED when it falls off the path or stops getting closer: the caller then looks again from where it is.
 */
public final class Mover {

    public enum Status { RUNNING, DONE, FAILED }

    private final List<Step> path;
    private final Random random;
    private final double failChance;
    private final Turner turner;
    private final boolean sprintLong;
    private final Terrain terrain;
    private boolean hurry;
    private int i;
    private double prevX, prevZ;
    private int prevY;
    private double bestDist = Double.MAX_VALUE;
    private int noProgress;
    private int backup;
    private boolean airborne;
    private boolean slip;
    private int slipRolledFor = -1;
    private boolean wasGround = true;
    private boolean bhopOn;
    private int collideTicks;
    private float pitchTarget;
    private int pitchTicks;

    public Mover(List<Step> path, Location start, double failChance, Turner turner, boolean sprintLong, Random random) {
        this.path = path;
        this.random = random;
        this.failChance = failChance;
        this.turner = turner;
        this.sprintLong = sprintLong;
        this.terrain = new Terrain(start.getWorld(), null);
        this.prevX = start.getBlockX() + 0.5;
        this.prevZ = start.getBlockZ() + 0.5;
        this.prevY = start.getBlockY();
        this.pitchTarget = turner.style().walkPitch();
    }

    /** Running for it: always sprinting, sprint-jumps much more. */
    public void hurry(boolean on) {
        this.hurry = on;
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
        boolean landed = ground && !wasGround;
        wasGround = ground;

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

        int left = path.size() - i;
        float speed = hurry ? 1.8f : 1f;
        pitch(in);

        if (cur.move() == Step.Move.JUMP) {
            float want = jump(cur, body, x, z, ground, in, Angles.yawTo(x, z, cur.cx(), cur.cz()));
            in.yaw = turner.yaw(in.yaw, want, 2.2f);
            if (in.forward > 0f) {
                // the body runs the line of the jump even when the head is still turning
                boolean jumpKey = in.jump, sprintKey = in.sprint;
                keys(in, want);
                in.jump = jumpKey;
                in.sprint = sprintKey;
            }
            return Status.RUNNING;
        }
        if (cur.move() == Step.Move.CLIMB_UP || cur.move() == Step.Move.CLIMB_DOWN || cur.move() == Step.Move.SWIM) {
            in.yaw = turner.yaw(in.yaw, Angles.yawTo(x, z, cur.cx(), cur.cz()), 1.5f);
            in.forward = 1f;
            switch (cur.move()) {
                case CLIMB_UP -> {
                    in.jump = true;
                    in.forward = dist > 0.25 ? 0.6f : 0f;
                }
                case CLIMB_DOWN -> in.forward = dist > 0.25 ? 0.4f : 0f;
                default -> in.jump = body.inWater() || body.inLava();
            }
            return Status.RUNNING;
        }

        // walking (flat, up a step, down): aim far ahead on the path
        int aim = lookAhead(x, z, cur);
        Step a = path.get(aim);
        double ax = a.cx(), az = a.cz();
        double aimDist = Math.sqrt((ax - x) * (ax - x) + (az - z) * (az - z));
        float moveYaw = Angles.yawTo(x, z, ax, az);
        in.yaw = turner.yaw(in.yaw, moveYaw, speed);
        keys(in, moveYaw);

        boolean straight = aim - i >= 3 && aimDist >= 4.0 && Math.abs(Angles.wrap(moveYaw - in.yaw)) < 14f;
        in.sprint = (sprintLong && left > 3) || hurry;

        if (cur.move() == Step.Move.UP) {
            double rise = (cur.y() - 1 + terrain.top(cur.x(), cur.y() - 1, cur.z())) - y;
            boolean facing = Math.abs(Angles.wrap(Angles.yawTo(x, z, cur.cx(), cur.cz()) - in.yaw)) < 40f;
            if (rise > 0.62 && ground && ((dist < 1.3 && facing) || body.horizontalCollision())) in.jump = true;
        }
        if (ground && body.horizontalCollision() && dist > 0.3) {
            // blocked (corner, fence): jump only when it lasts, not at every graze
            if (++collideTicks >= 3) in.jump = true;
        } else {
            collideTicks = 0;
        }
        if (body.inWater()) in.jump = true;
        if (body.onClimbable() && cur.y() > y + 0.4) in.jump = true;

        // sprint jumping on a straight, flat way with head room
        if (ground && in.sprint && straight && cur.move() == Step.Move.WALK && headRoom(i, Math.min(path.size() - 1, i + 3))) {
            if (landed || !bhopOn) {
                double chance = hurry ? Math.max(0.85, turner.style().bhop()) : turner.style().bhop();
                bhopOn = random.nextDouble() < chance;
            }
            if (bhopOn) in.jump = true;
        } else if (!straight) {
            bhopOn = false;
        }

        // slow down for the last block of the path: no overshooting the spot
        if (left == 1 && dist < 1.0) {
            in.sprint = false;
            in.forward *= (float) Math.max(0.3, dist);
            in.strafe *= (float) Math.max(0.3, dist);
        }
        return Status.RUNNING;
    }

    /** W / A / D so the body goes along {@code moveYaw} whatever way the head looks now. */
    public static void keys(Input in, float moveYaw) {
        double err = Math.toRadians(Angles.wrap(moveYaw - in.yaw));
        float f = (float) Math.cos(err);
        float s = (float) -Math.sin(err);
        if (f < 0.15f) {
            // the head still looks well off the way: slow, mostly sideways, until it has turned
            f = Math.max(0f, f);
            s *= 0.6f;
        }
        float m = Math.max(Math.abs(f), Math.abs(s));
        if (m > 0) {
            f /= m;
            s /= m;
        }
        in.forward = f;
        in.strafe = s;
    }

    /** Where the eyes rest while walking: ahead, a little down, drifting now and then. */
    private void pitch(Input in) {
        if (--pitchTicks <= 0) {
            pitchTicks = 30 + random.nextInt(90);
            pitchTarget = turner.style().walkPitch() + (random.nextFloat() - 0.5f) * 10f;
        }
        in.pitch = turner.pitch(in.pitch, pitchTarget, 0.6f);
    }

    /** The farthest step (up to 7 ahead) on the same level that can be walked to in a straight line. */
    private int lookAhead(double x, double z, Step cur) {
        int best = i;
        if (cur.move() != Step.Move.WALK && cur.move() != Step.Move.START) return best;
        int y0 = cur.y();
        for (int j = i + 1; j < Math.min(path.size(), i + 8); j++) {
            Step s = path.get(j);
            if (s.move() != Step.Move.WALK || s.y() != y0) break;
            if (!clearLine(x, z, s.cx(), s.cz(), y0)) break;
            best = j;
        }
        return best;
    }

    /** The body (0.6 wide) can walk from (x, z) to (tx, tz) at feet height y without leaving the ground. */
    private boolean clearLine(double x, double z, double tx, double tz, int y) {
        double dx = tx - x, dz = tz - z;
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.01) return true;
        double ux = dx / len, uz = dz / len;
        double px = -uz * 0.3, pz = ux * 0.3;
        for (double d = 0.3; d <= len; d += 0.35) {
            double cx = x + ux * d, cz = z + uz * d;
            if (!terrain.stand((int) Math.floor(cx + px), y, (int) Math.floor(cz + pz))) return false;
            if (!terrain.stand((int) Math.floor(cx - px), y, (int) Math.floor(cz - pz))) return false;
        }
        return true;
    }

    /** Room for a jump arc (two blocks above the feet) on steps from..to. */
    private boolean headRoom(int from, int to) {
        for (int j = from; j <= to; j++) {
            Step s = path.get(j);
            if (!terrain.pass(s.x(), s.y() + 2, s.z())) return false;
        }
        return true;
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
                // slabs: feet half a block below the step's level count as on it
                boolean sameLevel = Math.abs(y - cur.y()) < 0.75 || (cur.move() == Step.Move.UP && y >= cur.y() - 0.55);
                // walking on: early when the next step goes on the same way (the aim is ahead anyway)
                double r = 0.45;
                if (i + 1 < path.size()) {
                    Step next = path.get(i + 1);
                    if (next.move() == Step.Move.WALK && cur.move() == Step.Move.WALK) r = 0.9;
                }
                return sameLevel && dist < r && (ground || body.inWater() || body.onClimbable() || cur.move() == Step.Move.WALK);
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

package com.dex.genbots.nav;

import com.dex.genbots.core.Body;
import com.dex.genbots.core.Input;
import java.util.List;
import org.bukkit.Location;

/**
 * Runs a recorded route: follows the recorded positions (not the keys), so it corrects itself when it drifts;
 * sprints and sneaks where the recording did and jumps where it jumped. FAILED when it falls off (the caller sends
 * the bot back to the start of the route).
 */
public final class RouteRunner {

    private final Route route;
    private final List<Route.Sample> s;
    private final float turnRate;
    private int i;
    private int noProgress;
    private int lastI;

    public RouteRunner(Route route, float turnRate) {
        this.route = route;
        this.s = route.samples();
        this.turnRate = turnRate;
    }

    public Route route() {
        return route;
    }

    public Mover.Status tick(Body body, Location pos, Input in) {
        in.clearMove();
        double x = pos.getX(), y = pos.getY(), z = pos.getZ();
        // the nearest recorded spot a little ahead: never backwards
        int best = i;
        double bestD = Double.MAX_VALUE;
        for (int k = i; k < Math.min(s.size(), i + 25); k++) {
            Route.Sample p = s.get(k);
            double d = sq(p.x() - x) + sq(p.y() - y) * 0.5 + sq(p.z() - z);
            if (d < bestD) {
                bestD = d;
                best = k;
            }
        }
        i = best;
        Route.Sample at = s.get(i);
        Route.Sample last = s.get(s.size() - 1);
        if (i >= s.size() - 2 && sq(last.x() - x) + sq(last.z() - z) < 0.8 * 0.8) return Mover.Status.DONE;
        if (body.onGround() && y < at.y() - 1.5) return Mover.Status.FAILED;
        if (sq(at.x() - x) + sq(at.z() - z) > 3.0 * 3.0) return Mover.Status.FAILED;
        if (i == lastI) {
            if (++noProgress > 60) return Mover.Status.FAILED;
        } else {
            noProgress = 0;
            lastI = i;
        }
        Route.Sample aim = s.get(Math.min(s.size() - 1, i + 3));
        float want = Angles.yawTo(x, z, aim.x(), aim.z());
        if (sq(aim.x() - x) + sq(aim.z() - z) < 0.05) want = aim.yaw();
        in.yaw = Angles.approach(in.yaw, want, turnRate);
        in.pitch = 10f;
        in.forward = 1f;
        in.sprint = at.has(Route.SPRINT);
        in.sneak = at.has(Route.SNEAK);
        if (body.onGround()) {
            for (int k = Math.max(0, i - 1); k <= Math.min(s.size() - 1, i + 1); k++) {
                if (s.get(k).has(Route.JUMP)) {
                    in.jump = true;
                    break;
                }
            }
        }
        if (body.inWater() || body.onClimbable() && aim.y() > y + 0.3) in.jump = true;
        // standing still in the recording (waiting for a moving block, looking around): wait too
        if (sq(aim.x() - at.x()) + sq(aim.z() - at.z()) < 0.0004 && !in.jump) {
            in.forward = 0f;
            i = Math.min(s.size() - 1, i + 1);
            noProgress = 0;
        }
        return Mover.Status.RUNNING;
    }

    private static double sq(double v) {
        return v * v;
    }
}

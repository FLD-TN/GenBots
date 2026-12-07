package com.dex.genbots.nav;

/** Yaw / pitch helpers (Minecraft angles: yaw 0 = +Z, 90 = -X). */
public final class Angles {

    private Angles() {
    }

    public static float yawTo(double fromX, double fromZ, double toX, double toZ) {
        return (float) Math.toDegrees(Math.atan2(-(toX - fromX), toZ - fromZ));
    }

    public static float pitchTo(double dx, double dy, double dz) {
        double h = Math.sqrt(dx * dx + dz * dz);
        return (float) -Math.toDegrees(Math.atan2(dy, h));
    }

    public static float wrap(float a) {
        a %= 360f;
        if (a >= 180f) a -= 360f;
        if (a < -180f) a += 360f;
        return a;
    }

    /** {@code from} turned toward {@code to} by at most {@code max} degrees. */
    public static float approach(float from, float to, float max) {
        float d = wrap(to - from);
        if (d > max) d = max;
        if (d < -max) d = -max;
        return wrap(from + d);
    }
}

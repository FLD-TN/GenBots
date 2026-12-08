package com.dex.genbots.nav;

import java.util.Random;

/**
 * Turns a bot's head like a hand on a mouse: speeds up, slows down when close (so it may go a little past and come
 * back), never moves for tiny differences, and shakes a little. One per bot, kept between paths so turning stays
 * continuous.
 */
public final class Turner {

    private final Random r;
    private Style style;
    private float yawVel;
    private float pitchVel;

    public Turner(Style style, Random r) {
        this.style = style;
        this.r = r;
    }

    public Style style() {
        return style;
    }

    public void style(Style s) {
        this.style = s;
    }

    /** The next yaw toward {@code target}; {@code speed} scales how fast (1 = normal, 2 = in a hurry). */
    public float yaw(float current, float target, float speed) {
        float d = Angles.wrap(target - current);
        float max = style.turnSpeed() * speed;
        float want = Math.abs(d) < style.deadzone() ? 0f : clamp(d * style.gain() * Math.min(1.6f, speed), max);
        float accel = style.turnAccel() * speed;
        yawVel += clamp(want - yawVel, accel);
        float jitter = Math.abs(yawVel) > 0.5f ? (r.nextFloat() - 0.5f) * style.jitter() : 0f;
        return Angles.wrap(current + yawVel + jitter);
    }

    public float pitch(float current, float target, float speed) {
        float d = target - current;
        float max = style.turnSpeed() * 0.5f * speed;
        float want = Math.abs(d) < 1.5f ? 0f : clamp(d * 0.25f, max);
        pitchVel += clamp(want - pitchVel, style.turnAccel() * 0.6f * speed);
        float p = current + pitchVel + (Math.abs(pitchVel) > 0.3f ? (r.nextFloat() - 0.5f) * style.jitter() * 0.5f : 0f);
        return Math.max(-89f, Math.min(89f, p));
    }

    /** Hard stop of the hand (teleport, respawn). */
    public void reset() {
        yawVel = 0f;
        pitchVel = 0f;
    }

    private static float clamp(float v, float max) {
        return Math.max(-max, Math.min(max, v));
    }
}

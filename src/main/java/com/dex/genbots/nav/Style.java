package com.dex.genbots.nav;

import java.util.Random;

/**
 * How one bot moves: how often it sprint-jumps on a straight way, how fast and how smoothly it turns its head, how
 * much its hand shakes, how often it glances aside when running. Rolled once per bot, from what the server's own
 * players do ({@link com.dex.genbots.learn.MoveProfile}) when enough was learned, else from built-in ranges.
 */
public record Style(double bhop, float turnSpeed, float turnAccel, float gain, float deadzone, float jitter,
        float walkPitch, double glance, double zigzag) {

    /** Built-in ranges (no learned data yet). */
    public static Style roll(Random r) {
        return new Style(
                0.25 + r.nextDouble() * 0.6,
                9f + r.nextFloat() * 9f,
                2.2f + r.nextFloat() * 2.5f,
                0.22f + r.nextFloat() * 0.18f,
                2f + r.nextFloat() * 4f,
                0.2f + r.nextFloat() * 0.7f,
                4f + r.nextFloat() * 14f,
                0.02 + r.nextDouble() * 0.05,
                0.3 + r.nextDouble() * 0.5);
    }

    /** Same style with values from learned player data (each one only when known). */
    public Style learned(Double bhopRate, Float turnP90, Float walkPitchMedian) {
        return new Style(
                bhopRate == null ? bhop : Math.max(0.05, Math.min(0.95, bhopRate)),
                turnP90 == null ? turnSpeed : Math.max(6f, Math.min(28f, turnP90)),
                turnAccel, gain, deadzone, jitter,
                walkPitchMedian == null ? walkPitch : Math.max(-10f, Math.min(30f, walkPitchMedian)),
                glance, zigzag);
    }
}

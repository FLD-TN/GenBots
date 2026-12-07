package com.dex.genbots.core;

/**
 * The keys and mouse of a bot for one tick, like a client's: forward / back ({@code forward} -1..1), left / right
 * ({@code strafe} -1..1, left positive as in vanilla), jump, sprint, sneak, where it looks, and the right button.
 */
public final class Input {

    public enum Use { NONE, MAIN_HAND, OFF_HAND }

    public float forward;
    public float strafe;
    public boolean jump;
    public boolean sprint;
    public boolean sneak;
    public float yaw;
    public float pitch;
    public Use use = Use.NONE;

    public void clearMove() {
        forward = 0f;
        strafe = 0f;
        jump = false;
        sprint = false;
        sneak = false;
    }
}

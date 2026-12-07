package com.dex.genbots.nav;

/**
 * One block of a path: where the feet end up and how the bot gets there from the step before. {@code gap}: blocks
 * of air jumped over (JUMP), {@code hard}: a jump close to the most a sprint jump reaches.
 */
public record Step(int x, int y, int z, Move move, int gap, boolean hard) {

    public enum Move { START, WALK, UP, DROP, JUMP, CLIMB_UP, CLIMB_DOWN, SWIM }

    double cx() {
        return x + 0.5;
    }

    double cz() {
        return z + 0.5;
    }
}

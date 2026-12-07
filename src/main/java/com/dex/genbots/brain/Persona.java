package com.dex.genbots.brain;

import com.dex.gencore.config.Cfg;

/**
 * How well a bot plays (fixed per bot from its UUID): reaction time, aim, missed swings, how charged its hits are,
 * crit jumps, strafing, w-taps, when it runs away, its reach.
 *
 * @param reactionMin ticks before it fights back / changes target (min)
 * @param aimError degrees of random aim error
 * @param missChance a swing that hits nothing
 * @param cooldownMin attack when the hit is charged at least this much (0-1)...
 * @param cooldownMax ...up to this much (random each hit)
 * @param critChance a jump before the hit for a critical
 * @param strafe chance per second to change the side it circles
 * @param wtap chance to let go of sprint after a hit (more knockback)
 * @param fleeHealth runs / eats under this health (hearts x2)
 * @param fleeChance chance to run away when low
 * @param reach hits from at most this far (blocks)
 * @param turnRate degrees it can turn per tick
 * @param sprint sprints when it walks somewhere far
 */
public record Persona(String id, int weight, int reactionMin, int reactionMax, float aimError, double missChance,
        double cooldownMin, double cooldownMax, double critChance, double strafe, double wtap, double fleeHealth,
        double fleeChance, double reach, float turnRate, boolean sprint) {

    /**
     * {@code skill} (combat.skill, 1 = as written): below 1 the bot reacts later, aims worse, misses more, crits and
     * w-taps less, reaches a bit shorter and turns slower.
     */
    public static Persona of(String id, Cfg c, double skill) {
        if (c == null) c = Cfg.of("");
        java.util.List<String> react = c.list("reaction-ticks");
        int rMin = 6, rMax = 10;
        if (react.size() >= 2) {
            try {
                rMin = Integer.parseInt(react.get(0).trim());
                rMax = Integer.parseInt(react.get(1).trim());
            } catch (NumberFormatException ignored) {
                // defaults
            }
        }
        java.util.List<String> cd = c.list("cooldown");
        double cMin = 0.8, cMax = 1.0;
        if (cd.size() >= 2) {
            try {
                cMin = Double.parseDouble(cd.get(0).trim());
                cMax = Double.parseDouble(cd.get(1).trim());
            } catch (NumberFormatException ignored) {
                // defaults
            }
        }
        double k = skill <= 0 ? 1 : skill;
        int reactMin = (int) Math.round(Math.min(rMin, rMax) / k);
        int reactMax = (int) Math.round(Math.max(rMin, rMax) / k);
        double miss = Math.max(0, Math.min(0.8, c.num("miss-chance", 0.12) + (1 - k) * 0.3));
        double reach = Math.max(2.2, Math.min(3.0, 2.4 + (c.num("reach", 2.9) - 2.4) * k));
        return new Persona(id, Math.max(0, c.integer("weight", 1)), reactMin, Math.max(reactMin, reactMax),
                (float) (c.num("aim-error", 5) / k), miss, Math.min(cMin, cMax), Math.max(cMin, cMax),
                Math.min(1, c.num("crit-chance", 0.3) * k), c.num("strafe", 0.4), Math.min(1, c.num("w-tap", 0.3) * k),
                c.num("flee-health", 6), c.num("flee-chance", 0.3), reach, (float) (c.num("turn-rate", 30) * k),
                c.bool("sprint", true));
    }
}

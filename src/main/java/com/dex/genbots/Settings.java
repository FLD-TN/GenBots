package com.dex.genbots;

import com.dex.genbots.brain.Persona;
import com.dex.gencore.config.Cfg;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/** {@code config.yml}, read once per load / reload. Every key has its default in the jar's config.yml. */
public final class Settings {

    public enum CombatMode { OFF, PASSIVE, ACTIVE }

    public enum Behaviour { FARM, WANDER, AFK }

    /** A random whole number in [min, max] ("a-b" or "[a, b]" in the file). */
    public record Range(int min, int max) {
        public int roll(Random r) {
            return max <= min ? min : min + r.nextInt(max - min + 1);
        }

        static Range of(Cfg c, String path, int dMin, int dMax) {
            List<String> l = c.list(path);
            try {
                if (l.size() >= 2) return norm(Integer.parseInt(l.get(0).trim()), Integer.parseInt(l.get(1).trim()));
                String s = c.str(path, "");
                int dash = s.indexOf('-', 1);
                if (dash > 0) return norm(Integer.parseInt(s.substring(0, dash).trim()),
                        Integer.parseInt(s.substring(dash + 1).trim()));
                if (!s.isBlank()) {
                    int v = Integer.parseInt(s.trim());
                    return new Range(v, v);
                }
            } catch (NumberFormatException ignored) {
                // falls back below
            }
            return new Range(dMin, dMax);
        }

        private static Range norm(int a, int b) {
            return new Range(Math.min(a, b), Math.max(a, b));
        }
    }

    public record WorldRule(String name, int weight, String spawn, CombatMode combat, Map<Behaviour, Integer> behaviour,
            int wanderRadius, String enterCommand) {
        public Behaviour pick(Random r) {
            int total = 0;
            for (int w : behaviour.values()) total += Math.max(0, w);
            if (total <= 0) return Behaviour.AFK;
            int roll = r.nextInt(total);
            for (Map.Entry<Behaviour, Integer> e : behaviour.entrySet()) {
                roll -= Math.max(0, e.getValue());
                if (roll < 0) return e.getKey();
            }
            return Behaviour.AFK;
        }
    }

    public final String hostname;
    public final boolean joinMessage;
    public final boolean quitMessage;
    public final List<String> permissions;
    public final boolean cleanupFiles;
    public final Range ping;
    public final List<String> ipRanges;
    public final Range joinInterval;
    public final Range leaveInterval;
    public final Range sessionMinutes;
    public final int rejoinCooldownMinutes;
    public final int noLeaveAfterFightSeconds;
    public final Map<Integer, Double> hourly = new LinkedHashMap<>();
    public final Map<String, WorldRule> worlds = new LinkedHashMap<>();
    public final boolean switchEnabled;
    public final Range switchEveryMinutes;
    public final double switchChance;
    public final boolean switchFallbackTeleport;
    public final Range respawnDelayTicks;
    public final boolean keepFed;
    public final int unstuckAfter;
    public final int navBudget;
    public final int navMaxNodes;
    public final int navMaxDrop;
    public final int navMaxGap;
    public final boolean parkour;
    public final double jumpCost;
    public final double failChance;
    public final float turnRate;
    public final Range farmSeconds;
    public final double farmSwingChance;
    public final Range afkSeconds;
    public final int lookRadius;
    public final int activeRadius;
    public final int chaseRadius;
    public final int forgetSeconds;
    public final boolean fightBots;
    public final double aggression;
    public final Range restSeconds;
    public final int maxBotsPerPlayer;
    public final double botTargetWeight;
    public final double skill;
    public final double fleeOnHitChance;
    public final int hitDelayTicks;
    public final double streakMiss;
    public final double afkStillChance;
    public final double npcVisitChance;
    public final double begChance;
    public final double rotateBack;
    /** Where bots fight, they keep this far from the world's spawn (Main: out of the 3x3 spawn cubes). */
    public final Map<String, Integer> fightMinDistance = new java.util.HashMap<>();
    /** At most this many bots stand about one spot (spawn, warzone spawn, AFK points). */
    public final int crowdMax;
    public final double rotateLeave;
    /** Share of the bots per role (owner 08/12: 25 spawn afk, 25 roam, 50 clan) and the world of the spawn bots. */
    public final java.util.Map<com.dex.genbots.bot.Role, Integer> roles = new java.util.EnumMap<>(com.dex.genbots.bot.Role.class);
    public final String spawnWorld;
    /** Share of all bots in a clan (clan bots + some of the others). */
    public final double clanShare;
    public final int npcRadius;
    public final List<Persona> personas = new ArrayList<>();

    public Settings(Cfg c) {
        hostname = c.str("hostname", "localhost");
        joinMessage = c.bool("join-message", true);
        quitMessage = c.bool("quit-message", true);
        permissions = c.list("permissions");
        cleanupFiles = c.bool("cleanup-player-files", true);
        ping = Range.of(c, "ping", 25, 110);
        ipRanges = c.list("fake-ip-ranges");
        joinInterval = Range.of(c, "population.join-interval-seconds", 3, 12);
        leaveInterval = Range.of(c, "population.leave-interval-seconds", 3, 12);
        sessionMinutes = Range.of(c, "population.session-minutes", 30, 180);
        rejoinCooldownMinutes = c.integer("population.rejoin-cooldown-minutes", 10);
        noLeaveAfterFightSeconds = c.integer("population.no-leave-after-fight-seconds", 30);
        for (String k : c.keys("population.hourly")) {
            try {
                hourly.put(Integer.parseInt(k.trim()), c.num("population.hourly." + k, 1.0));
            } catch (NumberFormatException ignored) {
                // not an hour: skipped
            }
        }
        for (String w : c.keys("worlds")) {
            String p = "worlds." + w + ".";
            Map<Behaviour, Integer> b = new LinkedHashMap<>();
            for (Behaviour x : Behaviour.values()) {
                int v = c.integer(p + "behaviour." + x.name().toLowerCase(Locale.ROOT), 0);
                if (v > 0) b.put(x, v);
            }
            worlds.put(w, new WorldRule(w, Math.max(0, c.integer(p + "weight", 0)), c.str(p + "spawn", ""),
                    mode(c.str(p + "combat", "off")), b, Math.max(4, c.integer(p + "wander-radius", 20)),
                    c.str(p + "enter-command", "")));
        }
        switchEnabled = c.bool("world-switch.enabled", true);
        switchEveryMinutes = Range.of(c, "world-switch.every-minutes", 8, 25);
        switchChance = c.num("world-switch.chance", 0.5);
        switchFallbackTeleport = c.bool("world-switch.fallback-teleport", true);
        respawnDelayTicks = Range.of(c, "respawn-delay-ticks", 20, 40);
        keepFed = c.bool("keep-fed", true);
        unstuckAfter = c.integer("unstuck-after-failures", 4);
        navBudget = c.integer("navigation.budget-per-tick", 1500);
        navMaxNodes = c.integer("navigation.max-nodes", 6000);
        navMaxDrop = Math.max(1, Math.min(4, c.integer("navigation.max-drop", 3)));
        navMaxGap = Math.max(0, Math.min(3, c.integer("navigation.max-gap", 3)));
        parkour = c.bool("navigation.parkour", true);
        jumpCost = c.num("navigation.jump-cost", 2.0);
        failChance = c.num("navigation.fail-chance", 0.07);
        turnRate = (float) c.num("navigation.turn-rate", 40.0);
        farmSeconds = Range.of(c, "farm.stay-seconds", 30, 300);
        farmSwingChance = c.num("farm.swing-chance", 0.04);
        afkSeconds = Range.of(c, "afk.stay-seconds", 20, 120);
        lookRadius = c.integer("look-radius", 14);
        activeRadius = c.integer("combat.active-radius", 10);
        chaseRadius = c.integer("combat.chase-radius", 24);
        forgetSeconds = c.integer("combat.forget-seconds", 12);
        // owner 07/12: bots brawl among themselves too (the old key fight-bots is no longer read)
        fightBots = c.bool("combat.bot-vs-bot", true);
        aggression = Math.max(0, Math.min(1, c.num("combat.aggression", 0.35)));
        restSeconds = Range.of(c, "combat.rest-seconds", 5, 20);
        maxBotsPerPlayer = Math.max(0, c.integer("combat.max-bots-per-player", 2));
        botTargetWeight = Math.max(0, c.num("combat.bot-target-weight", 1.5));
        // owner 08/12: 20% easier than 0.7
        skill = Math.max(0.2, Math.min(1.5, c.num("combat.skill", 0.56)));
        fleeOnHitChance = Math.max(0, Math.min(1, c.num("combat.flee-on-hit-chance", 0.5)));
        hitDelayTicks = Math.max(0, c.integer("combat.hit-back-delay-ticks", 10));
        streakMiss = Math.max(0, c.num("combat.streak-miss", 0.2));
        afkStillChance = Math.max(0, Math.min(1, c.num("afk.still-chance", 0.5)));
        npcVisitChance = Math.max(0, Math.min(1, c.num("npc-visit.chance", 0.3)));
        begChance = Math.max(0, Math.min(1, c.num("beg.chance", 0.35)));
        rotateBack = Math.max(0, Math.min(1, c.num("rotation.back-chance", 0.85)));
        crowdMax = Math.max(1, c.integer("afk.max-per-spot", 3));
        for (String w : c.keys("worlds")) fightMinDistance.put(w, Math.max(0, c.integer("worlds." + w + ".fight-min-distance", 0)));
        rotateLeave = Math.max(0, Math.min(1 - rotateBack, c.num("rotation.leave-chance", 0.05)));
        roles.put(com.dex.genbots.bot.Role.SPAWN_AFK, Math.max(0, c.integer("roles.spawn-afk", 10)));
        roles.put(com.dex.genbots.bot.Role.ROAM, Math.max(0, c.integer("roles.roam", 40)));
        roles.put(com.dex.genbots.bot.Role.CLAN, Math.max(0, c.integer("roles.clan", 50)));
        spawnWorld = c.str("roles.spawn-world", "Main");
        clanShare = Math.max(0, Math.min(1, c.num("roles.clan-share", 0.7)));
        npcRadius = Math.max(4, c.integer("npc-visit.radius", 60));
        for (String id : c.keys("combat.personas")) {
            personas.add(Persona.of(id, c.section("combat.personas." + id), skill));
        }
        if (personas.isEmpty()) personas.add(Persona.of("average", Cfg.of(""), skill));
    }

    public static CombatMode mode(String s) {
        return switch (s == null ? "" : s.trim().toLowerCase(Locale.ROOT)) {
            case "passive", "bi-dong", "bidong" -> CombatMode.PASSIVE;
            case "active", "chu-dong", "chudong" -> CombatMode.ACTIVE;
            default -> CombatMode.OFF;
        };
    }

    /** The persona of a bot: same UUID, same persona. */
    public Persona persona(java.util.UUID id) {
        int total = 0;
        for (Persona p : personas) total += p.weight();
        if (total <= 0) return personas.get(0);
        int roll = new java.util.SplittableRandom(id.getMostSignificantBits() * 31 + id.getLeastSignificantBits())
                .nextInt(total);
        for (Persona p : personas) {
            roll -= p.weight();
            if (roll < 0) return p;
        }
        return personas.get(personas.size() - 1);
    }

    /** The share of the bot count wanted at this hour (1 when not set). */
    public double hourFactor(int hour) {
        Double v = hourly.get(hour);
        return v == null ? 1.0 : Math.max(0, v);
    }

    public WorldRule rule(String world) {
        return worlds.get(world);
    }

    /** A world for a new bot, by weight (only loaded worlds of the config). */
    public WorldRule pickWorld(Random r) {
        int total = 0;
        List<WorldRule> ok = new ArrayList<>();
        for (WorldRule w : worlds.values()) {
            if (w.weight() > 0 && org.bukkit.Bukkit.getWorld(w.name()) != null) {
                ok.add(w);
                total += w.weight();
            }
        }
        if (ok.isEmpty()) return null;
        int roll = r.nextInt(total);
        for (WorldRule w : ok) {
            roll -= w.weight();
            if (roll < 0) return w;
        }
        return ok.get(ok.size() - 1);
    }
}

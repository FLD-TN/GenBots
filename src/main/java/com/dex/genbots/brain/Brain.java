package com.dex.genbots.brain;

import com.dex.genbots.GenBotsPlugin;
import com.dex.genbots.Settings;
import com.dex.genbots.bot.Bot;
import com.dex.genbots.core.Input;
import com.dex.genbots.nav.Angles;
import com.dex.genbots.nav.Escape;
import com.dex.genbots.nav.Style;
import com.dex.genbots.nav.Turner;
import com.dex.genbots.nav.Mover;
import com.dex.genbots.nav.PathJob;
import com.dex.genbots.nav.Route;
import com.dex.genbots.nav.RouteRunner;
import com.dex.genbots.world.Points;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Random;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * What a bot does, tick by tick: AFK (looks at people), walks around, goes to a farm point (parkour, or a recorded
 * route when it cannot find a way) and stays there, changes world with the players' own command, fights
 * ({@link Fighter}) and runs away when low.
 */
public final class Brain {

    public enum State { IDLE, AFK, WANDER, GOTO, FARM, SWITCH, FLEE, TEST, DEAD }

    private final GenBotsPlugin plugin;
    private final Bot bot;
    private final Random r;
    private final Fighter fighter;
    private final Turner turner;
    private State state = State.IDLE;

    // running away
    private Player fleeThreat;
    private Location fleeFromLoc;
    private List<Location> fleeSpots = new ArrayList<>();
    private int fleeSpot;
    private int zigTicks;
    private float zigOff;
    private int glanceTicks;
    private float glanceOff;
    private int steerCheck;
    private Escape.Steer steer;
    private boolean wasGround = true;
    private boolean hop;

    // habits (owner 08/12)
    private long lootUntil;
    private Location lootFrom;
    private int begLeft;
    private int begPhase;
    private boolean begDown;
    private Player begWho;
    private final java.util.Map<java.util.UUID, Long> begged = new java.util.HashMap<>();
    private final java.util.Map<java.util.UUID, Double> lastDist = new java.util.HashMap<>();
    private long repairAfter;
    private String diedIn;
    private String rotateCmd;
    private long rotateAt;

    // stuck check: where it stood each second while it should be moving
    private final Deque<double[]> trail = new ArrayDeque<>();
    private int stateTicks;
    private int until;

    // navigation
    private PathJob job;
    private Mover mover;
    private RouteRunner runner;
    private Route routeAfter;
    private Location dest;
    private Points.Point destPoint;
    private int navFails;
    private int routeFails;
    private Runnable arrived;

    // looking around
    private float lookYaw;
    private float lookPitch;
    private int nextLook;
    private Player lookAt;

    /** Goals in a row it could not reach (stuck on an island like a spawn platform). */
    private int stuck;

    // world change
    private long nextSwitchCheck;
    private String switchTo;

    public Brain(GenBotsPlugin plugin, Bot bot) {
        this.plugin = plugin;
        this.bot = bot;
        this.r = bot.random();
        this.fighter = new Fighter(plugin, bot, this);
        this.turner = new Turner(plugin.learner().style(r), r);
        Location l = bot.player().getLocation();
        lookYaw = l.getYaw();
        bot.input().yaw = l.getYaw();
        scheduleSwitch();
    }

    public State state() {
        return state;
    }

    public Fighter fighter() {
        return fighter;
    }

    public Style style() {
        return turner.style();
    }

    public Turner turner() {
        return turner;
    }

    public String describe() {
        String s = state.name().toLowerCase(java.util.Locale.ROOT);
        if (fighter.active()) s = "fight " + fighter.targetName();
        if (destPoint != null && (state == State.GOTO || state == State.FARM)) s += " @" + destPoint.name();
        if (runner != null) s += " route " + runner.route().name();
        return s;
    }

    private Settings cfg() {
        return plugin.settings();
    }

    private boolean afkStill;
    private int fidgets;
    private int sneakTicks;
    private boolean fleeJump;
    private boolean fleeFromPlayer;

    private void set(State s, int ticks) {
        state = s;
        stateTicks = 0;
        until = ticks;
        if (s == State.AFK || s == State.FARM) {
            // owner 08/12: an AFK bot is really AFK half the time (no looking around, no jumps / sneaks); the
            // others do one or two small things in a whole stay, never a loop
            afkStill = s == State.AFK && r.nextDouble() < cfg().afkStillChance;
            fidgets = afkStill ? 0 : r.nextInt(3);
            sneakTicks = 0;
            if (afkStill) {
                lookYaw = bot.input().yaw;
                lookPitch = bot.input().pitch;
            }
        }
        if (s != State.FLEE) {
            fleeJump = false;
            fleeFromPlayer = false;
        }
    }

    /** Running from a player who hit it (it mostly keeps running when hit again). */
    public boolean fleeingFromPlayer() {
        return state == State.FLEE && fleeFromPlayer;
    }

    // ---- events -------------------------------------------------------------------------------------------------

    public void onAttacked(Player attacker) {
        begLeft = 0;
        fighter.attackedBy(attacker);
        if (!fighter.active() && state != State.FLEE && cfg().rule(bot.player().getWorld().getName()) != null
                && plugin.combatMode(bot.player().getLocation()) == Settings.CombatMode.OFF && r.nextDouble() < 0.5) {
            // no fighting here: step away from whoever hits
            flee(attacker.getLocation(), 6);
        }
    }

    public void onDeath() {
        cancelMission();
        stopNav();
        fighter.stop();
        begLeft = 0;
        diedIn = bot.player().getWorld().getName();
        set(State.DEAD, 0);
    }

    /**
     * Back to life (at the spawn). Died away from here (warzone): it goes back through the warp a while later,
     * or walks around the spawn a bit and logs off (another bot comes in: no faces seen all day), or stays.
     */
    public void onRespawn() {
        stopNav();
        fighter.stop();
        turner.reset();
        set(State.IDLE, 20 + r.nextInt(60));
        rotateCmd = null;
        String here = bot.player().getWorld().getName();
        com.dex.genbots.bot.Role role = bot.role();
        boolean clanAway = role == com.dex.genbots.bot.Role.CLAN && plugin.clans() != null && plugin.clans().away(bot);
        // owner 08/12: died in the warzone, back to the warzone (roaming fighters; clan bots while their warzone
        // trip lasts); spawn bots and clan bots at home stay
        if (diedIn != null && !diedIn.equals(here) && (role == com.dex.genbots.bot.Role.ROAM || clanAway)) {
            double roll = clanAway ? 0 : r.nextDouble();
            Settings.WorldRule back = cfg().rule(diedIn);
            if (roll < cfg().rotateBack && back != null && back.enterCommand() != null && !back.enterCommand().isBlank()) {
                rotateCmd = back.enterCommand();
                rotateAt = System.currentTimeMillis() + (4 + r.nextInt(12)) * 1000L;
            } else if (roll < cfg().rotateBack + cfg().rotateLeave) {
                bot.sessionEnd(System.currentTimeMillis() + (40 + r.nextInt(140)) * 1000L);
            }
        }
        diedIn = null;
    }

    /** Killed someone: picks up what is worth it around there for a while. */
    public void onKill(Location at) {
        lootFrom = at.clone();
        lootUntil = System.currentTimeMillis() + 20_000L;
    }

    public void onWorldChanged() {
        cancelMission();
        stopNav();
        fighter.stop();
        switchTo = null;
        set(State.IDLE, 20 + r.nextInt(40));
        scheduleSwitch();
    }

    /** {@code /gb route test}: run this route now. */
    public void test(Route route) {
        fighter.stop();
        stopNav();
        set(State.TEST, 0);
        goTo(new Location(bot.player().getWorld(), route.first().x(), route.first().y(), route.first().z()), 0.8,
                null, () -> {
                    runner = new RouteRunner(route, cfg().turnRate);
                    routeFails = 0;
                });
    }

    // ---- tick ---------------------------------------------------------------------------------------------------

    public void tick() {
        Player p = bot.player();
        Input in = bot.input();
        stateTicks++;
        if (state == State.DEAD || p.isDead()) {
            in.clearMove();
            return;
        }
        if (cfg().keepFed && stateTicks % 100 == 0 && p.getFoodLevel() < 18) {
            p.setFoodLevel(20);
            p.setSaturation(Math.max(p.getSaturation(), 5f));
        }
        if (fighter.tick()) return;
        if (begTick(p, in)) return;
        if (climbTick(p, in)) return;
        if (state == State.FLEE) {
            fleeTick(p, in);
            return;
        }
        if (state == State.WANDER || state == State.GOTO) checkStuck(p);
        switch (state) {
            case IDLE -> idle(p);
            case AFK -> {
                standStill(in);
                if (afkStill) {
                    // really away: the head stays where it was
                    in.yaw = turner.yaw(in.yaw, lookYaw, 0.5f);
                    in.pitch = turner.pitch(in.pitch, lookPitch, 0.5f);
                } else {
                    look(p, in);
                    fidget(in);
                }
                if (stateTicks > until) set(State.IDLE, 0);
            }
            case FARM -> {
                standStill(in);
                look(p, in);
                fidget(in);
                if (r.nextDouble() < cfg().farmSwingChance / 2) bot.body().swing();
                if (stateTicks > until) set(State.IDLE, 0);
            }
            case WANDER, GOTO, TEST -> {
                Mover.Status s = tickNav();
                if (s == Mover.Status.DONE) stuck = 0;
                if (s == Mover.Status.FAILED && mission && state == State.GOTO) {
                    // a leg failed: another spot on the way
                    navFailsInRow++;
                    nextLeg();
                    return;
                }
                if (s != Mover.Status.RUNNING) {
                    if (state == State.TEST) set(State.AFK, 100);
                    else if (s == Mover.Status.FAILED) {
                        set(State.IDLE, 20);
                        if (++stuck >= cfg().unstuckAfter && cfg().unstuckAfter > 0) unstuck(p);
                    }
                }
                if (stateTicks > 20 * 120) {
                    stopNav();
                    set(State.IDLE, 0);
                }
            }
            case SWITCH -> {
                standStill(in);
                look(p, in);
                if (stateTicks > 20 * 12) {
                    // the command did not move it (warmup, blocked...): go there directly or forget it
                    World w = switchTo == null ? null : Bukkit.getWorld(switchTo);
                    if (w != null && cfg().switchFallbackTeleport && !fighter.recentlyFought(30)) {
                        Location to = plugin.spawnOf(w);
                        if (to != null) p.teleport(to);
                    }
                    switchTo = null;
                    set(State.IDLE, 20);
                }
            }
            default -> set(State.IDLE, 0);
        }
    }

    private void idle(Player p) {
        Input in = bot.input();
        standStill(in);
        look(p, in);
        if (stateTicks < until) return;
        if (rotateCmd != null && System.currentTimeMillis() >= rotateAt) {
            String cmd = rotateCmd;
            rotateCmd = null;
            if (!fighter.recentlyFought(15)) {
                switchTo = null;
                set(State.SWITCH, 0);
                p.performCommand(cmd.startsWith("/") ? cmd.substring(1) : cmd);
                return;
            }
        }
        if (loot(p)) return;
        if (repairNow(p)) return;
        // owner 08/12: spawn bots stay at the spawn; only roaming fighters wander from world to world (clan bots
        // are moved by their clan life: base, warzone map generators)
        if (bot.role() == com.dex.genbots.bot.Role.SPAWN_AFK) {
            spawnAfk(p);
            return;
        }
        if (bot.role() == com.dex.genbots.bot.Role.CLAN && baseAfk(p)) return;
        if (bot.role() == com.dex.genbots.bot.Role.ROAM && maybeSwitchWorld(p)) return;
        Settings.WorldRule rule = cfg().rule(p.getWorld().getName());
        if (inSafeSpot(p)) {
            leaveSafeSpot(p, rule);
            return;
        }
        Settings.Behaviour b = rule == null ? Settings.Behaviour.AFK : rule.pick(r);
        switch (b) {
            case FARM -> {
                Points.Point pt = plugin.points().random(p.getWorld().getName(), Points.Type.FARM, r);
                if (pt == null) {
                    wander(p, rule);
                    return;
                }
                set(State.GOTO, 0);
                destPoint = pt;
                goTo(pt.location(p.getWorld()), 1.2, pt, () -> {
                    set(State.FARM, cfg().farmSeconds.roll(r) * 20);
                    lookYaw = pt.yaw() + (r.nextFloat() - 0.5f) * 40f;
                });
            }
            case WANDER -> {
                if (!visitNpc(p)) wander(p, rule);
            }
            default -> {
                // where bots fight: some stand about the world's (bot) spawn, a few to a spot (warzone spawn)
                // (not Main: its spawn is for the spawn bots, fighters keep away from it)
                Location ws = plugin.spawnOf(p.getWorld());
                boolean warzoneLike = rule != null && rule.combat() != Settings.CombatMode.OFF
                        && cfg().fightMinDistance.getOrDefault(p.getWorld().getName(), 0) == 0;
                if (warzoneLike && ws != null && r.nextDouble() < 0.6) {
                    Location to = spreadSpot(ws, 10);
                    if (to != null) {
                        set(State.WANDER, 0);
                        destPoint = null;
                        goTo(to, 1.5, null, () -> set(State.AFK, cfg().afkSeconds.roll(r) * 20));
                        return;
                    }
                }
                if (visitNpc(p)) return;
                Points.Point pt = plugin.points().random(p.getWorld().getName(), Points.Type.AFK, r);
                if (pt != null && botsNear(pt.location(p.getWorld()), 4) >= cfg().crowdMax) pt = null;
                if (pt == null && botsNear(p.getLocation(), 4) >= cfg().crowdMax) {
                    wander(p, rule);
                    return;
                }
                if (pt != null && pt.location(p.getWorld()).distanceSquared(p.getLocation()) > 9) {
                    set(State.GOTO, 0);
                    destPoint = pt;
                    goTo(pt.location(p.getWorld()), 1.5, pt, () -> set(State.AFK, cfg().afkSeconds.roll(r) * 20));
                } else {
                    set(State.AFK, cfg().afkSeconds.roll(r) * 20);
                }
            }
        }
    }

    private long homeCmdAt;
    private long insideTryAt;

    /**
     * A clan bot with a base (owner 08/12): home with /clan home, then AFK inside the wall by the core, now and then
     * a few steps or a look around. False when it has no base or is off to the warzone (then it lives as before).
     */
    private boolean baseAfk(Player p) {
        com.dex.genbots.social.ClanLife clans = plugin.clans();
        if (clans == null || clans.away(bot) || clans.working(bot)) return false;
        Location core = clans.baseOf(bot);
        if (core == null) return false;
        long now = System.currentTimeMillis();
        if (p.getWorld() != core.getWorld() || p.getLocation().distanceSquared(core) > 24 * 24) {
            if (now - homeCmdAt > 30_000L) {
                homeCmdAt = now;
                p.performCommand("clan home");
            }
            // the teleport may wait a few seconds
            set(State.AFK, 100);
            return true;
        }
        Location me = p.getLocation();
        double flat = Math.pow(me.getX() - (core.getX() + 0.5), 2) + Math.pow(me.getZ() - (core.getZ() + 0.5), 2);
        if (flat > 2.2 * 2.2 && now - insideTryAt > 60_000L) {
            insideTryAt = now;
            Location to = clans.afkSpot(core);
            if (to != null) {
                set(State.WANDER, 0);
                destPoint = null;
                goTo(to, 0.6, null, () -> set(State.AFK, cfg().afkSeconds.roll(r) * 40));
                return true;
            }
        }
        if (r.nextDouble() < 0.2) {
            Location to = clans.afkSpot(core);
            if (to != null && flat <= 2.2 * 2.2) {
                set(State.WANDER, 0);
                destPoint = null;
                goTo(to, 0.6, null, () -> set(State.AFK, cfg().afkSeconds.roll(r) * 40));
                return true;
            }
        }
        // long AFK by the core, as players leave their account at the base
        set(r.nextDouble() < 0.25 ? State.FARM : State.AFK, cfg().afkSeconds.roll(r) * 40);
        return true;
    }

    /** Walks a short way, exactly (within {@code reach}); for the base, where a few blocks matter. */
    public void walkTo(Location to, double reach, Runnable onArrive) {
        if (to.getWorld() != bot.player().getWorld()) return;
        cancelMission();
        set(State.GOTO, 0);
        goTo(to, reach, null, onArrive);
    }

    /** A spawn bot: back to the spawn world, then about the spawn: standing, a few steps, an NPC now and then. */
    private void spawnAfk(Player p) {
        World home = Bukkit.getWorld(cfg().spawnWorld);
        if (home != null && p.getWorld() != home) {
            Settings.WorldRule rule = cfg().rule(home.getName());
            String cmd = rule == null || rule.enterCommand() == null || rule.enterCommand().isBlank() ? "spawn" : rule.enterCommand();
            switchTo = home.getName();
            set(State.SWITCH, 0);
            p.performCommand(cmd.startsWith("/") ? cmd.substring(1) : cmd);
            return;
        }
        Location spawn = plugin.spawnOf(p.getWorld());
        double roll = r.nextDouble();
        boolean crowded = botsNear(p.getLocation(), 4) >= cfg().crowdMax;
        if (spawn != null && (crowded || spawn.distanceSquared(p.getLocation()) > 18 * 18 || roll < 0.3)) {
            Location to = spreadSpot(spawn, 16);
            if (to != null) {
                set(State.WANDER, 0);
                destPoint = null;
                goTo(to, 1.2, null, () -> set(State.AFK, cfg().afkSeconds.roll(r) * 20));
                return;
            }
        }
        if (roll < 0.4 && visitNpc(p)) return;
        set(State.AFK, cfg().afkSeconds.roll(r) * 20);
    }

    /** Other bots standing within {@code radius} of this spot. */
    private int botsNear(Location at, double radius) {
        int n = 0;
        double r2 = radius * radius;
        for (com.dex.genbots.bot.Bot o : plugin.manager().bots()) {
            if (o == bot || !o.body().placed()) continue;
            Location l = o.player().getLocation();
            if (l.getWorld() == at.getWorld() && l.distanceSquared(at) <= r2) n++;
        }
        return n;
    }

    /** A spot about {@code center} with few bots (owner 08/12: 2-3 bots to a spot at most, spread out). */
    private Location spreadSpot(Location center, int radius) {
        Location best = null;
        int bestN = Integer.MAX_VALUE;
        for (int i = 0; i < 8; i++) {
            Location c = plugin.pathfinder().randomSpot(center, radius, r);
            if (c == null) continue;
            int n = botsNear(c, 4);
            if (n < cfg().crowdMax - 1) return c;
            if (n < bestN) {
                bestN = n;
                best = c;
            }
        }
        return best;
    }

    /** Where bots fight: far enough from the world's spawn (Main: not by the 3x3 spawn cubes). */
    private boolean farFromSpawn(Location at) {
        int min = cfg().fightMinDistance.getOrDefault(at.getWorld().getName(), 0);
        if (min <= 0) return true;
        Location spawn = at.getWorld().getSpawnLocation();
        double dx = at.getX() - spawn.getX(), dz = at.getZ() - spawn.getZ();
        return dx * dx + dz * dz >= (double) min * min;
    }

    private void wander(Player p, Settings.WorldRule rule) {
        int radius = rule == null ? 16 : rule.wanderRadius();
        Location center;
        Points.Point walk = plugin.points().random(p.getWorld().getName(), Points.Type.WALK, r);
        if (walk != null && r.nextBoolean()) {
            center = walk.location(p.getWorld());
            radius = Math.min(radius, 6);
        } else {
            Location spawn = plugin.spawnOf(p.getWorld());
            // around the world's spawn when near it (Main), else around where it is; where bots fight, never
            // around the spawn (a no-PvP area: the bots would stay where nobody can hit them)
            boolean fights = plugin.combatMode(p.getLocation()) != Settings.CombatMode.OFF;
            // where bots fight they roam the whole area, not a ring around the spawn
            if (fights) radius = Math.max(radius, 40);
            center = !fights && spawn != null && spawn.distanceSquared(p.getLocation()) < (double) radius * radius * 4
                    ? spawn : p.getLocation();
        }
        Location to = null;
        boolean fightsHere = plugin.combatMode(p.getLocation()) != Settings.CombatMode.OFF;
        for (int i = 0; i < (fightsHere ? 6 : 1); i++) {
            Location c = plugin.pathfinder().randomSpot(center, radius, r);
            if (c == null) continue;
            to = c;
            // owner 08/12: fights away from the spawn cubes, out to far places too
            if (!fightsHere || farFromSpawn(c)) break;
        }
        if (to == null) {
            set(State.AFK, cfg().afkSeconds.roll(r) * 10);
            return;
        }
        if (fightsHere && !farFromSpawn(to) && !farFromSpawn(p.getLocation())) {
            leaveSafeSpot(p, rule);
            return;
        }
        set(State.WANDER, 0);
        destPoint = null;
        goTo(to, 1.2, null, () -> set(State.AFK, 40 + r.nextInt(200)));
    }

    /**
     * Standing where nobody may fight (GenCombat: spawn safe zone such as outpost_spawn, a no-PvP region) in a world
     * where bots fight: they walk out, like players leaving spawn for the arena.
     */
    private boolean inSafeSpot(Player p) {
        if (plugin.combatMode(p.getLocation()) == Settings.CombatMode.OFF) return false;
        try {
            return !com.dex.gencore.api.GenMenuApi.pvpAllowed(p, p);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Walks away from the world's spawn: the farthest of a few reachable spots around. */
    private void leaveSafeSpot(Player p, Settings.WorldRule rule) {
        int radius = Math.max(20, (rule == null ? 16 : rule.wanderRadius()) * 2);
        Location spawn = plugin.spawnOf(p.getWorld());
        Location from = spawn != null ? spawn : p.getLocation();
        Location best = null;
        double bestD = -1;
        for (int i = 0; i < 6; i++) {
            Location c = plugin.pathfinder().randomSpot(p.getLocation(), radius, r);
            if (c == null) continue;
            double d = c.distanceSquared(from);
            if (d > bestD) {
                bestD = d;
                best = c;
            }
        }
        if (best == null) {
            wander(p, rule);
            return;
        }
        set(State.WANDER, 0);
        destPoint = null;
        goTo(best, 1.5, null, () -> set(State.IDLE, 10 + r.nextInt(30)));
    }

    /** Nowhere to go from here (no way down from a platform): to the bot spawn of the world, when one is set. */
    private void unstuck(Player p) {
        stuck = 0;
        Settings.WorldRule rule = cfg().rule(p.getWorld().getName());
        if (rule == null || rule.spawn() == null || rule.spawn().isBlank() || fighter.recentlyFought(30)) return;
        Location to = plugin.spawnOf(p.getWorld());
        if (to != null && to.distanceSquared(p.getLocation()) > 100) p.teleport(to);
    }

    private void scheduleSwitch() {
        nextSwitchCheck = System.currentTimeMillis() + cfg().switchEveryMinutes.roll(r) * 60_000L;
    }

    private boolean maybeSwitchWorld(Player p) {
        if (!cfg().switchEnabled || System.currentTimeMillis() < nextSwitchCheck) return false;
        scheduleSwitch();
        if (fighter.recentlyFought(30) || r.nextDouble() >= cfg().switchChance) return false;
        Settings.WorldRule target = null;
        int total = 0;
        for (Settings.WorldRule w : cfg().worlds.values()) {
            if (w.name().equals(p.getWorld().getName()) || w.weight() <= 0 || Bukkit.getWorld(w.name()) == null) continue;
            total += w.weight();
        }
        if (total <= 0) return false;
        int roll = r.nextInt(total);
        for (Settings.WorldRule w : cfg().worlds.values()) {
            if (w.name().equals(p.getWorld().getName()) || w.weight() <= 0 || Bukkit.getWorld(w.name()) == null) continue;
            roll -= w.weight();
            if (roll < 0) {
                target = w;
                break;
            }
        }
        if (target == null) return false;
        switchTo = target.name();
        set(State.SWITCH, 0);
        String cmd = target.enterCommand();
        if (cmd != null && !cmd.isBlank()) {
            p.performCommand(cmd.startsWith("/") ? cmd.substring(1) : cmd);
        }
        return true;
    }

    /** Runs away from {@code from} for a while (low health, hit where it does not fight). */
    public void flee(Location from, int seconds) {
        flee(null, from, seconds, false);
    }

    public void flee(Location from, int seconds, boolean fromPlayer) {
        flee(null, from, seconds, fromPlayer);
    }

    /**
     * Runs from {@code threat} (or the spot {@code from}): picks the best of a few places away from it (open ground,
     * no dead end, not past the threat) and goes there for real, sprinting and jumping; while a way is searched, or
     * when none is found, it keeps running in the open direction away from the threat instead of standing.
     * {@code fromPlayer}: hit by a player: mostly keeps running when hit again.
     */
    public void flee(Player threat, Location from, int seconds, boolean fromPlayer) {
        cancelMission();
        stopNav();
        set(State.FLEE, seconds * 20);
        fleeJump = true;
        fleeFromPlayer = fromPlayer;
        fleeThreat = threat;
        fleeFromLoc = from.clone();
        trail.clear();
        planFlee();
    }

    private Location threatLoc() {
        Player t = fleeThreat;
        if (t != null && t.isOnline() && !t.isDead() && t.getWorld() == bot.player().getWorld()) return t.getLocation();
        return fleeFromLoc;
    }

    private void planFlee() {
        Location th = threatLoc();
        if (th == null || th.getWorld() != bot.player().getWorld()) {
            set(State.IDLE, 10);
            return;
        }
        fleeSpots = Escape.spots(bot.player().getLocation(), th, plugin.points(), r, 5);
        fleeSpot = 0;
        nextFleeSpot();
    }

    private void nextFleeSpot() {
        if (fleeSpot >= fleeSpots.size()) {
            stopNav();
            return;
        }
        Location to = fleeSpots.get(fleeSpot++);
        goTo(to, 2.0, null, () -> {
            // there: still chased? run on, else catch the breath
            Location th = threatLoc();
            if (state == State.FLEE && stateTicks < until && th != null
                    && th.distanceSquared(bot.player().getLocation()) < 14 * 14) {
                planFlee();
            } else {
                set(State.IDLE, 20 + r.nextInt(40));
            }
        });
    }

    private void fleeTick(Player p, Input in) {
        if (stateTicks > until) {
            stopNav();
            set(State.IDLE, 10);
            return;
        }
        if (mover != null || job != null || runner != null) {
            if (mover != null) mover.hurry(true);
            Mover.Status s = tickNav();
            if (s == Mover.Status.FAILED) nextFleeSpot();
            if (state != State.FLEE) return;
            if (mover == null && runner == null) directFlee(p, in);
        } else {
            directFlee(p, in);
        }
        if (checkStuck(p)) {
            stopNav();
            if (fleeSpot < fleeSpots.size()) nextFleeSpot();
            else planFlee();
        }
        glance(in);
    }

    /** Running with no path: the open direction away from the threat, zigzagging a little, jumping as it lands. */
    private void directFlee(Player p, Input in) {
        Location me = p.getLocation();
        Location th = threatLoc();
        if (th == null) return;
        float away = Angles.yawTo(th.getX(), th.getZ(), me.getX(), me.getZ());
        if (--zigTicks <= 0) {
            zigTicks = 15 + r.nextInt(25);
            zigOff = r.nextDouble() < style().zigzag() ? (r.nextBoolean() ? 1 : -1) * (10f + r.nextFloat() * 20f) : 0f;
        }
        if (--steerCheck <= 0 || steer == null) {
            steerCheck = 4;
            steer = Escape.steer(me, away + zigOff, plugin.points());
        }
        boolean ground = bot.body().onGround();
        boolean landed = ground && !wasGround;
        wasGround = ground;
        if (steer == null) {
            // boxed in: turn around and look for a way out
            in.clearMove();
            in.yaw = turner.yaw(in.yaw, away + 180f, 1.5f);
            if (ground && r.nextDouble() < 0.1) in.jump = true;
            return;
        }
        in.yaw = turner.yaw(in.yaw, steer.yaw(), 1.8f);
        Mover.keys(in, steer.yaw());
        in.sprint = true;
        in.jump = false;
        if (ground && (steer.jump() || bot.body().horizontalCollision())) in.jump = true;
        if (landed || !hop) hop = r.nextDouble() < Math.max(0.8, style().bhop());
        if (ground && hop && Math.abs(Angles.wrap(steer.yaw() - in.yaw)) < 20f) in.jump = true;
        if (bot.body().inWater()) in.jump = true;
    }

    /** Now and then a quick look aside while running (not a full turn: it keeps sprinting). */
    private void glance(Input in) {
        if (glanceTicks > 0) {
            glanceTicks--;
            in.yaw = Angles.wrap(in.yaw + glanceOff / 6f);
            if (glanceTicks == 0) glanceOff = 0;
            return;
        }
        if (r.nextDouble() < style().glance() / 4) {
            glanceTicks = 6;
            glanceOff = (r.nextBoolean() ? 1 : -1) * (25f + r.nextFloat() * 15f);
        }
    }

    /**
     * True when it should be moving but stayed within 1.5 blocks for 4 seconds (circling, stuck on a step): the
     * caller drops the way and picks another. WANDER / GOTO: back to IDLE (it chooses something else).
     */
    private boolean checkStuck(Player p) {
        if (stateTicks % 20 != 0) return false;
        Location l = p.getLocation();
        trail.addLast(new double[] {l.getX(), l.getY(), l.getZ()});
        while (trail.size() > 4) trail.pollFirst();
        if (trail.size() < 4 || stateTicks < 80) return false;
        double minX = 1e9, maxX = -1e9, minZ = 1e9, maxZ = -1e9;
        for (double[] t : trail) {
            minX = Math.min(minX, t[0]);
            maxX = Math.max(maxX, t[0]);
            minZ = Math.min(minZ, t[2]);
            maxZ = Math.max(maxZ, t[2]);
        }
        if (maxX - minX > 1.5 || maxZ - minZ > 1.5) return false;
        trail.clear();
        if (state == State.GOTO && dest != null && dest.getY() - l.getY() >= 2 && startClimb(p, dest)) {
            stopNav();
            return false;
        }
        if (mission && state == State.GOTO) {
            stopNav();
            navFailsInRow++;
            nextLeg();
            return false;
        }
        if (state == State.WANDER || state == State.GOTO) {
            stopNav();
            set(State.IDLE, 10 + r.nextInt(20));
            stuck++;
            return false;
        }
        return true;
    }

    // ---- climbing (stuck below the target): ladders on a wall, else a scaffolding column, as players do -------------
    // Only utility items go anywhere on the base map (GenCore cube.place-anywhere), so no plain blocks.

    private enum Climb { NONE, LADDER, SCAFFOLD_BUILD, SCAFFOLD_UP }

    private Climb climb = Climb.NONE;
    private org.bukkit.block.BlockFace climbDir;
    private org.bukkit.block.Block climbCol;
    private int climbTop;
    private int climbPlaced;
    private int climbHeight;
    private int climbTicks;
    private boolean climbBack;
    private long noLadderUntil;

    private boolean startClimb(Player p, Location target) {
        if (climb != Climb.NONE) return true;
        org.bukkit.block.BlockFace dir = cardinal(Angles.yawTo(p.getLocation().getX(), p.getLocation().getZ(),
                target.getX(), target.getZ()));
        org.bukkit.block.Block feet = p.getLocation().getBlock();
        org.bukkit.block.Block wall = feet.getRelative(dir);
        climbTop = target.getBlockY();
        climbTicks = 0;
        climbDir = dir;
        int ladder = slotOf(p, org.bukkit.Material.LADDER);
        if (ladder >= 0 && System.currentTimeMillis() > noLadderUntil && wall.getType().isSolid() && wall.getRelative(org.bukkit.block.BlockFace.UP).getType().isSolid()
                && feet.getType().isAir()) {
            p.getInventory().setHeldItemSlot(ladder);
            climbCol = feet;
            climbPlaced = feet.getY() - 1;
            climbBack = true;
            climb = Climb.LADDER;
            return true;
        }
        int scaffold = slotOf(p, org.bukkit.Material.SCAFFOLDING);
        org.bukkit.block.Block front = wall;
        if (scaffold < 0 || !front.getType().isAir() || !front.getRelative(org.bukkit.block.BlockFace.UP).getType().isAir()) {
            front = null;
            // the side ways: a free spot next to the bot for the column
            if (scaffold >= 0) {
                for (org.bukkit.block.BlockFace f : new org.bukkit.block.BlockFace[] {org.bukkit.block.BlockFace.NORTH,
                        org.bukkit.block.BlockFace.EAST, org.bukkit.block.BlockFace.SOUTH, org.bukkit.block.BlockFace.WEST}) {
                    org.bukkit.block.Block c = feet.getRelative(f);
                    if (c.getType().isAir() && c.getRelative(org.bukkit.block.BlockFace.UP).getType().isAir()
                            && c.getRelative(org.bukkit.block.BlockFace.DOWN).getType().isSolid()) {
                        front = c;
                        climbDir = f;
                        break;
                    }
                }
            }
            if (front == null) return false;
        }
        if (!front.getRelative(org.bukkit.block.BlockFace.DOWN).getType().isSolid()) return false;
        p.getInventory().setHeldItemSlot(scaffold);
        climbCol = front;
        climbHeight = Math.min(10, Math.max(2, climbTop - front.getY() + 1));
        climbPlaced = 0;
        climb = Climb.SCAFFOLD_BUILD;
        return true;
    }

    private static org.bukkit.block.BlockFace cardinal(float yaw) {
        float y = Angles.wrap(yaw);
        if (y >= -45f && y < 45f) return org.bukkit.block.BlockFace.SOUTH;
        if (y >= 45f && y < 135f) return org.bukkit.block.BlockFace.WEST;
        if (y >= -135f && y < -45f) return org.bukkit.block.BlockFace.EAST;
        return org.bukkit.block.BlockFace.NORTH;
    }

    private static float yawOf(org.bukkit.block.BlockFace f) {
        return switch (f) {
            case SOUTH -> 0f;
            case WEST -> 90f;
            case NORTH -> 180f;
            default -> -90f;
        };
    }

    private static int slotOf(Player p, org.bukkit.Material m) {
        org.bukkit.inventory.PlayerInventory inv = p.getInventory();
        for (int i = 0; i < 9; i++) {
            org.bukkit.inventory.ItemStack it = inv.getItem(i);
            if (it != null && it.getType() == m) return i;
        }
        for (int i = 9; i < 36; i++) {
            org.bukkit.inventory.ItemStack it = inv.getItem(i);
            if (it == null || it.getType() != m) continue;
            // to the hotbar, as a player drags it down
            int to = 8;
            inv.setItem(i, inv.getItem(to));
            inv.setItem(to, it);
            return to;
        }
        return -1;
    }

    private void endClimb() {
        climb = Climb.NONE;
        if (mission) nextLeg();
        else set(State.IDLE, 10 + r.nextInt(20));
    }

    /** Ladders did not go up here: no ladders for a while, the next try is scaffolding. */
    private boolean ladderFailed() {
        climb = Climb.NONE;
        noLadderUntil = System.currentTimeMillis() + 60_000L;
        return false;
    }

    private boolean climbTick(Player p, Input in) {
        if (climb == Climb.NONE) return false;
        in.clearMove();
        if (++climbTicks > 400) {
            climb = Climb.NONE;
            return false;
        }
        Location l = p.getLocation();
        float face = yawOf(climbDir);
        switch (climb) {
            case LADDER -> {
                if (p.getInventory().getItemInMainHand().getType() != org.bukkit.Material.LADDER) {
                    int s = slotOf(p, org.bukkit.Material.LADDER);
                    if (s < 0) {
                        climb = Climb.NONE;
                        return false;
                    }
                    p.getInventory().setHeldItemSlot(s);
                }
                in.yaw = turner.yaw(in.yaw, face, 2f);
                boolean inCell = l.getBlockX() == climbCol.getX() && l.getBlockZ() == climbCol.getZ();
                if (climbBack) {
                    // a step back from the wall first: a ladder does not go where the body touches it
                    if (inCell) {
                        in.forward = -1f;
                        if (climbTicks > 40) return ladderFailed();
                        return true;
                    }
                    climbBack = false;
                }
                // a ladder on the wall a step above the last one: in reach and not where the body is
                int next = climbPlaced + 1;
                org.bukkit.block.Block cell = climbCol.getWorld().getBlockAt(climbCol.getX(), next, climbCol.getZ());
                org.bukkit.block.Block wall = cell.getRelative(climbDir);
                boolean wallThere = wall.getType().isSolid();
                if (wallThere && next <= l.getY() + 2.5 && (!inCell || next >= l.getY() + 1.85) && climbTicks % 4 == 0) {
                    in.pitch = turner.pitch(in.pitch, next < l.getY() + 1 ? 30f : -30f, 2f);
                    if (cell.getType() == org.bukkit.Material.LADDER || cell.getType().isAir()
                            && bot.body().useOn(wall, climbDir.getOppositeFace())) {
                        climbPlaced = next;
                    } else if (!cell.getType().isAir()) {
                        climbPlaced = next;
                    } else if (climbPlaced < climbCol.getY() + 1 || climbPlaced < l.getBlockY()) {
                        return ladderFailed();
                    }
                } else {
                    in.pitch = turner.pitch(in.pitch, -25f, 2f);
                }
                // walk in once the first two are up, then forward + jump climbs
                boolean ready = climbPlaced >= climbCol.getY() + 1;
                in.forward = ready ? 1f : 0f;
                in.jump = ready && inCell && climbPlaced >= l.getBlockY();
                // over the top of the wall (or as high as the target): done
                if (l.getBlockY() >= climbTop || (!wallThere && ((org.bukkit.entity.Entity) p).isOnGround()
                        && l.getBlockY() > climbCol.getY())) {
                    endClimb();
                    return false;
                }
                return true;
            }
            case SCAFFOLD_BUILD -> {
                Location c = climbCol.getLocation().add(0.5, 0, 0.5);
                in.yaw = turner.yaw(in.yaw, Angles.yawTo(l.getX(), l.getZ(), c.getX(), c.getZ()), 2f);
                in.pitch = turner.pitch(in.pitch, 55f, 2f);
                if (climbTicks % 5 != 0) return true;
                boolean ok;
                if (climbPlaced == 0) {
                    ok = climbCol.getType() == org.bukkit.Material.SCAFFOLDING
                            || bot.body().useOn(climbCol.getRelative(org.bukkit.block.BlockFace.DOWN), org.bukkit.block.BlockFace.UP);
                } else {
                    // clicking the column with scaffolding in hand puts one more on its top
                    ok = bot.body().useOn(climbCol, org.bukkit.block.BlockFace.UP);
                }
                if (!ok) {
                    if (climbPlaced == 0) {
                        climb = Climb.NONE;
                        return false;
                    }
                    climb = Climb.SCAFFOLD_UP;
                    return true;
                }
                if (++climbPlaced >= climbHeight || slotOf(p, org.bukkit.Material.SCAFFOLDING) < 0) climb = Climb.SCAFFOLD_UP;
                return true;
            }
            case SCAFFOLD_UP -> {
                Location c = climbCol.getLocation().add(0.5, 0, 0.5);
                double dx = c.getX() - l.getX();
                double dz = c.getZ() - l.getZ();
                boolean inside = dx * dx + dz * dz < 0.12;
                org.bukkit.block.Block at = l.getBlock();
                int top = climbCol.getY() + climbPlaced;
                if (!inside && l.getBlockY() < top) {
                    // into the column
                    in.yaw = turner.yaw(in.yaw, Angles.yawTo(l.getX(), l.getZ(), c.getX(), c.getZ()), 2f);
                    in.pitch = turner.pitch(in.pitch, 10f, 2f);
                    in.forward = (float) Math.min(1.0, Math.sqrt(dx * dx + dz * dz) * 2 + 0.2);
                    if (((org.bukkit.entity.Entity) p).isOnGround() && at.getType() != org.bukkit.Material.SCAFFOLDING
                            && climbTicks % 10 == 0) {
                        in.jump = true;
                    }
                    return true;
                }
                in.pitch = turner.pitch(in.pitch, -20f, 2f);
                if (l.getBlockY() < top) {
                    // jump held inside scaffolding climbs it
                    in.jump = true;
                    return true;
                }
                // on the top: step off toward the target
                if (dest != null) in.yaw = turner.yaw(in.yaw, Angles.yawTo(l.getX(), l.getZ(), dest.getX(), dest.getZ()), 2f);
                endClimb();
                return false;
            }
            default -> {
                return false;
            }
        }
    }

    // ---- navigation ---------------------------------------------------------------------------------------------

    private void stopNav() {
        if (job != null) job.cancel();
        job = null;
        mover = null;
        runner = null;
        routeAfter = null;
        arrived = null;
        navFails = 0;
    }

    /** Walks to {@code to}; {@code point}: the farm / afk point it goes to (its recorded routes help). */
    private void goTo(Location to, double reach, Points.Point point, Runnable onArrive) {
        stopNav();
        dest = to;
        destPoint = point;
        arrived = onArrive;
        search(reach);
    }

    private void search(double reach) {
        Location from = bot.player().getLocation();
        if (job != null) job.cancel();
        job = plugin.pathfinder().find(from, dest, reach, j -> {
            if (j != job) return;
            job = null;
            if (j.state() == PathJob.State.FOUND) {
                Persona pe = bot.persona();
                mover = new Mover(j.path(), from, cfg().failChance, turner, pe.sprint() || r.nextDouble() < 0.5, r);
                if (state == State.FLEE) mover.hurry(true);
            } else {
                noWay();
            }
        });
        if (job == null) noWay();
    }

    /** No path found: a recorded route to the point, or give up. */
    private void noWay() {
        mover = null;
        if (destPoint != null && routeAfter == null && runner == null) {
            List<Route> routes = plugin.routes().to(destPoint.name());
            routes.removeIf(rt -> !rt.world().equals(bot.player().getWorld().getName()));
            if (!routes.isEmpty()) {
                Route rt = routes.get(r.nextInt(routes.size()));
                routeAfter = rt;
                Location start = new Location(bot.player().getWorld(), rt.first().x(), rt.first().y(), rt.first().z());
                Location real = dest;
                dest = start;
                search(0.8);
                dest = real;
                return;
            }
        }
        navFails = 99;
    }

    /** RUNNING while walking / waiting for a path; DONE on arrival; FAILED when it gave up. */
    private Mover.Status tickNav() {
        Input in = bot.input();
        Player p = bot.player();
        if (navFails >= 99) {
            stopNav();
            in.clearMove();
            return Mover.Status.FAILED;
        }
        if (runner != null) {
            Mover.Status s = runner.tick(bot.body(), p.getLocation(), in);
            if (s == Mover.Status.DONE) {
                runner = null;
                return arrive();
            }
            if (s == Mover.Status.FAILED) {
                Route rt = runner.route();
                runner = null;
                if (++routeFails > 3) {
                    navFails = 99;
                    return Mover.Status.RUNNING;
                }
                // fell: back to the start of the route
                routeAfter = rt;
                Location real = dest;
                dest = new Location(p.getWorld(), rt.first().x(), rt.first().y(), rt.first().z());
                search(0.8);
                dest = real;
            }
            return Mover.Status.RUNNING;
        }
        if (mover != null) {
            Mover.Status s = mover.tick(bot.body(), p.getLocation(), in);
            if (s == Mover.Status.DONE) {
                mover = null;
                if (routeAfter != null) {
                    runner = new RouteRunner(routeAfter, Math.max(bot.persona().turnRate(), cfg().turnRate));
                    routeAfter = null;
                    return Mover.Status.RUNNING;
                }
                return arrive();
            }
            if (s == Mover.Status.FAILED) {
                mover = null;
                if (++navFails > 4) {
                    navFails = 99;
                    return Mover.Status.RUNNING;
                }
                if (routeAfter != null) {
                    Location real = dest;
                    dest = new Location(p.getWorld(), routeAfter.first().x(), routeAfter.first().y(),
                            routeAfter.first().z());
                    search(0.8);
                    dest = real;
                } else {
                    search(1.2);
                }
            }
            return Mover.Status.RUNNING;
        }
        // waiting for the search: stand and look around
        standStill(in);
        look(p, in);
        return Mover.Status.RUNNING;
    }

    private Mover.Status arrive() {
        Runnable a = arrived;
        stopNav();
        if (a != null) a.run();
        return Mover.Status.DONE;
    }

    // ---- standing around ----------------------------------------------------------------------------------------

    private void standStill(Input in) {
        in.clearMove();
        if (bot.body().inWater()) in.jump = true;
    }

    /** Looks at someone near now and then, else around; turns the head like a hand on a mouse. */
    void look(Player p, Input in) {
        if (--nextLook <= 0) {
            nextLook = 40 + r.nextInt(140);
            lookAt = null;
            if (r.nextDouble() < 0.6) lookAt = nearestPlayer(p, cfg().lookRadius);
            if (lookAt == null) {
                lookYaw = Angles.wrap(lookYaw + (r.nextFloat() - 0.5f) * 140f);
                lookPitch = -8f + r.nextFloat() * 28f;
            }
        }
        if (lookAt != null && lookAt.isOnline() && lookAt.getWorld() == p.getWorld()) {
            Location me = p.getEyeLocation();
            Location him = lookAt.getEyeLocation();
            if (me.distanceSquared(him) < (double) cfg().lookRadius * cfg().lookRadius * 1.5) {
                lookYaw = Angles.yawTo(me.getX(), me.getZ(), him.getX(), him.getZ());
                lookPitch = Angles.pitchTo(him.getX() - me.getX(), him.getY() - me.getY(), him.getZ() - me.getZ());
            }
        }
        in.yaw = turner.yaw(in.yaw, lookYaw, 0.7f);
        in.pitch = turner.pitch(in.pitch, lookPitch, 0.7f);
    }

    private Player nearestPlayer(Player me, int radius) {
        Player best = null;
        double bd = (double) radius * radius;
        for (Player o : me.getWorld().getPlayers()) {
            if (o == me || o.getGameMode() == GameMode.SPECTATOR || !me.canSee(o)) continue;
            double d = o.getLocation().distanceSquared(me.getLocation());
            if (d < bd) {
                bd = d;
                best = o;
            }
        }
        return best;
    }

    /** Small things a person does while waiting (a jump, a short crouch, a swing): at most a couple per stay. */
    private void fidget(Input in) {
        if (sneakTicks > 0) {
            sneakTicks--;
            in.sneak = true;
            return;
        }
        if (fidgets <= 0) return;
        double x = r.nextDouble();
        if (x < 0.0006) {
            in.jump = true;
            fidgets--;
        } else if (x < 0.0010) {
            sneakTicks = 10 + r.nextInt(30);
            fidgets--;
        } else if (x < 0.0016) {
            bot.body().swing();
            fidgets--;
        }
    }

    // ---- missions (clans, events, map gens: given by the managers) ----------------------------------------------

    /** Fighting, running, begging, changing world, or on a mission: leave it alone. */
    public boolean busy() {
        return fighter.active() || state == State.FLEE || state == State.SWITCH || state == State.DEAD || begLeft > 0
                || mission || bot.player().isDead();
    }

    private boolean mission;
    private Location missionTo;
    private double missionReach;
    private Runnable missionDone;
    private int missionLegs;

    /**
     * Walks to {@code to} however far: in legs of ~32 blocks along the way (each a path search), then runs
     * {@code onArrive}. Gives up after 30 legs or 4 failed legs in a row (onArrive not run).
     */
    public void travel(Location to, double reach, Runnable onArrive) {
        if (to.getWorld() != bot.player().getWorld()) return;
        mission = true;
        missionTo = to.clone();
        missionReach = reach;
        missionDone = onArrive;
        missionLegs = 0;
        navFailsInRow = 0;
        nextLeg();
    }

    private int navFailsInRow;

    private void nextLeg() {
        Player p = bot.player();
        if (!mission || missionTo == null || missionTo.getWorld() != p.getWorld() || ++missionLegs > 30 || navFailsInRow > 4) {
            endMission(false);
            return;
        }
        Location me = p.getLocation();
        double d = me.distance(missionTo);
        if (d <= Math.max(missionReach, 1.5)) {
            endMission(true);
            return;
        }
        Location leg = missionTo;
        double legReach = missionReach;
        if (d > 40) {
            double k = 32 / d;
            Location mid = me.clone().add((missionTo.getX() - me.getX()) * k, 0, (missionTo.getZ() - me.getZ()) * k);
            mid.setY(me.getY() + (missionTo.getY() - me.getY()) * k);
            Location spot = plugin.pathfinder().randomSpot(mid, 5, r);
            if (spot != null) {
                leg = spot;
                legReach = 2.5;
            }
        }
        set(State.GOTO, 0);
        goTo(leg, legReach, null, () -> {
            navFailsInRow = 0;
            nextLeg();
        });
    }

    private void endMission(boolean arrived) {
        Runnable done = missionDone;
        mission = false;
        missionTo = null;
        missionDone = null;
        if (state == State.GOTO) set(State.IDLE, 10);
        if (arrived && done != null) done.run();
    }

    /** Drops the mission (fight, death, world change). */
    public void cancelMission() {
        if (!mission) return;
        mission = false;
        missionTo = null;
        missionDone = null;
    }

    /** Stays here a while: {@code farm} (swings, looks at the ground around) or AFK. */
    public void stay(int ticks, boolean farm) {
        stopNav();
        set(farm ? State.FARM : State.AFK, ticks);
    }

    // ---- habits -------------------------------------------------------------------------------------------------

    /** Walks to the best item on the ground near (better gear, food, golden apples...), after a kill or passing by. */
    private boolean loot(Player p) {
        boolean afterKill = System.currentTimeMillis() < lootUntil;
        double radius = afterKill ? 12 : 7;
        org.bukkit.entity.Item best = null;
        double bd = radius * radius;
        for (org.bukkit.entity.Entity e : p.getNearbyEntities(radius, 4, radius)) {
            if (!(e instanceof org.bukkit.entity.Item it) || it.getPickupDelay() > 40 || !it.isOnGround()) continue;
            if (!com.dex.genbots.gear.Gear.wanted(p, it.getItemStack())) continue;
            double d = it.getLocation().distanceSquared(p.getLocation());
            if (d < bd) {
                bd = d;
                best = it;
            }
        }
        if (best == null) {
            if (afterKill && lootFrom != null && lootFrom.getWorld() == p.getWorld() && lootFrom.distanceSquared(p.getLocation()) > 4) {
                Location to = lootFrom;
                lootFrom = null;
                set(State.GOTO, 0);
                goTo(to, 1.0, null, () -> set(State.IDLE, 5));
                return true;
            }
            return false;
        }
        set(State.GOTO, 0);
        goTo(best.getLocation(), 0.6, null, () -> set(State.IDLE, 5 + r.nextInt(10)));
        return true;
    }

    /** Gear worn down to 70%, out of combat a while: stands still a few seconds (as in a menu), then it is repaired. */
    private boolean repairNow(Player p) {
        if (System.currentTimeMillis() < repairAfter || fighter.recentlyFought(10)) return false;
        repairAfter = System.currentTimeMillis() + 5_000L;
        boolean combat;
        try {
            combat = com.dex.gencore.api.GenMenuApi.inCombat(p);
        } catch (Throwable t) {
            combat = false;
        }
        if (combat || !plugin.gear().needsRepair(p)) return false;
        int ticks = 40 + r.nextInt(40);
        set(State.AFK, ticks);
        afkStill = true;
        lookYaw = bot.input().yaw;
        lookPitch = 30f + r.nextFloat() * 20f;
        java.util.UUID id = bot.uuid();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            com.dex.genbots.bot.Bot b = plugin.manager().bot(id);
            if (b == null || !b.body().placed() || b.player().isDead() || b.brain() != this) return;
            if (fighter.recentlyFought(10)) return;
            plugin.gear().repair(b.player());
        }, ticks);
        return true;
    }

    /**
     * A real player walking up to it while it is not fighting: now and then it crouches up and down a few times
     * (held a moment, let go), looking at them, as players beg not to be killed. Hit: it reacts as usual.
     */
    private boolean begTick(Player p, Input in) {
        if (begLeft > 0) {
            if (begWho == null || !begWho.isOnline() || begWho.getWorld() != p.getWorld()
                    || begWho.getLocation().distanceSquared(p.getLocation()) > 12 * 12 || state == State.FLEE) {
                begLeft = 0;
                return false;
            }
            in.clearMove();
            Location me = p.getEyeLocation(), him = begWho.getEyeLocation();
            in.yaw = turner.yaw(in.yaw, Angles.yawTo(me.getX(), me.getZ(), him.getX(), him.getZ()), 1.2f);
            in.pitch = turner.pitch(in.pitch, Angles.pitchTo(him.getX() - me.getX(), him.getY() - me.getY(), him.getZ() - me.getZ()), 1f);
            if (--begPhase <= 0) {
                begDown = !begDown;
                if (begDown) begPhase = 6 + r.nextInt(9);
                else {
                    begPhase = 4 + r.nextInt(7);
                    begLeft--;
                }
            }
            in.sneak = begDown;
            return true;
        }
        if (stateTicks % 10 != 0 || state == State.FLEE || state == State.SWITCH || fighter.recentlyFought(8)) return false;
        Player near = null;
        double nd = 7 * 7;
        for (Player o : p.getWorld().getPlayers()) {
            if (o == p || com.dex.genbots.GenBotsApi.isBot(o) || o.getGameMode() == GameMode.SPECTATOR) continue;
            double d = o.getLocation().distanceSquared(p.getLocation());
            Double prev = lastDist.put(o.getUniqueId(), d);
            if (d < nd && prev != null && d < prev - 0.5) {
                nd = d;
                near = o;
            }
        }
        if (lastDist.size() > 64) lastDist.clear();
        if (near == null) return false;
        Long last = begged.get(near.getUniqueId());
        if (last != null && System.currentTimeMillis() - last < 120_000L) return false;
        begged.put(near.getUniqueId(), System.currentTimeMillis());
        if (r.nextDouble() >= cfg().begChance) return false;
        stopNav();
        set(State.AFK, 60);
        begWho = near;
        begLeft = 3 + r.nextInt(4);
        begDown = false;
        begPhase = 2 + r.nextInt(6);
        return true;
    }

    /** Walks up to an NPC near (shop, warp...), stops a few blocks off facing it and stays a while. */
    private boolean visitNpc(Player p) {
        if (r.nextDouble() >= cfg().npcVisitChance) return false;
        com.dex.genbots.world.NpcSpots.Spot s = plugin.npcs().near(p.getLocation(), cfg().npcRadius, r);
        if (s == null) return false;
        Location npc = s.location(p.getWorld());
        if (npc.distanceSquared(p.getLocation()) < 9) return false;
        Location to = plugin.pathfinder().randomSpot(npc, 3, r);
        if (to == null || to.distanceSquared(npc) < 2.0) return false;
        set(State.GOTO, 0);
        goTo(to, 1.2, null, () -> {
            set(State.AFK, cfg().afkSeconds.roll(r) * 20);
            Location eye = bot.player().getEyeLocation();
            lookYaw = Angles.yawTo(eye.getX(), eye.getZ(), npc.getX(), npc.getZ());
            lookPitch = Angles.pitchTo(npc.getX() - eye.getX(), npc.getY() + 1.5 - eye.getY(), npc.getZ() - eye.getZ());
            afkStill = r.nextDouble() < 0.6;
            nextLook = 60 + r.nextInt(120);
        });
        return true;
    }
}

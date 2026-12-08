package com.dex.genbots.brain;

import com.dex.genbots.GenBotsPlugin;
import com.dex.genbots.GenBotsApi;
import com.dex.genbots.Settings;
import com.dex.genbots.bot.Bot;
import com.dex.genbots.core.Input;
import com.dex.genbots.nav.Angles;
import java.util.Random;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/**
 * A bot in a fight, played with keys and mouse like a person: turns its aim toward the target (with the error of
 * its persona), runs at it, circles it, waits for the hit to charge (1.9+ cooldown), jumps for crits, lets go of
 * sprint after a hit (w-tap), misses now and then, eats a golden apple or runs away when low.
 * <p>
 * Passive: only fights who hit it. Active: now and then ({@code combat.aggression}) picks someone around, bots and
 * players alike (bots brawl among themselves), the nearer the likelier; at most {@code combat.max-bots-per-player}
 * bots go after the same real player on their own; after a fight it rests a while before looking for another.
 * Between hits it sometimes steps back or hesitates, like a person (more so with a low {@code combat.skill}).
 * Never where the mode is off.
 */
public final class Fighter {

    private final GenBotsPlugin plugin;
    private final Bot bot;
    private final Brain brain;
    private final Random r;
    private UUID target;
    private long lastAggro;
    private long lastFight;
    private int react;
    private boolean active;
    private int strafeDir = 1;
    private int chaseCheck;
    private float chaseYaw;
    private boolean chaseJump;
    private double wantCharge = 0.9;
    private boolean critJump;
    private int wtap;
    private int eating;
    private int weaponSlot = -1;
    private boolean lowHandled;
    private float aimNoiseYaw;
    private float aimNoisePitch;
    private int scanCooldown;
    private long restUntil;
    private int backoff;
    private int hesitate;
    private int streak;

    Fighter(GenBotsPlugin plugin, Bot bot, Brain brain) {
        this.plugin = plugin;
        this.bot = bot;
        this.brain = brain;
        this.r = bot.random();
    }

    public boolean active() {
        return active;
    }

    public String targetName() {
        Player t = target == null ? null : Bukkit.getPlayer(target);
        return t == null ? "?" : t.getName();
    }

    /** Fought (hit or was hit) in the last {@code seconds}. */
    public boolean recentlyFought(int seconds) {
        return System.currentTimeMillis() - lastFight < seconds * 1000L;
    }

    public UUID targetId() {
        return active ? target : null;
    }

    void stop() {
        if (active) {
            Settings.Range rest = cfg().restSeconds;
            restUntil = System.currentTimeMillis() + rest.roll(r) * 1000L;
        }
        backoff = 0;
        hesitate = 0;
        streak = 0;
        active = false;
        target = null;
        eating = 0;
        critJump = false;
        lowHandled = false;
    }

    private Settings cfg() {
        return plugin.settings();
    }

    void attackedBy(Player attacker) {
        lastFight = System.currentTimeMillis();
        if (attacker == null || attacker.equals(bot.player())) return;
        if (plugin.combatMode(bot.player().getLocation()) == Settings.CombatMode.OFF) return;
        boolean byBot = GenBotsApi.isBot(attacker.getUniqueId());
        if (!cfg().fightBots && byBot) return;
        // owner 08/12: running from a player who hit it, it mostly keeps running
        if (!byBot && brain.fleeingFromPlayer() && r.nextDouble() > 0.25) return;
        if (active && target != null && !target.equals(attacker.getUniqueId())) {
            // already fighting someone else: switch only now and then
            if (r.nextDouble() > 0.35) return;
        }
        boolean fresh = !active;
        // owner 08/12: hit by a player, half the bots run (sprinting, jumping), the others hit back
        if (fresh && !byBot && r.nextDouble() < cfg().fleeOnHitChance) {
            brain.flee(attacker, attacker.getLocation(), 5 + r.nextInt(5), true);
            return;
        }
        engage(attacker);
        if (fresh) {
            // a moment of surprise (0.5 s) and no snap onto the target: the crosshair starts off and comes round
            react = Math.max(react, cfg().hitDelayTicks + r.nextInt(5));
            aimNoiseYaw = (r.nextBoolean() ? 1 : -1) * (15f + r.nextFloat() * 25f);
            aimNoisePitch = (r.nextFloat() - 0.5f) * 16f;
        }
    }

    private void engage(Player p) {
        boolean wasActive = active;
        target = p.getUniqueId();
        lastAggro = System.currentTimeMillis();
        if (!wasActive) {
            Persona pe = bot.persona();
            react = pe.reactionMin() + r.nextInt(Math.max(1, pe.reactionMax() - pe.reactionMin() + 1));
            active = true;
            lowHandled = false;
            wantCharge = rollCharge();
            weaponSlot = bestWeapon(bot.player().getInventory());
            if (weaponSlot >= 0) bot.player().getInventory().setHeldItemSlot(weaponSlot);
            if (r.nextDouble() < 0.3) plugin.chat().trigger(bot, "fight", "%player%", p.getName());
        }
    }

    private double rollCharge() {
        Persona pe = bot.persona();
        return pe.cooldownMin() + r.nextDouble() * (pe.cooldownMax() - pe.cooldownMin());
    }

    /** True while fighting (the brain does nothing else this tick). */
    boolean tick() {
        Player me = bot.player();
        Settings.CombatMode mode = plugin.combatMode(me.getLocation());
        if (!active && mode == Settings.CombatMode.ACTIVE && brain.state() != Brain.State.FLEE && --scanCooldown <= 0) {
            scanCooldown = 20 + r.nextInt(30);
            if (System.currentTimeMillis() >= restUntil && r.nextDouble() < cfg().aggression) {
                Player pick = pickTarget(me, cfg().activeRadius);
                if (pick != null) engage(pick);
            }
        }
        if (!active) return false;
        Player t = target == null ? null : Bukkit.getPlayer(target);
        if (mode == Settings.CombatMode.OFF || !valid(me, t)
                || System.currentTimeMillis() - lastAggro > cfg().forgetSeconds * 1000L) {
            stop();
            bot.input().clearMove();
            return false;
        }
        Input in = bot.input();
        in.clearMove();
        Persona pe = bot.persona();
        Location eye = me.getEyeLocation();
        Location tl = t.getLocation();
        double dx = tl.getX() - eye.getX(), dz = tl.getZ() - eye.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (mode == Settings.CombatMode.ACTIVE && dist < cfg().activeRadius && recentlyFought(6)) {
            lastAggro = System.currentTimeMillis();
        }

        // low: eat if it can, else maybe run
        double hp = me.getHealth();
        if (eating > 0) {
            eating--;
            in.use = Input.Use.MAIN_HAND;
            in.forward = -0.6f;
            in.strafe = strafeDir * 0.6f;
            aim(in, eye, t, pe, true);
            if (eating == 0) {
                in.use = Input.Use.NONE;
                if (weaponSlot >= 0) me.getInventory().setHeldItemSlot(weaponSlot);
            }
            return true;
        }
        in.use = Input.Use.NONE;
        if (hp <= pe.fleeHealth() && !lowHandled) {
            lowHandled = true;
            int food = goldenApple(me.getInventory());
            if (food >= 0 && !me.hasCooldown(me.getInventory().getItem(food).getType())) {
                me.getInventory().setHeldItemSlot(food);
                eating = 34;
                return true;
            }
            if (r.nextDouble() < pe.fleeChance()) {
                stop();
                plugin.chat().trigger(bot, "flee", "%player%", t.getName());
                brain.flee(t, tl, 6 + r.nextInt(6), false);
                return false;
            }
        }
        if (hp > pe.fleeHealth() + 4) lowHandled = false;

        // react: a short moment before it starts swinging
        if (react > 0) {
            react--;
            aim(in, eye, t, pe, false);
            return true;
        }

        boolean ground = bot.body().onGround();
        // stepping back for a moment after a hit (spacing, like a person catching their breath)
        if (backoff > 0) {
            backoff--;
            in.forward = -0.7f;
            in.strafe = strafeDir * 0.6f;
            if (ground && bot.body().horizontalCollision()) in.jump = true;
            aim(in, eye, t, pe, false);
            return true;
        }
        if (hesitate > 0) hesitate--;
        // moving: close in (around what is in the way), then circle
        Float moveYaw = null;
        if (dist > 3.4) {
            float toT = com.dex.genbots.nav.Angles.yawTo(me.getLocation().getX(), me.getLocation().getZ(), tl.getX(), tl.getZ());
            if (--chaseCheck <= 0) {
                chaseCheck = 4;
                com.dex.genbots.nav.Escape.Steer s = com.dex.genbots.nav.Escape.steer(me.getLocation(), toT, plugin.points());
                chaseYaw = s == null ? toT : s.yaw();
                chaseJump = s != null && s.jump();
            }
            moveYaw = chaseYaw;
            in.forward = 1f;
            in.sprint = true;
            if (ground && (bot.body().horizontalCollision() || chaseJump)) in.jump = true;
            if (tl.getY() > me.getLocation().getY() + 1.1 && dist < 5 && ground) in.jump = true;
            // a long straight chase: sprint-jumping like players do
            if (ground && dist > 7 && Math.abs(com.dex.genbots.nav.Angles.wrap(chaseYaw - toT)) < 10
                    && r.nextDouble() < brain.style().bhop() * 0.5) {
                in.jump = true;
            }
        } else {
            if (r.nextDouble() < pe.strafe() / 20.0) strafeDir = -strafeDir;
            in.strafe = strafeDir * 0.7f;
            if (dist > pe.reach() - 0.4) in.forward = 1f;
            else if (dist < 1.5) in.forward = -0.5f;
            else in.forward = 0.4f;
            in.sprint = in.forward > 0.75f;
            if (ground && bot.body().horizontalCollision()) in.jump = true;
        }
        if (bot.body().inWater()) in.jump = true;
        if (wtap > 0) {
            wtap--;
            in.sprint = false;
            if (wtap > 0) in.forward = 0f;
        }
        boolean looking = aim(in, eye, t, pe, false);
        if (moveYaw != null) {
            // the head is on the target, the keys follow the way around what is in between
            boolean j = in.jump;
            com.dex.genbots.nav.Mover.keys(in, moveYaw);
            in.jump = j;
            in.sprint = in.forward > 0.75f;
        }

        // hitting
        double charge = me.getAttackCooldown();
        double reach = reachTo(eye, t);
        boolean inReach = reach <= pe.reach();
        if (critJump) {
            if (ground && bot.body().velY() <= 0 && me.getFallDistance() <= 0f) critJump = false;
            else if (!ground && bot.body().velY() < -0.05 && inReach && looking && charge >= wantCharge) {
                hit(me, t, pe);
                critJump = false;
            }
            return true;
        }
        if (inReach && looking && charge >= wantCharge && hesitate <= 0 && me.hasLineOfSight(t)) {
            if (ground && r.nextDouble() < pe.critChance() && !bot.body().inWater()) {
                critJump = true;
                in.jump = true;
                return true;
            }
            hit(me, t, pe);
        } else if (inReach && charge >= 0.98 && r.nextDouble() < 0.02) {
            // an impatient swing
            bot.body().swing();
        }
        return true;
    }

    private void hit(Player me, Player t, Persona pe) {
        lastFight = System.currentTimeMillis();
        lastAggro = lastFight;
        // owner 08/12: no clean streaks of hits; each hit in a row makes the next miss likelier
        if (r.nextDouble() < pe.missChance() + streak * cfg().streakMiss) {
            bot.body().swing();
            streak = 0;
        } else {
            bot.body().attack(t);
            streak++;
        }
        wantCharge = rollCharge();
        if (r.nextDouble() < pe.wtap()) wtap = 2 + r.nextInt(2);
        double lazy = Math.max(0, 1.2 - cfg().skill);
        if (r.nextDouble() < 0.12 + lazy * 0.35) backoff = 6 + r.nextInt(12);
        else if (r.nextDouble() < 0.25 + lazy * 0.4) hesitate = 2 + r.nextInt(4 + (int) (lazy * 10));
        if (streak >= 2 && r.nextDouble() < 0.6) hesitate = Math.max(hesitate, 4 + r.nextInt(8));
        aimNoiseYaw = (r.nextFloat() - 0.5f) * 2f * pe.aimError();
        aimNoisePitch = (r.nextFloat() - 0.5f) * pe.aimError();
    }

    /** Turns toward the target; true when the crosshair is on it. */
    private boolean aim(Input in, Location eye, Player t, Persona pe, boolean away) {
        Location te = t.getLocation().add(0, t.getHeight() * 0.6, 0);
        float yaw = Angles.yawTo(eye.getX(), eye.getZ(), te.getX(), te.getZ()) + aimNoiseYaw;
        float pitch = Angles.pitchTo(te.getX() - eye.getX(), te.getY() - eye.getY(), te.getZ() - eye.getZ())
                + aimNoisePitch;
        if (r.nextDouble() < 0.1) {
            aimNoiseYaw *= 0.6f;
            aimNoisePitch *= 0.6f;
        }
        float rate = pe.turnRate() * (0.7f + r.nextFloat() * 0.6f);
        in.yaw = Angles.approach(in.yaw, yaw, rate);
        in.pitch = in.pitch + Math.max(-rate, Math.min(rate, pitch - in.pitch));
        if (away) return false;
        // on target when the look ray passes through its box
        Vector dir = new Location(eye.getWorld(), 0, 0, 0, in.yaw, in.pitch).getDirection();
        BoundingBox box = t.getBoundingBox().expand(0.1);
        return box.rayTrace(eye.toVector(), dir, 6.0) != null;
    }

    /** From the eyes to the nearest point of the target's box. */
    private static double reachTo(Location eye, Player t) {
        BoundingBox b = t.getBoundingBox();
        double x = Math.max(b.getMinX(), Math.min(eye.getX(), b.getMaxX()));
        double y = Math.max(b.getMinY(), Math.min(eye.getY(), b.getMaxY()));
        double z = Math.max(b.getMinZ(), Math.min(eye.getZ(), b.getMaxZ()));
        double dx = x - eye.getX(), dy = y - eye.getY(), dz = z - eye.getZ();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private boolean valid(Player me, Player t) {
        if (t == null || !t.isOnline() || t.isDead() || t.getWorld() != me.getWorld()) return false;
        if (t.getGameMode() != GameMode.SURVIVAL && t.getGameMode() != GameMode.ADVENTURE) return false;
        if (!me.canSee(t) || t.isInvulnerable()) return false;
        if (plugin.combatMode(t.getLocation()) == Settings.CombatMode.OFF) return false;
        // GenCombat's rules (spawn safe zone, no-PvP regions, peace, /pvp off, newbie): no use chasing who can't be hit
        try {
            if (!com.dex.gencore.api.GenMenuApi.pvpAllowed(me, t)) return false;
        } catch (Throwable ignored) {
            // GenCore without this API: fight as before
        }
        return t.getLocation().distanceSquared(me.getLocation()) <= (double) cfg().chaseRadius * cfg().chaseRadius;
    }

    /** Someone to pick a fight with: bots and players, weighted by kind and nearness. */
    private Player pickTarget(Player me, int radius) {
        double max = (double) radius * radius;
        java.util.List<Player> cands = new java.util.ArrayList<>();
        java.util.List<Double> weights = new java.util.ArrayList<>();
        double total = 0;
        for (Player o : me.getWorld().getPlayers()) {
            if (o == me) continue;
            boolean isBot = GenBotsApi.isBot(o.getUniqueId());
            if (isBot && !cfg().fightBots) continue;
            double d = o.getLocation().distanceSquared(me.getLocation());
            if (d > max || !valid(me, o)) continue;
            if (!isBot && botsOn(o.getUniqueId()) >= cfg().maxBotsPerPlayer) continue;
            double w = (isBot ? cfg().botTargetWeight : 1.0) / (1.0 + Math.sqrt(d) / 4.0);
            if (w <= 0) continue;
            cands.add(o);
            weights.add(w);
            total += w;
        }
        if (cands.isEmpty()) return null;
        double roll = r.nextDouble() * total;
        for (int i = 0; i < cands.size(); i++) {
            roll -= weights.get(i);
            if (roll <= 0) return cands.get(i);
        }
        return cands.get(cands.size() - 1);
    }

    /** Bots (other than this one) fighting this player now. */
    private int botsOn(UUID player) {
        int n = 0;
        for (Bot b : plugin.manager().bots()) {
            if (b == bot || b.brain() == null) continue;
            if (player.equals(b.brain().fighter().targetId())) n++;
        }
        return n;
    }

    private static int bestWeapon(PlayerInventory inv) {
        int best = -1;
        int bestScore = 0;
        for (int i = 0; i < 9; i++) {
            ItemStack it = inv.getItem(i);
            int s = it == null ? 0 : score(it.getType());
            if (s > bestScore) {
                bestScore = s;
                best = i;
            }
        }
        return best;
    }

    private static int score(Material m) {
        String n = m.name();
        int tier = n.startsWith("NETHERITE_") ? 6 : n.startsWith("DIAMOND_") ? 5 : n.startsWith("IRON_") ? 4
                : n.startsWith("STONE_") ? 3 : n.startsWith("GOLDEN_") ? 2 : n.startsWith("WOODEN_") ? 1 : 0;
        if (n.endsWith("_SWORD")) return 10 + tier * 2 + 1;
        if (n.endsWith("_AXE")) return 10 + tier * 2;
        if (m == Material.MACE || m == Material.TRIDENT) return 20;
        return 0;
    }

    private static int goldenApple(PlayerInventory inv) {
        for (int i = 0; i < 9; i++) {
            ItemStack it = inv.getItem(i);
            if (it != null && (it.getType() == Material.GOLDEN_APPLE || it.getType() == Material.ENCHANTED_GOLDEN_APPLE)) {
                return i;
            }
        }
        return -1;
    }
}

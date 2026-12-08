package com.dex.genbots.learn;

import com.dex.genbots.GenBotsApi;
import com.dex.genbots.nav.Style;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

/**
 * Learns how the server's real players move, as numbers only (no names, no positions kept): how often they jump
 * again right after landing while sprinting, how fast they turn the head while moving, where they look while
 * walking. Bots take their {@link Style} from these numbers (each bot a little different), so they move like this
 * server's players. Saved in data/movement-profile.yml every few minutes; bots ignore it until enough is learned.
 */
public final class MoveLearner implements Listener {

    private static final int YAW_BINS = 61;
    private static final int PITCH_BINS = 46;

    private final Plugin plugin;
    private final File file;
    private boolean enabled = true;
    private long minSamples = 5000;
    private final long[] yaw = new long[YAW_BINS];
    private final long[] pitch = new long[PITCH_BINS];
    private long sprintLandings;
    private long quickJumps;
    private long samples;
    private final Map<UUID, Track> tracks = new HashMap<>();

    private static final class Track {
        boolean ground = true;
        int sinceLanding = 99;
        boolean landedSprinting;
        float lastYaw;
        long lastAt;
    }

    public MoveLearner(Plugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "data/movement-profile.yml");
        load();
        Bukkit.getScheduler().runTaskTimer(plugin, this::save, 20L * 300, 20L * 300);
    }

    public void configure(boolean enabled, long minSamples) {
        this.enabled = enabled;
        this.minSamples = Math.max(100, minSamples);
    }

    public boolean ready() {
        return samples >= minSamples;
    }

    public long samples() {
        return samples;
    }

    public Double bhopRate() {
        return sprintLandings < 200 ? null : (double) quickJumps / sprintLandings;
    }

    /** Head turn speed (degrees per tick) that 90% of moving ticks stay under. */
    public Float turnP90() {
        return percentile(yaw, 0.9, 1f, 0f);
    }

    public Float pitchMedian() {
        return percentile(pitch, 0.5, 2f, -30f);
    }

    /** A style for a new bot: built-in ranges, then the learned numbers with some spread. */
    public Style style(Random r) {
        Style s = Style.roll(r);
        if (!ready()) return s;
        Double b = bhopRate();
        Float t = turnP90();
        Float p = pitchMedian();
        return s.learned(b == null ? null : b * (0.7 + r.nextDouble() * 0.6),
                t == null ? null : t * (0.75f + r.nextFloat() * 0.5f),
                p == null ? null : p + (r.nextFloat() - 0.5f) * 10f);
    }

    public void reset() {
        java.util.Arrays.fill(yaw, 0);
        java.util.Arrays.fill(pitch, 0);
        sprintLandings = 0;
        quickJumps = 0;
        samples = 0;
        save();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (!enabled) return;
        Player p = e.getPlayer();
        if (GenBotsApi.isBot(p) || p.isFlying() || p.isInsideVehicle() || p.isGliding()) return;
        Location from = e.getFrom(), to = e.getTo();
        if (to == null || from.getWorld() != to.getWorld()) return;
        Track t = tracks.computeIfAbsent(p.getUniqueId(), k -> new Track());
        long now = System.currentTimeMillis();
        double h = Math.hypot(to.getX() - from.getX(), to.getZ() - from.getZ());
        @SuppressWarnings("deprecation")
        boolean ground = p.isOnGround();
        // landing and jumping again right away while sprinting
        if (ground && !t.ground) {
            t.sinceLanding = 0;
            t.landedSprinting = p.isSprinting();
            if (t.landedSprinting) sprintLandings++;
        } else if (ground) {
            t.sinceLanding++;
        }
        if (!ground && t.ground && to.getY() > from.getY() && t.landedSprinting && t.sinceLanding <= 2) quickJumps++;
        t.ground = ground;
        // head while moving (one sample per move packet ~ per tick)
        if (h > 0.08 && h < 1.5 && now - t.lastAt < 120) {
            float dy = Math.abs(wrap(to.getYaw() - t.lastYaw));
            yaw[Math.min(YAW_BINS - 1, (int) dy)]++;
            int pb = (int) ((to.getPitch() + 30f) / 2f);
            if (pb >= 0 && pb < PITCH_BINS) pitch[pb]++;
            samples++;
        }
        t.lastYaw = to.getYaw();
        t.lastAt = now;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        tracks.remove(e.getPlayer().getUniqueId());
    }

    private static float wrap(float a) {
        a %= 360f;
        if (a >= 180f) a -= 360f;
        if (a < -180f) a += 360f;
        return a;
    }

    private static Float percentile(long[] bins, double q, float width, float base) {
        long total = 0;
        for (long b : bins) total += b;
        if (total < 200) return null;
        long need = (long) Math.ceil(total * q), acc = 0;
        for (int i = 0; i < bins.length; i++) {
            acc += bins[i];
            if (acc >= need) return base + (i + 0.5f) * width;
        }
        return base + bins.length * width;
    }

    private void load() {
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        samples = y.getLong("samples");
        sprintLandings = y.getLong("sprint-landings");
        quickJumps = y.getLong("quick-jumps");
        var ya = y.getLongList("yaw");
        for (int i = 0; i < Math.min(ya.size(), YAW_BINS); i++) yaw[i] = ya.get(i);
        var pa = y.getLongList("pitch");
        for (int i = 0; i < Math.min(pa.size(), PITCH_BINS); i++) pitch[i] = pa.get(i);
    }

    public void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(java.util.List.of("GenBots: how real players move (numbers only). /gb learn reset to start over."));
        y.set("samples", samples);
        y.set("sprint-landings", sprintLandings);
        y.set("quick-jumps", quickJumps);
        java.util.List<Long> ya = new java.util.ArrayList<>();
        for (long v : yaw) ya.add(v);
        java.util.List<Long> pa = new java.util.ArrayList<>();
        for (long v : pitch) pa.add(v);
        y.set("yaw", ya);
        y.set("pitch", pa);
        try {
            file.getParentFile().mkdirs();
            y.save(file);
        } catch (Exception ex) {
            plugin.getLogger().warning("Could not save movement-profile.yml: " + ex.getMessage());
        }
    }
}

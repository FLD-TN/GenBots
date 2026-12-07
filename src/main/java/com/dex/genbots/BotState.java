package com.dex.genbots;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * What the commands change, kept over restarts ({@code data/state.yml}): bots on / off, how many, the combat mode
 * set per world by {@code /gb combat}.
 */
public final class BotState {

    private final File file;
    private final Logger log;
    private boolean enabled;
    private int count;
    private final Map<String, Settings.CombatMode> combat = new LinkedHashMap<>();

    BotState(File dataFolder, Logger log) {
        this.file = new File(dataFolder, "data/state.yml");
        this.log = log;
    }

    void load(boolean defaultEnabled, int defaultCount) {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        enabled = y.getBoolean("enabled", defaultEnabled);
        count = Math.max(0, y.getInt("count", defaultCount));
        combat.clear();
        ConfigurationSection c = y.getConfigurationSection("combat");
        if (c != null) {
            for (String w : c.getKeys(false)) combat.put(w, Settings.mode(c.getString(w)));
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(List.of("GenBots: written by /gb on|off|setcount|combat. Kept over restarts."));
        y.set("enabled", enabled);
        y.set("count", count);
        for (Map.Entry<String, Settings.CombatMode> e : combat.entrySet()) {
            y.set("combat." + e.getKey(), e.getValue().name().toLowerCase(java.util.Locale.ROOT));
        }
        try {
            file.getParentFile().mkdirs();
            y.save(file);
        } catch (IOException ex) {
            log.warning("Cannot save " + file + ": " + ex.getMessage());
        }
    }

    public boolean enabled() {
        return enabled;
    }

    public void enabled(boolean on) {
        enabled = on;
        save();
    }

    public int count() {
        return count;
    }

    public void count(int n) {
        count = Math.max(0, n);
        save();
    }

    public Settings.CombatMode combat(String world) {
        return combat.get(world);
    }

    /** Null clears the world's override (config.yml applies again). */
    public void combat(String world, Settings.CombatMode mode) {
        if (mode == null) combat.remove(world);
        else combat.put(world, mode);
        save();
    }
}

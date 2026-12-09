package com.dex.genbots.names;

import com.dex.genbots.GenBotsApi;
import com.dex.genbots.GenBotsPlugin;
import com.dex.genbots.bot.Role;
import com.dex.gencore.config.Cfg;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/**
 * LuckPerms ranks of bots and display-only players (owner 08/12: some have a rank, most not, like players). The rank
 * goes with the name (the same name always has the same rank); spawn bots (VIP gear) always have one. Bots get it as a
 * transient LuckPerms parent (gone when they leave, nothing saved), so TAB, chat and nametags show it like a player's.
 * For display-only players it gives the TAB sorting group and the prefix of their tab name.
 */
public final class Ranks {

    private final GenBotsPlugin plugin;
    private boolean enabled = true;
    private final Map<String, Integer> weights = new LinkedHashMap<>();
    private boolean spawnRanked = true;
    /** TAB scoreboard-teams GROUPS sorting list, lowercase, in order. */
    private final Map<String, Integer> tabOrder = new java.util.HashMap<>();
    private int tabGroups;

    public Ranks(GenBotsPlugin plugin) {
        this.plugin = plugin;
    }

    public void load(Cfg c) {
        enabled = c.bool("ranks.enabled", true);
        spawnRanked = c.bool("ranks.spawn-afk-ranked", true);
        weights.clear();
        for (String g : c.keys("ranks.weights")) {
            int w = c.integer("ranks.weights." + g, 0);
            if (w > 0) weights.put(g.toLowerCase(Locale.ROOT), w);
        }
        if (weights.isEmpty()) weights.put("default", 1);
        readTabOrder();
    }

    public boolean enabled() {
        return enabled;
    }

    /** The rank of this name (fixed per name); spawn bots never "default". */
    public String of(String name, Role role) {
        boolean ranked = role == Role.SPAWN_AFK && spawnRanked;
        int total = 0;
        for (Map.Entry<String, Integer> e : weights.entrySet()) {
            if (ranked && e.getKey().equals("default")) continue;
            total += e.getValue();
        }
        if (total <= 0) return "default";
        int roll = Math.floorMod(("rank:" + name.toLowerCase(Locale.ROOT)).hashCode() * 31 + 7, total);
        for (Map.Entry<String, Integer> e : weights.entrySet()) {
            if (ranked && e.getKey().equals("default")) continue;
            roll -= e.getValue();
            if (roll < 0) return e.getKey();
        }
        return "default";
    }

    /** A bot just joined: its rank as a transient LuckPerms parent (TAB picks it up within a second). */
    public void apply(Player p, Role role) {
        if (!enabled || !GenBotsApi.isBot(p) || !Bukkit.getPluginManager().isPluginEnabled("LuckPerms")) return;
        String group = of(p.getName(), role);
        if (group.equals("default")) return;
        try {
            var lp = net.luckperms.api.LuckPermsProvider.get();
            if (lp.getGroupManager().getGroup(group) == null) {
                plugin.getLogger().fine("ranks: no LuckPerms group " + group);
                return;
            }
            var node = net.luckperms.api.node.types.InheritanceNode.builder(group).build();
            var user = lp.getUserManager().getUser(p.getUniqueId());
            if (user != null) {
                user.transientData().add(node);
                return;
            }
            // not loaded by LuckPerms at login: load it, then add (on the main thread)
            lp.getUserManager().loadUser(p.getUniqueId(), p.getName()).thenAccept(u -> Bukkit.getScheduler().runTask(plugin,
                    () -> {
                        if (p.isOnline()) u.transientData().add(node);
                    }));
        } catch (Throwable t) {
            plugin.getLogger().fine("ranks: " + t);
        }
    }

    /** The LuckPerms primary group of an online player, or null. */
    public static String groupOf(UUID id) {
        try {
            var user = net.luckperms.api.LuckPermsProvider.get().getUserManager().getUser(id);
            return user == null ? null : user.getPrimaryGroup().toLowerCase(Locale.ROOT);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Prefix and suffix of a LuckPerms group ("" when none). */
    public static String[] prefixSuffix(String group) {
        try {
            var g = net.luckperms.api.LuckPermsProvider.get().getGroupManager().getGroup(group);
            if (g == null) return new String[] {"", ""};
            var meta = g.getCachedData().getMetaData();
            return new String[] {meta.getPrefix() == null ? "" : meta.getPrefix(), meta.getSuffix() == null ? "" : meta.getSuffix()};
        } catch (Throwable t) {
            return new String[] {"", ""};
        }
    }

    /**
     * The scoreboard team name TAB would give a player of this group with this name (GROUPS then A-Z by name, as
     * plugins/TAB/config.yml sorts): the display-only players sit among the players of their rank in the tab list.
     */
    public String teamName(String group, String name) {
        int pos = tabOrder.getOrDefault(group.toLowerCase(Locale.ROOT), tabGroups + 1);
        StringBuilder sb = new StringBuilder().append((char) (47 + pos)).append(name);
        if (sb.length() > 15) sb.setLength(15);
        return sb.append('~').toString();
    }

    private void readTabOrder() {
        tabOrder.clear();
        tabGroups = 0;
        File f = new File(plugin.getDataFolder().getParentFile(), "TAB/config.yml");
        if (!f.isFile()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        for (String type : y.getStringList("scoreboard-teams.sorting-types")) {
            if (!type.toUpperCase(Locale.ROOT).startsWith("GROUPS:")) continue;
            for (String g : type.substring(7).split(",")) {
                tabGroups++;
                // "a|b" = the same place
                for (String one : g.split("\\|")) tabOrder.put(one.trim().toLowerCase(Locale.ROOT), tabGroups);
            }
            return;
        }
    }
}

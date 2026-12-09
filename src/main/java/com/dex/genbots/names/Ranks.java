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
 * LuckPerms ranks of bots and display-only players (owner 09/12: an exact number per rank, set by hand, not random;
 * everyone else "default"). Bots get the rank as a transient LuckPerms parent (gone when they leave, nothing saved), so
 * TAB, chat and nametags show it like a player's; every 20 s (and on /gb reload) the bots online are balanced to the
 * numbers: a ranked bot that leaves frees its slot for another, extra ranks are taken back. Spawn bots (VIP gear) get
 * the ranked slots first. For display-only players it gives the TAB sorting group and the prefix of their tab name.
 */
public final class Ranks {

    private final GenBotsPlugin plugin;
    private boolean enabled = true;
    private final Map<String, Integer> botCounts = new LinkedHashMap<>();
    private final Map<String, Integer> ghostCounts = new LinkedHashMap<>();
    private boolean spawnFirst = true;
    /** Bots online with a rank given here: uuid -> group. */
    private final Map<UUID, String> given = new java.util.HashMap<>();
    /** TAB scoreboard-teams GROUPS sorting list, lowercase -> place. */
    private final Map<String, Integer> tabOrder = new java.util.HashMap<>();
    private int tabGroups;

    public Ranks(GenBotsPlugin plugin) {
        this.plugin = plugin;
    }

    private boolean timer;

    public void load(Cfg c) {
        enabled = c.bool("ranks.enabled", true);
        spawnFirst = c.bool("ranks.spawn-afk-first", true);
        read(c, "ranks.bots", botCounts);
        read(c, "ranks.ghosts", ghostCounts);
        readTabOrder();
        if (!timer) {
            timer = true;
            Bukkit.getScheduler().runTaskTimer(plugin, this::balanceBots, 200L, 400L);
        }
        Bukkit.getScheduler().runTask(plugin, this::balanceBots);
    }

    private static void read(Cfg c, String path, Map<String, Integer> into) {
        into.clear();
        for (String g : c.keys(path)) {
            int n = c.integer(path + "." + g, 0);
            if (n > 0 && !g.equalsIgnoreCase("default")) into.put(g.toLowerCase(Locale.ROOT), n);
        }
    }

    public boolean enabled() {
        return enabled;
    }

    public Map<String, Integer> botCounts() {
        return botCounts;
    }

    public Map<String, Integer> ghostCounts() {
        return ghostCounts;
    }

    /** The rank given to this bot ("default" when none). */
    public String rankOf(UUID bot) {
        return given.getOrDefault(bot, "default");
    }

    /** A rank still short among the display-only players ({@code have}: group -> how many have it), or "default". */
    public String forGhost(Map<String, Integer> have) {
        if (!enabled) return "default";
        for (Map.Entry<String, Integer> e : ghostCounts.entrySet()) {
            if (have.getOrDefault(e.getKey(), 0) < e.getValue()) return e.getKey();
        }
        return "default";
    }

    /** A bot just joined: balanced a moment later (LuckPerms has loaded it by then). */
    public void apply(Player p, Role role) {
        Bukkit.getScheduler().runTaskLater(plugin, this::balanceBots, 20L);
    }

    /** The bots online to the numbers of ranks.bots. */
    public void balanceBots() {
        given.keySet().removeIf(id -> plugin.manager() == null || plugin.manager().bot(id) == null);
        if (plugin.manager() == null || !Bukkit.getPluginManager().isPluginEnabled("LuckPerms")) return;
        Map<String, Integer> want = enabled ? botCounts : Map.of();
        // too many of a rank (numbers lowered, ranks off): taken back
        Map<String, Integer> have = new java.util.HashMap<>();
        for (Map.Entry<UUID, String> e : new ArrayList<>(given.entrySet())) {
            int n = have.merge(e.getValue(), 1, Integer::sum);
            if (n > want.getOrDefault(e.getValue(), 0)) {
                take(e.getKey(), e.getValue());
                have.merge(e.getValue(), -1, Integer::sum);
            }
        }
        // free slots: to bots without a rank (spawn bots first)
        List<com.dex.genbots.bot.Bot> free = new ArrayList<>();
        for (com.dex.genbots.bot.Bot b : plugin.manager().bots()) {
            if (b.body().placed() && !given.containsKey(b.uuid())) free.add(b);
        }
        java.util.Collections.shuffle(free);
        if (spawnFirst) free.sort(java.util.Comparator.comparingInt(b -> b.role() == Role.SPAWN_AFK ? 0 : 1));
        int i = 0;
        for (Map.Entry<String, Integer> e : want.entrySet()) {
            int miss = e.getValue() - have.getOrDefault(e.getKey(), 0);
            while (miss-- > 0 && i < free.size()) give(free.get(i++), e.getKey());
        }
    }

    private void give(com.dex.genbots.bot.Bot b, String group) {
        try {
            var lp = net.luckperms.api.LuckPermsProvider.get();
            if (lp.getGroupManager().getGroup(group) == null) {
                plugin.getLogger().warning("ranks: LuckPerms has no group '" + group + "' (ranks.bots)");
                return;
            }
            var user = lp.getUserManager().getUser(b.uuid());
            if (user == null) return;
            user.transientData().add(net.luckperms.api.node.types.InheritanceNode.builder(group).build());
            given.put(b.uuid(), group);
        } catch (Throwable t) {
            plugin.getLogger().fine("ranks: " + t);
        }
    }

    private void take(UUID id, String group) {
        given.remove(id);
        try {
            var user = net.luckperms.api.LuckPermsProvider.get().getUserManager().getUser(id);
            if (user != null) user.transientData().remove(net.luckperms.api.node.types.InheritanceNode.builder(group).build());
        } catch (Throwable t) {
            plugin.getLogger().fine("ranks: " + t);
        }
    }

    /** For /gb ranks. */
    public List<String> status(Map<String, Integer> ghostHave) {
        Map<String, Integer> have = new java.util.HashMap<>();
        for (String g : given.values()) have.merge(g, 1, Integer::sum);
        List<String> o = new ArrayList<>();
        o.add("&7Rank BOT " + (enabled ? "&a(bật)" : "&c(tắt)") + "&7: " + line(botCounts, have));
        o.add("&7Rank người ảo: " + line(ghostCounts, ghostHave));
        o.add("&8Còn lại là default. Sửa ranks.bots / ranks.ghosts trong config.yml rồi /gb reload.");
        return o;
    }

    private static String line(Map<String, Integer> want, Map<String, Integer> have) {
        if (want.isEmpty()) return "&fkhông có (tất cả default)";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : want.entrySet()) {
            sb.append("&f").append(e.getKey()).append(" &e").append(have.getOrDefault(e.getKey(), 0)).append("&7/")
                    .append(e.getValue()).append("  ");
        }
        return sb.toString();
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

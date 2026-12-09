package com.dex.genbots.net;

import com.dex.genbots.GenBotsPlugin;
import com.dex.genbots.names.NamePool;
import com.dex.genbots.names.Ranks;
import com.dex.genbots.names.Skins;
import com.dex.gencore.config.Cfg;
import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.world.level.GameType;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLoginEvent;

/**
 * Display-only players (owner 08/12): names in the tab list, counted in the server list, in {@code %genbots_online%}
 * and in the lobby count (Redis, with the bots), but nobody in the world: no entity, no chat, not in /list. They come
 * and go over the day like players (count x the hour's share of {@code population.hourly}). Names come from the bot
 * name pool, never one a bot, a player or another ghost uses.
 */
public final class Ghosts implements Listener {

    public record Ghost(UUID uuid, String name, GameProfile profile, int ping, long leaveAt, String group, String team) {
    }

    private final GenBotsPlugin plugin;
    private final Random r = new Random();
    private final Map<String, Ghost> online = new LinkedHashMap<>();
    private final Map<String, Long> lastLeft = new java.util.HashMap<>();

    private boolean enabled;
    private int count;
    private boolean followHours = true;
    private int onlineMin = 30;
    private int onlineMax = 180;
    private int maxStep = 1;
    private String tabName = "auto";
    private String autoFormat = "%luckperms_prefix% %gencolor_tab%";
    private boolean fillAtOnce = true;
    private boolean filled;
    /** Tab text of each ghost, refreshed now and then (the rank look of a player of the same group). */
    private final Map<String, String> shown = new java.util.HashMap<>();
    private int refreshIn = 60;
    private String joinMessage = "";
    private String quitMessage = "";
    private int nextChangeIn;

    public Ghosts(GenBotsPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 100L, 20L);
    }

    public void load(Cfg c) {
        enabled = c.bool("ghosts.enabled", true);
        count = Math.max(0, c.integer("ghosts.count", 0));
        followHours = c.bool("ghosts.follow-hours", true);
        List<String> m = c.list("ghosts.online-minutes");
        try {
            if (m.size() >= 2) {
                int a = Integer.parseInt(m.get(0).trim()), b = Integer.parseInt(m.get(1).trim());
                onlineMin = Math.max(1, Math.min(a, b));
                onlineMax = Math.max(onlineMin, Math.max(a, b));
            }
        } catch (NumberFormatException ignored) {
            // keeps the last
        }
        maxStep = Math.max(1, c.integer("ghosts.max-change-per-minute", 1));
        tabName = c.str("ghosts.tab-name", "auto");
        autoFormat = c.str("ghosts.auto-format", "%luckperms_prefix% %gencolor_tab%");
        fillAtOnce = c.bool("ghosts.fill-at-once", true);
        filled = false;
        refreshIn = 3;
        joinMessage = c.str("ghosts.join-message", "");
        quitMessage = c.str("ghosts.quit-message", "");
        if (!enabled) clearAll(false);
    }

    // ---- who is online ----------------------------------------------------------------------------------------------

    public int count() {
        return online.size();
    }

    public List<Ghost> list() {
        return new ArrayList<>(online.values());
    }

    public boolean has(String name) {
        return online.containsKey(name.toLowerCase(Locale.ROOT));
    }

    /** The number wanted now. */
    public int target() {
        if (!enabled) return 0;
        double f = followHours ? plugin.settings().hourFactor(LocalTime.now().getHour()) : 1.0;
        return (int) Math.round(count * f);
    }

    private void tick() {
        if (!enabled) return;
        long now = System.currentTimeMillis();
        // their time is up: they log off (a few at a time, not all at once)
        int left = 0;
        for (Ghost g : new ArrayList<>(online.values())) {
            if (left >= maxStep) break;
            if (now >= g.leaveAt()) {
                remove(g, true);
                left++;
            }
        }
        if (--refreshIn <= 0) {
            refreshIn = 60;
            refreshNames();
        }
        // owner 09/12: the number wanted right away (start, reload), then they come and go slowly
        if (!filled) {
            filled = true;
            balanceRanks();
            if (!fillAtOnce) return;
            int miss = target() - online.size();
            for (int i = 0; i < miss; i++) add(now);
            nextChangeIn = 60 + r.nextInt(60);
            return;
        }
        if (--nextChangeIn > 0) return;
        nextChangeIn = 20 + r.nextInt(50);
        int want = target();
        int have = online.size();
        int step = 1 + r.nextInt(maxStep);
        if (have < want) {
            for (int i = 0; i < Math.min(step, want - have); i++) add(now);
        } else if (have > want) {
            List<Ghost> all = new ArrayList<>(online.values());
            Collections.shuffle(all, r);
            for (int i = 0; i < Math.min(step, have - want); i++) remove(all.get(i), true);
        }
    }

    private void add(long now) {
        String name = pickName(now);
        if (name == null) return;
        UUID id = NamePool.offlineUuid(name);
        Skins.Skin skin = plugin.skins().of(name);
        GameProfile profile;
        if (skin == null || skin.value() == null || skin.value().isBlank()) {
            profile = new GameProfile(id, name);
        } else {
            Property p = new Property("textures", skin.value(),
                    skin.signature() == null || skin.signature().isBlank() ? null : skin.signature());
            profile = new GameProfile(id, name, new PropertyMap(ImmutableMultimap.of("textures", p)));
        }
        long stay = (onlineMin + r.nextInt(onlineMax - onlineMin + 1)) * 60_000L;
        String group = plugin.ranks().forGhost(groupCounts());
        Ghost g = new Ghost(id, name, profile, 18 + r.nextInt(90), now + stay, group, plugin.ranks().teamName(group, name));
        online.put(name.toLowerCase(Locale.ROOT), g);
        shown.put(name.toLowerCase(Locale.ROOT), tabText(g));
        Packet<?> pk = addPacket(List.of(g));
        Packet<?> team = teamPacket(g, true);
        for (Player p : Bukkit.getOnlinePlayers()) {
            send(p, pk);
            send(p, team);
        }
        say(joinMessage, name);
    }

    private void remove(Ghost g, boolean message) {
        if (online.remove(g.name().toLowerCase(Locale.ROOT)) == null) return;
        lastLeft.put(g.name().toLowerCase(Locale.ROOT), System.currentTimeMillis());
        shown.remove(g.name().toLowerCase(Locale.ROOT));
        Packet<?> pk = new ClientboundPlayerInfoRemovePacket(List.of(g.uuid()));
        Packet<?> team = teamPacket(g, false);
        for (Player p : Bukkit.getOnlinePlayers()) {
            send(p, pk);
            send(p, team);
        }
        if (message) say(quitMessage, g.name());
    }

    private void clearAll(boolean message) {
        for (Ghost g : new ArrayList<>(online.values())) remove(g, message);
    }

    public void stop() {
        clearAll(false);
    }

    private String pickName(long now) {
        List<String> names = new ArrayList<>(plugin.names().names());
        Collections.shuffle(names, r);
        for (String n : names) {
            String low = n.toLowerCase(Locale.ROOT);
            if (online.containsKey(low) || plugin.manager().pending(n) || plugin.manager().bot(n) != null) continue;
            if (Bukkit.getPlayerExact(n) != null || Bukkit.getPlayer(NamePool.offlineUuid(n)) != null) continue;
            Long l = lastLeft.get(low);
            if (l != null && now - l < 20 * 60_000L) continue;
            return n;
        }
        return null;
    }

    // ---- packets ----------------------------------------------------------------------------------------------------

    private Packet<?> addPacket(List<Ghost> gs) {
        List<ClientboundPlayerInfoUpdatePacket.Entry> entries = new ArrayList<>();
        for (Ghost g : gs) {
            String text = shown.getOrDefault(g.name().toLowerCase(Locale.ROOT), g.name());
            Component display = io.papermc.paper.adventure.PaperAdventure.asVanilla(legacy(text));
            entries.add(new ClientboundPlayerInfoUpdatePacket.Entry(g.uuid(), g.profile(), true, g.ping(), GameType.SURVIVAL,
                    display, true, 0, null));
        }
        return new ClientboundPlayerInfoUpdatePacket(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED, ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME), entries);
    }

    /** The ghost in a scoreboard team named like TAB names a player of its rank: sorted with that rank. */
    private static Packet<?> teamPacket(Ghost g, boolean add) {
        net.minecraft.world.scores.PlayerTeam t = new net.minecraft.world.scores.PlayerTeam(
                new net.minecraft.world.scores.Scoreboard(), g.team());
        t.getPlayers().add(g.name());
        return add ? net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(t, true)
                : net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.createRemovePacket(t);
    }

    /**
     * The tab text: "auto" = what a player of the same rank shows (auto-format through PlaceholderAPI on a player of
     * that group, their name swapped for the ghost's), else the LuckPerms prefix + suffix colour + name; or the
     * tab-name of the config (%name%, %prefix%, %suffix%).
     */
    private String tabText(Ghost g) {
        String[] ps = Ranks.prefixSuffix(g.group());
        if (!tabName.equalsIgnoreCase("auto")) {
            return tabName.replace("%prefix%", ps[0]).replace("%suffix%", ps[1]).replace("%name%", g.name());
        }
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            Player sample = null;
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (!g.group().equals(Ranks.groupOf(p.getUniqueId()))) continue;
                sample = p;
                if (com.dex.genbots.GenBotsApi.isBot(p)) break;
            }
            if (sample != null) {
                try {
                    String text = me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(sample, autoFormat);
                    int at = text.lastIndexOf(sample.getName());
                    if (at >= 0) return text.substring(0, at) + g.name() + text.substring(at + sample.getName().length());
                } catch (Throwable ignored) {
                    // below
                }
            }
        }
        return (ps[0].isBlank() ? "" : ps[0] + " ") + (ps[1].isBlank() ? "&f" : ps[1]) + g.name();
    }

    /** Display-only players per rank now. */
    public Map<String, Integer> groupCounts() {
        Map<String, Integer> have = new java.util.HashMap<>();
        for (Ghost g : online.values()) have.merge(g.group(), 1, Integer::sum);
        return have;
    }

    /** ranks.ghosts changed (reload): too many of a rank become default, missing ones are given to "default" ghosts. */
    private void balanceRanks() {
        Map<String, Integer> want = plugin.ranks().enabled() ? plugin.ranks().ghostCounts() : Map.of();
        Map<String, Integer> have = new java.util.HashMap<>();
        List<Ghost> changed = new ArrayList<>();
        for (Ghost g : new ArrayList<>(online.values())) {
            if (g.group().equals("default")) continue;
            int n = have.merge(g.group(), 1, Integer::sum);
            if (n > want.getOrDefault(g.group(), 0)) {
                have.merge(g.group(), -1, Integer::sum);
                changed.add(regroup(g, "default"));
            }
        }
        for (Ghost g : new ArrayList<>(online.values())) {
            if (!g.group().equals("default")) continue;
            String grp = plugin.ranks().forGhost(have);
            if (grp.equals("default")) break;
            have.merge(grp, 1, Integer::sum);
            changed.add(regroup(g, grp));
        }
        if (changed.isEmpty()) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            for (Ghost g : changed) send(p, teamPacket(g, true));
        }
        refreshIn = 0;
    }

    /** The same ghost with another rank (old team removed for everyone). */
    private Ghost regroup(Ghost g, String group) {
        Packet<?> old = teamPacket(g, false);
        for (Player p : Bukkit.getOnlinePlayers()) send(p, old);
        Ghost n = new Ghost(g.uuid(), g.name(), g.profile(), g.ping(), g.leaveAt(), group, plugin.ranks().teamName(group, g.name()));
        online.put(g.name().toLowerCase(Locale.ROOT), n);
        return n;
    }

    /** Every minute: the tab text again (a player of the rank may be online now, a rank colour changed). */
    private void refreshNames() {
        if (online.isEmpty()) return;
        List<ClientboundPlayerInfoUpdatePacket.Entry> changed = new ArrayList<>();
        for (Ghost g : online.values()) {
            String now = tabText(g);
            String key = g.name().toLowerCase(Locale.ROOT);
            if (now.equals(shown.get(key))) continue;
            shown.put(key, now);
            changed.add(new ClientboundPlayerInfoUpdatePacket.Entry(g.uuid(), g.profile(), true, g.ping(), GameType.SURVIVAL,
                    io.papermc.paper.adventure.PaperAdventure.asVanilla(legacy(now)), true, 0, null));
        }
        if (changed.isEmpty()) return;
        Packet<?> pk = new ClientboundPlayerInfoUpdatePacket(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME), changed);
        for (Player p : Bukkit.getOnlinePlayers()) send(p, pk);
    }

    private static final java.util.regex.Pattern HEX = java.util.regex.Pattern.compile("&#([0-9a-fA-F]{6})");
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder().character('&')
            .hexColors().useUnusualXRepeatedCharacterHexFormat().build();

    /** Legacy text with &, section signs, &#rrggbb or &x&r&r... colours. */
    static net.kyori.adventure.text.Component legacy(String text) {
        String t = text.replace('\u00a7', '&');
        java.util.regex.Matcher m = HEX.matcher(t);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            StringBuilder x = new StringBuilder("&x");
            for (char c : m.group(1).toCharArray()) x.append('&').append(c);
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(x.toString()));
        }
        m.appendTail(sb);
        return LEGACY.deserialize(sb.toString());
    }

    private static void send(Player p, Packet<?> pk) {
        if (com.dex.genbots.GenBotsApi.isBot(p)) return;
        try {
            ((CraftPlayer) p).getHandle().connection.send(pk);
        } catch (Throwable ignored) {
            // leaving
        }
    }

    private void say(String format, String name) {
        if (format == null || format.isBlank()) return;
        Bukkit.broadcast(LegacyComponentSerializer.legacyAmpersand().deserialize(format.replace("%player%", name)));
    }

    // ---- events -----------------------------------------------------------------------------------------------------

    /** A real player (or bot) with a ghost's name logs in: the ghost goes first. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onLogin(PlayerLoginEvent e) {
        Ghost g = online.get(e.getPlayer().getName().toLowerCase(Locale.ROOT));
        if (g != null) remove(g, false);
    }

    /** Someone joins: they see the ghosts too (after the server's own tab packets). */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (online.isEmpty() || com.dex.genbots.GenBotsApi.isBot(p)) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!p.isOnline() || online.isEmpty()) return;
            send(p, addPacket(list()));
            for (Ghost g : list()) send(p, teamPacket(g, true));
        }, 10L);
    }

    /** The server list counts them (the bots are counted already: they are on the server). */
    @EventHandler(priority = EventPriority.HIGH)
    public void onPing(PaperServerListPingEvent e) {
        if (online.isEmpty()) return;
        e.setNumPlayers(e.getNumPlayers() + online.size());
        int room = Math.max(0, 12 - e.getListedPlayers().size());
        for (Ghost g : online.values()) {
            if (room-- <= 0) break;
            e.getListedPlayers().add(new PaperServerListPingEvent.ListedPlayerInfo(g.name(), g.uuid()));
        }
    }

    public List<String> status() {
        List<String> o = new ArrayList<>();
        o.add("&7Người chơi ảo (chỉ hiện tab / số online): " + (enabled ? "&abật" : "&ctắt") + " &8- &7đang có &f"
                + online.size() + " &7/ muốn &f" + target() + " &8(count " + count + ")");
        StringBuilder sb = new StringBuilder("&7Tên: &f");
        int i = 0;
        for (Ghost g : online.values()) {
            if (i++ >= 15) {
                sb.append("...");
                break;
            }
            sb.append(g.name()).append(' ');
        }
        if (!online.isEmpty()) o.add(sb.toString());
        return o;
    }
}

package com.dex.genbots.net;

import com.dex.genbots.GenBotsPlugin;
import com.dex.genbots.names.NamePool;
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

    public record Ghost(UUID uuid, String name, GameProfile profile, int ping, long leaveAt) {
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
    private String tabName = "&f%name%";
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
        tabName = c.str("ghosts.tab-name", "&f%name%");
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
        Ghost g = new Ghost(id, name, profile, 18 + r.nextInt(90), now + stay);
        online.put(name.toLowerCase(Locale.ROOT), g);
        Packet<?> pk = addPacket(List.of(g));
        for (Player p : Bukkit.getOnlinePlayers()) send(p, pk);
        say(joinMessage, name);
    }

    private void remove(Ghost g, boolean message) {
        if (online.remove(g.name().toLowerCase(Locale.ROOT)) == null) return;
        lastLeft.put(g.name().toLowerCase(Locale.ROOT), System.currentTimeMillis());
        Packet<?> pk = new ClientboundPlayerInfoRemovePacket(List.of(g.uuid()));
        for (Player p : Bukkit.getOnlinePlayers()) send(p, pk);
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
            Component display = tabName.isBlank() ? null : io.papermc.paper.adventure.PaperAdventure.asVanilla(
                    LegacyComponentSerializer.legacyAmpersand().deserialize(tabName.replace("%name%", g.name())));
            entries.add(new ClientboundPlayerInfoUpdatePacket.Entry(g.uuid(), g.profile(), true, g.ping(), GameType.SURVIVAL,
                    display, true, 0, null));
        }
        return new ClientboundPlayerInfoUpdatePacket(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED, ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
                ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME), entries);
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
            if (p.isOnline() && !online.isEmpty()) send(p, addPacket(list()));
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

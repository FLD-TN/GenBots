package com.dex.genbots;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.Player;

/**
 * For other plugins: is this player one of GenBots' bots? True from the bot's pre-login to its quit. Plugins that do
 * not depend on GenBots check the metadata {@code genbots-bot} (GenPvP plugins) or the permission
 * {@code genbots.bot} (set on every bot, nobody else).
 */
public final class GenBotsApi {

    public static final String PERMISSION = "genbots.bot";
    /** Metadata on every bot (value true): the cheapest check for GenPvP plugins ({@code p.hasMetadata(META)}). */
    public static final String META = "genbots-bot";
    private static final Set<UUID> BOTS = ConcurrentHashMap.newKeySet();

    private GenBotsApi() {
    }

    public static boolean isBot(UUID id) {
        return id != null && BOTS.contains(id);
    }

    public static boolean isBot(Player p) {
        return p != null && BOTS.contains(p.getUniqueId());
    }

    public static int count() {
        return BOTS.size();
    }

    static void add(UUID id) {
        BOTS.add(id);
    }

    static void remove(UUID id) {
        BOTS.remove(id);
    }

    static void clear() {
        BOTS.clear();
    }
}

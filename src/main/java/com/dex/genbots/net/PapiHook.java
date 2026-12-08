package com.dex.genbots.net;

import com.dex.genbots.GenBotsApi;
import com.dex.genbots.GenBotsPlugin;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

/**
 * {@code %genbots_online%} = players + bots + display-only players (for the TAB header, scoreboards...),
 * {@code %genbots_real%}, {@code %genbots_bots%}, {@code %genbots_ghosts%}. Counted on the main thread each second.
 */
public final class PapiHook extends PlaceholderExpansion {

    private final GenBotsPlugin plugin;
    private volatile int real;
    private volatile int bots;
    private volatile int ghosts;

    public PapiHook(GenBotsPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::count, 20L, 20L);
    }

    private void count() {
        int rl = 0, b = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (GenBotsApi.isBot(p)) b++;
            else rl++;
        }
        real = rl;
        bots = b;
        ghosts = plugin.ghosts() == null ? 0 : plugin.ghosts().count();
    }

    @Override
    public String getIdentifier() {
        return "genbots";
    }

    @Override
    public String getAuthor() {
        return "Dex";
    }

    @Override
    public String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        return switch (params.toLowerCase(java.util.Locale.ROOT)) {
            case "online" -> String.valueOf(real + bots + ghosts);
            case "real" -> String.valueOf(real);
            case "bots" -> String.valueOf(bots);
            case "ghosts" -> String.valueOf(ghosts);
            default -> null;
        };
    }
}

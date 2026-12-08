package com.dex.genbots;

import com.dex.genbots.bot.Bot;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.Locale;
import java.util.UUID;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

/** What happens to bots on the server: hits, deaths, respawns, world changes, chat that names them. */
final class BotListener implements Listener {

    private final GenBotsPlugin plugin;

    BotListener(GenBotsPlugin plugin) {
        this.plugin = plugin;
    }

    /** A real player logging in with a bot's name takes the name for good. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        if (e.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) return;
        String name = e.getName();
        if (plugin.manager().pending(name) || !plugin.names().contains(name)) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            plugin.names().retire(name);
            Bot b = plugin.manager().bot(name);
            if (b != null) plugin.manager().remove(b, plugin.settings().quitMessage);
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent e) {
        if (GenBotsApi.isBot(e.getPlayer()) && !plugin.settings().joinMessage) e.joinMessage(null);
        else if (!e.getPlayer().hasPlayedBefore()) plugin.chat().helper().onFirstJoin(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        plugin.routes().cancel(p.getUniqueId());
        plugin.chat().helper().forget(p.getUniqueId());
        if (GenBotsApi.isBot(p) && !plugin.settings().quitMessage) e.quitMessage(null);
    }

    /** A kick before the bot's own listener is in place (during the join): who and why, for the log. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onKick(org.bukkit.event.player.PlayerKickEvent e) {
        if (!GenBotsApi.isBot(e.getPlayer())) return;
        String who = StackWalker.getInstance().walk(s -> s.map(StackWalker.StackFrame::getClassName)
                .filter(c -> !c.startsWith("com.dex.genbots.") && !c.startsWith("net.minecraft.")
                        && !c.startsWith("org.bukkit.") && !c.startsWith("io.papermc.") && !c.startsWith("java.")
                        && !c.startsWith("jdk.") && !c.startsWith("com.destroystokyo.") && !c.startsWith("io.netty.")
                        && !c.startsWith("sun."))
                .findFirst().orElse("server"));
        plugin.getLogger().warning("Bot " + e.getPlayer().getName() + " kicked (" + e.getCause() + "): "
                + PlainTextComponentSerializer.plainText().serialize(e.reason()) + " by " + who
                + (e.isCancelled() ? " [cancelled]" : ""));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Bot bot = plugin.manager().bot(victim.getUniqueId());
        if (bot == null || bot.brain() == null) return;
        Player attacker = attacker(e.getDamager());
        if (attacker != null && attacker != victim) bot.brain().onAttacked(attacker);
    }

    private static Player attacker(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof Projectile pr && pr.getShooter() instanceof Player p) return p;
        return null;
    }

    /**
     * Bots die like players (kill feed, kill / death, EXP / Level of the killer). Owner 08/12: killed by a real player
     * a bot drops its items like a player; killed by another bot (or anything else) it drops nothing. GenItems gives
     * the bot its gear again when it respawns.
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onDeath(PlayerDeathEvent e) {
        Player dead = e.getPlayer();
        Player killer = dead.getKiller();
        Bot bot = plugin.manager().bot(dead.getUniqueId());
        if (bot != null) {
            // owner 08/12: a bot loses everything on death like a player; killed by anyone (player or bot) its
            // items drop and anyone may pick them up; any other death: they are just gone (respawn = kit)
            e.setKeepInventory(false);
            if (killer != null && killer != dead) {
                // the keepInventory gamerule leaves the drop list empty: fill it from the inventory
                if (e.getDrops().isEmpty()) {
                    for (org.bukkit.inventory.ItemStack it : dead.getInventory().getContents()) {
                        if (it != null && !it.getType().isAir()) e.getDrops().add(it.clone());
                    }
                }
            } else {
                e.getDrops().clear();
            }
            e.setKeepLevel(true);
            e.setDroppedExp(0);
            if (bot.brain() != null) bot.brain().onDeath();
            plugin.chat().trigger(bot, "death", "%killer%", killer == null ? "" : killer.getName(),
                    "%player%", killer == null ? "" : killer.getName());
        }
        if (killer != null && killer != dead) {
            Bot k = plugin.manager().bot(killer.getUniqueId());
            if (k != null) {
                plugin.chat().trigger(k, "kill", "%player%", dead.getName());
                if (k.brain() != null) k.brain().onKill(dead.getLocation());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        if (!GenBotsApi.isBot(id)) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            Bot b = plugin.manager().bot(id);
            if (b != null && b.brain() != null) b.brain().onRespawn();
        });
        // after GenKits' respawn kit
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Bot b = plugin.manager().bot(id);
            if (b != null && b.body().placed() && !b.player().isDead()) plugin.gear().onRespawn(b.player(), b.random(), b.role());
        }, 10L);
    }

    /** A bot picked something up: wear / hold it when better. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(org.bukkit.event.entity.EntityPickupItemEvent e) {
        if (!(e.getEntity() instanceof Player p) || !GenBotsApi.isBot(p)) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline() && !p.isDead()) plugin.gear().equipBest(p);
        }, 2L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorld(PlayerChangedWorldEvent e) {
        Bot b = plugin.manager().bot(e.getPlayer().getUniqueId());
        if (b != null && b.brain() != null) b.brain().onWorldChanged();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        if (GenBotsApi.isBot(p)) return;
        String text = PlainTextComponentSerializer.plainText().serialize(e.message());
        Bukkit.getScheduler().runTask(plugin, () -> plugin.chat().heard(p, text));
    }

    /** Real players guessing a chat game (the game plugin may cancel guesses): bots stay out of that game. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onChatGameGuess(AsyncChatEvent e) {
        if (!GenBotsApi.isBot(e.getPlayer()) && plugin.chatGames() != null) plugin.chatGames().playerChat();
    }

    /** {@code /msg <bot> ...}: maybe a short reply. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (GenBotsApi.isBot(p)) return;
        String[] a = e.getMessage().substring(1).split("\\s+");
        if (a.length < 3) return;
        String cmd = a[0].toLowerCase(Locale.ROOT);
        int colon = cmd.indexOf(':');
        if (colon >= 0) cmd = cmd.substring(colon + 1);
        if (!cmd.equals("msg") && !cmd.equals("tell") && !cmd.equals("w") && !cmd.equals("whisper")
                && !cmd.equals("m") && !cmd.equals("t") && !cmd.equals("pm") && !cmd.equals("emsg")) {
            return;
        }
        Bot b = plugin.manager().bot(a[1]);
        if (b != null) plugin.chat().reply(b, p.getName());
    }
}

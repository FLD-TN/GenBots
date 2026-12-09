package com.dex.genbots;

import com.dex.genbots.chat.BotChat;
import com.dex.genbots.names.NamePool;
import com.dex.genbots.names.Skins;
import com.dex.genbots.nav.PathJob;
import com.dex.genbots.nav.Pathfinder;
import com.dex.genbots.nav.Routes;
import com.dex.genbots.world.Points;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.config.Messages;
import java.io.File;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * GenBots: player bots for GenPvP. They join like players (TAB, online count, join / quit), walk, parkour to farm
 * points, change worlds, fight, chat from fixed lines. Spec: GENBOTS_SPEC.md.
 */
public final class GenBotsPlugin extends JavaPlugin {

    private Settings settings;
    private Messages messages;
    private BotState state;
    private NamePool names;
    private final Skins skins = new Skins();
    private Points points;
    private Routes routes;
    private Pathfinder pathfinder;
    private BotChat chat;
    private BotManager manager;
    private final com.dex.genbots.world.NpcSpots npcs = new com.dex.genbots.world.NpcSpots();
    private com.dex.genbots.learn.MoveLearner learner;
    private final com.dex.genbots.gear.Gear gear = new com.dex.genbots.gear.Gear();
    private com.dex.genbots.social.ClanLife clans;
    private com.dex.genbots.play.Activities activities;
    private com.dex.genbots.play.ChatGames chatGames;
    private com.dex.genbots.play.DropCleaner drops;
    private com.dex.genbots.net.LobbyCount lobby;
    private com.dex.genbots.net.Ghosts ghosts;
    private final com.dex.genbots.names.Ranks ranks = new com.dex.genbots.names.Ranks(this);

    @Override
    public void onEnable() {
        state = new BotState(getDataFolder(), getLogger());
        names = new NamePool(getDataFolder(), getLogger());
        points = new Points(getDataFolder(), getLogger());
        routes = new Routes(getDataFolder(), getLogger());
        pathfinder = new Pathfinder(points);
        learner = new com.dex.genbots.learn.MoveLearner(this);
        getServer().getPluginManager().registerEvents(learner, this);
        chat = new BotChat(this);
        manager = new BotManager(this);
        clans = new com.dex.genbots.social.ClanLife(this);
        activities = new com.dex.genbots.play.Activities(this);
        chatGames = new com.dex.genbots.play.ChatGames(this);
        drops = new com.dex.genbots.play.DropCleaner(this);
        getServer().getPluginManager().registerEvents(drops, this);
        lobby = new com.dex.genbots.net.LobbyCount(this);
        ghosts = new com.dex.genbots.net.Ghosts(this);
        getServer().getPluginManager().registerEvents(ghosts, this);
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                new com.dex.genbots.net.PapiHook(this).register();
            } catch (Throwable t) {
                getLogger().warning("PlaceholderAPI: " + t);
            }
        }
        reload();
        getServer().getPluginManager().registerEvents(new BotListener(this), this);
        GbCommand cmd = new GbCommand(this);
        PluginCommand pc = getCommand("genbots");
        if (pc != null) {
            pc.setExecutor(cmd);
            pc.setTabCompleter(cmd);
        }
        PluginCommand hc = getCommand("helper");
        if (hc != null) {
            hc.setExecutor((sender, command, label, args) -> {
                if (!(sender instanceof org.bukkit.entity.Player p)) {
                    sender.sendMessage("Chỉ người chơi dùng được /helper.");
                    return true;
                }
                chat.helper().onCommand(p, String.join(" ", args));
                return true;
            });
            hc.setTabCompleter((sender, command, label, args) -> java.util.List.of());
        }
        Bukkit.getScheduler().runTaskTimer(this, manager::tick, 1L, 1L);
        getLogger().info("GenBots on: " + (state.enabled() ? "bots on" : "bots off") + ", count " + state.count());
    }

    @Override
    public void onDisable() {
        if (lobby != null) lobby.stop();
        if (ghosts != null) ghosts.stop();
        if (manager != null) manager.removeAll();
        if (learner != null) learner.save();
        if (chat != null) {
            chat.ai().stop();
            chat.helper().stop();
        }
        if (pathfinder != null) pathfinder.clear();
        GenBotsApi.clear();
    }

    /** Reads every file again (bots online stay). */
    public void reload() {
        Cfg config = Cfg.load(this, "config.yml");
        gear.load(config);
        ranks.load(config);
        if (clans != null) clans.load(config);
        if (activities != null) activities.load(config);
        if (chatGames != null) chatGames.load(config);
        if (drops != null) drops.load(config);
        if (lobby != null) lobby.load(config);
        if (ghosts != null) ghosts.load(config);
        if (learner != null) learner.configure(config.bool("learn.enabled", true), config.integer("learn.min-samples", 5000));
        settings = new Settings(config);
        messages = new Messages(Cfg.load(this, "messages.yml"));
        state.load(config.bool("default-enabled", false), config.integer("default-count", 10));
        File root = getServer().getWorldContainer();
        File pluginsDir = getDataFolder().getParentFile();
        names.load(Cfg.load(this, "names.yml"), pluginsDir, root);
        skins.load(getDataFolder(), pluginsDir, config.str("skins.import-from", "LeDatClone-Backend/profiles.yml"), getLogger());
        points.load();
        routes.load();
        pathfinder.configure(settings.navBudget, new PathJob.Settings(settings.navMaxNodes, settings.navMaxDrop,
                settings.navMaxGap, settings.parkour, settings.jumpCost));
        chat.load(Cfg.load(this, "chat.yml"));
    }

    public Settings settings() {
        return settings;
    }

    public Messages messages() {
        return messages;
    }

    public BotState state() {
        return state;
    }

    public NamePool names() {
        return names;
    }

    public Skins skins() {
        return skins;
    }

    public Points points() {
        return points;
    }

    public Routes routes() {
        return routes;
    }

    public Pathfinder pathfinder() {
        return pathfinder;
    }

    public BotChat chat() {
        return chat;
    }

    public com.dex.genbots.gear.Gear gear() {
        return gear;
    }

    public com.dex.genbots.learn.MoveLearner learner() {
        return learner;
    }

    public com.dex.genbots.world.NpcSpots npcs() {
        return npcs;
    }

    public com.dex.genbots.social.ClanLife clans() {
        return clans;
    }

    public com.dex.genbots.play.Activities activities() {
        return activities;
    }

    public com.dex.genbots.play.ChatGames chatGames() {
        return chatGames;
    }

    public com.dex.genbots.net.LobbyCount lobby() {
        return lobby;
    }

    public com.dex.genbots.names.Ranks ranks() {
        return ranks;
    }

    public com.dex.genbots.net.Ghosts ghosts() {
        return ghosts;
    }

    public BotManager manager() {
        return manager;
    }

    /** Off / passive / active where this spot is: safe zones are off, then {@code /gb combat}, then config.yml. */
    public Settings.CombatMode combatMode(Location at) {
        if (at.getWorld() == null) return Settings.CombatMode.OFF;
        String w = at.getWorld().getName();
        if (points.in(Points.ZoneKind.SAFE, w, at.getX(), at.getY(), at.getZ())) return Settings.CombatMode.OFF;
        Settings.CombatMode o = state.combat(w);
        if (o != null) return o;
        Settings.WorldRule rule = settings.rule(w);
        return rule == null ? Settings.CombatMode.OFF : rule.combat();
    }

    /** Where bots of this world appear: {@code worlds.<w>.spawn} ("x y z [yaw pitch]"), else the world's spawn. */
    public Location spawnOf(World w) {
        if (w == null) return null;
        Settings.WorldRule rule = settings.rule(w.getName());
        if (rule != null && rule.spawn() != null && !rule.spawn().isBlank()) {
            String[] p = rule.spawn().trim().split("[\\s,]+");
            try {
                if (p.length >= 3) {
                    return new Location(w, Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]),
                            p.length >= 4 ? Float.parseFloat(p[3]) : 0f, p.length >= 5 ? Float.parseFloat(p[4]) : 0f);
                }
            } catch (NumberFormatException ignored) {
                // world spawn below
            }
        }
        return w.getSpawnLocation().add(0.5, 0, 0.5);
    }
}

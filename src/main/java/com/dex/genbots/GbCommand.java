package com.dex.genbots;

import com.dex.genbots.bot.Bot;
import com.dex.genbots.nav.Route;
import com.dex.genbots.world.Points;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

/** {@code /gb}: staff commands of GenBots. */
final class GbCommand implements TabExecutor {

    private static final List<String> SUBS = List.of("on", "off", "setcount", "kick", "list", "clans", "chatgames", "lobby", "ghosts", "ranks", "tp", "info", "point",
            "zone", "route", "combat", "chatevent", "chat", "learn", "reload");

    private final GenBotsPlugin plugin;
    private final java.util.Map<java.util.UUID, int[][]> zoneSel = new java.util.HashMap<>();

    GbCommand(GenBotsPlugin plugin) {
        this.plugin = plugin;
    }

    private void msg(CommandSender to, String key, Object... ph) {
        plugin.messages().send(to, key, ph);
    }

    @Override
    public boolean onCommand(CommandSender s, Command command, String label, String[] a) {
        if (!s.hasPermission("genbots.admin")) {
            msg(s, "no-permission");
            return true;
        }
        if (a.length == 0) {
            msg(s, "help");
            return true;
        }
        BotManager m = plugin.manager();
        switch (a[0].toLowerCase(Locale.ROOT)) {
            case "on" -> {
                plugin.state().enabled(true);
                msg(s, "on", "count", plugin.state().count());
            }
            case "off" -> {
                plugin.state().enabled(false);
                msg(s, "off");
            }
            case "setcount" -> {
                if (a.length < 2) {
                    msg(s, "usage", "usage", "/gb setcount <số>");
                    return true;
                }
                int n;
                try {
                    n = Integer.parseInt(a[1]);
                } catch (NumberFormatException ex) {
                    msg(s, "not-number", "value", a[1]);
                    return true;
                }
                n = Math.max(0, Math.min(n, plugin.names().names().size()));
                plugin.state().count(n);
                msg(s, "count-set", "count", n, "online", m.bots().size());
            }
            case "kick" -> {
                if (a.length < 2) {
                    msg(s, "usage", "usage", "/gb kick <tên|all>");
                    return true;
                }
                if (a[1].equalsIgnoreCase("all")) {
                    int n = m.bots().size();
                    m.removeAll();
                    msg(s, "kicked-all", "count", n);
                } else {
                    Bot b = m.bot(a[1]);
                    if (b == null) {
                        msg(s, "no-bot", "name", a[1]);
                        return true;
                    }
                    m.remove(b, plugin.settings().quitMessage);
                    msg(s, "kicked", "name", b.name());
                }
            }
            case "list" -> {
                List<Bot> bots = m.bots();
                msg(s, "list-head", "online", bots.size(), "target", m.target(), "count", plugin.state().count(),
                        "state", plugin.state().enabled() ? plugin.messages().text("state-on")
                                : plugin.messages().text("state-off"), "pending", m.pendingCount());
                StringBuilder sb = new StringBuilder();
                for (Bot b : bots) {
                    if (sb.length() > 0) sb.append("&7, ");
                    sb.append("&f").append(b.name()).append(" &8(").append(b.player().getWorld().getName()).append(", ")
                            .append(b.role().label()).append(")");
                }
                if (sb.length() > 0) msg(s, "list-line", "bots", sb.toString());
            }
            case "ranks" -> {
                for (String l : plugin.ranks().status(plugin.ghosts().groupCounts())) {
                    s.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', l));
                }
            }
            case "ghosts" -> {
                for (String l : plugin.ghosts().status()) s.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', l));
            }
            case "lobby" -> {
                for (String l : plugin.lobby().status()) s.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', l));
            }
            case "clans" -> {
                java.util.Map<com.dex.genbots.bot.Role, Integer> roles = new java.util.EnumMap<>(com.dex.genbots.bot.Role.class);
                for (Bot b : m.bots()) roles.merge(b.role(), 1, Integer::sum);
                StringBuilder head = new StringBuilder("&7Vai BOT: ");
                for (com.dex.genbots.bot.Role ro : com.dex.genbots.bot.Role.values()) {
                    head.append("&f").append(ro.label()).append(" &e").append(roles.getOrDefault(ro, 0)).append("  ");
                }
                s.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', head.toString()));
                List<String> lines = plugin.clans() == null ? List.of() : plugin.clans().report();
                if (lines.isEmpty()) s.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&7Chưa có bang nào của BOT."));
                for (String l : lines) s.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', l));
            }
            case "chatgames" -> {
                if (a.length >= 2 && a[1].equalsIgnoreCase("force")) {
                    plugin.chatGames().forceNext();
                    s.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                            "&aGame ChatGames kế tiếp: BOT chắc chắn chơi và trả lời đúng. &7Xem lại bằng &e/gb chatgames"));
                    return true;
                }
                for (String l : plugin.chatGames().status()) s.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', l));
            }
            case "tp" -> {
                if (!(s instanceof Player p) || a.length < 2) {
                    msg(s, "usage", "usage", "/gb tp <bot>");
                    return true;
                }
                Bot b = m.bot(a[1]);
                if (b == null) {
                    msg(s, "no-bot", "name", a[1]);
                    return true;
                }
                p.teleport(b.player().getLocation());
            }
            case "info" -> {
                if (a.length < 2) {
                    msg(s, "usage", "usage", "/gb info <bot>");
                    return true;
                }
                Bot b = m.bot(a[1]);
                if (b == null) {
                    msg(s, "no-bot", "name", a[1]);
                    return true;
                }
                Location l = b.player().getLocation();
                long left = Math.max(0, (b.sessionEnd() - System.currentTimeMillis()) / 60_000L);
                msg(s, "info", "name", b.name(), "world", l.getWorld().getName(),
                        "x", l.getBlockX(), "y", l.getBlockY(), "z", l.getBlockZ(),
                        "doing", b.brain() == null ? "-" : b.brain().describe(), "persona", b.persona().id(),
                        "health", Math.round(b.player().getHealth()), "minutes", left, "ping", b.body().ping(),
                        "mode", plugin.combatMode(l).name().toLowerCase(Locale.ROOT));
            }
            case "point" -> point(s, a);
            case "zone" -> zone(s, a);
            case "route" -> route(s, a);
            case "combat" -> {
                if (a.length < 3) {
                    msg(s, "usage", "usage", "/gb combat <world> <off|passive|active|config>");
                    return true;
                }
                if (a[2].equalsIgnoreCase("config")) {
                    plugin.state().combat(a[1], null);
                } else {
                    plugin.state().combat(a[1], Settings.mode(a[2]));
                }
                Settings.WorldRule rule = plugin.settings().rule(a[1]);
                Settings.CombatMode now = plugin.state().combat(a[1]);
                if (now == null) now = rule == null ? Settings.CombatMode.OFF : rule.combat();
                msg(s, "combat-set", "world", a[1], "mode", now.name().toLowerCase(Locale.ROOT));
            }
            case "chatevent" -> {
                if (a.length < 2) {
                    msg(s, "usage", "usage", "/gb chatevent <nhóm> [tên]");
                    return true;
                }
                String name = a.length >= 3 ? String.join(" ", java.util.Arrays.copyOfRange(a, 2, a.length)) : "";
                int n = plugin.chat().event(a[1], name);
                msg(s, "chatevent", "count", n);
            }
            case "learn" -> {
                var l = plugin.learner();
                if (a.length >= 2 && a[1].equalsIgnoreCase("reset")) {
                    l.reset();
                    msg(s, "learn-reset");
                    return true;
                }
                msg(s, "learn-info", "samples", l.samples(), "ready", l.ready() ? "có" : "chưa",
                        "bhop", l.bhopRate() == null ? "-" : String.format(java.util.Locale.ROOT, "%.0f%%", l.bhopRate() * 100),
                        "turn", l.turnP90() == null ? "-" : String.format(java.util.Locale.ROOT, "%.1f", l.turnP90()),
                        "pitch", l.pitchMedian() == null ? "-" : String.format(java.util.Locale.ROOT, "%.0f", l.pitchMedian()));
            }
            case "chat" -> {
                if (a.length < 2 || !a[1].equalsIgnoreCase("refresh")) {
                    msg(s, "usage", "usage", "/gb chat refresh");
                    return true;
                }
                if (!plugin.chat().ai().refreshNow()) {
                    msg(s, "ai-off");
                    return true;
                }
                msg(s, "ai-refresh");
            }
            case "reload" -> {
                plugin.reload();
                msg(s, "reloaded");
            }
            default -> msg(s, "help");
        }
        return true;
    }

    private void point(CommandSender s, String[] a) {
        Points pts = plugin.points();
        String sub = a.length >= 2 ? a[1].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "add" -> {
                if (!(s instanceof Player p) || a.length < 3) {
                    msg(s, "usage", "usage", "/gb point add <tên> [farm|afk|walk]");
                    return;
                }
                Points.Type t = a.length >= 4 ? Points.parse(Points.Type.class, a[3], null) : Points.Type.FARM;
                if (t == null) {
                    msg(s, "usage", "usage", "/gb point add <tên> [farm|afk|walk]");
                    return;
                }
                Location l = p.getLocation();
                pts.put(new Points.Point(a[2], l.getWorld().getName(), l.getBlockX() + 0.5, l.getY(),
                        l.getBlockZ() + 0.5, l.getYaw(), t));
                msg(s, "point-added", "name", a[2], "type", t.name().toLowerCase(Locale.ROOT));
            }
            case "remove" -> {
                if (a.length < 3) {
                    msg(s, "usage", "usage", "/gb point remove <tên>");
                    return;
                }
                msg(s, pts.removePoint(a[2]) ? "point-removed" : "no-point", "name", a[2]);
            }
            case "list" -> {
                List<Points.Point> l = pts.points();
                msg(s, "point-head", "count", l.size());
                for (Points.Point p : l) {
                    msg(s, "point-line", "name", p.name(), "type", p.type().name().toLowerCase(Locale.ROOT),
                            "world", p.world(), "x", (int) Math.floor(p.x()), "y", (int) Math.floor(p.y()),
                            "z", (int) Math.floor(p.z()), "routes", plugin.routes().to(p.name()).size());
                }
            }
            default -> msg(s, "usage", "usage", "/gb point <add|remove|list>");
        }
    }

    private void zone(CommandSender s, String[] a) {
        Points pts = plugin.points();
        String sub = a.length >= 2 ? a[1].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "pos1", "pos2" -> {
                if (!(s instanceof Player p)) return;
                int[][] sel = zoneSel.computeIfAbsent(p.getUniqueId(), k -> new int[2][]);
                Location l = p.getLocation();
                sel[sub.equals("pos1") ? 0 : 1] = new int[]{l.getBlockX(), l.getBlockY(), l.getBlockZ()};
                msg(s, "zone-pos", "pos", sub, "x", l.getBlockX(), "y", l.getBlockY(), "z", l.getBlockZ());
            }
            case "add" -> {
                if (!(s instanceof Player p) || a.length < 3) {
                    msg(s, "usage", "usage", "/gb zone add <tên> [avoid|safe]");
                    return;
                }
                int[][] sel = zoneSel.get(p.getUniqueId());
                if (sel == null || sel[0] == null || sel[1] == null) {
                    msg(s, "zone-no-selection");
                    return;
                }
                Points.ZoneKind k = a.length >= 4 ? Points.parse(Points.ZoneKind.class, a[3], null) : Points.ZoneKind.AVOID;
                if (k == null) {
                    msg(s, "usage", "usage", "/gb zone add <tên> [avoid|safe]");
                    return;
                }
                pts.put(new Points.Zone(a[2], p.getWorld().getName(), Math.min(sel[0][0], sel[1][0]),
                        Math.min(sel[0][1], sel[1][1]), Math.min(sel[0][2], sel[1][2]), Math.max(sel[0][0], sel[1][0]),
                        Math.max(sel[0][1], sel[1][1]), Math.max(sel[0][2], sel[1][2]), k));
                msg(s, "zone-added", "name", a[2], "kind", k.name().toLowerCase(Locale.ROOT));
            }
            case "remove" -> {
                if (a.length < 3) {
                    msg(s, "usage", "usage", "/gb zone remove <tên>");
                    return;
                }
                msg(s, pts.removeZone(a[2]) ? "zone-removed" : "no-zone", "name", a[2]);
            }
            case "list" -> {
                List<Points.Zone> l = pts.zones();
                msg(s, "zone-head", "count", l.size());
                for (Points.Zone z : l) {
                    msg(s, "zone-line", "name", z.name(), "kind", z.kind().name().toLowerCase(Locale.ROOT),
                            "world", z.world(), "min", z.minX() + " " + z.minY() + " " + z.minZ(),
                            "max", z.maxX() + " " + z.maxY() + " " + z.maxZ());
                }
            }
            default -> msg(s, "usage", "usage", "/gb zone <pos1|pos2|add|remove|list>");
        }
    }

    private void route(CommandSender s, String[] a) {
        String sub = a.length >= 2 ? a[1].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "record" -> {
                if (!(s instanceof Player p) || a.length < 3 || !a[2].matches("[A-Za-z0-9_-]{1,32}")) {
                    msg(s, "usage", "usage", "/gb route record <tên>");
                    return;
                }
                plugin.routes().start(p, a[2]);
                msg(s, "route-recording", "name", a[2]);
            }
            case "stop" -> {
                if (!(s instanceof Player p)) return;
                if (!plugin.routes().recording(p)) {
                    msg(s, "route-not-recording");
                    return;
                }
                Route r = plugin.routes().stop(p, plugin.points());
                if (r == null) msg(s, "route-too-short");
                else msg(s, "route-saved", "name", r.name(), "samples", r.samples().size(),
                        "point", r.point() == null ? "-" : r.point());
            }
            case "list" -> {
                List<Route> l = plugin.routes().all();
                msg(s, "route-head", "count", l.size());
                for (Route r : l) {
                    msg(s, "route-line", "name", r.name(), "world", r.world(), "samples", r.samples().size(),
                            "point", r.point() == null ? "-" : r.point());
                }
            }
            case "remove" -> {
                if (a.length < 3) {
                    msg(s, "usage", "usage", "/gb route remove <tên>");
                    return;
                }
                msg(s, plugin.routes().remove(a[2]) ? "route-removed" : "no-route", "name", a[2]);
            }
            case "test" -> {
                if (a.length < 4) {
                    msg(s, "usage", "usage", "/gb route test <tên> <bot>");
                    return;
                }
                Route r = plugin.routes().get(a[2]);
                Bot b = plugin.manager().bot(a[3]);
                if (r == null) {
                    msg(s, "no-route", "name", a[2]);
                    return;
                }
                if (b == null || b.brain() == null) {
                    msg(s, "no-bot", "name", a[3]);
                    return;
                }
                if (!b.player().getWorld().getName().equals(r.world())) {
                    msg(s, "route-other-world", "world", r.world());
                    return;
                }
                b.brain().test(r);
                msg(s, "route-testing", "name", r.name(), "bot", b.name());
            }
            default -> msg(s, "usage", "usage", "/gb route <record|stop|list|remove|test>");
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command command, String label, String[] a) {
        if (!s.hasPermission("genbots.admin")) return List.of();
        if (a.length == 1) return filter(SUBS, a[0]);
        String sub = a[0].toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        if (a.length == 2) {
            switch (sub) {
                case "chatgames" -> out.add("force");
                case "kick", "tp", "info" -> {
                    if (sub.equals("kick")) out.add("all");
                    for (Bot b : plugin.manager().bots()) out.add(b.name());
                }
                case "point" -> out.addAll(List.of("add", "remove", "list"));
                case "zone" -> out.addAll(List.of("pos1", "pos2", "add", "remove", "list"));
                case "route" -> out.addAll(List.of("record", "stop", "list", "remove", "test"));
                case "combat" -> out.addAll(plugin.settings().worlds.keySet());
                case "chatevent" -> out.addAll(List.of("event-start", "koth", "outpost"));
                default -> {
                }
            }
            return filter(out, a[1]);
        }
        if (a.length == 3) {
            switch (sub) {
                case "point" -> {
                    if (a[1].equalsIgnoreCase("remove")) for (Points.Point p : plugin.points().points()) out.add(p.name());
                }
                case "zone" -> {
                    if (a[1].equalsIgnoreCase("remove")) for (Points.Zone z : plugin.points().zones()) out.add(z.name());
                }
                case "route" -> {
                    if (a[1].equalsIgnoreCase("remove") || a[1].equalsIgnoreCase("test")) {
                        for (Route r : plugin.routes().all()) out.add(r.name());
                    }
                }
                case "combat" -> out.addAll(List.of("off", "passive", "active", "config"));
                default -> {
                }
            }
            return filter(out, a[2]);
        }
        if (a.length == 4) {
            if (sub.equals("point") && a[1].equalsIgnoreCase("add")) out.addAll(List.of("farm", "afk", "walk"));
            if (sub.equals("zone") && a[1].equalsIgnoreCase("add")) out.addAll(List.of("avoid", "safe"));
            if (sub.equals("route") && a[1].equalsIgnoreCase("test")) {
                for (Bot b : plugin.manager().bots()) out.add(b.name());
            }
            return filter(out, a[3]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> in, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String s : in) if (s.toLowerCase(Locale.ROOT).startsWith(p)) out.add(s);
        return out;
    }
}

package com.dex.genbots.chat;

import com.dex.genbots.GenBotsPlugin;
import com.dex.genbots.bot.Bot;
import com.dex.gencore.config.Cfg;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Bot chat from the lines of {@code chat.yml} and the Gemini-written pools ({@link AiLines}). Questions to the
 * server's AI guide go to {@link HelperAi} (HelperAI, called with @helper / @ai / @bot), never to a bot. A line is picked for what just happened (joined, died, killed someone, was named, someone said
 * hi, an event started...), then written the way players type (no accents, short forms, a typo, a ":v"), after a
 * typing pause. Rate limits: one line per bot per {@code per-bot-cooldown-seconds}, {@code max-per-minute} for the
 * whole server.
 */
public final class BotChat {

    private final GenBotsPlugin plugin;
    private final Random r = new Random();
    private Cfg cfg;
    private boolean enabled;
    private int perBotCooldown;
    private int maxPerMinute;
    private int typeMin;
    private int typeMax;
    private final Map<String, List<String>> lines = new HashMap<>();
    private final Map<String, Double> chance = new HashMap<>();
    private final Map<String, String> abbreviations = new LinkedHashMap<>();
    private List<String> suffixes = List.of();
    private List<Pattern> greet = List.of();
    private double noAccent;
    private double lower;
    private double abbreviate;
    private double typo;
    private double suffix;
    private final Map<UUID, Long> lastSaid = new HashMap<>();
    private final Deque<Long> sentTimes = new ArrayDeque<>();
    private final Map<String, Deque<String>> recent = new HashMap<>();
    private final AiLines ai;
    private final HelperAi helper;

    public BotChat(GenBotsPlugin plugin) {
        this.plugin = plugin;
        this.ai = new AiLines(plugin);
        this.helper = new HelperAi(plugin, ai);
    }

    public AiLines ai() {
        return ai;
    }

    /** A line of {@code group} not said lately: from the AI pool ({@code ai.share}) or chat.yml. Null: none. */
    private String[] pick(String group) {
        List<String> own = lines.getOrDefault(group, List.of());
        List<String> gen = ai.pool(group);
        boolean fromAi = !gen.isEmpty() && (own.isEmpty() || r.nextDouble() < ai.share());
        List<String> from = fromAi ? gen : own;
        if (from.isEmpty()) return null;
        String line = AiLines.pickFresh(from, recent.computeIfAbsent(group, k -> new ArrayDeque<>()), r);
        return new String[] {line, fromAi ? "ai" : ""};
    }

    public void load(Cfg c) {
        cfg = c;
        enabled = c.bool("enabled", false);
        ai.load(c);
        helper.load(c);
        perBotCooldown = c.integer("per-bot-cooldown-seconds", 120);
        maxPerMinute = c.integer("max-per-minute", 4);
        List<String> t = c.list("typing-delay-seconds");
        typeMin = 2;
        typeMax = 6;
        if (t.size() >= 2) {
            try {
                typeMin = Integer.parseInt(t.get(0).trim());
                typeMax = Math.max(typeMin, Integer.parseInt(t.get(1).trim()));
            } catch (NumberFormatException ignored) {
                // defaults
            }
        }
        lines.clear();
        for (String k : c.keys("lines")) lines.put(k, c.list("lines." + k));
        // groups added by a jar update: the bundled lines until the server file has its own
        for (String k : new String[] {"clan-ask", "clan-reply", "clan-thanks", "clan-leave", "clan-base"}) {
            if (!lines.containsKey(k)) lines.put(k, c.list("lines." + k));
        }
        chance.clear();
        for (String k : c.keys("chance")) chance.put(k, c.num("chance." + k, 0));
        abbreviations.clear();
        for (String k : c.keys("abbreviations")) abbreviations.put(k, c.str("abbreviations." + k, k));
        suffixes = c.list("suffixes");
        List<Pattern> g = new ArrayList<>();
        for (String w : c.list("greet-words")) {
            g.add(Pattern.compile("(^|\\s)" + Pattern.quote(strip(w.toLowerCase(Locale.ROOT))) + "($|\\s|[!.,?])"));
        }
        greet = g;
        noAccent = c.num("style.no-accent", 0.55);
        lower = c.num("style.lowercase", 0.75);
        abbreviate = c.num("style.abbreviate", 0.5);
        typo = c.num("style.typo", 0.05);
        suffix = c.num("style.suffix", 0.15);
    }

    public double chance(String group) {
        return chance.getOrDefault(group, 0.0);
    }

    /** Maybe says a line of {@code group} (its chance in {@code chance}), after a typing pause. */
    public void trigger(Bot bot, String group, Object... placeholders) {
        if (!enabled || r.nextDouble() >= chance(group)) return;
        say(bot, group, placeholders);
    }

    /** Says a line of {@code group} now-ish if the limits allow it. */
    public boolean say(Bot bot, String group, Object... placeholders) {
        if (!enabled) return false;
        if (lines.getOrDefault(group, List.of()).isEmpty() && ai.pool(group).isEmpty()) return false;
        long now = System.currentTimeMillis();
        Long last = lastSaid.get(bot.uuid());
        if (last != null && now - last < perBotCooldown * 1000L) return false;
        while (!sentTimes.isEmpty() && now - sentTimes.peekFirst() > 60_000L) sentTimes.pollFirst();
        if (sentTimes.size() >= maxPerMinute) return false;
        lastSaid.put(bot.uuid(), now);
        sentTimes.addLast(now);
        String[] picked = pick(group);
        if (picked == null) return false;
        String line = picked[0];
        for (int i = 0; i + 1 < placeholders.length; i += 2) {
            line = line.replace(String.valueOf(placeholders[i]), String.valueOf(placeholders[i + 1]));
        }
        line = line.replace("%world%", bot.player().getWorld().getName());
        String text = picked[1].isEmpty() ? style(line) : light(line);
        int delay = (typeMin + r.nextInt(typeMax - typeMin + 1)) * 20 + Math.min(80, text.length() * 2);
        UUID id = bot.uuid();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Bot b = plugin.manager().bot(id);
            if (b == null || !b.body().placed()) return;
            if (text.startsWith("/")) b.player().performCommand(text.substring(1));
            else b.player().chat(text);
        }, delay);
        return true;
    }

    public HelperAi helper() {
        return helper;
    }

    /** A private message reply: {@code /msg <to> <line>}, same limits. */
    public void reply(Bot bot, String to) {
        if (!enabled || r.nextDouble() >= chance("pm")) return;
        String[] picked = pick("pm");
        if (picked == null) return;
        String raw = picked[0].replace("%player%", to);
        String line = picked[1].isEmpty() ? style(raw) : light(raw);
        // private: not counted in the server-wide limit, only the bot's own cooldown (halved)
        long now = System.currentTimeMillis();
        Long last = lastSaid.get(bot.uuid());
        if (last != null && now - last < perBotCooldown * 500L) return;
        lastSaid.put(bot.uuid(), now);
        UUID id = bot.uuid();
        String cmd = "msg " + to + " " + line;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Bot b = plugin.manager().bot(id);
            if (b != null && b.body().placed()) b.player().performCommand(cmd);
        }, (typeMin + r.nextInt(typeMax - typeMin + 1)) * 20L);
    }

    /** A real player's chat line: answer when a bot is named, or greet back. */
    public void heard(Player from, String message) {
        if (helper.onChat(from, message)) return;
        if (!enabled) return;
        String low = strip(message.toLowerCase(Locale.ROOT));
        List<Bot> bots = plugin.manager().bots();
        if (bots.isEmpty()) return;
        for (Bot b : bots) {
            String n = b.name().toLowerCase(Locale.ROOT);
            if (n.length() >= 3 && low.contains(n)) {
                trigger(b, "mention", "%player%", from.getName());
                return;
            }
        }
        for (Pattern p : greet) {
            if (p.matcher(low).find()) {
                Bot b = bots.get(r.nextInt(bots.size()));
                trigger(b, "greet", "%player%", from.getName());
                return;
            }
        }
    }

    /** Idle talk: called every minute for each bot. */
    public void idle(Bot bot) {
        trigger(bot, "idle");
    }

    /** {@code /gb chatevent <group> [name]}: some bots talk about a server event (KOTH, outpost...). */
    public int event(String group, String name) {
        int n = 0;
        List<Bot> bots = new ArrayList<>(plugin.manager().bots());
        java.util.Collections.shuffle(bots, r);
        for (Bot b : bots) {
            if (n >= 2) break;
            if (r.nextDouble() < chance(group.startsWith("event") ? "event" : group) && say(b, group, "%event%", name)) {
                n++;
            }
        }
        return n;
    }

    public void forget(UUID id) {
        lastSaid.remove(id);
    }

    // ---- typing style -------------------------------------------------------------------------------------------

    private String style(String line) {
        if (line.startsWith("/")) return line;
        String s = line;
        if (r.nextDouble() < abbreviate) {
            for (Map.Entry<String, String> e : abbreviations.entrySet()) {
                if (r.nextDouble() < 0.7) s = replaceWord(s, e.getKey(), e.getValue());
            }
        }
        if (r.nextDouble() < noAccent) s = strip(s);
        if (r.nextDouble() < lower) s = s.toLowerCase(Locale.ROOT);
        if (r.nextDouble() < typo && s.length() > 4) s = typo(s);
        if (r.nextDouble() < suffix && !suffixes.isEmpty()) s = s + " " + suffixes.get(r.nextInt(suffixes.size()));
        return s;
    }

    /** AI lines are already written like game chat: only a rare typo or tail. */
    private String light(String line) {
        String s = line;
        if (r.nextDouble() < typo / 2 && s.length() > 4) s = typo(s);
        if (r.nextDouble() < suffix / 3 && !suffixes.isEmpty()) s = s + " " + suffixes.get(r.nextInt(suffixes.size()));
        return s;
    }

    private static String replaceWord(String s, String word, String with) {
        return s.replaceAll("(?iu)(?<![\\p{L}])" + Pattern.quote(word) + "(?![\\p{L}])", java.util.regex.Matcher.quoteReplacement(with));
    }

    private String typo(String s) {
        int i = 1 + r.nextInt(s.length() - 2);
        char c = s.charAt(i);
        if (!Character.isLetter(c)) return s;
        return switch (r.nextInt(3)) {
            case 0 -> s.substring(0, i) + c + s.substring(i);                          // doubled letter
            case 1 -> s.substring(0, i) + s.charAt(i + 1) + c + s.substring(i + 2);    // swapped letters
            default -> s.substring(0, i) + s.substring(i + 1);                         // dropped letter
        };
    }

    /** Vietnamese without accents (đ -> d). */
    public static String strip(String s) {
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return n.replace('đ', 'd').replace('Đ', 'D');
    }
}

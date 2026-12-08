package com.dex.genbots.play;

import com.dex.genbots.GenBotsPlugin;
import com.dex.genbots.bot.Bot;
import com.dex.gencore.config.Cfg;
import java.io.File;
import java.nio.file.Files;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Bots play ChatGames-Premium, softly (owner 08/12, "Ít"): one bot reads the server chat, works out the answer
 * (unscramble, reverse, type again, fill out, math, find the symbol, trivia, guess the number) and some bot types
 * it 6-15 s in, sometimes wrong. Bots go for at most a share of the games (rolling 20) and stay out of a game a real
 * player is already guessing at. Clickable / hoverable games are left to players.
 */
public final class ChatGames {

    private enum Kind { UNSCRAMBLE, REVERSE, TYPE, FILL, MATH, VARIABLE, TRIVIA, NUMBER }

    private static final Pattern START = Pattern.compile("Bạn có \\d+ giây để (.+?)(?::|$)");
    private static final Pattern QUOTED = Pattern.compile("`([^`]+)`");
    private static final Pattern COLOR = Pattern.compile("(?i)§[0-9a-fk-orx]");
    private static final Pattern VAR_LINE = Pattern.compile("^(.+?)\\s*=\\s*(-?\\d+)$");

    private final GenBotsPlugin plugin;
    private final Random r = new Random();
    private boolean enabled = true;
    private double share = 0.7;
    private double playChance = 0.9;
    private double wrongChance = 0.4;
    private double participants = 0.1;
    private int delayMin = 6;
    private int delayMax = 15;
    private String folder = "";

    private final List<String> unscramble = new ArrayList<>();
    private final List<String> fillout = new ArrayList<>();
    private final Map<String, String> trivia = new LinkedHashMap<>();
    private long wordsReadAt;

    private UUID listener;
    /** Last 20 games: true when a bot went for it. */
    private final Deque<Boolean> recent = new ArrayDeque<>();
    private int gameId;
    private Kind waiting;
    private String varSymbol;
    private final List<String> varLines = new ArrayList<>();
    private long startedAt;
    private volatile long playerChatAt;
    private boolean answered;

    /** What happened in the last games, for {@code /gb chatgames}. */
    private final Deque<String> log = new ArrayDeque<>();
    private int heardLines;
    private String lastLine = "";
    private boolean forceNext;

    public ChatGames(GenBotsPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::keepListener, 200L, 100L);
    }

    public void load(Cfg c) {
        enabled = c.bool("chat-games.enabled", true);
        share = c.num("chat-games.share", 0.7);
        playChance = c.num("chat-games.play-chance", 0.9);
        wrongChance = c.num("chat-games.wrong-chance", 0.4);
        participants = Math.max(0, c.num("chat-games.participants", 0.1));
        delayMin = Math.max(3, c.integer("chat-games.delay-min", 6));
        delayMax = Math.max(delayMin, c.integer("chat-games.delay-max", 15));
        folder = c.str("chat-games.folder", "");
        wordsReadAt = 0;
    }

    /** A real player chatted (cancelled chats too: the game plugin may eat guesses). */
    public void playerChat() {
        playerChatAt = System.currentTimeMillis();
    }

    // ---- listening ------------------------------------------------------------------------------------------------

    private void keepListener() {
        Bot cur = listener == null ? null : plugin.manager().bot(listener);
        if (!enabled) {
            if (cur != null) cur.body().chatSink(null);
            listener = null;
            return;
        }
        if (cur != null && cur.body().placed()) return;
        listener = null;
        for (Bot b : plugin.manager().bots()) {
            if (!b.body().placed()) continue;
            listener = b.uuid();
            b.body().chatSink(s -> Bukkit.getScheduler().runTask(plugin, () -> heard(s)));
            return;
        }
    }

    private void heard(String raw) {
        if (!enabled || raw == null) return;
        for (String line : raw.split("\n")) {
            line = COLOR.matcher(line).replaceAll("").trim();
            if (line.isEmpty()) continue;
            heardLines++;
            lastLine = line.length() > 80 ? line.substring(0, 80) + "..." : line;
            line(line);
        }
    }

    private void line(String line) {
        if (line.contains("giây") && !START.matcher(line).find()) note("dòng có 'giây' nhưng không khớp mẫu: " + lastLine);
        if (line.startsWith("Đáp án đúng") || line.startsWith("Đã hết")) {
            gameId++;
            waiting = null;
            return;
        }
        Matcher m = START.matcher(line);
        if (m.find()) {
            String verb = m.group(1).toLowerCase(Locale.ROOT);
            Matcher q = QUOTED.matcher(line);
            String sel = q.find() ? q.group(1).trim() : null;
            started();
            note("game: " + verb + (sel == null ? "" : " `" + sel + "`"));
            if (verb.contains("sắp xếp")) solveLater(Kind.UNSCRAMBLE, sel);
            else if (verb.contains("viết xuôi")) solveLater(Kind.REVERSE, sel);
            else if (verb.contains("điền chữ")) solveLater(Kind.FILL, sel);
            else if (verb.contains("tìm giá trị")) {
                waiting = Kind.VARIABLE;
                varSymbol = sel;
                varLines.clear();
            } else if (verb.contains("đoán số")) waiting = Kind.NUMBER;
            else if (verb.contains("trả lời")) waiting = Kind.TRIVIA;
            else if (verb.contains("giải")) solveLater(Kind.MATH, sel);
            else if (verb.contains("gõ lại")) solveLater(Kind.TYPE, sel);
            else note("bỏ: loại game này bot không chơi (click / hover?)");
            return;
        }
        if (waiting == null) return;
        if (waiting == Kind.VARIABLE) {
            if (line.contains("=")) varLines.add(line);
            if (varLines.size() == 3) solveLater(Kind.VARIABLE, null);
            return;
        }
        Matcher q = QUOTED.matcher(line);
        if (q.find()) solveLater(waiting, q.group(1).trim());
    }

    private void started() {
        gameId++;
        waiting = null;
        answered = false;
        startedAt = System.currentTimeMillis();
    }

    // ---- answering ------------------------------------------------------------------------------------------------

    private void solveLater(Kind kind, String sel) {
        waiting = null;
        if (answered) return;
        answered = true;
        boolean force = forceNext;
        forceNext = false;
        boolean go = force || goFor();
        recent.addLast(go);
        while (recent.size() > 20) recent.pollFirst();
        if (!go) {
            note("bỏ: ngẫu nhiên (share " + share + ", play-chance " + playChance + ")");
            return;
        }
        String answer = solve(kind, sel);
        if ((answer == null || answer.isBlank()) && !canGuess(kind, sel)) {
            recent.pollLast();
            recent.addLast(false);
            note("bỏ: không giải được " + kind + (sel == null ? "" : " `" + sel + "`") + " (words " + unscramble.size()
                    + "/" + fillout.size() + "/" + trivia.size() + ")");
            return;
        }
        List<Bot> crowd = freeBots();
        java.util.Collections.shuffle(crowd, r);
        int n = Math.max(1, (int) Math.round(plugin.manager().bots().size() * participants));
        if (crowd.size() > n) crowd = new ArrayList<>(crowd.subList(0, n));
        if (crowd.isEmpty()) {
            note("bỏ: không có bot rảnh (đều đang đánh nhau)");
            return;
        }
        int game = gameId;
        long start = startedAt;
        long passed = (System.currentTimeMillis() - start) / 50;
        note((answer == null ? "không biết đáp án, đoán bừa" : "giải: " + answer) + ", " + crowd.size() + " bot tham gia");
        for (int i = 0; i < crowd.size(); i++) {
            Bot b = crowd.get(i);
            boolean first = force && i == 0;
            long delay = first ? 60L : 20L * (delayMin + r.nextInt(delayMax - delayMin + 1)) + r.nextInt(20) - passed;
            boolean right = answer != null && (first || r.nextDouble() >= wrongChance);
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (game != gameId) return;
                if (!b.body().placed() || plugin.manager().bot(b.uuid()) == null) return;
                // a real player is guessing: bots keep guessing, but wrong, so the player can still win
                boolean ok = right && (first || playerChatAt <= start);
                String typed = kind == Kind.NUMBER ? number(sel) : ok ? answer : guess(kind, sel, answer);
                if (typed == null || typed.isBlank()) return;
                note(b.name() + (ok && kind != Kind.NUMBER ? " gõ đúng: " : " gõ: ") + typed);
                b.player().chat(typed);
            }, Math.max(20L, delay));
        }
    }

    /** A game whose answer is unknown can still be guessed at (letters shuffled, a number). */
    private static boolean canGuess(Kind kind, String sel) {
        return sel != null && (kind == Kind.UNSCRAMBLE || kind == Kind.NUMBER);
    }

    /** A wrong try that still looks like an attempt. */
    private String guess(Kind kind, String sel, String answer) {
        if (answer != null) return wrong(kind, answer);
        if (kind == Kind.UNSCRAMBLE && sel != null) {
            List<Character> c = new ArrayList<>();
            for (char ch : sel.toCharArray()) c.add(ch);
            java.util.Collections.shuffle(c, r);
            StringBuilder sb = new StringBuilder();
            for (char ch : c) sb.append(ch);
            return sb.toString();
        }
        return null;
    }

    private void note(String s) {
        String t = java.time.LocalTime.now().withNano(0).toString();
        log.addLast(t + " " + s);
        while (log.size() > 10) log.pollFirst();
    }

    /** The next game is played for sure: no random skip, no wrong answer, quick, even if a player chats. */
    public void forceNext() {
        forceNext = true;
    }

    /** For {@code /gb chatgames}. */
    public List<String> status() {
        readWords();
        List<String> out = new ArrayList<>();
        Bot l = listener == null ? null : plugin.manager().bot(listener);
        File f = wordsFile();
        out.add("&7Bật: " + (enabled ? "&acó" : "&ckhông") + " &8- &7Bot nghe chat: " + (l == null ? "&ckhông có" : "&f" + l.name())
                + " &8- &7Dòng đã nghe: &f" + heardLines);
        out.add("&7Mỗi game: &f" + Math.max(1, (int) Math.round(plugin.manager().bots().size() * participants))
                + " &7bot (" + Math.round(participants * 100) + "%), chơi " + Math.round(share * 100) + "% số game, gõ sai "
                + Math.round(wrongChance * 100) + "%");
        out.add("&7words.yml: " + (f == null ? "&ckhông tìm thấy" : "&f" + f.getParentFile().getName() + "/words.yml")
                + " &8- &7xếp chữ &f" + unscramble.size() + " &7điền &f" + fillout.size() + " &7đố &f" + trivia.size());
        out.add("&7Dòng cuối nghe được: &f" + (lastLine.isEmpty() ? "-" : lastLine.replace('&', '+')));
        out.add("&7Lần sau ép chơi: " + (forceNext ? "&acó" : "&7không"));
        if (log.isEmpty()) out.add("&7Chưa thấy game nào.");
        for (String s : log) out.add("&8- &f" + s.replace('&', '+'));
        return out;
    }

    private boolean goFor() {
        int went = 0;
        for (boolean b : recent) if (b) went++;
        int size = Math.max(5, recent.size() + 1);
        return went + 1 <= Math.ceil(size * share) && r.nextDouble() < playChance;
    }

    private List<Bot> freeBots() {
        List<Bot> ok = new ArrayList<>();
        for (Bot b : plugin.manager().bots()) {
            if (!b.body().placed() || b.brain() == null || b.brain().fighter().active()) continue;
            ok.add(b);
        }
        return ok;
    }

    private String solve(Kind kind, String sel) {
        readWords();
        return switch (kind) {
            case TYPE -> sel;
            case REVERSE -> sel == null ? null : new StringBuilder(sel).reverse().toString();
            case UNSCRAMBLE -> unscramble(sel);
            case FILL -> fill(sel);
            case MATH -> math(sel);
            case VARIABLE -> variable();
            case TRIVIA -> sel == null ? null : trivia.get(norm(sel));
            case NUMBER -> number(sel);
        };
    }

    private String unscramble(String sel) {
        if (sel == null) return null;
        String key = sorted(sel);
        for (String w : unscramble) if (sorted(w).equals(key)) return w;
        return null;
    }

    private static String sorted(String s) {
        char[] c = s.toLowerCase(Locale.ROOT).replace(" ", "").toCharArray();
        java.util.Arrays.sort(c);
        return new String(c);
    }

    private String fill(String sel) {
        if (sel == null) return null;
        for (String w : fillout) {
            if (w.length() != sel.length()) continue;
            boolean ok = true;
            for (int i = 0; i < w.length() && ok; i++) {
                char s = sel.charAt(i);
                if (s == '_' || s == '*' || s == '?' || s == '-') continue;
                ok = Character.toLowerCase(s) == Character.toLowerCase(w.charAt(i));
            }
            if (ok) return w;
        }
        return null;
    }

    private static String math(String sel) {
        if (sel == null) return null;
        String[] t = sel.replace("×", "x").replace("÷", "/").replace("*", "x").trim().split("\\s+");
        if (t.length < 3 || t.length % 2 == 0) return null;
        try {
            List<Double> nums = new ArrayList<>();
            List<String> ops = new ArrayList<>();
            nums.add(Double.parseDouble(t[0]));
            for (int i = 1; i < t.length; i += 2) {
                double n = Double.parseDouble(t[i + 1]);
                String op = t[i];
                if (op.equals("x") || op.equals("/")) {
                    double last = nums.remove(nums.size() - 1);
                    nums.add(op.equals("x") ? last * n : last / n);
                } else {
                    ops.add(op);
                    nums.add(n);
                }
            }
            double v = nums.get(0);
            for (int i = 0; i < ops.size(); i++) v = ops.get(i).equals("-") ? v - nums.get(i + 1) : v + nums.get(i + 1);
            if (Math.abs(v - Math.rint(v)) > 1e-9) return null;
            return String.valueOf((long) Math.rint(v));
        } catch (NumberFormatException | IndexOutOfBoundsException e) {
            return null;
        }
    }

    /** "A + A + A = 30", "B + B + B = 45", "A + B + X = 80": the X. */
    private String variable() {
        Map<String, Double> val = new LinkedHashMap<>();
        String last = null;
        for (String l : varLines) {
            Matcher m = VAR_LINE.matcher(l);
            if (!m.find()) return null;
            String[] parts = m.group(1).split("\\+");
            double res = Double.parseDouble(m.group(2));
            String first = parts[0].trim();
            boolean same = true;
            for (String p : parts) same &= p.trim().equals(first);
            if (same && varLines.indexOf(l) < 2) {
                val.put(first, res / parts.length);
            } else {
                last = l;
            }
        }
        if (last == null) return null;
        Matcher m = VAR_LINE.matcher(last);
        if (!m.find()) return null;
        double res = Double.parseDouble(m.group(2));
        for (String p : m.group(1).split("\\+")) {
            Double v = val.get(p.trim());
            if (v != null) res -= v;
        }
        if (Math.abs(res - Math.rint(res)) > 1e-9) return null;
        return String.valueOf((long) Math.rint(res));
    }

    private String number(String sel) {
        if (sel == null) return null;
        Matcher m = Pattern.compile("(-?\\d+)\\D+(-?\\d+)").matcher(sel);
        if (!m.find()) return null;
        int a = Integer.parseInt(m.group(1));
        int b = Integer.parseInt(m.group(2));
        return String.valueOf(Math.min(a, b) + r.nextInt(Math.abs(b - a) + 1));
    }

    /** A slip: two letters swapped, a letter dropped, or a number one off. */
    private String wrong(Kind kind, String answer) {
        if (answer.matches("-?\\d+")) return String.valueOf(Long.parseLong(answer) + (r.nextBoolean() ? 1 : -1));
        if (answer.length() < 3) return answer + answer.charAt(answer.length() - 1);
        int i = r.nextInt(answer.length() - 1);
        if (r.nextBoolean()) return answer.substring(0, i) + answer.charAt(i + 1) + answer.charAt(i) + answer.substring(i + 2);
        return answer.substring(0, i) + answer.substring(i + 1);
    }

    // ---- words of the game plugin -----------------------------------------------------------------------------------

    private void readWords() {
        if (System.currentTimeMillis() - wordsReadAt < 600_000L) return;
        wordsReadAt = System.currentTimeMillis();
        File f = wordsFile();
        unscramble.clear();
        fillout.clear();
        trivia.clear();
        if (f == null) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        unscramble.addAll(y.getStringList("unscramble.Words"));
        fillout.addAll(y.getStringList("fillout.Words"));
        ConfigurationSection t = y.getConfigurationSection("trivia.data");
        if (t != null) {
            for (String k : t.getKeys(false)) {
                List<String> a = t.getStringList(k + ".answers");
                String q = t.getString(k + ".question");
                if (q != null && !a.isEmpty()) trivia.put(norm(q), a.get(0));
            }
        }
    }

    private File wordsFile() {
        File plugins = plugin.getDataFolder().getParentFile();
        if (!folder.isBlank()) {
            File f = new File(plugins, folder + "/words.yml");
            return f.exists() ? f : null;
        }
        File[] dirs = plugins.listFiles(File::isDirectory);
        if (dirs == null) return null;
        for (File d : dirs) {
            if (!d.getName().toLowerCase(Locale.ROOT).contains("chatgame")) continue;
            File f = new File(d, "words.yml");
            try {
                if (f.exists() && Files.readString(f.toPath()).contains("unscramble:")) return f;
            } catch (java.io.IOException | RuntimeException ignored) {
                // unreadable: next folder
            }
        }
        return null;
    }

    private static String norm(String s) {
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
    }
}

package com.dex.genbots.chat;

import com.dex.gencore.config.Cfg;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Pools of chat lines written by Gemini ahead of time, one per situation (joined, died, killed someone, KOTH...), in
 * Vietnamese game chat / teencode, refreshed every {@code ai.refresh-minutes} so bots do not repeat themselves.
 * Lines are generated in batches from a description of the situation only: no player's message is ever sent to the
 * API and nothing is generated as a reply to what a player wrote. Bots pick from these pools like from chat.yml.
 * Pools are kept in data/ai-lines.yml (a restart needs no call).
 */
public final class AiLines {

    /** Situation of each group, and the placeholders its lines may use. */
    private static final Map<String, String[]> GROUPS = new LinkedHashMap<>();

    static {
        GROUPS.put("join", new String[] {"vừa vào server, chào mọi người hoặc nói gì đó lúc mới vào", ""});
        GROUPS.put("quit", new String[] {"sắp thoát game (đi ngủ, đi ăn, đi học, mai on...)", ""});
        GROUPS.put("death", new String[] {"vừa bị %killer% giết trong PvP (tiếc, cay, đổ tại lag, hẹn trả thù...)", "%killer%"});
        GROUPS.put("kill", new String[] {"vừa giết được %player% trong PvP (gg, khen, cà khịa nhẹ...)", "%player%"});
        GROUPS.put("fight", new String[] {"bị %player% lao vào đánh, đánh lại", "%player%"});
        GROUPS.put("flee", new String[] {"máu ít, đang bỏ chạy khỏi %player%", "%player%"});
        GROUPS.put("mention", new String[] {"có người nhắc tới tên mình trong chat, hỏi lại xem gì", ""});
        GROUPS.put("greet", new String[] {"có người chào cả server, chào lại %player%", "%player%"});
        GROUPS.put("idle", new String[] {"đang farm / đi dạo, nói vu vơ về server, farm, gen, warzone, sự kiện", ""});
        GROUPS.put("event-start", new String[] {"sự kiện %event% vừa bắt đầu, rủ mọi người đi", "%event%"});
        GROUPS.put("koth", new String[] {"KOTH (King Of The Hills) vừa mở, rủ đi chiếm", ""});
        GROUPS.put("outpost", new String[] {"cứ điểm vừa mở, rủ đi chiếm cứ điểm", ""});
        GROUPS.put("clan-ask", new String[] {"chưa có bang hội, hỏi trong chat xem bang nào nhận thêm người", ""});
        GROUPS.put("clan-reply", new String[] {"là chủ bang hội, nhận lời %player% vào bang, bảo tpa qua", "%player%"});
        GROUPS.put("clan-thanks", new String[] {"vừa được %player% nhận vào bang hội, cảm ơn ngắn", "%player%"});
        GROUPS.put("clan-leave", new String[] {"vừa rời bang hội, nói ngắn lý do (chán, muốn tự lập...)", ""});
        GROUPS.put("clan-base", new String[] {"bang hội vừa chiếm được một cube làm căn cứ, rủ mọi người về xây", ""});
        GROUPS.put("pm", new String[] {"có người nhắn riêng, trả lời ngắn kiểu đang bận / ok / hỏi gì", ""});
    }

    private final Plugin plugin;
    private final Logger log;
    private final File file;
    private final Map<String, List<String>> pools = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private BukkitTask task;
    private boolean enabled;
    private String apiKey = "";
    private static final String DEFAULT_MODEL = "gemini-3.5-flash-lite";
    /** Models to try in order: ai.model, then ai.fallback-models. A model Google answers 404 for is skipped after. */
    private volatile List<String> models = List.of(DEFAULT_MODEL);
    private final java.util.Set<String> gone = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private int perBatch = 30;
    private int maxPool = 150;
    private double share = 0.85;
    private String extraStyle = "";
    private List<String> blocked = List.of();
    private volatile boolean running;

    public AiLines(Plugin plugin) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
        this.file = new File(plugin.getDataFolder(), "data/ai-lines.yml");
        readCache();
    }

    public void load(Cfg c) {
        if (task != null) {
            task.cancel();
            task = null;
        }
        enabled = c.bool("ai.enabled", false);
        apiKey = c.str("ai.api-key", "").trim();
        List<String> m = new ArrayList<>();
        String main = c.str("ai.model", DEFAULT_MODEL).trim();
        if (!main.isEmpty()) m.add(main);
        for (String f : c.list("ai.fallback-models")) if (!f.isBlank() && !m.contains(f.trim())) m.add(f.trim());
        if (m.isEmpty()) m.add(DEFAULT_MODEL);
        models = List.copyOf(m);
        gone.clear();
        perBatch = Math.max(5, Math.min(60, c.integer("ai.lines-per-batch", 30)));
        maxPool = Math.max(perBatch, c.integer("ai.max-pool", 150));
        share = Math.max(0, Math.min(1, c.num("ai.share", 0.85)));
        extraStyle = c.str("ai.style", "");
        List<String> b = new ArrayList<>();
        for (String w : c.list("ai.blocked-words")) b.add(w.toLowerCase(Locale.ROOT));
        blocked = b;
        if (!enabled) return;
        if (apiKey.isEmpty()) {
            log.warning("chat.yml ai.enabled is true but ai.api-key is empty: AI lines are off");
            return;
        }
        long every = Math.max(10, c.integer("ai.refresh-minutes", 60)) * 60L * 20L;
        // first batch soon when there is no cache yet
        long first = pools.isEmpty() ? 100L : every;
        task = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::refreshAll, first, every);
    }

    public void stop() {
        if (task != null) task.cancel();
        task = null;
    }

    /** Share of the lines taken from the AI pools (when the group has one). */
    public double share() {
        return enabled ? share : 0;
    }

    public List<String> pool(String group) {
        List<String> l = pools.get(group);
        return l == null ? List.of() : l;
    }

    /** {@code /gb chat refresh}: a new batch for every group now (async). */
    /** An API key is set (AI replies need only that, not ai.enabled). */
    boolean hasKey() {
        return !apiKey.isEmpty();
    }

    public boolean refreshNow() {
        if (!enabled || apiKey.isEmpty() || running) return false;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, this::refreshAll);
        return true;
    }

    private void refreshAll() {
        if (running || !enabled || apiKey.isEmpty()) return;
        running = true;
        int ok = 0, failed = 0;
        try {
            for (Map.Entry<String, String[]> e : GROUPS.entrySet()) {
                try {
                    List<String> got = generate(e.getKey(), e.getValue()[0], e.getValue()[1]);
                    if (!got.isEmpty()) {
                        merge(e.getKey(), got);
                        ok++;
                    }
                    Thread.sleep(1500L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (NoModelException ex) {
                    log.warning("AI lines stopped: " + ex.getMessage());
                    break;
                } catch (Exception ex) {
                    failed++;
                    log.warning("AI lines for '" + e.getKey() + "' failed: " + ex.getMessage());
                }
            }
            if (failed > 0 && enabled) {
                // busy model (503 / 429): the groups that failed get another try in 10 minutes
                Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, this::refreshAll, 20L * 600);
            }
            if (ok > 0) {
                saveCache();
                log.info("AI lines refreshed: " + ok + "/" + GROUPS.size() + " groups");
            }
        } finally {
            running = false;
        }
    }

    static final class NoModelException extends Exception {
        NoModelException(String m) {
            super(m);
        }
    }

    /**
     * The response body of the first model that answers. Busy answers (429, 500, 503) are tried again after 5, 15
     * and 30 seconds; a model Google no longer serves (404) is dropped and the next one is tried.
     */
    String call(String body, boolean quick) throws Exception {
        String last = "no model";
        for (String model : models) {
            if (gone.contains(model)) continue;
            String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                    + URLEncoder.encode(model, StandardCharsets.UTF_8) + ":generateContent";
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(40))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            long[] waits = quick ? new long[] {1_500L} : new long[] {5_000L, 15_000L, 30_000L};
            for (int attempt = 0; ; attempt++) {
                HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int code = res.statusCode();
                if (code == 200) return res.body();
                last = model + ": HTTP " + code + " " + errorText(res.body());
                if (code == 404) {
                    gone.add(model);
                    log.warning("Model " + model + " is not available (404): trying the next one in ai.fallback-models");
                    break;
                }
                boolean busy = code == 429 || code == 500 || code == 503;
                if (!busy || attempt >= waits.length) break;
                Thread.sleep(waits[attempt]);
            }
        }
        if (models.stream().allMatch(gone::contains))
            throw new NoModelException("no model in ai.model / ai.fallback-models is available (" + last + ")");
        throw new IllegalStateException(last);
    }

    /** Google's error message only, short. */
    private static String errorText(String body) {
        if (body == null) return "";
        try {
            JsonObject e = JsonParser.parseString(body).getAsJsonObject().getAsJsonObject("error");
            if (e != null && e.has("message")) {
                String m = e.get("message").getAsString();
                return m.length() > 160 ? m.substring(0, 160) + "..." : m;
            }
        } catch (Exception ignored) {
            // not JSON
        }
        return body.length() > 160 ? body.substring(0, 160) + "..." : body;
    }

    private List<String> generate(String group, String situation, String placeholders) throws Exception {
        String prompt = "Bạn viết câu chat mẫu cho người chơi trên một server Minecraft PvP của Việt Nam (GenPvP: "
                + "generators, warzone, KOTH, cứ điểm, bang hội).\n"
                + "Tình huống: " + situation + ".\n"
                + "Viết " + perBatch + " câu chat KHÁC NHAU cho tình huống này, như người chơi Việt gõ trong game: "
                + "ngắn (2 đến 12 từ), teencode / viết tắt (ko, k, dc, j, v, r, ae, ny, nma, vs, cx, kk, =)), :v, ._.), "
                + "lúc có dấu lúc không dấu, chữ thường, đôi khi sai chính tả nhẹ, mỗi câu một kiểu, không lặp ý.\n"
                + (placeholders.isEmpty() ? "Không dùng biến nào.\n"
                        : "Một số câu dùng " + placeholders + " đúng nguyên văn (sẽ được thay bằng tên người).\n")
                + (extraStyle.isBlank() ? "" : "Thêm: " + extraStyle + "\n")
                + "Cấm: chửi thề nặng, xúc phạm, phân biệt, nội dung người lớn, link, lệnh bắt đầu bằng '/', "
                + "nhắc tới bot / AI / máy, quảng cáo server khác.\n"
                + "Chỉ trả về một JSON array các chuỗi.";
        JsonObject body = new JsonObject();
        JsonArray contents = new JsonArray();
        JsonObject content = new JsonObject();
        JsonArray parts = new JsonArray();
        JsonObject part = new JsonObject();
        part.addProperty("text", prompt);
        parts.add(part);
        content.add("parts", parts);
        contents.add(content);
        body.add("contents", contents);
        JsonObject gen = new JsonObject();
        gen.addProperty("temperature", 1.1);
        gen.addProperty("responseMimeType", "application/json");
        body.add("generationConfig", gen);
        JsonObject root = JsonParser.parseString(call(body.toString(), false)).getAsJsonObject();
        JsonArray cands = root.getAsJsonArray("candidates");
        if (cands == null || cands.isEmpty()) return List.of();
        JsonObject c0 = cands.get(0).getAsJsonObject().getAsJsonObject("content");
        if (c0 == null) return List.of();
        StringBuilder text = new StringBuilder();
        for (JsonElement p : c0.getAsJsonArray("parts")) {
            JsonElement t = p.getAsJsonObject().get("text");
            if (t != null) text.append(t.getAsString());
        }
        String raw = text.toString().trim();
        int a = raw.indexOf('['), b = raw.lastIndexOf(']');
        if (a < 0 || b <= a) return List.of();
        List<String> out = new ArrayList<>();
        for (JsonElement el : JsonParser.parseString(raw.substring(a, b + 1)).getAsJsonArray()) {
            if (!el.isJsonPrimitive()) continue;
            String line = clean(el.getAsString(), placeholders);
            if (line != null) out.add(line);
        }
        return out;
    }

    /** Null when the line must not be used. */
    private String clean(String s, String placeholders) {
        if (s == null) return null;
        String line = s.replace('\n', ' ').replace('\r', ' ').replace('§', ' ').replace('&', ' ').trim();
        if (line.isEmpty() || line.length() > 70 || line.startsWith("/")) return null;
        String low = line.toLowerCase(Locale.ROOT);
        if (low.contains("http") || low.contains("www.") || low.contains(".com") || low.contains(".net")
                || low.matches(".*\\b(bot|chatgpt|gemini)\\b.*")) {
            return null;
        }
        for (String w : blocked) {
            if (!w.isBlank() && low.contains(w)) return null;
        }
        // only the placeholders of its group
        for (String ph : new String[] {"%player%", "%killer%", "%event%"}) {
            if (line.contains(ph) && !placeholders.contains(ph)) return null;
        }
        if (line.contains("%") && !line.matches(".*%(player|killer|event)%.*")) return null;
        return line;
    }

    private void merge(String group, List<String> fresh) {
        Set<String> all = new LinkedHashSet<>(pool(group));
        all.addAll(fresh);
        List<String> l = new ArrayList<>(all);
        if (l.size() > maxPool) l = new ArrayList<>(l.subList(l.size() - maxPool, l.size()));
        pools.put(group, List.copyOf(l));
    }

    private void readCache() {
        if (!file.isFile()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        for (String k : y.getKeys(false)) {
            List<String> l = y.getStringList(k);
            if (!l.isEmpty()) pools.put(k, List.copyOf(l));
        }
    }

    private void saveCache() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<String, List<String>> e : pools.entrySet()) y.set(e.getKey(), e.getValue());
        try {
            file.getParentFile().mkdirs();
            y.save(file);
        } catch (Exception e) {
            log.warning("Could not save " + file.getName() + ": " + e.getMessage());
        }
    }

    /** A line not said lately. */
    public static String pickFresh(List<String> from, java.util.Deque<String> recent, Random r) {
        if (from.isEmpty()) return null;
        String pick = from.get(r.nextInt(from.size()));
        for (int i = 0; i < 8 && recent.contains(pick); i++) pick = from.get(r.nextInt(from.size()));
        recent.addLast(pick);
        int keep = Math.max(1, Math.min(60, from.size() / 2));
        while (recent.size() > keep) recent.pollFirst();
        return pick;
    }
}

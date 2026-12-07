package com.dex.genbots.names;

import com.dex.gencore.config.Cfg;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * The fixed names of the bots ({@code data/names.yml}), made once and kept: the same bot comes back with the same
 * name and skin, like a regular player. A name is never one the server has seen (usercache, player data, the files
 * of {@code avoid-files}); a real player who later logs in with a bot's name takes it: the name is retired.
 */
public final class NamePool {

    private static final Pattern YAML_NAME = Pattern.compile("^\\s*-?\\s*name:\\s*['\"]?([A-Za-z0-9_]{3,16})");
    private static final Pattern JSON_NAME = Pattern.compile("\"name\"\\s*:\\s*\"([A-Za-z0-9_]{3,16})\"");

    private final File file;
    private final Logger log;
    private final List<String> names = new ArrayList<>();
    private final Set<String> retired = new LinkedHashSet<>();

    public NamePool(File dataFolder, Logger log) {
        this.file = new File(dataFolder, "data/names.yml");
        this.log = log;
    }

    public static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /** Reads the pool, then tops it up to {@code pool-size} new names. Main thread (reads the offline players). */
    public void load(Cfg cfg, File pluginsDir, File serverRoot) {
        names.clear();
        retired.clear();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        for (String n : y.getStringList("names")) if (n.matches("[A-Za-z0-9_]{3,16}")) names.add(n);
        for (String n : y.getStringList("retired")) retired.add(n.toLowerCase(Locale.ROOT));
        names.removeIf(n -> retired.contains(n.toLowerCase(Locale.ROOT)));
        int want = Math.max(1, cfg.integer("pool-size", 300));
        if (names.size() >= want) return;
        Set<String> taken = knownNames(cfg, pluginsDir, serverRoot);
        for (String n : names) taken.add(n.toLowerCase(Locale.ROOT));
        NameGenerator gen = new NameGenerator(cfg);
        Random r = new Random();
        int added = 0;
        while (names.size() < want) {
            String n = gen.next(r, taken);
            if (n == null) break;
            names.add(n);
            taken.add(n.toLowerCase(Locale.ROOT));
            added++;
        }
        save();
        log.info("Name pool: " + names.size() + " names (" + added + " new)");
    }

    /** Every name the server has seen, lower case. */
    private Set<String> knownNames(Cfg cfg, File pluginsDir, File serverRoot) {
        Set<String> out = new HashSet<>(retired);
        for (OfflinePlayer p : Bukkit.getOfflinePlayers()) {
            String n = p.getName();
            if (n != null) out.add(n.toLowerCase(Locale.ROOT));
        }
        List<File> files = new ArrayList<>();
        for (String f : cfg.list("avoid-files")) files.add(new File(pluginsDir, f));
        files.add(new File(serverRoot, "usercache.json"));
        for (File src : files) {
            String f = src.getName();
            if (!src.isFile()) continue;
            try {
                List<String> lines = Files.readAllLines(src.toPath(), StandardCharsets.UTF_8);
                boolean plain = f.endsWith(".txt");
                for (String line : lines) {
                    if (plain) {
                        String t = line.trim();
                        if (t.matches("[A-Za-z0-9_]{3,16}")) out.add(t.toLowerCase(Locale.ROOT));
                        continue;
                    }
                    Matcher m = YAML_NAME.matcher(line);
                    if (m.find()) out.add(m.group(1).toLowerCase(Locale.ROOT));
                    Matcher j = JSON_NAME.matcher(line);
                    while (j.find()) out.add(j.group(1).toLowerCase(Locale.ROOT));
                }
            } catch (IOException ex) {
                log.warning("avoid-files: cannot read " + src + ": " + ex.getMessage());
            }
        }
        return out;
    }

    public List<String> names() {
        return names;
    }

    public boolean contains(String name) {
        for (String n : names) if (n.equalsIgnoreCase(name)) return true;
        return false;
    }

    /** A real player took this name: no bot uses it again. */
    public void retire(String name) {
        if (!names.removeIf(n -> n.equalsIgnoreCase(name))) return;
        retired.add(name.toLowerCase(Locale.ROOT));
        save();
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(List.of("GenBots: names of the bots (made by the plugin, kept so a bot keeps its name).",
                "Delete a line to drop a name; the pool is topped up to pool-size of names.yml at start / reload."));
        y.set("names", names);
        y.set("retired", new ArrayList<>(retired));
        try {
            file.getParentFile().mkdirs();
            y.save(file);
        } catch (IOException ex) {
            log.warning("Cannot save " + file + ": " + ex.getMessage());
        }
    }
}

package com.dex.genbots.names;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Signed skin textures ({@code skins.yml}: a list of value + signature). Missing on the first start, it is filled
 * from the file of {@code skins.import-from} (LeDatClone's {@code profiles.yml}: only the textures are taken, never
 * the names). A bot's skin is picked from its name, so it never changes.
 */
public final class Skins {

    public record Skin(String value, String signature) {
    }

    private final List<Skin> skins = new ArrayList<>();

    public void load(File dataFolder, File serverRoot, String importFrom, Logger log) {
        skins.clear();
        File file = new File(dataFolder, "skins.yml");
        if (!file.exists() && importFrom != null && !importFrom.isBlank()) {
            File src = new File(serverRoot, importFrom);
            if (src.isFile()) importFrom(src, file, log);
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        for (Map<?, ?> m : y.getMapList("skins")) {
            Object v = m.get("value");
            Object s = m.get("signature");
            if (v != null && !String.valueOf(v).isBlank()) {
                skins.add(new Skin(String.valueOf(v), s == null ? null : String.valueOf(s)));
            }
        }
        log.info("Skins: " + skins.size());
    }

    private static void importFrom(File src, File dst, Logger log) {
        YamlConfiguration in = YamlConfiguration.loadConfiguration(src);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<?, ?> m : in.getMapList("profiles")) {
            Object v = m.get("skin-value");
            Object s = m.get("skin-signature");
            if (v == null || String.valueOf(v).isBlank()) continue;
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("value", String.valueOf(v));
            if (s != null) e.put("signature", String.valueOf(s));
            out.add(e);
        }
        if (out.isEmpty()) return;
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(List.of("GenBots: signed skin textures (value + signature). Imported from " + src.getName()
                + " (textures only)."));
        y.set("skins", out);
        try {
            dst.getParentFile().mkdirs();
            y.save(dst);
            log.info("Imported " + out.size() + " skins from " + src);
        } catch (IOException ex) {
            log.warning("Cannot write " + dst + ": " + ex.getMessage());
        }
    }

    /** The skin of a name, or null without skins (Steve / Alex). */
    public Skin of(String name) {
        if (skins.isEmpty()) return null;
        int h = name.toLowerCase(java.util.Locale.ROOT).hashCode();
        return skins.get(Math.floorMod(h * 31 + 7, skins.size()));
    }

    public int size() {
        return skins.size();
    }
}

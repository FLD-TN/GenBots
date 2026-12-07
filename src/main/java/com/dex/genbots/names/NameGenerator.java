package com.dex.genbots.names;

import com.dex.gencore.config.Cfg;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * Makes player-looking names from the parts of {@code names.yml}: Vietnamese words without accents, game words,
 * numbers (birth years, 2-4 digits), underscores, capitals, letters as digits. Never a real account's name: every
 * name is built here, then checked against the names the server knows.
 */
public final class NameGenerator {

    private record Pattern(int weight, String text) {
    }

    private final List<Pattern> patterns = new ArrayList<>();
    private int totalWeight;
    private final List<String> vn;
    private final List<String> game;
    private final List<String> en;
    private final List<String> banned;
    private final int minLength;
    private final int maxLength;
    private final double leet;
    private final double capitalFirst;
    private final double camel;
    private final double upper;

    public NameGenerator(Cfg cfg) {
        for (String line : cfg.list("patterns")) {
            String s = line.trim();
            int sp = s.indexOf(' ');
            if (sp <= 0) continue;
            try {
                int w = Integer.parseInt(s.substring(0, sp));
                if (w > 0) {
                    patterns.add(new Pattern(w, s.substring(sp + 1).trim()));
                    totalWeight += w;
                }
            } catch (NumberFormatException ignored) {
                // a line without a weight: skipped
            }
        }
        if (patterns.isEmpty()) {
            patterns.add(new Pattern(1, "{vn}{num2}"));
            totalWeight = 1;
        }
        vn = lower(cfg.list("words.vn"));
        game = lower(cfg.list("words.game"));
        en = lower(cfg.list("words.en"));
        banned = lower(cfg.list("banned-parts"));
        minLength = Math.max(3, cfg.integer("min-length", 4));
        maxLength = Math.min(16, Math.max(minLength, cfg.integer("max-length", 14)));
        leet = cfg.num("chance.leet", 0.06);
        capitalFirst = cfg.num("chance.capital-first", 0.3);
        camel = cfg.num("chance.camel-case", 0.15);
        upper = cfg.num("chance.all-caps", 0.02);
    }

    private static List<String> lower(List<String> in) {
        List<String> out = new ArrayList<>();
        for (String s : in) {
            String t = s.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty() && t.matches("[a-z0-9_]+")) out.add(t);
        }
        return out;
    }

    /** A new name not in {@code taken} (lower case), or null after many tries. */
    public String next(Random r, Set<String> taken) {
        for (int i = 0; i < 200; i++) {
            String n = build(r);
            if (n == null) continue;
            String low = n.toLowerCase(Locale.ROOT);
            if (taken.contains(low) || bannedPart(low)) continue;
            return n;
        }
        return null;
    }

    private boolean bannedPart(String low) {
        for (String b : banned) if (low.contains(b)) return true;
        return false;
    }

    private String build(Random r) {
        int roll = r.nextInt(totalWeight);
        Pattern p = patterns.get(patterns.size() - 1);
        for (Pattern x : patterns) {
            roll -= x.weight();
            if (roll < 0) {
                p = x;
                break;
            }
        }
        StringBuilder out = new StringBuilder();
        String t = p.text();
        List<int[]> words = new ArrayList<>();
        int i = 0;
        while (i < t.length()) {
            char c = t.charAt(i);
            if (c == '{') {
                int end = t.indexOf('}', i);
                if (end < 0) break;
                String token = t.substring(i + 1, end);
                String val = token(token, r);
                if (val == null) return null;
                if (isWord(token)) words.add(new int[]{out.length(), out.length() + val.length()});
                out.append(val);
                i = end + 1;
            } else {
                out.append(c);
                i++;
            }
        }
        String name = style(out.toString(), words, r);
        if (name.length() < minLength || name.length() > maxLength || !name.matches("[A-Za-z0-9_]+")) return null;
        if (name.startsWith("_") || name.endsWith("__") || name.contains("__")) return null;
        return name;
    }

    private static boolean isWord(String token) {
        return token.equals("vn") || token.equals("game") || token.equals("en");
    }

    private String token(String token, Random r) {
        return switch (token) {
            case "vn" -> pick(vn, r);
            case "game" -> pick(game, r);
            case "en" -> pick(en, r);
            case "num1" -> String.valueOf(r.nextInt(10));
            case "num2" -> String.format("%02d", r.nextInt(100));
            case "num3" -> String.valueOf(100 + r.nextInt(900));
            case "num4" -> String.valueOf(1000 + r.nextInt(9000));
            case "year" -> String.valueOf(2004 + r.nextInt(12));
            case "yy" -> String.format("%02d", (4 + r.nextInt(12)) % 100);
            case "x" -> r.nextBoolean() ? "x" : "X";
            default -> null;
        };
    }

    private static String pick(List<String> list, Random r) {
        return list.isEmpty() ? null : list.get(r.nextInt(list.size()));
    }

    private String style(String s, List<int[]> words, Random r) {
        char[] c = s.toCharArray();
        double roll = r.nextDouble();
        if (roll < upper) {
            return s.toUpperCase(Locale.ROOT);
        } else if (roll < upper + camel) {
            for (int[] w : words) if (w[0] < c.length) c[w[0]] = Character.toUpperCase(c[w[0]]);
        } else if (roll < upper + camel + capitalFirst) {
            if (c.length > 0) c[0] = Character.toUpperCase(c[0]);
        }
        if (r.nextDouble() < leet) {
            // one letter as a digit: a -> 4, e -> 3, o -> 0, i -> 1
            for (int k = c.length - 1; k > 0; k--) {
                char d = switch (c[k]) {
                    case 'a' -> '4';
                    case 'e' -> '3';
                    case 'o' -> '0';
                    case 'i' -> '1';
                    default -> 0;
                };
                if (d != 0) {
                    c[k] = d;
                    break;
                }
            }
        }
        return new String(c);
    }
}

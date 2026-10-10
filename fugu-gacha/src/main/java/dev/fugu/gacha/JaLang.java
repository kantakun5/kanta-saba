package dev.fugu.gacha;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Loads Minecraft ja_jp.json (flat string map) shipped in plugin resources. */
public final class JaLang {
    private static final Pattern ENTRY =
            Pattern.compile("\"((?:\\\\.|[^\"\\\\])+)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");

    private static volatile Map<String, String> table = Map.of();

    private JaLang() {}

    public static void load(InputStream in, Logger logger) {
        if (in == null) {
            logger.warning("ja_jp.json missing from jar resources");
            table = Map.of();
            return;
        }
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder(700_000);
            char[] buf = new char[8192];
            int n;
            while ((n = reader.read(buf)) >= 0) {
                sb.append(buf, 0, n);
            }
            Map<String, String> map = new HashMap<>(32_768);
            Matcher m = ENTRY.matcher(sb);
            while (m.find()) {
                map.put(unescape(m.group(1)), unescape(m.group(2)));
            }
            table = Collections.unmodifiableMap(map);
            logger.info("Loaded ja_jp translations entries=" + table.size());
        } catch (Exception ex) {
            logger.warning("Failed to load ja_jp.json: " + ex.getMessage());
            table = Map.of();
        }
    }

    public static String translate(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        return table.get(key);
    }

    /** Japanese label if present, otherwise {@code fallback}. */
    public static String translateOr(String key, String fallback) {
        String ja = translate(key);
        return ja != null && !ja.isBlank() ? ja : fallback;
    }

    public static int size() {
        return table.size();
    }

    private static String unescape(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c != '\\' || i + 1 >= raw.length()) {
                out.append(c);
                continue;
            }
            char n = raw.charAt(++i);
            switch (n) {
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case '"' -> out.append('"');
                case '\\' -> out.append('\\');
                case 'u' -> {
                    if (i + 4 < raw.length()) {
                        out.append((char) Integer.parseInt(raw.substring(i + 1, i + 5), 16));
                        i += 4;
                    } else {
                        out.append('u');
                    }
                }
                default -> out.append(n);
            }
        }
        return out.toString();
    }
}

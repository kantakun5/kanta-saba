package dev.fugu.discord.hub.chat;

import dev.fugu.discord.hub.HubTexts;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Discord emoji as readable text, and {@code :shortcode:} toward Discord.
 *
 * <p>Guild custom names are left as {@code :name:} by {@link #prepareForDiscordSrv} because
 * DiscordSRV expands them once, later, in {@code translateEmotes}. Expanding them here as well
 * would rewrite the mention a second time.
 */
public final class EmojiText {
    private static final Pattern CUSTOM =
            Pattern.compile("<a?:([A-Za-z0-9_]{2,32}):(\\d{17,20})>");
    private static final Pattern SHORTCODE =
            Pattern.compile("(?<![A-Za-z0-9_<]):(\\+1|-1|[A-Za-z0-9_]{2,32}):(?![0-9])");
    private static final Pattern MENTIONS =
            Pattern.compile(
                    "(?i)(?<![\\w])@(everyone|here)\\b|<@!?\\d{16,20}>|<@&\\d{16,20}>|<#\\d{16,20}>");

    private static final Map<String, Integer> BY_NAME = new HashMap<>();
    private static final Map<Integer, String> BY_CODE = new HashMap<>();

    static {
        primary("grinning", 0x1F600);
        primary("smile", 0x1F604);
        primary("joy", 0x1F602);
        primary("sweat_smile", 0x1F605);
        primary("slight_smile", 0x1F642);
        primary("wink", 0x1F609);
        primary("cry", 0x1F622);
        primary("sob", 0x1F62D);
        primary("rage", 0x1F621);
        primary("thinking", 0x1F914);
        primary("thumbsup", 0x1F44D);
        primary("thumbsdown", 0x1F44E);
        primary("wave", 0x1F44B);
        primary("ok_hand", 0x1F44C);
        primary("clap", 0x1F44F);
        primary("pray", 0x1F64F);
        primary("eyes", 0x1F440);
        primary("fire", 0x1F525);
        primary("tada", 0x1F389);
        primary("skull", 0x1F480);
        primary("100", 0x1F4AF);
        primary("heart", 0x2764);
        primary("star", 0x2B50);
        primary("warning", 0x26A0);
        primary("white_check_mark", 0x2705);
        primary("x", 0x274C);
        alias("+1", "thumbsup");
        alias("-1", "thumbsdown");
    }

    private EmojiText() {}

    public static String toMinecraft(String raw) {
        return toMinecraft(raw, customNames(raw));
    }

    public static String toMinecraft(String raw, Set<String> keepShortcodes) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        Set<String> keep = keepShortcodes == null ? Set.of() : keepShortcodes;
        String named = CUSTOM.matcher(raw).replaceAll(":$1:");
        String expanded = expandFontSafe(walk(named), keep);
        return guardMentions(raw, expanded);
    }

    /** Unicode shortcodes only. Guild {@code :name:} stays for DiscordSRV. */
    public static String prepareForDiscordSrv(String raw, Map<String, EmojiCatalog.Entry> catalog) {
        return replaceShortcodes(raw, catalog, false);
    }

    /** Final Discord text, including custom emoji mentions. */
    public static String toDiscord(String raw, Map<String, EmojiCatalog.Entry> catalog) {
        return replaceShortcodes(raw, catalog, true);
    }

    public static Set<String> customNames(String raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Matcher matcher = CUSTOM.matcher(raw);
        Set<String> names = new LinkedHashSet<>();
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return Set.copyOf(names);
    }

    static String guardMentions(String before, String after) {
        if (after == null) {
            return before == null ? "" : before;
        }
        if (mentionSignals(after) > mentionSignals(before == null ? "" : before)) {
            return before == null ? "" : before;
        }
        return after;
    }

    static int mentionSignals(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        Matcher matcher = MENTIONS.matcher(text);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private static String replaceShortcodes(
            String raw, Map<String, EmojiCatalog.Entry> catalog, boolean emitMentions) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        Map<String, EmojiCatalog.Entry> known = catalog == null ? Map.of() : catalog;
        Matcher matcher = SHORTCODE.matcher(raw);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String name = matcher.group(1);
            String replacement = matcher.group(0);
            EmojiCatalog.Entry custom = known.get(name);
            if (custom != null && EmojiCatalog.valid(custom)) {
                if (emitMentions) {
                    replacement = mention(custom);
                }
            } else {
                Integer code = BY_NAME.get(name);
                if (code != null) {
                    replacement = new String(Character.toChars(code));
                }
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return guardMentions(raw, out.toString());
    }

    private static String mention(EmojiCatalog.Entry entry) {
        String prefix = entry.animated() ? "<a:" : "<:";
        return prefix + entry.name() + ":" + entry.id() + ">";
    }

    private static String expandFontSafe(String text, Set<String> keep) {
        Matcher matcher = SHORTCODE.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String name = matcher.group(1);
            String replacement = matcher.group(0);
            Integer code = BY_NAME.get(name);
            if (code != null
                    && fontSafe(code)
                    && !keep.contains(name)
                    && !keep.contains(primaryOf(name))) {
                replacement = new String(Character.toChars(code));
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String primaryOf(String name) {
        if ("+1".equals(name)) {
            return "thumbsup";
        }
        if ("-1".equals(name)) {
            return "thumbsdown";
        }
        return name;
    }

    private static String walk(String text) {
        StringBuilder out = new StringBuilder();
        int index = 0;
        while (index < text.length()) {
            int cp = text.codePointAt(index);
            if (!isClusterStart(cp)) {
                out.appendCodePoint(cp);
                index += Character.charCount(cp);
                continue;
            }
            int end = consumeCluster(text, index);
            out.append(renderCluster(text.substring(index, end)));
            index = end;
        }
        return out.toString();
    }

    private static int consumeCluster(String text, int start) {
        int index = start;
        int cp = text.codePointAt(index);
        boolean regional = isRegional(cp);
        index += Character.charCount(cp);
        boolean afterZwj = false;
        while (index < text.length()) {
            int next = text.codePointAt(index);
            if (next == 0xFE0E || next == 0xFE0F || next == 0x20E3 || isSkin(next)) {
                index += Character.charCount(next);
                afterZwj = false;
                continue;
            }
            if (next == 0x200D) {
                index += Character.charCount(next);
                afterZwj = true;
                continue;
            }
            if (afterZwj && isClusterStart(next)) {
                index += Character.charCount(next);
                afterZwj = false;
                continue;
            }
            if (regional && isRegional(next)) {
                index += Character.charCount(next);
                regional = false;
                continue;
            }
            break;
        }
        return index;
    }

    private static String renderCluster(String cluster) {
        boolean complex = false;
        int bases = 0;
        int first = -1;
        StringBuilder plain = new StringBuilder();
        int index = 0;
        while (index < cluster.length()) {
            int cp = cluster.codePointAt(index);
            index += Character.charCount(cp);
            if (cp == 0xFE0E || cp == 0xFE0F || cp == 0x20E3) {
                continue;
            }
            if (cp == 0x200D || isSkin(cp)) {
                complex = true;
                continue;
            }
            if (first < 0) {
                first = cp;
            }
            bases++;
            if (!fontSafe(cp)) {
                complex = true;
            }
            plain.appendCodePoint(cp);
        }
        if (!complex && bases > 0) {
            return plain.toString();
        }
        if (bases == 1 && first >= 0) {
            String name = BY_CODE.get(first);
            if (name != null) {
                return ":" + name + ":";
            }
        }
        return HubTexts.EMOJI_FALLBACK;
    }

    static boolean fontSafe(int codePoint) {
        if (codePoint == 0x00A9
                || codePoint == 0x00AE
                || codePoint == 0x203C
                || codePoint == 0x2049
                || codePoint == 0x2122
                || codePoint == 0x2139
                || codePoint == 0x3030
                || codePoint == 0x303D
                || codePoint == 0x3297
                || codePoint == 0x3299
                || codePoint == 0x231A
                || codePoint == 0x231B
                || codePoint == 0x2328
                || codePoint == 0x23CF
                || codePoint == 0x24C2
                || codePoint == 0x25AA
                || codePoint == 0x25AB
                || codePoint == 0x25B6
                || codePoint == 0x25C0) {
            return true;
        }
        if (codePoint >= 0x2194 && codePoint <= 0x2199) {
            return true;
        }
        if (codePoint >= 0x21A9 && codePoint <= 0x21AA) {
            return true;
        }
        if (codePoint >= 0x23E9 && codePoint <= 0x23F3) {
            return true;
        }
        if (codePoint >= 0x23F8 && codePoint <= 0x23FA) {
            return true;
        }
        if (codePoint >= 0x25FB && codePoint <= 0x25FE) {
            return true;
        }
        if (codePoint >= 0x2600 && codePoint <= 0x27BF) {
            return true;
        }
        return codePoint >= 0x2B00 && codePoint <= 0x2BFF;
    }

    private static boolean isClusterStart(int codePoint) {
        if (isSkin(codePoint)
                || codePoint == 0x200D
                || codePoint == 0xFE0E
                || codePoint == 0xFE0F
                || codePoint == 0x20E3) {
            return false;
        }
        if (isRegional(codePoint) || (codePoint >= 0x1F000 && codePoint <= 0x1FAFF)) {
            return true;
        }
        return fontSafe(codePoint) && (BY_CODE.containsKey(codePoint) || codePoint >= 0x2600);
    }

    private static boolean isRegional(int codePoint) {
        return codePoint >= 0x1F1E6 && codePoint <= 0x1F1FF;
    }

    private static boolean isSkin(int codePoint) {
        return codePoint >= 0x1F3FB && codePoint <= 0x1F3FF;
    }

    private static void primary(String name, int codePoint) {
        BY_NAME.put(name, codePoint);
        BY_CODE.putIfAbsent(codePoint, name);
    }

    private static void alias(String alias, String primaryName) {
        Integer codePoint = BY_NAME.get(primaryName);
        if (codePoint != null) {
            BY_NAME.put(alias, codePoint);
        }
    }
}

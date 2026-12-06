package dev.fugu.discord.hub.chat;

import dev.fugu.discord.hub.HubTexts;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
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
            Pattern.compile("<(a?):([A-Za-z0-9_]{2,32}):(\\d{17,20})>");
    private static final Pattern SHORTCODE =
            Pattern.compile("(?<![A-Za-z0-9_<]):(\\+1|-1|x|v|[A-Za-z0-9_]{2,32}):(?![0-9])");
    private static final Pattern SEGMENT_TOKEN =
            Pattern.compile(
                    "<(a?):([A-Za-z0-9_]{2,32}):(\\d{17,20})>|(?<![A-Za-z0-9_<]):([A-Za-z0-9_]{2,32}):(?![0-9])");
    private static final Pattern MENTIONS =
            Pattern.compile(
                    "(?i)(?<![\\w])@(everyone|here)\\b|<@!?\\d{16,20}>|<@&\\d{16,20}>|<#\\d{16,20}>");

    private static final Map<String, Integer> BY_NAME = new HashMap<>();
    private static final Map<Integer, String> BY_CODE = new HashMap<>();

    public sealed interface Segment permits TextSegment, CustomEmojiSegment {}

    public record TextSegment(String text) implements Segment {
        public TextSegment {
            text = text == null ? "" : text;
        }
    }

    public record CustomEmojiSegment(String id, String name, String alias, boolean animated)
            implements Segment {}

    static {
        // Core 26 mappings + +1/-1 (preserved for full backward compatibility).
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

        // Common everyday Unicode emojis (~90 total).
        primary("smiley", 0x1F603);
        primary("laughing", 0x1F606);
        primary("blush", 0x1F60A);
        primary("innocent", 0x1F607);
        primary("heart_eyes", 0x1F60D);
        primary("star_struck", 0x1F929);
        primary("kissing_heart", 0x1F618);
        primary("yum", 0x1F60B);
        primary("stuck_out_tongue", 0x1F61B);
        primary("zany_face", 0x1F92A);
        primary("sunglasses", 0x1F60E);
        primary("nerd", 0x1F913);
        primary("smirk", 0x1F60F);
        primary("unamused", 0x1F612);
        primary("rolling_eyes", 0x1F644);
        primary("grimacing", 0x1F62C);
        primary("relieved", 0x1F60C);
        primary("pensive", 0x1F614);
        primary("sleepy", 0x1F62A);
        primary("sleeping", 0x1F634);
        primary("exploding_head", 0x1F92F);
        primary("flushed", 0x1F633);
        primary("pleading_face", 0x1F97A);
        primary("scream", 0x1F631);
        primary("angry", 0x1F620);
        primary("triumph", 0x1F624);
        primary("partying_face", 0x1F973);
        primary("melting_face", 0x1FAE0);
        primary("saluting_face", 0x1FAE1);
        primary("raised_hands", 0x1F64C);
        primary("muscle", 0x1F4AA);
        primary("handshake", 0x1F91D);
        primary("point_up", 0x261D);
        primary("point_right", 0x1F449);
        primary("point_left", 0x1F448);
        primary("v", 0x270C);
        primary("crossed_fingers", 0x1F91E);
        primary("sparkling_heart", 0x1F496);
        primary("blue_heart", 0x1F499);
        primary("green_heart", 0x1F49A);
        primary("yellow_heart", 0x1F49B);
        primary("purple_heart", 0x1F49C);
        primary("broken_heart", 0x1F494);
        primary("sparkles", 0x2728);
        primary("zap", 0x26A1);
        primary("boom", 0x1F4A5);
        primary("sweat_drops", 0x1F4A6);
        primary("zzz", 0x1F4A4);
        primary("bulb", 0x1F4A1);
        primary("bell", 0x1F514);
        primary("mega", 0x1F4E3);
        primary("rocket", 0x1F680);
        primary("crown", 0x1F451);
        primary("gem", 0x1F48E);
        primary("trophy", 0x1F3C6);
        primary("medal", 0x1F3C5);
        primary("gift", 0x1F381);
        primary("balloon", 0x1F388);
        primary("confetti_ball", 0x1F38A);
        primary("sun", 0x2600);
        primary("cloud", 0x2601);
        primary("umbrella", 0x2614);
        primary("snowflake", 0x2744);
        primary("rainbow", 0x1F308);
        primary("cat", 0x1F431);
        primary("dog", 0x1F436);
        primary("frog", 0x1F438);
        primary("penguin", 0x1F427);
        primary("coffee", 0x2615);
        primary("pizza", 0x1F355);
        primary("cake", 0x1F370);
        primary("apple", 0x1F34E);
        primary("pick", 0x26CF);
        primary("crossed_swords", 0x2694);
        primary("shield", 0x1F6E1);
        primary("compass", 0x1F9ED);
        primary("question", 0x2753);
        primary("exclamation", 0x2757);
        primary("checkered_flag", 0x1F3C1);
        primary("hourglass", 0x231B);
        primary("notes", 0x1F3B6);
        primary("video_game", 0x1F3AE);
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
        String named = CUSTOM.matcher(raw).replaceAll(":$2:");
        String expanded = expandFontSafe(walk(named), keep);
        return guardMentions(raw, expanded);
    }

    /** Unicode shortcodes only. Guild {@code :name:} stays for DiscordSRV. */
    public static String prepareForDiscordSrv(String raw, Map<String, EmojiCatalog.Entry> catalog) {
        return replaceShortcodes(raw, catalog, false);
    }

    /**
     * Role- and collision-aware DiscordSRV outbound formatter:
     * <ul>
     *   <li>Unusable custom emoji becomes {@code :\u200Btoken:} so DiscordSRV does not expand it.</li>
     *   <li>Unique usable custom emoji stays {@code :name:} for DiscordSRV {@code translateEmotes}.</li>
     *   <li>Colliding or alias-remapped custom emoji expands directly with a safe tag that cannot
     *       re-trigger {@code translateEmotes}.</li>
     *   <li>Unknown shortcodes expand from the built-in Unicode table.</li>
     * </ul>
     */
    public static String prepareForDiscordSrv(
            String raw,
            EmojiCatalog catalog,
            Set<String> senderRoleIds,
            boolean senderLinked) {
        return prepareForDiscordSrv(raw, catalog, senderRoleIds, senderLinked, false);
    }

    /**
     * Role- and collision-aware DiscordSRV outbound formatter.
     *
     * @param forceExplicitTags when {@code true} (e.g. pinned {@code emoji-guild-id}), expands all
     *     usable custom emojis directly to {@code <a?:e_<last6>:<id>>} so DiscordSRV {@code
     *     translateEmotes} on the chat guild cannot miss or hijack them
     */
    public static String prepareForDiscordSrv(
            String raw,
            EmojiCatalog catalog,
            Set<String> senderRoleIds,
            boolean senderLinked,
            boolean forceExplicitTags) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        EmojiCatalog effective = catalog == null ? new EmojiCatalog() : catalog;
        Set<String> duplicates = effective.duplicateNames();
        Set<String> allGuildNames = effective.allGuildNames();
        Matcher matcher = SHORTCODE.matcher(raw);
        StringBuilder out = new StringBuilder(raw.length());
        while (matcher.find()) {
            String token = matcher.group(1);
            String replacement = matcher.group(0);
            Optional<EmojiCatalog.Entry> found = effective.byAlias(token);
            if (found.isPresent() && EmojiCatalog.valid(found.get())) {
                EmojiCatalog.Entry entry = found.get();
                if (!effective.canUse(entry, senderRoleIds, senderLinked)) {
                    replacement = ":\u200B" + token + ":";
                } else if (!forceExplicitTags
                        && entry.alias().equals(entry.name())
                        && !duplicates.contains(entry.name())) {
                    replacement = ":" + entry.name() + ":";
                } else {
                    String safeTag =
                            (!forceExplicitTags && !allGuildNames.contains(entry.alias()))
                                    ? entry.alias()
                                    : "e_" + entry.id().substring(Math.max(0, entry.id().length() - 6));
                    replacement = (entry.animated() ? "<a:" : "<:") + safeTag + ":" + entry.id() + ">";
                }
            } else {
                Integer code = BY_NAME.get(token);
                if (code != null) {
                    replacement = new String(Character.toChars(code));
                }
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return guardMentions(raw, out.toString());
    }

    /** Final Discord text, including custom emoji mentions. */
    public static String toDiscord(String raw, Map<String, EmojiCatalog.Entry> catalog) {
        return replaceShortcodes(raw, catalog, true);
    }

    /**
     * Splits text into {@link TextSegment} and {@link CustomEmojiSegment} for {@code <a?:name:id>}
     * tags and catalog-known {@code :alias:} shortcodes without altering colons inside times or URLs.
     */
    public static List<Segment> parseCustomEmojis(String text, EmojiCatalog catalog) {
        return parseCustomEmojis(text, catalog, entry -> true);
    }

    /**
     * Splits text into {@link TextSegment} and {@link CustomEmojiSegment}, keeping disallowed
     * catalog entries as plain {@link TextSegment}s.
     */
    public static List<Segment> parseCustomEmojis(
            String text, EmojiCatalog catalog, Predicate<EmojiCatalog.Entry> allowed) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        Matcher matcher = SEGMENT_TOKEN.matcher(text);
        List<Segment> segments = new ArrayList<>();
        StringBuilder plainBuffer = new StringBuilder();
        int cursor = 0;
        while (matcher.find()) {
            if (matcher.start() > cursor) {
                plainBuffer.append(text, cursor, matcher.start());
            }
            String tagId = matcher.group(3);
            if (tagId != null) {
                boolean animated = "a".equals(matcher.group(1));
                String rawName = matcher.group(2);
                EmojiCatalog.Entry entry =
                        catalog == null ? null : catalog.byId(tagId).orElse(null);
                if (entry != null
                        && (!EmojiCatalog.valid(entry)
                                || (allowed != null && !allowed.test(entry)))) {
                    plainBuffer.append(matcher.group(0));
                } else {
                    String name = entry != null ? entry.name() : rawName;
                    String alias = entry != null ? entry.alias() : rawName;
                    boolean finalAnimated =
                            entry != null ? (animated || entry.animated()) : animated;
                    flushPlain(plainBuffer, segments);
                    segments.add(new CustomEmojiSegment(tagId, name, alias, finalAnimated));
                }
            } else {
                String shortcode = matcher.group(4);
                EmojiCatalog.Entry entry =
                        catalog == null ? null : catalog.byAlias(shortcode).orElse(null);
                if (entry != null
                        && EmojiCatalog.valid(entry)
                        && (allowed == null || allowed.test(entry))) {
                    flushPlain(plainBuffer, segments);
                    segments.add(
                            new CustomEmojiSegment(
                                    entry.id(), entry.name(), entry.alias(), entry.animated()));
                } else {
                    plainBuffer.append(matcher.group(0));
                }
            }
            cursor = matcher.end();
        }
        if (cursor < text.length()) {
            plainBuffer.append(text, cursor, text.length());
        }
        flushPlain(plainBuffer, segments);
        return List.copyOf(segments);
    }

    static Set<String> registeredShortcodes() {
        return Set.copyOf(BY_NAME.keySet());
    }

    static boolean matchesShortcode(String token) {
        return token != null && SHORTCODE.matcher(token).matches();
    }

    private static void flushPlain(StringBuilder plainBuffer, List<Segment> segments) {
        if (!plainBuffer.isEmpty()) {
            segments.add(new TextSegment(plainBuffer.toString()));
            plainBuffer.setLength(0);
        }
    }

    public static Set<String> customNames(String raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Matcher matcher = CUSTOM.matcher(raw);
        Set<String> names = new LinkedHashSet<>();
        while (matcher.find()) {
            names.add(matcher.group(2));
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

package dev.fugu.gacha;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Frozen {@code casino.db.round_records} payload for one slot spin (design contract 5.4 leg 4).
 * Canonical JSON (version 1) is frozen in {@code slot_spins.round_stats_snapshot} during leg 4a
 * and must match the {@code casino.db} row field-for-field during leg 4b / startup redrive.
 */
public record RoundStatsSnapshot(
        String playerUuid,
        long wagerMinor,
        long payoutMinor,
        boolean push,
        long poolContribMinor) {

    public static final int ROUND_STATS_SNAPSHOT_VERSION = 1;
    public static final int SNAPSHOT_VERSION = ROUND_STATS_SNAPSHOT_VERSION;

    private static final Pattern PLAYER_UUID =
            Pattern.compile("\"playerUuid\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
    private static final Pattern WAGER =
            Pattern.compile("\"wagerMinor\"\\s*:\\s*(-?\\d+)");
    private static final Pattern PAYOUT =
            Pattern.compile("\"payoutMinor\"\\s*:\\s*(-?\\d+)");
    private static final Pattern PUSH =
            Pattern.compile("\"push\"\\s*:\\s*(true|false)");
    private static final Pattern POOL =
            Pattern.compile("\"poolContribMinor\"\\s*:\\s*(-?\\d+)");
    private static final Pattern VERSION =
            Pattern.compile("\"v\"\\s*:\\s*(-?\\d+)");

    public RoundStatsSnapshot {
        Objects.requireNonNull(playerUuid, "playerUuid");
        try {
            UUID.fromString(playerUuid.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("invalid playerUuid: " + playerUuid, ex);
        }
        playerUuid = playerUuid.trim();
        if (wagerMinor < 0L || payoutMinor < 0L || poolContribMinor < 0L) {
            throw new IllegalArgumentException("round stats amounts must be >= 0");
        }
    }

    public static RoundStatsSnapshot of(
            String playerUuid, long wagerMinor, long payoutMinor, boolean push,
            long poolContribMinor) {
        return new RoundStatsSnapshot(playerUuid, wagerMinor, payoutMinor, push, poolContribMinor);
    }

    /** Exact canonical form: {@code {"v":1,"playerUuid":"...","wagerMinor":...}}. */
    public String toCanonicalJson() {
        StringBuilder sb = new StringBuilder(128);
        sb.append("{\"v\":").append(ROUND_STATS_SNAPSHOT_VERSION);
        sb.append(",\"playerUuid\":");
        appendJsonString(sb, playerUuid);
        sb.append(",\"wagerMinor\":").append(wagerMinor);
        sb.append(",\"payoutMinor\":").append(payoutMinor);
        sb.append(",\"push\":").append(push);
        sb.append(",\"poolContribMinor\":").append(poolContribMinor);
        sb.append('}');
        return sb.toString();
    }

    public String toJson() {
        return toCanonicalJson();
    }

    /**
     * Parses a frozen snapshot. Unknown versions and missing/invalid fields fail closed.
     */
    public static RoundStatsSnapshot parseCanonicalJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("empty round stats snapshot");
        }
        Matcher version = VERSION.matcher(json);
        if (!version.find()) {
            throw new IllegalArgumentException("round stats snapshot missing version");
        }
        long v = parseLong(version.group(1), "v");
        if (v != ROUND_STATS_SNAPSHOT_VERSION) {
            throw new IllegalArgumentException("unsupported round stats snapshot version: " + v);
        }
        String uuid = required(PLAYER_UUID, json, "playerUuid");
        String rawUuid = unescapeJsonString(uuid);
        return new RoundStatsSnapshot(
                rawUuid,
                parseLong(required(WAGER, json, "wagerMinor"), "wagerMinor"),
                parseLong(required(PAYOUT, json, "payoutMinor"), "payoutMinor"),
                Boolean.parseBoolean(required(PUSH, json, "push")),
                parseLong(required(POOL, json, "poolContribMinor"), "poolContribMinor"));
    }

    public static RoundStatsSnapshot fromJson(String json) {
        return parseCanonicalJson(json);
    }

    public static RoundStatsSnapshot parse(String json) {
        return parseCanonicalJson(json);
    }

    /** Field-for-field comparison used by leg 4b idempotent redrive. */
    public boolean matches(RoundStatsSnapshot other) {
        return other != null && equals(other);
    }

    private static String required(Pattern pattern, String json, String field) {
        Matcher m = pattern.matcher(json);
        if (!m.find()) {
            throw new IllegalArgumentException("round stats snapshot missing field: " + field);
        }
        return m.group(1);
    }

    private static long parseLong(String raw, String field) {
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("invalid round stats field: " + field, ex);
        }
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static String unescapeJsonString(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c != '\\' || i + 1 >= raw.length()) {
                out.append(c);
                continue;
            }
            char esc = raw.charAt(++i);
            switch (esc) {
                case '"' -> out.append('"');
                case '\\' -> out.append('\\');
                case '/' -> out.append('/');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'u' -> {
                    if (i + 4 >= raw.length()) {
                        throw new IllegalArgumentException("invalid \\u escape in snapshot");
                    }
                    out.append((char) Integer.parseInt(raw.substring(i + 1, i + 5), 16));
                    i += 4;
                }
                default -> throw new IllegalArgumentException("invalid JSON escape: \\" + esc);
            }
        }
        return out.toString();
    }
}

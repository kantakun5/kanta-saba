package dev.fugu.minion;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.random.RandomGenerator;
import java.util.regex.Pattern;

/**
 * One-time panel action tokens (B-302 R4-D/R7-D): actionIds are {@code ^(up|sl|mt|cl)_[a-z2-7]{26}$}
 * (29 chars = 2-char prefix + '_' + RFC4648 no-pad base32 of 128 bits, low 2 bits of the final char
 * fixed to 0). All binding data (target, price, session/panel generation, stage, expiry) lives in
 * this server-side table keyed by {@code (playerUUID, token)}. Consumption is an atomic remove
 * before any side effect; wrong type/stage/session/panel/expiry/reuse all fail with no effect.
 */
final class PanelTokens {

    record TokenEntry(
            String token,
            String opType,
            String stage,
            String targetKey,
            Long priceMinorOrNull,
            String currencyIdOrNull,
            long sessionGeneration,
            long panelGeneration,
            long issuedAtMs,
            long expiresAtMs) {}

    private record Key(UUID playerId, String token) {}

    private static final Pattern FORMAT = Pattern.compile("^(up|sl|mt|cl)_[a-z2-7]{26}$");
    private static final char[] ALPHABET = "abcdefghijklmnopqrstuvwxyz234567".toCharArray();
    static final long DEFAULT_TTL_MS = 120_000L;
    static final int MAX_PER_PLAYER = 32;

    private final Map<Key, TokenEntry> table = new ConcurrentHashMap<>();
    private final RandomGenerator random;
    private final LongSupplier nowMs;

    PanelTokens() {
        this(new SecureRandom(), System::currentTimeMillis);
    }

    PanelTokens(RandomGenerator random, LongSupplier nowMs) {
        this.random = Objects.requireNonNull(random, "random");
        this.nowMs = Objects.requireNonNull(nowMs, "nowMs");
    }

    static boolean isTokenActionId(String actionId) {
        return actionId != null && FORMAT.matcher(actionId).matches() && lastCharUnusedBitsZero(actionId);
    }

    /** Final base32 char carries only 3 payload bits; its low 2 bits must be zero (canonical encoding). */
    static boolean lastCharUnusedBitsZero(String actionId) {
        if (actionId == null || actionId.length() != 29) {
            return false;
        }
        int value = valueOf(actionId.charAt(28));
        return value >= 0 && (value & 0b00011) == 0;
    }

    static int valueOf(char c) {
        if (c >= 'a' && c <= 'z') {
            return c - 'a';
        }
        if (c >= '2' && c <= '7') {
            return 26 + (c - '2');
        }
        return -1;
    }

    /** Encodes 16 bytes (128 bits) into 26 base32 chars; the final char's low 2 bits are zero. */
    static String encode26(byte[] sixteenBytes) {
        if (sixteenBytes == null || sixteenBytes.length != 16) {
            throw new IllegalArgumentException("16 bytes required");
        }
        StringBuilder out = new StringBuilder(26);
        int buffer = 0;
        int bits = 0;
        for (byte b : sixteenBytes) {
            buffer = (buffer << 8) | (b & 0xFF);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                out.append(ALPHABET[(buffer >> bits) & 0x1F]);
            }
        }
        if (bits > 0) {
            out.append(ALPHABET[(buffer << (5 - bits)) & 0x1F]);
        }
        if (out.length() != 26) {
            throw new IllegalStateException("base32 length " + out.length());
        }
        return out.toString();
    }

    static byte[] decode26(String token26) {
        if (token26 == null || token26.length() != 26) {
            throw new IllegalArgumentException("26 chars required");
        }
        byte[] out = new byte[16];
        int buffer = 0;
        int bits = 0;
        int outPos = 0;
        for (int i = 0; i < 26; i++) {
            int v = valueOf(token26.charAt(i));
            if (v < 0) {
                throw new IllegalArgumentException("non-base32 char");
            }
            if (i == 25 && (v & 0b00011) != 0) {
                throw new IllegalArgumentException("non-canonical final char");
            }
            buffer = (buffer << 5) | v;
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                if (outPos < 16) {
                    out[outPos++] = (byte) ((buffer >> bits) & 0xFF);
                }
            }
        }
        return out;
    }

    String issue(
            UUID playerId,
            String opType,
            String stage,
            String targetKey,
            Long priceMinorOrNull,
            String currencyIdOrNull,
            long sessionGeneration,
            long panelGeneration,
            long ttlMs) {
        Objects.requireNonNull(playerId, "playerId");
        sweepExpired();
        byte[] raw = new byte[16];
        random.nextBytes(raw);
        String token26 = encode26(raw);
        long now = nowMs.getAsLong();
        TokenEntry entry =
                new TokenEntry(
                        token26,
                        opType,
                        stage,
                        targetKey,
                        priceMinorOrNull,
                        currencyIdOrNull,
                        sessionGeneration,
                        panelGeneration,
                        now,
                        now + Math.max(1L, ttlMs));
        // Per-player cap: evict oldest first so inspect spam cannot grow the table unboundedly.
        ArrayList<TokenEntry> mine = new ArrayList<>();
        for (Map.Entry<Key, TokenEntry> e : table.entrySet()) {
            if (e.getKey().playerId().equals(playerId)) {
                mine.add(e.getValue());
            }
        }
        if (mine.size() >= MAX_PER_PLAYER) {
            mine.sort(Comparator.comparingLong(TokenEntry::issuedAtMs));
            int evict = mine.size() - MAX_PER_PLAYER + 1;
            for (int i = 0; i < evict && i < mine.size(); i++) {
                table.remove(new Key(playerId, mine.get(i).token()));
            }
        }
        table.put(new Key(playerId, token26), entry);
        return opType + "_" + token26;
    }

    /** Peek without consuming (used by the provider to resolve the expected confirmation stage). */
    Optional<TokenEntry> peek(UUID playerId, String actionId) {
        if (!isTokenActionId(actionId)) {
            return Optional.empty();
        }
        return Optional.ofNullable(table.get(new Key(playerId, actionId.substring(3))));
    }

    /**
     * Validates and atomically consumes a token. {@code expectedStage == null} accepts any stage
     * (stage semantics then checked by the caller against the consumed entry).
     */
    Optional<TokenEntry> consume(
            UUID playerId,
            String actionId,
            String expectedStage,
            long currentSessionGeneration,
            long currentPanelGeneration) {
        if (!isTokenActionId(actionId)) {
            return Optional.empty();
        }
        String token = actionId.substring(3);
        String prefix = actionId.substring(0, 2);
        TokenEntry entry = table.remove(new Key(playerId, token));
        if (entry == null) {
            return Optional.empty();
        }
        long now = nowMs.getAsLong();
        if (now > entry.expiresAtMs()) {
            return Optional.empty();
        }
        if (!prefix.equals(entry.opType())) {
            return Optional.empty();
        }
        if (expectedStage != null && !expectedStage.equals(entry.stage())) {
            return Optional.empty();
        }
        if (entry.sessionGeneration() != currentSessionGeneration || currentSessionGeneration <= 0L) {
            return Optional.empty();
        }
        if (entry.panelGeneration() != currentPanelGeneration) {
            return Optional.empty();
        }
        return Optional.of(entry);
    }

    void sweepExpired() {
        long now = nowMs.getAsLong();
        table.entrySet().removeIf(e -> now > e.getValue().expiresAtMs());
    }

    void clearPlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        table.keySet().removeIf(k -> k.playerId().equals(playerId));
    }

    void clearAll() {
        table.clear();
    }

    int size() {
        return table.size();
    }

    List<TokenEntry> entriesOf(UUID playerId) {
        ArrayList<TokenEntry> out = new ArrayList<>();
        for (Map.Entry<Key, TokenEntry> e : table.entrySet()) {
            if (e.getKey().playerId().equals(playerId)) {
                out.add(e.getValue());
            }
        }
        return List.copyOf(out);
    }
}

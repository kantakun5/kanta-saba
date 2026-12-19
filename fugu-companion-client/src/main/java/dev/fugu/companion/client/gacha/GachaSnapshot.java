package dev.fugu.companion.client.gacha;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Client-side immutable snapshot decoded from {@code fugu:gacha_s2c} ({@code FGC1} v1).
 * Field names, caps, and semantics match server {@code dev.fugu.gacha.GachaWireCodec} verbatim.
 */
public record GachaSnapshot(
        boolean open,
        long seq,
        long eventId,
        long balanceMinor,
        int scale,
        long pullCostMinor,
        long ticketCostMinor,
        int pityCount,
        int pityThreshold,
        int dailyBought,
        int dailyCap,
        int pendingCount,
        boolean hasResumeSession,
        boolean inFlight,
        List<TicketStock> tickets,
        String selectedRarity,
        String animPhase,
        String showcaseTier,
        boolean fakeoutUpgrade,
        boolean pityTriggered,
        boolean freeSpinTriggered,
        List<String> reelStripMaterials,
        List<PullOutcome> outcomes,
        boolean canReroll,
        long rerollItemCostMinor,
        long rerollEnchantCostMinor,
        long rerollLevelCostMinor,
        String notice,
        boolean upsidePityInclusive,
        boolean dropPitiesPresent,
        boolean dropPityEnabled,
        List<DropPity> dropPities,
        long connectionEpoch,
        long screenGen,
        String lastAckRequestId,
        String lastAckStatus,
        String activeSessionId,
        long activeSessionVersion,
        long rerollFullCostMinor,
        boolean historyPresent,
        List<HistoryEntry> history,
        List<CodexEntry> codex,
        boolean balanceOk,
        int enchantMaxLevel,
        List<BandHint> bandHints,
        String selectionEchoRequestId) {

    public static final int MAX_TICKETS = 16;
    public static final int MAX_REEL_STRIP = 16;
    public static final int MAX_OUTCOMES = 16;
    public static final int MAX_BATCH_COUNT = 10;
    public static final int MAX_RARITY_CHARS = 32;
    public static final int MAX_TEXT_CHARS = 256;
    public static final int MAX_DROP_PITIES = 5;
    // B-279 tail caps (mirror server GachaWireCodec): history newest 30, codex 11+4 rows
    // (64 headroom), band hints 11 rarities (16 headroom).
    public static final int MAX_HISTORY_ENTRIES = 30;
    public static final int MAX_CODEX_ENTRIES = 64;
    public static final int MAX_BAND_HINTS = 16;
    public static final int MAX_REQUEST_ID_CHARS = 64;
    public static final int DEFAULT_PITY_THRESHOLD = 90;
    public static final int DEFAULT_DAILY_CAP = 5;

    /** One drop-pity path row in the B-248 S2C tail (source ids mirror the server enum). */
    public record DropPity(String source, int missStreak, int threshold) {
        public DropPity {
            source = source == null ? "" : source.trim().toUpperCase(Locale.ROOT);
            missStreak = Math.max(0, missStreak);
            threshold = Math.max(0, threshold);
        }

        /** Progress label: {@code miss/threshold} when active, {@code miss/OFF} when disabled. */
        public String progressLabel() {
            return threshold > 0 ? missStreak + "/" + threshold : missStreak + "/OFF";
        }
    }

    public record TicketStock(String rarity, String labelJa, int count, int colorRgb) {
        public TicketStock {
            rarity = safeStr(rarity, MAX_RARITY_CHARS);
            labelJa = safeStr(labelJa, 64);
            count = Math.max(0, count);
        }

        public int colorArgb() {
            return 0xFF000000 | (colorRgb & 0x00FFFFFF);
        }
    }

    public record PullOutcome(
            String material,
            String itemNameJa,
            String enchantNameJa,
            int enchantLevel,
            String tier,
            String ticketRarity,
            boolean pity,
            boolean freeSpin,
            boolean gokujoWin,
            String gokujoPrizeName) {
        public PullOutcome {
            material = safeStr(material, 64);
            itemNameJa = safeStr(itemNameJa, 96);
            enchantNameJa = safeStr(enchantNameJa, 96);
            enchantLevel = Math.max(0, enchantLevel);
            tier = safeStr(tier, 32);
            ticketRarity = safeStr(ticketRarity, MAX_RARITY_CHARS);
            gokujoPrizeName = safeStr(gokujoPrizeName, 128);
        }
    }

    /** One B-279 history row (newest 30 pulls; mirror of server {@code HistoryEntry}). */
    public record HistoryEntry(
            String rarity,
            String itemNameJa,
            String enchantNameJa,
            int enchantLevel,
            String tier,
            String source,
            long createdMs,
            boolean upside,
            boolean pity,
            boolean freeSpin,
            String gokujoPrizeName) {
        public HistoryEntry {
            rarity = safeStr(rarity, MAX_RARITY_CHARS);
            itemNameJa = safeStr(itemNameJa, 96);
            enchantNameJa = safeStr(enchantNameJa, 96);
            enchantLevel = Math.max(0, enchantLevel);
            tier = safeStr(tier, 32);
            source = safeStr(source, 32);
            createdMs = Math.max(0L, createdMs);
            gokujoPrizeName = safeStr(gokujoPrizeName, 128);
        }
    }

    /**
     * One B-279 codex row. Rarity rows set rarity/labelJa/band/ownedCount with {@code
     * gokujoPrizeId=""}/{@code won=false}; gokujo rows set {@code rarity="GOKUJO"}, {@code
     * labelJa}=prize label, {@code gokujoPrizeId} and {@code won}.
     */
    public record CodexEntry(
            String rarity,
            String labelJa,
            int mainMin,
            int mainMax,
            int upsideMin,
            int upsideMax,
            int ownedCount,
            String gokujoPrizeId,
            boolean won) {
        public CodexEntry {
            rarity = safeStr(rarity, MAX_RARITY_CHARS);
            labelJa = safeStr(labelJa, 128);
            mainMin = Math.max(0, mainMin);
            mainMax = Math.max(0, mainMax);
            upsideMin = Math.max(0, upsideMin);
            upsideMax = Math.max(0, upsideMax);
            ownedCount = Math.max(0, ownedCount);
            gokujoPrizeId = safeStr(gokujoPrizeId, 128);
        }
    }

    /** One B-279 band hint: server-configured enchant level band of one rarity. */
    public record BandHint(String rarity, int mainMin, int mainMax, int upsideMin, int upsideMax) {
        public BandHint {
            rarity = safeStr(rarity, MAX_RARITY_CHARS);
            mainMin = Math.max(0, mainMin);
            mainMax = Math.max(0, mainMax);
            upsideMin = Math.max(0, upsideMin);
            upsideMax = Math.max(0, upsideMax);
        }
    }

    public GachaSnapshot {
        tickets = copyCapped(tickets, MAX_TICKETS);
        selectedRarity = safeStr(selectedRarity, MAX_RARITY_CHARS);
        animPhase = safeStr(animPhase, 32);
        showcaseTier = safeStr(showcaseTier, 32);
        reelStripMaterials = copyCappedStrings(reelStripMaterials, MAX_REEL_STRIP, 64);
        outcomes = copyCapped(outcomes, MAX_OUTCOMES);
        notice = safeStr(notice, MAX_TEXT_CHARS);
        dropPities = copyCapped(dropPities, MAX_DROP_PITIES);
        history = copyCapped(history, MAX_HISTORY_ENTRIES);
        codex = copyCapped(codex, MAX_CODEX_ENTRIES);
        enchantMaxLevel = Math.max(0, enchantMaxLevel);
        bandHints = copyCapped(bandHints, MAX_BAND_HINTS);
        lastAckRequestId = safeStr(lastAckRequestId, MAX_REQUEST_ID_CHARS);
        selectionEchoRequestId = safeStr(selectionEchoRequestId, MAX_REQUEST_ID_CHARS);
        lastAckStatus = safeStr(lastAckStatus, 64);
        activeSessionId = safeStr(activeSessionId, 128);
    }

    /** Legacy 28-component constructor: tail fields take old-server defaults. */
    public GachaSnapshot(
            boolean open,
            long seq,
            long eventId,
            long balanceMinor,
            int scale,
            long pullCostMinor,
            long ticketCostMinor,
            int pityCount,
            int pityThreshold,
            int dailyBought,
            int dailyCap,
            int pendingCount,
            boolean hasResumeSession,
            boolean inFlight,
            List<TicketStock> tickets,
            String selectedRarity,
            String animPhase,
            String showcaseTier,
            boolean fakeoutUpgrade,
            boolean pityTriggered,
            boolean freeSpinTriggered,
            List<String> reelStripMaterials,
            List<PullOutcome> outcomes,
            boolean canReroll,
            long rerollItemCostMinor,
            long rerollEnchantCostMinor,
            long rerollLevelCostMinor,
            String notice) {
        this(
                open, seq, eventId, balanceMinor, scale, pullCostMinor, ticketCostMinor,
                pityCount, pityThreshold, dailyBought, dailyCap, pendingCount,
                hasResumeSession, inFlight, tickets, selectedRarity, animPhase, showcaseTier,
                fakeoutUpgrade, pityTriggered, freeSpinTriggered, reelStripMaterials, outcomes,
                canReroll, rerollItemCostMinor, rerollEnchantCostMinor, rerollLevelCostMinor,
                notice, false, false, false, List.of(), 0L, 0L, "", "", "", -1L, -1L,
                false, List.of(), List.of(), true, 0, List.of(), "");
    }

    /** B-248 39-component constructor: B-279 tail fields take old-server defaults. */
    public GachaSnapshot(
            boolean open,
            long seq,
            long eventId,
            long balanceMinor,
            int scale,
            long pullCostMinor,
            long ticketCostMinor,
            int pityCount,
            int pityThreshold,
            int dailyBought,
            int dailyCap,
            int pendingCount,
            boolean hasResumeSession,
            boolean inFlight,
            List<TicketStock> tickets,
            String selectedRarity,
            String animPhase,
            String showcaseTier,
            boolean fakeoutUpgrade,
            boolean pityTriggered,
            boolean freeSpinTriggered,
            List<String> reelStripMaterials,
            List<PullOutcome> outcomes,
            boolean canReroll,
            long rerollItemCostMinor,
            long rerollEnchantCostMinor,
            long rerollLevelCostMinor,
            String notice,
            boolean upsidePityInclusive,
            boolean dropPitiesPresent,
            boolean dropPityEnabled,
            List<DropPity> dropPities,
            long connectionEpoch,
            long screenGen,
            String lastAckRequestId,
            String lastAckStatus,
            String activeSessionId,
            long activeSessionVersion,
            long rerollFullCostMinor) {
        this(
                open, seq, eventId, balanceMinor, scale, pullCostMinor, ticketCostMinor,
                pityCount, pityThreshold, dailyBought, dailyCap, pendingCount,
                hasResumeSession, inFlight, tickets, selectedRarity, animPhase, showcaseTier,
                fakeoutUpgrade, pityTriggered, freeSpinTriggered, reelStripMaterials, outcomes,
                canReroll, rerollItemCostMinor, rerollEnchantCostMinor, rerollLevelCostMinor,
                notice, upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                connectionEpoch, screenGen, lastAckRequestId, lastAckStatus, activeSessionId,
                activeSessionVersion, rerollFullCostMinor,
                false, List.of(), List.of(), true, 0, List.of(), "");
    }

    /**
     * Pre-Fix-5 45-component canonical constructor: {@code selectionEchoRequestId} takes the
     * old-server default {@code ""}. Kept so existing call sites (e.g. {@link #EMPTY} shaped
     * constructions and the fabric test hook) keep compiling unchanged.
     */
    public GachaSnapshot(
            boolean open,
            long seq,
            long eventId,
            long balanceMinor,
            int scale,
            long pullCostMinor,
            long ticketCostMinor,
            int pityCount,
            int pityThreshold,
            int dailyBought,
            int dailyCap,
            int pendingCount,
            boolean hasResumeSession,
            boolean inFlight,
            List<TicketStock> tickets,
            String selectedRarity,
            String animPhase,
            String showcaseTier,
            boolean fakeoutUpgrade,
            boolean pityTriggered,
            boolean freeSpinTriggered,
            List<String> reelStripMaterials,
            List<PullOutcome> outcomes,
            boolean canReroll,
            long rerollItemCostMinor,
            long rerollEnchantCostMinor,
            long rerollLevelCostMinor,
            String notice,
            boolean upsidePityInclusive,
            boolean dropPitiesPresent,
            boolean dropPityEnabled,
            List<DropPity> dropPities,
            long connectionEpoch,
            long screenGen,
            String lastAckRequestId,
            String lastAckStatus,
            String activeSessionId,
            long activeSessionVersion,
            long rerollFullCostMinor,
            boolean historyPresent,
            List<HistoryEntry> history,
            List<CodexEntry> codex,
            boolean balanceOk,
            int enchantMaxLevel,
            List<BandHint> bandHints) {
        this(
                open, seq, eventId, balanceMinor, scale, pullCostMinor, ticketCostMinor,
                pityCount, pityThreshold, dailyBought, dailyCap, pendingCount,
                hasResumeSession, inFlight, tickets, selectedRarity, animPhase, showcaseTier,
                fakeoutUpgrade, pityTriggered, freeSpinTriggered, reelStripMaterials, outcomes,
                canReroll, rerollItemCostMinor, rerollEnchantCostMinor, rerollLevelCostMinor,
                notice, upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                connectionEpoch, screenGen, lastAckRequestId, lastAckStatus, activeSessionId,
                activeSessionVersion, rerollFullCostMinor, historyPresent, history, codex,
                balanceOk, enchantMaxLevel, bandHints, "");
    }

    public GachaSnapshot withUpsidePityInclusive(boolean value) {
        return copyWith(value, dropPitiesPresent, dropPityEnabled, dropPities, connectionEpoch,
                screenGen, lastAckRequestId, lastAckStatus, activeSessionId, activeSessionVersion,
                rerollFullCostMinor, historyPresent, history, codex, balanceOk, enchantMaxLevel,
                bandHints, selectionEchoRequestId);
    }

    public GachaSnapshot withDropPities(boolean present, boolean enabled, List<DropPity> values) {
        return copyWith(upsidePityInclusive, present, enabled, values, connectionEpoch, screenGen,
                lastAckRequestId, lastAckStatus, activeSessionId, activeSessionVersion,
                rerollFullCostMinor, historyPresent, history, codex, balanceOk, enchantMaxLevel,
                bandHints, selectionEchoRequestId);
    }

    public GachaSnapshot withConnectionEpochScreenGen(long epoch, long gen) {
        return copyWith(upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities, epoch,
                gen, lastAckRequestId, lastAckStatus, activeSessionId, activeSessionVersion,
                rerollFullCostMinor, historyPresent, history, codex, balanceOk, enchantMaxLevel,
                bandHints, selectionEchoRequestId);
    }

    public GachaSnapshot withLastAck(String requestId, String status) {
        return copyWith(upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                connectionEpoch, screenGen, requestId, status, activeSessionId,
                activeSessionVersion, rerollFullCostMinor, historyPresent, history, codex,
                balanceOk, enchantMaxLevel, bandHints, selectionEchoRequestId);
    }

    public GachaSnapshot withActiveSession(String sessionId, long version) {
        return copyWith(upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                connectionEpoch, screenGen, lastAckRequestId, lastAckStatus, sessionId, version,
                rerollFullCostMinor, historyPresent, history, codex, balanceOk, enchantMaxLevel,
                bandHints, selectionEchoRequestId);
    }

    public GachaSnapshot withRerollFullCostMinor(long value) {
        return copyWith(upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                connectionEpoch, screenGen, lastAckRequestId, lastAckStatus, activeSessionId,
                activeSessionVersion, value, historyPresent, history, codex, balanceOk,
                enchantMaxLevel, bandHints, selectionEchoRequestId);
    }

    /** B-279 tail: history presence flag + newest entries (empty on old servers). */
    public GachaSnapshot withHistory(boolean present, List<HistoryEntry> values) {
        return copyWith(upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                connectionEpoch, screenGen, lastAckRequestId, lastAckStatus, activeSessionId,
                activeSessionVersion, rerollFullCostMinor, present, values, codex, balanceOk,
                enchantMaxLevel, bandHints, selectionEchoRequestId);
    }

    /** B-279 tail: codex rows (rarity bands + gokujo won marks). */
    public GachaSnapshot withCodex(List<CodexEntry> values) {
        return copyWith(upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                connectionEpoch, screenGen, lastAckRequestId, lastAckStatus, activeSessionId,
                activeSessionVersion, rerollFullCostMinor, historyPresent, history, values,
                balanceOk, enchantMaxLevel, bandHints, selectionEchoRequestId);
    }

    /** B-279 tail: whether {@code balanceMinor} was fetched successfully (old server: true). */
    public GachaSnapshot withBalanceOk(boolean value) {
        return copyWith(upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                connectionEpoch, screenGen, lastAckRequestId, lastAckStatus, activeSessionId,
                activeSessionVersion, rerollFullCostMinor, historyPresent, history, codex, value,
                enchantMaxLevel, bandHints, selectionEchoRequestId);
    }

    /** B-279 tail: configured enchant max level (0 = absent/old server). */
    public GachaSnapshot withEnchantMaxLevel(int value) {
        return copyWith(upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                connectionEpoch, screenGen, lastAckRequestId, lastAckStatus, activeSessionId,
                activeSessionVersion, rerollFullCostMinor, historyPresent, history, codex,
                balanceOk, value, bandHints, selectionEchoRequestId);
    }

    /** B-279 tail: per-rarity level-band hints from the live server config. */
    public GachaSnapshot withBandHints(List<BandHint> values) {
        return copyWith(upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                connectionEpoch, screenGen, lastAckRequestId, lastAckStatus, activeSessionId,
                activeSessionVersion, rerollFullCostMinor, historyPresent, history, codex,
                balanceOk, enchantMaxLevel, values, selectionEchoRequestId);
    }

    /** B-279 tail in one copy. */
    public GachaSnapshot withB279Tail(
            boolean present,
            List<HistoryEntry> historyValues,
            List<CodexEntry> codexValues,
            boolean balanceOkValue,
            int enchantMaxLevelValue,
            List<BandHint> bandHintValues) {
        return copyWith(upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                connectionEpoch, screenGen, lastAckRequestId, lastAckStatus, activeSessionId,
                activeSessionVersion, rerollFullCostMinor, present, historyValues, codexValues,
                balanceOkValue, enchantMaxLevelValue, bandHintValues, selectionEchoRequestId);
    }

    /**
     * Fix-5 tail: {@code requestId} echoed back for the confirmed {@code SELECT_RARITY}
     * (empty on old servers that never echo, normalized to at most 64 chars).
     */
    public GachaSnapshot withSelectionEcho(String requestId) {
        return copyWith(upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                connectionEpoch, screenGen, lastAckRequestId, lastAckStatus, activeSessionId,
                activeSessionVersion, rerollFullCostMinor, historyPresent, history, codex,
                balanceOk, enchantMaxLevel, bandHints, requestId);
    }

    private GachaSnapshot copyWith(
            boolean upside, boolean present, boolean enabled, List<DropPity> pits, long epoch,
            long gen, String ackId, String ackStatus, String sessionId, long sessionVersion,
            long fullCost, boolean histPresent, List<HistoryEntry> hist, List<CodexEntry> codexValues,
            boolean balOk, int maxLevel, List<BandHint> hints, String echo) {
        return new GachaSnapshot(
                open, seq, eventId, balanceMinor, scale, pullCostMinor, ticketCostMinor, pityCount,
                pityThreshold, dailyBought, dailyCap, pendingCount, hasResumeSession, inFlight,
                tickets, selectedRarity, animPhase, showcaseTier, fakeoutUpgrade, pityTriggered,
                freeSpinTriggered, reelStripMaterials, outcomes, canReroll, rerollItemCostMinor,
                rerollEnchantCostMinor, rerollLevelCostMinor, notice, upside, present, enabled,
                pits, epoch, gen, ackId, ackStatus, sessionId, sessionVersion, fullCost,
                histPresent, hist, codexValues, balOk, maxLevel, hints, echo);
    }

    /** Sentinel consistency required by contract 6: empty id iff version -1. */
    public boolean hasConsistentActiveSessionSentinel() {
        return activeSessionId == null
                ? activeSessionVersion == -1L
                : activeSessionId.isEmpty() == (activeSessionVersion == -1L);
    }

    /** True when the server exposes an unconfirmed Companion session (confirm button visible). */
    public boolean hasActiveSession() {
        return activeSessionVersion >= 0L && activeSessionId != null && !activeSessionId.isEmpty();
    }

    /** True when the B-279 tail is entirely at old-server defaults (absent history/balance/bands). */
    public boolean hasLegacyB279TailDefaults() {
        return !historyPresent
                && history.isEmpty()
                && codex.isEmpty()
                && balanceOk
                && enchantMaxLevel == 0
                && bandHints.isEmpty()
                && selectionEchoRequestId.isEmpty();
    }

    /** True when this snapshot carries only pre-B-248 tail defaults (old server wire). */
    public boolean hasLegacyTailDefaults() {
        return connectionEpoch == 0L
                && screenGen == 0L
                && !dropPitiesPresent
                && !upsidePityInclusive
                && rerollFullCostMinor == -1L
                && !hasActiveSession();
    }

    /**
     * Left-dock pity remaining display. Inclusive (B-248) semantics clamp to {@code >= 1} where
     * {@code 1} means the next pull is guaranteed; legacy semantics keep {@code 0} at threshold.
     */
    public int displayPityRemaining() {
        int rem = Math.max(1, pityThreshold) - Math.max(0, pityCount);
        return upsidePityInclusive ? Math.max(1, rem) : Math.max(0, rem);
    }

    /** Drop-pity row for {@code source}, or {@code null} when the server did not send it. */
    public DropPity dropPityFor(String source) {
        if (source == null) {
            return null;
        }
        for (DropPity p : dropPities) {
            if (p.source().equalsIgnoreCase(source)) {
                return p;
            }
        }
        return null;
    }

    public static final GachaSnapshot EMPTY =
            new GachaSnapshot(
                    false,
                    0L,
                    0L,
                    0L,
                    2,
                    10_000L,
                    10_000L,
                    0,
                    DEFAULT_PITY_THRESHOLD,
                    0,
                    DEFAULT_DAILY_CAP,
                    0,
                    false,
                    false,
                    List.of(),
                    "COMMON",
                    "IDLE",
                    "COMMON",
                    false,
                    false,
                    false,
                    List.of(),
                    List.of(),
                    false,
                    0L,
                    0L,
                    0L,
                    "");

    public TicketStock selectedTicket() {
        for (TicketStock t : tickets) {
            if (t.rarity().equalsIgnoreCase(selectedRarity)) {
                return t;
            }
        }
        return tickets.isEmpty() ? null : tickets.get(0);
    }

    public int selectedTicketCount() {
        TicketStock t = selectedTicket();
        return t == null ? 0 : t.count();
    }

    public int totalTicketCount() {
        int sum = 0;
        for (TicketStock t : tickets) {
            sum += Math.max(0, t.count());
        }
        return sum;
    }

    /** Returns the highest-ladder held ticket rarity, or empty if none held. */
    public String highestHeldRarity() {
        for (int i = tickets.size() - 1; i >= 0; i--) {
            TicketStock t = tickets.get(i);
            if (t.count() > 0) {
                return t.rarity();
            }
        }
        return "";
    }

    public PullOutcome bestOutcome() {
        int idx = bestOutcomeIndex(outcomes);
        return idx < 0 ? null : outcomes.get(idx);
    }

    public static int bestOutcomeIndex(List<PullOutcome> list) {
        if (list == null || list.isEmpty()) {
            return -1;
        }
        int bestIdx = 0;
        PullOutcome best = list.get(0);
        for (int i = 1; i < list.size(); i++) {
            PullOutcome cur = list.get(i);
            int curRank = tierRank(cur.tier());
            int bestRank = tierRank(best.tier());
            if (curRank > bestRank
                    || (curRank == bestRank && cur.enchantLevel() > best.enchantLevel())) {
                best = cur;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    public static String formatCoins(long minor, int scale) {
        long div = 1L;
        // B-279 B-8 (EC93): honor the real currency scale (0..6) instead of clamping to 4.
        int s = Math.max(0, Math.min(6, scale));
        for (int i = 0; i < s; i++) {
            div *= 10L;
        }
        boolean neg = minor < 0L;
        long abs = neg ? (minor == Long.MIN_VALUE ? Long.MAX_VALUE : -minor) : minor;
        long whole = abs / div;
        long frac = abs % div;
        String wholeFmt = String.format(Locale.ROOT, "%,d", whole);
        if (s == 0 || frac == 0L) {
            return (neg ? "-" : "") + wholeFmt;
        }
        String fracFmt = String.format(Locale.ROOT, "%0" + s + "d", frac);
        return (neg ? "-" : "") + wholeFmt + "." + fracFmt;
    }

    public static String formatYen(long minor, int scale) {
        return "¥" + formatCoins(minor, scale);
    }

    public static int tierRank(String tier) {
        if (tier == null) {
            return 0;
        }
        return switch (tier.trim().toUpperCase(Locale.ROOT)) {
            case "GOKUJO" -> 6;
            case "MYTHIC" -> 5;
            case "LEGENDARY" -> 4;
            case "EPIC" -> 3;
            case "RARE" -> 2;
            case "UNCOMMON" -> 1;
            default -> 0;
        };
    }

    public static String tierLabelJa(String tier) {
        if (tier == null || tier.isBlank()) {
            return "コモン";
        }
        return switch (tier.trim().toUpperCase(Locale.ROOT)) {
            case "GOKUJO" -> "極上";
            case "MYTHIC" -> "ミシック";
            case "LEGENDARY" -> "レジェンド";
            case "EPIC" -> "エピック";
            case "RARE" -> "レア";
            case "UNCOMMON" -> "アンコモン";
            default -> "コモン";
        };
    }

    public static String tierShortLabelJa(String tier) {
        if (tier == null || tier.isBlank()) {
            return "コモン";
        }
        return switch (tier.trim().toUpperCase(Locale.ROOT)) {
            case "GOKUJO" -> "極上";
            case "MYTHIC" -> "神話";
            case "LEGENDARY" -> "伝説";
            case "EPIC" -> "叙事";
            case "RARE" -> "レア";
            case "UNCOMMON" -> "上位";
            default -> "コモン";
        };
    }

    /**
     * Authoritative ARGB showcase accent per outcome tier (high contrast on dark shrine stage and
     * micro-tags): crimson-gold for GOKUJO, mythic magenta-gold for MYTHIC, warm gold for
     * LEGENDARY, amethyst purple for EPIC, sky blue for RARE, emerald for UNCOMMON, silver for
     * COMMON.
     */
    public static int tierColorArgb(String tier) {
        if (tier == null || tier.isBlank()) {
            return 0xFFD4D8E0;
        }
        return switch (tier.trim().toUpperCase(Locale.ROOT)) {
            case "GOKUJO" -> 0xFFFF5555;
            case "MYTHIC" -> 0xFFE866FF;
            case "LEGENDARY" -> 0xFFFFB830;
            case "EPIC" -> 0xFFBA78FF;
            case "RARE" -> 0xFF5CC8FF;
            case "UNCOMMON" -> 0xFF55E070;
            default -> 0xFFD4D8E0;
        };
    }

    /** Compact Japanese label fitting cleanly inside the 2-column ticket shelf without clipping. */
    public static String rarityShortLabelJa(String rarity, String fallbackLabelJa) {
        if (rarity == null || rarity.isBlank()) {
            return fallbackLabelJa == null ? "" : fallbackLabelJa;
        }
        return switch (rarity.trim().toUpperCase(Locale.ROOT)) {
            case "DIRT" -> "ダート";
            case "POTETO" -> "ポテト";
            case "COMMON" -> "コモン";
            case "UNCOMMON" -> "アンコモ";
            case "RARE" -> "レア";
            case "EPIC" -> "エピック";
            case "ULTIMATE" -> "アルティ";
            case "LEGENDARY" -> "レジェ";
            case "GODLIKE" -> "ゴッド";
            case "MORIMORI" -> "もりもり";
            case "GOKUJO" -> "極上";
            default -> fallbackLabelJa == null || fallbackLabelJa.isBlank() ? rarity : fallbackLabelJa;
        };
    }

    /** Human-readable enchant level band hint for the parchment info box and ticket tooltips. */
    public static String rarityBandHintJa(String rarity) {
        if (rarity == null) {
            return "Lv.1〜10 (上振れあり)";
        }
        return switch (rarity.trim().toUpperCase(Locale.ROOT)) {
            case "DIRT" -> "主帯 Lv.1〜4 / 上振れ Lv.5";
            case "POTETO" -> "主帯 Lv.1〜6 / 上振れ Lv.7";
            case "COMMON" -> "主帯 Lv.1〜9 / 上振れ Lv.10";
            case "UNCOMMON" -> "主帯 Lv.12〜30 / 上振れ Lv.31〜45";
            case "RARE" -> "主帯 Lv.28〜58 / 上振れ Lv.59〜95";
            case "EPIC" -> "主帯 Lv.70〜150 / 上振れ Lv.151〜280";
            case "ULTIMATE" -> "主帯 Lv.200〜420 / 上振れ Lv.421〜700";
            case "LEGENDARY" -> "主帯 Lv.500〜1000 / 上振れ Lv.1001〜1550";
            case "GODLIKE" -> "主帯 Lv.1000〜1550 / 上振れ Lv.1551〜1900";
            case "MORIMORI" -> "主帯 Lv.1500〜1850 / 上振れ Lv.1851〜2048";
            case "GOKUJO" -> "実物景品リターン抽選（単発開封専用・天井対象外）";
            default -> "エンチャント景品抽選";
        };
    }

    /**
     * B-279 B-8 (EC94): band hint generated from the live server config ({@code bandHints} /
     * {@code enchantMaxLevel} tail) when the server sent one; falls back to the fixed legacy
     * wording of {@link #rarityBandHintJa(String)} on old servers (empty tail) and for rarities
     * the server did not describe with a real band (e.g. GOKUJO).
     */
    public String rarityBandHintJaFromConfig(String rarity) {
        if (rarity == null || bandHints.isEmpty()) {
            return rarityBandHintJa(rarity);
        }
        for (BandHint hint : bandHints) {
            if (hint.rarity().equalsIgnoreCase(rarity.trim())) {
                // B-279 C-07: a one-sided collapsed band (main or upside clamped to 0 by the
                // server config) must not render as e.g. "主帯 Lv.0"; fall back to legacy.
                if (hint.mainMax() <= 0 || hint.upsideMax() <= 0) {
                    return rarityBandHintJa(rarity);
                }
                int upsideMax = hint.upsideMax();
                if (enchantMaxLevel > 0 && upsideMax > enchantMaxLevel) {
                    upsideMax = enchantMaxLevel;
                }
                return "主帯 " + bandRangeJa(hint.mainMin(), hint.mainMax())
                        + " / 上振れ " + bandRangeJa(hint.upsideMin(), upsideMax);
            }
        }
        return rarityBandHintJa(rarity);
    }

    private static String bandRangeJa(int min, int max) {
        int safeMax = Math.max(min, max);
        return safeMax <= min ? "Lv." + min : "Lv." + min + "〜" + safeMax;
    }

    private static String safeStr(String value, int maxChars) {
        if (value == null) {
            return "";
        }
        return value.length() > maxChars ? value.substring(0, maxChars) : value;
    }

    private static <T> List<T> copyCapped(List<T> items, int max) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        return List.copyOf(items.size() > max ? items.subList(0, max) : items);
    }

    private static List<String> copyCappedStrings(List<String> items, int maxItems, int maxChars) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        int count = Math.min(maxItems, items.size());
        List<String> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(safeStr(items.get(i), maxChars));
        }
        return List.copyOf(out);
    }
}

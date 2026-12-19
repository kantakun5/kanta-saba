package dev.fugu.gacha;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Bidirectional binary framing + UTF-8 JSON codec for Fugu Gacha Reborn Companion UI:
 * <ul>
 *   <li>S2C {@code fugu:gacha_s2c} (4B magic {@code FGC1} + 1B version 1 + UTF-8 JSON)
 *   <li>C2S {@code fugu:gacha_c2s} (4B magic {@code FGK1} + 1B version 1 + UTF-8 JSON)
 * </ul>
 */
public final class GachaWireCodec {
    public static final String S2C_CHANNEL = "fugu:gacha_s2c";
    public static final String C2S_CHANNEL = "fugu:gacha_c2s";
    public static final int MAGIC_S2C = 0x46474331; // FGC1
    public static final int MAGIC_C2S = 0x46474B31; // FGK1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int MAX_S2C_BYTES = 262_144;
    public static final int MAX_C2S_BYTES = 4_096;

    public static final int MAX_TICKETS = 16;
    public static final int MAX_REEL_STRIP = 16;
    public static final int MAX_OUTCOMES = 16;
    public static final int MAX_BATCH_COUNT = 10;
    public static final int MAX_RARITY_CHARS = 32;
    public static final int MAX_TEXT_CHARS = 256;
    public static final int MAX_DROP_PITIES = 5;
    // B-279 tail caps: history is the newest 30 pulls; codex carries the 11 rarity rows + 4
    // gokujo rows (64 leaves headroom for S2 extensions); band hints carry the 11 rarities.
    public static final int MAX_HISTORY_ENTRIES = 30;
    public static final int MAX_CODEX_ENTRIES = 64;
    public static final int MAX_BAND_HINTS = 16;
    public static final int MAX_CLIENT_CAPS_CHARS = 128;
    public static final int MAX_REQUEST_ID_CHARS = 64;

    /** Capability token a new client always sends in {@code clientCaps} (design contract 6). */
    public static final String CLIENT_CAP_REROLL_V1 = "companion_reroll_v1";

    /** All 15 C2S action types (12 table rows; the four REROLL_* types counted individually). */
    public static final Set<String> VALID_ACTION_TYPES =
            Set.of(
                    "OPEN",
                    "SELECT_RARITY",
                    "PULL_COIN",
                    "OPEN_TICKET",
                    "OPEN_MULTI",
                    "BUY_TICKET",
                    "CONFIRM_SESSION",
                    "CLAIM",
                    "RESUME",
                    "CLASSIC",
                    "CLOSE",
                    "REROLL_ITEM",
                    "REROLL_ENCHANT",
                    "REROLL_LEVEL",
                    "REROLL_FULL");

    private GachaWireCodec() {}

    public record TicketStock(String rarity, String labelJa, int count, int colorRgb) {
        public TicketStock {
            rarity = safeStr(rarity, MAX_RARITY_CHARS);
            labelJa = safeStr(labelJa, 64);
            count = Math.max(0, count);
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

    /** One B-279 history row (newest 30 pulls; {@code source} is COIN/TICKET/MULTI/FREE/REROLL/GOKUJO...). */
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
     * One B-279 codex row. Rarity rows set rarity/labelJa/band/ownedCount and leave {@code
     * gokujoPrizeId=""}/{@code won=false}; gokujo rows set {@code rarity="GOKUJO"}, {@code
     * labelJa}=prize label, {@code gokujoPrizeId} and {@code won} (band/ownedCount are 0). The
     * distinct-owned total is the sum of rarity {@code ownedCount} plus won gokujo rows.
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

    /** One B-279 band hint: the server-configured enchant level band of one rarity. */
    public record BandHint(String rarity, int mainMin, int mainMax, int upsideMin, int upsideMax) {
        public BandHint {
            rarity = safeStr(rarity, MAX_RARITY_CHARS);
            mainMin = Math.max(0, mainMin);
            mainMax = Math.max(0, mainMax);
            upsideMin = Math.max(0, upsideMin);
            upsideMax = Math.max(0, upsideMax);
        }
    }

    /** One drop-pity path row in the B-248 S2C tail (source is a {@link GachaDropPitySource}). */
    public record DropPity(String source, int missStreak, int threshold) {
        public DropPity {
            source = source == null ? "" : source.trim().toUpperCase(Locale.ROOT);
            missStreak = Math.max(0, missStreak);
            threshold = Math.max(0, threshold);
        }
    }

    /**
     * S2C snapshot. The first 28 components are the legacy v1 core (kept byte-compatible); the
     * next components are the B-248 contract-6 tail, the final six before the last component are
     * the B-279 tail, and {@code selectionEchoRequestId} (Fix-5) is the last component, all with
     * old-server defaults ({@code false}/{@code []}/{@code 0}/{@code ""}/{@code -1}, plus
     * {@code balanceOk=true} and {@code enchantMaxLevel=0} meaning absent). Use the legacy 28-arg,
     * B-248 39-arg, or B-279 45-arg constructor to keep existing call sites compiling, and
     * {@code with*} copy helpers to set tail fields.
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
            lastAckStatus = safeStr(lastAckStatus, 64);
            activeSessionId = safeStr(activeSessionId, 128);
            selectionEchoRequestId = safeStr(selectionEchoRequestId, MAX_REQUEST_ID_CHARS);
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

        /** B-279 45-component constructor: {@code selectionEchoRequestId} defaults to {@code ""}. */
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
                    activeSessionVersion, rerollFullCostMinor,
                    historyPresent, history, codex, balanceOk, enchantMaxLevel, bandHints, "");
        }

        public GachaSnapshot withUpsidePityInclusive(boolean value) {
            return copyWith(value, dropPitiesPresent, dropPityEnabled, dropPities, connectionEpoch,
                    screenGen, lastAckRequestId, lastAckStatus, activeSessionId, activeSessionVersion,
                    rerollFullCostMinor, historyPresent, history, codex, balanceOk, enchantMaxLevel,
                    bandHints, selectionEchoRequestId);
        }

        public GachaSnapshot withDropPities(
                boolean present, boolean enabled, List<DropPity> values) {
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

        /** Fix-5 tail: echo of the last confirmed SELECT_RARITY requestId ({@code ""} = none). */
        public GachaSnapshot withSelectionEcho(String value) {
            return copyWith(upsidePityInclusive, dropPitiesPresent, dropPityEnabled, dropPities,
                    connectionEpoch, screenGen, lastAckRequestId, lastAckStatus, activeSessionId,
                    activeSessionVersion, rerollFullCostMinor, historyPresent, history, codex,
                    balanceOk, enchantMaxLevel, bandHints, value);
        }

        /** B-279 tail in one copy (S2 Bridge snapshot assembly). */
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

        private GachaSnapshot copyWith(
                boolean upside, boolean present, boolean enabled, List<DropPity> pits, long epoch,
                long gen, String ackId, String ackStatus, String sessionId, long sessionVersion,
                long fullCost, boolean histPresent, List<HistoryEntry> hist, List<CodexEntry> codexValues,
                boolean balOk, int maxLevel, List<BandHint> hints, String selectionEcho) {
            return new GachaSnapshot(
                    open, seq, eventId, balanceMinor, scale, pullCostMinor, ticketCostMinor, pityCount,
                    pityThreshold, dailyBought, dailyCap, pendingCount, hasResumeSession, inFlight,
                    tickets, selectedRarity, animPhase, showcaseTier, fakeoutUpgrade, pityTriggered,
                    freeSpinTriggered, reelStripMaterials, outcomes, canReroll, rerollItemCostMinor,
                    rerollEnchantCostMinor, rerollLevelCostMinor, notice, upside, present, enabled,
                    pits, epoch, gen, ackId, ackStatus, sessionId, sessionVersion, fullCost,
                    histPresent, hist, codexValues, balOk, maxLevel, hints, selectionEcho);
        }

        /** Sentinel consistency required by contract 6: empty id iff version -1. */
        public boolean hasConsistentActiveSessionSentinel() {
            return activeSessionId == null
                    ? activeSessionVersion == -1L
                    : activeSessionId.isEmpty() == (activeSessionVersion == -1L);
        }
    }

    /**
     * C2S action. The first three components are the legacy core; the trailing components are the
     * B-248 contract-6 tail always sent by new clients ({@code clientCaps} included on every
     * packet) and defaulted on the legacy path.
     */
    public record GachaAction(
            String type,
            String rarity,
            int count,
            String clientCaps,
            long screenGen,
            String requestId,
            String expectedSessionId,
            long expectedSessionVersion,
            long expectedCostMinor) {
        public GachaAction {
            type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
            rarity = rarity == null ? "" : rarity.trim().toUpperCase(Locale.ROOT);
            clientCaps = safeStr(clientCaps, MAX_CLIENT_CAPS_CHARS);
            requestId = safeStr(requestId, MAX_REQUEST_ID_CHARS);
            expectedSessionId = safeStr(expectedSessionId, 128);
        }

        /** Legacy 3-component constructor with old-client tail defaults. */
        public GachaAction(String type, String rarity, int count) {
            this(type, rarity, count, "", 0L, "", "", -1L, -1L);
        }

        public boolean isNewClient() {
            return GachaWireCodec.hasClientCap(clientCaps, CLIENT_CAP_REROLL_V1);
        }

        public boolean hasClientCap(String cap) {
            return GachaWireCodec.hasClientCap(clientCaps, cap);
        }

        public boolean isValid() {
            if (!VALID_ACTION_TYPES.contains(type)) {
                return false;
            }
            if (rarity.length() > MAX_RARITY_CHARS) {
                return false;
            }
            if (count < 0 || count > 64) {
                return false;
            }
            if (!requestId.isEmpty() && !isValidRequestId(requestId)) {
                return false;
            }
            if (!expectedSessionId.isEmpty() && expectedSessionVersion < 0L) {
                return false;
            }
            return switch (type) {
                case "SELECT_RARITY" -> !rarity.isEmpty();
                case "OPEN_MULTI" -> count <= MAX_BATCH_COUNT;
                case "BUY_TICKET" -> count == 0 || count <= GachaPullService.TICKET_SHOP_DAILY_CAP;
                case "CONFIRM_SESSION" ->
                        !expectedSessionId.isEmpty() && expectedSessionVersion >= 0L;
                default -> true;
            };
        }
    }

    public static boolean hasClientCap(String clientCaps, String cap) {
        if (clientCaps == null || clientCaps.isBlank() || cap == null || cap.isBlank()) {
            return false;
        }
        for (String token : clientCaps.split("[,;\\s]+")) {
            if (token.equalsIgnoreCase(cap.trim())) {
                return true;
            }
        }
        return false;
    }

    public static boolean isValidRequestId(String requestId) {
        return requestId != null && requestId.matches("[A-Za-z0-9_-]{8,64}");
    }

    /**
     * Normalized-JSON request fingerprint (design contract 4.4): rarity upper-cased ({@code
     * PULL_COIN} empty -&gt; {@code COMMON}), counts normalized ({@code OPEN_MULTI <=0 -> 10},
     * {@code BUY_TICKET <=0 -> 1}), compact JSON hashed with SHA-256.
     */
    public static String requestFingerprint(
            String action, String rarity, int count, String sessionId, long sessionVersion,
            long totalCostMinor) {
        String type = action == null ? "" : action.trim().toUpperCase(Locale.ROOT);
        String normRarity = rarity == null ? "" : rarity.trim().toUpperCase(Locale.ROOT);
        if (type.equals("PULL_COIN") && normRarity.isEmpty()) {
            normRarity = "COMMON";
        }
        int normCount = count;
        if (type.equals("OPEN_MULTI") && normCount <= 0) {
            normCount = 10;
        } else if (type.equals("BUY_TICKET") && normCount <= 0) {
            normCount = 1;
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append("{\"a\":");
        appendJsonString(sb, type);
        sb.append(",\"r\":");
        appendJsonString(sb, normRarity);
        sb.append(",\"c\":").append(normCount);
        sb.append(",\"sid\":");
        appendJsonString(sb, sessionId == null ? "" : sessionId);
        sb.append(",\"sv\":").append(sessionVersion);
        sb.append(",\"cost\":").append(totalCostMinor);
        sb.append('}');
        return sha256Hex(sb.toString());
    }

    public static String requestFingerprint(GachaAction action) {
        Objects.requireNonNull(action, "action");
        return requestFingerprint(
                action.type(), action.rarity(), action.count(), action.expectedSessionId(),
                action.expectedSessionVersion(), action.expectedCostMinor());
    }

    static String sha256Hex(String text) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of()
                    .formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static byte[] encodeSnapshotS2C(GachaSnapshot s) {
        Objects.requireNonNull(s, "snapshot");
        StringBuilder sb = new StringBuilder(1024);
        sb.append('{');
        appendField(sb, "open", s.open(), true);
        appendField(sb, "seq", s.seq(), false);
        appendField(sb, "eventId", s.eventId(), false);
        appendField(sb, "balanceMinor", s.balanceMinor(), false);
        appendField(sb, "scale", s.scale(), false);
        appendField(sb, "pullCostMinor", s.pullCostMinor(), false);
        appendField(sb, "ticketCostMinor", s.ticketCostMinor(), false);
        appendField(sb, "pityCount", s.pityCount(), false);
        appendField(sb, "pityThreshold", s.pityThreshold(), false);
        appendField(sb, "dailyBought", s.dailyBought(), false);
        appendField(sb, "dailyCap", s.dailyCap(), false);
        appendField(sb, "pendingCount", s.pendingCount(), false);
        appendField(sb, "hasResumeSession", s.hasResumeSession(), false);
        appendField(sb, "inFlight", s.inFlight(), false);

        sb.append(",\"tickets\":[");
        for (int i = 0; i < s.tickets().size(); i++) {
            if (i > 0) sb.append(',');
            TicketStock t = s.tickets().get(i);
            sb.append('{');
            appendField(sb, "rarity", t.rarity(), true);
            appendField(sb, "labelJa", t.labelJa(), false);
            appendField(sb, "count", t.count(), false);
            appendField(sb, "colorRgb", t.colorRgb(), false);
            sb.append('}');
        }
        sb.append(']');

        appendField(sb, "selectedRarity", s.selectedRarity(), false);
        appendField(sb, "animPhase", s.animPhase(), false);
        appendField(sb, "showcaseTier", s.showcaseTier(), false);
        appendField(sb, "fakeoutUpgrade", s.fakeoutUpgrade(), false);
        appendField(sb, "pityTriggered", s.pityTriggered(), false);
        appendField(sb, "freeSpinTriggered", s.freeSpinTriggered(), false);
        appendStringArray(sb, "reelStripMaterials", s.reelStripMaterials());

        sb.append(",\"outcomes\":[");
        for (int i = 0; i < s.outcomes().size(); i++) {
            if (i > 0) sb.append(',');
            PullOutcome o = s.outcomes().get(i);
            sb.append('{');
            appendField(sb, "material", o.material(), true);
            appendField(sb, "itemNameJa", o.itemNameJa(), false);
            appendField(sb, "enchantNameJa", o.enchantNameJa(), false);
            appendField(sb, "enchantLevel", o.enchantLevel(), false);
            appendField(sb, "tier", o.tier(), false);
            appendField(sb, "ticketRarity", o.ticketRarity(), false);
            appendField(sb, "pity", o.pity(), false);
            appendField(sb, "freeSpin", o.freeSpin(), false);
            appendField(sb, "gokujoWin", o.gokujoWin(), false);
            appendField(sb, "gokujoPrizeName", o.gokujoPrizeName(), false);
            sb.append('}');
        }
        sb.append(']');

        appendField(sb, "canReroll", s.canReroll(), false);
        appendField(sb, "rerollItemCostMinor", s.rerollItemCostMinor(), false);
        appendField(sb, "rerollEnchantCostMinor", s.rerollEnchantCostMinor(), false);
        appendField(sb, "rerollLevelCostMinor", s.rerollLevelCostMinor(), false);
        appendField(sb, "notice", s.notice(), false);
        // B-248 v1 tail (old clients ignore unknown keys).
        appendField(sb, "upsidePityInclusive", s.upsidePityInclusive(), false);
        appendField(sb, "dropPitiesPresent", s.dropPitiesPresent(), false);
        appendField(sb, "dropPityEnabled", s.dropPityEnabled(), false);
        sb.append(",\"dropPities\":[");
        for (int i = 0; i < s.dropPities().size(); i++) {
            if (i > 0) sb.append(',');
            DropPity p = s.dropPities().get(i);
            sb.append('{');
            appendField(sb, "source", p.source(), true);
            appendField(sb, "missStreak", p.missStreak(), false);
            appendField(sb, "threshold", p.threshold(), false);
            sb.append('}');
        }
        sb.append(']');
        appendField(sb, "connectionEpoch", s.connectionEpoch(), false);
        appendField(sb, "screenGen", s.screenGen(), false);
        appendField(sb, "lastAckRequestId", s.lastAckRequestId(), false);
        appendField(sb, "lastAckStatus", s.lastAckStatus(), false);
        appendField(sb, "activeSessionId", s.activeSessionId(), false);
        appendField(sb, "activeSessionVersion", s.activeSessionVersion(), false);
        appendField(sb, "rerollFullCostMinor", s.rerollFullCostMinor(), false);
        // B-279 v1 tail (old clients ignore unknown keys; new clients default absent keys).
        appendField(sb, "historyPresent", s.historyPresent(), false);
        sb.append(",\"history\":[");
        for (int i = 0; i < s.history().size(); i++) {
            if (i > 0) sb.append(',');
            HistoryEntry h = s.history().get(i);
            sb.append('{');
            appendField(sb, "rarity", h.rarity(), true);
            appendField(sb, "itemNameJa", h.itemNameJa(), false);
            appendField(sb, "enchantNameJa", h.enchantNameJa(), false);
            appendField(sb, "enchantLevel", h.enchantLevel(), false);
            appendField(sb, "tier", h.tier(), false);
            appendField(sb, "source", h.source(), false);
            appendField(sb, "createdMs", h.createdMs(), false);
            appendField(sb, "upside", h.upside(), false);
            appendField(sb, "pity", h.pity(), false);
            appendField(sb, "freeSpin", h.freeSpin(), false);
            appendField(sb, "gokujoPrizeName", h.gokujoPrizeName(), false);
            sb.append('}');
        }
        sb.append(']');
        sb.append(",\"codex\":[");
        for (int i = 0; i < s.codex().size(); i++) {
            if (i > 0) sb.append(',');
            CodexEntry c = s.codex().get(i);
            sb.append('{');
            appendField(sb, "rarity", c.rarity(), true);
            appendField(sb, "labelJa", c.labelJa(), false);
            appendField(sb, "mainMin", c.mainMin(), false);
            appendField(sb, "mainMax", c.mainMax(), false);
            appendField(sb, "upsideMin", c.upsideMin(), false);
            appendField(sb, "upsideMax", c.upsideMax(), false);
            appendField(sb, "ownedCount", c.ownedCount(), false);
            appendField(sb, "gokujoPrizeId", c.gokujoPrizeId(), false);
            appendField(sb, "won", c.won(), false);
            sb.append('}');
        }
        sb.append(']');
        appendField(sb, "balanceOk", s.balanceOk(), false);
        appendField(sb, "enchantMaxLevel", s.enchantMaxLevel(), false);
        sb.append(",\"bandHints\":[");
        for (int i = 0; i < s.bandHints().size(); i++) {
            if (i > 0) sb.append(',');
            BandHint b = s.bandHints().get(i);
            sb.append('{');
            appendField(sb, "rarity", b.rarity(), true);
            appendField(sb, "mainMin", b.mainMin(), false);
            appendField(sb, "mainMax", b.mainMax(), false);
            appendField(sb, "upsideMin", b.upsideMin(), false);
            appendField(sb, "upsideMax", b.upsideMax(), false);
            sb.append('}');
        }
        sb.append(']');
        // Fix-5 tail (old clients ignore this key; new clients default absent to "").
        appendField(sb, "selectionEchoRequestId", s.selectionEchoRequestId(), false);
        sb.append('}');
        return frame(MAGIC_S2C, sb.toString(), MAX_S2C_BYTES, "gacha_s2c");
    }

    /** Required-core presence + range validation mirroring the client acceptance rules (contract 6). */
    private static void requireCore(Map<?, ?> map) {
        String[] required = {
            "open", "seq", "scale", "pullCostMinor", "ticketCostMinor", "pityThreshold",
            "canReroll", "rerollItemCostMinor", "rerollEnchantCostMinor", "rerollLevelCostMinor"
        };
        for (String key : required) {
            if (map.get(key) == null) {
                throw new IllegalArgumentException("missing required core field: " + key);
            }
        }
        Object schema = map.get("schemaVersion");
        if (schema != null && asLong(schema, -1L) != 1L) {
            throw new IllegalArgumentException("schemaVersion must be 1: " + schema);
        }
        if (asLong(map.get("seq"), -1L) < 0L) {
            throw new IllegalArgumentException("seq out of range");
        }
        if (asInt(map.get("scale"), -1) < 0) {
            throw new IllegalArgumentException("scale out of range");
        }
        if (asLong(map.get("pullCostMinor"), -1L) < 0L
                || asLong(map.get("ticketCostMinor"), -1L) < 0L) {
            throw new IllegalArgumentException("cost out of range");
        }
        if (asInt(map.get("pityThreshold"), 0) < 1) {
            throw new IllegalArgumentException("pityThreshold out of range");
        }
        if (asLong(map.get("rerollItemCostMinor"), -2L) < -1L
                || asLong(map.get("rerollEnchantCostMinor"), -2L) < -1L
                || asLong(map.get("rerollLevelCostMinor"), -2L) < -1L) {
            throw new IllegalArgumentException("reroll cost out of range");
        }
        if (asLong(map.get("connectionEpoch"), 0L) < 0L
                || asLong(map.get("screenGen"), 0L) < 0L) {
            throw new IllegalArgumentException("connection/screen generation out of range");
        }
    }

    public static GachaSnapshot decodeSnapshotS2C(byte[] payload) {
        Map<?, ?> map = parseFrameObject(payload, MAGIC_S2C, MAX_S2C_BYTES, "gacha_s2c");
        requireCore(map);
        List<TicketStock> tickets = parseTickets(map.get("tickets"));
        List<String> reelStrip = parseStringList(map.get("reelStripMaterials"), MAX_REEL_STRIP, 64);
        List<PullOutcome> outcomes = parseOutcomes(map.get("outcomes"));
        GachaSnapshot snapshot =
                new GachaSnapshot(
                asBoolean(map.get("open"), false),
                asLong(map.get("seq"), 0L),
                asLong(map.get("eventId"), 0L),
                asLong(map.get("balanceMinor"), 0L),
                asInt(map.get("scale"), 2),
                asLong(map.get("pullCostMinor"), 0L),
                asLong(map.get("ticketCostMinor"), 0L),
                asInt(map.get("pityCount"), 0),
                asInt(map.get("pityThreshold"), GachaLevelBands.DEFAULT_PITY_THRESHOLD),
                asInt(map.get("dailyBought"), 0),
                asInt(map.get("dailyCap"), GachaPullService.TICKET_SHOP_DAILY_CAP),
                asInt(map.get("pendingCount"), 0),
                asBoolean(map.get("hasResumeSession"), false),
                asBoolean(map.get("inFlight"), false),
                tickets,
                asString(map.get("selectedRarity")),
                asString(map.get("animPhase")),
                asString(map.get("showcaseTier")),
                asBoolean(map.get("fakeoutUpgrade"), false),
                asBoolean(map.get("pityTriggered"), false),
                asBoolean(map.get("freeSpinTriggered"), false),
                reelStrip,
                outcomes,
                asBoolean(map.get("canReroll"), false),
                asLong(map.get("rerollItemCostMinor"), 0L),
                asLong(map.get("rerollEnchantCostMinor"), 0L),
                asLong(map.get("rerollLevelCostMinor"), 0L),
                asString(map.get("notice")),
                asBoolean(map.get("upsidePityInclusive"), false),
                asBoolean(map.get("dropPitiesPresent"), false),
                asBoolean(map.get("dropPityEnabled"), false),
                parseDropPities(map.get("dropPities")),
                asLong(map.get("connectionEpoch"), 0L),
                asLong(map.get("screenGen"), 0L),
                asString(map.get("lastAckRequestId")),
                asString(map.get("lastAckStatus")),
                asString(map.get("activeSessionId")),
                asLong(map.get("activeSessionVersion"), -1L),
                rerollFullCostOrThrow(map.get("rerollFullCostMinor")),
                asBoolean(map.get("historyPresent"), false),
                parseHistory(map.get("history")),
                parseCodex(map.get("codex")),
                asBoolean(map.get("balanceOk"), true),
                enchantMaxLevelOrThrow(map.get("enchantMaxLevel")),
                parseBandHints(map.get("bandHints")),
                asString(map.get("selectionEchoRequestId")));
        if (!snapshot.hasConsistentActiveSessionSentinel()) {
            throw new IllegalArgumentException("activeSessionId/activeSessionVersion sentinel mismatch");
        }
        return snapshot;
    }

    private static long rerollFullCostOrThrow(Object raw) {
        long value = asLong(raw, -1L);
        if (value < -1L) {
            throw new IllegalArgumentException("rerollFullCostMinor out of range: " + value);
        }
        return value;
    }

    /** B-279: absent on old servers (0 = unknown); a present negative value is discarded. */
    private static int enchantMaxLevelOrThrow(Object raw) {
        int value = asInt(raw, 0);
        if (value < 0) {
            throw new IllegalArgumentException("enchantMaxLevel out of range: " + value);
        }
        return value;
    }

    private static List<HistoryEntry> parseHistory(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("history must be array");
        }
        if (list.size() > MAX_HISTORY_ENTRIES) {
            throw new IllegalArgumentException("history exceeds max " + MAX_HISTORY_ENTRIES);
        }
        List<HistoryEntry> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("history entry must be object");
            }
            out.add(
                    new HistoryEntry(
                            asString(m.get("rarity")),
                            asString(m.get("itemNameJa")),
                            asString(m.get("enchantNameJa")),
                            asInt(m.get("enchantLevel"), 0),
                            asString(m.get("tier")),
                            asString(m.get("source")),
                            asLong(m.get("createdMs"), 0L),
                            asBoolean(m.get("upside"), false),
                            asBoolean(m.get("pity"), false),
                            asBoolean(m.get("freeSpin"), false),
                            asString(m.get("gokujoPrizeName"))));
        }
        return List.copyOf(out);
    }

    private static List<CodexEntry> parseCodex(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("codex must be array");
        }
        if (list.size() > MAX_CODEX_ENTRIES) {
            throw new IllegalArgumentException("codex exceeds max " + MAX_CODEX_ENTRIES);
        }
        List<CodexEntry> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("codex entry must be object");
            }
            out.add(
                    new CodexEntry(
                            asString(m.get("rarity")),
                            asString(m.get("labelJa")),
                            asInt(m.get("mainMin"), 0),
                            asInt(m.get("mainMax"), 0),
                            asInt(m.get("upsideMin"), 0),
                            asInt(m.get("upsideMax"), 0),
                            asInt(m.get("ownedCount"), 0),
                            asString(m.get("gokujoPrizeId")),
                            asBoolean(m.get("won"), false)));
        }
        return List.copyOf(out);
    }

    private static List<BandHint> parseBandHints(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("bandHints must be array");
        }
        if (list.size() > MAX_BAND_HINTS) {
            throw new IllegalArgumentException("bandHints exceeds max " + MAX_BAND_HINTS);
        }
        List<BandHint> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("bandHint entry must be object");
            }
            out.add(
                    new BandHint(
                            asString(m.get("rarity")),
                            asInt(m.get("mainMin"), 0),
                            asInt(m.get("mainMax"), 0),
                            asInt(m.get("upsideMin"), 0),
                            asInt(m.get("upsideMax"), 0)));
        }
        return List.copyOf(out);
    }

    private static List<DropPity> parseDropPities(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("dropPities must be array");
        }
        if (list.size() > MAX_DROP_PITIES) {
            throw new IllegalArgumentException("dropPities exceeds max " + MAX_DROP_PITIES);
        }
        List<DropPity> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("dropPity entry must be object");
            }
            String source = asString(m.get("source")).toUpperCase(Locale.ROOT);
            if (!source.isEmpty() && !GachaDropPitySource.isValidId(source)) {
                throw new IllegalArgumentException("unknown dropPity source: " + source);
            }
            out.add(
                    new DropPity(
                            source,
                            asInt(m.get("missStreak"), 0),
                            asInt(m.get("threshold"), 0)));
        }
        return List.copyOf(out);
    }

    public static byte[] encodeActionC2S(GachaAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid gacha_c2s action: " + action);
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append('{');
        appendField(sb, "type", action.type(), true);
        appendField(sb, "rarity", action.rarity(), false);
        appendField(sb, "count", action.count(), false);
        // B-248 v1 tail: new clients always send clientCaps; old servers ignore unknown keys.
        appendField(sb, "clientCaps", action.clientCaps(), false);
        appendField(sb, "screenGen", action.screenGen(), false);
        appendField(sb, "requestId", action.requestId(), false);
        appendField(sb, "expectedSessionId", action.expectedSessionId(), false);
        appendField(sb, "expectedSessionVersion", action.expectedSessionVersion(), false);
        appendField(sb, "expectedCostMinor", action.expectedCostMinor(), false);
        sb.append('}');
        return frame(MAGIC_C2S, sb.toString(), MAX_C2S_BYTES, "gacha_c2s");
    }

    public static GachaAction decodeActionC2S(byte[] payload) {
        Map<?, ?> map = parseFrameObject(payload, MAGIC_C2S, MAX_C2S_BYTES, "gacha_c2s");
        GachaAction action =
                new GachaAction(
                        asString(map.get("type")),
                        asString(map.get("rarity")),
                        asInt(map.get("count"), 0),
                        asString(map.get("clientCaps")),
                        asLong(map.get("screenGen"), 0L),
                        asString(map.get("requestId")),
                        asString(map.get("expectedSessionId")),
                        asLong(map.get("expectedSessionVersion"), -1L),
                        asLong(map.get("expectedCostMinor"), -1L));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid gacha_c2s action: " + action);
        }
        return action;
    }

    private static byte[] frame(int magic, String json, int maxBytes, String label) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + utf8.length > maxBytes) {
            throw new IllegalArgumentException(
                    label + " payload exceeds " + maxBytes + " bytes: " + (HEADER_BYTES + utf8.length));
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + utf8.length);
        buf.putInt(magic);
        buf.put((byte) PROTOCOL_VERSION);
        buf.put(utf8);
        return buf.array();
    }

    private static Map<?, ?> parseFrameObject(byte[] payload, int expectedMagic, int maxBytes, String label) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > maxBytes) {
            throw new IllegalArgumentException(
                    label + " length out of range: " + (payload == null ? -1 : payload.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != expectedMagic) {
            throw new IllegalArgumentException(
                    "unexpected " + label + " magic: 0x" + Integer.toHexString(magic));
        }
        int version = Byte.toUnsignedInt(buf.get());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported " + label + " version: " + version);
        }
        String json = decodeUtf8Strict(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException(label + " root JSON must be an object");
        }
        return map;
    }

    private static List<TicketStock> parseTickets(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("tickets must be array");
        }
        if (list.size() > MAX_TICKETS) {
            throw new IllegalArgumentException("tickets exceeds max " + MAX_TICKETS);
        }
        List<TicketStock> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("ticket entry must be object");
            }
            out.add(
                    new TicketStock(
                            asString(m.get("rarity")),
                            asString(m.get("labelJa")),
                            asInt(m.get("count"), 0),
                            asInt(m.get("colorRgb"), 0xFFFFFF)));
        }
        return List.copyOf(out);
    }

    private static List<PullOutcome> parseOutcomes(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("outcomes must be array");
        }
        if (list.size() > MAX_OUTCOMES) {
            throw new IllegalArgumentException("outcomes exceeds max " + MAX_OUTCOMES);
        }
        List<PullOutcome> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("outcome entry must be object");
            }
            out.add(
                    new PullOutcome(
                            asString(m.get("material")),
                            asString(m.get("itemNameJa")),
                            asString(m.get("enchantNameJa")),
                            asInt(m.get("enchantLevel"), 0),
                            asString(m.get("tier")),
                            asString(m.get("ticketRarity")),
                            asBoolean(m.get("pity"), false),
                            asBoolean(m.get("freeSpin"), false),
                            asBoolean(m.get("gokujoWin"), false),
                            asString(m.get("gokujoPrizeName"))));
        }
        return List.copyOf(out);
    }

    private static List<String> parseStringList(Object raw, int maxItems, int maxChars) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("expected string array");
        }
        if (list.size() > maxItems) {
            throw new IllegalArgumentException("string array exceeds max " + maxItems);
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            out.add(safeStr(asString(elem), maxChars));
        }
        return List.copyOf(out);
    }

    private static String decodeUtf8Strict(byte[] bytes, int offset, int length) {
        try {
            CharBuffer decoded =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes, offset, length));
            return decoded.toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid UTF-8 payload", ex);
        }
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

    private static String asString(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof String s) {
            return s;
        }
        throw new IllegalArgumentException("expected string, got: " + value);
    }

    private static boolean asBoolean(Object value, boolean fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        throw new IllegalArgumentException("expected boolean, got: " + value);
    }

    private static int asInt(Object value, int fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Long l) {
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("integer out of range: " + l);
            }
            return l.intValue();
        }
        if (value instanceof Integer i) {
            return i;
        }
        throw new IllegalArgumentException("expected integer, got: " + value);
    }

    private static long asLong(Object value, long fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Long l) {
            return l;
        }
        if (value instanceof Integer i) {
            return i.longValue();
        }
        throw new IllegalArgumentException("expected long, got: " + value);
    }

    private static void appendStringArray(StringBuilder sb, String key, List<String> items) {
        sb.append(',');
        appendJsonString(sb, key);
        sb.append(":[");
        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) sb.append(',');
                appendJsonString(sb, items.get(i));
            }
        }
        sb.append(']');
    }

    private static void appendField(StringBuilder sb, String key, String value, boolean first) {
        appendKey(sb, key, first);
        appendJsonString(sb, value);
    }

    private static void appendField(StringBuilder sb, String key, int value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendField(StringBuilder sb, String key, long value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendField(StringBuilder sb, String key, boolean value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendKey(StringBuilder sb, String key, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':');
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        String s = value == null ? "" : value;
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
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

    private static final class JsonParser {
        private static final int MAX_DEPTH = 16;
        private final String src;
        private int pos;

        JsonParser(String src) {
            this.src = src;
        }

        Object parseRoot() {
            skipWhitespace();
            Object val = parseValue(0);
            skipWhitespace();
            if (pos != src.length()) {
                throw new IllegalArgumentException("unexpected trailing JSON content at " + pos);
            }
            return val;
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            skipWhitespace();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("unexpected JSON char '" + c + "' at " + pos);
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            pos++;
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw new IllegalArgumentException("expected string key at " + pos);
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue(depth);
                map.put(key, value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek('}')) {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("expected ',' or '}' at " + pos);
            }
        }

        private List<Object> parseArray(int depth) {
            pos++;
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek(']')) {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("expected ',' or ']' at " + pos);
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("unterminated escape sequence");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("incomplete \\u escape at " + pos);
                            }
                            String hex = src.substring(pos, pos + 4);
                            pos += 4;
                            for (int h = 0; h < 4; h++) {
                                char hc = hex.charAt(h);
                                boolean isHex =
                                        (hc >= '0' && hc <= '9')
                                                || (hc >= 'a' && hc <= 'f')
                                                || (hc >= 'A' && hc <= 'F');
                                if (!isHex) {
                                    throw new IllegalArgumentException("invalid \\u escape: " + hex);
                                }
                            }
                            out.append((char) Integer.parseInt(hex, 16));
                        }
                        default -> throw new IllegalArgumentException("invalid JSON escape: \\" + esc);
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control character in JSON string");
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) pos++;
            if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("invalid number at " + start);
            }
            if (src.charAt(pos) == '0') {
                pos++;
            } else {
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid fraction at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid exponent at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            String raw = src.substring(start, pos);
            try {
                if (isFloat) {
                    return Double.parseDouble(raw);
                }
                return Long.parseLong(raw);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("invalid number: " + raw, ex);
            }
        }

        private Object parseLiteral(String expected, Object result) {
            if (!src.startsWith(expected, pos)) {
                throw new IllegalArgumentException("unexpected token at " + pos);
            }
            pos += expected.length();
            return result;
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char ch) {
            return pos < src.length() && src.charAt(pos) == ch;
        }

        private void expect(char ch) {
            if (pos >= src.length() || src.charAt(pos) != ch) {
                throw new IllegalArgumentException("expected '" + ch + "' at " + pos);
            }
            pos++;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}

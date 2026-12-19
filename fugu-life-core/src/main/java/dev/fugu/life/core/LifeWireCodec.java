package dev.fugu.life.core;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Single binary codec for the four Life channels (spec 3.6.1-3.6.4).
 * Big-Endian everywhere, 6-byte header (magic, wireVersion=1, msgType),
 * strict UTF-8 strings, strict bool, exact end-of-frame consumption.
 */
public final class LifeWireCodec {
    public static final int WIRE_VERSION = 1;
    public static final int HEADER_BYTES = 6;

    public static final String REJECT_BAD_MAGIC = "REJECT_BAD_MAGIC";
    public static final String REJECT_UNSUPPORTED_VERSION = "REJECT_UNSUPPORTED_VERSION";
    public static final String REJECT_UNKNOWN_MSG_TYPE = "REJECT_UNKNOWN_MSG_TYPE";
    public static final String REJECT_UNEXPECTED_QUOTE_FOR_FREE_SWITCH = "REJECT_UNEXPECTED_QUOTE_FOR_FREE_SWITCH";
    public static final String REJECT_DUPLICATE_JOB_IN_FIELD = "REJECT_DUPLICATE_JOB_IN_FIELD";
    public static final String REJECT_OUT_OF_RANGE_JOB = "REJECT_OUT_OF_RANGE_JOB";
    public static final String REJECT_TRAILING_BYTES = "REJECT_TRAILING_BYTES";
    public static final String REJECT_INVALID_BOOL = "REJECT_INVALID_BOOL";
    public static final String REJECT_STRING_TOO_LONG = "REJECT_STRING_TOO_LONG";
    public static final String REJECT_INVALID_UTF8 = "REJECT_INVALID_UTF8";
    public static final String REJECT_FRAME_OR_COUNT_LIMIT = "REJECT_FRAME_OR_COUNT_LIMIT";
    public static final String REJECT_SECTION_OR_PAGE_INTEGRITY = "REJECT_SECTION_OR_PAGE_INTEGRITY";
    public static final String REJECT_CONSENT_WITHOUT_TARGET = "REJECT_CONSENT_WITHOUT_TARGET";
    public static final String REJECT_SELF_CONSENT_PROMPT = "REJECT_SELF_CONSENT_PROMPT";
    public static final String REJECT_SELF_CONSENT_STATUS = "REJECT_SELF_CONSENT_STATUS";

    private static final Pattern IDENTIFIER_PATTERN = Pattern.compile("^[A-Za-z0-9:._-]{1,64}$");
    private static final Pattern TEMPLATE_PATTERN = Pattern.compile("^[a-z0-9_.-]{1,64}$");
    private static final Pattern HASH64_PATTERN = Pattern.compile("^[0-9a-f]{64}$");

    private LifeWireCodec() {
    }

    public enum Channel {
        C2S(0x464C4B31, 8_192, "fugu:life_c2s"),
        S2C(0x464C4631, 65_536, "fugu:life_s2c"),
        HUD(0x464C4831, 4_096, "fugu:life_hud_s2c"),
        VFX(0x464C5631, 16_384, "fugu:life_vfx_s2c");

        private final int magic;
        private final int maxFrameBytes;
        private final String channelId;

        Channel(int magic, int maxFrameBytes, String channelId) {
            this.magic = magic;
            this.maxFrameBytes = maxFrameBytes;
            this.channelId = channelId;
        }

        public int magic() {
            return magic;
        }

        public int maxFrameBytes() {
            return maxFrameBytes;
        }

        public String channelId() {
            return channelId;
        }

        static Channel fromMagic(int magic) {
            for (Channel channel : values()) {
                if (channel.magic == magic) {
                    return channel;
                }
            }
            return null;
        }

        boolean isKnownMsgType(int msgType) {
            return switch (this) {
                case C2S -> msgType >= 0x01 && msgType <= 0x0B;
                case S2C -> msgType >= 0x01 && msgType <= 0x04;
                case HUD -> msgType >= 0x01 && msgType <= 0x03;
                case VFX -> msgType >= 0x01 && msgType <= 0x03;
            };
        }
    }

    public static final class WireFormatException extends IllegalArgumentException {
        private final String reasonCode;

        public WireFormatException(String reasonCode, String detail) {
            super(reasonCode + ": " + detail);
            this.reasonCode = reasonCode;
        }

        public String reasonCode() {
            return reasonCode;
        }
    }

    static WireFormatException fail(String reasonCode, String detail) {
        return new WireFormatException(reasonCode, detail);
    }

    public interface WireMessage {
        Channel channel();

        int msgType();

        long sessionGen();

        long worldTransitionGen();
    }

    // ---------- FLK1 (C2S) messages ----------

    public record SwitchMainJobs(long sessionGen, long worldTransitionGen, String requestId, long expectedVersion,
                                 long clientDeadlineEpochMs, int switchMode, String targetDayKey,
                                 List<Integer> jobIds, boolean hasQuote, String quoteId, long quotedMinor,
                                 long quoteExpiresAtMs) implements WireMessage {
        public SwitchMainJobs {
            jobIds = jobIds == null ? null : List.copyOf(jobIds);
        }

        public static SwitchMainJobs free(long sessionGen, long worldTransitionGen, String requestId,
                                          long expectedVersion, String targetDayKey, List<Integer> jobIds) {
            return new SwitchMainJobs(sessionGen, worldTransitionGen, requestId, expectedVersion, 0L,
                    0, targetDayKey, jobIds, false, null, 0L, 0L);
        }

        public static SwitchMainJobs paid(long sessionGen, long worldTransitionGen, String requestId,
                                          long expectedVersion, long clientDeadlineEpochMs, String targetDayKey,
                                          List<Integer> jobIds, String quoteId, long quotedMinor, long quoteExpiresAtMs) {
            return new SwitchMainJobs(sessionGen, worldTransitionGen, requestId, expectedVersion,
                    clientDeadlineEpochMs, 1, targetDayKey, jobIds, true, quoteId, quotedMinor, quoteExpiresAtMs);
        }

        @Override public Channel channel() { return Channel.C2S; }
        @Override public int msgType() { return 0x01; }
    }

    public record AssignSkill(long sessionGen, long worldTransitionGen, String requestId, long expectedVersion,
                              long clientDeadlineEpochMs, int jobId, int slot, int skillOrdinal) implements WireMessage {
        @Override public Channel channel() { return Channel.C2S; }
        @Override public int msgType() { return 0x02; }
    }

    public record CastSkill(long sessionGen, long worldTransitionGen, String requestId, long expectedVersion,
                            long clientDeadlineEpochMs, int jobId, int slot, int expectedSkillId,
                            long expectedSkillAssignVersion, boolean hasTargetPlayer, UUID targetPlayer,
                            boolean hasConsent, String consentId, long consentGen,
                            long expectedEffectBindingEpoch) implements WireMessage {
        @Override public Channel channel() { return Channel.C2S; }
        @Override public int msgType() { return 0x03; }
    }

    public record ConsentResponse(long sessionGen, long worldTransitionGen, String requestId, long expectedVersion,
                                  long clientDeadlineEpochMs, String consentId, long consentGen,
                                  long expectedEffectBindingEpoch, int decision) implements WireMessage {
        @Override public Channel channel() { return Channel.C2S; }
        @Override public int msgType() { return 0x04; }
    }

    public record QuestClaim(long sessionGen, long worldTransitionGen, String requestId, long expectedVersion,
                             long clientDeadlineEpochMs, String dayKey, int slot, int questDefVersion,
                             long targetVersion) implements WireMessage {
        @Override public Channel channel() { return Channel.C2S; }
        @Override public int msgType() { return 0x05; }
    }

    public record QuestReroll(long sessionGen, long worldTransitionGen, String requestId, long expectedVersion,
                              long clientDeadlineEpochMs, String dayKey, int slot, int questDefVersion,
                              long targetVersion, boolean confirmDiscardProgress) implements WireMessage {
        @Override public Channel channel() { return Channel.C2S; }
        @Override public int msgType() { return 0x06; }
    }

    public record QuestBonusQuery(long sessionGen, long worldTransitionGen, String requestId, long expectedVersion,
                                  long clientDeadlineEpochMs, String dayKey) implements WireMessage {
        @Override public Channel channel() { return Channel.C2S; }
        @Override public int msgType() { return 0x07; }
    }

    public record MilestoneClaim(long sessionGen, long worldTransitionGen, String requestId, long expectedVersion,
                                 long clientDeadlineEpochMs, int jobId, int milestoneLevel) implements WireMessage {
        @Override public Channel channel() { return Channel.C2S; }
        @Override public int msgType() { return 0x08; }
    }

    public record ToggleSetting(long sessionGen, long worldTransitionGen, String requestId, long expectedVersion,
                                long clientDeadlineEpochMs, int settingKey, int desiredValue) implements WireMessage {
        @Override public Channel channel() { return Channel.C2S; }
        @Override public int msgType() { return 0x09; }
    }

    public record SyncStateRequest(long sessionGen, long worldTransitionGen, String requestId, long expectedVersion,
                                   long clientDeadlineEpochMs, int syncScope) implements WireMessage {
        @Override public Channel channel() { return Channel.C2S; }
        @Override public int msgType() { return 0x0A; }
    }

    /** B-283 weekly-trial action: 0=DELIVER_BOSS_ITEM, 1=SELECT_JOB_XP, 2=CLAIM. */
    public record WeeklyTrialAction(long sessionGen, long worldTransitionGen, String requestId, long expectedVersion,
                                    long clientDeadlineEpochMs, int jobId, int action) implements WireMessage {
        @Override public Channel channel() { return Channel.C2S; }
        @Override public int msgType() { return 0x0B; }
    }

    // ---------- FLF1 (S2C) section payloads ----------

    public interface SectionPayload {
        int sectionKind();
    }

    public record ProfileHeader(String dayKey, boolean freeSwitchUsedToday, List<Integer> mainJobIds,
                                long dailyGrossMinor, long dailyTaxMinor, int taxTier,
                                boolean hasPendingSwitch) implements SectionPayload {
        public ProfileHeader {
            mainJobIds = mainJobIds == null ? null : List.copyOf(mainJobIds);
        }

        @Override public int sectionKind() { return 1; }
    }

    public record JobProgressRow(int jobId, int level, int rankTier, long xpInLevel, long xpToNext,
                                 long totalXp, boolean isMain, int slot1SkillOrd, int slot2SkillOrd,
                                 boolean slot2Unlocked, long skillAssignVersion) {
    }

    public record JobProgressList(List<JobProgressRow> rows) implements SectionPayload {
        public JobProgressList {
            rows = rows == null ? null : List.copyOf(rows);
        }

        @Override public int sectionKind() { return 2; }
    }

    public record QuestRow(String dayKey, int slot, int tier, int jobId, String templateId, int questDefVersion,
                           long questSlotVersion, int progress, int goal, long rewardMinor, long rewardXp,
                           int questStatus) {
    }

    public record QuestList(boolean dailyRerollUsed, int rerolledSlot, List<QuestRow> rows) implements SectionPayload {
        public QuestList {
            rows = rows == null ? null : List.copyOf(rows);
        }

        @Override public int sectionKind() { return 3; }
    }

    public record QuestBonusStatus(String dayKey, int targetJobId, long bonusMinor, int bonusXp,
                                   int bonusStatus) implements SectionPayload {
        @Override public int sectionKind() { return 4; }
    }

    public record MilestoneRow(int jobId, int milestoneLevel, long rewardMinor, int milestoneStatus) {
    }

    public record MilestoneList(List<MilestoneRow> rows) implements SectionPayload {
        public MilestoneList {
            rows = rows == null ? null : List.copyOf(rows);
        }

        @Override public int sectionKind() { return 5; }
    }

    public record SettingsAndFlags(boolean hudEnabled, int wandPreviewMode, boolean autoConsentDeny,
                                   int pinnedQuestSlot, long featureFlagsMask) implements SectionPayload {
        @Override public int sectionKind() { return 6; }
    }

    public record MasteryRow(int jobId, long masteryXp, int masteryRank, int proofCount) {
    }

    public record MasteryList(List<MasteryRow> rows) implements SectionPayload {
        public MasteryList {
            rows = rows == null ? null : List.copyOf(rows);
        }

        @Override public int sectionKind() { return 7; }
    }

    public record WeeklyTrialRow(int jobId, int choice, int status, int progressXp, boolean eligible) {
    }

    public record WeeklyTrialList(String weekKey, List<WeeklyTrialRow> rows) implements SectionPayload {
        public WeeklyTrialList {
            rows = rows == null ? null : List.copyOf(rows);
        }

        @Override public int sectionKind() { return 8; }
    }

    public record CodexRow(int jobId, int slotMask) {
    }

    public record CodexList(List<CodexRow> rows) implements SectionPayload {
        public CodexList {
            rows = rows == null ? null : List.copyOf(rows);
        }

        @Override public int sectionKind() { return 9; }
    }

    public record SectionEntry(int sectionKind, SectionPayload payload) {
    }

    public record StatePage(long sessionGen, long worldTransitionGen, long stateVersion, int pageIndex,
                            int pageCount, List<SectionEntry> entries) implements WireMessage {
        public StatePage {
            entries = entries == null ? null : List.copyOf(entries);
        }

        @Override public Channel channel() { return Channel.S2C; }
        @Override public int msgType() { return 0x01; }
    }

    public record ActionResult(long sessionGen, long worldTransitionGen, String requestId, int outcome,
                               String reasonCode, long latestVersion, boolean hasMessage, String message) implements WireMessage {
        @Override public Channel channel() { return Channel.S2C; }
        @Override public int msgType() { return 0x02; }
    }

    public record ConsentPrompt(long sessionGen, long worldTransitionGen, long casterSessionGen,
                                long casterWorldTransitionGen, String consentId, long consentGen,
                                long effectBindingEpoch, UUID casterUuid, UUID beneficiaryUuid, int jobId,
                                int slot, int resolvedSkillId, long skillAssignVersion, int targetKind,
                                String targetRef, String membershipSnapshotHash, long expiresAtMs) implements WireMessage {
        @Override public Channel channel() { return Channel.S2C; }
        @Override public int msgType() { return 0x03; }
    }

    public record ConsentStatus(long sessionGen, long worldTransitionGen, String consentId, long consentGen,
                                long effectBindingEpoch, UUID casterUuid, UUID beneficiaryUuid, int jobId,
                                int slot, int resolvedSkillId, long skillAssignVersion, int consentState,
                                long expiresAtMs, long effectExpiresAtMs) implements WireMessage {
        @Override public Channel channel() { return Channel.S2C; }
        @Override public int msgType() { return 0x04; }
    }

    // ---------- FLH1 (HUD) ----------

    public record MainJobEntry(int jobId, int level, long xpInLevel, long xpToNext) {
    }

    public record CooldownEntry(int jobId, int slot, int remainingMs, int totalMs) {
    }

    public record PinnedQuest(int slot, int progress, int goal, int questStatus) {
    }

    public record FloatEntry(int floatKind, int jobId, long amountMinorOrXp) {
    }

    public record HudSnapshot(long sessionGen, long worldTransitionGen, long seq, List<MainJobEntry> mains,
                              List<CooldownEntry> cooldowns, boolean hasPinnedQuest, PinnedQuest pinnedQuest,
                              List<FloatEntry> floats) implements WireMessage {
        public HudSnapshot {
            mains = mains == null ? null : List.copyOf(mains);
            cooldowns = cooldowns == null ? null : List.copyOf(cooldowns);
            floats = floats == null ? null : List.copyOf(floats);
        }

        @Override public Channel channel() { return Channel.HUD; }
        @Override public int msgType() { return 0x01; }
    }

    public record HudDelta(long sessionGen, long worldTransitionGen, long baseSeq, long seq, int deltaMask,
                           List<MainJobEntry> mains, List<CooldownEntry> cooldownOps, Boolean hasPinnedQuest,
                           PinnedQuest pinnedQuest, List<FloatEntry> floats) implements WireMessage {
        public HudDelta {
            mains = mains == null ? null : List.copyOf(mains);
            cooldownOps = cooldownOps == null ? null : List.copyOf(cooldownOps);
            floats = floats == null ? null : List.copyOf(floats);
        }

        @Override public Channel channel() { return Channel.HUD; }
        @Override public int msgType() { return 0x02; }
    }

    public record HudClear(long sessionGen, long worldTransitionGen, long seq, int clearReason) implements WireMessage {
        @Override public Channel channel() { return Channel.HUD; }
        @Override public int msgType() { return 0x03; }
    }

    // ---------- FLV1 (VFX) ----------

    public record SonarPoint(int x, int y, int z, int sonarTier) {
    }

    public record SonarPoints(long sessionGen, long worldTransitionGen, long vfxSeq, UUID worldId, int ttlMs,
                              List<SonarPoint> points) implements WireMessage {
        public SonarPoints {
            points = points == null ? null : List.copyOf(points);
        }

        @Override public Channel channel() { return Channel.VFX; }
        @Override public int msgType() { return 0x01; }
    }

    public record WandCell(int x, int y, int z, int wandCellStatus) {
    }

    public record WandGhost(long sessionGen, long worldTransitionGen, long vfxSeq, UUID worldId, int ttlMs,
                            int wandMode, List<WandCell> cells) implements WireMessage {
        public WandGhost {
            cells = cells == null ? null : List.copyOf(cells);
        }

        @Override public Channel channel() { return Channel.VFX; }
        @Override public int msgType() { return 0x02; }
    }

    public record VfxClear(long sessionGen, long worldTransitionGen, long vfxSeq, int vfxClearKind) implements WireMessage {
        @Override public Channel channel() { return Channel.VFX; }
        @Override public int msgType() { return 0x03; }
    }

    // ---------- Reader / Writer ----------

    private static final class Reader {
        private final byte[] data;
        private int pos;

        Reader(byte[] data) {
            this.data = data;
        }

        int remaining() {
            return data.length - pos;
        }

        private void need(int count) {
            if (count < 0 || remaining() < count) {
                throw fail("REJECT_TRUNCATED_FRAME", "need " + count + " bytes, have " + remaining());
            }
        }

        int readU8() {
            need(1);
            return data[pos++] & 0xFF;
        }

        int readI8() {
            need(1);
            return data[pos++];
        }

        int readU16() {
            need(2);
            int v = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
            pos += 2;
            return v;
        }

        int readI32() {
            need(4);
            int v = ((data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
                    | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
            pos += 4;
            return v;
        }

        long readU32() {
            return readI32() & 0xFFFF_FFFFL;
        }

        long readI64() {
            need(8);
            long v = 0L;
            for (int i = 0; i < 8; i++) {
                v = (v << 8) | (data[pos++] & 0xFFL);
            }
            return v;
        }

        boolean readBool() {
            int v = readU8();
            if (v == 0) {
                return false;
            }
            if (v == 1) {
                return true;
            }
            throw fail(REJECT_INVALID_BOOL, "bool byte " + v);
        }

        UUID readUuid() {
            long msb = readI64();
            long lsb = readI64();
            return new UUID(msb, lsb);
        }

        String readString(int maxBytes) {
            int len = readU16();
            if (len > maxBytes) {
                throw fail(REJECT_STRING_TOO_LONG, "length " + len + " > " + maxBytes);
            }
            if (len > remaining()) {
                throw fail("REJECT_TRUNCATED_FRAME", "string length " + len + " > remaining " + remaining());
            }
            byte[] bytes = new byte[len];
            System.arraycopy(data, pos, bytes, 0, len);
            pos += len;
            for (byte b : bytes) {
                if (b == 0) {
                    throw fail(REJECT_INVALID_UTF8, "NUL byte in string");
                }
            }
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            try {
                return decoder.decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException e) {
                throw fail(REJECT_INVALID_UTF8, "malformed UTF-8");
            }
        }

        int readU8Count(int maxCount, int minElemBytes) {
            int count = readU8();
            checkCount(count, maxCount, minElemBytes);
            return count;
        }

        int readU16Count(int maxCount, int minElemBytes) {
            int count = readU16();
            checkCount(count, maxCount, minElemBytes);
            return count;
        }

        private void checkCount(int count, int maxCount, int minElemBytes) {
            if (count > maxCount) {
                throw fail(REJECT_FRAME_OR_COUNT_LIMIT, "count " + count + " > " + maxCount);
            }
            if ((long) count * (long) minElemBytes > (long) remaining()) {
                throw fail(REJECT_FRAME_OR_COUNT_LIMIT,
                        "count " + count + " x minElem " + minElemBytes + " exceeds remaining " + remaining());
            }
        }

        byte[] readBytesExact(int count) {
            need(count);
            byte[] bytes = new byte[count];
            System.arraycopy(data, pos, bytes, 0, count);
            pos += count;
            return bytes;
        }
    }

    private static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        void bytes(byte[] bytes) {
            out.writeBytes(bytes);
        }

        void u8(int value) {
            if (value < 0 || value > 0xFF) {
                throw fail(REJECT_FRAME_OR_COUNT_LIMIT, "u8 out of range: " + value);
            }
            out.write(value);
        }

        void i8(int value) {
            if (value < -128 || value > 127) {
                throw fail(REJECT_FRAME_OR_COUNT_LIMIT, "i8 out of range: " + value);
            }
            out.write(value & 0xFF);
        }

        void bool(boolean value) {
            u8(value ? 1 : 0);
        }

        void u16(int value) {
            if (value < 0 || value > 0xFFFF) {
                throw fail(REJECT_FRAME_OR_COUNT_LIMIT, "u16 out of range: " + value);
            }
            out.write((value >>> 8) & 0xFF);
            out.write(value & 0xFF);
        }

        void i32(int value) {
            out.write((value >>> 24) & 0xFF);
            out.write((value >>> 16) & 0xFF);
            out.write((value >>> 8) & 0xFF);
            out.write(value & 0xFF);
        }

        void u32(long value) {
            if (value < 0L || value > 0xFFFF_FFFFL) {
                throw fail(REJECT_FRAME_OR_COUNT_LIMIT, "u32 out of range: " + value);
            }
            i32((int) value);
        }

        void i64(long value) {
            for (int shift = 56; shift >= 0; shift -= 8) {
                out.write((int) ((value >>> shift) & 0xFF));
            }
        }

        void uuid(UUID id) {
            i64(id.getMostSignificantBits());
            i64(id.getLeastSignificantBits());
        }

        void string(String value, int maxBytes) {
            byte[] bytes = encodeUtf8Strict(value, maxBytes);
            u16(bytes.length);
            bytes(bytes);
        }

        byte[] toByteArray() {
            return out.toByteArray();
        }
    }

    private static byte[] encodeUtf8Strict(String value, int maxBytes) {
        if (value == null) {
            throw fail(REJECT_INVALID_UTF8, "null string");
        }
        if (value.indexOf('\0') >= 0) {
            throw fail(REJECT_INVALID_UTF8, "NUL in string");
        }
        CharsetEncoder encoder = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        byte[] bytes;
        try {
            ByteBuffer encoded = encoder.encode(CharBuffer.wrap(value));
            bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
        } catch (CharacterCodingException e) {
            throw fail(REJECT_INVALID_UTF8, "malformed UTF-8 string");
        }
        if (bytes.length > maxBytes) {
            throw fail(REJECT_STRING_TOO_LONG, "length " + bytes.length + " > " + maxBytes);
        }
        return bytes;
    }

    private static int utf8Length(String value) {
        return encodeUtf8Strict(value, Integer.MAX_VALUE).length;
    }

    // ---------- Validation helpers ----------

    private static void require(boolean condition, String code, String detail) {
        if (!condition) {
            throw fail(code, detail);
        }
    }

    private static void checkGeneration(long sessionGen, long worldTransitionGen) {
        require(sessionGen >= 1L, "REJECT_INVALID_GENERATION", "sessionGen " + sessionGen);
        require(worldTransitionGen >= 1L, "REJECT_INVALID_GENERATION", "worldTransitionGen " + worldTransitionGen);
    }

    private static void checkIdentifier(String value, String field) {
        require(value != null && IDENTIFIER_PATTERN.matcher(value).matches(),
                "REJECT_INVALID_IDENTIFIER", field + ": " + value);
    }

    private static void checkDayKey(String dayKey) {
        require(LifePayoutCalculator.isValidDayKey(dayKey), "REJECT_INVALID_DAY_KEY", "dayKey " + dayKey);
    }

    private static void checkWeekKey(String weekKey) {
        require(LifePayoutCalculator.isValidWeekKey(weekKey), "REJECT_INVALID_WEEK_KEY", "weekKey " + weekKey);
    }

    /**
     * The {@code requestId} of a client-to-server message (or an S2C
     * {@link ActionResult}); {@code null} for messages that carry none.
     */
    public static String requestIdOf(WireMessage message) {
        if (message instanceof SwitchMainJobs m) {
            return m.requestId();
        }
        if (message instanceof AssignSkill m) {
            return m.requestId();
        }
        if (message instanceof CastSkill m) {
            return m.requestId();
        }
        if (message instanceof ConsentResponse m) {
            return m.requestId();
        }
        if (message instanceof QuestClaim m) {
            return m.requestId();
        }
        if (message instanceof QuestReroll m) {
            return m.requestId();
        }
        if (message instanceof QuestBonusQuery m) {
            return m.requestId();
        }
        if (message instanceof MilestoneClaim m) {
            return m.requestId();
        }
        if (message instanceof ToggleSetting m) {
            return m.requestId();
        }
        if (message instanceof SyncStateRequest m) {
            return m.requestId();
        }
        if (message instanceof WeeklyTrialAction m) {
            return m.requestId();
        }
        if (message instanceof ActionResult m) {
            return m.requestId();
        }
        return null;
    }

    private static void checkJob(int jobId) {
        require(jobId >= 0 && jobId <= 6, REJECT_OUT_OF_RANGE_JOB, "jobId " + jobId);
    }

    private static void checkXpToNext(int level, long xpInLevel, long xpToNext) {
        require(xpInLevel >= 0L && xpToNext >= 0L, "REJECT_NEGATIVE_VALUE", "xp values");
        if (level == 100) {
            require(xpInLevel == 0L && xpToNext == 0L, REJECT_SECTION_OR_PAGE_INTEGRITY,
                    "Lv100 requires xpInLevel==0 && xpToNext==0");
        } else {
            require(xpToNext > 0L && xpInLevel < xpToNext, REJECT_SECTION_OR_PAGE_INTEGRITY,
                    "xpInLevel < xpToNext required below Lv100");
        }
    }

    private static void checkAscendingJobs(List<Integer> jobIds) {
        for (int i = 0; i < jobIds.size(); i++) {
            checkJob(jobIds.get(i));
            if (i > 0) {
                int prev = jobIds.get(i - 1);
                int curr = jobIds.get(i);
                if (curr == prev) {
                    throw fail(REJECT_DUPLICATE_JOB_IN_FIELD, "duplicate job " + curr);
                }
                require(curr > prev, REJECT_SECTION_OR_PAGE_INTEGRITY, "jobIds must be ascending");
            }
        }
    }

    private static void checkSection7Rows(List<MasteryRow> rows) {
        require(rows != null && rows.size() == 7, REJECT_FRAME_OR_COUNT_LIMIT, "masteryCount");
        int prevJob = -1;
        for (MasteryRow row : rows) {
            require(row != null, REJECT_SECTION_OR_PAGE_INTEGRITY, "mastery row null");
            checkJob(row.jobId());
            require(row.jobId() == prevJob + 1, REJECT_SECTION_OR_PAGE_INTEGRITY,
                    "mastery rows must be ascending 0..6");
            prevJob = row.jobId();
            require(row.masteryXp() >= 0L && row.masteryXp() <= LifeMasteryCatalog.MAX_XP,
                    "REJECT_OUT_OF_RANGE", "masteryXp");
            require(row.masteryRank() >= 0 && row.masteryRank() <= LifeMasteryCatalog.MAX_RANK,
                    "REJECT_OUT_OF_RANGE", "masteryRank");
            require(LifeMasteryCatalog.rankForXp(row.masteryXp()) == row.masteryRank(),
                    REJECT_SECTION_OR_PAGE_INTEGRITY, "rank must equal rankForXp(xp)");
            require(row.proofCount() >= 0 && row.proofCount() <= LifeMasteryCatalog.MAX_PROOF_COUNT,
                    "REJECT_OUT_OF_RANGE", "proofCount");
        }
    }

    private static void checkSection8Rows(List<WeeklyTrialRow> rows) {
        require(rows != null && rows.size() <= LifeMasteryCatalog.MAX_WEEKLY_TRIALS,
                REJECT_FRAME_OR_COUNT_LIMIT, "trialCount");
        int prevJob = -1;
        Set<Integer> seen = new HashSet<>();
        for (WeeklyTrialRow row : rows) {
            require(row != null, REJECT_SECTION_OR_PAGE_INTEGRITY, "trial row null");
            checkJob(row.jobId());
            require(seen.add(row.jobId()), REJECT_SECTION_OR_PAGE_INTEGRITY, "duplicate trial job");
            require(row.jobId() > prevJob, REJECT_SECTION_OR_PAGE_INTEGRITY,
                    "trial rows must be ascending");
            prevJob = row.jobId();
            require(row.choice() >= 0 && row.choice() <= 2, "REJECT_OUT_OF_RANGE", "trial choice");
            require(row.status() >= 0 && row.status() <= 2, "REJECT_OUT_OF_RANGE", "trial status");
            require(row.progressXp() >= 0 && row.progressXp() <= LifeMasteryCatalog.WEEKLY_TRIAL_XP_GOAL,
                    "REJECT_OUT_OF_RANGE", "trial progressXp");
            switch (row.choice()) {
                case 0 -> require(row.status() == 0 && row.progressXp() == 0,
                        REJECT_SECTION_OR_PAGE_INTEGRITY, "NONE trial must be ACTIVE with 0 progress");
                case 1 -> require(row.status() >= 1 && row.progressXp() == 0,
                        REJECT_SECTION_OR_PAGE_INTEGRITY, "BOSS_ITEM trial must be COMPLETED/CLAIMED with 0 progress");
                case 2 -> {
                    if (row.status() == 0) {
                        require(row.progressXp() < LifeMasteryCatalog.WEEKLY_TRIAL_XP_GOAL,
                                REJECT_SECTION_OR_PAGE_INTEGRITY, "ACTIVE JOB_XP trial progress below goal");
                    } else {
                        require(row.progressXp() == LifeMasteryCatalog.WEEKLY_TRIAL_XP_GOAL,
                                REJECT_SECTION_OR_PAGE_INTEGRITY, "COMPLETED/CLAIMED JOB_XP trial progress at goal");
                    }
                }
                default -> { /* choice range already checked above */ }
            }
        }
    }

    private static void checkSection9Rows(List<CodexRow> rows) {
        require(rows != null && rows.size() == 7, REJECT_FRAME_OR_COUNT_LIMIT, "codexCount");
        int prevJob = -1;
        for (CodexRow row : rows) {
            require(row != null, REJECT_SECTION_OR_PAGE_INTEGRITY, "codex row null");
            checkJob(row.jobId());
            require(row.jobId() == prevJob + 1, REJECT_SECTION_OR_PAGE_INTEGRITY,
                    "codex rows must be ascending 0..6");
            prevJob = row.jobId();
            require(LifeMasteryCatalog.isValidCollectionSlotMask(row.slotMask()),
                    "REJECT_OUT_OF_RANGE", "codex slotMask");
        }
    }

    private static void checkFlkEnvelope(long sessionGen, long worldTransitionGen, String requestId,
                                         long expectedVersion, long clientDeadlineEpochMs) {
        checkGeneration(sessionGen, worldTransitionGen);
        checkIdentifier(requestId, "requestId");
        require(expectedVersion >= 0L, "REJECT_NEGATIVE_VALUE", "expectedVersion");
        require(clientDeadlineEpochMs >= 0L, "REJECT_NEGATIVE_VALUE", "clientDeadlineEpochMs");
    }

    private static void checkSkillFields(int jobId, int slot, int resolvedSkillId) {
        checkJob(jobId);
        require(slot >= 1 && slot <= 2, "REJECT_OUT_OF_RANGE", "skill slot " + slot);
        require(resolvedSkillId == jobId * 2 || resolvedSkillId == jobId * 2 + 1,
                "REJECT_SKILL_ID_MISMATCH", "resolvedSkillId " + resolvedSkillId + " for job " + jobId);
    }

    private static void checkMains(List<MainJobEntry> mains) {
        require(mains != null, REJECT_FRAME_OR_COUNT_LIMIT, "mains null");
        require(mains.size() <= 2, REJECT_FRAME_OR_COUNT_LIMIT, "mainCount " + mains.size());
        for (int i = 0; i < mains.size(); i++) {
            MainJobEntry main = mains.get(i);
            require(main != null, REJECT_FRAME_OR_COUNT_LIMIT, "main null");
            checkJob(main.jobId());
            require(main.level() >= 1 && main.level() <= 100, "REJECT_OUT_OF_RANGE", "main level");
            checkXpToNext(main.level(), main.xpInLevel(), main.xpToNext());
            if (i > 0) {
                int prev = mains.get(i - 1).jobId();
                if (main.jobId() == prev) {
                    throw fail(REJECT_DUPLICATE_JOB_IN_FIELD, "duplicate main job " + prev);
                }
                require(main.jobId() > prev, REJECT_SECTION_OR_PAGE_INTEGRITY, "mains ascending");
            }
        }
    }

    private static void checkSnapshotCooldowns(List<CooldownEntry> cooldowns) {
        require(cooldowns != null, REJECT_FRAME_OR_COUNT_LIMIT, "cooldowns null");
        require(cooldowns.size() <= 14, REJECT_FRAME_OR_COUNT_LIMIT, "cdCount " + cooldowns.size());
        Set<Long> seen = new HashSet<>();
        for (CooldownEntry cd : cooldowns) {
            require(cd != null, REJECT_FRAME_OR_COUNT_LIMIT, "cd null");
            checkJob(cd.jobId());
            require(cd.slot() >= 1 && cd.slot() <= 2, "REJECT_OUT_OF_RANGE", "cd slot");
            require(cd.totalMs() > 0 && cd.remainingMs() >= 0 && cd.remainingMs() <= cd.totalMs(),
                    "REJECT_OUT_OF_RANGE", "snapshot cd (0,0) and ranges rejected");
            long key = ((long) cd.jobId() << 32) | (cd.slot() & 0xFFFF_FFFFL);
            require(seen.add(key), "REJECT_DUPLICATE_COOLDOWN", "duplicate cd key");
        }
    }

    private static void checkDeltaCooldowns(List<CooldownEntry> cooldowns) {
        require(cooldowns != null, REJECT_FRAME_OR_COUNT_LIMIT, "cooldownOps null");
        require(cooldowns.size() >= 1 && cooldowns.size() <= 14, REJECT_FRAME_OR_COUNT_LIMIT,
                "cdOpCount " + cooldowns.size());
        Set<Long> seen = new HashSet<>();
        for (CooldownEntry cd : cooldowns) {
            require(cd != null, REJECT_FRAME_OR_COUNT_LIMIT, "cd null");
            checkJob(cd.jobId());
            require(cd.slot() >= 1 && cd.slot() <= 2, "REJECT_OUT_OF_RANGE", "cd slot");
            boolean deleteForm = cd.remainingMs() == 0 && cd.totalMs() == 0;
            boolean updateForm = cd.totalMs() > 0 && cd.remainingMs() >= 0 && cd.remainingMs() <= cd.totalMs();
            require(deleteForm || updateForm, "REJECT_OUT_OF_RANGE", "delta cd range");
            long key = ((long) cd.jobId() << 32) | (cd.slot() & 0xFFFF_FFFFL);
            require(seen.add(key), "REJECT_DUPLICATE_COOLDOWN", "duplicate cd key");
        }
    }

    private static void checkPinnedFields(PinnedQuest pinned) {
        require(pinned != null, "REJECT_OUT_OF_RANGE", "pinned null");
        require(pinned.slot() >= 0 && pinned.slot() <= 2, "REJECT_OUT_OF_RANGE", "pinned slot");
        require(pinned.progress() >= 0 && pinned.goal() >= 1 && pinned.progress() <= pinned.goal(),
                "REJECT_OUT_OF_RANGE", "pinned progress/goal");
        require(pinned.questStatus() >= 0 && pinned.questStatus() <= 5, "REJECT_OUT_OF_RANGE", "pinned status");
    }

    private static void checkFloats(List<FloatEntry> floats, boolean deltaForm) {
        require(floats != null, REJECT_FRAME_OR_COUNT_LIMIT, "floats null");
        if (deltaForm) {
            require(floats.size() >= 1 && floats.size() <= 8, REJECT_FRAME_OR_COUNT_LIMIT,
                    "floatCount " + floats.size());
        } else {
            require(floats.size() <= 8, REJECT_FRAME_OR_COUNT_LIMIT, "floatCount " + floats.size());
        }
        for (FloatEntry entry : floats) {
            require(entry != null, REJECT_FRAME_OR_COUNT_LIMIT, "float null");
            require(entry.floatKind() >= 1 && entry.floatKind() <= 3, "REJECT_OUT_OF_RANGE", "floatKind");
            checkJob(entry.jobId());
            require(entry.amountMinorOrXp() >= 0L, "REJECT_NEGATIVE_VALUE", "float amount");
        }
    }

    private static void validateSectionPayload(SectionEntry entry) {
        require(entry != null, REJECT_SECTION_OR_PAGE_INTEGRITY, "null entry");
        int kind = entry.sectionKind();
        SectionPayload payload = entry.payload();
        require(payload != null && payload.sectionKind() == kind, REJECT_SECTION_OR_PAGE_INTEGRITY,
                "section kind/payload mismatch " + kind);
        switch (kind) {
            case 1 -> {
                require(payload instanceof ProfileHeader, REJECT_SECTION_OR_PAGE_INTEGRITY, "sec1 type");
                ProfileHeader header = (ProfileHeader) payload;
                checkDayKey(header.dayKey());
                require(header.mainJobIds() != null && header.mainJobIds().size() <= 2,
                        REJECT_FRAME_OR_COUNT_LIMIT, "mainCount");
                checkAscendingJobs(header.mainJobIds());
                require(header.dailyGrossMinor() >= 0L && header.dailyTaxMinor() >= 0L,
                        "REJECT_NEGATIVE_VALUE", "daily amounts");
                require(header.taxTier() >= 0 && header.taxTier() <= 2, "REJECT_OUT_OF_RANGE", "taxTier");
            }
            case 2 -> {
                require(payload instanceof JobProgressList, REJECT_SECTION_OR_PAGE_INTEGRITY, "sec2 type");
                JobProgressList list = (JobProgressList) payload;
                require(list.rows() != null && list.rows().size() >= 1 && list.rows().size() <= 7,
                        REJECT_FRAME_OR_COUNT_LIMIT, "jobCount");
                Set<Integer> seen = new HashSet<>();
                for (JobProgressRow row : list.rows()) {
                    require(row != null, REJECT_SECTION_OR_PAGE_INTEGRITY, "job row null");
                    checkJob(row.jobId());
                    require(seen.add(row.jobId()), REJECT_SECTION_OR_PAGE_INTEGRITY, "duplicate job row");
                    require(row.level() >= 1 && row.level() <= 100, "REJECT_OUT_OF_RANGE", "job level");
                    require(row.rankTier() >= 1 && row.rankTier() <= 10, "REJECT_OUT_OF_RANGE", "rankTier");
                    checkXpToNext(row.level(), row.xpInLevel(), row.xpToNext());
                    require(row.totalXp() >= 0L, "REJECT_NEGATIVE_VALUE", "totalXp");
                    require(row.slot1SkillOrd() >= 0 && row.slot1SkillOrd() <= 1
                            && row.slot2SkillOrd() >= 0 && row.slot2SkillOrd() <= 1,
                            "REJECT_OUT_OF_RANGE", "skill ordinals");
                    require(row.slot2Unlocked() == (row.level() >= 25),
                            REJECT_SECTION_OR_PAGE_INTEGRITY, "slot2Unlocked must equal lv>=25");
                    if (!row.slot2Unlocked()) {
                        require(row.slot1SkillOrd() == 0 && row.slot2SkillOrd() == 0,
                                REJECT_SECTION_OR_PAGE_INTEGRITY, "locked slots must be ordinal 0");
                    } else {
                        require(row.slot1SkillOrd() != row.slot2SkillOrd(),
                                REJECT_SECTION_OR_PAGE_INTEGRITY, "unlocked slots must differ");
                    }
                    require(row.skillAssignVersion() >= 0L, "REJECT_NEGATIVE_VALUE", "skillAssignVersion");
                }
            }
            case 3 -> {
                require(payload instanceof QuestList, REJECT_SECTION_OR_PAGE_INTEGRITY, "sec3 type");
                QuestList list = (QuestList) payload;
                if (list.dailyRerollUsed()) {
                    require(list.rerolledSlot() >= 0 && list.rerolledSlot() <= 2,
                            REJECT_SECTION_OR_PAGE_INTEGRITY, "rerolledSlot with reroll used");
                } else {
                    require(list.rerolledSlot() == -1, REJECT_SECTION_OR_PAGE_INTEGRITY,
                            "rerolledSlot must be -1 when reroll unused");
                }
                require(list.rows() != null && list.rows().size() >= 1 && list.rows().size() <= 3,
                        REJECT_FRAME_OR_COUNT_LIMIT, "questCount");
                Set<Integer> seenSlots = new HashSet<>();
                for (QuestRow row : list.rows()) {
                    require(row != null, REJECT_SECTION_OR_PAGE_INTEGRITY, "quest row null");
                    checkDayKey(row.dayKey());
                    require(row.slot() >= 0 && row.slot() <= 2, "REJECT_OUT_OF_RANGE", "quest slot");
                    require(seenSlots.add(row.slot()), REJECT_SECTION_OR_PAGE_INTEGRITY, "duplicate quest slot");
                    require(row.tier() == row.slot(), REJECT_SECTION_OR_PAGE_INTEGRITY, "tier must equal slot");
                    checkJob(row.jobId());
                    require(row.templateId() != null && TEMPLATE_PATTERN.matcher(row.templateId()).matches(),
                            "REJECT_INVALID_IDENTIFIER", "templateId");
                    require(row.questDefVersion() >= 1, "REJECT_OUT_OF_RANGE", "questDefVersion");
                    require(row.questSlotVersion() >= 0L, "REJECT_NEGATIVE_VALUE", "questSlotVersion");
                    require(row.progress() >= 0 && row.goal() >= 1 && row.progress() <= row.goal(),
                            "REJECT_OUT_OF_RANGE", "quest progress/goal");
                    require(row.rewardMinor() >= 0L && row.rewardXp() >= 0L,
                            "REJECT_NEGATIVE_VALUE", "quest rewards");
                    require(row.questStatus() >= 0 && row.questStatus() <= 5,
                            "REJECT_OUT_OF_RANGE", "questStatus");
                }
            }
            case 4 -> {
                require(payload instanceof QuestBonusStatus, REJECT_SECTION_OR_PAGE_INTEGRITY, "sec4 type");
                QuestBonusStatus bonus = (QuestBonusStatus) payload;
                checkDayKey(bonus.dayKey());
                checkJob(bonus.targetJobId());
                require(bonus.bonusMinor() >= 0L && bonus.bonusXp() >= 0,
                        "REJECT_NEGATIVE_VALUE", "bonus amounts");
                require(bonus.bonusStatus() >= 0 && bonus.bonusStatus() <= 5,
                        "REJECT_OUT_OF_RANGE", "bonusStatus");
            }
            case 5 -> {
                require(payload instanceof MilestoneList, REJECT_SECTION_OR_PAGE_INTEGRITY, "sec5 type");
                MilestoneList list = (MilestoneList) payload;
                require(list.rows() != null && list.rows().size() <= 42,
                        REJECT_FRAME_OR_COUNT_LIMIT, "milestone itemCount");
                Set<Long> seen = new HashSet<>();
                for (MilestoneRow row : list.rows()) {
                    require(row != null, REJECT_SECTION_OR_PAGE_INTEGRITY, "milestone row null");
                    checkJob(row.jobId());
                    require(LifePayoutCalculator.isMilestoneLevel(row.milestoneLevel()),
                            "REJECT_OUT_OF_RANGE", "milestoneLevel " + row.milestoneLevel());
                    require(row.rewardMinor() > 0L, "REJECT_OUT_OF_RANGE", "milestone reward");
                    require(row.milestoneStatus() >= 0 && row.milestoneStatus() <= 5,
                            "REJECT_OUT_OF_RANGE", "milestoneStatus");
                    long key = ((long) row.jobId() << 32) | (row.milestoneLevel() & 0xFFFF_FFFFL);
                    require(seen.add(key), REJECT_SECTION_OR_PAGE_INTEGRITY, "duplicate milestone key");
                }
            }
            case 6 -> {
                require(payload instanceof SettingsAndFlags, REJECT_SECTION_OR_PAGE_INTEGRITY, "sec6 type");
                SettingsAndFlags settings = (SettingsAndFlags) payload;
                require(settings.wandPreviewMode() >= 0 && settings.wandPreviewMode() <= 2,
                        "REJECT_OUT_OF_RANGE", "wandPreviewMode");
                require(settings.pinnedQuestSlot() >= -1 && settings.pinnedQuestSlot() <= 2,
                        "REJECT_OUT_OF_RANGE", "pinnedQuestSlot");
                require(settings.featureFlagsMask() >= 0L && settings.featureFlagsMask() <= 0xFFFF_FFFFL,
                        "REJECT_OUT_OF_RANGE", "featureFlagsMask u32");
                require((settings.featureFlagsMask() & ~0xFL) == 0L,
                        REJECT_SECTION_OR_PAGE_INTEGRITY, "undefined feature flag bits must be 0");
            }
            case 7 -> {
                require(payload instanceof MasteryList, REJECT_SECTION_OR_PAGE_INTEGRITY, "sec7 type");
                MasteryList list = (MasteryList) payload;
                checkSection7Rows(list.rows());
            }
            case 8 -> {
                require(payload instanceof WeeklyTrialList, REJECT_SECTION_OR_PAGE_INTEGRITY, "sec8 type");
                WeeklyTrialList list = (WeeklyTrialList) payload;
                checkWeekKey(list.weekKey());
                checkSection8Rows(list.rows());
            }
            case 9 -> {
                require(payload instanceof CodexList, REJECT_SECTION_OR_PAGE_INTEGRITY, "sec9 type");
                CodexList list = (CodexList) payload;
                checkSection9Rows(list.rows());
            }
            default -> throw fail(REJECT_SECTION_OR_PAGE_INTEGRITY, "sectionKind " + kind);
        }
    }

    private static void validateMessage(WireMessage message) {
        Objects.requireNonNull(message, "message");
        if (message instanceof SwitchMainJobs m) {
            checkFlkEnvelope(m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            require(m.switchMode() == 0 || m.switchMode() == 1, "REJECT_OUT_OF_RANGE", "switchMode");
            checkDayKey(m.targetDayKey());
            require(m.jobIds() != null && m.jobIds().size() <= 2, REJECT_FRAME_OR_COUNT_LIMIT,
                    "jobCount " + (m.jobIds() == null ? -1 : m.jobIds().size()));
            Set<Integer> seen = new HashSet<>();
            for (Integer jobId : m.jobIds()) {
                require(jobId != null, REJECT_OUT_OF_RANGE_JOB, "null jobId");
                checkJob(jobId);
                require(seen.add(jobId), REJECT_DUPLICATE_JOB_IN_FIELD, "duplicate job " + jobId);
            }
            if (m.switchMode() == 0) {
                require(!m.hasQuote(), REJECT_UNEXPECTED_QUOTE_FOR_FREE_SWITCH,
                        "FREE_SWITCH must not carry a quote");
            } else {
                require(m.hasQuote(), "REJECT_MISSING_QUOTE_FOR_PAID_SWITCH", "PAID_SWITCH requires a quote");
                checkIdentifier(m.quoteId(), "quoteId");
                require(m.quotedMinor() > 0L, "REJECT_OUT_OF_RANGE", "quotedMinor");
                require(m.quoteExpiresAtMs() > 0L, "REJECT_OUT_OF_RANGE", "quoteExpiresAtMs");
            }
        } else if (message instanceof AssignSkill m) {
            checkFlkEnvelope(m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            checkJob(m.jobId());
            require(m.slot() >= 1 && m.slot() <= 2, "REJECT_OUT_OF_RANGE", "slot");
            require(m.skillOrdinal() == 0 || m.skillOrdinal() == 1, "REJECT_OUT_OF_RANGE", "skillOrdinal");
        } else if (message instanceof CastSkill m) {
            checkFlkEnvelope(m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            checkSkillFields(m.jobId(), m.slot(), m.expectedSkillId());
            require(m.expectedSkillAssignVersion() >= 0L, "REJECT_NEGATIVE_VALUE", "expectedSkillAssignVersion");
            require(!(!m.hasTargetPlayer() && m.hasConsent()), REJECT_CONSENT_WITHOUT_TARGET,
                    "consent without target player");
            if (m.hasTargetPlayer()) {
                require(m.targetPlayer() != null, "REJECT_OUT_OF_RANGE", "targetPlayer null");
            }
            if (m.hasConsent()) {
                checkIdentifier(m.consentId(), "consentId");
                require(m.consentGen() >= 1L, "REJECT_INVALID_GENERATION", "consentGen");
                require(m.expectedEffectBindingEpoch() >= 1L, "REJECT_INVALID_GENERATION",
                        "expectedEffectBindingEpoch");
            }
        } else if (message instanceof ConsentResponse m) {
            checkFlkEnvelope(m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            checkIdentifier(m.consentId(), "consentId");
            require(m.consentGen() >= 1L, "REJECT_INVALID_GENERATION", "consentGen");
            require(m.expectedEffectBindingEpoch() >= 1L, "REJECT_INVALID_GENERATION",
                    "expectedEffectBindingEpoch");
            require(m.decision() >= 1 && m.decision() <= 3, "REJECT_OUT_OF_RANGE", "decision");
        } else if (message instanceof QuestClaim m) {
            checkFlkEnvelope(m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            checkDayKey(m.dayKey());
            require(m.slot() >= 0 && m.slot() <= 2, "REJECT_OUT_OF_RANGE", "quest slot");
            require(m.questDefVersion() >= 1, "REJECT_OUT_OF_RANGE", "questDefVersion");
            require(m.targetVersion() >= 0L, "REJECT_NEGATIVE_VALUE", "targetVersion");
        } else if (message instanceof QuestReroll m) {
            checkFlkEnvelope(m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            checkDayKey(m.dayKey());
            require(m.slot() >= 0 && m.slot() <= 2, "REJECT_OUT_OF_RANGE", "quest slot");
            require(m.questDefVersion() >= 1, "REJECT_OUT_OF_RANGE", "questDefVersion");
            require(m.targetVersion() >= 0L, "REJECT_NEGATIVE_VALUE", "targetVersion");
            require(m.confirmDiscardProgress(), "REJECT_CONFIRM_DISCARD_REQUIRED",
                    "confirmDiscardProgress must be true");
        } else if (message instanceof QuestBonusQuery m) {
            checkFlkEnvelope(m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            checkDayKey(m.dayKey());
        } else if (message instanceof MilestoneClaim m) {
            checkFlkEnvelope(m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            checkJob(m.jobId());
            require(LifePayoutCalculator.isMilestoneLevel(m.milestoneLevel()),
                    "REJECT_OUT_OF_RANGE", "milestoneLevel");
        } else if (message instanceof ToggleSetting m) {
            checkFlkEnvelope(m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            require(m.settingKey() >= 1 && m.settingKey() <= 4, "REJECT_OUT_OF_RANGE", "settingKey");
            boolean ok = switch (m.settingKey()) {
                case 1, 3 -> m.desiredValue() >= 0 && m.desiredValue() <= 1;
                case 2 -> m.desiredValue() >= 0 && m.desiredValue() <= 2;
                case 4 -> m.desiredValue() >= -1 && m.desiredValue() <= 2;
                default -> false;
            };
            require(ok, "REJECT_OUT_OF_RANGE", "desiredValue for settingKey " + m.settingKey());
        } else if (message instanceof SyncStateRequest m) {
            checkFlkEnvelope(m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            require(m.syncScope() >= 1 && m.syncScope() <= 3, "REJECT_OUT_OF_RANGE", "syncScope");
        } else if (message instanceof WeeklyTrialAction m) {
            checkFlkEnvelope(m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            checkJob(m.jobId());
            require(m.action() >= 0 && m.action() <= 2, "REJECT_OUT_OF_RANGE", "trial action");
        } else if (message instanceof StatePage m) {
            checkGeneration(m.sessionGen(), m.worldTransitionGen());
            require(m.stateVersion() >= 0L, "REJECT_NEGATIVE_VALUE", "stateVersion");
            require(m.pageCount() >= 1 && m.pageCount() <= 32, REJECT_FRAME_OR_COUNT_LIMIT, "pageCount");
            require(m.pageIndex() >= 0 && m.pageIndex() < m.pageCount(), "REJECT_OUT_OF_RANGE", "pageIndex");
            require(m.entries() != null && m.entries().size() <= 32, REJECT_FRAME_OR_COUNT_LIMIT, "entryCount");
            for (SectionEntry entry : m.entries()) {
                validateSectionPayload(entry);
            }
        } else if (message instanceof ActionResult m) {
            checkGeneration(m.sessionGen(), m.worldTransitionGen());
            checkIdentifier(m.requestId(), "requestId");
            require(m.outcome() >= 1 && m.outcome() <= 3, "REJECT_OUT_OF_RANGE", "outcome");
            checkIdentifier(m.reasonCode(), "reasonCode");
            require(m.latestVersion() >= 0L, "REJECT_NEGATIVE_VALUE", "latestVersion");
            if (m.hasMessage()) {
                require(m.message() != null && utf8Length(m.message()) <= 256,
                        REJECT_STRING_TOO_LONG, "message");
            }
        } else if (message instanceof ConsentPrompt m) {
            checkGeneration(m.sessionGen(), m.worldTransitionGen());
            require(m.casterSessionGen() >= 1L && m.casterWorldTransitionGen() >= 1L,
                    "REJECT_INVALID_GENERATION", "caster generations");
            checkIdentifier(m.consentId(), "consentId");
            require(m.consentGen() >= 1L, "REJECT_INVALID_GENERATION", "consentGen");
            require(m.effectBindingEpoch() >= 1L, "REJECT_INVALID_GENERATION", "effectBindingEpoch");
            require(m.casterUuid() != null && m.beneficiaryUuid() != null,
                    "REJECT_OUT_OF_RANGE", "consent UUIDs");
            require(!m.casterUuid().equals(m.beneficiaryUuid()), REJECT_SELF_CONSENT_PROMPT,
                    "caster and beneficiary must differ");
            checkSkillFields(m.jobId(), m.slot(), m.resolvedSkillId());
            require(m.skillAssignVersion() >= 0L, "REJECT_NEGATIVE_VALUE", "skillAssignVersion");
            require(m.targetKind() == 1 || m.targetKind() == 2, "REJECT_OUT_OF_RANGE", "targetKind");
            require(m.targetRef() != null && utf8Length(m.targetRef()) >= 1
                    && utf8Length(m.targetRef()) <= 128, "REJECT_OUT_OF_RANGE", "targetRef");
            require(m.membershipSnapshotHash() != null
                    && HASH64_PATTERN.matcher(m.membershipSnapshotHash()).matches(),
                    "REJECT_INVALID_IDENTIFIER", "membershipSnapshotHash");
            require(m.expiresAtMs() > 0L, "REJECT_OUT_OF_RANGE", "expiresAtMs");
        } else if (message instanceof ConsentStatus m) {
            checkGeneration(m.sessionGen(), m.worldTransitionGen());
            checkIdentifier(m.consentId(), "consentId");
            require(m.consentGen() >= 1L, "REJECT_INVALID_GENERATION", "consentGen");
            require(m.effectBindingEpoch() >= 1L, "REJECT_INVALID_GENERATION", "effectBindingEpoch");
            require(m.casterUuid() != null && m.beneficiaryUuid() != null,
                    "REJECT_OUT_OF_RANGE", "consent UUIDs");
            require(!m.casterUuid().equals(m.beneficiaryUuid()), REJECT_SELF_CONSENT_STATUS,
                    "caster and beneficiary must differ");
            checkSkillFields(m.jobId(), m.slot(), m.resolvedSkillId());
            require(m.skillAssignVersion() >= 0L, "REJECT_NEGATIVE_VALUE", "skillAssignVersion");
            require(m.consentState() >= 1 && m.consentState() <= 9, "REJECT_OUT_OF_RANGE", "consentState");
            require(m.expiresAtMs() > 0L, "REJECT_OUT_OF_RANGE", "expiresAtMs");
            if (m.consentState() == 8) {
                require(m.effectExpiresAtMs() > 0L, "REJECT_OUT_OF_RANGE",
                        "ACTIVE_CONTINUOUS requires effectExpiresAtMs > 0");
            } else {
                require(m.effectExpiresAtMs() == 0L, "REJECT_OUT_OF_RANGE",
                        "non-continuous states require effectExpiresAtMs == 0");
            }
        } else if (message instanceof HudSnapshot m) {
            checkGeneration(m.sessionGen(), m.worldTransitionGen());
            require(m.seq() >= 1L, "REJECT_INVALID_GENERATION", "seq");
            checkMains(m.mains());
            checkSnapshotCooldowns(m.cooldowns());
            if (m.hasPinnedQuest()) {
                checkPinnedFields(m.pinnedQuest());
            }
            checkFloats(m.floats(), false);
        } else if (message instanceof HudDelta m) {
            checkGeneration(m.sessionGen(), m.worldTransitionGen());
            require(m.baseSeq() >= 1L && m.baseSeq() < Long.MAX_VALUE,
                    "REJECT_INVALID_GENERATION", "baseSeq");
            require(m.seq() == m.baseSeq() + 1L, "REJECT_OUT_OF_RANGE", "seq must equal baseSeq + 1");
            require(m.deltaMask() != 0 && (m.deltaMask() & ~0x0F) == 0,
                    "REJECT_OUT_OF_RANGE", "deltaMask");
            boolean bit0 = (m.deltaMask() & 0x01) != 0;
            boolean bit1 = (m.deltaMask() & 0x02) != 0;
            boolean bit2 = (m.deltaMask() & 0x04) != 0;
            boolean bit3 = (m.deltaMask() & 0x08) != 0;
            require(bit0 == (m.mains() != null), "REJECT_OUT_OF_RANGE", "deltaMask/main section mismatch");
            require(bit1 == (m.cooldownOps() != null), "REJECT_OUT_OF_RANGE", "deltaMask/cd section mismatch");
            require(bit2 == (m.hasPinnedQuest() != null), "REJECT_OUT_OF_RANGE", "deltaMask/pinned mismatch");
            require(bit3 == (m.floats() != null), "REJECT_OUT_OF_RANGE", "deltaMask/float section mismatch");
            if (bit0) {
                checkMains(m.mains());
            }
            if (bit1) {
                checkDeltaCooldowns(m.cooldownOps());
            }
            if (bit2 && Boolean.TRUE.equals(m.hasPinnedQuest())) {
                checkPinnedFields(m.pinnedQuest());
            }
            if (bit3) {
                checkFloats(m.floats(), true);
            }
        } else if (message instanceof HudClear m) {
            checkGeneration(m.sessionGen(), m.worldTransitionGen());
            require(m.seq() >= 1L, "REJECT_INVALID_GENERATION", "seq");
            require(m.clearReason() >= 1 && m.clearReason() <= 4, "REJECT_OUT_OF_RANGE", "clearReason");
        } else if (message instanceof SonarPoints m) {
            checkGeneration(m.sessionGen(), m.worldTransitionGen());
            require(m.vfxSeq() >= 1L, "REJECT_INVALID_GENERATION", "vfxSeq");
            require(m.worldId() != null, "REJECT_OUT_OF_RANGE", "worldId");
            require(m.ttlMs() >= 1 && m.ttlMs() <= 15_000, "REJECT_OUT_OF_RANGE", "sonar ttlMs");
            require(m.points() != null && m.points().size() <= 64, REJECT_FRAME_OR_COUNT_LIMIT, "pointCount");
            Set<String> seen = new HashSet<>();
            for (SonarPoint point : m.points()) {
                require(point != null, "REJECT_OUT_OF_RANGE", "sonar point null");
                require(point.sonarTier() >= 0 && point.sonarTier() <= 3, "REJECT_OUT_OF_RANGE", "sonarTier");
                require(seen.add(point.x() + "," + point.y() + "," + point.z()),
                        "REJECT_DUPLICATE_COORDINATE", "duplicate sonar coordinate");
            }
        } else if (message instanceof WandGhost m) {
            checkGeneration(m.sessionGen(), m.worldTransitionGen());
            require(m.vfxSeq() >= 1L, "REJECT_INVALID_GENERATION", "vfxSeq");
            require(m.worldId() != null, "REJECT_OUT_OF_RANGE", "worldId");
            require(m.ttlMs() >= 1 && m.ttlMs() <= 5_000, "REJECT_OUT_OF_RANGE", "wand ttlMs");
            require(m.wandMode() >= 0 && m.wandMode() <= 2, "REJECT_OUT_OF_RANGE", "wandMode");
            require(m.cells() != null && m.cells().size() <= 27, REJECT_FRAME_OR_COUNT_LIMIT, "cellCount");
            Set<String> seen = new HashSet<>();
            for (WandCell cell : m.cells()) {
                require(cell != null, "REJECT_OUT_OF_RANGE", "wand cell null");
                require(cell.wandCellStatus() >= 0 && cell.wandCellStatus() <= 4,
                        "REJECT_OUT_OF_RANGE", "wandCellStatus");
                require(seen.add(cell.x() + "," + cell.y() + "," + cell.z()),
                        "REJECT_DUPLICATE_COORDINATE", "duplicate wand coordinate");
            }
        } else if (message instanceof VfxClear m) {
            checkGeneration(m.sessionGen(), m.worldTransitionGen());
            require(m.vfxSeq() >= 1L, "REJECT_INVALID_GENERATION", "vfxSeq");
            require(m.vfxClearKind() >= 0 && m.vfxClearKind() <= 2, "REJECT_OUT_OF_RANGE", "vfxClearKind");
        } else {
            throw fail(REJECT_UNKNOWN_MSG_TYPE, "unsupported message type: " + message.getClass().getName());
        }
    }

    // ---------- Encode ----------

    public static byte[] encode(WireMessage message) {
        validateMessage(message);
        Writer writer = new Writer();
        writer.i32(message.channel().magic());
        writer.u8(WIRE_VERSION);
        writer.u8(message.msgType());
        if (message instanceof SwitchMainJobs m) {
            writeFlkEnvelope(writer, m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            writer.u8(m.switchMode());
            writer.string(m.targetDayKey(), 10);
            writer.u8(m.jobIds().size());
            for (int jobId : m.jobIds()) {
                writer.u8(jobId);
            }
            writer.bool(m.hasQuote());
            if (m.switchMode() == 1) {
                writer.string(m.quoteId(), 64);
                writer.i64(m.quotedMinor());
                writer.i64(m.quoteExpiresAtMs());
            }
        } else if (message instanceof AssignSkill m) {
            writeFlkEnvelope(writer, m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            writer.u8(m.jobId());
            writer.u8(m.slot());
            writer.u8(m.skillOrdinal());
        } else if (message instanceof CastSkill m) {
            writeFlkEnvelope(writer, m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            writer.u8(m.jobId());
            writer.u8(m.slot());
            writer.u8(m.expectedSkillId());
            writer.i64(m.expectedSkillAssignVersion());
            writer.bool(m.hasTargetPlayer());
            if (m.hasTargetPlayer()) {
                writer.uuid(m.targetPlayer());
            }
            writer.bool(m.hasConsent());
            if (m.hasConsent()) {
                writer.string(m.consentId(), 64);
                writer.i64(m.consentGen());
                writer.i64(m.expectedEffectBindingEpoch());
            }
        } else if (message instanceof ConsentResponse m) {
            writeFlkEnvelope(writer, m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            writer.string(m.consentId(), 64);
            writer.i64(m.consentGen());
            writer.i64(m.expectedEffectBindingEpoch());
            writer.u8(m.decision());
        } else if (message instanceof QuestClaim m) {
            writeFlkEnvelope(writer, m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            writer.string(m.dayKey(), 10);
            writer.u8(m.slot());
            writer.i32(m.questDefVersion());
            writer.i64(m.targetVersion());
        } else if (message instanceof QuestReroll m) {
            writeFlkEnvelope(writer, m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            writer.string(m.dayKey(), 10);
            writer.u8(m.slot());
            writer.i32(m.questDefVersion());
            writer.i64(m.targetVersion());
            writer.bool(m.confirmDiscardProgress());
        } else if (message instanceof QuestBonusQuery m) {
            writeFlkEnvelope(writer, m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            writer.string(m.dayKey(), 10);
        } else if (message instanceof MilestoneClaim m) {
            writeFlkEnvelope(writer, m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            writer.u8(m.jobId());
            writer.u16(m.milestoneLevel());
        } else if (message instanceof ToggleSetting m) {
            writeFlkEnvelope(writer, m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            writer.u8(m.settingKey());
            writer.i32(m.desiredValue());
        } else if (message instanceof SyncStateRequest m) {
            writeFlkEnvelope(writer, m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            writer.u8(m.syncScope());
        } else if (message instanceof WeeklyTrialAction m) {
            writeFlkEnvelope(writer, m.sessionGen(), m.worldTransitionGen(), m.requestId(),
                    m.expectedVersion(), m.clientDeadlineEpochMs());
            writer.u8(m.jobId());
            writer.u8(m.action());
        } else if (message instanceof StatePage m) {
            writer.i64(m.sessionGen());
            writer.i64(m.worldTransitionGen());
            writer.i64(m.stateVersion());
            writer.u16(m.pageIndex());
            writer.u16(m.pageCount());
            writer.u16(m.entries().size());
            for (SectionEntry entry : m.entries()) {
                byte[] payload = encodeSectionPayload(entry.payload());
                writer.u8(entry.sectionKind());
                writer.u16(payload.length);
                writer.bytes(payload);
            }
        } else if (message instanceof ActionResult m) {
            writer.i64(m.sessionGen());
            writer.i64(m.worldTransitionGen());
            writer.string(m.requestId(), 64);
            writer.u8(m.outcome());
            writer.string(m.reasonCode(), 64);
            writer.i64(m.latestVersion());
            writer.bool(m.hasMessage());
            if (m.hasMessage()) {
                writer.string(m.message(), 256);
            }
        } else if (message instanceof ConsentPrompt m) {
            writer.i64(m.sessionGen());
            writer.i64(m.worldTransitionGen());
            writer.i64(m.casterSessionGen());
            writer.i64(m.casterWorldTransitionGen());
            writer.string(m.consentId(), 64);
            writer.i64(m.consentGen());
            writer.i64(m.effectBindingEpoch());
            writer.uuid(m.casterUuid());
            writer.uuid(m.beneficiaryUuid());
            writer.u8(m.jobId());
            writer.u8(m.slot());
            writer.u8(m.resolvedSkillId());
            writer.i64(m.skillAssignVersion());
            writer.u8(m.targetKind());
            writer.string(m.targetRef(), 128);
            writer.string(m.membershipSnapshotHash(), 64);
            writer.i64(m.expiresAtMs());
        } else if (message instanceof ConsentStatus m) {
            writer.i64(m.sessionGen());
            writer.i64(m.worldTransitionGen());
            writer.string(m.consentId(), 64);
            writer.i64(m.consentGen());
            writer.i64(m.effectBindingEpoch());
            writer.uuid(m.casterUuid());
            writer.uuid(m.beneficiaryUuid());
            writer.u8(m.jobId());
            writer.u8(m.slot());
            writer.u8(m.resolvedSkillId());
            writer.i64(m.skillAssignVersion());
            writer.u8(m.consentState());
            writer.i64(m.expiresAtMs());
            writer.i64(m.effectExpiresAtMs());
        } else if (message instanceof HudSnapshot m) {
            writer.i64(m.sessionGen());
            writer.i64(m.worldTransitionGen());
            writer.i64(m.seq());
            writeMains(writer, m.mains());
            writer.u8(m.cooldowns().size());
            for (CooldownEntry cd : m.cooldowns()) {
                writeCooldown(writer, cd);
            }
            writer.bool(m.hasPinnedQuest());
            if (m.hasPinnedQuest()) {
                writePinned(writer, m.pinnedQuest());
            }
            writer.u8(m.floats().size());
            for (FloatEntry entry : m.floats()) {
                writeFloat(writer, entry);
            }
        } else if (message instanceof HudDelta m) {
            writer.i64(m.sessionGen());
            writer.i64(m.worldTransitionGen());
            writer.i64(m.baseSeq());
            writer.i64(m.seq());
            writer.u8(m.deltaMask());
            if ((m.deltaMask() & 0x01) != 0) {
                writeMains(writer, m.mains());
            }
            if ((m.deltaMask() & 0x02) != 0) {
                writer.u8(m.cooldownOps().size());
                for (CooldownEntry cd : m.cooldownOps()) {
                    writeCooldown(writer, cd);
                }
            }
            if ((m.deltaMask() & 0x04) != 0) {
                writer.bool(Boolean.TRUE.equals(m.hasPinnedQuest()));
                if (Boolean.TRUE.equals(m.hasPinnedQuest())) {
                    writePinned(writer, m.pinnedQuest());
                }
            }
            if ((m.deltaMask() & 0x08) != 0) {
                writer.u8(m.floats().size());
                for (FloatEntry entry : m.floats()) {
                    writeFloat(writer, entry);
                }
            }
        } else if (message instanceof HudClear m) {
            writer.i64(m.sessionGen());
            writer.i64(m.worldTransitionGen());
            writer.i64(m.seq());
            writer.u8(m.clearReason());
        } else if (message instanceof SonarPoints m) {
            writer.i64(m.sessionGen());
            writer.i64(m.worldTransitionGen());
            writer.i64(m.vfxSeq());
            writer.uuid(m.worldId());
            writer.i32(m.ttlMs());
            writer.u16(m.points().size());
            for (SonarPoint point : m.points()) {
                writer.i32(point.x());
                writer.i32(point.y());
                writer.i32(point.z());
                writer.u8(point.sonarTier());
            }
        } else if (message instanceof WandGhost m) {
            writer.i64(m.sessionGen());
            writer.i64(m.worldTransitionGen());
            writer.i64(m.vfxSeq());
            writer.uuid(m.worldId());
            writer.i32(m.ttlMs());
            writer.u8(m.wandMode());
            writer.u16(m.cells().size());
            for (WandCell cell : m.cells()) {
                writer.i32(cell.x());
                writer.i32(cell.y());
                writer.i32(cell.z());
                writer.u8(cell.wandCellStatus());
            }
        } else if (message instanceof VfxClear m) {
            writer.i64(m.sessionGen());
            writer.i64(m.worldTransitionGen());
            writer.i64(m.vfxSeq());
            writer.u8(m.vfxClearKind());
        } else {
            throw fail(REJECT_UNKNOWN_MSG_TYPE, "unsupported message");
        }
        byte[] frame = writer.toByteArray();
        if (frame.length > message.channel().maxFrameBytes()) {
            throw fail(REJECT_FRAME_OR_COUNT_LIMIT,
                    "frame " + frame.length + " > " + message.channel().maxFrameBytes());
        }
        return frame;
    }

    private static void writeFlkEnvelope(Writer writer, long sessionGen, long worldTransitionGen,
                                         String requestId, long expectedVersion, long clientDeadlineEpochMs) {
        writer.i64(sessionGen);
        writer.i64(worldTransitionGen);
        writer.string(requestId, 64);
        writer.i64(expectedVersion);
        writer.i64(clientDeadlineEpochMs);
    }

    private static void writeMains(Writer writer, List<MainJobEntry> mains) {
        writer.u8(mains.size());
        for (MainJobEntry main : mains) {
            writer.u8(main.jobId());
            writer.u16(main.level());
            writer.i64(main.xpInLevel());
            writer.i64(main.xpToNext());
        }
    }

    private static void writeCooldown(Writer writer, CooldownEntry cd) {
        writer.u8(cd.jobId());
        writer.u8(cd.slot());
        writer.i32(cd.remainingMs());
        writer.i32(cd.totalMs());
    }

    private static void writePinned(Writer writer, PinnedQuest pinned) {
        writer.u8(pinned.slot());
        writer.i32(pinned.progress());
        writer.i32(pinned.goal());
        writer.u8(pinned.questStatus());
    }

    private static void writeFloat(Writer writer, FloatEntry entry) {
        writer.u8(entry.floatKind());
        writer.u8(entry.jobId());
        writer.i64(entry.amountMinorOrXp());
    }

    private static byte[] encodeSectionPayload(SectionPayload payload) {
        Writer writer = new Writer();
        if (payload instanceof ProfileHeader p) {
            writer.string(p.dayKey(), 10);
            writer.bool(p.freeSwitchUsedToday());
            writer.u8(p.mainJobIds().size());
            for (int jobId : p.mainJobIds()) {
                writer.u8(jobId);
            }
            writer.i64(p.dailyGrossMinor());
            writer.i64(p.dailyTaxMinor());
            writer.u8(p.taxTier());
            writer.bool(p.hasPendingSwitch());
        } else if (payload instanceof JobProgressList p) {
            writer.u8(p.rows().size());
            for (JobProgressRow row : p.rows()) {
                writer.u8(row.jobId());
                writer.u16(row.level());
                writer.u8(row.rankTier());
                writer.i64(row.xpInLevel());
                writer.i64(row.xpToNext());
                writer.i64(row.totalXp());
                writer.bool(row.isMain());
                writer.u8(row.slot1SkillOrd());
                writer.u8(row.slot2SkillOrd());
                writer.bool(row.slot2Unlocked());
                writer.i64(row.skillAssignVersion());
            }
        } else if (payload instanceof QuestList p) {
            writer.bool(p.dailyRerollUsed());
            writer.i8(p.rerolledSlot());
            writer.u8(p.rows().size());
            for (QuestRow row : p.rows()) {
                writer.string(row.dayKey(), 10);
                writer.u8(row.slot());
                writer.u8(row.tier());
                writer.u8(row.jobId());
                writer.string(row.templateId(), 64);
                writer.i32(row.questDefVersion());
                writer.i64(row.questSlotVersion());
                writer.i32(row.progress());
                writer.i32(row.goal());
                writer.i64(row.rewardMinor());
                writer.i32((int) row.rewardXp());
                writer.u8(row.questStatus());
            }
        } else if (payload instanceof QuestBonusStatus p) {
            writer.string(p.dayKey(), 10);
            writer.u8(p.targetJobId());
            writer.i64(p.bonusMinor());
            writer.i32(p.bonusXp());
            writer.u8(p.bonusStatus());
        } else if (payload instanceof MilestoneList p) {
            writer.u16(p.rows().size());
            for (MilestoneRow row : p.rows()) {
                writer.u8(row.jobId());
                writer.u16(row.milestoneLevel());
                writer.i64(row.rewardMinor());
                writer.u8(row.milestoneStatus());
            }
        } else if (payload instanceof SettingsAndFlags p) {
            writer.bool(p.hudEnabled());
            writer.u8(p.wandPreviewMode());
            writer.bool(p.autoConsentDeny());
            writer.i8(p.pinnedQuestSlot());
            writer.u32(p.featureFlagsMask());
        } else if (payload instanceof MasteryList p) {
            writer.u8(p.rows().size());
            for (MasteryRow row : p.rows()) {
                writer.u8(row.jobId());
                writer.u32(row.masteryXp());
                writer.u8(row.masteryRank());
                writer.u32(row.proofCount());
            }
        } else if (payload instanceof WeeklyTrialList p) {
            writer.string(p.weekKey(), 10);
            writer.u8(p.rows().size());
            for (WeeklyTrialRow row : p.rows()) {
                writer.u8(row.jobId());
                writer.u8(row.choice());
                writer.u8(row.status());
                writer.u16(row.progressXp());
                writer.bool(row.eligible());
            }
        } else if (payload instanceof CodexList p) {
            writer.u8(p.rows().size());
            for (CodexRow row : p.rows()) {
                writer.u8(row.jobId());
                writer.u8(row.slotMask());
            }
        } else {
            throw fail(REJECT_SECTION_OR_PAGE_INTEGRITY, "unknown section payload");
        }
        byte[] bytes = writer.toByteArray();
        if (bytes.length < 1 || bytes.length > 65_500) {
            throw fail(REJECT_SECTION_OR_PAGE_INTEGRITY, "payload length " + bytes.length);
        }
        return bytes;
    }

    // ---------- Decode ----------

    public static WireMessage decode(byte[] frame) {
        if (frame == null || frame.length < 4) {
            throw fail(REJECT_BAD_MAGIC, "frame shorter than magic");
        }
        int magic = ((frame[0] & 0xFF) << 24) | ((frame[1] & 0xFF) << 16)
                | ((frame[2] & 0xFF) << 8) | (frame[3] & 0xFF);
        Channel channel = Channel.fromMagic(magic);
        if (channel == null) {
            throw fail(REJECT_BAD_MAGIC, "magic 0x" + Integer.toHexString(magic));
        }
        if (frame.length < HEADER_BYTES) {
            throw fail("REJECT_TRUNCATED_FRAME", "shorter than header");
        }
        int version = frame[4] & 0xFF;
        if (version != WIRE_VERSION) {
            throw fail(REJECT_UNSUPPORTED_VERSION, "wireVersion " + version);
        }
        int msgType = frame[5] & 0xFF;
        if (!channel.isKnownMsgType(msgType)) {
            throw fail(REJECT_UNKNOWN_MSG_TYPE, "msgType 0x" + Integer.toHexString(msgType));
        }
        if (frame.length > channel.maxFrameBytes()) {
            throw fail(REJECT_FRAME_OR_COUNT_LIMIT,
                    "frame " + frame.length + " > " + channel.maxFrameBytes());
        }
        Reader reader = new Reader(frame);
        reader.pos = HEADER_BYTES;
        WireMessage message = decodeBody(channel, msgType, reader);
        validateMessage(message);
        if (reader.remaining() != 0) {
            throw fail(REJECT_TRAILING_BYTES, reader.remaining() + " trailing bytes");
        }
        return message;
    }

    private record FlkEnvelope(long sessionGen, long worldTransitionGen, String requestId,
                               long expectedVersion, long clientDeadlineEpochMs) {
    }

    private static FlkEnvelope readFlkEnvelope(Reader reader) {
        long sessionGen = reader.readI64();
        long worldTransitionGen = reader.readI64();
        String requestId = reader.readString(64);
        long expectedVersion = reader.readI64();
        long clientDeadlineEpochMs = reader.readI64();
        return new FlkEnvelope(sessionGen, worldTransitionGen, requestId, expectedVersion, clientDeadlineEpochMs);
    }

    private static WireMessage decodeBody(Channel channel, int msgType, Reader reader) {
        return switch (channel) {
            case C2S -> decodeFlk(msgType, reader);
            case S2C -> decodeFlf(msgType, reader);
            case HUD -> decodeFlh(msgType, reader);
            case VFX -> decodeFlv(msgType, reader);
        };
    }

    private static WireMessage decodeFlk(int msgType, Reader reader) {
        FlkEnvelope env = readFlkEnvelope(reader);
        return switch (msgType) {
            case 0x01 -> {
                int switchMode = reader.readU8();
                String targetDayKey = reader.readString(10);
                int jobCount = reader.readU8Count(2, 1);
                List<Integer> jobIds = new ArrayList<>(jobCount);
                for (int i = 0; i < jobCount; i++) {
                    jobIds.add(reader.readU8());
                }
                boolean hasQuote = reader.readBool();
                String quoteId = null;
                long quotedMinor = 0L;
                long quoteExpiresAtMs = 0L;
                if (switchMode == 1) {
                    // Paid shape is read so a malformed paid frame fails on its own fields;
                    // hasQuote consistency is checked by validateMessage afterwards.
                    if (hasQuote) {
                        quoteId = reader.readString(64);
                        quotedMinor = reader.readI64();
                        quoteExpiresAtMs = reader.readI64();
                    }
                }
                yield new SwitchMainJobs(env.sessionGen(), env.worldTransitionGen(), env.requestId(),
                        env.expectedVersion(), env.clientDeadlineEpochMs(), switchMode, targetDayKey,
                        jobIds, hasQuote, quoteId, quotedMinor, quoteExpiresAtMs);
            }
            case 0x02 -> new AssignSkill(env.sessionGen(), env.worldTransitionGen(), env.requestId(),
                    env.expectedVersion(), env.clientDeadlineEpochMs(),
                    reader.readU8(), reader.readU8(), reader.readU8());
            case 0x03 -> {
                int jobId = reader.readU8();
                int slot = reader.readU8();
                int expectedSkillId = reader.readU8();
                long expectedSkillAssignVersion = reader.readI64();
                boolean hasTargetPlayer = reader.readBool();
                UUID targetPlayer = hasTargetPlayer ? reader.readUuid() : null;
                boolean hasConsent = reader.readBool();
                String consentId = null;
                long consentGen = 0L;
                long expectedEffectBindingEpoch = 0L;
                if (hasConsent) {
                    consentId = reader.readString(64);
                    consentGen = reader.readI64();
                    expectedEffectBindingEpoch = reader.readI64();
                }
                yield new CastSkill(env.sessionGen(), env.worldTransitionGen(), env.requestId(),
                        env.expectedVersion(), env.clientDeadlineEpochMs(), jobId, slot, expectedSkillId,
                        expectedSkillAssignVersion, hasTargetPlayer, targetPlayer, hasConsent, consentId,
                        consentGen, expectedEffectBindingEpoch);
            }
            case 0x04 -> new ConsentResponse(env.sessionGen(), env.worldTransitionGen(), env.requestId(),
                    env.expectedVersion(), env.clientDeadlineEpochMs(),
                    reader.readString(64), reader.readI64(), reader.readI64(), reader.readU8());
            case 0x05 -> new QuestClaim(env.sessionGen(), env.worldTransitionGen(), env.requestId(),
                    env.expectedVersion(), env.clientDeadlineEpochMs(),
                    reader.readString(10), reader.readU8(), reader.readI32(), reader.readI64());
            case 0x06 -> new QuestReroll(env.sessionGen(), env.worldTransitionGen(), env.requestId(),
                    env.expectedVersion(), env.clientDeadlineEpochMs(),
                    reader.readString(10), reader.readU8(), reader.readI32(), reader.readI64(), reader.readBool());
            case 0x07 -> new QuestBonusQuery(env.sessionGen(), env.worldTransitionGen(), env.requestId(),
                    env.expectedVersion(), env.clientDeadlineEpochMs(), reader.readString(10));
            case 0x08 -> new MilestoneClaim(env.sessionGen(), env.worldTransitionGen(), env.requestId(),
                    env.expectedVersion(), env.clientDeadlineEpochMs(), reader.readU8(), reader.readU16());
            case 0x09 -> new ToggleSetting(env.sessionGen(), env.worldTransitionGen(), env.requestId(),
                    env.expectedVersion(), env.clientDeadlineEpochMs(), reader.readU8(), reader.readI32());
            case 0x0A -> new SyncStateRequest(env.sessionGen(), env.worldTransitionGen(), env.requestId(),
                    env.expectedVersion(), env.clientDeadlineEpochMs(), reader.readU8());
            case 0x0B -> new WeeklyTrialAction(env.sessionGen(), env.worldTransitionGen(), env.requestId(),
                    env.expectedVersion(), env.clientDeadlineEpochMs(), reader.readU8(), reader.readU8());
            default -> throw fail(REJECT_UNKNOWN_MSG_TYPE, "FLK1 type " + msgType);
        };
    }

    private static WireMessage decodeFlf(int msgType, Reader reader) {
        return switch (msgType) {
            case 0x01 -> {
                long sessionGen = reader.readI64();
                long worldTransitionGen = reader.readI64();
                long stateVersion = reader.readI64();
                int pageIndex = reader.readU16();
                int pageCount = reader.readU16();
                int entryCount = reader.readU16Count(32, 4);
                List<SectionEntry> entries = new ArrayList<>(entryCount);
                for (int i = 0; i < entryCount; i++) {
                    int sectionKind = reader.readU8();
                    int payloadLen = reader.readU16();
                    if (payloadLen < 1 || payloadLen > 65_500) {
                        throw fail(REJECT_SECTION_OR_PAGE_INTEGRITY, "payloadLen " + payloadLen);
                    }
                    if (payloadLen > reader.remaining()) {
                        throw fail(REJECT_SECTION_OR_PAGE_INTEGRITY,
                                "payloadLen " + payloadLen + " > remaining " + reader.remaining());
                    }
                    byte[] payloadBytes = reader.readBytesExact(payloadLen);
                    Reader sectionReader = new Reader(payloadBytes);
                    SectionPayload payload = decodeSectionPayload(sectionKind, sectionReader);
                    if (sectionReader.remaining() != 0) {
                        throw fail(REJECT_SECTION_OR_PAGE_INTEGRITY,
                                "section " + sectionKind + " consumed " + (payloadBytes.length - sectionReader.remaining())
                                        + " of " + payloadBytes.length + " bytes");
                    }
                    entries.add(new SectionEntry(sectionKind, payload));
                }
                yield new StatePage(sessionGen, worldTransitionGen, stateVersion, pageIndex, pageCount, entries);
            }
            case 0x02 -> {
                long sessionGen = reader.readI64();
                long worldTransitionGen = reader.readI64();
                String requestId = reader.readString(64);
                int outcome = reader.readU8();
                String reasonCode = reader.readString(64);
                long latestVersion = reader.readI64();
                boolean hasMessage = reader.readBool();
                String message = hasMessage ? reader.readString(256) : null;
                yield new ActionResult(sessionGen, worldTransitionGen, requestId, outcome, reasonCode,
                        latestVersion, hasMessage, message);
            }
            case 0x03 -> new ConsentPrompt(reader.readI64(), reader.readI64(), reader.readI64(), reader.readI64(),
                    reader.readString(64), reader.readI64(), reader.readI64(),
                    reader.readUuid(), reader.readUuid(), reader.readU8(), reader.readU8(), reader.readU8(),
                    reader.readI64(), reader.readU8(), reader.readString(128), reader.readString(64),
                    reader.readI64());
            case 0x04 -> new ConsentStatus(reader.readI64(), reader.readI64(),
                    reader.readString(64), reader.readI64(), reader.readI64(),
                    reader.readUuid(), reader.readUuid(), reader.readU8(), reader.readU8(), reader.readU8(),
                    reader.readI64(), reader.readU8(), reader.readI64(), reader.readI64());
            default -> throw fail(REJECT_UNKNOWN_MSG_TYPE, "FLF1 type " + msgType);
        };
    }

    private static SectionPayload decodeSectionPayload(int sectionKind, Reader reader) {
        return switch (sectionKind) {
            case 1 -> {
                String dayKey = reader.readString(10);
                boolean freeSwitchUsedToday = reader.readBool();
                int mainCount = reader.readU8Count(2, 1);
                List<Integer> mainJobIds = new ArrayList<>(mainCount);
                for (int i = 0; i < mainCount; i++) {
                    mainJobIds.add(reader.readU8());
                }
                yield new ProfileHeader(dayKey, freeSwitchUsedToday, mainJobIds,
                        reader.readI64(), reader.readI64(), reader.readU8(), reader.readBool());
            }
            case 2 -> {
                int jobCount = reader.readU8();
                if (jobCount < 1 || jobCount > 7) {
                    throw fail(REJECT_FRAME_OR_COUNT_LIMIT, "jobCount " + jobCount);
                }
                if ((long) jobCount * 40L > (long) reader.remaining()) {
                    throw fail(REJECT_FRAME_OR_COUNT_LIMIT, "job rows exceed section payload");
                }
                List<JobProgressRow> rows = new ArrayList<>(jobCount);
                for (int i = 0; i < jobCount; i++) {
                    rows.add(new JobProgressRow(reader.readU8(), reader.readU16(), reader.readU8(),
                            reader.readI64(), reader.readI64(), reader.readI64(), reader.readBool(),
                            reader.readU8(), reader.readU8(), reader.readBool(), reader.readI64()));
                }
                yield new JobProgressList(rows);
            }
            case 3 -> {
                boolean dailyRerollUsed = reader.readBool();
                int rerolledSlot = reader.readI8();
                int questCount = reader.readU8();
                if (questCount < 1 || questCount > 3) {
                    throw fail(REJECT_FRAME_OR_COUNT_LIMIT, "questCount " + questCount);
                }
                List<QuestRow> rows = new ArrayList<>(questCount);
                for (int i = 0; i < questCount; i++) {
                    rows.add(new QuestRow(reader.readString(10), reader.readU8(), reader.readU8(),
                            reader.readU8(), reader.readString(64), reader.readI32(), reader.readI64(),
                            reader.readI32(), reader.readI32(), reader.readI64(), reader.readI32(),
                            reader.readU8()));
                }
                yield new QuestList(dailyRerollUsed, rerolledSlot, rows);
            }
            case 4 -> new QuestBonusStatus(reader.readString(10), reader.readU8(),
                    reader.readI64(), reader.readI32(), reader.readU8());
            case 5 -> {
                int itemCount = reader.readU16Count(42, 12);
                List<MilestoneRow> rows = new ArrayList<>(itemCount);
                for (int i = 0; i < itemCount; i++) {
                    rows.add(new MilestoneRow(reader.readU8(), reader.readU16(),
                            reader.readI64(), reader.readU8()));
                }
                yield new MilestoneList(rows);
            }
            case 6 -> new SettingsAndFlags(reader.readBool(), reader.readU8(), reader.readBool(),
                    reader.readI8(), reader.readU32());
            case 7 -> {
                int masteryCount = reader.readU8();
                if (masteryCount != 7) {
                    throw fail(REJECT_FRAME_OR_COUNT_LIMIT, "masteryCount " + masteryCount);
                }
                if (70L > (long) reader.remaining()) {
                    throw fail(REJECT_FRAME_OR_COUNT_LIMIT, "mastery rows exceed section payload");
                }
                List<MasteryRow> rows = new ArrayList<>(masteryCount);
                for (int i = 0; i < masteryCount; i++) {
                    rows.add(new MasteryRow(reader.readU8(), reader.readU32(), reader.readU8(),
                            (int) reader.readU32()));
                }
                yield new MasteryList(rows);
            }
            case 8 -> {
                String weekKey = reader.readString(10);
                int trialCount = reader.readU8Count(LifeMasteryCatalog.MAX_WEEKLY_TRIALS, 6);
                List<WeeklyTrialRow> rows = new ArrayList<>(trialCount);
                for (int i = 0; i < trialCount; i++) {
                    rows.add(new WeeklyTrialRow(reader.readU8(), reader.readU8(), reader.readU8(),
                            reader.readU16(), reader.readBool()));
                }
                yield new WeeklyTrialList(weekKey, rows);
            }
            case 9 -> {
                int codexCount = reader.readU8();
                if (codexCount != 7) {
                    throw fail(REJECT_FRAME_OR_COUNT_LIMIT, "codexCount " + codexCount);
                }
                if (14L > (long) reader.remaining()) {
                    throw fail(REJECT_FRAME_OR_COUNT_LIMIT, "codex rows exceed section payload");
                }
                List<CodexRow> rows = new ArrayList<>(codexCount);
                for (int i = 0; i < codexCount; i++) {
                    rows.add(new CodexRow(reader.readU8(), reader.readU8()));
                }
                yield new CodexList(rows);
            }
            default -> throw fail(REJECT_SECTION_OR_PAGE_INTEGRITY, "sectionKind " + sectionKind);
        };
    }

    private static List<MainJobEntry> readMains(Reader reader) {
        int mainCount = reader.readU8Count(2, 19);
        List<MainJobEntry> mains = new ArrayList<>(mainCount);
        for (int i = 0; i < mainCount; i++) {
            mains.add(new MainJobEntry(reader.readU8(), reader.readU16(), reader.readI64(), reader.readI64()));
        }
        return mains;
    }

    private static List<CooldownEntry> readCooldowns(Reader reader, int maxCount) {
        int count = reader.readU8Count(maxCount, 10);
        List<CooldownEntry> cooldowns = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            cooldowns.add(new CooldownEntry(reader.readU8(), reader.readU8(), reader.readI32(), reader.readI32()));
        }
        return cooldowns;
    }

    private static PinnedQuest readPinned(Reader reader) {
        return new PinnedQuest(reader.readU8(), reader.readI32(), reader.readI32(), reader.readU8());
    }

    private static List<FloatEntry> readFloats(Reader reader, int maxCount) {
        int count = reader.readU8Count(maxCount, 10);
        List<FloatEntry> floats = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            floats.add(new FloatEntry(reader.readU8(), reader.readU8(), reader.readI64()));
        }
        return floats;
    }

    private static WireMessage decodeFlh(int msgType, Reader reader) {
        return switch (msgType) {
            case 0x01 -> {
                long sessionGen = reader.readI64();
                long worldTransitionGen = reader.readI64();
                long seq = reader.readI64();
                List<MainJobEntry> mains = readMains(reader);
                List<CooldownEntry> cooldowns = readCooldowns(reader, 14);
                boolean hasPinnedQuest = reader.readBool();
                PinnedQuest pinnedQuest = hasPinnedQuest ? readPinned(reader) : null;
                List<FloatEntry> floats = readFloats(reader, 8);
                yield new HudSnapshot(sessionGen, worldTransitionGen, seq, mains, cooldowns,
                        hasPinnedQuest, pinnedQuest, floats);
            }
            case 0x02 -> {
                long sessionGen = reader.readI64();
                long worldTransitionGen = reader.readI64();
                long baseSeq = reader.readI64();
                long seq = reader.readI64();
                int deltaMask = reader.readU8();
                // Sections are read strictly in bit order; mask presence rules are
                // enforced by validateMessage (a present section with a cleared bit
                // therefore leaves trailing bytes, and a set bit with no section is truncated).
                List<MainJobEntry> mains = (deltaMask & 0x01) != 0 ? readMains(reader) : null;
                List<CooldownEntry> cooldownOps = (deltaMask & 0x02) != 0 ? readCooldowns(reader, 14) : null;
                Boolean hasPinnedQuest = null;
                PinnedQuest pinnedQuest = null;
                if ((deltaMask & 0x04) != 0) {
                    hasPinnedQuest = reader.readBool();
                    pinnedQuest = Boolean.TRUE.equals(hasPinnedQuest) ? readPinned(reader) : null;
                }
                List<FloatEntry> floats = (deltaMask & 0x08) != 0 ? readFloats(reader, 8) : null;
                yield new HudDelta(sessionGen, worldTransitionGen, baseSeq, seq, deltaMask,
                        mains, cooldownOps, hasPinnedQuest, pinnedQuest, floats);
            }
            case 0x03 -> new HudClear(reader.readI64(), reader.readI64(), reader.readI64(), reader.readU8());
            default -> throw fail(REJECT_UNKNOWN_MSG_TYPE, "FLH1 type " + msgType);
        };
    }

    private static WireMessage decodeFlv(int msgType, Reader reader) {
        return switch (msgType) {
            case 0x01 -> {
                long sessionGen = reader.readI64();
                long worldTransitionGen = reader.readI64();
                long vfxSeq = reader.readI64();
                UUID worldId = reader.readUuid();
                int ttlMs = reader.readI32();
                int pointCount = reader.readU16Count(64, 13);
                List<SonarPoint> points = new ArrayList<>(pointCount);
                for (int i = 0; i < pointCount; i++) {
                    points.add(new SonarPoint(reader.readI32(), reader.readI32(), reader.readI32(), reader.readU8()));
                }
                yield new SonarPoints(sessionGen, worldTransitionGen, vfxSeq, worldId, ttlMs, points);
            }
            case 0x02 -> {
                long sessionGen = reader.readI64();
                long worldTransitionGen = reader.readI64();
                long vfxSeq = reader.readI64();
                UUID worldId = reader.readUuid();
                int ttlMs = reader.readI32();
                int wandMode = reader.readU8();
                int cellCount = reader.readU16Count(27, 13);
                List<WandCell> cells = new ArrayList<>(cellCount);
                for (int i = 0; i < cellCount; i++) {
                    cells.add(new WandCell(reader.readI32(), reader.readI32(), reader.readI32(), reader.readU8()));
                }
                yield new WandGhost(sessionGen, worldTransitionGen, vfxSeq, worldId, ttlMs, wandMode, cells);
            }
            case 0x03 -> new VfxClear(reader.readI64(), reader.readI64(), reader.readI64(), reader.readU8());
            default -> throw fail(REJECT_UNKNOWN_MSG_TYPE, "FLV1 type " + msgType);
        };
    }
}

package dev.fugu.enchant.forge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Server-side binary wire codec matching {@code dev.fugu.companion.client.forge.ForgeProtocolCodec}
 * byte-for-byte ({@code FFG1} S2C, {@code FFA1} C2S, {@code FFM1} 3D world motion).
 */
public final class ForgeWireCodec {
    public static final String CHANNEL_S2C = "fugu:forge_s2c";
    public static final String CHANNEL_C2S = "fugu:forge_c2s";
    public static final String CHANNEL_MOTION_S2C = "fugu:forge_motion_s2c";

    public static final int S2C_MAGIC = 0x46464731; // FFG1
    public static final int C2S_MAGIC = 0x46464131; // FFA1
    public static final int MOTION_MAGIC = 0x46464D31; // FFM1
    public static final int VERSION = 1;

    public static final int MAX_S2C_BYTES = 128 * 1024;
    public static final int MAX_C2S_BYTES = 4 * 1024;
    public static final int MAX_MOTION_BYTES = 1024;
    private static final int MAX_SLOTS = 64;
    private static final int MAX_ENCHANTS = 64;
    private static final int MAX_STRIKES = 12;
    private static final int MAX_STRING_BYTES = 512;

    private ForgeWireCodec() {}

    public enum ActionKind {
        SELECT_BASE(1),
        SELECT_MATERIAL(2),
        CLEAR_BASE(3),
        CLEAR_MATERIAL(4),
        TOGGLE_ENCHANT(5),
        SELECT_ALL(6),
        CLEAR_SELECTION(7),
        START_FORGE(8),
        RESET_PREP(9),
        OPEN_CLASSIC(10),
        CLOSE(11),
        OPEN_CURRENT_ANVIL(12);

        private final int wireId;

        ActionKind(int wireId) {
            this.wireId = wireId;
        }

        public static ActionKind fromWireId(int id) {
            for (ActionKind k : values()) {
                if (k.wireId == id) {
                    return k;
                }
            }
            return null;
        }
    }

    public record DecodedAction(ActionKind kind, int intParam, String strParam) {}

    public record SlotPayload(
            int slot,
            String materialKey,
            String displayName,
            int count,
            boolean baseEligible,
            boolean materialEligible,
            boolean cursed,
            boolean gachaPrize,
            int durabilityPct,
            int enchantCount,
            String enchantSummary) {}

    public record EnchantRowPayload(String key, String jaName, int level, boolean cursed) {}

    public record MaterialChoicePayload(
            String key,
            String jaName,
            int materialLevel,
            int baseLevel,
            int previewNormalLevel,
            int previewGreatLevel,
            long singleCostMinor,
            boolean selected,
            boolean selectable,
            String conflictReason) {}

    public record PreviewPayload(
            boolean canStart,
            String blockReason,
            int selectedCount,
            int maxTargetLevel,
            double baseSuccessPct,
            double multiPenaltyPct,
            double smithingBonusPct,
            double finalSuccessPct,
            double greatSuccessPct,
            double critFailPct,
            boolean materialHasCurse,
            double curseRiskSuccessPct,
            double curseRiskFailPct,
            double curseRiskCritFailPct,
            long totalCostMinor,
            int requiredXpLevels,
            boolean hasEnoughCoins,
            boolean hasEnoughXp) {}

    public record SequencePayload(
            long attemptId,
            String outcome,
            String dramaPattern,
            int totalDurationMs,
            int[] strikeTimesMs,
            int[] tugPositions,
            String baseMaterialKey,
            String baseDisplayName,
            String matMaterialKey,
            String matDisplayName,
            String resultHeadline,
            String resultDetail,
            boolean curseInflicted,
            String degradedEnchantJa,
            int degradedFromLv,
            int degradedToLv,
            int durabilityLostPct) {}

    public record SnapshotPayload(
            String phase,
            String anvilWorld,
            int anvilX,
            int anvilY,
            int anvilZ,
            long balanceMinor,
            int currencyScale,
            int playerXpLevel,
            int smithingLevel,
            double smithingSuccessBonusPct,
            double smithingGreatBonusPct,
            double smithingCritFailRedPct,
            double smithingCurseResistPct,
            int selectedBaseSlot,
            int selectedMaterialSlot,
            List<SlotPayload> inventorySlots,
            List<EnchantRowPayload> baseEnchants,
            List<MaterialChoicePayload> materialEnchants,
            PreviewPayload preview,
            SequencePayload sequence,
            String termsFingerprint,
            String notice,
            boolean noticeError) {}

    public static byte[] encodeSnapshot(SnapshotPayload snap) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(S2C_MAGIC);
            out.writeByte(VERSION);
            writeString(out, snap.phase());
            writeString(out, snap.anvilWorld());
            out.writeInt(snap.anvilX());
            out.writeInt(snap.anvilY());
            out.writeInt(snap.anvilZ());
            out.writeLong(snap.balanceMinor());
            out.writeByte(Math.max(0, Math.min(4, snap.currencyScale())));
            out.writeInt(Math.max(0, snap.playerXpLevel()));
            out.writeInt(Math.max(1, snap.smithingLevel()));
            out.writeDouble(snap.smithingSuccessBonusPct());
            out.writeDouble(snap.smithingGreatBonusPct());
            out.writeDouble(snap.smithingCritFailRedPct());
            out.writeDouble(snap.smithingCurseResistPct());
            out.writeInt(snap.selectedBaseSlot());
            out.writeInt(snap.selectedMaterialSlot());

            List<SlotPayload> slots = snap.inventorySlots() == null ? List.of() : snap.inventorySlots();
            int slotCount = Math.min(MAX_SLOTS, slots.size());
            out.writeShort(slotCount);
            for (int i = 0; i < slotCount; i++) {
                SlotPayload s = slots.get(i);
                out.writeInt(s.slot());
                writeString(out, s.materialKey());
                writeString(out, s.displayName());
                out.writeInt(Math.max(1, s.count()));
                int flags =
                        (s.baseEligible() ? 1 : 0)
                                | (s.materialEligible() ? 2 : 0)
                                | (s.cursed() ? 4 : 0)
                                | (s.gachaPrize() ? 8 : 0);
                out.writeByte(flags);
                out.writeInt(s.durabilityPct());
                out.writeInt(s.enchantCount());
                writeString(out, s.enchantSummary());
            }

            List<EnchantRowPayload> baseList = snap.baseEnchants() == null ? List.of() : snap.baseEnchants();
            int baseCount = Math.min(MAX_ENCHANTS, baseList.size());
            out.writeShort(baseCount);
            for (int i = 0; i < baseCount; i++) {
                EnchantRowPayload e = baseList.get(i);
                writeString(out, e.key());
                writeString(out, e.jaName());
                out.writeInt(e.level());
                out.writeBoolean(e.cursed());
            }

            List<MaterialChoicePayload> matList =
                    snap.materialEnchants() == null ? List.of() : snap.materialEnchants();
            int matCount = Math.min(MAX_ENCHANTS, matList.size());
            out.writeShort(matCount);
            for (int i = 0; i < matCount; i++) {
                MaterialChoicePayload m = matList.get(i);
                writeString(out, m.key());
                writeString(out, m.jaName());
                out.writeInt(m.materialLevel());
                out.writeInt(m.baseLevel());
                out.writeInt(m.previewNormalLevel());
                out.writeInt(m.previewGreatLevel());
                out.writeLong(m.singleCostMinor());
                int mFlags = (m.selected() ? 1 : 0) | (m.selectable() ? 2 : 0);
                out.writeByte(mFlags);
                writeString(out, m.conflictReason());
            }

            PreviewPayload p = snap.preview();
            int pFlags =
                    (p.canStart() ? 1 : 0)
                            | (p.materialHasCurse() ? 2 : 0)
                            | (p.hasEnoughCoins() ? 4 : 0)
                            | (p.hasEnoughXp() ? 8 : 0);
            out.writeByte(pFlags);
            writeString(out, p.blockReason());
            out.writeInt(p.selectedCount());
            out.writeInt(p.maxTargetLevel());
            out.writeDouble(p.baseSuccessPct());
            out.writeDouble(p.multiPenaltyPct());
            out.writeDouble(p.smithingBonusPct());
            out.writeDouble(p.finalSuccessPct());
            out.writeDouble(p.greatSuccessPct());
            out.writeDouble(p.critFailPct());
            out.writeDouble(p.curseRiskSuccessPct());
            out.writeDouble(p.curseRiskFailPct());
            out.writeDouble(p.curseRiskCritFailPct());
            out.writeLong(p.totalCostMinor());
            out.writeInt(p.requiredXpLevels());

            SequencePayload seq = snap.sequence();
            out.writeBoolean(seq != null);
            if (seq != null) {
                out.writeLong(seq.attemptId());
                writeString(out, seq.outcome());
                writeString(out, seq.dramaPattern());
                out.writeInt(seq.totalDurationMs());
                int[] times = seq.strikeTimesMs() == null ? new int[0] : seq.strikeTimesMs();
                int stCount = Math.min(MAX_STRIKES, times.length);
                out.writeByte(stCount);
                for (int i = 0; i < stCount; i++) {
                    out.writeInt(times[i]);
                }
                int[] tugs = seq.tugPositions() == null ? new int[0] : seq.tugPositions();
                int tugCount = Math.min(MAX_STRIKES + 1, tugs.length);
                out.writeByte(tugCount);
                for (int i = 0; i < tugCount; i++) {
                    out.writeInt(tugs[i]);
                }
                writeString(out, seq.baseMaterialKey());
                writeString(out, seq.baseDisplayName());
                writeString(out, seq.matMaterialKey());
                writeString(out, seq.matDisplayName());
                writeString(out, seq.resultHeadline());
                writeString(out, seq.resultDetail());
                out.writeBoolean(seq.curseInflicted());
                writeString(out, seq.degradedEnchantJa());
                out.writeInt(seq.degradedFromLv());
                out.writeInt(seq.degradedToLv());
                out.writeInt(seq.durabilityLostPct());
            }

            writeString(out, snap.termsFingerprint());
            writeString(out, snap.notice());
            out.writeBoolean(snap.noticeError());
            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_S2C_BYTES) {
                throw new IllegalArgumentException("Forge snapshot exceeds max size: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode forge snapshot", ex);
        }
    }

    public static Optional<DecodedAction> decodeAction(byte[] data) {
        if (data == null || data.length < 10 || data.length > MAX_C2S_BYTES) {
            return Optional.empty();
        }
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            if (in.readInt() != C2S_MAGIC || in.readUnsignedByte() != VERSION) {
                return Optional.empty();
            }
            ActionKind kind = ActionKind.fromWireId(in.readUnsignedByte());
            if (kind == null) {
                return Optional.empty();
            }
            int intParam = in.readInt();
            String strParam = readString(in);
            return Optional.of(new DecodedAction(kind, intParam, strParam));
        } catch (IOException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public static byte[] encodeMotion(
            UUID actorId,
            int opWireId,
            int anvilX,
            int anvilY,
            int anvilZ,
            int durationMs,
            int[] strikeTimesMs,
            String outcome) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(96);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(MOTION_MAGIC);
            out.writeByte(VERSION);
            out.writeLong(actorId.getMostSignificantBits());
            out.writeLong(actorId.getLeastSignificantBits());
            out.writeByte(opWireId);
            out.writeInt(anvilX);
            out.writeInt(anvilY);
            out.writeInt(anvilZ);
            out.writeInt(durationMs);
            int[] times = strikeTimesMs == null ? new int[0] : strikeTimesMs;
            int stCount = Math.min(MAX_STRIKES, times.length);
            out.writeByte(stCount);
            for (int i = 0; i < stCount; i++) {
                out.writeInt(times[i]);
            }
            writeString(out, outcome == null ? "NONE" : outcome);
            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_MOTION_BYTES) {
                throw new IllegalArgumentException("Motion packet exceeds max size: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode motion packet", ex);
        }
    }

    private static void writeString(DataOutputStream out, String text) throws IOException {
        if (text == null || text.isEmpty()) {
            out.writeShort(0);
            return;
        }
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        if (raw.length > MAX_STRING_BYTES) {
            raw = truncateUtf8(text, MAX_STRING_BYTES).getBytes(StandardCharsets.UTF_8);
        }
        out.writeShort(raw.length);
        out.write(raw);
    }

    private static String readString(DataInputStream in) throws IOException {
        int len = in.readUnsignedShort();
        if (len == 0) {
            return "";
        }
        if (len > MAX_STRING_BYTES) {
            throw new IOException("String too long: " + len);
        }
        byte[] buf = new byte[len];
        in.readFully(buf);
        return new String(buf, StandardCharsets.UTF_8);
    }

    private static String truncateUtf8(String s, int maxBytes) {
        int bytes = 0;
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            int cpBytes = cp <= 0x7F ? 1 : (cp <= 0x7FF ? 2 : (cp <= 0xFFFF ? 3 : 4));
            if (bytes + cpBytes > maxBytes) {
                break;
            }
            bytes += cpBytes;
            i += Character.charCount(cp);
        }
        return s.substring(0, i);
    }
}

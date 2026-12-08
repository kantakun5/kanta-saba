package dev.fugu.companion.client.forge;

import dev.fugu.companion.client.forge.ForgeSnapshot.EnchantRow;
import dev.fugu.companion.client.forge.ForgeSnapshot.ForgePreview;
import dev.fugu.companion.client.forge.ForgeSnapshot.ForgeSequence;
import dev.fugu.companion.client.forge.ForgeSnapshot.MaterialEnchantChoice;
import dev.fugu.companion.client.forge.ForgeSnapshot.SlotEntry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Pure-Java binary codec for {@code fugu:forge_s2c} (FFG1), {@code fugu:forge_c2s} (FFA1), and {@code fugu:forge_motion_s2c} (FFM1). */
public final class ForgeProtocolCodec {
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

    private ForgeProtocolCodec() {}

    public static byte[] encodeSnapshot(ForgeSnapshot snap) {
        if (snap == null) {
            throw new IllegalArgumentException("snap must not be null");
        }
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
            out.writeByte(snap.currencyScale());
            out.writeInt(snap.playerXpLevel());
            out.writeInt(snap.smithingLevel());
            out.writeDouble(snap.smithingSuccessBonusPct());
            out.writeDouble(snap.smithingGreatBonusPct());
            out.writeDouble(snap.smithingCritFailRedPct());
            out.writeDouble(snap.smithingCurseResistPct());
            out.writeInt(snap.selectedBaseSlot());
            out.writeInt(snap.selectedMaterialSlot());

            List<SlotEntry> slots = snap.inventorySlots();
            int slotCount = Math.min(MAX_SLOTS, slots.size());
            out.writeShort(slotCount);
            for (int i = 0; i < slotCount; i++) {
                SlotEntry s = slots.get(i);
                out.writeInt(s.slot());
                writeString(out, s.materialKey());
                writeString(out, s.displayName());
                out.writeInt(s.count());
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

            List<EnchantRow> baseEnchants = snap.baseEnchants();
            int baseCount = Math.min(MAX_ENCHANTS, baseEnchants.size());
            out.writeShort(baseCount);
            for (int i = 0; i < baseCount; i++) {
                EnchantRow e = baseEnchants.get(i);
                writeString(out, e.key());
                writeString(out, e.jaName());
                out.writeInt(e.level());
                out.writeBoolean(e.cursed());
            }

            List<MaterialEnchantChoice> matEnchants = snap.materialEnchants();
            int matCount = Math.min(MAX_ENCHANTS, matEnchants.size());
            out.writeShort(matCount);
            for (int i = 0; i < matCount; i++) {
                MaterialEnchantChoice m = matEnchants.get(i);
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

            ForgePreview p = snap.preview();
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

            ForgeSequence seq = snap.sequence();
            out.writeBoolean(seq != null);
            if (seq != null) {
                out.writeLong(seq.attemptId());
                writeString(out, seq.outcome());
                writeString(out, seq.dramaPattern());
                out.writeInt(seq.totalDurationMs());
                int[] times = seq.strikeTimesCopy();
                int stCount = Math.min(MAX_STRIKES, times.length);
                out.writeByte(stCount);
                for (int i = 0; i < stCount; i++) {
                    out.writeInt(times[i]);
                }
                int[] tugs = seq.tugPositionsCopy();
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
                throw new IllegalArgumentException("ForgeSnapshot exceeds max size: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode ForgeSnapshot", ex);
        }
    }

    public static Optional<ForgeSnapshot> decodeSnapshot(byte[] data) {
        if (data == null || data.length < 5 || data.length > MAX_S2C_BYTES) {
            return Optional.empty();
        }
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            if (in.readInt() != S2C_MAGIC || in.readUnsignedByte() != VERSION) {
                return Optional.empty();
            }
            String phase = readString(in);
            String anvilWorld = readString(in);
            int anvilX = in.readInt();
            int anvilY = in.readInt();
            int anvilZ = in.readInt();
            long balanceMinor = in.readLong();
            int currencyScale = in.readUnsignedByte();
            int playerXpLevel = in.readInt();
            int smithingLevel = in.readInt();
            double smithingSuccess = sanitizePct(in.readDouble(), 0.0, 100.0);
            double smithingGreat = sanitizePct(in.readDouble(), 0.0, 100.0);
            double smithingCritRed = sanitizePct(in.readDouble(), 0.0, 100.0);
            double smithingCurseRes = sanitizePct(in.readDouble(), 0.0, 100.0);
            int selectedBaseSlot = in.readInt();
            int selectedMaterialSlot = in.readInt();

            int slotCount = in.readUnsignedShort();
            if (slotCount > MAX_SLOTS) {
                return Optional.empty();
            }
            List<SlotEntry> slots = new ArrayList<>(slotCount);
            for (int i = 0; i < slotCount; i++) {
                int slot = in.readInt();
                String matKey = readString(in);
                String display = readString(in);
                int count = in.readInt();
                int flags = in.readUnsignedByte();
                int durPct = in.readInt();
                int enchCount = in.readInt();
                String summary = readString(in);
                slots.add(
                        new SlotEntry(
                                slot,
                                matKey,
                                display,
                                count,
                                (flags & 1) != 0,
                                (flags & 2) != 0,
                                (flags & 4) != 0,
                                (flags & 8) != 0,
                                durPct,
                                enchCount,
                                summary));
            }

            int baseCount = in.readUnsignedShort();
            if (baseCount > MAX_ENCHANTS) {
                return Optional.empty();
            }
            List<EnchantRow> baseEnchants = new ArrayList<>(baseCount);
            for (int i = 0; i < baseCount; i++) {
                baseEnchants.add(new EnchantRow(readString(in), readString(in), in.readInt(), in.readBoolean()));
            }

            int matCount = in.readUnsignedShort();
            if (matCount > MAX_ENCHANTS) {
                return Optional.empty();
            }
            List<MaterialEnchantChoice> matEnchants = new ArrayList<>(matCount);
            for (int i = 0; i < matCount; i++) {
                String key = readString(in);
                String ja = readString(in);
                int mLv = in.readInt();
                int bLv = in.readInt();
                int pNorm = in.readInt();
                int pGreat = in.readInt();
                long cost = in.readLong();
                int mFlags = in.readUnsignedByte();
                String conflict = readString(in);
                matEnchants.add(
                        new MaterialEnchantChoice(
                                key,
                                ja,
                                mLv,
                                bLv,
                                pNorm,
                                pGreat,
                                cost,
                                (mFlags & 1) != 0,
                                (mFlags & 2) != 0,
                                conflict));
            }

            int pFlags = in.readUnsignedByte();
            ForgePreview preview =
                    new ForgePreview(
                            (pFlags & 1) != 0,
                            readString(in),
                            in.readInt(),
                            in.readInt(),
                            sanitizePct(in.readDouble(), 0.0, 100.0),
                            sanitizePct(in.readDouble(), 0.0, 100.0),
                            sanitizePct(in.readDouble(), 0.0, 100.0),
                            sanitizePct(in.readDouble(), 0.0, 100.0),
                            sanitizePct(in.readDouble(), 0.0, 100.0),
                            sanitizePct(in.readDouble(), 0.0, 100.0),
                            (pFlags & 2) != 0,
                            sanitizePct(in.readDouble(), 0.0, 100.0),
                            sanitizePct(in.readDouble(), 0.0, 100.0),
                            sanitizePct(in.readDouble(), 0.0, 100.0),
                            in.readLong(),
                            in.readInt(),
                            (pFlags & 4) != 0,
                            (pFlags & 8) != 0);

            ForgeSequence seq = null;
            if (in.readBoolean()) {
                long attemptId = in.readLong();
                String outcome = readString(in);
                String drama = readString(in);
                int totalMs = in.readInt();
                int stCount = in.readUnsignedByte();
                if (stCount > MAX_STRIKES) {
                    return Optional.empty();
                }
                int[] times = new int[stCount];
                for (int i = 0; i < stCount; i++) {
                    times[i] = in.readInt();
                }
                int tugCount = in.readUnsignedByte();
                if (tugCount > MAX_STRIKES + 1) {
                    return Optional.empty();
                }
                int[] tugs = new int[tugCount];
                for (int i = 0; i < tugCount; i++) {
                    tugs[i] = Math.max(0, Math.min(100, in.readInt()));
                }
                seq =
                        new ForgeSequence(
                                attemptId,
                                outcome,
                                drama,
                                totalMs,
                                times,
                                tugs,
                                readString(in),
                                readString(in),
                                readString(in),
                                readString(in),
                                readString(in),
                                readString(in),
                                in.readBoolean(),
                                readString(in),
                                in.readInt(),
                                in.readInt(),
                                in.readInt());
            }

            String terms = readString(in);
            String notice = readString(in);
            boolean noticeError = in.readBoolean();
            return Optional.of(
                    new ForgeSnapshot(
                            phase,
                            anvilWorld,
                            anvilX,
                            anvilY,
                            anvilZ,
                            balanceMinor,
                            currencyScale,
                            playerXpLevel,
                            smithingLevel,
                            smithingSuccess,
                            smithingGreat,
                            smithingCritRed,
                            smithingCurseRes,
                            selectedBaseSlot,
                            selectedMaterialSlot,
                            slots,
                            baseEnchants,
                            matEnchants,
                            preview,
                            seq,
                            terms,
                            notice,
                            noticeError));
        } catch (IOException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public static byte[] encodeAction(ForgeAction action) {
        if (action == null) {
            throw new IllegalArgumentException("action must not be null");
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(C2S_MAGIC);
            out.writeByte(VERSION);
            out.writeByte(action.kind().wireId());
            out.writeInt(action.intParam());
            writeString(out, action.strParam());
            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_C2S_BYTES) {
                throw new IllegalArgumentException("ForgeAction exceeds max size: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode ForgeAction", ex);
        }
    }

    public static Optional<ForgeAction> decodeAction(byte[] data) {
        if (data == null || data.length < 10 || data.length > MAX_C2S_BYTES) {
            return Optional.empty();
        }
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            if (in.readInt() != C2S_MAGIC || in.readUnsignedByte() != VERSION) {
                return Optional.empty();
            }
            ForgeAction.Kind kind = ForgeAction.Kind.fromWireId(in.readUnsignedByte());
            if (kind == null) {
                return Optional.empty();
            }
            int intParam = in.readInt();
            String strParam = readString(in);
            return Optional.of(new ForgeAction(kind, intParam, strParam));
        } catch (IOException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public static byte[] encodeMotion(ForgeWorldMotionPacket packet) {
        if (packet == null) {
            throw new IllegalArgumentException("packet must not be null");
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(96);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(MOTION_MAGIC);
            out.writeByte(VERSION);
            out.writeLong(packet.actorId().getMostSignificantBits());
            out.writeLong(packet.actorId().getLeastSignificantBits());
            out.writeByte(packet.op().wireId());
            out.writeInt(packet.anvilX());
            out.writeInt(packet.anvilY());
            out.writeInt(packet.anvilZ());
            out.writeInt(packet.durationMs());
            int[] times = packet.strikeTimesCopy();
            int stCount = Math.min(MAX_STRIKES, times.length);
            out.writeByte(stCount);
            for (int i = 0; i < stCount; i++) {
                out.writeInt(times[i]);
            }
            writeString(out, packet.outcome());
            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_MOTION_BYTES) {
                throw new IllegalArgumentException("ForgeWorldMotionPacket exceeds max size: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to encode ForgeWorldMotionPacket", ex);
        }
    }

    public static Optional<ForgeWorldMotionPacket> decodeMotion(byte[] data) {
        if (data == null || data.length < 35 || data.length > MAX_MOTION_BYTES) {
            return Optional.empty();
        }
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            if (in.readInt() != MOTION_MAGIC || in.readUnsignedByte() != VERSION) {
                return Optional.empty();
            }
            UUID actorId = new UUID(in.readLong(), in.readLong());
            ForgeWorldMotionPacket.Op op = ForgeWorldMotionPacket.Op.fromWireId(in.readUnsignedByte());
            if (op == null) {
                return Optional.empty();
            }
            int ax = in.readInt();
            int ay = in.readInt();
            int az = in.readInt();
            int durMs = in.readInt();
            int stCount = in.readUnsignedByte();
            if (stCount > MAX_STRIKES) {
                return Optional.empty();
            }
            int[] times = new int[stCount];
            for (int i = 0; i < stCount; i++) {
                times[i] = in.readInt();
            }
            String outcome = readString(in);
            return Optional.of(new ForgeWorldMotionPacket(actorId, op, ax, ay, az, durMs, times, outcome));
        } catch (IOException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private static double sanitizePct(double value, double min, double max) {
        if (!Double.isFinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static void writeString(DataOutputStream out, String text) throws IOException {
        if (text == null || text.isEmpty()) {
            out.writeShort(0);
            return;
        }
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        if (raw.length > MAX_STRING_BYTES) {
            // Truncate safely on UTF-8 character boundaries.
            String trimmed = truncateUtf8(text, MAX_STRING_BYTES);
            raw = trimmed.getBytes(StandardCharsets.UTF_8);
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

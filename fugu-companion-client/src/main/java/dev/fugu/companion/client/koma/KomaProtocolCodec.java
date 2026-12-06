package dev.fugu.companion.client.koma;

import dev.fugu.companion.client.koma.KomaSnapshot.BattleView;
import dev.fugu.companion.client.koma.KomaSnapshot.EntryView;
import dev.fugu.companion.client.koma.KomaSnapshot.OutcomeRow;
import dev.fugu.companion.client.koma.KomaSnapshot.ParticipantView;
import dev.fugu.companion.client.koma.KomaSnapshot.ResultView;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Pure-Java binary codec for {@code fugu:koma_s2c} ({@code FKM1} v1) and {@code fugu:koma_c2s}
 * ({@code FKA1} v1).
 */
public final class KomaProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:koma_s2c";
    public static final String C2S_CHANNEL = "fugu:koma_c2s";
    public static final int S2C_MAGIC = 0x464B4D31; // "FKM1"
    public static final int C2S_MAGIC = 0x464B4131; // "FKA1"
    public static final int PROTOCOL_VERSION = 1;
    public static final int MAX_PACKET_BYTES = 262_144;
    public static final int HEADER_BYTES = 5;

    public static final int MAX_PARTICIPANTS = 128;
    public static final int MAX_ENTRIES = 128;
    public static final int MAX_LORE_LINES = 32;
    public static final int MAX_CONTENDERS = 64;
    public static final int MAX_OUTCOMES = 128;
    public static final int MAX_STR_BYTES = 65_535;

    private KomaProtocolCodec() {}

    public static byte[] encodeSnapshotS2C(KomaSnapshot s) {
        if (s == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(S2C_MAGIC);
            out.writeByte(PROTOCOL_VERSION);
            out.writeBoolean(s.open());
            writeStr(out, s.encounterId());
            writeStr(out, s.title());
            writeStr(out, s.sourceKind());
            writeStr(out, s.phase());
            out.writeBoolean(s.soloDraft());
            out.writeInt(s.remainingSeconds());
            out.writeInt(s.totalPhaseSeconds());
            out.writeInt(s.consolationCoins());
            out.writeInt(s.consolationProofs());
            writeUuid(out, s.viewerId());
            writeStr(out, s.viewerChoiceEntryId());
            out.writeBoolean(s.viewerConfirmed());

            List<ParticipantView> participants = s.participants();
            if (participants.size() > MAX_PARTICIPANTS) {
                throw new IllegalArgumentException("participantCount exceeds " + MAX_PARTICIPANTS);
            }
            out.writeInt(participants.size());
            for (ParticipantView p : participants) {
                writeUuid(out, p.playerId());
                writeStr(out, p.name());
                out.writeFloat(p.weight());
                writeStr(out, p.mvpLabel());
                out.writeInt(p.colorIndex());
                out.writeBoolean(p.confirmed());
                writeStr(out, p.choiceEntryId());
            }

            List<EntryView> entries = s.entries();
            if (entries.size() > MAX_ENTRIES) {
                throw new IllegalArgumentException("entryCount exceeds " + MAX_ENTRIES);
            }
            out.writeInt(entries.size());
            for (EntryView e : entries) {
                writeStr(out, e.id());
                writeStr(out, e.tier());
                writeStr(out, e.displayName());
                writeStr(out, e.iconMaterialKey());
                out.writeBoolean(e.enchantedGlint());
                out.writeInt(e.coins());
                out.writeInt(e.proofs());
                writeStr(out, e.ticketRarity());
                out.writeInt(e.ticketCount());
                out.writeInt(e.combatSkillRollTier());
                List<String> lore = e.loreLines();
                if (lore.size() > MAX_LORE_LINES) {
                    throw new IllegalArgumentException("loreLines exceeds " + MAX_LORE_LINES);
                }
                out.writeInt(lore.size());
                for (String line : lore) {
                    writeStr(out, line);
                }
                boolean hasWinner = e.confirmedWinnerId() != null;
                out.writeBoolean(hasWinner);
                if (hasWinner) {
                    writeUuid(out, e.confirmedWinnerId());
                    writeStr(out, e.confirmedWinnerName());
                }
            }

            BattleView bv = s.activeBattle();
            out.writeBoolean(bv != null);
            if (bv != null) {
                out.writeLong(bv.battleSeed());
                writeStr(out, bv.contestedEntryId());
                out.writeInt(bv.battleIndex());
                out.writeInt(bv.totalBattles());
                out.writeInt(bv.durationMs());
                out.writeInt(bv.elapsedMs());
                writeUuidList(out, bv.contenderIds(), MAX_CONTENDERS, "contenderIds");
                writeUuidList(out, bv.eliminationOrder(), MAX_CONTENDERS, "eliminationOrder");
            }

            ResultView rv = s.result();
            out.writeBoolean(rv != null);
            if (rv != null) {
                writeStr(out, rv.headline());
                out.writeBoolean(rv.viewerLostAnyBattle());
                out.writeInt(rv.consolationCoinsGranted());
                out.writeInt(rv.consolationProofsGranted());
                List<OutcomeRow> outcomes = rv.outcomes();
                if (outcomes.size() > MAX_OUTCOMES) {
                    throw new IllegalArgumentException("outcomes exceeds " + MAX_OUTCOMES);
                }
                out.writeInt(outcomes.size());
                for (OutcomeRow row : outcomes) {
                    writeStr(out, row.entryId());
                    writeStr(out, row.entryName());
                    writeStr(out, row.tier());
                    writeStr(out, row.iconMaterialKey());
                    writeUuid(out, row.winnerId());
                    writeStr(out, row.winnerName());
                }
            }

            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_PACKET_BYTES) {
                throw new IllegalArgumentException("koma_s2c exceeds max bytes: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("koma_s2c encode failed", ex);
        }
    }

    public static KomaSnapshot decodeSnapshotS2C(byte[] data) {
        if (data == null || data.length < HEADER_BYTES || data.length > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException("invalid koma_s2c length");
        }
        try {
            ByteArrayInputStream bais = new ByteArrayInputStream(data);
            DataInputStream in = new DataInputStream(bais);
            int magic = in.readInt();
            if (magic != S2C_MAGIC) {
                throw new IllegalArgumentException("bad koma_s2c magic: 0x" + Integer.toHexString(magic));
            }
            int ver = in.readUnsignedByte();
            if (ver != PROTOCOL_VERSION) {
                throw new IllegalArgumentException("unsupported koma_s2c version: " + ver);
            }
            boolean open = in.readBoolean();
            String encounterId = readStr(in, bais);
            String title = readStr(in, bais);
            String sourceKind = readStr(in, bais);
            String phase = readStr(in, bais);
            boolean soloDraft = in.readBoolean();
            int remainingSeconds = in.readInt();
            int totalPhaseSeconds = in.readInt();
            int consolationCoins = in.readInt();
            int consolationProofs = in.readInt();
            UUID viewerId = readUuid(in);
            String viewerChoiceEntryId = readStr(in, bais);
            boolean viewerConfirmed = in.readBoolean();

            int participantCount = readCount(in, MAX_PARTICIPANTS, "participantCount");
            List<ParticipantView> participants = new ArrayList<>(participantCount);
            for (int i = 0; i < participantCount; i++) {
                participants.add(
                        new ParticipantView(
                                readUuid(in),
                                readStr(in, bais),
                                in.readFloat(),
                                readStr(in, bais),
                                in.readInt(),
                                in.readBoolean(),
                                readStr(in, bais)));
            }

            int entryCount = readCount(in, MAX_ENTRIES, "entryCount");
            List<EntryView> entries = new ArrayList<>(entryCount);
            for (int i = 0; i < entryCount; i++) {
                String id = readStr(in, bais);
                String tier = readStr(in, bais);
                String displayName = readStr(in, bais);
                String iconMaterialKey = readStr(in, bais);
                boolean enchantedGlint = in.readBoolean();
                int coins = in.readInt();
                int proofs = in.readInt();
                String ticketRarity = readStr(in, bais);
                int ticketCount = in.readInt();
                int combatSkillRollTier = in.readInt();
                int loreCount = readCount(in, MAX_LORE_LINES, "loreLines");
                List<String> loreLines = new ArrayList<>(loreCount);
                for (int j = 0; j < loreCount; j++) {
                    loreLines.add(readStr(in, bais));
                }
                boolean hasWinner = in.readBoolean();
                UUID confirmedWinnerId = hasWinner ? readUuid(in) : null;
                String confirmedWinnerName = hasWinner ? readStr(in, bais) : "";
                entries.add(
                        new EntryView(
                                id,
                                tier,
                                displayName,
                                iconMaterialKey,
                                enchantedGlint,
                                coins,
                                proofs,
                                ticketRarity,
                                ticketCount,
                                combatSkillRollTier,
                                loreLines,
                                confirmedWinnerId,
                                confirmedWinnerName));
            }

            boolean hasActiveBattle = in.readBoolean();
            BattleView activeBattle = null;
            if (hasActiveBattle) {
                long battleSeed = in.readLong();
                String contestedEntryId = readStr(in, bais);
                int battleIndex = in.readInt();
                int totalBattles = in.readInt();
                int durationMs = in.readInt();
                int elapsedMs = in.readInt();
                List<UUID> contenderIds = readUuidList(in, MAX_CONTENDERS, "contenderIds");
                List<UUID> eliminationOrder = readUuidList(in, MAX_CONTENDERS, "eliminationOrder");
                activeBattle =
                        new BattleView(
                                battleSeed,
                                contestedEntryId,
                                battleIndex,
                                totalBattles,
                                durationMs,
                                elapsedMs,
                                contenderIds,
                                eliminationOrder);
            }

            boolean hasResult = in.readBoolean();
            ResultView result = null;
            if (hasResult) {
                String headline = readStr(in, bais);
                boolean viewerLostAnyBattle = in.readBoolean();
                int consolationCoinsGranted = in.readInt();
                int consolationProofsGranted = in.readInt();
                int outcomeCount = readCount(in, MAX_OUTCOMES, "outcomes");
                List<OutcomeRow> outcomes = new ArrayList<>(outcomeCount);
                for (int i = 0; i < outcomeCount; i++) {
                    outcomes.add(
                            new OutcomeRow(
                                    readStr(in, bais),
                                    readStr(in, bais),
                                    readStr(in, bais),
                                    readStr(in, bais),
                                    readUuid(in),
                                    readStr(in, bais)));
                }
                result =
                        new ResultView(
                                headline,
                                viewerLostAnyBattle,
                                consolationCoinsGranted,
                                consolationProofsGranted,
                                outcomes);
            }

            return new KomaSnapshot(
                    open,
                    encounterId,
                    title,
                    sourceKind,
                    phase,
                    soloDraft,
                    remainingSeconds,
                    totalPhaseSeconds,
                    consolationCoins,
                    consolationProofs,
                    viewerId,
                    viewerChoiceEntryId,
                    viewerConfirmed,
                    participants,
                    entries,
                    activeBattle,
                    result);
        } catch (IOException ex) {
            throw new IllegalArgumentException("koma_s2c decode failed", ex);
        }
    }
    public static byte[] encodeActionC2S(KomaAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid koma_c2s action: " + action);
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(96);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(C2S_MAGIC);
            out.writeByte(PROTOCOL_VERSION);
            writeStr(out, action.encounterId());
            writeStr(out, action.verb());
            writeStr(out, action.entryId());
            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_PACKET_BYTES) {
                throw new IllegalArgumentException("koma_c2s exceeds max bytes: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("koma_c2s encode failed", ex);
        }
    }

    public static KomaAction decodeActionC2S(byte[] data) {
        if (data == null || data.length < HEADER_BYTES || data.length > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException("invalid koma_c2s length");
        }
        try {
            ByteArrayInputStream bais = new ByteArrayInputStream(data);
            DataInputStream in = new DataInputStream(bais);
            int magic = in.readInt();
            if (magic != C2S_MAGIC) {
                throw new IllegalArgumentException("bad koma_c2s magic: 0x" + Integer.toHexString(magic));
            }
            int ver = in.readUnsignedByte();
            if (ver != PROTOCOL_VERSION) {
                throw new IllegalArgumentException("unsupported koma_c2s version: " + ver);
            }
            KomaAction action = new KomaAction(readStr(in, bais), readStr(in, bais), readStr(in, bais));
            if (!action.isValid()) {
                throw new IllegalArgumentException("invalid koma_c2s action: " + action);
            }
            return action;
        } catch (IOException ex) {
            throw new IllegalArgumentException("koma_c2s decode failed", ex);
        }
    }

    static void writeStr(DataOutputStream dos, String s) throws IOException {
        String safe = s == null ? "" : s;
        byte[] bytes = safe.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STR_BYTES) {
            int end = MAX_STR_BYTES;
            while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
                end--;
            }
            bytes = Arrays.copyOf(bytes, end);
        }
        dos.writeShort(bytes.length);
        dos.write(bytes);
    }

    static String readStr(DataInputStream dis, ByteArrayInputStream bais) throws IOException {
        int len = dis.readUnsignedShort();
        int remaining = bais.available();
        if (len > remaining) {
            throw new IllegalArgumentException(
                    "string length " + len + " exceeds remaining bytes " + remaining);
        }
        byte[] buf = new byte[len];
        dis.readFully(buf);
        return new String(buf, StandardCharsets.UTF_8);
    }

    private static int readCount(DataInputStream in, int max, String field) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > max) {
            throw new IllegalArgumentException(field + " out of range [0.." + max + "]: " + count);
        }
        return count;
    }

    private static void writeUuid(DataOutputStream out, UUID id) throws IOException {
        UUID safe = id == null ? KomaSnapshot.ZERO_UUID : id;
        out.writeLong(safe.getMostSignificantBits());
        out.writeLong(safe.getLeastSignificantBits());
    }

    private static UUID readUuid(DataInputStream in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }

    private static void writeUuidList(DataOutputStream out, List<UUID> list, int max, String field)
            throws IOException {
        List<UUID> src = list == null ? List.of() : list;
        if (src.size() > max) {
            throw new IllegalArgumentException(field + " exceeds " + max);
        }
        out.writeInt(src.size());
        for (UUID id : src) {
            writeUuid(out, id);
        }
    }

    private static List<UUID> readUuidList(DataInputStream in, int max, String field)
            throws IOException {
        int count = readCount(in, max, field);
        List<UUID> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(readUuid(in));
        }
        return List.copyOf(list);
    }
}

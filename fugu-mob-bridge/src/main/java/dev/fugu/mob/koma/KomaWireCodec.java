package dev.fugu.mob.koma;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Pure-Java big-endian binary codec for Koma Battle Companion UI:
 * <ul>
 *   <li>S2C {@code fugu:koma_s2c} ({@code FKM1} v1) — full encounter/battle/result snapshot
 *   <li>C2S {@code fugu:koma_c2s} ({@code FKA1} v1) — player selection and mode actions
 * </ul>
 */
public final class KomaWireCodec {
    public static final String S2C_CHANNEL = "fugu:koma_s2c";
    public static final String C2S_CHANNEL = "fugu:koma_c2s";
    public static final int MAX_PACKET_BYTES = 262_144;
    public static final int PROTOCOL_VERSION = 1;
    public static final int S2C_MAGIC = 0x464B4D31; // "FKM1"
    public static final int C2S_MAGIC = 0x464B4131; // "FKA1"

    public static final int MAX_PARTICIPANTS = 128;
    public static final int MAX_ENTRIES = 128;
    public static final int MAX_LORE_LINES_WIRE = 32;
    public static final int MAX_LORE_LINES_EXPORT = 16;
    public static final int MAX_CONTENDERS = 64;
    public static final int MAX_OUTCOMES = 128;
    private static final int MAX_STR_BYTES = 65_535;
    private static final UUID ZERO_UUID = new UUID(0L, 0L);

    public record ParticipantView(
            UUID playerId,
            String name,
            float weight,
            String mvpLabel,
            int colorIndex,
            boolean confirmed,
            String choiceEntryId) {
        public ParticipantView {
            playerId = playerId == null ? ZERO_UUID : playerId;
            name = name == null ? "" : name;
            mvpLabel = mvpLabel == null ? "" : mvpLabel;
            choiceEntryId = choiceEntryId == null ? "" : choiceEntryId;
        }
    }

    public record EntryView(
            String id,
            String tier,
            String displayName,
            String iconMaterialKey,
            boolean enchantedGlint,
            int coins,
            int proofs,
            String ticketRarity,
            int ticketCount,
            int combatSkillRollTier,
            List<String> loreLines,
            boolean hasWinner,
            UUID winnerId,
            String winnerName) {
        public EntryView {
            id = id == null ? "" : id;
            tier = tier == null ? "" : tier;
            displayName = displayName == null ? "" : displayName;
            iconMaterialKey =
                    (iconMaterialKey == null || iconMaterialKey.isBlank())
                            ? "minecraft:chest"
                            : iconMaterialKey;
            ticketRarity = ticketRarity == null ? "" : ticketRarity;
            loreLines = loreLines == null ? List.of() : List.copyOf(loreLines);
            if (!hasWinner) {
                winnerId = null;
                winnerName = "";
            } else {
                winnerId = winnerId == null ? ZERO_UUID : winnerId;
                winnerName = winnerName == null ? "" : winnerName;
            }
        }
    }

    public record ActiveBattleView(
            long battleSeed,
            String contestedEntryId,
            int battleIndex,
            int totalBattles,
            int durationMs,
            int elapsedMs,
            List<UUID> contenders,
            List<UUID> eliminationOrder) {
        public ActiveBattleView {
            contestedEntryId = contestedEntryId == null ? "" : contestedEntryId;
            contenders = contenders == null ? List.of() : List.copyOf(contenders);
            eliminationOrder =
                    eliminationOrder == null ? List.of() : List.copyOf(eliminationOrder);
        }
    }

    public record ResultOutcomeView(
            String entryId,
            String entryName,
            String tier,
            String iconMaterialKey,
            UUID winnerId,
            String winnerName) {
        public ResultOutcomeView {
            entryId = entryId == null ? "" : entryId;
            entryName = entryName == null ? "" : entryName;
            tier = tier == null ? "" : tier;
            iconMaterialKey =
                    (iconMaterialKey == null || iconMaterialKey.isBlank())
                            ? "minecraft:chest"
                            : iconMaterialKey;
            winnerId = winnerId == null ? ZERO_UUID : winnerId;
            winnerName = winnerName == null ? "" : winnerName;
        }
    }

    public record ResultView(
            String headline,
            boolean viewerLostAnyBattle,
            int consolationCoinsGranted,
            int consolationProofsGranted,
            List<ResultOutcomeView> outcomes) {
        public ResultView {
            headline = headline == null ? "" : headline;
            outcomes = outcomes == null ? List.of() : List.copyOf(outcomes);
        }
    }

    public record KomaSnapshot(
            boolean open,
            String encounterId,
            String title,
            String sourceKind,
            String phase,
            boolean soloDraft,
            int remainingSeconds,
            int totalPhaseSeconds,
            int consolationCoins,
            int consolationProofs,
            UUID viewerId,
            String viewerChoiceEntryId,
            boolean viewerConfirmed,
            List<ParticipantView> participants,
            List<EntryView> entries,
            ActiveBattleView activeBattle,
            ResultView result) {
        public KomaSnapshot {
            encounterId = encounterId == null ? "" : encounterId;
            title = title == null ? "" : title;
            sourceKind = sourceKind == null ? "" : sourceKind;
            phase = phase == null ? "SELECTING" : phase;
            viewerId = viewerId == null ? ZERO_UUID : viewerId;
            viewerChoiceEntryId = viewerChoiceEntryId == null ? "" : viewerChoiceEntryId;
            participants = participants == null ? List.of() : List.copyOf(participants);
            entries = entries == null ? List.of() : List.copyOf(entries);
        }
    }

    public record Action(String encounterId, String verb, String entryId) {
        public Action {
            encounterId = encounterId == null ? "" : encounterId;
            verb = verb == null ? "" : verb;
            entryId = entryId == null ? "" : entryId;
        }
    }

    private KomaWireCodec() {}

    /** Strips legacy {@code §} formatting/color codes (including {@code §x} hex sequences). */
    public static String stripSectionColors(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        int len = raw.length();
        StringBuilder sb = null;
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c == '§') {
                if (sb == null) {
                    sb = new StringBuilder(len);
                    sb.append(raw, 0, i);
                }
                if (i + 1 < len) {
                    i++;
                }
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb == null ? raw : sb.toString();
    }

    /** Computes a deterministic 64-bit battle seed for 60fps Companion arena physics. */
    public static long computeBattleSeed(String encounterId, String entryId, int battleIndex) {
        String input =
                (encounterId == null ? "" : encounterId)
                        + "|"
                        + (entryId == null ? "" : entryId)
                        + "|"
                        + battleIndex;
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] digest = sha256.digest(input.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.wrap(digest).getLong();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static byte[] encodeSnapshotS2C(KomaSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        if (snapshot.participants().size() > MAX_PARTICIPANTS) {
            throw new IllegalArgumentException(
                    "participantCount exceeds max: " + snapshot.participants().size());
        }
        if (snapshot.entries().size() > MAX_ENTRIES) {
            throw new IllegalArgumentException(
                    "entryCount exceeds max: " + snapshot.entries().size());
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(S2C_MAGIC);
            dos.writeByte(PROTOCOL_VERSION);
            dos.writeBoolean(snapshot.open());
            writeStr(dos, snapshot.encounterId());
            writeStr(dos, stripSectionColors(snapshot.title()));
            writeStr(dos, snapshot.sourceKind());
            writeStr(dos, snapshot.phase());
            dos.writeBoolean(snapshot.soloDraft());
            dos.writeInt(snapshot.remainingSeconds());
            dos.writeInt(snapshot.totalPhaseSeconds());
            dos.writeInt(snapshot.consolationCoins());
            dos.writeInt(snapshot.consolationProofs());
            writeUuid(dos, snapshot.viewerId());
            writeStr(dos, snapshot.viewerChoiceEntryId());
            dos.writeBoolean(snapshot.viewerConfirmed());

            List<ParticipantView> participants = snapshot.participants();
            dos.writeInt(participants.size());
            for (ParticipantView p : participants) {
                if (p == null) {
                    throw new IllegalArgumentException("participant must not be null");
                }
                writeUuid(dos, p.playerId());
                writeStr(dos, stripSectionColors(p.name()));
                dos.writeFloat(p.weight());
                writeStr(dos, stripSectionColors(p.mvpLabel()));
                dos.writeInt(p.colorIndex());
                dos.writeBoolean(p.confirmed());
                writeStr(dos, p.choiceEntryId());
            }

            List<EntryView> entries = snapshot.entries();
            dos.writeInt(entries.size());
            for (EntryView e : entries) {
                if (e == null) {
                    throw new IllegalArgumentException("entry must not be null");
                }
                writeStr(dos, e.id());
                writeStr(dos, e.tier());
                writeStr(dos, stripSectionColors(e.displayName()));
                writeStr(dos, e.iconMaterialKey());
                dos.writeBoolean(e.enchantedGlint());
                dos.writeInt(e.coins());
                dos.writeInt(e.proofs());
                writeStr(dos, e.ticketRarity());
                dos.writeInt(e.ticketCount());
                dos.writeInt(e.combatSkillRollTier());
                List<String> lore = e.loreLines();
                if (lore.size() > MAX_LORE_LINES_WIRE) {
                    throw new IllegalArgumentException(
                            "loreCount exceeds max: " + lore.size());
                }
                dos.writeInt(lore.size());
                for (String line : lore) {
                    writeStr(dos, stripSectionColors(line));
                }
                dos.writeBoolean(e.hasWinner());
                if (e.hasWinner()) {
                    writeUuid(dos, e.winnerId());
                    writeStr(dos, stripSectionColors(e.winnerName()));
                }
            }

            ActiveBattleView battle = snapshot.activeBattle();
            dos.writeBoolean(battle != null);
            if (battle != null) {
                if (battle.contenders().size() > MAX_CONTENDERS) {
                    throw new IllegalArgumentException(
                            "contenderCount exceeds max: " + battle.contenders().size());
                }
                if (battle.eliminationOrder().size() > MAX_CONTENDERS) {
                    throw new IllegalArgumentException(
                            "elimCount exceeds max: " + battle.eliminationOrder().size());
                }
                dos.writeLong(battle.battleSeed());
                writeStr(dos, battle.contestedEntryId());
                dos.writeInt(battle.battleIndex());
                dos.writeInt(battle.totalBattles());
                dos.writeInt(battle.durationMs());
                dos.writeInt(battle.elapsedMs());
                dos.writeInt(battle.contenders().size());
                for (UUID id : battle.contenders()) {
                    writeUuid(dos, id);
                }
                dos.writeInt(battle.eliminationOrder().size());
                for (UUID id : battle.eliminationOrder()) {
                    writeUuid(dos, id);
                }
            }

            ResultView result = snapshot.result();
            dos.writeBoolean(result != null);
            if (result != null) {
                if (result.outcomes().size() > MAX_OUTCOMES) {
                    throw new IllegalArgumentException(
                            "outcomeCount exceeds max: " + result.outcomes().size());
                }
                writeStr(dos, stripSectionColors(result.headline()));
                dos.writeBoolean(result.viewerLostAnyBattle());
                dos.writeInt(result.consolationCoinsGranted());
                dos.writeInt(result.consolationProofsGranted());
                dos.writeInt(result.outcomes().size());
                for (ResultOutcomeView outcome : result.outcomes()) {
                    if (outcome == null) {
                        throw new IllegalArgumentException("outcome must not be null");
                    }
                    writeStr(dos, outcome.entryId());
                    writeStr(dos, stripSectionColors(outcome.entryName()));
                    writeStr(dos, outcome.tier());
                    writeStr(dos, outcome.iconMaterialKey());
                    writeUuid(dos, outcome.winnerId());
                    writeStr(dos, stripSectionColors(outcome.winnerName()));
                }
            }

            dos.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_PACKET_BYTES) {
                throw new IllegalArgumentException(
                        "koma_s2c exceeds max bytes: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("koma_s2c encode failed", ex);
        }
    }

    public static KomaSnapshot decodeSnapshotS2C(byte[] data) {
        if (data == null || data.length < 5 || data.length > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException(
                    "invalid koma_s2c length: " + (data == null ? -1 : data.length));
        }
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            int magic = dis.readInt();
            if (magic != S2C_MAGIC) {
                throw new IllegalArgumentException("bad koma_s2c magic");
            }
            int ver = dis.readUnsignedByte();
            if (ver != PROTOCOL_VERSION) {
                throw new IllegalArgumentException("unsupported koma_s2c version: " + ver);
            }
            boolean open = dis.readBoolean();
            String encounterId = readStr(dis);
            String title = readStr(dis);
            String sourceKind = readStr(dis);
            String phase = readStr(dis);
            boolean soloDraft = dis.readBoolean();
            int remainingSeconds = dis.readInt();
            int totalPhaseSeconds = dis.readInt();
            int consolationCoins = dis.readInt();
            int consolationProofs = dis.readInt();
            UUID viewerId = readUuid(dis);
            String viewerChoiceEntryId = readStr(dis);
            boolean viewerConfirmed = dis.readBoolean();

            int participantCount = readBoundedCount(dis, MAX_PARTICIPANTS, "participantCount");
            List<ParticipantView> participants = new ArrayList<>(participantCount);
            for (int i = 0; i < participantCount; i++) {
                UUID pid = readUuid(dis);
                String name = readStr(dis);
                float weight = dis.readFloat();
                String mvpLabel = readStr(dis);
                int colorIndex = dis.readInt();
                boolean confirmed = dis.readBoolean();
                String choiceEntryId = readStr(dis);
                participants.add(
                        new ParticipantView(
                                pid,
                                name,
                                weight,
                                mvpLabel,
                                colorIndex,
                                confirmed,
                                choiceEntryId));
            }

            int entryCount = readBoundedCount(dis, MAX_ENTRIES, "entryCount");
            List<EntryView> entries = new ArrayList<>(entryCount);
            for (int i = 0; i < entryCount; i++) {
                String id = readStr(dis);
                String tier = readStr(dis);
                String displayName = readStr(dis);
                String iconMaterialKey = readStr(dis);
                boolean enchantedGlint = dis.readBoolean();
                int coins = dis.readInt();
                int proofs = dis.readInt();
                String ticketRarity = readStr(dis);
                int ticketCount = dis.readInt();
                int combatSkillRollTier = dis.readInt();
                int loreCount = readBoundedCount(dis, MAX_LORE_LINES_WIRE, "loreCount");
                List<String> loreLines = new ArrayList<>(loreCount);
                for (int j = 0; j < loreCount; j++) {
                    loreLines.add(readStr(dis));
                }
                boolean hasWinner = dis.readBoolean();
                UUID winnerId = null;
                String winnerName = "";
                if (hasWinner) {
                    winnerId = readUuid(dis);
                    winnerName = readStr(dis);
                }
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
                                hasWinner,
                                winnerId,
                                winnerName));
            }

            ActiveBattleView activeBattle = null;
            if (dis.readBoolean()) {
                long battleSeed = dis.readLong();
                String contestedEntryId = readStr(dis);
                int battleIndex = dis.readInt();
                int totalBattles = dis.readInt();
                int durationMs = dis.readInt();
                int elapsedMs = dis.readInt();
                int contenderCount = readBoundedCount(dis, MAX_CONTENDERS, "contenderCount");
                List<UUID> contenders = new ArrayList<>(contenderCount);
                for (int i = 0; i < contenderCount; i++) {
                    contenders.add(readUuid(dis));
                }
                int elimCount = readBoundedCount(dis, MAX_CONTENDERS, "elimCount");
                List<UUID> elims = new ArrayList<>(elimCount);
                for (int i = 0; i < elimCount; i++) {
                    elims.add(readUuid(dis));
                }
                activeBattle =
                        new ActiveBattleView(
                                battleSeed,
                                contestedEntryId,
                                battleIndex,
                                totalBattles,
                                durationMs,
                                elapsedMs,
                                contenders,
                                elims);
            }

            ResultView result = null;
            if (dis.readBoolean()) {
                String headline = readStr(dis);
                boolean viewerLostAnyBattle = dis.readBoolean();
                int consolationCoinsGranted = dis.readInt();
                int consolationProofsGranted = dis.readInt();
                int outcomeCount = readBoundedCount(dis, MAX_OUTCOMES, "outcomeCount");
                List<ResultOutcomeView> outcomes = new ArrayList<>(outcomeCount);
                for (int i = 0; i < outcomeCount; i++) {
                    String entryId = readStr(dis);
                    String entryName = readStr(dis);
                    String tier = readStr(dis);
                    String iconMaterialKey = readStr(dis);
                    UUID winnerId = readUuid(dis);
                    String winnerName = readStr(dis);
                    outcomes.add(
                            new ResultOutcomeView(
                                    entryId,
                                    entryName,
                                    tier,
                                    iconMaterialKey,
                                    winnerId,
                                    winnerName));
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
        } catch (EOFException ex) {
            throw new IllegalArgumentException("truncated koma_s2c packet", ex);
        } catch (IOException ex) {
            throw new IllegalArgumentException("koma_s2c decode failed", ex);
        }
    }

    public static byte[] encodeActionC2S(Action action) {
        if (action == null) {
            throw new IllegalArgumentException("action must not be null");
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(96);
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(C2S_MAGIC);
            dos.writeByte(PROTOCOL_VERSION);
            writeStr(dos, action.encounterId());
            String verb = action.verb() == null ? "" : action.verb().trim().toUpperCase(Locale.ROOT);
            writeStr(dos, verb);
            writeStr(dos, "SELECT".equals(verb) ? action.entryId() : "");
            dos.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_PACKET_BYTES) {
                throw new IllegalArgumentException(
                        "koma_c2s exceeds max bytes: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("koma_c2s encode failed", ex);
        }
    }

    public static Action decodeActionC2S(byte[] data) {
        if (data == null || data.length < 5 || data.length > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException(
                    "invalid koma_c2s length: " + (data == null ? -1 : data.length));
        }
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data))) {
            int magic = dis.readInt();
            if (magic != C2S_MAGIC) {
                throw new IllegalArgumentException("bad koma_c2s magic");
            }
            int ver = dis.readUnsignedByte();
            if (ver != PROTOCOL_VERSION) {
                throw new IllegalArgumentException("unsupported koma_c2s version: " + ver);
            }
            String encounterId = readStr(dis);
            String verb = readStr(dis);
            String entryId = readStr(dis);
            return new Action(encounterId, verb, entryId);
        } catch (EOFException ex) {
            throw new IllegalArgumentException("truncated koma_c2s packet", ex);
        } catch (IOException ex) {
            throw new IllegalArgumentException("koma_c2s decode failed", ex);
        }
    }

    static void writeStr(DataOutputStream dos, String s) throws IOException {
        if (s == null || s.isEmpty()) {
            dos.writeShort(0);
            return;
        }
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STR_BYTES) {
            bytes = clampUtf8Bytes(s, MAX_STR_BYTES);
        }
        dos.writeShort(bytes.length);
        dos.write(bytes);
    }

    static String readStr(DataInputStream dis) throws IOException {
        int len = dis.readUnsignedShort();
        if (len > MAX_PACKET_BYTES || len > dis.available()) {
            throw new IllegalArgumentException("string length out of bounds: " + len);
        }
        if (len == 0) {
            return "";
        }
        byte[] buf = new byte[len];
        dis.readFully(buf);
        return new String(buf, StandardCharsets.UTF_8);
    }

    private static byte[] clampUtf8Bytes(String s, int maxBytes) {
        int lo = 0;
        int hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            int end = mid;
            if (end > 0 && end < s.length() && Character.isHighSurrogate(s.charAt(end - 1))) {
                end--;
            }
            byte[] candidate = s.substring(0, end).getBytes(StandardCharsets.UTF_8);
            if (candidate.length <= maxBytes) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        int end = lo;
        if (end > 0 && end < s.length() && Character.isHighSurrogate(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end).getBytes(StandardCharsets.UTF_8);
    }

    private static void writeUuid(DataOutputStream dos, UUID id) throws IOException {
        UUID safe = id == null ? ZERO_UUID : id;
        dos.writeLong(safe.getMostSignificantBits());
        dos.writeLong(safe.getLeastSignificantBits());
    }

    private static UUID readUuid(DataInputStream dis) throws IOException {
        long most = dis.readLong();
        long least = dis.readLong();
        return new UUID(most, least);
    }

    private static int readBoundedCount(DataInputStream dis, int max, String field)
            throws IOException {
        int count = dis.readInt();
        if (count < 0 || count > max) {
            throw new IllegalArgumentException(field + " out of range [0.." + max + "]: " + count);
        }
        return count;
    }
}

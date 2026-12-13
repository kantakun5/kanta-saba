package dev.fugu.companion.client.lounge;

import dev.fugu.companion.client.lounge.LifeGameSnapshot.NodeView;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.OptionView;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.SeatView;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-Java binary codec for {@code fugu:lounge_life_s2c} ({@code FLL1} v1) and
 * {@code fugu:lounge_life_c2s} ({@code FLB1} v1).
 */
public final class LifeGameProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:lounge_life_s2c";
    public static final String C2S_CHANNEL = "fugu:lounge_life_c2s";
    public static final int S2C_MAGIC = 0x464C4C31; // "FLL1"
    public static final int C2S_MAGIC = 0x464C4231; // "FLB1"
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int MAX_S2C_BYTES = 65_536;
    public static final int MAX_C2S_BYTES = 4_096;

    public static final int MAX_STR_BYTES = 2_048;
    public static final int MAX_STR_CHARS = 512;
    public static final int MAX_NODES = 128;
    public static final int MAX_NEXT_IDS = 4;
    public static final int MAX_SEATS = 6;
    public static final int MAX_PETS = 4;
    public static final int MAX_OPTIONS = 16;
    public static final int MAX_LOGS = 12;
    public static final int MAX_MOVED_PATH = 16;

    private LifeGameProtocolCodec() {}

    public static byte[] encodeSnapshotS2C(LifeGameSnapshot s) {
        if (s == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        if (s.nodesIncluded() && s.nodes().size() > MAX_NODES) {
            throw new IllegalArgumentException("nodes exceeds " + MAX_NODES);
        }
        if (s.seats().size() > MAX_SEATS) {
            throw new IllegalArgumentException("seats exceeds " + MAX_SEATS);
        }
        if (s.options().size() > MAX_OPTIONS) {
            throw new IllegalArgumentException("options exceeds " + MAX_OPTIONS);
        }
        if (s.logs().size() > MAX_LOGS) {
            throw new IllegalArgumentException("logs exceeds " + MAX_LOGS);
        }
        if (s.movedPathNodeIds().size() > MAX_MOVED_PATH) {
            throw new IllegalArgumentException("movedPathNodeIds exceeds " + MAX_MOVED_PATH);
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(S2C_MAGIC);
            out.writeByte(PROTOCOL_VERSION);
            out.writeBoolean(s.open());
            writeStr(out, s.installId());
            writeStr(out, s.title());
            writeStr(out, s.feltTheme());
            out.writeBoolean(s.owner());
            writeStr(out, s.course());
            out.writeInt(s.rateTier());
            out.writeLong(s.capMinor());
            out.writeBoolean(s.effectiveFree());
            writeStr(out, s.phase());
            out.writeLong(s.matchGeneration());
            out.writeLong(s.stateVersion());
            out.writeLong(s.turnSeq());
            out.writeInt(s.currentSeatIndex());
            out.writeInt(s.viewerSeatIndex());
            out.writeBoolean(s.viewerInConfirmedMatch());
            out.writeInt(s.revealedRoll());
            out.writeInt(s.spinElapsedTicks());
            out.writeInt(s.spinTotalTicks());
            out.writeLong(s.spinSeed());
            out.writeInt(s.turnSecondsRemaining());
            out.writeBoolean(s.fastBotMode());
            out.writeBoolean(s.canStart());
            out.writeBoolean(s.canSpin());
            out.writeBoolean(s.canPredictHighLow());
            out.writeLong(s.nextPredictTurnSeq());
            out.writeLong(s.playerBalanceMinor());
            writeStr(out, s.statusBanner());
            out.writeInt(s.statusBannerSeq());
            writeStr(out, s.lastEventKind());
            writeStr(out, s.lastEventSummary());
            out.writeLong(s.lastEventCashDelta());
            out.writeInt(s.boardRevision());
            out.writeBoolean(s.nodesIncluded());

            if (s.nodesIncluded()) {
                List<NodeView> nodes = s.nodes();
                out.writeShort(nodes.size());
                for (NodeView node : nodes) {
                    if (node == null) {
                        throw new IllegalArgumentException("node must not be null");
                    }
                    if (node.nextIds().size() > MAX_NEXT_IDS) {
                        throw new IllegalArgumentException("nextIds exceeds " + MAX_NEXT_IDS);
                    }
                    writeStr(out, node.id());
                    out.writeFloat(node.u());
                    out.writeFloat(node.v());
                    writeStr(out, node.kind());
                    writeStr(out, node.label());
                    writeStr(out, node.tooltip());
                    out.writeByte(node.nextIds().size());
                    for (String nextId : node.nextIds()) {
                        writeStr(out, nextId);
                    }
                }
            }

            List<SeatView> seats = s.seats();
            out.writeByte(seats.size());
            for (SeatView seat : seats) {
                if (seat == null) {
                    throw new IllegalArgumentException("seat must not be null");
                }
                if (seat.petNames().size() > MAX_PETS) {
                    throw new IllegalArgumentException("petNames exceeds " + MAX_PETS);
                }
                out.writeByte(seat.seatIndex());
                out.writeBoolean(seat.occupied());
                out.writeBoolean(seat.human());
                out.writeBoolean(seat.bot());
                writeStr(out, seat.personality());
                writeStr(out, seat.name());
                writeStr(out, seat.colorKey());
                out.writeBoolean(seat.ready());
                out.writeBoolean(seat.connected());
                out.writeBoolean(seat.forfeited());
                out.writeBoolean(seat.finished());
                out.writeByte(seat.finishRank());
                writeStr(out, seat.nodeId());
                out.writeLong(seat.cash());
                out.writeInt(seat.promissoryNotes());
                writeStr(out, seat.jobId());
                writeStr(out, seat.jobLabel());
                writeStr(out, seat.jobRank());
                out.writeBoolean(seat.hasPartner());
                out.writeByte(seat.childrenCount());
                out.writeByte(seat.petNames().size());
                for (String petName : seat.petNames()) {
                    writeStr(out, petName);
                }
                out.writeByte(seat.pinCount());
                out.writeLong(seat.assetsValue());
                out.writeLong(seat.netWorth());
                out.writeLong(seat.estimatedCoinDeltaMinor());
                out.writeLong(seat.settledCoinDeltaMinor());
                out.writeBoolean(seat.hasPrediction());
                out.writeBoolean(seat.predictionHigh());
            }

            List<OptionView> options = s.options();
            out.writeByte(options.size());
            for (OptionView opt : options) {
                if (opt == null) {
                    throw new IllegalArgumentException("option must not be null");
                }
                out.writeInt(opt.index());
                writeStr(out, opt.id());
                writeStr(out, opt.title());
                writeStr(out, opt.subtitle());
                out.writeLong(opt.costOrReward());
                out.writeBoolean(opt.enabled());
            }

            List<String> logs = s.logs();
            out.writeByte(logs.size());
            for (String line : logs) {
                writeStr(out, line);
            }

            List<String> moved = s.movedPathNodeIds();
            out.writeByte(moved.size());
            for (String nodeId : moved) {
                writeStr(out, nodeId);
            }

            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_S2C_BYTES) {
                throw new IllegalArgumentException(
                        "lounge_life_s2c exceeds max bytes: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("lounge_life_s2c encode failed", ex);
        }
    }

    public static LifeGameSnapshot decodeSnapshotS2C(byte[] data) {
        if (data == null || data.length < HEADER_BYTES || data.length > MAX_S2C_BYTES) {
            throw new IllegalArgumentException("invalid lounge_life_s2c length");
        }
        try {
            ByteArrayInputStream bais = new ByteArrayInputStream(data);
            DataInputStream in = new DataInputStream(bais);
            int magic = in.readInt();
            if (magic != S2C_MAGIC) {
                throw new IllegalArgumentException(
                        "bad lounge_life_s2c magic: 0x" + Integer.toHexString(magic));
            }
            int ver = in.readUnsignedByte();
            if (ver != PROTOCOL_VERSION) {
                throw new IllegalArgumentException(
                        "unsupported lounge_life_s2c version: " + ver);
            }

            boolean open = in.readBoolean();
            String installId = readStr(in, bais, MAX_STR_CHARS);
            String title = readStr(in, bais, MAX_STR_CHARS);
            String feltTheme = readStr(in, bais, MAX_STR_CHARS);
            boolean owner = in.readBoolean();
            String course = readStr(in, bais, MAX_STR_CHARS);
            int rateTier = requireRange(in.readInt(), 0, 4, "rateTier");
            long capMinor = in.readLong();
            if (capMinor < 0L) {
                throw new IllegalArgumentException("negative capMinor: " + capMinor);
            }
            boolean effectiveFree = in.readBoolean();
            String phase = readStr(in, bais, MAX_STR_CHARS);
            long matchGeneration = in.readLong();
            long stateVersion = in.readLong();
            long turnSeq = in.readLong();
            int currentSeatIndex = requireRange(in.readInt(), -1, 5, "currentSeatIndex");
            int viewerSeatIndex = requireRange(in.readInt(), -1, 5, "viewerSeatIndex");
            boolean viewerInConfirmedMatch = in.readBoolean();
            int revealedRoll = requireRange(in.readInt(), 0, 10, "revealedRoll");
            int spinElapsedTicks = in.readInt();
            if (spinElapsedTicks < 0) {
                throw new IllegalArgumentException("negative spinElapsedTicks: " + spinElapsedTicks);
            }
            int spinTotalTicks = in.readInt();
            if (spinTotalTicks < 0) {
                throw new IllegalArgumentException("negative spinTotalTicks: " + spinTotalTicks);
            }
            long spinSeed = in.readLong();
            int turnSecondsRemaining = in.readInt();
            if (turnSecondsRemaining < 0) {
                throw new IllegalArgumentException(
                        "negative turnSecondsRemaining: " + turnSecondsRemaining);
            }
            boolean fastBotMode = in.readBoolean();
            boolean canStart = in.readBoolean();
            boolean canSpin = in.readBoolean();
            boolean canPredictHighLow = in.readBoolean();
            long nextPredictTurnSeq = in.readLong();
            long playerBalanceMinor = in.readLong();
            String statusBanner = readStr(in, bais, MAX_STR_CHARS);
            int statusBannerSeq = in.readInt();
            String lastEventKind = readStr(in, bais, MAX_STR_CHARS);
            String lastEventSummary = readStr(in, bais, MAX_STR_CHARS);
            long lastEventCashDelta = in.readLong();
            int boardRevision = in.readInt();
            if (boardRevision < 0) {
                throw new IllegalArgumentException("negative boardRevision: " + boardRevision);
            }
            boolean nodesIncluded = in.readBoolean();

            List<NodeView> nodes;
            if (nodesIncluded) {
                int nodeCount = readBoundedCount(in.readShort(), MAX_NODES, "nodeCount");
                List<NodeView> nodeList = new ArrayList<>(nodeCount);
                for (int i = 0; i < nodeCount; i++) {
                    String id = readStr(in, bais, MAX_STR_CHARS);
                    float u = in.readFloat();
                    float v = in.readFloat();
                    if (!Float.isFinite(u) || u < 0f || u > 1f || !Float.isFinite(v) || v < 0f || v > 1f) {
                        throw new IllegalArgumentException("invalid node uv: (" + u + "," + v + ")");
                    }
                    String kind = readStr(in, bais, MAX_STR_CHARS);
                    String label = readStr(in, bais, MAX_STR_CHARS);
                    String tooltip = readStr(in, bais, MAX_STR_CHARS);
                    int nextCount = readBoundedCount(in.readByte(), MAX_NEXT_IDS, "nextCount");
                    List<String> nextIds = new ArrayList<>(nextCount);
                    for (int n = 0; n < nextCount; n++) {
                        nextIds.add(readStr(in, bais, MAX_STR_CHARS));
                    }
                    nodeList.add(new NodeView(id, u, v, kind, label, tooltip, nextIds));
                }
                nodes = List.copyOf(nodeList);
            } else {
                nodes = List.of();
            }

            int seatCount = readBoundedCount(in.readByte(), MAX_SEATS, "seatCount");
            List<SeatView> seats = new ArrayList<>(seatCount);
            for (int i = 0; i < seatCount; i++) {
                int seatIndex = requireRange(in.readByte(), 0, 5, "seatIndex");
                boolean occupied = in.readBoolean();
                boolean human = in.readBoolean();
                boolean bot = in.readBoolean();
                String personality = readStr(in, bais, MAX_STR_CHARS);
                String name = readStr(in, bais, MAX_STR_CHARS);
                String colorKey = readStr(in, bais, MAX_STR_CHARS);
                boolean ready = in.readBoolean();
                boolean connected = in.readBoolean();
                boolean forfeited = in.readBoolean();
                boolean finished = in.readBoolean();
                int finishRank = requireRange(in.readByte(), 0, 6, "finishRank");
                String nodeId = readStr(in, bais, MAX_STR_CHARS);
                long cash = in.readLong();
                int promissoryNotes = in.readInt();
                if (promissoryNotes < 0) {
                    throw new IllegalArgumentException("negative promissoryNotes: " + promissoryNotes);
                }
                String jobId = readStr(in, bais, MAX_STR_CHARS);
                String jobLabel = readStr(in, bais, MAX_STR_CHARS);
                String jobRank = readStr(in, bais, MAX_STR_CHARS);
                boolean hasPartner = in.readBoolean();
                int childrenCount = requireRange(in.readByte(), 0, 2, "childrenCount");
                int petCount = readBoundedCount(in.readByte(), MAX_PETS, "petCount");
                List<String> petNames = new ArrayList<>(petCount);
                for (int p = 0; p < petCount; p++) {
                    petNames.add(readStr(in, bais, MAX_STR_CHARS));
                }
                int pinCount = requireRange(in.readByte(), 1, 6, "pinCount");
                long assetsValue = in.readLong();
                long netWorth = in.readLong();
                long estimatedCoinDeltaMinor = in.readLong();
                long settledCoinDeltaMinor = in.readLong();
                boolean hasPrediction = in.readBoolean();
                boolean predictionHigh = in.readBoolean();
                seats.add(
                        new SeatView(
                                seatIndex,
                                occupied,
                                human,
                                bot,
                                personality,
                                name,
                                colorKey,
                                ready,
                                connected,
                                forfeited,
                                finished,
                                finishRank,
                                nodeId,
                                cash,
                                promissoryNotes,
                                jobId,
                                jobLabel,
                                jobRank,
                                hasPartner,
                                childrenCount,
                                petNames,
                                pinCount,
                                assetsValue,
                                netWorth,
                                estimatedCoinDeltaMinor,
                                settledCoinDeltaMinor,
                                hasPrediction,
                                predictionHigh));
            }

            int optionCount = readBoundedCount(in.readByte(), MAX_OPTIONS, "optionCount");
            List<OptionView> options = new ArrayList<>(optionCount);
            for (int i = 0; i < optionCount; i++) {
                int index = in.readInt();
                if (index < 0) {
                    throw new IllegalArgumentException("negative option index: " + index);
                }
                String id = readStr(in, bais, MAX_STR_CHARS);
                String optTitle = readStr(in, bais, MAX_STR_CHARS);
                String subtitle = readStr(in, bais, MAX_STR_CHARS);
                long costOrReward = in.readLong();
                boolean enabled = in.readBoolean();
                options.add(new OptionView(index, id, optTitle, subtitle, costOrReward, enabled));
            }

            int logCount = readBoundedCount(in.readByte(), MAX_LOGS, "logCount");
            List<String> logs = new ArrayList<>(logCount);
            for (int i = 0; i < logCount; i++) {
                logs.add(readStr(in, bais, MAX_STR_CHARS));
            }

            int movedPathCount = readBoundedCount(in.readByte(), MAX_MOVED_PATH, "movedPathCount");
            List<String> movedPathNodeIds = new ArrayList<>(movedPathCount);
            for (int i = 0; i < movedPathCount; i++) {
                movedPathNodeIds.add(readStr(in, bais, MAX_STR_CHARS));
            }

            if (bais.available() != 0) {
                throw new IllegalArgumentException(
                        "trailing bytes in lounge_life_s2c: " + bais.available());
            }
            return new LifeGameSnapshot(
                    open,
                    installId,
                    title,
                    feltTheme,
                    owner,
                    course,
                    rateTier,
                    capMinor,
                    effectiveFree,
                    phase,
                    matchGeneration,
                    stateVersion,
                    turnSeq,
                    currentSeatIndex,
                    viewerSeatIndex,
                    viewerInConfirmedMatch,
                    revealedRoll,
                    spinElapsedTicks,
                    spinTotalTicks,
                    spinSeed,
                    turnSecondsRemaining,
                    fastBotMode,
                    canStart,
                    canSpin,
                    canPredictHighLow,
                    nextPredictTurnSeq,
                    playerBalanceMinor,
                    statusBanner,
                    statusBannerSeq,
                    lastEventKind,
                    lastEventSummary,
                    lastEventCashDelta,
                    boardRevision,
                    nodesIncluded,
                    nodes,
                    seats,
                    options,
                    logs,
                    movedPathNodeIds);
        } catch (IOException ex) {
            throw new IllegalArgumentException("lounge_life_s2c decode failed", ex);
        }
    }

    public static byte[] encodeActionC2S(LifeGameAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid lounge_life_c2s action: " + action);
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(C2S_MAGIC);
            out.writeByte(PROTOCOL_VERSION);
            out.writeByte(action.actionId());
            writeStr(out, action.installId());
            out.writeLong(action.matchGeneration());
            out.writeLong(action.expectedStateVersion());
            out.writeLong(action.expectedTurnSeq());
            out.writeInt(action.screenGeneration());
            out.writeInt(action.intArg());
            writeStr(out, action.strArg());
            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_C2S_BYTES) {
                throw new IllegalArgumentException(
                        "lounge_life_c2s exceeds max bytes: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("lounge_life_c2s encode failed", ex);
        }
    }

    public static LifeGameAction decodeActionC2S(byte[] data) {
        if (data == null || data.length < HEADER_BYTES || data.length > MAX_C2S_BYTES) {
            throw new IllegalArgumentException("invalid lounge_life_c2s length");
        }
        try {
            ByteArrayInputStream bais = new ByteArrayInputStream(data);
            DataInputStream in = new DataInputStream(bais);
            int magic = in.readInt();
            if (magic != C2S_MAGIC) {
                throw new IllegalArgumentException(
                        "bad lounge_life_c2s magic: 0x" + Integer.toHexString(magic));
            }
            int ver = in.readUnsignedByte();
            if (ver != PROTOCOL_VERSION) {
                throw new IllegalArgumentException(
                        "unsupported lounge_life_c2s version: " + ver);
            }
            int actionId =
                    requireRange(
                            in.readByte(),
                            LifeGameAction.MIN_ACTION_ID,
                            LifeGameAction.MAX_ACTION_ID,
                            "actionId");
            String installId = readStr(in, bais, LifeGameAction.MAX_STR_CHARS);
            long matchGeneration = in.readLong();
            long expectedStateVersion = in.readLong();
            long expectedTurnSeq = in.readLong();
            int screenGeneration = in.readInt();
            int intArg = in.readInt();
            String strArg = readStr(in, bais, LifeGameAction.MAX_STR_CHARS);
            if (bais.available() != 0) {
                throw new IllegalArgumentException(
                        "trailing bytes in lounge_life_c2s: " + bais.available());
            }
            LifeGameAction action =
                    new LifeGameAction(
                            actionId,
                            installId,
                            matchGeneration,
                            expectedStateVersion,
                            expectedTurnSeq,
                            screenGeneration,
                            intArg,
                            strArg);
            if (!action.isValid()) {
                throw new IllegalArgumentException("invalid lounge_life_c2s action: " + action);
            }
            return action;
        } catch (IOException ex) {
            throw new IllegalArgumentException("lounge_life_c2s decode failed", ex);
        }
    }

    private static int readBoundedCount(int count, int max, String field) {
        if (count < 0 || count > max) {
            throw new IllegalArgumentException(field + " out of range [0.." + max + "]: " + count);
        }
        return count;
    }

    private static int requireRange(int value, int min, int max, String field) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(
                    field + " out of range [" + min + ".." + max + "]: " + value);
        }
        return value;
    }

    static void writeStr(DataOutputStream dos, String s) throws IOException {
        String safe = s == null ? "" : s;
        if (safe.length() > MAX_STR_CHARS) {
            safe = safe.substring(0, MAX_STR_CHARS);
        }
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

    static String readStr(DataInputStream dis, ByteArrayInputStream bais, int maxChars)
            throws IOException {
        int len = dis.readUnsignedShort();
        if (len > MAX_STR_BYTES) {
            throw new IllegalArgumentException(
                    "string length " + len + " exceeds MAX_STR_BYTES " + MAX_STR_BYTES);
        }
        int remaining = bais.available();
        if (len > remaining) {
            throw new IllegalArgumentException(
                    "string length " + len + " exceeds remaining bytes " + remaining);
        }
        byte[] buf = new byte[len];
        dis.readFully(buf);
        String decoded = decodeUtf8Strict(buf);
        if (decoded.length() > maxChars) {
            throw new IllegalArgumentException(
                    "string chars " + decoded.length() + " exceeds max " + maxChars);
        }
        return decoded;
    }

    private static String decodeUtf8Strict(byte[] bytes) {
        try {
            CharBuffer decoded =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes));
            return decoded.toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid UTF-8 string", ex);
        }
    }
}

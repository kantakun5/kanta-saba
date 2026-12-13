package dev.fugu.lounge.lifegame;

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
 * {@code fugu:lounge_life_c2s} ({@code FLB1} v1), matching the B-235 wire contract.
 */
public final class LifeGameWireCodec {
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

    public static final int ACT_JOIN_SEAT = 1;
    public static final int ACT_LEAVE_SEAT = 2;
    public static final int ACT_ADD_BOT = 3;
    public static final int ACT_REMOVE_BOT = 4;
    public static final int ACT_SET_COURSE = 5;
    public static final int ACT_SET_RATE_TIER = 6;
    public static final int ACT_READY_TOGGLE = 7;
    public static final int ACT_START_MATCH = 8;
    public static final int ACT_SPIN_WHEEL = 9;
    public static final int ACT_CHOOSE_BRANCH = 10;
    public static final int ACT_CHOOSE_OPTION = 11;
    public static final int ACT_GOAL_PREDICT_HIGH_LOW = 12;
    public static final int ACT_TOGGLE_FAST_BOT = 13;
    public static final int ACT_FORFEIT_MATCH = 14;
    public static final int ACT_CLOSE_UI = 15;

    private LifeGameWireCodec() {}

    public record NodeView(
            String id,
            float u,
            float v,
            String kind,
            String label,
            String tooltip,
            List<String> nextIds) {
        public NodeView {
            id = nonNull(id);
            kind = nonNull(kind);
            label = nonNull(label);
            tooltip = nonNull(tooltip);
            nextIds = nextIds == null ? List.of() : List.copyOf(nextIds);
        }
    }

    public record SeatView(
            int seatIndex,
            boolean occupied,
            boolean human,
            boolean bot,
            String personality,
            String name,
            String colorKey,
            boolean ready,
            boolean connected,
            boolean forfeited,
            boolean finished,
            int finishRank,
            String nodeId,
            long cash,
            int promissoryNotes,
            String jobId,
            String jobLabel,
            String jobRank,
            boolean hasPartner,
            int childrenCount,
            List<String> petNames,
            int pinCount,
            long assetsValue,
            long netWorth,
            long estimatedCoinDeltaMinor,
            long settledCoinDeltaMinor,
            boolean hasPrediction,
            boolean predictionHigh) {
        public SeatView {
            personality = nonNull(personality);
            name = nonNull(name);
            colorKey = nonNull(colorKey);
            nodeId = nonNull(nodeId);
            jobId = nonNull(jobId);
            jobLabel = nonNull(jobLabel);
            jobRank = nonNull(jobRank);
            petNames = petNames == null ? List.of() : List.copyOf(petNames);
        }
    }

    public record OptionView(
            int index,
            String id,
            String title,
            String subtitle,
            long costOrReward,
            boolean enabled) {
        public OptionView {
            id = nonNull(id);
            title = nonNull(title);
            subtitle = nonNull(subtitle);
        }
    }

    public record WireSnapshot(
            boolean open,
            String installId,
            String title,
            String feltTheme,
            boolean owner,
            String course,
            int rateTier,
            long capMinor,
            boolean effectiveFree,
            String phase,
            long matchGeneration,
            long stateVersion,
            long turnSeq,
            int currentSeatIndex,
            int viewerSeatIndex,
            boolean viewerInConfirmedMatch,
            int revealedRoll,
            int spinElapsedTicks,
            int spinTotalTicks,
            long spinSeed,
            int turnSecondsRemaining,
            boolean fastBotMode,
            boolean canStart,
            boolean canSpin,
            boolean canPredictHighLow,
            long nextPredictTurnSeq,
            long playerBalanceMinor,
            String statusBanner,
            int statusBannerSeq,
            String lastEventKind,
            String lastEventSummary,
            long lastEventCashDelta,
            int boardRevision,
            boolean nodesIncluded,
            List<NodeView> nodes,
            List<SeatView> seats,
            List<OptionView> options,
            List<String> logs,
            List<String> movedPath) {
        public WireSnapshot {
            installId = nonNull(installId);
            title = nonNull(title);
            feltTheme = nonNull(feltTheme);
            course = nonNull(course);
            phase = nonNull(phase);
            statusBanner = nonNull(statusBanner);
            lastEventKind = nonNull(lastEventKind);
            lastEventSummary = nonNull(lastEventSummary);
            nodes = nodes == null ? List.of() : List.copyOf(nodes);
            seats = seats == null ? List.of() : List.copyOf(seats);
            options = options == null ? List.of() : List.copyOf(options);
            logs = logs == null ? List.of() : List.copyOf(logs);
            movedPath = movedPath == null ? List.of() : List.copyOf(movedPath);
        }

        public static WireSnapshot closed(String installId) {
            return new WireSnapshot(
                    false,
                    nonNull(installId),
                    "",
                    "green",
                    false,
                    "SHORT_36",
                    0,
                    0L,
                    true,
                    "LOBBY",
                    0L,
                    0L,
                    0L,
                    -1,
                    -1,
                    false,
                    0,
                    0,
                    0,
                    0L,
                    0,
                    false,
                    false,
                    false,
                    false,
                    0L,
                    0L,
                    "",
                    0,
                    "CLOSE",
                    "",
                    0L,
                    1,
                    false,
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of());
        }
    }

    public record WireAction(
            int actionId,
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration,
            int intArg,
            String strArg) {
        public WireAction {
            installId = installId == null ? "" : installId.trim();
            strArg = strArg == null ? "" : strArg.trim();
        }

        public boolean isValid() {
            if (actionId < ACT_JOIN_SEAT || actionId > ACT_CLOSE_UI) {
                return false;
            }
            if (installId.length() > MAX_STR_CHARS || strArg.length() > MAX_STR_CHARS) {
                return false;
            }
            return switch (actionId) {
                case ACT_JOIN_SEAT -> intArg >= -1 && intArg < MAX_SEATS;
                case ACT_ADD_BOT -> intArg >= 0 && intArg <= 2;
                case ACT_REMOVE_BOT -> intArg >= 0 && intArg < MAX_SEATS;
                case ACT_SET_COURSE -> intArg == 0 || intArg == 1;
                case ACT_SET_RATE_TIER -> intArg >= 0 && intArg <= 4;
                case ACT_CHOOSE_BRANCH -> intArg >= 0 || !strArg.isEmpty();
                case ACT_CHOOSE_OPTION -> intArg >= 0;
                case ACT_GOAL_PREDICT_HIGH_LOW -> intArg == 0 || intArg == 1;
                default -> true;
            };
        }
    }

    public static byte[] encodeSnapshotS2C(WireSnapshot s) {
        if (s == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        if (s.rateTier() < 0 || s.rateTier() > 4) {
            throw new IllegalArgumentException("rateTier out of range: " + s.rateTier());
        }
        if (s.currentSeatIndex() < -1 || s.currentSeatIndex() >= MAX_SEATS) {
            throw new IllegalArgumentException("currentSeatIndex out of range: " + s.currentSeatIndex());
        }
        if (s.viewerSeatIndex() < -1 || s.viewerSeatIndex() >= MAX_SEATS) {
            throw new IllegalArgumentException("viewerSeatIndex out of range: " + s.viewerSeatIndex());
        }
        if (s.revealedRoll() < 0 || s.revealedRoll() > 10) {
            throw new IllegalArgumentException("revealedRoll out of range: " + s.revealedRoll());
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
        if (s.movedPath().size() > MAX_MOVED_PATH) {
            throw new IllegalArgumentException("movedPath exceeds " + MAX_MOVED_PATH);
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
                for (NodeView n : nodes) {
                    if (n.nextIds().size() > MAX_NEXT_IDS) {
                        throw new IllegalArgumentException("nextIds exceeds " + MAX_NEXT_IDS);
                    }
                    writeStr(out, n.id());
                    out.writeFloat(n.u());
                    out.writeFloat(n.v());
                    writeStr(out, n.kind());
                    writeStr(out, n.label());
                    writeStr(out, n.tooltip());
                    out.writeByte(n.nextIds().size());
                    for (String nextId : n.nextIds()) {
                        writeStr(out, nextId);
                    }
                }
            }

            List<SeatView> seats = s.seats();
            out.writeByte(seats.size());
            for (SeatView seat : seats) {
                if (seat.seatIndex() < 0 || seat.seatIndex() >= MAX_SEATS) {
                    throw new IllegalArgumentException("seatIndex out of range: " + seat.seatIndex());
                }
                if (seat.finishRank() < 0 || seat.finishRank() > MAX_SEATS) {
                    throw new IllegalArgumentException("finishRank out of range: " + seat.finishRank());
                }
                if (seat.childrenCount() < 0 || seat.childrenCount() > 2) {
                    throw new IllegalArgumentException("childrenCount out of range: " + seat.childrenCount());
                }
                if (seat.petNames().size() > MAX_PETS) {
                    throw new IllegalArgumentException("petNames exceeds " + MAX_PETS);
                }
                if (seat.pinCount() < 1 || seat.pinCount() > MAX_SEATS) {
                    throw new IllegalArgumentException("pinCount out of range: " + seat.pinCount());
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
                for (String pet : seat.petNames()) {
                    writeStr(out, pet);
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

            List<String> movedPath = s.movedPath();
            out.writeByte(movedPath.size());
            for (String nodeId : movedPath) {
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

    public static WireSnapshot decodeSnapshotS2C(byte[] data) {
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
                throw new IllegalArgumentException("unsupported lounge_life_s2c version: " + ver);
            }

            boolean open = in.readBoolean();
            String installId = readStr(in, bais, MAX_STR_CHARS);
            String title = readStr(in, bais, MAX_STR_CHARS);
            String feltTheme = readStr(in, bais, MAX_STR_CHARS);
            boolean owner = in.readBoolean();
            String course = readStr(in, bais, MAX_STR_CHARS);
            int rateTier = in.readInt();
            if (rateTier < 0 || rateTier > 4) {
                throw new IllegalArgumentException("rateTier out of range: " + rateTier);
            }
            long capMinor = in.readLong();
            if (capMinor < 0L) {
                throw new IllegalArgumentException("negative capMinor: " + capMinor);
            }
            boolean effectiveFree = in.readBoolean();
            String phase = readStr(in, bais, MAX_STR_CHARS);
            long matchGeneration = in.readLong();
            long stateVersion = in.readLong();
            long turnSeq = in.readLong();
            int currentSeatIndex = in.readInt();
            if (currentSeatIndex < -1 || currentSeatIndex >= MAX_SEATS) {
                throw new IllegalArgumentException("currentSeatIndex out of range: " + currentSeatIndex);
            }
            int viewerSeatIndex = in.readInt();
            if (viewerSeatIndex < -1 || viewerSeatIndex >= MAX_SEATS) {
                throw new IllegalArgumentException("viewerSeatIndex out of range: " + viewerSeatIndex);
            }
            boolean viewerInConfirmedMatch = in.readBoolean();
            int revealedRoll = in.readInt();
            if (revealedRoll < 0 || revealedRoll > 10) {
                throw new IllegalArgumentException("revealedRoll out of range: " + revealedRoll);
            }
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
                throw new IllegalArgumentException("negative turnSecondsRemaining: " + turnSecondsRemaining);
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

            List<NodeView> nodes = List.of();
            if (nodesIncluded) {
                int nodeCount = in.readShort();
                if (nodeCount < 0 || nodeCount > MAX_NODES) {
                    throw new IllegalArgumentException("nodeCount out of range: " + nodeCount);
                }
                List<NodeView> parsedNodes = new ArrayList<>(nodeCount);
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
                    int nextCount = in.readByte();
                    if (nextCount < 0 || nextCount > MAX_NEXT_IDS) {
                        throw new IllegalArgumentException("nextCount out of range: " + nextCount);
                    }
                    List<String> nextIds = new ArrayList<>(nextCount);
                    for (int j = 0; j < nextCount; j++) {
                        nextIds.add(readStr(in, bais, MAX_STR_CHARS));
                    }
                    parsedNodes.add(new NodeView(id, u, v, kind, label, tooltip, nextIds));
                }
                nodes = List.copyOf(parsedNodes);
            }

            int seatCount = in.readByte();
            if (seatCount < 0 || seatCount > MAX_SEATS) {
                throw new IllegalArgumentException("seatCount out of range: " + seatCount);
            }
            List<SeatView> seats = new ArrayList<>(seatCount);
            for (int i = 0; i < seatCount; i++) {
                int seatIndex = in.readByte();
                if (seatIndex < 0 || seatIndex >= MAX_SEATS) {
                    throw new IllegalArgumentException("seatIndex out of range: " + seatIndex);
                }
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
                int finishRank = in.readByte();
                if (finishRank < 0 || finishRank > MAX_SEATS) {
                    throw new IllegalArgumentException("finishRank out of range: " + finishRank);
                }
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
                int childrenCount = in.readByte();
                if (childrenCount < 0 || childrenCount > 2) {
                    throw new IllegalArgumentException("childrenCount out of range: " + childrenCount);
                }
                int petCount = in.readByte();
                if (petCount < 0 || petCount > MAX_PETS) {
                    throw new IllegalArgumentException("petCount out of range: " + petCount);
                }
                List<String> petNames = new ArrayList<>(petCount);
                for (int p = 0; p < petCount; p++) {
                    petNames.add(readStr(in, bais, MAX_STR_CHARS));
                }
                int pinCount = in.readByte();
                if (pinCount < 1 || pinCount > MAX_SEATS) {
                    throw new IllegalArgumentException("pinCount out of range: " + pinCount);
                }
                long assetsValue = in.readLong();
                long netWorth = in.readLong();
                long estimatedCoinDeltaMinor = in.readLong();
                long settledCoinDeltaMinor = in.readLong();
                boolean hasPrediction = in.readBoolean();
                boolean predictionHigh = in.readBoolean();
                seats.add(new SeatView(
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

            int optionCount = in.readByte();
            if (optionCount < 0 || optionCount > MAX_OPTIONS) {
                throw new IllegalArgumentException("optionCount out of range: " + optionCount);
            }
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

            int logCount = in.readByte();
            if (logCount < 0 || logCount > MAX_LOGS) {
                throw new IllegalArgumentException("logCount out of range: " + logCount);
            }
            List<String> logs = new ArrayList<>(logCount);
            for (int i = 0; i < logCount; i++) {
                logs.add(readStr(in, bais, MAX_STR_CHARS));
            }

            int movedPathCount = in.readByte();
            if (movedPathCount < 0 || movedPathCount > MAX_MOVED_PATH) {
                throw new IllegalArgumentException("movedPathCount out of range: " + movedPathCount);
            }
            List<String> movedPath = new ArrayList<>(movedPathCount);
            for (int i = 0; i < movedPathCount; i++) {
                movedPath.add(readStr(in, bais, MAX_STR_CHARS));
            }

            if (bais.available() != 0) {
                throw new IllegalArgumentException(
                        "trailing bytes in lounge_life_s2c: " + bais.available());
            }
            return new WireSnapshot(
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
                    movedPath);
        } catch (IOException ex) {
            throw new IllegalArgumentException("lounge_life_s2c decode failed", ex);
        }
    }

    public static byte[] encodeActionC2S(WireAction action) {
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

    public static WireAction decodeActionC2S(byte[] data) {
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
                throw new IllegalArgumentException("unsupported lounge_life_c2s version: " + ver);
            }
            int actionId = in.readByte();
            String installId = readStr(in, bais, MAX_STR_CHARS);
            long matchGeneration = in.readLong();
            long expectedStateVersion = in.readLong();
            long expectedTurnSeq = in.readLong();
            int screenGeneration = in.readInt();
            int intArg = in.readInt();
            String strArg = readStr(in, bais, MAX_STR_CHARS);
            if (bais.available() != 0) {
                throw new IllegalArgumentException(
                        "trailing bytes in lounge_life_c2s: " + bais.available());
            }
            WireAction action = new WireAction(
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
            CharBuffer decoded = StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes));
            return decoded.toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid UTF-8 string", ex);
        }
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}

package dev.fugu.lounge.roulette;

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
import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java binary codec for {@code fugu:lounge_roulette_s2c} ({@code FLR1} v1) and
 * {@code fugu:lounge_roulette_c2s} ({@code FLC1} v1). Byte-for-byte identical to
 * {@code dev.fugu.companion.client.lounge.RouletteProtocolCodec}.
 */
public final class RouletteWireCodec {
    public static final String S2C_CHANNEL = "fugu:lounge_roulette_s2c";
    public static final String C2S_CHANNEL = "fugu:lounge_roulette_c2s";
    public static final int S2C_MAGIC = 0x464C5231; // "FLR1"
    public static final int C2S_MAGIC = 0x464C4331; // "FLC1"
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int MAX_S2C_BYTES = 65_536;
    public static final int MAX_C2S_BYTES = 4_096;

    public static final int MAX_STR_BYTES = 2_048;
    public static final int MAX_STR_CHARS = 512;
    public static final int MAX_ACTION_STR_CHARS = 128;
    public static final int MAX_BETS = 256;
    public static final int MAX_SEATS = 6;
    public static final int MAX_HISTORY = 20;
    public static final int MAX_HOT_COLD = 5;

    public static final String ACT_PLACE_BET = "PLACE_BET";
    public static final String ACT_REMOVE_BET = "REMOVE_BET";
    public static final String ACT_UNDO_BET = "UNDO_BET";
    public static final String ACT_CLEAR_BETS = "CLEAR_BETS";
    public static final String ACT_REBET = "REBET";
    public static final String ACT_DOUBLE_BETS = "DOUBLE_BETS";
    public static final String ACT_SET_MODE = "SET_MODE";
    public static final String ACT_RESET_PRACTICE_CHIPS = "RESET_PRACTICE_CHIPS";
    public static final String ACT_SPIN = "SPIN";
    public static final String ACT_OPEN_LAUNCHER = "OPEN_LAUNCHER";
    public static final String ACT_OPEN_CLASSIC = "OPEN_CLASSIC";
    public static final String ACT_LEAVE_TABLE = "LEAVE_TABLE";
    public static final String ACT_CLOSE = "CLOSE";

    public static final Set<String> VALID_ACTION_TYPES = Set.of(
            ACT_PLACE_BET,
            ACT_REMOVE_BET,
            ACT_UNDO_BET,
            ACT_CLEAR_BETS,
            ACT_REBET,
            ACT_DOUBLE_BETS,
            ACT_SET_MODE,
            ACT_RESET_PRACTICE_CHIPS,
            ACT_SPIN,
            ACT_OPEN_LAUNCHER,
            ACT_OPEN_CLASSIC,
            ACT_LEAVE_TABLE,
            ACT_CLOSE);

    private RouletteWireCodec() {}

    public record SpotBetView(
            String spotId, long amountUnits, long othersAmountUnits, boolean winningSpot) {
        public SpotBetView {
            spotId = nonNull(spotId);
        }
    }

    public record RouletteSeatView(
            String name,
            boolean viewer,
            boolean practiceMode,
            boolean ready,
            long totalBetUnits,
            long lastPayoutUnits,
            long lastNetUnits) {
        public RouletteSeatView {
            name = nonNull(name);
        }
    }

    public record WireSnapshot(
            boolean open,
            String installId,
            String title,
            String feltTheme,
            boolean owner,
            boolean practiceMode,
            String phase,
            int roundNumber,
            int countdownSeconds,
            int spinElapsedTicks,
            int spinTotalTicks,
            long spinSeed,
            int winningNumber,
            long playerBalanceMinor,
            long practiceChips,
            long dailyRemainingMinor,
            long dailyLimitMinor,
            long maxSpinWagerMinor,
            long viewerTotalBetUnits,
            long viewerLastPayoutUnits,
            long viewerLastNetUnits,
            boolean viewerCanRebet,
            boolean viewerCanUndo,
            boolean viewerCanDouble,
            boolean viewerReady,
            String statusBanner,
            int statusBannerSeq,
            String lastEventKind,
            List<SpotBetView> bets,
            List<RouletteSeatView> seats,
            List<Integer> history,
            List<Integer> hotNumbers,
            List<Integer> coldNumbers) {
        public WireSnapshot {
            installId = nonNull(installId);
            title = nonNull(title);
            feltTheme = nonNull(feltTheme);
            phase = nonNull(phase);
            statusBanner = nonNull(statusBanner);
            lastEventKind = nonNull(lastEventKind);
            bets = bets == null ? List.of() : List.copyOf(bets);
            seats = seats == null ? List.of() : List.copyOf(seats);
            history = history == null ? List.of() : List.copyOf(history);
            hotNumbers = hotNumbers == null ? List.of() : List.copyOf(hotNumbers);
            coldNumbers = coldNumbers == null ? List.of() : List.copyOf(coldNumbers);
        }

        public static WireSnapshot closed(String installId) {
            return new WireSnapshot(
                    false,
                    installId == null ? "" : installId,
                    "",
                    "GREEN",
                    false,
                    false,
                    "BETTING",
                    0,
                    0,
                    0,
                    0,
                    0L,
                    -1,
                    0L,
                    0L,
                    0L,
                    0L,
                    0L,
                    0L,
                    0L,
                    0L,
                    false,
                    false,
                    false,
                    false,
                    "",
                    0,
                    "CLOSE",
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of());
        }
    }

    public record WireAction(
            String installId, String actionType, String strArg, int intArg, long longArg) {
        public WireAction {
            installId = installId == null ? "" : installId.trim();
            actionType = actionType == null ? "" : actionType.trim().toUpperCase(Locale.ROOT);
            strArg = strArg == null ? "" : strArg.trim();
        }

        public boolean isValid() {
            if (!VALID_ACTION_TYPES.contains(actionType)) {
                return false;
            }
            if (installId.length() > MAX_ACTION_STR_CHARS || strArg.length() > MAX_ACTION_STR_CHARS) {
                return false;
            }
            return switch (actionType) {
                case ACT_PLACE_BET -> !strArg.isBlank() && longArg > 0L;
                case ACT_REMOVE_BET -> !strArg.isBlank() && longArg >= 0L;
                case ACT_SET_MODE -> intArg == 0 || intArg == 1;
                default -> true;
            };
        }
    }

    public static byte[] encodeSnapshotS2C(WireSnapshot s) {
        if (s == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        if (s.bets().size() > MAX_BETS) {
            throw new IllegalArgumentException("bets exceeds " + MAX_BETS);
        }
        if (s.seats().size() > MAX_SEATS) {
            throw new IllegalArgumentException("seats exceeds " + MAX_SEATS);
        }
        if (s.history().size() > MAX_HISTORY) {
            throw new IllegalArgumentException("history exceeds " + MAX_HISTORY);
        }
        if (s.hotNumbers().size() > MAX_HOT_COLD) {
            throw new IllegalArgumentException("hotNumbers exceeds " + MAX_HOT_COLD);
        }
        if (s.coldNumbers().size() > MAX_HOT_COLD) {
            throw new IllegalArgumentException("coldNumbers exceeds " + MAX_HOT_COLD);
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(S2C_MAGIC);
            out.writeByte(PROTOCOL_VERSION);
            out.writeBoolean(s.open());
            writeStr(out, s.installId());
            writeStr(out, s.title());
            writeStr(out, s.feltTheme());
            out.writeBoolean(s.owner());
            out.writeBoolean(s.practiceMode());
            writeStr(out, s.phase());
            out.writeInt(s.roundNumber());
            out.writeInt(s.countdownSeconds());
            out.writeInt(s.spinElapsedTicks());
            out.writeInt(s.spinTotalTicks());
            out.writeLong(s.spinSeed());
            out.writeInt(s.winningNumber());
            out.writeLong(s.playerBalanceMinor());
            out.writeLong(s.practiceChips());
            out.writeLong(s.dailyRemainingMinor());
            out.writeLong(s.dailyLimitMinor());
            out.writeLong(s.maxSpinWagerMinor());
            out.writeLong(s.viewerTotalBetUnits());
            out.writeLong(s.viewerLastPayoutUnits());
            out.writeLong(s.viewerLastNetUnits());
            out.writeBoolean(s.viewerCanRebet());
            out.writeBoolean(s.viewerCanUndo());
            out.writeBoolean(s.viewerCanDouble());
            out.writeBoolean(s.viewerReady());
            writeStr(out, s.statusBanner());
            out.writeInt(s.statusBannerSeq());
            writeStr(out, s.lastEventKind());

            List<SpotBetView> bets = s.bets();
            out.writeShort(bets.size());
            for (SpotBetView bet : bets) {
                writeStr(out, bet.spotId());
                out.writeLong(bet.amountUnits());
                out.writeLong(bet.othersAmountUnits());
                out.writeBoolean(bet.winningSpot());
            }

            List<RouletteSeatView> seats = s.seats();
            out.writeByte(seats.size());
            for (RouletteSeatView seat : seats) {
                writeStr(out, seat.name());
                out.writeBoolean(seat.viewer());
                out.writeBoolean(seat.practiceMode());
                out.writeBoolean(seat.ready());
                out.writeLong(seat.totalBetUnits());
                out.writeLong(seat.lastPayoutUnits());
                out.writeLong(seat.lastNetUnits());
            }

            writePocketByteList(out, s.history(), MAX_HISTORY, "history");
            writePocketByteList(out, s.hotNumbers(), MAX_HOT_COLD, "hotNumbers");
            writePocketByteList(out, s.coldNumbers(), MAX_HOT_COLD, "coldNumbers");

            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_S2C_BYTES) {
                throw new IllegalArgumentException(
                        "lounge_roulette_s2c exceeds max bytes: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("lounge_roulette_s2c encode failed", ex);
        }
    }

    public static WireSnapshot decodeSnapshotS2C(byte[] data) {
        if (data == null || data.length < HEADER_BYTES || data.length > MAX_S2C_BYTES) {
            throw new IllegalArgumentException("invalid lounge_roulette_s2c length");
        }
        try {
            ByteArrayInputStream bais = new ByteArrayInputStream(data);
            DataInputStream in = new DataInputStream(bais);
            int magic = in.readInt();
            if (magic != S2C_MAGIC) {
                throw new IllegalArgumentException(
                        "bad lounge_roulette_s2c magic: 0x" + Integer.toHexString(magic));
            }
            int ver = in.readUnsignedByte();
            if (ver != PROTOCOL_VERSION) {
                throw new IllegalArgumentException(
                        "unsupported lounge_roulette_s2c version: " + ver);
            }

            boolean open = in.readBoolean();
            String installId = readStr(in, bais, MAX_STR_CHARS);
            String title = readStr(in, bais, MAX_STR_CHARS);
            String feltTheme = readStr(in, bais, MAX_STR_CHARS);
            boolean owner = in.readBoolean();
            boolean practiceMode = in.readBoolean();
            String phase = readStr(in, bais, MAX_STR_CHARS);
            int roundNumber = in.readInt();
            int countdownSeconds = in.readInt();
            int spinElapsedTicks = in.readInt();
            int spinTotalTicks = in.readInt();
            long spinSeed = in.readLong();
            int winningNumber = in.readInt();
            if (winningNumber < -1 || winningNumber >= RouletteWheel.POCKET_COUNT) {
                throw new IllegalArgumentException("invalid winningNumber: " + winningNumber);
            }
            long playerBalanceMinor = in.readLong();
            long practiceChips = in.readLong();
            long dailyRemainingMinor = in.readLong();
            long dailyLimitMinor = in.readLong();
            long maxSpinWagerMinor = in.readLong();
            long viewerTotalBetUnits = in.readLong();
            long viewerLastPayoutUnits = in.readLong();
            long viewerLastNetUnits = in.readLong();
            boolean viewerCanRebet = in.readBoolean();
            boolean viewerCanUndo = in.readBoolean();
            boolean viewerCanDouble = in.readBoolean();
            boolean viewerReady = in.readBoolean();
            String statusBanner = readStr(in, bais, MAX_STR_CHARS);
            int statusBannerSeq = in.readInt();
            String lastEventKind = readStr(in, bais, MAX_STR_CHARS);

            int betCount = in.readUnsignedShort();
            if (betCount > MAX_BETS) {
                throw new IllegalArgumentException("betCount exceeds " + MAX_BETS + ": " + betCount);
            }
            List<SpotBetView> bets = new ArrayList<>(betCount);
            for (int i = 0; i < betCount; i++) {
                bets.add(new SpotBetView(
                        readStr(in, bais, MAX_STR_CHARS),
                        in.readLong(),
                        in.readLong(),
                        in.readBoolean()));
            }

            int seatCount = in.readUnsignedByte();
            if (seatCount > MAX_SEATS) {
                throw new IllegalArgumentException("seatCount exceeds " + MAX_SEATS + ": " + seatCount);
            }
            List<RouletteSeatView> seats = new ArrayList<>(seatCount);
            for (int i = 0; i < seatCount; i++) {
                seats.add(new RouletteSeatView(
                        readStr(in, bais, MAX_STR_CHARS),
                        in.readBoolean(),
                        in.readBoolean(),
                        in.readBoolean(),
                        in.readLong(),
                        in.readLong(),
                        in.readLong()));
            }

            List<Integer> history = readPocketByteList(in, MAX_HISTORY, "history");
            List<Integer> hotNumbers = readPocketByteList(in, MAX_HOT_COLD, "hotNumbers");
            List<Integer> coldNumbers = readPocketByteList(in, MAX_HOT_COLD, "coldNumbers");

            if (bais.available() != 0) {
                throw new IllegalArgumentException(
                        "trailing bytes in lounge_roulette_s2c: " + bais.available());
            }
            return new WireSnapshot(
                    open,
                    installId,
                    title,
                    feltTheme,
                    owner,
                    practiceMode,
                    phase,
                    roundNumber,
                    countdownSeconds,
                    spinElapsedTicks,
                    spinTotalTicks,
                    spinSeed,
                    winningNumber,
                    playerBalanceMinor,
                    practiceChips,
                    dailyRemainingMinor,
                    dailyLimitMinor,
                    maxSpinWagerMinor,
                    viewerTotalBetUnits,
                    viewerLastPayoutUnits,
                    viewerLastNetUnits,
                    viewerCanRebet,
                    viewerCanUndo,
                    viewerCanDouble,
                    viewerReady,
                    statusBanner,
                    statusBannerSeq,
                    lastEventKind,
                    bets,
                    seats,
                    history,
                    hotNumbers,
                    coldNumbers);
        } catch (IOException ex) {
            throw new IllegalArgumentException("lounge_roulette_s2c decode failed", ex);
        }
    }

    public static byte[] encodeActionC2S(WireAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid lounge_roulette_c2s action: " + action);
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(C2S_MAGIC);
            out.writeByte(PROTOCOL_VERSION);
            writeStr(out, action.installId());
            writeStr(out, action.actionType());
            writeStr(out, action.strArg());
            out.writeInt(action.intArg());
            out.writeLong(action.longArg());
            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_C2S_BYTES) {
                throw new IllegalArgumentException(
                        "lounge_roulette_c2s exceeds max bytes: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("lounge_roulette_c2s encode failed", ex);
        }
    }

    public static WireAction decodeActionC2S(byte[] data) {
        if (data == null || data.length < HEADER_BYTES || data.length > MAX_C2S_BYTES) {
            throw new IllegalArgumentException("invalid lounge_roulette_c2s length");
        }
        try {
            ByteArrayInputStream bais = new ByteArrayInputStream(data);
            DataInputStream in = new DataInputStream(bais);
            int magic = in.readInt();
            if (magic != C2S_MAGIC) {
                throw new IllegalArgumentException(
                        "bad lounge_roulette_c2s magic: 0x" + Integer.toHexString(magic));
            }
            int ver = in.readUnsignedByte();
            if (ver != PROTOCOL_VERSION) {
                throw new IllegalArgumentException(
                        "unsupported lounge_roulette_c2s version: " + ver);
            }
            String installId = readStr(in, bais, MAX_ACTION_STR_CHARS);
            String actionType = readStr(in, bais, MAX_ACTION_STR_CHARS);
            String strArg = readStr(in, bais, MAX_ACTION_STR_CHARS);
            int intArg = in.readInt();
            long longArg = in.readLong();
            if (bais.available() != 0) {
                throw new IllegalArgumentException(
                        "trailing bytes in lounge_roulette_c2s: " + bais.available());
            }
            WireAction action = new WireAction(installId, actionType, strArg, intArg, longArg);
            if (!action.isValid()) {
                throw new IllegalArgumentException("invalid lounge_roulette_c2s action: " + action);
            }
            return action;
        } catch (IOException ex) {
            throw new IllegalArgumentException("lounge_roulette_c2s decode failed", ex);
        }
    }

    private static void writePocketByteList(
            DataOutputStream out, List<Integer> list, int max, String field) throws IOException {
        List<Integer> src = list == null ? List.of() : list;
        if (src.size() > max) {
            throw new IllegalArgumentException(field + " exceeds " + max);
        }
        out.writeByte(src.size());
        for (Integer v : src) {
            int n = v == null ? -1 : v;
            if (n < 0 || n >= RouletteWheel.POCKET_COUNT) {
                throw new IllegalArgumentException(field + " pocket out of range: " + n);
            }
            out.writeByte(n);
        }
    }

    private static List<Integer> readPocketByteList(DataInputStream in, int max, String field)
            throws IOException {
        int count = in.readUnsignedByte();
        if (count > max) {
            throw new IllegalArgumentException(field + " exceeds " + max + ": " + count);
        }
        List<Integer> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int n = in.readUnsignedByte();
            if (n >= RouletteWheel.POCKET_COUNT) {
                throw new IllegalArgumentException(field + " pocket out of range: " + n);
            }
            out.add(n);
        }
        return List.copyOf(out);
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

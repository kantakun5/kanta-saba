package dev.fugu.lounge.companion;

import dev.fugu.lounge.companion.LoungeWireSnapshot.LauncherView;
import dev.fugu.lounge.companion.LoungeWireSnapshot.SeatView;
import dev.fugu.lounge.companion.LoungeWireSnapshot.StatRow;
import dev.fugu.lounge.companion.LoungeWireSnapshot.TableView;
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
 * Pure-Java binary codec for {@code fugu:lounge_s2c} ({@code FLG1} v1) and {@code fugu:lounge_c2s}
 * ({@code FLA1} v1). Byte-for-byte compatible with {@code LoungeProtocolCodec}.
 */
public final class LoungeWireCodec {
    public static final String S2C_CHANNEL = "fugu:lounge_s2c";
    public static final String C2S_CHANNEL = "fugu:lounge_c2s";
    public static final int S2C_MAGIC = 0x464C4731; // "FLG1"
    public static final int C2S_MAGIC = 0x464C4131; // "FLA1"
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int MAX_PACKET_BYTES = 262_144;

    public static final int MAX_STR_BYTES = 8192;
    public static final int MAX_HAND = 64;
    public static final int MAX_SEATS = 8;
    public static final int MAX_LOG = 16;
    public static final int MAX_STATS = 32;
    public static final int MAX_CENTER = 16;
    public static final int MAX_INT_LIST = 16;

    private LoungeWireCodec() {}

    public static byte[] encodeSnapshotS2C(LoungeWireSnapshot s) {
        if (s == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(S2C_MAGIC);
            out.writeByte(PROTOCOL_VERSION);
            out.writeBoolean(s.open());
            writeStr(out, s.screenKind());
            writeStr(out, s.installId());
            writeStr(out, s.furnitureType());
            writeStr(out, s.title());
            writeStr(out, s.feltTheme());
            out.writeBoolean(s.lampEnabled());
            out.writeBoolean(s.owner());
            out.writeLong(s.playerBalanceMinor());
            out.writeLong(s.stakeMinor());
            writeStr(out, s.activeTab());
            writeStr(out, s.statusBanner());
            out.writeInt(s.statusBannerSeq());
            writeStr(out, s.lastEventKind());

            LauncherView lv = s.launcher();
            out.writeBoolean(lv != null);
            if (lv != null) {
                writeLauncher(out, lv);
            }

            TableView tv = s.table();
            out.writeBoolean(tv != null);
            if (tv != null) {
                writeTable(out, tv);
            }

            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_PACKET_BYTES) {
                throw new IllegalArgumentException("lounge_s2c exceeds max bytes: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("lounge_s2c encode failed", ex);
        }
    }

    public static LoungeWireSnapshot decodeSnapshotS2C(byte[] data) {
        if (data == null || data.length < HEADER_BYTES || data.length > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException("invalid lounge_s2c length");
        }
        try {
            ByteArrayInputStream bais = new ByteArrayInputStream(data);
            DataInputStream in = new DataInputStream(bais);
            int magic = in.readInt();
            if (magic != S2C_MAGIC) {
                throw new IllegalArgumentException(
                        "bad lounge_s2c magic: 0x" + Integer.toHexString(magic));
            }
            int ver = in.readUnsignedByte();
            if (ver != PROTOCOL_VERSION) {
                throw new IllegalArgumentException("unsupported lounge_s2c version: " + ver);
            }
            boolean open = in.readBoolean();
            String screenKind = readStr(in, bais);
            String installId = readStr(in, bais);
            String furnitureType = readStr(in, bais);
            String title = readStr(in, bais);
            String feltTheme = readStr(in, bais);
            boolean lampEnabled = in.readBoolean();
            boolean owner = in.readBoolean();
            long playerBalanceMinor = in.readLong();
            long stakeMinor = in.readLong();
            String activeTab = readStr(in, bais);
            String statusBanner = readStr(in, bais);
            int statusBannerSeq = in.readInt();
            String lastEventKind = readStr(in, bais);

            boolean hasLauncher = in.readBoolean();
            LauncherView launcher = hasLauncher ? readLauncher(in, bais) : null;

            boolean hasTable = in.readBoolean();
            TableView table = hasTable ? readTable(in, bais) : null;

            if (bais.available() != 0) {
                throw new IllegalArgumentException(
                        "trailing bytes in lounge_s2c: " + bais.available());
            }
            return new LoungeWireSnapshot(
                    open,
                    screenKind,
                    installId,
                    furnitureType,
                    title,
                    feltTheme,
                    lampEnabled,
                    owner,
                    playerBalanceMinor,
                    stakeMinor,
                    activeTab,
                    statusBanner,
                    statusBannerSeq,
                    lastEventKind,
                    launcher,
                    table);
        } catch (IOException ex) {
            throw new IllegalArgumentException("lounge_s2c decode failed", ex);
        }
    }

    public static byte[] encodeActionC2S(LoungeWireAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid lounge_c2s action: " + action);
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
            out.writeInt(action.intArg2());
            out.writeLong(action.longArg());
            writeIntList(out, action.intListArg(), MAX_INT_LIST, "intListArg");
            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_PACKET_BYTES) {
                throw new IllegalArgumentException("lounge_c2s exceeds max bytes: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("lounge_c2s encode failed", ex);
        }
    }

    public static LoungeWireAction decodeActionC2S(byte[] data) {
        if (data == null || data.length < HEADER_BYTES || data.length > MAX_PACKET_BYTES) {
            throw new IllegalArgumentException("invalid lounge_c2s length");
        }
        try {
            ByteArrayInputStream bais = new ByteArrayInputStream(data);
            DataInputStream in = new DataInputStream(bais);
            int magic = in.readInt();
            if (magic != C2S_MAGIC) {
                throw new IllegalArgumentException(
                        "bad lounge_c2s magic: 0x" + Integer.toHexString(magic));
            }
            int ver = in.readUnsignedByte();
            if (ver != PROTOCOL_VERSION) {
                throw new IllegalArgumentException("unsupported lounge_c2s version: " + ver);
            }
            String installId = readStr(in, bais);
            String actionType = readStr(in, bais);
            String strArg = readStr(in, bais);
            int intArg = in.readInt();
            int intArg2 = in.readInt();
            long longArg = in.readLong();
            List<Integer> intListArg = readIntList(in, MAX_INT_LIST, "intListArg");
            if (bais.available() != 0) {
                throw new IllegalArgumentException(
                        "trailing bytes in lounge_c2s: " + bais.available());
            }
            LoungeWireAction action =
                    new LoungeWireAction(
                            installId, actionType, strArg, intArg, intArg2, longArg, intListArg);
            if (!action.isValid()) {
                throw new IllegalArgumentException("invalid lounge_c2s action: " + action);
            }
            return action;
        } catch (IOException ex) {
            throw new IllegalArgumentException("lounge_c2s decode failed", ex);
        }
    }

    private static void writeLauncher(DataOutputStream out, LauncherView lv) throws IOException {
        writeStr(out, lv.selectedGame());
        out.writeInt(lv.maxPlayers());
        out.writeBoolean(lv.fillWithBots());
        out.writeInt(lv.botCount());
        writeStr(out, lv.botDifficulty());
        out.writeBoolean(lv.ruleToggle1());
        out.writeBoolean(lv.ruleToggle2());
        out.writeBoolean(lv.ruleToggle3());
        out.writeLong(lv.pokerSmallBlind());
        out.writeLong(lv.pokerBuyIn());
        writeStr(out, lv.lobbyState());
        writeStr(out, lv.lobbySummary());
        out.writeBoolean(lv.viewerInMatch());
        out.writeBoolean(lv.viewerIsHost());
        writeStringList(out, lv.lobbyPlayers(), MAX_SEATS, "lobbyPlayers");
        List<StatRow> stats = lv.stats();
        if (stats.size() > MAX_STATS) {
            throw new IllegalArgumentException("stats exceeds " + MAX_STATS);
        }
        out.writeInt(stats.size());
        for (StatRow row : stats) {
            writeStr(out, row.label());
            writeStr(out, row.value());
        }
    }

    private static LauncherView readLauncher(DataInputStream in, ByteArrayInputStream bais)
            throws IOException {
        String selectedGame = readStr(in, bais);
        int maxPlayers = in.readInt();
        boolean fillWithBots = in.readBoolean();
        int botCount = in.readInt();
        String botDifficulty = readStr(in, bais);
        boolean ruleToggle1 = in.readBoolean();
        boolean ruleToggle2 = in.readBoolean();
        boolean ruleToggle3 = in.readBoolean();
        long pokerSmallBlind = in.readLong();
        long pokerBuyIn = in.readLong();
        String lobbyState = readStr(in, bais);
        String lobbySummary = readStr(in, bais);
        boolean viewerInMatch = in.readBoolean();
        boolean viewerIsHost = in.readBoolean();
        List<String> lobbyPlayers = readStringList(in, bais, MAX_SEATS, "lobbyPlayers");
        int statCount = readCount(in, MAX_STATS, "stats");
        List<StatRow> stats = new ArrayList<>(statCount);
        for (int i = 0; i < statCount; i++) {
            stats.add(new StatRow(readStr(in, bais), readStr(in, bais)));
        }
        return new LauncherView(
                selectedGame,
                maxPlayers,
                fillWithBots,
                botCount,
                botDifficulty,
                ruleToggle1,
                ruleToggle2,
                ruleToggle3,
                pokerSmallBlind,
                pokerBuyIn,
                lobbyState,
                lobbySummary,
                viewerInMatch,
                viewerIsHost,
                lobbyPlayers,
                stats);
    }

    private static void writeTable(DataOutputStream out, TableView tv) throws IOException {
        writeStr(out, tv.gameType());
        writeStr(out, tv.phase());
        out.writeInt(tv.roundNumber());
        out.writeInt(tv.direction());
        out.writeInt(tv.turnSeatIndex());
        out.writeInt(tv.viewerSeatIndex());
        out.writeInt(tv.turnSecondsRemaining());
        writeStr(out, tv.activeUnoColor());
        out.writeInt(tv.pendingDrawCount());
        out.writeBoolean(tv.revolutionActive());
        out.writeBoolean(tv.shibariActive());
        writeStr(out, tv.shibariSuits());
        out.writeInt(tv.drawPileCount());
        writeStringList(out, tv.centerCards(), MAX_CENTER, "centerCards");
        writeStringList(out, tv.sevensBoard(), MAX_HAND, "sevensBoard");
        writeStringList(out, tv.viewerHand(), MAX_HAND, "viewerHand");
        writeIntList(out, tv.playableCardIndices(), MAX_HAND, "playableCardIndices");
        out.writeBoolean(tv.canPass());
        out.writeBoolean(tv.canDraw());
        out.writeBoolean(tv.canCallUno());
        out.writeInt(tv.catchUnoSeatIndex());
        out.writeBoolean(tv.canFlipSpeed());
        out.writeInt(tv.oldMaidPickTargetSeat());
        out.writeInt(tv.oldMaidPickCardCount());
        out.writeLong(tv.potChips());
        out.writeLong(tv.currentBetChips());
        out.writeLong(tv.minRaiseChips());
        out.writeLong(tv.callAmountChips());
        out.writeInt(tv.dealerSeatIndex());
        writeStr(out, tv.viewerHandRankJp());
        out.writeBoolean(tv.canCheck());
        out.writeBoolean(tv.canCall());
        out.writeBoolean(tv.canRaise());
        out.writeBoolean(tv.canFold());
        out.writeBoolean(tv.canAllIn());
        out.writeBoolean(tv.canNextHand());

        List<SeatView> seats = tv.seats();
        if (seats.size() > MAX_SEATS) {
            throw new IllegalArgumentException("seats exceeds " + MAX_SEATS);
        }
        out.writeInt(seats.size());
        for (SeatView seat : seats) {
            out.writeInt(seat.seatIndex());
            writeStr(out, seat.name());
            out.writeBoolean(seat.bot());
            out.writeBoolean(seat.viewer());
            out.writeInt(seat.cardCount());
            out.writeLong(seat.chips());
            out.writeLong(seat.currentBet());
            out.writeBoolean(seat.folded());
            out.writeBoolean(seat.allIn());
            out.writeBoolean(seat.finished());
            out.writeInt(seat.finishRank());
            writeStr(out, seat.rankBadgeJp());
            out.writeInt(seat.passesUsed());
            out.writeBoolean(seat.saidUno());
            out.writeBoolean(seat.disconnected());
            writeStr(out, seat.lastActionText());
            writeStringList(out, seat.revealedCards(), MAX_HAND, "revealedCards");
        }

        writeStringList(out, tv.recentLog(), MAX_LOG, "recentLog");
        writeStr(out, tv.winnerSummary());
    }

    private static TableView readTable(DataInputStream in, ByteArrayInputStream bais)
            throws IOException {
        String gameType = readStr(in, bais);
        String phase = readStr(in, bais);
        int roundNumber = in.readInt();
        int direction = in.readInt();
        int turnSeatIndex = in.readInt();
        int viewerSeatIndex = in.readInt();
        int turnSecondsRemaining = in.readInt();
        String activeUnoColor = readStr(in, bais);
        int pendingDrawCount = in.readInt();
        boolean revolutionActive = in.readBoolean();
        boolean shibariActive = in.readBoolean();
        String shibariSuits = readStr(in, bais);
        int drawPileCount = in.readInt();
        List<String> centerCards = readStringList(in, bais, MAX_CENTER, "centerCards");
        List<String> sevensBoard = readStringList(in, bais, MAX_HAND, "sevensBoard");
        List<String> viewerHand = readStringList(in, bais, MAX_HAND, "viewerHand");
        List<Integer> playableCardIndices =
                readIntList(in, MAX_HAND, "playableCardIndices");
        boolean canPass = in.readBoolean();
        boolean canDraw = in.readBoolean();
        boolean canCallUno = in.readBoolean();
        int catchUnoSeatIndex = in.readInt();
        boolean canFlipSpeed = in.readBoolean();
        int oldMaidPickTargetSeat = in.readInt();
        int oldMaidPickCardCount = in.readInt();
        long potChips = in.readLong();
        long currentBetChips = in.readLong();
        long minRaiseChips = in.readLong();
        long callAmountChips = in.readLong();
        int dealerSeatIndex = in.readInt();
        String viewerHandRankJp = readStr(in, bais);
        boolean canCheck = in.readBoolean();
        boolean canCall = in.readBoolean();
        boolean canRaise = in.readBoolean();
        boolean canFold = in.readBoolean();
        boolean canAllIn = in.readBoolean();
        boolean canNextHand = in.readBoolean();

        int seatCount = readCount(in, MAX_SEATS, "seats");
        List<SeatView> seats = new ArrayList<>(seatCount);
        for (int i = 0; i < seatCount; i++) {
            seats.add(
                    new SeatView(
                            in.readInt(),
                            readStr(in, bais),
                            in.readBoolean(),
                            in.readBoolean(),
                            in.readInt(),
                            in.readLong(),
                            in.readLong(),
                            in.readBoolean(),
                            in.readBoolean(),
                            in.readBoolean(),
                            in.readInt(),
                            readStr(in, bais),
                            in.readInt(),
                            in.readBoolean(),
                            in.readBoolean(),
                            readStr(in, bais),
                            readStringList(in, bais, MAX_HAND, "revealedCards")));
        }

        List<String> recentLog = readStringList(in, bais, MAX_LOG, "recentLog");
        String winnerSummary = readStr(in, bais);

        return new TableView(
                gameType,
                phase,
                roundNumber,
                direction,
                turnSeatIndex,
                viewerSeatIndex,
                turnSecondsRemaining,
                activeUnoColor,
                pendingDrawCount,
                revolutionActive,
                shibariActive,
                shibariSuits,
                drawPileCount,
                centerCards,
                sevensBoard,
                viewerHand,
                playableCardIndices,
                canPass,
                canDraw,
                canCallUno,
                catchUnoSeatIndex,
                canFlipSpeed,
                oldMaidPickTargetSeat,
                oldMaidPickCardCount,
                potChips,
                currentBetChips,
                minRaiseChips,
                callAmountChips,
                dealerSeatIndex,
                viewerHandRankJp,
                canCheck,
                canCall,
                canRaise,
                canFold,
                canAllIn,
                canNextHand,
                seats,
                recentLog,
                winnerSummary);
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
        return decodeUtf8Strict(buf);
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

    private static int readCount(DataInputStream in, int max, String field) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > max) {
            throw new IllegalArgumentException(field + " out of range [0.." + max + "]: " + count);
        }
        return count;
    }

    private static void writeStringList(
            DataOutputStream out, List<String> list, int max, String field) throws IOException {
        List<String> src = list == null ? List.of() : list;
        if (src.size() > max) {
            throw new IllegalArgumentException(field + " exceeds " + max);
        }
        out.writeInt(src.size());
        for (String item : src) {
            writeStr(out, item);
        }
    }

    private static List<String> readStringList(
            DataInputStream in, ByteArrayInputStream bais, int max, String field)
            throws IOException {
        int count = readCount(in, max, field);
        List<String> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(readStr(in, bais));
        }
        return List.copyOf(list);
    }

    private static void writeIntList(
            DataOutputStream out, List<Integer> list, int max, String field) throws IOException {
        List<Integer> src = list == null ? List.of() : list;
        if (src.size() > max) {
            throw new IllegalArgumentException(field + " exceeds " + max);
        }
        out.writeInt(src.size());
        for (Integer v : src) {
            out.writeInt(v == null ? 0 : v);
        }
    }

    private static List<Integer> readIntList(DataInputStream in, int max, String field)
            throws IOException {
        int count = readCount(in, max, field);
        List<Integer> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(in.readInt());
        }
        return List.copyOf(list);
    }
}

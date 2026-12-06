package dev.fugu.gacha;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Bidirectional binary codec for Fugu Casino Reborn Companion UI:
 * <ul>
 *   <li>S2C {@code fugu:casino_s2c} (magic {@code FCG1}, v1) — full live state & dopamine event
 *   <li>C2S {@code fugu:casino_c2s} (magic {@code FCK1}, v1) — player casino actions
 * </ul>
 *
 * <p>Anti-cheat guarantees enforced at encode/snapshot level: Crash crashPointBps is 0 while
 * {@code FLYING}, and Blackjack dealer hole card is packed as 0 while {@code PLAYING/INSURANCE}.
 */
public final class CasinoWireCodec {
    public static final String S2C_CHANNEL = "fugu:casino_s2c";
    public static final String C2S_CHANNEL = "fugu:casino_c2s";
    public static final int S2C_MAGIC = 0x46434731; // "FCG1"
    public static final int C2S_MAGIC = 0x46434B31; // "FCK1"
    public static final int PROTOCOL_VERSION = 1;
    public static final int MAX_S2C_BYTES = 32_768;
    public static final int MAX_C2S_BYTES = 512;
    public static final int MAX_HISTORY = 16;
    public static final int MAX_CARDS = 16;
    public static final int MAX_ARG_CHARS = 64;
    public static final int MAX_TEXT_CHARS = 180;

    public record CrashView(
            String phase,
            int currentMultBps,
            int revealedCrashBps,
            int autoCashoutBps,
            long stakeMinor,
            long elapsedMs,
            List<Integer> historyBps) {
        public static final CrashView IDLE =
                new CrashView("IDLE", 100, 0, 200, 0L, 0L, List.of());
    }

    public record RouletteView(
            String phase,
            String betType,
            int betNumber,
            long stakeMinor,
            int winningNumber,
            long spinSeed,
            List<Integer> historyNumbers) {
        public static final RouletteView IDLE =
                new RouletteView("IDLE", "RED", 0, 0L, -1, 0L, List.of());
    }

    public record BlackjackView(
            String phase,
            long stakeMinor,
            boolean doubled,
            boolean canDouble,
            boolean canSurrender,
            List<Integer> playerCards,
            List<Integer> dealerCards,
            int playerTotal,
            boolean playerSoft,
            int dealerVisibleTotal,
            String outcomeLabel) {
        public static final BlackjackView IDLE =
                new BlackjackView("IDLE", 0L, false, false, false, List.of(), List.of(), 0, false, 0, "");

        /** Packs a card as (suitOrdinal << 4) | rank (rank 1..13). 0 = hidden hole card. */
        public static int packCard(BlackjackMath.Card card) {
            if (card == null) {
                return 0;
            }
            return ((card.suit().ordinal() & 0x3) << 4) | (card.rank() & 0xF);
        }
    }

    public record SlotView(
            String phase,
            long stakeMinor,
            int reel0,
            int reel1,
            int reel2,
            boolean peka,
            int profitMultiplier,
            String ticketBonusLabel) {
        public static final SlotView IDLE = new SlotView("IDLE", 0L, 0, 0, 0, false, 0, "");
    }

    public record CoinflipView(
            String phase,
            int chosenSide,
            int resultSide,
            long stakeMinor,
            String pvpIncomingName,
            long pvpIncomingMinor) {
        public static final CoinflipView IDLE = new CoinflipView("IDLE", 0, -1, 0L, "", 0L);
    }

    public record JuiceEvent(
            long eventId,
            String tier,
            String title,
            String subtitle,
            long payoutMinor,
            long profitMinor,
            long jackpotBonusMinor,
            int multiplierBps) {
        public static final JuiceEvent NONE =
                new JuiceEvent(0L, "NONE", "", "", 0L, 0L, 0L, 0);
    }

    public record CasinoSnapshot(
            boolean open,
            String activeGame,
            long seq,
            long balanceMinor,
            long dailyRemainingMinor,
            long dailyLimitMinor,
            long selectedBetMinor,
            int scale,
            long jackpotPoolMinor,
            int currentStreak,
            int bestStreak,
            boolean feverActive,
            long totalWins,
            long totalGames,
            long netProfitMinor,
            long bestPayoutMinor,
            JuiceEvent lastEvent,
            CrashView crash,
            RouletteView roulette,
            BlackjackView blackjack,
            SlotView slot,
            CoinflipView coinflip,
            String notice) {}

    public record CasinoAction(String verb, String arg1, long arg2, int arg3) {
        public boolean isValid() {
            return verb != null
                    && !verb.isBlank()
                    && verb.length() <= 32
                    && (arg1 == null || arg1.length() <= MAX_ARG_CHARS);
        }
    }

    private CasinoWireCodec() {}

    public static byte[] encodeSnapshotS2C(CasinoSnapshot s) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(S2C_MAGIC);
            out.writeShort(PROTOCOL_VERSION);
            out.writeBoolean(s.open());
            writeStr(out, s.activeGame(), 24);
            out.writeLong(s.seq());
            out.writeLong(s.balanceMinor());
            out.writeLong(s.dailyRemainingMinor());
            out.writeLong(s.dailyLimitMinor());
            out.writeLong(s.selectedBetMinor());
            out.writeByte(s.scale());
            out.writeLong(s.jackpotPoolMinor());
            out.writeInt(s.currentStreak());
            out.writeInt(s.bestStreak());
            out.writeBoolean(s.feverActive());
            out.writeLong(s.totalWins());
            out.writeLong(s.totalGames());
            out.writeLong(s.netProfitMinor());
            out.writeLong(s.bestPayoutMinor());

            JuiceEvent ev = s.lastEvent() == null ? JuiceEvent.NONE : s.lastEvent();
            out.writeLong(ev.eventId());
            writeStr(out, ev.tier(), 24);
            writeStr(out, ev.title(), MAX_TEXT_CHARS);
            writeStr(out, ev.subtitle(), MAX_TEXT_CHARS);
            out.writeLong(ev.payoutMinor());
            out.writeLong(ev.profitMinor());
            out.writeLong(ev.jackpotBonusMinor());
            out.writeInt(ev.multiplierBps());

            CrashView cr = s.crash() == null ? CrashView.IDLE : s.crash();
            writeStr(out, cr.phase(), 24);
            out.writeInt(cr.currentMultBps());
            // Anti-cheat: never leak crash point while rocket is flying.
            out.writeInt("FLYING".equals(cr.phase()) ? 0 : cr.revealedCrashBps());
            out.writeInt(cr.autoCashoutBps());
            out.writeLong(cr.stakeMinor());
            out.writeLong(cr.elapsedMs());
            writeIntList(out, cr.historyBps(), MAX_HISTORY);

            RouletteView rl = s.roulette() == null ? RouletteView.IDLE : s.roulette();
            writeStr(out, rl.phase(), 24);
            writeStr(out, rl.betType(), 24);
            out.writeInt(rl.betNumber());
            out.writeLong(rl.stakeMinor());
            out.writeInt(rl.winningNumber());
            out.writeLong(rl.spinSeed());
            writeIntList(out, rl.historyNumbers(), MAX_HISTORY);

            BlackjackView bj = s.blackjack() == null ? BlackjackView.IDLE : s.blackjack();
            writeStr(out, bj.phase(), 24);
            out.writeLong(bj.stakeMinor());
            out.writeBoolean(bj.doubled());
            out.writeBoolean(bj.canDouble());
            out.writeBoolean(bj.canSurrender());
            writeIntList(out, bj.playerCards(), MAX_CARDS);
            // Defense-in-depth anti-cheat: mask dealer hole cards while round is active.
            boolean hideHole = "PLAYING".equals(bj.phase()) || "INSURANCE".equals(bj.phase());
            if (hideHole && bj.dealerCards() != null && bj.dealerCards().size() > 1) {
                List<Integer> masked = new ArrayList<>(bj.dealerCards().size());
                masked.add(bj.dealerCards().get(0));
                for (int i = 1; i < bj.dealerCards().size(); i++) {
                    masked.add(0);
                }
                writeIntList(out, masked, MAX_CARDS);
            } else {
                writeIntList(out, bj.dealerCards(), MAX_CARDS);
            }
            out.writeInt(bj.playerTotal());
            out.writeBoolean(bj.playerSoft());
            out.writeInt(bj.dealerVisibleTotal());
            writeStr(out, bj.outcomeLabel(), 64);

            SlotView sl = s.slot() == null ? SlotView.IDLE : s.slot();
            writeStr(out, sl.phase(), 24);
            out.writeLong(sl.stakeMinor());
            out.writeByte(sl.reel0());
            out.writeByte(sl.reel1());
            out.writeByte(sl.reel2());
            out.writeBoolean(sl.peka());
            out.writeInt(sl.profitMultiplier());
            writeStr(out, sl.ticketBonusLabel(), 64);

            CoinflipView cf = s.coinflip() == null ? CoinflipView.IDLE : s.coinflip();
            writeStr(out, cf.phase(), 24);
            out.writeByte(cf.chosenSide());
            out.writeByte(cf.resultSide());
            out.writeLong(cf.stakeMinor());
            writeStr(out, cf.pvpIncomingName(), 32);
            out.writeLong(cf.pvpIncomingMinor());

            writeStr(out, s.notice(), MAX_TEXT_CHARS);
            out.flush();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > MAX_S2C_BYTES) {
                throw new IllegalStateException("casino_s2c exceeds max bytes: " + bytes.length);
            }
            return bytes;
        } catch (IOException ex) {
            throw new IllegalStateException("casino_s2c encode failed", ex);
        }
    }

    public static CasinoSnapshot decodeSnapshotS2C(byte[] data) {
        if (data == null || data.length < 6 || data.length > MAX_S2C_BYTES) {
            throw new IllegalArgumentException("invalid casino_s2c length");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            int magic = in.readInt();
            if (magic != S2C_MAGIC) {
                throw new IllegalArgumentException("bad casino_s2c magic");
            }
            int ver = in.readUnsignedShort();
            if (ver != PROTOCOL_VERSION) {
                throw new IllegalArgumentException("unsupported casino_s2c version " + ver);
            }
            boolean open = in.readBoolean();
            String activeGame = readStr(in, 24);
            long seq = in.readLong();
            long balanceMinor = in.readLong();
            long dailyRemainingMinor = in.readLong();
            long dailyLimitMinor = in.readLong();
            long selectedBetMinor = in.readLong();
            int scale = in.readByte();
            long jackpotPoolMinor = in.readLong();
            int currentStreak = in.readInt();
            int bestStreak = in.readInt();
            boolean feverActive = in.readBoolean();
            long totalWins = in.readLong();
            long totalGames = in.readLong();
            long netProfitMinor = in.readLong();
            long bestPayoutMinor = in.readLong();

            JuiceEvent lastEvent =
                    new JuiceEvent(
                            in.readLong(),
                            readStr(in, 24),
                            readStr(in, MAX_TEXT_CHARS),
                            readStr(in, MAX_TEXT_CHARS),
                            in.readLong(),
                            in.readLong(),
                            in.readLong(),
                            in.readInt());
            CrashView crash =
                    new CrashView(
                            readStr(in, 24),
                            in.readInt(),
                            in.readInt(),
                            in.readInt(),
                            in.readLong(),
                            in.readLong(),
                            readIntList(in, MAX_HISTORY));
            RouletteView roulette =
                    new RouletteView(
                            readStr(in, 24),
                            readStr(in, 24),
                            in.readInt(),
                            in.readLong(),
                            in.readInt(),
                            in.readLong(),
                            readIntList(in, MAX_HISTORY));
            BlackjackView blackjack =
                    new BlackjackView(
                            readStr(in, 24),
                            in.readLong(),
                            in.readBoolean(),
                            in.readBoolean(),
                            in.readBoolean(),
                            readIntList(in, MAX_CARDS),
                            readIntList(in, MAX_CARDS),
                            in.readInt(),
                            in.readBoolean(),
                            in.readInt(),
                            readStr(in, 64));
            SlotView slot =
                    new SlotView(
                            readStr(in, 24),
                            in.readLong(),
                            in.readByte(),
                            in.readByte(),
                            in.readByte(),
                            in.readBoolean(),
                            in.readInt(),
                            readStr(in, 64));
            CoinflipView coinflip =
                    new CoinflipView(
                            readStr(in, 24),
                            in.readByte(),
                            in.readByte(),
                            in.readLong(),
                            readStr(in, 32),
                            in.readLong());
            String notice = readStr(in, MAX_TEXT_CHARS);
            return new CasinoSnapshot(
                    open,
                    activeGame,
                    seq,
                    balanceMinor,
                    dailyRemainingMinor,
                    dailyLimitMinor,
                    selectedBetMinor,
                    scale,
                    jackpotPoolMinor,
                    currentStreak,
                    bestStreak,
                    feverActive,
                    totalWins,
                    totalGames,
                    netProfitMinor,
                    bestPayoutMinor,
                    lastEvent,
                    crash,
                    roulette,
                    blackjack,
                    slot,
                    coinflip,
                    notice);
        } catch (IOException ex) {
            throw new IllegalArgumentException("casino_s2c decode failed", ex);
        }
    }

    public static byte[] encodeActionC2S(CasinoAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid casino_c2s action");
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(96);
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(C2S_MAGIC);
            out.writeShort(PROTOCOL_VERSION);
            writeStr(out, action.verb(), 32);
            writeStr(out, action.arg1() == null ? "" : action.arg1(), MAX_ARG_CHARS);
            out.writeLong(action.arg2());
            out.writeInt(action.arg3());
            out.flush();
            return baos.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("casino_c2s encode failed", ex);
        }
    }

    public static CasinoAction decodeActionC2S(byte[] data) {
        if (data == null || data.length < 8 || data.length > MAX_C2S_BYTES) {
            throw new IllegalArgumentException("invalid casino_c2s length");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            int magic = in.readInt();
            if (magic != C2S_MAGIC) {
                throw new IllegalArgumentException("bad casino_c2s magic");
            }
            int ver = in.readUnsignedShort();
            if (ver != PROTOCOL_VERSION) {
                throw new IllegalArgumentException("unsupported casino_c2s version " + ver);
            }
            String verb = readStr(in, 32);
            String arg1 = readStr(in, MAX_ARG_CHARS);
            long arg2 = in.readLong();
            int arg3 = in.readInt();
            CasinoAction act = new CasinoAction(verb, arg1, arg2, arg3);
            if (!act.isValid()) {
                throw new IllegalArgumentException("invalid casino_c2s fields");
            }
            return act;
        } catch (IOException ex) {
            throw new IllegalArgumentException("casino_c2s decode failed", ex);
        }
    }

    private static void writeStr(DataOutputStream out, String raw, int maxChars) throws IOException {
        String s = raw == null ? "" : raw;
        if (s.length() > maxChars) {
            s = s.substring(0, maxChars);
        }
        byte[] utf = s.getBytes(StandardCharsets.UTF_8);
        out.writeShort(utf.length);
        out.write(utf);
    }

    private static String readStr(DataInputStream in, int maxChars) throws IOException {
        int len = in.readUnsignedShort();
        if (len > maxChars * 4) {
            throw new IllegalArgumentException("string byte length too large: " + len);
        }
        byte[] buf = new byte[len];
        in.readFully(buf);
        String s = new String(buf, StandardCharsets.UTF_8);
        return s.length() > maxChars ? s.substring(0, maxChars) : s;
    }

    private static void writeIntList(DataOutputStream out, List<Integer> list, int max) throws IOException {
        List<Integer> src = list == null ? List.of() : list;
        int count = Math.min(max, src.size());
        out.writeShort(count);
        for (int i = 0; i < count; i++) {
            Integer v = src.get(i);
            out.writeInt(v == null ? 0 : v);
        }
    }

    private static List<Integer> readIntList(DataInputStream in, int max) throws IOException {
        int count = in.readUnsignedShort();
        if (count > max) {
            throw new IllegalArgumentException("int list exceeds max " + max);
        }
        List<Integer> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(in.readInt());
        }
        return List.copyOf(out);
    }
}

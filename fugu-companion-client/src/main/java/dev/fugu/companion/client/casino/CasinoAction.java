package dev.fugu.companion.client.casino;

/** Client-to-server action encoded onto {@code fugu:casino_c2s} ({@code FCK1} v1). */
public record CasinoAction(String verb, String arg1, long arg2, int arg3) {
    public static final int MAX_ARG_CHARS = 64;

    public boolean isValid() {
        return verb != null
                && !verb.isBlank()
                && verb.length() <= 32
                && (arg1 == null || arg1.length() <= MAX_ARG_CHARS);
    }

    public static CasinoAction openGame(String game) {
        return new CasinoAction("OPEN_GAME", game == null ? "LOBBY" : game, 0L, 0);
    }

    public static CasinoAction setBetAmount(long minor) {
        return new CasinoAction("SET_BET", "", minor, 0);
    }

    public static CasinoAction adjustBet(String mode) {
        return new CasinoAction("SET_BET", mode, 0L, 0);
    }

    public static CasinoAction crashStart(long betMinor, int autoCashoutBps) {
        return new CasinoAction("CRASH_START", "", betMinor, autoCashoutBps);
    }

    public static CasinoAction crashCashout() {
        return new CasinoAction("CRASH_CASHOUT", "", 0L, 0);
    }

    public static CasinoAction crashAuto(int autoCashoutBps) {
        return new CasinoAction("CRASH_AUTO", "", 0L, autoCashoutBps);
    }

    public static CasinoAction rouletteSpin(String betType, long betMinor, int targetNumber) {
        return new CasinoAction("ROULETTE_SPIN", betType, betMinor, targetNumber);
    }

    public static CasinoAction bjDeal(long betMinor) {
        return new CasinoAction("BJ_DEAL", "", betMinor, 0);
    }

    public static CasinoAction bjAction(String verb) {
        return new CasinoAction(verb, "", 0L, 0);
    }

    public static CasinoAction slotSpin(long betMinor) {
        return new CasinoAction("SLOT_SPIN", "", betMinor, 0);
    }

    public static CasinoAction coinflipSolo(long betMinor, int side) {
        return new CasinoAction("COINFLIP_SOLO", "", betMinor, side);
    }

    public static CasinoAction coinflipPvp(boolean accept) {
        return new CasinoAction(accept ? "COINFLIP_ACCEPT" : "COINFLIP_DENY", "", 0L, 0);
    }

    public static CasinoAction classic() {
        return new CasinoAction("CLASSIC", "", 0L, 0);
    }

    public static CasinoAction close() {
        return new CasinoAction("CLOSE", "", 0L, 0);
    }
}

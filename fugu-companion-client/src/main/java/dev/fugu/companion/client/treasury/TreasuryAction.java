package dev.fugu.companion.client.treasury;

import java.util.Set;

/** Client-to-server action payload sent over {@code fugu:treasury_c2s} ({@code FTA1} v1). */
public record TreasuryAction(
        String action,
        String tab,
        long amountMinor,
        int intParam1,
        int intParam2,
        boolean boolParam,
        String targetName,
        String note) {

    public static final String ACT_OPEN_TAB = "OPEN_TAB";
    public static final String ACT_REFRESH = "REFRESH";
    public static final String ACT_ADMIN_DIVIDEND = "ADMIN_DIVIDEND";
    public static final String ACT_ADMIN_BOOST_START = "ADMIN_BOOST_START";
    public static final String ACT_ADMIN_BOOST_STOP = "ADMIN_BOOST_STOP";
    public static final String ACT_ADMIN_GRANT = "ADMIN_GRANT";
    public static final String ACT_ADMIN_BURN = "ADMIN_BURN";
    public static final String ACT_ADMIN_AUTO_SET = "ADMIN_AUTO_SET";
    public static final String ACT_OPEN_CLASSIC = "OPEN_CLASSIC";
    public static final String ACT_CLOSE = "CLOSE";

    private static final Set<String> VALID_ACTIONS =
            Set.of(
                    ACT_OPEN_TAB,
                    ACT_REFRESH,
                    ACT_ADMIN_DIVIDEND,
                    ACT_ADMIN_BOOST_START,
                    ACT_ADMIN_BOOST_STOP,
                    ACT_ADMIN_GRANT,
                    ACT_ADMIN_BURN,
                    ACT_ADMIN_AUTO_SET,
                    ACT_OPEN_CLASSIC,
                    ACT_CLOSE);

    public TreasuryAction {
        action = action == null ? "" : action.trim();
        tab = tab == null ? "" : tab.trim();
        amountMinor = Math.max(0L, amountMinor);
        intParam1 = Math.max(0, intParam1);
        intParam2 = Math.max(0, intParam2);
        targetName = targetName == null ? "" : targetName.trim();
        note = note == null ? "" : note.trim();
    }

    public boolean isValid() {
        if (!VALID_ACTIONS.contains(action)) {
            return false;
        }
        return switch (action) {
            case ACT_ADMIN_DIVIDEND, ACT_ADMIN_BURN -> amountMinor > 0L;
            case ACT_ADMIN_BOOST_START -> amountMinor > 0L && intParam1 >= 100 && intParam2 >= 1;
            case ACT_ADMIN_GRANT -> amountMinor > 0L && !targetName.isEmpty();
            default -> true;
        };
    }

    public static TreasuryAction openTab(String tab) {
        return new TreasuryAction(ACT_OPEN_TAB, tab, 0L, 0, 0, false, "", "");
    }

    public static TreasuryAction refresh() {
        return new TreasuryAction(ACT_REFRESH, "", 0L, 0, 0, false, "", "");
    }

    public static TreasuryAction adminDividend(long amountMinor) {
        return new TreasuryAction(
                ACT_ADMIN_DIVIDEND, TreasurySnapshot.TAB_ADMIN, amountMinor, 0, 0, false, "", "");
    }

    public static TreasuryAction adminBoostStart(long budgetMinor, int bonusBps, int durationMinutes) {
        return new TreasuryAction(
                ACT_ADMIN_BOOST_START,
                TreasurySnapshot.TAB_ADMIN,
                budgetMinor,
                bonusBps,
                durationMinutes,
                false,
                "",
                "");
    }

    public static TreasuryAction adminBoostStop() {
        return new TreasuryAction(
                ACT_ADMIN_BOOST_STOP, TreasurySnapshot.TAB_ADMIN, 0L, 0, 0, false, "", "");
    }

    public static TreasuryAction adminGrant(String targetName, long amountMinor, String note) {
        return new TreasuryAction(
                ACT_ADMIN_GRANT, TreasurySnapshot.TAB_ADMIN, amountMinor, 0, 0, false, targetName, note);
    }

    public static TreasuryAction adminBurn(long amountMinor, String note) {
        return new TreasuryAction(
                ACT_ADMIN_BURN, TreasurySnapshot.TAB_ADMIN, amountMinor, 0, 0, false, "", note);
    }

    public static TreasuryAction adminAutoSet(boolean enabled, String mode, long thresholdMinor) {
        return new TreasuryAction(
                ACT_ADMIN_AUTO_SET, TreasurySnapshot.TAB_ADMIN, thresholdMinor, 0, 0, enabled, mode, "");
    }

    public static TreasuryAction openClassic() {
        return new TreasuryAction(ACT_OPEN_CLASSIC, "", 0L, 0, 0, false, "", "");
    }

    public static TreasuryAction close() {
        return new TreasuryAction(ACT_CLOSE, "", 0L, 0, 0, false, "", "");
    }
}

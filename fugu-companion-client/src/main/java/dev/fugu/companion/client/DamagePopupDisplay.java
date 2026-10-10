package dev.fugu.companion.client;

/** Client-side formatting for the short-lived outgoing-damage popup. */
public final class DamagePopupDisplay {
    public static final float KILL_SCALE = 0.72f;
    public static final float HIT_SCALE = 0.88f;
    /** ARGB: kill stays readable but see-through. */
    public static final int KILL_ARGB = 0x8CFF6B6B;
    public static final int HIT_ARGB = 0xD9FFD24A;
    /** GUI pixels below the crosshair. */
    public static final int BELOW_CROSSHAIR_Y = 16;

    private DamagePopupDisplay() {}

    public static String format(String wire) {
        if (wire == null || wire.isBlank()) {
            return "";
        }
        boolean crit = wire.contains("|crit");
        boolean kill = isKill(wire);
        String amount = wire.split("\\|", 2)[0];
        if (amount.isBlank()) {
            return "";
        }
        if (kill) {
            return amount + "!";
        }
        if (crit) {
            return amount + " ✦";
        }
        return amount;
    }

    public static boolean isKill(String wire) {
        return wire != null && wire.contains("|kill");
    }

    public static float hudScale(String wire) {
        return isKill(wire) ? KILL_SCALE : HIT_SCALE;
    }

    public static int hudArgb(String wire) {
        return isKill(wire) ? KILL_ARGB : HIT_ARGB;
    }
}

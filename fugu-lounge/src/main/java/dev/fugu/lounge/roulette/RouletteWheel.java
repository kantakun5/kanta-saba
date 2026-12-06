package dev.fugu.lounge.roulette;

import java.security.SecureRandom;
import java.util.List;
import java.util.Objects;
import java.util.random.RandomGenerator;

/**
 * Pure-Java model of an authentic 37-pocket European single-zero roulette wheel.
 */
public final class RouletteWheel {
    public static final int POCKET_COUNT = 37;

    /**
     * Authentic European single-zero wheel sequence in clockwise order.
     */
    private static final int[] CLOCKWISE_SEQUENCE = {
        0, 32, 15, 19, 4, 21, 2, 25, 17, 34, 6, 27, 13, 36, 11, 30, 8, 23, 10,
        5, 24, 16, 33, 1, 20, 14, 31, 9, 22, 18, 29, 7, 28, 12, 35, 3, 26
    };

    private static final List<Integer> CLOCKWISE_LIST;
    private static final int[] POCKET_TO_WHEEL_INDEX = new int[POCKET_COUNT];
    private static final PocketColor[] POCKET_COLORS = new PocketColor[POCKET_COUNT];
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    static {
        Integer[] boxed = new Integer[POCKET_COUNT];
        for (int i = 0; i < POCKET_COUNT; i++) {
            int pocket = CLOCKWISE_SEQUENCE[i];
            boxed[i] = pocket;
            POCKET_TO_WHEEL_INDEX[pocket] = i;
            POCKET_COLORS[pocket] = PocketColor.BLACK;
        }
        CLOCKWISE_LIST = List.of(boxed);

        POCKET_COLORS[0] = PocketColor.GREEN;
        int[] reds = {1, 3, 5, 7, 9, 12, 14, 16, 18, 19, 21, 23, 25, 27, 30, 32, 34, 36};
        for (int red : reds) {
            POCKET_COLORS[red] = PocketColor.RED;
        }
    }

    private RouletteWheel() {}

    public enum PocketColor {
        GREEN("緑"),
        RED("赤"),
        BLACK("黒");

        private final String labelJp;

        PocketColor(String labelJp) {
            this.labelJp = labelJp;
        }

        public String labelJp() {
            return labelJp;
        }
    }

    public static List<Integer> clockwiseSequence() {
        return CLOCKWISE_LIST;
    }

    public static boolean isValidPocket(int pocket) {
        return pocket >= 0 && pocket < POCKET_COUNT;
    }

    public static PocketColor colorOf(int pocket) {
        requireValidPocket(pocket);
        return POCKET_COLORS[pocket];
    }

    public static boolean isRed(int pocket) {
        return isValidPocket(pocket) && POCKET_COLORS[pocket] == PocketColor.RED;
    }

    public static boolean isBlack(int pocket) {
        return isValidPocket(pocket) && POCKET_COLORS[pocket] == PocketColor.BLACK;
    }

    public static boolean isGreen(int pocket) {
        return isValidPocket(pocket) && POCKET_COLORS[pocket] == PocketColor.GREEN;
    }

    public static int wheelIndex(int pocket) {
        requireValidPocket(pocket);
        return POCKET_TO_WHEEL_INDEX[pocket];
    }

    public static int pocketAtWheelIndex(int idx) {
        if (idx < 0 || idx >= POCKET_COUNT) {
            throw new IllegalArgumentException("Invalid wheel index: " + idx);
        }
        return CLOCKWISE_SEQUENCE[idx];
    }

    public static double pocketAngleDegrees(int pocket) {
        return wheelIndex(pocket) * (360.0 / POCKET_COUNT);
    }

    public static String pocketLabelJp(int pocket) {
        PocketColor color = colorOf(pocket);
        return color.labelJp() + " " + pocket;
    }

    public static int spin() {
        return SECURE_RANDOM.nextInt(POCKET_COUNT);
    }

    public static int spin(RandomGenerator rng) {
        Objects.requireNonNull(rng, "rng");
        return rng.nextInt(POCKET_COUNT);
    }

    private static void requireValidPocket(int pocket) {
        if (!isValidPocket(pocket)) {
            throw new IllegalArgumentException("Invalid roulette pocket: " + pocket);
        }
    }
}

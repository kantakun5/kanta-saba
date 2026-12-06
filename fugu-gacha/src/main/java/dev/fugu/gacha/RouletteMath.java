package dev.fugu.gacha;

import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Pure math for European Neon Roulette (0–36, authentic wheel order & 97.3% RTP).
 */
public final class RouletteMath {
    public static final int POCKET_COUNT = 37;

    /** Authentic single-zero European wheel sequence clockwise. */
    public static final int[] WHEEL_ORDER = {
        0, 32, 15, 19, 4, 21, 2, 25, 17, 34, 6, 27, 13, 36, 11, 30, 8, 23, 10,
        5, 24, 16, 33, 1, 20, 14, 31, 9, 22, 18, 29, 7, 28, 12, 35, 3, 26
    };

    private static final Set<Integer> RED_NUMBERS =
            Set.of(1, 3, 5, 7, 9, 12, 14, 16, 18, 19, 21, 23, 25, 27, 30, 32, 34, 36);

    public enum PocketColor {
        GREEN,
        RED,
        BLACK
    }

    public enum BetType {
        RED("赤 (2x)", 2),
        BLACK("黒 (2x)", 2),
        EVEN("偶数 (2x)", 2),
        ODD("奇数 (2x)", 2),
        LOW("1〜18 (2x)", 2),
        HIGH("19〜36 (2x)", 2),
        DOZEN_1("1st 1〜12 (3x)", 3),
        DOZEN_2("2nd 13〜24 (3x)", 3),
        DOZEN_3("3rd 25〜36 (3x)", 3),
        GREEN_ZERO("0 一点 (36x)", 36),
        STRAIGHT("一点張り (36x)", 36);

        private final String label;
        private final int totalMultiplier;

        BetType(String label, int totalMultiplier) {
            this.label = label;
            this.totalMultiplier = totalMultiplier;
        }

        public String label() {
            return label;
        }

        public int totalMultiplier() {
            return totalMultiplier;
        }

        public static BetType parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return RED;
            }
            String norm = raw.trim().toUpperCase(Locale.ROOT);
            return switch (norm) {
                case "RED", "R", "赤" -> RED;
                case "BLACK", "B", "黒" -> BLACK;
                case "EVEN", "偶", "偶数" -> EVEN;
                case "ODD", "奇", "奇数" -> ODD;
                case "LOW", "1-18" -> LOW;
                case "HIGH", "19-36" -> HIGH;
                case "DOZEN_1", "D1", "1-12" -> DOZEN_1;
                case "DOZEN_2", "D2", "13-24" -> DOZEN_2;
                case "DOZEN_3", "D3", "25-36" -> DOZEN_3;
                case "GREEN_ZERO", "ZERO", "GREEN", "0", "緑" -> GREEN_ZERO;
                case "STRAIGHT", "NUMBER", "NUM" -> STRAIGHT;
                default -> RED;
            };
        }
    }

    private RouletteMath() {}

    public static int spinPocket() {
        return spinPocket(ThreadLocalRandom.current());
    }

    public static int spinPocket(Random rng) {
        return rng.nextInt(POCKET_COUNT);
    }

    public static PocketColor colorOf(int pocket) {
        if (pocket == 0) {
            return PocketColor.GREEN;
        }
        return RED_NUMBERS.contains(pocket) ? PocketColor.RED : PocketColor.BLACK;
    }

    public static boolean isWin(BetType betType, int targetNumber, int winningPocket) {
        if (betType == null || winningPocket < 0 || winningPocket >= POCKET_COUNT) {
            return false;
        }
        return switch (betType) {
            case RED -> colorOf(winningPocket) == PocketColor.RED;
            case BLACK -> colorOf(winningPocket) == PocketColor.BLACK;
            case EVEN -> winningPocket > 0 && winningPocket % 2 == 0;
            case ODD -> winningPocket > 0 && winningPocket % 2 == 1;
            case LOW -> winningPocket >= 1 && winningPocket <= 18;
            case HIGH -> winningPocket >= 19 && winningPocket <= 36;
            case DOZEN_1 -> winningPocket >= 1 && winningPocket <= 12;
            case DOZEN_2 -> winningPocket >= 13 && winningPocket <= 24;
            case DOZEN_3 -> winningPocket >= 25 && winningPocket <= 36;
            case GREEN_ZERO -> winningPocket == 0;
            case STRAIGHT -> targetNumber >= 0 && targetNumber < POCKET_COUNT && winningPocket == targetNumber;
        };
    }

    /** Total return (including stake) on win, 0 on loss. */
    public static long totalPayoutMinor(long stakeMinor, BetType betType, int targetNumber, int winningPocket) {
        if (stakeMinor <= 0L || !isWin(betType, targetNumber, winningPocket)) {
            return 0L;
        }
        return Math.multiplyExact(stakeMinor, betType.totalMultiplier());
    }

    /** Net profit above original stake (transfer amount from treasury). */
    public static long profitMinor(long stakeMinor, BetType betType, int targetNumber, int winningPocket) {
        long total = totalPayoutMinor(stakeMinor, betType, targetNumber, winningPocket);
        return Math.max(0L, total - stakeMinor);
    }

    public static String pocketLabel(int pocket) {
        if (pocket < 0 || pocket >= POCKET_COUNT) {
            return "-";
        }
        return switch (colorOf(pocket)) {
            case GREEN -> "緑 " + pocket;
            case RED -> "赤 " + pocket;
            case BLACK -> "黒 " + pocket;
        };
    }

    public static String colorCode(int pocket) {
        return switch (colorOf(pocket)) {
            case GREEN -> "§a";
            case RED -> "§c";
            case BLACK -> "§7";
        };
    }
}

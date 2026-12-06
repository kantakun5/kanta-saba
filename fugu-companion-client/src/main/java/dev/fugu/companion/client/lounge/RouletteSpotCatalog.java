package dev.fugu.companion.client.lounge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Client-side zero-latency mirror of all 157 canonical European Roulette betting spots
 * (single-zero 0..36, clockwise wheel order, and bitmask coverage).
 */
public final class RouletteSpotCatalog {
    public static final int POCKET_COUNT = 37;
    public static final int TOTAL_SPOT_COUNT = 157;

    private static final int[] WHEEL_SEQUENCE_ARR = {
        0, 32, 15, 19, 4, 21, 2, 25, 17, 34, 6, 27, 13, 36, 11, 30, 8, 23, 10,
        5, 24, 16, 33, 1, 20, 14, 31, 9, 22, 18, 29, 7, 28, 12, 35, 3, 26
    };

    private static final int[] WHEEL_INDEX_BY_POCKET = new int[POCKET_COUNT];
    private static final long RED_MASK;

    private static final List<SpotInfo> ALL_SPOTS;
    private static final Map<String, SpotInfo> BY_ID;

    static {
        for (int i = 0; i < WHEEL_SEQUENCE_ARR.length; i++) {
            WHEEL_INDEX_BY_POCKET[WHEEL_SEQUENCE_ARR[i]] = i;
        }
        int[] reds = {1, 3, 5, 7, 9, 12, 14, 16, 18, 19, 21, 23, 25, 27, 30, 32, 34, 36};
        long rMask = 0L;
        for (int r : reds) {
            rMask |= (1L << r);
        }
        RED_MASK = rMask;

        List<SpotInfo> list = new ArrayList<>(TOTAL_SPOT_COUNT);
        Map<String, SpotInfo> map = new LinkedHashMap<>(TOTAL_SPOT_COUNT * 2);

        // 1. Straight (37): S_0..S_36 (36x)
        for (int n = 0; n <= 36; n++) {
            addSpot(list, map, "S_" + n, "ストレート", String.valueOf(n), 36, new int[] {n});
        }

        // 2. Split (60): 3 zero splits + 24 vertical + 33 horizontal (18x)
        addSpot(list, map, "H_0_1", "スプリット", "0-1", 18, new int[] {0, 1});
        addSpot(list, map, "H_0_2", "スプリット", "0-2", 18, new int[] {0, 2});
        addSpot(list, map, "H_0_3", "スプリット", "0-3", 18, new int[] {0, 3});
        for (int c = 0; c < 12; c++) {
            int b1 = 3 * c + 1;
            int b2 = 3 * c + 2;
            int b3 = 3 * c + 3;
            addSpot(list, map, "H_" + b1 + "_" + b2, "スプリット", b1 + "-" + b2, 18, new int[] {b1, b2});
            addSpot(list, map, "H_" + b2 + "_" + b3, "スプリット", b2 + "-" + b3, 18, new int[] {b2, b3});
        }
        for (int c = 0; c < 11; c++) {
            for (int r = 1; r <= 3; r++) {
                int a = 3 * c + r;
                int b = a + 3;
                addSpot(list, map, "H_" + a + "_" + b, "スプリット", a + "-" + b, 18, new int[] {a, b});
            }
        }

        // 3. Street / Trio (14): ST_0_1_2, ST_0_2_3 + 12 streets (12x)
        addSpot(list, map, "ST_0_1_2", "トリオ", "0-1-2", 12, new int[] {0, 1, 2});
        addSpot(list, map, "ST_0_2_3", "トリオ", "0-2-3", 12, new int[] {0, 2, 3});
        for (int c = 0; c < 12; c++) {
            int n1 = 3 * c + 1;
            int n2 = 3 * c + 2;
            int n3 = 3 * c + 3;
            addSpot(
                    list,
                    map,
                    "ST_" + n1 + "_" + n2 + "_" + n3,
                    "ストリート",
                    n1 + "-" + n2 + "-" + n3,
                    12,
                    new int[] {n1, n2, n3});
        }

        // 4. Corner / First Four (23): C_0_1_2_3 + 22 interior corners (9x)
        addSpot(list, map, "C_0_1_2_3", "ファーストフォー", "0-1-2-3", 9, new int[] {0, 1, 2, 3});
        for (int c = 0; c < 11; c++) {
            int a1 = 3 * c + 1;
            int a2 = 3 * c + 2;
            int a4 = 3 * c + 4;
            int a5 = 3 * c + 5;
            addSpot(
                    list,
                    map,
                    "C_" + a1 + "_" + a2 + "_" + a4 + "_" + a5,
                    "コーナー",
                    a1 + "/" + a2 + "/" + a4 + "/" + a5,
                    9,
                    new int[] {a1, a2, a4, a5});

            int b2 = 3 * c + 2;
            int b3 = 3 * c + 3;
            int b5 = 3 * c + 5;
            int b6 = 3 * c + 6;
            addSpot(
                    list,
                    map,
                    "C_" + b2 + "_" + b3 + "_" + b5 + "_" + b6,
                    "コーナー",
                    b2 + "/" + b3 + "/" + b5 + "/" + b6,
                    9,
                    new int[] {b2, b3, b5, b6});
        }

        // 5. Six Line (11): L_<3c+1>_<3c+6> (6x)
        for (int c = 0; c < 11; c++) {
            int start = 3 * c + 1;
            int end = 3 * c + 6;
            int[] nums = new int[6];
            for (int k = 0; k < 6; k++) {
                nums[k] = start + k;
            }
            addSpot(
                    list,
                    map,
                    "L_" + start + "_" + end,
                    "シックスライン",
                    start + "-" + end,
                    6,
                    nums);
        }

        // 6. Dozens (3): DOZ_1..DOZ_3 (3x)
        addSpot(list, map, "DOZ_1", "ダズン", "1st 12 (1-12)", 3, range(1, 12));
        addSpot(list, map, "DOZ_2", "ダズン", "2nd 12 (13-24)", 3, range(13, 24));
        addSpot(list, map, "DOZ_3", "ダズン", "3rd 12 (25-36)", 3, range(25, 36));

        // 7. Columns (3): COL_1..COL_3 (3x)
        addSpot(list, map, "COL_1", "コラム", "2to1 下段 (1,4..34)", 3, columnNumbers(1));
        addSpot(list, map, "COL_2", "コラム", "2to1 中段 (2,5..35)", 3, columnNumbers(2));
        addSpot(list, map, "COL_3", "コラム", "2to1 上段 (3,6..36)", 3, columnNumbers(0));

        // 8. Even money (6): LOW, HIGH, EVEN, ODD, RED, BLACK (2x)
        addSpot(list, map, "LOW", "ハイ/ロー", "1-18 (LOW)", 2, range(1, 18));
        addSpot(list, map, "HIGH", "ハイ/ロー", "19-36 (HIGH)", 2, range(19, 36));
        addSpot(list, map, "EVEN", "偶奇", "偶数 (EVEN)", 2, filteredNumbers(false));
        addSpot(list, map, "ODD", "偶奇", "奇数 (ODD)", 2, filteredNumbers(true));
        addSpot(list, map, "RED", "赤黒", "赤 (RED)", 2, reds);
        addSpot(list, map, "BLACK", "赤黒", "黒 (BLACK)", 2, blackNumbers());

        ALL_SPOTS = List.copyOf(list);
        BY_ID = Map.copyOf(map);
    }

    private RouletteSpotCatalog() {}

    public record SpotInfo(
            String id,
            String categoryJp,
            String labelJp,
            int totalMultiplier,
            int[] coveredNumbers,
            long pocketMask) {
        public SpotInfo {
            id = id == null ? "" : id;
            categoryJp = categoryJp == null ? "" : categoryJp;
            labelJp = labelJp == null ? "" : labelJp;
            coveredNumbers = coveredNumbers == null ? new int[0] : coveredNumbers.clone();
        }

        public boolean covers(int n) {
            return n >= 0 && n <= 36 && (pocketMask & (1L << n)) != 0L;
        }
    }

    public static boolean isRed(int n) {
        return n >= 1 && n <= 36 && (RED_MASK & (1L << n)) != 0L;
    }

    public static boolean isBlack(int n) {
        return n >= 1 && n <= 36 && (RED_MASK & (1L << n)) == 0L;
    }

    public static boolean isGreen(int n) {
        return n == 0;
    }

    public static int wheelIndex(int pocket) {
        if (pocket < 0 || pocket >= POCKET_COUNT) {
            return -1;
        }
        return WHEEL_INDEX_BY_POCKET[pocket];
    }

    public static double pocketAngleDeg(int pocket) {
        int idx = wheelIndex(pocket);
        if (idx < 0) {
            return 0.0;
        }
        return idx * (360.0 / POCKET_COUNT);
    }

    public static int[] wheelSequence() {
        return WHEEL_SEQUENCE_ARR.clone();
    }

    public static SpotInfo byId(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        return BY_ID.get(id.trim().toUpperCase(Locale.ROOT));
    }

    public static List<SpotInfo> allSpots() {
        return ALL_SPOTS;
    }

    private static void addSpot(
            List<SpotInfo> list,
            Map<String, SpotInfo> map,
            String id,
            String categoryJp,
            String labelJp,
            int totalMultiplier,
            int[] numbers) {
        long mask = 0L;
        for (int n : numbers) {
            mask |= (1L << n);
        }
        SpotInfo info = new SpotInfo(id, categoryJp, labelJp, totalMultiplier, numbers, mask);
        list.add(info);
        map.put(id, info);
    }

    private static int[] range(int start, int end) {
        int[] out = new int[end - start + 1];
        for (int i = 0; i < out.length; i++) {
            out[i] = start + i;
        }
        return out;
    }

    private static int[] columnNumbers(int mod3) {
        int[] out = new int[12];
        int idx = 0;
        for (int n = 1; n <= 36; n++) {
            if (n % 3 == mod3) {
                out[idx++] = n;
            }
        }
        return out;
    }

    private static int[] filteredNumbers(boolean odd) {
        int[] out = new int[18];
        int idx = 0;
        for (int n = 1; n <= 36; n++) {
            if ((n % 2 == 1) == odd) {
                out[idx++] = n;
            }
        }
        return out;
    }

    private static int[] blackNumbers() {
        int[] out = new int[18];
        int idx = 0;
        for (int n = 1; n <= 36; n++) {
            if (isBlack(n)) {
                out[idx++] = n;
            }
        }
        return out;
    }
}

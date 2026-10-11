package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;

final class CraftLevel {
    private CraftLevel() {}

    static int level(int count, int[] thresholds) {
        int safe = Math.max(0, count);
        int level = 1;
        if (thresholds == null) {
            return level;
        }
        for (int i = 0; i < thresholds.length; i++) {
            if (safe >= thresholds[i]) {
                level = i + 1;
            }
        }
        return level;
    }

    static int craftsToNext(int count, int[] thresholds) {
        int current = level(count, thresholds);
        if (thresholds == null || current >= thresholds.length) {
            return 0;
        }
        return Math.max(0, thresholds[current] - Math.max(0, count));
    }

    /** Lv1 is the starting level and is never announced. Each newly reached level is announced once. */
    static List<Integer> levelsToAnnounce(int told, int newLevel) {
        int from = Math.max(told, 1);
        if (newLevel <= from) {
            return List.of();
        }
        ArrayList<Integer> levels = new ArrayList<>();
        for (int level = from + 1; level <= newLevel; level++) {
            levels.add(level);
        }
        return levels;
    }
}

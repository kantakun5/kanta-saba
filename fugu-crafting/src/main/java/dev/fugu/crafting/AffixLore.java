package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;

/** Lore lines are identified by a PDC marker, with a PDC stamp of the tail as a fallback. */
final class AffixLore {
    private AffixLore() {}

    static List<String> lines(AffixRecord record) {
        ArrayList<String> lines = new ArrayList<>();
        for (List<CraftTexts.ColoredSpan> spans : CraftTexts.loreSpans(record)) {
            lines.add(CraftTexts.plain(spans));
        }
        return lines;
    }

    static String stampOf(List<String> lines) {
        return String.join("\n", lines);
    }

    static List<Integer> keptIndices(
            List<String> texts, List<String> insertions, String marker, int ownedTail, String stamp) {
        int size = texts == null ? 0 : texts.size();
        boolean marked = false;
        if (marker != null && !marker.isEmpty()) {
            for (int i = 0; i < size; i++) {
                if (marker.equals(insertionAt(insertions, i))) {
                    marked = true;
                    break;
                }
            }
        }
        ArrayList<Integer> kept = new ArrayList<>();
        if (marked) {
            for (int i = 0; i < size; i++) {
                if (!marker.equals(insertionAt(insertions, i))) {
                    kept.add(i);
                }
            }
            return kept;
        }
        int prefix = size;
        if (ownedTail > 0 && ownedTail <= size && stamp != null && texts != null) {
            List<String> tail = texts.subList(size - ownedTail, size);
            if (stamp.equals(stampOf(tail))) {
                prefix = size - ownedTail;
            }
        }
        for (int i = 0; i < prefix; i++) {
            kept.add(i);
        }
        return kept;
    }

    private static String insertionAt(List<String> insertions, int index) {
        if (insertions == null || index < 0 || index >= insertions.size()) {
            return null;
        }
        return insertions.get(index);
    }
}

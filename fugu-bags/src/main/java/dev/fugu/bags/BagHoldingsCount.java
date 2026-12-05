package dev.fugu.bags;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Tracked totals for bag slots, and which bags differ from the last report. */
final class BagHoldingsCount {
    private BagHoldingsCount() {}

    /**
     * {@code contents == null} is a plain stack. A list is a shulker: the box is not counted,
     * and only that list is (nested contents on those lines are ignored).
     */
    record Slot(String itemId, long count, List<Slot> contents) {
        Slot {
            if (contents != null) {
                contents = List.copyOf(contents);
            }
        }

        static Slot item(String itemId, long count) {
            return new Slot(itemId, count, null);
        }

        static Slot shulker(String itemId, long count, List<Slot> contents) {
            return new Slot(itemId, count, contents == null ? List.of() : contents);
        }

        boolean shulker() {
            return contents != null;
        }
    }

    record Report(String bagId, Map<String, Long> counts) {}

    static Map<String, Long> count(List<Slot> slots, Set<String> trackedIds) {
        if (slots == null || trackedIds == null || trackedIds.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> totals = new LinkedHashMap<>();
        for (Slot slot : slots) {
            add(slot, 1L, 0, trackedIds, totals);
        }
        return totals.isEmpty() ? Map.of() : Map.copyOf(totals);
    }

    static List<Report> diff(Map<String, Map<String, Long>> previous, Map<String, Map<String, Long>> current) {
        Map<String, Map<String, Long>> before = previous == null ? Map.of() : previous;
        Map<String, Map<String, Long>> now = current == null ? Map.of() : current;
        List<Report> reports = new ArrayList<>();
        for (Map.Entry<String, Map<String, Long>> entry : now.entrySet()) {
            Map<String, Long> counts = normalize(entry.getValue());
            if (counts.isEmpty()) {
                continue;
            }
            if (!counts.equals(normalize(before.get(entry.getKey())))) {
                reports.add(new Report(entry.getKey(), counts));
            }
        }
        for (Map.Entry<String, Map<String, Long>> entry : before.entrySet()) {
            Map<String, Long> prior = normalize(entry.getValue());
            if (prior.isEmpty()) {
                continue;
            }
            if (!now.containsKey(entry.getKey()) || normalize(now.get(entry.getKey())).isEmpty()) {
                reports.add(new Report(entry.getKey(), Map.of()));
            }
        }
        return List.copyOf(reports);
    }

    /**
     * Reconciles current non-empty bags against both in-memory previous counts and persisted
     * known-non-empty bag ids from prior sessions (plus existing empty bags on initial sync) so
     * disappeared or emptied bags are purged to zero after server restarts.
     */
    static List<Report> diffWithStartupPurge(
            Map<String, Map<String, Long>> previous,
            Map<String, Map<String, Long>> current,
            Set<String> persistedKnownIds,
            Set<String> emptyExistingIds,
            boolean initialSync) {
        Map<String, Map<String, Long>> before = previous == null ? Map.of() : previous;
        Map<String, Map<String, Long>> now = current == null ? Map.of() : current;
        Map<String, Report> byId = new LinkedHashMap<>();
        for (Report report : diff(before, now)) {
            byId.put(report.bagId(), report);
        }
        if (persistedKnownIds != null) {
            for (String knownId : persistedKnownIds) {
                if (knownId == null || knownId.isBlank() || byId.containsKey(knownId)) {
                    continue;
                }
                if (normalize(now.get(knownId)).isEmpty()) {
                    byId.put(knownId, new Report(knownId, Map.of()));
                }
            }
        }
        if (initialSync && emptyExistingIds != null) {
            for (String emptyId : emptyExistingIds) {
                if (emptyId == null || emptyId.isBlank() || byId.containsKey(emptyId)) {
                    continue;
                }
                if (normalize(now.get(emptyId)).isEmpty()) {
                    byId.put(emptyId, new Report(emptyId, Map.of()));
                }
            }
        }
        return byId.isEmpty() ? List.of() : List.copyOf(byId.values());
    }

    static Set<String> excludeIds(Set<String> sourceIds, Set<String> excludedIds) {
        if (sourceIds == null || sourceIds.isEmpty() || excludedIds == null || excludedIds.isEmpty()) {
            return sourceIds == null ? Set.of() : sourceIds;
        }
        Set<String> filtered = new LinkedHashSet<>(sourceIds);
        filtered.removeAll(excludedIds);
        return filtered.isEmpty() ? Set.of() : Set.copyOf(filtered);
    }

    private static void add(
            Slot slot, long multiplier, int depth, Set<String> trackedIds, Map<String, Long> totals) {
        if (slot == null || slot.count() <= 0L || multiplier <= 0L) {
            return;
        }
        long copies = BagMath.mul(slot.count(), multiplier);
        if (copies <= 0L) {
            return;
        }
        if (slot.shulker()) {
            if (depth >= 1) {
                return;
            }
            for (Slot inner : slot.contents()) {
                add(inner, copies, depth + 1, trackedIds, totals);
            }
            return;
        }
        if (slot.itemId() == null || slot.itemId().isBlank() || !trackedIds.contains(slot.itemId())) {
            return;
        }
        totals.merge(slot.itemId(), copies, BagHoldingsCount::saturatingAdd);
    }

    private static Map<String, Long> normalize(Map<String, Long> counts) {
        if (counts == null || counts.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> out = new LinkedHashMap<>();
        for (Map.Entry<String, Long> entry : counts.entrySet()) {
            if (entry.getKey() == null
                    || entry.getKey().isBlank()
                    || entry.getValue() == null
                    || entry.getValue() <= 0L) {
                continue;
            }
            out.put(entry.getKey(), entry.getValue());
        }
        return out.isEmpty() ? Map.of() : Map.copyOf(out);
    }

    private static long saturatingAdd(long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }
}

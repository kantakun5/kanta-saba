package dev.fugu.minion;

import java.util.ArrayList;
import java.util.List;

/** Picks how many of each pile fit in the remaining daily room. Does not touch inventories. */
public final class MinionSellPlanner {
    private MinionSellPlanner() {}

    public record Pile(String id, String materialKey, long unitMinor, int amount) {}

    public record Take(String id, String materialKey, int count, long minor) {}

    public record Plan(List<Take> takes, long totalMinor) {
        public Plan {
            takes = List.copyOf(takes);
        }

        public boolean empty() {
            return takes.isEmpty();
        }

        public String primaryMaterial() {
            return takes.isEmpty() ? "" : takes.get(0).materialKey();
        }

        public boolean moreThanOneKind() {
            if (takes.size() < 2) {
                return false;
            }
            String first = takes.get(0).materialKey();
            for (Take take : takes) {
                if (!first.equals(take.materialKey())) {
                    return true;
                }
            }
            return false;
        }
    }

    public static Plan plan(List<Pile> piles, long roomMinor) {
        if (piles == null || piles.isEmpty() || roomMinor < 1L) {
            return new Plan(List.of(), 0L);
        }
        long room = roomMinor;
        ArrayList<Take> takes = new ArrayList<>();
        for (Pile pile : piles) {
            if (pile == null || pile.unitMinor() < 1L || pile.amount() < 1 || pile.id() == null) {
                continue;
            }
            long affordable = room / pile.unitMinor();
            if (affordable < 1L) {
                continue;
            }
            int count = (int) Math.min(pile.amount(), affordable);
            long minor;
            try {
                minor = Math.multiplyExact(pile.unitMinor(), (long) count);
            } catch (ArithmeticException ex) {
                continue;
            }
            if (minor < 1L || minor > room) {
                continue;
            }
            takes.add(new Take(pile.id(), pile.materialKey(), count, minor));
            room -= minor;
            if (room < 1L) {
                break;
            }
        }
        return new Plan(takes, roomMinor - room);
    }
}

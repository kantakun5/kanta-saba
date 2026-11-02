package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Picks eligible players and stable MVP winners (D-052). */
public final class HuntSettlement {
    public record Participant(
            UUID playerId,
            double damage,
            int supportUse,
            int supportEffective,
            long lastActivityMs,
            long presentMs) {
        /** Use points plus effective bonus, weighted twice so real interrupts win. */
        public int supportScore() {
            return supportUse + supportEffective * 2;
        }
    }

    public record Result(List<UUID> eligible, Optional<UUID> damageMvp, Optional<UUID> supportMvp) {}

    private HuntSettlement() {}

    public static Result settle(List<Participant> participants, long nowMs, long afkMs) {
        Objects.requireNonNull(participants, "participants");
        List<Participant> ok = new ArrayList<>();
        for (Participant p : participants) {
            if (HuntRules.eligible(
                    nowMs,
                    p.lastActivityMs(),
                    afkMs,
                    p.damage(),
                    p.supportScore())) {
                ok.add(p);
            }
        }
        List<UUID> eligible = ok.stream().map(Participant::playerId).toList();
        Optional<UUID> dmg =
                ok.stream()
                        .max(Comparator.comparingDouble(Participant::damage)
                                .thenComparing(p -> p.playerId().toString()))
                        .filter(p -> p.damage() > 0.0d)
                        .map(Participant::playerId);
        Optional<UUID> sup =
                ok.stream()
                        .max(Comparator.comparingInt(Participant::supportScore)
                                .thenComparing(p -> p.playerId().toString()))
                        .filter(p -> p.supportScore() > 0)
                        .map(Participant::playerId);
        return new Result(eligible, dmg, sup);
    }
}

package dev.fugu.companion.client.combat;

import java.util.List;
import java.util.Optional;

/** Immutable snapshot decoded from {@code fugu:combat_state_s2c}. */
public record CombatStateSnapshot(
        int v,
        String job,
        String jobDisplay,
        String weaponIcon,
        String mode,
        int souls,
        int soulCap,
        int comboIndex,
        long comboRemainMs,
        long comboMaxMs,
        int proofs,
        int passivePoints,
        long dodgeCdMs,
        long dodgeMaxMs,
        long justDodgeMs,
        List<SkillSlotState> slots,
        int storageCount,
        int paperSkillsCount,
        CombatStatsSnapshot stats,
        DummySnapshot dummy,
        String notice) {

    public CombatStateSnapshot {
        job = nonNull(job);
        jobDisplay = nonNull(jobDisplay);
        weaponIcon = nonNull(weaponIcon);
        mode = nonNull(mode);
        slots = slots == null ? List.of() : List.copyOf(slots);
        stats = stats == null ? CombatStatsSnapshot.EMPTY : stats;
        dummy = dummy == null ? DummySnapshot.EMPTY : dummy;
        notice = nonNull(notice);
    }

    public boolean isCombatMode() {
        return "COMBAT".equalsIgnoreCase(mode);
    }

    public Optional<SkillSlotState> slot(int index) {
        for (SkillSlotState s : slots) {
            if (s.slot() == index) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    public record SkillSlotState(
            int slot,
            String id,
            String name,
            boolean evolved,
            int level,
            String rarity,
            String element,
            int soulCost,
            long cdMs,
            long cdMaxMs,
            boolean ult,
            boolean ready) {
        public SkillSlotState {
            id = nonNull(id);
            name = nonNull(name);
            rarity = nonNull(rarity);
            element = nonNull(element);
        }
    }

    public record CombatStatsSnapshot(
            double damagePct,
            double skillDamagePct,
            double critChancePct,
            double critDamagePct,
            double cooldownPct,
            double maxHealthPct,
            double moveSpeedPct,
            double damageReductionPct,
            double soulDamagePct,
            double elementDamagePct,
            double skillRange,
            double castSpeedPct,
            double healingPct,
            double ccResistPct) {
        public static final CombatStatsSnapshot EMPTY =
                new CombatStatsSnapshot(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    public record DummySnapshot(
            boolean active,
            double dps5s,
            double total,
            double maxHit,
            int hits,
            String profile) {
        public static final DummySnapshot EMPTY = new DummySnapshot(false, 0, 0, 0, 0, "");

        public DummySnapshot {
            profile = nonNull(profile);
        }
    }
}

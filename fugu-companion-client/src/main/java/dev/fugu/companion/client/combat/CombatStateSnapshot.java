package dev.fugu.companion.client.combat;

import java.util.ArrayList;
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
        String notice,
        TargetSnapshot target,
        List<PeerActorState> peers) {

    public static final int MAX_PEERS = 24;

    public CombatStateSnapshot {
        job = nonNull(job);
        jobDisplay = nonNull(jobDisplay);
        weaponIcon = nonNull(weaponIcon);
        mode = nonNull(mode);
        slots = slots == null ? List.of() : List.copyOf(slots);
        stats = stats == null ? CombatStatsSnapshot.EMPTY : stats;
        dummy = dummy == null ? DummySnapshot.EMPTY : dummy;
        notice = nonNull(notice);
        target = target == null ? TargetSnapshot.EMPTY : target;
        peers = sanitizePeers(peers);
    }

    public CombatStateSnapshot(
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
        this(
                v,
                job,
                jobDisplay,
                weaponIcon,
                mode,
                souls,
                soulCap,
                comboIndex,
                comboRemainMs,
                comboMaxMs,
                proofs,
                passivePoints,
                dodgeCdMs,
                dodgeMaxMs,
                justDodgeMs,
                slots,
                storageCount,
                paperSkillsCount,
                stats,
                dummy,
                notice,
                TargetSnapshot.EMPTY,
                List.of());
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

    private static double sanitizeNonNegative(double value) {
        if (!Double.isFinite(value) || value < 0.0) {
            return 0.0;
        }
        return value;
    }

    private static List<PeerActorState> sanitizePeers(List<PeerActorState> peers) {
        if (peers == null || peers.isEmpty()) {
            return List.of();
        }
        List<PeerActorState> copy = new ArrayList<>(Math.min(peers.size(), MAX_PEERS));
        for (PeerActorState peer : peers) {
            if (peer != null) {
                copy.add(peer);
                if (copy.size() >= MAX_PEERS) {
                    break;
                }
            }
        }
        return copy.isEmpty() ? List.of() : List.copyOf(copy);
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

    public record TargetSnapshot(
            boolean active,
            String name,
            double hp,
            double maxHp,
            double dist,
            boolean boss,
            List<String> debuffs) {
        public static final int MAX_DEBUFFS = 6;
        public static final TargetSnapshot EMPTY =
                new TargetSnapshot(false, "", 0.0, 0.0, 0.0, false, List.of());

        public TargetSnapshot {
            name = nonNull(name);
            hp = sanitizeNonNegative(hp);
            maxHp = sanitizeNonNegative(maxHp);
            dist = sanitizeNonNegative(dist);
            debuffs = sanitizeDebuffs(debuffs);
        }

        private static List<String> sanitizeDebuffs(List<String> raw) {
            if (raw == null || raw.isEmpty()) {
                return List.of();
            }
            List<String> copy = new ArrayList<>(Math.min(raw.size(), MAX_DEBUFFS));
            for (String code : raw) {
                if (code != null && !code.isBlank()) {
                    copy.add(code);
                    if (copy.size() >= MAX_DEBUFFS) {
                        break;
                    }
                }
            }
            return copy.isEmpty() ? List.of() : List.copyOf(copy);
        }
    }

    public record PeerActorState(String uuid, String job, String mode) {
        public PeerActorState {
            uuid = nonNull(uuid);
            job = nonNull(job);
            mode = nonNull(mode);
        }

        public boolean isCombatMode() {
            return "COMBAT".equalsIgnoreCase(mode);
        }
    }
}

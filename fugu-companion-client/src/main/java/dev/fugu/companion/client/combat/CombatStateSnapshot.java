package dev.fugu.companion.client.combat;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Immutable snapshot decoded from {@code fugu:combat_state_s2c}.
 *
 * <p>B-238 (design §6.1): the S2C root carries {@code equipmentContractVersion} plus a {@code
 * dummyShop} row. The pre-B-238 23-argument and 21-argument constructions remain as secondary
 * constructors (equipment fields default to {@code 0}/{@code null}) so out-of-scope callers
 * ({@code CombatHudOverlay}, {@code CombatB241PhaseB3dTest}) keep compiling unmodified.
 */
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
        List<PeerActorState> peers,
        int equipmentContractVersion,
        DummyShop dummyShop) {

    public static final int MAX_PEERS = 24;

    /** B-238 training-dummy item key (fixed; the FCI1 {@code BUY_DUMMY:v2} action implies it). */
    public static final String DUMMY_STABLE_KEY = "EQ:fugu-combat:training_dummy";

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
                List.of(),
                0,
                null);
    }

    /**
     * Pre-B-238 extended construction (with target/peers). Kept source-compatible for
     * out-of-scope callers ({@code CombatHudOverlay.java:898}, {@code
     * CombatB241PhaseB3dTest.java:294}): equipment fields default to {@code 0} / {@code null}.
     */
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
            String notice,
            TargetSnapshot target,
            List<PeerActorState> peers) {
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
                target,
                peers,
                0,
                null);
    }

    /** Strict B-238 guard: only {@code equipmentContractVersion == 2} enables the dummy buy. */
    public boolean hasStrictEquipmentContract() {
        return EquipmentRejectReason.isStrictEquipmentContractVersion(equipmentContractVersion);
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

    /**
     * B-238 training-dummy shop row (design §6.1), mirroring the server {@code
     * CombatProtocolCodec.DummyShop} field-for-field. {@code quoteId} stays empty until a
     * durable quote exists; the client must keep the purchase action disabled while it is empty.
     */
    public record DummyShop(
            boolean enabled,
            boolean unlocked,
            String itemKey,
            String optionArg,
            long priceMinor,
            String quoteId,
            long catalogGeneration,
            long providerRegEpoch,
            long viewEpoch,
            int placedCount,
            int maxPlaced,
            int ownedCount,
            int maxOwned,
            boolean eligible,
            String reason,
            String traderLocationHint) {
        public DummyShop {
            itemKey = nonNull(itemKey);
            optionArg = nonNull(optionArg);
            quoteId = nonNull(quoteId);
            reason = nonNull(reason);
            traderLocationHint = nonNull(traderLocationHint);
        }

        public static DummyShop disabled() {
            return new DummyShop(false, false, "", "", 0L, "", 0L, 0L, 0L, 0, 2, 0, 2, false, "", "");
        }

        /** True only when the strict root version and this row's quote id both allow buying. */
        public boolean hasUsableEquipmentQuote(int contractVersion) {
            return EquipmentRejectReason.isUsableEquipmentQuote(contractVersion, quoteId);
        }

        /** Player-facing reject reason for this row, or {@code null} when purchasable. */
        public EquipmentRejectReason resolveRejectReason(int contractVersion) {
            if (!EquipmentRejectReason.isStrictEquipmentContractVersion(contractVersion)) {
                return EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED;
            }
            if (!enabled) {
                return EquipmentRejectReason.PURCHASES_DISABLED;
            }
            EquipmentRejectReason parsed = EquipmentRejectReason.parseOrNull(reason);
            if (parsed != null) {
                return parsed;
            }
            if (!unlocked) {
                return EquipmentRejectReason.TRADER_LOCKED;
            }
            if (!EquipmentRejectReason.hasUsableQuoteId(quoteId)) {
                return EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED;
            }
            return null;
        }
    }

    /**
     * ターゲット情報（B-275 §2.6 で弱点・体勢の任意フィールドを末尾追加）。
     *
     * <p>既存 7 引数構築は overload として残し、新フィールドは既定値（弱点なし・体勢非表示）に
     * 正規化する。{@link #EMPTY} も既定値で従来表示と同一になる。</p>
     */
    public record TargetSnapshot(
            boolean active,
            String name,
            double hp,
            double maxHp,
            double dist,
            boolean boss,
            List<String> debuffs,
            String weakness,
            double stance,
            double stanceMax,
            boolean stanceBroken,
            long staggerRemainMs,
            long stanceLockedMs) {
        public static final int MAX_DEBUFFS = 6;
        /** 体勢上限の正規化上限（0..1000）。 */
        public static final double MAX_STANCE_MAX = 1000.0;
        /** 体勢残り時間（ミリ秒）の正規化上限。 */
        public static final long MAX_STANCE_REMAIN_MS = 600_000L;
        /** 弱点コードの上限長。 */
        public static final int MAX_WEAKNESS_CODE_CHARS = 16;
        public static final TargetSnapshot EMPTY =
                new TargetSnapshot(false, "", 0.0, 0.0, 0.0, false, List.of());

        public TargetSnapshot {
            name = nonNull(name);
            hp = sanitizeNonNegative(hp);
            maxHp = sanitizeNonNegative(maxHp);
            dist = sanitizeNonNegative(dist);
            debuffs = sanitizeDebuffs(debuffs);
            weakness = sanitizeWeaknessCode(weakness);
            stanceMax = sanitizeStanceMax(stanceMax);
            stance = sanitizeStance(stance, stanceMax);
            staggerRemainMs = sanitizeRemainMs(staggerRemainMs);
            stanceLockedMs = sanitizeRemainMs(stanceLockedMs);
        }

        /** 既存 7 引数構築（弱点・体勢は既定値）。 */
        public TargetSnapshot(
                boolean active,
                String name,
                double hp,
                double maxHp,
                double dist,
                boolean boss,
                List<String> debuffs) {
            this(active, name, hp, maxHp, dist, boss, debuffs, "", 0.0, 0.0, false, 0L, 0L);
        }

        private static String sanitizeWeaknessCode(String weakness) {
            if (weakness == null) {
                return "";
            }
            String code = weakness.trim().toUpperCase(java.util.Locale.ROOT);
            if (code.isEmpty() || code.length() > MAX_WEAKNESS_CODE_CHARS) {
                return "";
            }
            for (int i = 0; i < code.length(); i++) {
                char c = code.charAt(i);
                if (c < 'A' || c > 'Z') {
                    return "";
                }
            }
            return code;
        }

        private static double sanitizeStanceMax(double stanceMax) {
            if (!Double.isFinite(stanceMax) || stanceMax <= 0.0) {
                return 0.0;
            }
            return Math.min(stanceMax, MAX_STANCE_MAX);
        }

        private static double sanitizeStance(double stance, double stanceMax) {
            if (!Double.isFinite(stance) || stance <= 0.0 || stanceMax <= 0.0) {
                return 0.0;
            }
            return Math.min(stance, stanceMax);
        }

        private static long sanitizeRemainMs(long remainMs) {
            if (remainMs <= 0L) {
                return 0L;
            }
            return Math.min(remainMs, MAX_STANCE_REMAIN_MS);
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

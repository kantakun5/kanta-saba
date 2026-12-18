package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-248 five-route drop pity (design contract 5): CHEST / SILK / FISHING (rod + cast-net) /
 * CRAZY_MOB / SLOT. Every eligible attempt is completed inside one ledger transaction via {@link
 * GachaLedgerDb#evaluateDropPityTx} with an authoritative dedup key, so the natural roll, miss
 * increment, pity firing and ticket grant are one atomic decision. Fail-closed: without an open,
 * non-frozen ledger every resolver returns {@code UNAVAILABLE}/false and grants nothing (the old
 * separate fallback paths are not re-entered from here).
 */
public final class GachaDropPityService
        implements FuguGachaPlugin.CrazyMobTicketResolver,
                FuguGachaPlugin.SilkChestTicketResolver,
                FuguGachaPlugin.FishingTicketResolver {

    private final JavaPlugin plugin;
    private final GachaLedgerDb ledger;
    private final GachaPullService pullService;
    private final GachaDropPityPolicy policy;

    public GachaDropPityService(
            JavaPlugin plugin, GachaLedgerDb ledger, GachaPullService pullService, GachaDropPityPolicy policy) {
        this.plugin = plugin;
        this.ledger = ledger;
        this.pullService = pullService;
        this.policy = policy == null ? GachaDropPityPolicy.defaults() : policy;
    }

    public GachaDropPityPolicy policy() {
        return policy;
    }

    public boolean ledgerAvailable() {
        return ledger != null && ledger.isOpen() && !ledger.isFailClosed();
    }

    // ---- CRAZY_MOB (design 5.2): one call per eligible kill, dedup crazy:<mobUuid> ----

    @Override
    public CrazyMobAttemptResult resolve(Player killer, UUID mobUuid, double ticketChance) {
        if (killer == null || mobUuid == null) {
            return CrazyMobAttemptResult.ineligible(mobUuid);
        }
        if (!ledgerAvailable() || !policy.crazyMobEnabled()) {
            return CrazyMobAttemptResult.unavailable(mobUuid);
        }
        RandomGenerator rng = ThreadLocalRandom.current();
        List<String> natural =
                rng.nextDouble() < ticketChance ? List.of(rollCrazyRarity(rng)) : List.of();
        String pityRarity = rollCrazyRarity(rng);
        GachaLedgerDb.DropPityEvaluation eval =
                ledger.evaluateDropPityTx(
                        killer.getUniqueId(),
                        GachaDropPitySource.CRAZY_MOB,
                        CrazyMobAttemptResult.dedupKeyFor(mobUuid),
                        "SINGLE",
                        natural,
                        pityRarity,
                        policy.threshold(GachaDropPitySource.CRAZY_MOB),
                        policy.configGeneration());
        if (eval.duplicate()) {
            return CrazyMobAttemptResult.duplicate(mobUuid);
        }
        deliver(killer, eval.grantedRarities());
        if (eval.pityTriggered()) {
            killer.sendMessage("§eイカれモブ天井§r 10体目で確定チケット！");
            return CrazyMobAttemptResult.pityHit(mobUuid, firstOr(eval.grantedRarities(), pityRarity));
        }
        if (!natural.isEmpty()) {
            return CrazyMobAttemptResult.naturalHit(mobUuid, eval.grantedRarities(), eval.streakAfter());
        }
        return CrazyMobAttemptResult.miss(mobUuid, eval.streakAfter());
    }

    /** Weighted single crazy-mob pity/natural rarity: DIRT45 POTETO30 COMMON15 UNCOMMON8 RARE2. */
    static String rollCrazyRarity(RandomGenerator rng) {
        return rollCrazyRarity(rng.nextInt(100));
    }

    static String rollCrazyRarity(int roll100) {
        int roll = Math.floorMod(roll100, 100);
        if (roll < 45) return "DIRT";
        if (roll < 75) return "POTETO";
        if (roll < 90) return "COMMON";
        if (roll < 98) return "UNCOMMON";
        return "RARE";
    }

    // ---- SILK (design 5.2): only after the silk probability passed, authoritative attemptId ----

    @Override
    public boolean resolve(Player player, org.bukkit.Location at, UUID attemptId) {
        if (player == null || !player.isOnline() || attemptId == null) {
            return false;
        }
        if (!ledgerAvailable() || !policy.silkEnabled()) {
            return false;
        }
        List<String> natural = rollChestNaturals(false, ThreadLocalRandom.current());
        String pityRarity = GachaFishingOdds.rollRarity(false).name();
        GachaLedgerDb.DropPityEvaluation eval =
                ledger.evaluateDropPityTx(
                        player.getUniqueId(),
                        GachaDropPitySource.SILK,
                        "silk:" + attemptId,
                        "SILK_TOUCH_PROC",
                        natural,
                        pityRarity,
                        policy.threshold(GachaDropPitySource.SILK),
                        policy.configGeneration());
        if (eval.duplicate()) {
            return true; // counted once per authoritative BlockBreakEvent
        }
        deliver(player, eval.grantedRarities());
        if (eval.pityTriggered()) {
            player.sendMessage("§eシルクタッチ天井§r 10回目で確定チケット！");
        }
        return true;
    }

    // ---- FISHING rod + cast-net (design 5.2) ----

    @Override
    public void rollRod(Player player, boolean openWater, UUID caughtEntityUuid) {
        if (!fishingEligible(player)) {
            return;
        }
        if (caughtEntityUuid == null) {
            // No authoritative attempt id: never mint a random dedup key.
            incrementFishingMetric("UNAVAILABLE_OFF");
            return;
        }
        if (!ledgerAvailable() || !policy.fishingEnabled()) {
            return;
        }
        evaluateFishing(player, openWater, "fish-rod:" + caughtEntityUuid, "ROD");
    }

    @Override
    public void rollCastNet(
            Player player, boolean openWater, UUID castBatchUuid, int fishIndex, UUID itemUuid) {
        if (!fishingEligible(player)) {
            return;
        }
        if (castBatchUuid == null || itemUuid == null) {
            incrementFishingMetric("UNAVAILABLE_OFF");
            return;
        }
        if (!policy.castNetEnabled()) {
            // Cast-net pity OFF: natural roll only, and no pity TX is ever opened.
            rollCastNetNaturalOnly(player, openWater);
            return;
        }
        if (!ledgerAvailable() || !policy.fishingEnabled()) {
            return;
        }
        evaluateFishing(
                player,
                openWater,
                "fish-net:" + castBatchUuid + ":" + fishIndex + ":" + itemUuid,
                "CAST_NET");
    }

    private boolean fishingEligible(Player player) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        org.bukkit.GameMode mode = player.getGameMode();
        if (mode != org.bukkit.GameMode.SURVIVAL && mode != org.bukkit.GameMode.ADVENTURE) {
            incrementFishingMetric("INELIGIBLE_REJECTED");
            return false;
        }
        return true;
    }

    private void incrementFishingMetric(String category) {
        if (ledgerAvailable()) {
            ledger.incrementMetric(GachaDropPitySource.FISHING, category);
        }
    }

    private void rollCastNetNaturalOnly(Player player, boolean openWater) {
        if (pullService == null) {
            return;
        }
        int luck = GachaFishingOdds.effectiveLuck(player, openWater);
        double gate = GachaFishingOdds.ticketChance(luck);
        if (ThreadLocalRandom.current().nextDouble() >= gate) {
            return;
        }
        GachaTicketItems.Rarity rarity = GachaFishingOdds.rollRarity(isEndLike(player));
        pullService.deliverTicket(player, rarity, 1);
    }

    private void evaluateFishing(Player player, boolean openWater, String dedupKey, String subSource) {
        int luck = GachaFishingOdds.effectiveLuck(player, openWater); // closed water -> 0
        double gate = GachaFishingOdds.ticketChance(luck);
        boolean endLike = isEndLike(player);
        List<String> natural = List.of();
        if (ThreadLocalRandom.current().nextDouble() < gate) {
            natural = List.of(GachaFishingOdds.rollRarity(endLike).name());
        }
        int threshold = policy.threshold(GachaDropPitySource.FISHING, luck);
        GachaLedgerDb.DropPityEvaluation eval =
                ledger.evaluateDropPityTx(
                        player.getUniqueId(),
                        GachaDropPitySource.FISHING,
                        dedupKey,
                        subSource,
                        natural,
                        GachaFishingOdds.rollRarity(endLike).name(),
                        threshold,
                        policy.configGeneration());
        if (eval.duplicate()) {
            return;
        }
        deliver(player, eval.grantedRarities());
        if (!eval.grantedRarities().isEmpty()) {
            GachaTicketItems.Rarity rarity =
                    GachaTicketItems.Rarity.parse(eval.grantedRarities().get(0)).orElse(null);
            if (rarity != null) {
                double absolute = GachaFishingOdds.rarityAbsoluteChance(luck, endLike, rarity);
                player.sendMessage(
                        "§e釣りチケット§r "
                                + GachaJaNames.ticketRarity(rarity)
                                + (eval.pityTriggered() ? "（天井確定）" : "")
                                + "（"
                                + formatPct(absolute)
                                + "% / 宝釣り"
                                + luck
                                + (openWater ? "" : "・閉水域")
                                + "）");
            }
        }
    }

    // ---- CHEST pity (design 5.1): only independently provenance-verified natural chests ----

    /**
     * Ledger-side chest pity evaluation. The caller ({@code GachaChestListener}) must already have
     * proven natural-chest provenance and inserted the claim rows; unverified chests are counted
     * under {@code PROVENANCE_UNVERIFIED_SKIPPED} by the caller and never reach this method.
     */
    public GachaLedgerDb.DropPityEvaluation evaluateChest(
            Player player, String attemptId, boolean endChest, List<String> naturalRarities) {
        Objects.requireNonNull(player, "player");
        if (!ledgerAvailable() || !policy.chestEnabled()) {
            return new GachaLedgerDb.DropPityEvaluation(
                    false, false, 0, 0, List.of(), "UNAVAILABLE_OFF");
        }
        if (attemptId == null || attemptId.isBlank()) {
            return new GachaLedgerDb.DropPityEvaluation(
                    false, false, 0, 0, List.of(), "UNAVAILABLE_OFF");
        }
        GachaLedgerDb.DropPityEvaluation eval =
                evaluateChestTx(null, player.getUniqueId(), attemptId, endChest, naturalRarities);
        if (!eval.duplicate()) {
            deliver(player, eval.grantedRarities());
        }
        return eval;
    }

    /**
     * Chest pity evaluation inside a caller-owned ledger transaction (claim insert + pity in one
     * TX). {@code conn == null} opens its own TX. Delivers nothing; the caller delivers after
     * commit.
     */
    public GachaLedgerDb.DropPityEvaluation evaluateChestTx(
            java.sql.Connection conn, UUID playerUuid, String attemptId, boolean endChest,
            List<String> naturalRarities) {
        if (attemptId == null || attemptId.isBlank()) {
            return new GachaLedgerDb.DropPityEvaluation(
                    false, false, 0, 0, List.of(), "UNAVAILABLE_OFF");
        }
        try {
            java.util.function.Supplier<GachaLedgerDb.DropPityEvaluation> work =
                    () -> {
                        try {
                            return ledger.evaluateDropPityTx(
                                    conn, playerUuid, GachaDropPitySource.CHEST, attemptId,
                                    endChest ? "END" : "OVERWORLD",
                                    naturalRarities == null ? List.of() : naturalRarities,
                                    GachaFishingOdds.rollRarity(endChest).name(),
                                    policy.threshold(GachaDropPitySource.CHEST),
                                    policy.configGeneration());
                        } catch (java.sql.SQLException ex) {
                            throw new IllegalStateException("chest pity TX evaluation failed", ex);
                        }
                    };
            if (conn != null) {
                return work.get();
            }
            // conn==null path: run the public transactional overload instead.
            return ledger.evaluateDropPityTx(
                    playerUuid, GachaDropPitySource.CHEST, attemptId,
                    endChest ? "END" : "OVERWORLD",
                    naturalRarities == null ? List.of() : naturalRarities,
                    GachaFishingOdds.rollRarity(endChest).name(),
                    policy.threshold(GachaDropPitySource.CHEST),
                    policy.configGeneration());
        } catch (RuntimeException ex) {
            throw ex;
        }
    }

    public void incrementChestMetric(String outcomeCategory) {
        if (ledgerAvailable()) {
            ledger.incrementMetric(GachaDropPitySource.CHEST, outcomeCategory);
        }
    }

    // ---- SLOT pity (design 5.4 leg 4a): eligible settled spins only ----

    /**
     * Evaluates the slot ticket pity for one settled spin. Non-eligible spins ({@code SlotLuck}
     * active, stake below minimum, or the slot pity path disabled) never advance the streak and
     * return the natural bonuses unchanged. Eligible spins evaluate exactly once per {@code
     * spinId}; the 35th eligible spin grants the pity rarity (delivered ×{@code TICKET_PAYOUT} by
     * the caller in leg 4a).
     */
    public GachaLedgerDb.DropPityEvaluation evaluateSlot(
            UUID playerUuid,
            String spinId,
            boolean eligible,
            boolean slotLuckActive,
            List<String> naturalRarities,
            long stakeMinor) {
        // Non-TX convenience overload (tests/legacy callers): no streak snapshot to verify.
        return evaluateSlotTx(null, playerUuid, spinId, eligible, slotLuckActive, naturalRarities,
                stakeMinor, -1);
    }

    /**
     * Slot pity evaluation for leg 4a. Below-minimum spins grant nothing (natural or pity) and
     * never advance the streak. SlotLuck spins grant naturals only and never advance the streak.
     * Eligible spins evaluate the streak inside the caller's TX (or a fresh TX when {@code conn}
     * is null), verifying {@code streakAtStart} when supplied (-1 skips verification).
     */
    public GachaLedgerDb.DropPityEvaluation evaluateSlotTx(
            java.sql.Connection conn,
            UUID playerUuid,
            String spinId,
            boolean minEligible,
            boolean slotLuckActive,
            List<String> naturalRarities,
            long stakeMinor,
            int streakAtStart) {
        List<String> natural = naturalRarities == null ? List.of() : naturalRarities;
        if (!minEligible) {
            return new GachaLedgerDb.DropPityEvaluation(
                    false, false, 0, 0, List.of(), "INELIGIBLE");
        }
        if (slotLuckActive) {
            return new GachaLedgerDb.DropPityEvaluation(
                    false, false, 0, 0, natural, "SLOT_LUCK_EXCLUDED");
        }
        if (!ledgerAvailable() || !policy.slotEnabled()) {
            return new GachaLedgerDb.DropPityEvaluation(
                    false, false, 0, 0, List.of(), "UNAVAILABLE_OFF");
        }
        String pityRarity =
                SlotMath.randomChestTicket(new Random(), (int) Math.min(Integer.MAX_VALUE, stakeMinor)).name();
        try {
            java.util.function.Function<java.sql.Connection, GachaLedgerDb.DropPityEvaluation> eval =
                    c -> {
                        try {
                            if (streakAtStart >= 0) {
                                int current =
                                        GachaLedgerDb.getDropPityCounterLocked(
                                                        c, playerUuid, GachaDropPitySource.SLOT)
                                                .map(GachaLedgerDb.DropPityCounter::missStreak)
                                                .orElse(0);
                                if (current != streakAtStart) {
                                    throw new java.sql.SQLException(
                                            "slot streak_at_start mismatch current=" + current
                                                    + " expected=" + streakAtStart);
                                }
                            }
                            return ledger.evaluateDropPityTx(
                                    c, playerUuid, GachaDropPitySource.SLOT, "slot:" + spinId,
                                    "SPIN_SETTLED", natural, pityRarity,
                                    policy.threshold(GachaDropPitySource.SLOT),
                                    policy.configGeneration());
                        } catch (java.sql.SQLException ex) {
                            throw new IllegalStateException("slot pity TX evaluation failed", ex);
                        }
                    };
            if (conn != null) {
                return eval.apply(conn);
            }
            GachaLedgerDb.DropPityEvaluation[] box = new GachaLedgerDb.DropPityEvaluation[1];
            ledger.inTransaction(
                    c -> {
                        box[0] = eval.apply(c);
                        return null;
                    });
            return box[0];
        } catch (RuntimeException ex) {
            throw ex;
        }
    }

    static List<String> rollChestNaturals(boolean endChest, RandomGenerator rng) {
        List<String> out = new ArrayList<>();
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (!rarity.chestLoot()) {
                continue;
            }
            double pct = GachaChestListener.chance(rarity, endChest);
            if (rng.nextDouble() * 100.0 < pct) {
                out.add(rarity.name());
            }
        }
        return out;
    }

    private void deliver(Player player, List<String> rarities) {
        if (pullService == null || rarities == null) {
            return;
        }
        for (String raw : rarities) {
            GachaTicketItems.Rarity rarity =
                    GachaTicketItems.Rarity.parse(raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT))
                            .orElse(null);
            if (rarity != null) {
                pullService.deliverTicket(player, rarity, 1);
            }
        }
    }

    private static boolean isEndLike(Player player) {
        World.Environment env = player.getWorld().getEnvironment();
        return env == World.Environment.THE_END || env == World.Environment.NETHER;
    }

    private static String firstOr(List<String> values, String fallback) {
        return values == null || values.isEmpty() ? fallback : values.get(0);
    }

    private static String formatPct(double chance01) {
        double pct = chance01 * 100.0;
        return String.format(Locale.ROOT, pct < 0.1 ? "%.4f" : "%.2f", pct);
    }
}

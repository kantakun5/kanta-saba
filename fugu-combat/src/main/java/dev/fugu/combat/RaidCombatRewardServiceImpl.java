package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.RaidSkillRollMath;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StoredSkill;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;
import java.util.random.RandomGenerator;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Default implementation of {@link RaidCombatRewardService}. */
final class RaidCombatRewardServiceImpl implements RaidCombatRewardService {
    static final String PLACEMENT_VIRTUAL_STORAGE = "VIRTUAL_STORAGE";
    static final String PLACEMENT_FALLBACK = "FALLBACK_MAIL_OR_INVENTORY";
    static final String PLACEMENT_FAILED = "FAILED";

    private final CombatConfig config;
    private final PlayerCombatStore store;
    private final CombatTreeService treeService;
    private final MailboxRewards mailbox;
    private final SkillItemFactory itemFactory;

    RaidCombatRewardServiceImpl(
            CombatConfig config,
            PlayerCombatStore store,
            CombatTreeService treeService,
            MailboxRewards mailbox,
            SkillItemFactory itemFactory) {
        this.config = Objects.requireNonNull(config, "config");
        this.store = Objects.requireNonNull(store, "store");
        this.treeService = treeService;
        this.mailbox = mailbox;
        this.itemFactory = itemFactory;
    }

    @Override
    public SkillRollResult openSealedSkillTome(
            Player player, int raidTier, boolean fromBoss, String idempotencyKey) {
        if (player == null) {
            return new SkillRollResult(false, "", "", "", 0, false, PLACEMENT_FAILED, "プレイヤー不在");
        }
        String effectiveKey =
                (idempotencyKey == null || idempotencyKey.isBlank())
                        ? "raid:tome:" + player.getUniqueId() + ":" + UUID.randomUUID()
                        : idempotencyKey;
        return openSealedSkillTome(
                player,
                raidTier,
                fromBoss,
                effectiveKey,
                ThreadLocalRandom.current(),
                item -> deliverFallback(player.getUniqueId(), item, effectiveKey));
    }

    SkillRollResult openSealedSkillTome(
            Player player,
            int raidTier,
            boolean fromBoss,
            String idempotencyKey,
            RandomGenerator rng,
            Predicate<SkillItem> fallbackDeliver) {
        if (player == null) {
            return new SkillRollResult(false, "", "", "", 0, false, PLACEMENT_FAILED, "プレイヤー不在");
        }
        boolean storeHealthy = store.ensureHealthy();
        CombatPlayer data = store.getOrCreate(player);
        CombatJob job = RaidSkillRollMath.resolveJob(data.job());
        RaidSkillRollMath.RolledSkill rolled =
                RaidSkillRollMath.rollSkill(job, raidTier, fromBoss, rng);
        SkillDefinition def = rolled.definition();
        SkillItem item = rolled.item();

        int virtualStorageCap = config.virtualStorageCap();
        boolean storageFull = virtualStorageCap > 0 && data.storage().size() >= virtualStorageCap;
        StoredSkill stored = (storeHealthy && !storageFull) ? data.addSkill(item) : null;
        if (stored != null) {
            store.save(data);
            if (store.trySaveAll()) {
                return new SkillRollResult(
                        true,
                        def.id(),
                        def.name(),
                        item.rarity().display(),
                        item.level(),
                        def.ultimate(),
                        PLACEMENT_VIRTUAL_STORAGE,
                        "スキル(仮想倉庫): "
                                + item.rarity().display()
                                + " "
                                + def.name()
                                + " Lv."
                                + item.level());
            }
            // Persist failed: roll back the in-memory addition before falling back, so the
            // skill is never claimed as virtually stored while actually unsaved.
            data.removeSkill(stored.uid());
        }
        boolean delivered = fallbackDeliver != null && fallbackDeliver.test(item);
        if (delivered) {
            if (storeHealthy) {
                store.save(data);
                store.flush();
            }
            return new SkillRollResult(
                    true,
                    def.id(),
                    def.name(),
                    item.rarity().display(),
                    item.level(),
                    def.ultimate(),
                    PLACEMENT_FALLBACK,
                    "スキル(所持品/郵便): "
                            + item.rarity().display()
                            + " "
                            + def.name()
                            + " Lv."
                            + item.level());
        }
        // Fail-closed: leave store untouched and return ok=false so caller retains the tome.
        return new SkillRollResult(
                false,
                def.id(),
                def.name(),
                item.rarity().display(),
                item.level(),
                def.ultimate(),
                PLACEMENT_FAILED,
                "スキル格納先が満杯のため開封に失敗しました");
    }

    @Override
    public boolean grantRaidExtractionBonus(UUID playerId, long combatXp, int bonusProofs) {
        if (playerId == null
                || combatXp < 0L
                || bonusProofs < 0
                || (combatXp == 0L && bonusProofs == 0)) {
            return false;
        }
        if (!store.ensureHealthy()) {
            return false;
        }
        CombatPlayer data = store.getOrCreate(playerId);
        long oldCombatXp = data.combatXp();
        CombatJob bonusJob = data.job();
        long oldJobXp = bonusJob == null ? 0L : data.jobXp(bonusJob);
        int oldProofs = data.proofs();
        int oldPassivePoints = data.passivePoints();
        long oldMigratedLifetimeXp = data.migratedLifetimeXp();
        boolean grantJob = bonusJob != null && bonusJob.implemented();
        int beforeCombatPoolSp = 0;
        int beforeJobPoolSp = 0;
        if (combatXp > 0L && treeService != null) {
            beforeCombatPoolSp = treeService.combatPoolTotalSp(playerId);
            if (grantJob) {
                beforeJobPoolSp = treeService.jobPoolTotalSp(playerId, bonusJob);
            }
            treeService.grantCombatXp(playerId, combatXp);
            if (grantJob) {
                treeService.grantJobXp(playerId, bonusJob, combatXp);
            }
        }
        if (bonusProofs > 0) {
            data.addProofs(bonusProofs);
        }
        store.save(data);
        if (!store.trySaveAll()) {
            data.combatXp(oldCombatXp);
            if (bonusJob != null) {
                data.jobXp(bonusJob, oldJobXp);
            }
            data.proofs(oldProofs);
            data.passivePoints(oldPassivePoints);
            data.migratedLifetimeXp(oldMigratedLifetimeXp);
            return false;
        }
        if (combatXp > 0L && treeService != null) {
            Player online = Bukkit.getServer() != null ? Bukkit.getPlayer(playerId) : null;
            if (online != null && online.isOnline()) {
                int gainedCombatPoolSp =
                        Math.max(0, treeService.combatPoolTotalSp(playerId) - beforeCombatPoolSp);
                if (gainedCombatPoolSp > 0) {
                    online.sendMessage(
                            "§a[戦闘XP] +"
                                    + combatXp
                                    + " (レイド脱出) → 戦闘SP +"
                                    + gainedCombatPoolSp
                                    + "！ (/runes)");
                }
                if (grantJob) {
                    int gainedJobPoolSp =
                            Math.max(0, treeService.jobPoolTotalSp(playerId, bonusJob) - beforeJobPoolSp);
                    if (gainedJobPoolSp > 0) {
                        online.sendMessage(
                                "§b["
                                        + bonusJob.display()
                                        + "XP] +"
                                        + combatXp
                                        + " → ジョブSP +"
                                        + gainedJobPoolSp
                                        + "！ (/runes)");
                    }
                }
            }
        }
        return true;
    }

    private boolean deliverFallback(UUID playerId, SkillItem item, String idempotencyKey) {
        if (mailbox == null || itemFactory == null || item == null) {
            return false;
        }
        ItemStack stack = itemFactory.create(item);
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        return mailbox.grantSkillItem(playerId, stack, idempotencyKey);
    }
}

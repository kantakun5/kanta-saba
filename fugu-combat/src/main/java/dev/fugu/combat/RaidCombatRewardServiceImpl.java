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
        CombatPlayer data = store.getOrCreate(player);
        CombatJob job = RaidSkillRollMath.resolveJob(data.job());
        RaidSkillRollMath.RolledSkill rolled =
                RaidSkillRollMath.rollSkill(job, raidTier, fromBoss, rng);
        SkillDefinition def = rolled.definition();
        SkillItem item = rolled.item();

        int virtualStorageCap = config.virtualStorageCap();
        boolean storageFull = virtualStorageCap > 0 && data.storage().size() >= virtualStorageCap;
        StoredSkill stored = storageFull ? null : data.addSkill(item);
        if (stored != null) {
            store.save(data);
            store.flush();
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
        boolean delivered = fallbackDeliver != null && fallbackDeliver.test(item);
        if (delivered) {
            store.save(data);
            store.flush();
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
        CombatPlayer data = store.getOrCreate(playerId);
        Player online = Bukkit.getServer() != null ? Bukkit.getPlayer(playerId) : null;
        if (combatXp > 0L && treeService != null) {
            if (online != null && online.isOnline()) {
                treeService.grantCombatXp(online, combatXp, "レイド脱出");
                if (data.job() != null && data.job().implemented()) {
                    treeService.grantJobXp(online, data.job(), combatXp);
                }
            } else {
                treeService.grantCombatXp(playerId, combatXp);
                if (data.job() != null && data.job().implemented()) {
                    treeService.grantJobXp(playerId, data.job(), combatXp);
                }
            }
        }
        if (bonusProofs > 0) {
            data.addProofs(bonusProofs);
        }
        store.save(data);
        store.flush();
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

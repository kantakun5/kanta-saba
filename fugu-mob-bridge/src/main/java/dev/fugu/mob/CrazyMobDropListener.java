package dev.fugu.mob;

import dev.fugu.enchant.FuguEnchantBridgePlugin;
import dev.fugu.enchant.LastPlayerDamager;
import dev.fugu.mob.koma.KomaBattleRequest;
import dev.fugu.mob.koma.KomaBattleRules;
import dev.fugu.mob.koma.KomaBattleService;
import dev.fugu.mob.koma.KomaEntry;
import dev.fugu.mob.koma.KomaParticipant;
import dev.fugu.mob.koma.KomaRewardDeliverer;
import dev.fugu.mob.koma.KomaSoftDeps;
import dev.fugu.mob.koma.KomaSourceKind;
import dev.fugu.mob.koma.KomaTier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Handles single crazy mob drops (ticket 15%, crazy gear 2%) and pack-wipeout mini Koma Battles. */
public final class CrazyMobDropListener implements Listener {
    private final JavaPlugin plugin;
    private final MobBridgeConfig config;
    private final CrazyPackTracker packTracker;
    private final KomaBattleService komaService;
    private final KomaRewardDeliverer deliverer;

    public CrazyMobDropListener(
            JavaPlugin plugin,
            MobBridgeConfig config,
            CrazyPackTracker packTracker,
            KomaBattleService komaService,
            KomaRewardDeliverer deliverer) {
        this.plugin = plugin;
        this.config = config;
        this.packTracker = packTracker;
        this.komaService = komaService;
        this.deliverer = deliverer;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!config.enabled() || !(event.getEntity() instanceof LivingEntity victim)) {
            return;
        }
        Player attacker = resolveAttacker(event);
        if (attacker == null || !isEligibleGameMode(attacker.getGameMode())) {
            return;
        }
        packTracker.recordDamage(
                victim.getUniqueId(),
                attacker.getUniqueId(),
                attacker.getName(),
                event.getFinalDamage());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        if (!config.enabled()) {
            return;
        }
        LivingEntity mob = event.getEntity();
        if (mob.getScoreboardTags().contains(RainbowMobHandler.TAG)) {
            return;
        }
        boolean isCrazy = mob.getScoreboardTags().contains(CrazyMobSpawnListener.TAG);
        Player killer = resolveKiller(mob);
        boolean eligibleKiller = killer != null && isEligibleGameMode(killer.getGameMode());

        if (isCrazy && eligibleKiller) {
            handleSingleCrazyDrops(mob, killer);
        }

        CrazyPackTracker.PackClearResult cleared =
                packTracker.onMobDeath(
                        mob.getUniqueId(),
                        eligibleKiller ? killer.getUniqueId() : null,
                        eligibleKiller ? killer.getName() : null);
        if (cleared != null && !cleared.contributors().isEmpty()) {
            launchPackKomaBattle(cleared);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent event) {
        if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD
                || event.getCause() == EntityRemoveEvent.Cause.DEATH) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity mob)) {
            return;
        }
        CrazyPackTracker.PackClearResult cleared = packTracker.onMobRemoved(mob.getUniqueId());
        if (cleared != null && !cleared.contributors().isEmpty()) {
            launchPackKomaBattle(cleared);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTransform(EntityTransformEvent event) {
        if (!(event.getEntity() instanceof LivingEntity oldMob)
                || !(event.getTransformedEntity() instanceof LivingEntity newMob)) {
            return;
        }
        if (oldMob.getScoreboardTags().contains(CrazyMobSpawnListener.TAG)) {
            newMob.addScoreboardTag(CrazyMobSpawnListener.TAG);
        }
        packTracker.onMobTransformed(oldMob.getUniqueId(), newMob);
    }

    private void handleSingleCrazyDrops(LivingEntity mob, Player killer) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        MobBridgeConfig.CrazyDropsConfig drops = config.crazyDrops();
        String encounterTag = "crazy:" + mob.getUniqueId();

        if (rng.nextDouble() < drops.ticketChance()) {
            String rarity = rollSingleTicketRarity(rng);
            boolean delivered = KomaSoftDeps.deliverGachaTicket(killer, rarity, 1);
            if (!delivered) {
                ItemStack ticket = KomaSoftDeps.createGachaTicket(rarity, 1);
                if (ticket != null) {
                    deliverer.deliverItemOrPending(
                            killer, killer.getUniqueId(), encounterTag + ":t", "ガチャチケ", ticket);
                    delivered = true;
                }
            }
            if (delivered) {
                killer.sendMessage("§e✦ イカれモブ討伐！ §fガチャチケット §7[" + rarity + "§7] ×1");
            }
        }

        if (rng.nextDouble() < drops.gearChance()) {
            ItemStack gear = CrazyGearCatalog.rollGear(CrazyGearCatalog.Tier.SINGLE, rng);
            boolean pending =
                    deliverer.deliverItemOrPending(
                            killer, killer.getUniqueId(), encounterTag + ":g", "イカれ装備", gear);
            killer.sendMessage(
                    "§d§l✦ レアドロップ！ §r専用イカれ装備を入手！"
                            + (pending ? " §e(保留: /loot claim)" : ""));
            killer.playSound(killer.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.3f);
        }
    }

    private void launchPackKomaBattle(CrazyPackTracker.PackClearResult cleared) {
        List<KomaParticipant> participants = new ArrayList<>();
        List<CrazyPackTracker.Contributor> contribs = cleared.contributors();
        for (int i = 0; i < contribs.size(); i++) {
            CrazyPackTracker.Contributor c = contribs.get(i);
            boolean mvp = i == 0 && contribs.size() >= 2;
            participants.add(
                    new KomaParticipant(
                            c.playerId(),
                            c.playerName(),
                            mvp ? 1.15 : 1.0,
                            mvp ? "最多ダメ" : null));
        }
        boolean soloDraft = participants.size() == 1;
        List<KomaEntry> entries =
                buildPackEntries(participants.size(), soloDraft, ThreadLocalRandom.current());
        MobBridgeConfig.KomaBattleConfig kb = config.komaBattle();
        komaService.startBattle(
                new KomaBattleRequest(
                        "pack:" + cleared.packId(),
                        "§6§lイカれパック全滅報酬",
                        KomaSourceKind.CRAZY_PACK,
                        participants,
                        entries,
                        0,
                        kb.selectSeconds(),
                        kb.reselectSeconds(),
                        kb.consolationCoins(),
                        kb.consolationProofs(),
                        soloDraft));
    }

    static List<KomaEntry> buildPackEntries(
            int participantCount, boolean soloDraft, RandomGenerator rng) {
        int count = KomaBattleRules.totalEntryCount(participantCount, soloDraft);
        int bonusPct = KomaBattleRules.multiBonusPercent(participantCount);
        int maxGrand = KomaBattleRules.maxGrandSlots(participantCount, soloDraft);
        int grandPlaced = 0;
        List<KomaEntry> entries = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            KomaTier tier;
            if (soloDraft) {
                tier = i == 0 ? KomaTier.GRAND : i == 1 ? KomaTier.MEDIUM : KomaTier.SMALL;
            } else {
                double grandChance = Math.min(0.65, 0.25 + bonusPct / 100.0);
                if (grandPlaced < maxGrand && (i == 0 || rng.nextDouble() < grandChance)) {
                    tier = KomaTier.GRAND;
                } else if (rng.nextDouble() < 0.55) {
                    tier = KomaTier.MEDIUM;
                } else {
                    tier = KomaTier.SMALL;
                }
            }
            if (tier == KomaTier.GRAND) {
                grandPlaced++;
            }
            entries.add(createPackEntry("pack_" + i, tier, rng));
        }
        return List.copyOf(entries);
    }

    private static KomaEntry createPackEntry(String id, KomaTier tier, RandomGenerator rng) {
        return switch (tier) {
            case GRAND -> {
                if (rng.nextDouble() < 0.65) {
                    ItemStack gear = CrazyGearCatalog.rollGear(CrazyGearCatalog.Tier.PACK_BOSS, rng);
                    yield new KomaEntry(
                            id,
                            KomaTier.GRAND,
                            "§5§l頭目イカれ装備",
                            gear,
                            gear,
                            120 + rng.nextInt(81),
                            1,
                            null,
                            0,
                            0,
                            false,
                            List.of("§7Lv.150〜500（上振れ〜900）の頭目装備！"));
                }
                String rarity = rng.nextBoolean() ? "EPIC" : "RARE";
                ItemStack icon = KomaSoftDeps.createGachaTicket(rarity, 1);
                yield new KomaEntry(
                        id,
                        KomaTier.GRAND,
                        "§d§l" + rarity + " ガチャチケット",
                        icon,
                        null,
                        150,
                        1,
                        rarity,
                        1,
                        0,
                        false,
                        List.of("§7パック全滅の大当たりチケット！"));
            }
            case MEDIUM -> {
                int roll = rng.nextInt(3);
                if (roll == 0) {
                    ItemStack potion = KomaSoftDeps.createRandomExtremePotion(rng, 2);
                    if (potion != null) {
                        yield new KomaEntry(
                                id,
                                KomaTier.MEDIUM,
                                "§d極端ポーション ×2",
                                potion,
                                potion,
                                80,
                                0,
                                null,
                                0,
                                0,
                                false,
                                List.of("§7強力な特殊ポーション 2 本セット"));
                    }
                }
                String rarity = roll == 1 ? "RARE" : "UNCOMMON";
                int cnt = "UNCOMMON".equals(rarity) ? 2 : 1;
                ItemStack icon = KomaSoftDeps.createGachaTicket(rarity, cnt);
                yield new KomaEntry(
                        id,
                        KomaTier.MEDIUM,
                        "§a" + rarity + " チケット ×" + cnt,
                        icon,
                        null,
                        80,
                        0,
                        rarity,
                        cnt,
                        0,
                        false,
                        List.of("§7中当たりチケット報酬"));
            }
            case SMALL -> {
                int roll = rng.nextInt(3);
                if (roll == 0) {
                    ItemStack potion = KomaSoftDeps.createRandomExtremePotion(rng, 1);
                    if (potion != null) {
                        yield new KomaEntry(
                                id,
                                KomaTier.SMALL,
                                "§b極端ポーション ×1",
                                potion,
                                potion,
                                40,
                                0,
                                null,
                                0,
                                0,
                                false,
                                List.of("§7特殊ポーション 1 本"));
                    }
                }
                if (roll == 1) {
                    ItemStack icon = KomaSoftDeps.createGachaTicket("COMMON", 2);
                    yield new KomaEntry(
                            id,
                            KomaTier.SMALL,
                            "§7COMMON チケット ×2",
                            icon,
                            null,
                            40,
                            0,
                            "COMMON",
                            2,
                            0,
                            false,
                            List.of("§7小当たりチケット ×2"));
                }
                Material mat =
                        rng.nextBoolean()
                                ? Material.DIAMOND
                                : rng.nextBoolean() ? Material.EMERALD : Material.GOLDEN_APPLE;
                int amt = mat == Material.DIAMOND ? 3 : mat == Material.EMERALD ? 5 : 2;
                ItemStack matStack = new ItemStack(mat, amt);
                yield new KomaEntry(
                        id,
                        KomaTier.SMALL,
                        "§bレア素材束 (" + mat.name() + " ×" + amt + ")",
                        matStack,
                        matStack,
                        40,
                        0,
                        null,
                        0,
                        0,
                        false,
                        List.of("§7探索に役立つ素材セット"));
            }
        };
    }

    /** Weighted single-mob ticket roll: DIRT 45 / POTETO 30 / COMMON 15 / UNCOMMON 8 / RARE 2. */
    static String rollSingleTicketRarity(RandomGenerator rng) {
        int roll = rng.nextInt(100);
        if (roll < 45) {
            return "DIRT";
        }
        if (roll < 75) {
            return "POTETO";
        }
        if (roll < 90) {
            return "COMMON";
        }
        if (roll < 98) {
            return "UNCOMMON";
        }
        return "RARE";
    }

    static boolean isEligibleGameMode(GameMode mode) {
        return mode != null && mode != GameMode.CREATIVE && mode != GameMode.SPECTATOR;
    }

    private Player resolveKiller(LivingEntity mob) {
        var enchant = plugin.getServer().getPluginManager().getPlugin("FuguEnchantBridge");
        if (enchant instanceof FuguEnchantBridgePlugin && enchant.isEnabled()) {
            return LastPlayerDamager.resolve(mob);
        }
        Player killer = mob.getKiller();
        return killer != null && killer.isOnline() ? killer : null;
    }

    private static Player resolveAttacker(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player p) {
            return p;
        }
        if (event.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player p) {
            return p;
        }
        return null;
    }
}

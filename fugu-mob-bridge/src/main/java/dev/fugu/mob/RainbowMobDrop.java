package dev.fugu.mob;

import dev.fugu.enchant.EnchantBridgeConfig;
import dev.fugu.enchant.EnchantHands;
import dev.fugu.enchant.FuguEnchantBridgePlugin;
import dev.fugu.enchant.LastPlayerDamager;
import dev.fugu.gacha.FuguGachaPlugin;
import dev.fugu.gacha.GachaTicketItems;
import dev.fugu.mob.koma.KomaBattleRequest;
import dev.fugu.mob.koma.KomaBattleRules;
import dev.fugu.mob.koma.KomaBattleService;
import dev.fugu.mob.koma.KomaEntry;
import dev.fugu.mob.koma.KomaParticipant;
import dev.fugu.mob.koma.KomaPendingStore;
import dev.fugu.mob.koma.KomaRewardDeliverer;
import dev.fugu.mob.koma.KomaSoftDeps;
import dev.fugu.mob.koma.KomaSourceKind;
import dev.fugu.mob.koma.KomaTier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

final class RainbowMobDrop {
    private static final int MAX_CACHED_PLAYER_NAMES = 512;

    private final MobBridgeConfig config;
    private final JavaPlugin plugin;
    private final KomaBattleService komaService;
    private final KomaRewardDeliverer deliverer;
    private final KomaPendingStore pendingStore;

    private final Map<UUID, Map<UUID, Double>> damageByMob = new ConcurrentHashMap<>();
    private final Map<UUID, String> playerNames = new ConcurrentHashMap<>();

    RainbowMobDrop(
            MobBridgeConfig config,
            RainbowMobHandler rainbow,
            JavaPlugin plugin,
            KomaBattleService komaService,
            KomaRewardDeliverer deliverer,
            KomaPendingStore pendingStore) {
        this.config = config;
        this.plugin = plugin;
        this.komaService = komaService;
        this.deliverer = deliverer;
        this.pendingStore = pendingStore;
    }

    void recordDamage(UUID mobId, UUID playerId, String playerName, double finalDamage) {
        if (mobId == null || playerId == null || finalDamage <= 0.0) {
            return;
        }
        damageByMob
                .computeIfAbsent(mobId, k -> new ConcurrentHashMap<>())
                .merge(playerId, finalDamage, Double::sum);
        if (playerName != null && !playerName.isBlank()) {
            if (playerNames.size() >= MAX_CACHED_PLAYER_NAMES) {
                playerNames.clear();
            }
            playerNames.put(playerId, playerName);
        }
    }

    void removeMob(UUID mobId) {
        if (mobId != null) {
            damageByMob.remove(mobId);
        }
    }

    void clearLedger() {
        damageByMob.clear();
        playerNames.clear();
    }

    Player resolveKiller(LivingEntity mob) {
        var enchant = plugin.getServer().getPluginManager().getPlugin("FuguEnchantBridge");
        if (enchant instanceof FuguEnchantBridgePlugin && enchant.isEnabled()) {
            return LastPlayerDamager.resolve(mob);
        }
        Player killer = mob.getKiller();
        return killer != null && killer.isOnline() ? killer : null;
    }

    void handleDeath(LivingEntity mob, double maxHealth, Player killer) {
        if (mob == null) {
            return;
        }
        Map<UUID, Double> ledger = damageByMob.remove(mob.getUniqueId());
        UUID killerId =
                killer != null && RainbowMobListener.isDropEligibleGameMode(killer.getGameMode())
                        ? killer.getUniqueId()
                        : null;
        if (killerId != null) {
            playerNames.put(killerId, killer.getName());
        }
        List<UUID> eligibleIds = selectEligibleContributors(ledger, maxHealth, killerId);
        List<KomaParticipant> participants = new ArrayList<>();
        for (int i = 0; i < eligibleIds.size(); i++) {
            UUID pid = eligibleIds.get(i);
            Player online = Bukkit.getPlayer(pid);
            if (online != null
                    && !RainbowMobListener.isDropEligibleGameMode(online.getGameMode())) {
                continue;
            }
            String name =
                    online != null
                            ? online.getName()
                            : playerNames.getOrDefault(pid, pid.toString().substring(0, 8));
            boolean mvp = i == 0 && eligibleIds.size() >= 2;
            participants.add(new KomaParticipant(pid, name, mvp ? 1.15 : 1.0, mvp ? "MVP" : null));
        }
        if (participants.isEmpty()) {
            return;
        }

        ThreadLocalRandom rng = ThreadLocalRandom.current();
        if (participants.size() == 1) {
            UUID soloId = participants.get(0).playerId();
            Player solo = Bukkit.getPlayer(soloId);
            boolean liveSolo = solo != null && solo.isOnline() && !solo.isDead();
            String encounterPrefix = "rgb:" + mob.getUniqueId();
            if (liveSolo) {
                boolean delivered = deliverTickets(solo);
                if (!delivered) {
                    enqueueTicketFallback(solo, soloId, encounterPrefix + ":base", 1);
                }
            } else {
                enqueueTicketFallback(solo, soloId, encounterPrefix + ":base", 1);
            }

            if (rng.nextDouble() < config.rainbowGearChance()) {
                ItemStack gear = CrazyGearCatalog.rollGear(CrazyGearCatalog.Tier.RGB_MYTHIC, rng);
                boolean pending =
                        deliverer != null
                                && deliverer.deliverItemOrPending(
                                        liveSolo ? solo : null,
                                        soloId,
                                        encounterPrefix + ":gear",
                                        "RGB神域装備",
                                        gear);
                if (liveSolo) {
                    solo.sendMessage(
                            "§d§l✦ RGB神域装備ドロップ！ §fLv.1200〜2048 の逸品を獲得！"
                                    + (pending ? " §e(保留: /loot claim)" : ""));
                    solo.playSound(
                            solo.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.15f);
                }
            }
            return;
        }

        // Multi-player RGB defeat: 1 guaranteed かんたもりもり per contributor + Koma Battle!
        String baseEncounter = "rgb:" + mob.getUniqueId();
        for (KomaParticipant p : participants) {
            UUID pid = p.playerId();
            Player online = Bukkit.getPlayer(pid);
            boolean live = online != null && online.isOnline() && !online.isDead();
            boolean delivered = false;
            if (live) {
                delivered = KomaSoftDeps.deliverGachaTicket(online, "MORIMORI", 1);
                if (!delivered) {
                    delivered = deliverTicketsExactOne(online);
                }
            }
            if (!delivered) {
                delivered = enqueueTicketFallback(live ? online : null, pid, baseEncounter + ":base:" + pid, 1);
            }
            if (delivered && online != null && online.isOnline()) {
                online.sendMessage("§d§l✦ RGBモブ協力討伐！ §e確定報酬: §2かんたもりもり ×1");
            }
        }

        if (komaService != null) {
            List<KomaEntry> entries = buildRgbEntries(participants.size(), false, rng);
            MobBridgeConfig.KomaBattleConfig kb = config.komaBattle();
            komaService.startBattle(
                    new KomaBattleRequest(
                            baseEncounter,
                            "§d§l✦ RGBモブ討伐お宝争奪",
                            KomaSourceKind.RGB_MOB,
                            participants,
                            entries,
                            0,
                            kb.selectSeconds(),
                            kb.reselectSeconds(),
                            kb.consolationCoins(),
                            kb.consolationProofs(),
                            false));
        }
    }

    private boolean enqueueTicketFallback(
            Player recipientOrNull, UUID playerId, String idemKey, int count) {
        ItemStack ticket = KomaSoftDeps.createGachaTicket("MORIMORI", count);
        if (ticket != null && deliverer != null) {
            deliverer.deliverItemOrPending(
                    recipientOrNull, playerId, idemKey, "かんたもりもりチケット", ticket);
            return true;
        }
        if (pendingStore != null) {
            pendingStore.enqueueTicket(playerId, "MORIMORI", count, idemKey);
            return true;
        }
        return false;
    }

    /**
     * Returns eligible participant UUIDs sorted by descending damage: anyone dealing >= 1% of
     * maxHealth OR the final killer.
     */
    static List<UUID> selectEligibleContributors(
            Map<UUID, Double> ledger, double maxHealth, UUID killerId) {
        double threshold = Math.max(0.1, maxHealth * 0.01);
        Map<UUID, Double> filtered = new LinkedHashMap<>();
        if (ledger != null) {
            for (Map.Entry<UUID, Double> e : ledger.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) {
                    continue;
                }
                if (e.getValue() >= threshold || e.getKey().equals(killerId)) {
                    filtered.put(e.getKey(), e.getValue());
                }
            }
        }
        if (killerId != null && !filtered.containsKey(killerId)) {
            filtered.put(killerId, 1.0);
        }
        List<UUID> sorted = new ArrayList<>(filtered.keySet());
        sorted.sort(
                Comparator.comparingDouble((UUID id) -> filtered.getOrDefault(id, 0.0)).reversed());
        return List.copyOf(sorted);
    }

    static List<KomaEntry> buildRgbEntries(int participantCount, RandomGenerator rng) {
        return buildRgbEntries(participantCount, false, rng);
    }

    static List<KomaTier> planRgbTiers(
            int participantCount, boolean soloDraft, RandomGenerator rng) {
        int count = KomaBattleRules.totalEntryCount(participantCount, soloDraft);
        int maxGrand = KomaBattleRules.maxGrandSlots(participantCount, soloDraft);
        int grandPlaced = 0;
        List<KomaTier> tiers = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            KomaTier tier;
            if (soloDraft) {
                tier = i == 0 ? KomaTier.GRAND : i == 1 ? KomaTier.MEDIUM : KomaTier.SMALL;
            } else if (grandPlaced < maxGrand && (i == 0 || rng.nextDouble() < 0.45)) {
                tier = KomaTier.GRAND;
            } else if (rng.nextDouble() < 0.55) {
                tier = KomaTier.MEDIUM;
            } else {
                tier = KomaTier.SMALL;
            }
            if (tier == KomaTier.GRAND) {
                grandPlaced++;
            }
            tiers.add(tier);
        }
        return List.copyOf(tiers);
    }

    static List<KomaEntry> buildRgbEntries(
            int participantCount, boolean soloDraft, RandomGenerator rng) {
        List<KomaTier> tiers = planRgbTiers(participantCount, soloDraft, rng);
        List<KomaEntry> entries = new ArrayList<>(tiers.size());
        for (int i = 0; i < tiers.size(); i++) {
            entries.add(createRgbEntry("rgb_" + i, tiers.get(i), rng));
        }
        return List.copyOf(entries);
    }

    private static KomaEntry createRgbEntry(String id, KomaTier tier, RandomGenerator rng) {
        return switch (tier) {
            case GRAND -> {
                if (rng.nextDouble() < 0.65) {
                    ItemStack gear =
                            CrazyGearCatalog.rollGear(CrazyGearCatalog.Tier.RGB_MYTHIC, rng);
                    yield new KomaEntry(
                            id,
                            KomaTier.GRAND,
                            "§b§lRGB 神域装備",
                            gear,
                            gear,
                            300,
                            2,
                            null,
                            0,
                            0,
                            false,
                            List.of("§7Lv.1200〜2048 の神域装備！"));
                }
                int bundle = 3 + rng.nextInt(3);
                ItemStack icon = KomaSoftDeps.createGachaTicket("MORIMORI", bundle);
                yield new KomaEntry(
                        id,
                        KomaTier.GRAND,
                        "§2§lかんたもりもり ×" + bundle,
                        icon,
                        null,
                        250,
                        2,
                        "MORIMORI",
                        bundle,
                        0,
                        false,
                        List.of("§7特盛ガチャチケット " + bundle + "枚束！"));
            }
            case MEDIUM -> {
                boolean godlike = rng.nextBoolean();
                String rarity = godlike ? "GODLIKE" : "MORIMORI";
                int cnt = godlike ? 1 : 2;
                ItemStack icon = KomaSoftDeps.createGachaTicket(rarity, cnt);
                yield new KomaEntry(
                        id,
                        KomaTier.MEDIUM,
                        (godlike ? "§3§lGODLIKE チケット" : "§2§lかんたもりもり ×2"),
                        icon,
                        null,
                        150,
                        1,
                        rarity,
                        cnt,
                        0,
                        false,
                        List.of("§7RGB 中当たり報酬"));
            }
            case SMALL -> {
                boolean morimori = rng.nextBoolean();
                String rarity = morimori ? "MORIMORI" : "LEGENDARY";
                ItemStack icon = KomaSoftDeps.createGachaTicket(rarity, 1);
                if (icon == null) {
                    icon = new ItemStack(Material.DIAMOND, 4);
                }
                yield new KomaEntry(
                        id,
                        KomaTier.SMALL,
                        morimori ? "§2かんたもりもり ×1" : "§6LEGENDARY チケット ×1",
                        icon,
                        null,
                        80,
                        1,
                        rarity,
                        1,
                        0,
                        false,
                        List.of("§7RGB 小当たり報酬"));
            }
        };
    }

    boolean deliverTickets(Player killer) {
        var gachaPlugin = plugin.getServer().getPluginManager().getPlugin("FuguGacha");
        if (!(gachaPlugin instanceof FuguGachaPlugin gacha) || !gachaPlugin.isEnabled()) {
            return false;
        }

        int lootingRolls = resolveLootingRolls(killer);
        int maxExtra =
                Math.max(
                        0,
                        plugin.getConfig()
                                .getInt(
                                        "rainbow-max-extra-tickets",
                                        RainbowMobLoot.DEFAULT_MAX_EXTRA_TICKETS));
        int count =
                RainbowMobLoot.ticketCount(
                        lootingRolls, maxExtra, () -> ThreadLocalRandom.current().nextDouble());
        deliverMorimoriBatches(gacha, killer, count);
        killer.sendMessage(
                "§eモブチケット§r §2かんたもりもり" + (count > 1 ? " §7×" + count : ""));
        return true;
    }

    private boolean deliverTicketsExactOne(Player player) {
        var gachaPlugin = plugin.getServer().getPluginManager().getPlugin("FuguGacha");
        if (!(gachaPlugin instanceof FuguGachaPlugin gacha) || !gachaPlugin.isEnabled()) {
            return false;
        }
        deliverMorimoriBatches(gacha, player, 1);
        return true;
    }

    private static void deliverMorimoriBatches(FuguGachaPlugin gacha, Player player, int count) {
        int remaining = count;
        while (remaining > 0) {
            int batch = Math.min(64, remaining);
            ItemStack ticket = GachaTicketItems.create(GachaTicketItems.Rarity.MORIMORI, batch);
            gacha.pullService().deliverOrPending(player, ticket);
            remaining -= batch;
        }
    }

    /**
     * Full Looting power (same as {@code LootingEnchantListener} — vanilla sword Looting is not
     * subtracted).
     */
    private int resolveLootingRolls(Player killer) {
        var enchantPlugin = plugin.getServer().getPluginManager().getPlugin("FuguEnchantBridge");
        if (!(enchantPlugin instanceof FuguEnchantBridgePlugin enchant) || !enchantPlugin.isEnabled()) {
            return vanillaLootingRolls(killer);
        }
        if (!enchant.bridgeConfig().enabled()) {
            return vanillaLootingRolls(killer);
        }
        EnchantBridgeConfig bridgeConfig = enchant.bridgeConfig();
        int combined =
                EnchantHands.mainOffSum(
                        killer, Enchantment.LOOTING, bridgeConfig.softCap(Enchantment.LOOTING));
        if (combined <= 0) {
            return 0;
        }
        return bridgeConfig.lootingRolls(combined);
    }

    private static int vanillaLootingRolls(Player killer) {
        ItemStack main = killer.getInventory().getItemInMainHand();
        int level = main.getEnchantmentLevel(Enchantment.LOOTING);
        return Math.max(0, level);
    }
}

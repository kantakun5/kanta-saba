package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.random.RandomGenerator;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Soft-dependency bridge for {@code FuguMobBridge}'s {@code KomaBattleService} and {@code
 * CrazyGearCatalog}. Never references {@code dev.fugu.mob.*} outside {@link Bridge}.
 */
public final class HuntKomaBridge {
    private HuntKomaBridge() {}

    public record KomaSettings(
            boolean enabled,
            int autoOpenDelayTicks,
            int selectSeconds,
            int reselectSeconds,
            double mvpWeight,
            int mvpBonusProofs,
            int consolationCoins,
            int consolationProofs) {
        public static KomaSettings fromConfig(FileConfiguration config) {
            if (config == null) {
                return new KomaSettings(true, 60, 20, 10, 1.25d, 2, 50, 1);
            }
            return new KomaSettings(
                    config.getBoolean("hunt.koma-battle.enabled", true),
                    Math.max(0, config.getInt("hunt.koma-battle.auto-open-delay-ticks", 60)),
                    Math.max(5, config.getInt("hunt.koma-battle.select-seconds", 20)),
                    Math.max(5, config.getInt("hunt.koma-battle.reselect-seconds", 10)),
                    config.getDouble("hunt.koma-battle.mvp-weight", 1.25d),
                    Math.max(0, config.getInt("hunt.koma-battle.mvp-bonus-proofs", 2)),
                    Math.max(0, config.getInt("hunt.koma-battle.consolation-coins", 50)),
                    Math.max(0, config.getInt("hunt.koma-battle.consolation-proofs", 1)));
        }
    }

    public static boolean isAvailable() {
        if (Bukkit.getServer() == null || Bukkit.getPluginManager() == null) {
            return false;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguMobBridge");
        if (plugin == null || !plugin.isEnabled()) {
            return false;
        }
        try {
            return Bridge.hasService();
        } catch (LinkageError | RuntimeException ignored) {
            return false;
        }
    }

    public static boolean isCombatAvailable() {
        if (Bukkit.getServer() == null || Bukkit.getPluginManager() == null) {
            return false;
        }
        Plugin combat = Bukkit.getPluginManager().getPlugin("FuguCombat");
        if (combat == null || !combat.isEnabled()) {
            return false;
        }
        try {
            Class<?> svcClass =
                    Class.forName(
                            "dev.fugu.combat.RaidCombatRewardService",
                            false,
                            combat.getClass().getClassLoader());
            return Bukkit.getServicesManager().getRegistration(svcClass) != null;
        } catch (ClassNotFoundException | LinkageError | RuntimeException ignored) {
            return false;
        }
    }

    static HuntKomaLootPlanner.PlannedEntry resolveEntryForAvailability(
            HuntKomaLootPlanner.PlannedEntry planned, boolean combatAvailable) {
        if (planned == null || combatAvailable) {
            return planned;
        }
        return switch (planned.kind()) {
            case COMBAT_SKILL ->
                    new HuntKomaLootPlanner.PlannedEntry(
                            planned.id(),
                            planned.tier(),
                            HuntKomaLootPlanner.RewardKind.GACHA_TICKET,
                            "エピック ガチャチケ ×1",
                            "EPIC",
                            1,
                            0,
                            0,
                            false,
                            0,
                            List.of("中当たり枠", "エピックガチャチケット（戦闘スキル代替）"));
            case PROOFS_BUNDLE ->
                    new HuntKomaLootPlanner.PlannedEntry(
                            planned.id(),
                            planned.tier(),
                            HuntKomaLootPlanner.RewardKind.GACHA_TICKET,
                            "レア ガチャチケ ×1",
                            "RARE",
                            1,
                            0,
                            0,
                            false,
                            0,
                            List.of("中当たり枠", "レアガチャチケット（狩人の証代替）"));
            default -> planned;
        };
    }

    public static String formatAutoOpenHint(int autoOpenDelayTicks) {
        if (autoOpenDelayTicks <= 0) {
            return "即時オープン";
        }
        long seconds = Math.max(1L, Math.round(autoOpenDelayTicks / 20.0d));
        return seconds + "秒後に自動オープン";
    }

    public static String formatHuntKomaBroadcast(
            String bossDisplayName, int autoOpenDelayTicks, boolean coreActive) {
        String safeBoss =
                (bossDisplayName == null || bossDisplayName.isBlank()) ? "ハントボス" : bossDisplayName;
        String openHint = formatAutoOpenHint(autoOpenDelayTicks);
        if (coreActive) {
            return "[Hunt] " + safeBoss + " 撃破！報酬コマバトル開始（" + openHint + " / 手動: /loot）";
        }
        return "[Hunt] " + safeBoss + " 撃破！報酬コマバトル開始（" + openHint + " / /loot ・経済停止中のためコイン付与不可）";
    }

    public static boolean grantMvpProofs(UUID playerId, int proofs) {
        if (playerId == null || proofs <= 0 || !isAvailable()) {
            return false;
        }
        try {
            return Bridge.grantProofs(playerId, proofs);
        } catch (LinkageError | RuntimeException ignored) {
            return false;
        }
    }

    public static String startHuntBattle(
            String encounterId,
            HuntKitKind kitKind,
            KomaSettings settings,
            List<HuntKomaLootPlanner.ParticipantPlan> participants,
            HuntKomaLootPlanner.LootPlan plan,
            RandomGenerator rng,
            Logger logger) {
        if (settings == null
                || !settings.enabled()
                || kitKind == null
                || participants == null
                || participants.isEmpty()
                || plan == null
                || plan.entries().isEmpty()
                || rng == null
                || !isAvailable()) {
            return null;
        }
        try {
            return Bridge.startBattle(encounterId, kitKind, settings, participants, plan, rng);
        } catch (LinkageError | RuntimeException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "hunt koma battle start failed encounter=" + encounterId, ex);
            }
            return null;
        }
    }

    private static final class Bridge {
        private Bridge() {}

        static boolean hasService() {
            return service() != null;
        }

        static boolean grantProofs(UUID playerId, int proofs) {
            return dev.fugu.mob.koma.KomaSoftDeps.grantProofs(playerId, proofs);
        }

        static String startBattle(
                String encounterId,
                HuntKitKind kitKind,
                KomaSettings settings,
                List<HuntKomaLootPlanner.ParticipantPlan> participants,
                HuntKomaLootPlanner.LootPlan plan,
                RandomGenerator rng) {
            dev.fugu.mob.koma.KomaBattleService service = service();
            if (service == null) {
                return null;
            }
            List<dev.fugu.mob.koma.KomaParticipant> komaParticipants = new ArrayList<>(participants.size());
            for (HuntKomaLootPlanner.ParticipantPlan p : participants) {
                komaParticipants.add(
                        new dev.fugu.mob.koma.KomaParticipant(
                                p.playerId(), p.playerName(), p.weight(), p.mvpLabel()));
            }
            boolean combatAvailable = isCombatAvailable();
            List<dev.fugu.mob.koma.KomaEntry> komaEntries = new ArrayList<>(plan.entries().size());
            for (HuntKomaLootPlanner.PlannedEntry planned : plan.entries()) {
                komaEntries.add(toKomaEntry(planned, kitKind, rng, combatAvailable));
            }
            String title = HuntKomaLootPlanner.battleTitle(kitKind.id(), kitKind.displayName());
            dev.fugu.mob.koma.KomaBattleRequest request =
                    new dev.fugu.mob.koma.KomaBattleRequest(
                            "hunt:" + encounterId,
                            title,
                            dev.fugu.mob.koma.KomaSourceKind.HUNT_BOSS,
                            komaParticipants,
                            komaEntries,
                            settings.autoOpenDelayTicks(),
                            settings.selectSeconds(),
                            settings.reselectSeconds(),
                            settings.consolationCoins(),
                            settings.consolationProofs(),
                            plan.soloDraft());
            return service.startBattle(request);
        }

        private static dev.fugu.mob.koma.KomaBattleService service() {
            RegisteredServiceProvider<dev.fugu.mob.koma.KomaBattleService> rsp =
                    Bukkit.getServicesManager()
                            .getRegistration(dev.fugu.mob.koma.KomaBattleService.class);
            return rsp == null ? null : rsp.getProvider();
        }

        private static dev.fugu.mob.koma.KomaTier toKomaTier(HuntKomaLootPlanner.PlannedTier tier) {
            return switch (tier) {
                case GRAND -> dev.fugu.mob.koma.KomaTier.GRAND;
                case MEDIUM -> dev.fugu.mob.koma.KomaTier.MEDIUM;
                case SMALL -> dev.fugu.mob.koma.KomaTier.SMALL;
            };
        }

        private static dev.fugu.mob.koma.KomaEntry toKomaEntry(
                HuntKomaLootPlanner.PlannedEntry rawPlanned,
                HuntKitKind kitKind,
                RandomGenerator rng,
                boolean combatAvailable) {
            HuntKomaLootPlanner.PlannedEntry planned =
                    resolveEntryForAvailability(rawPlanned, combatAvailable);
            dev.fugu.mob.koma.KomaTier tier = toKomaTier(planned.tier());
            return switch (planned.kind()) {
                case CRAZY_GEAR_HUNT_BOSS -> {
                    ItemStack gear =
                            dev.fugu.mob.CrazyGearCatalog.rollGear(
                                    dev.fugu.mob.CrazyGearCatalog.Tier.HUNT_BOSS, kitKind.id(), rng);
                    if (gear != null && !gear.getType().isAir()) {
                        yield new dev.fugu.mob.koma.KomaEntry(
                                planned.id(),
                                tier,
                                planned.displayName(),
                                gear.clone(),
                                gear,
                                0,
                                0,
                                null,
                                0,
                                0,
                                false,
                                planned.loreLines());
                    }
                    ItemStack fallbackIcon = ticketIcon("LEGENDARY", 1, "レジェンダリー ガチャチケ ×1");
                    yield new dev.fugu.mob.koma.KomaEntry(
                            planned.id(),
                            tier,
                            "レジェンダリー ガチャチケ ×1",
                            fallbackIcon,
                            null,
                            0,
                            0,
                            "LEGENDARY",
                            1,
                            0,
                            false,
                            planned.loreLines());
                }
                case GACHA_TICKET -> {
                    ItemStack icon =
                            ticketIcon(
                                    planned.gachaTicketRarity(),
                                    planned.gachaTicketCount(),
                                    planned.displayName());
                    yield new dev.fugu.mob.koma.KomaEntry(
                            planned.id(),
                            tier,
                            planned.displayName(),
                            icon,
                            null,
                            0,
                            0,
                            planned.gachaTicketRarity(),
                            planned.gachaTicketCount(),
                            0,
                            false,
                            planned.loreLines());
                }
                case PROOFS_BUNDLE -> {
                    ItemStack icon =
                            namedIcon(
                                    Material.AMETHYST_SHARD,
                                    planned.displayName(),
                                    Math.max(1, planned.proofs()));
                    yield new dev.fugu.mob.koma.KomaEntry(
                            planned.id(),
                            tier,
                            planned.displayName(),
                            icon,
                            null,
                            0,
                            planned.proofs(),
                            null,
                            0,
                            0,
                            false,
                            planned.loreLines());
                }
                case COMBAT_SKILL -> {
                    ItemStack icon = namedIcon(Material.NETHER_STAR, planned.displayName(), 1);
                    yield new dev.fugu.mob.koma.KomaEntry(
                            planned.id(),
                            tier,
                            planned.displayName(),
                            icon,
                            null,
                            0,
                            0,
                            null,
                            0,
                            planned.combatSkillRollTier(),
                            planned.combatSkillFromBoss(),
                            planned.loreLines());
                }
                case EXTREME_POTION -> {
                    ItemStack potion =
                            dev.fugu.mob.koma.KomaSoftDeps.createRandomExtremePotion(
                                    rng, planned.itemCount());
                    if (potion == null || potion.getType().isAir()) {
                        ItemStack fallbackApple = new ItemStack(Material.GOLDEN_APPLE, 4);
                        yield new dev.fugu.mob.koma.KomaEntry(
                                planned.id(),
                                tier,
                                "金リンゴ ×4",
                                fallbackApple.clone(),
                                fallbackApple,
                                0,
                                0,
                                null,
                                0,
                                0,
                                false,
                                planned.loreLines());
                    }
                    yield new dev.fugu.mob.koma.KomaEntry(
                            planned.id(),
                            tier,
                            planned.displayName(),
                            potion.clone(),
                            potion,
                            0,
                            0,
                            null,
                            0,
                            0,
                            false,
                            planned.loreLines());
                }
                case RARE_MATERIAL_NETHERITE_SCRAP -> {
                    ItemStack scrap = new ItemStack(Material.NETHERITE_SCRAP, planned.itemCount());
                    yield new dev.fugu.mob.koma.KomaEntry(
                            planned.id(),
                            tier,
                            planned.displayName(),
                            scrap.clone(),
                            scrap,
                            0,
                            0,
                            null,
                            0,
                            0,
                            false,
                            planned.loreLines());
                }
                case RARE_MATERIAL_ECHO_SHARD -> {
                    ItemStack shard = new ItemStack(Material.ECHO_SHARD, planned.itemCount());
                    yield new dev.fugu.mob.koma.KomaEntry(
                            planned.id(),
                            tier,
                            planned.displayName(),
                            shard.clone(),
                            shard,
                            0,
                            0,
                            null,
                            0,
                            0,
                            false,
                            planned.loreLines());
                }
            };
        }

        private static ItemStack ticketIcon(String rarity, int count, String fallbackName) {
            ItemStack created =
                    dev.fugu.mob.koma.KomaSoftDeps.createGachaTicket(rarity, Math.max(1, count));
            if (created != null && !created.getType().isAir()) {
                return created;
            }
            return namedIcon(Material.PAPER, fallbackName, Math.max(1, count));
        }

        private static ItemStack namedIcon(Material material, String name, int count) {
            ItemStack stack = new ItemStack(material, Math.max(1, Math.min(64, count)));
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                meta.displayName(Component.text(name));
                stack.setItemMeta(meta);
            }
            return stack;
        }
    }
}

package dev.fugu.raid;

import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Soft-dependency bridge for {@code FuguCombat}'s {@code RaidCombatRewardService}. Isolates all
 * {@code dev.fugu.combat.*} references inside {@link Bridge} so servers without FuguCombat never hit
 * {@link NoClassDefFoundError}.
 */
public final class RaidCombatSoftDep {
    public record TomeOpenOutcome(
            boolean ok,
            String skillId,
            String skillName,
            String rarityDisplay,
            int level,
            boolean ultimate,
            String placement,
            String message) {
        public static TomeOpenOutcome failClosed(String message) {
            return new TomeOpenOutcome(false, "", "", "", 0, false, "", message);
        }
    }

    interface CombatGateway {
        TomeOpenOutcome openSealedTome(
                Player player, int raidTier, boolean fromBoss, String idempotencyKey);

        boolean grantExtractionBonus(UUID playerId, long combatXp, int bonusProofs);
    }

    private final Logger logger;
    private final CombatGateway gateway;

    public RaidCombatSoftDep(JavaPlugin plugin) {
        this(Objects.requireNonNull(plugin, "plugin").getLogger(), null);
    }

    RaidCombatSoftDep(Logger logger, CombatGateway gateway) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.gateway = gateway;
    }

    public static boolean available() {
        if (Bukkit.getServer() == null || Bukkit.getPluginManager() == null) {
            return false;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguCombat");
        return plugin != null && plugin.isEnabled();
    }

    public TomeOpenOutcome openSealedSkillTome(
            Player player, int raidTier, boolean fromBoss, String idempotencyKey) {
        if (player == null || idempotencyKey == null || idempotencyKey.isBlank()) {
            return TomeOpenOutcome.failClosed("開封パラメータが無効です。");
        }
        if (gateway != null) {
            try {
                TomeOpenOutcome res =
                        gateway.openSealedTome(player, raidTier, fromBoss, idempotencyKey);
                return res != null
                        ? res
                        : TomeOpenOutcome.failClosed("スキル生成サービスが応答しませんでした。");
            } catch (RuntimeException | LinkageError ex) {
                logger.log(Level.WARNING, "RaidCombatSoftDep gateway threw on openSealedTome", ex);
                return TomeOpenOutcome.failClosed("スキル生成中にエラーが発生しました。");
            }
        }
        if (!available()) {
            return TomeOpenOutcome.failClosed("戦闘システム（FuguCombat）が稼働していないため開封できません。");
        }
        try {
            return Bridge.openSealedTome(player, raidTier, fromBoss, idempotencyKey, logger);
        } catch (LinkageError | RuntimeException ex) {
            logger.log(Level.WARNING, "FuguCombat openSealedSkillTome bridge failed", ex);
            return TomeOpenOutcome.failClosed("戦闘システム連携エラーのため封印書は消費されませんでした。");
        }
    }

    public boolean grantExtractionBonus(UUID playerId, RaidTier tier) {
        if (playerId == null || tier == null) {
            return false;
        }
        long xp = extractionCombatXp(tier);
        int proofs = extractionProofs(tier);
        if (gateway != null) {
            try {
                return gateway.grantExtractionBonus(playerId, xp, proofs);
            } catch (RuntimeException | LinkageError ex) {
                logger.log(Level.WARNING, "RaidCombatSoftDep gateway threw on grantExtractionBonus", ex);
                return false;
            }
        }
        if (!available()) {
            return false;
        }
        try {
            return Bridge.grantBonus(playerId, xp, proofs, logger);
        } catch (LinkageError | RuntimeException ex) {
            logger.log(Level.WARNING, "FuguCombat grantRaidExtractionBonus bridge failed", ex);
            return false;
        }
    }

    public static long extractionCombatXp(RaidTier tier) {
        if (tier == null) {
            return 250L;
        }
        return switch (tier) {
            case TIER_1 -> 250L;
            case TIER_2 -> 500L;
            case TIER_3 -> 1_000L;
            case TIER_4 -> 1_800L;
        };
    }

    public static int extractionProofs(RaidTier tier) {
        if (tier == null) {
            return 1;
        }
        return switch (tier) {
            case TIER_1 -> 1;
            case TIER_2 -> 2;
            case TIER_3 -> 4;
            case TIER_4 -> 6;
        };
    }

    private static final class Bridge {
        private Bridge() {}

        static TomeOpenOutcome openSealedTome(
                Player player,
                int raidTier,
                boolean fromBoss,
                String idempotencyKey,
                Logger logger) {
            RegisteredServiceProvider<dev.fugu.combat.RaidCombatRewardService> rsp =
                    Bukkit.getServicesManager()
                            .getRegistration(dev.fugu.combat.RaidCombatRewardService.class);
            if (rsp == null || rsp.getProvider() == null) {
                return TomeOpenOutcome.failClosed("スキル報酬サービスが見つかりません。");
            }
            dev.fugu.combat.RaidCombatRewardService.SkillRollResult res =
                    rsp.getProvider().openSealedSkillTome(player, raidTier, fromBoss, idempotencyKey);
            if (res == null) {
                return TomeOpenOutcome.failClosed("スキル報酬サービスが空結果を返しました。");
            }
            return new TomeOpenOutcome(
                    res.ok(),
                    res.skillId() == null ? "" : res.skillId(),
                    res.skillName() == null ? "" : res.skillName(),
                    res.rarityDisplay() == null ? "" : res.rarityDisplay(),
                    res.level(),
                    res.ultimate(),
                    res.placement() == null ? "" : res.placement(),
                    res.message() == null ? "" : res.message());
        }

        static boolean grantBonus(UUID playerId, long xp, int proofs, Logger logger) {
            RegisteredServiceProvider<dev.fugu.combat.RaidCombatRewardService> rsp =
                    Bukkit.getServicesManager()
                            .getRegistration(dev.fugu.combat.RaidCombatRewardService.class);
            if (rsp == null || rsp.getProvider() == null) {
                return false;
            }
            return rsp.getProvider().grantRaidExtractionBonus(playerId, xp, proofs);
        }
    }
}

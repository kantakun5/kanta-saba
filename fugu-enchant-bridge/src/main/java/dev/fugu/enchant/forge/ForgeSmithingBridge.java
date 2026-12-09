package dev.fugu.enchant.forge;

import dev.fugu.api.skill.SmithingSkillService;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Isolated runtime bridge to {@link SmithingSkillService} (in {@code fugu-core-api}).
 *
 * <p>Kept out of {@link ForgeSessionService}'s constant pool so {@code FuguEnchantBridge} degrades
 * gracefully to NOOP bonuses even if loaded alongside an older {@code FuguCore} jar.
 */
final class ForgeSmithingBridge {
    record SkillSnapshot(
            int level,
            double successBonusPct,
            double greatSuccessBonusPct,
            double critFailReductionPct,
            double curseResistFactor) {
        static final SkillSnapshot DEFAULT = new SkillSnapshot(1, 0.0, 0.0, 0.0, 0.0);
    }

    private static volatile boolean apiUnavailable;

    private ForgeSmithingBridge() {}

    static SkillSnapshot query(UUID playerId) {
        if (playerId == null || apiUnavailable) {
            return SkillSnapshot.DEFAULT;
        }
        try {
            return ApiHolder.query(playerId);
        } catch (LinkageError err) {
            apiUnavailable = true;
            return SkillSnapshot.DEFAULT;
        } catch (RuntimeException ex) {
            return SkillSnapshot.DEFAULT;
        }
    }

    static void recordAttempt(
            Logger logger,
            UUID playerId,
            String outcome,
            int maxTargetLevel,
            int selectedEnchantCount,
            long chargedMinor,
            boolean curseInflicted,
            int resultingMaxLevel) {
        if (playerId == null || apiUnavailable) {
            return;
        }
        try {
            ApiHolder.recordAttempt(
                    playerId,
                    outcome,
                    maxTargetLevel,
                    selectedEnchantCount,
                    chargedMinor,
                    curseInflicted,
                    resultingMaxLevel);
        } catch (LinkageError err) {
            apiUnavailable = true;
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "SmithingSkillService.recordForgeAttempt failed", ex);
            }
        }
    }

    private static final class ApiHolder {
        private static SmithingSkillService service() {
            RegisteredServiceProvider<SmithingSkillService> reg =
                    Bukkit.getServicesManager().getRegistration(SmithingSkillService.class);
            return reg != null && reg.getProvider() != null
                    ? reg.getProvider()
                    : SmithingSkillService.NOOP;
        }

        static SkillSnapshot query(UUID playerId) {
            SmithingSkillService svc = service();
            return new SkillSnapshot(
                    Math.max(1, svc.getSmithingLevel(playerId)),
                    ForgeMath.clampSmithingSuccessBonus(svc.getSuccessBonusPct(playerId)),
                    ForgeMath.clampSmithingGreatBonus(svc.getGreatSuccessBonusPct(playerId)),
                    ForgeMath.clampSmithingCritFailReduction(svc.getCritFailReductionPct(playerId)),
                    ForgeMath.clampCurseResistFactor(svc.getCurseResistFactor(playerId)));
        }

        static void recordAttempt(
                UUID playerId,
                String outcome,
                int maxTargetLevel,
                int selectedEnchantCount,
                long chargedMinor,
                boolean curseInflicted,
                int resultingMaxLevel) {
            service()
                    .recordForgeAttempt(
                            new SmithingSkillService.ForgeAttemptRecord(
                                    playerId,
                                    outcome,
                                    maxTargetLevel,
                                    selectedEnchantCount,
                                    chargedMinor,
                                    curseInflicted,
                                    resultingMaxLevel));
        }
    }
}

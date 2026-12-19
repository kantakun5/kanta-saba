package dev.fugu.cooking.core;

import dev.fugu.api.skill.BossProcessingRewards;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.cooking.catalog.DishDefinition;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * B-268: ボス料理の完成確定時に農林料理師へ生活職XPのみを付与する記録ヘルパ。
 *
 * <p>確定値: {@link BossProcessingRewards#ACTION_BOSS_COOK}・40 XP/品・コイン0。
 * 1品 = 1回の完成で {@code count=1}（人数分/皿数で水増ししない）。
 * 付与はゲートONかつ完成した料理がボス料理の場合のみで、拒否・失敗・キャンセルでは
 * 呼ばれない（呼び出し側が完成確定時のみ本ヘルパを呼ぶ）。</p>
 *
 * <p>メインスレッド同期 SQLite を避けるため {@link #recordAsync} は
 * 非同期スケジュールで実行し、例外は握ってログのみとする（調理結果を壊さない）。
 * {@link #recordNow} はテスト可能な同期記録そのもので、条件外では
 * {@link LifeSkillService#recordActivity} を一切呼ばず空を返す。</p>
 */
public final class BossCookXpRecorder {

    private BossCookXpRecorder() {}

    /** XP 記録の対象か（ゲートONのボス料理のみ）。 */
    public static boolean shouldRecord(DishDefinition dish, boolean bossDishesEnabled) {
        return bossDishesEnabled && dish != null && dish.isBossDish();
    }

    /**
     * 同期記録（テスト可能）。対象外・料理人不明の場合はサービスを呼ばず空を返す。
     * 対象の場合は {@link BossProcessingRewards#record} 経由で1回だけ記録する
     * （サービスがnull/壊れていても同ヘルパが握って REJECTED を返す）。
     */
    public static Optional<LifeSkillService.ActivityRecordResult> recordNow(
            LifeSkillService service,
            DishDefinition dish,
            boolean bossDishesEnabled,
            UUID chefUuid,
            String worldId,
            Instant completedAt) {
        if (!shouldRecord(dish, bossDishesEnabled) || chefUuid == null) {
            return Optional.empty();
        }
        Instant at = completedAt != null ? completedAt : Instant.now();
        return Optional.of(BossProcessingRewards.record(
                service,
                BossProcessingRewards.ACTION_BOSS_COOK,
                chefUuid,
                sanitizeWorldId(worldId),
                1,
                at));
    }

    /**
     * 非同期記録。対象外の場合はスケジュールせず {@code false}。
     * 例外は全て握り、調理結果へ影響させない。
     */
    public static boolean recordAsync(
            Plugin plugin,
            Logger logger,
            DishDefinition dish,
            boolean bossDishesEnabled,
            UUID chefUuid,
            String worldId) {
        if (!shouldRecord(dish, bossDishesEnabled) || chefUuid == null) {
            return false;
        }
        Plugin effectivePlugin = resolvePlugin(plugin);
        if (effectivePlugin == null) {
            if (logger != null) {
                logger.log(Level.FINE, "Boss cook XP skipped: no plugin available chef=" + chefUuid);
            }
            return false;
        }
        String safeWorldId = sanitizeWorldId(worldId);
        Instant completedAt = Instant.now();
        try {
            effectivePlugin.getServer().getScheduler().runTaskAsynchronously(effectivePlugin, () -> {
                try {
                    LifeSkillService service = BossDishLevels.loadService().orElse(null);
                    Optional<LifeSkillService.ActivityRecordResult> result = recordNow(
                            service, dish, bossDishesEnabled, chefUuid, safeWorldId, completedAt);
                    if (logger != null && result.isPresent()
                            && result.get().status() == LifeSkillService.ActivityRecordStatus.REJECTED) {
                        logger.log(Level.FINE, "Boss cook XP rejected chef=" + chefUuid
                                + " dish=" + dish.id() + " reason=" + result.get().reasonCode());
                    }
                } catch (Throwable ex) {
                    if (logger != null) {
                        logger.log(Level.WARNING, "Boss cook XP recording failed chef=" + chefUuid
                                + " dish=" + dish.id(), ex);
                    }
                }
            });
            return true;
        } catch (Throwable ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "Boss cook XP scheduling failed chef=" + chefUuid
                        + " dish=" + dish.id(), ex);
            }
            return false;
        }
    }

    /** プラグイン解決（引数がnullなら名前で解決を試みる。取れなければnull）。例外は握る。 */
    static Plugin resolvePlugin(Plugin plugin) {
        if (plugin != null) {
            return plugin;
        }
        try {
            return Bukkit.getPluginManager().getPlugin("FuguCooking");
        } catch (Throwable ex) {
            return null;
        }
    }

    /**
     * {@code CanonicalParentId} のコンポーネント規則
     * ({@code ^[A-Za-z0-9._-]{1,64}$}) に収まるワールドIDへ正規化する。
     * 不正文字は {@code _} へ置換し、空なら {@code "world"}。
     */
    public static String sanitizeWorldId(String worldId) {
        if (worldId == null || worldId.isBlank()) {
            return "world";
        }
        String trimmed = worldId.strip();
        StringBuilder out = new StringBuilder(Math.min(trimmed.length(), 64));
        for (int i = 0; i < trimmed.length() && out.length() < 64; i++) {
            char c = trimmed.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            out.append(ok ? c : '_');
        }
        String result = out.toString();
        return result.isBlank() ? "world" : result;
    }
}

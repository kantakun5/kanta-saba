package dev.fugu.crafting;

import dev.fugu.api.skill.BossProcessingRewards;
import dev.fugu.api.skill.LifeSkillService;
import java.time.Instant;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * ボス加工（B-268）の生活職 SPI 解決と XP 記録。
 *
 * <p>レベル取得は {@code Bukkit.getServicesManager().load(LifeSkillService.class)} を動的解決し、
 * 未登録・取得失敗時は Lv1（未解禁）へ fail-closed する。XP 記録は非同期タスクで
 * {@link BossProcessingRewards#record} を呼ぶ（コイン 0・JOB_XP のみ。失敗しても進行を妨げない）。</p>
 */
final class BossProcessingAccess {
    private BossProcessingAccess() {}

    static LifeSkillService service() {
        try {
            var manager = Bukkit.getServicesManager();
            return manager == null ? null : manager.load(LifeSkillService.class);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    static int jobLevel(LifeSkillService service, UUID playerId, LifeSkillService.LifeJobKey job) {
        if (playerId == null || job == null) {
            return 1;
        }
        LifeSkillService effective = service == null ? LifeSkillService.NOOP : service;
        try {
            return Math.max(1, effective.getJobLevel(playerId, job));
        } catch (RuntimeException | LinkageError ignored) {
            return 1;
        }
    }

    static int jobLevel(UUID playerId, LifeSkillService.LifeJobKey job) {
        return jobLevel(service(), playerId, job);
    }

    /** レベル単体での解禁判定（純関数）。 */
    static boolean isUnlocked(int level) {
        return BossToolCatalog.blacksmithUnlocked(level);
    }

    static boolean isBlacksmithUnlocked(LifeSkillService service, UUID playerId) {
        return isUnlocked(jobLevel(service, playerId, LifeSkillService.LifeJobKey.BLACKSMITH));
    }

    static boolean isBlacksmithUnlocked(UUID playerId) {
        return isBlacksmithUnlocked(service(), playerId);
    }

    /**
     * 精錬確定・道具クラフト確定時の生活職 XP を非同期で記録する（1 回の確定につき 1 件）。
     * 拒否・失敗時は呼び出し側が本メソッドを呼ばないこと。
     */
    static void record(JavaPlugin plugin, String actionKey, Player player, int count) {
        if (plugin == null || player == null || count <= 0) {
            return;
        }
        UUID playerId;
        String worldId;
        try {
            playerId = player.getUniqueId();
            worldId = player.getWorld().getUID().toString();
        } catch (RuntimeException ignored) {
            return;
        }
        Instant completedAt = Instant.now();
        LifeSkillService service = service();
        try {
            plugin.getServer()
                    .getScheduler()
                    .runTaskAsynchronously(
                            plugin,
                            () ->
                                    BossProcessingRewards.record(
                                            service, actionKey, playerId, worldId, count, completedAt));
        } catch (RuntimeException | LinkageError ignored) {
            // XP 記録の失敗でクラフト進行を妨げない。
        }
    }
}

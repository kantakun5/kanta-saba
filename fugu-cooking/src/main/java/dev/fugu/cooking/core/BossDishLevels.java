package dev.fugu.cooking.core;

import dev.fugu.api.skill.LifeSkillService;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * 生活職レベル取得（B-268）。SPI {@link LifeSkillService} を
 * {@code Bukkit.getServicesManager()} から解決する。
 * 未登録 / null / 例外 / 不正値はいずれもレベル1（fail-closed = 未解禁）へ落とす。
 * Bukkit サーバー不在の単体テストでも例外を漏らさない。
 */
public final class BossDishLevels {

    private BossDishLevels() {}

    /** 登録済み {@link LifeSkillService}（無ければ空）。例外は握る。 */
    public static Optional<LifeSkillService> loadService() {
        try {
            LifeSkillService service = Bukkit.getServicesManager().load(LifeSkillService.class);
            return Optional.ofNullable(service);
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    /** 対象プレイヤーの農林料理師レベル（1..100）。取れない場合は1。 */
    public static int harvesterChefLevel(UUID playerId) {
        if (playerId == null) {
            return 1;
        }
        Optional<LifeSkillService> service = loadService();
        if (service.isEmpty()) {
            return 1;
        }
        try {
            int level = service.get().getJobLevel(playerId, LifeSkillService.LifeJobKey.HARVESTER_CHEF);
            return Math.max(1, Math.min(100, level));
        } catch (Throwable ex) {
            return 1;
        }
    }

    /** 対象プレイヤー（オンライン Player）の農林料理師レベル。取れない場合は1。 */
    public static int harvesterChefLevel(Player player) {
        return player == null ? 1 : harvesterChefLevel(player.getUniqueId());
    }
}

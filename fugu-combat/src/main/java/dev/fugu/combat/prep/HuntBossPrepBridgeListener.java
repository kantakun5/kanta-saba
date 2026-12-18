package dev.fugu.combat.prep;

import dev.fugu.api.combat.BossPrepService.Kind;
import dev.fugu.rpg.hunt.HuntBossDefeatedEvent;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * FuguRpg の {@link HuntBossDefeatedEvent} 専用リスナー（分離クラス）。
 *
 * <p>ハントのスクリプト討伐では通常の {@code EntityDeathEvent} が抑止され得るため、
 * 討伐イベントを補完経路として扱う。解除対象は通常死亡経路と揃え、
 * {@code eligiblePlayers} のうち直近 10 秒以内に当該ボスへ与ダメ等をした
 * 貢献者（{@link BossPrepServiceImpl#contributorsWithin(UUID)}）と討伐者
 * （ボス実体から取れる場合）に限定する。窓外の参加者や支援のみの参加者は
 * 砥石・補強を消費しない。対象確定後に貢献者記録は破棄する。</p>
 *
 * <p>FuguRpg が導入されていない環境で本クラスが読み込まれないよう、プラグインは
 * 接続確認時のみ登録する（既存 {@code HuntBossBridgeListener} と同じ分離方式）。</p>
 */
public final class HuntBossPrepBridgeListener implements Listener {

    private final BossPrepServiceImpl prep;

    public HuntBossPrepBridgeListener(BossPrepServiceImpl prep) {
        this.prep = prep;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onHuntBossDefeated(HuntBossDefeatedEvent event) {
        if (prep == null || event == null || event.eligiblePlayers() == null) {
            return;
        }
        UUID bossId = event.boss() == null ? null : event.boss().getUniqueId();
        // 10秒窓の貢献者で絞り込み、記録は必ず破棄する（未討伐終了時の掃除漏れ防止）。
        Set<UUID> contributors = prep.contributorsWithin(bossId);
        if (bossId != null) {
            prep.forgetBoss(bossId);
        }
        if (event.boss() != null && !BossPrepTarget.isBossEntity(event.boss())) {
            return;
        }
        // ボス実体が無い通知では貢献者を特定できないため、この経路では解除しない。
        Set<UUID> targets = new HashSet<>();
        for (UUID playerId : event.eligiblePlayers()) {
            if (contributors.contains(playerId)) {
                targets.add(playerId);
            }
        }
        Player killer = event.boss() == null ? null : event.boss().getKiller();
        if (killer != null) {
            targets.add(killer.getUniqueId());
        }
        for (UUID playerId : targets) {
            prep.clearKind(playerId, Kind.WHETSTONE);
            prep.clearKind(playerId, Kind.REINFORCE);
        }
    }
}

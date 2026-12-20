package dev.fugu.api.guide;

import java.util.UUID;

/**
 * B-287「冒険ガイド」のステップ達成通知を受ける受け口（固定契約）。
 *
 * <p>実装（{@code fugu-player-ux} の {@code GuideService}）は例外を投げず、任意スレッドから
 * 安全に呼ばれなければならない。未登録・無効・既達成の場合は黙って何もしないこと。
 * 呼び出し側は本インターフェースの存在可否に依存せず、必ず
 * {@link AdventureGuideSignals} 経由で呼ぶこと（プラグイン不在時の no-op を保証するため）。
 */
public interface AdventureGuideSink {

    /**
     * 指定プレイヤーが指定ステップを達成したことを記録する。
     *
     * @param playerId 達成したプレイヤー
     * @param stepId {@link AdventureGuideSteps} のステップID（未知IDは実装側で無視する）
     */
    void markStep(UUID playerId, String stepId);
}

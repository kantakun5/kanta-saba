package dev.fugu.api.guide;

import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * B-287「冒険ガイド」への達成通知ヘルパー（固定契約）。
 *
 * <p>{@link Bukkit#getServicesManager()} で {@link AdventureGuideSink} を解決し、登録が無い・
 * ガイドが無効・例外が発生した場合は静かに無視する。呼び出し元の処理（課金確定・成功通知など）を
 * 決して失敗させないため、本クラスは {@link Throwable} を握りつぶして呼び出し元へ投げない。
 * 各プラグインの成功確定点から1行で呼ぶこと。
 */
public final class AdventureGuideSignals {

    private AdventureGuideSignals() {}

    /** プレイヤー版。{@code player} が null の場合は何もしない。 */
    public static void markStep(Player player, String stepId) {
        if (player == null || stepId == null || stepId.isBlank()) {
            return;
        }
        UUID playerId;
        try {
            playerId = player.getUniqueId();
        } catch (Throwable ignored) {
            return;
        }
        markStep(playerId, stepId);
    }

    /** UUID版。null/blank は無視し、Sink 不在・例外時は no-op（例外を投げない）。 */
    public static void markStep(UUID playerId, String stepId) {
        markStep(
                playerId,
                stepId,
                () -> Bukkit.getServicesManager().load(AdventureGuideSink.class));
    }

    /**
     * テスト容易なオーバーロード。{@code loader} が null を返す・例外を投げる場合も no-op。
     */
    static void markStep(
            UUID playerId, String stepId, Supplier<? extends AdventureGuideSink> loader) {
        if (playerId == null || stepId == null || stepId.isBlank() || loader == null) {
            return;
        }
        try {
            AdventureGuideSink sink = loader.get();
            if (sink != null) {
                sink.markStep(playerId, stepId.trim());
            }
        } catch (Throwable ignored) {
            // ガイド不在・無効・障害時も呼び出し元の処理を止めない（固定契約）。
        }
    }
}

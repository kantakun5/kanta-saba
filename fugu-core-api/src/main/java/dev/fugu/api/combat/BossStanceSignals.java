package dev.fugu.api.combat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code fugu-combat} → {@code fugu-rpg}/{@code fugu-raid} へのプロセス内静的シグナル
 * （B-275 §3.3）。
 *
 * <p>プラグイン有効化で {@link #register} し、無効化で {@link #unregister} する
 * （解除漏れ防止）。同一インスタンスの重複登録は防止される。発火時は登録済み
 * リスナーのスナップショットを走査し、各リスナーの例外（{@link RuntimeException}）は
 * 他のリスナーへ波及させず握りつぶす（ログ出力なし）。</p>
 *
 * <p>null の扱い: register/unregister の null は無視する。emit の引数はそのまま
 * リスナーへ渡す（通常は非 null の UUID を渡すこと）。</p>
 */
public final class BossStanceSignals {

    /** 体勢シグナルの受信側。既定実装は何もしない。 */
    public interface Listener {
        /** ジャスト回避成立（プレイヤー・攻撃元エンティティ）。クールダウン dedup は発火側の責務。 */
        default void onJustDodge(UUID playerId, UUID sourceEntityId) {
        }

        /** カウンター成立（プレイヤー・攻撃元エンティティ）。 */
        default void onCounter(UUID playerId, UUID sourceEntityId) {
        }
    }

    private static final Set<Listener> LISTENERS = ConcurrentHashMap.newKeySet();

    private BossStanceSignals() {
    }

    /** リスナーを登録する。同一インスタンスの重複登録と null は無視する。 */
    public static void register(Listener listener) {
        if (listener != null) {
            LISTENERS.add(listener);
        }
    }

    /** リスナーを解除する。未登録と null は無視する。 */
    public static void unregister(Listener listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    /** ジャスト回避シグナルを全リスナーへ発火する（例外は隔離）。 */
    public static void emitJustDodge(UUID playerId, UUID sourceEntityId) {
        for (Listener listener : snapshotListeners()) {
            try {
                listener.onJustDodge(playerId, sourceEntityId);
            } catch (RuntimeException ignored) {
                // 1 リスナーの失敗で他のリスナー・発火側を止めない（ログなし）。
            }
        }
    }

    /** カウンターシグナルを全リスナーへ発火する（例外は隔離）。 */
    public static void emitCounter(UUID playerId, UUID sourceEntityId) {
        for (Listener listener : snapshotListeners()) {
            try {
                listener.onCounter(playerId, sourceEntityId);
            } catch (RuntimeException ignored) {
                // 1 リスナーの失敗で他のリスナー・発火側を止めない（ログなし）。
            }
        }
    }

    /** 登録件数（テスト用）。 */
    public static int listenerCount() {
        return LISTENERS.size();
    }

    /** 全リスナーを解除する（テスト用）。 */
    public static void clearListeners() {
        LISTENERS.clear();
    }

    private static List<Listener> snapshotListeners() {
        return new ArrayList<>(LISTENERS);
    }
}

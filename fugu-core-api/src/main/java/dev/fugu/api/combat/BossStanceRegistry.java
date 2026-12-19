package dev.fugu.api.combat;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * エンティティ UUID キーの体勢ビュー静的レジストリ（B-275 §3.1）。
 *
 * <p>両プラグインが同一 JVM 内で共有し、{@code fugu-combat} のターゲット情報構築側が
 * 読み取る。公開側はボス出現/状態変化/ティックで {@link #publish} し、消失時に
 * {@link #remove} する。</p>
 *
 * <p>null の扱い（引数種別で一貫）: {@link #publish} は {@code entityId}/{@code view} の
 * null を {@link IllegalArgumentException} とする。読み取り側の {@link #find} は null を
 * 空で返し、{@link #remove} は null・未知 ID でも何もせず（{@code false}）例外を出さない。</p>
 */
public final class BossStanceRegistry {

    private static final ConcurrentHashMap<UUID, BossStanceView> VIEWS = new ConcurrentHashMap<>();

    private BossStanceRegistry() {
    }

    /**
     * ビューを公開する（既存ビューは置換）。
     *
     * @throws IllegalArgumentException {@code entityId} または {@code view} が null の場合
     */
    public static void publish(UUID entityId, BossStanceView view) {
        if (entityId == null) {
            throw new IllegalArgumentException("entityId は null にできません");
        }
        if (view == null) {
            throw new IllegalArgumentException("view は null にできません");
        }
        VIEWS.put(entityId, view);
    }

    /** ビューを削除する。null・未知 ID の場合は何もしない。 */
    public static boolean remove(UUID entityId) {
        if (entityId == null) {
            return false;
        }
        return VIEWS.remove(entityId) != null;
    }

    /** ビューを検索する。null の場合は空を返す。 */
    public static Optional<BossStanceView> find(UUID entityId) {
        if (entityId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(VIEWS.get(entityId));
    }

    /** 登録件数（テスト・診断用）。 */
    public static int size() {
        return VIEWS.size();
    }

    /** 全て削除する（テスト・全停止用）。 */
    public static void clearAll() {
        VIEWS.clear();
    }
}

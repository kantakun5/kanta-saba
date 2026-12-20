package dev.fugu.api.plaza;

import java.util.UUID;

/**
 * 冒険者広場の実効可用性照会 SPI（B-304 設計 §3.1）。
 *
 * <p>実装は `FuguPlayerUx` が提供し、`plaza.enabled == true` かつ所有ワールド UID 確認済み
 * かつ `PlazaStore` 健全な場合にのみ可用と答える Fail-Closed 契約とする。未登録・破損・
 * 無効化時は常時 {@code false}（UI は `/hub`→`/menu` フォールバックへ縮退する）。
 */
public interface PlazaAvailabilitySpi {

    /** 広場全体が実効有効かどうか。 */
    boolean isPlazaAvailable();

    /**
     * 指定プレイヤーに対して広場が実効有効かどうか（上記権限 `fugu.plaza.use` 保持・
     * オンラインを含む）。{@code playerId} が {@code null} の場合は {@code false}。
     */
    boolean isPlazaAvailableFor(UUID playerId);

    /**
     * 指定ワールド UID が所有確認済み（PlazaOwnershipStore 検証通過済み）の冒険者広場ワールドかどうか。
     * 既定OFF・未登録・未所有同名ワールド・null の場合は常に {@code false} を返す。
     */
    default boolean isOwnedPlazaWorld(UUID worldUid) {
        return false;
    }
}

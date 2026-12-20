package dev.fugu.api.plaza;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 北街区「9商人商店街」の屋台シード SPI（B-304 設計 §3.1 / §3.6）。
 *
 * <p>実装は他ワールドの active 商人を常に保護し、チャンク未ロードを消失扱いして
 * `revoke` したり近隣の未知村人を掃除したりしてはならない（Fail-Closed）。
 */
public interface PlazaTraderSeeder {

    /** 屋台1基分の仕様。全 spec は所有ワールド UID と設計図世代に束縛される。 */
    record StallSpec(
            String traderId,
            String worldName,
            UUID worldUid,
            int blueprintGeneration,
            double x,
            double y,
            double z,
            float yaw) {
        public StallSpec {
            Objects.requireNonNull(traderId, "traderId");
            if (traderId.isBlank()) {
                throw new IllegalArgumentException("traderId must not be blank");
            }
            Objects.requireNonNull(worldName, "worldName");
            if (worldName.isBlank()) {
                throw new IllegalArgumentException("worldName must not be blank");
            }
            Objects.requireNonNull(worldUid, "worldUid");
            if (blueprintGeneration < 1) {
                throw new IllegalArgumentException("blueprintGeneration must be >= 1");
            }
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Float.isFinite(yaw)) {
                throw new IllegalArgumentException("stall coordinates/yaw must be finite");
            }
        }
    }

    /** シード結果の内訳（各件数はいずれも 0 以上）。 */
    record SeedReport(
            int spawnedOrBound,
            int reusedInPlaza,
            int skippedForeignAuthority,
            int pendingNotReady,
            int haltedAmbiguous) {
        public SeedReport {
            if (spawnedOrBound < 0 || reusedInPlaza < 0 || skippedForeignAuthority < 0
                    || pendingNotReady < 0 || haltedAmbiguous < 0) {
                throw new IllegalArgumentException("SeedReport counts must be >= 0");
            }
        }
    }

    /**
     * 指定屋台の商人を所有広場内に冪等に設置・再利用する。
     * `stalls` が {@code null} または {@code null} 要素を含む場合は実装が即座に失敗させること。
     */
    SeedReport ensureTraders(List<StallSpec> stalls);
}

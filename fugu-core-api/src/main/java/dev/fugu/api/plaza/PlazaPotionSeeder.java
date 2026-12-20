package dev.fugu.api.plaza;

import java.util.Objects;
import java.util.UUID;

/**
 * 東街区「禁断の錬金炉（2×2）」の公共設備シード SPI（B-304 設計 §3.1 / §3.6）。
 *
 * <p>実装は `findByFootprint` による冪等判定・2×2 `BARRIER` 敷設・点火
 * `CAMPFIRE`＋`WATER_CAULDRON(level=3)`・Visual 設置を一貫実行すること。
 */
public interface PlazaPotionSeeder {

    /** 錬金炉1基分の仕様（原点座標＋向き文字列）。所有ワールド UID と設計図世代に束縛される。 */
    record FurnaceSpec(
            String worldName,
            UUID worldUid,
            int blueprintGeneration,
            int originX,
            int originY,
            int originZ,
            String facing) {
        public FurnaceSpec {
            Objects.requireNonNull(worldName, "worldName");
            if (worldName.isBlank()) {
                throw new IllegalArgumentException("worldName must not be blank");
            }
            Objects.requireNonNull(worldUid, "worldUid");
            if (blueprintGeneration < 1) {
                throw new IllegalArgumentException("blueprintGeneration must be >= 1");
            }
            Objects.requireNonNull(facing, "facing");
            if (facing.isBlank()) {
                throw new IllegalArgumentException("facing must not be blank");
            }
        }
    }

    /**
     * 指定錬金炉を公共設備として冪等に設置する。設置（新規登録＋既存再利用）できた場合は
     * {@code true}、所有ワールド不一致・未ロード等で設置できない場合は {@code false}。
     * `spec` が {@code null} の場合は実装が即座に失敗させること。
     */
    boolean ensurePublicAlchemyFurnace(FurnaceSpec spec);
}

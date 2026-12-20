package dev.fugu.api.plaza;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.bukkit.inventory.ItemStack;

/**
 * 東街区「公共キッチン」の調理台シード SPI（B-304 設計 §3.1 / §3.6）。
 *
 * <p>実装は全6種を `PLAZA_SYSTEM_OWNER` 所有で DB 保存＋ランタイム登録＋Visual 設置まで
 * 一貫実行し、一般プレイヤーの回収・撤去・変更を拒否すること。
 */
public interface PlazaCookingSeeder {

    /** 公共調理台の種類（全6種・`CAULDRON` 大鍋を含む）。 */
    enum StationKind {
        CUTTING_BOARD,
        STONE_OVEN,
        CAFE_COUNTER,
        SMOKER_HEARTH,
        IRON_SKILLET,
        CAULDRON
    }

    /** 調理台1基分の仕様（支持ブロック座標＋向き）。所有ワールド UID と設計図世代に束縛される。 */
    record StationSpec(
            StationKind kind,
            String worldName,
            UUID worldUid,
            int blueprintGeneration,
            int supportX,
            int supportY,
            int supportZ,
            float yaw) {
        public StationSpec {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(worldName, "worldName");
            if (worldName.isBlank()) {
                throw new IllegalArgumentException("worldName must not be blank");
            }
            Objects.requireNonNull(worldUid, "worldUid");
            if (blueprintGeneration < 1) {
                throw new IllegalArgumentException("blueprintGeneration must be >= 1");
            }
            if (!Float.isFinite(yaw)) {
                throw new IllegalArgumentException("yaw must be finite");
            }
        }
    }

    /**
     * 指定調理台を公共設備として冪等に設置する。設置（新規登録＋既存再利用）した基数を返す。
     * `specs` が {@code null} または {@code null} 要素を含む場合は実装が即座に失敗させること。
     */
    int ensurePublicStations(List<StationSpec> specs);

    /** 練習キット/体験用の試作トラフグ（trial タグ付き）を1個生成する。 */
    ItemStack createTrialTorafugu();

    /** 練習キット/体験用の試作だし昆布（trial タグ付き）を1個生成する。 */
    ItemStack createTrialDashiKombu();
}

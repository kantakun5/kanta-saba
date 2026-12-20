package dev.fugu.api.plaza;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 南街区「社交ラウンジ」の公共3Dラウンジ卓シード SPI（B-304 設計 §3.1 / §3.6）。
 *
 * <p>実装は全7種を `PLAZA_SYSTEM_OWNER` 所有で DB 保存＋ランタイム/`blockIndex` 登録＋
 * Visual 設置まで一貫実行し、非所有者による回収・撤去を拒否すること。
 */
public interface PlazaLoungeSeeder {

    /** 公共ラウンジ卓の種類（全7種、`LoungeInstallationManager.place()` と同一 origin 規約）。 */
    enum TableKind {
        ROULETTE_TABLE,
        BLACKJACK_TABLE,
        CARD_TABLE,
        POKER_TABLE,
        BILLIARDS,
        DARTS,
        LIFE_GAME_TABLE
    }

    /** ラウンジ卓1基分の仕様（原点座標＋向き文字列）。所有ワールド UID と設計図世代に束縛される。 */
    record TableSpec(
            TableKind kind,
            String worldName,
            UUID worldUid,
            int blueprintGeneration,
            int originX,
            int originY,
            int originZ,
            String facing) {
        public TableSpec {
            Objects.requireNonNull(kind, "kind");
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
     * 指定ラウンジ卓を公共設備として冪等に設置する。設置（新規登録＋既存再利用）した基数を返す。
     * `specs` が {@code null} または {@code null} 要素を含む場合は実装が即座に失敗させること。
     */
    int ensurePublicTables(List<TableSpec> specs);
}

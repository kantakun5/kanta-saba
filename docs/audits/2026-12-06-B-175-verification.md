# B-175 検証レポート（ガチャ豪華刷新 Phase 1・/gacha カジノ導線統一）

- **実施日**: 2026-12-06
- **対象モジュール**: `fugu-gacha`
- **ブランチ**: `feat/b175-gacha-reborn-core`
- **最終判定**: **PASS**

## 1. 実装内容

- **`/gacha` メニュー刷新 (`GachaMenuGui` / `GachaMenusListener`)**:
  - スロット 19 に「チケットまとめて開封」（`/gacha open10`）、スロット 22 に「カジノラウンジ」（`/casino` 直通）を配置し、旧個別ボタン定義も互換維持。
- **最大 10 連チケット一括開封 (`GachaPullService` / `GachaCommand`)**:
  - `/gacha open10 [rarity]` / `/gacha multi [rarity]` で同一レアの手持ちチケットを最大 10 連まで原子的消費・個別抽選・天井更新・`fugu:gacha_prize` PDC 保護・`deliverOrPending` 安全交付。
  - 極上チケット (`GOKUJO`) の複数開封は厳格拒否（1枚ずつ開封）。
- **双方向 Companion プロトコル (`GachaWireCodec` / `GachaCompanionBridge`)**:
  - `fugu:gacha_s2c` (`FGC1` v1) / `fugu:gacha_c2s` (`FGK1` v1) 実装（256KB/4KB 上限・非衝突・`OPEN`/`SELECT_RARITY`/`PULL_COIN`/`OPEN_TICKET`/`OPEN_MULTI`/`BUY_TICKET`/`CLAIM`/`RESUME`/`REROLL_*`/`CLASSIC`/`CLOSE`）。
  - 演出メタ（`showcaseTier`, `fakeoutUpgrade`, `pityTriggered`, `freeSpinTriggered`, 16 要素 `reelStripMaterials`, 最大 16 件 `outcomes`）および `/gacha classic` 切替を提供。

## 2. 単体テスト (`--rerun-tasks --no-daemon`, JDK 25)

- コマンド: `./gradlew :fugu-gacha:test :fugu-gacha:jar --rerun-tasks --no-daemon`
- 結果: **BUILD SUCCESSFUL — 35 suites / 152 tests / 0 failures / 0 errors / 0 skipped**
  - `GachaRebornCoreTest`: 5/5 PASS（`FGC1`/`FGK1` 往復・不正フレーム/非文字列 JSON 拒否・昇格演出/ティア分類・10 連上限＆極上保護・`/gacha` スロット 19/22・`plugin.yml` 検証）

## 3. 独立コードパトロール

- **Round 1**: P0=0 / P1=1 / P2=4 検出 → 全 5 件修正（`pullCommonForCompanion` `runOnMain` `catch(RuntimeException)` による `pendingSpin` 復帰、`RESUME`/`handleReroll` ビジーガード、`BUY_TICKET` 02:00 JST 日跨ぎ期間固定、極上当選記録失敗時の明示通知、`asString` 非文字列拒否）。
- **Round 2（独立 2 系統）**: **PASS（P0=0 / P1=0）**。さらに追加検出された P2 2 件（`OPEN_TICKET`/`OPEN_MULTI` の未知レア指定 fail-closed 化・`asString` 非文字列拒否テスト追加）まで修正し再ビルド全 PASS。

## 4. 実サーバー検証 (`slot-3`, Paper 26.2)

- `b175-gacha-reborn-core`: **PASS（6/6 ステップ, `fuguVia=0`）**
  - `FuguGacha enabled` 起動ログ互換確認 → `fugubot1` 参加＆資金付与 → `/gacha` スロット 19（まとめて開封）・スロット 22（カジノラウンジ→`FUGU VIP CASINO` 遷移）・shift-click 窃盗 0 → `common` チケット 5 枚付与＆`/gacha open10 common`（`✦ まとめ開封 コモン ×5連`, 5 件交付） → `gokujo` チケット 2 枚に対する `/gacha open10 gokujo` 厳格拒否（チケット 2 枚無傷） → `/gacha classic` 27 枠起動。
  - 証跡: `20261206-132639-custom-p15448-b175-gacha-reborn-core.json`（`propertiesByteMatch=True`, `opsJsonMatch=True`, `viaJarsRemoved=True`）。
- `casino-limits`（回帰）: **PASS（7/7 ステップ, `fuguVia=0`）**
  - 証跡: `20261206-132705-custom-p21164-casino-limits.json`（`propertiesByteMatch=True`, `opsJsonMatch=True`, `viaJarsRemoved=True`）。

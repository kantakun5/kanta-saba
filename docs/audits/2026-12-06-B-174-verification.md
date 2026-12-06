# B-174 検証レポート（クラフト付加効果買取連携・常設オークションハウス・看板店売上まとめ＆ブラウザーGUI）

- **検証日**: 2026-12-06
- **バッチ**: `B-174` (`feat/b174-econ-p2p-reborn`)
- **総合判定**: **PASS（CLOSED）**

## 1. Gradle 単体テスト（`--rerun-tasks --no-daemon` / JDK 25）

| モジュール | スイート | テスト数 | 失敗 | 判定 |
|---|---:|---:|---:|---|
| `fugu-villager-bridge` | 19 | 99 | 0 | PASS |
| `fugu-sign-shop` | 14 | 66 | 0 | PASS |
| `fugu-auction` | 5 | 46 | 0 | PASS |
| **合計** | **38** | **211** | **0** | **PASS** |

### 主な検証ポイント
- **`fugu-villager-bridge`**: 実 `traders.yml` を `TraderCatalog.parse` で読み込み、`GearKind.craftTarget()` 全 58 レシピ × Tier 0〜4 × 交渉割引 0〜10% × Craft Lv1〜5 の全組合せでクラフト転売アービトラージ不可を証明。`min-base-major: 10.0`・`WOODEN_*`/`STONE_*`/`CROSSBOW` 除外・原料 `HARD_MIN_BASIC_ORACLE_BUY_BPS = 10_600`（`usesCraftMaterialOracleFloor` で `DIAMOND`/`RAW_GOLD` 等を日次枠変更なく保護）・`item_trade_log` 非汚染・`ShopCompanionBridge` 付加効果要約＆`slotFingerprint` 差し替え防御を検証。
- **`fugu-auction`**: SQLite WAL v2 `SETTLING` ステートマシン、`ah_claims` / `ah_stale_holds`、クラッシュ再起動リカバリ（即決・満了・税フォールバック・未受取再配送）、UUID 試行キー、即決 2 クリック確認閾値、54 枠 GUI 不正操作防止、`FAH1`/`FAA1` v1 双方向コーデック、期間入力 `24`/`24h`/`24H`/`24時間` パース、既存 2 引数 `/auction sell <額>` ルーティング互換を検証。
- **`fugu-sign-shop`**: `ShopSalesLedger` 永続化・非マップ破損データ耐性・オフライン売上ログイン通知・`/fugushop sales`・`/fugushop gui` 54 枠フィルタ／ソート／次ティック遅延クリック保護を検証。

## 2. 独立コードパトロール結果

- `fugu-sign-shop`: Patrol A R2 **PASS** (`P0=0 / P1=0 / P2=0`)
- `fugu-auction`: Patrol B R3 **PASS** (`P0=0 / P1=0 / P2=0`)
- `fugu-villager-bridge`: Patrol A R4 **PASS** (`P0=0 / P1=0`)

## 3. 実サーバーライブ検証（`slot-3`, `live-test.ps1`）

- `b174-econ-p2p-reborn`: **PASS**（7/7 ステップ, `fuguVia=0`）
  - `20261206-141027-custom-p31912-b174-econ-p2p-reborn.json`
  - `/auction post 100 300 24h` 出品・54 枠 `/auction` GUI 防盗・`/auction bid`・`/auction buy` 即決・`/auction history` 54 枠 GUI・0 入札 `/auction cancel` 返却・`/fugushop gui` 54 枠防盗・`/fugushop sales` すべて正常完了。
- `auction`（既存ライブチャットオークション互換回帰）: **PASS**（8/8 ステップ, `fuguVia=0`）
  - `20261206-141053-custom-p12196-auction.json`
- `sign-shop-browse`（既存看板店互換回帰）: **PASS**（8/8 ステップ, `fuguVia=0`）
  - `20261206-141711-custom-p27684-sign-shop-browse.json`

## 4. 安全制約確認

- 本番サーバー（`26.2 - コピー`）・`pins.json`・本番 DB・秘密情報への接触なし。
- 検証スロットの `server.properties` / `ops.json` / `FuguAuction/config.yml` は前後 SHA-256 完全一致、Via JAR は自動撤去確認済み。

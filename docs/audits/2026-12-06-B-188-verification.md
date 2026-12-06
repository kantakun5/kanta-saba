# B-188 検証レポート: 看板店＆税・国庫 専用 Companion UI（Minecraft Native Stone & Wood v2）

- **対象バッチ**: `B-188`（`feat/b188-signshop-treasury-ui`）
- **実施日**: 2026-12-06
- **対象モジュール**: `fugu-companion-client` / `fugu-sign-shop` / `fugu-jobs-bridge` / `fugu-companion-fabric`
- **総合判定**: **PASS（単体 480/480 PASS・Bot 隔離 0/0・独立パトロール Server `P0=0/P1=0/P2=0` & Client `P0=0/P1=0/P2=1`・実 Paper 2-Bot ライブ検証 2 連続 PASS・実クライアント OpenGL 2 連続 PASS・独立マルチモーダル Visual QA Round 3 全 6 カット `P0=0/P1=0/P2=0` PASS）**
- **保護規律**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB/`playerdata`/`bags.yml`・秘密情報・人間 OP 名・Discord 通知すべて**非接触**、`companion-required: false` 維持、`FuguServerShop.jar` 非復活。

---

## 1. 実装サマリー

1. **看板店専用 Companion UI（`SignShopScreen` / `fugu:signshop_s2c` `FSS1` v1 + `fugu:signshop_c2s` `FSA1` v1）**:
   - `442×256` Plan C 2 コンテナ石＋トウヒ木目 UI（1.0x 日本語フォント・非ネオン・WCAG AA ≥ 4.5:1・Mojang 紫ツールチップ）。
   - 3 タブ構成: **「お店をさがす」**（5×4 濃密棚・検索/フィルター/ソート・遠隔購入 ×1 / ×16・高リスク品 2 クリック確認・座標表示）、**「マイ店舗管理」**（価格 12 プリセット・相場連動切替・販売/買取切替・手持ち商品入替・2 クリック削除・売上履歴）、**「ワンタッチ出店」**（Shift+左クリック／`/fugushop create` ドラフト・ガイド・確認）。
   - サーバー権威検証: 150ms レート制限、価格/モード/商品すり替え防止（Bait-and-Switch 検証）、6m 距離＆`BlockPlaceEvent` 保護、未ロードチャンク安全ロード、`/fugushop classic`・画面内「旧GUI」によるバニラ完全互換。
2. **税・国庫専用 Companion UI（`TreasuryTaxScreen` / `fugu:treasury_s2c` `FTR1` v1 + `fugu:treasury_c2s` `FTA1` v1）**:
   - 3 タブ構成: **「今日の税・国庫」**（累進税率 0/5/10%・日次ゲージ・リセット残時間・ライブ国庫残高＆目標ゲージ・発動中ブーストバナー・主要税率一覧）、**「還元履歴」**（直近 20 件・スクロール対応）、**「国庫管理(OP)」**（`fugu.treasury.admin` 限定・ブースト/均等配当/イベント支給/国庫焼却・誤爆防止 2 クリック・自動還元設定）。
   - サーバー権威＆ゼロインフレ不変条件: `payoutInFlight`＋冪等 `release` ガードによる全モード直列化、DB 読取・ステータス生成の完全非同期化、`BigInteger` オーバーフロー耐性ゲージ、`/menu` インライン `tax` パネルのライブ国庫・ブースト同期、`/tax classic`・`/treasury classic`・画面内「チャット表示」によるバニラ完全互換。

---

## 2. 単体テスト＆JAR ビルド証跡（全 4 モジュール 480/480 PASS）

- コマンド: `.\gradlew.bat :fugu-companion-client:test :fugu-sign-shop:test :fugu-jobs-bridge:test :fugu-companion-fabric:test :fugu-companion-fabric:jar :fugu-companion-fabric:compileClientBotJava :fugu-sign-shop:jar :fugu-jobs-bridge:jar --rerun-tasks --no-daemon`（JDK 25）
- 結果: **`BUILD SUCCESSFUL` / 480 tests / 0 failures / 0 errors / 0 skipped**
- Bot 隔離ゲート: `FuguCompanion-0.1.6-S9.jar` 本体および内包 `META-INF/jars/*.jar` の `clientBot` 混入 **`BOT_HITS=0` / `JIJ_BOT_HITS=0`**

| モジュール | テスト数 | JAR | サイズ (B) | SHA-256 |
|---|---:|---|---:|---|
| `fugu-companion-client` | **244/244 PASS** | `FuguCompanionClient-0.1.0-S0.jar` | 805,772 | `EBD6EAFF60FA1BCF624E81E75C4DED45005D5CE286ABEE2E0EF790CD0C296F66` |
| `fugu-sign-shop` | **73/73 PASS** | `FuguSignShop-0.1.0-S6F.jar` | 383,917 | `60990CB6AD1D09BAD70C8B48B490070A8C2201E40A771E264111682E1B379147` |
| `fugu-jobs-bridge` | **36/36 PASS** | `FuguJobsBridge-0.1.0-S5.jar` | 148,154 | `D9E28354757D2D63E556376168A867AFA6D598E865CD2DCCFDFDEA9365B221F5` |
| `fugu-companion-fabric` | **127/127 PASS** | `FuguCompanion-0.1.6-S9.jar` | 2,505,200 | `44F49DAFEB903D45385DACBA1063065AFEE41CA105E8696E1C95B4A16AA3FE47` |

---

## 3. 独立コードパトロール（[2026-12-06-B-188-patrol.md](2026-12-06-B-188-patrol.md)）

- **Server Patrol（独立 `explore` Read-Only）**: Round 5 **PASS（`P0=0, P1=0, P2=0`）**
- **Client Patrol（独立 `explore` Read-Only）**: Round 5 **PASS（`P0=0, P1=0, P2=1` / 7,372 ビューポート境界検証済）**

---

## 4. 実 Paper 2-Bot ライブ検証（バニラ互換・2 連続 PASS）

| # | シナリオ | スロット | 判定 | Steps | `fuguVia` | 復元整合 | 証跡 JSON |
|---|---|---|---|---:|---:|---|---|
| 1 | `b180-tax-treasury-signshop` (Run 1) | `slot-3` | **PASS** | 6/6 | 0 | `properties/ops match=True`, `viaJarsRemoved=True` | `20261206-180131-slot-3-p36316-b180-tax-treasury-signshop.json` |
| 2 | `b180-tax-treasury-signshop` (Run 2) | `slot-3` | **PASS** | 6/6 | 0 | `properties/ops match=True`, `viaJarsRemoved=True` | `20261206-180222-slot-3-p13192-b180-tax-treasury-signshop.json` |

※ 検証中に他セッション由来で `slot-3\plugins` に残存していた旧重複 JAR `FuguMobBridge-0.1.0-S1.jar`（14:04 付、現行 `FuguMobBridge.jar` 17:37 付と重複）を `slot-3\plugins-dup-backup\` へ退避し、最新ビルド SHA-256 一致を確認の上で 2 連続 PASS を取得。

---

## 5. 実クライアント OpenGL 検証（`b188-ui`・2 連続 PASS）＆ 独立 Visual QA

| # | シナリオ | スロット | 判定 | Steps | Shots | `fuguErrors` | 復元整合 | 証跡ディレクトリ |
|---|---|---|---|---:|---:|---:|---|---|
| 1 | `b188-ui` (Run 1) | `slot-3` | **PASS** | 7/7 | 6/6 | 0 | `properties/ops match=True` | `20261206-175622-slot-3-p24200-b188-ui` |
| 2 | `b188-ui` (Run 2) | `slot-3` | **PASS** | 7/7 | 6/6 | 0 | `properties/ops match=True` | `20261206-175804-slot-3-p38760-b188-ui` |

- **独立マルチモーダル Visual QA（[2026-12-06-B-188-visual-qa.md](2026-12-06-B-188-visual-qa.md)）**: Round 1 → Round 2 → **Round 3 FINAL 全 6 カット PASS（`P0=0, P1=0, P2=0`）**。
- **証拠画像**: `docs/audits/2026-12-06-B-188-evidence-shots/01-signshop-browse.png` 〜 `06-treasury-admin.png`。

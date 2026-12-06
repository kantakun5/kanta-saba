# B-180 検証レポート: 税制抜本改定・国庫可視化＆ゼロインフレ選択式還元（1-C）・看板店ワンタッチ出店＆現地/遠隔デュアル売買（一律 2%）

- **対象バッチ**: `B-180` (`feat/b180-tax-treasury-signshop`)
- **実施日**: 2026-12-06
- **対象モジュール**: `fugu-trade` / `fugu-jobs-bridge` / `fugu-sign-shop` / `fugu-command-hub`（`fugu-companion-*` 非変更・並列他レーン衝突ゼロ）
- **総合判定**: **PASS（単体 195/195 PASS・独立パトロール全班 `P0:0/P1:0` PASS・実 Paper ライブ検証 4 本全 PASS〔新規 2 連続＋既存回帰 2 本〕・実クライアント OpenGL 5 カット＆独立マルチモーダル Visual QA Round 2 PASS）**
- **保護規律**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB/`playerdata`/`bags.yml`・秘密情報・人間 OP 名・Discord 通知すべて**非接触**、`companion-required: false` 維持、`FuguServerShop.jar` 非復活。

---

## 1. 確定要件と実装サマリー

1. **Jobs 日次累進課税の大幅緩和（`1-A` / `fugu-jobs-bridge`）**:
   - `0〜15,000` コイン: **0%**（非課税枠）、`15,000超〜50,000` コイン: **5%**、`50,000超`: **10%**（旧 20% 帯廃止・東京 02:00 リセット・境界ちょうどは低い税率・国庫 50% / 焼却 50%・15,000 / 50,000 超過の 1 日 1 回通知）。
   - 既存サーバーの旧デフォルト設定向けに `config-version: 2` による安全な一回限りマイグレーションを実装。
2. **個人間・市場税率の明確化（`2-A` / `fugu-trade`・`fugu-sign-shop`）**:
   - `/pay` **0%**・`/trade` **2% → 0%**（対面直接取引を完全非課税化・`config-version: 2` 一回限り自動移行＋GUI 0% 専用表示）。
   - 看板店（`/fugushop` 現地・遠隔とも）およびフリマ（`/auction`）は **一律 2%**（50% 国庫 / 50% 焼却）、株/FX（`/kabu`）は **0.5%** 維持。
3. **国庫の可視化＆ゼロインフレ選択式還元（`3-A` + `1-C` / `fugu-jobs-bridge`）**:
   - `/tax`・`/treasury`・`/menu` でライブ国庫残高・目標進捗ゲージ（既定目標 `100,000`）・発動中ブースト・サーバー税率サマリーを表示。
   - ゼロインフレ不変条件（新規コイン発行 `postSourceReward` 0 件・国庫 UUID からの `CurrencyService.transferAsync` または `postSinkChargeAsync` のみ）で以下 4 モードを実装:
     - `/treasury dividend <総額>`: オンライン全員へ均等配当（端数は国庫残置）。
     - `/treasury boost [予算=20000] [還元%=25] [分数=60]` / `stop`: 国庫原資の予算上限付き Jobs キャッシュバック還元（上限到達または時間満了で自動終了）。
     - `/treasury grant <プレイヤー> <金額> [理由]`: イベント賞金・特別還元送金。
     - `/treasury burn <金額> [理由]`: デフレ調整焼却（`system:sink`）。
     - `/treasury auto <on|off> [boost|dividend] [しきい値]`: 既定 OFF の自動発動オプション。
4. **看板店ワンタッチ出店・管理 GUI＆現地/遠隔デュアル売買（一律 2% / `fugu-sign-shop`）**:
   - **ワンタッチ出店 GUI（`ShopQuickCreateGui` 27 枠）**: 未登録チェスト/樽に商品を持って `Shift+左クリック`（素の斧・空気は除外）または `/fugushop create`（引数なし）で起動。`★相場連動 (Oracle)` トグル、プリセット `10/50/100/500/1000/5000`、`±10/100/1000`（Shift で `±1/500/10000`）、`販売/買取` 切替、確定で自動壁看板＋浮遊商品/価格表示を設置（権限・距離 6m・チャンク・`BlockPlaceEvent` 保護・連打ラッチ付き）。従来の `/fugushop create <価格|oracle> [販売|買取]` も保護検証付きで完全互換維持。
   - **マイ看板店 管理 GUI**: 自店舗の `Shift+左クリック`・ブラウザー内自店舗左クリック・`/fugushop manage` で価格/モード/商品入替・2 クリック削除（300ms〜5s 確認窓・未ロードチャンク安全清掃付き）。
   - **現地＋`/menu` 遠隔デュアル売買（一律 2%）**: `/fugushop` / `/fugushop gui` / `/menu`「看板店をさがす」から左クリックで遠隔売買 ×1（高リスク品は 2 クリック確認・インベントリ満杯時は `/fugu claim` 郵便へ自動フォールバック）、`Shift+左クリック` でまとめ売買 ×16（通常品のみ）、右クリックで座標・距離表示。描画時点の価格/モード/商品のすり替え検証（Bait-and-Switch 防止）、未ロードチャンクの `loadChunk(cx, cz, false)` 安全ロード、および `cachedStock` 永続化を実装。
5. **案内・ドキュメント整備（`fugu-command-hub`・`docs/`・`plans/`）**:
   - `/kasegi`（`EarningGuideCatalog`）・`/menu`（`HubCatalog`）・`docs/design/TAX-COPY.md`・`plans/05-ECONOMY-GOVERNOR.md` を新税制・国庫還元・デュアル看板店へ統一更新。

---

## 2. 単体テスト＆JAR ビルド証跡（全 4 モジュール 195/195 PASS）

- コマンド: `.\gradlew.bat :fugu-trade:test :fugu-jobs-bridge:test :fugu-sign-shop:test :fugu-command-hub:test :fugu-trade:jar :fugu-jobs-bridge:jar :fugu-sign-shop:jar :fugu-command-hub:jar --rerun-tasks --no-daemon`（JDK 25）
- 結果: **`BUILD SUCCESSFUL` / 195 tests / 0 failures / 0 errors / 0 skipped**

| モジュール | テスト数 | JAR | サイズ (B) | SHA-256 |
|---|---:|---|---:|---|
| `fugu-trade` | **32/32 PASS** | `FuguTrade-0.1.0-TRADE.jar` | 124,466 | `52761F94BB6B40394DD9FE27F5AAD21A41B802A16A3ADC6709118B34D9BC076D` |
| `fugu-jobs-bridge` | **27/27 PASS** | `FuguJobsBridge-0.1.0-S5.jar` | 91,524 | `FFA47F46B767D3ABB2980859C1377B6AE2420F35ACF5C1E6754146E3179E8E26` |
| `fugu-sign-shop` | **71/71 PASS** | `FuguSignShop-0.1.0-S6F.jar` | 342,237 | `7030333641714AF3CD150595699B5626BB3825E47E940CB3AF49B9F57EBE4AD9` |
| `fugu-command-hub` | **65/65 PASS** | `FuguCommandHub-0.1.0-HUB.jar` | 171,309 | `EC254566EF7DEBF85ED4806569C8E6C13C38A7EDBD837C24C16F45AA3087EC77` |

---

## 3. 独立コードパトロール（`docs/audits/2026-12-06-B-180-patrol.md`）

- **Patrol A（`opencode/claude-sonnet-5-5` Read-Only）**: **PASS（`P0:0 / P1:0`）**＋P2 3 件先回り修正済。
- **Patrol B1（`opencode/claude-sonnet-5-5` Read-Only）**: Round 1 (`P1:1`) → **Round 2 PASS（`P0:0 / P1:0`）**。
- **Patrol B2（`opencode/claude-sonnet-5-5` Read-Only）**: Round 1 (`P1:2`) → Round 2 (`P1:2`) → **Round 3 PASS（`P0:0 / P1:0`）**。
- **Patrol B Cross（独立 `explore` Read-Only）**: Round 1 (`P0:1 / P1:7`) 全件修正後、Round 2〜3 で完全解消を確認。

---

## 4. 実 Paper ライブ検証（全 4 本 PASS・`fuguVia=0`）

| # | シナリオ | スロット | 判定 | Steps | `fuguVia` | 復元整合 | 証跡 JSON |
|---|---|---|---|---:|---:|---|---|
| 1 | `b180-tax-treasury-signshop` (Run 1) | `slot-3` | **PASS** | 6/6 | 0 | `properties/ops match=True`, `viaJarsRemoved=True` | `20261206-151822-custom-p11184-b180-tax-treasury-signshop.json` |
| 2 | `b180-tax-treasury-signshop` (Run 2) | `slot-1` | **PASS** | 6/6 | 0 | `properties/ops match=True`, `viaJarsRemoved=True` | `20261206-151934-custom-p20900-b180-tax-treasury-signshop.json` |
| 3 | `tax` (新税制回帰) | `slot-1` | **PASS** | 8/8 | 0 | `properties/ops match=True`, `viaJarsRemoved=True` | `20261206-152043-custom-p38092-tax.json` |
| 4 | `sign-shop-browse` (既存看板店回帰) | `slot-1` | **PASS** | 8/8 | 0 | `properties/ops match=True`, `viaJarsRemoved=True` | `20261206-152210-custom-p39924-sign-shop-browse.json` |

### 実機確認要点
- `/tax`・`/treasury` で国庫残高・目標ゲージ・サーバー税率（`/trade 0%`）表示を確認。
- `/treasury dividend 60`（3 名へ `+20` ずつ・国庫 `-60`・新規発行 `0`）、`/treasury boost 50 25 10`＋`fugujobs grant fugubot2 40`（`+10` 国庫キャッシュバック・新規発行 `0`）、`/treasury grant fugubot3 15`（国庫 `-15`・新規発行 `0`）、`/treasury history` すべて実 SQLite 残高デルタ厳密一致。
- `/fugushop create`（引数なし）→ 27 枠ワンタッチ出店 GUI（プリセット 100 → 確定）→ 自動壁看板設置 → 80m 遠方から `/fugushop gui` 右クリック座標表示＆左クリック遠隔購入（買主 `-100` / 店主 `+98` / 国庫 `+1` / 焼却 `+1`・一律 2%）→ 店主左クリック「マイ看板店 管理」GUI → 2 クリック削除を 2 回連続 PASS。
- `tax.mjs` にて Jobs `15,000 / 50,000`（`0% / 5% / 10%`）境界＆通知、現地看板店 2%、`/trade` 0%（旧 `tax-percent: 2` からの自動移行含む）を 8/8 PASS。

---

## 5. 実クライアント OpenGL 撮影＆独立マルチモーダル Visual QA（`docs/audits/2026-12-06-B-180-visual-qa.md`）

- **撮影**: `slot-2` にて `real-client-test.ps1`（`b180-tax-signshop`, Round 2: `reportPass=True`, `screenshots=5/5`, `fuguErrors=0`, `properties/ops match=True`）。
- **Visual QA（`opencode/claude-sonnet-5-5`）**: Round 1（`P0:0 / P1:2`）→ 修正・再撮影 → **Round 2 全 5 カット PASS（`P0:0 / P1:0`）**。
- **証拠画像（`docs/audits/2026-12-06-B-180-evidence-shots/`）**:
  1. `01-b180-tax-treasury-chat.png` — `/tax` 税制・国庫進捗ゲージ・発動中 Jobs +25% ブースト・`/trade 0%` 表示
  2. `02-b180-quick-create-gui.png` — `看板店 ワンタッチ出店` 27 枠 GUI（一律 2%・自動看板＆浮遊表示ツールチップ）
  3. `03-b180-signshop-world-display.png` — 自動設置壁看板・チェスト・浮遊エメラルド＆価格ディスプレイ
  4. `04-b180-signshop-browser-remote.png` — `看板店ブラウザー` 54 枠 GUI（遠隔購入 ×1 / まとめ ×16 / 一律 2% ツールチップ）
  5. `05-b180-signshop-manage-gui.png` — `マイ看板店 管理` 27 枠 GUI（全枠非遮蔽・2 クリック削除安全ツールチップ）

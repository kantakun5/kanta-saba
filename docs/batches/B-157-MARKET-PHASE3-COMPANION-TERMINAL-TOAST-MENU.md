# B-157: FuguMarket Phase 3 — Companion 株式・為替ターミナル UI / Minecraft ネイティブ NEWS トースト / `/menu` 直通導線

- 状態: CLOSED (PASS) — 2026-12-06
- ブランチ: `feat/b157-market-phase3-companion-ui`
- 前提バッチ: `B-154`（SQLite・OHLC・実為替履歴・締切予約, CLOSED `e77a5a1`）, `B-155`（8社シグナル・セクター・レジーム・日次配当・指値/逆指値・NEWS板, CLOSED `3952ffd`）
- 対象モジュール: `fugu-market`, `fugu-command-hub`, `fugu-companion-client`, `fugu-companion-fabric`, `docs`

## 1. 目的

Phase 1/2 で構築した SQLite 永続化・OHLC ローソク足（10m/1h/1d）・BOJ/ECB 実為替履歴・日次配当・指値/逆指値・市場NEWS板を、Companion Mod 導入プレイヤー向けに **Minecraft ネイティブ石造り UI（`MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠）** の専用ターミナルと右上速報トーストへ統合し、さらに `/menu` から市場NEWS板へ直通できるようにする。

非 Mod クライアントおよび `/kabu classic` 利用者の既存チェスト GUI・ActionBar/チャット速報・全 CLI サブコマンドは 100% 維持する（`companion-required: false`）。

## 2. ワイヤープロトコル設計（v1）

| チャネル | 方向 | マジック | 最大サイズ | 用途 |
| --- | --- | --- | --- | --- |
| `fugu:market_s2c` | S→C | `FMK1` + `0x01` + UTF-8 JSON | 262,144 B | 市場スナップショット（11銘柄・OHLC足・保有/配当・予約/指値・履歴・NEWS・残高・通知設定） |
| `fugu:market_c2s` | C→S | `FMA1` + `0x01` + UTF-8 JSON | 4,096 B | 銘柄選択・タブ切替・時間足切替・成行売買・指値/逆指値・取消・通知ON/OFF・Classic切替・閉じる |
| `fugu:market_toast_s2c` | S→C | `FMN1` + `0x01` + UTF-8 JSON | 8,192 B | 市場NEWS速報トースト（`news_notify == true` の Companion プレイヤーへ限定配信） |

### 通知の重複抑止とデフォルト OFF 保証
- 市場NEWS通知の既定値は **`OFF`（オプトイン）** を維持する。
- `MarketBroker.publishNews(...)` は `news_notify == true` のオンライン購読者に対して、まず Companion トースト配信フック（`fugu:market_toast_s2c` 聴取中プレイヤーへ `FMN1` 送信）を試行する。
- Companion トーストが送信されたプレイヤーには非 Mod 向け ActionBar + チャット速報を抑止して二重通知を防ぎ、非 Mod プレイヤーには従来の ActionBar + チャット速報をそのまま配信する。

## 3. UI 設計（`MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠）

### 3.1 `MarketTerminalScreen`（`442×256` 2コンテナ石造りレイアウト）
- 非ネオン原則: `McUiPalette` + `McGuiChrome`（テクスチャ付き石パネル・トウヒ材木製ヘッダー・窪みウェル・羊皮紙カード・エメラルド残高ピル・Creative 上付タブ・ミュート無効ボタン）を使用。
- 明るい面（`#C6C6C6` / `#ECE4D0`）は暗色インク `shadow=false`、暗い面（木製ヘッダー・チャートウェル・ダークカウンター）は明色文字 `shadow=true`、全テキスト WCAG AA 4.5:1 以上。
- **左コンテナ（`134×256`）**: トウヒ材ヘッダー（`株と為替` + 相場局面バッジ）＋ **全11銘柄一覧**（アイテムアイコン・銘柄名・遊び用価格・前日比 % バッジ・選択ハイライト、スクロール不要で一覧表示）。
- **右コンテナ（`304×256` + 上付 Creative タブ 4枚）**:
  1. **チャート・売買 (`CHART`)**:
     - 上段トウヒ材ヘッダー: 選択銘柄アイコン・銘柄名/コード・現在値・前日比・エメラルド残高ピル。
     - ツールバー: **ローソク足 / 折れ線切替**、`10m` / `1h` / `1d` 時間足ボタン（FX は `1d` 実為替日足固定で `10m`/`1h` はミュート無効ボタン）。
     - FX 銘柄選択時は羊皮紙ストリップに **公表値・観測日** と **出所クレジット（`出所: 日本銀行` / `Source: ECB statistics`）＋「現実の為替取引ではありません」** を遊び用価格と明確に別行表示。
     - 窪みダークチャートウェル: OHLC ローソク足（陽線 `#4CC348` / 陰線 `#E05252` / ヒゲ＋出来高バー）と折れ線モード、Y軸価格目盛り・X軸時刻/日付・ホバー十字線＆OHLC/公表値ツールチップ。
     - 下段発注パネル: 注文種別切替（`成行` / `指値買` / `指値売` / `逆指値`、FX は次回公表予約モード）、クイック金額ボタン（`100`/`500`/`1000`）＋数量入力 `EditBox`＋目標値 `EditBox`（指値/逆指値時）、`買う`/`売る`/`予約` ボタン、約定・エラー通知ストリップ。
  2. **保有・配当 (`PORTFOLIO`)**:
     - 羊皮紙サマリー: 総元本・総評価額・含み損益・**日次配当プレビュー**（次回見込額・対象銘柄数・保有時間待ち件数・毎日 02:00 JST）。
     - 保有銘柄一覧（クリックでチャートへ移動）＋直近約定履歴。
  3. **予約・指値 (`ORDERS`)**:
     - 為替締切予約・指値/逆指値注文一覧と 1クリック `取消` ボタン。
  4. **NEWS板 (`NEWS`)**:
     - 相場局面バッジ＋目立つ **`NEWS通知: ON / OFF`** トグルボタン（既定 OFF 明記）。
     - スクロール可能な市場NEWS一覧カード（カテゴリ帯・時刻・見出し・詳細）。

### 3.2 `MarketNewsToastOverlay`（右上 Minecraft ネイティブ速報トースト）
- `HudElementRegistry.addLast` 登録。
- `McGuiChrome.drawTexturedContainerPanel` + 左 2px カテゴリ帯 + 羊皮紙本文 + アイテムアイコン（非ネオン・MC ネイティブ石＆羊皮紙表現）。
- 最大 3件スタック、6秒表示＋スライドイン/フェードアウト（`reduceMotion` 時はスライド省略）。
- `CombatStudioOverlay.isCutinHidingOtherHud()` を尊重し、`RaidHudState.get().snapshot().active()` 時は `RaidHudOverlay` 右パネルと重ならないよう左側へ自動退避。

### 3.3 `/menu` 直通導線（`fugu-command-hub`）
- `HubCatalog` スロット **`51`** に `PAPER`「**市場NEWS板**」（`相場の動き・為替・配当 /kabu news` → `kabu news`, plugin `FuguMarket`, permission `fugu.market.use`）を追加。

## 4. 品質ゲートと検証計画

1. 4モジュール単体テスト＆ビルド: `:fugu-market:test :fugu-market:jar :fugu-command-hub:test :fugu-command-hub:jar :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon`
2. 本番 Companion JAR 分離確認: `BOT_HITS=0` / `JIJ_BOT_HITS=0`（`MarketUiBotScenario` は `src/clientBot` 隔離）
3. 独立読み取り専用 Patrol 監査（`agy-claude`）: P0:0 / P1:0 PASS
4. 検証サーバー `slot-2` へ `FuguMarket.jar` / `FuguCommandHub.jar` をステージングし、実 Minecraft 26.2 Fabric クライアント（`real-client-test.ps1 -Scenario market-ui`）で **2回連続 PASS**（`fuguErrors=0`）＋主要画面の OpenGL スクリーンショット収集:
   - `/menu`（スロット 51「市場NEWS板」確認）
   - Companion ターミナル: 架空株ローソク足チャート / 折れ線モード / 実為替（`EURUSD`・`USDJPY`）日足チャート＋出所・免責分離表示 / 保有・配当タブ / 予約・指値タブ / NEWS板タブ（`NEWS通知: ON` 切替）
   - ワールド HUD 右上 **市場NEWS速報トースト**
5. 独立マルチモーダル Visual QA: 全スクリーンショットで重なり・切れ・コントラスト・非ネオン・FX表示分離を監査し P0:0 / P1:0 PASS
6. 非 Mod 回帰テスト（`b155-market-phase2`, `b154-market-hardening`, `market`, `market-tuning`, `market-sales-signal`）全 PASS

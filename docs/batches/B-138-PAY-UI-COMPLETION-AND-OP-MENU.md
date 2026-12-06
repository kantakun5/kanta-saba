# B-138: 送金UI（/pay）・全コマンドUI内完結化・OP専用メニュー統合

- **状態**: `CLOSED`（2026-12-03 検証台帳 `docs/audits/B-138-VERIFICATION.md` / 独立パトロール Round 2 GO `docs/audits/B-138-PATROL.md`）
- **開始日**: 2026-12-03
- **前提**: B-137（`/menu` 2ペインUI＋17項目インライン完結）`CLOSED` の拡張バッチ

## ゴール
1. **プレイヤー間送金（`/pay` ＋ `/menu` 内UI完結）**: 相手選択（オンライン一覧クリック＋キャッシュ済みオフライン名検索）・金額指定（プリセット＋インライン入力）・2段階確認・即時送金・受取通知までチャットコマンド不要で完結。非MOD環境向けにバニラチェスト `PayGui` も提供。
2. **高頻度未収録コマンドの `/menu` 追加＆全機能のUI内完結化**: 全 26 プラグイン＋サードパーティ（`BottledExp` / `GSit`）の全量監査に基づき、未収録7機能を追加し、チャット依存だった機能（オークション・作業台レベル・死亡座標・ペット呼出/装備/強化・RTP/魔法の鏡確認・HUD/座標/難易度・実績個別一覧・看板店検索/出店/編集・村人なじみ度/見積・レイド操作・カジノ賭け金・ショップ検索/64個売買・複数バッグ選択・サウンドボード音量等）をすべてUI内完結化。
3. **OP専用メニュー（`OP専用` 明記・厳格な権限制御）**: 全 OP/管理者コマンドを `admin` カテゴリ（タブ名 `OP専用`）へ整理し、OP/管理権限者のみに表示。非OPクライアントには通信ペイロード (`OPEN_MENU`) 段階から `admin` カテゴリ・`opOnly` 項目を一切送信せず、サーバー側でも `EXECUTE` / `INSPECT` / `PANEL_ACTION` をすべて fail-closed 検証。UI 上のタブ・一覧カード・インスペクタヘッダ・バニラチェストすべてに **`OP専用`** を明記し、副作用のある管理操作には2段階確認を実装。
4. **監査で見つかった権限・UIバグ修正**: `/raid start <seed>` の admin 権限漏れ、`/fugushop refresh` の admin 権限漏れ、`/jb status` の権限漏れ、`BagCommand`/`FuguVillagerCommand` の OP サブコマンド補完漏れ、`LoginRewardGui` slot 26 上書きバグ、`DeathKeepGui` 全ドロップ誤爆防止（2段階確認）。

## 共通プロトコル拡張契約（v1 後方互換）
- `fugu-core-api`:
  - `HubPanelRequest`: 5th field `String input`（既存4引数コンストラクタ互換維持）
  - `HubPanelView`: `MAX_ACTIONS = 8`, `Row` に 5th field `String actionId`, 新レコード `Input(placeholder, value, mode, maxLength)`, `HubPanelView` に 12th field `Input input`（既存11引数コンストラクタ互換維持）
- `fugu-command-hub` / `fugu-companion-fabric`:
  - `MAX_S2C_BYTES = 65536`（`PANEL_VIEW` は引き続き 32,000B 以内に自動トリム）
  - `OPEN_MENU`: `categories[].opOnly`, `entries[].opOnly`（非OPには `opOnly` カテゴリ・項目を送信しない）
  - `PANEL_VIEW`: `rows[].actionId`（任意・token検証）, `view.input`（任意）, `actions` 最大8個（5個以上は2段表示）
  - `PANEL_ACTION` C2S: 任意 `"input"`（最大64文字、制御文字拒否、生コマンド実行には絶対使用しない）

## 実装ウェーブ計画
- **Wave 1A（Hydrogen）**: `fugu-core-api` + `fugu-command-hub`（プロトコル・カタログ79項目・`OP専用`権限制御・バニラページング＆`OP専用`ボタン・`bottle_exp`内蔵パネル）
- **Wave 1B（Hydrogen 並列）**: `fugu-companion-fabric`（`OP専用`赤バッジ/タブ・クリック可能行・インライン入力欄 `EditBox`・2段アクションフッター・レイアウト数学＆Client GameTest 拡張）
- **Wave 2A（Hydrogen 並列）**: `fugu-core-plugin`（`/pay` 送金サービス/コマンド/PayGui/PayPanel・`hud`/`coords_gui`/`difficulty`/`op_core`/`op_hud_perf`・`AchievementGui`一覧・`LoginRewardGui`バグ修正・`DailyChallengeGui`強化）
- **Wave 2B（Hydrogen 並列）**: `fugu-auction`, `fugu-crafting`, `fugu-sign-shop`, `fugu-server-shop`, `fugu-trade`, `fugu-market`, `fugu-bags`
- **Wave 2C（Hydrogen 並列）**: `fugu-player-ux`, `fugu-gacha`, `fugu-raid`, `fugu-rpg`, `fugu-combat`
- **Wave 2D（Hydrogen 並列）**: `fugu-villager-bridge`, `fugu-holdings`, `fugu-jobs-bridge`, `fugu-minion-bridge`, `fugu-proposal-bridge`, `fugu-discord-hub`, `fugu-jukebox`, `fugu-media-bridge`, `fugu-soundboard`, `fugu-potions`, `fugu-enchant-bridge`, `fugu-mob-bridge`

## 検証・完了ゲート
1. 全 Gradle テスト PASS（全モジュール＋新規テスト）
2. MC 26.2 実機 Client GameTest PASS（`08-pay-transfer.png`, `09-op-admin-tab.png` を含む全スクショ取得＆目視確認、`GAMETEST_LEAK_COUNT=0`）
3. 独立パトロール（Gemini 4 Neon agy）**GO（`P0=0 / P1=0 / P2=0`）**
4. インストーラ・検証サーバー `26.2` ステージング・実機ライブテスト 2連続 PASS

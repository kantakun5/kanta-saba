# B-215 TAB 総合刷新＆`/pay` 送金（旧 B-134 / B-135 / B-136 の最新 `main` 統合・専用チャネル＆MC UI v2 刷新）

状態: **DESIGN（設計メモ確定・実装着手前）**  
作成日: 2026-12-09  
作業ブランチ / Worktree: `feat/b215-tab-overhaul-pay` / `fugu-wt/wt-b215-tab-overhaul-pay`（`main` `322d9101` 起点）  
参照元アーカイブ: `wip/jolly-wolf-tab-pay` (`d758a9e2`) — 旧 `B-134-TAB-DATA` / `B-135-TAB-INTERACTION` / `B-136-PAY`

---

## 1. ゴールと確定仕様（2026-12-09 ユーザー合意済み）

1. **3 本一括で最新 `main` へ移植・刷新し完結させる**:
   - **Part A（サーバー TAB データ・プライバシー・索引）**: 外部 TAB 6.1.0 + PlaceholderAPI（`%fugutab_*%`）で通常一覧（名前 / Discord 状態 / 戦闘職 / Jobs 略式 / 公開現在地 / 共同状態 / VC / AFK）を提供。非公開値はサーバー側で除外（マスク文字のみ隠す実装を禁止）。`player_directory`（新規参加分のみ・`playerdata` 非参照）を Core DB **V15** で追加。
   - **Part B（Companion Alt 長押し詳細 UI・取引＆送金入口）**: Fugu Companion 必須方針（`B-200`）に合わせ、旧チャット応答（`ALLOW_GAME`）を廃止し、**専用カスタムペイロードチャネル（`fugu:tab_s2c` / `fugu:tab_c2s`）** へ刷新。UI は **`docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`（MC UI v2: 非ネオン石造り `#C6C6C6`・トウヒ木ヘッダー・羊皮紙詳細ボックス・WCAG AA 高コントラスト・1.0x 日本語）** へ刷新し、既存の `PlayerTabOverlayMixin`（FuguJukebox 聴取チップ）と完全共存させる。
   - **Part C（`/pay` 送金・3 秒最終確認・オフライン通知・履歴）**: Core DB **V16**（`pay_intent` / `pay_notification`）＋ `PayService` / `/pay <target> <amount>` / `/pay cancel` / `/pay history`（1 回 100 万コイン上限・日次上限なし・税なし・3 秒待機後本人クリック最終確認・固定冪等キー `player-pay-<intentId>`・`UNKNOWN` 時同一キー照会のみ・無期限通知＆履歴）。
2. **共同状態（`coop`）の確定定義**:
   - **同じワールドにいるときのみ表示**（vanish / spectator / private world 保護を厳守。別ワールド・非公開時は非表示／`UNKNOWN`）。
3. **保護・運用制約（厳守）**:
   - 本番（`[home]/Desktop/26.2 - コピー`）・`pins.json`・本番プレイヤーデータ・秘密ファイル・人 OP 名 5 名は一切触らない。
   - UAC（管理者昇格）絶対禁止。必要時は `NEEDS-ADMIN.md` に記録して続行。
   - 既存 `plugins/TAB/groups.yml` を stage で自動上書きしない。
   - `FuguCompanion` 本番 JAR に `src/clientBot/` クラスを混入させない（`BOT_HITS=0`）。

---

## 2. アーキテクチャ＆通信契約

### 2.1 Core DB マイグレーション（`fugu-core-paper`）
`main` は `V14__trader_unlock_and_stock.sql` まで使用済みのため、直列に以下を追加する：
- **`V15__player_directory.sql`**: `player_directory`（`player_uuid`, `current_name`, `current_name_lower`, `last_seen_epoch_ms`, `updated_at_utc`）
- **`V16__pay.sql`**: `pay_intent`（固定冪等キー・状態機械 `PENDING/AWAITING_CONFIRM/SENDING/COMMITTED/FAILED/UNKNOWN/EXPIRED/CANCELLED`）＋ `pay_notification`（無期限保持・次ログイン時 1 回通知）

### 2.2 専用 Companion チャネル（`fugu:tab_s2c` / `fugu:tab_c2s`）
- **C2S (`fugu:tab_c2s`, max 512B UTF-8)**:
  - `FGT1|detail|<nonce>|<uuidOrName>` — 単一プレイヤーのサーバー権威詳細照会（ホバー 300ms / 検索確定時。全員先読み禁止）
  - `FGT1|trade|<nonce>|<uuid>` — サーバー側で UUID / オンライン / 自己除外 / `FuguTrade` / `fugu.trade.use` を再検証して `/trade <currentName>` をディスパッチ
  - `FGT1|pay|<nonce>|<uuid>|<amount>` — サーバー側 `PayService` へ送金開始を委譲（3 秒確認 GUI 起動・既存 `/pay` と同一検証＆冪等経路）
- **S2C (`fugu:tab_s2c`, max 16,384B UTF-8)**:
  - `FGT1|detail|<nonce>|<uuid>|<json>` — 公開制御済み `TabPlayerSummary` JSON（非公開フィールドは値を含めず `HIDDEN` のみ）
  - `FGT1|trade|<nonce>|<result>|<message>`
  - `FGT1|pay|<nonce>|<result>|<message>`
  - `FGT1|error|<nonce>|<code>|<message>`
- レート制限（250ms / プレイヤー）・nonce 形式検証（`[A-Za-z0-9_-]{1,32}`）・サニタイズは既存の `TabWireFormat` / `TabWireParse` を継承。

### 2.3 モジュール責務と既存機能との非干渉
| モジュール | 追加・改修内容 | 既存機能保護 |
|---|---|---|
| `fugu-core-api` | `dev.fugu.api.tab.*`（`coop` 同ワールド対応含む）, `dev.fugu.api.pay.*`, `dev.fugu.api.trade.TradeSessionView` | 既存 API 非破壊 |
| `fugu-core-paper` | `V15`/`V16` SQL & `MigrationRunner`, `PlayerDirectoryCore`, `PayIntentStore`, `PayNotificationStore`, `PayAmount`, `FuguCore` 公開メソッド | V1〜V14 互換・既存経済/トレーダー非破壊 |
| `fugu-core-plugin` | `dev.fugu.paper.tab.*`（`TabCompanionChannelHandler` 追加・`coop` 同ワールド判定）, `dev.fugu.paper.pay.*`, `FuguCorePlugin` / `plugin.yml` / `config.yml` | 既存 `/fugu transfer`・`B-200` ゲート非破壊 |
| `fugu-discord-hub` | `PresenceViewService`, `VoiceStateTracker`, `DiscordSrvVoiceLookup`, `PresencePrivacyStore` 登録 | `B-168`/`B-189`/`B-194` 絵文字・イベントログ非破壊 |
| `fugu-rpg` | `RpgTabSource`, `AfkTracker`, `AfkListener`, `JobsSnapshotService`, `JobsTabCache`, `TabRpgPreferences` 登録 | `B-190`/`B-197` ハント・ボス非破壊 |
| `fugu-combat` | `CombatClassView` サービス登録（クラス名のみ・Lv なし） | `B-131`〜`B-193` 戦闘ロジック非破壊 |
| `fugu-trade` | `TradeSessionViewImpl` サービス登録 | `B-180` 0% 税率・取引フロー非破壊 |
| `fugu-companion-client` | `dev.fugu.companion.client.tab.*`（`FGT1` パケット送受信・レイアウト・状態・3 秒キャッシュ・`TabPayEntry`） | 既存 UI / パレット非破壊 |
| `fugu-companion-fabric` | `TabNetworking`（`fugu:tab_s2c`/`c2s`）, `TabOverlayController`, **MC UI v2 `TabOverlayScreen`**, `PlayerTabOverlayMixin`（Jukebox チップ共存）, `src/clientBot` 検証シナリオ | 既存 Jukebox チップ・HUD 群・`B-200` hello 非破壊 |
| `distribution` | `configs/tab/groups.yml` seed, `apply-tab-groups.ps1`, `tab-groups-diff.ps1`, `test-tab-seed.ps1` | 既存 `groups.yml` 自動上書き禁止 |

---

## 3. 実行計画（編成と工程）

1. **Wave 1（爆速実装係・基盤）**: `fugu-core-api` + `fugu-core-paper` + `fugu-core-plugin`（V15/V16・TAB Core・`fugu:tab_*` チャネルハンドラ・`/pay` 一式・単体テスト）
2. **Wave 2（爆速実装係・プロバイダ並列）**:
   - レーン 2A: `fugu-discord-hub` + `fugu-combat` + `fugu-trade` + `distribution`
   - レーン 2B: `fugu-rpg`（AFK / Jobs / 生涯 XP TAB プロバイダ）
3. **Wave 3（爆速実装係・Companion UI）**: `fugu-companion-client` + `fugu-companion-fabric`（専用チャネル `TabNetworking`・MC UI v2 石造り `TabOverlayScreen`・`PlayerTabOverlayMixin` Jukebox 共存・`src/clientBot` シナリオ）
4. **独立パトロール（パトロール担当・Read-Only）**: 実装担当とは別セッションで全モジュール差分・プライバシー境界・DB 移行・チャネル安全・UI 設計準拠・フリーズ防止を監査し `docs/audits/2026-12-09-B-215-patrol.md` へ出力。指摘は爆速実装係が修正し再パトロール。
5. **結合ビルド＆全単体テスト**: 触った全モジュールの `--rerun-tasks` テストおよび `BOT_HITS=0` を実行し、`docs/audits/2026-12-09-B-215-test-results.md` へ出力。
6. **実機検証＆スクリーンショット証拠**: 検証スロット（`slot-3` 優先、空き次第 `gui-client`）で実 Paper＋実クライアント OpenGL 検証を実施し、スクリーンショットを `docs/audits/2026-12-09-B-215-shots/` へ保存、`docs/audits/2026-12-09-B-215-verification.md` に手順・日時と対応づけて記録。

---

## MC UI v2 統合ウィンドウ全面刷新設計 (2026-12-09)

旧来の「暗いバニラ TAB を再描画し、その横に詳細パネルを後付けする」構成を完全に廃止し、`docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`（MC UI v2）準拠の **一覧＋詳細 1 枚統合型・石造り浮遊ウィンドウ** へ全面刷新する。

### 1. 操作モデル・通信・非干渉（維持）
- **通常 TAB（Alt 非押下）**: バニラ TAB と既存 `FuguJukebox` 聴取チップ（`PlayerTabOverlayMixin`）を無変更で維持。
- **左 Alt 300ms 長押し**: `TabOverlayScreen`（MC UI v2 統合ウィンドウ）を開く。Alt 解放 / Esc / フォーカス喪失で閉じる（検索入力中・送金額入力中・`overlayPinnedByHarness` 中は Alt 解放で維持）。
- **通信・状態管理**: `fugu:tab_s2c` / `fugu:tab_c2s`、`TabOverlayState`、`COOP`（同ワールド）、`CREATED`/`REUSED` 正常扱い、`!TabNetworking.canSend()` ガードは完全維持。
- **ハーネス防御クリア**: `TabOverlayController.closeScreen()` および画面置換時にも `overlayPinnedByHarness = false` を確実にリセットする。

### 2. MC 26.2 描画契約とウィンドウ構造
- **背景暗幕**: `extractBackground` をオーバーライドして `McGuiChrome.drawScreenBackdrop(graphics, width, height)` を 1 回だけ描画（`TraderShopScreen` / `MarketTerminalScreen` と統一）。`extractRenderState` 側での重複呼び出し禁止。
- **浮遊石コンテナ**: 基準サイズ `442 × 256` 論理 px（小画面時は `MARGIN = 8` で安全に収縮・中央配置）。外枠は `McGuiChrome.drawTexturedContainerPanel`。
- **上端トウヒ木ヘッダバー**: `McGuiChrome.drawWoodHeaderBar(..., McUiPalette.DEFAULT_TRADER_ACCENT)`（高さ `18px`、短画面 `16px`）。左にタイトル `プレイヤー一覧`（`WOOD_HEADER_TEXT`, `shadow=true`）、横にオンライン人数ピル（`drawDarkCounter`、例 `オンライン 1人`）、右端に `16×16px`（短画面 `14×14px`）の閉じる `[×]` ボタン。
- **下部フッター（下端 `12px`）**: `INK_SECONDARY`, `shadow=false` で操作ヒント 1 行（`左Alt離して閉じる・クリックで固定・/で検索`）。

### 3. レスポンシブ 2 ペイン / 1 ペイン構成
- **ワイド時（論理幅 `>= 360px` かつ実画面 `>= 800×450`）**:
  - `INNER_PAD = 6`, `GAP = 6`、中央を `McGuiChrome.drawDividerVertical` で区切る。
  - **左ペイン（約 52% 幅：プレイヤー一覧＋検索）**:
    - 上部: 検索バー（高さ `16px`、`drawInsetWell` + `CREAM_PARCHMENT_BG`、入力中は `drawDarkCounter` + `CREATIVE_TAB_GOLD` 枠、プレースホルダ `「/」で名前・UUID検索（オフライン可）`）。
    - 中央: 凹み井戸（`WELL_BG`）内に石カード行リスト（行高 `22px`、行間 `2px`、`enableScissor` クリップ、ホイールスクロール＋`6px` スクロールバー）。
    - 各行は `drawStoneCard`（通常 `#C6C6C6` / ホバー `CARD_BG_HOVER` / ピン留め時は `CREATIVE_TAB_GOLD` 枠＋左端 `2px` アクセントリボン）。上段に `12×12` 顔アイコン（`PlayerFaceExtractor`）・固定幅非ネオン状態バッジ（`TabStatusStyle`）・プレイヤー名（`TEXT_PRIMARY`）、下段に戦闘職 / Jobs代表 / 公開現在地を `INK_SECONDARY` で省略表示（1.0x 日本語、`shadow=false`、文字重なりゼロ）。
  - **右ペイン（約 48% 幅：選択中プレイヤー詳細＆アクション）**:
    - 上部ヘッダカード（高さ `26px`）: `16×16` 顔アイコン＋プレイヤー名＋`オンライン`/`オフライン` ピル＋ピン留め表示。
    - 中央羊皮紙パネル（`drawParchmentSpeechBox(..., 0, false, false)`）: `LINE_HEIGHT = 12px`、`INK_SECONDARY` ラベル＋`PARCHMENT_TEXT` 値（`shadow=false`、1.0x 日本語）、ホイールスクロール＋`6px` スクロールバー対応で全詳細項目をはみ出しゼロで表示。通知バナーは羊皮紙下端〜アクション帯上部に 1〜2 行で収める。
    - 下部アクション帯（ボタン高さ `18px`、余白 `4px`）:
      - 通常時: 左 **「取引を開始」**（ホバー時 `setComponentTooltipForNextFrame` で `相手の画面も開きます` 表示、無効時は薄い石ボタンで黒箱禁止）＋右 **「送金 (/pay)」** の 2 カラム配置。
      - 送金入力モード時: 送金額入力欄（高さ `16px`、入力中は `CREATIVE_TAB_GOLD` 枠、単位 `コイン` 表示）＋ **「送金する」** / **「キャンセル」** 2 カラムボタン（各高さ `18px`）。
- **狭小ウィンドウ時（論理幅 `< 360px` または 実画面 `< 800×450`）**:
  - 1 ペイン構成へ自動切替（一覧ビュー ↔ 詳細ビュー、ヘッダ左 `← 一覧` ボタンおよび `Backspace` で復帰）。

### 4. テスト・検証追従
- `TabOverlayLayout` / `TabOverlayLayoutTest`: 統合ウィンドウ幾何・2 ペイン非重複・狭小 1 ペイン切替・ボタン幅/高さ・スクロール計算を単体検証。
- `TabOverlayRenderSafetyTest`: `extractBackground` オーバーライド・重複呼び出し禁止・MC UI v2 プリミティブ・専用チャネル・非ネットワーク描画を静的検証。
- `TabOverhaulUiBotScenario`: 新統合 UI で 01〜04（バニラ TAB・統合一覧・詳細表示・送金入力）をアサート＆撮影。

---

## 通常 TAB 強化設計（バニラ暗背景＋Companion 6 列ピクセル整列・2026-12-10 確定）

Alt なしの通常 TAB（`PlayerTabOverlay`）をバニラ暗背景ベースのまま Fugu Companion で強化し、`offline-mode` 含む顔アイコン・固定幅状態カッコ・6 列ピクセル完全整列・ヘッダ／列見出し／フッタ・既存 Jukebox 聴取チップ共存を実現する。

### 1. 見た目トーンと二重描画抑止
- **バニラ暗背景ベース（半透明黒・高透過で背後のゲーム画面を視認可能）**:
  - 外枠パネル: 背景 `0x6E0C0C10`（約 43% 不透明） + 1px 外枠 `0x448A8A8A`
  - ヘッダ帯（高さ `18px`）: 背景 `0x88121218`（約 53% 不透明） + 下部 1px 区切り線 `0x38FFFFFF`
  - 列見出し帯（高さ `13px`）: 背景 `0x50101016`（約 31% 不透明） + 下部 1px 区切り線 `0x38FFFFFF`
  - プレイヤー行（行高 `13px`）: 交互背景 `0x14FFFFFF` / `0x08FFFFFF`、ローカルプレイヤー行は控えめな半透明ハイライト `0x26FFD24A`
  - フッタ帯（高さ `15px`）: 背景 `0x88121218`（約 53% 不透明） + 上部 1px 区切り線 `0x38FFFFFF`
  - 全テキスト 1.0x 日本語・`shadow=true`
- **二重描画抑止**: `TabOverlayScreen`（Alt 長押し統合 UI）が開いている間は `PlayerTabOverlayMixin.extractRenderState` HEAD で通常 TAB 描画をキャンセルし、二重描画しない。

### 2. レイアウト構成（ヘッダ・列見出し・6 列プレイヤー行・フッタ）
- **ヘッダ（上端）**: 左にサーバー名 `ふぐサーバー`（落ち着いた白/薄金）、右に `オンライン N人` ＋ 現在時刻 `HH:mm`（`LocalTime.now()`）。
- **列見出し行**: データ列の X 座標と完全一致させて `状態` / `プレイヤー` / `戦闘職` / `Jobs` / `現在地` を `McUiPalette.DARK_TEXT_MUTED` で表示。
- **プレイヤー行（左から順）**:
  1. **顔アイコン**: `9×9`（`PlayerFaceExtractor.extractRenderState` で `offline-mode` 含め全行描画）
  2. **固定幅状態カッコ**: `font.width` 実測の `[` `]` 固定幅＋ラベル中央寄せ（`TabStatusStyle` 非ネオン色・`shadow=true`）
  3. **MC 名**: 自分行は控えめにハイライト
  4. **戦闘職**: クラス名のみ（未選択は `—`）
  5. **Jobs 略式**: 代表 1 つ + 他件数（未加入は `—`）
  6. **公開現在地**: `非公開` 等（狭画面時は `TabRowLayout.compactCoordinates` で座標部分を優先保持）
  7. **右端**: FuguJukebox 聴取中プレイヤーには既存の 8×8 ミニカバー＋8 本ミニビジュアライザー聴取チップを表示＋Ping（`Nms` 色分け表示）
- **フォールバック & 多人数クランプ**:
  - 既存 `TabRowText` / `TabRowColumns` / `TabStatusStyle` を再利用し、`groups.yml` 新シード未適用行でも崩れずフォールバック。
  - 画面高さ超過時は安全に最大表示行数へクランプし、`他 N人（左Alt長押しで全件・検索）` の省略行を表示（画面外はみ出しゼロ）。
- **フッタ（下端）**: 左に自分の Ping（`Ping: Nms`、ローカルプレイヤーの `PlayerInfo.getLatency()`）、右に操作ヒント `左Alt長押しで詳細・取引・送金`。

### 3. アーキテクチャ・安全制約・Patrol Round 4 P3 回収
- `fugu-companion-client`: 純粋計算クラス `NormalTabLayout.java` と単体テスト `NormalTabLayoutTest.java` を新設（列幅・列 X 座標・狭画面 640×360 収縮・多人数クランプ・非重複検証）。
- `fugu-companion-fabric`: `NormalTabHudRenderer.java` を新設し、`PlayerTabOverlayMixin.java` から呼び出す。`extractRenderState` 内での I/O・ネットワーク・`setScreen` を禁止し、例外時はバニラ描画へ安全にフォールバックする。既存の `TabRowRect` キャプチャ（`TabRowSnapshotSource`）と Jukebox 聴取チップ共存を維持する。
- Patrol Round 4 P3 修正（`TabOverlayScreen.java`）:
  - プレイヤーカード内暗背景バッジ（`drawDarkCounter` 上）のテキストを `shadow=true` に統一。
  - `payMode` / `searchMode` 中に Esc で入力解除した直後の `keyReleased` で画面ごと閉じないようワンショットガードを追加。

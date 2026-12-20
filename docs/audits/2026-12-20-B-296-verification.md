# B-296 UI 被り改修 Wave 1 検証記録（2026-12-20）

- 計画書: [B-296-UI-OVERLAP-WAVE1-SCREEN-GATE-AND-CHAT-UI.md](../batches/B-296-UI-OVERLAP-WAVE1-SCREEN-GATE-AND-CHAT-UI.md)
- 実装・検証候補 HEAD: `9505ee186910470c629f1abda5a8a11acb6753ed`（ブランチ `feat/b296-ui-overlap-wave1`）／G5 `main` 統合コミット: `bb23ee91811260000b79e011dbe660130f253353`
- 範囲: 系統 A（任意 Screen 開放中の live HUD 抑止統一）＋系統 C（音声専用画面・絵文字候補の追従/排他）。B-297（HUD 自動回避）・B-298（サーバー側仲裁）は非ゴール。
- 状態: **実装・単体テスト・独立パトロール・G4 ローカル実クライアント 2 Run・Visual QA・G5 `main` 統合完了（PASS）**。G6（実マイク・実投稿・Discord/API・実 MediaGateway 送信・本番等）は別承認・未実施。

## 1. 実装サマリ

| レーン | 内容 | 主な変更ファイル |
|---|---|---|
| L1 | 音声専用画面の純ロジック（状態機械・resolve・許可操作・CloseReason 作用 a〜j・320×240 最小寸法・縦積み/スクロール/フォーカス） | `VoiceMessageScreenModel.java`, `VoiceMessageScreenLayout.java`（新規）＋テスト |
| L2 | チャットアンカー純ロジック（`anchorBottom=min(inputTopY-2, sh-40)`、`EmojiPickerLayout` anchored 版） | `ChatOverlayAnchor.java`（新規）, `EmojiPickerLayout.java`＋テスト |
| L3 | HUD 共通ゲート `FuguHudGate`・状態更新分離 `FuguHudStateTicker`・live HUD 15 本・Combat/Money/MapNav/Jukebox 分離・プローブ・ID 別表 | `FuguHudGate.java`, `FuguHudStateTicker.java`（新規）、HUD 15 本、`MapClientMod`, `CombatHudLayoutScreen` 等＋テスト |
| L4 | 音声専用画面 UI・チャット音声アダプタ（本番送信結果は常に UNKNOWN、fake ポート専用 SENT/NOT_SENT）・保留1件別枠（保留中も新規録音可・送信は保留0件時のみ）・復帰トークン・publish 厳密アンカー/三値化/watchdog・`FuguCompanionClient` 世代・`VoicePlaybackService`・`VoiceMessages` 2 パス・`MediaUploadClient` カウンタ | `VoiceMessageScreen.java`, `ChatVoiceUi.java`, `VoiceMessagePorts.java`, `MultilineScrollAccessor.java`（新規/改修）、`FuguCompanionClient.java`, `VoicePlaybackService.java`, `VoiceMessages.java`, `MediaUploadClient.java` |
| L4（絵文字） | `EmojiResolution`（NO_FIT ＞ 可視性不能 ＞ VANILLA_SUPPRESSED、条件表・FRAME_ONLY・Escape×NO_FIT）、`ChatEmojiUi` 入口適用、`ChatScreenMixin` Up/Down ガード・音声 4 引数、空結果描画修正 | `EmojiResolution.java`, `ChatEmojiUi.java`, `ChatScreenMixin.java`, `ChatScreenAccessor.java`, `mixins.json` 等 |
| L5 | `ui-overlap-wave1` ClientBot シナリオ（寸法巡回 6 件、座標/フォーカス、fake 音声全フロー、絵文字入口検証、HUD 必須代表7本＋slot_odds 実描画・25秒長時間、候補/実ロード監査）、`real-client-test.ps1` 新シナリオ配線（600 秒・`FUGU_BOT_RUN_ID`・起動前候補スナップショット・summary/report 所有者分離・パス相対化） | `UiOverlapWave1BotScenario.java`（新規）, `FuguClientBotMod.java`, `real-client-test.ps1` |
| L6 | 検証記録・Visual QA・証跡・ユーザー確認チェックリスト追記 | 本ファイル、`2026-12-20-B-296-visual-qa.md`, `2026-12-20-B-296-evidence/`, `docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md` |

詳細メモ: `docs/audits/2026-12-20-B-296-l1-notes.md` 〜 `l4-wiring-notes.md`, `l5-scenario-notes.md`, `l5-script-notes.md`。監査・パトロール記録: `docs/audits/2026-12-20-B-296-plan-audit.md`, `2026-12-20-B-296-impl-patrol-r1.md`, `2026-12-20-B-296-l5-patrol-r3.md`。

## 2. 承認・監査・パトロール

- **Dot 監査**:
  - R1 受付 `68cb0fb8…` → 改訂版返却（専用音声画面）。
  - R3 受付 `5197da4d…` → 全文修正版返却。
  - 8 巡目 4 班 GO 後の再提出 `a3ba1464…` → **監査保留記録（着工保留）**（投稿の確認と出所・送信呼出し前失敗・権限/検証・絵文字読替え）。補記を正本 6 文書へ反映（`042951e7`）。
- **ユーザー回答・着工承認**（`docs/audits/2026-12-20-B-296-user-approval-and-scope.md`, `809e40ac`）:
  - 本番送信成功は **UNKNOWN 維持**・結果チャネル（operationId 付き）は別バッチ（未採番）。`SENT`/`SENT_RETURN`/再確認 `NOT_SENT`→`PREVIEW` は fake ポート専用。
  - 追加回答: **保留 1 件のまま閉じ後は新規録音可**（保留中も録音・試聴可、新規送信は保留0件時のみ、送信不可＋通知）。
  - 着工範囲: L1〜L6 実装＋単体＋検証スロット（slot-2/3）ローカル実クライアント検証＋Visual QA まで。G5 main 統合・G6 本番等は別承認。
- **独立パトロール**:
  - 計画パトロール 1〜9 巡（4 班）を経て保留記録・回答整合を確認。9 巡目記録: `2026-12-20-B-296-plan-patrol-4-r3-r9.md`（4 班 CONDITIONAL・P0=0・P1×14 → 実装契約を r9 §2 に確定）。
  - 実装後パトロール 1 巡: 4 班すべて **GO（P0=0 / P1=0）**（`2026-12-20-B-296-impl-patrol-r1.md`）。
  - L5 パトロール 3 巡: P0/P1 指摘（FINISH カウンタ再計算、同一 tick 連続クリック、スクショ撮影時点、candidate/actual 構造不一致、HEAD 固定、F1/HUD プローブ到達性、複数行バニラ候補 staging、改行付き下書き、`requireVoiceScreen` 順序等）を修正し、**最終 4 班 GO（P0=0 / P1=0）**（`2026-12-20-B-296-l5-patrol-r3.md`）。Visual QA 修正差分も 4 班再確認（P1 条件は動的検索語＋候補一致チェックで解消し Run 証跡で確認）。

## 3. 単体テスト（最終実行）

- 実行コマンド: `.\gradlew.bat :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon --console=plain`
- 結果: **BUILD SUCCESSFUL in 48s / 26 actionable tasks: 26 executed / FAILED なし**
- ログ: `docs/audits/2026-12-20-B-296-unit-tests.txt`（UTF-8）
- 件数（TEST XML 集計）:
  - `fugu-companion-client`: suites=142 / tests=**1011** / failures=0 / errors=0 / skipped=0
  - `fugu-companion-fabric`: suites=96 / tests=**677** / failures=0 / errors=0 / skipped=0
  - 合計 **1688 tests PASS**。`compileClientBotJava` PASS。
- 備考: 実行中に既知の deprecation warning（`FishingUiBotScenario.java`）と JDK/joml の Unsafe 警告のみ。既知環境依存 2 件（`PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`, `PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`）は対象モジュール外。

## 4. G4 ローカル実クライアント検証（2 Run 連続 PASS）

- 環境: 検証スロット `slot-2`（`C:\Users\12100f\AppData\Local\fugu-verify\slot-2`、port 1124 / RCON 25576）、`fugu-coord.ps1` 予約キュー経由、`-RequireCompanion`、`-TimeoutSec 600`、`fugu-coord.ps1` リースは実行毎に解放済み。
- コマンド: `real-client-test.ps1 -Scenario ui-overlap-wave1 -Target auto ... -RequireCompanion`（Run1）/ `-Target <slot-2パス>`（Run2）、Owner `commander-b296-g4`。
- **Run1**: runId `20261220-112042-slot-2-p23756`、開始 `2026-12-20T02:20:41Z`、終了 `02:22:47Z`
- **Run2**: runId `20261220-112450-slot-2-p55092`、開始 `2026-12-20T02:24:49Z`、終了 `02:26:55Z`
- 両 Run 共通:
  - `head=9505ee186910470c629f1abda5a8a11acb6753ed`、`worktreeDirtyBeforeLaunch=false`、`headOk=true`
  - `report.pass=true` / `summary.pass=true` / `clientExitCode=0` / `timedOut=false`
  - 候補スナップショット: 起動前 `writeClientBotLaunchSpec` から独立取得（`source=pre_launch_launch_spec`）、entries=165、`candidateSource=independent`、`candidateVersusActualPass=true`、actual entries=14 / modules=10（`fugu-companion`, `fugu-client-bot`, および client/bridge/contracts/core-api/map/jukebox/life/tv 系）、`moduleAudit.passed=true`
  - 候補 manifest ファイル SHA-256（runId を含むため Run 間で別値）:
    - Run1 `b8fd5de01f5a42ccaee9b2205f819f91aa8a8fa4355248ef182357ff7937a9f7`
    - Run2 `7e2bf7b178d8d790b2ab0e8763a27c0daa248f9f9baecbee48414eec72c0a552`
  - Companion ゲート: `requireCompanion=true`, `companionGateVerified=true`, `companionGateNote` 記録（`companion-required=true` 一時適用・終了後 SHA-256 一致復元）
  - fuguErrors 3 系統: botReport=0 / clientLog=0 / serverLog=0（クライアントログ既知除外 0、サーバーエラー 0）
  - 設定・復元: server.properties / ops.json / FuguCore config.yml の SHA-256 前後一致、`restoredFromCurrent=true`
  - スクリーンショット: 各 **35 枚**（合計約 15.5MB、report.screenshots の相対パスと一致）
  - 本番送信ゲート（証跡記録）: `productionPortSelected=true`, `modelGateUnknownForced=true`, **`productionQueryDirectCallVerified=false`**（本番 query 入口は private のため直接呼出せず、ポート種別＋モデルゲート単体テスト＋候補行でも常に UNKNOWN のテストで担保）。`MediaUploadClient.createdCountForTest()==0`、実 publish 0（fake invoke 分差引後）。**実アップロード・実 `/media voice` 送信は未実施**。
- **寸法巡回（実測、両 Run 一致）**:

| 要求論理寸法 | guiScale | 実測論理 | 物理 | 開始可否 |
|---|---|---|---|---|
| 319×240 | 1 | 319×240 | 319×240 | 拒否（中心クリック後も IDLE・外側クリック不発） |
| 320×239 | 1 | 320×239 | 320×239 | 拒否 |
| 320×240 | 1 | 320×240 | 320×240 | 開始可（初期表示で開始ボタン visible/enabled/hittable・クリックで STARTING/RECORDING） |
| 321×241 | 1 | 321×241 | 321×241 | 可 |
| 542×360 | 2 | 542×360 | 1084×720 | 可 |
| 640×360 | 2 | 640×360 | 1280×720 | 可 |

- **必須代表 HUD 7 本の実描画観測（両 Run）**: `money_hud`, `combat_hud`, `map_nav_hud`, `minimap_hud`, `raid_hud`, `pet_status_hud`, `onboarding_mini_hud` すべて `observed=true`（visible→InventoryScreen 開放中 blocked→restored の 3 スクショ＋状態読取＋プローブ差分）。加えて非必須 `slot_odds_hud` を参考観測。プローブは補助であり描画証明に別途スクショを使用。25 秒長時間開閉（Money 増減期限・Combat CD 遷移・MapNav 到着 toast なし）を実施。
- **音声検証（fake ポートのみ）**: 下書き復元（改行込み 21 文字・cursor/highlight/scroll）、STARTING 取消＋遅延 callback、録音→ENCODING→PREVIEW、試聴 3 態、破棄確認、確認窓 5 秒→SEND_UNKNOWN、再確認 UNKNOWN、HOLD_CONFIRM 二段確認→HOLD_CLOSE、保留 1 件下の新規録音可・送信不可＋通知、保留再確認、fake SENT_RETURN、fake 再確認 NOT_SENT→PREVIEW、直接 NOT_SENT→SEND_FAILED、anchor 捕捉失敗（held/pending/watch なし）、publish 後例外→INJECTION_UNKNOWN、upload watchdog（期限で cancel・遅延成功非 publish）、ENCODING 5 秒期限、空/失敗 encode、録音中縮小→PREVIEW、FORCED 終端。
- **絵文字検証**: 入口イベント経由で inputTopY 追従（1/複数/最大行）、オートコンプリート消費/非消費、バニラ CommandSuggestions 可視化（`/`）＋複数行 raw staging での Up/Down 非消費、ボタン toggle 4 ケース、Escape×NO_FIT、no-fit 閉鎖＋フォーカス復元、スクロール/クリック所有権。FRAME_ONLY（可視性取得不能）は実機再現不能のため pure resolver 単体テスト範囲として明記。修飾検索語は開始時にカタログ実在 alias から動的選択し、`picker_query_matches_catalog=PASS`。
- **Run1 / Run2 安定フィールド比較（すべて一致）**: HEAD、候補 entries 165 件（pathHash/sha256/kind/label）、actualLoad モジュール、configSummary、targetProperties、寸法 6 件、必須代表 7 本 observed、スクリーンショット 35 件名。Run 時刻・runId・manifest ファイル SHA（runId 含有のため）のみ差分。
- **パス・秘匿チェック**: summary/report に絶対パス・ユーザーパスなし（`C:\…` 0 件）、report に UUID 形式 0 件、合成 asset ID のみ、チャット本文なし。raw ログは証跡フォルダに保存し本記録に貼らない。

### 証跡
- `docs/audits/2026-12-20-B-296-evidence/real-client-run1/`（`summary.json`, `report.json`, `candidate-modules.json`, `screenshots/` 35 枚, `done.flag`, ログ）
- `docs/audits/2026-12-20-B-296-evidence/real-client-run2/`（同 35 枚）
- 元出力: `distribution/spikes/evidence/real-client/20261220-112042-slot-2-p23756-ui-overlap-wave1/`, `.../20261220-112450-slot-2-p55092-ui-overlap-wave1/`
- Visual QA: [2026-12-20-B-296-visual-qa.md](2026-12-20-B-296-visual-qa.md)（Gemini 4 Neon xhigh、**PASS / B-296 内 P0=0・P1=0**）

## 5. 既知残置・未検証（明記）

1. **未検証（別承認・別担当）**: 実マイク録音、実 MediaGateway アップロード、`/media voice` 実投稿、Discord/API、本番サーバー、`slot-1`、本番 DB/`pins.json`、ユーザー実機での手触り・最終目視（`USER-REAL-CLIENT-TEST-CHECKLIST.md` の B-296 章）。
2. **本番送信成功**: 仕様どおり常に `SEND_UNKNOWN`（保留して閉じる・切断・world 変更のみ、再送・破棄不可、再確認も常に UNKNOWN）。結果確定チャネル（operationId 付き）は別バッチ・未採番。
3. **本番 query 直接呼出の検証**: 上記のとおり入口が private のため未実施。モデルゲート単体テスト・本番ポート選択・候補行ありでも UNKNOWN のテストで担保し、report に制約を明記。
4. **F1 実キー**: ボットから OS 実キーを送れないため内部 toggle で代替。blocked は「hidden + InventoryScreen」複合抑止として観測し `realKeyVerified=false` を明記（単独 hidden は Hud が subtitle 層を呼ばないためプローブ到達不能）。ユーザー実機で F1 実キー確認が必要。
5. **可視性取得不能時の FRAME_ONLY**: 実クライアントでは CommandSuggestions accessor が動作するため再現不能。pure resolver 単体テストで担保し report に `NOT_VERIFIED_IN_CLIENT` と記録。
6. **Combat ready 音**: 公開フックがなく音そのものの直接観測は未実施。状態（`remainingCdMs==0`）・スクショ・抑止中遷移消費の単体テストで代替し未検証と明記。
7. **非必須 HUD 7 本**（`life_hud`, `ashvald_boss_hud`, `market_news_toast`, `onboarding_toast`, `pet_petting_gauge`, `combat_studio`, `jukebox_now_playing`）: ボットスコープで安全な合成注入手段がないため N/A 理由付き。必須代表 7 本＋`slot_odds_hud` の計 8 本を実描画観測（10 本目標は未達、契約上は理由付き N/A 許容）。
8. **HUD 同士の既知重なり（B-297/B-298 非ゴール）**: `raid_hud`×`minimap_hud`、`map_nav_hud`×上端更新通知、`minimap_hud` 右端の僅かな文字端重なり。Visual QA でも既知残置として別記。
9. **P2/P3（任意改善）**: `voice-preview-319x240` 戻るボタン下辺接触（下余白 0、判読可）、極小解像度の日本語ビットマップ粗さ・波形右余白、絵文字略称フォールバック表示。LT にて記録済み。
10. 実装後パトロールの P2/P3（L1 テスト追加余地、`HELD_NOTICE` マウス導線、`OnboardingRenderGuards` 残存 helper、fallback tick 未実装 等）は非阻害として各記録に明記。

## 6. 承認境界・次工程

- **G5 main 統合**: ユーザー承認（2026-12-20）を得て merge リース＋`check-main-clean` 経由で `main` へ統合済み（§7）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` も更新済み。
- **G6 本番・外部・実マイク・実投稿**: 別承認。本バッチでは未実施。
- ユーザー実機確認項目は `docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md` §7 に追記済み。

## 7. G5 main 統合記録（2026-12-20）

- 統合コミット: `bb23ee91811260000b79e011dbe660130f253353`（`--no-ff`・親 `1009e5b03df08ebbae23749bd77e8e34c8265838` / `d14c20e2413c402c8676c99e316711e90c8cc994`）。merge リース `lease-62247262e30d` 使用。
- 競合解消: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java` で、main 側の `adventure-guide-ui` シナリオ分岐と B-296 の `ui-overlap-wave1` 分岐を双方保持して解消。`distribution/scripts/real-client-test.ps1` は main 側変更と自動マージされ、`FuguCompanionClient.java` は B-296 差分のみ。統合後の `B296L4WiringContractTest` / `B296L5ScriptContractTest` を含むテストが PASS。
- 統合後再検証（コミット `bb23ee91`、ASCII パスの worktree で実行）:
  - コマンド: `.\gradlew.bat :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon --console=plain`
  - 結果: **BUILD SUCCESSFUL in 48s / 26 actionable tasks: 26 executed / FAILED なし**、`compileClientBotJava` PASS。
  - 件数（TEST XML 集計）: `fugu-companion-client` 143 suites / **1028 tests**、`fugu-companion-fabric` 97 suites / **685 tests**、合計 **1713 tests PASS**（failures=0 / errors=0 / skipped=0）。main 追加分（B-287 系テスト等）を含む。
- 備考: main 作業ツリー（`C:\Users\12100f\Desktop\じさく`）直下では Gradle テストワーカーが Loom の Minecraft JAR を解決できず、既知の `PetBackAccessoryGeometryTest` 初期化エラー（`com/mojang/blaze3d/vertex/VertexConsumer` の `NoClassDefFoundError`。B-288/B-270 でも既知環境依存として記録済み）となるため、同一コミット `bb23ee91` を ASCII パスの worktree で再検証した。
- 片付け: 統合・文書更新後に merge リースを解放し、`fugu-coord.ps1 lane-done` でレーン完了、作業 worktree を撤去。

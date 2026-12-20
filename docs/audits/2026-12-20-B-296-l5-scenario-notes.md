# B-296 L5 実装メモ（ClientBot シナリオ本体 `ui-overlap-wave1`）— 2026-12-20

- 担当: L5（ClientBot シナリオ本体）。正本: 追補 §8・§13.3・§14.4・§15.4・§16.4・§17.4・§18.2・§19.3・末尾 Dot 補記 1〜4、パトロール統合記録 r9 §2、ユーザー承認記録、L1〜L4 実装メモ。
- 成果物（本レーン所有分のみ）:
  - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/UiOverlapWave1BotScenario.java`（新規）
  - 本メモ
- 触っていない: `FuguClientBotMod.java` / `real-client-test.ps1`（L5B 担当）、本番ソース、既存シナリオ（旧 `ChatVoiceUiBotScenario` は休眠資産・実行しない・合格根拠にしない）、`docs/STATUS.md`・`NEXT-CONTEXT.md`、`build.gradle.kts`。
- **本メモは実装記録であり検証結果ではない。コンパイル・実クライアント実行・自己パトロールは未実施（指示どおり書くだけ）。実測は指揮官の G4 で確認する。**
- **修正ラウンド（PA13/PB13/PD13 指摘対応）**: FINISHカウンタの clear 前確定値化（PA13-01）、同一tick連続クリックの分割（PA13-02）、`voice.productionGate` 明示化（PA13-03）、絵文字スクショの settle/撮影時点修正（PB13-01）、バニラDown非消費（PB13-02）、待ち上限短縮（PB13/PD13-04）、`return_token_one_shot` の恒真除去（PD13-07）を反映済み。**本ラウンドでも未実行（実測は G4）。**
- **修正ラウンド2（コンパイルエラー）**: `tickWatchdog` 内の `case 30` 重複（新規録音完了ケースと既存watchdog待ちケース）を、既存待ちケースを `case 31` へ振り直して解消済み。
- **修正ラウンド3（PA14/PD14 指摘対応）**: F1プローブ読取のtick分割＋Screen無し状態でのtoggle（PA14-01）、HUD blocked観測を in-game UI Screen（`InventoryScreen`）へ変更（PD14-01。javap確認は §3-D）、バニラ候補可視化入力を `/` 単一行へ変更し複数行ガードを分離（PD14-02）、スクショ枚数・settle・カウンタnotFinalized・watchdog同一tick読取の是正（PB14-P2/PA14 P2）。**コンパイルは L5 修正段階では未実行。指揮官が `:fugu-companion-fabric:compileClientBotJava` を実行し、結果を `docs/audits/2026-12-20-B-296-unit-tests.txt` 等へ記録する（PD14-03）。実クライアント実行も G4 で指揮官実施。**
- **修正ラウンド4（PD15/PB15/PA14-P2 指摘対応）**: 複数行バニラガードを raw setter staging（単一行 `/` で可視を確立後に `fugu$setValue` で複数行化し responder を呼ばない）へ変更（PD15-01）、F1 blocked を hidden＋InventoryScreen 複合で観測へ是正（PD15-02）、DRAFT改行保持を `MultilineChatAccessor.fugu$setValue`＋`fugu$onValueChange` 化（PD15-03）、slot_odds を非必須INFOへ格下げ（pass条件から除外）、notesのChatScreen記述是正・EMOJI_SETUP待ち上限・スクロールsettle撮影順の追記。**本ラウンドでも未実行（実測は G4）。**
- **修正ラウンド5（G4 Run1 実行時バグ）**: `tickDimTour`/`tickFocusTests` のメソッド先頭 `requireVoiceScreen` が、破棄確定後に ChatScreen へ戻った直後のチャット側ケース（dim case9 / focus case7）より先に走り例外になる問題を修正。両メソッドともチャット側ケースを switch 前に分離処理し、voice画面が開いているケースでのみ `requireVoiceScreen` する構造へ変更（case番号・ディスパッチ先は不変）。他フェーズも同型監査済み（先頭requireはこの2メソッドのみで、他は全てケース内取得のため問題なし）。
- **修正ラウンド6（Visual QA／G4証跡）**: `onboarding_mini_hud` 活性化に fabric 側 `OnboardingClientController.onSnapshot(OnboardingSnapshotBridge.from(snap))` を追加（overlayはcontrollerを読むため、client側のみの注入では描画されなかった。controllerはリセットしない）。`EMOJI_BUTTONS` の検索語を実在候補に一致する `"image"`（`PICKER_QUERY`）へ統一し、picker-openスクショに実候補を表示。`EMOJI_VANILLA` の `"smile296"` は FRAME_ONLY の文字列表示確認として意図的に残置（コード内コメント・§4参照）。
- **修正ラウンド7（PF2-C-01）**: `EMOJI_BUTTONS` の検索語を固定値から動的選択（`pickerQuery`）へ変更。開始時に `searchUsable("image")` が非空なら `"image"`、空なら `searchUsable("")` 先頭エントリの alias を選択し、`picker_query_matches_catalog`（一致件数>0）で検証する。カタログ未達時は false で全体FAILとなる（空結果のままスクショPASSしない）。

## 1. シナリオ契約（L5B との一致事項）

- シナリオ名 `ui-overlap-wave1`。`FuguClientBotMod` から `new UiOverlapWave1BotScenario(scenario, outDir, host, port, user)` で登録され、`onEndTick(Minecraft)` / `onDisconnect(Minecraft)` を持つ（既存ランナー同型）。
- **hard timeout 540,000 ms**（PS 600 秒より短く、超過時も含め必ず `report.json` を残す）。
- **report.json は bot 単一所有**（`outDir/report.json` のみ）。**`summary.json` は書かない**（PS 所有）。スクショは `outDir/screenshots/*.png`、report には相対パス `screenshots/...` のみ。既存ハーネス慣行として `done.flag`（status のみ）も書く。
- **runId**: `FUGU_BOT_RUN_ID`（env）→ `fugu.bot.runId`（property）→ `"unknown"` の順で解決し report に記録。
- report 必須フィールド: `scenario, runId, pass, hardTimeoutMs, startedAt, finishedAt, gameDirSlot, candidateSource, candidateManifestUsed, moduleAudit, config, fuguErrors, steps[{name,status,detail}], failures[], screenshots[{name,file,bytes}], dimensions[], voice{}, emoji{}, hud{}`。`pass` は全必須チェック（`checks`）・`moduleAudit.passed`・`fuguErrors==0`・必須代表7本全実観測のときのみ true。
- 秘匿: 絶対ユーザーパス・UUID・実 assetId（合成 `asset-0000000000000001` 等のみ）・チャット本文・検索語生値は report に書かない（長さ・件数・真理値で記録）。`gameDirSlot` は GameDir 葉名のみ。候補 `label` は末尾3セグメントに切り詰めて転記。

### 1.1 候補・実ロード監査（`moduleAudit`）

- 環境変数 **`FUGU_BOT_CANDIDATE_MANIFEST`** の JSON（schema §相当: `entries[{pathHash, sha256, kind, label}]`）を読む。読めない/未設定なら `candidateSource:"fallback"`・`moduleAudit.passed:false`（診断のみ・G4 不合格）。
- ハッシュ規約（タスク指定どおり）: ファイル=バイト列 SHA-256 hex小文字。ディレクトリ=再帰全通常ファイルを相対パス `/` 区切り ordinal 昇順にソートし `relPath+"\n"+fileSha256+"\n"` を UTF-8 連結した SHA-256。`pathHash` = `Path.toAbsolutePath().normalize().toString().replace('\\','/').toLowerCase(Locale.ROOT)` の SHA-256。
- モジュール→代表クラス対応表（実在をコード側で確認済み）:

| モジュール | 取得方法 | 代表クラス |
|---|---|---|
| `fugu-companion` | FabricLoader mod origin `fugu-companion` | `dev.fugu.companion.fabric.client.FuguCompanionClient` |
| `fugu-client-bot` | FabricLoader mod origin `fugu-client-bot` | `dev.fugu.companion.bot.FuguClientBotMod` |
| `fugu-companion-client` | CodeSource（`Class.forName(name,false,loader)`） | `dev.fugu.companion.client.voice.VoiceMessageScreenModel` |
| `fugu-companion-bridge` | CodeSource | `dev.fugu.companion.protocol.StateS2C` |
| `fugu-contracts` | CodeSource | `dev.fugu.contracts.codec.Sha256` |
| `fugu-core-api` | CodeSource | `dev.fugu.api.tab.TabState` |
| `fugu-map-core` | CodeSource | `dev.fugu.map.core.protocol.MapStateCodec` |
| `fugu-jukebox-core` | CodeSource | `dev.fugu.jukebox.core.protocol.JukeboxProtocol` |
| `fugu-life-core` | CodeSource | `dev.fugu.life.core.LifeXpCurve` |
| `fugu-tv-core` | CodeSource | `dev.fugu.tv.core.protocol.TvProtocolCodec` |

- 判定: actual origin が1つ以上あり、全 actual の `pathHash` が候補に存在し `sha256` が一致すれば `match`。不一致・候補に無い actual は `mismatch`。未ロードは `not_loaded`（`fugu-companion`/`fugu-client-bot`/`fugu-companion-client` は一致必須のため未ロードでも不合格。label にモジュール名を含む候補エントリがある場合も不合格、それ以外は理由付き許容）。nested jar の場合は外側 jar パスで照合される。

### 1.2 フェーズ構成（`Phase` enum の実行順）

`WAIT_JOIN`（参加・config・モジュール監査）→ `PROD_GATE`（本番ゲート探査→fake 設置）→ `DIM_OPEN` → `DIM_TOUR`（6寸法）→ `FOCUS_TESTS` → `V_CANCEL_START` → `V_PREVIEW` → `V_PLAY` → `V_DISCARD_CANCEL` → `V_DISCARD` → `V_REOPEN2` → `V_SEND_UNKNOWN` → `V_RECHECK_UNKNOWN` → `V_HOLD_CLOSE` → `V_HELD_SESSION` → `V_HELD_DISCARD` → `V_SENT_RETURN` → `V_NOTSENT_RECHECK` → `V_SEND_FAILED` → `V_WATCHDOG` → `V_ENC_DEADLINE` → `V_EMPTY_ENCODE` → `V_SHRINK` → `V_TERMINATE` → `EMOJI_SETUP` → `EMOJI_TRACK` → `EMOJI_COMPLETE` → `EMOJI_VANILLA` → `EMOJI_BUTTONS` → `EMOJI_NOFIT_CLOSE` → `EMOJI_SCROLL` → `EMOJI_DONE` → `HUD_CYCLE`（8本サイクル）→ `HUD_LONGOPEN`（25秒）→ `HUD_EXTRAS` → `FINISH`。

## 2. 600秒ステップ予算表（見積もり）

PS Timeout 600 秒に対し bot hard timeout 540 秒。見積もりは実測ではない（G4 で実測し、本表を更新すること）。

| # | ステップ | 見積り | 内訳・根拠 |
|---|---|---|---|
| 1 | 参加・config・モジュール監査 | 15s | 参加待ち＋候補読取＋全originハッシュ（jar中心なら数秒、devディレクトリは最大20s程度） |
| 2 | 本番ゲート探査・fake設置 | 2s | 同期呼び出しのみ |
| 3 | 寸法巡回6件 | 36s | 1件あたり約6s（settle最大60tick再適用＋クリック往復） |
| 4 | フォーカス/キー（IDLE） | 5s | Tab/Shift+Tab/矢印/Enter 実操作 |
| 5 | STARTING取消＋遅延callback | 5s | fake保持→Esc→解放 |
| 6 | 録音→ENCODING→PREVIEW＋試聴3態 | 10s | fake encode保持/解放、自然終了 |
| 7 | 破棄確認（取消・確定・復元トークン1回性） | 8s | 画面遷移数回 |
| 8 | 送信→確認窓5秒超過（fake Clock＋6s） | 6s | 実時間はtick数秒（fake時計で前進） |
| 9 | 再確認UNKNOWN・保留確認取消・保留クローズ | 8s | |
| 10 | 保留1件下の新規セッション（録音/試聴可・送信不可） | 8s | |
| 11 | 保留NOT_SENT→明示破棄 | 5s | HELD_NOTICE行クリック2回 |
| 12 | fake SENT→SENT_RETURN | 8s | 履歴行1行確認含む |
| 13 | fake再確認NOT_SENT→PREVIEW | 8s | |
| 14 | SEND_FAILED 3経路（直接/anchor失敗/publish後例外） | 12s | |
| 15 | upload watchdog（fake Clock＋47s） | 6s | 実時間は数tick |
| 16 | ENCODING期限（fake Clock＋6s）＋空録音/失敗 | 12s | |
| 17 | 録音中縮小→PREVIEW＋ホイール/PageUp/PageDown/ensureVisible＋復帰 | 10s | 窓リサイズ2回 |
| 18 | FORCED終端＋カウンタ精算＋clearTestPorts | 3s | |
| 19 | 絵文字前提（640×360復帰・カタログ待ち） | 25s | カタログ未着なら最大約25s待ち（45poll×約0.55s。失敗記録して継続） |
| 20 | 絵文字追従/オートコンプリート/バニラ/ボタン4ケース/Escape×NO_FIT/no-fit閉鎖/スクロール所有権 | 45s | 入口イベント＋スクショ数枚。バニラ可視化pollは最大約20s/箇所（36poll×約0.55s、2箇所） |
| 21 | HUD 8本サイクル（可視→抑止→復帰×8） | 80s | 1本約10s（probe待ち＋スクショ3枚）。必須7本＋slot_odds。活性化/probe待ち上限は各100poll約15s |
| 22 | 長時間開画面25秒保持 | 30s | 保持25s＋注入・判定2s×数回 |
| 23 | F1代替・CombatStudio分岐・残8本記録・FINISH（窓復元） | 8s | |
| | **合計（目安）** | **約330s** | 最悪経路（監査20s・カタログ待ち上限25s・バニラpoll上限2×20s・settle最大）でも約400s。540sハードタイムアウト内に収まる見込み |

スクショ総数見込み: 約35枚（音声5［voice-idle×2・voice-preview・voice-send-unknown・voice-preview-319x240］・絵文字5・HUD 8本×3＋長時間1）。

## 3. 検証項目対応表

### A. 寸法・座標・入力（音声専用画面）— `DIM_TOUR` / `FOCUS_TESTS` / `V_SHRINK`

| 検証項目 | 実装（フェーズ） | 判定材料 |
|---|---|---|
| 319×240・320×239 は guiScale1 実測で録音開始拒否 | DIM_TOUR case2→4 | `window.setWindowed`＋`Screen.resize` 実測。要求論理/実測論理（`getGuiScaledWidth/Height`）/物理/guiScale を `dimensions[]` に記録し要求≠実測は FAIL。中心クリック後も IDLE 維持 |
| 320×240 は実効操作面成立時（L1初期レイアウト）のみ開始可 | DIM_TOUR（startMustWork） | layout の START_RECORDING が visible/enabled/hittable であること＋クリックで STARTING/RECORDING |
| 321×241 可 | 同上 | 同上 |
| 542×360・640×360（guiScale2） | DIM_TOUR | 実測寸法＋enabled観測（640×360はスクショ `voice-idle-640x360-2.png`） |
| 描画矩形＝ヒット矩形＝フォーカス矩形 | DIM_TOUR（クリック前capture→クリック後hit照合）、FOCUS_TESTS（render/focus）、V_SEND_UNKNOWN（SEND hit照合） | `lastRenderRectForTest` / `lastHitRectForTest` / `lastFocusRectForTest`（実測フック）。状態遷移で要素が消えるため「capture→hit」の順で照合 |
| 中心クリックで期待操作／外側クリック不発 | 各所 | `mouseClicked` 実呼び出し。外側 (1,1) で状態・送信回数が不変 |
| Tab/Shift+Tab/矢印フォーカス移動＋ensureVisible、Enter/Space実行、Esc/戻る | FOCUS_TESTS、V_SHRINK case36-37 | `focusedElementForTest()` 読取＋319×240 PREVIEW で Tab連打→可視矩形存在 |
| ホイール/PageUp/PageDown スクロール、可視外ヒット不可 | V_SHRINK case3/36/37 | `scrollOffsetForTest()` の増減＋外側クリック不発 |
| スクショ証跡 | `voice-idle-*.png`, `voice-preview*.png` | report.screenshots |

### B. 音声状態機械・fakeポート — `V_*` 各フェーズ

| 検証項目 | フェーズ | 判定材料 |
|---|---|---|
| チャット下書き（複数行・cursor・highlight）→声ボタン中心→IDLE（録音未開始） | DIM_OPEN / 各再オープン（`setDraft` は `MultilineChatAccessor.fugu$setValue`＋`fugu$onValueChange` で改行を保持。`insertText` は `\n` を除去するため使用しない） | `ChatVoiceUi.entrySnapshotForTest()` 系＋fake recorder `startCount` 不変。復元比較は改行込み実値（長さ21）で行う |
| STARTING遅延→取消→遅延callback無視 | V_CANCEL_START | fake保持callback解放後も IDLE |
| 録音→停止→ENCODING→PREVIEW | V_PREVIEW | `currentStateForTest()`、`previewOggBytesForTest()` |
| 試聴→PREVIEW_PLAYING→停止/自然終了 | V_PLAY | fake playback `playing` フラグ＋状態 |
| 破棄確認（やめる/Esc/破棄する） | V_DISCARD_CANCEL / V_DISCARD | overlay＋状態＋チャット復帰＋下書き（value/cursor/highlight）復元 |
| publish確認窓5秒超過→SEND_UNKNOWN | V_SEND_UNKNOWN | fake Clock＋6s→`heldUnknownForTest()`/held保持 |
| fake再確認 UNKNOWN継続 | V_RECHECK_UNKNOWN | query=UNKNOWN で SEND_UNKNOWN維持。`SEND_RECHECKING` は fake query 内で `currentStateForTest()` を観測（`voice.sawSendRecheckingInsideQuery`） |
| HOLD_CONFIRM二段→保留クローズ→元チャット（下書き復元） | V_RECHECK_UNKNOWN / V_HOLD_CLOSE | overlay遷移＋`hasParkedHeldForTest()` |
| 保留1件下の新規録音・停止・プレビュー・試聴可／送信不可＋「未確定の保留が1件…」表示／上書きなし | V_HELD_SESSION | layout SEND無効＋HELD_NOTICE可視＋upload回数不変。文言自体は `VoiceMessageScreenModel.HELD_SEND_BLOCKED_NOTICE` 定数（単体テスト済み範囲） |
| 保留再確認（HELD_NOTICE行クリック）UNKNOWN維持 | V_HELD_SESSION case4-5 | held・preview両保持 |
| fake SENT（SENT_RETURN: 画面閉じ・下書き復元・履歴通知1行・held消去） | V_SENT_RETURN | `voice.sentReachableOnlyViaFakePort=true` を report 明記。**SENT/SENT_RETURN は fake ポート経由のみ到達** |
| fake再確認 NOT_SENT→PREVIEW | V_NOTSENT_RECHECK | held消去・heldUnknown=false |
| fake直接送信 NOT_SENT→SEND_FAILED（再送・破棄可） | V_SEND_FAILED case0-1 | upload IO error→SEND_FAILED、preview保持、heldなし |
| anchor捕捉失敗→held/pending/watchを作らずSEND_FAILED＋プレビュー保持 | V_SEND_FAILED case2-3 | fake `captureAnchor` 失敗→`publishInvokeCount` 不変 |
| publish呼出し後例外→INJECTION_UNKNOWN（SEND_UNKNOWN・再送なし） | V_SEND_FAILED case4-5 | fake `invokePublishCommand` 例外→held保持 |
| upload watchdog: fake Clock超過→`cancelUpload`＋遅延UPLOADED無視・publishされない | V_WATCHDOG | fake cancel回数増＋遅延callback後も invoke不変・SEND_FAILED |
| ENCODING 5秒期限、空録音、ENCODING/SENDINGのEsc拒否 | V_ENC_DEADLINE / V_EMPTY_ENCODE / V_SEND_UNKNOWN case1 | fake Clock前進＋状態＋画面維持 |
| 録音中リサイズ縮小→停止→PREVIEW（送信・破棄なし） | V_SHRINK | 319×240で PREVIEW維持・SEND無効→復帰で有効 |
| 復帰トークンの一度だけ | V_DISCARD case4-5 | 復帰後に別チャットを新規オープンし、入力が空であること（旧下書き・復帰後に打った値の再適用なし）＋`returnTokenPendingForTest()==false` |
| `terminateExternal(FORCED)` クリーンアップ | V_TERMINATE | 画面終端・preview/held消去・本番ポート復帰 |
| 本番ゲート0件: `MediaUploadClient`生成0・実publish0 | 全体＋V_TERMINATE精算 | `createdCountForTest()==0`。`publishAttemptsForTest()` は fake invoke でも加算される実装のため「実publish = publishAttempts − fakeInvokeCount == 0」で判定（下記 §5.1） |
| 本番query UNKNOWN固定の直接確認 | PROD_GATE | fake設置前に `isProductionSendPortForTest()==true` を確認し、`gateQueryResult(SENT/NOT_SENT, production=true)==UNKNOWN` を記録。report `voice.productionGate` に `productionPortSelected` / `modelGateUnknownForced` / `productionQueryDirectCallVerified:false` / 制約文を明示（直接query呼出は未検証と誤読させない。§5.2） |

### C. 絵文字・チャット配線 — `EMOJI_*`

入口イベント（`ChatEmojiUi.onChatEdited/onKeyPressed/onMouseClicked/onMouseScrolled`＋`lastResolutionForTest()`＋既存フック）経由でのみassertし、render単独観測にはしない。

| 検証項目 | フェーズ |
|---|---|
| 1行/複数行/最大行で inputTopY 追従・下端クランプ（`ChatOverlayAnchor` 照合） | EMOJI_TRACK |
| no-fit（低幅/低高相当）で全体無効＋フォーカス復元 | EMOJI_NOFIT_CLOSE（40行入力で availableHeight<120 を実測してから edited 入口） |
| 可視行切捨て（autocompleted rows の式照合） | EMOJI_COMPLETE case1 |
| バニラ候補（`/` 単一行入力で `CommandSuggestions.isVisible()`）有効時の Fugu 非描画・非消費（Up/Down含む） | EMOJI_VANILLA（`/` で可視化をpoll実測。複数行ガードは case25-26 の raw staging: 可視確立後に `fugu$setValue("/\nsecond296")`＋`syncLayout` で responder を呼ばず複数行化し、stale-visible＋`vanillaPriorityBlocksFuguKeys()==true` を確認してから実 `chat.keyPressed(DOWN/UP)` でカーソル不変を assert（ガードが無ければ動く位置）。staging である旨を `emoji.multilineVanillaStaging` に記録。成立しなければFAIL記録） |
| 不可視候補の Enter/Tab 非消費、autocomplete の Down/Up/Tab 消費、カーソル移動のみ再計算 | EMOJI_COMPLETE |
| ボタン toggle 4ケース（閉時 false→開くtrue／true→開かずfalse／NO_FIT→開かずfalse・検索語保持／開時 通常閉じtrue・検索語保持） | EMOJI_BUTTONS case1-6（検索語保持は `searchQuery` フィールド反射読取） |
| Escape×NO_FIT（通常閉じ・検索語/scroll保持・チャット維持）＋開時ボタン×NO_FIT例外 | EMOJI_BUTTONS case7-12（fit変化を入口間で作る staging。§5.3） |
| スクロール/クリック所有権（パネル内消費・パネル外通常閉じ） | EMOJI_SCROLL |
| 可視性取得不能相当（FRAME_ONLY/閉時非描画） | 実機では accessor が正常に動くため再現不能。`emoji.visibilityUnavailableFrameOnly` に「NOT_VERIFIED_IN_CLIENT（pure resolver単体テスト範囲）」と明記（§5.3） |

### D. HUDゲート・状態分離 — `HUD_CYCLE` / `HUD_LONGOPEN` / `HUD_EXTRAS`

| HUD ID | 必須 | 活性化手段（合成のみ） | 状態読取 |
|---|---|---|---|
| `money_hud` | 必須 | `NoticeS2C(balance_abs)`→`CompanionHudState.onNoticeBytes`（残高あり） | `hasMoneyAmount()` |
| `combat_hud` | 必須 | `CombatHudState.onState(CombatStateSnapshot(COMBAT, 4スロット))` | `snapshot()`/`isCombatMode()`/`remainingCdMs(0)` |
| `map_nav_hud` | 必須 | `MapClientState.applyStateFrame(NAV_STATE)`（自プレイヤー+30m） | `navigation().isPresent()` |
| `minimap_hud` | 必須 | `MapClientSettings.setMinimapVisible(true)` | `minimapVisible()` |
| `raid_hud` | 必須 | `RaidHudProtocolCodec.encodeS2C(active snapshot)`→`RaidHudState.onPayloadBytes`（最後に実行し、終了時reset） | `snapshot().active()` |
| `pet_status_hud` | 必須 | `PetProtocolCodec.encodeHudS2C(1件)`→`PetClientState.onHudBytes`＋表示ON | `shouldRenderHud()`/entries件数 |
| `onboarding_mini_hud` | 必須 | `OnboardingClientState.applySnapshot(snap)`＋`OnboardingClientController.get().onSnapshot(OnboardingSnapshotBridge.from(snap))`（overlay は fabric 側 controller を読む。raid前に実施し、controller はリセットしない） | `isMiniHudVisible()` |
| `slot_odds_hud` | 努力（実施・非必須INFO。pass条件外） | `NoticeS2C(slot_odds)` | `slotOddsLines()` |
| 残り7本 | N/A理由付き | 注入せず（§5.4） | 最終プローブ件数を `hud.probesFinal` に記録 |

- 各必須HUD: 「可視スクショ→Screen開放中に非表示スクショ→閉鎖後復帰スクショ」＋状態読取＋プローブ（allowed/blocked差分）を `hud.required7[]` に記録。プローブは補助であり描画証明にしない（report注記済み）。`externalEditorSuppressed` を持つ4本（Minimap/MapNav/Raid/PetStatus）は `setExternalEditorSuppressed(true)` での blocked 増加も確認。
- **blocked観測のScreen（PD14-01）**: `net.minecraft.client.gui.screens.inventory.InventoryScreen(client.player)` を使用する。javap（`minecraft-clientonly-deobf-26.2.jar`）で確認: `Screen.isInGameUi()` 既定 false、`AbstractContainerScreen.isInGameUi()` は true を返す（`InventoryScreen` はそのサブクラス）。`Hud.extractRenderState` は `screen==null || screen.isInGameUi()` のときだけ要素を呼ぶため、ChatScreen表示中は要素自体が呼ばれず blocked は到達不能（通常の非表示・非hidden時はChatScreen以外では通常呼ばれる点に注意）。開く前は `screen==null` で可視＋allowed差分、開いて8tick以上待ってblocked差分＋撮影、閉じて `screen==null` へ戻して復帰＋allowed差分、の順。長時間25秒保持・CombatStudio分岐でも同じ画面を使う。blockedスクショにはインベントリ画面自体が写る（HUD欠落の確認はその差分で行う）。
- F1（PD15-02で是正）: `Hud.extractRenderState` は hidden かつ `screen==null` のとき即returnしゲートへ到達しないため、blocked は **hidden状態のまま InventoryScreen を開いて**観測する複合抑止（`hud.f1.blockedAttribution="hidden+InventoryScreen"`）。その後画面を閉じtoggleを戻して `hud.isHidden()==false` を確認し、`screen==null` でallowed増分を確認。`client.gui.hud.toggle()`（内部toggle）であり **`hud.f1.realKeyVerified=false`** と明記（実キー未検証。§5.5）。
- CombatStudio: `FuguHudGate.studioAllowLiveHud(client)` が Screen 中も true であること（`!hud.isHidden()` のみ）を直接読取＋記録。編集画面プレビューは対象外として記録。
- 長時間（25秒）開画面: Moneyジャックポット増減（20秒行）を被抑止中に注入→復帰後に再発火なし（`deltaLines`空）／Combat CD遷移を被抑止中に発生→復帰後 `remainingCdMs==0`（ready音そのものは公開フックが無く対象外。§5.6）／MapNav到着を被抑止中に発生→復帰後 toast なし（`MapClientState.toastMessage()`空）。結果は `hud.longOpen25s`。

### E. 環境設定記録

`config`（guiScale・論理/物理寸法・resourcePacks（名称のみ・パス含むトークンは除外）・renderDistance 等は GameDir `options.txt` から読取）＋Companion版（FabricLoader）。properties一覧/ハッシュは PS 側（summary）。

## 4. L6への証跡仕様

L6 は次を保存・比較すること（本レーンは未実行のため仕様のみ）:

1. **保存物**: `report.json`、`screenshots/*.png`（report.screenshots の相対パス一覧が正）、`done.flag`。PS 側 `summary.json` と runId で突合。生ログは保存するが検証記録に貼らない。
2. **Visual QA 対応**（各スクショで目視確認する点）:
   - `voice-idle-320x240-1.png`: クリック前に撮影したIDLE画面。320×240でもタイトル・状態・開始ボタンが画面内に収まること。
   - `voice-idle-640x360-2.png` / `voice-preview.png`: 最小構成（状態表示と操作ボタンのみ、2ペイン装飾なし）、石調トーン。
   - `voice-send-unknown.png`: 「送信結果を確認できません（未送信の可能性）」と再確認/保留ボタン。
   - `voice-preview-319x240.png`: 小寸法通知＋送信無効表示。
   - `emoji-picker-open.png`（open適用後settleして撮影。検索語は開始時にカタログから動的選択され `picker_query_matches_catalog` で一致を検証済みのため実候補が表示される）/ `emoji-autocomplete.png`（VALID候補表示中・消費前に撮影）/ `emoji-frame-only.png`（抑止適用後settleして撮影。検索語 `"smile296"` は枠内の文字列表示確認用で一致なしが意図）/ `emoji-nofit-closed.png`（閉鎖適用後settleして撮影）/ `emoji-picker-scroll.png`（スクロール入口適用後2tick settleして撮影・case25）: パネル描画・候補行・枠のみ表示（候補なし）・no-fit時無描画・スクロール所有権。
   - `hud-<id>-visible/blocked/restored.png`: 可視→非表示→復帰の差分（各HUDの定位置。blocked は InventoryScreen 表示中であり、HUDが消えていること自体を確認する）。
   - `hud-longopen-restored.png`: 復帰直後に旧増減行・到着toast・ready発火痕跡がないこと。
3. **2 Run比較**: `runId`・時刻・絶対パスを除く安定フィールド（HEAD・候補/実ロードSHA（moduleAudit）・guiScale・設定ハッシュ（PS）・dimensions実測・hud必須7 observed）で run1/run2 を比較し、不一致は FAIL。
4. **秘匿チェック**: report.json に絶対パス（`C:\Users\...`）、UUID形式文字列、実assetId、チャット本文が含まれないことを機械的にgrepして記録（本シナリオは合成IDと件数/真理値のみを書く設計）。
5. **未実施の明記**: F1実キー、可視性取得不能の実機再現、ready音の実音確認、非必須7本の実描画は未検証として検証記録に残すこと（§5）。

## 5. 既知制約・未確認点（不足フック含む）

1. **`publishAttemptsForTest()` の意味と確定タイミング（PA13-01）**: 実装（`ChatVoiceUi.publishAfterUpload`）は held書込み後にカウンタを加算してから `invokePublishCommand` を呼ぶため、**fake invoke でも加算される**。したがって「0であること」は送信前のみ（`publish_attempts_zero_before_sends`）に主張し、最終判定は「実publish = publishAttempts − fakeInvokeCount == 0」＋`MediaUploadClient`生成0で行う。あわせて `clearTestPortsForTest()` は `PUBLISH_ATTEMPTS` を 0 へリセットするため、確定値は V_TERMINATE で **clear 前にフィールドへ保存**し（`savedPublishAttempts/savedFakeInvokes/savedCreatedCount`）、FINISH・report は再計算せずその保存値で判定・記録する。早期失敗時（`failAndStop`）も clear 前に同値を保存してからクリアし、未保存の場合は report に `countersFinalized:false`＋`countersNote:notFinalized` を残す。L5B/G4 記録ではこの解釈を明記すること（タスク文面の「publishAttemptsも0」はfake送信を含む全フロー後には成立しない実装事実）。
2. **本番 `query` の直接呼出（PA13-03）**: production send port の実体は非公開（`ChatVoiceUi` private）のため、シナリオからは直接 `query()` できない。直接確認範囲は「fake設置前に production ポートが選択されていること」＋「モデルゲート `gateQueryResult(..., production=true)==UNKNOWN`」＋（既存単体テストの本番ゲート検証）。report `voice.productionGate` に `productionPortSelected` / `modelGateUnknownForced` / `productionQueryDirectCallVerified:false` / 制約文（"production query entry point is private; verified via production port selection + model gate + unit tests; no real upload/send executed"）を明示し、本番query直接検証済みと誤読させない。実送信を伴わない query のみの直接呼出は公開フック不足（本番ソースは編集せず列挙のみ）。
3. **絵文字の入口間fit変化 staging**: Escape×NO_FIT と開時ボタン×NO_FIT は「picker open 中に fit が悪化する」局面が必要だが、通常の編集・resize入口は close 補助を先に適用してしまう。本シナリオは responder を一時差替えして `setValue` の edited 入口だけを回避し（staging）、その後の実入口（`onKeyPressed`/`onMouseClicked`）で判定させる方式にした。fit変化の発生源が実ユーザー操作（OS側リサイズ等）で再現されるかは G4 で併せて目視確認すること。可視性取得不能（FRAME_ONLY）は accessor が生きている実機では再現手段が無い（単体テスト範囲として明記）。
4. **非必須HUD 7本は注入しない**: `life_hud`（FLH1状態）、`ashvald_boss_hud`（boss sample）、`market_news_toast`、`onboarding_toast`、`pet_petting_gauge`、`combat_studio`（内容なし）、`jukebox_now_playing` は、調査の結果ボットスコープで安全に注入できる公開手段を確認できなかったため N/A（理由付き）とした。`slot_odds_hud` のみ追加で実観測した（計8本）。10本目標には届かない見込みとして検証記録に明記すること（ただし overall pass は必須7本で判定する契約）。
5. **F1実キー未検証**: ボットから OS 実キーは送れないため `hud.toggle()`（既存ボットと同方式）で代替し `realKeyVerified=false` と明記。blocked は hidden＋InventoryScreen の複合抑止として観測する（`Hud.extractRenderState` は hidden かつ `screen==null` ではゲート到達前にreturnするため、Screen無しではblockedは増えない）。実キーでの最終確認はユーザー実機チェックリスト側。
6. **ready音の直接観測不可**: Combat ready 音・フラッシュを公開フックで読む手段がない（`peekCooldownTransition` は package-private）。長時間確認は CD残量・スクショ・状態読取による代替観測とし、音そのものは未検証と明記。
7. **48時間耐久類の長時間系は対象外**: 本シナリオは25秒保持のみ（600秒予算）。60秒watch満了後の手動再確認は fake query で代替（実時間60秒待ちはしない）。
8. **初期窓前提**: `DIM_OPEN` は起動時窓で声ボタンが見えることを前提とする（PS の通常オプション想定）。HostLowSpec（320×240）でもボタンは出る見込みだが、PS 側は通常オプション推奨。
9. **サーバー状態上書き**: Money/Combat/Onboarding 等はサーバーpushで合成状態が上書きされうるため、各HUDフェーズで注入を再適用し続ける。raid は onboarding を抑制するため順序は onboarding→raid（raidは最後、終了時reset）。
10. **MapNav到着のcancel送信**: 長時間フェーズの到着注入は `advanceArrival` 経由で検証スロットのサーバーへ cancel が送られる（ローカル検証内のみ。本番不可侵/audit対象ファイルは検証スロットのみに限定すること）。到着toast無しを判定材料とし、cancel送信回数の公開カウンタは無い。
11. **HUD同士の重なり（raid_hud×minimap_hud、map_nav_hud×更新通知）は既知残置**: G4スクショで確認された配置の重なりは B-297/B-298 の非ゴール領域であり、本シナリオ・本バッチでは変更しない。Visual QA の減点対象とせず、次バッチの課題として記録する。

## 6. 使用した既存フック一覧（参照のみ・編集なし）

- 音声: `ChatVoiceUi.installTestPortsForTest/clearTestPortsForTest/publishAttemptsForTest/resetPublishAttemptsForTest/isProductionSendPortForTest/isTestPortsInstalledForTest/currentStateForTest/signalsForTest/lastResolutionForTest/overlayForTest/hasHeldForTest/hasParkedHeldForTest/heldUnknownForTest/localNoticeForTest/previewOggBytesForTest/isPreviewForTest/terminateExternal/lastLayoutForTest`（委譲）、`VoiceMessageScreen.lastLayoutForTest/lastRenderRectForTest/lastHitRectForTest/lastFocusRectForTest/focusedElementForTest/scrollOffsetForTest`、ポート型 `VoiceMessagePorts.*`、`VoiceMessageScreenModel.*`（State/Overlay/QueryResult/SendOutcome/gate系）、`VoiceMessageScreenLayout.*`（Element/Rect/Result）。
- 絵文字: `ChatEmojiUi.onChatEdited/onKeyPressed/onMouseClicked/onMouseScrolled/lastResolutionForTest/isPickerOpenForTest/setPickerOpenForTest/setChatInputForTest/setSearchQueryForTest/autocompleteMatchCountForTest/vanillaPriorityBlocksFuguKeys`、`EmojiResolution`（pure resolver・判定メソッド）、`EmojiPickerLayout.chatEmojiButtonRect/autocompleteLayoutAnchored`、`ChatOverlayAnchor.anchorBottom`、`ChatMultilineText.visibleRows/widgetY/lineCount`、`ChatScreenAccessor.fugu$commandSuggestions`、`DiscordEmojiClientState.catalog/searchUsable` 系。
- HUD: `FuguHudGate.setProbeEnabledForTest/resetProbesForTest/snapshotProbesForTest/allowedCountForTest/blockedCountForTest/studioAllowLiveHud`、`CompanionHudState.onStateBytes/onNoticeBytes/hasMoneyAmount/deltaLines/slotOddsLines/setMoneyEnabled`、`CombatHudState.onState/snapshot/isCombatMode/remainingCdMs`、`MapClientState.applyStateFrame/navigation/toastMessage`、`MapClientSettings.setMinimapVisible/minimapVisible`、`OnboardingClientState.applySnapshot/isMiniHudVisible`、`PetClientState.onHudBytes/shouldRenderHud`、`RaidHudState.onPayloadBytes/snapshot/reset`、`MinimapHudOverlay/MapNavHudOverlay/PetStatusHudOverlay/RaidHudOverlay.setExternalEditorSuppressed`、`MediaUploadClient.createdCountForTest/resetCreatedCountForTest`、プロトコル `StateS2C/NoticeS2C/MapStateCodec/RaidHudProtocolCodec/PetProtocolCodec.encodeHudS2C`。
- 基盤: `Window.setWindowed/setGuiScale/getGuiScaledWidth/getGuiScaledHeight/getScreenWidth/getScreenHeight`、`Screen.resize`、`Screenshot.takeScreenshot`、`FabricLoader.getModContainer(...).getOrigin().getPaths()`、Gson。

## 7. L5B への引き継ぎ（登録・PS側の期待値）

- `FuguClientBotMod` への分岐追加（L5B担当）: シナリオ名 `ui-overlap-wave1` → `new UiOverlapWave1BotScenario(scenario, outDir, host, port, user)`、`END_CLIENT_TICK`→`onEndTick`、`DISCONNECT`→`onDisconnect`。
- PS 側: Timeout 600秒、環境変数 `FUGU_BOT_RUN_ID` と `FUGU_BOT_CANDIDATE_MANIFEST`（起動前に独立固定した候補マニフェスト）を bot JVM へ継承。`summary.json` は PS 単一所有（bot は書かない）。report の `runId` と summary の runId が一致すること、2 Run で同一候補JAR/同一HEAD/設定であることを照合すること。
- 本シナリオは検証スロット（slot-2/slot-3）専用で、実マイク・実Gateway・`/media voice`実送信・Discord/API・本番接続は行わない（fakeポートのみ。`MediaUploadClient`生成0を report で証明する）。

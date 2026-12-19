# B-288: チャット入力の複数行化（Shift+Enter改行）とクリップボード画像貼り付け（Ctrl+V統合・Uキー廃止）

- **状態**: **`CLOSED PASS`（2026-12-19・`main` merge `156351f9`・作業ブランチ `feat/b288-chat-input-enhancements`）**。ユーザー確定仕様（Shift+Enter 改行→Enter 1 通送信・行数制限なし画面内拡張・Ctrl+V 画像統合・U キー廃止）を実装し、単体 86 suites / 610 tests PASS・`compileClientBotJava` PASS・独立パトロール 4 観点（A/C 初回 P1→修正→再 PASS、B/D PASS）最終 P0=0/P1=0・実クライアント `chat-input-ui -RequireCompanion` 2 回連続 PASS・独立 Visual QA PASS（P0=0/P1=0/P2=0/P3=2）・main 統合・docs 更新まで完了。詳細は [検証記録](../audits/2026-12-19-B-288-verification.md) / [パトロール総括](../audits/2026-12-19-B-288-patrol-summary.md) / [Visual QA](../audits/2026-12-19-B-288-visual-qa.md) / [証跡](../audits/2026-12-19-B-288-evidence/) を参照。本番・`pins.json`・秘密・実データ・人 OP 名・他レーン計画書は未接触。
- **作成日**: 2026-12-19
- **対象モジュール**: `fugu-companion-fabric`（クライアントチャット入力・Mixin・クライアントBotシナリオ・単体テスト）、`docs`（計画・監査記録）
- **対象外**: Paperプラグイン／サーバー側プロトコル、`fugu-companion-client` の既存クリップボード読取クラス（読取り・利用のみ）、他レーン計画書、本番配備、`distribution/client-installer/pins.json`
- **保護（厳守）**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、本番 Gateway/playit/DB、`secrets/`・`*.secret`・`ai-worker/`、人 OP 名 5 名、実プレイヤーデータ、他レーンの計画書。検証ボットは `fugubot1`〜`fugubot3` のみ。
- **レーン**: `feat/b288-chat-input-enhancements` / `wt-b288-chat-input-enhancements`（B-288 登録、modules=`fugu-companion-fabric,docs`）。並列レーン（B-234b / B-260b / B-277 / B-279 fix / B-287）と `fugu-companion-fabric` が重複するため、編集は本バッチのチャット入力関連ファイルと新規ファイルに限定し、統合は `merge` リースで順次行う。

---

## 1. ユーザー確定仕様（2026-12-19 質問ツール回答）

| 項目 | 確定内容 |
|---|---|
| Shift+Enter 改行・送信 | **複数行入力→Enter で 1 通送信（推奨案を採用）**。Shift+Enter は入力欄内のカーソル位置（選択範囲があれば置換）に改行 `\n` を挿入し、通常の Enter は従来どおり 1 通として送信する。送信時はバニラ `ChatScreen.normalizeChatMessage` の仕様どおり改行・連続空白は半角スペース 1 個へ正規化される（`/ai` 質問や `/` コマンドも同様に 1 行へ正規化）。 |
| 複数行入力欄の表示上限 | **制限なし（画面に収まる範囲で拡張）**。入力欄が上方向へ行数分だけ拡張し、画面上端の余白（4px）まで表示できる。それを超える行数はカーソル行が見えるよう入力欄内を縦スクロール表示（任意の固定行数上限は設けない）。バニラの 256 文字上限は維持。行内が入力幅を超える場合はカーソル位置が見えるよう横スクロール（バニラ同等）。 |
| Ctrl+V 画像貼り付け | **U キーは無効化してこれに統合**。チャット画面のメイン入力欄フォーカス中に Ctrl+V（`KeyEvent.isPaste()`）されたとき、クリップボードに画像があれば既存 U キーと同じ一括アップロード処理（クリップボード画像読取→PNG圧縮→MediaGateway アップロード→`autoComplete`/`autoDiscord` 設定に従い `/media complete`・`/media discord`）を実行し、入力欄のテキストは変更しない（通常の貼り付けは行わない）。画像が無ければ（テキスト等）通常のテキスト貼り付けへフォールバックする。絵文字ピッカーの検索欄フォーカス中・他画面では横取りしない。J キーのファイル選択は従来どおり維持。 |
| U キーの扱い | 画像アップロードキーバインド（既定 U・`key.fugu-companion.upload`）の登録・消費ループ・翻訳キー・旧 `onUploadKey` のクリップボード MediaSession テキストキャッシュを撤去する。キー設定画面（Controls）からも U アップロード項目が消える。 |
| 検証範囲 | **単体＋実クライアント OpenGL＋Visual QA まで実施（ユーザー承認済み）**。新規 clientBot シナリオで実クライアント 2 回連続＋スクリーンショット＋独立 Visual QA を実施し、予約キュー経由で終了後に検証枠を原状復元する。 |

---

## 2. 現状の実装（調査結果）

- チャット画面は `fugu-companion-fabric/src/client/java/.../mixin/ChatScreenMixin.java` が `ChatScreen` を Mixin し、`init` / `removed` / `onEdited` / `keyPressed` / `mouseScrolled` / `mouseClicked` / `extractRenderState` / `handleComponentClicked` で `ChatEmojiUi`・`ChatVoiceUi`・`InlineThumbs` を呼び出す。
- バニラ `ChatScreen`（Minecraft 26.2 deobf）:
  - `init()` で `input = new ChatScreen$1(...)`（`EditBox` サブクラス）を作成し、位置 `(4, height-12, width-4, height=12)`、`setMaxLength(256)`、`setBordered(false)`、`setResponder(this::onEdited)`、`addFormatter(this::formatChat)`、`setCanLoseFocus(false)`、`addRenderableWidget(input)` を行う。`CommandSuggestions` は同じ `input` 参照を保持。
  - `keyPressed` は `commandSuggestions.keyPressed` → `isDraft` 処理 → `Screen.keyPressed`（フォーカス中 `EditBox` へ委譲）→ `isConfirmation()`（Enter / テンキー Enter）で `handleChatInput(input.getValue(), true)` → `closeOnSubmit` なら画面を閉じる／でなければ `input.setValue("")`。
  - `normalizeChatMessage(String)` は `String.trim` → `StringUtils.normalizeSpace` → `StringUtil.trimChatMessage`。改行は空白 1 個へ正規化される。
  - `extractRenderState` は背景 `fill(2, height-14, width-2, height-2, options.getBackgroundColor(Integer.MIN_VALUE))` → チャット履歴 → `Screen.extractRenderState`（ウィジェット描画）→ `CommandSuggestions.extractRenderState`。
  - `InputWithModifiers` に `hasShiftDown()` / `hasControlDown()` / `isConfirmation()` / `isPaste()` がある。`isConfirmation()` は Enter キー判定のみで Shift を区別しないため、`ChatEmojiUi.onKeyPressed` のオートコンプリート確定より先に Shift+Enter を処理する必要がある。
  - `EditBox` は単一行前提（`value`/`cursorPos`/`highlightPos`/`displayPos`/`textX`/`textY`/`focusedTime` 等は private、`getValue()`・`getCursorPosition()`・`setCursorPosition(int)`・`setHighlightPos(int)`・`insertText(String)`・`setValue(String)`・`setY(int)`・`setHeight(int)` 等は public）。`insertText` は `StringUtil.filterText` を通すため改行を保持しない可能性がある → 改行挿入は専用処理で行う。
- 画像アップロード: `FuguCompanionClient` が `ClipboardImageReader.readPng()` → `oneShotUpload` → `uploadNow` で `MediaGatewaySetting.uploadOrder` の候補へ `MediaUploadClient.issueToken`（`/v1/token`）・`uploadBytes`（`/v1/upload`）→ `UPLOAD_OK assetId=...` 表示 → `autoComplete` なら `/media complete <id>`、`autoDiscord` なら `/media discord <id>` を送信。`ensureConfig` は JOIN 時と旧 U/J 押下時に `config/fugu-companion/media.properties` を読込む。`BUSY` で多重アップロードを抑止。J キーのファイル選択（`ImagePickScreen`）は別経路。
- キーバインド: `FuguCompanionClient` が `key.fugu-companion.upload`（既定 `U`、`DEFAULT_UPLOAD_KEY`）を登録。`KeybindNoConflictTest` / `JukeboxKeybindDefaultsTest` / lang `en_us.json`・`ja_jp.json` に参照あり。
- 既存テスト・シナリオ: `ChatAdjacent` 系単体テストは `src/test/java/.../client/` に存在。clientBot は `ChatButtonsUiBotScenario`・`ChatVoiceUiBotScenario`・`ChatAiUiBotScenario` が `ChatScreen` を開き、`Screenshot` で保存→`report.json`/`summary.json` を出力する流儀。`FuguClientBotMod` のシナリオ名分岐で登録する。

---

## 3. 実装設計

### 3.1 複数行入力（Shift+Enter）

- **純ロジック分離**: `ChatMultilineText`（Minecraft 型を参照しない新規クラス、`fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/`）を追加し、単体テスト可能にする。
  - 行分割（末尾改行で空行を保持）、行数・カーソル行/列・行頭オフセット計算。
  - 選択範囲（cursor と highlight の min/max）を考慮した改行挿入・文字挿入（最大長 256、サロゲートペア境界を壊さない）。
  - 上下カーソル移動（列を保持し、対象行が短ければ行末へクランプ）。
  - 可視行数・表示開始行（カーソル行が見える縦スクロール窓）・パネル高さ/上端 Y の計算（画面高さ・上端余白 4px・行高 9〜10px）。固定行数上限なし、可視行数は画面に収まる最大数。
  - 送信プレビュー用の正規化（バニラ `normalizeSpace` 相当の空白圧縮）は送信自体はバニラに委譲し、テスト用の参考関数のみ。
- **`EditBoxMixin` + `MultilineChatAccessor`（新規 Mixin）**:
  - Mixin targets `EditBox`; フラグは ChatScreen のメイン入力欄のみ `true`（他画面の EditBox は従来どおり単一行）。`fugu-companion.client.mixins.json` に登録。
  - `multiline` 有効時、`extractWidgetRenderState` を HEAD でキャンセルし、カスタム描画: 可視行を下端（ベース入力行）から上方向へ描画、各行走査でカーソル位置を算出、選択範囲のハイライト、点滅カーソル、長い行はカーソルが見えるよう行内横スクロール、入力欄が空のときは従来ヒント表示相当（または空描画）。
  - `onClick` / `onDrag` を HEAD で処理し、マウス座標→可視行→行内文字位置へ変換して `setCursorPosition` / `setHighlightPos` を更新（ダブルクリック単語選択は単一行編集と同等を維持）。
  - 既存の `EditBox` 標準キー操作（左右・Home/End・Backspace/Delete・文字入力・コピー/ペースト/カット）はそのまま利用。改行文字を含む文字列でも `cursorPos`/`highlightPos` は文字インデックスとして一貫させ、改行をまたぐ左右移動・削除が自然に動くようにする。
- **`ChatInputEnhancements`（新規ヘルパー）+ `ChatScreenMixin` 配線**:
  - `ChatScreen.init` 後にメイン入力欄へ multiline を有効化し、入力欄の X/幅は既存 `ChatEmojiUi.onChatInit` が設定した値を維持（`input.getWidth()` を利用）。`input.setY(...)` / `input.setHeight(...)` を可視行数に応じて更新し、パネル高さを拡張。
  - `ChatScreen.extractRenderState` の HEAD で拡張分を含む背景を `fill(2, panelTop-2, width-2, height-2, options.getBackgroundColor(Integer.MIN_VALUE))` で描画（1 行時はバニラと同領域）。`onEdited` で行数変化に追従し入力欄の位置・高さを再計算。
  - `ChatScreen.keyPressed`（既存 `fugu$emojiKeyPressed` の先頭）で:
    1. メイン入力欄フォーカス中かつ Shift+Enter（Enter / テンキー Enter + Shift、Ctrl/Alt なし）→ 改行挿入（選択範囲置換、256 文字上限遵守、`onEdited` 通知）してイベント消費。`ChatEmojiUi` より先に処理する。
    2. メイン入力欄フォーカス中かつ複数行の上下移動が可能な Up/Down（Shift 押下時は選択拡張）→ カーソル行移動を処理して消費（行が複数ない場合や端を超える場合は従来の履歴移動へフォールバック）。`ChatEmojiUi` のオートコンプリート候補選択と競合しないよう、ピッカー/検索欄フォーカス時は通常動作を維持。
  - `ChatEmojiUi.onKeyPressed` のオートコンプリート確定は `event.isConfirmation() && !event.hasShiftDown()` に限定し、Shift+Enter が絵文字確定に化けないよう整合（既存 Enter 確定・Tab は不変）。
  - 画面クローズ/再オープンで状態をリセット（入力値・履歴はバニラ管理のまま）。
- **既知のバニラ仕様**: 送信は `ChatScreen.handleChatInput` のままなので、改行は自動的に半角スペース 1 個へ正規化され 1 通送信される。`/ai` 質問・`/` コマンドも同じ（コマンドは 1 行化）。

### 3.2 Ctrl+V 画像貼り付け・U キー無効化

- `FuguCompanionClient`:
  - U キー関連を撤去: `DEFAULT_UPLOAD_KEY` 定数、`uploadKey` フィールド、KeyMapping 登録、毎 tick の `while (uploadKey.consumeClick())` ブロック、`onUploadKey` メソッド、ログ文言の `upload=U` 表記。`key.fugu-companion.upload` を `en_us.json` / `ja_jp.json` から削除。
  - 既存 `oneShotUpload(client, pngBytes)` と `tell` / `ensureConfig` / `BUSY` / `autoComplete` / `autoDiscord` を再利用するため、インスタンス参照を静的入口で扱う（例: `onInitializeClient` で `INSTANCE = this`、`public static boolean pasteClipboardImageFromChat(Minecraft client)`）。`SESSION`（MediaSessionParse キャッシュ）はアップロード後のフォールバックで継続利用し、旧 U のクリップボードテキストからの session キャッシュ分岐は撤去。
  - `pasteClipboardImageFromChat(Minecraft)` の契約:
    - `client.player == null` なら `false`。
    - `ClipboardImageReader.readPng()` が成功（画像あり）なら、`ensureConfig` 済み設定で `oneShotUpload(client, pngBytes)` を呼び `true`。`BUSY` 中の場合は既存の「アップロード中」通知のみで `true`（横取り継続）。
    - 画像がない（`NO_IMAGE` / `NO_CLIPBOARD` 等）なら何も通知せず `false` を返す（通常のテキスト貼り付けへフォールバック）。クリップボード読取例外も安全側に `false`（ログに内容は出さない）。
    - 画像サイズ・圧縮・形式検証は既存 `oneShotUpload` 経路の処理をそのまま利用（新規の上限値は設けない）。
- `ChatInputEnhancements`（Mail入力欄フォーカス中のみ）:
  - `event.isPaste()`（Ctrl+V、`InputWithModifiers.isPaste()`）を検出したら、`!ChatEmojiUi` 検索欄フォーカス等を確認のうえ `FuguCompanionClient.pasteClipboardImageFromChat(client)` を呼ぶ。`true` ならイベントを消費して終了（テキスト貼り付けしない）。`false` なら何もせず、バニラ `EditBox.keyPressed` のテキスト貼り付けへ通す。
  - 画像貼り付け後もチャット画面・入力欄の内容（下書き）は維持する。
  - 絵文字ピッカー検索欄フォーカス中（`ChatEmojiUi` が `searchBox` をフォーカスしている状態）は入力欄が非フォーカスなので横取りされず通常動作。他画面では `ChatScreenMixin` 自体が動かないため、U 廃止後は Ctrl+V で画像アップロードは起きない。
- J キー（ファイル選択）は変更しない。

### 3.3 変更ファイル（予定）

- 新規: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatMultilineText.java`
- 新規: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatInputEnhancements.java`（必要なら `ChatScreenMixin` 内に統合しても可。その場合も責務分離と単体テスト可能性を維持）
- 新規: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/EditBoxMixin.java`（＋ `MultilineChatAccessor` 相当のアクセサ）
- 変更: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/ChatScreenMixin.java`
- 変更: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatEmojiUi.java`（Shift+Enter をオートコンプリート確定にしない最小修正）
- 変更: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java`（U 撤去・画像ペースト静的入口）
- 変更: `fugu-companion-fabric/src/client/resources/fugu-companion.client.mixins.json`（EditBoxMixin 登録）
- 変更: `fugu-companion-fabric/src/client/resources/assets/fugu-companion/lang/ja_jp.json`・`en_us.json`（upload キー削除）
- 新規テスト: `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/client/ChatMultilineTextTest.java`
- 変更テスト: `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/map/KeybindNoConflictTest.java`（upload バインディング除去・U アップロード廃止の固定）／必要なら `JukeboxKeybindDefaultsTest.java` のキー一覧整合
- 新規 clientBot: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/ChatInputUiBotScenario.java`
- 変更: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java`（`chat-input-ui` 分岐追加）
- 変更: `distribution/scripts/real-client-test.ps1`（`chat-input-ui` のタイムアウト等必要最小限の追記のみ・既存行不変）
- 記録: `docs/batches/B-288-CHAT-INPUT-MULTILINE-AND-IMAGE-PASTE.md`、`docs/audits/2026-12-19-B-288-*`
- 必要に応じ `docs/player/17-qol.md` などに短い利用案内を追記（既存記述の U キー記載があれば更新）。

---

## 4. 検証計画

1. **単体テスト**:
   - `ChatMultilineTextTest`: 行分割（空行・末尾改行）、カーソル行/列、選択置換での改行挿入、256 文字上限・サロゲート境界、上下移動の列保持/クランプ、可視行窓・画面高さ拡張（固定上限なし・上端余白）、長い行の横スクロール計算 等。
   - `KeybindNoConflictTest`: upload バインディングを一覧から除去し既存キー衝突なしを維持。`FuguCompanionClient` ソース/フィールドに `DEFAULT_UPLOAD_KEY`・`uploadKey`・`key.fugu-companion.upload` が無いこと、lang に upload キーが無いことを固定。
   - 既存 `fugu-companion-fabric` テスト全実行（`chat-buttons-ui` 等の入力ボタン回帰を含む）、`:fugu-companion-fabric:compileClientBotJava` PASS。
2. **実クライアント OpenGL（新規 `chat-input-ui`・2 回連続 PASS）**:
   - シナリオ手順: (a) チャット画面を開き、1 行目入力→Shift+Enter 実キーイベントで改行→2 行目入力、入力欄が複数行表示され未送信であること・スクリーンショット `01-multiline-input.png`。(b) Up/Down でカーソル行移動できること。(c) 通常 Enter で 1 通送信され、チャット履歴に `一行目 二行目`（空白正規化）が表示されること・スクリーンショット `02-sent-single-line.png`。(d) テキストクリップボードを Ctrl+V すると従来どおりテキストが貼り付くこと。(e) 合成画像をクリップボードへコピーして Ctrl+V すると入力欄の下書きが変わらず、既存アップロード経路の `一括 upload` 通知が表示されること（元クリップボードは finally で復元）・スクリーンショット `03-image-paste.png`。
   - 実クライアントは `real-client-test.ps1 -Scenario chat-input-ui -RequireCompanion` を予約キュー経由で 2 回連続実行し、`reportPass=true`・`fuguErrors=0`・Companion ゲート検証・SHA 復元一致を確認。
3. **独立 Visual QA**: `gemini-4-neon-high`（画像入力）で 2 回分のスクリーンショットを目視し、複数行入力欄の見易さ・改行表示・送信後 1 行正規化・画像貼り付け時の表示を確認し P0=0/P1=0 を確認。
4. **独立パトロール**: 変更ファイル・関連設計節に限定し `ember-patrol`×3＋`subq-savant-1.4-free`×1 の 4 体（Mixin 入力処理・貼り付け/キー廃止・テスト/シナリオ・設定/ビルド/docs）→ P0/P1 修正 → 再パトロール全員 `P0=0/P1=0`。
5. **完了処理**: 検証記録・証跡保存、計画書 CLOSED 化、`merge` リース取得・`check-main-clean` 確認・main 統合、検証枠の原状復元・lease 解放・`lane-done`。

---

## 5. 完了条件

- [x] Shift+Enter で改行挿入・複数行表示（画面に収まる範囲で制限なし拡張＋カーソル行スクロール）、通常 Enter で 1 通送信（改行はバニラ正規化で空白 1 個）が実装され、既存のチャット履歴・コマンド候補・絵文字・音声・サムネイル機能を壊さない（コマンド/絵文字候補の矢印 cycling は複数行中は Up/Down 優先・端/単一行は従来経路、ポップアップ下端固定の重なりは既知制限として検証記録 §7 に明記）
- [x] Ctrl+V がチャット入力欄フォーカス中に画像クリップボードを既存アップロード経路へ統合し、テキストクリップボードでは通常貼り付けを維持する
- [x] U キーのアップロードキーバインド・翻訳キー・旧処理・関連テスト参照が撤去され、J キーのファイル選択は維持される（`docs/ops` の旧 U 表記も Ctrl+V へ更新）
- [x] 単体テスト（`fugu-companion-fabric` 全件・新規 `ChatMultilineTextTest` 24 件・更新 `KeybindNoConflictTest`）と `compileClientBotJava` PASS、結果を `docs/audits/2026-12-19-B-288-unit-test.log` に保存（86 suites / 610 tests / failures=0）
- [x] 実クライアント `chat-input-ui -RequireCompanion` 2 回連続 PASS（`reportPass=true`・16/16×2・`fuguErrors=0`・Companion ゲート・slot-3/slot-2 SHA 復元一致）、スクリーンショット 3 枚×2 証跡保存
- [x] 独立 Visual QA PASS（P0=0/P1=0/P2=0/P3=2）
- [x] 独立パトロール 4 体＋再パトロール全員 `P0=0/P1=0`（A/C 初回 P1=1 ずつ→修正→再確認 PASS、B/D PASS）
- [x] 検証記録・計画書 CLOSED 化・main 統合（`merge` リース経由・merge `156351f9`）・検証枠復元・lease 解放・`lane-done`（main 統合後 `compileClientBotJava` PASS。`:fugu-companion-fabric:test` は既存 main の `PetBackAccessoryGeometryTest` 初期化エラー 1 件のみ・B-288 変更外）
- [x] 本番・`pins.json`・秘密・実データ・人 OP 名・他レーン計画書 未接触

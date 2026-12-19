# B-281: マイク入力デバイスのゲーム内設定（サウンド設定 → マイク選択、既定: システム既定）

- **状態**: `CLOSED PASS`（2026-12-19。`main` 統合 `723f5923`・統合コミット `e7d18746`。詳細は [検証記録](../audits/2026-12-19-B-281-verification.md) / [Visual QA](../audits/2026-12-19-B-281-visual-qa.md)）
- **作成日**: 2026-12-19
- **関連**: [B-261-CHAT-VOICE-MESSAGES.md](./B-261-CHAT-VOICE-MESSAGES.md) / [B-276-CHAT-BUTTON-ICONS.md](./B-276-CHAT-BUTTON-ICONS.md) / [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)
- **対象モジュール**: `fugu-companion-fabric`（`client` 音声入力設定・サウンド設定画面・新規設定画面・`clientBot` 検証シナリオ・テスト）／`docs`
- **作業ブランチ / worktree**: `feat/b281-voice-mic-settings` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b281-voice-mic-settings`
- **保護境界**: 本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。ゲームサーバー側・KantaLab・他レーン（B-270/B-275/B-277/B-279 等）の変更を削除・上書きしない。

---

## 1. 要望とゴール

### ユーザー要望
> マイクはマイクラ内の設定で変えれるようにしよう
> デフォルトはシステム既定を

### ゴール
1. **Minecraft のサウンド設定（`SoundOptionsScreen`）** に「マイク入力」セクションを追加し、現在の選択（初期値: **システム既定**）を表示するボタンから**マイク入力デバイス選択画面**を開けるようにする。
2. 選択画面で「システム既定」＋OS/Java Sound が認識した**録音可能な入力デバイス**を一覧表示し、クリックで選択・即時保存する（選択中を明示、長い名前は切らずに収まる範囲で省略＋ツールチップ、多数時はスクロール）。
3. ボイスメッセージの録音（`VoiceRecorder`）は、選択されたデバイスで録音する。**未選択（既定）は従来どおりシステム既定マイク**（`AudioSystem.getTargetDataLine` → 対応ミキサー走査）。選択デバイスが未接続・利用不可のときは**システム既定へ自動フォールバック**（録音不能にしない）。
4. クライアントローカル設定として永続化（`config/fugu-companion/voice.properties`）。サーバー・他プレイヤーには送信しない。
5. 単体テスト・実クライアント OpenGL スクリーンショット証跡・Visual QA・独立パトロールを PASS にする。

### 非ゴール
- サーバー側・`/media` 仕様・録音時間/送信フロー・波形/プレビュー UI の変更。
- Jukebox 音量設定・FOV/操作設定・既存サウンド設定項目の変更。
- 実マイクからの音質改善・ノイズ抑制・ボイスチャット（B-261 の仕様どおりボイスメッセージのみ）。
- 本番・配布（`pins.json`/インストーラ）・KantaLab への反映。

---

## 2. 実装設計（`fugu-companion-fabric`）

### 2-1. 新規 `src/client/java/dev/fugu/companion/fabric/client/voice/VoiceInputSettings.java`
- 設定ファイル: `<gameDir>/config/fugu-companion/voice.properties`、キー `microphone`（値は空＝システム既定、それ以外はデバイスキー）。
- API:
  - `public static void ensureLoaded(Path gameDir)` — 未ロード時のみ作成/読込。失敗時は既定（システム既定）で継続し警告ログ。
  - `public static String selectedDevice()` — 常に非 null（未設定/空白は `""`）。
  - `public static void selectDevice(String key)` — trim（null は `""`）して即時保存。保存失敗は警告ログのみで継続。
  - `public static void resetForTest()` — テスト用にロード状態・選択・ファイルパスを初期化。
- 保存は `java.util.Properties`（UTF-8）で安全にエスケープ。読込は同じく Properties。壊れた/欠損ファイルでも例外を外に出さない。

### 2-2. 新規 `src/client/java/dev/fugu/companion/fabric/client/voice/VoiceInputDevices.java`
- `FORMAT = new AudioFormat(48_000.0f, 16, 1, true, false)`（`VoiceRecorder` と同一）。
- `public record Device(String key, String label)`（`SYSTEM_DEFAULT = new Device("", "")`、`key=""` はシステム既定）。
- `listInputDevices()`:
  - 先頭は必ず `SYSTEM_DEFAULT`。
  - テスト用オーバーライド（`setTestDeviceLabelsForTest(List<String>)` が非 null のとき）は既定＋`test:<label>` の合成デバイスを返す（**clientBot の UI 検証専用**。本番コードは呼ばない）。
  - 通常時は `AudioSystem.getMixerInfo()` を走査し、`AudioSystem.getMixer(info).isLineSupported(new TargetDataLine.Info(TargetDataLine.class, FORMAT))` が真の録音可能ミキサーのみを列挙。キーは `mixerKey(name, description)`（`name + " | " + description`、名前重複でも一意）。重複除外・表示名の重複回避・名前順ソート。列挙中の例外は握りつぶして既定のみ返す（ヘッドレス/音声なし環境でも安全）。
- 純粋ヘルパー（テスト可能）:
  - `mixerKey(String name, String description)`、`deviceNameFromKey(String key)`（`" | "` より前、空キーは空）
  - `resolveSelectedKey(String savedKey, List<Device> devices)` — 利用可能一覧に一致すればそのキー、未設定/不一致は `""`
  - `dedupeAndSort(List<Device> raw)` — 重複除外＋表示名重複へ ` (2)` 等の付与＋大文字小文字無視ソート（先頭はシステム既定）
  - `setTestDeviceLabelsForTest(List<String>)` / `clearTestDevicesForTest()`

### 2-3. `src/client/java/.../client/voice/VoiceRecorder.java`
- `openMicrophone()` の先頭で `VoiceInputSettings.selectedDevice()` を参照:
  - 非空なら `AudioSystem.getMixerInfo()` から `mixerKey(name, description)` 一致のミキサーを探し、`TargetDataLine.Info` 対応確認のうえ `getLine`/`open(format)`/`start()`。成功ならそのラインを返す。
  - 選択が空・見つからない・開けない場合は、**既存のシステム既定マイク取得**（`AudioSystem.getTargetDataLine(format)` → 全ミキサー走査）へフォールバック。録音不能にしない（警告ログのみ）。
- テストトーン（`VoiceTestTone.isEnabled()`）経路・録音停止/破棄/バッファ処理は不変。

### 2-4. 新規 `src/client/java/.../client/voice/VoiceInputSettingsScreen.java`（マイク選択画面）
- `Screen` サブクラス。`VoiceInputSettings`/`McG uiChrome`/`McUiPalette` の石調デザイン（非ネオン・ピクセル調・`MINECRAFT-UI-DESIGN-SYSTEM.md` 準拠）。
- 構成（GUI スケール 2 の 540×360 でも収まる可変レイアウト）:
  - `McGuiChrome.drawScreenBackdrop` 背景、中央に `McGuiChrome.drawTexturedContainerPanel` の石パネル（幅 ≦ 400、高さ ≦ 画面-16）、上部に `drawWoodHeaderBar` 等でタイトル「マイク入力」。
  - サブタイトル: 「ボイスメッセージの録音に使うマイクを選びます。デフォルトはシステム既定です。」
  - 一覧: 20px 行の石調ボタン。先頭「システム既定」＋検出デバイス。選択中は `●`＋強調背景/枠、未選択は `○`。名前は行幅に合わせて省略し、ホバー時にフル名をツールチップ表示（`setComponentTooltipForNextFrame`）。
  - デバイスがシステム既定のみのときは「ほかの入力デバイスは見つかりませんでした」を表示。
  - 行が表示枠を超える場合は `mouseScrolled` でスクロール（上限クランプ）。下部に「戻る」ボタン（`Button.builder`＋`addRenderableWidget` 等）とヒント「クリックで選択 / Esc で戻る」、選択時は短い保存フィードバック「選択を保存しました」。
  - クリックで `VoiceInputSettings.selectDevice(device.key())` を呼び即保存。画面は開いたまま選択表示を更新。
  - `onClose()`/Esc で `lastScreen`（サウンド設定）へ戻る。
- `public static Component selectedDeviceLabel()`:
  - 現在選択が `""` → 「システム既定」
  - 一致デバイスあり → その表示名
  - 保存値があるが現在利用不可 → `"%s（利用不可）"`（`deviceNameFromKey(saved)`）
- 行のヒット判定・スロット計算はパッケージ可視/`static` の純粋関数に寄せ、単体テスト可能にする（例: `rowIndexAt(...)`, `visibleRowCount(...)`, `clampedScroll(...)`）。

### 2-5. `src/client/java/.../client/mixin/SoundOptionsScreenMixin.java`
- 既存の Jukebox 音量注入（`options.fugu.jukebox.header`・`ownVolumeOption`/`othersVolumeOption`）は**不変**。
- 追加の `@Inject(method = "addOptions", at = @At("TAIL"))`（または既存メソッド末尾に追記）で:
  - `this.list.addHeader(Component.translatable("options.fugu.voice.header"))`
  - フル幅ボタン `this.list.addBig(Button.builder(Component.translatable("options.fugu-companion.microphone", VoiceInputSettingsScreen.selectedDeviceLabel()), b -> Minecraft.getInstance().setScreen(new VoiceInputSettingsScreen((Screen)(Object)this))).tooltip(Tooltip.create(Component.translatable("options.fugu-companion.microphone.tooltip"))).build())`
  - ラベル生成前に `Minecraft.getInstance().gameDirectory` で `VoiceInputSettings.ensureLoaded`。
- 画面を開くたびに保存値からラベルを生成（選択変更後に戻ると反映）。

### 2-6. `src/client/java/.../client/FuguCompanionClient.java`
- クライアント tick の既存設定ロード列（`FovClientSettings.ensureLoaded(gameDir)` 付近）に `VoiceInputSettings.ensureLoaded(gameDir)` を追加し、録音開始前に設定が必ずロード済みになるようにする。

### 2-7. 言語ファイル（`src/client/resources/assets/fugu-companion/lang/ja_jp.json` / `en_us.json`）
有効な JSON を維持しつつ追加:
- `options.fugu.voice.header`: マイク入力 / Microphone
- `options.fugu-companion.microphone`: マイク: %s / Microphone: %s
- `options.fugu-companion.microphone.tooltip`: ボイスメッセージの録音に使うマイクを選択 / Choose the microphone used for voice message recording
- `options.fugu-companion.microphone.system_default`: システム既定 / System Default
- `options.fugu-companion.microphone.unavailable`: %s（利用不可） / %s (unavailable)
- `screen.fugu-companion.voice_input.title`: マイク入力 / Microphone Input
- `screen.fugu-companion.voice_input.subtitle`: ボイスメッセージの録音に使うマイクを選びます。デフォルトはシステム既定です。 / Choose the microphone used for voice message recording. Default: System Default.
- `screen.fugu-companion.voice_input.back`: 戻る / Back
- `screen.fugu-companion.voice_input.none`: ほかの入力デバイスは見つかりませんでした / No other input devices found
- `screen.fugu-companion.voice_input.hint`: クリックで選択 / Esc で戻る / Click to select / Esc to go back
- `screen.fugu-companion.voice_input.saved`: 選択を保存しました / Selection saved

### 2-8. 実クライアント検証用 clientBot シナリオ `voice-input-settings-ui`
- 新規 `src/clientBot/java/.../bot/VoiceInputSettingsBotScenario.java` ＋ `FuguClientBotMod` に `"voice-input-settings-ui"` 分岐追加（既存分岐不変）。
- 流れ（ゲートウェイ不要・録音/マイク実アクセスなし）:
  1. join 後、`VoiceInputSettings.selectDevice("")` でシステム既定に初期化。`VoiceInputDevices.setTestDeviceLabelsForTest(List.of("デスクマイク（テスト）", "ヘッドセット（テスト・長い名前の表示確認用デバイス）"))` を設定（この PC の Java Sound は録音ミキサーを公開しないため、UI の複数行・省略・選択保存を実機で検証する専用フィクスチャ。通常プレイでは未使用）。
  2. `new SoundOptionsScreen(null, client.options)` を開き、リストを末尾までスクロールして `01-sound-options-microphone.png` 撮影（追加ヘッダー「マイク入力」＋「マイク: システム既定」ボタンが見えること）。ボタンを押して画面遷移を確認（実クリックまたはボタン `onPress` 呼び出し。可能なら `options.fugu-companion.microphone` 表示のボタンを探索）。
  3. `VoiceInputSettingsScreen` 表示後 `02-voice-input-settings.png` 撮影（システム既定＋テストデバイス 2 件、システム既定が選択中）。
  4. 2 行目（デスクマイク（テスト））を実座標クリック → `VoiceInputSettings.selectedDevice()` がそのキーに一致し `voice.properties` に保存されたことを確認 → `03-voice-input-selected.png` 撮影。
  5. 1 行目（システム既定）をクリックして既定へ戻し、`selectedDevice()` が `""` に戻ることを確認。フィクスチャ解除（`clearTestDevicesForTest()`）。
  6. フィクスチャ解除後に `VoiceInputSettingsScreen` を開き直して実列挙（`realDeviceCount` を記録）のまま `04-voice-input-settings-no-devices.png` を撮影し、「ほかの入力デバイスは見つかりませんでした」表示を証跡化する。
  7. 全撮影成功・選択/復元確認なら `pass=true` の `report.json`（`metrics` に selectedKey 等）＋ `done.flag` を出力して終了。失敗時は FAIL 記録。
- `FUGU_VOICE_*`・録音・Gateway 不要。テスト用フックは明示的に「ForTest」名とし、本番から呼ばれない。

### 2-9. 単体テスト（`src/test/java/.../client/voice/`）
1. `VoiceInputSettingsTest`: 既定が `""`（システム既定）／`selectDevice` 保存→再ロードで復元／trim・null・空の正規化／壊れたファイル・欠損時も既定で安全／`resetForTest`。
2. `VoiceInputDevicesTest`: FORMAT 値（48kHz/16bit/mono/signed/LE）／`mixerKey`・`deviceNameFromKey`／`resolveSelectedKey`（一致・不一致・空）／`dedupeAndSort`（重複除外・同名ラベル番号付与・並び）／テストフィクスチャの一覧（既定先頭＋`test:` キー）と解除／実列挙が例外なく先頭システム既定を返すこと。
3. `VoiceInputSettingsContractTest`（ソース契約・JSON 整合）:
   - `VoiceRecorder` が `VoiceInputSettings.selectedDevice()` を参照し、選択ミキサー取得→既存のシステム既定フォールバックへ落ちる構造／`VoiceTestTone` 経路維持。
   - `SoundOptionsScreenMixin` に `options.fugu.jukebox.header`（既存維持）・`options.fugu.voice.header`・`list.addBig`・`VoiceInputSettingsScreen`・ツールチップキー、`VoiceInputSettingsScreen` に `VoiceInputDevices.listInputDevices`・`VoiceInputSettings.selectDevice`・`McUiPalette`・`McG uiChrome`・`drawScreenBackdrop`（ネオン/`NotionPalette` 不使用）、`FuguCompanionClient` に `VoiceInputSettings.ensureLoaded`、`FuguClientBotMod` に `voice-input-settings-ui` 分岐。
   - ja_jp/en_us の両方に新規キーが存在し、最低限の JSON 形式（`{`始まり`}`終わり・キー重複なし）を満たす。
   - `VoiceInputSettingsScreen` の行計算ヘルパー（あれば）の単体テスト。
4. 既存テスト（`JukeboxLocalizationAndPaletteTest` 等）非破壊。

### 2-10. 検証計画・完了条件
1. `:fugu-companion-fabric:test` 全件 PASS（既知の CRLF 環境事象は LF 一時正規化で確認・復元、検証記録に明記）。`compileClientBotJava`・`writeClientBotLaunchSpec` 成功。
2. 実クライアント OpenGL `voice-input-settings-ui` を `real-client-test.ps1 -Scenario voice-input-settings-ui -Target <slot-2> -RequireCompanion` で **2 回連続 PASS**、スクリーンショット・report/summary を `docs/audits/` に保存。
3. Visual QA（`gemini-4-neon-high`、最終画像＋拡大）で UI の可読性・石調デザイン・はみ出し/切れ/重なりなし・選択状態・テストフィクスチャ明示を判定（P0/P1=0）。
4. 独立パトロール 4 体（`ember-patrol`×3＋`opencode-go/subq-savant-1.4-free#max`×1、Read-Only）＋指摘修正・再確認 PASS。
5. 検証記録・監査ログ・計画書を `CLOSED PASS` 化し、`main` 統合・`STATUS.md`/`NEXT-CONTEXT.md` 更新（ブランチ内では編集しない）・worktree 片付け・保護対象非接触。

### 2-11. 既知環境・制約
- この開発 PC の Java Sound は録音可能ミキサーを公開しない（`isLineSupported(TargetDataLine, 48k/16/mono)` が全ミキサー false、既定 `getTargetDataLine` も例外）。そのため実クライアント検証では UI 用テストフィクスチャ（`setTestDeviceLabelsForTest`）で複数デバイス表示・クリック選択・保存を確認する。実マイクからの録音・実聴感は B-261 から継続未検証（本変更はデバイス選択と描画のみ）。
- worktree の `core.autocrlf=true` により既存 `B239FabricContractSourceTest` が未変更 `OnboardingNetworking.java` の CRLF で失敗し得る（既知の環境事象。LF 一時正規化で全件 PASS 確認・復元、コミットなし）。

---

## 3. 完了条件
- [x] サウンド設定（`SoundOptionsScreen`）に「マイク入力」セクション＋現在選択表示ボタンが出る
- [x] 選択画面で「システム既定」＋録音可能デバイスを一覧選択でき、クリックで即保存される（既定はシステム既定）
- [x] 録音は選択デバイスを使用し、未選択/利用不可時はシステム既定へフォールバックする
- [x] `fugu-companion-fabric` 単体テスト全件 PASS（新規テスト含む）、`compileClientBotJava` 成功
- [x] 実クライアント `voice-input-settings-ui` 2 回連続 PASS＋スクリーンショット証跡（`docs/audits/`）
- [x] 独立パトロール 4 体 PASS、Visual QA PASS（P0/P1=0）
- [x] 検証記録・計画書 CLOSED・`main` 統合（`723f5923`）・`STATUS`/`NEXT-CONTEXT` 更新・保護対象非接触

## 4. 実装チャットへの依頼文
> B-281 の設計（§2）に従い、`fugu-companion-fabric` にマイク入力デバイス設定（`VoiceInputSettings`／`VoiceInputDevices`／`VoiceRecorder` 選択と既定フォールバック／`SoundOptionsScreenMixin` 注入／`VoiceInputSettingsScreen`／言語ファイル／`FuguCompanionClient` ロード／clientBot `voice-input-settings-ui` シナリオ／単体・契約テスト）を実装してください。既存の Jukebox 音量設定・FOV 設定・録音フロー・他シナリオを壊さない最小差分とし、編集前に対象ファイルを再読込してください。実装後に `:fugu-companion-fabric:compileClientBotJava` と `:fugu-companion-fabric:test`（全件）を実行し、結果を報告してください（自己検証を完了扱いにしない）。

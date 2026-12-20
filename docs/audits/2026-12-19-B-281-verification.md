# B-281 検証記録: マイク入力デバイスのゲーム内設定（サウンド設定 → マイク選択・既定: システム既定）

- 実施日: 2026-12-19
- 計画書: [B-281-VOICE-MIC-SETTINGS.md](../batches/B-281-VOICE-MIC-SETTINGS.md)
- Visual QA: [2026-12-19-B-281-visual-qa.md](2026-12-19-B-281-visual-qa.md)（PASS）
- 証跡: [2026-12-19-B-281-evidence/](2026-12-19-B-281-evidence/)
- 対象: `fugu-companion-fabric`（`client` 音声入力設定・サウンド設定 mixin・マイク選択画面・`clientBot` 検証シナリオ・テスト）／`docs`
- 保護境界: 本番・`pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` 値は未接触／非出力。ゲームサーバー側・KantaLab・他レーン（B-270/B-275/B-277/B-279 等）は未編集。

## 1. 実装内容

### 1-1. 新規ファイル
| ファイル | 内容 |
|---|---|
| `src/client/java/.../client/voice/VoiceInputSettings.java` | `config/fugu-companion/voice.properties`（キー `microphone`、空＝システム既定）を UTF-8 `Properties` で load/store。`ensureLoaded(Path)` / `selectedDevice()`（常に非 null、既定 `""`）/ `selectDevice(String)`（trim・null→""・即保存、失敗は警告のみ）/ `resetForTest()`。破損・欠損ファイルでも例外を出さず既定で継続 |
| `src/client/java/.../client/voice/VoiceInputDevices.java` | 48kHz/16bit/mono/signed/LE の `FORMAT`、`Device(key,label)`、先頭固定 `SYSTEM_DEFAULT`（`""`）、`listInputDevices()`（`AudioSystem.getMixerInfo()` から `TargetDataLine` 対応ミキサーのみ列挙、例外時は既定のみ）、`mixerKey` / `deviceNameFromKey` / `resolveSelectedKey` / `dedupeAndSort`（重複除外・同名ラベル ` (2)`・大文字小文字無視ソート）。clientBot 用テストフィクスチャ `setTestDeviceLabelsForTest` / `clearTestDevicesForTest`（本番未使用） |
| `src/client/java/.../client/voice/VoiceInputSettingsScreen.java` | 石調パネル＋木目ヘッダーのマイク選択画面（`McGuiChrome`/`McUiPalette` 非ネオン）。幅 ≤400・高さ ≤画面-16 の可変レイアウト、`●`/`○` 行・選択強調・長い名前の省略＋ツールチップ・ホイールスクロール（クランプ）・「戻る」・Esc で親画面へ。クリックで即保存し「選択を保存しました」表示。行計算/スクロール/ヒット判定は static 純粋関数。`selectedDeviceLabel()` は既定/表示名/`%s（利用不可）` を返す |
| `src/clientBot/java/.../bot/VoiceInputSettingsBotScenario.java` | 実クライアント検証シナリオ `voice-input-settings-ui`。join→既定初期化＋テストフィクスチャ 2 件→サウンド設定を末尾スクロール撮影→追加マイクボタンを実押下→選択画面撮影→2 行目を実クリック→選択＋ファイル保存検証→撮影→1 行目クリックで既定復帰検証→fixture 解除後に再列挙した実環境画面で `04-voice-input-settings-no-devices.png` 撮影→`report.json`/`done.flag` |
| テスト 3 件（`client/voice/`） | `VoiceInputSettingsTest`（7）／`VoiceInputDevicesTest`（7）／`VoiceInputSettingsContractTest`（8）＝計 22 tests |

### 1-2. 既存ファイル変更
- `VoiceRecorder.java`: `openMicrophone()` が `VoiceInputSettings.selectedDevice()` を参照し、選択時は `mixerKey` 一致＋`isLineSupported` のミキサーを優先使用。未選択・不一致・オープン失敗時は既存のシステム既定取得（`getTargetDataLine` → 全ミキサー走査）へフォールバックし警告ログ。`VoiceTestTone` 経路・録音/停止/破棄は不変。
- `SoundOptionsScreenMixin.java`: 既存 Jukebox 注入（`options.fugu.jukebox.header`・`addSmall`）は不変のまま末尾に `options.fugu.voice.header` 見出し＋`list.addBig(Button...)`「マイク: %s」ボタン（ツールチップ付き、クリックで `VoiceInputSettingsScreen` へ）。ラベル生成前に `VoiceInputSettings.ensureLoaded`。
- `FuguCompanionClient.java`: tick の設定ロード列に `VoiceInputSettings.ensureLoaded(gameDir)` を追加。
- `FuguClientBotMod.java`: `"voice-input-settings-ui"` 分岐を追加（既存分岐不変）。
- `ja_jp.json` / `en_us.json`: 新規 11 キー追加（既存キー不変・有効 JSON）。

## 2. 単体テスト・コンパイル

| 種別 | 結果 | 証跡 |
|---|---|---|
| `:fugu-companion-fabric:test` 全件（`cleanTest` 後に再実行・最終コード） | **76 スイート / 503 tests / 0 failures / 0 errors / 0 skipped（BUILD SUCCESSFUL 14:10:04）** | [fabric-tests-summary.txt](2026-12-19-B-281-evidence/fabric-tests-summary.txt) / [fabric-test-gradle.log](2026-12-19-B-281-evidence/fabric-test-gradle.log) |
| 新規 3 テスト | `VoiceInputSettingsTest` 7 / `VoiceInputDevicesTest` 7 / `VoiceInputSettingsContractTest` 8 = **22 tests PASS**（初回 19 件＋Properties 特殊文字往復・書込失敗・部分表示行ヒット判定の 3 件、契約テスト強化） | 同 evidence の XML 3 件 |
| `:fugu-companion-fabric:compileClientBotJava`・`writeClientBotLaunchSpec` | BUILD SUCCESSFUL | 実クライアント run 起動で確認 |

- 今回の worktree では既知の CRLF 環境事象（`B239FabricContractSourceTest`）は発生せず、全 503 件がそのまま PASS（一時正規化不要）。

## 3. 実クライアント OpenGL 検証（`voice-input-settings-ui`・2 回連続 PASS）

- 実行: `real-client-test.ps1 -Scenario voice-input-settings-ui -Target <slot-3> -RequireCompanion -Owner ses_d75fb4993ffelzTRyrX15MSMOX`（`slot-3` 1125/25577 を予約キュー経由で使用）。
- **Run1**（`20261219-141150-slot-3-p36940-voice-input-settings-ui` → `real-client-run1/`）: **PASS**（`pass=true` / `reportPass=true` / `clientExitCode=0` / `timedOut=false` / `fuguErrors=0` / `screenshots=4` / Companion ゲート検証 `gateEnabled=True configureAccepted=True legacyFailOpen=False` / config・properties・ops の SHA-256 復元一致）。
- **Run2**（`20261219-141239-slot-3-p6164-voice-input-settings-ui` → `real-client-run2/`）: **PASS**（同条件一致）。
- 実クリック検証（両 Run 一致）: `pressedViaButton=true`（サウンド設定に追加されたマイクボタンの実押下で選択画面へ遷移）、`deviceCount=3`（システム既定＋fixture 2 件）、`selectedKeyAfterDesk=fileKeyAfterDesk=test:デスクマイク（テスト）`（2 行目クリックで即保存）、`selectedKey=""`・`fileKeyAfterDefault=""`（1 行目クリックでシステム既定へ復帰）、`realDeviceCount=1`（fixture 解除後の実列挙はシステム既定のみ）、`screenshot01Ok〜screenshot04Ok=true`。
- スクリーンショット（各 Run 4 枚・1084×720）: `01-sound-options-microphone.png`（サウンド設定下部の「マイク入力」＋「マイク: システム既定」）、`02-voice-input-settings.png`（選択画面・システム既定が選択中）、`03-voice-input-selected.png`（デスクマイク（テスト）選択＋「選択を保存しました」）、`04-voice-input-settings-no-devices.png`（fixture 解除後の実環境表示・システム既定のみ＋「ほかの入力デバイスは見つかりませんでした」）。
- 注: 検証 PC の Java Sound は録音可能ミキサーを公開しない（`isLineSupported(TargetDataLine, 48k/16/mono)` 全 false・`getTargetDataLine` 失敗）ため、複数デバイス表示・クリック選択・保存の実機検証は clientBot 専用テストフィクスチャ（`（テスト）` 明記）で実施。本番は実検出デバイス一覧を表示する。

## 3-2. Visual QA（[2026-12-19-B-281-visual-qa.md](2026-12-19-B-281-visual-qa.md)）
- 初回（フィクスチャ 3 件の 6 画像）: **PASS（P0=0/P1=0/P2=0/P3=2）**（コロン表記・パネル下部余白の P3）。ただし初回画像にはデバイスなし状態が写らない死角があり、パトロール B が当該メッセージの低コントラスト（`TEXT_MUTED` 1.56:1）を P2 指摘。
- 修正: 当該メッセージを `McUiPalette.TEXT_PRIMARY`（4.67:1）へ変更、ガード/純粋関数の堅牢化、シナリオへ実環境表示の 4 枚目 `04-voice-input-settings-no-devices.png` を追加、テスト強化（502 tests）。
- 最終（8 画像・修正後コードで 2 回連続再実行）: **PASS（P0=0 / P1=0 / P2=0 / P3=0）**。01 サウンド設定の「マイク入力」＋ボタンが既存項目と重ならず表示、02/03 は石調＋木目ヘッダー（非ネオン）で `●`/`○`＋強調と保存フィードバック、長い名前も収まり可読、04 のデバイスなしメッセージが濃色で明瞭、Run1/Run2 再現一致。

## 4. 独立パトロール（Read-Only 4 体＋再確認）

| 担当 | 判定 | 記録 |
|---|---|---|
| A（設定・デバイス列挙・録音フォールバック・単体テスト） | 初回 PASS（P0=0/P1=0/P2=1/P3=4）→ 契約テスト強化・テスト 2 件追加 → 再確認 **PASS（P0=0/P1=0/P2=0/P3=5）** | [A](2026-12-19-B-281-patrol-A.md) / [A 再](2026-12-19-B-281-patrol-A-recheck.md) |
| B（サウンド設定 mixin・選択画面・言語・デザインシステム） | 初回 FAIL（P0=0/P1=0/P2=1: none メッセージ低コントラスト 1.56:1/P3=2）→ `TEXT_PRIMARY` 化・04 実環境撮影追加・ガード強化 → 再確認 **PASS（P0=0/P1=0/P2=0/P3=1: Javadoc 旧表記）** | [B](2026-12-19-B-281-patrol-B.md) / [B 再](2026-12-19-B-281-patrol-B-recheck.md) |
| C（clientBot シナリオ・実クライアント証跡・文書スコープ） | **PASS（P0=0/P1=0/P2=0/P3=3）** | [C](2026-12-19-B-281-patrol-C.md) |
| D（SubQ Savant 敵対的統合監査） | 初回 PASS（P0=0/P1=0/P2=1/P3=8: 部分表示行のヒット判定）→ `rowIndexAt` 修正＋回帰テスト＋503 tests・実機 2 回再実行 → 再確認 **PASS（P0=0/P1=0/P2=0/P3=2: テスト堅牢性・極小ウィンドウ）** | [D](2026-12-19-B-281-patrol-D.md) / [D 再](2026-12-19-B-281-patrol-D-recheck.md) |

- 主な指摘と対応: B P2 低コントラスト → `McUiPalette.TEXT_PRIMARY`（4.67:1）＋実環境 04 スクショ追加＋最終 VQA 8 画像 PASS（P0〜P3=0）。D P2 部分表示行 → `rowIndexAt` に `rowRect != null` を要求＋回帰テスト追加（`VoiceInputSettingsContractTest` 8 件）。A P2 契約テスト誤検出余地 → 切片・順序・引数検証へ強化＋特殊文字/書込失敗テスト。D 独立検証: `cleanTest test` を再実行し 76 XML / 502 件（当時）・`@Test` 実数一致、画像 8 枚 SHA 原本一致を確認。最終コードは **503 tests** で再取得済み。

## 5. 残置・未検証・保護対象

- **保護対象**: 本番 `26.2 - コピー`、`pins.json`、本番 DB、`secrets/`、`ai-worker/`、`.env` の値は未接触／非出力。ゲームサーバー側・KantaLab・他レーンは未編集。検証スロット `slot-3` は `real-client-test.ps1` が config/properties/ops を SHA-256 一致で復元。
- **未検証**:
  - 実マイクからの録音・音質・聴感（B-261 から継続。本 PC の Java Sound に録音ミキサーが無いため、実デバイスでの録音・選択デバイスへの切替録音は未実機検証。選択解決・フォールバックは単体/契約テストで担保）。
  - 実在する複数マイク環境での選択（本番環境では実ミキサー一覧が表示される設計。ロジックは合成デバイスで検証済み）。
- **残置（非ブロッキング）**:
  - 最終 Visual QA は P0〜P3=0（初回 VQA のコロン表記・パネル余白 P3 は最終判定で指摘なし）。
  - パトロール A P3: 候補ラインの部分失敗時に close 未試行／`ensureLoaded` 失敗時ラッチ・未ロード時 select の保存なし／キー同一性エッジ（trim・同名同一 description・`" | "` 含有名）／境界テスト残部（`mixerKey` null 等）。契約テストはソース文字列検証のため理論的誤検出余地は残る（現行コードは目視・動作とも正しい）。
  - パトロール B P3: `VoiceInputSettingsBotScenario` の Javadoc に旧「three screenshots」表記が残る（実装・PASS 条件は 4 枚）。※その他 B P3（ガード・純粋関数境界）は修正済み。
  - パトロール D P3: 選択画面で保存済みデバイスが利用不可のとき全行 `○` のまま（サウンド設定ボタンは「（利用不可）」表示・録音は既定フォールバック）／保存失敗時も「選択を保存しました」表示＋保存は Properties 全書き換え（現状キーは 1 つのみ）／デバイスキーは表示文字列依存でロケール・名称変更に弱い（Java Sound の制約）／既存 `TEXT_SECONDARY` トークンの AA 僅少不足（B-281 固有でない）／一覧は `init` 時固定・マウスのみ・バー非ドラッグ・列挙は UI スレッド／VQA 拡大画像・モデル生応答は未保存／本番クラスに public テストフック（既存慣行・本番未呼出）／04 は実デバイス環境では実デバイス表示（`realDeviceCount` 記録）。
  - パトロール C P3: シナリオの最終 PASS ゲートに `pressedViaButton` を含まない（両 Run とも `true` で実押下は証明済み）／失敗経路でテストキー残存・`tickFinish` 書込例外時の終了保証／証跡ログに検証環境固有情報（検証用トンネルホスト・検証内 IP・既存 DB 警告の `kantatest` 名/UUID。秘密・webhook・本番情報ではなく実行ボットは `fugubot1` のみ）。
  - テスト専用フック `setTestDeviceLabelsForTest` は clientBot 専用（本番未呼び出し）。
  - 実機の手触り・最終目視はユーザー確認事項。

## 6. main 統合

- ブランチ `feat/b281-voice-mic-settings`（作業コミット `e7d18746`）を `main` へ `--no-ff` merge（merge コミット **`723f5923`**、merge 前 main `1d8c1192`）。コード・テスト・計画・監査・証跡のみを統合。
- merge 時点の main に他レーンの未コミット 6 件（B-260 batch/audit、`__pycache__`、commander design memo、gacha-improvement-candidates、jinarashi-recheck）があり `check-main-clean=false` だったが、B-281 変更ファイルとのパス重複 0 を確認し未接触のまま merge（merge 前後で同じ 6 件が残存）。merge リース `lease-2e5f1f3bd2bc` を取得・merge 後に release。
- 統合後 `main` 上で計画書を `CLOSED PASS`・最終チェック済みへ更新し、`STATUS.md` / `NEXT-CONTEXT.md`「いまここ」へ B-281 を追記。

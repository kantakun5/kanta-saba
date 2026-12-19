# B-276 検証記録: チャット入力ボタンのモノクロアイコン化（マイク＋ランダム顔）

- 実施日: 2026-12-19
- 計画書: [B-276-CHAT-BUTTON-ICONS.md](../batches/B-276-CHAT-BUTTON-ICONS.md)（CLOSED PASS 予定）
- 証跡: [2026-12-19-B-276-evidence/](2026-12-19-B-276-evidence/)
- 対象: `fugu-companion-fabric`（`client` 描画・`clientBot` 検証シナリオ・テスト）／`docs`
- 保護境界: 本番・`pins.json`・本番 DB・`secrets/`・`.env` 値は未接触／非出力。他レーン（B-270・B-234b 等）の変更は未編集。

## 1. 実装内容

### 1-1. 新規 `ChatInputIcons.java`
- 8×8 モノクロ・ピクセルアート（`#` を `g.fill(px,py,px+1,py+1,argb)` で 1px 描画）。フォント・テクスチャ不要。
- ボタン矩形内に中央寄せ（22×12 → オフセット 7px / 2px、従来の 8px 漢字グリフと同じ占有）。
- **マイク**（`MIC_ROWS`）: 丸みのあるカプセルヘッド＋左右保持アーム＋短い支柱＋台座。
  ```
  ...##...
  ..####..
  ..####..
  ..####..
  #.####.#
  #.####.#
  #..##..#
  .######.
  ```
- **顔 5 種**（`FACE_ROWS`）: SMILE（1px 目＋カーブ口）/ GRIN（1px 目＋大きく開いた口）/ WINK（右目横線＋小さな口）/ SURPRISED（2×2 目＋口あき）/ TONGUE（1px 目＋笑顔口＋舌）。すべて輪郭 `.######.` / `#......#` の丸顔。
- API: `iconSize()` / `faceCount()` / `micRows()` / `faceRows(int)`（防御コピー） / `clampFaceIndex(int)` / `pickFaceIndex(Random)` / `drawMic(...)` / `drawFace(...)`（`floorMod` 正規化、null・非正寸法は no-op）。

### 1-2. チャットボタン描画の差し替え
- `ChatVoiceUi.drawVoiceButton`: 「声」テキスト描画を削除し `ChatInputIcons.drawMic(..., McUiPalette.TEXT_PRIMARY)` に置換。背景色・アウトライン・ツールチップ「ボイスメッセージ（最大30秒）」は不変。
- `ChatEmojiUi`: `FACE_RANDOM` と `chatButtonFaceIndex` を追加。`onChatInit` で `pickFaceIndex(FACE_RANDOM)` によりチャットを開くたびに顔を再抽選。`renderChatButton` の「絵」描画を `ChatInputIcons.drawFace(..., McUiPalette.TEXT_PRIMARY)` に置換。背景色・アウトライン・ツールチップ「サーバー絵文字ピッカー」は不変。テストフック `chatButtonFaceIndexForTest()` 追加。
- レイアウト（22×12・配置・入力欄幅）・クリック判定・録音/プレビュー機能は無変更。

### 1-3. 検証用 clientBot シナリオ `chat-buttons-ui`
- 新規 `ChatButtonsUiBotScenario.java`＋`FuguClientBotMod` 分岐（clientBot ソースセットのみ・本番動作に影響なし）。
- チャットを開く→5 tick 待機→`01-chat-buttons.png` 撮影・faceIndex 記録→閉じて再オープン→`02-chat-buttons-reopen.png` 撮影・faceIndex 記録→両撮影成功・両 index が 0..4 なら `pass=true` の `report.json` 出力。録音・ゲートウェイ・音声送信は不要。

### 1-4. テスト新規 `ChatInputIconsTest.java`（12 テスト）
- アイコン形状（8×8・`#`/`.` のみ・充填数）、**ゴールデン行の完全一致（マイク＋全 5 顔の期待文字列配列）**、5 顔の相互相違、`pickFaceIndex` の範囲・決定性・全種網羅・null、`clampFaceIndex`、`faceRows` の剰余正規化、防御コピー、描画ガード、テストフック初期値、ソース契約（`ChatVoiceUi` に `"声"` 残存なし／`drawMic`・`TEXT_PRIMARY`・矩形引数の一致、`ChatEmojiUi` に `"絵"` 残存なし／`drawFace`・`chatButtonFaceIndex`・`TEXT_PRIMARY`・矩形引数・`onChatInit` での再抽選）。

## 2. 単体テスト・コンパイル

| 種別 | 結果 | 証跡 |
|---|---|---|
| `ChatInputIconsTest`（最終ピクセル調整・テスト強化後） | **12 tests / 0 failures / 0 errors** | [chat-input-icons-test.xml](2026-12-19-B-276-evidence/chat-input-icons-test.xml) |
| `:fugu-companion-fabric:test` 全件（最終コード） | **481 tests / 0 failures / 0 errors / 0 skipped（73 クラス・BUILD SUCCESSFUL 11:50:45）** | [fabric-tests-summary.txt](2026-12-19-B-276-evidence/fabric-tests-summary.txt) / [fabric-test-gradle.log](2026-12-19-B-276-evidence/fabric-test-gradle.log) |
| `:fugu-companion-fabric:compileClientBotJava`／`writeClientBotLaunchSpec` | BUILD SUCCESSFUL | （実装担当実行・実クライアント run の起動で確認） |

- 注（環境依存の既知事象）: この worktree は `core.autocrlf=true` でチェックアウトされ、`OnboardingNetworking.java` が CRLF になるため既存 `B239FabricContractSourceTest.networkingChannelsAndRegistrationAreWired`（LF 前提の `indexOf`）が未変更ファイルで失敗する。テスト実行時のみ同ファイルを LF へ一時正規化（blob と同一内容・コミットなし・実行後 `git checkout` で復元）して全 481 件 PASS を確認した。B-276 の変更ファイルはこのテスト・同ファイルを含まない。

## 3. 実クライアント OpenGL 検証（`chat-buttons-ui`・2 回連続 PASS）

- 実行: `real-client-test.ps1 -Scenario chat-buttons-ui -Target <slot-2> -RequireCompanion -Owner ses_d75fb4993ffelzTRyrX15MSMOX`（検証スロット `slot-2` を予約キュー経由で確保）。
- **Run1**（`20261219-114307-slot-2-p44436-chat-buttons-ui`→証跡 `real-client-run1/`）: **PASS**（`pass=true` / `reportPass=true` / `clientExitCode=0` / `timedOut=false` / `fuguErrors=0` / `screenshots=2` / `COMPANION_GATE verified=true`（`gateEnabled=True configureAccepted=True legacyFailOpen=False`）/ `serverErrorCount=0`・`serverFuguErrorCount=0` / 復元 SHA-256 一致（config・properties・ops）/ `faceIndex 2→2`（WINK））。
- **Run2**（`20261219-114359-slot-2-p33044-chat-buttons-ui`→証跡 `real-client-run2/`）: **PASS**（同条件すべて一致 / `faceIndex 0→0`（SMILE））。
- スクリーンショット: 各回 `01-chat-buttons.png`（チャットを開いた直後）・`02-chat-buttons-reopen.png`（閉じて再度開いた直後）、1084×720。Run 間で顔アイコンが **WINK→SMILE** と変化（ランダム選択を実機で確認）。各回の再オープン時は同じ index（Run1 2→2、Run2 0→0）で、独立抽選なら 1/25 の偶然の範囲。再抽選経路自体は `ChatScreenMixin` の `init`→`onChatInit`→`pickFaceIndex` と単体テスト（500 回で全 5 種出現・seed 多様性）で担保。
- 拡大画像（Visual QA 用）: `real-client-run1-01-chat-buttons-zoom.png` / `real-client-run1-02-chat-buttons-reopen-zoom.png` / `real-client-run2-01-chat-buttons-zoom.png` / `real-client-run2-02-chat-buttons-reopen-zoom.png`（各 run の該当 PNG の右下 110×44px を NEAREST 8 倍に拡大、880×352）。
- 注: 最終ピクセル調整（マイクの支柱・台座追加、SMILE/GRIN/TONGUE 調整）前に取得した初回 PASS 実行（`20261219-110813-slot-2-p19232-chat-buttons-ui`）で Visual QA の P2/P3 改善指摘を受け、調整後に上記 2 回を再実行して 2 回連続 PASS を確認した（初回の画像は最終証跡に含めない）。
- 調整後も `:fugu-companion-fabric:test` 全 481 件 PASS（11:50:45）・`ChatInputIconsTest` 12 件 PASS を再確認済み。

## 3-2. Visual QA（[2026-12-19-B-276-visual-qa.md](2026-12-19-B-276-visual-qa.md)）
- `gemini-4-neon-high` が最終 8 画像（Run1/Run2 のフル 4 枚＋右下ボタン拡大 4 枚）を目視: **PASS（P0=0 / P1=0 / P2=0 / P3=2）**。
- 確認内容: 「声」「絵」の文字なし、左＝モノクロマイク（ヘッド＋アーム＋支柱＋台座）、右＝モノクロ顔（Run1=WINK / Run2=SMILE でランダム変化）、単色・高コントラスト・枠内収まり・はみ出し/切れ/重なりなし、HUD/全体レイアウト異常なし。初回 VQA の P2「支柱・台座なし」は解消。
- 残置 P3: SMILE の口下端が下辺輪郭に接して見える（等倍では実害なし）／GRIN・SURPRISED・TONGUE はランダム 2 回に出現せず実機画像未撮影（定義・単体テストで担保）。

## 4. 独立パトロール（Read-Only 4 体＋再確認）

| 担当 | 判定 | 記録 |
|---|---|---|
| A（アイコン・チャット統合・単体テスト） | 初回 PASS（P0=0/P1=0/P2=1/P3=3）→ テスト強化（ゴールデン行・引数契約）→ 再確認 **PASS（P0=0/P1=0/P2=0/P3=3）** | [A](2026-12-19-B-276-patrol-A.md) / [A 再](2026-12-19-B-276-patrol-A-recheck.md) |
| B（実クライアントシナリオ・証跡整合） | 初回 PASS（P0=0/P1=0/P2=1/P3=2）→ 検証記録/計画/Visual QA 更新 → 再確認 **PASS（P0=0/P1=0/P2=0/P3=3）** | [B](2026-12-19-B-276-patrol-B.md) / [B 再](2026-12-19-B-276-patrol-B-recheck.md) |
| C（計画・検証記録・スコープ・並行レーン保護） | 初回 FAIL（P1=2: 記録未完・スロット誤記）→ 記録/計画/ズーム証跡を修正 → 再確認 **PASS（P0=0/P1=0/P2=1: §4 転記待ち→転記済み/P3=3）** | [C](2026-12-19-B-276-patrol-C.md) / [C 再](2026-12-19-B-276-patrol-C-recheck.md) |
| D（SubQ Savant 敵対的統合監査） | **PASS（P0=0/P1=0/P2=1: §4 転記待ち→転記済み/P3=9）**。独立ピクセル検証（実画面パターン＝ゴールデン行 MIC 36px・WINK 29px・SMILE 30px、ズーム再生成 0 mismatch、原本 SHA 一致）、481 tests・`@Test` 実数一致、証跡整合、保護境界を確認。P3 のバッチ ID 重複（他レーン B-272 ACTIONBAR と衝突）は **B-276 へ全面改名**して解消 | [D](2026-12-19-B-276-patrol-D.md) |

- 主な指摘と対応: A P2「形状・引数回帰テストが弱い」→ `micAndFacesMatchGoldenRows`＋完全引数一致契約を追加（`ChatInputIconsTest` 12 tests）。B/C P1・P2「検証記録未完・`slot-1` 誤記・計画書の旧 `chat-voice-ui` 前提・ズーム来歴不足」→ 検証記録・計画書・Visual QA 記録・ズーム 4 枚へ更新。D P2「§4 未記入・チェック先行」→ 本節転記・計画書確定。D P3 の ID 重複 → バッチ ID を **B-276** へ改名（ブランチ `feat/b276-chat-button-icons`・計画書/監査/証跡フォルダ名も B-276。証跡 JSON/ログ内の作業ディレクトリ実パス `b272-chat-button-icons` は実行時実パスのため不変）。残置 P3（`clampFaceIndex` 未使用・再オープン同 index・`ChatScreen.init` 毎の再抽選でリサイズ時も変化しうる・タイムアウト非統一・`ChatInputIconsTest` フック初期値のみ・VQA 生出力未保存・ローカルパス）は非ブロッキングとして §5 に記録。

## 5. 残置・未検証・保護対象

- **保護対象**: 本番 `26.2 - コピー`、`pins.json`、本番 DB、`secrets/`、`ai-worker/`、`.env` の値は未接触／非出力。ゲームサーバー側（Paper・プラグイン）・KantaLab・他レーン（B-270/B-234b/B-267 等）は未編集。検証スロット `slot-2` は `real-client-test.ps1` が config.properties・ops.json・サーバー config を SHA-256 一致で復元。
- **未検証（B-261 から継続）**: 実マイク録音 E2E・Discord→MC 実受信 E2E・実聴感。本バッチはボタン描画のみの変更で、録音/プレビュー/送信フロー自体は未変更（`chat-buttons-ui` は録音パネルを撮影しない）。
- **残置（非ブロッキング）**:
  - VQA P3 2 件（上記）。
  - 単体テストの CRLF 環境事象: `OnboardingNetworking.java` を LF 一時正規化して 481/481 PASS（コミットは CRLF のまま・変更なし）。CI/別環境で `core.autocrlf=false` ならそのまま PASS 見込み。
  - VQA 生出力（モデル応答テキスト）は未保存（判定記録 `2026-12-19-B-276-visual-qa.md` を保存）。再抽選は `ChatScreen.init` のたびに実行されるため、リサイズ等で init が再実行されると表示中でも顔が変わりうる（毎フレームのちらつきではない）。
  - パトロール D 指摘 P3: 再オープン同 index（偶然範囲・コード/テストで担保）、`clampFaceIndex` 未使用（設計書記載の仕様内）、`ChatInputIconsTest` のフック初期値テストは既定値 0 のみ確認、`ChatButtonsUiBotScenario` のフェーズ別タイムアウト非統一、CRLF 恒久策は B-276 範囲外。
  - バッチ ID 重複回避のため、作成時の仮 ID `B-272` を **B-276** へ改名（作業ディレクトリ実パス `b272-chat-button-icons` は harness 命名のため残るが、コード・計画・監査・証跡フォルダは B-276 に統一）。
  - KantaLab の B-261 ショーケース画像（`docs/audits/2026-12-19-B-268-kantalab-voice-shots/`）は旧「声」「絵」ボタンで撮影済みのため、新アイコンを反映する場合は別途ショット差し替えが必要（本バッチ対象外）。

## 6. main 統合

- ブランチ `feat/b276-chat-button-icons`（作業コミット `3353e615`）を `main` へ `--no-ff` merge（merge コミット **`0d39ff80`**、merge 前 main `5e6fc95a`）。B-276 のコード・テスト・計画・監査・証跡のみを統合。
- merge 時点で main に他レーンの未コミット 5 件（B-260 batch/audit、`__pycache__`、commander design memo、jinarashi-recheck）があり `check-main-clean=false` だったが、B-276 変更ファイルとのパス重複 0 を確認し、未接触のまま merge（merge 前後で同じ 5 件が残存）。merge リース `lease-29daefe4a5af` を取得・merge 後に release。
- 統合後、`main` 上で計画書を `CLOSED PASS`・最終チェック済みへ更新し、`STATUS.md` / `NEXT-CONTEXT.md`「いまここ」へ B-276 を追記（本記録 §6 も追記）。

# B-288 検証記録（チャット複数行入力・Ctrl+V 画像貼り付け・U キー廃止）

- 作成: 2026-12-19
- 結果: **実装・単体テスト（86 suites / 610 tests PASS）・`compileClientBotJava` PASS・独立パトロール 4 観点（A/C 初回 P1→修正→再 PASS、B/D PASS）・実クライアント OpenGL `chat-input-ui -RequireCompanion` 2 回連続 PASS・独立 Visual QA PASS（P0=0/P1=0/P2=0/P3=2）まで完了。main 統合済み（merge `156351f9`）・計画書 CLOSED 化・`docs/STATUS.md`/`NEXT-CONTEXT.md` 更新済み。**
- ブランチ / worktree: `feat/b288-chat-input-enhancements` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b288-chat-input-enhancements`（基準 main `acc21ffb`）
- レーン: `ses_d743adcafffej0wUBxywdtZ6Ff`（B-288 登録、modules=`fugu-companion-fabric,docs`）
- 正本計画書: `docs/batches/B-288-CHAT-INPUT-MULTILINE-AND-IMAGE-PASTE.md`（SHA-256 `A1AB6C34A349378E8465AECDCD525C282F304E622025FC383F8B40FC4B5981A0`）
- 保護遵守: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、本番 Gateway/playit/DB、`secrets/`・`*.secret`・`ai-worker/`、人 OP 名 5 名、実プレイヤーデータ、他レーン計画書・製品コードには未接触。検証ボットは `fugubot1` のみ、合成データ・ループバックのみ。

## 1. ユーザー確定仕様と実装

| 項目 | 確定仕様 | 実装 |
|---|---|---|
| Shift+Enter 改行 | 入力欄のカーソル位置（選択範囲は置換）へ改行を挿入し、通常 Enter は従来どおり 1 通送信。送信時はバニラ `normalizeChatMessage` が改行を半角スペース 1 個に正規化 | `ChatMultilineText`（純ロジック）、`ChatInputEnhancements`、`ChatScreenMixin`、`EditBoxMixin`／`MultilineChatAccessor`、`ChatEmojiUi`（Shift+Enter をオートコンプリート確定にしない） |
| 複数行表示 | 行数制限なしで画面に収まる範囲（上端余白 4px）まで入力欄を上方向へ拡張。超える行数はカーソル行が見えるよう縦スクロール、長い行は横スクロール。256 文字上限維持 | 同上（可視行ベースの高さ/Y 更新、背景 fill 拡張、選択ハイライト・点滅カーソル・クリック/ドラッグ座標変換・IME オーバーレイ位置更新） |
| Ctrl+V 画像貼り付け | チャット入力欄フォーカス中、クリップボードに画像があれば既存 U キーと同等の一括アップロード（圧縮→MediaGateway→`autoComplete`/`autoDiscord` に従う `/media complete`・`/media discord`）を実行し下書きを維持。画像なしは通常のテキスト貼り付けへフォールバック。絵文字検索欄/他画面は横取りしない | `ChatInputEnhancements` が `event.isPaste()` を検出し `FuguCompanionClient.pasteClipboardImageFromChat(Minecraft)` を呼ぶ。`ClipboardImageReader.readPng()` 成功時のみ既存 `oneShotUpload` 経路 |
| U キー廃止 | 画像アップロードの U キーバインドを無効化し Ctrl+V に統合。J キーのファイル選択は維持 | `FuguCompanionClient` から `DEFAULT_UPLOAD_KEY`・`uploadKey` 登録/消費ループ・`onUploadKey`・ログ表記を撤去、lang `key.fugu-companion.upload`（ja/en）削除。`KeybindNoConflictTest`/`JukeboxKeybindDefaultsTest` 更新＋残存不在の固定テスト。運用 docs（`VISUAL-CHECKS.md`・`MEDIA-GATEWAY-PLAYIT.md`・`S9-MEDIA-SMOKE.md`）の U 表記を Ctrl+V へ更新 |

## 2. 変更ファイル

- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatMultilineText.java`（新規・Minecraft 非依存）
- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatInputEnhancements.java`（新規）
- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/EditBoxMixin.java`（新規）
- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/MultilineChatAccessor.java`（新規）
- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/mixin/ChatScreenMixin.java`
- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatEmojiUi.java`
- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguCompanionClient.java`
- `fugu-companion-fabric/src/client/resources/fugu-companion.client.mixins.json`
- `fugu-companion-fabric/src/client/resources/assets/fugu-companion/lang/{ja_jp,en_us}.json`
- `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/ChatInputUiBotScenario.java`（新規）
- `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/FuguClientBotMod.java`（`chat-input-ui` 分岐 +8 行）
- `distribution/scripts/real-client-test.ps1`（`chat-input-ui` TimeoutSec 追記 +4 行のみ・既存行不変・CRLF 維持）
- テスト: `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/client/ChatMultilineTextTest.java`（新規 24 件）、`.../map/KeybindNoConflictTest.java`、`.../jukebox/JukeboxKeybindDefaultsTest.java`
- ドキュメント: 計画書、`docs/audits/2026-12-19-B-288-*`、`docs/ops/{VISUAL-CHECKS,MEDIA-GATEWAY-PLAYIT,S9-MEDIA-SMOKE}.md`
- 既存モジュール製品コード・他レーン計画書・`docs/STATUS.md`/`docs/NEXT-CONTEXT.md`（作業ブランチ）は未編集。

## 3. 単体・ビルド

- 実行コマンド: `.\gradlew.bat :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon`
- 結果: **BUILD SUCCESSFUL**。ログ: `docs/audits/2026-12-19-B-288-unit-test.log`
  - `:fugu-companion-fabric:test`: **86 suites / 610 tests / failures=0 / errors=0 / skipped=0**
  - `ChatMultilineTextTest`: 24 tests PASS（行分割・カーソル行/列・選択置換改行・256 上限・サロゲート境界・上下移動の列保持/クランプ・可視行/画面拡張・横スクロール不変条件・参考正規化・単語選択/範囲外クランプ境界）
  - `KeybindNoConflictTest` ほか: U キー廃止のソース/lang 固定テストを含め PASS
  - `:fugu-companion-fabric:compileClientBotJava`: PASS
- 設計中に検出した不具合と修正:
  - `report.json` の `status`/`user` 行の閉じ引用符欠落 → 修正し `ConvertFrom-Json` 相当の合成検証を実施（初回 Run は機能全 PASS ながら JSON 不正で `reportPass=False` となったため公式証跡から除外）。
  - `ChatMultilineText.horizontalStart` の `floorToBoundary` がサロゲート境界で内幅超過 → `ceilToBoundary` 化・不変条件テスト追加（パトロール A-1）。
  - シナリオの Up 検証が列保持を担保しない弱い条件 → 19→9→19・途中列 15→5→15・レイアウト高さ/Y・クリップボード全フレーバー復元検証へ強化（パトロール C-1）。

## 4. 独立パトロール

詳細は `docs/audits/2026-12-19-B-288-patrol-summary.md`。

| 観点 | 初回 | 再・最終 |
|---|---|---|
| A: 複数行入力・純ロジック・EditBox Mixin | FAIL（P0=0/P1=1/P2=3/P3=6） | **PASS（P0=0/P1=0/P2=3/P3=5）** |
| B: 入力配線・Ctrl+V・U キー廃止・既存回帰 | **PASS（P0=0/P1=0/P2=0/P3=2）** | — |
| C: 単体テスト・実クライアントシナリオ・配線 | FAIL（P0=0/P1=1/P2=2/P3=4） | **PASS（P0=0/P1=0/P2=0/P3=4）** |
| D: 計画遵守・保護・横断整合 | **PASS（P0=0/P1=0/P2=3/P3=5）** | — |

全観点 **P0=0 / P1=0**。主な残存（非ブロッキング）: 縦ドラッグで可視窓外を選択不可（A-2）、複数行中の Up/Down が候補 cycling より優先（A-3）、ポップアップ類の下端固定による重なり（A-4）、bordered/centered 前提・列=UTF-16 単位・カーソル 1px 差等（P3）。D 指摘の旧 U 表記 docs 3 件は Ctrl+V へ更新済み。

## 5. 実クライアント OpenGL 検証（`chat-input-ui -RequireCompanion`）

- シナリオ: `ChatInputUiBotScenario`（`FuguClientBotMod` に `chat-input-ui` 分岐）。チャット画面を開き、実 `KeyEvent` で Shift+Enter 改行・Up/Down カーソル移動（末尾 19→9→19、途中列 15→5→15）・通常 Enter 送信（改行→空白 1 個正規化の確認）・テキスト Ctrl+V 貼り付け・合成画像を OS クリップボードへ載せた Ctrl+V（下書き `B288DRAFT` 維持＋既存アップロード開始通知）を検証。クリップボードは元の全フレーバーを退避・復元し照合。3 スクリーンショット＋`report.json`/`summary.json` を保存。
- **公式 Run1 PASS**: `docs/audits/2026-12-19-B-288-evidence/real-b288-run1/`（元 `20261219-195018-slot-3-p51632-chat-input-ui`・slot-3）
  - `pass=true` / **16/16 ステップ PASS** / 9,688ms / `fuguErrors=0` / `companionGateVerified=true` / `timedOut=false` / screenshots=3
  - metrics: `multilineOk=true`（`B288LINE1\nB288LINE2`）、`cursorUpOk/DownOk/EndUpOk/EndDownOk/MidUpOk/MidDownOk=true`（19→9→19・15→5→15）、`layoutOk=true`（single 12/y348 → multiline 21/y339＝期待値一致）、`sentOk=true`（`fugubot1: B288LINE1 B288LINE2`）、`textPasteOk=true`、`imagePasteOk=true`、`draftPreserved=true`、`uploadNoticeSeen=true`（`[fugu] 一撃 upload… (109 bytes)`）、`clipboardRestoreOk=true`、`fuguErrors=0`
  - 復元: `FuguCore/config.yml` `6d54ac95…8340`・`server.properties` `24bc1b0b…be4e1`・`ops.json` `b61550b2…87a` 前後一致、lease 解放。
- **公式 Run2 PASS**: `docs/audits/2026-12-19-B-288-evidence/real-b288-run2/`（元 `20261219-204349-slot-2-p34392-chat-input-ui`・slot-2）
  - `pass=true` / **16/16 ステップ PASS** / 8,478ms / `fuguErrors=0` / `companionGateVerified=true` / `timedOut=false` / screenshots=3
  - metrics 同等（Run2 では失敗通知 `アップロードに失敗しました (ConnectException)` まで画面に表示）
  - 復元: `FuguCore/config.yml` `401d7833…3e223d`・`server.properties` `6dd5476b…b391`・`ops.json` `7ea86ea9…d088d` 前後一致、lease 解放。
- 検証スロットでは MediaGateway を起動していないためアップロードは `ConnectException` で失敗するが、これは本機能（Ctrl+V で画像読取→既存アップロード開始）の検証範囲外の環境要因。実 MediaGateway での成功は既存 U 経路と同一の `oneShotUpload`/`uploadNow` 経路を使用（既存 `MediaClientTest` 等で検証済み）。

## 6. 独立 Visual QA

- `gemini-4-neon-high`（harness_bus_call_agy・画像入力・Read-Only）が Run1/Run2 各 3 枚を目視。**PASS（P0=0/P1=0/P2=0/P3=2）**。
- 2 行表示と入力欄の上方向拡張、通常 Enter 後の 1 行正規化送信、Ctrl+V 画像時の下書き維持・`[fugu] 一撃 upload... (109 bytes)` 通知（Run2 は想定どおりの失敗通知まで）を確認。文字化け・見切れ・重大な重なり・ネオン表現なし。
- P3: Run1 `03-image-paste.png` が失敗通知前の中間状態で撮影（撮影タイミング差）、複数行時の右下ボタン直上に約 9px の暗い余白帯。
- 記録: `docs/audits/2026-12-19-B-288-visual-qa.md`

## 7. 未確認・限界

- 日本語 IME 変換中の Shift+Enter / Ctrl+V 挙動、マウス縦ドラッグで可視窓外の行選択、3 行以上の実機表示と長文時の折返し・HUD/右下ボタンとの重なりは未確認（静止画・単体範囲外）。
- 絵文字ピッカー・コマンドオートコンプリート・音声パネルは下端固定のままのため、複数行入力欄と重なり得る（A-3/A-4 の既知制限。位置追従は未実装）。
- 実 MediaGateway 稼働環境での画像アップロード成功・チャット内画像表示は未検証（開始通知・下書き維持まで確認）。
- U キー廃止に伴い、旧 U キー経由のクリップボード MediaSession テキストキャッシュは利用不可（Ctrl+V は画像または通常テキスト貼り付け）。J キーのファイル選択は従来どおり。
- 実クライアント Run2 は他レーンの `gui-client` 使用（19:51〜20:51 のリース）解放後に実行した（バックグラウンド待機）。検証枠は各 Run 終了時に SHA 復元・lease 解放済み。
- 既知環境依存 2 テスト（`PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`・`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`）は対象モジュール外。

## 8. 関連証跡

- 単体ログ: `docs/audits/2026-12-19-B-288-unit-test.log`
- 実装レポート: `docs/audits/2026-12-19-B-288-L1-impl-report.md`・`2026-12-19-B-288-L2-impl-report.md`
- パトロール: `docs/audits/2026-12-19-B-288-patrol-{A,B,C,D}.md`・`...-{A,C}-recheck.md`・`2026-12-19-B-288-patrol-summary.md`
- 実クライアント証跡: `docs/audits/2026-12-19-B-288-evidence/real-b288-run{1,2}/`
- Visual QA: `docs/audits/2026-12-19-B-288-visual-qa.md`
- 生ログ（gitignore 領域）: `distribution/spikes/evidence/real-client/20261219-195018-slot-3-p51632-chat-input-ui/`・`20261219-204349-slot-2-p34392-chat-input-ui/`

## 9. main 統合・統合後確認（2026-12-19）

- 作業ブランチ: コミット `4e39669b`（feat(B-288)・42 ファイル）。事前確認: main は `1a0f8f54`（B-289 等取り込み済み）まで進行、`merge-tree --write-tree` 競合なし（exit 0）、重複ファイルは B-289/B-243 系の `gacha/FuguGachaScreen.java`・`GachaNetworking.java` のみで本バッチ変更と非重複。
- `merge` リソース取得（lease `lease-8c1a6bc40a9c`）後、main worktree `C:\Users\12100f\Desktop\じさく` へ `git merge --no-ff feat/b288-chat-input-enhancements` 実行、競合なし・clean。
  - **main merge commit: `156351f9b8dd8e519cffc099d73e3e8a64c6bd12`**（pre-merge main `1a0f8f54`）
- 統合後 main 確認:
  - `:fugu-companion-fabric:compileClientBotJava`: **BUILD SUCCESSFUL**
  - `:fugu-companion-fabric:test`: 既知の main 既存事象 `PetBackAccessoryGeometryTest$WindingCheckingVertexConsumer` の初期化エラー 1 件（`com/mojang/blaze3d/vertex/VertexConsumer` 欠落・B-270 時と同一・本バッチ変更外）で失敗。B-288 ブランチ（統合前）では 86 suites / 610 tests 全 PASS、本バッチの変更ファイルは当該テストと無関係。他モジュール製品コード保護のため本バッチでは未修正。
  - 本ドキュメント更新・計画書 CLOSED 化・`docs/STATUS.md`/`NEXT-CONTEXT.md` 追記を main docs コミットで実施。merge リースは更新後に解放し、`lane-done` を実行。
- 本番・`pins.json`・秘密・実データ・人 OP 名・他レーン計画書は引き続き未接触。

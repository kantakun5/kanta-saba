# B-276: チャット入力ボタンのモノクロアイコン化（マイク＋ランダム顔）

- **状態**: `CLOSED PASS`（2026-12-19。`main` 統合 `0d39ff80`・統合コミット `3353e615`。詳細は [検証記録](../audits/2026-12-19-B-276-verification.md) / [Visual QA](../audits/2026-12-19-B-276-visual-qa.md)）
- **作成日**: 2026-12-19
- **関連**: [B-261-CHAT-VOICE-MESSAGES.md](./B-261-CHAT-VOICE-MESSAGES.md) / [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)
- **対象モジュール**: `fugu-companion-fabric`（`client` 描画・テスト）／`docs`
- **作業ブランチ / worktree**: `feat/b276-chat-button-icons` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b272-chat-button-icons`
- **保護境界**: 本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。他レーン（B-270 チャット AI・B-234b TV 等）の変更を削除・上書きしない。

---

## 1. 要望とゴール

### ユーザー要望
> 絵文字とボイスメッセのボタンが漢字一文字なのが悲しいので、ボイスをマイクの絵文字、絵文字をランダムの顔絵文字にするようにしてくれ。カラーじゃなくて、モノクロで良い。

### ゴール
1. チャット入力欄右の **ボイスメッセージボタン**（現状 `声`）を **モノクロのマイク・ピクトアイコン**にする。
2. 同 **絵文字ボタン**（現状 `絵`）を **モノクロの顔ピクトアイコン（複数種からランダム）**にする。
3. ボタンサイズ（22×12）・位置・クリック判定・ツールチップ・パネル類・レイアウトは不変。色は `McUiPalette.TEXT_PRIMARY` の単色（モノクロ）。
4. 単体テスト・実クライアント OpenGL スクリーンショット証跡・独立パトロール・Visual QA を PASS にする。

### 非ゴール
- レイアウト変更（`VoiceUiLayout` / `EmojiPickerLayout` の寸法定数・入力欄幅計算は変えない）。
- カラー絵文字・サーバー絵文字ピッカー・`DiscordEmoji` テクスチャ経由の画像には触らない。
- ツールチップ文言・録音/プレビュー/送信フロー・`/media` 仕様の変更。
- ゲームサーバー側・本番・KantaLab への反映。

---

## 2. 実装設計

### 2-1. 新規 `ChatInputIcons.java`（`fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/ChatInputIcons.java`）
- 8×8 ピクセルアートのモノクロアイコンを `#`（描画）／`.`（空白）の行文字列で定義し、`GuiGraphicsExtractor.fill(px, py, px+1, py+1, argb)` で 1px ずつ描画する（フォント非依存・色は呼び出し側指定の単色）。
- ボタン矩形内に中央寄せ: `ox = x + (width - 8) / 2`, `oy = y + (height - 8) / 2`（22×12 → 7px / 2px オフセット、従来の 8px 漢字グリフと同じ占有）。
- **マイクアイコン**（`MIC_ROWS`）: 8×8。丸みのあるカプセル型ヘッド＋左右保持アーム＋中央の短い支柱＋台座。
- **顔アイコン**（`FACE_ROWS`、5 種）: 8×8 の丸顔ベース＋表情違い。
  1. `SMILE`（1px 目＋カーブした笑顔口）
  2. `GRIN`（1px 目＋大きく口を開けた笑顔。口と下辺の間に余白）
  3. `WINK`（右目が横線のウインク）
  4. `SURPRISED`（2×2 目＋口あき）
  5. `TONGUE`（1px 目＋笑顔口＋舌出し）
- 公開 API（テスト可能・副作用なし）:
  - `int iconSize()` / `int faceCount()`
  - `String[] micRows()` / `String[] faceRows(int index)`（防御的コピーまたは不変）
  - `int pickFaceIndex(java.util.Random random)`（0..faceCount-1、`random` が null なら 0）
  - `void drawMic(GuiGraphicsExtractor g, int x, int y, int width, int height, int argb)`
  - `void drawFace(GuiGraphicsExtractor g, int faceIndex, int x, int y, int width, int height, int argb)`（index は剰余で正規化）
  - `int clampFaceIndex(int index)`

### 2-2. `ChatVoiceUi.java`（`drawVoiceButton`）
- `String label = "声"; ... g.text(font, ...)` を削除し、`ChatInputIcons.drawMic(g, button.x(), button.y(), button.width(), button.height(), McUiPalette.TEXT_PRIMARY);` に置換。
- ホバー/アクティブの背景色・アウトライン・ツールチップ「ボイスメッセージ（最大30秒）」は不変。

### 2-3. `ChatEmojiUi.java`（絵文字ボタン）
- クラスに `private static final java.util.Random FACE_RANDOM = new java.util.Random();` と `private static int chatButtonFaceIndex;` を追加。
- `onChatInit(...)` で `chatButtonFaceIndex = ChatInputIcons.pickFaceIndex(FACE_RANDOM);`（チャット画面を開くたびにランダム選択。画面表示中は固定でちらつかない）。
- `renderChatButton(...)`: `label = "絵"` の `g.text` を `ChatInputIcons.drawFace(g, chatButtonFaceIndex, btn.x(), btn.y(), btn.width(), btn.height(), McUiPalette.TEXT_PRIMARY);` に置換。
- テスト用フック: `public static int chatButtonFaceIndexForTest()`（現在選択中のインデックス）を追加。既存の `setPickerOpenForTest` 等は不変。
- ホバー/ピッカーオープン時の背景色・アウトライン・ツールチップ「サーバー絵文字ピッカー」は不変。

### 2-4. 意匠・デザインシステム適合
- 既存の石調ボタン（`McUiPalette.SLOT_TILE_BG` / `CARD_OUTLINE` / `TEXT_PRIMARY`）をそのまま使用し、ネオン・カラー絵文字は使わない。モノクロ単色ピクトで `/menu` 系のピクセル調に合わせる。
- 8×8 はボタン内側（20×10）に 1px の余白を確保でき、従来の漢字 1 文字と同じ視認サイズ。

### 2-5. テスト（新規 `ChatInputIconsTest.java`）
配置: `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/client/ChatInputIconsTest.java`
- マイク・全顔アイコンが 8×8・使用文字が `#` と `.` のみ・ `#` が十分あり空でないこと。
- ゴールデン行の完全一致（マイク＋全 5 顔の期待 8×8 文字列配列を固定し、意図しないピクセル変更を検出）。
- 顔 5 種がすべて互いに異なること（重複なし）。
- `pickFaceIndex(Random)` が範囲内で、固定 seed で決定的、複数 seed で複数種（全種）が出ること。`null` は 0。
- `clampFaceIndex` の境界（負・超過）・`faceRows` の剰余正規化・防御コピー・描画ガード。
- ソース契約: `ChatVoiceUi.drawVoiceButton` に `"声"` の描画が残っていないこと／`ChatInputIcons.drawMic`・`McUiPalette.TEXT_PRIMARY`・ボタン矩形引数を渡すこと、`ChatEmojiUi.renderChatButton` に `"絵"` の描画が残っていないこと／`drawFace`・`chatButtonFaceIndex`・`TEXT_PRIMARY`・矩形引数を渡すこと、`onChatInit` で `pickFaceIndex(FACE_RANDOM)` すること（モジュール相対のソース読取で実装）。

### 2-6. 検証計画（実施結果）
1. **単体テスト**: `:fugu-companion-fabric:test` 全件 **481 tests / 0 failures / 0 errors / 0 skipped**（`compileClientBotJava`・`writeClientBotLaunchSpec` も BUILD SUCCESSFUL）。変更は `fugu-companion-fabric` のみで `fugu-companion-client` 等は未変更のため対象外。注: worktree の `core.autocrlf=true` により既存 `B239FabricContractSourceTest` が未変更 `OnboardingNetworking.java` の CRLF で失敗する環境事象があるため、テスト実行時のみ同ファイルを LF 一時正規化（内容同一・コミットなし・実行後復元）して全件 PASS を確認（詳細は検証記録 §2）。
2. **実クライアント OpenGL 検証（採用: 軽量シナリオ `chat-buttons-ui`）**: `real-client-test.ps1 -Scenario chat-buttons-ui -Target <slot-2> -RequireCompanion` を **2 回連続 PASS**（`20261219-114307` / `20261219-114359`、各 `reportPass=true`・`fuguErrors=0`・Companion ゲート検証・復元 SHA 一致）。チャットを開いて `01-chat-buttons.png` 撮影→閉じて再オープン→`02-chat-buttons-reopen.png` 撮影の 2 枚＋両撮影成功・顔インデックス範囲内（0..4）で PASS（`report.json` に faceIndex 記録、Run 間で WINK→SMILE のランダム変化を確認）。録音/プレビュー/送信フローは本バッチで無変更のため、ゲートウェイを要する `chat-voice-ui` は実施せず、ボタン描画の実機証跡として本シナリオを採用した。
3. **独立パトロール 4 体**（`ember-patrol`×3＋`opencode-go/subq-savant-1.4-free#max`×1、Read-Only）: コード・テスト・証跡・並行レーン保持を確認（結果は検証記録 §4）。
4. **Visual QA**（`gemini-4-neon-high`、画像入力）: 最終 8 画像（Run1/Run2 フル＋右下ズーム）を目視し **PASS（P0=0/P1=0/P2=0/P3=2）**。
5. 検証記録・監査ログを `docs/audits/` に保存し、計画書を `CLOSED PASS` 化。`main` へ merge 後に `STATUS.md` / `NEXT-CONTEXT.md` を更新（ブランチ内では編集しない）。

---

## 3. 完了条件
- [x] ボイスボタンがモノクロのマイクアイコンになっている（`声` 非表示）
- [x] 絵文字ボタンがランダム選択のモノクロ顔アイコンになっている（`絵` 非表示、チャットを開くたびに選択）
- [x] `ChatInputIconsTest` 含む `fugu-companion-fabric` 単体テスト全 PASS（481 tests / 0 failures）
- [x] 実クライアント OpenGL `chat-buttons-ui` 2 回連続 PASS＋スクリーンショット証跡（`docs/audits/2026-12-19-B-276-evidence/`）
- [x] 独立パトロール 4 体 PASS、Visual QA PASS（P0/P1=0）
- [x] 検証記録・計画書 CLOSED・`main` 統合（`0d39ff80`）・`STATUS`/`NEXT-CONTEXT` 更新・保護対象非接触

## 4. 実装チャットへの依頼文
> B-276 の設計に従い、`fugu-companion-fabric` のチャット入力ボタン（ボイス＝マイク、絵文字＝ランダム顔）をモノクロ 8×8 ピクセルアイコン化してください。新規 `ChatInputIcons.java`、`ChatVoiceUi.java`・`ChatEmojiUi.java` の最小変更、`ChatInputIconsTest.java` を追加し、`fugu-companion-fabric` の単体テスト全件とコンパイルを確認して報告してください。他レーン変更を上書きしないよう編集前に対象ファイルを再読込してください（自己検証を完了扱いにしない）。

# B-288 独立パトロール C 再パトロール レポート（単体テスト・実クライアント検証シナリオ・配線）

- 日付: 2026-12-19
- 担当: B-288 独立パトロール C・再パトロール（Read-Only・自己検証禁止。Gradle/実クライアント/commit は実行せず、静的読取り・grep・PowerShell パーサのみ）
- 対象: `ChatInputUiBotScenario.java`、`FuguClientBotMod.java`（`chat-input-ui` 分岐）、`distribution/scripts/real-client-test.ps1` の B-288 追記部、`ChatMultilineTextTest.java`、`KeybindNoConflictTest.java`、`JukeboxKeybindDefaultsTest.java`、L1 実装（read-only 確認: `ChatMultilineText` / `ChatInputEnhancements` / `ChatScreenMixin` / `FuguCompanionClient`）。前回レポート `docs/audits/2026-12-19-B-288-patrol-C.md` および L2 レポート §6〜§7・L1 レポート §6 を基準に再評価
- 基準 HEAD: `acc21ffb790f4d675e413cafc8588068b10f21cc`（ブランチ `feat/b288-chat-input-enhancements`、未コミット差分を対象）

## 結論

**VERDICT: PASS**

### 件数集計

| 区分 | 件数 | 内訳 |
|---|---|---|
| P0 | 0 | — |
| P1 | 0 | 前回 C-P1-1 は解消（下記 §1） |
| P2 | 0 | 前回 C-P2-1 / C-P2-2 は解消。残存分は P3 へ格下げ（下記 §4） |
| P3 | 4 | C-R3-1〜4（いずれも非ブロッキングの残存限界） |

前回ブロッカー（P1=1）は解消され、新規の P0/P1 混入は認めない。残存 P3 はいずれも「壊れた実装でも PASS する」抜け道にはなっていない（false-FAIL 方向、または Visual QA・計画書上の受入範囲）ことを確認したため、P0/P1 への昇格はしない。

---

## §1 前回 [P1] C-P1-1 解消確認（Up/Down 列保持）

対象: `ChatInputUiBotScenario.java`

- [x] **期待値の完全一致化（旧緩条件の撤廃）**: 期待値はシナリオ側が文字列から独立に固定する。両行 9 文字＋改行 1 個（`LINE1`/`LINE2` は各 9 文字、63-66 行）から、行 2 末尾=19（`EXPECTED_END_CURSOR=MULTILINE_VALUE.length()`、73 行）、行 1 末尾=9（`EXPECTED_LINE1_END_CURSOR=LINE1.length()`、74 行）、途中列は行 2 col 5=15（`MID_CURSOR_LINE2=9+1+5`、75 行）→行 1 col 5=5（`EXPECTED_MID_UP_CURSOR=5`、76 行）。旧条件 `afterUp <= 9` および旧フィールド参照の残存はない（grep で確認、検証部は全て `!=` の即時例外形式）。
- [x] **開始位置の前提を必須化**: Up 送信前に `cursorBeforeUp == EXPECTED_END_CURSOR`（19）を検証し、ずれれば FAIL（484-494 行）。途中列も `setCursorPosition(15)` 後に読み戻して `==15` を必須とする（552-564 行）。
- [x] **末尾列の完全一致**: Up 後は正確に 9（508-516 行）、Down 後は正確に 19（536-542 行）。値不変も Up 側で検証する（504-507 行）。
- [x] **途中列の完全一致**: Up 後は正確に 5（588-596 行）、Down 後は正確に 15（617-623 行）。列を捨てるフォールバック（Up=行頭 0 / Down=末尾 19 等）では、末尾チェックを通っても途中列チェック（15→5→15）で必ず FAIL する。手計算でも、`ChatMultilineText.verticalCursorOffset`（`ChatMultilineText.java:193-208`、列保持＋短行クランプ）の定義どおり 19→9→19 / 15→5→15 となり、期待値と一致する。
- [x] **純ロジックとの二重照合**: `assertPureVerticalExpectations`（461-482 行）が 4 方向（19→Up→9、9→Down→19、15→Up→5、5→Down→15）を `ChatMultilineText.verticalCursorOffset` で照合し、シナリオ期待値と食い違えば FAIL とする。Up Press（486 行）と途中列 Setup（555 行）の両方で実行される。
- [x] **フラグ分離と PASS 必須化**: `cursorEndUpOk`（517 行）/ `cursorEndDownOk`（543 行）/ `cursorMidUpOk`（597 行）/ `cursorMidDownOk`（624 行）を個別に立て、`cursorUpOk` / `cursorDownOk` は途中列成功時のみ成立する（598・625 行）。`tickFinish` の PASS 条件（814-832 行）は 6 フラグ全てを必須とし、metrics にも実測 3 点＋各フラグを記録する（1234-1245 行）。各検証は不一致時に例外→FAIL レポートとなるため、フラグ未成立のまま PASS する経路はない。

## §2 前回 [P2] 対応確認

### C-P2-1 クリップボード保存/復元

対象: `backupClipboardOnce` / `restoreClipboardQuietly` / `verifyClipboardRestored`（899-1061 行）、PASS 条件（813・827 行）

- [x] **複数フレーバーの実データ複写**: 単一フレーバー優先を廃止し、画像（`BufferedImage` へ実体化コピー、925 行）・文字列（932 行）・ファイル一覧（`ArrayList` 複写、939 行）を全て複写する（919-940 行）。復元は複数フレーバー対応 `Transferable`（`SnapshotTransferable`、123-153 行）で全部戻す（980 行）。2 回目以降の複写は no-op のまま維持され（900-902 行）、合成内容を「原本」と誤認しない。呼出しは全ての書込みより前にある（テキスト側 707 行→710-713 行、画像側 740 行→749-751 行）。
- [x] **複写失敗時の空上書き防止**: `getContents` 例外（907-912 行）、フレーバー読取例外（941-947 行）、実体化可能フレーバー皆無（949-954 行）はいずれも「書込み前に例外で中断」となり、`clipboardSnapshotUsable` は立てない。復元側は usable でないスナップショットがある場合はクリップボードに触らず（969-974 行）、空文字での上書きは起きない。`clipboardBackupFailed` は metrics と失敗理由に記録される（849・1260 行）。
- [x] **復元後の一致検証と PASS ゲート**: 復元（977-981 行）後に再読取して照合する（993-1037 行）。文字列・ファイル一覧は完全一致、画像は寸法＋RGB ハッシュ一致（1039-1061 行、アルファはマスクで除外し OS 往復のアルファ落ちを許容する設計）。原本が空（null）の場合も検証対象とし、成功時のみ `clipboardRestoreOk=true` となる。`restoreClipboardQuietly()` は PASS 判定より前に実行され（813 行）、`clipboardRestoreOk` は PASS 条件に必須化された（827 行）。復元失敗・検証不一致では `reportPass` は立たない。
- [x] **内容の非ログ**: ログは例外クラス名のみ（988 行）・不一致の定型文のみ（984 行）で、metrics は件数と真理値のみ（1261-1263 行）。クリップボード内容自体は出力されないことを確認した。

### C-P2-2 複数行レイアウトのプログラム検証

対象: `tickInputLine1`（338-355 行）/ `tickVerifyMultiline`（371-443 行）、PASS 条件（815 行）

- [x] **単一行ベースライン**: 1 行入力時に高さがバニラ 12px（`BASE_WIDGET_HEIGHT_PX`）であることを必須検証する（346-352 行）。
- [x] **2 行時の高さ/Y 完全一致**: `ChatMultilineText.visibleRows` で可視行数が 2 であることを前提検証し（390-398 行、足りない画面では明示 FAIL）、期待高さ/Y と実測の完全一致を要求する（399-418 行）。さらに純ロジックに依存しない相対条件（高さが単一行より大きく、Y が上へ移動していること、419-429 行）でも担保するため、`syncLayout` が拡張しなければ（高さ 12 のまま等）必ず FAIL する。`layoutOk` は PASS 必須条件（815 行）で、metrics に単一行/複数行/期待値・実測を記録する（1246-1252 行）。
- [x] **実装との整合**: 製品側 `ChatInputEnhancements.syncLayout`（`ChatInputEnhancements.java:57-72`）は同一の `visibleRows` / `widgetY` / `widgetHeight` と同一の行高解決（189-194 行とシナリオ 884-889 行）を使うため、期待式と実測式は一致する。式自体の正しさは単体テスト（1 行 12px・3 行 30px・可視行数等、`ChatMultilineTextTest` 261-293 行）で独立に固定されている。

## §3 新規 P0/P1 混入の確認

- [x] **`report.json` / `summary.json` の構文**: Run1 で指摘された引用符欠落は修正済み（1223-1224 行に閉じ引用符あり）。`writeReport` 全体（1215-1305 行）を再点検し、`error` 行（1226 行）、文字列 metrics（1233・1254・1259 行）、steps/screenshots の各行は引用符付き、数値・真理値行は引用符なしで正しいことを確認。`escapeJson`（1369-1394 行）は `"` / `\` / 制御文字を処理する。`summary.json` は同一文字列を出力する（1302-1303 行）。ps1 側は UTF-8 で読み `pass==true` を要求する（`real-client-test.ps1:2876-2877`）ため期待と一致する。
- [x] **PASS 条件・スクショ 3 枚**: PASS 条件は全検証フラグ＋`fuguErrors==0`＋スクショ 3 枚の名前一致（814-832 行）。スクショは非同期書込み完了までフェーズが進まず（247-249 行、1182-1187 行）、書込み失敗は FAIL になる。3 枚の撮影箇所は 448・687・806 行。
- [x] **timeout / disconnect**: ハードタイムアウト 180s（62・239-242 行）、送信待ち 25s（78・656・679-682 行）、画像通知待ち 20s（79・764・798-801 行）はいずれも期限付きで、超過は例外→FAIL。`onDisconnect` は失敗扱い（267-273 行）で、正常終了時は `finished=true` を先に立てるため自己切断を誤検出しない（854 行、1156-1168 行）。失敗時も `failAndStop`（1131-1154 行）でクリップボード復元を試行してから FAIL レポートを書く。
- [x] **`FuguClientBotMod` 分岐**: `chat-input-ui` 分岐のみ追加（101-108 行、+8 行）し、`return` するため既定シナリオへのフォールスルーもなく、既存シナリオへの影響なし（`git diff acc21ffb` で確認）。
- [x] **`real-client-test.ps1`**: B-288 追記は `chat-input-ui` 用タイムアウト延長ブロック 4 行のみ（63-66 行、`git diff` で既存行不変を確認）。PowerShell パーサで構文エラー 0 件、全行 CRLF（CRLF=3020・lone LF=0）、BOM なしを本パトロールで再確認。全体 PASS は別途 `ReportPass`・exit code・非タイムアウト・Companion ゲート・サーバログのエラー 0 を要求するため（3004 行）、レポート単体の偽装では通らない。
- [x] **単体テストの実質と件数整合**: 本パトロールで静的集計したところ `fugu-companion-fabric/src/test` は **86 ファイル / `@Test` 610 件**で、指揮官報告（86 suites / 610 tests PASS）と完全一致する。対象は `ChatMultilineTextTest` **24 件**（前回 20 件から、L1 §6 の A-1 対応＝`horizontalStartAlwaysSatisfiesWindowInvariant` 329-340 行および境界テスト 3 件 218-256 行の追加分。A-1 の期待値変更 2→4 は不変条件テストで補強されており、緩めではない）/ `KeybindNoConflictTest` **8 件**（U 撤去のソース固定 306-337 行を追加し、J 維持も固定）/ `JukeboxKeybindDefaultsTest` **1 件**（U を一覧から除去するのみで、製品側の U 撤去と整合）。いずれもテストが実装に寄せて緩められた箇所は認めない。
- [x] **lang / mixins JSON**: `upload` キーの削除と `pick_file` の維持、`EditBoxMixin` / `MultilineChatAccessor` の登録は diff および JSON パース（本パトロールで実施）で確認済み。

## §4 残存指摘（P3・非ブロッキング）

### C-R3-1 [P3] クリップボード復元の残存限界（前回 C-P2-1 の残存分）

- 複写対象は画像・文字列・ファイル一覧の 3 フレーバーに限る。HTML/RTF 等の他のフレーバーだけを持つクリップボードでは「実体化可能フレーバー皆無」として書込み前に中断・FAIL となりデータは保全されるが、テキスト等と併記された他のフレーバーは復元されない（照合対象外のため `clipboardRestoreOk` は立つ）。影響は検証 PC の作業者のクリップボードに限る。
- 復元後の照合は同一 JVM の `Toolkit` クリップボード経由の再読取であり、OS 側の独立した読取（別プロセス）ではない。またプロセスが外部から kill された場合は復元自体が走らない（bot ハードタイムアウト 180s < ps1 300s のため通常の失敗経路では復元される）。

### C-R3-2 [P3] スクショのバイト数と描画内容はプログラム検証の外（前回 C-P3-1 / C-P2-2 の残存分）

- `hasScreenshot` は名前のみを確認し `bytes > 0` は PASS 条件に入っていない（ただし書込み完了前にフェーズは進まず、書込み失敗は全体 FAIL になるため空白ファイル PASS の余地は小さい）。
- レイアウト検証はウィジェット矩形の完全一致までであり、文字グリフ自体の描画（両行が読める形で出ていること）はスクリーンショット実見（独立 Visual QA）が担う。

### C-R3-3 [P3] 画像貼り付けの検証範囲はアップロード開始通知まで（前回 C-P3-2、計画書どおり）

- 「一撃 upload… (N bytes)」等の開始通知と下書き不変までを検証し、ゲートウェイへの token/upload/`/media complete` の成否は見ない。既存経路は無変更であり、計画書の受入範囲として妥当な限界として記録する（再評価しても昇格しない）。

### C-R3-4 [P3] ソース文字列契約テストと未カバー操作（前回 C-P3-3 / C-P3-4 の残存分）

- `KeybindNoConflictTest` / `ChatMultilineTextTest` のソース契約は識別子名ベースであり、別名での再導入やコメント内文字列をすり抜ける（回帰検出の弱さに限る）。
- `ChatInputEnhancements` / `pasteClipboardImageFromChat` には直接の単体テストがなく、Shift+Enter・Up/Down・Ctrl+V の統合証拠は実クライアントシナリオが担う。カーソル検証の厳密化（§1）により前回ほどの弱さは解消したが、クリック/ドラッグ/ダブルクリック/IME 等の実機操作は依然として踏まない（座標変換の純ロジックは単体テストで固定済み）。

## §5 未確認・限界

- 本パトロールは指示により Gradle・実クライアントを実行していない。指揮官報告の「実クライアント Run1 PASS（reportPass=True、3 screenshots、fuguErrors=0）」と「単体テスト 86 suites / 610 tests PASS」は前提として記録し、件数（86 / 610 / 24 / 8 / 1）は静的集計で一致を確認したにとどまる。§1〜§2 の厳密化（途中列・レイアウト・クリップボードゲート）を含む現行版での実機 2 回連続 PASS とスクリーンショット 3 枚の実見た目は指揮官の実機実行と独立 Visual QA が担う範囲であり、本パトロールでは未確認である。
- 基準 HEAD `acc21ffb` に対する未コミット差分が対象であり、統合コミット後の再確認は範囲外。
- クリップボードの一時的ロックへのリトライはなく、同一 PC での slot-2/slot-3 並行実行時は OS クリップボードを共有するため干渉しうる（前回レポートの限界を踏襲する）。

## 完了条件との関係

計画書 §5 の本パトロール担当範囲では、前回 FAIL の要因であった C-P1-1 が解消され、C-P2-1 / C-P2-2 も解消（残存分は P3）を確認した。単体テスト全件（610 件・静的集計で整合）・`chat-input-ui` 配線・U キー撤去/J 維持の固定も維持されている。残る完了手順は指揮官による現行版の実クライアント 2 回連続 PASS と独立 Visual QA の合格であり、順序としてはそれらが最終ゲートとなる。

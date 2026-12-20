# B-288 独立パトロール総括（複数行入力・Ctrl+V 画像貼り付け・U キー廃止）

- 日付: 2026-12-19
- ブランチ: `feat/b288-chat-input-enhancements`、基準 main `acc21ffb`
- 体制: A/B/C = `ember-patrol`（Muse Ember 1.1 Max・独立 Read-Only）、D = Savant 1.4 Free Max（`opencode-go/subq-savant-1.4-free#max`・general サブエージェント）。各パトロールは変更ファイル・計画書・関連設計節に限定して監査し、自身のレポートのみ作成。Gradle・実クライアント・git commit は未実行。
- 対象正本: `docs/batches/B-288-CHAT-INPUT-MULTILINE-AND-IMAGE-PASTE.md`（SHA-256 `A1AB6C34A349378E8465AECDCD525C282F304E622025FC383F8B40FC4B5981A0`）
- 指揮官検証: `:fugu-companion-fabric:test` **86 suites / 610 tests / failures=0 / errors=0**（`ChatMultilineTextTest` 24 件）、`:fugu-companion-fabric:compileClientBotJava` PASS、実クライアント `chat-input-ui -RequireCompanion` 2 回連続 PASS、Visual QA PASS。

## 判定推移（P0 / P1 / P2 / P3）

| 観点 | 初回 | 再・最終 |
|---|---|---|
| A: 複数行入力・`ChatMultilineText` 純ロジック・`EditBoxMixin` 描画/座標 | FAIL（0/1/3/6） | **PASS（0/0/3/5）** `2026-12-19-B-288-patrol-A-recheck.md` |
| B: 入力配線（Shift+Enter/Up/Down）・Ctrl+V 画像貼り付け・U キー廃止・既存機能回帰 | **PASS（0/0/0/2）** | — |
| C: 単体テスト・実クライアント `chat-input-ui` シナリオ・配線 | FAIL（0/1/2/4） | **PASS（0/0/0/4）** `2026-12-19-B-288-patrol-C-recheck.md` |
| D: 計画遵守・保護・横断整合・統合リスク | **PASS（0/0/3/5）** | — |

全観点 **P0=0 / P1=0**。

## P1 指摘と解消

| 指摘 | 内容 | 解消 |
|---|---|---|
| A-1 | `ChatMultilineText.horizontalStart` の終端 `floorToBoundary` がサロゲート境界で横スクロール窓を内幅超過させ、絵文字を含む長行でカーソルが描画されない（テストが超過値 `2` を固定） | `ceilToBoundary` 化・契約 Javadoc・不変条件テスト追加・期待値 `4` 修正（`ChatMultilineTextTest` 20→24 件）。再確認 PASS |
| C-1 | `ChatInputUiBotScenario` の Up 検証 `afterUp <= 9` が列保持を担保せず、行頭/別位置フォールバックでも PASS しうる | 19→9→19 の完全一致・前提 `beforeUp==19`・途中列 15→5→15・`verticalCursorOffset` 照合・フラグ分離を必須化。併せてクリップボード全フレーバー復元検証・複数行レイアウト高さ/Y 検証を追加。再確認 PASS |

## 修正中の主な P2/P3（残存・非ブロッキング）

- A-2: マウス縦ドラッグで可視窓外の行を選択できない。
- A-3: 複数行中は Up/Down が絵文字/コマンド候補 cycling より優先（端・単一行は従来経路）。計画書/レポートに制限明記。
- A-4: 絵文字ピッカー/オートコンプリート/音声パネルは下端固定のため複数行入力欄と重なり得る（位置追従未実装）。
- A-5〜A-10 ほか P3（bordered/centered 前提、列=UTF-16 単位、カーソル 1px 差、未カバー境界等）。
- C 残存 P3: クリップボード 3 フレーバー外・外部 kill 限界、スクショ内容は Visual QA 依存、画像は開始通知まで、ソース文字列契約の弱さ等。
- D: D-1（unit-test.log 未作成→指揮官が実行・保存で解消）、D-2（レポートの件数/追記の古さ→最終値は検証記録に明記）、D-3（ポップアップ重なり→上記既知制限）、D-4〜D-8（`docs/ops` の旧 U 表記→`VISUAL-CHECKS.md`・`MEDIA-GATEWAY-PLAYIT.md`・`S9-MEDIA-SMOKE.md` を Ctrl+V へ更新、他は記録のみ）。
- 修正後に実クライアント公式 Run1・Run2 を再実行し **2 回連続 PASS**、Visual QA **PASS（P0=0/P1=0/P2=0/P3=2）**を確認済み。

## 証跡一覧

- 個別: `2026-12-19-B-288-patrol-{A,B,C,D}.md`、`2026-12-19-B-288-patrol-{A,C}-recheck.md`
- 単体ログ: `docs/audits/2026-12-19-B-288-unit-test.log`
- 実クライアント証跡: `docs/audits/2026-12-19-B-288-evidence/real-b288-run{1,2}/`
- Visual QA: `docs/audits/2026-12-19-B-288-visual-qa.md`
- 総合: `docs/audits/2026-12-19-B-288-verification.md`

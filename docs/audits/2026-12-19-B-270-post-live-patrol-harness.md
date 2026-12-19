# B-270 ポストライブ独立検証（ハーネス・証跡差分）

- 日付: 2026-12-19
- 担当: B-270 ポストライブ独立検証（ハーネス・証跡差分）・独立 Read-Only（自己検証禁止）
- 対象: 修正3件後の `distribution/live-test/scenarios/b270-chat-ai.mjs`、`fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/ChatAiUiBotScenario.java`、`distribution/scripts/real-client-test.ps1` の B-270 追記部、証跡一式（live Run1/Run2・実クライアント Run1/Run2・Visual QA・`unit-test.log`）
- 基準 HEAD: `70a8e7cfc72764e7f2dbea9667efaadfc6654f0e`（`feat/b270-chat-ai`）。ただし `docs/audits/2026-12-19-B-270-unit-test.log` は作業ツリーで修正済み（未コミット）、`docs/audits/2026-12-19-B-270-evidence/` と `docs/audits/2026-12-19-B-270-visual-qa.md` は未追跡。本検証は作業ツリーの実ファイルに対して行った
- 正本 SHA-256（実測＝Dot 判定票3 `docs/audits/2026-12-19-B-270-dot-audit-3.md` の修正版採用値と完全一致）:
  - `docs/batches/B-270-CHAT-AI-ASSISTANT.md` = `DF6F347A7504F4D108F92C92044F8F6FF7A91BABC84EF8BC54FE8F42698693CF`
  - `docs/audits/2026-12-19-B-270-chat-ai-design.md` = `93C646DE10BDCEBC9038578C1CC7E74A399F9A5036DA9B77C6E723BCB51863A0`
  - `docs/audits/2026-12-19-B-270-chat-ai-additional-design.md` = `3FEE2F0BB559A18DFAB35F39EAE7D4B349A87025CBC8E0379D51C215B37F1C67`
- 実施範囲: 静的読取り・grep・JSON/Python 検証・PNG ヘッダ検証・`node --check`・PowerShell パーサのみ。Git commit・Gradle・ライブ/実クライアント実行はしていない（制約どおり）。正本3文書・製品コード・他レポートは編集していない（本ファイルのみ新規作成）

## 結論

**VERDICT: PASS**

**P0=0 / P1=0**（残存 P2=1〈承認事項〉 / P3=7）

修正3件（`5d280132` payloadOf 復号化、`a32edf80` 実ブロック判定＋履歴トークン検査、`70a8e7cf` 参照ベース新着検出）は構造上正しく、独立実行した `node --check` も PASS。live Run1/Run2・実クライアント Run1/Run2 の証跡は相互整合し（時刻連続性・件数・バイト数・ハッシュ復元・埋込レポート一致）、秘密・実 API・人 OP 名の混入はない。新規 P0/P1 は検出していない。残存 P2 は Patrol D 再パトロール R-1 の未実施範囲（単体テスト代替の承認記録が残る件）であり、ハーネス欠陥ではない。

---

## 1. `b270-chat-ai.mjs`（修正 `5d280132` / `a32edf80`）

### payloadOf の復号ビュー（`:321-343`）

- `JSON.parse(raw)` し `messages[].content`（文字列／parts 配列の `text`）を `"\n"` 連結する。生 JSON を保持する `payloadText` はモック受信時（`:146`）にのみ格納され、参照は `payloadOf` 内部（`:322`）だけ。行頭アンカー regex が壊れた真因（JSON エスケープ `\n`）は解消される構造である。
- 利用箇所は全て復号ビュー経由で、取りこぼしなし: step 6（`:798`）、step 8（`:860`・`:876`）、step 9（`:907`）、step 11（`:1023`）、step 17（`:1307`）。step 13c（`:1119-1196`）はペイロード検査を行わず（モック件数＋拒否文言の観測のみ）、`payloadOf` を要しないため問題なし。生 JSON 前提の残存参照は grep で確認した範囲では無い（`payloadText` 直接参照は定義と `payloadOf` 内のみ）。
- 独立実行: `node --check distribution/live-test/scenarios/b270-chat-ai.mjs` → **exit 0（PASS）**。

### 実ブロック判定と安全ルール文言（step 6/9/17）

- 製品側の固定安全ルール（`ChatPromptBuilder.java:231,234`）は `<player_data>` を2回リテラル言及するが**閉じタグ `</player_data>` を含まない**。実ブロックはプロンプト構築時のみ `<player_data>\n…\n</player_data>`（同 `:100`、空ならブロック自体が出ない）で付く。よって step 17 のペア判定 `/<player_data>([\s\S]*?)<\/player_data>/`（`:1313`）は外部相当（`personal-data:false`）で安全ルール言及だけでは誤反応せず、実ブロックが送出されれば閉じタグにより確実に検出する。step 6（`:802`）・step 9（`:912`）も同基準。
- ただし非貪欲マッチは安全ルール中の最初の `<player_data>` から実ブロックの閉じタグまでを捕捉するため、捕捉範囲が実ブロックより広い（安全ルール残部＋人格メッセージを含む）。現行の固定文言ではその範囲にハンター行形式や所持金見出しは現れないため実害はないが、将来の文言変更で偽陽性化しうる（→ P3-1）。
- 履歴トークン検査（step 17、`:1319` / `:1326`）: `/MOCKANSWER-\d+/` は過去の合成回答（モック応答は全件トークン付き）だけに現れるため、履歴送信の間接証拠として有効。固定文言・質問文・人格センチネルに同パターンは無く偽陽性しない。製品側も外部経路では履歴メッセージ自体を構築しない（`ChatPromptBuilder.java:110-117` はローカル経路のみ）。ユーザー発話ターンのみの履歴漏洩はこの検査では捉えられないが、構築側条件と単体テストで担保される（→ P3-2）。

## 2. `ChatAiUiBotScenario.java`（修正 `70a8e7cf`）

- ベースラインは送信直前に `newestMessage(client)`（最新＝index 0 の参照、`:697-710`）で取得され（Q2 `:392`、Q3 `:461`、docs `:516`）、`chatStringsNewerThan`（`:718-740`）が index 0 からベースライン参照一致で exclusive に停止するまで収集する。旧方式（件数スライス `[baseline, size)`）は最新先頭順リストでは古い後尾を読んでいたため、真因修正として正しい（L5 レポート §12 と一致）。
- 端ケース: ベースライン null（履歴空）時は全件収集、ベースラインがトリムで消えた場合は末尾まで収集する設計だが、Q2/Q3/docs の送信時点では同意フロー分すでに履歴があり（null にはならない）、メッセージ総数もトリム上限（100件）に遠く及ばないため実害なし。全走査版 `chatStrings` は同意ガイド／grant 完了検出用に残置されている（`:742-763`）。
- PASS ゲート（`:577-588`）: 遅いモックで段階語2種以上（`MIN_SLOW_STAGE_KEYWORDS=2`、`:74`）、速いモックで回答が8秒以内（`FAST_ANSWER_BUDGET_MS`、`:77`）、docs・同意・`mockRequests>=1`・`fuguErrors==0`・スクショ6枚（`EXPECTED_SCREENSHOTS=6`、`:69`）を全て要求する。実証跡と整合する（次節）。
- `real-client-test.ps1` の B-270 追記部（`:56` TimeoutSec=420、`:1999-2017` 設定バックアップ登録、`:2252-2317` モック向け書換え）は独立に PowerShell パーサで確認し **エラー0**。復元は既存 ConfigItems 機構に乗り、summary の `configByteMatch=True` が両 Run で証明している。`git diff a32edf80 HEAD -- b270-chat-ai.mjs` は0行のため、live 証跡は現行 mjs に対応する。

## 3. 証跡の真正性・整合（ファイル読取りによる独立検証）

### 2-Bot ライブ Run1/Run2（`live-b270-run1.json` / `live-b270-run2.json`）

- 両方とも `pass=true`、steps **23件すべて `pass=true`**（0–13、13b、13c、14–20）、`fuguOrViaErrorCount=0`、`shotErrors=[]`（0件）、`newErrorCount=1` は両 Run とも FuguProposalBridge の DEVELOPMENT shared secret 警告1行のみ（`fuguOrVia=false`、既知の検証専用警告）。
- 時刻連続性: Run1 `2026-12-19T09:05:11.547Z`–`09:18:16.959Z`（785,412ms）、Run2 `09:19:00.761Z`–`09:32:05.472Z`（784,711ms）。Run1 終了から Run2 開始まで約44秒で重ならず連続実行。ハッシュ系は両 Run とも `configByteMatch=true`・`opsJsonMatch=true`・`propertiesByteMatch=true`、lease ID は相異。
- notes の実値が両 Run で独立に一致傾向を示す（コピーではない）: ハンター検査 `combatHunter=true jobsHunter=true coordSentinel=false uuid=false`（`freeItemSeeded=false` のため自由文アイテムは未成立・スキップとして正直に記録）、外部検査 `hasPersonaSentinel/hasPlayerDataBlock/hasHistoryToken/hasBotName/hasUuid` 全て false、`identityRequested=true`、アクションバー `[AI]` 0件・空0件（run1 bot1 合計2件は他プラグイン分、run2 は0件）、モック `requests=25 completed=24`。step 6 は `hasPlayerDataBlock=true` かつ所持金が実ブロック範囲外で PASS しており、`19ce8efb`（必要カテゴリ限定）が検証スロットの JAR に効いていることと整合する。
- live ショット2枚はバイト同一（34,893 bytes、SHA-256 先頭 `fa566fc7a6fc7b90`、1280×720 PNG）。Run1 枚を実画像読取で確認したところ、平坦な空＋末尾チャット行（`MOCKANSWER-25` で終わる）であり、`requests=25` と一致する決定的なヘッドレス描画として説明可能で、捏造の形跡とはみなさない（JSON 側は同一ではない）。

### 実クライアント Run1/Run2（`real-b270-run1/`・`real-b270-run2/`）

- 両 Run とも `report.json`: `pass=true` / `status=PASS` / `fuguErrors=0` / steps **21件すべて PASS** / スクショ6件。`summary.json`: `pass=true`・`reportPass=true`・`requireCompanion=true`・`companionGateVerified=true`（`gateEnabled=True configureAccepted=True legacyFailOpen=False`）・`serverFuguErrorCount=0`・`restore.configByteMatch=true`（両 Run、SHA 前後一致）。
- summary に埋め込まれた report は `report.json` と完全一致（両 Run とも Python で辞書一致を確認）。スクショ6枚×2 Run は全て実在し、PNG マジック・寸法（1084×720）・report 記載バイト数と実ファイル長が全件一致。連番逆転（実行順は fast→docs だがファイルは `06-fast-answer` が先に撮影記録、`05-docs` 後）はコード（`:501` / `:546`）と一致し、Visual QA の V-3 注記どおり。
- metrics: `mockRequests=2`（同意なし Q1 は0件のまま、slow/fast の2件のみ）、`slowStageCount=2`、fast 回答 `fastElapsedMs=102`（Run1）/ `100`（Run2）で8秒ゲートを大幅に下回る。時刻は Run1 開始 `09:36:46.971Z`（summary botJoined `09:36:51Z`）–終了 `09:38:15Z`、Run2 開始 `09:38:48.481Z`–`09:40:18Z` と連続（gap 約38秒）。

### Visual QA（`docs/audits/2026-12-19-B-270-visual-qa.md`）

- 結論 **PASS（P0=0/P1=0/P2=0/P3=4）**、画像モデル `gemini-4-neon-high` が12枚全てを目視。所見（同意ガイド4ボタン・段階2行→`[フグAI]` 回答・docs 18項目・fast 即応・アクションバー空）は report の steps/metrics・実ファイルと矛盾しない。V-2（Run2 の 03 枚に段階1行のみ、次枚で2行目確認）は撮影タイミング差として正直に記載され、欠陥扱いしない判断も妥当。未確認事項（アニメーション・ホバー・他ボタン・GUI スケール・アクションバー有効時）は明記されている。

### 単体テスト証跡（`docs/audits/2026-12-19-B-270-unit-test.log`、作業ツリー版）

- 最終サマリ: chat-ai **34 suites / 361 tests / failures=0 / errors=0 / skipped=1**（`KnowledgeBaseTest.symlinkedExternalFileFallsBack` の Windows symlink 制約）、companion-fabric **78 suites / 514 tests / 0 fail**、`compileClientBotJava` 成功、JAR **426,946 bytes / SHA-256 `A959A1DB…C63A6`**・クラス149・knowledge 18本＋README・`BOT_HITS=0`。
- 実値との静的突合（Gradle 再実行なし）: 隔離ビルド先（`%LOCALAPPDATA%\Temp\fugu-build\wt-b270-chat-ai-e564676b`）のテスト XML 合計が chat-ai 361件・companion 514件（failures/errors とも0、skipped 1）で一致し、JAR 実ファイルも 426,946 bytes / 同一 SHA-256、エントリに `plugin.yml`・`config.yml`・knowledge 18本＋README（ディレクトリエントリ含め20件）・`.class` 149件を確認。Patrol D R-2（旧ログ 357件とのズレ）と R-7（jar 長さ欠落）は作業ツリー版で解消されている。但し HEAD コミット版のログは旧値（357件 / `7A61E4C1…`）のまま未更新（→ P3-7）。

### 秘密・個人情報の非混入

- 証跡 JSON 全体を走査: 人 OP 名5名 **0件**、UUID 様式 **0件**、同意 nonce 値（`consent grant <値>` パターン）**0件**、`MOCKANSWER-\d+` トークン値 **0件**（件数・真偽フラグのみ）、`sk-`・Bearer・api-key・password **0件**。`secret` のヒット4件は ProposalBridge 警告文言のみ、`nonce` のヒットはステップ名の文言のみ。出現するユーザー名は合成 `fugubot1` / `fugubot2` のみ。live ショット・実クライアント画像の画面文言も合成モック表示範囲内（ループバック URL・モックモデル名）である。

## 4. 残作業記録の正直さと設計 §7.3/§7.4・完了条件の残ギャップ

- 未検査範囲は隠蔽なく明記されている: L5 レポート §3・§9（`docs/audits/2026-12-19-B-270-L5-impl-report.md:59,125-126`）、`ChatAiUiBotScenario.java:60-64` の Javadoc、Patrol D 再パトロール R-1。本検証でも単体テスト側の代替根拠の存在を静的に確認した（東京02:00境界 `ChatRateLimiterTest.java:201`・受理時固定 `ChatAiServiceTest.java:781`・`UNKNOWN_PENDING` と再起動相当 `BudgetLedgerTest.java:182-` / `RequestLedgerTest.java:247,307`・`ActionBarLeaseTest` 存在）。
- 設計 §7.3 の各項は step 2/3/6/7/8/9/11/12/13b/13c/14/15/17/19 でカバーされるが、§7.3-9 の「02:00跨ぎ・DB再起動」の実時間 live 確認、日次上限の到達、全体同時3件目拒否は未実施。§7.4(b) Core 不在・旧 API 構成の実クライアント分離も未実施（既定チャットのみ契約＋単体委譲）。計画 §6（`docs/batches/B-270-CHAT-AI-ASSISTANT.md:125`）の「ライブ検証で02:00跨ぎ…を確認」はライブ証跡だけでは満たされず、単体代替の明示承認が責任者に残る（→ P2-1）。加えて step 9 の自由文アイテム・センチネルは両 Run とも `freeItemSeeded=false` で不成立（notes 明記、単体委譲）。

## 5. 指摘（重大度順）

### P2

**[P2-1] ライブ未実施範囲の承認記録が残っている（Patrol D R-1 の残存・ハーネス欠陥ではない）**
- 対象: `b270-chat-ai.mjs` / `ChatAiUiBotScenario.java` / 計画 §6・設計 §7.3-9/§7.4(b)
- 内容: ①02:00跨ぎの実時間確認 ②DB 再起動の往復確認 ③予算台帳 `CONFIRMED`/`UNKNOWN_PENDING` 内部状態の live 観測（13b は自動再送なし＋復旧の間接確認まで）④同時3件目（全体上限2）の拒否 ⑤Core 不在・旧 API 構成の実クライアント検証 ⑥自由文アイテム・センチネルの live 成立（両 Run とも未投入）。
- 影響: 計画 §6 の完了条件は「ライブ証跡」だけでは閉じず、単体テスト代替（上記4章で存在確認）の可否を責任者が承認して記録する必要がある。L5 レポート・Javadoc・Visual QA/Patrol D 記録には正直に残されており、隠蔽はないため本検証の PASS を阻害しない。
- 対応案: 統合時に検証記録へ代替範囲と承認を明記する（→ P3-7と合わせて完了記録で処理）か、別承認枠で追加検証する。

### P3

**[P3-1] `pdMatch` の捕捉開始点が安全ルールのリテラル言及側にある**
- `b270-chat-ai.mjs:802,912,1313` の非貪欲マッチは安全ルールの最初の `<player_data>` から実ブロック閉じタグまでを捕捉する。現行固定文言では偽陽性しない（§1参照）が、`<player_data>\n` 始点アンカーに寄せると実ブロックと厳密に対応する。次回ハーネス編集時の堅牢化推奨。

**[P3-2] `payloadOf` の parse 失敗時フォールバックと履歴トークン検査の間接性**
- `b270-chat-ai.mjs:340-342`: parse 不能時は生 JSON を返し、行頭 regex が再び不一致になる（製品クライアントは常に有効 JSON を送るため到達しない防御コード）。step 17 の履歴検査は assistant トークンの代理であり、ユーザー発話のみの履歴漏洩は検出できない（構築側条件・単体で担保）。

**[P3-3] step 13c の拒否文言は任意・時間余裕が約9秒（Patrol D R-4/R-5 残存）**
- `b270-chat-ai.mjs:1175-1184`: ハードゲートは「再質問がモックへ届かない」ことであり、拒否文言の有無は notes 記録のみ（両 Run とも `refusalLineSeen=true`）。極端に遅い環境では bot1 の20秒遅延内に再質問が間に合わず偽 FAIL し得るフレーク余地が残る。

**[P3-4] step 10 再参加後に `bot1Ended` が戻らない（Patrol D R-3 残存）**
- `b270-chat-ai.mjs:961-965` の再参加で `bot1Ended=false` への復帰がないため、直後の `finally`（`:1429-1432`）の revoke/clear がスキップされ得る。step 14 の再参加（`:1207`）でリセットされるため実害は軽微。

**[P3-5] fast ゲート8秒は即応性の判別として緩い（Patrol D R-6 残存）**
- `ChatAiUiBotScenario.java:77`: slow モック自体が3秒であり、8秒予算では「速さ」を厳密には証明しない。ただし実測 `fastElapsedMs=100/102` が証跡に残っており、観測値としては即応を十分示している。

**[P3-6] `findGrantStyle` のコメントと走査方向の不一致（軽微・既存）**
- `ChatAiUiBotScenario.java:774-787`: Javadoc は「Newest」とあるが走査は古い側（末尾）からで最古の一致を返す。本フローでは同意ガイドは1回だけ提示されるため実害なし。

**[P3-7] 統合時の記録完結（新規確認）**
- Visual QA（`:47`）が参照する `docs/audits/2026-12-19-B-270-verification.md` が作業ツリーに存在しない。基準 HEAD では単体ログが旧値（357件）で、証跡・Visual QA・最終ログが未コミット。正本 `STATUS.md:48` / `NEXT-CONTEXT.md:20` の B-270「着工保留」表記と計画 §6 のチェックボックスも未更新（作業ブランチでは編集禁止ルールどおり未接触）。統合コミット時に検証記録の新設・証跡一式の取り込み・正本更新を一括で行うこと。

## 6. 未確認・限界

1. ライブ（2-Bot）・実クライアント OpenGL は再実行していない（禁止）。実行時挙動は保存証跡とコードの静的整合で確認した範囲に限る。
2. Gradle は再実行していない。単体テスト件数・JAR は隔離ビルド先の XML/実ファイルとの静的突合に依拠する。
3. 実クライアントのスクリーンショット12枚は Visual QA（画像入力モデル）が目視済みであり、本検証ではファイル実在・PNG 寸法・バイト数・report 突合までを確認した（画像内容の再目視は live Run1 ショット1枚のみ実施）。
4. 02:00跨ぎ・DB再起動復旧・予算台帳内部状態・同時3件目・Core 不在構成・自由文アイテム live 成立は未検査（P2-1）。単体テスト代替の妥当性判断は責任者の承認事項であり、本検証は代替テストの存在と PASS 記録（XML）までを確認したに留まる。
5. アクションバー仲裁ケース（既存他 owner・世代切替・30秒境界等）は本検証範囲外であり、既定チャットのみ契約の遵守（live step 20・Visual QA でバー空を確認）までを確認した。
6. `KnowledgeBaseTest.symlinkedExternalFileFallsBack` は Windows 制約で skipped のまま（symlink 挙動は本 PC 未実証、既知）。

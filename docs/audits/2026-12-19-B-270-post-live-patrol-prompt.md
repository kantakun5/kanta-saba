# B-270 ポストライブ独立検証（プロンプト修正・L2 差分）報告書

- 日付: 2026-12-19
- 担当: B-270 ポストライブ独立検証（プロンプト修正・L2 差分）担当・独立 Read-Only（自己検証禁止、Git commit / Gradle / ライブ実行なし）
- 対象: `fugu-chat-ai/src/main/java/dev/fugu/chatai/prompt/ChatPromptBuilder.java` 全体、`ChatPromptBuilderTest.java`、`ChatAiService.java` の 4 引数 build 呼出と `neededCategoriesFor`、修正コミット `19ce8efb`、差分 `f412e354..HEAD -- fugu-chat-ai`、`docs/audits/2026-12-19-B-270-unit-test.log` 末尾サマリ
- 基準 HEAD: `70a8e7cfc72764e7f2dbea9667efaadfc6654f0e`（`feat/b270-chat-ai`）。プロンプト修正コミット `19ce8efba67884108dfdb4d19c0767fa16e289c5` を含む。
- 正本 SHA-256（`docs/audits/2026-12-19-B-270-dot-audit-3.md:20-26` の revised 採用値と実測ハッシュが一致）:
  - `docs/batches/B-270-CHAT-AI-ASSISTANT.md` = `DF6F347A7504F4D108F92C92044F8F6FF7A91BABC84EF8BC54FE8F42698693CF`
  - `docs/audits/2026-12-19-B-270-chat-ai-design.md` = `93C646DE10BDCEBC9038578C1CC7E74A399F9A5036DA9B77C6E723BCB51863A0`
  - `docs/audits/2026-12-19-B-270-chat-ai-additional-design.md` = `3FEE2F0BB559A18DFAB35F39EAE7D4B349A87025CBC8E0379D51C215B37F1C67`
  - `docs/audits/2026-12-19-B-270-dot-audit-3.md` = `6E4E91DD74157304C684CB09FFCEC40BFD54465D631212FCD42D8783D5A62A0D`

## 結論

**VERDICT: PASS**

`P0=0 / P1=0 / P2=0 / P3=2`（本検証範囲の新規指摘。下記 P3 2 件のみ。前回パトロール B の残存指摘は本差分で再評価対象外であり、知識タイトル上限（B-17）等は差分外で不変）

ライブ検出バグは正しく修正されている。`LOCAL_VERIFIED` でも `neededCategories` のみが描画対象となり、null/空では `<player_data>` ブロック自体が出ず、EXTERNAL の「承認∩必要」は不変である。安全ルール先頭・人格後段・履歴配置・知識上限・閉じタグ無効化・切詰めに退行は認められない。新規回帰テストは実質を備え、テストの緩めは認められない（2 件の適応変更は契約変更への追随であり、むしろ強化側）。

## 確認根拠

### 1. LOCAL_VERIFIED の必要カテゴリ限定（重点 1）

- `ChatPromptBuilder.java:148-159`: LOCAL 分岐が旧 `allCategories()` を廃し、`neededCategories`（null→空）をそのまま `formatForModel(LOCAL_VERIFIED, Set.of(), needed)` へ渡す。空なら即 `""` を返し（`:152-156`）、呼出側 `:99-101` が空文字列では `<player_data>` ブロックを追加しない。未使用になった `allCategories()` と `EnumSet` import は差分で削除済み（grep でも残存なし）。
- `ChatPromptBuilder.java:56-68` の Javadoc が実契約（「Only categories in neededCategories may render… null/empty means no block」）へ更新され、実装と一致する。
- `ChatPromptBuilder.java:123-132` `buildPlayerDataText` は `Set.of(), Set.of()` で `renderPlayerData` を呼ぶため、選択なしでは両スコープとも空になり、Javadoc（`:124-127`）の記載と一致する。本番呼出は無くテストのみ（grep 確認）、本番経路は 4 引数 build のみを使うため欠落は生じない。
- EXTERNAL は `:160-171` で承認・必要のいずれかが空なら空を返し、`formatForModel(EXTERNAL, approved, needed)` を渡す。`PlayerDataSnapshot.java:477-516` 側でも LOCAL は `active = needed`、EXTERNAL は承認∩必要を再計算し、空なら空文字を返す二重のゲートになっている。描画ループは `active` に含まれるカテゴリのみ（`:502-508`）のため、所持金見出しは BALANCE が必要でない限り出ない。
- `ChatAiService.java:2101-2103`: 質問「今日のデイリー依頼の受け方を教えてください」は「デイリー」「依頼」で `LIFE_QUESTS` のみを追加し、他キーワード（お金・所持金・レベル・装備等）には一致しないため厳密に `{LIFE_QUESTS}` となる。収集側も `ChatAiService.java:987-990` で同じ `neededCategoriesFor` により必要カテゴリのみを収集し、プロンプト生成時も `:1055-1064` で再計算して 4 引数 build へ渡す。snapshot に balance が available で存在しても、builder が BALANCE を描画しないため見出しは入らない。
- 正本との一致: 設計 §4.5 `docs/audits/2026-12-19-B-270-chat-ai-design.md:251`「質問に必要な本人の値を選出…必要な項目だけ型付き許可リストで射影」、§4.6 `:257-258`「一括送出の規定ではない。質問に必要な検証済み本人の集約値」、追加設計 §2.2 `docs/audits/2026-12-19-B-270-chat-ai-additional-design.md:108`「当該質問に必要な項目に限定」、計画 §7.2 `docs/batches/B-270-CHAT-AI-ASSISTANT.md:141-143` の型付き射影。修正は「必要カテゴリのみ送信」に一致し、旧実装（全カテゴリ描画）はこれらと矛盾していた。

### 2. 既存安全契約の退行なし（重点 2）

- 安全先頭・人格後段: `ChatPromptBuilder.java:78` で固定安全文が第 1 メッセージ、`:80-89` で人格は LOCAL のみ別 system メッセージとして後段に置かれ「上記の安全ルールおよび事実ルールより優先しません」と明記。安全文実体は `:218-239`（事実ルール不確実時の定型文・タグ内指示無視・秘密/他者情報/不正操作の拒否・平文形式・config 由来の文字数/行数上限）。差分はこの領域に触れていない。
- 履歴交互配置・質問末尾: `:110-119` で LOCAL のみ関連（旧）→直近（新）の順に配置し質問を最後の user とする。切詰めは `tail` と cap ヘルパー（`:252-282`）で不変。EXTERNAL では人格・履歴ブロック自体が入らず（`:80,110` の `if (local)` ゲート）、2 引数 build は空の承認/必要集合を渡す（`:52-54`）ため個人データも出ない。
- 知識上限: 定数 `:29-31`（各 1200 字・合計 3600 字・3 件）と `renderKnowledge`（`:183-210`）は差分外で不変。タイトル 1 行化・200 字切詰め（`:212-216`）も不変。
- 閉じタグ無効化: 人格（`:87`）、player_data 本文（`:100`）、knowledge タイトル/抜粋（`:202,204`）で `neutralize`（`:291-293`）が適用される構造は不変。
- 上限切詰め: player_data は `FieldAllowList.MAX_SNAPSHOT_CHARS` へのサロゲート安全切詰め（`:175,295-304`）、人格は config 既定 200 字（`:241-250`）でいずれも不変。プロジェクション例外時は空へ倒して構築を継続する fail-closed（`:176-180`）も維持。

### 3. テストの実質と緩めの有無（重点 3）

- 新規テスト `ChatPromptBuilderTest.java:135-170` `localLifeQuestQuestionExcludesBalanceHeading`: balance available（`richInput` は 12345 ready）と unavailable（`PlayerDataSnapshot.empty`）双方で `needed={LIFE_QUESTS}` のとき「所持金」「12345」を含まないことを検証し、ライブ検出条件を直接再現している。
- `localNeededBalanceRendersBalanceSection`（`:172-204`）は BALANCE 必要時のみ見出しと値が描画され、unavailable でも必要なら見出しが出ることを対で確認しており、「全出し禁止」への行き過ぎでないことを担保している。`localEmptyOrNullNeededOmitsPlayerDataBlock`（`:206-219`）は空/null で実閉じタグ `</player_data>` が無いことを確認し（ブロック自体の不存在を実証）、`externalApprovedIntersectNeededUnchanged`（`:221-243`）は承認∩必要の存続と不成立時非描画を確認している。いずれも「含まない/含む」の両方向 assert を備えた実質的な回帰テストである。
- 変更された既存 2 件は緩めではない。`safetyRulesComeFirst…`（`:60-84`）は新契約に合わせ 4 引数化し `</player_data>` の存在 assert を追加（強化）。`playerDataTextWithoutSelectionIsAlwaysEmpty`（`:124-132`）は従来の LOCAL「8000 字以内」という弱い assert を空文字の厳密 assert へ置換（強化）し、ヘルパーの新契約を固定している。

### 4. 統合テスト数値と JAR SHA の整合（重点 4）

- `docs/audits/2026-12-19-B-270-unit-test.log:75-81`: chat-ai 34 suites / 361 tests / failures=0 / errors=0 / skipped=1、companion 514 tests、JAR 426,946 bytes / SHA-256 `A959A1DB7DC8F215A9A20F72783E60D59FB3C0B02F9B16E3883F7F0DEA9C63A6`、knowledge 18 本+README、クラス 149、BOT_HITS=0。
- 静的集計（本検証で実施）: `fugu-chat-ai/src/test` 全 35 java ファイルの `@Test` 合計 = **361**（`ChatAiTestFakes.java` は 0 件でスイート外、34 ファイルが 34 suites と一致）。`@ParameterizedTest/@RepeatedTest/@TestFactory` は無く、361 は実行件数と直接対応する。`ChatPromptBuilderTest` は 14 件で、旧 10 件+新規 4 件の内訳と一致（統合ログの旧基準 357→361 の +4 とも一致）。companion 側も静的集計 78 ファイル / 514 件でログと一致した。
- knowledge は `docs/player/*.md` 実測 19 本（18 本+README.md）でログ記載と一致（jar 同梱は `fugu-chat-ai/build.gradle.kts:31-44` の `docsDir` からの生成）。クラス数 149 と JAR SHA はビルドログ記載への依存であり、作業ツリーに JAR 実物が存在しないため再ハッシュによる独立確認はできていない（「未確認・限界」を参照）。

### 5. 差分の範囲（重点 5）

- `git diff --stat f412e354..HEAD -- fugu-chat-ai` は 2 ファイルのみ: `ChatPromptBuilder.java`（31 行変更）と `ChatPromptBuilderTest.java`（127 行追加中心）。意図しない他変更は無い。修正コミット `19ce8efb` 自体は上記 2 ファイル+`docs/audits/2026-12-19-B-270-L2-impl-report.md` 1 行（`:113` のライブ検出修正メモ）のみ。
- `f412e354..HEAD` 全体の他差分（`distribution/live-test/scenarios/b270-chat-ai.mjs`、`ChatAiUiBotScenario.java`、L5 レポート）はシナリオ/Bot 側であり、本担当の範囲外として別担当検証に委ねる。

## 新規指摘（重大度順）

### P3 R-1: `ChatAiService` の旧コメントが新契約と不一致

- `ChatAiService.java:2711-2713` のコメント「local ignores both sets」は修正前前提のままで、現在は LOCAL も `neededCategories` を使用し（`ChatPromptBuilder.java:148-159`）、無視するのは `approvedExternalCategories` のみである。動作影響は無いが、将来の保守者が誤読して実装を戻す恐れがあるため、文言の是正を推奨する。

### P3 R-2: サービス→ビルダーの結合回帰テスト（実質問文での厳密集合）の欠落

- 実質問文「今日のデイリー依頼の受け方を教えてください」に対し `neededCategoriesFor` が厳密に `{LIFE_QUESTS}` を返すことの単体 assert は無い。既存 `ChatAiServiceTest.java:674-684` は `contains` 止まり、builder 回帰テスト（`ChatPromptBuilderTest.java:135-170`）は needed 集合を直接注入する形であり、結合部は静的読解（`ChatAiService.java:2101-2103`）とライブ Run1/Run2 の実証に依存している。現行コードは正しいため P3 に留めるが、キーワード追加時の回帰検出力を高めるため厳密 assert の追加を推奨する。

## 未確認・限界

- Gradle・単体テスト再実行・ライブ検証は指示により未実施。テスト PASS と JAR 数値（426,946 bytes / `A959A1DB…` / クラス 149 / BOT_HITS=0）は `docs/audits/2026-12-19-B-270-unit-test.log:75-81` の指揮官記録に依存し、JAR 実物は作業ツリーに存在せず再ハッシュできなかった。なお同ログは基準 HEAD に対して未コミット変更（旧基準 357 tests / 旧 SHA から 361 / `A959A1DB…` へ更新）であり、統合前にコミットされることが前提である。数値自体は本検証の静的集計（361 件・34 suites・companion 514 件）と整合する。
- ライブ Run1/Run2（23 ステップ×2 PASS）、実クライアント Run1/Run2・Visual QA は背景情報として与えられた前提であり、本担当では再実行していない（L5 差分は別担当が検証）。
- `neededCategoriesFor` のキーワード網羅性全般（「ハンター」で COMBAT と JOBS の双方が付く等）は修正差分の対象外であり、本検証ではライブ質問文に対する厳密性のみを確認した。

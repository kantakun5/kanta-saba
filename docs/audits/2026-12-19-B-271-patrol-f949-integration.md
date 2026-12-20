# B-271 独立統合パトロール（受付f9492460対応・最終証跡）

- 日時: 2026-12-20
- 対象: 受付f9492460対応の最終提出パッケージ（計画書f949節、設計§11、検証記録§1末尾/§2/§3/§6/§7、`bundle-f949-final-1.txt`、before/after manifest、`unit-tests-f949-final-1.log`、`test-results-f949-final-1/` 259 XML、`skip-breakdown.txt`、`mandatory-cases.md`、`diff-manifest.txt`、`patrol-f949-*.md` 4本）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）

## 判定: P0=0 / P1=0

## 確認済み

- bundleのbefore/after manifest SHA-256は両方 `2D83F4F3B95A6027BD40D5221F0BF64113ECCA7FD327272E1FC4E4B11951D2D2` で一致、`candidate_unchanged_during_run=True`、HEAD `eafb3052` は現HEAD一致。候補82ファイルも現物一致。
- `unit-tests-f949-final-1.log` はSHA `64B217E96D6CF372AF9F3573DE2CA81065B179FF8F7E0209F9A2F716DC8EA662` でbundle記載と一致し、全8モジュール`:test`実行・UP-TO-DATEなし・BUILD SUCCESSFUL。元XML259本を独立再集計して **2,496 tests / failures 0 / errors 0 / skipped 13**、XMLハッシュ束も再計算一致、モジュール別集計一致。
- 提出2文書SHA: 計画 `AE67A297F8F715962C90B2C80BC9107EDE3DA65E64A7D6DFA7CF90C10DB671A7` / 設計 `1D87489733CDAC42DCD4E253B8D7CF24C55ADBD6D75269AA45146E1C3BDA4631` がbundle記載・現物一致。diff-manifest key55件はbundle manifest/現物またはCore proof_reference/現物と一致。旧`65da-final-2`は最終証跡に未使用。
- skip13件は合格に含めず、XMLのskipped実名13件・`skip-breakdown.txt`・各文書の内訳（bags5=Registry3+codec2、player-ux8=ItemStack6+codec2）が一致。`mandatory-cases.md`の記載テスト名は最終XMLに全件実在し、旧バックフィル名なし。
- 受付f9492460の6未解決点（村人送出後保留/OK非COMMITTED、料理既設marker作成禁止、Feast作成時owner-only証明、料理AI結果不明保持、Pet拒否理由表示、旧テスト名）が計画・設計・検証記録・パトロール4本（Ember×3＋Savant×1）で一致。全レーンP0=0/P1=0、残置は§6/§7に明記。Feast最終再確認（同レーン独立）P0=0/P1=0/P2=0も記録済み。

## 指摘と修正（文書のみ）

- P2: `mandatory-cases.md`の「`65da-final-2`/`f949-final-1`の元XML」表記→最終実行ID `f949-final-1`のみを合格扱いとする文言へ修正。
- P3: Feastパトロール記録の判定表現を「初回P0=0/P1=0（P1・P2指摘を修正）→最終再確認P0=0/P1=0/P2=0」へ明確化し、本統合記録に最終再確認を記録。
- P3: diff-manifest key節見出しを「bundle before/after manifest または bundle proof_reference と一致」へ修正。

## 再確認

- 修正後の読み取り再確認で残P0/P1/P2なし（Feast記録の表現に実質P3の曖昧さ1件のみ、非阻害）。提出2文書SHAはbundleと一致したまま不変。本判定は統合・CLOSED・ライブ・本番の承認ではない。

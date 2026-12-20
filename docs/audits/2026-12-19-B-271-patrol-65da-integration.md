# B-271 独立統合パトロール（受付65da006d対応・最終証跡）

- 日時: 2026-12-20
- 対象: 受付65da006d対応の最終提出パッケージ（計画書末尾節、設計§10、検証記録§1末尾/§2/§3/§6/§7、`bundle-65da-final-2.txt`、before/after manifest、`unit-tests-65da-final-2.log`、`test-results-65da-final-2/` 259 XML、`skip-breakdown.txt`、`mandatory-cases.md`、`diff-manifest.txt`、`patrol-65da-*.md` 4本）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）
- 参照: `bundle-65da-final-2.txt` / `unit-tests-65da-final-2.log`

## 判定: P0=0 / P1=0

## 確認済み

- bundleのbefore/after manifest SHA-256は両方 `BFC9D71805AE473618D6D49B0590DDAEBF5B9B4A288CFF2A5D2A5AE6D0B696BA` で一致、`candidate_unchanged_during_run=True`、HEAD `eafb3052` は現物一致。全8モジュール `:test` が実行されUP-TO-DATEなし、BUILD SUCCESSFUL（exit 0）。
- 元XML259本の独立再集計は **2,468 tests / failures 0 / errors 0 / skipped 12**、`xml_hashes_sha256=ACB96DD9F5AA73C4CE9603283CA3E21E7507297F1EEC7C61F956E12FA83DE27C` も再計算一致し、bundleのモジュール別集計と一致。
- 提出2文書SHA `65D67FA8CC3C1F78421B48838681CDC05C8803D53CEC4244868402E7D9D7CC46`（計画）/ `5B1A4535066E0C283BD329083666BC5F24B45C0DBED83EC435E98D31D2CFB8A0`（設計）がbundle記載・現物一致。diff-manifestのコード/テスト81ファイルSHAはbundle manifest・現物と全件一致し、実行時から候補の増減なし。`65da-final-1` は追加P2修正前の履歴としてのみ記載され最終証跡に未使用。
- skip 12件は合格に含めず、XMLのskipped 12件・`skip-breakdown.txt`・検証記録の内訳（bags 5＝Registry 3＋codec 2、player-ux 7＝ItemStack 5＋codec 2）が一致。
- 4レーン（Ember×3＋Savant×1）は全てP0=0/P1=0、追加P2修正後の同レーン再確認あり。最終差分（死亡保管ドロップ失敗時のUNKNOWN保留、EconomyClientのOK非COMMITTED UNKNOWN化）は別途Savant同レーン再確認でP0=0/P1=0。移行手順・Pet UNKNOWN・ライブ/本番/JAR同一版等の残置は計画・設計・検証記録で矛盾しない。Dot結果は提出前のため未記入。

## 指摘と修正（文書のみ）

- P2: `mandatory-cases.md` のskip節が旧内訳（bags 5件を全てBagOperationLifecycleTest扱い、DeathKeepLifecycleTest 2件欠落）→最終結果の内訳へ修正（`skip-breakdown.txt`と一致）。
- P2: `patrol-65da-ux-pet-economy.md` の最終差分再確認先「統合記録」が未作成→本記録を作成し、Savant同レーン差分再確認P0=0/P1=0を記録。
- P3: `mandatory-cases.md` の旧テスト名 `unprovenHandoffRejectsGatedChargeRefundAndLegacyChargeAsyncWithZeroPosts` / `sameGenerationMismatchViaSupplierSeamPostsNothingForGatedChargeRefundAndLegacyChargeAsync` →現行名 `...AndOutcomeChargeWithZeroPosts` / `...AndOutcomeCharge`へ修正。
- P3: `patrol-65da-bags.md` の参照ログskip数 `skipped 11` → `skipped 12` へ修正。

上記はいずれも提出2文書（bundle SHA拘束）の外の証跡docsであり、提出2文書のSHAはbundleと一致したまま不変。修正後の残P0/P1なし。本判定は統合・CLOSED・ライブ・本番の承認ではない。

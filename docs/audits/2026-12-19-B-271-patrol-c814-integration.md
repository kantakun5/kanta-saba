# B-271 独立統合パトロール（受付c81407d3返却後・隔離ライブ連続2回PASS・最終証跡 c814-live-1）

- 日時: 2026-12-20
- 対象: 受付27（`c81407d3…`）返却後の最終候補一式（Dot返却 `drafts-final2` 2文書、承認済み実機修正4ファイル＋`distribution/manifests/platform-s0-s3.json`、`bundle-c814-live-1.txt`、before/after manifest、`unit-tests-c814-live-1.log`、`test-results-c814-live-1/` 262 XML、`skip-breakdown.txt`、`mandatory-cases.md`、`diff-manifest.txt`、`s0-preflight-c814-live-1/preflight-local.json`、隔離 `slot-3` Raidライブ証跡2本、`2026-12-19-B-271-verification.md`、`2026-12-19-B-271-patrol-c814-live.md`）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション、`ses_d6e1c4d4cffeP5lwyQ0D2hblAv`）

## 判定: PASS（P0=0 / P1=0 / P2=0 / P3=2・軽微残置のみ）

## 確認済み

1. **単体テスト束縛証跡 `c814-live-1`**
   - `bundle-c814-live-1.txt` の before/after manifest SHA-256 は両方 `F5C12653809899A394C642D48A5D4B337BF9661D0846A59D9309050A2700B91B` で現物一致、`candidate_unchanged_during_run=True`、HEAD `eafb3052` 一致。
   - `bundle-c814-live-1-before.txt` の `FILES` 91件を全件SHA-256照合し欠落0・不一致0、`PATCH_SHA256 B8ED8EDA46B02EB14648099CCB87458316F8BC0E9C853E1DF66E559D0B9BEB4E` も再計算一致。
   - `unit-tests-c814-live-1.log`（SHA `43FF933EB28FFFAC670AAB8068FBC007DCC93AE75BD88FAD15A23CB7B7558903` 一致）で全8モジュールの `:test` が実行され、`UP-TO-DATE` 0件・`BUILD SUCCESSFUL`。
   - `test-results-c814-live-1/` の全262 XMLを独立再集計し **2,593 tests / failures 0 / errors 0 / skipped 16**（モジュール別件数・XML結合SHA `4AE30557CCA9D3E2D8DF2F5880E30C6FE3CA7893E03709734ED74DB9069C22C1` 再現一致、0件スイート・重複スイートなし）。新規 `BagStorePreservationTest.emptyFirstRunSaveSyncReloadsCleanlyWithoutSelfBlocking` がXMLに実在し非skip・成功。
   - Dot返却 `drafts-final2` 2文書（計画 `E29C3F1867DB74B2B78127AA26714DF596ADFC0029904B8ECC5A6B6FF462B7D6` / 設計 `6485370A1056D5589C3BC7DA6D77630F6F74D9836349461483DED348FC18FF64`）およびCore証拠5ファイルも全て現物一致。
2. **差分目録・skip内訳・必須ケース**
   - `diff-manifest.txt` の全エントリ（per-file + key execution-bound 60件 + Core proof 5件）を実測照合し欠落0・不一致0（`git status -uall` との差は `diff-manifest.txt` 自身のみ）。
   - `skip-breakdown.txt` の16件とXML実skip 16件が集合完全一致し、skipを合格に算入しない旨が明記されていることを確認。
   - `mandatory-cases.md`（`c814-live-1`・2,593 / skip 16 参照）記載のテストメソッド126件をXMLと突合し欠落0。
3. **S0 Preflight・隔離 `slot-3` ライブ連続2回**
   - `distribution/manifests/platform-s0-s3.json`（`deploymentId=e1c65bf9261ff21e85ddbf384cd56d00706fcd67a03ab5cc4dafe6de4fcecca1`、`fugu-core-plugin` `sha256=ec947d7006d6d49fae2d3a4152c7ca0080fabd4b93839861466ffd497bb18133`）と `s0-preflight-c814-live-1/preflight-local.json`（`passed=true`、`errorCode=OK`、`findings=[]`、同 `deploymentId`、`matched=true`）が整合。
   - `20261220-135541-slot-3-p56420-b149-raid-reborn.json` / `20261220-135843-slot-3-p56724-b149-raid-reborn.json` の両方が `pass=true`・5/5ステップPASS・`fuguOrViaErrorCount=0`・`nodeExit=0`・`propertiesSha256`/`opsSha256` 前後一致（`configByteMatch=true` 等）・スクリーンショット各4枚実在。
4. **検証記録・パトロール記録**
   - `2026-12-19-B-271-verification.md`・`2026-12-19-B-271-patrol-c814-live.md` に矛盾・過大主張なし。未検証事項（skip 16、個別機能ライブ、実クライアント、本番、統合後回帰等）を合格扱いせず、Dot再提出なしの理由（§4）・一次承認記録（§5）も明記。

## 残置 P3（2件・証跡整合に影響なし）

- P3①: `bundle-c814-live-1-before/after.txt` の `FILES` に `distribution/manifests/platform-s0-s3.json` は列挙されない（ただし `STATUS`・再現一致した `PATCH_SHA256`・`diff-manifest.txt` key節で束縛済み）。
- P3②: ライブ証跡 JSON（`distribution/spikes/evidence/live-test/...`）は `.gitignore` 対象領域にあるため git コミットには含まれない（検証記録でパス・判定値を参照）。
- 本判定はコミット・main統合・CLOSED・本番配備の承認ではない。

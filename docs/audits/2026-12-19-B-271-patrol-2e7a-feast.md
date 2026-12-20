# B-271 独立パトロール（受付2e7a8185対応・宴会SQL例外UNKNOWN／前後像スナップショット）

- 日時: 2026-12-19
- 対象: `FeastDisplayManager.java` / `PatrolRegressionTest.java` 追加分
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-2e7a-1.log` / `bundle-2e7a-1.txt`（2e7a-1、2,387 tests、cooking 413）

## 判定: PASS（P0=0 / P1=0）

## 確認済み

- DB段の`SQLException`/Runtime例外は子`FEAST_DB_UNKNOWN`・親`FEAST_PARTIAL_DB_ONLY`のUNKNOWNで保持しhandoffなし。DENIEDは入口遮断・DB子開始前・スナップショット失敗・明示`applied==false`（遮断/0行）のみで、DB呼出し後に未適用証明なくDENIEDとなる他分岐なし。
- eat両分岐（残りありtryUpdateFeastServings前／最後deleteFeast前）で回復スナップショット保存。前像row全24フィールド＋期待後像ROW（servings-1・更新後eaters）またはDELETED＋復元品bytes/理由を固定単一行（32/33/57フィールド、後方互換decode、不正UTF-8・破損は空）でCREATE_NEW/force/読戻し。保存失敗/例外/不一致はDB減算/削除・handoffなし親DENIED。再起動後も読戻し・整合検証可能。
- 一致検証は親op/kind/feastId/row.id/player/itemKey/期待後像単独形式。スナップショット・DB段はjournal monitor外、handoff内DB呼出しなし。
- テスト: SQL例外（書込前後）UNKNOWN・handoff0・再起動held、明示falseのみDENIED、残りありスナップショット保存失敗DENIED・不一致DENIED、encode/decode各種、既存回帰を確認。

## 指摘一覧

### P3（非阻塞・3件）
- `FeastDisplayManager.java:580-583`: 期待後像はidと単独形式のみ検証し、servings/eaters以外の同値までは未検証（本番providerは自前構築）。
- `FeastDisplayManager.java:485-504,539-553`: DB書込み後にRuntime/`LinkageError`以外（例 AssertionError）が飛ぶと捕捉外で親PROCESSINGのまま伝播（再起動後はheld）。
- `PatrolRegressionTest.java:3975-3980`: 不一致ケースに親op/kind不一致の直接テストなし（実装には存在）。

## 判定根拠
P0/P1なし。P3は検証記録§7に残置。

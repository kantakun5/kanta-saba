# B-271 独立パトロール（受領ba5b2cabc対応・共通装備ゲート）

- 日時: 2026-12-20
- 対象: `EquipmentOrderCoordinator.java` の新規受付ゲート（公開本番コンストラクタは常にゲート有効、テスト専用package-privateコンストラクタのみfalse可）、`createEquipmentQuoteAsync`/`commitEquipmentPurchaseAsync`の副作用前拒否、`recoverPendingOnStartupAsync`非ゲート維持、`EquipmentOrderCoordinatorTest.java`のゲート有効テスト3件と既存テスト維持
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `unit-tests-ba5b-targeted-1.log`（villager 306 / failures 0 / errors 0 / skipped 3）

## 判定: P0=0 / P1=0 / P2=2

## 確認済み

- 公開ctorは常時true委譲、Pluginのみ使用。全呼出元は単一facade実装経由。
- quote/commitはworker・store・provider・Core・token前に`PURCHASES_DISABLED`で拒否。
- テストは見積の行数/build/token/Coreゼロ、確定のquote未消費・既存行不変・新規orderゼロで実効的。回復は非ゲートで完了しMANUAL_REVIEW不変。既存Phase A–Eはfalse seamで維持。ログBUILD SUCCESSFUL（306件/fail0/error0/skip3）。

## 残置

- P2①: テストはpackage-private(true)経由で公開ctorのtrue回帰を検出できない。→ `newHarness(..., true)`を公開14引数ctor使用へ修正し、公開ctor経由のゲート検証を追加（`unit-tests-ba5b-targeted-2.log`で再確認）。
- P2②: テスト用false seamは同package本番からも呼べる（現呼出なし）、worker/verifier等呼出数は未計測。
- 実機・本番適用・実mailbox受領/回復は未検証。検証記録§7へ記録。

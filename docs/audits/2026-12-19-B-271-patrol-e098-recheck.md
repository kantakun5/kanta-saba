# B-271 独立パトロール再確認（受付e0986325 パトロールP2/P3追加修正後）

- 日時: 2026-12-19
- 参照ログ: `unit-tests-e098-rerun-2.log`（全8モジュール実行、2,351 tests / failures 0 / errors 0 / skipped 12。cooking 385・player-ux 429・core-paper 176）
- モデル/担当: Muse Ember 1.1 max ×2（独立・読取専用・新規セッション）

## 1. ペット本番アダプターidentity確認（P2対応）

対象: `EconomyClient.java` / `EconomyClientTest.java`

### 判定: PASS（P0=0 / P1=0 / P2=0）

- 本番1引数ctorは `PRODUCTION_SERIALIZED_HANDOFF_PROVEN=true` に加え `requireProvenCoreAdapter=true` を持ち、2/6/7引数seamはfalse、8引数seamのみtrue注入可。
- `isProvenAdapterClassName` は完全一致 `dev.fugu.core.currency.CurrencyCore` のみtrue（null・例外fail-closed）。`supportsSerializedHandoff()` は未登録/非ACTIVE/別アダプター時false。
- charge/refund/`chargeAsync` の入口fast path＋`DISPATCH_BOUNDARY`内で解決済みインスタンスを権威再検査。固定ログ・undelivered=false/false返却維持。旧4/5引数経路（`requireSerializedHandoff=false`）は不変。
- 新規4テスト（exact名判定、非Core fake拒否＋旧4/5引数対照、require=true+proven=false拒否、active economy無しfail-closed）と既存停止/世代/補償テスト維持を確認。実CurrencyCoreの3件立証テストの存在も確認。P2解消。
- P3残置: 正系Coreインスタンスを使った境界内すり替え拒否の直接テストは無い（コード・Coreテスト・述語pinで補完）。

## 2. デイリー依頼blocked時clawback停止（P3対応）

対象: `DailyCookingRequestService.java` / `B262DailyRequestServiceTest.java`

### 判定: PASS（P0=0 / P1=0 / P2=0）

- `refundThenFinish` / `refundAfterDisable` は経済API前に `isLifecycleBlocked()` を確認し、blocked時は固定ログのみ、`markClaimRefundPendingQuietly` で `REFUND_PENDING` 保持、前者は非quiet `REFUND_FAILED`、後者は quiet（afterChangeなし）、`doFinish` でcallback1回・inFlight解放。
- 非blockedの返金処理・冪等キーは不変。テスト `blockedAfterRewardPostedRefundThenFinishHoldsRefundPendingWithoutClawback` / `blockedRefundAfterDisablePostsNoClawbackAndHoldsRefundPendingQuietly` でclawback 0・残高不変・行保持を検証。
- P3残置: `emergency`/完了TX失敗時の `tryRestore→restoreIngredient` 直接返却がblockedゲート前に走り得る（clawbackは遮断済み）。

# B-271 独立パトロール（受付f9492460対応・ペット拒否理由/EconomyClient）

- 日時: 2026-12-20
- 対象: `EconomyClient.java` / `EconomyClientTest.java` / `PetRpgService.java` / `PetOperationLifecycleTest.java`
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）
- 参照: `bundle-f949-final-1.txt`（2,496 tests、player-ux 488）

## 判定: P0=0 / P1=0 / P2=0

## 確認済み

- `ChargeRejectionReason`（NONE/INSUFFICIENT_FUNDS_CONFIRMED/OTHER_EXPLICIT_REJECTION/PRE_DISPATCH_REJECTION/UNKNOWN）＋`ChargeResult`＋`chargeSinkHandoffResultAsync`を追加。CHARGEDはOK＋COMMITTEDのみ、OK非COMMITTED/例外/null/未知はUNKNOWN。
- Core `postSinkChargeTx`の`VALIDATION_FAILED`は残高不足時のみ返ることを裏取り。不足確定はEXPLICIT＋INSUFFICIENT_FUNDS_CONFIRMEDのみ。QUEUE_FULL/STALE_CONTROL_EPOCH/IDEMPOTENCY_CONFLICT/INVALID_ARGUMENTはOTHER_EXPLICIT、停止/未証明/登録未成立/ゲート拒否/引数不正/プラグイン無効はPRE_DISPATCH。理由欠落EXPLICITはUNKNOWNへfail-closedで、不足を捏造しない。
- `PetRpgService`の3課金（覚醒/系統切替/アクセ購入）は確認済み不足時のみ「コインが不足しています」、その他は一時的受付失敗の固定文言、UNKNOWNは保留。DENIED/UNKNOWN/hold・再課金なし・停止後返金なし・既存outcome/boolean API互換・legacy/strict分離を維持。
- テストは真偽表・文言分岐・3課金・停止中保持・返金/再課金なしを固定。

## 残置P3（任意）

- `ChargeResult.isConfirmedInsufficientFunds`は理由＋errorCodeの二重確認余地（現行生成元は分類器のみ）。覚醒の実スタック統合テストはheadlessでskipされ得る（共通文言pinで代替）。null ChargeResultのPetレベル直接テストなし。拒否時の内部journal理由`INSUFFICIENT_OR_REJECTED`は非不足拒否にも付くが表示影響なし。検証記録§7へ。

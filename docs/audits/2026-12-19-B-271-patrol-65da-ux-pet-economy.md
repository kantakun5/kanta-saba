# B-271 独立パトロール（受付65da006d対応・UX/Pet/EconomyClient）

- 日時: 2026-12-20
- 対象: `EconomyClient.java` / `DeathKeepService.java` / `DeathEscrowStore.java` / `DeathEscrowOperationJournal.java` / `DeathKeepListener.java` / `PetRpgService.java` / `PetOperationJournal.java` / `PetRegistryStore.java` とテスト
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-65da-final-2.log` / `bundle-65da-final-2.txt`（2,468 tests、player-ux 482）

## 判定: P0=0 / P1=0

## 確認済み

- `ChargeOutcome {CHARGED, EXPLICIT_REJECTED, UNKNOWN}`分類（OKはstatusがCOMMITTEDの場合のみCHARGED、空/HELD/RELEASED/例外はUNKNOWN、明示pre-commit5コードのみEXPLICIT、例外/null/COMMIT_UNKNOWN/INTERNAL/未知→UNKNOWN）。Pet用strict handoff経路とDeathKeep用legacy三値経路を分離し、旧`activeEconomy`（balance/legacy charge/4引数refund/activeControlContext/`chargeAsync`）互換を復元。境界内zero posts、outcome経路はshutdown refundなし。
- PetはEXPLICITのみDENIED、UNKNOWNは残高照会せず親子UNKNOWN・hold・再課金/自動補償なし。課金コールバック例外もUNKNOWN化・二重通知防止。`PetOperationJournal`は既知size/SHA/prefix検証・CREATEなし追記・初回CREATE_NEW・tri-state、`PetRegistryStore`は保存後読戻し検証。
- DeathKeepも三値結果でUNKNOWNをDENIEDにせず、同期送出例外は子+親UNKNOWN。sweep/dropAllは決済中エスコローをスキップ、world不明時はCLOSEDにしない（`closeAfterPaidForOperation`含む）。DeathKeepListenerは登録先行で消滅CurseOpResult未確定は停止。
- `DeathEscrowOperationJournal`はruntime size/SHA/prefix検証、CREATEなし追記、marker欠落no-backfill/不採用、厳格tri-state、RECOV/保全コピーのstrict owner-only権限、READ+WRITEチャネル。

## 追加修正・再確認

- P2追加修正: `DeathEscrowStore.closeAfterPaidForOperation`のworld不明保留/OPEN隔離、Pet課金コールバック例外のUNKNOWN/hold/OnceNotifier、DeathKeepServiceの`dropAllAndClose`戻り値による保留通知、`executeDrops`のdropper null/失敗集計と`DROP_FAILED`/`DROP_PARTIAL_FAILED`でのCLOSED拒否、EconomyClientのOK＋非COMMITTED/status不正のUNKNOWN化。
- 最終差分再確認（SubQ Savant 1.4 max・同レーン読取専用）: `executeDrops`の失敗集計・`DROP_FAILED`/`DROP_PARTIAL_FAILED`でのCLOSED拒否/自動再配送なし、EconomyClientのOK＋COMMITTEDのみCHARGED・非COMMITTED/status例外/malformed UNKNOWNを確認し **P0=0 / P1=0**。記録: `docs/audits/2026-12-19-B-271-patrol-65da-integration.md`（統合パトロールで差分再確認結果を統合）。
- 残置P2/P3: Pet UNKNOWN時の運用者向け解決コマンド未実装・影響緩和未検証、ブロック中のペット死亡保護、Pet停止時callback落失での`economyTxInFlight`残留、DeathEscrowOperationJournalのINIT-only冪等経路でのmarker再作成余地（load時欠落はdegrade）、`DeathEscrowCallerGuardTest`のテスト名と実挙動の表現差（期待値自体は正）、DeathKeepの`dropItems`失敗時の投入戻り値契約など。検証記録§7へ。

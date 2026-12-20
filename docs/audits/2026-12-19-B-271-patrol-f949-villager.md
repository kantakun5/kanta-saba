# B-271 独立パトロール（受付f9492460対応・村人決済）

- 日時: 2026-12-20
- 対象: `fugu-villager-bridge/src/main/java/dev/fugu/villager/VillagerPurchaseService.java`、`B271BagPurchasePreflightTest.java`
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-f949-final-1.txt`（2,496 tests、villager-bridge 211）

## 判定: P0=0 / P1=0

## 確認済み

- 全6課金経路（固定商人/ポーション/料理器具/バニラ/屋台交換/コンパニオン数量）で、リクエスト構築後に`dispatchReached/async=true`とし、同期例外・null future・whenComplete登録失敗・`runTask`投入失敗を送出後UNKNOWN保留に分離。汎用catchは`chargeDispatchDecision`で送信前解放と送出後保留を分岐。
- 送出後UNKNOWNでは予約・在庫・消費材料・inFlightを解放せず、返金・再課金・付与なし。送信前証明時のみ解放。
- `chargeOutcome`/`refundOutcome`はOKかつstatus COMMITTEDのみ確定扱い。OK非COMMITTED/例外/null/未知コードはUNKNOWN、明示pre-commit5コードのみ拒否。返金はCONFIRMED時のみ完了表示。
- 既存正常系・冪等返金キー・二重通知防止を確認。

## 追加P2修正と再確認

- 初回P2: コンパニオン通知の二重通知・例外伝播、返金callbackの完了スレッド実行、6経路配線テスト不足。
- 修正: `OnceNotifier`で exactly-once 通知・例外吞込み・価格0上書き防止、`deliverOnMainOrPending`でメインスレッド限定、共通`dispatchChargeAsync`抽出＋fakeで6経路障害注入テスト追加。
- 再確認: **P0=0 / P1=0**（前回3点は解消）。
- 残置（P2/P3候補）: スケジュール失敗時はinFlight未解放（UNKNOWN保留としては安全側）、`Error`系は捕捉外、fakeは骨格ミラーで実Bukkit配線の回帰は未検証。検証記録§7へ。

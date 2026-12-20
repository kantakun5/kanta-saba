# B-271 独立パトロール（受付8ecaa77c対応・村人回帰）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseService.java` / `VillagerPurchaseJournal.java` / `FuguVillagerBridgePlugin.java` 全体の今回変更影響
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-8eca-final-1.txt`（2,523 tests、villager-bridge 237）

## 判定: P0=0 / P1=0

## 確認済み

- 既存仕様への回帰なし: 送出前PREPARED保存失敗時の未送出解放、送出後例外/null future/登録・スケジュール失敗のUNKNOWN保留、OK+COMMITTEDのみ確定、REFUND_PENDING固定キー/金額ロック、記録→解放/材料返却→返金投稿順序、返金CONFIRMED＋REFUNDED terminalのみ完了・inFlight解除、REJECTED terminal後解放、コンパニオン部分返金`-refund-0`＋残額、OnceNotifier二重通知防止、メインスレッドcallback、Plugin起動/停止fail-closed。
- 新schema v2/generation/initializeNewと既存呼出し・テストの整合を確認。

## 残置P2

- 余分index/view/trigger未検証、initializeNew部分失敗時の孤児DB（fail-closed・手動処置）、返金callbackのmain hop失敗時は通知/解除未配信のまま保留（安全側）、equipment経路のhop失敗でinFlight漏れ（再起動で解消）、稼働中openのgeneration再検証なし（運用中差替え未検出）、単一引数ctorの重複初期化経路は未使用。検証記録§7へ。

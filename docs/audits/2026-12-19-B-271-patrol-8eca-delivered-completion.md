# B-271 独立パトロール（受付8ecaa77c対応・COMPLETED失敗時配布済み保留）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseService.java` / `VillagerPurchaseJournal.java` / `B271BagPurchasePreflightTest.java` / `VillagerPurchaseJournalTest.java`
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-8eca-final-1.txt`（2,523 tests、villager-bridge 237）

## 判定: P0=0 / P1=0

## 確認済み

- 全6課金経路（固定/ポーション/料理/バニラ/屋台交換/コンパニオン数量）で配送後に配布済み保留（`delivered_at_ms`、CHARGE_CONFIRMEDのまま非終端）→COMPLETEDの順で耐久記録し、両方成功時のみ取引ログ・評判・日次進捗・`afterSuccessfulTrade`/uses・成功通知・サウンド・refresh・Companion成功応答を実行。
- COMPLETED/配布済み記録の失敗・例外時は成功系を一切実行せず、固定の「配布済み・記録照合待ち」文言のみ（Companionは`finishBuy(false, …)`）、inFlight維持、自動再配送・自動返金なし。取引ログ/バニラuses調整も完了成功後へ移動。
- `delivered_at_ms`はCHARGE_CONFIRMEDのみ・初回stamp保持・terminal不変、`listPending`/再起動復元でblock対象。既存の未配送返金・REJECTED・UNKNOWN保留経路を維持。実SQLite故障注入テストで副作用なし・保留・復元を確認。
- 残置P2: 配布済みstamp自体の保存失敗時はDB上「未配送」と区別不能（保留・ブロックは維持）、成功副作用は再呼出しに冪等でなくCOMPLETED済み再コールバックで再実行し得る（自動経路なし）、実Bukkitコールバック未実行。検証記録§7へ。

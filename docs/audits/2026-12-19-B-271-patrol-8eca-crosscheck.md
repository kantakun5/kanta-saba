# B-271 独立パトロール（受付8ecaa77c対応・クロスチェック）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseJournal.java` / `VillagerPurchaseService.java` / `FuguVillagerBridgePlugin.java` と関連テスト
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）
- 参照: `bundle-8eca-final-1.txt`（2,523 tests、villager-bridge 237）

## 判定: P0=0 / P1=0 / P2=0

## 確認済み

- (A) DB欠落/真正初回: 通常起動`openExisting`は作成せず、DB/markerのNOFOLLOW三態、-wal/-shm不在、`mode=ro`+`query_only`でuser_version=2・journal_mode=wal・table_info/表/索引完全一致・integrity_check全行ok・meta単一行generation＝markerを検証。不一致は例外のみで原本不変。`initializeNew`は4ファイル全ABSENT時のみ耐久作成→marker CREATE_NEW/force/読戻し→再検証。Plugin/Serviceは真正初回以外nullで購入fail-closed。テストはDB欠損・破損・marker欠落/不一致・別世代・旧schema・孤立wal/shm・再初期化拒否をbytes不変で固定。
- (B) COMPLETED失敗: `delivered_at_ms`（CHARGE_CONFIRMEDのまま非終端）で配布済み・照合待ちを区別し、`runDeliveredCompletionSequence`は配布済み保留→COMPLETEDの両耐久記録成功時のみ成功副作用（取引ログ・評判・日次・uses・成功通知/音/refresh・Companion成功応答）を一度だけ実行。失敗/例外は保留文言のみ・inFlight維持・自動再送/返金なし。6経路すべてprepare/dispatch/sequence配線を確認、実DB故障注入テスト有効。
- 残置P3: クラッシュ残骸wal/shmやDB+marker不整合は恒久fail-closedで運用復旧手順未整備、delivered-pending/REFUND_PENDINGの手動照合手段なし・無期限ブロック、COMPLETED済み再コールバックで副作用再実行し得る（自動経路なし）、delivered-pending記録自体の失敗時はDB上未配布と区別不能、余分view/trigger/index未検出・検証後TOCTOU、実Bukkit配線は静的確認のみ、marker親ディレクトリfsyncなし。検証記録§7へ。

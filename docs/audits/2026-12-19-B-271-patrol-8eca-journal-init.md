# B-271 独立パトロール（受付8ecaa77c対応・DB初期化分離）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseJournal.java` / `FuguVillagerBridgePlugin.java` / `VillagerPurchaseService.java` の起動・初期化配線、`VillagerPurchaseJournalTest.java`
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-8eca-final-1.txt`（2,523 tests、villager-bridge 237）

## 判定: P0=0 / P1=0

## 確認済み

- 通常起動（コンストラクタ/`openExisting`）はDBを一切作成しない。NOFOLLOW三態でDB・markerが正規ファイル、-wal/-shmが不在であることを確認後、`mode=ro`＋`query_only`でuser_version=2・journal_mode=wal・table_info/表/索引の完全一致・integrity_check全行ok・meta単一行generation＝marker照合を実施。検証前DDL/WAL変更なし。
- 欠落・破損・marker欠落/不一致・別世代/旧schema・孤立wal/shm・非通常/symlink/不明は例外のみで原本不変・fail-closed。
- `initializeNew`はDB・marker・wal・shm全不在（mkdir後再確認）の真正初回のみDB+meta+generationを耐久commit→marker CREATE_NEW/force/読戻し→再検証。既存ありは拒否し原本不変。
- Plugin/ServiceはopenExistingを先に試し、`isUninitialized`の場合のみinitializeNew。例外・既存DB欠落/不明時はnullで購入fail-closed、起動時pending復元はopenExisting成功時のみ。テストはDB削除・破損・marker欠落/不一致・別世代・旧schema・孤立wal/shm・再初期化拒否をbytes不変で固定。
- 残置P2: 余分index/view/trigger未検出、親symlink/検証後すり替えTOCTOU、親ディレクトリfsyncなし、部分初期化失敗時の孤児DBはfail-closed（手動復旧）。検証記録§7へ。

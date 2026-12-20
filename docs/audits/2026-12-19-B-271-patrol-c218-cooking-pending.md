# B-271 独立パトロール（受付c2181385 P1対応・料理耐久pending境界）

- 日時: 2026-12-19
- 対象: `CookingOperationJournal.java` / `CookingOperationJournalTest.java`（参照のみでCookingDatabase）
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-c218-1.log`（実行ID `c218-1`、全8モジュール実行・2,364 tests PASS、`bundle-c218-1.txt` で実行前後候補一致）

## 判定: PASS（P0=0 / P1=0）

## 確認済み

- pending境界 `cooking-durability-ops.tsv.tmp` は `CREATE_NEW`→書込み→`force(true)`→読戻し一致検証。内容は固定形式 `FUGUCOOKOPS-PENDING1\t<offset>\t<length>\t<sha256>` のみ（パス・ID・個人情報なし）。journal書込み前に作成され、作成失敗で書込み0・`pending-marker-failed` degrade。
- append順序: 事前runtimeIntegrity＋size→pending存在拒否（`unconfirmed-tail`）→pending耐久作成→同一実ハンドルwriteAt→flush→同一ハンドル読戻し(size/SHA/tail)→marker→同一ハンドルidentity→pending削除→メモリ反映。後半失敗（write/flush/読戻し/mismatch/marker/identity）はpendingを残し`degradeLocked(...,true)`で保全コピー、自動再追記・切捨て・空再作成なし。pending削除失敗でもfalse・メモリ未反映・pending残存。
- 自pendingは書込後runtimeIntegrityを呼ばず個別検査のため誤認しない。
- `load()`はpending存在時に内容を一切採用せず`unconfirmed-tail` degrade、既存regularは同一ハンドルで保全コピー、journal欠落でも削除/再作成なし。`initializeDurably`/adopt/marker backfill/runtimeIntegrityすべてpending遮断。`close()`はpendingを消さない。同一実ハンドル・marker/INIT・世代・冪等replay・COMPENSATEDは既存どおり。ログは固定理由＋例外型名のみ、旧DurabilityJournalへの一般化主張なし。
- テスト: 正常append後pendingなし、完全有効末尾＋pendingで不採用・保全コピー一致・DBゲート停止、flush完全/短書き/readback不一致/write失敗のpending残存＋再起動フェンス、pending作成失敗0バイト、削除失敗、init/adopt/backfill遮断、外部pending混入でgeneration/replay停止。既存期待変更に根拠コメントあり。

## 指摘一覧

### P3（非阻塞・3件）
- `CookingOperationJournalTest.java:592-594`: fsync失敗テスト冒頭コメントが旧期待のまま新期待（620-624）と矛盾。冒頭文を「保全原本バイト中に残る」に合わせる。
- `CookingOperationJournal.java:1558-1565,1580-1599`: 読戻し例外・書込後marker/identity失敗の分岐はコード上pending残存＋degrade(true)で正しいが、FakeHandleにfailReadがなく書込後identity注入は書込前拒否にしか当たらないため未テスト。書込後発火seam追加を推奨。
- `CookingOperationJournalTest.java:379-381,2206-2208`: pending作成失敗はCREATE前例外のみで「作成後force失敗し部分ファイル残存」型は開示のみ未テスト。作成後throwするstoreで再起動フェンス追加を推奨。

## 判定根拠
前回P1（未確認の完全末尾行採用）は解消。P0/P1なし。P3は検証記録§7に残置。

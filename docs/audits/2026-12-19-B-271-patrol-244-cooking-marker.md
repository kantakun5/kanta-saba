# B-271 独立パトロール（受付244d64ef対応・料理耐久marker境界）

- 日時: 2026-12-19
- 対象: `CookingOperationJournal.java` / `CookingOperationJournalTest.java`
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-244-2.log` / `bundle-244-2.txt`（実行ID 244-2、全8モジュール・2,374 tests・0/0/skip12、候補不変、XML259ファイル）

## 判定: PASS（P0=0 / P1=0 / P2=0 / P3=0）

## 確認済み

- append経路から`.tmp`作成/削除・親ディレクトリ同期依存を全廃し、既存の永久`.exists` markerを`WRITE+TRUNCATE_EXISTING`（CREATE/DELETEなし）でpending形式（token/`-`・expectedSize・len・shaのみ、パス/op UUIDなし）へ上書き→force→読戻し→同一実ハンドルwrite/flush/readback→pending完全一致・identity→通常marker復元→force/readback→メモリ反映の順。通常marker形式互換。closeはmarker不変。
- 厳格tri-state `FileStateLookup`（NOFOLLOW、`NoSuchFileException`のみABSENT、他はUNKNOWN）：load/init/adopt/runtimeIntegrityでUNKNOWNは`file-state-unknown`・書込み0、pending marker/旧`.tmp`は`unconfirmed-tail`で不採用・同一ハンドル保全コピー・原本不変。backfillは確実なABSENT時のみ。
- 同一実ハンドル（DELETE非共有）・世代/冪等replay再検証・fixed理由＋例外型名のみを維持。旧DurabilityJournal不触。旧probe/guard型不存在検査も維持。
- テスト：成功時normal→pending→normal、完全末尾+pending/.tmp再起動不採用+DBゲート、書込後失敗8種、pending失敗3種、restore失敗3種、init/adopt/backfill遮断、UNKNOWN注入（load/backfill/初回/runtime）、既存回帰を確認。

## 指摘一覧
P0=0 / P1=0 / P2=0 / P3=0

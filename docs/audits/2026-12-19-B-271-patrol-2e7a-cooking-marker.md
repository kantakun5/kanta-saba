# B-271 独立パトロール（受付2e7a8185対応・料理原子的marker clear／marker欠落隔離）

- 日時: 2026-12-19
- 対象: `CookingOperationJournal.java` / `CookingOperationJournalTest.java`
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-2e7a-1.log` / `bundle-2e7a-1.txt`（実行ID 2e7a-1、全8モジュール・2,387 tests・0/0/skip12、cooking 413、候補不変、XML259）

## 判定: PASS（P0=0 / P1=0 / P2=0 / P3=0）

## 確認済み

- 通常marker復元のin-place書換は残存せず（in-placeはpending書込みのみ）、`.next`（`cooking-durability-ops.tsv.exists.next`）へ`CREATE_NEW`＋write＋`force(true)`＋読戻し一致→`Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)`のみで置換。非原子フォールバックなし。
- `.next`作成/衝突/短書き/force/読戻し/move失敗（AtomicMoveNotSupported含む）ではmarker pending残存・`.next`非削除・degrade・false・メモリ未反映、再起動`unconfirmed-tail`不採用。move成功をcommit点として追加検証でfalseに戻さない。pending失敗はjournal書込み前で遮断。
- `.next`の厳格tri-state確認をload/init/adopt/backfill/runtimeIntegrity/append前に適用（存在/symlink=`unconfirmed-tail`、UNKNOWN=`file-state-unknown`、原本/journal/marker/.next不変）。旧`.tmp`検知維持。
- 現行世代marker欠落（厳格ABSENT+`OP_INIT`あり）は`marker-missing-current`でdegrade・再作成なし・内容不採用・同一ハンドル保全コピー。`OP_INIT`なし旧形式のみlegacy backfill（固定ログ区別）。UNKNOWN/改変は既存fail-closed。旧DurabilityJournal不触。
- テスト: 正常成功で`.next`なし、復元失敗各型+pending残存+再起動fence、`.next`存在/UNKNOWNの全経路遮断、現行marker欠落/legacy backfill、既存tri-state/同一実ハンドル/世代/冪等/COMPENSATED/別スレッド/delete・move拒否回帰を確認。

## 指摘一覧
P0=0 / P1=0 / P2=0 / P3=0

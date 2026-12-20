# B-271 独立パトロール（受付2e7a8185対応・横断統合）

- 日時: 2026-12-19
- 対象: 受付2e7a8185対応全体（料理原子的marker clear、宴会SQL例外UNKNOWN/前後像スナップショット、ペット同一世代登録、証跡・docs）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-2e7a-1.log` / `bundle-2e7a-1.txt`（2e7a-1、全8モジュール・2,387 tests・0/0/skip12、XML259、候補完全一致）

## 判定: PASS（P0=0 / P1=0）

## 確認済み

1. 料理：`.next` CREATE_NEW/force/読戻し→ATOMIC_MOVEのみ、失敗時pending残存・`.next`非削除・メモリ未反映、move成功がcommit点。`.next` tri-stateをload/init/adopt/backfill/runtime/append前に適用し不変保全。`marker-missing-current`とlegacy backfill分離。旧DurabilityJournal不一般化。
2. 宴会：DB段はSQLException/Runtimeを親子UNKNOWN保持し明示falseのみDENIED。eat両分岐で前像＋期待後像スナップショットをDB前に保存、失敗時は減算/削除/handoffなし。held/restart読戻し維持。他操作とも矛盾なし。
3. ペット：Currency/Control同一Plugin・classloader・Core control provider・非空version・status後再取得一致を本番activeEconomyで検証し、DISPATCH_BOUNDARY内で検証済み同一インスタンスへ直接投稿。テストseamは未証明既定。ソースSHAを有効化承認扱いせず、JAR同一版は別条件。
4. 証跡：2e7a-1は当時候補と完全一致（81/81ファイルSHA、259 XML独立再集計2,387/0/0/skip12、XML束・ログSHA一致）。最終docs確定後に新RunID（2e7a-final-1）で再束縛し、submission_doc SHA・manifest・skip-breakdown・mandatory-casesを更新する必要。
5. 旧Dot残件（field19/Bag実ItemStack/RECOV実codec・結合/live2回/統合後回帰）は未確認維持。「追記0」は事前拒否（書込未呼出）限定に整理済み。

## 指摘一覧

### P2（2件・提出準備）
- P2-1: docsが未実在の`2e7a-final-1`と未作成`patrol-2e7a-*`を過去形で参照。→ 最終docs確定後に`run-bound-tests.ps1 -RunId 2e7a-final-1`を実行し、パトロール記録を作成して実在させる。
- P2-2: 検証記録・diff-manifest・skip-breakdown・mandatory-casesが旧RunID（244-final-1）・旧テスト名のまま。→ 最終実行後に再生成・現行テスト名へ更新し同一RunIDへ束縛。

### P3（非阻塞・4件）
- `CookingDatabase.java:737-740`: 初回判定の痕跡に`.next`/復旧snapshotがない（journal側のtri-state検査で現状迂回なし）。`.exists.next`追加推奨。
- `FeastDisplayManager.java:1232`: 起動時期限切れ削除のdeleteFeast戻り値未使用（失敗時は次回起動で再処理）。
- `FeastDisplayManager.java:951-973`: snapshot書込み失敗時の自作出部分ファイルが残る（自動採用なし・parentId新規のため恒久conflictなし、best-effort削除推奨）。
- `EconomyClient.java:1422-1449`: ロード済みJAR同一版は未証明・本番Bukkit経路の直接モックテストなし（境界として記録維持）。

## 判定根拠
P0/P1なし。P2は最終docs更新・最終RunID束縛で解消、P3は検証記録§7に残置。

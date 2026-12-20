# B-271 独立パトロール（受付244d64ef対応・横断統合）

- 日時: 2026-12-19
- 対象: 受付244d64ef対応全体（料理marker境界、宴会操作ジャーナル、ペット版トークン/境界再解決、証跡束、docs）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-244-2.log` / `bundle-244-2.txt`（244-2、2,374 tests、XML259ファイル）

## 判定: PASS（P0=0 / P1=0）

## 確認済み

- 料理：appendはファイル作成/削除なし、pending markerは書込前にforce＋読戻し、書込後失敗はpending残存＋保全＋degrade、再起動はunconfirmed-tail不採用、tri-state UNKNOWNはfile-state-unknown、初回marker生成はinit/adoptのみ、append中の自pendingを外部pendingと誤認せず、旧`.tmp`検知のみ。旧DurabilityJournal不一般化。
- 宴会：全変更操作にゲート・保留確認、保留収集失敗fail-closed、heldエンティティ保持、handoffはsynchronized(ops)内でDB非呼出し、失効時UNKNOWN保留・再起動held維持。
- ペット：境界内で毎回現登録再解決、登録元/実クラス/同一classloader/固定版トークンを要求、差替え/不正トークン/偽Coreは投稿0、候補ソースSHAを有効化承認に不使用。
- 証跡：244-2の元XML259ファイルを独立再集計し2,374/0/0/skip12・モジュール別一致、XMLハッシュ束・ログ・前後目録一致、全8モジュール実行・UP-TO-DATEなし・BUILD SUCCESSFUL。skip合格扱いなし。Dot残件（field19/Bag実ItemStack/RECOV/live/統合後回帰）未確認扱い維持。

## 指摘一覧

### P2（4件・後続対応）
- P2-1: 244-2実行後にFeastDisplayManager/PatrolRegressionTestが変更され証跡stale → 修正後に最終docs確定＋新RunIDで再実行・submission_doc SHA再束縛（244-final-1予定）。
- P2-2: 旧記述「追記0」「`.tmp` pending」残存、設計§9に244項目なし → 本更新で「事前拒否のみ追記0、書込開始後は保全・degrade」へ統一し、設計§9・検証記録へ244実装追記。
- P2-3: 宴会片側UNKNOWNの回復データ不足 → 破壊的DB段前のowner-only復旧スナップショット保存＋失敗時DENIED/副作用0＋テスト追加。
- P2-4: 証跡スクリプトの健全性不足 → ビルドルートをFUGU_BUILD_ROOTでRunID別に隔離、各モジュールXML存在・件数>0・合計>0必須、候補目録にビルド設定追加、パッチをバイト列結合でハッシュ。

### P3（非阻塞）
- skip-breakdown.txtの旧ログ参照→最終RunID XMLから再生成。
- `CookingOperationJournal.java` `expectedExists`未読の死フィールド。
- marker書換の事前symlink検査後TOCTOU（書換前にmarkerIntegrityで拒否、通常不成立）。

## 判定根拠
P0/P1なし。P2は後続修正・最終docs/最終RunIDで解消、P3は検証記録§7に残置。

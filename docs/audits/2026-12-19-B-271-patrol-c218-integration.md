# B-271 独立パトロール（受付c2181385対応・横断統合）

- 日時: 2026-12-19
- 対象: 受付c2181385対応全体（料理pending境界、宴会ゲート、ペット登録元検証、証跡束）の横断確認
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-c218-2.log` / `bundle-c218-2.txt`（実行ID c218-2、全8モジュール・2,365 tests・0/0/skip12、前後manifest一致）。最終は最終docs確定後の新RunID（c218-final-2）で再実行。

## 判定: PASS（P0=0 / P1=0）

## 確認済み

1. 料理P1: pendingはjournal書込み前にCREATE_NEW→force→読戻しで作成、書込開始後の失敗はpending残存＋保全コピー＋degrade、pending削除成功後だけメモリ反映。load/initialize/adopt/backfill/runtimeIntegrityはpending検知で内容不採用・原本不変。close/lockはpendingを削除しない。`CookingDatabase`は既存`.tmp`を履歴痕跡として扱う。旧DurabilityJournalはFileChannel＋パス読戻しのままで、同一ハンドル/pendingを一般化した記載なし。
2. 宴会: start/tick/onEntitiesLoad/place/eat/reclaim/clear/visual更新/stop掃除を遮断し、deleteFeastはDELETE前に拒否、false戻り値は各呼出元で副作用前に中断。通常料理の公開は維持。
3. ペット: 本番activeEconomy()が登録元FuguCore・main class・実クラスCurrencyCore・同一classloaderを実行時確認しActiveEcoに保持。入口fast pathとDISPATCH_BOUNDARY内権威再検査が同じ解決済みインスタンスを要求。2/6/7引数seamは未証明false既定で本番検証を迂回しない。bundleにCore証拠5ファイルSHAを束縛。
4. 証跡: c218-1は実行後にFeastDisplayManager.javaが変更され現候補を束縛しないため履歴。c218-2はHEAD eafb3052・現行コード/テスト候補全SHA一致・前後manifest `0C5A5A…` 一致・ログ `5CB03B…` 一致・XML集計2,365/0/0/skip12・計画/設計/Core証拠SHAを含む。
5. 旧残件: Raid field19・Bag実ItemStack・RECOV本番codec/結合・隔離Raid2回・統合後回帰は未確認のまま。旧DurabilityJournalは同一ハンドル/pending一般化の対象外。

## 指摘一覧

### P2（4件・後続対応）
- `design.md:462` / `verification.md:29,33,34`: 実行前の`c218-final-2`引用が未実在（実際の束縛はc218-2）。→ 最終docs確定後に新RunId `c218-final-2` を実在させ、`submission_doc` SHAを最終版へ束縛する。
- `diff-manifest.txt`: e098時点の旧ハッシュ・旧記述のまま。→ 最終docs・コード確定後に現候補で再生成する。
- `design.md:462`: `patrol-c218-integration.md` 未作成。→ 本記録を作成。
- `CookingDatabase.java:741-744`: 旧圧縮tmp痕跡が`…jsonl.tmp`で実名`…jsonl.compact.tmp`を拾わない。→ 後続修正で`.compact.tmp`検知を追加し、ops `.tmp`は`PENDING_FILE_NAME`参照へ整理、`CookingDatabaseTest`にcompact tmp痕跡テスト追加。

### P3（6件）
- `CookingOperationJournal.java:319-320,1519-1531,1606-1618`: pendingのWindows親ディレクトリ同期はbest-effort。クラッシュでpendingのみ失われると完全末尾を採用し得る。deleteは既消失を成功扱いするためflush後のpending再読確認を推奨。
- `CookingOperationJournal.java:2226-2232`: adopt経路のpending検知がpreserve=false。→ 後続修正でregular journalなら同一ハンドル経由の保全コピーを試みるよう統一。
- `CookingDatabase.java:737-738`: os `.tmp`直書き。→ 後続修正で`PENDING_FILE_NAME`参照。
- `FeastDisplayManager.java:381-402`＋`CookingDatabase.java:1544`: `updateFeastServings`がvoid・DB内ゲートなしの狭い競合窓。
- `DurabilityJournal.java:962-983`: 旧ジャーナルはCREATE/APPEND＋パス読戻しでpending境界なし。一般化しない方針どおり旧経路依存は未検証扱い。
- `bundle-c218-1.txt`: 旧形式・superseded。最終bundle（c218-final-2）を正式証跡とし、c218-1/c218-2は履歴。

## 判定根拠
P0/P1なし。P2は最終docs更新・新RunID束縛・manifest再生成・記録作成・CookingDatabase痕跡修正で解消。P3は検証記録§7に残置。

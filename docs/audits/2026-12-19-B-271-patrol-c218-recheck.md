# B-271 独立パトロール再確認（受付c2181385 宴会P2追加修正後）

- 日時: 2026-12-19
- 対象: `FeastDisplayManager.java` のP2修正差分（参照のみで他ファイル可）
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-c218-2.log` / `bundle-c218-2.txt`（実行ID c218-2、全8モジュール・2,364 tests PASS、candidate_unchanged=True）

## 判定: PASS（P0=0 / P1=0 / P2=0）

## 確認済み

- `eatServing`: 最後の一人分の`database.deleteFeast` falseで即false（もてなし・バフ・回復・音・パーティクル・通知・マップ除去なし）。`updateFeastServings`後も再確認し遮断なら副作用前にfalse。正常系不変。
- `reclaimFeast`: deleteFeast falseでビジュアル/マップ除去・アイテム付与・音・成功通知なしにfalse。
- `clearAllFeasts`: false/SQLExceptionは行を残しcontinue（除去・件数加算なし）、ループ後遮断時は孤児cleanupを実行しない。正常時同一。
- `clearVisualIdOnPlacedFeasts`: false/SQLExceptionはマップ更新・同期・件数加算せずcontinue、成功後遮断は同期前にbreak。正常系不変。
- `isMaintenanceBlocked`: `RuntimeException|LinkageError`をcatchし型名のみの固定ログ＋true（fail-closed）、正常時pin維持。

## 指摘一覧

### P3（非阻塞・3件）
- `FeastDisplayManager.java:841-851`: 成功後遮断breakは`cleared++`前のため、DB・メモリ適用済みの行が件数から漏れる。唯一の呼出し元は戻り値を無視するため実害なし。
- `FeastDisplayManager.java:380-402`＋`CookingDatabase.java:1544`: `updateFeastServings`はvoidかつDB内遮断ゲートなし。入口後・DB前に遮断が始まるとDBのみ減算され中止（メモリは再読込まで陳腐化）。狭い競合窓。
- `CookingCommand.java:387`: 部分拒否時も「全撤去」成功表示になる。

## 判定根拠
P0/P1/P2なし。P3は検証記録§7に残置。

## 3. 旧`.compact.tmp`痕跡・adopt保全コピー・コメント修正の再確認

- 対象: `CookingDatabase.java`、`CookingOperationJournal.java` adopt経路、`CookingOperationJournalTest.java` コメント、`CookingDatabaseTest.java` 追加テスト
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-c218-final-2.txt`（実行ID c218-final-2、2,365 tests・0/0/skip12、candidate_unchanged=True）

### 判定: PASS（P0=0 / P1=0 / P2=0）

- `CookingDatabase.java:737-748`: ops `.tmp`は`PENDING_FILE_NAME`参照、legacyは実名`.compact.tmp`検知＋旧`.jsonl.tmp`互換保持。スナップショットは生成前に取得され、`CookingDatabaseTest.java:452-477`で`.compact.tmp`単独時にmissing-journal degrade・空再作成なし・痕跡不変を検証。
- `CookingOperationJournal.java:2226-2240`: pending検知時のみ既存regular fileで同一ハンドル保全を試み、未確立時はコピーなし。不採用・marker戻しなし・pending不削除・原本不変を維持しload側と整合。ハンドルはcloseで解放されリークなし。
- `CookingOperationJournalTest.java:597-600` のコメントは実態と一致。
- P3残置: `CookingOperationJournalTest.java:2340-2361`（ケースc）はadopt拒否時の保全コピー増加をassertしていないため、`establishJournalHandleLocked()`を除去しても通る。原本一致コピー1件増のassert追加を推奨（非阻塞）。

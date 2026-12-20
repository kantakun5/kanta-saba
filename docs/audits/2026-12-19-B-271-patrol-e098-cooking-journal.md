# B-271 独立パトロール（受付e0986325 P1対応・料理実書込ハンドル）

- 日時: 2026-12-19
- 対象: `fugu-cooking/src/main/java/dev/fugu/cooking/db/CookingOperationJournal.java` と `CookingOperationJournalTest.java`（必要に応じDBゲート参照のみ）
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照ログ: `unit-tests-e098-rerun-1.log`（全8モジュール実行・2,345 tests PASS、参照のみ）

## 判定: PASS（P0=0 / P1=0 / P2=0）

## 確認済み

- 旧probe/Guard/fsutil/fileKey等はコメント言及のみで、journal本体へのFileChannel openなし（channelは `.lock`・marker・親dir同期のみ）。本体IOは単一実ハンドル経由（テストがreflectionでprobeメソッド・Guard型の不存在を検証）。
- `CreateFileW` は `GENERIC_READ|GENERIC_WRITE`・`FILE_SHARE_READ|WRITE`（DELETE非共有=3）・`OPEN_EXISTING=3`/`CREATE_NEW=1`。オフセット28/44/48・52byte正確。`SetFilePointerEx` は第2引数 `JAVA_LONG` 値渡し。`GetFileSizeEx`/`ReadFile`/`WriteFile`/`FlushFileBuffers`/`CloseHandle` の署名・戻り値判定も正確。
- 確立時に同一ハンドルからboundIdentityを取得し、以後のidentity再読・size・readAll・writeAt・flushは全て同じ `journalHandle` 経由。別probe/別ハンドルなし。
- 書込前に二重runtimeIntegrity（size/SHA/ヘッダ/同一ハンドルidentity/marker）＋size再確認→明示seek-write→flush→同一ハンドル読戻し(size/SHA/tail)→marker→identity再確認→メモリ反映。確認不能時は追記0でdegrade。appendにCREATE/APPEND/空再作成なし。初期化はcreateNewのみ、adoptはopenExistingのみ。`.lock`生成とmarker作成は別ファイルとして明確に分離。
- `close()` はmonitor下でCloseHandle戻り値受領＋shared arena解放後にwriter lock解放、二重解放ガードあり。lookup arenaはofShared、呼出毎バッファはofConfined。ExecutorService別スレッドappend成功＋生成ハンドル1本でidentity/write/flush/readbackを実施したことを数えるテストあり。
- 状態機械・再起動・世代・冪等replay・COMPENSATED、delete/move拒否→close後missing-journal、truncate/同サイズ書換拒否、ハンドル確立失敗・identity再読不一致/失敗・write/flush/readback失敗注入で追記0・degrade・不変、DBゲート維持を確認。

## 指摘一覧

### P3（非阻塞・2件）
- `CookingOperationJournal.java:1810-1818`: `CloseHandle` 戻り値は受領するが未使用（失敗時ログなし）。受領要件は満たすため阻塞なし。必要なら失敗時に固定理由コードでログ可能。
- `CookingOperationJournal.java:1012-1024`: load時はsymlink→fileをOPEN_EXISTINGで確立し得るが、初回generation/appendのruntimeIntegrityがsymlinkを拒否しdegradeするため書込は行われずfail-closed。identityは実読書エンティティに拘束されたまま。統一するならload前にもsymlink判定追加を推奨。

## 判定根拠
Dotの「実書込ハンドルに拘束した同一性」を満たすと判定。P0/P1/P2なし。P3は検証記録§7に残置として記載。

# B-271 独立パトロール（受付bf019c00対応・schema/世代境界）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseJournal.java` / `VillagerPurchaseJournalTest.java`
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-bf01-final-1.txt`（2,535 tests、villager-bridge 249）

## 判定: P0=0 / P1=0

## 確認済み

- `openExisting`はuser_version/journal_mode/table_info両表/integrity_check全行/meta=markerに加え、`sqlite_master`全体（両table SQL完全一致、view/trigger/余分table/index拒否、必須indexのSQL・index_info・index_list、PK/UNIQUE autoindex含む集合）を検証。
- 全操作9経路が同一接続の`inTransaction`経由（read=`BEGIN`、write=`BEGIN IMMEDIATE`）、作業前＋COMMIT前にmeta世代、接続前＋commit後にmarkerを照合し、不一致時rollbackで原本・状態を保持。テストは起動時schema改変5種＋必須index再定義、起動後meta改変・別世代DB+marker置換・DB削除・marker改変を例外・bytes一致・注文状態不変で確認。
- 残置P2: 操作時照合は世代トークンのみで起動後schema/user_version改変は次回起動まで未検出、marker操作中不一致はcommit後例外（書込み確定後）、index_listのorigin/partial列欠落時はSQL/index_infoで代替、起動後symlink置換/journal_mode改変/CHECKのみSQL改変/一部操作のテスト未カバー、null引数時の世代照合省略。検証記録§7へ。

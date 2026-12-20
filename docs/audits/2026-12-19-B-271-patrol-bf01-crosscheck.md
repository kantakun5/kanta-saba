# B-271 独立パトロール（受付bf019c00対応・クロスチェック）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseJournal.java` / `VillagerPurchaseService.java` / `FuguVillagerBridgePlugin.java` / 関連テスト
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）
- 参照: `bundle-bf01-final-1.txt`（2,535 tests、villager-bridge 249）

## 判定: P0=0 / P1=0 / P2=0（新規P0/P1/P2なし、残置P2のみ）

## 確認済み

- (A) 全不在時の初回判定は解消。`openExisting`/通常ctorは全不在でも作成せず例外、Pluginは承認なしでnull→課金前停止。`initializeNew`は4ファイル全不在＋承認ファイル（通常ファイル・NOFOLLOW・トークン完全一致）再確認後のみDB/marker作成→`openExisting`再検証成功後に承認削除、既存DBでは未消費。全不在・再起動・symlink・不正内容・孤立WAL・既存DBへの再初期化拒否テストを確認。
- (B) 起動後世代・schemaも解消。`openExisting`はmode=ro+query_onlyでuser_version/journal_mode/table_info/sqlite_master完全集合と定義SQL/index_info/index_list/integrity全行/単一meta=markerを検証。全操作は`inTransaction`でmarker前照合→同一接続BEGIN/BEGIN IMMEDIATE→meta照合→操作→commit前meta再照合→COMMIT→marker後照合、例外rollback/close。別世代DB置換・meta改変・DB削除・marker改変テストを確認。
- 残置P2: 同一generation tokenを持つ別DB差替えはファイル同一性未保持で検出限界、schema/wal/shm差込み・commit後marker検査失敗（書込み成功後に失敗返却）、`initializeNew`部分失敗の孤児DB/marker・未消費承認、marker/承認親ディレクトリfsyncなし。P3: `-journal`全不在判定未包含、承認固定公開トークン、marker読取NOFOLLOW競合、Error系未捕捉、手動照合/復旧手順・実Bukkit結合なし。検証記録§7へ。

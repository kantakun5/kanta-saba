# B-271 独立パトロール（受付bf019c00対応・承認付き初期化）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseJournal.java` / `FuguVillagerBridgePlugin.java` / `VillagerPurchaseService.java` の初期化・承認配線、関連テスト
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-bf01-final-1.txt`（2,535 tests、villager-bridge 249）

## 判定: P0=0 / P1=0

## 確認済み

- `openExisting`／通常ctorはDB・marker通常ファイルとwal/shm不在を接続前に確認し、全不在でも作成せず例外。Service既定ctorは`openExisting`のみ、Plugin以外に`initializeNew`自動呼出しなし。
- 承認ファイル`purchase-orders.init-approval`はNOFOLLOW三態で通常ファイルのみ・固定トークン完全一致（末尾改行1つまで）、symlink/ディレクトリ/不明拒否。全4ファイル不在＋承認有効時のみ`initializeNew`し、DB/meta/marker作成→`openExisting`再検証成功後に承認を削除/消費。既存DBでは未消費、失敗時は原本・承認不変。
- 承認なし全不在はPluginがnull journal→Serviceが課金前拒否。テストは全不在・再起動・不正内容・ディレクトリ・symlink（環境不可時skip）・孤立wal/shm・既存DBへの再初期化拒否を固定。
- 残置P2: `initializeNew`のDB作成後marker書込/再検証/承認消費失敗は孤児DB/walと未消費承認が残り手動復旧、Plugin/Service既定ctorの直接結合テストなし、symlinkテストは環境skip。検証記録§7へ。

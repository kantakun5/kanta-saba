# B-271 独立パトロール（受付25e9f50a対応・承認耐久消費）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseJournal.java` / `FuguVillagerBridgePlugin.java` の承認・初期化・消費差分、関連テスト
- モデル/担当: Muse Ember 1.1 max（独立・読取専用・新規セッション）
- 参照: `bundle-25e9-final-1.txt`（2,553 tests、villager-bridge 267）

## 判定: P0=0 / P1=0

## 確認済み

- 承認V2は環境（正規化DBパス）・purpose・正規UUID nonceを厳密照合し、旧V1固定トークン・環境/用途/nonce不一致・symlink/ディレクトリを拒否。
- 初期化は meta PENDING→DB/marker耐久作成→独立消費台帳`purchase-orders.init-consumed`（CREATE_NEW/force/読戻し、environment/purpose/generation/nonceハッシュ）→meta CONSUMED耐久commit→再検証→承認削除の順。各段階の故障注入で半初期化DBはopenExisting拒否・購入停止、既存DB起動では承認未消費を確認。
- `openExisting`はCONSUMED・台帳・marker generation・environment/purpose/nonceハッシュ完全一致を必須とし、PENDING/台帳欠落・不一致/旧承認残存を通常起動で拒否。
- WAL/SHMは入口で不在必須、自プロセス読取残渣のみcheckpoint/空WAL清掃、既存非空/ゴミWALは拒否・保全（`VillagerPurchaseJournalInitWalCleanupTest`で確認）。
- 残置P2: 全消去後に旧承認を台帳ごと戻す原理的限界、台帳/marker親dir fsyncなし、meta/台帳個別改ざん・shmのみsidecar・実delete失敗のテスト一部未実施。検証記録§7へ。

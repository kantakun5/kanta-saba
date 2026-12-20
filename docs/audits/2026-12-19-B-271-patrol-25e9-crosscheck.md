# B-271 独立パトロール（受付25e9f50a対応・クロスチェック）

- 日時: 2026-12-20
- 対象: `VillagerPurchaseJournal.java` / `VillagerPurchaseService.java` / `FuguVillagerBridgePlugin.java` / 関連テスト
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）
- 参照: `bundle-25e9-final-1.txt`（2,553 tests、villager-bridge 267）

## 判定: P0=0 / P1=0 / P2=0（新規P0/P1なし、残置P2/P3のみ）

## 確認済み

- 承認V2（環境=正規化DBパス・用途固定・正規UUID nonce）と旧V1/不一致/symlink拒否、PENDING→marker→独立消費台帳(CREATE_NEW/force/読戻し)→CONSUMED→承認削除の順、openExistingのCONSUMED・台帳・marker世代・環境/用途/nonceハッシュ完全一致必須、故障注入時のfail-closedを確認。
- schema v3の材料snapshot/PENDING_RETURN、未課金拒否のbegin→実返却→confirm→terminal、返金系3経路の連動、終端ガード、COMMIT後marker失敗の`JournalCommitUnknownException(committed=true)`とサービスhold、`ensurePrepared`の読戻し/同一record最大3回冪等再投入、`returnToPlayer`例外化・二重返却防止を確認。
- 再確認: `ensurePrepared`と返却例外化の追加修正後も **P0=0 / P1=0**（残置P2は`samePreparedIdentity`のstate非比較＝新規UUIDで現状実害なし、`transitionToRefundPending`同一key再試行の返却再実行余地＝現状経路なし）。
- 残置P3: 全消去後に旧承認を台帳ごと戻す原理的限界、台帳/marker親dir fsyncなし、部分返却進捗の非永続・offline drop despawn、返却確認済み再試行、verify成功時mode=rwで読取専用FS起動不可、WAL掃除TOCTOU、`-journal`全不在未包含、クラッシュ残WAL/保留注文の手動照合手順なし、既存v2 DB移行なし、コイン0品物のみ交換対象外、実Bukkit結合なし。検証記録§7へ。

# B-271 独立パトロール（受付d62765a7対応・クロスチェック）

- 日時: 2026-12-20
- 対象: `fugu-villager-bridge` の今回差分、計画書受付d62765a7節・設計§18、`unit-tests-d627-targeted-2.log`（当時）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）

## 判定: P0=0 / P1=0（新規）/ P2=3（新規）

## 確認済み

- `tryBuy`/`tryCompanionBuy` の入口ゲートは無条件で副作用前に拒否。購入ジャーナルは起動時「登録のみ」。
- v5のコイン確定は注文・所有者・固定refundKey・金額をSQLで束縛して冪等記録し、材料保留でREFUNDEDが拒否されてもコイン側確定と区別。
- 旧RETURN_CONFIRMEDは書込経路がなく、終端拒否＋「確定扱いせず」表示。再受付文言に識別子なし。

## 新規P2

1. 「全購入（装備・Companion含む）停止」の過大主張: `ShopCompanionBridge.handleEquipmentBuy`→`EquipmentOrderCoordinator.commitEquipmentPurchaseAsync` は上記2入口を通らず課金・郵便引渡しが可能。起動時 `recoverPendingOnStartupAsync` も設備注文を自動処理するため「既存保留は自動処理なし」も字義通りではない。設備側は独自の耐久注文台帳と権利を持つためデータ喪失の実害は未証明。→ ShopCompanionBridgeゲート追加、計画/設計を「FuguVillagerBridgeの購入入口」「VillagerPurchaseJournalの既存保留」に限定し、装備コーディネータ起動回復は別耐久台帳・mailbox権利の既存経路で対象外と明記して解消。
2. 再受付文言の集約: 1件でもコイン確定があると他注文のコイン不明を隠し「コイン返金: 確定」と表示し得る。材料義務なしのREFUND_PENDING不明は「取引の照合待ち」のみ。→ 混在集約を修正し、確定/不明・取得不明・旧記録を同時表示、材料義務なしREFUND_PENDING未確定もコイン不明表示に修正（テスト追加済み）。
3. 証跡: 当時 `diff-manifest.txt` は最新差分より古く新規テストを含まず、`targeted-2.log` にXML/skip内訳がなかった。→ 最終docs・`d627-final-1` 束縛・最終統合パトロールで解消。

## P3・残置

- 取得不明の優先表示でコイン確定が隠れる余地（混在集約で改善、コイン0次元の一部混在は残置P2）。旧PENDING_RETURNは既存snapshotのまま義務化、読取テストなし。
- 実Bukkit受領・復旧、手動照合/解除、`TraderDeliveryService.returnItems` のaddItem＋地面ドロップ、既存ログのorderId/DBパス、v4無移行fail-closed、本番未使用ヘルパーは従来どおり残置。単体結果を実機証明にしていない点は計画・設計も明記。検証記録§7へ記録。

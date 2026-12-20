# B-271 独立統合パトロール（受領ba5b2cabc対応・最終証跡）

- 日時: 2026-12-20
- 対象: 受領ba5b2cabc対応の最終提出パッケージ（計画書受付d62765a7節＋ba5b補記、設計§18、検証記録§1末尾/§2/§3/§4/§6/§7、`bundle-ba5b-final-1.txt`、before/after manifest、`unit-tests-ba5b-final-1.log`、`test-results-ba5b-final-1/` 262 XML、`skip-breakdown.txt`、`mandatory-cases.md`、`diff-manifest.txt`、`patrol-ba5b-equipment-gate.md`）
- モデル/担当: SubQ Savant 1.4 max（独立・読取専用・新規セッション）

## 判定: P0=0 / P1=0 / P2=2（残置、新規P0/P1なし）

## 確認済み

- `bundle-ba5b-final-1.txt` のbefore/after manifest SHA-256は両方 `4E4E9727A5C6497C978946A59132ED527943BBAD616EE1C5E10EE58623FEFD39` で一致、`candidate_unchanged_during_run=True`、HEAD `eafb3052` は現物一致。ログにUP-TO-DATEなしで8モジュール`:test`実行・BUILD SUCCESSFUL（exit 0）。
- 元XML262本を独立再集計し **2,592 tests / failures 0 / errors 0 / skipped 16**、XML結合SHA `E29C0FA7D9577D3E9306181C5B02A13572E58BAC9941B3CC69841AE4FEABD780` 一致。ログSHA `52DDFEBD0EF7BF7D49F87C09CBB68129942F78F38A13C52B2BEE947E55FC66AE`、提出計画SHA `07A54B04887E9DD96A179BB1E963F461BB0F548B4618B956EE0AE137C2C7F733` / 設計SHA `32A2715D7D2C99163927832CF53098E850BC6B744D27373B1BC26BA55B51AFF5`、Core証拠5ソースSHAがbundle・現物一致。
- `d627-final-2`は検証記録§2/§4/§7の履歴記述のみで最終証跡に未使用。`diff-manifest.txt` 5,049エントリ全件を実測照合し欠落0・SHA不一致0。skip16はXML実測と`skip-breakdown.txt`が完全一致し合格に不算入。`mandatory-cases.md`記載のメソッド名51件はすべて最終XMLに実在（ba5bの`EquipmentOrderCoordinatorTest` 3件含む）。
- 共通装備ゲート（08:03決定）: 本番生成点は`FuguVillagerBridgePlugin.java:180`の公開14引数ctorのみ（常時true委譲）。package-private 15引数ctorはテスト専用で本番呼出なし。`createEquipmentQuoteAsync`/`commitEquipmentPurchaseAsync`はworker投入前に`PURCHASES_DISABLED`拒否。`recoverPendingOnStartupAsync`は非ゲートで起動時実行。Combat/Cooking/Fishing/Lounge/Market/TV等は単一facade経由で呼出元非依存。計画/設計/検証/パトロールの記述はコードと整合。
- 返金: `markCoinRefundConfirmed`は注文・所有者・REFUND_PENDING・固定キー・金額をSQL束縛し同一内容のみ冪等。材料保留とは別状態でstate/reason/material不変。現行実装差（終端失敗理由を特定せず再読不能時はキャッシュ参照でコイン確定表示し得るが、材料受領/終端/解除/再送許可ではない。コイン0は送金なし）は計画336行・設計626行に同一文言で明記され、目標契約と分離。v4 fail-closedは状況不明案内で、保留ゼロ/個別返金済みと表示しない方針（実コードも汎用照合待ち文言で誤表示なし）。
- パトロール: d627 4体＋ゲート再確認＋最終統合（再確認P0=0/P1=0/P2=0）と、ba5bゲート確認（P0=0/P1=0/P2=2）は検証記録§3と一致。Dot結果未記入は提出前として妥当。

## 残置P2（文書記載どおり）

- テスト用false seamが同packageから呼出可能（本番呼出なし）、worker/verifier等の呼出数は直接未計測。
- 既存の残置（コイン0一部混在表示、コイン確定済み行再記録false・述語state/時刻符号非検証、callback/markCoin COMMIT不明直接テストなし、deliverItem死蔵、手動照合/解除コマンドなし、実Bukkit本人受領・復旧・配備、隔離ライブ2回連続・統合後回帰・本番・field19・実ItemStack/RECOV本番codec・ロード済みCore JAR同一版未確認/別承認）は§7記載どおり。
- 本判定は統合・CLOSED・ライブ・本番の承認ではない。

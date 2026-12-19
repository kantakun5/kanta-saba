# B-302 再々パトロール D（横断 B/D/L3/L4）— 結果

- 実施: 2026-12-20 / SubQ Savant 1.4 Free (max) 独立パトロール（Read-Only）
- 対象: `d3e5d6b9`（P2-1 修正含む）、`14bd7b84`（L3 docs）、契約追補 R10
- 判定: **GO 可** — P0=0 / P1=0 / P2=0 / P3=3

## P2-1 解消確認
- `MilestoneService` の `FULFILLED_PROVEN` 厳密照合（operationId/payloadSha/itemSha/proofStage）後に `blockReasonExcluding(ROUTE_DELIVER, "milestone-deliver:"+rewardKey)` を必須化。ブロック時は警告ログのみで `return`、`ISSUED` 保持（消費・アンカー追記なし）。`anchorPending` と `DELIVERED_CONFIRMED` 保存はゲート後にのみ到達。呼出し元は adopt 経路と confirm 周期の 2 系のみで双方同ゲート通過。テスト `provenConsumptionBlockedWhileGenerationMismatched` 実在（世代不一致中 ISSUED 維持・deliveredCount=0、復帰後 DELIVERED_CONFIRMED）。

## `d3e5d6b9` 他の変更点（B/D 観点）
- EarlyEconomyGuard 常時登録（アンカー/manifest 検証前、watchdog 二重登録なし、機能は有効化しない）。
- reload バリア（preprocess で閉→in-flight 待機→再検証成功時のみ再開、失敗時閉維持、既定 OFF 不変）。
- `UpgradeService` STOP_UNRESOLVED（COMMITTED 証明時のみ apply、NOT_FOUND は PREPARED へ戻し再認可＋プローブ後のみ課金、証明不能は保留）。
- `LifeXpJournal/Service`（NO_GRANT 孤児は実エントリ＋高水位両証明時のみ解決、held 系 outcome もアンカー確定、不確定は予約保持・停止）。FailClosedEconomy 1MB ローテーション、`getBalance=-1.0` 不変。
- 既定 OFF 4 フラグ false、保護ルール・承認境界維持。

## L3 docs と実装の整合
- アンカー既定 `<serverRoot>/fugu-restore-anchor/`（plugins 外、stage 管理外）と `resolveAnchorFile` の plugins 内パス拒否が一致。
- `generation-pins.json`・`fail-closed-economy-audit.jsonl` の stage managed patterns と実書込みパスが一致。
- `restore-generation.json` の `axBackupGenerationId` 必須は欠落時に A/B/F 全経路ブロックの実装挙動と一致。

## P3（GO を妨げない）
1. deliver アンカー孤児の自動解決経路なし（`anchorConfirmed` 戻り値無視、確定失敗・保存後クラッシュで `milestone-deliver:<rewardKey>` PENDING 残留→以後の deliver 確定がゲートで停止し得る。権利喪失なし・fail-closed。起動時再確定または運用手順追記が望ましい）。
2. 契約追補 §3.7 の `life-xp/*.json`・`life-xp-state.txt` 表記が実装（単一 `life-xp-journal.jsonl`）と不整合（L3 docs/INFRASTRUCTURE は正）。追補側の表記追随が望ましい。
3. Economy 監査ローテーション先 `.jsonl.1` が stage managed patterns 外（証跡用途のみ、権限・課金判断に影響なし）。

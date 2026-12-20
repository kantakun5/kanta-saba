# B-302 実装パトロール D（横断 B/D/L3/L4）— 結果

- 実施: 2026-12-20 / SubQ Savant 1.4 Free (max) 独立パトロール（Read-Only）
- 対象: HEAD `ccd1d83b`（L0〜L4 実装・全機能既定 OFF）
- 判定: **GO 不可** — P0=0 / P1=2 / P2=6 / P3=4

## 確認済み良好点
- 既定 OFF 4 フラグ＋`interval-minutes: 5`、無効時は既存パネル/actionId/OP 確認フロー不変。
- 保護ルール（本番/pins/secrets/STATUS/NEXT-CONTEXT/人 OP 名）非接触、承認記録適切。
- トークン 29 字形式・最終字 2bit 検証・128bit SecureRandom・TTL・上限・原子的 remove・session/panel 世代/段階/種別/対象/価格固定。
- マイルストーン恒久キー、FOUND 時 executeReward 不呼出し、正規 ID マップ、PDC 検証、guard の Companion/権限/owner/PDC 検証。
- 文書数値整合、シナリオが未検証範囲を明記。

## P1
- **P1-1 FULFILLED_PROVEN の同一性照合が弱い** (`MilestoneService.java:491-515`): operationId がどちらか null でも成立、payloadSha256 は非 null のみで claim.payloadJson/itemSha256 と未比較 → 別 payload の受領証明でも DELIVERED_CONFIRMED にし得る。修正: `result.operationId == claim.operationId`（両方非 null）、`result.payloadSha256 == sha256(claim.payloadJson)`、`claim.itemSha256 == sha256(decoded item_b64)` を必須化、不一致は隔離、否定テスト追加。
- **P1-2 復元世代の正本間照合が未実装で不明を OK 扱い** (`RestoreCoordinator.java:12-20,136-173`, `MilestoneService.java:40-43`): 照合はローカル manifest/アンカー/台帳のみ。Core restore ledger・Life DB・Ax バックアップ世代は API 不足で未照合のまま A/B/F 新規処理を許可。修正: Core/Life/Ax の read-only 世代 API を用意し全一致必須（Core=`restoreLedgerBaseline`、Life=新規 read-only 世代照会、Ax=manifest 世代＋probe 行/スナップショット）。不明・不一致は A/B/F 新規処理 OFF、既存権利保持。用意できるまで新規処理 OFF 固定。検証記録に未達を明記。

## P2
- `adoptFound` が QUARANTINED を ISSUED へ自動復帰（隔離は自動処理しない契約違反）。
- Core 再構築後に「未終端 claim 1 件」を維持せず複数 ISSUED を採用可能。
- `FAILED_DEFINITE` 段階が残ると同段階が永久に「処理中です」で阻塞、運用者解決手順なし。
- パネル上限ちょうどの clamp 欠落保証テストなし（`maxInputsStayWithinActionLimit` は <= のみ）。
- mt トークンの confirmationStage を実行時再照合していない。
- 選択対象消滅時に先頭ミニオンを暗黙選択（選択破棄・無操作が望ましい）。
- テスト証跡（ケースID・結果・候補SHA・環境）が未整備で rerun ログのみ。

## P3
- `MinionHubPanelProvider` 重複 import。
- milestone-deliver の `anchorConfirmed` に対応する `anchorPending` なし。
- `UpgradeService.start` がメインスレッドで loadAll＋fsync 保存。
- 「受取待ち」メトリクスが隔離件数を合算し紛らわしい。

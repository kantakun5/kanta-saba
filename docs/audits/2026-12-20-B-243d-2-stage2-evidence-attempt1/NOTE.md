# B-243d-2 Stage 2 証跡 attempt 1（失敗試行・未改変保存）

- **実行日時**: 2026-12-20（UTC `2026-12-20T11:19:16Z`〜`11:25:45Z`）
- **判定**: `overallOk=false`（`errors=6`）
- **パック生成・静的検証・実ベータ未接触・`pins.json` 不変**: すべて PASS（成果物は後続 PASS 証跡 `...stage2-evidence-pree4/`・最終 `...stage2-evidence/` と同一構成。最終構成は e4 承認統合により 100 JAR／manifest 542 エントリへ拡張）

## 検出された 6 エラーと原因（実装バグではなく初期ランナー判定基準の過不足）

1. `boot1 datapack list does not show fugu_b243c_e1_overrides enabled`
   - Paper の RCON `datapack list` は長い一覧を `...` で省略するため文字列に現れない。一方 Boot1 ログには `Found new data pack file/fugu_b243c_e1_overrides, loading it automatically` が出力され、データパックは正常ロード済みだった（`datapackLogFound=true` / `datapackNewPackLogFound=true`）。判定を RCON またはログ証跡の OR に修正。
2. `boot1 unexpected wildcard/non-loopback endpoints: 0.0.0.0:8165, 0.0.0.0:8166`
3. `boot2 unexpected wildcard/non-loopback endpoints: 0.0.0.0:8165, 0.0.0.0:8166`
   - `0.0.0.0:8165`（FuguCore 統合 RP）と `0.0.0.0:8166`（FuguRpg）は既存ベースライン Fugu プラグインの既知待受（B-219）。許可リストへ追加し、海外新規外部プラグイン待受は引き続き 0 件要求。
4. `LuckPerms H2 verify failed rows=0 matchesSeed=False error=H2 probe exit=1`
   - ランナーの Java プローブが LuckPerms H2 スキーマの列名を `group_name` と誤認（実際は `LUCKPERMS_GROUP_PERMISSIONS.NAME`）、かつ認証を空ユーザー/空パスワードで試していなかった。列名を実スキーマ（`NAME` / `PERMISSION` / `VALUE`）へ修正し、空認証＋`;NON_KEYWORDS=VALUE` を第一候補に変更。
5. `boot1 Fugu severe error count expected=0 got=1`
6. `boot2 Fugu severe error count expected=0 got=1`
   - 内容は `[FuguVillagerBridge] purchase-orders.db absent without a valid init approval; purchases fail closed (no database created)` の 1 行。B-309 設計の初回 `init-approval` 未発行クリーン環境における fail-closed 期待通知（決済停止のみ）。既知期待通知 `expectedInitApprovalAbsentNotices` として分類し、それ以外の Fugu severe 0 件は維持。

- 本フォルダの証跡ファイル（`stage2-summary.json`・ログ・JSON）は失敗時点のまま未改変で保存している。修正後の再実行結果は `docs/audits/2026-12-20-B-243d-2-stage2-evidence/` を参照。
- 実 `C:\Users\12100f\Desktop\26.2 beta`・`distribution/client-installer/pins.json` は本試行でも未変更（`pins.unchanged=true`, `realBeta.unchanged=true`）。

# B-302 隔離検証後フォロー確認（L4 シナリオ修正・隔離証跡）— 結果

- 実施: 2026-12-20 / SubQ Savant 1.4 Free (max) 独立確認（Read-Only）
- 対象: `7eac9eeb`（L4 シナリオ修正）、`docs/audits/2026-12-20-B-302-evidence/`、検証記録、承認境界
- 判定: **GO 可** — P0=0 / P1=0 / P2=0 / P3=5

## 確認結果
- **シナリオ修正は妥当**: `distribution/live-test/lib/log.mjs` の `waitFor` は `match[0]` のみ返す。旧コードは戻り値に `.*` を後付けマッチし取得不能だった。修正後は `[^\r\n]*` で行全体を取得し `FuguMinionBridge enabled intervalMinutes=<n> capCoins=<n>`（`FuguMinionBridgePlugin.java`）と一致。他シナリオ（`log.mjs` 未変更、`minion-autosell.mjs` は元々行全体取得）への影響なし。
- **PASS 証跡 4 本を確認**: `b302-minion-overhaul-run1/2.json`（pass=true・steps=7）、`minion-autosell-run1/2.json`（pass=true・steps=6）。各 `newErrorCount=1` は既知の `FuguProposalBridge DEVELOPMENT shared secret` のみ、`fuguOrViaErrorCount=0`、`configByteMatch=true`、ops/properties SHA 前後一致、Via jar 削除、nodeExit=0、lease 解放。run1/run2 差分は時刻・leaseId のみで改ざん疑いなし。
- **stage 失敗**: `-Stage` は preflight `FAIL LOCAL_HASH fugu-core-plugin`（期待 `b0d4b293…` / 実測 `9b799316…`）で中止、target untouched、以降書込みなし。
- **生成物整合**: `slot2-postrun-restore-generation.json` と `slot2-postrun-generation-pins.json` は同一 generationId・bootstrap Ax 世代で相互整合。`slot2-lastboot-relevant-log.txt` に想定外例外なし。初回不成立ログの `got: FuguMinionBridge enabled` も修正理由と一致。
- **承認境界**: 実装着手・隔離検証のみ承認。検証記録は未実施項目を明示し越境なし。`messages.yml` 独自版 3,186 B の現状が「退避→適用→復元」記録と整合。`interval-minutes` 復元後の値 `10`（SHA 先頭 `276E6B3D`）が復元前値と一致。

## P3（GO を妨げない・対応状況）
1. シナリオコメント「plugin's 5-minute fallback default itself is pinned by the unit tests」は微過大（単体テストが固定するのは同梱 `config.yml` の 5。コード側 fallback 5 は `getInt` 既定）→ コメント是正済み。
2. 「real-client panel shape in minion-overhaul-ui」は V-14 未実施のため「will additionally be pinned … once V-14 is approved and run」へ是正済み。
3. `messages.yml` 拒否の生ログ・復元マニフェスト未添付 → `slot2-axminions-migration-notes.txt`・`slot2-prebackup-manifest.sha256.txt` を証跡へ追加。
4. 証跡・検証記録が未追跡 → 本コミットで追跡。
5. `.log` 末尾の文字化け（PowerShell 出力エンコーディング）は判定行（`EXIT 0` 等）に影響なし。

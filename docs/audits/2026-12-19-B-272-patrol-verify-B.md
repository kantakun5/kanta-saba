# B-272 独立検証パトロール B（Core 非配置スモーク・記録整合性）

- 実施: 2026-12-19
- 担当: `opencode-go/subq-savant-1.4-free#max`（独立 Read-Only）
- 対象: `b272-core-absent-smoke.mjs` / `b272-core-absent-smoke.ps1` / `2026-12-19-B-272-core-absent-smoke-report.md` / `verification.md` §4.1・§4.3・§4.4 / 台帳 §5 追記 / 各証跡 JSON・latest.log / 設計メモ §2.2・§4.3、計画書
- 基準: HEAD `2942678a`

## 結果

**VERDICT: PASS** — `P0=0 / P1=0 / P2=0 / P3=7`

### 指摘一覧（すべて P3）

1. **[P3] `verification.md:122`・`core-absent-smoke-report.md:118`・台帳 `:235`** — 「`paper.jar`＋対象 4 JAR のみ」は実行時と不一致（live-test が ViaVersion/ViaBackwards 2 本を一時追加し終了時に削除。実行時 plugins 6 JAR・`FuguCore` 不在は不変）。→ **「準備時は 4 JAR のみ・実行中は Via 2 JAR 一時追加（終了時削除）」と明記修正済み**。
2. **[P3] `core-absent-smoke-report.md:1,78,106-108`** — タイトル・本文の「準備レポート（未実行）」が実行結果と矛盾。→ **タイトルを「検証レポート」へ変更し、旧節を「実行前の記録」と注記済み**。
3. **[P3] `verification.md:127`・report:139・ledger:235** — 「設計 §2.2 の想定内」は正しいが、設計 §7.1 の検証項目「Core 非配置で任意依存 4 本がロードでき」は未達。→ **「§7.1 の当該項目は未達（1/4 実証）」を追記済み**。
4. **[P3] report:140・verification:127・ledger:235** — 「L0 の単体テスト（seam 強制）」のレーン名が不正確。→ **「各モジュールの Compat 単体テスト（`RaidActionBarCompatTest`・`PotionsActionBarCompatTest`・`LoungeActionBarCompatTest`・`MobActionBarCompatTest`、seam 強制）」へ修正済み**。
5. **[P3] `b272-core-absent-smoke.ps1:40`** — `$BuildDirName` 固定のため別 worktree では再生成先と食い違う（安全側で REFUSAL）。→ **`fugu-env.ps1` の `Get-FuguBuildRoot` から動的解決するよう修正済み（構文解析 PASS）**。
6. **[P3] `b272-core-absent-smoke.mjs:51`** — `LOUNGE_RE` が広く、プラグインの多い枠では誤 PASS の可能性（今回 ephemeral では誤 PASS なし）。代替経路失敗時の `emptyInWindow` が `POTIONS_RE` で計算される箇所あり。→ **残置（隔離専用ツール・実害なしとして記録）**。
7. **[P3] `verification.md:96`** — coord lease ID が証跡 JSON から照合できない（`-NoCoord` のため `coordLeaseId` 空）。→ **取得・失効時刻と lease ID を検証記録へ明記済み**。

### 確認済み主要項目

- **記録一致**: JSON `durationMs=129773`・`pass=false`・`fuguOrViaErrorCount=17`・`newErrorCount=21`、FuguRaid `windowCount=10 / nonEmpty=10 / emptyInWindow=0 / pass=true`（`▲ 2F へ上昇 [░░░░░░░░░░] 2.0s`）、MobBridge 90 秒 `count=0`。`latest.log` で `FuguRaid enabled`、`FuguPotionsPlugin.onEnable:52` の `TraderEquipmentProvider`、`LoungeEconomy.<clinit>:31 → FuguLoungePlugin.onEnable:116` の `AccountId`、`CrazyPackSpawner.spawnPack:204` の `ServerDayQuery` を確認。ポート 1127/25579 も一致。
- **証跡の完全性**: コミット済み JSON・latest.log は保全先オリジナルと SHA-256 一致（JSON `24A0BFF6…` / log `3D309FF6…`）。2-Bot 4 本の JSON も原本と SHA-256 一致。
- **誇張なし**: 各記録が「1/4 実証・3/4 は既存依存で不可」「4 モジュール動作とは記録しない」と明記。依存は git blame で B-272 以前（TraderEquipmentProvider 登録 2026-12-16、AccountId 2026-12-06、ServerDayQuery 2026-12-05）と確認。CrazyPackSpawner の B-272 差分はアクションバー行のみ。
- **2-Bot ライブ**: Run1 67,054ms / Run2 65,816ms、9/9 ステップ、A/B 出力、パケット件数（A 区間 1・B 区間 1・累計 2、空 0、Bot2 0）、`fuguOrViaErrorCount=0`・`newErrorCount=1`、A 期限 `1797654289316 > polledAt 1797654288173`、b173 98,430ms / 103,327ms・5/5 が JSON と一致。run 名 4 件も実在。
- **ツール安全性**: `Assert-EphemeralPath` は固定 ephemeral パスの完全一致のみ許可、1127/25579 使用中拒否、他プロセス非停止、証跡保存後に削除。`-Force` も正確一致パス限定。CRLF 経緯記載は妥当（作業ツリー CRLF 311・LF 0・BOM なし、`.mjs` は LF。repo 格納は LF で `core.autocrlf=true` 依存）。
- **保護・秘密**: 証跡 JSON/latest.log に RCON パスワード・本番パス・人 OP 名なし。`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は未編集（main...HEAD 差分なし）。

# B-272 main 統合 再パトロール A（cooking 統合差分）

- 実施: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max・独立 Read-Only）
- 対象: `git diff 17073a3f HEAD -- fugu-cooking/.../StationListener.java`・`CauldronCookingManager.java`・`KitchenStationManager.java`・`SkilletCookingManager.java`、`merge-integration-report.md`
- 基準: HEAD `a58da75e`（main `17073a3f` 取り込み後）

## 結果

**VERDICT: PASS** — `P0=0 / P1=0 / P2=0 / P3=1`

### 指摘一覧

1. **[P3] `merge-integration-report.md:5,36`** — §2 の `StationListener` 行が `+9/-8`（`17052594` 時点）のままで、最終 HEAD `a58da75e` の実測 `+11/-10`（import 1 行＋置換 10 件）と不一致。冒頭 HEAD も古い。→ **実装エージェントが HEAD 基準へ更新済み（§2 に旧件数も併記）**。

### 確認済み主要項目

- **新規移行 2 件**: `StationListener` の `sendBossDishLockedWarning`（:599）・`sendRefinedResidueStartBlockedWarning`（:629）が `ActionBarOutbox.show("FuguCooking", player, Component.text(...))` へ置換。継続行（文言連結・色）は main と完全一致で構造・色・順序不変。メソッド本体・呼び出し側も不変。
- **main 新機能の保持**: `17073a3f..HEAD` の cooking 4 ファイル計 `+87/-83` は全行が import 追加または移行置換のみ。移行以外の追加/削除行は 0（Cauldron +18/-17・17 件、Kitchen +36/-35・35 件、Skillet +22/-21・21 件、StationListener +11/-10・10 件）。B-268 ボス料理ロック・精製残渣・ゲート OFF 警告等の main 新機能は無傷。
- **整合**: 4 ファイルとも `import dev.fugu.api.actionbar.ActionBarOutbox;` あり。cooking 全体の Outbox 91 件すべて owner=`FuguCooking`。unwrap 漏れ・括弧・型異常なし。
- **テスト**: cooking テストは main と完全同一（無改変）。独立実行 `:fugu-cooking:cleanTest :fugu-cooking:test` → **BUILD SUCCESSFUL、317 件 / 31 suites / failures=0 / errors=0 / skipped=0**。
- **直接送信**: `fugu-cooking/src/main` に `.sendActionBar(` 0 件。

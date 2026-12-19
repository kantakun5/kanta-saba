# B-272 main 統合 再パトロール C（マージ全体の完全性）

- 実施: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max・独立 Read-Only）
- 対象: マージコミット `17052594`（親: main `17073a3f`／B-272 `a621a924`、merge-base `b58228c0`）、`git diff 17073a3f HEAD`、両側変更 7 ファイル、検証ツール・証跡、`merge-integration-report.md`
- 基準: HEAD `a58da75e`（統合修正コミット `a58da75e` は当時の HEAD）

## 結果

**VERDICT: PASS** — `P0=0 / P1=0 / P2=0 / P3=2`

### 指摘一覧

1. **[P3] `merge-integration-report.md:36,38`** — §2 の差分件数がマージコミット `17052594` 基準（StationListener +9/-8、AlchemyCauldronManager +33/-32）で、最終 HEAD では +11/-10・+36/-35。結論「移行行のみ・損失なし」は HEAD でも成立。修正案: HEAD 基準に更新または時点明記。→ **更新済み**。
2. **[P3] `merge-integration-report.md:5,7,93`** — 「HEAD: `17052594`」「git commit はしていない」が実態（`a58da75e` でコミット済み）と不一致。→ **更新済み**。

### 確認済み主要項目

- **main 側保持**: `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` は main とハッシュ一致（`886ec6bd…` / `478662d4…`、差分空）。main のみ変更 234 ファイル中、HEAD で main と異なるのは意図的な追加移行対象 `BossToolCraftListener.java` のみで、B-268/B-281/B-269 等はすべて保持。
- **当ブランチ側保持**: B-272 のみ変更 193 ファイルはすべてマージ前 `a621a924` と同一（差分なし）。両方向とも削除 0 件。検証ツール（`b272-actionbar-arbiter.mjs`・`b272-core-absent-smoke.mjs`・`b272-core-absent-smoke.ps1`・`ActionBarArbiterBotScenario.java`）・証跡 68 ファイル残存。`FuguClientBotMod.java` は main の `chat-buttons-ui`（85 行）・`voice-input-settings-ui`（385 行）と B-272 の `b272-actionbar`（354 行）をすべて保持。
- **予期せぬ変更なし**: main→HEAD 202 ファイル = B-272 193＋両側 7＋crafting 追加移行 1＋統合レポート 1。pins・設定・本番・秘密混入なし。両側変更 7 ファイルは移行行のみ（移行以外の追加/削除 0 行）。
- **テスト保持**: main 側テスト 19 件は削除・改変なく HEAD で main と同一、B-272 側テストも無傷。6 箇所の行番号（599/629/520/1328/1449/271）・直接送信 5 箇所の記載は実差分と一致（テスト再実行は Read-Only のため未実施、指揮官の 16 モジュール 4,158 件 PASS 記録とは整合）。

# B-272 独立検証パトロール A（実クライアント検証ツール・証跡整合性）

- 実施: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max・独立 Read-Only）
- 対象: `ActionBarArbiterBotScenario.java`（新規）、`FuguClientBotMod.java` 差分、`2026-12-19-B-272-real-client-impl-report.md`、`2026-12-19-B-272-visual-qa.md`、`docs/audits/2026-12-19-B-272-evidence/real-b272-run1|2/`・`real-raid-reborn-run1|2/`、`verification.md` §4.2、台帳 §5 項目 4
- 基準: HEAD `2942678a`

## 結果

**VERDICT: PASS** — `P0=0 / P1=0 / P2=1 / P3=6`

### 指摘一覧

1. **[P2] `ActionBarArbiterBotScenario.java:471`（クラスコメント :39-40）** — `trigger_b` ステップ詳細の固定文言「overwrites A within 2s lease」が、実測 `aToQuickMs`（Run1 2,584ms・Run2 2,556ms）と自己矛盾する（`verification.md` の留保記載は正確）。修正案: 文言を条件分岐または「on screen」に弱める。→ **指揮官判断: コード・証跡は現状のまま（既知 P2 として記録。文言のみの不一致で判定・証跡には影響なし）。`verification.md` に既知事項として明記済み**。
2. **[P3] `ActionBarArbiterBotScenario.java:138-146,660,664`** — 実装報告の「撮影書き出し完了を最大 3 tick 待つ」はコードの実挙動（`screenshotInFlight` を見ず 3 tick 後に終了）とやや不一致。成功経路に影響なし。
3. **[P3] `ActionBarArbiterBotScenario.java:282,746`** — metrics の `setupToTriggerGapMs` は定数 11,500 の出力（実測ではない）。再送コマンド時に `setupSentAtMs` を更新しないため、再送時は A まで 10 秒未満になり得る。
4. **[P3] `verification.md:112`** — 連続フレームの `capture-summary.txt`・`timing.tsv` が証跡へ未同梱（fps=10・166 枚・errors=0 は実在確認）。→ **証跡へ同梱済み（`frames-capture-summary.txt`・`frames-timing.tsv`）**。
5. **[P3] `real-client-impl-report.md:6,109-110`** — 「未実行」表記が実装時点のまま。→ **冒頭に実施済み参照の追記済み**。
6. **[P3] `verification.md:115`** — 「3 層で到達」の表現はダブルタップ層が実 Companion で発火しない点を踏まえ「3 層を重ねて到達を試みる」が正確。→ **表現修正済み**。
7. **[P3] `ActionBarArbiterBotScenario.java:771-772`** — `report.json`/`summary.json` のスクリーンショット path に `C:\Users\12100f\...` の絶対パスが残る（秘密・本番パス・人 OP 名はなし）。次回以降は相対名推奨。

### 確認済み主要項目

- **スコープ**: `git diff 42c89b61..78b2fc23` は `clientBot` 新規シナリオ 878 行＋`FuguClientBotMod.java` 登録分岐 +8 行のみ。製品コード（`src/client` 等）・`real-client-test.ps1` は無変更。HEAD `2942678a` までの追加差分も core-absent smoke の文書/スクリプトと記録更新のみ。
- **シナリオ実装**: tick 駆動ステートマシン、撮影中停止（`screenshotInFlight`）、撮影エラー伝播、120 秒ハードタイムアウト、失敗時キー解放＋FAIL レポート、8 枚未満で PASS にしないゲート、JSON エスケープ、パック確認ダイアログ処理、cleanup コマンドは妥当で P1 級なし。
- **3 層の根拠**: `PetRpgService.java:1713-1726` の `!hasEmoteChannel` ゲート、`PetNetworking.java:37-38` の `fugu:pet_emote_s2c` 登録、STOP 報酬（`PetCompanionBridge.java:604-621`）と QUICK_PET（同 :667-678）が同一の `performWildOrMountPetting`＋`ActionBarOutbox.show("FuguPlayerUx", ...)` に到達する点はコメント・報告と一致。`FUGU_BOT_FRAMES_DIR` は `FuguClientBotMod.java:19` でシナリオ非依存に登録され `FUGU_BOT_FRAMES_FPS` 上書きと整合。
- **証跡数値の一致**: 全 `report.json`/`summary.json` を UTF-8 パースし、`verification.md` §4.2 の数値（Run1 26,803ms・8 枚・quickPetSent=true・3.00m・aSent 19631・bQuick 22215・差 2584ms、Run2 26,643ms・8 枚、raid-reborn Run1 46,293ms・12 steps・10 枚、Run2 47,700ms・12 steps・10 枚）と一致。PNG 全件ヘッダ正常・サイズ一致。
- **誇張の有無**: リース期限内後勝ちは 2-Bot 側で確認し、実クライアント Run は期限外（2,584ms）と留保。WebP アニメ再生未確認（コンタクトシート代替）も明記。Visual QA PASS と P3×2 は証跡と整合し、未検証を検証済みとする記載なし。
- **秘密・保護**: 証跡全体で password/API キー/webhook/token 等の値・人 OP 名 5 名・本番パスは検出されず。台帳 §5 項目 4 の追記も証跡数値と一致。

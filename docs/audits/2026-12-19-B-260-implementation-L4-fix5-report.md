# B-260 L4 追加修正報告（改訂5・座り猫ゲート誤検知修正）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / 新規セッション `ses_d73bd5f72ffeAufVxx21zg9I3k`）
- 状態: 修正完了・`node --check` exit 0（ライブ未実行・独立検証は指揮官側）

## 背景
rev5 JAR 配備後のライブ2回で、座りテイム済み猫の pitch が 0° と -40° を往復し旧ゲート `Math.abs(p) > 1` が失敗した。解析の結果、これはプラグインの不具合ではなく、Paper 26.2 の `Cat.registerGoals()` にある `LookAtPlayerGoal(Player, 10.0f)` により座り猫が近くのプレイヤーを見上げ、頭 pitch 上限 -40° に張り付く自然行動だった（ヘドバン SMALL グループの負 pitch は最大 -31.68° で -40° には到達せず、下向きノッドは正 pitch）。詳細は `docs/audits/2026-12-19-B-260-live-b165-rev5-cat-gate-analysis.md`。

## 変更ファイル（1件のみ）
- `distribution/live-test/scenarios/b165-jukebox-sync.mjs`

## 変更点
- 猫ゲートを `Math.abs(p) > 1` から「正の pitch（下向きノッド）> 1° が1つでもあれば失敗」へ変更（`const catDown = pitches.cat.filter((p) => p > 1)`）。負の自然な見上げ（-40° 含む）と 0 付近の揺れは許容。
- エラーメッセージへ `downward pitches=...; all=...` を追加。
- コメントを正確化（座り猫は移動せずヘドバン対象外だが、`LookAtPlayerGoal(Player, 10.0)` で自然な見上げ -40° があり得るため正 pitch のみを痕跡と判定）。成功時 `catNote` を `"sitting tamed cat untouched (no downward headbang; natural look-up allowed)"` に変更。
- 猫召喚位置・BOT位置・他ガード・NoAI checks・finally・タイムアウト・他ステップは不変。

## 確認
- `node --check distribution/live-test/scenarios/b165-jukebox-sync.mjs` → exit 0（実装者・指揮官とも）。
- ライブ実行・独立パトロールは未実施（指揮官側で再パトロール・ライブ再実行）。

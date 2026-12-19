# B-260 L4 追加修正報告（改訂5・ブタ OFF ゲート誤検知修正）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / 新規セッション `ses_d73ac8759ffeLlEDWjX005a7Ml`）
- 状態: 修正完了・`node --check` exit 0（独立検証・ライブは指揮官側）

## 背景
rev5 JAR 配備後のライブ run3/run4 で Step 7 の `/jb headbang off` 後ブタ pitch ゲートが失敗した。値は `0 → -9〜-17` の自然な見上げで、Paper 26.2 の `Pig.registerGoals()` にある `LookAtPlayerGoal(Player, 6.0f)` により、OFF 待ちの間にランダム散歩したブタが近くのプレイヤーを見上げたもの（`RandomLookAroundGoal` は pitch 0）。ヘドバン QUAD の下向きノッドは正 pitch（onBeat 約 +26.9〜+40）、負の自然な見上げは常に `p <= 0` のため、旧 `pitchRange > 2` は誤検知だった。

## 変更ファイル（1件のみ）
- `distribution/live-test/scenarios/b165-jukebox-sync.mjs`（+16 / −3）

## 変更点
- OFF 後ゲートを `pitchRange(pitches.pigB) > 2` から `const pigOffDown = pitches.pigB.filter((p) => p > 1); if (pigOffDown.length > 0) throw ...` へ変更（エラー文に `downward pitches=...; all=...`）。負の自然な見上げ・0 付近は許容。サンプル数 <4 チェックは維持。
- コメントに `Pig.registerGoals()` の `LookAtPlayerGoal(Player, 6.0f)`・`RandomLookAroundGoal`（pitch 0）・QUAD の pitch 範囲（onBeat 正 約 +26.9〜+40、offBeat 負側最大 約 -28.8）を追記。
- 成功時 return サマリを `offRange=...` から `offDown=${...filter(p>1).length} (rawRange=...)` に変更。
- ブタ召喚位置・BOT位置・他ゲート・NoAI checks・`finally`・240s タイムアウト・`pitchMoving`/`pitchRange` の他用途は不変。

## 確認
- `node --check distribution/live-test/scenarios/b165-jukebox-sync.mjs` → exit 0（実装者・指揮官とも）。
- ライブ実行・独立パトロールは指揮官側で実施。

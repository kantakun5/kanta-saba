# B-260 改訂5 追加修正 独立パトロール F5T（ブタ OFF ゲート誤検知修正の確認）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d73abefc3ffeD0Ew5UIxmy0vYv`
- 対象: コミット `d7809318` の `b165-jukebox-sync.mjs` 差分（親差分は docs のみの `6d73409a`、mjs 差分は `832f39a2` 比と同一）、run3/run4 ログ、L4 fix6 報告、Choreography/Service/BeatAnalysis 該当行、Step 7 全体
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=0 / P3=2）

## 重大度別指摘表

P0 / P1 / P2: なし

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3 | `b165-jukebox-sync.mjs:2156-2175,2294` | サンプリングの理論上の取り逃し余地。`pollPhase(8,"pigB")` の間隔（sleep 200ms＋逐次 RCON）がビート周期（約455〜500ms）の整数倍に一致し負ローブに位相固定されれば正 pitch を取り逃す原理的可能性。正 pitch 連続区間は周期の約7割（onBeat ±110ms 約220ms＋offBeat 正ローブ）で 8 サンプルでは実リスク低く、受入を阻害しない | 任意: タイムスタンプ付与・ラウンド追加・間隔に揺らぎ |
| P3 | `b165-jukebox-sync.mjs:2298-2309` | 表現の一般化・省略（結論は正しい）。(1)「BOT1/BOT2」は本ハーネスでは BOT2 が約80m遠方で現実的には BOT1 のみ。(2)「自然な見上げは p<=0」はプレイヤーがブタの上方にいる本ハーネス形状でのみ成立。(3) calm 最小値は pitchEnergy 床 0.55 と calm 0.80 の明記がない（実最小 +26.96）。(4) offBeat 正ローブ（最大約 +28.8）への言及がない（検出に有利） | 任意: コメント文言の限定のみ（ロジック変更不要） |

## 確認した整合点（要点）
- **ゲート判定**: run3 は `range=13.8, pitches=-13.8,-10.3,-9.2×5,0.0`、run4 は `range=16.8, pitches=-16.8×6,0.0,0.0` で全サンプル `p<=0`。旧 `pitchRange>2` は誤検知、新ゲート `p>1` は正しく許容。ON 時 QUAD の下向きノッドは onBeat 最小 `(26+14×0.55)×0.80=+26.96`（上限 +40 クランプ）、offBeat 負側最大約 -28.8、Service は ±40 クランプ＋`lookAt`（正 pitch＝下向きターゲット）で、継続していれば正 pitch が現れる設計と整合。
- **取り逃しリスク**: onBeat 窓 ±110ms（約220ms/周期）＋offBeat 正ローブで正 pitch>1 の連続区間は周期の約7割、8 サンプル・ステップ約200〜300ms で複数周期にわたり検出される。位相固定はステップ≒周期の場合のみで現実的リスク低い。
- **自然な正 pitch が出ない形状**: BOT1 はブタと同足元Yで目線が上方（実測の負 pitch が裏付け）、BOT2 は約80m遠方で `LookAtPlayerGoal(6.0f)` 射程外。`RandomLookAroundGoal` は pitch 0 目標、負目標からの遷移も <=0。本ハーネスで自然な `p>1` は出ない。
- **差分の限定性・回帰**: `git show d7809318` はシナリオ2ハンク（OFF ゲート＋コメント、return サマリ `offDown/rawRange`）と L4 報告のみ。`pitchRange`/`pitchMoving` 他用途、サンプル数<4、座り猫ゲート、`readNoAIWithReply`/`waitForNoAI`、`finally`（OFF フラグ設定位置含む）、240s タイムアウト不変。
- **静的整合・数値**: `pigOffDown` 単一定義、`fmtPitches` 定義済み、`parseRotationPitch` は有限数のみ、未定義参照・括弧不整合なし。コメント数値（最小 +26.9、最大 +40、offBeat 約 -28.8、実測 -9..-17）は Choreography 計算・ログと一致。

## 確認範囲・未確認点
- 確認: 修正差分、run3/run4 ログ、解析記録、L4 fix6 報告、Choreography/Service/BeatAnalysis 該当行、Step 7 全体。Read-Only 厳守。
- 未確認（実行禁止）: `node --check` 再実行（指揮官ログ exit 0）、Paper 側 `Pig.registerGoals()` の再 javap、修正後ゲートでのライブ2連続 PASS（指揮官側で実行中）。

# B-260 改訂5 追加修正 独立パトロール F5S（座り猫ゲート誤検知修正の確認）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d73bca33effelV8P7lAcLjHBBv`
- 対象: コミット `832f39a2`（親 `23fe59f6` 付近）の `b165-jukebox-sync.mjs` 猫ゲート修正、失敗解析記録、L4 fix5 報告、ライブログ2件、`MobHeadbangChoreography`/`MobHeadbangService`/`MobHeadbangFilter` 該当行、Step 7 全体
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=0 / P3=2）

## 重大度別指摘表

P0 / P1 / P2: なし

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3 | `b165-jukebox-sync.mjs:2159-2170,2204,2258` | サンプリングの理論上の取り逃し余地。猫サンプル10回・200ms sleep＋逐次RCON読み取りで、万一サンプリング間隔がビート周期の整数倍に一致すれば負ローブに位相固定され正 pitch を取り逃す原理上の可能性が残る。現実的リスクは低く、座り除外自体はフィルタ／単体で決定的に担保済みで受入を阻害しない | 任意: タイムスタンプ付与・ラウンド追加・間隔に揺らぎ（非ブロッキング） |
| P3 | `b165-jukebox-sync.mjs:2251-2253`、`...cat-gate-analysis.md:25` | 表現の省略・単純化。(1)「calm でも +25 以上」は `pitchEnergy=max(0.55,bass)` の床を明記していない（実際の最小は 33.7×1.10×0.80=29.66° で結論は正しい）。(2)「offBeat で負」は単純化で、正弦波の正ローブ（最大 +31.68°）も存在する（ゲート検出には有利）。(3)「Natural look-up is always pitch <= 0」は本ハーネス形状（BOTが猫の上方）でのみ成立する一般化 | 文書のみ任意修正（ロジック変更不要） |

## 確認した整合点（要点）
- **差分の限定性**: シナリオ変更は 1 ハンク（2227行コメント、2247–2267行の猫ゲート一式）のみ。猫召喚位置（`Sitting:1b`）、BOT位置、ブタ／無敵村人／オオカミ／名前付き村人ゲート、`readNoAIWithReply`/`waitForNoAI`（`tag doesn't exist` 対応含む）、`finally`、240s タイムアウト、他ステップに変更なし。
- **旧ゲート誤検知の妥当性**: Choreography SMALL（ampMul 1.10、CAT→SMALL）で onBeat 正 pitch は最小 29.66°（calm、pitchEnergy 0.55 床）、offBeat 負 pitch 最大絶対値は 31.68° で **-40° には原理的に到達しない**。Service は ±40° クランプ＋非凍結時 `lookAt`（正 pitch＝下向き）であり、観測 -40.0° は自然な見上げの飽和と整合。`toCandidate` が `sittingTameable` を立て Filter:130 で除外されることも確認。
- **ログ・新ゲート検出力**: valid-run1/run2 の猫サンプル10件は 0.0 と -40.0 のみ。新ゲート `p > 1` に対し、ヘドバンが触れた場合の正 pitch 目標は onBeat ≥29.66°＋offBeat 正ローブ最大 +31.68° で、周期500ms仮定の正 pitch デューティ約6割・閾値1°は十分低い。同一ポーリングでブタ／オオカミ／名前付き村人の `pitchMoving` が検出された実績もサンプリング有効性を裏付ける。
- **静的構文**: `catDown` ブロック内完結、`fmtPitches` 定義済み、`parseRotationPitch` は有限数のみ、`catNote` 使用先あり、未定義参照・括弧不整合なし。

## 確認範囲・未確認点
- 確認: 修正差分・解析記録・L4 報告・ライブログ2件・Choreography/Service/Filter 該当行・Step 7 全体。Read-Only 厳守。
- 未確認（実行禁止）: `node --check` 再実行（指揮官ログ exit 0 は確認済み）、Paper 側 `Cat.registerGoals()` の再 javap（-40° がヘドバンで出ないことは Choreography から独立証明）、修正後のライブ2連続（指揮官側で実行中）。

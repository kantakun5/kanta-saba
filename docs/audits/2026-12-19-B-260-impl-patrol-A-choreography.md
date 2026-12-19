# B-260 実装後 独立パトロール①（振り付け・曲反応・純 Java ロジック）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d75b704e4ffeL3ch4zBh0n1y2C`
- 対象: 実装コミット `3630cff8` のうち `MobHeadbangChoreography.java`, `MobHeadbangBeatAnalysis.java`, `MobHeadbangChoreographyTest.java`, `MobHeadbangBeatAnalysisTest.java`、計画書 §2・§3.1・§3.2・§3.8・§4.2・§4.5、設計メモ §2.1–2.2
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=0 / P3=5）

## 重大度別指摘表

P0: なし ／ P1: なし ／ P2: なし

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3 | `MobHeadbangChoreographyTest.java:401-402`、`MobHeadbangBeatAnalysisTest.java:296-322` | §3.8 行列の字義的な網羅不足（コード欠陥ではない）。ARTHROPOD/DEFAULT は閾値「直上（一致値）」のみで直下なし（同値 0.35 の QUAD/HUMANOID 直下とパラメータ表テストで実質担保）。step=50 の均等抽出は判別テストなし（step=10 のみ sampled/unsampled 二項判別あり）、step=100 は全フレーム loud のみ | テスト追加のみ推奨: ARTHROPOD/DEFAULT の 0.34f 直下、step=50・N=41 で sampled のみ loud なフィクスチャ＋対照 |
| P3 | `MobHeadbangChoreography.java:204-206`、`MobHeadbangChoreographyTest.java:425` | `shouldHop` の非有限 bass（+Inf 含む）false は安全側として妥当だが、テストは NaN のみで +Inf/-Inf を固定していない | `Float.POSITIVE_INFINITY`/`NEGATIVE_INFINITY` の false アサーション追加（コード変更不要） |
| P3 | `MobHeadbangChoreography.java:89-93` | `classify` の前後空白 trim は計画書の `toUpperCase(Locale.ROOT)` 正規化のみという字義からの拡張で、テストにも固定なし（実害なし。入力は `EntityType.name()` 由来） | 推奨: `" pig "`→QUAD のテストで意図を固定、または trim 除去 |
| P3 | `MobHeadbangBeatAnalysis.java:61-75`、`MobHeadbangBeatAnalysisTest.java:81-91` | `prepareBeatTimes` が clone 内ソートで `VizFile` 内部を壊さないこと（`VizFile.beatMs()` が clone 返却＝前提確認済み）はテストで固定されていない | 未ソート viz で prepare 後に `viz.beatMs()` が元順のままであること、返却配列への書込みが viz へ影響しないことを追加 |
| P3 | `MobHeadbangChoreographyTest.java:240-244`、`MobHeadbangBeatAnalysisTest.java:339-346` | テストコメントとケースの不一致（動作影響なし）: 負 pitch 側は「clamp」とあるが実際は範囲内（-33.12°、bass<=1 では負側 clamp 到達不能）。Beat 側は「pos beyond end」とあるが pos=2500 は末尾 t=3000 以前 | コメント修正のみ任意。末尾超え自体は pos=100,000 のケースで検証済み |

## 確認した整合点（要点）
- **分類・パラメータ**: 8グループの全列挙エントリが計画表と一致（`MOOSHROOM` のみ・死文字列なし、WARDEN→HEAVY 注記、null/空白/未知→DEFAULT、`Locale.ROOT`、重複は表が互いに素で一意化）。§4.2 の全8行（amp/freq/yawMax/hopCdMul/hopEnergyThreshold）が実装定数・テストと一致。
- **`hash01`**: 固定式の定数・シフト・53bit 化が計画書と逐語一致。null→0.0、出力 [0,1)。全零 UUID は数学的に 0。固定ペア UUID2/3 の差 0.858676-0.118460=0.7402 で `>=0.5` を独立確認。
- **`pose`**: 無効入力一本化、`effectivePosMs = posMs + (long)(seed*spread)` 切り捨て、viz 有無での `shiftedOnBeat` 切替、unwrapped `continuousPhase`（freqMul 掛けでも2周期目以降がずれないことをテスト値で検算）、`pitchEnergy=max(0.55,bass)`、basePitch 式、hype/calm 補正、pitch ±40°/yaw ±18° clamp、yaw 同一 seed 位相。固定期待値（HEAVY@125ms 等）は独立検算で一致。
- **ホップ**: CD 式、生 `bassEnergy01` 比較、未シフト共有拍、HEAVY hype 367不可/368可、null 契約。QUAD 境界 350ms、各グループ閾値境界（0.35f 一致時の包含含む）。
- **`MobHeadbangBeatAnalysis`**: 定数5件、`BeatView` 参照保持・clone なし・null→空・equals/hashCode override なし。`prepareBeatTimes` は `beatMs()` を1回取得し clone をソート。主 API は同一参照保持、簡易版は prepare 経由、`fallback` 厳密値、bpm 厳密、現在フレーム末尾クランプ、hype 抽出（first=ceil/last=floor/被覆 `N*step>=1000`/最大40均等/`>=`/閾値非有限→0.62）、pos 末尾超え、巻き戻し再計算、`isBeatNear` long 比較手動二分探索。hype 期待値 158/255<0.62<=159/255、0.5 完全一致、step=10 判別、未来/窓外非混入、被覆不足で他値維持を独立検算し一致。
- **テストの独立性**: ゼロシード経路の固定値（35.1°、-13.2°/yaw±10° 等）は手計算と一致し実装写経ではない。
- **性能**: `pose` は O(log beats)+sin 程度で 64体×20Hz でも無視できる水準。`fromViz` 主 API はセッション単位で O(40×16+log) に有界（配列 clone・ソートなし）。`prepareBeatTimes` の O(N) はミラー投入時1回前提で簡易版はテスト用。
- **スレッド安全性**: 純関数のみで共有可変状態なし。enum/record 不変、ZERO_POSE 共有も安全。共有配列は「変更禁止」を javadoc 明記。

## 実装担当判断メモへの評価
- `hopEnergyThreshold` float 保持: 妥当かつ必要（bass が float のため double 0.35 だと `(double)0.35f` が 0.35 未満になり境界包含が崩れる）。
- `shouldHop` 非有限 bass false: 安全側として妥当（テスト固定は P3）。
- hype「ちょうど 0.62」代替テスト: 妥当（均一フレームでは overall が sum/4080 粒度で到達不能。158/159 ストラドルと 0.5 完全一致で閾値位置と `>=` を固定する分解は実質同等以上）。
- `classify` の trim: 実害なしだが字義からは逸脱（P3、テスト固定推奨）。
- `isBeatNear` 負 window→不一致: 妥当。`fromViz` は 0 へクランプし本番影響なし（テストあり）。
- `fromViz` window 0 クランプ: 仕様どおり（テストあり）。
- calm 判定 `overall < 0.35f`（float 比較）: 値域と一貫して妥当。

## 確認範囲・未確認点
- 確認範囲: 対象4ファイル全文、計画書 §2・§3.1・§3.2・§3.8・§4.2・§4.5、設計メモ §2.1–2.2、再パトロール総括、L1 実装報告。依存前提として `VizFile.beatMs()` の clone 返却・BAND_COUNT=16・コンストラクタ検証のみ参照。Read-Only・ビルド/テスト実行なし。
- 未確認点: ビルド/テスト実行禁止のため報告の代替 JUnit 50件 PASS・公式 Gradle 結果は未再実行（指揮官の合同テストで 573 PASS を別途確認）。`hash01` 一部固定期待値は式の計画一致と間接検算で確認。`frameStepMs<=0` 分岐は `VizFile` コンストラクタ例外で到達不能な防御コード。極端な long 入力（Long.MAX 級）の overflow は曲位置ドメインで到達不能のため指摘外。L2 以降・他レーンは他パトロール担当。

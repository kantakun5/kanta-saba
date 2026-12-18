# B-260 実装レーン L1 報告（振り付け・曲反応・純 Java ロジック）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / サブエージェント）
- セッションID: `ses_d75c50438ffe2Kg9KFPtF91mXC`
- 状態: 実装完了（公式 Gradle は L2 未実装 API で停止・代替直接 JUnit で 50 テスト PASS）

## 変更ファイル（L1 担当6ファイルのみ）
| ファイル | 内容 |
|---|---|
| 新規 `MobHeadbangChoreography.java` | `MobGroup` 8分類・`classify`・`hash01`・`Pose`・`pose`・`hopIntervalMs`・`shouldHop` |
| 新規 `MobHeadbangBeatAnalysis.java` | 定数・`BeatView` record・`prepareBeatTimes`・`fromViz`（主/簡易）・`fallback`・`isBeatNear` |
| 改修 `MobHeadbangFilter.java` | `EligibilityOptions`/`DEFAULT`、`isEligible(c,options)`、`isGroupEnabled`、6引数 `selectForTick`、レガシー委譲 |
| 新規 `MobHeadbangChoreographyTest.java` / `MobHeadbangBeatAnalysisTest.java` | §3.8 行列の純ロジック分 |
| 追記 `MobHeadbangFilterTest.java` | 既存アサーション不変のまま B-260 追加分（+276行） |

## 実装の要点
- 分類: §3.1 表の全エントリのみ（`MOOSHROOM` のみ、死文字列なし）。`toUpperCase(Locale.ROOT)` 正規化、null/空白/列挙外は DEFAULT、WARDEN→HEAVY。優先順位順に一意化。
- hash01: 固定式（null→0.0、出力 [0,1)）。固定 UUID 期待値を独立計算してテストに固定（例 `…0001`→0.3381666012719897、`123e4567-…`→0.6349204129498641）。`|Δseed|>=0.5` 検証ペアは `…0002`/`…0003`。
- pose: 無効入力（group/beat/uuid null・非有限 bass/overall・pos<0）→0姿勢。bpm 非有限/<=0→120 計算、spread 非有限→0・有限 0..250 clamp、seed clamp。unwrapped 連続位相、yaw 式、hype/calm 補正、pitch ±40°/yaw ±18° 最終 clamp、long cast 切り捨て。NaN 非伝播。
- ホップ: CD 式 `max(350, 350*cdMul*(hype?0.70:1.0))`、生 `bassEnergy01` 比較、共有拍・null 契約。HEAVY hype 367 不可/368 可をテスト固定。`hopEnergyThreshold` は float 保持（0.35f 境界維持のため）。
- BeatAnalysis: `beatTimesMs` 参照保持（clone なし、null→空）、equals/hashCode override なし。hype 抽出式（first/last・被覆 1000ms・均等最大40・`>=`）、bpm 厳密 `>40 && <240`、現在フレーム末尾 clamp、閾値非有限→0.62・有限 0..1 clamp、viz null/frameCount0/pos<0→fallback（`BeatView.posMs`=safePos）。`isBeatNear` は long 比較の手動二分探索。
- Filter: `tamed` と `villagerOrTraderWithCustomName` の2条件のみ解除、座り/PDC/タグ/種別除外等は維持。単一引数 API・既存 3/4 引数 `selectForTick` は strict DEFAULT＋全グループ有効へ委譲。走査順 dedup→scanned++→isEligible→グループ判定（グループ除外も scan256 にカウント）、距離同点は入力順。

## テスト結果
1. 公式: `.\gradlew.bat :fugu-jukebox:test --rerun-tasks --no-daemon --tests 'dev.fugu.jukebox.service.MobHeadbang*'` → **FAIL（他レーン要因）**: `:fugu-jukebox:compileJava` の `JukeboxCommand.java:490` で `MobHeadbangService.latestBeatForSession(String)` 未実装（L2 未完了）。エラーはこの1件のみで L1 担当ファイル由来なし。
2. 代替検証（worktree 外一時 Dir で担当3本＋テスト3本を直接 javac/JUnit Platform Launcher、`MobHeadbangService.toCandidate` を verbatim コピーした検証用スタブ使用）: **50 テスト全 PASS**（Choreography/BeatAnalysis/Filter 既存＋B-260 追加）。

## 残課題・判断メモ
- 公式 Gradle テストは L2 の `latestBeatForSession` 実装後に再実行が必要。
- `shouldHop` の非有限 bass（+Inf 含む）は false（NaN 以外も安全側、仕様明記なし）。
- hype「ちょうど 0.62」は帯域値の性質上 0.62 平均が作れないため、0.62 直下/直上（158/159）＋達成可能な閾値での完全一致（0.5、`>=`）で固定。
- `classify` は前後空白 trim 後照合（空白のみ DEFAULT）。`isBeatNear` の負 window は一致なし、`fromViz` は仕様どおり 0 へ clamp。

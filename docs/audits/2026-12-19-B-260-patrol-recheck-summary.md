# B-260 実装前 独立パトロール 再確認総括（4体・2回目）

- 実施日: 2026-12-19
- 対象: 改訂2 計画書（SHA `E0A3DB75C4021550B8DF4C149A71E39E3E5F1497821F0834D792C032C0C41F39`）・設計メモ（SHA `6BEBC7228C7CB9E4623C14E867920C4DABBFB6755350227DC3A0A4FD543A5FFB`）・現行調査メモ（SHA `F454EFD8068A1B41E42A52E0A1E498F8F9C55836AD945539F6A97175D2C4612A`）
- 編成: 異種混成4体並列（`ember-patrol`×3＋`opencode-go/subq-savant-1.4-free#max`×1）、各 Read-Only・観点分割・**新規セッション**
- 結果: **全4体 VERDICT: PASS（全員 P0=0 / P1=0）。前回 P1 14 件（重複含む）は全件解消。** 残存は P2/P3 の改善推奨のみ。

## 1. 再確認4体の判定

| 班 | 担当モデル | セッションID | 観点 | 判定 | P0 | P1 | P2 | P3 | 記録 |
|---|---|---|---|---|---|---|---|---|
| A2 | `ember-patrol` | `ses_d75dffef0ffepval4EGXzTD5Jw` | 振り付け・曲反応・純 Java ロジック | **PASS** | 0 | 0 | 2 | 4 | [A2](2026-12-19-B-260-patrol-A2-recheck.md) |
| B2 | `ember-patrol` | `ses_d75dffeefffeui1cod4BiOmQ50` | フィルタ緩和・安全・config・コマンド | **PASS** | 0 | 0 | 2 | 4 | [B2](2026-12-19-B-260-patrol-B2-recheck.md) |
| C2 | `ember-patrol` | `ses_d75dffeecffeQZ1UdtXMlJkhEj` | サービス統合・I/O・性能・既存回帰 | **PASS** | 0 | 0 | 4 | 5 | [C2](2026-12-19-B-260-patrol-C2-recheck.md) |
| D2 | `opencode-go/subq-savant-1.4-free#max` | `ses_d75dffee2ffejqtBW4z0kdjUiT` | 監査反映・検証シナリオ・完了条件・境界 | **PASS** | 0 | 0 | 7 | 9 | [D2](2026-12-19-B-260-patrol-D2-recheck.md) |

## 2. 残存 P2/P3 の論点（重複整理）と改訂3対応

| # | 論点 | 指摘元 | 改訂3の対応 |
|---|---|---|---|
| 1 | `pose` 無効入力の bpm/spread 記述矛盾（0 姿勢 vs 120、clamp vs 0 姿勢）、非有限 spread で NaN 伝播 | A2 P2-A / D2 P2-1 / D2 P3-7 | bpm 非有限/<=0 は 120 扱い、spread 非有限は 0、範囲外は 0..250 clamp、0 姿勢は null・非有限 bass/overall・pos<0 のみに一本化。テスト文言同期 |
| 2 | `BeatView.beatTimesMs` の所有・ソート・参照返却・equals | A2 P2-B / C2 P2-1 / A2 P3-C / D2 P3-4 | ミラー投入時（非同期）に `prepareBeatTimes(viz)` でソート済み配列を1回生成しミラーに保持、毎 tick 同一参照を `fromViz(viz, sortedBeatTimes, ...)` に渡す。`BeatView` は null→空配列のみ正規化し clone しない（変更禁止・internal 参照 accessor）。未シフト onBeat もソート済み配列の二分探索で代替。equals/hashCode は override せずテストは成分別＋`Arrays.equals` |
| 3 | 時計ドメインの混在（retry 期限・ホップ経過）、初回ホップの扱い | C2 P2-2 | retry 期限・ホップ経過は注入 `LongSupplier`（単調 ms）に統一。`tickMainThread` の `nowMs` はセッション位置計算専用。`lastHopMsByMob` 未登録は「経過∞＝判定可能」、記録は単調 ms |
| 4 | yaw 有効化ゲートの文言矛盾（§2「実機確認まで有効化しない」 vs §3.5「ゲート不要・差し戻し」） | C2 P2-3 / D2 P2-2 | §2 を §3.5 に統一: 「事前ゲートなし。CUT04 で体 yaw ドリフトを測定し、基準超過時は yaw 振幅 0 へ差し戻して再検証（本番配備は別承認）」 |
| 5 | config `phase-spread-ms` の判定手段未固定、groups 親節非セクション・null Map/値・未知キー | B2 P2-1 / B2 P2-2 | `contains && isInt` のみ採用（`120.0` の Double・小数・文字列は 90）。groups 親節が存在して非セクションなら全 8 グループ false、欠損なら全 true。Map null・値 null は欠損扱い true（constructor 層）、未知キーは捨てる。config テスト追加 |
| 6 | CUT04 検証基盤: clientBot から `hash01` 参照不可・hype/calm 区間 ms 受け渡し・分離閾値、指標定義（振幅・位相）、ブタ押し合い、共有シード変更時の回帰範囲、60 tick 例示 | D2 P2-3 / P2-4 / P2-5 / P2-6 / P3-3 | `JukeboxV2BotScenario` に `hash01` の厳密式を複製（固定 UUID 期待値で単体照合）し `|Δseed| >= 0.5` のブタ 2 体を選定。hype/calm 区間 ms は Node（seed 側）で事前解析し定数または環境変数で渡す。振幅は「局所ピーク−直前の谷の差の中央値」、位相は解析期待値（`|Δseed|×spread`、hype 時上限 31.5ms）を併記し相互相関で判定。hype/calm は連続 2 秒以上成立した安定区間の中央を採用。ブタは 1 体 1 セル（同一半径内）または 2 ブロック以上離す。既存共有シードの `.viz` を変える場合は `jukebox-v2`/`jukebox-menu`/`jukebox-hud-customizer`/`jukebox-sub-import`/`jukebox-discover` の 5 シナリオ回帰を確認し、可能なら CUT04 専用トラックを追加して既存 5 シナリオの `.viz` を変えない。観測は 60 tick に確定 |
| 7 | Step 7 の `fall_distance <= 0.25`・`Y 変位 <= 0.25` が「案」と明示されていない | D2 P2-7 | 「（案・再確認対象）」を付記し確定演出数値と別枠であることを明記 |
| 8 | ミラー/ホップ上限が「案」、retry マップ無期限、close 後再投入、注入 Executor 所有権、reload 派生値、体 yaw 非有限時 | C2 P3-1 / P3-4 / P3-5 | ミラー上限 32 件・`lastHopMsByMob` 上限 4096 件を確定値化（順序保持は挿入順キュー等で古い順削除）。`vizRetryAfterMs` は期限切れ遅延掃除または上限 512 件。close 後は closed フラグで投入せずフォールバック維持。`ExecutorService` 注入は Service が所有し `close()` で shutdown。派生値（EligibilityOptions・enabledGroups）は毎 tick 現行 config から導出。体 yaw 非有限時は eye yaw 方向へ pitch のみ適用 |
| 9 | status の `equalsIgnoreCase`、`latestBeatForSession==null` 時、陳腐化最大1tick、`findByOwner` 前例、空ハッシュ非同期投入抑止 | B2 P3-3 / C2 P3-2 | `"status".equalsIgnoreCase(args[1])`。null は第6項省略。VANILLA_DISC 表示はキャッシュ済みフォールバック BeatView 前提。陳腐化は最大1tick（次 tick 上書き・対象外削除）。同一所有者は `PlaybackManager.findByOwner`（先頭一致）前例。`audioHash` 空は非同期投入しない |
| 10 | `isGroupEnabled` / `c==null` の未定義、距離同点タイブレーク、`compact constructor` 文言、`hash01(null)` 等の null 契約、long cast、posMs 権威、fallback の posMs 格納、`isBeatNear` の long 比較 | B2 P3-1/P3-2 / C2 P3-3 / A2 P3-A〜D / D2 P3-8 | 静的メソッド冒頭で null→DEFAULT。`isGroupEnabled(c==null)`→false。距離同点は入力順（stable sort・現行踏襲）でよい。`hash01(null)=0.0`、`shouldHop`/`pose` の null 契約を明記。`long effectivePosMs = posMs + (long)(seed*spread)`。pose は引数 posMs を権威、fallback の BeatView.posMs は safePos(0)。`isBeatNear` は long 比較の手動二分探索 |
| 11 | 作業量計測手段、`BOT_HITS=0` コマンド、録画 opt-in 文言、`-TimeoutSec`、Health 基準、記録列、§6 承認文言 | C2 P2-4 / D2 P3-1/P3-2/P3-5/P3-6/P3-9 | 計測は検証スロットの `/mspt`（Paper 標準）定期取得を基本に、必要時のみゲート付き一時計測（コミット前に除去）。`BOT_HITS=0` は `jar tf <FuguCompanion JAR> \| Select-String 'clientBot'` 等の検査コマンドと結果を `docs/audits/` に保存。録画は「環境変数で有効化時は常時録画」。`HARD_TIMEOUT_MS` を上げる場合は `real-client-test.ps1` は変更対象外のため `-TimeoutSec` を明示。Health は区間前値を基準に許容差 ±0.1（案）。記録列は `xRot`/`yHeadRot`/`yBodyRot`/`Pos`。§6 は「検証実行は 2026-12-19 ユーザー承認済み。予約枠の獲得後に実行」に整理 |

## 3. 改訂3の位置づけ

- 改訂3 は **P0/P1 に影響しない明確化のみ**（再パトロール4体の残存 P2/P3 を計画書・設計メモへ反映）。
- 改訂3 の SHA-256 は `docs/audits/2026-12-19-B-260-renumber-note.md` の「改訂3」節に記録。
- Dot 監査へ改訂3 を再提出して結果を確認する。
- ユーザー条件「一回パトロールを通して問題がなければ着工」は **再パトロール4体全員 PASS** により満たされた。改訂3 反映後の着工承認（対象 SHA）を確認して着手する。

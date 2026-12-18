# B-260 実装前 独立パトロール A2（再確認: 振り付け・曲反応・純 Java ロジック）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d75dffef0ffepval4EGXzTD5Jw`
- 対象: 改訂2 計画書・設計メモ・前回 A 記録・現行調査メモ、指定6コードファイル。SHA-256 を照合し改訂2版と一致確認（計画書 `E0A3DB…` / 設計メモ `6BEBC7…`）
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=2 / P3=4）

## 重大度別指摘表

P0: なし ／ P1: なし

### P2

| ID | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2-A | 計画書 §3.1:96、§3.8:219、設計メモ §2.1:45 | `pose` の無効入力で矛盾が残存。(i) bpm 非有限/<=0 は「0姿勢」と「120として計算」の両方が同文中にあり、(ii) spread 負/>250 は式側の clamp（§3.1:96-97）と §3.8 の「無効入力で0姿勢」グループ化が両立しない。本番経路では BeatAnalysis が bpm を厳密範囲内か 120 へ正規化し、config/service 側で spread を 0..250 に clamp するため到達不能。 | 入力種別ごとに一方へ統一し、他方の句を削除して §3.8 テスト文言を揃える。例: bpm は「0姿勢」を残して「120として計算」を削除、spread は clamp を残して §3.8 の 0姿勢列挙から外す |
| P2-B | 計画書 §2:53、§3.2:120,133,138、§4.5:312、`VizFile:109-111,135-143` | `BeatView` の `int[] beatTimesMs` について「防御コピーを保持」「コピーをソート」の所有者が未固定（fromViz で clone+sort するのか record compact constructor で行うのか、二重に行うのか）。accessor が内部参照を返すのか clone を返すのかも未明記で、clone 返却だと `pose` がモブごとに呼ぶため per-mob の配列コピーが発生する。手動生成された未ソート配列を record が保証するかも曖昧。実曲（B 数百）では clone/sort・hype 抽出・二分探索は μs 級で 20Hz 問題なし。形式上限 B=72,000 では毎 tick 無条件 sort が ms 級/tick になりうる。 | clone+sort（ソート済みチェック後に必要な場合のみ sort）を record compact constructor に一元化して不変条件を保証し、fromViz は `viz.beatMs()` を渡すだけとする。accessor は clone せず内部参照を返し「変更禁止」と明記する案を推奨。既ソート時 sort 回避を許容する旨を追記 |

### P3

| ID | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3-A | 計画書 §3.1:98-99、§3.2:137-138、§4.5:312 | `effectivePosMs = posMs + seed × spread` は double だが、後段は `isBeatNear(long)` / `Math.floorMod(long)` 前提。`(long)` cast（切り捨て）か明記がないと 110ms 境界テストで 1ms 未満の差が結果を変えうる。`isBeatNear` の二分探索で `Arrays.binarySearch(int[])` へ long を cast/clamp するのか手動比較するのか未明記。 | `long effectivePosMs = posMs + (long)(seed * spread)` と明記し、`isBeatNear` は long 比較の手動二分探索とするか clamp 規則を明記 |
| P3-B | 計画書 §3.1:95,98、§3.2:120,136 | `pose` 引数 `posMs` と `BeatView.posMs` の権威関係が未明記（式は引数側を使用）。`fallback(posMs<0)` 時に返却 BeatView の `posMs` へ safePos(0) を入れるのか原値を残すのか未明記。 | 「pose は引数 posMs を権威とし beat.posMs は生成時刻の記録、呼出側は一致させる」ことと、fallback の格納値を一文で固定 |
| P3-C | 計画書 §3.2:120、§4.5:312、`VizFile:253-271` | 配列成分を含む record の既定 equals/hashCode は参照比較になる点への言及がない（`VizFile` は Arrays.equals で override 済みの先例あり）。`beatTimesMs=null` を compact constructor で空配列へ正規化するかも未明記。 | equals/hashCode の override 有無（推奨: override か「全体比較でのテスト禁止」）と null→空配列正規化の有無を明記 |
| P3-D | 計画書 §3.1:85-93,110-113 | `pose` の null→0姿勢はあるが、`hash01(null)` と `hopIntervalMs`/`shouldHop` の null group/beat 時の戻り値が未明記。サービス経路では到達不能。 | 個別関数の null 契約を一文ずつ固定する（例: hash01(null)=0.0、shouldHop は null なら false）。throw が意図ならその旨を明記 |

## 前回指摘の解消状況

| 前回ID | 判定 | 根拠 |
|---|---|---|
| P1-1 拍の源泉 | 解消 | §2:53・§3.1:99・設計§2.1:39 で実ビート配列 `beatTimesMs`＋二分探索にロック。fallback は `floorMod(effectivePosMs,500)<110` の非対称 110ms 幅と明記。BPM 格子案との 200ms ずれ問題は消解。型変換の細部は P3-A のみ |
| P1-2 hype抽出式 | 解消 | §2:54・§3.2:127-132・設計§2.2:58-63 で first/last/N・被覆 `N×frameStepMs>=1000`・均等 sampleIdx・`avg>=threshold`（境界含む）・非有限閾値→0.62 を式で固定。決定不能時は「viz 有効なら hype=false のみ、他値は維持」と「viz null/frameCount=0/pos<0/step<=0 は全体 fallback」を区別。数値 0.62/2秒/40 は不変 |
| P1-3 位相・yaw | 解消 | §3.1:100-108・設計§2.1:40-43 で `beatPeriodMs=60000/max(60,bpm)`（double）、mod なし unwrapped `continuousPhase`、freqMul の pitch/yaw 共有、yaw 式、最終 ±18° clamp を固定。hype×calm 同時時は積適用 |
| P2-1 生bass/CD/単調時計 | 解消 | §3.1:111-114・§4.2:272 で生 `bassEnergy01` 比較と `>=` double 比較、HEAVY hype 367 不可/368 可を固定。単調時計は §3.5:196-197（nanoTime ms・catch-up なし・引継ぎ） |
| P2-2 hash01 | 解消 | §3.1:85-93 で正確式を固定、seed 一本化、衝突しうるため固定 UUID 期待値と確認済ペアで検証（§3.8:219） |
| P2-3 無効入力契約 | 大部分解消（一部残存 = P2-A/P3-B〜D） | fromViz/fallback/threshold/spread の個別定義は入ったが、pose の bpm/spread 句に矛盾が残存 |
| P2-4 分類表 | 解消 | §3.1:71-84 の分類表＋列挙外 DEFAULT＋優先順位＋大文字小文字正規化 |
| P3-1 bpm厳密不等号/window110 | 解消 | §3.2:123 の `>40 && <240`、本番 window=110 |
| P3-2 到達不能エントリ名 | 解消 | WARDEN は HEAVY 分類注記+Filter 除外明記、表は MOOSHROOM のみ、`toUpperCase(Locale.ROOT)` 正規化 |
| P3-3 hype遷移跳躍 | 解消 | §3.1:109 で跳躍許容・連続性テスト対象外と明記 |

## 確認した整合点

- §4.5 の API 固定と §3.1/§3.2 の式・シグネチャが一致：`pose(MobGroup, BeatView, long, UUID, double)`、`shouldHop` の未シフト共有拍＋生 bass 比較、`hopIntervalMs` の double 式。BeatView の成分順も §3.2＝設計§2.2＝§4.5 で一致。
- hype 式の端点処理：sampleCount==1 の分岐で除算回避済み、N<=40 のとき sampleIdx は全フレームを重複なく含み、N>40 では両端を含む均等抽出になる。pos=0・末尾超え・被覆不足は式から一意に期待値が導ける。
- hop 境界の算術：HEAVY hype は 350×1.5×0.7=367.5 で `elapsed>=367.5` と long 比較する形が一致。床 350ms に潰れる SMALL/SLIME 等も式通りで矛盾なし。
- `hash01` 式は Java の long overflow・論理右シフト・53bit 精度の範囲で決定論的であり、期待値をテストに固定可能。
- 参照コードとの接続可能性：`VizFile` の bpm/frameStepMs/bandEnergyUnsigned/beatMs clone で BeatAnalysis 算出が可能。`PlaybackSession.currentPositionMs` の非負・単調性と無状態再計算の前提が一致。`LibraryStore.loadVizFile` の同期性はサービス側非同期化の担当範囲であり、fromViz は VizFile を受ける純関数として分離可能。
- 数値の不変性：hype 閾値 0.62・窓 2000ms・最大 40 サンプル・spread 既定 90ms/yaw ±18°/pitch ±40°/ホップ CD 床 350ms は §2・§3・§4.2・§4.3・§4.5 および設計メモ間で一致し、12/19 確定数値への変更提案はない。

## 確認範囲・未確認点

- 確認範囲：対象4文書（計画書 §2, §3.1, §3.2, §4.2, §4.5, §5 を中心に改訂2全体、設計メモ §2.1/§2.2、前回パトロール A 記録、現行調査メモ該当節）および指定6コードファイル。SHA-256 は読み取り専用で照合し一致を確認。編集・ビルド・テスト実行は行っていない静的レビュー。
- 未確認点：EntityType 実在名の突合は計画書側の実装時手順が前提で未検証。フィルタ/config/コマンド詳細、サービス非同期取得・yaw 基準の実機挙動は他パトロール（B/C/D）および実機検証の担当範囲として未判定。20Hz 負荷は式上の概算であり、実 `.viz` のビート数分布は未実測。

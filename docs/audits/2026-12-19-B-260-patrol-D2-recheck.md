# B-260 実装前 独立パトロール D2（再確認: 監査反映・検証シナリオ・完了条件・境界）

- 実施日: 2026-12-19
- 担当: `opencode-go/subq-savant-1.4-free#max`（異種モデル枠 / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d75dffee2ffejqtBW4z0kdjUiT`
- 対象: 改訂2 計画書・設計メモ・現行調査メモ・改番メモ・パトロール総括・判定票写し・前回 D 記録、`JukeboxV2BotScenario.java` / `FrameCaptureRecorder.java` / `FuguClientBotMod.java` / `b165-jukebox-sync.mjs` / `real-client-test.ps1` / `jukebox-v2-seed.mjs`（参照）
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=7 / P3=9。改訂2で前回 P1 は全件解消）

## P2（改善推奨）

| # | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P2-1 | 計画書 §3.1 L96・§3.8 L219、設計メモ L45 | `bpm` 非有限/≤0 の扱いが同一箇所で「0 姿勢」と「120 として計算」の両方になっており、§3.8 のテスト行列は「非有限 bpm → 0 姿勢」を期待している。実装者とテストで解釈が分かれる。 | 「非有限 bpm は 120 にフォールバックして計算し、0 姿勢は null・非有限 bass/overall・pos<0 のみ」のように一本化し、テスト期待値を同期する。 |
| P2-2 | 計画書 §2 L57 と §3.5 L193 | yaw の有効化条件が矛盾。§2（ロック表）は「実機確認まで有効化しない」＝ゲート、§3.5 は「ゲートは不要、問題判明時は振幅 0 へ差し戻し」。CUT04 の yaw 合否は有効化が前提。 | §2 を §3.5 に合わせ「事前ゲートなし・体 yaw が動くと判明したら yaw 振幅 0 へ差し戻す」に統一（または逆にゲートを採用するなら CUT04 の yaw 合否項目を見直す）。 |
| P2-3 | 計画書 §3.8 L228-232 | CUT04 の measuring 基盤が未確定: (i) `hash01` は `fugu-jukebox` 側クラスで clientBot からは参照できない（BOT_HITS=0 制約）にもかかわらず「hash01 が十分離れた UUID」を要求、(ii) 事前解析した hype/calm 区間 ms をシナリオへ渡す手段が未定義、(iii) `hash01` 分離閾値が未定義。 | clientBot 側に厳密式の複製＋単体照合を持つか、UUID 読取→位相実測で選定する手順を明記。解析は Node（seed 側）で行い、区間 ms を定数/環境変数で渡す。分離閾値（例 `|Δseed| >= 0.5`）と再召喚手順を書く。 |
| P2-4 | 計画書 §3.8 L232 | 合否指標の定義が不足: 「振幅中央値」「yaw 振幅/分散」「ピッチピーク時刻の位相差 > 0」の計算法が未定義。hype 時は spread が 90ms×0.35=31.5ms 上限、記録は 20Hz（50ms 間隔）のため、単純なピーク時刻比較では `> 0` を分解できない恐れ。 | 振幅の定義（例: 区間内の局所ピーク→谷の差の中央値）、ピーク検出（補間の有無）、位相差の判定方法（effectivePosMs 差の解析値併記、相互相関等）を明記。hype/calm 区間は安定区間（連続 2 秒以上成立）の中央を採用する等のマージンも書く。 |
| P2-5 | 計画書 §3.8 L229-232 | ブタ 2 体を同一セルに入れると個体間の押し合いで「`Pos` 水平不変」が壊れ、機能と無関係に FAIL しうる。 | セル寸法・個体間隔（例: 各個体 2 ブロック以上離す、または 1 体 1 セル＋同一半径内）を指定し、押し合いの扱い（除外/許容）を明記。 |
| P2-6 | 計画書 §3.8 L228 | 共有シードの `TRACK1` の `.viz` を変化させる際の回帰先が「既存 B-165 回帰」と書かれているが、`jukebox-v2-seed.mjs` を実際に使うのは `jukebox-v2` のほか `jukebox-menu` / `jukebox-hud-customizer` / `jukebox-sub-import` / `jukebox-discover`（`real-client-test.ps1` L1792）。B-165 ライブは同シードを使わない。 | 影響先を正しく列挙して回帰確認範囲を書くか、CUT04 専用トラック（新 trackId/別 seed エントリ）を追加して既存 5 シナリオの `.viz` を変えない。 |
| P2-7 | 計画書 §3.8 L238（設計メモ L142 では「案」と明記） | Step 7 の `fall_distance <= 0.25`・`Y 変位 <= 0.25` が計画書本文では「案・再確認対象」と明示されておらず、12/19 本人確定の演出数値と誤読されうる。 | CUT04 と同様に「（案・再確認対象）」を付記し、確定演出数値と別枠であることを本文でも示す。 |

## P3（軽微）

| # | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3-1 | 計画書 §3.8 L246 | `BOT_HITS=0` の具体的な検査コマンドが未記載。 | 例: `jar tf FuguCompanion.jar \| Select-String clientBot` 等の実行コマンドと出力保存先を明記。 |
| P3-2 | 計画書 §6 L337 | 「非本番予約枠の別承認後（2026-12-19 ユーザー承認済み）のみ」が文言として矛盾気味。 | 「検証実行は 2026-12-19 ユーザー承認済み。予約枠の獲得後に実行」に整理。 |
| P3-3 | 計画書 §3.8 L231 | 「固定 tick 数（例: 60 tick = 3 秒）」が例示のままで実行時の値が確定していない。 | 60 tick に確定するか「実行前に確定するパラメータ」であることを明記。 |
| P3-4 | 計画書 §3.2 L120・§4.5 L312 | `BeatView` は `int[]` を持つ record のため `equals` は配列の参照比較になる。テストで record 同士を比較すると誤 FAIL しうる。 | テストは `Arrays.equals` で比較するか、record に内容比較の `equals/hashCode` を実装する旨を注記。 |
| P3-5 | 計画書 §3.8 L232 | 「Health 不変」の基準値取得手順が未定義。 | 区間開始前の Health を取得し、終了後の値との許容差（例: ±0.1）を合否に明記。 |
| P3-6 | 計画書 §3.8 L232 | 記録項目「頭 yaw（`yRot`/`yHeadRot`）」「`yBodyRot`」の表記が曖昧（`yRot` は体 yaw で `yBodyRot` と重複）。 | `xRot` / `yHeadRot` / `yBodyRot` / `Pos` に整理して列定義を固定。 |
| P3-7 | 計画書 §3.1 L96 | `spreadMs` に NaN を渡すと「0..250 clamp」では除去できず NaN が出力へ伝播し、「NaN を伝播させない」と矛盾。 | 非有限 spread は 0（または 90）と明記し、テストに追加。 |
| P3-8 | 計画書 §3.3 L153 | `isGroupEnabled(null, ...)` の扱いが未定義（`c == null` で NPE しうる）。 | `c == null → false` を明記（`isEligible` と同様）。 |
| P3-9 | 計画書 §1 L36・§3.8 L233 | 「録画は常時」は実際には `FUGU_BOT_FRAMES_DIR` 指定時のみの opt-in。また `HARD_TIMEOUT_MS` を 300s 以上へ上げる場合、`real-client-test.ps1` は変更対象外のため `-TimeoutSec` 明示が必要。 | 「環境変数で有効化時は常時録画」に訂正し、タイムアウトを上げる場合は `-TimeoutSec` 指定を検証手順に追記。 |

## 前回指摘（P1 全件）の解消状況

| 前回 | 内容 | 判定 |
|---|---|---|
| P1-1 | hype の判定式未定義 | **解消**（§3.2 で窓・フレーム範囲・40 サンプル均等抽出式・最小被覆 1 秒・`>=` 境界・決定不能時 false・巻き戻し再計算・閾値 clamp・テスト期待値例まで固定） |
| P1-2 | ホップ閾値が floor 済み energy 比較で全グループ常時成立 | **解消**（§3.1 L113 と §4.2 L272 で生 `bassEnergy01` 比較・`pitchEnergy` と分離、HEAVY hype 367/368ms 境界と各グループ閾値直下/直上のテスト） |
| P1-3 | CUT04 の条件生成・観測・合否・45 tick フォールスルー | **解消**（§3.8 L228-234 に事前解析、屋根付き隔離セル・時刻固定と復元、複数種召喚、同一区間 ON→OFF→ON・固定 tick、per-tick 記録、区間 epoch ms、合否基準（案）、45 tick フォールスルー廃止、`EXPECTED_SHOTS`/`HARD_TIMEOUT_MS` 更新、`FrameCaptureRecorder` 非変更での区間切り出し手順を記載。数値の定義精度は P2-4 として残る） |
| P1-4 | Step 7 のセットアップ・観測量未定義、`maxPigFall > 0.01` の物理矛盾 | **解消**（§3.8 L238-242 で合否を `fall_distance <= 0.25`・Y 変位上限・Health 不変に変更し通常落下と区別、status/OFF/ON/未知引数の観測、ペット・名前付き村人は可能な範囲で実施し困難項目は単体/CUT04 で担保した旨の記録、取引 GUI 非必須を明記。数値の「案」表記は P2-7 として残る） |

## 確認した整合点（要点）

- 改訂2の3文書 SHA-256 を実測し、記載値と一致（計画書 `E0A3DB75…` / 設計メモ `6BEBC722…` / 調査メモ `F454EFD8…`、`renumber-note`・`patrol-summary` とも一致）。
- §2 ロック表と §3 詳細の主要契約が一致（hype 式、生 bass のホップ判定、`hopIntervalMs` 式、`EligibilityOptions` と `enabledGroups` の分離、config 12 キーと clamp/型不正規則、コマンド on/off/status/未知引数、status 6 項目、`.viz` 非同期方式、20Hz 再確認の意味論）。§4.5 の API 固定は §3 と一致し既存 `selectForTick` 委譲維持も整合。
- レーン分割 L1〜L4 の担当ファイルが非重複。`FrameCaptureRecorder.java`・`PlaybackManager.java`・`LibraryStore.java` 非変更も一致。証跡パス `docs/audits/2026-12-19-B-260-evidence-shots/` は各節・設計メモで一致。
- 非本番検証の実行承認（2026-12-19）が計画書に記録され完了条件と対応。検証数値案が確定演出数値と区別され、設計メモで「計画書の案・再パトロール確認対象」と明記（CUT04 は本文でも「案・数値」）。
- コード側の実現可能性を確認: CUT04 現行（ブタ1頭・45 tick フォールスルー、`EXPECTED_SHOTS=14`、`HARD_TIMEOUT_MS=210_000`）、Step 7 現行（`maxPigFall > 0.01`、ステップ 60s）、`FrameCaptureRecorder` は PNG 連番＋`timing.tsv`、`yHeadRot`/`yBodyRot` は clientBot 内で利用実績あり、`VizFile.beatMs()` は防御コピー・`isBeatNear` は `<=`、`LibraryStore.vizCache` は `synchronizedMap`、`jukebox-v2-seed.mjs` の `.viz` は合成生成のため calm/hype 区間追加可能。
- 前回 P2/P3 の反映確認済み（区間マーカーと timing.tsv 後処理、アリーナ、停止後復帰基準、非本番検証承認記録、PNG 表記、調査メモ状態、判定票写し注記、hash01 非中心化意図、§6 記入欄とパトロール様式、status 出力・実効 config の証跡、保護タグ個体）。

## 確認範囲・未確認点

- 確認した文書: B-260 計画書（全体）、設計メモ（全体）、現行調査メモ、改番メモ、パトロール総括、判定票写し、前回のパトロール D 記録。
- 参照したコード: `JukeboxV2BotScenario.java` / `FrameCaptureRecorder.java` / `FuguClientBotMod.java` / `b165-jukebox-sync.mjs` / `real-client-test.ps1` / `jukebox-v2-seed.mjs` / `MobHeadbangFilter.java`（シグネチャのみ） / `LibraryStore.java` / `VizFile.java`（API のみ）。
- 実行は読み取りと SHA-256 計算のみ。ビルド・テスト・ゲーム起動・RCON 操作・ファイル変更は未実行。
- 未確認: 実サーバー/実クライアントでの挙動、TRACK1 の実 `.viz` エネルギー区間の事前解析（未実施）、召喚 UUID の実分布、Dot 監査原本、旧 B-259 修正版原本、他レーン（`feat/b259-cooking-gathering`）、A2/B2/C2 の再確認記録、`MobHeadbangService` 本体の詳細実装。

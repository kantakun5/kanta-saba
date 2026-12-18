# B-260 実装前 独立パトロール 総括（4体・1回目）と改訂2対応

- 実施日: 2026-12-19
- 対象: 改番版 B-260 計画書・設計メモ・現行調査メモ（改番後 SHA: 計画書 `54C656D1…` / 設計メモ `991DFF75…` / 調査メモ `556318D5…`）
- 編成: 異種混成4体並列（`ember-patrol`×3＋`opencode-go/subq-savant-1.4-free#max`×1）、各 Read-Only・観点分割・新規セッション
- 条件: ユーザー「一回パトロールを通して問題がなければ着工」

## 1. 4体の判定結果

| 班 | 担当モデル | セッションID | 観点 | 判定 | P0 | P1 | P2 | P3 | 記録 |
|---|---|---|---|---|---|---|---|---|
| A | `ember-patrol`（Muse Ember 1.1 Max） | `ses_d75f8d100ffdbmJSDBQPoXNLgN` | 振り付け・曲反応・純 Java ロジック | **FAIL** | 0 | 3 | 4 | 3 | [A](2026-12-19-B-260-patrol-A-choreography.md) |
| B | `ember-patrol`（Muse Ember 1.1 Max） | `ses_d75f8d0ffffevKgxEBYNgPNkaD` | フィルタ緩和・安全・config・コマンド | **FAIL** | 0 | 2 | 6 | 4 | [B](2026-12-19-B-260-patrol-B-filter-config.md) |
| C | `ember-patrol`（Muse Ember 1.1 Max） | `ses_d75f8d0fdffeml5T1MhlmVviCv` | サービス統合・I/O・性能・既存回帰 | **FAIL** | 0 | 5 | 5 | 3 | [C](2026-12-19-B-260-patrol-C-service-io.md) |
| D | `opencode-go/subq-savant-1.4-free#max` | `ses_d75f8d0f7ffeoOFHdU3yUcdl6d` | 監査反映・検証シナリオ・完了条件・境界 | **FAIL** | 0 | 4 | 7 | 8 | [D](2026-12-19-B-260-patrol-D-audit-evidence.md) |

**合計: P0=0、P1=14件（論点の重複あり）、全4体 FAIL → 着工不可。**
禁止モジュール変更は不要（C 確認）。既存安全上限・既存除外・既存 API 互換の方針は各観点で整合確認済み。

## 2. P1 論点（重複整理）と改訂2での対応

| # | 論点 | 指摘元 | 改訂2の対応（正本） |
|---|---|---|---|
| 1 | 頭部 `shiftedOnBeat` の拍の源泉が未定義 | A P1-1 | §2・§3.1: `.viz` 実ビート配列 `beatTimesMs` を `BeatView` に持たせ、`isBeatNear(二分探索)` で `|beat - effectivePosMs| <= 110ms`。フォールバックは `floorMod(effectivePosMs,500)<110`。式を固定 |
| 2 | hype のサンプリング集合・最小被覆・境界・欠損が未定義 | A P1-2 / D P1-1 | §2・§3.2: 過去2秒窓 `[pos-2000,pos]` のフレームを `first..last` で定義、N<=40/40超は両端含む均等抽出式、`N*frameStepMs >= 1000ms` かつ平均 `>=` 閾値、決定不能は hype=false のみ。テスト期待値例を追加 |
| 3 | `continuousPhase`・yaw 波形式が未定義、mod後位相×freqMul のずれ | A P1-3 | §2・§3.1: `continuousPhase = 2π*effectivePosMs/beatPeriodMs`（unwrapped・double）、yaw 式を `sin(continuousPhase*freqMul + seed*2π)` で固定、hype/calm は積・最終 ±18°。数値は不変 |
| 4 | ホップ閾値が floor 済み energy 比較だと全グループ常時成立 | D P1-2 / A P2-1 | §3.1: ホップは**生の `bassEnergy01 >= groupHopThreshold`**、pitch 用は `pitchEnergy` に分離。CD は `elapsed >= max(350.0, 350.0*cdMul*(hype?0.70:1.0))`、HEAVY hype 367/368ms 境界をテスト固定 |
| 5 | config 不正値の扱い矛盾・検出不能・NaN で常時 hype | B P1-1 | §2・§3.4・§4.3: 欠損／型不正／範囲外の表を固定。型不正は allow→false、groups→false、threshold→0.62、spread→90。NaN/Inf→0.62（`clampDouble` 非有限 min を流用しない）、spread は int 不正→90 |
| 6 | グループ ON/OFF API 形状・null/空/DEFAULT/レガシー既定が未固定 | B P1-2 | §2・§3.3・§4.5: groups は `EligibilityOptions` に含めず `selectForTick(..., options, enabledGroups)` の独立引数。null→全8有効、空→全除外、レガシーは DEFAULT＋全8有効。`isEligible` 後に判定。scan 256 は除外候補もカウント。`isGroupEnabled` 公開ヘルパー |
| 7 | `.viz` 非同期化の具象方式・ライフサイクル・担当ファイル・10Hz 経路が未決定 | C P1-1 | §2・§3.5・§4.4: サービス内 遅延初期化 単一スレッド daemon Executor＋`vizMirror`/`inFlight`/`retryAfter`。`close()` を `FuguJukeboxPlugin.onDisable()`、`reloadConfig` を `reloadJukeboxConfig()` から呼ぶ（L2 に `FuguJukeboxPlugin.java` 追加）。メインはミラーのみ参照。既存 10Hz 経路は非ゴール残置。`LibraryStore`/`PlaybackManager`/`FrameCaptureRecorder` 非変更 |
| 8 | 世代の定義がない | C P1-2 | §2・§3.5: 2層分離。`VizFile` ミラーは `audioHash` キーで再利用、`BeatView` は毎 tick 無状態再計算、status キャッシュは `(sessionId, audioHash, startedAtServerMs, BeatView)` で対象外を毎 tick 削除。世代番号不要 |
| 9 | 失敗時の再投入・破損ファイルの毎 tick 読込対策が未定義 | C P1-3 | §2・§3.5: `inFlight` で重複投入抑止、失敗は `retryAfter = now + 30_000ms`、ミラー上限案 32 件 |
| 10 | yaw 基準「安定した自然向き」の取得方法・累積防止が未定義 | C P1-4 | §2・§3.5: 基準は各 tick の**体 yaw** `mob.getLocation().getYaw()`、`normalizeYaw(bodyYaw + yawOffsetDeg)`、非有限は yaw 抑止、加算なし。実機で体が動く場合は yaw 無効化 |
| 11 | 20Hz 再確認の意味論・優先順安定性・付け替え有無が未定義 | C P1-5 | §2・§3.5: 優先順は `activeSessions` スナップショット順（`LinkedHashMap`）。再確認はフィルタのみ・**繰り上げ再選定なし**。確認項目（生存・セッション eligible・同一ワールド/距離・除外/グループ）を明記。同一モブ1tick1セッション・付け替えなし |
| 12 | CUT04 の hype/calm・波・ON/OFF 対照の条件生成・観測・合否が未定義、45 tick フォールスルー | D P1-3 | §3.8: `.viz` 事前解析で hype/calm 区間を確定（無ければ seed に検証区間追加）、同一区間 ON→OFF→ON・固定 60 tick、2 体の波、per-tick `xRot`/頭 yaw/体 yaw/位置の CSV/JSON、区間 epoch ms 記録、合否基準（振幅中央値・位相・体 yaw ドリフト・Pos 不変・復帰）、45 tick フォールスルー廃止 |
| 13 | Step 7 の拡張項目のセットアップ・観測量が未定義、`maxPigFall > 0.01` が物理と矛盾 | D P1-4 / D P2 | §3.8: 合否を最大 fall_distance <= 0.25・Y 変位 <= 0.25・Health 不変へ変更。status/OFF/ON/未知引数/ON-OFF 対照を観測。ペット・名前付き村人・重複・冷キャッシュ・取引は可能な範囲で実施し困難項目は単体/CUT04 で担保した旨を記録（取引 GUI 実操作は必須にしない） |

## 3. 主要な P2/P3 の反映（改訂2）

- B: `mobHeadbangGroups()` は `Map<String, Boolean>` 保持とし `Set<MobGroup>` 変換は Service 側（L1/L3 並列コンパイル依存を解消）／`EligibilityOptions` null→DEFAULT／旧 2 コンストラクタは §4.3 既定値委譲・新引数順を固定／status の paused 省略・純関数引数をプリミティブに／テスト行列（allow=true 時も全除外軸 parameterized、status・未知引数で保存非呼出、config 型不正、null entityType、緩和候補の scan カウント、WanderingTrader 許可）／status 文言を「名前付き村人・行商人」に統一／equalsIgnoreCase・余分引数・`PLAYER_SUBS` 不変／短縮 MobCandidate の罠注意／実機検証失敗時の差し戻し手順。
- C: status キャッシュはメイン tick 再構築・削除で構造的に破棄要件を満たす／リロードは `reloadConfig` 配線で解消／作業量計測条件を証跡化／純関数・小クラス化でテスト可能に／「単調時計」定義と壁時計後退時の安全側／`isBeatNear` 高速化は `fugu-jukebox-core` 非対象と明記／VANILLA_DISC の status 表示／距離同点は入力順（既存踏襲）で要件に影響なし。
- A: `hash01` を SplitMix64 固定式・seed 一本化・offset は 0..spread（平均遅れ意図）／無効入力契約（0 姿勢・NaN 非伝播・非有限 bpm 120）／分類は列挙表＋列挙外 DEFAULT・toUpperCase 正規化・WARDEN 注記・MOOSHROOM 整理／bpm 厳密不等号・window 110 固定・hype 遷移跳躍は許容。
- D: 区間マーカーは report に記録し `timing.tsv` と後処理突合（`FrameCaptureRecorder.java` 非変更）／`EXPECTED_SHOTS`・`HARD_TIMEOUT_MS` 更新を明記／アリーナは屋根・`time set midnight`＋`doDaylightCycle false`（終了時復元）・隔離セル・`PersistenceRequired`／停止後 40 tick・±10° 復帰・体 yaw ドリフト 5° の合否案／非本番検証実行の承認日時・範囲を記録／設計メモの PNG 表記修正／調査メモ状態更新／判定票写しに旧 B-259 注記／実装依頼雛形の記入欄とパトロール記録様式を §6 に追加／`BOT_HITS=0` 手順・status 出力・実効 config の証跡保存／保護タグ個体は `Tags:["trader"]` のみを除外理由に。

## 4. 改訂2後の状態

- 改訂2 の 3 文書 SHA-256（2026-12-19）:
  - `docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md`: `E0A3DB75C4021550B8DF4C149A71E39E3E5F1497821F0834D792C032C0C41F39`
  - `docs/audits/2026-12-18-B-260-jukebox-mob-headbang-design.md`: `6BEBC7228C7CB9E4623C14E867920C4DABBFB6755350227DC3A0A4FD543A5FFB`
  - `docs/audits/2026-12-18-jukebox-mob-headbang-current-analysis.md`: `F454EFD8068A1B41E42A52E0A1E498F8F9C55836AD945539F6A97175D2C4612A`
- 改訂2 は Dot 監査へ再提出し、独立パトロール 4 体（新規セッション）で P1 解消と新規矛盾の有無を再確認する。
- 再パトロール 4 体全員 `P0=0/P1=0` となった場合、ユーザー条件「一回パトロールを通して問題がなければ着工」に従い、着工承認の確認へ進む。

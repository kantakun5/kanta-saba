# B-260 設計メモ: ジュークボックス×モブのヘドバン拡張（2026-12-18 / 改訂2: 2026-12-19）

- 対象: [B-260計画書](../batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md)。12/19 の数値決定は正本に従う。本メモは着工・実行・検証の許可ではない。
- 改番履歴: 2026-12-19 旧 B-259 → B-260（他レーン `feat/b259-cooking-gathering` が B-259 を使用中のため。内容は旧 B-259 修正版と同一、番号表記のみ変更）。
- 改訂履歴（改訂2）: 2026-12-19 実装前独立パトロール4体（A/B/C/D）の P1・主要 P2/P3 指摘を反映。正本計画書 §3〜§6 と本メモ §2 を同期。
- 基準 `main`: `a10a0302`（2026-12-18）
- ユーザー確定要望（2026-12-18 ヒアリング）:
  - 方向性: **設定・UIの詳細化** / **振り付け・曲反応の深化** / **検証・証拠の充実**
  - 既存安全仕様: **一部緩和を相談** → **テイム済みペットの参加** と **名前付き村人・行商人も参加** を緩和
  - 進め方: **新バッチで計画→監査→実装**
  - 振り付け・曲反応の規模: **中規模（種別個性＋曲反応＋群れの波）**
- 関連調査: [現行調査メモ](2026-12-18-jukebox-mob-headbang-current-analysis.md)
- パトロール記録: `2026-12-19-B-260-patrol-A-choreography.md` / `-B-filter-config.md` / `-C-service-io.md` / `-D-audit-evidence.md`

---

## 1. 現行実装の要点（変更対象）

- `MobHeadbangService` が 20Hz（メインスレッド）で `activeSessions` の所有者設定 `mobHeadbangEnabled` を確認し、4 tick ごとに半径 24m の `Mob` をスキャン（`eligibleSessions` は現行 `HashMap` のため順序不定）。
- `MobHeadbangFilter` が deny-by-default で除外判定・上限（per-session 32 / global 64 / scan 256）・安全ホップ条件を提供。
- 現行 `computeBeatSnapshot` は `.viz`（`VizFile`: bpm / beatMs / 16 帯域 × 50ms フレーム）から `onBeat`（±110ms）・低域 4 帯域平均 `bassEnergy01`・`bpm` を算出。`.viz` 無しは 120BPM/500ms のフォールバック。`libraryStore.loadVizFile(audioHash)` をメインスレッドから毎 tick 呼ぶ（LRU `vizCache` 32 件、未キャッシュ時はメインスレッドでファイル読込＋CRC/パース）。
- `applyHeadbang` は全モブ一律の pitch（onBeat 26〜40°、オフビート `-24*sin(phase)*energy`、clamp ±40°）＋ `mob.lookAt(..., 60f, 45f)`（基準は `eye.getYaw()`＝頭の現在 yaw）、および `onBeat && bass>=0.35` で安全小ホップ `SAFE_HOP_VELOCITY_Y=0.18`（CD 350ms、`canSafeMicroHop` 条件、時刻源は `System.currentTimeMillis()`）。
- 設定は `config.yml` `playback.mob-headbang-default/radius/max-per-session/global-tick-cap` の 4 つ。所有者設定は `PlayerJukeboxSettings.mobHeadbangEnabled`（JSON 永続化・Companion トグル・fallback GUI）。
- コマンドは `/jb headbang [on|off]`（別名 `hb`、引数なしトグル）。タブ補完は `on`/`off`。`/jb reload`（admin）→ `FuguJukeboxPlugin.reloadJukeboxConfig()` は `jukeboxConfig` のみ差し替え、サービスは旧 config 参照のまま。`onDisable()` はサービス停止を呼んでいない。
- 既存テスト: `MobHeadbangFilterTest`、`LibraryAndGrabTest`、Companion `JukeboxSyncListenClientTest` 等。`fugu-jukebox` テスト 25 ファイル。`new MobHeadbangService(cfg, store)` 直接生成は 9 テストファイル 16 箇所。
- 既存実機検証: 実クライアント `JukeboxV2BotScenario` CUT04（ブタ XRot 観測＋静止画1枚、45 tick フォールスルーあり、`EXPECTED_SHOTS=14`・`HARD_TIMEOUT_MS=210_000`）。2-Bot ライブ `b165-jukebox-sync.mjs` Step 7（ブタ nod・`maxPigFall > 0.01` で FAIL・無敵村人不変・トグル文言確認）。
- 検証専用録画 `FrameCaptureRecorder`（`FUGU_BOT_FRAMES_DIR` / `FUGU_BOT_FRAMES_FPS`、20fps・**PNG 連番 `frame_%05d.png`**＋`timing.tsv`）が `JukeboxV2BotScenario` でも利用可能（`FuguClientBotMod` が登録）。`FrameCaptureRecorder.java` は本バッチで変更しない。

---

## 2. 変更設計（正本 §3 の詳細）

### 2.1 `MobHeadbangChoreography`（Pure Java・新規）

- 分類: `MobGroup` 8 種。正本 §3.1 の分類表に列挙した既知種別のみを分類し、列挙外・未知・null・空白は DEFAULT。`classify` は `toUpperCase(Locale.ROOT)` 正規化。重複は優先順位 SMALL > ARTHROPOD > FLOATING > SLIME > HEAVY > HUMANOID > QUAD。WARDEN は Filter 除外種である旨を注記（classify 上は HEAVY）。`MOOSHROOM`/`MUSHROOM_COW` は実名突合で整理。
- 乱数: `hash01(UUID)` は SplitMix64 ベース・53bit 精度の固定式（正本 §3.1 にコード記載）。`seed = hash01(uuid)` を 1 本化し、`phaseOffsetMs = seed × spread`（0..spread の遅れ方向。平均 `spread/2` 遅れは意図）と yaw 位相 `seed * 2π` に同じ値を使用。
- pose 式（正本 §3.1 に完全記載）:
  - `long effectivePosMs = posMs + (long) (seed × spread)`（hype 時 spread ×0.35、切り捨て。引数 posMs を権威とする）
  - `shiftedOnBeat` は viz あり: `MobHeadbangBeatAnalysis.isBeatNear(beat.beatTimesMs(), effectivePosMs, 110)`（実ビート配列の二分探索）。viz なし: `Math.floorMod(effectivePosMs, 500L) < 110L`（既存フォールバックと同型）。
  - `beatPeriodMs = 60000.0 / max(60.0, bpm)`（double）。`continuousPhase = 2π × effectivePosMs / beatPeriodMs`（unwrapped、mod なし）。
  - `pitchEnergy = max(0.55, bassEnergy01)`。`basePitch = shiftedOnBeat ? 26 + pitchEnergy*14 : -24 × sin(continuousPhase × freqMul) × pitchEnergy`。
  - `pitchDeg = clamp(basePitch × ampMul × (hype?1.20:1.0) × (calm?0.80:1.0), -40, +40)`。
  - `yawOffsetDeg = clamp(sin(continuousPhase × freqMul + seed × 2π) × yawMaxDeg × (hype?1.25:1.0) × (calm?0.70:1.0), -18, +18)`。
  - calm は `vizPresent && overallEnergy01 < 0.35`。
  - 無効入力（一本化）: 引数（group/beat/mobUuid）null・bass/overall 非有限・pos<0 は 0 姿勢。bpm 非有限/<=0 は 120 として計算、spread は非有限→0・有限は 0..250 clamp、seed は 0..1 clamp。NaN を出力しない。`hash01(null)=0.0`、`hopIntervalMs` の null は 350.0、`shouldHop` の null は false。
  - hype 遷移 tick・onBeat 遷移時の跳躍は許容し連続性テスト対象外。
- ホップ:
  - `hopIntervalMs = max(350.0, 350.0 × cdMul × (hype ? 0.70 : 1.0))`（double。HEAVY hype は 367.5ms → elapsed>=367.5、367 不可・368 可）。
  - `shouldHop = beat.onBeat() && beat.bassEnergy01() >= groupHopThreshold && elapsed >= hopIntervalMs`。**閾値比較は生の bassEnergy01**（`pitchEnergy` ではない）。`canSafeMicroHop` はサービス側で AND。
  - サービスは単調時計 `System.nanoTime()/1_000_000L` の差分を渡す。制御元セッションが変わっても `lastHopMsByMob` は引継ぎ、現 tick が共有 onBeat でなければホップしない（catch-up なし）。

### 2.2 `MobHeadbangBeatAnalysis`（Pure Java・新規）

- `BeatView(boolean vizPresent, boolean onBeat, float bassEnergy01, float overallEnergy01, boolean hype, long posMs, float bpm, int[] beatTimesMs)`。`beatTimesMs` はソート済み配列への参照を保持し clone しない（null は空配列、accessor は内部参照・変更禁止）。equals/hashCode は override しない。`prepareBeatTimes(VizFile)` がソート済み配列を作り、本番はミラー投入時に 1 回だけ実行、主 API `fromViz(VizFile, int[] sortedBeatTimes, long posMs, int windowMs, double hypeThreshold)` に毎 tick 同一参照を渡す（簡易版 `fromViz(viz, posMs, windowMs, threshold)` は prepare を呼ぶテスト用）。fallback の `BeatView.posMs` は `safePos`。
- 無効入力（viz null / frameCount 0 / pos<0 / frameStepMs<=0）は `fallback(posMs)`。
- bpm は厳密 `40 < bpm < 240`、外は 120。`onBeat` は `isBeatNear(posMs, max(0, windowMs))`（本番 window=110 固定）。
- 現在フレーム index = `min(frameCount-1, max(0, posMs / frameStepMs))`。`bassEnergy01` = 帯域 0..3 平均/255、`overallEnergy01` = 16 帯域平均/255。
- hype 式:
  - フレーム時刻 `t_i = i * frameStepMs`。`first = max(0, ceil((posMs - 2000) / frameStepMs))`、`last = min(frameCount - 1, floor(posMs / frameStepMs))`、`N = last - first + 1`。
  - `N <= 0` または `N * frameStepMs < 1000` → hype=false（viz が有効なら他値はそのまま）。
  - `sampleCount = min(N, 40)`。`sampleIdx(k) = (sampleCount==1) ? first : first + floor(k*(N-1)/(sampleCount-1))`（k=0..sampleCount-1、両端含む均等）。
  - `avg = mean(overallEnergy01(sampleIdx(k)))`。`hype = avg >= threshold`。threshold は非有限/NaN → 0.62、範囲外 0..1 clamp。
  - 窓は過去方向のみ。未来フレーム・旧曲フレーム・未サンプル区間を埋めない。posMs 巻き戻し時も同じ式で再計算（持越しなし）。
- `fallback(posMs)`: safePos=max(0,posMs)、`onBeat = safePos%500 < 110`、bass=0.65/0.35、overall=0.5、hype=false、bpm=120、beatTimesMs=空、vizPresent=false。
- `isBeatNear(int[] sortedBeats, long posMs, int windowMs)`: long 比較の手動二分探索（int[] への long cast をしない）で `|beat - posMs| <= windowMs`。null/空は false。

### 2.3 `MobHeadbangFilter`（緩和・グループ API）

- `EligibilityOptions(allowTamedPets, allowNamedVillagers)`、`DEFAULT=(false,false)`、null は呼出側（静的メソッド冒頭）で DEFAULT に正規化（record compact constructor では null 呼出を捕捉できない）。
- `isEligible(c, options)`: `c==null` は false。テイム済みは `tamed` 条件のみ解除、名前付き村人は `villagerOrTraderWithCustomName` 条件のみ解除。座り/乗車/乗客/リード/睡眠/無敵/ボス/AIなし/silent/種別除外/PDC/タグは継続除外。旧単一引数 `isEligible(c)` は DEFAULT 委譲。
- グループ ON/OFF は `selectForTick(sessions, caps..., EligibilityOptions options, Set<MobGroup> enabledGroups)` の**独立引数**。`EligibilityOptions` には含めない。`isEligible(c, options)` はグループを見ない。`enabledGroups==null` は全 8 グループ有効（レガシー互換）、空集合は全候補除外（fail-closed）、未知種別は DEFAULT 扱い。既存 3/4 引数は DEFAULT＋全 8 グループ有効で委譲。
- scanned カウント（dedup 後）は除外・グループ判定より先（**グループ除外候補も scan 256 にカウント**）。`isEligible` 通過後に `enabledGroups.contains(classify(entityTypeName))` を判定。
- 20Hz 再確認用の公開ヘルパー `isGroupEnabled(c, enabledGroups)` を追加。`c==null`→false を先に判定、`enabledGroups==null`→全有効、空集合→false。`toCandidate` は不変。距離同点は入力順（stable sort・現行踏襲）でよい。
- 既存 9 テストの `new MobHeadbangService(...)` 直接生成はコンストラクタ互換で回帰しない。

### 2.4 `JukeboxConfig` / `config.yml`（詳細化）

- 既存 4 キー不変。新規 12 キー（正本 §4.3）。
- 読み込み規則:
  - 欠損（`contains` false）→ 既定値。
  - 存在して型不正: allow 系 → `false`、groups → そのグループ `false`、threshold → `0.62`、spread → `90`。
  - 有限数値の範囲外 → clamp（threshold 0..1、spread 0..250）。
  - threshold の NaN/Infinity → `0.62`（`clampDouble` の非有限→min を流用しない）。spread は `contains && isInt` のみ採用（`120.0` の Double・小数・文字列は 90）。groups 親節が存在して非セクションなら全 8 グループ false、欠損なら全 true。
  - コンストラクタ側でも同じ正規化（Map null・値 null は欠損扱い true、未知キーは捨てる）。
- 保持形: `Map<String, Boolean> mobHeadbangGroups()`（8 キー固定 unmodifiable、欠損 true）。`JukeboxConfig` は `MobGroup` を import しない（`Set<MobGroup>` 変換は Service 側。L1/L3 並列可）。
- 新 getter: `mobHeadbangAllowTamedPets()`, `mobHeadbangAllowNamedVillagers()`, `mobHeadbangHypeThreshold()`, `mobHeadbangPhaseSpreadMs()`, `mobHeadbangGroups()`。
- 既存 2 コンストラクタは新マスタへ §4.3 既定値を渡して委譲。新引数は末尾 `hologramEnabled` の後に `allowTamedPets, allowNamedVillagers, hypeThreshold, phaseSpreadMs, groups` の順。
- リロード: `MobHeadbangService.reloadConfig(JukeboxConfig)` を追加し、`FuguJukeboxPlugin.reloadJukeboxConfig()` の `this.jukeboxConfig = ...` 直後に呼ぶ。

### 2.5 `JukeboxCommand`

- `/jb headbang`（引数なし）トグル、`on|off|true|false`（equalsIgnoreCase）設定保存＋`sendSettingsSync` は既存互換（第 2 引数のみ判定、余分な第 3 引数は無視）。第 2 引数 `status` は読み取り専用（`updateSettings`/`sendSettingsSync` を呼ばない）。未知の第 2 引数は設定不変＋使い方表示。
- `formatHeadbangStatus` 相当は純関数へ切り出し、プリミティブ引数（曲名/BPM/hype/設定値）で受ける。
- タブ補完 `headbang|hb` は `on`, `off`, `status`。`PLAYER_SUBS` は変更しない。`sendHelp` 更新。
- status 6 項目（正本 §3.7）。第 3 項は「テイム済みペット」「名前付き村人・行商人」と明記し、座り・保護 PDC/タグ付き商人 NPC 等は許可設定でも除外する旨を添える。第 6 項は自分の所有する非 paused の有効再生がある場合のみ、paused・停止・設定 OFF では省略、VANILLA_DISC はフォールバック BeatView で表示。

### 2.6 `MobHeadbangService` 統合

```
[メインスレッド 20Hz]
  activeSessions スナップショット順 → eligible セッション LinkedHashMap
  BeatView: vizMirror.get(hash) があれば fromViz、なければ fallback（I/Oなし）
  status キャッシュ更新・対象外セッション削除
  5Hz ヒント候補（selectForTick: options + enabledGroups, scan256/cap32/64）
  20Hz 再確認（生存・セッション eligible・同一ワールド/距離・isEligible/isGroupEnabled）
  適用: pose(bodyYaw基準) → lookAt(60f,45f)、shouldHop && canSafeMicroHop → velY 0.18

[単一スレッド daemon Executor（遅延初期化）]
  vizMirror ミス & !inFlight & retry期限超過 → libraryStore.loadVizFile(hash)
    成功: vizMirror.put, retry 削除 / 失敗: retryAfter = now + 30_000ms
  inFlight は完了時に必ず解除
```

- 非同期取得: ミラーは `ConcurrentHashMap<String, VizEntry(VizFile, int[] sortedBeatTimes)>`（上限確定 32 件、挿入順で古い順削除）、`vizInFlight`、`vizRetryAfterMs`（retry 間隔 30,000ms。期限切れ遅延掃除または上限 512 件）。ソート済みビート配列は非同期投入時に `prepareBeatTimes` で 1 回生成。`audioHash` 空は非同期投入しない。`VizFile` は audioHash キーで再利用（曲切替で破棄しない）。曲切替・停止・再開で旧解析を持つことはない。時計は retry 期限・ホップ経過とも注入 `LongSupplier` 単調 ms に統一（`tickMainThread` の nowMs は位置計算専用）。
- `BeatView` は毎 tick 現在 `posMs` から無状態に再計算（世代番号不要）。status キャッシュ `lastBeatBySession` は `(sessionId, audioHash, startedAtServerMs, BeatView)` を持ち、対象外セッションを毎 tick 削除。メインスレッド限定読み書き。`latestBeatForSession(sessionId)` を公開（null は第6項目省略）。同一所有者の複数セッションは `PlaybackManager.findByOwner` 先頭一致前例。VANILLA_DISC はキャッシュ済みフォールバック BeatView で表示。陳腐化は最大1tick として許容。
- 20Hz 再確認: 候補ごとに生存、セッション eligible（activeSessions に含まれ paused でない・所有者設定 ON・ワールド取得可・セッション中心チャンクがロード済み）、同一ワールド・半径以内、`isEligible(c, options)`・`isGroupEnabled(c, enabledGroups)`。落ちた候補はその tick 適用しない（フィルタのみ、繰り上げ再選定なし）。同一モブは 1tick 最大 1 セッション（候補選定の重複排除）、落ちても他セッションへ付け替えない。距離同点は入力順（stable sort・現行踏襲）でよい。
- 向き: 基準は各 tick の `mob.getLocation().getYaw()`（体 yaw）。`targetYawDeg = normalizeYaw(bodyYaw + pose.yawOffsetDeg())`。体 yaw 非有限なら yaw 抑止し `eye.getYaw()` 方向へ pitch のみ適用。`lookAt` のターゲットは既存計算と同型に `eye` から targetYaw 方向へ水平 3.0、pitch 方向へ 3.0 の点。速度引数 `60f, 45f` 維持。前回命令値・前 tick の頭 yaw を基準に加算しない。事前の有効化ゲートは置かず、CUT04 で体 yaw の正味ドリフトを測定し基準超過時は振幅 0 へ差し戻して再検証（本番配備は別承認）。
- ホップ: 単調時計 ms（注入 `LongSupplier`、retry 期限と同一ドメイン）。`lastHopMsByMob` は上限 4096 件（確定）＋周期クリア＋10 秒超過除去。エントリ無しは初回＝経過∞＝判定可能。制御元切替でも引継ぎ、catch-up なし。`fallDistance` 非変更・AI フラグ非変更・速度 0.18 固定。
- ライフサイクル: `close()`（Executor shutdownNow）を追加し `FuguJukeboxPlugin.onDisable()` から呼ぶ。`close()` 後は closed フラグで投入せずフォールバック維持。既存 2/3 引数コンストラクタ互換、テスト用に `ExecutorService` / `LongSupplier` 注入コンストラクタを追加（注入 Executor は Service が所有）。`reloadConfig` の派生値（EligibilityOptions・enabledGroups）は毎 tick 現行 config から導出。生成照合・再確認フィルタ・基準保持は純関数／小クラスへ切り出してテスト可能にする。
- 既存 10Hz 経路（`PlaybackManager.pushVizBundle` 等）の同期 `loadVizFile` は残置（非ゴール）。`FrameCaptureRecorder.java`・`PlaybackManager.java`・`LibraryStore.java` は変更しない。
- 変更ファイル: `MobHeadbangService.java`＋`FuguJukeboxPlugin.java`（`onDisable` の `close()` 呼出・`reloadJukeboxConfig` の `reloadConfig` 呼出のみ）。

### 2.7 検証・証跡

- 単体テスト: 正本 §3.8 の行列（Choreography / BeatAnalysis / Filter 追加 / config 型不正 / コマンド status・未知引数で保存非呼出 / サービス統合）。
- CUT04: `.viz` を Node 側で事前解析して hype/calm 区間 ms を決定（無ければ `jukebox-v2-seed.mjs` に CUT04 専用トラックを追加。共有シード変更時は既存5シナリオ回帰）。`JukeboxV2BotScenario` に `hash01` の厳密式を複製し `|Δseed| >= 0.5` のブタ 2 体を選定（1体1セルまたは2ブロック以上離す）。屋根付き隔離セル・`time set midnight`＋`doDaylightCycle false`（終了時復元）・`PersistenceRequired`。ブタ 2 体（波）・ゾンビ・クモ・立ちテイム済みオオカミ・名前付き通常村人・座りテイム済み猫・保護タグ個体（`Tags:["trader"]`、無敵/座り/NoAI なし）。同一再生区間で ON→OFF→ON を 60 tick に確定して観測、per-tick の `xRot`/`yHeadRot`/`yBodyRot`/`Pos` を CSV/JSON 保存、区間 epoch ms を report に記録、Health は開始前基準・許容差 ±0.1（案）。合否案: 振幅は局所ピーク−直前の谷の差の中央値、ON pitch 振幅中央値 >= 4°、OFF <= 1°、ON yaw 振幅 > OFF、ブタ 2 体は解析期待値（`|Δseed|×spread`、hype 上限 31.5ms）併記＋相互相関、体 yaw 正味ドリフト <= 5°、水平 `Pos` 不変、停止後 40 tick 以内に安静ベースライン ±10° 以内復帰、対象外個体は ON でも振幅 < 4°。45 tick フォールスルー廃止。`EXPECTED_SHOTS`・`HARD_TIMEOUT_MS` 更新（300 秒超は `-TimeoutSec` 明示）。録画は PNG＋`timing.tsv` を区間 epoch ms と突合 → `ffmpeg libwebp_anim` で Animated WebP。`FrameCaptureRecorder.java` 非変更。
- Step 7: `maxPigFall > 0.01` を「最大 fall_distance <= 0.25・Y 変位上限 <= 0.25・Health 不変」に変更。status 出力・OFF 停止・ON 再開・未知引数不変・ON/OFF 対照。テイム済みペット/名前付き村人・重複セッション・冷キャッシュ/欠損・取引/ペット行動は可能な範囲で実施し、困難な項目は単体・CUT04 で担保した旨を記録（取引 GUI 実操作は必須にしない）。
- 証跡 `docs/audits/2026-12-19-B-260-evidence-shots/` に、スクショ・per-tick CSV/JSON・Animated WebP・`/jb headbang status` 出力・実効 config 値・実行 JSON・フレームサマリ・区間対応を保存。対象コミット・曲/個体条件・日時と対応づけ。
- `BOT_HITS=0`: FuguCompanion JAR のエントリ一覧を検査し `clientBot` 由来クラス混入 0 件を確認。`compileClientBotJava`＋`:fugu-companion-fabric:test` PASS。
- 作業量計測: 多数セッション時の tick 処理時間計測条件（セッション数・近傍モブ数・平均/最大・計測方法）を証跡に記録（閾値は必要なら別途）。
- 独立パトロール 4 体（ember-patrol×3＋savant×1）を観点分割で並列実行。記録様式は正本 §6.3。

---

## 3. リスク・注意点

- **頭だけの動きは未実測**: 体の回転・累積・残留や通常の取引/AI への影響が確認された場合は該当動作を有効化せず、数値変更は別承認。yaw は補正適用後も ±18° 以内。実機で体 yaw が動く場合は yaw 機能を無効化。
- **名前付き通常村人**: 頭以外の動きや取引・AI に影響しないことは未実測。通常取引の対照で確認し、干渉があれば動作を有効化しない。保護 PDC 付き商人は常に除外。
- **テイム済みペットのオーナー追従との干渉**: 体 yaw 基準 + `lookAt` 上書きは既存モブと同じ。リード・騎乗・座り・睡眠は除外継続。
- **既存テストの互換**: `MobHeadbangFilterTest` の単一引数 API は厳格既定を維持するため既存アサーションは不変。`JukeboxConfig` の既存コンストラクタ 2 本は委譲で残す。既存 9 テストファイルの `new MobHeadbangService` は遅延初期化でスレッドを漏らさない。短縮 `MobCandidate` コンストラクタは `tamed = sittingTameable` のため緩和テストに使わない。
- **非同期取得**: ミラー上限・inFlight・retry 30 秒で 20Hz の再投入と破損ファイルの毎回読込を防ぐ。既存 10Hz 経路の同期読込は残置（既存問題）。
- **hatch/検証の数値**: CUT04 合否の振幅中央値 4°/1°、体 yaw ドリフト 5°、復帰 40 tick/±10°、fall_distance 0.25、Y 変位 0.25 は計画書の案であり、再パトロールで確認対象（12/19 確定の演出数値とは別枠の検証基準）。
- **数値は 12/19 本人確定済み**。対象版と SHA の着工承認・非本番枠の検証承認とは別。今後の数値変更は本人に差し戻す。
- **他レーンとの競合**: `fugu-jukebox` を触る他レーンは現状なし。`fugu-companion-fabric` と `distribution` は複数レーンが触っているため、対象ファイルを `JukeboxV2BotScenario.java`・`b165-jukebox-sync.mjs`・必要時のみ `jukebox-v2-seed.mjs` に限定し、着手時に `fugu-coord status` 再確認・競合時は調整。

## 4. 非ゴール（今回やらない）
- 再生者個人の強さ三段階設定、Companion 設定画面の新規 UI 拡張、聴取者ごとの表示 OFF（描画 Mixin）
- パーティクル・音・照明などの演出、プレイヤーのダンス参加、報酬・実績
- 体全体の動き・大ジャンプ・伸縮（中規模のため）
- 既存安全上限（24m・32/64・256・0.18 ホップ）・ボス/無敵/AIなし/PDC・タグ除外の変更
- プロトコル・既存 UI・`fugu-jukebox-core` の変更、既存 10Hz 経路の非同期化、`FrameCaptureRecorder.java` の変更
- 本番・`pins.json`・`STATUS.md`/`NEXT-CONTEXT.md`・秘密・本番 DB への接触

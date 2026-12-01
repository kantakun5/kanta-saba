# B-130 P2 設計メモ — マルチコア生成・メインスレッドバッチ配置・指標ログ

作成: 2026-11-29（改訂 v2: Kimiパトロール P1-01〜07 / P2-01〜04 反映）  
親計画書: [B-130-MODULAR-RAID.md](B-130-MODULAR-RAID.md)  
状態: **CLOSED（2026-11-29、パトロール Round 4 P0/P1/P2=0、Gradle 77/77 PASS、実機ライブ 2 回連続 PASS・スクショ証拠取得済み）**

---

## 1. ユーザー確定事項（2026-11-29）

- **スコープ**: 非同期生成＋メインスレッドのバッチ配置＋指標ログに集中（16×16固定維持、可変サイズ 8〜25 は P3）。
- **1 tick あたりの配置時間予算**: 既定 **3.0ms/tick**（`raid.generation.batch-budget-ms` で 0.5〜20.0ms に変更可能）。
- **生成中の `/raid test` 挙動**: 完了後に自動で入口へテレポート（「生成中…」と通知し、配置完了と同時に自動転送）。

### 非ゴール（P2では触らない）

- 2〜4階層・階層分離・サイズ可変（P3）
- 抽出・死亡ルール・Bags/Auction/DeathKeep 接続（P4）
- 30+モジュール・見た目の作り込み・文言表作成（P5 / デザイン領域）
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、playit、秘密ファイル、プレイヤーDB

---

## 2. 現状（P1）の課題

`RaidWorldService.rebuild()` は以下をすべて Paper メインスレッドで同期一括実行していた。

1. `clearArea()` で外周マージン・上下含む **58,254 ブロック**（3×4, size=16, floor=63, height=4: x=-4..52, z=-4..68, y=59..72 の両端含む）を毎回 `setType(AIR)`（既存AIRもスキップせず実行）。
2. 12 モジュール分の床・天井・壁・ドア・照明・目印・チェストを同期的に配置（同一座標への重複 `setType` も発生）。
3. 計測ログが件数のみで、合成時間・配置時間・1 tick 最大占有時間・予算超過tick数・使用ワーカー数が追えない。

---

## 3. P2 パイプライン設計（v2 確定版）

    [Main Thread] /raid test or /raid rebuild
      -> SeedParseResult (ABSENT / VALID / INVALID; 不正値は即エラー終了)
      -> 旧 RaidBuildHandle の完全キャンセル（cancelled=true + 全子Future/batchTask/batcher停止）
      -> generationId 採番 + World 準備 (worldPrepareMs 計測) + 設定スナップショット
      -> 状態遷移 (SYNTHESIZING)
           ↓ (非同期投入: ノンブロッキング CompletableFuture + 専用 workerExecutor 明示)
    [Worker Pool: fugu-raid-worker-1..N]
      1. RaidLayoutGenerator.generate(width, depth, seed)
      2. RaidModuleSynthesizer — 各セルを並列合成（cancelled/interrupt 境界確認付き）
         ・Bukkit World API 呼び出しゼロ（純Java・スレッドセーフ）
         ・CompletableFuture.allOf + thenApplyAsync(..., executor) で非ブロッキング結合
         ・初回 (previousBounds==null) は P1 等価の initialClearBounds() と union して外周・上下残骸も AIR 化
         ・2回目以降は dirtyBounds と union
           ↓ (Main Thread へ runTask で復帰)
    [Main Thread -> Async Chunk Preload]
      ・generationId / handle.isCancelled 確認
      ・clearBounds の全対象チャンクを World#getChunkAtAsync(cx, cz) で非同期事前ロード（メインで join/get しない）
      ・全チャンクロード完了後に runTask で Main Thread 復帰
           ↓
    [Main Thread: 退避 & RaidBlockBatcher (runTaskTimer 0L, 1L)]
      ・PLACING 遷移前に既存レイド内プレイヤーの closeInventory()＋安全位置へ一時退避（pendingTeleports へ自動帰還登録）
      ・PLACING 中は RaidBuildGuardListener でレイド内のブロック設置/破壊/インベントリ開封/インタラクト/外部テレポートを拒否
      ・dirtyBounds = dirtyBounds.union(plan.moduleBounds()) を PLACING 開始前に記録
      ・1 tick ごとに stepTick(): 最低1操作前進保証 + 毎操作後に予算確認 + maxBlocksPerTick 上限 + overBudgetTicks 記録
      ・Phase 1: ブロック適用（既存 Material 一致時はスキップ）
      ・Phase 2: チェスト適用（getBlockInventory().clear() -> SIMPLE_DUNGEON + lootSeed -> update(true,false); Chest 取得失敗時は例外で FAILED 確定）
      ・事前準備/合成/チャンクロード/配置/完了のどの例外も共通 failGeneration() で FAILED 確定（dirtyBounds保持・待機者解放・安全通知）
           ↓ (完了時: chestsPlaced == plan.chests().size() 検証)
    [Main Thread: 確定処理]
      ・layout / lootLocations / dirtyBounds=moduleBounds / lastMetrics / state=READY 更新
      ・指標ログ1行出力
      ・pendingTeleports のオンラインプレイヤーへ安全転送（teleport成功時のみ完了メッセージ＆元座標確定）

---

## 4. クラス構成と公開契約（`dev.fugu.raid`）

| クラス | 役割 | スレッド |
|---|---|---|
| `RaidBuildState` | enum: `IDLE`, `SYNTHESIZING`, `PLACING`, `READY`, `FAILED` | 全スレッド |
| `RaidBlockEdit` | record `(int x, int y, int z, Material material)` | 純データ |
| `RaidChestSpec` | record `(int x, int y, int z, long lootSeed, RaidCell cell, int index)` | 純データ |
| `RaidBuildBounds` | record `(minX..maxZ)` + `forLayout(...)` / `initialClearBounds(...)` / `union(...)` / `contains(...)` | 純データ |
| `RaidBuildPlan` | record（不変・`List.copyOf`） | 不変データ |
| `RaidBuildMetrics` | record（全計測値＋`overBudgetTicks`＋`worldPrepareMs`） + `toLogLine()` / `toStatusFragment()` | 不変データ |
| `RaidSynthesisTask` | record `(CompletableFuture<RaidBuildPlan> planFuture, Runnable cancelAction)` — 子Future含む一括キャンセル所有 | 全スレッド |
| `RaidModuleSynthesizer` | 並列合成（`startAsync(...)` / `synthesizeAsync(...)` / テスト用 `synthesize(...)`、キャンセル確認・P1等価初回クリア対応） | Worker |
| `RaidBlockApplier` | interface: `boolean applyBlock(...)`, `boolean applyChest(...)` | Main / Test |
| `RaidBlockBatcher` | tick予算付きバッチ実行器（毎操作後予算確認・最低1操作前進・`overBudgetTicks`・`applyChest=false` は例外で失敗扱い） | Main / Test |
| `PaperRaidBlockApplier` | Paper `World` 実装（同一Materialスキップ・Chest取得失敗は `IllegalStateException`） | Main |
| `RaidBuildLifecycle` | 待機キュー・世代管理・別シード supersede・leave/Quit キャンセルの純Java状態ロジック（単体テスト対象） | Main / Test |
| `RaidBuildGuardListener` | `PLACING` 中のブロック操作・インベントリ開封・インタラクト・外部侵入のガード | Main |
| `RaidLayout` | `connections` の各 `Set` も `Set.copyOf` で deep-copy（P2-01） | 不変データ |
| `RaidConfig` | 既存設定 + `workerThreads()`, `batchBudgetMillis()`, `maxBlocksPerTick()` | Main |
| `RaidWorldService` | 世代Handle管理・非同期チャンクロード・退避・バッチ駆動・共通失敗確定・指標出力 | Main 中心 |
| `RaidCommand` | `/raid <test|leave|status|map|rebuild|metrics> [seed]`（3態 seed 解析で不正値即拒否） | Main |
| `FuguRaidPlugin` | 初期化・`PlayerQuitEvent` / `RaidBuildGuardListener` 登録・終了時シャットダウン | Main |

### 4.1 待機キュー・退避・世代交代の契約（P1-05 / R2-P1-01〜02 / R2-P2-01〜02）

- **退避失敗フェイルクローズ（R2-P1-01）**: `PLACING` 開始前の在場者退避で 1 人でも `teleport == false` または退避後もレイド残留となった場合は `PLACING` に進まず 0 操作で `failGeneration()` へ確定させる（`evacuatedFromRaid=true` は退避成功者のみ付与）。`PLACING` 突入直前および各 tick の `stepTick()` 直前にも在場者ゼロを二重確認する。
- **`PLACING` 中のログイン／リスポーン隔離（R2-P1-02）**: `RaidBuildGuardListener` に `PlayerJoinEvent`（レイド内参加者を即退避＋自動帰還登録、失敗時は進行中配置を `failGeneration()` で停止）と `PlayerRespawnEvent`（レイド内リスポーン先を安全位置へ強制変更＋自動帰還登録）を追加する。
- **事前ロード子 Future 所有（R2-P2-01）**: `BuildHandle` が `chunkFutures` リストを直接所有しキャンセル時に個別 cancel する（Paper 側で実ロードを中断できない場合でも旧世代コールバックは `generationId` で確実に破棄する）。
- **退避済み Quit 後始末（R2-P2-02）**: 退避済み待機者（`evacuatedFromRaid=true`）がログアウトした場合は `returnLocations` も解放する（通常レイド内 Quit は保持）。

### 4.1.1 待機エントリとコマンド契約

- 待機エントリ: `(UUID uuid, Long requestedSeed, boolean evacuatedFromRaid)`
- `returnLocations` は**実際にレイドへ転送する直前**に `!isInRaid(player)` のときのみ `putIfAbsent` する（未入室待機中に保存しない）。`player.teleport(...)` が `false` を返した場合は新規追加分を巻き戻し、成功メッセージを出さず失敗通知する。
- `/raid leave`: レイド外であっても待機キューに登録されていれば待機解除して通知する（退避済みプレイヤーの場合は元の `returnLocations` も解放する）。
- 別シードへの supersede 時: `requestedSeed == null`（または `evacuatedFromRaid == true`）あるいは `requestedSeed.equals(newSeed)` の待機者のみ引き継ぎ、別シードを明示要求していた待機者は解除して通知する。
- 失敗（`failGeneration`）・Quit・`onDisable` ですべての待機者を解放する。

### 4.2 クリア範囲の契約（P1-03）

- `RaidBuildBounds.initialClearBounds(width, depth, moduleSize, floorY, interiorHeight, worldMinY, worldMaxY)` は P1 の `clearArea()` と完全一致（`x=-4..width*size+4`, `z=-4..depth*size+4`, `y=max(worldMinY, floorY-4)..min(worldMaxY, floorY+height+5)`、両端 inclusive）。
- 初回・2回目以降を問わず常に `clearBounds = moduleBounds.union(initialClearBounds).union(previousBounds)`（`previousBounds == null` なら `moduleBounds.union(initialClearBounds)`）を適用し、P1 の外周・上下マージンを毎回クリア対象に含める（既存 `AIR` はスキップ最適化されるため低コスト）。
- `PLACING` 開始時に `dirtyBounds` を `clearBounds` へ拡張し、成功時は `dirtyBounds = plan.moduleBounds()` へ戻す（次回も必ず `initialClearBounds` が union されるため、縮小時の余剰領域を忘れることも外周マージンを落とすこともない）。途中キャンセル・失敗時は縮小せず次回へ引き継ぐ。

### 4.3 指標と予算の仕様（P1-06 / P2-02 / P2-04）

- 1操作の前進保証があるため、単一ブロック/チェスト操作が予算を超過した場合は 1 tick が `budgetMs` を超えうる。これを隠さず `maxTickMs` と `overBudgetTicks` の両方を出力する。
- `batchMs` はバッチ各tickのメインスレッド処理時間の累計（ms）、`totalMs` はリクエスト受付〜完了までの総経過時間（ms）、`worldPrepareMs` は初回ワールド準備時間（ms）。
- サーバー完了ログ（1行）:

    Raid P2 built gen=<id> seed=<seed> modules=<n> workers=<w> worldPrepareMs=<ms> layoutMs=<ms> synthMs=<ms> batchMs=<ms> totalMs=<ms> ticks=<t> maxTickMs=<0.00> avgTickMs=<0.00> budgetMs=<0.00> overBudgetTicks=<o> edits=<e> changed=<c> skipped=<s> chests=<ch>

- `/raid status`:
  - 既存キーをすべて維持し、`state=... buildingSeed=<seed|none> ... ticks=... synthMs=... batchMs=... maxTickMs=... budgetMs=... overBudgetTicks=... workers=...` を含める（`seed/modules/chests/ticks/...` は最後の成功世代、`buildingSeed` は進行中ターゲットシード）。
- `/raid metrics`:
  - `SYNTHESIZING` / `PLACING` 中は `metrics=building gen=<id> seed=<buildingSeed>`、未生成は `metrics=none`、完了後は直近の `RaidBuildMetrics.toLogLine()`。
- `/raid test <不正seed>` / `/raid rebuild <不正seed>`: `§eseedは数字で指定` を返して即終了（ランダム生成や合流をしない）。

---

## 5. 設定キー（`config.yml`）

    raid:
      generation:
        worker-threads: 0          # 0 = 自動 (1..4, CPUコア数-1でクランプ)
        batch-budget-ms: 3.0       # 既定 3.0ms/tick (0.5..20.0)
        max-blocks-per-tick: 4096  # 1tickの最大操作数上限 (64..65536)

---

## 6. 受け入れ条件

1. Kimi パトロールの再レビューで **P0/P1 が 0 件**。
2. `:fugu-raid:test` 全 PASS（決定論・マルチスレッド一致・1ワーカー非デッドロック・P1基準初期クリア・予算分割・前進保証・overBudgetTicks・チェスト失敗例外・世代キャンセル/supersede/leave/Quit・不正seed・レイアウト不変性）＋結果をファイル保存。
3. 検証サーバー `C:\Users\12100f\Desktop\26.2` へ `FuguRaid.jar` を反映し、`raidmap-p2-batch` が **2回連続 PASS**（外周残骸クリア・在場中再生成退避・同シード再生成でのチェスト初期化・不正seed拒否・別シード再生成を含む）。
4. スクリーンショットが生成され、`docs/audits/B-130-P2-VERIFICATION.md` に手順・日時・パス・実測指標が対応づけられている。
5. 本番・playit・秘密ファイル・プレイヤーDB が一切未変更であること。

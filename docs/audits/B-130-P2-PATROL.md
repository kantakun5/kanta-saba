# B-130 P2 常時パトロール — 設計・現行コード監査

実施日: 2026-11-29  
対象: `docs/batches/B-130-P2-DESIGN.md`、`fugu-raid/src/main/**`、`fugu-raid/src/test/**`  
範囲: 読み取り専用レビュー。本番・秘密・デザイン領域・プレイヤーデータには未接触。

## 0. 結論と確認時点

**P0: 0件 / P1: 7件 / P2: 4件。現時点では P2 の受け入れ条件を満たさない。**

レビュー中にP2本体差分が追加されたため、最終確認時点の `RaidWorldService`、合成・バッチ・Paper applier・設定・コマンド・全テストを再読した。非同期合成とバッチ配置、純粋部品の単体テストは追加済みである。以下は設計だけでなく、**現行P2コードの具体的な箇所を対象とする**。なお、並行作業中の差分を確認しているため、この後に追加された変更には再レビューが必要である。

## 1. P0

該当なし。今回確認した設計・コード範囲では、直ちに本番データ消失や権限昇格へつながるP0は検出しなかった。

## 2. P1（クローズ前に修正が必要）

### P1-01 — 合成失敗は処理されたが、配置・事前準備の失敗は `PLACING` と待機者を残す

**箇所**

- `RaidWorldService.java:114-168`: `ensureWorld()`・設定取得・Future生成は例外確定処理の外側。合成失敗は `:355-372` で処理される。
- 同 `:375-411`: `PLACING` への遷移と `runTaskTimer` 登録、`batcher.stepTick()` に例外捕捉がない。
- 同 `:414-487`: 完了・全員転送処理にも例外捕捉がない。
- `PaperRaidBlockApplier.java:33-40`: `Chest` への変換失敗は `false` を返すだけ。
- `RaidBlockBatcher.java:98-102`: `applyChest=false` でもindexを進めて完了扱いにする。

**影響**

`World#getBlockAt`、`setType`、チェスト初期化がバッチ中に例外を出すと、Paperの反復タスクが例外で停止し、`PLACING`・`pendingTeleports`・部分的なワールドだけが残る。以後の `/raid test` は `RaidWorldService.java:193-200` で失われた生成へ合流し続ける。また `ensureWorld()` が失敗した場合は、直前に `:114` で旧バッチだけを止め、状態・待機者を残したままコマンド例外になる。チェスト初期化失敗を黙って完了扱いにすると、`mapLines()` は計画した全チェストを報告するのに実体は不足する。

**修正案**

1. 事前準備を含めた `rebuildAsync` 全体、`onSynthesisFinished` のスケジューラ登録、バッチ各tick、完了確定に共通の失敗確定処理を付ける。
2. 失敗時は自分の `BukkitTask` を止め、generationId確認後に `state=FAILED` / `built=false` とする。部分配置を忘れないよう `dirtyBounds` は縮小せず保持する。
3. 待機者と再生成実行者へ失敗を通知して待機キューを解放し、次の `rebuild` を受け付けられるようにする。`onDisable` 後は新たな `runTask` を投げない。
4. `applyChest` は「変更なし」と「失敗」を区別する。RaidではChest取得失敗を例外としてFAILEDにし、完了時に `chestsPlaced == plan.chests().size()` を確認する。
5. `synthesize` 例外だけでなく、`ensureWorld`／`applyBlock`／`applyChest`／完了処理の例外と無効化中の例外完了をテストする。

### P1-02 — 配置中もレイド内プレイヤーが旧ワールドに残り、部分生成・戦利品を操作できる

**箇所**

- `docs/batches/B-130-P2-DESIGN.md:47-58`: ブロックとチェストを複数 tick で置き換える。
- 同 `:58`、`:105`: 既存レイド内プレイヤーの転送は完了時だけ。
- 現行 `RaidWorldService.java:375-411`: 部分配置中の退避・操作ガードがない。
- 同 `:451-474`: 在場者を入口へ転送するのは全配置完了後だけ。

**影響**

Phase 1 で床・壁が `AIR` になる間、在場者は落下・虚空死・壁埋まり・マップ外移動を起こしうる。Phase 2 が複数 tick に分かれた場合は、先にできたチェストを `READY` 前に開いてルートを取れる。プレイヤーのBlock設置・破壊とも競合し、同じシードで再生成しても最終状態が定まらない。チェストインベントリを開いたまま再生成する経路も、`clear` とルート再設定の期待を崩す。

**修正案**

- 最初の Phase 1 適用前に、既存レイド内プレイヤーを安全な待機位置（例: `returnLocations` を保持したまま通常ワールドの安全位置）へ退避し、完了時に新入口へ移す。
- レイドチェストを開いている viewer は先に `closeInventory()` する。
- `SYNTHESIZING` 中の旧マップ利用を許すかは決めてよいが、`PLACING` 中はレイドの BlockPlace / BlockBreak / InventoryOpen 等を状態で拒否し、外部からの直接移動もゲートする。
- 失敗時にも待機者を安全位置へ戻す。元座標は引き続き `putIfAbsent` の元値を上書きしない。
- 在場者がいる再生成、チェストを開いた再生成、失敗時退避をライブ検証へ追加する。

### P1-03 — 初回／リロード後のクリアが P1 と等価でなく、旧ブロックが残る

**箇所**

- `RaidModuleSynthesizer.java:252-256`: `previousBounds == null` なら `clearBounds=moduleBounds` になる。
- 同 `:267-288`: モジュール外の `AIR` は `clearBounds != moduleBounds` のときだけ追加される。
- `docs/batches/B-130-P2-DESIGN.md:93` も同じ条件。
- P1の `clearArea()` は `x=-4..width+4`、`z=-4..depth+4`、`y=floor-4..floor+height+5`（ワールド高さでクランプ）を毎回クリアしていたが、P2コードにはこの基準領域がない。

**影響**

初回ビルド、プラグインリロード、`onDisable` でメモリ上の `dirtyBounds` を失った後は `previousBounds == null` となる。このとき `moduleBounds` の体積を全部上書きしても、P1 が消していた外周マージンや上下の旧ブロックは残る。成功時も `dirtyBounds=plan.moduleBounds()`（`RaidWorldService.java:436`）なので、一度P2になった後もこの基準外は永続的にクリア対象から外れる。`autoSave=false` はアンロード済みの既存ワールドや手動保存まで消去する保証ではなく、特に「P1ワールドをP2で初回再生成」した場合に不整合になる。

**修正案**

1. P1の `clearArea()` と同じ範囲を返す `initialClearBounds()` を純粋関数として追加する。
2. `previousBounds == null` の初回は `moduleBounds.union(initialClearBounds())` を必ず `clearBounds` にし、モジュール外を `AIR` として計画へ入れる。
3. 以降は `dirtyBounds` を使って union し、失敗・キャンセル・リロードのどれでも初回相当以上のクリアが保証されるようにする。
4. P1 の配置済みワールドを使い、外周4ブロック・床下・天井上に目印を置いてからP2初回再生成し、残存ゼロを確認する。

### P1-04 — 世代キャンセルの所有関係が未定義で、`allOf` だけでは子タスクを止められない

**箇所**

- `RaidWorldService.java:133-168`: 合成ルートFutureをフィールドに保持していない。
- 同 `:507-516`: 再生成時の `cancelActiveBatch()` は配置バッチだけを止める。
- `RaidModuleSynthesizer.java:47-64`: セルFutureは合成メソッド内のローカル変数で、外部からキャンセルできない。
- `docs/batches/B-130-P2-DESIGN.md:97-99`、`:106`: 「旧タスクはキャンセル」との要求が実装へ反映されていない。

**影響**

`CompletableFuture.allOf(...).cancel(...)` は一般に、個別の `supplyAsync` セル Future へキャンセルを伝播しない。現行は固定のdaemonワーカーなので再生成ごとのスレッド生成自体は避けられているが、旧世代のセル合成・完了マージ・AIRクリア統合が裏で走り続け、連続再生成時にCPUとメモリを占有する。旧コールバックの世代チェックでは、メインへの反映は防げてもこの計算自体は止まらない。

**修正案**

- `BuildHandle` 等で `{generationId, layoutFuture, cellFutures, rootFuture, batchTask}` を一括所有し、世代交代・失敗・無効化ですべてをキャンセルする。
- Executor はプラグイン1個の固定所有にし、**すべての `supplyAsync` にその Executor を明示する**（`commonPool` を暗黙利用しない）。再生成ごとに新規作成しない。
- `shutdownNow()` だけに依存せず、セル内でもキャンセル／割り込みを安全な境界で確認する。ただし、どの経路でもメインへ復帰する直前とバッチ各 tick で `generationId` を再判定する。
- ワーカーから `Bukkit.getScheduler()`・`World`・`RaidConfig#getConfig()` を呼ばない。設定値は開始時にメインでプリミティブ／不変レコードへスナップショットする。
- 連続 A→B→C 再生成後に、旧世代のedit適用・状態上書きが0件で、ワーカー数が増え続けないことを検証する。

### P1-05 — 待機テレポートのキャンセル・別シード世代交代の契約が不足している

**箇所**

- `RaidWorldService.java:37`: `pendingTeleports` はseed情報を持たないUUIDのSet。
- 同 `:193-206`: 別シードで再生成しても従来の待機者を選別しない。
- 同 `:209-221`: `/raid leave` はレイド外なら即returnし、待機キューを取り消さない。
- 同 `:223-227`、`:490-505`: Quit／失敗時の未入室returnLocation後始末とteleport戻り値の確認がない。
- `docs/batches/B-130-P2-DESIGN.md:100-106`: 設計にもこれらの契約がない。

**影響**

- 生成待ちのプレイヤーが `/raid leave` しても、完了時に自動転送される可能性がある。
- Aシード待機中に別シードBへ再生成した場合、Aの待機者をBへ連れて行くのか、解除するのか未定義である。
- `rebuild` と `test seed` が世代を代えた際に、待機者だけが古い期待シードを保持して取り残される／意図しないシードへ移る。
- `Player.teleport` 失敗時にキューから外すか再試行するかもなく、成功通知との不一致を起こしうる。

**修正案**

- 待機レコードに `UUID` と要求シード（nullは「アクティブ世代でよい」）を持たせ、`/raid leave` は待機中でもキャンセルできるようにする。
- 別シードへの supersede では、nullまたは新シードと一致する待機者だけを引き継ぎ、それ以外は解除して明示通知する（この扱いを設計に固定する）。
- 失敗・Quit・無効化・leaveでの除去と、実際にレイドへ入っていない待機者の `returnLocations` 後始末を一箇所にまとめる。
- テレポート成功時だけ成功メッセージを出し、失敗時は無限リトライせず解除・通知する。
- `leave`、Quit、A→B supersede、teleport失敗の単体／ライブテストを追加する。

### P1-06 — 3ms予算だけではメインスレッド占有の上限にならず、チャンク同期ロードが残る

**箇所**

- `RaidBlockBatcher.java:59-65`、`:87-93`: 時計確認は16操作ごと／チャンク境界で、最低1操作は必ず実行する。
- `PaperRaidBlockApplier.java:20-26`、`:30-39`: `getBlockAt` を直接使い、事前の全チャンクロード保証がない。
- `RaidWorldService.java:73-100`、`:116`: 初回の `World` 準備は予算外のメイン処理。
- `docs/batches/B-130-P2-DESIGN.md:47-53` も同じ方針。

**影響**

`World#getBlockAt` は未ロードチャンクの同期ロード／生成を起こしうるため、1操作だけで3msを大きく超えうる。16操作ごとの確認でも、高コストな `setType` が連続すれば超過分は抑止できない。「最低1操作」はライブロック防止には有効だが、厳密な最大3ms保証ではない。初回の `WorldCreator#createWorld()` も別のスパイクとして残る。

**修正案**

1. Phase 1 前に `clearBounds` 全チャンクを Paper の非同期チャンク取得で事前ロードし、全ロード完了をメインで確認してからバッチを開始する。メインで Future を `join/get` しない。
2. `getType`・`setType`・チェスト処理を含めた実時間を測り、予算確認は少なくとも各ブロック操作後へ細かくする。ただし1操作の超過は防げないことを仕様・指標に明記する。
3. 初回ワールド作成時間を `batchMs` に紛れ込ませず、`worldPrepareMs` 等として別に観測するか、スパイクの既知例外として明記する。
4. `maxTickMs` に加えて予算超過tick数も残すと、平均値だけで隠れない。高コストfake applierで「予算0.5ms・1操作10ms」でも最終的に完了するが超過指標が出ることをテストする。

### P1-07 — 純粋部品テストはあるが、世代・失敗・サービス統合・実チェストの必須テストがない

**箇所**

- `RaidModuleSynthesizerTest.java`: 決定論、単一ワーカーの非デッドロック、座標一意性、形状、previousBoundsの順序付きクリアをカバー。
- `RaidBlockBatcherTest.java`: 予算分割、前進、上限、ブロック→チェスト順、集計、batcher.cancelをカバー。
- `RaidBuildMetricsTest.java`: 指標・ロケール・boundsをカバー。
- 一方、`RaidWorldService` / `RaidCommand` / `PaperRaidBlockApplier` / `FuguRaidPlugin` を対象とするテストはなく、`docs/batches/B-130-P2-DESIGN.md:154-159` の途中キャンセル・実機証拠をまだ担保できない。

**不足テスト（最低限）**

- 現行の形状テストは `FLOOR_Y=64`, `HEIGHT=5`, 1seedである。P1既定の `floorY=63`, `interiorHeight=4`, `seed=12345` を含む複数seedでも確認し、レイアウト種別による分岐を取りこぼさないようにする。
- 初回 `previousBounds=null` でP1基準の外周・上下まで消えること（現行はP1-03で失敗する）、大小bounds変更、途中キャンセル後のdirty領域クリア。
- A世代の合成中／配置中キャンセル、B世代成功、Aの遅延コールバックによるedit・layout・metrics上書きゼロ。`cancelActiveBatch()` だけでなく旧セルFutureが計算を止めること。
- `ensureWorld`・合成・`applyBlock`・`applyChest`・完了処理の失敗で必ずFAILEDになること、applyChest=falseが成功完了にならないこと、待機キュー解放、onDisable。
- Quit・leave・別シードsupersede・teleport失敗時のpending/returnLocation処理、在場者退避とPLACING中の操作拒否。
- `PaperRaidBlockApplier` で「旧中身クリア → `SIMPLE_DUNGEON` → lootSeed」→ `update(true,false)` の順を確認し、同シード再生成で開封済みチェストが初期化され、別シードでlootSeedが変わることは実Paperライブでも確認する。
- `/raid status` の既存キー後方互換、生成中seedの扱い、`metrics=none`、完了1行ログ、設定clamp。タイム予算は高コストapplierで1操作超過を含めて確認する。

## 3. P2（設計の明確化・低危険度の不具合）

### P2-01 — 「不変データ」の防御的コピーが公開契約だけでは保証されない

**箇所**

- `RaidBuildPlan.java:16-22`: こちらは既に `List.copyOf` されており、問題は解消済み。
- 現行 `RaidLayout.java:18-22`: 外側の `connections` しか `Map.copyOf` しておらず、任意の呼び出し元が可変Setを渡すと値は可変のまま。
- 現行 `RaidLayoutGenerator.java:81-84` は値を `Set.copyOf` しているため、**現在の生成経路では問題ない**。

**修正案**

`RaidBuildPlan` の防御的コピーは維持する。`RaidLayout` も公開constructorの契約を守るなら各connections値を `Set.copyOf` して deep-copy する。ワーカーへ渡す後はリストを並列に追記せず、現行 `RaidModuleSynthesizer.java:261-265` のようにセルごとの結果を確定後にセルindex順でマージする形を維持する。

### P2-02 — 生成中の `/raid status` が旧layout/seedを表示し、生成対象が分からない

**箇所**

- `RaidWorldService.java:119-120`: 生成中のseedは `buildingSeed` に入る。
- 同 `:255-288`: statusはstateに関係なく `built`・旧 `layout`・旧 `lootLocations`・旧 `lastMetrics` を表示する。
- 同 `:291-294`: `/raid metrics` は最後の成功世代の値を返す。

**影響**

初回生成中は指定したseedがあっても `seed=?`、再生成中は旧seedが表示される。再生成中の `built=true`、`modules`・`chests`・指標もすべて旧世代のものなので、待機者へ示したseedとstatusの食い違い、ライブシナリオの誤判定を招く。`metrics=none` ではない生成中の `/raid metrics` が旧世代か現世代かも読み取れない。

**修正案**

`SYNTHESIZING/PLACING` は `buildingSeed` を `buildingSeed=...` として別項目で表示し、`seed/modules/chests/ticks/...` は「最後の成功世代」と明記する。`lastMetrics` が旧値である名前・契約に揃え、生成中はworking metricsを出すか `metrics=building gen=<id> seed=<seed>` を返す。`Locale.ROOT` による小数固定と、batcherの `batchMs=アクティブtick合計`、`totalMs=総wall時間` は現行コードで適切なので維持する。

### P2-03 — 現在の不正seed処理はnullへ潰れ、P2では待機／ランダム再生成と区別できない

**箇所**

- `fugu-raid/src/main/java/dev/fugu/raid/RaidCommand.java:54-63`: 数値変換失敗時にエラーを出した後 `null` を返す。
- 同 `:32`、`:46` と `RaidWorldService.java:107-110`、`:176-206`: nullはランダムseed再生成／アクティブ生成への合流を意味する。

**影響**

例えば `/raid test abc` はエラーを表示した後もランダム生成・待機合流を継続する。P2の `seed==null` は特別な合流条件になるため、この既存の曖昧さを持ち込むと通知と実動作がさらにずれる。

**修正案**

seed解析を「未指定 / 正常値 / 不正」の三態にし、不正時はコマンドを即終了して再生成・待機登録を行わない。`/raid rebuild` も同じ解析を使う。

### P2-04 — 設計のP1クリア量の概算が実コードと合っていない

**箇所**

- `docs/batches/B-130-P2-DESIGN.md:28`: 約44,000ブロックと記載。
- P1差分前の `clearArea()`: 既定3×4、size16、floor63、height4の両端 inclusive ループ。

**確認**

通常の高さ範囲では `x=-4..52` が57、`z=-4..68` が73、`y=59..72` が14で、P1は **58,254回の `setType(AIR)`** を行っていた。P1は既にAIRでもスキップせず、P2の `PaperRaidBlockApplier.java:22-24` は同一Materialをスキップするため、この点は改善されている。

**修正案**

性能比較の基準を58,254操作（または実測changed/skipped）へ直し、P2では「予定edit数」だけでなく `changed` と `skipped` を分けて比較する。P1互換テストも端点を含む範囲で作り、off-by-oneを防ぐ。

## 4. 問題ない点・維持すべき点

- `CompletableFuture.allOf` / `thenApply` で結合し、プール内で未完了Futureを `get()` 待ちしない方針は、1ワーカーでも自己デッドロックしにくい。`RaidModuleSynthesizer.java:261-263` の `join()` は `allOf` 完了後の値回収なのでブロックしない。テスト用同期 `synthesize()` をメイン処理から呼ばないこと。
- メインへの復帰後にgenerationIdを確認し、配置tickでも確認する二重ガード、部分配置を `dirtyBounds` で引き継ぐ方針は妥当。本監査の初回クリアとキャンセル所有権を補えば機能する。
- チェストをブロックeditと分離し、Phase 1の該当座標をAIR、Phase 2でチェスト・ルート設定とする順序は、Materialスキップ最適化と両立する。`Chest` / `LootTables` / `update` をメインだけで扱う設計もPaperのスレッド制約に合う。
- `RaidModuleSynthesizer.java:235-239` のlootSeed式はP1と一致する。セルindex順マージを守れば、ワーカー数に依存しないチェストseedを維持できる。
- 現行 `RaidLayoutGenerator` は `Random` を呼び出しごとにローカル生成しており、staticな可変乱数・ワールド参照を共有していない。レイアウト生成自体はワーカーへ移しやすい。
- 合成Futureの例外は `RaidWorldService.java:355-372` でFAILED・待機者通知へつながっている。固定・名前付き・daemonのワーカープール、各 `supplyAsync` への明示的なExecutor指定も適切。不足はP1-01の配置失敗処理とP1-04の旧世代キャンセルである。
- 非レイド位置の `putIfAbsent` 保存、待機中Quit除去、無効化時のバッチ停止・`shutdownNow`・キュー消去を設けた点は適切。ただしP1-05のleave／失敗／supersedeを追加する必要がある。
- ワーカーでは `World` / `Block` / `Chest` / Bukkit scheduler を触らず、Material指定の純データを作る境界は維持すべきである。`Material` の参照・等価比較だけに留め、BlockDataやLootTable解決をワーカーへ持ち込まないこと。

## 5. 推奨する実装・再レビュー順

1. **例外確定、世代Handle、待機キュー、在場者退避、初回clearBounds** を設計に追記する（P1-01〜05）。
2. Paper 26.2で全World操作をメインに固定し、対象チャンク事前ロードと実測指標を実装する（P1-06）。
3. 純粋クラスとfake applierで決定論・キャンセル・予算・失敗を先にテストし、その後に実PaperでP1互換・チェスト・在場者を検証する（P1-07）。
4. 上記P0/P1を解消した最新差分で再パトロール後、`:fugu-raid:test` とライブ2回連続PASSへ進む。

今回は監査ファイルのみを作成し、ソースコード・設定は変更せず、テストも実行していない。

---

## Round 2 再監査（2026-11-29）

### 0. 判定

**P0: 0件 / P1: 2件 / P2: 4件。フェーズ2には進まない。**

設計メモv2、全main、全test、`raidmap-p2-batch.mjs` を再読した。55件の単体テスト追加、初回クリア、子合成Futureのキャンセル、共通失敗処理、予算計測、seed三態、待機キュー、不変性など多くの初回指摘は反映されている。しかし、**PLACING中のプレイヤー隔離がPaperの正常な失敗・参加経路に対して完全ではないP1が2件残っている**。利用者指示のゲートに従い、Gradle・検証サーバー・ライブ実行・jar配置は行わなかった。

### 1. P0

該当なし。

### 2. P1（解消必須）

#### R2-P1-01 — 一時退避のteleport失敗を無視して配置を開始する

**箇所**

- `RaidWorldService.java:673-691`: `teleportPlayer(player, safe)` の戻り値を確認せず、直後に `evacuatedFromRaid=true` として待機登録する。
- 同 `:483-499`: `evacuateInRaidPlayers()` が戻ると無条件に `state=PLACING` へ進み、バッチを開始する。
- 同 `:727-738`: `player.teleport(target)` は`false`になりうるAPI結果を返しているが、この呼び出し側で破棄されている。

**影響**

他プラグインが `PlayerTeleportEvent` をキャンセルした場合など、Paperが正常に`false`を返す経路でも、プレイヤーは旧レイド内に残ったまま床・壁のAIR化が始まる。「退避済み」として扱われるため、完了までこのプレイヤーの救出も行われない。初回P1-02の落下・虚空死・ブロック競合が、teleport失敗時にそのまま再発する。

**修正案**

- 退避対象を先に列挙し、1人でも退避teleportが失敗したら配置を開始せず `failGeneration` へ進む。
- 失敗時に既に退避できたプレイヤーと失敗したプレイヤーを明確に扱い、`evacuatedFromRaid=true` は**teleport成功後だけ**登録する。
- その間に外部から新たに入ったプレイヤーがいないか、PLACING直前にもう一度確認する。
- teleport=falseを返すfake／テスト用Listenerを用意し、バッチが0操作でFAILED、待機者へ失敗通知、旧世代が進まないことを確認する。

#### R2-P1-02 — PLACING中のログイン・リスポーンによるレイド侵入を防げない

**箇所**

- `RaidBuildGuardListener.java:26-92`: ガード対象はBlockBreak / BlockPlace / Interact / InventoryOpen / PlayerTeleportだけ。
- `RaidWorldService.java:483-488`: 一時退避はPLACING開始時のオンラインプレイヤーへ一度だけ実行される。
- `RaidWorldService.java:608-615`: `isInRaid` のプレイヤーをもう一度入口へ移すのは全配置完了後である。

**影響**

レイド内座標でログアウトしたプレイヤーがPLACING中に参加すると、`PlayerJoinEvent` にはガードがなく部分生成ワールドへ直接現れる。同様にレイド内ベッド／リスポーン地点を持つプレイヤーは `PlayerRespawnEvent` で入りうる。これらは `PlayerTeleportEvent` の代替ではないため、現状の外部テレポート拒否だけでは差し込めない。途中参加者も部分落下・チェストアクセス・ブロック競合の対象になる。

**修正案**

- `PlayerJoinEvent` と `PlayerRespawnEvent` をガードへ追加し、PLACING中は一時退避と自動帰還登録、またはレイド外への強制リスポーンを行う。
- バッチ開始直前・完了直前の `isInRaid` 確認を二重化し、イベント優先度 `LOWEST` など他プラグインより早い検知も検討する。
- PLACING中に「レイド保存位置でjoin」「レイド指定respawn」するライブ／サービステストを追加し、完了までレイド内に残らず、最後に新入口へ帰還することを確認する。

### 3. P2

#### R2-P2-01 — チャンク事前ロードも `allOf` のキャンセルだけでは子Futureを止められない

**箇所**: `RaidWorldService.java:442-451`、`:808-811`。

`world.getChunkAtAsync(cx, cz)` の個別FutureはローカルListにしかなく、handleは `allOf` だけを保持する。`preload.cancel(true)` を呼んでも、個別のチャンクロード要求へキャンセルは伝播しない。合成Futureは今回正しく子Futureを所有するようになったが、事前ロードには同じ問題が残っている。連続再生成・無効化時に旧世代の不要ロードが継続しうる。

**修正案**: `List<CompletableFuture<?>>` もhandleが所有して全件cancelする。Paperが実際のロードをキャンセルできない場合でも、旧世代コールバックの世代ガードを維持しつつ、この制限を設計へ明記する。

#### R2-P2-02 — 退避済み待機者のQuitで `returnLocations` が解放されない

**箇所**: `RaidWorldService.java:253-258` と `:273-275`。

`/raid leave` は `evacuatedFromRaid` を見て元座標を削除するが、`onPlayerQuit` は `lifecycle.cancelWait(uuid)` の戻り値を捨てている。退避で通常ワールドへ出た後にQuitすると、レイド待機は消えても元座標だけ残り、次回の `putIfAbsent` で現在座標を保存できない。長期運用では不要エントリの滞留と、次回参加時の古い帰還先残存につながる。

**修正案**: `cancelWait` の戻り値が `evacuatedFromRaid=true` ならQuit時も `returnLocations.remove(uuid)` する。通常のレイド内Quitでは従来どおり帰還先を保持し、二つの経路を区別した回帰テストを追加する。

#### R2-P2-03 — ライブの「外周クリア」「チェスト再初期化」検証が実際の対象を外している

**箇所**: `distribution/live-test/scenarios/raidmap-p2-batch.mjs:323-337`。

- markerは入口セルの `cell*16+8, z+6` すなわちモジュール内部で、P1との差分だった `x=-4` や `y=59/72` の外周・上下マージンではない。モジュール全体を上書きすれば消えるため、初回クリアが回帰してもこのシナリオでは検出できない。
- チェスト検証は既存の開封済み／中身入りチェストを再利用せず、`:336-337` でAIRへ消して新規CHESTを置き直している。「新規チェストへルート設定」は確認できるが、「既存中身をclearし、同じ座標へルートを再設定」の動作は確認していない。

**修正案**: `x=-4,y=63,z=8`、内部座標の `y=59` / `y=72` にmarkerを置く。チェストはシード付きルートを一度開いて実体化した上で再生成し、同一座標の中身が所定シードで再初期化されたことを確認する。

#### R2-P2-04 — 55件は純粋部品中心で、今回残ったPaperサービス経路の回帰テストがない

`RaidBuildLifecycleAndCommandTest`、`RaidModuleSynthesizerTest`、`RaidBlockBatcherTest`、`RaidBuildMetricsTest` の追加は有効だが、`RaidWorldService` と `RaidBuildGuardListener` のPaper側状態遷移は未検証である。少なくとも、退避teleport=false、PLACING中join/respawn、preload失敗、failGeneration後の後続join、Quit時returnLocation、二重supersedeをサービス境界で確認する必要がある。今回のP1が55件追加後も残ったことを考えると、この領域をライブだけの自由探索に委ねない方がよい。

### 4. 初回指摘のステータス

| 初回項目 | Round 2 状態 | 確認結果 |
|---|---|---|
| P1-01 例外・FAILED確定 | **解消** | 事前準備・合成・preload・tick・完了例外が `failGeneration` へつながり、applyChest=falseも例外化された。dirtyBounds保持、待機者通知もある。 |
| P1-02 配置中の在場者・操作 | **未解消（R2-P1-01/02）** | 通常の退避・closeInventory・操作ガードは追加されたが、退避失敗とjoin/respawnが抜けている。 |
| P1-03 P1等価クリア | **解消** | `initialClearBounds`、初回union、dirtyBoundsへのclearBounds統合、既定58,254と外周端点の単体テストがある。 |
| P1-04 子合成キャンセル | **概ね解消** | root/全セルFuture所有、割り込み・境界確認、単一ワーカー結合は有効。preload子FutureはP2-01に分離。 |
| P1-05 待機・supersede・leave | **概ね解消** | seed別待機、dropped通知、leave取消、teleport成功時のみ元座標確定。Quit時の退避元座標だけP2-02に残る。 |
| P1-06 メイン予算・preload | **解消** | 全対象チャンク非同期事前ロード、毎操作予算確認、overBudgetTicks、worldPrepareMs、単一操作超過テストがある。 |
| P1-07 テスト不足 | **一部解消** | 55件で純粋部品は厚くなったが、R2-P1を通すPaperサービス境界が未カバー（R2-P2-04）。 |
| P2-01 不変性 | **解消** | `RaidLayout` の各Set deep-copyと防御的コピーテストがある。 |
| P2-02 生成中status/metrics | **解消** | `buildingSeed`、`metrics=building gen=...`、最終世代値の区別がある。 |
| P2-03 不正seed | **解消** | sealedな三態でINVALID時は生成・合流せず終了し、overflow等のテストもある。 |
| P2-04 クリア概算 | **解消** | v2が58,254へ修正され、bounds/editsで確認している。 |

### 5. 問題ない主な追加点

- `thenComposeAsync` / `thenApplyAsync` は専用Executorへ明示的に戻り、単一ワーカーの`get`待ちテストもあり、合成の自己デッドロックは見当たらない。
- 合成キャンセルはlocal flag、外部generation flag、割り込み、全子Futureの4層になり、merge・AIR生成ループにも停止境界がある。
- 初回クリアはワールド高さでクランプされ、モジュールeditと外周AIRの座標重複もない。dirtyBoundsは完了まで縮めない。
- 一時退避した通常ケースでは、レイド内インベントリを閉じてから通常ワールドへ移し、完了後に帰還する流れができている。ただしR2-P1の全経路を満たすまでは安全性を確認済みとしない。
- `SeedParseResult`、`buildingSeed`、`Locale.ROOT`、`overBudgetTicks` と形式テストは設計どおり。
- `RaidBuildLifecycle` のseed別supersedeと evacuatedフラグのsticky mergeは妥当。ただしPaper側のQuit／退避確定とは、R2で指摘した部分を追加で接続する。

**次のゲート**: R2-P1-01 / R2-P1-02を修正し、対応する失敗・参加経路テストを追加した最新差分を再パトロールする。それまでフェーズ2は停止。

---

## Round 3 再監査（2026-11-29）

### 0. 判定

**P0: 0件 / P1: 1件 / P2: 1件。フェーズ2には進まない。**

指定された本体3ファイル、回帰テスト、ライブシナリオ、設計メモを再確認した。R2-P1-01/02、R2-P2-01/02/04は正しく解消されている。一方、P1互換の外周・上下クリアが**初回だけ**になり、READY後の2回目以降の再生成では消えない経路を新たに確認した。R2-P2-03のライブシナリオは座標をAIR確認するだけでmarkerを設置しないため、この回帰を検出できず、通っても要件を証明できない。

### 1. P0

該当なし。

### 2. P1（解消必須）

#### R3-P1-01 — 成功後の再生成でP1の外周・上下マージンをクリアしない

**箇所**

- `RaidWorldService.java:147-148`: 次回合成には前回 `dirtyBounds` を渡す。
- 同 `:619`: 成功時に `dirtyBounds=plan.moduleBounds()` へ縮める。
- `RaidModuleSynthesizer.java:458-469`: `previousBounds != null` では `previousBounds.union(moduleBounds)` だけで、`initialClearBounds` を含めない。
- 同 `:481-505`: `clearBounds == moduleBounds` なら外周AIRを追加しない。

**再現手順**

1. 初回生成する。`previousBounds=null` のため、この回だけはP1の外周・上下がAIRになる。
2. 完了して `dirtyBounds=moduleBounds` になった後、例えば `(-4,63,8)` や内部X/Zの `y=59` / `y=72` にブロックを置く。
3. 同シードでも別シードでも再生成する。`clearBounds=moduleBounds` となり、これらのブロックは編集対象外のまま残る。

P1の `clearArea()` は毎回外周・上下を消していたため、P1互換性の回帰である。設計v2が「初回」「2回目以降dirtyBounds」と分けた仕様自体も、この成功時の縮小と組み合わせると通常の手動汚染を永遠に消せない。初回P1-03の影響を完全には解消できていない。

**修正案**

- 初回・2回目以降を問わず、`clearBounds = moduleBounds.union(initialClearBounds).union(previousBounds)` とし、P1の固定クリア範囲を毎回含める。
- `dirtyBounds` は部分配置を忘れないための拡張には使い、完了時に「P1固定範囲＋moduleBounds」へ戻すか、次回合成で常に固定範囲をunionする。今の `moduleBounds` だけへの縮小は避ける。
- `previousBounds=moduleBounds` で合成した次回planにも外周AIRがある単体テストを追加する。実Paperでは初回完了後に外周・上下へmarkerを置き、2回目で消えることを確認する。

### 3. P2

#### R3-P2-01 — 追加された外周ライブ検証はmarkerを置かず、元のボイドAIRを読むだけ

**箇所**: `distribution/live-test/scenarios/raidmap-p2-batch.mjs:14-20`、`:111-115`、`:300-305`、`:347-370`、`:398`。

`CLEAR_MARGINS` と `assertClearMargins` は追加されたが、いずれのマージン座標にも `setblock` / `item replace` 等でmarkerを設定していない。`setblock` している `marker`（`:350-360`）は前回同様に入口モジュール内部である。初期生成直後も同seed再生成前も、マージンは元からボイドAIRなので、R3-P1-01の実装のままでも全ステップがPASSする。

チェスト側は `:361-404` で既存BlockEntityのLootTable削除→dirt投入→再生成後のlootTable復帰・dirt非存在を確認する形へ修正されており、R2-P2-03のチェスト部分は解消している。未解消は外周・上下の立証側だけである。

**修正案**

初回生成完了後、同seed再生成前に `CLEAR_MARGINS` の各点へ異なるmarkerを置き、`blockIs(marker)` で設置成功を確認してから再生成し、全点AIRを確認する。これによりR3-P1-01をライブで確実に検出できる。

### 4. R2指摘のステータス

| R2項目 | Round 3 状態 | 確認結果 |
|---|---|---|
| R2-P1-01 退避teleport失敗 | **解消** | 成功時のみevacuated登録、退避後の実World残留確認、開始前・各tick前の二重確認、失敗時failGenerationがある。76件中に退避途中失敗のテストもある。 |
| R2-P1-02 PLACING中join/respawn | **解消** | Joinの即退避・失敗停止、Respawn先変更、完了帰還登録を実装。毎tickのフォールバック退避もある。 |
| R2-P2-01 preload子Future | **解消** | handleが `chunkFutures` を保持し、個別cancelとallOf cancelの両方を行う。 |
| R2-P2-02 退避済みQuitの元座標 | **解消** | lifecycleへ元座標を統合し、退避済みQuitだけ削除、通常レイド内Quitは保持するテストがある。 |
| R2-P2-03 外周・チェストのライブ立証 | **一部未解消（R3-P2-01）** | チェストは既存BlockEntityで検証へ改善。外周はmarker設置がないためR3-P1-01を見逃す。 |
| R2-P2-04 Paperサービス回帰テスト | **解消** | 合計76件へ増え、退避失敗・join/respawn・Quit・二重supersede・returnLocation等の純粋状態ロジックが厚くなった。 |

### 5. よい変更点

- 退避はteleport戻り値と実際のWorldの両方を確認し、失敗したプレイヤーを退避済みと誤登録しない。
- PLACING前・各tick前の在場者チェックにより、非標準経路の途中参加者も次のブロック操作前に検出できる。
- Joinの失敗はfailGenerationで配置を止め、Respawnはeventの安全位置へ変更するため、R2の主要な安全欠陥は解消された。
- 元座標と待機状態がlifecycleへ統合され、Quit・leave・failedでの退避済み／非退避の扱いが明確になった。
- チェストは既存BlockEntityを失わずにdirtを入れて再生成するため、「新規チェストを置くだけ」ではない実際のクリア検証になった。

**次のゲート**: R3-P1-01を修正し、R3-P2-01のmarker付きライブ検証を追加した差分を再パトロールする。P1が残るため、Gradle・検証サーバー配置・ライブは実行していない。

---

## Round 4 再監査（2026-11-29）

### 0. 判定

**P0: 0件 / P1: 0件 / P2: 0件。フェーズ2へ進んでよい。**

指定された合成本体、全77件のうち変更された合成テスト、ライブシナリオ、設計メモを再確認した。R3-P1-01とR3-P2-01は実装・テスト・設計の三層で解消されており、これまでの退避・キャンセル・指標実装へ新たな回帰も見当たらない。

### 1. R3指摘の解消確認

| 項目 | 状態 | 確認内容 |
|---|---|---|
| R3-P1-01 2回目以降のP1余剰領域 | **解消** | `RaidModuleSynthesizer.java:460-471` が毎回 `moduleBounds ∪ initialClearBounds` を作り、nullでない `previousBounds` も常にunionする。成功時にdirtyBoundsをmoduleBoundsへ縮めても、次回planへ外周AIRが必ず含まれる。 |
| R3-P2-01 外周markerのライブ立証 | **解消** | `CLEAR_MARGINS` の4座標へgold/iron/emerald/diamondの実ブロックを設置し、設置を `blockIs` で確認してから同seed再生成し、4点をAIR確認している。入口内部の5個目markerも引き続き検証する。 |

### 2. 追加テスト・設計の確認

- `subsequentRebuildWithModulePreviousBoundsStillClearsP1Margins` は、成功後と同じ `previousBounds=moduleBounds` を明示的に渡し、clearBounds、総edit数、外周AIRを確認するため、R3-P1-01を直接回帰検出できる。
- 初回・moduleより内側のprevious・広いprevious・部分的に重なるpreviousも含め、`assertClearPlan` が座標一意性、余剰AIR、先のモジュールedit、chunk順を検査する。
- 単一ワーカーの非デッドロックテストも、初回margin込みの58,254 editを期待値へ更新されており、追加editによる処理順の変更と整合する。
- 設計§4.2も「初回・2回目以降を問わず毎回P1余剰領域をunion」へ同期され、dirtyBoundsを完了時にmoduleBoundsへ戻してもよい理由が正しい。
- ライブ側は既存BlockEntityへのdirt投入・消去確認も維持しており、外周だけでなくチェスト再初期化も実物で検証する。

### 3. ゲート通過後の検証記録

Round 4時点ではソース構成上のP0/P1/P2は0件。以後のGradle全77件、JAR、実機2回連続、証拠JSON・PNGの結果は `B-130-P2-VERIFICATION.md` に記録する。失敗した場合は、ソースを編集せず、その結果を同検証書へ追記して差し戻す。

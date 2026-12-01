# B-130 P3 常時パトロール（設計レビュー）

実施日: 2026-11-29  
対象: `docs/batches/B-130-P3-DESIGN.md`、現行 `fugu-raid/src/main/**`  
参照: `docs/batches/B-130-P2-DESIGN.md`（P2 安全境界の確認）  
結果: **P0 = 0 件 / P1 = 3 件 / P2 = 7 件**

> 現行 `src/main` は P2 の単一階層・単一 `RaidBuildBounds` 実装である。本稿は P3 設計自体の欠陥と、P2 実装を拡張するときに必要な修正条件を示す。ソースコードは編集していない。本番、秘密領域、デザイン領域にも触れていない。

## 1. 総評

3×3 ドアと中央軸を共有する廊下スタブ方式自体は、寸法 8〜25 の各部屋を同一 `cellStride` のスロットへ中央配置する限り、接続方向と内法高さ 4 の範囲では成立する。また、階層別 `clearRegions` によって階間ボイドをスキャンしない方針、スキャン数と実書込数を別予算にする方針も妥当である。

ただし、次の 3 点は実装前に設計を修正する必要がある。

1. 成功時に dirty 領域を `moduleRegions` だけへ縮めると、階層削減時に削除階の外周・上下マージンを忘れる。
2. 入口・出口・ワールドスポーン等のテレポート座標に、階層オフセットと `cellStride` を適用する契約がない。P2 の現行計算を残すと別階へ正しく移動できない。
3. `floorSpanX + 32` だけでは「音・視界・名札・エンティティ・チャンクの完全遮断」を保証できない。合法な幅広レイアウトでは階間ボイドが 32 ブロックまで狭くなる。

---

## 2. P0（致命的）

**該当なし。**

現状は設計段階であり、設計どおりの水平分離だけで本番データやプレイヤーデータを直接破壊する経路は確認していない。

---

## 3. P1（実装前に必須修正）

### P1-01 成功時の dirty 縮小により、削除階の外周・上下が永久に残りうる

**箇所**

- P3 設計 §2.3（53〜57 行）
- 特に 57 行の「成功完了時のみ `dirtyRegions = plan.moduleRegions()`」
- 現行の同型処理: `RaidWorldService.java:526-530, 615-620`
- READY 中の操作を禁止していない現行ガード: `RaidBuildGuardListener.java:29-58`

**問題**

成功時に保存されるのは各階の `moduleRegions` だけで、生成時にクリアした外周 ±4・下 4・上 4 の領域は失われる。`initialClearBounds` 相当は「今回生成する階」へしか付かないため、4 階層から 2 階層へ縮めた次の生成では、旧 3F/4F のモジュール外側マージンを走査しない。

例えば旧 4F が `moduleRegion X=768..842` の場合、成功後の dirty はこの範囲だけになる。2 階層への再生成では `X=764..767` / `843..846`、Z 方向 ±4、床下・天井上の領域は、`previousRegions` にも今回の `floorClearRegions` にも入らない。現行は READY 中の設置・破壊を許すため、旧マージンにプレイヤーが置いたブロックがあると、その残骸が削除階に残る。設計の「旧 3F/4F が完全にクリアされる」と一致しない。

P2 の単一階層では、次回も同じ階の `initialClearBounds` が必ず復活するため目立ちにくかったが、階層削除が入る P3 では回帰となる。

**影響**

- 削除した階の外周・上下に建材やマーカーが残る。
- 「階層縮小時の旧階クリア」の受入が、モジュール内だけを見るテストでは偽陽性になる。
- 連続した縮小・別シード再生成でも自己修復しない。

**修正案**

成功時に `moduleRegions` だけへ縮めない。最低限、次のどちらかを明文化する。

- 簡単で安全な案: 成功後も `mergeUnique(previousRegions, plan.clearRegions())` を履歴として保持し、全領域を immutable なリストとして置換する。
- 領域数を抑える案: `activeModuleRegions` と `retiredClearRegions` を分け、現存階の外側は今回の `floorClearRegions`、削除階は旧 `clearRegions` を保持する。

いずれも、`previousRegions + 今回 clearRegions + 今回 moduleRegions` が次回のクライアントへ渡る完全な dirty 集合になることを不変条件とする。テストでは旧削除階の **外周 X/Z、床下、天井上へ実ブロックを置いてから縮小**し、1 回目と連続 2 回目の縮小双方で AIR になることを確認する。

### P1-02 テレポート／スポーンの座標変換が P2 のままで、階層と可変スロットを扱えない

**箇所**

- P3 設計 §2.1（29〜41 行）、§4.2（108〜118 行）
- 現行 `RaidWorldService.java:330-343`（入口・出口）
- 現行 `RaidWorldService.java:629-633`（ワールドスポーン）
- 現行 `RaidWorldService.java:824-832`（`cellCenter`）
- 現行 `RaidWorldService.java:50, 617-618`（保存しているのは `builtModuleSize` / `builtFloorY` だけ）
- 現行 `RaidConfig.java:27-29`（旧 `module.size`）

**問題**

P3 設計はブロック合成側の原点を定義しているが、`RaidWorldService` のプレイヤー用座標を同じ式へ切り替える契約を書いていない。現行 `cellCenter` は `cell.x() * builtModuleSize` であり、`RaidCell.floor` を持たない。一方 P3 は `cellStride = maxRoomSize`、`floorOriginX = floor * floorSeparationX` である。

旧 `module.size` を `cellStride` と誤用すると、max-size 25 への変更後はスロット全体がずれ、重なる。cellStride だけ直しても floor オフセットを忘れると、2F 以降の出口・マーカー・テレポートが 1F の同じセルへ向く。

**影響**

- 入口への自動転送が部屋中央軸からずれ、AIR／壁／廊下外へ落下する可能性がある。
- 最上階出口の実座標と `/raid map`／テスト使用座標が不一致になる。
- リスポーン先が P3 の入口ではなく空所になる。
- 可変サイズの可視検証用マーカーと実ブロックが一致しなくなる。

**修正案**

純 Java の単一座標変換口を導入し、合成・テレポート・スポーン・マップ出力・ライブテストの期待値を共通化する。

- `slotOrigin(cell) = (floor(cell) * floorSeparationX + x(cell) * cellStride, floorY, z(cell) * cellStride)`
- `cellCenterX/Z = slotOrigin + cellStride / 2 + 0.5`
- プレイヤーの feet Y は `floorY + 2.0`
- 成功 BuildHandle から `builtCellStride` / `builtFloorSeparationX` / `builtFloorY` を保存し、完了後は現在 config ではなくその成功世代の値を使う

入口、出口、world spawn、エレベーター、チェスト、status/map の全てでこの変換を使う。最低 2F／4F、偶数／奇数 `cellStride`、`min=max=8`、25 の固定テストを追加する。

### P1-03 階間最小距離が遮断要件を満たさず、「チャンク完全遮断」も水平分離だけでは実現しない

**箇所**

- P3 設計 §1（12〜14 行）の完全遮断要件
- P3 設計 §2.1（30〜38 行）の `floorSeparationX` 下限 `Math.max(128, floorSpanX + 32)`
- P3 設計 §2.3（56 行）の全階チャンク事前ロード
- 現行レイアウト上限: `RaidConfig.java:31-37`（幅・奥行とも最大 8）

**問題**

既定の 3×4 では階間ボイド 181 ブロックだが、合法な `width=8, max-size=25` では `floorSpanX=200`。自動下限 `floorSpanX+32` を採ると `floorSeparationX=232` となり、実際のモジュール端から次階モジュール端までは **32 ブロックしかない**。名札の一般的な可視距離 64 ブロックすら条件として保証できず、視界・エンティティ・音声の距離もレイアウト設定に依存する。

さらに `world.getChunkAtAsync` は全階の領域をロードするので、水平分離は Bukkit 上のチャンク単位の読み込み・配信・アクセスを隔離しない。ワールドボーダーも可視性やエンティティ更新を遮断する機構ではない。

**影響**

- 設定変更したレイアウトだけ、隣接階の部屋・名札・エンティティが認識できる。
- 「水平 X+256 分離」の座標確認が PASS でも完全遮断要件を満たさない。
- 将来の戦闘・モブ・音響処理追加時に別階へ作用する可能性がある。

**修正案**

「空間的に分離する」ことと「Bukkit チャンク／任意プラグイン処理を完全に隔離する」ことを分けて要件化する。

1. server view distance を `V` ブロック（通常は `Bukkit.getViewDistance() * 16`）として、`floorSeparationX >= floorSpanX + V + safetyMargin` を検証する。名札・エンティティ・独自音の個別最大距離がこれより大きいなら、その最大値も下限へ含める。
2. 設定値が下限を下回る場合は fail-fast するか、実効値へ引き上げてログへ出力する。既定の通常設定では X+256 を維持できる。
3. 「チャンク完全遮断」がロード／配信の隔離を意味するなら、別方式（ワールド分離や明示的なチャンク配信管理）が必要。P3 で実装しないなら、この文言を保証対象から外し、独自音・名札・エンティティの機能が増えた時に別途距離フィルタを必須とする。
4. 最低でも `width=8`、自動下限、`server view-distance > 11` の条件をテストする。

---

## 4. P2（設計明確化・回帰防止が必要）

### P2-01 プラグイン再起動で dirty 履歴が消え、旧階を追跡できない

**箇所**

- P3 設計 §2.3（55〜57 行）
- 現行 `RaidWorldService.java:49, 147, 438-452`
- 現行 `ensureWorld()` の既存ワールド早期 return: `RaidWorldService.java:76-80`

**問題／影響**

`dirtyRegions` はメモリ上の履歴だけである。既存の `fugu_raid` に旧 3F/4F の生成物が残った状態でプラグイン／サーバーを再起動し、`floors=2` で初回生成すると、`previousRegions == null` なので旧階を知る方法がない。P1-01 を成功時履歴へ直しても、この初回ケースは残る。

**修正案**

再起動後の完全クリアも対象か明確にする。対象なら、最後に成功した `cellStride / floorSeparationX / floors / clearRegions` を秘密を含まないプラグイン metadata として保存し、初回生成前に読む。保存しない割り切りなら「再起動を跨ぐ旧階消去は非対象」と受入条件へ明記し、既知制限にする。

### P2-02 複数領域リストと世代キャンセルのスナップショット規約が不足している

**箇所**

- P3 設計 §2.3（51〜57 行）
- 現行 `RaidBuildPlan.java:16-21`（`edits` / `chests` のみ `List.copyOf`）
- 現行 `RaidWorldService.java:147-181, 526-530`（previous 取得・非同期計画・PLACING で dirty 更新）

**問題／影響**

previous を別世代の build へ渡しながら、メイン側で PLACING 中の dirty 拡張も行う。`ArrayList` を共有して `addAll` する実装にすると、旧 generation の合成中に新しい領域が見えたり、例外／部分生成、`ConcurrentModificationException` が起きうる。`edits` だけ immutable にしても領域リストが危険なままとなる。

**修正案**

`dirtyRegions` への参照取得、`previousRegions` 引数、`RaidBuildPlan` の `clearRegions` / `moduleRegions` 保存を全て defensive snapshot にし、更新は常に immutable リストのアトミック置換にする。region union／重複排除は純 Java worker で行う。チャンク key の重複も除き、`Handle.cancel()` は P2 と同様に全 chunk future と batcher を所有させる。

### P2-03 エレベーターの安全転送を P2 の共通機構へ接続する必要がある

**箇所**

- P3 設計 §4.2（108〜118 行）
- 現行 `RaidElevatorService.java:71-109`（直接 `player.teleport`）
- 現行 `RaidWorldService.java:783-811`（return 保存・internal allow・fall distance を持つ転送）
- 現行 `RaidBuildGuardListener.java:82-95`（PLACING 中の内部転送許可）

**問題／影響**

設計の「安全なテレポート」が曖昧で、現行エレベーターは P2 の `teleportPlayer` とは別経路である。graph 登録を READY 確定前に行ったり、PLACING 拒否だけを頼りに direct teleport すると、将来のガード変更で外部転送と誤判定される可能性がある。また `FloorTarget` がセンサー座標か feet 座標か未指定で、Y を二重加算／未加算しやすい。

**修正案**

- メインスレッド側の一連の確定順を「全員退避成功・ゼロ確認 → `elevator.clear()` → PLACING → 配置 → link 全登録 → READY → auto transfer」と固定する。
- 内部転送には共通ラッパーを使い、PLACING 中の拒否と `internalTeleportAllow`、return 保存規則、fall distance 0 を一元化する。
- `FloorTarget` は detector の BlockKey と明記し、feet への変換は常に `Y+1.0` の一箇所だけで行う。転送直前に detector、feet／頭の通行可能領域を確認し、失敗なら別階へ移さない。
- 1F 下・最上階上、2F↔3F、PLACING、supersede、失敗時 graph 空、teleport=false、連続 jump／sneak cooldown をテストする。

### P2-04 スキャン／書込分離の停止条件とメトリクス定義をコードレベルで固定する

**箇所**

- P3 設計 §5（122〜128 行）
- 現行 `RaidBlockBatcher.java:44-99`
- 現行 `PaperRaidBlockApplier.java:20-27`

**問題／影響**

現行の `opsThisTick` はスキャンと書込の合一カウンタであり、単純な上限変更だけだと「未変更 AIR を 4096 回読む」「変更ブロックへ 4096 回書く」「chest を書く」のどれに上限が掛かるか不明確になる。書込 cap に達した後も unchanged の先読みを続けるかなども未定義で、実装者ごとに tick 進捗が変わる。また「1〜3 秒」は環境依存の見積もりであり保証ではない。

**修正案**

- `scansThisTick` は全 block edit ごと +1、`writesThisTick` は `applyBlock == true` のときだけ +1、`applyChest` ごと +1 とする。
- 次の操作に進めるのは `scansThisTick < maxScansPerTick && writesThisTick < maxBlocksPerTick` の場合のみ。ただし tick 開始時に操作ゼロなら、P2 の最低 1 操作前進を維持する。
- 時間予算はブロック／チェストの各操作前に独自判定し、1 操作だけ予算超過を許す既存契約と `overBudgetTicks` を維持する。
- `blocksSkipped` は unchanged block edits、`blocksChanged + blocksSkipped` は完了時に `plan.edits().size()` と一致するものと定義する。
- all-unchanged、all-changed、書込 cap と scan cap が同 tick で競合、chest だけが残る、0 時間予算相当の合成時計でテストする。1〜3 秒は性能目標と明記し、正しさの受入にしない。

### P2-05 設定正規化と旧キーの役割、部屋レンジの文書不整合がある

**箇所**

- P3 設計 §1（14 行）: 昇降室 10〜15
- P3 設計 §3.1（65〜72 行）: `ELEVATOR` 10〜14
- P3 設計 §6.1（134〜155 行）
- 現行 `RaidConfig.java:27-48`

**問題／影響**

昇降室の上限が 14 と 15 で不一致である。また `min-size > max-size`、負数、max-size 25 超、min-size 8 未満を同時に指定した場合の正規化順がなく、`cellStride=maxRoomSize` が妥当か判断できない。旧 `module.size` が残ると、cellStride／単一サイズ fallback のどちらなのかも不明である。内法 4 確定にもかかわらず現行 getter は 4〜12 を許し、`top-floor-y` は水平分離で意味を失う。

**修正案**

ELEVATOR レンジをどちらかへ統一する。生設定の検証順（例: min/max を別々に 8..25 へ clamp しても逆転するなら fail-fast）を定義し、`cellStride` は実効 max-size とする。旧 `size` は新 min/max が無い時だけ両者のデフォルトへ使うのか、P3 で読まないのかを明記する。内法は 4 以外を拒否するか getter を 4 固定にし、`top-floor-y` は legacy 無効キーと明記する。

### P2-06 動的ワールドボーダーの inclusive 計算と安全順序を明記する

**箇所**

- P3 設計 §2.2（43〜46 行）
- 現行固定ボーダー: `RaidWorldService.java:99`
- 現行 PLACING 前の退避: `RaidWorldService.java:506-530`

**問題／影響**

`RaidBuildBounds` は両端 inclusive なので、`span=max-min`、中心 `(min+max)/2` では 1 ブロック／半ブロックの誤差が出る。余白 128 で通常は隠れるが、境界契約のテストが不正になる。既存ワールドでは `ensureWorld()` が早期 return するため、ボーダー更新を新規作成時にだけ実装すると 2F 以降が従来の固定 256 から抜けない。配置失敗時の扱いも未定義である。

**修正案**

全 `clearRegions` から `spanX=maxX-minX+1` / `spanZ=maxZ-minZ+1`、ブロック外縁を使った中心 `(min+max+1)/2.0` で計算する。既存・新規ワールド双方で、退避成功と在場ゼロ確認後、最初の書込前に設定し、完了時は同じ plan 値へ再適用する。失敗時は P2 と同様に FAILED・built=false・dirty 保持を維持し、旧 READY への復帰はしない。負の X を含む floor 0 と最大 4F で包含テストを追加する。

### P2-07 診断・検証契約が不足し、静的 PASS をすり抜ける境界がある

**箇所**

- P3 設計 §6.2（157〜167 行）
- P3 設計 §7（181〜185 行）

**問題／影響**

`/raid map [floor]` が 0-based の `floor` か表示名の 1F〜4F か未定義、指定外時の動作もない。`elevators=<el>` がセンサー数か階間 link 数か不明である。「座標重複ゼロ」も block edits 同士なのか、同じ座標に AIR edit と chest spec が意図的に存在する chest まで含めるのか明確でない。

現計画の検証に、P1-01 の外周・上下残骸、再起動、時限キャンセルと dirty 保持、広幅時の遮断距離、WorldBorder 全包含、可変 slot を使った実テレポート確認がない。ブロック座標だけ確認しても P1-02 を検出できない。

**修正案**

- map は内部 0-based と表示 1-based のどちらを取るかを固定し、範囲外・非数値を明示拒否する。
- elevators はリンク数／センサー数を別名にする。
- 重複ゼロは `List<RaidBlockEdit>` の world `(x,y,z)` 一意性と定義し、chest は別リストで同座標を許すと明記する。
- 2×2×2階、最大幅・4階・25、8 固定、偶数／奇数 stride、全タイプの ROOM_SIZE、廊下境界両側の block compare、4→2 の外周／上下クリア、キャンセル／失敗、ワールドボーダー、2F/4F への実テレポートを受入に追加する。

---

## 5. P2 安全境界を維持するための統合チェック

P3 拡張後も、次は P2 と同じ扱いを維持すること。

1. Worker では World／WorldBorder／Block／Player API を呼ばない。領域・ジオメトリ・ソートは純 Java、Bukkit 操作はメインへ戻す。
2. 事前ロードは `clearRegions` の chunk key 重複排除後に `getChunkAtAsync` し、main で join/get しない。旧世代の chunk future は全て handle が所有・キャンセルする。
3. 退避が 1 人でも失敗したら 0 block 操作で FAILED にし、各 batch tick 開始前にも在場ゼロを確認する。
4. SYNTHESIZING 中の supersede は generationId と cancel checker で破棄し、旧世代の完了コールバックが新しい dirty/border/graph/state を更新しない。
5. `clearRegions` の AIR emission では **全 current moduleRegions** を除外し、その後に deterministic 順 `(chunkX, chunkZ, y, x, z)` を適用する。X が負の領域、旧領域と新領域の重複、階層数減少で重複とクリア漏れをテストする。
6. チェストは従来どおり全 block edit 後に `clear -> loot table -> seeded update` し、失敗を成功扱いしない。同 seed 再生成でも再初期化する。
7. pending、returnLocations、leave/quit/respawn/join、内部転送許可の P2 契約は変えない。特に PLACING 中のエレベーターから帰還処理を begin しない。

## 6. 実装開始ゲート

- **P1-01〜03 が設計文書へ反映されるまでは実装・受入を開始しない。**
- P2-01〜07 を単体テスト／ライブシナリオへ落とし、パトロール再レビューで P0/P1=0 を確認する。
- 本レビューではソース変更・ビルド・ライブ検証を実施していない。したがって既存 P2 の 77 件 PASS / ライブ PASS は P3 の PASS として扱わない。

---

## Round 2 再監査（2026-11-29）

対象: 設計 v2、`fugu-raid/src/main/**`、`fugu-raid/src/test/**`（`@Test` 128 件）、`distribution/live-test/scenarios/raidmap-p3-multifloor.mjs`  
結果: **P0 = 0 件 / P1 = 0 件 / P2 = 1 件（新規 P2-R2-01）**

### 初回指摘の解消状況

| 項目 | ステータス | 確認内容 |
|---|---|---|
| P1-01 削除階の外周・上下残骸 | **解消** | `dirtyRegions` を不変リスト化し、PLACING 開始時は `plan.clearRegions()`、成功時は `plan.floorClearRegions()` を保持。`clearRegions` は現行階と旧領域を結合し、AIR emission は全現行 `moduleRegions` を除外する。4→2 階層の外周・上下と 2 回目収束を単体テストでも確認した。 |
| P1-02 座標変換・成功世代スナップショット | **解消** | `RaidCoordinates` を合成・検出器・入口/出口・スポーン・マップで共通利用し、`builtCellStride` / `builtFloorSeparationX` / `builtFloorY` を成功時に更新。8/16/25、2F/4F、検出器 Y+1 の変換テストを確認した。 |
| P1-03 階間距離・チャンク完全遮断の過剰保証 | **解消** | `effectiveFloorSeparationX` が `floorSpanX + max(128, viewDistance*16+16)` を保証し、広幅・view-distance 11 以上のテストを確認。設計ではチャンク読込/配信の完全隔離を非対象へ明示した。 |
| P2-01 再起動を跨ぐ dirty 履歴 | **解消（明示的非ゴール）** | `autoSave=false` 運用の下、再起動を跨ぐ旧階消去は設計の既知制限として非対象化された。 |
| P2-02 領域スナップショット・世代キャンセル | **解消** | previous/module/floorClear/clear/edits/chests/links を defensive copy。世代 ID と cancellation checker を維持し、chunk future と合成子 future の所有・キャンセル経路を確認した。 |
| P2-03 エレベーター安全転送 | **解消** | READY 確定まで graph を登録せず、PLACING 拒否、着地 detector + feet/head 検査、共通内部 teleport、fallDistance=0、feet Y の一箇所変換を確認した。 |
| P2-04 スキャン/書込分離 | **解消** | block scan、実 block write、chest write を分離。両 cap・時間予算・最低 1 操作・完了カウンタ・chest のみ残る tick を単体テストで確認した。 |
| P2-05 設定正規化・レンジ不整合 | **解消** | ELEVATOR は 10〜14 に統一。旧 size fallback、8..25 clamp、min>max の正規化、内法 4 固定、legacy top-floor-y を実装/設計で確認した。 |
| P2-06 inclusive WorldBorder と安全順序 | **解消** | `span=max-min+1` と外縁中心を使用し、新規/既存ワールドとも退避後・初回書込前・完了時へ適用。負 X・4F 全包含テストを確認した。 |
| P2-07 診断・検証契約 | **解消** | map は 1-based、非数値/範囲外拒否、elevators はセンサーパッド数、block edit の座標一意性を固定。単体テストとライブシナリオへ map/seed/実階移動の検証を追加した。 |

### P2 安全境界の回帰確認

- 退避失敗フェイルクローズ、PLACING 中の参加/再参加/リスポーン隔離、旧世代・chunk/合成子 Future・batcher のキャンセル、不正 seed/floor の拒否、純 Java worker とメインスレッド Bukkit 操作の分離に回帰は確認しない。
- チェストの全 block edit 後適用、block inventory clear、seed 付き loot table、applyChest=false の例外化は維持されている。ただし下記 P2-R2-01 が残る。

### 新規 P2

#### P2-R2-01 `Chest.update` の失敗が READY へ進みうる

- 箇所: `PaperRaidBlockApplier.java:45-47`
- `chest.update(true, false)` の boolean 戻り値を確認していない。Bukkit が block state 反映失敗として `false` を返しても `applyChest` は `true` を返し、`RaidBlockBatcher` は `chestsPlaced` を加算して正常完了しうる。
- 「チェスト失敗を成功扱いしない」境界に照らすと、戻り値 `false` でも `IllegalStateException` とし、対応する単体テストを追加する必要がある。本体ソース/テストは本監査では変更していない。

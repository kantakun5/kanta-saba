# B-308 設計メモ: じならし P0 原本保全 Wave 2B（LP10 fugu-potions）

- 作成日: 2026-12-20
- 対応計画書: [B-308-P0-DATA-PRESERVATION-WAVE2B-POTIONS.md](../batches/B-308-P0-DATA-PRESERVATION-WAVE2B-POTIONS.md)
- 基準 `main`: `25fe9b410366572b87e047ba8d765213bee2f6ef`

## 1. 2 正本共通の原本保全契約

対象正本（互いに独立・片方の劣化でもう片方の原本や既設ブロック保護を破壊しない）:
1. `plugins/FuguPotions/alchemy-progress.yml`（`AlchemyProgressStore` — root `players: <map>`、正規空 `"players: {}\n"`）
2. `plugins/FuguPotions/alchemy-cauldrons.yml`（`AlchemyCauldronStore` — root `cauldrons: <map>`、正規空 `"cauldrons: {}\n"`）

### 1.1 厳格読込 4 分類
- **① 真の未作成**: `!Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(file)` のときのみ空ステージングを採用し、`loadedSuccessfully = true`、`loadGeneration++`、`pendingSeq = 0L`、`writtenSeq = 0L` とする。
- **④ 非通常ファイル / シンボリックリンク**: 上記以外で `!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)`（ディレクトリ、シンボリックリンク、壊れたリンク等）は読込失敗とし、稼働中マップ/インデックスを変更せず `loadedSuccessfully = false`、`loadGeneration = 0L` とする（非通常パスに対するコピー作成・移動・変更は一切行わない）。
- **② 正規の空 / ③ 完全正常読込**:
  - `Files.readAllBytes(file)` を `StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)` で厳格 UTF-8 復号する（不正バイト列は拒否）。
  - 0 バイト・空白のみ・コメントのみは拒否する。
  - SnakeYAML `LoaderOptions.setAllowDuplicateKeys(false)` で解析し、重複キー・構文破損・`parsed == null` を拒否する。
  - **`alchemy-progress.yml` スキーマ**:
    - top-level は `"players"` 単一キーのみを持つ `Map` であること（root `{}` や未知キーは拒否、`players: {}` は正規の空として 0 件正常読込）。
    - `players` の値は非 `null` の `Map` であること。
    - 各プレイヤーキーは長さ 36 の正規 UUID 文字列（`UUID.fromString(key)` 成功かつ `uuid.toString().equalsIgnoreCase(key)`）であり、大文字小文字無視での重複 UUID（`staging.containsKey(uuid)`）がないこと。
    - 各プレイヤー行は非空の `Map` であり、許可キー `{"xp", "rank-level", "total-brews", "concentrated-brews", "minigame-enabled", "master-title-unlocked", "completion-reward-claimed", "discovered"}` 以外の未知キーを含まないこと。
    - 存在する各キーの値は `null` 不可かつ厳格型検査を行う:
      - `xp`, `total-brews`, `concentrated-brews`: 整数 `Number`（`Byte`/`Short`/`Integer`/`Long`）かつ `0 <= val <= Integer.MAX_VALUE`。
      - `rank-level`: 整数 `Number` かつ `1 <= val <= AlchemyRank.MAX_LEVEL`。
      - `minigame-enabled`, `master-title-unlocked`, `completion-reward-claimed`: `Boolean`。
      - `discovered`: 非 `null` の `Map`。各キーは `PotionKind.byId(kindId)` が非 `null` かつ `kind.id().equals(kindId)`（正規小文字 ID と完全一致）である `String`、各値は整数 `Number` かつ `1 <= cnt <= Integer.MAX_VALUE`。
  - **`alchemy-cauldrons.yml` スキーマ**:
    - top-level は `"cauldrons"` 単一キーのみを持つ `Map` であること（root `{}` や未知キーは拒否、`cauldrons: {}` は正規の空として 0 件正常読込）。
    - `cauldrons` の値は非 `null` の `Map` であること。
    - 各エントリキー `<key>` は非空白 `String`、行は非空の `Map` であり、許可キー `{"id", "world", "x", "y", "z", "facing", "owner", "placed-at"}` 以外の未知キーを含まないこと。
    - `id`: 省略時は `<key>`、存在する場合は非空白 `String` かつ `<key>` と完全一致し、`stagingById` に重複がないこと（ランダム UUID 再採番は禁止）。
    - `world`: 必須・非空白 `String`。
    - `x`, `y`, `z`: すべて必須・整数 `Number` かつ `Integer.MIN_VALUE <= val <= Integer.MAX_VALUE`。
    - `facing`: 必須・非空白 `String` かつ `Facing.parse(s) != null`（旧 B-187 の向き欠落レコードも無言スキップせず fail-closed で原本保全する。なおその場合も稼働中インデックスは空となるためバニラ大釜は一切誤認されない）。
    - `owner`: 任意（システム/未指定は省略可）。キーが存在する場合は非 `null`・長さ 36 の正規 UUID `String`（不正 UUID を `null` に丸めない）。
    - `placed-at`: 任意（省略時 `0L`）。キーが存在する場合は非 `null`・整数 `Number` かつ `>= 0L`。
    - 空間重複: ステージングインデックス上で `hasOverlap` が真となる重複レコードが存在する場合はスキップせず読込失敗として原本を保全する。
- **④ 劣化時の非上書き保全コピー（`preserveCorruptOriginal`）**:
  - 既存通常ファイル（`Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)`）の読込が失敗した場合、元ファイルは一切移動・削除・変更しない（旧 `backupCorruptFile` の `Files.move` は廃止）。
  - 同一親ディレクトリに `<fileName>.corrupt-<epochMillis>`（衝突時は `-1`, `-2`…）を `StandardOpenOption.CREATE_NEW, WRITE` で開いて元バイト列を書込 → `FileChannel.force(true)` → `Files.readAllBytes` による元バイト列との完全一致照合を行う。コピー失敗時も警告ログのみ出し、必ず `loadedSuccessfully = false` / `loadGeneration = 0L` を維持する。

### 1.2 単方向ロック階層・原子保存・世代フェンス
- **デッドロック防止ロック順序**: 両ストアとも常に **`ioLock` → `lock`** の単方向順序のみを許可する（`lock` 保持中に `ioLock` を取得してはならない）。
  - `load()`, `trySaveSync()`, `saveSync()`, `writeIfLatest()`, `AlchemyProgressStore.tryToggleMinigame()`, `AlchemyProgressStore.markCompletionRewardClaimed()`, `AlchemyCauldronStore.put()`, `AlchemyCauldronStore.tryPut()`, `AlchemyCauldronStore.removeById()` は外側の `synchronized (ioLock)` を取得してから必要な箇所で `synchronized (lock)` に入る。
  - `recordFuguBrew()`, `recordVanillaBrew()` は `synchronized (lock)` のみでメモリ更新と `scheduleSave(seq, gen, bytes)`（`writeExecutor` 投入のみ・`ioLock` 非取得）を行う。
  - `shutdown()` は `synchronized (lock)` で `closed = true` を設定してロックを解放し、`writeExecutor.shutdown()` ＋ `awaitTermination(10, SECONDS)` 完了後に `synchronized (ioLock)` 下で未書込更新（`loadAttempted && loadedSuccessfully && loadGeneration > 0L && writtenSeq < pendingSeq`）があれば最終同期保存を行う（未変更セッションや劣化中はディスクに一切書き込まない）。
- **原子書込手順**:
  1. 空状態の直列化は `"players: {}\n"` / `"cauldrons: {}\n"` とし、0 バイト出力を禁止する。
  2. 同一親ディレクトリに一意一時ファイル `<fileName>.<uuid8>.tmp` を `CREATE_NEW, WRITE` で開き（`FileAlreadyExistsException` 時は別名再試行、`tmpCreated = true` 確立後のみ `finally` 削除対象とする）、UTF-8 全バイト書込 → `FileChannel.force(true)`。
  3. `synchronized (lock)` で `loadedSuccessfully && loadGeneration > 0L && loadGeneration == expectedGen` を再確認する。
  4. Windows 一時ロックに対する短い再試行（最大 4 回 × 15ms）付きで `Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)` を実行する（`AtomicMoveNotSupportedException` 等での非原子 `REPLACE_EXISTING` フォールバックは絶対に行わない）。
  5. `Files.readAllBytes(abs)` が書き込んだバイト列と完全一致することを検証する。読戻し不一致時は `markDegraded("read-back mismatch")` を呼び `false` を返す。非同期 `writeExecutor` 上の書込失敗時も `writtenSeq` を進めず `markDegraded("async save failed")` で fail-closed 保護へ遷移する。

### 1.3 遅延初期化互換（`ensureLoaded()` / `ensureHealthy()`）
- `loadedSuccessfully` は初期値 `false`、`loadGeneration` は初期値 `0L`、`loadAttempted` は初期値 `false`。
- 純粋状態照会（`isLoadedSuccessfully()`, `loadGeneration()`, `isDegraded()`, `snapshot()`, `needsCompletionReward()`, `findById()`, `findByFootprint()`, `findByProtectedBlock()`, `hasOverlap()`, `countByOwner()`, `allInWorld()`, `all()`）は遅延読込を行わない。
- `ensureHealthy()` および変更・明示保存メソッド（`recordFuguBrew`, `recordVanillaBrew`, `tryToggleMinigame`, `toggleMinigame`, `markCompletionRewardClaimed`, `put`, `tryPut`, `removeById`, `trySaveSync`, `saveSync`）は `!loadAttempted` のとき 1 回だけ `load()` を実行する（`ioLock -> lock` 順序を守るため、`recordFuguBrew` / `recordVanillaBrew` で `!loadAttempted` の場合も先に `ensureHealthy()` で `ioLock -> lock` 経由の初回 `load()` を行ってから `synchronized (lock)` に入る）。

## 2. レーン間公開シグネチャ契約

### 2.1 `AlchemyProgressStore`（Lane 1 実装 → Lane 2 参照）
- `public boolean isLoadedSuccessfully()`
- `public long loadGeneration()`
- `public boolean isDegraded()`
- `public void markDegraded(String reason)`
- `public boolean ensureHealthy()`
- `public boolean trySaveSync()` / `public void saveSync()`
- `public Boolean tryToggleMinigame(UUID playerId)`（保存成功時は変更後の `Boolean.TRUE`/`FALSE`、劣化または保存失敗時はロールバックして `null`）
- `public boolean toggleMinigame(UUID playerId)`（既存互換: `tryToggleMinigame` が `null` の場合は `snapshot(playerId).minigameEnabled()` を返す）
- `public boolean needsCompletionReward(UUID playerId)`（`!isLoadedSuccessfully()` のとき `false`）
- `public boolean markCompletionRewardClaimed(UUID playerId)`（同期保存成功時のみ `true`、劣化・失敗時はロールバックして `false`）
- `public BrewProgressResult recordFuguBrew(UUID playerId, PotionKind kind, boolean concentrated, boolean perfectStir)`（劣化時はメモリ非変更・`xpGained=0, newDiscovery=false, justCompletedAll=false`）
- `public BrewProgressResult recordVanillaBrew(UUID playerId, boolean perfectStir)`（劣化時はメモリ非変更・`xpGained=0`）

### 2.2 `AlchemyCauldronStore`（Lane 1 実装 → Lane 2 参照）
- `public boolean isLoadedSuccessfully()`
- `public long loadGeneration()`
- `public boolean isDegraded()`
- `public void markDegraded(String reason)`
- `public boolean ensureHealthy()`
- `public boolean trySaveSync()` / `public void saveSync()`
- `public FurnaceRecord put(String world, int x, int y, int z, Facing facing, UUID ownerUuid)`（同期原子保存成功時のみ非 `null`、劣化・保存失敗時はインデックスを完全ロールバックして `null`）
- `public boolean tryPut(FurnaceRecord record)` / `public void put(FurnaceRecord record)`
- `public FurnaceRecord removeById(String id)`（同期原子保存成功時のみ削除済みレコードを返却、劣化・保存失敗時はインデックスを完全ロールバックして `null`）

## 3. 呼出元の副作用ゲート詳細（Lane 2）

1. **`FuguPotionsPlugin`**:
   - `initAlchemy` で `progressStore.load()` / `cauldronStore.load()` 直後にそれぞれの `isLoadedSuccessfully()` を検査し、劣化時は保護モード移行の警告ログを明示出力する。
2. **`AlchemyCauldronManager`**:
   - `isProgressLoadedSuccessfully()` を追加（既存の `isLoadedSuccessfully()` / `loadGeneration()` は `PotionsQolQueryBridge` 契約どおり `cauldronStore` を委譲維持）。
   - `start()` / `onEntitiesLoad()` / `handleEntityRightClick()` / `handleEntityLeftClick()`: `!cauldronStore.isLoadedSuccessfully()` のとき、未読込台帳を根拠にした `cleanupOrphanDisplaysInLoadedWorlds()` や `entity.remove()` を実行せず、右/左クリックには赤色 ActionBar（`PotionsActionBarCompat.show`）で保護中メッセージを返す。
   - `tryPlaceFurnace`: `cauldronStore.ensureHealthy()` → `furnacePlacementProbe.canPlaceFootprint(...)` → `cauldronStore.put(...)` の順で先に永続化を確定し、`rec != null` 確認後に初めて 4 マス `BARRIER` 敷設・3D 表示生成・手持ちアイテム 1 個消費を行う（失敗時はワールドブロック変更ゼロ・アイテム消費ゼロ、通知はすべて `PotionsActionBarCompat.show` 経由）。※既存テスト用の package-private `placeFurnaceFootprintBarriers` メソッドはシグネチャ・動作とも維持する。
   - `handleShiftLeftClick` / `removeFurnace`: 炉内に投入済み素材がある場合の返却（`refundAndClearPot`）は常に許可して素材閉じ込めを防ぎつつ、空炉の撤去は `!cauldronStore.ensureHealthy()` または `cauldronStore.removeById(rec.id()) == null` のとき `BARRIER` 除去・炉アイテム返却を行わず赤色 ActionBar で保護/保存失敗を通知する。
   - `tryInsertHeldItem` / `onDropItem` / `tryAbsorbDrop` / `startStirring`: `!cauldronStore.ensureHealthy() || !progressStore.ensureHealthy()` のとき手持ち消費・ドロップ吸収・攪拌開始を拒否する。
   - `completePot`: `consumePlainBottlesUpTo`（空き瓶消費）の直前に `!progressStore.ensureHealthy()` を再確認し、攪拌中の非同期劣化発生時は瓶を消費せず `refundAndClearPot` で全素材を返却して保護通知を出す。バニラ醸造完了時のランクアップ通知も `progressStore.isLoadedSuccessfully() && res.xpGained() > 0` を条件とする。
   - `recordBrewDiscovery` / `tryRetryCompletionReward`: `!progressStore.ensureHealthy()`（または `tryRetryCompletionReward` では `!progressStore.isLoadedSuccessfully()`）のときは即 return し、虚偽の `+XP` / `図鑑新発見` / `コンプリート` 通知・全体ブロードキャスト・経済支給再試行を行わない。
3. **`AlchemyCompanionBridge`**:
   - `openScreen`: `progressStore.isLoadedSuccessfully()` のときのみ `tryRetryCompletionReward` を呼ぶ。
   - `BREW_FUGU` (`brewFuguFromInventory`) / `BREW_VANILLA` (`brewVanillaFromInventory`): `consumeMaterialsAtomically` より前に `!progressStore.ensureHealthy()` を検査し、保護中メッセージを返して素材・瓶・精錬残滓の消費をゼロにする。
   - `TOGGLE_MINIGAME`: `progressStore.tryToggleMinigame(player.getUniqueId())` が `null` のときは `"錬金進捗データの保護中のため設定を変更できません"` を通知する。
   - `buildSnapshot`: 明示 `notice` が空のとき、`!progressStore.isLoadedSuccessfully()` なら `"錬金進捗データ保護中（調合・記録停止）"`、そうでなく `"CAULDRON".equals(session.tab) && !cauldronManager.isLoadedSuccessfully()` なら `"錬金炉データ保護中（設置・撤去停止）"` を通知欄へ表示する。
4. **`AlchemyCommand`**:
   - `onCommand`: `progressStore.isLoadedSuccessfully()` のときのみ `tryRetryCompletionReward` を呼ぶ。
   - `toggle`: `progressStore.tryToggleMinigame(player.getUniqueId())` が `null` のときは保護中メッセージを返し、虚偽の ON/OFF 完了通知を出さない。
   - `sendChatOverview` / `sendDexSummary` / `sendCauldronGuide`: 対応ストアが `!isLoadedSuccessfully()` のとき保護モード中である旨を明示追記する。

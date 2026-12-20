# B-305 設計メモ: じならし P0 原本保全 Wave 2A（CB05 fugu-combat / CB101 fugu-rpg）

- 作成日: 2026-12-20
- 対応計画書: [B-305-P0-DATA-PRESERVATION-WAVE2-COMBAT-RPG.md](../batches/B-305-P0-DATA-PRESERVATION-WAVE2-COMBAT-RPG.md)
- 基準 `main`: `e5716648a96b05e670fd1edbdb78c5d09ae9ac8f`

## 1. 共通ストア原本保全契約（4 正本共通）

対象正本:
1. `plugins/FuguCombat/players.yml`（`PlayerCombatStore` — root `players: <map>`）
2. `plugins/FuguRpg/lifetime-xp.yml`（`LifetimeXpStore` — root `<uuid>: <long>`）
3. `plugins/FuguRpg/attack-tree.yml`（`AttackTreeService` — root `players: <map>`）
4. `plugins/FuguRpg/catch-up.yml`（`CatchUpLedger` — root `<uuid>: <long>`）

### 1.1 厳格読込 4 分類
- **真の未作成**: `!Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path)` のときのみ空マップを採用し `loadedSuccessfully = true`、`loadGeneration++` とする（親パスが通常ファイルである等のテストケース `blocker/attack-tree.yml` も `exists=false && isSymbolicLink=false` となるため既存テスト互換を維持し、保存時に `IOException` で失敗する）。
- **非通常ファイル / シンボリックリンク**: 上記以外で `!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)`（ディレクトリ、シンボリックリンク、ジャンクション等）は読込失敗とし、稼働中メモリを変更せず `loadedSuccessfully = false`、`loadGeneration = 0L` とする（対象パスへのコピー・変更も行わない）。
- **正規の空 / 完全正常読込**:
  - 0 バイト・空白のみは全ストアで拒否する。
  - SnakeYAML `LoaderOptions.setAllowDuplicateKeys(false)` で解析し、重複キー・構文破損を拒否する。
  - `players.yml` と `attack-tree.yml` は top-level が `players` 単一キーの `Map` であること（`players: {}` が正規の空、root `{}` は拒否）。
  - `lifetime-xp.yml` と `catch-up.yml` は top-level が `Map` であること（`{}` が正規の空）。各キーは正規 `UUID.fromString` 可能な `String` かつ大文字小文字無視での重複 UUID がないこと、各値は整数型 `Number`（`Byte`/`Short`/`Integer`/`Long`）かつ `>= 0L` であること（浮動小数・文字列・真偽値・null・負数は拒否）。
- **劣化時の非上書き保全コピー**:
  - 既存通常ファイル（`Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)`）の読込が例外で失敗した場合、元ファイルは一切移動・変更せず、同一親ディレクトリに `<fileName>.corrupt-<epochMillis>`（既存なら `-1`, `-2`… を付与）を `StandardOpenOption.CREATE_NEW, WRITE` で開いて全バイト書込 → `FileChannel.force(true)` → 元ファイルバイト列との完全一致読戻し確認を行う。保全コピー作成自体が失敗しても警告ログのみ記録し、必ず `loadedSuccessfully = false` / `loadGeneration = 0L` に留める。

### 1.2 原子保存・世代フェンス・0バイト防止
- 空マップ保存時:
  - `players.yml` / `attack-tree.yml` は `"players: {}\n"`、`lifetime-xp.yml` / `catch-up.yml` は `"{}\n"` に正規化し、絶対に 0 バイトファイルを出力しない。
- 書込手順（`trySave()` / `trySaveAll()`）:
  1. ロック下で `ensureLoaded()` 後、`!loadedSuccessfully` または `loadGeneration <= 0L` なら書込を抑止して `false` を返す。
  2. `expectedGen = loadGeneration` と直列化 UTF-8 バイト列を取得し、同一親ディレクトリの一意一時ファイル `<fileName>.<uuid8>.tmp` へ `CREATE_NEW, WRITE` で書込 → `FileChannel.force(true)`。
  3. `loadedSuccessfully && loadGeneration == expectedGen` を再確認し、`Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)` で原子置換（非原子フォールバックは行わない）。
  4. `Files.readAllBytes(target)` が書き込んだ UTF-8 バイト列と完全一致することを検証してから `true` を返す（失敗時は `finally` で残存 `tmp` を best-effort 削除し `false` を返す）。

### 1.3 遅延初期化互換（`ensureLoaded()`）
- 既存単体テストの `new Store(path, logger)` 直後の変更操作互換のため、`add`/`set`/`save`/`trySave`/`getOrCreate`/`flush`/`saveAll`/`trySaveAll`/`tryUnlock` の先頭で `!loadAttempted` のとき 1 回だけ `load()` を実行する。
- 純粋状態照会（`isLoadedSuccessfully()`、`loadGeneration()`、`LifetimeXpStore.isLoaded()`、`get()`、`known()`、`unlocked()`）は遅延読込を行わず、未読込時は `false` / `0L` / 空を返す。

## 2. 呼出元の副作用遮断契約

### 2.1 `fugu-rpg`（Lane 1）
- `LifetimeXpStore`: `isLoaded()` は `loadedSuccessfully` を返す（劣化時は `RpgTabSource` が `TabState.UNKNOWN` となる）。劣化時は `add`/`set` がメモリ `totals` を変更せず、`trySave()`/`save()` は書込を抑止する。原子的変更＋保存ヘルパー `tryAddAndSave(UUID, long)` / `trySetAndSave(UUID, long)`（失敗時メモリ値を元に戻す）を提供する。
- `CatchUpLedger`: 劣化時は `add`/`set` がメモリ `killXp` を変更せず、`trySave()`/`save()` は書込を抑止する。`trySetAndSave(UUID, long)`（失敗時ロールバック）を提供する。
- `CatchUpBonus`: `trySetProgress(UUID, long)` を追加し、`lifetime` と `ledger` の双方を事前検証のうえ更新・`trySave()` し、片方でも失敗したらメモリ上の両ストアを旧値へロールバックして `false` を返す（既存 `void setProgress` は内部で `trySetProgress` を呼ぶ）。
- `AttackTreeService.tryUnlock`: 自身の `!loadedSuccessfully` に加え、`sp != null && sp.isBackingStoreDegraded()`（`LifetimeXpStore` が読込試行済みかつ失敗状態）でも解放を拒否する。
- `ProgressCommand`（`grant` / `setXp`）および `RpgHubPanelProvider.BukkitRuntime`（`grantXp` / `setXp`）: 保存失敗・劣化時は虚偽の付与完了メッセージを返さず、保護中エラーメッセージ（または据え置き値）を返す。`LifetimeXpListener` も劣化時はマイルストーン達成通知を出さない。

### 2.2 `fugu-combat` Store・移行・ツリー/クラス/報酬（Lane 2）
- `PlayerCombatStore`: `trySaveAll()`（`boolean` 返却）を追加し、`saveAll()`/`flush()` はそれを呼ぶ。既存 `save(CombatPlayer)`/`save(Player)` は `boolean` または既存シグネチャ互換を維持しつつ劣化時 `false`/抑止とする。
- `RpgTreeBridge`: `isLifetimeXpReady()`（テスト用 `xpLookup != null`、または接続中 `FuguRpgPlugin` の `lifetimeXpStore != null && lifetimeXpStore.isLoadedSuccessfully()`）および `isAttackTreeReady()`（テスト用 `unlockLookup != null`、または接続中 `FuguRpgPlugin` の `attackTree != null && attackTree.isLoadedSuccessfully()`）を追加。未準備時は `liveLifetimeXp` は `0L`、`legacyAttackUnlocks` は `Set.of()` を返す。
- `CombatTreeService`:
  - `syncAndMigrate`: `!store.isLoadedSuccessfully()` なら何もしない。`!data.rpgMigrated()` の旧攻撃ノード移行＋`data.rpgMigrated(true)` 刻印は **`rpgBridge != null && rpgBridge.isAttackTreeReady()`** のときのみ実行する（`FuguRpg` の `attack-tree.yml` 劣化中に空移行を恒久刻印しない）。`liveLifetimeXp` のマージも `rpgBridge != null && rpgBridge.isLifetimeXpReady()` のときのみ実行する。
  - `totalSp` / `lifePoolTotalSp`: `rpgBridge != null && rpgBridge.isLifetimeXpReady()` のときのみ `liveLifetimeXp` をマージし、`store.isLoadedSuccessfully()` のときのみ保存する。
  - `unlockRune` / `toggleRuneEquip` / `respecRunePool` / `respecLegacyTree`: `!store.isLoadedSuccessfully()` なら副作用前に `ActionResult.fail("戦闘データの読み込み異常により保護中のため操作できません")` を返す。
- `ClassService`: `select` / `unlock` で `!store.isLoadedSuccessfully()` なら保護メッセージを送って `false` を返し、未保存の一時オブジェクトに対するジョブ変更通知・スターター付与を行わない。
- `ComboMacroService`: マクロ変更・保存入口で `!store.isLoadedSuccessfully()` を拒否。
- `LifeRuneXpProvider`: `CombatTreeService` 経由の本番 `BukkitSink` で `!store.isLoadedSuccessfully()` のときは `seen`（at-most-once 重複排除表）へ記録せず早期 return し、未保存の一時 SP 通知も出さない。
- `RaidCombatRewardServiceImpl`:
  - `openSealedSkillTome`: `!store.isLoadedSuccessfully()` のときは仮想倉庫格納を試みず `fallbackDeliver`（郵便/所持品）のみ試行し、それも不成立なら `PLACEMENT_FAILED`（`ok=false`）を返して呼び出し側に封印書を保持させる。正常時も仮想倉庫格納後に `!store.trySaveAll()` なら `data.removeSkill(stored.uid())` でロールバックしてから `fallbackDeliver` → `PLACEMENT_FAILED` へフォールバックする。
  - `grantRaidExtractionBonus`: `!store.isLoadedSuccessfully()` のときは `false` を返し、付与後も `!store.trySaveAll()` なら旧 XP/証へロールバックして `false` を返す。
- `CombatParticipationService`: `!store.isLoadedSuccessfully()` のときはスキルドロップを仮想倉庫へ入れず直接 `deliverFallback`（`MailboxRewards`）へ回し、未保存の XP/証増加を報酬チャットに含めない。

### 2.3 `fugu-combat` 現物アイテム/証消費境界（Lane 3）
- `CombatStatsService.migratePaperSkills(Player)`:
  - `ensureLoaded` 後、`!store.isLoadedSuccessfully()` ならインベントリに一切触れず `0` を返す。
  - 正常時も対象スロットのスキルを一旦 `data` に追加して `rebindLoadoutBestUids(data)` → `store.trySaveAll()` を先に実行し、`true` が返った後にのみ対象インベントリスロットを `null` 化する。`trySaveAll()` が `false` の場合は追加した `StoredSkill` 群と loadout UID 束縛を元へロールバックして `0` を返し、現物スキル紙を 1 枚も失わせない。
- `SkillForgeService`:
  - 全変更メソッド（`setProofs`, `toggleLockByUid`, `dismantleByUid`, `upgradeByUid`, `evolveByUid`, `bulkDismantle`, `rerollStatByUid`, `promoteRarityByUid`, `craftEpicUlt`, `dismantle(slot)`, `upgrade(slot)`, `evolve(slot)`）の先頭で `store` を確認し（必要なら遅延ロード）、`!store.isLoadedSuccessfully()` なら `Result(false, "戦闘データの読み込み異常により保護中のため操作できません")`（または `BulkDismantleResult(false, 0, 0, ...)`）を返して現物インベントリ・証・スキルを一切変更しない。
  - 現物スロット操作 3 種（`dismantle(slot)` / `upgrade(slot)` / `evolve(slot)`）は、`data` の証増減＋`store.trySaveAll()` 成功を確認した後にのみ `player.getInventory().setItem(slot, ...)` を実行し、`trySaveAll()` 失敗時は `data` の変更をロールバックして失敗 `Result` を返す。
- `CombatCommand`: `/combat migrate` 等でストア保護中の場合に適切な保護案内を返す（未保存時に誤って移行完了案内を出さない）。

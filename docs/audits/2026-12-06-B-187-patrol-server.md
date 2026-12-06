# B-187 独立コードパトロール報告 A 班（サーバー側：`fugu-potions`）

- **実施日**: 2026-12-06
- **監査担当**: 独立コードパトロール A 班（Gemini 4 Neon XHigh）
- **対象モジュール**: `fugu-potions`（全 29 ソース＋6 テスト＋`config.yml`/`plugin.yml`/`build.gradle.kts`）およびワイヤー対向照合先 `fugu-companion-client/src/main/java/dev/fugu/companion/client/alchemy/{AlchemyProtocolCodec,AlchemySnapshot,AlchemyAction}.java`
- **テスト確認**: `:fugu-potions:test --no-daemon` は現状 `BUILD SUCCESSFUL`（ただし実 Paper イベント挙動・並行レース・悪用経路は単体テスト未網羅）

---

## 1. 総合所見と観点別サマリ

| 監査観点 | 判定 | 要点 |
|---|---|---|
| 1. 既存 13 種＆`PotionItemService` 完全後方互換 | **条件付 PASS**（P1×1） | 既存 13 種 ID・価格・秒数・`PotionBrewRules`・旧 `config.yml` フォールバック・薬屋リラ連携＆売却拒否はすべて正常。ただし `AlchemyCauldronListener.onBrewComplete` が醸造台に同居した既存 Fugu ポーションを毎回「新規醸造」扱いする悪用穴あり（P1-3）。 |
| 2. 属性・一時ブロック・エンティティのゼロリーク | **FAIL**（P1×1, P2×3） | `PotionAttributes` 11 修飾子の全ライフサイクル除去と `ENTITY_INTERACTION_RANGE` 非変更、および `feather_step` の純粋水源限定・レイド無効化は正常。一方 `decoy_clone` が Fugu 契約ペット・村人・家畜まで誘導し、ポータル/死亡保護も不足（P1-5）。`feather_step` はピストン/爆発未保護＆アンロード時物理更新（P2-1）。 |
| 3. 物理錬金釜・複製/消失・B-185 非競合・バニラ網羅・UI 直接調合 | **FAIL**（P0×3, P1×4, P2×2） | `B-185`（焚き火直上の大釜）との物理分離は良好。しかし **(a) エンチャント装備・カスタムアイテムの無差別消費/吸収による永久消失（P0-1）**、**(b) `ignoreCancelled = true` による空中攪拌クリック完全死コード化（P0-2）**、**(c) チャンクアンロード後のシャットダウンで素材永久消失（P0-3）**、**(d) マルチ同時操作での素材窃盗・横取り 3 箇所（P1-1）**、**(e) バニラ残留/反転レシピ破損（P1-4）**、**(f) UI 直接調合の瓶非消費＆無制限生成（P1-7）**、**(g) C2S 権限・死亡・レート制限欠落（P1-6）** を検出。 |
| 4. 永続化＆経済安全 | **FAIL**（P0×1, P1×1, P2×1） | `AlchemyEconomyBridge` の定数プール隔離（`FuguCore` 不在起動可）と冪等キー `b187_alchemy_complete:<uuid>` は正常。一方 **23 種コンプ報酬 5,000 コインの一時失敗時に永久ロックされ再取得不能（P0-4）**、および `AlchemyProgressStore` / `AlchemyCauldronStore` の非同期保存と `saveSync()`/`shutdown()` の固定 `.tmp` 競合・古い書込による巻き戻し（P1-2）を検出。 |
| 5. ワイヤープロトコル完全一致（`FAL1`/`FAK1` v1） | **概ね PASS**（P2×1） | チャネル名・マジック・バージョン・最大サイズ・全 JSON キー名（25+15+8+5+4）・アクション 11 種・タブ 4 種・修飾子 5 種・JSON エスケープは一致。`shopPrice` 型差（`long` vs `int`）と UTF-8/制御文字検証の厳格差のみ軽微（P2-5）。 |

---

## 2. 摘出事項（P0：リリース不可・必須修正）

### [P0-1] 錬金釜＆UI 直接調合がカスタムアイテム／エンチャント装備／貴重品を無差別に消費・吸収して永久破壊する

- **該当箇所**:
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCompanionBridge.java:478-486, 536-564`（`inventoryCounts`, `consumeMaterialsAtomically`）
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:850-870, 958-971, 975-1024, 1123-1147`（`tryInsertHeldItem`, `scanNearbyDroppedItems`, `tryAbsorbDroppedItem`, `isTrackableDrop`）
- **再現条件**:
  1. **UI 直接調合による装備破壊**: 保護 IV・修繕付きカメの甲羅（`TURTLE_HELMET`）や他プラグインのカスタム PDC 素材（`SPYGLASS` / `AMETHYST_SHARD` / `ECHO_SHARD` / `FEATHER` 等ベース）を所持した状態で `/alchemy` → `通常醸造`（タートルマスター等）や `Fugu図鑑` の「手持ち素材で調合」をクリックする。`consumeMaterialsAtomically` は `item.getType() != mat` しか見ていないため、エンチャント装備やカスタムアイテムが素材として消費され永久消失する。
  2. **物理釜の誤右クリック破壊**: エンチャント済みネザライト剣・シュルカーボックス・バックパック・溶岩バケツ等を手に持ったまま水入り錬金釜を右クリックすると、`tryInsertHeldItem` が `Material` 名さえ正規化できれば何でも素材として取り込む。既に 2 素材入っている釜や自動攪拌 ON の状態で攪拌すると、貴重品が 1 本の闇鍋ポーションへ変換され永久消失する。
  3. **地面ドロップの無差別吸収**: 1 つでも素材が入った釜の半径 1.15m 内にプレイヤー死亡ドロップ・モブドロップ・ブロック破壊ドロップが落ちると、`scanNearbyDroppedItems`（L958-971）が `item.getThrower() == null` でも `pot.ownerUuid()` 扱いとしてカスタムメタ検査なしに吸い込む（`isTrackableDrop` L1146 も釜 3m 以内ならあらゆるアイテムを追跡対象にする）。
- **修正案**:
  - `AlchemyCompanionBridge` の `inventoryCounts` / `consumeMaterialsAtomically` は、素のバニラ素材（`!item.hasItemMeta()`、またはエンチャント・カスタム表示名・Lore・カスタム PDC・耐久減少がない標準アイテム）のみをカウント＆消費対象にする。
  - 物理錬金釜の `tryInsertHeldItem` / `tryAbsorbDroppedItem` / `isTrackableDrop` でも同様に、エンチャント済み・カスタム PDC 付き・コンテナ（シュルカー/バンドル）・装備/ツール・バケツ類（`BUCKET`/`LAVA_BUCKET`/`POWDER_SNOW_BUCKET` 等）を投入拒否する。
  - `scanNearbyDroppedItems` は削除するか、プレイヤーが明示的に `Q` で投げ込んだ `trackedDrops` かつ `throwerUuid` が所有者一致のエンティティのみ吸収する仕様へ限定する。

### [P0-2] `AlchemyCauldronListener.onInteract` の `ignoreCancelled = true` により空中攪拌クリックが Paper 実機で完全に死コード化している

- **該当箇所**:
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronListener.java:44-65`
- **再現条件**:
  1. 錬金釜へ素材を投入し、ミニゲーム ON の状態で棒/空き手右クリックまたは Companion UI の `STIR_NEARBY`（「画面を閉じてタイミングよくクリックしよう」）で攪拌を開始する。
  2. 釜の上空（ホログラムや空気）を見ながら左クリックまたは右クリックする。
  3. Bukkit/Paper では `Action.LEFT_CLICK_AIR` / `Action.RIGHT_CLICK_AIR` の `PlayerInteractEvent` は常に `useInteractedBlock() == Event.Result.DENY`（＝`event.isCancelled() == true`）で生成されるため、`ignoreCancelled = true` により `onInteract` が呼ばれず、L54-65 が一切動作しない（同モジュールの `PotionListener.java:130` は `ignoreCancelled = false` を明示している）。
- **修正案**:
  - `@EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)` に変更する。
  - `LEFT_CLICK_AIR` / `RIGHT_CLICK_AIR` はキャンセル状態に関わらず `handleStirAirOrBlockClick(player)` を処理し、ブロッククリック（`LEFT_CLICK_BLOCK` / `RIGHT_CLICK_BLOCK`）のみ `event.useInteractedBlock() == Event.Result.DENY` を個別にガードする。また右クリック時は `event.getHand() == EquipmentSlot.HAND` を確認してオフハンド二重発火を防ぐ。

### [P0-3] チャンクアンロード後のシャットダウン等で釜内素材が永久消失する（ゼロロスト違反）

- **該当箇所**:
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:122-138, 1246-1266`（`shutdown`, `refundAndClearPot`）
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronListener.java`（`ChunkUnloadEvent` 未登録）
- **再現条件**:
  1. プレイヤー A が錬金釜へドラゴンブレスや残響の欠片を投入したまま別ワールドへテレポートまたは遠方へ移動し、釜のチャンクがアンロードされる（`AlchemyCauldronListener` は `ChunkUnloadEvent` を拾わないため `pots` に残存）。
  2. その状態でサーバー停止（`onDisable()` → `shutdown()`）が走る（またはプレイヤーが切断後に `tick()` / 破壊が走る）。
  3. `refundAndClearPot(key, state, null, true)` の L1259-1263 で `target` がオフラインかつ `world.isChunkLoaded(...) == false` となり、インベントリ付与もドロップもスキップされた直後に `pot.clearAll()` が実行され、**投入済み素材が完全消失**する。
- **修正案**:
  - `AlchemyCauldronListener` で `ChunkUnloadEvent` を購読し、アンロード対象チャンク内の全 `pots` を即座に `refundAndClearPot(key, pot, null, true)` で精算する（この時点では対象チャンクはロード済みなのでオフラインでも安全にドロップでき、オンライン所有者ならインベントリへ返却される）。
  - `shutdown()` 時も万一未ロードチャンクが残っていれば `world.getChunkAt(key.x() >> 4, key.z() >> 4)` で一時ロードしてドロップするか、オフライン返却キューへ永続化する。

### [P0-4] 23 種図鑑コンプリート報酬（5,000 コイン）が一時失敗時に永久ロックされ再取得不能になる

- **該当箇所**:
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyProgressStore.java:151-153, 194-198`
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:780-809`
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyEconomyBridge.java:74-95`
- **再現条件**:
  1. プレイヤーが 23 種目の Fugu ポーションを初調合した瞬間に、`FuguCore` が一時的に非 `ACTIVE` / `QUEUE_FULL` / `STALE_CONTROL_EPOCH` であったとする。
  2. `AlchemyProgressStore.recordFuguBrew`（L195-198）が即座に `p.masterTitleUnlocked = true` を永続化し、`AlchemyCauldronManager`（L805-806）は「後ほど再試行してください」とチャット通知する。
  3. しかし、`masterTitleUnlocked == true && !completionRewardClaimed` を再送する仕組みがコード上のどこにも存在しない（次回調合でも `justCompletedAll()` は二度と `true` にならず、`/alchemy` やログインでも再送されない）。プレイヤーは二度と 5,000 コインを受け取れない。
  4. 加えて、`postSourceRewardAsync` が `onDisable` 直前に SQLite COMMIT 成功して `!plugin.isEnabled()` になると、`AlchemyEconomyBridge`（L92）で `onGranted` が実行されず `completionRewardClaimed` が `false` のまま残る。
- **修正案**:
  - `masterTitleUnlocked && !completionRewardClaimed` のプレイヤーについて、ログイン時・`/alchemy` 実行時・次回調合時に自動で `grantCompletionReward` を再試行する（FuguCore 側は冪等キー `b187_alchemy_complete:<uuid>` で二重支給を防げる）。
  - 非同期完了前の連打・多重起動による重複リクエストや重複通知を防ぐため、`ConcurrentHashMap.newKeySet()` で `inFlightCompletionRewards` を管理する（完了時に `finally` で解除）。また `result.replay()` が `true` の場合はコイン新規受領チャットを抑制し `markCompletionRewardClaimed(playerId)` のみ静かに確定させる。

---

## 3. 摘出事項（P1：重大バグ・悪用・競合・仕様逸脱）

### [P1-1] マルチプレイヤー同時操作での素材窃盗＆完成ポーション横取り（所有者チェック欠落 3 箇所）

- **該当箇所**:
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:226-234`（`handleRightClick` 攪拌開始）
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:265-278`（`handleShiftLeftClick` 返却）
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:356-365`（`handleBlockRemoved` 破壊返却）
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:453-477, 642-677`（`stirNearbyFromUi`, `startStirring`）
- **再現条件**:
  1. プレイヤー A が共用錬金釜へ希少素材を投入する（`pot.ownerUuid() == A`）。
  2. **窃盗ルート 1**: プレイヤー B が Shift+左クリックすると、`handleShiftLeftClick` が所有者を検証せず `refundAndClearPot(..., player /* B */, false)` を呼び、**A の素材がすべて B のインベントリに入る**（UI 側 `refundNearbyFromUi` L495 にある所有者チェックが物理側にない）。
  3. **横取りルート 2**: プレイヤー B が空き手/棒右クリックまたは 6m 以内から UI `STIR_NEARBY` を押すと、`startStirring` が所有者を検証せず `pot.beginStir(B, ...)` で所有者を B へ上書きし、**完成ポーション（最大 3 本）・図鑑発見・XP をすべて B が横取り**する。
  4. **破壊窃盗ルート 3**: プレイヤー B が釜または下の台座ブロックを破壊すると、`handleBlockRemoved` が `refundAndClearPot(..., actor /* B */, true)` を呼び、**A の素材が破壊者 B へ渡る**。
- **修正案**:
  - `handleShiftLeftClick`・`startStirring`・`stirNearbyFromUi` に `pot.ownerUuid() != null && !pot.ownerUuid().equals(player.getUniqueId())` ガードを追加し、他人の釜操作を拒否する。
  - `handleBlockRemoved` では `preferredRecipient` に `actor` ではなく `pot.ownerUuid()` のオンラインプレイヤー（不在時は自然ドロップ）を渡す。

### [P1-2] `AlchemyProgressStore` / `AlchemyCauldronStore` の非同期 I/O と `saveSync()`/`shutdown()` のファイル競合＆データ巻き戻し

- **該当箇所**:
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyProgressStore.java:265-309, 330-351`
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronStore.java:152-196`
- **再現条件**:
  1. プレイヤーが調合した直後（`writeExecutor` が `seq=10` の `writeAtomically` を実行中）にサーバー終了やプラグイン再読込で `shutdown()` → `saveSync()`（`seq=11`）がメインスレッドで呼ばれる。
  2. `writeIfLatest` は `synchronized(lock)` の外で固定ファイル名 `alchemy-progress.yml.tmp` へ書き込み・移動・`finally` 削除を行うため、2 スレッドが同一 `.tmp` を同時破壊する。また先に `seq <= writtenSeq` を通過していた古い `seq=10` が `saveSync()` 完了後に `Files.move` すると、**最新データ（`seq=11`）が古いデータ（`seq=10`）でサイレントに巻き戻される**。
  3. `scheduleSave`（L288-295）は `closed` 確認後にロックを外して `writeExecutor.execute(...)` を呼ぶため、`shutdown()` と交差すると未捕捉 `RejectedExecutionException` が発生する。`AlchemyCauldronStore` にも完全同一の構造欠陥がある。
- **修正案**:
  - 両ストアへ専用の `private final Object ioLock = new Object();` を導入し、`writeIfLatest` 全体（`seq <= writtenSeq` 判定〜`writeAtomically`〜`writtenSeq` 更新）を `ioLock` で直列化する。
  - `shutdown()` は `synchronized(lock) { closed = true; }` → `writeExecutor.shutdown()` → `awaitTermination(...)` で先行非同期タスクを完全に終了させてから最後に `saveSync()` を実行する。
  - `scheduleSave` は `synchronized(lock)` 内で `closed` チェックと `writeExecutor.execute(...)` をまとめて行う。

### [P1-3] 醸造台 `BrewEvent` 監視（`onBrewComplete`）が既存 Fugu ポーションを毎回「新規醸造」と誤認し、図鑑偽装＆無限 XP ファーミングが成立する

- **該当箇所**:
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronListener.java:162-183`
- **再現条件**:
  1. プレイヤーが薬屋リラから新 10 種を含む Fugu ポーションを購入する（錬金釜で一度も調合していない）。
  2. バニラ醸造台の瓶スロット 0・1 に購入した Fugu ポーションを置き、スロット 2 に水入り瓶、素材枠にネザーウォート（`PotionBrewRules` の禁止 5 修飾子外のため投入・醸造ともに許可される）を入れて醸造する。
  3. スロット 2 が奇妙なポーションに変化した瞬間に `BrewEvent` が発火し、`results.get(0)` / `results.get(1)` には無変化の Fugu ポーションが入っているため、`onBrewComplete`（L176-182）が**毎サイクル 2 本分の `recordBrewDiscovery` を実行**する。
  4. 結果として、購入品だけで全 23 種図鑑コンプ（5,000 コイン報酬取得）が成立し、さらに水入り瓶＋ネザーウォート 1 個ごとに `+50 XP` を無限量産して短時間で Lv10 へ到達できる。
- **修正案**:
  - `onBrewComplete` で `ItemStack before = inv.getItem(slot);` と `ItemStack after = results.get(slot);` を比較し、`host.kindOf(before) == null && host.kindOf(after) != null`（＝今回の醸造で新たに Fugu ポーションへ変換されたスロット）のみを対象とする。
  - 1 回の醸造台サイクルで 3 本同時に同じ Fugu ポーションが完成した場合も、大釜の 1〜3 本同時完成と同様に 1 回分 XP とするか仕様を統一する。

### [P1-4] バニラ醸造の欠落・ブロック競合 2 件（`dragon_breath` 先入れで残留化不能＆`LONG_POISON` の反転欠落）

- **該当箇所**:
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyRecipeCatalog.java:250-270, 383-427, 520-532`
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:881-889`
- **再現条件**:
  1. **残留バニラ醸造の順序ブロック**: 水入り錬金釜へ `dragon_breath` を先に投げ込み、続けて `gunpowder`・`nether_wart`・`sugar` を投入して残留俊敏ポーションを作ろうとする。1 個目の時点で `matchPot` が `FUGU(MYSTERY_BREW, mysteryFallback=false)` を返すため、`AlchemyCauldronManager.canInsertIngredient`（L881-889）が 2 個目の `gunpowder`（あるいは `redstone`/`glowstone_dust`/`fermented_spider_eye`）を「Fuguポーションにバニラ強化は混ぜられません」と拒否する。
  2. **残留水瓶・残留奇妙ポーションの誤ブロック**: `WATER` または `AWKWARD` ベースへ `["gunpowder", "dragon_breath"]`（または `WATER` + `["nether_wart", "gunpowder", "dragon_breath"]`）を投入すると、`isFuguWithTrailingModifier`（L406-427）が `gunpowder` を取り除いて `MYSTERY_BREW`（`["dragon_breath"]` / `["nether_wart", "dragon_breath"]`）に一致させてしまい、`BLOCKED_FUGU_MODIFIER` でブロックされる。
  3. **`LONG_POISON` 反転の欠落**: `AlchemyRecipeCatalog.corruptType`（L520-532）にバニラ標準の `LONG_POISON + fermented_spider_eye -> HARMING` が欠落しているため、延長毒瓶＋発酵クモ目が `INCOMPLETE` になり、水＋`["nether_wart", "spider_eye", "redstone", "fermented_spider_eye"]` はバニラ負傷にならず `MYSTERY_BREW`（闇鍋）に化ける。
- **修正案**:
  - `corruptType` に `case LONG_POISON -> PotionType.HARMING;` を追加する。
  - `matchPot` で `isFuguWithTrailingModifier` を適用する前に `resolveVanillaChain` を試行するか、`MYSTERY_BREW`（`dragon_breath` 単体一致）についてはバニラ残留化チェーン（`gunpowder` 等）をブロック対象外とし、`canInsertIngredient` も「投入後の素材列がバニラ醸造チェーンとして有効、または有効なバニラ醸造の部分集合になり得る場合」は拒否しないよう修正する。

### [P1-5] `decoy_clone` が Fugu 契約ペット・村人（ショップ NPC）・家畜まで誘導し、防具クローン `ArmorStand` のポータル/死亡保護が欠落

- **該当箇所**:
  - `fugu-potions/src/main/java/dev/fugu/potions/PotionSpecialEffects.java:526-546, 751-769`
  - `fugu-potions/src/main/java/dev/fugu/potions/PotionListener.java:160-165`
- **再現条件**:
  1. **ペット・村人誤誘導**: `attractMobsToDecoy`（L756-768）は `Tameable.isTamed()` のみ除外しており、`fugu-player-ux` の契約ペット（`PetSpecies.java:52-56`：アレイ・ウーパールーパー・熱帯魚は `Tameable` 非実装で PDC `pet_owner`/`pet_id` 管理、狐も非 `Tameable`）や、拠点の村人（取引所/NPC）・行商人・牧場家畜に対してまで `mob.setTarget(null); mob.getPathfinder().moveTo(decoyLoc);` を実行してしまう。
  2. **防具クローン保護の抜け**: `ArmorStand` はプレイヤーの防具＋両手装備の実物クローンを装着しているが、`PlayerArmorStandManipulateEvent` 以外の保護イベントがない。ネザー/エンドポータル内で飲用すると `EntityPortalEvent` で別ディメンションへ転送されて孤児化するリスクがあり、万一 `/kill` や他プラグイン経由で死亡した場合の `EntityDeathEvent` ドロップ消去・`EntityDamageEvent` キャンセルも欠けている。
- **修正案**:
  - `attractMobsToDecoy` の誘導対象を敵対モブ（`mob instanceof Enemy`、または現在ターゲットが `Player` の中立モブ）に限定し、PDC に `pet_owner` / `pet_id` を持つエンティティ、`Villager` / `WanderingTrader`、`Fox`（trusted あり）、ネクロミニオン等の味方召喚体を明示除外する。
  - `PotionListener` へ `EntityPortalEvent`（デコイならキャンセル）、`EntityDamageEvent`（デコイならキャンセル）、`EntityDeathEvent`（デコイなら `event.getDrops().clear()`）を追加し、装備複製とディメンション孤児化を 100% 封じる。

### [P1-6] `AlchemyCompanionBridge` の C2S 受信に権限・死亡/スペクテイター検証およびレート制限がなく TPS 低下（DoS）が可能

- **該当箇所**:
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCompanionBridge.java:142-235, 237-350`
- **再現条件**:
  1. `fugu.potions.use` 権限を持たないプレイヤー、死亡画面中のプレイヤー、またはスペクテイターモードのプレイヤーが `fugu:alchemy_c2s` パケットを送信すると、権限・生存・ゲームモード確認なしに `BREW_FUGU`/`BREW_VANILLA`/`STIR_NEARBY`/`REFUND_NEARBY` が実行される。
  2. クライアントが `OPEN`/`SELECT`/`SWITCH_TAB`/`TOGGLE_MINIGAME` を高頻度送信すると、1 パケットごとにメインスレッドで `describeNearby`（13×9×13 = 1,521 ブロック走査）＋全エントリ JSON 生成（`TOGGLE_MINIGAME` なら全プレイヤー YAML 直列化＋ディスク I/O）が走り、サーバー TPS を著しく低下させられる。
- **修正案**:
  - `onPluginMessageReceived` 先頭で `player.hasPermission("fugu.potions.use")` とプレイヤー単位レート制限（例：100ms 間隔、または 1 秒あたり最大 8〜10 回）を適用する。
  - `BREW_FUGU`/`BREW_VANILLA`/`STIR_NEARBY`/`REFUND_NEARBY` の実行前に `!player.isDead() && player.getGameMode() != GameMode.SPECTATOR` を検証する。

### [P1-7] Companion UI の手持ち直接調合（`BREW_FUGU` / `BREW_VANILLA`）がガラス瓶を一切消費せず、どこでも無限にガラス瓶を錬成できる

- **該当箇所**:
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCompanionBridge.java:237-350`
- **再現条件**:
  1. ガラス瓶 0 個・周囲に錬金釜や水源もない状態（ネザーやエンド戦闘中でも可）で `/alchemy` を開き、`通常醸造` → `弱体化のポーション`（必要素材：`fermented_spider_eye` 1 個のみ）または任意の Fugu ポーションを「手持ち素材で調合」する。
  2. `brewFuguFromInventory` / `brewVanillaFromInventory` は `Material.GLASS_BOTTLE` を確認も消費もせずポーション本体を付与する。飲めば空のガラス瓶が手元に残るため、ガラス瓶と水・燃料を一切使わずに無限生成でき、S2C に送っている `bottleCount` とも仕様が不整合になっている。
- **修正案**:
  - `BREW_FUGU` / `BREW_VANILLA` でも `Material.GLASS_BOTTLE` 1 個を必須消費素材に含める（`hasAllIngredients` 判定にも反映するか、UI 側に「ガラス瓶 1 本必要」と明示して消費する）。※「瓶不要で手持ち素材のみで直接調合可」とする場合は、バニラ弱体化等での瓶増殖許容可否をユーザー確認のうえ設計書へ明記すること。

---

## 4. 摘出事項（P2：エッジケース強化・UX・軽微な整合性）

### [P2-1] `feather_step` 一時氷床のピストン/爆発未保護および `ChunkUnloadEvent` 時の物理更新

- **該当箇所**: `fugu-potions/src/main/java/dev/fugu/potions/PotionSpecialEffects.java:449-457, 796-800`、`PotionListener.java:140-153`
- **内容**:
  - `tempIce` 上の `FROSTED_ICE` に対する `BlockPistonExtendEvent` / `BlockPistonRetractEvent` / `EntityExplodeEvent` / `BlockExplodeEvent` ガードがなく、ピストン押出しで移動先へ未追跡の氷（融解で新規水源化）を生みつつ元水源を消せる。爆発でも元水源が消失する。
  - `onChunkUnload` → `restoreWater` で `block.setType(Material.WATER, true)`（`applyPhysics = true`）を呼んでおり、チャンク境界では隣接チャンクの再ロードを誘発する恐れがある。
- **修正案**: `tempIce` 座標へのピストン移動をキャンセル、爆発リストから除外して即 `WATER` 復元する。また `onChunkUnload` からの復元は `applyPhysics = false` とする。

### [P2-2] `EntityChangeBlockEvent` 未監視による専用釜の孤児登録＆破壊→再設置での無限満水

- **該当箇所**: `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:311-341`、`AlchemyCauldronListener.java:97-112`
- **内容**:
  - ウィザー等の `EntityChangeBlockEvent` で登録済み専用釜が壊された場合、`cauldronStore` に座標が残り、同座標へ通常大釜を置いて壊すと専用釜アイテムを複製できる。
  - 専用釜を設置すると毎回満水（level 3）になるため、空になった後に破壊→再設置を繰り返せば水バケツなし・ネザー内でも無限に満水化＆水入り瓶汲み取りが可能。
- **修正案**: `EntityChangeBlockEvent` で `handleBlockRemoved` を呼ぶ。また専用釜アイテムに水位を保存するか、ネザーでは空大釜設置とするなど仕様を整理する。

### [P2-3] `AlchemyCompanionBridge.tickOpenSessions` が直前の `notice` を 1 秒未満で上書き消去する

- **該当箇所**: `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCompanionBridge.java:352-365`
- **内容**: 20 tick 周期の自動更新が毎回 `sendSnapshot(player, session, "")` を送るため、調合成功・濃縮・素材不足等の `notice` 表示が最短 50ms〜1 秒で消えて読めない。
- **修正案**: `UiSession` に `lastNotice` と `noticeUntilMs`（例：4,000ms）を保持し、期限内は `tickOpenSessions` でもその `lastNotice` を再送する。

### [P2-4] `AlchemyCauldronManager` の 3 点の細部不整合（`onEntitiesLoad` Y 座標ズレ・PDC 名前空間・攪拌距離未検証）

- **該当箇所**: `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:111-112, 250-263, 404-418, 567-572, 607-608, 1185`
- **内容**:
  1. `TextDisplay` は `key.y() + 1.48` にあるため、`onEntitiesLoad`（L412）の `loc.getBlockY()` は `key.y() + 1` となり `pots.get(key)` と一致しない（せっかく PDC へ保存した `refKey` を使っていない）。
  2. `fxKey` が `new NamespacedKey(plugin, "cauldron_fx")` → `fugupotions:cauldron_fx` となっており、設計書および `PotionItems`/`PotionSpecialEffects` の `fugu_potions:*` と名前空間が不統一。
  3. `handleStirAirOrBlockClick` / `registerStirClick` に釜との同ワールド・距離検証がなく、別ワールド移動後もクリックで攪拌が進行して `player.getWorld()` の釜座標へパーティクルを出してしまう。また `tickStirring` で `owner.isDead()` を確認していない。
- **修正案**: `onEntitiesLoad` は `refKey` をパースして照合、`fxKey`/`refKey` の名前空間を設計書通り `fugu_potions:*` に統一、攪拌クリックと `tickStirring` に同ワールド＆距離（例：8m 以内）＆生存チェックを追加する。

### [P2-5] ワイヤープロトコル細部（`shopPrice` 型・厳格 UTF-8・`JsonParser` 制御文字・ベース瓶のみ投入時の UI 状態）

- **該当箇所**:
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyWireCodec.java:59, 262, 620-632`
  - `fugu-companion-client/src/main/java/dev/fugu/companion/client/alchemy/AlchemyProtocolCodec.java:140, 279-291, 528-550`
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:444-450`
- **内容**:
  - 全 JSON キー名・マジック・バージョン・上限・アクション/タブ/修飾子セットは完全一致している。
  - ただし `FuguEntry.shopPrice` がサーバー `long`／クライアント `int`（`> Integer.MAX_VALUE` でクライアント例外）、サーバー側 `unwrapFrame`（L262）が不正 UTF-8 を置換許容、サーバー `JsonParser`（L624-631）が `\u+001` や未エスケープ制御文字 `< 0x20` を許容している点がクライアント側と微小に異なる。
  - また、ベース瓶だけ投入して素材が 0 個のとき `cauldronIngredients` が空のため、クライアント UI の返却ボタンが押せない（`FuguAlchemyScreen.java:396`）。
- **修正案**: サーバー側 `shopPrice` を `int` 範囲へクランプし、`decodeUtf8Strict` と 4 桁 16 進数＆制御文字拒否をクライアント側 `AlchemyProtocolCodec` に揃える。

### [P2-6] その他の軽微バグ・運用耐性

- **`PotionService.clearKind` の無条件 FOV リセット**（`PotionService.java:124-126`）: `wasActive == false` でも `PotionLogic.fov(kind)` なら `resetFov(player)` を呼んでしまい、発動中の反対側 FOV（`FOV_WIDE`↔`FOV_NARROW`）を誤解除する。`if (wasActive && PotionLogic.fov(kind))` に限定すべき。
- **`DECOY_CLONE` の持続時間（30s）と実効時間（5s）の乖離**（`PotionLogic.java:115`, `PotionSpecialEffects.java:69-70`）: デコイと透明化は 5 秒で終了するのに状態表示だけ 30 秒残り、濃縮（39s）にしても 5 秒のままで濃縮の恩恵がない。
- **`lastBrewerByStand` の未掃除**（`AlchemyCauldronListener.java:37`）: 醸造台破壊・アンロード時に除去されず無制限に増える（上限サイズ付き LRU 化または破壊時除去を推奨）。
- **破損 YAML 読込時のバックアップ欠如**（`AlchemyProgressStore.java:156-158`, `AlchemyCauldronStore.java:91-93`）: 破損時に空マップのまま次回保存でファイル全体を上書きしてしまうため、読込失敗時は `.corrupt-<epoch>.bak` へ退避する。
- **`BREW_VANILLA` のランクアップ通知漏れ**（`AlchemyCompanionBridge.java:348`）: `recordVanillaBrew` の戻り値でランクアップ通知・効果音を出していない。

---

## 5. 合格確認済み項目（問題なし）

- **既存 13 種互換＆薬屋リラ自動連携**: `PotionKind` 0..12 順序、既定価格・秒数・醸造台 1 素材レシピ、`PotionItemService` インターフェース、`VillagerTradeGui` のページング自動対応、`TraderSellService` の転売拒否（濃縮品含む）すべて正常。
- **旧 `config.yml` フォールバック**: 新 10 種キーや `double-xp-extra-cap` が未記載の既存本番 `config.yml` でも `PotionTuning` / `PotionCatalog` が安全な既定値へフォールバックすることを確認。
- **`PotionAttributes` 11 修飾子＆リーチ安全**: 既存 5＋新規 6＝全 11 キーが期限切れ・牛乳・死亡・ログアウト・ログイン・リスポーン・`onDisable()` で完全除去され、`ENTITY_INTERACTION_RANGE` は一切変更していない。
- **`B-185`（料理鍋）完全非競合**: `CAMPFIRE` / `SOUL_CAMPFIRE` 直上の大釜は `isAlchemyCauldron`・設置ガード・ドロップ吸収・UI 近傍検索のすべてから確実に除外されている。
- **`AlchemyEconomyBridge` 定数プール隔離**: `FuguCore` / `fugu-core-api` / `fugu-contracts` 参照はすべて `CoreAccessor` 内部クラスへ完全隔離され、`plugin.yml` も `softdepend: [FuguCore]` となっており `FuguCore` 不在でも `LinkageError` なく起動可能。
- **ワイヤープロトコル主要契約一致**: `fugu:alchemy_s2c`（`FAL1` v1・262,144B）と `fugu:alchemy_c2s`（`FAK1` v1・4,096B）のヘッダ・全 JSON キー名・アクション/タブ/修飾子セットはサーバー・クライアント間で一致。

---

VERDICT: FAIL (P0=4, P1=7, P2=6)

---

## 6. Round 2 独立再監査結果（2026-12-06）

- **再監査担当**: 独立コードパトロール A 班（サーバー側：`fugu-potions`・全面再検証）
- **ビルド・テスト実測**:
  - `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-potions:compileJava :fugu-potions:test --rerun-tasks --no-daemon --warning-mode=all` および `:fugu-potions:jar` → **`BUILD SUCCESSFUL`**。
  - 単体テスト **6 スイート全 45 件 PASS**（failures=0, errors=0, skipped=0：`AlchemyEngineTest` 10 / `PotionLogicTest` 15 / `PotionSpecialEffectsLogicTest` 8 / `PotionOfferTest` 6 / `PotionTuningTest` 4 / `PotionTextsTest` 2）。
  - `AlchemyCauldronManager.java` に `[removal]` コンパイラ警告 4 件を確認（下記 R2-P2-1 にてバイトコード実測込みで評価）。
- **対向モジュール突合**:
  - クライアント側（H3 R1 修正済み・Patrol-B R2 PASS 済み）：`AlchemyProtocolCodec.java`・`AlchemySnapshot.java`・`AlchemyAction.java`・`AlchemyClientState.java`・`AlchemyNetworking.java`・`FuguAlchemyScreen.java`・`AlchemyUiBotScenario.java` と全フィールド・挙動を突合済み。
  - 他サーバープラグイン PDC 突合：`fugu-player-ux`（`PetGearKeys.java:44` / `PetTargetGuard.java:13` の `fuguplayerux:pet_owner`）・`fugu-combat`（`NecroMinionManager.java:78` の `necro_minion_owner`）と完全一致を確認。

### 6.1 Round 1 摘出 17 件の修正検証

| ID | 判定 | 実コード検証内容（該当箇所） |
|---|---|---|
| **P0-1** | **解消** | `AlchemyCauldronManager.isPlainAlchemyIngredient`（L174-217）・`isPlainVanillaPotionBottle`（L219-239）・`isPlainGlassBottle`（L1656-1675）・`AlchemyRecipeCatalog.PlainItemCheck` / `isDisallowedMaterialKey`（L183-243）でエンチャント・カスタム名/Lore・PDC・損傷・コンテナ・装備/ツール・バケツ類を網羅遮断（バニラ必須の無傷素 `turtle_helmet` および全 42 種レシピ素材は通過を確認）。`scanNearbyDroppedItems` を完全撤去し `scanTrackedDrops`（`PlayerDropItemEvent` 登録・`throwerUuid != null` かつ所有者一致）のみ吸収。`AlchemyCompanionBridge`（L586-692）もカウント・消費の全箇所でプレーン検査を強制。（※`PotionMeta#hasCustomName()` 等の細部は R2-P2-1） |
| **P0-2** | **解消** | `AlchemyCauldronListener` を `onInteractAir`（L64-76、`ignoreCancelled = false`、右クリックは `EquipmentSlot.HAND` 限定）と `onInteractBlock`（L78-112、`ignoreCancelled = true`、`useInteractedBlock() != DENY`）へ分離。空中・ブロック双方の攪拌クリックが実 Paper で発火し、オフハンド二重発火も `handleRightClick` L283-285 で遮断されていることを確認。 |
| **P0-3** | **解消** | `AlchemyCauldronListener.onChunkUnload`（L194-197）→ `manager.onChunkUnload(chunk)`（L513-529）でアンロード対象チャンク内ポットを即精算。さらに `shutdown()`（L136-152）は `refundAndClearPot(..., forceChunkLoad = true)`（L1423-1428）で未ロードチャンクも強制ロードして返却/ドロップしゼロロストを担保。 |
| **P0-4** | **解消** | `AlchemyProgressStore.needsCompletionReward`（L246-257）、`AlchemyEconomyBridge` の `IN_FLIGHT` 重複抑止（L20, L41-61, L130）＋`onConfirmedAnyThread`（L123-125）＋`replay` 時チャット抑止（L671-674）を実装。`PlayerJoinEvent`（`AlchemyCauldronListener.java:186`）・`/alchemy`（`AlchemyCommand.java:59`）・`openScreen`（`AlchemyCompanionBridge.java:122`）・C2S `OPEN`（L204）・`recordBrewDiscovery`（`AlchemyCauldronManager.java:653-655`）の全経路から自動再試行。`onDisable` 直前の非同期完了時も冪等キー `b187_alchemy_complete:<uuid>` により次回ログイン時に二重支給・二重通知なしで確定する設計を確認。 |
| **P1-1** | **解消** | `handleRightClick`・`handleShiftLeftClick`・`startStirring`・`stirNearbyFromUi`・`refundNearbyFromUi`・`tryInsertHeldItem`・`tryAbsorbDroppedItem` に `isOwnerOrFree`（L1506-1508）または `ownerUuid` 一致ガードを適用。`handleBlockRemoved`（L454-483）は `preferredRecipient = null` とし常に `pot.ownerUuid()`（不在時は自然ドロップ）へ返却。すべての完了・返却経路で `pots` からの除去が先行し再利用レースもなし。 |
| **P1-2** | **解消** | `AlchemyProgressStore` / `AlchemyCauldronStore` 双方へ専用 `ioLock`（`lock` と非ネストでデッドロック不可）・一意一時ファイル名 `.<uuid8>.tmp`（`AlchemyProgressStore.java:361`）・`synchronized(lock)` 内 `scheduleSave`（`RejectedExecutionException` 防止）・`shutdown()` 時の `closed = true → writeExecutor.shutdown() → awaitTermination(3s) → saveSync()` を実装。`seq <= writtenSeq` を `ioLock` 内で直列化しており巻き戻し不可。`AlchemyEngineTest` の 4 スレッド並行試験（80 回書込）も PASS。 |
| **P1-3** | **解消** | `AlchemyCauldronListener.onBrewComplete`（L236-248）で `host.kindOf(before) != null` の既存 Fugu ポーション枠をスキップし、`recordedInCycle` により 1 サイクル同一種重複計上も抑止。 |
| **P1-4** | **解消** | `AlchemyRecipeCatalog.corruptType`（L643）へ `LONG_POISON -> HARMING` を追加。`matchPot`（L334-376）で非闇鍋 Fugu → 非闇鍋 trailing mod → `resolveVanillaChain` → 明示 `MYSTERY_BREW` → 3 素材フォールバックの順に評価し、`canInsertIngredient`（L1054-1072）は投入後シミュレーションが `BLOCKED_FUGU_MODIFIER` の場合のみ拒否するため、`dragon_breath` 先入れを含む順序非依存のバニラ残留醸造が全パターン成立（非闇鍋 Fugu 22 種とバニラ 19 種の衝突なしも全件確認）。 |
| **P1-5** | **解消** | `PotionSpecialEffects.isDecoyTauntTarget`（L791-837）で `mob instanceof Enemy` を必須化し、ボス（`BossSignals.isAnyBoss`）・テイム済・`AbstractVillager`・ペット/村人 `EntityType`・PDC キー（`fuguplayerux` / `pet_owner` / `pet_id` / `pet_*` / `necro_minion` / `minion_owner`）を除外。`PotionListener`（L186-213）へ `onDecoyDamage` / `onDecoyPortal` / `onDecoyDeath`（ドロップ＆XP 全消去）を追加し複製・孤児化を封止。 |
| **P1-6** | **解消** | `AlchemyCompanionBridge`（L41-45, L119, L158-199, L267-302, L355-358, L542-547）で `fugu.potions.use` 権限チェック、`canUsePhysicalOrCraftAction`（オンライン・生存・非スペクテイター）、レート制限（通常 150ms / 変更系 350ms、`CLOSE` 免除）、`describeNearby` キャッシュ（TTL 800ms、状態変化時に即時無効化）を実装。 |
| **P1-7** | **解消** | `brewFuguFromInventory` / `brewVanillaFromInventory`（`AlchemyCompanionBridge.java:323-338, 401-416`）で非クリエイティブ時に素の `GLASS_BOTTLE` 1 本を必須化・原子的消費。`buildSnapshot`（L485-527）の `hasAllIngredients` にも `hasBottleOrCreative` を反映。 |
| **P2-1** | **解消** | `PotionListener`（L166-184）と `PotionSpecialEffects`（L455-497）に `tempIce` のピストン伸縮キャンセル・ブロック/エンティティ爆発リスト除外＋復元を追加し、`onChunkUnload` は `applyPhysics = false` で水源復元。 |
| **P2-2** | **解消** | `AlchemyCauldronListener.onEntityChangeBlock`（L143-152）で `isAlchemyStationBlock` に対し `handleBlockRemoved` を実行（専用釜はキャンセル＋`AIR` 置換）。専用釜アイテム PDC `fugu_potions:cauldron_water`（L80-81, L413, L467, L477, L1531-1560）で破壊時水位（0..3）を保存・再設置時に復元するため、空釜の破壊→再設置による無限満水化（ネザー含む）は不能（新品クラフト品のみ初期水位 3・空回収品は PDC=0 のため新品スタックとも合流不可）。 |
| **P2-3** | **解消** | `AlchemyCompanionBridge.UiSession`（L44, L55-56, L451-468）で `lastNotice` / `noticeUntilMs`（4,000ms TTL）を保持し、20 tick 周期更新での誤消去を解消。 |
| **P2-4** | **解消** | `FX_KEY`/`REF_KEY`/`WATER_LEVEL_KEY` を `fugu_potions:*` 名前空間に統一（L76-81）、`onEntitiesLoad`（L531-544）で `resolveRefKey`（L1474-1494、右端コロン逆順パース）を参照、`isWithinStirRange`（L1510-1519、同ワールド 8m 以内）および `owner.isDead()` 検証（L753-760, L784）を実装。 |
| **P2-5** | **解消** | `AlchemyWireCodec` と `AlchemyProtocolCodec` で全 25/15/8/5/4 JSON キー・11 アクション・4 タブ・5 修飾子・`shopPrice`（クライアント `long` 化＋サーバー `[0, Integer.MAX_VALUE]` クランプ）・厳格 UTF-8・`\uXXXX` 4 桁 16 進数検証・制御文字 `< 0x20` 拒否が完全一致。`describeNearby`（L570-575）はベース瓶のみ投入時も非空リストを返し、クライアント `resolveItemStack` の `GLASS_BOTTLE` フォールバック＋返却ボタン活性で正常動作。 |
| **P2-6** | **解消** | `PotionService.clearKind` の `wasActive && PotionLogic.fov(kind)` 条件化（L128-130）、`lastBrewerByStand` の 512 件上限 LRU＋破壊時除去（`AlchemyCauldronListener.java:43-53, 134-137`）、両ストア破損時 `.corrupt-<epoch>.bak` 退避（単体テスト検証済）、`BREW_VANILLA` のランクアップ通知＆SE（`AlchemyCompanionBridge.java:430-435`）をすべて確認。（※`DECOY_CLONE` の 30s 追跡 / 5s 透明＋デコイは承認済み計画書 §2.1 準拠） |

### 6.2 サーバー ↔ クライアント（H3 R1 修正済・Patrol-B R2 PASS 済）ワイヤー＆挙動整合

- **ワイヤー完全一致**: `fugu:alchemy_s2c`（`FAL1` v1・262,144B）と `fugu:alchemy_c2s`（`FAK1` v1・4,096B）のヘッダ・全キー・`long shopPrice`・厳格 UTF-8/制御文字検証が `AlchemyWireCodec` ↔ `AlchemyProtocolCodec` で 100% 一致。
- **瓶消費＆`hasAllIngredients` 整合**: サーバー `AlchemyCompanionBridge.buildSnapshot` が非クリエイティブ時の素 `GLASS_BOTTLE >= 1` を `hasAllIngredients` へ織り込み、`FuguAlchemyScreen` の `DEX` ボタン活性・`VANILLA` の `hasEffectiveVanillaIngredients`（L1842 で `v.hasAllIngredients()` 事前検証）・左ヘッダ `瓶×N` 表示と矛盾なし。
- **物理釜 `useItemOn` 投入整合**: `AlchemyUiBotScenario`（L255-303）が `/give` の素 `redstone_block` / `iron_ingot` を `magma_block`＋`water_cauldron[level=3]` へ `useItemOn(MAIN_HAND, Direction.UP)` で投入 → サーバー `onInteractBlock` → `handleRightClick` → `tryInsertHeldItem` が受理し `ItemDisplay`×2＋`TextDisplay`×1 を生成、`CAULDRON` タブの `hasNearbyCauldron=true`・`cauldronIngredients.size()==2` と完全一致。
- **レート制限＆デバウンス整合**: サーバー側 `NORMAL_PACKET_MIN_MS = 150ms` / `MUTATE_PACKET_MIN_MS = 350ms`（`CLOSE` 免除）に対し、クライアント `FuguAlchemyScreen` は 300ms デバウンス＋`CLOSE` 抑制窓 900ms＋`pendingTab` 1.5s 保護、`AlchemyUiBotScenario` はタブ切替間隔 ≥ 450ms（かつ初回 `/alchemy` はコマンド直呼びで C2S 制限外）のため競合なし。

### 6.3 Round 2 残余・新規軽微事項（P0=0, P1=0, P2=2）

#### [R2-P2-1] `AlchemyCauldronManager` の Paper 26.2 `[removal]` 警告 4 件と `isPlainVanillaPotionBottle` の `PotionMeta` 判定細部

- **該当箇所**: `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:205, 229, 231, 1668`
- **内容**:
  - コンパイル時に `ItemMeta.hasLocalizedName()`（L205, L231, L1668）および `PotionMeta.hasCustomName()`（L229）の計 4 件の `[removal]` 警告が出ている。
  - Paper `26.2.build.87-stable` の `PotionMeta` を `javap -c -v` で実測確認したところ、`PotionMeta#hasCustomName()` は `@Deprecated(forRemoval = true, since = "1.21.4")` の `default` メソッドで `hasCustomPotionName()` に委譲しており、`ItemMeta#hasCustomName()`（金床等の表示名）をシャドーイングしている。Fugu ポーションは `host.kindOf(stack) != null` で先に遮断され、他プラグインのカスタムポーションも PDC・Lore・カスタム効果・`item_name`・`custom_model_data`・`item_model`・属性で遮断されるため実害は極めて限定的だが、金床リネームのみ／カスタム色／エンチャント／光沢上書きのみのバニラポーションまで確実に弾くため、`isPlainVanillaPotionBottle` は `meta.customName() == null && !meta.hasCustomPotionName() && !meta.hasEnchants() && !meta.hasColor() && !meta.isUnbreakable() && !meta.hasEnchantmentGlintOverride()` とし、`hasLocalizedName()` 3 箇所も除去することを推奨する。

#### [R2-P2-2] `AlchemyCauldronManager.stirNearbyFromUi` が未完成・拒否・無効種返却時にも「自動攪拌で錬金を完了しました！」と誤通知する

- **該当箇所**: `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java:611-615, 833-850, 884-888`
- **内容**:
  - `stirNearbyFromUi` は `startStirring(player, block, key, pot)` 実行後、`pot.isStirring()` が `false` なら無条件で `UiActionResult(true, "自動攪拌で錬金を完了しました！")` を返している。
  - しかし `startStirring` が `INCOMPLETE`（素材 1 個やベース瓶のみ投入時）・`BLOCKED_FUGU_MODIFIER`・`EMPTY` で早期リターンした場合や、自動攪拌で `completePot` が無効化ポーション（L884-888）を返却終了した場合も `pot.isStirring()` は `false` のままである。特に `describeNearby`（L570-575）がベース瓶のみでも `cauldronIngredients` を非空にするため、UI の「かき混ぜ」ボタンが押下可能になり、押すと未完成にもかかわらず完了メッセージが通知帯に出る。実アイテムの消失・複製は起きないが、`startStirring` から結果種別と理由メッセージを返し UI 通知を正確に一致させることを推奨する。

---

VERDICT: PASS (P0=0, P1=0, P2=2)

---

## 7. Round 2.5 Visual QA 差分独立監査（Delta パトロール・2026-12-06）

- **監査対象（コード無編集）**: Visual QA 指摘解消で追加修正された 4 ファイル（`PotionSpecialEffects.java` / `AlchemyCauldronManager.java` / `FuguAlchemyScreen.java` / `AlchemyUiBotScenario.java`）および関連テスト・本番 JAR。
- **検証実行**:
  - `:fugu-potions:test :fugu-companion-client:test :fugu-companion-fabric:test --rerun-tasks --no-daemon` — **BUILD SUCCESSFUL**（全テスト PASS）。
  - `:fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --no-daemon` 後、`FuguCompanion-0.1.6-S9.jar`（355 エントリ）を `jar tf` 再検査 — **`BOT_HITS=0`**（`clientBot` 完全非混入）。
  - 対象 4 ファイルでサロゲート文字（非 BMP 絵文字）**0 件**、`FuguAlchemyScreen.java` で内部バッチ ID（`B-185`/`B-187`）露出 **0 件**を確認。

### 7.1 ファイル別チェック結果

| 対象ファイル | 判定 | 確認内容 |
|---|---|---|
| `PotionSpecialEffects.java` | **PASS** | `needsDecoyHeadFallback`＋`copyEquipment`（L914-939）の `PLAYER_HEAD`（`SkullMeta#setOwningPlayer(player)`・Paper 26.2 非推奨なし）フォールバックは、`spawnDecoy` pre-spawn 内の `setPersistent(false)`・`setInvulnerable(true)`・`setCanPickupItems(false)`・全 6 スロット `addDisabledSlots`・`DECOY_OWNER_KEY` 付与、`PotionListener` の `LOWEST` キャンセル（操作/ダメージ/ポータル）＆`EntityDeathEvent` ドロップ全消去、`entity.remove()` 破棄により頭アイテム複製・奪取経路ゼロ。`rainbow_aura`（L83-94, L320-323, L358-366, L709-736）は 4 tick 周期（5 回/秒）×4 色×3 粒＝**60 粒/秒（20 パケット/秒/対象者）**で負荷適正、`Math.floorMod` と `backDir.lengthSquared() > 1.0e-6d` フォールバックにより真上/真下・負ステップ・NPE 安全。 |
| `AlchemyCauldronManager.java` | **PASS** | 待機中粒子は投入済みポットが 4 tick 周期（20 粒/回＝100 粒/秒、L714 で `isChunkLoaded` ガード済）、空の設置済み専用釜（`spawnIdlePlacedCauldronParticles` L767-786）が 12 tick 周期（4 粒/回≈6.7 粒/秒、L775 で `isChunkLoaded` ガード済・`cauldronStore.all()` スナップショットで `ioLock` 非競合）で負荷・チャンク安全性ともに問題なし。`ItemDisplay`（`y+1.16±0.04`・scale `0.46f`・傾き `-15°`）と `TextDisplay`（`y+1.42`・scale `0.58f`）は全生成で `setPersistent(false)`＋`FX_KEY`/`REF_KEY` を付与し、完了/返却/切断/アンロード/再ロード/起動終了で確実に解放。`startStirring`→`stirNearbyFromUi` の `UiActionResult` 返却（L620, L889-929）で R2 指摘 `R2-P2-2` を解消済み（※既知の `R2-P2-1` `[removal]` 警告 4 件は今回の差分外で継続）。 |
| `FuguAlchemyScreen.java` | **PASS**（P2×1） | `drawWrappedLines`（L810-828）は `renderLeftRecipeCard` の `enableScissor`＋`try/finally` 内かつ null/幅/行数ガード完備で `320×200`〜`1920×1080` 全解像度で溢れ・NPE ゼロ。`ACTION_DEBOUNCE_NANOS = 360ms`（L62）でサーバー `350ms` 制限と整合（Patrol-B `R2-P2-2` 解消）。`B-185` 撤去（L1342）・`濃縮率` 統一（L712, L1369）・暗石ボタン `drawMiniDarkStoneButton`（L1916-1935、WCAG AA ≥ 4.5:1・非ネオン・最小 `rowH=22` 収容）＋`muteRibbonArgb` ともに回帰なし。`bottleCount == 0` 時の `瓶不足` 文言のみ軽微残余あり（下記 `R2.5-P2-1`）。 |
| `AlchemyUiBotScenario.java` | **PASS** | `DISCOVER_BREWS` 4 種の付与素材が `AlchemyRecipeCatalog` と一致、C2S 送信間隔 `tickWait=10`（500ms ≥ 350ms）、カーソル退避・チャット消去・俯角撮影（距離 2.82m）・`WORLD_EFFECTS_WALK` の `keyUp`/`keyUse` 確実解放（`tickCleanup`/`failAndStop` 含む）・`decoy_clone` 寿命内（約 23 tick ≪ 100 tick）撮影まで破綻なし。本番 JAR 非混入 `BOT_HITS=0` を再確認。 |

### 7.2 Round 2.5 検出事項（P0=0, P1=0, P2=1）

#### [R2.5-P2-1] サバイバル `bottleCount == 0` 時の「瓶不足」／「×瓶不足」分岐がサーバー側 `hasAllIngredients` の畳み込みにより実機で到達不能

- **該当箇所**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/alchemy/FuguAlchemyScreen.java:486-507, 847, 887-891, 909-917, 1853-1868, 1994-1997`（対向: `AlchemyCompanionBridge.java:485-486, 496, 517`）
- **内容**: `resolveBrewButtonLabel` は `!hasMats` を `missingBottle` より先に判定し、`renderIngredientIconsRow`（L847, L887-891）も `!hasAll` を先に判定している。一方サーバー側 `AlchemyCompanionBridge.buildSnapshot`（L486, L496, L517）が `hasAll = hasBottleOrCreative && hasMaterialsFromMap(...)` として送信するため、サバイバルで `bottleCount == 0` のときは素材が揃っていても `f.hasAllIngredients()` / `v.hasAllIngredients()` が常に `false` となり、実機では `"瓶不足"` / `"×瓶不足"` / `"× ガラス瓶×1 が必要です"` に到達せず `"素材不足"` / `"×不足"` が表示される（単体テストは `(true, true, true, true)` を直渡ししているため検知されない）。なおボタン無効化・赤字 `瓶×0` ヘッダ・素材ツールチップの赤字 `· ガラス瓶 ×1` 追記・ホバー時の `ガラス瓶×1 が必要` 表示は正常動作し、誤調合・クラッシュ等の回帰はないため P2（非ブロッカー）。
- **推奨改善**: サーバー側 `hasAllIngredients` を純粋な素材有無のみとするか（クライアントは既に `needsGlassBottle()` でボタン活性・送信を抑止しサーバーも調合時に瓶必須検査済み）、`missingBottle` 時にクライアント手持ち素材を照合して「素材不足」と「瓶不足」を正確に切り分ける。あわせて `formatCauldronSummaryLine`（L1896-1904）で空釜の `previewName == "待機中"` をそのまま「完成予定: 待機中」と出さないよう調整するとさらに自然。

---

VERDICT: PASS (P0=0, P1=0, P2=1)

# B-169 独立パトロール監査報告（サーバー側: `fugu-player-ux` / `fugu-combat`）

- **実施日**: 2026-12-06
- **担当**: 独立パトロール監査官 A（Gemini 4 Neon XHigh・Read-Only）
- **対象ブランチ / worktree**: `feat/b169-pet-reborn`（`C:\Users\12100f\.local\share\opencode\worktree\779a04\b169-pet-reborn`）
- **照合仕様**: `docs/batches/B-169-PET-REBORN-RPG-AND-COMPANION-UI.md`
- **総合判定**: **FAIL**

---

## エグゼクティブサマリー

| 領域 | P0（ブロッカー） | P1（重大） | P2（軽微） | 判定 |
|---|---:|---:|---:|---|
| 1. アイテム増殖・消失・永続化安全性（`fugu-player-ux`） | 3 | 3 | 1 | **FAIL** |
| 2. 戦闘計算・二重適用・B-160・絆＆6種族パッシブ（`fugu-player-ux`） | 0 | 2 | 2 | **FAIL** |
| 3. 契約・見た目・TP同行・結晶・権限（`fugu-player-ux`） | 0 | 4 | 2 | **FAIL** |
| 4. ペット誤爆防止（`fugu-combat` 全スキル・反応・ミニオン） | 0 | 0 | 0 | **PASS** |
| **合計** | **3** | **9** | **5** | **FAIL** |

### 実施した静的・実走検証

| 検証項目 | コマンド / 手法 | 結果 |
|---|---|---|
| 単体テスト実行 | `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-player-ux:test :fugu-combat:test --no-daemon` | **PASS**（ビルド＆全単体テスト成功） |
| Paper 26.2 バイトコード照合 | `javap -c -p`（`CraftPlayer.teleport0`, `CraftWorld.addEntityToWorld`, `LivingEntity.setAbsorptionAmount`, `Fox.createAttributes`, `Mob.doHurtTarget`） | **実施済み**（`P0-3`, `P1-1`, `P1-2`, `P1-3` の実機挙動を確定） |
| `fugu-combat` 全攻撃・対象経路網羅監査 | `.damage(`, `getNearbyEntities`, `rayTraceEntities`, `setTarget`, `addPotionEffect`, `setFireTicks`, `setVelocity` 全箇所精査 | **PASS**（バイパス 0 件） |
| 保護ファイル未変更確認 | `git status --short` | **OK**（監査官によるソース改変なし） |

---

## P0 指摘（3 件：リリース不可・増殖／消失ブロッカー）

### [P0-1] 装備 GUI 開放中の `releasePet` による 100% 再現可能な装備アイテム増殖（2 倍 Dupe）

- **場所**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:645-695`（`releasePet`）
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetCompanionBridge.java:320-355, 453-463`（`onPluginMessageReceived` / `TYPE_RELEASE_PET`）
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetGearListener.java:718-731`（`livePet` の所有権再検証欠如）
- **原因**:
  1. `PetRpgService.releasePet`（662-691 行目）は `gearStore.takeAll(entity)` → `giveOrDropList(owner, gear)` でペット PDC の全 4 装備を即座に飼い主へ返却するが、**該当 `petId` の `PetGearGui` セッションが開いているか確認・強制クローズ・GUI スロット消去を行わない**。
  2. `PetCompanionBridge.onPluginMessageReceived`（321-355 行目）は、プレイヤーがチェスト GUI（`PetGearGui`）を開いているか、また Companion 端末セッションが開いているか（`sessions.containsKey`）を検証せず、`sessions.computeIfAbsent` で `TYPE_RELEASE_PET` を無条件に受理する。
  3. Mod 改変なしの通常プレイでも、2 人信頼済みの狐（`Fox`）は `PetOwnership.isOwnedBy` が第 2 信頼プレイヤーにも `true` を返すため、B が `PetGearGui` を開いている間に A（`resolveOwner`）が Companion 端末から手放すことで同様に成立する。
  4. `releasePet` によって懐き解除・PDC 消去された後も、開いたままの `PetGearGui` でアイテムを取り出す際に呼ばれる `PetGearListener.livePet`（718-731 行目）は距離と生存しか見ず**所有権を再検証しない**ため、同一装備 4 枠をそのまま取り出せる（GUI を閉じるだけでも `onClose` → `persistTo` で解放済み個体へ書き戻される）。
- **再現手順**:
  1. 防具 3 枠＋武器 1 枠を装備させた狼の `PetGearGui` を開く。
  2. `PetGearGui` を開いたまま `fugu:pet_c2s` で `RELEASE_PET` を送信する（または 2 人信頼狐で別プレイヤーが Companion UI から手放す）。
  3. `releasePet` から全 4 装備がインベントリに返却され、さらに開いたままの `PetGearGui` からも同じ 4 装備を取り出せる（2 倍増殖）。
- **修正方針**:
  1. `PetRpgService.releasePet` に `PetGearGui`（またはクローズ用コールバック）を連携し、生体ペットを手放す前に開いている `PetGearGui` セッションがあれば `gui.clearGear(holder.inventory())`・`holder.suppressSave = true`・ビューア強制クローズを完了させる（または GUI 開放中は手放しを拒否する）。
  2. `PetCompanionBridge.handleAction` は `sessions.get(playerId)` が `open == true` でないアクション（`CLOSE` 除く）および `player.getOpenInventory().getTopInventory().getHolder()` が `PetGearGui.Holder` / `PetHubGui.Holder` の間の状態変更を拒否する。
  3. `PetGearListener.livePet` で `PetOwnership.isOwnedBy(pet, player.getUniqueId(), keys.petOwner)` を毎回再検証する。

---

### [P0-2] 装備 GUI 開放中に未登録ペット（上限 12 匹超過）が死亡すると全 4 装備が完全消失する

- **場所**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetGearListener.java:237-281, 665-680`（`onDeath` / `takeGear`）
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:980-1000`（`handlePetDeath`）
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetInteractListener.java:101-104`（上限超過時でも GUI 開放）
- **原因**:
  1. バニラの懐かせ（狼・猫・オウム・狐）は 12 匹上限で制限されないため、12 匹登録済みのプレイヤーが 13 匹目を懐かせて Shift+素手右クリックすると、`PetInteractListener:102` が `ensureRegistered` の `null` を無視して `PetGearGui` を開き、装備 4 枠を装着できる。
  2. そのペットが **`PetGearGui` を開いたまま死亡**すると、`PetGearListener.onDeath`（248-256 行目）が `holder.inventory()` から装備をエクスポートして `store.write(entity, exported.gear())` へ保存した直後、**252 行目で `gui.clearGear(holder.inventory())` を実行して GUI 内スロットを空にする**。
  3. 続く 257 行目で `rpgService.handlePetDeath(event)` を呼ぶが、`PetRpgService.java:996-999` は `ensureRegistered` が 12 匹上限により `null` を返すため **`false` を返す**（なお 989 行目で先に `deathProcessed.add(petId)` も実行済み）。
  4. `false` を受けてフォールバックした `PetGearListener.onDeath:267` は `takeGear(entity, holder)` を呼ぶが、`takeGear`（667-679 行目）はローカル変数 `holder != null && holder.inventory() != null` 分岐に入り、**先ほど 252 行目で空にした `holder.inventory()` から空リストを取得し、さらに 678 行目の `store.clear(entity)` で PDC に退避したばかりの装備も全消去する**。
  5. 結果として、魂の控えにも保存されず、ワールドにも 1 個もドロップせず、**全装備が永久消失する**。
- **修正方針**:
  1. `PetGearListener.onDeath` で 248-256 行目の退避・クローズ後に `handlePetDeath` が `false` を返した場合は、`takeGear(entity, null)`（＝`store.takeAll(entity)`）から読み出すか、退避済み `exported.gear()` をそのままフォールバックドロップに使用する。
  2. `PetRpgService.handlePetDeath` では `record != null` 確認後に `deathProcessed.add(petId)` を行う。

---

### [P0-3] `revivePet` の結晶先消費とスポーン成功未検証により、スポーン拒否時に結晶・ペット・全保管装備が永久消失する

- **場所**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:549-624`（`revivePet`）
- **原因（Paper 26.2 `CraftWorld.addEntityToWorld` バイトコード確認済み）**:
  1. 564 行目で **`world != null` 検証や `world.spawnEntity` 実行よりも先に** `PetReviveShard.consumeOne` で「魂の結晶」を消費している。569 行目（`world == null`）・573 行目（`!(spawned instanceof LivingEntity)`）・`spawnEntity` 例外発生時のいずれも結晶が返還されず失われる。
  2. さらに Paper 26.2 の `org.bukkit.craftbukkit.CraftWorld.addEntityToWorld` は `ServerLevel.addFreshEntity(entity, SpawnReason.CUSTOM)` の `boolean` 戻り値を破棄（`pop`）するため、保護プラグインや特殊ワールド等で `CreatureSpawnEvent` がキャンセルされた場合でも **`world.spawnEntity(spawnLoc, record.species())` は非 `null` の `LivingEntity` を `living.isValid() == false` のまま返す**。
  3. `revivePet`（572-620 行目）は `living.isValid()` および `!living.isDead()` を確認しないため、ワールドに存在しない無効エンティティへ保管装備を書き込み（602 行目）、`record.clearSoulGear()`（604 行目）・`record.setInSoul(false)`（605 行目）・`replacePetId`（609 行目）・`saveSync()`（620 行目）・30 秒 CD 付与（618 行目）をすべて確定させてしまう。
  4. 結果として、ペットは 1 匹も湧かず、**「魂の結晶」×1・育成済みペット本体・魂保管されていた全 4 装備が永久に消滅する**。
- **修正方針**:
  1. 結晶消費の前に `world != null` および `PetReviveShard.countInInventory(owner.getInventory(), keys.reviveShard) >= 1` を事前確認する。
  2. `world.spawnEntity` 実行後、`spawned instanceof LivingEntity living && living.isValid() && !living.isDead()` を厳格に検証する（失敗時は `spawned.remove()` し結晶を消費せずエラー返却）。
  3. スポーン有効確認の直後に `PetReviveShard.consumeOne` を実行し、万一消費失敗時は `living.remove()` して中断する。両方が成功した後にのみ `gearStore.write`・`clearSoulGear`・`setInSoul(false)`・`replacePetId`・`saveSync()` を実行する。

---

## P1 指摘（9 件：重大な機能不全・計算不整合・仕様逸脱）

### [P1-1] アレイ Lv5〜20 パッシブ「吸収ハート付与」が Paper 26.2 で `MAX_ABSORPTION=0` にクランプされ完全無機能（実効 0 HP）

- **場所**: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:1198-1207`
- **原因（Paper 26.2 `LivingEntity.setAbsorptionAmount` バイトコード確認済み）**:
  - Paper 26.2 の `net.minecraft.world.entity.LivingEntity.setAbsorptionAmount(float)` は内部で `Mth.clamp(amount, 0.0f, this.getMaxAbsorption())` を実行する。
  - 通常状態のプレイヤーは `Attributes.MAX_ABSORPTION` が `0.0` のため、`PotionEffectType.ABSORPTION` を付与せずに `owner.setAbsorptionAmount(cap)` のみを呼んでも **`0.0` へ切り捨てられ、吸収ハート（2/4/6/8 HP）が一切付与されない**（参考: `fugu-combat` の `SkillService.grantAbsorptionShield:1880-1890` は先に `PotionEffectType.ABSORPTION` を付与してから `setAbsorptionAmount` を設定している）。
- **修正方針**: `cap` に必要な `amplifier = Math.max(0, (int) Math.ceil(cap / 4.0d) - 1)` で `PotionEffectType.ABSORPTION`（持続 260 ticks 等）を先に付与してから `owner.setAbsorptionAmount(Math.min(cap, (amplifier + 1) * 4.0d))` を適用する（既存のより強い吸収バフを上書き弱体化しないよう配慮する）。

---

### [P1-2] 狐（`FOX`）の武器攻撃力・エンチャント・B-160 `attack` 付加効果がバニラとプラグインで二重適用される

- **場所**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetGearFox.java:20-49, 59-68`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetGearListener.java:215-235`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:866-923`
- **原因（Paper 26.2 `Fox.createAttributes` / `Mob.doHurtTarget` バイトコード確認済み）**:
  - `PetGearFox.sync` は `weapon.clone()` の属性モディファイア（`ATTACK_DAMAGE`・`fugucrafting:affix_attack`）およびエンチャント（鋭さ・アンデッド特効・虫特効・火属性・ノックバック等）を残したまま `fox.getEquipment().setItemInMainHand(visual, true)` に装備させる。
  - `Fox` は `Attributes.ATTACK_DAMAGE = 2.0` を持ち `Mob.doHurtTarget` を継承するため、攻撃時にバニラ側がすでにメインハンド武器の攻撃力・`affix_attack`・エンチャント補正・メイス等の `getAttackDamageBonus` を適用したダメージで `EntityDamageByEntityEvent` を発火する。
  - そこへ `PetGearListener.onAttack`（223-234 行目）が `PetGearItems.weaponBonus(weapon, ...)` を**二重加算**し、さらに `PetRpgService.onPetAttackRpg` がその二重値へ絆倍率（最大 2.0 倍）・狐強会心（1.5 倍）・B-160 会心（1.35 倍）を乗算する。また `pet-gear.enabled: false` 時でも狐の口武器ダメージ・火属性・ノックバックが有効なまま残る。
- **修正方針**: `PetGearFox.mark` で生成する見た目用アイテムからエンチャントと `DataComponentTypes.ATTRIBUTE_MODIFIERS`（空の `ItemAttributeModifiers` で上書き）を除去し（見た目用の光沢のみ必要なら `setEnchantmentGlintOverride(true)`）、メイス等の特殊ボーナスも発生しない純粋な視覚コピーにする（または `PetGearListener.onAttack` で狐に対する二重加算を排他する）。

---

### [P1-3] ペット抱っこ中の別ワールド `/mirror` が Paper 26.2 `CraftPlayer.teleport0` により 100% 失敗する

- **場所**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/MirrorService.java:147-163`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/RtpService.java:150-165`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:697-719`
- **原因（Paper 26.2 `CraftPlayer.teleport0` バイトコード確認済み）**:
  - Paper 26.2 の `org.bukkit.craftbukkit.entity.CraftPlayer.teleport0`（offset 12-34）は、`dest.getWorld() != this.getWorld() && this.getHandle().isVehicle()`（プレイヤーがペットを抱っこ＝搭乗させている状態）のとき**無条件で `false` を返してテレポートを失敗させる**。
  - `MirrorService.java:148` は搭乗ペットを下ろさずに `live.teleport(dest)` を呼ぶため、ネザー・エンド等からオーバーワールドの拠点へ抱っこ状態で `/mirror` すると常に失敗・返金となり、`bringPetsOnTeleport` へ到達しない（仕様「`/mirror` および `/rtp` 成功時に抱っこ/リュック中のペット＋半径 16m 以内の追従中ペットを自動同行」に違反）。
- **修正方針**: `live.teleport(dest)` 前に所有中の搭乗ペットを退避＆`removePassenger` し、`live.teleport(dest)` 成功後に `bringPetsOnTeleport(live, from, dest, carriedPets)` で目的地へテレポート＋再搭乗させる（テレポート失敗時は元位置で再搭乗してロールバック）。

---

### [P1-4] `carryPet` / `backpackPet` / `feedTreat` / `toggleSit` に距離・ワールド制限がなく、呼び寄せ 15 秒 CD とワールド境界をバイパス可能

- **場所**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:368-391, 438-501, 524-547`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetCompanionBridge.java:384-430`
- **原因**:
  - `PetGearListener.livePet`（724-729 行目）や `PetHubGui.isNear`（462-468 行目）は「同一ワールドかつ 24m 以内」を強制しているが、`PetRpgService` の `carryPet` / `backpackPet` / `feedTreat` / `toggleSit` には距離制限がなく、さらに **`backpackPet`・`feedTreat`・`toggleSit` には同一ワールドチェックすらない**。
  - `PetCompanionBridge` から直接呼び出せるため、ロード済みチャンク（スポーンチャンクや他プレイヤー周辺）にいるペットに対し：
    - `BACKPACK`: 別ワールド（ネザー／エンド／レイド等）からでも **CD 0 秒でペットを背中に瞬間テレポート**できる。
    - `CARRY`: 同一ワールド内なら数百 m 離れていても **CD 0 秒で頭上に瞬間テレポート**でき、15 秒の呼び寄せ CD を完全回避できる。
    - `FEED_TREAT` / `TOGGLE_SIT`: 遠隔・別ワールドから無制限に給餌・操作できる。
- **修正方針**: `carryPet` / `backpackPet` / `feedTreat`（および必要に応じ `toggleSit`）に同一ワールド＋ 24m 以内（`24.0 * 24.0`）の検証を追加する。

---

### [P1-5] サーバー異常終了・再起動後に背中リュック状態（`keys.backpackPet`＋`setAware(false)`）のペットが解除不能・AI 凍結状態のまま残る

- **場所**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetVisualService.java:147-156, 188-200, 205-230`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:177-197, 412-414, 1070-1088`
- **原因**:
  1. `startBackpack` はエンティティへ永続 PDC `keys.backpackPet = 1` と `mob.setAware(false)` を書き込むが、装着管理マップ（`backpackByOwner` / `ownerByBackpackPet`）はメモリ上のみ。
  2. クラッシュ等で `onDisable()` → `clearAll()` を経由せず再起動すると、メモリマップは空なのにエンティティには `keys.backpackPet = 1` と `aware = false` が永続残存する。
  3. `syncLoadedPets()`（177-197 行目）および `onEntityAdd()`（1071-1088 行目）は孤立した `keys.backpackPet` を修復しない。`isInBackpack`（147-156 行目）は PDC フォールバックで `true` を返し続けるため、そのペットは**AI 停止・攻撃／ターゲット全キャンセル状態**になり、さらに `dismountAll`（514 行目）や `callPet`（413 行目）が呼ぶ `stopBackpack(owner)` は `backpackByOwner` が空のため空振りして解除できない。
- **修正方針**:
  1. `syncLoadedPets()` / `onEntityAdd()` で `ownerByBackpackPet` に未登録のまま `keys.backpackPet == 1` が残っている個体を検出したら、自動で `releaseBackpackState(living, null)` を実行して PDC 除去・`setAware(true)`・`record.setBackpack(false)` へ復旧する。
  2. `callPet`・`toggleSit` 等でも `stopBackpack(owner)` ではなく `stopBackpackByPet(living.getUniqueId())` を呼ぶ。

---

### [P1-6] アンロード中の生体ペットへの `releasePet` が装備未返却・懐き未解除のままレコードだけ削除し、再ロード時に絆 Lv.1 で復活する

- **場所**: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:645-695`
- **原因**:
  - 活動中（`!record.inSoul()`）のペットがアンロードチャンクにある状態で `releasePet` を実行すると、`Bukkit.getEntity(petId)` が `null` のため 663-691 行目の装備返却・懐き解除・PDC 除去・属性解除がすべてスキップされ、`registryStore.removePet(petId)` のみ実行されて「手放しました」と成功返答される。
  - 装備は未ロード個体へ置き去りになって戻らず、後日そのチャンクがロードされると `onEntityAdd` → `ensureRegistered` が懐いたままの個体を**絆 Lv.1 / XP 0 の新規ペットとして再登録**してしまう（育成データが完全消失）。
- **修正方針**: 生体ペットの `releasePet` では `findOrLoadLivePet(record)` で実体をロードしてから装備返却・懐き解除・登録削除を一貫実行し、実体を発見できない場合は手放しを中断してエラーを返す。

---

### [P1-7] 死亡イベントの `LOWEST`/`LOW` 処理＋`ignoreCancelled` 未指定により、死亡キャンセル時にペット＋魂控えの二重複製が発生する

- **場所**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetGearListener.java:237-265`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:966-1053`
- **原因**:
  - Paper の `EntityDeathEvent` は `Cancellable` だが、`PetGearListener.onDeath`（`LOWEST`）および `PetRpgService.onEntityDeath`（`LOW`）はいずれも `ignoreCancelled` を指定せず先行して `handlePetDeath` を完了させる。
  - 他プラグインが `NORMAL`/`HIGH` で `EntityDeathEvent` をキャンセルしてペットを生存させた場合でも、すでに `record.setInSoul(true)`・`setSoulGearItems`・`gearStore.clear(pet)`・`saveSync()` が確定済みのため、生存ペットがワールドに残ったまま魂の控えからも蘇生でき、**育成済みペット本体の複製**が成立する。
- **修正方針**: 両イベントハンドラに `ignoreCancelled = true` を設定し、優先度を `HIGH`（`PetGearListener.onDeath`）および `HIGHEST`（`PetRpgService.onEntityDeath`）へ変更する。

---

### [P1-8] アレイ自動回収（`collectDropsForOwner`）が死亡中／スペクテイター飼い主・回収禁止演出アイテム・他プレイヤー所有ドロップを吸い上げる

- **場所**: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:1104-1125, 1536-1564`
- **原因**:
  1. `tickRpg`（1109 行目）および `collectDropsForOwner`（1536-1564 行目）に `owner.isDead()`・`owner.getGameMode() == GameMode.SPECTATOR` 除外がない。死亡画面表示中でも `pickupDelay = 10`（`<= 15`）のドロップが死亡中プレイヤーのインベントリへ自動回収されてしまう。
  2. `item.canPlayerPickup()` 未確認のため、他プラグインが `setCanPlayerPickup(false)`＋`pickupDelay = 0` で設置した装飾・演出用ドロップアイテムを奪取・消去する。
  3. `item.getOwner()` 未確認のため、他プレイヤー所有権付きドロップを横取りする。
- **修正方針**:
  1. `tickRpg` / `collectDropsForOwner` で `owner.isDead() || owner.getGameMode() == GameMode.SPECTATOR` を除外する。
  2. `collectDropsForOwner` で `!item.canPlayerPickup()` および `item.getOwner() != null && !owner.getUniqueId().equals(item.getOwner())` をスキップする。

---

### [P1-9] 非スニークおやつ給餌時のウーパールーパー鉄バケツ消失＆狼・猫の二重消費／意図しないおすわり誤動作

- **場所**: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:776-796, 1784-1793`
- **原因**:
  1. `PetSpecies.isTreatMaterial(AXOLOTL, TROPICAL_FISH_BUCKET)` は `true` だが、`onInteractEntity:781` が `consumeOneInHand(player, hand)` を呼ぶため、非スニークで熱帯魚バケツをウーパールーパーに与えると `WATER_BUCKET` が返却されず**バケツが消滅する**（`consumeMatchingTreat:1765-1773` や `tryContractTame:1394-1403` と不整合）。
  2. 786 行目の `event.setCancelled(true)` が `Wolf` と `Cat` を対象外にしているため、非スニークで狼・猫へ肉／魚を与えるとプラグイン側で 1 個消費した直後にバニラ処理も実行され、**2 個以上所持時は 1 クリックで 2 個消費（または繁殖誤動作）、1 個所持時は手元が空になり狼・猫が強制おすわり**する。
- **修正方針**: `onInteractEntity` のおやつ消費でも `TROPICAL_FISH_BUCKET` 時は `WATER_BUCKET` を返却し、おやつ給餌成功時は狼・猫を含む全 6 種族で `event.setCancelled(true)` を実行する。

---

## P2 指摘（5 件：軽微な仕様差異・防御的改善・UX）

### [P2-1] `PetReviveShard.containsSpecialMarker` がレイドボスの封印柱（`fugu_raid_boss_pillar`）に誤一致し 100% 結晶ドロップ

- **場所**: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetReviveShard.java:146-162`（参照: `fugu-raid/src/main/java/dev/fugu/raid/RaidBossService.java:67, 691-716`, `fugu-combat/src/main/java/dev/fugu/combat/CrazyEliteService.java:28`）
- **内容**: `norm.contains("fugu_raid_boss")` が `fugu_raid_boss_pillar`（Arch Lich 戦で複数回湧く HP 60・AI なしの Blaze 柱）にも部分一致し、柱 1 本ごとに「魂の結晶」を確定ドロップ＋ボス級 +30 XP を与えてしまう。一方 `fugu_combat_crazy_elite` は `fugu_crazy` に部分一致しない（通常は `fugu_crazy_mob` 併存のため発症しにくいが単独付与時は漏れる）。
- **修正方針**: `fugu_raid_boss` は完全一致（または `fugu_raid_boss_pillar` 明示除外）とし、`fugu_combat_crazy_elite` も対象に追加する。

### [P2-2] `pet-gear.enabled: false` 設定時に `PetRpgService` 側の B-160 付加効果が停止されない

- **場所**: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:78, 272-283, 911-918`
- **内容**: `gearSettings` フィールドが未使用のため、`pet-gear.enabled: false` 時も防具の B-160 `health` / `knockback` 属性および武器の `crit` 会心が適用され続ける（GUI サマリー「防具: オフ / 武器: オフ」と不一致）。
- **修正方針**: `affixHpPct` / `affixKbPct` / `critPct` 適用条件へ `gearSettings.enabled()` を追加する。

### [P2-3] `AGGRESSIVE` 行動モードのペットがネクロマンサーの味方ミニオン（`fugu_combat_minion`）を敵として攻撃する

- **場所**: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:1579-1597`
- **内容**: `fugu-combat` 側の死霊従者（`Skeleton` / `WitherSkeleton`）は `instanceof Monster` に該当するため、`findNearestHostile` が `fugu_combat_minion` タグを除外していないと `AGGRESSIVE` ペットが味方ミニオンへ敵対する。
- **修正方針**: `findNearestHostile` および `isAlliedEntity` で `fugu_combat_minion` タグ付き個体を除外する。

### [P2-4] 非 Mod（`/pet classic` 54 枠ハブ GUI）から活動中の生体ペットを手放す導線が未実装

- **場所**: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetHubGui.java:230-245, 349-413`
- **内容**: 計画書 §2 の「非 Mod・`/pet classic` は 54/27 枠チェスト GUI で全機能操作可能」に対し、手放し操作は `SOUL` タブにしか実装されておらず（Companion 端末は活動中も `RELEASE_PET` 可）、非 Mod プレイヤーが生きたペットを手放して 12 匹枠を空ける手段がない。
- **修正方針**: `PetHubGui` の `ACTIVE` タブ（例: `DROP` キー等）または `PetGearGui` へ 2 クリック確認付き手放しボタンを追加する。

### [P2-5] `PetRpgService` / `PetRegistryStore` の軽微エッジケース群

- **場所**:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:1210` — 背中リュック中の狐は `isSitting() == true` のため飼い主微加速が停止する（`handleMobDeathRewards:1315` と異なり `!visualService.isInBackpack(pet)` 例外が抜けている）。
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:1303` — `victim instanceof Monster` 判定のため `Slime` / `MagmaCube` / `Phantom` / `Ghast` / `Shulker` / `Hoglin` 討伐では結晶ドロップ・猫幸運・近距離絆 XP が発動しない。
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:1510` — 狼出血 `victim.damage(damagePerSec)` に攻撃者ソースがなく、出血止め時にバニラ `killed_by_player` 戦利品条件を満たさない。
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:1756-1782` — `consumeMatchingTreat` が `GameMode.CREATIVE` でもおやつを消費する。
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRegistryStore.java:239` / `PetRecord.java:332` — `pets.yml` 全体破損時の退避バックアップや Base64 破損スロットの警告ログ出力がない。

---

## 合格確認済み項目（監査チェックリスト）

- **`PetRegistryStore` 原子的永続化**: `DeathEscrowStore.writeTextIfNewer` による一時ファイル書込→`ATOMIC_MOVE` 置換、単調増加シーケンス `saveSeq`＋`writeLock` 排他、メインスレッド上での `record.copy()` スナップショット化後の非同期書込、`onDisable` での `saveSync()` 実行を確認（良好）。
- **無料装備回収（`reclaimSoulGear`）原子的順序**: `PetRpgService.java:637-642` で `record.clearSoulGear()`→`registryStore.saveSync()` をアイテム付与（`giveOrDropGear`）より**先に**実行しており、クラッシュ時増殖は不可能（良好）。
- **遠隔呼び寄せ（`callPet` / `findOrLoadLivePet`）UUID 重複防止**: 新規スポーンを一切行わず既存個体のチャンクロード＋UUID／`petId` PDC 一致検索のみ実施するため、ペット複製は発生しない（良好）。
- **GUI 抜取防止（`PetHubGui` / `PetGearGui` / `PetGearClicks`）**: `PetHubGui` は全クリック＆ドラッグを無条件キャンセル、`PetGearClicks` はトップインベントリの全 `ClickType`（`DOUBLE_CLICK`/`MIDDLE`/`SWAP_OFFHAND`/`NUMBER_KEY`/`DROP` 含む）およびトップ侵入ドラッグを厳格にキャンセルし、バニラ抜取経路なし（良好）。
- **B-160 付加効果・Lv2048・呪い保護・非破壊 Lore**: `PetAffixBody`（`defense` 上限 20%、`AffixEffects.DEFENSE_EXCLUDED_CAUSES` 完全一致、`health` `ADD_SCALAR`、`knockback` `ADD_NUMBER` 上限 1.0、`crit` 1.35 倍、`PetGearItems.isCraftAttack` による `fugucrafting:affix_attack` 二重加算回避）、`MACE`/`*_SPEAR` 対応、`PetWeaponMath.MAX_ENCHANT_LEVEL = 2048` クランプ、`BINDING_CURSE`/`VANISHING_CURSE`（バニラ・格納・True Enchant PDC）拒否、`EnchantBridgeContract.LORE_INSERTION_PET_GEAR` 非破壊除去をすべて確認（良好。狐メインハンドの二重適用 `P1-2` を除く）。
- **狼口武器 `ItemDisplay`＆D-069 準拠**: `setPersistent(false)`・ドロップ 0・死亡／アンロード／停止／装備解除／手放し時の除去＆起動時孤立スイープを確認。リュック中も D-069 どおり無敵化せず被弾・窒息を通すことを確認（良好）。
- **「魂の結晶」偽造防止＆権限**: `PetReviveShard.isShard` は `Material.ECHO_SHARD`＋専用 PDC `fuguplayerux:pet_revive_shard = (byte) 1` を厳格検証しており金床改名偽造不可。`PetCommand` は `handleAdmin`（205 行目）および `onTabComplete`（313, 323, 342 行目）の全経路で `fugu.pet.admin`（`default: op`）を厳格チェック（良好）。
- **`fugu-combat` ペット誤爆防止（完全 PASS）**: `PetTargetGuard`（`fuguplayerux:pet_owner` PDC 含む 3 種判定）が `SkillService`（`isHostileTarget`, `dealCombatDamage`, `triggerElementalReaction`, `applyMark`, `applyBleed`, `applyVulnerability`, 全ハンタースキル・罠・雨・重撃・ファントム追撃）、`ElementalReactionService`（`recordHit`, `applySplash` 燃焼含む）、`NecroMinionManager`（ターゲット・直接＆投射物ダメージ保護）、`CombatTreeService`（`ATK06`/`ATK07`）、`CombatDamageListener`（通常・投射物）、および全 5 職 `*SkillExecutor`（Warrior ガード反撃・カウンター・マグマ帯、Mage 全魔法・聖域・重力・メテオ、Assassin 毒 DoT・手裏剣・起爆・煙幕、Priest スマイト・浄化・聖槍・ブルーム、Necromancer 呪い DoT・拡散・レイス反射・死霊起爆）のすべてで漏れなく適用されており、バイパス経路 0 件を確認。

---

## Round 2 再監査結果 (2026-12-06)

- **再監査実施日**: 2026-12-06
- **担当**: 独立パトロール監査官 A（Gemini 4 Neon XHigh・Read-Only）
- **総合判定**: **PASS（P0: 0 / P1: 0 / P2: 2）**
- **単体テスト再実行結果**:
  - `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-player-ux:test :fugu-combat:test --rerun-tasks --no-daemon`
  - **BUILD SUCCESSFUL**（全テスト通過・リグレッションなし）
- **Paper 26.2 追加バイトコード照合**: `javap -c -p` にて `AbsorptionMobEffect`・`LivingEntity.addEffect`・`MobEffectInstance.onEffectStarted`・`MobEffects.ABSORPTION`・`ItemStack.forEachModifier`・`MaceItem.getAttackDamageBonus` を実確認。

### Round 1 全 17 指摘の再検証テーブル

| ID | 概要 | 修正確認箇所（`file:line`） | 状態 | 所見 |
|---|---|---|---|---|
| **P0-1** | 装備 GUI 開放中 `releasePet` 装備増殖 / 未認証 C2S / `livePet` 所有権 | `FuguPlayerUxPlugin.java:59`, `PetRpgService.java:693-706`, `PetCompanionBridge.java:367-372,545-552`, `PetGearListener.java:745-754` | **FIXED** | `releasePet` が `gearStore.takeAll` 前に `petGearGui.session(petId)` を `suppressSave=true`・スロット消去・強制クローズ・セッション終了。`PetCompanionBridge.canDispatchAction` が閉セッション＆チェスト GUI 開放中の全非 `CLOSE` C2S を拒否（クライアント側 `PetNetworking.*` は全件 `PetTerminalScreen` 起点であり正常遷移の退行なし）。`livePet` も毎回 `PetOwnership.isOwnedBy` を再検証。 |
| **P0-2** | 装備 GUI 開放中の上限超過（13 匹目）死亡で全装備消失 | `PetGearListener.java:250-294`, `PetRpgService.java:1074-1088` | **FIXED** | `onDeath` が GUI クローズ前に `preExported` / `preRejected` を退避し、`handlePetDeath` が `false`（13 匹目等）のときは `preExported` を使用して `store.clear`＋通常ドロップへフォールバック。`handlePetDeath` も `record != null` 確認後に `deathProcessed.add(petId)` を実行。 |
| **P0-3** | `revivePet` 結晶先消費＆スポーンキャンセル時ロスト | `PetRpgService.java:580-603` | **FIXED** | `world != null` と結晶所持数事前確認 → `try/catch` で `world.spawnEntity` → `living.isValid() && !living.isDead()` 厳格検証 → その後に `consumeOne`（失敗時は `living.remove()`）→ 成功後のみ装備復元・`clearSoulGear`・`replacePetId`・`saveSync` の安全順序に修正済み。 |
| **P1-1** | アレイ吸収ハートが Paper 26.2 で `MAX_ABSORPTION=0` クランプ | `PetRpgService.java:1290-1296,1874-1892` | **FIXED**（軽微残課題 `P2-R2-1`） | `PotionEffectType.ABSORPTION`（260 ticks, `neededAmp`）を先行付与し、`MAX_ABSORPTION=0` による完全無機能（0 HP）を解消。既存の上位吸収バフも保護。ただし Rank 1/3 で `onEffectStarted` 由来の上振れあり（下記 `P2-R2-1`）。 |
| **P1-2** | 狐メインハンド武器の二重適用 | `PetGearFox.java:62-89` | **FIXED** | `mark()` がエンチャント全除去（光沢は `setEnchantmentGlintOverride(true)` で維持）＋`meta.setAttributeModifiers(null)`＋`DataComponentTypes.ATTRIBUTE_MODIFIERS` へ空 `ItemAttributeModifiers` 設定を実施。Paper 26.2 `ItemStack.forEachModifier` バイトコードにてバニラ武器攻撃力・B-160 `affix_attack`・エンチャント二重適用が遮断されることを確認（メイス高所落下スマッシュのみ極希なバニラ特殊効果として残存）。 |
| **P1-3** | 抱っこ中別ワールド `/mirror` が `CraftPlayer.teleport0` で失敗 | `MirrorService.java:149-168`, `RtpService.java:152-170`, `PetRpgService.java:737-790` | **FIXED**（軽微リグレッション `P2-R2-2`） | `live.teleport` 前に `detachCarriedPetsForTeleport` で搭乗ペットを一旦退避し、失敗時は `remountCarriedPets` でロールバック、成功時は `bringPetsOnTeleport(..., detached)` で目的地へ転移＋再搭乗。ただし `bringPetsOnTeleport` 後半に重複ループあり（下記 `P2-R2-2`）。 |
| **P1-4** | `carryPet`/`backpackPet`/`feedTreat`/`toggleSit` の距離・ワールド未検証 | `PetRpgService.java:393,463,504,549,1858-1863` | **FIXED** | 4 メソッドすべてに同一ワールド＋半径 24m 以内（`isNear`）検証を追加済み。 |
| **P1-5** | クラッシュ後リュック孤立 PDC＋`setAware(false)` 永久凍結 | `PetVisualService.java:166-175`, `PetRpgService.java:202,397,429,708,1090,1154,1169` | **FIXED** | `recoverOrphanedBackpack` を追加し `syncLoadedPets`・`onEntityAdd` で孤立 `keys.backpackPet` を自動修復（PDC 除去・`setAware(true)`・`record.setBackpack(false)`）。`toggleSit` / `callPet` 等も `stopBackpackByPet` へ統一済み。 |
| **P1-6** | アンロード生体ペットへの `releasePet` で装備置去り＆Lv1 復活 | `PetRpgService.java:689-692` | **FIXED** | `findOrLoadLivePet(record)` で実体ロードを必須化し、取得不能時はエラー返却で中断するよう修正済み。 |
| **P1-7** | `EntityDeathEvent` の `LOWEST`/`LOW`・`ignoreCancelled` 欠如 | `PetGearListener.java:240`, `PetRpgService.java:1051`, `UxHardeningTest.java:198-210` | **FIXED** | `PetGearListener.onDeath` を `HIGH, ignoreCancelled = true`、`PetRpgService.onEntityDeath` を `HIGHEST, ignoreCancelled = true` へ変更し単体テストでも固定済み。 |
| **P1-8** | アレイ自動回収の死亡／スペクテイター／回収禁止／他人所有チェック欠如 | `PetRpgService.java:1292,1631-1655` | **FIXED** | `owner.isDead()`・`GameMode.SPECTATOR`・`!item.canPlayerPickup()`・`item.getOwner() != owner` をすべて除外済み。 |
| **P1-9** | 非スニークおやつ給餌のバケツ消失＆狼・猫二重消費／強制おすわり | `PetRpgService.java:866-881,1925-1939` | **FIXED** | 全 6 種族で `event.setCancelled(true)` を実行し、`consumeTreatInHand` が `TROPICAL_FISH_BUCKET` 時に `WATER_BUCKET` を返却（Creative 時は消費スキップ）するよう修正済み。 |
| **P2-1** | `PetReviveShard` が `fugu_raid_boss_pillar` 誤一致＆`fugu_combat_crazy_elite` 漏れ | `PetReviveShard.java:154-166`, `PetRpgMathTest.java:175-182` | **FIXED** | `fugu_raid_boss_pillar` を明示除外、`fugu_raid_boss` はローカル名完全一致、`fugu_combat_crazy_elite` を追加し単体テスト検証済み。 |
| **P2-2** | `pet-gear.enabled: false` 時も `PetRpgService` 側 B-160 付加効果が有効 | `PetRpgService.java:287,996` | **FIXED** | 防具付加属性（`syncEntityAttributes`）および武器会心付加（`onPetAttackRpg`）の双方を `gearSettings.enabled()` でゲート済み。 |
| **P2-3** | `AGGRESSIVE` ペットが味方ミニオン（`fugu_combat_minion`）を攻撃 | `PetRpgService.java:1393,1689,1705` | **FIXED** | `findNearestHostile`・`isAlliedEntity`・`handleMobDeathRewards` すべてで `fugu_combat_minion` タグを除外済み。 |
| **P2-4** | 非 Mod（`/pet classic` 54 枠ハブ GUI）から活動中ペットを手放せない | `PetHubGui.java:245-249,286,417-434` | **FIXED** | `ACTIVE` タブで `Q`（`ClickType.DROP`）5 秒以内 2 回押し確認による手放し導線を追加済み（`event.setCancelled(true)` によりバニラ抜取なし）。 |
| **P2-5** | 軽微エッジケース 5 点（リュック狐速度・非 `Monster` 敵対・出血ソース・Creative おやつ・破損 YAML/Base64） | `PetRpgService.java:152-154,964-966,1300,1394,1589-1612,1865-1872,1903-1905`, `PetGearListener.java:230-232`, `PetRegistryStore.java:244-253`, `PetRecord.java:335-337`, `PetRegistryStoreTest.java:124-130` | **FIXED** | 5 点すべて解消。特に狼出血 `victim.damage(damagePerSec, source)` に対する `PetGearListener.onAttack` の `isBleedTick` ガード（L230-232）および `PetRpgService.onPetAttackRpg` の `activeBleedTick` ガード（L964-966）により武器ダメージ／絆倍率／再帰出血の二重発火も確実に防止されていることを確認。 |

### Round 2 新規検出・残存 P2 指摘（2 件・非ブロッカー）

#### [P2-R2-1] `applyAllayAbsorption` が Paper 26.2 `AbsorptionMobEffect.onEffectStarted` により Rank 1 / Rank 3 で仕様値より +2.0 HP 上振れする

- **場所**: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:1874-1892`
- **原因（Paper 26.2 `LivingEntity.addEffect` offset 255 / `AbsorptionMobEffect.onEffectStarted` バイトコード確認済み）**:
  - `owner.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 260, neededAmp, ...))` は Paper 26.2 内部で `MobEffectInstance.onEffectStarted` → `AbsorptionMobEffect.onEffectStarted` を毎回呼び出し、`setAbsorptionAmount(Math.max(cur, 4 * (1 + amplifier)))` を即座に適用する（amp 0 → `4.0` HP、amp 1 → `8.0` HP）。
  - 直後の 1889 行目が `if (owner.getAbsorptionAmount() < targetAmount)` の引き上げ判定のみのため、**Rank 1（仕様・UI 表示 `+2 HP`）では `+4.0 HP`、Rank 3（同 `+6 HP`）では `+8.0 HP`** が付与される（Rank 1＝Rank 2、Rank 3＝Rank 4 と同値化）。
- **推奨修正（任意・3 行）**: `addPotionEffect` 前に `double before = owner.getAbsorptionAmount();` を記録し、`addPotionEffect` を呼んだ場合は `double desired = Math.max(before, targetAmount); if (owner.getAbsorptionAmount() != desired) owner.setAbsorptionAmount(desired);` とすることで、金リンゴ等の上位吸収を下げずに Rank 1=`2.0` / Rank 3=`6.0` へ正確に一致させる。

#### [P2-R2-2] `bringPetsOnTeleport` の搭乗ペット再走査ループが `moved` 済み個体をスキップせず 2 回目の降車・TP・再搭乗を行う

- **場所**: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java:772-807`
- **原因**: 772-790 行目で `detachedCarried` のペットを目的地へ `teleport` → `player.addPassenger(pet)` して `moved` へ登録した直後、798-807 行目の `for (Entity passenger : List.copyOf(player.getPassengers()))` が `!moved.contains(passenger.getUniqueId())` をチェックしていないため、再搭乗したばかりの同一ペットを即座にもう一度 `removePassenger` → `teleport` → `addPassenger` している（同一ワールド内のため失敗はしないが不要なイベント発火・パケット送出が発生する）。
- **推奨修正（任意・1 行）**: 799 行目の条件へ `!moved.contains(passenger.getUniqueId()) &&` を追加する。

### Round 2 最終集計

| 領域 | P0（ブロッカー） | P1（重大） | P2（軽微） | 判定 |
|---|---:|---:|---:|---|
| 1. アイテム増殖・消失・永続化安全性（`fugu-player-ux`） | 0 | 0 | 0 | **PASS** |
| 2. 戦闘計算・二重適用・B-160・絆＆6種族パッシブ（`fugu-player-ux`） | 0 | 0 | 1 | **PASS** |
| 3. 契約・見た目・TP同行・結晶・権限（`fugu-player-ux`） | 0 | 0 | 1 | **PASS** |
| 4. ペット誤爆防止（`fugu-combat` 全スキル・反応・ミニオン） | 0 | 0 | 0 | **PASS** |
| **合計** | **0** | **0** | **2** | **PASS** |

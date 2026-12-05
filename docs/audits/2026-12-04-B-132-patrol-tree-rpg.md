# B-132 Phase 2 独立監査報告書（`fugu-rpg` 委譲・生活スキル分離 & `fugu-combat` 29ノード統合強化ツリー）

- 実施日: 2026-12-04
- 担当: 独立パトロール（Gemini 4 Neon）
- 対象設計書: `docs/batches/B-132-COMBAT-REBORN-P2.md`
- 監査対象:
  - `fugu-rpg`: `FuguRpgPlugin.java`, `AttackEffectListener.java`, `AttackReachListener.java`, `AttackDirectionalReachListener.java`, `RunesCommand.java`, `jobskill/JobSkillService.java`, `jobskill/JobsMembership.java`, `AttackDelegationTest.java`（関連参照: `AttackReachService.java`, `AttackDirectionalReach.java`, `RunesGui.java`, `RpgMenusListener.java`, `JobSkillCommand.java`, `JobSkillGui.java`）
  - `fugu-combat`: `CombatPassiveTree.java`, `CombatXpCurve.java`, `CombatPlayer.java`, `PlayerCombatStore.java`, `RpgTreeBridge.java`, `CombatTreeService.java`, `CombatTreeGui.java`, `CombatTreeListener.java`, `PassiveService.java`, `SoulService.java`, `SoulListener.java`, `CombatDamageListener.java`, `CombatModeService.java`, `CombatParticipationService.java`, `CombatTreeTest.java`（関連参照: `FuguCombatPlugin.java`, `SkillService.java`, `CombatCommand.java`, `CombatGui.java`, `CombatCompanionBridge.java`, `ClassService.java`, `ElementalReactionService.java`, `TrainingDummyService.java`, `Phase2IntegrationTest.java`）
- **総合判定: FAIL（要修正）** — P0: **0件** / P1: **6件** / P2: **7件**

---

## 1. クリーンビルド＆単体テスト実行結果

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-rpg:clean :fugu-combat:clean :fugu-rpg:test :fugu-combat:test --no-daemon --console=plain
```

- **結果: BUILD SUCCESSFUL（16s）— 全 161 テスト PASS**

| モジュール | テストクラス数 | 総テスト数 | 失敗 | エラー | スキップ |
|---|---:|---:|---:|---:|---:|
| `fugu-rpg` | 29 | 84 | 0 | 0 | 0 |
| `fugu-combat` | 22 | 77 | 0 | 0 | 0 |
| **合計** | **51** | **161** | **0** | **0** | **0** |

---

## 2. 重点チェック 5 観点サマリー

| # | 観点 | 判定 | 要点 |
|---|---|---|---| 
| 1 | **二重適用ゼロ・停止時安全復帰** | **要修正（P1-1）** | `FuguCombat` 通常稼働時の与ダメ・リーチ・突き/薙ぎの委譲自体は正常。しかし (a) 過去クラッシュ等でプレイヤー NBT に `fugurpg:atk_reach_*` が残留していた場合に `AttackReachListener.onJoin` が掃除しないため二重リーチ（+1.50 blk）が発生、(b) `FuguCombatPlugin.onDisable()` が `passives.clear()` を呼ばず `FuguRpgPlugin.setAttackDelegatedToCombat(false)` も再適用しないため、稼働中停止時に `FuguCombat` 側属性修飾子が残留し二重リーチ化する。 |
| 2 | **無損失移行＆SP整合性** | **要修正（P1-2, P1-4, P1-6）** | 正常接続時の `attack-tree.yml`/`lifetime-xp.yml` 移行・SP非負数保証・排他分岐・リスペック冪等性は概ね良好。しかし (a) `RpgTreeBridge` 未接続/一時不在時でも `rpgMigrated=true` を恒久保存してしまい旧解放を永久欠損する（P1-2）、(b) 非ハンターが `markCombat` を通らず戦闘中リスペック制限を完全迂回でき、リスペック時に `hunter_soul_flow` 超過ソウルもクランプされない（P1-4）、(c) `SoulListener.onKill` と `CombatParticipationService.onDeath` が精英/ボス撃破で戦闘 XP を二重付与する（P1-6）。 |
| 3 | **再入・クラッシュ・リーク・GUI防御** | **要修正（P1-3, P1-5）** | `ATK06/07` の `ThreadLocal swinging` 再入防止、`hunter_ks_phantom` の `skillDamage`/`reacting` 再入防止、`CombatTreeGui` のトップ在庫検証・全クリック/ドラッグキャンセル・スロット境界（11/14枠）は堅牢。一方、(a) `hunter_heavy_master` が `hitLanded` 未検証のため訓練かかし/保護対象で無限ソウル稼ぎが可能（`BUG-034` 回帰: P1-3）、(b) `CombatTreeGui.activeBranch` が `PlayerQuitEvent` で清掃されずメモリリークする（P1-5）。 |
| 4 | **死にノード検査（29ノード＋3キーストーン）** | **PASS（0件）** | 全 29 ノード・全 3 キーストーンのすべての効果節に実コード上の発動経路があることを確認（詳細は第 4 節）。ただし `ATK01/02/08/09/10/11` は通常攻撃・投射物のみ適用でスキルには非適用など軽微な仕様差あり（P2-2）。 |
| 5 | **生活スキル分離** | **PASS** | `COMBAT` モード中の `/js1`, `/js2`, `/jobskill`（GUI 経由含む）はすべて `JobSkillService.use` 先頭で抑止（CD/効果/huntHook 非消費）。`LIFE` モードでは通常どおり動作し、`FuguCombat` 委譲中はハント中でも生活支援効果を維持（非委譲時はハント技へ自動復帰）。`JobsMembership` の `Bukkit.getServer() == null` ガードも安全。 |

---

## 3. 指摘一覧（P0 / P1 / P2）

### P0（即時ブロッカー）
- **0 件**

---

### P1（重要修正：フェーズ 2 完了前に修正必須）

#### [P1-1] 残留 `FuguRpg` リーチ修飾子の未清掃＆`FuguCombat` 停止時の属性リークによる二重リーチ発生
- **該当箇所**:
  - `fugu-rpg/src/main/java/dev/fugu/rpg/AttackReachListener.java:34-48`
  - `fugu-rpg/src/main/java/dev/fugu/rpg/FuguRpgPlugin.java:224-229`
  - `fugu-combat/src/main/java/dev/fugu/combat/FuguCombatPlugin.java:218-249`
- **問題**:
  1. `AttackReachService` が付与する `AttributeModifier`（`fugurpg:atk_reach_base`, `fugurpg:atk_reach_sword`）は非 transient のため、過去の異常終了・クラッシュ等でプレイヤーの `playerdata` NBT に残留し得る。しかし `FuguCombat` 有効時（`delegated == true`）に `AttackReachListener.onJoin` / `onQuit` は `reach.clear(player)` を呼ばず即 return し、`PassiveService` も `fugucombat:combat_reach_*` のみ管理するため、該当プレイヤーは **`+0.75 + 0.75 = +1.50 blk` の二重リーチ**状態が恒久化する。
  2. `FuguCombatPlugin.onDisable()` は `rpgBridge.disconnect()` を呼ぶものの、オンラインプレイヤーに対して `passives.clear(player)` を実行しない。さらに `FuguRpgPlugin.setAttackDelegatedToCombat(false)` は `delegated == false` 時に `attackReach::apply` を再適用しないため、`FuguCombat` を稼働中停止した際に `combat_haste` / `combat_health` / `combat_speed` / `combat_reach_*` が残留し、直後のホットバー切替で `FuguRpg` 側の `atk_reach_*` が上から加算されて二重リーチ化する。
- **修正指示**:
  - `AttackReachListener.onJoin`（および `onQuit`）で `delegatedSupplier.getAsBoolean()` が `true` の場合は即 return せず **`reach.clear(event.getPlayer())`** を実行してから return する。
  - `FuguCombatPlugin.onDisable()` で `passives != null` のとき `getServer().getOnlinePlayers().forEach(passives::clear)` を `rpgBridge.disconnect()` の前に実行する。
  - `FuguRpgPlugin.setAttackDelegatedToCombat(boolean delegated)` で `delegated == false` かつ `attackReach != null` のとき `getServer().getOnlinePlayers().forEach(attackReach::apply)` を呼び安全復帰させる。

#### [P1-2] `CombatTreeService.syncAndMigrate` が `RpgTreeBridge` 未接続時にも `rpgMigrated=true` を恒久刻印し旧ルーン解放を永久欠損する
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatTreeService.java:64-74`
  - `fugu-combat/src/main/java/dev/fugu/combat/RpgTreeBridge.java:61-67, 88-105`
- **問題**:
  - `syncAndMigrate(UUID)` は `if (!data.rpgMigrated())` 内で `rpgBridge.isAvailable()` を確認せず、ブリッジ未接続（`rpgBridge == null` または `FuguRpg` が一時的に無効/起動失敗中）で `legacyAttackUnlocks` が空集合を返した場合でも無条件に `data.rpgMigrated(true)` を設定して `players.yml` に保存する。
  - その状態で 1 度でもログイン・コマンド実行が起きると、後から `FuguRpg` が正常復帰しても `data.rpgMigrated()` が既に `true` のため、既存 `attack-tree.yml` の `ATK01–11` 解放が二度と引き継がれない（無損失移行契約への違反）。
- **修正指示**:
  - 移行ブロックの条件を `if (!data.rpgMigrated() && rpgBridge != null && rpgBridge.isAvailable())` に変更し、`FuguRpg` との接続が確立している場合のみ `rpgMigrated(true)` を確定する。

#### [P1-3] `hunter_heavy_master`（剛撃）の命中ソウル +6 が `hitLanded` 未検証で訓練かかし・保護対象から無限ソウル稼ぎ可能（`BUG-034` 回帰）
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatModeService.java:294-298`
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:248-302, 879-955`
- **問題**:
  - `SkillService.executeHeavyAttackWithHits` はレイキャストで対象が見つかると `dealDirectCombatDamage` の成否（実際に HP が減ったか／イベントキャンセルされたか）を確認せず `hits = 1`（連携貫通時はさらに `hits++`）を返す。
  - 呼び出し元の `CombatModeService.heavyAttack` は `if (hits > 0 && heavyMaster) souls.add(player, 6);` を実行するため、`TrainingDummyService` が `HIGHEST` でダメージをキャンセルする訓練かかしや WorldGuard 保護領域のモブに対して 3 秒ごとに重撃を当てるだけで安全にソウルを無限獲得できる（B-131 で修正した `BUG-034` の回帰）。
- **修正指示**:
  - `dealDirectCombatDamage` / `dealCombatDamage` から `boolean hitLanded`（`victim.isDead() || after < before - 1.0e-6`）を返し、`executeHeavyAttackWithHits` は実ダメージが成立した対象数のみカウントする。

#### [P1-4] 非ハンターの戦闘中リスペック制限完全迂回＆リスペック時のソウル上限クランプ漏れ
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatDamageListener.java:118-126, 194-200`
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatTreeService.java:174-201`
- **問題**:
  1. `CombatDamageListener.onDamage`（118行目）および `onPlayerDamage`（195行目）は `if (data.job() != CombatJob.HUNTER)` で早期 return しており、`modeService.markCombat(player)` を一切呼ばない。しかし非ハンターでも統合ツリーの武器マスタリー 11 ノード（`ATK01–11`）の恩恵をすべて受けるため、戦闘中であっても `inCombat(player)` が常に `false` となり、**戦闘中に `/passives reset` や GUI リスペックを無制限に実行できる**（夜間/アンデッド/ボス/突き・薙ぎの戦闘中付け替えが可能）。
  2. `CombatTreeService.respec(Player, boolean)` は `passives.apply(player)` で HP 上限をクランプするが、`hunter_soul_flow`（ソウル上限 +20）解除後に現在ソウルを新上限へクランプしていない（120/100 の超過状態が残る）。
- **修正指示**:
  - `CombatDamageListener.onDamage` / `onPlayerDamage` で `modeService.markCombat(player)` をジョブ判定（`data.job() != CombatJob.HUNTER`）の前に移動する（非ハンターも PvE 与ダメ・被ダメで戦闘状態に入る）。
  - `CombatTreeService.respec(Player, boolean)` 成功時に `SoulService` 経由で `Math.min(souls, cap)` へクランプする（および `skillService.clear(player.getUniqueId())` 等でキーストーン一時バフを整合させる）。

#### [P1-5] `CombatTreeGui.activeBranch` マップが `PlayerQuitEvent` で清掃されない（メモリリーク）
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatTreeGui.java:32, 150-193`
- **問題**:
  - `CombatTreeGui` は `Listener` として登録されているが、`private final Map<UUID, CombatPassiveTree.Branch> activeBranch = new ConcurrentHashMap<>();` に対する `PlayerQuitEvent` ハンドラおよび `clear(UUID)` が存在しない。`/passives` を開いた全プレイヤーの `UUID` がログアウト後も解放されずリークする。
- **修正指示**:
  - `CombatTreeGui` に `@EventHandler public void onQuit(PlayerQuitEvent event) { activeBranch.remove(event.getPlayer().getUniqueId()); }` を追加する。

#### [P1-6] 精英・ボス撃破時の戦闘 XP が `SoulListener` と `CombatParticipationService` で二重付与される
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/SoulListener.java:84-97`
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatParticipationService.java:128-146, 173`
- **問題**:
  - 強化イカれモブ（`fugu_combat_crazy_elite`）・精英リーダー（`fugu_elite_leader`）・ハントボス（`fugu_hunt_boss`）をハンターがトドメ撃破すると、`EntityDeathEvent` で `SoulListener.onKill`（+120 XP）と `CombatParticipationService.onDeath`（+80 / +250 / +600 XP）の両方が発火し、**戦闘 XP が二重付与**される。
  - 設計書 `docs/batches/B-132-COMBAT-REBORN-P2.md:30` の「強化イカれモブ（+80 XP）・精英リーダー（+250 XP）・ハントボス（+600 XP）」に対し、実態は強化イカれモブ 1 体で +200 XP（1 体で即 SP +1 閾値到達）、精英リーダーで +370 XP、ハントボスで +720 XP となり、SP 上昇・チャット通知も重複する。
- **修正指示**:
  - `SoulListener.onKill` では `CombatParticipationService` の報酬対象タグ（`fugu_combat_crazy_elite`, `fugu_elite_leader`, `fugu_hunt_boss`）を持つモブに対する `treeService.grantCombatXp(...)` をスキップし、`fugu_elite` 単体や通常モブ討伐のみ付与するように責務を分離する。

---

### P2（軽微・改善推奨）

1. **[P2-1] `CombatGui.openHub` の残り SP 表示が古いキャッシュを読む** (`CombatGui.java:134`)
   - `data.passivePoints()` を直接参照しているため、ログイン後に `FuguRpg` 側で生涯 XP を稼いでも `/passives` を開くまで `/combat` ハブ上の残り SP が更新されない。`CombatCompanionBridge.java:361-362` と同様に `treeService.availableSp(player)` 参照へ統一推奨。
2. **[P2-2] `ATK01/02/08/09/10/11`（武器マスタリー）のスキル適用範囲の明確化** (`CombatDamageListener.java:111-121, 180`, `SkillService.java:879-935`)
   - 武器マスタリーの与ダメ・会心ダメ・特効乗算は通常攻撃・投射物のみで、ハンタースキル（`SkillService`）には乗らない。意図どおり「通常武器攻撃専用」であればノード説明文に明記、スキルにも適用するなら `SkillService` へ結線すること（あわせて `CombatDamageListener.java:174` の `predatorCrit` に `hunter_sniper` +25%、`SkillService.java:1211` の `triggerTrap` に `deadeyeBuff` +18% を反映するか確認推奨）。
3. **[P2-3] `CombatTreeService.tryDirectionalReachSwing` のデバウンス上書きと対象フィルタ** (`CombatTreeService.java:251-255, 285-289`)
   - `lastSwingMs.put(id, now)` をデバウンス判定前に実行しているため、250ms 未満間隔で連打すると永遠にクールダウンが延長され続ける（判定通過後に `put` すべき）。またレイキャスト述語に `!e.isDead()` と非かかし `ArmorStand` 除外を追加すると安全。
4. **[P2-4] `hunter_ks_phantom` 4m 雷追撃の非敵対モブ巻き込み＆HUD 消費ソウル未反映** (`SkillService.java:1393-1408, 946-955`, `CombatCompanionBridge.java:307-319`)
   - 回避時の 4m 雷追撃が村人・ペット・家畜など非敵対 `LivingEntity` にも命中し、命中ごとに `soulPerSkillHit` を加算する（回避 1 回で集団から大量ソウル獲得可能）。また Companion S2C の `effectiveCost`/`ready` に `hasPhantomCharge` の -50% が反映されていない。
5. **[P2-5] `RpgMenusListener.handleRunes` / `RunesGui.tryUnlock` の委譲ガード欠如** (`RpgMenusListener.java:61-76`, `RunesGui.java:136-142`)
   - 委譲切替直前に `/runes` GUI を開きっぱなしにしていた場合、旧 `RunesGui` クリックから `attackTree.tryUnlock` と `attackReach.apply` が実行できてしまう。`RunesGui` 側でも `isAttackDelegatedToCombat()` を確認し閉じるのが安全。
6. **[P2-6] レガシー `CombatGui` パッシブ画面・`ClassService.unlock` の残置 & `SoulListener.onRespawn` 同期適用** (`CombatGui.java:381-415, 623-625`, `ClassService.java:89-105`, `SoulListener.java:139-142`)
   - `treeGui` 未注入時のフォールバック経路が `CombatTreeService` の前提/排他/コスト検証を迂回する旧実装のまま残存。また `SoulListener.onRespawn` の `passives.apply` は `AttackReachListener` と同様に 1 tick 遅延（`runTask`）にするとリスポーン時の属性同期がより確実。
7. **[P2-7] 数値オーバーフロー防御と計画書ノード数表記ズレ** (`CombatPlayer.java:287-291`, `CombatXpCurve.java:28, 42`, `docs/batches/B-132-COMBAT-REBORN-P2.md:17, 60`, `AttackDirectionalReach.java:26`)
   - OP コマンド `/combat xp add` への極端な `long` 値入力で `addCombatXp` 加算ラップや `(int)` キャスト負数化が起き得る（上限クランプ推奨）。
   - 計画書本文は「26 ノード」と記載しているが、実構成（武器11＋狩猟6＋野性6＋追跡6）は **29 ノード**（各系統 3 線形＋2 排他＋1 キーストーン = 6 のため実装が正しい）。また `fugu-rpg` 側 `AttackDirectionalReach.lastSwingMs` もログアウト清掃対象外（既存）。

---

## 4. 29 ノード＋3 キーストーン死にノード検査表

全 29 ノード・全効果節について実コードの発動経路を照合した結果、**死にノードは 0 件**。

| 系統 | ノード ID | 名称 | 効果サマリー | 実コード発動経路 | 判定 |
|---|---|---|---|---|---|
| 武器 | `ATK01` | 鋭利 | 与ダメ+12% | `CombatPassiveTree.masteryDamageMultiplier` ← `CombatDamageListener.onDamage:112,120,132,180` | 稼働 |
| 武器 | `ATK02` | 切れ込み | 与ダメ+15% | 同上 | 稼働 |
| 武器 | `ATK03` | 伸ばす一打 | リーチ+0.25 | `CombatPassiveTree.reachBaseBonus` ← `PassiveService.apply:97,101` (`ENTITY_INTERACTION_RANGE`) | 稼働 |
| 武器 | `ATK04` | さらに届く | リーチ+0.25 | 同上 | 稼働 |
| 武器 | `ATK05` | 剣気 | 剣装備時リーチ+0.25 | `CombatPassiveTree.reachSwordBonus` ← `PassiveService.apply:99,102` + `CombatTreeListener:52-64` | 稼働 |
| 武器 | `ATK06` | 突き | 前方リーチ+0.40 | `CombatTreeListener:32-49` → `CombatTreeService.tryDirectionalReachSwing:243,259,295-297` | 稼働 |
| 武器 | `ATK07` | 薙ぎ | 横幅スイープ攻撃 | `CombatTreeListener:32-49` → `CombatTreeService.tryDirectionalReachSwing:244,260,299-309` | 稼働 |
| 武器 | `ATK08` | 重撃の極み | 会心ダメ+12% | `CombatPassiveTree.masteryDamageMultiplier` ← `CombatDamageListener.onDamage:117` | 稼働 |
| 武器 | `ATK09` | 狩人の瞳 | ボス・精英与ダメ+10% | `CombatPassiveTree.masteryDamageMultiplier` ← `CombatDamageListener.onDamage:115,354-375` | 稼働 |
| 武器 | `ATK10` | 夜刃 | 夜間与ダメ+10% | `CombatPassiveTree.masteryDamageMultiplier` ← `CombatDamageListener.onDamage:116,377-383` | 稼働 |
| 武器 | `ATK11` | アンデッド特効 | アンデッド与ダメ+12% | `CombatPassiveTree.masteryDamageMultiplier` ← `CombatDamageListener.onDamage:114,337-352` | 稼働 |
| 狩猟 | `hunter_quick` | 疾風装填 | 攻撃速度+10%/詠唱+8% | `PassiveService.apply:81-85` + `SkillService.effectiveCastSpeed:1302` + `CombatModeService.effectiveCastSpeed:345` | 稼働 |
| 狩猟 | `hunter_ranged` | 遠距離熟練 | 遠距離ダメ+10% | `CombatDamageListener.onDamage:162` → `DamageMath.basicMultiplier:40` | 稼働 |
| 狩猟 | `hunter_crit` | 急所見切り | 会心率+6% | `SkillService.dealCombatDamage:924` | 稼働 |
| 狩猟 | `hunter_sniper` | 精密狙撃 | 会心ダメ+25%/射程+3.0 | `SkillService.dealCombatDamage:930` + `SkillService.effectiveSkillRange:1307` | 稼働 |
| 狩猟 | `hunter_barrage` | 弾幕展開 | CD短縮+10%/連射・雨ソウル+2 | `SkillService.cast:226-231` + `SkillService.dealCombatDamage:947-954` | 稼働 |
| 狩猟 | `hunter_ks_deadeye` | **死線の射手(KS)** | 会心時3秒スキル+18%＆CD-0.5s | `SkillService.dealCombatDamage:904,956-958` → `triggerDeadeye:1341-1350` (`cooldowns.reduceAll`) | 稼働 |
| 野性 | `hunter_combo` | 連撃の勘 | 剣3段目+15%/コンボ猶予+0.4s | `CombatDamageListener.onDamage:163` + `comboWindowMs:138,332-335` (`DamageMath.comboWindowMs`) | 稼働 |
| 野性 | `hunter_soul_flow` | 魂の奔流 | ソウル上限+20/獲得+15% | `SoulService.cap:23-24` + `SoulService.add:37-38` | 稼働 |
| 野性 | `hunter_heavy_master` | 剛撃 | 重撃ダメ+22%/命中ソウル+6 | `CombatModeService.heavyAttack:294-298` → `SkillService.executeHeavyAttackWithHits:279-296`（※P1-3 あり） | 稼働（要修正） |
| 野性 | `hunter_berserk` | 狂嵐の牙 | 属性ダメ+18%/属性反応+25% | `SkillService.dealCombatDamage:898` + `triggerTrap:1207` + `triggerElementalReaction:986` | 稼働 |
| 野性 | `hunter_vanguard` | 鋼の猟兵 | 最大HP+15%/被ダメ軽減+8%/CC耐性+15% | `PassiveService.apply:90` + `CombatDamageListener.onPlayerDamage:206` + `onPotionEffect:247` | 稼働 |
| 野性 | `hunter_ks_apex` | **百獣の覇気(KS)** | ソウル60+で与ダメ+15%/必殺後6秒+20%＆HP15%回復 | `CombatDamageListener:166-168` + `SkillService:682-690,905-906,1209-1210` | 稼働 |
| 追跡 | `hunter_mark` | 弱点看破 | 印付き対象+12% | `CombatDamageListener:164` + `SkillService:896,1206` | 稼働 |
| 追跡 | `hunter_agility` | 猟師の脚 | 移動+8%/回避CD-12% | `PassiveService.apply:95` + `CombatModeService.effectiveDodgeCdMs:351-353` | 稼働 |
| 追跡 | `hunter_trapper` | 罠師の知恵 | 罠・投網ダメ＆拘束強化+20% | `SkillService.netCast:494-539`, `applyNetControl:562-563`, `triggerTrap:1203-1249` | 稼働 |
| 追跡 | `hunter_shadow_step` | 影踏み | ジャスト回避+80ms/反撃+35% | `CombatModeService.dodge:166` + `tryHandleDodgeInvulnerability:227-231` | 稼働 |
| 追跡 | `hunter_predator` | 追撃の烙印 | 印付き会心+10%/撃破ソウル+15＆俊足 | `SkillService:925` + `CombatDamageListener:105-110,173-179` + `SoulListener.onKill:91-94` | 稼働 |
| 追跡 | `hunter_ks_phantom` | **幻影の狩人(KS)** | 回避時次スキル消費ソウル-50%＆周囲4m雷追撃0.7x | `CombatModeService.dodge:185-188` → `SkillService:200-205,222-224,1352-1411` | 稼働 |

---

## 5. 推奨修正順（再パトロール前の必須対応）

1. **P1-1**: `AttackReachListener.onJoin/onQuit` で委譲中も `reach.clear` 実行、`FuguCombatPlugin.onDisable()` で `passives::clear` 実行、`FuguRpgPlugin.setAttackDelegatedToCombat(false)` で `attackReach::apply` 再適用。
2. **P1-2**: `CombatTreeService.syncAndMigrate` に `rpgBridge != null && rpgBridge.isAvailable()` 条件を追加（未接続時に `rpgMigrated=true` を刻印しない）。
3. **P1-3**: `SkillService.dealCombatDamage` に `boolean hitLanded` 戻り値を導入し、`executeHeavyAttackWithHits` が実命中のみカウントするよう修正。
4. **P1-4**: `CombatDamageListener` の `markCombat` をジョブ判定前に移動し、`CombatTreeService.respec` でソウル上限クランプを追加。
5. **P1-5**: `CombatTreeGui` に `PlayerQuitEvent` での `activeBranch.remove` を追加。
6. **P1-6**: `SoulListener.onKill` で `CombatParticipationService` 報酬対象モブの戦闘 XP 付与を除外し二重計上を解消。

---

## Round 2 Re-Verification

- 実施日: 2026-12-04
- 担当: 独立パトロール Round 2（Gemini 4 Neon）
- クリーンビルド＆単体テスト: `gradlew.bat :fugu-rpg:clean :fugu-combat:clean :fugu-rpg:test :fugu-combat:test --no-daemon --console=plain` — **BUILD SUCCESSFUL（13s） / 全 168 テスト PASS**（`fugu-rpg`: 29 クラス 86 テスト / `fugu-combat`: 22 クラス 82 テスト、失敗・エラー・スキップ 0 件、Round 1 から +7 回帰テスト追加）
- 残存件数: **P0: 0 件 / P1: 0 件 / P2: 5 件**（Round 1 P2 残存 4 件＋新規軽微 1 件）
- **最終判定: PASS**

### Round 1 P1 再検証（6/6 解消）

| ID | 判定 | 実コード根拠（file:line） |
|---|---|---|
| **P1-1** | **解消** | `fugu-rpg/.../AttackReachListener.java:35-46` で委譲中 `onJoin`（L36-39）および `onQuit`（L45）が `reach.clear` を実行。`fugu-combat/.../FuguCombatPlugin.java:226-231` の `onDisable()` で `passives::clear` を `rpgBridge.disconnect()` より前に実行。`fugu-rpg/.../FuguRpgPlugin.java:231-241` の `setAttackDelegatedToCombat(false)` でオンライン全員へ `attackReach::apply` を再適用。回帰テスト `AttackDelegationTest.java:117-157` PASS。 |
| **P1-2** | **解消** | `fugu-combat/.../CombatTreeService.java:75-85` で `if (!data.rpgMigrated() && rpgBridge != null && rpgBridge.isAvailable())` を満たす場合のみ `rpgMigrated(true)` を刻印するよう修正。回帰テスト `CombatTreeTest.java:199-220` PASS。 |
| **P1-3** | **解消** | `fugu-combat/.../SkillService.java:880-888, 890-974` で `dealDirectCombatDamage` / `dealCombatDamage` が `boolean hitLanded`（`!isDummy && (victim.isDead() || after < before - 1.0e-6)`、L956, L973）を返すよう修正。`executeHeavyAttackWithHits`（L282-298）は実命中のみカウントし、`triggerElementalReaction`（L1038-1040）も `!isDummy` で `souls.add` を保護。 |
| **P1-4** | **解消** | `fugu-combat/.../CombatDamageListener.java:118-126, 194-200` で `modeService.markCombat(player)` を `data.job() != CombatJob.HUNTER` 判定より前へ移動。`CombatTreeService.java:194-198, 217-219` でリスペック時に `Math.min(data.souls(), souls.cap(player))` クランプおよび `skillService.clear(playerId)` を実行（`FuguCombatPlugin.java:157-158` で結線済み）。 |
| **P1-5** | **解消** | `fugu-combat/.../CombatTreeGui.java:196-199` に `@EventHandler public void onQuit(PlayerQuitEvent event) { activeBranch.remove(event.getPlayer().getUniqueId()); }` を追加（`FuguCombatPlugin.java:179` でリスナー登録済み）。 |
| **P1-6** | **解消** | `fugu-combat/.../SoulListener.java:95-101` で `CrazyEliteService.TAG_BUFFED`（`fugu_combat_crazy_elite`、`CrazyEliteService.java:28`）・`fugu_elite_leader`・`fugu_hunt_boss`（`CombatParticipationService.java:248-250` と完全一致）を持つモブの `grantCombatXp` をスキップし二重付与を解消。 |

### Round 1 P2 再検証（3 件解消 / 2 件部分解消 / 2 件未変更）＋新規確認

| ID | 判定 | 実コード根拠・残存内容 |
|---|---|---|
| **P2-1** | **解消** | `CombatGui.java:134` が `treeService != null ? treeService.availableSp(player) : data.passivePoints()` を参照するよう統一。 |
| **P2-2** | **残存（P2）** | 武器マスタリー（`ATK01/02/08/09/10/11`）は通常攻撃・投射物専用（`CombatDamageListener.java:111-125, 180`）、`predatorCrit`（L173-175）への `hunter_sniper` +25% 反映および `triggerTrap`（`SkillService.java:1242-1251`）への `deadeyeBuff` +18% 反映は未変更。仕様明記または後続調整で対応可。 |
| **P2-3** | **解消** | `CombatTreeService.java:272-277` でデバウンス判定通過後に `lastSwingMs.put` するよう修正、L312-314 で `!e.isDead()` および非かかし `ArmorStand` 除外を追加。 |
| **P2-4** | **一部解消（P2 残存）** | `CombatCompanionBridge.java:284, 309-313` で S2C の `hasPhantomCharge` 消費ソウル -50% 反映済み、`SkillService.java:1430-1433` で非かかし `ArmorStand` 除外済み。非敵対モブ（村人・ペット・家畜）への `triggerPhantomFollowUp` 命中フィルタ（L1424-1439）のみ引き続き P2 残存。 |
| **P2-5** | **解消** | `RunesGui.java:73-91, 178-181`・`RpgMenusListener.java:38-40, 64-67, 80-82`・`FuguRpgPlugin.java:90` で委譲ガード＋`/passives` リダイレクトを追加。回帰テスト `AttackDelegationTest.java:160-197` PASS。 |
| **P2-6** | **残存（P2）** | `CombatGui.openPassives` 旧フォールバック（`CombatGui.java:393-421, 630-632`、`FuguCombatPlugin.java:164` で `treeGui` 注入済みのため通常非到達）および `SoulListener.onRespawn` 同期適用（`SoulListener.java:147-149`）は未変更。 |
| **P2-7** | **一部解消（P2 残存）** | `CombatPlayer.addCombatXp`（`CombatPlayer.java:287-294`）の `Long.MAX_VALUE` 飽和加算および `docs/batches/B-132-COMBAT-REBORN-P2.md:17, 60` の `29 ノード` 表記を修正済み。`CombatXpCurve.java:28, 42` の `(int)` キャスト上限保護（OP 極端値のみ）および同計画書 L19-21 の各系統 `5 ノード` 表記ズレ（実数 6）は P2 残存。 |
| **新規 P2-8** | **新規（P2）** | `FuguRpgPlugin.setAttackDelegatedToCombat(false)`（`FuguRpgPlugin.java:231-241`）および `RpgTreeBridge.RpgAccess.unbind`（`RpgTreeBridge.java:118-123`）に `isEnabled()` ガードがないため、オンライン中に `FuguRpg` のみ先に手動無効化したあと `FuguCombat` を停止する稀な手順で無効プラグイン側から `attackReach::apply` が走る余地あり（通常停止・`FuguCombat` 単体停止では問題なし）。 |

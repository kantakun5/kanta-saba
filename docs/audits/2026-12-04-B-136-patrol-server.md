# B-136 独立サーバー監査レポート（Patrol A）

- **監査日**: 2026-12-04
- **監査担当**: Patrol A（独立サーバー監査）
- **対象**: B-136（3ツリー 360° 458ノード放射状ルーンツリー＋解放/装備分離＋生活ルーン効果＋魂共通MP改修）サーバー側実装およびクライアントプロトコル互換性
- **判定**: **FAIL（P0: 3件 / P1: 7件 / P2: 8件）** — 特に `SkillService.effectiveAoeBonus()` の無限再帰による即クラッシュ（P0-1）および生活ルーンの無限増殖・保護領域突破（P0-2, P0-3）の修正が必須

---

## 1. 総評・重要項目チェック結果

| 監査領域 | 結果 | 要約 |
|---|---|---|
| プロトコル互換性（`FCS1`/`FCI1`/`FCM1`/`FCA1` & `FCT1`/`FCR1`） | **PASS（P2 軽微差あり）** | 既存 4 チャネル無変更。`FCT1`/`FCR1` のマジック・バージョン・ヘッダ・JSON 全フィールド名 100% 一致。ペイロード長（戦闘85/生活73/職50）も 256KB 上限を大幅に下回る。`isValidAction` に軽微な許容差（P2-4）のみ |
| 解放 vs 装備分離 | **PASS（P2 軽微あり）** | 全ランタイム効果は `equippedGlobalRunes` / `equippedJobRunes` のみを参照し、`unlocked` のみの誤参照は 0 件。`players.yml` 永続化もコア常時装備により非コア全解除後の再読込で正常保持。ただし `unlockRune` は戦闘中制限なし（P2-3） |
| 3本立て SP / XP・永続化・レガシー移行 | **FAIL（P1）** | 3プール SP の独立性・個別リスペック・`FuguRpg` `lifeXp` の `Math.max` 冪等移行は良好。しかしレガシー `ATK01〜11` の移行に「初回移行漏れ」「前提なし孤立ノード化・SP超過」「旧パッシブとの二重適用」の欠陥あり（P1-4） |
| 魂共通 MP・4 キーストーン・I/O 負荷 | **FAIL（P1）** | `SoulService.tickRegen` の `store.save(data)` はメモリ内 dirty フラグのみで 20 秒毎フラッシュのため毎秒ディスク書き込み問題は**なし**。ただし `ks_soul_tyrant` が必殺技で +84% に二重加算（P1-1）、`ks_blood_magic` のコスト消費タイミング（P2-2）に課題 |
| 生活ルーン効果・増殖/荒らし対策 | **FAIL（P0 / P1）** | 鉱石シルクタッチ抑止・作物の完全成熟チェック (`Ageable`) は実装済みだが、**原木ピストン移動/LRU押し出し/再起動での無限増殖**、**地形ブロック無限XP**（P0-2）、**`EventPriority.HIGH` による保護領域突破＋種なし無償再植**（P0-3）、**`lifeDigSpeedPct` 完全未結線**（P1-2）あり |
| 6職キーストーン・スキル結線 | **FAIL（P0 / P1）** | **`SkillService.effectiveAoeBonus()` が無限再帰で全 6 職 45 箇所の AoE スキル発動時に即クラッシュ（P0-1）**。`necromancer_ks_legion_lord`（上限6・LIFE消去・起爆温存）は結線済みだが、`TRAP` へのルーン完全未適用（P1-3）、味方盾強化の対象誤り（P1-6）、`exclusiveGroup` 全ノード未設定＆`frost_reaper` 守護者特化未実装（P1-7）あり |
| `summaryLines` 精度・プッシュ契機 | **概ね PASS（P2）** | Join・職切替・解放・装備切替・リスペックの全契機で `FCT1` プッシュ確認。ただし `assassin_ks_shuriken_storm` の代償がサマリーから欠落（P2-1） |

---

## 2. P0 指摘事項（致命的：クラッシュ・無限増殖・保護突破）— 3 件

### [P0-1] `SkillService.effectiveAoeBonus()` の無限再帰による `StackOverflowError` クラッシュ
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:1728-1733`
- **詳細**:
  ```java
  double effectiveAoeBonus(Player player, CombatStats stats) {
      double base = stats == null ? 0.0 : effectiveAoeBonus(player, stats);
      RuneModifiers mods = activeModifiers(player);
      double runeBonus = mods == null ? 0.0 : mods.aoeBonus();
      return Math.max(-1.5, base + runeBonus);
  }
  ```
  `stats.effectiveAoeBonus()` を呼ぶべき箇所で自身 `effectiveAoeBonus(player, stats)` を再帰呼び出ししている。
- **影響**: 呼び出し元 45 箇所（Hunter 連携重撃/印/雨/炸裂矢/罠T3、Warrior ほぼ全スキル＆重撃、Mage 火球/氷結/聖域/重力/必殺/連携重撃、Assassin 毒刃/千刃/煙幕/起爆/必殺、Priest 癒やし/閃光/イージス/生命/浄化/祝福/必殺、Necromancer 召喚/呪印/大鎌/骨の檻/起爆/霊衣/必殺）はすべて非 null の `CombatStats` を渡すため、**AoE スキルを 1 回でも発動した瞬間にサーバーメインスレッドで `StackOverflowError` が発生**する。
- **修正方針**: `double base = stats == null ? 0.0 : stats.effectiveAoeBonus();` に修正し、単体テストで `effectiveAoeBonus(player, CombatStats.empty())` 等の非再帰呼び出しを検証する。

### [P0-2] 原木の無限増殖（ピストン移動 / LRU 押し出し / 再起動リセット）および地形ブロック無限生活 XP 稼ぎ
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/LifeRuneListener.java:44,51-56,104-130,179-181,192-197`
- **詳細**:
  1. **原木無限増殖**: `placedNonNatural` はメモリ上の最大 4096 件 LRU マップであり、`BlockPistonExtendEvent` / `BlockPistonRetractEvent` を監視せず、サーバー再起動でも消失する。原木はシルクタッチなしでも原木自体をドロップするため、プレイヤーが「原木を設置 → ピストンで 1 マス押す → 破壊」を繰り返す（あるいは 4097 個設置して LRU から押し出す / 再起動後に壊す）だけで `consumePlacedMark()` が `false` になり、`lifeWoodBonusPct`（最大 +142%）による**原木の無限増殖＋生活 XP 無限獲得**が可能。
  2. **地形ブロック無限生活 XP**: `isCommonTerrain(type)`（`STONE`, `COBBLESTONE`, `DIRT`, `SAND` 等）は設置追跡もデバウンスも一切ないため、同じ土や丸石を高速設置・破壊し続けるだけで毎秒数十 XP を得て生活 SP 上限（80 SP）へ即到達できる。
  3. **鉱石ピストン移動**: 鉱石自体は非シルク破壊で消費されるためブロック増殖にはならないが、シルクタッチ済み鉱石を設置→ピストン移動→非シルク破壊することで `lifeOreBonusDropPct` 追加ドロップと `15 lifeXp` を不正取得可能（なお `ANCIENT_DEBRIS` は `dropExtraFromBlock` 内の `!isOre(drop.getType())` により追加ドロップ抑止済み）。
- **修正方針**:
  - `BlockPistonExtendEvent` / `BlockPistonRetractEvent` で `placedNonNatural` キーを移動追従させ、チャンク PDC 等で永続化（または設置座標を永続メタデータ化）する。
  - `isCommonTerrain` も設置ブロック除外または厳格なクールダウン／自然生成判定を導入する。

### [P0-3] `LifeRuneListener.onBlockBreak()` の優先度 `HIGH` による保護領域突破、および種なし無償自動再植
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/LifeRuneListener.java:92,149-175,365-384`
- **詳細**:
  1. `onBlockBreak` は `BlockBreakEvent` を変更しないにもかかわらず `EventPriority.HIGH` で登録されている。保護系プラグイン（WorldGuard / 領地保護等）が `HIGH`（後順）または `HIGHEST` でイベントをキャンセルした場合でも、すでに `LifeRuneListener` が実行済みとなり、**保護された鉱石・原木・作物から追加ドロップ・生活 XP・収穫回復が発生し、さらに 1 tick 後の自動再植タスクまで予約される**。
  2. `consumeOneSeed(loc, player, seedMat)` が `void` で成否を返しておらず、周囲ドロップにもプレイヤーインベントリにも種が存在しない場合（他プレイヤー回収・ホッパー回収・`isDropItems() == false` 等）でも無条件で `target.setType(cropMat, false)` を実行し、**種を消費せず無から作物を生成**する。
- **修正方針**:
  - `onBlockBreak` を `@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)` に変更する。
  - `consumeOneSeed` を `boolean` 返しに変更し、1 個の種を確実に消費できた場合のみ再植を実行する。

---

## 3. P1 指摘事項（重大：計算バグ・未結線・移行欠陥・仕様不一致）— 7 件

### [P1-1] `ks_soul_tyrant`（魂枯れの暴君）が必殺技で与ダメージ +84% に二重加算される
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/core/RuneEffectAggregator.java:326-332`、`fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:1189-1193`
- **詳細**: `ks_soul_tyrant` の説明は「スキル&必殺与ダメ+42%」だが、`RuneEffectAggregator` が `skillDamagePct += 42` と `ultDamagePct += 42` の両方を加算している。一方 `SkillService.dealCombatDamage()` では `mods.skillDamagePct() + (definition.ultimate() ? mods.ultDamagePct() : 0.0)` と合算するため、必殺技に **+84%** が乗ってしまう。
- **修正方針**: `skillDamagePct` は必殺技を含む全スキルに乗るため、`ks_soul_tyrant` からは `ultDamagePct += 42` を削除する。

### [P1-2] `lifeDigSpeedPct`（掘削速度）がランタイム完全未結線（キーストーン含む 5 ノード無効）
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/core/RuneEffectAggregator.java:489,491,499,507,517`、`fugu-combat/src/main/java/dev/fugu/combat/PassiveService.java:148-152`、`fugu-combat/src/main/java/dev/fugu/combat/LifeRuneListener.java:310-316`
- **詳細**: `g_l_dig1` (+12%), `g_l_dig2` (+14%), `g_l_spade_pro` (+20%), `g_l_frontier` (+18%), キーストーン `ks_terra_shaper` (+35%) の 5 ノードが集計する `lifeDigSpeedPct` は、`PassiveService` にも `LifeRuneListener` にも一切参照されていない（採掘速度 `lifeMiningSpeedPct` のみ参照）。結果、整地系 5 ノードの掘削速度バフがゲーム内で 0% になっている。
- **修正方針**: `PassiveService.apply()` でシャベル所持時または生活モード時に `lifeDigSpeedPct` を `Attribute.MINING_EFFICIENCY`（あるいは `LifeRuneListener` の `HASTE` 判定）へ反映する。

### [P1-3] ハンター「罠 (`HunterSkills.TRAP`)」にルーン効果・スキル倍率が完全未適用
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:1609-1678`、`fugu-combat/src/main/java/dev/fugu/combat/core/RuneEffectAggregator.java:1925-1928,1939-1944`
- **詳細**: `SkillService.triggerTrap()` は `dealCombatDamage()` を経由せず独自にダメージ計算しているため、`RuneModifiers`（`damagePct`, `skillDamagePct`, `elementDamagePct`, `bossDamagePct`, `undeadNightPct`, `fullSoulDamagePct`, `critChancePct`, `soulSkillCritPct`, `lifestealPct`）および `RuneEffectAggregator.skillMultiplier()` が一切適用されない。そのため、明示的に `HunterSkills.TRAP` を対象とする `hunter_r_trap1`（罠ダメ+14%）やキーストーン `hunter_ks_trap_chain`（罠ダメ+42%）が罠発動時に機能しない。また `triggerTrap()` 1671 行目は `isDummy` 除外なしでソウルを付与している。
- **修正方針**: `triggerTrap()` の本体ダメージ計算を `dealCombatDamage()` 経由へ統合するか、`RuneModifiers` と `skillMultiplier()` を明示適用し、`!isDummy` 条件を追加する。

### [P1-4] レガシー `ATK01〜11` 移行の「初回移行漏れ」「前提欠落・SP超過」「旧パッシブとの二重適用」
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/CombatTreeService.java:95-105`、`fugu-combat/src/main/java/dev/fugu/combat/PlayerCombatStore.java:110-130`、`fugu-combat/src/main/java/dev/fugu/combat/PassiveService.java:130-137`、`fugu-combat/src/main/java/dev/fugu/combat/CombatDamageListener.java:152-158,285`
- **詳細**:
  1. **初回移行漏れ**: `FuguRpg` に `ATK01〜11` を持つ既存プレイヤーが B-136 で初回ログインすると、`CombatTreeService.syncAndMigrate()` は `data.passives()` にのみ登録して `data.globalRunes()` には登録しない。その直後の保存で `global-runes: [combat_core, life_core]` が書かれるため、次回起動時に `PlayerCombatStore.load()` の `if (row.contains("global-runes"))` が真になり、移行用の `else` 分岐が二度と実行されない。
  2. **孤立ノード化と SP 超過**: `PlayerCombatStore.load()` の移行では `ATK03`→`g_c_reach1`、`ATK08`→`g_c_crit1`、`ATK09`→`g_c_boss`、`ATK10`→`g_c_undead` を前提ノード（`g_c_atk2` 等）なしで直接解放するため、ツリー接続が切れた孤立ノードになり、さらに `combatXp=0`（初期 6 SP）のプレイヤーが合計 7 SP 消費状態になる。
  3. **二重適用**: `passives` と `globalRunes` の両方に効果が残ったまま、`PassiveService`（リーチ）および `CombatDamageListener`（`mastery` と `RuneModifiers`）が両方加算／乗算するため、移行済みプレイヤーだけ火力が二重に増える。
- **修正方針**: 移行処理を一元化し、`globalRunes` への移行時に前提経路または相当 SP を整合させた上で、二重適用を防ぐ設計（旧 `passives` 効果との排他または `ATK` 由来分の相殺）にする。

### [P1-5] ジョブ未選択プレイヤーでグローバル戦闘ルーンの攻撃・防御・回復・CC 耐性（および代償）が無視される
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/CombatDamageListener.java:165-176,343-346,408-411,441-444`
- **詳細**: プレイヤーはジョブ未選択（`data.job() == null`）の状態でも戦闘ルーンを解放・装備でき、`PassiveService.apply()` は最大 HP や移動速度（例: `ks_glass_cannon` の HP-25% 等）を適用する。しかし `CombatDamageListener` の `onDamage` / `onPlayerDamage` / `onRegainHealth` / `onPotionEffect` は `data.job() == null` で早期 return するため、与ダメ・被ダメ軽減・回復補正（`ks_blood_pact` の自然/ポーション回復-50% 代償含む）・CC 耐性が一切働かない。
- **修正方針**: グローバル戦闘ルーン由来の補正・代償はジョブ未選択時にも `onPlayerDamage` / `onRegainHealth` / `onPotionEffect`（および `onDamage`）で適用する。

### [P1-6] Mage / Warrior の味方シールド付与で術者の `shieldStrengthPct` が反映されない
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/MageSkillExecutor.java:89`、`fugu-combat/src/main/java/dev/fugu/combat/WarriorSkillExecutor.java:511`、`fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:1770-1785`
- **詳細**: `PriestSkillExecutor` は 4 引数 `grantAbsorptionShield(player, ally, ...)` で術者のシールド強化を適用しているが、`MageSkillExecutor`（進化聖域の味方盾）と `WarriorSkillExecutor`（進化鉄壁の味方盾）は 3 引数 `grantAbsorptionShield(ally, ...)` を呼んでおり、術者ではなく味方側の `shieldStrengthPct` が参照される。そのため `mage_ks_grand_sanctuary`（盾+25%）や `warrior_ks_iron_fortress`（盾+35%）の恩恵が味方盾に乗らない。
- **修正方針**: 4 引数 `skills.grantAbsorptionShield(caster, ally, ...)` に統一する。

### [P1-7] 全 458 ノードで `exclusiveGroup` が未設定（矛盾キーストーン同時装備可能）＆ `necromancer_ks_frost_reaper`「守護者1体特化」の守護者召喚未実装
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/core/RuneTreeRegistry.java:321,354,561-564,1137,1151`、`fugu-combat/src/main/java/dev/fugu/combat/NecromancerSkillExecutor.java:234-258`
- **詳細**:
  1. `CombatPlayer.unequipExclusiveConflicts()` と `RuneTreeRegistry.canUnlock()` に排他グループ処理が実装されているが、`RuneTreeRegistry.radialNode()` と `jobNode()` はすべて `exclusiveGroup = null` を固定渡ししており、**458 ノード中 1 つも排他グループが設定されていない**。結果、`necromancer_ks_legion_lord`（召喚上限6）と `necromancer_ks_frost_reaper`（上限1）の同時装備や、`ks_soul_tyrant`（自然回復-80%）＋`ks_blood_magic`（自然回復-100%＋HP肩代わり）による代償実質無効化の同時装備が可能になっている。
  2. `necromancer_ks_frost_reaper` の効果文は「守護者1体特化」だが、`NecromancerSkillExecutor.summon()` や `NecroMinionManager` はこのキーストーンを参照しておらず、通常のスケルトンが 1 体だけ残る（守護者化も単体強化も行われない）。
- **修正方針**: 排他関係にすべきキーストーン群（少なくとも `legion_lord` vs `frost_reaper` やソウル 4 キーストーン）へ `exclusiveGroup` を付与し、`necromancer_ks_frost_reaper` 装備時の `summon()` を守護者 1 体召喚（または高ステータス化）に結線する。

---

## 4. P2 指摘事項（軽微・改善推奨）— 8 件

### [P2-1] `assassin_ks_shuriken_storm` の代償が `summaryLines` から欠落 ＆ `ks_blood_magic` 吸血表記の曖昧さ
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/core/RuneEffectAggregator.java:1812,1878-1893`
- **詳細**: `assassin_ks_shuriken_storm` の代償「処刑の一閃ダメ-20%」は `skillMultiplier` のみに実装されており、`buildDrawbackSegments()` の専用 `switch` に含まれていないため `- ` 行が表示されない。また `ks_blood_magic` は `lifestealPct += 5.0` しているため、`summaryLines` に「血魂転換」と並んで全攻撃対象に見える「吸血 +5%」が表示される（実挙動は魂消費スキル限定で正しい）。

### [P2-2] `SkillService.cast()` でスキル実行後に `spendOrBloodMagic()` を呼ぶ順序によるエッジケース
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:326-356`
- **詳細**: `execute()` の後で `spendOrBloodMagic()` を呼ぶため、① `execute()` 内の攻撃命中でソウルが先に回復し HP 肩代わりを回避できる、② `execute()` 中に反射ダメージ等で HP が減少すると `spendOrBloodMagic()` が `false` を返してコスト未払いのまま発動済みになる、というエッジケースがある。

### [P2-3] `unlockRune()` に戦闘中チェックがない点 ＆ 前提ノード単独の装備解除
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/CombatTreeService.java:494-554`、`fugu-combat/src/main/java/dev/fugu/combat/core/CombatPlayer.java:538-540,661-663`
- **詳細**: `toggleRuneEquip()` / `respecRunePool()` は `inCombat` 時に拒否するが、`unlockRune()` は戦闘中でも解放＋自動装備＋属性即時反映が通る。また、前提ノードの装備を OFF にしても下流ノードの装備は維持される（SP 返還はなく代償ノードは全て末端のため実害は小さいが、意図仕様か連結維持すべきか明文化推奨）。

### [P2-4] サーバー／クライアント間 `CombatTreeProtocolCodec.isValidAction()` の許容ルール差分
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/core/CombatTreeProtocolCodec.java:90-139`、`fugu-companion-client/src/main/java/dev/fugu/companion/client/combat/CombatTreeProtocolCodec.java:44-45,144-161`
- **詳細**: サーバーは `OPEN`, `CLOSE`, `REFRESH`, `OPEN:job`, `RESPEC:job` とノード ID 64 文字まで許容するが、クライアント側はこれらを拒否しノード ID 上限 48 文字（現行最大 30 文字のため問題なし）、また `JOB_ID_PATTERN` がハイフン許可でサーバーの 6 職限定チェックと微妙に異なる。現行のクライアント送信アクション範囲では 100% 互換だが、将来 `openTree("job")` を呼ぶとクライアント側で弾かれるため統一推奨。

### [P2-5] `CombatTreeService.grantCombatXp()` の通知 SP が旧ツリー基準 ＆ `/combat rune` 実行時の `FCS1` 即時プッシュ漏れ ＆ `/runes` の `FuguRpg` 依存
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/CombatTreeService.java:249-281`、`CombatCommand.java:468-470`、`fugu-combat/src/main/resources/plugin.yml`、`RuneEffectAggregator.java:1705`
- **詳細**:
  - `grantCombatXp()` のチャット通知 `SP +N` は旧 `CombatPassiveTree` の `totalSp()` 差分で計算されており、3 プール戦闘 SP の増加とズレる場合がある。
  - `/combat rune unlock/toggle/respec` 実行後は `FCT1` をプッシュするが `FCS1` (`companionBridge.pushImmediate`) は呼ばない。
  - 未装備サマリーで案内する `/runes` コマンドは `FuguRpg` (`softdepend`) 側にしか登録されておらず、`FuguRpg` 非導入環境では未定義コマンドになる。

### [P2-6] HUD 表示 CD (`cdMaxMs`) と実 CD の計算順差分 ＆ Warrior 必殺の射程ルーン未反映
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/CombatCompanionBridge.java:332-339`、`SkillService.java:360-373`、`WarriorSkillExecutor.java:679`
- **詳細**: `extraCdMs < 0` の場合、`SkillService` は「%短縮後に固定秒減算」だが、`CombatCompanionBridge` は「固定秒減算後に%短縮」で `cdMaxMs` を算出している。また `WarriorSkillExecutor.ult()` は `skills.effectiveSkillRange(player, stats)` ではなく `stats.effectiveSkillRangeBonus()` のみを加算している。

### [P2-7] `g_c_soul_hit` の発動条件広すぎ ＆ 職切替時のソウル上限クランプ漏れ ＆ `corpseBurst` 最大起爆数 4 固定
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/CombatDamageListener.java:315`、`ClassService.java:46-71`、`NecromancerSkillExecutor.java:471`
- **詳細**:
  - `g_c_soul_hit`「通常3段・重撃命中で魂+3」が `soulOnHitBonus` 経由で 1・2 段目や遠距離通常攻撃すべてに発動する。
  - `ClassService.select()` でソウル上限ボーナスを持つ職から他職へ切り替えても `data.souls()` が新しい `souls.cap(player)` へクランプされない。
  - `necromancer_ks_legion_lord` で 6 体召喚可能でも `corpseBurst` は `maxBursts = 4` 固定。
  - `warrior_ks_thunder_charger` の代償「鉄壁・カウンターダメ-20%」は `WARRIOR_COUNTER` にのみ適用され、進化/T3 鉄壁の反射ダメ (`WARRIOR_GUARD`) には適用されない。

### [P2-8] 仕様書との数値差分 ＆ 生活ルーン細部（満腹代償・水中採掘・バニラ GUI 表示）
- **箇所**: `docs/batches/B-136-RUNE-TREE-SYSTEM.md:4,19-21,28`、`LifeRuneListener.java:270`、`PassiveService.java:148-152`、`CombatGui.java:165-235`
- **詳細**:
  - 計画書は 163 / 457 ノード・SP 上限 50/50/40 の記述が残っているが、実装は 458 ノード（戦闘 85 + 生活 73 + 6 職 × 50）・SP 上限 80/80/60（初期 6/6/5）。
  - `LifeRuneListener.onFoodChange()` の満腹消費増ペナルティは `player.isSprinting()` 時のみ発動するため、建築系キーストーン `ks_scaffold_master` の代償が実プレイで発動しにくい。
  - `ks_abyss_diver`「常時水中採掘(+30%)」は `MINING_EFFICIENCY` のみで `Attribute.SUBMERGED_MINING_SPEED` を使っていない。
  - バニラ `/combat` ハブ GUI (`CombatGui`) のステータス表示に `RuneModifiers` が反映されていない（Companion HUD 側には反映済み）。

---

## 5. 良好に実装されている点（確認済み PASS 項目）

- **既存プロトコル完全保護**: `FCS1`/`FCI1`/`FCM1`/`FCA1` に破壊的変更なし。`FCT1`/`FCR1` は完全独立チャネルでサーバー・クライアントのバイナリヘッダ・JSON スキーマが 100% 一致。
- **解放 vs 装備の分離徹底**: ランタイム効果計算（`RuneEffectAggregator`, `SkillService`, `CombatCompanionBridge`, `LifeRuneListener`, `RuneTreeBridge`）はすべて `equipped*` セットのみを参照し、未装備ノードの誤発動なし。
- **永続化のコア保護と空装備対策**: `ensureRuneCores()` によりコアが常に `equipped*` に含まれるため、非コアを全解除して保存・再起動しても `row.contains("equipped-global-runes")` が正しく機能し解除状態が維持される。
- **3 プール独立性と `FuguRpg` `lifeXp` 冪等性**: `combat` / `life` / 6 職ごとの `job` SP・リスペックは完全に独立。`lifeXp` は `Math.max(data.lifeXp(), liveXp)` で再起動を跨いでも損失・二重増加なし。
- **ディスク I/O 安全性**: `SoulService.tickRegen()` は `store.save(data)`（メモリ dirty フラグ）のみを呼び、20 秒毎の `store::flush` でアトミック置換保存するため毎秒 I/O 負荷は発生しない。
- **属性クリーンアップ**: `PassiveService` は 10 個すべての `NamespacedKey` を `apply()` 前に除去・再適用し、`clear()`（ログアウト・プラグイン停止時）で確実に全削除している。
- **ネクロマンサー召喚の基本安全性**: `NecroMinionManager` の LIFE モード自動消去、上限超過時の古いミニオンからの切り詰め (`trimToCap`)、プレイヤー/村人/ゴーレム/テイム済み保護、再起動時の孤立ミニオン掃除が堅実に実装されている。

---

## 6. Round 2 再監査結果（2026-12-04）

- **再監査担当**: Patrol A（Round 2 独立サーバー監査）
- **判定**: **PASS（残件 P0: 0件 / P1: 0件 / P2: 5件）**
- **テスト実行結果**: `JAVA_HOME=./tools/jdk-25 ./gradlew.bat :fugu-combat:test --rerun-tasks` → **BUILD SUCCESSFUL（全件 PASS）**

### 6.1 P0 / P1 修正検証（全 10 件 PASS）

| ID | 対象 | 検証結果 | 確認箇所・根拠 |
|---|---|---|---|
| **P0-1** | `SkillService.effectiveAoeBonus()` 無限再帰 | **PASS（修正済）** | `SkillService.java:1812-1817` で `stats.effectiveAoeBonus()` を呼び出すよう修正済み。`CombatStats.java:116-118` も非再帰であることを確認 |
| **P0-2** | `LifeRuneListener` 設置追跡・ピストン・地形 XP | **PASS（修正済）** | `LifeRuneListener.java:51-53,73,110-136,185-203,340-424`：鉱石・原木・一般地形の設置座標をチャンク PDC (`life_placed_blocks`, `LONG_ARRAY`, 上限 `2048`/チャンク) へ永続化。`BlockPistonExtendEvent` / `BlockPistonRetractEvent` は 2 パスの `handlePistonMove()` で隣接ブロックを上書きせず追従（チャンク跨ぎも安全）。破壊時に `consumePlacedMark()` で削除し、地形生活 XP は `allowTerrainXp()` で 5 秒あたり最大 20 XP にレート制限 |
| **P0-3** | `LifeRuneListener.onBlockBreak()` 優先度・種消費 | **PASS（修正済）** | `LifeRuneListener.java:98,172,526-550`：`EventPriority.MONITOR, ignoreCancelled = true` へ変更。`consumeOneSeed()` が `boolean` を返し、周辺ドロップまたはインベントリから 1 個消費できた場合のみ再植を実行 |
| **P1-1** | `ks_soul_tyrant` 必殺技二重加算 | **PASS（修正済）** | `RuneEffectAggregator.java:326-331`：`skillDamagePct += 42` のみ加算（`ultDamagePct` 削除済み）。`RuneTreeSystemTest` で `ultDamagePct == 0` を検証済み |
| **P1-2** | `PassiveService` `lifeDigSpeedPct`・`ks_abyss_diver` 結線 | **PASS（修正済）** | `PassiveService.java:51,70,96-101,160-172,181-196`：LIFE モードかつシャベル所持時に `lifeDigSpeedPct` を `MINING_EFFICIENCY` へ反映（`CombatTreeListener` のホットバー/スワップで再適用）。`ks_abyss_diver` を `SUBMERGED_MINING_SPEED` (+30%) へ結線し、`clear()` で全 11 キーを確実に削除 |
| **P1-3** | `SkillService.triggerTrap()` ルーン適用・ダミー除外 | **PASS（修正済）** | `SkillService.java:1617-1762`：`RuneModifiers` および `RuneEffectAggregator.skillMultiplier(..., HunterSkills.TRAP, ...)` を適用。ソウル付与は `!isDummy` を含む `hitLanded` ガード付き |
| **P1-4** | レガシー `ATK01〜11` 移行・二重適用抑止 | **PASS（修正済）** | `CombatTreeService.java:99-112,282-376`, `PlayerCombatStore.java:110-116`, `CombatPlayer.java:511-523`, `PassiveService.java:139-149`, `CombatDamageListener.java:154-162`：`syncAndMigrate()` と `PlayerCombatStore.load()` の双方で冪等な `migrateLegacyAtkRunes()` を実行。`bestChainTo()` で `combat_core` からの前提経路を補完し孤立ノード 0 件・`spentSp <= totalSp` を保証。非コア戦闘ルーン装備中 (`hasNonCoreCombatRune()`) は旧 `WeaponMastery` のダメージ・リーチを完全抑止 |
| **P1-5** | ジョブ未選択時のグローバル戦闘ルーン適用 | **PASS（修正済）** | `CombatDamageListener.java:146-342,362-409,432-450,453-501`：`data.job() == null` でも与ダメ・被ダメ軽減・回復補正（`potionNaturalHealScale` 代償含む）・CC 耐性・吸血を適用しつつ、ジョブ固有処理（コンボ・ソウル・回避/反撃・従者等）は `hasJob` で安全に保護 |
| **P1-6** | Mage / Warrior 味方シールドの術者強化反映 | **PASS（修正済）** | `MageSkillExecutor.java:89` および `WarriorSkillExecutor.java:511` を 4 引数 `skills.grantAbsorptionShield(caster, ally, ...)` へ統一（全職の味方シールド付与箇所を確認済み） |
| **P1-7** | `exclusiveGroup` 割り当て＆`necromancer_ks_frost_reaper` 実装 | **PASS（修正済）** | `RuneTreeRegistry.java:629-632,1205,1219`：`soul_doctrine`（ソウル 4 キーストーン）と `necro_summon_doctrine`（`legion_lord` / `frost_reaper`）を付与し、`canUnlock()` の `EXCLUSIVE_CONFLICT` と `CombatPlayer.unequipExclusiveConflicts()` で解放・装備切替を確実に制御。`NecromancerSkillExecutor.java:248-258` と `NecroMinionManager.java:149-294,463-475,574-576` で上限 1 体の強化守護者「氷霜の死霊守護者」（HP 2.5 倍・ATK 2.2 倍・鈍足＋雪パーティクル）を召喚 |

### 6.2 P2 修正確認および残存 P2（5 件）

#### 修正済み P2
- **P2-1（解消）**: `RuneEffectAggregator.java:1805-1815,1890` で `assassin_ks_shuriken_storm` の代償を `summaryLines` へ追加し、`ks_blood_magic` の表記を「魂技吸血 +5%」へ明確化（通常吸血から 5% を差し引き二重表記も解消）。
- **P2-2（概ね解消・軽微注記あり）**: `SkillService.cast()`（`330-353`）で実行前に `spendOrBloodMagicWithReceipt()` を実行し、`execute()` が `false` を返した場合に `refundSpend()` でソウルと HP を返還する構成へ修正済み。全 Executor の `return false` 経路がダメージ・ソウル獲得前の早期返却であることも確認済み。
- **P2-4（解消）**: `fugu-companion-client/.../CombatTreeProtocolCodec.java:33-46,145-172` がサーバー側と完全一致（`OPEN`/`CLOSE`/`REFRESH`/`OPEN:job`/`RESPEC:job`、64 文字ノード ID、6 職厳密チェック）。
- **P2-5（一部解消）**: `CombatTreeService.grantCombatXp()` の通知を `combatPoolTotalSp` 基準へ修正、`CombatCommand.combatRune()` に `companionBridge.pushImmediate()` を追加済み。
- **P2-6（解消）**: `CombatCompanionBridge.java:332-345` の `cdMaxMs` 計算順を `SkillService.java:368-381` と完全一致させ、`WarriorSkillExecutor.ult()`（`679`）へ `skills.effectiveSkillRange(player, stats)` を反映済み。
- **P2-7（一部解消）**: `ClassService.select()`（`76-78`）でソウル上限クランプ追加（`FuguCombatPlugin.java:84` で `setSoulService` 結線済み）、`NecromancerSkillExecutor.corpseBurst()`（`486`）の上限を `Math.max(4, capForOwner)` へ拡張、`RuneEffectAggregator.java:1998-2002` で `WARRIOR_GUARD` に `warrior_ks_thunder_charger` の -20% 代償を適用済み。
- **P2-8（一部解消）**: `ks_abyss_diver` の `SUBMERGED_MINING_SPEED` 結線済み。

#### 残存 P2（リリース阻害なし・今後の改善推奨）— 5 件
1. **[P2-R2-1 / 旧 P2-2 補足]** `SkillService.cast()`（`345-350`）で `execute(...)` が万一 `RuntimeException` を送出した場合に `try/catch` で `souls.refundSpend(player, spendReceipt)` を呼ぶ防御処理がない（また対象不在で `false` を返すスキルでも血魂転換の演出音/パーティクルと `modeService.onSkillCast()` が先に走る）。
2. **[P2-3 継続]** `CombatTreeService.unlockRune()` に戦闘中制限がなく、前提ノード単独の装備解除が可能。
3. **[P2-5 一部継続]** 未装備サマリー等で案内する `/runes` コマンドは `FuguRpg` (`softdepend`) 側に依存しており、`fugu-combat/src/main/resources/plugin.yml` には未登録。
4. **[P2-7 一部継続]** `g_c_soul_hit`（説明「通常3段・重撃命中で魂+3」）が `CombatDamageListener.java:324` で通常 1・2 段目や遠距離通常攻撃にも加算される。
5. **[P2-8 一部継続]** 計画書（`docs/batches/B-136-RUNE-TREE-SYSTEM.md`）の数値差分、`LifeRuneListener.onFoodChange()`（`276`）の満腹代償がスプリント時限定である点、バニラ `/combat` GUI のステータス表示への `RuneModifiers` 未反映。

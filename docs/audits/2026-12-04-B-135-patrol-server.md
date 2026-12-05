# B-135 独立コードパトロール A（Server: `fugu-combat` 全 6 戦闘職・48 スキル・48 進化・5 新 Executor・NecroMinionManager）

- **監査日**: 2026-12-04
- **担当**: Independent Code Patrol A (`agy-neon`)
- **対象範囲**: `fugu-combat`（ソースコード静的全量監査／コード変更なし・Gradle 実行なし）
  1. コアカタログ・永続化（`CombatJob`, `CombatSkills`, `CombatEvolutions`, `ElementType`, `WeaponPowerMath`, `CombatPlayer`, `PlayerCombatStore`, `HunterSkills`, `HunterEvolutions`）
  2. ネクロマンサー死霊ミニオン安全性（`NecroMinionManager`, `NecromancerSkillExecutor`）
  3. 新規 5 職スキル実行エンジン＆戦闘基盤（`Warrior/Mage/Assassin/Priest/NecromancerSkillExecutor`, `SkillService`, `CombatModeService`, `CombatDamageListener`, `SoulListener`, `FuguCombatPlugin`, `ElementalReactionService`）
  4. 多職対応サービス・GUI・鍛冶・コマンド・ブリッジ（`ClassService`, `CombatGui`, `CombatCommand`, `CombatStatsService`, `CombatParticipationService`, `SkillForgeService`, `SkillForgeGui`, `SkillItemFactory`, `CombatCompanionBridge`, `CombatHud`, `UniqueEffects`, `CombatMotionBroadcaster`, `CombatStudioService`）
- **総合判定**: **PASS**（Round 2 再検証：**P0: 0 / P1: 0 / P2: 2**〔軽微残余のみ〕｜Round 1: FAIL〔P0: 3 / P1: 6 / P2: 8〕）

---

## 1. 判定サマリー

| 重要度 | 件数 | 主な内容 |
|---|---:|---|
| **P0（クラッシュ / エクスプロイト / データ消失 / PvP グリーフ / 恒久無敵）** | **3** | 他職保存済みロードアウトの一括分解データ消失・スターター再配布による「狩人の証」無限増殖・`wraithArmor` 被弾反撃の Thorns/ガーディアン棘による同期無限再帰 |
| **P1（機能破綻 / 回帰 / 保護欠落 / 危険テレポート）** | **6** | `mage_blink` 壁抜け＆窒息・`assassin_shadow_step` 窒息確定フォールバック＆崖落下・味方ミニオン誤爆＆ペット攻撃未遮断・転職/死亡時クリア欠落による複数職バフ/DR 多重スタック・`/loadout set` 経由の他職サブステ持ち込み・新 5 職 40 スキルの `UniqueEffects` 全未実装 |
| **P2（軽微エッジケース / 改善余地）** | **8** | 鍛冶 GUI 45 枠上限・`BOOK` の武器基礎値未対応・ミニオン退避時の `byEntityId` 遅延削除・`corpseBurst` 無制限連鎖・`priest_heal` 余剰バリア判定・`SPECTATOR` 回復対象混入・遅延タスク/進化説明の細部不整合・非スターター所持時の初期ロードアウト上書き |

---

## 2. 良好確認済み項目（OK）

- **コアカタログ整合**: 6 職（`HUNTER`, `WARRIOR`, `MAGE`, `ASSASSIN`, `PRIEST`, `NECROMANCER`）・48 スキル（各職通常 7＋必殺 1、スターター 4）・48 進化・全 48 スキルの基本/進化 `ElementType` 定義・`CombatStudioService.CANONICAL_CLIPS` 全 96 クリップが過不足なく整合。
- **既存ハンター＆旧データ互換**:
  - `HunterSkills` / `HunterEvolutions` は定数・メソッドとも 100% 互換維持。ハンターのスキル実行処理も無退行。
  - 旧 `players.yml`（`job-loadouts` なし、または廃止された `job: farmer` / `miner` を含む行）も例外なく読み込み可能。
- **ワイヤプロトコル完全無変更**: `git diff` にて `CombatProtocolCodec`（`FCS1` / `FCI1`）・`CombatMotionCodec`（`FCM1`）・`CombatActorMotionCodec`（`FCA1`）が 1 バイトも変更されていないことを確認。`CombatCompanionBridge` のスナップショット構築・`ready` 判定（職一致チェックあり）・武器アイコンフォールバックも正常。
- **GUI レイアウト＆自動装備**: `CombatGui.openClass` の 6 職配置 `{10, 11, 12, 14, 15, 16}`（27 枠チェスト・中央 13 番空き・26 番戻る）は重複なし。`CombatStatsService.autoEquipBest` および `CombatGui.openLoadout` の所持一覧は現在職フィルタが正しく機能。
- **ミニオン基本安全機構**: 1 人上限 4 体、`setPersistent(false)` によるチャンク保存リーク防止、死亡時ドロップ＆経験値 0、`SoulListener.onKill` の `fugu_combat_minion` 除外、ログアウト（`onQuit`）・生活モード切替（`CombatModeService.setMode`）・プラグイン停止（`onDisable`）時の即時全回収は正常動作。
- **無敵・軽減の恒久化なし**: `guards` / `counters` / `invulnUntilMs` / `aegisUntilMs` / `wraithArmor` はすべて `System.currentTimeMillis()` の期限判定付きで、ログアウト・`onDisable` 時にクリアされ、`VOID`/`SUICIDE`/`KILL`/`STARVATION`/`DROWNING` は無敵・カウンター対象から適切に除外されている。
- **回復安全ガード**: `SkillService.healEntity` は `null`・オフライン・死亡・HP0 以下を除外し、`healingPercent`（上限 +300%）を適用しつつ `maxHealth` 以下へクランプするため、通常呼び出しで負数・上限超過 HP クラッシュは起きない。

---

## 3. P0 指摘事項（ブロッカー：3 件）

### [P0-1] `SkillForgeService.bulkDismantle` が他 5 職の保存済みロードアウト装備スキルを無保護で破壊（データ消失）
- **箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillForgeService.java:463-498`（`bulkDismantleCandidates`, `protectedUids`）
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillForgeService.java:662-678`（`cleanupAfterDismantle`）
- **原因**:
  - `protectedUids(CombatPlayer data)` が現在のアクティブ職の `data.loadout()` / `data.loadoutUid(s)` のみを参照しており、他 5 職の保存済みロードアウト（`data.jobLoadouts()` / `data.jobLoadoutUids()`）を一切参照していない。
  - `SkillForgeGui.openBulkConfirm`（435 行目）は「`※装備中・ロック中は自動で除外されます`」と明示しているが、別職へ転職した状態で「コモン一括分解」または「レア以下一括分解」（`/skillforge bulk common|rare` 含む）を実行すると、**他 5 職のロードアウトに装備中の全スキル（スターターおよび未ロックの Lv5 進化済みレア等）が一括削除される**。
  - さらに単体分解時の `cleanupAfterDismantle` もアクティブ職の `loadout` のみを更新するため、他職の保存済みロードアウトに削除済み UID・スキル ID の孤立参照が残留する。
- **修正方針**:
  - `protectedUids(CombatPlayer data)` で `data.jobLoadouts()` / `data.jobLoadoutUids()` の全職分（保存済み UID および各保存済み `skillId` の `bestSkill`）を保護集合へ追加する。
  - `cleanupAfterDismantle` でも全 `jobLoadouts` / `jobLoadoutUids` を走査して削除済み UID を置換・クリアする。

### [P0-2] `ClassService.select` のスターター無条件再配布による「狩人の証」無限増殖エクスプロイト
- **箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/ClassService.java:47-49`（`if (!hasAnySkillForJob(player, job)) { giveStarter(player, job); }`）
  - `fugu-combat/src/main/java/dev/fugu/combat/core/CombatPlayer.java` / `PlayerCombatStore.java`
- **原因**:
  - 職ごとのスターター付与済みフラグが永続化されておらず、「その職のスキルを 1 個も所持していないか」だけで毎回 4 個のスタータースキル（分解で狩人の証 +4）を配布している。
  - **再現手順 A（単職ループ）**: 任意の職のスターター 4 個をすべて分解（証 +4）→ `/class <同じ職>` を実行 → `hasAnySkillForJob` が `false` になり新品スターター 4 個が再付与される → 無限ループ。
  - **再現手順 B（P0-1 併用）**: `/class warrior` → `/class hunter` → コモン一括分解（証 +4）→ `/class warrior`（新品スターター 4 個再付与）→ 無限ループ。
  - コスト 0・CD 0 で「狩人の証」を無制限に生成でき、Lv5 強化・進化・エピック必殺鍛造・レジェンダリー昇格・サブステ再抽選がすべて無料で無制限に実行できてしまう。
- **修正方針**:
  - `CombatPlayer` および `players.yml` に職ごとのスターター付与済み集合（例: `starterJobs` / `starter-jobs`）を永続化し、1 職につき初回 1 回のみ付与する（旧 `players.yml` ロード時は、既にスキルを所持している職や現職を付与済み扱いに移行）。

### [P0-3] ネクロマンサー進化「不死王の外套（`wraithArmor`）」被弾反撃の同期無限再帰（`StackOverflowError` / 即死ループ）
- **箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatDamageListener.java:264-269`（`onPlayerDamage`）
  - `fugu-combat/src/main/java/dev/fugu/combat/NecromancerSkillExecutor.java:143-159`（`onOwnerDamaged`）
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:1271-1278`（`runSkillDamage`）
- **原因**:
  - `CombatDamageListener.onPlayerDamage` が `DamageCause.THORNS` を除外しておらず、再入ガードも持たないまま `necromancerExecutor.onOwnerDamaged` を呼び出す。
  - `NecromancerSkillExecutor.onOwnerDamaged` は `WraithState` を消費せず、再入ガードも ICD（内部クールダウン）も無しに `living.setNoDamageTicks(0)` → `skills.dealDirectCombatDamage(...)` → `living.damage(finalDamage, player)` を同期実行する。
  - 攻撃者がガーディアン／エルダーガーディアン（棘反射）や Thorns 防具装備 Mob の場合、`living.damage(...)` 内部で同期的に `EntityDamageByEntityEvent(damager=mob, entity=player, cause=THORNS)` が再発火し、`onPlayerDamage → onOwnerDamaged → living.damage → THORNS` が無限再帰して `StackOverflowError` または即死ループを引き起こす。
  - さらに `SkillService.runSkillDamage` が `skillDamage.set(true)` / `finally { skillDamage.remove(); }` でネスト非対応のため、再帰時に内側 `finally` が外側の `skillDamage` フラグを消してしまう欠陥もある。
- **修正方針**:
  - `onPlayerDamage` で `event.getCause() == DamageCause.THORNS` および反射元ダメージ時は `onOwnerDamaged` を呼ばない。
  - `NecromancerSkillExecutor.onOwnerDamaged` に `ThreadLocal<Boolean>` 再入ガードとプレイヤー単位の ICD（例: 500ms）を追加する。
  - `SkillService.runSkillDamage` をネスト深度カウント（または前回値の保存・復元）に変更する。

---

## 4. P1 指摘事項（要修正：6 件）

### [P1-1] `mage_blink` の安全テレポート判定不備（1 マス隙間壁抜け・小数 Y 天井窒息・Y 境界/頭上溶岩未検査）
- **箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/MageSkillExecutor.java:384-407`（`blink`）
  - `fugu-combat/src/main/java/dev/fugu/combat/MageSkillExecutor.java:584-595`（`findSafeBlinkLocation`）
- **詳細**:
  1. **壁抜け**: `rayTraceBlocks` は目線（`y + 1.62`）から撃つ一方、`findSafeBlinkLocation` は足元（`origin`）から `d = clearDist` → `0` へ**逆順**探索する。目線高さに 1 マスの窓・ハーフブロック・柵等の隙間があると `clearDist = maxDist` になり、壁の向こう側の空間が先に見つかって固体壁を貫通テレポートできる。
  2. **天井窒息**: 3D 視線方向 `dir` により `candidate.y` が小数（例 `64.8`）になった場合、プレイヤー頭頂は `66.6`（ブロック `y=66`）に達するが、判定は `y` と `y+1`（`64`, `65`）のみのため `y=66` が固体ブロックだと頭が埋まって窒息する。また `head` の溶岩・ポータル・水平幅 `0.6m` 干渉も未検査。
  3. **ワールド Y 境界未検査**: `world.getMinHeight()` / `world.getMaxHeight() - 2` のチェックがなく、下方向ブリンクで奈落側へ転移可能。
- **修正方針**: 前方探索（`0 → clearDist` で最初の障害物直前を採用）へ改め、全候補点で Y 境界・プレイヤー AABB 全体（`y`, `y+1`, `Math.floor(y + 1.8)`, 水平 `±0.3`）・`isPassable()`・非溶岩/非ポータルを検証する。

### [P1-2] `assassin_shadow_step` / `assassinHeavy` の `computeSafeBehind` が安全失敗時に固体ブロック内へ窒息テレポート＆崖・溶岩未防止
- **箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/AssassinSkillExecutor.java:146-150`（`assassinHeavy`）
  - `fugu-combat/src/main/java/dev/fugu/combat/AssassinSkillExecutor.java:157-167`（`shadowStep`）
  - `fugu-combat/src/main/java/dev/fugu/combat/AssassinSkillExecutor.java:472-494`（`computeSafeBehind`）
- **詳細**:
  1. **窒息確定フォールバック**: 1 マス高空間にいる背の低い敵（シルバーフィッシュ・洞窟グモ・子どもゾンビ・スライム等）に対して `1.5, 1.0, 0.5, 0.0` の全候補で `head` が固体ブロックとなり失敗した場合、493 行目が無条件に `return targetLoc.clone();` を返し、プレイヤーを固体ブロック内へテレポートさせて窒息させる。
  2. **小数 Y・頭上溶岩・奈落/崖**: `world == null`・`minHeight..maxHeight`・`y + 1.8` 頭頂・`head != LAVA` が未検査。また崖縁やエンド島端・溶岩池脇の Mob・飛行 Mob の背後を取った際に足場検査がなく、そのまま奈落や溶岩へ落下させる。
- **修正方針**: 安全な着地候補が見つからない場合は `null`（または元の `player.getLocation()`）を返してテレポートをスキップし、全候補で AABB・非溶岩・Y 境界・直下数ブロック以内の足場（非奈落/非溶岩）を検証する。

### [P1-3] 死霊ミニオンのフレンドリーファイア保護＆ターゲット隔離の抜け
- **箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/NecroMinionManager.java:318-368`（`onMinionTarget`, `onMinionDamage`）
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:418, 564, 573, 680, 836, 1013, 1360, 1393, 1507, 1803`
  - `fugu-combat/src/main/java/dev/fugu/combat/ElementalReactionService.java:166-175`
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatTreeService.java:307-314`
- **詳細**:
  1. **他プレイヤー・ハンタースキル・属性反応による味方ミニオン誤爆／破壊**: `NecroMinionManager.onMinionDamage`（364 行目）はオーナー本人からの攻撃のみキャンセルしており、パーティメンバーや他プレイヤーからの攻撃を防がない。さらにハンター系スキル（`hunterHeavy`, `mark`, `net`, `blast`, `ult`, `trap`, `rain`, `triggerPhantomFollowUp`）、`ElementalReactionService.applySplash`（過負荷・燃焼拡散）、`CombatTreeService.tryDirectionalReachSwing` のすべてで `fugu_combat_minion` タグ除外が抜けているため、共闘中の味方のスキルや属性反応でミニオンが誤爆・即死する。
  2. **ペット・ゴーレム等へのターゲット未遮断**: `onMinionTarget`（327 行目）および `onMinionDamage`（342 行目）は `Player` / `AbstractVillager` / `isMinion` のみを遮断しており、プレイヤーの飼い慣らしペット（`Tameable`）・`Golem`（アイアンゴーレム等）・非ダミー `ArmorStand` への攻撃をブロックしていない。
- **修正方針**:
  - `onMinionDamage` で「全プレイヤー（およびその発射物）」からの対ミニオンダメージをキャンセルする。
  - `SkillService` のハンター系対象判定、`ElementalReactionService.applySplash`、`CombatTreeService.tryDirectionalReachSwing` で `TAG_MINION` を除外する。
  - `onMinionTarget` / `onMinionDamage` で `Tameable`（`isTamed()`）・`Golem`・非ダミー `ArmorStand` を追加遮断する。

### [P1-4] 転職時・死亡時の戦闘状態即時クリア欠落＆戦闘中ジョブ切替無制限による複数職 DR/バフ多重スタック
- **箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/ClassService.java:27-60`（`select`）
  - `fugu-combat/src/main/java/dev/fugu/combat/SoulListener.java:104-111`（`onDeath`）
  - `fugu-combat/src/main/java/dev/fugu/combat/FuguCombatPlugin.java:81`
- **詳細**:
  - `ClassService.select()` が `skillService.clear(playerId)` / `minionManager.despawnAll(playerId)` を呼ばず、戦闘中チェック（`modeService.inCombat(player)`）もない。そのため、ネクロマンサーから他職へ転職しても最大 10 ticks ミニオンが残留するうえ、ソロプレイヤーが戦闘中に `/class priest` → `/class warrior` → `/class necromancer` と連続切替することで、**3 職の被ダメ軽減（`0.70 × 0.60 × 0.80 = 0.336x`）と複数職の与ダメバフ（`blessing +25%`＋`warcry +25%`＋`ult +20%`）・回復陣を単独で多重スタック**できる。
  - また `SoulListener.onDeath` も `skillService.clear(playerId)` を呼ばないため、10 ticks（500ms）以内の高速リスポーンで `NecroMinionManager.tick()` の `owner.isDead()` 監視をすり抜け、死霊ミニオンや防御バフ（`guards`, `counters`, `wraithArmor`, `invulnUntilMs`）が死亡を跨いで生存してしまう。
- **修正方針**:
  - `ClassService` に `SkillService` と `CombatModeService` を配線し、転職時に即時 `skillService.clear(playerId)` を実行、さらに戦闘中（`inCombat`）の転職を禁止（または制限）する。
  - `SoulListener.onDeath` でも `skillService.clear(event.getEntity().getUniqueId())` を実行する。

### [P1-5] `/loadout set` 経由で他職スキルを装備でき、`CombatStatsService.equipped()` で他職レジェンダリーサブステを不正加算可能
- **箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatGui.java:737-803`（`assignUid`, `assign`, `setLoadoutSlot`）
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatStatsService.java:38-94`（`equipped`, `resolveSlot`）
- **詳細**:
  - `CombatGui.openLoadout` と `CombatStatsService.autoEquipBest` は現在職フィルタを持つが、`/loadout set <1-6> <skillId>` / `/combat loadout set <1-6> <skillId>` から呼ばれる `CombatGui.setLoadoutSlot` は所持判定のみで職一致チェックをしていない（`assignUid` / `assign` も未検査）。
  - `CombatStatsService.equipped()` / `resolveSlot()` も職一致を見ずにスロットのサブステを合算するため、他職のレジェンダリースキルを空き枠に差し込むだけでサブステ（与ダメ・クリ率・CD 短縮等）を不正に上乗せできる。
- **修正方針**: `CombatGui.setLoadoutSlot` / `assignUid` / `assign` で `definition.jobId().equals(data.job().id())` を強制し、`CombatStatsService.resolveSlot` でも他職スキルを無効化する。

### [P1-6] 新規 5 職・40 スキルすべてで `UniqueEffects`（固有 I / II / III）が Lore 表示のみで実行処理が一切未実装
- **箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/UniqueEffects.java:60-259`
  - `WarriorSkillExecutor.java` / `MageSkillExecutor.java` / `AssassinSkillExecutor.java` / `PriestSkillExecutor.java` / `NecromancerSkillExecutor.java` / `SkillService.java`
- **詳細**:
  - 全ソースを `uniqueTier` で検索した結果、実行時に `item.uniqueTier()` を参照しているのはハンター 8 スキルのみ。新規 5 職の 5 Executor および `SkillService.cast` では `item.uniqueTier()` の参照が **0 件**。
  - 一方でアイテム・GUI・鍛冶画面では全 40 スキルに具体的な数値効果（例: `固有II: CD -2s`、`固有III: 撃破でCD -10s`、`固有I: 従者HP +25%`）が金文字で表示され、エピック必殺鍛造でも「`固有II＋ランダムサブステ2枠付き`」として狩人の証 25 を消費させている。通貨消費を伴う中核仕様が完全に空振りしている。
- **修正方針**: 5 Executor（および CD 短縮・撃破 CD 還元は `SkillService`）で `item.uniqueTier()` に応じた Tier I/II/III 効果を実装するか、段階導入なら未実装テキストを `UniqueEffects` から除去して実装と一致させる。

---

## 5. P2 指摘事項（軽微・改善余地：8 件）

### [P2-1] `SkillForgeGui.openList` が 45 枠固定でページング／職フィルタなし
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/SkillForgeGui.java:52-56`
- **詳細**: 6 職体制ではスターターだけで 24 枠を占有するため、ドロップが 22 個以上貯まると 46 個目以降が鍛冶 GUI 上に表示されず操作不能になる。職タブまたはページ送りの追加を推奨。

### [P2-2] `WeaponPowerMath.isWeaponMaterial` に `BOOK` / `ENCHANTED_BOOK` が未登録
- **箇所**: `WeaponPowerMath.java:53-67`, `CombatJob.java:30`, `CombatDamageListener.java:160-165, 478-489`
- **詳細**: `CombatJob.MAGE`（`杖・本・トライデント／剣`）および `isMageWeapon` は本を武器扱いするが、`WeaponPowerMath.isWeaponMaterial` に含まれないため、本装備時は武器基礎値が最低値 `6.0` 固定かつ近接殴り時のコンボ・モーション送信が発火しない。

### [P2-3] `NecroMinionManager.spawnMinion` の上限超過退避時に `byEntityId` からの即時削除が抜けている
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/NecroMinionManager.java:105-108`
- **詳細**: `list.remove(0); removeMinionEntity(oldest);` の直後に `byEntityId.remove(oldest.entityId())` が抜けている（最大 10 ticks 後の `tick()` で回収されるため恒久リークにはならないが即時削除が望ましい）。また召喚・追従テレポート時のオフセット座標（`add(1.5, 0, 0)` 等）の壁埋まり回避もあるとより安全。

### [P2-4] `NecromancerSkillExecutor.corpseBurst` の起爆数無制限＆他ワールドミニオン座標チェック欠落
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/NecromancerSkillExecutor.java:385-421`
- **詳細**: 周囲 16m の呪印 Mob 全員＋ミニオン全員が起爆中心になるため、10 体密集時に 1 キャストで 100 回超の `dealSkillDamage` が同期実行される。起爆上限または重複減衰と、`minion.getWorld().equals(player.getWorld())` 確認があると安全。

### [P2-5] `PriestSkillExecutor.heal` 進化時の余剰回復バリア判定が未補正 `healBase` を使用
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/PriestSkillExecutor.java:223-236`
- **詳細**: 実際の回復は `healingPercent` 倍率込みだが、余剰バリア条件は `before + healBase > maxHp` のため、回復力ステータスによるオーバーヒールでバリアが発動しない。あわせて `SkillService.healEntity` 入口に `Double.isFinite(baseAmount)` ガードを入れるとさらに堅牢。

### [P2-6] `SkillService.nearbyAllies` に `GameMode.SPECTATOR` が含まれる
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:1616-1628`
- **詳細**: 観戦モードのプレイヤーも回復・吸収バリア・バフ・パーティクル対象になるため `player.getGameMode() != GameMode.SPECTATOR` を追加すると良い。

### [P2-7] 遅延タスクの安全チェックおよび進化説明の細部不整合
- **箇所**:
  - `AssassinSkillExecutor.java:185`: 進化 `shadow_step` の 4tick 後追撃で `!player.isDead()` および `player.getWorld().equals(target.getWorld())` が未確認。
  - `AssassinSkillExecutor.java:303-336`: 進化 `shuriken`（`五連雷手裏剣`）は説明「貫通して敵を切り裂く」だが `rayTraceEntities` で先頭 1 体のみ命中、かつ壁遮蔽（`rayTraceBlocks`）未検査。
  - `MageSkillExecutor.java:249, 293, 489, 545` / `PriestSkillExecutor.java:474` / `NecromancerSkillExecutor.java:369, 482`: 遅延タスクでの `!player.isDead()` 確認有無が他スキルと不統一。
  - `CombatEvolutions.java:43, 163`: `金剛不壊`（説明「被弾時に周囲へ反射衝撃」→実装は効果終了時爆発）、`天啓の賛歌`（説明「ソウル獲得効率を高める」→実装は全 CD -2s）。

### [P2-8] `ClassService.select` の非スターター所持時ロードアウト初期化＆`/loadout set` Tab 補完未フィルタ
- **箇所**: `fugu-combat/src/main/java/dev/fugu/combat/ClassService.java:41-49`, `CombatCommand.java:773, 860`
- **詳細**: ドロップ等で別職の非スタータースキルを所持した状態で初めてその職を選ぶと、`giveStarter` がスキップされる一方で未所持のスターター 4 種がロードアウトに設定される。また `/loadout set` の Tab 補完が現在職ではなく全 48 スキルを列挙している。

---

## 6. Round 1 結論（履歴）

- **P0**: 3 件
- **P1**: 6 件
- **P2**: 8 件
- **Round 1 判定**: **FAIL**（P0 3 件・P1 6 件を解消した後に再監査が必要）

---

## Round 2 Re-Verification

- **再検証日**: 2026-12-04
- **担当**: Independent Code Patrol A (`agy-neon`)
- **検証方針**: ソースコード静的全量再検証（コード変更なし・Gradle 実行なし）
- **Round 2 総合判定**: **PASS**（**P0: 0 / P1: 0 / P2: 2**）

### 1. Round 1 指摘項目＋Paper 26.2 吸収修正の再検証結果

| # | 項目 | 対象ファイル | 判定 | 確認内容 |
|---|---|---|---|---|
| 1 | **P0-1** 他職保存済みロードアウト保護＆分解後クリーンアップ | `SkillForgeService.java` | **RESOLVED** | `protectedUids`（L481-512）が現在職＋全 6 職の `jobLoadouts`/`jobLoadoutUids`（明示 UID と `bestSkill` フォールバック両方）を保護。`cleanupAfterDismantle`（L676-737）も現在職および全 6 職の保存済みロードアウトの UID 置換・スロット空化を実施。単体分解（`dismantleByUid`/`dismantle`）・一括分解（`bulkDismantle`）の全経路を確認。 |
| 2 | **P0-2** スターター再配布による証無限増殖封鎖 | `CombatPlayer.java`, `PlayerCombatStore.java`, `ClassService.java` | **RESOLVED** | `starterClaimedJobs` を `starter-claimed-jobs` として永続化（`PlayerCombatStore` L140-152, L211-215）。旧 YAML（キー欠落時）は現職＋所持スキルから付与済み職を自動推定。`ClassService.select`（L56-67）は `!hasClaimedStarter(job) && !hasOwned` の初回のみ配布し、全分解後の再選択による無限増殖を完全に遮断。他に `giveStarter` 呼び出し経路なし。 |
| 3 | **P0-3** `wraithArmor`（および `guard`）反撃の同期無限再帰封鎖 | `SkillService.java`, `CombatDamageListener.java`, `NecromancerSkillExecutor.java`, `WarriorSkillExecutor.java` | **RESOLVED** | `SkillService` が `ThreadLocal<Integer> skillDamageDepth` のネスト対応カウンタへ改修済み（L86, L1280-1296）。`CombatDamageListener.onPlayerDamage`（L268）で `DamageCause.THORNS` および `skills.isSkillDamage()` を除外した上で呼び出し。`NecromancerSkillExecutor.onOwnerDamaged`（L148-183）と `WarriorSkillExecutor.onGuardDamaged`（L201-242）の双方に `ThreadLocal<Boolean>` 再入ガード＋500ms ICD＋対象安全検査を実装。 |
| 4 | **Live Paper 26.2 Absorption 修正** | `SkillService.java`, 4 Executor | **RESOLVED** | `SkillService.grantAbsorptionShield`（L1620-1639）が有限正値チェックの上、`amplifier = clamp(ceil(amount/4)-1, 0, 7)` で `PotionEffectType.ABSORPTION` を先に付与してから上限クランプ付きで `setAbsorptionAmount` を設定。戦士（4 箇所: L325/481/496/670）・魔法使い（1 箇所: L88）・僧侶（3 箇所: L249/331/498）・ネクロマンサー（2 箇所: L325/541）の**全 10 箇所**が `grantAbsorptionShield` 経由であり、Executor 内に生の `setAbsorptionAmount` は **0 件**。 |
| 5 | **P1-1 & P1-2** 安全テレポート判定（壁抜け・窒息・崖/溶岩防止） | `SkillService.java`, `MageSkillExecutor.java`, `AssassinSkillExecutor.java` | **RESOLVED** | `SkillService.isSafeStandLocation`（L1641-1673）がワールド Y 境界・3 点垂直通過判定（`0.05/0.95/1.82`）・8 種危険ブロック除外・直下 3 マス以内の足場確認を実施。`MageSkillExecutor.findSafeBlinkLocation`（L634-644）が 0.5m 刻み前方走査で最初の不安全点で停止し、`origin` 待機へフォールバック。`AssassinSkillExecutor.computeSafeBehind`（L542-573）も 5 候補を `isSafeStandLocation` で検証し、全失敗時は `caster.getLocation()` に留まる安全フォールバックへ変更済み。 |
| 6 | **P1-3 & P2-3** ミニオン FF 保護・ターゲット隔離・退避清掃 | `NecroMinionManager.java`, `SkillService.java`, `ElementalReactionService.java`, `CombatTreeService.java` | **RESOLVED** | `NecroMinionManager.onMinionDamage`（L354-383）が全プレイヤー（発射物含む）からのミニオン攻撃を遮断。`isProtectedFromMinion`（L501-518）で `Player`/`AbstractVillager`/`Golem`/`isMinion`/`Tameable(isTamed)`/非ダミー `ArmorStand` を全経路（ターゲット・攻撃・召喚・指示・tick・探索）で遮断。ハンター系全スキル（`SkillService.isHostileTarget`）・`ElementalReactionService.applySplash`（L170）・`CombatTreeService.tryDirectionalReachSwing`（L313）で `fugu_combat_minion` を除外。上限退避時の `byEntityId.remove` 即時削除（L121）も完了。 |
| 7 | **P1-4** 転職・死亡時の戦闘状態即時クリア | `SkillService.java`, `ClassService.java`, `SoulListener.java`, `FuguCombatPlugin.java` | **RESOLVED** | `SkillService.clear`（L216-240）がハンター系状態・新 5 Executor すべてのバフ/DR/無敵・ミニオン全回収（`despawnAll`）・`PotionEffectType.ABSORPTION` 除去を一括実行。`FuguCombatPlugin` が `classService.setOnJobChanged(p -> skills.clear(...))`（L82）と `soulListener.setSkills(skills)`（L186）を配線し、転職時（`ClassService.select` L49-51）と死亡時（`SoulListener.onDeath` L116-118）に即時クリアされることを確認。 |
| 8 | **P1-5** 他職スキル装備・サブステ持ち込み遮断 | `CombatStatsService.java`, `CombatGui.java`, `CombatCommand.java` | **RESOLVED** | `CombatStatsService.resolveSlot`（L92）と `equipped`（L48）が `belongsToJob` で他職スキルを無効化。`CombatGui` の `assignUid`/`assign`/`setLoadoutSlot`（L745/766/795）が `isSkillAllowedForJob` で他職装備を拒否。`CombatCommand` の `/loadout set`・`/combat loadout set` Tab 補完も `loadoutSkillOptions`（L916-922）で現在職に限定済み。 |
| 9 | **P1-6** 新規 5 職 40 スキルの `UniqueEffects` 実処理配線 | `UniqueEffects.java`, `SkillService.java`, 5 Executor | **RESOLVED** | 戦士 8・魔法使い 8・暗殺者 8・僧侶 8・ネクロマンサー 8 の**全 40 スキルすべて**で `item.uniqueTier()`（Tier I / II / III）が実行処理へ実装済み。`SkillService.tierCooldownReductionMillis`（L1910-1921）で `mage_blink`/`assassin_smoke`/`priest_purify` の T2 CD -2s、各職 Ult T3 の撃破 CD -10s（非進化時の次 tick 実行含む）、`warrior_counter` T3 / `warrior_charge` T2 / `assassin_cull` T3 の CD 短縮、および `priest_blessing` T3 のソウル獲得加算まで `UniqueEffects.java` と整合し、NPE・クラッシュ要因なし。 |
| 10 | **P2 群 & 回帰テスト** | `SkillForgeGui.java`, `WeaponPowerMath.java`, `NecromancerSkillExecutor.java`, `PriestSkillExecutor.java`, `SkillService.java`, `AssassinSkillExecutor.java`, `CombatSixJobsCoreTest.java` | **RESOLVED（軽微残余 2 件）** | `SkillForgeGui.openList` の現在職優先ソート（L53-68）、`WeaponPowerMath` の `BOOK`/`ENCHANTED_BOOK`（基礎値 7.5）対応、`corpseBurst` 上限 4＆同一ワールド確認（L471-484）、`priest_heal` の `scaledHealAmount` 補正後オーバーヒール判定＆`Double.isFinite` ガード、`nearbyAllies` の `SPECTATOR` 除外（L1715）、`assassin_shuriken` の壁遮蔽＆貫通実装、`shadowStep` ほか遅延タスクの `!isDead()` 統一、`ClassService` 非スターター所持時自動バインド、および `CombatSixJobsCoreTest` の新規回帰テスト 4 件（P0-1 / P0-2+P2-8 / P2-2 / P1-5）をすべて確認。 |

### 2. 軽微残余（P2：2 件・リリースブロッカーなし）

1. **[P2-R1] `SkillForgeGui.openList` の 45 枠ページング未実装（P2-1 残余）**: 現在職スキルを先頭に並べるソートで実用上の問題は大幅軽減されたが、全職合計 46 個以上のスキルを所持すると 46 個目以降は GUI 上に表示されない（将来バッチでページ送り対応可）。
2. **[P2-R2] 進化説明と非 Tier3 時の細部差・テレポート周辺微調整（P2-7 残余）**: `金剛不壊` の被弾時周囲反撃（`onGuardDamaged`）は `uniqueTier() >= 3` 条件（進化のみ時は終了時爆発）、`天啓の賛歌` のソウル獲得効率上昇は Tier 3 条件（進化のみ時は CD -2s）となっている点、および `isSafeStandLocation` が中心ブロック列のみ検査（水平 `±0.3` 角やポータルブロックは未検査）である点。いずれも機能破綻・クラッシュ・エクスプロイトには該当せず軽微。

### 3. Round 2 最終結論

- **P0**: **0 件**
- **P1**: **0 件**
- **P2**: **2 件**（非ブロッカーの軽微改善余地のみ）
- **総合判定**: **PASS**（P0=0 & P1=0 を達成。B-135 `fugu-combat` のコード品質・安全性ゲート通過を確認）

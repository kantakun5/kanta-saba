# B-149 Fugu Raid Reborn 独立パトロール監査レポート（Wave 2A Round 2 + Wave 3A Round 1）

- **監査日**: 2026-12-05
- **担当**: 独立パトロール監査（Gemini 4 Neon）
- **対象ワークツリー**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b149-raid-reborn` (`feat/b149-raid-reborn`)
- **監査範囲**: `fugu-raid`（Wave 2A R1 全6件の修正再検証 + Wave 3A 抽出防衛戦 / 探索ギミック / Tier 3 変異 / パーティダウン15秒救助 / HUD全連動）および `fugu-combat` ネクロマンサー召喚キー照合
- **制約確認**: ソースコード編集 0 件 / `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 未改変確認済み

---

## 1. 総合判定サマリ

| 監査対象 | 判定 | P0 | P1 | P2 | 備考 |
| :--- | :--- | :---: | :---: | :---: | :--- |
| **Wave 2A Round 2（再検証）** | **PASS** | 0 | 0 | 0 | R1 指摘の P1×3 / P2×3 はすべて解消確認済み |
| **Wave 3A Round 1（新規監査）** | **FAIL（要修正）** | 0 | **3** | **4** | `FRENZY`/`ELITE_SURGE` 死コード化・ダウン中ギミック素通り・`VOLATILE_FLOOR` 安全地帯漏れ等あり |

### テスト実行検証結果
- 実行コマンド: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`, `.\gradlew.bat :fugu-raid:test --rerun-tasks --no-daemon`
- 結果: **BUILD SUCCESSFUL**（**39 スイート / 349 テスト / 失敗 0 / エラー 0 / スキップ 0**）

---

## 2. Wave 2A Round 2 再検証結果（全6件 RESOLVED → PASS）

| R1 ID | 内容 | 検証箇所 (`file:line`) | 状態 |
| :--- | :--- | :--- | :--- |
| **P1-1** | ボスアリーナ個別チャンクチケット取得・解放 & `RaidMobService` 個別解放統一 | `RaidBossService.java:232,241,251,346,1016-1073` (`acquireArenaChunkTickets` / `releaseBossChunkTickets` が `(cx, cz)` 単位で `addPluginChunkTicket` / `removePluginChunkTicket`), `RaidMobService.java:1190-1212`（一括解除をやめ個別解放へ統一） | **RESOLVED** |
| **P1-2** | 厳格 `activeBossUuid` 一致・残HP＋吸収量クランプ・`Tameable` / `fugucombat:necro_minion_owner` 帰属 | `RaidBossService.java:72-75,795,803-805,1116-1167`（`fugu-combat/src/main/resources/plugin.yml:1` `name: FuguCombat` + `NecroMinionManager.java:79` により実キーが `fugucombat:necro_minion_owner` であることを照合確認済み。旧表記フォールバックも併載） | **RESOLVED** |
| **P1-3** | `PLACING` 前ボス掃除・全味方陣営 FF/ターゲット遮断・`summonedMinionUuids` 掃除 | `RaidWorldService.java:949-951` (`onChunksPreloaded` で `bossService.purgeOwnedEntities` 呼び出し), `RaidMobService.java:893-920,1214-1216` (`isAnyOwnedHostile`) + `RaidBossService.java:749-775` (`onEntityTarget` / `onEntityDamageByEntityLowest`), `RaidBossService.java:331-345,1075-1092` (`despawnTrackedMinions`) | **RESOLVED** |
| **P2-1** | `RaidHudBridge` NaN防御・送信ループ例外隔離・オフハンド戦利品計上 | `RaidHudBridge.java:192-201,285-289,448-459` (`sanitizeFiniteNonNegative`・`try/catch`・`getItemInOffHand` 走査) | **RESOLVED** |
| **P2-2** | `notifyArenaPlayers` アリーナ限定 & Arch Lich 柱単段階制御 | `RaidBossService.java:556-562` (`activePillarUuids.isEmpty()` ガード), `1094-1114` (`notifyArenaPlayers` に `isInsideArena` フィルタ・討伐時は `notifyRaidWorldPlayers`) | **RESOLVED** |
| **P2-3** | `RaidMobService` 警報文言のレガシー `§c` 混在解消 | `RaidMobService.java:1365` (`Component.text("[警報] 斥候が増援を要請！", NamedTextColor.RED)`) | **RESOLVED** |

---

## 3. Wave 3A Round 1 監査結果

### 3.1 P1（マージ前に修正必須: 3件）

#### [P1-1] Tier 3 変異 `FRENZY`・`ELITE_SURGE` が `spawnPlannedMobs` 冒頭の `purgeOwnedEntities` で毎回リセットされ、実ランで完全に死コード化している
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:610-621` (`onRunBuildReady`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidMobService.java:311-340` (`spawnPlannedMobs`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidMobService.java:746-754` (`purgeOwnedEntities`)
- **詳細 / 再現経路**:
  1. `RaidRunService.onRunBuildReady`（L610-612）が `mobs.setRunMutators(activeMutators.contains(FRENZY), activeMutators.contains(ELITE_SURGE))` で `frenzyMutatorActive` / `eliteSurgeMutatorActive` を設定する。
  2. 直後の L614 で `mobs.spawnPlannedMobs(...)` を呼び出す。
  3. `RaidMobService.spawnPlannedMobs` の L312 が冒頭で `purgeOwnedEntities(world, false)` を実行する。
  4. `purgeOwnedEntities`（L751-753）が **`bonusAttackMultiplier = 1.0; frenzyMutatorActive = false; eliteSurgeMutatorActive = false;`** を無条件リセットする。
  5. 結果として L326-340 のスポーンループおよびその後の `spawnDynamicMob`（防衛戦・アンブッシュ・警報増援）では両フラグが **常に `false`** となり、Tier 3 変異の `FRENZY`（攻撃力 +15% / Speed I）と `ELITE_SURGE`（各フロア +1 精鋭昇格）は実ランで一度も発動しない。
- **修正要否**: **必須**
- **推奨修正方針**:
  - `spawnPlannedMobs` に `(boolean frenzy, boolean eliteSurge)` を渡すオーバーロードを用意し、`purgeOwnedEntities(world, false)` の**後**にフラグを設定する（または `spawnPlannedMobs` 内で事前設定済みの変異フラグを退避・復元する）。
  - `RaidMobServiceTest` / `RaidMutatorTest` に `setRunMutators(true, true)` → `spawnPlannedMobs(...)` を通した統合テスト（ATK +15%、Speed I、フロアごとの精鋭昇格検証）を追加する。

#### [P1-2] `RaidGimmickService.onPlayerInteract` が事前キャンセルを無視し、ダウン中プレイヤーやバッグ競合クリックでギミック起動・鍵消費が素通りする + `LOCKED_VAULT` の `OFF_HAND` 遮断漏れ & ダウン時 GUI 未クローズ
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidGimmickService.java:636-664` (`onPlayerInteract`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidDownedService.java:140-154` (`tryEnterDownedOrHandleWipe`), `409-414` (`onPlayerInteract`)
- **詳細**:
  1. **ダウン中・バッグ競合の貫通（`RaidGimmickService.java:636-664`）**: `RaidDownedService.onPlayerInteract`（`EventPriority.LOWEST`, L409-414）および `RaidSessionGuardListener.onPlayerInteract`（`EventPriority.LOWEST`）がイベントをキャンセルしても、`RaidGimmickService.onPlayerInteract`（`EventPriority.LOW`, L636）には `ignoreCancelled = true` も `event.useInteractedBlock() == Event.Result.DENY` / `RaidBagSoftDep.isBag(event.getItem())` チェックも存在しない。そのため **ダウン中プレイヤーでも `BREAKER`・`ALTAR_OF_GREED` の起動や `LOCKED_VAULT` の鍵消費解錠が実行できてしまう**。
  2. **`LOCKED_VAULT` の `OFF_HAND` 未遮断（`RaidGimmickService.java:658-663`）**: `BREAKER`/`ALTAR` 分岐（L648-654）は両ハンド共通で `useInteractedBlock=DENY` / `useItemInHand=DENY` / `setCancelled(true)` としているが、`LOCKED_VAULT` 分岐（L658-663）は `EquipmentSlot.HAND` のみ判定しており、未解錠チェストに対する `OFF_HAND` 側のブロック/アイテム使用抑止が抜けている。
  3. **ダウン突入時に開いていたチェスト GUI が閉じられない（`RaidDownedService.java:140-154`）**: `tryEnterDownedOrHandleWipe` が `victim.closeInventory()` を呼ばず、`RaidDownedService` 側に `InventoryOpenEvent` / `InventoryClickEvent` のダウン中遮断も無いため、チェスト開封中にダウンすると無敵状態のまま 15 秒間チェスト漁りを継続できてしまう。
- **修正要否**: **必須**
- **推奨修正方針**:
  - `RaidGimmickService.onPlayerInteract` で `boolean preCancelledOrBag = event.useInteractedBlock() == Event.Result.DENY || event.isCancelled() || RaidBagSoftDep.isBag(event.getItem());` を判定し、`preCancelledOrBag` 時はギミック起動・鍵消費を一切行わずに早期 return する（`RaidLiftService.java:346-354` と同方針）。`LOCKED_VAULT` 未解錠時も両ハンドで拒否し `HAND` のみ解錠試行を行う。
  - `RaidDownedService.tryEnterDownedOrHandleWipe` で `victim.closeInventory()` を呼び、さらに `InventoryOpenEvent` / `InventoryClickEvent` で `isDowned` プレイヤーの操作をキャンセルする。

#### [P1-3] `VOLATILE_FLOOR` 爆発のセーフゾーン保護漏れ & `onRunBuildReady` の `entered == 0` 経路での Wave 3A サービス掃除漏れ
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:2391-2437` (`tickMutators` — `VOLATILE_FLOOR`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:630-676` (`onRunBuildReady` — `entered == 0`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:699-719` (`onRunBuildFailed`)
- **詳細**:
  1. **`VOLATILE_FLOOR` のセーフゾーン保護漏れ（`RaidRunService.java:2399-2412`）**: 同メソッド内の `SHADOW_VEIL`（L2383）は `mobService.isInSafeZone(p.getLocation())` で安全地帯を除外しているが、`VOLATILE_FLOOR` の爆発判定（半径 2.5m / `distanceSquared <= 6.25`）は `isInSafeZone` チェックが抜けている。`CORRIDOR`/`JUNCTION` は `ENTRANCE`・`ELEVATOR`・`EXIT`・`SECONDARY_EXIT` に隣接しているため、安全地帯内に退避したプレイヤーへ 4.0 ダメージとノックバックが入る。
  2. **`entered == 0` 時の Wave 3A クリーンアップ漏れ（`RaidRunService.java:669-676`）**: L602 で `activeMutators` を設定し L632 で `gimmicks.startRun(...)` が `LEVER`/`CRYING_OBSIDIAN` をワールド配置して `activeRunId`・`lockedVaultChests` を保持した後、スターター全員が入場失敗（`entered == 0`）した場合の終了処理（L669-676）が `clearWave3RunServices()` を呼んでいない。結果としてランが `IDLE` へ戻った後もギミックブロック・`activeRunId`・`activeMutators` が残留する（`onRunBuildFailed` も防御的に `clearWave3RunServices()` を呼ぶのが望ましい）。
- **修正要否**: **必須**
- **推奨修正方針**:
  - `VOLATILE_FLOOR` の爆発対象フィルタ（L2400-2406）に `(mobService == null || !mobService.isInSafeZone(p.getLocation()))` を追加する。
  - `RaidRunService.java:669-676`（および `onRunBuildFailed`）で `clearWave3RunServices()` を呼び出す。

---

### 3.2 P2（軽微 / 品質向上推奨: 4件）

#### [P2-1] ダウン 15 秒タイムアウト / パーティ全滅（Wipe）経由の `settleDeath` で HP 2.0 のまま帰還する
- **箇所**: `RaidDownedService.java:229,339,355`, `RaidRunService.java:787,2164-2175`, `RaidRunService.java:1372-1400`
- **詳細**: 通常死亡は `RaidDeathListener` の `event.setReviveHealth(maxHealth)` で全快するが、ダウン 15 秒タイムアウト・パーティ全滅時は `RaidDownedService` が `runService.settleDeath(player)` を直接呼ぶため `resetStatusAfterCancelledDeath`（L2164-2175）が HP を復元せず、プレイヤーがハート 1 個（HP 2.0）のままオーバーワールドへ帰還する（ダウン中の時間切れ `endRunTimeout` も同様）。
- **修正要否**: 推奨（`resetStatusAfterCancelledDeath` で `MAX_HEALTH` へ回復、ダウン中時間切れでも回復を検討）。

#### [P2-2] ブレーカーが別フロアへフォールバック配置された場合、予備抽出フロアが解放されない
- **箇所**: `RaidGimmickService.java:307-317,533-540`
- **詳細**: `SECONDARY_EXIT` 所在階に `JUNCTION` が存在せず `breakerCell` が他階へフォールバック配置された場合（L314/L316）、`activateBreaker`（L534-539）が `breakerCell.floor()` のみを `secondaryUnlockedFloors` に登録するため、肝心の `SECONDARY_EXIT` 所在階が未解放のまま残る。`targetSecondaryFloor` を保持して解放対象を一致させるべき。
- **修正要否**: 推奨

#### [P2-3] モブ・ボスがダウン中（無敵）のプレイヤーをターゲットし続ける
- **箇所**: `RaidMobService.java:908-932`, `RaidBossService.java:736-755,986-1002`
- **詳細**: `RaidDownedService` によりダウン中は被ダメージ無効だが、通常モブ・ボスのターゲット選択および `arenaPlayersNear` はダウン者を除外していないため、ダウン者が 15 秒間無敵デコイ化したり救助地点にモブが密集する。
- **修正要否**: 任意

#### [P2-4] `SHADOW_VEIL` の `DARKNESS` 残存 & Wave 3A テスト網羅補強
- **箇所**: `RaidRunService.java:526,1308,1403,2387`, `RaidMutatorTest.java`, `RaidGimmickServiceTest.java`
- **詳細**: `handleLeave` / `settleExtract` / `settleTimeoutForPlayer` では `PotionEffectType.DARKNESS` が明示除去されず最大 4 秒残存する。あわせて P1-1（`FRENZY`/`ELITE_SURGE` スポーン適用）、P1-2（ダウン中 `onPlayerInteract` 拒否）、P1-3（`VOLATILE_FLOOR` セーフゾーン保護）の自動テスト追加を推奨。
- **修正要否**: 任意

---

## 4. Wave 3A 正常性確認済み項目

- **抽出防衛戦（15秒本抽出 / 8秒予備抽出）**: `RaidConfig`（15s / 8s / 防衛半径 4.0m / 予備半径 3.0m）、`RaidExtractionTracker`（単調時計・`|dy| <= 2.5`）、防衛ウェーブ（2秒・8秒・上限 6 体/ラン、`spawnDynamicMob` による所有タグ/PDC/チャンクチケット管理）、非致死ダメ継続（本抽出のみ）・エリア外/テレポート/ダウン/死亡/退出/切断キャンセルを確認。
- **予備抽出の鍵消費**: `secondaryUnlockedFloors.add(floor)` により同階はラン中恒久解放されるため、再進入・移動失敗による二重消費なし。抽出済み鍵は `raid_loot` 剥離済みのため `isCurrentRunKey` で次ラン持ち込み不可。
- **探索ギミック基盤**: 既存 39 テンプレート・幾何不変条件（202,176 ブロック）非改変、`RaidSessionGuardListener.isBlockedInteractiveProp` と `LEVER` / `CRYING_OBSIDIAN` / `CHEST` の衝突なし、`InventoryMoveItemEvent` ホッパー遮断済み、`ALTAR_OF_GREED` 1ラン1回冪等（脅威 +30 / 敵ATK +20% / 倍率 +35%）、`AMBUSH` 初回進入1回のみ3体召喚＆全滅時 +15%、`CELL_VAULT_LOCKED`→`CELL_LOOT`・`CELL_ALTAR` ミニマップ連動を確認。
- **パーティダウン & 15秒救助の終了経路網羅**: ソロ即 `settleDeath`、パーティ時 `reviveHealth=2.0` & `DeathKeep` 非発動（`PlayerDeathEvent` `LOW` キャンセル）、2.5秒/3.0m 接近救助（離脱/ダウン時リセット、蘇生後 HP 50% + Resistance II 3秒）、15秒タイムアウト・全滅 Wipe・切断・`/raid leave`・`/raid end`・時間切れ・`onDisable` の全経路で `downedDeadlinesNanos` とポーションデバフ（Slowness / Jump Boost / Glowing）が解除され、`session.tryBeginSettlement` により P4 精算の二重発火・漏れが発生しないことを確認（上記 P1-2 / P2-1 のみ要補強）。
- **Tier 3 変異の決定論・安全基盤**: `RaidMutator.selectForRun` の決定論 1〜2 種選出、`VOLATILE_FLOOR` ブロック破壊ゼロ、`SHADOW_VEIL` 安全地帯保護を確認（上記 P1-1 / P1-3 解消後にマージ可）。

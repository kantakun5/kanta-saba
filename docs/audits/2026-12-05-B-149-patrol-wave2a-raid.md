# B-149 Fugu Raid Reborn 独立パトロール監査レポート（Wave 1A Round 2 + Wave 2A Round 1）

- **監査日**: 2026-12-05
- **担当**: 独立パトロール監査（Gemini 4 Neon）
- **対象ワークツリー**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b149-raid-reborn` (`feat/b149-raid-reborn`)
- **監査範囲**: `fugu-raid`（Wave 1A R1 全7件の修正検証 + Wave 2A 難易度スケーリング / 役割別Mob / 3種固有ボス / `FRH1` v1 HUDストリーミング）および `fugu-companion-client` `RaidHudProtocolCodec` とのワイヤ互換性検証
- **制約確認**: ソースコード編集 0 件 / `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 未改変確認済み

---

## 1. 総合判定サマリ

| 監査対象 | 判定 | P0 | P1 | P2 | 備考 |
| :--- | :--- | :---: | :---: | :---: | :--- |
| **Wave 1A Round 2（再検証）** | **PASS** | 0 | 0 | 0 | R1 指摘の P1×3 / P2×4 はすべて解消確認済み |
| **Wave 2A Round 1（新規監査）** | **FAIL（要修正）** | 0 | **3** | **3** | 実サーバー稼働時のボス自然消滅リスク・貢献度台帳不備・再生成/FF不整合あり |

### テスト実行検証結果
- 実行コマンド: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`, `.\gradlew.bat :fugu-raid:test --rerun-tasks --no-daemon`
- 結果: **BUILD SUCCESSFUL**（**35 スイート / 342 テスト / 失敗 0 / エラー 0 / スキップ 0**）

---

## 2. Wave 1A Round 2 再検証結果（全7件 RESOLVED → PASS）

| R1 ID | 内容 | 検証箇所 (`file:line`) | 状態 |
| :--- | :--- | :--- | :--- |
| **P1-1** | レイド内パーティ操作防止 & 全メンバー開始前検証 | `RaidCommand.java:329,341,357,380,396,466-471` (`isInRaidOrActive`), `RaidRunService.java:268-271` (`startRun`), `RaidRunService.java:331-354` (`startPartyRun` で全員のオンライン/未入場/未参加チェック＆異常時中断通知) | **RESOLVED** |
| **P1-2** | ソロ入場時の不要なパーティ強制生成抑止 | `RaidLobbyGuiListener.java:109-115` (`partyOf(uuid)` が `null` の場合は `startRun(player, null, tier)` を直接起動) | **RESOLVED** |
| **P1-3** | リフトパッド右クリック時の `OFF_HAND` 二重発火・アイテム誤使用遮断 | `RaidLiftService.java:332-354` (`padKey` 解決直後に両ハンド共通で `useInteractedBlock=DENY`, `useItemInHand=DENY`, `setCancelled(true)` を設定し、`HAND` 以外または `preCancelledOrBag` で早期 return) | **RESOLVED** |
| **P2-1** | パーティ開始時のメンバー Lobby GUI 自動クローズ | `RaidRunService.java:367-371` (`RaidLobbyHolder` を開いている全メンバーのインベントリを閉じる) | **RESOLVED** |
| **P2-2** | リフト同一パッド連打時の `0.0s` ActionBar/SE スパム抑止 | `RaidLiftService.java:369-391` (`samePadAndDir` 判定で待機中再クリックを無音スキップ) | **RESOLVED** |
| **P2-3** | バッグ競合時のリフト誤起動抑止 & 遷移先足場ブロック検証 | `RaidLiftService.java:346-354` (`preCancelledOrBag` 時は非起動), `RaidLiftService.java:594-604` (`isSafeDestination` で足元 `BlockFace.DOWN` の `isSafeSupportBlock` を検証) | **RESOLVED** |
| **P2-4** | `config.yml` `interior-height: 9`・旧 `"レイドP3"` 文言・WorldBorder 範囲・Javadoc 整合 | `config.yml:16` (`interior-height: 9`), `RaidWorldService.java:413,1059,1097,1154` (`floorClearRegions()` 適用・P3 文言撤去), `RaidRoomCatalog.java:19,26` (`CATALOG_SIZE = 39`・Javadoc 更新) | **RESOLVED** |

---

## 3. Wave 2A Round 1 監査結果

### 3.1 P1（マージ前に修正必須: 3件）

#### [P1-1] ボスアリーナチャンクにチャンクチケットが無く、1F/2F攻略中にボスがアンロード・消滅して AI が永久停止する
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidBossService.java:173-245` (`spawnBossForRun`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidBossService.java:268` (`entity.setPersistent(false)`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidBossService.java:856-870` (`startAiTask`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidMobService.java:334,1035-1065` (`acquireChunkTicket` / `releaseChunkTickets`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRoomCatalog.java:362-370,709-717,1068-1076`（3種すべての `*_BOSS_ARENA` テンプレートが `mobArchetypes = List.of()`）
- **詳細 / 再現経路**:
  1. ラン開始時（`RaidRunService.java:541-557`）、プレイヤーは 1F `ENTRANCE`（`x ≈ 12`）へ入場する一方、ボスは最上階（2F `x ≈ 256` / 3F `x ≈ 512`、16〜32 チャンク遠方）の `BOSS_ARENA` に即時スポーンされる。
  2. `RaidMobService.spawnPlannedMobs` は `plan.mobSpawns()` の存在するチャンクにのみ `addPluginChunkTicket` を張る（`RaidMobService.java:334`）が、`*_BOSS_ARENA` テンプレートは通常 Mob スポーン数が 0 のため、**ボスアリーナのチャンクにはプラグインチャンクチケットが張られない**。
  3. ビルド用プリロードの一時チケットが切れた後、プレイヤーが 1F/2F を攻略している間に Paper が最上階 `BOSS_ARENA` チャンクをアンロードする。
  4. 5 tick 周期の `aiTask`（`RaidBossService.java:863-870`）は `Bukkit.getEntity(bossId)` が `null` または `!living.isValid()` を返した瞬間に **`bossActive = false; stopAiTask();`** を実行してボス状態を永久終了させる。さらに `setPersistent(false)`（L268）によりアンロード時にエンティティ自体も保存されず消失するため、プレイヤーが最上階に到達してもボスが不在（HUD 上も非表示）になる。
- **修正要否**: **必須**
- **推奨修正方針**:
  - `RaidBossService.spawnBossForRun` でボスアリーナ中心チャンク（必要ならアリーナ範囲の複数チャンク）に対し `world.addPluginChunkTicket(cx, cz, plugin)` を取得して保持し、`purgeOwnedEntities` / `shutdown`（またはボス討伐後）に該当チャンクのみ `world.removePluginChunkTicket(cx, cz, plugin)` で個別解放する。
  - あわせて `RaidMobService.releaseChunkTickets` が `world.removePluginChunkTickets(plugin)`（プラグイン全チケット一括解除）を呼ぶ構造との競合を避けるため、チャンクチケット解放は保持した `(cx, cz)` 単位で行うか共通管理する。
  - テスト（`RaidBossServiceTest`）にチャンクチケット取得・解放の検証を追加する。

#### [P1-2] ボス報酬貢献度台帳（1%閾値）にオーバーキル上限・召喚/ペット帰属・厳密ボス照合が欠落している
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidBossService.java:748-765` (`onEntityDamageByEntityMonitor`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidBossService.java:978-995` (`resolvePlayerAttacker`)
  - 参照: `fugu-combat/src/main/java/dev/fugu/combat/NecroMinionManager.java:53,79`（タグ `fugu_combat_minion` / PDC キー `fugu-combat:necro_minion_owner`）
- **詳細**:
  1. **残 HP クランプ欠落（L761）**: `recordPlayerDamage(player.getUniqueId(), event.getFinalDamage())` が `living.getHealth()` で上限クランプされていない。ボスの残り HP が 5 の状態でクリティカル/スキルで 500 ダメージを与えると、実効ダメージ 5 ではなく 500 が計上され、実貢献 < 1% のプレイヤーでも閾値（20 / 45 / 80 HP）を不正突破できる。
  2. **ペット / `fugu-combat` ネクロマンサー召喚ミニオンの帰属欠落（L978-995）**: `resolvePlayerAttacker` は `Player`・`Projectile`・`AreaEffectCloud` のみ対応しており、`Tameable`（飼い狼等の `getOwner()`）および `fugu-combat` のネクロマンサー召喚ミニオン（`PersistentDataContainer` の `fugu-combat:necro_minion_owner` UUID）をプレイヤーへ帰属させていない。ネクロマンサーの主力ダメージ源が貢献度に計上されない。
  3. **対象エンティティ判定が緩い（L754）**: `if (!Objects.equals(victim.getUniqueId(), activeBossUuid) && !isOwnedBoss(victim))` となっているため、万一残留ボス（`isOwnedBoss == true` かつ `activeBossUuid` と別 UUID）へ攻撃が入った場合でも、現行ランの貢献度台帳と `this.bossCurrentHp` を汚染してしまう（L739・L782 と同様に `Objects.equals(victim.getUniqueId(), activeBossUuid)` の厳密一致にすべき）。
- **修正要否**: **必須**
- **推奨修正方針**:
  - L754 を `if (!Objects.equals(victim.getUniqueId(), activeBossUuid))` に厳密化する。
  - L761 で `double effectiveDamage = (victim instanceof LivingEntity living) ? Math.min(event.getFinalDamage(), Math.max(0.0, living.getHealth())) : event.getFinalDamage();` として実効ダメージのみ記録する。
  - `resolvePlayerAttacker` に `Tameable`（`tameable.getOwner() instanceof Player` / `OfflinePlayer` UUID 解決）および `NamespacedKey.fromString("fugu-combat:necro_minion_owner")`（PDC 文字列から UUID 解決、ハード依存なし）を追加する。
  - オーバーキル残 HP クランプとミニオン/ペット帰属のユニットテストを `RaidBossServiceTest` に追加する。

#### [P1-3] `PLACING` 前ボス清掃の欠落・ボス/柱と通常レイドMob間のフレンドリーファイア未遮断・Phase 2 召喚ミニオンの未回収
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidWorldService.java:943-950` (`onChunksPreloaded`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidBossService.java:317-337` (`purgeOwnedEntities`), `660-701` (`spawnPhase2Minions`), `716-746,788-793`
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidMobService.java:762-794` (`onEntityDamageByEntity` / `onEntityTarget`)
- **詳細**:
  1. **`PLACING` 直前の `bossService.purgeOwnedEntities` 呼び出し漏れ（`RaidWorldService.java:943-950`）**: `cleanupTestMobsIfEmpty`（L501-504）や `failGeneration`（L1188-1190）には `bossService.purgeOwnedEntities` があるが、チャンクプリロード完了後の `PLACING` 移行直前（L943-950）では `mobService.purgeOwnedEntities` のみ呼ばれ `bossService` の掃除が抜けている。`/raid regenerate` や異常遷移後に旧ボス・封印柱・`aiTask` が `PLACING` 中に生存し続ける。
  2. **ボス/封印柱とレイドMob（Phase 2 護衛ミニオン含む）間のフレンドリーファイア未遮断**: ボスおよび封印柱は `MOB_ARCHETYPE_KEY` を持たないため `RaidMobService.isOwnedRaidMob(...)` が `false` を返す。結果として `RaidMobService.onEntityDamageByEntity`（L762-779）および `onEntityTarget`（L782-794）の同士討ち防止がボス/柱に効かず、`RaidBossService` 側にもボス↔レイドMob間のダメージ遮断ハンドラが存在しない。`ARCH_LICH` の矢や `FORGE_TITAN` の護衛 `VAULT_WITHER_SKELETON` との誤射でボス/柱とMobが同士討ち・誤ターゲットする。
  3. **`summonedMinionUuids` が一度も除去されない（`RaidBossService.java:317-337, 695, 792`）**: `purgeOwnedEntities` の Javadoc（L317）には *"purges owned boss, pillar, and boss-summoned entities"* とあるが、`isOwnedBossEntity(entity)` はボスと柱のみ一致し、`summonedMinionUuids` は `purgeOwnedEntities` でも `onEntityDeath`（ボス討伐時）でも一度も `remove()` されない（`clearState()` で Set を空にするだけ）。`bossService.purgeOwnedEntities` 単独呼び出し時に護衛ミニオンが取り残される。
- **修正要否**: **必須**
- **推奨修正方針**:
  - `RaidWorldService.java:948` 直後に `if (bossService != null) { bossService.purgeOwnedEntities(world); }` を追加する。
  - `RaidMobService.onEntityDamageByEntity` / `onEntityTarget` および `RaidBossService` で、`isOwnedRaidMob` と `RaidBossService.isOwnedBossEntity` の組み合わせを相互に味方扱い（ダメージ・ターゲットをキャンセル）にする。
  - `RaidBossService.purgeOwnedEntities` で `clearState()` 前に `summonedMinionUuids` のエンティティも確実に `remove()` する（必要に応じてボス討伐時の `despawnActivePillars` と同等の扱いも検討）。

---

### 3.2 P2（軽微 / 品質向上推奨: 3件）

#### [P2-1] `RaidHudBridge` の `NaN` 耐性・送信ループの例外隔離・オフハンド戦利品カウント漏れ
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidHudBridge.java:161-189` (`tickBroadcast`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidHudBridge.java:269-270` (`bossHp` / `bossMaxHp`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidHudBridge.java:396-413` (`scanCarriedLoot`)
- **詳細**:
  - Java の `Math.max(0.0, Double.NaN)` は `Double.NaN` を返すため、万一 `bossHp`/`bossMaxHp` が非有限値になった場合 `RaidHudWireCodec.encode` が `IllegalArgumentException` を送出する。また `tickBroadcast` ループにプレイヤー単位の `try/catch` が無いため、1人のエンコード例外で後続メンバーへの HUD 配信がスキップされる。
  - `scanCarriedLoot` は `getStorageContents()`（36スロット）のみ走査しており、オフハンドに戦利品や鍵を保持している場合は見積額/所持数に計上されない。
- **修正要否**: 任意（ただし防御的修正は小規模かつ効果的）

#### [P2-2] `RaidBossService.notifyArenaPlayers` の全フロア通知と `ARCH_LICH` 66%/33% 連続発火
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidBossService.java:537-543` (`tickArchLich`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidBossService.java:967-976` (`notifyArenaPlayers`)
- **詳細**:
  - `notifyArenaPlayers` はメソッド名に反して `isInsideArena(p.getLocation())` を確認せず `world.getPlayers()` 全員に ActionBar を送る（別フロアにいるパーティメンバーにも通知が出る）。意図的な全体通知ならメソッド名を `notifyRaidPlayers` へ改名、アリーナ限定ならフィルタ追加が望ましい。
  - `tickArchLich` は `if (!pillar66Triggered && hpRatio <= 0.66)` / `else if (!pillar33Triggered && hpRatio <= 0.33)` のため、高火力で 66% 超から一気に 33% 以下へ削ると 5 tick 間隔で 2本 + 2本 = 計 4本の封印柱が同時出現し得る。
- **修正要否**: 任意

#### [P2-3] `RaidMobService` 警報メッセージのレガシー色コード混在
- **箇所**: `fugu-raid/src/main/java/dev/fugu/raid/RaidMobService.java:1214`
- **詳細**: `Component.text("§c[警報] 斥候が増援を要請！", NamedTextColor.RED)` で Adventure の `NamedTextColor.RED` を指定しつつ文字列先頭にレガシー `§c` が混在している（`Component.text("[警報] 斥候が増援を要請！", NamedTextColor.RED)` に統一推奨）。
- **修正要否**: 任意

---

## 4. `FRH1` v1 ワイヤプロトコル互換性検証（サーバー ↔ クライアント）

`fugu-raid` 側 `RaidHudWireCodec.java`（L1-514）と `fugu-companion-client` 側 `RaidHudProtocolCodec.java`（L1-369）および `RaidHudSnapshot.java`（L1-127）をバイト単位で照合した結果、**全フィールド・順序・型・定数・上限が 100% 完全一致**していることを確認した。

| 項目 | サーバー (`RaidHudWireCodec`) | クライアント (`RaidHudProtocolCodec`) | 照合結果 |
| :--- | :--- | :--- | :---: |
| チャネル名 | `fugu:raid_hud_s2c` | `fugu:raid_hud_s2c` | 一致 |
| Magic / Version | `{'F','R','H','1'}` / `1` (`byte`) | `{'F','R','H','1'}` / `1` (`byte`) | 一致 |
| 最大バイト長 / 文字列長 | `32,768` / `128` chars | `32,768` / `128` chars | 一致 |
| Inactive フレーム | 6 bytes (`F R H 1 1 0`) | 6 bytes (`F R H 1 1 0`) | 一致 |
| Active 固定フィールド (1〜24) | `tier(byte)`〜`downedRemainingMs(int)`（計24項目） | 同一順序・同一型・同一範囲検証 | 一致 |
| Party 配列 (25) | `count(byte 0..4)` × `[name(UTF), floorIndex(byte 0..3), dist(double>=0), downed(bool), downedRemMs(int>=0)]` | 同一順序・同一型・同一範囲検証 | 一致 |
| Minimap 配列 (26〜30) | `gridW(byte 0..8)`, `gridD(byte 0..8)`, `playerCellX/Z(byte -1..W-1)`, `cellCount(short 0..64)` × `[cx, cz, cellType(0..10), linkMask(0..15), visited(bool)]` | 同一順序・同一型・同一範囲検証 | 一致 |
| Bitmask / Enum 定数 | `LINK_N=1, E=2, S=4, W=8` / `EXTRACT 0..3` / `CELL 0..10` | 同一値 | 一致 |
| Inactive 送信網羅性 | `handleLeave`, `settleDeath`, `onPlayerQuit`, `onPlayerJoin(非参加者)`, `settleExtract`, `endRunTimeout`, `finishRunIfEmpty`, `shutdown`, `FuguRaidPlugin.onDisable` | — | 網羅確認 |

---

## 5. Wave 2A 仕様適合チェック（問題なし確認項目）

- **難易度スケーリング (`RaidDifficultyMath`)**: パーティ倍率 `1.0 + 0.55 * (n - 1)`（1/2/3/4人 = `1.00 / 1.55 / 2.10 / 2.65`）、攻撃倍率 `+10%/人`、各 Tier 通常/エリート/ボス HP レンジ（T1: 90-150 / 450-600 / 2000, T2: 180-320 / 900-1300 / 4500, T3: 320-550 / 1600-2400 / 8000）が `B-149-RAID-REBORN.md` §2 と一致。
- **役割別 Mob (`RaidMobRole` / `RaidMobArchetype` / `RaidMobService`)**: 5種ロール全割当、`VANGUARD` ノックバック耐性 `0.45`、`ALARM_SCOUT` 6秒猶予・1ラン増援上限6体・セーフゾーン回避・`paidMobUuids` 二重ドロップ防止を確認。
- **固有ボス3種 (`RaidBossArchetype` / `RaidBossService`)**: `IRON_WARDEN`（衝撃波+NaN安全ノックバック）、`ARCH_LICH`（封印柱 `AI=false`/`Gravity=false`、50% DR→破壊後4秒 +35%）、`FORGE_TITAN`（ゾンビ化無効、HP50% Phase 2、ATK +15%、過熱4秒 1.4x）、ドロップへの `RaidLootTag.markActiveRun` 付与・`rewardPaid` 原子的二重防止・経験値/装備ドロップ 0・`EntitiesLoadEvent` 残留掃除を確認（上記 P1-1〜P1-3 解消後にマージ可）。

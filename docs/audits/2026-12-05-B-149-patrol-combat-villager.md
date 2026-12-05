# B-149 独立パトロール監査報告（Wave 2B `fugu-combat` ＆ Wave 4B `fugu-villager-bridge`）

- **監査日**: 2026-12-05
- **監査担当**: Gemini 4 Neon（独立パトロール）
- **対象ブランチ / worktree**: `feat/b149-raid-reborn`（`C:\Users\12100f\.local\share\opencode\worktree\779a04\b149-raid-reborn`）
- **対象仕様**: `docs/batches/B-149-RAID-REBORN.md`
- **監査範囲**:
  - Wave 2B (`fugu-combat`): `CombatConfig.java`, `FuguCombatPlugin.java`, `SoulListener.java`, `RaidCombatRewardService.java`, `RaidCombatRewardServiceImpl.java`, `RaidSkillRollMath.java` および新規テスト 3 本
  - Wave 4B (`fugu-villager-bridge`): `TraderEnchantments.java`, `TraderSellService.java`, `ShopCompanionBridge.java` および更新テスト 3 本（関連参照: `VillagerTradeGui.java`, `VillagerTradeGuiListener.java`, `TraderShopScreen.java`, `ItemTradeLogCore.java`, `RaidLootTag.java`）
- **単体テスト実行結果**: `.\gradlew.bat :fugu-combat:test :fugu-villager-bridge:test --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL**（Round 1 / Round 2 とも全テスト PASS）
- **Round 1 判定**: FAIL（P0: 0 / P1: 2 / P2: 3）
- **Round 2 最終判定**: **PASS**（**P0: 0 / P1: 0 / P2: 2** — 非ブロッキング衛生・Wave 4A 結合メモのみ）
  - Wave 2B (`fugu-combat`): **PASS**（P0: 0 / P1: 0 / P2: 1）
  - Wave 4B (`fugu-villager-bridge`): **PASS**（P0: 0 / P1: 0 / P2: 1）

> Round 2 にて `fugu-villager-bridge` の P1-1・P1-2・P2-1 の全 3 件の修正および回帰テスト追加・全テスト再実行 PASS を直接確認。Wave 2B（`fugu-combat`）・Wave 4B（`fugu-villager-bridge`）ともに P0=0 / P1=0 で合格。

---

## 指摘一覧

| ID | 重要度 | 修正要否 | モジュール / 箇所 | 内容・影響・修正案 |
|---|---|---|---|---|
| **P1-1** | **P1** | **要修正** | `fugu-villager-bridge/src/main/java/dev/fugu/villager/TraderSellService.java:756-772` | **鑑定アーティファクト売却がバニラ素材の `item_trade_log` / `price_oracle_dirty` を汚染する。**<br>`afterPay()` で `isBag == false` の全売却に対し `VillagerTradeLogDecision.afterSale(primary.getType().getKey().toString(), quantity, totalMinor)` → `ItemTradeLogHook.record(plugin, row)` が実行される。カスタム PDC の鑑定アーティファクト（10,000〜80,000 コイン）を売却すると、ベースとなるバニラ素材（例: `minecraft:amethyst_shard` 等）の超高額売却として `item_trade_log` へ記録され、`ItemTradeLogCore.insert()` が `price_oracle_dirty` をマークするため、Jev 価格オラクル（`AnonymousAggregateCore` `itemFlows`）および `fugu-market` 出来高信号（`volumeBetween`）を歪める。<br>**修正案**: 空バッグ（`isBag`）と同様に、レイド鑑定アーティファクト売却（`TraderEnchantments.hasAnyRaidArtifactPdc(primary)` または `isRaidArtifact` フラグ伝播）時はバニラ素材の `ItemTradeLogHook.record` をスキップし、回帰テストを追加する。 |
| **P1-2** | **P1** | **要修正** | `fugu-villager-bridge/src/main/java/dev/fugu/villager/TraderSellService.java:226-233, 420-431` | **非闇市バッグ対応トレーダー（`general` ポッケ）の空バッグ売却経路で `hasBlockedCustomPdc` 検査が欠落。**<br>`sellPlayerSlot()`（226-233 行）および `appraiseSlot()`（420-431 行）の `!def.buybackAll()` 分岐内で、`def.hasBags() && BagSoftDep.isBag(...)` が `TraderEnchantments.hasBlockedCustomPdc(..., BagSoftDep.available())` より前に評価される。そのため `fugu_raid:raid_loot` / `sealed_skill_tier` / `raid_key_tier` 等の拒否対象 PDC が付いた空バッグは、闇市では拒否される一方、`general` のクラシック GUI・Companion UI 双方で売却可能となってしまい「100% 売却拒否」契約に抜けが生じる。<br>**修正案**: `sellPlayerSlot()` と `appraiseSlot()` の双方で `def.hasBags() && BagSoftDep.isBag(...)` に入る前に `TraderEnchantments.hasBlockedCustomPdc(stack, BagSoftDep.available())` を判定し拒否する（`BagSoftDep.available() == true` 時、通常の空バッグは `hasBlockedCustomPdc == false` のため非退行）。 |
| **P2-1** | **P2** | 推奨 | `fugu-villager-bridge/src/main/java/dev/fugu/villager/TraderEnchantments.java:39-43, 93-101` | **`fugu_raid:raid_run_id` の多層防御ブロック未登録。**<br>`fugu-raid` 側の `RaidLootTag.isRaidLoot()`（`RaidLootTag.java:48-49`）は `fugu_raid:raid_loot` **または** `fugu_raid:raid_run_id` の存在で未脱出戦利品と判定している。`TraderEnchantments.hasBlockedCustomPdc()` にも `fugu_raid:raid_run_id` を追加しておくと、片方欠落した異常品でも 100% 拒否できる。 |
| **P2-2** | **P2** | 推奨 | `fugu-combat/src/main/java/dev/fugu/combat/RaidCombatRewardServiceImpl.java:49-118`<br>`fugu-combat/src/test/java/dev/fugu/combat/SoulListenerRaidTest.java:167` | **仮想倉庫経路での `idempotencyKey` 非重複抑止の明文化＆テスト削除予定 API 警告。**<br>(1) `openSealedSkillTome(..., idempotencyKey)` の `idempotencyKey` はフォールバック郵便（`mailbox.grantSkillItem`）にのみ使用され、`VIRTUAL_STORAGE` 直接追加経路では重複抑止しない。Wave 4A 側がメインスレッドで同期的に封印書を消費する前提なら実害は低いが、Javadoc へスコープを明記するか必要に応じ短期冪等ガードを検討すること。<br>(2) `SoulListenerRaidTest.java:167` で `EntityDamageByEntityEvent` の `@Deprecated(forRemoval = true)` コンストラクタによるコンパイル警告が 1 件発生している。 |
| **P2-3** | **P2** | 契約メモ | `fugu-villager-bridge/src/main/java/dev/fugu/villager/TraderEnchantments.java:135-168`<br>`docs/batches/B-149-RAID-REBORN.md:70, 84` | **Wave 4A 結合に向けた PDC 3 キー厳格型契約＆サービス名表記の整合。**<br>(1) `TraderEnchantments.raidArtifactValueMinor()` は `fugu_raid:artifact_id`（`STRING`・非空白）・`fugu_raid:artifact_tier`（`INTEGER`・`1..4`）・`fugu_raid:artifact_value_minor`（`LONG`・`1..1_000_000_000_000L`）の 3 キーすべてを厳密な型で要求する（欠落・型違い時はフェイルクローズで買取不可）。Wave 4A（`fugu-raid`）実装時に同一の型・範囲で書き込むこと。<br>(2) 計画書 70 行目の `RaidSkillRewardService` と実装インタフェース名 `RaidCombatRewardService` に名称差があるため、Wave 4 完了時に計画書側の記載を統一すること。 |

---

## チェック項目別 監査結果

### 1. Wave 2B: `fugu-combat`（判定: **PASS**）

| # | 監査項目 | 結果 | 根拠（ファイル:行） |
|---|---|---|---|
| 1-1 | `fugu_raid_boss`（+500 XP / elite ソウル）と `fugu_raid_elite`（+150 XP / elite ソウル）の分岐 | **PASS** | `SoulListener.java:89-98, 113-128`。`config.soulPerEliteKill()`（既定 50）を付与し、`raidBoss` を `raidElite` より先に評価するため両タグ併存時も二重付与なし。 |
| 1-2 | 既存モブ（`fugu_elite` / `fugu_hunt_boss` / `fugu_elite_leader` / `fugu_combat_crazy_elite` / 通常モブ）および `CombatParticipationService` との非退行・二重付与防止 | **PASS** | `SoulListener.java:91-128`、`CombatParticipationService.java:407-416`、`CrazyEliteService.java:71-74`。`CombatParticipationService.isRewardedMob()` はレイドタグを対象外とし、`participationRewarded` の 3 条件と 1 対 1 一致。`SoulListenerRaidTest.java:79-180` でも検証済み。 |
| 1-3 | `RaidSkillRollMath` の重み合計 1000・Tier 1..3 クランプ・boss/non-boss Ult 率＆レベル範囲 | **PASS** | `RaidSkillRollMath.java:8-115`、`Rarity.java:7-11`（`COMMON/RARE/EPIC/LEGENDARY` 順一致）。全 6 行の重み合計 = 1000、Boss Ult 率 10/15/25%・Non-Boss 5/8/12%、レベル範囲 Boss 1-3/2-3/2-4・Non-Boss 1-2/1-3/2-3、`clampTier` 1..3、`resolveJob` の null/未実装 → `HUNTER` フォールバックすべて `RaidSkillRollMathTest.java` で境界検証済み。 |
| 1-4 | `RaidCombatRewardServiceImpl` の仮想倉庫満杯フォールバック＆フェイルクローズ | **PASS** | `RaidCombatRewardServiceImpl.java:62-129, 162-171`。`virtualStorageCap > 0 && storage.size() >= cap` 時に `MailboxRewards.grantSkillItem` へフォールバックし、両方失敗時は `data.addSkill` / `store.save` / `store.flush` を一切呼ばず `ok=false, placement="FAILED"` でフェイルクローズ。`grantRaidExtractionBonus`（132-160 行）も異常引数拒否・オンライン/オフライン分岐・永続化を確認済み。 |
| 1-5 | `FuguCombatPlugin` のサービス登録・`onDisable` 解除漏れなし | **PASS** | `FuguCombatPlugin.java:238-245` で全依存初期化後に `ServicePriority.Normal` で登録、`FuguCombatPlugin.java:292` の `onDisable()` で `Bukkit.getServicesManager().unregisterAll(this)` を実行（`!enabled` 時は双方スキップ）。 |

### 2. Wave 4B: `fugu-villager-bridge`（判定: **FAIL** — P1: 2 件）

| # | 監査項目 | 結果 | 根拠（ファイル:行） |
|---|---|---|---|
| 2-1 | 未脱出 `fugu_raid:raid_loot`（`artifact_value_minor` 併存含む）の 100% 売却拒否 | **FAIL (P1-2)** | 闇市（`TraderSellService.java:235, 446, 501, 529`, `TraderEnchantments.java:93-95, 136`）および一般プレーン買取（`isPlainMeta` 875 行）では 100% 拒否。ただし `general` トレーダーの空バッグ売却経路（`TraderSellService.java:226-233, 420-431`）で `hasBlockedCustomPdc` が未チェックのため P1-2 と判定。 |
| 2-2 | `fugu_raid:sealed_skill_tier` / `fugu_raid:raid_key_tier` の 100% 売却拒否 | **FAIL (P1-2)** | `TraderEnchantments.java:96-101` でブロック済みだが、2-1 と同様に `general` 空バッグ売却経路での検査欠落（P1-2）が該当。 |
| 2-3 | 脱出済み鑑定アーティファクトの闇市限定・正確買取・オーバーフロー/上限/先消費/返却・郵便フォールバック/`inFlight` 排他 | **FAIL (P1-1)** | `TraderSellService.java:208-336, 497-513, 567-630, 646-755` で `artifact_value_minor × take` の `Math.multiplyExact`・上限 `1_000_000_000_000L`・先消費（`InventoryFit.takeFromSlot`）・失敗時 `returnOrMail`・`inFlight` 排他はすべて健在。ただし `afterPay()`（768-772 行）でバニラ素材 ID として `ItemTradeLogHook.record` へ記録してしまう経済汚染（P1-1）があるため FAIL。 |
| 2-4 | 闇市以外の固定トレーダーでの鑑定アーティファクト拒否 | **PASS** | `traders.yml` は `blackmarket` のみ `buyback-all: true`（`TraderCatalogTest.java:70-74` で固定保証）。他トレーダーは `sell()` / `appraiseSlot()` の `isPlainMeta()`（875 行: `!pdc.isEmpty()` で拒否）および `sellPlayerSlot()`（231 行）で拒否。納品（`TraderDeliveryService` → `VillagerBarter`）も `countPlain` / `isPlain` 経由で拒否。 |
| 2-5 | Companion 3D ショップ UI プレビュー額（`+¥...`）と実売却額の 100% 一致 | **PASS** | `ShopCompanionBridge.java:535-543, 836-853` と `TraderSellService.sellCompanionSlot()`（588, 597 行）が同一の `appraiseSlot()` を使用し、`TraderShopScreen.java:814, 953` は `entry.unitSellMinor()` をそのまま表示。実売却額は `Math.multiplyExact(unitSellMinor, take)` で完全一致。 |
| 2-6 | 既存エンチャント査定・ガチャ景品ボーナス 0・空バッグ 80% 買取の非退行 | **PASS** | `TraderEnchantments.java:178-232`, `TraderSellService.java:276-300, 339-400, 455-470, 542-564`, `TraderSellServiceTest.java:116-143`, `TraderEnchantmentsTest.java:20-86` で全項目非退行を確認済み。 |

---

## Round 2 再監査結果（2026-12-05）

- **再監査判定**: **PASS**（**残 P0: 0 / P1: 0 / P2: 2**）
- **再実行テスト**: `.\gradlew.bat :fugu-combat:test :fugu-villager-bridge:test --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL**（全テスト PASS）

| ID | Round 1 指摘 | Round 2 検証結果 | 確認箇所・根拠 |
|---|---|---|---|
| **P1-1** | 鑑定アーティファクト売却がバニラ素材の `ItemTradeLogHook` / `price_oracle_dirty` へ誤記録される | **CLOSED (PASS)** | `TraderSellService.java:819-823, 893-911` で `shouldRecordVanillaSaleLog()` を導入し、空バッグ・鑑定アーティファクト（`hasAnyRaidArtifactPdc`）・ブロック対象 PDC を `ItemTradeLogHook.record` から完全除外。通常品・ガチャ景品は非退行。`TraderSellServiceTest.excludesRaidArtifactsAndBagsFromVanillaItemTradeLog` で検証済み。 |
| **P1-2** | 非闇市バッグ対応トレーダー（`general`）の空バッグ売却経路で `hasBlockedCustomPdc` 検査が欠落 | **CLOSED (PASS)** | `TraderSellService.java:226-230`（`sellPlayerSlot`）および `426-429`（`appraiseSlot`）で `!def.buybackAll()` 分岐より前に `refusesSell` / `hasBlockedCustomPdc(..., BagSoftDep.available())` を先行検査。さらに `sellEmptyBagSlot`（345-348 行）と共通化した `appraiseBagSlot`（500-546 行、`ArithmeticException` 保護付き）でも二重防御。`TraderSellServiceTest.nonBlackmarketAndBlackmarketBagRoutesRejectRaidTaggedEmptyBags` で通常空バッグ 80% 買取非退行と 4 種レイドタグ拒否を検証済み。 |
| **P2-1** | `fugu_raid:raid_run_id` の多層防御ブロック未登録 | **CLOSED (PASS)** | `TraderEnchantments.java:40, 97-99` に `RAID_RUN_ID`（`fugu_raid:raid_run_id`）を追加し `hasBlockedCustomPdc` および `raidArtifactValueMinor` / `appraiseRaidArtifact` で完全遮断。`TraderEnchantmentsTest`・`TraderSellServiceTest` で単体・アーティファクト併存・空バッグ併存のすべてを検証済み。 |
| **P2-2** | `fugu-combat` の `idempotencyKey` Javadoc 明文化＆テスト削除予定 API 警告 | **OPEN (非ブロッキング)** | Wave 2B は Round 1 時点で PASS。必要に応じ後続清掃で対応可。 |
| **P2-3** | Wave 4A 結合向け PDC 3 キー厳格型契約・計画書サービス名表記統一 | **MEMO (非ブロッキング)** | Wave 4A 実装・計画書クローズ時の申し送り事項として維持。 |

### 新規リグレッション確認
- `ShopCompanionBridge.java` / `ShopCompanionBridgeTest.java`: 変更なし、`appraiseSlot` 共有によるプレビュー額と実売却額 100% 一致を維持。
- 非闇市トレーダー（`general` 含む）での通常空バッグ 80% 買取・通常プレーン買取・闇市エンチャント査定・ガチャ景品ボーナス 0・鑑定アーティファクト非闇市拒否のすべてについて退行なしを確認。

# B-149 Fugu Raid Reborn 独立パトロール監査レポート（Wave 3A Round 2 + Wave 4A Round 1）

- **監査日**: 2026-12-05
- **担当**: 独立パトロール監査（Gemini 4 Neon）
- **対象ワークツリー**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b149-raid-reborn` (`feat/b149-raid-reborn`)
- **監査範囲**: `fugu-raid`（Wave 3A R1 全7件の修正再検証 + Wave 4A 報酬4系統 / 鑑定品 / ボス封印書 / 戦術品 / 高額SINK入場料＆CD / 永続戦績＆ランキング / ロビー一括換金 GUI）および `fugu-villager-bridge`・`fugu-combat` 契約照合
- **制約確認**: ソースコード編集 0 件 / `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 未改変確認済み

---

## 1. 総合判定サマリ

| 監査対象 | 判定 | P0 | P1 | P2 | 備考 |
| :--- | :--- | :---: | :---: | :---: | :--- |
| **Wave 3A Round 2（再検証）** | **PASS** | 0 | 0 | 0 | R1 指摘の P1×3 / P2×4 はすべて解消確認済み |
| **Wave 4A Round 1（新規監査）** | **FAIL（要修正）** | **3** | **3** | **3** | `/raid join` 無課金タダ乗り・`STARTING` 中の課金消失・一括換金ロスト/増殖リスク等の重大経済バグあり |

### テスト実行検証結果
- 実行コマンド: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`, `.\gradlew.bat :fugu-raid:test --rerun-tasks --no-daemon`
- 結果: **BUILD SUCCESSFUL**（**44 スイート / 365 テスト / 失敗 0 / エラー 0 / スキップ 0**）

---

## 2. Wave 3A Round 2 再検証結果（全7件 RESOLVED → PASS）

| R1 ID | 内容 | 検証箇所 (`file:line`) | 状態 |
| :--- | :--- | :--- | :--- |
| **P1-1** | `FRENZY`/`ELITE_SURGE` が `purgeOwnedEntities` 後に適用されること | `RaidMobService.java:325-341`（9引数 `spawnPlannedMobs` で `purgeOwnedEntities` 実行後に両フラグ設定）, `RaidRunService.java:718-731` | **RESOLVED** |
| **P1-2** | ダウン時 `closeInventory()`・GUI操作遮断・ギミック事前キャンセル尊重・`LOCKED_VAULT` オフハンド遮断 | `RaidDownedService.java:155-159,428-447` (`closeInventory` + `InventoryOpen/Click/Drag` `LOWEST` 遮断), `RaidGimmickService.java:702-705,726-733,751-763` | **RESOLVED** |
| **P1-3** | `VOLATILE_FLOOR` セーフゾーン保護 & `entered==0`/ビルド失敗時の `clearWave3RunServices()` | `RaidRunService.java:2618` (`!mobService.isInSafeZone`), `RaidRunService.java:794,841` (`clearWave3RunServices`) | **RESOLVED** |
| **P2-1** | ダウン死亡/時間切れ時の HP 全快 | `RaidRunService.java:1561-1563,2330,2339-2353` (`restoreFullHealth`) | **RESOLVED** |
| **P2-2** | ブレーカー他階フォールバック時の予備抽出解放階整合 | `RaidGimmickService.java:574-584` (`breakerTargetSecondaryFloor` 解放) | **RESOLVED** |
| **P2-3** | モブ・ボスのダウン中プレイヤーターゲット除外 | `RaidMobService.java:952`, `RaidBossService.java:763,1006` | **RESOLVED** |
| **P2-4** | 全離脱経路での `DARKNESS` 解除 | `RaidRunService.java:633,984,1072,1452,1560,2355-2369` (`clearRaidStatusEffects`) | **RESOLVED** |

---

## 3. Wave 4A Round 1 監査結果

### 3.1 P0（経済崩壊・お金消失・アイテム消失のため修正絶対必須: 3件）

#### [P0-1] `/raid join` 経路に課金・クールダウン検証が一切無く、完全無課金タダ乗り（およびリーダー離脱によるパーティ全員 0 円出撃）が成立する
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:555-589` (`joinRun`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:616-623` (`handleLeave` — `STARTING` 返金)
- **詳細 / 再現手順**:
  1. **稼働中（`ACTIVE`）の無課金・CD無視タダ乗り（L565-589）**: `joinRun` は `entryBillingService.preflightAndCharge` もクールダウン確認も `statsStore.recordEntryCooldown` / `recordRunStarted` も一切実行せず `enterActiveRun(player)` を呼ぶ。1 名が Tier 3（15,000 コイン）を開始した直後に他プレイヤーが `/raid join` すれば、**入場料 0 円・CD 0 秒・FuguCore 非稼働時でも** Tier 3（期待報酬 50k〜80k）へ何度でも参加可能。
  2. **待機中（`STARTING`）の 0 円抜け道（L560-563 + L616-622）**: プレイヤー A が Tier 3 を開始（15,000 円課金、`STARTING` 状態）→ プレイヤー B が `/raid join`（未課金のまま `enqueuePendingStarter(B)`）→ プレイヤー A が `/raid leave`（`refundPendingStarter` で 15,000 円全額返金）→ ビルド完了後、**プレイヤー B がパーティ合計 0 円・CD 無視で Tier 3 へ突入**できる。
- **修正要否**: **必須（P0）**
- **推奨修正方針**:
  - `joinRun` の `STARTING`・`ACTIVE` 両経路で、対象ランの `effectiveTier` に対する `entryBillingService` 課金＆クールダウン事前検証を必須化する（未課金・残高不足・CD中・Core非ACTIVE は即拒否）。
  - `STARTING` 中の参加者は `ChargedRun` へ追加登録して離脱/失敗時に確実に返金対象とし、`ACTIVE` 途中参加時は入場成功後に即クールダウン・開始戦績を確定（入場失敗時は即返金）する。

#### [P0-2] `STARTING` 中のサーバー停止（`shutdown`）・管理者 `/raid end`（`endRunTimeout`）で既課金入場料が永久消失する + メインスレッド同期ブロック＆タイムアウト時未返金
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:1103-1120` (`shutdown`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:1506-1522` (`endRunTimeout`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidEntryBillingService.java:138-154, 342-382` (`preflightAndCharge` / `CoreBridge.postSink`)
- **詳細**:
  1. **`shutdown()` / `endRunTimeout()` の `STARTING` 中未返金（確実なお金消失）**: `onRunBuildFailed`（L843-845）および `entered == 0`（L796-798）では `entryBillingService.refundRun` が呼ばれるが、`shutdown()`（L1111-1120）および `/raid end` 経由の `endRunTimeout()`（L1516-1522）では `finishing.pendingStarters()` をキャンセルするだけで **`entryBillingService.refundRun(finishing.runId(), ...)` を呼んでいない**。ビルド生成中にサーバー停止または管理者 `/raid end` が走ると、課金済み入場料（4人 Tier 3 で最大 60,000 コイン）が永久に返金されない。
  2. **メインスレッド 5秒×人数ブロッキング & タイムアウト時のお金消失（`RaidEntryBillingService.java:138-154, 355-360`）**: `CoreBridge.postSink` が Paper メインスレッド上で `postSinkChargeAsync(req).get(5, TimeUnit.SECONDS)` を同期待機している（4人パーティで最悪 20 秒のサーバーフリーズ / Watchdog 強制終了リスク）。さらに `get(5s)` が `TimeoutException` となった場合、Core 側で 5.1 秒後に課金コミットされても `postSink` が `false` を返し、L143-150 の補償ループは **`charged`（先行メンバーのみ）しか返金せずタイムアウトした本人 `memberId` を返金しない**ため、本人の入場料が消失する。
  3. **開始状態ロック前の課金（`RaidRunService.java:433-448, 514-533`）**: `session.beginStarting` の前に課金処理を行っているため、将来非同期化した際や連続操作レース時に無駄な課金→即返金が発生しやすい順序になっている。
- **修正要否**: **必須（P0）**
- **推奨修正方針**:
  - `shutdown()` と `endRunTimeout()` の `finishing != null` 処理で必ず `entryBillingService.refundRun(finishing.runId(), ...)` を呼ぶ（既に `confirmEnteredAndRefundAbsent` 済みなら `activeChargesByRun` が空のため完全冪等 no-op）。
  - `preflightAndCharge` の決済をメインスレッド同期 `.get(5, SECONDS)` から非同期チェーン（開始排他ロック＋タイムアウト/不明結果の補償または厳格ログ）へ移行し、タイムアウト本人分の課金消失・メインスレッドフリーズを解消する。

#### [P0-3] ロビー一括換金（`RaidArtifactExchangeService`）のオーバーフロー時アイテム永久消失・`restoreOrMail` の郵便失敗無視ロスト・`OUTCOME_UNKNOWN` 時の二重増殖リスク
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidArtifactExchangeService.java:124-150, 194-196` (`exchangeAllExtracted`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidArtifactExchangeService.java:219-234` (`restoreOrMail`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidArtifactExchangeService.java:260-263` (`CoreBridge.postRewardAsync`)
- **詳細**:
  1. **オーバーフロー時のアイテム永久消失（L134-137, 145, 194-196）**: インベントリ走査中に `inv.setItem(i, null)` でアイテムを即時消去しながら `Math.addExact` で合算しているため、途中スロットまたはオフハンドで `ArithmeticException` が発生すると `catch (ArithmeticException)`（L194-196）が **`restoreOrMail` を呼ばずに終了し、既に消去した先行スロットの鑑定品が永久消失する**。
  2. **`restoreOrMail` の戻り値無視による永久消失（L219-234）**: コイン付与が失敗する典型ケースは `FuguCore` 停止・不調時であるにもかかわらず、`restoreOrMail` はプレイヤー切断時やインベントリ満杯時に `mailboxFallback.deliverByKey(...)` の戻り値（`CORE_UNAVAILABLE` / `EXPLICIT_REJECTED`）を一切確認せず破棄している。結果、インベントリ満杯または非同期中ログアウト＋Core 不調が重なると鑑定品が永久消失する。
  3. **例外握りつぶしによる増殖リスク（L260-263）**: `CoreBridge.postRewardAsync` が `.exceptionally(ex -> false)` でタイムアウト/通信断（`OUTCOME_UNKNOWN`）を明確失敗（`false`）と同一視しているため、Core 側で実際にはコイン付与が成功していた場合に `restoreOrMail` が走って **コイン＋鑑定品の二重増殖** が成立し得る。
- **修正要否**: **必須（P0）**
- **推奨修正方針**:
  - インベントリから削除する前に全対象スロットの合計額（`Math.addExact`）を事前検証し、上限超過時は 1 点も削除せず拒否する（あわせて `catch` 内でも `consumed` 非空なら必ず返却する）。
  - `restoreOrMail` で `deliverByKey` が `DELIVERED` 以外のとき、オンラインなら安全ドロップまたは `RaidRecoveryStore` 永続退避へフォールバックし無言消失をゼロにする。
  - `CoreBridge` で明確エラーと `OUTCOME_UNKNOWN`（例外/タイムアウト）を分離し、不明時は二重返却せず監査ログ・保留扱いとする。

---

### 3.2 P1（マージ前に修正必須: 3件）

#### [P1-1] 戦術アイテム（`medkit`・`extract_flare`）が `fugu_raid:raid_key_tier` を共用しているため「レイド鍵」として誤認識・誤消費され HUD 鍵数も水増しされる
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidTacticalItems.java:44, 71`
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidGimmickService.java:142-149, 161-209` (`isRaidKey`, `countKeys`, `consumeOneKey`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidHudBridge.java:291`
- **詳細**: `RaidTacticalItems` が闇市売却防止のため `RaidGimmickService.RAID_KEY_TIER_KEY` を設定しているが、`RaidGimmickService.isRaidKey(ItemStack)`（L142-149）は `RAID_KEY_TIER_KEY` の有無だけを見ており `RaidTacticalItems.isTacticalItem(stack)` を除外していない。その結果:
  - 出現率 22% の `medkit` や `extract_flare` を所持しているだけで HUD の `keyCount` が水増しされる。
  - 施錠金庫（`LOCKED_VAULT`）や未解放の予備脱出へ触れると、**レイド鍵の代わりに `medkit` / `extract_flare` が消費されて解錠できてしまう**。
- **修正要否**: **必須（P1）**
- **推奨修正方針**: `RaidGimmickService.isRaidKey` の先頭で `if (RaidTacticalItems.isTacticalItem(stack)) return false;` を追加する（闇市側 `TraderEnchantments` は `fugu_raid:raid_key_tier` による戦術品売却拒否を維持できる）。あわせて `RaidArtifactItems.appraiseExtractedUnitMinor` にも `RaidTacticalItems.isTacticalItem` 除外を明記し、単体テストを追加する。

#### [P1-2] `RaidTomeListener` / `RaidTacticalListener` の消費順序不備・事前キャンセル未検査・両手持ち二重発火リスク
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidTomeListener.java:32-75, 101-128`
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidTacticalListener.java:65-99, 136-142`
- **詳細**:
  1. **`RaidTomeListener`（L61-74）**: `openSealedSkillTome(...)` を実行してスキル付与した**後**に `consumeOneTome(...)` を呼んでいるが、事前に `event.getHand() != null` かつ実手元スロットが同一封印書であることを検証していない。またブロック右クリック時にメインハンドとオフハンド両方に封印書を持つと 1 クリックで 2 回発火して 2 冊連続消費され得る。
  2. **`RaidTacticalListener`（L65-98, 136-142）**: `EventPriority.NORMAL` で `RIGHT_CLICK_BLOCK` の事前キャンセル（バッグ競合等）を確認しておらず、`useExtractFlare`（L137-141）は `consumeOneFromHand` の成否を確認せずに `unlockAllSecondaryExtractsByFlare` を先行実行している。またメイン/オフ両手持ちのブロック右クリックで両ハンド発火し得る。
- **修正要否**: **必須（P1）**
- **推奨修正方針**:
  - 両リスナで `event.getHand() == EquipmentSlot.HAND || event.getHand() == EquipmentSlot.OFF_HAND` を厳格確認し、ブロック右クリック時に `HAND` が対象アイテムなら `OFF_HAND` を無処理キャンセルする。
  - `RaidTomeListener` は呼出前に実手元スロットと `item` の一致を確認し、`RaidTacticalListener` は `useExtractFlare` 前に実手元スロット確認＆消費成否チェックを行う。

#### [P1-3] ボス討伐ドロップ（`populateBossDrops`）がラン戦利品倍率（`lootBonusMultiplier()`）を無視して `1.0` 固定で呼び出している
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidBossService.java:858-859`
  - 参照: `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:299-304`
- **詳細**: `RaidBossService.onEntityDeath`（L858-859）が `RaidWave4LootPopulator.populateBossDrops(event.getDrops(), arch.tier(), runId, seed, 1.0);` と倍率 `1.0` を固定で渡しているため、Tier 3 変異・呪いの祭壇（+35%）・アンブッシュ制圧（+15%）の戦利品倍率がボスの追加アーティファクト抽選（`mult >= 1.15` / `1.25`）へ一切反映されない。
- **修正要否**: **必須（P1）**
- **推奨修正方針**: `double mult = runService != null ? runService.lootBonusMultiplier() : 1.0;` を `populateBossDrops` へ渡す。

---

### 3.3 P2（軽微 / 品質向上推奨: 3件）

#### [P2-1] `currency-scale` 設定値と定数 `MINOR_PER_COIN = 100L` の参照不統一・見積額クランプ不整合
- **箇所**: `RaidArtifactExchangeService.java:87-105`, `RaidArtifactCatalog.java:17`, `RaidHudBridge.java:464`, `RaidRunService.java:2419`
- **詳細**: `RaidArtifactExchangeService` は `config.minorPerCoin()` を使用する一方、カタログ/HUD/戦績集計は定数 `100L` を直接参照している（デフォルト `scale=2` では一致するが設定変更時にズレる）。また `summarizeCarriedExtracted` はオーバーフロー時に `MAX_UNIT_MINOR` へクランプして表示するため `exchangeAllExtracted` の例外拒否と表示が食い違う。
- **修正要否**: 任意

#### [P2-2] `RaidTacticalListener.clearCooldowns()` が未呼出のままになっている
- **箇所**: `RaidTacticalListener.java:61-63`, `FuguRaidPlugin.java:93-95,189-221`
- **詳細**: `medkitCooldownUntilNanos` のクリア用メソッドがどのライフサイクル終了フックからも呼ばれておらず、長期稼働時にオフライン UUID が蓄積する。
- **修正要否**: 任意

#### [P2-3] `RaidStatsStore` のパーティ開始時連続同期保存 & ボス満杯ドロップの保護
- **箇所**: `RaidEntryBillingService.java:223-224`, `RaidStatsStore.java:225-298`, `RaidRunService.java:287-291`
- **詳細**: `confirmEnteredAndRefundAbsent` が 1 人につき `recordEntryCooldown` と `recordRunStarted` で計 2 回ずつ同期 YAML 保存（4 人 PT で 8 連続ファイル書込）を実行するため、1 回の一括保存メソッドに統合するとメインスレッド I/O が軽減される。また `onBossDefeated` で満杯時に足元ドロップしたボス封印書は他プレイヤーも拾得可能（パーティ内取り違え注意）。
- **修正要否**: 任意

---

## 4. Wave 4A 契約・正常性確認済み項目

- **闇市トレーダー契約一致（`fugu-villager-bridge` ↔ `fugu-raid`）**: `fugu_raid:artifact_id` (`STRING`), `fugu_raid:artifact_tier` (`INTEGER` 1..4), `fugu_raid:artifact_value_minor` (`LONG`, `coins * 100L`, 上限 `1_000_000_000_000L`) が `TraderEnchantments.java:39-52` と `RaidArtifactItems.java:22-27` で完全一致。未脱出 `raid_loot` / `raid_run_id`・封印書・鍵は双方で厳格拒否される。
- **`RaidLootTag.clearToVanilla()` のカスタム PDC 保護**: `RaidLootTag.java:137-193` にて `raid_loot` / `raid_run_id` のみを除去し、表示名・Lore・カスタム PDC キーを持つアーティファクト・封印書・極端ポーションは `isCleanVanillaMeta == false` で全メタデータを完全保持することを確認。
- **経済期待値 & 倍率クランプ**: `RaidArtifactCatalog` の 20 種鑑定品とチェスト＋ボス配分が T1 10k-15k / T2 25k-40k / T3 50k-80k に収まり、`clampEconomyMultiplier`（`0.5〜2.0`）によりインフレ暴走が抑止されていることを確認。
- **ソフト依存隔離**: `RaidCombatSoftDep`（`openSealedSkillTome` 契約完全一致・`ok == false` 非消費フェイルクローズ）および `RaidPotionSoftDep` は内部 `Bridge` クラス隔離によりプラグイン非導入時でも `NoClassDefFoundError` 安全。
- **永続戦績 & GUI 隔離**: `RaidStatsStore` の `.tmp` → `ATOMIC_MOVE`/`REPLACE_EXISTING` 原子保存・破損原本 `.corrupt-*` 隔離・`readOnlyDegraded` 保護・オフライン `playerdata` 非接触（`/raid resetcd` は `fugu.raid.admin` 権限＋`getOfflinePlayerIfCached` のみ）、および `RaidStatsGui` / `RaidLobbyGui` の `HIGHEST` 全クリック/ドラッグ遮断（アイテム窃盗不可・§5 準拠）を確認。

---

## 5. Wave 4A Round 2 最終再監査結果（2026-12-05 追記）

- **判定**: **FAIL（要再修正）**
- **残存 / 新規件数**: **P0: 1 件 / P1: 1 件 / P2: 2 件**
- **テスト実行検証**: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`, `.\gradlew.bat :fugu-raid:test --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL（44 スイート / 368 テスト / 失敗 0 / エラー 0 / スキップ 0）**
- **制約確認**: ソースコード編集 0 件 / `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 未改変確認済み

### 5.1 R1 全 9 件の修正検証結果

| R1 ID | 内容 | R2 検証箇所 (`file:line`) | 状態 |
| :--- | :--- | :--- | :--- |
| **P0-1** | `/raid join` の `STARTING` 非起動者遮断・`ACTIVE` 課金＆CD検証・失敗時返金・`onRunBuildReady` 再照合 | `RaidRunService.java:740-744,778-835,1016-1025`, `RaidEntryBillingService.java:209-247,361-376` | **RESOLVED** |
| **P0-2** | `shutdown`/`endRunTimeout` の `STARTING` 返金 + 非同期決済移行 + `issuedRefundKeys` 冪等保護 | `RaidRunService.java:507-535,629-656,1051-1053,1099-1101,1373-1375,1779-1781`, `RaidEntryBillingService.java:149-207,321-356` | **本体解消 / 新規 P0 退行あり（→ R2-P0-1）** |
| **P0-3** | 一括換金の事前全スロット検査・`OUTCOME_UNKNOWN` 非二重返却・`restoreOrMail` の `RaidRecoveryStore` 退避 | `RaidArtifactExchangeService.java:145-172,209-244,269-323`, `RaidRunService.java:249-255` | **RESOLVED**（軽微改善 → R2-P2-1） |
| **P1-1** | `RaidTacticalItems` を `isRaidKey` / `appraiseExtractedUnitMinor` から除外 | `RaidGimmickService.java:145`, `RaidArtifactItems.java:108` | **RESOLVED** |
| **P1-2** | `RaidTomeListener` / `RaidTacticalListener` の事前キャンセル確認・両手持ち抑止・消費前検証 | `RaidTomeListener.java:40-91`, `RaidTacticalListener.java:65-169` | **RESOLVED** |
| **P1-3** | `RaidBossService` から `runService.lootBonusMultiplier()` を `populateBossDrops` へ伝達 | `RaidBossService.java:858-860` | **RESOLVED** |
| **P2-1** | `minorPerCoin()` 参照統一 + `AppraisalSummary.overflow()` 追加 | `RaidRunService.java:245-247,1864,2677-2693`, `RaidHudBridge.java:454-470`, `RaidArtifactExchangeService.java:121-123` | **RESOLVED**（軽微表示 → R2-P2-2） |
| **P2-2** | `tacticalListener.clearCooldowns()` を `clearWave3RunServices` / `onDisable` へ接続 | `FuguRaidPlugin.java:94-95,216-218`, `RaidRunService.java:2701-2704` | **RESOLVED** |
| **P2-3** | `RaidStatsStore` 一括保存 + ボス封印書満杯保護 | `RaidStatsStore.java:296-320`（一括保存 OK）/ `RaidRunService.java:537-587` | **一括保存解消 / 新規 P1 退行あり（→ R2-P1-1）** |

### 5.2 Wave 4A Round 2 新規検出事項

#### [R2-P0-1] `RaidEntryBillingService` が未課金確定の `STALE_CONTROL_EPOCH` および `OUTCOME_UNKNOWN` 時に `postSourceRewardAsync` で無条件返金（コイン新規発行）を実行し、通貨増殖が成立する
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidEntryBillingService.java:235-242` (`chargeSingleForActiveJoinAsync`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidEntryBillingService.java:296-312` (`chargeMembersSequentiallyAsync`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidEntryBillingService.java:592-631` (`CoreBridge.postRefundAsync` / `classifyOutcome`)
  - 参照契約: `fugu-core-paper/src/main/java/dev/fugu/core/currency/CurrencyCore.java:250,258,273,282`, `plans/00-ARCHITECTURE.md:244`
- **詳細**:
  1. `CoreBridge.classifyOutcome`（L625-628）が `STALE_CONTROL_EPOCH`・`INTERNAL`・`COMMIT_UNKNOWN` およびクライアント側 5 秒タイムアウト/例外（L615-617）をすべて `PostingOutcome.OUTCOME_UNKNOWN` へ分類し、L235-241 および L296-312 で対象メンバー本人に対しても即座に `issueIdempotentRefund`（`postSourceRewardAsync` によるコイン発行）を呼び出している。
  2. `CurrencyCore.java:250,258,273,282`（および `plans/00-ARCHITECTURE.md:244`）の通り、`STALE_CONTROL_EPOCH` は DB 書込前のフェンス検査で確実に拒否される（**課金 0 円確定**）エラーであるにもかかわらず、`postRefundAsync`（L596）が最新 `ctx()` で `postSourceRewardAsync` を発行するため、**1 円も引かれていないプレイヤーへ参加料相当額（Tier 3 で +15,000 コイン）を無から生成**してしまう。
  3. さらに真の `COMMIT_UNKNOWN`・5 秒タイムアウト・`INTERNAL` の場合も、Core 側で課金がコミットされていないケースで無条件に `postSourceRewardAsync` を発行すると同じく通貨増殖が成立する（`RaidArtifactExchangeService` 側で厳守した「`OUTCOME_UNKNOWN` 時に無条件補償しない」原則と矛盾）。
- **修正要否**: **必須（P0）**
- **推奨修正方針**:
  - `STALE_CONTROL_EPOCH` はコミット前明確拒否（`PostingOutcome.EXPLICIT_REJECTED`）へ分類し、絶対に返金発行しない。
  - 真の `OUTCOME_UNKNOWN`（`COMMIT_UNKNOWN`・タイムアウト/例外・`INTERNAL`）発生時は、**既に `COMMITTED` が確定した先行パーティメンバーのみ**返金し、成否不明の当該メンバー本人への無条件 `postSourceRewardAsync` 発行は廃止する（`SEVERE` 監査ログ＋元冪等キー `raid:entry:<runId>:<uuid>` をプレイヤー・管理者へ記録／または将来の Core 側取引照会ベースでのみ補償）。

#### [R2-P1-1] ボス封印書満杯保護（`deliverBossTomeOverflowSafely`）が `raid_loot` タグ未剥離のままメール送付するため `/fugu claim` 後に永久開封不能（文鎮化）し、あわせて死亡ロスト規約も回避できる
- **箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:325-328` (`onBossDefeated`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:537-587` (`deliverBossTomeOverflowSafely`)
  - 参照: `fugu-raid/src/main/java/dev/fugu/raid/RaidMailboxFallback.java:108-134`, `fugu-raid/src/main/java/dev/fugu/raid/RaidTomeListener.java:64-67`
- **詳細**:
  1. `onBossDefeated`（L325）が生成する `tome` は `fugu_raid:raid_loot=1` / `fugu_raid:raid_run_id=<runId>` を持つレイド内戦利品である。
  2. `deliverBossTomeOverflowSafely`（L545-560）は `RaidLootTag.clearToVanilla(copy)` を呼ばずに生 `serializeAsBytes()` し、`RaidMailboxFallback.deliverByKey(UUID, String, String, int)`（タグ除去を行わない raw Base64 オーバーロード）を直接呼び出している。
  3. その結果、プレイヤーが通常ワールドへ帰還後に `/fugu claim` で受け取ったボス封印書には **`fugu_raid:raid_loot` タグが残存したまま**となり、右クリック時に `RaidTomeListener.java:64` が `RaidLootTag.isRaidLoot(liveSlot)` で弾くため**二度と開封できない文鎮アイテム**になる。
  4. またレイド進行中に即時 `/fugu claim` または `pendingRecoveries`（死亡帰還時にも復元される）へ退避するため、意図的にインベントリを満杯にしてボスを倒せば**直後にレイド内で死亡してもボス封印書を持ち帰れる（死亡ロスト規約バイパス）**。
- **修正要否**: **必須（P1）**
- **推奨修正方針**:
  - ボス封印書の満杯分は、レイド進行中に即時メール送付・永続退避せず、**ラン単位の保留マップ（`pendingBossTomesByPlayer` 等）に一時保持して「脱出成功時のみ」`RaidLootTag.clearToVanilla` 済みアイテムを付与または `mailboxFallback.deliverByKey(uuid, key, untaggedClone)` で送付し、死亡・時間切れ・ラン終了時に破棄する**（あるいはレイド内安全ドロップ＋所有者拾得保護とする）。いずれの経路でも `/fugu claim` 送付時は必ず `RaidLootTag.clearToVanilla` を経由させること。

#### [R2-P2-1] `RaidArtifactExchangeService` が `STALE_CONTROL_EPOCH` を `OUTCOME_UNKNOWN` 扱いしており、コミット前拒否時にも鑑定品が即時返却されない
- **箇所**: `fugu-raid/src/main/java/dev/fugu/raid/RaidArtifactExchangeService.java:384-388`
- **詳細**: `STALE_CONTROL_EPOCH` は `CurrencyCore.java:282` の事前フェンス拒否でありコイン未付与が確定しているため、`EXPLICIT_REJECTED` に分類して `restoreOrMail` で鑑定品を自動返却する方がプレイヤーの不要な手動対応待ちを防げる（増殖リスクは無い）。
- **修正要否**: 任意（推奨）

#### [R2-P2-2] `RaidLobbyGui` の一括換金ボタンが `summary.overflow()` 時に「所持していません」表示になる
- **箇所**: `fugu-raid/src/main/java/dev/fugu/raid/RaidLobbyGui.java:258-272`
- **詳細**: `AppraisalSummary.overflow() == true` のとき `totalCoins()` が `0L` のため、`hasItems` が `false` と評価され「脱出済みの鑑定お宝を所持していません」と表示される（クリック時の `exchangeAllExtracted` 自体は上限超過エラーで安全拒否される）。`summary.overflow()` 分岐で「換金額上限超過（分割換金してください）」等を表示すると整合する。
- **修正要否**: 任意

---

## 6. Wave 4A Round 3 最終確認監査結果（2026-12-05 追記）

- **最終判定**: **PASS（承認可）**
- **残存件数**: **P0: 0 件 / P1: 0 件 / P2: 0 件**（新規回帰 0 件）
- **テスト実行検証**: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`, `.\gradlew.bat :fugu-raid:test --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL（44 スイート / 371 テスト / 失敗 0 / エラー 0 / スキップ 0）**
- **制約確認**: ソースコード編集 0 件 / `docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 未改変確認済み

### 6.1 R2 全 4 件の修正・回帰テスト検証結果

| R2 ID | 内容 | R3 検証箇所 (`file:line`) | 回帰テスト | 状態 |
| :--- | :--- | :--- | :--- | :--- |
| **R2-P0-1** | `STALE_CONTROL_EPOCH` → `EXPLICIT_REJECTED`、`OUTCOME_UNKNOWN` 非返金＆先行 `COMMITTED` メンバーのみ返金＋`AUDIT CRITICAL` 取引 ID 通知 | `RaidEntryBillingService.java:235-248,299-338,634-658` | `RaidEntryBillingTest.java:169-183,366-407` | **RESOLVED** |
| **R2-P1-1** | ボス封印書満杯分を `pendingBossTomesByPlayer` へラン内一時保管、死亡/退出/切断/時間切れ/ラン終了時に完全破棄、抽出成功時のみ `RaidLootTag.clearToVanilla` 後に空き枠→郵便→`RaidRecoveryStore` へ安全交付 | `RaidRunService.java:95,329-336,541-630,923,1192,1292,1782,1875,2749`, `RaidMailboxFallback.java:33-49,128-130` | `RaidBossServiceTest.java:635-792` | **RESOLVED** |
| **R2-P2-1** | `RaidArtifactExchangeService.classifyRewardOutcome` で `STALE_CONTROL_EPOCH` を `EXPLICIT_REJECTED` として即座に鑑定品返却 | `RaidArtifactExchangeService.java:377-396` | `RaidArtifactCatalogTest.java:315-325` | **RESOLVED** |
| **R2-P2-2** | `RaidLobbyGui.buildSellArtifactsButton` で `summary.overflow()` 時に赤字「上限超過・分割換金案内」を表示 | `RaidLobbyGui.java:257-268` | `RaidArtifactCatalogTest.java:326-384` | **RESOLVED** |

### 6.2 最終所見
- Wave 4A R1（P0×3 / P1×3 / P2×3）および R2（P0×1 / P1×1 / P2×2）の全指摘が過不足なく解消され、通貨増殖・課金消失・ボス封印書文鎮化・死亡ロスト回避・鑑定品消失のリスクはいずれもゼロであることをコードとテスト（44 スイート / 371 テスト全緑）で確認しました。**Wave 4A 最終監査 PASS** とします。

---

## 7. 追補監査: 仮想 HP スケーリング（`Attribute.MAX_HEALTH` 1024.0 上限クランプ対策 / 2026-12-06 追記）

- **判定**: **PASS（承認可）**
- **残存件数**: **P0: 0 件 / P1: 0 件 / P2: 0 件**
- **テスト実行検証**: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`, `.\gradlew.bat :fugu-raid:test --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL（44 スイート / 373 テスト / 失敗 0 / エラー 0 / スキップ 0）**
- **制約確認**: ソースコード編集 0 件

### 7.1 精査項目と検証結果

| 対象 | 検証箇所 (`file:line`) | 検証結果 |
| :--- | :--- | :--- |
| **`applyClampedMaxHealth`** | `RaidMobService.java:973-1006` | `Double.isFinite` ＆ `> 0.0` 防御、属性実効上限読取、`setHealth` の 2 段フォールバック（`1024.0` → `min(attrCap, 20.0)`）で 0 除算・NaN・スポーン例外なし |
| **高 HP エリート仮想スケール＆二重スケール防止** | `RaidMobService.java:89-91,514-521,1008-1038` | `effectiveHp > physicalMaxHp && physicalMaxHp > 0.0` 時のみ `MOB_HP_SCALE_KEY` を設定。`onEntityDamage`（`HIGH`）で `RAID_BOSS_TAG` を明示スキップしボスとの二重スケールを完全遮断。`0 < scale < 1` 検証＋致死補償（`remPhys + 1.0`）あり |
| **ボス仮想 HP 管理＆フェーズ判定** | `RaidBossService.java:106-108,230-234,263-273,320,410-440,533,551,715,1032-1034,1191-1204` | `activeBossVirtualMaxHp` / `activeBossPhysicalMaxHp` / `hpScale` を生成後実測値で確定し `clearState` で初期化。`physicalToVirtualHp` は NaN/負値/0 除算防御済みで `[0, vMax]` へ安全クランプ。`activeBossHp()` / `activeBossMaxHp()`・`tickBossStep`（66%/33%/50% フェーズ）とも仮想 HP 基準で整合。ボス自己回復なし |
| **ボス被ダメ計算＆寄与度台帳** | `RaidBossService.java:470-502,831-882,1206-1226` | `onEntityDamage`（`HIGH`）で軽減/強化倍率（0.5x/1.35x/1.4x）→ `hpScale` 適用 → 致死補償を正しく実行。`onEntityDamageByEntityMonitor`（`MONITOR`）で `rawPhysicalFinal / scale` を残仮想 HP（`remPhys / scale`）へキャップして寄与度記録し、1% 閾値（`bossMaxHp * 0.01`）と単位一致 |
| **新規回帰テスト 2 件** | `RaidMobServiceTest.java:1648-1715`, `RaidBossServiceTest.java:795-974` | T3 4人エリート 1024 クランプ＆`RAID_BOSS_TAG` 二重スケール防止、T1 2人ウォーデン（3100→1024・1% 閾値・致死補償）および T3 4人タイタン（21200→1024・50% Phase 2・1.4x 過熱倍率）を網羅検証 |

- **任意メモ（非ブロッカー）**: `RaidMobService.java:1026-1037` および `RaidBossService.java:839-851` で `baseDamage <= 0.0 || !Double.isFinite(baseDamage)` の早期 return を入れておくと、0 ダメージ弾体（雪玉等）や異常値入力時の致死補償分岐も完全に無処理化できる（実運用上の実害なしのため P0〜P2 該当なし）。

---

## 8. 追補監査: Visual QA ポリッシュ差分監査（2026-12-06 追記）

- **判定**: **PASS（承認可）**
- **検出件数**: **P0: 0 件 / P1: 0 件 / P2: 0 件**（新規回帰 0 件）
- **テスト結果**: 親セッションにて全スイート実行済み（**144 スイート / 809 テスト全緑**）につき、本追補監査は対象 6 ファイルの静的コード精査に専念
- **制約確認**: ソースコード編集 0 件（本監査レポート追記のみ）

### 8.1 監査対象 6 ファイルの精査結果

| 対象ファイル | 検証箇所 (`file:line`) | 検証内容・結果 |
| :--- | :--- | :--- |
| **`RaidRunService.java`** | `L3222-3257` (`showOrUpdateBossBar`), `L1548,1585` | `player.getListeningPluginChannels()` を `channels != null && channels.contains(RaidHudWireCodec.CHANNEL)` で null 安全に判定。Companion 購読者には `removeBossBar(uuid)` で既存バニラ BossBar を即解除し上部ヘッダー重なりを解消、未購読バニラプレイヤーには従来通り BossBar を生成・10 tick 更新維持。`Bukkit.createBossBar(...) == null` 時も `computeIfAbsent` が `null` 返却→早期 return するためモック/実サーバー双方で NPE 安全。途中接続・遅延チャネル登録時も初回はバニラ BossBar 表示→登録後の次回 tick（最大 0.5 秒）で自動除去され、タイマー表示喪失なし |
| **`RaidHudBridge.java`** | `L218-221,284-293,301-312,481-492` | `bossFloor = Math.max(0, floorCount - 1)` により最上階限定で `bossActive` をゲート。1F のみ（レガシー `floorCount=1`）は `bossFloor=0` かつボス未生成のため `false`、2F（T1）は 1F で `false` / 2F のみ `true`、3F（T2/T3）は 1F・2F で `false` / 3F のみ `true`（`RaidLayoutGenerator` の最上階 `BOSS_ARENA` 配置と完全一致）。下階への降下時およびボス討伐後（`RaidBossService.java:389-391,905-907` で `bossActive=false, bossDefeated=true`）も即座に `bossActive=false`・全ボス項目（名前/HP/MaxHP/Phase）0・空へクリアされ、下階での脅威度 +10 誤加算も抑止 |
| **`RaidLiftService.java`** | `L487-525` (`sendChargingFeedback`), `L393-396,471-478,556-563` | `player.getListeningPluginChannels()` を null 安全に検査し、Companion 購読者のみ詠唱中の重複 ASCII ActionBar を抑止（進捗は `RaidHudBridge.java:269-279` → `RaidHudOverlay.java:387-417` で 4Hz 表示）。未購読バニラプレイヤーおよびモックプレイヤー（`null` 返却）は従来通り ASCII 進捗バー＋中間階 Shift ヒントを受信し進捗喪失なし。動的チェックのため途中接続・遅延登録にも追従。パーティクルは `player.getWorld() != null` ガード付きで `padKey.y() + 0.25`・`offsetY=0.15`・少数（`END_ROD` 4 / `PORTAL` 6）へ足元化され、クロスヘア視界遮蔽を解消（`withEffects` による 5 バケット間引きも維持） |
| **`RaidRoomTemplate.java`** | `L1571-1678` (`applyBossArenaPillars`), `L503-521,1410-1569` (`assertSafety`) | `BOSS_ARENA` 限定で以下 3 種の光源を追加: (1) 既存四隅柱（`reserved`/`decorOccupied`・`|x-mid|>2 && |z-mid|>2` 検証済）の `ly=2` および `interiorHeight>=7` 時の `ly=6` を `ceilingFallbackLamp` 化（障害物増加なし）、(2) 部屋サイズ 14×14 以上時に天井層 `ly=interiorHeight+1` の内側（`rx0<lx<rx1, rz0<lz<rz1`）へ 13 灯配置（空間 `ly=1..interiorHeight`・ドアスタブ・外壁に非干渉）、(3) 同条件で `ly=0`（床フラット埋め込み）の `{mid±3, mid±3}`（`rx0+1<lx<rx1-1, rz0+1<lz<rz1-1`）へ 4 灯配置（P0 通路・中央 5×5 ボス広場・ドア・スポーン座標 `(mid,1,mid)` を一切塞がない）。3 テーマ全光源（`SEA_LANTERN` / `SHROOMLIGHT`）とも `isSolidSafe == true`・`FORBIDDEN_MATERIALS` 外であり、`assertSafety` および単一パス voxel 規約に完全適合 |
| **`RaidHudOverlay.java`** | `L91-106,220-236,358-385` | 階層表記を `floorIndex = Math.max(0, snap.floorIndex())`, `floorCount = Math.max(1, snap.floorCount())`, `displayFloor = Math.min(floorCount, floorIndex + 1)` により 1 始まりへ統一し、`snap.floorThemeName().replaceFirst("^\\d+F\\s*", "").trim()` で重複階数（旧 `0F/2F 1F 施設区画` → 新 `1F/2F 施設区画`）を解消。`0` / `1` / 負値 / `floorCount` 超過の各入力でも `1F/NF..NF/NF` へ安全クランプされクラッシュ・不正表示なし（`RaidHudProtocolCodec` でも `floorIndex∈[0..3]`, `floorCount∈[1..4]` をデコード時検証済）。パーティ行も同様に 1 始まりクランプ済。ボス名は `McUiPalette.TEXT_PRIMARY`（`0xFF222222` / `PANEL_BG 0xFFC6C6C6` 上でコントラスト比約 9.3:1・WCAG AAA 水準）へ改善し、曖昧な `F1` 表記を `bossPhase >= 2 ? " [激昂]" : ""` へ刷新 |
| **`RaidHudBridgeTest.java`** | `L38-164,167-288`（関連: `RaidLiftServiceTest.java:251-285`, `RaidBossArenaTest.java:140-178`） | 2F 構成での 1F `bossActive=false`（全項目ゼロ化）→ 2F `bossActive=true` 切替、および Companion 購読者 BossBar 非生成・バニラ維持・後追いチャネル購読時の既存 BossBar `removeAll()` 除去を適切に回帰検証。モック後始末（`worldService.shutdown()` / `BukkitServerTestSupport.restore`）も `finally` で確実に実施 |

### 8.2 任意メモ（非ブロッカー）
- **中間階リフト方向ヒント（UX 任意改善）**: 3F レイドの中間階（2F）で Companion 購読者がリフト詠唱中、ASCII ActionBar 抑止により `(Shiftで下降)` ヒントは非表示となり上部バナーは「リフト起動中」＋残秒表示となる（昇降ピッチ音差と到着時 ActionBar は維持）。将来的に `FRH1` v2 等で昇降方向ビットを追加すると、中間階 UX をさらに向上できる（進捗表示の欠落や実害はなく P0〜P2 該当なし）。

### 8.3 追補監査結論
- Visual QA で指摘された上部 BossBar 重なり、1F でのボスバー先行露出、リフト重複 ActionBar・視界遮蔽パーティクル、ボスアリーナ暗所、0 始まり重複階数・ボス名コントラスト・Phase 表記の全項目について、NPE・バニラ互換・境界条件・安全性不変条件・回帰テストに一切の問題がないことを確認しました。**Visual QA ポリッシュ差分監査 PASS（P0: 0 / P1: 0 / P2: 0）** とします。

### 8.4 独立再確認（第 2 監査官・2026-12-06 追記）

- **経緯**: 本追記の着手時点で上記 `## 8.` が既に追記済み（ファイル更新 01:16）だったため、見出しの重複を避け、同セクション配下に独立再確認の結果のみを追加する。既存 8.1〜8.3 の記述は改変していない。
- **判定**: **PASS（承認可）**
- **検出件数**: **P0: 0 件 / P1: 0 件 / P2: 2 件**（いずれもテスト網羅性のみ・非ブロッカー・本番コードの欠陥ではない）
- **制約遵守**: ソースコード編集 0 件 / Gradle 実行 0 件（144 スイート / 809 テスト全緑は親で確認済みの前提）

| 対象 | 検証箇所 (`file:line`) | 結果 |
| :--- | :--- | :--- |
| `RaidRunService.showOrUpdateBossBar` | `RaidRunService.java:3222-3257` | `getListeningPluginChannels()` の null 防御あり。Companion 購読者は `removeBossBar` で既存バーも除去。`createBossBar` が null を返しても `computeIfAbsent` は null を格納せず、後続も `bar == null` で return するため NPE なし。バニラ購読なしプレイヤーは従来どおり生成・更新維持。呼び出し元 `L1548,1585` は 10 tick 周期で、遅延購読にも追従。**問題なし** |
| `RaidHudBridge.buildActiveSnapshot` | `RaidHudBridge.java:218-221,284-293,311` | `bossFloor = floorCount - 1` ゲート。`RaidLayoutGenerator.java:397-445` が BOSS_ARENA を `topFloor = floorCount - 1` にのみ配置するため一致。非最上階では `bossName/Hp/MaxHp/Phase` が全て 0 / 空、脅威 +10 も最上階限定。`isBossActive()`（`RaidBossService.java:389-391`）が `bossActive && !bossDefeated` のため討伐後は自動クリア。`floorAtX` が負値（レイド外座標）の場合は 0 階扱いで安全。layout が null の場合は `floorCount=1` で防御的に動作。**問題なし** |
| `RaidLiftService.sendChargingFeedback` | `RaidLiftService.java:487-525` | channels の null 防御あり。Companion のみ ASCII ActionBar を抑止し（HUD は `RaidHudBridge.java:269-279` の `EXTRACT_LIFT_CHARGING` で表示）、バニラは進捗バー・残秒・Shift ヒントを維持。パーティクルは `player.getWorld() != null` ガード付きで `withEffects`（5 バケット境界）のみ発生し負荷は軽微。**問題なし** |
| `RaidRoomTemplate.applyBossArenaPillars` | `RaidRoomTemplate.java:1571-1678`, `markReservedGeometry:543-581`, `RaidBossService.spawnPillars:677-716` | 柱は `reserved/decorOccupied` と `|px-mid|<=2 \|\| |pz-mid|<=2` を除外しており、ドア・通路スタブ（`mid±2`）に干渉しない。天井灯は `interiorHeight+1`（天井層）、床灯は `ly=0` へフラッシュ埋め込みで歩行・スポーン空間を塞がない。灯具は全て `SEA_LANTERN`/`SHROOMLIGHT` 等のフルブロックで非ハンギング。ボス封印柱 Blaze は `center±(3,0)` に出現し、床灯 `(mid±3, mid±3)` とは重ならない。**問題なし** |
| `RaidHudOverlay` | `RaidHudOverlay.java:91-97,220-236,358-361` | 階層は `min(floorCount, floorIndex+1)` による 1 始まり。テーマ名の先頭 `^\d+F\s*` を除去して重複を解消。パーティ階層も `max(1, min(floorCount, floor+1))`。ボス名は `TEXT_PRIMARY(0xFF222222)` on `PANEL_BG(0xFFC6C6C6)`で十分なコントラスト。Phase は最大 2（`RaidBossService.java:235,645`）のため `bossPhase >= 2` の `[激昂]` 表示で全フェーズを網羅。**問題なし** |

#### 8.4.1 P2（非ブロッカー・テスト網羅性）
- **[V-P2-1] `RaidHudBridgeTest` が 2 階層レイアウトのみ**: `RaidLayoutGenerator.generate(3, 4, 2, ...)` による 1F / 2F の境界のみ検証している。依頼項目の「3F の中間階（2F）で `bossActive=false`」と「討伐後（`bossDefeated=true`）のクリア」は本番コード上は正しいが、回帰テストでは固定されていない。`floorCount=3` 版のアサーションと `bossDefeated=true` で `bossActive=false` / 各ボス項目 0 になる確認の追加を推奨。
- **[V-P2-2] リフト詠唱のバニラ向け進捗維持が直接テスト化されていない**: `RaidLiftServiceTest.java:251-285` は Companion 向け ActionBar 抑止のみ（初回右クリック経路）。`tickCharges` → `sendChargingFeedback` 経路で、チャンネル未購読プレイヤーに ActionBar が届き、`getListeningPluginChannels` が null のモックでも NPE にならないことの検証追加を推奨。

#### 8.4.2 総括
- 6 ファイルの該当箇所を静的に再精査した結果、NPE 防御・バニラ互換・最上階限定ゲーティング・ボスアリーナ導線・Companion HUD 表記のいずれにも P0 / P1 該当の欠陥は確認されなかった。**独立再確認 PASS（P0: 0 / P1: 0 / P2: 2・テスト網羅性のみ）**。

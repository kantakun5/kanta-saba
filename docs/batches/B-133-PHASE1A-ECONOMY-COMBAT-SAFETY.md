# B-133: Phase 1A — 経済・戦闘の崩壊止め＆プラグイン衝突解消＋DeathKeep/ペット強化

- 作成日: 2026-12-01
- **状態**: `CLOSED`（2026-12-01 自動検証 2 連続 PASS・Kimi パトロール GO・検証 `26.2` 反映済み／実クライアント目視確認未実施）
- 対象モジュール（全 10 モジュール・4 レーン非重複）:
  - Lane 1（DeepSeek）: `fugu-gacha`, `fugu-server-shop`, `fugu-minion-bridge`, `fugu-villager-bridge`, `fugu-core-plugin`
  - Lane 2（DeepSeek）: `fugu-enchant-bridge`
  - Lane 3（DeepSeek）: `fugu-combat`, `fugu-rpg`, `fugu-mob-bridge`
  - Lane 4（Gemini 4 Hydrogen）: `fugu-player-ux`
- 根拠監査: `docs/audits/2026-12-01-CONTENT-PLAYABILITY-AUDIT.md` / `docs/audits/2026-12-01-CONTENT-PLAYABILITY-PATROL.md`

---

## 1. ゴール / 非ゴール

### ゴール
1. **経済裁定・不正支給の遮断**:
   - ガチャ産アイテムへ `fugu:gacha_prize = 1`（PDC BYTE）を付与し、サーバーショップ GUI/コマンド・ミニオン自動売却・村人売却のすべての自動/NPC 買取経路で拒否する（レガシーガチャ景品も併せて拒否）。
   - コインガチャ（`/gacha pull` / `buyCommonTicket`）および実績報酬（達成時・join backfill 双方）を `SURVIVAL` / `ADVENTURE` 限定とする。
2. **高 Lv エンチャント（`fugu-enchant-bridge`）のカーブ＆解除仕様の適正化**:
   - Protection 系（`protection` / `fire_protection` / `blast_protection` / `projectile_protection` / `feather_falling`）で無敵（ダメージ 0＝100% 軽減）になるレベルキャップを **Lv2048** へ変更（Lv40 無敵を解消）。
   - Thorns 反射の即死発動も **Lv2048 到達時のみ** へ変更（Lv2048 未満は中レベルで即死しない穏やかな反射）。
   - 束縛の呪い（`BINDING_CURSE`）の解除必要死亡回数をレベルの **1/4 回**（`max(1, soft / 4)`、Lv2048 → 512 回）へ変更。
   - 食べ物/ポーションの消費エンチャントを **死亡時解除＋牛乳バケツ飲用時にも解除** へ変更。
   - `VanishingCurseListener.onDeath` を `EventPriority.HIGH` へ変更し、`DeathKeepListener` との実行順を確定。
3. **DeathKeep 実価値査定＆強化システム＋ペット強化＆アイテム拾得システム（`fugu-player-ux`）**:
   - DeathKeep 査定へエンチャント（真 Lv `fugu:enchant_true_*` / 旧キー / バニラ）および FuguCrafting 付加レアリティ（`fugucrafting:affix_rarity`）を反映し、Oracle 未収載の既定最低価値を適正化（既定 100 コイン、設定可）。
   - DeathKeep の永続アップグレード（割引強化・保管期限延長・高額アイテム無料キープ枠、各 Lv0〜10、`/deathkeep upgrade` および DeathKeep GUI スロット 50、無料枠で合計 0 コイン時も安全回収可）を実装。
   - ペット個体 PDC 永続の 6 種強化（攻撃力・最大 HP・防御軽減・移動速度・自動回復・アイテム拾得＆範囲拡大＋ON/OFF トグル）を実装し、`PetGearGui`（スロット 6: 強化 / スロット 7: 拾得 ON/OFF）および `/pet upgrade` から操作可能にする。
4. **プラグイン間衝突＆戦闘バグの一掃**:
   - `fugu-combat`: 未実装 6 ステータス（`SOUL_DAMAGE`, `ELEMENT_DAMAGE`, `HEALING`, `CC_RESIST`, `SKILL_RANGE`, `CAST_SPEED`）を `StatRoll` 抽選対象から除外、`CombatDamageListener` を `EventPriority.HIGH` へ変更、`CombatHud` の ActionBar 送信をレイド/ハント参加中は抑制。
   - `fugu-rpg`: `HuntBossKit.personalSurvive` の無条件 `return true` 修正、`enchanterCover` への実効果（周囲味方への短時間ダメージ軽減）実装、`HuntGui` のボス別動的説明化、`JobSkillType` の誤字修正、`HuntGuardListener` のアリーナ内外部イカれモブ乱入防止。
   - `fugu-mob-bridge`: `HealthNametag` が `fugu_raid_mob` / `fugu_raid_elite` / `fugu_hunt_boss` の固有名前・`customNameVisible` を上書き破壊しないよう保護、`CrazyPackSpawner` から `fugu_raid` ワールドおよびハントアリーナ／参加者を除外。

### 非ゴール
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` への配備（B-092、ユーザー明示 OK 待ち）。
- Phase 1B（インストーラ 1.0.6・サイト改訂・Discord 連携 fail-closed・3 系統パック統合・Jukebox/Slot HUD 衝突・郵便 UI 改修）および Phase 2 項目。
- コインガチャへの日次回数制限、実績報酬コイン額の減額（ユーザー判断により現行維持）。

---

## 2. ロックした判断（2026-12-01 ユーザー回答確定）

1. **ガチャ→買取裁定**: ガチャ産アイテムの買取のみ禁止（コインガチャの回数制限は入れない）。タグ `fugu:gacha_prize`（BYTE=1）を正本とし、レガシー景品（`ガチャ ` 接頭辞＋`（相性不問）` Lore）も拒否。
2. **実績報酬**: コイン額・`achievement-cover-all` は現行維持。`SURVIVAL` / `ADVENTURE` のみ支給（`CREATIVE` / `SPECTATOR` 除外）。
3. **EnchantBridge**:
   - Protection 系無敵レベルキャップ = **2048**（`effectiveLevel / cap` の割合軽減、Lv2048 到達時は確定 100% 軽減＝ダメージ 0）。
   - Thorns 即死発動 = **Lv2048 到達時のみ**（Lv2048 未満は最大 80% 以下の緩やかな反射、Lv2048 到達時に確殺反射）。
   - 束縛の呪い解除死亡回数 = **`max(1, soft / 4)`**（レベルの 1/4、Lv2048 → 512 回）。
   - 食べ物/ポーションエンチャント = **死亡時解除＋牛乳（`MILK_BUCKET`）飲用でも解除**。
4. **DeathKeep & ペット**:
   - DeathKeep 査定にエンチャント/付加価値を反映しつつ、コインで **割引・保管期限延長・高額アイテム無料キープ枠** を強化しまくれる設計。
   - ペットは **攻撃力・最大 HP・防御軽減・移動速度・自動回復・アイテム拾得（範囲拡大＆ON/OFF 切替）** をコインで強化しまくれる設計。全数値は `config.yml` で調整可能とする。
5. **Combat 死にステ 6 種**: `StatRoll` の抽選対象から除外（`StatKey` enum は既存データ互換のため保持）。

---

## 3. 詳細設計・レーン分担

### Lane 1（DeepSeek V4.1 Flash 1017）: 経済裁定遮断＆サバイバル限定
- `fugu-gacha`:
  - `GachaPrizePool`: `public static final NamespacedKey GACHA_PRIZE_KEY = NamespacedKey.fromString("fugu:gacha_prize");` を定義し、`buildPrize` で `PersistentDataType.BYTE, (byte) 1` を設定。
  - `GachaPullService`: `pullCommon` および `buyCommonTicket` の先頭で `player.getGameMode() != GameMode.SURVIVAL && player.getGameMode() != GameMode.ADVENTURE` なら日本語メッセージで拒否。
- `fugu-server-shop`:
  - `ShopGachaRules`（新設または `ShopEnchantments` に追加）: `isGachaPrize(ItemStack)` — `fugu:gacha_prize == 1` またはレガシー判定（displayName が `ガチャ ` 開始かつ lore に `（相性不問）` を含む）。
  - `ShopPurchaseService.trySellPlayerSlot`（GUI 買取・`sellEmptyBag` 判定前）および `sellByCommand` で `isGachaPrize` を拒否（「ガチャ景品はサーバーショップで買い取れません」）。
- `fugu-minion-bridge`:
  - `MinionStackRules.skip`: `fugu:gacha_prize`（BYTE=1）およびレガシーガチャ景品を `true`（スキップ）にする。
- `fugu-villager-bridge`:
  - `TraderSellService.isPlain`: `fugu:gacha_prize`（BYTE=1）が付いているアイテムを明示的に `false` で拒否。
- `fugu-core-plugin`:
  - `AchievementRewardListener` / `AchievementRewardService`: `isEligibleGameMode(GameMode)`（`SURVIVAL` / `ADVENTURE` のみ `true`）を導入し、`onJoin`（`syncCompletedRewards`）と `onAdvancementDone` の両方で `CREATIVE` / `SPECTATOR` をスキップ。

### Lane 2（DeepSeek V4.1 Flash 1017）: `fugu-enchant-bridge` 4 点改修＋Vanishing 優先度
- `EnchantBridgeConfig` & `config.yml`:
  - Protection 系: `protection-invincible-level`（既定 `2048`）と `protectionReductionRatio(int totalSoft, int cap)`（`0.0`〜`1.0`、`totalSoft >= cap` で `1.0`＝完全無敵、`totalSoft < cap` で `totalSoft / (double) cap`）を追加。
  - Thorns: `thorns-reflect-percent-below-max`（既定 `80.0`）、`thorns-instant-kill-at-cap`（既定 `true`）、`thornsIsInstantKill(int soft, int softCap)`（`soft >= cap && cap > 0`）を追加。`thornsReflectPercent` は `soft < cap` のとき `belowMax * (soft / (double) cap)`、`soft >= cap` のとき `thornsReflectPercentAtMax`（＋即死フラグ時は致死ダメージ計算）。
- `ArmorEnchantListener`:
  - `onDamage`: 装着防具 4 部位＋メイン/オフハンド＋消費エンチャントの適用対象 Protection 系真レベル合計 `totalSoft`（キャップ `invincibleLevel`＝2048）を算出し、`ratio >= 1.0` で `event.setDamage(0.0)`、`0 < ratio < 1.0` で `event.setDamage(event.getDamage() * (1.0 - ratio))` を適用（既存の fire burn / blast knockback 軽減は維持）。
  - `onThorns`: `config.thornsIsInstantKill(soft, softCap)` が `true`（Lv2048 到達時）なら `Math.max(attacker.getHealth() + attacker.getAbsorptionAmount() + 1000.0, reflect)` で即死反射、`false` なら `belowMax` ベースの通常反射ダメージ（相手を一撃確殺しない穏やかな反射）。
- `BindingDeaths`: `deathsRequired(int softLevel)` を `Math.max(1, softLevel / 4)` へ変更。コメント・`EnchantStatLore`・既存テストも整合。
- `ConsumedEnchantStore` & `ConsumedEnchantListener`: `clear(Player)` が実際にクリアしたエンチャント数（`int`）または `boolean` を返すメソッド（例 `clearReturningCount(Player)`、既存 `clear(Player)` は互換維持）を追加。`onConsume` で `item.getType() == Material.MILK_BUCKET` のとき解除実行＋件数 > 0 なら日本語メッセージ通知（牛乳自体に付いたエンチャントは付与せず解除優先）。
- `VanishingCurseListener`: `@EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)` へ変更。

### Lane 3（DeepSeek V4.1 Flash 1017）: Combat / RPG / MobBridge 衝突＆バグ修正
- `fugu-combat`:
  - `StatRoll`: 抽選プール `ROLLABLE_KEYS` を実戦稼働 12 種のみに限定（`SOUL_DAMAGE`, `ELEMENT_DAMAGE`, `HEALING`, `CC_RESIST`, `SKILL_RANGE`, `CAST_SPEED` を除外）。既存 `StatKey` と `rollFrom` の後方互換は維持。
  - `CombatDamageListener`: `@EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)` へ変更。
  - `CombatHud`: `shouldSuppressActionBar(Player)` を追加し、`fugu_raid` ワールド滞在／`FuguRaid` アクティブ参加中／`FuguRpg` アクティブハント参加中（リフレクションによるソフト連携、例外時は安全に非抑制）の間は ActionBar 送信をスキップ。
- `fugu-rpg`:
  - `HuntBossKit`: `personalSurvive` の戻り値を `return ok;` へ修正。`enchanterCover` で `ok == true` のとき術者および半径 8m 以内のハント参加味方へ `PotionEffectType.RESISTANCE`（Lv2・4 秒＝80tick）を付与。
  - `HuntGui`: ハードコードの `NIKILLUM` 技説明を `hunt.currentKit()` 別の動的説明（`NIKILLUM` / `CHOGATH`）へ変更。
  - `JobSkillType.java:88`: `"地割れ／回転の打ち上げを ind。足場は出さない"` → `"地割れ／回転の打ち上げを防ぐ。足場は出さない"`。
  - `HuntGuardListener.onSpawn`: アリーナ内で `event.getEntity().getScoreboardTags().contains("fugu_crazy_mob")` の場合は `SpawnReason.CUSTOM` でもキャンセル。
- `fugu-mob-bridge`:
  - `HealthNametag`: `isExternalManagedBoss(LivingEntity)`（`fugu_raid_mob`, `fugu_raid_elite`, `fugu_hunt_boss` タグ保持）を追加。該当モブに対して `refreshEntityName` は `mob.customName(...)` / `setCustomNameVisible(false)` を一切上書きしない。`labelFor`（頭上 `TextDisplay` 用）では既存 `mob.customName()` があればそれを接頭辞として `❤ HP` を併記する。
  - `CrazyPackSpawner`: ワールド名 `"fugu_raid"` 内のプレイヤー、および `FuguRpg` アクティブハント参加中／アリーナ範囲内のプレイヤーを群れスポーン対象から除外。

### Lane 4（Gemini 4 Hydrogen）: `fugu-player-ux` DeathKeep 実価値査定＆強化＋ペット強化＆アイテム拾得
- **DeathKeep 実価値査定（`DeathKeepPricing`）**:
  - エンチャント査定: `fugu:enchant_true_<key>`（per-enchant キー）＋旧 `fugu:enchant_true_level`/`fugu:enchant_true_key`＋通常 `getEnchantments()`（`EnchantmentStorageMeta` 含む）の最大レベルを合算し、`round(enchantBonusBase * sqrt(level))`（既定 base=45、1 個上限 `deathkeep-enchant-bonus-cap-major: 2000`）を加算。
  - Crafting 付加査定: `fugucrafting:affix_rarity`（`common`/`uncommon`/`rare`/`epic`/`legendary`）に応じて config 定義の付加価値ボーナス（既定 50/150/400/1200/3000 コイン）を加算。
  - `deathkeep-fallback-minor`: 既定を `100` → `10000`（100 コイン）へ引き上げ（config 設定可）。
- **DeathKeep 永続強化システム**:
  - `DeathKeepUpgradeConfig` / `DeathKeepUpgradeStore`（`deathkeep-upgrades.yml`、atomic tmp→`.bak`→move 保存）:
    - `discount`（Lv0〜10）: 買い戻し料率を `5% × Lv` 割引（既定 80% → 最低 30%、下限 config 可）。
    - `ttl`（Lv0〜10）: 保管期限を `+24h × Lv` 延長（既定 48h → 最大 288h）。`DeathKeepListener` のエスクロー作成時に反映。
    - `free_slots`（Lv0〜10）: 選択アイテムのうち**最も高額な上位 `Lv` 枠を無料（0 コイン）**にする。
  - `DeathKeepService.beginPay`: 強化の無料枠によって選択合計が `0` コインになった場合でも決済スキップで安全にアイテム回収（`OPEN → PAID → CLOSED` 整合維持、クラッシュ安全）できるよう対応！
  - `DeathKeepUpgradeGui` / `DeathKeepUpgradeListener` / `DeathKeepCommand`: `/deathkeep upgrade` および `DeathKeepGui` スロット 50（「デスキープ強化」ボタン）から GUI を開き、コイン消費（`EconomyClient.chargeWithOutcomeAsync`、in-flight 二重課金防止）で強化可能。
- **ペット強化＆アイテム拾得システム**:
  - `PetUpgradeConfig` / `PetUpgradeType` / `PetUpgradeStore`（ペット個体 PDC `fugu_player_ux:pet_upg_*` 永続、拾得トグル `fugu_player_ux:pet_pickup_enabled` 既定 true）:
    - `ATTACK`（Lv0〜15）: ペット攻撃力 `+1.5 / Lv`（最大 +22.5、`PetGearListener` の与ダメ加算へ合算）。武器エンチャント計算にも `pet-gear.weapon-enchant-level-cap`（既定 20、0 で無制限）を導入。
    - `HEALTH`（Lv0〜15）: `Attribute.MAX_HEALTH` へ `AttributeModifier`（固有 `NamespacedKey`）で `+6.0 / Lv` 加算（最大 +90 HP）＋強化時に即時全回復。
    - `DEFENSE`（Lv0〜10）: 被ダメージ `-4% / Lv` 軽減（最大 -40%、防具計算後に適用）。
    - `SPEED`（Lv0〜10）: `Attribute.MOVEMENT_SPEED` へ `ADD_SCALAR` `+0.05 / Lv`（最大 +50%）。
    - `REGEN`（Lv0〜10）: 40tick ごとに `+0.5 × Lv` HP 自動回復（最大 HP 上限）。
    - `PICKUP`（Lv0〜10）: Lv1 で自動アイテム拾得解放（半径 3.0m、以降 `+1.5m / Lv`、最大 16.5m）。
  - `PetPickupService`（10tick ごとの安全回収タスク）:
    - ロード済みワールドの拾得 Lv1 以上かつ拾得 ON のペット周辺ドロップ `Item` を走査。
    - オーナーがオンライン・同一ワールド・48m 以内・生存（SURVIVAL/ADVENTURE）かつ非レイドワールド（`!"fugu_raid".equals(world.getName())`）のみ動作。
    - 安全除外: `item.isDead()` / `pickupDelay > 0` / `ESCROW_DROP_TOKEN_KEY` 付き / 他人オーナー指定ドロップ（`item.getOwner() != null && !ownerId.equals(item.getOwner())`） / レイド戦利品タグ付き / オーナーのインベントリに収まらないアイテム（一部でも溢れる場合は収まる分だけ移すか全スキップで**絶対にアイテムを消滅させない**）。
    - 回収時に小さな拾得音＋パーティクル演出。
  - `PetUpgradeGui` / `PetUpgradeListener` / `PetGearGui` / `PetCommand`:
    - `PetGearMenu` に `UPGRADE = 6`（ペット強化ボタン）、`PICKUP_TOGGLE = 7`（アイテム拾得 ON/OFF トグル）を追加。
    - `/pet upgrade` で周囲 12m 以内の最寄り自ペットの強化 GUI を直接開けるようにし、`/pet` ヘルプも充実。
    - 強化決済は `EconomyClient.chargeWithOutcomeAsync`＋in-flight 排他で二重課金・失敗時ロストを防止。

---

## 4. 手順

1. 本計画書を作成し、`docs/STATUS.md` に着手状況を記録する。
2. 4 レーン並列実装（Lane 1〜3: DeepSeek V4.1 Flash 1017、Lane 4: Gemini 4 Hydrogen）。各レーンはコード＋単体テストを実装（並列 Gradle 競合回避のためビルドは統合後に指揮官が実行）。
3. 全 10 対象モジュールの公式 Gradle テスト＆ビルドを一括実行し、ログを `docs/audits/b133-gradle-test.log` へ保存。失敗があれば担当レーンへ差戻し修正。
4. **Kimi K3.1 Pro（1 セッション単独）** による独立パトロールを実行し、全差分・単体テスト・仕様整合・バグ/抜け道を精査、結果を `docs/audits/B-133-PATROL.md` に記録。指摘が出たら全件解消して再テスト＋再パトロール GO を取得。
5. 検証サーバー `C:\Users\12100f\Desktop\26.2` へビルド成果物をステージングし、ライブ検証（ボット＋スクリーンショット証拠を `docs/audits/b133-shots/` へ保存、既存シナリオ回帰＋B-133 検証シナリオ 2 連続 PASS）を実施し、`docs/audits/B-133-VERIFICATION.md` へ記録。
6. 計画書を `CLOSED` に更新し、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を最新化。

---

## 5. 完了条件

- [x] 全 4 レーンの実装・単体テストが揃い、対象 10 モジュールの Gradle `test` / `jar` が **失敗 0・エラー 0**（159 スイート / 630 テスト PASS、ログ: [b133-gradle-test.log](../audits/b133-gradle-test.log)）。
- [x] Kimi K3.1 Pro 独立パトロールで **GO（P0=0 / P1=0 / P2=0）**（Round 1〜3、報告書: [B-133-PATROL.md](../audits/B-133-PATROL.md)）。
- [x] 検証サーバー `26.2` への反映（新 canonical `deploymentId=dbe9fa15...`, `controlEpoch=3`, preflight PASS）とライブ実機検証（`b133-phase1a` 6/6 **2 回連続 PASS** + `pet-gear` 9/9 + `server-shop-search` 7/7、スクショ 6 枚 [b133-shots/](../audits/b133-shots/)）を完了（台帳: [B-133-VERIFICATION.md](../audits/B-133-VERIFICATION.md)）。未実施の実クライアント目視項目を明記。
- [x] 本番 `26.2 - コピー`・プレイヤー DB・秘密ファイル未接触（`FuguGachaTickets.zip` はステージング時に再生成されるがコミット対象外）。

---

## 6. 実施結果サマリー（2026-12-01 CLOSED）

- 独立パトロール: [B-133-PATROL.md](../audits/B-133-PATROL.md)（Round 3 最終 **GO: P0=0 / P1=0 / P2=0**）
- 単体テスト: [b133-gradle-test.log](../audits/b133-gradle-test.log)（10 モジュール / 159 スイート / **630 テスト 0 失敗** / `git diff --check` EXIT=0）
- ライブ検証台帳: [B-133-VERIFICATION.md](../audits/B-133-VERIFICATION.md)（`b133-phase1a` 2 連続 PASS + `pet-gear` / `server-shop-search` 回帰 PASS、全回 `fuguOrViaErrorCount=0`）
- スクリーンショット証拠: `docs/audits/b133-shots/`（6 枚）

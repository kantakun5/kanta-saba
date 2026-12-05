# コンバット周りクリーンアップ引き継ぎメモ（2026-12-05）

- **作成日**: 2026-12-05
- **調査基準コミット**: `bb7f241`（`B-131`〜`B-136`・`B-140`〜`B-146` 完了時点の実コード）
- **目的**: コンバット改修を進めているセッションへ、実コード上で確認されたバグ・二重スタック・導線ズレ・死蔵コード・直結連携モジュールの不備を引き継ぎ、ついでに一括整理できるようにする。
- **前提**:
  - 12/3 時点の主要指摘（6 職・48 スキル・48 進化・96 モーション・458 ノード 3 ツリー、`ATK01-11` 委譲、`soul.per-elite-kill`、`DropTable.rollUltimate`/`Source.BOSS`、`MARK` 条件付き化、`CombatDamageListener` の `HIGH` 化、罠 T3 `runSkillDamage`、スキル報酬の `pending-rewards.yml` 永続化）は**解消済み**。
  - 本文書は**今も残っている問題**および**B-131〜B-136 導入で新しく生じた懸念点**のみを列挙している。
  - 別レーン `ses-b147-ui-mockups`（`fugu-companion-client` / `fugu-companion-fabric` / `docs`）が並行稼働中のため、本件は**サーバー側モジュール中心（`fugu-combat` / `fugu-mob-bridge` / `fugu-rpg` / `fugu-potions`）**で完結させると衝突ゼロで進められる。

---

## 1. 着手前にユーザーへ確認する仕様（2 点＋任意 1 点）

`AGENTS.md` 規約に従い、実装前に下記 2 点をユーザーへ確認する。

1. **旧 29 ノード（`CombatPassiveTree`）の扱い（#1・#2 関連）**
   - **案 A（おすすめ）**: 旧 29 ノードの戦闘効果を全面廃止し、新 458 ノード（`RuneTreeRegistry`）へ完全一本化する（既存プレイヤーは `CombatTreeService` で SP 移行済みを保証）。
   - **案 B**: 移行前プレイヤー向けに一時残すが、新 458 ノードを 1 つでも装備・解放している間は旧 29 ノード**すべて**を抑止する。
2. **対象スコープ**
   - **案 A（おすすめ）**: `fugu-combat` 本体（#1〜#7）＋ 直結連携モジュール（`fugu-mob-bridge` #8 / `fugu-rpg` #9 / `fugu-potions` #10）をまとめて片付ける。
   - **案 B**: `fugu-combat` 本体（#1〜#7）のみに絞る。
3. **（任意）非 Companion の `CombatHud` ActionBar 表示条件（#5 関連）**
   - **案 A（おすすめ）**: `COMBAT` モード中または交戦中（`modeService.inCombat(player)`）のみ送信する。
   - **案 B**: 案 A に加え、個人トグルコマンドを追加する。

---

## 2. `fugu-combat` 本体（最優先・7 項目）

### #1【P0 / 新規】旧 29 ノード（`CombatPassiveTree`）と新 458 ノード（`RuneTreeRegistry`）の二重スタック＆職チェック漏れ

- **実コード証拠**:
  - `fugu-combat/src/main/java/dev/fugu/combat/PassiveService.java:111-149`
    - `QUICK`（攻速 +10%）・`VANGUARD`（最大 HP +15%）・`AGILITY`（移動速度 +8%）が `suppressLegacyMastery`（`data.hasNonCoreCombatRune()`）に関係なく常時適用され、`RuneModifiers` と二重加算されている（抑止されているのは `reachBaseBonus` / `reachSwordBonus` のみ）。
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatDamageListener.java:155-162, 247-281`
    - `data.hasNonCoreCombatRune()` が抑止するのは `CombatPassiveTree.masteryDamageMultiplier(...)`（旧 `ATK01-11` 相当）のみ。`COMBO`（+15%）・`RANGED`（+10%）・`MARK`（+12%）・`KS_APEX`（+15% / +20%）は新ツリーと二重加算される。
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:1158-1170, 1244-1257`
    - `MARK`（+12%）・`BERSERK`（属性 +18%）・`KS_APEX`（+15% / +20%）・`CRIT`（+6%）・`PREDATOR`（+10%）・`SNIPER`（クリダメ +25%）が `RuneModifiers` と重複加算される。
  - 上記の多くに `data.job() == CombatJob.HUNTER` 等の職チェックがなく、全 6 職へ旧ハンターパッシブが乗る。
- **修正方針**:
  - 案 A 採用時: 旧 29 ノードの効果参照を `PassiveService` / `CombatDamageListener` / `SkillService` から撤去し、新 458 ノード（`RuneModifiers` / `RuneEffectAggregator`）へ完全一本化。`CombatTreeService.syncAndMigrate` の移行整合を単体テストで担保する。
  - 案 B 採用時: `suppressLegacy` 判定を全 29 ノードへ拡張し、旧ハンター専用パッシブへ職チェックも補完する。
- **検証観点**:
  - 新 458 ノード解放済みプレイヤーで旧パッシブフラグが `players.yml` に残っていても、HP / 攻速 / 移動速度 / 通常ダメ / スキルダメ / クリ率・クリダメが二重加算されないことを JUnit で検証。

### #2【P1 / 新規】非 Companion 環境の `/passives`・`/runes` 導線ズレ

- **実コード証拠**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatCommand.java:581-592`（Companion 未接続時に旧 29 ノードの `gui.openPassives(player)` を開く）。
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatTreeService.java:273`（SP 獲得時に `(/runes)` を案内）。
  - `fugu-rpg/src/main/java/dev/fugu/rpg/RunesCommand.java:49-55`（`/runes` は `/passives` へリダイレクト）。
- **問題**:
  - Paper 単体（非 Mod）環境では新 458 ノードを GUI から確認・操作できず、`/combat rune <unlock|toggle|respec>` コマンド直打ちのみになっている。
- **修正方針**:
  - #1 で旧 29 ノードを廃止するのに合わせ、非 Companion 時の `/passives` / `/runes` を「新 458 ノード対応の簡易チェスト GUI（3 ツリー切替・解放/装備トグル・リスペック）」または「新ルーン状況表示＋操作案内」へ差し替える。
  - チェスト GUI を作る場合は `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` §5（`GRAY_STAINED_GLASS_PANE`・`ITALIC=false`・`UI_BUTTON_CLICK`・1 tick 遷移）に必ず準拠する。

### #3【P1】弓・クロスボウの近接殴りが遠距離判定になる

- **実コード証拠**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatDamageListener.java:170-176`
    ```java
    boolean ranged =
            projectile || hand.getType() == Material.CROSSBOW || hand.getType() == Material.BOW;
    ```
- **問題**:
  - 弓・クロスボウを手に持って近接左クリックで殴った場合でも `ranged = true` になり、遠距離倍率・パッシブが乗る。
- **修正方針**:
  - `boolean ranged = projectile;` とし、発射体ヒット時のみ遠距離扱いとする（近接殴りは `!ranged && !meleeWeapon` の汎用経路に落ちることを確認し、既存の `DamageMath` / リスナーテストに近接殴りケースを追加）。

### #4【P1 / 新規】`LifeRuneListener.onFish` が `EventPriority.MONITOR` でイベント改変

- **実コード証拠**:
  - `fugu-combat/src/main/java/dev/fugu/combat/LifeRuneListener.java:213-227`
    - `@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)` 内で `event.setExpToDrop(...)` を書き換えている。
- **修正方針**:
  - `EventPriority.HIGH` へ変更する（`onItemDamage` L236 と揃える）。

### #5【P1】非 Companion プレイヤーへの ActionBar 常時乗っ取り

- **実コード証拠**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatHud.java:36, 46-56`
    - `CHANNEL_STATE_S2C` 非購読（非 Companion）かつジョブ選択済みの全員へ、**LIFE モード・非戦闘中でも 10 tick（0.5 秒）ごとに `player.sendActionBar(...)`** を送信している。
- **問題**:
  - `fugu-rpg` のハント警告（2.5 秒フラッシュ）、`fugu-potions` の終了通知、`fugu-mob-bridge` のイカれ群れ接近通知など他プラグインの ActionBar が即座に上書きされて読めない。
- **修正方針**:
  - `CombatHud` へ `CombatModeService` を注入し、`modeService.mode(player) == CombatMode.COMBAT || modeService.inCombat(player)` のときのみ送信する（LIFE モードかつ非戦闘中は送らない）。

### #6【P1】`CombatRewards` コイン付与の保留ロスト

- **実コード証拠**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatRewards.java:45-81`
    - Core 非 ACTIVE（L51-54）または `postSourceRewardAsync` の非同期エラー／`FuguErrorCode != OK`（L68-78）時に警告ログとチャット通知を出して終わり、永続化も再送もしないためコイン報酬が消失する。
    - 対照的に、スキルアイテム側は `MailboxRewards.java:228-249` で `pending-rewards.yml` へ原子保存＆ログイン時自動配布を実装済み。
- **修正方針**:
  - `pending-coin-rewards.yml`（原子的 temp→move 保存、または `MailboxRewards` と共通の永続キュー）を追加し、Core 停止・失敗時に `(playerId, coins, idempotencyKey, createdAt)` を保存。
  - サーバー起動後・定期タスク（例: 60 秒）・ログイン時に同一 `idempotencyKey` で再送し、`OK` または冪等重複コード受理でキューから除去する。

### #7【P2】`fugu-combat` 内の死蔵・旧表記・文言ズレ掃除

- **対象一覧（すべて実コード確認済み）**:
  1. **`fugu_elite_leader` 残骸分岐**: 実モブへ付与する処理はリポジトリ全体で 0 件（`TrainingDummyService.java:581` のかかしのみ）。以下の残骸分岐を整理または撤去:
     - `SoulListener.java:90, 104`
     - `CombatParticipationService.java:164, 414, 425`
     - `CombatDamageListener.java:697`
     - `SkillService.java:1464`
  2. **`firstClear` 未使用フラグ**: `CombatPlayer.java:29, 364-369` / `PlayerCombatStore.java:100, 266`（読み書きのみで一度も `true` にされない）。旧 `players.yml` 読込互換を壊さない範囲で整理。
  3. **`plugin.yml` 旧表記＆未使用 `softdepend`**: `fugu-combat/src/main/resources/plugin.yml:6, 8, 27-29`
     - L6: `description: Job-linked MMO combat (Hunter P1 + B-121a/b/c).` → 現行 6 職・Combat Reborn 説明へ更新。
     - L8: `softdepend: [Jobs, FuguEnchantBridge, FuguMobBridge, FuguCommandHub, FuguRpg]` → 未使用の `Jobs` / `FuguEnchantBridge` / `FuguCommandHub` を削除。
     - L28: `/elite` 説明 `"精英アリーナを開く／管理する"` → 実態（イカれエリート情報／報酬案内）へ更新。
  4. **起動ログの旧版表記**: `FuguCombatPlugin.java:267` `"FuguCombat enabled (Combat Reborn P4, ..."` → 現行表記へ更新。
  5. **GUI 文言ズレ**: `CombatGui.java:962` `"マーク敵与ダメ +10%"`（実装は `+12%`）。#1 で旧パッシブ GUI を撤去する場合は併せて削除。

---

## 3. コンバット直結の連携モジュール（ついでに一緒に直す推奨・3 モジュール）

### #8【P1】`fugu-mob-bridge`: `HealthNametag` が `skip-scoreboard-tags` を無視し他ボス名・LevelledMobs 名を破壊

- **実コード証拠**:
  - `fugu-mob-bridge/src/main/java/dev/fugu/mob/HealthNametag.java:20, 24-31, 70-73`
  - `fugu-mob-bridge/src/main/java/dev/fugu/mob/HealthNametagService.java:114, 133`
  - `fugu-mob-bridge/src/main/resources/config.yml:22-26`（`skip-scoreboard-tags`: `mythic_mob`, `MythicMob`, `boss`, `fugu_hunt_boss`）
- **問題**:
  - `fugu_combat_minion` だけハードコード除外されたが、`config.yml` の `skip-scoreboard-tags` が `HealthNametag` / `HealthNametagService` で一切参照されず、毎 4 tick で全 `Enemy` の `customName` を上書き＋`setCustomNameVisible(false)` にしている。
  - 結果として、ハントボス名・LevelledMobs 名・ネームド判定・自身の `name-visible: true` 設定と競合する。
- **修正方針**:
  - `HealthNametagService` へ `config.skipScoreboardTags()` を渡し、対象タグ（および `fugu_combat_minion` / `fugu_combat_dummy` / `fugu_hunt_boss`）を持つモブは `HealthNametag` の上書き・ホログラム対象から除外する。
  - （注）`fugu-mob-bridge` `CrazyMobSpawnListener` と `fugu-combat` `CrazyEliteService` のイカれモブ二重管理の本統合は影響範囲が広いため、本件では `HealthNametag` の止血に留め、統合は別バッチ送りとする。

### #9【P1】`fugu-rpg`: データ消失・YAML キー衝突・コイン保留ロスト・死蔵掃除

- **実コード証拠と修正方針**:
  1. **`LifetimeXpStore` / `CatchUpLedger` の定期保存欠如**（`FuguRpgPlugin.java:189-194`）
     - 現状 `onDisable()` と管理コマンド時しか保存されず、クラッシュ時に稼働中の生涯 XP（＝Combat の生活 XP 同期元でもある）が全消失する。
     - dirty フラグ＋定期保存タスク（例: `400L`〜`1200L` 周期、`FuguCombatPlugin.java:263` の `store::flush` と同様）を追加。
  2. **`JobSkillCooldownStore` の YAML キー衝突バグ**（`JobSkillCooldownStore.java:48-51`）
     - 通常キー `<uuid>.<skill>`（`long`）とハントキー `<uuid>.<skill>.hunt`（セクション配下）が衝突し、片方を書き込むともう片方の CD が消える。
     - 通常キーを `<uuid>.<skill>.normal` へ分離（読込時は旧 `<uuid>.<skill>` が数値ならフォールバック読込して後方互換維持）。
  3. **`HuntRewards` のコイン／バンドル保留ロスト**（`HuntRewards.java:109-184`）
     - Core 非 ACTIVE・非同期失敗時にログと通知のみで永続化・再送なし。
     - #6 と同様に原子的リトライキューを追加し、同一 `idempotencyKey` で再送。
  4. **死蔵・文言崩れ掃除**:
     - ハント硬化の到達不能コード撤去: `HuntBossKit.java:35, 106, 111-117`（`HARDEN_TAG` / `hardened()` / `incomingMultiplier()`）、`HuntService.java:525-528`、`HuntListener.java:37-46`、`JobSkillWeakPointListener.java:37-39`。
     - 旧演出・設定の残骸撤去: `HuntTelegraph.java:19-20, 226`（`SCAR` / `RIPPLE`）、`HuntPhase.java:43-49`（未使用 `stanceSeconds()`）、`HuntCues.java:9, 73-81`・`fugu-rpg/src/main/resources/config.yml:48`（旧 MEG 用 `cue-command`）。
     - `HuntGui.java:59-64`: チョガス選択時でもニッキルムの技説明（のこぎり／回転はさみ／ビーム）がハードコード固定 → `hunt.currentKit()` に応じた説明へ切替。
     - `JobSkillType.java:88`: `"地割れ／回転の打ち上げを ind。足場は出さない"` → `"地割れ／回転の打ち上げを防ぐ。足場は出さない"` 等の正しい日本語へ修正。

### #10【P2】`fugu-potions`: ボス判定基準の統一

- **実コード証拠**:
  - `fugu-potions/src/main/java/dev/fugu/potions/BossSignals.java:11-16`
    - `fugu_hunt_boss` / `boss` タグのみで判定しており、`fugu_combat_crazy_elite` やバニラボス（`org.bukkit.entity.Boss` / `Warden` / `ElderGuardian` 等）が対象外。
- **修正方針**:
  - `fugu-combat` の `isBossLike` 基準に合わせて `fugu_combat_crazy_elite` / `fugu_elite` / `Boss`（Wither, EnderDragon）/ `Warden` / `ElderGuardian` を含めるよう統一し、単体テストを追加する。

---

## 4. 今回あえて外す項目（別バッチ推奨）

コンバットと隣接するが、設計判断や数値調整が独立しているため本件には混ぜない。

- **`fugu-enchant-bridge` × `fugu-crafting`**: Riptide / WindBurst / FrostWalker の暴走上限、Channeling / Sweep / Thorns 再入ガード、BlockArmorEquip 束縛抜け＆スタック消失、InfinityItem スタック潰れ、Lore 全置換×2 tick 後追い復元（上限値のユーザー確認が必要なため別バッチ推奨）。
- **`fugu-mob-bridge` × `fugu-combat` イカれモブ二重管理の本統合**: 今回 #8 の `HealthNametag` 保護だけ先に止血する。
- **`fugu-raid`**: `B-130 P2` 本実装時にエレベーター接続・戦闘・脱出ルールごと対応する。

---

## 5. 受け取り側セッション向けの進め方・完了基準（`AGENTS.md` 準拠）

1. **計画書先行**: 実装前に `docs/batches/B-xxx-COMBAT-CLEANUP.md`（または現行コンバットバッチの計画書へセクション追加）を起票し、§1 の仕様 2 点をユーザー確認する。
2. **並列レーン＆モジュール衝突回避**:
   - `fugu-coord.ps1 status` / `check-main-clean` を確認し、worktree＋レーン登録（`fugu-combat`, `fugu-mob-bridge`, `fugu-rpg`, `fugu-potions`）で進める。
   - 稼働中の `ses-b147-ui-mockups`（`fugu-companion-*`）と衝突しないよう、原則サーバー側モジュールのみ変更する。
3. **品質ゲート（完了条件）**:
   - 触った全モジュール（`:fugu-combat:test`, `:fugu-mob-bridge:test`, `:fugu-rpg:test`, `:fugu-potions:test`）の単体テスト全 PASS。
   - 新規回帰テスト追加（旧パッシブ非重複、弓近接殴り、`LifeRuneListener` 優先度、`CombatHud` LIFE モード抑止、コイン保留キュー、`HealthNametag` skip タグ、`JobSkillCooldownStore` normal/hunt 非衝突、`BossSignals`）。
   - `live-test.ps1 -Target auto` で対象シナリオ 2 回連続 PASS（`slot-2` / `slot-3` 優先）。
   - 独立パトロール（`agy-neon`）PASS（P0/P1 = 0）。
   - 作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を触らず、`merge` リース取得後に `main` へ統合する。

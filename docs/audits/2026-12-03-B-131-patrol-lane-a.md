# B-131 Phase 1 レーンA 独立検証報告書（パトロール）

- 実施日: 2026-12-03
- 担当: パトロール（Gemini 4 Neon）
- 対象設計書: `docs/batches/B-131-COMBAT-REBORN-P1.md`
- 検証対象モジュール: `fugu-combat`, `fugu-command-hub`（クロスレーン照合: `fugu-companion-client`, `fugu-companion-fabric`）
- **総合判定: 要修正（不合格）** — P0: **4件** / P1: **4件** / P2: **7件**

---

## 1. ビルド＆単体テスト実行結果

### 1.1 初回実行（`clean` なし）
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-combat:test :fugu-command-hub:test :fugu-combat:jar :fugu-command-hub:jar --no-daemon --console=plain
```
- **結果: FAILED（環境起因・残骸 `.class` 検出）**
- 原因: 共有ビルド出力先 `C:\Users\12100f\AppData\Local\Temp\fugu-build` に過去ブランチのテスト `.class` ファイルが残留しており、JUnit Jupiter のテスト探索で `DiscoveryIssueException` が発生した。
  - `:fugu-combat:test`: `dev.fugu.combat.CombatWave2cTest`（`NoClassDefFoundError: CombatOpHubPanelProvider$RuntimePort`）、`dev.fugu.combat.CombatWave3SafetyTest`（`NoClassDefFoundError: PendingSkillBox`）
  - `:fugu-command-hub:test`: `dev.fugu.hub.HubPanelServiceTest`（`NoClassDefFoundError: dev/fugu/api/hub/HubPanelProvider`）

### 1.2 クリーン実行（`:fugu-combat:clean :fugu-command-hub:clean` 付与）
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-combat:clean :fugu-command-hub:clean :fugu-combat:test :fugu-command-hub:test :fugu-combat:jar :fugu-command-hub:jar --no-daemon --console=plain
```
- **結果: BUILD SUCCESSFUL（12s）— 全テスト PASS**

| モジュール | テストクラス数 | 総テスト数 | 失敗 | エラー | スキップ | JAR生成 |
|---|---:|---:|---:|---:|---:|---|
| `fugu-combat` | 17 | 49 | 0 | 0 | 0 | PASS |
| `fugu-command-hub` | 7 | 30 | 0 | 0 | 0 | PASS |
| **合計** | **24** | **79** | **0** | **0** | **0** | **PASS** |

> 備考: `compileJava` 時に非推奨 API（`LivingEntity#getMaxHealth` 等）のコンパイラノートが出力される（ビルドは成功）。また共有 Temp ビルド先の残骸混入を避けるため、検証・CI スクリプトでは `clean` または `cleanTest` の併用を推奨（P2-7）。

---

## 2. クロスレーン・プロトコル整合性検査

照合対象:
- Paper 側: `fugu-combat/src/main/java/dev/fugu/combat/core/CombatProtocolCodec.java`
- Companion Client 側: `fugu-companion-client/src/main/java/dev/fugu/companion/client/combat/CombatProtocolCodec.java`, `CombatStateSnapshot.java`
- Companion Fabric 側: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatNetworking.java`, `CombatMenuScreen.java`, `FuguCompanionClient.java`, `MinecraftCombatInputMixin.java`

| 項目 | Paper 側 | Companion 側 | 判定 |
|---|---|---|---|
| S2C チャネル名 | `fugu:combat_state_s2c` | `fugu:combat_state_s2c` | 一致 |
| C2S チャネル名 | `fugu:combat_input_c2s` | `fugu:combat_input_c2s` | 一致 |
| S2C バイナリヘッダ | 4B BE Magic `0x46435331` (`FCS1`) + 2B uint16 ver `1` + 4B int32 len (`<=32768`) + UTF-8 JSON | 同左（`ByteBuffer` 既定 BIG_ENDIAN） | 一致 |
| C2S バイナリヘッダ | 4B BE Magic `0x46434931` (`FCI1`) + 2B uint16 ver `1` + 2B uint16 len (`<=256`) + UTF-8 action | 同左 | 一致 |
| S2C Root JSON（21項目） | `v`, `job`, `jobDisplay`, `weaponIcon`, `mode`, `souls`, `soulCap`, `comboIndex`, `comboRemainMs`, `comboMaxMs`, `proofs`, `passivePoints`, `dodgeCdMs`, `dodgeMaxMs`, `justDodgeMs`, `slots`, `storageCount`, `paperSkillsCount`, `stats`, `dummy`, `notice` | 全 21 キー名・型完全一致 | 一致 |
| `slots[]`（12項目） | `slot`, `id`, `name`, `evolved`, `level`, `rarity`, `element`, `soulCost`, `cdMs`, `cdMaxMs`, `ult`, `ready` | 全 12 キー名・型完全一致 | 一致 |
| `stats`（14項目） | `damagePct`, `skillDamagePct`, `critChancePct`, `critDamagePct`, `cooldownPct`, `maxHealthPct`, `moveSpeedPct`, `damageReductionPct`, `soulDamagePct`, `elementDamagePct`, `skillRange`, `castSpeedPct`, `healingPct`, `ccResistPct` | 全 14 キー名・型完全一致 | 一致 |
| `dummy`（6項目） | `active`, `dps5s`, `total`, `maxHit`, `hits`, `profile` | 全 6 キー名・型完全一致 | 一致 |
| C2S アクション文字列 | `MODE:TOGGLE/COMBAT/LIFE`, `SKILL:0..5`, `DODGE`, `HEAVY`, `MACRO`, `OPEN:HUB/LOADOUT/FORGE/PASSIVES/CLASS`, `MIGRATE_PAPER`, `AUTO_EQUIP`, `GIVE_DUMMY` | Fabric 送信文字列はすべて上記集合の部分集合 | 一致 |

**プロトコル契約自体はレーンA・B間で完全一致**している。ただし、Paper 側受信ハンドラ（`CombatCompanionBridge`）のサーバー権威検証・レート制限に重大な欠落がある（後述 P0-1）。

---

## 3. 観点別監査サマリー

| 観点 | 状態 | 要点 |
|---|---|---|
| `CombatDamageListener` | 概ね良好（軽微指摘あり） | `EventPriority.HIGH` 変更、`hunter_mark` 未マーク敵非発動、`COMBO_WINDOW_MS=1800`、回避無敵＆ジャスト回避、`HEALING`・`CC_RESIST`（再帰防止 `ThreadLocal` あり）を確認。ただし訓練かかしのスニーク切替と `HIGH` 優先度が競合（P2-3）。 |
| `WeaponPowerMath` | 良好 | `fugucrafting:affix_body` の文字列 PDC（`attack=N`）をコンパイル依存なしで安全に読取。null/未装備/非武器安全、ソフトキャップ `[6.0, 28.0]`（閾値 18.0）も正常。 |
| `SkillService` | 要修正あり | `SOUL_DAMAGE`/`ELEMENT_DAMAGE`/`SKILL_RANGE`/`CAST_SPEED`、`BUG-034`（0ダメ/キャンセル時ソウル非加算）、`BUG-035`（ボルトの雨 1000ms ゲート）、基本/進化 Ult 3波＋密着ヒット＋無敵時間リセット、投網密着ヒット、罠固有III `runSkillDamage` 経由、クロスボウ必須撤廃、重撃は実装済み。一方、連射固有IIのマーク上書き劣化（P1-4）、空撃ちルール不統一（P2-1）、遅延タスクのワールド不一致リスク（P2-2）、罠固有III爆発の主対象無敵時間（P2-6）が残存。 |
| `SoulListener` / `CombatParticipationService` / `MailboxRewards` / `CrazyEliteService` | 要修正（P0あり） | エリート4タグ対応・`BUG-033`（`UNLOAD` 非削除）・`BUG-032`（仮想倉庫直送＋`pending-rewards.yml` 原子的保存＆ログイン時配布）・Ult ドロップ開通・25 tick HP 再適用は実装済み。しかし BOSS 訓練かかしが報酬対象＆エリートソウル対象に誤爆する重大エクスプロイトあり（P0-3）。また `SoulListener.onQuit` で `modeService.clear()` 呼び忘れ（P1-3）。 |
| 仮想ストレージ＆後方互換 | 要修正（P0/P1あり） | `PlayerCombatStore` の既存 `players.yml` 後方互換ロード、原子保存、既存コマンド群（`/class`, `/loadout set`, `/fuguskill`, `/skillforge`, `/elite`）および分解後の `passives.apply`・ロードアウト整理は維持されている。しかし UID ピン留めが上位スキル（新規ドロップ・未移行 Legendary 紙）を隠す重大バグ（P0-4）と、同一スキル6枠重複装備によるステータス6倍スタック（P1-1）あり。 |
| 訓練かかし（`TrainingDummyService`） | **要修正（P0/P1あり）** | Vanilla/Paper の `ArmorStand` 破壊仕様（矢・連打・5tick 内 2 ヒット・クリエイティブで HP 無視即破壊）を防げておらず、実戦テストでかかしが壊れる＋他人破壊可＋回収二重付与リスク（P0-2）。さらに BOSS タグで報酬誤爆（P0-3）、未ロードチャンクでの上限バイパス＆Map リーク＆5秒DPSホログラム更新漏れ（P1-2）。 |
| Fortnite モード＆Companion ブリッジ | **要修正（P0あり）** | `CombatCompanionBridge` で `isValidAction` 未検証、C2S `SKILL:*`/`DODGE`/`HEAVY` 時の `COMBAT` モード未強制（モード切替 3 秒 CD 回避可）、C2S レート制限なし、`GIVE_DUMMY` 無制限連打（P0-1）。 |
| `fugu-command-hub` | **合格** | `HubCatalog` スロット 27（`CROSSBOW` / `戦闘` / `/combat` / `FuguCombat` / `fugu.combat.use`）、`plugin.yml` `softdepend` 追加、`HubCatalogTest` 全 5 件含む 30 テスト全 PASS、`HubGui` 描画整合 OK。 |

---

## 4. 指摘一覧（P0 / P1 / P2）

### P0（必須修正：ライブ検証・配備ブロッカー）

#### [P0-1] `CombatCompanionBridge` のサーバー権威検証欠落（`COMBAT` モード未検証・`isValidAction` 未検証・レート制限なし・`GIVE_DUMMY` 無制限）
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatCompanionBridge.java:135-198`
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatModeService.java:85-95, 163, 266`
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:159-161`
  - `fugu-combat/src/main/java/dev/fugu/combat/TrainingDummyService.java:110-120`
- **問題**:
  1. `onPluginMessageReceived`（136〜153行目）が `CombatProtocolCodec.isValidAction(action)` を検証せず、未知の文字列でも 152 行目の `pushImmediate(player, notice)` を実行してしまう。
  2. C2S の `SKILL:0..5`（187〜194行目）・`DODGE`（160行目）・`HEAVY`（161行目）・`MACRO`（162行目）で `modeService.mode(player) == CombatMode.COMBAT` を検証していない。それどころか `SkillService.cast`（160行目）や `CombatModeService.dodge/heavyAttack`（163・266行目）が `modeService.onSkillCast(player)` を呼んで無条件に `CombatMode.COMBAT` へ書き換えるため、**生活モード中の発動抑止も、戦闘中のモード切替 3 秒 CD（`MODE_SWITCH_IN_COMBAT_CD_MS`）も完全に迂回できる**。
  3. C2S メッセージにプレイヤー単位のレート制限がない。特に `GIVE_DUMMY`（182〜185行目）はクールダウンもインベントリ所持数上限もなく足元へ `dropItemNaturally` するため、連打で大量のアイテムエンティティを発生させる DoS が成立する。
- **修正要否**: **必須**
- **修正指示**:
  - `onPluginMessageReceived` で (1) プレイヤー単位のレート制限（例: 50ms 最小間隔または 20 msg/s トークンバケット）、(2) `if (!CombatProtocolCodec.isValidAction(action)) return;` を追加し、不正・超過時は即時 return する。
  - C2S 経由の `SKILL:*` / `DODGE` / `HEAVY` / `MACRO` は `modeService.mode(player) != CombatMode.COMBAT` のとき実行を拒否し、「戦闘モードに切り替えてください」等の短い通知のみ返す（`/fuguskill` コマンドや紙スキル右クリックの後方互換自動切替とは明確に分離する）。
  - `TrainingDummyService.giveDummyItem` にクールダウン（例: 3 秒）およびインベントリ内の既存かかし所持数チェック（例: 2 個以上所持なら付与しない）を追加する。

#### [P0-2] 訓練かかし（`ArmorStand`）が矢・連打・連射スキル・クリエイティブ殴りで実破壊される＆他人破壊可＆回収時アイテム複製リスク
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/TrainingDummyService.java:176-180, 204-230, 232-310`
- **問題**:
  1. Minecraft/Paper の `ArmorStand.hurtServer()` は `MAX_HEALTH=1024` による通常ダメージ減算を行わず、**矢・クロスボウ等の投射物ヒットで即破壊、クリエイティブ殴りで即破壊、5 tick 以内の連続攻撃（`hunter_rapid` 2 tick 間隔 3 連射や `hunter_ult` 3 波、`setNoDamageTicks(0)` 含む）で即破壊**される。現在の `onDamageByEntity` / `onDamageHighest` は `EntityDamageEvent` をキャンセルしていないため、実サーバーでハンターのスキルを撃つだけでかかしが消滅する。
  2. 上記により、持ち主以外のプレイヤーでも攻撃・矢・クリエイティブクリックで他人のかかしを破壊できてしまう。
  3. `onInteractAt`（205〜230行目）で `event.getHand() != EquipmentSlot.HAND` チェックと `stand.isValid()`／`dummies.remove(...) != null` の確認が抜けており、同一 tick 内の重複インタラクトで回収アイテムが二重付与されるリスクがある。
- **修正要否**: **必須**
- **修正指示**:
  - かかしに対する `EntityDamageEvent` は `EventPriority.HIGHEST`（`CombatDamageListener` の `HIGH` 計算後）で `event.getFinalDamage()` を記録・ホログラム更新・ヒット演出（音/パーティクル）したうえで **`event.setCancelled(true)`** とし、ArmorStand の実ダメージ・破壊・ドロップを完全に防ぐ（あわせて `EntityCombustEvent` もキャンセル）。
  - `onInteractAt` 先頭で `if (event.getHand() != EquipmentSlot.HAND) return;` を追加し、回収時は `if (!stand.isValid() || dummies.remove(stand.getUniqueId()) == null) return;` で二重回収を防止する。

#### [P0-3] BOSS プロファイル訓練かかしが報酬対象モブ／エリートソウル対象に誤認される無限報酬エクスプロイト
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/TrainingDummyService.java:413-424`
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatParticipationService.java:78-129, 211-221`
  - `fugu-combat/src/main/java/dev/fugu/combat/SoulListener.java:46-64`
- **問題**:
  - `TrainingDummyService.applyProfileTags` が BOSS プロファイルのかかし（`ArmorStand` は `LivingEntity`）に `fugu_elite` / `fugu_elite_leader` / `fugu_hunt_boss` タグを付与するため、`CombatParticipationService.isRewardedMob` と `SoulListener.onKill` にそのままヒットする。
  - かかしを殴るだけで参加台帳 `damageByMob` が汚染され、万一かかしが死亡（P0-2 や `/kill` 等）すると**本物のボス撃破報酬（コイン 20〜40、ボステーブルのスキル／Ult 10% ドロップ、エリートソウル +50）が無限に手に入る**。
- **修正要否**: **必須**
- **修正指示**:
  - `CombatParticipationService.isRewardedMob` および `SoulListener.onKill` で `entity instanceof ArmorStand`（さらに訓練かかし専用タグ/PDC を持つエンティティ）を必ず除外する。

#### [P0-4] `resolveSlot` / `setLoadoutSlot` の UID ピン留めが高レアスキルを初期 Common Lv1 で上書き・隠蔽する
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatStatsService.java:50-68, 267-285`
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatGui.java:540-582`
- **問題**:
  - `/class hunter` で配布される初期スキル（Common Lv1）が `loadoutUids` にピン留めされる（`ClassService.java:79`）。
  - その後、(1) 討伐ドロップで仮想倉庫へより高レアな同名スキルが追加された場合、(2) 既存ライブテスト手順のように `/elite give hunter_rapid 5 legendary` → `/loadout set 1 hunter_rapid` を実行した場合（`setLoadoutSlot` 575行目は仮想倉庫のみを見る `data.bestSkill` を使うため、インベントリの Legendary 紙より仮想倉庫の Common Lv1 UID をピン留めする）、(3) `/combat migrate` を実行した場合（`rebindLoadoutBestUids` 279行目は旧 `currentUid` が存在する限り更新をスキップする）のいずれでも、`resolveSlot` がピン留め済み Common Lv1 を返し続ける。
  - 結果として「同名スキルは最高スコア自動優先」の仕様に反し、既存ライブテストも破壊される。
- **修正要否**: **必須**
- **修正指示**:
  - `CombatStatsService.resolveSlot` でピン留め `pinned` と `findBestSkill(player, skillId)` の `StoredSkill.score` を比較し、より高スコアなスキルが存在する場合はそちらを返す（または `rebindLoadoutBestUids` で常に `bestSkill` へ昇格させ、`setLoadoutSlot` でもインベントリ紙スキルの方が高スコアなら `uid` を空にして `findBestSkill` 解決にする）。

---

### P1（重要修正：仕様逸脱・エクスプロイト・リソースリーク）

#### [P1-1] 同一スキルを複数スロットへ装備することでアーティファクト・ステータスを最大 6 倍スタックできる
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatStatsService.java:37-48`
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatGui.java:520-582`
- **問題**:
  - `CombatGui.assignUid` / `assign` / `setLoadoutSlot` に同一 `skillId` の重複装備防止がなく、`CombatStatsService.equipped` もスロット 0〜5 を重複排除せず全件 `CombatStats.of` に渡すため、1 個の Legendary スキルを 6 枠に挿すだけで全サブステを 6 倍にできる。
- **修正要否**: **推奨（重要）**
- **修正指示**:
  - 装備時に他スロットの同一 `skillId` を外す（移動）か重複拒否とし、`CombatStatsService.equipped` でも `skillId` 単位で重複排除して合算する。

#### [P1-2] `TrainingDummyService` の未ロードチャンクでの上限突破・Map リーク・5 秒 DPS ホログラム更新漏れ
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/TrainingDummyService.java:312-367, 393-407`
- **問題**:
  1. `countOwnerDummies`（393〜407行目）は `plugin.getServer().getEntity(uuid) == null`（アンロード中チャンク）をカウントしないため、別チャンクへ移動するだけで 1 人 2 体上限を無限に突破できる。
  2. `dummies` と `lastDummyByPlayer` がログアウトや再ロード不可エンティティで掃除されず長期稼働でメモリリークする。
  3. `tick()`（356〜367行目）が `metrics.refresh(now)` の戻り値（10 秒無操作リセット時のみ `true`）でしか `updateHologram` を呼ばないため、最終ヒットから 5〜10 秒の間、5 秒窓 DPS が 0 に減衰してもホログラムに古い高 DPS が表示され続ける（Companion HUD と値がずれる）。
- **修正要否**: **推奨（重要）**
- **修正指示**:
  - `countOwnerDummies` で未ロード中も `dummies` に残っている自オーナーかかしを上限に含める（さらに可能ならオーナーごとの設置 UUID を永続化して再起動後も上限維持）。
  - `PlayerQuitEvent` で `lastDummyByPlayer.remove(playerId)` を実行する。
  - `tick()` で `active(now)` が `true` のかかしも定期更新（10 tick ごとに `updateHologram`）し、5 秒窓の減衰をリアルタイムにホログラムへ反映する。

#### [P1-3] `CombatModeService.clear(UUID)` がログアウト時に一度も呼ばれない（メモリリーク）
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/SoulListener.java:83-91`
  - `fugu-combat/src/main/java/dev/fugu/combat/CombatModeService.java:300-312`
  - `fugu-combat/src/main/java/dev/fugu/combat/FuguCombatPlugin.java:109-111`
- **問題**:
  - `CombatModeService.clear(UUID)` が用意されているのに呼び出し元が存在せず、8 つの `ConcurrentHashMap<UUID, ...>` がログアウト後も解放されない。
- **修正要否**: **推奨（重要）**
- **修正指示**:
  - `SoulListener` に `CombatModeService` を注入し、`onQuit` で `modeService.clear(player.getUniqueId())` を呼ぶ。

#### [P1-4] 連射（`hunter_rapid`）固有 II/III のマーク付与が既存の上位マークを劣化上書きする＆ティア混線残存
- **該当箇所**:
  - `fugu-combat/src/main/java/dev/fugu/combat/SkillService.java:292-298, 844-850`
- **問題**:
  - `rapid` が `applyMark(target, 10_000L, Math.min(2, item.uniqueTier()), false)` を無条件に `marks.put` するため、(1) 進化＋固有 III の狩人の印（+30%、15秒）が付いた敵に連射を当てると非進化 tier 2（+20%、10秒）へ劣化上書きされる、(2) `HunterTiers.markBonusPercent(2)` は +20% となり狩人の印固有 I 相当の効果がまだ混線している（固有 II の文言は基礎マーク +15% = tier 0 相当）。
- **修正要否**: **推奨（重要）**
- **修正指示**:
  - `rapid` から付与するマークのティアを `0`（基礎 15%）へ整理し、`applyMark` で既存マークが有効な場合は「ボーナスが低いマークで上位マークを上書きしない（同等以上なら残存時間の長い方を採用）」ように修正する。

---

### P2（軽微・改善推奨）

1. **[P2-1] 空撃ちルール不統一** (`SkillService.java:267-269, 324-327, 403-406, 497-500`)
   - `mark`/`net`/`blast` は対象不在時に `return false`（CD/ソウル非消費）だが、`rapid` だけ `return true`（CD消費）のまま。意図的な仕様（0ソウル射撃演出のため）なら設計書に明記、統一するなら方針を合わせる。
2. **[P2-2] 遅延タスク中のワールド切替による例外リスク** (`SkillService.java:591, 636, 656, 703, 714, 782`)
   - Ult 2〜3 波目や連射・炸裂矢の遅延ヒット時にプレイヤーが別ワールドへ移動していると、`player.getWorld().getNearbyEntities(origin, ...)` 等で `IllegalArgumentException` が発生する。`origin.getWorld()` / `victim.getWorld()` を参照し、ワールド一致チェックを入れること。
3. **[P2-3] かかしプロファイル切替クリックが `CombatDamageListener` を先に通過** (`TrainingDummyService.java:232-257`, `FuguCombatPlugin.java:113, 118`)
   - 両リスナーとも `EventPriority.HIGH` かつ `damage` が先登録のため、スニーク左クリックでプロファイル切替する際に `backstep`/`justDodge` バフ消費や戦闘状態化が起きる。スニーク切替処理は `EventPriority.LOW` に分離推奨。
4. **[P2-4] `PlayerCombatStore.saveAll()` の I/O 失敗時に `dirty` が戻らない** (`PlayerCombatStore.java:156-205`)
   - 保存開始前に `dirty = false` にするため、Windows ファイルロック等で `IOException` が起きると次回 `flush()` で再試行されない。`Files.move` 成功後に `dirty = false` とするか `catch` で `dirty = true` に戻すこと。
5. **[P2-5] `SkillForgeGui.openList` の 45 件上限（ページング未実装）** (`SkillForgeGui.java:47-51`)
   - 仮想倉庫に 46 個以上のスキルが溜まると下位スキルが一覧から溢れ、GUI 経由で分解できなくなる。Phase 2 でのページング追加を推奨。
6. **[P2-6] 罠固有 III 爆発の主対象無敵時間・未使用フィールド・非推奨 API**
   - `SkillService.java:1005` は直前にダメージを受けた主対象へ `noDamageTicks` リセットなしで 15 ダメージを呼ぶため主対象にはほぼ無効化される（仕様確認推奨）。
   - `CombatParticipationService.java:42` の `mailbox` フィールドは未使用。
   - `LivingEntity#getMaxHealth()`（`CombatModeService.java:218`, `CombatParticipationService.java:114`, `CrazyEliteService.java:83,105,108`）は非推奨 API のため `Attribute.MAX_HEALTH` 参照へ置換推奨。
7. **[P2-7] 共有 Temp ビルド先の残骸 `.class` 対策**
   - `Temp/fugu-build` をブランチ間で共有しているため、`clean` なしの `:test` で旧ブランチのテストクラスが JUnit 探索に混入する。検証コマンドでは `clean` / `cleanTest` 併用を推奨。

---

## 5. 次のアクション（爆速実装係への修正優先順）

1. **P0-1〜P0-4 の 4 件を最優先で修正**し、単体テスト（C2S モード拒否＆レート制限＆不正アクション拒否、訓練かかし不死＆BOSS タグ除外、UID ピン留め時の高レア自動優先）を追加する。
2. **P1-1〜P1-4**（同一スキル重複装備防止、かかし上限/ホログラム/リーク修正、`modeService.clear` 接続、連射マーク劣化防止）を修正する。
3. `:fugu-combat:clean :fugu-command-hub:clean :fugu-combat:test :fugu-command-hub:test :fugu-combat:jar :fugu-command-hub:jar` を再実行し、パトロール再監査を経て検証サーバーライブテストへ進む。

---

## 6. 再検証結果（2回目）

- 実施日: 2026-12-03
- 担当: パトロール（Gemini 4 Neon）
- **再検証判定: 合格（PASS）** — 残存 P0: **0件** / P1: **0件** / 非ブロッカー P2: **4件**（軽微・Phase 2 以降または任意改善）

### 6.1 クリーンビルド＆全テスト結果
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-combat:clean :fugu-command-hub:clean :fugu-combat:test :fugu-command-hub:test :fugu-combat:jar :fugu-command-hub:jar --no-daemon --console=plain
```
- **結果: BUILD SUCCESSFUL（12s）— 全テスト PASS**

| モジュール | テストクラス数 | 総テスト数 | 失敗 | エラー | スキップ | 生成 JAR パス | JAR サイズ |
|---|---:|---:|---:|---:|---:|---|---:|
| `fugu-combat` | 17 | 53（前回比 +4） | 0 | 0 | 0 | `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-combat\libs\FuguCombat-0.1.0-COMBAT.jar` | 222,113 bytes |
| `fugu-command-hub` | 7 | 30 | 0 | 0 | 0 | `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-command-hub\libs\FuguCommandHub-0.1.0-HUB.jar` | 56,189 bytes |
| **合計** | **24** | **83** | **0** | **0** | **0** | — | — |

> 補足: `BugfixRegressionTest` が 3 件 → 7 件（+4 件: 重複スキル排除、高スコア優先、上位マーク非劣化マージ、C2S 検証＆レート制限）に拡充され全件 PASS。`getMaxHealth()` 置換により `fugu-combat:compileJava` の非推奨ノートも `MailboxRewards.java` のみに縮小した。

### 6.2 指摘項目の解消確認

| ID | 判定 | 確認内容（ファイル:行番号） |
|---|---|---|
| **P0-1** | **解消** | `CombatCompanionBridge.java:143-237` に権限確認→`C2sRateLimiter`（>=40ms間隔・<=20件/秒、`onQuit` で解放）→`decodeInputC2S`→`isValidAction` を実装し、C2S の `DODGE`/`HEAVY`/`MACRO`/`SKILL:*` で `COMBAT` モードを厳格強制（`SKILL:*` は `castFromSlot(player, slot, false)`）。`CombatModeService.java:149,259` も単体で `COMBAT` モードを検証し `markCombat` のみに変更（`/fuguskill`・紙スキル右クリックの後方互換自動切替は維持）。`TrainingDummyService.java:118-142` に 3 秒 CD とインベントリ上限 2 個制限を追加。 |
| **P0-2** | **解消** | `TrainingDummyService.java:228-338` で `onDummyDamage` を `EventPriority.HIGHEST` に統合し、BOSS 0.70 倍→`event.getFinalDamage()` 計測→ホログラム/演出/HUD通知→HP・炎上リセット→**`event.setCancelled(true)`** を実行。`onCombust` もキャンセル。`onInteractAt` は `EquipmentSlot.HAND` 制限＋`stand.isValid() && dummies.remove(id) != null` で二重回収を防止。 |
| **P0-3** | **解消** | `TrainingDummyService.TAG_DUMMY`（`"fugu_combat_training_dummy"`）を全かかしへ常時付与し、`CombatParticipationService.java:208-212` と `SoulListener.java:55-58` で `ArmorStand` および `TAG_DUMMY` を明示除外。さらにダメージキャンセルにより二重防御。 |
| **P0-4** | **解消** | `CombatStatsService.java:68-103,302-327` で `resolveSlot` が `pickHigherScore(pinnedItem, best)` を返し、`rebindLoadoutBestUids` も上位スコアへ昇格。`CombatGui.java:588-596` もインベントリ紙が上位なら `uid=""` を設定して `findBestSkill` へ委譲。 |
| **P1-1** | **解消** | `CombatStatsService.java:37-66` で `deduplicateSkills` により `skillId` 単位の重複排除を実装。`CombatGui.java:520-618` でも `clearDuplicateSkillSlots` と `findEmptyOrExistingSlot` で重複装備を防止。 |
| **P1-2** | **解消** | `TrainingDummyService.java:359-364,391-404,431-446` で未ロードかかしも上限カウント、ログアウト時に `lastDummyByPlayer`/`giveCooldownUntilMs` を掃除、`tick()` で `active(now)` 中も 10 tick ごとにホログラム再描画（5 秒窓 DPS 減衰を反映）。 |
| **P1-3** | **解消** | `FuguCombatPlugin.java:112` と `SoulListener.java:48-50,100-102` で `modeService.clear(player.getUniqueId())` を `onQuit` に接続済み。 |
| **P1-4** | **解消** | `SkillService.java:314,868-879` および `HunterTiers.java:14-45` で連射固有 II/III の付与ティアを `0`（基礎 15%）へ整理し、`mergeMark` により既存上位マークの劣化上書きを防止。 |
| **P2-2** | **解消** | `SkillService.java:298-303,425-434,530-541,723-726,1057-1061` で遅延タスク実行時のワールド一致検証を追加。 |
| **P2-3** | **解消** | `TrainingDummyService.java:262` でスニーク左クリック切替を `EventPriority.LOW` へ分離済み。 |
| **P2-4** | **解消** | `PlayerCombatStore.java:201-204` で `Files.move` 成功後に `dirty = false`、`IOException` 時は `dirty = true` を維持。 |
| **P2-6** | **解消** | `SkillService.java:1034` に `living.setNoDamageTicks(0)` 追加、`CombatParticipationService` 未使用フィールド削除、各所の `getMaxHealth()` を `Attribute.MAX_HEALTH` へ置換。 |

### 6.3 訓練かかし × `BUG-034` × コンボ計測の相互作用精査
- **通常剣・クロスボウ殴り**: `onSneakToggleProfile`（`LOW`、非スニークは通過）→ `CombatDamageListener.onDamage`（`HIGH`、コンボ更新・与ダメ/精英/印/バックステップ/ジャスト回避倍率を `event.setDamage` へ適用）→ `TrainingDummyService.onDummyDamage`（`HIGHEST`、BOSS なら 0.70 倍→`event.getFinalDamage()` を記録→ホログラム＆S2C更新→`event.setCancelled(true)`）。**コンボ計測・全倍率反映・DPS計測・不死保護のすべてが破綻なく動作する。**
- **スキル・重撃（`hunter_rapid` 5連射 / `hunter_ult` 3波含む）**: `SkillService.dealDirectCombatDamage` が `runSkillDamage(() -> victim.damage(finalDamage, player))` を実行 → `CombatDamageListener` は `isSkillDamage()` でスキップ（二重乗算なし）→ `TrainingDummyService.onDummyDamage` が `event.getFinalDamage()` を記録して `event.setCancelled(true)`（`setNoDamageTicks(0)` 連打でも ArmorStand が破壊されない）→ `SkillService` 側の `after < before - 1.0e-6` は偽となるため **かかし殴りでのソウル無限稼ぎを防ぎつつ、`BUG-034`（実ダメージ成立時のみソウル加算）とも完全に整合**する。
- **スニーク左クリック切替**: `EventPriority.LOW` で即キャンセルされるため、`CombatDamageListener`（`HIGH`, `ignoreCancelled=true`）に到達せずバフ消費・コンボ更新が一切起きない。

### 6.4 残存 P2（非ブロッカー・Phase 2 以降または任意改善）
1. **[P2-1] 空撃ちルール**: `rapid`（0ソウル射撃演出）のみ対象不在時も CD 消費する仕様。意図的仕様として設計書へ注記推奨。
2. **[P2-5] `SkillForgeGui.openList` の 45 件上限**: 仮想倉庫のページングは Phase 2 で追加推奨。
3. **[P2-7] 共有 Temp ビルド先の残骸 `.class`**: 検証コマンドでの `clean` 併用を継続。
4. **[P2-8] 軽微な防御改善 2 点（新規・任意）**:
   - `TrainingDummyService.java:230-236` (`onInteractAt`): `if (event.getHand() != EquipmentSlot.HAND)` が `event.setCancelled(true)` より前にあるため、オフハンドでの装備着脱まで完全に遮断するなら `isDummy` 判定＋`event.setCancelled(true)` の後に `HAND` 判定を置くと万全。
   - `SkillService.java:806` (`dealDirectCombatDamage`): パーティクル生成先が `player.getWorld()` のため、別ワールド残留中の `rain` ティック等も考慮するなら `victim.getWorld()` 参照（および `rain`/`trap` 側のワールド一致チェック）にするとより堅牢。

---

**最終結論（Lane A）: 合格（PASS）** — P0・P1 指摘は全件解消、ビルド＆単体テスト 83/83 PASS、クロスレーンプロトコル完全一致。検証サーバー `26.2` への配備＆ライブテスト（`combat-reborn-p1`）へ進行可能。

# B-304 冒険者広場（専用チュートリアル・拠点ワールド `fugu_hub` ＋ 全7章トリガー施設網羅）設計メモ

- 作成日: 2026-12-20（指揮官セッション `ses_d6f8cf36bffeMCD6XRPPL5dyvH`）
- 状態: **Dot静的文書監査（`f13a808f...` `final-r3`）全件反映済み・ユーザー進行指示済み実装正本（設定既定 `plaza.enabled: false`）**
- 作業ブランチ / Worktree: `feat/b304-adventure-hub-plaza` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b304-adventure-hub-plaza`
- 基準 `main`: `7e027be4`（`B-287`, `B-271`, `B-296`, `B-302`, `B-305`, `B-307`, `B-308`, `B-309`, `B-310`, `B-312`, `B-243d-2` 統合済み）
- 関連計画書: [docs/batches/B-304-ADVENTURE-HUB-PLAZA.md](../batches/B-304-ADVENTURE-HUB-PLAZA.md)
- 計画パトロール＆Dot監査記録: [docs/audits/2026-12-20-B-304-plan-patrol.md](2026-12-20-B-304-plan-patrol.md)

---

## 1. 背景・課題と確定設計条件

### 1.1 解決する課題
`B-239`（オンボーディング3項目＋初回6トースト＋`/kasegi`）および `B-287`（冒険ガイド全7章21項目＋実績28件）の案内導線は完成しているが、有効化環境で達成トリガーを引くための物理施設・商人NPC・調理台6種・釣り堀・訓練かかし・3Dラウンジ卓7種・ペット契約牧場が自動構築されない課題を解消する。

### 1.2 確定仕様と Dot R1〜R3 安全境界

| 項目 | 確定仕様（Dot R1〜R3 安全契約反映） | 理由・安全境界 |
|---|---|---|
| **1. 既定値とワールド所有証明** | **`config.yml` 既定 `plaza.enabled: false`。有効化時も作成前不存在＋`plaza-ownership.yml`（`world-uid`・`blueprint-generation`）一致時のみ `fugu_hub` を構築・運用** | JAR配備だけで既存ワールド・既存商人・既存コマンドを変えない。同名の未知ワールドや部分状態は無変更で Fail-Closed 停止 |
| **2. 施設範囲** | **中央＋東西南北4街区に全30項目対応の体験設備・出発案内台を配置** | 広場内で完結する体験設備と、別ワールド実行・費用が必要な出発案内台（ハント・レイド・通常ワールド `/rtp`）を明確に区別して案内 |
| **3. コマンド＆後方互換・安全退出** | **`/menu` の `hub` 別名を撤去し `FuguPlayerUx` が `hub`（別名 `plaza`, `tutorial`）を受理。ただし広場実効OFF時は `/hub` を `/menu` へフォールバック委譲** | 広場OFF環境では従来の `/hub`＝`/menu` 操作感を100%維持。広場ON時は0C・3秒静止詠唱・10秒CD・広場内限定 `/hub back`。無効化後の残留者は安全スポーンへ退避 |
| **4. 再生資源スポット（22箇所）** | **`EventPriority.LOWEST` で常に `BlockBreakEvent` をキャンセルし報酬経路へ非通過（3秒視覚再生・耐久上限3回の練習専用）** | 外部 `Jobs` や `FuguLife` 採掘報酬・ドロップ・トースト偽装を一切起こさない。権威的な `ch3/life` 達成は東街区釣り堀の実釣（`ANGLER` `ACCEPTED`）または通常ワールドで行う |
| **5. 生涯1回「練習キット」** | **6種7スタック・0C・耐久状態機械 `NONE -> PENDING(opId) -> CLAIMED(opId)`（不明時再支給禁止）＋6層経済・変換・死亡ドロップ遮断** | 空き7枠・同一接続を保存前後に確認し地面ドロップ0。通常ワールド死亡時も `getItemsToKeep()` で地面散乱・Escrow混入を防止 |
| **6. UI直結＆実効可用性連動** | **`PlazaAvailabilitySpi` と `PlayerCommandSendEvent`（`plaza` ルート公開制御）で `/guide`・Companion `AdventureGuideScreen`・`/menu`・`/kasegi` を連動** | `fugu:guide_s2c`（`FGS1` v1）不変のまま未対応/OFF/権限なし接続ではボタン非表示。押下時にサーバー受理前の画面強制閉鎖をしない |
| **7. 9商人・公共設備・牧場** | **チャンクロード確認＋所有PDC照合必須。別ワールド権威保護・未知個体非掃除・未ロード非失効** | 未ロードを消失と誤認した `revoke` や重複スポーンを防止。他ワールド商人の自動再バインドは行わない |

---

## 2. 全30トリガー対応＆検証区分マトリクス（体験実証 / 回帰 / 案内のみ・未測の厳格分離）

### 2.1 B-239 オンボーディング（9項目）

| 種別 | 項目・期待ID | 広場内の施設・場所 | トリガー条件 | B-304 検証区分 |
|---|---|---|---|---|
| ミニHUD ① | ふぐメニュー (`HUB_SHOWN`) | 中央ロビー「メニュー案内台」／`H`キー | `HubMenuScreen` 表示 ack | `b239`/`b287` 回帰＋実クライアントOpenGL |
| ミニHUD ② | 街の商人を1人解放 (`TRADER_UNLOCKED`) | 北街区「9商人商店街」（最大9屋台） | 未解放fixtureで権威商人右クリック → `NEWLY_UNLOCKED` | **体験実証（`b304` 2-Bot 独立fixture Run 1/2）** |
| ミニHUD ③ | 6職選択＆戦闘モード (`COMBAT_READY`) | 西街区「訓練道場」案内板＋`G`キー | `/class` 選択＋`CombatModeService.setMode` | **体験実証（`b304` 2-Bot Run 1/2）** |
| トースト 1 | 採掘／伐採 (`ID_MINING`) | 東街区「再生採集練習場（練習のみ・非発火）」＋通常ワールド案内 | 実ブロック破壊（広場練習破壊は `LOWEST` キャンセルのため偽装発火させない） | **案内のみ（実発火は通常ワールド `b239` 回帰）** |
| トースト 2 | 作業台クラフト (`ID_CRAFT`) | 東街区「工房」常設 `CRAFTING_TABLE` | 通常素材（商人購入品等）での作業台クラフト（練習キット品はクラフト拒否） | **体験実証（報酬コインで木材購入→作業台クラフトを `b304` で観測）** |
| トースト 3 | 金床開放 (`ID_ANVIL`) | 東街区「鍛造工房」常設 `ANVIL` | 右クリックで実インベントリ開放 `InventoryOpenEvent(ANVIL)` | **体験実証（`b304` 2-Bot 実開放観測）** |
| トースト 4 | 醸造台開放 (`ID_BREWING`) | 東街区「錬金工房」常設 `BREWING_STAND` | 右クリックで実インベントリ開放 `InventoryOpenEvent(BREWING)` | **体験実証（`b304` 2-Bot 実開放観測）** |
| トースト 5 | かまど／燻製器 (`ID_COOKING`) | 東街区「工房」常設 `FURNACE` / `SMOKER` | 右クリックで実インベントリ開放 `InventoryOpenEvent(FURNACE/SMOKER)` | **体験実証（`b304` 2-Bot 実開放観測）** |
| トースト 6 | 釣り上げ (`ID_FISHING`) | 東街区「冒険者釣り堀」（9×9×深さ3 空抜け水面） | 練習釣り竿で実釣果 `PlayerFishEvent(CAUGHT_FISH)` | **体験実証（`b304` 2-Bot 実釣観測）** |

### 2.2 B-287 冒険ガイド（全7章21項目）

| 章 | ステップID | 広場内の施設・場所 | 前提条件・実受理境界 | B-304 検証区分 |
|---|---|---|---|---|
| 第1章 | `ch1/menu` | 中央ロビー「メニュー案内台」／`H`キー | `HUB_SHOWN` ack | `b287` 回帰＋実クライアントOpenGL |
| 第1章 | `ch1/kasegi` | 中央ロビー「総合ガイド書見台」（`/kasegi`） | `EarningGuideGui.open` 実受理 | **体験実証（`b304` 2-Bot `guide.yml` 観測）** |
| 第1章 | `ch1/combat_mode` | 西街区「訓練道場」 | `CombatModeService.setMode` 実受理 | **体験実証（`b304` 2-Bot `guide.yml` 観測）** |
| 第2章 | `ch2/login` | 中央ロビー「ログイン報酬台」（`/loginreward`） | `LoginRewardCommand` GUI 実開放 | **体験実証（`b304` 2-Bot `guide.yml` 観測）** |
| 第2章 | `ch2/daily` | 中央ロビー「デイリー掲示板」（`/daily`） | `DailyChallengeCommand` GUI 実開放 | **体験実証（`b304` 2-Bot `guide.yml` 観測）** |
| 第2章 | `ch2/achievements` | 中央ロビー「実績トロフィー台」（`/achievements`）＋郵便ポスト（`/fugu claim`） | `AchievementGui.open` 実開放＋報酬郵便受取 | **体験実証（`b304` 2-Bot `guide.yml` 観測）** |
| 第3章 | `ch3/cook` | 東街区「公共キッチン」（調理台全6種常設） | 練習トラフグ＋練習だし昆布をまな板投入→リズム切りで**「ふぐ刺し」**完成（完成品にも trial タグ伝播） | **体験実証（`b304` 2-Bot 料理名・trial伝播・`guide.yml` 観測）** |
| 第3章 | `ch3/fish` | 東街区「冒険者釣り堀」 | 練習釣り竿での `FishingGameplayService.deliverCaughtFish` 実釣果 | **体験実証（`b304` 2-Bot `guide.yml` 観測）** |
| 第3章 | `ch3/life` | 東街区「冒険者釣り堀」（実釣 `ANGLER`）＋「再生採集練習場（報酬なし練習）」 | 釣り堀実釣から `FishingLifeBridge` → `LifeActivityService.recordActivity` `ACCEPTED` で権威達成（再生採集練習は報酬0・非発火であることを別途検証） | **体験実証（釣り堀経由 `ACCEPTED` で `ch3/life` 観測＋再生練習4回残高不変検証）** |
| 第4章 | `ch4/combat_skill` | 西街区「訓練道場」公共訓練かかし×3体 | 職選択＋戦闘モードON＋スキル発動 `SkillService.cast` 成功 | **体験実証（`b304` 2-Bot `guide.yml`＋チャンク再読込復帰観測）** |
| 第4章 | `ch4/hunt_hit` | 西街区「協力ハント出発案内台」（`/hunt` GUI） | 出発台は案内・GUI起動。実達成は `fugu_hunt_arena` 遷移後のボス命中 | **出発案内確認（実達成は `b287` 回帰）** |
| 第4章 | `ch4/raid_enter` | 西街区「レイド出発リフト案内台」（`/raid ui`・900C案内） | 出発台は案内のみ（UI開放では非発火、`enterActiveRun` 実入場900C必要） | **案内のみ・実入場未測（契約は `fugu-raid` 単体テスト担保）** |
| 第5章 | `ch5/shop` | 北街区「9商人商店街」（最大9屋台） | 対面解放後に実績報酬コイン等で商人購入/売却成立 | **体験実証（`b304` 2-Bot 対面解放＋実売買 `guide.yml` 観測）** |
| 第5章 | `ch5/auction` | 北街区「オークションカウンター」（`/auction`） | 通常品出品で達成、練習キット・試作料理は出品拒否 | **体験実証（練習品・試作料理の拒否＋通常品出品を観測）** |
| 第5章 | `ch5/market` | 北街区「証券取引ボード」（`/kabu`） | ボード起動導線（実株取引は `b287` 回帰） | **案内台確認＋`b287` 回帰** |
| 第6章 | `ch6/gacha` | 南街区「ガチャ祭壇」（`/gacha`） | 実績報酬チケット等での開封導線（実開封は `b287` 回帰） | **案内台確認＋`b287` 回帰** |
| 第6章 | `ch6/lounge` | 南街区「社交ラウンジ」コイントス台＋公共3Dラウンジ卓7種常設 | コイントス／公共卓実プレイで `ch6/lounge` 受理＋7種設置・非所有者回収拒否 | **体験実証（`b304` 2-Bot 7種保護＋実プレイ `guide.yml` 観測）** |
| 第6章 | `ch6/jukebox` | 南街区「音楽ステージ」常設 `JUKEBOX`＋案内台（`/jb ui`） | ステージ配置・案内台導線（実再生は `b287` 回帰） | **設備配置確認＋`b287` 回帰** |
| 第7章 | `ch7/hunt_defeat` | 西街区「協力ハント出発案内台」（`/hunt`） | `fugu_hunt_arena` ボス討伐導線 | **出発案内確認＋`b287` 回帰** |
| 第7章 | `ch7/forge` | 東街区「鍛造工房」常設 `ANVIL`（`/forge open`） | 練習キットツールの `ForgeEligibility` 保護拒否を実証（通常装備鍛造は `b287` 回帰） | **練習品保護拒否実証＋`b287` 回帰** |
| 第7章 | `ch7/pet` | 南街区「ペット契約体験牧場」（物理分離3区画） | 練習アメジスト1個目スニーク右クリック契約→2個目おやつ付与で `ch7/pet` 実受理→スロット切り離し＆1体補充 | **体験実証（`b304` 2-Bot 契約・おやつ・補充・非スニーク複製拒否観測）** |

---

## 3. アーキテクチャ設計とモジュール責務

### 3.1 `fugu-core-api` 契約（`dev.fugu.api.plaza` ＋ `EquipmentProtectionPolicy`）

1. **`AdventurePlazaConstants` と `EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM`**:
   - `DEFAULT_WORLD_NAME = "fugu_hub"`
   - `BLUEPRINT_GENERATION = 1`, `CONFIG_GENERATION = 1`
   - `PLAZA_SYSTEM_OWNER = UUID.fromString("00000000-0000-0000-0000-000000000304")`
   - `TRIAL_KIT_PDC_NAMESPACE = "fugu"`, `TRIAL_KIT_PDC_KEY = "trial_kit_item"`, `TRIAL_KIT_NAMESPACED_KEY = "fugu:trial_kit_item"`
   - `PLAZA_OWNED_ENTITY_KEY = "fugu:plaza_owned_entity"`, `PLAZA_RANCH_SLOT_KEY = "fugu:plaza_ranch_slot"`
   - `PERM_USE = "fugu.plaza.use"`, `PERM_ADMIN = "fugu.plaza.admin"`
   - `EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM = AdventurePlazaConstants.TRIAL_KIT_NAMESPACED_KEY` を `PREEXISTING_PROTECTED_KEYS`（Table B: `pdc.has` 型不問存在保護）に追加。
2. **実効可用性照会 SPI `PlazaAvailabilitySpi`**:
   - `boolean isPlazaAvailable();`（`plaza.enabled == true` かつ所有ワールドUID確認済み かつ `PlazaStore.isHealthy()`）
   - `boolean isPlazaAvailableFor(UUID playerId);`（上記かつオンライン時に `fugu.plaza.use` 権限保持）
3. **所有UID・図面世代束縛付き公共設備シード SPI（`dev.fugu.api.plaza`）**:
   - `PlazaTraderSeeder`: `StallSpec(String traderId, String worldName, UUID worldUid, int blueprintGeneration, double x, double y, double z, float yaw)` / `SeedReport(int spawnedOrBound, int reusedInPlaza, int skippedForeignAuthority, int pendingNotReady, int haltedAmbiguous)` / `SeedReport ensureTraders(List<StallSpec> stalls)`
   - `PlazaCookingSeeder`: `enum StationKind { CUTTING_BOARD, STONE_OVEN, CAFE_COUNTER, SMOKER_HEARTH, IRON_SKILLET, CAULDRON }` / `StationSpec(StationKind kind, String worldName, UUID worldUid, int blueprintGeneration, int supportX, int supportY, int supportZ, float yaw)` / `int ensurePublicStations(List<StationSpec> specs)` / `ItemStack createTrialTorafugu()` / `ItemStack createTrialDashiKombu()`
   - `PlazaLoungeSeeder`: `enum TableKind { ROULETTE_TABLE, BLACKJACK_TABLE, CARD_TABLE, POKER_TABLE, BILLIARDS, DARTS, LIFE_GAME_TABLE }` / `TableSpec(TableKind kind, String worldName, UUID worldUid, int blueprintGeneration, int originX, int originY, int originZ, String facing)` / `int ensurePublicTables(List<TableSpec> specs)`
   - `PlazaPotionSeeder`: `FurnaceSpec(String worldName, UUID worldUid, int blueprintGeneration, int originX, int originY, int originZ, String facing)` / `boolean ensurePublicAlchemyFurnace(FurnaceSpec spec)`

### 3.2 専用ワールド所有証明と決定論的ジオメトリ（`PlazaOwnershipStore` / `PlazaBlueprint` / `PlazaWorldService`）

- **専用所有記録 `plugins/FuguPlayerUx/plaza-ownership.yml`（`PlazaOwnershipStore`）**:
  - `plaza.enabled == false` のときはワールドロード・作成・ファイル生成を一切行わない。
  - `plaza.enabled == true` 起動時:
    1. `plaza-ownership.yml` が存在せず、かつ `<worldContainer>/fugu_hub` ディレクトリも**存在しない**場合のみ新規作成を許可：`PlazaVoidGenerator` で空虚ワールドを生成し、`world.getUID()`・`worldName`・`blueprintGeneration=1`・`configGeneration=1` を同一ディレクトリ `ATOMIC_MOVE`＋読戻し照合で `plaza-ownership.yml` に記録してから `PlazaBlueprint` 建築を敷設する。
    2. `<worldContainer>/fugu_hub` が既に存在する場合：`plaza-ownership.yml` が正常に読め、ロードした `world.getUID()` と `blueprintGeneration == 1` が完全一致するときのみ所有ワールドと認定する。`plaza-ownership.yml` 欠落・破損・UID不一致・世代不一致の場合は **一切ブロック・GameRule・エンティティ・SPIを変更せず `worldOwned = false` で Fail-Closed 停止**する（同名の他用途ワールド誤破壊を100%防止）。
- **純Java設計図 `PlazaBlueprint`**:
  - 全9商人屋台・調理台全6基（大鍋含む・相互距離 `>= 4.0m`）・2×2禁断の錬金炉・ラウンジ卓7基（`LoungeInstallationManager.place()` と同一 `origin` 規約）・開放水面釣り堀 `9×9×深さ3`・再生練習資源22箇所・訓練かかし3体・**物理分離3区画ペット牧場（アレイ柵囲い・ウーパールーパー池・熱帯魚ガラス水槽）**・報酬/郵便ポストキオスク・帰還ゲート・初期スポーンゲート・`/rtp` 案内板が非重複かつプリロード範囲 `cx, cz in [-4, 4]`（外周防壁 `[-56, +56]` 内）に収まり、全移動先の足元固体・頭上空気を JUnit で機械証明する。

### 3.3 移動・3時点再確認・後方互換フォールバック・無効化時安全退出（`PlazaTeleportService` / `PlazaCommand`）

- **コマンド後方互換と `PlayerCommandSendEvent` 同期**:
  - `fugu-command-hub/plugin.yml` の `menu` から `hub` 別名を撤去し、`FuguPlayerUx/plugin.yml` に `hub`（aliases: `[plaza, tutorial]`）を登録（権限検査は `PlazaCommand` 内で実施）。
  - **広場実効無効時（`!isPlazaAvailable()`）**: `/hub` 実行時は `fugu.hub.use` 権限を確認のうえ `FuguCommandHub` の `menu` コマンドへそのまま委譲し、従来の `/hub`＝`/menu` を完全維持する。`/plaza`・`/tutorial` は休止案内のみ返す。
  - **`PlayerCommandSendEvent`**: `!isPlazaAvailableFor(player.getUniqueId())` のときはクライアント送信コマンド一覧から `plaza`, `tutorial`, `fuguplayerux:plaza`, `fuguplayerux:tutorial`, `fuguplayerux:hub` を除去する（`plaza` ルートの有無が Companion 側の実効可用性シグナルとなる）。状態変化時はオンライン全員へ `player.updateCommands()` を呼ぶ。
- **3秒静止詠唱・即時中断・3時点再確認**:
  - 拒否条件：実効無効、権限 `fugu.plaza.use` なし、死亡/睡眠/観戦、制限ワールド（大小無視 `fugu_raid*`, `fugu_hunt_arena`, `FuguRaid` `raid.world`, `FuguRpg` `hunt.colosseum-world`）、交戦（`plugin.inCombat` または `FuguCombat` 有効時の `CombatOnboardingQuerySpi == null || !spi.available() || spi.isInCombat` Fail-Closed）、詠唱中重複、10秒CD中。
  - `PlayerMoveEvent`（視線回転のみ除外・騎乗移動含む）・`EntityDamageEvent`・`PlayerDeathEvent`・`PlayerQuitEvent`・`PlayerChangedWorldEvent` で即時詠唱中断＆CD非消費。
  - 60 tick 完了後、`fugu_hub` 外からの入場時は `(opId, loginEpoch, sourceWorldUid, configGen)` 付きで `return-pos` を `PlazaStore` へ原子保存し、メインスレッド復帰後の**効果適用直前**に同一 `opId`・同一 `loginEpoch`・非取消・無移動・無被弾・非交戦・ストア健全・行先所有 `worldUid`・権限を再照合してから移動する（不成立なら移動・CD・ペット操作を一切行わない）。ペット同伴は移動直前のみ `PetRpgService` 公開APIを同一操作で呼び、騎乗中や同伴前提不成立時は detach 前に安全拒否する。
- **帰還・出発・無効化時の安全退出（Dot R3）**:
  - `/hub back`・帰還ゲートは所有確認済み `fugu_hub` 内限定。保存 `return-pos` の `worldUid` 実在・制限ワールド外・足元固体/頭上2ブロック安全（溶岩/火/マグマ/サボテン/窒息/空虚除外）を直前確認して帰還する（未保存・危険時は無断ワープせず初期スポーンゲートを案内）。
  - 初期スポーンゲートはメインサバイバルワールドの安全な固定スポーンが確認できる場合のみ移動。`/rtp` 出発案内板は正規 `/rtp` の料金・CDと隣の初期スポーンゲートを案内し、自動コマンド発火は行わない。
  - **無効化/ロールバック時の安全退出**: 広場が実効無効（OFF・ストア停止・所有不一致）の状態でプレイヤーが `fugu_hub` 名ワールド内にログイン（`PlayerJoinEvent`）または在席している場合、確認済み安全 `return-pos` またはメインサバイバル安全スポーンへ即座に安全退避させる。

### 3.4 3秒再生資源練習と通常報酬経路の完全分離（`PlazaRegenResourceController`）

- 22箇所（石×4・石炭×2・1段オーク原木×4・完熟小麦/ニンジン/ジャガイモ各4）を含む広場内ブロック破壊は **`EventPriority.LOWEST` で常に `event.setCancelled(true)`** とする。
- これにより通常の破壊イベントに相乗りする外部 `Jobs`・`AuraSkills`・`LifeMiningListener`・`LifeHarvestListener`・`FirstActionToastListener`・バニラドロップ/XP へは**1回たりとも流れない**。
- `plaza.regen-practice.enabled == true` かつ実効有効・サバイバル・適正ツール所持・耐久練習枠 `< 3` のときのみ、`PlazaStore` で練習枠を耐久予約・確定（`opId` 紐付け）し、`(worldUid, blueprintGen, pos, expectedMaterial)` 一致を確認してプレースホルダ（`BEDROCK` / `STRIPPED_OAK_WOOD` / `age=0`）へ視覚置換→約60 tick後に現在値が当該プレースホルダと一致するときのみ元ブロックへ戻す（不一致・不明時は無変更保留）。画面には報酬・ドロップなしの練習である旨と残回数・通常ワールド/釣り堀案内を表示し、未達成ステップを達成扱いしない。

### 3.5 生涯1回「練習キット」耐久二相引渡しと6層保護（`PlazaTrialKit` / `TrialKitProtectionListener`）

- **耐久状態機械（`PlazaStore`）**:
  - 状態: `NONE`, `PENDING`, `CLAIMED`, `CERTAIN_UNDELIVERED`, `UNKNOWN_HALTED`（`opId`, `generation`, `updatedAtMs` 保持）。
  - `NONE` または `CERTAIN_UNDELIVERED` のみ開始可。在席・所有広場内・空きストレージ枠 `>= 7` 確認後、まず `PENDING(opId)` を原子保存＋読戻し確認する。
  - メインスレッド復帰後、**インベントリに触れる前**に同一接続 `loginEpoch`・広場内・ストア健全・`PENDING(opId)` 一致・空き7枠を再確認。ここで不成立ならまだ1個も渡していないことが確実なため `CERTAIN_UNDELIVERED(opId)` へ戻す。
  - 確認済み空き7枠へ7スタック（木ツルハシ・木斧・釣竿・練習トラフグ `PUFFERFISH`・練習だし昆布 `ing:dashi_kombu`・アメジスト欠片×2・練習空き瓶、すべて `fugu:trial_kit_item=(byte)1`＋非イタリック警告Lore）を直接格納し、`CLAIMED(opId)` を原子保存する。格納中の例外や `CLAIMED` 書込み失敗等の結果不明時は `PENDING`/`UNKNOWN_HALTED` のまま保持し、再起動後も**絶対に自動再支給しない**。
- **6層保護**:
  1. `EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM`（Table B `pdc.has` → 通常商人・闇市・Companion売却・デイリー納品拒否）
  2. `fugu-trade` `TradeItemRules` ＋ **`BagSoftDep.rejectReason`**（直接トレード拒否）
  3. `fugu-auction` `AuctionHouseItemInspector.blockedPdcReason`（新旧・Companion出品拒否）
  4. `fugu-sign-shop` `ShopItemRules.rejectReason`（看板店出品・補充・買取拒否）
  5. `fugu-enchant-bridge` `ForgeEligibility.isProtectedItem`（`/forge` ベース・素材投入拒否）
  6. `TrialKitProtectionListener`（ドロップ・ホッパー・拾得・外部コンテナ/シュルカー/バンドル搬入・額縁/防具立て/飾り壺・非スニークアレイ手渡し・作業台/自動作業台/金床/砥石/鍛冶台の全入力枠・かまど燃料/精錬/燻製/焚き火・**`BrewEvent` 醸造**を全遮断。**`PlayerQuitEvent(HIGHEST)` でカーソル上の trial 品を自インベントリへ退避**し、通常ワールド死亡時 **`PlayerDeathEvent(HIGH)` で `getDrops()`＋カーソルから trial 品を除去して `event.getItemsToKeep()` へ移動**して地面散乱と有料 DeathEscrow 混入を同時防止）＋ **`fugu-cooking` 全器具（燻製保留含む）** および **`fugu-potions` FUGU/バニラ両完成ポーション（Companion経路含む）** への `fugu:trial_kit_item` タグ伝播。

### 3.6 公共設備・9商人・訓練かかし・ペット牧場の所有照合ルール

1. **`PlazaSeederCoordinator`**: 実効有効（所有確認済み `worldUid`）時のみ `PluginEnableEvent`＋12回×5秒リトライで4 SPI を呼ぶ。
2. **9商人（`PlazaTraderSeederImpl`）**:
   - `World world = Bukkit.getWorld(spec.worldUid())` 一致かつ屋台チャンク `chunk.isLoaded()`（明示ロード確認）かつ Core `ACTIVE`＋`principalHandle != null` を前提とする。
   - `findActive(traderId)` が他ワールド active なら `skippedForeignAuthority` で完全保護。同一広場 active ならロード済みチャンク内で `active.entityUuid()` 個体の生存を確認して `applyLoaded` のみで再利用（`bind`/`revoke` しない）。active 行があるのに個体未確認・部分状態の場合は `haltedAmbiguous` として自動 `revoke` せず停止し、近隣の未知村人掃除も一切行わない。
   - `findActive(traderId).isEmpty()` が確定した場合のみ単一ロック下で `fugu:plaza_owned_entity` PDC 付き村人を1体スポーン→`bind`→`syncAllToCore` を実行する。
3. **公共調理台全6種・ラウンジ卓7種・2×2禁断の錬金炉**: 全件 `spec.worldUid()` 一致を確認し `PLAZA_SYSTEM_OWNER` で DB＋ランタイム index＋2×2 `BARRIER`（`findByFootprint` 冪等）＋点火 `CAMPFIRE`/`WATER_CAULDRON(level=3)`＋`spawnVisuals` まで一貫登録する。
4. **訓練かかし×3体（`PlazaDummyController`）**: 所有確認済み `fugu_hub` の道場チャンクロード時に `TAG_DUMMY`＋`TAG_STUDIO_DUMMY` 非永続 `ArmorStand` を維持（`fugu-combat` 無変更・台帳非汚染）。
5. **物理3区画分離ペット牧場（`PlazaPetRanchController`）**: アレイ柵囲い（2枠）・ウーパールーパー池（1枠）・熱帯魚ガラス水槽（1枠）。スポーン個体に `fugu:plaza_ranch_slot` PDC・`persistent=true`・`setInvulnerable(true)`・アレイ `setCanDuplicate(false)` を設定し、`PlazaOwnershipStore`（または専用スロット記録）で `slotId -> entityUuid` を追跡する。チャンクロード中にその追跡個体が `PetRpgService` の契約所有者PDCを得たことを確認したときのみスロットタグ解除・無敵解除・新規1体補充を行い、未ロードや消失原因不明時は自動再補充しない。

### 3.7 ガイド・Companion・メニュー・総合ガイドの実効可用性連動

1. **`GuideChestGui`（スロット50）**: `isPlazaAvailableFor(player)` が `true` のときのみスロット50「冒険者広場へ行く（/hub）」を表示し、クリック時にも再検証する。移動拒否時もガイド進行状態を維持する。
2. **Companion `AdventureGuideScreen`（`FGS1` ワイヤ不変）**:
   - `GuideUiLayout.compute(screenW, screenH, boolean showHubButton)`（既存 `compute(w, h)` は `compute(w, h, false)` 互換オーバーロード維持！）を提供し、`showHubButton && innerW >= 304` のときのみ `hubButton(88×20)` を配置（`prev 56 + 4 + next 56 + ... + hub 88 + 4 + back 68`）、`renderFooterHint` の右端を `hubButton.x() - 8` に制限して `360×226` 重複ゼロを保証する。
   - `AdventureGuideScreen` は `isPlazaAvailableOnConnection()`（Brigadier ルート `"plaza"` ノード存在確認）が `true` のときのみ `showHubButton = true` とし、押下時は `onClose()` で強制閉鎖せず `connection.sendCommand("hub")` を送信する。
3. **`HubCatalog` / `HubGui` / `EarningGuideCatalog` / `EarningGuideGui`**:
   - `HubCatalog` `adventure` カテゴリに `adventure_hub`（title: `"冒険者広場（拠点街）"`, summary: `"体験設備・出発案内・最大9商人"`［15文字］, detail: `"調理・釣り・訓練等の体験設備と出発案内（最大9商人・一部は別ワールド/費用要）"`［39文字］, command: `"hub"`, plugin: `"FuguPlayerUx"`, permission: `"fugu.plaza.use"`）を追加（総数 `88 -> 89`、`adventure` `8 -> 9`）。
   - `HubGui.visible` と `EarningGuideGui` は `adventure_hub` / `command == "hub"` に対して `PlazaAvailabilitySpi` を照会し、広場実効OFF時は `/menu`（チェスト・Companion双方）で非表示、`/kasegi`（WALK スロット39）で「現在停止中」表示に自動縮退する。

### 3.8 原本保持型永続化（`PlazaStore`）

- ファイル: `plugins/FuguPlayerUx/plaza.yml`（`schema-version: 1`, `config-generation: 1`, `write-seq: <long>`）。
- 起動時 `load()` で `.halted` 存在・構文エラー・世代不一致・1フィールドでも型/範囲不正があれば、**`plaza.yml` 原本を削除・リネームせずその場に保持**したまま `.corrupt-<epochMs>.bak` 保全コピーと `.halted` ラッチを作成し、再起動を跨いで `healthy = false` で永続停止する。
- 書込みは単一書込スレッド `fugu-plaza-store` による同一ディレクトリ一時ファイル `fsync` → `ATOMIC_MOVE`（非原子的フォールバック禁止）→ **直後読戻しパース＆`write-seq` 照合**のみで確定し、失敗時は即 `healthy = false`＋`.halted` ラッチで副作用を止める。

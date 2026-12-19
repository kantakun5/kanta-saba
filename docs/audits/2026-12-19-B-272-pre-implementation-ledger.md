# B-272 着工台帳（Dot 判定「文書修正・独立再読済み／着工・統合保留」対応）

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 状態: **着工承認待ち（この台帳の確認後に着工可否を記録）**
- 目的: Dot 判定が着工条件とした「最新 HEAD・修正版 SHA・個別変更パス・重複レーン調整の記録」を固定する。本台帳は実装・検証・統合・B-270 着工を承認しない。

---

## 1. 文書版・監査

| 項目 | 値 |
|---|---|
| 計画書 `docs/batches/B-272-ACTIONBAR-ARBITER.md` | SHA-256 `1A7DB32CCE42367DE34E4F0EC63E2806492FC2A2AFD458869E1213ADBB6B376E`（Dot 改訂版・独立再読済み） |
| 設計メモ `docs/audits/2026-12-19-B-272-actionbar-arbiter-design.md` | SHA-256 `BCE71C780F70305F5B04627186B948AAA134A01EC9391731891A0AF2B0B41C18`（同上） |
| 判定票 `docs/audits/2026-12-19-B-272-dot-audit.md` | 受付ID `c281f71d1ed960015144f87da817975d0a69c2f92448ef18e816ea71e18ef05f`・判定「文書修正・独立再読済み／着工・統合保留」 |
| 本ブランチ HEAD（台帳作成時） | `b8e3c7bc`（ベース `d6558d8a`） |
| 着工承認 | **取得済み（2026-12-19 ユーザー回答）**: 修正版 2 文書＋本台帳で着工承認。重複レーン調整は **案 B（調整して今から先行）** |

---

## 2. リポジトリ・レーン状態（2026-12-19 11:55 JST 確認）

| 項目 | 値 |
|---|---|
| 最新 `main` HEAD | `b58228c0`（B-273 統合後・B-245b Slice 4 統合後） |
| 本 worktree | `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b272-actionbar-arbiter` |
| ブランチ | `feat/b272-actionbar-arbiter` |
| レーン登録 | `ses_d743adcafffej0wUBxywdtZ6Ff`（modules=`fugu-core-api,fugu-core-plugin,fugu-combat,fugu-cooking,fugu-raid,fugu-potions,fugu-lounge,fugu-fishing,fugu-gacha,fugu-rpg,fugu-player-ux,fugu-market,fugu-auction,fugu-mob-bridge,distribution,docs`） |
| ベース差分 | **取り込み済み**: 2026-12-19 に `main` `b58228c0` を取り込み（マージ `a000a4ab`）。対象モジュールの main 変更は `fugu-fishing` のみ（B-245b Slice 4）。取り込み後の再棚卸しでも `sendActionBar(` は **323 呼び出し / 55 ファイル**で不変。`FishingListener.java` は最新 main 基準で置換する |
| `main` の `sendActionBar(` 集計（最新） | **323 呼び出し / 55 ファイル**（対象 13 モジュール、`src/main/java`） |
| `check-main-clean` | **false**（dirtyCount=5・すべて他レーン生成物: `docs/batches/B-260-...md` 変更、`docs/audits/2026-12-19-B-260-villager-headbang-investigation.md`、`docs/audits/2026-12-19-commander-repo-analysis-design-memo.md`、`docs/audits/2026-12-19-jinarashi-recheck/`、`distribution/spikes/cooking-models/__pycache__/`）→ 触らない |

---

## 3. 重複レーンと調整（Dot 条件: 重複レーン調整の記録）

2026-12-19 11:55 JST の `fugu-coord.ps1 status`: 稼働レーン 12 件（うち STALE 1 件）。本レーンとモジュールが重複する稼働中レーンは以下:

| レーン | ブランチ | 重複モジュール |
|---|---|---|
| `ses_d76b85cb5ffeK1yb0Qj1burzCp` | `feat/b257-raid-boundary-protection` | `fugu-combat`, `fugu-potions`, `fugu-player-ux`, `fugu-fishing`, `fugu-auction`, `fugu-rpg`, `fugu-mob-bridge`（＋ command-hub, trade, bags, crafting） |
| `ses_d76b1186effe0wZKjSHOzXnzy5` | `feat/b251-refining-unlock` | `fugu-core-api`, `fugu-core-plugin`, `fugu-cooking`, `fugu-potions`, `fugu-rpg`（＋ life, crafting） |
| `ses_d7440dce5ffezgR7753Igm09mv` | `feat/b271-p0-data-preservation` | `fugu-cooking`, `fugu-potions`, `fugu-rpg`, `fugu-raid`, `fugu-player-ux`（＋ bags） |
| その他 | b221-g2b / b260 / b268 / b269 / b270-tv-showcase / b271-chat-button-icons / b269-kantalab-web3d | `distribution` / `docs` のみ（本体モジュール重複なし） |

### 調整案

- **案 A（推奨・待機）**: 上記 3 レーン（b257 / b251 / b271）が `main` へ統合されてから、B-272 の L0（`fugu-core-api`・`fugu-core-plugin`）→ L1〜L6 に着手する。特に L0 は b251 と、移行の大半は b257・b271 と重複するため、同一モジュールの同時編集・マージ衝突を避ける。
- **案 B（先行着手）**: ユーザーが他レーンと順序調整したうえで B-272 を先行させる場合、最初に重複のないモジュールだけ着手できるのは `fugu-lounge`・`fugu-market`・`fugu-gacha` だが、いずれも L0 の API に依存するため、L0（b251 と重複）を先に済ませる調整が必須。
- 現時点の記録: **重複解消は未了**。案 A を推奨したが、**2026-12-19 ユーザー回答で案 B（調整して今から先行）を確定**。
- **案 B 確定内容（2026-12-19）**:
  - b257 / b251 / b271 は引き続き稼働中。`harness_bus` に該当レーンの peer が見当たらないため、直接連絡ではなく本台帳の先行記録を調整記録とする。
  - B-272 は各重複ファイルへの変更を **`sendActionBar` 呼び出しの `ActionBarOutbox`／互換境界置換・import 追加・空送信 2 件削除**（＋L0 の `fugu-core-api` 新規パッケージと `fugu-core-plugin` の配線・コマンド・`plugin.yml`）に限定し、他レーンの新機能ロジックには触れない。
  - `fugu-core-plugin`（`FuguCorePlugin.java`・`plugin.yml`）は b251 と重複するため、L0 完了後に `git diff main...feat/b272-actionbar-arbiter` を台帳として記録し、統合時に他レーン側の差分と競合しないよう最小差分を維持する。
  - `fugu-fishing` は最新 `main`（B-245b Slice 4）を取り込んでから再棚卸しする。
  - 統合は別承認。統合時に他レーンの先着変更があれば、B-272 側の置換を再適用してコンフリクトを解消する。

---

## 4. 個別変更パス台帳

### 4.1 新規: `fugu-core-api`（パッケージ `dev.fugu.api.actionbar`）

| パス | 役割 |
|---|---|
| `fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarPublishResult.java` | enum `ACCEPTED`, `NOT_SENT`, `UNKNOWN`（publisher の送信結果） |
| `fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarPublisher.java` | functional interface `ActionBarPublishResult publish(SessionRef session, Component text)` |
| `fugu-core-api/src/main/java/dev/fugu/api/actionbar/SessionRef.java` | 現在接続参照（`UUID playerId`, `long loginGeneration` 等。Core が採番） |
| `fugu-core-api/src/main/java/dev/fugu/api/actionbar/LeaseToken.java` | 不透明トークン（所有者・接続・提供世代に束縛。表示用 ID と操作トークンを同一視しない） |
| `fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarStatus.java` | record: `State`（`ACTIVE` / `NONE` / `UNAVAILABLE`）, `owner`, `leaseId`, `remainingMs` |
| `fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarService.java` | interface（§4.4 のシグネチャ） |
| `fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarArbiter.java` | 仲裁実装（メインスレッド専用・単調時計注入・状態遷移） |
| `fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarOutbox.java` | Bukkit static ヘルパー（正規サービス検証・SessionRef 解決・Player 再検査） |
| `fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarProviderVerifier.java` | 正規 FuguCore 提供元・登録インスタンス・enable 世代の照合 |
| `fugu-core-api/src/main/java/dev/fugu/api/actionbar/ActionBarSessionResolver.java` | 追加 SPI（パトロール A P3 記録）: `Player → SessionRef` 解決・受理中・enable 世代の橋渡し。正規提供元が実装必須（`ActionBarProviderVerifier` が検証） |

### 4.2 変更・新規: `fugu-core-api` / `fugu-core-plugin`

| パス | 種別 | 内容 |
|---|---|---|
| `fugu-core-api/build.gradle.kts` | 変更 | `compileOnly(libs.paper.api)`・`testImplementation(libs.paper.api)` 追加 |
| `fugu-core-api/src/test/java/dev/fugu/api/actionbar/ActionBarArbiterTest.java` | 新規 | 受理・拒否・期限・世代・トークン・空送信・UNKNOWN 等（設計メモ §7.1） |
| `fugu-core-api/src/test/java/dev/fugu/api/actionbar/ActionBarOutboxTest.java` | 新規 | 正規サービス・未登録・提供元異常・フォールバック禁止の検証 |
| `fugu-core-plugin/src/main/java/dev/fugu/paper/actionbar/PaperActionBarService.java` | 新規 | 単一 publisher 実装（対象 Player 実体・世代・期限・所有確認をメインスレッドで直列処理） |
| `fugu-core-plugin/src/main/java/dev/fugu/paper/actionbar/ActionBarServiceRegistrar.java` | 新規 | 正規登録／自分の登録だけ解除 |
| `fugu-core-plugin/src/main/java/dev/fugu/paper/actionbar/ActionBarQuitListener.java` | 新規 | `PlayerQuitEvent` で離脱した接続世代だけ `clear` |
| `fugu-core-plugin/src/main/java/dev/fugu/paper/actionbar/ActionBarConnectionTracker.java` | 新規 | ログイン／退出世代と `SessionRef` の採番・現在接続の解決 |
| `fugu-core-plugin/src/main/java/dev/fugu/paper/FuguCorePlugin.java` | 変更 | onEnable 登録・onDisable 解除順序、`/fugu actionbar status` の `case "actionbar"` |
| `fugu-core-plugin/src/main/resources/plugin.yml` | 変更 | `fugu` usage に `actionbar` 追加、`fugu.actionbar.status`（default: op）追加 |
| `fugu-core-plugin/src/test/java/dev/fugu/paper/actionbar/PaperActionBarServiceTest.java` | 新規 | publisher 委譲・未接続・世代違い・UNKNOWN |
| `fugu-core-plugin/src/test/java/dev/fugu/paper/actionbar/FuguActionBarCommandTest.java` | 新規 | 権限・出力（有効／仲裁上の所有なし／確認不可）・オンライン/オフライン・コンソール |
| `fugu-core-plugin/src/test/java/dev/fugu/paper/actionbar/ActionBarServiceRegistrarTest.java` | 新規 | 登録/解除・重複/異常拒否・退出世代分離 |

### 4.3 任意依存 4 モジュールの互換境界（Core 非配置構成専用・所有証明から除外）

対象（`plugin.yml` で FuguCore が `softdepend`）: `fugu-raid`, `fugu-potions`, `fugu-lounge`, `fugu-mob-bridge`。

| パス | 種別 | 役割 |
|---|---|---|
| `fugu-raid/src/main/java/dev/fugu/raid/actionbar/RaidActionBarCompat.java` | 新規 | 既存 one-shot の唯一の入口（`show(owner, player, component)` のみ。lease API なし） |
| `fugu-potions/src/main/java/dev/fugu/potions/actionbar/PotionsActionBarCompat.java` | 新規 | 同上 |
| `fugu-lounge/src/main/java/dev/fugu/lounge/actionbar/LoungeActionBarCompat.java` | 新規 | 同上 |
| `fugu-mob-bridge/src/main/java/dev/fugu/mob/actionbar/MobActionBarCompat.java` | 新規 | 同上 |
| 上記 4 モジュールの `src/test/java/.../actionbar/*CompatTest.java` | 新規 | Core 非配置=直接 one-shot 1 回、Core 配置済み正規=仲裁委譲、Core 配置済み未登録/異常=送信なし |

動作契約:
- `Bukkit.getPluginManager().getPlugin("FuguCore") == null`（Core 非配置）のときだけ、空でない Component を既存どおり 1 回 `player.sendActionBar(component)` する。Core API クラスをクラスロードしない。
- Core が配置されている場合は遅延ロードした別クラス（`ActionBarOutbox` 参照）へ委譲する。Core が停止・未登録・旧版・正規提供元不一致・例外のときは互換側へ落とさず送信しない（結果不明の所有報告もしない）。
- 所有報告・`acquire`/`renew`/`release`/`status` は互換境界に設けない。
- この 4 モジュールの 108 呼び出しのうち、107 を互換境界経由に置換し 1（DartManager）を削除する。

### 4.4 API 契約（正確なシグネチャ）

```java
// dev.fugu.api.actionbar.ActionBarService
Optional<LeaseToken> show(String owner, SessionRef session, Component text, long ttlMs);
Optional<LeaseToken> acquire(String owner, SessionRef session, Component firstText, long ttlMs);
boolean renew(SessionRef session, LeaseToken lease, Component text);
void release(SessionRef session, LeaseToken lease);
void clear(SessionRef session);            // Core 内部の退出・無効化用
ActionBarStatus status(SessionRef session);
```
- 定数: 既定 2,000ms、最小 100ms、最大 15,000ms（clamp）。
- `show`/`acquire`: 非空の初回送信を publisher が `ACCEPTED` したときのみ新リース確定（後勝ち）。空・空白のみは無視。`NOT_SENT` は既存リース維持、`UNKNOWN` は `UNAVAILABLE`（自動再送なし）。
- `renew`: 接続・提供世代・トークンが現在所有と一致し、期限内で非空送信が `ACCEPTED` のときのみ true。成功時は記憶した clamp 済み TTL で期限更新（絶対表示上限は伸ばさない）。
- `release`: 提供世代・接続・トークン一致時のみ除去（空送信なし）。
- `clear`: 離脱した接続世代にのみ適用（再接続を消さない）。disable 時は受理停止後に全リース無効化。
- メインスレッド専用。メイン外呼び出しは送らず失敗。
- `ActionBarOutbox`（Bukkit 側）: `show(owner, Player, Component)`（2,000ms）、`show(..., long ttlMs)`、`acquire(owner, Player, firstText, ttlMs)`、`renew(Player, LeaseToken, Component)`、`release(Player, LeaseToken)`、`status(Player)`。正規サービスが確認できない場合は送らない（直接送信フォールバックは持たない）。
- 管理コマンド出力: 有効 `[ActionBar] 仲裁所有者: <owner> / リース: <leaseId> / 残り <ms>ms（有効）` ／ `[ActionBar] 仲裁上の所有なし` ／ `[ActionBar] 仲裁状態を確認できません`。画面の表示状態は断定しない。
- 実装補足（パトロール P3 記録）: `SessionRef` は `(UUID playerId, long loginGeneration, long enableGeneration)`。`ActionBarSessionResolver` は正規提供元が実装必須の追加 SPI。`ActionBarArbiter` の 2 引数コンストラクタはテスト用足場（本番は `PaperActionBarService` が 4 引数形を使用）。

### 4.5 移行ファイル台帳（55 ファイル・323 呼び出し = 321 置換 + 2 削除）

固定ベース `d6558d8a` 集計。着工時に最新 `main` 取り込み後、同一手順で再棚卸しする。

| モジュール | ファイル数 | 呼び出し数 | 方式 |
|---|---:|---:|---|
| `fugu-combat` | 11 | 91 | `ActionBarOutbox.show("FuguCombat", ...)` |
| `fugu-cooking` | 7 | 89 | `ActionBarOutbox.show("FuguCooking", ...)` |
| `fugu-core-plugin` | 2 | 2 | `ActionBarOutbox.show("FuguCore", ...)`（L0 が担当） |
| `fugu-fishing` | 4 | 14 | `ActionBarOutbox.show("FuguFishing", ...)`（最新 main 差分を再確認） |
| `fugu-gacha` | 5 | 7 | `ActionBarOutbox.show("FuguGacha", ...)` |
| `fugu-player-ux` | 2 | 4 | `ActionBarOutbox.show("FuguPlayerUx", ...)` |
| `fugu-market` | 2 | 2 | `ActionBarOutbox.show("FuguMarket", ...)` |
| `fugu-auction` | 1 | 1 | `ActionBarOutbox.show("FuguAuction", ...)` |
| `fugu-rpg` | 3 | 5（4 置換＋1 削除） | `ActionBarOutbox.show("FuguRpg", ...)`／`HuntHud.java:46` の空送信を削除 |
| `fugu-raid` | 9 | 42 | 互換境界 `RaidActionBarCompat.show("FuguRaid", ...)` |
| `fugu-potions` | 4 | 41 | 互換境界 `PotionsActionBarCompat.show("FuguPotions", ...)` |
| `fugu-lounge` | 4 | 24（23 置換＋1 削除） | 互換境界 `LoungeActionBarCompat.show("FuguLounge", ...)`／`DartManager.java:914` の空送信を削除 |
| `fugu-mob-bridge` | 1 | 1 | 互換境界 `MobActionBarCompat.show("FuguMobBridge", ...)` |
| **合計** | **55** | **323（321 置換＋2 削除）** | 直接 Outbox: 214 置換＋1 削除／互換境界: 107 置換＋1 削除 |

<details><summary>ファイル別一覧（55 ファイル・呼び出し数）</summary>

```text
fugu-auction/src/main/java/dev/fugu/auction/AuctionService.java (1)
fugu-combat/src/main/java/dev/fugu/combat/AssassinSkillExecutor.java (12)
fugu-combat/src/main/java/dev/fugu/combat/CombatCompanionBridge.java (1)
fugu-combat/src/main/java/dev/fugu/combat/CombatHud.java (1)
fugu-combat/src/main/java/dev/fugu/combat/CombatModeService.java (11)
fugu-combat/src/main/java/dev/fugu/combat/ComboMacroService.java (4)
fugu-combat/src/main/java/dev/fugu/combat/ElementalReactionService.java (1)
fugu-combat/src/main/java/dev/fugu/combat/MageSkillExecutor.java (10)
fugu-combat/src/main/java/dev/fugu/combat/NecromancerSkillExecutor.java (12)
fugu-combat/src/main/java/dev/fugu/combat/PriestSkillExecutor.java (9)
fugu-combat/src/main/java/dev/fugu/combat/SkillService.java (20)
fugu-combat/src/main/java/dev/fugu/combat/WarriorSkillExecutor.java (10)
fugu-cooking/src/main/java/dev/fugu/cooking/buff/DishConsumeListener.java (2)
fugu-cooking/src/main/java/dev/fugu/cooking/farming/CropManager.java (5)
fugu-cooking/src/main/java/dev/fugu/cooking/gui/CookingTexts.java (1)
fugu-cooking/src/main/java/dev/fugu/cooking/station/CauldronCookingManager.java (17)
fugu-cooking/src/main/java/dev/fugu/cooking/station/KitchenStationManager.java (35)
fugu-cooking/src/main/java/dev/fugu/cooking/station/SkilletCookingManager.java (21)
fugu-cooking/src/main/java/dev/fugu/cooking/station/StationListener.java (8)
fugu-core-plugin/src/main/java/dev/fugu/paper/companion/CompanionHudPublisher.java (1)
fugu-core-plugin/src/main/java/dev/fugu/paper/protect/BossSoulbindGuardListener.java (1)
fugu-fishing/src/main/java/dev/fugu/fishing/FishingListener.java (4)
fugu-fishing/src/main/java/dev/fugu/fishing/LavaFishingService.java (3)
fugu-fishing/src/main/java/dev/fugu/fishing/NaburaService.java (1)
fugu-fishing/src/main/java/dev/fugu/fishing/PullMinigameService.java (6)
fugu-gacha/src/main/java/dev/fugu/gacha/CasinoJuice.java (2)
fugu-gacha/src/main/java/dev/fugu/gacha/CrashService.java (1)
fugu-gacha/src/main/java/dev/fugu/gacha/GachaPullService.java (1)
fugu-gacha/src/main/java/dev/fugu/gacha/SlotFx.java (1)
fugu-gacha/src/main/java/dev/fugu/gacha/SlotMachineManager.java (2)
fugu-lounge/src/main/java/dev/fugu/lounge/billiards/BilliardManager.java (10)
fugu-lounge/src/main/java/dev/fugu/lounge/blackjack/BlackjackManager.java (2)
fugu-lounge/src/main/java/dev/fugu/lounge/darts/DartManager.java (4: 3置換+1削除)
fugu-lounge/src/main/java/dev/fugu/lounge/roulette/RouletteManager.java (8)
fugu-market/src/main/java/dev/fugu/market/MarketBoardManager.java (1)
fugu-market/src/main/java/dev/fugu/market/MarketBroker.java (1)
fugu-mob-bridge/src/main/java/dev/fugu/mob/CrazyPackSpawner.java (1)
fugu-player-ux/src/main/java/dev/fugu/playerux/PetCompanionBridge.java (3)
fugu-player-ux/src/main/java/dev/fugu/playerux/PetRpgService.java (1)
fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronListener.java (4)
fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java (32)
fugu-potions/src/main/java/dev/fugu/potions/PotionService.java (1)
fugu-potions/src/main/java/dev/fugu/potions/PotionSpecialEffects.java (4)
fugu-raid/src/main/java/dev/fugu/raid/RaidBossService.java (8)
fugu-raid/src/main/java/dev/fugu/raid/RaidDownedService.java (3)
fugu-raid/src/main/java/dev/fugu/raid/RaidEncounterService.java (2)
fugu-raid/src/main/java/dev/fugu/raid/RaidExtractedItemGuardListener.java (1)
fugu-raid/src/main/java/dev/fugu/raid/RaidGimmickService.java (4)
fugu-raid/src/main/java/dev/fugu/raid/RaidLiftService.java (7)
fugu-raid/src/main/java/dev/fugu/raid/RaidMobService.java (1)
fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java (6)
fugu-raid/src/main/java/dev/fugu/raid/RaidTacticalListener.java (10)
fugu-rpg/src/main/java/dev/fugu/rpg/AttackEffectListener.java (1)
fugu-rpg/src/main/java/dev/fugu/rpg/hunt/HuntBossKit.java (1)
fugu-rpg/src/main/java/dev/fugu/rpg/hunt/HuntHud.java (3: 2置換+1削除 at L46)
```

</details>

**統合追補（2026-12-19 main 取り込み `17073a3f`）**: main 側で追加されたアクションバー送信 6 件を追加移行した。`fugu-cooking` 2 件（`StationListener` の B-268 ボス料理ロック/精製残渣警告 → `ActionBarOutbox.show("FuguCooking", ...)`）、`fugu-potions` 3 件（`AlchemyCauldronManager` のボス錬金解放/設置不可 → `PotionsActionBarCompat.show("FuguPotions", ...)`）、`fugu-crafting` 1 件（`BossToolCraftListener.notifyLocked` → `ActionBarOutbox.show("FuguCrafting", ...)`）。`FuguCrafting` は main 追加の新規送信元で 14 番目の owner（Core 任意依存 softdepend・直接 `ActionBarOutbox` 方式、`catch (RuntimeException | LinkageError)` で Core API 不在時も fail-closed 維持）。マージ後の直接送信は `PaperActionBarService`＋任意依存 4 モジュールの `*ActionBarCompat` の計 5 箇所のみ。

### 4.6 既存テスト・検証ファイル

| パス | 内容 |
|---|---|
| `fugu-combat/src/test/.../ComboMacroTest.java`, `Phase2IntegrationTest.java`, `SoulListenerRaidTest.java` | 観測境界を注入し、正規サービス相当で非空 Component の回数・内容を検証（実行時迂回を追加しない） |
| `fugu-lounge/src/test/.../BlackjackWorldInteractionTest.java`, `.../RouletteWorldInteractionTest.java` | 同上 |
| `fugu-raid/src/test/.../RaidExtractedItemGuardListenerTest.java`, `RaidLiftServiceTest.java`, `RaidRunServiceL6Test.java` | 同上（互換境界の Core 非配置/配置済みを別ケースで） |
| `fugu-core-api/src/test/...`, `fugu-core-plugin/src/test/...` | §4.2 の新規テスト |
| `distribution/live-test/scenarios/b272-actionbar-arbiter.mjs` | 新規ライブシナリオ（§5） |
| `distribution/live-test/overlays/b272-actionbar-arbiter.yml` | 新規 overlay（必要時・固定検証設定のみ） |
| `docs/audits/2026-12-19-B-272-verification.md` ほか | 検証記録・パトロール・証跡（実装後） |

---

## 5. 検証方法（別承認ごとに実施）

1. **単体・ビルド（着工承認後）**: `fugu-core-api`・`fugu-core-plugin`・送信元 13 モジュール（core-plugin 含む）の全テスト。`ActionBarArbiterTest` 等で設計メモ §7.1 の行列（受理/未受理/UNKNOWN、接続・世代・トークン、期限境界、空送信、メイン外、退出遅延、正規提供元・重複・別提供元）。JAR 同一性: `FuguCore.jar` のみが `dev/fugu/api/actionbar/*` を提供し、移行プラグインに複製がないこと。固定 HEAD の 323 = 321 置換 + 2 削除の対応付け。
2. **独立パトロール 4 体**（ember×3＋Savant×1・並列）: A 仲裁・Outbox／B Core 配線・管理コマンド／C 移行 A（combat/cooking/raid）／D 移行 B＋シナリオ。P0/P1 修正→再パトロール全員 `P0=0/P1=0`。
3. **2-Bot ライブ検証（別承認）**: `b272-actionbar-arbiter` で同一受け手 Bot に A/B 所有者の one-shot 送信を順次実行し、管理コマンドの受理順・所有者切替・残り時間・旧トークンの renew/release 無効・空送信 0・相手 Bot 非表示を送信記録と併せて確認。取消・再接続・提供元停止・世代違いは別ケース。最終受理の期限を基準に所有なしを確認。既存回帰 1 本も 2 回連続。検証前後の設定・権限・ファイルを目録で復元確認。→ **2026-12-19 実施済み PASS**: `b272-actionbar-arbiter` 2 回連続 PASS（9/9 ステップ、空パケット 0・Bot2 パケット 0・A→B 後勝ち・リース ID 変化・期限内・期限切れ後 NONE・権限/コンソール/オフライン・スクショ取得）、既存回帰 `b173-raid-abyss-events` 2 回連続 PASS（5/5 ステップ）。`slot-3` 使用、終了後 JAR 13 本を事前ハッシュへ復元・`server.properties`/`ops.json` バイト一致確認・lease 解放済み。
3b. **Core 非配置構成スモーク（2026-12-19 実施・結果 FAIL＝1/4 実証）**: パトロール D-2 の指摘に対応。`FuguCore.jar` を配置しない隔離 ephemeral（`%LOCALAPPDATA%\Temp\opencode\b272-core-absent-smoke`、準備時は対象 4 JAR のみ・実行中は live-test が Via 2 JAR を一時追加し終了時削除、ports 1127/25579、終了後削除）で `b272-core-absent-smoke` を実行。**FuguRaid のみ enable 成功＋直接 one-shot の非空アクションバー 10 件（空 0）を実証**。FuguPotions は `dev.fugu.api.trader.TraderEquipmentProvider` 不在で enable 失敗、FuguLounge は `dev.fugu.contracts.ids.AccountId` 不在で enable 失敗、FuguMobBridge は enable するも `CrazyPackSpawner` が `dev.fugu.api.difficulty.ServerDayQuery` 不在で例外となり表示 0 件。いずれも B-272 以前からの非アクションバー Core API/Contracts 依存（設計メモ §2.2 の想定内）で、B-272 変更に起因しない。**「Core 非配置構成で 4 モジュール動作」とは記録しない**（1/4 実証、3/4 は既存依存で不可）。設計メモ §7.1 の検証項目「Core 非配置で任意依存 4 本がロードでき」は未達。3 モジュールの Compat 直接経路は各モジュールの Compat 単体テスト（seam 強制）・静的検査で検証済み。詳細: `docs/audits/2026-12-19-B-272-core-absent-smoke-report.md`。
4. **実クライアント（別承認）**: 既存代表シナリオ回帰 2 回連続＋専用受け手の画面で A→B と自然フェードを連続フレーム／録画で確認。管理出力スクショはサーバー証跡。独立 Visual QA。→ **2026-12-19 実施済み PASS**: 専用 `b272-actionbar` 2 回連続 PASS（各 8 枚撮影、`quickPetSent=true`、COMPANION_GATE 検証済み。Run1 は連続フレーム 166 枚から 5.8 秒アニメーション WebP＋コンタクトシート生成）、既存代表 `raid-reborn` 2 回連続 PASS（各 12 ステップ・10 枚）。独立 Visual QA（`gemini-4-neon-high`）PASS（P0=0/P1=0/P2=0/P3=2）。詳細: `docs/audits/2026-12-19-B-272-visual-qa.md`・`docs/audits/2026-12-19-B-272-evidence/`。
5. **統合・CLOSED・B-270 再監査／着工**: それぞれ別承認。本台帳・隔離検証 PASS は B-270 を解除しない。→ 未実施（別承認待ち）。

---

## 6. 着工前チェック（未了項目）

- [x] ユーザー（所有者）の着工承認（対象 HEAD・修正版 2 SHA・本台帳の変更パス）— 2026-12-19 案 B で確定
- [x] 重複レーン調整の確定（案 B: 最小差分で先行・統合時に順次調整）
- [x] 最新 `main`（`b58228c0`）を取り込み、コンフリクト解消・差分再棚卸し（マージ `a000a4ab`・323/55 不変）
- [ ] L0 実装 → 単体・ビルド → L1〜L6 並列実装 → 統合テスト
- [ ] 検証枠・実行・復元は別承認、実クライアントは別承認、統合・CLOSED・B-270 は別承認

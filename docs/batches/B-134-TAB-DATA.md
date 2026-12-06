# B-134 TAB DATA — サーバーTABのデータ公開・プライバシー・索引

状態: **実装済み・独立再検証済み（2026-11-16、未CLOSED）。CoreのTAB一式（§15.1a）/ FuguRpg（§15.2a）/ Combat（§15.2b）/ DiscordHub（§15.3）/ DistributionのTAB seed・差分/適用スクリプト・静的検証（§15.4）まで実装・単体または静的PASS。使い捨て実機TAB/PAPIは同一jarで2回連続PASS（§15.7）。実Targetのstage・本番・コミットは未実施。`fugutab` identifierとTABコマンドはCoreが所有し、独立`fugu-tab`モジュールはまだ作っていない。**  
前提: B-131は実機検証中で未CLOSED（別件継続）。B-132 / B-133はCLOSED済み。  
親: `plans/03-PLAYER-UX.md`（座標・TAB/Discord状態）、`plans/01-DISCORD-HUB.md`（TAB 6.1.0・presence）、`plans/10-OPEN-QUESTIONS.md` D-044 / D-048。  
対象決定: **D-044**（TAB座標/Discord状態）、**D-042**（Discord TAB/presence）。通貨上限はB-136の**D-048**。  
関連: [B-135](B-135-TAB-INTERACTION.md) / [B-136](B-136-PAY.md)

> **前提**: 通常の行placeholderは **`%fugutab_row%` / `%fugutab_row_*%`**（B-134-0の実測で、行の `player` は対象者）。**relational placeholderは実装していない**。必要になった場合だけ別スパイクで検証し、v1の前提にしない。

---

## 1. ゴール

1. 外部 **TAB 6.1.0 + PlaceholderAPI** の server-side TAB に、MCオンラインの通常一覧を出す。Companion未導入・旧clientでも普通のプレイヤー一覧を維持する。
2. 行に **名前 / Discord状態 / 戦闘職 / Jobs略式 / 公開現在地 / 共同状態 / VC / AFK** を出す。詳細（cash・生涯XP）は hover 時に **UUIDで1人だけ** 照会する。
3. **公開範囲をサーバーで決める**。cash・生涯XPは既定で公開、本人が個別に opt-out。非公開値は snapshot / detail / client payload に**入れない**（文字だけ隠す実装にしない）。
4. 座標は **public / approximate100 / hidden**。spectator・vanish・private world・OP invisible を漏らさない。
5. **Discord presence opt-out は Discord Hub を正本**、**座標設定は Core を正本**にする。TAB snapshot は read-only の表示キャッシュであり、正本にしない。
6. **オフライン検索**を、新しい **last seen / UUID 索引**で安全に行う。`playerdata` を読まない。索引に無い過去のIDは検索できない（当てにしない）。
7. 代表Jobsは**本人が1つ選び**、一覧は**その略名＋他件数**。取得不可は`?`、未加入は`—`。同名略名は付けない。戦闘職Lvなど存在しない値は作らない。
8. **VC中**と**Minecraft AFK**を別々に出す。AFKは無操作5分。活動は移動・ブロック操作・アイテム使用・インベントリ操作・攻撃/被攻撃・チャット/コマンド実行等の**明示操作**。TABを開くだけではAFK復帰にしない。Discord idleをAFKに流用しない。未取得は「未定」で、VC外と誤解させない。AFKも閲覧制御する。
9. 新規 PAPI identifier は **`fugutab`**。難易度用の `fugu` は使わない。`%sync%` 相当の同期評価を使わず、非同期placeholderは **main thread snapshot** だけ読む。
10. 既存 `groups.yml` を stage が上書きしない制約を守り、seed と現行の差分・適用・backup を安全に行う手順を用意する。

## 2. 非ゴール

- **Companion / client protocol の変更**（mod version、handshake `0.1.0`、`fugu:media_offer` / `fugu:media_config` v1、必須feature）。B-134はserver-only。
- **party / 共闘の新機構**。共同状態は既存の公開情報（同じワールド等）の範囲に限定する。
- **net worth / 装備資産 / 銀行残高**。cashのみ。leaderboardの新設もしない。
- **戦闘職のLv**。Combatに存在しない値を表示しない。クラス名だけ。
- **TAB 6.1.0のversion変更**、TABのlayout全面デザイン、header/footerの新デザイン。
- **本番配備**、本番 `plugins/TAB/groups.yml` の自動書換え、本番configの読取り・変更。
- **既存 `playerdata` / `bags.yml` / 実DBのコピー・参照**。
- 管理者用の座標peek、party座標、チャット座標共有の仕様変更。
- デザイン最終文言（`docs/design/` を直接触らない。既存モックに沿った仮文言のみ。色・アニメーション追加は非ゴール）。

## 3. ロックした判断

### 3.1 ユーザー決定（変更禁止）

| # | 判断 |
|---|---|
| L-1 | 通常一覧は **server-side TAB 6.1.0 + PAPI**。Companion未導入・旧clientでも普通一覧を維持。 |
| L-2 | 詳細の **cash と生涯XPは既定で両方公開**。本人が**個別にopt-out**できる。非公開値はサーバーでマスクし、clientへ送らない。 |
| L-3 | 座標は **public / approximate（100 block）/ hidden**。spectator / vanish / private world / OP invisible を正しく隠す。 |
| L-4 | **Discord presence opt-out は Discord Hub が正本**。**座標設定は Core が正本**。TAB snapshot は read-only。 |
| L-5 | オフライン検索は **新しい last seen / UUID 索引**。`playerdata` を読まない。索引は**新機能導入後に参加したプレイヤーだけ**登録し、過去分のbackfillをしない。索引に無いIDは検索・送金の対象にしない。 |
| L-6 | 代表Jobsは**1つ**。一覧は**略名＋他件数**。取得不可は`?`、未加入は`—`。同名略名を付けない。存在しない戦闘職Lvを作らない。 |
| L-7 | **VC中**と**Minecraft AFK**は別。AFKは**無操作5分**。活動は明示操作のみ（移動・ブロック操作・アイテム使用・インベントリ操作・攻撃/被攻撃・チャット/コマンド等）。TABを開くだけでは復帰しない。Discord idleをAFKに使わない。未取得は「未定」。AFKも閲覧制御。 |
| L-8 | identifierは **`fugutab`**。`fugu`（難易度）を使わない。`%sync%` を使わない。 |
| L-9 | stageは既存 `plugins/TAB/groups.yml` を**上書きしない**。適用は差分確認＋backup＋明示操作。 |

### 3.2 この計画でロックした技術判断

| # | 判断 | 理由 |
|---|---|---|
| T-1 | PAPIの行placeholderは **通常 `%fugutab_row%` / `%fugutab_row_*%`** を使う（B-134-0実測: 行の `player` は対象者）。relationalはv1非対象。 | 行でviewer依存は `coop`（U-1、非表示）だけ。relationalはasyncで、v1に必要な情報が無い。 |
| T-2 | PAPI `onPlaceholderRequest` は **不変snapshotのMap**だけ読む。`Bukkit.getPlayer` / `getLocation` / `getInventory` / `isOnline` を呼ばない。 | TAB/PAPIは非同期。Bukkit専用APIを直接呼ぶとスレッド違反・フリーズ。 |
| T-3 | snapshotは **main threadで1秒周期**に作り、`AtomicReference`で差し替える。 | read-only表示用。古い値はTTL超で「未定」または非公開。 |
| T-4 | 非公開値は `TabRow` / `TabDetail` に**値を持たせない**（`HIDDEN` と理由だけ）。 | clientへ送って文字だけ隠す実装を禁止。 |
| T-5 | 不明は `UNKNOWN` → 表示「未定」。**VC外 / 活動中 / Jobs未加入と混同しない**。Jobs取得不可は`?`、未加入は`—`。 | 誤解を防ぐ。 |
| T-6 | spectator / vanish / OP invisible は、通常viewerの一覧から**行ごと除外**。`fugu.tab.see-vanished`（既定op）だけ例外。 | 位置・存在を漏らさない。 |
| T-7 | **custom worldは既定で全部HIDDEN**。通常Environment（NORMAL）でも、管理者が`coords-visible-worlds`に明示したworldだけ座標を出す。 | 建築場所・管理ワールドを守る。本番設定の追加は別作業。 |
| T-8 | AFKは **移動・ブロック操作・アイテム使用・インベントリ操作・攻撃/被攻撃・チャット・コマンド・interact** を活動とし、**無操作5分**でAFK。TABを開くだけ、過去状態からの推測、受動効果、サーバーtickは活動にしない。 | 明示操作だけで判定し、AFK偽装・誤判定を避ける。 |

## 4. 残るユーザー決定（実装前に確認）

**残るユーザー決定は「共同状態」の定義だけ。** それ以外は決定済み。

| # | 状態 | 内容 |
|---|---|---|
| U-1 | **未確定** | 「共同状態」の定義。今回は**同じワールド**のみを候補とする。同じVC/partyまで含めるかはユーザー確認。party新設は非ゴール。決まるまでTAB行では表示しない（`UNKNOWN`/非表示）。 |
| D-1 | 決定済み | 代表Jobsは**1つ＋他件数**。取得不可`?`、未加入`—`。 |
| D-2 | 決定済み | private worldは**既定で全部HIDDEN**。通常NORMALでも管理者が明示したworldだけ表示。本番設定の追加は別作業。 |
| D-3 | 決定済み | AFK活動は**明示操作のみ**。TABを開くだけ、過去状態からの推測は不可。 |
| D-4 | 決定済み | 索引は**新規参加分のみ**。backfillなし。索引に無い相手は検索・送金不可。 |

## 5. 対象ID・現状

| 対象 | 現状（2026-11-15 読み取り） |
|---|---|
| TAB | `distribution/artifacts/TAB.v6.1.0.jar` を stage が `plugins/TAB.v6.1.0.jar` にコピー。`groups.yml` seedは**存在しないときだけ**コピー（`stage-prod-26.2.ps1:310-321`）。 |
| PAPI | PlaceholderAPI 2.12.3。既存 `FuguCoordsExpansion` は identifier **`fugucoords`**、`onPlaceholderRequest(Player player)` の `player` は **viewer**。既存 `FuguDiscordExpansion` は **`fugudiscord`**、同じくviewer。 |
| `fugu` identifier | `FuguDifficultyExpansion` が **`fugu`** を使用。TAB用に使うと衝突する。 |
| 座標 | `CoordinateShareService` は `PUBLIC / APPROXIMATE / PARTY / HIDDEN`。`CoordinateShareBridge` が Core plugin の `coords-visibility.yml` に永続化。`tabCoordinates(Player)` は spectator/vanish/private world を見ていない。 |
| Discord presence | `PresenceBridge` は ONLINE / IDLE / DND / OFFLINE / UNKNOWN。**VC状態は持っていない**。`/discordstatus toggle` が opt-out の既存入口。 |
| 生涯XP | `LifetimeXpStore` はYAML。`/progress` は文字列を出す。**service公開の読み取りAPIは未整備**。 |
| 戦闘職 | `ClassService` / `PlayerCombatStore`。クラス名はあるが**Lvは無い**。 |
| Jobs | `JobsMembership` が Jobs Reborn をsoft reflectionで読み、**joined名だけ**返す。レベルは未取得。 |
| AFK | RPGの `CatchUpActivity` / `HuntRules` に狭いidle判定があるが、TAB用の全イベントAFKではない。 |
| オフライン索引 | 無い。`FuguVaultEconomy` は `getOfflinePlayerIfCached` を使うが、TAB/送金用のlast seen索引ではない。 |

**計画時の `groups.yml` seed**（6行。B-134-Dで置換済み。§15.4）:
```yaml
_DEFAULT_:
  tabprefix: "&8[&b%fugudiscord_presence%&8] "
  tagprefix: "&8[&b%fugudiscord_presence%&8] "
  customtabname: "%player%"
```
→ これは viewer-scoped の presence を `customtabname` の外に置いており、行ごとのtarget情報を持てない。新seedで置き換えるが、**既存ファイルはstageで上書きしない**。

## 6. アーキテクチャと所有

```text
[Core] 座標visibility / player_directory / cash / 既存CurrencyService / TAB snapshot・PAPI `fugutab`・`/fugu tab`
   │  read-only provider interface
[DiscordHub] Discord presence / VC / opt-out
   │
[RPG] lifetime XP / Jobs summary（JobsBridge経由）
   │
[Combat] class name (Lvなし)
   │
[JobsBridge] job membership / level / 取得不可
        ↓
[TAB 6.1.0] server-side player list（Companion不要）
        ↓
[B-135] Companion Screen（Alt時だけ再描画）
```

### 6.1 所有者

| 所有者 | 持つもの | 持たないもの |
|---|---|---|
| **Core** | 座標visibilityの正本、`player_directory`（UUID / current name / last seen）、cashの読み取り、**TAB snapshot / `fugutab` PAPI / `/fugu tab` コマンド**、V14 migration | Discord/Jobs/XPの知識をCoreが直接持たない（provider interface経由） |
| **DiscordHub** | Discord presence / VC / presence opt-outの正本、read-only `PresenceView` | TAB snapshot、Core DB |
| **RPG** | 生涯XP、Jobs略式のread-only `ProgressView` / `JobsView`（`/progress`文字列を解析しない） | 表示マスク、TAB |
| **Combat** | 戦闘クラス名のread-only `CombatClassView`（Lvなし） | Jobs、XP、TAB |
| **JobsBridge** | Jobs membership / level / `UNAVAILABLE` / `NOT_JOINED` のread-only `JobsView` | 代表選択の永続化（CoreのTAB設定が持つ） |
| **Distribution** | TAB jarのpin、`groups.yml` seed、差分/適用スクリプト、stageのCore jar | 既存groups.ymlの自動上書き |
| **将来の`fugu-tab`** | 作らない。新設する場合のみCoreの`tab-expansion-enabled:false`で`fugutab`の二重登録を回避 | 今の所有権を移さない |

### 6.2 read-only service interface（Core APIに置く）

`fugu-core-api` に、TAB専用ではなく汎用のread-only viewを置く。CoreはDiscordHubを参照しない。

| interface | 返すもの | 実装 |
|---|---|---|
| `TabDirectory` | `lookup(UUID)`, `searchByName(prefix, limit)`, `resolve(nameOrUuid)`（`OK / AMBIGUOUS / NOT_FOUND / UNAVAILABLE`） | Core V14 `PlayerDirectoryCore` |
| `CoordinateView` | `visibility(UUID)`, `snapshot(UUID)`（world表示名 / x,y,z / approx / hidden） | Core（既存`CoordinateShareBridge`のread-only view） |
| `PresenceView` | `discordStatus`, `inVoice`, `optOut`, `unknown`, `updatedAt` | DiscordHub |
| `ProgressView` | `lifetimeXp(UUID)`, `known` | RPG |
| `CombatClassView` | `className(UUID)`, `known`（Lvなし） | Combat |
| `JobsView` | `jobs(UUID)` = list of `(jobName, level)`, `status=OK/UNAVAILABLE/NOT_JOINED` | JobsBridge |

提供者が無い場合、`fugu-tab` は `UNKNOWN/UNAVAILABLE` を出し、**VC外・活動中・未加入と偽らない**。

## 7. データと表示の仕様

### 7.1 `TabRow`（通常一覧・onlineのみ）

| field | 値 | 備考 |
|---|---|---|
| `uuid` | UUID | 行の同一性。名前は表示だけ。 |
| `name` | 現在のMC名 | 索引/表示用。 |
| `discord` | `ONLINE/IDLE/DND/OFFLINE/UNKNOWN/HIDDEN` | opt-outは`HIDDEN`。invisibleはOFFLINE相当。 |
| `vc` | `IN_VOICE/NOT_IN_VOICE/UNKNOWN/HIDDEN` | VC外と未取得を区別。channel名は出さない。 |
| `afk` | `ACTIVE/AFK/UNKNOWN/HIDDEN` | 5分。Discord idleとは別。 |
| `combatClass` | class名 / `NONE` / `UNKNOWN` | Lvなし。 |
| `jobs` | 代表1つの略名 + `+N` / `?` / `—` | 代表は1つ。`?`=取得不可、`—`=未加入。 |
| `coords` | `PUBLIC`(world,x,y,z) / `APPROXIMATE`(100単位) / `HIDDEN` | spectator/vanish/custom worldはHIDDEN/行除外。 |
| `coop` | `SAME_WORLD/NOT_SAME/UNKNOWN` | U-1が決まるまで表示しない（`UNKNOWN`/非表示）。 |
| `updatedAt` | snapshot時刻 | TTL超は動的fieldをUNKNOWN/HIDDEN。 |

**cash / lifetimeXp は `TabRow` に入れない。** 全員分を先読みしない。

### 7.2 `TabDetail`（hoverした1人だけ）

| field | 値 |
|---|---|
| `uuid/name/online/lastSeen` | オフライン検索の結果も含む |
| `discord/vc/afk/combatClass/jobs/coords/coop` | `TabRow` と同じ。HIDDEN/UNKNOWNを維持 |
| `cash` | `PUBLIC(amount)` / `HIDDEN` / `UNKNOWN`（cashのみ。net worthなし） |
| `lifetimeXp` | `PUBLIC(amount)` / `HIDDEN` / `UNKNOWN` |
| `visibility` | cash/xp/afk の公開状態（表示用） |

- 非公開は**値を持たない**。JSON/ログ/クライアントに生値を入れない。
- オフラインの `TabDetail` は `name/lastSeen/uuid` と公開設定だけ。cash/XP/jobs/coordsは出さない（安全側）。
- 詳細の照会は **UUID**。名前から再解決しない（名前変わり・なりすまし対策）。

### 7.3 座標（Coreが正本）

- `PUBLIC`: world表示名 + 座標。**通常Environment（NORMAL）で、かつCoreの`coords-visible-worlds`に管理者が明示したworldだけ**。
- `APPROXIMATE`: 100 block単位。world表示名は出す。許可worldの条件はPUBLICと同じ。
- `HIDDEN`: world名も座標も出さない。**custom worldは既定で全部HIDDEN**。通常NORMALでも許可リスト外はHIDDEN。
- **spectator**: 行を通常一覧から除外。
- **vanish / OP invisible**: 行を除外。判定は **`GameMode.SPECTATOR` と、既知のvanish metadata（`vanished` / `vanish` がtrue）だけ**。`player.isInvisible()` は**使わない**（透明ポーション単独でもtrueになり、通常プレイヤーを誤って隠すため）。metadataを持たない「OP invisible」は判定できないので、vanish製品のmetadataを捏造しない。判定不能は**除外しない**（透明ポーションと同じ扱い）。
- **vanish / spectatorの実体**: 通常viewerには `hidePlayer(plugin,target)` で実体とUUIDリストを隠す（§15.6）。TAB行のマスクと実体非表示は別責務。`fugu.tab.see-vanished`（既定op）のviewerは実体を見られるが、TAB行は全viewerで空のまま。
- **private world / custom world**: 既定は`HIDDEN`。管理者が`coords-visible-worlds`に明示した通常NORMAL worldだけ座標を出す。NETHER/ENDやcustom dimensionは明示対象にしない。world名は内部パスを出さず表示名だけ。本番設定の追加は別作業。
- **teleport直後**: 次のsnapshotでserver現在地。クライアント申告座標は使わない。
- 既存 `%fugucoords_*%` は viewer-scoped のまま残すが、**行には使わない**。行は `%fugutab_row_*%`（通常placeholder。行の `player` は対象者）。`%fugucoords_*%` は header/self 用の非推奨とする。

### 7.4 Jobs

- `JobsBridge` が Jobs Reborn API から joined job と level を読む。取得できない場合は `UNAVAILABLE`（表示`?`）、joinしていない場合は `NOT_JOINED`（表示`—`）。
- 代表Jobsは `fugu-tab` の `tab-preferences.yml` にUUIDで保存。**1つだけ**。選択が無い場合は「レベル降順→名前順」で1つ。
- 一覧は `鉱夫 Lv12 +3` のような**代表1つ＋他件数**。同名略名を付けない。略名が衝突する場合は略名を作らずJob名を出す。**戦闘職Lvは作らない**。
- Jobsが無い/停止中は `?`。空を「未加入（`—`）」と表示しない。

### 7.5 Discord / VC / AFK

- Discord status: `PresenceBridge` の既存TTL。`UNKNOWN` は「未定」。invisibleはOFFLINEとして扱い、見破らない。
- VC: DiscordHubに **`VoiceStateTracker`** を追加。linked MC UUIDごとに `IN_VOICE / NOT_IN_VOICE / UNKNOWN`。channel名・private VC名は保持しない/出さない。opt-out時は `HIDDEN`。
- AFK: `fugu-tab` の `AfkTracker`。joinでACTIVE、T-8の**明示操作**でlastActivity更新、5分でAFK。**TABを開くだけでは復帰しない。過去の状態から現在を推測しない。** Discord `IDLE` は**AFKにしない**。AFK opt-outは `HIDDEN`。トラッカー未初期化は `UNKNOWN`（未定）。
- 表示は `VC中` / `VC外` / `VC未定`、`AFK` / `活動中` / `AFK未定` を区別。**空欄でVC外に見せない。**

### 7.6 オフライン索引（Core V14）

```sql
-- V14__player_directory.sql（案）
CREATE TABLE player_directory (
  player_uuid TEXT PRIMARY KEY,
  current_name TEXT NOT NULL,
  name_lower TEXT NOT NULL,
  first_seen_utc INTEGER NOT NULL,
  last_seen_utc INTEGER NOT NULL,
  updated_utc INTEGER NOT NULL
);
CREATE INDEX idx_player_directory_name ON player_directory(name_lower);
```

- loginで upsert（current_name/last_seen）、quitで last_seen更新。**playerdataは読まない**。**この機能の導入後に参加したプレイヤーだけ**が登録される。
- 検索は `name_lower` の完全一致→前方一致。完全一致が複数UUIDなら `AMBIGUOUS`。**名前から勝手に1人へ寄せない**。
- 索引に無いIDは `NOT_FOUND`。**過去全員のbackfillはしない**（D-4）。既存プレイヤーが索引に無い期間は検索・送金できない。
- 名前変更は current_name を更新。旧名検索は v1 では保証しない（残存リスク）。UUIDは不変。
- `/pay` もこのサービスを使う（B-136）。**索引に無い相手は拒否し、口座を推測で作らない**。オンライン相手でもUUIDと索引を再検証する。

## 8. 対象モジュール / ファイル候補

### 8.1 現行: Core所有（独立`fugu-tab`はまだ作らない）

`fugutab` identifierとTABコマンドは **`fugu-core-plugin/.../tab/`** が所有する。将来 `fugu-tab` を新設する場合だけ、Core側の `tab-expansion-enabled: false` で重複登録を避ける。今は新モジュールを作らない。

| ファイル | 内容 |
|---|---|
| `fugu-core-plugin/.../tab/FuguTabExpansion.java` | identifier **`fugutab`**。`%fugutab_row%` / `%fugutab_row_*%` / `%fugutab_name%`。**通常placeholder**。snapshotのみ読む。relationalはv1非対象 |
| `fugu-core-plugin/.../tab/TabCommand.java` | `/fugu tab status|cash|sources|row|detail|search|rebuild`。B-135の `page`/`trade` もこのクラスに追加する |
| `fugu-core-plugin/.../tab/TabCoreServices.java` | `tabEnabled` / `tab-expansion-enabled` の配線、snapshot・directory・aggregationの組み立て |
| `fugu-core-plugin/.../tab/TabSnapshotService.java` | main thread snapshot（1秒/TTL 5秒） |
| `fugu-core-plugin/.../tab/TabAggregationService.java` | `rowLine` / `rowField` / `detailLine`。rowにcash/XPを入れない |
| `fugu-core-plugin/.../tab/TabPreferences.java` | cash privacy（既存）。AFK/Jobs代表の追加はB-134の残作業 |
| `fugu-core-plugin/.../tab/TabCoordinatePolicy.java` / `TabCoordinatesSource.java` | `coords-visible-worlds`、spectator/vanish/private world |
| `fugu-core-plugin/.../tab/TabDirectoryListener.java` | login/quitで `PlayerDirectoryCore` を更新 |
| `fugu-core-plugin/.../tab/TabProviderRegistry.java` / `TabFieldKind` / `TabWireFormat` | provider集約と `FGT1` 行 |
| `fugu-core-api/.../tab/TabDirectory.java` ほか | 読み取り専用interface。`PlayerDirectoryCore` が実装 |
| `fugu-core-paper/.../player/PlayerDirectoryCore.java` | V14 `player_directory` のupsert/lookup/search |
| 将来の `fugu-tab` | **作らない**。新設する場合のみCoreの `tab-expansion-enabled:false` で `fugutab` の二重登録を避ける |

### 8.2 Core

| ファイル | 内容 |
|---|---|
| `fugu-core-api/.../tab/TabDirectory.java` ほか | 汎用read-only interface |
| `fugu-core-paper/src/main/resources/db/migration/V14__player_directory.sql` | 現行のtable |
| `fugu-core-paper/.../migration/MigrationRunner.java` | **V14まで登録済み**。B-136のV15はその後 |
| `fugu-core-paper/.../player/PlayerDirectoryCore.java` | upsert / lookup / search |
| `fugu-core-plugin/.../FuguCorePlugin.java` | login/quitでdirectory更新、service登録、`CoordinateView`公開 |
| `fugu-core-plugin/.../tab/TabDirectoryListener.java` | login/quitのdirectory更新（現在は`tab-enabled`内。B-136で表示設定から独立させる） |
| `fugu-core-plugin/.../companion/CoordinateShareBridge.java` | read-only viewと `coords-visible-worlds`（保存形式は変えない） |
| `fugu-core-plugin/.../companion/FuguCoordsExpansion.java` | 既存維持。行では非推奨 |

### 8.3 DiscordHub / RPG / Combat / Jobs

| モジュール | ファイル候補 | 内容 |
|---|---|---|
| DiscordHub | `presence/PresenceViewService.java`, `presence/VoiceStateTracker.java`, `FuguDiscordHubPlugin.java` | presence/VC/opt-out read-only。既存 `/discordstatus toggle` を正本に使う |
| RPG | `ProgressViewService.java`, `FuguRpgPlugin.java` | `LifetimeXpStore` のread-only view。`/progress`文字列は解析しない |
| Combat | `CombatClassViewService.java`, `FuguCombatPlugin.java` | `ClassService`/`PlayerCombatStore` のclass名のみ |
| JobsBridge | `JobsSummaryService.java`, `JobsBridgePlugin.java` | Jobs APIからjoined/level/UNAVAILABLE |
| Distribution | `distribution/configs/tab/groups.yml`, `distribution/scripts/test-tab-seed.ps1`, `distribution/scripts/tab-groups-diff.ps1`, `distribution/scripts/apply-tab-groups.ps1`, `distribution/scripts/stage-prod-26.2.ps1` | 新seed、静的照合、差分/適用、`FuguTab.jar` stage追加 |

**触らない**: `fugu-enchant-bridge`（B-131）、`fugu-server-shop` / `fugu-villager-bridge`（B-132）、`fugu-raid`（B-133）、`fugu-companion-fabric`（B-135）、`fugu-core-paper` の送金table（B-136）。

### 8.4 共有API（`fugu-core-api`、2026-11-15 追加）

TAB専用の実装を各モジュールへ持ち込まず、**サーバー権威で公開制御した値**だけを1つの小さいinterfaceで集約する。package は `dev.fugu.api.tab`。Bukkit / DB / playerdata / JSONライブラリには依存しない（`fugu-core-api` の既存依存だけ）。

| 型 | 主要シグネチャ / 値 | 責務 |
|---|---|---|
| `TabState` | `VISIBLE / HIDDEN / UNKNOWN / UNAVAILABLE / UNSUPPORTED / NONE` | 公開制御後の状態。`HIDDEN` は値を持てない。`NONE`（未加入・クラスなし）と `UNKNOWN`（未取得）と `UNAVAILABLE`（提供者なし/失敗）を区別する。 |
| `TabFieldKind` | `PRESENCE, VOICE, AFK, COORDINATES, COMBAT_CLASS, JOBS_PRIMARY, JOBS_DETAIL, CASH_MINOR, LIFETIME_XP, COOP` | 値の種別。`valueType()` が TEXT / NUMBER。`isDetailOnly()` は cash / 生涯XP。宣言順がwire順。 |
| `TabQuery` | `TabQuery(UUID viewerId, UUID targetId)` | viewer と target を別々に保持。`isSelf()`。 |
| `TabFieldValue` | `TabFieldValue(TabFieldKind kind, TabState state, String textValue, Long numberValue, long updatedAtEpochMs)` | immutable。`VISIBLE` だけが text か number を1つ持つ。それ以外は値なし。`visibleText`, `visibleNumber`, `hidden`, `unknown`, `unavailable`, `unsupported`, `none`, `withoutValue`。`text()`, `number()`, `hasValue()`, `isFresh(now, ttl)`。 |
| `TabDataSlice` | `TabDataSlice(TabQuery query, String providerId, List<TabFieldValue> fields, long builtAtEpochMs)` | 1提供者の1 target 分。queryを保持し、重複kindを拒否する。 |
| `TabDataSource` | `String providerId(); Set<TabFieldKind> supportedKinds(); TabDataSlice read(TabQuery query);` | 各モジュールが Bukkit Services に登録する唯一のread-only interface。Bukkit APIは呼ばない。target以外を返さない。throwしない。 |
| `TabDataMerger` | `static List<TabFieldValue> mergeFields(TabQuery, List<TabDataSlice>, List<TabFieldKind> requiredKinds, TabState missingState, long builtAtEpochMs)` | 純粋な結合器。query不一致のsliceは捨てる。`HIDDEN` が最優先。必須kindが無ければ `UNKNOWN / UNAVAILABLE / UNSUPPORTED` の指定で値なしを補う。 |
| `TabPlayerSummary` | `TabPlayerSummary(UUID playerId, String name, boolean online, long lastSeenEpochMs, List<TabFieldValue> fields, long builtAtEpochMs)` | 1 target のdetail用summary。viewer idを持たない。 |
| `TabWireFormat` | `static String encodeDetail(String nonce, TabPlayerSummary, List<TabFieldKind>)` / `static String sanitizeFieldText(String)` | `FGT1\|detail\|<nonce>\|<uuid>\|<json>` を作る。`\|`→`/`、`%`→`％`、改行/制御文字→空白、96 code point上限。`String.format` を使わない。nonceは `[A-Za-z0-9_-]{1,32}` のみ。 |
| `TabDirectory` | `lookup(UUID)`, `searchByName(prefix, limit)`, `resolve(nameOrUuid)`, `chooseResolution(exact, prefix)`, `normalizeNamePrefix`, `parseUuid`, `clampLimit` | Coreのread-onlyオフライン索引。last seen必須。完全一致→前方一致。複数は `AMBIGUOUS` で1人に寄せない。索引外は `NOT_FOUND`。 |
| `TabDirectoryEntry` | `UUID playerId, String currentName, long firstSeenEpochMs, long lastSeenEpochMs` | 索引1行。`playerdata` は読まない。 |
| `TabDirectoryStatus` | `OK / AMBIGUOUS / NOT_FOUND / UNAVAILABLE` | 検索結果。 |
| `TabDirectoryLookup` | `TabDirectoryLookup(TabDirectoryStatus, Optional<TabDirectoryEntry>)` + `ok/notFound/unavailable` | UUID照会。`OK` だけentryを持つ。 |
| `TabDirectoryResolution` | `TabDirectoryResolution(TabDirectoryStatus, List<TabDirectoryEntry>)` + `ok/ambiguous/notFound/unavailable` | 名前解決。`OK` は1件、`AMBIGUOUS` は2件以上、他は0件。 |

#### 使い方（後続担当向け）

1. 提供モジュール（Core / DiscordHub / RPG / Combat / JobsBridge）は、自pluginのenableで `TabDataSource` を実装し、`Bukkit.getServicesManager().register(TabDataSource.class, impl, plugin, ServicePriority.Normal)` する。`read(query)` は自分の担当kindだけを返す。
2. CoreのTAB snapshotはmain threadの1秒周期で、**1 target分だけ** `read` を集める。全員分のcash/XPを先読みしない。
3. `TabDataMerger.mergeFields(query, slices, requiredKinds, TabState.UNKNOWN, now)` で結合する。提供者が無いkindは `UNAVAILABLE`、提供者は居るが値が未生成なら `UNKNOWN` を選ぶ。`NONE` を代用しない。
4. `TabPlayerSummary` を作り、行では `isDetailOnly()` のkindを除外する。detailは `TabWireFormat.encodeDetail(nonce, summary, kinds)` の1行だけを実行者へ送る。
5. オフライン検索・`/pay` は `TabDirectory.resolve` を使う。`AMBIGUOUS / NOT_FOUND / UNAVAILABLE` は拒否し、口座を推測で作らない。オンラインでも索引を再検証する。

最小の呼び出し例:

```java
// 提供側: 自pluginのenableで ServicesManager に登録する。
public final class PresenceTabSource implements TabDataSource {
    @Override public String providerId() { return "discord"; }
    @Override public Set<TabFieldKind> supportedKinds() {
        return Set.of(TabFieldKind.PRESENCE, TabFieldKind.VOICE);
    }
    @Override public TabDataSlice read(TabQuery query) {
        long now = System.currentTimeMillis();
        UUID target = query.targetId();
        return new TabDataSlice(query, providerId(), List.of(
                TabFieldValue.visibleText(TabFieldKind.PRESENCE, "ONLINE", now),
                TabFieldValue.unknown(TabFieldKind.VOICE, now)), now);
    }
}

// Core TAB: 1 target 分だけ集めて、detail 1行を作る。
List<TabFieldValue> fields = TabDataMerger.mergeFields(
        query, slices,
        List.of(TabFieldKind.PRESENCE, TabFieldKind.VOICE, TabFieldKind.AFK),
        TabState.UNKNOWN, now);
TabPlayerSummary summary = new TabPlayerSummary(
        query.targetId(), name, online, lastSeen, fields, now);
String line = TabWireFormat.encodeDetail(nonce, summary,
        List.of(TabFieldKind.PRESENCE, TabFieldKind.VOICE, TabFieldKind.AFK));
```

`now` は `System.currentTimeMillis()`。`VISIBLE` の `updatedAtEpochMs` は正の値にする。`TabDataSlice` の `now` は0でもよいが、TTL判定には使わない。

#### 実装時の注意

- 旧計画名 `PlayerDirectoryService` は **`TabDirectory` に統一済み**（`lookup` / `searchByName` / `resolve` は同じ契約）。B-136も `TabDirectory` / `PlayerDirectoryCore` を使う。別名のinterfaceを増やさない。
- 計画 §6.2 の `CoordinateView` / `PresenceView` / `ProgressView` / `CombatClassView` / `JobsView` は、提供モジュール内部の実装詳細にする。TABへは個別interfaceを登録せず、`TabDataSource.read(query)` が返す `TabDataSlice` にkindで載せる。これで複数pluginが同じ形で参加でき、Core TABが提供者ごとの型を知らずに済む。
- `HIDDEN` の `TabFieldValue` に生値を入れない。`TabFieldValue` のコンストラクタが値付き `HIDDEN` を拒否する。
- `TabDataSource.read` の戻り値の `query` は引数と同一にする。不一致sliceはmergerが黙って捨てる（viewer値をtarget行へ出さないため）。
- `VISIBLE` は正の `updatedAtEpochMs` が必須。TTL判定は `isFresh(now, ttl)`。古い値は `UNKNOWN/HIDDEN` に落とす。
- `AFK` は `UNKNOWN`（tracker未初期化）と `UNAVAILABLE`（提供者なし）を区別する。VC外・活動中と混同しない。
- `FGT1` のpayloadは公開制御後のsummaryだけ。viewer id、channel名、Discord id、内部world path、生の非公開値を入れない。
- このAPIは型と純粋ロジックだけ。**実体サービス（Core V14、DiscordHub VC、RPG XP、Combat class、Jobs summary、fugu-tab）はまだ無い。** `Bukkit.getServicesManager().load(TabDataSource.class)` が null の間は `UNAVAILABLE` を出す。

#### この追加分のテスト

`:fugu-core-api:test` を実行し、**37件 PASS / 0 fail / 0 skip**（2026-11-15）。内訳は新規34件（`TabDataMergerTest` 9、`TabDirectoryTest` 9、`TabFieldValueTest` 6、`TabWireFormatTest` 10）と既存3件。他モジュールはビルドしていない。これは**共有APIの単体PASS**であり、B-134全体のPASSではない。

## 9. 実装順

```text
B-134-0 前提スパイク（使い捨て）
  ├ TAB 6.1.0 + PAPI 2.12.3 で行placeholder（%fugutab_row_*%）が customtabname の target を受けるか（B-134-0で確認済み）
  ├ viewer A が B の行を見たとき、B の名前/class が出るか（A の値が出たらFAIL）
  ├ %sync% を使わずに更新できるか
  └ 失敗したら停止して報告（viewer fallback禁止）

B-134-A Core（V14 / directory / coordinate view）
B-134-B DiscordHub（VC/presence view）→ RPG（XP view）→ Combat（class view）→ Jobs（summary）
B-134-C Core TAB（snapshot / privacy / AFK / search / PAPI `fugutab` / `/fugu tab`）
B-134-D Distribution（seed / diff / apply / stage jar）
B-134-E 単体 → 統合 → 使い捨て実機 2回連続
```

**依存**: B-134-A が B-134-C / B-136 の前提。B-134-B は A と別モジュールだが、service interface は A で先に固定する。B-134-D は C の後に、新seedを確定してから。

## 10. テスト

### 10.1 単体

| 対象 | ケース |
|---|---|
| privacy | cash/xp/afk の public/hidden、壊れた設定→非公開、HIDDENに生値が無い |
| coords | public/approx100/hidden、spectator、vanish、OP invisible、private world、teleport後 |
| snapshot | main thread builder、1s、TTL超でUNKNOWN/HIDDEN、provider欠落でUNKNOWN |
| Jobs | joined/level、`?`/`—`、代表1つ、他件数、同名略名なし、class Lvを作らない |
| AFK | 5分、T-8の明示操作、TABを開くだけは復帰しない、Discord idleと独立、未初期化UNKNOWN |
| VC | IN/NOT/UNKNOWN/HIDDEN、channel名を出さない |
| directory | login upsert、quit last_seen、完全一致/前方一致、AMBIGUOUS、NOT_FOUND、新規参加のみ、backfillなし、playerdata不参照 |
| PAPI | `%fugutab_row%` / `%fugutab_row_*%` が対象者の値を返す（viewer値を出さない）、`%fugutab_name%`、`%fugu`不使用、未対応paramは空文字 |

### 10.2 統合

- 新規DBでV14 migration→login/quit→search→再起動。
- 既存DB（V13）からV14へ。失敗時に既存tableを壊さない。
- Core/DiscordHub/RPG/Combat/Jobsのservice欠落時、`UNKNOWN/UNAVAILABLE` へ落ちる。
- `TabCommand` / `TabAggregationService` のpage/detail/searchが、HIDDEN値を含まない。

### 10.3 使い捨て実機（TAB/PAPI）

- 新規フォルダ・新規ポート・新規ワールド/DB。既存検証サーバーを使わない。
- TAB 6.1.0 + PAPI 2.12.3 + FuguCore（TAB内蔵） + 必要provider。
- `fugubot1` / `fugubot2` で:
  1. viewer A が B の行を見る→Bの名前/class/Jobs/座標。Aの値が出たらFAIL。
  2. `%fugutab_self_*%` はA自身。
  3. cash/XPのopt-out→A/B双方のdetailから値が消える（生値がpayloadに無い）。
  4. coords public/approx/hidden、spectator/vanish/custom world（既定HIDDEN、明示NORMALのみ表示）でHIDDEN/行除外。
  5. Discord idle≠AFK。AFK 5分。TABを開くだけでは復帰しない。VC IN/NOT/UNKNOWN。未取得が「未定」。
  6. Jobs `?`/`—`、代表1つ＋他件数、同名略名なし。Lvを作らない。
  7. オフライン検索: 新機能導入後のjoin分だけ、last seen、索引外NOT_FOUND。名前曖昧はAMBIGUOUS。
  8. `groups.yml` 新seedでTAB行が出る。既存groups.ymlはstageで不変。diff→backup→apply→restore。
  9. Companion未導入/旧clientでも通常一覧が出る（server-side）。
- **2回連続PASS**。同一jar/同一TAB/PAPI。失敗WARNはFAIL。
- 見た目の最終合否はユーザー。エージェントは「データ・マスク・クラッシュ・TAB崩れ」だけ判定。

### 10.4 evidence

commit（実装時）/ jar SHA256 / TAB/PAPI version / 起動ログ / `groups.yml` hash / 2回の結果 / 失敗 / screenshots（ユーザー目視用）。本番は使わない。

## 11. 環境と禁止

- **新規の使い捨て環境**。既存検証サーバー `C:\Users\12100f\Desktop\26.2` を使わない。
- 本番 `26.2 - コピー`、実DB、`playerdata`、`bags.yml`、秘密を触らない・読まない。
- 本番の `plugins/TAB/groups.yml` を読んで書き換えない。適用は使い捨てで手順を確立するだけ。
- ボットは `fugubot1`〜`fugubot3` のみ。Discordは検証用アカウントのみ。
- `docs/design/` を直接触らない。仮文言は最小限。
- コミットはユーザーの明示指示があるまでしない。`distribution/resourcepack/FuguGachaTickets.zip` は毎回外す。

## 12. Roll back

| 対象 | 方法 |
|---|---|
| コード | FuguTabを無効化/削除、providerの変更をrevert |
| DB | V14は**追加tableのみ**。dropしない。失敗時は使い捨てDBを破棄。本番DBは対象外 |
| TAB | `groups.yml.bak-<ts>` を戻す。新seedを既存に自動適用しない |
| 設定 | `tab-preferences.yml` をbackupから戻す。破損時は非公開側 |
| 表示 | FuguTab停止でserver-side TABはTAB seedのまま。Companion不要 |

## 13. 失敗時の回復・安全側

| 場面 | 挙動 |
|---|---|
| PAPI/TAB 行placeholder（`%fugutab_row_*%`）不成立 | **実装停止**。viewer fallbackをしない。relationalは別スパイク |
| TabSnapshotが古い | 動的fieldをUNKNOWN/HIDDEN。古い座標/VCを出さない |
| DiscordHub停止 | presence/VC `UNKNOWN`。VC外と表示しない |
| RPG/Combat/Jobs停止 | XP/class/Jobs `UNKNOWN/UNAVAILABLE`。Jobsは`?`。0や未加入（`—`）と偽らない |
| Core/Directory停止 | オフライン検索を無効化。online TABは継続。cashはUNKNOWN。索引に無い相手は検索/送金しない |
| privacy store破損 | cash/XP/AFKを非公開側。勝手に公開しない |
| DB migration失敗 | 起動を止めてログ。既存tableをdropしない。使い捨て環境を破棄 |
| groups.yml不整合 | stageは上書きしない。diff/backup/applyを中止し、元ファイルを維持 |

## 14. 完了条件

- [ ] `%fugutab_row_*%` が行の対象者を返す（viewer値を出さない）。relationalは使っていない。`fugu`/`%sync%`を使っていない。
- [ ] cash/XPのopt-outで、生値がsnapshot/detail/client payloadに無い。
- [ ] coords public/approx/hidden。custom worldは既定HIDDEN、明示NORMALのみ表示。spectator/vanish/OP invisibleが正しい。
- [ ] Jobsは代表1つ＋他件数、取得不可`?`、未加入`—`、同名略名なし、class Lvなし。
- [ ] AFK 5分、明示操作のみ、TABを開くだけは復帰しない、Discord idleと独立、VC IN/NOT/UNKNOWN、未取得「未定」。
- [ ] オフライン検索が新規参加分のみ、backfillなし、playerdata不参照、索引外NOT_FOUND、曖昧名を拒否。
- [ ] 「共同状態」はU-1が決まるまで非表示（決定後に追加）。
- [ ] 既存groups.ymlをstageが上書きしない。diff/backup/apply/restoreがPASS。
- [ ] 単体・統合・実機2回連続PASS。Companion未導入でも一覧。
- [ ] 本番・実DB・playerdata・bags・秘密を触っていない。**本番配備していない。**

## 15. 結果

**B-134-0（TAB/PAPI/Jobsスパイク）は実施済み（2026-11-15、使い捨て環境）。このスパイクでは製品コード・seed・本番・実DB・playerdata・bags・秘密を変更していない（その後の実装は §15.1 以降の別作業）。**

### 15.0 B-134-0 スパイク結果（2026-11-15）

**環境**: `C:\Users\12100f\AppData\Local\Temp\opencode\b134-spike\server`、`127.0.0.1:12134`（RCON 25580）、offline、新規ワールド・新規Jobs DB。既存 `26.2` / `26.2 - コピー` の設定・DB・playerdata・bagsはコピーしていない。ボットは `fugubot1`〜`fugubot3` のみ。jarはworktreeに無いためmain repo `C:\Users\12100f\Desktop\じさく\distribution\artifacts` の固定物を使用し、SHA-256は `distribution/artifacts.lock.json` と一致（TAB `14fe9601…`、PAPI `fde03259…`、Jobs `b05914c6…`、CMILib `e7fc2613…`、Paper `3ab75366…`）。プローブはTemp内の使い捨てプラグイン（`spike` 通常＋relational、実物と同じ形の `fugucoords`）で、製品コードではない。

| # | 確認 | 判定 | 根拠 |
|---|---|---|---|
| 1 | TAB 6.1.0 + PAPI 2.12.3 + Jobs 5.2.6.6 の互換・読み込み | **PASS** | TABが `paper_26_2` のNMSを自動選択して有効化。PAPI hookは `cmil, jobsr` とプローブの `fugucoords, spike`。JobsはCMILib+Vaultで有効化し12職をロード。JobsのERRORは「Vault経済プロバイダ無し」のみ（金銭機能の話で、PAPI/求人/レベルは動作） |
| 2 | `jobsr` の `user_jobs` / `user_jobs_clean` 等、0職/1職/複数職、`jobs` との取り違え | **PASS** | identifierは **`jobsr` のみ**。`%jobs_*%` はliteral。`user_jobs` は `§fNone` / `§8Miner` / `§fBuilder, §8Miner`、`_clean` は `None` / `Miner` / `Builder, Miner`。`user_joinedjobcount` 0/1/2、`user_jlevel_miner` 0/1/1、`user_totallevels` 0/1/2。**0職は `None`（空でも `—` でもない）**。`user_jobs` にレベルは無く、複数職の並びはjoin順（レベル順・名前順ではない）→代表1つの選択はAPI側で行う |
| 3 | `%sync:fugucoords_*%` の有効性、通常のasync危険、main thread snapshotの必要性 | **PASS** | `%sync:` はTAB専用記法で、`%sync:fugucoords_line%` はmain thread（primary=true）、`%fugucoords_line%` はasync（primary=false）。`/papi parse` は `%sync:` をliteralのまま返すため、証拠はTAB行で取る必要がある。main thread 1秒snapshot＋非同期はMap読みだけ、が正しい形 |
| 4 | relationalが `customtabname` でviewer/targetを分ける。v1はviewer別制御なし | **PASS（T-1修正要）** | `%rel_spike_row%` でAの画面はB行=`REL[A>B]`、Bの画面はA行=`REL[B>A]`。第1引数=viewer、第2引数=行の対象者。通常placeholderの行は **対象者**（Aの画面のB行=`N=fugubot2`）、headerはviewer（Aのheader=`N=fugubot1`）。relationalも主にasync（82回中73回）なのでsnapshot読み限定。v1の行fieldは対象者単位で、`coop`（U-1）以外にviewer依存は無い→独自relational API不要 |
| 5 | UTF-8、略名の長さ制約、snapshot間隔と負荷 | **PASS（制約付き）** | 74 codepoints / 112 bytesの日本語行が3人全員で欠けずに一致。**74 codepointsではサーバー側で切られなかった**→略名はTAB任せにせずCoreのTAB側で制限する。1秒snapshotは3人で45〜108µs（通常50〜60µs）。placeholderは5秒でnormal 90回・coords 60回、平均1〜3µs / 7〜11µs。20人換算でも1ms/秒前後（snapshot込みで数ms/秒以内） |

**判明した計画の修正点（実装前に反映する）**:

1. **T-1の理由文が誤り。** 通常PAPIは `customtabname` の行で **viewerではなく行の対象者** を受け取る。`%fugucoords_*%` を行で使わない理由は「targetを取り違える」ではなく「TABが非同期で呼ぶため、`getLocation()` 等のBukkit APIを非同期で読むことになる」。v1は通常 `%fugutab_row_*%` で足りる。**relationalは使わない**。coop等で必要になった場合だけ別スパイクで検証する。
2. **T-6のviewer別vanish除外は未確認。** 行の表示/非表示はplaceholderでは制御できない。TAB 6.1.0のBukkit側vanishは `Player` metadata `vanished` を見て全体を整形/非表示にする実装で、`fugu.tab.see-vanished` のような **viewer別の行除外** は確認できなかった。全viewer非表示なら安全側で実装できるが、permission別の例外は別スパイク（TAB API／パケット層）が必要。**この1点だけ実装許可を出さない。**
3. **Jobs停止時はliteralが行に出る。** `%jobsr_user_jobs_clean%` はJobsのjarを外すと `%jobsr_user_jobs_clean%` のままTAB行に表示された。`?`（取得不可）はplaceholder文字列ではなく `JobsView.status` で判定する。
4. **`%sync:` を行に並べない。** 動くが、player×placeholder×更新回数のmain threadタスクが増えるだけ。snapshotを1秒で作り、通常placeholder（async）がMapを読む形にする。
5. **未対応paramはliteralでTAB行に残る。** `%jobsr_user_jobs_amount%` は未対応のため、TAB行に `%jobsr_user_jobs_amount%` の文字がそのまま出た。HIDDEN／未取得を「値なし」にするとき、expansionが `null` を返すとplaceholder名が表示される。空文字か固定のマスク文言（`—` / `未定`）を返す。

**証拠（Temp。リポジトリには入れていない）**: `C:\Users\12100f\AppData\Local\Temp\opencode\b134-spike\evidence\` の `SPIKE-SUMMARY.md`、`tab-spike-evidence.json`、`tab-spike-evidence-2.json`、`tab-spike-evidence-3-rows.json`、`tab-spike-evidence-4-jobs-absent.json`、`key-log-excerpts.txt`、`server\console3.out.log` / `console4.out.log` / `console5.out.log`。

**未確認（残存リスク）**: 20人実機での負荷（3人＋flatワールドでの測定）、クライアント描画幅・折返し（ユーザー目視）、実物 `FuguCore` の `fugucoords` を入れた場合（今回は同じ形のプローブで確認）、Jobsの金銭機能（経済プロバイダ無し）、viewer別vanish除外。

記入欄（実装後）: 実装日 / commit / jar SHA / 単体 / 統合 / 実機1回目・2回目 / groups hash / 失敗と対処 / ユーザー目視。

### 15.1 2026-11-15 共有APIのみ実装（B-134-Aの一部）

| 項目 | 結果 |
|---|---|
| 対象 | `fugu-core-api` の `dev.fugu.api.tab` と同モジュールのtestのみ |
| 追加 | `TabState`, `TabFieldKind`, `TabQuery`, `TabFieldValue`, `TabDataSlice`, `TabDataSource`, `TabDataMerger`, `TabPlayerSummary`, `TabWireFormat`, `TabDirectory`, `TabDirectoryEntry`, `TabDirectoryStatus`, `TabDirectoryLookup`, `TabDirectoryResolution` |
| 単体 | `:fugu-core-api:test` 37件 PASS / 0 fail / 0 skip（新規34件、既存3件）。実行 2026-11-15 |
| 対象外 | Core V14 / `PlayerDirectoryCore` / coordinate view / DiscordHub VC / RPG XP / Combat class / Jobs summary / Core TAB / TAB実機 / `groups.yml`。**この時点では未実装** |
| 判定 | **共有APIの単体PASSのみ。B-134は未CLOSED。** 実体サービスが無い状態を「provider PASS」とは扱わない |
| 本番・実DB・playerdata・bags・git | 未変更。コミットなし |

APIの詳細・使用例・後続担当への注意は §8.4。Core分（V14・座標・cash・索引・集約）は §15.1a で実装済み。

### 15.1a 2026-11-15 Core担当の実装（B-134-A / Coreだけ）

対象: `fugu-core-paper`（V14と索引）と `fugu-core-plugin`（TAB集約・cash・座標・索引の入口）。**他モジュールは変更していない。** `dev.fugu.api.tab` は既存のまま使った。

| 項目 | 結果 |
|---|---|
| Core V14 | `V14__player_directory.sql`（`player_directory` + `idx_player_directory_name`、STRICT、追加tableのみ）。`MigrationRunner` にV14追加。`PlayerDirectoryCore` が login upsert / quit last_seen / lookup / search / resolve を実装。DDLは既存の single-writer トランザクション内で実行。 |
| 索引の契約 | 完全一致→前方一致。複数は `AMBIGUOUS` で1人に寄せない。索引外は `NOT_FOUND`。`playerdata` は読まない。新規参加分のみでbackfillなし。quitは行を作らない。名前変更は `current_name` 更新（旧名検索はv1で保証しない）。`_` はLIKEのワイルドカードにしない（ESCAPE）。 |
| 座標 | main thread 1秒snapshot（`TabSnapshotService`）。`TabCoordinatePolicy` が public / approx100 / hidden を判定。spectator・vanish metadataはHIDDEN。**`isInvisible()` は §15.6 で廃止（透明ポーションを誤って隠さないため）。** **NORMALかつ `coords-visible-worlds` に明示したworldだけ**表示。NETHER/END/customはHIDDEN。`APPROXIMATE` は既存と同じ100単位floor。world表示名だけを出し、内部パスは出さない。snapshot TTL超は `UNKNOWN`（古い座標を出さない）。 |
| cash | `TabCashSource`（providerId `core-cash`、`CASH_MINOR`のみ）。既定公開。`TabPreferences`（`tab-preferences.yml`）の明示opt-outだけHIDDEN。破損・非boolean・非UUIDキーは全員HIDDEN（fail-closed）。値は既存cache（`TabCashCache`）＋currency commit通知で更新し、placeholder周期でSQLiteを読まない。offline/不明UUIDは `UNKNOWN` で口座を作らない。 |
| 集約 | `TabProviderRegistry` がBukkit Servicesの `TabDataSource` をmain threadでキャッシュ。`TabAggregationService` が `TabDataMerger.mergeFields` で1 target分だけ結合し、`TabPlayerSummary` と `TabWireFormat.encodeDetail` の1行を作る。query不一致sliceは捨てる。**`requiredKinds` と `supportedKinds` が交差しないproviderは `read` しない**ため、row（`ROW_KINDS`）ではcash/生涯XPのproviderを照会しない。1 providerが返した余分なkindもmerge前に落とす。`HIDDEN` 最優先。提供者なしkindは `UNAVAILABLE`、提供者は居るが未生成は `UNKNOWN`。 |
| PAPI | identifier **`fugutab`**。`%fugutab_row%` / `%fugutab_row_<presence|vc|afk|coords|class|jobs>%` / `%fugutab_name%`。relationalはv1非対象。非対応paramとnullは常に空文字（literal名を出さない）。`%sync:` 不使用。 |
| コマンド | `/fugu tab status`、`/fugu tab cash <on|off>`（`fugu.tab.privacy`）、admin: `sources` / `row` / `detail <player> [nonce]` / `search` / `rebuild` / `cash reload`。`detail` はB-135が使うFGT1行の結合確認用。 |
| service登録 | `TabDataSource` 2件（`core-cash` / `core-coords`）と `TabDirectory`（`PlayerDirectoryCore`）を `Bukkit.getServicesManager()` に登録。停止時に解除。 |
| 設定 | `tab-enabled`、`tab-expansion-enabled`、`tab-snapshot-interval-ticks`、`tab-snapshot-ttl-ms`、`tab-cash-cache-ms`、`coords-visible-worlds`（既定 `[]` = 全部HIDDEN）。permission `fugu.tab.use` / `fugu.tab.privacy` / `fugu.tab.admin`。 |
| 単体 | `:fugu-core-api:test` 37 PASS / 0 fail / 0 skip。`:fugu-core-paper:test` 86 PASS（新規 `PlayerDirectoryCoreTest` 10件、V1→V14昇格テストにV14・非backfillの確認を追加）。`:fugu-core-plugin:test` 117 PASS / 0 fail / 1 skip（skipは既存 `PlayerdataPathsTest` の環境依存。新規TABテストは76件PASS。`TabAggregationServiceTest` は23件、`TabFieldTextTest` は8件。rowがcash/XP providerを読まないこと・必要kindは読むこと・detailが1 targetだけ1回照会すること・providerなしの `UNAVAILABLE`・1職の `+0` なし・jobs未定/取得不可/未加入の区別・concealed detailの `online:1` を含む）。`FuguCore.jar` に `dev/fugu/paper/tab/*` とV14 SQLが入ることを確認。 |
| 検証 | 単体のみ。**TAB/PAPI実機・統合・groups.yml・本番は未実施。** B-134全体は未CLOSED。 |
| 本番・実DB・playerdata・bags・git | 未変更。コミットなし。 |

#### B-134-0スパイク結果の反映（実装の差分）

- 通常placeholderはASYNCで、行の `player` は**対象者**。`%sync:` は使わない。よって `FuguTabExpansion` は行placeholderを target としてのみ解釈する。
- **独自Relationalは実装しない**（v1では不要）。§3.2 T-1はB-134-0の実測に合わせて「通常 `%fugutab_row_*%`」へ更新した。コードは `TabQuery(viewer,target)` の契約を集約側で保持し、viewer値をtarget行へ出さない。
- vanishをviewerごとに行除外する仕組みはplaceholderでは作れないため、**concealed（spectator / vanish / OP invisible）は全viewerに一律で非表示**（row空、座標HIDDEN、detail空）。`fugu.tab.see-vanished` は追加していない。行そのもののviewer別除外は約束しない。
- 未対応placeholder・停止時はliteral名が出るため、expansionはnullを返さず空文字を返す。TAB設定側は空または固定マスクを使う前提。

##### 実機FAILの修正（2026-11-15、Core側のみ）

| FAIL | 原因 | 修正 |
|---|---|---|
| 1職で `+0` が付く | RPGの `JobsSummary`（コマンド用）だけでは足りず、TAB出力側の `TabFieldText.jobsLine` が `JOBS_DETAIL` のVISIBLE 0をそのまま `+0` にしていた | `jobsLine` は `others <= 0` のとき代表ラベルだけを返す。複数職は従来どおり `+N`。Core内の `+N` 生成はこの1箇所のみ |
| jobsr不一致が `?` | `UNKNOWN` と `UNAVAILABLE` を同じ `?` に丸めていた | 状態と表示の責務を分離: `UNKNOWN`→`未定`、`UNAVAILABLE`→`?`（取得失敗）、`NONE`→`—`（0職）。providerは状態だけを返し、文言はCoreの表示層が決める |
| spectator/vanishのdetailが `online:0` | `onlineSummary` がconcealedで空になると、無条件にdirectoryへfallbackしていた | `summary` はスナップショットに行があれば（=現在オンライン）directoryへ落とさず、`online:true`・全field `HIDDEN` のsummaryを返す。public rowは空のまま（vanish/spectatorを一覧へ戻さない）。directoryの `lastSeen` だけをofflineの根拠にしない |

- 単体: `:fugu-core-plugin:test` 117 PASS / 0 fail / 1 skip（既知の `PlayerdataPathsTest`）。追加は1職、jobs未定/取得不可/未加入、オンラインconcealedの `online:1` と値非公開、offline通常、cash opt-outのHIDDEN。
- **F-3（vanish時の空行が残る）は別スパイク。** viewer別の行除外はplaceholderでは制御できないため、今回も「online値の誤表示」だけを直し、行のviewer別除外は実装・約束していない。

#### 重複を作らないための所有（統合メモ）

- AFK・代表Jobs・生涯XPは **RPG**（`rpg`）。presence/VCは **Discord**（`discord`）。戦闘クラスは **Combat**（`combat`）。Coreは cash・座標・索引だけを持ち、AFK保存や代表Jobs設定を**作っていない**。
- 将来 `fugu-tab` が同じ `fugutab` identifierを登録する場合は、`tab-expansion-enabled: false` でCore側を止める（PlaceholderAPIは重複登録を拒否する）。
- B-135: `TabAggregationService.detailLine(nonce, TabQuery(viewer,target), DETAIL_KINDS)` をコマンド/main threadから呼ぶ。オフラインは `TabDirectory` 経由で name/lastSeen だけ、値は `UNKNOWN`。
- B-136: `TabDirectory.resolve` / `lookup` を使い、`AMBIGUOUS` / `NOT_FOUND` / `UNAVAILABLE` は拒否。Core側に送金サービスは作っていない。
- 実機で座標を出すには、使い捨て/検証の `coords-visible-worlds` に通常world名を明示する（既定は全部HIDDEN）。

#### 残存リスク

- TAB/PAPI実機2回連続・disposable環境は未実施（別レーン）。この実装の単体PASSをB-134全体のPASSとは扱わない。
- 行placeholderは行数×更新回数で `merge` する。身内規模では問題ないが、人数が増えるとプロバイダ読み取り回数が増える。
- 索引は導入後のjoinのみ。既存プレイヤーが検索・`/pay` に出ない期間がある。名前変更後の旧名検索は保証しない。
- `TabPreferences` はファイル破損時に全員非公開へ倒す。復旧は `tab-preferences.yml` を直して `/fugu tab cash reload`。
- 座標は管理者の明示リスト依存。設定漏れは「表示されない」側に倒れる。


### 15.2a 2026-11-15 FuguRpg 分（Jobs代表/詳細・生涯XP・Minecraft AFK）

担当範囲は **`fugu-rpg` のみ**。`dev.fugu.api.tab` の型は変更していない。`fugu-tab` / Core V14 / DiscordHub VC / Combat / Distribution / ライブ実機は別担当で、**未実施**。

#### B-134-0 のJobs実測（2026-11-15、反映済み）

- identifier は **`jobsr` のみ**。`%jobs_*%` は literal。
- `%jobsr_user_jobs_clean%`: 0職=`None`、1職=`Miner`、複数=`Builder, Miner`（**join順**。レベル順・名前順ではない）。`joinedjobcount` は 0/1/2、`jlevel_miner` も利用可。
- Jobs停止・未対応placeholder名は **literal** が返る。nullではなく「取得不可」としてマスクする。
- 0職は `None`。`—` などの表示文字列をjob名と比較せず、**service/status** で未加入を決める。
- 供給は **main thread snapshot＋通常placeholder 1回**。`%sync:` は使わない。

| 項目 | 結果 |
|---|---|
| 提供 | `RpgTabSource`（`TabDataSource`, providerId=`rpg`）。`AFK` / `JOBS_PRIMARY` / `JOBS_DETAIL` / `LIFETIME_XP` の4 kind だけを返す |
| 登録 | `FuguRpgPlugin.onEnable` で `Bukkit.getServicesManager().register(TabDataSource.class, ..., ServicePriority.Normal)`。`tab.enabled: false` では登録しない。`onDisable` で unregister |
| Jobs 読み取り | `JobsMembership.readJoinedJobs(Player)` が `Optional<List<JoinedJob>>` を返す。`empty`＝失敗/Jobs無し（`?`）、空list＝未加入（`—`）を区別。level は `getLevel()`、short name は `getShortName()` を反射。取れない level は -1 で `Lv0` にしない |
| Jobs cache | main thread の 1秒周期（`tab.jobs-refresh-ticks: 20`）で online 分だけ更新し、不変Mapを差し替え。TABの `read` は `JobsTabCache.find` のメモリ参照だけで、反射・Bukkit・全走査・I/Oをしない。`tab.jobs-stale-seconds: 5` を超えた値は `UNKNOWN` |
| jobsr 整合 | `JobsPapiConsistency` が `%jobsr_user_jobs_clean%` を1回だけ読み、Jobs APIの職集合と照合（順序は無視、件数と名前集合が一致すればOK）。不一致は該当行を `UNKNOWN`（未定）にし、一致するまで戻さない。literal/空/`%` 入りは「取得不可」で行を変えない。`None` は**既知の0職**として空list扱い（job名にしない）。`None, Miner` のような混在は不正として取得不可 |
| jobsr fallback | Jobs APIの読み取りが失敗したときだけ、同じ `jobsr_user_jobs_clean` を名前だけの供給に使う（level=-1、`Lv` を付けない）。0職=`None` なら `NONE`（`—`）、literal/空なら `UNAVAILABLE`（`?`）。通常周期ではplaceholderを呼ばない（整合チェックは10秒ごと、API失敗時のみ追加1回） |
| 代表Jobs | `/progress jobs` が加入全職（名前・level・代表印）を表示し、`/progress jobs <職名>` で1つ選択、`/progress jobs clear` で解除。保存は `jobskill` の canonical name。join/leave で保存職が無くなった場合は**保存値を消さず**先頭の職を表示に使い、再加入で本人の選択へ戻る。未選択の先頭は**join順の先頭**で、レベル順・名前順に並べ替えない。略名は加入職の中で重複しないときだけ使い、重複時は正式名 |
| Jobs 行 | `JOBS_PRIMARY` は `略名 Lv12`（level不明なら `Lv` を付けない）、`JOBS_DETAIL` は他件数（数値）。未加入は両方 `NONE`。戦闘職Lvは作らない |
| 生涯XP | `LifetimeXpStore` の `isLoaded()` / `known(UUID)` を追加（**保存形式は変更なし**）。detail用 `LIFETIME_XP` を `long` の `TabFieldValue.visibleNumber` で返す。store未loadまたは記録なしは `UNKNOWN`（0と偽らない）。opt-out は値を持たない `HIDDEN` |
| AFK | `AfkTracker`（既定300秒、`LongSupplier` 時計注入、`ConcurrentHashMap`）。joinで活動、quitで削除→`UNKNOWN`。5分で `AFK`。時計が過去へ戻った場合は `ACTIVE`（AFKを捏造しない）。未追跡は `UNKNOWN`。`tab.afk-seconds: 0` はAFK判定だけ無効。`tab.afk-move-blocks` 未満の視線だけの移動は数えない |
| AFK 活動 | 移動（16block超のテレポートは除外）、ブロック破壊/設置、ブロック/アイテム/entity操作、食事、バケツ、釣り、毛刈り、手替え、ドロップ、道具破損、インベントリclick/drag、直接攻撃/投射物攻撃/被攻撃、チャット、コマンド。**TABを開くイベントは無く、インベントリを開くだけでも復帰しない**。Discord idleは入力にしない |
| AFK 公開 | `tab-rpg.yml` の `afk: hidden` で `HIDDEN`（値なし）。壊れた設定は全員 `HIDDEN` 側 |
| 設定ストア | `TabRpgPreferences` は `volatile` な不変Mapを**書き込み時にコピーして差し替え**（`JobsTabCache` と同方式）。TABの非同期readerは常に完成した旧スナップショットか新スナップショットだけを見る。`load()` も全件parse後に1回だけ差し替える。旧 `PlayerPreferences` recordは不変のまま使える |
| 設定 | `fugu-rpg/config.yml` に `tab.enabled` / `jobs-refresh-ticks` / `jobs-stale-seconds` / `jobs-papi-check-seconds`（既定10秒。旧 `jobs-papi-check-ticks` は互換読み取り） / `afk-seconds` / `afk-move-blocks` を追加。既存キーは変更なし |
| 単体 | `:fugu-rpg:test` **147件 PASS / 0 fail / 0 skip**（2026-11-15、2回連続実行）。新規65件 = `AfkTrackerTest` 7、`JobsSummaryTest` 12、`JobsTabCacheTest` 5、`JobsPapiConsistencyTest` 6、`JobsSnapshotBuilderTest` 8、`TabRpgPreferencesTest` 12、`RpgTabSourceTest` 15。既存82件もPASS |
| jar | `FuguRpg-0.1.0-S8.jar` 283,774 bytes / SHA256 `07E8DDBDD59253EF848C9B708DDE657C84CE7EB8C11D201FDE5977146CD59E6A` |
| 実機 | **未実施（ライブは別担当）**。ステージ・TAB/PAPI実機・2回連続PASS・スクショはこの作業に含まない。よって**B-134は未CLOSED** |
| 本番・実DB・playerdata・bags・秘密・git | 未変更。コミットなし |

変更ファイル（`fugu-rpg` のみ）:

- 変更: `FuguRpgPlugin.java` / `LifetimeXpStore.java` / `ProgressCommand.java` / `jobskill/JobsMembership.java` / `resources/config.yml` / `resources/plugin.yml`
- 追加: `tab/AfkListener.java` / `tab/AfkTracker.java` / `tab/JobsPapiConsistency.java` / `tab/JobsSnapshotService.java` / `tab/JobsSummary.java` / `tab/JobsTabCache.java` / `tab/RpgTabSource.java` / `tab/TabRpgControl.java` / `tab/TabRpgPreferences.java`
- テスト追加: `src/test/java/dev/fugu/rpg/tab/` の7クラス

#### 統合レビュー補正（2026-11-15）

1. **`TabRpgPreferences` の可視性・競合**。`LinkedHashMap` の直接更新をやめ、`JobsTabCache` と同じ `volatile` な不変スナップショットのcopy-on-writeに統一した。地図と破損フラグは1つの不変 `State` recordにまとめ、volatile参照を1回だけ読む。`effective()` が返す `PlayerPreferences` は不変record。`load()` もローカルMapへ全件parseしてから1回で差し替えるため、非同期readerが部分ロードや「新地図＋古い破損フラグ」を見ない。`update()` は毎回 `new HashMap<>(state.prefs())` → 変更 → 新しい `State` をvolatile代入。単体で「更新前に取得した旧recordが完全なまま」「更新直後のreaderが新値を読む」「別プレイヤーの行が消えない」「並行readerが部分値・欠落を見ない」「破損→明示変更の修復が1スナップショット」「壊れたファイル→正常ファイルの再loadが全体差し替え」を固定した（`TabRpgPreferencesTest`）。
2. **1職の `jobsLine`**。`JobsSummary.summary` / `summaryWithSource` を追加し、他職が0のときは件数suffixもsource印も付けず代表ラベルだけにする（`+0` / 「他0件」 / `(先頭)` を出さない）。2職以上は「他N件 (先頭/選択)」を従来どおり。`/progress jobs` の `TAB表示:` も同じhelperを使う。略名の重複ルールと代表のjoin順は変更していない（既存テスト維持）。
3. **残る実機確認**: 1職プレイヤーの `/progress tab` が代表だけになること、複数職の「他N件」、代表選択の即時反映、TAB非同期readerとの同時更新で値が欠けないこと。

計画との差分・残存リスク:

- **代表Jobsの永続化は計画 §6.1 では `fugu-tab` 所有**。今回は `fugu-rpg` のみ所有の指示に合わせ `plugins/FuguRpg/tab-rpg.yml` に置いた。`fugu-tab` 実装時にここを正本にするか移行するかを決める必要がある。二重保存はしないこと。
- **AFKも計画では `fugu-tab` の `AfkTracker`**。今回はRPG側で提供する。`fugu-tab` 側に同名機能を作ると二重計測になるため、どちらか一方に寄せる。
- **SPはTABに出していない**。`TabFieldKind` にSPのkindが無く、共有APIをこの担当で増やさないため。必要なら `fugu-core-api` の別バッチでkind追加が必要（文字列parseで代用しない）。
- 生涯XPのopt-outは**TABの値だけ**。既存 `/progress <player>` は従来どおり値を表示する（既存挙動を変えない）。TABとコマンドで公開範囲が違う点は残存リスク。
- `LifetimeXpStore` は記録が無いUUIDを `known=false` として `UNKNOWN` にする。新規プレイヤーは最初のXP獲得まで「未定」で、0とは表示しない。
- Jobs level/short name は Jobs Reborn の反射API依存。バージョン差で取れない場合は level を付けない/正式名を使う（`?`にはしない）。API読み取りが失敗したときは `jobsr_user_jobs_clean` の名前だけにフォールバックする。
- 代表の既定はJobs APIの並び（join順）の先頭。APIと`jobsr`の並びが違っても、`jobsr`照合は集合で行うため「不一致」にはしない。並び順の正しさはJobs側の実装依存。
- `jobsr` の名前集合が合わない間は該当行が「未定」になる。literal/空/`None, Miner` の混在は「取得不可」で、job名として表示しない。
- placeholderは整合チェック（10秒ごと）とAPI失敗時だけ。`%sync:` や行ごとのplaceholder評価はしない。
- AFKの活動イベントは明示リスト。将来の独自GUIや新イベントは自動では活動にならない（意図的）。攻撃は直接と投射物のみで、範囲効果の間接付与は拾わない。
- 実機で確認すべきこと: (1) `%fugutab_row_*%` 経由で target の Jobs/XP/AFK が出る（viewer値が出ない）、(2) `?`/`—`/未定の3状態、(3) XP/AFKのopt-outでpayloadに値が無い、(4) Jobs代表の選択・leave→再join、(5) 5分AFKとTABを開くだけでは復帰しない、(6) `jobsr` 一致/不一致、(7) `/reload` 相当で unregister/register が壊れない。
- **文言: デザイン待ち。** 仮文言は `ProgressCommand.java` の `/progress tab` / `/progress jobs` 応答（例: 「TAB: 生涯XP=公開 AFK=非公開」「代表Jobsを「…」にしました」「jobsr確認: 一致」）。デザイン側の文言表ができたら差し替える。

### 15.2b 2026-11-15 Combat（`TabFieldKind.COMBAT_CLASS`）実装

| 項目 | 結果 |
|---|---|
| 対象 | `fugu-combat` のみ（`fugu-core-api` の共有APIは変更なし） |
| 追加 | `dev.fugu.combat.tab.CombatClassLookup` / `CombatTabSource` / `CombatTabServiceRegistrar`、`PlayerCombatStore.jobOf(UUID)`、`CombatConfig.tabClassVisible()`、`config.yml` の `tab.class-visible` |
| service登録 | `FuguCombatPlugin.onEnable` で `Bukkit.getServicesManager().register(TabDataSource.class, source, this, ServicePriority.Normal)`。`onDisable` で unregister。既存の `*ServiceRegistrar` と同じ形（`TraderStateServiceRegistrar` など） |
| 読み取り | `read(TabQuery)` は `query.targetId()` の保存値だけを in-memory の `PlayerCombatStore` から読む。`Player` オブジェクト不要、YAML再読込なし、Bukkit API呼び出しなし、viewer値のfallbackなし |
| 状態 | Hunter選択済み=`VISIBLE`（表示名「ハンター」）/ 行なし=`NONE` / 未実装のFarmer・Miner=`NONE`（動く職に見せない）/ `tab.class-visible: false`=`HIDDEN`（値なし）/ 保存値の読み取り失敗=`UNAVAILABLE` / 表示名なし=`UNKNOWN` |
| Lv | 作らない。`supportedKinds()` は `COMBAT_CLASS` のみ、sliceのfieldも1件 |
| 単体 | `:fugu-combat:test` 43件 PASS / 0 fail / 0 skip（新規 `CombatTabSourceTest` 7件、既存36件）。実行 2026-11-15 |
| 新規テスト | Hunter=VISIBLE、行なし=NONE、Farmer/Miner=NONE、`class-visible: false`=HIDDEN（生値なし）、読み取り例外=UNAVAILABLE、viewer-target分離（viewerの職をtarget行に出さない）、sliceのquery一致・kind1件・Lv fieldなし |
| 対象外 | `fugu-tab` 本体、TAB 6.1.0 実機、`groups.yml`、Core / DiscordHub / RPG / Jobs の実体サービス。**ライブ確認は別担当** |
| 判定 | **Combat分の単体PASSのみ。B-134は未CLOSED。** 実機2回連続PASS・TAB行表示は未実施 |
| 本番・実DB・playerdata・bags・git | 未変更。コミットなし |

補足: 戦闘職名の**公開可否は Combat の config 1箇所**（`tab.class-visible`、既定true）で決め、enable時に1回だけ読む。プレイヤー単位のopt-out（cash / 生涯XP / AFK）は `fugu-tab` の `TabPrivacyStore` の担当で、Combat は持たない。`fugu-tab` 側の `TabDataMerger` で `HIDDEN` が最優先になるため、後からプレイヤー単位の非公開を足しても上書きされない。

### 15.3 2026-11-15 Discord Hub（presence / opt-out / VC）実装

| 項目 | 結果 |
|---|---|
| 対象 | `fugu-discord-hub` のみ。`fugu-core-api` の型は変更していない。本番・実DB・playerdata・bags・既存検証サーバー・秘密・gitは未変更 |
| 追加 | `presence/PresencePrivacyStore`（opt-out永続化）、`presence/VoiceStateTracker`（VC状態のTTLキャッシュ）、`presence/DiscordSrvVoiceLookup`（DiscordSRV同梱JDAの反射）、`presence/PresenceViewService`（`TabDataSource`、providerId=`discord`） |
| 変更 | `PresenceBridge` に時計注入（既定は従来の`System.currentTimeMillis`、TTLテスト用）、`FuguDiscordExpansion` はopt-out時のみ`hidden`、`FuguDiscordHubPlugin` にservice登録・poll拡張・`/discordstatus`、`config.yml`、`plugin.yml`、`build.gradle.kts` |
| 保存場所 | `plugins/FuguDiscordHub/presence-privacy.yml`。**opt-outしたUUIDだけ**を `presence.<uuid>: hidden` で持ち、無いentry=既定公開。temp→`ATOMIC_MOVE`（不可なら`REPLACE_EXISTING`）。保存失敗時はメモリもファイルも変更前のまま、コマンドは失敗を表示する。破損ファイルは全員非公開（fail-closed）にし、書込みも拒否する（部分的な上書きで消えた人を公開しないため）。Core座標設定へは複写しない |
| service登録 | `Bukkit.getServicesManager().register(TabDataSource.class, presenceViewService, this, ServicePriority.Normal)`、`onDisable`でunregister。`supportedKinds()={PRESENCE,VOICE}`。`read(query)`は**`query.targetId()`だけ**を読み、viewerの値へfallbackしない。30秒pollのin-memoryキャッシュだけを読み、TAB周期ではJDA/APIを呼ばない |
| opt-out | 既定は公開。`/discordstatus status|toggle`（`fugu.discord.status.toggle`、既定true）。opt-out中はPRESENCEとVOICEとも`HIDDEN`（値なし）。pollは対象をスキップし、既存キャッシュも即時clearする。解除後は次回poll（最大30秒）で再取得 |
| VC判定 | DiscordSRV 1.30.5の実jarを`javap`で確認: `VOICE_STATE` CacheFlagと`GUILD_VOICE_STATES` intentは既定で有効、`DiscordSRV.getMainGuild()`、`Member.getVoiceState()`、`GuildVoiceState.getChannel()` が存在（JDAは`github.scarsz.discordsrv.dependencies.jda`へ同梱）。**`getChannel()`を呼べてnullを返したときだけ`NOT_IN_VOICE`**。メソッド欠落・`IllegalStateException`（VOICE_STATEキャッシュ無効）は`UNSUPPORTED`、それ以外の失敗・未取得・未リンクは`UNKNOWN`。channel名・game/custom statusは読まない・保存しない・出さない |
| 既存維持 | invisible→OFFLINE（既存`normalize`/`parse`不変）、Discord idleはAFKに使わない（AFKは提供しない）、Discordだけの相手を一覧へ追加しない、`%fugudiscord_presence%`は残す（opt-out時のみ`hidden`）、handshake `0.1.0` / media v1 / protocol不変 |
| 依存変更 | `fugu-core-api`を`implementation`（fat jarへ同梱）から`compileOnly`へ変え、`plugin.yml`を`depend: [FuguCore]`にした。**理由**: ServicesManagerは`Class<?>`の同一性で引くため、core-apiを二重同梱すると`fugu-tab`（FuguCore経由でロード）と別Classになりserviceが引けない。**`dev.fugu.api.tab`を含むFuguCore jarを先に配置する必要がある**（未配置だとHubが`NoClassDefFoundError`で起動しない） |
| 単体 | `:fugu-discord-hub:test` **89件 PASS / 0 fail / 0 skip / 18 suites**。新規35件（`PresencePrivacyStoreTest` 8、`VoiceStateTrackerTest` 9、`PresenceViewServiceTest` 12、`DiscordSrvVoiceLookupTest` 5、`PresenceBridgeTest`のTTL 1）。実行 2026-11-15 |
| 新規テスト観点 | 既定公開／opt-out永続化と再読込／公開へ戻すとentry削除／保存失敗で状態不変／破損YAMLは全非公開＋書込み拒否／書込みファイルは1つだけ。presence・VC・期限切れ→UNKNOWN（VC外にしない）・未取得UNKNOWN・UNSUPPORTED・VC無効UNSUPPORTED・viewer/target分離・opt-outで値なし／channel名を含まない。VC反射は「null証明時だけNOT_IN_VOICE」と「DiscordSRV不在はUNKNOWN」 |
| 実機 | **未実施（別担当）**。実DiscordSRVでのVC入退室、`getChannel()`の実null、cache無効時のUNSUPPORTED、リンク済み実アカウントでの表示は未確認。ライブ取得はこの作業に含めない |
| 判定 | **Discord Hub分の実装・単体PASSのみ。B-134は未CLOSED。** TAB実機2回連続PASS・Core TAB consumer・`groups.yml`新seedは未実施 |

残件（Discord Hub分）:
- 使い捨て環境で、VC入室→`IN_VOICE`、退出→`NOT_IN_VOICE`、未リンク→`UNKNOWN`、DiscordSRV停止→`UNKNOWN`、`voice-state-enabled: false`→`UNSUPPORTED` を確認する。
- FuguCore（tab API入り）→ FuguDiscordHub → FuguTab の順で配置する。FuguCoreが古いとHubは起動しない。
- 30秒pollのJDA反射がメインスレッドでTPSに与える影響を実機で見る（3人・20人）。
- `/discordstatus` の権限と文言の最終確認（デザインは触らない）。
- `fugu-tab` 側の`TabDataMerger`で、provider欠落時が`UNAVAILABLE`、値未生成が`UNKNOWN`、opt-outが`HIDDEN`のままになることを結合確認する。

### 15.4 2026-11-15 Distribution（TAB seed / 差分・適用 / 静的検証）

担当範囲は **`distribution/` とこの計画書だけ**。Core TAB本体・実機TAB/PAPI・stage・本番・実DB・playerdata・bags・秘密・gitは未変更。**実際のTarget（検証 `26.2` / 本番 `26.2 - コピー`）へは適用していない。**

#### seedの差分

計画時のseed（6行）:

```yaml
_DEFAULT_:
  tabprefix: "&8[&b%fugudiscord_presence%&8] "
  tagprefix: "&8[&b%fugudiscord_presence%&8] "
  customtabname: "%player%"
```

新seed（`distribution/configs/tab/groups.yml`、UTF-8 BOMなし・CRLF・1332 bytes・SHA256 `4cfd47f837948aadc6686ab751295366ed76a91b73f775bfcf0ad2b887c3068d`）:

```yaml
_DEFAULT_:
  tabprefix: "&8[&b%fugutab_row_presence%&8] "
  tagprefix: "&8[&b%fugudiscord_presence%&8] "
  customtabname: "%player% &8[&7%fugutab_row_class%&8] &8[&7%fugutab_row_jobs%&8] &8[&7%fugutab_row_coords%&8]"
```

| 変更 | 理由 |
|---|---|
| `tabprefix` を `%fugudiscord_presence%` → `%fugutab_row_presence%` | 旧placeholderはviewer-scopedで、行の対象者を出せない。`fugutab` は行の対象者だけを読む。 |
| `tagprefix` は従来の `&8[&b%fugudiscord_presence%&8] ` のまま | `tagprefix` は**頭上のネームタグ**で、`tabprefix`（プレイヤーリスト）とは別機能。今回の対象はリストだけなので、nametagを空にしたり消したりしない。 |
| `customtabname` に戦闘職・Jobs代表＋他件数・現在地を追加 | ユーザー承認の一覧に合わせる。`%player%` はTAB組み込みで、snapshotの1秒待ちで空名になるのを避ける。 |
| コメント追加 | 上書きしないstage、差分/backup/適用、`coords-visible-worlds`、非同期snapshotの注意をseed内にも残す。 |

通常一覧は **`[Discord presence] MC名 [戦闘職] [Jobs代表 +他件数] [現在地]`**。**承認一覧のうち非表示にするのは「共同状態」だけ**（U-1が未定義）。`row_coop` は使わない。VC/AFKは承認一覧の対象外。

- 戦闘職は `fugutab_row_class`。クラス名だけでLvは作らない。未選択 `—`、取得不可 `?`、非公開 `非公開`。
- Jobsは `fugutab_row_jobs`。代表1つ＋他件数（例 `鉱夫 Lv12 +3`）。未加入 `—`、取得不可 `?`。`jobsr` のraw文字列は並べない。
- 現在地は `fugutab_row_coords`。**Coreの `coords-visible-worlds` に明示した通常NORMAL worldだけ**。既定 `[]` では全員 `非公開`。custom worldは既定HIDDEN、spectator/vanish/OP invisibleはHIDDENまたは行除外。
- cash / 生涯XPは `row` に入れない。`TabAggregationService.ROW_KINDS` から除外済みで、B-135のdetailだけ。
- `row` / `row_vc` / `row_afk` / `name` はseedでは未使用。`row` はVC/AFKも含むため使わない。

#### 実装パス（実際に変更・追加したもの）

| ファイル | 内容 |
|---|---|
| `distribution/configs/tab/groups.yml` | 新seed。`_DEFAULT_` の3キーだけ。 |
| `distribution/scripts/test-tab-seed.ps1` | 静的YAML/placeholder照合。BOM・CRLF・タブ・`|`仕切り・キー・`%`対応・`%sync:`・`jobs`誤記・`%jobsr` raw・`None` literal・tagprefix維持・customtabnameの4field・cash/XP/coop/VC/AFK除外・実装placeholderとの一致・stageガードを34項目で確認。 |
| `distribution/scripts/tab-groups-diff.ps1` | 読み取り専用の差分。hash/BOM/行diff/キー差分。exit 0=同一、2=差分、3=無し。本番は `-AllowProduction` 必須。 |
| `distribution/scripts/apply-tab-groups.ps1` | 明示適用。既存は `-ReplaceExisting` が無ければ拒否、`-ConfirmApply` 必須、`groups.yml.bak-yyyyMMdd-HHmmss` を作成し、hash検証して一時ファイル経由で置換。target-only group/keyとtagprefix変更をWARNING。本番は `-AllowProduction` 必須。 |
| `distribution/scripts/stage-prod-26.2.ps1` | ログ文言だけ更新。**「`groups.yml` が無いときだけコピー」の条件は変更していない。** |
| [TAB-SEED-APPLY](../ops/TAB-SEED-APPLY.md) | 適用手順・backup/restore・配備順・未確認事項。 |

#### placeholderと実装の照合

| seedで使う | 実装 | 備考 |
|---|---|---|
| `%fugutab_row_presence%` | `fugu-core-plugin/src/main/java/dev/fugu/paper/tab/FuguTabExpansion.java`（identifier `fugutab`）→ `TabAggregationService.rowField` → `TabFieldText` | `tabprefix`。通常の非同期placeholder。main thread 1秒snapshotのメモリだけを読む。 |
| `%player%` | TAB 6.1.0 組み込み | 名前。 |
| `%fugutab_row_class%` | 同上 → `COMBAT_CLASS` | `customtabname`。戦闘クラス名のみ。 |
| `%fugutab_row_jobs%` | 同上 → `JOBS_PRIMARY` + `JOBS_DETAIL` | `customtabname`。代表1つ＋`+N`。RPGの `JobsSummary` 経由で、`jobsr` rawではない。 |
| `%fugutab_row_coords%` | 同上 → `COORDINATES`（`TabCoordinatesSource` / `TabCoordinatePolicy`） | `customtabname`。許可worldだけ。既定は `非公開`。 |
| `%fugudiscord_presence%` | `fugu-discord-hub/.../presence/FuguDiscordExpansion.java` | `tagprefix` の従来表示。opt-out時は `hidden`。 |

- `fugu`（難易度）は使わない。`%sync:` も使わない。
- 行のplaceholderは**非同期**で呼ばれる。`FuguTabExpansion` は `Bukkit.getPlayer` / `getLocation` / `getInventory` / DB / playerdata を読まず、main thread snapshot と provider のメモリキャッシュだけを読む。
- 未対応paramと `null` は空文字。placeholder名をliteral表示しない。TAB側は空または固定マスクを使う。
- Jobsは **`jobsr`** が正しいidentifier。`jobs` と書かない。0職は `None` で、`None` をjob名にせず **Jobsの取得status** で未加入（`—`）を決める。取得不可は `?`。
- **`tabprefix`（プレイヤーリスト）と `tagprefix`（頭上のネームタグ）は別機能。** 今回の変更はプレイヤーリストだけ。`tagprefix` は従来のpresence表示を維持し、空にしない。

#### 静的テスト結果（2026-11-15）

```text
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\test-tab-seed.ps1
RESULT PASS（34項目）
```

- BOMなし / CRLF / タブなし / `|` 仕切りなし / `_DEFAULT_` 1つ / キーは3つだけ / `%` の対応 / `%sync:` なし / `fugucoords` なし / `%jobs`・`%jobsr` 誤記なし / `None` literalなし。
- `tabprefix` は `%fugutab_row_presence%` のみ。`tagprefix` は空でなく、従来の `%fugudiscord_presence%` のみ。`customtabname` は `%player%`＋`row_class`＋`row_jobs`＋`row_coords` の4field。
- cash / 生涯XP / 共同状態 / VC / AFK / `row` / `name` が通常一覧に入っていないこと。
- `FuguTabExpansion.getPlaceholders()` に `row_presence` / `row_class` / `row_jobs` / `row_coords` が実在し、`FuguDiscordExpansion` が `fugudiscord_presence` を実装し、opt-out時に `hidden` を返すことをソースから照合。
- stageの `if ((Test-Path $GroupsSeed) -and -not (Test-Path $GroupsOut))` ガードと、旧ログ文言の消滅を確認。
- 追加で SnakeYAML 2.2（Gradleキャッシュ、リポジトリ外の一時Java）でパースし、rootは `_DEFAULT_` のみ、3キーと各値を確認。
- Javaは変更していないため、このレーンではGradleの単体テストを実行していない。既存の `FuguTabExpansionTest` に `row_presence` → `オンライン` のケースがあり、§15.1aの単体PASSに含まれる。

#### 差分・適用スクリプトの使い捨て試験（実Targetなし）

`%TEMP%\opencode\b134-tab-*` の空フォルダでだけ実行した。

| # | 操作 | 結果 |
|---|---|---|
| 1 | ファイル無しでdiff | exit 3 `STATE missing`、書き込みなし |
| 2 | ファイル無しでapply（`-ConfirmApply` なし） | exit 2、書き込みなし |
| 3 | ファイル無しでapply（`-ConfirmApply`） | exit 0、seedをコピー |
| 4 | 同一ファイルでdiff | exit 0 `STATE identical` |
| 5 | `tagprefix` をカスタムに変えてdiff | exit 2、該当行とhashを表示 |
| 6 | 既存ありでapply（`-ConfirmApply` のみ） | exit 2、**カスタムを保持** |
| 7 | 既存ありでapply（`-ReplaceExisting` のみ） | exit 2、**カスタムを保持** |
| 8 | `-ReplaceExisting -ConfirmApply` | exit 0、tagprefix変更WARNING、`groups.yml.bak-*` 1個、適用後hash=seed hash |
| 9 | 計画時の旧seed（presence+nameのみ）でdiff→apply | diff exit 2でtabprefix/customtabnameの差分を表示、apply exit 0、backup 1個、適用後hash=seed hash |

#### 未実施（この担当の外）

- 実際の検証/本番 `Target` へのdiff/apply/restore。
- stage実行と、既存 `groups.yml` がstageで不変であることの実機確認。
- TAB 6.1.0 + PAPI 2.12.3 の実機で `%fugutab_row_presence%` / `row_class` / `row_jobs` / `row_coords` が**行の対象者**を出し、literalが残らないこと。
- `coords-visible-worlds` を設定した場合の現在地表示、設定しない場合の `非公開`。既定は `[]`。
- Jobs停止時の `?`、0職の `—`、代表1つ＋他件数、戦闘職の `—` / `?` / 非公開。
- Companion未導入/旧clientでの通常一覧、20人負荷、クライアントの折返し・見た目（最終合否はユーザー）。
- 単体・統合・実機2回連続PASS。**B-134は未CLOSED。**

**残存リスク**: `coords-visible-worlds` を設定しない限り現在地は全員 `非公開`（安全側だが、座標列を期待する場合はCore設定が必要）。`FuguCore` が古い/`tab-expansion-enabled: false` のままseedを適用すると `fugutab` のplaceholderがliteralで残るため、`/fugu tab status` とPAPI解決を先に確認する。既存 `tagprefix` が独自カスタムの場合は全置換で消えるため、WARNING・diff・backup・明示操作を必須にする。`fugu-tab` 本体が将来 `fugutab` を登録する場合は、Core側の `tab-expansion-enabled: false` にする（二重登録はPAPIが拒否する）。

**残存リスク（予定）**:
- 残るユーザー決定は**共同状態の定義のみ**。代表Jobs 1つ、private world既定HIDDEN、AFK明示操作、索引は新規参加分のみは決定済み。
- 索引は新機能導入後のjoinから。既存プレイヤーがオフライン検索に出ない期間がある。
- 名前変更後の旧名検索はv1で保証しない（UUIDは不変）。
- TAB/PAPIの行placeholder（`%fugutab_row_*%`）の仕様が変わると行が壊れる。version pinとスパイクが必要。relationalは別スパイク。
- Discord presence/VCはTTL依存。未取得は「未定」で、VC外ではない。

### 15.5 2026-11-15 独立統合検証（B-134全体・未CLOSED）

独立サブエージェントが、**新規の使い捨て環境**で製品コードを変更せずに統合検証した。本番・既存検証サーバー・実DB・`playerdata`・`bags.yml`・秘密は参照・変更していない。git commitもしない。

#### 環境

| 項目 | 値 |
|---|---|
| ルート | `C:\Users\12100f\AppData\Local\Temp\opencode\b134-verify\server` |
| 接続 | `127.0.0.1:12234`、RCON `127.0.0.1:25581`、offline-mode、新規ワールド・新規DB |
| ボット | `fugubot1` / `fugubot2` / `fugubot3` のみ |
| Discord | 実DiscordSRV/JDAは使わず、トークンなし・ネットワークなしの使い捨てスタブ。実Discordへ接続していない |
| 固定jar | Paper `3AB75366…` / TAB `14FE9601…` / PAPI `FDE03259…` / Jobs `B05914C6…` / CMILib `E7FC2613…` / VaultUnlocked `BD9E7A31…` |
| 製品jar | FuguCore `3E10BB3C…` / FuguRpg `E7734A6B…` / FuguCombat `2AAC9019…` / FuguDiscordHub `F657EC13…` |
| 補助 | 使い捨ての `B134Verify`（ServicesManager/座標/ゲームモードの操作）と `WorldBootstrap`（Coreのsoftdepend順を利用するためplugin名だけ `VaultUnlocked`）、DiscordSRVスタブ。製品コードではない |
| TAB/PAPI設定 | 通常行を全field確認するため、使い捨て環境の `groups.yml` は `customtabname: "%fugutab_row%"`、headerは `%fugutab_name%` / `%fugutab_row_coords%`。製品seedは別途 `seedlive` で確認 |
| 使い捨て設定 | `coords-visible-worlds: [world, nethertest, endtest]`（nethertest=NETHER / endtest=THE_END を作り、Coreが除外することを確認）、`tab.afk-seconds: 300`、`jobs-papi-check-seconds: 2`（既定10の代わり。F-2の再現を6秒で行うため。旧 `jobs-papi-check-ticks` 互換）、`link-required: false`、summary/emoji off、JobsのMiner/Builder `rejoinCooldown: 0`。いずれも使い捨て環境だけの設定で、製品設定は変更していない |

#### 2回連続の結果（同一ビルド・同一設定）

| 実行 | 結果 | ログのERROR/SEVERE/Exception | async Bukkit警告 |
|---|---|---|---|
| run1（新規ワールド/DB、directory 0人から） | **94 PASS / 6 FAIL** | 0 | 0 |
| run2（同じDB/ワールドで再起動、directory 3人から） | **94 PASS / 6 FAIL** | 0 | 0 |

6 FAILは両方で同一の製品側の未達で、環境差・フレークではない。**B-134の完了条件は満たしていないため未CLOSED。**

補助フェーズ:

| フェーズ | 結果 | 内容 |
|---|---|---|
| `jobsabsent`（Jobs/CMILib jarを外して起動） | 3/3 PASS | Jobs行は `?`、`/progress jobs` は「Jobsから取得できません（?）」、detailは `JOBS_PRIMARY=UNAVAILABLE`。`—` と偽らない |
| `escape`（Jobsの略名を `M\|%ner` にした使い捨て設定） | 3/3 PASS | 行/FGT1とも `M/％ner`。FGT1の `\|` 区切りは4個のまま、値に生の `\|`・`%` なし |
| `seedlive`（製品seed `distribution/configs/tab/groups.yml`） | 3/3 PASS | 行は `[オンライン] MC名 [クラス] [Jobs] [座標]`。viewerは他targetの値を表示。VC/AFK列は出ない（§15.4の判断どおり） |
| `groups-tools`（diff/apply/backup/restore/本番拒否） | 7/7 PASS | 既存は無指定で不変、`-ReplaceExisting -ConfirmApply` でbackup+置換、restoreで元hash、無い場合だけseed、本番風パスは拒否 |
| `test-tab-seed.ps1` | 34項目 PASS | seedのBOM/CRLF/`%`/キー/`%sync:`/`jobs`誤記/`%jobsr` raw/cash・XP・VC・AFK除外/stageガード |

#### 確認できたこと（PASS）

| # | 確認 | 実測 |
|---|---|---|
| 1 | 起動順・Class load・ServicesManager | `FuguCore` が `FuguDiscordHub` より先にload/enable。TAB/RPG/CombatはCore後。`FuguDiscordHub` はcore-apiを同梱せず起動し、`NoClassDefFoundError` なし。`TabDataSource` は **5件**（`rpg` / `combat` / `discord` / `core-coords` / `core-cash`）が型付きで取得でき、各 `read` は同じqueryを返した |
| 2 | PAPI async・viewer/target | `%fugutab_row_coords%` / `%fugutab_row%` を非同期タスクから実行し、`primary=false` で値が返り例外なし。行は対象者、headerはviewerの実値。`%sync:` と `%fugu_` はTAB設定に無い |
| 3 | Jobs | 0職=`—`、1職=`M Lv1`、2職はjoin順で `B Lv1 +1`。代表選択・clear・leave・rejoinで保存代表が復元。`Lv0` の捏造なし。Jobs停止時は `?` |
| 4 | 座標 | PUBLIC=`world 100 -60 -200`、APPROXIMATE=`world 100 -100 -200`、HIDDEN=`非公開`。許可NORMAL `world` のみ表示。未許可NORMAL `buildworld` と、許可リストに書いたNETHER/ENDはHIDDEN（起動ログで `visible worlds=[world]`）。spectator/vanish/OP invisibleは行テキスト空・座標HIDDEN・detailに座標なし |
| 5 | cash/生涯XP・opt-out | FGT1 detailでtargetのcash（minor）と生涯XPを確認。viewerの値は入らない。本人opt-outで `CASH_MINOR=HIDDEN` / `LIFETIME_XP=HIDDEN`、値なし。行にもcash/XPなし。Discord opt-outでPRESENCE/VOICEがHIDDEN。VCは `IN_VOICE` / `NOT_IN_VOICE` / `UNKNOWN` / `UNSUPPORTED` を区別 |
| 6 | AFK | 実時間 **315秒** の無操作で `活動中` → `AFK`。その間もTAB更新は継続（TABを見るだけでは復帰しない）。明示的なジャンプで `活動中` に復帰。Discord `待機` とAFKは別 |
| 7 | 索引 | 新規DBはjoin前 `directory=0人`。joinで3人、quitで行を残してlastSeen更新、再起動後も3人。完全一致/大小文字/前方一致（`fug` は3件でAMBIGUOUS）/索引外NOT_FOUND。未登録UUIDの照会で行は増えない。`first_seen` はrun1/run2で不変、UUIDも不変。backfillなし |
| 8 | FGT1 | nonce完全一致、1人分、target UUID。viewer→targetとtarget→viewerの両方向で値が逆転しない。`\|` 区切り4個、非公開値なし。FGT1にDiscord ID・channel名・stub値なし。別クライアント（bot3）の履歴にFGT1/他人のXPなし。opt-out本人の履歴に自分の伏せたXPなし。`M\|%ner` の値は `M/％ner` にescapeされる |
| 9 | 2回連続 | run1/run2とも94 PASS/6 FAILで同一。jar SHA・TAB/PAPI版・groups hashを保存。ログのERROR/SEVERE/Exception 0、async Bukkit警告0 |

#### 未達・製品問題（両runで再現）

| # | 事象 | 実測値 | 影響 |
|---|---|---|---|
| F-1 | 1職の行に `+0` が付く | `fugubot2 … — M Lv1 +0`、leave後 `fugubot3 … — B Lv1 +0` | §7.4/§15.4の「代表1つ＋他件数」と例 `鉱夫 Lv12 +3` に対し、0件を明示するのは余計。`JobsSummary.otherCount` が0でも `TabFieldText.jobsLine` が `+0` を連結する |
| F-2 | jobsr不一致の行が `未定` でなく `?` | `/progress jobs` は「jobsr確認: 不一致（TABは未定）」、行は `fugubot2 … — ?` | §7.4/§15.2の「不一致は未定」と不一致。`TabFieldText` が `JOBS_PRIMARY` の `UNKNOWN` を `?`（取得不可）に落としている。FGT1 stateは `UNKNOWN` |
| F-3 | spectator/vanishの行が一覧から消えない | 行テキストは空だが `bot.players` に `fugubot1,fugubot2,fugubot3` が残る | T-6/§14の「行ごと除外」「存在を漏らさない」を満たさない。空名のentryとして人数・UUIDが見える。実装は§15.1aの「row空」まで。**→ §15.6 で `hidePlayer` により通常viewerのUUIDリストごと除去。解消（2026-11-15、Temp 2回連続）。** |
| F-4 | 非表示のオンライン対象がoffline扱い | spectatorの `fugu tab detail` が `online:0` と `lastSeen` を返す | `onlineSummary` が空のとき `TabDirectory` にfallbackするため、オンラインのspectator/vanishがオフラインに見える。B-135がlastSeenを出すと誤表示になる |
| F-5 | Discord presenceの `UNKNOWN` が「未定」でなく生の `UNKNOWN` | run1の行 `fugubot3 UNKNOWN …`、製品seedの行 `[UNKNOWN] fugubot3 …` | §7.5の「UNKNOWNは未定」と不一致。`PresenceViewService` が `UNKNOWN` を `VISIBLE` のtextとして返し、`TabFieldText` が `UNKNOWN` をそのまま出す |
| F-6 | VC `UNSUPPORTED` の表示が汎用 `未定` | detailは `VOICE=UNSUPPORTED`、行は `未定`（`VC未定` ではない） | 「VC外」ではない点は満たすが、VC列の文脈が落ちる。軽微 |

追加の実測メモ:

- `jobsr` の整合チェックは、使い捨て設定で `jobs-papi-check-seconds: 2` にして6秒以内に不一致を再現した。既定の新キーは10秒で、`tab.jobs-refresh-ticks` の周期に換算して実行する。旧 `jobs-papi-check-ticks` は明示設定時のみ「1秒周期の回数」としてそのまま維持する（互換）。旧キーの0/負/不正も無効化ではなく安全な10周期（10秒相当）として扱う。秒と周期は混同しない。製品設定は変更していない。
- `FuguDiscordHub` の起動ログは `0.1.0-S0`。jar名/計画の `0.1.0-S4` と一致しない（plugin.ymlのversion展開）。
- 製品seedはVC/AFK/共同状態を通常行に出さない。§15.4の判断どおりだが、§7.1の行field表（VC/AFKを含む）とは差分。`%fugutab_row%` / `row_vc` / `row_afk` では取得できることは確認した。
- `coords-visible-worlds` のNETHER/END除外は起動ログで確認した。実機の座標行は許可NORMAL `world` と未許可NORMAL `buildworld` で確認した。

#### 未確認（PASS扱いにしない）

- 実際のDiscordSRV/JDAでのVC入退室、リンク済み実アカウント、`getChannel()` の実null、cache無効時の `UNSUPPORTED`。今回はスタブのみ。
- 20人規模の負荷、クライアントの折返し・見た目（最終合否はユーザー）。
- V13→V14の既存DB昇格、migration失敗時の既存table保護。
- stage実行と、既存 `groups.yml` がstageで不変であることの実機確認（`test-tab-seed.ps1` の静的ガードのみ）。
- TABの `%rel_*%` / `fugu.tab.see-vanished` のviewer別除外（v1は未実装）。
- Jobs以外のprovider停止（Discord/RPG/Combat/Core）時の結合。Jobs停止は確認済み。
- TTL切れsnapshot、teleport直後の1秒遅れ、名前変更後の旧名検索。

#### 証拠（Temp。リポジトリには入れていない）

`C:\Users\12100f\AppData\Local\Temp\opencode\b134-verify\evidence\`:

- `run1.json` / `run2.json` — 全step（PASS/FAIL）、snapshot、FGT1、jar/config hash、Providers、起動ログ抜粋、ログhealth
- `run1-latest.log` / `run2-latest.log`、`run1-startup-latest.log` / `run2-startup-latest.log`
- `run1-db.json` / `run2-db.json` — `player_directory` のschema・行・first/last seen
- `run1-commands.json` / `run2-commands.json` — RCONコマンドと応答
- `jobsabsent.json` / `escape.json` / `seedlive.json` / `groups-tools.json` / `test-tab-seed.txt`
- `groups-tools.txt`（生ログ。文字化けを含むためJSONを正とする）

再実行スクリプトは `C:\Users\12100f\AppData\Local\Temp\opencode\b134-verify\` の `verify.mjs` / `jobsabsent.mjs` / `escape.mjs` / `seedlive.mjs` / `groups_tools.py`。製品コードではない。

**判定: 独立統合検証は完了。主要9項目のうち、起動/API/座標/opt-out/AFK/索引/FGT1/2回連続は確認できたが、F-1〜F-5の未達があるためB-134は未CLOSED。F-1〜F-5を直した同一ビルドで再実行が必要。**

### 15.6 2026-11-15 vanish / spectator の実体非表示（F-3、ユーザー選択）

ユーザーが **「spectator / vanish の実体も通常viewerから隠す」** を選択した。方針は `unlistPlayer` ではなく **Bukkit `Player#hidePlayer(plugin, target)`**。`hidePlayer` がUUIDリストからもentryを消すことを受入とし、以前の「`listed=false` を基準にする」判定は使わない。今回の範囲は **entity表示とTABからの隠し**だけで、`/list`・チャット・join通知まで含む新しいvanish製品ではない。

#### 15.6.1 使い捨てスパイク（hidePlayerの実測）

Temp `C:\Users\12100f\AppData\Local\Temp\opencode\b134-vanish` の新規サーバー（`127.0.0.1:12334`、新規ワールド、TAB 6.1.0 / PAPI 2.12.3 / VSpikeのみ）。ボットは `fugubot1`〜`fugubot3`。VSpikeは製品コードではない。

| # | 確認 | 実測 |
|---|---|---|
| 1 | `hidePlayer(plugin,target)` 後の通常viewer | `canSee=false`。entityが消え、**`bot.players[target]` 自体がundefined**（player-infoのUUID entryも除去）。`isListed` は **trueのまま**（判定に使えない） |
| 2 | 対象者自身 | 自分と他プレイヤーはそのまま見える。自分自身はhide対象にならない |
| 3 | 第三のviewer | 影響なし |
| 4 | plugin所有権 | `self` と `PlaceholderAPI` の2所有者でhide→`self`だけshowしても `canSee=false` のまま。両方showで復帰。**他pluginのhideをshowで奪わない** |
| 5 | 同一pluginの二重hide | hide×3→show×1で**復帰**（参照カウントの負値なし） |
| 6 | 透明ポーション | `isInvisible=true` でも `canSee=true` / `isListed=true` / entityあり。**vanishではない** |
| 7 | spectator | hide前は `canSee=true`。ただし**entityはバニラで既に通常viewerに出ない**（UUID entryは残る）。`hidePlayer` でentryも消える |
| 8 | 再接続 | hide状態は接続に紐づき、**再参加でリセット**される。ledgerをquitで消さないと再hideしない |
| 9 | plugin disable | **Bukkitは所有pluginのhideを解除しない**。disable後もentityは隠れたまま（spikeの`disable`で確認）。よって`stop()`で明示`showPlayer`が必要 |

証拠: `b134-vanish\evidence\phase1.json`（20 step、19 PASS / 1 FAIL。FAILは#9の「disableで残る」を意図的に記録したもの）。製品判定には使わない。

#### 15.6.2 実装（Coreの`tab`パッケージのみ）

| ファイル | 内容 |
|---|---|
| `TabVanishState.java`（新規） | vanish判定の唯一の定義。`GameMode.SPECTATOR` と metadata **`vanished` / `vanish` がtrue**だけ。`player.isInvisible()` は**読まない**。未導入製品のmetadataは仮定しない |
| `VanishHideLedger.java`（新規） | 自pluginがhideした(viewer,target)だけを保持。`HIDE/SHOW/NONE`、二重hideなし、hideしていないshowなし、失敗時のrevert、quit/disableの一括除去。Bukkit非依存 |
| `VanishVisibilityService.java`（新規） | main thread 1秒（既定20 ticks）。`hidePlayer`/`showPlayer`だけを担当。`fugu.tab.see-vanished`（既定op、未登録node）のviewerは除外。joinで1tick後に再適用、quitでledger除去、`stop()`で全hideをshow |
| `TabSnapshotService.java` | `isInvisible()` を廃止し `TabVanishState` を使用。透明ポーションはrowも座標も隠さない |
| `TabCoordinatePolicy.java` | `Input` の `invisible` を `vanished` に改名（判定自体は同じOR）。javadocを修正 |
| `TabCoreServices.java` | `install()` でserviceを生成・起動、`stop()` の先頭で復帰。既存のTAB初期化だけを変更（`FuguCorePlugin.java` は未変更） |
| `TabCommand.java` | `/fugu tab status` に `vanish-hide` / `pairs` / `hide` / `show` / `restored` を追加 |

- 設定は `tab-hide-vanished`（既定true）と `tab-hide-vanished-interval-ticks`（既定は snapshot interval）。**`config.yml` は編集していない**（B-136と競合しないため。キーが無くても既定で有効）。
- TAB行の描画（`TabSnapshotService` / `TabAggregationService`）とentity非表示（`VanishVisibilityService`）は別クラス。detail/opt-out/last seenのロジックは変更していない。
- 所有権: hideのownerは常に `FuguCore`。他pluginが同じtargetをhideしている場合、こちらの`showPlayer`では復活しない（スパイク#4）。他pluginの`showPlayer`でこちらのhideが消えることもない（ownerが別）。
- 座標だけを隠す条件（private world / `coords-visible-worlds` 外）では**entityを消さない**。`VanishVisibilityService` はworldを見ない。

#### 15.6.3 単体

`--init-script` で他担当のGradle出力と分離して実行（共有`fugu-build`を上書きしないため）。

```text
:fugu-core-plugin:test --tests "dev.fugu.paper.tab.*"
本機能の追加直後: 89件 PASS / 0 fail / 0 skip
最終ツリー（並行担当のTabFieldTextテスト1件追加後）: 90件 PASS / 0 fail / 0 skip
```

新規13件 = `TabVanishStateTest` 4（spectator / metadata / 透明ポーション非該当 / 既知キーだけ）＋ `VanishHideLedgerTest` 9（二重hideなし、hide前showなし、self除外、viewer独立、quit viewer/target、失敗revert×2、drain）。既存76件もPASS。最終90件は、並行して別担当が追加した `TabFieldText` の1件を含む（本機能は同クラスを変更していない）。

#### 15.6.4 使い捨て実機（2回連続、fresh world / fresh DB）

環境: `C:\Users\12100f\AppData\Local\Temp\opencode\b134-vanish\server2`、`127.0.0.1:12335`（RCON 25583）、offline、**各runの前にworld 6個と `plugins/FuguCore` を削除**。TAB 6.1.0 + PAPI 2.12.3 + FuguCore（今回のjar）。ボットは `fugubot1`〜`fugubot3`。jar 17,435,885 bytes / SHA256 `686F4894C49CD62D3C9F5E11CA55F48368C3B91E41B07215E43A07BDD78CB46C`。

| 実行 | 結果 | ログ |
|---|---|---|
| run1（fresh） | **24 PASS / 0 FAIL** | ERROR 1（Paperの既知 `No key layers`、機能と無関係）、Exception 0、async Bukkit警告 0 |
| run2（fresh、同一jar） | **24 PASS / 0 FAIL** | 同上 |

主な実測（両run一致）:

| 確認 | 実測 |
|---|---|
| spectatorの通常viewer | `fugubot1` / `fugubot3` の `bot.players` から `fugubot2` が**消える**（entityもentryもなし）。10秒間 0.5秒ごとに監視して再追加なし。`pairs=2 hide=2` のまま増えない（二重hideなし） |
| spectator本人 | `fugubot1` / `fugubot3` と自分自身は見える |
| TAB行 | `/fugu tab row fugubot2` は空。detailは `online:1` で全field `HIDDEN`（F-4の修正を維持） |
| survivalへ復帰 | entityとentryが戻る。`pairs=0 show=2` |
| `vanished` metadata | onでhide、offで復帰。`vanish` キーも同じ実装 |
| **透明ポーション** | `targetInvisible=true` / `canSee=true` / entity・entryあり / `pairs=0` / TAB rowは**空でない**。隠さないことを確認 |
| `fugu.tab.see-vanished`（op） | opのviewerだけentityとentryが見え、通常viewerはhide。`pairs=1`。deopで再hide |
| FuguCore disable | hide中にdisable→`stop()`の`showPlayer`でentityとentryが復帰。enableで再hide。**Bukkit任せでは残る**ことをスパイク#9で確認済み |
| 再接続 | vanishedのままquit→rejoin→次のtickで再hide（ledgerの取り残しなし） |
| `tab reload` | hide中にTABをreloadして6秒待ってもentryは再追加されない（`fugubot1`の`bot.players`から消えたまま） |
| world変更 | vanishedのtargetをNETHERへ移動→戻す、viewerをNETHERへ移動→戻す、いずれもhideが維持されentryは再追加されない |

証拠（Temp、リポジトリ外）: `b134-vanish\evidence\phase2-run1.json` / `phase2-run2.json` / `tab-reload.json` / `world-change.json`、`unit\TEST-dev.fugu.paper.tab.*.xml`、`env.json`、`phase2-run1.out.txt` / `phase2-run2.out.txt`。スクリプトは `b134-vanish\phase1.mjs` / `phase2.mjs` / `reload.mjs` / `worldchange.mjs`、VSpike（使い捨て）。製品コードではない。

ライブ実行に使ったjarは2026-11-15 12:51のビルド（上記SHA256）。並行して別担当が `TabFieldText`（F-1/F-2）とRPG `JobsPapiConsistency` を編集中で、その変更はこのライブjarに含まない。本機能は両クラスに依存しない。最終ツリーのTAB単体は90件PASS（15.6.3）。

#### 15.6.5 限界・残存リスク

- **透明ポーションはentity・TAB行・座標のすべてでvanish扱いしない。** 座標は通常の public / approximate / hidden 設定に従う（`isInvisible()` を座標判定からも外したため）。
- op（`fugu.tab.see-vanished`）はentityを見られるが、TAB行は全viewerで空のまま。行のviewer別制御はplaceholderではできない（T-1 / §15.0）。「通常viewerから隠す」の範囲。
- vanish判定は `SPECTATOR` と metadata **`vanished` / `vanish`** だけ。metadataを出さない他vanish製品や、metadataなしの「OP invisible」は**検出しない**（透明ポーションと区別できないため、隠さない側に倒す）。導入製品に合わせたキー追加は別スパイク。
- spectatorはバニラでも通常viewerにentityが見えない。今回の主な改善は**TABのUUID entry（空行）除去**。vanish metadataの場合はentityも消える。
- 他pluginが自前で`hidePlayer`している場合、そのpluginがshowするまでこちらは復活させない（owner分離）。逆に他pluginが `showPlayer(target)`（plugin指定なしの旧API）を使うと、Bukkitの実装によっては全ownerのhideが消える可能性がある。今回は未検証で、互換を仮定しない。
- join直後は最大1秒（次tick）だけ見える窓がある。`PlayerJoinEvent` の次tickで再適用するが、vanish製品がjoin後にmetadataを付ける場合はさらに次tick。
- `/list`・チャット・join通知・コマンド補完は対象外。新しいvanish製品ではない。
- 単体・実機はCoreのTABパッケージとこのシナリオだけ。B-134全体（TAB/PAPI seed、F-1/F-2/F-5、stage、本番）は**未CLOSEDのまま**。manifest / stage / 本番 / 実DB / `playerdata` / `bags.yml` / 秘密 / gitは未変更。

### 15.7 2026-11-16 独立再検証（同一ビルド2回連続、未CLOSED）

独立サブエージェントが、最新ソースを隔離ビルドし、**新しいTemp環境で同一jarを2回連続**実行した。製品コードは変更していない。本番・既存検証サーバー・実DB・`playerdata`・`bags.yml`・秘密・gitは参照・変更していない。

#### 環境

| 項目 | 値 |
|---|---|
| ルート | `C:\Users\12100f\AppData\Local\Temp\opencode\b134-reverify\server` |
| 接続 | `127.0.0.1:12534`、RCON `127.0.0.1:25587`、offline、新規ワールド・新規DB |
| 実行 | run1（fresh）/ run2（fresh。run2の前にworldと`plugins/FuguCore`・Jobs DB・RPG設定を削除） |
| ボット | `fugubot1` / `fugubot2` / `fugubot3` のみ |
| Discord | トークンなし・ネットワークなしの使い捨てスタブ。実DiscordSRV/JDAではない |
| TAB/PAPI設定 | 全field確認用に `groups.yml` は `customtabname: "%fugutab_row%"`。headerは `%fugutab_name%` / `%fugutab_row_coords%` / `%fugutab_row_jobs%` |
| 使い捨て設定 | `coords-visible-worlds: [world]`、`tab-cash-cache-ms: 5000`、`tab.afk-seconds: 300`、`jobs-papi-check-seconds: 10`、`jobs-refresh-ticks: 20`、`link-required: false`、achievement/login/online-bonusは現金検証の分離のためfalse |

固定jar（`distribution/artifacts.lock.json` と一致）: Paper `3AB75366…` / TAB `14FE9601…` / PAPI `FDE03259…` / Jobs `B05914C6…` / CMILib `E7FC2613…` / VaultUnlocked `BD9E7A31…`。製品jar: FuguCore `FA846A5F…` / FuguRpg `0E8E85FD…` / FuguCombat `2AAC9019…` / FuguDiscordHub `884A9F4F…`。run1/run2で全jarのSHA256が一致した。

#### 単体（隔離Gradle出力）

| module | tests | fail | skip |
|---|---:|---:|---:|
| fugu-core-api | 63 | 0 | 0 |
| fugu-core-paper | 109 | 0 | 0 |
| fugu-core-plugin | 174 | 0 | 1（既知の `PlayerdataPathsTest` 環境依存） |
| fugu-rpg | 163 | 0 | 0 |
| fugu-combat | 43 | 0 | 0 |
| fugu-discord-hub | 94 | 0 | 0 |

#### 2回連続の結果

| 実行 | 結果 | ログのERROR/SEVERE/Exception | async Bukkit警告 |
|---|---|---|---|
| run1（fresh） | **129 PASS / 0 FAIL** | 0 | 0 |
| run2（fresh、同一jar） | **129 PASS / 0 FAIL** | 0 | 0 |

両runとも、起動順（Core→Hub/RPG/Combat/TAB）、`TabDataSource` 5件（`core-cash` / `core-coords` / `discord` / `rpg` / `combat`）、PAPIの非同期実行（`primary=false`）、viewer/target分離、directory 0→3人、再起動なしの同一シナリオを確認した。初回run2だけは検証側が「前回DBの残高が残る」前提の金額を期待して4 FAILになった（製品は不変）。fresh用の期待値へ直し、同一jarで再実行して129/0。

#### F-1〜F-5の再確認（両run一致）

| # | 確認 | 実測 |
|---|---|---|
| F-1 | 1職の `+0` なし、複数は `+N`、未加入は `—` | 1職 `M Lv1`（`+0` なし）、2職 `B Lv1 +1`、0職 `—`。代表選択・clear・leave・rejoin後も同じ |
| F-1 | jobsr不一致は未定、取得失敗は`?`、未加入は`—` | 不一致行は `— 未定`、`?` を出さない。detailは `JOBS_PRIMARY=UNKNOWN` で値なし。一致するfakeへ戻すと `M Lv1` に復帰。Jobs停止時は行 `?`、`/progress jobs` は「Jobsから取得できません（?）」、detail `UNAVAILABLE`（別フェーズ3/3 PASS） |
| F-2 | spectator / vanish は entity と UUID entry を通常viewerから隠す | 通常viewer `canSee=false`、`bot.players` からtargetが消える。`isListed` はtrueのまま（§15.6の実測どおり判定に使わない）。op viewerは `canSee=true` でentryも残る。TAB行は全viewerで空、detailは `online:1` で全field HIDDEN |
| F-2 | 復帰 | survival復帰・vanish解除・`/tab reload`・再接続のいずれもentityとentryが戻り、再度vanishすると次tickで再hide。透明ポーション単独は `canSee=true`・entryあり・rowあり・`pairs=0`。private/custom worldは座標だけ `非公開` でentityとentryは残る |
| F-3 | detailのonlineが正しい | spectator/vanishのdetailは `"online":1`。quit後はdirectory経由で `"online":0` と `lastSeen` だけ。取り違えなし |
| F-4 | UNKNOWNはliteral `UNKNOWN` を出さない | presence UNKNOWNの行は `未定`、detailは `"k":"PRESENCE","s":"UNKNOWN"`。opt-outはPRESENCE/VOICE/CASH/XP/AFKとも `HIDDEN` で値なし |
| F-5 | VCの区別 | UNSUPPORTEDは `VC未対応`、UNKNOWNは `VC未定`、VC外は `VC外`。UNSUPPORTEDを `VC外` や `未定` に丸めない |

#### vanish 実体非表示・所有権

| 確認 | 実測 |
|---|---|
| Core disable（`stop()`） | vanish中のtargetが、Core disable後**3秒以内**に `canSee=true` かつentry復帰（`duringEntry=true`）。有効化後は次tickで再hide（`pairs=1`） |
| quit / rejoin | vanishのままquit→rejoinで次tickに再hide。ledgerの取り残しなし |
| `/tab reload` | 6秒待ってもentryは再追加されない |
| 二重owner（別フェーズ） | 7/7 PASS。CoreとB134Verifyの両方がhide→片方のshowでは復活しない。Coreのshowは他ownerのhideを消さず、他ownerのshowもCoreのhideを消さない。最後のownerがshowすると復帰 |

#### Jobs照合の実時間とPAPI回数

`jobsr` を数える使い捨てexpansionで、online 3人の評価回数のみを計測した。

| 設定 | 計測 | 判定 |
|---|---|---|
| 新キー `jobs-papi-check-seconds: 10`、`jobs-refresh-ticks: 10`（0.5秒周期） | 21秒で total=6、perPlayer=`2,2,2`、maxDelta=**10000ms** | 周期を0.5秒に変えても実時間10秒。1人1回/照合 |
| 旧キー `jobs-papi-check-ticks: 10`、`jobs-refresh-ticks: 10` | 16秒で total=9、perPlayer=`3,3,3`、maxDelta=**5000ms** | 旧キーは「回数」のまま（10 cycle × 0.5秒） |

TAB行の更新や行数に比例したplaceholder評価は無く、照合時だけ1人1回だった。

#### seed / stage / 補助

| 確認 | 実測 |
|---|---|
| 製品seedの内容 | `tabprefix` は `%fugutab_row_presence%`、`customtabname` は `%player%`＋`row_class`＋`row_jobs`＋`row_coords`、`tagprefix` は従来の `%fugudiscord_presence%`。SHA256 `4CFD47F8…`、1332 bytes |
| 実seedの反映 | `tab-groups-diff.ps1` exit 2→`apply-tab-groups.ps1 -ReplaceExisting -ConfirmApply` でbackup 1個＋置換。`/tab reload` 後の行は `[オンライン] fugubot1 [ハンター] [—] [world 100 -60 -200]`、viewerは他targetのclass/Jobsを表示。VC/AFK列なし。restoreで元hashへ復帰 |
| groupsツール | 11/11 PASS（diff missing=3、confirmなし拒否、missingへseed、同一diff=0、既存custom保持、replace+backup、restore、本番風パス拒否） |
| `test-tab-seed.ps1` | 34項目 PASS（BOM/CRLF/`%`/キー/`%sync:`/`jobs`誤記/cash・XP・VC・AFK除外/stageガード） |
| stageの実動作 | repoと**SHA256が同一**のstageスクリプト（`7132DE0D…`）をTempの`$Root`へコピーし、preflightだけ0固定のスタブにして実行。groups無しtargetはseed hash `4CFD47F8…` で作成、既存custom targetはhash `1854307F…` のまま**不変**。TAB blockは通過。stage自体はその後、代用のLevelledMobs jar（`rules.yml`なし）でexit 1になるが、TAB blockより後でありgroups判定には影響しない |
| DB | 両runとも `schema_history` に**V14 `player_directory` / V15 `pay`**。`pay_intent` / `pay_notification` は0行、directoryは3行 |
| FGT1 | nonce完全一致、1人分、target UUID、`\|` 区切り4個。cash 200 minor、XP各値、viewer値の混入なし。`M\|%ner` は `M/％ner` にescape（3/3 PASS） |

#### 未確認（PASS扱いにしない）

- 実DiscordSRV/JDAでのVC入退室・リンク済み実アカウント・`getChannel()` の実null。今回はスタブのみ。
- 実クライアントの見た目・折返し、20人規模の負荷。
- サーバー全体の `/reload confirm`。Coreのdisable→enableでライフサイクル復帰は確認した。
- 実際の検証/本番Targetへのstage（Paper artifactがworktreeに無く、manifestのCore SHAもB-092まで古いため）。stageのgroupsガードは上記の同一スクリプトで確認。
- V13→V14の既存DB昇格。今回はfresh DBのみ。
- cashのcommit直後invalidation。今回は本番と同じ5秒cacheの期限後に確認した。
- TABのviewer別行除外（v1は未実装。opはentityを見られるが行は全viewerで空）。
- `isListed` はhide後もtrueのまま。UUID entryの判定はクライアントの`bot.players`で行った。

**判定: F-1〜F-5、Jobs間隔、vanish実体非表示、seed統合の範囲で、同一jarの2回連続PASS。今回の範囲では残る製品FAILを確認していない。ただし上記の未確認が残るため、B-134はCLOSEDにしない。**

## 16. 実装チャットへの依頼文

```text
B-134 TAB DATA の残りを実装してください。計画書は docs/batches/B-134-TAB-DATA.md。

B-134-0（TAB/PAPI/Jobsスパイク）はPASS済み:
1. 通常placeholder `%fugutab_row_*%` が customtabname で対象者を返す。relationalは使わない（必要になった場合だけ別スパイク）。
2. viewer A が B の行を見て、B の名前/class が出ることを確認する。A の値が出たら FAIL。viewer fallback は禁止。
3. 失敗したら実装を止めて報告する。

PASS後:
- Core V14 `player_directory` / `TabDirectory` / `PlayerDirectoryCore`、coordinate read-only view、DiscordHub VC/presence view、RPG XP/Jobs view、Combat class view、CoreのTAB snapshot/PAPI `fugutab`/`/fugu tab` の順で実装する。独立`fugu-tab`は作らない。
- cash/XPは既定公開・個別opt-out。非公開値はsnapshot/detail/clientへ入れない。
- 座標は public/approx100/hidden。custom worldは既定で全部HIDDEN。通常NORMALでも管理者が明示したworldだけ。spectator/vanish/OP invisibleを漏らさない。
- Jobsは代表1つ＋他件数。取得不可`?`、未加入`—`、同名略名なし。
- AFKは5分。活動は明示操作のみ（TABを開くだけは復帰しない）。Discord idleと別。VC/AFKの未取得は「未定」。
- オフライン索引は新機能導入後のjoin分のみ。backfillなし。索引に無い相手は検索/送金しない。オンラインでもUUIDと索引を再検証。
- 共同状態は「共同状態」の定義が決まるまで非表示。
- 既存groups.ymlはstageで上書きしない。seed/diff/apply/backup手順を守る。
- 単体・統合・使い捨て実機2回連続PASS。ボットはfugubot1〜3のみ。本番・実DB・playerdata・bags・秘密は触らない。
- 結果とevidenceを計画書へ追記。コミットは指示があるまでしない。
```

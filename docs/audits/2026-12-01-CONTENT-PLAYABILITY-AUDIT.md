# Fugu プロジェクト別「友人と遊ぶコンテンツ」総点検レポート（確定版）

- 作成日: 2026-12-01
- 版: **確定版**（全 6 クラスター実コード調査 → Kimi K3.1 Pro 独立パトロール＆デザイン/UX 監査 → 指揮官統合）
- 対象: リポジトリ全 43 モジュール（`settings.gradle.kts` 全項目）＋ `distribution/`（インストーラ・packwiz・パッチノートサイト・検証運用）
- 関連パトロール報告書: `docs/audits/2026-12-01-CONTENT-PLAYABILITY-PATROL.md`（CONFIRMED 25 / CORRECTION 8 / MISSING 7）
- 調査方法: 最新ソースコード・設定ファイル（`config.yml` / `plugin.yml` / `traders.yml` / `pins.json` / `index.html` / 画像素材等）の読み取り専用実地調査（本番フォルダ・秘密ファイル・プレイヤー DB には未接触。コード根拠ベースの検証であり、実機プレイによる再現検証は別途実施が必要）
- 優先度定義:
  - **S（最優先）**: ゲームバランス・経済崩壊・進行不能・他プラグイン破壊・初見入室ブロッカー
  - **A（高）**: 友人サーバーの楽しさ・マルチ協力・導線・UX を大きく左右する重要課題
  - **B（中）**: 体験の磨き込み・運用負荷軽減・拡張性改善
  - **C（低）**: 細部調整・死にコード整理・将来拡張

---

## 0. エグゼクティブサマリー（横断的な構造課題 TOP 10）

Fugu は B-130〜B-132 を経て、取引の原子性（hold/capture・WAL・永続回復）や単体安全性が極めて高く作り込まれています。一方で**「身内・友人と複数人でワイワイ長く遊ぶコンテンツ」**として見ると、以下の 10 個の構造的課題が体験を大きく阻害しています。

| # | 領域 | 横断的な問題（コード裏付け済み） | 友人サーバーへの影響 |
|---|---|---|---|
| 1 | **経済崩壊ループ（パトロール確定）** | `fugu-gacha` の 100 コイン無制限 Common ガチャ（全 1,434 品均等＋エンチャント強制）× `fugu-server-shop` の GUI「なんでも買取」（Oracle×80%＋真 Lv 加点）で、シード CSV 近似期待値 **約 +339.98 コイン/回**（基本 338.87＋エンチャ加点 101.11 − 100）の裁定が成立。さらに実績報酬が上書き 10 件だけで **85,000 コイン**（`achievement-cover-all: true` により 1 人総額はさらに増大、クリエイティブ可）、`/shop` 買取＆ミニオン売却が無制限 | まじめに遊ぶ経済が一瞬で崩壊し、デイリー（50 コイン）や Jobs（時給目安 2,000）が霞む |
| 2 | **本番未配備＆配布物ダウングレード危機** | B-120〜B-132 が本番未配備。配布 `pins.json`/`latest.json` が `0.1.0-S9` 固定（実ビルド `0.1.6-S9`）で、インストーラ／`Clean-Mods.bat` が **古い Companion へ無条件ダウングレード**。`packwiz` は全ハッシュ不一致。サイトは履歴が 2026-10-18 停止なうえ、削除済みの 22 時ハントや旧 RTP 500 コイン（実値 2,500）を誤案内 | 2 ヶ月分の新コンテンツが友人に届かず、導入手順とサイト案内が実態と食い違う |
| 3 | **初見 2 分の入室ブロッカー** | `LinkEnforcementPolicy.shouldEnforce()` が DiscordSRV 未接続でも即 fail-closed（B-092/B-106 記述と矛盾・英語 120 秒 kick）なのにサイトに Discord 連携手順ゼロ。`companion-required` はコメントと逆で true で全員 kick、`fugu-identity-registry` は競合解消コマンド無し。さらに初回 join で最大 3 系統のリソースパック要求が別々に発火 | 初見の友人が英語で追い出され、設定ミス・Discord 障害・アカウント変更で永久ロックアウト |
| 4 | **プラグイン間の実害衝突（HUD / モブ / イベント）** | ① `CombatHud` が毎 10tick ActionBar を無条件上書きし Raid 抽出/Hunt 表示を消去 ② **Jukebox HUD とスロット確率 HUD が左中央座標で物理的に重複** ③ `HealthNametag` が Raid エリート等の名前と `isBossLike` を上書き破壊（Hunt は `fugu_hunt_boss` タグ優先で `ATK09` のみ維持） ④ `CrazyPackSpawner` が Raid/Hunt 除外無し（`HuntGuardListener` が `CUSTOM` 許可） ⑤ `CombatDamageListener` が `EventPriority.MONITOR` でダメージ改変 ⑥ `LoreGuardListener` と `EnchantLoreListener` が Lore 全置換で毎クリック競合 | 複数コンテンツ同時利用時に表示消失・UI 重複・ボス乱入・ダメージ計測不整合が発生 |
| 5 | **コンテンツ循環の断絶** | `fugu-raid` はバニラ素材のみ＋経験値 0 で `FuguRpg`/`FuguCombat`/`FuguGacha` と非連携。`fugu-combat` は 1 職のみで自然湧きイカれモブ頼み。`fugu-crafting` の付加価値を Shop/Trade/Auction/DeathKeep が一切参照しない | 「普段の冒険→育成→みんなでレイド/ハント→強い装備/スキル」の 1 本の遊びが繋がらない |
| 6 | **マルチ協力・少人数同時性の詰まり** | Raid チェスト早い者勝ち＆死亡即退場（最大 20 分待ち）、Hunt ボス HP400 固定（人数非スケール）、Market 全体上限 40,000 コイン（2 人で枯渇）、Auction 同時 1 件＆参加 0 で 4 分拘束、村人在庫共有＆Tier0 上限 1 個/日、デイリー「共同」は実は個人別進捗、RGB モブ 100 万分の 1＆ラストヒット独占 | 複数人で同時に遊ぶほど奪い合い・順番待ち・瞬殺が起きて白ける |
| 7 | **戦闘・装備バランスの極端さ** | `EnchantBridge`: Protection 0.5/Lv（Lv40 無敵）・Thorns 500% 反射・Vanishing Lv2048 インベントリ全消し・食べ物エンチャント永続蓄積。`PetGear`: Bukkit Lv255 Sharpness をそのまま 1.0 倍加算（+128.5）。`DeathKeep`: エンチャント/付加を無視＆未収載 1 コイン。`FuguCombat`: 18 ステータス中 6 種が完全死にステ。`FuguRpg`: `ATK01+ATK02` で即 +102.5%、`personalSurvive` 連打スコア稼ぎバグ | 戦闘や死亡のリスク設計が壊れ、ガチャ 1 発やペット 1 撃でゲーム性が崩れる |
| 8 | **価格体系と国庫の破綻** | 同じ Oracle 基準を名乗りつつ、素の司書修繕本 約 500 vs 魔術師 20,000、闇市トーテム 30,000（Oracle 48 倍）、バッグ仮価格 25,000〜2,500,000。`/shop` でエリトラ・ネザライト片が在庫無限。国庫 UUID は使途ゼロのブラックホール | 適正価格が読めず、探索価値が消え、税金も「取られるだけ」で不満になる |
| 9 | **MOD 格差と隠れた導線** | Jukebox は非 MOD 無音（なのに TAB に ♪ 計上）、ゲスト操作は MOD では無言拒否／非 MOD GUI では自分の拠点 JB が鳴る罠。`/media show` は非 MOD 無反応＆誤解文言、FOV ポーション（80/120 コイン）は非 MOD で無効果消費。`/menu` に **`/raid`・`/jukebox`・`/matome`・`/minionsell`・ポーション・エンチャント** が無く、Jukebox 5 キー＋FOV 2 キーが既定未割当 | せっかくの目玉機能に友人が気づけず、MOD 未導入だと壊れて見える |
| 10 | **開発者向け UI・死に機能・過剰演出/運用** | `/fugu mailbox`/`claim` が生 JSON・`saveObserved=true` 露出、村人/ショップ Lore に生変数・仮表記、AI 価格提案は既定 secret で自動 disable かつ 2OP×1h TTL で実質死蔵、`fugu-audit-sink`/`LifecycleController`/`ControllerStore`/`ChatSoundCue` 等が未接続、ハント FLASH/雷・ガチャ 2tick 音の低モーション設定なし | 身内サーバーにとって操作が難解・眩しく、保守コストだけ膨らんでいる |

---

## 1. 冒険・レイド・戦闘・RPG（Cluster 1）

### 1.1 `fugu-raid`（モジュール式多階層レイド）
- **現状の実態**: 専用ボイドワールド `fugu_raid` に 3 階層・3 テーマ（`FACILITY`/`ARCHIVE`/`VAULT_FORGE`）・36 室を非同期合成し、1200 秒以内に 4 ティア戦利品を集めロードストーン上で 5 秒静止して脱出する Extraction ダンジョン（`RaidRunService`, `RaidRoomCatalog`, `RaidTreasureGenerator`）。死亡時は自前装備を 100% 保護し戦利品のみロスト、インベントリ溢れは WAL＋郵便で安全回収。
- **友人と遊ぶ上での不足**:
  - パーティ募集・レディチェック・同時突入カウントダウン・仲間の現在フロア/生存/抽出状況 HUD が無い（単一グローバルセッション `RaidRunService.java:67`、BossBar は残り時間のみ `:2141`）。
  - 参加人数に応じたモブ数・チェスト数の動的スケーリングが無い（`config.yml:44` の `max-per-floor: 12` 固定）。
  - チェストはバニラ `Material.CHEST` 1 箱につき 1 セットの早い者勝ち（`RaidSessionGuardListener.java:638-658`）。
  - 死亡時は即帰還＋`DEAD` で再入場不可（`RaidRunService.java:265-272, 557`）。ダウン蘇生や観戦が無く、先に落ちた友人は最大 20 分待つだけ。
  - 他プラグインとの循環断絶: `plugin.yml:7` に `FuguCombat`/`FuguRpg`/`FuguGacha` 無し。報酬はバニラ素材のみでコイン・チケット・狩人の証・スキルが出ず、`RaidMobService.java:773` が `event.setDroppedExp(0)` のため生涯 XP も 0。
  - **`/menu` にもサイトにも入口が無く**、`/raid map` も `floor=0 cell=0,0 type=ENTRANCE` の開発者ログ出力のみ（`RaidWorldService.java:729-828`）。
- **悪いところ・問題点**:
  - **`/raid` 単発実行が `/raid test` に飛ぶトラップ**（`RaidCommand.java:101`）。本番ランと誤認してチェストが開けられない（`RaidSessionGuardListener.java:111-118`）。
  - 先に脱出/死亡したプレイヤーが次ランを開始できず、全員終わるまでロック（`RaidRunService.java:222-225`）。
  - 現地クラフト・FuguBags が全面禁止、抽出は半径 3.0m・5 秒連続静止で被ダメ・1 歩はみ出しで即 0 リセット（`RaidRunService.java:870-888`, `RaidSessionGuardListener.java:558-564`）。
  - `FuguMobBridge` の `HealthNametag` が Raid エリート名と `isBossLike` 判定を破壊し、`CrazyPackSpawner` が屋根上に湧く干渉リスク。
- **改善すべきこと**:
  - **[S]** `/raid`（引数なし）を参加・状態・準備 GUI ハブ化し、`test` は明示時のみ。`/menu` へ追加。チェストを個人別ルートまたは脱出時分配に変更。
  - **[S]** `TIER_3`/`TIER_4` やエリート討伐へ `fugu_coin`・ガチャチケット・狩人の証・生涯 XP を接続。
  - **[A]** 死亡時のダウン＆味方スニーク蘇生、またはゴースト観戦・結果観覧画面＋早期再戦フローを追加。
  - **[B]** 3F ミニボス／脱出解放スイッチと抽出地点パーティクル・コンパス誘導・帰還時のチーム結果カードを追加。

### 1.2 `fugu-combat`（MMO 戦闘・Hunter・スキル鍛冶・イカれモブ分配）
- **現状の実態**: `HUNTER` 1 職・8 スキル（6 枠ロードアウト）、4 レアリティ＋最大 3 ランダムステータス（18 種 `StatKey`）、`/skillforge` で分解→「狩人の証」→Lv5 強化・6 種進化（`HunterEvolutions`）。自然湧きイカれモブを HP+50%/与ダメ+20%/速度+10% 強化し、最大 HP1% 以上与えた全員へコイン 20〜40＋スキル 12%（天井 20）を分配（`CombatParticipationService`）。
- **友人と遊ぶ上での不足**:
  - クラスが `HUNTER` 1 職のみ（`CombatJob.java:11-12` の `FARMER`/`MINER` は未実装）。全員同じ弓・クロスボウ役になりロール分担不可。
  - 味方回復・バフ・ヘイト管理スキルがゼロ。
  - ボス戦・アルティメット入手経路が未接続: `DropTable.Source.BOSS`/`rollUltimate`（`DropTable.java:7-40`）や `fugu_elite_leader`（`SoulListener.java:55`）が残るが呼ばれておらず、Ult は初期 Common Lv1 のみ。
  - パッシブツリーは初期 5pt で全 5 種即コンプリート（`ClassService.java:36-38`, `CombatGui.java:371-377`）、ビルド幅と成長がゼロ。
  - クロスボウ＋スキルアイテム 6 枠の常時所持でインベントリを 7 枠圧迫（`SkillService.java:757-768`, `CombatStatsService.java:42-55`）。
- **悪いところ・問題点**:
  - **[S] 18 種中 6 ステータスが完全な死にステ**: `SOUL_DAMAGE`, `ELEMENT_DAMAGE`, `HEALING`, `CC_RESIST`, `SKILL_RANGE`, `CAST_SPEED`（`StatKey.java:8-25`, `CombatStats.java:48-109`）が抽選されるのに実戦処理で未参照。1/3 がハズレ枠。
  - **[S] `CombatDamageListener` が `EventPriority.MONITOR` で `event.setDamage()` を実行**（`CombatDamageListener.java:66-132`）。Bukkit 規約違反で `HuntListener.onDamage` 等のダメージ記録と不整合。
  - **[S] `CombatHud` が毎 10tick 無条件で ActionBar を上書き**（`CombatHud.java:32-53`）し、Raid 抽出タイマー・HuntHud 等を即消去。
  - `NET`（投網）と `BLAST`（炸裂矢）だけ進化未実装（`HunterEvolutions.java:11-36`）。`CombatStatsService.findItem` がインベントリ先頭一致のため複数所持時に混乱、お気に入りロック無し。
- **改善すべきこと**:
  - **[S]** 死にステ 6 種の効果実装（または抽選除外）、`CombatDamageListener` を `EventPriority.HIGH` へ修正。
  - **[S]** ActionBar 優先度調停（Raid 抽出・Hunt 中の抑制、または Companion パネル退避）。
  - **[A]** 2 職目（支援/タンク）実装と、Raid エリート／Hunt ボスへの `DropTable.Source.BOSS`・パッシブ pt 接続。
  - **[B]** `NET`/`BLAST` 進化追加、装備ロック・専用スキル保管枠の導入。

### 1.3 `fugu-rpg`（生涯 XP・ルーン・職スキル・協力ハント・追いつき補正）
- **現状の実態**: 生涯 XP（`PlayerExpChangeEvent`）→SP→攻撃ルーン `ATK01`〜`ATK11`（`/runes`）、Jobs 連動職スキル 12 種＋汎用（`/js1`, `/js2`）、アリーナ協力ボスハント（`NIKILLUM`/`CHOGATH`、HP400 固定）、後発追いつき補正（XP・ドロップ最大 +25%、被ダメ軽減最大 12.5%）。
- **友人と遊ぶ上での不足**:
  - ハントボスの HP が参加人数に関わらず `hunt.boss-health: 400` 固定（`config.yml:31`, `HuntService.java:470-476`）。4 人マルチでは十数秒で溶けギミック前に終了。
  - ボスは 2 種のみ、投票クールダウン `vote-cooldown-hours: 6`（`config.yml:29`）が 1 回の遊び会に長すぎる。報酬はコイン 80〜150＋チケット（35% ハズレ、`HuntTicketTable.java:54-56`）のみで、終了時のチーム成績カードも無い。
  - ルーンツリーが攻撃 1 本道で防御・回復・生活支援が無く、振り直しも不可。
  - 生涯 XP が `PlayerExpChangeEvent` 限定（`LifetimeXpListener.java:18`）で、建築・農業・レイド・ハントでは溜まらず生活勢が取り残される。
- **悪いところ・問題点**:
  - **[S] ハント職スキルの不具合と抜け道**: `HuntBossKit.personalSurvive`（`HuntBossKit.java:847-855`）が予告無しでも無条件 `return true` のため、CRAFTER 等で連打するだけで毎回支援 28 点（使用 8＋回答 20）を確定稼ぎ可能（`HuntService.java:660-674`）。`enchanterCover`（`:857-864`）と `smithWindow`（`:839-845`）は固有効果未実装。`hardened()`/`incomingMultiplier()`（`:111-117`）が死んだフック。`JobSkillType.java:88` に `"ind。"` 誤字残存。
  - `HuntGui.java:58-65` が現在ボスに関係なく `NIKILLUM` ののこぎり説明をハードコードしており `CHOGATH` 選択時と矛盾。
  - `AttackTreeService.java:121-126` で `ATK01(+35%)`+`ATK02(+50%)` の 2SP だけで即 **2.025 倍**になる一方、高コスト終盤ノードの伸びが小さい。
  - `HuntFx.java:29-46,99-249` が戦技ごとに多重音・`FLASH`・雷を連発するが、低モーション/点滅抑制設定が無い。
  - `CatchUpListener.onDeath`（`CatchUpListener.java:108-137`）がレアモブドロップ（ネザースター等）まで確率複製する逆転現象。
- **改善すべきこと**:
  - **[S]** ハントボスの参加人数スケーリング導入、`personalSurvive` 連打バグ修正、`enchanterCover` 実効果実装、`HuntGui` 動的表示化。
  - **[S]** 投票 CD 短縮（1〜2 時間）、報酬（ハズレ縮小・専用報酬・人数ボーナス）の魅力化、終了時チーム結果カード追加。
  - **[A]** `AttackTree` 倍率カーブ見直し＋防御/支援ルーン追加、`HuntFx` の FLASH 抑制・低モーション対応。
  - **[B]** ハント・レイド・Jobs からの生涯 XP 加算、追いつき複製対象のホワイトリスト化。

### 1.4 `fugu-mob-bridge`（イカれモブ・RGB モブ・HP ネームタグ）
- **現状の実態**: 自然湧き敵の 8% をマゼンタ装備＋高エンチャ武器（稼働日 +8%/日）のイカれモブ化、2 人以上が 48m 以内に集まると 10 分おきに 4〜7 体の群れ襲撃（`CrazyPackSpawner`）、`0.000001`（100 万分の 1）で虹色 RGB モブ出現（トドメ者へ「かんたもりもり」チケ）、4tick 毎に敵頭上へ `TextDisplay` HP 表示。
- **友人と遊ぶ上での不足**:
  - **RGB モブが幻＆単独独占**: 100 万分の 1（スポナー除外 `MobSpawnFilters.java:21-26`）で遭遇不可レベルなうえ、出現通知無し＆`RainbowMobDrop.resolveKiller`（`:23-30`）のラストヒット 1 人総取り。
  - 集団襲撃（`CrazyPackSpawner`）に殲滅ボーナスやリーダーが無く「作業中の邪魔」になりやすい。
  - イカれモブ全員が同一マゼンタ革装備で個性が薄い。
- **悪いところ・問題点**:
  - **[S] `CrazyPackSpawner` がワールド・レイド・ハントアリーナを除外していない**（`CrazyPackSpawner.java:86-169,185-219`）。`HuntGuardListener.onSpawn`（`:162-178`）は `CUSTOM` スポーンを許可しているためハント中に群れが乱入し、Raid でも屋根上湧きしうる。
  - **[S] `HealthNametag.refreshEntityName` が Raid エリートや非タグ named mob の名前と `isBossLike` 判定を破壊**（`HealthNametag.java:50-65, 76-95`、`RaidMobService.java:347-359`）。※Crazy/RGB の接頭辞は保持され、Hunt ボスの `ATK09` 判定も `fugu_hunt_boss` タグ優先（`AttackEffectListener.java:103-120`）で維持されるが、Hunt ボス名自体の表示上書きは発生する。
  - 稼働日スケールでノックバック 10 / パンチ 10（`CrazyMobSpawnListener.java:122-160`）に達し拠点戦が不快。`getHighestBlockYAt`（`CrazyPackSpawner.java:200`）で屋根上・牧場内湧き。
  - `RainbowMobHandler.java:307-321` がメインスコアボードのチームを直接操作し他プラグインと競合しやすい。
- **改善すべきこと**:
  - **[S]** `CrazyPackSpawner` に `fugu_raid`・ハントアリーナ・明るい拠点の除外を追加。`HealthNametag` で `fugu_raid_mob` / `fugu_hunt_boss` 等の固有名前を保持・併記。
  - **[S]** RGB モブを現実的な確率＋方角アナウンス＋ダメージ参加全員分配イベントへ改修。
  - **[A]** ノックバック/パンチ上限を Lv2〜3 へ抑制。
  - **[B]** 群れ襲撃にエリートリーダー＆殲滅全員ボーナスを追加。

---

## 2. 装備・クラフト・エンチャント・ポーション・バッグ・生活 UX（Cluster 2）

### 2.1 `fugu-crafting`（作業台レベル・レアリティ・付加効果）
- **現状の実態**: 手動クラフト（`CraftItemEvent`、自動作業台は対象外）で装備に 5 段階レアリティ＋6 種付加（`attack`/`mining`/`durability`/`move`/`fall`/`luck`）を付与。閾値 `[0, 20, 60, 150, 300]` 個で Lv1〜5 へ上昇しレア確率が向上。金床・鍛冶台・砥石は `PreserveListener` で維持。
- **友人と遊ぶ上での不足**:
  - 付加効果の再抽選・抽出・移植・分解が無く、不要レジェンダリーがゴミ化。
  - 装備の見せ合い・レア作成時の全体祝賀・`/craftlevel top` が無い。
  - 防具（頭・胴）の候補が `DURABILITY` のみ（`AffixKind.appliesTo()`）で防御系付加が存在しない。
  - 付加価値を `fugu-server-shop`/`fugu-auction`/`fugu-trade`/`fugu-player-ux` が一切参照していない。
- **悪いところ・問題点**:
  - 木・石クワ 300 個で簡単に Lv5 頭打ちとなり、以後の成長要素ゼロ（`CraftLevel.level()`）。
  - `AffixRoller.roll()` は固定テーブル値を返すだけで乱数幅が無く、config コメント「The rolled number is stored」と矛盾。
  - `LoreGuardListener` が毎クリック/開封/持ち替えで全インベントリを 2tick 後走査し、`fugu-enchant-bridge` の `EnchantLoreListener` と Lore 所有権が競合。
  - `plugin.yml` に `softdepend: FuguCore` が欠落（B-068 決定と不一致）。シフトクラフトの手動キャンセル＋ヒューリスティック付与が他プラグインと競合余地あり。
- **改善すべきこと**:
  - **[S]** 作業台レベルの進行を装備ティア/種別重み付けに変更し、Lv5 後のやり込み（再抽選・抽出/移植・分解）を追加。
  - **[A]** 防具用防御付加・セット効果、付加価値 API の公開、Epic 以上作成時の全体告知を追加。
  - **[B]** 百分率のロール幅実装、`LoreGuardListener` と EnchantBridge の単一 Lore 所有統合。
  - **[C]** `plugin.yml` に `softdepend: FuguCore` 追加、config コメント整合。

### 2.2 `fugu-enchant-bridge`（任意アイテムエンチャント・クラフト合算・消費エンチャント）
- **現状の実態**: 任意アイテムへバニラエンチャント効果（真 Lv `fugu:enchant_true_*`、ソフトキャップ概ね 2048）を適用。クラフト材料のエンチャント合算（`CraftEnchantListener`）、食べ物/ポーションの死亡まで永続する消費エンチャント（`ConsumedEnchantStore`）に対応。
- **友人と遊ぶ上での不足**:
  - プレイヤーが狙って任意アイテムへエンチャントを付ける手段が無く、実質ガチャのランダム品か OP の `/fuguenchant give` 限定。
  - エンチャント抽出・移し替え、一般向け確認コマンド（`/enchantinfo`）や `stat-lore` トグルが無い。
  - フレンド間の PvP／協力向け上限プリセットが無い。
- **悪いところ・問題点**:
  - **[S] 防御・反射・呪いのバランス崩壊**: `protection-per-level: 0.5`（Lv40 で 20HP flat 軽減＝実質無敵）、`thorns-reflect-percent-at-max: 500`（5 部位で 5 倍即死反射）、`vanishing-wipe-percent-at-max: 100`（Lv2048 で死亡時**インベントリ全消し** `VanishingCurseListener.onDeath`）。
  - **[S] 食べ物/ポーションエンチャントが永続・無制限蓄積**: `ConsumedEnchantStore.addAll()` が非呪い全てを加算しミルクでも消えず、ガチャ産高 Lv 食品で永久チート化。
  - オフハンド乗算（`EnchantHands.mainOffProduct`）やクラフト無制限合算の説明・コスト制御が無い。
  - `EnchantLoreService` が `meta.lore(built)` で全置換＋`HIDE_ENCHANTS` し、`fugu-crafting` と毎クリック競合。また `ShopEnchantments` は旧 `enchant_true_level/true_key` しか読まず複数エンチャ品を過小評価。
  - 未使用の `fugu.enchant.bypass` 権限・未使用クラス `EnchantGearSlots` が残存。
- **改善すべきこと**:
  - **[S]** PvP/協力向け安全キャップ導入、消費エンチャントのホワイトリスト＋時間制限化、ガチャからの呪い除外、金床/儀式での任意付与手段の追加。
  - **[A]** Lore のセクション単位管理（`fugu-crafting` と協調）、真 Lv 査定 API の共通化、`/enchantinfo` 追加。
  - **[B]** クラフト合算の上限/コスト化、死んだ権限・クラスの整理。

### 2.3 `fugu-potions`（極端ポーション 13 種・FOV ポーション）
- **現状の実態**: 13 種（重力・サイズ・与/被ダメ・満腹・ジョーク 2 種・FOV 広 120 コイン/狭 80 コイン・効果強化 600 コイン）を醸造（AWKWARD＋材料）と `/shop` で提供。状態はメモリ管理でログアウト/死亡時に `discard()`。
- **友人と遊ぶ上での不足**:
  - 13 種中 8 種が自傷デバフ/ジョークなのに **スプラッシュ/残留/投擲が無く友人にかけられない**。買取も不可で掛け合い遊びにならない。
  - パーティバフ・範囲回復などの協力ポーションが無い。
  - プレイヤー向けレシピ・効果一覧コマンドや `/menu` 入口が無い。
- **悪いところ・問題点**:
  - **[S] FOV ポーションが Companion 未導入者でも消費される**: `PotionService.drink()` が `sendFov()` の `false` を無視し、視覚効果ゼロのままアイテム（広 120 / 狭 80 コイン、`config.yml:62-69`）が消費される。
  - **[S] ログアウト/死亡で無通知消失**: `AMPLIFY`（600 コイン）等の高額品も即消えるのに Lore に明記なし（`PotionListener`）。
  - **[S] Lore と実装の虚偽**: `PotionTexts.java:69`（`POOP_SLIP`）は「崖から落ちても死なない」とあるが、`PotionListener.java:70-82` は `HIGH_GRAVITY` のみ対象で普通に落下死する。
  - `PotionTuning.fovHoldTicks()` が 600 秒でクランプし `duration-seconds` とズレる（`FOV_HOLD_TICKS=900` は死に定数）。
  - `PotionItems.create(kind, count)` が最大スタック 1 の `Material.POTION` に `count > 1`（ショップ Shift 購入 16 個等）を生成しうる不整合。
  - 「効果 2 倍（`AMPLIFY`）」は実際は amplifier +1 のみで既存効果必須。
- **改善すべきこと**:
  - **[S]** FOV 飲用時の Companion 導入チェック（未導入時は消費キャンセル/警告）、スプラッシュ/投擲版追加、ログアウト時の明示または残り時間永続化。
  - **[A]** `POOP_SLIP` Lore/実装の整合、`AMPLIFY` 名称改善、`PotionItems` の amount=1 ループ生成統一、`/menu` 入口と `/potions` 図鑑追加。
  - **[B]** パーティバフポーション、残り時間 HUD 表示。

### 2.4 `fugu-bags`（レアリティバッグ・仮想スタック）
- **現状の実態**: `Material.BUNDLE` シェル＋`bags.yml` による 5 段階バッグ（COMMON 9枠/512〜LEGENDARY 54枠/131,072）。同一種類のみ自動収納。中身入りバッグはチェスト/ホッパー/AH/トレード禁止。
- **友人と遊ぶ上での不足**:
  - 入手経路が `/shop` の仮価格（COMMON 25,000〜LEGENDARY 2,500,000＝時給 2,000 基準で 12.5〜1,250 時間）と OP 付与のみ。
  - 中身入りバッグの譲渡不可・共有/チームバッグ不可で、完全にソロ倉庫。
  - GUI に検索・ソート・一括預け・1 個預けが無く、シェル Lore に中身プレビューも出ない（`contentsPreview()` は DeathKeep 専用）。
- **悪いところ・問題点**:
  - **[S] 保存 I/O が過剰に重い**: クリック・拾得のたびに `BagStore.saveAsync()` が**全バッグ全スロットを単一 `bags.yml` へ全再構築**。
  - `BagGuiListener.deposit()` の `all ? current.getAmount() : current.getAmount()` が両分岐同一のバグで、通常クリックでも常に全スタック預け入れ。
  - `BagStore.getOrMissing()` が未使用で破損時の復旧導線なし。空バッグ退役（`retireIfEmpty`）で重複シェルが死ぬ余地。
  - `config.yml` がコメント 3 行のみでレアリティ・枠数・上限が `BagRarity` ハードコード。
- **改善すべきこと**:
  - **[S]** dirty フラグ＋定期 debounce 保存（または `bags/<uuid>.yml` 分割）、`deposit()` の通常 1 個/Shift 全スタック修正、バッグ価格の正式化とクラフト/報酬入手経路追加。
  - **[A]** シェル Lore への中身プレビュー、検索/ソート、`/bag list`・復旧コマンド追加。
  - **[B]** config 化、ACL 付きチーム共有バッグ、バッグのアップグレード。

### 2.5 `fugu-player-ux`（RTP・魔法の鏡・ペット装備・死亡座標・DeathKeep・所持金トップ）
- **現状の実態**: `/rtp`（2,500 コイン）・`/mirror`（1,500 コイン、ベッド/スポーン帰還）・ペット装備（スニーク＋素手右クリック、頭/胴/脚/武器/抱っこ）・`/deathcoords`（直近 5 件コピー）・`/deathkeep`（80% 買い戻し、48h）・`/baltop`（上位 10 チャット表示）。
- **友人と遊ぶ上での不足**:
  - パーティ RTP・友人への TP・`/sethome`・共有ホーム・DeathKeep の友人代理払い・死亡座標共有が無い。
  - ペット一覧・復活・装備ステータス数値表示が無く、`/pet` は 2 行説明のみで操作に気づきにくい。
  - `/baltop` は現金のみでバッグ/株/オークションを含む純資産ランキングや GUI が無い。
- **悪いところ・問題点**:
  - **[S] DeathKeep 査定がエンチャント・真 Lv・付加効果を完全無視**（`DeathKeepPricing.java:38-82`）。さらに Oracle 未収載は `deathkeep-fallback-minor: 100`（1 コイン）のため高価値装備がタダ同然で復活し、死亡リスクが消滅。
  - **[S] ペット武器が Bukkit エンチャント上限（Lv255）まで 1.0 倍加算**（`PetGearItems.java:66-75,95-105`, `PetWeaponMath.java:28-63`）。※`fugu:enchant_true_level` の 2048 は読まないが、表示保存上限の Lv255 Sharpness でも +128.5 ダメージとなりボスを 1 撃蒸発させる。
  - **[S] RTP 探索がメインスレッド同期で最大 288 回（初回 32＋追加 8 ラウンド×32）`getHighestBlockAt`**（`RtpService.java:30-41`, `SafeGroundSearch.java:21-30`）。未生成チャンクで数秒フリーズ。
  - RTP/鏡アイテム判定が表示名部分一致（`RtpItemListener`/`MirrorItemListener`）で金床改名に脆弱。レイド判定がリフレクション＋フェイルクローズ（`MirrorService.isRaidBlocked()`）。
  - `DeathKeepListener` と `VanishingCurseListener` が両方 `EventPriority.MONITOR` で登録順競合。
  - 未使用設定 `mirror-shop-price-minor: 5000000` 残存、ショップ側コメント・サイト側の旧料金（500 コイン）と乖離。
- **改善すべきこと**:
  - **[S]** DeathKeep 査定へエンチャント（真 Lv）・付加価値を統合＋未収載最低価格引き上げ、ペット武器エンチャント上限＆係数調整、RTP の `getChunkAtAsync` 非同期化。
  - **[A]** `/sethome` 追加、RTP/鏡の事前確認＆PDC 判定化、ペットのステータス表示/一覧、Vanishing とのイベント優先度明示。
  - **[B]** 死亡座標の有料 TP/共有、純資産 `/baltop` GUI。

### 2.6 `fugu-command-hub`（`/menu`・`/bukka` 物価かご）
- **現状の実態**: `/menu`（54 枠 GUI、`HubCatalog.entries()` に 38 ボタン直書き）、`/bukka`（パン/原木/鉄/石炭/エンパ 5 品の Oracle 価格・前日/先週比・時給目安 2,000 をチャット出力）。
- **友人と遊ぶ上での不足**:
  - `/menu` に **`/raid`・`/jukebox`・`/matome`・`/minionsell`・ポーション・エンチャント・付加効果** の入口が無い。
  - 初回 join チュートリアルや段階的な案内が無く、いきなり 38 ボタンを並べられる。
  - `/bukka` が序盤 5 素材のみで、高額消費財（バッグ・ポーション・装備）の相場観が掴めず、GUI やグラフも無い。
  - `wage-guide` が固定値で実 Jobs 収入・税と連動しない。
- **悪いところ・問題点**:
  - `HubCatalog` が Java コード直書きでスロット重複検査なし、`HubGuiListener` のコマンド実行経路も二重管理。
  - `HubGui.visible()` が Brigadier 対策でプラグイン有効のみ確認するため、コマンド改名/未登録でも死んだボタンが表示されうる。
  - `/bukka` 実行のたびに履歴ファイルを書き込む（`PriceBasketCommand.capture()`）。`MAX_ITEMS=8` と config の「5 品」コメントが不整合。
- **改善すべきこと**:
  - **[S]** `/menu` を目的別 5 カテゴリ（はじめて・冒険・育成・お店とコイン・みんなと遊ぶ）へ再編し不足入口（Raid・Jukebox・不在まとめ・ミニオン売却・ポーション・エンチャント・クラフト案内）を全追加、`/bukka` に主要資産・消費財セクションを追加。
  - **[A]** `/menu` の `menu.yml` データ駆動化と起動時検証、`/bukka` GUI 化と履歴書込の間引き。
  - **[B]** 時給目安の Jobs 実データ連携または参考値明記。

---

## 3. 経済・ショップ・取引・投資（Cluster 3）

### 3.1 `fugu-server-shop`（サーバーショップ `/shop`）
- **現状の実態**: Oracle 基準（買 ×1.20 / 売 ×0.80）で 7 カテゴリ＋バッグ・チケット・ポーションを売買。GUI 買取モードでは下部インベントリをクリックして「なんでも買取」（`ShopPurchaseService.java:524-598`、エンチャント加点あり、上限 2,000 コイン）。※コマンド `/shop sell` は素のアイテムのみ対象。
- **友人と遊ぶ上での不足**:
  - **進行ゲート・在庫上限ゼロ**: `config.yml:119-128` 等でエリトラ（18,000）・ネザライト片（3,000）・シュルカーの殻（1,200）が誰でも無限購入可能で探索・エンド攻略の価値を毀損。
  - **GUI 買取の日次上限ゼロ**（`ShopPurchaseService.java:524-598`）。トラップ・農場・ガチャ裁定で無限にコインを刷れる。
  - インベントリ／チェストの一括売却 UI や価格推移表示が無い。
- **悪いところ・問題点**:
  - **[S] ガチャ裁定取引の直接の受け皿**（Cluster 4 / パトロール C-01〜C-04 確定: GUI「なんでも買取」でガチャ景品を無制限売却可能）。
  - 買取モードの上段リストに売値・所持数が出るのに押しても無反応（下部インベントリを押させる誤誘導、`ShopGui.java:344-367`）。
  - Lore が `Oracle oracle v12` 等の開発者文言、バッグに「仮価格」表示が残存（`ShopGui.java:173,361`）。
- **改善すべきこと**:
  - **[S]** GUI 買取＆コマンド買取双方への日次上限導入、ガチャ品（`fugu:gacha_prize`）の買取禁止/固定還元化、エリトラ・ネザライト等の購入ゲート/日次在庫制限、一括売却 UI 追加。
  - **[A]** 上段クリック売却対応または明確な案内文言、Lore の 4 要素整理（アイテム名・単価・所持・操作）と詳細折りたたみ、価格推移表示。
  - **[B]** バッグ仮価格の正式確定と二重定義解消。

### 3.2 `fugu-sign-shop`（プレイヤー看板チェスト店 `/fugushop`）
- **現状の実態**: チェストへ壁看板＋ItemDisplay/TextDisplay を自動設置し、MANUAL/ORACLE モードで無人販売・買取（税 2%：国庫 50%/burn 50%）。`/fugushop browse|search` はチャット一覧、売り切れ通知あり。
- **友人と遊ぶ上での不足**:
  - **まとめ買い不可**: 左クリック 1 回＝1 個（500ms デバウンス、`ShopPurchaseService.java:335-368`）。1 スタック買うのに 32 秒超。
  - 店主向け売上・履歴・統計フィールド自体が `ShopRecord.java:12-29` に無く、店を運営する楽しさが薄い。
  - GUI 一覧・店舗 TP・閉店トグル・1 人あたりの店舗数上限が無い。
- **悪いところ・問題点**:
  - チェスト右クリックが「情報表示（開閉キャンセル）」、看板左クリックが「取引」でマイクラの身体感覚と衝突（`ShopListener.java:68-106`）。
  - `browse` チャット 1 行が情報過多で読みにくく、取引時の細切れログが流れる。
- **改善すべきこと**:
  - **[S]** Shift クリック一括売買・数量指定、および `ShopRecord` への売上/件数/履歴追加（`/fugushop stats`）。
  - **[A]** GUI 一覧＋ワープ/座標コピー、店舗休止トグル、「買取資金不足」通知。
  - **[B]** 1 人上限店舗数、ORACLE 店スプレッド導入。

### 3.3 `fugu-villager-bridge`（固有トレーダー 8 人・なじみ度・納品・素の村人）
- **現状の実態**: 8 人の固有トレーダー（`traders.yml`、BetterModel 仮外見、02:00 JST リセット）、なじみ度 Tier0〜4（0〜8% 割引、購入上限 `1+tier`/日）、購入/売却/納品 3 タブ。**素の村人＋行商人（`AbstractVillager` 全対象）も右クリックで Fugu GUI 化**（`VillagerInteractListener.java:18-32`）。
- **友人と遊ぶ上での不足**:
  - 商店街の自動配置や `/menu` からの場所・今日の納品一覧導線が無い。
  - ティア進行が早すぎ（1 週間弱で Tier4 到達）、一方 Tier0 の購入上限 1 回/日＋全プレイヤー共有在庫（`MerchantRecipe.maxUses`）のため複数人で奪い合い。
  - 素の村人の「売る（エメラルド稼ぎ）」手段が消滅。
- **悪いところ・問題点**:
  - **[S] 価格体系の極端な矛盾**: `traders.yml:5` に「名前・価格・在庫・報酬は仮」のまま、闇市トーテム 30,000（Oracle 625 の 48 倍）、ドラゴンエッグ 200,000（40 倍）、魔術師修繕本 20,000 なのに、**素の司書からは `VillagerPricing.java:92-137` が Material のみを見るため修繕本が約 500 コインで買えてしまう**。
  - GUI Lore に `算出: trader:oracle+t2 v12`, `special=0 rep=0 uses 0/8` 等の生デバッグ値露出（`VillagerTradeGui.java:286-315, 423-448`）。
  - 購入に Shift 一括なし、売り切れ時に次回補充時刻（02:00）が出ない、闇市 `buyback-all` が `/shop` 買取と重複。
- **改善すべきこと**:
  - **[S]** 素の村人/行商人を Fugu GUI 対象外（または専用両替化）に分離し、エンチャント本価格と `traders.yml` 仮価格を Oracle 整合で全面再設計。
  - **[A]** 在庫の個人枠化と Tier0 上限緩和、`/menu` からの商店街/今日の納品案内、トレーダーの職業プロップ＆一言反応追加。
  - **[B]** Lore の完全日本語化（「必要なもの→もらえるもの→なじみ度」＋次回 02:00 補充時刻明記）、ティア閾値の長期化。

### 3.4 `fugu-trade`（プレイヤー間直接トレード `/trade`）
- **現状の実態**: 16 枠ずつ＋コイン（+1/+10/+100/チャット入力）、双方確認→3 秒待ち→最終確認（税 2%）、再起動回復あり。
- **友人と遊ぶ上での不足**:
  - **相手の承諾ステップが無い**（`/trade <name>` で即座に相手画面を開く、`TradeService.start:137-148`）。
  - 提示アイテムの Oracle 参考価格・合計表示が無く、初心者への不公平取引に気づけない。
  - 取引履歴（`/trade log`）・オフライン取引・ドラッグ一括出品が無い。
- **悪いところ・問題点**:
  - 作業中の相手の画面を強制的に奪える。金額入力時に GUI を閉じてチャット入力させ相手を待たせる（`TradeGui.java:113-115`）。
  - 身内プレイでは 3 秒待ち＋二段階確認が煩わしく、切断時も相手が待たされる。
- **改善すべきこと**:
  - **[S]** 承諾/拒否の取引リクエスト（30 秒期限）と、提示アイテムの参考価格・合計表示を追加。
  - **[A]** `/trade log`・一括出品ボタン・ドラッグ対応。
  - **[B]** 身内向け即時確認モード設定と切断時自動キャンセル設定。

### 3.5 `fugu-auction`（チャット入札オークション `/auction`）
- **現状の実態**: 同時 1 ロット限定。告知 120 秒（この間のみ `/auction join` 可）→入札 120 秒（チャット数字入札、残り 10 秒以内で +15 秒延長、税 2%）。
- **友人と遊ぶ上での不足**:
  - 同時 1 件制限（`AuctionService.lot` 単一）で複数人出品時に順番待ち。
  - 即決価格（BIN）・最低入札刻み・代理入札・出品履歴・GUI 一覧が無い。
- **悪いところ・問題点**:
  - **[S] 参加 0 人でも 4 分間ロック**（`AuctionService.java:258-260`）。少人数サーバーで告知 2 分＋入札 2 分が長すぎる。
  - 参加者の通常チャット数字（例: 「25」）が入札として吸われ、雑談と衝突（`AuctionListener:40-76`）。
  - 終了間際の通知音・タイトル演出が無い。
- **改善すべきこと**:
  - **[S]** 参加 0 人時の早期終了、告知/入札時間の短縮（例: 30s/60s）、即決価格（BIN）と専用コマンド/GUI 入札（雑談数字誤爆防止）を追加。
  - **[A]** 複数ロットキュー・`/auction gui`・終了間際サウンド演出・落札履歴。

### 3.6 `fugu-market`（株・為替マーケット `/kabu`）
- **現状の実態**: 実為替 2（USDJPY/EURJPY）＋架空 8 銘柄。10 分ごとにノイズ ±40bps＋ゲーム内シグナルで変動、手数料 0.5%、単一 in-flight 排他、マーケットメイカー方式。
- **友人と遊ぶ上での不足**:
  - プレイヤー間売買・板・出来高・損益ランキングが無く「みんなで相場を楽しむ」要素が薄い。
  - 保有ポジションの口数・平均取得単価・評価額・含み損益表示が無い（`MarketTexts.position:265-267` はコストのみ）。
  - 銘柄のストーリー・変動理由（どのシグナルが効いたか）の説明が無い。
- **悪いところ・問題点**:
  - **[S] `cap-server-coins: 40000` が 2 人で枯渇**（1 人上限 20,000、`config.yml:8-15`、`MarketBook.java:608-617`）。3 人目以降が買えない。
  - 10 分ごとに 60 秒 blackout（`tradable:302-306`）＋値幅端張り付きで翌 02:00 まで全凍結（`MarketBook.move:364-366`）＋単一 `BUSY` 排他で同時操作が弾かれる。
  - 利益上限 1,000 コイン/日（Jobs 連動）が低く、GUI プリセットも 100/1,000 のみ。
- **改善すべきこと**:
  - **[S]** `cap-server-coins` の人数連動化/撤廃、blackout・cooldown 既定 0 化、値幅端の一時停止緩和、注文キュー化。
  - **[A]** `/kabu portfolio`（口数・平均単価・損益表示）、銘柄説明・前日比理由の表示、損益ランキング。
  - **[B/C]** 指値/逆指値、配当、プレイヤー間相対取引。

### 3.7 `fugu-jobs-bridge`（職業収入・累進課税 `/tax`）
- **現状の実態**: `Jobs` 報酬を横取りして Core SOURCE 記帳し、日次累進課税（〜2,000: 0% / 〜6,000: 5% / 〜12,000: 10% / 12,000 超: 20%、国庫 50%/burn 50%）。`AxMinions` seller を禁止。
- **友人と遊ぶ上での不足**:
  - **国庫（`00000000-...-0001`）の使い道がゼロ**。税金がブラックホールに消えるだけで、公共事業・イベント・全員還元が無い。
  - 「どの職業がどれくらい稼げるか」の Fugu 側ガイドや給与明細、全体税収表示が無い。
- **悪いところ・問題点**:
  - 還元が無いため税が「稼ぐほど損」な負の動機づけになり、12,000 超の 20% の崖でプレイ意欲が止まる。
  - Jobs 側表示額と実際の着金額の差（税引き後）がプレイヤーに伝わりにくい。
- **改善すべきこと**:
  - **[S]** 国庫の使途（サーバーイベント資金・全員還元・公共施設解放など）と残高の可視化。
  - **[A]** `/tax` の給与明細化（総支給/税/手取り/前日比）と 20% の崖の緩和。
  - **[B]** `/menu` 向け職業報酬ガイド。

### 3.8 `fugu-minion-bridge`（ミニオン自動売却 `/minionsell`）
- **現状の実態**: `AxMinions` リンクチェスト内アイテムを 10 分ごとにサーバーショップ同率（80%）＋エンチャ加点で自動売却。日次上限 0（無制限）。
- **友人と遊ぶ上での不足**:
  - 売る/残すアイテムフィルタ、ミニオン別 ON/OFF、売却レポート（`/minionsell log`）、オフライン売却のログイン時サマリーが無い。
  - `/menu` に `/minionsell` が未登録。
- **悪いところ・問題点**:
  - **[S] 日次上限なし＋手売りと同率 80%** で放置勢が無限に稼ぎ、手作業との格差を生む。
  - 手動でチェストに入れた資材も無差別に売られるのに警告がトグル時 1 回のみ。共有チェストは黙ってスキップされ理由が不明（`MinionBatchRunner:503-506`）。10 分ごとのチャット通知がうるさい。
- **改善すべきこと**:
  - **[S]** 既定日次上限の設定＋自動売却レート差別化（例: 65〜70%）＋チェスト単位のアイテムフィルタ GUI。
  - **[A]** ログイン時のオフライン売却まとめ通知、共有チェストスキップ通知、`/menu` 登録。

### 3.9 `fugu-holdings`（ワールド保有量スキャン）
- **現状の実態**: 10 分ごとにオンライン所持品、30 分ごとにロード済みチャンクのコンテナを集計し AI 提案向け匿名集計へ提供（管理コマンドのみ）。
- **友人と遊ぶ上での不足**:
  - プレイヤー向けの還元価値（自分の総資産時価 `/assets` やサーバー経済統計）がゼロ。
  - 未ロードチャンクが永久に未集計で、遠隔倉庫が抜け落ち AI 基礎データが系統的に偏る。
- **悪いところ・問題点**:
  - 変更のないチャンクも毎回書込（`HoldingsLogic.trackChunkReport:86-94`）、`/fuguholdings status` に進捗/ETA 無し。
- **改善すべきこと**:
  - **[S]** 個人向け `/assets`（保有資産の Oracle 時価）公開と、集計範囲の明示・段階スキャン対応。
  - **[A]** コンテンツハッシュ比較による変更チャンクのみ書込、進捗表示。

---

## 4. ガチャ・カジノ・Core・AI 価格（Cluster 4）

### 4.1 `fugu-gacha`（ガチャ・コインフリップ・ブラックジャック・スロット・釣りチケ）
- **現状の実態**: 100 コイン Common ガチャ・チケット 3 リール演出・再抽選・3% 無料スピン・天井（90 回）・極上（0.0001%）・PvP コインフリップ・BJ・3 リールスロット（RTP 98%）・日次賭け上限（床 1,000 or Jobs×1.0）。
- **友人と遊ぶ上での不足**:
  - 10 連／グループ引き・サーバージャックポット・コレクション図鑑・カジノ同席観戦が無い。
  - ガチャのレア結果がサーバー全体へ共有されない（`GachaPullService.announce` は本人のみ、全体通知は極上のみ）。
  - `/casino odds` コマンド（設計表あり）や現在の日次賭け上限残額を確認するコマンドが無い。
- **悪いところ・問題点**:
  - **[S] コインガチャ→GUI「なんでも買取」のプラス期待値裁定（パトロール確定・最優先）**: `GachaPrizePool.java:44-59,75-131` が全 1,434 品を均等抽選＋エンチャント強制付与し、`fugu:gacha_prize` 等の除外タグも日次上限も無し（`GachaPullService.java:636-702`）。`oracle-base.csv` 全件再計算で基本買取期待 338.87 コイン＋Common エンチャ加点期待 101.11 コイン − 費用 100 ＝ **1 回あたり約 +339.98 コイン**（GUI「なんでも買取」`ShopPurchaseService.java:524-598` 経由で成立。`/shop sell` コマンドのみ素品限定のため対象外）。
  - **[A] 天井（90 回）の誤認**: レアリティ上昇ではなく同レア内の上振れ帯保証（Common は Lv10 になるだけ、`GachaLevelBands.java:63-65,92-101`）なのに「天井」と表記。
  - **[A] 極上が実質死に機能**: 1/100 万 × もりもり 9 枚（宝箱 0.0009% 換算で約 100 万チェスト）。
  - **[A] 未受取が `GachaPendingStore`（`/gacha claim`）と Core 郵便（`/fugu claim`）に分裂**。
  - **[A] スロットは ×2 リンゴでも毎回全体＋Discord 実況**（`SlotAnnounce.java:40-54`）してログを埋める一方、ガチャのレアは非共有。また `GachaReelGui.java:132-200` の 2tick クリック音連打に演出省略/静音設定が無い。
  - 相性不問エンチャント＆呪い混入、リソースパック `public-base-url` 未設定時 LAN IP 配信で外部勢に届かない、宝箱 `chest-claims.yml` が毎回メインスレッド非原子全保存＆ハズレ毎回チャット通知、コイントスが `minor` 生値表示、クリエイティブで `/gacha pull` 可能、デバッグコマンド残存。
- **改善すべきこと**:
  - **[S]** ガチャ品への `fugu:gacha_prize` タグ付与による GUI 買取禁止/固定還元化（またはプール価格重み付け）＋コインガチャ日次回数上限。
  - **[A]** 10 連・サーバージャックポット・レア全体告知、スロット実況閾値引き上げ、演出省略オプション、天井の名称/仕様改善、極上の友人向けイベント化、未受取の Core 郵便統合、アイテム種別別エンチャ許可表＆呪い除外、リソースパックの統合＆公開 URL 配信化。
  - **[B]** 宝箱 claim の atomic/DB 化＆当たり時のみ通知、日次賭け上限表示、コイントス金額整形、クリエイティブ拒否、デバッグコマンド権限分離。

### 4.2 `fugu-core-plugin` / `fugu-core-paper` / `fugu-core-api` / `fugu-contracts`（コア経済・報酬・郵便・難易度・HUD）
- **現状の実態**: SQLite 単一ライター通貨台帳・郵便・ログイン報酬・オンラインボーナス・デイリーチャレンジ・実績報酬・座標共有・稼働日数難易度・Companion HUD・PriceOracle（72＋1,434 件）・共有型契約。
- **友人と遊ぶ上での不足**:
  - **真の共同デイリーが無い**: `daily_progress` の PK が `(period_id, player_id, slot)`（`V7__daily_challenge.sql:20-27`）で進捗が完全に個人別、目標も毎日 `break_blocks 64` 固定。
  - デイリー完了・オンラインボーナス受取可能・郵便未受取のプレイヤー通知が無い。
  - ログイン報酬の「連続日数」に実報酬が無く（累計のみ）、長期目標（シーズン・図鑑・サーバー週間目標）が薄い。
  - バニラ sidebar が既定 off（`config.yml:23`）で、MOD 未導入勢は残高常時表示なし。
- **悪いところ・問題点**:
  - **[S] 実績報酬が過剰＋クリエイティブ可＋join 一括 backfill**: 上書き 10 件だけで **85,000 コイン**（`kill_dragon` 50,000）に加え、`achievement-cover-all: true`（`config.yml:41-72`）で全バニラ進捗にも 300〜1,500 コインずつ支払われるため **1 人あたり総額は 85,000 を大きく超える**。`AchievementRewardListener.java:19-29` に GameMode 検査なし。
  - **[S] デイリー報酬が極端に安い**: 共同 50／個人 30 コインで実績報酬と 3 桁乖離。
  - **[S] 郵便 UI が生データ露出**: `/fugu mailbox` が生 entitlementId/JSON、`/fugu claim` が `claimStatus=CLAIMED saveObserved=true` 等をそのまま表示（`FuguCorePlugin.java:1521-1575`）。
  - **[A] 稼働日カウントが Paper 稼働 24h＝1 日**: 1 日 4 時間の友人サーバーでは Day 26 到達に 150 日かかりカンスト非現実的（`ServerDayCore.java:17,38-46`）。
  - **[A] 座標 `hidden` が `/coords` チャットに効かず、TAB 座標も未配線**: `CoordinateShareService:102-103` はチャット常に正確座標、TAB `groups.yml` に `%fugucoords_line%` 未設定、`party` モード拒否。
  - **[A] オンラインボーナスが 15 分未満の切断で毎回リセット**＆AFK 判定なし。
  - `/fugu` ヘルプに内部デバッグコマンド大量混在、ログイン報酬 GUI の同期 SQLite 連打、`daily-challenge-secret` 固定文字列、未使用契約型（`BreakGlassActivationStatus` 等）。
- **改善すべきこと**:
  - **[S]** 実績報酬の SURVIVAL 限定＋`cover-all` 含むカテゴリ上限・額見直し＋backfill 制御、共有デイリーの真の共同進捗化・日替わり目標・報酬適正化・完了通知、郵便 UI の人間向けアイテム名表示＋デバッグ文言除去＋ログイン時件数通知。
  - **[A]** 稼働日のカレンダー日/設定時間化、座標 `hidden` 適用＆TAB 配線、オンラインボーナスのセッション跨ぎ保持＋通知、バニラ HUD フォールバック既定 ON、ログイン連続日数報酬。
  - **[B]** `/fugu` と `/fuguadmin` の分離、ログイン報酬非同期化、`setday` クランプ、未使用契約型整理。

### 4.3 `fugu-vault-bridge` / `fugu-rewards-bridge`（経済互換・報酬連携）
- **現状の実態**: `FuguVaultEconomy` は残高読取のみで `withdrawPlayer`/`depositPlayer` は全失敗（`VaultSyncWriteGuard`）。`vault-exclusive: true` で他経済プラグイン共存時に Core 自体を停止。`RewardGrantService` はコイン＋単一アイテム付与（`RewardsBridge` はテストのみ）。
- **不足・悪いところ**:
  - **[A]** 外部プラグインからの Vault 入出金が無言失敗しログも出ず、導入実験時に原因が分からない。`vault-exclusive: true` で柔軟なプラグイン追加を阻害。
  - **[B]** 複数アイテム・選択式・ランダム報酬が作れず、quarantine 郵便がプレイヤーから見えない。`RewardsBridge` 未使用。
- **改善すべきこと**:
  - **[A]** Vault 書き込み拒否時の初回プラグイン名ログ出力、`vault-exclusive` 方針の整理（または安全な非同期 deposit キュー検討）。
  - **[B]** 複合・選択報酬対応、quarantine の保留表示。

### 4.4 `fugu-economy-proposal-worker` / `fugu-proposal-bridge` / `fugu-proposal-contract`（AI 動的価格提案）
- **現状の実態**: 取引ログ＋保有量から JEV（キー無し時はヒューリスティック）で ±3%・最大 12 品の価格改定案を作成、HMAC 署名・1 時間 TTL・二重承認。
- **不足・悪いところ**:
  - **[S] 既定設定で自動 disable**: `config.yml:4-6` が `dev-only-change-me`＋`allow-dev-secret: false` でステージも自動置換しないため、既定では `/fuguai` すら存在しない。
  - **[S] 二重承認×1 時間 TTL×プレイヤー限定**: 友人サーバーで別 OP 2 人が 1 時間以内にオンライン承認するのは実質不可能。
  - **[A] 承認されない提案のため 10 分おきに AI API を消費し続ける**（dirty クリアされず 24h 後破棄、`FuguAiCommand.java:325-330`）。
  - **[A]** 3% 変動が小さくプレイヤー向け「今日の値動き」通知も無いため存在感ゼロ。キー無し時フォールバックの実態が固定ヒューリスティックなのに「AI」表記。
- **改善すべきこと**:
  - **[S]** ステージ時の secret 自動配布（または未設定明示）、友人サーバー向け単一 OP 承認＋24h TTL プロファイル化。
  - **[A]** 未承認キュー上限／auto-apply 無効時の dirty ポーリング停止、値動きの `/bukka`・Discord 告知。

---

## 5. 音楽・サウンド・画像共有・Discord・クライアント MOD（Cluster 5）

### 5.1 `fugu-jukebox` / `fugu-jukebox-core`（音楽ジュークボックス）
- **現状の実態**: yt-dlp/ffmpeg 取込（48kHz Opus）、個人ライブラリ、設置/背負い再生、48m 空間音響、10 バンド EQ、16 バンド `.viz`、3D カバー、モブヘドバン、非 MOD チェスト GUI。
- **友人と遊ぶ上での不足**:
  - **共有ライブラリ・ゲストのキュー追加・スキップ投票がゼロ**（`LibraryStore` は完全個人別、`PlaybackManager.control()` はオーナー限定）。DJ 1 人が音楽を独占する構造。
  - 再生開始時のチャット告知が無く、`/menu` にも未登録。
  - 非 MOD フォールバック GUI が 45 曲打ち切り（ページング無し）・音量スライダー無し・アルバム編集不可。
  - `/jb play` 補完が `trk_xxxx` の生 ID のみで曲名検索/一覧コマンドが無い。
- **悪いところ・問題点**:
  - **[S] MOD 未導入勢は無音**（代替告知すら無く、`PlaybackManager.rebuildRoster():914-945` が HELLO 済みを見ずにリスナー作成するため TAB に ♪ が嘘表示される）。
  - **[S] 5 つの操作キーが全て `UNKNOWN` 未割当**（`JukeboxClientMod.java:80-118`）、UI を開く専用キーも無い。
  - **[S] ゲスト UI の経路別 UX 欠陥（パトロール精査済み）**:
    - **Fabric MOD**: `ProtocolAuthRouter.java:177-198,255-298,491-506` は非オーナー操作を事前拒否するが、`JukeboxChannelHandler.java:304-311` が RATE_LIMITED 以外の拒否応答を何も返さないため、**全ボタンが押せる見た目なのに押しても無言で何も起きない**。
    - **非 MOD チェスト GUI**: `JukeboxFallbackGui.java:148-190` が直接 `PlaybackManager.playTrack/playAlbum` を呼ぶため、`resolveControllableInstance:1010-1040` の暗黙フォールバックにより**友人の JB 画面で曲を押すと自分の背負い／最寄り拠点 JB が鳴り出す**。
  - **[S] スロット確率 HUD と左中央座標が物理衝突**（`JukeboxNowPlayingHud.java:23-27,44-61` と `SlotOddsHudOverlay.java:16-23,40-58`）。
  - 取り込みツールパスが Windows 絶対パス固定（`C:/fugu-work/tools/yt-dlp.exe`）で起動時チェック無し。`NEARBY_PLAYING` を毎秒全員へ無駄送信。
- **改善すべきこと**:
  - **[S]** 5 キー＋UI 開閉キーの既定割当、MOD ゲストの disabled/聴取専用化＆拒否時トースト通知、非 MOD ゲストの暗黙自 JB フォールバック廃止、左中央 HUD 衝突解消、`/menu` 登録、非 MOD 向け現在曲名アクションバー/MOD 案内。
  - **[A]** ゲストのキュー差し込み（`QUEUE_ADD`）・スキップ投票・サーバー共通プレイリスト、非 MOD GUI のページング＆音量対応。
  - **[B]** 起動時 yt-dlp/ffmpeg 検査、曲名補完・`/jb list|search`、聴取者判定の HELLO 済限定、低モーション時の 3D ジャケット回転停止。

### 5.2 `fugu-soundboard`（角笛サウンドボード）
- **現状の実態**: ヤギ角笛へバニラ 24 音＋Discord 取込音を割当、周囲 32m へ再生（自分/他人の 2 系統音量）、HTTP ポート 8167 で自動パック配信。なお `fugu:silent_horn` は `FuguSoundboardBootstrap.java:10-21` で Paper `RegistryEvents.INSTRUMENT` へプログラム登録済み（データパック不要、パトロール R-01 訂正済）。
- **友人と遊ぶ上での不足**:
  - 誰が鳴らしたか表示されず、**特定プレイヤーの個別ミュート不可**（1 人うるさいと全員ミュートするしかない）。
  - 一般プレイヤーの音追加手段が無く、角笛未所持だと GUI すら開けない。お気に入り/履歴・同時再生制御なし。
- **悪いところ・問題点**:
  - **[S] 連打耐性 0.5 秒（バニラ CD 消去）**で毎分 120 回の騒音荒らしが可能（`SoundboardListener.java:75`）。
  - **[S] パック配布 URL が既定 LAN IP**（`ResourcePackHost.java:56-60`）で外部参加者にカスタム音が届かず、初回 join 時の 3 系統独立パック要求の 1 つとして飛ぶ。
  - 毎 join パック送信、Discord 再取込で削除された音が無通知リセット。
- **改善すべきこと**:
  - **[S]** パック配信の統合・公開 URL 必須化、プレイヤー別連打制限（2 秒＋バースト制限）。
  - **[A]** 個別プレイヤーミュート、「誰が何を鳴らしたか」小表示、角笛無しでも開ける GUI＋角笛入手導線。
  - **[B]** お気に入り・最近使った音、パック拒否時のバニラ 24 音フォールバック案内、起動時 `silent_horn` registry のスモーク確認。

### 5.3 `fugu-media-bridge` / `fugu-media-gateway`（画像共有・配信）
- **現状の実態**: Companion の `U`/`J` から Gateway（`:8787` / Cloudflare `https://media.knt5.com`）へアップロードしチャットへサムネ＋拡大プレビュー表示。TTL 1 時間、上限 2MB。
- **友人と遊ぶ上での不足**:
  - ギャラリー/履歴（`/media list`）・キャプション付与・宛先指定（近くだけ/特定相手）・リアクションが無い。
- **悪いところ・問題点**:
  - **[S] 非 MOD 勢はクリックしても無反応**なのに「Companion を更新してください」と誤案内（`ImageShowCommands:125`）。
  - **[S] `autoDiscord=true` 既定**（`FuguCompanionClient:53,242`）で `U` を押すだけで全 Discord 共有チャンネルへ自動投稿されるプライバシー事故リスク。
  - **[S] `public-gateway-url` 空時に `127.0.0.1:8787` が外部プレイヤーへ配信される罠**。
  - 1 人 10 秒 5 枚でチャット 20〜25 行占有。一方 `showGate`（3 件/10 秒）で 4 人同時投稿時にサムネが黙って失敗（`InlineThumbs:371-402`）。
- **改善すべきこと**:
  - **[S]** `public-gateway-url` 未設定/loopback の起動時エラー検知、非 MOD 向けブラウザ URL オープンフォールバック、`autoDiscord` 既定 `false` 化。
  - **[A]** `/media list`・TTL 24h 延長＋閲覧延長・キャプション引数対応・投稿レート調整。

### 5.4 `fugu-discord-hub`（Discord 連携・絵文字・チャット音・不在まとめ）
- **現状の実態**: DiscordSRV 経由のリンク強制（猶予 120 秒）・チャット整形・Unicode 26 種絵文字・着信音（`/chatsound`）・Kimi 不在まとめ（`/matome`）・Presence 連携。
- **友人と遊ぶ上での不足**:
  - **VC 参加状態がゲーム内に一切出ない**（`PresenceBridge` は ONLINE/IDLE/DND/OFFLINE のみ）。身内通話サーバー最大の欠落。
  - Kimi API キーが無いと `/matome` が完全無機能（ローカル要約 `CatchUpStub` は管理者専用）。
  - ギルドカスタム絵文字のゲーム内ピッカー無し（文字表示は `DISCORD-EMOJI-COPY.md` 方針どおり `:name:`）。
- **悪いところ・問題点**:
  - **[S] `link-required: true` の 120 秒英語 kick**（`LinkGraceKickListener.java:54-77`）かつ `LinkEnforcementPolicy.java:7-10` が DiscordSRV 未接続でも即 fail-closed（B-092/B-106 記述と矛盾）。
  - **[A] `/chatsound` がメモリのみで再ログインで ON 復帰**＋MC 通常チャットでも 0.5 秒毎ピンピン鳴り続ける（`ChatSoundService.java:15-55`）。※サーバー側バニラ音自体は鳴るため無音ではないが、Companion 側の `ChatSoundCue`（`CompanionHudState.java:65-70`）は未実装で二系統化（パトロール R-06 精査済）。
  - `MinecraftChatListener:37` の `event.setFormat("%2$s")` が他プラグインのランク prefix を消す可能性。`/fugudiscord` 出力が英語。
- **改善すべきこと**:
  - **[S]** リンク要求・kick の完全日本語化＋猶予 300 秒＋DiscordSRV 未接続時安全フォールバック、初回連携完了まで他通知を遅延。
  - **[A]** `/chatsound` の永続化＆Discord 受信のみ既定化、VC 参加者のゲーム内/TAB 表示、`/matome` のローカル要約フォールバック。
  - **[B]** `ChatSoundCue` 整理、prefix 保持型チャット整形、管理コマンド日本語化。

### 5.5 `fugu-companion-fabric` / `fugu-companion-client` / `fugu-companion-bridge`（Fabric MOD・HUD・キー・握手）
- **現状の実態**: 画像・HUD・ダメージ・装備・スロット確率・職スキル `R`/`G`・FOV・Jukebox を 1 MOD に統合。`HelloC2S`（`modVersion: "0.1.0"` 固定）送信。
- **友人と遊ぶ上での不足**:
  - MOD 未導入者への join 時案内がゼロで、音楽・画像・FOV 機能の存在に一生気づけない。
  - 座標共有の `PARTY` モード未実装（`CoordinateShareBridge:119-120`）、`/coords` キーバインド無し、HUD 共通グリッド・配置/スケール調整や全オーバーレイ個別 ON/OFF・共通低モーション設定無し。
- **悪いところ・問題点**:
  - **[S] 握手が実質未配線＆config コメント虚偽**: `CompanionHandshakeListener.offerHello()` がテスト専用フックのまま本番未呼出なのに `companion-required: true` で 8 秒後全員 `MISSING_MOD` キック（`config.yml:8-10` の fail-open 記述と真逆）。
  - **[S] キーバインド未割当＆衝突**: Jukebox 5 キー＋FOV 2 キーが `UNKNOWN`、`U`/`J`/`R`/`G` が「その他」カテゴリ混在。酔いやすい FOV 演出が既定 ON なのに切替キー未割当。
  - **[S] 左中央 HUD 衝突**: `JukeboxNowPlayingHud` と `SlotOddsHudOverlay` が同じ左中央座標で重複。
  - `ClientUpdateProbe` が `install.properties` 依存で手動配置勢に更新通知が出ない、握手が実版 `0.1.6-S9` を送らず版不整合を検知不能。
- **改善すべきこと**:
  - **[S]** 未導入者向け「バニラで遊べる機能 / Companion で増える機能」1 回案内、専用キーカテゴリ＆既定キー割当、握手配線の完成または `companion-required` 設定撤去、左中央 HUD 共通グリッド化（スロット着席時 Jukebox 1 行自動縮小）。
  - **[A]** 実 MOD バージョン申告＆自動更新検知、`/hud` への全オーバーレイ＋低モーション設定集約、`/coords` キー＆近距離 `PARTY` 実装。

---

## 6. 基盤・配布・インストーラ・運用導線（Cluster 6）

### 6.1 `fugu-controller`（ライフサイクル・desired-state）
- **現状の実態**: 本番は `controller/desired-state.json` のみ使用（`DesiredStateSnapshot`）。SQLite 実装 2 種（`LifecycleController`/`ControllerStore`）は本番未接続。
- **不足・悪いところ**:
  - JSON 欠損/破損で経済全停止するのに英語 MAINTENANCE メッセージのみ（`FuguCorePlugin:882-883`）、Discord 通知無し。`stage` が FuguCore の `deployment-id` を同期せず、boot 時も 64 桁 hex 検証無し。書き込みは PowerShell＋Python 依存でテスト済み atomic+fsync 実装を未使用。
- **改善すべきこと**:
  - **[S]** 日本語メンテナンス案内＋Discord 通知、preflight での `desired-state.json` 必須検証。
  - **[A]** JSON 一本化（未使用 SQLite 2 種整理）、Java CLI による fsync 書込化、Core `deployment-id` 同期。

### 6.2 `fugu-identity-registry`（アカウント相関）
- **現状の実態**: `FuguDiscordHub` から `mc:<uuid>` と `discord:<id>` を SQLite 紐づけ。競合時は即英語キック。
- **不足・悪いところ**:
  - **[S/A] `unbind`/`rebind`/`tombstone`/管理コマンドがゼロ**: Discord アカウント変更等で競合すると DB 手削除まで永久ロックアウト。
- **改善すべきこと**:
  - **[S]** 英語キック日本語化、`/fugudiscord identity resolve` コマンド＋`tombstone`/`rebind` API 追加。

### 6.3 `fugu-audit-sink`（外部監査シンク）
- **現状の実態**: ハッシュチェーン付きローカル SQLite ライブラリ。**他モジュール依存ゼロで完全未接続**。
- **不足・悪いところ**: 名前は「外部監査」だがローカル SQLite かつ未接続、検索 API・保持上限なし、`created_at_utc` がハッシュ対象外、空テーブルで検証 true。
- **改善すべきこと**:
  - **[S]** Core の通貨/管理操作監査＋`/fugu audit` として正式接続するか、身内サーバーでは割り切って削除するかを決断。

### 6.4 `fugu-preflight`（リリース検証）
- **現状の実態**: `PreflightMain` は Paper・FuguCore・Vault の 3 点のみ SHA 検証、`artifacts.lock.json` も 14 件のみ（BetterModel/GSit/29 Fugu JAR 大半は対象外）。`fabric-loader` は `UNVERIFIED_PLACEHOLDER` で通過。
- **不足・悪いところ**: 半端な JAR 構成・誤った `link-required`/`companion-required`・古いクライアント配布物でも「preflight PASS」になる。
- **改善すべきこと**:
  - **[S]** 全 29 Fugu JAR＋全サードパーティ JAR＋重要 config 不変条件＋クライアント配布物整合を preflight 検証対象へ拡張。

### 6.5 `fugu-test-harness`（E2E / 障害テスト基盤）
- **現状の実態**: ヘルパー 3 種＋6 テスト（他モジュール未参照）。実 E2E は `live-test.ps1`（mineflayer 26.1 + ViaVersion、ボット 3 体まで）。
- **不足・悪いところ**:
  - `FaultInjection` が `submitOnce.get()` 実行前に例外を投げるだけで COMMIT 境界クラッシュ未検証、`FaultHelpers`・`RestoreRehearsal` は未配線/ダミー。
  - 友達の初参加フロー（whitelist/Discord link/Companion 有無）、20 人同時負荷、ネイティブ 26.2 実クライアント目視の自動化/ゲートが未整備。
- **改善すべきこと**:
  - **[S]** 実ファイル DB での COMMIT 境界クラッシュ試験、友達初参加 6 パターン E2E シナリオ追加。
  - **[A]** 多人数 soak テスト、実バックアップ→リストア演習、未配線ダミー整理。

### 6.6 `distribution/`（`client-installer`・`packwiz`・`patchnotes-site`・`VISUAL-CHECKS`）
- **現状の実態**: `pins.json` / `installer-manifest.json` / `latest.json` が `0.1.0-S9`（2026-09-07）固定、実 Companion ビルドは `0.1.6-S9`。`packwiz` は全 3 ファイル SHA 不一致＋URL 欠落。サイト `fugu/index.html` 最新更新は 2026-10-18。インストーラは Windows 公式ランチャー専用。
- **不足・悪いところ**:
  - **[S] 古いインストーラ／`Clean-Mods.bat` が 0.1.6-S9 を 0.1.0-S9 へ無条件ダウングレード**（`Install-FuguClient.ps1:663-677,760-781`）。
  - **[S] サイトが仕様誤案内＋初見必須動線欠落（パトロール M-01）**: 削除済みの 22:00 自動ハント（`:335-344`）や旧 RTP 500 コイン（`:149,351-354`、実値 2,500）が残存、「インストーラー必須」と「バニラ接続可」が並存、Discord 連携手順・招待・レイド・Jukebox・トレーダー・Hunter スキルが一切未記載。
  - **[S] 初回 join の 3 系統独立パック要求（パトロール M-03）**: ガチャ（即時）・角笛（20tick）・ハント（40tick＋再送）が別々に LAN fallback 付きで飛ぶ。
  - **[A]** Mac/Linux/Prism/Modrinth App 非対応（Prism は強制終了のみ）、`javaMinimum: 25` 未使用（JRE 21 を落とす）、無確認強制終了、グローバル `mods` の Fabric API 移動、ログ出力なし、ホスト PC 停止でサイト/配布も全停止。
  - **[A]** `VISUAL-CHECKS.md` に B-130 P2〜P5 / B-131 / B-132 / B-121c / トレーダー模型の目視項目すら未記載。
- **改善すべきこと**:
  - **[S]** インストーラ 1.0.6（`0.1.6-S9`）リリース＆ダウングレード防止＆`Clean-Mods` コピー停止、サイトへ「参加前チェック 3 つ（MC 名申請・Installer・Discord）」＋最新仕様反映、パック要求の単一配信面統合、本番配備（B-092、ユーザー明示 OK 取得後）。
  - **[A]** ビルド〜配布物同期の一本化スクリプト、Mac/Linux/Prism 導線、`packwiz` 修復または廃止、Companion 実版ベース更新通知、サイト/zip の Cloudflare Pages/R2 化。
  - **[B]** インストールログ、強制終了カウントダウン、Java 25 検査、`VISUAL-CHECKS.md` 最新化。

---

## 7. デザイン・UX・初見体験の専門監査（Kimi K3.1 Pro 統合）

「演出を足す前に、**初見 10 分で迷わず遊べる導線・表示優先度・日本語文言の品質ゲート**を整えること」が最優先です。

### 7.1 オンボーディング設計（参加前 → 初回 → 通常時）
- **[S] 参加前（サイト）**: hero 直下に「① MC 名申請 ② 最新 Installer ③ Discord 参加」の 3 ステップを配置し、最後にサーバーアドレスをコピー。
- **[S] 初回入室（〜2 分）**: Discord 連携完了まで他の巡回通知を抑制し、日本語の単一初回カードで `/discord link` 手順と残り秒数だけを提示。
- **[S] 連携完了後（2〜10 分）**: 「① `/loginreward` ② `/menu` で職業 ③ フレンドと合流」の 3 ステップを表示。非 MOD 勢には「バニラで遊べる機能 / Companion で増える機能」を明示。
- **[A] `/menu` の 5 カテゴリ再編**: 38 ボタン羅列を「はじめて／冒険／育成／お店とコイン／みんなと遊ぶ」へ再編し、最上段に未受取・今日の進行・検索を集約。

### 7.2 HUD / ActionBar 優先順位と共通グリッド
- **[S] ActionBar 5 段優先度（単一オーナー化）**: ① 致死状態・Raid 抽出カウント ② ハント予告・職スキル応答 ③ 一時ポーション・操作トースト ④ Combat ソウル/CD（Raid/Hunt 中は Companion 側へ退避） ⑤ 群れ湧き等。BossBar・ActionBar・TAB の 3 重表示を廃止。
- **[S] 共通 HUD グリッド（左中央衝突解消）**: 左上＝一時イベント（Raid/ハント）、左中央＝Jukebox（スロット着席時は 1 行へ自動縮小）、右下＝残高・戦闘状態。`/hud` に全トグル＋「動きを減らす」を集約。

### 7.3 日本語文言（Copy）品質ゲート＆ビジュアル/サウンド調整
- **[S/A] 開発文言の排除**: `Oracle oracle v12` → `基準価格 100 → 購入 120 / 買取 80`、`payload={...} / saveObserved=true` → `コモンガチャ券 ×2 — すべて受け取る`、`uses 0/8` → `売り切れ — 明日 02:00 に補充`、`special=0 rep=0` → `なじみ度 18 / 次の特典まであと 2`、`permission denied` → `この操作は OP 専用です`。敬体ベース・GUI 名刺のみ体言止めで統一。
- **[A] 演出 3 段階統一＆低モーション対応**: 通常＝短い音、成功＝色＋音、伝説＝タイトル＋全体告知。ガチャ 2tick クリック連打の整理＋演出省略、ハント連続 `FLASH` 抑制、Jukebox 3D カバー回転の低モーション停止、ハント/Raid/デイリー共通の「チーム結果カード」。
- **[B] BetterModel トレーダー**: 現行仮素材 8 体は配色・帽子で識別可能なため、全面作り直しより先に「店先看板・職業プロップ 1 点（剣/籠/袋/定規等）・納品時お辞儀反応」で生活感を補強。

---

## 8. 推奨改善ロードマップ（友人サーバー公開・継続運用に向けて）

### Phase 1: 崩壊防止＆初見ブロッカー除去（最優先・本番配備前）
1. **経済・戦闘の重大欠陥修正**: ガチャ→GUI「なんでも買取」裁定封鎖（`fugu:gacha_prize` タグ or 価格重み付け）＆コインガチャ日次上限、実績報酬の SURVIVAL 限定＆`cover-all` 含む額見直し、DeathKeep 査定のエンチャ/付加対応、ペット武器エンチャ上限、EnchantBridge の安全キャップ＆消費エンチャ制限＆呪い除外。
2. **プラグイン間衝突＆HUD 解消**: ActionBar 優先度調停、左中央 Jukebox/Slot HUD 衝突解消、`HealthNametag` の Raid/Hunt ボス名保護、`CrazyPackSpawner` の Raid/Hunt 除外、`CombatDamageListener` 優先度 `HIGH` 化、死にステ 6 種対処、`personalSurvive` 連打バグ修正。
3. **入室・サイト・配布の安全化**: `LinkEnforcementPolicy` の DiscordSRV 未接続時安全化＆日本語初回カード、`companion-required` コメント整合、インストーラ 1.0.6 発行＆ダウングレード防止、サイト誤記修正（22 時ハント/RTP 2,500）＋Discord 手順＋最新機能追記、3 系統パック要求の統合＆公開 URL 必須化。

### Phase 2: 友人マルチプレイの「楽しさ」引き上げ（体験の核）
4. **入口と UX 品質ゲート**: `/menu` の 5 カテゴリ再編（Raid/Jukebox/不在まとめ/ミニオン/ポーション/エンチャント追加）、`/raid` 単発 GUI 化、郵便・Shop・村人 Lore の日本語整理、Jukebox 5 キー＋FOV キー既定割当、Jukebox ゲスト操作の MOD 無言拒否＆非 MOD 誤再生修正、非 MOD ブラウザ画像フォールバック、`autoDiscord` 既定 `false`。
5. **少人数マルチ詰まりの解消**: Market 全体上限撤廃/人数連動＆blackout 0 化、Auction 参加 0 早期終了＆BIN、Trade 承諾リクエスト＆参考価格、SignShop 一括売買＆売上統計、村人素の分離＆価格体系統一＆個人枠在庫、デイリーの真の共同進捗化＆報酬適正化、ハント人数スケーリング、Raid 個人ルート＆他コンテンツ報酬接続。
6. **ソーシャル＆盛り上がり**: Jukebox ゲストキュー追加・スキップ投票・共有プレイリスト、Discord VC 参加者表示、RGB モブ現実確率＋全体告知＋参加分配、ポーションのスプラッシュ投擲化＆FOV 未導入保護、ガチャ 10 連・レア告知・スロット実況適正化、角笛連打制限＆個別ミュート。

### Phase 3: 長期やり込み・基盤整理
7. **やり込みと循環**: FuguCombat 2 職目＋ボスドロップ接続、作業台 Lv5 後の再抽選/移植/防具付加、国庫の使途（イベント/公共還元）、ミニオンフィルタ＆上限、バッグ保存最適化＆共有バッグ、`/sethome`・非同期 RTP、AI 提案の単一 OP/24h TTL 化、トレーダーの職業プロップ＆反応。
8. **保守性・運用強靭化**: Preflight の全 JAR/設定拡張、`fugu-audit-sink`/`fugu-controller`/`fugu-test-harness` の死にコード整理、Mac/Linux/Prism 導線、Cloudflare Pages/R2 配布、実クライアント目視チェック消化。

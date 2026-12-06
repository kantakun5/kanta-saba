# Fugu 常時パトロール兼デザイン/UX 専門監査

- 作成日: 2026-12-01
- 担当: Kimi K3.1 Pro（独立ファクトチェック＋デザイン/UX）
- 対象レポート: `docs/audits/2026-12-01-CONTENT-PLAYABILITY-AUDIT.md`（554 行を全文確認）
- 調査方法: 対象レポートの主張を、現行ソース・リソース設定・配布物・文言表・画像素材へ個別に遡って読み取り検証
- 範囲外: 本番環境、プレイヤー DB、秘密ファイル、実クライアントでの操作/聴取。本稿の「確認」は**コード上の確認**であり、実機で再現済みという意味ではない
- 判定:
  - **CONFIRMED**: 主張の要点を実ファイルで裏付け
  - **CORRECTION**: 誤認、誇張、経路や数値の前提抜け
  - **MISSING**: 対象レポートに無い、または具体化が不足している重要論点

---

## 0. 結論

対象レポートは、経済・戦闘・導線の主要な壊れ方をかなり正確に捉えている。特に次は本番公開前に止めるべきである。

1. **100 コインの Common ガチャから「なんでも買取」への裁定は成立する。** GUI 経路にはガチャ品を止めるタグも日次上限も無い。シード価格 CSV を使った近似では、100 コインの費用に対し、基本買取約 338.87 コイン＋Common エンチャント加点の期待約 101.11 コインで、**1 回あたり約 +339.98 コイン**となる。対象レポートの「+200 超」は方向として正しいが、むしろ過小評価である。
2. **初見の最初の 2 分が公開ブロッカー。** `link-required: true` と 120 秒英語猶予に対し、サイトには Discord 連携手順が無い。一方、同じサイトは 22 時自動ハント、RTP 500 コインという削除/変更済み仕様を案内している。ダウングレードするインストーラーも残っている。
3. **対象レポートには重要な誤認もある。** `fugu:silent_horn` はデータパック不要で Paper Bootstrap 登録されていた。Jukebox の「自分の JB が鳴る」問題は、非 MOD チェスト GUI では成立するが、Fabric MOD 経路では事前認証で止まり、代わりに操作が無言で捨てられる。Hunt ボスの `ATK09` 判定はスコアボードタグで残るため、全壊ではない。
4. **演出不足より、情報と演出の取り合いが深刻。** ガチャとハントには音・粒子・タイトルがある。しかし ActionBar は戦闘 HUD が上書きし、Jukebox とスロット確率は同じ左中央へ重なり、初回には複数パック要求が来る。次は粒子を足すのではなく、**導線・表示優先度・モーション調整を設計する**べきである。

監査結果は **CONFIRMED 25 項目 / CORRECTION 8 項目 / MISSING 7 項目**。以下の証拠番号は本稿の管理番号で、バグ修正済みを意味しない。

---

# ミッション 1: 独立ファクトチェック

## 1. CONFIRMED — 直接裏付けが取れた指摘

| ID | 判定 | 検証結果と実ファイル根拠 |
|---|---|---|
| C-01 | **CONFIRMED（最重要）** | **ガチャ→買取裁定は成立する。** `GachaPrizePool.java:44-59,75-131` は全対象 Material を均等に選び、必ず 1 エンチャントと真 Lv PDC を付ける。景品 PDC は `fugu:enchant_true_*` だけで、買取除外に使える `fugu:gacha_prize` は無い。`GachaPullService.java:636-702,1288-1359` では 100 コインの hold/capture 後に開封し、Common 回数の日次ゲートも `CasinoWagerGate` 接続も無い。 |
| C-02 | **CONFIRMED（数値を再計算）** | `distribution/prices/oracle-base.csv` の 1,434 件を全件対象に再集計したところ、平均 Oracle 価格は 423.585 コイン、単純 80% 買取期待は **338.868 コイン**。上位 20 品だけでも全プール 1 回へ 211.283 コイン寄与する。Common の主帯 90%（Lv1〜9）＋上振れ 10%（Lv10）と `ShopBuyback.java:11-28` の `45×sqrt(Lv)` から、エンチャント加点期待は約 **101.107 コイン**。費用を差し引くと約 **+339.975 コイン/回**（端数処理・天井・3% 無料スピンを除く近似）。 |
| C-03 | **CONFIRMED（見落としブロック条件を確認）** | GUI 買取 `ShopPurchaseService.java:524-598` は、Fugu ポーション、中身入りコンテナ、中身入りバッグ、Oracle 未収載だけを除外し、通常のガチャ景品を `pricing.quoteBuyback()` へ通す。`ShopPricing.java:84-115` は Meta 付き景品でも Material の Oracle 価格を使い、`ShopEnchantments.java:26-54,93-112` は通常エンチャントに加えて真 Lv を読む。400ms デバウンスと単一 in-flight はあるが、利益を止める条件ではない。 |
| C-04 | **CONFIRMED（限定条件も明確化）** | `/shop sell` のコマンド経路 `ShopPurchaseService.java:312-359` は素の `new ItemStack(material)` を数えるため、Meta 付きガチャ品を売れない。**裁定に使えるのは GUI「なんでも買取」からインベントリの景品を直接売る経路**である。対象レポートどおり GUI には日次買取上限が無い。上限対策はコマンドだけでなく必ずこの経路へ適用すべきである。 |
| C-05 | **CONFIRMED** | Combat の死にステ 6 種はそのまま残っている。`StatKey.java:8-25` の抽選対象 18 種に `SOUL_DAMAGE / ELEMENT_DAMAGE / HEALING / CC_RESIST / SKILL_RANGE / CAST_SPEED` があり、モジュール内の参照は `CombatStats.java:48-109` の getter 定義だけで、実戦処理へ効果が渡っていない。 |
| C-06 | **CONFIRMED** | `CombatDamageListener.java:66-132` は `EventPriority.MONITOR` で `event.setDamage()` する。`HuntListener.java:81-94` も MONITOR で `event.getFinalDamage()` を集計するため、登録順と最終値を前提とする Bukkit イベント規約の両面で不適切である。 |
| C-07 | **CONFIRMED** | `CombatHud.java:32-53` は 10 tick ごと、職業を持つ全オンラインプレイヤーへ無条件 `sendActionBar()` する。Raid 抽出（`RaidRunService.java:873-884`）、HuntHud（`HuntHud.java:17-38`）と同じ領域を奪う。 |
| C-08 | **CONFIRMED** | 群れ湧き除外は無い。`CrazyPackSpawner.java:86-169,185-219` は alive/survival 以外の候補に Raid/Hunt ワールドやアリーナ条件を持たず、`CUSTOM` で出し、最高地表+1 に置く。`HuntGuardListener.java:162-178` はアリーナ内でも `CUSTOM/COMMAND` を許可する。Raid では屋根上に出て到達不能になる可能性まで含めて干渉を設計すべきである。 |
| C-09 | **CONFIRMED** | `HuntBossKit.java:847-855` の `personalSurvive` は予告無しでも `clutch` を付与して無条件 true。CRAFTER は使用点 8＋回答点 20 の **28 支援点**（`HuntSupportScore.java:9-24`、`HuntService.java:660-674`）になる。`HuntService.java:470-476` は参加人数を HP 計算へ使わず、`config.yml:31` の `hunt.boss-health: 400` をそのまま渡す。 |
| C-10 | **CONFIRMED** | `DeathKeepPricing.java:38-66,69-82` は Material と個数、バッグ内の Material 価格しか見ず、通常/真エンチャントや crafting 付加を読まない。`config.yml:21` の未収載価格は 100 minor＝1 コインである。 |
| C-11 | **CONFIRMED** | `PetGearItems.java:66-75,95-105` は Sharpness 等を補正せず `PetWeaponMath.outgoing()` へ渡す。`PetWeaponMath.java:28-63` と `config.yml:24-29` により、武器攻撃＋エンチャントを `fraction=1.0` でそのまま加算する。Lv255 Sharpness では +128.5 が付く。 |
| C-12 | **CONFIRMED** | `RtpService.java:30-41` は決済前にメイン経路上で検索を同期実行し、`SafeGroundSearch.java:21-30` は各回 `world.getHighestBlockAt()` を呼ぶ。非同期チャンク生成はない。回数は CORRECTION R-03 参照。 |
| C-13 | **CONFIRMED** | POOP_SLIP の説明 `PotionTexts.java:69` は「崖から落ちても死なない」。落下処理 `PotionListener.java:70-82` は `HIGH_GRAVITY` しか見ず、`PotionService.slipTick():162-188` は水平速度だけを扱う。文言どおりの落下死防止はない。 |
| C-14 | **CONFIRMED** | FOV 消費不整合は残る。`PotionService.java:66-93` は `sendFov()` の boolean を無視して飲用済みとして進め、`PotionListener.java:29-56` は未導入時のキャンセルをしない。`CompanionFovService` 不在時に `sendFov()` が false でもアイテム消費は通常どおり進む。 |
| C-15 | **CONFIRMED** | Jukebox 5 キーは `JukeboxClientMod.java:80-118` で全て `InputConstants.UNKNOWN`。FOV 演出/モーション軽減も `FuguCompanionClient.java:136-149` で未割当。画像 U/J と職スキル R/G は設定済みだが、汎用 MISC カテゴリである。 |
| C-16 | **CONFIRMED** | `LinkEnforcementPolicy.java:7-10` は添付/allowlist を見ず `configured` を返す。`FuguDiscordHubPlugin.java:201-213` は未接続・allowlist 空でも enforcement を登録して fail-closed ログを出す。猶予は `config.yml:2-3` の 120 秒で、案内と kick は `LinkGraceKickListener.java:54-77` の英語である。 |
| C-17 | **CONFIRMED** | `ChatSoundService.java:15-35` の ON/OFF は `ConcurrentHashMap` のみで、再ログイン後は既定 ON に戻る。MC 通常チャットでも `MinecraftChatListener` から呼ばれ、Discord 受信でも鳴る。`CompanionHudState.java:65-70` は `ChatSoundCue.shouldPlay()` が true のとき return するだけで、 Companion 側の音は鳴らしていない。ただしサーバー音そのものは鳴るため、優先度は CORRECTION R-06 参照。 |
| C-18 | **CONFIRMED** | Companion configuration handshake は `FuguCorePlugin.java:217-241` で `companion-required=true` を fail-closed と明記して登録するが、Hello を埋める入口は `CompanionHandshakeListener.java:107-115` のテストフックだけ。リポジトリ内に他の `offerHello()` 呼出は無く、true では MISSING_MOD 拒否へ進む。`config.yml:8-10` の「true は fail-open」コメントは現行コードと逆である。 |
| C-19 | **CONFIRMED** | `AchievementRewardListener.java:19-29` と `AchievementRewardService.java:68-81,119-180` には GameMode 検査が無く、達成時と join 時 backfill の両方で報酬を与える。上書き 10 件は `config.yml:74-114` の合計 85,000 コインで数値も一致する。 |
| C-20 | **CONFIRMED** | 郵便の開発者出力は残る。`FuguCorePlugin.java:1521-1535` は entitlement ID・type・生 JSON を出し、`:1555-1575` は `claimStatus=CLAIMED saveObserved=true` と `remaining=` を出す。`/menu` から開く一般機能の出力として不適切である。 |
| C-21 | **CONFIRMED** | `VillagerInteractListener.java:18-32` は `AbstractVillager` 全て（素の村人だけでなく WanderingTrader を含む）をキャンセルして Fugu GUI へ送る。`VillagerPricing.java:92-137` は結果 Material のみで価格を決め、エンチャントの種別/Meta を見ない。`oracle-base.csv` の `minecraft:enchanted_book=500` のため修繕本も同じ基準価格帯になる。 |
| C-22 | **CONFIRMED** | `fugu-market/config.yml:8-15` は個人コスト上限 20,000、サーバー合計 40,000。`MarketBook.java:608-617` は `openCost()+amount` を全体上限で拒否する。2 人が各 20,000 まで持てば全体枠は枯渇し、3 人目は買えない。 |
| C-23 | **CONFIRMED** | 配布物は `pins.json:4,28-31`、`installer-manifest.json:4-5,31-35`、`client/latest.json:3-14` が `0.1.0-S9`、実装は `fugu-companion-fabric/build.gradle.kts:5` の `0.1.6-S9`。`Install-FuguClient.ps1:663-677,760-781` はピンした古い jar を強制コピーするため、`Clean-Mods.bat` 経由でも古いコンパニオンへ戻る。 |
| C-24 | **CONFIRMED** | `/menu` の現行 `HubCatalog.java:21-139` には Jukebox、matome、minionsell、ポーション図鑑が無い。さらに新しい Raid 入口も無い。`/raid` 引数なしは `RaidCommand.java:100-102` で `test` になり、一般向けの Raid ハブではない。 |
| C-25 | **CONFIRMED** | `traders.yml:5` は価格等が仮と明記し、闇市トーテム 3,000,000 minor＝30,000（`:895-898`）、ドラゴンエッグ 20,000,000 minor＝200,000（`:923-926`）。CSV はそれぞれ 625 と 5,000 で、レポートの 48 倍・40 倍は正しい。 |

## 2. CORRECTION — 誤認・誇張・経路/数値の前提抜け

### R-01: `fugu:silent_horn` はデータパック不要で登録されている
**対象レポートの S 指摘「データパックが存在しないため二重再生」は誤り。**

`FuguSoundboardBootstrap.java:10-21` は Paper の `RegistryEvents.INSTRUMENT` に `fugu:silent_horn` を登録する。`FuguSoundboardPlugin.java:116-123` は登録済み実体を取得し、見つからない場合だけ警告する。`SilentHorn.java:5-17` は最小 range/duration で音量 0・CD 0 にし、`SoundboardListener.java:20-25,72-82` はサーバー側再生もキャンセルする。したがってリポジトリに `silent_horn` 用データパックが無いこと自体は欠陥ではない。S から外し、起動時の registry 有無を smoke test する運用確認に留めるべきである。

### R-02: Jukebox ゲスト問題は MOD と非 MOD で結果が違う
**「友人の JB 画面で曲を押すと自分の拠点の JB が鳴る」という一文を全 UI に当てはめるのは誤り。**

- **Fabric MOD**: `ProtocolAuthRouter.java:177-198,255-298,491-506` は instanceId 指定の `PLAY_TRACK / PLAY_ALBUM / CONTROL` を非オーナーで拒否する。したがって `PlaybackManager.resolveControllableInstance()` の自 JB フォールバックへは到達しない。さらに `JukeboxChannelHandler.java:304-311` は RATE_LIMITED 以外の拒否に何も返さず、実害は**全て押せる見た目のゲストボタンを押しても無反応**となる。
- **非 MOD チェスト GUI**: `JukeboxFallbackGui.java:148-167,170-190` は ProtocolAuthRouter を通らず直接 `playTrack/playAlbum` を呼ぶ。ここでは `PlaybackManager.java:145-175,1010-1040` が他人の instanceId を権限不合格とした後、自分の背負い/最寄りの設置 JB にフォールバックするため、**対象レポートの「自分の JB が鳴る」が成立する**。
- `PlaybackManager.control():262-270` 自体は他人セッションの操作を拒否するので、問題は操作許可の有無だけでなく、**再生先を暗黙に切り替える API と UI の不一致**である。

### R-03: RTP 探索回数は最大 256 回ではなく 288 回
`RtpService.java:34-41` は初回 32＋失敗時追加 8 ラウンド×32 なので 9 バッチ、**最大 288 回**の `getHighestBlockAt` に達する。問題の方向は正しいが、回数は 12.5% 過少である。

### R-04: FOV ポーションの既定価格は 600 コインではない
`fugu-potions/config.yml:62-69` では広視野 120 コイン、狭視野 80 コイン。600 コインは AMPLIFY（同 `:6-9`）の価格である。未導入消費という体験問題は残るが、「600 コイン相当が消える」という損失額は誤り。

### R-05: HealthNametag の影響範囲は「Hunt ボス判定も破壊」まで広くない
`HealthNametag.java:63-65` が customName を置き、visible=false にするのは正しい。ただし現行 `labelFor():50-54,76-95` は Crazy/RGB では接頭辞を保持するため、全敵が「❤ HP のみ」ではない。また `AttackEffectListener.java:103-120` は `fugu_hunt_boss` タグを名前より先に見るので、**Hunt の ATK09 ボス判定は残る**。実際に問題になるのは Raid エリートと、タグを持たない単なる named mob である。`RaidMobService.java:347-359` はエリート名を設定するので、こちらは表示と boss-like 条件の双方を失う。

### R-06: ChatSoundCue は死にコードでも、チャット通知音は無音ではない
`CompanionHudState` の未実装は正しいが、同時に `ChatSoundService.java:38-55` がバニラ `BLOCK_NOTE_BLOCK_PLING` を再生する。ユーザー影響を S「機能が動かない」と読むべきではなく、現状は**サーバー音が二系統に分かれている実装整理と、うるささの調整（A/B）**である。`DiscordSrvChatHook.java:7-24` も、Bukkit HandlerList の無い DiscordSRV API を誤登録しないための明示的な no-op であり、単なる未実装と同等には扱えない。

### R-07: ペットのエンチャント問題は真 Lv2048 がそのまま全適用されるわけではない
`PetGearItems.enchantLevel()` は Bukkit `stack.getEnchantmentLevel()` を読み、`fugu:enchant_true_level` は読まない。Gacha の保存表示レベルは 255 にキャップされるため、レポートの Lv255 例は成立するが、**PDC だけ高い真 Lv2048 がペットへそのまま乗るという前提は示せない**。一方で武器の属性値と付加も係数調整なしなので、上限設計自体は必要である。

### R-08: 85,000 コインは実績 reward の全部ではない（過小評価の補正も兼ねる）
85,000 は config 上書き 10 件の合計として正しい。しかし同じ `config.yml:41-72` の `achievement-cover-all: true` とカテゴリ既定により、上書き以外の通常実績にも story/adventure 500、husbandry 500、nether 1,000、end 1,500、other 300 コインを支払う。**「最大損害は 85,000」と読めるサマリーは誤導で、実際の一人あたり総額はこれより大きい。** 対象レポートが cover-all に触れてはいるものの、最優先削減/停止の対象を上書き 10 件に限定しない方がよい。

## 3. MISSING — レポートに不足していた重要論点

### M-01: 公開サイトが仕様と初見の必須動線の双方で壊れている
`distribution/patchnotes-site/fugu/index.html` の確認結果:

- 22 時自動案内を残す（`:335-344`）が、`docs/STATUS.md:76` では 22:00 自動開始を削除済み。
- RTP を **500 コイン**と二箇所に書く（`:149,351-354`）が、現行 `fugu-player-ux/config.yml:1` は 250,000 minor＝**2,500 コイン**。
- 「インストーラー必須」（`:52-56`）と「バニラ接続もできることがある」（`:405-408`）が同時にあり、現行 `companion-required: false` との役割が曖昧。
- `link-required: true` に必須の **Discord アカウント用意・招待入室・`/discord link`・120 秒猶予**の手順が、install/start/FAQ のどこにも無い。

対象レポートは「サイトが古い」としているが、具体ブロッカーとして、**ホワイトリスト申請 → MOD 導入 → Discord 連携 → 初回報酬の 1 ページ手順が必要**である。

### M-02: Jukebox HUD とスロット確率 HUD は同じ左中央に実装で重なる
`JukeboxNowPlayingHud.java:23-27,44-61` は X=8、Y=画面中央-44 の 194×88 カード。`SlotOddsHudOverlay.java:16-23,40-58` も X≈6、(画面高さ-パネル高)/2 の左中央テキストである。レイアウト管理者や排他条件は無い。隣で音楽を流しながらスロットに座ると、曲名/ジャケット/ビジュアライザーと確率表が重なる。レポートの「HUD 過密」を、修正すべき具体的座標衝突へ落とせる。

### M-03: 初回 join で独立した最大 3 系統のパック要求が別々に来る
- ガチャ: `GachaResourcePackListener.java:17-21` で join 送信、`GachaResourcePackService.java:82-87,139-144` は public URL 未設定時 LAN fallback。
- 角笛: `SoundboardPackListener.java:17-25` が 20 tick 後に送信、`ResourcePackHost.java:56-60,121-129` も同じく LAN fallback。
- ハント: `HuntModelPack.java:73-78,88-106` は起動時 40/80/200 tick の全体再送＋join 40 tick 送信、URL も LAN fallback。

対象レポートは公開 URL の個別問題を挙げているが、**同一初回に役割の異なるプロンプトを分散送信する設計自体**も問題である。単一マニフェスト/配信先、役割を一文でまとめた同意導線へ統合すべきである。

### M-04: 「はじめての 10 分」を案内する join 起点がない
`HubCatalog` は経済・戦闘・移動・カジノ等 38 個を一度に並べ、初回おすすめや段階解除がない。`fugu-command-hub` に初回 join チュートリアルは見当たらず、Raid は `/menu` にもサイトにもない。`HuntGui.java:58-65` は現在キットに関係なくニッキルム用ののこぎり説明を固定表示するため、初めての協力コンテンツほど「結局何をすればいいか」が分かりにくい。

### M-05: MOD ゲストの権限拒否が無言なのは独立した UX 欠陥
対象レポートはボタンが押せることに触れているが、拒否応答の下落ちが抜けている。`JukeboxChannelHandler.java:304-311` は `UNAUTHORIZED` を含め RATE_LIMITED 以外を何も返さない。ゲストには `/jb grab` や自分の再生先選択という許可操作があるのに、できる操作とできない操作の区別が視覚にもチャットにも出ない。

### M-06: 非 MOD の非対応を隠す二重表現が残っている
サイトは「Companion HUD」「職スキル」中心で、Jukebox・画像・FOV を未導入者にどう見せるかを説明していない。コード側も `PlaybackManager.rebuildRoster():914-945` は HELLO 済みかを見ずにリスナーを作り、TAB には音楽を聴けない人まで出し得る。必要なのは「全員で同じ機能」という見せ方ではなく、**バニラで遊べる機能 / Companion で増える機能の明示**である。

### M-07: 大量の視聴覚演出に、戦闘用のモーション/サウンド調整経路がない
`HuntFx.java:29-46,99-163,178-202,230-249` は多重サウンド・多数粒子・`FLASH`・雷エフェクトを戦技ごとに出す。`GachaReelGui.java:132-200` は抽選中、2 tick ごとにクリック音を鳴らす。FOV には `reduceMotion` があるが、ハント/ガチャ/3D ジャケットには共通設定が無い。演出を増やす前に**低モーション・点滅抑制・効果音カテゴリ**を一本化する必要がある。

---

# ミッション 2: デザイン・UX・演出の専門監査

## 4. 想定する初見体験（最初の 10 分〜1 週間）

> 実機確認ではなく、現行導線から辿った体験シナリオ。つまずく順番を改修対象と対応付ける。

| 時間 | 初見の友人がやること | 現状の体験 | 必要なデザイン改修 |
|---|---|---|---|
| 参加前 | knt5 サイトを開き、ホワイトリストと MOD を準備 | 住所と zip は分かるが、Discord 必須が見つからない。古い zip で Companion を戻す危険がある | 「参加前チェック 3 つ（MC 名申請・Installer・Discord）」を hero 直下に置き、配布 version を単一正本化 |
| 入室〜2 分 | ゲームに入る | 英語の 120 秒カウントを読みながら `/discord link` を探す。同時にパック要求や報酬/HUD が来る | 日本語の**単一初回カード**で Discord 連携を最優先。他の巡回通知は連携完了後に遅延 |
| 2〜10 分 | 報酬と最初の仕事を探す | サイトには `/loginreward` があるが、ゲーム内 join 起点はない。`/menu` 38 個から選ぶ | 初回だけ「① 報酬 ② 職業 ③ みんなの場所」の 3 ボタン。通常メニューへ移行する完了条件を用意 |
| その日 | コイン、ガチャ、店、RTP を試す | Oracle/JSON/minor/実数が混ざり、サイトと価格が違う。ガチャ買取で一気に経済を壊せる | 「基準価格・購入・買取・合計」だけを基本表示。裁定修正後に初回ガチャ券用途を案内 |
| 2〜3 日目 | 音楽・ハント・Raid・トレーダーへ行く | Jukebox はキー無し、Raid は入口無し、ハントは古い案内と HUD 取り合い、トレーダーは生値が多い | 各コンテンツに「行き方・誰と遊ぶ・何を得る・次の目標」の同一フォーマットを適用 |
| 1 週間目 | 習慣化、共同プレイ、育成 | デイリー額と実績額の落差、個人別進捗、早い者勝ちで協力感が薄い | 共同タスクを 1 画面に集約し、日/週の到達点と次の途中経過を見せる。全体告知は大当たりのみ |

## 5. オンボーディング導線

### 5.1 S: 「参加前」「初回」「通常時」を分ける

**推奨導線**

1. **参加前（サイト）**: ① MC 名をホストへ送る ② 最新 Installer を入れる ③ Discord に参加する。4 つ目のボタンは増やさず、最後にアドレスをコピーさせる。
2. **初回入室（ゲーム内）**: まず Discord 連携。連携完了まで通常通知を抑制し、120 秒残数と次の 1 操作だけを出す。
3. **連携完了後**: `① /loginreward ② /menu で職業 ③ フレンドと合流` の 3 ステップを出す。郵便は未受取がある場合だけバッジ表示。
4. **2 回目以降**: 初回カードを出さず、未受取・当日の共同お題・現在イベントだけを出す。`/menu` は通常メニューへ戻す。

**初回カードの文言例**

- `Discord と連携してください：/discord link を実行し、Discord で承認します。`
- `連携できました。次は /loginreward で最初の特典を受け取りましょう。`
- `迷ったら /menu。最初は「職業」と「ログイン報酬」で大丈夫です。`

技術用語 `link-required`、`ALLOWLIST`、`MISSING_MOD`、`CONFIGURATION` はプレイヤー向けには出さない。非 MOD には加入拒否ではなく `音楽・画像・FOV・HUD は Companion で利用できます` と案内する。

### 5.2 A: `/menu` を 38 個の一覧から、目的別の 5 画面へ

現行の単一 54 枠を、そのまま色替えするのではなく、次の構造に変える。

- **はじめて**: ログイン報酬、職業、郵便、初回ガイド
- **冒険**: ハント、Raid、RTP、デスキープ
- **育成**: ルーン、職スキル、Hunter、作業台、実績
- **お店とコイン**: Shop、ガチャ、取引、オークション、株、物価
- **みんなと遊ぶ**: Jukebox、サウンドボード、画像、座標、Discord、不在まとめ

最上段には「現在の未受取」「今日の進行」「メニュー検索」を置き、ボタンには生コマンドではなく、1 行の結果表示を持たせる。例: `サーバーショップ — 売買・なんでも買取`、`Raid — 最長 20 分・戦利品を持って抽出`。初回から全機能を開放する必要はなく、説明を先に読めるロック表示でよい。

## 6. GUI / HUD / Copy の一貫性

### 6.1 S: ActionBar に優先順位を付ける

推奨する単一オーナーの優先度は次のとおり。

1. 致死/致命的状態と Raid 抽出の残り秒数
2. ハントの技予告と職スキル応答
3. 一時的なポーション終了、操作結果トースト
4. Combat のソウル/全スキル CD
5. 群れ湧きなど環境告知

Combat の常時 6 スキル表示は、Raid/Hunt などの重点戦闘中は Companion 側パネルへ退避する。Hunt 中は `支援/ダメ` と現在の回避先だけに圧縮する。**同じ内容を BossBar・ActionBar・TAB の三箇所へ出さない。**

### 6.2 S: M-02 の左中央衝突を、共通 HUD グリッドで解消する

- 左上: 一時イベント（Raid/ハント）
- 左中央: 現在再生（Jukebox）※スロット着席中は折り畳み
- 右下: 残高と戦闘状態
- ホットバー直上: 単一 ActionBar を送る場合のみ

スロット着席時は Jukebox カードをジャケット＋曲名 1 行へ自動縮小する。`/hud` に `残高 / 戦闘 / 音楽 / スロット / 小さく表示 / 動きを減らす` を集約し、単独ミュート可能にする。

### 6.3 A: 生開発情報を「結果＋次の操作」へ置き換える

| 現在の実例 | プレイヤーに見せる形 |
|---|---|
| `Oracle oracle v12` | `基準価格 100 → 購入 120 / 買取 80` |
| `payload={"id":...}`、`claimStatus=CLAIMED saveObserved=true` | `コモンガチャ券 ×2 — すべて受け取る` |
| `restock待ち` / `uses 0/8` | `売り切れ — 明日 02:00 に補充` |
| `special=0 rep=0` | `なじみ度 18 / 次の特典まであと 2` |
| `FuguErrorCode.VALIDATION_FAILED` | `残高が 32 コイン足りません` |
| `permission denied` | `この操作は OP 専用です` |
| `Unknown Artist` | `アーティスト不明` |

説明の基本形は敬体で統一し、短い GUI 名刺だけ体言止めにする。日本語と英語、常体と敬体を同じ通知内で混ぜない。

### 6.4 A: Shop / Villager の Lore は詳細を折りたたむ

Shop の基本表示はアイテム名、単価、所持数、購入/売却操作の 4 点に絞り、基準価格の計算は `詳細` またはホバー追加情報へ移す。村人も `価値 give/recv` の生値をなくし、`必要なもの → もらえるもの → この取引でのなじみ度` の順にする。売り切れは赤い barrier だけでなく、次回時刻を併記する。

## 7. ビジュアル・サウンド・モデル体験

### 7.1 BetterModel トレーダー（素材を実確認）

`distribution/spikes/villager-traders/README.md` は仮素材と明示し、`contact-sheet-8.png` は 8 職を配色と帽子/服装の一部で区別できている。色だけでも武具・食・薬・闇市・防具・鉱石・魔術・建築の差は読み取れる。一方で形状は共通で、単なる静止人型に近い。したがって次の一手は**モデル全置換ではなく、店先の識別と生活感の追加**がよい。

- 入口で職業アイコンと名前を表示し、初回だけ一言で役割を案内
- 武器=小さな剣、食=籠、鉱石=袋、建築=定規など 1 プロップ追加
- 納品完了時に軽いお辞儀/手振り（反復ループではなく 1 回）
- 「仮」モデルでも可読性を実機の遠近・照度・屋内光で確認してから本番化

### 7.2 リソースパックと角笛・絵文字

ガチャ券は 16×16 の色別カードでレアの違いを把握しやすく、`slot_machine_win.png` は遠目の「WIN」と 7 の大号字で祝勝が分かる。一方、サイト/Jukebox の静かな Notion White、チェスト GUI のバニラ Items、写実的な大型カジノ筐体は別々の視覚言語である。**全面統一ではなく、Minecraft 内アイコン=平面で低彩度/レア色、祝勝=強い金色という二段構えに揃える。**

角笛の既定 24 音はバニラ音なので導入せずに楽しめるが、Discord 取込音は別配布の成否が体験を分ける。「カスタム音を聴く」目的で pack 要求が来たことをプロンプト内で明示し、失敗時はバニラ 24 音に戻る UI が必要である。絵文字は `DISCORD-EMOJI-COPY.md` の「絵を描かず `:名前:`」方針を維持し、装飾より読み返しやすさを優先する。

### 7.3 Jukebox の Notion UI と 3D ジャケット

Notion UI のカード・青アクセント・覆い掛けの情報構造は、サイトと一番一貫した UI である。3D カバーも「ここで誰かが音楽を流している」ことが対象へ働き、友人同士の演出価値が高い。ただし改善は新機能より先に次を直すべきである。

- ゲストは全員へ**聴取専用バッジ**。所有者用 PREV/STOP/NEXT は disabled または非表示
- `自分の JB で再生` を選ぶ場合だけ再生先を表示し、暗黙 fallback を廃止
- 所有者未詳/権限拒否は `このジュークボックスは聴取専用です` を必ず toast 表示
- モーション低減時は 10 秒回転と上下動を止め、TAB も非 MOD の聴取マークを出さない
- 曲名が無いところの `Unknown / trk_xxx` を日本語で human-readable にする

### 7.4 ガチャ・ハント・Raid のワクワク設計

**ガチャ**: 現在は 3 リール＋音＋上振れ通知があり、最低限の予測可能な気持ちよさはある。過剰なのは 2 tick ごとのクリック音で、レア度ではなく最後の Lv の上振れだけが強い。クリック音を落とし、リール停止時だけに音をまとめる。Epic 以上は色・短い封緘音・ 1 行全体告知にし、Common 連打は静かに高速受取できる「演出を省略」を用意する。

**ハント**: 技の方向を示す粒子や円は価値があるが、雷、FLASH、同時多重音は情報より強い。`予告=範囲と色・発動=音・被弾=短い hit` の 3 段だけを残し、連続 FLASH を減らす。報酬が 80〜150 コインなのに登場演出だけ豪華なので、終了時にチーム成績（被害、支援、共同達成）と実際の報酬を一枚で提示すると達成感が上がる。

**Raid**: 入口に「誰と・何を獲る・どこから出る」がなく、20 分は心理的に長い。ボスバーに加え、入口から出口マーカーへの短い案内、最後の 5 秒を占める抽出表示を最優先とする。新たな大量粒子は不要で、`鍵/お宝獲得 → 抽出地点表示 → 全員が帰還したら結果カード` が必要な盛り上がりである。早退者には待ちではなく結果観覧または次の準備画面を出す。

## 8. 改善デザイン方針（優先度 S/A/B）

### S — 最初に友人へ見せる前に必須

1. **参加前〜入室導線の一本化**: 最新配布物、ホワイトリスト、Discord 連携、初回カードを同じ状態にする。サイトの 22 時ハント/RTP/必須 MOD 表記を実設定へ揃える。
2. **経済/戦闘の壊れを先に止める**: 裁定为替、無限/過剰報酬、高 Lv の無制限効果を「見た目でごまかせる問題」として扱わない。修正後の体験をチュートリアルに反映する。
3. **HUD の中央管理**: ActionBar 優先順位、左中央の Jukebox/Slot 衝突、非 MOD の虚偽聴取表示を解消。各 HUD の OFF と低モーションを 1 画面へまとめる。
4. **Config/Copy の品質ゲート**: 英語 kick、`permission denied`、JSON、`Oracle vXX`、`restock`、誤った Lore を一般向けリリース対象から外す。文言表と実装の同一テストを作る。
5. **パック要求の統合と fallback**: 公開 URL は 1 配信面に寄せ、必要なパック・目的・失敗時の遊び方をひとまとめにする。個別再送を初回に連発しない。

### A — 友人の発見・協力・定着を上げる

1. `/menu` の目的別再編、Raid/Jukebox/ポーション/まとめ/ミニオンの発見導線。
2. Jukebox の所有者/ゲスト画面分離、拒否時の明示、共有キューとスキップ投票、静かな非 MOD フォールバック。
3. Shop/Villager/郵便/DeathKeep を「何を失う/得る、次は何をする」形式に直す。
4. 共同プレイ結果カード: ハント/Raid/デイリーで個人貢献と共同達成を同時に表示。
5. 演出の強さを 3 段階に統一: 通常=短い音、成功=色＋音、伝説=タイトル＋全体告知。モーション軽減にも対応。

### B — 1 週間後の愛着と見た目の完成度

1. トレーダーの職業プロップ・短い反応・商店街の看板。仮モデルの全てを作り直すより先に案内役を持たせる。
2. ガチャ図鑑、10 連、極上の友人イベント化、スロット実況の静穏化。
3. 角笛の個別ミュート、直近/お気に入り、発信者表示、カスタム音の失敗時案内。
4. Jukebox の低モーション版 3D カバー、TAB 表記の整理、サイトとの共通 UI tokens のさらなる共通化。
5. 週次目標・共同納品・なじみ度の次のごほうびを見せ、同じ報酬画面の構成を経済全般に広げる。

---

## 9. 最終推奨（指揮系統への短いまとめ）

**まず「新しい演出やコンテンツ追加」を止め、友人が実際に入室して迷わず 10 分遊べるようにする。** 修正の第一群は、ガチャ裁定、Discord 連携と古いサイト/配布、ActionBar/左中央 HUD、未応答・生デバッグ文言、複数パック要求である。素材はガチャ券・Jukebox・トレーダーの基礎が既にあるので、全面作り直しではなく、出力の優先順位と役割別 UI を整えると効果が大きい。

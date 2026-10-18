# Fugu 実装ステータス（正本）

更新: 2026-10-18  
対象ランタイム: 本番 `C:\Users\12100f\Desktop\26.2 - コピー` / 検証 `C:\Users\12100f\Desktop\26.2`（Paper 26.2-87）

このファイルが **「いま何が終わっていて、次は何か」** の唯一の正本。  
設計の詳細は `plans/`、ゲート原文は `docs/ROADMAP-S4-S10.md`、  
S5〜S10 ゲートは [progress/S5-S10-IMPLEMENTATION.md](progress/S5-S10-IMPLEMENTATION.md)、  
元ルートとの対応は [progress/ROUTE-VS-NOW.md](progress/ROUTE-VS-NOW.md)、  
実装計画は [batches/](batches/README.md)（価格提案 AI は [B-058 CLOSED](batches/B-058-JEV-PRICE.md)。チャット入札は [B-056 CLOSED](batches/B-056-AUCTION.md)、表示は [B-057 CLOSED](batches/B-057-AUCTION-COPY.md)。AH spike は [B-055 CLOSED Fallback](batches/B-055-AUCTION-SPIKE.md)。`/trade` は [B-050 CLOSED](batches/B-050-TRADE.md)）。

## スコープの読み方（混同しない）

| 名前 | 意味 | 状態 |
|------|------|------|
| **S0〜S3 サーバー側仕上げ** | Paper/Core/配布の薄い縦スライス。Fabric・dual approval・完全 FSM なし | **受入 PASS（2026-08-02）。片付け完了（2026-08-03）** → [progress/S0-S3-SERVER-CLEANUP.md](progress/S0-S3-SERVER-CLEANUP.md) |
| **D-022 フルマイルストーン** | Fabric Companion 必須、dual approval、完全 maintenance FSM、HUD 等 | **未完了（意図的に後回し）** |
| **S4** | Discord 必須リンク + 双方向テキスト + identity/TAB/catch-up stub | **LIVE PASS（2026-08-03）** + D-067/068 polish |
| **S5** | Jobs Reborn + AxMinions（seller なし） | **CLOSED PASS（2026-08-08）** → [progress/S5-JOBS-AXMINIONS.md](progress/S5-JOBS-AXMINIONS.md) |
| **S6** | Market / 自作看板 shop | **CLOSED PASS** + **Oracle 購読 LIVE PASS（2026-08-09）** → [progress/S6-MARKET.md](progress/S6-MARKET.md) |
| **S7** | Gacha / Casino 縦スライス | **LIVE PASS**（loot / coinflip / **BJ hit·stand·精算**）→ [ops/S7-S8-FRIEND-SMOKE.md](ops/S7-S8-FRIEND-SMOKE.md) |
| **S8** | RPG 生涯XP + 攻撃スポーク | **LIVE PASS**（与ダメ / リーチ ATK03–05 / クリ ATK08 / 文脈 ATK09–11）→ `fugu-rpg` |
| **S9** | Media Gateway | **S9-0〜S9-3 + I-005 LIVE PASS** → [ops/S9-MEDIA-SMOKE.md](ops/S9-MEDIA-SMOKE.md) |
| **S10** | AI workers（proposal-only） | **S10-0〜S10-3 LIVE PASS**。経済モデルは 2026-10-10 から Jev → [ops/S10-AI-SMOKE.md](ops/S10-AI-SMOKE.md) |
| **村人** | Oracle 購読 + ぶつぶつ（D-049） | **LIVE PASS（2026-08-09）** → [ops/VILLAGER-SMOKE.md](ops/VILLAGER-SMOKE.md) |
| **8/10 以降の積み上げ** | `/menu`・職スキル・チケ・Enchant・イカれモブ・`/shop`・バッグ・ハント・スロット | **コードはある。** バッグとハントは本番可（`min-players=1`）。詳細は下の「積み上げ」節 |

## いまここ（2026-10-18）

S0〜S10 の縦スライスは閉じた。フル D-022 は後回しのまま。8/10 以降は体験を先に積んだ。  
地図: [progress/ROUTE-VS-NOW.md](progress/ROUTE-VS-NOW.md)。

**いまの実装バッチ（2026-10-18）:** [B-094](batches/B-094-MEDIA-IN-GAME-PICKER.md) 画像選択をゲーム内の一覧にする — CLOSED。小さい窓で一覧を開くと描画が止まる件を直した（既定キーは J。jar 差し替えはゲームを止めてから。本番は未変更。メモは [B-091](batches/B-091-MEDIA-WEBP-GIF.md) 結果）。送った画像のクリック閲覧も同じサーフェス掴みで止まったので、`setScreen` だけにして jar を 14:32 に作り直した（同じ B-091 の結果）。mods への差し替えはゲームが止まったあと。[B-093](batches/B-093-MEDIA-FILE-DIALOG.md) は CLOSED。第1波と第2波は検証ライブ PASS で CLOSED。次は [B-092](batches/B-092-PROD-DEPLOY.md)（ユーザー OK が要る）。

playit トンネル `practically-terrier.tun.ply.gg:58136` → `127.0.0.1:8787` は 2026-10-18 に `/health` OK を確認した。B-092 の本番配備はユーザーの OK 待ち。

第1波（検証済み）:
- [B-081](batches/B-081-PRICE-TABLE.md) 値段表 — 済（CLOSED）。`price-table` PASS x2（2026-10-18）
- [B-082](batches/B-082-TAX-BUKKA.md) 税と物価 — 済（CLOSED）。`tax` と `price-basket` 各 PASS x2（2026-10-18）
- [B-083](batches/B-083-MARKET-TUNING.md) 株の調整 — 済（CLOSED）。`market-tuning` PASS x2（2026-10-18）
- [B-084](batches/B-084-CASINO-LIMITS.md) カジノ — 済（CLOSED）。`casino-limits` PASS x2（2026-10-18）
- [B-085](batches/B-085-POTION-TUNING.md) ポーション — 済（CLOSED）。`potion-tuning` PASS x2（2026-10-18）
- [B-086](batches/B-086-CRAFT-TUNING.md) 作業台 — 済（CLOSED）。`craft-affix` PASS x2（2026-10-18）。金床の改名は [ops/VISUAL-CHECKS.md](ops/VISUAL-CHECKS.md)
- [B-087](batches/B-087-SOUNDBOARD-VOLUME.md) 角笛の音量 — 済（CLOSED）。`soundboard-volume` PASS x2（2026-10-18）

第2波（検証済み）:
- [B-088](batches/B-088-PET-GEAR-VANILLA.md) ペット装備と所持金トップ — 済（CLOSED）。`pet-gear-vanilla` PASS x2（2026-10-18）
- [B-089](batches/B-089-LM-CAP-CATCHUP.md) 日数モブと追いつき — 済（CLOSED）。`lm-cap-catchup` PASS x2（2026-10-18）
- [B-090](batches/B-090-CHAT-SUMMARY-SOURCES.md) 会話まとめ — 済（CLOSED）。`chat-summary-sources` PASS x2（2026-10-18）
- [B-091](batches/B-091-MEDIA-WEBP-GIF.md) webp と動く GIF — 済（CLOSED）。`media-webp-gif` PASS x2（2026-10-18）。描画と角笛の音は [ops/VISUAL-CHECKS.md](ops/VISUAL-CHECKS.md)。目視は本番前にユーザー
- [B-083](batches/B-083-MARKET-TUNING.md) 店の売上を株の材料に（follow-up）— 済。`market-sales-signal` PASS x2（2026-10-18）。本体は第1波で CLOSED

回帰（2026-10-18）: `price-table` と `money-top` は各 1 回 PASS。`auction` の「税の半分は国庫へ、半分は消える」は 2 回 PASS。

次:
- [B-092](batches/B-092-PROD-DEPLOY.md) 本番に載せる — 計画。ユーザー OK が要る

**いまの実装バッチ（2026-10-12、並列）:** 全部 **CLOSED**。検証ライブ 2 回 PASS。本番未配備。回帰の smoke `20261012-023047`（7/7）と tax `20261012-023153`（8/8）も PASS。
- [B-072](batches/B-072-CATCH-UP.md) 後発プレイヤー補正（I-063）— 済（CLOSED）。`fugu-rpg`
- [B-073](batches/B-073-PRICE-BASKET.md) 5 品の物価表示（I-042 の表示だけ。時給目安は数字待ち）— 済（CLOSED）。`fugu-command-hub`
- [B-074](batches/B-074-DISCORD-IMAGE.md) Discord 画像をゲーム内で見る（I-005 の残り）— 済（CLOSED）。`fugu-media-bridge`、`fugu-companion-fabric`
- [B-075](batches/B-075-MONEY-TOP.md) 所持金トップ 10（I-022）— 済（CLOSED）。`fugu-core-api`、`fugu-core-paper`、`fugu-core-plugin`、`fugu-player-ux`
- [B-076](batches/B-076-DISCORD-EMOJI.md) Discord 絵文字の双方向（I-004）→ [B-077](batches/B-077-CHAT-SUMMARY.md) 不在中の会話まとめ（I-002、Kimi を使う）— 済（CLOSED）。どちらも `fugu-discord-hub`、この順で
- [B-078](batches/B-078-MINION-AUTOSELL.md) ミニオンの自動売却（I-070）— 済（CLOSED）。新モジュール
- [B-079](batches/B-079-MARKET-SPIKE.md) 株と為替の下調べ（I-052）— 済（CLOSED）。本物の株は規約で不可（moomoo 含む）。判断: 本物の為替＋架空の株、手数料は半分国庫・半分消滅
- [B-080](batches/B-080-MARKET.md) 株と為替の売買（I-052）— 済（CLOSED）。新モジュール `fugu-market`

**その後（ユーザー判断待ち）:** 本番へまとめて載せる作業は [B-092](batches/B-092-PROD-DEPLOY.md)。第1波と第2波は検証 CLOSED（2026-10-18）。中身は、検証まで終わった 2026-10-11 分と 2026-10-12 分と第2波、実クライアントの確認（`/soundboard`、Discord 画像、Companion の webp と動く GIF）、メディアゲートウェイの公開、本番への Kimi キー配置（`plugins/FuguDiscordHub/kimi-api-key.txt`。値は書かない）、LevelledMobs は [B-089](batches/B-089-LM-CAP-CATCHUP.md) の `/difficulty setday` のあと、`companion-required=true` と `link-required=true` は載せた日。着手時にあらためて OK が要る。

**I-050 AH 製品 spike:** [B-055-AUCTION-SPIKE.md](batches/B-055-AUCTION-SPIKE.md) **CLOSED Fallback（2026-09-07）** — AuctionHousePlugin 1.5.1 不採用。手順 [ops/S-AUCTION-SPIKE.md](ops/S-AUCTION-SPIKE.md)。

**T-LIVE-HARNESS:** [T-LIVE-HARNESS.md](batches/T-LIVE-HARNESS.md) **CLOSED（2026-10-10）** — 検証をエージェントが起動し、mineflayer ボットで smoke する基盤。手順 [ops/LIVE-TEST.md](ops/LIVE-TEST.md)。smoke 2 連続 PASS。本番は未変更。

**T-HUNT-VERIFY:** [T-HUNT-VERIFY.md](batches/T-HUNT-VERIFY.md) **CLOSED（2026-10-10）** — 検証ボットでハントの自動項目は PASS。目視 3 件は [ops/VISUAL-CHECKS.md](ops/VISUAL-CHECKS.md)。本番は未変更。

**B-056:** [B-056-AUCTION.md](batches/B-056-AUCTION.md) **CLOSED（2026-10-10）** — 自作チャット入札。検証ライブ 2 連続 PASS。手順 [ops/AUCTION-SMOKE.md](ops/AUCTION-SMOKE.md)。本番未載せ。

**T-BOT-SCREENSHOT:** [T-BOT-SCREENSHOT.md](batches/T-BOT-SCREENSHOT.md) **CLOSED（2026-10-10）** — ライブテストのボット視点スクショ。smoke と auction の PNG は evidence。手順 [ops/LIVE-TEST.md](ops/LIVE-TEST.md)。本番未変更。

**B-057:** [B-057-AUCTION-COPY.md](batches/B-057-AUCTION-COPY.md) **CLOSED（2026-10-10）** — オークションのチャット表示。検証ライブ 2 連続 PASS。手順は [ops/AUCTION-SMOKE.md](ops/AUCTION-SMOKE.md)。本番未載せ。

**B-058:** [B-058-JEV-PRICE.md](batches/B-058-JEV-PRICE.md) **CLOSED（2026-10-10）** — 経済 worker の AI を Kimi から TypeSafe `jev-1.13.0` へ。検証ライブ `ai-price` PASS（`blaze_rod` 40.0→40.8、2 回目クールダウン）。本物 1 回は検証通過・全部据え置き。本番未変更。

**B-059:** [B-059-JEV-ITEM-SIGNALS.md](batches/B-059-JEV-ITEM-SIGNALS.md) **CLOSED（2026-10-10）** — 品目別の売買記録 `item_trade_log`（プレイヤー列なし）と集計 v3 の `itemFlows`。ライブ `item-flows` 2 連続 PASS。本物の Jev は bot が売った骨だけ −0.41%。本番未変更。

**B-060:** [B-060-JEV-HOLDINGS.md](batches/B-060-JEV-HOLDINGS.md) **CLOSED（2026-10-10）** — 保有量（手持ち・エンダー・シュルカー・バッグ・チェスト類）を集計 v4 に。新プラグイン `FuguHoldings`。4 レーン並列。ライブ `holdings` 2 連続 PASS。本番未変更。

**いまの実装バッチ（並列）:**
- [B-061-JEV-MIN-TRADES.md](batches/B-061-JEV-MIN-TRADES.md) **CLOSED** — 7 日の取引が 3 回未満か 16 個未満なら据え置き（大量保有の値下げだけ −1% まで）
- [B-062-LM-RULES.md](batches/B-062-LM-RULES.md) **CLOSED** — LevelledMobs の `rules.yml` が文字化けで読めず、**日数モブは本番でも効いていなかった**。検証で復旧（日数 11 でゾンビ体力 36）。本番は日数と倍率を見てユーザー判断
- [B-063-EXTREME-POTIONS.md](batches/B-063-EXTREME-POTIONS.md) **CLOSED** — 極端ポーション 11 種（新プラグイン `FuguPotions`、`/fugupotion give`）。ライブ `potions` 2 連続 PASS。本番未配備
- [B-064-FOV-POTIONS.md](batches/B-064-FOV-POTIONS.md) **CLOSED** — FOV 広／狭と Companion の FOV 信号。サーバー側はライブ PASS。見た目は [ops/VISUAL-CHECKS.md](ops/VISUAL-CHECKS.md) の目視待ち。本番配備時に `companion-required=true` と Companion の版上げ
- [B-065-PROGRESS-REPORT.md](batches/B-065-PROGRESS-REPORT.md) **CLOSED** — 開発の進捗を Discord の 2 チャンネル（友達向け・開発ログ）にスクショ付きで投稿。文は Kimi。計画書を閉じたら親が `distribution\scripts\progress-report.ps1` を叩く。B-063 / B-064 を投稿済み

**いまの実装バッチ（2026-10-11、並列）:** 全部 **CLOSED**。本番未載せ。ユーザー選択「ポーションの入手・税・付加効果・作業台・ペット装備・角笛」
- [B-066-POTION-SHOP-BREW.md](batches/B-066-POTION-SHOP-BREW.md) **CLOSED** — 13 種を `/shop` で買える（売れない）＋醸造台。ライブ `potion-shop` 2 連続 9/9
- [B-067-TAX.md](batches/B-067-TAX.md) **CLOSED** — Jobs の段階税（500 / 2000 で 5% / 10%、東京 02:00）、看板店・`/trade`・`/auction` 2%、国庫 floor(半分)・残り burn、`/tax`。ライブ `tax` 2 連続 8/8
- [B-068-CRAFT-AFFIX.md](batches/B-068-CRAFT-AFFIX.md) **CLOSED** — 作った道具・防具にレア度と付加効果、作業台レベル（`FuguCrafting`）。ライブ `craft-affix` 2 連続 10/10
- [B-069-PET-GEAR.md](batches/B-069-PET-GEAR.md) **CLOSED** — ペットの装備画面（頭・胴・脚・武器、抱っこボタン）。ライブ `pet-gear` 2 連続 9/9
- [B-070-SOUNDBOARD-SPIKE.md](batches/B-070-SOUNDBOARD-SPIKE.md) **CLOSED** — 角笛 Soundboard の下調べ。設計どおりの部品は 26.2 にあるが、全員にボイスチャット mod と playit の UDP トンネルが要る → ユーザー判断「簡単版」
- [B-071-HORN-SOUNDBOARD.md](batches/B-071-HORN-SOUNDBOARD.md) **CLOSED** — 角笛にバニラ 24 音、約 32 ブロック、聞く人ごとの音量（`FuguSoundboard`）。ライブ `soundboard` 2 連続 16/16。実クライアントで `/soundboard` を 1 回開く確認が残る（bot はカスタム楽器の `window_items` を読めないことが多い）

既知でこのバッチと無関係: `fugu-core-plugin` の `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent` と `PhaseAClaimOrchestrationEvidenceTest` は、検証ワールドの特定 player dat を期待して落ちる（以前から、環境依存）。stage は `FuguMobBridge.jar` が無いと警告する（`:fugu-mob-bridge:jar` をビルドせず、古い jar が残る）。検証ステージの旗は `stage-prod-26.2.ps1 -StageS5 -StageS6F -StageNext -StageS9 -StageS10`。`FuguCrafting.jar` と `FuguSoundboard.jar` をそのスクリプトに足した。

進め方（2026-10-10〜）: 計画と判定は親エージェント、実装は Grok 4.7、デザインは Haiku 5.5、読み取り・雑用は Composer 2.5 のサブエージェント。テストは人ではなくエージェントが回す。見た目（アニメ・T ポーズ・パーティクル）だけ人の目視が残る。触るモジュールが重ならなければ実装は並列（計画書も複数「実装中」可）。ステージ・ライブ・コミットは親が順番に。

**SITE-KNT5-AUTH-SHAPE:** [SITE-KNT5-AUTH-SHAPE.md](batches/SITE-KNT5-AUTH-SHAPE.md) **CLOSED（2026-09-07）** — 署名セッション、httponly、`/api/users/me`。クエリ `discord_id` を信じない。

**SITE-KNT5-BOT-SHAPE:** [SITE-KNT5-BOT-SHAPE.md](batches/SITE-KNT5-BOT-SHAPE.md) **CLOSED（2026-09-07）** — Bot を中継と `!` コマンドへ切った。Client のまま。同期契約は同じ。

**SITE-KNT5-HTTP-SHAPE:** [SITE-KNT5-HTTP-SHAPE.md](batches/SITE-KNT5-HTTP-SHAPE.md) **CLOSED（2026-09-07）** — `api/routers.py` をパッケージへ切った。URL は同じ。

残件: ハントの自動確認は [T-HUNT-VERIFY](batches/T-HUNT-VERIFY.md) で閉じた。目視（チョガスの静止、のこ 2 振り、ニッキルムの予告）は [ops/VISUAL-CHECKS.md](ops/VISUAL-CHECKS.md)。本線にはしない。

済んだ積み上げは下の「積み上げ」節。計画書の置き場は `docs/batches/`。

## 残件（本線候補）

### A. 工程 15 の残り — **CLOSED（2026-08-21）**

1. **最強バックパック（I-071 / D-036）** — 自作 `FuguBags`。`/shop` 仮価格。**本番＋検証** → [ops/BAG-SMOKE.md](ops/BAG-SMOKE.md)
2. **協力ハント（I-065）** — `/hunt start` 可。**暫定 `min-players=1`（本番も）。** 仕様は 3 人以上（D-034）。検証見た目は BetterModel ニッキルム。本番見た目は巨大ゾンビのまま → [ops/HUNT-SMOKE.md](ops/HUNT-SMOKE.md)

### B. 原案にあって未着手

**チャット入札:** [B-056 CLOSED](batches/B-056-AUCTION.md)（2026-10-10、検証のみ）。表示は [B-057 CLOSED](batches/B-057-AUCTION-COPY.md)。AH 製品は [B-055 CLOSED Fallback](batches/B-055-AUCTION-SPIKE.md)。

着手前に `plans/` の該当 D を読む。コードを足す対象。

| ID | 内容 | 備考 |
|----|------|------|
| I-050 | `/trade` とオークション | **`/trade` とチャット入札は CLOSED（検証・本番未載せ）。** AH 製品 spike は CLOSED Fallback |
| I-006 | Soundboard 角笛 | **簡単版は検証 CLOSED（B-071）。** 本番未載せ。実クライアントの `/soundboard` が残る |
| I-042 | Jobs 税 / 取引税 / basket | **税は検証 CLOSED（B-067）。** basket は未。本番未載せ |
| I-052 | 株 | 案 A。実キー待ち |
| I-004 | Discord 絵文字双方向 | S4 対象外のまま |
| I-060 | 極端ポーション | **13 種と `/shop`・醸造は検証 CLOSED（B-063 / B-064 / B-066）。** 本番未載せ |
| I-061 | craft affix | **検証 CLOSED（B-068）。** 本番未載せ |
| I-064 | 作業台レベル | **検証 CLOSED（B-068）。** 本番未載せ |
| I-090 | ペット装備 GUI | **装備画面は検証 CLOSED（B-069）。** 本番未載せ |
| — | `FuguEconomyGovernor.jar` | 設計名。実体は Core Oracle + villager + proposal に分割済み |

ルーン他スポークは **D-066 で停止**（攻撃テストのみ）。再開しない。

### C. 飛ばした基盤（D-022）— 触るか決めてから

dual approval、完全 maintenance FSM、verified cold backup、本番 `companion-required=true`。  
身内運用なら触らない選択もあり。触るならコンテンツ追加を止めて戻る。  
**2026-10-10 ユーザー判断:** Companion は本番で強制導入する（`companion-required=true` は次の本番配備で設定）。これで FOV ポーションと、Companion 前提の表示（アクションバーを戦闘ステータスに使わない）を使ってよい。dual approval・FSM・cold backup は引き続き後回し。

### 運用（実装対象ではない）

- 友達向け: 触ってよい = **`/menu`** / claim / ticket / Oracle読取 / Jobs給与 / ガチャ / 職スキル / EnchantBridge / difficulty / `/shop` / **`/bag`** / **`/hunt`**。検証のみ **`/trade`**・**`/auction`**・ポーションの店と醸造・税・作業台付加・ペット装備・角笛。まだ仮 = 本番ハント見た目・職ツリー
- 本番反映: jar/設定を `26.2 - コピー` へ手動同期（**プレイヤーDBは触らない**）

## いまの本番ホーム

- 配備先: **`C:\Users\12100f\Desktop\26.2 - コピー`**（本番）
- 検証: **`C:\Users\12100f\Desktop\26.2`**（stage 既定 Target。本番と混同しない）
- 再配置: `distribution/scripts/stage-prod-26.2.ps1`（既定 Target は `26.2` — 本番へは Target 指定 or 手動 jar 同期）
- 起動: 本番フォルダの `start.bat`（JDK: `C:\fugu-work\tools\jdk-25`）
- ピン: Paper **26.2-87** / VaultUnlocked **2.20.2** / DiscordSRV **1.30.5** / LuckPerms **5.5.65** / Jobs **5.2.6.6** / CMILib **1.5.9.6** / AxMinions **1.0.20**（S5-1） / LevelledMobs **4.5.3.2-b159**（I-063）
- Controller: `controller/desired-state.json` → `ACTIVE` 必須
- 友達テスト: [ops/S5-FRIEND-SMOKE.md](ops/S5-FRIEND-SMOKE.md)（LAN `192.168.11.10` / 外は **playit `atoms-buy.tun.ply.gg`** / Tailscale 任意 / Discord link 一時 off）

## 検証サマリ

### S0〜S3 サーバー仕上げ（受入）

| 項目 | 結果 |
|------|------|
| Controller ACTIVE boot | PASS |
| `/fugu status` economyActive=true | PASS |
| Vault provider=FuguCore / sync deposit 拒否 (D-017) | PASS（設計どおり） |
| `/fugu claim` CLAIMED / saveObserved=true | PASS（LIVE） |
| `/fugu claim nosave` QUARANTINED | PASS（LIVE） |
| Preflight（Paper/Vault/FuguCore SHA） | PASS（stage 配線済） |

### S0〜S3 片付け（CLEANUP）— **完了 2026-08-03**

| 項目 | 結果 |
|------|------|
| companion-required=true 実機キック | **PASS**（`MISSING_MOD` → restore 後通常参加） |
| login 報酬 LIVE 証拠の固定保存 | **PASS**（`replay=true`） |
| vault-exclusive 競合スモーク | **対象外**（競合 Economy 非搭載） |
| BootGate deploymentId 照合 | **意図的に薄い**（ACTIVE のみ） |
| stage `-SkipDiscord` | **済** |
| selftest / claim path 証拠 | **済** |

### S4（フル ROADMAP）— **LIVE PASS 2026-08-03** + polish 2026-08-09

| 項目 | 結果 |
|------|------|
| Discord リンク / 双方向チャット（ベースライン） | PASS（2026-08-03） |
| Phase 1 identity adopt | **LIVE PASS** |
| Phase 2 evidence matrix | **PASS** |
| Phase 3 presence → TAB | **LIVE PASS** |
| Phase 4 catch-up stub | **LIVE PASS** |
| D-068 表示 `MC:username:本文` | **実装**（`LinkedChatFormatter`） |
| D-067 通知音 `/chatsound` | **実装**（server sound + Companion `ChatSoundCue`） |

### S5（Jobs / AxMinions）— **CLOSED PASS 2026-08-08**

| 項目 | 結果 |
|------|------|
| ロードマップ採用（canvas → docs） | **済** |
| entry / exit / deferred 固定 | **済** |
| 証拠ディレクトリ | **済**（`s5-jobs-axminions/`） |
| S5-1 互換 spike | **CLOSED PASS**（2026-08-06） |
| S5-1 支払い経路 | **実測 PASS** — event 有・残高不変。S5-2 Bridge 必須 |
| S5-1 AxMinions | **PASS** — lumber 配置・作業、seller 未使用 |
| 権限プロバイダ | **LuckPerms 5.5.65 採用** |
| S5-2 async Core API | **CLOSED PASS**（2026-08-06）— unit + LIVE `/fugu asyncreward` |
| S5-3 JobsBridge | **CLOSED PASS**（2026-08-07）— 友達 `poterian0818` 1.00→5.00 / operation 付き |
| S5-4 AxMinions | **CLOSED PASS**（2026-08-07）— lumber / 非二重 / seller block |
| S5-5 本番 gate | **CLOSED PASS** — R1 restart / R2 Bridge fail-closed（数値未記録・運用確認） |

### S6（Market / ショップ）— **CLOSED PASS 2026-08-09**

| 項目 | 結果 |
|------|------|
| entry / exit / deferred 固定 | **済** |
| 証拠ディレクトリ | **済**（`s6-market/`） |
| S6-0 hold/capture/release/transfer | **CLOSED PASS**（2026-08-08 LIVE） |
| S6-1 QuickShop spike | **CLOSED Fallback（2026-08-08）** |
| QuickShop Bridge | **やらない**（不採用） |
| S6-F 自作看板 shop | **F1 LIVE PASS** / F2–F5 **offline PASS**（友達 LIVE は任意フォロー） |
| S6-3〜S6-5 | **CLOSED** — `s6-close-2026-08-09.json` |

### S7 / S8 / UX（縦スライス + 深化 2026-08-09）

| 項目 | 結果 |
|------|------|
| `fugu-gacha` `/gacha pull` Core hold→capture | **LIVE PASS**（初期スモーク） |
| ガチャ loot table（レア度→実アイテム）+ 満インベ release | **LIVE PASS**（`kantatest` Common→COAL×2） |
| `/blackjack` policy disabled | **LIVE PASS** |
| `/coinflip` accept/deny + dual-hold escrow | **LIVE PASS**（`kantatest`→`kanntakun05` stake=1 / fee 0%） |
| `fugu-player-ux` RTP / 鏡 / ペット | **unit PASS** / `-StageNext` |
| `fugu-rpg` 生涯XP + ATK01–11 unlock | **LIVE PASS** |
| ATK01/02 PvE 与ダメ乗数 | **LIVE PASS**（+35%/+50% + crit音/パーティクル体感確認） |
| `fugu-sign-shop` 表示距離 | **LIVE PASS**（ItemDisplay/価格 TextDisplay 約15マス） |
| 友達スモーク手順 | [ops/S7-S8-FRIEND-SMOKE.md](ops/S7-S8-FRIEND-SMOKE.md) |
| 証拠 | [s7-s8-live-smoke-2026-08-09.json](../distribution/spikes/evidence/s7-s8-live-smoke-2026-08-09.json) / [s7-s8-deepen-2026-08-09.json](../distribution/spikes/evidence/s7-s8-deepen-2026-08-09.json) |

### S9 Media（S9-0〜S9-2 LIVE 2026-08-09）

| 項目 | 結果 |
|------|------|
| entry / exit / deferred 固定 | **済** — [progress/S9-MEDIA.md](progress/S9-MEDIA.md) |
| `fugu-media-gateway` health / token / inspect reject | **unit PASS** |
| Gateway `POST /v1/upload` + asset meta | **CLI PASS**（assetId 発行） |
| Companion CLI `MediaUploadMain` | **PASS**（Paper 非経由） |
| Paper `/media session|complete` | **LIVE PASS**（`kantatest` complete + info / バイナリ未受信） |
| Gateway Discord webhook post | **LIVE PASS**（webhook → CDN 添付） |
| Paper `/media discord <assetId>` | **LIVE PASS**（`kantatest` 可視 PNG 投稿） |
| Gateway asset TTL / DELETE tombstone | **LIVE PASS**（CLI + Paper forget） |
| Paper `/media forget` + kill 耐性 | **LIVE PASS**（`kantatest` DELETED → ASSET_DELETED） |
| 証拠 | [s9-1…](../distribution/spikes/evidence/s9-media/s9-1-live-smoke-2026-08-09.json) / [s9-2…](../distribution/spikes/evidence/s9-media/s9-2-live-smoke-2026-08-09.json) / [s9-3…](../distribution/spikes/evidence/s9-media/s9-3-ttl-smoke-2026-08-09.json) |
| 手順 | [ops/S9-MEDIA-SMOKE.md](ops/S9-MEDIA-SMOKE.md) |

### S10 AI workers — **LIVE PASS 2026-08-09**

| 項目 | 結果 |
|------|------|
| S10-0〜S10-3 縦スライス | **LIVE PASS** — [progress/S10-AI-WORKERS.md](progress/S10-AI-WORKERS.md) |
| worker に Fugu DB 資格情報なし | 設計どおり（proposal-only） |
| 適用 | dual stub → Oracle。フル D-019 は D-022 待ち |
| 手順 | [ops/S10-AI-SMOKE.md](ops/S10-AI-SMOKE.md) |

## モジュール（実装あり）

include 一覧の正は `settings.gradle.kts`。設計名との対応は [ROUTE-VS-NOW.md](progress/ROUTE-VS-NOW.md)。

| モジュール | 役割 | 備考 |
|------------|------|------|
| `fugu-core-plugin` | Paper 本番プラグイン | S0〜S3 仕上げ本体。mailbox / 報酬 / 日数 |
| `fugu-jobs-bridge` | Jobs MONEY→Core SOURCE | S5 CLOSED。段階税と `/tax` は検証（B-067） |
| `fugu-discord-hub` | S4 Hub + D-067/068 | LIVE。link はテスト中一時 off |
| `fugu-sign-shop` | S6-F 看板 shop | CLOSED。取引税 2% は検証（B-067） |
| `fugu-server-shop` | サーバー GUI ショップ | `/shop` バッグ仮売・Commonチケ・買取なんでも。ポーション分類は検証（B-066） |
| `fugu-villager-bridge` | 村人 Oracle / ぶつぶつ | LIVE |
| `fugu-command-hub` | `/menu` クリックハブ | UX 層（I-* に無い）。`/tax` の入口は検証（B-067） |
| `fugu-trade` | 直接取引 `/trade` | 検証 boot PASS。税の半分国庫は検証（B-067）。本番未載せ |
| `fugu-auction` | チャット入札 | 検証 CLOSED（B-056）。税の半分国庫は検証（B-067）。本番未載せ |
| `fugu-bags` | rarity バックパック | 本番＋検証 |
| `fugu-player-ux` | RTP / 鏡 / ペット装備 / デスキープ | 装備画面は検証 CLOSED（B-069）。本番未載せ |
| `fugu-potions` | 極端ポーション 13 種、`/shop` と醸造 | 検証 CLOSED（B-063 / B-064 / B-066）。本番未載せ |
| `fugu-crafting` | クラフト付加と作業台レベル | 検証 CLOSED（B-068）。本番未載せ |
| `fugu-soundboard` | 角笛サウンドボード | 検証 CLOSED（B-071）。本番未載せ。実クライアント確認が残る |
| `fugu-gacha` | ガチャ／カジノ／スロット | `-StageNext` |
| `fugu-enchant-bridge` | 非対応 item にも vanilla enchant | `-StageNext` |
| `fugu-mob-bridge` | イカれモブ・頭上 HP | I-063 周辺 |
| `fugu-rpg` | 生涯XP + ATK + 職スキル + ハント | ルーンは攻撃のみ |
| `fugu-media-gateway` | S9 外部 MediaGateway | 別プロセス |
| `fugu-media-bridge` | S9 Paper Bridge（メタのみ） | `-StageS9` |
| `fugu-proposal-bridge` + worker | S10 proposal-only | dual stub |
| `fugu-companion-fabric` | Fabric Companion | 配布は packwiz / installer。必須は default false |
| `fugu-controller` | desired-state snapshot | 薄いファイル制御 |
| `fugu-preflight` | SHA / manifest 検証 | stage から呼び出し |

## 証拠の置き場

`distribution/spikes/evidence/`

- `s0-s3-cleanup/` — CLEANUP 完了証拠（B1〜B6 / 書類索引）
- `s3-economy/` — claim / economy LIVE
- `s0-preflight/` — local SHA preflight
- `s0-s3-polish/` — config・ログスナップショット
- `s5-jobs-axminions/` — S5 証拠（S5-0〜）
- `s6-market/` — S6 証拠（S6-0〜 close）
- `s4-discord/` — S4 LIVE PASS（identity / TAB / catch-up）
- `roadmap-vertical-slices-2026-08-09.json` — S4 polish / S7 / UX / S8（unit）
- `s7-s8-live-smoke-2026-08-09.json` — S7/S8 LIVE スモーク PASS（縦スライス）
- `s7-s8-deepen-2026-08-09.json` — S7/S8 深化（unit + boot）
- `s9-media/` — S9 MediaGateway 証拠
- `s-auction/` — I-050 AuctionHousePlugin spike（B-055 Fallback）

---

## 8/10 以降の積み上げ（済・次ではない）

友達テスト継続中の縦仕上げ。**本番ホームは `Desktop\26.2 - コピー`**（プレイヤーDBは同期時に未変更）。

### コマンドハブ（2026-08-21）

| 項目 | 内容 |
|------|------|
| `/menu` | 必須コマンドをチェスト GUI からクリック。郵便は封筒（赤い丸＝未受取・1クリック全部受取） |
| 追加 | `/hunt` GUI・自分の店・座標設定・**直接取引**・**オークション**（どちらも検証） |
| 手順 | [ops/COMMAND-HUB-SMOKE.md](ops/COMMAND-HUB-SMOKE.md) |

### オークション製品 spike（I-050 / D-055・2026-09-07）

| 項目 | 内容 |
|------|------|
| 状態 | **CLOSED Fallback**（B-055）。AuctionHousePlugin 1.5.1 不採用。Lost-Auction 未試験（G1 PASS） |
| 理由 | 公開決済 Event なし（G2）、cancel hook なし（G5）、bid は GUI のみ（G7） |
| 次 | 自作は [B-056 CLOSED](batches/B-056-AUCTION.md)。Bridge は作らない |
| 手順 | [ops/S-AUCTION-SPIKE.md](ops/S-AUCTION-SPIKE.md) |
| 証拠 | [s-auction-spike-2026-09-07.json](../distribution/spikes/evidence/s-auction/s-auction-spike-2026-09-07.json) |

### チャット入札 `/auction`（I-050・2026-10-10）

| 項目 | 内容 |
|------|------|
| 状態 | **検証ライブ 2 連続 PASS。本番未載せ**（B-056 CLOSED。表示は [B-057 CLOSED](batches/B-057-AUCTION-COPY.md)） |
| 入口 | `/auction sell <最低額>` または `/menu` → オークション |
| 税 | 落札額の 2% FLOOR → `system:sink`。出品者へはネット。5 コインなら表示 `0.10` / `4.90`（`taxMinor=10` / `netMinor=490`） |
| 手順 | [ops/AUCTION-SMOKE.md](ops/AUCTION-SMOKE.md) |
| 証拠 | B-057: `20261010-190359-auction.json` と `20261010-191113-auction.json` |

### 直接取引 `/trade`（I-050・2026-08-22）

| 項目 | 内容 |
|------|------|
| 状態 | **検証 boot PASS。本番未載せ**（B-050 CLOSED） |
| 入口 | `/trade <player>` または `/menu` → 直接取引 |
| 税 | 出したコインの 2% FLOOR → `system:sink`。アイテムのみは 0 |
| 手順 | [ops/TRADE-SMOKE.md](ops/TRADE-SMOKE.md) |

### 協力ハント（I-065）

| 項目 | 内容 |
|------|------|
| 状態 | **本番＋検証**（A-15 CLOSED 2026-08-21）。見た目は [HUNT-NIKILLUM-LOOK CLOSED](batches/HUNT-NIKILLUM-LOOK.md) |
| 暫定 | `min-players=1`（仕様は 3 人以上） |
| アリーナ | 本番 `world 18000, 180, 18000`（床直径 ~48、**プラグイン高さ 24**）。円形ディープスレートは消さない。待機中もバリア囲い。自然湧きなし。場外は円柱に戻す |
| キット | **2026-08-22** 本番 jar も nikillum 4技。検証は BetterModel。チョガスは [HUNT-CHOGATH](batches/HUNT-CHOGATH.md)。四肢離れは [HUNT-MODEL-LIMBS CLOSED](batches/HUNT-MODEL-LIMBS.md)。ニッキルムは `/hunt start nikillum`。場外は [HUNT-ARENA-GUARD CLOSED](batches/HUNT-ARENA-GUARD.md)。円形は [HUNT-ARENA-STAGE CLOSED](batches/HUNT-ARENA-STAGE.md)。待機バリアは [HUNT-ARENA-HOLD CLOSED](batches/HUNT-ARENA-HOLD.md)。本番見た目は巨大ゾンビ。詳細 [ops/HUNT-SMOKE.md](ops/HUNT-SMOKE.md) |

人数を 3 に戻すのは別バッチ。

### スロット（I-051 深化）

確率の数値正本は [SLOT-ODDS.md](SLOT-ODDS.md)。筐体に座って遊ぶ。`/slot odds` / `/menu`。

### 職業スキル（D-052）

| 項目 | 内容 |
|------|------|
| 常時化 | encounter ゲート撤廃 — `/jobskill` `/js1` `/js2` いつでも可 |
| キット | **D-072** 日常作業。**D-074** ハントは予告正解（囮／解毒／応急の実軽減）。薙ぎ・投網 25秒。日常CDとハントCDは別 |
| 2スロット | `/jobskill bind <1\|2> <職>` — `plugins/FuguRpg/job-skill-binds.yml` |
| キー | Companion: 既定 R=slot1 / G=slot2（Controls で変更可）→ `/js1` `/js2` |
| レガシー | `/hunt encounter` は残置（発動条件ではない） |
| 手順 | [ops/JOB-SKILLS-SMOKE.md](ops/JOB-SKILLS-SMOKE.md) |

### ガチャ宝箱チケット（D-030）

| 項目 | 内容 |
|------|------|
| 開閉連打 | **プレイヤー×チェスト座標で1回のみ**（`chest-claims.yml`） |
| 置いた箱 | `BlockPlaceEvent` で PDC `player_placed` — **抽選しない** |
| 確率 | **100% ではない** — D-030 本番（通常 / END）: Dirt 15.0/25.0、Poteto 7.0/10.0、Common 3.0/5.0、Uncommon 1.2/2.0、Rare 0.30/0.60、Epic 0.09/0.18、Ultimate 0.03/0.06、Legendary 0.008/0.01、God 0.0025/0.0030、かんたもりもり 0.0009/0.0010 |
| UX | 抽選時 `[gacha] 宝箱抽選 …`（外れでも表示）／当たり時のみ `宝箱チケット` |
| ピストン | バニラでチェストは押せない → 天然化チート経路なし |
| 手順 | [ops/GACHA-TICKET-SMOKE.md](ops/GACHA-TICKET-SMOKE.md) |
| LIVE | END 宝箱で抽選メッセージ確認 **PASS（2026-08-11）** |

### ガチャ durable session（D-027 損失対策・2026-08-11）

| 項目 | 内容 |
|------|------|
| 永続 | 未受取結果を `plugins/FuguGacha/sessions.yml` に保存（再起動後も `/gacha resume`） |
| 順序 | 抽選 → durable put → pity → GUI（課金後の消失を防ぐ） |
| Join | 未完了 session / pending を案内 |
| 手順 | [ops/GACHA-TICKET-SMOKE.md](ops/GACHA-TICKET-SMOKE.md) |

### ガチャ追加: ネザー/釣りチケット（D-030）

| 項目 | 内容 |
|------|------|
| ネザー | チェスト確率を END と同じ扱い |
| 釣り | `CAUGHT_FISH` で **1/50**。宝釣りで上昇し **Lv2048でダート15%**。当たり時は D-030 重みでレア1枚 |
| 手順 | [ops/GACHA-TICKET-SMOKE.md](ops/GACHA-TICKET-SMOKE.md) の釣り行を参照 |

### EnchantBridge 拡張（2026-08-11）

| 項目 | 内容 |
|------|------|
| ブロック装備 | 防具4スロットにブロック装着可（クリック／シフトクリック） |
| 防護 | flat HP。防具は Bridge、メイン×オフは真Lvで乗算 |
| オフハンド | 攻撃・ツール・防護・移動すべて効く。同種はメイン×オフで乗算 |
| 実効lore | ホバーでカット量・追加ダメ等（複数は系統グルーピング） |
| 束縛 | 捨てる・しまう・F持ち替え・設置／消費不可。メイン／オフ／装備。死亡時 keep |
| 手順 | [ops/ENCHANT-BRIDGE-SMOKE.md](ops/ENCHANT-BRIDGE-SMOKE.md) |

### イカれモブ（2026-08-11）

| 項目 | 内容 |
|------|------|
| plugin | `FuguMobBridge` — 自然湧きの一部に高エンチャント装備 |
| 識別 | Glow + `イカれ <種族> ❤ HP` + マゼンタ革防具 |
| 頭上HP | 全敵。残量で緑→黄→橙→赤 |
| ドロップ | 既定オフ |
| 手順 | [ops/MOB-BRIDGE-SMOKE.md](ops/MOB-BRIDGE-SMOKE.md) |

### 日数モブ強化（I-063 / D-071・2026-08-13）

| 項目 | 内容 |
|------|------|
| カウンター | Core DB `server_day_state`（稼働時間のみ・`/time set`無効） |
| 曲線 | **+8%/稼働日・上限なし** |
| PAPI | `%fugu_server_day%` `%fugu_difficulty_pct%` `%fugu_difficulty_mult%` `%fugu_mob_level%` |
| API | `ServerDayQuery`（Bukkit service → MobBridge） |
| コマンド | `/difficulty`（OP: `setday`） |
| LM | LevelledMobs 4.5.3.2 + `rules-fugu-day.yml`（係数 0.08） |
| イカれ | 装備エンチャ同率スケール + 密集地パック（2人+/10分/4–7体） |
| 敵HP | 頭上 `❤ 現在/最大`（FuguMobBridge。LM nametag は無効化） |
| 自分ATK/DEF/REG | Companion 所持金の下。未導入はアクションバー。`/hud stats toggle` |
| 与ダメ | 敵の頭上に数値（攻撃者のみ）。Companion は視点中央にも一瞬表示 |
| 装備エンチャ確認 | インベントリ左側に**合計一覧**（防護の合計Lvとカット、宝釣りの個数とガチャ% など） |
| 配備 | **本番 `26.2 - コピー` + 検証 `26.2`**（2026-08-13。DB・playerdata 未変更） |
| 手順 | [ops/SERVER-DAY-SMOKE.md](ops/SERVER-DAY-SMOKE.md) |

### 最強バックパック（I-071 / D-036・2026-08-13）

| 項目 | 内容 |
|------|------|
| plugin | `FuguBags.jar` — 自作（ProbablyBackpacks 不採用） |
| レア | Common 9/512 → Legendary 54/131,072 |
| 店売（仮） | 25,000 / 80,000 / 250,000 / 800,000 / 2,500,000 ふぐコイン。買取は 80%・空のみ |
| 正本 | `plugins/FuguBags/bags.yml`（殻アイテムは instance UUID のみ） |
| 入れ子 | 袋・シュルカー・バンドル不可 |
| 取引 | 中身ありはチェスト/ホッパー/`/shop`買取不可。空は可。**店売りは仮価格** |
| 死亡keep | 原子単位 + escrow 中ロック。料金は殻+中身の 80%。GUI に中身プレビュー |
| 自動収納 | 袋に既にある種類だけ、拾い上げで自動入庫 |
| 配備 | **本番 `26.2 - コピー` + 検証 `26.2`**（2026-08-21。検証 bags.yml は未コピー） |
| 手順 | [ops/BAG-SMOKE.md](ops/BAG-SMOKE.md) |

### その他（同週の積み上げ・本番へ jar 同期済み）

- 相場 bootstrap（〜2026-08-12 02:00 JST）: 15分間隔 / OP承認オフ / ±3% オフ → 以降自動で通常に戻る。価格更新はログに「何を何円」形式
- **サーバー GUI ショップ（2026-08-13）**: `/shop` — 購入 SINK / 買取 SOURCE、Oracle 120%/80%、エンチャ買取のみ、バッグ仮売
- **最強バックパック（2026-08-13 / 本番 2026-08-21）**: 自作 `FuguBags` — 本番＋検証。`/shop` 仮価格。手順 [ops/BAG-SMOKE.md](ops/BAG-SMOKE.md)
- 村人 0.5s 連打ガード / `/fugu balance` 一般可
- Jobs: ポイント停止 / 釣り非魚XP / ハンターネザー / locale 修復
- ガチャ level 帯 J-curve（〜2048）+ `FuguEnchantBridge`
- 本番へ反映した jar: Core / Gacha / Rpg / EnchantBridge / MobBridge / ProposalBridge / VillagerBridge + Companion + **LevelledMobs 4.5.3.2-b159** + **FuguBags**
- 本番へ反映した設定のみ: Jobs 数ファイル / ProposalBridge・Gacha / Core `server-day-enabled` / MobBridge `health-nametag`+`pack-spawn` / LevelledMobs `rules.yml` / Rpg `hunt` 節（**DB・playerdata 非対象。検証 bags.yml 非対象**）

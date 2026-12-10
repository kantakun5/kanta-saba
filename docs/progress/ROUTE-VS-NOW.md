# 元の実装ルートと、いまの位置

更新: 2026-12-10  
進捗の日次正本: [STATUS.md](../STATUS.md)  
設計の推奨順: [plans/INDEX.md](../../plans/INDEX.md) 「推奨する実装順」  
S5〜S10 ゲート: [S5-S10-IMPLEMENTATION.md](S5-S10-IMPLEMENTATION.md)

このファイルは **実装％を書かない設計台帳** と **日次 STATUS** のあいだに置く地図。  
「S が全部 LIVE なのに、設計の本基盤が残っている」混同を防ぐ。

## 一文

S0〜S10 の **縦スライス**は閉じた。元ルートの工程 3〜8（完全 control plane / dual approval / 完全 FSM）は **薄い仕上げのまま後回し**。8/10 以降は体験側を先に積んでいる。I-050 の `/trade` とチャット入札は検証 CLOSED（本番未載せ）。AH 製品は [B-055 CLOSED Fallback](../batches/B-055-AUCTION-SPIKE.md)。本線の次は STATUS の「いまここ」。

## LIVE PASS の意味

| 言葉 | 意味 | 意味しないこと |
|------|------|----------------|
| **縦スライス LIVE / CLOSED PASS** | 友達スモークが通った入口がある | 設計ゲート全文、D-022、本番有効化の全部 |
| **S0〜S3 サーバー側仕上げ** | Fabric 必須なし・dual なし・FSM なしの薄い Core | D-022 フルマイルストーン |
| **D-022** | Companion 必須、人 2 名承認、完全 maintenance FSM、HUD 契約 | S4〜S10 を閉じる前提ではない（別軸） |

## 元ルート 16 工程

`plans/INDEX.md` の詳細工程。到達は STATUS の証拠に従う。

| # | 工程 | 到達 | 実際 |
|---|------|------|------|
| 1 | S0 Paper / Java 25 / packwiz 固定 | 縦スライス | Paper **26.2-87** ピン済み |
| 2 | S0 platform manifest + 外部 preflight | 薄い | SHA preflight あり。フル BOM 契約は薄い |
| 3 | S1 外部 controller の独立 durable store | 薄い | `desired-state.json` のファイル制御 |
| 4 | S1 D-019 人 2 名・承認 consume | 後回し | ACTIVE はファイル snapshot。dual は stub |
| 5 | S1 D-018 通貨契約 + golden vector | 薄い | `long` / scale=2 は動く。共有 fuzz は未完 |
| 6 | S1 D-017 single-writer SQLite | 薄い | Core writer はある。故障注入ゲートは未完 |
| 7 | S1 D-016 maintenance FSM 全文 | 後回し | MAINTENANCE→ACTIVE の薄い切替のみ |
| 8 | S1 D-015 release SM + 一式 backup | 後回し | stage スクリプト。cold backup epoch 未運用 |
| 9 | S2 Companion 必須 handshake + HUD | 縦スライス完了（`B-200`） | **`B-200` CLOSED PASS（2026-12-07・`main` 統合 `030feea2`）**: 参加に Companion 必須（`companion-required: true` 既定・Paper/Fabric 26.2 configuration-phase hello ＆ nonce 検証実装・実機 2 回連続検証完了） |
| 10 | S3 VaultBridge + 通貨 + mailbox | 縦スライス | claim / nosave LIVE。Vault sync 拒否は設計どおり |
| 11 | QuickShop Bridge（不適なら自作店） | 縦スライス | QuickShop 不採用。看板店 + `/shop` GUI |
| 12 | S4 Discord 必須リンク + 双方向 chat | 縦スライス | LIVE。友達テスト中は link 一時 off |
| 13 | S5 JobsBridge + AxMinions（seller なし） | 縦スライス | CLOSED PASS。seller 未使用 |
| 14 | ガチャ / カジノを Core 支払いに接続 | 縦スライス | pull / BJ / coinflip / スロットまで拡大 |
| 15 | RPG・日数難度・ミニオン・バッグ | 途中 | 攻撃ルーンのみ。バッグは本番可。ハントは本番可（`min-players=1`） |
| 16 | 最後に Kimi proposal-only | 薄い・順番逆転 | S10 縦スライス済。バッグより先に閉じた。**2026-10-10 Jev に変更**（経済 worker のみ） |

## 原案 I-* の到達

正本は [plans/INDEX.md](../../plans/INDEX.md) のトレーサビリティ。ここは実装の有無だけ。

| ID | 内容 | 到達 |
|----|------|------|
| I-001 | Discord 必須リンク | 実装。友達テスト中は一時 off |
| I-002 | 会話 catch-up | **検証済み・本番未配備**（2026-10-12、[B-077](../batches/B-077-CHAT-SUMMARY.md)）。Kimi の不在まとめ。材料は直近 24 時間の公開ログ全体。本番は `plugins/FuguDiscordHub/kimi-api-key.txt` |
| I-003 | Discord 状態を TAB | 実装（linked MC・VC 中のみ） |
| I-004 | 絵文字双方向 | **実装・実機検証済み・本番未配備**（初期 [B-076](../batches/B-076-DISCORD-EMOJI.md) から B-168 で Discord 絵文字チャット＆専用ピッカー実装、`discord-emoji` 実機検証済み） |
| I-005 | 画像添付 | **検証済み・本番未配備**（2026-10-12、[B-074](../batches/B-074-DISCORD-IMAGE.md)）。ファイル選択とクリック表示。ゲートウェイは `127.0.0.1:8787`（`start-gateway.bat`）。公開するまで離れた人は使えない。Companion `0.1.1-S9` のピン更新と目視が残る |
| I-006 | Soundboard 角笛 | **実装・検証済み・本番未配備**（[B-071](../batches/B-071-HORN-SOUNDBOARD.md) のバニラ 24 音から B-101 でカスタム音追加＆専用パック配信対応済み。下調べは [B-070](../batches/B-070-SOUNDBOARD-SPIKE.md)。実クライアント目視確認は B-092 で実施） |
| I-007 | チャット通知音 | `/chatsound` |
| I-008 | 連携チャット表示 | `MC:username:本文` |
| I-010 | 任意 item エンチャント | EnchantBridge（効果実装が肥大） |
| I-011 | 3リールガチャ | 実装 + 宝箱/釣り/ネザー/耐久 session |
| I-020 | 座標 share | `/coords` |
| I-021 | error / TPS HUD | 部分（OP 向け） |
| I-022 | 所持金 HUD | **所持金トップは検証済み・本番未配備**（2026-10-12、[B-075](../batches/B-075-MONEY-TOP.md)）。`/baltop`。HUD は Companion、未導入はアクションバー |
| I-023 | 死亡キープ | `/deathkeep` |
| I-030 | ログイン報酬 | `/loginreward` |
| I-031 | デイリー | `/daily` |
| I-032 | 連続接続ボーナス | `/onlinebonus` |
| I-040 | 村人通貨化 | Oracle + ぶつぶつ |
| I-041 | AI 動的価格 | S10 proposal。**2026-10-10 Jev に変更**（`jev-1.13.0`）。Discord 要約は対象外。品目別の売買量を集計 v3 で渡す（B-059）。保有量を集計 v4 で渡す（B-060、新プラグイン `FuguHoldings`） |
| I-042 | Jobs 税 / 取引税 / basket | **実装・実機検証済み・本番未配備**（初期 [B-067](../batches/B-067-TAX.md) から [B-180](../batches/B-180-TAX-TREASURY-AND-SIGNSHOP-UX.md) で Jobs 日次限界税 0/5/10% を **15,000 / 50,000**（東京 02:00 リセット）へ改定し **`/trade` は 0% 非課税化**、看板店・`/auction` は 2%、国庫 `/treasury` 還元へ刷新。さらに [B-188](../batches/B-188-SIGNSHOP-AND-TREASURY-COMPANION-UI.md) で専用 Companion UI 実装済み。物価かごは [B-073](../batches/B-073-PRICE-BASKET.md) 検証済み） |
| I-050 | 直接取引 + AH | `/trade` とチャット入札は検証 CLOSED（本番未載せ）。手順 [AUCTION-SMOKE](../ops/AUCTION-SMOKE.md)。AH 製品 spike は [B-055 CLOSED Fallback](../batches/B-055-AUCTION-SPIKE.md) |
| I-051 | カジノ | BJ / coinflip / スロットに加え、`fugu-lounge` で 3D ワールド直接操作ルーレット（[B-210](../batches/B-210-LOUNGE-WORLD-ROULETTE.md)）・ブラックジャック（B-216）・コイントス対戦（[B-217](../batches/B-217-LOUNGE-COINTOSS-DUEL.md)）・チンチロリン対戦（B-218）等を実装済み |
| I-052 | 株 | **実装・実機検証済み・本番未配備**（[B-079](../batches/B-079-MARKET-SPIKE.md) / [B-080](../batches/B-080-MARKET.md) の為替＋架空株に加え、`fugu-market` と専用 Companion UI（`market-ui`）を実装済み） |
| I-060 | 極端ポーション | **23 種霊薬＋専用 3D「禁断の錬金炉」実装・実機検証済み・本番未配備**（初期 13 種 [B-063](../batches/B-063-EXTREME-POTIONS.md) / [B-064](../batches/B-064-FOV-POTIONS.md) / [B-066](../batches/B-066-POTION-SHOP-BREW.md) から、[B-187](../batches/B-187-ALCHEMY-CAULDRON-AND-ROMANCE-POTIONS.md)・[B-199](../batches/B-199-DEDICATED-3D-ALCHEMY-FURNACE.md) で **23 種＋専用 3D 錬金炉（`/alchemy`）＆Companion UI** へ刷新済み） |
| I-061 | craft affix | **12 種・Lv5・リロール GUI・作業台サイドパネル実装済み・本番未配備**（初期 6 種 [B-068](../batches/B-068-CRAFT-AFFIX.md) から [B-160](../batches/B-160-CRAFT-AFFIX-V2-REROLL-GUI.md)・[B-192](../batches/B-192-WORKBENCH-CRAFT-LEVEL-DISPLAY.md)・[B-196](../batches/B-196-WORKBENCH-COMPANION-PANEL.md) で 12 種・Lv5・Companion パネルへ拡張済み。砥石・ネザライト化も B-086 PASS 済み） |
| I-062 | 生涯 XP ルーン | 攻撃のみ。他スポークは D-066 で停止 |
| I-063 | 日数 mob | +8%/日。jar は本番にあるが、`rules.yml` が文字化けで読めず **本番では効いていなかった**（2026-10-10 判明）。検証は B-062 で復旧。本番は日数確認のうえ載せる。**追いつき補正は検証済み・本番未配備**（2026-10-12、[B-072](../batches/B-072-CATCH-UP.md)）。`/xp add` は補正に乗らない（オーブだけ。設計どおり） |
| I-064 | 作業台レベル | **Lv5 ＆作業台 Companion サイドパネル実装済み・本番未配備**（[B-068](../batches/B-068-CRAFT-AFFIX.md) から [B-192](../batches/B-192-WORKBENCH-CRAFT-LEVEL-DISPLAY.md)・[B-196](../batches/B-196-WORKBENCH-COMPANION-PANEL.md) で Lv5 までと常駐サイドパネル表示へ拡張済み） |
| I-065 | 協力ハント | 本番可（`min-players=1`）。検証では [HUNT-CHOGATH](../batches/HUNT-CHOGATH.md) / [HUNT-MODEL-LIMBS](../batches/HUNT-MODEL-LIMBS.md) に加え、[B-190](../batches/B-190-BOSS-3D-MODELS-MOTIONS-AND-HUNT-OVERHAUL.md)・[B-197](../batches/B-197-BOSS-AAA-MOTIONS-VFX-AND-RED-AOE.md)・[B-209](../batches/B-209-ASHVALD-BOSS.md) で **全 5 ボス（ニッキルム / チョガス / イグニス・レックス / グラキエス・メック / 144fps 非ボクセルボス 灰燼の覇王・アシュヴァルド）** へ拡張済み。本番見た目は依然巨大ゾンビ |
| I-070 | ミニオン | **自動売却は検証済み・本番未配備**（2026-10-12、[B-078](../batches/B-078-MINION-AUTOSELL.md)）。seller の give は拒否のまま。リンクチェストは自分で入れた売れる物も売る（オンのとき警告）。置いたミニオンと実入金はライブ未確認 |
| I-071 | rarity バッグ | 自作 FuguBags。**本番＋検証** |
| I-080 | 特権 trust / dual approval | D-022。後回し |
| I-090 | ペット装備 | **7 種契約ペット＋34 種撫で＆胸抱き実装・実機検証済み・本番未配備**（[B-069](../batches/B-069-PET-GEAR.md) から [B-169](../batches/B-169-PET-REBORN-RPG-AND-COMPANION-UI.md)・[B-183](../batches/B-183-PET-BACK-ACCESSORY-AND-AQUARIUM.md)・[B-201](../batches/B-201-PET-BUILD-AWAKENING-AND-PETTING-MOTION.md)・[B-206](../batches/B-206-ANIMAL-AND-MOUNT-PETTING-EXPANSION.md)・[B-208](../batches/B-208-PET-FRONT-CRADLE-CARRY-MOTION.md) で 7 種契約・装備/RPG/バックパック専用 GUI・馬等を含む 34 種撫で＆胸抱きへ拡張済み） |
| I-091 | 地上 RTP | 実装 |
| I-092 | 魔法の鏡 | 実装 |

`/menu`（コマンドハブ）はどの I-* にも無い UX 層。8/21 再編。

## 設計 JAR と実モジュール

存在: `FuguCore` / VaultBridge / CompanionBridge / DiscordHub / JobsBridge。Controller・Preflight・Identity・Audit・MediaGateway・ProposalWorker は別プロセス方針どおり。

名前が消えた / 分割された:

- **`FuguEconomyGovernor.jar` は無い。** Oracle は Core、村人は `fugu-villager-bridge`、AI は `fugu-proposal-bridge` + worker
- `FuguQuickShopBridge` は作らない（S6-1 Fallback）
- `fugu-minion-bridge` は**実装済み**（[B-078](../batches/B-078-MINION-AUTOSELL.md) の自動売却ブリッジ等。AxMinions の seller give は拒否維持）
- `fugu-server-shop` は**廃止済み**（[B-142](../batches/B-142-SHOP-TO-VILLAGER-UNIFICATION.md) で `fugu-villager-bridge` へ統合）

8/10 以降に厚くなった（現行 **44 モジュール**体制での主な深化・新設）: `fugu-gacha`（チケ・スロット）、`fugu-rpg`（職スキル・ハント 5 ボス）、`fugu-combat`、`fugu-raid`、`fugu-enchant-bridge`、`fugu-mob-bridge`、`fugu-villager-bridge`（旧 `fugu-server-shop` 統合）、`fugu-sign-shop`、`fugu-market`、`fugu-potions`（23 種＆3D 錬金炉）、`fugu-soundboard`、`fugu-jukebox-core` / `fugu-jukebox`、`fugu-lounge`、`fugu-fishing`、`fugu-minion-bridge`、`fugu-bags`、`fugu-command-hub`、`fugu-player-ux`、`fugu-trade`。

モジュール一覧の正は `settings.gradle.kts`。役割の短い表は STATUS。

## 二つのホーム

| | 検証 3 スロット（`slot-1` `Desktop\26.2` / `slot-2`・`slot-3` `%LOCALAPPDATA%\fugu-verify\slot-*`） | 本番 `Desktop\26.2 - コピー` |
|--|---------------------|------------------------------|
| 役割 | 検証用（`live-test.ps1` / `real-client-test.ps1` は既定 `-Target auto` で `slot-2 → slot-3 → slot-1` 割当、`stage-prod-26.2.ps1` 無指定既定は `slot-1`） | 友達が来る側 |
| バッグ | 載せている | 載せている（A-15。検証 bags.yml は未コピー） |
| ハント | `min-players=1`。BetterModel ニッキルム見た目 | `min-players=1`。アリーナ `world 18000,180,18000`。見た目は巨大ゾンビのまま |
| 日数モブ / Enchant / 職スキル | あり | jar 同期済み（DB・playerdata 非対象） |
| Companion 必須 | **`B-200` 実装＆実機検証済み**（既定 `companion-required: true`） | **未変更**（`B-092` 本番配備時に最新 Companion 配布とセットで `true` 切替） |

stage 既定 Target は検証。本番へは Target 指定または手動 jar 同期。**プレイヤー DB は触らない。**

## 残件の三層（次の実装はここから選ぶ）

着手対象は STATUS が正。ここは分類だけ。

1. **飛ばした S1（D-022）** — dual approval、完全 FSM、verified cold backup。なお `companion-required=true`（サーバー参加に Fugu Companion 必須・バニラ参加不可）は **`B-200`（2026-12-07・`main` 統合 `030feea2`）で configuration-phase hello ゲートを実装＆実機検証完了**（本番反映は `B-092` 待ち）。
2. **工程 15 の残り** — **CLOSED。** [A-15-BAGS-HUNT.md](../batches/A-15-BAGS-HUNT.md)。本番も当面 `min-players=1`。ミニオン seller は後 phase。ルーン他スポークは D-066 のまま再開しない。
3. **原案にあって未着手（2026-12-10 更新）** — 2026-10 時点で未着手だった Soundboard・Jobs 税（15k/50k・`/trade` 0% 非課税・国庫 UI）・株（`fugu-market`）・affix（12 種・リロール）・作業台（Lv5・サイドパネル）・ペット GUI（7 種契約＋34 種撫で＆胸抱き）・絵文字双方向・極端ポーション（23 種＋専用 3D 錬金炉）は**いずれも検証実装済み**（本番反映は [B-092](../batches/B-092-PROD-DEPLOY.md) 待ち）。`/trade` とチャット入札も検証 CLOSED、AH 製品は [B-055 CLOSED Fallback](../batches/B-055-AUCTION-SPIKE.md)。

## 書類の鮮度

| 文書 | 役割 |
|------|------|
| `docs/STATUS.md` | いま終わったか / 次は何か |
| このファイル | 元ルートとの対応。STATUS の「次」が実装済み列挙に戻らないようにする |
| `docs/progress/S5-S10-IMPLEMENTATION.md` | S5〜S10 **ゲート**の採用正本。閉じた後の積み上げは書かない |
| `plans/INDEX.md` | 設計・要件。実装％を書かない |
| リポジトリ根 `README.md` | ビルド・モジュール・ホームパス |

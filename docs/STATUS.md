# Fugu 実装ステータス（正本）

更新: 2026-12-03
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
| **8/10 以降の積み上げ** | `/menu`・職スキル・チケ・Enchant・イカれモブ・`/shop`・バッグ・ハント・スロット | **コードはある。** バッグとハントは本番可（ハントはB-110で参加者ゲート、検証1/本番4）。詳細は下の「積み上げ」節 |

## いまここ（2026-12-03）

S0〜S10 の縦スライスは閉じた。フル D-022 は後回しのまま。8/10 以降は体験を先に積んだ。  
地図: [progress/ROUTE-VS-NOW.md](progress/ROUTE-VS-NOW.md)。  
コンテキスト圧縮後の引き継ぎは、まず [NEXT-CONTEXT.md](NEXT-CONTEXT.md) を読む。

2026-12-03 B-138 **CLOSED（送金 UI `/pay`・全コマンド UI 内完結化・OP 専用メニュー統合 — 全 472 スイート / 2,099 テスト PASS・実機 Client GameTest 9 枚撮影 PASS・Gemini 4 Neon agy パトロール Round 2 GO・検証 `26.2` 全 26 プラグイン反映＆`b135-menu-hub` 2 連続＋`smoke` PASS）**: `fugu-core-api`・`fugu-command-hub`・`fugu-companion-fabric` に `HubPanelView.Row.actionId`（クリック可能行）・`HubPanelView.Input`（インライン入力欄 `EditBox`）・`MAX_ACTIONS=8`（2 段アクションフッター）・`opOnly` フラグ（非 OP への通信ペイロード段階からの完全隔離＋`OP専用` 赤タブ/カード/ヘッダバッジ/バニラチェスト slot 51＆ページング）を拡張し、全 26 プラグイン＋サードパーティ（`BottledExp` / `GSit`）を 6 並列 Hydrogen で全面統合。(1) 新規プレイヤー間送金 `/pay`（`PayService` 排他ロック＆冪等キー＆キャッシュ済みオフライン宛先・バニラ `PayGui`・Companion `fugu_pay` 2 段階確認パネル）、(2) 高頻度未収録 7 項目追加（`fugu_pay`/`shop_search`/`elite`/`slot_play`/`bottle_exp`/`gsit_sit`/`gsit_lay`）、(3) 既存チャット依存・機能欠落項目の全面 UI 完結化（`auction`/`craftlevel`/`deathcoords`/`pet`〔呼出/装備/強化〕/`rtp`/`mirror`/`hud`/`coords_gui`/`difficulty`/`raid_status`/`villager_prices`〔なじみ度＆見積〕/`fugushop_browse`〔検索〕/`fugushop_list`〔出店/編集/削除〕/`media_status`〔アセット表示〕・`AchievementGui` ページング・`LoginRewardGui` slot 26 修正・`DeathKeepGui` 2 段階確認・`SoundboardGui` 角笛未所持モード・`ShopGui` ×64・`TradeGui`/`MarketGui`/`BlackjackGui`/`CoinflipGui`/`GachaMenuGui`/`HuntGui`/`JobSkillGui`/`CombatGui`/`JukeboxFallbackGui`/`BagPickerGui`）、(4) 全 21 項目の `OP専用` インライン管理パネル（全項目 2 段階確認＆スナップショット固定）＋権限・タブ補完漏れ 8 件修正（`/raid start <seed>`, `/fugushop refresh`, `/jb status`, `BagCommand`, `FuguVillagerCommand`, `JukeboxCommand`, `RaidCommand`, `SoundboardCommand`）。Gemini 4 Neon（agy）独立パトロール Round 1 指摘 5 件（P1:2 / P2:3）＋P3 を解消し Round 2 **GO（P0=0 / P1=0 / P2=0）**（[B-138-PATROL.md](audits/B-138-PATROL.md)）。公式 Gradle **472 スイート / 2,099 テスト PASS**（[b138-gradle-test.log](audits/b138-gradle-test.log)）、実機 Client GameTest **9 枚撮影 PASS（28 秒）**（`docs/audits/b138-shots/`、`08-pay-transfer.png`・`09-op-admin-tab.png` 含む、[b138-client-gametest.log](audits/b138-client-gametest.log)）、生産 `FuguCompanion-0.1.7-S9.jar`（`61515926...`）`GAMETEST_LEAK_COUNT=0`、配布 `FuguClientInstaller-1.0.6.zip`（`8bd49d0b...`）＆PS1 **148/148 PASS**。`platform-s0-s3.json` を新 `FuguCore.jar`（`ed532e37...`）・新 canonical `deploymentId`（`19c1e5a24eb5dfcdf859133a0448e41ed69d0a1166086a2db63d740eb0270e92`）へ更新し検証 `26.2` へ全 26 プラグイン JAR ステージング（preflight PASS、`controlEpoch=6`、MediaGateway PID 16656 `127.0.0.1:8787/health` 200）、`b135-menu-hub` **2 回連続 PASS**＋`smoke` PASS（全回 `fuguVia=0`・起動例外 0）。詳細は [B-138](batches/B-138-PAY-UI-COMPLETION-AND-OP-MENU.md) / [検証台帳](audits/B-138-VERIFICATION.md)。実 Paper TCP 接続目視・本番 `26.2 - コピー` 配備は未実施。

2026-12-03 B-137 **CLOSED（`/menu` Companion 2 ペイン UI 完結化・チャット系全 17 項目インライン表示＆操作 — 15 モジュール 257 スイート / 1,160 テスト PASS・実機 Client GameTest 7 枚撮影 PASS・Gemini 4 Neon agy パトロール Round 2 GO・検証 `26.2` 反映＆`b135-menu-hub` 2 連続＋`smoke` PASS）**: `fugu-core-api` に純 Java の `HubPanelProvider` SPI（`dev.fugu.api.hub`）を新設し、チャット出力系 `keepOpen=true` 全 17 項目（`fugu_claim`/`fugu_mailbox`/`fugu_packs`/`fugu_balance`/`bukka`/`baltop`/`tax`/`fugushop_list`/`fugushop_browse`/`villager_prices`/`minionsell`/`progress`/`raid_status`/`slot_odds`/`matome`/`chatsound`/`media_status`）を全 12 サーバープラグイン＋`fugu-companion-fabric` へ 5 並列 Hydrogen で実装。`fugu:hub_c2s`/`fugu:hub_s2c` に `INSPECT`/`PANEL_ACTION`/`PANEL_VIEW`（32KB 超過時の識別子非破壊自動トリミング・`fugu_raid` fail-closed・単調 `requestSeq`・非同期 SQLite/HTTP/LLM 分離・`matome` 選択時 LLM 未発火保証）を拡張し、Companion を左右 2 ペイン常時表示（左一覧＋右ライブ構造化インスペクタ、狭幅 `760×480` @ `guiScale=2` 自動 1 ペイン切替、既存差分メールテクスチャ `mailbox.png`/`mailbox_pending.png` 3 箇所継続）へ刷新。Gemini 4 Neon（agy）独立パトロール Round 1 指摘 5 件（P1:2 / P2:3）を解消し Round 2 **GO（P0=0 / P1=0 / P2=0）**（[B-137-PATROL.md](audits/B-137-PATROL.md)）。公式 Gradle **257 スイート / 1,160 テスト PASS**（[b137-gradle-test.log](audits/b137-gradle-test.log)）、実機 Client GameTest **7 枚撮影 PASS（27 秒）**（`docs/audits/b137-shots/`・[b137-client-gametest.log](audits/b137-client-gametest.log)）、生産 `FuguCompanion-0.1.7-S9.jar`（`f9191061...`）`GAMETEST_LEAK_COUNT=0`、配布 `FuguClientInstaller-1.0.6.zip`（`3e7981a3...`）＆PS1 **148/148 PASS**。`platform-s0-s3.json` を新 `FuguCore.jar`（`4fdb6e08...`）・新 canonical `deploymentId`（`9d3b7684c717a0b71ae9894f290765b482ccadfb304d09d6afc197db8b6d2667`）へ更新し検証 `26.2` へ全 JAR ステージング（preflight PASS、`controlEpoch=5`、MediaGateway PID 16900 再起動・`127.0.0.1:8787/health` 200）、`b135-menu-hub` **2 回連続 PASS**＋`smoke` PASS（全回 `fuguVia=0`・起動エラー 0）。詳細は [B-137](batches/B-137-HUB-INLINE-UI.md) / [検証台帳](audits/B-137-VERIFICATION.md)。実 Paper TCP 接続での全 17 項目往復目視・Cloudflare 公開疎通・本番 `26.2 - コピー` 配備は未実施。

2026-12-03 B-136 **CLOSED（実 Fabric 26.2＋FuguCompanion クライアント自動 UI テスト＆実機スクショ撮影基盤 — `runClientGameTest` PASS・実 UI スクショ 7 枚保存・Gemini 4 Neon agy パトロール Round 2 GO・本番 JAR 非混入 0 件）**: `fugu-companion-fabric` に `fabric-client-gametest-api-v1`（`fugubot1` 名義・`Temp/fugu-build/.../run/clientGameTest` 完全隔離）を導入し、本物の Minecraft 26.2＋Fabric＋`FuguCompanion` 上で `HubMenuScreen` の実 UI スクリーンショット 7 枚（`01-companion-hub-home-unread`〜`07-companion-hub-small-window`、`1280×720`×6＋`640×360`×1）を自動撮影。全 7 枚の欠損マゼンタ `0 px`、UI 枠内での未受取→既読ライブ反転差分 **6,335 px**（赤バッジ `#D93838` `681→0`・ヘッダ未受取枠 `#FF7A45` `472→0`・`mailbox_pending.png` 固有赤ドット `48→0`）、および全角空白 `\u3000`・0 件検索の実描画フレーム非クラッシュを自動検証。Gemini 4 Neon（agy）独立パトロール Round 1〜2 で **GO（P0=0 / P1=0 / P2=0）**（[B-136-PATROL.md](audits/B-136-PATROL.md)）。既存単体テスト 22 スイート / 90 テスト PASS、本番 `FuguCompanion-0.1.7-S9.jar`（`03c2158e...`）への `gametest` 混入 0 件、配布インストーラ `1.0.6`（`9a131064...`）＆`26.2/client-mods/FuguCompanion.jar` 再同期・PS1 148/148 PASS。スクショ 7 枚は `docs/audits/b136-shots/`、詳細は [B-136](batches/B-136-COMPANION-CLIENT-GAMETEST.md) / [検証台帳](audits/B-136-VERIFICATION.md)。実 Paper ライブ TCP 接続操作・本番 `26.2 - コピー` 配備は未実施。

2026-12-03 B-135 **CLOSED（`/menu` 全面刷新：Companion 進捗画面スタイル UI・9 カテゴリ＋ホーム・現行差分メールテクスチャ統合・バニラ 54 枠フォールバック — 単体 179 テスト＆PS1 148/148 PASS・Gemini 4 Neon agy パトロール Round 2 GO・検証 `26.2` 反映＆`b135-menu-hub` 2 連続 PASS・実 Fabric クライアント目視確認未実施）**: 新編成（指揮官: Gemini 4 Neon / 独立パトロール: Gemini 4 Neon agy / 爆速実装係: Gemini 4 Hydrogen agy 並列）で 2 レーン実装。(1) `fugu-command-hub`: 全 52 コマンドを 9 カテゴリ＋ホームへ再編し、`fugu:hub_c2s`/`fugu:hub_s2c` 厳格プロトコル（`HELLO`/`OPEN_MENU`/`STATE_UPDATE`/`EXECUTE(id 限定)`・`fugu_raid` fail-closed・権限/表示再検証・クールダウン）・非同期 `HubDashboardService`（世代管理＆`REFRESH_REQUEST`/郵便受取時の残高キャッシュ連動更新）・バニラ 54 枠フォールバック（`/menu chest`/`/menu <カテゴリID>`・`MailboxIcons` 既存差分 CMD 11001/11002 維持）を実装。(2) `fugu-companion-fabric`: ユーザー指定に従いリソースパックの現行差分メールテクスチャ（`mailbox.png` `7596BFEF...` / `mailbox_pending.png` `CA8D2A89...`）をバイト完全一致で同梱し、進捗画面スタイル `HubMenuScreen`（進捗背景 5 種タイル・ヘッダ/グリッド/詳細の全 3 箇所で差分メールテクスチャ描画・ひらがな/カタカナ正規化＆複数語検索・原子的ピン留め永続化・非競合 `H` キー・ワールド切替時 `HELLO` 再試行＆画面安全クローズ）を実装。Gemini 4 Neon（agy）独立パトロール Round 1 の全 7 指摘（全角空白検索の無限再帰 P0、レイド中 `HELLO` 通知連投 P1、2 回目 `/menu <カテゴリ>` `initialTab` 無視 P1 等）を修正し Round 2 **GO（P0=0 / P1=0 / P2=0）**（[B-135-PATROL.md](audits/B-135-PATROL.md)）。公式 Gradle 一括テスト **46 スイート / 179 テスト PASS（失敗 0）**（[b135-gradle-test.log](audits/b135-gradle-test.log)）、`build-client-installer.ps1` で `FuguClientInstaller-1.0.6.zip`（`45332573...`）・`FuguCompanion-0.1.7-S9.jar`（`933af240...`）同期＆PS1 **148/148 PASS**。検証 `26.2` へ `FuguCommandHub.jar`（`3d3fa714...`）＋`FuguCompanion.jar` ステージング（preflight PASS、`deploymentId=98f443e4...`、`controlEpoch=4`）し、専用ライブ `b135-menu-hub`（6/6）**2 回連続 PASS**＋`smoke`（7/7）回帰 PASS（全回 `fuguOrViaErrorCount=0`、`server.properties`/`ops.json` 完全復元）。スクショ 5 枚は `docs/audits/b135-shots/`、詳細は [B-135](batches/B-135-MENU-HUB-OVERHAUL.md) / [検証台帳](audits/B-135-VERIFICATION.md)。実 Fabric 26.2 クライアント目視確認は未実施。本番 `26.2 - コピー` 未変更。

2026-12-01 B-134 **CLOSED（Phase 1B: 配布 1.0.6・サイト改訂・Discord 連携安全化・3 系統パック統合・HUD 衝突解消・郵便 UI 改修 — 単体 733 テスト＆PS1 148/148 PASS・Kimi パトロール GO・検証 `26.2` 反映＆`b134-phase1b` 2 連続 PASS・実 Fabric クライアント目視確認未実施）**: 対象 12 モジュール＋`distribution/` を 4 レーンで実装。(1) 配布 `FuguClientInstaller-1.0.6.zip`（`3b20e096...`）・`FuguCompanion-0.1.7-S9.jar`（`f8de2dc8...`）・`latest.json`・`installer-manifest.json`・`packwiz` を実 SHA-256 同期、`Install-FuguClient.ps1` セマンティック版ダウングレード防止＆複数新 JAR 最高 1 本保持＆純 ASCII、`knt5.com/fugu/index.html` 誤記修正（22:00 自動ハント削除・RTP 2,500・B-133 数値整合）・参加前チェック 3 つ・バニラ vs Companion 対比、(2) `fugu-identity-registry`＋`fugu-discord-hub` `unbind`/`rebind`/`tombstone`＋厳格 UUID/Snowflake/personId 検証＋`/fugudiscord identity`＋`link-grace-seconds: 300`＆日本語連携/競合メッセージ＋`/chatsound` YAML 永続化＆MC 通常チャット着信音既定 OFF、(3) `fugu-core-api`/`fugu-core-plugin`/`fugu-gacha`/`fugu-soundboard`/`fugu-rpg` `/fugu mailbox`・`/fugu claim` 日本語 UI（OP 専用 `raw`/`nosave` ゲート＋Phase A ログ互換維持）・100 tick バニラ vs Companion 案内・共有 `ResourcePackCoordinator`（`/fugu packs`・外部 LAN/loopback/IPv6 `::/96` 遮断・重複再送抑止・`required` 動的変更再送）、(4) `fugu-companion-fabric`（`0.1.7-S9`）/`fugu-companion-client` `HudLayoutCalculator` 非重なり描画（240×120〜1920×1080）・`Fugu Companion` キーカテゴリ＆Jukebox `K`/`M`/`[`/`]`/`-`/`=`＋FOV `F8`/`F9`・`reduceMotion` 3D 停止・`autoDiscord` 既定 OFF＋UI トグル原子永続化・自然順版比較 `S9 < S10`、`fugu-jukebox` 権限拒否直接通知＆2 秒 throttle・非 MOD ゲスト聴取専用 GUI・TAB `♪` HELLO 限定、`fugu-media-bridge`/`fugu-media-gateway` ブラウザ単回 JTI 閲覧 `/v1/view/<id>?t=<token>`＋4 安全ヘッダー＋`/v1/assets/<id>/bytes` Bearer 限定＋`PublicGatewayUrlValidator` 厳格検証。Kimi K3.1 Pro 単独パトロール Round 1〜3 で **GO（P0=0 / P1=0 / P2=0）**（[B-134-PATROL.md](audits/B-134-PATROL.md)）、12 モジュール公式 Gradle 一括テスト **205 スイート / 733 テスト PASS（失敗 0・エラー 0）**（[b134-gradle-test.log](audits/b134-gradle-test.log)）、PS1 検証 **148 PASS / 0 FAIL**。`platform-s0-s3.json` を新 `FuguCore.jar`（`52a1d778...`）・新 canonical `deploymentId`（`98f443e4d105c03132c1f4136b7382b76ec60a0f156b87cb5c6acf7fd93765c7`）へ更新し、検証 `26.2` へ全 JAR＋新 `FuguMediaGateway.jar` ステージング（preflight PASS、`controlEpoch=4`、MediaGateway PID 2884 再起動・`127.0.0.1:8787`/`https://media.knt5.com/health` HTTP 200・`/v1/view/` 無トークン 401）。ライブ検証で `b134-phase1b`（6/6）**2 回連続 PASS**＋`media-gateway-config`（2/2）・`smoke`（7/7）回帰 PASS（全回 `fuguOrViaErrorCount=0`、`server.properties`/`ops.json` 完全復元）。スクショ 6 枚は `docs/audits/b134-shots/`、詳細は [B-134](batches/B-134-PHASE1B-DIST-UX-DISCORD-HUD.md) / [検証台帳](audits/B-134-VERIFICATION.md)。実 Fabric 26.2 クライアント目視・聴取確認は未実施。本番 `26.2 - コピー` 未変更。

2026-12-01 B-133 **CLOSED（Phase 1A: 経済・戦闘の崩壊止め＆衝突解消＋DeathKeep/ペット強化 — 単体 630 テスト PASS・Kimi パトロール GO・検証 `26.2` 反映＆`b133-phase1a` 2 連続 PASS・実クライアント目視確認未実施）**: 対象 10 モジュールを 4 レーンで実装。(1) ガチャ景品へ `fugu:gacha_prize=1` 付与＋クラフト/金床/砥石/鍛冶台/かまど/クラフター/設置復元伝播＆サーバーショップ・ミニオン・村人買取全面遮断＋ガチャ/実績報酬の Survival/Adventure 限定化、(2) `fugu-enchant-bridge` Protection 系 Lv2048 割合軽減（Lv2048 で無敵）・Thorns Lv2048 未満非致死＆Lv2048 確殺＆`HIGH` 優先度・束縛の呪い `soft/4`・消費エンチャント牛乳解除・消滅の呪い `HIGH` 優先度、(3) `fugu-combat` 死にステ 6 種除外＆`HIGH`＆Raid/Hunt 中 ActionBar 抑制、`fugu-rpg` `HuntBossKit` 修正・`HuntGui` 動的説明・誤字修正・アリーナ乱入遮断、`fugu-mob-bridge` `HealthNametag` 外部ボス名保護＆`CrazyPackSpawner` 除外、(4) `fugu-player-ux` DeathKeep エンチャント/付加価値査定＆永続強化（`/deathkeep upgrade`・割引/期限/高額無料枠・0 コイン安全回収・バッグ内 Oracle 0 拒否）＋ペット永続 6 種強化（`/pet upgrade`・攻撃/体力/防御/速度/回復/自動拾得＆ON/OFF・`trackedPets` 最適化・fail-closed PDC 保護）＋永続アップグレード取引台帳（自己修復・リファンドスイープ）。Kimi K3.1 Pro 単独パトロール Round 1〜3 で **GO（P0=0 / P1=0 / P2=0）**（[B-133-PATROL.md](audits/B-133-PATROL.md)）、対象 10 モジュール公式 Gradle 一括再テスト **159 スイート / 630 テスト PASS（失敗 0・エラー 0）**（[b133-gradle-test.log](audits/b133-gradle-test.log)）。`platform-s0-s3.json` を新 `FuguCore.jar`（`63d4ddd5...`）・新 canonical `deploymentId`（`dbe9fa15e81243ef5852b8616dfd1daf523d50686c22781f6e21fe97ce33d042`）へ更新し、検証 `26.2` へ全 29 JAR ステージング（preflight PASS、`controlEpoch=3`、MediaGateway PID 22252 再起動・`127.0.0.1:8787`/`https://media.knt5.com/health` とも HTTP 200）。ライブ検証で `b133-phase1a`（6/6）**2 回連続 PASS**＋`pet-gear`（9/9）・`server-shop-search`（7/7）回帰 PASS（全回 `fuguOrViaErrorCount=0`、`server.properties`/`ops.json` 完全復元）。スクショ 6 枚は `docs/audits/b133-shots/`、詳細は [B-133](batches/B-133-PHASE1A-ECONOMY-COMBAT-SAFETY.md) / [検証台帳](audits/B-133-VERIFICATION.md)。人間の実クライアント目視確認は未実施。本番 `26.2 - コピー` 未変更。

2026-12-01 B-132 **CLOSED（全 156 件修正・単体 1,747 テスト PASS・Kimi パトロール全件 GO・検証 `26.2` 反映＆主要 5 シナリオ各 2 連続ライブ PASS・実クライアント目視確認未実施）**: 全 16 スイープ静的監査で検出したモノレポ全 156 件（P0:17 / P1:90 / P2:49、`BUG-001`〜`BUG-156`）を Wave 1〜4F（全 34 Java モジュール＋運用 PS1 5 本＋`build.gradle.kts`）で一括修正。Kimi K3.1 Pro 単独パトロール Round 1〜6 で検出された全 30 指摘（`P-001`〜`P-030`: Raid 未知結果フォールバック遮断、DeathKeep 3 段状態機械＋3 値決済＋`WorldSaveEvent` バリア＆実体 PDC 読み戻し検証、Trade/Auction/ServerShop/VillagerBridge per-item PDC＋原子的 YAML ロールバック、Auction 差額 hold マージ、SignShop 全額 escrow＋BUY `WorldSaveEvent` バリア＆shutdown fail-closed、Gacha/Slot/BJ/CF 永続補償＆WAL 回復＆決定的チケットショップ冪等化、Jobs 原子税遷移、Combat/Rpg 永続回復ストア、Core `MigrationRunner` トリガーネスト対応・`QUARANTINED` 二重 claim 防止、`PlatformManifestHasher` 解決済みマップ伝播、`controlEpoch` 単調昇格等）を全件クローズし最終 **GO（OK 156/156 / REOPEN 0 / MISSING 0 / P0=0 / P1=0 / P2=0）**。全 43 モジュール公式 Gradle 一括再テスト **390 スイート / 1,747 テスト 100% PASS（失敗 0・エラー 0）**（[b132-gradle-test.log](audits/b132-gradle-test.log)）、Wave 4F PowerShell 5.1 検証 **83/83 PASS**。`distribution/manifests/platform-s0-s3.json` を新 `FuguCore.jar`（SHA-256 `9c2b3399...`）および新 canonical `deploymentId`（`0020c8849044bc14496c1bb38a824985515e89f3acccb5d4f0b58ae3fb346d6d`）へ更新し、検証サーバー `26.2` へ全 29 Fugu JAR をステージング（preflight PASS、`controlEpoch=2` 昇格、全 config へ新 `deploymentId` 同期）。新 `FuguMediaGateway.jar` を起動済み（PID 9028、`http://127.0.0.1:8787/health`・`https://media.knt5.com/health` HTTP 200・`jukebox: true`）。検証ライブテストで `jukebox-music`（10/10）・`raidmap-p5-content`（10/10）・`media-gateway-config`（2/2）・`casino-limits`（7/7）・`tax`（8/8）の **5 シナリオ各 2 回連続＝計 10 回すべて PASS**（全回 `fuguOrViaErrorCount=0`、`server.properties`/`ops.json` 完全一致復元）。証拠スクショ 8 枚は `docs/audits/b132-shots/`、詳細は [マスターバグ台帳](audits/2026-11-30-FULL-BUG-AUDIT.md) / [Wave 計画](batches/B-132-BUG-FIX-WAVES.md) / [パトロール報告書](audits/B-132-PATROL.md) / [検証台帳](audits/B-132-VERIFICATION.md)。人間の実クライアント目視確認は未実施。本番 `26.2 - コピー` 未変更。

2026-11-30 B-131 **CLOSED（自動検証 2 連続 PASS＋Cloudflare 移行完了・実クライアント目視確認未実施）**: 音楽ジュークボックスプラグイン全 17 要件＋MediaGateway Cloudflare Tunnel 移行を正式実装。モノレポへ純 Java 共有ライブラリ `fugu-jukebox-core`（10 バンドパラメトリック EQ・ステレオ連動ソフトリミッタ・`Concentus` 純 Java Opus デコーダ・16 バンド FFT/`.viz` 解析・カバーアート照合・EQ/音量状態機械・`SafeEgressProxy`・`StrictJson`・プロトコル）および Paper 26.2 プラグイン `fugu-jukebox`（yt-dlp/ffmpeg 取込・4 段階カバーアート検索・背負い個体 `instanceId` 正本レジストリ・ホットバー満杯 `「ホットバーを開けてください」`・20Hz `Mob#lookAt` ビート同期モブヘドバン・バニラレコード割り込み状態機械・`PlaceholderAPI`/TAB 連携・非 MOD フォールバック GUI）を追加し、`fugu-companion-fabric`（`FuguCompanion`）へ `SoundOptionsScreenMixin`（Minecraft オーディオ設定画面への 2 スライダー双方向同期）・`SoundEngineMixin`（バニラレコード割り込みローカル `JOrbisAudioStream` EQ）・`PlayerTabOverlayMixin`（TAB ミニジャケット＋8 本ビジュアライザー）・OpenAL ステレオ 3D 空間化＋512MB LRU キャッシュ・Notion ホワイト中央左 HUD＆4 タブ設定画面・3D 回転ジャケット・5 キーバインド・`Ctrl+Shift+右/左クリック` を統合、`fugu-media-gateway` へ制御／配信／Jukebox スレッド分離・Header-only 鍵分離 HMAC・厳密 Range 配信（`private, no-store`）を追加。Kimi K3.1 Pro 単独パトロール Round 1〜4 **全件 CLOSED（P0/P1/P2=0・GO）**、全 4 モジュール Gradle 再テスト **210+ PASS**（47 スイート）、検証 `26.2` へ旧試作退避のうえ配備（`FuguJukebox.jar` `D8656B4C...`、`FuguMediaGateway.jar` `BE340635...`、`FuguCompanion.jar` `89E2D162...`）。専用 Cloudflare Tunnel（`fugu-media` → `https://media.knt5.com`、日本エッジ `KIX`、管理面 `/v1/inspect` 404 遮断、ゲーム用 `playit` 無変更）へ移行し、`/health` **60〜71ms**、1 MiB 署名付き Range 配信 **102ms（10,039 KB/s・旧 Singapore playit 比約 49 倍高速）** を実測。ライブ検証 `jukebox-music` **2 回連続 10/10 PASS**（`pig pitch=[-16.8..38.4]`・`fall=0`・`fuguOrVia=0`）および `media-gateway-config` **PASS**（`https://media.knt5.com` `gateway=UP`）。スクショ 5 枚は `docs/audits/b131-shots/`、詳細は [B-131](batches/B-131-JUKEBOX-MUSIC.md) / [検証台帳](audits/B-131-VERIFICATION.md) / [Cloudflare 運用](ops/MEDIA-GATEWAY-CLOUDFLARE.md)。人間の実クライアント目視・聴取確認は未実施。本番未変更。

2026-11-30 B-130 P5 **CLOSED**: 階層別 3 テーマ・厳密 36 種部屋カタログ（1F `FACILITY` 12 + 2F/3F `ARCHIVE` 12 + 最上階 `VAULT_FORGE` 12、重複 ID 0、Paper 26.2 `IRON_CHAIN` 含む純 Java `BlockData` 内装・メインスレッド事前 preflight fail-closed・厳密 `equals` スキップ・全中身持ち TileEntity 事前クリア・27+ 種装飾プロップ全面封鎖）、`oracle-base.csv` 実価格準拠の換金お宝特化 4 ティア自作戦利品表＋`RaidLootTag.clearToVanilla()`（抽出直後の `/shop sell` 即換金互換）、階層スケール＋部屋別モブ 11 アーキタイプ（`SpawnReason.CUSTOM` で `fugu-mob-bridge` 非干渉、2 段階 `max-per-floor=12` 切詰め、安全地帯 0＋タゲ/侵入遮断、友好射撃/着弾矢除去、地上 `self_drop` 回収優先・非アクティブ流出 0・所有スコープ掃除）、および per-tick `p50/p95/max/overBudgetTicks`・実チェスト按分 `expectedLootValue` を実装。Kimi K3.1 Pro 単独パトロール Round 3 **全 23/23 CLOSED（P0/P1/P2=0）**、`:fugu-raid:test` **305/305 PASS**（24 スイート、186,624 室＋36,864 長尺スタブ幾何網羅）、`raidmap-p5-content` **2 回連続 PASS**（10/10 ステップ、24/36 テンプレート展開、36/36 モブ、3F `TIER_4_ELITE_VAULT` 取得→抽出→実 `/shop sell` `+600.00` 換金＆残高加算、終了後モブ/戦利品/矢 0、`fuguOrViaErrorCount=0`）。検証サーバー `26.2` へ `FuguRaid.jar`（SHA-256 `66BE50D1...`）＋`raid.loot.*`/`raid.mobs.*` 設定反映済み。スクショ 5 枚は `docs/audits/b130-p5-shots/`、詳細は [B-130-P5-DESIGN.md](batches/B-130-P5-DESIGN.md) / [カタログ](batches/B-130-P5-CATALOG.md) / [検証台帳](audits/B-130-P5-VERIFICATION.md)。人間の実クライアント目視は未実施。本番未変更。

2026-11-30 B-130 P4 **CLOSED**: 自前装備持ち込み＋戦利品 PDC タグ分離（`fugu_raid:raid_loot` + `raid_run_id`）、2 箇所抽出（最上階 `primary` ＋予備階 `secondary`、20 分単調時計タイマー、半径 3.0m・5 秒カウント抽出・通行安全ジオメトリ）、死亡時 `PlayerDeathEvent` LOW キャンセルによる戦利品全ロスト＋自前装備 100% 保護（消滅/バインド呪い含む・DeathKeep 非発動）、時間切れ 50% 個数ランダム持ち帰り、レイド中 Allowlist コマンド遮断＋FuguBags 4 重防御＆ロックリークゼロ＋抽出後自由利用、Crash-Atomic 永続回復ストア（`pending-recoveries.yml`＋Player PDC 台帳＋`player.saveData()`＋4 値 `DeliveryOutcome` 照合優先）、および実機発見の再生成時コンテナ事前クリアを実装。パトロール Round 6＋追補 **P0/P1=0**、`:fugu-raid:test` **257/257 PASS**、`raidmap-p4-loop` **2 回連続 PASS**（15/15 ステップ、`fuguOrViaErrorCount=0`）。検証サーバー `26.2` へ `FuguRaid.jar`（SHA-256 `FD338886...`）＋`raid.run.*` 設定反映済み。スクショ 4 枚は `docs/audits/b130-p4-shots/`、詳細は [B-130-P4-DESIGN.md](batches/B-130-P4-DESIGN.md) / [検証台帳](audits/B-130-P4-VERIFICATION.md)。人間の実クライアント目視は未実施。本番未変更。

2026-11-29 B-130 P3 **CLOSED**: 2〜4階層（既定3階層・36モジュール・1F入口→最上階出口）、水平分離（各階X+256隔離・動的WorldBorder・実効距離自動保証）、部屋ごとサイズ可変（8〜25＋3×3接続廊下スタブ、実測27種 `8x8`〜`22x25`）、内法4確定、方向付き日照センサーエレベーター（1F下拒否・1F↔2F↔3F水平移動・3F上拒否）、階層別スパースクリア（縮小時の旧階マージン完全除去）、スキャン/書込分離バッチ、`/raid map [floor]`（1-based＋拒否）を実装。パトロール Round 2 **P0/P1=0**、`:fugu-raid:test` **128/128 PASS**、`raidmap-p3-multifloor` **2回連続 PASS**（13/13 ステップ、384,552 edits を `avgTickMs=1.75〜2.76ms`・再生成 `0.63〜0.84秒` で完了）。検証サーバー `26.2` へ `FuguRaid.jar`（SHA-256 `20B399C6...`）＋P3設定配置済み。スクショ 5 枚は `docs/audits/b130-p3-shots/`、詳細は [B-130](batches/B-130-MODULAR-RAID.md) / [検証台帳](audits/B-130-P3-VERIFICATION.md)。本番未変更。

2026-11-29 B-130 P2 **CLOSED**: マルチコア並列合成（`RaidModuleSynthesizer`・4ワーカー `synthMs=1〜7ms`）、非同期チャンク事前ロード＋メインスレッドのバッチ配置（既定 `3.0ms/tick`・15〜16 ticks・`avgTickMs=0.42〜1.69ms`・総時間 `724〜921ms`）、毎回 P1 等価の外周・上下クリア統合、PLACING 前の在場者退避（失敗時フェイルクローズ）＋操作/参加/リスポーン隔離、完了後自動転送、不正 seed 即拒否、`/raid metrics`・指標ログを実装。パトロール Round 4 で **P0/P1/P2=0**、`:fugu-raid:test` **77/77 PASS**、`raidmap-p2-batch` **2回連続 PASS**（10/10 ステップ、5実マーカー除去・既存チェスト再初期化・退避帰還・leave距離0.0）。検証サーバー `26.2` へ `FuguRaid.jar`（SHA-256 `7C693F06...`）配置済み。スクショ証拠は `docs/audits/b130-p2-shots/`、詳細は [B-130](batches/B-130-MODULAR-RAID.md) / [検証台帳](audits/B-130-P2-VERIFICATION.md)。本番未変更。

2026-11-07 B-130 P1 **CLOSED**: 1フロアのモジュールレイアウト。3×4グリッドのランダムDFS＋ループで12モジュールを生成し、入口(0,0)→出口(2,3)を接続。16×16×4、接続方向に3×3ドア、出口にロードストーン、戦利品部屋にチェスト2個（SIMPLE_DUNGEON、シード付き）。`/raid test [seed]` / `/raid map` / `/raid status` / `/raid rebuild [seed]` を追加。`RaidLayoutGeneratorTest` 4件PASS、`raidmap-p1-layout` 2回連続PASS（seed=12345、modules=12、chests=2、exit=2,3、leave距離0.0）。スクショ `20261107-132920-raidmap-p1-layout-shots/`。検証サーバーはP1入りで再起動（PID 14136）。本番未変更。詳細は [B-130](batches/B-130-MODULAR-RAID.md)。

2026-11-07 B-121c **実装・検証済み（GUI目視待ち）**: スキル育成と進化。狩人の証を `players.yml` に追加し、分解でコモン1／レア2／エピック3／レジェンド4。Lv1→5で7証、進化4証（コインなし）。`/skillforge` の一覧・詳細・分解確認GUI、`/loadout` の鍛冶ボタン、`/skillforge upgrade|evolve|dismantle|status` を追加。進化6種（連弩／捕縛罠／狩猟印／残影／雷嵐／百獣の王）を実装し、PDC `evolved` で保存。連射は各発の無敵時間をリセットして5連射が実際に5回入るよう修正。`:fugu-combat:test` PASS、`hunter-p2-forge` 2回連続PASS（証12→Lv5レア固有1保持→進化「連弩」→連射100.0→54.4）。検証サーバーは新jarで再起動（PID 18856）。本番未変更。詳細は [B-121](batches/B-121-HUNTER-P2.md)。

2026-11-07 B-130 P0 **CLOSED**: モジュール式レイドマップの技術スパイク。新モジュール `fugu-raid`、ボイドワールド `fugu_raid`、16×16×4の仮モジュール2つ、日照センサー（Daylight Detector）の上でジャンプ＝上／しゃがみ＝下の階移動を実装。`/raid test|leave|status|rebuild`、1秒CD、落下ダメージ0、音と粒子。`:fugu-raid:test` PASS、`raidmap-p0-spike` 2回連続PASS（Y=64.4→80.4→64.4、leave距離0.0）。スクショ `20261107-130250-raidmap-p0-spike-shots/` と `20261107-130344-...`。検証サーバーはFuguRaid入りで再起動（PID 18856）。本番未変更。詳細は [B-130](batches/B-130-MODULAR-RAID.md)。

2026-11-07 B-121b **CLOSED**: Hunterに投網（`hunter_net`: ソウル8/CD12秒/0.4倍/前方扇形/鈍足III＋拘束）と炸裂矢（`hunter_blast`: ソウル12/CD10秒/1.6倍＋周囲0.8倍/燃焼/二爆）を追加。通常スキル7＋Ultに拡張し、6枠から5通常＋Ultを選ぶ形にした。`class` の説明、`CombatHud` の6枠表示、`UniqueEffects` を8スキル対応に更新。ドロップ抽選は `HunterSkills.regular()` 経由で新スキルも均等。二爆と投網2連投は被ダメ無敵時間で2発目が消えないよう `setNoDamageTicks(0)` を追加。`:fugu-combat:test` PASS、`hunter-p2-skills` 2回連続PASS（投網 health 91.7・拘束amp100・鈍足amp2、炸裂矢 83.4→77.2・周囲11.9・Fire51）。検証サーバーは新jarで再起動（PID 23864）。本番未変更。詳細は [B-121](batches/B-121-HUNTER-P2.md)。

2026-11-02 B-121a **CLOSED**: Hunter P1の固有効果の欠落修正。罠に出血3秒（1ダメージ×3、ソウルなし）、狩人の印を15/20/20/25%、Ult固有IIを射程25m・固有IIIを撃破1体につきCD-10秒（最大30秒）、雨に半径+1m/持続+2秒/鈍足II、バックステップに+10%/CD-2秒/2回を実装。`UniqueEffects` の文言も実装に合わせた。テスト口として `/class hunter`、`/loadout set`、`/elite give ... [nostats]`、`/elite souls`、`/elite cd` を追加。`:fugu-combat:test` PASS、`hunter-p1-fixes` 2回連続PASS（罠出血80→77、印glowing 188tick、Ult CD 59.1秒、雨95→70.2→64.7→64.7、バクステCD 5.6秒）。検証サーバーは新jarで再起動（PID 25932）。フルstageはmanifestのFuguCore SHA不一致（`73926f41` vs ビルド`ef019e0e`）で止まったため、検証には `FuguCombat.jar` のみ直接配置した。manifest再生成はB-092で行う。本番未変更。詳細は [B-121](batches/B-121-HUNTER-P2.md)。

2026-11-02 B-121 **計画確定（B-121a/b CLOSED、B-121c未着手）**: Hunter P2を3批次で実施する。**B-121a**（P1欠落修正、CLOSED）→ **B-121b**（投網＋炸裂矢、通常7＋Ultにして6枠から選択、CLOSED）→ **B-121c**（狩人の証によるLv5強化と進化6種: 連弩／捕縛罠／狩猟印／残影／雷嵐／百獣の王）。証はコインなし、分解でレアリティ別1〜4、Lv1→5で7証、進化4証の合計11証/スキル。本番未変更。詳細は [B-121](batches/B-121-HUNTER-P2.md)。

2026-11-02 B-110b **CLOSED**: 村人・看板店の取引整合性。`SettlementGuard` で reserve→capture→deliver を強制し、村人はバーター材料をcapture前に予約して結果はcapture後に付与、看板店は hold→reserve→capture→deliver→tax に変更。capture失敗時は材料返却＋hold release。`shops.yml` は tmp→`.bak`→atomic move、load失敗は `.bak`→read-only、破損本体は退避。単体テストPASS、`tax` と `villager-integrity` が各2回連続PASS（看板店 buyer -100.00 / owner +98.00 / treasury +1.00 / sink +1.00、村人 ダイヤ −375.00、バーター 石炭64個＋−247.00）。検証へ最終jarをステージし、PID 21780で11店舗ロードを確認。本番未変更。コミット済み（2895ee9）。詳細は [B-110b](batches/B-110b-TRADE-INTEGRITY.md)。深さは [B-110c](batches/B-110c-FIXED-TRADERS.md) / [B-110d](batches/B-110c-SHOP-DEPTH.md)。

2026-11-02 B-110c **実装・検証済み（B-110c-1/B-110c-2、目視待ち）**: 固有トレーダー8人（武器屋ガルド / 防具屋ベルカ / 食料品マロン / 薬屋リラ / 鉱石商ドルガ / 魔術師セラ / 建築士トビ / 闇市ザン）。`/fuguvillager spawn <id>` でコマンド設置、`traders.yml` で固定ラインナップ・価格倍率・在庫を定義。トレーダーは無敵・AIなし・永続で、ダメージ/リード/名札/繁殖/転職を拒否。在庫は02:00 JST区切り＋`/fuguvillager restock`。`trader-smoke` が2回連続PASS（食料品パン8個26.40・uses 1/16→0、薬屋ポーション1,500.00・uses 1/8）。Sonnet 5.5で8人分の仮テクスチャ＋bbmodelを作成し、BetterModelへ接続。`trader-all` で8人全員のモデル適用を確認（`20261102-112410-trader-all.json`）。本番未変更。コミット済み（2895ee9）。ユーザーの実クライアント目視待ち。詳細は [B-110c](batches/B-110c-FIXED-TRADERS.md)。

2026-11-02 B-122 **CLOSED**: トレーダー進行（評価・納品・デイリー）。Core V13 `trader_player_state` / `trader_purchase_count`、`TraderStateService`、`DailyChallengeProgressService` を追加。なじみ度はプレイヤー×トレーダーで永続化し、ティア 0/20/60/140/300、割引 0/2/4/6/8%、1日の購入上限 1+ティア。一部商品は `min-tier` で解放。納品はトレーダーごとに1日1回で、コイン＋なじみ度＋ティア別アイテム報酬（満杯は郵便）。デイリー個人プールに `deliver_items` / `trader_buy` / `trader_spend` を追加。**品揃えを全トレーダー17〜24品へ拡張**（Tier0は全員8品以上、Tierが上がるほど追加）。`trader-progression` が2回連続PASS（Tier0 26.40→上限、Tier1 25.88・上限2、Tier2 納品+180.00・なじみ度+10・金リンゴ・上限3）。拡張後の再検証も2回連続PASS（`20261102-135822` / `20261102-140131`）し、食料品GUIはTier0で20枠（解放10＋ロック10）、Tier2で解放18＋ロック2、納品ボタンは27枠の最終26を確認。Core/Villager/Pluginの単体テストPASS。本番未変更。コミット済み（2895ee9）。詳細は [B-122](batches/B-122-TRADER-PROGRESSION.md)。

2026-11-02 B-123 **CLOSED**: 固有トレーダーに売却タブを追加。GUI下段を購入/売却/納品の3タブにし、`traders.yml` の `buyback` にテーマ別の買取品目を定義。売却は Oracle × 80%、普通アイテムのみ、1クリック1個/Shift+クリックで最大16個。売却1回でなじみ度 +1、1日5回まで（購入の +1 は維持）。売却コインは source reward、取引ログは `villager` / `sell`。`trader-progression` 2回連続PASS（売却タブ10品、小麦1.20/個、5回で評価上限、なじみ度72→77）。DBで `sell` 行6件と評価カウンタ5を確認。単体テストPASS。本番未変更。コミット済み（2895ee9）。詳細は [B-123](batches/B-123-TRADER-SELL-TAB.md)。

2026-11-02 B-124 **CLOSED**: 闇市のみ全アイテム買取に変更。`blackmarket: buyback-all: true` で、闇市の売却タブはプレイヤーの普通アイテムをMaterialごとに表示（54枠）。他の7人はテーマ別 `buyback` を評価0から全件表示。売却は Oracle × 80%、評価 +1/日5回はB-123のまま。`trader-progression` 2回連続PASS（食料品Tier0の売却タブ10品、闇市で土4・腐った肉3・ダイヤ2、土0.16/個、評価1/20）。DBで `sell` 行と評価カウンタ1を確認。単体テストPASS。本番未変更。コミット済み（2895ee9）。詳細は [B-124](batches/B-124-BLACKMARKET-SELL-ALL.md)。

2026-11-02 B-110d-1 **CLOSED**: サーバーショップの検索・数量・価格内訳。`/shop search <語>`（Material名・日本語alias・カテゴリ名）、`/shop buy|sell <item> [qty]`（1〜2304）、商品loreに `Oracle → 買値×1.20 / 売値×0.80` を追加。`config.yml` に `redstone` / `nether` / `end` カテゴリを追加し、既存の `NETHER_QUARTZ` を `QUARTZ` に修正。`:fugu-server-shop:test` PASS、`server-shop-search` 2回連続PASS（ダイヤ検索・内訳、鉱石11品、3個購入1,350.00、2個売却600.00、0件検索）。本番未変更。コミット済み（e87276b）。詳細は [B-110d-1](batches/B-110d-1-SERVER-SHOP-SEARCH.md)。

2026-11-02 B-110d-2 **CLOSED**: 看板店の公開一覧・検索・売り切れ通知。`/fugushop browse [page]`、`/fugushop search <語>`、`shops.yml` の `soldOutNotified`。販売=売り切れ、買取=買取枠満杯をオンライン即時／オフライン次ログインで通知。入荷でフラグ解除し、30秒ポーリングでは再通知しない。`sign-shop-browse` 2回連続PASS（一覧・検索、オンライン通知、入荷解除、オフライン再ログイン、クリーンアップ）。本番未変更。コミット済み（c6749e7）。詳細は [B-110d-2](batches/B-110d-2-SIGN-SHOP-BROWSE.md)。

2026-11-02 B-111b **CLOSED**: `deploymentId` をサーバーBOMのcanonical SHA-256（64桁hex）へ移行。対象は `schemaVersion` / `apiVersions.coreServiceApi` / `sqliteProfile` / `REQUIRED_SERVER` artifacts（id/version/sha256）。camelCase/snake_caseの自己IDを除外し、`COMPUTE_AT_PREFLIGHT` をstaged jarの実SHAで解決。`PreflightVerifier` はcanonical hashを照合し、未解決hashはfail-closed。`--print-deployment-id`、`compute-deployment-id.ps1`、`controller-set-desired.ps1` の固定ID廃止、`run-preflight-local.ps1` のcanonical ID対応を追加。`CoreFaultIntegrationTest` で実Coreのcrash-before-commit/duplicate submitを検証。`:fugu-contracts:test` / `:fugu-preflight:test` / `:fugu-test-harness:test` / `:fugu-core-paper:test` PASS、preflight 2回連続PASS。本番未変更。コミット済み（46d8e38）。詳細は [B-111b](batches/B-111b-CANONICAL-BOM.md)。

2026-11-01 B-120 **実装・検証済み**: MMO戦闘プロトタイプ Hunter P1。専用ボス／2フェーズ／ボスバー／40×40アリーナは撤去し、自然湧きのイカれモブ全部を強化（HP +50%、与ダメ +20%、移動 +10%、`fugu_combat_crazy_elite` / `fugu_elite`）して、最大HPの1%以上与えた参加者全員にコイン20〜40＋スキル12%個人抽選（ピティ20）を分配。スキルはインベントリ優先で、満杯／オフラインはCore郵便（`item_b64`）へ。`/elite` はテスト湧き専用。ユーザー確認は1〜3, 5〜8が問題なし、4（2人分配）は `fugubot1` 25コイン / `fugubot2` 24コインでPASS。クリエイティブ／スペクテイターは仕様で対象外。LevelledMobsがテスト湧きのHP+50%を後から上書きする件は保留。本番未変更。コミット済み（0cecb8d）。詳細は [B-120](batches/B-120-MMO-HUNTER-P1.md)。

2026-11-01 B-110 **実装・検証済み**: Huntの参加者をアリーナ参加者に限定。全オンラインseedと別ワールドへの強制テレポートを撤去し、`guardTick` / `contain` / `stopFlight` / HUD / ボスバー / 報酬を参加者だけにした。基礎報酬はダメージまたは支援を必須（30秒在席だけを削除）。支援は使用点＋実効（実効×2）に分離。Mythic経路、22:00自動開始、未登録の `HuntEncounterCommand`、`hunt.scheduled-*` を削除し、`hunt.enabled` をkill switch化。ボス周りの死んだコード（`incomingMultiplier` / `hardened` / `HARDEN_TAG` / `stanceSeconds` / `SCAR` / `RIPPLE` など）はボス深掘り用に残す。`:fugu-rpg:test` と3ボットの `hunt-participation` がPASS（アリーナ内2＋場外1、場外は報酬なし、内側2人にコイン97/82、ダメージ/支援MVP）。検証サーバーはPID 12872。未コミット。詳細は [B-110](batches/B-110-HUNT-GATE.md)。

2026-11-01 B-111 **実装・検証済み（B-111b除く）**: Phase A evidenceを実DBのclaim結果（CLAIMED/FULFILLED、QUARANTINED/AVAILABLE）から生成し、固定文字列とskip時書き込みを廃止。TTL smokeはTTL 8秒を実際に待ち、`ASSET_EXPIRED`、期限後のread-token拒否、DELETEの`ASSET_DELETED`を2回連続PASS（evidence `20261101-230435` / `20261101-230534`）。`resetToTable("--all")`を全カタログ（BASE_TABLE 72＋CSV 1,434）へ修正しテスト追加。`:fugu-core-plugin:test` / `:fugu-core-paper:test` / `:fugu-core-api:test` PASS。docsはB-110のHunt変更とB-111を反映。FuguCoreのPaper jarは次回stageで反映。B-111b（test-harness/deploymentId）は2026-11-02にCLOSED。詳細は [B-111](batches/B-111-EVIDENCE-DOCS.md) / [B-111b](batches/B-111b-CANONICAL-BOM.md)。

2026-10-29 B-109c **CLOSED**: エンチャント付きボート/トロッコの復元、チェスト付きの中身が二重にドロップする問題の修正、サンゴの死骸へのスナップショット引き継ぎ、落下砂・砂利・コンクリートパウダーの着地先への引き継ぎ、エンチャント土＋クワのスナップショット上書き防止、クラフトのエンチャント合算（255超え・呪い保持）、食べ物/ポーションの常時エンチャント（死亡まで）を実装。ユーザーが検証サーバーで全項目を確認し、チェスト付きの中身も1個ずつ戻ることを確認。B-109 / B-109b / B-109c は CLOSED。B-110 / B-111 は実装・検証済み（2026-11-01）。次は B-092 本番配備（ユーザー OK 待ち）。

2026-10-21 検証: `7596c9e` を検証へステージ。`smoke` / `potion-tuning` / `media-webp-gif` 各 2 回 PASS。

2026-10-21 B-095: `media-gateway-config` 2 回、`smoke` 2 回 PASS。サーバーログ `media config sent ... gateway=http://127.0.0.1:8787`、スクショで `/media status` の URL を確認。

2026-10-22 B-095: 実クライアントで `media upload gateway=http://127.0.0.1:8787` となり、公開 URL が使われていなかった。設定送信がクライアントの JOIN 前に落ちるため、1 / 40 / 100 / 200 tick の再送に修正。21:14:37 に `media config received gateway=http://practically-terrier.tun.ply.gg:58136`、21:15:29 に `media upload gateway=http://practically-terrier.tun.ply.gg:58136`、21:15:47 に `UPLOAD_OK`。証拠は `distribution/spikes/evidence/live-test/20261022-211529-b095-client/`。B-095 は CLOSED。

2026-10-22 B-096: チャットサムネイルを 200×72 GUI px（16:9 で 128×72、旧 64×36 の 2 倍）に。`inlineThumbWidthPx` / `inlineThumbHeightPx` を追加し、旧 `inlineThumbHeightLines=4` は新高さキーが無いとき 72 px として読む。ユーザーはチャットが大きくなったことを確認。ただし、クリックで開くプレビューが元画像の左上だけを超拡大し、アップロードに約18秒かかってチャットが消えた。B-097 で修正済み（2026-10-22 確認）。

2026-10-22 B-097: プレビューの左上拡大は、`ImagePreviewScreen` の10引数 `blit` が描画先と切り出し元を同じ `dw/dh` にしていたのが原因。12引数版にして元画像全体を渡す `PreviewLayout` に修正。読み込みは、loopback 接続のときだけ `media.properties` の `127.0.0.1:8787` を upload / 取得に使い、upload の失敗時は公開 URL に戻すようにした（取得側のフォールバックは未実装）。`media config received` は公開 URL のまま。`FuguCompanion-0.1.4-S9.jar`（SHA256 `5A88B73A984F6D451EAA0F6FE339B5C6A8A2B64D210D6D55936772328A3D8774`）をビルドし、`.minecraft/mods` へ差し替えた。2026-10-22 実クライアントで、ユーザーが「かなり早くなった」「表示も改善された」と確認。プレビューは元画像全体。ローカル upload は 391,204 bytes を 21:37:57 に送り、`UPLOAD_OK` が同一秒。B-097 は CLOSED（取得側の公開 URL フォールバックは B-099 で実装済み）。外部プレイヤーは loopback ではないので公開 URL 経由のままで、ローカルと同じ速さにはならない。

2026-10-22 B-098 調査: 外部プレイヤーの媒体トンネルが Mumbai2 `209.25.143.16`（`data_center_id 28`、ping 140ms）に落ち、ゲーム用は Tokyo1 `69.9.190.16`（`data_center_id 16`、11〜18ms）、Asia は Singapore1（`data_center_id 18`、90ms）。直接 upload は約40Mbps、媒体は約0.7Mbps。回線ではなく媒体トンネルの経路が主因の候補。新しい無料トンネル / Playit Premium の東京・アジア / サムネ endpoint を比較する計画を [B-098](batches/B-098-MEDIA-EXTERNAL-SPEED.md) に作成。2026-10-23、TCP Asia `signaling-exporters.tun.ply.gg:19791` が HTTP 200。同じ562KB PNGで Asia 3.22秒（約175KB/s）、Mumbai 4.37秒（約129KB/s）。さらに既存の `practically-terrier.tun.ply.gg` を Asia に変更でき、ホスト名・ポート58136のまま A レコードだけ `209.25.142.16`（Singapore）に変わった。同じ562KB upload は 2.73秒（約206KB/s）で、サーバー設定は変更不要。2026-10-23 00:30、実クライアントを `192.168.11.12:1123`（`localServer=false`）で入れて 468,605 bytes の画像が成功、`UPLOAD_OK` 約3秒、Discord OK 約2秒後、サムネ取得 00:30:23。6MB 画像は2MB上限超過で `SocketException`。ユーザー目視でサムネ・プレビューともOK、体感も改善。2026-10-23、0.1.5-S9で (a) 2MB超のpreflight/PNG・JPEG自動圧縮、(b) `[画像]`行の即時表示、(c) `maxEdge=512` サムネ、(d) Gatewayの413/PreviewPng再試行を実装。`FuguCompanion-0.1.6-S9.jar`（SHA256 `736790A9F210DB164CA1F4A0F05F82BE5FC1D8ACA16073275C24AC004D2E4507`）を `.minecraft/mods` にインストール済み。Gatewayは新jarで再起動済み（PID 9392、開発モード）。Paper pluginは `FuguMediaBridge.jar` に差し替え、Paperを再起動済み（PID 7892、`FuguMediaBridge enabled gateway=http://practically-terrier.tun.ply.gg:58136`）。2026-10-23 18:50 / 18:54 の再送で、3.2MB→465KBの圧縮、`[画像]`即時、サムネ・プレビュー、Discord投稿を実クライアントで確認。ユーザー「いいねできてる」。**B-098 は主要目的 CLOSED**。1.5MB/2秒の厳密計測と東京HTTPSは任意。本番は未着手。

2026-10-24 B-099: 画像取得の公開URLフォールバック。`FuguCompanion-0.1.6-S9.jar`（SHA256 `736790A9F210DB164CA1F4A0F05F82BE5FC1D8ACA16073275C24AC004D2E4507`）をインストール。検証は `127.0.0.1:1123` で一時 `gateway=8788` にし、upload は `ConnectException` → `fallback next=公開URL` → `UPLOAD_OK`、サムネ/プレビューも `fallback next=公開URL` を確認。ユーザーが画像を開いて表示を確認。`media.properties` は `8787` に戻した。**B-099 CLOSED**。1.5MB/2秒の厳密計測と東京HTTPSは任意。

2026-10-24 B-100 棚卸し: 全モジュールをサブエージェント3本で確認。P0として、ガチャ共通チケット店の連打二重付与、`stage-prod-26.2.ps1` の `FuguMobBridge` / `FuguCompanion` ビルド漏れ、`companion-required=true` の全員キック危険を修正。ガチャは `PurchaseGuard` + テスト、stageはビルドタスク追加 + jar欠落時throw、Companion必須は当面false（configuration-phase hello未実装）。詳細は [B-100](batches/B-100-PRE-PROD-CLEANUP.md) / [棚卸し](audits/2026-10-24-module-review.md)。次は core claim / playerdata、media forget / Gateway body上限、bags/lotのアトミック保存。その後、soundboardのブロック右クリック、HuntModelPack gate、ChatSummary future、Gateway body上限、plugin.yml版も修正し、8プラグイン + Gatewayを検証環境へ反映。Paper PID 7892、Gateway PID 9392で再起動し、`Done`、`companionRequired=false`、全プラグインロード、エラー/Ambiguousなしを確認。18:07、`/menu` に `/craftlevel` と `/soundboard` を追加した `FuguCommandHub` を反映し、Paper PID 11832 で再起動。Paper Brigadier コマンドは `Bukkit.getPluginCommand` で見えないため、`HubGui.visible` はプラグイン有効なら表示するよう修正。続けて B-101 の MVP（Discord 音 → Ogg → リソースパック → 角笛）を実装。`custom/sounds.yml`、`pack.mcmeta`/`sounds.json` 生成、`8167` 配信、参加時 `addResourcePack`、`gui-size: 54`、`/soundboard reload`、`/soundboard importdiscord`（Bot トークン + ffmpeg）を追加。`FuguGacha` のパックも `addResourcePack` に変更して共存。検証サーバー Paper PID 20720、MediaGateway PID 14464。2026-10-24 ユーザーが実クライアントで「アヒル」を鳴らせた。`/soundboard reload` が `getConfig()` のキャッシュを読み直していなかったため `reloadConfig()` を追加。実ギルド音の取り込みは 401 Unauthorized のため、トークン形状（長さ・ドット数・空白）と Discord のエラーコードをログに出す診断を追加。**その後、実ギルド24音の取り込み・割り当て・再生に成功。B-101 は CLOSED**。パックは 524,870 bytes、24 Ogg、公開 URL は 200。**第2ラウンド cleanup**: 極上/宝箱の保存失敗を fail-closed、preflight の `bomParticipation`/`migrationClassification`、`MigrationClassification` の schema 値、`hunt.boss-scale`/`chogath-scale` と GUI hint、RTP/鏡の実額文言、Companion/media-bridge の未使用依存を整理。FuguGacha/FuguRpg/FuguPlayerUx を反映し、DiscordSRV もトークン修正後に再接続（`Login Successful`）。**B-102**: 価格オラクルを1,434アイテムに拡張。`distribution/tools/generate-oracle-prices.py` でレシピ・タグ・ガチャの `item-pool.txt` からCSVを生成し、`PriceOracleCore` が `prices/oracle-base.csv` を `INSERT OR IGNORE` でシード。検証DBは **1,435行**、既存72件の価格は維持。Paper PID 7640。**看板ORACLE店の価格表示を実クライアントで確認し、B-102 は CLOSED**。村人取引は同じオラクル経由で任意確認。**B-103**: HUD残高を5秒キャッシュ＋非同期取得に変更。5tickごとの同期DBアクセスを最大0.2回/秒/プレイヤーに削減。Paper PID 6008。実クライアントで確認し、**B-103 は CLOSED**。**B-105** で浅い実装を6本のサブエージェントで棚卸し。**B-106** でP0 3件（Trade SETTLING cancel / link-required fail-open / LevelledMobs本番）を修正。FuguTrade / FuguDiscordHub を Paper PID 7316 で反映。**B-107**: B-092 release gate を実装。stage の停止ガード（`session.lock` / `server-port`）、Core config 保持＋`-ResetCoreConfig`、`artifacts.lock.json` の14ピン検証、`PreflightMain` による実 manifest + staged jar の preflight、`fugu-stage.json` の全 jar SHA、`live-test -Stage` の S5/S6F/S9/S10 保持。temp target で full stage（32 jars / 36 artifacts）と preflight を実走し、実検証サーバーの preflight も PASS。**B-107 は CLOSED**。**B-108** でセキュリティを強化（`/v1/token` の grant/secret 認証、`AssetStore` quota、`/media complete` の所有者確認、`/media forget` の順序、`/fuguai` の op 限定、auto-apply 既定 off + dual approve、proposal TTL/replay、PriceOracle の部分適用防止、Discord snowflake 非表示）。`security-smoke.ps1` 42 checks PASS、公開 playit でも無認証 `/v1/token` 401 と grant 経由 upload を確認。実クライアントで**サムネイルとクリックプレビューを確認**し、**B-108 は CLOSED**。**B-109** で同期DBと表示を修正（`/menu` の mailbox 非同期キャッシュ、`PriceOracle.getQuote` のメモリキャッシュ、DailyChallenge の日次キャッシュ + 1秒合算 flush、税/デスキープ/ログイン/極上/再抽選/HUD の設定値・scale 対応、Soundboard の45音ページング、釣りチケットの絶対確率表示）。`./gradlew test` 成功、`security-smoke.ps1` 42 PASS。検証サーバーに反映済みで、**GUI の実クライアント目視待ち**。**B-109b** で実クライアント指摘を追補（階段の二重ドロップ、壺・書見台のエンチャント保持、UI右下統一と閉じる→親画面、`/shop` チケットの購入後refresh）。次: B-110 コンテンツ、B-111 証拠/docs。B-092 本番配備はユーザーの明示 OK 待ち。

**いまの実装バッチ（2026-10-22）:** [B-095](batches/B-095-MEDIA-GATEWAY-AUTO.md) 画像の送り先をサーバーが教える — **CLOSED（実クライアント確認済み）**。[B-096](batches/B-096-MEDIA-THUMB-SIZE.md) チャットサムネイルの大きさ — **CLOSED（主要目的。既定 200×72 をユーザー確認済み。設定変更・GUIスケール・OFF・行間の追加目視は任意で、今はやらない）**。[B-097](batches/B-097-MEDIA-PREVIEW-PERF.md) プレビューの左上拡大と読み込み遅延 — **CLOSED（プレビュー全体表示とローカル短絡をユーザー確認済み。取得側フォールバックは B-099 で実装済み）**。外部高速化は [B-098](batches/B-098-MEDIA-EXTERNAL-SPEED.md) で **主要目的 CLOSED**（Asia / 圧縮 / 即時行 / サムネ）。1.5MB/2秒の厳密計測と東京HTTPSは任意。本番・playit・秘密は触らない。

**いまの実装バッチ（2026-10-18）:** [B-094](batches/B-094-MEDIA-IN-GAME-PICKER.md) 画像選択をゲーム内の一覧にする — CLOSED。小さい窓で一覧を開くと描画が止まる件を直した（既定キーは J。jar 差し替えはゲームを止めてから。本番は未変更。メモは [B-091](batches/B-091-MEDIA-WEBP-GIF.md) 結果）。送った画像のクリック閲覧も同じサーフェス掴みで止まったので、`setScreen` だけにして jar を 14:32 に作り直した（同じ B-091 の結果）。mods への差し替えはゲームが止まったあと。[B-093](batches/B-093-MEDIA-FILE-DIALOG.md) は CLOSED。第1波と第2波は検証ライブ PASS で CLOSED。次は [B-092](batches/B-092-PROD-DEPLOY.md)（ユーザー OK が要る）。

playit トンネル `practically-terrier.tun.ply.gg:58136` → `127.0.0.1:8787` は 2026-10-18 と 2026-10-22 に `/health` HTTP 200 を確認した。B-097 の `/health` 実測はローカル 18〜19ms、公開 URL 176〜861ms。B-092 の本番配備はユーザーの OK 待ち。B-092 の目視確認には B-095 の公開 URL 受信、B-096 のサムネイルサイズ、B-097 のプレビュー全体表示を足す（B-096 / B-097 は 2026-10-22 に確認済み。ローカル短絡は検証接続だけ。公開 URL 経由の外部速度は別）。

2026-10-21: デザイン以外の作業を opencode に渡す。分担・決まり・目標・順番は [OPENCODE-HANDOFF.md](OPENCODE-HANDOFF.md)（リポジトリ根の `AGENTS.md` から読ませる）。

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
2. **協力ハント（I-065）** — `/hunt start` 可。B-110で参加者はアリーナ参加者、`min-players` は検証1/本番4、30秒在席だけの報酬は廃止、22:00自動開始は削除。検証見た目は BetterModel ニッキルム。本番見た目は巨大ゾンビのまま → [ops/HUNT-SMOKE.md](ops/HUNT-SMOKE.md)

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
**2026-10-24 追記:** `companion-required=true` はまだ設定しない。クライアントの hello が PLAY 後に送られ、サーバーは CONFIGURE 中に待つため、true だと Companion 利用者も全員切断される。当面 false。configuration-phase hello の実装後に true へ。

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
| companion-required=true 実機キック | **バニラのキックのみ PASS**（`MISSING_MOD`）。Companion利用者の受け入れは configuration-phase hello 未実装のため未確認。true は当面使わない |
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
| 参加者 | B-110でアリーナ参加者に限定。`min-players` は検証1 / 本番4 |
| アリーナ | 本番 `world 18000, 180, 18000`（床直径 ~48、**プラグイン高さ 24**）。円形ディープスレートは消さない。待機中もバリア囲い。自然湧きなし。場外は参加者だけ円柱に戻す（非参加者・別ワールドは追いかけない） |
| キット | **2026-08-22** 本番 jar も nikillum 4技。検証は BetterModel。チョガスは [HUNT-CHOGATH](batches/HUNT-CHOGATH.md)。四肢離れは [HUNT-MODEL-LIMBS CLOSED](batches/HUNT-MODEL-LIMBS.md)。ニッキルムは `/hunt start nikillum`。場外は [HUNT-ARENA-GUARD CLOSED](batches/HUNT-ARENA-GUARD.md)。円形は [HUNT-ARENA-STAGE CLOSED](batches/HUNT-ARENA-STAGE.md)。待機バリアは [HUNT-ARENA-HOLD CLOSED](batches/HUNT-ARENA-HOLD.md)。本番見た目は巨大ゾンビ。詳細 [ops/HUNT-SMOKE.md](ops/HUNT-SMOKE.md) |

本番の `hunt.min-players: 4` はB-092時に設定する。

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
| 釣り | `CAUGHT_FISH` で **1/50**。宝釣りでゲートが上昇し **Lv2048で20%**（当たり時は D-030 重みでレア1枚。ダート絶対は通常 **11.26%** / Nether・End **11.67%**） |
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

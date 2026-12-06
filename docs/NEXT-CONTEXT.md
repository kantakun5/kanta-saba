# NEXT-CONTEXT — いまの状態・やらないこと（2026-12-06）

更新: 2026-12-06  
役割: **このファイルだけ 1 回読めば、いまの状態と「触らないこと」が全部わかる** 引き継ぎサマリー。詳細設計・履歴は各計画書と [STATUS.md](STATUS.md) へ。

---

## 0. 最初に読む順番（3 本構成）

1. **このファイル**（いまの状態・完了済み・保護ルール・次の一手）
2. [AGENTS.md](../AGENTS.md)（基本ルール・安全保護・環境コマンド・複数セッション並列ルール）
3. [STATUS.md](STATUS.md) の冒頭「いまここ」（実装進捗の正本）

着手時は対象バッチ計画書（[batches/README.md](batches/README.md)）を確認する。返事・質問・報告・計画書は日本語。この文書とログ・ユーザーの最新発言が食い違ったら**最新発言とログを優先**する。

---

## 1. いまの到達点（2026-12-06 結論）

- **戦闘系（`B-131`〜`B-136`・`B-148`・`B-152`・`B-161`・`B-164`・`B-171` 全 PASS）**:
  - 全 6 職・48 スキル・48 進化・96 モーション JSON を実装済み。
  - Web 3D Studio、肩越しカメラ、MMO ドラッグ HUD 編集、458 ノード 3 ツリー放射状ルーンツリー、**`B-148` インベントリ石パネル 1.0x 統一＆`数値: ON/OFF`**、**`B-152` VFX/Studio V2**、**`B-161`/`B-164` 疾風斬り・二段（`hunter_basic_2`）28F 2連X字切り返し**に加え、**`B-171` でハンター回避距離 +3B（`1.62`/`0.24`・他 5 職不変＋風斬り尾）、怒涛五連射（`hunter_rapid`）全発個別弾道/ピッチ上昇音/5発目金フィニッシュ、Java/JS 1:1 VFX エンジン V3（新 4 軌跡 `helix`/`dome`/`grid`/`rain_bars`＋ジグザグ雷撃＋新 6 粒子 `pixel_arrows`/`pixel_chains`/`pixel_petals`/`pixel_skulls`/`pixel_runes`/`pixel_shards`）、全 6 職 54 スキル職内 9/9 固有シルエット刷新＆サーバー外野判別演出（`CombatSkillVfxEffects`）を完了**（単体 368/368・96/96 SHA-256 同期・`BOT_HITS=0`・Studio Playwright・独立パトロール R1〜R3 PASS・Visual QA R7 14/14 PASS・MOD JAR 再配置＆Studio 即反映済み）。次は **`B-137`**（全 96 スキル拡張）。
- **経済・ショップ系（`B-140`〜`B-147`・`B-151` 全 PASS）**:
  - `B-140` 緊急止血 → `B-141` コア/国庫分離/Oracle 同期/Jobs 累積課税を完了。
  - `B-142` 旧 `fugu-server-shop` を `fugu-villager-bridge`（`/shop` 9 人ハブ）へ完全統合廃止。
  - `B-143` 周辺 13 モジュール堅牢化 → `B-144` `rollback-26.2.ps1`/epoch 安全化＆27 モジュール 1,215/1,215 PASS。
  - `B-145` ショップ 3D UI＆AI 自由交渉＆代表 3 商人刷新 → `B-146` 非ネオン化＆`旧GUI` 撤去 → `B-147` 案C（`/menu` 超忠実チェスト 20 スロット棚＋スリム 3D ランタン木造屋台ドック・`MINECRAFT-UI-DESIGN-SYSTEM.md` v2 正本更新）→ `B-151` 残り 6 商人 3D v2 刷新（全 9 商人 v2 統一）＋Sarashina API 切替 → **`B-163` 全 9 商人 AI 個性ディープ化（生い立ち・口癖・他商人との関係・ティア別態度・キャラ別交渉プロファイル・マルチターン会話記憶・ライブ Sarashina 11/11 `ai=true`）＋ゲーム内「稼ぎ方ガイド」(`/kasegi` 5 タブ GUI＆`/menu` スロット 6)** まで完了（単体・Patrol R2・`slot-3` 実機 5/5 全 PASS）。
  - **株式・為替市場 Phase 1〜3 ＋リアルタイム壁掛けボード＋完結編（`B-154`・`B-155`・`B-157`・`B-166`・`B-179` 全 CLOSED PASS）**:
    - **`B-154`（Phase 1）**: SQLite（`market.db`・WAL・`FULL`・起動 10 世代バックアップ・旧 `market.book` 無損失自動移行）＋OHLC ローソク足（`10m`/`1h`/`1d`）＋実為替マルチ日足（日銀 `USDJPY`・ECB 90 日 `EURJPY`/`EURUSD`）＆締切→次回公表自動約定（先読み封鎖）＋プレイヤー単位並列注文＆`COMMIT_UNKNOWN` 再試行＋`4B` 上限改定＋ポートフォリオ/予約/履歴 GUI＆コマンド（単体 93/93・Patrol R3 PASS・実機 5/5 PASS）。
    - **`B-155`（Phase 2）**: SQLite `v1→v2` 自動移行、全 8 社テーマ連動＆4 セクター相関＆市場レジーム（`BULL`/`NORMAL`/`BEAR`）、02:00 JST 日次配当（加重平均保有時間ガード・二重配当三重防止）、指値買/指値売/逆指値売（hold/持ち分退避・取消・期限切れ自動解放・自動約定）、市場 NEWS 板（`/kabu news`・GUI slot 47・過去アーカイブ）＆個人通知 ON/OFF トグル（**既定 OFF**・GUI slot 51/35・ActionBar＋チャット＋Phase 3 リスナー窓口）を完了（単体 99/99・Patrol R1 PASS＆P2 全修正・`slot-2` 実 `v1→v2` 移行＆`b155-market-phase2` 2 連続＋既存回帰 4 本全 PASS）。
    - **`B-157`（Phase 3）**: Companion 石造り証券端末 UI（`fugu:market_s2c` `FMK1` / `fugu:market_c2s` `FMA1` / `fugu:market_toast_s2c` `FMN1` 各 v1・`442×256` 非ネオン 2 コンテナ・全 11 銘柄一覧・OHLC ローソク足/折れ線・FX 公表値/遊び用価格/出所免責 3 行分離・保有＆配当プレビュー・予約/指値 1.0x 行＆取消・NEWS 板＆通知 ON/OFF トグル・`/kabu classic` 維持）、右上石造り＋羊皮紙 NEWS 速報トースト（非 Mod 二重通知抑止・Raid/カットイン回避）、`/menu` スロット 51「市場NEWS板」直通を実装完了（単体 362/362・`BOT_HITS=0`/`JIJ_BOT_HITS=0`・Patrol R3 PASS `P0/P1/P2=0`・実クライアント OpenGL 2 連続 8/8・独立 Visual QA R2/R3 全 8 枚 PASS・非 Mod 回帰 5/5 PASS）。
    - **`B-166`（リアルタイム壁掛け株価ボード）**: サーバー側 `GlowItemFrame`＋カスタム `MapRenderer`＋非同期 Java2D/RGB555 240 色量子化による全 5 サイズ（`1×1` / `2×2` / `4×4` / `6×2` / `2×6`・バニラ＆Companion 共通表示・非ネオン石枠＋木目＋羊皮紙・全サイズ為替コンプライアンス 4 要件＆株「架空」表記）、SQLite `v2→v3` 無損失自動移行（`market_boards`・ロールバック時は移行前 DB 退避復元が必要）、100% SINK 購入（`/kabu board buy/set/list/remove`・`COMMIT_UNKNOWN` べき等リプレイ＆返金検証）＆管理付与、右クリック取引/Shift+右銘柄切替/Shift+左回収、Fail-Closed 保護（壁破壊/爆発/ピストン/モブ/`BlockMultiPlace`・`EntitiesLoadEvent` 非重複・未読込遠隔撤去の同期ロード清掃＆孤立ドロップ 0 防御）を完了（単体 113/113・Patrol R3 PASS `P0/P1=0`・Visual QA 全 8 枚 PASS・`slot-2` ライブ 2 連続＋実再起動復元＋回帰 `b155`/`b154` 全 PASS `fuguVia=0`）。
    - **`B-179`（FuguMarket 完結編：株主優待・筆頭株主＆投資家番付・定期決算発表＆特別配当）**: `fugu-market` 単独で SQLite `v3→v4` 無損失自動移行（移行前 `VACUUM INTO` 自動退避 `backups/market-pre-v4-from-v*-*.db`・`market_perk_claims`・`market_earnings_history`）、架空 8 社ゼロインフレ株主優待（`/kabu perk`・GUI 枠 `45`・`min(元本,評価額)`＋12h 継続保有・一般 3k/大株主 15k・筆頭自動 Tier 2 昇格・`INSERT OR IGNORE` 1 日 1 回・`fugu_raid*` 発動不可＆リログ/再起動貫通の自動剥奪）、筆頭株主＆投資家番付（`/kabu rank`・GUI 枠 `46`・4×4/6×2 ボード反映・2s キャッシュ）、定期決算発表＆企業イベント（`/kabu earnings`・GUI 枠 `52`・8 社ローテ 2 段階演出・全 9 通り EV < 往復手数料 100 bps 校正・`#E-` 特別配当＆上限 300 コイン・為替 4 要件非侵害）を完了（単体 123/123・Patrol R1〜R3 PASS `P0/P1=0`・Visual QA PASS `P0/P1=0`・`slot-2` `b179-market-finale` 2 連続 5/5＆回帰 `b166`/`b155` 全 PASS `fuguVia=0`）。
- **レイド系（`B-149` Fugu Raid Reborn・`B-159` ダンジョン建築＆Display Entity 豪華刷新・`B-173` Tier 4 深淵＆遭遇・新戦術拡張 全 CLOSED PASS）**:
  - **`B-149`**: `fugu-raid`＋周辺 5 モジュールで多階層ハクスラ脱出ダンジョンへ全面刷新（T1〜T3、可変天井高 5/6/7/9m、20×20×9 ボスアリーナ、専用リフト盤、役割モブ＆固有ボス 3 体・仮想 HP スケール、15s 抽出防衛＆15s ダウン救助、P4 自前装備 100% 保護、高額 SINK 入場＆CD、鑑定アーティファクト 20 種＆闇市ザン査定、ボス封印書→`fugu-combat` 開封、`/menu` slot 50、Companion Raid HUD `FRH1` v1）。
  - **`B-159`**: `fugu-raid` 単独で全 39 部屋建築刷新（ドアアーチ＆門柱・高天井コーベル/交差梁/吊りシャンデリア・3 テーマ別経年劣化床＆壁レリーフ・エレベーター 4 本鎖シャフト・脱出キャノピー・3 テーマ完全 4 回対称ボスアリーナ＆深夜固定 `18_000L`・入口向き/`pitch=-12°`・黄色太字衝撃波警告）＋`BlockDisplay`/`ItemDisplay`/`TextDisplay` 立体装飾システム（上限 `<=320`・PDC＆`setPersistent(false)`・チャンクチケット＆`EntitiesLoadEvent`・10t 補間回転/浮遊・宝箱/ギミックライブ視覚演出・3 テーマ環境粒子＆音）を実装完了（単体 47 スイート 396/396・202,176 部屋網羅・`main` マージ `39ae7ee` 後回帰 PASS・独立パトロール R2/R2.6 PASS・2-Bot `b149-raid-reborn` 2 連続 `displays=84/84`＋3 階層ツアー PASS・実クライアント OpenGL `raid-reborn` 2 連続＆独立 Visual QA R3 PASS `P0:0/P1:0`・全 23 枚 `sky_px=0`）。
  - **`B-173`**: `fugu-raid` 単独で `Tier 4 深淵`（4F `ABYSS_SANCTUM` 13 種＋`VAULT_FORGE_SECONDARY_EXIT`＝全 53 テンプレート・274,752 部屋網羅・30m・入場 ¥35k・CD 45m・Tier 5 深淵遺物 5 種 ¥22k〜¥38k・2〜3 変異・FRH1/闇市ザン完全互換）、第 4 ボス「ヴォイド・ソヴリン」（仮想 HP 13,000・虚空テレポ斬り/重力引き寄せパルス/Phase 2 水晶柱 2 本 50% DR→5s 1.45x ブレイク窓＋護衛 2 体・封印書 2 冊）、全 Tier 遭遇 3 種（迷宮の行商人 27 枠 GUI・呪いの黄金箱 65% 大当たり/35% ミミック・脅威度 `>=60%` 深層ハンター +20% 倍率＆鍵）、新変異 4 種（計 8 種）、新戦術 3 種（`smoke_bomb`/`sonar_compass`/`revive_syringe` 計 5 種）、パーティ MVP（`RaidMvpTracker`）＆4-Tier ロビー GUI（slots `10,12,14,16`・`NETHER_STAR`）＆`RaidStatsStore` v1 互換を実装完了（単体 50 スイート 407/407 PASS・独立パトロール R3 `P0/P1/P2=0`・`slot-3` `b173-raid-abyss-events` 2 連続 5/5＆`slot-2` `b149-raid-reborn` 回帰 PASS・実クライアント OpenGL `raid-reborn` 2 連続 8/8 PASS・独立マルチモーダル Visual QA R3 全 11 枚 PASS `P0:0/P1:0`）。
- **2048LV エンチャント基盤（Wave 1 `B-150`・Wave 2 `B-153`・Wave 3A `B-156`・Wave 3B `B-158` 全 CLOSED PASS・完結）**:
  - **`B-150`（Wave 1）**: 全 7 モジュールで P0 緊急止血を完了（両手合算 `main+off`・安全上限＋`config-version: 2`・再入ガード・金床 >255 継承＆`<=39Lv` 緩和・2×2 修理・設置/Infinity/呪い・`/auction info`・SignShop 2 クリック確認）。単体 345/345・実機 2 連続 PASS。
  - **`B-153`（Wave 2）**: `fugu-enchant-bridge`＋`fugu-gacha` で Lv2048 実効果修復（Quick Charge 正式 API＆実経過ティック追跡・Flame・Depth Strider/Swift Sneak/Respiration・剣 Looting・Mending・Fire Protection・Protection VOID/KILL 貫通・純粋液体＆粉雪バケツ Infinity・`VanillaFortuneBlocks`）、`ENCHANTED_BOOK`（`EnchantmentStorageMeta`）全面対応（未適用本オフハンド悪用遮断）、Paper 26.2 第 43 エンチャ `LUNGE`（推進力 `<=5.0`・空腹 `<=12.0`）、`config-version: 3` 自動移行、`fugu-gacha` 個別 PDC＆本対応＆釣り幸運 `main+off+consumed` 合算を完了（単体 287/287＋`core-plugin` 82 PASS・独立パトロール A/B R2 PASS・`slot-2` 実機 2 連続＋Wave 1 回帰 PASS）。
  - **`B-156`（Wave 3A）**: 9 モジュール（`contracts`/`core-api`/`core-plugin`/`enchant-bridge`/`crafting`/`bags`/`player-ux`/`trade`/`sign-shop`）で共通純 Java 契約 `EnchantBridgeContract`＆SPI（`EnchantBridgeQuery`/`BagCurseSpi`）導入＋`FuguCore`↔`FuguEnchantBridge` 循環依存解消、非破壊 Lore マージ（`insertion` マーカー＋`CraftListener` 誤スタンプ修正）、`EnchantLoadoutCatalog`/`EnchantStatLore`/`CombatEnchantListener` 整合、`FuguBag` 呪い預入/回収/金床/エンチャ台封鎖＆死亡時 `bags.yml` 孤児ゼロ化、`DeathKeepGui` Lore 保持＆空スロット NPE 修正、`PetGear` Lv2048/消滅呪い保護、`/trade` 束縛拒否＆呪い/高Lv 警告、`PlacedEnchantSnapshotListener` 非同期原子 YAML 永続化＆リーク修正を完了（単体 505/505・独立パトロール A/B R2 `P0/P1/P2=0`・`slot-2` 実機 `b154-enchant-wave3a` 2 連続 6/6＋Wave 1/2 回帰全 PASS）。
  - **`B-158`（Wave 3B・最終波）**: 7 モジュール（`contracts`/`core-plugin`/`villager-bridge`/`minion-bridge`/`combat`/`companion-client`/`companion-fabric`）で村人転売ループ封鎖（数量×エンチャント査定・エンチャント 100% 購入下限・`fugu:trader_bought` 二重防御・`item_trade_log` 非汚染・呪い売却全経路遮断・Minion `fugu_raid:*` 保護）、`/fugu claim` `"count":1` 消失修正＆納品完了ごと一意 nonce 化＆`[item_b64 omitted]`、Shop UI V2 SELL セッション/スロット保護＆`enchantSummary`/`cursed` 表示、`fugu-combat` 呪い/保護品分解禁止・非破壊 Lore・訓練かかし呪い拒否＆エンチャントスナップショット往復・`*_SPEAR` 正式対応、`fugu-companion-*` 未スタンプ Lv>255 ツールチップ修復＆オーバーレイ呪い赤字・幅クランプ・優先ピン留めを完了（単体 648 件 0 失敗・`BOT_HITS=0`・独立パトロール A 班 R3/B 班 R2 `P0/P1/P2=0`・`slot-2` `b158-enchant-wave3b` 2 連続 5/5＆回帰 2 本全 PASS）。
- **税制抜本改定・国庫可視化＆ゼロインフレ 1-C 還元・看板店ワンタッチ出店＆デュアル売買（`B-180` CLOSED PASS・`main` 統合済み）**:
  - `fugu-jobs-bridge` で Jobs 日次累進税を `0〜15,000: 0% / 15,000超〜50,000: 5% / 50,000超: 10%`（旧 20% 廃止・50/50 国庫/焼却・`config-version: 2` 自動移行）へ緩和し、`/tax`・`/treasury` でのライブ国庫残高・目標進捗ゲージ・サーバー税率可視化とゼロインフレ選択式還元（`dividend` 均等配当・`boost` 国庫原資 Jobs キャッシュバック・`grant` イベント還元・`burn` デフレ焼却・`auto` 既定 OFF）を実装。`fugu-trade` で `/trade` を 0% 非課税化（`config-version: 2` 旧 2% 自動移行＆GUI 0% 表示）。`fugu-sign-shop` で 27 枠ワンタッチ出店 GUI（`Shift+左クリック` / `/fugushop create`）・マイ看板店管理 GUI（2 クリック削除・未ロード清掃）・`/fugushop gui` 遠隔売買 ×1/×16（現地・遠隔一律 2%・高リスク確認・`/fugu claim` 郵便フォールバック・Bait-and-Switch 防止・`cachedStock` 永続化）を実装し、`fugu-command-hub`（`/kasegi`/`/menu`）とドキュメントを統一更新（単体 195/195・独立パトロール全班 R3 PASS `P0:0/P1:0`・実 Paper ライブ 4 本全 PASS `fuguVia=0`・実クライアント OpenGL 5 カット＆Visual QA R2 PASS）。
- **経済つなぎ込み＆P2P売買刷新（`B-174` CLOSED PASS・`main` 統合済み）**:
  - `fugu-villager-bridge` に `B-160` クラフト付加効果 v2 の闇市ザン査定加算＆全 58 レシピ×交渉 0〜10% 転売封鎖（`0/400/1000/2000/4000` bps・原料 `10600` bps 下限・Oracle 非汚染・ShopCompanionBridge 連携）、`fugu-auction` に SQLite WAL v2 `SETTLING` ステートマシン常設オークションハウス＆54 枠 GUI＆双方向通信 `FAH1`/`FAA1` v1（旧ライブオークション 100% 互換）、`fugu-sign-shop` にオフライン売上ログイン通知・`/fugushop sales`・`/fugushop gui` 54 枠ブラウザー GUI を実装（単体 211/211・独立パトロール全 3 モジュール PASS・`slot-3` ライブ 3 シナリオ全 PASS `fuguVia=0`）。
- **ガチャ刷新コア＆カジノ統合導線・オークション＆ガチャ専用 Companion UI（`B-175`・`B-177` CLOSED PASS・`main` 統合済み）**:
  - **`B-175`（サーバーコア）**: `fugu-gacha` で `/gacha` 下段を `/casino` VIP ラウンジ＆`/gacha open10` へ統一、最大 10 連チケット開封（天井・無料+1 連対応）、演出ティア＆昇格判定、双方向 Companion 通信 `FGC1`/`FGK1` v1・`/gacha classic` を実装（単体 152/152・Patrol R2 PASS・`slot-3` `b175-gacha-reborn-core` 6/6＆`casino-limits` 7/7 PASS `fuguVia=0`）。`fugu-command-hub` `/kasegi` 稼ぎ方ガイドも最新化済み。
  - **`B-177`（Companion 専用石造り UI）**: `fugu-companion-client` / `fugu-companion-fabric` に `FuguAuctionScreen`（`FAH1`/`FAA1` v1・3 タブ・4×3 日本語棚・右詳細インスペクタ・2 クリック即決・出品フォーム・取引履歴）および `FuguGachaScreen`（`FGC1`/`FGK1` v1・11 レアリティ棚・90 連天井・16 コマ減速回転リール＆昇格演出・不透明プラーク＆粒子除外帯・5×2 10 連ギャラリー・`F9` 低モーション＆`SPACE` 即表示）を実装（`main` 統合後 85 スイート 378/378 PASS・`BOT_HITS=0`/`JIJ_BOT_HITS=0`・Code Patrol R2 PASS `P0=0/P1=0`・実クライアント OpenGL `auction-gacha-ui` 2 連続 8/8 PASS・独立 Visual QA R3 全 8 枚 PASS `P0=0/P1=0`・統合 `FuguCompanion-0.1.6-S9.jar` ローカル mods 配備済み）。
- **カジノ全面刷新 Phase 1〜2 完結（`B-167`・`B-170` Fugu Casino Reborn 全 CLOSED PASS）**:
  - **`B-167`（サーバーコア）**: `fugu-gacha`＋`fugu-command-hub` で統一 `/casino` ハブ＆`/menu` スロット 52「カジノラウンジ」、SQLite WAL（`casino.db`）永続戦績・3連勝 FEVER・無インフレ共有プログレッシブ JACKPOT（敗北没収 10% 積立）、新ゲーム **Crash**（97% RTP `1x〜50x`・自動利確・飛行中クラッシュ点非漏洩）＆**Neon Roulette**（欧州 37 ポケット 97.3% RTP）、**VIP Blackjack** サレンダー＆100〜10k 統一、**Neon Slot** Companion 直接スピン＆JP 連動、**Coinflip** ソロ 1.96x（98% RTP）＆PvP 維持、双方向通信 `fugu:casino_s2c`（`FCG1` v1）/ `fugu:casino_c2s`（`FCK1` v1）を完了（単体全 PASS・Patrol R2 0 BLOCKER/0 WARN・`slot-2` 実機 `b167-casino-reborn-core` 6/6＆`casino-limits` 8/8 全 PASS）。
  - **`B-170`（ドーパミン特化 Companion UI）**: カジノ限定デザイン例外でミッドナイトベルベット×24K ゴールド×ネオンシアン/マゼンタ/エメラルドの VIP ラウンジ UI（`FuguCasinoScreen`＋`CasinoJuiceEngine` 160 粒子/シェイク/ロールアップ/バナー＋全 5 ゲーム専用 2D アニメステージ＋`F9` `reduceMotion` 準拠＋`旧UI` 切替）を実装完了（単体＆`main` 統合ビルド PASS・`BOT_HITS=0`/`JIJ_BOT_HITS=0`・Patrol R2 PASS 0 BLOCKER・実クライアント OpenGL 2 連続 PASS・独立 Visual QA R2 全 8 枚 PASS `P0/P1/P2=0`・ローカル mods 配置済み）。Web サイト（`Platform`/`knt5.com`）と本番 `26.2 - コピー` は未変更維持。
- **クラフト付加効果 v2（`B-160` CLOSED PASS）**:
  - `fugu-crafting` 単独で新 6 種アフィックス追加（`health` / `defense` 上限 20% / `knockback` / `haste` / `crit` 1.35 倍・矢 PDC / `reach` 計 12 種、頭・胴 1 枠問題解消、既存 PDC/属性完全互換＆ネザライト強化時既定属性再同期）、2 モード 100% SINK リロール（全体・レア維持、段階値上がり、Epic/Legendary 2 クリック確認、排他・スナップショット再検証・全額自動返金、`affix_rerolls` 全加工引き継ぎ）、`/craftlevel` 54 枠 `/menu` 準拠 GUI（進捗バー・12 種図鑑・確率表・リロール台・チャット互換）、高レア音/粒子演出を完了（単体 82/82・独立パトロール R2 PASS `P0/P1=0`・`slot-2` `craft-affix` 2 連続 16/16 PASS）。他セッション競合回避のため分離したポッケ買取連携（`fugu-villager-bridge`）と槍/銅対応（`fugu-combat`）は Phase 2 候補。
- **ペット総合刷新＆背中アクセサリ 3D・水槽タンク刷新（`B-169`・`B-183` 全 CLOSED PASS・`main` 統合済み）**:
  - **`B-183`（3 モジュール：`fugu-player-ux` / `fugu-companion-client` / `fugu-companion-fabric`）**: ペット背中リュックを Fortnite シーズン 6「ボーンジー」風キャリー＆水槽タンクへ全面刷新（1-A ハイブリッド描画：`fugu:pet_back_s2c` `FPB1` v1 同期＋`PlayerModel.body` 追従 144 FPS 3D `PetBackAccessoryLayer`・5 キャリー〔ボーンジー木箱/銅フレーム水槽タンク/編みカゴ/止まり木ケージ/妖精ランタン〕・全 7 種アニメ付きチビペット・ローカル重複実体 O(1) 抑止＋バニラ向け縮小＆非永続 Display キャリーフォールバック）。第 7 契約ペット「熱帯魚（`TROPICAL_FISH`・パッシブ『アクアの癒し』・体色/模様完全保持）」を追加し全 7 種でリュック解禁（2-A）、収納中は無敵＋水生乾燥保護＆解除/死亡/ログアウト/TP 時の完全復元（3-A）を実装（`main` 統合後 3 モジュール単体 448/448 PASS・`BOT_HITS=0`/`JIJ_BOT_HITS=0`・独立パトロール A/B 班 R2 `P0/P1/P2=0` PASS・`slot-2` 実クライアント OpenGL `pet-backpacks` 2 連続 PASS＋`pet-ui` 回帰 PASS・独立 Visual QA 全 6 枚 PASS・統合 `FuguCompanion-0.1.6-S9.jar` ローカル mods 配置＆KantaLab ライブ反映済み）。
  - **`B-169`（4 モジュール：`fugu-player-ux` / `fugu-combat` / `fugu-companion-client` / `fugu-companion-fabric`）**: 魂保管（Soul Sanctuary・`pets.yml` 原子的永続化・死亡時ドロップ0）＋新素材「魂の結晶」（PDC `fuguplayerux:pet_revive_shard=1`・通常3〜8%/ボス級100%ドロップ・CD30s完全蘇生・無料装備回収・手放し）、主力相棒型 RPG 絆 Lv1〜20（HP+150%/攻撃+100%/速度+20%・おやつCD60s）＋6種族パッシブ（狼/猫/狐/オウム/アレイ/ウーパー・Lv5/10/15/20 Rank1〜4）＋行動4モード、`B-160` 付加効果完全連動＆メイス・槍対応、アレイ/ウーパー契約（上限12・呼び寄せCD15s・`/mirror`/`/rtp` 16m同行）、狼の口武器 `ItemDisplay`＋背中リュック（抱っこ排他・Shift+F解除）、`fugu-combat` `PetTargetGuard` 誤爆完全封鎖、Companion 石造り `442×256` `/pet` 端末（`FPT1`/`FPA1`/`FPH1` v1・4タブ・1.0x日本語・日本語装備名・4段マイルストーン・WCAG AA >=4.5:1）＋左上ミニHUD＋非Mod 54/27枠 GUI（`companion-required: false`維持）を完了（単体 471/471・`BOT_HITS=0`・独立パトロール Server/Client R2 PASS・`slot-3` 2-Bot 2連続＆実クライアント OpenGL 2連続 PASS・独立 Visual QA R2 全7枚 PASS `P0:0/P1:0`・統合 MOD JAR ローカル配置済み）。
- **モブ・ボス報酬刷新＆バスターズ式「コマバトル」60fps Companion UI（`B-162` Wave 1〜2 ＆ `B-162B` 全 CLOSED PASS・`main` 統合済み）**:
  - **`B-162` Wave 1（`fugu-mob-bridge`＋`fugu-rpg`）**: 54 枠 `/menu` 準拠チェスト GUI の共通コマバトルエンジン（`KomaBattleService` SPI・20s 希望選択＆希望者ヘッド縦積み・全員選択 3s 短縮・重複枠 3×7 衝突決戦・敗者再選択 10s＋慰労 `+50コイン/証+1`・ソロ 3 択・人数ボーナス最大 2 大当たり・MVP `1.25x`・10 名超ページング・Base64 `koma-pending.yml` ゼロロスト永続化・`/loot`）、4 ティア専用イカれ装備 `CrazyGearCatalog`（2048LV PDC・`fugu:gacha_prize=1`・呪いゼロ・`HIDE_ENCHANTS`）、イカれ単体チケ 15%＆専用装備 2%（Looting 非増殖）、4〜7 体パック全滅ミニコマバトル、RGB モブ（`0.0001%`・100m 気配・複数人全員確定 `かんたもりもり ×1`＋コマバトル）、協力ハントボス基礎コイン `300〜500`・ハズレ 35% 撤廃・MVP 証 `+2`・3s 自動オープンを完了。
  - **`B-162B`（Companion 60fps 2D 物理回転 UI ＆ `B-162` Wave 2 `fugu-combat`）**: 双方向通信 `fugu:koma_s2c`（`FKM1` v1）/ `fugu:koma_c2s`（`FKA1` v1）、決定論 60fps 2D 物理エンジン `KomaPhysicsEngine`（最小外縁離間 `0.44f`・12 点先細りリボントレイル・38〜46 火花・2 重衝撃波＋スターバースト・段階的場外脱落・外周 72 紙吹雪・`reduceMotion` 準拠）、`/menu` 準拠石造り＆ダークオーク/トウヒ木目スタジアム `FuguKomaBattleScreen`（全 1.0x 整数フォント・WCAG AA バッジ・15.5px 八角ブレードコマ・非重畳 96px ネームプレート・`/loot classic`＆「旧GUI」非 Mod 互換、`companion-required: false` 維持）、および **`B-162` Wave 2（`fugu-combat`）**（イカれモブ基礎コイン `30〜60`・狩人の証 `+1` 確定・スキル `18%`/天井 `12`・協力ハントボス BOSS 枠スキル `100%` 確定＆蓄積済みイカれ天井温存）を完結（単体 659/659・`main` 統合後 673/673・`BOT_HITS=0`/`JIJ_BOT_HITS=0`・Code Patrol R2 `P0/P1/P2=0`・実クライアント OpenGL 2 連続 6 枚＆Visual QA R2 PASS `P0=0/P1=0`・2-Bot `b162-mob-koma-battle` 2 連続 7/7 PASS・統合 `FuguCompanion-0.1.6-S9.jar` ローカル mods 配置済み）。
- **Discord チャット基盤＆動的サーバー絵文字（`B-168` Wave 1〜2 全 CLOSED PASS・`main` 統合済み）**:
  - **`B-168` Wave 1（`fugu-discord-hub` 単独）**: D-068 JDA `username` 自動解決＆`AsyncChatEvent.renderer` 非破壊化、D-067 通知音（実 Discord→MC 含む・メインスレッド化・`chatsound-prefs.tsv` Windows 耐性原子的保存・Wave 2+ Companion 切替）、DiscordSRV 受信の観測/絵文字変換分離＆`Component.replaceText` 非破壊書き換え（1.30.5 事前 `:name:` 化復元・日本語非細断・重複排除）、サーバー絵文字カタログ（ID 正本・ロール制限・衝突別名・`:x:`/`:v:` 修正・`fugu_emoji:` insertion・`FDE1` v1 同期・`/emoji search`/`list`）、非同期ログ＆会話まとめ（`SummaryIo` Windows `AccessDeniedException` リトライ・`link-required` リログ回避封鎖＆遅延 attach 再評価・日本語統一）を完了（単体 22 スイート 121/121・独立パトロール R2〜R4 PASS `P0/P1/P2=0`・実機全 5 シナリオ 28/28 ステップ PASS・`FuguDiscordHub` エラー 0 件）。
  - **`B-168` Wave 2（`fugu-media-gateway` / `fugu-media-bridge` / `fugu-companion-client` / `fugu-companion-fabric`＋`fugu-discord-hub` カタログ同期）**: MediaGateway 許可制絵文字プロキシ（`/v1/emoji/catalog`・`/v1/emoji/{id}?anim=0|1`・64×64 PNG/`AnimPng` <=15 FPS/32F・64MB LRU・`ETag`/304・`GifPreview` フレーム境界検証・`PREVIEW_GATE` 先判定）、MediaBridge 自己エコー防止修復・DiscordSRV 定期再購読・`complete→discord` 競合解消・非同期カタログ同期、Companion `FDE1` 受信・4 スレッド並列取得（GPU 256 件 / ディスク 32MB LRU）・チャット内インライン静画/動画描画（`TranslatableContents` 再帰走査・ホバー `:alias:`・フォールバック）・純正石 UI v2 絵文字ピッカー（6 列整列・検索・最近枠）＆`:name:` 補完・チャット開放時左下 HUD 退避・D-067 `chat_sound` 実再生・`InlineThumbs` `TOKEN_REPLAY`/遅延 offer 修正を完了（5 モジュール 479/479・`main` 統合後 7 モジュール 689/689 PASS・`BOT_HITS=0`/`JIJ_BOT_HITS=0`/`COMPANION_HITS=0`・独立パトロール Server R2 / Client R2・R3 / マージ差分監査すべて `P0/P1/P2=0` PASS・実クライアント OpenGL `discord-emoji` 2 連続 6/6 PASS・独立 Visual QA R2 全 6 枚 PASS `P0/P1=0`・最新統合 `FuguCompanion-0.1.6-S9.jar` を `%APPDATA%\.minecraft\mods` へ配置済み）。
- **FuguJukebox（`B-165`・`B-178` CLOSED PASS・`main` 統合済み・42 モジュール化）**:
  - **`B-165`（6 モジュール：`fugu-jukebox-core` / `fugu-jukebox` / `fugu-media-gateway` / `fugu-media-bridge` / `fugu-companion-client` / `fugu-companion-fabric`）**: `b130-b132-complete`（`quiet-wolf`）から `FuguJukebox`（設置/背負い再生・Exactly-Once `JukeboxRegistry`・Header-only HMAC トークン・HTTP Range・`SafeEgressProxy` SSRF 遮断・Mob ヘドバン・バニラレコード割り込み・非 MOD 54 枠代替 GUI）を最新 `main` へクリーン移植（`settings.gradle.kts` 40→42 モジュール化、`stage-prod-26.2.ps1` `-StageNext`/`-StageS9` 統合）。`MINECRAFT-UI-DESIGN-SYSTEM.md` v2（`442×256` 2 コンテナ石パネル＋クリエイティブ 4 タブ＋非ネオン）へ全面刷新し、他プレイヤー同期聴取（Listen Along：全ワールド無制限・48m 以内 3D/超＆異ワールド 2D 自動切替・`allowSyncListen` 既定 ON・即時解除トースト・`>300ms` ドリフト再同期・最大 4 ホップ解決）を新設（単体 6 モジュール `main` 統合後 532/532 PASS・`BOT_HITS=0`/`JIJ_BOT_HITS=0`、2-Bot `b165-jukebox-sync` 11/11×2 PASS、実クライアント `jukebox-v2` 14 カット 15/15×2 PASS、Visual QA R3 無条件 GO `P0/P1/P2=0`、Final Patrol R3 GO `P0/P1=0` — [検証レポート](audits/2026-12-06-B-165-verification.md) / [14カットギャラリー](audits/2026-12-06-B-165-evidence-shots/real-client-jukebox-v2/gallery.html)）。
  - **`B-178`（4 モジュール：`fugu-jukebox` / `fugu-command-hub` / `fugu-companion-client` / `fugu-companion-fabric`）**: `FuguJukebox × /menu` フル導線を実装 — `JukeboxHubPanelBridge` 定数プール隔離＋`JukeboxHubPanelProvider`（`jukebox_sync` 同期聴取インラインパネル＋1 クリック同期、`op_jukebox` fail-closed OP 管理パネル）、`/jb ui [library|album|eq|sync]` タブ指定オープン、`/menu` カタログ `jukebox_ui` 文言刷新＋`jukebox_sync`（`keepOpen=true`）新設（全 79 項目）、`JukeboxSettingsScreen` 左ドック上端の `← メニュー` 等倍石ボタンによる `/menu` ワンクリック往復を実装（`main` 統合後 4 モジュール単体 432/432 PASS〔`jukebox` 65 / `hub` 65 / `client` 251 / `fabric` フィルタ 51・ブランチ全 123 PASS〕、`API_HITS=0`/`BOT_HITS=0`/`JIJ_BOT_HITS=0`、実クライアント 2 プレイヤー OpenGL `jukebox-menu` 5 カット 2 連続 6/6 PASS、独立 Patrol R1〜R3 GO `P0/P1/P2=0`、Visual QA R2 UNCONDITIONAL GO — [検証レポート](audits/2026-12-06-B-178-verification.md) / [5カットギャラリー](audits/2026-12-06-B-178-evidence-shots/real-client-jukebox-menu/gallery.html)）。**最終実機目視はユーザー承認待ち**。
- **並列開発・検証基盤（`T-PARALLEL-COORD` CLOSED PASS）**:
  - worktree 別 `fugu-build` 自動分離、`distribution/artifacts` 自動リンク、`fugu-coord.ps1` 予約キュー、検証 3 スロット体制を確立し、実 Paper 2 台同時稼働 2/2 PASS。
- **メディア・外部速度の結論（`B-095`〜`B-099` CLOSED）**:
  - `Minecraft.getCurrentServer().ip` が loopback（`127.0.0.1` / `localhost` / `::1`）時のみ `127.0.0.1:8787` へ短絡し、失敗時は公開 Asia URL `http://practically-terrier.tun.ply.gg:58136` へフォールバック。
  - **外部プレイヤーは公開 URL 経由のためローカルと同じ速さにはならない**（2MB 圧縮と `[画像]` 即時行で実用済み）。

---

## 2. 現行環境と確認済み／未確認

- **本番サーバー**: `C:\Users\12100f\Desktop\26.2 - コピー`（25565 / playit `atoms-buy.tun.ply.gg`）。
  - **完全未変更**。`B-092` 本番配備はその会話でのユーザーの明示 OK 待ち（`companion-required=false` 維持）。
- **検証 3 スロット**（Paper `26.2-87` / JDK `C:\fugu-work\tools\jdk-25` / Gradle `C:\gradle-home-fugu` / Gateway `127.0.0.1:8787`）:
  - `slot-1`: `C:\Users\12100f\Desktop\26.2`（1123 / RCON 25575 / 補助 8165-8167、`priority=9` 人間確認用に温存）
  - `slot-2`: `%LOCALAPPDATA%\fugu-verify\slot-2`（1124 / RCON 25576 / 補助 8265-8267、`priority=1` AI 第 1 候補）
  - `slot-3`: `%LOCALAPPDATA%\fugu-verify\slot-3`（1125 / RCON 25577 / 補助 8365-8367、`priority=2` AI 第 2 候補）
- **Companion**: `FuguCompanion-0.1.6-S9.jar`（検証環境＆`%APPDATA%\.minecraft\mods\` 配置済み、`src/clientBot/` 隔離で本番 JAR 混入 0 件）。
  - `distribution/client-installer/pins.json` はその会話の明示 OK まで触らない。
- **確認済み／未確認**:
  - 自動単体テスト・2-Bot・実クライアント Bot・独立パトロール・目視 Visual QA まで全通過。
  - **ユーザー帰宅後の実機手触り確認待ち**: [USER-REAL-CLIENT-TEST-CHECKLIST.md](ops/USER-REAL-CLIENT-TEST-CHECKLIST.md)（および `B-145`〜`B-151` 商人 3D・`B-149`/`B-159`/`B-173` Fugu Raid Reborn＆Tier 4 深淵・`B-165`/`B-178` FuguJukebox × `/menu`・`B-168` Discord 動的絵文字＆チャット通知音の実機手触り・最終承認確認）。

---

## 3. もうやらなくていいこと（確定済み・再設計不要）

- **`fugu-server-shop` の復活**: `B-142` で `fugu-villager-bridge` へ完全統合し廃止済み。戻さない。
- **`B-110` 撤去済み Hunt 経路**: 全オンライン seed・別ワールド強制 TP・30 秒在席報酬・Mythic 経路・22:00 自動開始は削除済み。
- **`B-120` 撤去済み専用ボス案**: 2 フェーズ・ボスバー・40×40 アリーナは撤去。自然湧きイカれモブ＋参加者分配で確定。
- **`B-095`〜`B-099` 確定済みメディア仕様**: 公開 URL 通知・サムネ 200×72 px・12 引数 `blit` 全体プレビュー・loopback 短絡＆公開 URL フォールバック・Asia トンネル・2MB 圧縮は確定済み。
- **`B-131`〜`B-136` / `B-140`〜`B-145` の確定済み基盤**: PoE 3 ツリー・解放/装備分離・SINK 統一・国庫分離・epoch 管理・`rollback-26.2.ps1` は再設計しない。

---

## 4. 触ってはいけないもの／保護ルール

- **本番環境保護**: `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway・playit 設定は、**その会話でユーザーが明示 OK したときだけ**触る。
- **本番プレイヤーデータ保護**: **本番の**プレイヤー DB、`playerdata`、`bags.yml` をコピー・上書き・移行しない（検証スロット内のテストデータ操作は自由）。
- **秘密ファイル**: `secrets/`、`*.secret`、API キー（`typesafe-api-key.txt` / `kimi-api-key.txt` 等）、webhook URL、`ai-worker/` は **画面・ログ出力禁止＆git コミット禁止**（ローカル参照のみ許可）。
- **ボット＆人の OP 名保護**: ボットは `fugubot1`〜`fugubot3` 限定。人の OP 名 5 名（`kanntakun05` / `poterian0818` / `kantatest` / `sato` / `ttmhs417`）禁止。`offline-mode` は `127.0.0.1` 限定。
- **UAC（管理者昇格）絶対禁止**: ユーザー権限ツールで代替し、必須時のみ `NEEDS-ADMIN.md` へ記録して止まる。
- **危険技術制約**: `companion-required: false` 維持、`fugu-server-shop` 復活禁止、`B-092` 本番配備手順（明示 OK・`companion-required: false`・本番 `config.yml` 手動差分反映・`rollback-26.2.ps1` 確認・`/difficulty status` → `/difficulty setday <n>` → `-ApplyLevelledMobsRules`）。

---

## 5. 次に進める候補

- **`B-137`**: 戦闘拡張（各職 16 スキル＝全 96 スキル＆ボス/精英ドロップ拡張）
- **`B-092`**: 本番配備（ユーザー実機確認＋その会話での明示 OK 取得後）

---

## 6. 最小参照リンク

- 入口・正本: [AGENTS.md](../AGENTS.md) / [STATUS.md](STATUS.md) / [UI デザイン正本](design/MINECRAFT-UI-DESIGN-SYSTEM.md)
- 並列・検証・目視: [PARALLEL-SESSIONS.md](ops/PARALLEL-SESSIONS.md) / [LIVE-TEST.md](ops/LIVE-TEST.md) / [USER-REAL-CLIENT-TEST-CHECKLIST.md](ops/USER-REAL-CLIENT-TEST-CHECKLIST.md)
- 主な計画書: [B-178](batches/B-178-JUKEBOX-MENU-HUB-LINK.md) / [B-173](batches/B-173-RAID-ABYSS-EVENTS-AND-TACTICS.md) / [B-165](batches/B-165-JUKEBOX-MAIN-PORT-MC-UI-SYNC-LISTEN.md) / [B-162](batches/B-162-MOB-DROP-REWORK-AND-KOMA-BATTLE.md) / [B-158](batches/B-158-ENCHANT-2048-WAVE3B-COMBAT-COMPANION-VILLAGER.md) / [B-160](batches/B-160-CRAFT-AFFIX-V2-REROLL-GUI.md) / [B-155](batches/B-155-MARKET-PHASE2-SIGNALS-DIVIDENDS-LIMITS-NEWS.md) / [B-149](batches/B-149-RAID-REBORN.md) / [B-156](batches/B-156-ENCHANT-2048-WAVE3A-CONTRACTS-LORE-BAGS-UI.md) / [B-154](batches/B-154-MARKET-CORE-SQLITE-FX.md) / [B-153](batches/B-153-ENCHANT-2048-WAVE2-EFFECTS-BOOK-LUNGE-GACHA.md) / [B-152](batches/B-152-COMBAT-MOTION-AND-STUDIO-V2.md) / [B-136](batches/B-136-RUNE-TREE-SYSTEM.md) / [B-151](batches/B-151-TRADER-PHASE2-6MODELS-SARASHINA-AI.md) / [B-150](batches/B-150-ENCHANT-2048-WAVE1-STOPBLEED.md) / [B-148](batches/B-148-INVENTORY-UI-MC-STYLE-AND-TOGGLE.md) / [B-147](batches/B-147-SHOP-UI-PLAN-C-MENU-FAITHFUL.md) / [B-146](batches/B-146-MINECRAFT-UI-DESIGN-SYSTEM-AND-SHOP-REFINE.md) / [B-145](batches/B-145-SHOP-UI-AI-HAGGLE-TRADER-V2.md) / [B-144](batches/B-144-ECONOMY-WAVE4-DEPLOY-AND-FINAL-VERIFY.md) / [B-130](batches/B-130-MODULAR-RAID.md) / [B-092](batches/B-092-PROD-DEPLOY.md) / [T-PARALLEL-COORD](batches/T-PARALLEL-COORD.md)

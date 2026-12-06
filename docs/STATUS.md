# Fugu 実装ステータス（正本）

更新: 2026-12-06  
対象ランタイム: 本番 `C:\Users\12100f\Desktop\26.2 - コピー` / 検証 3 スロット `slot-1`（`C:\Users\12100f\Desktop\26.2`）・`slot-2`・`slot-3`（Paper `26.2-87`）

このファイルが **「いま何が終わっていて、次は何か」** の唯一の正本。  
- コンテキスト圧縮後・作業開始時の引き継ぎ: [NEXT-CONTEXT.md](NEXT-CONTEXT.md) / 運用ルール・環境・コマンド: [AGENTS.md](../AGENTS.md)
- 元ルートとの対応: [progress/ROUTE-VS-NOW.md](progress/ROUTE-VS-NOW.md) / S5〜S10 ゲート: [progress/S5-S10-IMPLEMENTATION.md](progress/S5-S10-IMPLEMENTATION.md)
- 計画書一覧: [batches/README.md](batches/README.md) / 並列運用ガイド: [ops/PARALLEL-SESSIONS.md](ops/PARALLEL-SESSIONS.md)
- 2026-11-07 以前の完了ログ・S0〜S10 詳細・8/10 以降の積み上げ: **[progress/STATUS-ARCHIVE-2026-08-11.md](progress/STATUS-ARCHIVE-2026-08-11.md)**

---

## スコープの読み方（混同しない）

| 区分 | 範囲・意味 | 状態（2026-12-06） |
|---|---|---|
| **S0〜S3 サーバー側仕上げ** | Paper / Core / 配布の薄い縦スライス（Fabric 必須・dual approval・完全 FSM なし） | **受入 PASS・片付け完了（2026-08-03）** → [アーカイブ](progress/STATUS-ARCHIVE-2026-08-11.md) |
| **D-022 フルマイルストーン** | `companion-required=true`・人 2 名承認・完全 maintenance FSM・verified cold backup | **未実装**（`companion-required=false` 維持：configuration-phase hello 未実装のため） |
| **S4 Discord Hub** | 必須リンク＋双方向テキスト・タブ表示・catch-up・通知音（D-067/068） | **LIVE PASS（2026-08-03〜09）**（検証テスト中は link 一時 off） |
| **S5 Jobs / AxMinions** | Jobs Reborn → Core SOURCE＋AxMinions（seller なし） | **CLOSED PASS（2026-08-08）** → [S5](progress/S5-JOBS-AXMINIONS.md) |
| **S6 Market / 看板店** | 自作看板店＋Oracle 購読＋株/為替 `/market`（Phase 1 `B-154` SQLite・実為替履歴＆締切約定・`EURUSD`・4B 数値改定 ＋ Phase 2 `B-155` 全 8 社テーマ＆セクター・日次配当・指値/逆指値・NEWS 板＆通知トグル ＋ Phase 3 `B-157` Companion 石造り証券端末 UI・右上速報トースト・`/menu` NEWS 直通） | **CLOSED PASS（2026-08-09〜12-06）** → [S6](progress/S6-MARKET.md) / [B-154](batches/B-154-MARKET-CORE-SQLITE-FX.md) / [B-155](batches/B-155-MARKET-PHASE2-SIGNALS-DIVIDENDS-LIMITS-NEWS.md) / [B-157](batches/B-157-MARKET-PHASE3-COMPANION-TERMINAL-TOAST-MENU.md) |
| **S7 Gacha / Casino** | 3 リールガチャ・宝箱/釣りチケ・Fugu Casino Reborn 完結（Phase 1 `B-167` 5大ゲーム・SQLite WAL・無インフレ JACKPOT・双方向通信 `FCG1`/`FCK1`・`/casino`＆`/menu` slot 52 ＋ Phase 2 `B-170` ドーパミン特化ラスベガス/バトロ風ネオンゴールド Companion UI） | **B-167 / B-170 全 CLOSED PASS（2026-12-06）** → [B-167](batches/B-167-CASINO-REBORN-CORE.md) / [B-170](batches/B-170-CASINO-REBORN-UI.md) |
| **S8 RPG / ハント** | 生涯 XP・職業スキル `/js1`/`/js2`・追いつき補正・協力ハント（`fugu-rpg`） | **LIVE PASS**（旧 `ATK01–11` は `B-132`/`B-136` で `fugu-combat` へ統合） |
| **S9 Media Gateway** | 外部 MediaGateway＋Companion 画像投稿/サムネ/プレビュー＋公開 URL フォールバック | **S9-0〜3 / B-095〜099 CLOSED** → [S9 手順](ops/S9-MEDIA-SMOKE.md) |
| **S10 AI Workers** | proposal-only 経済価格提案（2026-10-10 から TypeSafe `jev-1.13.0`） | **S10-0〜3 / B-058〜061 / B-141 CLOSED** → [S10 手順](ops/S10-AI-SMOKE.md) |
| **Combat Reborn（P1〜P6 + Motion/Studio V2）** | 6 職・48 スキル＆進化・96 モーション V2（`B-161`/`B-164` 疾風2 28F 2連X字切り返し刷新済み）・実機武器追従リボン＆新 4 粒子/4 軌跡・Web 3D Studio V2・肩越しカメラ・458 ノード 3 ツリー | **B-131〜B-136 / B-152 / B-161 / B-164 全 CLOSED PASS（2026-12-03〜06）** |
| **経済全体改修（Wave 0〜4 + UI V2/案C・全 9 商人 3D＆Sarashina AI）** | 経済緊急止血・国庫分離・`/shop` 統合（旧 `FuguServerShop` 廃止）・13 モジュール堅牢化・配備安全化・3D 交渉 UI・案C ショップ UI＆デザイン正本 v2・全 9 商人 v2 3D 統一＆Sarashina AI 切替 | **B-140〜B-147 / B-151 全 CLOSED PASS（2026-12-05）** |
| **2048LV エンチャント基盤改修（Wave 1〜3B 完結）** | P0 緊急止血・両手合算・金床 >255 継承・2×2 修理修正・取引保護（Wave 1）→ Lv2048 実効果修復・本・`lunge`・ガチャ PDC/釣り（Wave 2）→ 共通契約・非破壊 Lore・バッグ呪い・UI/取引・非同期永続化（Wave 3A）→ 村人転売封鎖・`/fugu claim`・Shop UI V2 SELL・Combat/Companion 整合（Wave 3B） | **Wave 1 (`B-150`)・Wave 2 (`B-153`)・Wave 3A (`B-156`)・Wave 3B (`B-158`) 全 CLOSED PASS（2026-12-05〜06）** |
| **レイド（Fugu Raid Reborn＋建築・Display 豪華刷新）** | `fugu-raid` 多階層ハクスラ脱出ダンジョン（`B-149` T1〜T3・3 固有ボス・仮想 HP・抽出防衛＆ダウン救助・闇市ザン査定・Companion Raid HUD `FRH1` v1 ＋ `B-159` 全 39 部屋建築刷新・3 テーマ別造形・Block/Item/Text Display 立体装飾＆10t 補間アニメ・宝箱/ギミック視覚演出＆深夜ダンジョン化） | **B-149 / B-159 全 CLOSED PASS（2026-12-06）** → [B-149](batches/B-149-RAID-REBORN.md) / [B-159](batches/B-159-RAID-DUNGEON-DECOR-AND-DISPLAY-OVERHAUL.md) |
| **並列開発＆予約キュー基盤** | worktree 別ビルド分離・3 スロット検証サーバー・`fugu-coord.ps1` 予約キュー | **T-PARALLEL-COORD CLOSED PASS（2026-12-05）** |
| **入口文書・OpenCode 運用刷新** | 入口 3 本（`AGENTS.md`/`NEXT-CONTEXT.md`/`STATUS.md`）統合、旧ルール整理・19 項目確定 | **T-DOCS-REFRESH / T-OPENCODE-RULES-RESET CLOSED PASS（2026-12-05）** |

> S0〜S10 各フェーズの詳細チェック表および 2026-08〜11-07 の個別ログは [progress/STATUS-ARCHIVE-2026-08-11.md](progress/STATUS-ARCHIVE-2026-08-11.md) に無損失で退避済み。

---

## いまここ（2026-12-06）

戦闘（`B-131`〜`B-136`・`B-152` モーション＆Web 3D Studio V2）、経済・全 9 商人 3D＆Sarashina AI・ショップ＆インベントリ純正 UI（`B-140`〜`B-148`・`B-151`）、レイド刷新＆ダンジョン建築・Display 豪華化（`B-149`・`B-159`）、**株式・為替市場 Phase 1〜3 完結（`B-154`・`B-155`・`B-157`）**、**2048LV エンチャント Wave 1〜3B 完結（`B-150`・`B-153`・`B-156`・`B-158`）**、並列開発基盤（`T-PARALLEL-COORD`）が検証環境で **CLOSED PASS**。本番 `26.2 - コピー` は完全に未変更（ユーザー実機手触り確認＆明示 OK 待ち）。

### 最新完了ライン（2026-11-07〜2026-12-06）

| 日付 | ID | 内容サマリー | 主な検証結果 | 資料 |
|---|---|---|---|---|
| 12-06 | **B-170** | **Fugu Casino Reborn Phase 2（ドーパミン特化ラスベガス/バトロ風ネオンゴールド Companion UI）**: ユーザー明示許可に基づくカジノ限定デザイン例外（通常画面は v2 石造り維持）。`fugu-companion-client` に `CasinoSnapshot`/`CasinoAction`/`CasinoProtocolCodec`（`fugu:casino_s2c` `FCG1` v1・`fugu:casino_c2s` `FCK1` v1）・`CasinoClientState`・`CasinoThemePalette`（ミッドナイトベルベット×24K ゴールド×ネオンシアン/マゼンタ/エメラルド）・`CasinoJuiceEngine`（最大 160 粒子 2D 重力バースト・減衰調和画面シェイク・配当ロールアップ・スプリング勝利バナー・`F9` `reduceMotion` 準拠）を実装。`fugu-companion-fabric` に `CasinoNetworking` とレスポンシブ `FuguCasinoScreen`（`360×230`〜`456×262`・追跡マーキー電球ヘッダー・脈動 JACKPOT ティッカー・🔥FEVER 虹色枠・左 6 タブドック＆日次枠ゲージ・全 5 ゲーム専用 2D アニメステージ〔Crash リアルタイム指数グラフ／Roulette 37 ポケット減速テープ＆フェルト／BJ 実トランプ札＆裏面／Slot 3 リール＋GOGO ペカランプ＋MC アイコン／Coinflip 3D コサイン回転コイン〕・共通チップデッキ・タブ切替バナー自動消去・`旧UI` 切替）＋`src/clientBot` 隔離 `CasinoUiBotScenario` を実装＆統合 `FuguCompanion-0.1.6-S9.jar` をローカル mods へ配置 | Gradle `--rerun-tasks`＆`main` 統合ビルド PASS（`BOT_HITS=0` / `JIJ_BOT_HITS=0`）、独立パトロール R2 PASS（0 BLOCKER）、実クライアント OpenGL `casino-reborn` 2 連続 PASS×2 ラウンド（各 8 枚・`fuguErrors=0`）、独立マルチモーダル Visual QA（`gemini-4-neon-medium` R2）**全 8 枚 PASS（P0:0/P1:0/P2:0・豆腐文字 0）** | [計画](batches/B-170-CASINO-REBORN-UI.md) / [検証](audits/2026-12-06-B-170-verification.md) / [Visual QA](audits/2026-12-06-B-170-visual-qa.md) |
| 12-06 | **B-159** | **レイドダンジョン建築・装飾・ギミック視覚演出＆Display Entity 豪華刷新（`fugu-raid` 単独）**: `RaidRoomArchitecture` 新設（全 39 テンプレート・全ドアアーチ＆門柱＆`ly=4` 要石・スタブリブ・高天井コーベル/交差梁/吊りシャンデリア・3 テーマ `FACILITY`/`ARCHIVE`/`VAULT_FORGE` 経年劣化床＆壁レリーフ＆コーナー装飾・エントランス着地円＆入口向き/`pitch=-12°`・エレベーター `ly=4..H` 4 本鎖シャフト＆天井発光枠・脱出ビーコンキャノピー・3 テーマ 20×20×9 ボスアリーナ完全 4 回対称柱頭＆飛び梁＆天井八角形＆暗色磨き石床＆`ly=2` ギャラリー照明、全 202,176 部屋不変条件無緩和＆深夜固定 `18_000L` でチャンク端青空ゼロ化）、`RaidDecorPlan`＋`RaidDecorDisplayService` 新設（`BlockDisplay`/`ItemDisplay`/`TextDisplay` 決定論配置・部屋別 10/12/20＆全体 `<=320` 上限・PDC 選択掃除＆`setPersistent(false)`・プラグインチャンクチケット＆`EntitiesLoadEvent` 掃討・10-tick ネイティブ補間回転/浮遊・入口銘板＆回転コア＆両脇剣/盾ラック・ボス高天井モニュメント＆4 柱巨大武器/盾/冠・宝箱レア度別マーカー＆初開封バースト・施錠金庫/ブレーカー/強欲の祭壇/脱出光柱ライブ切替・3 テーマ環境粒子＆控えめ環境音）、`RaidBossService` 衝撃波 ActionBar 高コントラスト黄色太字化 | 単体 47 スイート 396/396 PASS（202,176 部屋網羅含む・`main` マージ `39ae7ee` 後回帰 PASS）、独立パトロール R2/R2.6 PASS（`P0:0/P1:0`）、`slot-1` 実機 2-Bot `b149-raid-reborn` 2 連続 5/5（`displays=84/84`, `synthMs=49ms`, `applyMs=48ms`, `fuguVia=0`）＋3 階層ツアー `b159-raid-decor-tour` PASS、実クライアント OpenGL `raid-reborn` 2 連続 6/6 PASS（`fuguErrors=0`, `zeroOverlap=true`, 全 23 枚 `sky_px=0`）、独立 Visual QA R3 PASS（`P0:0/P1:0`、精選 13 枚保存） | [計画](batches/B-159-RAID-DUNGEON-DECOR-AND-DISPLAY-OVERHAUL.md) / [パトロール](audits/2026-12-06-B-159-patrol.md) / [検証](audits/2026-12-06-B-159-verification.md) / [Visual QA](audits/2026-12-06-B-159-visual-qa.md) |
| 12-06 | **B-158** | **2048LV エンチャント基盤改修 Wave 3B（最終波：村人転売封鎖・`/fugu claim` 修正・Shop UI V2 SELL・Combat/Companion 整合）**: 7 モジュール横断改修 — 村人購入→闇市/AxMinions 無限コイン転売ループ封鎖（`VillagerPricing`/`VillagerBarter` 数量×エンチャント査定・`TraderCatalog.applyFixedPriceWithOracleEnchantFloor` でエンチャント 100% 下限保護・購入品へ `fugu:trader_bought` PDC 付与＆闇市/Minion 双方でボーナス 0 二重防御・エンチャント付き売買の `item_trade_log` 汚染除外・`BINDING_CURSE`/`VANISHING_CURSE` 査定 0＆`BINDING_CURSE` 売却全経路遮断・Minion `fugu_raid:*` 保護）、`/fugu claim` `"count":1` 消失修正（全 3 箇所の実個数化＋`TraderDeliveryService` 完了ごと一意 nonce 化＋旧キュー無損失復元・スタック分割・`[item_b64 omitted]` 要約）、Shop UI V2 SELL セッション/スロット同一性検証＆`SellEntry` `enchantSummary`/`cursed` 表示、`fugu-combat`（スキル分解/移行の呪い・保護品破壊禁止、非破壊 Lore 継承、訓練かかし呪い設置拒否＆エンチャントスナップショット往復、`WeaponPowerMath` `*_SPEAR`/本ガード、`LifeRuneListener` オフハンドシルク＆釣り分割）、`fugu-companion-*`（未スタンプ Lv>255 ツールチップ修復 `EnchantTooltipPlanner`/`EnchantTooltipHandler`/`EnchantTooltipFilter`・オーバーレイ呪い赤字/折返し色保持/幅クランプ/優先ピン留め・`EquipEnchantSummary` 切り捨て保護） | 単体 648 件（7 モジュール・0 失敗・既知 skip 1、`FuguCompanion-0.1.6-S9.jar` `BOT_HITS=0`）、独立パトロール A 班 R3・B 班 R2 両 PASS（`P0/P1/P2=0`）、`slot-2` 実機 `b158-enchant-wave3b` 2 連続 5/5＆回帰 2 本（`b154-enchant-wave3a` 6/6・`b153-enchant-wave2` 5/5）全 PASS（`fuguVia=0`） | [計画](batches/B-158-ENCHANT-2048-WAVE3B-COMBAT-COMPANION-VILLAGER.md) / [パトロール](audits/2026-12-06-B-158-patrol.md) / [検証](audits/2026-12-06-B-158-verification.md) |
| 12-06 | **B-167** | **Fugu Casino Reborn Phase 1（サーバーコア刷新・5大ゲーム・無インフレ JACKPOT・双方向 Companion 通信）**: `fugu-gacha`＋`fugu-command-hub` 改修 — SQLite WAL（`casino.db`・`synchronous=FULL`・起動 `integrity_check`）個人戦績/連勝 FEVER/共有プログレッシブ JACKPOT（敗北没収の 10% のみ積立・無インフレ・上限 500k・原子的払出＆失敗時ロールバック）、新ゲーム **🚀 Crash**（97% RTP `1.00x〜50x`・2tick 飛行・自動利確・飛行中クラッシュ点非漏洩）＆**🎡 Neon Roulette**（欧州 37 ポケット 97.3% RTP・2x/3x/36x）、**VIP Blackjack** 改修（サレンダー・100〜10k 統一・FEVER BJ Mini-JP）、**Neon Slot** 統合（Companion 直接スピン・`TOTEM×3` 100% JP / `GOLD×3` 25% Mini-JP）、**Coinflip** ソロ対ハウス（98% RTP 1.96x）＆既存 PvP 維持、統一 `/casino`（`/c`/`/kajino`/`/gamble`）＆`/menu` slot 52「カジノラウンジ」、双方向 Companion プロトコル `fugu:casino_s2c`（`FCG1` v1）/ `fugu:casino_c2s`（`FCK1` v1） | Gradle `--rerun-tasks` 単体全 PASS（`CasinoRebornCoreTest`＋`HubCatalogTest` 44件）、独立パトロール R2 PASS（0 BLOCKER / 0 WARN）、`slot-2` 実機 `b167-casino-reborn-core` 6/6＆既存 `casino-limits` 8/8 全 PASS（`fuguVia=0`） | [計画](batches/B-167-CASINO-REBORN-CORE.md) / [検証](audits/2026-12-06-B-167-verification.md) |
| 12-06 | **B-164** | **ハンター「疾風斬り・二段（`hunter_basic_2`）」28F 2連X字「切り返し」モーション刷新**: `B-161` 後の実プレイバック指摘を受け、1振り目（`F4→F9` 右上→左下 `\` 順袈裟、シアンリボン `slash_ribbon_2` `F5..10`/`tiltDeg:-40`）から左腰高巻き上げ（`F12`）を経て、2振り目（`F12→F18` 左上→右下 `/` 切り返し、ミント三日月＋武器リボン `slash_arc_2` `F12..19`/`tiltDeg:+42`）へ直交交差する 28F 2連X字クロス斬りへ刷新。全フレーム前傾維持（`body.rot.x >= 0`）・左腕 `+rz` 統一で胴前被り解消・関節 `pos` 浮きゼロ・粒子小粒＆脚裏化・2ヒットボックス＆3 SE 同期・3点 SHA-256 完全一致（CRLF）＆`%APPDATA%\.minecraft\mods` 再配置 | Gradle（`companion-client`/`companion-fabric` test + jar `BOT_HITS=0` + `fugu-combat` CombatStudio test）全 PASS、Studio `verify-studio.mjs` 全 PASS、Visual QA（`claude-opus-5-5-high` R3・8 枚実写）PASS（P0:0/P1:0）、独立パトロール PASS（P0:0/P1:0） | [計画](batches/B-164-HUNTER-BASIC2-CROSS-SLASH.md) / [検証](audits/2026-12-06-B-164-verification.md) |
| 12-06 | **B-160** | **クラフト付加効果 v2（新 6 種・2 モード SINK リロール・`/menu` 準拠 54 枠 GUI・高レア演出）**: `fugu-crafting` 単独改修 — 新アフィックス 6 種（`health` 最大体力+ / `defense` 防御+・合計上限 20% / `knockback` ノックバック耐性 / `haste` 攻撃速度+ / `crit` 会心+ 1.35 倍・矢 PDC 記録 / `reach` 採掘リーチ+、全 12 種・全 13 装備で 3〜6 候補化・既存 PDC 6 キー/属性 4 キー不変）、2 モード 100% SINK リロール（全体 500〜5k・Epic/Legendary 2 クリック確認＋300ms デバウンス／レア維持 C500〜L6k・上限 5 倍、排他・スナップショット再検証・不一致/例外/停止時全額自動返金、`affix_rerolls` 全加工引き継ぎ、`FuguCore` 未導入耐性）、`/craftlevel` 54 枠 `/menu` 準拠 GUI（Lv1〜5 進捗バー・残高キャッシュ・リロール台・12 種図鑑・確率表＋チャット互換）、高レア音/粒子演出（シフト一括最高レア 1 回）、鍛冶台ネザライト強化時の既定属性再同期＆非属性時クリアを実装 | Phase 1.1 完了：単体 89/89 PASS（19 クラス）、独立パトロール PASS（P0:0/P1:0/P2:0）、`slot-2`/`slot-3` 実機 `craft-affix` 各 2 連続 16/16 PASS（`fuguVia=0`）、実クライアント OpenGL 再撮影 9 枚＋独立 Visual QA R2 **無条件 PASS（P0:0/P1:0）**、`slot-1`/`slot-3` 配置済み | [計画](batches/B-160-CRAFT-AFFIX-V2-REROLL-GUI.md) / [パトロール](audits/2026-12-06-B-160-patrol.md) / [検証](audits/2026-12-06-B-160-verification.md) / [Visual QA R1](audits/2026-12-06-B-160-visual-qa.md) / [Visual QA R2](audits/2026-12-06-B-160-visual-qa-r2.md) / [Polish パトロール](audits/2026-12-06-B-160-visual-polish-patrol.md) |
| 12-06 | **B-163** | **商人 AI 個性ディープ化＆マルチターン記憶 ＋ ゲーム内「稼ぎ方ガイド」(`/kasegi`)**: `fugu-villager-bridge` の全 9 商人（ポッケ・ザン・リラ・ガルド・ベルカ・マロン・ドルガ・セラ・トビ）に構造化キャラシート（生い立ち・一人称/二人称・口癖・交渉のクセ・他商人との関係/噂話・ティア別態度 5 段階・few-shot 見本・キャラ別交渉プロファイル）を実装し、`TraderAiClient` で当日会話履歴の厳格交互 `(user, assistant)*` JSON マルチターン送信・代表取扱品連動・小型日本語 LLM 向け JSON 修復＆2 列 API キー形式対応を追加。`fugu-command-hub` に `/kasegi`（`/guide`/`/earn`/`/moneyguide`）5 タブ 54 スロット GUI＋テキスト要約＋`/menu` スロット 6 導線を新設（Web サイト側未変更） | Gradle `--rerun-tasks` 単体全 PASS、ライブ Sarashina (`sarashina3-nano`) 11/11 `ai=true`（全 9 商人＋マルチターン＋インジェクション耐性・230〜446ms）、独立パトロール R2 PASS（0 BLOCKER / 0 WARN）、`slot-3` 実機 `b163-earning-guide-and-traders` 5/5 PASS（`fuguVia=0`） | [計画](batches/B-163-TRADER-PERSONA-DEEP-AND-EARNING-GUIDE.md) / [検証](audits/2026-12-06-B-163-verification.md) |
| 12-06 | **B-161** | **ハンター「疾風斬り・二段（`hunter_basic_2`）」体幹・関節・斬撃フォーム調整（A案）**: Web 3D Studio 実目視指摘に対応し、前進踏み込み中の胴体反り返り（`-15°`）を撤去して全フレーム前傾維持（`body.rot.x >= 0`）・ルート移動を `body.pos` へ集約。頭・左腕・両脚の過大 `pos` オフセットを `[0,0,0]` 化してパーツ分離ゼロ化、右腕の背中抜け（`+42°`）を左上高構え（両目露出）→正面振り抜き→前方右下ピタ止め（`rightArm.rot.x < 0`＋明確な下向き刃角）へ刷新、頭部逆補正で視線正面ロックを確立。Web Studio JSON・`fugu-companion-client` リソース・Companion JAR の 3 点 SHA-256 完全一致同期＆`%APPDATA%\.minecraft\mods` 再配置 | Gradle（`companion-client`/`companion-fabric` test + jar `BOT_HITS=0` + `fugu-combat` CombatStudio test）全 PASS、Studio `verify-studio.mjs` 全 PASS、Visual QA（`claude-opus-5-5-high` R4・7 枚実写）PASS（P0:0/P1:0）、独立パトロール PASS（P0:0/P1:0） | [計画](batches/B-161-HUNTER-BASIC2-MOTION-TUNE.md) / [検証](audits/2026-12-06-B-161-verification.md) |
| 12-06 | **B-157** | **株式・為替市場 Phase 3（Companion 石造り証券端末 UI・右上速報トースト・`/menu` NEWS 導線）**: 4 モジュール横断実装 — `fugu-market` に双方向 Companion ブリッジ（`fugu:market_s2c` `FMK1` / `fugu:market_c2s` `FMA1` / `fugu:market_toast_s2c` `FMN1` 各 v1・閲覧/発注独立レート制限・1 ティック push 統合・256KB フォールバック・`/kabu`＆`/kabu news` 自動端末オープン・`/kabu classic` 切替・Companion 配信時の非 Mod 二重通知抑止、`MarketBook` 値幅停止 `dayOpen` 騰落修正込み）、`fugu-command-hub` に `/menu` スロット 51（`PAPER`「市場NEWS板」→ `kabu news`）、`fugu-companion-client` にプロトコル/状態（64 件 LRU 重複抑止・最大 3 件・6 秒フェード）/非ネオンレイアウト数学、`fugu-companion-fabric` に `MarketTerminalScreen`（`MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠 `442×256` 2 コンテナ石造り UI・全 11 銘柄一覧・OHLC ローソク足/折れ線・FX 公表値/遊び用価格/出所免責 3 行分離・保有＆日次配当プレビュー・予約/指値等倍 `1.0x` 行＆取消・NEWS 板＆通知 ON/OFF トグル）と右上 `MarketNewsToastOverlay`（`CombatStudioOverlay`/`RaidHudOverlay` 干渉回避）＋`src/clientBot` 隔離 `MarketUiBotScenario` を実装 | 単体 362/362 PASS（4 モジュール、`BOT_HITS=0`/`JIJ_BOT_HITS=0`）、独立パトロール（`agy-claude`）R3 PASS（P0:0/P1:0/P2:0）、`slot-2` 実クライアント OpenGL `market-ui` 2 連続 PASS（8 枚・`fuguErrors=0`）、独立マルチモーダル Visual QA（`gemini-4-neon-medium` R2/R3）全 8 枚 PASS（P0:0/P1:0）、非 Mod 回帰 5 本（`b155`/`b154`/`market`/`market-tuning`/`market-sales-signal`）全 PASS（`fuguVia=0`） | [計画](batches/B-157-MARKET-PHASE3-COMPANION-TERMINAL-TOAST-MENU.md) / [検証](audits/2026-12-06-B-157-verification.md) / [Visual QA](audits/2026-12-06-B-157-visual-qa.md) |
| 12-06 | **B-155** | **株式・為替市場 Phase 2（全 8 社テーマ連動＆セクター相関・市場レジーム・日次配当・指値/逆指値・市場 NEWS 板＆個人通知トグル）**: `fugu-market` SQLite Schema `v1→v2` 無損失自動移行（`limit_orders` / `dividend_payouts` / `market_news` / `player_prefs` 追加）。全 8 社（`SAKURA`/`KAZE`/`HOSHI` 含む）アイテム売却＆ワールド活動連動＋4 セクター相関（`FOOD`/`INDUSTRY`/`TRANSIT`/`ARCANE`）＋市場レジーム（`BULL`/`NORMAL`/`BEAR`、`noise-bps=0` 決定論互換）。02:00 JST 日次配当（基準 0.25%/日・最低保有 12h・`BigInteger` 加重平均取得時刻で直前買い増し悪用封鎖・エスクロー余剰優先＋発行上限・`COMMIT_UNKNOWN` 冪等再試行＆二重配当三重防止）。架空 8 社向け指値買/指値売/逆指値売（hold/持ち分原子的退避・取消返金・168h 期限切れ自動解放・自動約定）。市場 NEWS 板（`/kabu news`・GUI slot 47・過去 200 件保存）＆個人通知 ON/OFF トグル（**既定 OFF**・GUI slot 51/35・ActionBar＋チャット速報＋Phase 3 用リスナー窓口） | 単体 99/99 PASS（12 スイート）、独立パトロール（`agy-claude`）R1 PASS（P0:0/P1:0・P2 4 件全修正）、`slot-2` 実 `v1→v2` 移行＋10 世代バックアップ回転＋`b155-market-phase2` 2 連続 6/6＆既存回帰 4 本（`b154` 7/7・`market` 8/8・`market-tuning` 6/6・`market-sales-signal` 4/4）全 PASS（`fuguVia=0`） | [計画](batches/B-155-MARKET-PHASE2-SIGNALS-DIVIDENDS-LIMITS-NEWS.md) / [検証](audits/2026-12-06-B-155-verification.md) |
| 12-06 | **B-149** | **Fugu Raid Reborn（Combat Reborn 連携・多階層ハクスラ脱出ダンジョン＆Companion Raid HUD）**: 6 モジュール横断実装 — `fugu-raid` へ `e6a7315` 非同期合成/3ms バッチ/多階層/P4 直接インベ保護（42 枠・自前装備 100% 保護・`DeathKeep` 非発動・`raid_loot` 死亡全ロスト/時間切れ 50%）を選別移植し、可変天井高（5/6/7/9m）・20×20×9 ボスアリーナ・専用リフト盤（右クリック 2s）・3 難易度（T1 2F 15m / T2 3F 20m / T3 3F+変異 25m）・高額 SINK 入場＆CD（1k/5k/15k・10/15/30 分・失敗時自動返金）・役割モブ＆固有ボス 3 体（仮想 HP スケール＋パーティ +55%/人・1% 与ダメ全員へ封印書）・15s 本抽出防衛戦/8s 予備抽出・15s ダウン救助・鑑定アーティファクト 4 ティア 20 種（10k〜80k）・永続戦績 GUI を実装。`fugu-combat`（エリート/ボス魂+XP・封印書開封 API）、`fugu-villager-bridge`（闇市ザン査定買取＆Oracle 非汚染・未脱出売却遮断）、`fugu-command-hub`（`/menu` slot 50）、`fugu-companion-client/fabric`（非ネオン純正石 HUD `fugu:raid_hud_s2c` `FRH1` v1）を統合 | 単体 144 スイート 809/809 PASS（6 モジュール・`BOT_HITS=0`・`main` 統合 `bbe88c9` 後回帰全 PASS）、独立パトロール全 Wave＋仮想 HP＋Visual QA 修正 PASS（P0:0/P1:0）、`slot-3` 2-Bot `b149-raid-reborn` 2 連続 5/5＆実クライアント OpenGL `raid-reborn` 2 連続 8/8 PASS（`fuguVia=0`）、独立 Visual QA（Sonnet 5.5 R4）10/10 PASS | [計画](batches/B-149-RAID-REBORN.md) / [検証](audits/2026-12-05-B-149-verification.md) / [Visual QA](audits/2026-12-05-B-149-visual-qa.md) |
| 12-06 | **B-156** | **2048LV エンチャント基盤 Wave 3A（共通契約・非破壊 Lore・バッグ呪い保護・UI/取引整合・非同期永続化）**: 9 モジュール横断改修 — `fugu-contracts` 純 Java 共通契約 `EnchantBridgeContract`（PDC/保護キー/実効統合/Lore 挿入マーカー/43種日本語名）＋`fugu-core-api` 純 Java SPI（`EnchantBridgeQuery` / `BagCurseSpi`）導入＆`FuguCore`↔`FuguEnchantBridge` 循環依存撤廃、`EnchantLoreService`・`BagItems`・`ChestStock`・`PetGearGui` 非破壊 Lore マージ（`CraftListener` 誤スタンプ＆保護 PDC ガード込み）、`EnchantLoadoutCatalog`/`EnchantStatLore`/`CombatEnchantListener`/`EquipEnchantSummary`/`CombatStats` 整合（二重ソフトキャップ・`TOTAL_GEAR_SUM`・`THORNS_GEAR`・素手消費エンチャント・4種追加）、`FuguBag` 呪い預入/回収/金床/エンチャ台封鎖＆`VanishingCurseListener`/`DeathKeepListener` `BagCurseSpi` 連携（孤児 `bags.yml` 撲滅）、`DeathKeepGui` Lore 保持＆`DeathKeepPricing` 空スロット NPE 修正、`PetGear` Lv2048/消滅呪い拒否、`/trade` 束縛 Shift バイパス封鎖＆呪い/高Lv 警告、`PlacedEnchantSnapshotListener` 非同期原子 YAML 永続化＆`DroppedEnchantItemListener`/`LastPlayerDamager` リーク修正 | 単体 505/505 PASS（9 モジュール・既知環境 skip 1）、独立パトロール A/B R2 PASS（`P0/P1/P2=0`）、`slot-2` 実機 7 JAR 循環依存警告 0＋`b154-enchant-wave3a` 2 連続 6/6＆Wave 1/2 回帰 2 本 PASS（`fuguVia=0`、スクショ 5 枚） | [計画](batches/B-156-ENCHANT-2048-WAVE3A-CONTRACTS-LORE-BAGS-UI.md) / [パトロール](audits/2026-12-06-B-156-patrol.md) / [検証](audits/2026-12-06-B-156-verification.md) |
| 12-06 | **B-154** | **株式・為替市場 Phase 1（SQLite 永続化・実為替履歴＆締切約定・`EURUSD`・並列耐性・4B 数値改定）**: `fugu-market` を SQLite（`market.db` / WAL / `synchronous=FULL` / 起動 `integrity_check` / 起動 10 世代 `VACUUM INTO` バックアップ / 旧 `market.book` 無損失自動移行）へ刷新し、`candles`（`10m`/`1h`/`1d`）・`trades`・`fx_observations`・`fx_pending` を導入。実為替マルチ日足（日銀 12 ヶ月 `USDJPY`・ECB 90 日 `EURJPY`/`EURUSD`・Frankfurter フォールバック）＋締切→次回公表自動約定（BOJ 15:00 / ECB 21:00 JST・土日スキップ・締切前取消返金・先読み封鎖、検証用 `/kabu admin fx` は即時互換維持）を実装。プレイヤー単位並列処理＋`SWEEP` 排他＋`COMMIT_UNKNOWN` 冪等再試行・指数バックオフ（10s→300s）、`4B` 上限改定（注文 25k / 銘柄 50k / 個人 150k / 全体 500k / 利益 5k / 発行 10k / 余剰 100k / 為替有効 10 日）、`/kabu portfolio`・`pending`・`cancel`・`history`＆GUI 下段ボタン追加 | 単体 93/93 PASS（11 スイート）、独立パトロール（`agy-claude`）R3 PASS（P0:0/P1:0）、`slot-2` 実機旧 `market.book` ライブ移行＋`b154-market-hardening` 2 連続 7/7＆回帰 3 本（`market` 8/8・`market-tuning` 6/6・`market-sales-signal` 4/4）全 PASS（`fuguVia=0`） | [計画](batches/B-154-MARKET-CORE-SQLITE-FX.md) / [検証](audits/2026-12-06-B-154-verification.md) |
| 12-05 | **B-153** | **2048LV エンチャント基盤 Wave 2（Lv2048 実効果修復・エンチャント本・新エンチャ `LUNGE`・ガチャ PDC/釣り修復）**: `fugu-enchant-bridge`＋`fugu-gacha` 改修 — Quick Charge 正式 API＆実経過ティック追跡（`maxDuration=72000`・トライデント既定 10t）・Flame `EntityCombustByEntityEvent` 延長・Depth Strider/Swift Sneak 条件付き速度修飾子（上限 +500%）＆`stop()` 解放・Respiration >1024 確率減衰・剣 Looting/Mending/Fire Protection/Protection VOID・KILL 貫通・純粋液体＆粉雪バケツ Infinity（モブバケツ・空バケツ除外）・`VanillaFortuneBlocks` 補完・`ENCHANTED_BOOK`（`EnchantmentStorageMeta`）全面対応（未適用本オフハンド発動禁止）・Paper 26.2 第 43 エンチャ `LUNGE`（推進力 `<=5.0`・空腹 `<=12.0`）・`config-version: 3` 自動移行・`AnvilEnchantListener` 純バニラ 39Lv 改名維持・`fugu-gacha` 個別 PDC＆本対応＆釣り幸運 `main+off+consumed` 合算 | 単体 287/287 PASS（`enchant-bridge` 145 + `gacha` 142、`core-plugin` 82 PASS）、独立パトロール A/B R2 PASS（P0/P1 0）、`slot-2` 実機 v2→v3 自動移行＋`b153-enchant-wave2` 2 連続 5/5＆Wave 1 回帰 6/6 PASS（`fuguVia=0`、スクショ 4 枚） | [計画](batches/B-153-ENCHANT-2048-WAVE2-EFFECTS-BOOK-LUNGE-GACHA.md) / [パトロール](audits/2026-12-05-B-153-patrol.md) / [検証](audits/2026-12-05-B-153-verification.md) |
| 12-05 | **B-152** | **戦闘モーション＆VFX エンジン V2・全 6 職 96 クリップ全面強化・Web 3D Studio V2**: Java/JS 完全一致でキレ用イージング 4 種（`easeInExpo`/`easeOutExpo`/`easeOutBack`/`easeInOutBack` 計 10 種）・武器追従 Swept Ribbon 実機移植・`TrailEvent` V2（`tiltDeg`/`rollDeg`/`style` `crescent`/`ribbon`/`ring`/`thrust`/`radiusScale`・`body` リボン）・新粒子 4 種（`pixel_shockwave`/`pixel_pillar`/`pixel_vortex`/`pixel_trail_dust` 計 10 種）＆新アンカー 2 種（`leftArm`/`feet`）を実装、全 6 職 96 モーション JSON を 7〜10 キーフレーム 4 拍子曲線＋新 VFX へ全面刷新（SHA-256 96/96 一致）、Web 3D Studio を追加/複製/削除・タイムライン直接ドラッグ移動＆伸縮・7 ボーン展開・3D クリック選択・スライダー・Undo/Redo・クリップ加工ツール・マイクラ＆リポジトリ二重同期へ大幅強化 | 単体 206/206（`BOT_HITS=0`）、Studio Playwright 全 PASS、独立パトロール A R2＆B 両 PASS（P0/P1 0）、実クライアント `combat-p5` 2 連続（`slot-3`, 8/8）＋`combat-p3` 回帰 PASS、独立 Visual QA（Opus 5.5＋Sonnet 5.5 計 11 枚）PASS | [計画](batches/B-152-COMBAT-MOTION-AND-STUDIO-V2.md) / [検証](audits/2026-12-05-B-152-verification.md) / [Visual QA](audits/2026-12-05-B-152-visual-qa.md) |
| 12-05 | **B-151** | **残り 6 商人 3D キャラデザ刷新（Phase 2）＋ショップ下ヒント撤去＋商人 AI Sarashina 切替**: `weapons`/`armor`/`food`/`ores`/`magic`/`blocks` を 38〜41 キューブ・128×128 Box-UV 0 重複・BetterModel 4.10 `.bbmodel`＋`idle` アニメへ刷新し全 9 商人 v2 統一、左ドック下ヒント撤去（+12px を 3D ステージへ還元）、商人交渉 AI を Sarashina API（`https://api.sarashina.ai/v1` / `sarashina3-nano` / `sarashina-api-key.txt`＋`SARASHINA_API_KEY`・非思考モデル `reasoning_effort` 安全ガード・429 フォールバック）へ切替 | 単体 262/262（`BOT_HITS=0`）、6 体プレビュー QA PASS、Patrol PASS（P0:0/P1:0/P2:2）、実クライアント `slot-2` 2 連続（8 枚）＆Visual QA PASS（P0:0/P1:0/P2:1） | [計画](batches/B-151-TRADER-PHASE2-6MODELS-SARASHINA-AI.md) / [パトロール](audits/2026-12-05-B-151-patrol.md) / [検証](audits/2026-12-05-B-151-verification.md) |
| 12-05 | **B-150** | **2048LV エンチャント基盤 Wave 1（P0 緊急止血・金床 >255 継承・2×2 修理・取引保護）**: 全 7 モジュール改修 — 両手合算（`main+off`）・移動/KB/ドロップ/宝箱の攻め安全上限＋`config-version: 2` 自動移行・Combat/Mining 共有再入ガード・ネザー天井 `Y>=123` 単体岩盤破壊・シルク特殊ブロック（`FlowerBed` 等）除外・金床 >255 継承＆`<=39Lv` 緩和・鍛冶台 `unbreaking_base_max` 追従・2×2 修理耐久/呪い/無限修正・設置スナップショット（ダブルチェスト/ピストン BREAK/爆発）・Infinity/ブロック防具/束縛/消滅呪い・MobBridge/Crafting/PlayerUx/MinionBridge/Auction（`/auction info`）/SignShop（2 クリック確認＆無印すり替え遮断） | 単体 345/345 PASS（7 モジュール、`fugu-core-plugin` も PASS）、独立パトロール A/B R3 PASS（P0/P1 0）、`slot-2` 実機 `b150-enchant-wave1` 2 連続 6/6＆回帰 2 本 PASS（`fuguVia=0`、スクショ 6 枚） | [計画](batches/B-150-ENCHANT-2048-WAVE1-STOPBLEED.md) / [パトロール](audits/2026-12-05-B-150-patrol.md) / [検証](audits/2026-12-05-B-150-verification.md) |
| 12-05 | **B-148** | **インベントリ UI 純正石パネル 1.0x 統一＆数値表示 ON/OFF ボタン追加**: `InventoryEnchantOverlay` / `InventoryRuneBuffOverlay` の黒紺・蛍光色を全廃し `McGuiChrome.drawContainerPanel`＋`McUiPalette` 明背景インク（影なし・WCAG AA ≥4.5:1・等倍 1.0x・行送り 9px）へ統一、インベントリ上辺に `数値: ON/OFF` ボタン追加（サバイバル＆クリエイティブ両対応・`combat.properties` 永続化） | 単体 198/198（`main` 統合後・`BOT_HITS=0`）、Patrol R3 PASS（P0/1/2 0）、実クライアント `slot-2` `combat-p6` 2 連続 11/11＆Visual QA R2 PASS（P0:0/P1:0） | [計画](batches/B-148-INVENTORY-UI-MC-STYLE-AND-TOGGLE.md) / [検証](audits/2026-12-05-B-148-verification.md) / [Visual QA](audits/2026-12-05-B-148-visual-qa.md) |
| 12-05 | **B-147** | **案C（`/menu` 超忠実チェストスロット棚＋スリム 3D 商人ドック）本実装＆デザイン正本 v2 更新**: `442×256` 浮遊 2 コンテナ・石目＆トウヒ/ダークオーク/オーク木造露店＋ランタン光・純正村人 XP 機嫌バー・上付け Creative タブ 4 枚（`旧GUI` なし）・5×4 高密度 20 スロット棚（ページ整列・端数 bps 対応・`WithInactiveMessage` 無効色対策）＋ `MINECRAFT-UI-DESIGN-SYSTEM.md` v2 全面更新 | 単体 196/196（`BOT_HITS=0`）、Patrol R2 PASS（P0:0/P1:0/P2:2）、実クライアント `slot-2` 2 連続＆Visual QA R2 PASS（P0:0/P1:0/P2:3） | [計画](batches/B-147-SHOP-UI-PLAN-C-MENU-FAITHFUL.md) / [デザイン v2](design/MINECRAFT-UI-DESIGN-SYSTEM.md) / [検証](audits/2026-12-05-B-147-verification.md) |
| 12-05 | **B-146** | **マイクラ純正風（`/menu` 準拠）UI デザインシステム標準化・ショップ UI 刷新・旧 GUI 撤去**: `MINECRAFT-UI-DESIGN-SYSTEM.md` 正本化、`McUiPalette`/`McGuiChrome` 共通基盤、ショップ非ネオン化・`旧GUI` 撤去・実効ページネーション・`+¥` 補完 | 単体 192/192（WCAG AA ≥4.5:1・`BOT_HITS=0`）、Patrol R2 PASS（P0/1/2 0）、実クライアント `slot-2` 初回 2 連続＆Visual QA R2 PASS（P0/1/2 0） | [計画](batches/B-146-MINECRAFT-UI-DESIGN-SYSTEM-AND-SHOP-REFINE.md) / [デザイン](design/MINECRAFT-UI-DESIGN-SYSTEM.md) / [検証](audits/2026-12-05-B-146-verification.md) |
| 12-05 | **T-OPENCODE-RULES-RESET** | **OpenCode 専用ルール刷新・3 本構成統合・旧 IDE 遺物撤廃**: 入口 3 本統合・案内 3 本更新・全 19 項目確定反映（`OPENCODE-HANDOFF.md`・不要設定廃止） | 45 ファイル 298 リンク切れ 0・テスト 18/18＆15/15・Patrol PASS | [計画](batches/T-OPENCODE-RULES-RESET.md) / [検証](audits/2026-12-05-T-OPENCODE-RULES-RESET-verification.md) |
| 12-05 | **T-DOCS-REFRESH** | **AI 入口文書の一括整理・スリム化・無損失退避**: `9681668` で 12 ファイル整理・`-100.5 KB` 圧縮、`STATUS-ARCHIVE` へ欠落 0 行退避 | 14 ファイル 281 リンク切れ 0・40 モジュール一致・Patrol PASS | [計画](batches/T-DOCS-REFRESH.md) / [検証](audits/2026-12-05-T-DOCS-REFRESH-verification.md) |
| 12-05 | **T-PARALLEL-COORD** | **並列開発＆予約キュー基盤**: Gradle/PS 決定論ビルド分離、`distribution/artifacts` 自動リンク、3 スロット（`slot-1/2/3`）9 ポート分離、`fugu-coord.ps1` 事前予約・GAP・自動回収・`user` ブロック | `test-parallel-coord.ps1` 18/18、回帰 15/15、Gradle 41 モジュール（当時）＆Patrol PASS、**実 Paper 2 台同時稼働 2/2 PASS**（10 ポート分離・残留 0） | [計画](batches/T-PARALLEL-COORD.md) / [検証](audits/2026-12-05-T-PARALLEL-COORD-verification.md) |
| 12-05 | **B-145** | **ショップ 2 ペイン 3D UI・AI 自由交渉・代表 3 商人刷新**: `FSH1`/`FSA1` v1、`GuiGraphicsExtractor.skin` 360° 回転・感情ポーズ、Kimi 値切り（下限 Oracle ≥92%/固定 ≥85%）、ポッケ・ザン・リラ 3D 刷新 | 単体 244/244（`BOT_HITS=0`）、Patrol A/B PASS、実クライアント `shop-ui-v2` 2 連続＆Visual QA R2 PASS、非 Mod 回帰 PASS | [計画](batches/B-145-SHOP-UI-AI-HAGGLE-TRADER-V2.md) / [検証](audits/2026-12-05-B-145-verification.md) |
| 12-05 | **B-144** | **経済 Wave 4（配備安全化＆総合検証）**: `controlEpoch` 自動増分（OP-01 解消）、`stage-prod-26.2.ps1` 事前自動退避・重複掃除、`rollback-26.2.ps1` 新設 | `test-stage-epoch-rollback.mjs` 15/15、Patrol R2 PASS、**全 27 経済モジュール 1,215/1,215 PASS**、2-Bot 回帰 10 本 PASS | [計画](batches/B-144-ECONOMY-WAVE4-DEPLOY-AND-FINAL-VERIFY.md) / [検証](audits/2026-12-05-B-144-verification.md) |
| 12-05 | **B-143** | **経済 Wave 3（周辺 13 モジュール堅牢化）**: 5 レーンで `trade`/`sign-shop`/`auction`/`market`/`gacha`/`bags`/`holdings`/`player-ux`/`enchant`/`crafting`/`combat`×`rpg`/`hub` 改修（SINK 統一・原子的保存） | 単体 767/767、Patrol 5 班 PASS、2-Bot `b143-wave3-hardening` 2 連続（6/6）＋回帰 5 本 PASS | [計画](batches/B-143-ECONOMY-WAVE3-HARDENING.md) / [検証](audits/2026-12-05-B-143-verification.md) |
| 12-05 | **B-142** | **経済 Wave 2（`/shop` 完全統合・`FuguServerShop` 廃止）**: Core DB V14、`/fuguprice` 移設、購入 100% `SINK`、9 人目旅商人 `ポッケ`・闇市査定買取・旧モジュール削除 | 単体 290/290、Patrol 3 班 PASS、2-Bot `b142-shop-unification` 2 連続＋回帰 5 本 PASS（実 DB V14 確認） | [計画](batches/B-142-SHOP-TO-VILLAGER-UNIFICATION.md) / [検証](audits/2026-12-05-B-142-verification.md) |
| 12-05 | **B-141** | **経済 Wave 1（コア・国庫分離・Oracle・Jobs 税・報酬）**: 国庫/預かり `SYSTEM` 分離、Oracle 単一キャッシュ＆307 種逆転 0、Jobs 累積差分課税、報酬 4 種修正 | 単体 285/285、Patrol 両班 PASS、2-Bot `tax`/`price-table` 2 連続＆`money-top` PASS | [計画](batches/B-141-ECONOMY-WAVE1-CORE.md) / [検証](audits/2026-12-05-B-141-verification.md) |
| 12-05 | **B-140** | **経済 Wave 0（緊急止血）**: 5 レーン 13 モジュールで Crafter 紙複製・ガチャ景品伝播・スロット期待値・かかし売却・クラフト合算・Bags/Auction/SignShop/DeathKeep 抜穴遮断 | 単体 625/625、Patrol 両班 R2 PASS、2-Bot `b140-wave0-stopbleed` 2 連続＋回帰 4 本 PASS | [計画](batches/B-140-ECONOMY-WAVE0-STOPBLEED.md) / [検証](audits/2026-12-05-B-140-verification.md) |
| 12-04 | **B-136** | **Combat P6（458 ノード 3 ツリー放射状ルーン）**: 戦闘 85＋生活 73＋6 職各 50、代償 74 種、3 プール SP、解放/装備分離、魂共通 MP、`FCT1`/`FCR1` v1、インベントリ横バフ表示 | 単体 271/271、Patrol R2 PASS、2-Bot＆実クライアント `combat-p6` 2 連続＋Visual QA R3 PASS | [計画](batches/B-136-RUNE-TREE-SYSTEM.md) / [検証](audits/2026-12-04-B-136-verification.md) |
| 12-04 | **B-135** | **Combat P5（全 6 職・48 スキル・進化・96 モーション）**: ウォーリアー〜ネクロ 5 職追加、96 種 JSON（SHA 一致）、B-134b ウルト HUD 非表示＆ドラッグ編集 | 単体 265/265、Patrol PASS、Studio 96 本 PASS、2-Bot＆実クライアント `combat-p5` 2 連続＋Visual QA PASS | [計画](batches/B-135-COMBAT-REBORN-P5.md) / [検証](audits/2026-12-04-B-135-verification.md) |
| 12-04 | **B-134** | **Combat P4（マルチ同期＆60fps 骨格 Mixin・3D VFX）**: ハンター 16 クリップ、`FCA1` v1（48m 同期・ヒットストップ）、3/1 人称 Mixin、3D 武器軌跡＆粒子、実戦カットイン | 単体 347/347、Patrol PASS、2-Bot＆実クライアント `combat-p4` 2 連続＋Visual QA R2 PASS | [計画](batches/B-134-COMBAT-REBORN-P4.md) / [検証](audits/2026-12-04-B-134-verification.md) |
| 12-04 | **B-133** | **Combat P3（Web 3D Studio＆肩越しカメラ）**: 単一ソース 60fps JSON、`combat-studio/`（ゼロ CDN）、`CameraShoulderMixin`、`FCM1` v1 ホットリロード | 単体 323/323、Patrol PASS、Studio Playwright＆2-Bot＆実クライアント `combat-p3` 2 連続＋Visual QA PASS | [計画](batches/B-133-COMBAT-REBORN-P3.md) / [検証](audits/2026-12-04-B-133-verification.md) |
| 12-04 | **B-132** | **Combat P2（ルーン委譲・強化ツリー・鍛冶＆進化）**: `ATK01–11` 委譲、強化ツリー・鍛冶（分解/再抽選/昇格天井/Ult 鍛造）、6 属性反応、マクロ（`C` キー） | 単体 292/292、Patrol R2 PASS、2-Bot 3 連続＋回帰 3 本、実クライアント 2 連続＋Visual QA PASS | [計画](batches/B-132-COMBAT-REBORN-P2.md) / [検証](audits/2026-12-04-B-132-verification.md) |
| 12-03 | **B-131** | **Combat P1（基盤修復＆2 モード戦闘刷新）**: 修復 17 件、死にステ 6 種、2 モード切替、通常インベ戦闘タブ、設置型かかし、60fps 戦闘 HUD | 単体 177/177、Patrol PASS、2-Bot 2 連続、実クライアント自動 Bot 初導入 2 連続＋Visual QA PASS | [計画](batches/B-131-COMBAT-REBORN-P1.md) / [検証](audits/2026-12-03-B-131-verification.md) |
| 11-07 | **B-130 P0/P1** | **レイド基盤（P0/P1）**: `fugu-raid` ボイド生成＆日照センサー階層移動（P0）、3×4＝12 モジュール DFS 連結・チェスト（P1） | `RaidLayoutGeneratorTest` 4 件、2-Bot `raidmap-p0-spike`/`p1-layout` 各 2 連続 PASS | [計画](batches/B-130-MODULAR-RAID.md) |

> **それ以前の完了履歴（2026-08〜2026-11-07）**: `B-050`〜`B-124`、`B-121a/b/c`、`SITE-*`、`HUNT-*`、`T-*` の全ログは [progress/STATUS-ARCHIVE-2026-08-11.md](progress/STATUS-ARCHIVE-2026-08-11.md) を参照。

---

## 残件（次に進める候補・保留）

### 1. 現役の次バッチ候補

| 候補 | 内容 | 状態 / 前提 |
|---|---|---|
| **B-137**（未起票） | **戦闘 96 スキル拡張**: 各職 16 スキル（6 職＝全 96 スキル）＆ボス/精英ドロップ拡張 | `B-136` ルーン側タグ対応済み。着手時に計画書起票 |
| **2048LV エンチャント Wave 3B**（着手可能） | **Combat/Companion/村人 P0 3 件統合**: `fugu-combat`・`fugu-companion-*`・`fugu-villager-bridge` 側の 2048LV エンチャント整合 | `B-156` Wave 3A 完了＆`B-149` レーン解放済み |
| **B-092**（計画確定） | **本番 `26.2 - コピー` 一括配備**: 検証済み機能・新 JAR 群・LevelledMobs `/difficulty setday`・Kimi キー同期の本番反映 | **[B-092](batches/B-092-PROD-DEPLOY.md) — ユーザーの実機手触り確認＆その会話での明示 OK 待ち** |
| **ユーザー実機手触り確認** | Combat Reborn P1〜P6・Shop UI V2（`B-145`〜`B-151`）・Fugu Raid Reborn（`B-149`）・角笛/画像/FOV/金床改名などの実クライアント目視確認 | [ops/USER-REAL-CLIENT-TEST-CHECKLIST.md](ops/USER-REAL-CLIENT-TEST-CHECKLIST.md) |

### 2. 技術制約・未完の任意項目

- **技術制約（`companion-required=false` 維持）**: configuration-phase hello 未実装のため **`companion-required=false` を維持**（PLAY 後 hello の現状で `true` にすると Companion 利用者も `MISSING_MOD` 切断されるため）。
- **旧 `I-*` からの未完・任意項目**（検証 CLOSED 済みの `I-050`/`I-006`/`I-060`/`I-061`/`I-064`/`I-090` 等は完了済みのため除外）:
  - `I-042` 時給目安表示: 数字待ち（税は `B-067`/`B-141`、物価かごは `B-073` で検証 CLOSED）。
  - `I-052` 株・為替の本格本番データ接続: 架空株＋為替自体は `B-080`/`B-143` で検証 CLOSED（実株データは規約上不可。本番導入時は実為替取得設定を確認）。
  - `I-004` Discord 側ピン＆ゲーム→Discord カスタム絵文字送信: 双方向基盤は `B-076` で検証 CLOSED、上記 2 点のみ未確認。
  - `I-005`/`B-098` Media Gateway 1.5MB/2 秒厳密計測と東京 HTTPS: 任意改善（通常運用は [B-098](batches/B-098-MEDIA-EXTERNAL-SPEED.md)/B-099 で検証 CLOSED）。
  - `I-063` 本番 LevelledMobs 日数反映: 検証は `B-062`/[B-089](batches/B-089-LM-CAP-CATCHUP.md) で復旧済み。本番は `B-092` 時に `/difficulty setday`＋`-ApplyLevelledMobsRules` を実行。
  - `FuguEconomyGovernor.jar`: 設計名のみ。実体は `fugu-core-*` Oracle ＋ `fugu-villager-bridge` ＋ `fugu-proposal-bridge`/worker に分割実装済み。

---

## いまの本番ホームと検証 3 スロット

### 環境・スロット構成

| 区分 | パス / ポート | 役割・運用ルール |
|---|---|---|
| **本番ホーム** | `C:\Users\12100f\Desktop\26.2 - コピー`<br>Paper `25565` / playit `atoms-buy.tun.ply.gg` | 友達が接続する本番。**その会話でユーザーが明示 OK を出した時だけ触る**。プレイヤー DB/`playerdata`/`bags.yml` はコピー・上書き厳禁 |
| **検証 `slot-1`** | `C:\Users\12100f\Desktop\26.2`<br>Paper `1123` / RCON `25575` / Gacha `8165` / Rpg `8166` / Soundboard `8167` | `priority=9`（ユーザー手動確認用に温存。`block -Owner user -Slot slot-1` 中は AI 使用禁止） |
| **検証 `slot-2`** | `%LOCALAPPDATA%\fugu-verify\slot-2`<br>Paper `1124` / RCON `25576` / Gacha `8265` / Rpg `8266` / Soundboard `8267` | `priority=1`（AI 第 1 候補・自動並列テスト用） |
| **検証 `slot-3`** | `%LOCALAPPDATA%\fugu-verify\slot-3`<br>Paper `1125` / RCON `25577` / Gacha `8365` / Rpg `8366` / Soundboard `8367` | `priority=2`（AI 第 2 候補・自動並列テスト用） |
| **シングルトン資源** | `gui-client` / `merge` / `media-gw`（`8787`, `8791`/`8792`） | 各同時 1 本のみ（`fugu-coord.ps1` で排他確保） |

### ピン・外部ランタイム・主要スクリプト

- **ピン**: Paper **26.2-87** / JDK **25**（`C:\fugu-work\tools\jdk-25`） / VaultUnlocked **2.20.2** / DiscordSRV **1.30.5** / LuckPerms **5.5.65** / Jobs **5.2.6.6** / CMILib **1.5.9.6** / AxMinions **1.0.20** / LevelledMobs **4.5.3.2-b159** / Companion **`FuguCompanion-0.1.6-S9.jar`**（`companion-required=false`）
- **MediaGateway 公開 URL**: `http://practically-terrier.tun.ply.gg:58136`（Asia / loopback 時のみ `127.0.0.1:8787` 短絡＋失敗時公開 URL フォールバック）
- **Controller**: `controller/desired-state.json` → `ACTIVE` 必須（`controller-set-desired.ps1` で `controlEpoch` 自動インクリメント）
- **配布・復元・並列調整**:
  - `distribution/scripts/stage-prod-26.2.ps1`（無指定 `slot-1` / `-Target auto` で空きスロット・事前自動退避・重複 JAR 掃除）
  - `distribution/scripts/rollback-26.2.ps1`（SHA-256 事前照合・epoch 安全前進・本番 `-AllowProduction` ガード）
  - `distribution/scripts/fugu-coord.ps1`（`status` / `check-main-clean` / `reserve` / `acquire` / `release` / `block`）
  - ライブ手順: [ops/LIVE-TEST.md](ops/LIVE-TEST.md) / 友達テスト: [ops/S5-FRIEND-SMOKE.md](ops/S5-FRIEND-SMOKE.md)

---

## 現行モジュール一覧（40 モジュール・`settings.gradle.kts` 正本）

> 注記: 旧 **`fugu-server-shop`** は **`B-142`（2026-12-05）で `fugu-villager-bridge` へ完全統合・廃止**（ソース削除、`stage-prod-26.2.ps1` で旧 `FuguServerShop.jar` 自動削除）。

| # | モジュール | 役割 | 主な状態・備考 |
|---:|---|---|---|
| 1 | `fugu-contracts` | ID・通貨・状態名前空間・コーデック・BOM 契約 | 共通契約・SHA/BOM 正本 |
| 2 | `fugu-core-api` | Versioned Bridge → Core サービス API | 通貨・台帳・Oracle・郵便 |
| 3 | `fugu-core-paper` | `FuguCore` SQLite DB / サービス実装 | V14 対応・`SYSTEM` 国庫分離済み |
| 4 | `fugu-core-plugin` | Paper コアプラグイン | `/fugu`・`/fuguprice`・郵便・日数 |
| 5 | `fugu-controller` | 外部ライフサイクル / `desired-state.json` 制御 | ファイル snapshot `ACTIVE` |
| 6 | `fugu-identity-registry` | 人物・アカウント相関台帳 | S0〜S3 コア |
| 7 | `fugu-audit-sink` | 外部監査イベントシンク | S0〜S3 コア |
| 8 | `fugu-preflight` | リリース前 SHA / BOM / manifest 検証 | `stage` から呼出（fail-closed） |
| 9 | `fugu-companion-bridge` | Companion ハンドシェイク（サーバー側） | `companion-required=false` 維持 |
| 10 | `fugu-companion-client` | Companion 共有 HUD / 通信プロトコル契約 | `FCS1`/`FCI1`/`FCM1`/`FCA1`/`FCT1`/`FCR1`/`FSH1`/`FSA1`/`FRH1` |
| 11 | `fugu-companion-fabric` | Fabric 26.2 Companion クライアント Mod | `0.1.6-S9`・`src/clientBot/` 完全隔離 |
| 12 | `fugu-vault-bridge` | VaultUnlocked 互換ブリッジ | 同期 deposit は設計どおり拒否 |
| 13 | `fugu-rewards-bridge` | 報酬 4 種（オンライン/デイリー/実績/ログイン）→ Core | `B-141` で境界・二重付与対策 |
| 14 | `fugu-discord-hub` | S4 Discord リンク・双方向チャット・絵文字・会話まとめ | 検証テスト中は link 一時 off |
| 15 | `fugu-test-harness` | E2E / 障害注入テストハーネス | `CoreFaultIntegrationTest` 等 |
| 16 | `fugu-jobs-bridge` | Jobs Reborn → Core SOURCE＋段階税 `/tax` | `B-141` で累積差分課税化 |
| 17 | `fugu-sign-shop` | S6-F 自作看板店（公開検索・売り切れ通知） | `B-143` で先ホールド＆排他堅牢化 |
| 18 | `fugu-player-ux` | 地上 RTP・魔法の鏡・ペット装備・デスキープ・HUD | `B-143` SINK 統一・`B-156` DeathKeep Lore/PetGear Lv2048・呪い保護 |
| 19 | `fugu-gacha` | 3 リールガチャ・カジノ・宝箱/釣りチケ・session | `B-143` SINK 統一・`B-153` 個別 PDC/本/釣り合算/43種 |
| 20 | `fugu-enchant-bridge` | 非対応 item 拡張エンチャント・防具ブロック | `B-150`/`B-153`/`B-156` 2048LV 実効果/本/`LUNGE`/非破壊 Lore/非同期原子永続化 |
| 21 | `fugu-mob-bridge` | イカれモブ・頭上 HP・密集地パック・日数連動 | `B-135` で死霊ミニオン名札除外 |
| 22 | `fugu-rpg` | 生涯 XP・職業スキル `/js1`/`/js2`・ハント・追いつき | `B-143` でハント報酬イベント連携 |
| 23 | `fugu-media-gateway` | S9 外部 MediaGateway プロセス | 別プロセス・`8787` / playit `58136` |
| 24 | `fugu-media-bridge` | S9 Paper ブリッジ（メタデータ・設定配信のみ） | `/media`・`B-095` 再送対応 |
| 25 | `fugu-proposal-contract` | S10 AI 価格提案の共有契約スキーマ | proposal-only |
| 26 | `fugu-economy-proposal-worker` | S10 経済価格提案ワーカー（TypeSafe `jev-1.13.0`） | DB 資格情報なし・`B-058` |
| 27 | `fugu-proposal-bridge` | S10 Paper 側提案適用ブリッジ | `B-141` で dirty 保護・`±3%` 内側丸め |
| 28 | `fugu-villager-bridge` | 固有トレーダー 9 人・`/shop` 統合店・3D 交渉 UI・村人 Oracle | `B-142` 統合・`B-145`/`B-151` 全 9 商人 3D v2＆Sarashina AI・`B-149` 闇市レイド査定 |
| 29 | `fugu-bags` | 自作レアリティ別バックパック（9〜54 枠） | `B-143` 原子的保存・`B-156` `BagCurseSpi`/呪い封鎖/非破壊 Lore |
| 30 | `fugu-command-hub` | `/menu` クリックハブ・`/bukka` 物価表示 | `B-142`/`B-143` 導線＆キャッシュ更新・`B-149` `/raid` 導線 |
| 31 | `fugu-trade` | 直接取引 `/trade` GUI（2% 税） | `B-143` 試行単位 FSM・`B-156` 束縛拒否＆呪い/高Lv 警告 |
| 32 | `fugu-auction` | チャット入札 `/auction`（2% 税） | `B-143` で起動ガード・原子的保存 |
| 33 | `fugu-holdings` | サーバー全体保有量集計 v4（`ItemHoldingsCore`） | `B-143` でファントム在庫パージ |
| 34 | `fugu-potions` | 極端ポーション 13 種＆醸造台 | `B-142` で薬屋リラ販売統合 |
| 35 | `fugu-crafting` | クラフト付加効果（affix 12 種）＆作業台レベル＆リロール GUI | `B-143` 染色/修理保護・`B-160` 新 6 種/2 モード SINK リロール/54 枠 GUI/高レア演出 CLOSED PASS |
| 36 | `fugu-soundboard` | 角笛サウンドボード（Discord 音取込・パック配信） | 個人音量対応・パック共存 |
| 37 | `fugu-minion-bridge` | AxMinions 連携＆自動売却・回収 | `B-142` で `FuguServerShop` 依存撤去 |
| 38 | `fugu-market` | 架空株＆為替売買 `/market` | `B-143` でクランプ・FX 自動解除 |
| 39 | `fugu-combat` | Combat Reborn（6 職・48 スキル・進化・鍛冶・458 ノード・かかし） | `B-131`〜`B-136`/`B-152` CLOSED PASS・`B-149` レイド魂/XP・封印書開封 |
| 40 | `fugu-raid` | 多階層ハクスラ脱出レイド（`fugu_raid`・T1〜T3・3 ボス・戦績・`FRH1`） | `B-149` CLOSED PASS（2026-12-06） |

---

## 証拠・監査レポートの置き場

- **`docs/audits/`**: `B-131`〜`B-136`、`B-140`〜`B-156`、`T-PARALLEL-COORD` の検証総括レポート（`*-verification.md`）、単体テストログ（`*-gradle-test.log` 等）、独立パトロール監査（`*-patrol-*.md`）、Visual QA（`*-visual-qa.md`）、実クライアント＆2-Bot 証拠スクリーンショット一式。
- **`distribution/spikes/evidence/`**: S0〜S10 縦スライス証跡、`live-test/`（2-Bot 検証 JSON・スクショ）、`real-client/`（実クライアント自動テスト結果）、`s-auction/`（AuctionHousePlugin spike）等の自動生成証拠ディレクトリ（`.gitignore` 管理・ローカル保持）。

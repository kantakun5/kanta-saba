# B-149: Fugu Raid Reborn — Combat Reborn 連携・多階層ハクスラ脱出ダンジョン＆Companion Raid HUD

- **作成日**: 2026-12-05
- **状態**: **CLOSED PASS（2026-12-06・`main` 統合 `bbe88c9`）**
- **作業ブランチ / worktree**: `feat/b149-raid-reborn`（`C:\Users\12100f\.local\share\opencode\worktree\779a04\b149-raid-reborn`）
- **並列レーン ID**: `ses-b149-raid-reborn`
- **前提**: `B-136`（Combat Reborn 6 職・48 スキル・458 ノード）・`B-140`〜`B-146`（経済刷新・`/shop` 統合・純正風 UI デザイン正本）・`T-PARALLEL-COORD`（3 スロット予約キュー）すべて CLOSED PASS。
- **対象環境**: 検証スロット `slot-2` / `slot-3`（`fugu-coord.ps1` 予約キュー経由）および実クライアント検証のみ。**本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・本番プレイヤー DB・秘密ファイルには一切触らない。**

---

## 1. ゴール / 非ゴール

### ゴール
`main` 上で P1 試作（16×16 固定箱・PEACEFUL・敵 0・抽出なし）のまま止まっていた `fugu-raid` を、未マージブランチ `b130-b132-complete`（`e6a7315`）の優良な非同期生成・多階層・P4 直接インベントリ保護/回復基盤を選別移植したうえで、現行 Fugu Platform と完全統合された **高リスク・高リターン多階層ハクスラ脱出ダンジョン** へ刷新する。

1. **体験の軸（ユーザー確定: `1: A+C` / `2: B` / `3: A`）**:
   - `fugu-combat`（6 職・48 スキル・458 ノード・元素反応）が全力で活きる高難度・協力推奨の多階層ダンジョン。
   - 自前装備持ち込み 100% 保護＋レイド戦利品のみ `fugu_raid:raid_loot` PDC タグで直接インベントリ分離（死亡＝戦利品全ロスト／時間切れ＝50% 持帰り）。
   - ボス・エリート・金庫から出る「未鑑定スキル封印書」「鑑定アーティファクト」「横断レア品」も現物持ち帰り制とし、ハクスラ掘りと脱出スリルを直結する。
2. **空間・移動・UI 刷新**:
   - 部屋種別ごとの可変天井高（通路 5 / 通常 6 / 大広間 7 / ボスアリーナ 9）と専用ボスアリーナ（20×20×9）を導入。
   - 日照センサーの誤爆移動を廃止し、専用リフト盤（右クリック起動＋2 秒演出）へ刷新。
   - `/menu` 導線＋マイクラ純正風 `/raid` ロビー＆パーティ GUI＋`MINECRAFT-UI-DESIGN-SYSTEM.md` 準拠の Companion Raid HUD（独立チャネル `fugu:raid_hud_s2c` `FRH1` v1）を実装。
3. **他セッション並列競合の最小化**:
   - 稼働中の `ses-b147-ui-mockups`・`ses-b148-inv-ui` と `fugu-companion-client` / `fugu-companion-fabric` が重複するため、Companion 側は新規独立パッケージ（`dev.fugu.companion.client.raid.*` / `RaidHudOverlay` 等）と最小フック数行のみに分離し、マージ時の競合を極小化する。

### 非ゴール
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit、本番プレイヤー DB・`bags.yml` への接触。
- 廃止済み `fugu-server-shop` の復活、または `b130-b132-complete` ブランチの丸ごとマージ（旧 Jukebox / 旧 156 バグ修正は持ち込まない）。
- 作業ブランチ上での `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の編集（`merge` 統合時にのみ更新）。
- UAC（管理者昇格）を要する操作。

---

## 2. ロックした判断（ユーザー確定仕様・2026-12-05）

| 項目 | 確定仕様 |
|---|---|
| **難易度＆制限時間** | **Tier 1（偵察）**: 2 階層・15 分（900s）<br>**Tier 2（潜入）**: 3 階層・20 分（1200s）<br>**Tier 3（深層＋変異）**: 3 階層＋変異（Mutator）・25 分（1500s） |
| **入場コスト（SINK 焼却）＆CD** | **高額ハイリスク制**（100% `postSinkChargeAsync` 焼却・生成失敗時は自動返金）：<br>T1: **1,000 コイン**（CD 10 分） / T2: **5,000 コイン**（CD 15 分） / T3: **15,000 コイン**（CD 30 分） |
| **1 周の換金お宝期待額** | **一攫千金レンジ（10k〜80k）**＋ハクスラ報酬（バニラ鉱石大量換金は廃止し、専用鑑定アーティファクト 4 ティアへ統一）：<br>T1: **10,000〜15,000** / T2: **25,000〜40,000** / T3: **50,000〜80,000** |
| **敵・ボス HP スケール（ソロ基準）** | **高難度・協力推奨**（パーティ **+1 人ごとに +55%**）：<br>T1: 雑魚 90〜150 / エリート 450〜600 / ボス **2,000**<br>T2: 雑魚 180〜320 / エリート 900〜1,300 / ボス **4,500**<br>T3: 雑魚 320〜550 / エリート 1,600〜2,400 / ボス **8,000** |
| **抽出防衛＆ダウン蘇生** | **本抽出**: 15 秒アラーム防衛戦（増援ウェーブあり）<br>**予備抽出**: 8 秒（鍵 or 条件付き）<br>**パーティ時ダウン**: HP 0 で 15 秒間ダウン状態、味方が接近救助で復帰（時間切れ/全滅で死亡確定＝戦利品全ロスト） |
| **階層移動** | **専用リフト盤**（右クリック起動・2 秒演出。中間階は右クリック＝上階／シフト＋右クリック＝下階。戦闘中のジャンプ/しゃがみ誤爆ゼロ） |
| **ボス報酬分配** | ボスへ **1% 以上与ダメの参加者全員** へ「未鑑定スキル封印書」を個別ドロップ（現物 `raid_loot`・脱出持ち帰り必須→帰還後右クリック開封で `fugu-combat` 仮想倉庫へ） |
| **インベントリ分離・保護** | P4 契約維持（42 スロット走査、`fugu_raid:raid_loot`＋`fugu_raid:raid_run_id`、自前装備 100% 保護・`DeathKeep` 非発動、`pending-recoveries.yml` 原子回復、郵便フォールバック、`FuguBags` ロック無リーク遮断） |
| **UI/HUD デザイン規約** | `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` 厳守（`/menu` 準拠・非ネオン・`McUiPalette`/`McGuiChrome`）。独立チャネル `fugu:raid_hud_s2c`（`FRH1` v1・最大 32KB） |
| **互換性契約** | 既存 `HelloC2S` / `FCS1` / `FCI1` / `FCM1` / `FCA1` / `FCT1` / `FCR1` / `FSH1` / `FSA1` プロトコル無変更。`companion-required: false` 維持。Bot テストは `src/clientBot/` 隔離（本番 JAR 混入 0） |

---

## 3. Wave ＆ レーン分割（並列・モジュール非重複）

- **指揮官**: Gemini 4 Neon（設計・計画・割当・進捗管理・最終受入判断に専念）
- **爆速実装係**: `ag-local-bridge/gemini-4-hydrogen`（サブエージェント並列実行）
- **独立パトロール**: `ag-local-bridge/gemini-4-neon`（各 Wave 完了後に実装担当と分離して検証）

### Wave 1: 基盤選別移植・可変高空間・専用リフト・ロビー/パーティ GUI・`/menu` 導線
| レーン | 担当 | 対象モジュール | 内容 |
|---|---|---|---|
| **1A** | Hydrogen | `fugu-raid` | `e6a7315` から非同期合成・3ms/tick バッチ・多階層・`BlockData` preflight・36 種部屋骨格・P4 42 スロット保護/回復基盤を選別移植。旧 P1 単層互換とバニラ鉱石換金前提を整理。部屋種別ごとの可変天井高（通路 5 / 通常 6 / 大広間 7 / ボスアリーナ 9）＋`BOSS_ARENA` セル導入。日照センサー移動を専用リフト盤（右クリック 2 秒演出）へ刷新。`RaidTier`（T1/T2/T3）、パーティ編成＆マイクラ純正風 `/raid` ロビー GUI・全員同時突入を実装。 |
| **1B** | Hydrogen | `fugu-command-hub` | `plugin.yml` に `FuguRaid` softdepend 追加、`HubCatalog` slot 50 に「レイド（`/raid`）」ボタン追加、`HubCatalogTest` 更新。 |
| **検証 1** | Neon Patrol | Wave 1 全体 | 独立コード監査（P0/P1=0）＋ `:fugu-raid:test` / `:fugu-command-hub:test` 全 PASS。 |

### Wave 2: Combat Reborn 連携・3 難易度・役割モブ・固有ボス 3 体 ＋ Companion Raid HUD 基盤
| レーン | 担当 | 対象モジュール | 内容 |
|---|---|---|---|
| **2A** | Hydrogen | `fugu-raid` | 3 難易度×人数（+55%/人）スケーリング、役割別モブ（前衛/狙撃/デバフ/警報スカウト）、高天井ボスアリーナ（20×20×9）と固有ボス 3 体（T1 施設監督機「アイアン・ウォーデン」/ T2 古書庫司書長「アーク・リッチ」/ T3 炉心王「フォージ・タイタン」：予兆 AoE・突進・召喚・封印柱・2 フェーズ激昂）、サーバー側 `fugu:raid_hud_s2c`（`FRH1` v1）配信サービス実装。 |
| **2B** | Hydrogen | `fugu-combat` | レイドエリート/ボス討伐時のソウル回復（+50）・戦闘/職 XP 連携（`fugu_raid_elite` / `fugu_raid_boss` 対応）、および帰還後開封の「未鑑定スキル封印書」抽選 API（`RaidCombatRewardService` 登録：自職優先・ボス高レア/必殺技率・仮想倉庫/郵便フォールバック）を実装。 |
| **2C** | Hydrogen | `fugu-companion-client`, `fugu-companion-fabric` | `dev.fugu.companion.client.raid.*`（`RaidHudProtocolCodec` `FRH1` v1・`RaidHudSnapshot`・`RaidHudLayoutMath`）および `RaidHudOverlay` / `RaidHudNetworking` を `MINECRAFT-UI-DESIGN-SYSTEM.md` 準拠（非ネオン・`McUiPalette`/`McGuiChrome`）で独立実装（残時間・階層・簡易ミニマップ・推定戦利品額・ボス HP・抽出進捗）。`FuguCompanionClient` へは最小フックのみ追加。 |
| **検証 2** | Neon Patrol | Wave 2 全体 | 独立監査（P0/P1=0）＋ `:fugu-raid:test :fugu-combat:test :fugu-companion-client:test :fugu-companion-fabric:test` 全 PASS（`BOT_HITS=0`・WCAG AA ≥4.5:1・ゼロ重複レイアウト検証）。 |

### Wave 3: 脱出防衛戦・探索ギミック・Tier 3 変異（Mutator）・ダウン 15 秒救助
| レーン | 担当 | 対象モジュール | 内容 |
|---|---|---|---|
| **3A** | Hydrogen | `fugu-raid` | 鍵部屋金庫（フロア内ドロップ鍵で解錠）、ブレーカー封印解除、本抽出 15 秒アラーム防衛戦（増援ウェーブ）＆予備抽出 8 秒条件、呪いの祭壇（敵強化＆戦利品倍率 UP）、アンブッシュ部屋、Tier 3 変異（暗闇強化／敵迅速／トラップ増量／エリート増量）、パーティ時ダウン＆15 秒接近救助システム、`FRH1` へのアラーム/ダウン/変異ステータス配信。 |
| **3B** | Hydrogen | `fugu-companion-client`, `fugu-companion-fabric` | `FRH1` 拡張フィールドのアラーム防衛バー・ダウン中＆味方救助距離インジケーター・変異バッジ表示を純正風デザインで実装。 |
| **検証 3** | Neon Patrol | Wave 3 全体 | 独立監査（P0/P1=0）＋全対象モジュール単体テスト PASS。 |

### Wave 4: ハクスラ報酬 4 系統・闇市ザン換金・高額 SINK 入場料＆CD・戦績・総合実機検証
| レーン | 担当 | 対象モジュール | 内容 |
|---|---|---|---|
| **4A** | Hydrogen | `fugu-raid` | 4 系統報酬実装：(1) 専用鑑定アーティファクト 4 ティア（T1 10k〜15k / T2 25k〜40k / T3 50k〜80k 期待レンジ、`fugu_raid:artifact_id`/`artifact_value_minor`/`artifact_tier` PDC）、(2) 未鑑定スキル封印書（ボス 1% 与ダメ全員個別ドロップ・脱出後右クリック開封）、(3) 横断レア品（`fugu-potions`/`fugu-gacha`/`fugu-crafting` softdepend）、(4) レイド戦術品（鍵・応急キット・脱出フレア）。高額 SINK 入場料（1k/5k/15k・失敗時自動返金）＆CD（10/15/30 分）、永続戦績・ランキング・ロビー戦績 GUI 実装。 |
| **4B** | Hydrogen | `fugu-villager-bridge` | 闇市ザン（`blackmarket`）での脱出済みレイド鑑定アーティファクト査定買取対応（`artifact_value_minor` で `postSourceRewardAsync` 決済）、および未脱出 `fugu_raid:raid_loot`・封印書・レイド鍵の売却拒否ガード（`TraderEnchantments` / `TraderSellService`）。 |
| **検証 4** | Neon Patrol + 指揮官 | 全モジュール | 全対象モジュール単体テスト PASS、独立パトロール P0/P1=0、`slot-2`/`slot-3` 予約キュー経由で 2-Bot ライブテスト 2 回連続 PASS ＋ 実クライアント OpenGL スクショ 2 回連続 PASS ＋ Visual QA 合格。 |

---

## 4. 完了条件

- [x] Wave 1〜4 全レーンの実装完了と独立パトロール（Gemini 4 Neon / Claude Sonnet 5.5）合格（P0=0 / P1=0）。
- [x] 触った全モジュール（`fugu-raid`, `fugu-command-hub`, `fugu-combat`, `fugu-villager-bridge`, `fugu-companion-client`, `fugu-companion-fabric`）のクリーン単体テスト全 PASS（144 スイート / 809 テスト全緑、ログを `docs/audits/2026-12-05-B-149-gradle-test.log` へ保存、`BOT_HITS=0`）。
- [x] `fugu-coord.ps1` 予約キュー経由で検証スロット `slot-3` へステージ配備し、2-Bot ライブテスト（ロビー/パーティ・高額 SINK 入場・リフト移動・ボス戦＆封印書分配・抽出防衛・帰還開封＆ロビー換金・戦績 CD・死亡保護）**2 回連続 PASS**＋スクショ保存。
- [x] 実クライアント自動検証（`real-client-test.ps1`）でマイクラ純正風 `/raid` ロビー GUI・高天井ボスアリーナ・専用リフト・Companion Raid HUD の OpenGL スクショを撮影し、独立 Visual QA（R4 最終 PASS, P0/P1=0）合格＆2 回連続 PASS。
- [x] `docs/audits/2026-12-05-B-149-verification.md` へ検証結果・実測値・スクショ対応表・未実施（ユーザー目視）事項を記録。
- [x] 本番 `26.2 - コピー`・`pins.json`・秘密ファイル・本番プレイヤー DB 未変更、UAC 操作 0、残留プロセス 0。
- [x] `fugu-coord.ps1 acquire -Resources merge` 経由で `main` へ安全統合（`bbe88c9`、統合後 6 モジュール単体＋`compileClientBotJava` 全 PASS）し、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新後、本計画書を `CLOSED` 化。

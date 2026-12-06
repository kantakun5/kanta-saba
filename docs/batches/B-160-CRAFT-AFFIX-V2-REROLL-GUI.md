# B-160 — クラフト付加効果 v2（新 6 種・2 モード SINK リロール・/menu 準拠 GUI・高レア演出）

状態: **CLOSED（PASS）**（2026-12-06 完了。単体 82/82 PASS・独立パトロール Round 2 PASS・`slot-2` `craft-affix` 16/16 2 連続 PASS。本番未配備）  
関連: [B-068](B-068-CRAFT-AFFIX.md) / [B-086](B-086-CRAFT-TUNING.md) / [B-140](B-140-ECONOMY-WAVE0-STOPBLEED.md) / [B-143](B-143-ECONOMY-WAVE3-HARDENING.md) / [文言表](../design/CRAFT-AFFIX-COPY.md) / [UI デザイン正本](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)

---

## 1. ゴール / 非ゴール

### ゴール
1. **新アフィックス 6 種追加（計 12 種）**: ヘルメット・チェストプレートの 1 枠問題（従来 `耐久+` のみ）と武器・道具の候補不足を解消し、全 13 対象装備で 3〜6 種の候補プールを確保する。
2. **2 モード SINK リロール（付け直し）**: 既存付加付き装備に対し、ふぐコイン 100% SINK 消費で「全体リロール（レア＋効果）」と「効果だけリロール（レア維持）」を実行できるようにする。
3. **`/craftlevel` 54 枠 `/menu` 準拠 Paper チェスト GUI**: 作業台レベル進捗バー・排出確率表・12 種アフィックス図鑑・リロール台・ヘルプを 1 画面群で閲覧・操作できるようにする（`/menu` の既存「作業台レベル」ボタンからそのまま起動）。
4. **高レア作成＆リロール演出**: Rare / Epic / Legendary 作成・リロール時の音・パーティクル・チャット強調通知を実装する（シフト一括時はバッチ内最高レア 1 回のみ再生）。
5. **品質ゲート完遂**: `:fugu-crafting:test` 全 PASS、独立パトロール PASS、検証空きスロットで `craft-affix` ライブテスト 2 回連続 PASS、証拠ログ・スクショを `docs/audits/2026-12-06-B-160-verification.md` に記録する。

### 非ゴール
- `fugu-villager-bridge`（ポッケ買取保護/査定）および `fugu-combat`（`WeaponPowerMath` の槍・銅武器対応）の改修（他セッションとモジュール競合を避けるため Phase 2 へ分離）。
- `fugu-companion-client` / `fugu-companion-fabric` の専用画面追加（今回は Paper 54 枠チェスト GUI で非 Mod プレイヤー含め全員対応）。
- 作業台レベル閾値（`0/20/60/150/300`）・レア重み（Lv1 `60/25/10/4/1`、Lv5 `40/30/18/9/6`）・枠数（C1/U1/R1(50%で2)/E2/L2）の変更。
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・本番 DB の変更。

---

## 2. ロックした判断（ユーザー確認済み仕様・数値）

### 2.1 新アフィックス 6 種（すべて `config.yml` で調整可）

| id | 表示名 | 対象装備 | C / U / R / E / L (%) | 実装方式・安全制約 |
|---|---|---|---|---|
| `health` | 最大体力+ | 頭・胴・脚 | 2 / 4 / 6 / 8 / 12 | `Attribute.MAX_HEALTH` (`add_scalar`)・部位別キー `affix_health_head` / `affix_health_chest` / `affix_health_legs` |
| `defense` | 防御+ | 頭・胴・脚・足 | 1 / 2 / 3 / 4 / 6 | `EntityDamageEvent` で装備中防具 4 部位の `defense` 合計を軽減（**合計上限 20%** `defense-max-percent`）。`FALL`/`VOID`/`SUICIDE`/`KILL`/`STARVATION`/`CUSTOM`/`WORLD_BORDER` 除外 |
| `knockback` | ノックバック耐性 | 頭・胴・脚 | 5 / 8 / 12 / 16 / 20 | `Attribute.KNOCKBACK_RESISTANCE` (`add_number` = `percent/100.0`)・部位別キー `affix_kb_head` / `affix_kb_chest` / `affix_kb_legs` |
| `haste` | 攻撃速度+ | 剣・斧・メイス・槍 | 3 / 5 / 8 / 11 / 15 | `Attribute.ATTACK_SPEED` (`add_scalar`)・キー `affix_haste` / `mainhand` |
| `crit` | 会心+ | 剣・斧・メイス・槍・弓・クロスボウ | 3 / 5 / 8 / 11 / 15 | `EntityDamageByEntityEvent` で確率発動、与ダメ **×1.35**（`crit-damage-multiplier`）＋小粒子＆音。矢は `EntityShootBowEvent` 時に矢 PDC (`fugucrafting:arrow_crit`) へ記録し持ち替え悪用を遮断 |
| `reach` | 採掘リーチ+ | ツルハシ・シャベル・クワ・斧 | 4 / 6 / 10 / 14 / 20 | `Attribute.BLOCK_INTERACTION_RANGE` (`add_scalar`)・キー `affix_reach` / `mainhand` |

### 2.2 既存 PDC 後方互換（破壊厳禁）
- 名前空間 `fugucrafting`、既存アイテム PDC 6 キー（`affix_v=1`, `affix_rarity`, `affix_body`, `affix_lore_tail`, `affix_lore_stamp`, `affix_lore_mark`）および既存属性キー 4 種（`affix_attack`, `affix_mining`, `affix_move_legs`, `affix_move_feet`）は **変更しない**。
- 新設 PDC キー:
  - アイテム: `fugucrafting:affix_rerolls`（INTEGER、既定 0、リロール済み回数）
  - 矢エンティティ: `fugucrafting:arrow_crit`（INTEGER、発射時の弓/クロスボウの `crit` %）
- `defense` は `Attribute.ARMOR` 属性モディファイアを **付けない**（イベント軽減のみ）。これにより `fugu-player-ux`（`PetGearItems` / `PetAffixBody`）および `fugu-combat`（`WeaponPowerMath`）の既存契約を一切壊さない。

### 2.3 リロール仕様（100% SINK・`config.yml` 調整可）
- **対象条件**: すでにクラフト付加効果 (`affix_body`) がある対象装備のみ。回数上限なし。**`craft_count` は絶対に増やさない**。
- **モード 1 — 全体リロール (`FULL`)**: 現在の作業台レベル重みでレアリティ＋効果を再抽選。
  - 料金: 初回 **500 コイン**、回数 `n`（0 始まり）ごとに `round(500 × 1.5^n)`、上限 **5,000 コイン**。
  - **誤爆ガード**: 現在 `EPIC` または `LEGENDARY` の装備に対する全体リロールは、GUI で **2 クリック確認**（1 回目で確認待機＋警告表示、10 秒以内の 2 回目で実行）を必須にする。
- **モード 2 — 効果だけリロール (`KEEP_RARITY`)**: 現在のレアリティと枠数を維持し、効果の種類のみ再抽選（可能な限り直前と別構成になるよう最大 8 回再抽選）。
  - 基本料: C `500` / U `800` / R `1,500` / E `3,000` / L `6,000` コイン、回数 `n` ごとに `round(base × 1.5^n)`、上限 **基本料 × 5 倍**。
- **経済・スレッド・抜け道安全要件**:
  - 課金は `CurrencyService.postSinkChargeAsync`（100% `system:sink`）＋ `ControlPlaneService` ACTIVE 検証＋冪等キー（`fugu-player-ux/EconomyClient` パターン準拠）。
  - プレイヤー単位の `inFlight` ロックで連打・二重課金を遮断。
  - 非同期課金完了後にメインスレッドで **対象スロットのアイテム完全一致（種別・個数・メタ・PDC・耐久）** を再検証し、移動・破棄・ログアウト・プラグイン停止時は **`postSourceRewardAsync` で全額自動返金**。
  - 金床・鍛冶台・砥石・革染色・作業台修理でアフィックスを保持する際、**`affix_rerolls` もセットで引き継ぐ**（修理で両方ありなら採用した側の回数、あるいは max を保持しリセット抜け道を封鎖）。
  - `plugin.yml` に `softdepend: [FuguCore]` を追加し、Core 停止・未導入時は安全に「現在経済システム停止中のためリロールできません」と案内する。

### 2.4 `/craftlevel` GUI（54 枠・`/menu` 準拠）＆ コマンド互換
- **コマンド**:
  - `/craftlevel`: 従来のチャット要約（`作業台レベル: LvN` / `作った数: M 個` / 次まで）を送信しつつ、54 枠メイン GUI を開く（既存 `craft-affix.mjs` 100% 互換・`/menu` ボタン即 GUI 化）。
  - `/craftlevel gui` / `/craftlevel reroll`: チャット要約なしで直接 GUI を開く。
  - `/craftlevel text`: チャット要約のみ表示。
  - `/craftlevel help`: 全 12 種対応のヘルプ一覧（チャット）。
- **GUI 画面構成（`/menu` 準拠・暗灰色ガラス板フィラー・非ネオン）**:
  - **メイン画面 (`MAIN`)**: 上段＝作業台レベル情報＋Lv1〜Lv5 進捗バー（各 Lv 確率ツールチップ）／中段＝選択中装備プレビュー（既定メインハンド、下部インベントリクリックで対象装備を切替可）・所持金表示・全体リロールボタン・効果だけリロールボタン／下段＝「付加効果図鑑（全 12 種）」ボタン・「確率表」ボタン・「ヘルプ」ボタン・「閉じる」ボタン。
  - **付加効果図鑑画面 (`CATALOG`)**: 全 12 種をアイコン＋ツールチップ（対象装備・C〜L 数値・効果説明）で一覧表示＋戻るボタン。
  - **確率表画面 (`ODDS`)**: Lv1〜Lv5 のレア排出率（%）とスロット数一覧＋戻るボタン。
- **高レア演出 (`CraftFeedback`)**:
  - `RARE`: 軽快な高音音（`ENTITY_EXPERIENCE_ORB_PICKUP`）。
  - `EPIC`: エンチャント音＋控えめ粒子（`ENCHANT`）＋チャット 1 行通知。
  - `LEGENDARY`: ファンファーレ（`UI_TOAST_CHALLENGE_COMPLETE` 音量控えめ）＋金色粒子（`END_ROD` / `TOTEM_OF_UNDYING` 少量）＋チャット強調通知。
  - シフト一括クラフト時はバッチ内で出た **最高レアリティの演出を 1 回だけ** 再生する。

---

## 3. レーン分割と編成

| Wave / レーン | 担当 | 担当ファイル（非重複） |
|---|---|---|
| **Wave 1A** | 爆速実装係 (`gemini-4-hydrogen`) | `config.yml`, `plugin.yml`, `AffixKind`, `CraftKeys`, `CraftTables`, `CraftTablesLoader`, `AffixRoller`, `AffixEffects`, `AffixItems`, `CraftRules`, `PreserveChoice`, `PreserveListener`, `CraftListener`, `EffectListener`, `CraftFeedback`, `CraftTexts` ＋ 既存・新規単体テスト |
| **Wave 1B** | 爆速実装係 (`gemini-4-hydrogen`) | `RerollMode`, `RerollConfig`, `RerollPricing`, `CraftEconomyClient` ＋ `RerollPricingTest`, `CraftEconomyClientTest` |
| **Wave 2** | 爆速実装係 (`gemini-4-hydrogen`) | `RerollService`, `CraftGuiHolder`, `CraftGui`, `CraftGuiListener`, `CraftLevelCommand`, `FuguCraftingPlugin`, `RerollServiceTest`, `CraftGuiTest`, `docs/design/CRAFT-AFFIX-COPY.md`, `distribution/live-test/scenarios/craft-affix.mjs` |
| **Wave 3** | 独立パトロール (`gemini-4-neon`) | 全差分監査 → `docs/audits/2026-12-06-B-160-patrol.md`（P0/P1/P2 修正後再パトロール） |
| **Wave 4** | 指揮官 (`gemini-4-neon`) | 予約キュー経由ステージ・2-Bot ライブ 2 連続 PASS・実クライアント GUI/演出スクショ証拠・`docs/audits/2026-12-06-B-160-verification.md`・`main` 統合・片付け |

---

## 4. 完了条件

- [x] `:fugu-crafting:test` 全 PASS（19 クラス / 82 テスト / failures=0 / skipped=0。ログ: [2026-12-06-B-160-gradle-test.log](../audits/2026-12-06-B-160-gradle-test.log)）
- [x] 独立パトロール（Gemini 4 Neon XHigh）Round 2 PASS（残存 P0: 0 / P1: 0 / P2: 1 非ブロッカー。報告: [2026-12-06-B-160-patrol.md](../audits/2026-12-06-B-160-patrol.md)）
- [x] 検証スロット `slot-2` で拡張版 `craft-affix` ライブテスト 2 回連続 PASS（Run 1/2 とも 16/16・`fuguVia=0`・復元一致）
- [x] 証跡 JSON・スクリーンショット・検証レポート保存（[2026-12-06-B-160-verification.md](../audits/2026-12-06-B-160-verification.md)）
- [x] 本番サーバー未変更、`main` 統合＆worktree 片付けへ移行

---

## 5. 完了結果（2026-12-06）

- **実装**: Wave 1A/1B（並列）→ Wave 2 → パトロール Round 1 指摘 8 件（P1: 3 / P2: 5）全修正 → Round 2 PASS。
- **実機証跡**: `slot-2` へ `FuguCrafting.jar`（`150,425` bytes / SHA-256 `6E7077A10CA1F938BFC3D101EF1B6E781AC9F43CE1803B1EBFBC152046A5AC7A`）を配置し、`craft-affix` 2 連続 PASS（16/16、`fuguVia=0`、GUI 54 枠・全 12 種ヘルプ・SINK 800 コイン消費＆`affix_rerolls=1` 金床維持を確認）。
- **詳細**: [2026-12-06-B-160-verification.md](../audits/2026-12-06-B-160-verification.md)

---

## 6. Phase 1.1: 実機 Visual QA フォローアップ計画（2026-12-06）

独立マルチモーダル Visual QA（[2026-12-06-B-160-visual-qa.md](../audits/2026-12-06-B-160-visual-qa.md)、判定: PASS 条件付き P0:0 / P1:1 / P2:8）の指摘を受け、ユーザー承認（案 1）に基づき `fugu-crafting` 単独で以下を仕上げる。

### 対象範囲（非重複: `fugu-crafting` + `docs/design/CRAFT-AFFIX-COPY.md` のみ）
1. **P1-1（必須）**: GUI・確認チャットの「レア」→「レアリティ」統一（`レア（レア）`・`現在レア: レア`・`レア+効果を再抽選`・`レア排出確率表` の重複・表記ゆれ解消）。B-068 既存契約（`CraftTexts.levelUp`）および通貨単位 `コイン` は維持。
2. **P2-2**: 付加効果図鑑アイコン・GUI ボタンのバニラ属性ツールチップを Paper 26.2 `DataComponentTypes.TOOLTIP_DISPLAY` で非表示化（プレイヤー装備プレビューのクローンは維持）、フィラーガラス板のツールチップ非表示化。
3. **P2-5**: 排出確率表（メイン上段 Lv ノード・全体リロールボタン・確率表画面）のレアリティ名を Lore と同一の `NamedTextColor` で色分け。
4. **P2-6**: 図鑑の `C/U/R/E/L` 略記を、色付き日本語レアリティ 2 行表記（`コモン / アンコモン / レア`、`エピック / レジェンダリー`）へ改善。
5. **P2-7**: `/craftlevel help` のチャット折り返し崩れ解消（`：` 直後空白なし＋` / ` 区切り＋防具対象短縮 `防具4部位`・`頭・胴・脚`）。

### Phase 1.1 完了条件
- [x] `:fugu-crafting:test :fugu-crafting:jar` 全 PASS（19 クラス / 89 テスト / failures=0 / skipped=0。JAR SHA-256: `DEF5F73129A2A15050579530F2A8A9585C015E88E621E7A364D1D31C62C35931`）
- [x] 独立パトロール（Gemini 4 Neon XHigh）PASS（P0: 0 / P1: 0 / P2: 0。報告: [2026-12-06-B-160-visual-polish-patrol.md](../audits/2026-12-06-B-160-visual-polish-patrol.md)）
- [x] 検証スロット `slot-3` で `craft-affix` ライブテスト 2 回連続 PASS（Run 1/2 とも 16/16・`fuguVia=0`・復元一致）
- [x] 実クライアント再撮影 9 枚（P2-8 写り方改善込み、`reportPass=True`, `fuguErrors=0`）＋独立マルチモーダル Visual QA Round 2（Claude Sonnet 5.5 High）無条件 **PASS（P0: 0 / P1: 0 / Round 1 対象 6 件すべて RESOLVED）**（報告: [2026-12-06-B-160-visual-qa-r2.md](../audits/2026-12-06-B-160-visual-qa-r2.md)）
- [x] `main` 統合・検証スロット配置・worktree 片付けへ移行

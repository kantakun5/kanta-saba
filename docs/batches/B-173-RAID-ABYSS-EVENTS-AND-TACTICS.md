# B-173: Fugu Raid 拡張（Tier 4 深淵・第 4 ボス・遭遇イベント 3 種・新戦術＆変異・パーティ MVP）

作成: 2026-12-06  
状態: **CLOSED PASS（2026-12-06・`main` 統合済み）**（ユーザー承認済み：案 A・数値据え置き）  
対象モジュール: **`fugu-raid` 単独**（他 7 並列レーンと完全ゼロ競合・外部プロトコル/PDC 契約完全後方互換）  
作業ブランチ / worktree: `feat/b173-raid-abyss-events` (`b173-raid-abyss-events`)

---

## 1. 目的とスコープ

`B-149`（Fugu Raid Reborn）および `B-159`（ダンジョン建築・Display Entity 豪華刷新）の上に、最上位エンドコンテンツと全 Tier 横断のローグライク遭遇・戦術・やり込みを **`fugu-raid` 単独** で拡張する。

### 非変更・保護対象
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番プレイヤーデータには一切触れない。
- 他モジュール（`fugu-companion-*`, `fugu-combat`, `fugu-villager-bridge`, `fugu-command-hub` 等）は一切変更しない。
  - **Companion HUD (`FRH1` v1) 互換**: `RaidHudProtocolCodec` は `tier in 1..3` / `floorCount in 1..4` を検証するため、Tier 4 時は wire `tier=3` を送りつつ `tierName="Tier 4 深淵"`・`floorCount=4`・`floorThemeName="4F 深淵聖域"` を配信する。
  - **闇市ザン査定 (`TraderEnchantments`) 互換**: `fugu_raid:artifact_tier` は `1..4` 制約のため、Tier 5 深淵遺物は wire PDC `artifact_tier=4` を維持しつつ `fugu_raid:artifact_display_tier=5` と正確な `artifact_value_minor`（¥22,000〜¥38,000）を格納し、`/raid` ロビー換金と闇市ザン買取の双方で無改造対応する。
  - **封印書 (`RaidSkillRollMath`) 互換**: Tier 4 ボス討伐時は Tier 3 相当ボス産封印書を **2 冊** 付与し、脱出ボーナスも Tier 4 専用値（XP `1,800` / 証 `6`）で `fugu-combat` に渡す。

---

## 2. 確定仕様・数値（ユーザー合意済み）

### 2.1 新難易度 `Tier 4 深淵`＆第 4 テーマ `ABYSS_SANCTUM`
| 項目 | 確定値 |
|---|---|
| 難易度 ID / 表示名 | `TIER_4` / `Tier 4 深淵`（CLI: `tier4`/`tier_4`/`t4`/`4`） |
| 階層構成 | **4F**（`1F FACILITY` → `2F ARCHIVE` → `3F VAULT_FORGE` → `4F ABYSS_SANCTUM`） |
| 制限時間 | **30 分（1,800 秒）**（`TIME_WARP` 変異時は -20% の 24 分） |
| 入場料（SINK） / CD | **¥35,000 コイン / CD 45 分（2,700 秒）** |
| 期待お宝 / Tier 5 遺物 | **¥110,000〜¥180,000** / Tier 5 深淵遺物 5 種（単価 **¥22,000〜¥38,000**、全 25 種） |
| 固有ボス | **深淵の監視者「ヴォイド・ソヴリン」**（`VOID_SOVEREIGN`・ソロ基準仮想 HP **13,000**・PT +55%/人） |
| 深層変異（Mutator） | **2〜3 個**（T3 は 1〜2 個、T1/T2 は 0 個） |
| 部屋テンプレート | `ABYSS_SANCTUM` 13 種＋`VAULT_FORGE_SECONDARY_EXIT` 1 種を追加（計 **53 テンプレート**・274,752 部屋幾何安全不変条件を無緩和維持） |
| Display Entity 装飾 | 深淵コア・銘板・4 柱巨大武器/水晶・浮遊アメジスト＆スカルク演出（部屋上限 10/12/20・全体 `<=320` 厳守） |

### 2.2 第 4 固有ボス「ヴォイド・ソヴリン」3 技
1. **虚空テレポ斬り**（CD 7 秒）: アリーナ内生存プレイヤー背後へ安全座標ワープ＋粒子予兆＋黄色太字 ActionBar 警告＋斬撃（ボス基礎攻撃 ×0.85）＆短時間暗闇。
2. **重力引き寄せパルス**（CD 11 秒）: 範囲内プレイヤーを中央へ弱く引き寄せ（クランプ速度・安全圏除外）＋紫粒子リング＋衝撃波ダメージ（×0.55）。
3. **深淵水晶柱＆Phase 2 暴走**（HP 60% 以下）: Phase 2 移行（攻撃 ×1.20）、`深淵水晶柱` 2 本を召喚（生存中は被ダメ 50% 軽減、全破壊で **5 秒間被ダメ 1.45x ブレイク好機**）＋深淵護衛 2 体召喚（ラン終了/撃破時完全清掃）。

### 2.3 全 Tier 共通ダンジョン遭遇イベント 3 種（`RaidEncounterService`）
1. **迷宮の行商人（仮面の行商人）**:
   - 1 周 1 回、非安全・非ボスの部屋に無敵・AI 停止の `WANDERING_TRADER`＋浮遊 `TextDisplay` を出現（PDC 所有タグ＋チャンクチケット＋終了時完全清掃）。
   - 右クリックで 27 枠 `/menu` 準拠バニラ GUI を開き、**当該ランで拾った未脱出の鑑定品 1 点**を対価に物々交換（戦術補給パック / ソナー＆注射器 / レイド鍵 / パーティ 3 分祝福バフ）。在庫上限付き・連打/複製防止。
2. **呪いの黄金箱（ミミック＆黄金宝箱）**:
   - 1 周 1 箇所（`TREASURE_FEVER` 時は 2 箇所）、未施錠の戦利品チェストを黄金箱に指定し、`TextDisplay`＋回転 Display で可視化。
   - 初開封時に決定論ロール：**65% 大当たり**（上位アーティファクト＋新戦術品を追加投入＆祝福演出）／**35% ミミック出現**（開封キャンセル＆中ボス「トレジャー・ミミック」出現、撃破で確定高レア遺物＋戦術品ドロップ）。
3. **乱入中ボス「深層ハンター」**:
   - 1 周最大 1 回、脅威度 `>= 60%` かつ非安全部屋探索中に警報サイレン＆ActionBar 警告とともに乱入出現。
   - 撃破で **お宝倍率 +20%（`+0.20`）** をラン倍率へ即時加算＋`レイド鍵`＋戦術品＋高レア遺物をドロップ。

### 2.4 新変異（Mutator）4 種追加（全 8 種）
| 変異 ID | 表示名 | 効果 | 報酬倍率 |
|---|---|---|---|
| `BLOOD_MOON` | 血月の狂乱 | レイドモブ＆ボスの攻撃力 +25% | **+25%** |
| `TREASURE_FEVER` | 黄金熱 | 呪いの黄金箱 2 箇所化＋宝箱ボーナス強化 | **+20%** |
| `TIME_WARP` | 時間歪曲 | 制限時間 -20% | **+30%** |
| `GLASS_CANNON` | 諸刃の極意 | レイド内の与ダメ +35% ＆ 被ダメ +35% | **+25%** |

### 2.5 新戦術アイテム 3 種追加（全 5 種・レイド内専用）
1. **`スモークボム` (`smoke_bomb`)**: 右クリックで煙幕展開＋周囲 12m のタゲ解除＋8 秒間 透明化＆移動速度 II＆敵再タゲ抑止（CD 15 秒・1 個消費）。
2. **`探知ソナー` (`sonar_compass`)**: 右クリックで同階の最寄り未開宝箱/ギミック/脱出の方角＆距離を ActionBar＋粒子トレイルで案内（3 回使用可・CD 3 秒）。
3. **`蘇生注射器` (`revive_syringe`)**: ダウン中の仲間（4m 以内）へ右クリック（または空気右クリック）で即時蘇生（HP 60% 回復＋3 秒間無敵保護・1 個消費）。

### 2.6 パーティ MVP リザルト＆戦績 GUI 拡張
- `RaidMvpTracker` でラン中の **与ダメージ / 獲得お宝額 / 救助回数 / 討伐数** を計測し、脱出完了およびラン終了時にパーティ MVP リザルトを表示。
- `RaidLobbyGui` を 4 難易度カード（slots `10, 12, 14, 16`）へ拡張し、`RaidStatsStore` / `RaidStatsGui` に Tier 4 最速タイム＆CD を追加（既存 `raid-stats.yml` v1 と完全後方互換）。

---

## 3. 検証・完了ゲート（全項目 PASS）
1. **単体テスト全 PASS**: `:fugu-raid:test :fugu-raid:jar --rerun-tasks --no-daemon` → **50 suites / 407 tests / 0 failures**（全 53 テンプレート 274,752 部屋網羅検証含む、`docs/audits/2026-12-06-B-173-gradle-test.log`、JAR SHA-256 `2291B02C35DE9E9E8648E7DEC20C01354F869E6CE93CBE27D49973DE0EF5EC1E`）。
2. **独立パトロール監査 PASS**: Round 3 **PASS（P0: 0 / P1: 0 / P2: 0）**（`docs/audits/2026-12-06-B-173-patrol.md`）。
3. **実機ライブテスト 2 回連続 PASS**: `slot-3` にて `b173-raid-abyss-events` 2 回連続 5/5 PASS（`142225`, `142536`、`fuguVia=0`、残留エンティティ 0）＋ `slot-2` にて `b149-raid-reborn` 回帰 5/5 PASS（`135049`）。
4. **実クライアント OpenGL 撮影＆独立マルチモーダル Visual QA PASS**: `slot-2` にて `real-client-test.ps1 -Scenario raid-reborn` 2 回連続 8/8 PASS（`135615`, `135740`、`fuguErrors=0`）＋ 独立マルチモーダル Visual QA Round 3 **PASS（P0: 0 / P1: 0 / P2: 6）**（`docs/audits/2026-12-06-B-173-visual-qa.md`, `docs/audits/2026-12-06-B-173-verification.md`）。
5. **安全な `main` 統合＆片付け**: `merge` リース取得 → `main` マージ → `STATUS.md` / `NEXT-CONTEXT.md` 更新 → 統合回帰テスト → リース解放・`lane-done`・worktree 片付け。

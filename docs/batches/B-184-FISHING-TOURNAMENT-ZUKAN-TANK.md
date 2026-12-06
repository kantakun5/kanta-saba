# B-184: 本格釣り＆フィッシング大会・魚図鑑・拠点水槽ディスプレイ＆専用UI・`/menu`統合（`fugu-fishing` 新設）

作成: 2026-12-06  
更新: 2026-12-06（ユーザー仕様・数値確定）  
状態: **CLOSED（PASS・2026-12-06）**  
対象モジュール: **`fugu-fishing`（新設）** ＋ **`fugu-command-hub`**（`/menu` `adventure` カテゴリ登録） ＋ **`fugu-companion-client` / `fugu-companion-fabric`**（石造り専用画面 `FishingTerminalScreen`）  
作業ブランチ / worktree: `feat/b184-fishing-zukan-tank` / `C:\fugu-wt\wt-b184-fishing`  
レーン ID: `ses-b184-fishing`  
詳細設計メモ: [2026-12-06-B-184-design.md](../audits/2026-12-06-B-184-design.md)

---

## 1. ゴール / 非ゴール

### ゴール
- 「まったりソロ収集 × 拠点アクアリウム＆魚拓装飾 × みんなで大会＆ナブラ釣り」を実現する独立プラグイン **`fugu-fishing`** を新設する。
- 既存の釣りガチャチケット抽選（`fugu-gacha` `GachaFishingListener`）、2048LV 宝釣り/入れ食い（`fugu-enchant-bridge`）、生活ルーン（`fugu-combat`）と **100% 共存し、カスタム魚の増殖複製を完全封鎖**したうえで宝釣り Lv の天井付きボーナスを反映する。
- オーバーワールド水辺に加え、**ネザー溶岩釣り＆エンド水辺の特殊魚枠**を 35 種カタログへ組み込む。
- **Companion 石造り専用端末（`FishingTerminalScreen`・`442×256`・`MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠）** と **非 Mod / `/fish classic` 54 枠チェスト GUI** を両立し、**`/menu`（`HubCatalog` `adventure` カテゴリ＋`FishingHubPanelProvider` インラインパネル）** へ統合する。

### 非ゴール（このバッチでやらないこと）
- `fugu-gacha` / `fugu-enchant-bridge` / `fugu-combat` / `fugu-villager-bridge` 等のコードは編集しない。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・本番プレイヤーデータ・Discord 進捗投稿には触れない。
- `companion-required: false` を厳守する。

---

## 2. 確定仕様と数値テーブル（2026-12-06 ユーザー確定）

### 2.1 カスタム魚カタログ（全 35 種・5 レア度・オーバーワールド水辺＋ネザー溶岩＋エンド水辺）

| レア度 | 種類数 | 基本出現率 | サイズ幅 (cm) | 基本売値 (コイン) | 主な生息エリア例 |
|---|---:|---:|---|---:|---|
| **Common** | 12 種 | 52.0% | 15〜55 cm | 60〜130 | 川・海・暖海・冷海・沼・ジャングル・氷原・洞窟・ネザー溶岩（1 種） |
| **Uncommon** | 10 種 | 27.0% | 30〜90 cm | 180〜350 | 同上＋夜限定・ネザー溶岩（1 種） |
| **Rare** | 7 種 | 14.0% | 50〜150 cm | 500〜950 | 海・川・洞窟・雨限定・ネザー溶岩（1 種）・エンド水辺（1 種） |
| **Epic** | 4 種 | 5.5% | 90〜260 cm | 1,500〜2,800 | 深海・冷海・ネザー溶岩（1 種）・エンド水辺（1 種） |
| **Legendary** | 2 種 | 1.5% | 180〜450 cm | 5,000〜8,500 | 伝説の黄金フグ王（暖海/海・雨夜）、星海のクジラ（エンド水辺 / 海・雷雨夜） |

- **サイズ倍率査定**: 基準中央サイズ比 `0.7x〜1.8x`（ネザー溶岩・エンド系は同レア帯の上位売値）。
- **2048LV 宝釣りボーナス（非増殖）**: `caughtItem` を置換せず独立付与することで `RangedEnchantListener` / `LifeRuneListener` のクローン複製を完全防止。そのうえで宝釣り Lv（上限 2048）に応じて最大 **Rare 以上出現率 +5% ＆ サイズ下限 +10%** の天井付きボーナスを付与。
- **魚影スポット（ナブラ）**: 水面・溶岩面に 90 秒間パーティクルの輪が出現し、中で釣ると **Rare 以上率 +10% ＆ 食いつき待ち時間 -25%**。
- **ワールド最大記録（サーバー歴代 1 位）**: 魚種別最大サイズを永続保存し、更新時は全体速報＆`/fish rank`・専用 UI「記録」タブで閲覧可能。

### 2.2 引き上げミニゲーム＆釣り餌（SINK）
- **引き上げミニゲーム（Rare 以上発動・`/fish toggle minigame` で ON/OFF 可）**:
  - ActionBar 15 マスの緑ゾーンへ 6 秒以内に 3 回右クリック成功で **サイズ +15%〜+35% ＆ 売値 +30%**（ヒット音階上昇＋水しぶき演出）。
  - 失敗・時間切れでも魚は消えず通常サイズで釣獲（ストレスゼロ設計）。
- **専用釣り餌（`/fish shop`・SINK）**:
  - ミミズ餌: **50 コイン / 10 個**（Rare 以上率 +3%）
  - 発光ルアー: **250 コイン / 10 個**（夜・洞窟・深海系重み強化＆Rare 以上率 +4%）
  - 耐火マグマ餌: **400 コイン / 10 個**（ネザー溶岩魚 Rare 以上率 +8%＆食いつき短縮 -20%）
  - 黄金撒き餌: **800 コイン / 5 個**（サイズ平均 +20%＆Legendary 枠 +1%）

### 2.3 魚図鑑・市場買取・経済安全上限
- **魚市場買取**: `CurrencyService` 経由（一意 `IdempotencyKey`・失敗時アイテム返却/ロールバック保証）。
- **日次売却上限**: **25,000 コイン/日**（02:00 JST リセット、上限到達後も図鑑・水槽・保管は継続可）。
- **AFK 釣り対策**: 同一ブロック座標＆同一視点の 15 連続釣獲でカスタム魚＆大会スコアを一時停止（移動または視点回転で即時解除）。
- **図鑑コンプ報酬（1 回限り・受取式または自動申請可）**:
  - 10 種: **2,000 コイン** / 20 種: **5,000 コイン** / 30 種: **12,000 コイン** / 全 35 種: **30,000 コイン＋称号「海神の釣り師」**。

### 2.4 生きている拠点水槽＆サイズ比例魚拓ディスプレイ（Display Entity）
- **ガラス水槽キット（5,000 コイン SINK）**: `BlockDisplay`（ガラス枠・砂利・海草/サンゴ）＋泡パーティクル＋**最大 5 匹のカスタム魚が楕円軌道で滑らかに泳ぐ `ItemDisplay`（10-tick 補間）**＋`TextDisplay` 銘板。
- **魚拓フレーム（1,500 コイン SINK）**: 壁掛け木額縁＋和紙背景（`BlockDisplay`）＋**サイズ cm に比例してスケール変化する `ItemDisplay`（`0.45x〜1.45x`）**＋`TextDisplay`（魚名・cm・kg・釣獲者・日付）。
- **上限・保護**: 1 人最大 **6 台**、レイドワールド（`fugu_raid*`）設置禁止、非所有者・爆発・ピストン・背面/足元ブロック破壊から Fail-Closed 保護、Shift+左クリックで安全回収（格納魚も全返却）、`setPersistent(false)`＋PDC 管理＋`EntitiesLoadEvent` 再同期で孤立エンティティ 0。

### 2.5 10 分間フィッシング大会（`/fish tourney`）
- 毎時 00 分自動開催（オンライン 2 名〜・設定/admin で 1 名テスト可）＋ `/fish tourney vote` 投票開始（CD 30 分）。
- 3 種目ローテーション: ①最大サイズ部門 / ②合計レアポイント部門 / ③指定魚種ハンティング部門。
- BossBar リアルタイム Top 3＆終了時花火発表。報酬: **1 位 5,000 / 2 位 2,500 / 3 位 1,200 / 参加賞 500 コイン**（最低 1 匹釣獲）。

### 2.6 専用 GUI ＆ `/menu` 統合
- **Companion 石造り専用端末（`FishingTerminalScreen`）**: `MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠（`442×256` 2 コンテナ石面＋木製ヘッダ＋上端クリエイティブ式 6 タブ `図鑑 / 売却 / お店 / 記録 / 大会 / 水槽`・非ネオン・1.0x 日本語・Mojang 紫枠ツールチップ・`旧GUI` 切替）。通信チャネル `fugu:fishing_s2c`（`FFI1` v1）/ `fugu:fishing_c2s`（`FFA1` v1）。
- **非 Mod / `/fish classic` 54 枠チェスト GUI**: 全機能をバニラでも完結可能（`#3F3F3F` タイトル・非ネオン・クリック保護＆連打デバウンス）。
- **`/menu` 統合**: `fugu-command-hub` の `HubCatalog` `adventure` カテゴリ（ホームおすすめ枠は現状維持）へ `fishing` を追加し、`fugu-fishing` 側で `FishingHubPanelProvider`（`HubPanelProvider` SPI）を登録して `/menu` 内インライン状況表示＆ワンクリック起動を提供。

---

## 3. ロックした判断（契約・互換性・安全制約）

1. **既存釣り完全非破壊**: `PlayerFishEvent` をキャンセルせず、`caughtItem` を事前上書きしない（`GachaFishingListener` / `RangedEnchantListener` / `LifeRuneListener` 非干渉・2048LV 非増殖）。
2. **PDC 契約（B-185 料理ソフト連携・不変キー）**:
   - `fugu_fishing:fish_id` (STRING)
   - `fugu_fishing:rarity` (STRING: `COMMON` / `UNCOMMON` / `RARE` / `EPIC` / `LEGENDARY`)
   - `fugu_fishing:size_cm` (DOUBLE)
   - `fugu_fishing:weight_kg` (DOUBLE)
   - `fugu_fishing:catcher_uuid` (STRING)
   - `fugu_fishing:caught_at` (LONG epoch ms)
3. **永続化**: `plugins/FuguFishing/fishing.db`（SQLite WAL、`synchronous=FULL`、起動時 `PRAGMA integrity_check`）。
4. **Companion 隔離**: `src/clientBot` 隔離（本番 JAR `BOT_HITS=0` / `JIJ_BOT_HITS=0`）、`companion-required: false` 厳守。
5. **経済整合**: `CurrencyService`（`postSourceReward` / `postSinkCharge` / `getBalance`）＋一意 `IdempotencyKey`＋失敗時ロールバック。

---

## 4. 実装ウェーブ計画

- **Wave 1（並列）**: `fugu-fishing` コア＆カタログ 35 種＆SQLite＆経済（Hydrogen-1） ／ `fugu-companion-client` `fishing` パッケージ（`FFI1`/`FFA1` コーデック・状態・レイアウト数学）（Hydrogen-2）
- **Wave 2（並列）**: `fugu-fishing` ゲームプレイ（通常/溶岩釣り・ミニゲーム・ナブラ・AFK）・水槽/魚拓 Display・大会・54 枠 GUI・Companion Bridge・`FishingHubPanelProvider`（Hydrogen-3） ／ `fugu-companion-fabric`（`FishingNetworking`・`FishingTerminalScreen`・`FishingUiBotScenario`）＋`fugu-command-hub`（`HubCatalog`）＋`stage-prod-26.2.ps1`＋`b184-fishing.mjs`（Hydrogen-4）
- **Wave 3**: 全 4 モジュール単体テスト＆ビルド検証 → 独立コードパトロール（Gemini 4 Neon サーバー班・クライアント班）→ 指摘全修正＆再合格（`P0:0 / P1:0`）
- **Wave 4**: 空き検証スロットで実機ライブテスト `b184-fishing` **2 回連続 PASS** → 実クライアント OpenGL 撮影 `fishing-ui` **2 回連続 PASS** → 独立マルチモーダル Visual QA **PASS（P0:0 / P1:0）**
- **Wave 5**: `merge` リース取得 → 最新 `main` 同期＆競合解消 → マージ後単体テスト → `STATUS.md`/`NEXT-CONTEXT.md`/本計画書 `CLOSED` 更新 → リース解放・`lane-done`・worktree 片付け

---

## 5. 完了条件

- [x] 触った全 4 モジュール単体テスト全 PASS（`:fugu-fishing:test` `:fugu-command-hub:test` `:fugu-companion-client:test` `:fugu-companion-fabric:test`）＆本番 JAR `BOT_HITS=0` / `JIJ_BOT_HITS=0`
- [x] 独立コードパトロール（サーバー・クライアント）**PASS（P0: 0 / P1: 0）**（[patrol-server](../audits/2026-12-06-B-184-patrol-server.md) / [patrol-client](../audits/2026-12-06-B-184-patrol-client.md)）
- [x] 実 Paper ライブテスト `b184-fishing` **2 回連続 PASS**（`fuguVia=0`、孤立エンティティ 0、既存釣りチケ共存確認）
- [x] 実クライアント OpenGL `fishing-ui` **2 回連続 PASS** ＆独立マルチモーダル Visual QA **PASS（全 8 枚 P0: 0 / P1: 0 / P2: 0）**（[visual-qa](../audits/2026-12-06-B-184-visual-qa.md)＋[証拠 8 枚](../audits/2026-12-06-B-184-evidence-shots)）
- [x] [2026-12-06-B-184-verification.md](../audits/2026-12-06-B-184-verification.md) 作成、`main` 統合＆後片付け完了

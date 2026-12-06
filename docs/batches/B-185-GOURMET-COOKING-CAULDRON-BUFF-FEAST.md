# B-185: グルメ料理＆大釜クッキング・バフ飯・レシピ図鑑・シェア食卓（`fugu-cooking` 新設）

作成: 2026-12-06  
状態: **計画**（独立セッション着手用・数値提案あり／実装前にユーザー確認）  
対象モジュール: **`fugu-cooking` 新設単独**（他稼働レーンと完全ゼロ競合・`settings.gradle.kts` への 1 行追加はマージ時に統合）  
推奨ブランチ / worktree: `feat/b185-gourmet-cooking` / `wt-b185-cooking`  
推奨レーン ID: `ses-b185-cooking`

---

## 1. ゴール / 非ゴール

### ゴール
- 農業・畜産・釣り・モブ素材が全部活きる生活＋戦闘前準備コンテンツとして、完全独立プラグイン **`fugu-cooking`** を新設する。
- 焚き火（または魂の焚き火）の上に置いた大釜（水入り）を**調理鍋**として使い、火加減タイミングミニゲーム付きで **30 種のオリジナル料理** を作れる体験を提供する。
- 料理をブロック上に立体配置して**フレンドとシェア食いできる「大皿食卓」**と、**レシピ図鑑＆料理人ランク GUI（`/cook`）**を実装する。

### 非ゴール（このバッチでやらないこと）
- `fugu-combat` / `fugu-raid` / `fugu-potions` / `fugu-command-hub` / `fugu-companion-*` / `fugu-villager-bridge` など他モジュールは編集しない。
- 料理の店売り転売による無限コイン生成は禁止（料理は食べること・仲間へ配ること・図鑑コンプが主目的。NPC 転売ボーナスは付与しない）。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番プレイヤーデータには触れない。
- `companion-required: false` を厳守する。

---

## 2. 仕様案と数値テーブル（提案値：着手前にユーザー最終確認）

### 2.1 オリジナル料理カタログ（全 30 種・5 カテゴリ）
| カテゴリ | 種類数 | 代表料理の例 | 主なバフ傾向 |
|---|---:|---|---|
| **和食・海鮮** | 6 種 | ふぐ刺し・特製海鮮丼・うな重・味噌汁・焼き鮭定食・鯛めし | 幸運・水中呼吸・再生・釣り/探索向け |
| **麺・ガッツリ** | 6 種 | 特製ふぐラーメン・溶岩ステーキ・チーズバーガー・カツ丼・秘伝カレー・焼鳥盛り | 攻撃補助・体力増強・高満腹・戦闘前メシ |
| **探索・作業メシ** | 6 種 | 鉱夫のシチュー・木こりのパンケーキ・ハチミツトースト・冒険者弁当・焼きリンゴパイ・きのこクリーム煮 | 採掘速度・移動速度・暗視・農業/建築向け |
| **スイーツ・ドリンク** | 6 種 | 濃厚プリン・ベリータルト・黄金アップルジュース・抹茶パフェ・ホットココア・虹色ソーダ | 短時間スピード・跳躍・クールダウン軽減気分演出 |
| **ごちそう大皿（シェア用）** | 6 種 | 魔王のフルコース・ふぐ鍋パーティー・ローストビーフ大皿・海鮮舟盛り・祝祭ケーキ・星屑アフタヌーンティー | ブロック設置で最大 6 人シェア食い可・長時間複合バフ |

- **ソフト連携（`B-184` 釣り）**: レシピに魚を含む料理はバニラ魚で 100% 調理可能だが、材料に `fugu_fishing:fish_id` PDC 付きカスタム魚を使うと **品質スコア自動 +1 段階（最大 ★3）** ボーナス！

### 2.2 調理鍋＆火加減ミニゲーム
- **調理鍋の条件**: 下に点火中の `CAMPFIRE` または `SOUL_CAMPFIRE` がある水入り `WATER_CAULDRON` を **通常右クリック（非スニーク）** すると専用調理 GUI（27 枠）が開く（`SOUL_CAMPFIRE` は ★3 判定枠がわずかに広い）。※ `B-187`（禁断の錬金釜）との同時導入競合を避けるため、**スニーク右クリックは発火させず `B-187` へ譲る**。
- **火加減ミニゲーム**:
  - GUI でレシピ選択→材料消費して調理開始（約 5 秒）。湯気パーティクル＆ジュージュー効果音＋ActionBar の火加減バーで「ちょうど良い帯」に右クリック 2 回成功で品質アップ。
  - **品質 3 段階**: ★1 並（効果 1.0x・時間 1.0x）／ ★2 上（効果 +1 段階上限内・時間 1.25x）／ ★3 極上（時間 1.5x＋満腹＆隠し満腹度最大＋特別パーティクル）。
  - 失敗しても料理が消滅する焦げロストは無し（★1 並として必ず完成するストレスフリー設計）。
  - `/cook toggle minigame` でミニゲーム簡略化（即時 ★1〜★2 ランダム調理）も選択可。

### 2.3 料理バフの安全設計（既存戦闘・ポーションとのバランス）
- **「満腹バフ（料理バフ）1 枠制」**: 料理を食べると直前の料理バフを上書きし、複数料理の無限重ね掛けを防止。
- **効果上限キャップ（提案値）**: 攻撃系最大 `Strength I`、耐性系最大 `Resistance I`（無敵化防止）、採掘速度最大 `Haste II`、移動最大 `Speed II`、幸運最大 `Luck II`、持続時間 **3 分〜10 分**（★3 ごちそうで最大 10 分）。
- **通常ポーション保護**: プレイヤーが既に高レベルなポーション（例：`fugu-potions` やビーコン等）を持っている場合、弱い料理バフで上書きせず高い方を維持する。

### 2.4 シェア食卓（大皿設置・Display Entity）
- ごちそう大皿 6 種（および ★3 料理）をスニーク＋右クリックでテーブルや床ブロックの上へ設置可能。
- `ItemDisplay`（皿＆料理の立体表示）＋ `TextDisplay`（料理名・品質★・残り取り分け回数 `6/6`）を表示。
- 他のプレイヤーも右クリックで 1 回ずつ取り分けて食べられる（同一プレイヤーの連続連打防止 3 秒 CD、食べきりで自動消滅＆空皿パーティクル）。
- **上限・保護**: 1 人同時設置 **4 皿まで**、レイドワールド（`fugu_raid*`）設置禁止、非所有者破壊・爆発・ピストン・下ブロック破壊から保護、Shift+左クリックで未食（満タン時）回収可、`setPersistent(false)`＋PDC 管理＋`EntitiesLoadEvent` 再同期で残留 0。

### 2.5 レシピ図鑑・料理人ランク・コンプ報酬（`/cook`）
- 調理するたびに料理 XP を獲得し、料理人ランク **Lv1 見習い → Lv10 三ツ星シェフ** へ成長（Lv に応じて ★3 確率＆大皿取り分け回数 +1 ボーナス）。
- **図鑑コンプ報酬（1 回限り・`CurrencyService`）**: 10 種発見（1,000 コイン）・20 種（3,000 コイン）・全 30 種（10,000 コイン）・全 30 種 ★3 達成（20,000 コイン＋称号「伝説の三ツ星シェフ」）。
- **調味料ショップ（SINK・`/cook shop`）**: 秘伝のダシ（100 コイン）・特選スパイス（200 コイン）・金箔トッピング（500 コイン：★3 確定補助）等。

---

## 3. ロックした判断（契約・互換性・安全制約）

1. **他モジュール完全非接触**: `fugu-cooking` 単独で実装し、`B-184`（釣り）との連携も PDC キー名文字列参照のみのゼロ依存とする。
2. **PDC 契約**:
   - `fugu_cooking:dish_id` (STRING)
   - `fugu_cooking:stars` (INTEGER `1..3`)
   - `fugu_cooking:servings` (INTEGER `1..6`)
   - `fugu_cooking:chef_uuid` (STRING)
   - `fugu_cooking:feast_table` (BYTE `1` = 設置可能大皿)
3. **永続化**: `plugins/FuguCooking/cooking.db`（SQLite WAL、`synchronous=FULL`、起動時 `integrity_check`）。テーブル：`cook_dex`（発見・最高★・調理回数）、`cook_profile`（ランク・XP・設定）、`placed_feasts`（設置食卓座標・残り回数・所有者）。
4. **GUI デザイン**: [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) 準拠（54 枠チェスト、`#3F3F3F` タイトル、非ネオン、BMP 記号統一）。
5. **複製・悪用防止**: 調理開始時の材料消費は原子チェック（不足時は即中断・返却）、設置食卓は 1 ブロック 1 皿・取り分け時デバウンス＆ロック制御で二重消費/無限回復を封鎖。
6. **コマンド設計**: プレイヤー向け `/cook [dex|recipes|shop|rank|feast|toggle|help]`、OP 検証用 `/cook admin <give|setrank|clearfeasts>`（`fugu.cooking.admin` `default: op`）。

---

## 4. 手順 / レーン分割

1. **事前準備**:
   - `fugu-coord.ps1 status` / `check-main-clean` 確認 → 専用 worktree（`wt-b185-cooking`, `feat/b185-gourmet-cooking`）を作成し `fugu-coord.ps1 lane-register -Session ses-b185-cooking -Modules fugu-cooking -Batch B-185` を登録。
   - 着手前に §2 の数値・料理バフ上限をユーザーへ確認。
2. **Wave 1 — レシピカタログ・アイテム PDC・SQLite 永続化**:
   - `fugu-cooking` モジュール雛形、`DishCatalog`（30 種レシピ＆カテゴリ＆バフ定義）、`DishItems`、`CookingDatabase`。
3. **Wave 2 — 調理鍋 GUI・火加減ミニゲーム・バフ適用エンジン**:
   - `CauldronCookListener`（焚き火＋水入り大釜判定・原子材料消費・ミニゲーム＆品質ロール）、`DishConsumeListener`（料理バフ 1 枠制＆上位バフ保護）、`SeasoningShopService`（SINK）。
4. **Wave 3 — シェア食卓 Display＆保護・`/cook` 54 枠図鑑 GUI**:
   - `FeastDisplayManager`（`ItemDisplay`/`TextDisplay`・取り分け・保護・`EntitiesLoadEvent` 再同期）、`/cook` 54 枠 GUI（図鑑・レシピ詳細・調味料店・ランク・称号）。
5. **Wave 4 — 単体テスト・独立パトロール・実機ライブ検証・Visual QA**:
   - `:fugu-cooking:test :fugu-cooking:jar --rerun-tasks --no-daemon` 全 PASS。
   - 独立コードパトロール（`P0:0 / P1:0`）。
   - ライブシナリオ `distribution/live-test/scenarios/b185-cooking.mjs` 新設＆空きスロットで **2-Bot 2 回連続 PASS**（大釜調理・ミニゲーム・★品質・バフ適用・2 人目のシェア食卓取り分け・非所有者保護・再起動/再読込復元・残留エンティティ 0・`fuguVia=0`）。
   - スクショ撮影＆独立マルチモーダル Visual QA PASS（調理鍋・シェア食卓 Display・図鑑 GUI・豆腐 0）。
6. **Wave 5 — `main` 統合＆片付け**:
   - `merge` リース取得 → `settings.gradle.kts` / `stage-prod-26.2.ps1` 反映 → `main` マージ → `STATUS.md` / `NEXT-CONTEXT.md` / 本計画書 `CLOSED` 更新 → マージ後 `:fugu-cooking:test` → リース解放・`lane-done`・worktree 片付け。

---

## 5. 完了条件

- [ ] `:fugu-cooking:test` 全スイート PASS（30 種レシピ整合・原子材料消費・品質ロール・料理バフ 1 枠＆上位保護・シェア食卓取り分け＆保護・SQLite 永続化）。
- [ ] 独立コードパトロール **PASS（P0: 0 / P1: 0）**（`docs/audits/YYYY-MM-DD-B-185-patrol.md`）。
- [ ] 実 Paper 2-Bot ライブテスト `b185-cooking` **2 回連続 PASS**（`fuguVia=0`、残留エンティティ 0）。
- [ ] 独立マルチモーダル Visual QA **PASS（P0: 0 / P1: 0）**（`docs/audits/YYYY-MM-DD-B-185-visual-qa.md` + 精選スクショ保存）。
- [ ] `docs/audits/YYYY-MM-DD-B-185-verification.md` 作成、`main` 統合＆後片付け完了。

---

## 6. 実装チャットへの依頼文（別セッション開始用コピペ）

```text
docs/batches/B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md に従って B-185（fugu-cooking 新設：グルメ料理＆大釜クッキング・バフ飯・レシピ図鑑・シェア食卓）を進めてください。
最初に AGENTS.md の並列ルールに従い fugu-coord.ps1 status と check-main-clean を確認し、専用 worktree とレーン ses-b185-cooking を作成してください。
着手前に §2 の数値提案（バフ上限・調味料価格・コンプ報酬・設置上限）を確認し、OK が出たら実装→単体テスト→独立パトロール→空きスロットで実機 2-Bot ライブ 2 回連続 PASS→Visual QA PASS→main 統合まで完結させてください。
他モジュール・本番サーバー・pins.json には一切触れないこと。
```

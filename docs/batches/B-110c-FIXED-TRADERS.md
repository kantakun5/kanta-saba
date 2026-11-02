# B-110c 固有トレーダー（Fugu Traders）

状態: **B-110c-1 / B-110c-2 実装・検証済み（2026-11-02、ユーザー目視待ち）**  
親: [B-110b](B-110b-TRADE-INTEGRITY.md) の後。  
目的: 村人を「ジャンルごとの固有トレーダー」にし、コマンドで設置できるようにする。

---

## 1. ゴール

1. **8人の固定トレーダー**を作る。
   - 武器屋 / 防具屋 / 食料品 / 薬屋 / 鉱石商 / 魔術師 / 建築士 / 闇市。
   - 名前・ジャンル・固定ラインナップ・価格倍率・每日在庫を持つ。
2. **コマンドのみでスポーン**する。
   - 自然湧き・スポーンエッグ・構造物では出さない。
   - 右クリックは既存のFugu取引GUI。
3. **02:00 JSTに在庫をリセット**する。
   - 全体在庫。チャンクロード時にも日付を確認。
4. **見た目はB-110c-2でBetterModel**。
   - まずB-110c-1はバニラ村人の種類＋職業＋名前で動かす。
   - テクスチャはSonnet 5.5のスパイクで作る。

## 2. 非ゴール

- 買取タブ・忠誠度・日替わり枠（B-110c-3以降）。
- サーバーショップの検索・数量・看板店の公開一覧（[B-110d](B-110c-SHOP-DEPTH.md) に分離）。
- 本番配備（B-092のOK待ち）。
- デザインの本確定。名前・セリフは仮。

## 3. ロックした判断

| 項目 | 判断 |
|---|---|
| 顔ぶれ | 8人（武器/防具/食料/薬/鉱石/魔術/建築/闇市） |
| 在庫 | 全体在庫。**02:00 JST**リセット |
| 見た目 | B-110c-2でBetterModel。B-110c-1はバニラ |
| 名前 | 仮。結果欄に「文言: デザイン待ち」と書く |
| スポーン | 管理コマンドのみ。`fugu.villager.admin` |
| 永続 | 村人エンティティ。PDC `fugu_trader_id` |
| 保護 | 無敵・AIなし・押されない・リード/名札/繁殖/転職を拒否 |

## 4. トレーダー案

| ID | ジャンル | 仮名 | 主な商品 | 倍率 |
|---|---|---|---|---|
| `weapons` | 武器屋 | ガルド | 剣、斧、弓、クロスボウ、矢 | 1.25 |
| `armor` | 防具屋 | ベルカ | 鉄/ダイヤ防具、盾、馬鎧 | 1.25 |
| `food` | 食料品 | マロン | パン、焼き肉、金のニンジン、金リンゴ | 1.10 |
| `potion` | 薬屋 | リラ | 回復/強化ポーション、ミルク | 1.30 |
| `ores` | 鉱石商 | ドルガ | 原鉱石、インゴット、宝石 | 1.15 |
| `magic` | 魔術師 | セラ | エンチャント本、ラピス、エンダー系 | 1.50 |
| `blocks` | 建築士 | トビ | 木材、石、ガラス、染料 | 1.10 |
| `blackmarket` | 闇市 | ザン | トーテム、ネザライト、エリトラ | 2.00 |

価格・在庫は仮。`traders.yml` で変更できる。

## 5. コマンド

```text
/fuguvillager traders
/fuguvillager spawn <id>
/fuguvillager spawn <id> <world> <x> <y> <z>
/fuguvillager remove
/fuguvillager restock
/fuguvillager reload
```

- `spawn <id>` は見ているブロックの上。何も見ていなければ足元の2ブロック前。
- `remove` は見ているトレーダーを消す。
- `restock` は全トレーダーの在庫を手動リセット（テスト・運営用）。

## 6. 実装

### 6.1 データ

- `fugu-villager-bridge/src/main/resources/traders.yml`
  - 8人の定義。`material`、`amount`、`stock`、`price-minor`（任意）、`price-multiplier`、`profession`、`type`、`model`（B-110c-2）。
  - ポーションは `potion-type`、エンチャント本は `enchantment` + `level`。
- `TraderCatalog` が読み込む。設定不備はその項目だけスキップしてログ。

### 6.2 エンティティ

- `TraderSpawnService`
  - PDC `fugu_trader_id` / `fugu_trader_restock_day`。
  - `setAI(false)` / `setInvulnerable(true)` / `setPersistent(true)` / `setRemoveWhenFarAway(false)` / `setCollidable(false)` / `setSilent(true)`。
  - 名前は `ジャンル 仮名`。職業・種類を設定。
  - レシピはエメラルド1個 + 結果。`maxUses = stock`。
- `TraderProtectionListener`
  - ダメージ、リード、名札、繁殖、転職、取引の追加を拒否。
- `TraderRestockService`
  - 02:00 JST区切り。5分ごと＋チャンクロード＋起動時に確認。
  - `/fuguvillager restock` で強制リセット。

### 6.3 価格

- `TraderCatalog.quote(...)`
  - `price-minor` があれば固定。
  - なければ Oracle × 倍率（切り上げ）。
  - 売り切れ・uses は `VillagerVanillaAdjust` の snapshot を使う。
- GUIと購入サービスは、トレーダーなら `TraderCatalog.quote`、通常村人なら既存 `VillagerPricing` を使う。

### 6.4 見た目（B-110c-2）

- Sonnet 5.5 で `distribution/spikes/villager-traders/` に4人分のテクスチャ＋簡易bbmodelを作る。
- 武器屋 / 食料品 / 薬屋 / 闇市の4人から。
- 本番のリソースパックには入れない。ユーザー確認後に採用。
- BetterModelのモデル適用は、モデルが無い／BetterModelが無い場合にバニラへフォールバック。

### 6.5 実装メモ（2026-11-02）

- `traders.yml` は8人。`TraderCatalog` が読み、`TraderSpawnService` が村人を作る。
- PDC `trader_id` / `trader_restock_day`。`TraderRestockService` が02:00 JST区切りで `uses=0`。
- `TraderProtectionListener` がダメージ・リード・名札・繁殖・転職・取引追加・変身を拒否。
- GUIと購入は `TraderCatalog.quote` を優先し、通常村人は既存 `VillagerPricing`。
- **Paper 26.2 の `MerchantRecipe(result, a, b, c)` は `(result, uses, maxUses, rewardExp)` の順**。
  - `new MerchantRecipe(result, 0, stock, false)` が正しい。在庫を `uses` に入れると、最初から売り切れ扱いになる。
- 単体テスト: `TraderCatalogTest`（8人・ポーション・エンチャント本・価格）、`TraderRestockServiceTest`（02:00境界）、既存テスト。PASS。
- ライブ `trader-smoke` が **2回連続PASS**。
  - `distribution/spikes/evidence/live-test/20261102-025628-trader-smoke.json`
  - `distribution/spikes/evidence/live-test/20261102-025838-trader-smoke.json`
  - 食料品: パン8個を26.40で購入、uses 1/16 → `/fuguvillager restock` で0。
  - 薬屋: 回復ポーションを1,500.00で購入、uses 1/8。
- 検証サーバーへ `FuguVillagerBridge.jar` を反映済み（8トレーダー読み込み確認）。

### 6.6 テクスチャスパイク（B-110c-2、Sonnet 5.5）

- `distribution/spikes/villager-traders/` に8人分の仮テクスチャを作成。
  - `weapons.png` / `armor.png` / `food.png` / `potion.png` / `ores.png` / `magic.png` / `blocks.png` / `blackmarket.png`（128×128 RGBA）
  - `contact-sheet.png`（4人）と `contact-sheet-8.png`（8人）
  - `trader.bbmodel` + `variants/trader_<id>.bbmodel`（共通humanoid、テクスチャだけ差し替え）
  - `generate_textures.py` / `generate_remaining.py` / `README.md`
- 本番のリソースパックには入れていない。検証サーバーの `plugins/bettermodel/models/` にだけ配置。
- モデルキーは `weapons` / `armor` / `food` / `potion` / `ores` / `magic` / `blocks` / `blackmarket`。

### 6.7 BetterModel接続（B-110c-2）

- `BetterModelHook` を追加。BetterModelは別クラスローダーのPaperプラグインなので、リフレクションで接続。
  - `BetterModel.modelOrNull(id)` → `BukkitWrappers.wrap(entity)` → `ModelRenderer.getOrCreate(platformEntity)`。
  - `getOrCreate` で既存トラッカーを再利用。`close()` で解除。
  - BetterModelが無い／モデルが無い場合はバニラ村人のまま。
- `TraderSpawnService` がスポーン時に `traders.yml` の `model` を適用。チャンクロード時の `applyLoaded` でも未適用なら再適用。
- 起動10秒後にモデルキーをログ。モデルがまだ読み込まれていない場合は「spawn時に適用」とだけ出す（誤警告を避ける）。
- 検証:
  - `bm-probe`: BetterModelキー `[chogath, blackmarket, blocks, ores, potion, nikillum, weapons, armor, food, magic]` を確認。
  - `trader-smoke`: 食料品・薬屋のスポーンで `BetterModel attached model=food/potion` を確認し、購入もPASS。
  - `trader-all`: 8人を一括スポーンし、`attached 8` を確認（`20261102-112410-trader-all.json`）。
- **ユーザーの実クライアント目視はまだ。** モデルの大きさ・向き・テクスチャ・当たり判定・取引GUIの開きやすさを見てもらう。

## 7. 検証

- 単体テスト
  - `TraderCatalog` の8人パース、材料/在庫/倍率/固定価格。
  - 02:00区切りの日付キー。
  - 価格計算（Oracle × 倍率、切り上げ、固定価格）。
- ライブ
  - ボットでトレーダーをスポーン→GUI→1商品購入→残高/アイテム確認。
  - `/fuguvillager restock` 後にもう1回購入。
  - 2回連続PASS。
- 目視
  - 8人の名前・職業・見た目。B-110c-2のテクスチャはユーザー確認。

## 8. 完了条件

### B-110c-1（済み）

- [x] 8人のトレーダーが `traders.yml` で定義されている。
- [x] コマンドでスポーン・削除・一覧・再読込ができる。
- [x] トレーダーが無敵・AIなし・永続で、ダメージ/リード/名札/繁殖/転職しない。
- [x] 在庫が02:00 JST区切りで、手動リセットもできる（日付キーは単体テスト、リセットはライブ）。
- [x] GUIで固定ラインナップ・価格・在庫が見える。
- [x] ライブ2回連続PASS、単体テストPASS。
- [x] 本番、playit、秘密、プレイヤーDBを触っていない。

### B-110c-2（済み、目視待ち）

- [x] 8人の仮テクスチャをBetterModelで読み込む。
- [x] スポーン時にトレーダーへモデルを適用する。
- [x] BetterModelが無い／モデルが無い場合にバニラへフォールバックする。
- [ ] ユーザーが8人の見た目を確認する。
- [x] 残り4人（防具/鉱石/魔術/建築）のテクスチャを作る。

# B-122 トレーダー進行（評価・納品・デイリー）

状態: **CLOSED（2026-11-02）**  
親: [B-110c](B-110c-FIXED-TRADERS.md) の後。  
目的: 固有トレーダーに「納品 → なじみ度 → ティア → 割引/解放/購入上限 → デイリー」の循環を足す。

---

## 1. ゴール

1. **なじみ度（評価）**
   - プレイヤー×トレーダーごとにポイントを保存。
   - ティアで割引、商品解放、1日の購入上限が伸びる。
2. **デイリー納品**
   - トレーダーごとに1日1回、指定アイテムを納品。
   - コイン＋なじみ度＋（一部は）アイテム報酬。
   - ティアが上がるほど報酬が良くなる。
3. **デイリーチャレンジ連携**
   - 納品・購入・購入額が既存の個人デイリーに加算。
4. **既存の取引整合性を維持**
   - 予約 → 付与 → 記録の順。失敗時にアイテムを戻す。

## 2. 非ゴール

- 本番配備（B-092のOK待ち）。
- サーバーショップ検索・看板店公開一覧（[B-110d](B-110c-SHOP-DEPTH.md)）。
- トレーダー間の移動・買取タブ・オークション。
- デザインの本確定。名前・セリフ・アイテム報酬は仮。

## 3. ロックした判断（ユーザー承認済み）

| 項目 | 値 |
|---|---|
| ティア | 0 / 20 / 60 / 140 / 300 |
| 割引 | 0% / 2% / 4% / 6% / 8% |
| 購入のなじみ度 | 1回 +1 |
| 納品のなじみ度 | 基本 +8 |
| 納品 | トレーダーごとに1日1回（最大8回/日） |
| デイリー目標 | 納品1回 / 購入3回 / 500コイン |
| 購入上限 | **1 + ティア**（Tier0=1、Tier4=5）を1日1商品ごと |
| アイテム報酬 | 一部の納品に追加。ティアが上がると良い報酬 |

---

## 4. データ

### 4.1 Core DB V13

```sql
CREATE TABLE trader_player_state (
  player_id TEXT NOT NULL,
  trader_id TEXT NOT NULL,
  reputation INTEGER NOT NULL DEFAULT 0 CHECK (reputation >= 0),
  delivery_period TEXT,
  delivery_key TEXT,
  delivery_completed_at_utc TEXT,
  updated_at_utc TEXT NOT NULL,
  PRIMARY KEY (player_id, trader_id)
) STRICT;

CREATE TABLE trader_purchase_count (
  period_id TEXT NOT NULL,
  player_id TEXT NOT NULL,
  trader_id TEXT NOT NULL,
  item_key TEXT NOT NULL,
  count INTEGER NOT NULL DEFAULT 0 CHECK (count >= 0),
  updated_at_utc TEXT NOT NULL,
  PRIMARY KEY (period_id, player_id, trader_id, item_key)
) STRICT;
```

- `period_id` は 02:00 JST 区切りの日付（`TraderRestockService.dayKey` と同じ）。
- `item_key` は `MATERIAL`、`POTION:HEALING`、`ENCHANTED_BOOK:sharpness:3` のような安定キー。

### 4.2 Core API

`dev.fugu.api.trader.TraderStateService`

```java
record State(
  int reputation,
  String deliveryPeriod,
  String deliveryKey,
  String deliveryCompletedAtUtc) {}

State get(PlayerId playerId, String traderId);
int addReputation(PlayerId playerId, String traderId, int delta, Instant nowUtc);
boolean completeDelivery(
    PlayerId playerId, String traderId,
    String periodId, String orderKey, Instant nowUtc);
int purchased(PlayerId playerId, String traderId, String itemKey, String periodId);
boolean tryRecordPurchase(
    PlayerId playerId, String traderId, String itemKey,
    String periodId, int limit, Instant nowUtc);
```

- `completeDelivery` は同じ period/order なら false。成功時だけ completed を書く。
- `tryRecordPurchase` は count < limit のときだけ +1 して true。
- `TraderStateCore` は `fugu-core-paper`。`FuguCore.traderState()` で公開。
- `TraderStateRegistrar` で Bukkit Services に登録。

### 4.3 デイリー進捗 API

`dev.fugu.api.reward.DailyChallengeProgressService`

```java
void onObjective(PlayerId playerId, String objectiveKey, int amount);
```

- `DailyChallengeService` が実装。オンラインプレイヤーだけ、サバイバルだけ進む。
- `DailyChallengeProgressRegistrar` で登録。

---

## 5. トレーダー設定（`traders.yml`）

### 5.1 ティア・割引・購入上限

```yaml
progression:
  tiers: [0, 20, 60, 140, 300]
  discounts-bps: [0, 200, 400, 600, 800]
  purchase-limit-base: 1
  purchase-limit-per-tier: 1
```

- 価格 = 基本価格 × (10000 - discountBps) / 10000（切り上げ）。
- GUIに「なじみ度 42/60（得意先） 割引4%」「本日 1/3」を出す。

### 5.2 商品の解放

各itemに任意の `min-tier`。

```yaml
- material: DIAMOND_SWORD
  min-tier: 1
  stock: 4
```

- GUIは `min-tier` 未満をバリア＋「常連以上で解放」で表示。
- 購入サービスでも再チェック。

### 5.3 納品

```yaml
deliveries:
  - key: wheat_bread
    require:
      - material: WHEAT
        amount: 32
      - material: BREAD
        amount: 8
    coins-minor: 12000
    rep: 8
    tier-bonus:
      - min-tier: 2
        coins-multiplier-bps: 15000
        rep-bonus: 2
        item:
          material: GOLDEN_APPLE
          amount: 1
      - min-tier: 4
        coins-multiplier-bps: 20000
        rep-bonus: 4
        item:
          material: ENCHANTED_GOLDEN_APPLE
          amount: 1
```

- 注文は `hash(secret, periodId, playerId, traderId)` で決定的に1つ選ぶ。
- 最も高い `min-tier <= プレイヤーティア` のボーナスだけ適用（重複なし）。
- 一部の納品だけ `tier-bonus` にアイテムを入れる（ユーザー要望）。
- アイテム報酬はインベントリ優先、満杯はCore郵便（`item_b64`）。

---

## 6. 操作

### トレーダーGUI

- 価格lore: なじみ度、ティア、割引、本日の購入数/上限。
- 最後の枠に「納品」ボタン。
  - 未納品: 必要品、コイン、なじみ度、アイテム報酬。
  - 納品済み: 「本日分は納品済み」。
- ロック商品はバリア表示。クリックしても購入しない。

### コマンド

```text
/fuguvillager rep
/fuguvillager rep <traderId>
/fuguvillager repadd <player> <traderId> <points>   （管理・テスト用）
```

- `rep` は全トレーダーのポイント/ティア/割引/今日の納品状態。
- 納品はトレーダーGUIの最終枠ボタンから行う。

---

## 7. 実装順

### B-122a 評価・ティア・購入上限

1. V13 migration、`TraderStateCore`、API、Registrar。
2. `progression` 設定、価格割引、`min-tier` 解放。
3. 購入回数の記録・上限チェック。
4. GUIのなじみ度/購入数表示、`/fuguvillager rep`。
5. 単体テスト、ライブ（評価をテストコマンドで上げて割引/上限を確認）。

### B-122b 納品

1. `deliveries` 設定、注文決定、`TraderDeliveryService`。
2. GUIの納品ボタン、アイテム予約→コイン→アイテム→完了。
3. アイテム報酬（インベントリ/郵便）。
4. 単体テスト、ライブ（納品→コイン/評価/アイテム、2回目拒否）。

### B-122c デイリー連携

1. `DailyChallengeProgressService`、Registrar、`DailyChallengeService` 実装。
2. 個人プールに `deliver_items` / `trader_buy` / `trader_spend` を追加。
3. 購入・納品から進捗送信。
4. 既存デイリーのテスト更新、ライブ（納品/購入で進捗）。

---

## 8. 検証

- 単体
  - `TraderStateCore`: 加算、上限、納品完了の冪等性、日付キー。
  - ティア/割引/購入上限の計算。
  - 納品注文の決定性、ティア別報酬の選択。
  - デイリー個人プールの新目標。
- ライブ
  - 評価を上げて割引価格・購入上限・ロック解除。
  - 納品→コイン/評価/アイテム、2回目拒否、翌日キーで再納品。
  - デイリー進捗（納品/購入/使用額）。
  - 2回連続PASS。
- 本番、playit、秘密、プレイヤーDBは触らない。

## 9. 実装結果（2026-11-02）

- Core V13 `trader_player_state` / `trader_purchase_count`。
- `TraderStateService` と `DailyChallengeProgressService` を Bukkit Services に登録。
- `TraderProgression`：ティア 0/20/60/140/300、割引 0/2/4/6/8%、購入上限 1+ティア。
- `TraderCatalog`：割引価格、`min-tier` の商品ロック、購入回数、納品注文、ティア別報酬。
- GUI：なじみ度/割引/本日購入数、ロック商品のバリア、最終枠の納品ボタン。
- 納品：アイテム予約→コイン→完了記録→なじみ度→アイテム報酬（満杯は郵便）。
- デイリー：`deliver_items` / `trader_buy` / `trader_spend` を個人プールに追加。
- 管理/テスト用：`/fuguvillager rep`、`/fuguvillager repadd <player> <trader> <points>`、`/fuguvillager represet <player> <trader>`。

### 9.1 品揃え拡張（2026-11-02、ユーザー要望）

基礎ティアでも品数が寂しくならないよう、全トレーダーを拡張した。Tier0は全員8品以上。

| トレーダー | 合計 | Tier0 | Tier1 | Tier2 | Tier3 | Tier4 |
|---|---:|---:|---:|---:|---:|---:|
| 武器屋 | 17 | 8 | 2 | 2 | 2 | 3 |
| 防具屋 | 20 | 10 | 3 | 4 | 1 | 2 |
| 食料品 | 20 | 10 | 4 | 4 | 1 | 1 |
| 薬屋 | 23 | 9 | 4 | 4 | 3 | 3 |
| 鉱石商 | 20 | 10 | 2 | 3 | 3 | 2 |
| 魔術師 | 23 | 8 | 3 | 4 | 4 | 4 |
| 建築士 | 24 | 12 | 4 | 4 | 2 | 2 |
| 闇市 | 18 | 9 | 1 | 2 | 3 | 3 |

- 基礎（Tier0）は石・革・チェイン装備、料理、基本ポーション、石・木材、素材など。
- Tier1以降でダイヤ装備、強化ポーション、エンチャント本、深海ブロック、トーテムなどが解放。
- Tier4はネザライト装備、エリトラ、メイス、ドラゴンエッグなど。
- 全商品がOracle価格または `price-minor` を持つ（165商品行、material行181、欠落0）。
- 食料品GUIは20品＋納品ボタンで27スロット。納品ボタンは最終枠（26）。
- 拡張後のライブ検証では、`represet` で評価・納品を初期化して再配達する。配達コインの冪等キーは「日付＋プレイヤー＋トレーダー」なので、同日に再配達してもコインは再支払いされない（評価とアイテム報酬のみ再付与）。コイン支払いは拡張前の2回のPASSで確認済み。`represet` はOP専用の管理・テスト用。

## 10. 検証結果（2026-11-02）

- `:fugu-core-paper:test` / `:fugu-villager-bridge:test` / `:fugu-core-plugin:test` **PASS**。
- `trader-progression` **2回連続PASS**。
  - `distribution/spikes/evidence/live-test/20261102-121626-trader-progression.json`
  - `distribution/spikes/evidence/live-test/20261102-121859-trader-progression.json`
  - Tier0: パン8個 **26.40**、2回目は購入上限で拒否。
  - Tier1: **25.88**（2%割引）、上限2、なじみ度 22/60（常連）。
  - Tier2: 納品 **+180.00**、なじみ度 **+10**、金リンゴ1個、なじみ度 72/140（得意先）、割引4%、上限3、2回目は納品済み。
- デイリーの新目標は個人プールの単体テストで確認。当日の既存割当（旧プール）のためライブでは未確認。次回の日付割当から入る。
- 品揃え拡張後（2026-11-02）:
  - `distribution/spikes/evidence/live-test/20261102-135822-trader-progression.json`
  - `distribution/spikes/evidence/live-test/20261102-140131-trader-progression.json`
  - 上記 **2回連続PASS**（fugubot1 / fugubot2）。
  - 食料品GUI: Tier0で20枠（解放10＋バリア10）、Tier2で解放18＋バリア2。納品ボタンは27枠の最終26。
  - Tier0 パン8個 **26.40**→上限、Tier1 **25.88**（2%割引）・上限2、Tier2 納品 なじみ度**+10**・金リンゴ1個・**72/140**（得意先）・割引4%・上限3・2回目は納品済み。
  - 同日再配達のためコインは冪等キーで再支払いなし（シナリオnote）。評価・アイテム・GUIを確認。

## 11. 完了条件

- [x] 評価ポイントがプレイヤー×トレーダーで永続化される。
- [x] ティアで割引・商品解放・購入上限が変わる。
- [x] 納品が1日1回でき、コイン/評価/アイテム報酬が入る。
- [x] ティアが上がると納品報酬が良くなる。
- [x] デイリーに納品/購入/使用額の進捗が入る（新目標は次回割当から）。
- [x] 基礎ティアの品数を増やし、ティアごとに追加商品が解放される。
- [x] 単体テスト・ライブ2回PASS。
- [x] 本番、playit、秘密、プレイヤーDBを触っていない。

# B-124 闇市の全アイテム買取

状態: **CLOSED（2026-11-02）**  
親: [B-123](B-123-TRADER-SELL-TAB.md) の後。  
目的: 闇市だけ「全アイテム売却」にし、他のトレーダーはテーマ別買取を評価0から全部出す。

---

## 1. ゴール

1. **闇市は全アイテム買取**
   - 闇市の売却タブに、プレイヤーのインベントリにある普通アイテムを全部並べる。
   - 買取価格は Oracle × 80%。
   - 評価0（Tier0）から全部売れる。
2. **他のトレーダーは現状維持**
   - `traders.yml` の `buyback` に列挙した品目だけ。
   - 買取品目は評価0から全部表示（ティア制限なし）。
3. **安全**
   - エンチャント装備・ポーション・中身入りコンテナ・名前/lore付きは買取しない。
   - 売却1回でなじみ度 +1、1日5回まで（B-123のまま）。

## 2. 非ゴール

- エンチャント/ポーション/中身入りの値付け。
- サーバーショップの買取ロジック変更。
- 本番配備、playit、秘密、プレイヤーDB。

## 3. ロックした判断

| 項目 | 値 |
|---|---|
| 全アイテム買取 | 闇市のみ（`buyback-all: true`） |
| 売却タブの内容 | プレイヤーの普通アイテムをMaterialごとに1枠 |
| 価格 | Oracle単価 × 80% |
| 評価0からの表示 | する（買取にティア制限なし） |
| GUIサイズ | 闇市は54枠（アイテム45＋タブ3＋納品） |
| 特殊アイテム | 買取しない（B-123と同じ） |

## 4. 設定

```yaml
traders:
  blackmarket:
    buyback-all: true
    # buyback: は不要
```

- `buyback-all` が true のトレーダーは `buyback` を無視する。
- 他のトレーダーは `buyback` をそのまま使う。

## 5. 画面

- 闇市の売却タブ:
  - `getStorageContents()` を走査し、普通アイテムをMaterialごとにまとめる。
  - 表示: アイコン、`買取: X / 個`、`所持: N`、`本日の売却評価: n/5`。
  - Oracle価格がない素材は「買取不可」バリア。
- 闇市のGUIは54枠。タブは51/52/53、納品は53。

## 6. 実装

1. `TraderDefinition.buybackAll`、`traders.yml` の `blackmarket: buyback-all: true`。
2. `VillagerTradeGui.populateSellAll`、`inventorySize` の54枠。
3. `TraderSellService` の buybackAll 分岐（任意Materialを許可）。
4. 単体テスト、ライブ（闇市で石・腐った肉・ダイヤを売却）。
5. docs / STATUS / NEXT-CONTEXT 更新。

## 7. 検証

- 単体
  - 闇市だけ `buybackAll=true`、他の7人はfalse。
  - 他のトレーダーの buyback は評価0から全件。
  - 売却価格はOracle×80%。
- ライブ
  - 闇市をスポーンし、売却タブに任意アイテムが並ぶ。
  - 石などを売却してコインとなじみ度 +1。
  - 既存の食料品2回連続PASSを維持。
  - 2回連続PASS。
- 本番、playit、秘密、プレイヤーDBは触らない。

## 9. 実装結果（2026-11-02）

- `TraderDefinition.buybackAll` を追加。`blackmarket` に `buyback-all: true` を設定。
- 闇市のGUIを54枠にし、売却タブは `getStorageContents()` の普通アイテムをMaterialごとに1枠で表示。
- 闇市の売却は任意Materialを許可。既存の `TraderSellService` の普通アイテム判定・Oracle×80%・評価 +1 をそのまま使う。
- 他の7人は `buyback` のテーマ別品目をそのまま使用。買取にティア制限はなく、評価0から全件表示。
- 特殊アイテム（エンチャント・ポーション・中身入り・名前/lore付き）はB-123と同じく買取しない。
- 文言は仮。デザイン待ち。

## 10. 検証結果（2026-11-02）

- `:fugu-villager-bridge:test` **PASS**。
  - 闇市だけ `buybackAll=true`、他7人はfalse。
  - 闇市の `buyback` は0件、他7人は4〜10件。
- `trader-progression` **2回連続PASS**。
  - `distribution/spikes/evidence/live-test/20261102-144348-trader-progression.json`
  - `distribution/spikes/evidence/live-test/20261102-144814-trader-progression.json`
- 食料品（評価0）:
  - 売却タブに10品（小麦、ニンジン、ジャガイモ、ビートルート、カボチャ、スイカ、リンゴ、卵、サトウキビ、カカオ豆）。
  - 購入タブはTier0で解放10＋ロック10のまま。
- 闇市（評価0）:
  - 売却タブに任意の3品（土4、腐った肉3、ダイヤ2）が並ぶ。
  - 土1個 **0.16 ふぐコイン**、なじみ度 **1/20**。
  - DBに `villager` / `sell` / `minecraft:dirt` ×1 / 16 minor を確認。評価カウンタ `@sale-rep` は1。
- 既存の食料品の購入・割引・納品・売却5回上限も維持。

## 11. 完了条件

- [x] 闇市の売却タブに任意の普通アイテムが並ぶ。
- [x] 闇市で評価0から売却できる。
- [x] 他のトレーダーはテーマ別買取のまま、評価0から全件表示。
- [x] 特殊アイテムは買取しない。
- [x] 単体テスト・ライブ2回PASS。
- [x] 本番、playit、秘密、プレイヤーDBを触っていない。

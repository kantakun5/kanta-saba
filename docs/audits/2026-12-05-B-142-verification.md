# B-142 検証結果: 経済全体改修 Wave 2（`fugu-server-shop` → `fugu-villager-bridge` 完全統合）

- **検証日**: 2026-12-05
- **判定**: **PASS（CLOSED）**
  - 単体テスト: 全 6 モジュール **290/290 PASS（失敗 0・既知 skip 1）** — [2026-12-05-B-142-gradle-test.log](2026-12-05-B-142-gradle-test.log)（旧 `fugu-server-shop/` ディレクトリ完全削除後も `BUILD SUCCESSFUL` 確認済み）
  - 独立パトロール: 3 班すべて最終 **PASS（P0: 0 / P1: 0）**
    - パトロール 1（2A＋2B＋2C）Round 2 PASS（P0:0 / P1:0 / P2:0）— [patrol-2abc](2026-12-05-B-142-patrol-2abc.md)
    - パトロール 2（本丸 2D `fugu-villager-bridge` 全 37 ファイル）Round 2 PASS（P0:0 / P1:0 / P2:0）— [patrol-2d](2026-12-05-B-142-patrol-2d.md)
    - パトロール 3（Step 2-3 配布設定＆ライブテスト 5 シナリオ）Round 3 PASS（P0:0 / P1:0）— [patrol-step23](2026-12-05-B-142-patrol-step23.md)
  - 実機ライブ検証（Paper 26.2 検証 `127.0.0.1:1123`・全 6 シナリオ計 7 ラン全 PASS・`fuguVia=0`）:
    - `b142-shop-unification`: **2 回連続 PASS（6/6、`fuguVia=0`、スクショ 8 枚目視確認済み）**
    - `trader-all`: **PASS（4/4、`fuguVia=0`、全 9 トレーダー配置確認）**
    - `trader-progression`: **PASS（8/8、`fuguVia=0`、下段 9 枠バー・基本資材上限 5→8・闇市売却確認）**
    - `price-table`: **PASS（6/6、`fuguVia=0`、`/fuguprice` 移設・闇市エンチャント査定・`FuguMinionBridge` 独立自動売却確認）**
    - `villager-integrity`: **PASS（6/6、`fuguVia=0`、通常村人エメラルド購入＆バーター SINK 互換確認）**
    - `b140-wave0-stopbleed`: **PASS（6/6、`fuguVia=0`、新 `FuguVillagerBridge` 体制での訓練かかし売却拒否＋Wave 0 全項目回帰確認）**
  - 実 DB 確認（`26.2\plugins\FuguCore\fugu-core.db` 読取専用）:
    - `schema_history`: `V14__trader_unlock_and_stock` 適用済み
    - `trader_player_unlock`: `general` / `potion` / `blackmarket` / `food` の永続化確認
    - `trader_global_stock`: `2026-12-05` の `food / BREAD:8 (used=8)` 永続化確認
    - `balance_projections`: `system:sink = 7,188,048` minor（購入 100% 焼却 SINK 動作を確認）
- **旧 `FuguServerShop.jar` / `fugu-server-shop/`**:
  - 検証 `26.2\plugins\FuguServerShop.jar`: バックアップ退避後削除（`SHOP_JAR_EXISTS=False`）
  - リポジトリ `fugu-server-shop/`: `settings.gradle.kts`・`stage-prod-26.2.ps1` から除去＋ディレクトリ完全削除済み
- **本番サーバー (`C:\Users\12100f\Desktop\26.2 - コピー`)**: **未変更**（検証旧 5 JAR＋旧 `traders.yml` は `26.2\plugin-backups\20261205-pre-b142\` へ退避済み）
- **残留環境チェック**: `PORT1123=0` / `MARKER=False` / `VIA=0` / `properties`・`ops.json` SHA-256 復元一致

---

## 1. 配置 JAR と SHA-256（検証 `C:\Users\12100f\Desktop\26.2\plugins\`）

| ファイル | サイズ (bytes) | SHA-256 |
|---|---:|---|
| `FuguCore.jar` | 17,295,007 | `d10a171fec94f93e7eb52fce0b57fd7f155bb9da8102555df3a93a9501a9a590` |
| `FuguMinionBridge.jar` | 52,792 | `845331cbfd0130db2fe001044589f6094652bfbdcb0f5d7aa20dde996cb605eb` |
| `FuguCommandHub.jar` | 56,183 | `156cd5f78988ceb84103480a2f3b3c8cd6f8028987ee8e462bddfbb6222f20d0` |
| `FuguVillagerBridge.jar` | 213,203 | `c808fe5a31cb5d0c83a431bc2ed745b0fe8aa06d214c883773af389501510af1` |
| `FuguVillagerBridge\traders.yml` | 27,571 | 9 人体制（`general` 旅商人ポッケ追加・`potion` 極端 13 種・`basic: true` 上限） |
| `FuguServerShop.jar` | — | **削除済み（廃止）** |

---

## 2. 単体テスト結果（全 6 モジュール・クリーンビルド）

| モジュール | テスト数 | 失敗 | スキップ | 状態 |
|---|---:|---:|---:|---|
| `fugu-core-api` | 3 | 0 | 0 | PASS |
| `fugu-core-paper` | 104 | 0 | 0 | PASS |
| `fugu-core-plugin` | 82 | 0 | 1 | PASS（※既知環境 `PlayerdataPathsTest`） |
| `fugu-minion-bridge` | 27 | 0 | 0 | PASS |
| `fugu-command-hub` | 30 | 0 | 0 | PASS |
| `fugu-villager-bridge` | 44 | 0 | 0 | PASS |
| **合計** | **290** | **0** | **1** | **BUILD SUCCESSFUL** |

---

## 3. 実機ライブ検証・スクリーンショット証跡

### 実機検証済み（スクリーンショット・実 DB 証跡あり・指揮官目視確認済み）
1. **`b142-shop-unification` Run 1 / Run 2（2 回連続 PASS）**: `20261205-122025-b142-shop-unification.json` / `20261205-122205-b142-shop-unification.json`（`steps=6/6, fuguVia=0`）
   - [01-general-bag-buy.png](2026-12-05-B-142-evidence-shots/b142-shop-unification/01-general-bag-buy.png) — 旅商人ポッケ初回訪問解放（`/shop から遠隔利用できるようになりました！`）＋バックパック[コモン] `-25000.00` 購入（`system:sink +2,500,000`）
   - [02-general-bag-sell.png](2026-12-05-B-142-evidence-shots/b142-shop-unification/02-general-bag-sell.png) — 空バックパック 80% 買取（`+20000.00 ふぐコイン / なじみ度 +1`）
   - [03-shop-hub.png](2026-12-05-B-142-evidence-shots/b142-shop-unification/03-shop-hub.png) / [04-potion-remote-buy.png](2026-12-05-B-142-evidence-shots/b142-shop-unification/04-potion-remote-buy.png) — `/shop` 9 人ハブ → 解放済み薬屋リラ遠隔オープン → 極端ポーション 13 種表示＆`効果2倍ポーション -600.00`（SINK）購入
   - [05-shop-search-diamond.png](2026-12-05-B-142-evidence-shots/b142-shop-unification/05-shop-search-diamond.png) — `/shop search ダイヤ`（9 件）・`/shop search バックパック`（5 種）横断検索
   - [06-blackmarket-sell.png](2026-12-05-B-142-evidence-shots/b142-shop-unification/06-blackmarket-sell.png) — `/shop sell` 闇市遠隔オープン＆下段クリック `Diamond +300.00`（`channel='villager'`）
   - [07-blackmarket-gacha-zero-bonus.png](2026-12-05-B-142-evidence-shots/b142-shop-unification/07-blackmarket-gacha-zero-bonus.png) — `fugu:gacha_prize`＋`fugu:enchant_true_sharpness:1500` 付き `Diamond Sword` が基礎 80% のみ（`+720.57`・エンチャントボーナス完全 0）で買取
   - [08-blackmarket-dummy-blocked.png](2026-12-05-B-142-evidence-shots/b142-shop-unification/08-blackmarket-dummy-blocked.png) — 極端ポーション・無料訓練かかし双方の買取拒否（`この品は買い取れません`）
2. **`trader-all`（PASS）**: `20261205-122331-trader-all.json`（`4/4, fuguVia=0`）— `固有トレーダー 9人` スポーン検証
3. **`trader-progression`（PASS）**: `20261205-122638-trader-progression.json`（`8/8, fuguVia=0`）— `food` 27 品・基本資材上限 5→8・下段 9 枠バー・納品・闇市売却（実機で見つかった `trader-progression.mjs:286` の SELL→BUY タブ座標ズレ 1 件も修正後 PASS）
4. **`price-table`（PASS）**: `20261205-122510-price-table.json`（`6/6, fuguVia=0`）— `/fuguprice reset-to-table --all` 移設・闇市 `trident` エンチャント査定（`+1545.00`）・`FuguMinionBridge` 独立自動売却（`channel='minion'`）
5. **`villager-integrity`（PASS）**: `20261205-123058-villager-integrity.json`（`6/6, fuguVia=0`）— 通常村人エメラルド購入＆バーター SINK 決済互換
6. **`b140-wave0-stopbleed`（PASS）**: `20261205-123221-b140-wave0-stopbleed.json`（`6/6, fuguVia=0`、スクショ 7 枚）— `FuguServerShop` 廃止後の Wave 0 止血回帰確認

### 単体テスト＋独立パトロール検証済み（ゲーム内実機操作は未検証）
以下は単体テスト（290 件中）および独立パトロール（全 3 班最終 PASS）で検証済みだが、ゲーム内実機操作のスクショは未取得のため **ゲーム内未検証** と明記する：
- 魔術師 `ENCHANTED_BOOK` の実金床合成（`EnchantmentStorageMeta` 付与と一致判定は単体テスト＋コード検証済み）
- `TraderSellService` 売却失敗時のインベントリ満杯／オフライン `/fugu claim` 郵便フォールバック返却および中身入りバニラ `BundleMeta`・装填済み `CrossbowMeta` の拒否
- `FuguMinionBridge` の `DoubleChest` 片側 `null` 時のキー正規化および `OwnerBook` 過去日保護
- 仮名トレーダー `general`（仮名 `旅商人 ポッケ`・仮文言・BetterModel 専用モデルなし）の最終名称・デザインは **デザイン待ち**（現行はバニラ `LEATHERWORKER` フォールバックで動作）

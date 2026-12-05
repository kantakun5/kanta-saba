# B-143 検証結果: 経済全体改修 Wave 3（P2P・市場・ガチャ・バッグ・保有集計・UX・周辺堅牢化）

- **検証日**: 2026-12-05
- **判定**: **PASS（CLOSED）**
  - 単体テスト: 全 13 モジュール **767/767 PASS（失敗 0・スキップ 0）** — [2026-12-05-B-143-gradle-test.log](2026-12-05-B-143-gradle-test.log)
  - 独立パトロール: 全 5 班（13 モジュール全量）すべて最終 **PASS（P0: 0 / P1: 0 / P2: 0）**
    - パトロール 1（3C: `fugu-bags`, `fugu-holdings`）Round 2 PASS — [patrol-3c](2026-12-05-B-143-patrol-3c.md)
    - パトロール 2（3E: `fugu-crafting`, `fugu-combat`, `fugu-rpg`, `fugu-command-hub`）Round 2 PASS — [patrol-3e](2026-12-05-B-143-patrol-3e.md)
    - パトロール 3（3D: `fugu-player-ux`, `fugu-enchant-bridge`）Round 2 PASS — [patrol-3d](2026-12-05-B-143-patrol-3d.md)
    - パトロール 4（3B: `fugu-market`, `fugu-gacha`）Round 2 PASS — [patrol-3b](2026-12-05-B-143-patrol-3b.md)
    - パトロール 5（3A: `fugu-trade`, `fugu-sign-shop`, `fugu-auction`）Round 3 PASS — [patrol-3a](2026-12-05-B-143-patrol-3a.md)
  - 実機ライブ検証（Paper 26.2 検証 `127.0.0.1:1123`・全 6 シナリオ計 7 ラン全 PASS・`fuguVia=0`）:
    - `b143-wave3-hardening`: **2 回連続 PASS（6/6、`fuguVia=0`、スクショ 5 枚目視確認済み）**
    - `tax`: **PASS（8/8、`fuguVia=0`、スクショ 3 枚）** — 看板店先ホールド課税 2%＋直接取引 2% 税＋Jobs 累積差分
    - `auction`: **PASS（8/8、`fuguVia=0`、スクショ 5 枚）** — 中身入りバッグ拒否・延長・`net` 先行 capture ＆ 2% 税
    - `casino-limits`: **PASS（7/7、`fuguVia=0`）** — カジノ 3 種（BJ / Slot / Coinflip）国庫バンクロール維持＆上限
    - `b142-shop-unification`: **PASS（6/6、`fuguVia=0`）** — Wave 2 ショップ統合回帰確認
    - `combat-reborn-p6-runes`: **PASS（6/6、`fuguVia=0`）** — B-136 戦闘 6 職＆458 ノード放射状ルーンツリー非破壊確認
- **本番サーバー (`C:\Users\12100f\Desktop\26.2 - コピー`)**: **未変更**（検証旧 13 JAR は `26.2\plugin-backups\20261205-pre-b143\` へ退避済み）
- **残留環境チェック**: `PORT1123=0` / `MARKER=False` / `VIA=0` / `properties`・`ops.json` SHA-256 復元一致

---

## 1. 配置 JAR と SHA-256（検証 `C:\Users\12100f\Desktop\26.2\plugins\`）

| JAR | サイズ (bytes) | SHA-256 |
|---|---:|---|
| `FuguAuction.jar` | 91,853 | `3a33c9c973e9365a9ea81835053936fb5cd01d694f682704df616b9c85a29989` |
| `FuguBags.jar` | 72,225 | `cd8a1f6596c4dbbcb78776f742f49ad2c5f13cd9046998e22de72e7ec04108f2` |
| `FuguCombat-0.1.0-COMBAT.jar` | 648,137 | `9951176078fe708172aa99e665d12955b43555128732c53ee2f291f38a559974` |
| `FuguCommandHub.jar` | 60,784 | `fdff5e23e49090342a101abedf77fd63a9bf58ae899630b718f20c4affed512d` |
| `FuguCrafting.jar` | 71,895 | `42f549d7b170492627633c515f435ae13d6135904b869c05d653de04ea2c3897` |
| `FuguEnchantBridge.jar` | 207,882 | `8d6921eeec7eb2bff884c9513663cb6e929c634de1526227069aefed2a6815b8` |
| `FuguGacha.jar` | 500,391 | `ec6b90145b4dc147c499ea4c360f0e6ad4b550abac5ae748efa01e5e24ddb4fd` |
| `FuguHoldings.jar` | 27,590 | `75ea7bceb1e52891e3f5e8deb74dee5fcc3d6ec1089b12d6a762c938f309f0ee` |
| `FuguMarket.jar` | 128,815 | `be0dd78d20f30ac495c616a840b2ee8b51e2e6da7653fc9769ee8960b050c49c` |
| `FuguPlayerUx.jar` | 192,932 | `7fda1142c11ecffcb37729e97317895a84850eab757889ae0ba5f6cb3064e0d5` |
| `FuguRpg.jar` | 256,781 | `ff7db66ea4f7dff428931fc1b45a4d6612725c77e393070a22c80af2f7be7df6` |
| `FuguSignShop.jar` | 246,022 | `bc82dded81f85062445c6ad0084db0f7cf12463128a79df360485234f9d655e5` |
| `FuguTrade.jar` | 115,335 | `96cf5ec5cfcf187070c43d850074c58ca77f77a8d3c48f3530eabc48e7eacc37` |

---

## 2. 単体テスト結果（全 13 モジュール）

| モジュール | テスト数 | 失敗 | スキップ | 状態 |
|---|---:|---:|---:|---|
| `fugu-trade` | 26 | 0 | 0 | PASS |
| `fugu-sign-shop` | 49 | 0 | 0 | PASS |
| `fugu-auction` | 26 | 0 | 0 | PASS |
| `fugu-market` | 66 | 0 | 0 | PASS |
| `fugu-gacha` | 134 | 0 | 0 | PASS |
| `fugu-bags` | 21 | 0 | 0 | PASS |
| `fugu-holdings` | 12 | 0 | 0 | PASS |
| `fugu-player-ux` | 45 | 0 | 0 | PASS |
| `fugu-enchant-bridge` | 95 | 0 | 0 | PASS |
| `fugu-crafting` | 41 | 0 | 0 | PASS |
| `fugu-combat` | 123 | 0 | 0 | PASS |
| `fugu-rpg` | 97 | 0 | 0 | PASS |
| `fugu-command-hub` | 32 | 0 | 0 | PASS |
| **合計** | **767** | **0** | **0** | **BUILD SUCCESSFUL** |

---

## 3. 実機ライブ検証・スクリーンショット証跡

### 実機検証済み（スクリーンショット・実 DB 証跡あり・指揮官目視確認済み）
1. **`b143-wave3-hardening` Run 1 / Run 2（2 回連続 PASS）**: `20261205-134530-b143-wave3-hardening.json` / `20261205-134837-b143-wave3-hardening.json`（`steps=6/6, fuguVia=0`）
   - [01-gacha-sink.png](2026-12-05-B-143-evidence-shots/b143-wave3-hardening/01-gacha-sink.png) — `/gacha pull` プレイヤー `-100.00` / `system:sink +100.00` / 国庫 `+0.00`（100% SINK 実測）
   - [02-ux-sink-and-pdc.png](2026-12-05-B-143-evidence-shots/b143-wave3-hardening/02-ux-sink-and-pdc.png) — 改名紙/エンダーアイの PDC バイパス拒否＋`/mirror` プレイヤー `-1500.00` / `system:sink +1500.00` / 国庫 `+0.00`（100% SINK 実測）
   - [03-market-buy-sell.png](2026-12-05-B-143-evidence-shots/b143-wave3-hardening/03-market-buy-sell.png) — `/market` GUI・`/market fx-resume`・`FUGU 1.00` 買付（最小手数料 `0.01`・Bundled Hold）＆売却ネット精算（`1.10`、手数料 `0.01`、全体フリーズなし）
   - [04-bukka-ok.png](2026-12-05-B-143-evidence-shots/b143-wave3-hardening/04-bukka-ok.png) — `/bukka` 非同期キャッシュ連続実行 OK
   - [05-signshop-hardened.png](2026-12-05-B-143-evidence-shots/b143-wave3-hardening/05-signshop-hardened.png) — 看板店バッグ＆中身入りバンドル作成拒否＋エメラルド `100.00` 購入（2% 税：国庫 `+1.00`/SINK `+1.00`）＋直接取引中身入りバンドル拒否＆2 回連続取引完遂
2. **回帰 5 シナリオ全 PASS（`fuguVia=0`）**:
   - `tax`（`20261205-133754-tax.json`, `8/8`）
   - `auction`（`20261205-133901-auction.json`, `8/8`）
   - `casino-limits`（`20261205-135125-casino-limits.json`, `7/7`）
   - `b142-shop-unification`（`20261205-135331-b142-shop-unification.json`, `6/6`）
   - `combat-reborn-p6-runes`（`20261205-135450-combat-reborn-p6-runes.json`, `6/6`）

### 単体テスト＋独立パトロール検証済み（ゲーム内実機操作は未検証）
以下は単体テスト（767 件中）および独立パトロール（全 5 班最終 PASS）で厳密検証済みだが、ゲーム内実機操作のスクショは未取得のため **ゲーム内未検証** と明記する：
- 取引/オークション/市場/ガチャのクラッシュ途中状態（`PARTIAL_CAPTURED` / `REVERSING` / `COMMIT_UNKNOWN` / `shutdown()` 途中）からの再起動復旧および孤立 hold 全回収
- デスキープ再帰コンテナ/エンチャ/極端ポーション/ガチャチケ査定、`Binding(NORMAL) → Vanishing(HIGH) → DeathKeep(HIGHEST)` 優先度順序、RTP/鏡の課金後切断・戦闘キャンセル返金
- `fugu-enchant-bridge` の超高レベル幸運未成熟作物/`SEA_PICKLE`/自前設置ブロック/丸石製造機除外、`fugu-crafting` の革防具染色・合体修理アフィックス保持・カーソル満杯 XP 遮断
- `fugu-bags` のメインスレッド完全スナップショット原子的保存＆ビュー所有権 `OPEN` ロック、`fugu-holdings` の再起動後ファントム在庫ゼロパージ＆ネストバンドル/飾り壺計上
- `fugu-rpg` × `fugu-combat` のハントボス演出死亡時 `HuntBossDefeatedEvent` 連携・仮想倉庫満杯時郵便フォールバック＆天井維持

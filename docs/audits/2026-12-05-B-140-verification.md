# B-140 検証結果: 経済全体改修 Wave 0（緊急止血：無限増殖・複製・全体停止・データ消失の遮断）

- **検証日**: 2026-12-05
- **判定**: **PASS**
  - 単体テスト: 全 13 モジュール **625/625 PASS（失敗 0・既知環境 skip 1）** — [2026-12-05-B-140-gradle-test.log](2026-12-05-B-140-gradle-test.log)
  - 独立パトロール: 1 班（0A+0B）・2 班（0C+0D+0E）とも **Round 2 完全 PASS（P0: 0 / P1: 0 / P2: 0）** — [patrol-0a0b](2026-12-05-B-140-patrol-0a0b.md) / [patrol-0c0d0e](2026-12-05-B-140-patrol-0c0d0e.md)
  - 実機ライブ検証（Paper 26.2 検証 `127.0.0.1:1123`）:
    - 新規 `b140-wave0-stopbleed`: **2 回連続 PASS（6/6、`fuguVia=0`、スクショ 7 枚）**
    - 既存回帰 `smoke` / `auction` / `casino-limits` / `tax`: **全 4 本 PASS（`fuguVia=0`、スクショ計 9 枚）**
- **本番サーバー (`C:\Users\12100f\Desktop\26.2 - コピー`)**: **未変更**（検証 `26.2\plugins\` のみ更新。旧 12 JAR は `26.2\plugin-backups\20261205-pre-b140\` へ退避済み）
- **残留環境チェック**: `PORT1123=0` / `MARKER=False` / `VIA=0` / `properties`・`ops.json` SHA-256 復元一致

---

## 1. 配置 JAR と SHA-256（検証 `C:\Users\12100f\Desktop\26.2\plugins\`）

| JAR | サイズ (bytes) | SHA-256 |
|---|---:|---|
| `FuguGacha.jar` | 465,677 | `000470e3d91fd597af2fdfd14b777715e28d750f111c3aac5b0b0bd1e684c4f9` |
| `FuguServerShop.jar` | 84,963 | `7a941e1fe70ba8d89f4e012b554492ed5c0191c0af741dd12cf74350b4aa7cda` |
| `FuguMinionBridge.jar` | 51,462 | `f661d79d2c1c6f6fbdefb614d38e4c0102d2f54f601f88aa7a9a823ac2692e43` |
| `FuguEnchantBridge.jar` | 195,492 | `ab0088e0d5e5b696a9bd8c8549953db854d1e26fb7e71c7f1ba1a745e795ea30` |
| `FuguRpg.jar` | 251,948 | `5734f9b42a8f8117b420c5e9b800c8f65d2528db1f2b5c9d07eedc27a6b67649` |
| `FuguCrafting.jar` | 63,592 | `1f304261edf986e3647503d587e7d5869c7f6f6ad9aa2e83d22140800b3e4b42` |
| `FuguRaid.jar` | 29,870 | `4823f5146bf021ffaae0e826ea7979da6a8c16e4cda01c7cf104dcc884fd700a` |
| `FuguPlayerUx.jar` | 157,396 | `f510f1919ed490c0f754e6d244ceeae9e667c22e373cfac4aa7edc1bf5a379f6` |
| `FuguBags.jar` | 60,452 | `0bdfbd5c9f005a9f1e8f68057832d952366051c0f2c9d317a9c9f18702a8bbcc` |
| `FuguAuction.jar` | 78,715 | `64e38a2d235a883225ab056dd95364e9bea14cfa3687c078fece19157c8f242e` |
| `FuguSignShop.jar` | 218,124 | `314c523e301f97aee715001b541becad305ee659a6dc6088edbdb5c446697824` |
| `FuguCore.jar` | 17,296,334 | `87a9fb4e54d521ebd69f32aefa40591993b30175e6639e412550d7dc48846813` |

---

## 2. 単体テスト結果（全 13 モジュール・クリーンビルド）

| モジュール | テスト数 | 失敗 | スキップ | 状態 |
|---|---:|---:|---:|---|
| `fugu-gacha` | 110 | 0 | 0 | PASS |
| `fugu-server-shop` | 26 | 0 | 0 | PASS |
| `fugu-minion-bridge` | 20 | 0 | 0 | PASS |
| `fugu-enchant-bridge` | 88 | 0 | 0 | PASS |
| `fugu-rpg` | 93 | 0 | 0 | PASS |
| `fugu-crafting` | 36 | 0 | 0 | PASS |
| `fugu-raid` | 7 | 0 | 0 | PASS |
| `fugu-player-ux` | 28 | 0 | 0 | PASS |
| `fugu-bags` | 17 | 0 | 0 | PASS |
| `fugu-auction` | 20 | 0 | 0 | PASS |
| `fugu-sign-shop` | 39 | 0 | 0 | PASS |
| `fugu-core-paper` | 80 | 0 | 0 | PASS |
| `fugu-core-plugin` | 61 | 0 | 1 | PASS（※既知環境 `PlayerdataPathsTest`） |
| **合計** | **625** | **0** | **1** | **BUILD SUCCESSFUL** |

---

## 3. 実機ライブ検証結果（Paper 26.2・証跡付き）

| シナリオ | 実行日時 (UTC) | 結果 | エラー (`fuguVia`) | 証拠 JSON / スクショ |
|---|---|---|---|---|
| `smoke` | 2026-12-05 01:10 | **PASS (7/7)** | 0 | `20261205-101014-smoke.json` |
| `auction` | 2026-12-05 01:11 | **PASS (8/8)** | 0 | `20261205-101108-auction.json` / [auction shots](2026-12-05-B-140-evidence-shots/auction/) (5 枚) |
| `casino-limits` | 2026-12-05 01:20 | **PASS (8/8)** | 0 | `20261205-102028-casino-limits.json` |
| `tax` | 2026-12-05 01:27 | **PASS (8/8)** | 0 | `20261205-102714-tax.json` / [tax shots](2026-12-05-B-140-evidence-shots/tax/) (3 枚) |
| `b140-wave0-stopbleed` Run 1 | 2026-12-05 01:28 | **PASS (6/6)** | 0 | `20261205-102827-b140-wave0-stopbleed.json` (7 枚) |
| `b140-wave0-stopbleed` Run 2 | 2026-12-05 01:32 | **PASS (6/6)** | 0 | `20261205-103239-b140-wave0-stopbleed.json` / [wave0-stopbleed shots](2026-12-05-B-140-evidence-shots/wave0-stopbleed/) (7 枚) |

### 実機検証済み（スクリーンショット証跡あり・指揮官目視確認済み）
1. [01-slot-min-refused.png](2026-12-05-B-140-evidence-shots/wave0-stopbleed/01-slot-min-refused.png) — `/slot 1`・`/slot 10` が `最低賭け金は 100.00 コインです` で拒否
2. [02-slot-100-win.png](2026-12-05-B-140-evidence-shots/wave0-stopbleed/02-slot-100-win.png) — `/slot 100` が当選 `200.00（賭け金込み）` で残高 `+100.00`（`157109.51 → 157209.51`）
3. [03-dummy-sell-blocked.png](2026-12-05-B-140-evidence-shots/wave0-stopbleed/03-dummy-sell-blocked.png) — 無料 `/combat dummy` 訓練かかしが `/shop sell` で `この品は買い取れません` 拒否・残高不変・アイテム残存
4. [04-raid-nonop-denied.png](2026-12-05-B-140-evidence-shots/wave0-stopbleed/04-raid-nonop-denied.png) — 非 OP による `/raid test`・`/raid test 12345` が完全拒否・ディメンション `minecraft:overworld` のまま
5. [05-claim-full-aborted.png](2026-12-05-B-140-evidence-shots/wave0-stopbleed/05-claim-full-aborted.png) — インベントリ 36 枠満杯での `/fugu claim` が `claim aborted: inventory full` で中断・非隔離
6. [06-claim-recovered-ok.png](2026-12-05-B-140-evidence-shots/wave0-stopbleed/06-claim-recovered-ok.png) — 空き作成後の再 `/fugu claim` で `claimStatus=CLAIMED saveObserved=true` 正常受取・郵便 0 件（`mailbox empty (AVAILABLE)`）
7. [07-signshop-protected.png](2026-12-05-B-140-evidence-shots/wave0-stopbleed/07-signshop-protected.png) — 非オーナーによる隣接チェスト設置が `他人の店のチェストの隣にチェストは置けません` で拒否、チェスト右クリックも開封抑止、左クリック取引は正常成立（税 2% 含む）
8. [auction shots](2026-12-05-B-140-evidence-shots/auction/) / [tax shots](2026-12-05-B-140-evidence-shots/tax/) — オークション出品〜入札〜延長〜落札精算、Jobs 税・看板店・`/trade` の回帰正常動作

### 単体テスト＋独立パトロール検証済み（ゲーム内実機操作は未検証）
以下は単体テスト（625 件中）と独立パトロール（Round 2 PASS）でコード・境界値・回帰を徹底確認済みだが、ボット/実機操作によるスクリーンショットは未取得のため **ゲーム内未検証** と明記する（Wave 4 の総合検証または手動確認対象）：
- 1.21 `CRAFTER` ブロック駆動による紙 1→9 遮断（`GachaTicketCraftListenerTest`）
- ガチャ景品 `fugu:gacha_prize` のクラフト/金床伝播とミニオン査定除外（`GachaPrizePoolTest` / `GachaPrizePropagationTest` / `MinionStackRulesTest`）
- `CraftEnchant` 複数出力・合算禁止、`Infinity` 建材ホワイトリスト、砥石 `fugu:enchant_true_*` 削除（`CraftEnchantRulesTest` / `InfinityPlacementRulesTest` / `GrindstoneEnchantListenerTest`）
- `CatchUpListener` ホワイトリスト＆ロバ/拾得除外、`JobSkillPlaceListener` 速築メタ除外、`LUCK` 未成熟/カボチャ/メロン除外（`CatchUpDropFilterTest` / `JobSkillPlaceRulesTest` / `AffixEffectsTest`）
- `DeathKeep` 決済中 GUI ロック＆同時スナップショット、`BagPickup` `ignoreCancelled=true` ＆数字キー/オフハンド/バニラ `BUNDLE` 保護（`DeathKeepPaymentLockTest` / `BagProtectRulesTest`）
- `Auction` 再起動 `bootCancel` 非ライタースレッド実行＆`rehold` 新 `seq` 採番、`SignShop` YAML 構文エラー `.bak` 復旧＆ホッパー/爆発/ピストン保護（`AuctionRecoveryAndBidTest` / `ShopStoreTest` / `ShopProtectionTest` / `ShopPurchaseSafetyTest`）

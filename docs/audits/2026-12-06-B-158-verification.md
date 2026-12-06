# B-158 (Wave 3B) 検証レポート

- **対象バッチ**: `B-158` (`feat/b158-enchant-2048-wave3b`)
- **検証日**: 2026-12-06
- **最終判定**: **PASS（単体 648/648 PASS・独立パトロール A/B 班 PASS・ライブテスト 2 回連続 PASS＋回帰 2 本 PASS）**
- **保護規律**: 本番（`26.2 - コピー` / `pins.json` / 本番プレイヤー DB / 秘密情報）非接触、`companion-required: false` 維持、`FuguServerShop.jar` 非復活、`FuguCompanion-0.1.6-S9.jar` `BOT_HITS=0`。

---

## 1. Gradle 単体テスト＆JAR ビルド証跡

- ログ: `docs/audits/2026-12-06-B-158-gradle-test.log`（`--rerun-tasks --no-daemon`, `GRADLE_EXIT=0`）
- 合計: **648 件実行・0 件失敗・0 件エラー**（既知環境スキップ 1 件のみ）
  - `fugu-contracts`: 52/52 PASS
  - `fugu-core-plugin`: 91 件（90 PASS・既知環境スキップ 1）
  - `fugu-villager-bridge`: 86/86 PASS
  - `fugu-minion-bridge`: 40/40 PASS
  - `fugu-combat`: 143/143 PASS
  - `fugu-companion-client`: 166/166 PASS
  - `fugu-companion-fabric`: 70/70 PASS（`FuguCompanion-0.1.6-S9.jar` `BOT_HITS=0`）

### ビルド済み JAR SHA256

| モジュール | JAR | サイズ | SHA256 |
|---|---|---:|---|
| `fugu-core-plugin` | `FuguCore-0.1.0-S3.jar` | 17,309,329 | `D51CE7C04BDBA25DC0E87953C2DDE9C33051FDF3A2D11A96D41B7645D200947C` |
| `fugu-villager-bridge` | `FuguVillagerBridge-0.1.0-VILLAGER.jar` | 330,006 | `928571A44DF02AAB83F47647E0D3A6C19331A807514116BFD5037453DF8E7C11` |
| `fugu-minion-bridge` | `FuguMinionBridge-0.1.0-MINION.jar` | 54,513 | `0C70D1D05B78F2084EC27EC310EF44D6D8FA7DD4227D9B8783F590BBF24A1160` |
| `fugu-combat` | `FuguCombat-0.1.0-COMBAT.jar` | 668,172 | `DBC1A3DEBA902C695903D6E4F92154245D64C934204829E05F6064B110E13117` |
| `fugu-companion-fabric` | `FuguCompanion-0.1.6-S9.jar` | 1,130,895 | `81E7B767263B534C7DB22DA40F74C6FD8804BF94B130B379685D89D984F478BC` |

---

## 2. 独立パトロール監査

- 記録: `docs/audits/2026-12-06-B-158-patrol.md`
- **A 班（`agy-neon` Read-Only）**: Round 1 (`P0=0, P1=2, P2=3`) → Round 2 (`P0=1`) → **Round 3 PASS (`P0=0, P1=0, P2=0`)**
- **B 班（`agy-neon` Read-Only）**: Round 1 (`P0=1, P1=2, P2=5`) → **Round 2 PASS (`P0=0, P1=0, P2=0`)**

---

## 3. 実機ライブテスト（`slot-2`, Paper 26.2-87, ポート 1124/25576）

| # | シナリオ | 結果 | Steps | fuguViaErr | properties/ops 一致 & Via 除去 | 証跡 JSON |
|---|---|---|---:|---:|---|---|
| 1 | `b158-enchant-wave3b` (Run 1) | **PASS** | 5/5 | 0 | True / True / True | `20261206-112156-custom-p18604-b158-enchant-wave3b.json` |
| 2 | `b158-enchant-wave3b` (Run 2) | **PASS** | 5/5 | 0 | True / True / True | `20261206-112405-custom-p31320-b158-enchant-wave3b.json` |
| 3 | `b154-enchant-wave3a` (回帰) | **PASS** | 6/6 | 0 | True / True / True | `20261206-112618-custom-p36872-b154-enchant-wave3a.json` |
| 4 | `b153-enchant-wave2` (回帰) | **PASS** | 5/5 | 0 | True / True / True | `20261206-112753-custom-p40356-b153-enchant-wave2.json` |

### `b158-enchant-wave3b` 実測内容（2 回連続 PASS）
1. **Step 1**: 対象 8 プラグイン健全起動、`fuguViaErr=0`。
2. **Step 2（`BINDING_CURSE Lv2048` 闇市売却拒否）**: 付与剣は Layer 1（`BindingCurseListener` + `VillagerTradeGuiListener(HIGH, ignoreCancelled=true)`）で遮断・保持、エンチャント本は Layer 2（`TraderSellService.sellPlayerSlot`）で `"束縛の呪い付きアイテムは売却できません"` を返却し保持。
3. **Step 3（マルチスタック `/fugu claim`）**: `weapons` 納品溢れで `DIAMOND×2` が郵便化（`count=2 [item_b64 omitted]`）、`/fugu claim` 後にサーバー実個数 `2` で無損失復元（同日連続実行でも per-completion nonce により再発せず）。
4. **Step 4（`fugu-combat` `LUNGE Lv2048` 槍＆訓練かかし保護）**: `diamond_spear`（`fugu:enchant_true_lunge=2048`）の 26.2 `STAB` 攻撃でかかしホログラム更新（`[かかし:通常] DPS 1.0 | 計 5 | 最大 4.9 (1打)`）、エンチャント付きかかしの `fugucombat:dummy_item_snapshot` 保存→シフト右クリック回収で `fugu:enchant_true_unbreaking=5` 復元、呪い付きかかしの設置拒否（`"呪い付きの訓練かかしは設置できません"`）を確認。
5. **Step 5**: 最終エラーログ `fuguOrViaCount=0`。

## 4. 実クライアント OpenGL 撮影＆ビジュアル QA（2026-12-06 実施・全 5 カット PASS）

- **撮影実行**: `slot-1`（Paper 26.2-87 + Fabric 26.2 + `FuguCompanion-0.1.6-S9.jar`）にて `real-client-test.ps1`（`b158-enchant-ui`, 5/5 PASS, `fuguErrors=0`, `properties`/`ops` SHA256 一致）。
- **証跡格納先**: `docs/audits/2026-12-06-B-158-evidence-shots/`（KantaLab `feat-enchant-2048-overhaul` へ掲載済み）
  1. `01-b158-inventory-overlay-curse.png`: インベントリ右側オーバーレイの呪い赤字ハイライト・幅クランプ確認 — **PASS**
  2. `02-b158-tooltip-unstamped-lv2048.png`: 非スタンプ高Lv (`Lv2048`) ツールチップの日本語正規化・実数値表示確認 — **PASS**
  3. `03-b158-shop-v2-sell-enchant.png`: `/shop` V2 売却カードの高Lvエンチャント表示確認 — **PASS**
  4. `04-b158-shop-v2-sell-cursed.png`: `/shop` V2 売却カードの呪い装備・買取拒否バッジ確認 — **PASS**
  5. `05-b158-combat-spear-dummy.png`: 槍 (`LUNGE Lv2048`) の突進攻撃＆訓練かかし DPS ホログラム確認（距離調整のうえ再撮影し文字欠け・HUD重なりなしを確認） — **PASS**

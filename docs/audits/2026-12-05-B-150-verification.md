# B-150 検証結果: 2048LV エンチャント基盤改修 Wave 1（P0 緊急止血・金床 >255 継承・2×2 修理修正）

- **検証日**: 2026-12-05
- **作業ブランチ / worktree**: `feat/b150-enchant-2048-wave1`（`b150-enchant-2048-wave1`、レーン `ses-b150-enchant-2048-wave1`）
- **総合判定**: **CLOSED PASS**
  - 単体テスト（全 7 モジュール `--rerun-tasks`）: **345 / 345 PASS（失敗 0 / エラー 0 / スキップ 0）** — [2026-12-05-B-150-gradle-test.log](2026-12-05-B-150-gradle-test.log)（併せて `:fugu-core-plugin:test` も PASS 確認）
  - 独立パトロール（`agy-neon`・実装者とは完全分離）: **班 A（Round 3）・班 B（Round 3）とも PASS（P0: 0 / P1: 0）** — [2026-12-05-B-150-patrol.md](2026-12-05-B-150-patrol.md)
  - 実機 2-Bot ライブ検証（Paper 26.2 検証スロット `slot-2` `127.0.0.1:1124`・`fugu-coord.ps1` リース経由）:
    - 新規 `b150-enchant-wave1`（6 ステップ）: **2 回連続 PASS（6/6、`fuguVia=0`、スクショ 6 枚）**
    - 既存回帰 `sign-shop-browse`（8/8）・`pet-gear`（9/9）: **PASS（`fuguVia=0`）**
    - 既存 v1 `FuguEnchantBridge/config.yml` → `config-version: 2` 自動マイグレーション: **`slot-2` 実起動ログおよび書換後 `config.yml` で動作確認済み**
- **安全境界**: 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`・`distribution/client-installer/pins.json`・`secrets/`・プレイヤー DB は**完全未変更**。`slot-2` 更新前の旧 7 JAR は `slot-2\plugin-backups\20261205-pre-b150\` へ退避済み。
- **残留環境チェック**: `PORT1124=0` / `VIA=0` / `properties`・`ops.json`・`FuguAuction/config.yml` SHA-256 復元完全一致 / `fugu-coord.ps1` 全スロット・リース解放済み。

---

## 1. 配置 JAR と SHA-256（検証スロット `slot-2\plugins\`）

| JAR | サイズ (bytes) | SHA-256 |
|---|---:|---|
| `FuguEnchantBridge.jar` | 234,681 | `66dfee00959eed5679e64655402bf5dbaac1ec374a6037ce698572666dd013d0` |
| `FuguMobBridge-0.1.0-S1.jar` | 51,917 | `8a433b8ea93f8170bc7bae0ce8175a5632331035dd0fc972998b5cda84909d42` |
| `FuguCrafting.jar` | 73,688 | `c7a3de0e00f5d3d849a98d2812ffb9723a64298cd106ced5220fc1614b47ebf6` |
| `FuguPlayerUx.jar` | 196,358 | `3817d1952aa5052765b60e405537d26f60f5139013ea119c8196b15c8063a177` |
| `FuguMinionBridge.jar` | 53,748 | `cc898ebea6509299887fcb227382960a0a497243138401171eccffc1e6ab6a7c` |
| `FuguAuction.jar` | 99,010 | `2f33f3f4c6d64d374f45a48ec01562d2c218aae7ecc95fcc29a1e1a570fa6aad` |
| `FuguSignShop.jar` | 267,546 | `11468a0b9ffc5e51560566fe5b748c6f64561d29c629287a923c40da53af18ff` |

---

## 2. 単体テスト結果（全 7 モジュール `--rerun-tasks --no-daemon`）

| モジュール | テスト数 | 失敗 | エラー | スキップ | 状態 |
|---|---:|---:|---:|---:|---|
| `fugu-enchant-bridge` | 122 | 0 | 0 | 0 | **PASS** |
| `fugu-mob-bridge` | 15 | 0 | 0 | 0 | **PASS** |
| `fugu-crafting` | 44 | 0 | 0 | 0 | **PASS** |
| `fugu-player-ux` | 48 | 0 | 0 | 0 | **PASS** |
| `fugu-minion-bridge` | 33 | 0 | 0 | 0 | **PASS** |
| `fugu-auction` | 29 | 0 | 0 | 0 | **PASS** |
| `fugu-sign-shop` | 54 | 0 | 0 | 0 | **PASS** |
| **合計** | **345** | **0** | **0** | **0** | **BUILD SUCCESSFUL** |

---

## 3. 実機ライブ検証結果（Paper 26.2 `slot-2` `127.0.0.1:1124`）

| シナリオ | 実行時刻 (JST) | 結果 | `fuguVia` | 証跡 JSON / スクショ |
|---|---|---|---|---|
| `b150-enchant-wave1` (初期 5step) Run 1 | 22:34:48 | **PASS (5/5)** | 0 | `20261205-223448-slot-2-p38612-b150-enchant-wave1.json` |
| `b150-enchant-wave1` (初期 5step) Run 2 | 22:36:11 | **PASS (5/5)** | 0 | `20261205-223611-slot-2-p36948-b150-enchant-wave1.json` |
| `sign-shop-browse`（回帰） | 22:37:30 | **PASS (8/8)** | 0 | `20261205-223730-slot-2-p34444-sign-shop-browse.json` |
| `pet-gear`（回帰） | 22:39:30 | **PASS (9/9)** | 0 | `20261205-223930-slot-2-p20668-pet-gear.json` |
| `b150-enchant-wave1` (最終 6step・v2 移行後) Run 1 | 22:58:09 | **PASS (6/6)** | 0 | `20261205-225809-slot-2-p14632-b150-enchant-wave1.json` (6 枚) |
| `b150-enchant-wave1` (最終 6step・v2 移行後) Run 2 | 22:59:38 | **PASS (6/6)** | 0 | `20261205-225938-slot-2-p28052-b150-enchant-wave1.json` / [b150-enchant-wave1 shots](2026-12-05-B-150-evidence-shots/b150-enchant-wave1/) (6 枚) |

### 実機検証済み（ログ＋スクショ証跡あり）
1. **既存 v1 `config.yml` → `config-version: 2` 自動マイグレーション**: `slot-2\logs\latest.log:113` で `[FuguEnchantBridge] Migrated FuguEnchantBridge config.yml to config-version=2` を確認。移行後 `config.yml` で `knockback-cap: 15.0` / `frost-walker-radius-cap: 24` / `soul-speed-scalar-cap: 5.0` / `looting-rolls-cap: 128` / `fortune-rolls-cap: 128` / `aqua-tunnel-max-breaks: 48` / `silk-chest-proc-chance-cap: 0.005` / `riptide-strength-cap: 8.0` / `wind-burst-up-cap: 8.0` / `wind-burst-forward-cap: 4.0` を確認。
2. **Overworld 岩盤破壊拒否** ([01-ow-bedrock-protected.png](2026-12-05-B-150-evidence-shots/b150-enchant-wave1/01-ow-bedrock-protected.png)): `efficiency Lv2048` ダイヤツルハシでの Overworld 岩盤左クリックで岩盤が破壊されないことを確認。
3. **金床 >255 真レベル継承＆修理** ([02-anvil-2048-kept.png](2026-12-05-B-150-evidence-shots/b150-enchant-wave1/02-anvil-2048-kept.png)): `sharpness Lv2048` ダイヤ剣をダメージ化 (`damage:0.5`) 後に金床でダイヤ修理し、`SelectedItem` の `fugu:enchant_true_sharpness = 2048` 維持・`damage = 390`・`メイン+オフ合算` 統計ローを確認。
4. **砥石解除＆全エンチャント/PDC/ロー剥離** ([03-grindstone-stripped.png](2026-12-05-B-150-evidence-shots/b150-enchant-wave1/03-grindstone-stripped.png)): 同一修理済み剣（`damage = 390`）を砥石で解除後、`SelectedItem` 上の `minecraft:enchantments`・`minecraft:custom_data`（`fugu:enchant_true_sharpness` / `stat_lore_sig`）・`minecraft:lore` がすべて完全剥離されることを RCON 実データで確認。
5. **オークション `/auction info` 真 Lv2048 プレビュー** ([04-auction-info-2048.png](2026-12-05-B-150-evidence-shots/b150-enchant-wave1/04-auction-info-2048.png)): 出品告知および `/auction info` で `実素材: DIAMOND_SWORD / エンチャント: sharpness Lv2048 / 耐久: 1561/1561` 表示・`/auction cancel` 正常返却を確認。
6. **看板店 高リスク品 2 クリック確認＋購入成立＋無印すり替え在庫不一致拒否** ([05-signshop-2click-warn.png](2026-12-05-B-150-evidence-shots/b150-enchant-wave1/05-signshop-2click-warn.png), [06-signshop-2click-bought.png](2026-12-05-B-150-evidence-shots/b150-enchant-wave1/06-signshop-2click-bought.png)): 1 回目左クリックで `[購入確認] ... 5秒以内にもう一度左クリックで購入確定` 警告＆残高不変、2 回目左クリックで購入成立（税 2% 含む）、チェスト中身を無印 `diamond_sword` へ置換後は `在庫がありません` で拒否。

### 補足（既存 `craft-affix` シナリオ Step 10 の Mineflayer クライアントキャッシュ挙動）
- `craft-affix` を回帰実行したところ Step 1〜9（クラフト・アフィックス・エンチャント・金床修理）まで全 PASS、Step 10（砥石）のみ `craft-affix.mjs:668` が `bot.heldItem.components`（Mineflayer クライアントキャッシュ）を文字列化して `/sharpness/i` 検査するため失敗した。
- Paper 26.2 `GrindstoneMenu.quickMoveStack` バイトコードおよび `b150-enchant-wave1` Step 2b の RCON 実データ検証により、サーバー側 `SelectedItem` は `minecraft:enchantments`・`custom_data`・`lore` いずれも完全に剥離済みであり、Mineflayer 側の `windowClose` 後ローカルキャッシュ残留（`stat-lore: true` 導入前から存在し `stat-lore` の `"sharpness"` 文字列により顕在化）が原因と確定。本番クライアントおよびプラグイン不具合ではない。

### 単体テスト＋独立パトロール検証済み（ゲーム内実機操作は未検証）
以下は 345 件の単体テストと独立パトロール（班 A/B Round 3 PASS・Paper 26.2 バイトコード照合）で検証済みだが、ボット実操作によるスクショは未取得のため **ゲーム内未検証** として区別する：
- 両手合算（`main + off`）および移動・吹き飛ばし・ドロップ・宝箱上限の実戦闘/実採掘体感（`B150Lane1ACapsAndReentryTest`）
- 戦闘/採掘の共有再入ガード（`CombatReentryGuard` / `MiningReentryGuard`）およびネザー天井 `Y>=123` 単体岩盤破壊・シルク特殊ブロック除外（`FlowerBed` / `Ageable` / 多層 `Snow` 等）
- 2×2 クラフト修理の実残耐久合算・`UnbreakingDurability` 割合維持・鍛冶台ネザライト強化時の `unbreaking_base_max` 追従（`CraftEnchantMathTest` / `B150Lane1BAnvilRepairCurseTest`）
- 設置エンチャントブロックのダブルチェスト単一枠保全・`PistonMoveReaction.BREAK` キャンセル・爆発片割れ処理（`PlacedEnchantSnapshotListenerTest`）
- `Infinity` 設置スワップ/ドロップ防止＆消耗品 `USE_REMAINDER` 除去、`BlockArmorEquip` 残スタック保全、`BindingCurse` `keepInventory=true` 全 41 枠処理、`VanishingCurse` コンテナ内検査
- `FuguMobBridge` 虹モブ `+15` 上限＆`CrazyMobSpawnListener` 防具 255 クランプ、`FuguCrafting` 遅延シフトクラフト `SlotSnap` すり替え防止、`FuguMinionBridge` 新形式 `enchant_true_*` 走査、`FuguSignShop` 5 秒確認中無印すり替え遮断（`P1-R2-1`）

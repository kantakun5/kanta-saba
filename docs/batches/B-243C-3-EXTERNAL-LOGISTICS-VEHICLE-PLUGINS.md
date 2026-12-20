# Batch B-243c-3: 外部 Paper 26.2 プラグイン — 物流・村人・乗物6本（実運用設定確定・Fugu連携ガード・検証）

- **状態**: `CLOSED PASS`（2026-12-20 完了 — 監査記録: [2026-12-20-B-243c-3-verification.md](../audits/2026-12-20-B-243c-3-verification.md)）
- **作成日**: 2026-12-20
- **親計画 / 共通基盤**: [B-243C-EXTERNAL-PAPER-PLUGINS](./B-243C-EXTERNAL-PAPER-PLUGINS.md)
- **スコープ正本**: [2026-12-13-B-243-selected-scope-and-links.md](../audits/2026-12-13-B-243-selected-scope-and-links.md)
- **対象 split ID**: **`B-243c-3`**（マニフェスト `distribution/manifests/b243c-external-plugins.json` の `split` が `B-243c-3` の6件）
- **作業ブランチ / worktree**: `feat/b243c-3-logistics-vehicle` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243c-3-logistics-vehicle`
- **担当モジュール**: `distribution`（実運用設定テンプレート5プラグイン6ファイル・B-243c-3手順書・`stage-beta-26.2.ps1` B-243c-3＆FuguQoL配備連携）／`fugu-qol`（B-243c-3 外部プラグイン保護・上限ガード `dev.fugu.qol.feature.b243c3.*` ＋単体テスト）／`docs`（計画更新・監査記録）
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、本番 Gateway/playit、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` の値は未接触・非出力。`Desktop\26.2 beta` 実フォルダへの上書き再ステージは実行しない。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。ボットは `fugubot1`〜`fugubot3` のみ。

---

## 1. 対象6本（旧 1.21.8 引き継ぎ・`group=legacy`）

| # | pluginName | バージョン | ファイル | 主用途 |
|---:|---|---|---|---|
| 1 | VillagerInABukkit | 1.6.4 | `VillagerInABukkit-paper-1.6.4.jar` | 村人・ゾンビ村人・行商人のバケツ移設 |
| 2 | SilkSpawners_v2 | 3.1.0 | `SilkSpawners_v2.jar` | シルクタッチによるスポナー回収・再設置 |
| 3 | Hopplet | 0.1.22 | `Hopplet-0.1.22.jar` | テキスト式によるホッパー／ホッパートロッコ仕分け |
| 4 | Bookshelf | 2026.1.4 | `Bookshelf-2026.1.4.0.jar` | 本棚への本系アイテム収納・ホッパー／エンチャ台連動 |
| 5 | MinecartTrains | 1.4.3 | `MinecartTrains-1.4.3.jar`（PuddingAPI 必須・beta） | トロッコ連結・炭水車燃料補給・高速線路 |
| 6 | PuddingAPI | 2611162255 | `PuddingAPI-2611162255.jar`（beta） | MinecartTrains 前提ライブラリ（独自設定ファイルなし） |

---

## 2. ユーザー合意済みの実運用仕様（全13項目・2026-12-20 確定）

### 2.1 VillagerInABukkit（`1.6.4`）
- **一般プレイヤー利用範囲・評判低下（Q1-1 = 案A）**:
  - 一般プレイヤーに **村人・ゾンビ村人・行商人の3種すべて捕獲・設置を許可**（`plugin.yml` 既定 `default: true` 維持、管理コマンド `villagerinabucket.commands` のみ `op`）、捕獲時の評判低下 `villagerinabucket.harm-reputation` は `false`。
- **捕獲条件・コスト・ディスペンサー自動捕獲（Q1-2 = 案A）**:
  - 手持ち捕獲は **「スニーク＋空バケツ右クリック」必須・コスト `0C`**（非スニーク時は `fugu-qol` 側で `PreVillagerPickupEvent` を静かにキャンセルし、通常の村人取引GUI開放を阻害しない）。
  - ディスペンサーは **自動捕獲 `pickup: false`（3種すべて）／放出 `place: true`（3種すべて）**。
- **Fugu 3D商人・カスタム村人の誤捕獲防止＋外部RP無効（Q1-3 = 案A）**:
  - `VillagerInABukkit/config.yml` で **`resource-pack: false`**（外部 Modrinth CDN RP 自動送信を無効化し `FuguUnifiedPack.zip` 干渉を防止）、`console-logging: false`、`file-logging: false`。
  - `fugu-qol` で `PreVillagerPickupEvent` / `PreVillagerDispenserPickupEvent` / `PreVillagerPlaceEvent` / `PreVillagerDispenserPlaceEvent` を動的フックし、① `DirectEntityProtection`（`*:trader_id` 保有のガルド・ベルカ・マロン・リラ・ドルガ・セラ・トビ・ザン・ポッケ全3D商人、`fuguplayerux:pet_owner`、`isInvulnerable() == true` 等）、② `hasAI() == false`、③ `fugu*` / `mythicmobs` / `bettermodel` / `citizens` 等のカスタムPDC・タグ保持個体、④ ハント（`fugu_hunt_arena`）・レイド（`fugu_raid`）・Fugu保護領域内での捕獲／放出、⑤ ディスペンサー捕獲を **OP含め100%強制キャンセル（Fail-Closed）** する。

### 2.2 SilkSpawners_v2（`3.1.0`）
- **回収条件・ツルハシ種別・確率・コスト・言語（Q2-1 = 案A）**:
  - `messages.locale: ja`、`spawner.silktouchRequired: true`、`spawner.silktouchLevel: 1`、`spawner.pickaxeRequired: true`、`spawner.dropChance: 100`（`100%`）、`spawner.destroyable: true`、コスト **`0C`**、`update.configVersion: 4`、`update.check.enabled: false`、`hooks.shopguiplus: false`。
  - **`fugu-qol` ツルハシ種別ガード**: メインハンドが **`DIAMOND_PICKAXE` または `NETHERITE_PICKAXE`（シルクタッチLv1以上）** の場合のみシルク回収を許可する。鉄以下のツルハシやオフハンド保持シルクタッチ等でシルク回収を試みた場合は `BlockBreakEvent` / `SpawnerBreakEvent` をキャンセルして誤破壊・序盤乱獲を防止する（シルクタッチを一切持たない通常破壊は `destroyable: true` に従い通常消滅）。
- **一般プレイヤー許可範囲・爆発仕様（Q2-2 = 案A）**:
  - 一般プレイヤーは **回収 `spawner.permission.disableDestroy: true`（許可）**・**再設置 `spawner.permission.disablePlace: true`（許可）**、**スポーンエッグでの種類変更 `spawner.permission.disableChange: false`（禁止＝OP限定、`fugu-qol` 側 `SpawnerChangeEvent` でも二重防御）**。
  - 採掘時罠爆発 `spawner.explosion.{all,normal,silktouch}: []`（OFF）、TNT/クリーパー爆発ドロップなし。
- **ハント/レイド領域保護＆チャンク集積上限（Q2-3 = 案B：1チャンク最大4個）**:
  - `fugu-qol` ガードで **① ハント闘技場・レイド領域・Fugu保護領域内でのスポナー回収／設置／エッグ変更を完全遮断** し、**② 一般プレイヤー（非OP）のスポナー再設置を「1チャンクあたり最大 `4個` まで」に制限** する（既存 `Jobs` 設定は非編集）。

### 2.3 Hopplet（`0.1.22`）
- **一般利用範囲・転送速度/個数・フィルタ上限（Q3-1 = 案A）**:
  - 一般プレイヤーに通常ホッパー＋ホッパー付きトロッコ両方のフィルタ編集を許可（`plugin.yml` 既定 `default: true`）、転送速度・個数はバニラ標準（`8 tick` / `1個`）維持。
  - `Hopplet/config.json` で `enable: true`、`filter.disable_hopper_on_compilation_error: true`、`filter.edit.dialog.max_input_length: 256`、`filter.edit.dialog.show_discord: false`（および `PreFilterEditByPlayerEvent` でも256文字上限・保護領域チェックを二重強制）。
- **`FuguSignShop`（看板店チェスト）および他人保護コンテナ保護（Q3-2 = 案A：二重防御）**:
  - `Hopplet/config.json` で **`filter.transfer_next_applicable_item: false`** に固定し、`InventoryMoveItemEvent` をバイパスする2枠目以降の直接 `Inventory.addItem` 転送を完全封鎖（`FuguSignShop` の `InventoryMoveItemEvent` 保護キャンセルを100%有効化）。
  - `fugu-qol` ガードで **非オーナー（非OP）によるFugu保護コンテナ（`FuguSignShop` 看板店チェスト等）隣接位置へのホッパー・ドロッパー・各種レール設置、および直下レールへのホッパー付きトロッコ設置を拒否** する。

### 2.4 Bookshelf（`2026.1.4`）
- **収納スロット数・ホワイトリスト（Q4-1 = 案A）**:
  - `Options.BookShelfRows: 2`（**`18` スロット**）、`Options.UseWhitelist: true`（`BOOK`, `WRITABLE_BOOK`, `WRITTEN_BOOK`, `ENCHANTED_BOOK`, `KNOWLEDGE_BOOK` の5種限定）。
- **ホッパー搬入出・エンチャント台効果連動・保護連携（Q4-2 = 案C：ホッパーON・エンチャ連動ON 80%）**:
  - `Options.EnableHopperSupport: true`、`Options.EnableDropperSupport: true`、`Options.EnableEnchantmentTableBoosting: true`、`Options.EnchantmentTableBoostingMaxPercentage: 80`、`Options.Updater: false`、`Options.DisabledWorlds: ["fugu_raid", "fugu_hunt_arena"]`。
  - `fugu-qol` で `PlayerOpenBookshelfEvent` を動的フックし、ハント/レイド/Fugu保護領域内での不正開放を遮断する。

### 2.5 MinecartTrains（`1.4.3` beta）+ PuddingAPI（`2611162255` beta）
- **beta版の扱い・一般プレイヤー権限（Q5-1 = 案A）**:
  - 実運用安全設定シード（`MinecartTrains/config.yml`・`MinecartTrains/physics.yml`）＋`fugu-qol` ガードまで完成させ、一般プレイヤーもサバイバルで連結（`IRON_CHAIN`）・炭水車（`Coal Cart`）・高速線路を利用可能とする（保護領域内のみ連結不可）。
- **最大連結車両数・最高速度上限・接触轢殺・チャンクロード（Q5-2 = 案A）**:
  - `MinecartTrains/config.yml`（`config_version: 4`）: **`trains.run_over.entities: false`**（即死10,000ダメージ無効）、`trains.coupling.tool: IRON_CHAIN`、`tracks.high_speed_tracks.enable: true`、`tracks.high_speed_tracks.bed_block: REDSTONE_BLOCK`。
  - `MinecartTrains/physics.yml`（`config_version: 4`）: **`track.high_speed.max_speed: 1.0`**（秒速20m＝バニラ `0.4` の2.5倍に抑制）、`track.high_speed.acceleration: 0.008`。
  - `fugu-qol` ガードで **① 最大連結車両数 `8両` 上限**、**② ループ連結（A→…→A）および同一親車両への分岐重複連結禁止**、**③ 保護領域内での連結禁止**、**④ チャンクロード機能OFF維持＋アンロード／消失車両への孤立 `minecarttrains:coupler` PDC 自動解除（beta版 `OnVehicleMoveEvent` の null 親参照 NPE 防止）** を強制する。

### 2.6 配備範囲（Q6-1 = 案B：`configs/b243c` 配置＋`fugu-qol` 実装＋`stage-beta-26.2.ps1` 直接連携）
- `distribution/configs/b243c/<PluginName>/` 配下の5フォルダ（`VillagerInABukkit`, `SilkSpawners_v2`, `Hopplet`, `Bookshelf`, `MinecartTrains`；`PuddingAPI` は設定ファイルなし）に実運用設定シード一式を配置し、専用説明文書を `distribution/configs/b243c-3/README.md` に作成する（他 Split と共有の `distribution/configs/b243c/README.md` および共通検証スクリプト・マニフェストは非編集）。
- `distribution/scripts/stage-beta-26.2.ps1`（ASCII専用・PS 5.1）に `FuguQoL.jar`（＋`FuguQoL/config.yml` シード）および `b243c-external-plugins.json` の `split == "B-243c-3"` 6 JAR（size/SHA-256/SHA-512 検証付き）＋上記5プラグインの設定シード自動コピーを組み込み、一時空フォルダへのステージ検証を実施する（`Desktop\26.2 beta` 実フォルダや本番系ファイルは非接触）。

---

## 3. 実行手順

1. 専用 worktree／ブランチ `feat/b243c-3-logistics-vehicle` 隔離、`fugu-coord.ps1 lane-register -Modules distribution,docs,fugu-qol -Batch B-243c-3`、本計画書 `IN PROGRESS` 更新。
2. `opencode-go/muse-ember-1.1#max` 並列サブエージェント（ファイル非重複）へ実装委譲：
   - レーン1（`distribution`）: 5プラグイン6設定シード、`distribution/configs/b243c-3/README.md`、`distribution/scripts/stage-beta-26.2.ps1`（ASCII厳守）への `FuguQoL`＋`B-243c-3` 6 JAR＆設定シード連携。
   - レーン2（`fugu-qol`）: `dev.fugu.qol.feature.b243c3.*` 外部プラグイン保護・上限ガード一式＋`FuguQolPlugin` 結線＋単体テスト追加。
3. 検証実行：
   - `:fugu-qol:test` 単体テスト全実行 PASS ＆ `:fugu-qol:jar` ビルド PASS。
   - `pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-3`（6/6 PASS）＆ `verify-b243c-external-plugins-static.ps1 -Split B-243c-3` PASS ＆ `test-b243c-external-plugins.ps1` PASS ＆ `stage-beta-26.2.ps1 -SkipBuild` 一時空フォルダ検証 PASS。
   - `slot-2` 予約キュー経由で `verify-b243c-external-plugins.ps1 -Slot slot-2 -Split B-243c-3 -EvidenceDir "docs\audits\2026-12-20-b243c-3-evidence"` → ライブ 2 回連続 PASS・Fugu/Via エラー0・SHA-256 完全復元・リース解放。
4. 独立パトロール 4 体（Read-Only：`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）で P0=0 / P1=0 合格。
5. 監査記録 `docs/audits/2026-12-20-B-243c-3-verification.md` 作成、本計画書を `CLOSED PASS` 化 → コミット → `merge` リース取得＆`check-main-clean` → `main` 統合 → リース解放・`lane-done`・worktree 片付け。

---

## 4. 完了条件

- [x] 実運用設定テンプレート5プラグイン6ファイル＋`distribution/configs/b243c-3/README.md`＋`stage-beta-26.2.ps1`（ASCII 0違反）連携完了（一時空フォルダステージ検証 PASS）
- [x] `fugu-qol` の B-243c-3 保護・上限ガード一式実装＆`:fugu-qol:test` 全実行 PASS（51スイート 509件 PASS／新規69件 PASS）
- [x] `-Split B-243c-3` ピン6/6・静的検証 PASS（依存不足0・衝突0）
- [x] 実運用設定適用状態で `slot-2` ライブ検証 2 回連続 PASS（6プラグイン＋Fugu 回帰、Fugu/Via エラー0）
- [x] スロット SHA-256 完全復元・リース解放
- [x] 独立パトロール4体 P0=0 / P1=0
- [x] 監査記録・計画 CLOSED PASS・`main` 統合・片付け
- **未検証明記**: 実クライアント（FuguCompanion 導入 GUI）での各プラグイン網羅的操作・バケツ捕獲拒否実操作・トロッコ8両走行手触り等の最終目視確認（ユーザー担当）、本番配備（B-092 ゲート）

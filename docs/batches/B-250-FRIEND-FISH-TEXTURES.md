# Batch B-250: 友達作カスタム魚テクスチャ 30 種導入＆新魚種 21 種追加（全 56 種化）

- **状態**: `CLOSED`
- **作成日**: 2026-12-14
- **完了日**: 2026-12-14
- **対象モジュール**: `fugu-fishing`, `fugu-companion-client`, `fugu-companion-fabric`, `distribution/resourcepack/fugu-fishing`, `distribution/scripts/build-unified-resourcepack.ps1`（確認・ビルド）
- **ワークツリー / ブランチ**: `wt-b250-friend-fish-textures` / `feat/b250-friend-fish-textures`
- **参照設計書**: `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`, `AGENTS.md`

---

## 1. 目的とユーザー確定仕様

友達が作成した 16×16 ドット絵テクスチャ **全 30 枚**（`C:\Users\12100f\Downloads\fish\fish\*.png`）を Fugu Platform 統合リソースパック（`FuguUnifiedPack.zip`）へ統合し、以下を実現する。

1. **既存 35 種のうち 9 種のテクスチャ差し替え**（既存 `fish_id`・DB 釣果・図鑑データと 100% 互換）。
2. **新魚種 21 種の追加**（全 35 種 → **全 56 種**）。
   - ユーザー確定の 4 点調整反映済み:
     - `shouyu.png` → **しょう油差し** (`shouyu_sashi` / Common / 40 C)
     - `reishouo.png` → **うお(笑)** (`uo_wara` / **Epic** / 2,100 C)
     - `kajiki.png` → **カジキ** (`kajiki` / Rare / 780 C)
     - `omaewoKesuhouhou.png` → **Q:お前を消す方法** (`omaewo_kesu_houhou` / Rare / 880 C)
3. **図鑑マイルストーン報酬の拡張**:
   - 既存 4 段階（`10種: 2,000C`, `20種: 5,000C`, `30種: 12,000C`, `35種: 30,000C`）を維持しつつ、**`45種: 40,000C`** と **`56種（コンプ）: 60,000C`（称号「海神の釣り師」）** を追加。
4. **全表示経路へのテクスチャ反映**:
   - 釣果アイテム（手持ち・インベントリ・ドロップ）・水槽（`FishDisplayManager`）・魚拓（`FishDisplayManager`）: `FishItems.createFishItem` でカスタム `item_model`（`fugu_fishing:fish_<id>`）を付与。
   - 旧チェスト GUI（`FishingChestGui`）: 図鑑・売却アイコンへ `item_model` を付与し、マイルストーン 6 段階（スロット 38..43）に対応。
   - Companion `/fish` 専用 UI（`FishingTerminalScreen`）: 左ドック拡大プレビュー・図鑑グリッド・売却グリッド・記録タブの 4 箇所で `DataComponents.ITEM_MODEL` に `fugu_fishing:fish_<fishId>` を付与（`FFI1` プロトコル非破壊）。レア度フィルタ件数・空マイルストーン文言も 56 種準拠へ更新。

---

## 2. 全 30 種テクスチャマッピング＆新魚種 21 種仕様

### 2-1. 既存 9 種のテクスチャ差し替え

| 既存 `fish_id` | 魚名 | レア度 | 元ファイル | `item_model` |
|---|---|---|---|---|
| `funa` | フナ | Common | `funa.png` | `fugu_fishing:fish_funa` |
| `aji` | アジ | Common | `aji.png` | `fugu_fishing:fish_aji` |
| `namazu` | ナマズ | Common | `namzu.png` | `fugu_fishing:fish_namazu` |
| `piranha` | ピラニア | Common | `pirania.png` | `fugu_fishing:fish_piranha` |
| `madai` | マダイ | Uncommon | `tai.png` | `fugu_fishing:fish_madai` |
| `unagi` | ウナギ | Uncommon | `unagi.png` | `fugu_fishing:fish_unagi` |
| `kuromaguro` | クロマグロ | Rare | `maguro.png` | `fugu_fishing:fish_kuromaguro` |
| `itou` | 幻のイトウ | Rare | `itou.png` | `fugu_fishing:fish_itou` |
| `chochin_anko` | チョウチンアンコウ | Rare | `ankou.png` | `fugu_fishing:fish_chochin_anko` |

### 2-2. 新魚種 21 種（全 56 種化・内訳: Common 18 / Uncommon 15 / Rare 11 / Epic 9 / Legendary 3）

| `fish_id` | 魚名 | レア度 | ベース素材 | 元ファイル | 生息地 | 時間 / 天候 | サイズ (cm) | 密度 | 基本売価 | 深海 | フレーバー |
|---|---|---|---|---|---|---|---:|---:|---:|:---:|---|
| `fish_bone` | 魚の骨 | Common | `COD` | `hone.png` | RIVER, OCEAN, WARM_OCEAN, COLD_OCEAN, SWAMP, JUNGLE, FROZEN, CAVE | ANY / ANY | 12–30 | 0.65 | 25 | No | 誰かが食べ残した見事な骨 |
| `shouyu_sashi` | しょう油差し | Common | `COD` | `shouyu.png` | RIVER, OCEAN, WARM_OCEAN | ANY / ANY | 8–16 | 0.70 | 40 | No | お弁当の定番がなぜか泳いでいる |
| `kingyo` | キンギョ | Common | `TROPICAL_FISH` | `kingyo.png` | RIVER, SWAMP | DAY / ANY | 12–28 | 0.80 | 70 | No | 縁日のように華やかな赤い小魚 |
| `guppy` | グッピー | Common | `TROPICAL_FISH` | `guppi.png` | JUNGLE, WARM_OCEAN | ANY / ANY | 8–20 | 0.75 | 75 | No | 鮮やかな尾びれが揺れる熱帯魚 |
| `mizukurage` | ミズクラゲ | Common | `TROPICAL_FISH` | `kurage.png` | OCEAN, WARM_OCEAN, COLD_OCEAN | ANY / ANY | 15–45 | 0.65 | 80 | No | 波間をふわふわ漂う半透明のクラゲ |
| `demekin` | デメキン | Common | `TROPICAL_FISH` | `demekin.png` | RIVER, SWAMP | NIGHT / ANY | 12–28 | 0.85 | 85 | No | 大きな瞳が愛らしい夜の金魚 |
| `suzuki` | スズキ | Uncommon | `COD` | `suzuki.png` | OCEAN, RIVER | ANY / ANY | 40–85 | 1.00 | 210 | No | 汽水域を回遊する銀鱗の出世魚 |
| `akagani` | アカガニ | Uncommon | `SALMON` | `kani.png` | OCEAN, WARM_OCEAN, COLD_OCEAN | ANY / ANY | 20–50 | 1.10 | 240 | No | 立派なハサミを掲げる赤いカニ |
| `nyuudou_kajika` | ニュウドウカジカ | Uncommon | `PUFFERFISH` | `ojisan.png` | COLD_OCEAN, OCEAN | ANY / ANY | 30–65 | 1.05 | 260 | Yes | 深海から来た哀愁ただよう珍魚 |
| `ise_ebi` | イセエビ | Uncommon | `SALMON` | `shrimp.png` | WARM_OCEAN, OCEAN | NIGHT / ANY | 25–55 | 1.15 | 290 | No | 夜の岩礁に潜む豪華な海老 |
| `nishikigoi` | ニシキゴイ | Uncommon | `TROPICAL_FISH` | `nishikigoi.png` | RIVER, SWAMP | DAY / ANY | 40–88 | 1.00 | 300 | No | 紅白の模様が美しい泳ぐ宝石 |
| `ecchi_gani` | エッチガニ | Rare | `SALMON` | `ecchiGani.png` | WARM_OCEAN, OCEAN | NIGHT / ANY | 28–62 | 1.10 | 680 | No | 夜の海辺で怪しく光る話題のカニ |
| `kajiki` | カジキ | Rare | `SALMON` | `kajiki.png` | OCEAN, WARM_OCEAN | DAY / ANY | 110–210 | 1.20 | 780 | Yes | 鋭い吻で大海原を切り裂く高速魚 |
| `robofish` | ロボフィッシュ | Rare | `COD` | `robofish.png` | CAVE, COLD_OCEAN | ANY / ANY | 45–105 | 1.35 | 820 | No | 金属の鱗が駆動音を立てる機械魚 |
| `omaewo_kesu_houhou` | Q:お前を消す方法 | Rare | `TROPICAL_FISH` | `omaewoKesuhouhou.png` | OCEAN, WARM_OCEAN, FROZEN | ANY / ANY | 80–160 | 0.95 | 880 | No | 何について調べますか？ |
| `hoojirozame` | ホオジロザメ | Epic | `COD` | `same.png` | OCEAN, COLD_OCEAN | ANY / ANY | 150–290 | 1.35 | 2050 | Yes | 外洋に君臨する白銀の捕食者 |
| `uo_wara` | うお(笑) | Epic | `TROPICAL_FISH` | `reishouo.png` | RIVER, SWAMP, OCEAN | ANY / ANY | 35–80 | 0.90 | 2100 | No | すべてを冷笑する謎の微笑み魚 |
| `mirabo_ankou` | ミラボーアンコウ | Epic | `PUFFERFISH` | `miraboAnkou.png` | OCEAN, CAVE | NIGHT / ANY | 75–165 | 1.15 | 2200 | Yes | 怪光で獲物を誘う深淵の怪魚 |
| `gyaku_ningyo` | 逆人魚 | Epic | `SALMON` | `ningyo.png` | WARM_OCEAN, OCEAN | NIGHT / ANY | 110–200 | 1.00 | 2350 | No | 上半身が魚で下半身が人の珍伝説 |
| `kanta_fish` | カンタフィッシュ | Epic | `TROPICAL_FISH` | `kantaFish.png` | RIVER, OCEAN, WARM_OCEAN | ANY / ANY | 85–180 | 1.10 | 2500 | No | どこか見覚えのある風格漂う大魚 |
| `gold_kanta_fish` | 黄金カンタフィッシュ | Legendary | `PUFFERFISH` | `goldKantaFish.png` | (OCEAN, RIVER + NIGHT + RAIN) OR (END_WATER + ANY + ANY) | 複合 | 180–380 | 1.35 | 7777 | No | 黄金に輝く究極のカンタフィッシュ |

---

## 3. リソースパック構成（`distribution/resourcepack/fugu-fishing/`）

`build-unified-resourcepack.ps1` の自動検出規約に従い、以下の 90 ファイルを配置する：

- `assets/fugu_fishing/textures/item/fish_<fish_id>.png`（30 ファイル・元 PNG を無劣化コピー）
- `assets/fugu_fishing/models/item/fish_<fish_id>.json`（30 ファイル・UTF-8 BOM なし）:
  ```json
  {"parent":"minecraft:item/generated","textures":{"layer0":"fugu_fishing:item/fish_<fish_id>"}}
  ```
- `assets/fugu_fishing/items/fish_<fish_id>.json`（30 ファイル・UTF-8 BOM なし）:
  ```json
  {"model":{"type":"minecraft:model","model":"fugu_fishing:item/fish_<fish_id>"}}
  ```

`build-unified-resourcepack.ps1` を実行し、`FuguUnifiedPack.zip` および `FuguUnifiedPack.manifest.json` を再生成する。

---

## 4. 実装計画（並列委譲・ファイル非重複）

- **実装係 A（Muse Ember 1.1 / max）**: リソースパック 90 ファイル配置＆`build-unified-resourcepack.ps1` 実行検証
- **実装係 B（Muse Ember 1.1 / max）**: `fugu-fishing`（`FishSpecies`, `FishCatalog`, `FishItems`, `FishingConfig`, `config.yml`, `plugin.yml`, `FishingChestGui`, `FishingHubPanelProvider`, 既存・新規単体テスト）
- **実装係 C（Muse Ember 1.1 / max）**: `fugu-companion-client` + `fugu-companion-fabric`（`FishingCustomModels`, `FishingSnapshot.EMPTY`, `FishingTerminalScreen`, `FishingUiBotScenario` での友達テクスチャ実写確認＋単体テスト）

---

## 5. 品質ゲート・検証計画

1. **ビルド＆単体テスト全実行**:
   - `:fugu-fishing:test`, `:fugu-companion-client:test`, `:fugu-companion-fabric:compileClientBotJava`, `:fugu-companion-fabric:test` 全 PASS。
2. **独立コードパトロール（並列 4 体・Read-Only・新規セッション）**:
   - `meta/muse-ember-1.1#max` × 3 体（リソースパック＆モデル整合 / `fugu-fishing` ロジック＆互換性 / `fugu-companion-*` UI＆プロトコル非破壊）
   - `opencode-go/subq-savant-1.4-free#max` × 1 体（全体横断・境界値・セキュリティ・デプロイ整合）
   - 合格基準: `P0=0 / P1=0`。
3. **実機検証（`slot-2` 優先）**:
   - `stage-prod-26.2.ps1 -Target auto -StageS5 -StageS6F -StageNext -StageS9 -StageS10` で最新 JAR + `FuguUnifiedPack.zip` を配備。
   - `live-test.ps1 -Scenario fishing` を **2 回連続 PASS**。
   - `real-client-test.ps1 -Scenario fishing-ui` で実 Minecraft 26.2 OpenGL 撮影（`/fish` 図鑑・詳細プレビュー・売却・旧チェスト GUI・水槽＆魚拓に友達テクスチャが描画されている証拠スクショ）。
   - `harness_bus_call_agy`（`gemini-4-neon`）による独立 Vision QA で紫黒欠損 0・友達テクスチャ描画確認 PASS。
4. **保護対象**: 本番サーバー（`26.2 - コピー`）・`pins.json`・本番 DB は一切触らない。

---

## 6. 完了・検証証拠（2026-12-14）

- **単体テスト全 PASS**: `:fugu-fishing:test`, `:fugu-companion-client:test`, `:fugu-companion-fabric:compileClientBotJava`, `:fugu-companion-fabric:test`, `:fugu-command-hub:test` すべて `BUILD SUCCESSFUL`（サーバー 30 種 ID とリソースパック `fish_*.png` 30 枚の自動突合テスト、旧 `config.yml` 4 段階互換マージテスト、`totalSpecies` 欠落時 56 フォールバックテスト含む）。
- **独立パトロール 4 体並列（Muse Ember 1.1 × 3 ＋ SubQ Savant 1.4 × 1）全 PASS（`P0=0 / P1=0`）**:
  - パトロール 1（リソースパック＆3 者 30 種 ID 一致）: `docs/audits/2026-12-14-B-250-patrol-1-pack.md` — **PASS**（`P0=0 / P1=0 / P2=0`）
  - パトロール 2（`fugu-fishing` 56 種・`item_model`・マイルストーン）: `docs/audits/2026-12-14-B-250-patrol-2-fishing.md` — **PASS**（`P0=0 / P1=0 / P2=4`）
  - パトロール 3 R2/R4（`fugu-companion-*`・`HubCatalog`・パック受諾・6 段階チップ）: `docs/audits/2026-12-14-B-250-patrol-3-companion-r2.md`, `docs/audits/2026-12-14-B-250-patrol-3-companion-r4.md` — **PASS**（`P0=0 / P1=0 / P2=1`）
  - パトロール 4 R2（横断・旧 `config.yml` 互換・安全ゲート）: `docs/audits/2026-12-14-B-250-patrol-4-cross-r2.md` — **PASS**（`P0=0 / P1=0 / P2=1`）
- **実 Minecraft 26.2 クライアント検証（`slot-2` / `real-client-test.ps1 -Scenario fishing-ui`）2 回連続 PASS**:
  - 1 回目・2 回目とも `exit=0 / reportPass=True / screenshots=8 / fuguErrors=0`（`properties`・`ops` SHA-256 一致）。
  - 証拠スクリーンショット: `docs/audits/2026-12-14-B-250-evidence-shots/01-menu-fishing-panel.png`〜`08-fishing-world-aquarium-gyotaku.png`（全 8 枚）。
- **独立 Vision QA（R2・`gemini-4-neon`）**: `docs/audits/2026-12-14-B-250-visual-qa-r2.md` — **PASS**（`P0=0 / P1=0 / P2=4`）。紫黒チェック 0 箇所、Companion UI・旧チェスト GUI・ホットバー・右手 3D・壁掛け魚拓 `うお(笑)`・ガラス水槽すべてで友達作ドット絵の実描画と 6 段階マイルストーンチップの完全視認を確認。
- **2-Bot ライブテスト（`slot-2` / `live-test.ps1 -Scenario b184-fishing`）2 回連続 PASS**:
  - 1 回目: `20261214-185733-slot-2-p2708-b184-fishing.json`（`pass=true / steps=5 / fuguVia=0`）
  - 2 回目: `20261214-190235-slot-2-p28620-b184-fishing.json`（`pass=true / steps=5 / fuguVia=0`）

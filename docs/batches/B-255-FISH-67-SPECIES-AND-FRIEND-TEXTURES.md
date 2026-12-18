# Batch B-255: 友達作さかなテクスチャ追加 12 枚（既存差替 1＋新魚種 11＝全 67 種化・マイルストーン 67 追加）

- **状態**: `CLOSED`
- **作業日**: 2026-12-18
- **対象モジュール**: `fugu-fishing`, `fugu-fishing-core`, `fugu-cooking`, `fugu-companion-client`, `fugu-companion-fabric`, `fugu-command-hub`, `distribution`, `docs`
- **ブランチ / worktree**: `feat/b255-fish-67-species` / `wt-b255-fish-67-species`
- **関連**: [B-250](B-250-FRIEND-FISH-TEXTURES.md), [B-252](B-252-FISH-COOKING-CATALOG-SYNC-AND-DOCS.md), [B-253](B-253-COOKING-INGREDIENTS-EXPANSION.md)

---

## 1. ユーザー確定仕様（2026-12-18）

友達から追加で届いた 16×16 魚テクスチャ **12 枚**（チャット添付画像を `C:\Users\12100f\Downloads\fish_new\fish\` に展開済み）を統合する。

### 1-1. 既存テクスチャ差替（1 枚・新魚種なし）
| 元ファイル | 既存 fish_id | 魚名 | レア度 | 備考 |
|---|---|---|---|---|
| `brakkubasu.png` | `black_bass` | ブラックバス | Uncommon | 既存種の `customTexture` を false→true に変更し、`fish_black_bass.png` を追加（ステータス・ID 不変） |

### 1-2. 新魚種 11 種（全 67 種化: Common20 / Uncommon19 / Rare14 / Epic11 / Legendary3）

| fish_id | 魚名 | レア度 | 元ファイル | 基底 Material | 生息地 | 時間 / 天候 | サイズ(cm) | 密度 | 基本売価 | 深海 | フレーバー |
|---|---|---|---|---|---|---:|---:|---:|:---:|---|
| `ika` | イカ | Common | `ika.png` | COD | OCEAN, WARM_OCEAN, COLD_OCEAN | NIGHT / ANY | 20–55 | 1.05 | 110 | No | 夜の海をゆったり漂う軟体魚 |
| `tanago` | タナゴ | Common | `tanago.png` | COD | RIVER | DAY / ANY | 6–14 | 0.75 | 65 | No | 淡い縞模様が愛らしい淡水の小魚 |
| `kinsyake` | キンサケ | Uncommon | `kinsyake.png` | SALMON | RIVER, COLD_OCEAN | ANY / ANY | 40–85 | 1.00 | 230 | No | 銀色の体で川を遡上する鮭 |
| `tako` | タコ | Uncommon | `tako.png` | COD | OCEAN, WARM_OCEAN | NIGHT / ANY | 30–90 | 1.05 | 250 | No | 8本の腕を器用に使う海の知恵者 |
| `kame` | カメ | Uncommon | `kame.png` | TROPICAL_FISH | OCEAN, WARM_OCEAN | DAY / ANY | 30–80 | 1.05 | 260 | No | ゆっくりと大海を旅する甲羅の賢者 |
| `pinkkurage` | ピンククラゲ | Uncommon | `pinkkurage.png` | TROPICAL_FISH | OCEAN, WARM_OCEAN | ANY / ANY | 12–38 | 0.65 | 220 | No | 桃色に淡く輝く幻想的なクラゲ |
| `akaika` | アカイカ | Rare | `akaika.png` | SALMON | OCEAN, COLD_OCEAN | NIGHT / ANY | 45–110 | 1.35 | 780 | Yes | 深い海を赤く染めて泳ぐ大型のイカ |
| `tatunootoshigo` | タツノオトシゴ | Rare | `tatunootoshigo.png` | TROPICAL_FISH | WARM_OCEAN | DAY / ANY | 6–20 | 0.85 | 640 | No | 海草に擬態する愛らしい竜の末裔 |
| `ushigaeru` | ウシガエル | Rare | `ushigaeru.png` | COD | SWAMP, RIVER | NIGHT / ANY | 15–32 | 1.15 | 700 | No | 夜の沼に響く低い鳴き声の主 |
| `manbo` | マンボウ | Epic | `manbo.png` | TROPICAL_FISH | OCEAN, WARM_OCEAN | DAY / ANY | 120–320 | 1.35 | 2,100 | Yes | 巨体でゆったり漂う海の太陽 |
| `kurione` | クリオネ | Epic | `kurione.png` | TROPICAL_FISH | COLD_OCEAN, FROZEN | ANY / ANY | 2–6 | 0.80 | 1,900 | Yes | 流氷の海を舞う天使のような珍魚 |

- すべて `customTexture=true`、`item_model = fugu_fishing:fish_<fish_id>`。
- 価格・レア度・上記ステータスはユーザー確認済み（2026-12-18）。
- 既存 56 種の ID・ステータス・挙動は不変（`black_bass` はテクスチャ付与のみ）。

### 1-3. 図鑑マイルストーン（ユーザー確認済み）
- 既存 `10/20/30/35/45/56` 報酬（2k/5k/12k/30k/40k/60k）は維持。
- **`67` 種に新規報酬 `100,000C` を追加**。称号「海神の釣り師」は全 67 種達成（`TOTAL_SPECIES`）で付与（既存の `milestoneTitle` 仕様どおり）。
- 旧 config.yml（56 までのみ記載）でも `defaultMilestones()` ベースのマージにより 67 報酬が既定値として有効。

---

## 2. 実装変更

### 2-1. `fugu-fishing`
- `FishCatalog`: `TOTAL_SPECIES=67`、新規 11 種追加、`black_bass` の `customTexture=true`、Javadoc 更新。
- `FishSpecies` Javadoc 67 種へ。
- `FishingConfig`: `defaultMilestones()` に `67: 100_000L` 追加。`COMPLETE_TITLE_JA` は全 67 種達成で付与（ロジック不変）。
- `FishingChestGui`: `MILESTONE_COUNTS` を `{10,20,30,35,45,56,67}` へ。既存 6 枠（10→38 … 56→43）は動かさず、新 67 種チップを空きスロット 44 へ追加（`MILESTONE_SLOTS = {38..44}`、slot 37 は filler 維持、filter 36・下部バー 45 以降と非競合）。
- `FishingHubPanelProvider`: 固定「56種図鑑」文言を 67 種へ。`plugin.yml` description を 67-species へ。`config.yml` の `dex-milestones` に `67: 100000` とコメント更新。
- テスト: 件数・レア度内訳（20/19/14/11/3）・新 11 種の存在/名前/material/生息地/時間/天気/価格/サイズ/密度/customTexture、`black_bass` customTexture true・他 56 種不変、マイルストーン既定値（67=100,000）、旧 56 マイルストーン config マージ互換、カスタムテクスチャ 42 ファイルとカタログ ID の突合（B-250 テスト更新）。

### 2-2. `fugu-fishing-core` / `fugu-cooking`
- `FishCoreCatalog`: `TOTAL_SPECIES=67`、新 11 種（id/名前/レア度/生息地タグ）追加。`black_bass` は既存どおり OVERWORLD。
- 生息地タグ: END/NETHER なしのため全 11 種 OVERWORLD（`kurione` = COLD_OCEAN/FROZEN/OVERWORLD、`ushigaeru` = SWAMP/RIVER/OVERWORLD 等）。料理の `FishBonusLogic` は共有カタログ経由で自動 67 種化。
- テスト更新: `FishCoreCatalogTest` 67 種・内訳、`FishCoreCatalogSyncTest`（fishing 正本と 67 種完全一致）、`FishBonusLogicTest` 67 種・内訳と新魚名（イカ/マンボウ/クリオネ等）確認。

### 2-3. Companion / Hub
- `FishingCustomModels`: カスタムモデル対象を 30→**42** ID に拡張（既存 30＋`black_bass`＋新 11）。テスト更新。
- `FishingProtocolCodec` / `FishingSnapshot`: 欠落時フォールバック `totalSpecies` 56→67。
- `FishingTerminalScreen`: フィルタツールチップ件数（Common20/Uncommon19/Rare14/Epic11/Legendary3）、全レア度「67種」、マイルストーンテキスト（56 の後へ 67 追加）、7 チップ表示のレイアウト確認（ストリップ幅・ラベルが破綻しないこと）。`FishingLayoutMath` 等の固定数があれば更新。
- `HubCatalog`: 釣り導線文言「56種」→「67種」。関連テスト更新。

### 2-4. リソースパック / 検証
- `distribution/resourcepack/fugu-fishing/assets/fugu_fishing/`:
  - `textures/item/fish_black_bass.png` を `brakkubasu.png` からコピー（無劣化）。
  - 新 11 種の `fish_<id>.png`（元 PNG を無劣化コピー）、`models/item/fish_<id>.json`、`items/fish_<id>.json` を既存規約どおり追加（計 12 種 × 3 = 36 ファイル追加）。
- `distribution/json?` なし。`build-unified-resourcepack.ps1` はソース走査のため自動反映（fugu_fishing 42 テクスチャ/126 ファイルになることをステージで確認）。
- ステージで `FuguUnifiedPack.zip` を再生成（リポジトリ管理外の生成物）。
- `distribution/live-test/scenarios/b184-fishing.mjs`: `species=56` 期待を 67 へ更新（互換チェックは既存のまま）。必要なら新魚 1 種（例: `manbo`/`ika`）を `fish admin give/catch` で付与し custom model/PDC を確認するステップを追加。
- 単体テスト: `fugu-fishing`, `fugu-fishing-core`, `fugu-cooking`, `fugu-companion-client`, `fugu-companion-fabric`（client）を実行。
- ライブテスト: `b184-fishing` 2 回連続 PASS（slot-2 優先）。
- 独立パトロール 4 体（`ember`×3＋`subq-savant`×1）`P0=0 / P1=0`。
- 監査ログ `docs/audits/2026-12-18-B-255-*.md`。merge 時に main 側で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新。

---

## 3. 非ゴール・互換性
- 既存 56 種の魚名/ID/ステータス/売価/サイズ/生息地は不変（`black_bass` は見た目のみ）。レア度抽選の重み（52/27/14/5.5/1.5%）は不変だが、同レア度内に新 11 種が加わるため個別種の当選確率は再配分される（B-250 時と同様）。
- 既存料理レシピ 40 種・料理食材・`fugu-cooking` の食材挙動は B-252 の共有カタログ同期のみ（新魚は料理互換 PDC 経由で自動利用可能、専用好み魚追加はしない）。
- 旧セーブ・既存 DB・既存所持魚 PDC 互換。
- 本番 `26.2 - コピー`・`pins.json`・本番 DB 未接触。

## 4. 完了条件（Acceptance Criteria）
- [x] 12 テクスチャ（既存 `black_bass` 差替＋新 11 種）をリソースパックへ統合、モデル/items JSON 追加
- [x] 釣りカタログ 56→67 種、`fugu-fishing-core` 67 種、料理側共有カタログ 67 種同期
- [x] マイルストーン 67 種報酬 100,000C 追加（既存 56 まで維持）、称号は 67 種達成で付与
- [x] Companion カスタムモデル 42 ID・件数表示 20/19/14/11/3・マイルストーン 7 チップ対応（既存 6 枠 38..43 維持・67 は 44 へ追加）
- [x] 関連モジュール単体テスト全 PASS、`b184-fishing` 2 回連続 PASS、独立パトロール 4 体 `P0=0/P1=0`
- [x] 監査ログ記録・計画書 CLOSED 化・`main` 統合＋STATUS/NEXT-CONTEXT 反映

---

## 5. 実装・検証結果（2026-12-18）

- **実装コミット**: `04336195`（実装）＋ `0878e73c`（パトロール P1/P2 修正: 既存マイルストーンスロット互換維持・clientBot 67種ゲート・テスト追加）
- **単体テスト**: `:fugu-fishing-core:test` 4 / `:fugu-fishing:test` 63 / `:fugu-cooking:test` 237 / `:fugu-companion-client:test` 689 / `:fugu-companion-fabric:test` 379 / `:fugu-command-hub:test` 72 = **1,444 tests PASS**（fail/error/skip 0、`--rerun-tasks`）。
- **リソースパック**: 42 種 × (PNG/models/items) = 126 ファイル（追加36のみ・既存30不変）。元PNG12枚と SHA-256 一致、全16×16。`FuguUnifiedPack.zip` は entries=1259 / fish=126 / 15,549,167 bytes / SHA-256 `89ea2d492a8dbbd753aceeb6043f37708a65396413e53e306111ed7d2967290e`。
- **ライブテスト**: `slot-2` で `b184-fishing` が **2 回連続 PASS**（fix 後、`20261218-232145-...` steps=6、`20261218-232600-...` steps=6、fuguOrViaError=0）。`(b2)` の manbo PDC/item_model を含む全ステップ PASS、10種マイルストーンをクリーン DB から再取得して確認。
- **独立パトロール**: 4 体（Ember×3＋SubQ×1）で P1/P2 を検出後修正、再パトロールで **P0=0 / P1=0 / P2=0**。詳細は [検証レポート](../audits/2026-12-18-B-255-verification.md) と各パトロールログを参照。
- **注記**: `stage-prod-26.2.ps1` は B-221 の外部 infra state 未初期化（`BACKUP_ROOT_REQUIRED`）で停止したため、`build-unified-resourcepack.ps1` で生成した統一パックとビルド済み JAR を検証スロット `slot-2` へ直接配備してライブ検証した（manifest の一時パッチは検証後 `git checkout` で復元、コミットなし）。

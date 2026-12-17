# Batch B-252: 料理×釣り魚カタログ単一ソース同期＆B-250文書反映

- **状態**: `CLOSED`
- **作業日**: 2026-12-16（完了 2026-12-17）
- **対象モジュール**: `fugu-fishing-core`（新設）, `fugu-fishing`, `fugu-cooking`, `settings.gradle.kts`, `README.md`
- **ブランチ / worktree**: `feat/b252-fish-catalog-sync` / `wt-b252-fish-catalog-sync`
- **関連**: [B-250](B-250-FRIEND-FISH-TEXTURES.md), [B-185](B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md), `AGENTS.md`

---

## 1. 背景・ゴール / 非ゴール

### 背景
B-250 で釣り図鑑が 35 種 → 56 種（Common 18 / Uncommon 15 / Rare 11 / Epic 9 / Legendary 3）になったが、`fugu-cooking` 側の `FishBonusLogic` は旧 35 種時代の魚カタログを独自に持っており以下が壊れている:

- 新 21 種の名前が料理の釣獲クレジット等で「新鮮な魚」フォールバックになる
- 新 21 種は `DishCatalog` の好み魚（`preferredFishIds`）に 1 種も入っていない
- 旧 ID 不一致（`chouchin_ankou` / `golden_carp` / `ryugu_oarfish` / `star_sea_whale` など）が残存
- `DishCatalog` の好み魚に釣りに存在しない `katsuo` が残り、発動不能な死んだボーナスになっている
- `starlight_whale` / `gold_kanta_fish` はエンド系補助バフ（夜間視界・落下軽減）の判定が OVERWORLD フォールバックになる

またメイン文書（`README.md` / `docs/STATUS.md` / `docs/NEXT-CONTEXT.md`）が旧 35 種表記のままで B-250 が未反映。

### ゴール
1. 魚の共有属性（`id` / 日本語名 / レア度 / 生息地分類）を純 Java 新モジュール **`fugu-fishing-core`** に単一ソース化し、`fugu-cooking` がそこからカタログを構築する（全 56 種）。
2. `fugu-fishing` の `FishCatalog`（56 種の正本）と `fugu-fishing-core` の完全一致を単体テストで強制する（双方向: ID 集合・名前・レア度・生息地分類）。
3. `DishCatalog` の不整合 `katsuo` を実在の近縁魚 `suzuki` に修正し、全 `preferredFishIds` が実在することをテストで強制する。
4. `README.md` の `fugu-fishing` 表記を「35 種」→「56 種」へ更新する。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は並列ルールに従い **merge 統合時に main 側で更新**する。
5. 単体テスト全実行、独立パトロール 4 体、ライブテスト 2 回連続 PASS の証跡を残す。

### 非ゴール
- レア度重み・出現率・報酬額などのバランス変更（数値確認待ち・別バッチ）
- 新規料理レシピ / 新魚テクスチャ（残り 26 種は別途協議）
- 釣り図鑑の ID・DB スキーマ・PDC キー・価格・ドロップ仕様の変更
- `fugu-core-*` / `fugu-contracts` / リソースパック / 本番 `26.2 - コピー` への接触

---

## 2. 設計・変更ファイル

### 2-1. 新設 `fugu-fishing-core`（純 Java・Paper 非依存）
- `fugu-fishing-core/build.gradle.kts`: `java-library` + JUnit 5（`fugu-life-core` と同型）。
- パッケージ `dev.fugu.fishing.core`:
  - `FishCoreRarity` (`COMMON` / `UNCOMMON` / `RARE` / `EPIC` / `LEGENDARY`)
  - `FishCoreHabitat` (`OVERWORLD` / `NETHER_LAVA` / `END`)
  - `FishCoreSpecies` record (`id`, `jaName`, `rarity`, `habitats: Set<FishCoreHabitat>`)
  - `FishCoreCatalog`（56 種の不変カタログ、`all()`, `find(id)`, `totalSpecies()` など）
- B-250 の `FishCatalog` と同内容の共有属性のみを持つ（価格・サイズ・天候・フレーバー等の釣り専用データは持たない）。
- 生息地分類の規則: スポーン条件に `NETHER_LAVA` を含めば `NETHER_LAVA`、`END_WATER` を含めば `END`、オーバーワールド系生息地を含めば `OVERWORLD` を **該当タグ全部** `Set` に持つ（例: `starlight_whale` = `{OVERWORLD, END}`, `gold_kanta_fish` = `{OVERWORLD, END}`）。料理側は従来通り `NETHER_LAVA` 優先 → `END` → `OVERWORLD` で単一分類に解決する。
- `settings.gradle.kts` に `"fugu-fishing-core"` を追加。

### 2-2. `fugu-cooking`
- `build.gradle.kts`:
  - `implementation(project(":fugu-fishing-core"))`
  - `testImplementation(project(":fugu-fishing-core"))`
  - `tasks.jar` で `fugu-fishing-core` の JAR 内容を同梱（`fugu-life` / `fugu-life-core` と同方式）。プラグイン実行時に外部依存を増やさない。
- `catalog/FishBonusLogic.java`:
  - ハードコード `CATALOG`（35 件）を廃止し、`FishCoreCatalog.all()` から `FishSpecies` マップを構築。
  - `FishCoreRarity` → 既存 `FishRarity` は `valueOf` で変換。
  - 生息地は `habitats.contains(NETHER_LAVA)` → `NETHER_LAVA`、`contains(END)` → `END`、それ以外 `OVERWORLD`。
  - `displayNameFor` / `findSpecies` / `allSpecies` / `resolveHabitat` のシグネチャと既存挙動は維持（戻り値データのみ 56 種化）。
  - クラス Javadoc の「35 fish species」を 56 に更新。
- `catalog/DishCatalog.java`:
  - `shrimp_doria` の `preferredFishIds` の `"katsuo"` を `"suzuki"` に差し替え（実在魚のみ・カツオ類似の白身魚）。
- テスト `FishBonusLogicTest`:
  - 全 56 種（18/15/11/9/3）検証へ更新。
  - 旧 ID 使用箇所を新 ID へ更新（`nether_lava_eel` → `lava_utsubo_king`、`chorus_koi` → `chorus_coelacanth`、`ryugu_oarfish` → `ryugu_no_tsukai`）。
  - 新規追加: 新 21 種の表示名（例 `uo_wara` → `うお(笑)`、`omaewo_kesu_houhou` → `Q:お前を消す方法`、`kajiki` → `カジキ`、`shouyu_sashi` → `しょう油差し`）、`gold_kanta_fish` / `starlight_whale` の END 補助バフ、`magma_maguro` の NETHER_LAVA バフ、`DishCatalog` の全 `preferredFishIds` が `FishBonusLogic.findSpecies` に存在すること。

### 2-3. `fugu-fishing`
- `build.gradle.kts`: `testImplementation(project(":fugu-fishing-core"))` を追加（本体コードは変更しない）。
- テスト追加: `FishCoreCatalogSyncTest`（または `FishCatalogTest` 内）で `FishCatalog.all()` と `FishCoreCatalog.all()` の ID 集合完全一致・`jaName`・`rarity.name()`・生息地分類タグの完全一致を検証（56 種）。

### 2-4. 文書
- `README.md`: `fugu-fishing` 行の「35 種魚図鑑」→「56 種魚図鑑」。
- 作業ブランチでは計画書（本書）と `docs/audits/` のみ更新。
- merge 統合時に main 側で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` に B-250（56 種化）と B-252 完了を記録する。

---

## 3. 互換性・保護ルール
- 既存の `fugu_fishing:*` PDC キー、`fish_id` 全 56 種、DB テーブル、料理レシピ 40 種・バフ量・報酬数値は変更しない。
- 料理の新魚表示名・生息地バフは「壊れていた旧 35 種互換挙動の修復」であり、既存料理の品質上限・サーバント数などの数値は不変。
- `fugu-core-*` / `fugu-contracts` / `distribution` / 本番 `26.2 - コピー` / `pins.json` は未接触。
- 並列レーン: `fugu-fishing` / `fugu-cooking` / `fugu-fishing-core` を担当モジュールとして `lane-register` 済み。

---

## 4. 検証計画
1. 単体テスト（`--rerun-tasks` 推奨）:
   - `:fugu-fishing-core:test`
   - `:fugu-fishing:test`
   - `:fugu-cooking:test`
2. ビルド確認:
   - `:fugu-fishing:jar :fugu-cooking:jar` 成功
   - `FuguCooking.jar` に `dev/fugu/fishing/core/*.class` が同梱され、`FuguFishing.jar` の公開挙動が不変であること
3. ライブテスト（予約キュー経由・slot-2/3 優先）:
   - `live-test.ps1 -Scenario b185-cooking` **2 回連続 PASS**
   - 釣り回帰として `live-test.ps1 -Scenario b184-fishing` **2 回連続 PASS**
   - 証跡は `distribution/artifacts` の JSON パスを監査ログへ記録
4. 独立パトロール（新規・Read-Only、異種混成 4 並列）:
   - `meta/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1
   - 観点: (A) 共有契約・fishing 同期テスト、(B) cooking ロジック・DishCatalog・テスト、(C) ビルド設定・jar 同梱・回帰影響、(D) 計画書/文書/証跡と AC 充足
   - 全員 `P0=0 / P1=0` PASS
5. 監査ログ: `docs/audits/2026-12-16-B-252-verification.md`（結果・コマンド・テスト件数・証跡パス）

---

## 5. 完了条件（Acceptance Criteria）
- [x] `fugu-fishing-core` が新設され、56 種の共有カタログを持つ
- [x] `fugu-fishing` の同期テストが 56 種完全一致を保証する
- [x] `fugu-cooking` が共有カタログから 56 種を構築し、新魚の表示名・END/NETHER バフが正しく動く
- [x] `DishCatalog` の `preferredFishIds` 全 ID が実在魚を指す（`katsuo`→`suzuki`）
- [x] 3 モジュールの単体テスト全 PASS、JAR ビルド成功・`dev/fugu/fishing/core` 同梱確認（4 / 58 / 227 tests PASS、FuguCooking.jar に core 4 クラス同梱）
- [x] `b185-cooking` 2 回連続 PASS、`b184-fishing` 2 回連続 PASS（slot-1・`fuguVia=0`）
- [x] 独立パトロール 4 体 全員 `P0=0 / P1=0`（異種混成 `ember`×3＋`subq-savant`×1）
- [x] `README.md` を 56 種表記へ更新
- [x] 作業ブランチで本計画書を `CLOSED` 化（`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は merge 統合時に main 側で反映）

### 完了証跡
- 実装コミット: `707e3d44`（ブランチ `feat/b252-fish-catalog-sync`）
- 検証レポート: [2026-12-17-B-252-verification.md](../audits/2026-12-17-B-252-verification.md)
- パトロール: [1](2026-12-17-B-252-patrol-1-core-fishing.md) / [2](2026-12-17-B-252-patrol-2-cooking.md) / [3](2026-12-17-B-252-patrol-3-cross.md) / [4](2026-12-17-B-252-patrol-4-subq.md)
- ライブテスト:
  - `b184-fishing`: `20261217-233125-slot-1-p12128-b184-fishing.json` / `20261217-233518-slot-1-p21924-b184-fishing.json`
  - `b185-cooking`: `20261217-233838-slot-1-p18648-b185-cooking.json` / `20261217-234204-slot-1-p3052-b185-cooking.json`
- パトロール指摘の扱い: P0/P1 = 0。P2 1 件（`FuguCooking.jar` 同梱クラスの自動検証タスク）・P3 11 件（テスト追加余地、README モジュール表の既存ドリフト等）は次回改善候補として監査ログに記録し、本バッチのスコープ外とした。

---

## 7. フォローアップ判断（2026-12-17 ユーザー確認）
- **残り 26 種のカスタムテクスチャ追加**: 友達の回答待ちのため **保留**。
- **図鑑コンプのバランス調整（レア度重み等）**: **現状維持（案①）** をユーザー承認。数値変更なし。

---

## 6. 実装係への依頼メモ
- 変更対象は §2 のファイルのみ。他モジュール・`fugu-core-*`・`distribution` は触らない。
- 実装後は自己検証として単体テスト実行・結果記録まで行うこと（独立パトロールは指揮官が別途手配）。
- 日本語コメント・既存スタイル維持。ファイルは UTF-8。

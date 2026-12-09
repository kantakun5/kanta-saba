# B-212 独立コードパトロール監査レポート（B-199 専用 3D「禁断の錬金炉」＆全 23 種霊薬の KantaLab 反映）

- **監査日**: 2026-12-09
- **監査担当**: 独立コードパトロール担当（Gemini 4 Neon）
- **対象バッチ**: B-212（B-199 の KantaLab 公開カタログ・AI 検索・Web UI・テスト反映）
- **対象リポジトリ**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（参照元: `C:\Users\12100f\Desktop\じさく\fugu-potions`, `fugu-villager-bridge`, `docs/audits/2026-12-07-B-199-evidence-shots/real-client/`）
- **最終判定**: **`VERDICT: PASS`**（P0: 0 件 / P1: 0 件 / P2: 1 件）

---

## 1. 項目別検証結果

### 1.1 `collector.py` / `schemas.py` / `sanitizer.py` / `watcher.py` / `routers/public.py`

| チェック項目 | 結果 | 裏取り根拠 |
|---|---|---|
| `curated_cap = max(6, len(curated_specs))` の整合性 | **PASS** | `schemas.py` L52 `CatalogFeature.screenshots` に `max_length` 制約なし。`_collect_feature_screenshots`（`collector.py` L1845-1885）で他バッチ（6 枚以下）は `curated_cap=6` を維持し、フォールバック経路（L1903, L1907）も `[:6]` のまま不変。実リポジトリ実測でも B-199 以外の最大枚数は `6` 枚、B-199 のみ `7` 枚。`watcher.py` L168・`routers/public.py` L76-101（`MAX_MEDIA_BYTES=12,582,912`）・`_hash_repo_sources`（`collector.py` L3196 `docs/audits/*-shots/*/*.png`）とも完全整合。 |
| 公開文面・キャプション・コマンド・レートの非公開語／禁止語検査 | **PASS** | `sanitizer.py` の `find_violations(snap)` は **0 件**。B-199 の feature / `/alchemy` / レート 2 件に対する追加スキャンでも `Companion` / `Paper` / `B-xxx` / `fugu-*` / `ItemDisplay` / `TextDisplay` / `Mixin` / `ふぐコイン` / `givecauldron` / `/fugupotion` / `PDC` / `SQLite` / `admin` の混入は **0 件**。`plugin.yml` で OP 権限の `/fugupotion` は `_is_op_only_command` で除外され、`/alchemy` の `usage` は `_COMMAND_JA_GLOSSARY`（L846）により `givecauldron` を除いた `/alchemy [dex|vanilla|active|cauldron|clear|toggle|help]` のみ公開。 |
| 実装数値・仕様との 100% 照合 | **PASS**（P2 表記メモ 1 件） | 下表「1.2 数値・仕様クロスチェック表」のとおり、`fugu-potions` および `fugu-villager-bridge` の実コードと全数値が一致。 |
| 実機スクショ 7 枚の実在・配信妥当性 | **PASS** | `docs/audits/2026-12-07-B-199-evidence-shots/real-client/` 配下に全 7 枚実在（190 KB〜585 KB）、すべて PNG マジックヘッダ正常・`is_allowed_screenshot_path=True`・`<= MAX_MEDIA_BYTES`。 |
| 他セッション（B-202, B-203, B-195）の非破壊確認 | **PASS** | `_CURATED_BATCH_FEATURES` / `DATES` / `COMMANDS` / `SHOT_SPECS` および実収集結果で 3 バッチとも完全残存を確認：`feat-enchant-forge-anvil-tug`（`2026-12-07`, 6 枚）、`feat-jukebox-search-and-subscriptions`（`2026-12-07`, 6 枚）、`feat-jukebox-hud-customizer-and-sub-import`（`2026-12-06`, 6 枚）。 |

### 1.2 数値・仕様クロスチェック表（`collector.py` vs 実装ソース）

| 記載項目 | KantaLab 公開記載 | 実装ソース裏取り | 判定 |
|---|---|---|---|
| 錬金炉ショップ価格・販売員・売却可否 | 薬屋リラ 5,000 コイン・買い切り・売却不可 | `config.yml` L173 (`furnace-shop-price: 5000`), `PotionCatalog.java` L11 (`5000L`), `traders.yml` L362-363 (`name: "リラ"`, `genre: "薬屋"`), `ShopCompanionBridge.java` L850 (`2×2専用3Dアトリエ錬金炉・買うだけ`) | 一致 |
| 設置上限 | 1 人最大 8 基 | `config.yml` L175 (`max-furnaces-per-player: 8`), `AlchemyCauldronManager.java` L73 (`DEFAULT_MAX_FURNACES_PER_PLAYER = 8`) | 一致 |
| クラフト材料 | アメジストの欠片×4＋ネザーウォート×2＋ブレイズパウダー×2＋大釜×1 | `FuguPotionsPlugin.java` L151-155 (`"ANA","BCB","ANA"` / `AMETHYST_SHARD`×4, `NETHER_WART`×2, `BLAZE_POWDER`×2, `CAULDRON`×1) | 一致 |
| 独自霊薬数＆店売り価格帯 | 独自 23 種（新 10 種＋極端 13 種）・店売り 50〜600C | `PotionKind.java` L5-28（23 種）, `AlchemyRecipeCatalog.java` L721-746（23 件）, `config.yml` L6-121（全 23 種 `enabled: true`, 最小 50C `poop_smell`/`poop_slip`〜最大 600C `amplify`/`mystery_brew`） | 一致 |
| バニラ醸造数 | バニラ全 19 種（合計 42 種） | `AlchemyRecipeCatalog.java` L756-777（`buildVanillaRecipes()` 正確に 19 件）, `AlchemyCommand.java` L231（`全19種`） | 一致 |
| 投入素材上限・同時生成上限 | 素材最大 6 個・最大 3 本同時生成 | `AlchemyRecipeCatalog.java` L21 (`MAX_CAULDRON_INGREDIENTS = 6`), `AlchemyPotState.java` L14-15 (`MAX_BASE_BOTTLES = 3`) | 一致 |
| 濃縮ボーナス＆確率 | 効果時間 +30%・Lv1〜10 基礎 5〜25%＋完璧な攪拌 +15%＝最大 40% | `PotionLogic.java` L120-122 (`baseSeconds * 1.3d`), `AlchemyRank.java` L7-25 & L60-64 (`MAX_LEVEL=10`, Lv1 `5%`〜Lv10 `25%`, `PERFECT_STIR_BONUS_PCT=15`, `MAX_CONCENTRATE_PCT=40`) | 一致 |
| 図鑑コンプ報酬＆称号 | 全 23 種コンプで 5,000 コイン＆称号「禁断の大錬金術師」 | `AlchemyRank.java` L10-11 (`MASTER_TITLE_JA = "禁断の大錬金術師"`, `COMPLETION_REWARD_COINS = 5_000L`) | 一致 |
| 炉状況スキャン半径＆攪拌ツール | 周囲 7m 以内・棒／ブレイズロッド／素手 | `AlchemyCauldronManager.java` L80 (`UI_NEARBY_RADIUS = 7.0d`), L465-467 (`STICK`/`BLAZE_ROD`/空手), `AlchemyCommand.java` L259 | 一致 |
| Shift+左クリック回収手順 | 「1回目で投入素材を全額返却→2回目で炉本体をゼロロスト回収」 | `AlchemyCauldronManager.java` L558-604 / `AlchemyCauldronListener.java` L95（素材あり時は 1 回目で返却、空炉時は安全確認のため 5 秒以内 2 連続クリックで撤去） | P2 メモ参照 |

### 1.3 `services/ai_search.py`（L218-248, L271-272）

- **構文・正規化**: 錬金同義語グループ 28 語およびひらがな正規化 2 件（`"れんきん"`, `"れいやく"`）ともに構文正常・空キーなし。
- **重複語の影響評価**: 全 `_SYNONYM_GROUPS` 横断チェックで `"リラ"` が経済グループ（L156）と錬金グループ（L246）の 2 箇所に存在。`_expand_terms_detailed`（L481-486）は `norm` と `primary_set` のみを判定し推移展開を行わないため、以下を実測確認した：
  - `"ショップ"` / `"お金"` → 展開 34 語（経済系のみ、錬金グループへの誤波及なし）
  - `"禁断の錬金炉"` / `"/alchemy"` / `"/renkin"` / `"れんきん"` → 展開 28〜30 語（錬金トップヒット、経済グループへの誤波及なし）
  - `"リラ"` → 展開 61 語（薬屋リラ自身が 9 商人かつ錬金炉・23 種霊薬の販売担当であるため、双方ヒットは妥当）
  - `"今日の天気"` → 0 件（無関係クエリ誤爆なし）
- **コマンド検証整合**: `_collect_allowed_command_tokens`（L900-930）が `cmd.desc` や `feat.detail` 内の `/renkin` を自動収集するため、LLM 応答で `/renkin` に言及しても誤弾きされない。

### 1.4 `web/lab.js`（L46-60・ギャラリー／ドロワー／ライトボックス）＆ `lab.css`

- `SHOWCASE_MEDIA_FEATURE_IDS`（L46-56）に `"feat-alchemy-3d-furnace-and-potions"` を追加済み。`collectOtherMediaAnimations`（L2588-2613）は `seenUrls` で重複排除するため 7 枚すべて 1 回ずつ表示される。
- `normalizeScreenshots`（L344-359）に枚数ハード上限はなく、7 枚全件を通過。
- `buildFeatureThumb`（L361-380）は `"全7枚"` バッジ、ドロワー `buildFeatureGallerySection`（L3588-3678）は `"実機スクリーンショット（7枚）"` を表示。
- `lab.css` L1297-1306 にて `.drawer-gallery-thumbs` は `display: flex; flex-wrap: wrap; gap: 8px;`（各サムネ幅 `84px`・`aspect-ratio: 16/9`）のため、7 枚でも折り返して崩れず表示される。
- `renderLightbox` / `stepLightbox`（L3484-3556）は `shots.length` 基準のモジュロ送りで 7 枚（`画像 1 / 7`〜`7 / 7`）を正常動作。
- 禁止パターン検査（`lab.js` 全域 grep）: `innerHTML` / `!important` / `-gradient(` のヒット **0 件**。

### 1.5 `tests/test_collector.py` & `tests/test_ai_search.py`

- `test_collector_curated_batches_do_not_pull_legacy_friends_reports_past_32`（L2248-2280）: `_CURATED_BATCH_FEATURES` 件数 `50` とレガシーレポート非混入を厳密検証。
- `test_collector_b199_alchemy_furnace_curated_and_shots`（L3355-3462）: 1 枚目の SHA-256 `hero_id` 一致、7 枚すべての HTTP 200・`image/png`・`nosniff`・バイト完全一致、`/alchemy` 存在＆`givecauldron` 不在、`/fugupotion` 除外、レート 2 件、サニタイザ 0 違反＋禁止語 14 種不在を検証しており偽 PASS なし。
- `test_ai_search_alchemy_furnace_synonyms_match_and_stay_public_safe`（L849-912）: 4 クエリ（`"禁断の錬金炉"`, `"/alchemy"`, `"/renkin 濃縮ポーション"`, `"れんきん 霊薬"`）で feature / `/alchemy` / rate すべてヒットかつサニタイザ 0 違反を検証しており偽 PASS なし。

---

## 2. 独立実測ログ要約

### 2.1 `pytest -q` 独立再実行
- 実行コマンド: `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q`（作業ディレクトリ: `services\mc-live-hub`）
- 結果: **`192 passed in 19.22s`**（FAIL 0 / ERROR 0 / SKIP 0）

### 2.2 実リポジトリ対象 `CatalogCollector` 読み取り専用実測
- 対象: `CatalogCollector(mc_repo_path=Path(r'C:\Users\12100f\Desktop\じさく'))` に対し `collect()` および `collect_with_media()` を実行
- 集計: `features=48`, `commands=57`, `rates=66`, `media=191`, `fingerprint一致=True`
- `feat-alchemy-3d-furnace-and-potions`: 先頭（index 0）, `implemented_date='2026-12-07'`, `screenshots=7`（7 枚すべて実ファイル存在・`kind='image'`）, `related_commands=['/alchemy', '/shop', '/menu', '/fugu']`
- コマンド: `/alchemy` 存在（`usage='/alchemy [dex|vanilla|active|cauldron|clear|toggle|help]'`）、`/fugupotion` 不在（`None`）
- レート: 2 件（`rate-alchemy-furnace-craft`, `rate-alchemy-potions-concentrate`）
- サニタイザ: `find_violations(snap) == []`、追加禁止語スキャンヒット `{}`

### 2.3 実機スクショ 7 枚ファイル実測
- `05-world-furnace.png`: 582,488 bytes / PNG 正常 / allowed=True
- `05b-world-furnace-stir.png`: 585,620 bytes / PNG 正常 / allowed=True
- `01-dex.png`: 200,625 bytes / PNG 正常 / allowed=True
- `02-vanilla.png`: 211,319 bytes / PNG 正常 / allowed=True
- `04-cauldron.png`: 200,097 bytes / PNG 正常 / allowed=True
- `03-active.png`: 190,851 bytes / PNG 正常 / allowed=True
- `06-world-effects.png`: 432,843 bytes / PNG 正常 / allowed=True

---

## 3. 指摘一覧（P0 / P1 / P2）

- **P0（ブロッカー）**: なし（0 件）
- **P1（要修正）**: なし（0 件）
- **P2（軽微・任意改善メモ）**: 1 件
  1. **Shift+左クリック回収の表現細部（`collector.py` L54, L3101）**: 公開文では「Shift+左クリック1回目で投入素材を全額返却→2回目で炉本体をゼロロスト回収」とあるが、実コード（`AlchemyCauldronManager.java` L570-604 / `AlchemyCauldronListener.java` L95）では素材が入っている場合は 1 回目で返却され、空炉になった後は誤撤去防止のため「5 秒以内に Shift+左クリック 2 回」で撤去となる。ゲーム内アクションバーで案内が出るため実害はなく公開ブロッカーではないが、将来の文言微調整時に「素材あり時は返却・空炉時に Shift+左クリック 2 回でゼロロスト回収」へ揃えると実装と完全一致する。

---

## 4. 最終判定

**`VERDICT: PASS`**

P0/P1 指摘ゼロ、全数値・全 7 枚実機スクショ・サニタイザ 0 違反・他バッチ非破壊・`pytest -q` 192 件全通過・実リポジトリ `CatalogCollector.collect()` 実測 PASS を確認済み。

# 設計メモ: B-212 専用 3D「禁断の錬金炉」（B-199）KantaLab 反映

- **作成日**: 2026-12-09
- **計画書**: [B-212-KANTALAB-B199-ALCHEMY-FURNACE-SHOWCASE.md](../batches/B-212-KANTALAB-B199-ALCHEMY-FURNACE-SHOWCASE.md)
- **対象サービス**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / `https://knt5.com/progress/`、ポート `127.0.0.1:8002`）
- **参照元（読み取り専用）**:
  - `docs/batches/B-199-DEDICATED-3D-ALCHEMY-FURNACE.md`
  - `docs/batches/B-187-ALCHEMY-CAULDRON-AND-ROMANCE-POTIONS.md`
  - `docs/audits/2026-12-07-B-199-evidence-shots/real-client/*.png`（全 7 枚、Gate #2 Round 5 PASS 済み）
  - `fugu-potions/src/main/resources/plugin.yml` / `config.yml`
  - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyRank.java`

---

## 1. 実コード裏取り済みの公開仕様数値

- **設置＆入手**:
  - 2×2 ブロック専有の専用 3D アトリエ錬金炉（1 人最大 **8 基**、`config.yml` `alchemy.max-furnaces-per-player: 8`）
  - クラフトレシピ（`FuguPotionsPlugin.java:150-156`）: アメジストの欠片×4＋ネザーウォート×2＋ブレイズパウダー×2＋大釜×1
  - 薬屋リラ販売価格（`config.yml` `alchemy.furnace-shop-price: 5000`）: **5,000 コイン**（買い切り・全商人売却不可）
  - 保護＆回収: 床ブロック破壊保護・エンティティ衝突保護・`Shift+左クリック` 1 回目で投入素材全額返却→2 回目でゼロロスト回収
- **調合＆霊薬**:
  - 独自霊薬全 **23 種**（極端 13 種＋ロマン新 10 種：回収マグネット・鉱脈ソナー・月面跳躍・疾風ダッシュ・幻影デコイ・虹色オーラ・巨人の手・氷上疾走・知恵・禁断の闇鍋、薬屋リラ店売り **50〜600 コイン**）＋バニラ全 **19 種**＆強化
  - 素材最大 **6 個**投入（`AlchemyRecipeCatalog.MAX_CAULDRON_INGREDIENTS = 6`）・最大 **3 本**同時生成
  - 濃縮ボーナス（`AlchemyRank.java` / `PotionLogic.java`）: 効果時間 **+30%**、基礎確率 Lv1 **5%**〜Lv10 **25%**＋タイミング攪拌パーフェクトボーナス **+15%**＝最大 **40%**
  - コンプリート報酬（`AlchemyRank.java`）: 全 23 種発見で 1 回限り **5,000 コイン**＋称号 **「禁断の大錬金術師」**
- **コマンド公開境界**:
  - 公開: `/alchemy`（エイリアス `/renkin`）— ただし `plugin.yml` の OP サブコマンド `givecauldron` は `_COMMAND_JA_GLOSSARY` の安全な `usage` で確実に除外
  - 完全除外維持: `/fugupotion`（`_EXCLUDED_COMMANDS` 既存登録済み）

---

## 2. 変更対象ファイルと局所編集詳細

| ファイル | 変更内容 |
|---|---|
| `Platform/services/mc-live-hub/src/mc_live_hub/catalog/collector.py` | ① `_CURATED_BATCH_FEATURES` 先頭に `"B-199"` (`feat-alchemy-3d-furnace-and-potions`, `play="life"`) 追加<br>② `_COMMAND_JA_GLOSSARY` へ `"/alchemy"` 追加（`givecauldron` 除外のプレイヤー安全 `usage`）<br>③ `_CURATED_BATCH_DATES["B-199"] = "2026-12-07"`<br>④ `_CURATED_BATCH_COMMANDS["B-199"] = ("/alchemy", "/shop", "/menu", "/fugu")`<br>⑤ `_CURATED_BATCH_SHOT_SPECS["B-199"]` へ実機 OpenGL 全 7 枚を追加（`05-world-furnace.png` 先頭、`05b-world-furnace-stir.png` 2 枚目、続いて `01-dex`, `02-vanilla`, `04-cauldron`, `03-active`, `06-world-effects`）<br>⑥ `_collect_rates` へ `has_alchemy_furnace = _has_batch("B-199*.md") or _has_batch("B-187*.md")`（空ガード含む）と 2 カード（`rate-alchemy-furnace-craft`, `rate-alchemy-potions-concentrate`）追加 |
| `Platform/services/mc-live-hub/src/mc_live_hub/services/ai_search.py` | `_SYNONYM_GROUPS` へ錬金・禁断の錬金炉・`/alchemy`・`/renkin`・ポーション・霊薬・醸造・おたま・攪拌・濃縮・新 10 種霊薬名・薬屋リラの同義語グループ追加、`_HIRAGANA_TO_CANONICAL` へ `れんきん` / `れいやく` 追加 |
| `Platform/services/mc-live-hub/src/mc_live_hub/web/lab.js` | `SHOWCASE_MEDIA_FEATURE_IDS` へ `"feat-alchemy-3d-furnace-and-potions"` 追加 |
| `Platform/services/mc-live-hub/tests/test_collector.py` | `test_collector_b199_alchemy_furnace_curated_and_shots` 追加（ID・日付・カテゴリ・7 枚 HTTP 200+`image/png`+`nosniff`・看板先頭・`/alchemy` 安全 usage ＆ `givecauldron` / `/fugupotion` 除外・2 レート・サニタイザ 0 件＆禁止語不在） |
| `Platform/services/mc-live-hub/tests/test_ai_search.py` | `test_ai_search_alchemy_furnace_synonyms_match_and_stay_public_safe` 追加（`禁断の錬金炉` / `/alchemy` / `/renkin 濃縮ポーション` / `れんきん 霊薬` のヒット＆公開安全確認） |

---

## 3. 共存・安全制約

- `Platform/services/mc-live-hub` 内の既存変更（B-202 エンチャント鍛造、B-203 / B-195 Jukebox 等の他レーン作業）は 1 行も破壊・上書きしない。必ず編集直前に最新行を読み直して局所 `edit` する。
- `sanitizer.py` の Fail-Closed 禁止語（`B-xxx`, `fugu-*`, `ItemDisplay`, `TextDisplay`, `Mixin`, `Companion`, `fugubot`, `admin`, `givecauldron`, `fugupotion`, ポート番号, URL, パス, モデル名 等）を一切含めない。
- `lab.js` に `innerHTML`・`!important`・`-gradient(` を追加しない。

---

## 4. 検証ゲート（全通過必須）

1. **実装（Gemini 4 Hydrogen サブエージェント）**: 上記 5 ファイルへ局所追加し、`node --check lab.js` と `pytest` 全件 PASS を確認。
2. **独立 Read-Only コードパトロール（Gemini 4 Neon サブエージェント）**: 変更差分・公開安全・既存他レーン非破壊を独立監査し `P0=0 / P1=0` 確認。
3. **`mc-live-hub` 単独安全再起動＆HTTP 疎通**: `stop-platform.ps1 -Service mc-live-hub` → `start-platform.ps1` で `:8002` のみ再起動し、ローカル `http://127.0.0.1:8002`・公開 `https://knt5.com/progress/`・`/api/lab/catalog`・B-199 メディア全 7 枚の HTTP 200 を確認。
4. **実 Chromium Playwright E2E＋スクショ撮影**: デスクトップ (`1440×900`)＆モバイル (`390×844`) で注目カード・詳細ドロワー＆全 7 枚メディア＆ライトボックス・`/alchemy` コマンド・確率 2 カード・アニメーション一覧 3D 帯・エラー 0・横溢れ 0 を実測し、`docs/audits/2026-12-09-B-212-kantalab-shots/` へ保存。
5. **独立マルチモーダル Visual QA（Gemini 4 Neon サブエージェント）**: 全撮影カットを直接目視監査し `P0=0 / P1=0` 達成後、`docs/audits/2026-12-09-B-212-kantalab-verification.md` を作成し計画書を `CLOSED` 化する。

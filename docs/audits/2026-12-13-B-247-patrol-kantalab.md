# B-247 独立 Read-Only コードパトロール監査レポート（KantaLab ショーケース反映）

- **監査日**: 2026-12-13
- **対象バッチ**: B-247（グルメ料理 KantaLab ショーケース反映）
- **監査方式**: 独立 Read-Only コードパトロール（本番コード・テストコード無編集）
- **総合判定**: **PASS**
- **検出件数**: **P0: 0 件 / P1: 0 件 / P2: 2 件**

---

## 1. 監査対象ファイル（5 ファイル限定）

1. `C:\Users\12100f\Desktop\Platform\services\mc-live-hub\src\mc_live_hub\catalog\collector.py`（`B-246` / `feat-gourmet-cooking-and-ai-3d` / `/cook` / 10 メディア / レート 2 件周辺）
2. `C:\Users\12100f\Desktop\Platform\services\mc-live-hub\src\mc_live_hub\services\ai_search.py`（グルメ料理同義語グループ＆ひらがな変換周辺）
3. `C:\Users\12100f\Desktop\Platform\services\mc-live-hub\src\mc_live_hub\web\lab.js`（`SHOWCASE_MEDIA_FEATURE_IDS` 周辺）
4. `C:\Users\12100f\Desktop\Platform\services\mc-live-hub\tests\test_collector.py`（B-246/B-247 更新・追加テスト）
5. `C:\Users\12100f\Desktop\Platform\services\mc-live-hub\tests\test_ai_search.py`（グルメ料理同義語＆公開安全回帰テスト）

---

## 2. 照合チェック結果

### 2.1 実コード数値・仕様との照合（`fugu-cooking/src/main/resources/config.yml` ＋ Java 実装）

| 項目 | 実コード正本（`config.yml` / Java） | KantaLab 記載（`collector.py`） | 判定 |
|---|---|---|---|
| 定番料理 | 40 種（`CookingCommand.java:296`） | 定番 40 種 | OK |
| 6 大調理器具＆設置価格 | 大釜＋鉄フライパン 500C / 檜まな板 500C / 石窯オーブン 800C / 喫茶スイーツ台 400C / 囲炉裏燻製器 600C | ポイポイ大釜＋設置型 5 種（400〜800C） | OK |
| 調理器具設置上限 | `max-skillets-per-player: 4` / `max-stations-per-type-per-player: 4` | 各種 4 基まで設置可能 | OK |
| 調味料 3 種定価 | 秘伝のダシ 100C / 特製スパイス 200C / 金箔 500C | 秘伝のダシ 100C・特製スパイス 200C・金箔 500C（100〜500C） | OK |
| シェア食卓（大皿） | `feast-base-servings: 6`, `feast-max-servings: 8`, `feast-gathering-bonus-seconds: 120`, `max-feasts-per-player: 4` | 大皿 6〜8 人前 / 団らんボーナス +2 分 / 最大 4 皿設置 | OK |
| AI 文字創作 | `daily-limit: 30` / `overflow-cost-coins: 100` / `cooldown-seconds: 10` | 1 日 30 回無料 / 超過 100C / CD 10 秒 | OK |
| AI 3D 見た目 | `visual.daily-limit: 10` / `visual.cooldown-seconds: 30` / 初回無料リロール（`CookingVisualService.java:211`）/ 失敗時 0 消費 | 1 日 10 回 / CD 30 秒 / 初回無料リロール / 失敗 0 消費 | OK |
| 8 種の器 | `VesselPreset.java` 全 8 種 | 8 種の器切替（表記揺れのみ P2 参照） | OK（P2） |
| 10 メディアパス規約 | B-247 計画書 L16-25（`01-*.png`〜`10-*.png`、4 番目のみ `04-ui-studio-rotate.webp`） | `_CURATED_BATCH_SHOT_SPECS["B-246"]` 全 10 件のファイル名・順序・拡張子が完全一致 | OK |

### 2.2 公開安全ゲート（`sanitizer.py`）適合性

- `collector.py` の出力側テキスト（`title` / `summary` / `detail` / `specs` / `caption` 10 件 / `rates` 2 件 / `/cook` コマンド定義）および `ai_search.py` の同義語・ひらがな変換表に、`sanitizer.py` の `FORBIDDEN_PATTERNS` 違反・禁止語（`B-xxx`, `fugu-*`, `fugu_*`, `Companion`, `Mixin`, `ItemDisplay`, `TextDisplay`, `PDC`, `SQLite`, `ffmpeg`, `fugubot`, `admin`, `give`, `visual-seed-png`, `visual-test`, `ai-test`, モデル名, ポート番号, ファイルパス, 旧バニラ参加表現等）は **0 件**。
- `/cook` の `usage` に管理系サブコマンド（`admin` 等）の混入なし。
- `_collect_rates` の早期リターン条件（L2644）に `and not has_gourmet_cooking` が正しく組み込まれており、単独リポジトリ構成でもレート 2 件が欠落しない。

### 2.3 `lab.js` 安全＆他機能非破壊

- `SHOWCASE_MEDIA_FEATURE_IDS` 先頭（L48）へ `"feat-gourmet-cooking-and-ai-3d"` のみ追加。既存の B-241（`"feat-combat-job-identity-and-feel"`）ほか全 10 件の定義は無改変。
- `innerHTML` / `!important` / `-gradient(` の新規追加ゼロ（ファイル全体でも 0 件）。

### 2.4 テスト実実行結果

1. `node --check "C:\Users\12100f\Desktop\Platform\services\mc-live-hub\src\mc_live_hub\web\lab.js"`
   - 結果: **PASS**（exit code 0）
2. `& "C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe" -m pytest -q "C:\Users\12100f\Desktop\Platform\services\mc-live-hub\tests"`
   - 結果: **PASS**（`224 passed in 28.48s`）

---

## 3. 検出事項（P2 のみ・非ブロッカー）

- **[P2-1] `/cook` の `usage` サブコマンド表記と `CookingCommand.java` 実実装の軽微な差異**
  - 箇所: `collector.py:1002`（`"/cook [dex|ai|consult|studio|shop|rank|feast|stations|toggle|art|classic|help]"`）
  - 状況: B-247 計画書の指定どおりかつ管理系 `admin` は完全除外されているが、`fugu-cooking/.../CookingCommand.java:182-199` の実コードでは `consult` 単独ではなく `chef [consult]`、また `stations` サブコマンドは未実装（`/cook consult` や `/cook stations` を入力すると「不明なサブコマンドです」となる）。
  - 推奨: 余裕があれば後続で `/cook [dex|ai|chef [consult]|studio|shop|rank|feast|toggle|art|classic|help]` へ寄せると実コマンドと完全一致する。
- **[P2-2] 8 種の器の表示名と `VesselPreset.java` 実表示名の軽微な表記揺れ**
  - 箇所: `collector.py:54`, `collector.py:1201`（`白皿・木下駄・ラーメン丼・鉄板・土鍋・大釜・パフェグラス・器なし`）
  - 状況: `VesselPreset.java:8-29` の実コード表示名は `木製ボード・八角平皿・どんぶり・スキレット・土鍋・大釜・パフェグラス・器なし`（種類数 8 種は一致）。
  - 推奨: プレイヤー向け説明として意味は通じるが、ゲーム内 UI ラベルと完全一致させたい場合は `VesselPreset.java` 側の名称へ揃えるとさらに丁寧。

# カンタラボ掲載・疎通＆実ブラウザ検証レポート（B-215）

- **検証日時**: 2026-12-10
- **対象サービス**: `[home]\Desktop\Platform\services\mc-live-hub`（公開先: `https://knt5.com/progress/`）
- **対象機能 ID**: `feat-tab-overhaul-and-pay`（`play="social"`, `stage="テスト公開中"`, `stage_class="is-blue"`, `implemented_date="2026-12-10"`）

## 1. 変更サマリ

1. **設計メモ**: `fugu-wt/wt-b215-tab-overhaul-pay/docs/audits/2026-12-10-B-215-kantalab-design.md` を作成。
2. **証拠画像コピー（4 枚）**: `fugu-wt/wt-b215-tab-overhaul-pay/docs/audits/2026-12-09-B-215-shots-v3/` → `jisaku/docs/audits/2026-12-10-B-215-evidence-shots/`
   - `01-normal-tab-columns.png` (502,178 bytes)
   - `02-tab-overlay-open.png` (201,183 bytes)
   - `03-tab-overlay-detail.png` (195,955 bytes)
   - `04-tab-overlay-pay-input.png` (192,958 bytes)
3. **`mc-live-hub` 局所編集**:
   - `src/mc_live_hub/catalog/collector.py`: `_CURATED_BATCH_FEATURES` 先頭・`_CURATED_BATCH_DATES`・`_CURATED_BATCH_COMMANDS`・`_CURATED_BATCH_SHOT_SPECS` に登録。未マージのバッチでも自バッチ固有の証拠画像が `jisaku` に存在する場合は安全に掲載できるよう `existing_prefixes` の検出条件を局所拡張。
   - `src/mc_live_hub/services/ai_search.py`: `_SYNONYM_GROUPS`（TAB・プレイヤー一覧・左Alt・オフライン検索・直接送金・`/pay`・AFK・VC 等）および `_HIRAGANA_TO_CANONICAL`（`たぶ`, `そうきん`, `おふらいん`, `ぷれいやー`）を追加。
   - `tests/test_collector.py` / `tests/test_ai_search.py`: `feat-tab-overhaul-and-pay` の収集・サニタイザ通過・4 枚メディア配信・AI 検索ヒットのテストを追加し、既存テストの件数アサーション（55 → 56）を整合更新。

## 2. 単体テスト結果

- コマンド: `Platform\.venv\Scripts\python.exe -m pytest -q`（`mc-live-hub` 配下）
- 結果: **217 passed in 21.09s**（0 failed）
- Fail-Closed サニタイザ確認: `find_violations_in_text` 違反 0 件、禁止語混入なし。

## 3. 安全単独再起動結果

- `stop-platform.ps1 -Service mc-live-hub` → `mc-live-hub` のみ停止（`STOPPED`）
- `start-platform.ps1` → `mc-live-hub`（`:8002`, PID `31808`）が `HEALTHY` 復旧。他サービス（`workspace-api:8000` / `kanta-cloud:8001` / `feedback-docs:8003` / `site-hub:8780`）はすべて `SKIPPED (already running)` で無影響。

## 4. 疎通確認（HTTP 200）

| 対象 URL | ステータス | 備考 |
|---|---:|---|
| `http://127.0.0.1:8002/api/lab/catalog` | 200 | `features=56`, 先頭 `feat-tab-overhaul-and-pay` |
| `https://knt5.com/progress/` | 200 | `text/html; charset=utf-8` |
| `https://knt5.com/api/lab/catalog` | 200 | 先頭 `feat-tab-overhaul-and-pay` |
| `/api/lab/media/f7520f509ea8991b` (ローカル & 公開) | 200 | `image/png`, 502,178 bytes（通常TAB） |
| `/api/lab/media/deb4afa011112fde` (ローカル & 公開) | 200 | `image/png`, 201,183 bytes（左Alt統合ウィンドウ） |
| `/api/lab/media/e1f05bf537f1bc7b` (ローカル & 公開) | 200 | `image/png`, 195,955 bytes（右ペイン詳細カード） |
| `/api/lab/media/93586ef89877a946` (ローカル & 公開) | 200 | `image/png`, 192,958 bytes（`/pay` 送金入力） |

## 5. 実ブラウザ（Chromium Headless）スクリーンショット検証

対象 URL: `https://knt5.com/progress/`
保存先: `fugu-wt/wt-b215-tab-overhaul-pay/docs/audits/2026-12-10-B-215-kantalab-shots/`

| ファイル名 | ビューポート | 内容 | サイズ |
|---|---|---|---:|
| `01-desktop-top.png` | 1440×900 | トップ一覧（先頭に `feat-tab-overhaul-and-pay` カード表示） | 140,893 bytes |
| `02-desktop-drawer.png` | 1440×900 | カードクリック後の詳細ドロワー展開表示 | 390,758 bytes |
| `03-mobile-top.png` | 390×844 | モバイル一覧表示 | 176,127 bytes |
| `04-mobile-drawer.png` | 390×844 | モバイル詳細ドロワー展開表示 | 335,089 bytes |

## 独立パトロール監査結果 (2026-12-10)

- **総合判定**: **PASS**（P0: 0件 / P1: 0件 / P2: 0件 / P3: 0件）
- **監査方式**: Read-Only 独立検証（`mc-live-hub`・`jisaku` のコード/設定は一切未編集、UAC 未使用）

### 監査項目別結果
1. **Fail-Closed 公開安全性 — PASS**
   - `http://127.0.0.1:8002/api/lab/catalog` から `feat-tab-overhaul-and-pay` の公開 JSON（`title` / `summary` / `detail` / `specs` / `related_commands` / `screenshots`）を全項目取得・目視および正規表現スキャンで検証。
   - バッチ ID（`B-215` 等）、内部モジュール名、`Companion` / `Mixin`、OP/ボット名、内部パス、ポート番号、秘密語などの禁止語は **0 件**。
2. **疎通＆メディア実在 — PASS**
   - `http://127.0.0.1:8002/api/lab/catalog` は HTTP 200（`application/json`）、`features` 総数は **56 件**、先頭要素（`features[0].id`）が `feat-tab-overhaul-and-pay` であることを確認。
   - 紐づく 4 枚の画像 URL（`f7520f509ea8991b` / `deb4afa011112fde` / `e1f05bf537f1bc7b` / `93586ef89877a946`）はいずれも HTTP 200、`Content-Type: image/png`、実バイトサイズ一致（502,178 / 201,183 / 195,955 / 192,958 bytes）および PNG マジックヘッダ正常を確認。
   - プラットフォーム他サービス（`workspace-api:8000` / `kanta-cloud:8001` / `mc-live-hub:8002` / `feedback-docs:8003` / `site-hub:8780`）もすべて HTTP 200 で異常なし。
3. **保護境界 — PASS**
   - `jisaku` の `git status` / `git diff` を確認し、`docs/STATUS.md` および `docs/NEXT-CONTEXT.md` に未コミット変更・誤変更がないことを確認（最終更新コミットは `21b82efd` のまま）。`jisaku` 配下の差分は証拠画像ディレクトリ `docs/audits/2026-12-10-B-215-evidence-shots/`（untracked）のみ。

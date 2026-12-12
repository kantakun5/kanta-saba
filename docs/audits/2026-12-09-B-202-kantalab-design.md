# 設計メモ: B-202 エンチャント鍛造（Enchant Forge）KantaLab 反映

- **作成日**: 2026-12-09
- **対象サービス**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / `https://knt5.com/progress/`、ポート `127.0.0.1:8002`）
- **参照元（読み取り専用）**: `C:\Users\12100f\Desktop\じさく`（`docs/batches/B-202-ENCHANT-FORGE-ANVIL-TUG-OF-WAR.md`, `docs/audits/2026-12-06-B-202-evidence-shots/*.png`, `fugu-enchant-bridge/src/main/resources/plugin.yml`）

## 1. ゴール / 非ゴール

### ゴール
1. `mc-live-hub` の公開カタログへ、完了済み（ALL GATES PASS / `main` 統合済み）の **B-202 エンチャント鍛造** を最上位の注目機能として反映する：
   - 機能 ID: `feat-enchant-forge-anvil-tug`（カテゴリ: `gacha`＝ガチャ・装備、実装日: `2026-12-07`）
   - 証跡 PNG 全 6 枚（Visual QA R4 6/6 GO 済み、`docs/audits/2026-12-06-B-202-evidence-shots/`）を看板ショット `05-forge-3d-anvil-hammer.png` 先頭で掲載
   - プレイヤー向けコマンド `/forge`（`/kaji`・`/enchantforge`）を `_COMMAND_JA_GLOSSARY` へ登録し、`related_commands` へ紐付け（OP コマンド `/fuguenchant` は引き続き完全除外）
   - 確率・数値カード 2 件（`rate-enchant-forge-success`, `rate-enchant-forge-cost`）を追加
2. KantaLab AI 検索（`services/ai_search.py`）のエンチャント同義語グループへ鍛造・金床・`/forge`・`/kaji`・綱引き・ハンマー・鍛冶を追加し、自然言語検索で即ヒットするようにする。
3. `web/lab.js` の `SHOWCASE_MEDIA_FEATURE_IDS` へ `feat-enchant-forge-anvil-tug` を追加し、「アニメーション一覧」内の「その他のモーション・動画」帯からも 3D 鍛冶モーション実写を閲覧可能にする。
4. 単体テスト（pytest）・独立 Read-Only コードパトロール・`mc-live-hub` 単独の安全再起動・ローカル＆公開 URL HTTP 200 確認・実 Chromium Playwright E2E（デスクトップ＆モバイル、エラー 0・横溢れ 0）＋独立マルチモーダル Visual QA をすべて PASS させ、証跡と検証記録を保存する。

### 非ゴール / 安全境界
- Minecraft サーバープラグイン JAR・Fabric Companion MOD・リソースパックは変更しない。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・`.env`・`secrets/`・他 Platform サービス（`:8000`/`:8001`/`:8003`/`:8780`）へ一切接触しない。
- `_collect_commands` の `fallback_repo_path` 拡張は行わない（未キュレーションの `/alchemy` OP サブコマンドや `/combat studio` の露出を避けるため）。`/forge` は既存の `_COMMAND_JA_GLOSSARY`＋`index.html` ヒントおよび `fugu-enchant-bridge/plugin.yml` 両経路で安全に収集される。
- `Platform` 配下は非 Git 管理かつ他レーン（B-211）と共有される可能性があるため、全変更は最小・局所的な `edit` のみで行い、無関係な箇所は一切変更しない。
- 公開文面およびフロントエンドには `sanitizer.py` の禁止パターン（`B-xxx`, `fugu-*`, `ItemDisplay`, `TextDisplay`, `Mixin`, `Companion`, `fugubot`, `admin`, パス, ポート番号, モデル名 等）や `innerHTML`/`!important`/`-gradient(` を一切含めない。

## 2. 変更対象ファイルと設計詳細

| ファイル | 変更内容 |
|---|---|
| `Platform/services/mc-live-hub/src/mc_live_hub/catalog/collector.py` | `_CURATED_BATCH_FEATURES` 先頭に `"B-202"` (`feat-enchant-forge-anvil-tug`) 追加、`"/forge"` を `_COMMAND_JA_GLOSSARY` 追加、`_CURATED_BATCH_DATES["B-202"] = "2026-12-07"`、`_CURATED_BATCH_COMMANDS["B-202"] = ("/forge", "/craftlevel", "/shop", "/menu", "/fugu")`、`_CURATED_BATCH_SHOT_SPECS["B-202"]`（全 6 枚・`05-forge-3d-anvil-hammer.png` 先頭）、`_collect_rates` に `has_enchant_forge = _has_batch("B-202*.md")` と `rate-enchant-forge-success` / `rate-enchant-forge-cost` 追加 |
| `Platform/services/mc-live-hub/src/mc_live_hub/services/ai_search.py` | `_SYNONYM_GROUPS` のエンチャント同義語へ `鍛造`, `エンチャント鍛造`, `forge`, `/forge`, `/kaji`, `/enchantforge`, `金床`, `anvil`, `移植`, `合成`, `綱引き`, `ハンマー`, `鍛冶` を追加 |
| `Platform/services/mc-live-hub/src/mc_live_hub/web/lab.js` | `SHOWCASE_MEDIA_FEATURE_IDS` へ `"feat-enchant-forge-anvil-tug"` を追加 |
| `Platform/services/mc-live-hub/tests/test_collector.py` | `test_collector_b202_enchant_forge_curated_and_shots` を追加（機能・日付・6 枚メディア 200 + `nosniff`・`/forge` 収集＆`/fuguenchant` 除外・2 レート・サニタイザ 0 件＆禁止語不在検証） |
| `Platform/services/mc-live-hub/tests/test_ai_search.py` | B-202 鍛造キーワード（`エンチャント鍛造` / `金床` / `/forge`）検索ヒット＆公開安全テストを追加 |

## 3. 検証計画（全ゲート必須）

1. **実装（Gemini 4 Hydrogen サブエージェント）**: 上記 5 ファイルを局所編集し、`node --check lab.js` および `pytest` 全件 PASS を確認。
2. **独立 Read-Only コードパトロール（Gemini 4 Neon サブエージェント）**: 変更差分を独立監査し、`P0=0 / P1=0`（公開安全・XSS/CSS 準拠・既存テスト互換・無関係変更ゼロ）を確認。
3. **`mc-live-hub` 単独安全再起動＆ライブ疎通確認**: `Platform/infra/scripts/stop-platform.ps1 -Service mc-live-hub` → `start-platform.ps1` で `:8002` のみ安全再起動し、ローカル `http://127.0.0.1:8002` および公開 `https://knt5.com/progress/`・`/api/lab/catalog`・B-202 メディア 6 枚すべての HTTP 200 と内容反映を確認。
4. **実 Chromium Playwright E2E＋スクショ撮影**: デスクトップ（`1440×900`）およびモバイル（`390×844`）で注目カード表示、詳細ドロワー＆全 6 枚メディア＆ライトボックス、コマンド一覧 `/forge`、確率・数値一覧の鍛造 2 カード、モバイル横溢れ 0、`console.error = 0`、`pageerror = 0`、`HTTP >= 400 = 0` を確認し、証跡スクショを `docs/audits/2026-12-09-B-202-kantalab-shots/` へ保存。
5. **独立マルチモーダル Visual QA（Gemini 4 Neon サブエージェント）**: 撮影した実ブラウザ全カットを独立目視検品し、`P0=0 / P1=0` を達成したうえで検証記録 `docs/audits/2026-12-09-B-202-kantalab-verification.md` を作成し最終受入する。

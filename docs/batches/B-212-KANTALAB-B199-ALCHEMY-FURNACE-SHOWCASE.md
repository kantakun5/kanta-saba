# Batch B-212: KantaLab（かんたラボ）へ B-199 専用 3D「禁断の錬金炉」＆全 23 種霊薬ショーケース反映

- **状態**: `CLOSED`（**PASS**・2026-12-09）
- **作成日**: 2026-12-09
- **完了日**: 2026-12-09
- **関連バッチ**: [B-199](./B-199-DEDICATED-3D-ALCHEMY-FURNACE.md) / [B-187](./B-187-ALCHEMY-CAULDRON-AND-ROMANCE-POTIONS.md)
- **設計メモ**: [2026-12-09-B-212-kantalab-design.md](../audits/2026-12-09-B-212-kantalab-design.md)
- **独立コードパトロール**: [2026-12-09-B-212-kantalab-patrol.md](../audits/2026-12-09-B-212-kantalab-patrol.md)（`VERDICT: PASS / P0=0, P1=0, P2=1`）
- **独立ビジュアル QA**: [2026-12-09-B-212-kantalab-visual-qa.md](../audits/2026-12-09-B-212-kantalab-visual-qa.md)（`VERDICT: PASS / P0=0, P1=0`・全 8 枚直接目視）
- **検証記録**: [2026-12-09-B-212-kantalab-verification.md](../audits/2026-12-09-B-212-kantalab-verification.md)（証跡スクショ 8 枚: `docs/audits/2026-12-09-B-212-kantalab-shots/`）

---

## 1. ゴール / 非ゴール

### ゴール
1. `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / `https://knt5.com/progress/`、ポート `127.0.0.1:8002`）の公開カタログへ、完了済み（全ゲート PASS・`main` 統合済み）の **B-199 専用 3D「禁断の錬金炉」＆全 23 種霊薬** を最上位ショーケースとして反映する：
   - 機能 ID: `feat-alchemy-3d-furnace-and-potions`（カテゴリ: `life`＝生活・便利、実装日: `2026-12-07`）
   - Gate #2 Round 5 7/7 PASS 済みの実クライアント OpenGL 証跡 PNG 全 7 枚（`docs/audits/2026-12-07-B-199-evidence-shots/real-client/`）を、看板ショット `05-world-furnace.png` 先頭・2 枚目 `05b-world-furnace-stir.png` で掲載
   - プレイヤー向けコマンド `/alchemy`（`/renkin`）を `_COMMAND_JA_GLOSSARY` へ登録（OP サブコマンド `givecauldron` 除外、OP コマンド `/fugupotion` は引き続き完全除外）
   - 確率・数値カード 2 件（`rate-alchemy-furnace-craft`, `rate-alchemy-potions-concentrate`）を追加
2. KantaLab AI 検索（`services/ai_search.py`）へ錬金・禁断の錬金炉・`/alchemy`・`/renkin`・霊薬・ポーション・おたま・攪拌・濃縮等の同義語＆ひらがな正規化（`れんきん`・`れいやく`）を追加する。
3. `web/lab.js` の `SHOWCASE_MEDIA_FEATURE_IDS` へ `feat-alchemy-3d-furnace-and-potions` を追加し、「アニメーション一覧」内の「その他のモーション・動画」帯からも 3D 錬金炉・おたま攪拌・虹色オーラ＆幻影デコイ実写を閲覧可能にする。
4. 単体テスト（pytest 全 PASS）・独立 Read-Only コードパトロール（`P0=0 / P1=0`）・`mc-live-hub` 単独安全再起動・ローカル＆公開 URL HTTP 200 確認・実 Chromium Playwright E2E（デスクトップ＆モバイル、エラー 0・横溢れ 0）＋独立マルチモーダル Visual QA（`P0=0 / P1=0`）を完了させ、証跡と検証記録を保存する。

### 非ゴール / 安全境界
- Minecraft サーバープラグイン JAR・Fabric Companion MOD・リソースパックは変更しない。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・`.env`・`secrets/`・他 Platform サービス（`:8000`/`:8001`/`:8003`/`:8780`）へ一切接触しない。
- `Platform` 配下は非 Git 管理かつ他レーン（B-202 / B-211 等）と共有されるため、全変更は最小・局所的な追記 `edit` のみで行い、他機能の定義・テスト・レイアウトは一切壊さない。
- 公開文面およびフロントエンドには `sanitizer.py` の禁止パターン（`B-xxx`, `fugu-*`, `ItemDisplay`, `TextDisplay`, `Mixin`, `Companion`, `fugubot`, `admin`, `givecauldron`, `/fugupotion`, パス, ポート番号, モデル名 等）を一切含めない。

---

## 2. 完了条件

- [x] `mc-live-hub` 単体テスト（新設 B-199 カタログ＆AI 検索テスト含む）全件 PASS（`192 passed`）＆`node --check lab.js` PASS
- [x] 独立 Read-Only コードパトロール PASS（`P0=0 / P1=0 / P2=1`、[2026-12-09-B-212-kantalab-patrol.md](../audits/2026-12-09-B-212-kantalab-patrol.md)）
- [x] `mc-live-hub`（`:8002`）単独安全再起動＆ローカル `:8002` および公開 `https://knt5.com/progress/`・`/api/lab/catalog`（`v-dd61ef49a4222b65`）・B-199 メディア全 7 枚の HTTP 200 確認（他 4 サービス無停止）
- [x] 実 Chromium Playwright E2E（デスクトップ `1440x900` ＆モバイル `390x844`、全 54 アサート PASS・エラー 0・横溢れ 0・AI 検索 2 クエリ HTTP 200）＋証跡スクショ 8 枚保存（`docs/audits/2026-12-09-B-212-kantalab-shots/`）
- [x] 独立マルチモーダル Visual QA PASS（`P0=0 / P1=0`、[2026-12-09-B-212-kantalab-visual-qa.md](../audits/2026-12-09-B-212-kantalab-visual-qa.md)）＆検証記録 [2026-12-09-B-212-kantalab-verification.md](../audits/2026-12-09-B-212-kantalab-verification.md) 作成・本計画書 `CLOSED` 化

# Batch B-247: グルメ料理（B-185＋B-240＋B-246）実機試作品追加撮影＆KantaLab ショーケース反映

- **状態**: `CLOSED`（**PASS**・2026-12-13・`main` 統合 `93a73b92` ＋ 公開 `https://knt5.com/progress/` 反映＆検証完了）
- **作成日**: 2026-12-13
- **関連バッチ**: [B-185](./B-185-GOURMET-COOKING-CAULDRON-BUFF-FEAST.md) / [B-240](./B-240-COOKING-COMPANION-UI-AND-AI-DISH-VISUAL.md) / [B-246](./B-246-COOKING-AI-3D-VOXEL-QUALITY.md)
- **担当モジュール**: `fugu-companion-fabric`（`src/clientBot` の `CookingUiBotScenario.java` オプトイン撮影モードのみ・本番 JAR 影響ゼロ `BOT_HITS=0`） / `docs` / 外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`
- **作業ブランチ / worktree**: `feat/b247-kantalab-cooking` / `wt-b247-kantalab-cooking`

---

## 1. ゴール / 非ゴール

### ゴール
1. **実機（Minecraft 26.2＋FuguCompanion OpenGL `1280×720`）でのグルメ料理＆AI 3D 試作品追加撮影**:
   - 本番 `CookingVisualAiClient`（Wave 6 真・Minecraft ボクセル仕様）で実ローカル LLM から生成した代表 5 品の **AI 3D 試作品**（特製濃厚豚骨チャーシューメン / 苺たっぷり豪華フルーツパフェ / 鉄板じゅうじゅう目玉焼きハンバーグ / とろけるチーズのマルゲリータピザ / 特選ふぐ刺しと握り寿司）を検証スロットへ一時シード（撮影後 100% 復元）し、実クライアントで以下 **全 10 カット（＋360°回転アニメーション WebP 1 本）** を撮影して `docs/audits/2026-12-13-B-247-evidence-shots/` へ保存する：
     1. `01-world-kitchen-6stations-feast.png`: 6 大 3D 調理器具（大釜＋鉄フライパン・檜まな板・石窯オーブン・喫茶台・囲炉裏燻製器）＆ごちそう大皿「魔王のフルコース」のキッチン実写（看板ヒーロー）
     2. `02-world-ai-prototypes-banquet.png`: Wave 6 真・マイクラボクセル AI 3D 試作品 5 品フルコース食卓展示（テーブル上 3D 展示＋壁面の輝く額縁展示）
     3. `03-world-ai-prototype-closeup-hand.png`: AI 3D 試作品クローズアップ＆一人称手持ち＋テーブル展示＋額縁＋ドロップの 4 形態実写
     4. `04-ui-studio-rotate.webp`: 見た目スタジオ／AI 創作図鑑で Wave 6 AI 3D 試作品を 360° 回転プレビューする実機アニメーション（`VP8X ANIM`）
     5. `05-ui-ai-dex-prototypes.png`: 専用 6 タブ UI「AI 創作図鑑」に 5 品の 24×24 アイコン＆左 3D 露店プレビューが表示された実画面
     6. `06-ui-ai-dex-parfait-rotated.png`: 別試作品（フルーツパフェ等）の 3D プレビュー角度切替実画面
     7. `07-ui-studio-vessels.png`: 「見た目スタジオ」タブ（8 種の器切替・自作 PNG 取り込み・AI 3D 変換）実画面
     8. `08-ui-classic-40-dex.png`: 「定番図鑑 40 種＆シェフ手帳 4 軸進捗」タブ実画面
     9. `09-ui-cooking-shop.png`: 「料理ショップ」タブ（調味料 3 種＆設置型 5 大 3D 調理器具の定価購入）実画面
     10. `10-menu-cooking-panel.png`: `/menu` 総合メニュー内のグルメ料理パネル実画面
   - `CookingUiBotScenario.java` の既存 `cooking-ui` 通常モードは 100% 非破壊維持とし、環境変数 `FUGU_BOT_COOKING_SHOWCASE=1` 指定時のみ上記ショーケース撮影を実行する。
2. **KantaLab（`C:\Users\12100f\Desktop\Platform\services\mc-live-hub` / `https://knt5.com/progress/`）へ最上位ショーケースとして反映**:
   - `catalog/collector.py`:
     - `_CURATED_BATCH_FEATURES` 最上位に `"B-246"`（`id="feat-gourmet-cooking-and-ai-3d"`, `play="life"`, `implemented_date="2026-12-13"`, `stage="テスト公開中"`, `stage_class="is-blue"`）を登録し、グルメ料理（6 大 3D 調理器具・定番 40 種・6 タブ専用 UI・AI 3D 真マイクラボクセル生成＆8 種器・自作 PNG 立体表示・シェア食卓・シェフ手帳）をプレイヤー向けにわかりやすく紹介する。
     - `_COMMAND_JA_GLOSSARY["/cook"]` をプレイヤー安全 `usage`（`/cook [dex|ai|consult|studio|shop|rank|feast|stations|toggle|art|classic|help]`、`admin` 系完全除外）で登録する。
     - `_CURATED_BATCH_SHOT_SPECS["B-246"]` に上記実機撮影メディア全 10 件（看板 PNG ＋ AI 3D 試作品実写 ＋ 360° 回転 Animated WebP ＋ 6 タブ UI）を登録する。
     - `_collect_rates` に 2 件のレートカード（`rate-gourmet-cooking-utensils-and-dishes`・`rate-gourmet-cooking-ai-3d-visual`）を追加する。
   - `services/ai_search.py`: グルメ料理・6 大調理器具・AI 3D 料理・見た目スタジオ・シェア食卓・シェフ手帳・マロン等の同義語グループ＆ひらがな正規化（`りょうり`・`くんせい`）を追加する。
   - `web/lab.js`: `SHOWCASE_MEDIA_FEATURE_IDS` 先頭に `"feat-gourmet-cooking-and-ai-3d"` を追加する。
   - `tests/test_collector.py` / `tests/test_ai_search.py`: 既存テスト更新＋新規 B-246/B-247 回帰テストを追加する。
3. **全品質ゲート＆実ブラウザ E2E＋独立 Visual QA**:
   - 撮影前後の `cooking.db` / `server.properties` / `ops.json` 完全復元確認＆`BOT_HITS=0` 確認。
   - `mc-live-hub` `pytest` 全件 PASS＆`node --check lab.js` PASS。
   - 独立 Read-Only コードパトロール（`P0=0 / P1=0`）＋実機撮影ショット独立 Visual QA（`P0=0 / P1=0`）。
   - `mc-live-hub`（`127.0.0.1:8002`）単独安全再起動（他 Platform サービス `:8000`/`:8001`/`:8003`/`:8780`/discord_bridge 無停止確認）。
   - 公開 `https://knt5.com/progress/`・`/api/lab/catalog`・全 10 メディア HTTP 200（`nosniff`）・公開 AI 検索 HTTP 200・実 Chromium Playwright E2E（Desktop `1440×900` & Mobile `390×844`・エラー 0・横溢れ 0）＆独立 Visual QA（`P0=0 / P1=0`）。

### 非ゴール / 安全境界
- Minecraft サーバープラグイン本体・Fabric Companion 本番クライアント（`src/main` / `src/client`）・リソースパック・ゲーム内数値は変更しない。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・`.env`・`secrets/`・他 Platform サービスへ一切接触しない。
- 公開文面・テスト・フロントエンドには `sanitizer.py` の禁止パターン（`B-xxx`, `fugu-*`, `Companion`, `Mixin`, `ItemDisplay`, `TextDisplay`, `PDC`, `SQLite`, `fugubot`, `admin`, `ffmpeg`, モデル名・ポート番号・パス等）を一切含めない。

---

## 2. 完了条件

- [x] 実ローカル LLM（B-246 Wave 6 Final）による AI 3D 試作品 5 品の実 Minecraft 26.2 OpenGL 撮影（全 10 メディア保存・`04-ui-studio-rotate.webp` `VP8X ANIM`・`cooking.db`＆サーバー設定 SHA-256 復元・`BOT_HITS=0`）
- [x] 実機撮影ショット全 10 件（9 PNG＋360°回転 4 キーフレーム計 13 枚）の独立マルチモーダル Visual QA PASS（`P0=0 / P1=0`） → [Visual QA](../audits/2026-12-13-B-247-evidence-visual-qa.md)
- [x] `fugu-companion-fabric` 単体テスト（231 PASS）＆通常 `cooking-ui` 非破壊維持確認（`reportPass=True`, `screenshots=10`, `fuguErrors=0`）
- [x] `mc-live-hub` 実装（`collector.py` / `ai_search.py` / `lab.js` / `tests`）・`pytest` 224/224 PASS・`node --check lab.js` PASS
- [x] 独立 Read-Only コードパトロール PASS（KantaLab `0/0/2→修正済`・ClientBot R3 `0/0/0`） → [KantaLab パトロール](../audits/2026-12-13-B-247-patrol-kantalab.md) / [ClientBot R3](../audits/2026-12-13-B-247-patrol-clientbot-r3.md)
- [x] `mc-live-hub`（`:8002`）単独安全再起動＆公開 URL 全件 HTTP 200（他サービス 9 PID 完全不変）
- [x] 実 Chromium Playwright E2E（Desktop `1440×900` & Mobile `390×844`・エラー 0・横溢れ 0・壊れ画像 0）＆ KantaLab 画面 11 枚独立 Visual QA PASS（`P0=0 / P1=0`） → [KantaLab Visual QA](../audits/2026-12-13-B-247-kantalab-visual-qa.md)
- [x] 検証記録 `docs/audits/2026-12-13-B-247-kantalab-verification.md` 作成・本計画書 `CLOSED` 化・`main` 統合＆worktree 片付け

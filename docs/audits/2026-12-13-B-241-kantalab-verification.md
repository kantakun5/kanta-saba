# B-241 Phase D 実機アニメーション撮影・`main` 統合・ローカル配備・KantaLab 反映 検証記録

- **判定**: **GO（`CLOSED PASS` / 2026-12-13）**
- **公開 URL**: `https://knt5.com/progress/`, `https://knt5.com/api/lab/catalog`, `https://knt5.com/api/lab/ai-search`
- **計画書**: [B-241-COMBAT-VISUAL-OVERHAUL.md](../batches/B-241-COMBAT-VISUAL-OVERHAUL.md)
- **実機アニメーション＆証跡ギャラリー**: `docs/audits/2026-12-13-B-241-evidence-shots/`（Animated WebP 3 本＋静止画 PNG 6 枚）
- **KantaLab 実ブラウザ証跡**: `docs/audits/2026-12-13-B-241-kantalab-shots/`（全 6 枚）

---

## 1. 実機アニメーション（Animated WebP）撮影＆品質検証

- **撮影方式**: `CombatB241BotScenario.java`（`src/clientBot` 専用・`BOT_HITS=0`）にオプトイン録画モード（`FUGU_BOT_B241_ANIM=1` / `-Dfugu.bot.b241Anim=true`）を追加し、`slot-2` 実 Minecraft 26.2 クライアント OpenGL 連写（20fps）→ `ffmpeg`（`libwebp_anim`, `scale=960:-2:flags=lanczos`, `-loop 0`, `-q:v 78`）で RFC 9649 VP8X `ANIM` ループ WebP 3 本を生成。
  - 録画ラン: `CLIENT exit=0 timedOut=False reportPass=True screenshots=175 fuguErrors=0`（全 15 ステップ PASS・`slot-2` JAR/設定 SHA-256 復元＆リース解放確認済み）。
  - 通常モード回帰（`FUGU_BOT_B241_ANIM` 未指定）: `CLIENT exit=0 timedOut=False reportPass=True screenshots=11 fuguErrors=0`（既存 12/12 ステップ回帰なし）。
- **生成メディア（`docs/audits/2026-12-13-B-241-evidence-shots/`）**:
  1. `01-b241-warrior-combo-hitfeel.webp` — 60F@20fps / `1,782,712` B / `VP8X ANIM=true`
  2. `02-b241-mage-grimoire-and-cast.webp` — 56F@20fps / `1,506,090` B / `VP8X ANIM=true`
  3. `03-b241-priest-sunbeams-heal.webp` — 48F@20fps / `1,184,420` B / `VP8X ANIM=true`
  4. 静止画 PNG 6 枚（`04-reticle-combo-hit.png`〜`09-hud-layout-target-bar.png`）
- **独立マルチモーダル Visual QA（`gemini-4-neon`, `read_only`, 抽出キーフレーム全 12 枚）**:
  - Clip 1（戦士 3 連コンボ＋`warrior_cleave` 4 枚）: **PASS（`P0=0 / P1=0 / P2=3`）**
  - Clip 2 & 3（メイジ歩行浮遊書＋`mage_fireball` 4 枚、プリースト構え＋`priest_heal` 4 枚）: **PASS（`P0=0 / P1=0 / P2=2`）**

---

## 2. `main` 統合＆ローカル検証環境配備

- **`main` 統合コミット**: `c26293e5`（`feat/b241-combat-job-identity` `59a39737` を `fugu-coord.ps1` `merge` リース経由で統合）
- **統合後 3 モジュール全単体テスト（`--rerun-tasks --no-daemon`）**: **783 / 783 PASS（0 fail / 0 error）**（`fugu-combat` 181 / `fugu-companion-client` 397 / `fugu-companion-fabric` 205）
- **ビルド成果物＆ローカル検証配備**:
  - `FuguCombat-0.1.0-COMBAT.jar`: `746,048` B / SHA-256 `e76e5860ce8f7aefa979c8b69d073ecb1ce29b62443d05bb663d273d22947d47` → `slot-1`（`C:\Users\12100f\Desktop\26.2\plugins\FuguCombat.jar`、旧 JAR は `plugin-backups/20261213-pre-b241/` へ退避）配備＆SHA-256 一致確認済み
  - `FuguCompanion-0.1.6-S9.jar`: `4,361,941` B / SHA-256 `a5bc6a4d34370aa5638f7e6e7b14a057374147257275b168283164c14336d0d1` / **`BOT_HITS=0`** / `combat_skill_icons.png` 同梱 → `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` 配備＆SHA-256 一致確認済み
- **本番サーバー完全非接触**: `C:\Users\12100f\Desktop\26.2 - コピー`（更新日時 `2026-08-11T22:38:10`）・`pins.json`・`secrets/` 一切未変更。

---

## 3. KantaLab（`Platform/services/mc-live-hub`）反映＆検証

- **変更ファイル（5 ファイル）**: `catalog/collector.py`, `web/lab.js`, `services/ai_search.py`, `tests/test_collector.py`, `tests/test_ai_search.py`
- **構文＆単体テスト**: `node --check lab.js` exit `0` / `mc-live-hub` pytest **`220 passed`（0 fail / 0 skip）**
- **独立 Read-Only コードパトロール（`Patrol-KantaLab`）**: **`VERDICT: PASS（P0=0 / P1=0 / P2=0）`**（禁止語 0・旧バニラ参加表現 0・DOM XSS 0・9 ファイル実在確認）
- **安全単独再起動（`:8002` のみ）**: PID `21896` → `32796`（`:8000` `16984` / `:8001` `15088` / `:8003` `11996` / `:8004` `20768` / `:8780` `20616` 全 PID 完全不変）
- **公開疎通（`https://knt5.com`）**:
  - `/api/lab/catalog`: `features=59`, `rates=75`, `features[0].id = "feat-combat-job-identity-and-feel"`（`2026-12-13`, `play="combat"`, `shots=9`）, `rate-combat-job-identity-and-feel` 存在確認
  - 全 9 メディア URL（Animated WebP 3 本 `image/webp` ＋ 静止画 6 枚 `image/png`）全件 **HTTP 200 / `X-Content-Type-Options: nosniff`**
  - 公開 AI 検索 `POST /api/lab/ai-search`（`"照準HUD 浮遊魔導書"`）: HTTP `200`, `source="ai"`, `feat-combat-job-identity-and-feel` ヒット確認
- **実 Chromium Playwright E2E（Desktop `1440×900` & Mobile `390×844`）**: コンソール／ページ／HTTP エラー 0・横溢れ 0px・9/9 サムネ読込・ライトボックス・`アニメーション一覧` タブ直通 CTA＆下部メディアギャラリー表示確認。
- **独立マルチモーダル Visual QA（`gemini-4-neon`, `read_only`, 全 6 枚）**: Round 1（`02`/`03` PASS）＋ Round 2（`01`/`04`/`05`/`06` 再撮影 PASS）合算 **全 6/6 枚 PASS（`P0=0 / P1=0`・B-241 領域 `P2=0`）**。

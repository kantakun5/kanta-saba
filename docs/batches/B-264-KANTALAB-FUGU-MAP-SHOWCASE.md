# B-264: Fugu Map（ミニマップ刷新・座標 2 段表示含む）の KantaLab ショーケース反映

- **状態**: `CLOSED PASS`（2026-12-19）
- **作成日**: 2026-12-19
- **関連**: [B-242-FUGU-MAP-UNIFIED-SYSTEM.md](./B-242-FUGU-MAP-UNIFIED-SYSTEM.md) / [B-242j-MAP-UI-FINAL-POLISH.md](./B-242j-MAP-UI-FINAL-POLISH.md) / [B-242k-MINIMAP-COORDS-CLIP-FIX.md](./B-242k-MINIMAP-COORDS-CLIP-FIX.md) / [B-242l-MINIMAP-COORDS-OVERFLOW-TWOLINE.md](./B-242l-MINIMAP-COORDS-OVERFLOW-TWOLINE.md) / [B-263-KANTALAB-COOKING-GATHERING.md](./B-263-KANTALAB-COOKING-GATHERING.md)
- **担当モジュール**: `docs`（計画・監査・クリーン証跡画像）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab。git 管理外のため直接反映）
- **作業ブランチ / worktree**: `feat/b264-kantalab-fugu-map` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b264-kantalab-fugu-map`
- **保護境界**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。ゲーム本体コード・リソースパック・`distribution/scripts` は変更しない。

---

## 1. ゴール / 非ゴール

### ゴール
1. KantaLab（`Platform/services/mc-live-hub`・公開 `https://knt5.com/progress/`・ローカル `127.0.0.1:8002`）の公開カタログへ、**Fugu Map**（ゲーム内ミニマップ HUD・全体マップ・Web 3D/2D リアルタイムマップ）を最新グループ上位のショーケースとして追加する（並行反映のチャットボイス B-261 に続く 2 番目。B-242 単独の一時リポジトリでは `features[0]`）。KantaLab には従来 Fugu Map の項目が無いため、B-242 の統合マップ機能に加え、最新の UI 刷新（B-242h〜l）— 石造り統一・等倍日本語・座標下端クリップ解消・大桁時の 2 段表示（X→Z→Y）・HUD エディタ動的ツールバー配置・Web マップの IBM Plex フォント／文言整理 — を反映する。
2. 公開メディアはクリーンな実クライアント／Web 画面のみを使う（ボット名・デバッグ行・テストアカウント名・チャット通知を含む画像は公開に使わない）。Web マップは既存の B-242j 実写から、ボット名を含む右上バー／プレイヤー一覧を除外したクリーンな切り抜きを新規作成して使用する。
3. `mc-live-hub` のカタログ・AI 検索・テストを更新し、`pytest` 全件・`node --check lab.js`・独立パトロール・実 Chromium E2E・公開 URL 検証を PASS させる。

### 非ゴール
- ゲーム側コード・UI・数値・設定・本番・`pins.json` の変更。
- Fugu Map 以外の未反映バッチの KantaLab 反映。
- 新しいアニメーション WebP の生成（本反映は静止画のみ。`web/lab.js` は原則変更しない）。
- Platform の他サービス（cloudflared・workspace-api・kanta-cloud・feedback-docs・site-hub・discord-bridge）の起動/停止/変更。

---

## 2. 実装設計

### 2-1. クリーン公開メディア（じさくリポジトリ）
- 新設 `docs/audits/2026-12-19-B-264-kantalab-shots/`:
  - `web-map-3d-pane.png`: `docs/audits/2026-12-18-B-242j-evidence/05-web-map-3d-2d.png` の左側マップ領域 `(0, 56, 900, 720)` を無加工切り抜き（上部ボット名バー・右側プレイヤー一覧を除外）。3D マップ表示のみ。
  - `web-map-jukebox-tab.png`: `docs/audits/2026-12-18-B-242j-evidence/05d-web-map-tab-jukebox.png` の `(0, 56, 1280, 720)` を切り抜き（上部ボット名バーを除外）。3D マップ＋「音楽（Jukebox 同期）」タブ。
  - `README.md`: 出典・切り抜き範囲・ボット名等を除外した理由・SHA-256 を記録。
- 既存のクリーンな B-242l 実機証跡（`docs/audits/2026-12-19-B-242l-evidence/run1/` の 01・02・03・04・06・07 と `run1-minimap-twoline-crop-2x.png`）を公開ショーケースにも使用する。`05-full-map-party.png`（`fugubot1` 表示）と `08-...png`（テレポート通知にボット名）は公開に使わない。なお `03-full-map-pins-tab.png`・`04-full-map-deaths.png` 右上の軽微な FPS/ms 表示は他の常設 HUD 表示と同じで内部情報ではないため許容する。
- 実装前バックアップ: `%LOCALAPPDATA%\Temp\opencode\b264-kantalab-backup\` に Platform 変更対象 4 ファイルを退避（ロールバック可能）。

### 2-2. `src/mc_live_hub/catalog/collector.py`
- `_CURATED_BATCH_FEATURES` の最新グループ上位（並行反映の B-261 に続く 2 番目）へ `"B-242"` を追加:
  - `id`: `"feat-fugumap-minimap-and-realtime-web"`（公開安全フィルタが `fugu-` を内部モジュール名として拒否するため `fugumap` 表記）
  - `play`: `"life"` / `stage`: `"テスト公開中"` / `stage_class`: `"is-blue"`
  - `title`: `"Fugu Map 統合マップ：マイクラ純正ミニマップ＆全体マップ＋Web 3D/2Dリアルタイムマップ（M・B・N / /map・/party）"`（内部語なし）
  - `summary` / `detail` / `specs`（4 項目）: 一般プレイヤー向けの公開安全な日本語。内容は「円/四角・追従/北固定・洞窟自動/地上・近/中/遠の 4 設定だけの石造りミニマップ」「M 全体マップ・B 即時個人ピン・N 表示切替」「上部コンパス案内バー＋外周矢印・6m 到着自動完了」「座標の下端余白と、大桁時に省略せず X→Z→Y の 2 段へ自動切替」「HUD エディタのドラッグ・拡大縮小・透過・整列とツールバー自動退避」「全体マップの 4 タブ（ピン/死亡/パーティ/イベント）」「個人ピン最大 50・名前/染料 12 色/アイコン」「パーティ最大 8 人（招待 60 秒・一時ピン 1 人 3/計 12・時間切れなし）」「死亡を地面ドロップ/デスキープ保管/丸腰の 3 状態で表示・回収で自動消灯」「Discord メンバー限定の Web リアルタイムマップ（3D/2D 切替・Overworld/ネザー/エンド・プレイヤー 3D 同期・1P/3P 視点・パーティ連携・Jukebox 同期タブ・Web チャット/絵文字/囁き・IBM Plex フォント）」。
  - 禁止語（バッチ ID・`fugu-*`・`Companion`・`Mixin`・URL・ポート・ボット名・`OAuth` 等の内部語）を含めない。`round_text_to_player` 前提の公開安全な文体。
- `_CURATED_BATCH_DATES["B-242"] = "2026-12-19"`（B-261 直後）。
- `_CURATED_BATCH_COMMANDS["B-242"] = ("/map", "/party", "/coords", "/hud", "/menu")`（B-261 直後。実カタログで全コマンド有効）。
- `_CURATED_BATCH_SHOT_SPECS["B-242"]`（B-261 直後）に 9 枚と正確なキャプション:
  1. `docs/audits/2026-12-19-B-242l-evidence/run1/01-minimap-and-nav-hud.png` — 円形ミニマップ＋上部コンパス案内バー
  2. `.../run1/02-minimap-square-north.png` — 四角＋北固定
  3. `.../run1/03-full-map-pins-tab.png` — 全体マップ ピンタブ（個人ピン）
  4. `.../run1/04-full-map-deaths.png` — 全体マップ 死亡タブ（3 状態）
  5. `.../run1/06-hud-editor-minimap-10parts.png` — HUD 設定画面（ミニマップ選択・拡縮/透過/整列）
  6. `.../run1/07-hud-editor-map-nav-bottom-toolbar.png` — HUD 設定画面（上部コンパスバー選択・ツールバー退避）
  7. `docs/audits/2026-12-19-B-242l-evidence/run1-minimap-twoline-crop-2x.png` — 大桁座標の 2 段表示（X→Z→Y・省略なし）
  8. `docs/audits/2026-12-19-B-264-kantalab-shots/web-map-3d-pane.png` — Web リアルタイムマップ 3D 表示
  9. `docs/audits/2026-12-19-B-264-kantalab-shots/web-map-jukebox-tab.png` — Web マップ「音楽（Jukebox 同期）」タブ
- コマンド辞書 `_COMMAND_JA_GLOSSARY` は変更しない。辞書にあるのは `/menu`・`/hud`・`/coords` 等で、`/map`・`/party` の説明は `fugu-map/src/main/resources/plugin.yml` 由来（辞書非変更）。
- 件数: 現在 `_CURATED_BATCH_FEATURES` は 66 件（B-261/B-253/B-242 追加後）。`_MAX_CURATED_FEATURES` を 64 → 80 へ引き上げ、全 66 件が末尾で落とされず公開カタログに残るようにする。

### 2-3. `src/mc_live_hub/services/ai_search.py`
- Fugu Map 検索用の専用シノニム `_FUGU_MAP_SYNONYMS` を追加し、`_SYNONYM_GROUPS` へ組み込む（`ミニマップ` / `全体マップ` / `個人ピン` / `ウェイポイント` / `死亡地点` / `探索パーティ` / `パーティピン` / `ウェブマップ` / `3Dマップ` / `2Dマップ` / `コンパス案内バー` / `ふぐまっぷ` / `Fugu Map` / `fugumap` 等）。裸の `ピン`・`パーティ` は部分一致（`パーティクル`・`ピン留め`・`ピンク` 等）による誤展開を避けるため含めず、裸の `マップ` / `地図` / `ナビ` / `コンパス` は通常展開用に残す。
- ひらがな正規化 `_HIRAGANA_TO_CANONICAL` へ `みにまっぷ`・`ちず`・`まっぷ`・`ふぐまっぷ`・`こじんぴん`・`しぼうちてん`・`うぇぶまっぷ`・`こんぱす`・`なび` 等を追加（裸の `ぴん` は誤爆防止のため入れない）。
- 抑制（死亡・座標・クライアント案内グループ等の展開停止、`_FUGU_MAP_SPECIFIC_SYNONYMS`）の引き金は `ミニマップ`・`全体マップ`・`ウェイポイント`・`死亡地点`・`探索パーティ`・`ウェブマップ`・`3Dマップ`・`2Dマップ`・`コンパス案内バー`・`ふぐまっぷ`・`Fugu Map`・`fugumap`・`/map`・`/party` 等の複合固有語のみ。裸の `マップ` / `地図` / `ナビ` / `コンパス` は通常展開のみで抑制を発火させない。
- 検索クエリ「ミニマップ」「死亡地点」「探索パーティ」「パーティピン」「ウェブマップ」「Webマップ」「3Dマップ」「ナビ」「コンパス」「ふぐまっぷ」「FuguMap」で Fugu Map が上位一致し、誤爆クエリ「パーティクル」「パーティ編成」「ピン留め」「ピンク」「ピンチ」で Fugu Map が 1 位にならないことをテストで確認する。

### 2-4. テスト
- `tests/test_collector.py`:
  - `len(_CURATED_BATCH_FEATURES)` を実数へ更新（現在 66 件＝B-261/B-253/B-242 追加後）。`_MAX_CURATED_FEATURES` 引き上げにより全 66 件が公開カタログに返る（末尾の B-110C/B-101 等を含む）ことを検証。
  - 新規 `test_collector_b242_fugu_map_curated_and_shots`: B-242 専用一時リポジトリで `features[0].id == "feat-fugumap-minimap-and-realtime-web"`、implementation date `2026-12-19`、タイトル/要約/詳細/specs の主要プレイヤー向け文言、`related_commands` が `{"/map","/party","/coords","/hud","/menu"}` を含む、9 枚のスクリーンショットとキャプション（ハードコード期待値と完全一致）、各メディア HTTP 200・`image/png`・`nosniff`・バイト一致、公開安全（禁止語・内部語・ボット名・ポートなし）を検証。
- `tests/test_ai_search.py`:
  - 新規テストで Fugu Map 固有クエリが機能に一致し、公開安全であること、既存のデバッグ/料理/汎用クエリが壊れないことを検証。
- 実行: `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider`（`PYTHONDONTWRITEBYTECODE=1`）＋ `node --check src/mc_live_hub/web/lab.js`。

### 2-5. サービス反映・検証
- 実装・テスト・パトロール後、**`mc-live-hub` のみ**を単独再起動（`stop-platform.ps1 -Service mc-live-hub` 相当で対象 PID を確認して停止し、`.env` を変更せずに同サービスだけを起動。cloudflared 既存プロセスと他 Platform サービスは不変）。検証中は必要ならプロセス環境のみ `MC_REPO_PATH` を worktree へ上書きし、`main` 統合後は通常 `.env` に戻して再起動・再確認する。
- ローカル／公開 `/api/lab/catalog` で Fugu Map が最新グループ上位（並行反映の B-261 に続く 2 番目）、9 メディア HTTP 200（`image/png`・`nosniff`・SHA-256 一致）、AI 検索 API、実 Chromium（Playwright/CDP）E2E（Desktop 1440×900 / Mobile 390×844、上位カード・詳細ドロワー・ライトボックス・壊れ画像 0・横溢れ 0・エラー 0）を確認。
- 独立パトロール 4 体（Ember 1.1 max ×3 ＋ SubQ Savant 1.4 free ×1・Read-Only）＋独立 Visual QA（`gemini-4-neon-high`）で PASS。
- 検証記録 `docs/audits/2026-12-19-B-264-kantalab-verification.md`・パトロール記録・実画面スクショ `docs/audits/2026-12-19-B-264-kantalab-shots/`（E2E 撮影）を作成し、計画書を `CLOSED PASS` 化して `main` へ統合・片付け。

---

## 3. 完了条件
- [x] KantaLab 最新グループ上位（並行反映の B-261 に続く 2 番目。B-242 単独の一時リポジトリでは先頭）に Fugu Map 追加（`feat-fugumap-minimap-and-realtime-web`・2026-12-19・9 メディア）
- [x] 公開メディアにボット名・デバッグ行・テストアカウント名を含まない（クリーン切り抜き 2 枚＋既存クリーン実機 7 枚）
- [x] `mc-live-hub` `pytest` 全 PASS（246 passed）・`node --check lab.js` PASS
- [x] 独立パトロール 4 体 PASS（初回 P1 修正後、再確認すべて P0=0/P1=0）・独立 Visual QA PASS（3 シート）
- [x] ローカル／公開 API・9 メディア HTTP 200（SHA-256 一致）・AI 検索・実ブラウザ E2E（`ok:true`）PASS、`mc-live-hub` のみ再起動・他サービス/cloudflared 不変
- [x] 検証記録・計画書 CLOSED PASS・`main` 統合・worktree 片付け・保護対象非接触

---

## 4. 実施結果（2026-12-19）

- **KantaLab 反映**: `mc-live-hub` の `collector.py` / `ai_search.py` / テスト 2 ファイルを更新。B-242 追加（`feat-fugumap-minimap-and-realtime-web`・実カタログ index 1・9 メディア・日付 2026-12-19）、`_MAX_CURATED_FEATURES` 64→80、AI 誤爆防止。並行レーン（B-261/B-253 等）の変更は保持。
- **検証**: `pytest` **246 passed**・`node --check` PASS。独立パトロール 4 体（初回 P1 5 件→修正→再確認全 PASS 0/0）・独立 Visual QA 3 シート PASS。実 Chromium E2E `ok:true`（エラー 0・破損画像 0・横溢れ 0）、ローカル／公開 API 200、9 メディア HTTP 200/`image/png`/`nosniff`/SHA-256 一致、AI 検索ローカル 21 クエリ検証済み。
- **サービス**: `mc-live-hub` のみ再起動（cloudflared PID 16700 不変・他サービス未操作・`.env` 未変更）。`main` 統合後は通常 `.env`（main 参照）で同サービスを再起動し、公開 API・9 メディア SHA-256 一致・実 Chromium E2E `ok:true`（`repoMode=main-env-after-merge`）を最終確認済み。
- **記録・証跡**: [検証記録](../audits/2026-12-19-B-264-kantalab-verification.md) / [パトロール記録](../audits/2026-12-19-B-264-kantalab-patrols.md) / [Visual QA 記録](../audits/2026-12-19-B-264-kantalab-visual-qa.md) / [実画面・メディア証跡](../audits/2026-12-19-B-264-kantalab-shots/)。
- **残 P2（非ブロッキング）**: ひらがな `なび` 正規化の抑制対称性、計画書の一部要約表記、フレンドレポート経路の既存 cap break。

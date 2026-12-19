# 2026-12-19 B-264 検証記録: Fugu Map の KantaLab ショーケース反映

- **状態**: **PASS（CLOSED）**
- **対象バッチ**: [B-264](../batches/B-264-KANTALAB-FUGU-MAP-SHOWCASE.md)（対象機能: Fugu Map：B-242 / B-242h〜l）
- **ブランチ / worktree**: `feat/b264-kantalab-fugu-map` / `779a04/b264-kantalab-fugu-map`
- **外部反映先**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab / 公開 `https://knt5.com/progress/`・ローカル `127.0.0.1:8002`）

---

## 1. 変更内容

### 1-1. KantaLab コード（Platform 4 ファイル・git 管理外）
- `src/mc_live_hub/catalog/collector.py`
  - `_CURATED_BATCH_FEATURES` の最新グループ上位（並行反映の B-261 に続く 2 番目）に `"B-242"` を追加: `id="feat-fugumap-minimap-and-realtime-web"`（公開安全フィルタの `fugu-` 拒否を避け `fugumap` 表記）, `play="life"`, `stage="テスト公開中"`, `stage_class="is-blue"`。
  - タイトル `Fugu Map 統合マップ：マイクラ純正ミニマップ＆全体マップ＋Web 3D/2Dリアルタイムマップ（M・B・N / /map・/party）`。summary / detail / specs 4 項目に、4 設定のみの石造りミニマップ、M/B/N、上部コンパス案内バー＋外周矢印・6m 自動完了、座標の下端余白＋大桁時の 2 段表示（X→Z→Y・省略なし）、HUD エディタのドラッグ・拡縮・透過・整列＋ツールバー自動退避、全体マップ 4 タブ、個人ピン最大 50（名前・染料 12 色・アイコン）、探索パーティ最大 8 人（招待 60 秒・一時ピン 1 人 3/計 12・期限なし）、死亡 3 状態（地面ドロップ/デスキープ保管中/丸腰死亡）と回収自動消灯、Discord メンバー限定の Web リアルタイムマップ（3D/2D・Overworld/ネザー/エンド・プレイヤー 3D 同期・1P/3P 視点・パーティ連携・Jukebox 同時再生タブ・Web チャット/絵文字/囁き・IBM Plex フォント）を一般プレイヤー向けの公開安全文で記述。
  - `_CURATED_BATCH_DATES["B-242"]="2026-12-19"`、`_CURATED_BATCH_COMMANDS["B-242"]=("/map","/party","/coords","/hud","/menu")`、`_CURATED_BATCH_SHOT_SPECS["B-242"]` に 9 枚＋正確なキャプション（下記）。
  - `_MAX_CURATED_FEATURES` を 64→**80** へ引き上げ。並行追加（B-261/B-253）を含む `_CURATED_BATCH_FEATURES` **66 件**全件が公開カタログに残るようにし、旧 B-110C/B-101 の脱落を解消。
  - コマンド辞書 `_COMMAND_JA_GLOSSARY` は B-242 では追加変更なし（`/map`・`/party` の日本語説明は `fugu-map/src/main/resources/plugin.yml` 由来。B-261 レーンの `/media` 変更はそのまま保持）。レートカード追加なし。
- `src/mc_live_hub/services/ai_search.py`
  - `_FUGU_MAP_SYNONYMS`（複合語のみ：`ミニマップ`,`全体マップ`,`個人ピン`,`ウェイポイント`,`死亡地点`,`探索パーティ`,`パーティピン`,`ウェブマップ`,`3Dマップ`,`2Dマップ`,`コンパス案内バー`,`ふぐまっぷ`,`Fugu Map`,`fugumap`,`/map`,`/party` 等）を追加し `_SYNONYM_GROUPS` へ編入。裸の `パーティ`・`ピン` は部分一致誤爆（`パーティクル`・`パーティ編成`・`ピン留め` 等）防止のため含めない。
  - ひらがな正規化へ `みにまっぷ`・`ちず`・`まっぷ`・`ふぐまっぷ`・`こじんぴん`・`しぼうちてん`・`うぇぶまっぷ`・`こんぱす`・`なび` 等を追加（裸 `ぴん` なし）。
  - `_FUGU_MAP_SPECIFIC_SYNONYMS` を分離し、抑制（死亡/座標/クライアント案内グループの展開停止）は複合固有語のみで発火。裸の `マップ`/`地図`/`ナビ`/`コンパス` は通常展開のみで抑制しない。
- `tests/test_collector.py`: B-242 専用テスト追加（ID・日付・主要文言・9 キャプション完全一致・`related_commands`・各メディア HTTP 200/`image/png`/`nosniff`/バイト一致・公開安全・禁止語/ポートなし）、件数 66・全件返却（末尾 `feat-fixed-traders`/`feat-soundboard` 含む）・`top_seven` 順序固定。既存他レーンのテストは非弱体化。
- `tests/test_ai_search.py`: Fugu Map 固有クエリ・`FuguMap`・誤爆 5 クエリ（パーティクル/パーティ編成/ピン留め/ピンク/ピンチ）の非 1 位・汎用語非抑制・既存料理/オンボーディング/デスキープ/B-261/B-253 回帰なしを検証するテスト追加。
- バックアップ: `%LOCALAPPDATA%\Temp\opencode\b264-kantalab-backup\`（変更前 4 ファイル）。

### 1-2. クリーン公開メディア・証跡（Fugu リポジトリ）
- `docs/audits/2026-12-19-B-264-kantalab-shots/README.md`: 出典・切り抜き矩形・ボット名除外目的・SHA-256・サイズを記録。
- 新規切り抜き 2 枚（無加工・ピクセル一致・上部ボット名バー/プレイヤー一覧を除外）:
  - `web-map-3d-pane.png`（900×664・250,271 B）: 出典 `2026-12-18-B-242j-evidence/05-web-map-3d-2d.png` の `(0,56,900,720)`。
  - `web-map-jukebox-tab.png`（1280×664・296,282 B）: 出典 `2026-12-18-B-242j-evidence/05d-web-map-tab-jukebox.png` の `(0,56,1280,720)`。
- 既存クリーン実機 7 枚（`docs/audits/2026-12-19-B-242l-evidence/run1/` の 01・02・03・04・06・07＋`run1-minimap-twoline-crop-2x.png`）。`05-full-map-party.png`（`fugubot1`）・`08-...png`（テレポート通知にボット名）は公開に不使用。
- E2E 撮影 6 枚＋`e2e-result.json`（`kantalab-desktop-home/feed/drawer/lightbox/lightbox-2.png`・`kantalab-mobile-home/feed.png`）および Visual QA シート 3 枚（`qa-sheet-desktop.png`/`qa-sheet-mobile.png`/`qa-sheet-media.png`）。
- 監査記録: [パトロール記録](./2026-12-19-B-264-kantalab-patrols.md) / [Visual QA 記録](./2026-12-19-B-264-kantalab-visual-qa.md)。

---

## 2. 単体テスト・静的検証

- `PYTHONDONTWRITEBYTECODE=1 C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider`（`services/mc-live-hub`）: **246 passed**（failures/errors/skipped 0。P1 修正後の最終実行）。
- `node --check src/mc_live_hub/web/lab.js`: exit 0。
- `tests/test_collector.py`: B-242 専用テスト・件数 66・全 66 件保持・上位順序を確認。`tests/test_ai_search.py`: 固有クエリ一致・誤爆防止・既存回帰なし。他レーン（B-261/B-253 等）の変更・テストは保持。

---

## 3. 独立パトロール

- 初回 4 体（Ember 1.1 max ×3 ＋ SubQ Savant 1.4 free ×1）: Patrol-1 PASS、Patrol-2 **P1×2**（裸「パーティ」「ピン」の部分一致誤爆）、Patrol-3 **P1×1**（上限 64 で辞書 66 件の末尾 2 件が脱落）、Patrol-4 **P1×1**（並行 B-261 先頭による順序と計画書の不整合）＋P2 多数。
- 修正後、4 体すべて差分再確認 **PASS（P0=0 / P1=0）**。詳細は [パトロール記録](./2026-12-19-B-264-kantalab-patrols.md)。
- 残 P2（非ブロッキング）: ひらがな `なび` 正規化の抑制対称性（任意）、計画書の一部要約表記、フレンドレポート経路の既存 cap break 等。

---

## 4. サービス反映・API・メディア・AI 検索（worktree 参照・統合前）

- **`mc-live-hub` のみ単独再起動**（`start-mc-live-hub-only.ps1 -Restart -RepoPath <worktree>`）: 新 PID 28588 で起動・`/health` 200。cloudflared 既存 PID 16700 は不変、他 Platform サービス（8000/8001/8003/8780/8004）は元々停止で未操作、`.env` は未変更（mtime 2026-12-03）。
- **ローカル／公開 `/api/lab/catalog`**（公開直後 version `v-ae1d6fd569245f3b`、最終メディア検証時 `v-677bb9e76596d057`）: HTTP 200、`features` 64 件、**先頭 `feat-chat-voice-messages`（B-261・並行レーン）／Fugu Map は index 1（2 番目）**、`implemented_date=2026-12-19`、`play=life`、`stage=テスト公開中`、`screenshots=9`（全 `kind=image`）、`related_commands=['/map','/party','/coords','/hud','/menu']`、`/map` usage `/map <pin|nav|event|status>`、`/party` usage `/party <create|invite|accept|leave|kick|transfer|disband|info|help>`、旧 `feat-fixed-traders`/`feat-soundboard` も保持。
- **公開メディア 9 枚（ローカル・公開とも）**: 全件 HTTP 200・`Content-Type: image/png`・`X-Content-Type-Options: nosniff`。バイトサイズ・SHA-256 が worktree 実ファイルと 9/9 完全一致:
  1. 01-minimap-and-nav-hud.png 380,555 B
  2. 02-minimap-square-north.png 378,619 B
  3. 03-full-map-pins-tab.png 134,567 B
  4. 04-full-map-deaths.png 134,627 B
  5. 06-hud-editor-minimap-10parts.png 223,741 B
  6. 07-hud-editor-map-nav-bottom-toolbar.png 226,931 B
  7. run1-minimap-twoline-crop-2x.png 13,649 B
  8. web-map-3d-pane.png 250,271 B
  9. web-map-jukebox-tab.png 296,282 B
- **AI 検索 API（ローカル 21 クエリ）**:
  - 固有／一致クエリ 16 件（ミニマップ・地図・マップ・死亡地点・ウェブマップ・Webマップ・3Dマップ・FuguMap・ふぐまっぷ・みにまっぷ・うぇぶまっぷ・ナビ・コンパス・探索パーティ・パーティピン・個人ピン）: すべて `feat-fugumap-minimap-and-realtime-web` が 1 位。
  - 誤爆確認 5 件: `パーティクル`→非 1 位（カジノ系 1 位）、`パーティ編成`→非 1 位（レイド系 1 位）、`ピン留め`→非 1 位（メニュー系 1 位）、`ピンク`・`ピンチ`→該当なし（空）。Fugu Map グループの誤展開なし。
  - 公開 AI 検索は先頭 9 クエリまで同結果を確認後 HTTP 429（レート制限）のため全件の公開再試行は未実施（ローカル全件・単体テストでカバー）。
- **実 Chromium E2E**（Chrome 159.0.8154.59、`e2e-result.json`）: **`ok:true`**。Desktop 1440×900・Mobile 390×844 とも、cardCount 64・Fugu Map カード index 1 表示・カード画像破損 0・全体破損画像 0・横はみ出し 0、詳細ドロワー（imageCount 10・破損 0）、ライトボックス 1/9（1084×720）・2/9（1084×720）正常、キャプション一致、コンソールエラー 0／ページエラー 0／HTTP エラー 0／失敗リクエスト 0／favicon 無視 0。API スポットチェック（version `v-c5bc277858e10111`）で `fuguIndex=1`・9 枚・日付 2026-12-19・コマンド usage 正常。

---

## 5. 独立 Visual QA

- `gemini-4-neon-high`（`harness_bus_call_agy`・Read-Only・3 シート）: **全 PASS（P0=0 / P1=0）**。
- デスクトップ（カード・ドロワー・ライトボックス 1/2）: 崩れ・はみ出し・文字化けなし、9 サムネイル正常、画像にボット名/テストアカウント/チャット/デバッグ行なし、キャプション整合。
- モバイル（ホーム・Fugu Map カード）: 390px 幅で横はみ出し・切れ・重なりなし、サムネイル・バッジ・本文・アクション判読可能（長いタイトルが 5 行に折り返されるのは軽微な見栄えのみ）。
- 公開メディア 9 枚: 全件クリーン、M7 の 2 段座標 `X -12345678` / `Z -12345678  Y 144` が完全収容、M8 はプレイヤー名/一覧を除外した 3D 地形のみ、M9 は Jukebox タブを含めボット名なし。軽微所見（HUD 編集プレビューの既存 HUD 重なり・M3/M4 右上の極薄 FPS/ms・M7 円内グレー）は許容範囲。詳細: [Visual QA 記録](./2026-12-19-B-264-kantalab-visual-qa.md)。

---

## 6. `main` 統合後の最終再確認（通常 `.env`・main 参照）

- **統合**: 初回 `992573f6`（`main` 取り込みマージ）で `main` へ fast-forward 統合。並行レーン（B-261/B-253/B-268 等）の変更は保持。他レーンの未コミット変更（B-260 計画書等）には非接触。
- **サービス**: worktree 上書きを解除し、通常 `.env`（`MC_REPO_PATH=C:\Users\12100f\Desktop\じさく`）で **`mc-live-hub` のみ**再起動（PID 38116・`:8002`、10:39 JST、`/health` 200）。cloudflared 既存 PID 16700 不変、他サービス未操作、`.env` 未変更。別レーンの別ポート `:8012` の mc-live-hub プロセス（10:14 起動）も非接触。
- **ローカル／公開 `/api/lab/catalog`**（version `v-af494136d0341d86`、E2E 時 `v-f025229614e47808`）: HTTP 200、`features=64`、先頭 `feat-chat-voice-messages`／**Fugu Map `feat-fugumap-minimap-and-realtime-web` は index 1**、`implemented_date=2026-12-19`、9 スクリーンショット、`related_commands` 5 件、コマンド usage 正常。
- **公開メディア 9 枚**: 全件 HTTP 200・`image/png`・`nosniff`・サイズ/SHA-256 が main 実ファイルと 9/9 完全一致（ローカル・公開とも）。
- **最終 E2E**（`repoMode="main-env-after-merge"`・`e2e-result.json` 更新）: **`ok:true`**。Desktop 1440×900 / Mobile 390×844 とも cardCount 64・Fugu Map index 1・破損画像 0・横溢れ 0、ドロワー 10 画像・破損 0、ライトボックス 1/2 とも 1084×720、コンソール/ページ/HTTP/失敗リクエストエラー 0・favicon 無視 0。
- **片付け**: 本ドキュメント追記を後続コミットで `main` 統合後、レーン完了・worktree/ブランチ削除。サービスは通常設定で稼働継続（`mc-live-hub` のみ）。

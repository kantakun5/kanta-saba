# 2026-12-18 B-242h テスト・検証結果（Fugu Map UI デザインポリッシュ）

- **対象バッチ**: [B-242h-MAP-UI-DESIGN-POLISH.md](../batches/B-242h-MAP-UI-DESIGN-POLISH.md)
- **ブランチ**: `feat/b242h-map-design-polish`
- **判定**: **CLOSED PASS**（Gradle 全 PASS・独立パトロール 4 体＋差分再確認全 PASS・実クライアント 2 回連続 PASS・Visual QA PASS・Web ライブテスト 2 回連続 PASS）
- **証跡フォルダ**: [2026-12-18-B-242h-evidence/](2026-12-18-B-242h-evidence/)（実機 7 枚＋Web 8 枚＋各 report/json）

---

## 1. Gradle 品質ゲート（最終コード・`--rerun-tasks --no-daemon`）

実行コマンド:
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar :fugu-map-gateway:test :fugu-map-gateway:jar --rerun-tasks --no-daemon
```

| モジュール | クラス数 | テスト数 | 失敗 | エラー | スキップ | 結果 |
|---|---:|---:|---:|---:|---:|---|
| `fugu-companion-fabric` | 51 | **312** | 0 | 0 | 0 | **PASS** |
| `fugu-map-gateway` | 18 | **136** | 0 | 0 | 0 | **PASS** |

- 成果物検査（`FuguCompanion-0.1.6-S9.jar`）: **`BOT_HITS=0`** / **`MAP_CORE_JIJ=1`**
- 新規契約テスト: `MapUiDesignPolishContractTest`（座標フル表示・幅実測フォールバック・タブ比例配分・未解決メンバー名・死亡タイトル短縮・2 段階確認・マーカー衝突回避・2×2 面積平均・コンパス目盛り/色ドット・ネオン除去・13 引数 blit 回帰防止 等）
- **main 取り込み後の最終ゲート（`d434bea0`）**: `fugu-companion-fabric` **58 クラス / 374 テスト** PASS（B-245c 等 main 追加分を含む）・`fugu-map-gateway` 18 クラス / 136 テスト PASS・`BOT_HITS=0`・`MAP_CORE_JIJ=1`（`CombatHudLayoutScreen` の `LIFE_HUD` 追加との自動マージ後も全 PASS）。
- `WebBundleIntegrityTest`: B-242h 契約（2D 時 1P/3P 無効化・情報カード・絵文字 aria/2 行クランプ/「未対応」フォールバック・コントラスト AA 実測・囁き送信ラベル）＋ Node 実走によるラベル衝突回避検証（tiny/過密/端/40 名）
- 構文確認: `node --check`（`app.js` / `renderer2d.js` / `renderer3d.js` / `distribution/live-test/scenarios/b242-fugu-map.mjs`）全 OK

## 2. 独立パトロール・Visual QA

- パトロール詳細: [2026-12-18-B-242h-patrol.md](2026-12-18-B-242h-patrol.md)
  - Round 1（Ember ×3 ＋ SubQ Savant ×1）→ Web P1 2 件検出・是正 → Round 2 差分再パトロール全 **PASS（P0=0/P1=0）**
  - 実機 Run 目視による狭幅省略 3 件の追加是正 → 差分再確認 **PASS（0/0/3 P2 のみ）**
  - Visual QA P1（円形ミニマップはみ出し）の blit 修正 → 最終差分再確認 **PASS（0/0/0）**
- 独立マルチモーダル Visual QA（`harness_bus_call_agy` / `gemini-4-neon-high`・Read-Only）:
  - 初回（`20261217-235942` 7 枚・blit 修正前）: **FAIL** `P0=0 / P1=1 / P2=1` — 円形ミニマップで地形が円形ベゼル外へはみ出し（`gui.blit` 11 引数版が dest と UV ソース領域を兼用し 128×128 の左上 100×100 が 1:1 描画されていた B-242c 由来の既存バグ）。
    - **修正**: `MinimapHudOverlay` / `MapTileAtlas` の blit を 13 引数版 `(pipeline, id, x, y, u, v, destW, destH, uvW, uvH, texW, texH, color)` へ変更＋回帰契約テスト追加（`minimapAndTerrainBlitsUseThirteenArgDestUvTexForm`）。
  - 再判定（`20261218-001442` 最終修正版 7 枚）: **PASS** `P0=0 / P1=0 / P2=1`（既知非ブロッキング P2: HUD エディタ上部ツールバー右端と選択中ミニマップ左枠の軽微な重なり）。

## 3. 実クライアント OpenGL 検証（`slot-2` 隔離・`-RequireCompanion`・最終コードで 2 回連続 PASS）

コマンド: `distribution\scripts\real-client-test.ps1 -Scenario fugu-map-ui -Target "$env:LOCALAPPDATA\fugu-verify\slot-2" -RequireCompanion -Owner ses-b242h-map-design-polish`

| Run | 証跡フォルダ | 結果 |
|---|---|---|
| Run 1 | `distribution/spikes/evidence/real-client/20261218-001442-slot-2-p18888-fugu-map-ui` | **PASS** `EXIT 0` / `COMPANION_GATE verified=True` / `reportPass=True` / `screenshots=7` / `fuguErrors=0` / `FuguCore`・`FuguMap` config・`properties`・`ops` SHA-256 一致復元 |
| Run 2 | `distribution/spikes/evidence/real-client/20261218-001553-slot-2-p18548-fugu-map-ui` | **PASS** 同上（7 枚・`fuguErrors=0`・全 SHA-256 一致復元） |

- 最終版までの経緯（証跡は残置）:
  - `20261217-235304`（初回実機）: 目視で論理幅 542 のタブ `パー...`/`イベ...`・`メンバー #...`・`保管中 ...` 省略を検出 → 64/36 比率・タブ比例配分・幅実測フォールバックを追加。
  - `20261217-235942` / `20261218-000050`: 狭幅修正確認 → Visual QA で円形ミニマップはみ出し P1 を検出 → 13 引数 blit 修正。
  - 上記最終 2 連続 PASS の 7 枚を `docs/audits/2026-12-18-B-242h-evidence/` へ保存（`real-client-run1/2-report.json` 含む）。

## 4. Web ライブテスト（実ブラウザ Playwright・最終コードで 2 回連続 PASS）

コマンド: `distribution\scripts\live-test.ps1 -Scenario b242-fugu-map -Target "$env:LOCALAPPDATA\fugu-verify\slot-3" -Owner ses-b242h-map-design-polish`

| Run | evidence | 結果 |
|---|---|---|
| Run 1 | `distribution/spikes/evidence/live-test/20261218-004603-slot-3-p10452-b242-fugu-map.json` | **PASS** `pass=true steps=5 errors=1 fuguVia=0` / `NODE exit=0` / 8 カット / `FuguMap` config・`properties`・`ops` SHA-256 一致復元・Via JAR 除去済み |
| Run 2 | `distribution/spikes/evidence/live-test/20261218-004726-slot-3-p8776-b242-fugu-map.json` | **PASS** 同上（8 カット） |

- 新規 B-242h 検証（両 Run 通過）: 2D モード時の 1P/3P 全無効化（`05c`）→ 3D 復帰後の再有効化（`07`）、囁きモード送信ボタン `囁き送信` への切替（`07`）→ 通常モード `送信` 復帰、2D ラベル衝突回避、実 Discord 絵文字 `:image_rust:` のインライン描画。
- 証跡 8 枚を [2026-12-18-B-242h-evidence/](2026-12-18-B-242h-evidence/) へ保存（`05-web-map-3d-2d.png` / `05c-web-map-2d-overworld.png` / `05b-web-map-2d-nether.png` / `05d-web-map-tab-jukebox.png` / `06-web-pov-and-revoked.png` / `07-web-chat-emoji-whisper.png` / `04-web-auth-gate.png` / `04b-web-auth-denied.png`）。

### 検証環境メモ（非本番・slot-2 / slot-3 のみ）
- `slot-2` に未ステージの旧 `FuguMapGateway.jar`（12/17 23:08 版・B-242h 修正前 Web 資産）が残っており初回失敗 → 最新ビルド JAR（`sha256` 先頭 `83D3DE9D584255DB`）へ差替え（`slot-2` の FuguMap config 等は不変）。
- 以後 `slot-2` では既存の非同期待ち（POV 失効・メッシュ復帰・テスト装備付与・絵文字チャット配信）が毎回別箇所で 15〜25 秒タイムアウトする不安定状態だったため、優先度 2 の隔離 `slot-3`（12/15 セットアップ済み）へ切替。
- `slot-3` は `map-gateway/FuguMapGateway.jar` を最新ビルドへ差替え、既存の重複 JAR `plugins/FuguRpg-0.1.0-S8.jar`（Ambiguous plugin name エラー原因・旧版）を `%LOCALAPPDATA%\Temp\opencode\slot3-dup-backup\` へ退避。以後 2 回連続 PASS。
- シナリオ `distribution/live-test/scenarios/b242-fugu-map.mjs` には B-242h 新規アサーションに加え、失敗時診断（page2/page1 の wsTrace 添付）のみ追加（既存 8 カット・ステップ・待機条件は不変）。

## 5. 保護ルール・非接触確認
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番 Gateway・`secrets/`・人の OP 名 5 名・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`fugu-companion-client`・`fugu-map-core`・`fugu-map`・gateway Java ロジック・`docs/design/**` は未接触。
- 全変更ファイル UTF-8（U+FFFD 0・BOM なし）。外部 CDN・新規依存・新規トークンなし。

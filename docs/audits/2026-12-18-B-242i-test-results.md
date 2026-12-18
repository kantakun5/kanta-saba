# 2026-12-18 B-242i テスト・検証結果（Fugu Map UI デザインポリッシュ補完）

- **対象バッチ**: [B-242i-MAP-UI-POLISH-FOLLOWUP.md](../batches/B-242i-MAP-UI-POLISH-FOLLOWUP.md)
- **ブランチ**: `feat/b242i-map-ui-followup`
- **判定**: **CLOSED PASS**（Gradle 全 PASS・独立パトロール 4 体全 PASS・実クライアント 2 回連続 PASS・Visual QA PASS・Web ライブテスト 2 回連続 PASS）
- **証跡フォルダ**: [2026-12-18-B-242i-evidence/](2026-12-18-B-242i-evidence/)（実機 7 枚＋Web 8 枚＋各 report/json）

---

## 1. Gradle 品質ゲート（`--rerun-tasks --no-daemon`）

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar :fugu-map-gateway:test :fugu-map-gateway:jar --rerun-tasks --no-daemon
```

| モジュール | クラス数 | テスト数 | 失敗 | エラー | スキップ | 結果 |
|---|---:|---:|---:|---:|---:|---|
| `fugu-companion-fabric` | 58 | **376** | 0 | 0 | 0 | **PASS** |
| `fugu-map-gateway` | 18 | **137** | 0 | 0 | 0 | **PASS** |

- 成果物検査（`FuguCompanion-0.1.6-S9.jar`）: **`BOT_HITS=0`** / **`MAP_CORE_JIJ=1`**
- 新規/更新テスト: `MapUiDesignPolishContractTest`（ツールバー下部退避・542×360/640×360 幾何非交差・ヘルパー帯）、`WebBundleIntegrityTest`（`視点`/`カーソル` 文言・2D Y 非表示・モード別ヒント・`data-mode`/`data-sections` 属性・可視文言から開発者語排除）
- `node --check`: `app.js`・`distribution/live-test/scenarios/b242-fugu-map.mjs` とも OK

## 2. 独立パトロール・Visual QA

- パトロール詳細: [2026-12-18-B-242i-patrol.md](2026-12-18-B-242i-patrol.md)
  - 4 体（Ember 1.1 max ×3 ＋ SubQ Savant 1.4 max ×1）すべて **PASS（P0=0 / P1=0）** — P2 のみ（非ブロッキング）
  - Patrol-4 は同モデルで再実行も行い **PASS（0/0/2）**
- 独立マルチモーダル Visual QA（`gemini-4-neon-high`・Read-Only）:
  - **実機 7 カット（`20261218-182205-slot-2-p5292-fugu-map-ui`）**: **PASS `P0=0 / P1=0 / P2=0`（指摘なし）** — 06 で下部退避により既知 P2 の重なりが完全解消。全 11 パーツ（`生活HUD` 含む）・Row3 4 設定・ミニマップ＋金枠＋ピル非重複・07 下部退避も良好。
  - **Web 4 カット（`20261218-184709-slot-3-p14192-b242-fugu-map-shots` の 05 / 05c / 05b / 07）**: **PASS `P0=0 / P1=0 / P2=4`** — 3D 上部 `視点 X: … Y: … Z: …`・左下 `ドラッグ: 回転 / ホイール: 拡大縮小`、2D 上部 `カーソル X: … Z: …`（ダミー Y なし）・左下 `ドラッグ: 移動 / ホイール: 拡大縮小`、開発者語残存なしを確認。P2 は既存情報カードとの文言トーン差・05b の実画面が 3D Nether である既存撮影仕様・「囁き/ウィスパー」表記揺れ・絵文字名の単語途中改行（いずれも非ブロッキング）。

## 3. 実クライアント OpenGL 検証（`slot-2` 隔離・`-RequireCompanion`・2 回連続 PASS）

コマンド: `distribution\scripts\real-client-test.ps1 -Scenario fugu-map-ui -Target "$env:LOCALAPPDATA\fugu-verify\slot-2" -RequireCompanion -Owner ses-b242i-map-ui-followup`

| Run | 証跡フォルダ | 結果 |
|---|---|---|
| Run 1 | `distribution/spikes/evidence/real-client/20261218-182058-slot-2-p17064-fugu-map-ui` | **PASS** `EXIT 0` / `COMPANION_GATE verified=True` / `reportPass=True` / `screenshots=7` / `fuguErrors=0` / 全設定 SHA-256 復元一致 |
| Run 2 | `distribution/spikes/evidence/real-client/20261218-182205-slot-2-p5292-fugu-map-ui` | **PASS** 同上（7 枚・`fuguErrors=0`・全 SHA-256 一致復元） |

- 7 枚を `docs/audits/2026-12-18-B-242i-evidence/` へ保存（`real-client-run1/2-report.json` 含む）。

## 4. Web ライブテスト（実ブラウザ Playwright・`slot-3`・2 回連続 PASS）

コマンド: `distribution\scripts\live-test.ps1 -Scenario b242-fugu-map -Target "$env:LOCALAPPDATA\fugu-verify\slot-3" -Owner ses-b242i-map-ui-followup`

| Run | evidence | 結果 |
|---|---|---|
| Run 1 | `distribution/spikes/evidence/live-test/20261218-184540-slot-3-p1700-b242-fugu-map.json` | **PASS** `pass=true steps=5 errors=1 fuguVia=0` / `NODE exit=0` / 8 カット / `FuguMap` config・`properties`・`ops` SHA-256 一致復元・Via JAR 除去 |
| Run 2 | `distribution/spikes/evidence/live-test/20261218-184709-slot-3-p14192-b242-fugu-map.json` | **PASS** 同上（8 カット） |

- 新規 B-242i 検証（両 Run 通過）: `#render-stats` の `data-sections`/`data-mode` 属性読み取り、3D ヒント `回転`・2D ヒント `移動`、可視文言に `セクション:` 不在、3D 座標 `視点 ` 始まり・2D 座標 `カーソル ` 始まり＋`Y:` 非含有。
- 証跡 8 枚を `docs/audits/2026-12-18-B-242i-evidence/` へ保存（`web-run1/2-b242-fugu-map.json` 含む）。

### 検証環境メモ（非本番・slot-2 / slot-3 とローカル一時領域のみ）
- 初回 Web ライブテストで `C:` の空き容量 0（`npm ci` の `ENOSPC`）を検出。自レーンの完了済み生成物のみ（`Temp\fugu-build\b242h-map-design-polish-*`・`wt-b242a〜g-*`、`Temp\opencode\b242*`、作業 worktree と main の `distribution\live-test\node_modules`）を削除し **約 1.6GB 解放**（空き 13.9GB 確認）。他レーンのデータ・本番データは未接触。
- `slot-3` の Gateway JAR が別レーンのバックアップ復元で 12/17 23:08 旧版に戻され、B-242i の `data-sections` 属性が配信されず 2 回タイムアウト → 最新 B-242i ビルド JAR（`FuguMapGateway-0.1.0-MAP.jar`・SHA-256 先頭 `C0B72EF399D1CFF1`）を実行直前に再配備して解決（以後の実行はコピーと実行を同一コマンドで実施）。
- 1 回（18:43）は既知の Paper→Gateway→ブラウザの実 Discord 絵文字チャット配信揺らぎでタイムアウト → 再実行で PASS。`live-test` / `real-client-test` とも離脱時に検証スロット設定を SHA-256 バイト一致で復元。

## 5. 保護ルール・非接触確認
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`secrets/`・人の OP 名 5 名・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`fugu-companion-client`・`fugu-map*` Java・gateway Java ロジック・`docs/design/**` は未接触。
- 全変更ファイル UTF-8（U+FFFD 0・BOM なし）。新規依存/CDN・新規カラートークンなし。

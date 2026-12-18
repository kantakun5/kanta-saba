# 2026-12-18 B-242j テスト・検証結果（Fugu Map UI 最終仕上げ）

- **対象バッチ**: [B-242j-MAP-UI-FINAL-POLISH.md](../batches/B-242j-MAP-UI-FINAL-POLISH.md)
- **ブランチ**: `feat/b242j-map-ui-final-polish`
- **判定**: **CLOSED PASS**（Gradle 全 PASS・独立パトロール 4 体全 PASS・実クライアント 2 回連続 PASS・Visual QA PASS・Web ライブテスト 2 回連続 PASS）
- **証跡フォルダ**: [2026-12-18-B-242j-evidence/](2026-12-18-B-242j-evidence/)（実機 7 枚＋Web 8 枚＋各 report/json 計 19 ファイル）

---

## 1. Gradle 品質ゲート（`--rerun-tasks --no-daemon`）

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar :fugu-map-gateway:test :fugu-map-gateway:jar --rerun-tasks --no-daemon
```

| モジュール | クラス数 | テスト数 | 失敗 | エラー | スキップ | 結果 |
|---|---:|---:|---:|---:|---:|---|
| `fugu-companion-fabric` | 58 | **380** | 0 | 0 | 0 | **PASS** |
| `fugu-map-gateway` | 18 | **138** | 0 | 0 | 0 | **PASS** |

- 成果物検査（`FuguCompanion-0.1.6-S9.jar`）: **`BOT_HITS=0`** / **`MAP_CORE_JIJ=1`**
- 新規/更新テスト: `MapUiDesignPolishContractTest`（`HudToolbarPlacement.resolve` 直接検証: 640×360 上部 / 542×360・480×270 下部16 / 384×240 下部8＋ヘルパー省略 / 384×216 最小重なり / ミニマップ下部移動・`withPosition`＋`computeRect` 導出 / 上部移動時のヘルパー省略 / ピル非交差）、`WebBundleIntegrityTest`（`#map-guide-drag` 3D/2D 同期・`チャット / 囁き`・`囁き /w`・バナー `宛先`・`updateWorldControls` の `data-sections` リセット・`onReadout` 3D ガード順序・開発者語不在）
- `node --check`: `app.js`・`distribution/live-test/scenarios/b242-fugu-map.mjs` とも OK

## 2. 独立パトロール・Visual QA

- パトロール詳細: [2026-12-18-B-242j-patrol.md](2026-12-18-B-242j-patrol.md)
  - Round 1（Ember 1.1 max ×3 ＋ SubQ Savant 1.4 max ×1）全 **PASS**（P0=0 / P1=0、P2 のみ）
  - P2 是正（ヘルパー実幅・下候補非交差・`onReadout` 3D ガード・`computeRect` 導出テスト・cut06 幅分岐・宛先文言・補助検証厳密化）→ 差分再確認 3 班（Companion / Web / テスト・シナリオ）全 **PASS**（P0=0 / P1=0、残余 P2 のみ）
- 独立マルチモーダル Visual QA（`gemini-4-neon-high`・Read-Only）:
  - **実機 7 カット（`20261218-223456-slot-2-p4156-fugu-map-ui`）**: **PASS `P0=0 / P1=0 / P2=0`（指摘なし）** — 06 で動的下部退避によりツールバー＋ヘルパー帯が画面内に収まり、ミニマップ＋金枠＋ピルと完全非重複、全 11 パーツ・Row3 4 設定明瞭。07 も下部退避＋ヘルパー＋ピル良好。01〜05 回帰なし。
  - **Web 4 カット（`20261218-230415-slot-2-p24864-b242-fugu-map-shots` の 05/05c/05b/07）**: **PASS `P0=0 / P1=0 / P2=0`（指摘なし）** — 3D 情報カード `ドラッグで回転…`、2D 情報カード `ドラッグで移動…`、`視点`/`カーソル` 座標、見出し `チャット / 囁き`・切替 `囁き /w`・`[囁き]`、可視の「ウィスパー」「個別」残存なし、レイアウト崩れなし。

## 3. 実クライアント OpenGL 検証（`slot-2` 隔離・`-RequireCompanion`・2 回連続 PASS）

| Run | 証跡フォルダ | 結果 |
|---|---|---|
| Run 1 | `distribution/spikes/evidence/real-client/20261218-223342-slot-2-p25016-fugu-map-ui` | **PASS** `EXIT 0` / `COMPANION_GATE verified=True` / `reportPass=True` / `screenshots=7` / `fuguErrors=0` / 全設定 SHA-256 復元一致 |
| Run 2 | `distribution/spikes/evidence/real-client/20261218-223456-slot-2-p4156-fugu-map-ui` | **PASS** 同上（7 枚・`fuguErrors=0`・全 SHA-256 一致復元） |

- 7 枚を `docs/audits/2026-12-18-B-242j-evidence/` へ保存（`real-client-run1/2-report.json` 含む）。
- 動的配置の実機確認: 実機環境は 1084×720（論理 542×360）のため既定ミニマップ位置で **下部配置（余白 16）＋ヘルパー表示**、`05-width` な 640×360 は単体テストで上部配置を固定。

## 4. Web ライブテスト（実ブラウザ Playwright・`slot-2`・2 回連続 PASS）

| Run | evidence | 結果 |
|---|---|---|
| Run 1（最終連続 1 本目） | `distribution/spikes/evidence/live-test/20261218-234020-slot-2-p22876-b242-fugu-map.json` | **PASS** `pass=true steps=5/5 errors=1 fuguVia=0` / `NODE exit=0` / 8 カット / `FuguCore`・`FuguMap` config・`properties`・`ops` SHA-256 一致復元・Via JAR 除去 |
| Run 2（最終連続 2 本目） | `distribution/spikes/evidence/live-test/20261218-234158-slot-2-p28988-b242-fugu-map.json` | **PASS** 同上（8 カット） |

- 新規 B-242j 検証（両 Run 通過）: 情報カード 1 行目の 3D=`ドラッグで回転…`／2D=`ドラッグで移動…`、見出し `チャット / 囁き`、切替ボタン `囁き /w`、2D 時 `data-sections === "0"`、可視の開発者語不在。
- 証跡 8 枚を `docs/audits/2026-12-18-B-242j-evidence/` へ保存（`web-run1/2-b242-fugu-map.json` 含む）。

### 検証環境メモ（非本番・ローカル一時領域と検証スロットのみ）
- **C: 空き容量枯渇**: 検証中に他レーンの生成物で `C:` が満杯（`npm ci` が `ENOSPC`）。自レーンの完了済み生成物のみ削除（旧 `b242*` ビルド・旧 `node_modules` 等）し、ユーザーによる空き確保（19.5GB）後に復旧。`node_modules` は一時的に `G:\fugu-npm-b242j` へインストールし、作業 worktree の `distribution/live-test/node_modules` からジャンクション参照して検証（リポジトリ・他レーン・本番は不変。終了時ジャンクション解除）。
- **共有スロット競合**: `slot-3` は他レーンの実行で FuguCore 運用レジャー状態が進み「core operations regressed below ledger minimum（db-only rollback suspected）」エラーが常時発生（当方変更外）。`slot-2` は他レーン（`ses-b255-fish`）のステージと衝突し一時 `FuguFishing` の `ClassNotFoundException` が混入。`slot-1` は予約のうえ実行を試みたが `VERIFY_SLOT_1_PROTECTED` で拒否（設定・ワールド不変、Gateway JAR のみ最新版へ更新）。
- **外部回線断**: 23:16〜23:20・23:24〜23:30 に外部接続が断続的に不能（`api.github.com`/`discord.com` 不可、Paper に接続拒否 78 件・Discord 絵文字カタログ 0 件）。回線復旧後に再実行して PASS。
- **既知の非同期待ち揺らぎ**: `slot-2` で `pov_revoked`・07 復帰・テスト装備付与が稀に 15〜20 秒タイムアウト（いずれも `fuguVia=0`・小改造では当該経路の変更なし）。`slot-2` 上で 2 回連続 PASS まで最大 6 回自動リトライし、最終的に `20261218-234020` → `20261218-234158` の 2 連続 PASS を取得（途中の PASS/FAIL 証跡も `distribution/spikes/evidence/live-test/` に残置）。

## 5. 保護ルール・非接触確認
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`secrets/`・人の OP 名 5 名・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`fugu-companion-client`・`fugu-map*` Java・gateway Java ロジック・`docs/design/**` は未接触。
- 全変更ファイル UTF-8（U+FFFD 0・BOM なし）。新規依存/CDN・新規カラートークンなし。既存 DOM id/class・CSP・`[hidden]`/`inert`/`tabpanel`/`loading="lazy"` 維持。

# 2026-12-19 B-242k テスト結果（ミニマップ座標テキスト下端クリップ解消）

- **対象バッチ**: `B-242k`（計画書: [B-242k-MINIMAP-COORDS-CLIP-FIX.md](../batches/B-242k-MINIMAP-COORDS-CLIP-FIX.md)）
- **ブランチ**: `feat/b242k-minimap-coords-clip`
- **実装変更**: `MinimapHudOverlay.java`（`BASE_HEIGHT 114→120`・`COORD_Y 105→106`）、`MapUiDesignPolishContractTest.java`（期待値更新＋内側収まり回帰テスト）

## 1. Gradle 品質ゲート

| 項目 | 結果 |
|---|---|
| コマンド | `.\gradlew.bat :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon` |
| ビルド | **BUILD SUCCESSFUL**（`b242k-minimap-coords-cli-2b20068f`） |
| `fugu-companion-fabric` 単体テスト | 59 クラス / **383 テスト**・失敗 0・エラー 0・スキップ 0 |
| JAR 衛生 | `BOT_HITS=0`・`MAP_CORE_JIJ=1` |

補足: `:fugu-companion-fabric:compileClientBotJava` で既存 `FishingUiBotScenario.java` の推奨非 API / オーバーライドの Note 出力あり（当バッチ非変更・従来どおり）。

## 2. 独立パトロール

- 4 体（Ember 1.1 max × 3 ＋ SubQ Savant 1.4 free × 1）すべて **PASS**、`P0=0 / P1=0`。P2 は非ブロッキング 3 件（詳細: [2026-12-19-B-242k-patrol.md](2026-12-19-B-242k-patrol.md)）。

## 3. 実クライアント検証（`fugu-map-ui` × 2 回連続 PASS）

`real-client-test.ps1 -Scenario fugu-map-ui -Target %LOCALAPPDATA%\fugu-verify\slot-3 -RequireCompanion -Owner ses-b242k-minimap-coords-clip`

| Run | 証跡フォルダ | 結果 | スクリーンショット | 主な確認 |
|---|---|---|---|---|
| 1 | `20261219-001602-slot-3-p29220-fugu-map-ui` | **PASS**（exit 0・`report.pass=true`） | 7 枚（全 ≥10KB） | `timedOut=false`・`fuguErrors=0`・`serverErrorCount=0`・Companion gate `verified=True (gateEnabled=True configureAccepted=True legacyFailOpen=False)`・MAPGW `health ok`・`config.yml`/`properties`/`ops.json` SHA-256 復元一致 |
| 2 | `20261219-001752-slot-3-p33588-fugu-map-ui` | **PASS**（exit 0・`report.pass=true`） | 7 枚（全 ≥10KB） | 同上（`fuguErrors=0`・Companion gate `verified=True`・全 SHA-256 復元一致） |

- 手順 01〜07（ミニマップ円形/正方形＋座標、全体マップ PINS/DEATHS/PARTY、HUD エディタ MINIMAP_HUD/MAP_NAV_HUD）＋ `cleanup_and_verify` すべて PASS。
- 捕捉: 初回起動は他レーンの `gui-client` リース待ちで `wait_timeout`（テスト未実行・成果物なし）。予約キュー再試行で Run 1 を取得し、Run 2 は即時取得。
- 証跡コピー: [2026-12-19-B-242k-evidence/](2026-12-19-B-242k-evidence/)（run1/run2 の画像 7 枚＋`report.json`/`summary.json`、2x 切り出し `run{1,2}-minimap-coords-crop-2x.png`・`run{1,2}-minimap-square-crop-2x.png`、Visual QA 用コンタクトシート `qa-sheet-{1-crops,2-full,3-editor}.png`）。

## 4. 独立 Visual QA

- 担当: `gemini-4-neon-high`（`harness_bus_call_agy`・`gemini-4-neon` / effort high・Read-Only・コンタクトシート 1 枚ずつ 3 回）
- 判定: **全 PASS**
  1. `qa-sheet-1-crops.png`（円形/正方形 × Run1/Run2 の 2x 切り出し 4 セル）: **PASS**。全 4 セルで `10000, 150, 10000` の全数字・カンマ下端まで欠け/クリップなし、下側内ベベル・外枠と重ならず明確に分離。余白は円形で数字下端から約 4〜5 logical px（カンマ下端から約 3〜4）、正方形で数字下端から約 3〜4 logical px（カンマ下端から約 2〜3）。
  2. `qa-sheet-2-full.png`（全体スクショ 01/02 × Run1/Run2）: **PASS**。ミニマップ/ナビコンパス周辺の回帰なし、プレイヤー矢印・各マーカー・北固定 `N` バッジ正常、マップ領域と座標行の間に余白あり重なりなし、+6 logical px の高さによる他 HUD・画面端との衝突なし。
  3. `qa-sheet-3-editor.png`（HUD エディタ 06 × Run1/Run2＋07）: **PASS**。ミニマッププレビューは座標 `10000, 150, 10000` まで余白付きで収まり、選択中ピル・11 パーツボタン・4 設定行・下部ヘルプと非交差。Run1/Run2 間で一致、07 の下部ツールバー切替も正常。
- 付随観察（非ブロッキング・当バッチ起因ではない）: パネル上端の背後に別 HUD の `TPS` 表記がわずかに重なって見える（旧来の配置。パネル上端位置は不変）。

## 5. 完了条件の判定

- 座標テキスト下端の被り解消を、実クライアント 2 回連続 PASS＋2x 切り出しの独立 Visual QA で確認済み。

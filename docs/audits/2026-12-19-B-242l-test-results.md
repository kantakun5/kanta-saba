# 2026-12-19 B-242l テスト結果（ミニマップ座標 大桁溢れ時 2 段表示・B-1）

- **対象バッチ**: `B-242l`（計画書: [B-242l-MINIMAP-COORDS-OVERFLOW-TWOLINE.md](../batches/B-242l-MINIMAP-COORDS-OVERFLOW-TWOLINE.md)）
- **ブランチ**: `feat/b242l-minimap-coords-twoline`
- **実装変更**: `MinimapHudOverlay.java`（段組み純粋関数 `resolveCoordLayout`・`TWO_LINE_HEIGHT=128`・`COORD_Y_LINE2=115`・`measureBaseSize(Minecraft)`・2段描画）、`CombatHudLayoutScreen.java`（`minimapPreviewRect()` の動的高さ）、`MapUiBotScenario.java`（Cut 08 遠方テレポート＋常用アリーナ帰還）、`MapUiDesignPolishContractTest.java`（境界・回帰テスト）

## 1. Gradle 品質ゲート

| 項目 | 結果 |
|---|---|
| コマンド | `.\gradlew.bat :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon` |
| ビルド | **BUILD SUCCESSFUL**（`b242l-minimap-coords-two-c48aedab`・Patrol-2 P1 修正後の最終状態でも再実行 PASS） |
| `fugu-companion-fabric` 単体テスト | **64 クラス / 412 テスト**・失敗 0・エラー 0・スキップ 0 |
| JAR 衛生 | `BOT_HITS=0`・`MAP_CORE_JIJ=1`（Cut 08 の clientBot コードは JAR 非同梱） |

補足: `:fugu-companion-fabric:compileClientBotJava` で既存 `FishingUiBotScenario.java` の推奨非 API / オーバーライド Note あり（当バッチ非変更・従来どおり）。

### 最新 main 取り込み後（120 コミット統合・競合 0）

- 実クライアント待機中に main が 120 コミット進んだため、`git merge main` で取り込み（競合 0、当バッチ変更 4 ファイルと main 変更の重複なし）。マージ後 `:fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon` を再実行 → **BUILD SUCCESSFUL、67 クラス / 443 テスト PASS、`BOT_HITS=0`・`MAP_CORE_JIJ=1`**。
- 注意（当バッチ非変更・main 既存）: 取り込み直後、main 側 B-239 で追加された `B239FabricContractSourceTest.networkingChannelsAndRegistrationAreWired` が、`OnboardingNetworking.java` の改行が Windows の `core.autocrlf=true` で CRLF チェックアウトされたことにより「`\n` 固定のソース文字列一致」で 1 件失敗した。当該ファイルは当バッチ非接触で、作業ツリーの当該ファイルのみ LF に戻して再実行すると全 443 テスト PASS（その後作業ツリー変更は破棄し、追跡差分なし）。main 側の既存テスト/環境依存として記録する。

## 2. 独立パトロール

- 4 体（Ember 1.1 max × 3 ＋ SubQ Savant 1.4 free × 1）＋ Patrol-2 差分再確認。初回 Patrol-2 が **P1 1 件**（Cut 08 撮影後に遠方座標のまま切断すると次回実行で落下・死亡し 2 連検証を壊す恐れ）を検出 → 常用アリーナ帰還フェーズ（`CUT08_RETURN_*`）＋`bestEffortCleanup` の tp＋可視設定の明示検証を追加し、再確認 **PASS（0/0/0）**。
- 最終: 全班 **PASS・P0=0 / P1=0**（P2 は非ブロッキングのみ）。詳細: [2026-12-19-B-242l-patrol.md](2026-12-19-B-242l-patrol.md)

## 3. 実クライアント検証（`fugu-map-ui` × 2 回連続 PASS・8 カット）

`real-client-test.ps1 -Scenario fugu-map-ui -Target %LOCALAPPDATA%\fugu-verify\slot-3 -RequireCompanion -Owner ses_d9333b93cffeoTxmPhc5ww21L7`

| Run | 証跡フォルダ | 結果 | スクリーンショット | 主な確認 |
|---|---|---|---|---|
| 1 | `20261219-045415-slot-3-p1292-fugu-map-ui` | **PASS**（exit 0・`report.pass=true`） | 8 枚（全 ≥10KB） | `timedOut=false`・`fuguErrors=0`・`serverFuguErrorCount=0`・Companion gate `verified=True (gateEnabled=True configureAccepted=True legacyFailOpen=False)`・MAPGW health ok・`config.yml`/`properties`/`ops.json` SHA-256 復元一致 |
| 2 | `20261219-045513-slot-3-p22352-fugu-map-ui` | **PASS**（exit 0・`report.pass=true`） | 8 枚（全 ≥10KB） | 同上（`fuguErrors=0`・Companion gate `verified=True`・全 SHA-256 復元一致） |

- 手順 01〜07（既存）＋ **08 `08_minimap_coords_overflow_twoline`**＋`cleanup_and_verify` すべて PASS。08 の記録: `Far coords B-1 two-line minimap coords at tp (-12345678,150,-12345678), actual x=-12345678 y=143 z=-12345678`（撮影時の画面表示は `Y 144`、B-1 の 8 桁負×2 で最長級 100px ケース）。
- **帰還処理の安定性**: Run 1 撮影後に `CUT08_RETURN_*` で常用アリーナ `(10000.5, 150, 10000.5)` へ戻してから終了し、直後の Run 2 がログイン直後の落下・死亡・画面停滞なしで通常どおり 8 カット完走（`04:54:13`→Run1 完了 `04:55:08`、Run2 `04:55:11`→完了 `04:56:02`）。
- 捕捉: 他レーンの長時間リース・予約により待機が発生したため、`slot-3`+`gui-client` の将来枠を一時予約（`res-620d038ef597` 等）して待機していたが、04:54 時点で両リソースが早期に空いたため予約を使わず即時 2 連実行し、未使用予約 4 件はすべてキャンセル済み。
- 証跡コピー: [2026-12-19-B-242l-evidence/](2026-12-19-B-242l-evidence/)（run1/run2 の画像 8 枚＋`report.json`/`summary.json`、2x 切り出し `run{1,2}-minimap-twoline-crop-2x.png`、Visual QA 用コンタクトシート `qa-sheet-{1-overflow,2-full,3-editor}.png`）。

## 4. 独立 Visual QA

- 担当: `gemini-4-neon-high`（`harness_bus_call_agy`・`gemini-4-neon` / effort high・Read-Only・コンタクトシート 1 枚ずつ 3 回）
- 判定: **全 PASS**
  1. `qa-sheet-1-overflow.png`（Run1/Run2 の 08 2x 切り出し 2 セル）: **PASS**。両 Run とも 1行目 `X -12345678`・2行目 `Z -12345678  Y 144` の全桁が鮮明、省略記号 `/` パネル左右・下端での見切れ・下ベベルや円枠との重なりなし。X と Z の開始 x が揃った左揃え、2 行目基準で左右の内側ベベルからの余白は各 3〜4 論理 px 程度で中央寄せ。行間は約 2〜3 論理 px、2 行目下端から下部内側ベベルまで約 3 論理 px。2 段座標表示自体の欠陥なし。
  2. `qa-sheet-2-full.png`（01 円形/02 正方形＋北固定 × Run1/Run2）: **PASS**。全 4 枚で `10000, 150, 10000` が従来どおり 1 行・水平中央・枠内余白付き、2 行化やパネル縦伸びの退行なし。ミニマップ枠・プレイヤー矢印・マーカー・`N` バッジ・ナビコンパス（`N`・`21m`）正常、画面端・他 HUD との重なりなし。Run1/Run2 で一致。
  3. `qa-sheet-3-editor.png`（06 `MINIMAP_HUD` / 07 `MAP_NAV_HUD` × Run1/Run2）: **PASS**。全 4 枚でプレビュー座標 `10000, 150, 10000` が 1 行で枠内に収まり、選択枠・ピル・11 パーツボタン・拡縮/透過/整列・ヘルプ文言と非交差。Run1/Run2 一致、通常座標でのエディタ回帰なし。
- 付随観察（非ブロッキング・当バッチ起因ではない）: パネル右上ベベル付近に別 HUD の TPS 表記がわずかに重なる（従来から）。08 撮影時にテレポートのチャット通知が表示されるが座標行の視認性には影響なし。遠方でチャンク未読込のため 08 の地図ウェルは暗色（座標 2 段表示の検証は成立）。

## 5. 完了条件の判定

- 通常 1 行維持と溢れ時 B-1 2 段（X→Z→Y・左揃え・高さ 128）を、実クライアント 2 回連続 PASS（8 カット）＋2x 切り出しの独立 Visual QA で確認済み。
- 2 回連続 PASS は 1 回目の帰還処理後に 2 回目が落下・死亡なく完走したことを含め確認済み。

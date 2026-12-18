# B-242l: ミニマップ HUD 座標の大桁オーバーフロー時 2 段表示（B-1 レイアウト）

- **作成日**: 2026-12-19
- **状態**: `CLOSED PASS`
- **親計画書**: [B-242-FUGU-MAP-UNIFIED-SYSTEM.md](B-242-FUGU-MAP-UNIFIED-SYSTEM.md)
- **関連計画書**: [B-242j-MAP-UI-FINAL-POLISH.md](B-242j-MAP-UI-FINAL-POLISH.md) / [B-242k-MINIMAP-COORDS-CLIP-FIX.md](B-242k-MINIMAP-COORDS-CLIP-FIX.md)
- **ブランチ / Worktree**: `feat/b242l-minimap-coords-twoline` / `779a04/b242l-minimap-coords-twoline`
- **レーン ID**: `ses_d9333b93cffeoTxmPhc5ww21L7`
- **対象モジュール**: `fugu-companion-fabric`, `docs`
- **非接触対象**: 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`docs/design/**`・`fugu-companion-client`・`fugu-map*`・`fugu-map-gateway`・`distribution/scripts/**`・`secrets/`・人の OP 名 5 名

---

## 1. 背景・ユーザー承認済み仕様

B-242k で座標行の下端クリップは解消したが、桁が増えると `trim()` が文字列全体の末尾を `…` に切り詰め、Z が読めなくなる（`1,234,567` の 7 桁以上で発生）。ユーザー要望「ここなんとかしたい」に対し以下が確定した:

- **採用案: B 案ベース + 通常 1 段 / 溢れ時 2 段 + 2 段時は Y と Z を入れかえた読み順（X→Z→Y）**
- 2 段時の 1 段目 `X <x>` / 2 段目 `Z <z>  Y <y>` の **B-1 レイアウト**を採用（画像モックで承認済み）。
  - 理由: 文字どおり 1 段目 `X ... Z ...` / 2 段目 `Y` は、2 段が必要になる最大ケースで 1 段目が 136px（上限 102px）となり収まらないため。B-1 は最長でも 100px（`Z -30000000  Y 150`）でフル精度を維持し、読み順を X→Z→Y にできる。
- 通常時は現行の 1 行 `%d, %d, %d`（`10000, 150, 10000`）を維持し、高さ 120 のまま。
- 溢れた時のみ 2 段に切り替え、パネル高さを **128**（+8px）へ自動拡張。

### 確定仕様
1. 幅上限: `BASE_WIDTH - 10 = 102px`（現行 1 行と同じ）。
2. **段組み決定（純粋関数）**: `resolveCoordLayout(x, y, z, widthMeasurer)` 形式（パッケージ-private・ユニットテスト可能）。
   - 1行 `x + ", " + y + ", " + z` の幅が 102px 以下 → 1 行、高さ `120`。
   - 溢れる場合、**B-1**: 1段目 `"X " + x` / 2段目 `"Z " + z + "  Y " + y` の両方が 102px 以下 → 2 行、高さ `128`。
   - B-1 が入らない場合、**B-2 フォールバック**: 1段目 `"X " + x + "  Y " + y` / 2段目 `"Z " + z` が両方 102px 以下 → 2 行、高さ `128`。
   - どちらも入らない異常値（例: 32bit 限界値の Y/Z 同時巨大）→ B-1 の行を返し、描画時に既存 `trim()` で行単位の 102px 切り詰め（高さ 128 維持）。
3. **描画**:
   - 1 行時は現行と同一（中央寄せ、`COORD_Y=106`、`trim` 102px、`TEXT_PRIMARY`、影なし、op 適用）。
   - 2 行時: 1段目 `COORD_Y=106`、2段目 `COORD_Y_LINE2=115`（行間 1px）。各軸ラベル付き、ブロック幅 = 表示後 2 行の最大幅、`blockX = (BASE_WIDTH - maxWidth) / 2` で**左揃え**（X と Z の先頭位置を揃える）。
   - 2 行目の 8px テキスト（115..122）は高さ 128 の内側ベベル（`128-3=125` 以降）に余裕で収まる（`115 + 8 <= 128 - 3 - 1`）。
   - `drawPanelWithOpacity` の高さも段組みに応じて 120/128 を切り替える（不透明・半透明両経路）。
4. **レイアウト連動**:
   - `BASE_WIDTH=112` / `BASE_HEIGHT=120`（1 行時高さ）は維持。新定数 `TWO_LINE_HEIGHT=128`、`COORD_Y_LINE2=115`。
   - `measureBaseSize()`（引数なし）は従来どおり `{112, 120}` を返す（NormalTabHudRenderer / 既存契約テスト互換）。
   - 新規 `measureBaseSize(Minecraft client)`: 現在のプレイヤー座標とフォント幅から段組みを判定した `{112, 120|128}` を返す（`client == null` や font なしは 120）。
   - `extractRenderState`（ライブ HUD）は `measureBaseSize(client)` の高さで `CombatHudLayout.computeRect` を計算 → 下端固定配置でも画面外に切れない。パネル描画前に内部でも同じ段組み判定を共有し `renderAt` のパネル高を決定。
   - `CombatHudLayoutScreen.minimapPreviewRect()` は `MinimapHudOverlay.measureBaseSize(minecraft)` の高さで `computeRect` → HUD エディタのプレビュー枠・`HudToolbarPlacement` のツールバー配置が 2 段時も一致。
   - `NormalTabHudRenderer.resolveMinimapReservedRight` は既存の `MinimapHudOverlay.measureBaseSize()` 呼び出しを維持（予約幅は x と幅のみ依存、影響なし）。
5. **実クライアント検証用シナリオ**（テスト専用 `clientBot` ソース・JAR 非同梱）:
   - `MapUiBotScenario` に Cut 08 を追加: HUD エディタを閉じ、OP 権限で `/tp <bot> -12345678 150 -12345678 0 0` を実行し、プレイヤー座標が移動先付近へ反映されたのを確認後に `08-minimap-coords-overflow-twoline.png` を撮影（`EXPECTED_SHOTS` 7→8）。
     - **前提: `real-client-test.ps1` の既定 OP 付与が必要（`-NoAutoOp` では Cut 08 の tp が実行できず不可）。撮影前に `MapClientSettings` を明示設定（CIRCLE / PLAYER_FOLLOW / AUTO / MEDIUM / 表示）して検証し、ショット時にミニマップ表示が無効なら FAIL とする。**
     - **撮影後は常用アリーナ `(10000.5, 150, 10000.5)` へ tp で戻し（`CUT08_RETURN_PREPARE` / `CUT08_RETURN_WAIT`）、到達を確認して 10 tick 落ち着かせてから終了する。失敗経路（`bestEffortCleanup`）でも同 tp を best-effort 送信し、bot の保存位置を遠方に残さない（次回ログイン直後の落下・死亡による 2 回連続検証の破壊を防ぐ）。**
   - 目的: 2 段 B-1 の実機スクリーンショット証拠（最長級の負 8 桁×2 で `X -12345678` / `Z -12345678  Y <y>`、幅 100px）を取得。
6. **非ゴール**: コンパクト表記（`M`/`k`）、フルマップ画面（`FuguMapScreen`）の変更、Web、地図サイズ・ベゼル・マーカー・トースト・ナビ HUD、MapClientSettings 4 設定、プロトコル/サーバー、新規色トークン・依存。

---

## 2. 変更対象ファイル

- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/map/MinimapHudOverlay.java`
- `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/CombatHudLayoutScreen.java`（`minimapPreviewRect()` の高さ取得のみ）
- `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/client/map/MapUiDesignPolishContractTest.java`
- `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/MapUiBotScenario.java`
- 監査・計画書（`docs/batches/`・`docs/audits/`）

---

## 3. 手順

1. 本計画書作成（worktree 上）。
2. 実装（Ember 1 体）: 上記 4 ファイル。
3. Gradle 品質ゲート: `:fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon`、`BOT_HITS=0`・`MAP_CORE_JIJ=1`。
4. 独立パトロール 4 体（Ember 1.1 max ×3 ＋ SubQ Savant 1.4 free ×1・Read-Only）— 変更 4 ファイル＋計画書の限定範囲。P0/P1=0 を確認。
5. 実クライアント検証（`slot-2` 優先・`-RequireCompanion`）`fugu-map-ui` を **2 回連続 PASS**（8 カット・`fuguErrors=0`、OP 前提。1 回目は撮影後に常用アリーナへ戻ること、2 回目は遠方残置によるログイン直後の落下・死亡がなく戻し処理が安定していることを含めて確認）＋独立 Visual QA（`gemini-4-neon-high`）で 08 ショットの 2 段表示・余白・1 段時回帰なしを確認。Web 非変更のため Web ライブテストは実施しない。
6. 監査ログ `docs/audits/2026-12-19-B-242l-*.md`・計画書 `CLOSED PASS`・`merge` リースで `main` 統合・`lane-done`・worktree 削除。

---

## 4. 完了条件

- [x] 通常時は現行 1 行（`10000, 150, 10000`）・高さ 120 のまま
- [x] 102px 溢れ時に B-1 2 段（`X <x>` / `Z <z>  Y <y>`）・高さ 128・左揃え中央配置で表示
- [x] B-1 が入らない場合は B-2（`X <x>  Y <y>` / `Z <z>`）へフォールバック、最終的に行単位 `trim` で必ず 102px 内
- [x] ライブ HUD・HUD エディタプレビューとも 2 段時の高さ 128 を配置計算に反映（下端固定でも切れない）
- [x] 契約テスト更新＋純粋関数の境界テスト（102px ちょうど / 7 桁 / 負 8 桁 / B-2 フォールバック / 最終フォールバック）追加、`fugu-companion-fabric` 単体テスト全 PASS
- [x] `BOT_HITS=0`・`MAP_CORE_JIJ=1`・JAR ビルド成功
- [x] 独立パトロール 4 体全 PASS（P0=0/P1=0）
- [x] 実クライアント `fugu-map-ui` 2 回連続 PASS（8 カット・`fuguErrors=0`・08 に 2 段表示。撮影後に常用アリーナ `(10000.5, 150, 10000.5)` へ戻してから終了し、2 回目開始時に遠方残置による落下・死亡がないこと＝戻し処理の安定性を含む）
- [x] 独立 Visual QA PASS（08 が B-1 2 段で枠内・下端余白あり、01/02 の 1 段回帰なし、06/07 エディタ回帰なし）
- [x] 監査ログ・計画書 `CLOSED PASS`・`main` 統合・片付け・非接触確認

---

## 5. 実施結果（2026-12-19）

- **実装**: `MinimapHudOverlay`（`TWO_LINE_HEIGHT=128`・`COORD_Y_LINE2=115`・純粋関数 `resolveCoordLayout`・`measureBaseSize(Minecraft)`・2段描画/動的パネル高）、`CombatHudLayoutScreen`（`minimapPreviewRect()` の動的高さ）、`MapUiDesignPolishContractTest`（境界・回帰テスト、28→32 テスト）、`MapUiBotScenario`（Cut 08 ＋ `CUT08_RETURN_*` 常用アリーナ帰還、`EXPECTED_SHOTS=8`）。
- **Gradle**: `:fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon` → BUILD SUCCESSFUL（取り込み前 64 クラス / 412 テスト PASS、最新 main 120 コミット取り込み後 **67 クラス / 443 テスト PASS**）、`BOT_HITS=0`・`MAP_CORE_JIJ=1`。最新 main 取り込みは競合 0・当バッチ変更との重複なし（詳細と main 既存の CRLF 環境依存 1 件はテスト結果参照）。
- **独立パトロール**: 4 体（Ember 1.1 max ×3 ＋ SubQ Savant 1.4 free ×1）＋ Patrol-2 差分再確認。初回 Patrol-2 の P1（撮影後遠方残置による次回ログイン落下リスク）を `CUT08_RETURN_*`＋`bestEffortCleanup` tp で修正し再確認 PASS、最終 **全 PASS（P0=0 / P1=0）**。[2026-12-19-B-242l-patrol.md](../audits/2026-12-19-B-242l-patrol.md)
- **実クライアント検証（`slot-3`・`-RequireCompanion`・OP 前提）**: `fugu-map-ui` 2 回連続 PASS — `20261219-045415-slot-3-p1292-fugu-map-ui` / `20261219-045513-slot-3-p22352-fugu-map-ui`（各 8 カット・`fuguErrors=0`・手順 01〜08 PASS・Companion gate / 設定類 SHA-256 復元一致）。Run1 からアリーナ帰還後に Run2 が落下・死亡なく完走。未使用の一時予約 4 件はキャンセル済み。
- **独立 Visual QA**: `gemini-4-neon-high` 3 シートすべて **PASS**。
  - 08 2x 切り出し: 両 Run で `X -12345678` / `Z -12345678  Y 144` の全桁鮮明・省略記号なし・ベベル/円枠と非重複、X/Z 左揃え、左右余白 3〜4 論理 px、行間 2〜3 論理 px、下端余白 約 3 論理 px。
  - 01/02: 通常 1 行 `10000, 150, 10000` 中央寄せ維持、ミニマップ・ナビコンパス回帰なし、Run 間一致。
  - 06/07: HUD エディタプレビュー 1 行収まり、選択枠・ピル・11 パーツボタン・ツールバー・ヘルプと非交差、Run 間一致。
- **証跡**: [2026-12-19-B-242l-test-results.md](../audits/2026-12-19-B-242l-test-results.md)・[2026-12-19-B-242l-evidence/](../audits/2026-12-19-B-242l-evidence/)。
- **非接触**: 本番パス・`pins.json`・`secrets/`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`docs/design/**`・他モジュール・`distribution/scripts/**` 変更なし。

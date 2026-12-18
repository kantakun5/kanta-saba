# B-242k: ミニマップ HUD 座標テキストの下端クリップ解消

- **作成日**: 2026-12-18
- **状態**: `CLOSED PASS`
- **親計画書**: [B-242-FUGU-MAP-UNIFIED-SYSTEM.md](B-242-FUGU-MAP-UNIFIED-SYSTEM.md)
- **関連計画書**: [B-242c-MAP-COMPANION-MINIMAP-HUD.md](B-242c-MAP-COMPANION-MINIMAP-HUD.md) / [B-242h-MAP-UI-DESIGN-POLISH.md](B-242h-MAP-UI-DESIGN-POLISH.md) / [B-242i-MAP-UI-POLISH-FOLLOWUP.md](B-242i-MAP-UI-POLISH-FOLLOWUP.md) / [B-242j-MAP-UI-FINAL-POLISH.md](B-242j-MAP-UI-FINAL-POLISH.md)
- **ブランチ / Worktree**: `feat/b242k-minimap-coords-clip` / `wt-b242k-minimap-coords-clip`（`779a04/b242k-minimap-coords-clip`）
- **レーン ID**: `ses-b242k-minimap-coords-clip`
- **対象モジュール**: `fugu-companion-fabric`, `docs`
- **非接触対象**: 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`docs/design/**`・`fugu-companion-client`・`fugu-map*`・`fugu-map-gateway`・`secrets/`・人の OP 名 5 名

---

## 1. 背景・ゴール

ユーザー目視（B-242j 実機スクショのミニマップ HUD）で「**座標の数字の下部がちょっと被って見づらい**」との指摘。

- 原因: `MinimapHudOverlay` のパネルは枠・ベベルに上下左右 3px を使う（`drawPanelWithOpacity` の内側描画は `y+3 .. y+h-3`）。`BASE_HEIGHT=114`、`MAP_Y=4`、`MAP_SIZE=100`（地図下端 104）、`COORD_Y=105` で、座標テキスト（8px 高）の下端が 113 となり、内側下端 `114-3=111` を 2px 超過して下ベベル／枠に重なっている。
- **ゴール**: 座標テキストをパネル内側に余白付きで完全表示し、下端の被り・見切れを解消する。ミニマップの地図・ベゼル・北バッジ・トースト・マーカー・HUD エディタ連動（`measureBaseSize`/`BASE_HEIGHT` 参照）の挙動は維持する。

### 実装仕様（確定）
1. `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/map/MinimapHudOverlay.java`:
   - `BASE_HEIGHT` を **114 → 120**（+6px）。
   - `COORD_Y` を **105 → 106**（地図下端 104 の 2px 下、テキスト 8px は 106..113、内側下端 117 まで 3px の余白）。
   - `MAP_X/MAP_Y/MAP_SIZE` は不変（地図サイズ・円形ベゼル・上部余白は維持）。トースト位置も不変（地図内）。
2. **テスト追随** `fugu-companion-fabric/src/test/java/dev/fugu/companion/fabric/client/map/MapUiDesignPolishContractTest.java`:
   - 旧 114 / 105 前提のアサーション・コメントを 120 / 106 に更新（`BASE_HEIGHT` 定数、`measureBaseSize`、プレビュー矩形 `computeRect` 期待値など全箇所）。
   - 回帰防止として「座標テキストがパネル内側（3px ベベル内）に収まる」ことを明示的に固定: `COORD_Y > MAP_Y + MAP_SIZE` かつ `COORD_Y + 8 <= BASE_HEIGHT - 3 - 1`（余白 ≥1px、実値では 120-4=116 に対し 114 で 2px 余裕）。加えて `BASE_HEIGHT == 120`・`COORD_Y == 106`・`measureBaseSize() == {112,120}` を検証。
   - 既存の `CombatHudLayout.computeRect` 幾何テストの期待 y / Docking 判定は新 BASE_HEIGHT(120) で再計算して固定（設定経由の導出は維持）。
3. **非ゴール**: 文字サイズ・文言・座標フォーマット（`X, Y, Z`）変更、地図サイズ変更、他 HUD パーツ、Web マップ、プロトコル/サーバー、色トークン追加。
4. 実装は `opencode-go/muse-ember-1.1#max` へ委譲し、独立パトロール・検証は別担当（自己検証禁止）。

---

## 2. ロックした判断

- 変更は `MinimapHudOverlay.java` の定数 2 値と `MapUiDesignPolishContractTest.java` の期待値/追加検証のみ（必要ならコメント）。
- `BASE_HEIGHT 120`・`COORD_Y 106` を確定値とする（ユーザー指摘の「下部被り」を余白付きで解消する最小変更。地図 100px は不変なので見た目は縦に 6px 伸びるのみ）。
- 既存 DOM/描画契約・非ネオン（`McUiPalette` 既存トークン）・HUD エディタの動的配置ロジック（`HudToolbarPlacement`）は不変。

---

## 3. 手順

1. 本計画書作成（worktree 上）。
2. 実装（Ember 1 体）: 上記 2 ファイルのみ変更。
3. Gradle 品質ゲート: `:fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon`、`BOT_HITS=0`・`MAP_CORE_JIJ=1`。
4. 独立パトロール 4 体（Ember 1.1 max ×3 ＋ SubQ Savant 1.4 free ×1・Read-Only）— 変更 2 ファイル＋計画書の限定範囲。P0/P1=0 を確認。
5. 実クライアント検証（`slot-2`/`slot-3`・`-RequireCompanion`）`fugu-map-ui` を **2 回連続 PASS**＋独立 Visual QA（`gemini-4-neon-high`）でミニマップ座標の下端クリップ解消を目視確認。Web は非変更のため Web ライブテストは実施しない（触ったモジュールの検証ゲートに従う）。
6. 監査ログ `docs/audits/2026-12-19-B-242k-*.md`・計画書 `CLOSED PASS`・`merge` リースで `main` 統合・`lane-done`・worktree 削除。

---

## 4. 完了条件

- [x] `MinimapHudOverlay`: `BASE_HEIGHT=120`・`COORD_Y=106`（地図 100px・円形ベゼル等不変）
- [x] 契約テスト更新＋「座標テキストが 3px ベベル内に余白付きで収まる」回帰テスト追加、`fugu-companion-fabric` 単体テスト全 PASS
- [x] `BOT_HITS=0`・`MAP_CORE_JIJ=1`・JAR ビルド成功
- [x] 独立パトロール 4 体全 PASS（P0=0/P1=0）
- [x] 実クライアント `fugu-map-ui` 2 回連続 PASS（7 カット・`fuguErrors=0`）
- [x] 独立 Visual QA PASS（ミニマップ座標の数字が下端まで明瞭・被りなし）
- [x] 監査ログ・計画書 `CLOSED PASS`・`main` 統合・片付け・非接触確認

---

## 5. 実施結果（2026-12-19）

- **実装**: `MinimapHudOverlay.java`（`BASE_HEIGHT 114→120`・`COORD_Y 105→106`）、`MapUiDesignPolishContractTest.java`（120/106 期待値更新・内側収まり回帰テスト・`computeRect` 再計算: 下部移動 `y=233`、ツールバー直下 `yRatio=0.466`/`preview.y=112`）。旧 114/105 前提の残存なし。
- **Gradle**: `:fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon` → BUILD SUCCESSFUL、59 クラス / 383 テスト PASS、`BOT_HITS=0`・`MAP_CORE_JIJ=1`。
- **独立パトロール**: 4 体（Ember 1.1 max ×3 ＋ SubQ Savant 1.4 free ×1）全 PASS、P0=0 / P1=0（P2 非ブロッキング 3 件）。[2026-12-19-B-242k-patrol.md](../audits/2026-12-19-B-242k-patrol.md)
- **実クライアント検証（`slot-3`・`-RequireCompanion`）**: `fugu-map-ui` 2 回連続 PASS — `20261219-001602-slot-3-p29220-fugu-map-ui` / `20261219-001752-slot-3-p33588-fugu-map-ui`（各 7 カット・`fuguErrors=0`・手順 01〜07 PASS・Companion gate / 設定類 SHA-256 復元一致）。初回 `gui-client` 待機タイムアウトはキューの再試行で解消（テスト未実行）。
- **独立 Visual QA**: `gemini-4-neon-high` 3 シート（2x 切り出し 4 セル / 全体スクショ 4 枚 / HUD エディタ 3 枚）すべて PASS。座標 `10000, 150, 10000` は全数字・カンマ下端まで完全表示、下ベベルとの余白は数字下端から約 3〜5 logical px（カンマ下端約 2〜4）、他 HUD・エディタ回帰なし。
- **証跡**: [2026-12-19-B-242k-test-results.md](../audits/2026-12-19-B-242k-test-results.md)・[2026-12-19-B-242k-evidence/](../audits/2026-12-19-B-242k-evidence/)。
- **非接触**: 本番パス・`pins.json`・`secrets/`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`docs/design/**`・他モジュール変更なし。

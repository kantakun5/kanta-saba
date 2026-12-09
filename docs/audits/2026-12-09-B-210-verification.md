# B-210 ビルド・単体テスト・実機検証結果

- **実施日**: 2026-12-09 (JST)
- **対象バッチ**: B-210（Fugu Lounge 3D ワールド直接操作ルーレット）
- **対象ブランチ / ワークツリー**: `feat/b210-lounge-world-roulette` (`fugu-wt/wt-b210-lounge-world-roulette`)
- **検証対象 JAR**: `FuguLounge-0.1.0-LOUNGE.jar`（2D 導線廃止版: `size=675,437 B`, `2026-12-09 20:06:27 JST`）
- **本番環境**: 未接触（`Desktop/26.2 - コピー`・`pins.json` 無変更）

---

## 1. ビルド＆単体テスト一式（検証済み・PASS）

- **実行コマンド**:
  ```powershell
  $env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
  $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
  .\gradlew.bat :fugu-lounge:test --rerun-tasks :fugu-lounge:jar --no-daemon --console=plain
  ```
- **実行結果**: **`BUILD SUCCESSFUL in 16s`**（終了コード `0`）
- **集計**: **24 スイート / 136 テスト / 0 失敗 / 0 エラー / 0 スキップ**
  - 新規追加テスト:
    - `dev.fugu.lounge.roulette.RouletteWorldGeometryTest`: 3/3 PASS（全 157 スポット往復一致、4 方位レイキャスト、ハイライト座標）
    - `dev.fugu.lounge.roulette.RouletteWorldInteractionTest`: 6/6 PASS（チップ単価循環・清掃、スポット別合算、右/左クリック 3 ゾーン操作、他テーブル排他、他ゲーム・観戦者・死亡者除外、ActionBar 1800ms 抑止＆`Phase.RESULT` 粒子）
  - 既存 `fugu-lounge` 全 22 スイート: 127/127 PASS（回帰ゼロ）

---

## 2. 独立パトロール結果（検証済み・R2 PASS）

- **詳細報告書**: `docs/audits/2026-12-09-B-210-patrol.md`
- **R1**: `FAIL`（`P0: 0 / P1: 3 / P2: 4`）→ 実装係へ差し戻し、全 7 件を修正＋回帰テスト追加
- **R2**: **`PASS`**（`P0: 0 / P1: 0 / P2: 0`、他モジュール差分ゼロ）

---

## 3. Minecraft 実機 OpenGL 検証（証拠付き検証済み・PASS）

### 3-A. B-210 新規ワールド直接操作（2D 導線廃止版・5 枚撮影 PASS）

- **実施日時**: 2026-12-09 20:09 JST
- **検証スロット**: `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`、ポート `1124` / RCON `25576`、`fugu-coord` リース取得→自動解放済み）
- **結果**: `CLIENT exit=0`, `timedOut=False`, `reportPass=True`, `screenshots=5`, `fuguErrors=0`, `properties/ops SHA-256 match=True`
- **補足**: 撮影用の一時 Bot シナリオ変更（`fugu-companion-fabric`）は撮影直後に `git checkout -- fugu-companion-fabric/` で完全復元し、モジュール外差分ゼロを確認済み。
- **証拠保存先**: `docs/audits/2026-12-09-B-210-evidence-shots/world-direct/`

| # | スクリーンショットファイル | 検証手順・確認内容 |
|---|---|---|
| 1 | `01-b210-aim-felt-hud.png` | ラシャ上の `S_17` へ視線を合わせた状態の 2tick ActionBar ガイド＆個人向けゴールド粒子 |
| 2 | `02-b210-chip-rack-cycle.png` | チップラックへのワールド直接右クリックによるチップ単価切替（`100 -> 500`）とフィードバック |
| 3 | `03-b210-direct-bets-3d-chips.png` | ラシャ 5 スポット（`S_17` / `S_0` / `RED` / `DOZ_2` / `S_32`）への直接右クリックベット＆スポット別 3D チップ山 |
| 4 | `04-b210-mid-spin-3d.png` | ホイールへのワールド直接右クリックによる 3D スピン開始・回転ローター＆玉＆卓上チップ |
| 5 | `05-b210-result-dolly-3d.png` | スピン確定後の当選番号上 3D ドリーマーカー配置＆結果表示 |

### 3-C. B-210 3D 回転＆玉周回アニメーション撮影（52 フレーム PASS）

- **実施日時**: 2026-12-09 21:03 JST（`20261209-210350-slot-2-p38600-lounge-roulette-ui`）
- **結果**: `CLIENT exit=0`, `timedOut=False`, `reportPass=True`, `screenshots=52`, `fuguErrors=0`, `properties/ops SHA-256 match=True`
- **目視確認項目**: 2D UI ゼロ（全フレーム `screen == null`）、5 スポット 3D チップ配置、ローター回転＆白玉周回、当選 `黒 24`・3D ドリー着地＆金パーティクルを確認済み。
- **成果物 (`docs/audits/2026-12-09-B-210-evidence-shots/world-direct/`)**:
  - `b210-roulette-spin.webp`（`960×540`・52F・`75ms/frame`・`1,258,246 B`・`VP8X+ANIM` 確認済み）
  - `b210-roulette-spin.gif`（`640×360`・52F）
  - `b210-spin-frame-start.png` / `b210-spin-frame-mid.png` / `b210-spin-frame-result.png`

### 3-B. B-204 ベースライン回帰（7 枚撮影 PASS）

- **実施日時**: 2026-12-09 19:45 JST
- **検証スロット**: `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`、ポート `1124` / RCON `25576`、`fugu-coord` リース取得→自動解放済み）
- **実行コマンド**:
  ```powershell
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\real-client-test.ps1 -Scenario lounge-roulette-ui -Target auto -Owner ses-b210-lounge-world-roulette
  ```
- **結果**: `CLIENT exit=0`, `timedOut=False`, `reportPass=True`, `screenshots=7`, `fuguErrors=0`, `properties/ops SHA-256 match=True`
- **証拠保存先**: `docs/audits/2026-12-09-B-210-evidence-shots/`

| # | スクリーンショットファイル | 検証手順・確認内容 |
|---|---|---|
| 1 | `01-world-roulette-table-3d.png` | `slot-2` ワールド上への 3×2 ルーレットテーブル 3D 配置・外観描画 |
| 2 | `02-lounge-launcher-roulette-play.png` | ラウンジランチャー（プレイ画面）表示 |
| 3 | `03-lounge-launcher-roulette-custom.png` | ラウンジランチャー（テーマ・ランプ設定）表示 |
| 4 | `04-roulette-betting-hover-split.png` | Companion 2D ルーレット UI でのスプリットベット＆ホバーハイライト |
| 5 | `05-roulette-mid-spin-wheel.png` | ルーレットスピン中（回転ホイール＆玉） |
| 6 | `06-roulette-result-celebration.png` | スピン結果確定・当選演出表示 |
| 7 | `07-roulette-practice-mode.png` | 無料練習モード表示（全 7 枚＋`summary.json` を同フォルダに保存） |

---

## 4. 未検証項目（証拠未取得のため明記）

以下は単体テスト（136/136 PASS）および独立パトロール R2（`P0=0 / P1=0 / P2=0`）までは完了しているが、**ゲーム内実機スクリーンショット等の実機証拠が未取得のため「未検証」**とする。

1. **B-210 ワールド直接操作の一部サブ操作の実機撮影**:
   - 左クリック系（ラシャ 1 枚取消、ホイール Undo/Rebet、チップラック本番⇄練習モード切替）および `Shift + 右クリック` でのテーブル設定メニュー直行（単体テストで動作検証済み、実機撮影は未実施）。
2. **Mineflayer 2-Bot ライブテスト (`b204-lounge-roulette`)**:
   - 本 worktree 初回実行時の `npm ci` が 5 分超で完了せず中断したため未完了（`slot-2` リースは正常解放済み）。

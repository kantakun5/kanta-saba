# B-170 Fugu Casino Reborn Phase 2（ドーパミン特化 Companion UI）検証レポート

- **検証日**: 2026-12-06
- **判定**: **PASS**
- **対象モジュール**: `fugu-companion-client`, `fugu-companion-fabric`
- **ブランチ**: `feat/b170-casino-reborn-ui`

## 1. 単体テスト＆クリーンビルド・Bot 隔離検査
- コマンド: `.\gradlew.bat :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon`（JDK 25）
- 結果: **BUILD SUCCESSFUL（全 20 タスク実行 PASS）**
- 成果物: `FuguCompanion-0.1.6-S9.jar`
- Bot 隔離検査: **`BOT_HITS=0` / `JIJ_BOT_HITS=0`**（`src/clientBot` 配下の `CasinoUiBotScenario` は本番 JAR および全 JiJ JAR に一切非混入）。
- テスト網羅: `CasinoClientCoreTest` により `FCG1`/`FCK1` バイト往復・不正マジック拒否・`CasinoJuiceEngine` 160 粒子/画面シェイク/ロールアップ/`clearBanner` 冪等性/`reduceMotion` (F9) 準拠・`CasinoThemePalette`・`formatCoins` を検証。

## 2. 独立パトロールレビュー
- Round 1 で `360×230` 最小画面レイアウト重複（BLOCKER #1）、Crash/Roulette 履歴最新順取得（BLOCKER #2）、`旧UI` 押下時 `closeNotified` 先行設定・シェイク中 HitZone 安定化・テキストトリミング・`reduceMotion` 静止ゴールド統一・`Math.floorMod`・null 防御・静的 `ItemStack` 化（WARN 5 件）を検出し全件修正。
- Round 2 再監査: **PASS（BLOCKER 0 件）**。さらに残存の 1 行 null 防御（`switch (bannerTier)`）とヘッダー右端 2px 余白調整を反映。

## 3. 実クライアント OpenGL 連続検証（`real-client-test.ps1 -Scenario casino-reborn`）
- 第 1 回検証（`slot-3`）: 2 連続 **PASS**（各 8 枚撮影・`fuguErrors=0`・`client.stderr.log=0B`・SHA-256 復元一致）。
- Visual QA R1 指摘修正後の最終検証（`slot-2`）:
  - Run 1 (`20261206-112828`): **`CLIENT exit=0 timedOut=False reportPass=True screenshots=8 fuguErrors=0`**、`properties`/`ops` SHA-256 `match=True`
  - Run 2 (`20261206-112923`): **`CLIENT exit=0 timedOut=False reportPass=True screenshots=8 fuguErrors=0`**、`properties`/`ops` SHA-256 `match=True`
  - 全 9 ステップ（`/menu` slot 52 → ロビー → Crash 実飛行 → Neon Roulette 実回転 → VIP Blackjack 実ディール → Neon Slot 実回転 → Coinflip 実フリップ → JACKPOT 演出オーバーレイ → クリーン終了）連続 PASS。

## 4. 独立マルチモーダル視覚 QA
- 詳細は [2026-12-06-B-170-visual-qa.md](2026-12-06-B-170-visual-qa.md) 参照。
- Round 2（`gemini-4-neon-medium`・実 OpenGL 8 枚全検査）: **PASS（8/8 PASS・P0=0 / P1=0 / P2=0・豆腐文字 0 件）**。

## 5. 非接触制約確認
- 本番サーバー `26.2 - コピー`、Web サイト（`Platform` / `knt5.com`）、既存非ネオン画面（ショップ・証券端末・インベントリ・レイド HUD）、`pins.json`、秘密ファイルへの接触なし。

# B-152 検証レポート: Fugu Combat Motion & Web Studio V2

- **実施日**: 2026-12-05
- **対象バッチ**: [B-152-COMBAT-MOTION-AND-STUDIO-V2.md](../batches/B-152-COMBAT-MOTION-AND-STUDIO-V2.md)
- **ブランチ / レーン**: `feat/b152-combat-motion-upgrade` / `ses-b152-motion-studio-v2`
- **総合判定**: **PASS（全品質ゲート・独立パトロール・実クライアント 2 回連続＋回帰・独立 Visual QA 全合格）**

---

## 1. クリーンビルド・単体テスト・JAR 混入検査

- コマンド: `gradlew.bat :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:jar --rerun-tasks --no-daemon`
- 結果: **BUILD SUCCESSFUL（206/206 PASS, 0 failures, 0 errors, 0 skipped）**
  - `:fugu-companion-client:test`: **140/140 PASS**（新イージング 4 種・`TrailEvent` V2・武器追従リボン・`body` リボン・`crescent`/`ring`/`thrust` 回転順＆数式・新パーティクル 4 種・`leftArm`/`feet` アンカー・全 96 クリップ SHA-256 100% 一致検証を含む）
  - `:fugu-companion-fabric:test`: **66/66 PASS**（`CombatStudioControllerTest` / `CombatMotionRuntimeTest` 含む全通過）
- 生成 JAR 検査:
  - `FuguCompanion-0.1.6-S9.jar`: `948,991 bytes`, `166 entries`, **`BOT_HITS=0`**（`clientBot` 混入 0 件）

---

## 2. Web 3D Combat Studio V2 自動検証（Playwright）

- コマンド: `node distribution/combat-studio/verify-studio.mjs --out docs/audits/2026-12-05-B-152-evidence-shots/web-studio`
- 結果: **ALL CHECKS PASSED（`console.error` 0 件・`pageerror` 0 件）**
  - ループバック限定ガード（`0.0.0.0` 拒否）・パストラバーサル拒否・不正 `%` URL 400 応答確認。
  - 全 6 職 × 16 クリップ = **96 クリップ**の API・V2 スキーマ（10 イージング・10 パーティクル・8 アンカー・4 軌跡スタイル）検証通過。
  - 1280x720 オーバーフロー 0・6 職フィルター切替・6 職代表 Ult WebGL 描画確認。
  - V2 編集機能（追加・複製・削除・Undo/Redo・7 ボーンサブレーン展開/折畳・3D ボーン選択・XSS エスケープ・`startFrame <= endFrame` クランプ・骨格集約ドラッグ非マージ・`motion-eval.js` Java 一致チェック）全通過。
  - 証跡 PNG 3 枚保存: `docs/audits/2026-12-05-B-152-evidence-shots/web-studio/01..03.png`。

---

## 3. 独立パトロール監査（`agy-neon`, Read-Only）

- **Patrol A（Java VFX V2 + Web Studio V2 コード＆セキュリティ）**:
  - Round 1: FAIL（P0: 1 件 DOM XSS / P1: 9 件 骨格集約ドラッグ・Java↔JS 回転順＆`ribbon`/`thrust` パリティ・クランプ・空 Undo・ミラー幾何 / P2: 4 件）→ 全 P0・全 P1・P2 3 件を即時修正。
  - **Round 2: PASS（P0: 0 / P1: 0 / P2: 1）** — 全 12 項目解消を確認。
- **Patrol B（全 6 職 96 モーション JSON 品質・SHA-256・回帰窓）**:
  - **Round 1: PASS（P0: 0 / P1: 0 / P2: 4）** — 96/96 SHA-256 完全一致、全クリップ 7〜10 キーフレーム＆V2 強化確認、全回帰窓 100% 維持、他レーンファイル接触 0 件。

---

## 4. 実 Minecraft 26.2 クライアント検証（`real-client-test.ps1 -Target auto`）

| 回 | シナリオ | スロット | 結果 | 主な実測値 | サーバーエラー / 復元 |
|---|---|---|---|---|---|
| Run 1 | `combat-p5`（全 6 職 V2 モーション＆VFX） | `slot-3` (`1125`) | **PASS (8/8)** | `skeletal=926`, `trailQuads=23096`, `particles=19324`, `motions=13`, `minions=4`, `libraryErr=0`, `shots=7` | `fuguErrors=0`, `properties`/`ops` SHA-256 一致 |
| Run 2 | `combat-p5`（2 回連続確認） | `slot-3` (`1125`) | **PASS (8/8)** | `skeletal=904`, `trailQuads=22410`, `particles=19170`, `motions=13`, `minions=4`, `libraryErr=0`, `shots=7` | `fuguErrors=0`, `properties`/`ops` SHA-256 一致 |
| 回帰 | `combat-p3`（ハンター V2・肩越し・ホットリロード・4 枚撮影） | `slot-1` (`1123`) | **PASS (6/6)** | `rightDot=0.680`, `leftDot=-0.680`, `wallClip=0.154`, `reloadCount=2`, `capture=4`, `shots=5` | `fuguErrors=0`, `properties`/`ops` SHA-256 一致 |

- 証跡 PNG 保存先:
  - `docs/audits/2026-12-05-B-152-evidence-shots/web-studio/`（3 枚）
  - `docs/audits/2026-12-05-B-152-evidence-shots/real-client-p5/`（7 枚）
  - `docs/audits/2026-12-05-B-152-evidence-shots/real-client-p3/`（5 枚）
- 独立 Visual QA 詳細は [2026-12-05-B-152-visual-qa.md](2026-12-05-B-152-visual-qa.md) を参照（**PASS: P0: 0 / P1: 0**）。

---

## 5. 保護・非変更確認

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・本番プレイヤー DB・秘密・`FuguCore`・`HelloC2S 0.1.0`・`fugu:media_*`・`FCS1`/`FCI1`/`FCM1`/`FCA1` プロトコル・`FuguGachaTickets.zip` は一切未変更。
- 他稼働レーン担当ファイル（`FuguCompanionClient.java`・`raid/`・`fugu-villager-bridge`・`fugu-market`・`fugu-enchant-bridge`）への接触 0 件。

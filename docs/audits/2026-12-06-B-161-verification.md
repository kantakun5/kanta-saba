# B-161 検証・Visual QA・独立パトロール監査ログ

- **日付**: 2026-12-06
- **バッチ**: `B-161`（[docs/batches/B-161-HUNTER-BASIC2-MOTION-TUNE.md](../batches/B-161-HUNTER-BASIC2-MOTION-TUNE.md)）
- **ブランチ**: `feat/b161-hunter-basic2-motion`
- **最終判定**: **CLOSED PASS**（`P0=0 / P1=0`）

## 1. 成果物・SHA-256 3点完全一致

| 対象 | SHA-256 |
|---|---|
| `distribution/combat-studio/motions/hunter_basic_2.json` | `7ADED5D13D07FC19C79255981E0D8C13E3796B369493DE14DCEE1E997172B506` |
| `fugu-companion-client/src/main/resources/fugu-companion/motions/hunter_basic_2.json` | `7ADED5D13D07FC19C79255981E0D8C13E3796B369493DE14DCEE1E997172B506` |
| `FuguCompanion-0.1.6-S9.jar` → `META-INF/jars/FuguCompanionClient-0.1.0-S0.jar` 内 `fugu-companion/motions/hunter_basic_2.json` | `7ADED5D13D07FC19C79255981E0D8C13E3796B369493DE14DCEE1E997172B506` |

- `FuguCompanion-0.1.6-S9.jar`: `1,109,606 bytes` / `BOT_HITS=0`

## 2. 自動テスト＆Studio 検証

- Gradle: `.\gradlew.bat :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:jar --no-daemon` → **BUILD SUCCESSFUL (17s)**
- Gradle (Combat Studio 連携確認): `.\gradlew.bat :fugu-combat:test --tests '*CombatStudio*' --no-daemon` → **BUILD SUCCESSFUL (14s)**
- Web 3D Combat Studio V2: `node distribution/combat-studio/verify-studio.mjs` → **ALL CHECKS PASSED**（全96クリップ・6職業フィルター・V2編集・Undo/Redo・数理パリティ）

## 3. Visual QA（`claude-opus-5-5-high`、7枚実写レビュー）

証跡ディレクトリ: `docs/audits/2026-12-06-B-161-evidence-shots/`
- `01-front-f4-windup.png` / `02-front-f8-midslash.png` / `03-front-f12-impact.png`
- `04-side-f4-windup.png` / `05-side-f12-impact.png`
- `06-rshoulder-f10-slash-vfx.png` / `07-rshoulder-f14-zanshin.png`

- **Round 1**: `PASS`（P0=0 / P1=0 / P2=3: F4 腕と顔の重なり・F12 剣先の下向き感・F12 視線ロック微調整）
- **Round 2**: P2-2（剣先下向き）と P2-3（視線ロック）解消確認。F4 正面の片目重なりを詰めるため追加微調整
- **Round 3**: F4 のさらなる外側クリアランス（`rz: +10 → -12`）および F12/F14 柄位置調整を実施
- **Round 4（最終）**: **`PASS`（P0=0 / P1=0 / P2=4 任意仕上げのみ）**
  - 全7ショット OK: F4 で両目が視認でき自然な溜め、F8 で肩→腕→手→鍔→刀身が一直線、F12/F14 で前方右下への明確な切り下ろしピタ止め＆正面視線ロック、体幹前傾・関節接続・VFX 整合の退行ゼロを確認。

## 4. 独立パトロール監査（read-only）

- **判定**: **`PASS`（P0=0 / P1=0）**
- 確認事項: 変更範囲の厳格限定、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` / `FuguGachaTickets.zip` / 秘密ファイル未変更、SHA-256 バイト完全一致、Java (`MotionTimeline` / `MotionTimelineEvaluator` / `RigPoseMapper`)・JS (`motion-eval.js` / `viewer3d.js`) 仕様全項目適合、`body.rot.x >= 0`・`rightArm.rot.x < 0`・関節 `pos` 制約・戦闘フレーム維持。
- 計画書側の最終値・証跡フレーム記載の軽微な同期（P2×2）も本ログ作成とあわせて解消済み。

## 5. 実クライアント手触り確認メモ（ユーザー担当）

- Web 3D Combat Studio（`http://127.0.0.1:4173`）で `hunter_basic_2` を再読込して即確認可能。
- Minecraft 26.2 実クライアントでは `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` 配置済み。`viewer3d.js` と `PlayerModelMixin` の階層差により、三人称での頭部逆補正（`head.rot.y`）の自然さも合わせて実機確認推奨。

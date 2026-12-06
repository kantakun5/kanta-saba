# B-164 検証・Visual QA・独立パトロール監査ログ

- **日付**: 2026-12-06
- **バッチ**: `B-164`（[docs/batches/B-164-HUNTER-BASIC2-CROSS-SLASH.md](../batches/B-164-HUNTER-BASIC2-CROSS-SLASH.md)）
- **ブランチ**: `feat/b164-hunter-basic2-cross-slash`
- **最終判定**: **CLOSED PASS**（`P0=0 / P1=0`）

## 1. 成果物・3 点 SHA-256 完全一致

| 対象 | SHA-256 |
|---|---|
| `distribution/combat-studio/motions/hunter_basic_2.json`（CRLF・UTF-8 BOM なし・9,659 B） | `A7957CC4ABCDAE05A6CA4CAC6545162019FD3C49FA20092F5331CC261B7EF3EF` |
| `fugu-companion-client/src/main/resources/fugu-companion/motions/hunter_basic_2.json` | `A7957CC4ABCDAE05A6CA4CAC6545162019FD3C49FA20092F5331CC261B7EF3EF` |
| `FuguCompanion-0.1.6-S9.jar` → `META-INF/jars/FuguCompanionClient-0.1.0-S0.jar` 内 `fugu-companion/motions/hunter_basic_2.json` | `A7957CC4ABCDAE05A6CA4CAC6545162019FD3C49FA20092F5331CC261B7EF3EF` |

- `FuguCompanion-0.1.6-S9.jar`: `1,109,856 bytes` / `BOT_HITS=0`

## 2. 自動テスト＆Studio 検証

- Gradle: `.\gradlew.bat :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:jar --no-daemon` → **BUILD SUCCESSFUL (21s)**
- Gradle: `.\gradlew.bat :fugu-combat:test --tests '*CombatStudio*' --no-daemon` → **BUILD SUCCESSFUL (19s)**
- Web 3D Combat Studio V2: `node distribution/combat-studio/verify-studio.mjs` → **ALL CHECKS PASSED**（全96クリップ・6職業フィルター・V2編集・Undo/Redo・数理パリティ）

## 3. Visual QA（`claude-opus-5-5-high`、8 枚実写レビュー）

証跡ディレクトリ: `docs/audits/2026-12-06-B-164-evidence-shots/`
- `01-front-f4-windup.png` / `02-front-f8-stroke1-down.png` / `03-front-f12-highleft-coil.png`
- `04-front-f15-stroke2-counter.png` / `05-front-f18-lowright-finish.png`
- `06-side-f9-lowleft.png` / `07-side-f18-counter-finish.png` / `08-rshoulder-f15-xcross-vfx.png`

- **Round 1**: P1×3（F15 L字軌道・青粒子過大・真横 F18 残心の剣先後方）検出
- **Round 2**: L字＆真横残心を解消。正面で2本が平行往復に見える P1×1（同一斜線の往復）を検出
- **Round 3（最終）**: **`PASS`（P0=0 / P1=0 / P2=5 任意仕上げのみ）**
  - 1振り目（`02 F8` 右上→左下 `\`）と 2振り目（`04 F15` 左上→右下 `/`、`08 右肩` 一致）が互いに逆傾斜で交差する X 字切り返しとして成立。
  - 左腕の胴前被り解消（`+rz` 統一）、粒子縮小による手元・柄の視認性確保、`05/07` F18 の前傾ピタ止め残心、F4 両目露出・視線正面ロック・関節接続の退行ゼロを確認。

## 4. 独立パトロール監査（read-only）

- Round 1: `PASS`（`P0=0 / P1=0`）
- Round 3 最終差分確認: SHA-256 3 点完全一致・CRLF 統一・Java/JS 仕様全項目適合・保護ファイル未変更・`P0=0 / P1=0` 確認済み。

## 5. 実機・Studio 確認メモ

- 起動中 Web 3D Combat Studio（`http://127.0.0.1:4173`）で `hunter_basic_2` を再読込・再生して 28F 2 連 X 字切り返しを即確認可能。
- Minecraft 26.2 実クライアント用 `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` も再配置済み。

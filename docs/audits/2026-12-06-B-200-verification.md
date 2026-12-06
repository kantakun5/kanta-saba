# B-200 検証レポート（Companion MOD 必須ゲート実効化 `companion-required: true`）

- 日付: 2026-12-06〜2026-12-07
- ブランチ: `feat/b200-companion-required-gate`
- 検証対象スロット: `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`, Paper `26.2-87`, port `1124` / RCON `25576`）
- 本番保護: `C:\Users\12100f\Desktop\26.2 - コピー`・`distribution/client-installer/pins.json`・本番プレイヤー DB・秘密情報すべて **完全非接触**

---

## 1. 単体テスト・成果物検証（`--rerun-tasks`）

| モジュール | スイート | テスト数 | 失敗 | エラー | スキップ |
|---|---:|---:|---:|---:|---:|
| `fugu-companion-bridge` | 6 | 24 | 0 | 0 | 0 |
| `fugu-core-plugin` | 25 | 111 | 0 | 0 | 1（既知環境依存） |
| `fugu-companion-fabric` | 34 | 145 | 0 | 0 | 0 |
| **合計** | **65** | **280** | **0** | **0** | **1** |

- `FuguCore-0.1.0-S3.jar` SHA-256: `F783D0922312F626E9D3A3D48EBA48D277E5E82BDB90600B8FA7D4F7FA96122B`
- `FuguCompanion-0.1.6-S9.jar` SHA-256: `21F8C822F103246B5FB37761AB6FD94E47E61687ED2F4D2C896CE98DE2E00013`
- 本番 MOD JAR 隔離検査: **`BOT_HITS=0` / `JIJ_BOT_HITS=0`**
- PowerShell 構文検査: `live-test.ps1` / `real-client-test.ps1` / `smoke-companion-required.ps1` 全 PASS、`node --check b200-companion-required.mjs` PASS

---

## 2. 独立コードパトロール（`agy-neon-xhigh`）

- Round 1: `NEEDS_FIX`（P0: 1 / P1: 2 / P2: 3）→ 全 6 件修正＋回帰単体テスト 3 件追加
- Round 2: **`VERDICT: PASS`（P0: 0 / P1: 0 / P2: 0）**（詳細: [2026-12-06-B-200-patrol.md](2026-12-06-B-200-patrol.md)）

---

## 3. 実 Paper 26.2 ライブ検証 — `b200-companion-required`（2 回連続 PASS）

`plugins/FuguCore/config.yml` に `companion-required: true` / `companion-timeout-millis: 3000` を適用し、非 MOD クライアント（Mineflayer `fugubot1`, `fugubot2`）の参加遮断を検証。

| 回 | 結果 | ステップ | `fuguVia` | 復元（`properties` / `ops` / `config.yml` / Via 削除） | 証跡 |
|---|---|---:|---:|---|---|
| Run 1 | **PASS** | 5/5 | 0 | 全一致（SHA-256 `True`） | [run1-b200-companion-required.json](2026-12-06-B-200-evidence-shots/run1-b200-companion-required.json) |
| Run 2 | **PASS** | 5/5 | 0 | 全一致（SHA-256 `True`） | [run2-b200-companion-required.json](2026-12-06-B-200-evidence-shots/run2-b200-companion-required.json) |

確認済みログ:
- `Companion configuration gate: required=true`（旧 fail-open SEVERE ログなし）
- `CONFIGURE reject profile=cb6b4337-d129-3943-88eb-75710f561fa2 reason=MISSING_MOD`（`fugubot1`・ワールド入場 0 件・`list` 0 名）
- `CONFIGURE reject profile=027d603b-0e5e-397e-8a16-c3ecc151901b reason=MISSING_MOD`（`fugubot2`・ワールド入場 0 件）

---

## 4. 実 Fabric 26.2 クライアント検証 — `real-client-test.ps1 -Scenario workbench-panel -RequireCompanion`（2 回連続 PASS）

`slot-2` で `companion-required: true` を有効化した状態で、実 Fabric 26.2 Companion クライアント（`fugubot1`）が CONFIGURATION フェーズの `fugu:hello_c2s` を通過してワールド入場・HUD 連携・作業台パネル操作まで完走することを検証。

| 回 | 結果 | `COMPANION_GATE` | `reportPass` | `screenshots` | `fuguErrors` | 復元 SHA-256 | 証跡 |
|---|---|---|---|---:|---:|---|---|
| Run 1 | **PASS** | `verified=True (gateEnabled=True, configureAccepted=True, legacyFailOpen=False)` | `True` | 5 | 0 | 全一致 | [real-client-run1-summary.json](2026-12-06-B-200-evidence-shots/real-client-run1-summary.json) |
| Run 2 | **PASS** | `verified=True (gateEnabled=True, configureAccepted=True, legacyFailOpen=False)` | `True` | 5 | 0 | 全一致 | [real-client-run2-summary.json](2026-12-06-B-200-evidence-shots/real-client-run2-summary.json) |

実機ログ抜粋（Run 1）:
- クライアント: `Companion configuration hello sent (modVersion=0.1.0, contract=cc-s0-s3-v1)`
- サーバー: `Companion configuration gate: required=true timeoutMs=8000 modVersion=0.1.0 contract=cc-s0-s3-v1 features=[hud]`
- サーバー: `CONFIGURE accept profile=cb6b4337-d129-3943-88eb-75710f561fa2 mod=0.1.0 contract=cc-s0-s3-v1 mode=proactive`
- サーバー: `Companion HUD hello from fugubot1`

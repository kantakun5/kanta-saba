# B-202 検証記録（Enchant Forge）

- **Batch**: B-202（エンチャント鍛造 — 金床カンカン 3D モーション × AION 2 風 1 本綱引きバー）
- **Branch**: `feat/b202-enchant-forge`
- **Date**: 2026-12-07
- **Verify Slot**: `slot-1`（`C:\Users\12100f\Desktop\26.2`, 127.0.0.1:1123 / RCON 25575、本番 `26.2 - コピー` および `pins.json` 非接触）
- **最終判定**: **ALL GATES PASS**

## 1. ビルド・単体テスト・成果物ハッシュ（`--rerun-tasks --no-daemon`）

コマンド:
```powershell
.\gradlew.bat :fugu-core-api:jar :fugu-core-plugin:jar :fugu-companion-client:test :fugu-enchant-bridge:test :fugu-enchant-bridge:jar :fugu-companion-fabric:test :fugu-companion-fabric:jar :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon
```

| モジュール | テスト数 | Fail | Error | Skip | 結果 |
|---|---:|---:|---:|---:|---|
| `fugu-companion-client` | 304 | 0 | 0 | 0 | **PASS** |
| `fugu-enchant-bridge` | 159 | 0 | 0 | 0 | **PASS** |
| `fugu-companion-fabric` | 142 | 0 | 0 | 0 | **PASS** |
| **合計** | **605** | **0** | **0** | **0** | **PASS (605/605)** |

- `:fugu-companion-fabric:compileClientBotJava`: **PASS**
- 本番 Companion JAR 隔離検証（`FuguCompanion-0.1.6-S9.jar`）:
  - 本体 JAR `BOT_HITS = 0`
  - 入れ子 JiJ JAR（全 5 件: `FuguCompanionClient-0.1.0-S0.jar`, `concentus-1.0.2.jar`, `fugu-companion-bridge-0.1.0-S0.jar`, `fugu-contracts-0.1.0-S0.jar`, `fugu-jukebox-core-0.1.0-JUKEBOX.jar`）`JIJ_BOT_HITS = 0`

### 最終ビルド JAR SHA-256（`slot-1` ステージング一致確認済み）

| 成果物 | SHA-256 |
|---|---|
| `FuguCore-0.1.0-S3.jar` (`plugins/FuguCore.jar`) | `8541a2c2b96623a700b86cb6644e535f6b02827b2c9647b5c9628dc7e7eaee42` |
| `FuguEnchantBridge-0.1.0-S10.jar` (`plugins/FuguEnchantBridge.jar`) | `528ed7dadd4f3d83457dd26864552ec5c683211bcea20f49300f4b5480aa6589` |
| `FuguCompanion-0.1.6-S9.jar` (`client-mods/FuguCompanion.jar`) | `fbaf1be095f346a28d60861c3344a9bbe1aec1b94e7f654fbab85a3f01c7c667` |

## 2. 2-Bot ライブ検証（`b202-enchant-forge`, 最終ビルド 2 回連続 PASS）

シナリオ: `distribution/live-test/scenarios/b202-enchant-forge.mjs`
検証内容: プラグインロード確認、`fugubot1`/`fugubot2` 同時参加、`/forge status`、54 枠クラシック鍛造実行、1 金床 1 人排他ロック、厳密 100% SINK コイン引き落とし（`-645.00C`）、完了通知チャット、孤立 `ItemDisplay`/`TextDisplay` ゼロ、forceload 清掃、`fuguOrViaErrorCount=0`。

| Run | 証跡ファイル | 結果 | Steps | 残高差分 (100% SINK) | 結果チャット | fuguVia | properties/ops 一致 | Via 削除 |
|---|---|---|---:|---|---|---:|---|---|
| Run 1 | `20261207-012005-slot-1-p31500-b202-enchant-forge.json` | **PASS** | 4/4 | `3506243.78 -> 3505598.78` (`-645.00C`) | 大成功!! ダメージ増加 Lv.8 | 0 | `True` | `True` |
| Run 2 | `20261207-012042-slot-1-p31500-b202-enchant-forge.json` | **PASS** | 4/4 | `3505598.78 -> 3504953.78` (`-645.00C`) | 錬成成功! ダメージ増加 Lv.7 | 0 | `True` | `True` |

（注: 唯一のサーバーエラー行は既存 `FuguProposalBridge` の verify-only 開発用シークレット警告 `fuguOrVia=false` 1 件のみ。）

## 3. 実クライアント OpenGL 検証（`b202-forge-ui`, 最終ビルド 2 回連続 PASS）

シナリオ: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/B202ForgeUiBotScenario.java`
検証内容: 実ワールド金床 `Shift + 右クリック` 起動 → 空準備画面（Shot 01） → ベース＋呪い付き素材選択＆確率/呪い警告表示（Shot 02） → AION 2 風 1 本綱引きバー＋2D ハンマー打撃中（Shot 03） → 結果プラーク（Shot 04） → ワールド 3D 金床 `ItemDisplay`＋頭上 `TextDisplay` 綱引きバー＋3D 鍛冶ハンマー振りモーション（Shot 05） → `/forge classic` 54 枠チェスト GUI（Shot 06）。

| Run | 証跡ディレクトリ | Exit | reportPass | Steps | Shots | fuguErrors | properties/ops 一致 |
|---|---|---:|---|---:|---:|---:|---|
| Run 1 | `20261207-011554-slot-1-p14824-b202-forge-ui` | 0 | `True` | 11/11 PASS | 6 | 0 | `True` |
| Run 2 | `20261207-011848-slot-1-p37936-b202-forge-ui` | 0 | `True` | 11/11 PASS | 6 | 0 | `True` |

## 4. コードパトロール・Visual QA ゲート

- **Server + Client Read-Only コードパトロール**: PASS（`P0=0, P1=0`）→ 詳細は [2026-12-06-B-202-patrol.md](./2026-12-06-B-202-patrol.md)
- **独立マルチモーダル Visual QA（Round 4）**: **6/6 GO（`P0=0, P1=0, P2=0`）** → 詳細は [2026-12-06-B-202-visual-qa.md](./2026-12-06-B-202-visual-qa.md)

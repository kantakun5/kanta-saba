# B-133 (Phase 3: Web 3D タイムラインビューア＆肩越し三人称カメラ＆`/combat studio`) 検証レポート

- 実施日: 2026-12-04
- 親計画: `C:\Users\12100f\.opencode\plan\FUGU-COMBAT-REBORN-PLAN.md`（Phase 3）
- バッチ計画書: `docs/batches/B-133-COMBAT-REBORN-P3.md`
- 対象環境: ローカル Web 3D Studio（`127.0.0.1`）＋ 検証サーバー `C:\Users\12100f\Desktop\26.2`（Paper 26.2-87）＋ 実 Minecraft 26.2 Fabric クライアント Bot
- 最終判定: **PASS（Phase 3 完了・本番未変更）**

---

## 1. クリーンビルド＆単体テスト（323/323 PASS）

- 実行ログ: `docs/audits/2026-12-04-B-133-gradle-test.log`
- 環境: `JAVA_HOME=C:\fugu-work\tools\jdk-25` / `GRADLE_USER_HOME=C:\gradle-home-fugu`

| モジュール | テスト数 | 失敗 | エラー | スキップ | 判定 |
|---|---:|---:|---:|---:|---|
| `:fugu-rpg` | 86 | 0 | 0 | 0 | PASS |
| `:fugu-combat` | 92 | 0 | 0 | 0 | PASS |
| `:fugu-command-hub` | 30 | 0 | 0 | 0 | PASS |
| `:fugu-companion-client` | 61 | 0 | 0 | 0 | PASS |
| `:fugu-companion-fabric` | 54 | 0 | 0 | 0 | PASS |
| **合計** | **323** | **0** | **0** | **0** | **PASS** |

### ビルド成果物＆ステージング記録

| 成果物 | サイズ | SHA-256 | 配置先 |
|---|---:|---|---|
| `FuguCombat-0.1.0-COMBAT.jar` | 331,750 B | `DDC0E26C94AE6EFB6029BCD4BDBB4B4C9B41F92219594832D3C5FDCD25AE9946` | `26.2\plugins\FuguCombat.jar` |
| `FuguCompanion-0.1.6-S9.jar` | 468,344 B | `201A7449277E0EDE8200C4277C4639AEA6E0375EA3E9170F6C746AC2EBC74667` | `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` / `26.2\client-mods\FuguCompanion-B133-combat.jar` |

- `jar tf FuguCompanion-0.1.6-S9.jar`: **108 エントリ中 `bot` / `clientBot` / `scenario` 混入 0 件**。
- 事前バックアップ: `26.2\plugin-backups\20261204-pre-b133\FuguCombat.jar`（B-132版）。`FuguRpg.jar` / `FuguCommandHub.jar` / `26.2\client-mods\FuguCompanion.jar` は未変更。
- 単一ソース 4 JSON（`hunter_basic_1`, `hunter_heavy`, `hunter_rapid`, `hunter_ult`）: `distribution/combat-studio/motions/` と `fugu-companion-client/src/main/resources/fugu-companion/motions/` で **4/4 SHA-256 バイト完全一致**。

---

## 2. 独立パトロール監査（`agy-neon`）

- **Java 側（`docs/audits/2026-12-04-B-133-patrol-java.md`）**:
  - Round 1: P0:0 / P1:3 / P2:5 → 全 P1（スタジオかかし `setPersistent(false)`＋`onEntitiesLoad` 除去、壁/溶岩回避段階後退スポーン、前後二重 `tag` サニタイズ＆`studioRoot` 境界検証）および全 P2（壁めり込み下限 `0.0`、不正 `motionDir` 耐性、撮影世代トークン、`parseUnsignedInt`＆`reduceMotion`、厳格 4 桁 `\uXXXX`＆`keyFrames` クランプ）を修正。
  - Round 2: **PASS（P0: 0 / P1: 0 / P2: 0）**。
- **Web 3D Studio ＆ライブシナリオ（`docs/audits/2026-12-04-B-133-patrol-studio.md`）**:
  - **PASS（P0: 0 / P1: 0 / P2: 6 軽微）**。`127.0.0.1` 限定バインド（`--host 0.0.0.0` 起動前拒否）、静的・API トラバーサル 403/404 遮断、外部 CDN 0 件、UAC 不要を確認。

---

## 3. Web 3D タイムラインビューア検証（Playwright ＋ Sonnet 5.5 目視QA）

- 自動検証: `node distribution/combat-studio/verify-studio.mjs` → **ALL CHECKS PASSED（exit 0、`console.error` / `pageerror` 0件）**
  - 4 技ロード・WebGL 非均一描画・`←`/`→` 1F コマ送り・`0.25x` スロー・A-B ループ・7 トラック Mute/Solo・7 視点プリセット・オニオンスキン・`[14F〜36F][particles: electric_arc_01]` 構造化指摘生成・トラバーサル拒否を自動確認。
- 目視QA（Sonnet 5.5 Round 3）: **PASS（P0: 0 / P1: 0）**
  - 証跡: `docs/audits/2026-12-04-B-133-evidence-shots/web-studio/`（`01-studio-ult-cutin.png`, `02-studio-right-shoulder-onion.png`, `03-studio-feedback-panel.png`）。

---

## 4. 検証サーバー ライブテスト（`live-test.ps1`）

| シナリオ | 実行ID | ステップ | `fuguOrViaError` | `properties`/`ops` SHA-256復元 | 判定 |
|---|---|---:|---:|---|---|
| `combat-reborn-p3`（1回目） | `20261204-024654-combat-reborn-p3` | 5/5 | 0 | 一致 (`True`) | **PASS** |
| `combat-reborn-p3`（2回目） | `20261204-024927-combat-reborn-p3` | 5/5 | 0 | 一致 (`True`) | **PASS** |
| `combat-reborn-p1`（回帰） | `20261204-025159-combat-reborn-p1` | 8/8 | 0 | 一致 (`True`) | **PASS** |

- 確認内容: 非 OP の `/combat studio enter` 拒否（`OPのみ (fugu.combat.admin)`）、OP でのスタジオ開始（戦闘モード＋ソウル 100＋前方スタジオかかし出現）、`list`/`play`/`pause`/`frame`/`speed`/`reload`/`capture`/`stop` 全サブコマンド応答、`exit` 後のスタジオかかし完全撤去（0体確認）。

---

## 5. 実 Minecraft 26.2 Fabric クライアント Bot ＆ 目視QA

| シナリオ | 実行ID | ステップ | 主要実測値 | サーバーエラー | 復元一致 | 判定 |
|---|---|---:|---|---:|---|---|
| `combat-p3`（1回目） | `20261204-024346-combat-p3` | 6/6 | `rightDot=+0.6800`, `leftDot=-0.6798`, `wallClipFraction=0.1538` (`solidRender=false`), `reloadCount=2`, `studioCaptureCount=4` | 0 | `True` | **PASS** |
| `combat-p3`（2回目） | `20261204-024527-combat-p3` | 6/6 | `rightDot=+0.6800`, `leftDot=-0.6797`, `wallClipFraction=0.1538` (`solidRender=false`), `reloadCount=2`, `studioCaptureCount=4` | 0 | `True` | **PASS** |
| `combat-p1`（回帰） | `20261204-024606-combat-p1` | 7/7 | `lifeFov=70.00`, `combatFov=100.00`, `shoulder=LEFT`, 新「肩距離」入り戦闘メニュー正常 | 0 | `True` | **PASS** |

### 目視QA（Sonnet 5.5・実クライアント 6 枚）
- 証跡フォルダ: `docs/audits/2026-12-04-B-133-evidence-shots/`（`real-client-p3/` 5 枚、`real-client-p1/02-combat-menu-3d-pose.png`、`auto-capture/` `f00/f14/f30/f56.png` 4 枚、`live-p3/`、`web-studio/` 3 枚）。
- 判定: **PASS（設計どおり動作・P0: 0 / P1: 0）**
  - `01-shoulder-right.png` / `02-shoulder-left.png`: 右肩（プレイヤー左寄り `x≈415..610`）↔ 左肩（プレイヤー右寄り `x≈670..860`）の綺麗な反転を確認。
  - `03-wall-clip-safe.png`: 壁際引き込み（`wallClipFraction=0.154`, `solidRender=false`）により石ブロック内部めり込み・透過アーティファクト 0 件を確認。
  - `04-studio-ult-cutin.png` / `05-studio-hot-reload.png`: 上下黒帯＋`[STUDIO]` バッジ＋`百獣の斉射` → 再起動なし JSON ホットリロードによる `百獣の斉射【改】`（`Reloads:1`）即時反映を確認。
  - `real-client-p1/02-combat-menu-3d-pose.png`: 新規最下段 `- | 肩距離: 2.6m | + | 標準` の整列・非重複・視認性を確認。

---

## 6. 安全境界チェック

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`: **未変更**
- 秘密・プレイヤーDB・`FuguCore`・`distribution/resourcepack/FuguGachaTickets.zip`: **未変更**
- 既存プロトコル握手（`HelloC2S 0.1.0`）・`fugu:media_*`・`FCS1`/`FCI1` v1: **無変更維持**（新規独立チャネル `fugu:combat_motion_s2c` `FCM1` v1 のみ追加）

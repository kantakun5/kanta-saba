# Batch B-209 実機検証レポート：灰燼の覇王・アシュヴァルド（Ashvald）

- **Date**: 2026-12-09（JST）
- **Branch / Worktree**: `feat/b209-ashvald-boss`（`fugu-wt/wt-b209-ashvald-boss`）
- **Base Commit**: `322d9101`
- **Verification Status**: **PASS（自動テスト・独立パトロール R3・実機 OpenGL 2 連続 PASS 完了／ユーザー目視確認＆`main` マージ待ち）**
- **UAC / 管理者権限**: 不要（`NEEDS-ADMIN.md` 作成不要）

---

## 1. ビルド・単体テスト・JAR 汚染検査

### 実行コマンド（全 4 モジュール `--rerun-tasks`）
```powershell
$env:JAVA_HOME = 'C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME = 'C:\gradle-home-fugu'
.\gradlew.bat :fugu-rpg:test :fugu-mob-bridge:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-rpg:jar :fugu-mob-bridge:jar :fugu-companion-fabric:jar --rerun-tasks --no-daemon
```
- **結果**: `BUILD SUCCESSFUL in 43s`（36/36 tasks executed, 0 failures）
- **R2-P1-1 修正後の再検証**:
  - `.\gradlew.bat :fugu-rpg:test :fugu-rpg:jar --no-daemon` → `BUILD SUCCESSFUL in 12s`
  - `.\gradlew.bat :fugu-rpg:test --tests dev.fugu.rpg.hunt.HuntVirtualHealthPoolTest --rerun --no-daemon` → `BUILD SUCCESSFUL`
- **本番 JAR 汚染検査（`FuguCompanion-0.1.6-S9.jar`）**:
  - `BOT_HITS=0`（`clientBot` クラス混入ゼロ）
  - `BOSS_CLASSES=11`（`dev/fugu/companion/fabric/client/boss/*` 同梱確認）

---

## 2. 独立パトロール監査履歴（`docs/audits/2026-12-09-B-209-patrol.md`）

| Round | 担当 | 判定 | 指摘件数 | 主な内容・対応 |
|---|---|---|---|---|
| R1 | 独立パトロール | FAIL | P0=0 / P1=4 / P2=5 | 仮想 HP 無敵時間、カメラシェイク結線、被弾時裂傷誤発火、HUD 上部配置、腰布両面化、反撃硬直タイミング、Phase 2 即時遷移、F3+T テクスチャ再バインド、`/hunt` usage → **全 9 件修正完了** |
| R2 | 独立パトロール | FAIL | P0=0 / P1=1 / P2=0 | `R2-P1-1`: アシュヴァルド戦中のバニラ BossBar 重複表示 → `HuntService.shouldShowVanillaBossBar()` で抑止＋単体テスト追加 |
| R3 | 独立パトロール | **PASS** | **P0=0 / P1=0 / P2=0** | `startBar()` / `updateBar()` のバニラ BossBar 抑止と既存 4 ボス維持、単体テスト PASS を独立検証済み |

---

## 3. 実機 OpenGL 検証（Minecraft Java 26.2 Paper + Fabric Companion `slot-2`）

### 検証手順
1. `fugu-rpg`（`FuguRpg.jar`, 421,964 B）および `fugu-mob-bridge`（`FuguMobBridge.jar`, 214,417 B）のビルド成果物を `%LOCALAPPDATA%\fugu-verify\slot-2\plugins\` へ配置（旧バージョン重複 JAR なしを確認）。
2. `distribution/scripts/real-client-test.ps1 -Scenario ashvald-boss -Target auto -TimeoutSec 240` を 2 回連続実行（`slot-2`、Paper 26.2-87 + Fabric `runClientBot`、`fugubot1`、1280×720 OpenGL 実レンダリング）。
3. 実行前後の `server.properties` および `ops.json` の SHA-256 一致、サーバーログの `[Fugu]` エラー 0 件、全 4 枚の証拠スクリーンショット生成を確認。

### 連続実行結果（2 連続 PASS）

| Run | 実行日時（JST） | 結果 | 所要時間 | スクショ枚数 | `fuguErrors` | `properties`/`ops` SHA-256 | 備考 |
|---|---|---|---|---|---|---|---|
| Run #1 | 2026-12-09 23:51:39 | **PASS**（EXIT 0） | 56.7s（client 13.9s） | 4 / 4 | 0 | `match=True` | `docs/audits/2026-12-09-B-209-evidence-shots/run1-report.json` |
| Run #2 | 2026-12-09 23:53:31 | **PASS**（EXIT 0） | 100.7s（client 13.7s） | 4 / 4 | 0 | `match=True` | `docs/audits/2026-12-09-B-209-evidence-shots/run2-report.json` |

### 証拠スクリーンショット対応表（保存先：`docs/audits/2026-12-09-B-209-evidence-shots/`）

| ファイル名 | 解像度・サイズ（Run #1 / Run #2） | 検証ステップ・確認内容 |
|---|---|---|
| `01-hunt-gui-5bosses.png` | 1280×720（399,245 B / 391,805 B） | `hunt_gui_5bosses`: `/hunt` 選択 GUI の 5 ボス対称配置（スロット 20〜24）とスロット 24「灰燼の覇王・アシュヴァルド」表示 |
| `02-ashvald-phase1-front.png` | 1280×720（1,034,256 B / 1,033,942 B） | `ashvald_phase1_front`: Phase 1 正面描画（仮想 HP `10000/10000`, `phase=1`, `motion=1`）、非ボクセル黒鉄甲冑・6.4m 大剣・マント・上部ソウルライク専用 HP バー（バニラ BossBar 抑止） |
| `03-ashvald-cleave-aoe.png` | 1280×720（1,011,151 B / 1,039,271 B） | `ashvald_cleave_aoe`: 攻撃モーション＆地面赤 AoE 予兆（Run #1: `motion=4`, `redDisplays=32` / Run #2: `motion=2`, `redDisplays=42`） |
| `04-ashvald-phase2-molten.png` | 1280×720（951,390 B / 938,384 B） | `ashvald_phase2_molten`: Phase 2 溶鉄覚醒（仮想 HP `3224/10000`, `phase=2`, `molten=true`, `motion=6`）と溶鉄発光テクスチャ／HUD 追従 |

---

## 4. 高精細モデリング全面刷新（v2：2026-12-10）検証結果

### 刷新サマリー
- **ハイポリ・ゴシック造形（`AshvaldMeshGeometry.java`）**: 4 面ボックスベース（約 200 クワッド）から一新し、10〜12 角ロフト曲面、放射状 6 本の胸郭肋骨＋奥まった炉心、9 本尖塔＆アーチの大聖堂王冠、立体彫り鉄仮面、4 段重ね湾曲スパイク肩甲＋鎖、16 分割ホロウグラウンド血溝＆刃こぼれ付き 6.4m ウルトラ大剣、6 列波打ち両面ボロマント＆引き裂き裾、頂点カラー AO 陰影焼き込みを実装。
  - **独立 JVM 全件走査実測**: `armor = 3,514` / `emissive = 193` / **合計 `3,707` クワッド**（＋`rockDebris = 48`、全 3,755 クワッドで NaN=0・非単位法線=0・退化/CCW破綻=0・UV範囲外=0）。
- **1024×1024 プロシージャル PBR 風アトラス（`AshvaldTextures.java`）**: `ATLAS_SIZE` を `512` → `1024` へ倍増し、鍛造ダマスカス鋼、燻し金フィリグリー彫刻、立体鉄仮面、Voronoi 溶岩炉心、ツイル織物ボロマント、古代ルーン発光血溝、鎖帷子を高精細化。
- **独立パトロール R4（`docs/audits/2026-12-09-B-209-patrol.md` セクション 6）**: **`PASS`**（**P0=0 / P1=0 / P2=2**、非ブロッカー軽微指摘のみ）。
- **Gradle テスト＆ビルド**: `:fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon` → **`BUILD SUCCESSFUL in 29s`**（20/20 tasks）。

### 実機 OpenGL 検証 v2（5 枚構成・2 連続 PASS）

| Run | 実行日時（JST） | 結果 | 所要時間 | スクショ枚数 | `fuguErrors` | `properties`/`ops` SHA-256 | レポート |
|---|---|---|---|---|---|---|---|
| v2 Run #1 | 2026-12-10 05:07:08 | **PASS**（EXIT 0） | 58.0s | 5 / 5 | 0 | `match=True` | `docs/audits/2026-12-09-B-209-evidence-shots/v2-run1-report.json` |
| v2 Run #2 | 2026-12-10 05:08:14 | **PASS**（EXIT 0） | 50.0s | 5 / 5 | 0 | `match=True` | `docs/audits/2026-12-09-B-209-evidence-shots/v2-run2-report.json` |

### v2 証拠スクリーンショット対応表（`docs/audits/2026-12-09-B-209-evidence-shots/`）
- `01-hunt-gui-5bosses.png`（1280×720, 392,225 B）: `/hunt` 5 ボス GUI
- `02-ashvald-phase1-front.png`（1280×720, 1,063,276 B）: Phase 1 全身ヒーロー構図（距離 5.4m・+16°・HP 10,000）
- `03-ashvald-cleave-aoe.png`（1280×720, 955,503 B）: 攻撃モーション＆地面赤 AoE 予兆（`redDisplays=32`）
- `04-ashvald-phase2-molten.png`（1280×720, 811,291 B）: Phase 2 溶鉄覚醒ヒーロー構図（距離 5.4m・-15°・HP 3,224/10,000）
- `05-ashvald-closeup-detail.png`（1280×720, 913,426 B）: Phase 2 上半身超至近距離クローズアップ（距離 2.9m・視線 +2.80m、王冠・鉄仮面・胸郭肋骨炉心・湾曲スパイク肩甲・大剣柄元）

---

## 5. 新ソウルライク HUD 一本化（2026-12-10 05:30）検証結果
- **サーバー UI 統一（`HuntService.java` / `HuntBossKit.java`）**: アシュヴァルド戦中の旧ハント ActionBar（`HuntHud.status` / `HuntHud.flash` 全 19 箇所）・旧バニラ中央巨大 Title（`warnNear`）・旧バニラ BossBar を完全抑止し、技予兆も含めて新しい専用ソウルライク HUD（`AshvaldBossHudOverlay`）へ一本化（既存 4 ボスは不変）。
- **独立パトロール**: R5（P1=2, P2=1 検出）→ 修正＆回帰テスト追加 → **R6 `PASS`（P0=0 / P1=0 / P2=0）**（`docs/audits/2026-12-09-B-209-patrol.md` セクション 8）。
- **Gradle＆実機 OpenGL 検証**: `:fugu-rpg:test :fugu-rpg:jar --rerun-tasks` `BUILD SUCCESSFUL in 17s`、`slot-2` 反映後 `real-client-test.ps1 -Scenario ashvald-boss` **PASS**（2026-12-10 05:30:20、`EXIT 0`, `screenshots=5`, `fuguErrors=0`, `properties`/`ops` SHA-256 一致、`v2-ui-clean-run2-report.json`）。

---

## 6. MC UI v2 石パネル `/hunt` ロビー刷新（2026-12-10 05:44）検証結果
- **サーバー＋純 Java 契約（`HuntLobbyCompanionBridge.java`, `HuntGui.java`, `FuguRpgPlugin.java`, `HuntLobbySnapshot.java`, `HuntLobbyProtocolCodec.java`, `HuntLobbyClientState.java`, `HuntLobbyLayoutMath.java`）**: `fugu:hunt_lobby_s2c`（`FHL1` v1）／`fugu:hunt_lobby_c2s`（`FHA1` v1）を新設。Companion 接続時はバニラチェストを開かず MC UI v2 石パネル画面へ直結（非対応クライアント時は既存 54 スロットチェストへフォールバック）。
- **Fabric 石パネル画面（`HuntLobbyNetworking.java`, `HuntLobbyScreen.java`）**: `McGuiChrome`＋`McUiPalette` による石パネル＋木製ヘッダー＋状況ストリップ＋5 ボス選択カード行＋2 カラム詳細ウェル（HP・報酬・技ガイド）＋下部石アクションボタン（戻る・闘技場へ・開始・投票・退出・OP 強制終了）＋キーボード操作（`ESC`/`1`〜`5`/`Enter`）。
- **独立パトロール R7（`docs/audits/2026-12-09-B-209-patrol.md` セクション 9）**: **`PASS`**（**P0=0 / P1=0 / P2=2**、非ブロッカー軽微指摘のみ）。
- **Gradle＆実機 OpenGL 検証**: `:fugu-rpg:test :fugu-rpg:jar :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks` すべて `BUILD SUCCESSFUL`、`slot-2` 反映後 `real-client-test.ps1 -Scenario ashvald-boss` **PASS**（2026-12-10 05:44:20、`EXIT 0`, `screenshots=5`, `fuguErrors=0`, `properties`/`ops` SHA-256 一致、`v2-stone-lobby-report.json`）。

---

## 7. 未実施・ユーザー承認待ち項目
- ユーザーによるスクリーンショット目視確認・実機プレイ感確認
- `main` ブランチへのマージおよび本番サーバー（`Desktop\26.2 - コピー`）・`pins.json`・`docs/STATUS.md` 更新（ユーザー承認後に実施）

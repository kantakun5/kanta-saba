# Batch B-243c-extra & B-243d: 追加外部 Paper 26.2 プラグイン（29+2 JAR）＆ クライアント Fabric 26.2 追加8 Mod — 総括・共通基盤＋6分割実行計画

- **状態**: `CLOSED PASS（共通基盤 B-243c-e0 完了・後続6分割は別セッション実行待ち）`（2026-12-20 一括起票・共通基盤 `B-243c-e0` 実装・ピン40件検証・静的10パターンPASS・自己テスト139/139 PASS・`slot-2` 基盤スモーク2連続PASS・独立パトロール4体 P0=0/P1=0・監査記録 [2026-12-20-B-243c-e0-foundation-verification](../audits/2026-12-20-B-243c-e0-foundation-verification.md)／実JAR検査反映：`MyFurniture` 必須依存 `ExecutableItems 7.26.12.8` を `runtimeSupportArtifacts` 追加、`Slumber 2.0.0` は Ignite Mixin Mod［0バイト `paper-plugin.yml`］のためピン保持＋`stageDisabled: true` とし `B-243c-e3` は Paper 標準 `pause-when-empty-seconds` を検証）
- **作成日**: 2026-12-20
- **前提・関連**:
  - `B-243a`（[B-243A-ENCHANT-AND-QOL-REBUILD](./B-243A-ENCHANT-AND-QOL-REBUILD.md)）：`LightningBoost`／`StopDropNRoll`／`NoEndermanGrief`／`FuelChunkLoader`／`InspectStickBridge` の5成分は既に `fugu-qol` ネイティブ実装済みのため外部JAR重複導入は行わない。一方、`Sleep` と `FarmAssist` は外部本家採用前提で `fugu-qol` から外してあったため `B-243c-e1` で導入する。
  - `B-243c` ＆ `B-243c-1`〜`6`（[B-243C-EXTERNAL-PAPER-PLUGINS](./B-243C-EXTERNAL-PAPER-PLUGINS.md) / [B-243C-6-BETA-UNIFICATION-AND-CLOSEOUT](./B-243C-6-BETA-UNIFICATION-AND-CLOSEOUT.md)）：先行31 JAR＋`InteractiveChat-PacketEvents`・LP 37権限・`Desktop\26.2 beta` 70 JAR配備まで全 `CLOSED PASS`。
  - 診断正本：
    - [2026-12-13-B-243-additional-34-links-audit](../audits/2026-12-13-B-243-additional-34-links-audit.md)
    - [2026-12-13-B-243-34-plugins-ingredients-breakdown](../audits/2026-12-13-B-243-34-plugins-ingredients-breakdown.md)
    - [2026-12-13-B-243-master-ingredient-decisions](../audits/2026-12-13-B-243-master-ingredient-decisions.md)
    - ※2026-12-13台帳 §3 見出しは「26 JAR」表記だが実表82〜110行は **29 Modrinth Paper JAR**［サーバー単独24本＋クライアント連携5本］であり、これに条件付き `NoLocatorBar` 1本＋`ProtocolLib` Jenkins Build `#779` 補助1本＋Fabric 8 Mod を加えた全39アーティファクトを漏れなく網羅することを明記する。29本（サーバー単独24本＝`B-243c-e1` 7本＋`B-243c-e2` 7本＋`B-243c-e3` 8本＋`B-243c-e4` 2本／クライアント連携5本＝`B-243d-1` 4本＋`B-243d-2` 1本）に条件付き1本＋補助1本を加えた「29+2 JAR」、Fabric側は `B-243d-1` 7 Mod＋`B-243d-2` 1 Modの計8 Modで全39アーティファクトとする。全39アーティファクトのピン固定は **`B-243c-e0` が単独オーナーとして一括完了** する契約とし、内訳は「Modrinth 38件（Paper 29＋条件付き予備 `NoLocatorBar` 1＋Fabric 8）＝Modrinth公式 SHA-512＋実ファイル SHA-256＋size 固定」＋「Jenkins CI 1件（`ProtocolLib.jar` Build `#779`）＝`B-243c-e0` 初回取得時に実ファイル size＋SHA-256＋SHA-512 を固定（`source: jenkins-ci`）」とする。
- **担当モジュール**: `distribution`（共通マニフェスト2件・ピン留め・静的検証・検証スロット用ステージ／復元・一時完全コピー検証・自己テスト・β横断統合）／`docs`（計画・監査）
- **保護境界（全サブバッチ共通絶対ルール）**:
  - 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`slot-1`（`Desktop\26.2`）、本番配布 `distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、先行確定済み `distribution/manifests/b243c-external-plugins.json`、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` は一切未接触・非出力。ボットは `fugubot1`〜`fugubot3` のみ（人間OP名5名不使用）。作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない。
  - **Gate 0 規律**: 各サブバッチは実装・実運用設定確定前に必ず計画書内の「Gate 0: 着手時ユーザー確認必須項目（いまの値 / 案 / 理由）」をユーザー確認してから設定値を確定する（勝手に数値を決めない）。
- **関連**: [PARALLEL-SESSIONS](../ops/PARALLEL-SESSIONS.md)

---

## 1. ゴール / 非ゴール

### ゴール

1. 追加29 Paper JAR＋条件付き `NoLocatorBar` 1本＋`ProtocolLib` `#779` 補助1本（計31 JAR）と Fabric 8 Mod（全39アーティファクト）を、既存 BOM および先行確定済み `b243c-external-plugins.json` と分離した**新規マニフェスト計2ファイル**（Paper側 `b243c-extra-plugins.json` 1ファイル＋Fabric側 `b243d-client-mods.json` 1ファイル）へ、Modrinth SHA-512＋実ファイル SHA-256 ピン付きで固定する。全39アーティファクトのピン固定は **`B-243c-e0` が単独オーナーとして一括完了** する契約とし、内訳は「Modrinth 38件（Paper 29＋条件付き予備 `NoLocatorBar` 1＋Fabric 8）＝Modrinth公式 SHA-512＋実ファイル SHA-256＋size 固定」＋「Jenkins CI 1件（`ProtocolLib.jar` Build `#779`）＝`B-243c-e0` 初回取得時に実ファイル size＋SHA-256＋SHA-512 を固定（`source: jenkins-ci`）」とする。後続の `B-243c-e1`〜`e4`・`B-243d-1`〜`2` 各サブバッチは **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加することで、別セッション並列時の `distribution` ファイル競合をゼロにする。`NoLocatorBar-v2.jar` は `B-243c-e0` でマニフェストピン固定は必ず行い（`conditional: true`）、`B-243c-e1` では Paper 26.2 標準 gamerule で不足する場合のみステージ投入する。
2. 共通基盤 `B-243c-e0`（ピン／静的検証／ステージ／ライブ検証／自己テストの共通スクリプト群）を整備し、6つの実行分割（`B-243c-e1`〜`e4`、`B-243d-1`〜`d2`）を別セッション・専用 worktree で並行実行できる状態にする。
3. 高リスク2本（`No Build Limit`、`AdvancedReplay`）は隔離検証対象に含め、slot-2 本体・β本体への直接投入を禁止した一時完全コピー環境でのみ実測し、採用可否判定ゲートに付す。

### 非ゴール

- 本番配備・本番 BOM 変更（`26.2 - コピー`・`pins.json`・`artifacts.lock.json`・本番用 `stage-prod-26.2.ps1` 本番経路）は、別バッチ・別会話の明示 OK 時のみ。
- 先行確定済み `distribution/manifests/b243c-external-plugins.json` および B-243c 先行31 JAR群の再変更。
- `B-243a` で `fugu-qol` ネイティブ実装済みの5成分（`LightningBoost`／`StopDropNRoll`／`NoEndermanGrief`／`FuelChunkLoader`／`InspectStickBridge`）の外部JAR重複導入。
- Fugu Java モジュールの無関係な改修、ゲーム内仕様・価格・確率の無断変更、ユーザー実機目視の代替主張。

---

## 2. 全体構成マップ表（共通基盤 `B-243c-e0` ＋ 6実行分割）

| # | Split | 子計画書 | 内容 | 件数 |
|---|---|---|---|---:|
| 0 | **B-243c-e0** | 本計画書（共通基盤フェーズ） | **新規マニフェスト計2ファイル**（Paper側 `b243c-extra-plugins.json` 1ファイル＋Fabric側 `b243d-client-mods.json` 1ファイル）＋共通スクリプト5本のピン固定・検証基盤整備 | **新規マニフェスト計2ファイル**（Paper側 `b243c-extra-plugins.json` 1ファイル＋Fabric側 `b243d-client-mods.json` 1ファイル）、スクリプト5本 |
| 1 | **B-243c-e1** | [B-243C-E1-LIFE-FARM-BUILD-LIGHT](./B-243C-E1-LIFE-FARM-BUILD-LIGHT.md) | 生活・農業・建築軽量7 Paper JAR＋条件付き `NoLocatorBar`＋TAB `enable-collision: false` | 7（＋条件付き1） |
| 2 | **B-243c-e2** | [B-243C-E2-GIMMICK-STORAGE-CARRY](./B-243C-E2-GIMMICK-STORAGE-CARRY.md) | 建築ギミック・運搬整頓・管理倉庫7 Paper JAR＋Fugu施設/商人/看板店/カスタムGUI保護 | 7 |
| 3 | **B-243c-e3** | [B-243C-E3-FURNITURE-WORLD-OPTIMIZE](./B-243C-E3-FURNITURE-WORLD-OPTIMIZE.md) | 3D家具・構造物生成・省エネ＆最適化8 Paper JAR＋`B-219` 統合RP共存・Fuguペット/3D表示/ボス保護 | 8 |
| 4 | **B-243c-e4** | [B-243C-E4-HIGHRISK-ISOLATED-TRIALS](./B-243C-E4-HIGHRISK-ISOLATED-TRIALS.md) | 特例高リスク隔離検証2 Paper JAR＋`ProtocolLib` `#779` 1 JAR（採用可否判定ゲート） | 2＋補助1 |
| 5 | **B-243d-1** | [B-243D-1-CLIENT-FABRIC-CORE-AND-PAIRS](./B-243D-1-CLIENT-FABRIC-CORE-AND-PAIRS.md) | クライアント Fabric 基盤3 Mod＋連携4ペア（Fabric 4 Mod × Paper 4 JAR） | Fabric 7＋Paper 4 |
| 6 | **B-243d-2** | [B-243D-2-VOXY-LOD-AND-BETA-PACK](./B-243D-2-VOXY-LOD-AND-BETA-PACK.md) | 超遠景 `Voxy`（Fabric）× `Voxy Server Side`（Paper）検証＋合格分の `Desktop\26.2 beta` 横断統合 | Fabric 1＋Paper 1 |
| 合計 | | | Paper 29＋条件付き1＋補助1（計31 JAR）／Fabric 8 Mod（全39アーティファクト） | **39** |

### 2.1 `B-243c-e0`（本計画書の共通基盤フェーズ）

- **新規マニフェスト計2ファイル**（Paper側 `b243c-extra-plugins.json` 1ファイル＋Fabric側 `b243d-client-mods.json` 1ファイル）：新規 `distribution/manifests/b243c-extra-plugins.json`（Paper 29＋条件付き1＋`ProtocolLib` `#779` 補助1）＆ `distribution/manifests/b243d-client-mods.json`（Fabric 8 Mod）の Modrinth SHA-512＋実ファイル SHA-256 ピン固定。全39アーティファクトのピン固定は **`B-243c-e0` が単独オーナーとして一括完了** する契約とし、内訳は「Modrinth 38件（Paper 29＋条件付き予備 `NoLocatorBar` 1＋Fabric 8）＝Modrinth公式 SHA-512＋実ファイル SHA-256＋size 固定」＋「Jenkins CI 1件（`ProtocolLib.jar` Build `#779`）＝`B-243c-e0` 初回取得時に実ファイル size＋SHA-256＋SHA-512 を固定（`source: jenkins-ci`）」とする。後続の `B-243c-e1`〜`e4`・`B-243d-1`〜`2` 各サブバッチは **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加することで、別セッション並列時の `distribution` ファイル競合をゼロにする。`NoLocatorBar-v2.jar` は `B-243c-e0` でマニフェストピン固定は必ず行い（`conditional: true`）、`B-243c-e1` では Paper 26.2 標準 gamerule で不足する場合のみステージ投入する。
- `pin-b243c-extra.ps1` / `verify-b243c-extra-static.ps1` / `b243c-extra-stage.ps1` / `verify-b243c-extra.ps1`（`-Split` および一時完全コピー検証 `-UseIsolatedCopy` 対応）/ `test-b243c-extra.ps1`（すべて純粋ASCII・PS 5.1）を整備する。
- 先行 `distribution/manifests/b243c-external-plugins.json` は編集しない。証跡 JSON は UTF-8 BOM なしとし、Windows PowerShell 5.1 で読む場合は `Get-Content -Raw -Encoding UTF8` を使う。

### 2.2 `B-243c-e1`（`./B-243C-E1-LIFE-FARM-BUILD-LIGHT.md`）

- 生活・農業・建築軽量 7 Paper JAR（`lib-5555ff`, `Sleep`, `FarmAssistReboot`, `Universal Cutter`, `Leash Fences`, `Custom Breed Cooldown`, `Bigger Stack Size`）＋条件付き `NoLocatorBar`（`B-243c-e0` でマニフェストピン固定は必ず行い（`conditional: true`）、`B-243c-e1` では Paper 26.2 標準 gamerule で不足する場合のみステージ投入する）＋`TAB` `enable-collision: false`。`B-243c-e1` は **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加することで、別セッション並列時の `distribution` ファイル競合をゼロにする。

### 2.3 `B-243c-e2`（`./B-243C-E2-GIMMICK-STORAGE-CARRY.md`）

- 建築ギミック・運搬整頓・管理倉庫 7 Paper JAR（`BigDoors`, `WorldEditDisplay`, `SignManager`, `SimpleCarryOn`, `ChestSorter`, `Simple Enderchest`, `Open Inventory`）＋Fugu施設/商人/看板店/カスタムGUI保護。

### 2.4 `B-243c-e3`（`./B-243C-E3-FURNITURE-WORLD-OPTIMIZE.md`）

- 3D家具・構造物生成・省エネ＆最適化 8 Paper JAR（`SCore`, `MyFurniture`［＋`runtimeSupportArtifacts`: 無料版 `ExecutableItems 7.26.12.8` `g8Zwnnmn`/`ckmYYIBv`］, `BetterStructures`［先行 `WorldEdit` 依存］, `Slumber`［0バイト `paper-plugin.yml` / Ignite Mixin Mod のためピン保持＋`stageDisabled: true`、`B-243c-e3` では Paper 標準 `pause-when-empty-seconds` を検証］, `AntiRedstoneClock-Remastered`, `StackMob`, `UltraChunkCollector`, `ClearLaggEnhanced`）＋`B-219` 統合RP共存・Fuguペット/3D表示/ボス保護。

### 2.5 `B-243c-e4`（`./B-243C-E4-HIGHRISK-ISOLATED-TRIALS.md`）

- 特例高リスク隔離検証 2 Paper JAR＋`ProtocolLib` `#779` 1 JAR（`No Build Limit`, `AdvancedReplay`＋`ProtocolLib`）。
- **`slot-2` 本体・`Desktop\26.2 beta` 本体への直接投入絶対禁止**。`%LOCALAPPDATA%\Temp\opencode\` 一時完全コピー環境専用で、不可逆Y=2032変換・RAM・地図影響および `ProtocolLib`×`PacketEvents` 並存・録画負荷を実測し、採用可否判定ゲートに付す。一時コピー元は `stage-beta-26.2.ps1 -Target <tempDir>` による新規クリーン一時ステージ環境（本番 `26.2 - コピー` や `slot-1`、リース未取得の稼働中 `slot-2` からのコピーは禁止）とする。

### 2.6 `B-243d-1`（`./B-243D-1-CLIENT-FABRIC-CORE-AND-PAIRS.md`）

- クライアント Fabric 基盤3 Mod（`Sodium`, `YACL`, `Fabric Language Kotlin`）＋連携4ペア（Fabric 4 Mod × Paper 4 JAR：`Swinging Lanterns`, `Better Boat Movement`, `Freecam (Fair Play)`, `NotEnoughGlints`）。
- `-Dfabric.addMods` 一時注入での `real-client-test.ps1` 2連続PASS＋OpenGLスクショ Visual QA。

### 2.7 `B-243d-2`（`./B-243D-2-VOXY-LOD-AND-BETA-PACK.md`）

- 超遠景 `Voxy 0.2.19-beta`（Fabric）× `Voxy Server Side 0.24.0`（Paper）実クライアント2連続検証・LOD容量/帯域制御＋合格分の `Desktop\26.2 beta` 横断統合＆非本番βクライアントMod構成出力。

---

## 3. ロックした判断（共通基盤）

1. **既存 BOM と分離**: 本バッチの正本は新規 `b243c-extra-plugins.json`（Paper）および `b243d-client-mods.json`（Fabric）。`distribution/client-installer/pins.json`・`distribution/artifacts.lock.json`・先行確定済み `distribution/manifests/b243c-external-plugins.json`・`distribution/scripts/stage-prod-26.2.ps1` は変更しない。
2. **ハッシュ・単独オーナーシップ**: 全39アーティファクトのピン固定は **`B-243c-e0` が単独オーナーとして一括完了** する契約。内訳は「Modrinth 38件（Paper 29＋条件付き予備 `NoLocatorBar` 1＋Fabric 8）＝Modrinth公式 SHA-512＋実ファイル SHA-256＋size 固定」＋「Jenkins CI 1件（`ProtocolLib.jar` Build `#779`）＝`B-243c-e0` 初回取得時に実ファイル size＋SHA-256＋SHA-512 を固定（`source: jenkins-ci`）」。Modrinth API の公式 `sha512` と実取得ファイルの `sha256` の両方を記録・検証。サイズ・ファイル名・URL も一致必須。`ProtocolLib` は Jenkins Build `#779` を補助1本として固定する。後続の `B-243c-e1`〜`e4`・`B-243d-1`〜`2` 各サブバッチは **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加することで、別セッション並列時の `distribution` ファイル競合をゼロにする。`NoLocatorBar-v2.jar` は `B-243c-e0` でマニフェストピン固定は必ず行い（`conditional: true`）、`B-243c-e1` では Paper 26.2 標準 gamerule で不足する場合のみステージ投入する。
3. **分割キー**: 各 artifact の `split` は上表固定。未知 Split は拒否する。
4. **高リスク隔離**: `B-243c-e4` の2本＋`ProtocolLib` は `slot-2` 本体・`Desktop\26.2 beta` 本体へ直接投入しない。一時完全コピー検証 `-UseIsolatedCopy` を必須とし、採用可否は実測結果をもって判定ゲートに付す。一時コピー元は `stage-beta-26.2.ps1 -Target <tempDir>` による新規クリーン一時ステージ環境（本番 `26.2 - コピー` や `slot-1`、リース未取得の稼働中 `slot-2` からのコピーは禁止）とする。
5. **既存設定保持**: 既存プラグイン設定ディレクトリは上書きしない。新規プラグインの安全側テンプレートのみ配置し、対象 split 分だけコピーする。`TAB` の `enable-collision` 等の既存設定連動変更は Gate 0 確認後の最小差分に限る。
6. **記録制限**: 作業ブランチでは計画書・監査記録のみ更新。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は `main` 統合時に別途。

---

## 4. 推奨実行順序・並列可否

- `B-243c-e0`（共通基盤）完了・`main`統合後、`B-243c-e1`〜`e4` と `B-243d-1` はマニフェスト・設定ディレクトリ非重複のため別セッション並列着手可（ただし `slot-2` / `gui-client` 実機検証は `fugu-coord.ps1` 予約キュー直列、`B-243c-e4` は一時コピー環境＋別ポートのため `slot-2` 非占有でも実行可、`B-243d-2` は `B-243d-1` の `Sodium` 合格後に実施し最後にβ横断統合）。後続の `B-243c-e1`〜`e4`・`B-243d-1`〜`2` 各サブバッチは **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加することで、別セッション並列時の `distribution` ファイル競合をゼロにする。

---

## 5. 手順（共通基盤 `B-243c-e0`）

1. 本計画書および6分割計画書（`B-243c-e1`〜`e4`、`B-243d-1`〜`d2`）を起票する。
2. 共通基盤を実装する（マニフェスト2件のピン固定、共通スクリプト5本の整備）。
3. 指揮官検証: ピン検証→静的検証→自己テスト→基盤スモークのライブ2回連続 PASS、SHA-256 完全復元・リース解放を確認する。
4. 独立パトロール4体（Read-Only・新規・Ember×3＋SubQ Savant×1）で共通基盤・保護境界を確認し P0=0/P1=0 とする。
5. 監査記録を作成し本共通基盤フェーズを `CLOSED PASS` 化して `main` 統合する。6分割はそれぞれの子計画書を指定して別セッションで実行する（下記依頼文）。

## 6. 完了条件（共通基盤 `B-243c-e0`）

- [x] **新規マニフェスト計2ファイル**（Paper側 `b243c-extra-plugins.json` 1ファイル＋Fabric側 `b243d-client-mods.json` 1ファイル）に全39アーティファクト（＋ユーザー確認済み `runtimeSupportArtifacts` `ExecutableItems 7.26.12.8` 1件）がピン付きで固定され、本番・先行確定 BOM が未変更である（ピン固定は **`B-243c-e0` が単独オーナーとして一括完了** し、内訳は「Modrinth 38件（Paper 29＋条件付き予備 `NoLocatorBar` 1＋Fabric 8）＝Modrinth公式 SHA-512＋実ファイル SHA-256＋size 固定」＋「Jenkins CI 1件（`ProtocolLib.jar` Build `#779`）＝`B-243c-e0` 初回取得時に実ファイル size＋SHA-256＋SHA-512 を固定（`source: jenkins-ci`）」。後続の `B-243c-e1`〜`e4`・`B-243d-1`〜`2` 各サブバッチは **新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**ため、各自専用の設定ディレクトリ `distribution/configs/b243c-extra/<split>/`（またはプラグイン名別非重複サブフォルダ）のみを追加する契約である）
- [x] 共通スクリプト5本（すべて純粋ASCII・PS 5.1）が `-Split` 対応し、`verify-b243c-extra.ps1` が一時完全コピー検証 `-UseIsolatedCopy` に対応する
- [x] ピン検証・静的検証・自己テスト（`139/139 PASS`）が PASS し、基盤スモーク（`-Split B-243c-e0`, `slot-2`, `lease-2edc1a489e3e`）が2回連続 PASS・SHA-256 完全復元（`plugins` 421ファイル＋外部台帳＋`server.properties`/`ops.json`）・リース解放を確認する
- [x] 独立パトロール4体 P0=0/P1=0（[2026-12-20-B-243c-e0-foundation-verification](../audits/2026-12-20-B-243c-e0-foundation-verification.md)）、監査記録・共通基盤 CLOSED・`main` 統合・片付け完了
- **未検証明記**: 6分割の実プラグイン／実Mod投入・機能検証・監査は各分割セッションで実施する。本計画書起票時点では未着手である。本番配備・ユーザー実機目視は未実施である。

---

## 7. 各分割セッションへの依頼文（テンプレート）

```
B-243c-extra / B-243d の <Split ID> を実装・検証してください（共通基盤スクリプト・**新規マニフェスト2ファイルは `B-243c-e0` 単独オーナーとし、各分割サブバッチでは編集禁止（`-VerifyOnly` 検証のみ）**。必要な修正は最小限にとどめ、他分割セッションと distribution を同時編集しない）。
計画書: docs/batches/<子計画書>.md（親: docs/batches/B-243C-EXTRA-OVERVIEW.md）
最新 main から専用 worktree/ブランチを作成し lane-register（distribution,docs / Batch <Split ID>）。
着手前に計画書内の Gate 0（いまの値 / 案 / 理由）をユーザー確認し、確認後に設定値を確定すること。
共通基盤の pin / verify-static / verify wrapper を -Split <Split ID>（wrapper は -EvidenceDir "docs\audits\2026-12-20-<split>-evidence" を明示、B-243c-e4 のみ -UseIsolatedCopy）で実行し、
ピン検証→静的検証→slot-2（競合時slot-3。B-243c-e4 は slot-2 非占有の一時完全コピー環境のみ、slot-2 本体・Desktop\26.2 beta 本体への直接投入禁止）で2回連続ライブPASS→SHA-256復元→リース解放→証跡保存→
独立パトロール4体（Ember×3＋SubQ Savant×1）P0=0/P1=0→監査記録・計画CLOSED→main統合・片付けまで。
本番（26.2 - コピー）・slot-1 (Desktop\26.2)・pins.json・artifacts.lock.json・stage-prod-26.2.ps1・先行 b243c-external-plugins.json・他Splitには触れないこと。ボットは fugubot1〜fugubot3 のみ（人間OP名5名不使用）。
証跡JSONはBOMなしUTF-8（PS5.1では -Encoding UTF8 で読む）。
```

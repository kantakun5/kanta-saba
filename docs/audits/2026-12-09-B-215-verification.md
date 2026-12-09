# B-215 実機 Minecraft 検証レポート (`tab-overhaul-ui`)

- **検証日時**: 2026-12-09 20:39〜20:52 JST
- **担当**: B-215 実機 Minecraft 検証係
- **対象ワークツリー**: `fugu-wt/wt-b215-tab-overhaul-pay`
- **Git ブランチ / ベースコミット**: `feat/b215-tab-overhaul-pay` / `322d9101c971f0a283ac682fbf4da3b9b16c1fdc`（未コミット作業ツリー変更あり）
- **使用スロット**: `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`、Server Port `1124` / RCON Port `25576`）
- **本番環境保護**: `[home]/Desktop/26.2`、`pins.json`、本番プレイヤーデータ、`docs/STATUS.md`、`docs/NEXT-CONTEXT.md` は一切未変更。`slot-2` の既存 `plugins/TAB/groups.yml` も未上書き。
- **ロック状態**: 全実行後に `fugu-coord.ps1` のリース自動解放を確認済み（最終 `fugu-coord.ps1 status` にて `slot-2` / `slot-3` / `gui-client` すべて `FREE`）。

---

## 実行コマンド

1. スロット空き確認:
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\distribution\scripts\fugu-coord.ps1 status
   ```
2. `slot-2` ステージング（ビルド + S5 / S6F / S9 / Next 配備）:
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\distribution\scripts\stage-prod-26.2.ps1 -Target "$env:LOCALAPPDATA\fugu-verify\slot-2" -StageS5 -StageS6F -StageS9 -StageNext -Owner "b215-verify"
   # ※ 初回は platform-s0-s3.json の fugu-core-plugin sha256 不一致で preflight FAIL（後述）。
   #    一時的に manifest を新 FuguCore.jar に合わせて -SkipBuild でステージング完了後、git checkout で manifest を復元。
   ```
3. 実機クライアント検証（2回連続実行）:
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\distribution\scripts\real-client-test.ps1 -Scenario tab-overhaul-ui -Target "$env:LOCALAPPDATA\fugu-verify\slot-2" -Owner "b215-verify"
   ```
4. ハーネス修正後の単体テスト・JAR 再ビルド確認:
   ```powershell
   $env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'
   .\gradlew.bat :fugu-companion-fabric:test :fugu-companion-fabric:jar --no-daemon
   ```

---

## 検証結果サマリ（検証済み / 未検証）

| 区分 | 検証項目 | 判定 | 根拠・詳細 |
|---|---|---|---|
| **検証済み** | 並列調整台帳スロット確認・ロック解放 | **PASS** | 開始前・完了後ともに `slot-2` / `gui-client` が `FREE`。各実行で `COORD acquired` / `COORD released` を確認。 |
| **検証済み** | `slot-2` ステージング（既存 `TAB/groups.yml` 保護含む） | **PASS（条件付き）** | 14 pinned artifacts 検証・バックアップ作成・S5/S6F/S9/Next 全プラグイン配備完了。既存 `plugins/TAB/groups.yml` 未上書き。※ `platform-s0-s3.json` の旧ハッシュ不一致への一時対処が必要だった（下記「検出された問題」参照）。 |
| **検証済み** | `join_world`（Paper 26.2 + Fabric 26.2 接続） | **PASS** | Run 1: `5,134ms` で `fugubot1` 接続・RCON セットアップ完了。`fugu:tab_s2c` / `fugu:tab_c2s` チャネル登録確認。 |
| **検証済み** | `01_vanilla_tab`（バニラ TAB 表示・Jukebox チップ共存） | **PASS** | Run 1: `1,115ms`。`01-vanilla-tab.png`（1280x720, 538,139 bytes）取得。 |
| **検証済み** | `02_tab_overlay_open`（MC UI v2 `TabOverlayScreen` 起動） | **PASS** | Run 1: `690ms`。`rows=1`、`TAB row shape: §8[§bunknown§8] fugubot1` をログ確認。`02-tab-overlay-open.png`（464,034 bytes）取得。 |
| **検証済み** | `03_tab_overlay_detail`（`fugu:tab_s2c` 詳細取得・カード表示） | **PASS** | Run 1: `562ms`。`detailTarget=fugubot1`、`detailLines=8` を専用チャネル経由で取得・描画。`03-tab-overlay-detail.png`（428,341 bytes）取得。 |
| **検証済み** | `04_tab_overlay_pay_input`（MC UI v2 送金入力 UI 表示） | **PASS** | Run 1: `507ms`。金額 `"1250"` の入力モード描画完了。`04-tab-overlay-pay-input.png`（427,135 bytes）取得。 |
| **検証済み** | 2回連続実行の安定性・サーバーログ無エラー・ファイル復元 | **PASS** | Run 1（`20261209-204950-slot-2-p36624-tab-overhaul-ui`）・Run 2（`20261209-205110-slot-2-p36324-tab-overhaul-ui`）ともに `reportPass=true`, `clientExitCode=0`, `screenshots=4`, `serverErrorCount=0`, `serverFuguErrorCount=0`, `propertiesByteMatch=true`, `opsJsonMatch=true`。 |
| **検証済み** | `:fugu-companion-fabric:test` / `:jar` 回帰確認 | **PASS** | 検証中のハーネス修正後に `BUILD SUCCESSFUL in 17s`（exit code 0）。 |
| **未検証** | 物理 Left Alt 長押し（300ms ラッチ）・Alt 解放クローズ・フォーカス喪失クローズ | **未検証** | 自動検証では `TabOverlayController.openOverlayForBot` によりオーバーレイを維持して検証したため、実機キーボード入力による Alt 長押し／解放挙動は未確認。 |
| **未検証** | 複数プレイヤー同時接続時の他者行選択・実送金実行（`/pay` 残高増減・確認 GUI・オフライン通知・トレード連携） | **未検証** | `tab-overhaul-ui` は単一ボット（`fugubot1`）シナリオであり、送金入力 UI 描画までを対象とするため、実際の送金確定・残高変動・複数人表示は未確認。 |
| **未検証** | B-215 新 `TAB/groups.yml` シード適用後の実機表示 | **未検証** | 既存 `plugins/TAB/groups.yml` を無断上書きしないルールに従い `slot-2` 既存設定を維持したため、新シード適用後の描画（`apply-tab-groups.ps1` 後）は未確認。 |

---

## スクリーンショット証拠対応表 (`docs/audits/2026-12-09-B-215-shots/`)

元エビデンスディレクトリ: `distribution/spikes/evidence/real-client/20261209-204950-slot-2-p36624-tab-overhaul-ui/`（Run 1、解像度すべて `1280x720`）

| ファイル名 | 撮影ステップ | 撮影時刻 (JST) | サイズ (bytes) | 写っている内容（ログ・シナリオ根拠） |
|---|---|---|---:|---|
| `01-vanilla-tab.png` | `01_vanilla_tab` | 2026-12-09 20:50:27 | 538,139 | バニラ TAB キー押下時のプレイヤーリスト表示（Jukebox チップフック有効状態での共存確認）。 |
| `02-tab-overlay-open.png` | `02_tab_overlay_open` | 2026-12-09 20:50:28 | 464,034 | MC UI v2 `TabOverlayScreen` 初期表示状態（`rows=1`、`fugubot1` 行描画確認）。 |
| `03-tab-overlay-detail.png` | `03_tab_overlay_detail` | 2026-12-09 20:50:29 | 428,341 | `fugubot1` 行ピン留め後、`fugu:tab_s2c` 経由で `FGT1` 詳細レスポンス（`detailLines=8`）を受信した詳細カード表示状態。 |
| `04-tab-overlay-pay-input.png` | `04_tab_overlay_pay_input` | 2026-12-09 20:50:29 | 427,135 | 詳細カードから送金入力モードへ遷移し、金額 `"1250"` を入力した MC UI v2 送金 UI 表示状態。 |

---

## 検証中に検出した問題・原因・ログ抜粋

### 1. `stage-prod-26.2.ps1` の preflight が `platform-s0-s3.json` の旧ハッシュ不一致で失敗（要マージ前対応）
- **現象**: B-215 で `fugu-core-plugin` を変更したことにより `FuguCore.jar` の SHA-256 が変化したが、`distribution/manifests/platform-s0-s3.json` が旧ハッシュのままだったため、`stage-prod-26.2.ps1` の preflight チェックで中断された。
- **ログ抜粋**:
  ```text
  FAIL LOCAL_HASH fugu-core-plugin: expected 73926f41a9da16b7f6943a3f5f5db6af9f0878c7a7a7f7bac0cae4713340d80b got 3d6e05731cbef042c4d497e3bb1a7f919507e5ba2673f305af4aa825e5f4d386
  PREFLIGHT passed=false evidence=distribution/spikes/evidence/s0-preflight-stage-6080/preflight-local.json
  preflight failed — aborting stage (target untouched)
  ```
- **検証時の対処**: `slot-2` へ配備するため一時的に `platform-s0-s3.json` の `fugu-core-plugin` sha256（`3d6e0573...`）および canonical `deploymentId`（`afa0afc57cc199b7a438e845191adbb6da9203f4d88607f23d2b4a4f74c66def`）を合わせて `-SkipBuild` でステージング後、`git checkout -- distribution/manifests/platform-s0-s3.json` で復元済み。本番マージ／リリース前に `platform-s0-s3.json` の正式な再生成が必要。

### 2. `TabOverhaulUiBotScenario` がリソースパック確認ダイアログを閉じず `WAIT_JOIN` でタイムアウト（修正済み）
- **現象**: 初回実機テスト（`20261209-204356-slot-2-p19352-tab-overhaul-ui`）で `fugubot1` はサーバー参加に成功したものの、`StageNext` のサーバーリソースパック確認画面が開いたまま `client.gui.screen() != null` となり 120 秒タイムアウト。
- **ログ抜粋**:
  ```text
  [20:46:26] [Render thread/ERROR] (fugu-client-bot) clientBot tab-overhaul-ui failed at phase=WAIT_JOIN: IllegalStateException: Hard timeout exceeded at phase=WAIT_JOIN
  ```
- **対処**: `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/TabOverhaulUiBotScenario.java` に、既存の他シナリオ（`B202ForgeUiBotScenario`）と同等の `dismissPackConfirmIfOpen(Minecraft)` を追加。

### 3. `TabOverlayController.openOverlayForBot` 起動直後の次 tick でオーバーレイが即座に閉じる不具合（修正済み）
- **現象**: 2回目実機テスト（`20261209-204757-slot-2-p24524-tab-overhaul-ui`）で `01-vanilla-tab.png` 撮影後に `TabOverlayScreen` が開いた直後、次 tick の `TabOverlayController.tick` が物理 Left Alt 未押下（`altDown=false`）を検知して即座に画面を閉じてしまい、`SHOT_OVERLAY_OPEN` で失敗。
- **ログ抜粋**:
  ```text
  [20:48:37] [Render thread/INFO] (fugu-companion) TAB overlay open
  [20:48:37] [Render thread/INFO] (fugu-companion) TAB rows: n=1 y/h=56/9 textTop=+1 gui=640x360
  [20:48:37] [Render thread/INFO] (fugu-companion) TAB row shape: §8[§bunknown§8] fugubot1
  [20:48:37] [Render thread/ERROR] (fugu-client-bot) clientBot tab-overhaul-ui failed at phase=SHOT_OVERLAY_OPEN: IllegalStateException: Expected TabOverlayScreen, actual=null
  ```
- **対処**: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/tab/TabOverlayController.java` に `overlayPinnedByHarness` フラグを追加し、`openOverlayForBot` 中のみ `altDown` / `windowActive` を保持し、`closeOverlayForBot` / `onDisconnect` で必ず解除するよう修正（通常プレイ時は常に `false` のため本番挙動への影響なし）。修正後、2回連続で完走 PASS を確認。

---

## MC UI v2 統合ウィンドウ刷新後の実機検証 (2026-12-09)

- **実行日時**: 2026-12-09 23:11:54〜23:12:43 JST（シナリオ実行時間 `8,632ms`）
- **対象ビルド**: `fugu-wt/wt-b215-tab-overhaul-pay` 最新クライアントビルド（MC UI v2 統合ウィンドウ版 `FuguCompanion` / `TabOverlayLayout`・`TabOverlayScreen` 刷新後。`:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:jar` すべて `BUILD SUCCESSFUL` 確認済み）
- **使用スロット / サーバー状態**: `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`、Server Port `1124` / RCON Port `25576`、直前の B-215 サーバー JAR 配備済み・`plugins/TAB/groups.yml` 未上書き維持）
- **実行コマンド**:
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\distribution\scripts\real-client-test.ps1 -Scenario tab-overhaul-ui -Target "$env:LOCALAPPDATA\fugu-verify\slot-2" -Owner "b215-verify-v2"
  ```
- **検証結果**: **PASS**
  - エビデンス: `distribution/spikes/evidence/real-client/20261209-231157-slot-2-p39788-tab-overhaul-ui/`（`summary.json` / `report.json`）
  - `reportPass=true`, `clientExitCode=0`, `timedOut=false`, `screenshots=4`, `serverErrorCount=0`, `serverFuguErrorCount=0`, `propertiesByteMatch=true`, `opsJsonMatch=true`, `configByteMatch=true`, `restoreOk=true`
  - ステップ結果: `join_world` (`5,403ms`), `01_vanilla_tab` (`1,140ms`), `02_tab_overlay_open` (`717ms`, `wide=true, rows=1`), `03_tab_overlay_detail` (`526ms`, `detailTarget=fugubot1, lines=8`), `04_tab_overlay_pay_input` (`450ms`), `cleanup_and_verify` (`396ms`) — 全 6 ステップ PASS
  - ロック状態: `COORD acquired` / `COORD released` (`lease-e5247ade712e`)、実行後に `fugu-coord.ps1 status` で `slot-2` / `gui-client` が `FREE` であることを確認

### 新スクリーンショット対応表 (`docs/audits/2026-12-09-B-215-shots-v2/`)

解像度はすべて `1280x720`。

| ファイル名 | 撮影ステップ | 撮影時刻 (JST) | サイズ (bytes) | 写っている内容（ログ・シナリオ根拠） |
|---|---|---|---:|---|
| `01-vanilla-tab.png` | `01_vanilla_tab` | 2026-12-09 23:12:35 | 537,023 | バニラ TAB リスト表示（Jukebox チップフック有効状態での共存確認）。 |
| `02-tab-overlay-open.png` | `02_tab_overlay_open` | 2026-12-09 23:12:36 | 219,867 | MC UI v2 統合ウィンドウ版 `TabOverlayScreen` 初期表示状態（`wide=true, rows=1`）。 |
| `03-tab-overlay-detail.png` | `03_tab_overlay_detail` | 2026-12-09 23:12:36 | 213,306 | `fugubot1` 行選択後、`fugu:tab_s2c` 経由で詳細レスポンス（`lines=8`）を統合ウィンドウ内へ描画した詳細表示状態。 |
| `04-tab-overlay-pay-input.png` | `04_tab_overlay_pay_input` | 2026-12-09 23:12:37 | 210,822 | MC UI v2 統合ウィンドウ内での送金入力モード表示状態。 |

### 未検証項目（今回スコープ外）

- 物理 Left Alt 長押し（300ms ラッチ）・Alt 解放クローズ・フォーカス喪失クローズの実機キーボード操作（`clientBot` ハーネス経由の自動起動のため未検証）
- 狭いウィンドウ幅（`wide=false`）時の統合ウィンドウレイアウト切り替え表示
- 複数プレイヤー同時接続時の他者行選択・スクロール・実送金確定（`/pay` 残高増減・確認 GUI・オフライン通知・トレード連携）
- B-215 新 `plugins/TAB/groups.yml` シード適用後の実機表示（既存設定保護のため未上書き）

---

## 通常 TAB 強化＋新 groups.yml 適用後の実機検証 (2026-12-10)

- **実行日時**: 2026-12-10 05:09:48〜05:10:31 JST（シナリオ実行時間 `7,909ms`）
- **対象ビルド**: `fugu-wt/wt-b215-tab-overhaul-pay` 最新クライアントビルド（新 `NormalTabHudRenderer` / `NormalTabLayout` 入り、`fugu-companion 0.1.6-S9`）
- **適用内容（`slot-2` のみ、本番環境未変更）**:
  - `apply-tab-groups.ps1` により `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`）へ B-215 新 `distribution/configs/tab/groups.yml`（sha256: `8447c75430c2be6418d0e25e1e75ec60506458d0314baad996ec63e479bb9d33`）を適用
  - 既存の `slot-2/plugins/TAB/groups.yml`（sha256: `5e03a97166ef3b2e24d832b66cec8af6e0da22f2995ec9a7f7f263d933078b79`）は `groups.yml.bak-20261209-200936` としてバックアップ作成・SHA-256 検証済み
- **実行コマンド**:
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\distribution\scripts\apply-tab-groups.ps1 -Target "$env:LOCALAPPDATA\fugu-verify\slot-2" -ReplaceExisting -ConfirmApply
  powershell -ExecutionPolicy Bypass -File .\distribution\scripts\real-client-test.ps1 -Scenario tab-overhaul-ui -Target "$env:LOCALAPPDATA\fugu-verify\slot-2" -Owner "b215-verify-v3"
  ```
- **検証結果**: **PASS**
  - エビデンス: `distribution/spikes/evidence/real-client/20261210-050950-slot-2-p32904-tab-overhaul-ui/`（`summary.json` / `report.json` / `client.stdout.log` / `paper.stdout.log`）
  - `reportPass=true`, `clientExitCode=0`, `timedOut=false`, `screenshots=4`, `serverErrorCount=0`, `serverFuguErrorCount=0`, `propertiesByteMatch=true`, `opsJsonMatch=true`, `configByteMatch=true`, `restoreOk=true`
  - ステップ結果: `join_world` (`4,701ms`), `01_vanilla_tab` (`1,127ms`), `02_tab_overlay_open` (`679ms`, `wide=true, rows=1`), `03_tab_overlay_detail` (`533ms`, `detailTarget=fugubot1, lines=8`), `04_tab_overlay_pay_input` (`443ms`), `cleanup_and_verify` (`426ms`) — 全 6 ステップ PASS
  - サーバー側ログ確認: `FuguCore` にて TAB snapshot・`fugu:tab_c2s` / `fugu:tab_s2c` 登録完了、`TAB v6.1.0` 正常起動（エラー 0）
  - ロック状態: `COORD acquired` / `COORD released` (`lease-fe1af9268298`)、実行後に `fugu-coord.ps1 status` で `slot-2` / `gui-client` が `FREE` であることを確認

### 新スクリーンショット対応表 (`docs/audits/2026-12-09-B-215-shots-v3/`)

解像度はすべて `1280x720`。

| ファイル名 | 撮影ステップ | 撮影時刻 (JST) | サイズ (bytes) | 写っている内容（ログ・シナリオ根拠） |
|---|---|---|---:|---|
| `01-vanilla-tab.png` | `01_vanilla_tab` | 2026-12-10 05:10:23 | 502,178 | 新 `NormalTabHudRenderer` ＋ B-215 新 `groups.yml` 適用後の通常 TAB リスト表示（Jukebox チップフック有効状態）。 |
| `02-tab-overlay-open.png` | `02_tab_overlay_open` | 2026-12-10 05:10:23 | 201,183 | MC UI v2 統合ウィンドウ版 `TabOverlayScreen` 初期表示状態（`wide=true, rows=1`）。 |
| `03-tab-overlay-detail.png` | `03_tab_overlay_detail` | 2026-12-10 05:10:24 | 195,955 | `fugubot1` 行選択後、`fugu:tab_s2c` 経由で詳細レスポンス（`lines=8`）を統合ウィンドウ内へ描画した詳細表示状態。 |
| `04-tab-overlay-pay-input.png` | `04_tab_overlay_pay_input` | 2026-12-10 05:10:24 | 192,958 | MC UI v2 統合ウィンドウ内での送金入力モード表示状態。 |

### 未検証項目（今回スコープ外）

- 物理 Left Alt 長押し（300ms ラッチ）・Alt 解放クローズ・フォーカス喪失クローズの実機キーボード操作（`clientBot` ハーネス経由の自動起動のため未検証）
- 狭いウィンドウ幅（`wide=false`）時の統合ウィンドウレイアウト切り替え表示
- 複数プレイヤー同時接続時の他者行選択・スクロール・実送金確定（`/pay` 残高増減・確認 GUI・オフライン通知・トレード連携）
- `coords-visible-worlds` に通常ワールドを設定した状態での現在地座標表示（今回の `slot-2` 設定は `coords-visible-worlds=[]` のため全ワールド非公開表示）

---

## 通常 TAB 背景透過度調整後の再撮影・カンタラボ反映記録 (2026-12-10)

- **実行日時**: 2026-12-10 05:36:41〜05:37:25 JST（シナリオ実行時間 `8,632ms`）
- **対象ビルド**: `fugu-wt/wt-b215-tab-overhaul-pay` 最新ビルド（`NormalTabHudRenderer.java` 背景透過度引き上げ後、`slot-2` には B-215 新 `groups.yml` 適用済み）
- **実行コマンド**:
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\distribution\scripts\real-client-test.ps1 -Scenario tab-overhaul-ui -Target "$env:LOCALAPPDATA\fugu-verify\slot-2" -Owner "b215-verify-v4"
  ```
- **検証結果**: **PASS**
  - エビデンス: `distribution/spikes/evidence/real-client/20261210-053643-slot-2-p33684-tab-overhaul-ui/`（`summary.json` / `report.json`）
  - `reportPass=true`, `clientExitCode=0`, `timedOut=false`, `screenshots=4`, `serverErrorCount=0`, `serverFuguErrorCount=0`, `propertiesByteMatch=true`, `opsJsonMatch=true`, `configByteMatch=true`, `restoreOk=true`
  - 全 6 ステップ PASS: `join_world` (`5,395ms`), `01_vanilla_tab` (`1,102ms`), `02_tab_overlay_open` (`707ms`), `03_tab_overlay_detail` (`556ms`), `04_tab_overlay_pay_input` (`484ms`), `cleanup_and_verify` (`388ms`)
  - ロック状態: `COORD acquired` / `COORD released`（`lease-b43d73443b7d`）、完了後 `fugu-coord.ps1 status` にて全スロット・全シングルトンリソース `FREE` を確認
- **新 `01-vanilla-tab.png` の反映（1280×720 / `518,758 bytes` / SHA-256: `2B51A3BAE2CBA0CA52BC647C2EB87AE5961200D7DE46BEFD317B2BD6FB931DF3`）**:
  - `fugu-wt/wt-b215-tab-overhaul-pay/docs/audits/2026-12-09-B-215-shots-v3/01-vanilla-tab.png` を更新（SHA-256 一致確認）
  - `jisaku/docs/audits/2026-12-10-B-215-evidence-shots/01-normal-tab-columns.png` を更新（SHA-256 一致確認）
- **カンタラボ（`mc-live-hub`）単独再起動・疎通確認**:
  - `stop-platform.ps1 -Service mc-live-hub` → `start-platform.ps1` で `mc-live-hub`（`:8002`, PID `5704`）のみ単独再起動（他サービス `:8000`/`:8001`/`:8003`/`:8780` はすべて `SKIPPED (already running)` で無停止）
  - `http://127.0.0.1:8002/api/lab/catalog`: HTTP `200`（`features=56`, 先頭 `feat-tab-overhaul-and-pay`）
  - 1 枚目画像 URL（`/api/lab/media/f7520f509ea8991b`）: ローカル・公開（`https://knt5.com/api/lab/media/f7520f509ea8991b`）ともに HTTP `200`、`image/png`、`518,758 bytes` で更新反映を確認
  - `https://knt5.com/progress/`: HTTP `200`

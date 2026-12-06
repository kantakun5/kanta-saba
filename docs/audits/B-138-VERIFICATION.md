# B-138 検証台帳（送金UI `/pay`・全コマンドUI内完結化・OP専用メニュー統合）

- **検証日**: 2026-12-03
- **ステータス**: **CLOSED**（全 472 スイート / 2,099 テスト PASS・実機 Client GameTest 9 枚撮影 PASS・独立パトロール Round 2 GO・配布 `v1.0.6` 同期 148/148 PASS・検証 `26.2` 全 26 プラグインステージング＆ライブ 3 連続 PASS）
- **計画書**: [B-138-PAY-UI-COMPLETION-AND-OP-MENU.md](../batches/B-138-PAY-UI-COMPLETION-AND-OP-MENU.md)
- **独立パトロール**: [B-138-PATROL.md](B-138-PATROL.md)（Gemini 4 Neon agy — Round 1 NO-GO `P0=0/P1=2/P2=3` → 全 5 件＋P3 修正 → Round 2 **GO `P0=0/P1=0/P2=0`**）

---

## 1. 全リポジトリ Gradle テスト＆生産 JAR 汚染検査

- **公式ログ**: `docs/audits/b138-gradle-test.log`
- **結果**: `BUILD SUCCESSFUL`（`GRADLE_TEST_EXIT=0`, `git diff --check` `EXIT=0`）
- **JUnit XML 集計（`C:\Users\12100f\AppData\Local\Temp\fugu-build`）**: **472 スイート / 2,099 テスト / 失敗 0 / エラー 0 / スキップ 4（既存環境依存のみ）**
- **生産 `FuguCompanion-0.1.7-S9.jar` 検査**:
  - SHA-256: `615159263076a0eb8f76a3232abde2b55a5f8ba08b965fc3237960c78e7919fd`（1,101,999 bytes）
  - `GAMETEST_LEAK_COUNT=0`（`gametest` / `testmod` 混入ゼロ）

---

## 2. 実 Minecraft 26.2 + Fabric Loader 0.19.3 + FuguCompanion Client GameTest

- **公式ログ**: `docs/audits/b138-client-gametest.log`
- **実行コマンド**: `./gradlew.bat :fugu-companion-fabric:runClientGameTest -PfuguClientTestShotsDir=docs/audits/b138-shots --no-daemon --console=plain`
- **結果**: `BUILD SUCCESSFUL in 28s`（`GAMETEST_EXIT=0`、アカウント `fugubot1`、隔離 `run/clientGameTest`）
- **撮影＆自動検証済み実機スクリーンショット 9 枚（`docs/audits/b138-shots/`）**:
  1. `01-hub2p-home-mailbox-unread.png`（164,532 B）
  2. `02-hub2p-mailbox-claimed.png`（159,466 B）
  3. `03-hub2p-economy-bukka.png`（170,650 B）
  4. `04-hub2p-economy-baltop.png`（170,645 B）
  5. `05-hub2p-settings-chatsound.png`（159,715 B）
  6. `06-hub2p-casino-slot-odds.png`（184,890 B）
  7. `07-hub2p-small-window-toggle.png`（63,845 B）
  8. `08-pay-transfer.png`（165,638 B）— 送金 UI（クリック可能相手行・インライン入力欄・2段フッター）
  9. `09-op-admin-tab.png`（175,085 B）— `OP専用` 赤タブ＆一覧/ヘッダ `OP専用` バッジ＆OP管理パネル

---

## 3. 配布インストーラー同期＆検証 `26.2` ステージング

- **クライアント配布同期**:
  - `distribution/scripts/build-client-installer.ps1 -NoBump -InstallerVersion 1.0.6` (`EXIT=0`)
  - `FuguCompanion-0.1.7-S9.jar` SHA-256: `615159263076a0eb8f76a3232abde2b55a5f8ba08b965fc3237960c78e7919fd`
  - `distribution/client-installer/out/FuguClientInstaller-1.0.6.zip` SHA-256: `8bd49d0b401fcf86ef59cf62728c1a79bfc90cb5b3194975005b8bcfb8f01bff`（4,156,533 bytes）
  - `distribution/scripts/test-b134-installer.ps1`: **PASS 148 / FAIL 0**
- **BOM マニフェスト＆検証 `26.2` ステージング**:
  - 新 `FuguCore-0.1.0-S3.jar` SHA-256: `ed532e3748c71dd9ef2d1c1068515af26d003ed9032cbd24944eac9715c343c0`（17,435,818 bytes）
  - 新 canonical `deploymentId`: `19c1e5a24eb5dfcdf859133a0448e41ed69d0a1166086a2db63d740eb0270e92`
  - `distribution/manifests/platform-s0-s3.json` 更新済み
  - `distribution/scripts/stage-prod-26.2.ps1 -Target C:\Users\12100f\Desktop\26.2 -StageS5 -StageS6F -StageNext -StageS9 -StageS10` (`STAGE_EXIT=0`)
  - `PREFLIGHT passed=true`、`controlEpoch=6`、全 26 Fugu サーバープラグイン JAR＋`client-mods/FuguCompanion.jar` 配置完了
  - 検証 MediaGateway 再起動（PID 16656、`deploymentId=19c1e5a2...`）: `http://127.0.0.1:8787/health` **HTTP 200 OK**

---

## 4. 検証 `26.2` ライブテスト（Paper 26.2-87）

| 回 | シナリオ | 結果 | `fuguVia` | 証跡 JSON | `server.properties` / `ops.json` 復元 |
|---|---|---|---|---|---|
| 1 | `b135-menu-hub` | **PASS** (6/6) | `0` | `20261203-182852-b135-menu-hub.json` | `match=True` / `match=True`・Via削除済 |
| 2 | `b135-menu-hub` | **PASS** (6/6) | `0` | `20261203-182949-b135-menu-hub.json` | `match=True` / `match=True`・Via削除済 |
| 3 | `smoke` | **PASS** (7/7) | `0` | `20261203-183041-smoke.json` | `match=True` / `match=True`・Via削除済 |

- ライブ Paper 26.2 起動ログ (`C:\Users\12100f\Desktop\26.2\logs\latest.log`): 全 26 Fugu プラグイン正常起動・クラスロード/プロバイダ登録例外 **0 件**（唯一の `[ERROR]` ログ 1 行は `-StageS10` 検証環境固有の `FuguProposalBridge` 開発シークレット警告のみ）。

---

## 5. 未検証・スコープ外（明記）

- **未検証**: 実 Fabric 26.2 クライアントから実 Paper 26.2 サーバーへ TCP 接続した状態での全 80 項目ライブ目視操作、および本番 `C:\Users\12100f\Desktop\26.2 - コピー` 配備。
- **未変更**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、秘密情報、プレイヤー DB、ユーザー `%APPDATA%\.minecraft` は一切未接触。

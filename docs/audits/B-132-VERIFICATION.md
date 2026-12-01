# B-132 全モノレポ 156 件バグ一括修正 検証台帳（CLOSED — 自動検証完了・実クライアント目視確認未実施）

- 実施日: 2026-12-01
- 対象ワークツリー: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`
- マスターバグ台帳: [2026-11-30-FULL-BUG-AUDIT.md](2026-11-30-FULL-BUG-AUDIT.md)（全 156 件: P0=17 / P1=90 / P2=49）
- 修正計画書: [B-132-BUG-FIX-WAVES.md](../batches/B-132-BUG-FIX-WAVES.md)（Wave 1〜4F）
- 独立パトロール監査: [B-132-PATROL.md](B-132-PATROL.md)（Kimi K3.1 Pro 単独セッション Round 1〜6）
- 最終判定: **全 156 件修正完了・単体 1,747 テスト 100% PASS・PS1 検証 83/83 PASS・独立パトロール全件 GO・検証サーバー `26.2` 反映＆主要 5 シナリオ各 2 回連続ライブ PASS（人間の実クライアント目視確認は未実施・本番 `26.2 - コピー` 未接触）**

---

## 1. 独立パトロール結果（Kimi K3.1 Pro）

全 156 件（`BUG-001`〜`BUG-156`）および運用スクリプト群を対象に独立差分監査を実施し、検出された全 30 件の指摘（`P-001`〜`P-030`）をすべて修正・再検証してクローズした。

| Round | 対象 | 判定 | 概要 |
|---|---|---|---| 
| Round 1 | Wave 1〜4E（`BUG-001`〜`BUG-144`） | **NO-GO**（OK 121 / FIX_NEEDED 22 / MISSING 1、P0=2 / P1=19 / P2=3） | `P-001`〜`P-024` を検出（`BUG-009` 未知結果フォールバック、`BUG-008` CLOSED 保存失敗、`BUG-014` 先消し、`BUG-017` 再 hold 失敗、`BUG-018` 税分離、`BUG-023`/`024`/`025`/`026`/`032`/`036`/`046`/`049`/`065`/`076`/`116`/`119`/`139`・実イベントテスト不足等） |
| Round 1B | Wave 4F（`BUG-145`〜`BUG-156`） | **NO-GO**（OK 9 / FIX_NEEDED 3、P0=0 / P1=2 / P2=1） | `P-021`/`P-025`/`P-026` を検出（`controlEpoch` 単調増加、`live-test.ps1` ロック安全化、スクリプト検証網羅） |
| Round 2A / 2B | `P-001`〜`P-026` 修正差分 | 大半 CLOSED・残課題再指摘 | 経済・レイド・コア・ガチャ・PS1 の大部分を CLOSED。DeathKeep / SignShop BUY / TicketShop のエッジケース（`P-027`〜`P-029`）を精査 |
| Round 3 / 4 | `P-027`〜`P-030` 修正差分 | `P-027` / `P-029` / `P-030` CLOSED、`P-028` 一部 REOPEN | SignShop BUY の `WorldSaveEvent` バリア・`TileState` PDC・shutdown fail-closed（`world==null` / `world.save()` 例外）を完全閉鎖 |
| Round 5 | `P-028` / `P-030` 再監査 | `P-030` **CLOSED**、`P-028` 残 2 点 REOPEN | DeathKeep 未選択品 `dropWithToken()` の entity/PDC 実検証と save barrier 後の全 token 再照合を要求 |
| **Round 6（最終）** | `P-028` 最終修正＋全 156 件総合 | **GO（OK 156/156 / REOPEN 0 / MISSING 0 / 新規指摘 0 / P0=0 / P1=0 / P2=0）** | `dropWithToken()` の実 entity/PDC 読み戻し検証・失敗時 `safeRemoveEntity()` 掃除・save barrier での `verifiedTokens.containsAll(expectedTokens)` を確認し全件クローズ |

---

## 2. 公式 Gradle 全 43 モジュール一括テスト＆Wave 4F PS1 検証

### 2.1 Gradle 全 43 モジュール一括単体テスト

- ログ（UTF-8）: [b132-gradle-test.log](b132-gradle-test.log)
- 実行コマンド: `$env:JAVA_HOME = 'C:\fugu-work\tools\jdk-25'; $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"; .\gradlew.bat test --rerun-tasks --continue --no-daemon`
- 結果: **`GRADLE_EXIT=0` / BUILD SUCCESSFUL（1m 42s、182 actionable tasks executed）**
- 集計（全 JUnit XML 合算）:
  - 対象モジュール数: **43 モジュール**
  - テストスイート数: **390 スイート**
  - テスト総数: **1,747 テスト**
  - **失敗: 0 / エラー: 0** / スキップ: 4（既定環境条件付きスキップ）

### 2.2 Wave 4F 運用スクリプト検証（Windows PowerShell 5.1）

- 対象スクリプト: `distribution/scripts/stage-prod-26.2.ps1`, `build-gacha-resourcepack.ps1`, `live-test.ps1`, `build-client-installer.ps1`, `controller-set-desired.ps1`, `build.gradle.kts`
- 結果: **83 passed / 0 failed**、全 5 本の `.ps1` で PowerShell 5.1 パーサー構文エラー **0 件**。
- 追加確認: `stage-prod-26.2.ps1` の `start-gateway.bat` 生成に `--jukebox-root "%~dp0..\plugins\FuguJukebox\media"` を保持し、B-131 Jukebox 配信との互換を維持。

---

## 3. 検証サーバー `26.2` ステージング記録（本番 `26.2 - コピー` 未接触）

- ステージ日時: `2026-12-01T11:37:36+09:00`（`C:\Users\12100f\Desktop\26.2\fugu-stage.json`）
- 実行コマンド: `powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\stage-prod-26.2.ps1 -Target 'C:\Users\12100f\Desktop\26.2' -SkipBuild -StageS5 -StageS6F -StageNext -StageS9 -StageS10`
- マニフェスト更新: `distribution/manifests/platform-s0-s3.json`
  - `fugu-core-plugin.sha256`: `9c2b33997dfa85baef506bad39f9268972362d4e829ef4074c4725369bc3bcb3`
  - 新 canonical `deploymentId`: `0020c8849044bc14496c1bb38a824985515e89f3acccb5d4f0b58ae3fb346d6d`
- ローカル preflight: **`passed=true`**（`paper-server` / `vault-unlocked` / `fugu-core-plugin` 全 SHA-256 一致、14 ピン留め成果物ロック検証 OK）
- 制御面反映:
  - `26.2\controller\desired-state.json`: `deploymentId=0020c88490...`, **`controlEpoch=2`**（旧 DB epoch 1 から単調増加、UTF-8 BOM なし）
  - `FuguMediaBridge/config.yml`, `FuguProposalBridge/config.yml`, `FuguJukebox/config.yml`, `start-gateway.bat`, `start-worker.bat` へ新 `deploymentId` を自動同期
- MediaGateway 再起動確認:
  - 新 `FuguMediaGateway.jar` を起動済み（**PID 9028**、JDK 25、`--production`、`--jukebox-root`、`--deployment-id 0020c88490...`）
  - `http://127.0.0.1:8787/health`: **HTTP 200**（`"ok":true,"service":"MediaGateway","discord":true,"jukebox":true`）
  - `https://media.knt5.com/health`（Cloudflare Tunnel `fugu-media` 経由）: **HTTP 200**（同内容）

### 配備 Fugu 成果物 SHA-256 一覧（計 29 JAR）

| 配備先 | サイズ (B) | SHA-256 |
|---|---:|---|
| `plugins/FuguCore.jar` | 17,277,586 | `9c2b33997dfa85baef506bad39f9268972362d4e829ef4074c4725369bc3bcb3` |
| `plugins/FuguDiscordHub.jar` | 14,600,621 | `534c74d8e7a48f494bb4493a23e666f6bed69f0020bd4efef1660760a18eba86` |
| `plugins/FuguJukebox.jar` | 857,902 | `97f95ae606c2076bf1bc784f5a0be219fe7aa73d874e01ef4aa73e783f678dfa` |
| `plugins/FuguGacha.jar` | 546,843 | `11117f3d5808f788d19b871d1a536afc78e95163076dc4e54c36045becb05d21` |
| `plugins/FuguRaid.jar` | 345,877 | `17dc2f3b3f53a8a6442f6364d6bc9ca5c1d30b11dd4adad1e0fe8f118aefb6a9` |
| `plugins/FuguRpg.jar` | 276,442 | `1eb43f888c378ea79fc13b61af4fca8abd79f8952f62ff15b28fbe66acfbe879` |
| `plugins/FuguSignShop.jar` | 238,105 | `f76a07da94c7d014a7b278247579d67d86451ebf1068b5f9a63921820ac1d049` |
| `plugins/FuguEnchantBridge.jar` | 191,540 | `fca01093d75a6c9fa555c5dc4e929b3adc9199f075760edea0b06159164c80e8` |
| `plugins/FuguPlayerUx.jar` | 181,806 | `b8b751d6ad2b02d645c7786e0abcb354838e8b3bdef9b3c07cd6c3ac206fe5e5` |
| `plugins/FuguVillagerBridge.jar` | 154,863 | `2372affea8f199dfe82ef8c794f10f317b55777eb30a5fad47bdb501f33eb092` |
| `plugins/FuguCombat.jar` | 151,219 | `a90edf6627074d140e83788b4218798cfcc4b897b9e6247b5f15d984dcadb9a2` |
| `plugins/FuguMarket.jar` | 112,109 | `9a05d3a047b7e15dd72ae91729b49af1b6ef55704f785de2bff1b8c398fee410` |
| `plugins/FuguServerShop.jar` | 95,703 | `b5dff0c0cb792da0bde05fe56afd569b8fd580b62b210d87223abc9442d0383e` |
| `plugins/FuguAuction.jar` | 89,025 | `70b827b65db8fe59f476dce3a721328a5a75083a620c7c1ee0e62c8d2c746c8a` |
| `plugins/FuguPotions.jar` | 86,723 | `cd4a704b7b2e136ccba9a9bb608249b60cf3e31708c0bd5def79e0400b288e94` |
| `plugins/FuguTrade.jar` | 84,748 | `4113184974f7842594765620fb4aa2dad48f5084313b1b9480b6fec6b87813ae` |
| `plugins/FuguSoundboard.jar` | 79,771 | `ef438c79f8975ff8d004621ffb109f3c45dc28d3fd6adb627ffa87109306ad2c` |
| `plugins/FuguMediaBridge.jar` | 69,158 | `340d66448ac8da71fd2bd4524737a9a50e68ad07a366ff9a3a640c7b302be75c` |
| `plugins/FuguProposalBridge.jar` | 65,632 | `2913050aae0692b64fcba02e7be8b09021104e8d12382d5b353398279b673b59` |
| `plugins/FuguCrafting.jar` | 63,254 | `6cf96d8cb61d8012696940d5c1aef8d4f703706dca6425415c5b7b59e818394d` |
| `plugins/FuguMinionBridge.jar` | 62,635 | `12320df000288428bcd8041fb49ce34a6133eb50cc60326709db93a79981d1a5` |
| `plugins/FuguBags.jar` | 58,262 | `ee9d91bf36a9b4870b5c18e47c8b7ea2f37a61b944978a0201046c5d89e69bdd` |
| `plugins/FuguCommandHub.jar` | 56,135 | `399bec82bb7de6d31706f4953492d8e9a14e900af83e7fdf510546b0b61cced9` |
| `plugins/FuguJobsBridge.jar` | 52,974 | `5c9d4901d95276cc65546cd9441e129ce9a02eb6c8b69fdeaa8d57f8407f9d0c` |
| `plugins/FuguMobBridge.jar` | 52,388 | `3bb1ddb01e97665f5174d075f90352e04688438b1ef1399e4bf27cbc015e0943` |
| `plugins/FuguHoldings.jar` | 20,104 | `89b7306bc1a6f77c94dfaa89a79c1691f0c7fffa7a2080dde6b159fdcd513246` |
| `client-mods/FuguCompanion.jar` | 990,936 | `2e9e615c23ad9e166e349915e5ab3dffc41f01f89c16ba7e4c2782d8ced4b434` |
| `media-gateway/FuguMediaGateway.jar` | 332,394 | `d099d368cc2d71e1a8cd0fd26b00bdefe827c9ee4ab6ffabb65a5acd66d3af5e` |
| `ai-worker/FuguEconomyProposalWorker.jar` | 80,813 | `fff8851426279fd25bca7821685ff708974ff6add2b211decd68b40abfc0b2cf` |

---

## 4. ライブ検証結果（主要 5 シナリオ × 2 回連続 = 計 10 回全 PASS）

新 JAR・新 `deploymentId`・`controlEpoch=2` 反映後の検証サーバー `C:\Users\12100f\Desktop\26.2` に対し、主要領域（Core・Jukebox・MediaGateway/Cloudflare・Raid/Bags/ServerShop・Gacha/Casino・Jobs/SignShop/Trade 課税＆決済）を横断する 5 シナリオで各 **2 回連続 PASS** を取得した。

| シナリオ / 回 | 開始日時 (JST) | レポート JSON | 結果 | 所要時間 | 主要確認項目 | エラー |
|---|---|---|---|---:|---|---|
| `jukebox-music` 1 回目 | 2026-12-01 11:39 | `distribution/spikes/evidence/live-test/20261201-113904-jukebox-music.json` | **PASS (10/10)** | 194.3s | `mode=GATEWAY`, `grab=5ms`, `pig pitch=[-16.8..38.4]`, `hotbar-full` 拒否, 0 orphans, Header-only 401 | `fuguOrVia=0` |
| `jukebox-music` 2 回目 | 2026-12-01 11:43 | `distribution/spikes/evidence/live-test/20261201-114307-jukebox-music.json` | **PASS (10/10)** | 192.5s | 同上（`pig pitch=[-16.4..38.4]`, `fall=0`, 0 orphans） | `fuguOrVia=0` |
| `raidmap-p5-content` 1 回目 | 2026-12-01 11:49 | `distribution/spikes/evidence/live-test/20261201-114942-raidmap-p5-content.json` | **PASS (10/10)** | 141.7s | 24/36 部屋・36/36 モブ・抽出→`/shop sell +600.00` (`138620.20->139220.20`)・終了後 0 残留 | `fuguOrVia=0` |
| `raidmap-p5-content` 2 回目 | 2026-12-01 11:52 | `distribution/spikes/evidence/live-test/20261201-115219-raidmap-p5-content.json` | **PASS (10/10)** | 142.0s | 同上（`/shop sell +600.00` `139220.20->139820.20`、`home distance=0.0`、0 残留） | `fuguOrVia=0` |
| `media-gateway-config` 1 回目 | 2026-12-01 11:55 | `distribution/spikes/evidence/live-test/20261201-115531-media-gateway-config.json` | **PASS (2/2)** | 14.7s | `media config sent gateway=https://media.knt5.com` / `gateway=UP noted=0` | `fuguOrVia=0` |
| `media-gateway-config` 2 回目 | 2026-12-01 11:56 | `distribution/spikes/evidence/live-test/20261201-115602-media-gateway-config.json` | **PASS (2/2)** | 14.6s | 同上（`https://media.knt5.com` `gateway=UP`） | `fuguOrVia=0` |
| `casino-limits` 1 回目 | 2026-12-01 11:56 | `distribution/spikes/evidence/live-test/20261201-115632-casino-limits.json` | **PASS (7/7)** | 90.4s | 1 回上限 10,000 拒否・日次枠拒否・リンゴ×3 2 倍配当（`139820.2->139821.2`） | `fuguOrVia=0` |
| `casino-limits` 2 回目 | 2026-12-01 11:58 | `distribution/spikes/evidence/live-test/20261201-115818-casino-limits.json` | **PASS (7/7)** | 90.3s | 同上（残り枠 999.00・リンゴ×3 配当 `139821.2->139822.2`） | `fuguOrVia=0` |
| `tax` 1 回目 | 2026-12-01 12:00 | `distribution/spikes/evidence/live-test/20261201-120048-tax.json` | **PASS (8/8)** | 44.5s | Jobs 累進課税（`0->12100`, 税 `820`）・看板店 2%（`-100/+98/国庫+1/sink+1`）・`/trade` 2%（`-100/+98/国庫+1/sink+1`） | `fuguOrVia=0` |
| `tax` 2 回目 | 2026-12-01 12:01 | `distribution/spikes/evidence/live-test/20261201-120149-tax.json` | **PASS (8/8)** | 43.3s | Jobs 20% 帯継続課税（`12100->13400`, 税 `820->1080`）・看板店 2%・`/trade` 2% 全一致 | `fuguOrVia=0` |

- 全 10 回すべて `server.properties`（SHA-256 `d0672407...`）および `ops.json`（SHA-256 `b61550b2...`）のバイト完全一致復元、`ViaVersion`/`ViaBackwards` 後片付け完了（`viaJarsRemoved=true`）。
- 全 10 回で `newErrorCount=1` だが、すべて検証環境既定の `[FuguProposalBridge] DEVELOPMENT shared secret` 警告のみで、`fuguOrViaErrorCount=0`。
- 補足: `jukebox-music` 直後の `raidmap-p5-content` 試行（`20261201-114636`）は、`jukebox-music` の空中足場撤去後に `fugubot1` が Y=115 から地上 Y=64 へ落下途中で `home` を記録した座標差で 1 度失敗した（プラグイン不具合なし）。着地後の連続 2 回（`114942` / `115219`）はともに 10/10 PASS。

### 保存スクリーンショット（`docs/audits/b132-shots/`）

| ファイル | サイズ (B) | 撮影元シナリオ（日時 JST） | 確認内容 |
|---|---:|---|---|
| [01-jukebox-placed-playing.png](b132-shots/01-jukebox-placed-playing.png) | 133,707 | `jukebox-music` #2 (11:43) | 設置ジュークボックス再生・SSRF 拒否・アルバム操作 |
| [02-jukebox-fallback-gui.png](b132-shots/02-jukebox-fallback-gui.png) | 117,856 | `jukebox-music` #2 (11:43) | 非 MOD フォールバック GUI・満杯時ホットバー警告・背負い |
| [03-raid-floor1-facility.png](b132-shots/03-raid-floor1-facility.png) | 348,470 | `raidmap-p5-content` #2 (11:52) | レイド 1F `FACILITY` 部屋内装・`BlockData` プロップ |
| [04-raid-treasure-chest.png](b132-shots/04-raid-treasure-chest.png) | 199,944 | `raidmap-p5-content` #2 (11:52) | レイド 3F `TIER_4_ELITE_VAULT` 宝箱取得（抽出後 `/shop sell +600.00`） |
| [05-media-gateway-config.png](b132-shots/05-media-gateway-config.png) | 229,759 | `media-gateway-config` #2 (11:56) | `/media status` での `https://media.knt5.com` `gateway=UP` 確認 |
| [06-tax-jobs.png](b132-shots/06-tax-jobs.png) | 216,230 | `tax` #2 (12:01) | `/tax` 表示および Jobs 累進課税（20% 帯・日次累計） |
| [07-tax-signshop.png](b132-shots/07-tax-signshop.png) | 93,170 | `tax` #2 (12:01) | 看板店購入・2% 税（`+98.00` / 税 `2.00`）・売り切れ通知 |
| [08-tax-trade.png](b132-shots/08-tax-trade.png) | 79,861 | `tax` #2 (12:01) | `/trade` GUI 成立・2% 税（国庫半分/消滅半分） |

---

## 5. 未実施・ユーザー確認待ち事項

- **人間の実クライアント目視・聴取確認（未実施）**: B-130 P2〜P5 レイド体験、B-131 Jukebox（Fabric Companion オーディオ設定スライダー・Notion ホワイト HUD/4 タブ UI・3D カバー・OpenAL 再生）、および B-132 の各 GUI 挙動は実 Minecraft 26.2 クライアントでの目視確認が未実施。
- **本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` への配備（未実施）**: ユーザーからの明示的な本番配備 OK（B-092）待ち。本番ディレクトリ・DB・秘密鍵は一切未接触。

# B-133 Phase 1A（経済・戦闘の崩壊止め＆プラグイン衝突解消＋DeathKeep/ペット強化）検証台帳（CLOSED — 自動検証完了・実クライアント目視確認未実施）

- 実施日: 2026-12-01
- 対象ワークツリー: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`
- 根拠監査: [2026-12-01-CONTENT-PLAYABILITY-AUDIT.md](2026-12-01-CONTENT-PLAYABILITY-AUDIT.md) / [2026-12-01-CONTENT-PLAYABILITY-PATROL.md](2026-12-01-CONTENT-PLAYABILITY-PATROL.md)
- 計画書: [B-133-PHASE1A-ECONOMY-COMBAT-SAFETY.md](../batches/B-133-PHASE1A-ECONOMY-COMBAT-SAFETY.md)
- 独立パトロール監査: [B-133-PATROL.md](B-133-PATROL.md)（Kimi K3.1 Pro 単独セッション Round 1〜3）
- 最終判定: **全 10 モジュール実装完了・単体 630 テスト 100% PASS・独立パトロール GO（P0=0/P1=0/P2=0）・検証サーバー `26.2` 反映＆専用ライブシナリオ `b133-phase1a` 2 回連続 PASS＋既存回帰 2 シナリオ PASS（人間の実クライアント目視確認は未実施・本番 `26.2 - コピー` 未接触）**

---

## 1. 独立パトロール結果（Kimi K3.1 Pro 単独セッション）

| Round | 対象 | 判定 | 概要 |
|---|---|---|---|
| Round 1 | Lane 1〜4 全 10 モジュール初回差分 | **NO-GO**（P0=0 / P1=6 / P2=6） | `P1-01`（ガチャ景品タグのクラフト/金床/砥石/鍛冶台/かまど/クラフター/設置復元伝播）、`P1-02`（Thorns `HIGH` 優先度＆Lv2048 未満非致死キャップ）、`P1-03`（Oracle 0/非正価格の無料枠含む拒否）、`P1-04`（アップグレード永続トランザクション台帳）、`P1-05`（ペット拾得 `canPlayerPickup`/`EntityPickupItemEvent`/非ワールド全走査）、`P1-06`（`onJoin` 実績 backfill 中断時チェック）、および `P2-01`〜`P2-06` を検出 |
| Round 2 | `P1-01`〜`P1-06`・`P2-01`〜`P2-06` 修正差分 | **NO-GO**（11/12 CLOSED、残 3 件すべて `fugu-player-ux`） | Lane 1〜3 の全指摘を CLOSED。`fugu-player-ux` に `R2-N1`（バッグ内 Oracle 0 伝播）、`R2-N2`（`completeCharge` 保存失敗時の自己修復）、`R2-N3`（`PetPickupRules` PDC 読取例外の fail-closed 化）を指摘 |
| **Round 3（最終）** | `R2-N1`〜`R2-N3` 修正＋公式 Gradle 630 テストログ | **GO（P0=0 / P1=0 / P2=0）** | `R2-N1` / `R2-N2` / `R2-N3` 全件 CLOSED、新規指摘 0、公式 Gradle ログ・`git diff --check` EXIT=0 を確認 |

---

## 2. 公式 Gradle 全 10 対象モジュール一括単体テスト＆JAR ビルド

- ログ（UTF-8）: [b133-gradle-test.log](b133-gradle-test.log)
- 実行コマンド: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu` で対象 10 モジュールの `:test` と `:jar` を `--rerun-tasks --continue --no-daemon` 実行
- 結果: **`GRADLE_EXIT=0` / BUILD SUCCESSFUL**、`git diff --check` **`EXIT=0`**

| モジュール | スイート | テスト | 失敗 | エラー | スキップ |
|---|---:|---:|---:|---:|---:|
| `fugu-gacha` | 37 | 143 | 0 | 0 | 0 |
| `fugu-server-shop` | 8 | 34 | 0 | 0 | 0 |
| `fugu-minion-bridge` | 8 | 24 | 0 | 0 | 0 |
| `fugu-villager-bridge` | 8 | 24 | 0 | 0 | 0 |
| `fugu-core-plugin` | 17 | 49 | 0 | 0 | 1 |
| `fugu-enchant-bridge` | 15 | 121 | 0 | 0 | 0 |
| `fugu-combat` | 15 | 53 | 0 | 0 | 0 |
| `fugu-rpg` | 30 | 101 | 0 | 0 | 0 |
| `fugu-mob-bridge` | 7 | 17 | 0 | 0 | 0 |
| `fugu-player-ux` | 14 | 64 | 0 | 0 | 0 |
| **合計** | **159** | **630** | **0** | **0** | **1** |

---

## 3. 検証サーバー `26.2` ステージング記録（本番 `26.2 - コピー` 未接触）

- ステージ日時: `2026-12-01T16:22+09:00`
- 実行コマンド: `powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\stage-prod-26.2.ps1 -Target 'C:\Users\12100f\Desktop\26.2' -SkipBuild -StageS5 -StageS6F -StageNext -StageS9 -StageS10`
- マニフェスト更新: `distribution/manifests/platform-s0-s3.json`
  - `fugu-core-plugin.sha256`: `63d4ddd500720aa511a48fe208871a0369f746999e9fea64c755c8013adcc415`
  - 新 canonical `deploymentId`: `dbe9fa15e81243ef5852b8616dfd1daf523d50686c22781f6e21fe97ce33d042`
- ローカル preflight: **`passed=true`**（`paper-server` / `vault-unlocked` / `fugu-core-plugin` 全 SHA-256 一致、14 ピン留め成果物ロック検証 OK）
- 制御面反映:
  - `26.2\controller\desired-state.json`: `deploymentId=dbe9fa15e812...`, **`controlEpoch=3`**（旧 epoch 2 から単調増加、UTF-8 BOM なし）
  - `FuguMediaBridge/config.yml`, `FuguProposalBridge/config.yml`, `FuguJukebox/config.yml`, `start-gateway.bat`, `start-worker.bat` へ新 `deploymentId` 同期
- MediaGateway 再起動確認:
  - 新 `deploymentId` で起動済み（**PID 22252**、JDK 25、`--production`、`--jukebox-root`）
  - `http://127.0.0.1:8787/health`: **HTTP 200**（`"ok":true,"service":"MediaGateway","discord":true,"jukebox":true`）
  - `https://media.knt5.com/health`: **HTTP 200**（同内容）

### B-133 更新対象 10 JAR SHA-256 一覧（`C:\Users\12100f\Desktop\26.2\plugins\`）

| 配備先 | サイズ (B) | SHA-256 |
|---|---:|---|
| `plugins/FuguCore.jar` | 17,278,032 | `63d4ddd500720aa511a48fe208871a0369f746999e9fea64c755c8013adcc415` |
| `plugins/FuguGacha.jar` | 549,856 | `369bb8142e234b8cb283ea48b993813e0a6ef32b333f2a95fce31822d15ca3fa` |
| `plugins/FuguPlayerUx.jar` | 282,199 | `c0b568322c407762e707d94fa27b56b68fb3e920e0a5cbdfb4abc2aec19fd1cb` |
| `plugins/FuguRpg.jar` | 278,800 | `8a1a990e1e1088541a4430a8df38dc5c0c73bf003b62d33cfe3e42f10971dfe1` |
| `plugins/FuguEnchantBridge.jar` | 197,688 | `35d32b2b84f2d5636a6240d75a110faee41709f81908f841d0112b909813b867` |
| `plugins/FuguVillagerBridge.jar` | 155,163 | `db3b35f4b766eb15e1d79b05aeee9b5df85bbf33c13d17109b85998c095b0b0c` |
| `plugins/FuguCombat.jar` | 153,264 | `65a052596564ea5fd5f0da63983968ca29a9b8947ff0e63ebd14cc4a0bbf4c35` |
| `plugins/FuguServerShop.jar` | 97,968 | `61a53ad14bdcfb45777281c506bbb5ed94d729a92fb6c0b6e3bcf6424cd8e91e` |
| `plugins/FuguMinionBridge.jar` | 63,647 | `53657ebfa248999b8d2685c6a0bd40d78436c7d7dffd5d0720a03a28b9bd2ab7` |
| `plugins/FuguMobBridge.jar` | 54,178 | `51ffe2996c5d4c2158595a93326926aa6f550816be2543d23993946fcdf5f26f` |

---

## 4. ライブ検証結果（`b133-phase1a` 2 回連続 PASS ＋ 既存回帰 2 シナリオ PASS）

検証サーバー `C:\Users\12100f\Desktop\26.2` に対し、専用シナリオ `distribution/live-test/scenarios/b133-phase1a.mjs` を **2 回連続 PASS** させ、さらに `PetGearGui`・`/shop` 既存回帰（`pet-gear` / `server-shop-search`）も PASS を確認した。

| シナリオ / 回 | 開始日時 (JST) | レポート JSON | 結果 | 所要時間 | 主要確認項目 | エラー |
|---|---|---|---|---:|---|---|
| `b133-phase1a` 1 回目 | 2026-12-01 16:36 | `distribution/spikes/evidence/live-test/20261201-163619-b133-phase1a.json` | **PASS (6/6)** | 137.6s | Creative `/gacha pull` 拒否・`fugu:gacha_prize` 付与・`/shop sell` 拒否（`sandstone_wall`）・保護 Lv40 被ダメ (`20→18.36`) vs Lv2048 無敵 (`20→20`)・棘合計 2047 非致死 (`18.82 HP`) vs 2048 即死・消費エンチャント＋牛乳解除（1 種）・`/deathkeep upgrade`（`FREE_SLOTS Lv.1→Lv.2`）・`/pet upgrade`（`PICKUP Lv.1` / `HEALTH Lv.1: maxHp 8→14`）＆ 5.5m 離隔自動回収（`stick`）・`/hunt` GUI＆`HealthNametag` ボス名 `B133Boss` 保護 | `fuguOrVia=0` |
| `b133-phase1a` 2 回目 | 2026-12-01 16:39 | `distribution/spikes/evidence/live-test/20261201-163913-b133-phase1a.json` | **PASS (6/6)** | 137.5s | 同上（`lantern` 買取拒否・保護 Lv40 `20→19.36` vs Lv2048 `20→20`・棘 2047 `18.82 HP` vs 2048 即死・牛乳解除・サーバー再起動越しの `FREE_SLOTS Lv.2→Lv.3` 永続化・ペット強化＆自動回収・`/hunt`＆`B133Boss` 保護） | `fuguOrVia=0` |
| `pet-gear` 回帰 | 2026-12-01 16:42 | `distribution/spikes/evidence/live-test/20261201-164221-pet-gear.json` | **PASS (9/9)** | 43.3s | 既存 `PetGearGui`・防具/武器計算・非オーナー拒否・馬系拒否に回帰なし | `fuguOrVia=0` |
| `server-shop-search` 回帰 | 2026-12-01 16:43 | `distribution/spikes/evidence/live-test/20261201-164338-server-shop-search.json` | **PASS (7/7)** | 100.6s | 通常の `/shop search`・`/shop buy`・`/shop sell` に回帰なし | `fuguOrVia=0` |

- 全 4 回すべて `server.properties`（SHA-256 `d0672407...`）および `ops.json`（SHA-256 `b61550b2...`）のバイト完全一致復元、`ViaVersion`/`ViaBackwards` 後片付け完了（`viaJarsRemoved=true`）。
- 全 4 回とも `fuguOrViaErrorCount=0`（`newErrorCount=1` は検証既定の `[FuguProposalBridge] DEVELOPMENT shared secret` のみ）。

### 保存スクリーンショット（`docs/audits/b133-shots/`）

> 注: 以下 6 枚は `live-test.ps1` の Mineflayer + Prismarine Viewer（WebGL ワールド＋チャット HUD オーバーレイ）自動撮影画像（`b133-phase1a` #2: 2026-12-01 16:39 JST）です。実 Minecraft 26.2 クライアントのインベントリ GUI 描画確認は別途未実施です。

| ファイル | サイズ (B) | 撮影時点（JST） | 記録内容 |
|---|---:|---|---|
| [01-b133-01-gacha-shop-block.png](b133-shots/01-b133-01-gacha-shop-block.png) | 67,216 | 16:39 | Creative ガチャ拒否・Survival 抽選・`/shop sell` 景品買取拒否チャット |
| [02-b133-02-enchant-milk-clear.png](b133-shots/02-b133-02-enchant-milk-clear.png) | 72,216 | 16:39 | 保護 Lv40/2048・棘 2047/2048・消費エンチャント＋牛乳解除チャット |
| [03-b133-03-deathkeep-upgrade-gui.png](b133-shots/03-b133-03-deathkeep-upgrade-gui.png) | 72,216 | 16:39 | `/deathkeep upgrade` オープン時点（27 スロット GUI 応答確認） |
| [04-b133-04-pet-upgrade-gui.png](b133-shots/04-b133-04-pet-upgrade-gui.png) | 77,547 | 16:39 | `/pet upgrade` オープン時点（`デスキープ強化「高額無料キープ枠」Lv.3` 完了チャット＋オオカミ正面） |
| [05-b133-05-pet-pickup-ok.png](b133-shots/05-b133-05-pet-pickup-ok.png) | 80,663 | 16:39 | ペット「アイテム拾得 Lv.1」「最大体力強化 Lv.1」完了チャット＆5.5m 離隔自動回収完了後 |
| [06-b133-06-hunt-gui.png](b133-shots/06-b133-06-hunt-gui.png) | 74,158 | 16:39 | `/hunt` オープン確認＆一連完了ログ |

---

## 5. 未検証・ユーザー確認待ち事項

- **実 Minecraft 26.2 クライアント目視確認（未実施）**: `/deathkeep upgrade` GUI・`DeathKeepGui` スロット 50・`/pet upgrade` GUI・`PetGearGui` スロット 6/7（強化＆拾得トグル）・`/hunt` 動的説明 Lore・エンチャント Tooltip・実プレイでの死亡→買い戻し（無料枠 0 コイン回収含む）は実クライアント目視確認が未実施。
- **単体テストのみ検証（個別ライブボット未実施）**: ミニオン自動売却のガチャ景品除外、固有トレーダー売却のガチャ景品除外、実績報酬の Creative/Spectator 除外、束縛の呪い `soft/4` 回数解除、消滅の呪い `HIGH` 優先度、Combat 死にステ 6 種除外＆Raid/Hunt 中 ActionBar 抑制、`CrazyPackSpawner` 除外、`HuntBossKit` `personalSurvive`/`enchanterCover` 耐性 II は JUnit 単体テスト（630 テスト全 PASS）＋Kimi パトロールで確認済み（個別ライブボット実行は未実施）。
- **本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` 配備（未実施）**: ユーザーからの明示的な本番配備 OK（B-092）待ち。本番ディレクトリ・DB・秘密鍵は一切未接触。

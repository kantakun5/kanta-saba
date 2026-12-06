# B-137 検証台帳（`/menu` Companion 2ペインUI完結化・全17項目インライン化）

- **検証日**: 2026-12-03
- **ステータス**: **CLOSED**（全自動検証・実クライアント GameTest 7枚撮影・独立パトロール Round 2 GO・配布同期・検証 `26.2` ステージング＆ライブ 2 連続 PASS）
- **計画書**: [B-137-HUB-INLINE-UI.md](../batches/B-137-HUB-INLINE-UI.md)
- **独立パトロール**: [B-137-PATROL.md](B-137-PATROL.md)（Gemini 4 Neon agy — Round 1 NO-GO `P0=0/P1=2/P2=3` → 全 5 件修正 → Round 2 **GO `P0=0/P1=0/P2=0`**）

---

## 1. Gradle 15 モジュール一括テスト＆生産 JAR 汚染検査

- **公式ログ**: `docs/audits/b137-gradle-test.log`
- **実行コマンド**: `./gradlew.bat :fugu-core-api:test :fugu-core-plugin:test :fugu-command-hub:test :fugu-player-ux:test :fugu-jobs-bridge:test :fugu-sign-shop:test :fugu-villager-bridge:test :fugu-minion-bridge:test :fugu-rpg:test :fugu-raid:test :fugu-gacha:test :fugu-discord-hub:test :fugu-media-bridge:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:jar :fugu-companion-fabric:compileGametestJava --rerun-tasks --continue --no-daemon`
- **結果**: `BUILD SUCCESSFUL in 1m 3s`（`89 actionable tasks: 89 executed`、`GRADLE_EXIT=0`）
- **JUnit XML 集計**: **257 スイート / 1,160 テスト / 失敗 0 / エラー 0**
- **生産 `FuguCompanion-0.1.7-S9.jar` 検査**:
  - SHA-256: `f919106105e09f328ad28fdc6b1da734890375841bbf1fdc448529b0d36481e5`（1,090,813 bytes）
  - `GAMETEST_LEAK_COUNT=0`（`gametest` / `ClientGameTest` クラス・設定の混入ゼロ）
  - メール差分テクスチャ SHA-256 バイト完全一致:
    - `assets/fugu-companion/textures/gui/hub/mailbox.png` (241B): `7596BFEF7053446C79872356BA66ABDB29A88AC648F48DF8B8C109C800FC2812`
    - `assets/fugu-companion/textures/gui/hub/mailbox_pending.png` (286B): `CA8D2A89EBD596EDC7BD5F062E68D56F032E3D27A6DCCE0D471E3BEE2E034889`

---

## 2. 実 Minecraft 26.2 + Fabric Loader 0.19.3 + FuguCompanion Client GameTest

- **公式ログ**: `docs/audits/b137-client-gametest.log`
- **実行コマンド**: `./gradlew.bat :fugu-companion-fabric:runClientGameTest -PfuguClientTestShotsDir=docs\audits\b137-shots --no-daemon`
- **結果**: `BUILD SUCCESSFUL in 27s`（`GAMETEST_EXIT=0`、アカウント `fugubot1`、隔離 `run/clientGameTest`）
- **撮影＆自動検証済み 2 ペイン実機スクリーンショット 7 枚（`docs/audits/b137-shots/`）**:
  1. `docs/audits/b137-shots/01-hub2p-home-mailbox-unread.png`（164,599 B / `1280x720`）— 2ペイン・ホーム＋右ペイン `fugu_claim` 未受取3件＆差分 `mailbox_pending.png`＋`[すべて受け取る]`
  2. `docs/audits/b137-shots/02-hub2p-mailbox-claimed.png`（159,234 B / `1280x720`）— ライブ `PANEL_VIEW`＋`STATE_UPDATE` 後の緑通知バナー＋`mailbox.png` 反転＋残高更新
  3. `docs/audits/b137-shots/03-hub2p-economy-bukka.png`（170,818 B / `1280x720`）— 経済タブ＋右ペイン `bukka` 5品目価格表＆職業別時給目安
  4. `docs/audits/b137-shots/04-hub2p-economy-baltop.png`（170,230 B / `1280x720`）— 経済タブ＋右ペイン `baltop` ランキング＆自身ハイライト
  5. `docs/audits/b137-shots/05-hub2p-settings-chatsound.png`（159,825 B / `1280x720`）— 設定タブ＋右ペイン `chatsound` 4モード切替ボタン＆通知
  6. `docs/audits/b137-shots/06-hub2p-casino-slot-odds.png`（186,406 B / `1280x720`）— カジノタブ＋右ペイン `slot_odds` 確率配当表＆5段階ベット切替
  7. `docs/audits/b137-shots/07-hub2p-small-window-toggle.png`（63,733 B / `760x480` @ `guiScale=2` = `380x240`）— 狭幅1ペイン自動切替（`[← 一覧]` ボタン・重なりゼロ）
- **自動画像・耐性アサーション**: 全 7 枚 10KB 超・欠損マゼンタ `0 px`、`01`→`02` パネル内ピクセル差分 >1000 px・赤バッジ `#D93838`／枠 `#FF7A45`／通知ドット消失、全角空白 `　` ＆ 0 件検索の実描画フレーム非クラッシュすべて PASS。

---

## 3. 配布インストーラー同期＆検証 `26.2` ステージング

- **クライアント配布同期**:
  - `distribution/scripts/build-client-installer.ps1 -NoBump -InstallerVersion 1.0.6` (`EXIT=0`)
  - `FuguCompanion-0.1.7-S9.jar` SHA-256: `f919106105e09f328ad28fdc6b1da734890375841bbf1fdc448529b0d36481e5`
  - `distribution/client-installer/out/FuguClientInstaller-1.0.6.zip` SHA-256: `3e7981a3b54c63c9293b3f09af1ce909c47b27640dd330a7257992e273022c2b`
  - `distribution/scripts/test-b134-installer.ps1`: **PASS 148 / FAIL 0**
- **BOM マニフェスト＆検証 `26.2` ステージング**:
  - 新 `FuguCore-0.1.0-S3.jar` SHA-256: `4fdb6e081019569ea3478ecd6734c84abac1b87fadb262c12068519c16342ff7`
  - 新 canonical `deploymentId` (`compute-deployment-id.ps1`): `9d3b7684c717a0b71ae9894f290765b482ccadfb304d09d6afc197db8b6d2667`
  - `distribution/manifests/platform-s0-s3.json` 更新済み
  - `distribution/scripts/stage-prod-26.2.ps1 -Target C:\Users\12100f\Desktop\26.2 -StageS5 -StageS6F -StageNext -StageS9` (`STAGE_EXIT=0`)
  - `PREFLIGHT passed=true`、`controlEpoch=5`、全 12 更新サーバープラグイン JAR＋`client-mods/FuguCompanion.jar` 配置完了
  - 検証 MediaGateway 再起動（PID 16900、`--deployment-id 9d3b7684...`）: `http://127.0.0.1:8787/health` **HTTP 200 OK**（`https://media.knt5.com/health` は Cloudflare Tunnel 未起動のため error 1033＝未検証）

---

## 4. 検証 `26.2` ライブテスト（Paper 26.2-87）

| 回 | シナリオ | 結果 | エラー / `fuguVia` | 証跡 JSON | `server.properties` / `ops.json` 復元 |
|---|---|---|---|---|---|
| 1 | `b135-menu-hub` | **PASS** (6/6) | `0` / `0` | `20261203-142510-b135-menu-hub.json` | `match=True` / `match=True`・Via削除済 |
| 2 | `b135-menu-hub` | **PASS** (6/6) | `0` / `0` | `20261203-142615-b135-menu-hub.json` | `match=True` / `match=True`・Via削除済 |
| 3 | `smoke` | **PASS** (7/7) | `0` / `0` | `20261203-142708-smoke.json` | `match=True` / `match=True`・Via削除済 |

- ライブ Paper 26.2 起動ログ (`C:\Users\12100f\Desktop\26.2\logs\latest.log`): 更新プラグイン 12 本の `HubPanel` / クラスロード / 起動例外 **0 件** (`FUGU_BOOT_ERR_COUNT=0`)。

---

## 5. 未検証・スコープ外（明記）

- **未検証**: 実 Fabric 26.2 クライアントから実 Paper 26.2 サーバーへ TCP 接続した状態での全 17 項目ライブ往復目視操作、および公開 Cloudflare Tunnel 経由（`https://media.knt5.com/health`）疎通（トンネル未起動のため）。
- **未変更**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、秘密情報、プレイヤー DB、ユーザー `%APPDATA%\.minecraft` は一切未接触。

# B-134 Phase 1B（配布 1.0.6・サイト改訂・Discord 連携安全化・3 系統パック統合・HUD 衝突解消・郵便 UI 改修）検証台帳（CLOSED — 自動検証完了・実クライアント目視確認未実施）

- 実施日: 2026-12-01
- 対象ワークツリー: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`
- 根拠監査: [2026-12-01-CONTENT-PLAYABILITY-AUDIT.md](2026-12-01-CONTENT-PLAYABILITY-AUDIT.md) / [2026-12-01-CONTENT-PLAYABILITY-PATROL.md](2026-12-01-CONTENT-PLAYABILITY-PATROL.md)
- 計画書: [B-134-PHASE1B-DIST-UX-DISCORD-HUD.md](../batches/B-134-PHASE1B-DIST-UX-DISCORD-HUD.md)
- 独立パトロール監査: [B-134-PATROL.md](B-134-PATROL.md)（Kimi K3.1 Pro 単独セッション Round 1〜3）
- 最終判定: **全 12 モジュール＋`distribution/` 実装完了・単体 733 テスト 100% PASS・PS1 148/148 PASS・独立パトロール GO（P0=0/P1=0/P2=0）・インストーラ `1.0.6`（`FuguCompanion-0.1.7-S9.jar`）同期完了・検証サーバー `26.2` 反映＆専用ライブシナリオ `b134-phase1b` 2 回連続 PASS＋既存回帰 2 シナリオ PASS（人間の実 Fabric 26.2 クライアント目視・聴取確認は未実施・本番 `26.2 - コピー` 未接触）**

---

## 1. 独立パトロール結果（Kimi K3.1 Pro 単独セッション）

| Round | 対象 | 判定 | 概要 |
|---|---|---|---|
| Round 1 | Lane 1〜4 全 12 モジュール＋配布初回差分 | **NO-GO**（P0=0 / P1=6 / P2=7） | `B134-R1-001`（`/v1/view/` ブラウザ単回 JTI トークン＋4 安全ヘッダー＋`/v1/assets/<id>/bytes` Bearer 限定）、`R1-002`/`R1-003`（URL バイトパーサ強化・IPv6 mapped/expanded/fe80/CGNAT 遮断）、`R1-004`（`/fugu claim nosave` OP ゲート）、`R1-005`（Jukebox 権限拒否直接チャット通知＆2 秒 throttle）、`R1-006`（複数新 Companion JAR 混在時の最高 1 本のみ保護）、および `R1-007`〜`R1-013`（サイト B-133 数値整合・240×120 低解像度 HUD 非重なり・自然順版比較 S9<S10・Jukebox キー非競合・同 SHA URL 変更再送・UUID/Snowflake/personId 厳格検証・`autoDiscord` UI トグル＋原子保存）を指摘 |
| Round 2 | R1 全 13 件修正差分＋Gradle 731 テストログ＋配布物再突合 | **NO-GO**（10/13 CLOSED、P0=0 / P1=1 / P2=2） | Lane 2 全件クローズ。残件 3 件: `B134-R2-001`（`PackUrls` / `PackUrlGuard` の IPv4-compatible IPv6 `::/96` 遮断漏れ）、`B134-R2-002`（`P → O` でも `O` がバニラフレンド一覧と衝突）、`B134-R2-003`（`CoreResourcePackCoordinator` の `sentToken` に `required` が含まれず動的切替で未再送）を検出 |
| **Round 3（最終）** | `B134-R2-001`〜`003` 修正＋Gradle 733 テストログ＋インストーラ `1.0.6` 再突合 | **GO（P0=0 / P1=0 / P2=0）** | 全残件 CLOSED（`::/96` 遮断・Jukebox 再生/一時停止をバニラ非競合の `M` キー統一・`sentToken` へ `required` 追加）、ZIP・Companion JAR・manifest・`latest.json`・`packwiz` 実 SHA-256 全一致を確認 |

---

## 2. 公式 Gradle 全 12 対象モジュール一括単体テスト＆JAR ビルド＋PS1 検証

- Gradle ログ（UTF-8）: [b134-gradle-test.log](b134-gradle-test.log)
- 実行コマンド: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu` で対象 12 モジュールの `:test` と `:jar` を `--rerun-tasks --continue --no-daemon` 実行
- 結果: **`GRADLE_EXIT=0` / BUILD SUCCESSFUL（80 actionable tasks: 80 executed）**、`git diff --check` **`EXIT=0`**

| モジュール | スイート | テスト | 失敗 | エラー | スキップ |
|---|---:|---:|---:|---:|---:|
| `fugu-identity-registry` | 3 | 7 | 0 | 0 | 0 |
| `fugu-discord-hub` | 17 | 73 | 0 | 0 | 0 |
| `fugu-core-api` | 3 | 11 | 0 | 0 | 0 |
| `fugu-core-plugin` | 21 | 71 | 0 | 0 | 1 |
| `fugu-gacha` | 37 | 146 | 0 | 0 | 0 |
| `fugu-soundboard` | 12 | 44 | 0 | 0 | 0 |
| `fugu-rpg` | 31 | 105 | 0 | 0 | 0 |
| `fugu-companion-client` | 15 | 49 | 0 | 0 | 0 |
| `fugu-companion-fabric` | 17 | 76 | 0 | 0 | 0 |
| `fugu-jukebox` | 17 | 43 | 0 | 0 | 0 |
| `fugu-media-bridge` | 18 | 41 | 0 | 0 | 0 |
| `fugu-media-gateway` | 14 | 67 | 0 | 0 | 0 |
| **合計** | **205** | **733** | **0** | **0** | **1** |

### 配布・インストーラ `1.0.6`・PS1 検証

- `distribution/scripts/test-b134-installer.ps1`: **PASS 148 / FAIL 0（EXIT=0）**（PS 5.1 構文・純 ASCII 検証・ダウングレード防止・複数新 JAR 最高 1 本保持・`pins.json`・日本語文言・`M` キー統一・`index.html` 全項目）
- `distribution/scripts/build-client-installer.ps1 -NoBump -InstallerVersion 1.0.6`: **EXIT=0**

| 配布物 | サイズ (B) | SHA-256（Kimi Round 3 独立再計算と完全一致） |
|---|---:|---|
| `distribution/client-installer/out/FuguClientInstaller-1.0.6.zip` | 4,066,467 | `3b20e09655663b9aa7dcd5052711169e194267f1e6a06ac4bc8720a81769153a` |
| `FuguCompanion-0.1.7-S9.jar`（ZIP / packwiz / `26.2/client-mods/FuguCompanion.jar`） | 1,005,933 | `f8de2dc821ed37cd81c637f788a2207a6597dfb199096d43ea7a1a6cbb03abdc` |
| `distribution/client-installer/Install-FuguClient.ps1` | — | `cfc93958a14723e6c214b9c708cf04112bbf43d973af1a7f387ab7cb9b0a7e68` |
| `distribution/client-installer/installer-manifest.json` | — | `602586b7087c9cf3b9148305b142c353227ea5a5f4e617948129090ebbf8f52a` |
| `distribution/packwiz/index.toml` | — | `2644968f4b532d2ad951617c7f8b6c016fcd104e4613199fee79f2a39e9cbc01` |

---

## 3. 検証サーバー `26.2` ステージング記録（本番 `26.2 - コピー` 未接触）

- ステージ日時: `2026-12-01T19:24+09:00`
- 実行コマンド: `powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\stage-prod-26.2.ps1 -Target 'C:\Users\12100f\Desktop\26.2' -SkipBuild -StageS5 -StageS6F -StageNext -StageS9 -StageS10`
- マニフェスト更新: `distribution/manifests/platform-s0-s3.json`
  - `fugu-core-plugin.sha256`: `52a1d7788e09bdd435d63b493bb4ca897b700edab5e00ce86ad14495d76f7fe1`
  - 新 canonical `deploymentId`: `98f443e4d105c03132c1f4136b7382b76ec60a0f156b87cb5c6acf7fd93765c7`
- ローカル preflight: **`passed=true`**（`paper-server` / `vault-unlocked` / `fugu-core-plugin` 全 SHA-256 一致、14 ピン留め成果物ロック検証 OK）
- 制御面反映:
  - `26.2\controller\desired-state.json`: `deploymentId=98f443e4d105...`, **`controlEpoch=4`**（旧 epoch 3 から単調増加、UTF-8 BOM なし）
  - `FuguMediaBridge/config.yml`, `FuguProposalBridge/config.yml`, `FuguJukebox/config.yml`, `start-gateway.bat`, `start-worker.bat` へ新 `deploymentId` 同期
- MediaGateway 再起動確認:
  - 旧プロセス（PID 22252、検証 `26.2` 専用を確認済み）を停止後、新 `FuguMediaGateway.jar` + 新 `deploymentId` で起動（**PID 2884**、JDK 25、`--production`、`--jukebox-root`）
  - `http://127.0.0.1:8787/health`: **HTTP 200**（`"ok":true,"service":"MediaGateway","discord":true,"jukebox":true`）
  - `https://media.knt5.com/health`: **HTTP 200**（同内容）
  - `http://127.0.0.1:8787/v1/view/00000000-0000-0000-0000-000000000001`（トークンなし）: **HTTP 401**

### B-134 更新対象 9 配備 JAR SHA-256 一覧（`C:\Users\12100f\Desktop\26.2\`）

| 配備先 | サイズ (B) | SHA-256 |
|---|---:|---|
| `plugins/FuguCore.jar` | 17,308,908 | `52a1d7788e09bdd435d63b493bb4ca897b700edab5e00ce86ad14495d76f7fe1` |
| `plugins/FuguDiscordHub.jar` | 14,638,970 | `d805b310c370335d605ff0886804c5c4a4664ce53efd4587758ab75e1ee1b20f` |
| `plugins/FuguGacha.jar` | 551,417 | `59245be339c0afc7593a11c36077832301e118b902f9b0c02186a4fcc74fe8c2` |
| `plugins/FuguSoundboard.jar` | 88,228 | `3544c7f87aebf93f926de405632c6013a5aa6db73bb540755485589dff58a78c` |
| `plugins/FuguRpg.jar` | 280,021 | `2e258a67379bd5d726e4a1877f2b43bd531f1f3ca78401acac936dbce22f7f1f` |
| `plugins/FuguJukebox.jar` | 866,125 | `4749d622f9da7f7c1043a2483ea436ddd8739b280233236430cb0740799b02cd` |
| `plugins/FuguMediaBridge.jar` | 76,642 | `59b224e9e8f5843ea1217e5a1f30ee92784d1cfa812a7dc30063fc50d20b7907` |
| `media-gateway/FuguMediaGateway.jar` | 333,655 | `3f3ea566fe84fcbc876e186f65fc8617de8911f2640977ad4d15b769501abead` |
| `client-mods/FuguCompanion.jar` | 1,005,933 | `f8de2dc821ed37cd81c637f788a2207a6597dfb199096d43ea7a1a6cbb03abdc` |

---

## 4. ライブ検証結果（`b134-phase1b` 2 回連続 PASS ＋ 既存回帰 2 シナリオ PASS）

検証サーバー `C:\Users\12100f\Desktop\26.2` に対し、専用シナリオ `distribution/live-test/scenarios/b134-phase1b.mjs` を **2 回連続 PASS** させ、さらに `media-gateway-config`・`smoke` 回帰も PASS を確認した。

| シナリオ / 回 | 開始日時 (JST) | レポート JSON | 結果 | 所要時間 | 主要確認項目 | エラー |
|---|---|---|---|---:|---|---|
| `b134-phase1b` 1 回目 | 2026-12-01 19:25 | `distribution/spikes/evidence/live-test/20261201-192458-b134-phase1b.json` | **PASS (6/6)** | 157.9s | 非 OP `/fugu mailbox raw`・`/fugu claim nosave` 拒否、`/fugu mailbox`・`/fugu claim` 日本語 UI（JSON/UUID 非露出＋サーバーログ `claimStatus=CLAIMED saveObserved=true` 維持）、`/fugu packs`（`hunt_models`・`soundboard` 2 系統送信済み）、非 OP `/fugudiscord identity inspect` 拒否＋RCON 不正 UUID/personId 厳格拒否、`/chatsound`（`Discord のみ -> オフ -> Discord のみ` 永続切替）、`/jb`＋`/jb ui`＋2 ボット非 MOD ゲスト Jukebox 聴取専用 GUI（`Jukebox — ライブラリ (聴取専用)`・slot 49 `oak_sign`・日本語案内）、`/media status` `gateway=UP`＋`/health` 200＋`/v1/view/` 無トークン 401 | `fuguOrVia=0` |
| `b134-phase1b` 2 回目 | 2026-12-01 19:28 | `distribution/spikes/evidence/live-test/20261201-192807-b134-phase1b.json` | **PASS (6/6)** | 158.0s | 同上（`/fugu mailbox` 未受取 1 件 `1. ダイヤモンド ×1` → `/fugu claim` `郵便を 1 件受け取りました（残り 0 件）` を冪等確認、全 6 ステップ PASS） | `fuguOrVia=0` |
| `media-gateway-config` 回帰 | 2026-12-01 19:31 | `distribution/spikes/evidence/live-test/20261201-193134-media-gateway-config.json` | **PASS (2/2)** | 36s | バニラ vs Companion 100 tick 日本語案内表示＋`https://media.knt5.com` `gateway=UP` 回帰なし | `fuguOrVia=0` |
| `smoke` 回帰 | 2026-12-01 19:32 | `distribution/spikes/evidence/live-test/20261201-193250-smoke.json` | **PASS (7/7)** | 34s | 基本起動・参加・チャット・ログ健全性に回帰なし | `fuguOrVia=0` |

- 全 4 回すべて `server.properties`（SHA-256 `d0672407...`）および `ops.json`（SHA-256 `b61550b2...`）のバイト完全一致復元、`ViaVersion`/`ViaBackwards` 後片付け完了（`viaJarsRemoved=true`）、Paper（port 1123）正常停止を確認。
- 全 4 回とも `fuguOrViaErrorCount=0`（`newErrorCount=1` は検証既定の `[FuguProposalBridge] DEVELOPMENT shared secret` のみ）。
- 補足: 旧シナリオ `soundboard.mjs` は過去の 24 音前提（`want 24`）で現行 48 音環境と不一致のためスキップ扱いとし、`FuguSoundboard` 起動（48 sounds、`fuguOrVia=0`）および `CoreResourcePackCoordinator` 経由の `soundboard` パック登録・配信は `b134-phase1b` Step 2＋単体 44 テストで確認済み。

### 保存スクリーンショット（`docs/audits/b134-shots/`）

> 注: 以下 6 枚は `live-test.ps1` の Mineflayer + Prismarine Viewer（WebGL ワールド＋チャット HUD オーバーレイ）自動撮影画像（`b134-phase1b` #2: 19:28 JST および `media-gateway-config`: 19:31 JST）です。実 Fabric 26.2 クライアントの HUD・キー設定・画面描画は別途未実施です。

| ファイル | サイズ (B) | 撮影時点（JST） | 記録内容 |
|---|---:|---|---|
| [01-b134-01-mailbox-ui-clean.png](b134-shots/01-b134-01-mailbox-ui-clean.png) | 255,194 | 19:28 | 非 OP `raw`/`nosave` 拒否・日本語 `/fugu mailbox`（`1. ダイヤモンド ×1`）・`/fugu claim` 完了チャット |
| [02-b134-02-resource-packs.png](b134-shots/02-b134-02-resource-packs.png) | 400,063 | 19:28 | `/fugu packs`（`hunt_models` / `soundboard` 2 系統送信済み表示＋`/fugu packs apply` 案内） |
| [03-b134-03-discord-chatsound.png](b134-shots/03-b134-03-discord-chatsound.png) | 386,079 | 19:28 | 非 OP `/fugudiscord` 拒否・`/chatsound`（`Discord のみ → オフ → Discord のみ`）チャット |
| [04-b134-04-jukebox-ux.png](b134-shots/04-b134-04-jukebox-ux.png) | 116,546 | 19:28 | 非 MOD ゲスト Jukebox 聴取専用 GUI オープン＆日本語聴取専用メッセージ |
| [05-b134-05-media-gateway.png](b134-shots/05-b134-05-media-gateway.png) | 96,906 | 19:28 | `/media status` `gateway=UP` ＆ live `/v1/view/` 無トークン 401 確認後 |
| [06-media-gateway-config.png](b134-shots/06-media-gateway-config.png) | 362,776 | 19:31 | ログイン 100 tick 後の「バニラ vs Companion」1 回限定日本語案内＋`gateway=UP` |

---

## 5. 未検証・ユーザー確認待ち事項

- **実 Fabric 26.2 クライアント（`FuguCompanion-0.1.7-S9.jar`）目視・操作確認（未実施）**:
  - スロット着席時／非着席時の `JukeboxNowPlayingHud` × `SlotOddsHudOverlay` 非重なり描画（240×120〜1920×1080 実画面）
  - 専用キーカテゴリ `Fugu Companion` のキー設定画面表示および Jukebox `K`/`M`/`[`/`]`/`-`/`=`・FOV/低モーション `F8`/`F9` の実打鍵動作
  - `reduceMotion` ON 時の 3D ジャケット回転/上下動停止
  - `ImagePickScreen` の「Discord にも自動投稿（既定 OFF）」チェックボックス切替と再起動後永続化
  - TAB リスト `♪`（Companion HELLO 済み限定）表示、および非 MOD 実クライアントからの `/media show` クリック可能ブラウザ閲覧リンク（`/v1/view/<id>?t=<token>` 単回表示＋再読み込み 401）
  - Windows 実環境での `Install-FuguClient.ps1`（ダウングレード防止スキップ表示・`Clean-Mods.bat` 保護）実行確認
- **DiscordSRV 実接続あり環境での連携フロー（未実施）**: 検証ライブテストは offline-mode のため、DiscordSRV 実接続状態での `/discord link` 300 秒猶予カウントダウン・連携完了日本語メッセージ・DiscordSRV オフライン時専用メッセージ・`unbind`/`rebind` 実プレイヤー競合キックは JUnit（`fugu-discord-hub` 73 テスト＋`fugu-identity-registry` 7 テスト）＋Kimi パトロールでのみ検証済み。
- **本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` 配備および `knt5.com/fugu` 公開反映（未実施）**: ユーザーからの明示的な本番配備 OK（B-092）待ち。本番ディレクトリ・DB・秘密鍵は一切未接触。

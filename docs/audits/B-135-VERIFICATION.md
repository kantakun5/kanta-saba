# B-135 `/menu` 全面刷新（Companion 進捗画面スタイル UI・9 カテゴリ＋ホーム・差分メールテクスチャ・バニラ 54 枠フォールバック）検証台帳（CLOSED — 自動検証完了・実クライアント目視確認未実施）

- 実施日: 2026-12-03
- 対象ワークツリー: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`
- 計画書: [B-135-MENU-HUB-OVERHAUL.md](../batches/B-135-MENU-HUB-OVERHAUL.md)
- 独立パトロール監査: [B-135-PATROL.md](B-135-PATROL.md)（Gemini 4 Neon agy 単独サブエージェント Round 1〜2）
- 最終判定: **Lane 1 (`fugu-command-hub`)・Lane 2 (`fugu-companion-fabric`) 実装完了・公式 Gradle 46 スイート / 179 テスト 100% PASS・現行差分メールテクスチャ SHA-256 完全一致・独立パトロール Round 2 GO（P0=0 / P1=0 / P2=0）・配布インストーラ `1.0.6` 同期＆PS1 148/148 PASS・検証 `26.2` ステージング（preflight PASS）＆専用ライブ `b135-menu-hub` 2 回連続 PASS（6/6×2）＋`smoke` 回帰 PASS（7/7）・スクショ 5 枚保存完了（人間の実 Fabric 26.2 クライアント目視操作確認は未実施・本番 `26.2 - コピー` 未接触）**

---

## 1. 独立パトロール結果（Gemini 4 Neon agy サブエージェント）

| Round | 対象 | 判定 | 概要 |
|---|---|---|---|
| Round 1 | Lane 1・Lane 2 全変更差分、差分メールテクスチャ SHA-256、プロトコル、52 コマンド実在、ライブシナリオ | **NO-GO**（P0=1 / P1=2 / P2=4） | `B135-R1-001` [P0]（全角空白のみ検索時の相互再帰 `StackOverflowError`）、`B135-R1-002` [P1]（`fugu_raid` 内 `HELLO` 12 連投＆離脱後 UI 永続フォールバック）、`B135-R1-003` [P1]（2 回目以降の `/menu <カテゴリID>` `initialTab` 無視＆検索語残留）、`B135-R1-004`〜`007` [P2]（0 件検索時の選択残留、更新/郵便受取時の残高キャッシュ更新、ヘッダ郵便バッジ重複、`/fugu packs` 説明文齟齬）を検出 |
| **Round 2（最終）** | Round 1 全 7 件修正差分＋回帰テスト＋最新 Gradle ログ＋再ビルド済み JAR テクスチャ | **GO（P0=0 / P1=0 / P2=0）** | 全 7 件 CLOSED・新規指摘 0 件。再ビルド済み `FuguCompanion-0.1.7-S9.jar` 内の差分メールテクスチャ SHA-256 完全一致を再確認 |

---

## 2. 現行差分メールテクスチャ SHA-256 照合（ユーザー明示要件）

| ファイル | サイズ (B) | SHA-256 | 判定 |
|---|---:|---|---|
| `distribution/resourcepack/fugu-gacha/assets/fugu/textures/item/hub/mailbox.png`（原本） | 241 | `7596BFEF7053446C79872356BA66ABDB29A88AC648F48DF8B8C109C800FC2812` | 基準 |
| `fugu-companion-fabric/.../textures/gui/hub/mailbox.png`（Companion ソース＆JAR 内） | 241 | `7596BFEF7053446C79872356BA66ABDB29A88AC648F48DF8B8C109C800FC2812` | **完全一致** |
| `distribution/resourcepack/fugu-gacha/assets/fugu/textures/item/hub/mailbox_pending.png`（原本） | 286 | `CA8D2A89EBD596EDC7BD5F062E68D56F032E3D27A6DCCE0D471E3BEE2E034889` | 基準 |
| `fugu-companion-fabric/.../textures/gui/hub/mailbox_pending.png`（Companion ソース＆JAR 内） | 286 | `CA8D2A89EBD596EDC7BD5F062E68D56F032E3D27A6DCCE0D471E3BEE2E034889` | **完全一致** |

- サーバー側 `MailboxIcons`: `CMD_EMPTY=11001` (`fugu:mailbox`) / `CMD_PENDING=11002` (`fugu:mailbox_pending`) を維持し、ライブ検証でも 11002 → 11001 反転を確認。
- Companion 側 `HubMenuScreen`: ヘッダ郵便ボタン・グリッドカード・詳細パネルの全 3 箇所で `MAILBOX_STATE` に差分テクスチャを直接描画（JUnit `HubMailboxTextureSyncTest` 通過）。

---

## 3. 公式 Gradle 全対象モジュール一括単体テスト＆JAR ビルド＋配布検証

- Gradle ログ（UTF-8）: [b135-gradle-test.log](b135-gradle-test.log)
- 実行コマンド: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu` で `:fugu-command-hub:test :fugu-command-hub:jar :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:jar --rerun-tasks --continue --no-daemon`
- 結果: **`GRADLE_EXIT=0` / BUILD SUCCESSFUL in 19s（25 actionable tasks: 25 executed）**、`git diff --check` **`EXIT=0`**

| モジュール | スイート | テスト | 失敗 | エラー | スキップ |
|---|---:|---:|---:|---:|---:|
| `fugu-command-hub` | 9 | 40 | 0 | 0 | 0 |
| `fugu-companion-client` | 15 | 49 | 0 | 0 | 0 |
| `fugu-companion-fabric` | 22 | 90 | 0 | 0 | 0 |
| **合計** | **46** | **179** | **0** | **0** | **0** |

### 配布整合同期・PS1 検証

- `distribution/scripts/build-client-installer.ps1 -NoBump -InstallerVersion 1.0.6`: **`EXIT=0`**
- `distribution/scripts/test-b134-installer.ps1`: **PASS 148 / FAIL 0（`EXIT=0`）**

| 配布物 / 配備先 | サイズ (B) | SHA-256 |
|---|---:|---|
| `distribution/client-installer/out/FuguClientInstaller-1.0.6.zip` | — | `45332573dd15744a576604a7b001cbd7cd07311c3552ba2c213d8bdb754544cb` |
| `FuguCompanion-0.1.7-S9.jar`（ZIP / packwiz / `26.2/client-mods/FuguCompanion.jar`） | 1,068,057 | `933af240192a0a4cab1529ff4c1094424c2c0cccf0787f409adc53b8df6148f6` |
| `C:\Users\12100f\Desktop\26.2\plugins\FuguCommandHub.jar` | 97,144 | `3d3fa714e0337ec935cc8e0ee806ed8f25c4e8d77fb5a6db4169f13037c90c95` |
| `distribution/client-installer/installer-manifest.json` | — | `50b28bb2303e29c6773017022175661c8432b58a11a6d9a39e402e56ee5b23d7` |
| `distribution/packwiz/index.toml` | — | `94bc3dc844cf0acd891490084e57ac684d5cbcab4fd5f63ae27d30d77f5bfaf4` |

---

## 4. 検証サーバー `26.2` ステージング記録（本番 `26.2 - コピー` 未接触）

- ステージ日時: `2026-12-03T09:03+09:00`
- 実行コマンド: `stage-prod-26.2.ps1 -Target 'C:\Users\12100f\Desktop\26.2' -SkipBuild -StageS5 -StageS6F -StageNext -StageS9 -StageS10`（事前に `-PfuguBuildRoot=C:\Users\12100f\AppData\Local\Temp\fugu-build-wt-4c759521` で `:fugu-command-hub:jar` ビルド済み）
- ローカル preflight: **`passed=true`**（`paper-server` / `vault-unlocked` / `fugu-core-plugin` 全 SHA-256 一致、14 ピン留め成果物ロック検証 OK、`deploymentId=98f443e4d105c03132c1f4136b7382b76ec60a0f156b87cb5c6acf7fd93765c7`、`controlEpoch=4`）

---

## 5. ライブ検証結果（`b135-menu-hub` 2 回連続 PASS ＋ `smoke` 回帰 PASS）

検証サーバー `C:\Users\12100f\Desktop\26.2` に対し、ボット `fugubot1` のみで専用シナリオ `distribution/live-test/scenarios/b135-menu-hub.mjs` を **2 回連続 PASS** させ、既存 `smoke` 回帰も PASS を確認した（全回 `server.properties` / `ops.json` バイト完全一致復元・Via 一時 JAR 撤去・正常停止）。

| シナリオ / 回 | 開始日時 (JST) | レポート JSON | 結果 | 所要時間 | 主要確認項目 | エラー |
|---|---|---|---|---:|---|---|
| `b135-menu-hub` 1 回目 | 2026-12-03 09:04 | `distribution/spikes/evidence/live-test/20261203-090411-b135-menu-hub.json` | **PASS (6/6)** | 38.3s | 未受取郵便付与→`/menu` ホーム slot47/slot22 `CMD_PENDING=11002`・固定バー全 5 枠→`rewards` タブ（slot0・黄緑 slot9・郵便 2 枠 slot24/29 `CMD=11002`）→固定バー受取クリック（「郵便を 1 件受け取りました（残り 0 件）」・slot47/24/29 全 `CMD_EMPTY=11001` 反転）→`economy` タブ（slot2・黄緑 slot11・`/bukka` 実行「物価かご」）→`/menu chest`・`/menu economy` 直接起動 | `fuguOrVia=0` |
| `b135-menu-hub` 2 回目 | 2026-12-03 09:05 | `distribution/spikes/evidence/live-test/20261203-090527-b135-menu-hub.json` | **PASS (6/6)** | 38.0s | 同上（2 回連続冪等 PASS、全 6 ステップ通過、スクショ 5 枚取得） | `fuguOrVia=0` |
| `smoke` 回帰 | 2026-12-03 09:06 | `distribution/spikes/evidence/live-test/20261203-090621-smoke.json` | **PASS (7/7)** | 15.8s | `fugubot1`/`fugubot2` 接続・チャット・`/fugu balance`・`/hunt arena here` 回帰なし | `fuguOrVia=0` |

※各回ログの `newErrorCount=1` は検証環境専用設定の `FuguProposalBridge DEVELOPMENT shared secret` 警告（`fuguOrVia=false`）のみ。

---

## 6. ライブ検証スクリーンショット証拠一覧（`docs/audits/b135-shots/`）

2 回目実行（`20261203-090527-b135-menu-hub`）で取得した全 5 枚の PNG（`1280×720`、`shotErrors=0`）を本台帳と同一配下の `docs/audits/b135-shots/` へ保存済み。

| # | ファイル | 撮影日時 (JST) | 解像度 / サイズ | SHA-256 (先頭12桁) | 対応ステップ・確認内容 |
|---|---|---|---|---|---|
| 1 | [01-b135-01-home-unread.png](b135-shots/01-b135-01-home-unread.png) | 2026-12-03 09:05:54 | 1280×720 / 556,443 B | `3d59b4ca14de` | Step 1: `/menu` ホーム画面（未受取 1 件付与直後、slot 47 & slot 22 に `CMD_PENDING=11002`、固定バー全枠確認） |
| 2 | [02-b135-02-rewards-tab.png](b135-shots/02-b135-02-rewards-tab.png) | 2026-12-03 09:05:55 | 1280×720 / 676,990 B | `674043752fe6` | Step 2: `rewards` タブ（slot 0）切替・黄緑インジケータ slot 9・`fugu_claim` (slot 24) / `fugu_mailbox` (slot 29) ともに `CMD=11002` |
| 3 | [03-b135-03-mailbox-claimed.png](b135-shots/03-b135-03-mailbox-claimed.png) | 2026-12-03 09:06:02 | 1280×720 / 674,877 B | `ed69a9eea197` | Step 3: 固定バー slot 47 クリックで一括受取完了（「郵便を 1 件受け取りました（残り 0 件）」）、slot 47 / 24 / 29 が `CMD_EMPTY=11001` へ反転 |
| 4 | [04-b135-04-economy-bukka.png](b135-shots/04-b135-04-economy-bukka.png) | 2026-12-03 09:06:03 | 1280×720 / 635,784 B | `d2debcad1b79` | Step 4: `economy` タブ（slot 2）切替・黄緑インジケータ slot 11・`/bukka` (slot 22) クリック実行で「物価かご」出力 |
| 5 | [05-b135-05-menu-chest.png](b135-shots/05-b135-05-menu-chest.png) | 2026-12-03 09:06:04 | 1280×720 / 634,822 B | `3ac8954d2637` | Step 5: `/menu chest` 強制バニラ表示および `/menu economy` 直接起動確認（`mailbox=11001`, `economyBukka=22`） |

---

## 7. 未検証項目（実機目視・本番配備）

証拠が未取得のため、以下は **未検証** と明記する。

- **未検証（人間の実 Fabric 26.2 クライアント目視・操作確認）**: 実 Fabric 26.2 クライアントに新 `FuguCompanion-0.1.7-S9.jar`（`933af240...`）を導入した状態での、`HubMenuScreen` の実際の視覚描画（進捗背景 5 種タイル、差分メールテクスチャ `mailbox.png` ⇔ `mailbox_pending.png` のライブ切替、全角/ひらがな検索、ピン留め再起動保持、`H` キー起動、`バニラ表示` 切替、`fugu_raid` ワールド移動前後の挙動）。
- **未実施（本番配備 B-092）**: 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` はユーザーの明示 OK 待ちのため一切未接触。

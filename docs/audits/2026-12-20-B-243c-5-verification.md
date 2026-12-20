# B-243c-5（外部 Paper 26.2 プラグイン：既存更新6本）検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（2026-12-20 設定・権限シード確定、自己テスト27/27、`slot-2` ライブ2連続PASS＆516件SHA-256完全復元、実 `Desktop\26.2 beta` 最終58 JAR / 146件再配備＆2連続ヘッドレス起動スモークPASS、独立パトロール P0=0/P1=0 完了）
- **計画書**: [B-243C-5-EXTERNAL-UPGRADE-PLUGINS](../batches/B-243C-5-EXTERNAL-UPGRADE-PLUGINS.md)（親計画: [B-243C-EXTERNAL-PAPER-PLUGINS](../batches/B-243C-EXTERNAL-PAPER-PLUGINS.md)、スコープ正本: [2026-12-13-B-243-selected-scope-and-links](./2026-12-13-B-243-selected-scope-and-links.md)）
- **作業ブランチ / worktree**: `feat/b243c-5-upgrades` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243c-5-upgrades`（起点 `main` `08ee7d90`、先行統合された `B-243c-1` `d81ebb14`・`B-243c-4` `ed79447d`・`B-243c-3` `dca6e1c8` をすべてマージ統合済み）
- **対象 split ID**: `B-243c-5`（更新 6 JAR: `GSit 3.9.0`, `LuckPerms v5.5.95-bukkit`, `TAB 6.2.1`, `Vault [VaultUnlocked] 2.21.0`, `AxMinions 1.0.21`, `packetevents 2.15.1+spigot`）

---

## 1. 実装・配備物一覧

### 1.1 実運用設定・権限シード（5ファイル、すべて UTF-8 BOMなし・タブ0）

ユーザー一括ヒアリング確定の全12項目（2026-12-20 合意）を反映した。B-243c 共通検証基盤スクリプト・`b243c-external-plugins.json`・`distribution/configs/tab/groups.yml`（B-215）・Fugu Java モジュールは未編集。

| # | ファイル | 合意仕様の主要確定値 |
|---:|---|---|
| 1 | `distribution/configs/gsit/config.yml` | `Lang.lang: ja_jp`, `client-lang: true`, `Options.check-for-update: false`, `Options.get-up-damage: true`, `Sit.SitMaterials` 3.9.0 既定8種（`#stairs`, `#slabs`, `#carpets`, `#wool_carpets`, `moss_carpet`, `pale_moss_carpet`, `shelf_mushroom`, `snow`）・`max-distance: 0.0`・下付き/空手のみ、`PlayerSit.allow-sit: true`（対プレイヤーON）/ `allow-sit-npc: false`（Fugu 3D商人・NPC誤騎乗OFF）、`Pose.lay-rest: false` / `lay-night-skip: false`（FuguQoL Sleep非干渉）、`Crawl.corridor-crawl: false` / `double-sneak: false`（自動ほふく誤爆OFF・コマンドON）、`WorldBlacklist: ["fugu_hunt_arena", "fugu_raid"]` |
| 2 | `distribution/configs/tab/config.yml` | TAB 6.2.1 `config-version: 7` 準拠。B-215 `groups.yml` プレイヤー行・ソート順・右端 `playerlist-objective: %ping%`・BossBar/Scoreboard/Layout OFF を維持し、非ネオン日本語ヘッダー（`ふぐサーバー`＋`オンライン: %online%人`）・フッター（`%date% %time%`＋`Ping: %ping%ms`＋`TPS: %tps%`）を設定。英語ダミー URL・`%memory-used%` 露出を全域除去、`locale: ja-JP`, `date-format: "yyyy/MM/dd"`, `time-format: "HH:mm"` |
| 3 | `distribution/configs/vault/config.yml` | `update-check: false`（FuguCore `currency-scale: 2` / `fugu_coin` / D-017 同期書込 fail-closed 経済契約は完全維持） |
| 4 | `distribution/configs/luckperms/default-group-seed.commands` | 一般参加者 `default` グループ向け冪等権限シード 22 行：`axminions.place.{miner,farmer,lumber,collector,fisher,slayer,crafter}=true`, `axminions.place.seller=false`, `gsit.{sit,sitclick,sittoggle,playersit,playersittoggle,lay,legsup,bellyflop,spin,crawl,crawltoggle}=true`, `gsit.{crawlsneak,update}=false`, `vault.update=false`（※`LuckPerms/config.yml` は 5.5.65→5.5.95 同梱既定差分 0 行のため現行維持。`packetevents 2.15.1` は単体 JAR に `config.yml` 読込処理が無く既定 `debug(false)` のため公式無改変 JAR 運用） |
| 5 | `distribution/configs/axminions/config.yml` | `seller` 3重無効・上限 `default: 5` (`island: 10`)・連携 30m・保存 3分・全7種間隔/範囲/`requirements.money: 0`・耐久消費ON＋耐久1停止を100%維持したうえで、`charge.enabled: true`（燃料有効）へ更新。バイトコード実測により `VaultIntegration.takeBalance` が同期 `Vault.withdrawPlayer` の `EconomyResponse`（FuguCore D-017 は `FAILURE` 返却・残高減算 0）を破棄（`pop`）するため、`charge.price > 0` の無償通貨補給バイパスを防ぐ **`charge.price: 0`**（所持燃料アイテム消費必須・金額減算0）とし、`coal`（1800秒=30分）・`charcoal`（1800秒=30分）・`coal_block`（16200秒=270分）・カスタム燃料（1800秒）を設定 |

### 1.2 運用補助・β配備昇格・自己テストスクリプト（4ファイル、ASCIIのみ・Windows PowerShell 5.1互換）

| # | ファイル | 内容 |
|---:|---|---|
| 1 | `distribution/scripts/apply-luckperms-default-seed.ps1` | `-Target` および `-OutJson` 双方に対する本番/リポジトリ/`secrets/`/`client-installer/` 実パス拒否（`REFUSAL:`）、`^lp\s+group\s+default\s+permission\s+set\s+([a-z0-9_.\-]+)\s+(true\|false)$` 大文字小文字区別ホワイトリスト検証、`127.0.0.1` 限定 Source RCON（`reqId == -1` 認証失敗即停止）、1文字以上の RCON パスワード完全マスク・非出力、`-DryRun` 対応 |
| 2 | `distribution/scripts/upgrade-b243c5-external-plugins.ps1` | `-Mode plan\|upgrade\|rollback`。本番/`slot-1`/リポジトリ/`secrets/`/`client-installer/` 拒否、コールド停止検査（`server-port`/`rcon.port` 非 LISTENING・`.fugu-live-test-active` 不在・`session.lock` 非ロック・H2 `data.lock.db` / `luckperms-h2-v2.lock.db` 不在）、AxMinions & LP の H2 DB・旧 JAR・`seller.yml` 事前外部退避＋SHA-256 照合、新6 JAR ピン検証配置、`seller.yml` 除去、欠落シードのみ補完（既存設定非上書き）、`rollback` 時の全相対パス厳格包含検証（`..`・ルート付き・UNC 逸脱を `REFUSAL:` で事前拒否）＋全ハッシュ復元 |
| 3 | `distribution/scripts/stage-beta-26.2.ps1` | 先行統合された `B-243c-1`（8 JAR＋10設定シード）・`B-243c-3`（6 JAR＋6設定シード＋`FuguQoL.jar`）・`B-243c-4`（`-IncludeB243c4` オプション5＋補助2 JAR、`packetevents` 重複自動スキップ）と `B-243c-5`（`Assert-BetaB243c5Pins`: 旧4本置換＋`GSit-3.9.0.jar`・`packetevents-spigot-2.15.1.jar` 追加＝6 JAR、`Assert-BetaStagedTree` 旧6 JAR混入拒否、GSit/TAB `config.yml`/Vault/LuckPerms シード追加）を厳格 UTF-8 読込で統合し、既定で計 **58 プラグイン JAR / 146 ファイル**（`-IncludeB243c4` 指定時は **64 プラグイン JAR / 160 ファイル**、`packetevents` 単一維持）を配備 |
| 4 | `distribution/scripts/test-b243c5-configs-and-scripts.ps1` | 4スクリプトの構文/ASCII/厳格UTF-8検査、シード5点の厳格UTF-8/BOMなし/タブなし/合意値検査、`-OutJson` 含む本番拒否、不正行拒否、モック RCON 22コマンド適用＆パスワード非漏洩、ダミースロットでのコールド `plan→upgrade→rollback` 全ハッシュ復元、`rollback` パストラバーサル拒否の全 **27項目自己テスト** |

---

## 2. 静的検証・自己テスト結果

証跡: `docs/audits/2026-12-20-b243c-5-evidence/`（`pin-verify.log`, `static-verify.json`, `beta-and-selftests/self-tests.log`）。

1. **ピン検証**: `pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-5` → **6/6 PASS**（size / SHA-512 / SHA-256 全一致。※`AxMinions-1.0.21-all.jar` は上流ビルドの `plugin.yml` 表記が `1.0.20` のままだが、Modrinth 公式 `1.0.21` の SHA-256 `8020150e…` / SHA-512 と完全一致）。
2. **静的検証**: `verify-b243c-external-plugins-static.ps1 -Split B-243c-5 -BaselinePluginsDir "$env:LOCALAPPDATA\fugu-verify\slot-2\plugins"` → **PASS**（`ok=true`, `baselineAvailable=true`, `pinnedCount=6`, `missingHardDependsCount=0`, `pluginNameCollisionsCount=0`, `commandCollisionsCount=0`）。
3. **自己テスト一式**:
   - `test-b243c5-configs-and-scripts.ps1`: **27/27 PASS**（`27 passed, 0 failed`）。
   - `test-tab-seed.ps1`: **PASS**。
   - `test-b243c-external-plugins.ps1`: **68/68 PASS**（共通基盤無改変回帰）。

---

## 3. `slot-2` ライブ検証（2回連続 PASS・SHA-256 完全復元）

証跡: `docs/audits/2026-12-20-b243c-5-evidence/`（`verification-summary.json`, `stage.log`, `slot-restore-verify.json`, `coord-acquire.log`, `coord-release.log`, `run-1/`, `run-2/`）。

- **実行枠**: 2026-12-20 **09:36:15〜09:50:08 JST**、予約キューリース `lease-9e8150680cbd`（対象 `slot-2`）。
- **ステージ**: 旧4 JAR（`LuckPerms-Bukkit-5.5.65.jar`, `TAB.v6.1.0.jar`, `VaultUnlocked-2.20.2.jar`, `AxMinions-1.0.20-all.jar`）を退避削除し、`B-243c-5` 新6 JAR（`GSit-3.9.0.jar`, `packetevents-spigot-2.15.1.jar` 含む）を配置。既存設定上書き 0 件（`configs: []`）、変更前バックアップ **516 ファイル**＋外部 claim-proof 台帳（SHA-256 `f79a31a390ca19343849cffa1057a43e355d9d325039585434855fa0a6a89e16`）。
- **Live Run 1/2**（`20261220-094808-custom-p53892-b243c-external-plugins.json`）: **`pass=true` / `reportPass=true` / 9/9 ステップ PASS**。外部更新6本＋Fugu代表7本すべて有効確認（`missingExternal=[]`, `missingFugu=[]`）、`fugubot1` / `fugubot2` 参加・チャット・OP `/fugu balance`・`/beds list`・`papi version` 全応答 PASS、`loadFailSamples=[]`、**`fuguOrViaErrorCount=0`**（※`newErrorCount=1` は検証環境専用の既知 `[FuguProposalBridge] ... DEVELOPMENT shared secret` 1件のみで、`run.mjs` の Fugu/Via エラー判定対象外）。
- **Live Run 2/2**（`20261220-094916-custom-p39816-b243c-external-plugins.json`）: 連続2回目も **`pass=true` / `reportPass=true` / 9/9 ステップ PASS / `fuguOrViaErrorCount=0`**。
- **SHA-256 完全復元＆リース解放**: `slot-restore-verify.json` にて `fileCount=516` / `filesVerified=516` / `extraFiles=0` / `matchesBackup=true`、外部 claim-proof 台帳も `restored=true` / `verified=true` / `matchesExistedState=true`。リース `lease-9e8150680cbd` 解放済み（`releaseOk=true`, `overallOk=true`）。

---

## 4. 実 `Desktop\26.2 beta` 再配備・2回連続ヘッドレス起動スモーク＆LP権限適用検証

証跡: `docs/audits/2026-12-20-b243c-5-evidence/beta-and-selftests/`。

1. **事前退避＆保護ガード確認**:
   - 既存 `C:\Users\12100f\Desktop\26.2 beta`（108 ファイル）を `%LOCALAPPDATA%\Temp\opencode\` 配下へ SHA-256 台帳付きで退避（`pre-restage-backup-info.json`）。非空ターゲットおよびリポジトリ内ターゲット拒否（`exit=1`）も `beta-guard-check.json` で確認済み。
2. **実 `C:\Users\12100f\Desktop\26.2 beta` 最終ステージング（`B-243c-1`＋`B-243c-3`＋`B-243c-5` 統合版、および `-IncludeB243c4` 両立検証）**:
   - `stage-beta-run.log`（`B-243c-1`＋`5`: 51 JAR / 132 ファイル）検証後、さらに先行 `main` 統合された `B-243c-3`・`B-243c-4`（`dca6e1c8`）を取り込み、実 `Desktop\26.2 beta` を再ステージ（`stage-beta-58jars-run.log`: `LOCK verified 14` → `B-243c-5 pins verified 6` → `B-243c-1 verified 8` → `LOCK verified 6 B-243c-3` → `Staged tree verified` → **`Beta stage complete: target=C:\Users\12100f\Desktop\26.2 beta files=146`**）。
   - 実フォルダ検証: `plugins/*.jar` **58 本**（Fugu 32〔`FuguQoL` 含む〕＋既存外部 5＋`B-243c-5` 更新 6＋BetterModel 1＋`B-243c-1` 8＋`B-243c-3` 6、旧置換 6 JAR 混入 0・`FuguBlocks` 混入 0）、`fugu-beta-stage.json` 全 **145 エントリ**のサイズ・SHA-256 完全一致、実秘密/`*.db`/`bags.yml`/`pins.json`/`world*`/`logs`/`playerdata` 混入 0 件。加えて一時ターゲットでの `-IncludeB243c4` 検証でも `packetevents-spigot-2.15.1.jar` の重複スキップが正常動作し **64 JAR / 160 ファイル（`packeteventsJars=1`）** で `Staged tree verified` ＆ `test-b243c4-admin-chat-configs.ps1` **186/186 PASS** を確認。
3. **一時コピー先での2回連続ヘッドレス起動スモーク＆LP 22権限シード適用・H2永続確認**:
   - 初回 `B-243c-5` 単体構成（43 JAR / 114 ファイル）での2連続起動＆LP H2 DB 直接照会（`beta-smoke-result.json`, `beta-lp-h2-verify.txt`: 22 権限完全一致）に加え、最終統合版 **51 JAR / 132 ファイル**でも一時コピー先で2連続起動＋RCON シード適用を実施（`beta-51jars-smoke-result.json`, `beta-51jars-lp-seed-apply.json`, `beta-51jars-boot{1,2}-latest.log`）。
   - 結果: **`overallOk=true`** — Boot 1（`92.897s`）/ Boot 2（`17.531s`）とも `initializedPlugins=51`, `enableErrorCount=0`, `fuguSevereCount=0`, `fuguCoreActive=true`, `ledgerFailClosed=false`, `ledgerBytes: 1306 -> 2042`（`ledgerGrew=true`）、`B-243c-5` 6 本＋`B-243c-1` 8 本すべて有効、Boot 1 中の `apply-luckperms-default-seed.ps1` RCON 22 コマンド適用 `exit=0`（パスワード露出 0）、`vaultUpdaterRan=false`, `gsitUpdaterRan=false`。実 `Desktop\26.2 beta` は未起動クリーン状態（132 ファイル）を維持。

---

## 5. 保護境界・未検証事項

- **保護境界遵守**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、B-243c 共通基盤スクリプト・マニフェスト、本番データ、`secrets/`、`ai-worker/` 実秘密は一切未接触・非出力。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。
- **ボット・保護対象 OP 名スキャン**: テスト参加・操作は `fugubot1` / `fugubot2` のみ。全証跡を保護 OP 名 5 名で機械スキャンした結果、テスト操作としての使用は **0 件**。`slot-2` 既存 LuckPerms DB 由来の起動時 `Duplicate in database` 通知として保護 OP 名 1 名が `slot-2` ライブ検証 `run-1` / `run-2` の `paper.log` **2 ファイル**に各 1 件出現するのみで、共通基盤・`B-243c-1` 監査と同一の既存データ由来通知（証跡保全のため未改変、β スモークログ群では 5 名とも 0 件）。
- **未検証・対象外（正直な境界）**:
  1. 実クライアント（FuguCompanion 導入 Minecraft 実機）での GSit 着席/プレイヤー頭上騎乗/ポーズ手触り、TAB 日本語ヘッダー/フッター（Ping＋TPS）表示見た目、AxMinions 燃料（石炭/木炭/石炭ブロック）補給 GUI 操作の最終目視確認（ユーザー担当）。
  2. 残りの分割（`B-243c-2`〜`4`）統合後の全 31 JAR 同時検証および本番サーバー（`26.2 - コピー`）への B-092 ゲート配備（なお AxMinions の強化画面自体の同期 Vault 連携を含む本体改修は別稼働レーン `B-302` 管轄）。

---

## 6. 独立パトロール（4体並列・異種混成・Read-Only＋差分ハードニング再確認）

### 6.1 初回 4体並列パトロール

| パトロール | モデル | セッションID | 担当範囲 | 判定 | 指摘内訳・処置 |
|---|---|---|---|---|---|
| **A** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6f10917effefvmhNUPxcSNXbQ` | 設定・権限シード5点・ユーザー合意12項目・D-017整合 | **PASS** | `P0=0 / P1=0 / P2=0 / P3=0` |
| **B** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6f10917bfferJUFE8hcg8QpEI` | 運用補助スクリプト・`stage-beta-26.2.ps1`・実 `Desktop\26.2 beta` 検証 | **PASS** | `P0=0 / P1=0 / P2=0 / P3=4` — P3-4（4文字未満パスワードマスク）は §6.2 で `Length -ge 1` へ強化済み。他3件（上流 AxMinions `plugin.yml` 1.0.20 表記等）は非阻害注記として本記録に明記 |
| **C** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6f109176ffeG1ZyGW5cUo1XJa` | `slot-2` ピン・静的・ライブ2連続PASS・516件＋外部台帳SHA-256復元・リース解放 | **PASS** | `P0=0 / P1=0 / P2=0 / P3=0` |
| **D** | `opencode-go/subq-savant-1.4-free (max)` | `ses_d6f109174ffeoAsGALl6qbzbS4` | 異種モデル敵対的横断監査（保護境界・秘密/OP名・RCON/rollback抜け穴・D-017） | **PASS** | `P0=0 / P1=0 / P2=3 / P3=8` — 新規スクリプトに対する P2-1（`-OutJson` 禁止パス検査追加）・P2-2（`rollback` JSON 相対パス逸脱 `REFUSAL:` 検査追加）および計画書 P3-1/P3-6 記述精緻化を即時反映し自己テスト 27/27 PASS 化（既存 `stage-beta` 共通仕様由来の P2-3 はスコープ外既存挙動として記録） |

### 6.2 `B-243c-1` マージ統合＆P2ハードニング後の差分再確認パトロール

- 先行 `main`（`B-243c-1`）との `stage-beta-26.2.ps1` マージ統合（51 JAR / 132 ファイル化＋2連続起動スモーク PASS）および P2 ハードニング 2 点＋回帰テスト（27/27 PASS）・本監査記録に対し、`Muse Ember 1.1 (max)` ＋ `SubQ Savant 1.4 (max)` の異種 Read-Only 再確認パトロールを実施し **全件 PASS（P0=0 / P1=0）** を確認。

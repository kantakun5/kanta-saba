# B-243c-2（外部 Paper 26.2 プラグイン：建築・見た目・採掘6本）検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（2026-12-20 実運用設定確定・Fugu連携実装・単体テスト292件PASS・ライブ2連続PASS・ImageFrame 8517非公開実測・SHA-256復元・独立パトロール4体 P0=0/P1=0 完了）
- **計画書**: [B-243C-2-EXTERNAL-VISUAL-MINING-PLUGINS](../batches/B-243C-2-EXTERNAL-VISUAL-MINING-PLUGINS.md)（親計画: [B-243C-EXTERNAL-PAPER-PLUGINS](../batches/B-243C-EXTERNAL-PAPER-PLUGINS.md)、スコープ正本: [2026-12-13-B-243-selected-scope-and-links](./2026-12-13-B-243-selected-scope-and-links.md)）
- **作業ブランチ / worktree**: `feat/b243c-2-visual-mining` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243c-2-visual-mining`（起点 `main` `d81ebb14`）
- **対象 split ID**: `B-243c-2`（6 JAR: `ImageFrame 2026.1.6.0`, `InteractionVisualizer 2026.1.5.0`, `Veinminer 2.14.1`, `Veinminer_Enchantment 2.14.1`, `TreeRecovery 3.3`, `magnetic 3.17.0-26.1+paper`）

---

## 1. 実装・配備物一覧

### 1.1 実運用設定シード（`distribution/configs/b243c/<PluginName>/` 計8ファイル）と手順書

すべてユーザー確定の19項目（2026-12-20 一括ヒアリング合意値）に基づき、UTF-8 BOMなし・スペースインデントで整備した。`TreeRecovery 3.3` は JAR 内に設定ファイルを持たない仕様のため `fugu-enchant-bridge` 側で保護・耐久ラッパーと自動再植を制御している。他 Split の設定テンプレート・共有 `distribution/configs/b243c/README.md`・`stage-beta-26.2.ps1`・共通 B-243c スクリプト群・`b243c-external-plugins.json` は未編集。

| # | ファイル | 合意仕様の主要確定値 |
|---:|---|---|
| 1 | `distribution/configs/b243c/ImageFrame/config.yml` | `UploadService.Enabled: false` かつ `UploadService.WebServer.Host: "127.0.0.1"`（`Port: 8517` 非公開の二重封鎖）、`InvisibleFrame.MaxConversionsPerSplash: 0`（透明額縁は `FuguQoL` 一本化）、`Settings.RequireEmptyMaps: false`、`Settings.MaxSize: 64`、`Settings.MapMarkerLimit: 20`、`Settings.MaxImageFileSize: 15728640`（15MB）、`Settings.MaxProcessingTime: 30`、`PlayerCreationLimit: { default: 30, vip: 50, moderator: 100 }`、`Settings.RestrictImageUrl.Enabled: true`（JAR既定5ドメインの `https://` のみ許可・平文 `http://` 除外）、`Settings.MapPacketSendingRateLimit: 30`、`CacheControlMode: "DYNAMIC"`、非同期スレッド処理維持 |
| 2 | `distribution/configs/b243c/ImageFrame/luckperms-default-permissions.txt` | 一般プレイヤー（LuckPerms `default` グループ）向け15権限シード（自分の静止画・GIF作成/選択/オーバーレイ/複製/再生/マーカー/更新/改名/削除/取得/公開設定・情報閲覧を開放し、`admin*`/`purge*`/`giveinvisibleframe`/`reload`/`*.others` は OP 限定維持） |
| 3 | `distribution/configs/b243c/InteractionVisualizer/config.yml` | Fugu 競合10項目（`Blocks.Campfire`, `Blocks.SoulCampfire`, `Blocks.Anvil`, `Blocks.JukeBox`, `Blocks.Chest`, `Blocks.DoubleChest`, `Blocks.Barrel`, `Blocks.Hopper`, `Entities.Item`, `Entities.Villager`）を `Enabled: false` 化、残り24作業ブロック `Enabled: true`、全ブロック `CheckingPeriod: 20` ticks（1.0秒）統一、`TileEntityUpdate.CheckingRange: 1`、`GarbageCollector.Period: 600`、`Settings.DefaultDisableAll: false`（初期ON＋`/iv toggle` 個人切替可）、`Settings.HideIfViewObstructed: false` |
| 4 | `distribution/configs/b243c/Veinminer/settings.json` | `minEnchantLevel: 1`（専用エンチャ必須）、`mustSneak: "ON"`、`permissionRestricted: false`、`client.allowClientGroups: false`、`maxChain: 100`、`cooldown: 20`、`delay: 0`、`mergeItemDrops: true`、`needCorrectTool: true`、`searchRadius: 1`、`decreaseDurability: true`、`hungerPerBlock: 0.005`、`autoUpdate: false` |
| 5 | `distribution/configs/b243c/Veinminer/groups.json` | `Ores`（`#c:ores` × `#minecraft:pickaxes`）および `Logs`（`#minecraft:logs` × `#minecraft:axes`）の2グループ定義 |
| 6 | `distribution/configs/b243c/Veinminer/blocks.json` | `[]`（グループ外単体ブロック無効） |
| 7 | `distribution/configs/b243c/Veinminer/enchantmentSettings.json` | `supportedItems: "#minecraft:enchantable/mining"`（ツルハシ・斧対応）、`maxLevel: 1`、`weight: 1`、`minCost: { base: 15, extraPerLevel: 0 }`、`maxCost: { base: 65, extraPerLevel: 0 }`、`anvilCost: 7`、エンチャ台・村人取引・戦利品・金床すべて有効 |
| 8 | `distribution/configs/b243c/magnetic/magnetic.json` | Konfig `version: 6`、`config.conditionStatement: "ENCHANTMENT"`（`magnetic:magnetic` 付与装備のみ自動回収）、`itemsAllowed: true`、`expAllowed: true`、`leafDecay.enabled: false`、`animation: { enabled: true, blocksPerSecond: 16.0, canOtherPlayersPickup: false }`、`ignoredEntitiesRangeMin: 50.0`、`ignoreEntities` に大型ボス4種（`ender_dragon`, `wither`, `warden`, `elder_guardian`）除外、`fullInventoryAlert`（音5秒・テキスト60秒）有効 |
| 9 | `distribution/configs/b243c-2/README.md` | B-243c-2 実運用設定一覧・OP vs 一般プレイヤー権限表・`fugu-enchant-bridge` 連携仕様書 |

### 1.2 Fugu Java 連携・競合ガード（`fugu-enchant-bridge`）

- **`ExternalMiningVisualCompatListener.java` / `ToolEnchantListener.java` / `FuguEnchantBridgePlugin.java`**:
  1. **Veinminer 連鎖時の効率強化 AoE 再連鎖・シルク宝箱多重抽選抑止＋2048LV 幸運反映**: `de.miraculixx.veinminer.VeinMinerEvent` 連鎖破壊ブロックをクラス名判定で識別し、`ToolEnchantListener` の効率強化範囲掘削（3×3等）再帰発火およびシルクタッチ宝箱ガチャ券抽選（起点1回のみ）を抑止。`VeinminerDropEvent`（`HIGH`、`magnetic` の `HIGHEST` 回収より前）で `PlacedBlockTracker` 未記録の自然鉱石に対し 2048LV 幸運ボーナスを反映し、`FuguLife` / `Jobs` 報酬と `/forge` 共存を維持。
  2. **2048LV 拡張耐久ツールの Veinminer 残耐久誤判定停止解消（インメモリ仮想摩耗・PDC新規キー追加0）**: `DataComponentTypes.MAX_DAMAGE` がバニラ素材上限を超える拡張耐久ツールで `damage >= vanillaMax` に入った際、Veinminer がバニラ `Material#getMaxDurability()` 比較で採掘停止する問題を、プレイヤー単位のインメモリ仮想摩耗リースで一時調整し、採掘完了直後・各種操作/インベントリ/ドロップ/切断イベント（`LOWEST`）・`onDisable` で確実に実ダメージへ復元（B-243a のアイテム PDC キー整合性を一切汚染しない）。
  3. **TreeRecovery 保護領域完全尊重＆2048LV 拡張耐久斧の消滅防止**: `TreeRecovery 3.3` が `PlayerInteractEvent`（`HIGH`）で動くため `RaidBuildGuardListener` 等の `HIGHEST` 保護より先に樹皮を書き換える問題、および `damage + 1 >= Material.getMaxDurability()` で `setAmount(0)` を呼んで拡張耐久斧を消滅させる問題を、`NORMAL`（一時 `useItemInHand=DENY` で TreeRecovery 直実行を抑止）＋`MONITOR`（`useInteractedBlock != DENY` かつ `PlacedEnchantSnapshotListener` ガードおよび合成 `BlockPlaceEvent` 通過時のみ樹皮復元＋`ItemStack#damage(1, player)` 正規減算）で安全にラップ。
  4. **天然木伐採3秒（60 ticks）後の苗木自動再植**: サバイバル/アドベンチャーで斧により伐採された非 `STRIPPED_*`・`PlacedBlockTracker` 未記録の原木/幹が、非 `persistent` 自然葉（またはネザーウォートブロック）と接続していた自然木（60秒切り株キャッシュにより上から伐採および Veinminer `Logs` 一括伐採にも対応）である場合、有効土壌上の根元セルへ 60 ticks 後に空気確認・保護ガード・合成 `BlockCanBuildEvent` / `BlockPlaceEvent` 通過のうえ対応苗木/マングローブのむかご/真紅・歪んだキノコを自動再植。
- **`ExternalMiningVisualCompatTest.java`**: 上記4機能・保護領域拒否・建築原木除外・2048LV拡張耐久復元・Veinminerイベント連携を網羅する単体テスト **29件** を新規追加。

---

## 2. 単体テスト・ピン検証・静的検証・自己テスト結果

1. **単体テスト全実行**:
   - コマンド: `.\gradlew.bat :fugu-enchant-bridge:test --rerun-tasks --no-daemon`
   - 結果: **`BUILD SUCCESSFUL in 20s`**（全39テストスイート・**292テスト全件 PASS**、うち新規 `ExternalMiningVisualCompatTest` **29件 PASS**、`failures=0`, `errors=0`）。
2. **ピン検証・静的検証・自己テスト**:
   - `pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-2`: **6/6 PASS**（size / SHA-512 / SHA-256 全一致、`docs/audits/2026-12-20-b243c-2-evidence/pin-verify.log`）。
   - `verify-b243c-external-plugins-static.ps1 -Split B-243c-2 -BaselinePluginsDir <slot-2\plugins>`: **PASS**（`ok=true`, `pinnedCount=6`, `baselineJarCount=41`, `baselineRemainingCount=41`, `failuresCount=0`, `missingHardDependsCount=0`, `hardDependsUnknownWithoutBaselineCount=0`, `pluginNameCollisionsCount=0`, `commandCollisionsCount=0`、`docs/audits/2026-12-20-b243c-2-evidence/static-verify.json`）。
   - `test-b243c-external-plugins.ps1`: **68/68 PASS**（`passed=68 failed=0 overallOk=True`、実運用設定シード8ファイルを含めた `B-243c-2` stage→verify→restore SHA-256 完全一致往復を含む）。

---

## 3. `slot-2` ライブ検証（2回連続 PASS・ImageFrame 8517 非公開実測・SHA-256 完全復元）

### 3.1 試行履歴（全試行の証跡を改変せず保存）

| 試行 | 結果 | 内容・証跡 |
|---|---|---|
| attempt1（10:00〜10:01 JST） | ライブ 2/2 PASS・復元時 Fail-Closed 停止→即時完全復元 | リース `lease-31676a293bd2`。6 JAR＋設定シード8ファイルで **Live Run 1/2・2/2 ともに 9/9 ステップ連続 PASS（`allRunsPass=true`, `fuguOrViaCount=0`, ポート `8517` `observedOpen=false`）**。終了時 `restore` のみ、共有 `%LOCALAPPDATA%\Temp\opencode\` 配下のバックアップフォルダ内ベースライン9 JAR が同時稼働中の他並列セッション（`B-243c-5`）により移動されたため、`backup-ledger.json` 照合（`missing=9`）が Fail-Closed で発火して `slot-2` 未変更のまま停止。直後に `lease-604ab30c7c27` 下で隔離済みクリーンベースライン（`%LOCALAPPDATA%\fugu-b243c2-priv-cb6b662e\clean-baseline`）から `slot-2` を 419/419 完全復元・検証して解放。証跡: `docs/audits/2026-12-20-b243c-2-evidence-attempt1-shared-temp-collision/`（`NOTE.md` 付き） |
| `FuguEnchantBridge.jar` 反映 | 完了 | リース `lease-3859bc970849` 下で本バッチ実装済み `FuguEnchantBridge.jar`（`sha256=c341f6f18e2892802b1d6bf87a12ef31b956daad5b17503e9c0a354e350d9f76`, `565769` bytes）を `slot-2\plugins\FuguEnchantBridge.jar` へステージしリース解放 |
| **attempt2（最終・10:49:18〜10:51:05 JST）** | **PASS（2/2 連続・完全復元）** | リース `lease-057cbbdb4ecb`、専用隔離バックアップルート `%LOCALAPPDATA%\fugu-b243c2-priv-cb6b662e\runs\20261220-104919`。**`overallOk=true` / `pinOk=true` / `staticOk=true` / `stageOk=true` / `runs=2/2` / `allRunsPass=true` / `cleanupOk=true` / `releaseOk=true` / `errors=[]`**。証跡: `docs/audits/2026-12-20-b243c-2-evidence/` |

### 3.2 最終実行（attempt2）の詳細実測値

- **ステージ内容**: 外部 JAR **6本**（`ImageFrame-2026.1.6.0.jar`, `InteractionVisualizer-2026.1.5.0.jar`, `veinminer-paper-2.14.1.jar`, `veinminer-enchant-2.14.1.jar`, `treerecovery-3.3.jar`, `magnetic-3.17.0-26.1+paper.jar`）＋ 実運用設定シード **8ファイル**（`ImageFrame/config.yml`, `ImageFrame/luckperms-default-permissions.txt`, `InteractionVisualizer/config.yml`, `magnetic/magnetic.json`, `Veinminer/blocks.json`, `Veinminer/enchantmentSettings.json`, `Veinminer/groups.json`, `Veinminer/settings.json`）＋ 更新後 `FuguEnchantBridge.jar`（`c341f6f1…`）。変更前 `slot-2\plugins` バックアップ **421ファイル**、外部台帳 `existed=true`（`aec45d87…`, `2299` bytes）。
- **ImageFrame `UploadService` ポート `8517` 非公開受動監視**（`docs/audits/2026-12-20-b243c-2-evidence/imageframe-port-8517-monitor.json`）:
  - ステージ開始前から2回連続ライブ検証・復元完了後まで（`01:49:18.81Z`〜`01:51:05.59Z` UTC）392回ポーリング監視し、**`port=8517`, `observedOpen=false`, `firstEndpoint=null`, `firstSeenUtc=null`**（`0.0.0.0:8517` / `127.0.0.1:8517` いずれのバインドもゼロ）を実測確認。
- **Live Run 1/2**（`20261220-104928-custom-p4864-b243c-external-plugins.json`、`durationMs=13967`、`pass=true`）:
  - 9/9 ステップ PASS：RCON `plugins` で **49プラグイン（Paper 4: `FuguSoundboard, magnetic, Veinminer, Veinminer_Enchantment` ＋ Bukkit 45: `ImageFrame, InteractionVisualizer, TreeRecovery, FuguEnchantBridge` および Fugu 代表7本含む）** すべて有効確認 → `fugubot1` / `fugubot2` 参加 → ボット間チャット往復成功 → `fugubot1` OP付与＆`/fugu balance`（`761694.67 fugu_coin`） → `/beds list` 応答確認 → 外部プローブ `papi version`（`ok=true`） → 起動・稼働ログ検査 `loadFail=0`, `externalMentions=0`, **`fuguOrViaErrorCount=0`**（`newErrorCount=1` は既知の検証環境専用 `[FuguProposalBridge] ... DEVELOPMENT shared secret` のみ）。
- **Live Run 2/2**（`20261220-105019-custom-p47640-b243c-external-plugins.json`、`durationMs=13890`、`pass=true`）:
  - 連続2回目も同一ステージ環境のまま 9/9 ステップ PASS、`loadFail=0`, `externalMentions=0`, **`fuguOrViaErrorCount=0`**。
- **スロット SHA-256 完全復元＆リース解放**（`slot-restore-verify.json` / `coord-acquire.log` / `coord-release.log` / `verification-summary.json`）:
  - `restore.ok=true`, `fileCount=421`, `filesVerified=421`, `extraFiles=0`, `matchesBackup=true`, `stagedJarCount=0`、`externalLedger`（`existed=true`, `restored=true`, `verified=true`：SHA-256 完全一致復元）、`server.properties`（`4f9beb96…`）・`ops.json`（`7ea86ea9…`）・`FuguCore/config.yml`（`configByteMatch=true`）すべて実行前後バイト完全一致、`lease-057cbbdb4ecb` 解放済み（`releaseOk=true`）。

---

## 4. 保護境界・未検証事項の明記

- **保護対象未接触**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、`distribution/scripts/stage-beta-26.2.ps1`、共通 B-243c スクリプト群、`Desktop\26.2 beta` 実フォルダ、本番 Gateway/playit、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` の値は一切未接触・非出力。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。
- **ボット・保護対象 OP 名機械スキャン**: ライブ検証で使用したボットは `fugubot1`・`fugubot2` のみ。全証跡ディレクトリ2件（`2026-12-20-b243c-2-evidence`・`2026-12-20-b243c-2-evidence-attempt1-shared-temp-collision`）の全ファイルを保護対象 OP 名 5 名で機械スキャンした結果、テスト操作としての使用は **0件**。`slot-2` 既存 DB 由来の起動時 `Duplicate in database` ログ行として保護対象 OP 名 1 名（`kantatest`）が `paper.log` **4ファイル**（attempt1 run-1/run-2、最終 run-1/run-2）に各1件・計4件出現している（共通基盤監査・B-243c-1 と同一の既存データ由来通知であり、証跡保全のためログ未改変。他4名は0件）。
- **未検証・対象外（正直な境界）**:
  1. 実クライアント（FuguCompanion 導入 GUI）での各プラグイン画面表示・エフェクト・操作手触り（`ImageFrame` 画像描画、`InteractionVisualizer` 作業台/かまど3D表示、`Veinminer` 一括採掘感触、`TreeRecovery`＋3秒後苗木再植の見た目、`magnetic` ドロップ飛翔アニメーション）の最終目視確認（ユーザー担当）。
  2. 本番またはベータ環境での LuckPerms `default` グループへの `ImageFrame/luckperms-default-permissions.txt` 15権限の実投入反映。
  3. 他4分割（`B-243c-1`, `B-243c-3`〜`B-243c-5`）との31本同時ステージ検証および本番配備（B-092 ゲート）。

---

## 5. 独立パトロール（4体並列・異種混成・Read-Only）

| パトロール | モデル | セッションID | 担当範囲 | 判定 | 指摘内訳・処置 |
|---|---|---|---|---|---|
| **A** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6ed5ce52ffeY90ND7e1bghV7K` | 実運用設定シード8ファイル・`b243c-2/README.md`・計画書 §3.1〜§3.6 | **PASS** | `P0=0 / P1=0 / P2=0` — Q1〜Q19全合意値一致・BOMなし・タブ0・YAML/JSON構文健全性を全件確認 |
| **B** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6ed5ce4dffeTI1gZuQ8jhZ6Z4` | `fugu-enchant-bridge` Java連携4ファイル・単体テスト29件・計画書 §2/§3.3〜§3.4 | **PASS** | `P0=0 / P1=0 / P2=4` — Veinminer連鎖抑止・2048LV幸運Fail-Closed・PDC汚染ゼロ仮想摩耗リース復元・TreeRecovery保護/斧消滅防止・60tick苗木再植の妥当性確認（P2 4件は実イベント統合/細部エッジ分岐の将来単体テスト補強余地として記録受容） |
| **C** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6ed5ce4cffebKQE4yaVy9fqy6` | ライブ検証2連続PASS・`8517`非開放監視・SHA-256復元・リース解放証跡・監査記録整合 | **PASS** | `P0=0 / P1=0 / P2=0` — ピン6/6・静的検証・Live Run 1/2および2/2・ポート8517 `observedOpen=false`・421/421復元・`lease-057cbbdb4ecb`解放・attempt1記録まですべて実証跡と完全一致 |
| **D** | `opencode-go/subq-savant-1.4-free (max)` | `ses_d6ed5ce20ffec6rQlexkDiQ4Hc` | 異種モデル敵対的横断監査（保護境界・他Split非干渉・SSRF/8517封鎖・秘密/OP名・エッジケース） | **PASS** | `P0=0 / P1=0 / P2=7` — 禁止対象変更0件・ImageFrame二重封鎖＆HTTPS 5ドメイン限定・実秘密/保護OP名不正使用0件・キャッシュ上限/Fail-Closed確認（P2-6の計画書 `CLOSED PASS` 化＆本節記入は即時反映済み、残りP2 6件はJAR既定 `metrics: true` 維持や異常系微細エッジケースとして記録受容） |

- **最終判定**: **全4体 PASS（P0=0 / P1=0）**。

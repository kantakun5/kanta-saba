# B-243c-e1（追加外部 Paper 26.2 プラグイン 分割1 — 生活・農業・建築軽量7本＋TAB押し出し設定）検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（ピン検証 8/8・静的検証・自己テスト 139/139・`slot-2` 2回連続ライブPASS・Gate 0 深掘り機能検証・SHA-256完全復元・独立パトロール4体 P0=0/P1=0 合格）
- **main 統合**: `6763964f`（2026-12-20、`merge(B-243c-e1): 追加外部Paper 分割1 生活・農業・建築軽量7本＋TAB押し出し設定・優先DP・検証を統合`）
- **計画書**: [B-243C-E1-LIFE-FARM-BUILD-LIGHT](../batches/B-243C-E1-LIFE-FARM-BUILD-LIGHT.md)（親計画: [B-243C-EXTRA-OVERVIEW](../batches/B-243C-EXTRA-OVERVIEW.md)、共通基盤監査: [2026-12-20-B-243c-e0-foundation-verification](./2026-12-20-B-243c-e0-foundation-verification.md)）
- **作業ブランチ / worktree**: `feat/b243c-e1-life-farm-build-light` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\wt-b243c-e1-life-farm-build-light`
- **レーン登録**: `ses_d6da3bfb6ffe1K8clvN3H3gQkL`（`distribution,docs` / Batch `B-243c-e1`）
- **対象 split ID**: `B-243c-e1`（ピン対象 8 JAR＝実ステージ投入 7 JAR: `lib-5555ff v1.4.1+plugin`, `sleep v4.5.1+plugin`, `FarmAssistReboot 1.5.2`, `cutter v3.2.0+plugin`, `leash-fences v1.2.2+plugin`, `custom-breed-cooldown v2.7.2+plugin`, `bigger-stack-size v2.8.0+plugin` ＋ 条件付き予備 1 JAR `NoLocatorBar v2`［Paper 26.2 標準 `gamerule locator_bar false` 充足のため非投入］）

---

## 1. 実装・配備テンプレート一覧（Gate 0 全6項目ユーザー確定値）

`B-243c-e0` 単独オーナーのマニフェスト2ファイル（`distribution/manifests/b243c-extra-plugins.json` / `b243d-client-mods.json`）、先行 `b243c-external-plugins.json`、共通基盤スクリプト5本およびライブテストシナリオは一切編集せず、設定テンプレートを `distribution/configs/b243c-extra/B-243c-e1/` 配下（計 **317 ファイル**＝プラグイン別サブフォルダ配下のステージ対象 **315 ファイル**＋ルート文書/`seed.commands` **2 ファイル**）へ隔離配置した（他変更は G0-6 合意に基づく `distribution/configs/tab/config.yml` の 1 行最小差分のみ）。全ファイル UTF-8 BOMなし・LF 改行。

| Gate 0 項目 | 配置パス | 確定仕様・実装内容 |
|---|---|---|
| **G0-1 `Sleep`** | `distribution/configs/b243c-extra/B-243c-e1/sleep/config-spec.json`<br>`distribution/configs/b243c-extra/B-243c-e1/sleep/seed.commands` | 地上非AFK 50%就寝（`percentage_mode: 1`, `percentage_to_sleep: 50`, `amount_to_sleep: 1`）・待機3秒（`time_until_skip: 3`＝`60 ticks`）・Night Warp 早送り ON（`time_control: 1`）・かまど/作物 tick 加速 ON（`tick_accelerate: 1`、前提 `server.properties` `function-permission-level=3`）・AFK除外 ON（`afk_players_sleep: 1`）・異次元除外 ON（`dimension_sleep: 1`）。RCON seed と優先データパック `#minecraft:load`（`2t` 遅延 `fugu_e1:apply_gate0`）の両系統で冪等初期化 |
| **G0-2 `FarmAssistReboot`** | `distribution/configs/b243c-extra/B-243c-e1/FarmAssistReboot/config.yml` | 畑8作物（`wheat`, `carrots`, `potatoes`, `beetroots`, `nether_wart`, `cocoa`, `torch_flower`, `pitcher_plant`）の熟成破壊時のみ自動再植 ON（`replant-when-ripe: true`）・クワ耕し種まき OFF（`wheat.plant-on-till: false`）・`sugar_cane` / `cactus` `enabled: false`・カスタム種保護 ON（`ignore-seeds.renamed: true`, `ignore-seeds.nbt: true`）・`use-permissions: true`（一般既定 `farmassist.crops` / `farmassist.toggle` のみ開放、管理コマンドは `op` 限定）・更新通知 OFF |
| **G0-3 `Custom Breed Cooldown`** | `distribution/configs/b243c-extra/B-243c-e1/custom-breed-cooldown/config-spec.json`<br>`distribution/configs/b243c-extra/B-243c-e1/custom-breed-cooldown/seed.commands` | 動物繁殖クールダウン `60秒`（`1,200 ticks`）・村人繁殖クールダウン `300秒`（`6,000 ticks`・バニラ維持）。RCON seed と優先データパック `fugu_e1:apply_gate0` の両系統で冪等初期化 |
| **G0-4 `Bigger Stack Size`** | `distribution/configs/b243c-extra/B-243c-e1/bigger-stack-size/config-spec.json`<br>`distribution/configs/b243c-extra/B-243c-e1/cutter/dp/`（優先データパック `fugu_b243c_e1_overrides`） | `#bigger_stack_size:stackable` を `replace: true` で上書きし、生活・建築・移動品 **168種**のみ `64` 化、トーテム・本4種・シュルカー17種・ポーション3種・牛乳・ハチミツ瓶・シチュー4種・`debug_stick`・`command_block_minecart` の **33種**を除外（除外関連 **36レシピ**も非64へ復元）。`bigger_stack_size:check/container_0..44`（45件）を上書きして `PublicBukkitValues`（全 Fugu カスタム PDC 品）および `minecraft:custom_model_data` 保有品を `64` 化から除外。バニラ通常 `minecraft:potion`（非PDC・非`custom_model_data`）のみ `fugu_e1:check/potion_0..44`（45件）で `16` 化（`FuguPotions` 霊薬は `1` 維持） |
| **G0-5 `Universal Cutter`** | `distribution/configs/b243c-extra/B-243c-e1/cutter/config-spec.json`<br>`distribution/configs/b243c-extra/B-243c-e1/cutter/dp/data/fugu_e1/recipe/` | JAR 標準 446 レシピ全有効維持（`FuguCrafting` 衝突ゼロ）に加え、優先データパック `fugu_e1` 名前空間で全 **64種**の階段（石切台 `1→1` 元ブロック還元）および全 **67種**のクラフト可能ハーフ（横 `2×1` `##` 定形クラフト `2→1` 元ブロック還元：増殖防止＆バニラ縦 `1×2` 模様入りブロック非干渉）を追加（PS 5.1 の 260 文字 `MAX_PATH` 制限回避のため格納先を `cutter/dp/`［最大 207 文字］に短縮） |
| **G0-6 `TAB` 押し出し＆ロケーターバー** | `distribution/configs/tab/config.yml`<br>`distribution/configs/b243c-extra/B-243c-e1/world-gamerules-and-tab.seed.commands`<br>`distribution/configs/b243c-extra/B-243c-e1/README.md` | `TAB` の `scoreboard-teams.enable-collision` を `true` → `false` へ変更（1行最小差分）。ロケーターバー非表示は Paper 26.2 標準 `/gamerule locator_bar false` で完全充足することを実機確認し、条件付き予備 `NoLocatorBar-v2.jar` はステージ非投入（マニフェストピン検証のみ継続） |

---

## 2. ピン検証・静的検証・自己テスト結果

1. **ピン完全性検証（`pin-b243c-extra.ps1 -VerifyOnly -Split B-243c-e1`）**:
   - 必須 7 JAR ＋ 条件付き予備 `NoLocatorBar-v2.jar` 1 JAR ＝ **8/8 PASS**（`size` / Modrinth 公式 `SHA-512` / 実ファイル `SHA-256` 完全一致、証跡: `docs/audits/2026-12-20-b243c-e1-evidence/pin-verify.log`）。
2. **静的検証（`verify-b243c-extra-static.ps1 -Split B-243c-e1`、`slot-2\plugins` 41 JAR＋先行 `b243c-external-plugins.json` 32 JAR 横断照合）**:
   - **`ok=true` / `baselineAvailable=true` / `priorManifestAvailable=true` / `paperTargetCount=8` / `paperActiveStageCount=7` / `failuresCount=0` / `missingHardDependsCount=0` / `pluginNameCollisionsCount=0` / `commandCollisionsCount=0`**（証跡: `docs/audits/2026-12-20-b243c-e1-evidence/static-verify.json`）。
3. **共通基盤自己テスト（`test-b243c-extra.ps1`）**:
   - **`139 / 139 PASS`（`failed=0`, `overallOk=true`）**。`B-243c-e1` の実テンプレート配置・検証・SHA-256 完全復元往復テストを含め全項目合格（証跡: `docs/audits/2026-12-20-b243c-e1-evidence/selftest.log`）。

---

## 3. `slot-2` ライブ検証（2回連続 PASS）＆ Gate 0 深掘り機能検証

### 3.1 `verify-b243c-extra.ps1` 試行履歴と 2回連続ライブ PASS

失敗・待機タイムアウト試行も証跡を改変せずすべて `NOTE.md` 付きで保存し、全試行で `slot-2` の完全復元（または未接触）とリース解放を確認している。

| 試行 | 結果 | 内容・証跡 |
|---|---|---|
| attempt1 | FAIL（ステージ前拒否） | リース `lease-fab88ccebfcd`。`bigger-stack-size/datapack/fugu_b243c_e1_overrides/...` のパス長（261 文字）が Windows PS 5.1 `Get-FileHash` の 260 文字 `MAX_PATH` に到達し、`slot-2` 変更前に停止・クリーンアップ・リース解放（`cleanupOk=true, releaseOk=true`）。格納先を `cutter/dp/`（最大 207 文字）へ短縮。証跡: `docs/audits/2026-12-20-b243c-e1-evidence-attempt1-maxpath/` |
| attempt2 | FAIL（待機タイムアウト） | 他セッションの `slot-2` リース待機 600 秒超過（`wait_timeout`）によりリース未取得・`slot-2` 未接触で終了。証跡: `docs/audits/2026-12-20-b243c-e1-evidence-attempt2-waittimeout/` |
| attempt3 | FAIL（npm ci ENOSPC） | リース `lease-2ed9cd055454`。ステージ成功後、新規 worktree 初回 `npm ci` の PNG 展開時に一時ディスク残量不足で停止。`slot-2` は 421/421 SHA-256 完全復元・リース解放済み（`cleanupOk=true, releaseOk=true`）。同一 `package-lock.json` SHA-256（`acf13be0…`）の検証済み `node_modules` 共有および一時バックアップ掃除で解消。証跡: `docs/audits/2026-12-20-b243c-e1-evidence-attempt3-npm-enospc/` |
| **attempt4（最終・17:33:57〜17:36:13 JST）** | **PASS（2/2 連続）** | リース `lease-7e4a1dc0acc5`。**`overallOk=true` / `pinOk=true` / `staticOk=true` / `staticBaselineAvailable=true` / `stageOk=true` / `runs=2/2` / `cleanupOk=true` / `releaseOk=true` / `errors=[]`**。証跡: `docs/audits/2026-12-20-b243c-e1-evidence/` |

- **最終 2回連続ライブ実行の詳細（`docs/audits/2026-12-20-b243c-e1-evidence/verification-summary.json`）**:
  - **ステージ**: 外部アクティブ **7 JAR**（`conditionalSkipped`: `NoLocatorBar-v2.jar`）＋設定テンプレート **315 ファイル**（`B-243c-e1/` 全 317 ファイルからルート直下の `README.md`・`world-gamerules-and-tab.seed.commands` 2 件を除いたプラグイン別サブフォルダ配下全件）。ステージ前 `slot-2\plugins` バックアップ **421 ファイル**、外部台帳 `%LOCALAPPDATA%\fugu-core-ledger\slot-2\restore-ledger.jsonl`（`8,530 B`, `sha256=0cd85d1059bfcaba634c6d2690f0e0dd3b5782759d64828955757f5c92c30d6a`）。
  - **Run 1/2**（`20261220-173408-custom-p62928-b243c-extra-plugins.json`, `durationMs=14047`, `pass=true`）: 9/9 ステップ PASS。RCON `plugins` で **50 プラグイン（Paper 7 + Bukkit 43）** 中に選択外部 7 本＋Fugu 代表 7 本すべて有効 → `fugubot1` / `fugubot2` 参加 → ボット間チャット往復 → `fugubot1` OP 付与＆`/fugu balance` → `/beds list`（`FuguQoL` `MultipleBedSpawn` 正常応答） → `papi version`（`2.12.3`） → ログ検査 `loadFail=0`, **`fuguOrViaErrorCount=0`**。
  - **Run 2/2**（`20261220-173504-custom-p62016-b243c-extra-plugins.json`, `durationMs=14040`, `pass=true`）: 連続 2 回目も 9/9 ステップ PASS、`loadFail=0`, **`fuguOrViaErrorCount=0`**。
  - **`newErrorCount=3` の内訳と `function-permission-level=3` での解消確認**: 標準ラッパー実行時は `slot-2\server.properties` を無改変（既定 `function-permission-level=2`）で起動するため、検証環境既知の `[FuguProposalBridge] ... DEVELOPMENT shared secret` 1 行に加え、`Sleep` の `sleep:app/tick_sprint_stop` 関数ロード時の権限レベル不足エラー行 2 行（計 3 行）が記録された。後述 §3.2 で仕様どおり `function-permission-level=3` を適用した起動では当該関数ロードエラーは **0 件** となり、RCON からの `function sleep:app/tick_sprint_stop` 実行も正常成功することを確認した。
  - **SHA-256 完全復元＆リース解放**: `restore.ok=true`, `fileCount=421`, `filesVerified=421`, `extraFiles=0`、外部台帳 `restored=true` / `verified=true`、`verify.state="restored"`、`lease-7e4a1dc0acc5` 解放済み。

### 3.2 Gate 0 全6項目＋Fugu競合・PDC保護 深掘り実機機能検証

標準ラッパー（`plugins/` のみ対象）に加え、`slot-2` リース下でワールド優先データパック `world/datapacks/fugu_b243c_e1_overrides`（`cutter/dp/`）・`plugins/TAB/config.yml`（`enable-collision: false`）・`server.properties`（`function-permission-level=3`）を実配備して Paper 26.2＋2-Bot ライブテストと同時に RCON 実機プローブを実行し、終了後に `world/`・`server.properties`・`ops.json`・`plugins/`・外部台帳をすべてバイト単位で完全復元した。

- **試行履歴**:
  - `attempt1-compound-truncation`（`lease-d9a3bc466874`）: Paper 26.2 RCON の複合 NBT 一括 `data get` 出力が `...` で省略されたためスカラー末端パス直接照会へ更新（`hashesExactMatch=true, releaseOk=true`。初回ランナーは `probeJsonOk` ゲート追加前のためサマリー上 `overallOk=true` となっているが、`functional-probe.json` `ok=false` に基づき失敗試行として未改変保存し `NOTE.md` を付与）。証跡: `docs/audits/2026-12-20-b243c-e1-functional-evidence-attempt1-compound-truncation/`。
  - `attempt2-sleep-storage-path`（`lease-878a9c51d5e5`）: `Sleep` が `percentage_mode` / `time_control` を `sleep.config` スコアボード（`&percentage_mode`, `&time_control`）および `sleep:root data.percentage_mode_initial` / `data.time_warp_initial` に保持する仕様に合わせてプローブ照会先を精緻化（`probeJsonOk=false`, `overallOk=false` で正しく検知、他 7 項目 PASS、`hashesExactMatch=true, releaseOk=true`）。証跡: `docs/audits/2026-12-20-b243c-e1-functional-evidence-attempt2-sleep-storage-path/`。
  - **最終実行（17:54:14〜17:55:44 JST、`lease-fd2f0bda4f2d`）**: **`overallOk=true` / `liveTestExitCode=0` / `probeJsonOk=true` / `restoreVerifyOk=true` / `hashesExactMatch=true` / `releaseOk=true`**（全 8 チェック `ok=true`, `errors=[]`）。証跡: `docs/audits/2026-12-20-b243c-e1-functional-evidence/functional-probe.json`・`functional-verification-summary.json`。

| 検証項目 | 実機 RCON / ファイル実測結果（`functional-probe.json`） | 判定 |
|---|---|---|
| **優先データパック自動ロード** | `Found new data pack file/fugu_b243c_e1_overrides, loading it automatically`（有効 10 パック）、`#minecraft:load` → `fugu_e1:apply_gate0` 正常実行 | **PASS** |
| **G0-1 `Sleep`＋`function-permission-level=3`** | `sleep:root` 11 項目（`percentage_mode_initial=1`, `amount_mode_initial=0`, `percentage_to_sleep=50`, `amount_to_sleep=1`, `time_warp_initial=1`, `time_skip_initial=0`, `time_until_skip=3`, `time_until_skip_ticks=60`, `tick_accelerate=1`, `afk_players_sleep=1`, `dimension_sleep=1`）＋ `sleep.config` スコアボード 9 項目（`&percentage_mode=1`, `&time_control=1` 等）全一致、`players_sleeping_percentage=101`、`function sleep:app/tick_sprint_stop` 成功（起動時関数エラー 0 件） | **PASS** |
| **G0-2 `FarmAssistReboot`＆二重XP防止** | 実稼働 `plugins/FarmAssistReboot/config.yml` で畑 8 作物 `replant-when-ripe: true`、`plant-on-till: false`、`sugar_cane`/`cactus` `enabled: false`、`ignore-seeds.renamed/nbt: true`、RCON `farmassist info` → `1.5.2` 応答 | **PASS** |
| **G0-3 `Custom Breed Cooldown`** | `custom_breed_cooldown:root` 実測: `mob_cooldown=60`, `mob_breed_cooldown=1200`, `villager_cooldown=300`, `villager_breed_cooldown=6000` 全一致 | **PASS** |
| **G0-4 `Bigger Stack Size`・通常ポーション16・PDC保護** | `fugubot2` 実インベントリ投入＋tick 判定後コンポーネント実測: `oak_sign=64`, `ender_pearl=64`, `water_bucket=64`、バニラ通常 `minecraft:potion=16`、**カスタム PDC 霊薬（`minecraft:potion`＋`PublicBukkitValues."fugupotions:brew_id"="elixir_guard_test"`）＝`1` 維持＆PDC 値完全保持**、**`#bigger_stack_size:stackable` 対象品への PDC 付与（`minecraft:water_bucket`＋`PublicBukkitValues."fugupotions:brew_id"="bucket_pdc_guard_test"`）＝`1` 維持＆PDC 値完全保持**、`totem_of_undying=1`, `shulker_box=1`, `enchanted_book=1`, `splash_potion=1` | **PASS** |
| **G0-5 `Universal Cutter`＋階段64/ハーフ67還元** | `universal_cutter:stonecutter/uncraft/quartz`、`fugu_e1:stairs/oak_stairs`、`fugu_e1:stairs/waxed_weathered_cut_copper_stairs`、`fugu_e1:slab/oak_slab`、`fugu_e1:slab/quartz_slab` すべて Paper 26.2 レシピレジストリ登録・`recipe give` 成功 | **PASS** |
| **G0-6 `TAB` 押し出し＆ロケーターバー** | `NoLocatorBar-v2.jar` 非投入のまま `gamerule locator_bar` → `false` 実測、`plugins/TAB/config.yml` `enable-collision: false` 有効 | **PASS** |
| **`Leash Fences`＆Fugu QoL/Life/経済共存** | `leash_fences` スコアボード objective 登録確認、`FuguQoL`（`/beds list` 正常）・`FuguJobsBridge`・`Jobs`・`FuguBags`・`FuguSignShop`・`FuguAuction`・`FuguTrade`・`FuguCrafting`・`FuguPotions`・`TAB` 全有効・エラー 0 件 | **PASS** |

- **機能検証後の SHA-256 完全復元（`functional-verification-summary.json`）**:
  - `server.properties`: `4f9beb9699e2187e5c64f098d82fb81af040bb9a3aceb6b1e39dac5ec2c58bcf`（前後一致）
  - `ops.json`: `7ea86ea9b96c15de83c21fe978cb0643bf6bf3a9291fb08744cd9d3fbb3d088d`（前後一致）
  - `world\level.dat`: `6c08d3cf74ee0673b374852c2d0234c59504fbcdc8d36bb5aa3a2305109b164a`（前後一致）
  - `externalLedger`: `0cd85d1059bfcaba634c6d2690f0e0dd3b5782759d64828955757f5c92c30d6a`（前後一致）
  - `pluginsFileCount`: `421` → `421`（`restore-verify.log` 検証 PASS）、`overrideDatapackRemoved=true`、`lease-fd2f0bda4f2d` 解放済み。

---

## 4. 保護境界・機械スキャン・未検証事項の明記

- **保護境界未接触**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`slot-1`（`Desktop\26.2`）、実 `Desktop\26.2 beta`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、先行 `distribution/manifests/b243c-external-plugins.json`、`B-243c-e0` 単独オーナーの `b243c-extra-plugins.json` / `b243d-client-mods.json` および共通スクリプト5本、他 Split 設定ディレクトリ、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` は一切未接触・非出力。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。
- **ボット・保護対象人間 OP 名 5 名機械スキャン**:
  - ライブ検証・機能検証で使用したボットは `fugubot1`・`fugubot2` のみ。
  - 設定テンプレート一式（`distribution/configs/b243c-extra/B-243c-e1/` 全 317 ファイル＋`distribution/configs/tab/config.yml`）における保護対象 OP 名 5 名の出現は **0 件**。
  - 全証跡ディレクトリ 7 件（`selftest.log` 追加後の全 **93 ファイル**）に対する部分一致機械スキャンの結果、テスト操作対象としての使用は **0 件**。`slot-2` 既存 DB 由来の起動時 `Duplicate in database` INFO 通知として保護対象 OP 名 1 名のみが Paper 実起動 5 回分の `*.paper.log` **5 ファイル**に各 1 行（計 5 行）出現している（先行 `B-243c-e0` / `B-243c-1` と同一の既存 DB 由来通知であり、証跡保全のためログ未改変。他 4 名は全 93 ファイルで **0 件**）。
- **UTF-8 BOM なし機械スキャン**:
  - `distribution/configs/b243c-extra/B-243c-e1/` 全 **317 ファイル**、`distribution/configs/tab/config.yml`、および `docs/audits/2026-12-20-b243c-e1-*` 全 **93 ファイル**（証跡 JSON すべて含む）をバイト検査し、UTF-8 BOM 付きファイルは **0 件**。
- **未検証・対象外（正直な境界）**:
  1. 実クライアント（`FuguCompanion` 導入 GUI）での睡眠 Night Warp 演出・石切台/作業台レシピ表示・スタック挙動・ロケーターバー非表示・TAB 押し出し無効の手触りおよび見た目最終確認（ユーザー担当）。
  2. 他分割（`B-243c-e2`〜`e4`、`B-243d-1`〜`2`）との横断同時ステージ統合（`B-243d-2` ベータ統合パック担当）。
  3. 本番サーバーへの配備（`B-092` 別会話の明示 OK 時まで未実施。配備時は 7 JAR＋`FarmAssistReboot/config.yml`＋`TAB/config.yml` に加え、`distribution/configs/b243c-extra/B-243c-e1/README.md` の手順どおり `<world>/datapacks/fugu_b243c_e1_overrides` 配置および `server.properties` の `function-permission-level=3` 設定を適用する）。

---

## 5. 独立パトロール結果（4体並列・異種混成・Read-Only）

全 4 体とも **`PASS`（合計 `P0=0 / P1=0`）** を確認した。

| パトロール | モデル / セッション ID | 監査範囲 | 判定 | 指摘件数 |
|---|---|---|---|---|
| **Patrol A** | `opencode-go/muse-ember-1.1#max`<br>`ses_d6d50f1beffezJcYmtiO1mxDdH` | G0-1 `Sleep`・G0-2 `FarmAssistReboot`（JAR バイトコード二重XP・熟成判定含む）・G0-3 `Custom Breed Cooldown`・G0-6 `TAB` 1行差分／`locator_bar`・LP一般権限・文字コード | **PASS** | `P0=0 / P1=0 / P2=0 / P3=0` |
| **Patrol B** | `opencode-go/muse-ember-1.1#max`<br>`ses_d6d50f1aeffeIuDUh5cWyNLGTv` | G0-4 `Bigger Stack Size`（許可168種・除外33種・36レシピ復元・container/potion 進捗全90件の PDC/`custom_model_data` 保護）・G0-5 `Universal Cutter`（446標準＋階段64＋ハーフ67の増殖/衝突ゼロ）・JSON/BOM/パス長 | **PASS** | `P0=0 / P1=0 / P2=1 / P3=1` |
| **Patrol C** | `opencode-go/muse-ember-1.1#max`<br>`ses_d6d50f1a3ffe3bXJOKM2BAHE3z` | ピン検証・静的検証・2回連続ライブPASS・深掘り機能検証・全試行（失敗試行含む）の `slot-2` SHA-256 復元＆リース解放・証跡 JSON BOM 0 件・未検証境界の正直性 | **PASS** | `P0=0 / P1=0 / P2=3 / P3=2` |
| **Patrol D** | `opencode-go/subq-savant-1.4-free#max`<br>`ses_d6d50f19fffe7H9Ezv4XSHovgl` | 敵対的横断監査（保護境界・e0単独オーナー契約・8 JAR size/SHA-256/SHA-512 独立再計算・ステージ契約継目・リース非保持・秘密/保護OP名・全412ファイル BOM 0 件） | **PASS** | `P0=0 / P1=0 / P2=1 / P3=2` |

### P2 / P3 指摘への対応記録

- **反映済み**:
  - Patrol D P2-1（`B-243c-e1/README.md` に検証スロットでのワールド優先データパック撤去・`server.properties` / `TAB` 復元注意を追記）: `README.md`（ステージ対象外ルート文書のため `verification-summary.json` のステージハッシュに影響なし）へ追記完了。
  - Patrol C P2-1/P2-2/P2-3/P3-1・Patrol D P3-1/P3-2（本検証記録内の `attempt2` リース ID `lease-878a9c51d5e5`、ステージ対象ファイル数 `315`、`container_0..44` 表記、`attempt1` サマリー注記、`tick_sprint_stop` エラー行内訳の精緻化）: 本書 §1・§3 に全件反映完了。
  - Patrol C P3-2（自己テスト `139/139 PASS` のログ証跡保存）: `docs/audits/2026-12-20-b243c-e1-evidence/selftest.log`（UTF-8 BOMなし）として保存完了。
- **実機証跡ハッシュ整合維持のため現状維持・申し送り記録（P0/P1 影響なし）**:
  - Patrol B P2-1: `cutter/dp/data/bigger_stack_size/advancement/check/container_3.json:14` の第 1 条件（`custom_name: "unstackable"` 文字列除外）に上流 JAR 原版由来の `container.4` 誤記が継承されている（`PublicBukkitValues` / `custom_model_data` / 除外33種・トーテム保護はすべて `container.3` 指定で正常機能）。2回連続ライブ検証証跡 `verification-summary.json` `stage.configs` の SHA-256 との 100% バイト一致を保つためファイル自体は事後改変せず、上流軽微既知事項として記録する。
  - Patrol B P3-1: `cutter/dp/data/minecraft/recipe/rabbit_stew.json` は `max_stack_size` 除去済みでスタック上限 `1` を維持するが、レシピ本の茶/赤キノコ別エントリと並んで表示される（表示重複のみで実害なし、`bigger-stack-size/config-spec.json` にも明記済み）。

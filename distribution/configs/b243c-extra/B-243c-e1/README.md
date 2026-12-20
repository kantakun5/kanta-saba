# B-243c-e1 設定テンプレート一式

`FarmAssistReboot-1.5.2.jar` 向け設定・Jodek `dpshim` 系の冪等 RCON 適用用 `seed.commands` / `config-spec.json`・ワールド gamerule 用 seed をまとめた Gate 0（ユーザー確定値）テンプレート集。いずれも UTF-8 BOMなし・LF 改行。

## 構成

| パス | 内容 |
|---|---|
| `FarmAssistReboot/config.yml` | FarmAssistReboot 1.5.2 の設定テンプレート（プラグインデータフォルダへ配置） |
| `sleep/seed.commands` | Sleep（v4.5.1+plugin）設定を RCON で冪等に適用する `function sleep:config/save_config {...}`（先頭 `/` なし） |
| `sleep/config-spec.json` | Sleep の設定仕様レコード（機械可読な正本） |
| `custom-breed-cooldown/seed.commands` | Custom Breed Cooldown（v2.7.2+plugin）設定を RCON で冪等に適用する `function custom_breed_cooldown:config/update_config {...}`（先頭 `/` なし） |
| `custom-breed-cooldown/config-spec.json` | Custom Breed Cooldown の設定仕様レコード（機械可読な正本） |
| `bigger-stack-size/config-spec.json` | Bigger Stack Size の仕様レコード（G0-4：許可168件・除外33件・復元36レシピ・通常ポーション16＆PDC/`custom_model_data`除外） |
| `cutter/dp/` | 優先データパック（内部名前空間 `fugu_e1`）のテンプレート格納先。`<world>/datapacks/fugu_b243c_e1_overrides` へ中身をコピーして配置する（G0-4） |
| `cutter/config-spec.json` | Universal Cutter の仕様レコード（G0-5：JAR標準446レシピ維持＋階段64種石切1→1＋ハーフ67種横2×1クラフト2→1） |
| `world-gamerules-and-tab.seed.commands` | ワールド gamerule を RCON で適用する seed（G0-6） |
| `distribution/configs/tab/config.yml`（本バッチ外パス） | TAB の `scoreboard-teams.enable-collision` を `false` へ変更（1 行のみ） |

`seed.commands` は RCON へそのまま流す冪等コマンド集であり、直接サーバーへコピーするファイルではない。コメント行（`#`）は RCON 側で無視される。

## Gate 0 確定値一覧（G0-1〜G0-6）

- **G0-1 Sleep（v4.5.1+plugin）**: 睡眠率 50%（`percentage_mode: 1` / `percentage_to_sleep: 50` / `amount_to_sleep: 1`）、Night Warp 3 秒（`time_control: 1` / `time_until_skip: 3`）、`tick_accelerate: 1`（ON）、AFK プレイヤー無視 ON（`afk_players_sleep: 1`）、次元睡眠無視 ON（`dimension_sleep: 1`）。方式は `jodek-dpshim-command-storage`。
- **G0-2 FarmAssistReboot（1.5.2）**: `use-permissions: true`、`disable-latest-version: true`、`ignore-seeds.renamed/nbt: true`、`no-seeds: false`、`no-drops: false`。有効作物は wheat（`replant-when-ripe: true` / `plant-on-till: false`）、nether_wart、cocoa、carrots、potatoes、beetroots、pitcher_plant、torch_flower（いずれも `enabled: true` / `replant-when-ripe: true`）。sugar_cane と cactus は `enabled: false`。`worlds.enable-per-world: false`（`enabled-worlds: [world]`）、`check-for-updates: false`、`language: en`、`debug: false`。
- **G0-3 Custom Breed Cooldown（v2.7.2+plugin）**: 動物 60 秒（1200 tick）、村人 300 秒（6000 tick）。方式は `jodek-dpshim-command-storage`。
- **G0-4 Bigger Stack Size**: 生活・建築・移動品168件のみ64＋バニラ通常ポーション（非PDC・非`custom_model_data`）のみ16。トーテム・本4種・シュルカー17種・スプラッシュ/残留ポーション・牛乳・ハチミツ瓶・シチュー4種・`debug_stick`・`command_block_minecart`・全カスタムPDC品（`PublicBukkitValues`）は除外（1維持、除外アイテム関連36レシピもバニラ/非64へ復元）。ワールド優先データパック `fugu_b243c_e1_overrides`（下記「配置手順」参照）。
- **G0-5 Universal Cutter**: JAR標準446レシピ全有効＋階段64種（石切台1→1）＋クラフト可能ハーフ67種（横2×1 `##` クラフト2→1、増殖防止・バニラ縦1×2模様入り非干渉・`FuguCrafting` 非干渉）の元ブロック逆変換追加。
- **G0-6 TAB押し出し＆ロケーターバー**: `distribution/configs/tab/config.yml` の `scoreboard-teams.enable-collision: false`（1行最小差分）＋ Paper 26.2 標準 `/gamerule locator_bar false`（条件付き `NoLocatorBar-v2.jar` 非投入、`world-gamerules-and-tab.seed.commands` に収録）。

## 対象 JAR（7 本）

対象は合計 7 JAR（FarmAssistReboot 1.5.2、Jodek `dpshim` 系 5 本、`lib-5555ff`）。

条件付き投入だった `NoLocatorBar-v2.jar` は、Paper 26.2 標準の `/gamerule locator_bar false`（G0-6）で充足するため**非投入**。

## ワールド優先データパック配置手順（G0-4）と前提要件

- 配置元（テンプレート格納先）: `cutter/dp/`（内部名前空間 `fugu_e1`）
- 配置先: `<world>/datapacks/fugu_b243c_e1_overrides` へ `cutter/dp/` の中身をコピーして配置する（ワールドフォルダ直下の `datapacks/` へ、プラグイン側ではなくワールド側に置くことでワールド優先として読み込ませる）
- 配置後にサーバーを再起動（またはデータパックを再読み込み）し、`/datapack list` で `fugu_b243c_e1_overrides` が enabled であることを確認する。
- 前提要件: `server.properties` の `function-permission-level=3`。Sleep の `tick_accelerate` が `/tick sprint` 系の関数実行を必要とするため、レベル 3 未満では G0-1 の時間加速が効かない。変更時はサーバー再起動が必要。
- 検証スロットでの撤去・復元注意: `b243c-extra-stage.ps1` の自動バックアップ／復元対象は `plugins/`（および外部 claim-proof 台帳）のみのため、検証スロットへ `<world>/datapacks/fugu_b243c_e1_overrides`・`server.properties`（`function-permission-level=3`）・`plugins/TAB/config.yml` を一時適用した場合は、検証終了時に `fugu_b243c_e1_overrides` の削除および事前退避ファイルからの SHA-256 一致復元を必ず実施すること。

## LuckPerms `default` 一般権限監査結果

追加 LuckPerms ノードの投入は不要。

- **FarmAssistReboot**: `plugin.yml` の既定で `farmassist.crops: true` / `farmassist.toggle: true` が一般開放済み（一般プレイヤーが作物自動植え・切替を利用可能）。管理サブコマンド `reload` / `toggle.global` / `lang` / `info` / `update` は `op` 限定であり、一般へ開放しない。
- **Jodek `dpshim` 系 5 本＋`lib-5555ff`**: 追加 LP ノード不要。設定用 `/trigger *.config` は引き続き非公開（未登録プレイヤーから設定変更ができない状態）を維持する。

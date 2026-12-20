# B-243c-e3 省エネ＆最適化設定シード

## 対象プラグイン（8本＋runtimeSupport 1本）

- ステージ対象7本: `SCore`、`MyFurniture`、`BetterStructures`、`StackMob`、`ClearLaggEnhanced`、`AntiRedstoneClock-Remastered`、`UltraChunkCollector`
- `Slumber`: マニフェストで `stageDisabled: true` のため配置されません。無人休止は Paper 標準設定で代替します（G0-3）。
- runtimeSupport 1本: `ExecutableItems`（`MyFurniture` の依存として `runtimeSupport` JAR で配置され、設定も `plugins/ExecutableItems/` へ入ります）

## Gate 0 確定値（G0-1〜G0-6）

- **G0-1（テクスチャパック配布OFF）**: `SCore` は `locale: EN` / `screens.enabled: false` / `remote-catalog: false`。`MyFurniture` と `ExecutableItems` は `config_12_04_2024: true`、`selfHostPack: false`、`texturesPackRequired: false`、`whitelistedWorlds` は通常3ワールド（`world` / `world_nether` / `world_the_end`）のみ。`MyFurniture` は `texturesPackUrl: ""`、`ExecutableItems` は `enableTexturesPack: false` / `disableTestItems: true`。
- **G0-2（建築物スポーン範囲）**: `BetterStructures/ValidWorlds.yml` は `New worlds spawn structures: false`、通常3ワールドのみ `true`、`fugu_raid` / `fugu_hunt_arena` / `fugu_lounge` / `fugu_hub` は `false`。`config.yml` は `setupDone: true` / `warnAdminsAboutNewBuildings: false` / `spawnProtectionRadius: 128`。宝箱（`treasures/*.yml` 5ファイル）にはレア装備系トークン（`NETHERITE_`、`ANCIENT_DEBRIS`、ダイヤ装備一式、`DIAMOND_BLOCK`、`EMERALD_BLOCK`、`ELYTRA`、`TOTEM_OF_UNDYING`、`ENCHANTED_GOLDEN_APPLE` 等）を入れません。
- **G0-3（無人休止）**: `server.properties.pause-when-empty.seed` の `pause-when-empty-seconds=60`（0人で60秒後にティック停止、参加で即再開）。`Slumber` の代替で、本番・検証スロットの `server.properties` への反映は手動差分のみです。
- **G0-4（モブ合体）**: `StackMob` は一般モブのみ最大16体（`max-size: 16`）、`SINGLE`（1体ずつ撃破）を最優先（`priority: 1`）、ドロップ/XP倍増はOFF。通常3ワールドのみ合体許可（`worlds-blacklist-invert: true`）、自然湧き/スポナー/繁殖のみ許可（`reason-blacklist-invert: true`）。村民・行商人・ゴーレム系・ペット・馬系・ボス・水中生物・装甲スタンド等は合体対象外です。
- **G0-5（掃除役）**: `ClearLaggEnhanced` は地上アイテム掃除（`entity-clearing: false`）とスポナー制限（`spawner-limiter: false`）をOFF。非破壊の診断モジュールと上限補助（`mob-limiter: true`、`misc-entity-limiter: true`、`chunk-finder: true`、`performance: true`）のみ有効化し、表示エンティティ等は無制限に保護します。
- **G0-6（省エネ）**: `AntiRedstoneClock-Remastered` は回路を破壊せず停止のみ（`autoBreak: false` / `drop: false`）、全ワールド監視（`ignoredWorlds: []`）、通知はコンソールと管理者のみ（看板・ダミーDiscordは無効）。`UltraChunkCollector` は1チャンク1基・1人上限2基・下に `DIAMOND_BLOCK` 必須、通常3ワールドのみです。

## 配置規約

- 配置は `distribution/scripts/b243c-extra-stage.ps1 -Mode stage -Split B-243c-e3`（続けて `-Mode verify` / `-Mode restore`）で行います。
- テンプレートは `<Split>/<PluginName>/` ディレクトリ配下だけが `plugins/<PluginName>/` へコピーされます。分割直下のファイル（この `README.md` や `*.seed`）はステージ対象外で無視されます（設定フォルダ直下ファイルは配置されません）。
- ステージ時に既存ファイルがある場合は上書きしません。復元はバックアップ台帳でバイト単位に巻き戻ります。

## 二重保護の分担

- 設定シード側: 上記 Gate 0 の確定値で通常時の挙動を制御します（合体上限・掃除OFF・通知先・スポーン範囲など）。
- `fugu-mob-bridge` 側: `B243ce3ExternalPluginGuards` が外部プラグインへ反射で触れる際の保護ガードとして働き、設定がずれた場合でも Fugu のカスタムモブや表示エンティティを壊しません。
- 分担としては「設定 = 主な制御」「ブリッジの反射保護ガード = 最終防衛線」です。どちらか片方だけでは不完全なため、本分割では両方を維持します。

## 自己テスト

- `distribution/scripts/test-b243c-e3-configs.ps1` が Gate 0 の検査と、一時模擬スロットでの stage/verify/restore の往復（SHA-256一致）を確認します。

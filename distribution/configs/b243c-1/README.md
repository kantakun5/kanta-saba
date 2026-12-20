# B-243c-1 外部プラグイン実運用設定（8本）

対象は `distribution/manifests/b243c-external-plugins.json` の `split = B-243c-1` の8本です。設定シードは `distribution/configs/b243c/<PluginName>/` に置き、`stage-beta-26.2.ps1` が各設定を `plugins/<PluginName>/` へ配布します。計画書は `docs/batches/B-243C-1-EXTERNAL-INFRA-PLUGINS.md` です。

## 実運用設定値一覧

| プラグイン | 主な設定値 |
|---|---|
| CoreProtect 25.0 | DuckDB固定：`database-type: duckdb`、`duckdb-memory-limit: 256MB`、`duckdb-threads: 2`、`duckdb-max-temp-directory-size: 10GB`、`auto-purge: 60d`、`default-radius: 10`、`max-radius: 100`、`api-enabled: true`。OFF：`pistons`、`leaf-decay`、`mushroom-growth`、`vine-growth`、`sculk-spread`、`item-drops`、`item-pickups`、`hopper-transactions`（いずれも `false`）、既定維持の `fire-extinguish: false`。高負荷イベント以外は既定ON維持：`block-place/break`、`natural-break`、`block-movement`、`dispensers`、`block-burn/ignite`、`explosions`、`entity-change/kills/spawns`、`sign-text`、`buckets`、`tree-growth`、`portals`、`water-flow`、`lava-flow`、`liquid-tracking`、`item-transactions`、`player-interactions/messages/commands/sessions`、`username-changes`、`worldedit: true`。 |
| Chunky 1.5.120 | `version: 2`、`language: ja`、`continue-on-restart: false`、`force-load-existing-chunks: false`、`silent: false`、`update-interval: 5`。事前生成はOPの手動実行のみ。 |
| ChunkyBorder 1.2.87 | `message: "&cこれ以上先（ワールド境界）へは進めません。"`、`use-action-bar: false`、`prevent-mob-spawns: true`、`prevent-enderpearl: true`、`prevent-chorus-fruit: true`、`prevent-end-gateway: false`、`visualizer-enabled: false`。シードに `borders.json` は置かず境界未定義（本番設定手順は後述）。 |
| AxInventoryRestore 3.19.0 | `database.type: "h2"`、`cleanup-after-days: 14`、`compact-database: true`、`version: 9`。`automatic-backup: {enabled: true, seconds: 300}`。`enabled-backups` は `ender-chest/death/join/quit/world-change/gamemode-change: true`、`container-close: false`。`save-limits` は `ender-chest: 20`、`death: 50`、`join: 20`、`quit: 20`、`world-change: 20`、`gamemode-change: 10`、`container-close: 0`、`manual: 30`、`automatic: 30`、`total: 200`。`update-notifier: {enabled: true, on-join: false}`。 |
| WorldEdit 7.4.6 | `limits.max-blocks-changed: {default: 100000, maximum: 500000}`、`limits.max-radius: 100`、`limits.max-brush-radius: 6`、`logging.log-commands: true`。`no-op-permissions: false`、`command-block-support: false` は既定維持。 |
| WorldGuard 7.0.19 | `op-permissions: true`、`build-permission-nodes: {enable: false, deny-message: '&eSorry, but you are not permitted to do that here.'}`、`regions: {enable: true, high-frequency-flags: false, protect-against-liquid-flow: false, disable-bypass-by-default: false, announce-bypass-status: false, use-paper-entity-origin: false}`、`gameplay: {block-potions: [], block-potions-overly-reliably: false}`、`mobs: {block-creeper-explosions: false, block-creeper-block-damage: false, disable-enderman-griefing: false}`、`security: {deop-everyone-on-join: false, block-in-game-op-command: false}`。`chest-protection` キーは書かない（無効が既定）。 |
| ViewDistanceTweaks 2.19.1-RELEASE | `enabled: true`、`update-notify: false`、`ticks-per-check: 200`（10秒）、`reactive-mode-settings: {increase-mspt-threshold: 38.0, decrease-mspt-threshold: 45.0, prioritize-simulation-distance: true}`。ワールド別：`world` は sim 6〜8 / view 8〜12、`chunk-weight: 1.0`、`priority-world: true`。`world_nether` は sim 4〜8 / view 6〜12、`chunk-weight: 0.8`。`world_the_end` は sim 4〜8 / view 6〜12、`chunk-weight: 0.5`。専用ワールド `fugu_raid` / `fugu_hunt_arena` / `fugu_lounge` / `fugu_hub` は sim・view とも `exclude: true`、`chunk-weight: 0.0`。 |
| FreedomChat 1.7.9 | `rewrite-chat: true`、`claim-secure-chat-enforced: false`、`send-prevents-chat-reports-to-client: true`、`rewrite-bedrock-only: false`。 |

## OP vs 一般プレイヤー（友達）の権限

すべての管理・調査・編集コマンドはOP限定です。一般プレイヤーへはこれらの設定から権限を付与しません（通常の建築・探索・チャット等のプレイはそのまま可能です）。

| 対象 | OP | 一般プレイヤー（友達） |
|---|---|---|
| CoreProtect の調査・ロールバック（`/co i`・`/co l` 等）、`fugu-qol` の `/qol inspectstick`（`fugu.qol.inspectstick`） | 使用可。`/qol inspectstick` も `default: op` とし、補完候補にも一般には表示しない | 使用不可（補完候補にも表示しない） |
| Chunky の事前生成・進捗操作、ChunkyBorder の境界設定 | 使用可 | 使用不可。境界そのものは全プレイヤーに適用される |
| AxInventoryRestore の閲覧・復元・検索 | 使用可 | 使用不可（死亡・入退出等のバックアップ保存自体は全プレイヤーが対象） |
| WorldEdit の編集コマンド、WorldGuard のリージョン定義・管理 | 使用可 | 使用不可 |
| ViewDistanceTweaks、FreedomChat | 設定はサーバー全体に適用（管理はOP） | 個別権限なし。距離調整とチャット変換が自動で適用される |

## Fugu 保護との優先順

- **専用ワールド `fugu_raid` / `fugu_hunt_arena` / `fugu_lounge` / `fugu_hub`**：`WorldGuard/worlds/fugu_raid/config.yml` と `WorldGuard/worlds/fugu_hunt_arena/config.yml` の `regions.enable: false`、ViewDistanceTweaks の `exclude: true`（`chunk-weight: 0.0`、`fugu_raid` / `fugu_hunt_arena` / `fugu_lounge` / `fugu_hub` 共通）、ChunkyBorder の対象外により、WorldGuard・距離調整・境界で邪魔せず、`FuguRaid` / `FuguRpg` の保護とアリーナ演出を100%優先します（ViewDistanceTweaks の除外対象は専用ワールド4種、`world` は sim 6〜8 / view 8〜12）。
- **看板店（`FuguSignShop`）**：通常ワールドの `__global__` は未制限とし、WorldGuard の `chest-protection` は設定しない（無効が既定）ため、看板チェスト保護と出店は `FuguSignShop` が正本で、WorldGuard と競合しません。
- **Q-12 爆破修復（`FuguQoL`）**：`mobs.block-creeper-explosions: false` と `mobs.block-creeper-block-damage: false` により、クリーパー爆破後の時間差修復を維持します。
- **薬・通常建築**：`gameplay.block-potions: []` で `FuguPotions` を阻害せず、拠点・共有施設のみ個別リージョンで保護する前提です。
- **QoL SPI・反射連携ガード**：`FuguQoL`（`CoreSpiBridge`）と `FuguEnchantBridge`（`EnchantActionGuardHelper`）の反射連携では、WorldGuard がロード・有効かつ API が健全に到達できる場合のみ統合済みとして扱い、それ以外は `UNKNOWN`（Fail-Closed）を維持します。WorldEdit はロード・有効時に非領域編集ツールとして扱い、`useRegions == false` のワールドは `UNOWNED`、保護領域に該当する場合のみ `OWNED`（WorldGuard）とします。
- **チャット**：FreedomChat の Netty S2C 変換は `FuguDiscordHub` の絵文字・Discord双方向連携や `FuguCompanion` と非競合です。

## Chunky / ChunkyBorder の本番境界・事前生成手順

1. シードには `borders.json` を置かず、境界未定義の状態で配布します。誤って境界を作ったまま本番へ出さないでください。
2. 本番で既存建築の最遠座標（各ワールドの建築範囲）を確認してから、ゲーム内でOPが `/chunky watch` → `/chunky world <world>` → `/chunky center 0 0` → `/chunky radius <r>` → `/chunkyborder wrap none`（押し戻し・ワープなし固定）→ `/chunkyborder add` で境界を設定します（`borders.json` 内の `wrap` が `"none"` であることを `/chunkyborder list` で確認）。
3. `fugu_raid` と `fugu_hunt_arena` は境界対象から完全に除外します。
4. 事前生成はOPの手動実行のみです。有人稼働時は `/chunky limit 60`（60 chunks/sec）、無人メンテナンス時は `/chunky limit 150`（150 chunks/sec）を上限にしてください。`continue-on-restart: false` のため、再起動後に意図せず再開することはありません（再開時はOPが改めて開始します）。
5. 境界を広げる場合は、最遠座標を再確認してから設定し直し、生成範囲と境界の整合を確認します。

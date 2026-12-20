# Batch B-243c-1: 外部 Paper 26.2 プラグイン — 運用・保護の新規8本（実運用設定確定・Fugu連携・検証）

- **状態**: `CLOSED PASS`（2026-12-20 実運用設定確定・Fugu連携実装・単体テスト・`slot-2` ライブ2連続PASS・独立パトロール4体 P0=0/P1=0 完了、監査記録: [2026-12-20-B-243c-1-verification](../audits/2026-12-20-B-243c-1-verification.md)）
- **作成日**: 2026-12-20
- **親計画 / 共通基盤**: [B-243C-EXTERNAL-PAPER-PLUGINS](./B-243C-EXTERNAL-PAPER-PLUGINS.md)（マニフェスト・ピン・静的検証・ステージ復元・ライブ検証ラッパー）
- **スコープ正本**: [2026-12-13-B-243-selected-scope-and-links.md](../audits/2026-12-13-B-243-selected-scope-and-links.md)
- **対象 split ID**: **`B-243c-1`**（マニフェスト `distribution/manifests/b243c-external-plugins.json` の `split` が `B-243c-1` の8件）
- **作業ブランチ / worktree**: `feat/b243c-1-infra` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243c-1-infra`
- **担当モジュール**: `distribution`（実運用設定テンプレート8本・運用手順書・`stage-beta-26.2.ps1` 連携）／`fugu-qol`（Q-23 OP限定化＋CoreProtect 25.0 API適合＋WorldGuard/WorldEdit 反射連携ガード）／`fugu-enchant-bridge`（WorldGuard/WorldEdit 反射連携ガード）／`docs`（計画更新・監査記録）
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、本番 Gateway/playit、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` の値は未接触・非出力。`Desktop\26.2 beta` 実フォルダへの上書き再ステージは実行しない。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。ボットは `fugubot1`〜`fugubot3` のみ。

---

## 1. 対象8本（すべて新規・`group=infra`）

| # | pluginName | バージョン | ファイル | 主用途 |
|---:|---|---|---|---|
| 1 | CoreProtect | 25.0 | `CoreProtect-CE-25.0.jar` | ブロック/コンテナ操作監査・ロールバック（DuckDB） |
| 2 | Chunky | 1.5.120 | `Chunky-Paper-1.5.120.jar` | チャンク事前生成（OP限定・手動実行） |
| 3 | ChunkyBorder | 1.2.87 | `ChunkyBorder-Paper-1.2.87.jar`（Chunky 必須） | ワールド境界制御・境界抜け防止 |
| 4 | AxInventoryRestore | 3.19.0 | `AxInventoryRestore-3.19.0.jar` | 死亡/入退出/定期インベントリ履歴保存・OP復元（H2） |
| 5 | WorldEdit | 7.4.6 | `worldedit-bukkit-7.4.6.jar` | 運営建築編集（OP限定・上限ガード付き） |
| 6 | WorldGuard | 7.0.19 | `worldguard-bukkit-7.0.19.jar`（WorldEdit 必須） | 共有施設リージョン保護（OP限定・専用ボスワールド除外） |
| 7 | ViewDistanceTweaks | 2.19.1-RELEASE | `view-distance-tweaks-2.19.1-RELEASE.jar` | MSPT連動の動的視界・シミュレーション距離調整 |
| 8 | FreedomChat | 1.7.9 | `FreedomChat-Paper-1.7.9.jar` | S2Cシステムチャット変換によるチャット通報防止 |

---

## 2. ユーザー合意済みの実運用仕様（全13項目・2026-12-20 確定）

### 2.1 CoreProtect（`25.0`）
- **DB・保持・自動パージ（Q1-1 = 案A）**:
  - `database-type: duckdb`、`duckdb-memory-limit: 256MB`、`duckdb-threads: 2`、`duckdb-max-temp-directory-size: 10GB`
  - `auto-purge: 60d`（60日超の古いログを起動時自動パージ）、`default-radius: 10`、`max-radius: 100`、`api-enabled: true`
- **高負荷イベント記録（Q1-2 = 案A）**:
  - **OFF（9項目）**: `leaf-decay: false`、`hopper-transactions: false`、`pistons: false`、`mushroom-growth: false`、`vine-growth: false`、`sculk-spread: false`、`item-drops: false`、`item-pickups: false`（および既定 `fire-extinguish: false`）
  - **ON維持**: `block-place/break: true`、`natural-break: true`、`block-movement: true`、`dispensers: true`、`block-burn: true`、`block-ignite: true`、`explosions: true`、`entity-change: true`、`entity-kills: true`、`entity-spawns: true`、`sign-text: true`、`buckets: true`、`tree-growth: true`、`portals: true`、`water-flow: true`、`lava-flow: true`、`liquid-tracking: true`、`item-transactions: true`、`player-interactions: true`、`player-messages/commands/sessions: true`、`username-changes: true`、`worldedit: true`
- **権限＆`fugu-qol` Q-23 連携（Q1-3 = 案C）**:
  - CoreProtect 本体の `/co i`・`/co l` 等も `fugu-qol` Q-23 `/qol inspectstick`（`fugu.qol.inspectstick`）も**両方 `default: op`（OP限定）**とする（一般プレイヤーの Tab 補完候補からも `inspectstick` を非表示化）。
  - `InspectStickBridgeFeature` を CoreProtect 25.0 実 API に適合させる（`void testAPI()` ではなく `boolean isEnabled()` を優先プローブし、`blockLookup(Block, int)` オーバーロードを明示優先して全履歴照会を有効化）。

### 2.2 Chunky（`1.5.120`）/ ChunkyBorder（`1.2.87`）
- **境界シード（Q2-1 = 案D）**:
  - シードでは `borders.json` を配置しない（境界未定義）。本番の既存建築最遠座標を確認後にゲーム内 `/chunkyborder add` で設定する運用とし、ハント `fugu_hunt_arena`・レイド `fugu_raid` は境界対象から完全除外する。
- **境界到達挙動・文言（Q2-2 = 案B）**:
  - 押し戻し（`wrap: none`）、`message: "&cこれ以上先（ワールド境界）へは進めません。"`、**`use-action-bar: false`**（チャット欄通知とし B-272 `ActionBarOutbox` と非干渉）、`prevent-mob-spawns: true`、`prevent-enderpearl: true`、`prevent-chorus-fruit: true`、`prevent-end-gateway: false`（エンド外縁遷移保護）、`visualizer-enabled: false`。
- **Chunky 本体＆事前生成レート上限（Q2-3 = 案A）**:
  - `language: ja`、`continue-on-restart: false`（再起動直後の意図しない高負荷再開を防止）、`force-load-existing-chunks: false`、`silent: false`、`update-interval: 5`、OP限定維持。
  - 事前生成時の標準 CPU レート上限は **有人稼働時 `60 chunks/sec`（`/chunky limit 60`）／無人メンテ時 `150 chunks/sec`（`/chunky limit 150`）** を運用手順書に固定。

### 2.3 AxInventoryRestore（`3.19.0`）
- **保存・上限・権限（Q3-1 = 案A）**:
  - `database.type: "h2"`、`compact-database: true`、`automatic-backup: { enabled: true, seconds: 300 }`（5分周期）
  - `enabled-backups`: `death: true`、`join: true`、`quit: true`、`world-change: true`、`ender-chest: true`、`gamemode-change: true`、**`container-close: false`**（`/menu` 等 Fugu GUI 開閉ごとの DB 書込負荷を回避）
  - `cleanup-after-days: 14`、`save-limits`: `death: 50`、`automatic: 30`、`join: 20`、`quit: 20`、`world-change: 20`、`ender-chest: 20`、`gamemode-change: 10`、`manual: 30`、`container-close: 0`、**`total: 200`**
  - `update-notifier.on-join: false`、閲覧・復元権限とも完全 OP 限定維持。

### 2.4 WorldEdit（`7.4.6`）/ WorldGuard（`7.0.19`）＋ Fugu 保護・QoL 競合ガード
- **WorldEdit 上限・権限（Q4-1 = 案A）**:
  - 一般プレイヤー権限なし（OP限定）、`limits.max-blocks-changed: { default: 100000, maximum: 500000 }`（通常10万／最大50万）、`max-radius: 100`、`max-brush-radius: 6`、`logging.log-commands: true`、`command-block-support: false`。
- **WorldGuard 権限・優先順（Q4-2 = 案A）**:
  - 一般プレイヤー権限なし（OP限定、`op-permissions: true`、`build-permission-nodes.enable: false`）。
  - `WorldGuard/worlds/fugu_raid/config.yml` と `WorldGuard/worlds/fugu_hunt_arena/config.yml` で **`regions.enable: false`** を設定し、レイド・ハント専用ワールドは Fugu 側保護・ボス演出を 100% 優先。
  - 通常ワールドは `__global__` 未制限（自由建築・看板店出店・PvE パススルー、拠点・共有施設のみ個別 `/rg define` 保護）、`gameplay.block-potions: []`（`FuguPotions` 非阻害）、`mobs.block-creeper-block-damage: false`（`FuguQoL` Q-12 時間差修復を維持）、看板チェスト保護無効（`FuguSignShop` 非競合）。
- **FuguQoL・FuguEnchantBridge 反射連携ガード（Q4-3 = 案A）**:
  - 他レーン（`b302`/`b304`）と共有の `fugu-core-api` は無編集とし、`fugu-qol`（`CoreSpiBridge`）と `fugu-enchant-bridge`（`EnchantActionGuardHelper`）に WorldGuard 7 / WorldEdit 反射連携を実装する。
  - `WorldEdit` はロード＆有効時に非領域編集ツールとして Layer 6 未統合ブロック対象から除外（ディスク配備のみ未ロード時は `UNKNOWN` Fail-Closed 維持）。
  - `WorldGuard` はロード＆有効かつ `WorldGuard.getInstance().getPlatform()`（`GlobalStateManager` / `RegionContainer`）が健全に到達可能な場合のみ統合済みとして扱い、対象セルを反射照会する：`useRegions == false` のワールドは `UNOWNED`、`__global__` が建築拒否または保護リージョン（非 `__global__` で `PASSTHROUGH=ALLOW` かつ建築非拒否でない領域）に該当する場合は `OWNED`（`WorldGuard`）、それ以外の自由領域は `UNOWNED`、未ロード・無効・API未初期化・例外時は `UNKNOWN`（Fail-Closed）を維持する。

### 2.5 ViewDistanceTweaks（`2.19.1-RELEASE`）
- **実運用設定（Q5-1 = 案B：有効ON・遠景重視）**:
  - `enabled: true`、`update-notify: false`、`auto-update.enabled: false`、`adjustment-mode: mixed`、`ticks-per-check: 200`（10秒）
  - `reactive-mode-settings`: **`increase-mspt-threshold: 38.0`**、**`decrease-mspt-threshold: 45.0`**、**`prioritize-simulation-distance: true`**
  - `world-settings`:
    - `world`: `view-distance: 8〜16`、`simulation-distance: 6〜10`、`chunk-weight: 1.0`、`priority-world: true`
    - `world_nether`: `view-distance: 6〜12`、`simulation-distance: 4〜8`、`chunk-weight: 0.8`
    - `world_the_end`: `view-distance: 6〜12`、`simulation-distance: 4〜8`、`chunk-weight: 0.5`
    - `fugu_raid` / `fugu_hunt_arena`: `simulation-distance.exclude: true`、`view-distance.exclude: true`、`chunk-weight: 0.0`（専用ボスワールドを動的縮小から完全除外）

### 2.6 FreedomChat（`1.7.9`）
- **実運用設定（Q6-1 = 案A）**:
  - `rewrite-chat: true`、`claim-secure-chat-enforced: false`、`send-prevents-chat-reports-to-client: true`、`rewrite-bedrock-only: false`（Netty S2C 変換のため `FuguDiscordHub` 絵文字・Discord双方向連携・`FuguCompanion` と非競合）。

### 2.7 配備範囲（Q7-1 = 案C）
- `distribution/configs/b243c/<PluginName>/` 配下の B-243c-1 対象8フォルダ（`CoreProtect`, `Chunky`, `ChunkyBorder`, `AxInventoryRestore`, `WorldEdit`, `WorldGuard`, `ViewDistanceTweaks`, `FreedomChat`）に実運用設定テンプレート一式を配置し、実運用設定そのままで `slot-2` ライブ検証 2 回連続 PASS を実証する（他 Split 競合防止のため共通検証スクリプト・マニフェスト・共有 `distribution/configs/b243c/README.md` は非編集とし、B-243c-1 専用手順書を `distribution/configs/b243c-1/README.md` に作成）。
- `distribution/scripts/stage-beta-26.2.ps1` に `b243c-external-plugins.json`（`split == "B-243c-1"` の8 JAR、size/SHA-256/SHA-512 検証付き）と上記8プラグインの設定シード自動コピーを組み込む（※一時空フォルダでのステージ検証のみ行い、`Desktop\26.2 beta` 実フォルダへの上書きや本番系ファイル接触は行わない）。

---

## 3. 実行手順

1. 専用 worktree／ブランチ `feat/b243c-1-infra` 隔離、`fugu-coord.ps1 lane-register -Modules distribution,docs,fugu-qol,fugu-enchant-bridge -Batch B-243c-1`、本計画書 `IN PROGRESS` 更新。
2. `opencode-go/muse-ember-1.1#max` 並列サブエージェント（ファイル非重複）へ実装委譲：
   - レーン1（`distribution`）: 8プラグイン実運用設定シード、`distribution/configs/b243c-1/README.md`、`distribution/scripts/stage-beta-26.2.ps1` への B-243c-1 8 JAR＆設定シード組込。
   - レーン2（`fugu-qol` / `fugu-enchant-bridge`）: Q-23 OP限定化＋CoreProtect 25.0 実 API 適合修正、`CoreSpiBridge` / `EnchantActionGuardHelper` の WorldGuard/WorldEdit 反射連携ガード＋単体テスト追加。
3. 検証実行：
   - `:fugu-qol:test`・`:fugu-enchant-bridge:test` 単体テスト全実行 PASS。
   - `pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-1`（8/8 PASS）＆ `verify-b243c-external-plugins-static.ps1 -Split B-243c-1` PASS ＆ `test-b243c-external-plugins.ps1` PASS ＆ `stage-beta-26.2.ps1 -SkipBuild` 一時空フォルダ検証 PASS。
   - `slot-2` 予約キュー経由で `verify-b243c-external-plugins.ps1 -Slot slot-2 -Split B-243c-1 -EvidenceDir "docs\audits\2026-12-20-b243c-1-evidence"` → ライブ 2 回連続 PASS・Fugu/Via エラー0・SHA-256 完全復元・リース解放。
4. 独立パトロール 4 体（Read-Only：`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）で P0=0 / P1=0 合格。
5. 監査記録 `docs/audits/2026-12-20-B-243c-1-verification.md` 作成、本計画書を `CLOSED PASS` 化 → コミット → `merge` リース取得＆`check-main-clean` → `main` 統合 → リース解放・`lane-done`・worktree 片付け。

---

## 4. 完了条件

- [x] 実運用設定テンプレート8本（計10ファイル）＋`distribution/configs/b243c-1/README.md`＋`stage-beta-26.2.ps1` B-243c-1 連携完了（一時空フォルダステージ検証 126 files PASS）
- [x] `fugu-qol` / `fugu-enchant-bridge` の Q-23 OP限定・CoreProtect 25.0 適合・WorldGuard/WorldEdit 反射連携実装＆両モジュール単体テスト全実行 PASS
- [x] `-Split B-243c-1` ピン8/8・静的検証 PASS（依存不足0・衝突0・自己テスト 68/68 PASS）
- [x] 実運用設定適用状態で `slot-2` ライブ検証 2 回連続 PASS（8プラグイン＋Fugu 回帰 9/9 steps、Fugu/Via エラー0、`lease-17da1ce09517`）
- [x] スロット SHA-256 完全復元（419/419・外部台帳復元）・リース解放
- [x] 独立パトロール4体（Ember×3＋SubQ Savant×1）P0=0 / P1=0
- [x] 監査記録 `docs/audits/2026-12-20-B-243c-1-verification.md`・計画 CLOSED PASS・`main` 統合・片付け
- **未検証明記**: 実クライアント（FuguCompanion 導入 GUI）での各プラグイン網羅的操作・見た目最終目視確認（ユーザー担当）、`ChunkyBorder` の本番座標確定後の `/chunkyborder add` 実設定、本番配備（B-092 ゲート）

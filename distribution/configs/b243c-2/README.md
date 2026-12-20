# B-243c-2 外部プラグイン実運用設定（建築・見た目・採掘6本）

対象は `distribution/manifests/b243c-external-plugins.json` の `split = B-243c-2` の6本です。設定シードは `distribution/configs/b243c/<PluginName>/` に配置し（`TreeRecovery` は設定ファイルなし）、競合ガードおよび天然木伐採3秒後の苗木自動植え直しは `fugu-enchant-bridge`（`ExternalMiningVisualCompatListener`）で実装しています。計画書は `docs/batches/B-243C-2-EXTERNAL-VISUAL-MINING-PLUGINS.md` です。

## 実運用設定値一覧（ユーザー合意19項目）

| プラグイン | 配置ファイル | 主な確定設定値 |
|---|---|---|
| ImageFrame 2026.1.6 | `ImageFrame/config.yml`<br>`ImageFrame/luckperms-default-permissions.txt` | `Settings.RequireEmptyMaps: false`（白紙地図消費なし）、`Settings.MaxSize: 64`、`Settings.MapMarkerLimit: 20`、`Settings.RestrictImageUrl.Enabled: true`（`Whitelist` は JAR 既定 HTTPS 5ドメイン `https://i.imgur.com`, `https://storage.googleapis.com`, `https://cdn.discordapp.com`, `https://media.discordapp.net`, `https://textures.minecraft.net` のみ、`http://` 全面除外）、`Settings.MaxImageFileSize: 15728640`（15MB）、`Settings.MaxProcessingTime: 30`、`PlayerCreationLimit: { default: 30, vip: 50, moderator: 100 }`、`Settings.MapPacketSendingRateLimit: 30`、`Settings.CacheControlMode: "DYNAMIC"`、`HandleAnimatedMapsOnMainThread: false`、`SendAnimatedMapsOnMainThread: false`、`UploadService.Enabled: false`、`UploadService.WebServer.Host: "127.0.0.1"`（`Port: 8517`）、`InvisibleFrame.MaxConversionsPerSplash: 0`（透明額縁は `FuguQoL` に一本化）。 |
| InteractionVisualizer 2026.1.5 | `InteractionVisualizer/config.yml` | Fugu 競合10項目を `Enabled: false`（`Blocks.Anvil`, `Blocks.Barrel`, `Blocks.Campfire`, `Blocks.Chest`, `Blocks.DoubleChest`, `Blocks.Hopper`, `Blocks.JukeBox`, `Blocks.SoulCampfire`, `Entities.Item`, `Entities.Villager`）。残り24種のバニラ作業ブロック `Blocks.*` は `Enabled: true` 維持。全 `CheckingPeriod: 20` 統一（`BlastFurnace` / `Smoker` も `10 -> 20`）、`TileEntityUpdate.CheckingRange: 1`、`GarbageCollector.Period: 600`、`Settings.DefaultDisableAll: false`、`Settings.HideIfViewObstructed: false`。 |
| Veinminer 2.14.1 | `Veinminer/settings.json`<br>`Veinminer/groups.json`<br>`Veinminer/blocks.json` | `minEnchantLevel: 1`（専用エンチャント `veinminer_enchantment:veinminer` 必須）、`mustSneak: "ON"`、`permissionRestricted: false`、`client.allowClientGroups: false`、`maxChain: 100`、`cooldown: 20`、`delay: 0`、`mergeItemDrops: true`、`needCorrectTool: true`、`searchRadius: 1`、`decreaseDurability: true`、`hungerPerBlock: 0.005`、`autoUpdate: false`。グループは `Ores`（`#c:ores` × `#minecraft:pickaxes`）と `Logs`（`#minecraft:logs` × `#minecraft:axes`）の2系統、`blocks.json` は `[]`。 |
| Veinminer_Enchantment 2.14.1 | `Veinminer/enchantmentSettings.json` | `supportedItems: "#minecraft:enchantable/mining"`（ツルハシ・斧を含む採掘道具全般）、`maxLevel: 1`、`weight: 1`、`minCost: { base: 15, extraPerLevel: 0 }`、`maxCost: { base: 65, extraPerLevel: 0 }`、`anvilCost: 7`、エンチャント台・村人交易・戦利品チェスト・金床すべて入手有効。 |
| TreeRecovery 3.3 | 設定ファイルなし（`fugu-enchant-bridge` で制御） | `STRIPPED_*` 原木への斧右クリック樹皮復元を `fugu-enchant-bridge` で保護ラッパー制御（`RaidBuildGuardListener` 等の `HIGHEST` 保護拒否や `BlockPlaceEvent` 拒否を尊重し、2048LV 拡張耐久斧の誤消滅バグを回避）。加えて天然木伐採3秒（60 tick）後に有効土壌上へ同樹種の苗木/マングローブのむかご/キノコを自動植え直し。 |
| magnetic 3.17.0-26.1+paper | `magnetic/magnetic.json` | Konfig `version: 6` ラッパー。`conditionStatement: "ENCHANTMENT"`（専用エンチャント `magnetic:magnetic` 装着時のみ発動）、`itemsAllowed: true`、`expAllowed: true`、`buckets.enabled: true`（`abilityTimeout: 30000`）、`leafDecay.enabled: false`、`animation: { enabled: true, blocksPerSecond: 16.0, canOtherPlayersPickup: false }`、`ignoredEntitiesRangeMin: 50.0`、`ignoreEntities: ["minecraft:ender_dragon", "minecraft:wither", "minecraft:warden", "minecraft:elder_guardian"]`、`fullInventoryAlert`（sound 5秒 / text 60秒 / title無効）。 |

## OP vs 一般プレイヤー（友達）の権限

| 対象 | OP | 一般プレイヤー（友達） |
|---|---|---|
| ImageFrame | 全管理コマンド使用可（`admin*`, `purge*`, `giveinvisibleframe`, `reload`, `*.others`, `marker.unlimited`, `createlimit.unlimited`） | `ImageFrame/luckperms-default-permissions.txt` の15権限（`create`, `create.animated`, `select`, `overlay`, `clone`, `playback`, `marker`, `refresh`, `rename`, `delete`, `get`, `setaccess`, `info`, `list`, `preference`）により自分の静止画・GIF作成／編集／公開設定が可能（上限30枚・最大8×8=64枚サイズ・15MB・HTTPS 5ドメイン限定） |
| InteractionVisualizer | 全コマンド・`reload` 使用可 | `/iv toggle` による個人別表示ON/OFF切替が既定で利用可 |
| Veinminer / Veinminer_Enchantment | 管理コマンド（`/veinminer` 設定変更等）使用可 | 専用エンチャント付与ツルハシ／斧＋スニークで鉱石・原木の一括採掘（最大100個・ドロップ合体）が可能 |
| TreeRecovery + 3秒苗木自動植え直し | 利用可 | 保護領域外で樹皮復元＆天然木伐採後の苗木自動植え直しが自動適用 |
| magnetic | 管理コマンド使用可 | 専用エンチャント付与ツール／防具で採掘ドロップ・モブ討伐ドロップ・経験値の自動吸引が可能（4大ボス戦半径50m以内は自動無効化） |

## Fugu 連携・競合ガード（`fugu-enchant-bridge`）

- **2048LV 拡張耐久ツール × Veinminer 仮想摩耗互換**：`DataComponentTypes.MAX_DAMAGE` がバニラ素材上限を超えるツールで `damage >= vanillaMax` の領域に入っても Veinminer が停止・破損誤判定しないよう、プレイヤー単位のインメモリ仮想摩耗リース（アイテム PDC 新規キー追加ゼロ＝B-243a 5系統整合性維持）で一時調整し、採掘直後および各種インベントリ／操作イベント（`LOWEST`）・サーバー停止時に確実に実ダメージへ復元します。
- **Veinminer 連鎖破壊時の二重発動抑止＆2048LV 幸運統合**：`de.miraculixx.veinminer.VeinMinerEvent` 連鎖破壊中は `ToolEnchantListener` の効率強化範囲掘削（3×3等）再連鎖およびシルクタッチガチャチェスト抽選を抑止（起点1ブロックのみ通常抽選）し、`VeinminerDropEvent`（`HIGH`、`magnetic` の `HIGHEST` 吸引より前）で天然鉱石に対して 2048LV 幸運ボーナスを適用します。
- **TreeRecovery 保護領域バイパス防止＆2048LV 斧消失バグ回避**：`TreeRecovery`（`HIGH`）が `RaidBuildGuardListener`（`HIGHEST`）より先に走って保護領域内の樹皮を書き換える問題と、`damage + 1 >= Material.getMaxDurability()` で `setAmount(0)` により拡張耐久斧を消滅させる問題を、`NORMAL`（一時 `useItemInHand=DENY`）＋`MONITOR`（`useInteractedBlock != DENY` かつ合成 `BlockPlaceEvent` 許可時のみ樹皮復元＋`ItemStack#damage(1, player)`）で安全にラップしています。
- **天然木伐採3秒後の苗木自動植え直し**：プレイヤー設置でない非剥皮原木／幹を斧で伐採し、非 `persistent` 天然葉（またはネザーウォートブロック）と連結していた天然木と判定された場合（60秒切り株キャッシュにより上から伐採・Veinminer `Logs` 一括伐採にも対応）、60 tick 後に空気かつ有効土壌で保護（`PlacedEnchantSnapshotListener` / 合成 `BlockPlaceEvent`）を通過したセルにのみ同樹種の苗木を植えます。

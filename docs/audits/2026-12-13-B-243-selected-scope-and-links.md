# B-243 / B-244 確定スコープ一覧: Fugu 実装・再構築リスト＆外部 Modrinth 26.2 プラグイン選定カタログ

- **確定日**: 2026-12-13（ユーザー仕分け第1弾・第2弾の回答を反映）
- **作業ブランチ / worktree**: `feat/b243-legacy-plugins` (`wt-b243-legacy-plugins` / レーン `ses-b243-legacy-plugins`)
- **前提調査**: [2026-12-13-B-243-legacy-plugins-audit-and-links.md](2026-12-13-B-243-legacy-plugins-audit-and-links.md)
- **ステータス**: 第1・2弾確定済み ＋ 追加 34 件診断完了（[2026-12-13-B-243-additional-34-links-audit.md](2026-12-13-B-243-additional-34-links-audit.md)） → 採否＆数値確認後に正式計画書（`docs/batches/B-243-*.md`）を起票し、**最終監査官へ提出**して承認を得る
- **パトロール運用ルール（確定）**: 対象バッチ／モジュール単位に分割し複数体並列起動。1 体へ全体・複数バッチまとめ検査は禁止。範囲は変更ファイル＋関連設計書の該当節に限定（全走査禁止）。ルーチン差分チェックは effort 低減（`medium` / `high`）、`xhigh` は難所再検査専用。

---

## 1. 推奨バッチ分割（他レーンと非競合で爆速進行する設計）

現在稼働中の他レーン（`B-235` / `B-240` / `B-241` 等）が `fugu-companion-client` / `fugu-companion-fabric` を編集中のため、**サーバー側完結の `B-243`（3 Wave）を最優先で完遂し、Companion UI を伴うトレカ再構築を `B-244` として分離**する。

| バッチ / Wave | 対象モジュール | 内容 | 他レーン重複 |
|---|---|---|---|
| **`B-243a`（Wave A）** | `fugu-enchant-bridge` / 新規 `fugu-qol` | エンチャント連携（BetterMending・AnvilUnlocker）＋小粒 QoL 17 機能一括再構築 | **なし** |
| **`B-243b`（Wave B）** | `fugu-qol` 拡張 | `MultiMine`（ブロック破壊進捗の永続化・フェード・複数人共同掘り、効率AoE/VeinMiner 競合制御） | **なし** |
| **`B-243c`（Wave C）** | `distribution/` ＋検証 `slot-2` | 選定した外部 Modrinth 26.2 プラグイン **31 JAR** の SHA-256 ピン留め・検証スロット導入・設定移植・Fugu 競合検証 | `distribution` 確認 |
| **`B-244`（独立バッチ）** | 新規 `fugu-cards` ＋ `fugu-companion-*` | `FuguCards`（旧 `KokkoTradingCards` 再構築：パック開封・図鑑 Companion UI・ドロップ・`/trade`/`/auction` 連動） | Companion 統合後に着手 |

---

## 2. Fugu ネイティブ実装・再構築リスト（確定 21 機能）

### 2.1 `fugu-enchant-bridge` ネイティブ拡張（2 機能）

| # | 機能名 | 旧 1.21.8 実設定値 | Fugu 26.2 再構築方針 |
|---|---|---|---|
| 1 | **BetterMending** | `auto-repair: false` / 消費 `20 XP` / クールダウン `0s` | シフト右クリックで所持 XP → 装備の耐久（`UnbreakingDurability` 拡張耐久プール含む）を直接修繕。`fugu:enchant_true_*` PDC を一切壊さない |
| 2 | **AnvilUnlocker** | `maximumCost: 32767` | `AnvilEnchantMath.shouldEnforceVanillaCap` を `config.yml` 連動で安全緩和し、通常金床の「コストが高すぎます」を解除しつつ 2048LV 鍛造 `/forge` 契約と整合 |

### 2.2 新規モジュール `fugu-qol`（Wave A: 17 機能 ＋ Wave B: 1 機能）

※全機能 `config.yml` で個別 ON/OFF・数値調整可。個人設定が必要な機能（AutoTool / DurabilityAlert 等）は `/qol` でトグル可能にする。レイド/闘技場/保護エリアとの安全制御を共通ガードで統一。

| # | 機能名 | 旧 1.21.8 実設定値 | Fugu 26.2 再構築方針 |
|---|---|---|---|
| 3 | **DurabilityAlert** | 閾値 `15%`（ツール・防具）、音 ON、Title 表示 | `Damageable#getMaxDamage()`（拡張耐久プール反映済み）基準で正確な残耐久率を計算し、Title/ActionBar＋SE 警告（個人 ON/OFF・閾値変更可） |
| 4 | **TotemReplacer** | 発動時自動補充 | `EntityResurrectEvent` で不死のトーテム消費後、インベントリ内の別トーテムをオフハンド（または発動手）へ次 tick 安全補充 |
| 5 | **AnvilRepair** | 鉄インゴットで金床修理 | 破損金床を鉄インゴット右クリックで 1 段階修復（Shift+右クリ鍛造 `/forge` と干渉しない条件制御） |
| 6 | **AutoTool** | ブロックに応じたツール自動切替 | 採掘開始時にホットバー最適ツールへ切替（`FuguCombat` 戦闘モード中は誤切替防止、個人トグル可） |
| 7 | **AttackThrough** | 草越し攻撃透過 | 背の低い草・花・ツタ等の非実体ブロック越しにレイキャストで背後のモブへ攻撃透過 |
| 8 | **FarmAssist** | 種消費あり、熟成作物収穫＆植え直し、耕し自動種まき | 右クリック収穫＆自動再植（`Jobs` XP との二重計上防止、保護エリア尊重） |
| 9 | **FarmProtect** | 農地踏み荒らし防止 | プレイヤー・モブのジャンプによる耕地踏み荒らしキャンセル |
| 10 | **DoubleDoors** | 両開きドア連動開閉 | 隣接ペアの木製/銅ドアを同期開閉（保護チェック・赤石状態配慮） |
| 11 | **KnockOnDoor** | ドアノック音 | ドア左クリックでノック音＋パーティクル演出 |
| 12 | **Attollo 互換エレベーター** | **旧実設定: `DAYLIGHT_DETECTOR`（日照センサー）** | 上下同軸のエレベーターブロック間でジャンプ上昇／スニーク下降（ブロック種類は設定可、レイド/ハント保護遮断） |
| 13 | **ConcreteMixer** | 大釜へ投入で即硬化、`lower-water-level: true`、水しぶき＋消火 SE | 水入り大釜へのコンクリートパウダー投入で即コンクリート化（水レベル減少・演出は旧設定準拠で調整可） |
| 14 | **InvisibleFrames** | 透明額縁 | シフト＋ハサミ切替またはクラフトレシピで透明額縁化（中身が空のときは見える保護オプション付） |
| 15 | **CreeperRecover** | 爆破地形の時間経過自動復元 | クリーパー爆破ブロックをスナップショット保持し、数秒後から下層→上層へ順次復元（コンテナ・重要保護ブロック除外） |
| 16 | **Catnip** | 猫がプレイヤーから逃げない | 野良猫のプレイヤー逃走 AI 抑制 |
| 17 | **NoMoreAxolotlDespawns** | ウーパールーパー非デスポーン | スポーン/バケツ放出ウーパールーパーの永続化（上限ガード付で TPS 保護） |
| 18 | **SnowballFight** | **旧実設定: カラー雪爆発演出（ダメージ既定 OFF / 有効時 3.0）** | 氷色パーティクル爆発演出＋ダメージ/ノックバックは設定切替可（PvP 禁止・レイド中除外） |
| 19 | **DragonDmg** | 与ダメ順位＋クリスタル破壊数発表（旧報酬 OFF） | エンドラ討伐時に与ダメ順位＆クリスタル数を発表。希望があればふぐコイン報酬連動を追加 |
| 20 | **Sleep 演出** | 必要人数睡眠＋スキップ | 必要割合睡眠での夜明け加速演出（時間早送りアニメーション＋チャット/ActionBar 表示） |
| 21 | **MultipleBedSpawn（複数ベッド保存）** | **旧実設定: `max-beds: 5`, `bed-cooldown: 30s`, `link-worlds: true`** | プレイヤーごとに過去最大 5 件のベッド座標を永続保存し、ベッド破壊時に過去ベッドへ安全フォールバック（一覧 GUI/コマンド付） |
| 22 | **定期アナウンス** | 旧 `JustAnnouncements` | 一定間隔でヒント・ルール・イベント案内を配信（JSON/YAML 設定、Fugu 統一配色） |
| *(Wave B)* | **MultiMine（共同掘り）** | **旧実設定: `start-delay: 40t`, `interval: 20t`, `amount: 0.1`** | ブロック破壊進捗をサーバー保持し、中断後も一定時間維持＆複数人で合算採掘（PacketEvents 活用＋効率AoE/VeinMiner 競合制御） |

### 2.3 独立大型バッチ `B-244`（1 システム）

| # | 機能名 | 旧 1.21.8 実データ | Fugu 26.2 再構築方針 |
|---|---|---|---|
| 23 | **FuguCards（旧 KokkoTradingCards）** | `cards.yml` 2,522 行・`packs.yml`（スターターパック・レアリティ・ホイル/グリント仕様） | 独自モジュール `fugu-cards`＋Companion 専用図鑑/パック開封 UI（`MINECRAFT-UI-DESIGN-SYSTEM.md` 準拠）・ガチャ/レイド/釣りドロップ・`/trade`/`/auction` 売買連動 |

---

## 3. 外部 Modrinth 26.2 プラグイン導入＆更新リスト（確定 31 JAR）

すべて Modrinth API v2 で Paper `26.2` 対応・ファイル名・SHA-512・必須依存を実測確認済み（**ProtocolLib 必須なし**）。

### 3.1 新規導入：運用・保護・軽量化（8 JAR）

| プラグイン | 26.2 版 | ファイル名 | 依存 | Modrinth リンク |
|---|---:|---|---|---|
| **CoreProtect** | `25.0` | `CoreProtect-CE-25.0.jar` | なし | [Modrinth](https://modrinth.com/plugin/coreprotect/version/PTDli43x) |
| **Chunky** | `1.5.120` | `Chunky-Paper-1.5.120.jar` | なし | [Modrinth](https://modrinth.com/plugin/chunky/version/IGu4woND) |
| **ChunkyBorder** | `1.2.87` | `ChunkyBorder-Paper-1.2.87.jar` | Chunky | [Modrinth](https://modrinth.com/plugin/chunkyborder/version/8Gt9E6mf) |
| **AxInventoryRestore** | `3.19.0` | `AxInventoryRestore-3.19.0.jar` | なし | [Modrinth](https://modrinth.com/plugin/axinventoryrestore/version/SpCSiN01) |
| **WorldEdit** | `7.4.6` | `worldedit-bukkit-7.4.6.jar` | なし | [Modrinth](https://modrinth.com/plugin/worldedit/version/YFnqiUlL) |
| **WorldGuard** | `7.0.19` | `worldguard-bukkit-7.0.19.jar` | WorldEdit | [Modrinth](https://modrinth.com/plugin/worldguard/version/TtfwTyi6) |
| **ViewDistanceTweaks** | `2.19.1-RELEASE` | `view-distance-tweaks-2.19.1-RELEASE.jar` | なし | [Modrinth](https://modrinth.com/plugin/viewdistancetweaks/version/aDfV1suf) |
| **FreedomChat** | `1.7.9` | `FreedomChat-Paper-1.7.9.jar` | なし | [Modrinth](https://modrinth.com/plugin/freedomchat/version/Pqu2VLTB) |

### 3.2 旧 1.21.8 引き継ぎ：体験向上・QoL（12 JAR）

| プラグイン | 26.2 版 | ファイル名 | 依存・検証ポイント | Modrinth リンク |
|---|---:|---|---|---|
| **ImageFrame** | `2026.1.6` | `ImageFrame-2026.1.6.0.jar` | なし（1.21.8 で 1,840 ファイル実績） | [Modrinth](https://modrinth.com/plugin/imageframe/version/6krhHOy4) |
| **InteractionVisualizer** | `2026.1.5` | `InteractionVisualizer-2026.1.5.0.jar` | なし（起動時パケット依存要実機確認） | [Modrinth](https://modrinth.com/plugin/interactionvisualizer/version/lrHWok24) |
| **VeinMiner** | `2.14.1` | `veinminer-paper-2.14.1.jar` | 効率AoE・Jobs・MultiMine との競合検証 | [Modrinth](https://modrinth.com/plugin/veinminer/version/br3NnBxO) |
| **VeinMiner Enchantment** | `2.14.1` | `veinminer-enchant-2.14.1.jar` | VeinMiner（2048LV 鍛造との整合検証） | [Modrinth](https://modrinth.com/plugin/veinminer-enchantment/version/8PcSaPJW) |
| **Villager in a Bucket** | `1.6.4` | `VillagerInABukkit-paper-1.6.4.jar` | Fugu 3D 商人を誤捕獲しないか要検証 | [Modrinth](https://modrinth.com/plugin/villager-in-a-bucket/version/dxwZ7agW) |
| **SilkSpawners** | `3.1.0` | `SilkSpawners_v2.jar` | スポナー回収条件・権限設定 | [Modrinth](https://modrinth.com/plugin/silkspawners/version/DeJkR4Fb) |
| **TreeRecovery** | `3.3` | `treerecovery-3.3.jar` | 1.21.8 設定（斧・対象原木）移植確認 | [Modrinth](https://modrinth.com/plugin/tree-recovery/version/YbnSGXCl) |
| **Hopplet** *(旧 HopperFilter)* | `0.1.22` | `Hopplet-0.1.22.jar` | なし | [Modrinth](https://modrinth.com/plugin/hopplet/version/pjxHUP6Z) |
| **Bookshelf** | `2026.1.4` | `Bookshelf-2026.1.4.0.jar` | 任意: WorldGuard / InteractionVisualizer | [Modrinth](https://modrinth.com/plugin/bookshelf/version/Ssuz0ytR) |
| **Magnetic** | `3.17.0-26.1+paper` | `magnetic-3.17.0-26.1+paper.jar` | なし（ペット/ミニオン回収との競合確認） | [Modrinth](https://modrinth.com/plugin/magnetic/version/1KTgSna4) |
| **MinecartTrains** *(beta)* | `1.4.3` | `MinecartTrains-1.4.3.jar` | PuddingAPI（beta 実機動作確認必須） | [Modrinth](https://modrinth.com/plugin/minecart-trains/version/bqO3tdXq) |
| **PuddingAPI** *(beta)* | `2611162255` | `PuddingAPI-2611162255.jar` | MinecartTrains 必須依存 | [Modrinth](https://modrinth.com/plugin/puddingapi/version/G2YwbBLw) |

### 3.3 管理補助・チャット連携（5 JAR）

| プラグイン | 26.2 版 | ファイル名 | 依存・検証ポイント | Modrinth リンク |
|---|---:|---|---|---|
| **InteractiveChat** | `2026.1.3` | `InteractiveChat-2026.1.3.0.jar` | PlaceholderAPI（`FuguDiscordHub` 絵文字/チャットと競合検証必須） | [Modrinth](https://modrinth.com/plugin/interactivechat/version/XMxzktgX) |
| **IC DiscordSRV Addon** | `2026.1.3` | `InteractiveChatDiscordSrvAddon-2026.1.3.0.jar` | DiscordSRV + InteractiveChat | [Modrinth](https://modrinth.com/plugin/interactivechat-discordsrv-addon/version/g3aF7t3Q) |
| **Maintenance** | `5.1.1` | `Maintenance-Paper-5.1.1.jar` | なし | [Modrinth](https://modrinth.com/plugin/maintenance/version/n4mZg8uE) |
| **MiniMOTD** | `2.2.5` | `minimotd-paper-2.2.5.jar` | なし（Maintenance との MOTD 優先順確認） | [Modrinth](https://modrinth.com/plugin/minimotd/version/Ch5nDFAs) |
| **Plan** *(beta)* | `5.9+build.3945` | `Plan-5.9-dev-build-3945.jar` | ポート競合回避（Web ポート `8804` 等・ローカル限定設定） | [Modrinth](https://modrinth.com/plugin/plan/version/ujwLQDzH) |

### 3.4 現行 26.2 導入済みの最新版更新（6 JAR）

| プラグイン | 現行 → 26.2 最新 | ファイル名 | 注意点 | Modrinth リンク |
|---|---|---|---|---|
| **GSit** | `3.5.1` → `3.9.0` | `GSit-3.9.0.jar` | 起動ログの更新通知解消 | [Modrinth](https://modrinth.com/plugin/gsit/version/qANr4L2u) |
| **LuckPerms** | `5.5.65` → `v5.5.95-bukkit` | `LuckPerms-Bukkit-5.5.95.jar` | `pin-luckperms.ps1` / `stage-prod-26.2.ps1` 更新 | [Modrinth](https://modrinth.com/plugin/luckperms/version/kDV5uNjT) |
| **TAB** | `6.1.0` → `6.2.1` | `TAB v6.2.1.jar` | `pin-tab.ps1` 更新・既存設定維持 | [Modrinth](https://modrinth.com/plugin/tab-was-taken/version/HlsRTW5F) |
| **VaultUnlocked** | `2.20.2` → `2.21.0` | `VaultUnlocked-2.21.0.jar` | `stage-prod-26.2.ps1`・`platform-s0-s3.json` 整合確認 | [Modrinth](https://modrinth.com/plugin/vaultunlocked/version/m3BBeOb5) |
| **AxMinions** | `1.0.20` → `1.0.21` | `AxMinions-1.0.21-all.jar` | `seller` 無効維持・更新前 H2 DB 退避必須 | [Modrinth](https://modrinth.com/plugin/axminions/version/INdOksq3) |
| **PacketEvents** | `2.13.0` → `2.15.1+spigot` | `packetevents-spigot-2.15.1.jar` | `pin-packetevents.ps1` 更新（MultiMine/Loohp 系基盤） | [Modrinth](https://modrinth.com/plugin/packetevents/version/qayhOCO2) |

---

## 4. 見送り確定（導入しないリスト）

- **再構築見送り**: `Disenchantment` / `DropHead`（内製） / `お酒造り（錬金炉拡張）` / `Bibliothecary`
- **外部見送り**: `Bolt` / `PatPat` / `BreweryX` / `Head Drop` / `Infinite Villager Trading` / `Simple Voice Chat (+ VoiceMessages)` / `ExecutableItems + MyFurniture + SCore` / `EssentialsC + Vanish` / `FurnitureLib` / `ProtocolLib` / Fugu 既存置換 23 件

---

## 5. 計画書起票前にユーザー確認すべき数値・仕様

1. **着手順とバッチ分割**: `B-243a`（エンチャント拡張＋`fugu-qol` 17機能）→ `B-243b`（`MultiMine`）→ `B-243c`（外部 31 JAR 検証導入）→ `B-244`（`FuguCards` 独立バッチ）の順でよいか
2. **主要パラメータの確認**（旧 1.21.8 実測値 vs Fugu 推奨案）:
   - `Attollo` エレベーターブロック: 旧 `DAYLIGHT_DETECTOR` のまま / 鉄ブロック等へ変更 / 複数許可
   - `BetterMending`: 旧 `20 XP/回（40耐久回復）`・シフト右クリ手動 / 1回満タンまで消費 / 既定値維持
   - `DurabilityAlert`: 旧 `15%`・既定 OFF → 新規プレイヤー既定 ON（コマンド切替可）にするか
   - `CreeperRecover`: 爆破何秒後から修復開始（案: 5 秒後・2 tick/ブロック・チェスト保護）
   - `DragonDmg`: 発表のみ（旧設定）/ ふぐコイン報酬連動を追加するか
   - `SnowballFight`: 旧設定どおりカラー演出メイン（ダメージ OFF）/ ダメージ ON にするか
   - `Sleep` 必要割合: 案 `1人` or `50%` 睡眠で夜明け加速
   - `MultipleBedSpawn`: 旧 `最大 5 件` 維持でよいか

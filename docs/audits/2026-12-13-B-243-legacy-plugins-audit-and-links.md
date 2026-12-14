# B-243 事前設計メモ: 旧 1.21.8 サーバー全 80 プラグイン棚卸し＆ Paper 26.2 導入・再構築・Modrinth リンク完全カタログ

- **作成日**: 2026-12-13（Modrinth API v2 / Hangar API / GitHub Releases 実測確認済み）
- **調査対象（旧サーバー）**: `C:\Users\12100f\Desktop\1.21.8\plugins`（稼働 JAR **80 件**＋設定フォルダのみ残存 **12 件**）
- **導入先基盤**: **Fugu Platform**（Paper `26.2-87` / Java 25 / Fabric 26.2 `FuguCompanion` 必須・全 44 モジュール）
- **安全保護**: 本番（`Desktop\26.2 - コピー`）・`pins.json`・本番プレイヤーデータ・シークレットファイルは完全未接触

---

## 0. エグゼクティブサマリー（結論）

旧 1.21.8 の **80 プラグイン**を「現行 Fugu Platform（44 モジュール＋計画中 `B-221`/`B-233`/`B-234`/`B-242`）との重複・競合」および「2026-12-13 時点の Paper 26.2 公式対応状況」で 5 分類した。

| 分類 | 件数 | 方針 |
|---|---:|---|
| **A. 26.2 導入済み（更新候補あり）** | 8 (+現行専用5) | 既存維持。`GSit`・`LuckPerms`・`TAB`・`VaultUnlocked`・`AxMinions` 等は 26.2 最新版あり |
| **B. Fugu 既存/計画で置換済み（導入非推奨・競合危険）** | 23 | 入れない（経済・ガチャ・バッグ・カジノ・音盤・地図・バックアップ・高レベルエンチャント競合） |
| **C. Modrinth 26.2 公式対応あり・そのまま導入候補** | 24 | Fugu と競合せず効果が高い重量級・定番（`ImageFrame`、`VeinMiner`、`InteractionVisualizer`、`VillagerInABukkit` 等）を選択導入 |
| **D. 26.2 非対応/停止 → Fugu ネイティブ再構築 または 26.2 代替導入** | 25 | **ここが「再構築」の主戦場**。小粒 QoL 群は `FuguQoL` へ一本化し、`BetterMending`/`Disenchantment`/`DurabilityAlert` は `FuguEnchantBridge`（2048LV・拡張耐久）整合でネイティブ再構築するのが最善 |
| **E. Fugu 26.2 に新規導入するべきおすすめ外部プラグイン** | 11 厳選 | `CoreProtect`、`Chunky`、`WorldEdit`/`WorldGuard`、`AxInventoryRestore`、`FreedomChat`、`ViewDistanceTweaks` 等（全件 Modrinth 26.2 確認済み） |

> **重要発見（1.21.8 実データ量ベースの利用実績）**
> 旧サーバーのデータフォルダ実測から、プレイヤーが特に濃く使っていた外部系は **`ImageFrame`（1,840 ファイル / 3.8 MB）**・**`ExecutableItems`（1,022 ファイル / 47.6 MB）**・**`MyFurniture`（1,114 ファイル / 4.5 MB）**・**`CustomDiscs`（25.1 MB）**・**`Veinminer`（248 KB）**・**`InteractionVisualizer`（120 KB）**・**`KokkoTradingCards`（73 KB）**。

---

## 1. 新規で導入するべきおすすめプラグイン（Paper 26.2・Modrinth 実測リンク付き）

Fugu Platform の 44 モジュールには含まれていないが、**本番長期運用・事故復旧・軽量化・建築管理**のために導入を強く推奨するプラグイン群。

| 優先度 | プラグイン | 役割・おすすめ理由 | 26.2 対応版 | 配布リンク（Modrinth / 公式代替） |
|---|---|---|---|---|
| **★★★ 必須級** | **CoreProtect** | ブロック破壊・設置・チェスト・爆破ログ記録＆秒速ロールバック。身内鯖でも誤爆・バグ・荒らし復旧の生命線 | `25.0` (2026-12-09) | [Modrinth](https://modrinth.com/plugin/coreprotect/version/PTDli43x) |
| ★★☆ 代替 | **Prism** | CoreProtect のモダン軽量代替（Paper/Purpur 向け） | `4.5` (2026-10-24) | [Modrinth](https://modrinth.com/plugin/prism/version/K6DsX6Ko) |
| **★★★ 必須級** | **Chunky** | ワールドチャンク事前生成。探索・`/rtp` 時のラグスパイクを劇的に削減 | `1.5.120` (2026-12-12) | [Modrinth](https://modrinth.com/plugin/chunky/version/IGu4woND) |
| ★★☆ 推奨 | **ChunkyBorder** | Chunky 連携のワールド境界管理（任意） | `1.2.87` (2026-12-12) | [Modrinth](https://modrinth.com/plugin/chunkyborder/version/8Gt9E6mf) |
| **★★★ 必須級** | **AxInventoryRestore** | 死亡・ログアウト・コンテナ操作時のインベントリ自動スナップショット＆1クリック復元（バグ・事故保険） | `3.19.0` (2026-12-12) | [Modrinth](https://modrinth.com/plugin/axinventoryrestore/version/SpCSiN01) |
| ★★☆ 代替 | **InventoryRollbackPlus** | AxInventoryRestore の定番代替（GUI 復元） | `1.8.5` (2026-09-26) | [Modrinth](https://modrinth.com/plugin/inventoryrollbackplus/version/eDsOfX6z) |
| **★★★ 建築/保護** | **WorldEdit** | 初期街・闘技場・カジノ建築＆Schematic 管理の定番 | `7.4.6` (2026-10-15) | [Modrinth](https://modrinth.com/plugin/worldedit/version/YFnqiUlL) |
| ★★☆ 高速代替 | **FastAsyncWorldEdit (FAWE)** | 大規模地形編集向け（通常は WorldEdit の方が他プラグイン互換安全） | `2.16.3` (2026-11-21) | [Modrinth](https://modrinth.com/plugin/fastasyncworldedit/version/lmHhJ4ZF) |
| **★★★ 建築/保護** | **WorldGuard** | 初期街・共有施設・闘技場の破壊/PvP/爆破保護（WorldEdit 依存） | `7.0.19` (2026-09-18) | [Modrinth](https://modrinth.com/plugin/worldguard/version/TtfwTyi6) |
| **★★☆ 推奨** | **ViewDistanceTweaks** | TPS に応じてワールド別描画距離・シミュレーション距離を動的最適化（旧 `SeeMore` 上位互換） | `2.19.1-RELEASE` (2026-12-10) | [Modrinth](https://modrinth.com/plugin/viewdistancetweaks/version/aDfV1suf) |
| **★★☆ 推奨** | **FreedomChat** | Mojang のチャット通報用署名を除去（身内サーバーの誤BAN防止・FuguDiscordHub と検証推奨） | `1.7.9` (2026-07-09) | [Modrinth](https://modrinth.com/plugin/freedomchat/version/Pqu2VLTB) |
| **★★☆ 任意** | **Bolt** | LWC 後継の超軽量チェスト・ドア保護（身内鯖で個人保護が欲しい場合のみ） | `1.2.37` (2026-11-02) | [Modrinth](https://modrinth.com/plugin/bolt/version/oWPMxWDV) |
| **★☆☆ 運用** | **Maintenance** | メンテ中のホワイトリスト入場制御・専用 MOTD 表示 | `5.1.1` (2026-10-17) | [Modrinth](https://modrinth.com/plugin/maintenance/version/n4mZg8uE) |
| **★☆☆ 運用** | **MiniMOTD** | サーバーリスト MOTD のグラデーション・アイコン装飾 | `2.2.5` (2026-09-18) | [Modrinth](https://modrinth.com/plugin/minimotd/version/Ch5nDFAs) |
| **★☆☆ 分析** | **Plan (Player Analytics)** | プレイ時間・TPS・メモリ推移の Web 分析ダッシュボード（任意） | `5.9+build.3945` (beta) | [Modrinth](https://modrinth.com/plugin/plan/version/ujwLQDzH) |
| *(参考・導入不要)* | **spark** | **Paper 26.2 標準内蔵済み**（`paper-global.yml` で有効）。追加 JAR 不要 | Paper 内蔵 | [公式代替](https://spark.lucko.me/download) |

---

## 2. 分類 A: 現行 26.2 導入済み外部プラグイン（最新 26.2 更新チェック）

現在 `Desktop\26.2\plugins` に導入済みの外部プラグイン。旧 1.21.8 からの継続分を含む。

| プラグイン | 現行 26.2 版 | 2026-12-13 最新 26.2 版 | 更新推奨 | 配布リンク（Modrinth / 代替） |
|---|---:|---:|---|---|
| **GSit** | `3.5.1` | **`3.9.0`** (2026-12-09) | **更新推奨**（現行ログで更新通知発生中） | [Modrinth](https://modrinth.com/plugin/gsit/version/qANr4L2u) |
| **LuckPerms** | `5.5.65` | **`v5.5.95-bukkit`** (2026-12-10) | 更新可 | [Modrinth](https://modrinth.com/plugin/luckperms/version/kDV5uNjT) |
| **TAB** | `6.1.0` | **`6.2.1`** (2026-10-18) | 更新可 | [Modrinth](https://modrinth.com/plugin/tab-was-taken/version/HlsRTW5F) |
| **VaultUnlocked** | `2.20.2` | **`2.21.0`** (2026-12-09) | 更新可（旧 `Vault.jar` とは同居不可） | [Modrinth](https://modrinth.com/plugin/vaultunlocked/version/m3BBeOb5) |
| **AxMinions** | `1.0.20` | **`1.0.21`** (2026-10-17) | 更新可（`seller` 無効維持・H2 DB 退避必須） | [Modrinth](https://modrinth.com/plugin/axminions/version/INdOksq3) |
| **DiscordSRV** | `1.30.5` | `1.30.5` (最新) | 最新済み | [Modrinth](https://modrinth.com/plugin/discordsrv/version/ATlquwiT) |
| **PlaceholderAPI** | `2.12.3` | `2.12.3` (最新) | 最新済み | [Modrinth](https://modrinth.com/plugin/placeholderapi/version/pIvQcXW8) |
| **LevelledMobs** | `4.5.3.2-b159` | `4.5.3.2` (最新) | 最新済み | [Modrinth](https://modrinth.com/plugin/levelledmobs/version/dSBu3PRW) |
| **BetterModel** | `3.4.1` | `3.9.0-SNAPSHOT` (beta) | 現行 `3.4.1` 安定維持推奨 | [Modrinth](https://modrinth.com/plugin/bettermodel/version/DiuuOAG5) |
| **BottledExp** (Zrips) | `3.2.4.0` | 現行維持 | 1.21.8 の `BottleExp-1.4` とは別物（Zrips 版が CMILib 連携で稼働中） | [SpigotMC 公式](https://www.spigotmc.org/resources/bottledexp.2815/) / Modrinth 代替: [XP Bottling](https://modrinth.com/plugin/xp-bottling/version/bgVPiHil) |
| **CMILib** | `1.5.9.6` | 現行維持（Jobs/BottledExp 依存） | 現行維持 | [GitHub Releases](https://github.com/Zrips/CMILib/releases) |
| **Jobs Reborn** | `5.2.6.6` | 現行維持 | 現行維持 | [SpigotMC 公式](https://www.spigotmc.org/resources/jobs-reborn.4216/) |
| **PacketEvents** | *(lock: 2.13.0)* | **`2.15.1+spigot`** (2026-12-12) | 依存プラグイン導入時は最新推奨 | [Modrinth](https://modrinth.com/plugin/packetevents/version/qayhOCO2) |

---

## 3. 分類 C: 旧 1.21.8 で使用・Modrinth 26.2 公式対応あり（そのまま導入候補 24 件）

Fugu Platform と基本競合せず、そのまま導入する価値が高いもの（**★おすすめ順**）。

### 3.1 強くおすすめ（1.21.8 実績大・体験向上◎）

| プラグイン | 1.21.8 版 | 26.2 最新版 | 内容・Fugu 連携メモ | 配布リンク |
|---|---:|---:|---|---|
| **ImageFrame** | 1.8.5.0 | **`2026.1.6`** (2026-12-10) | 額縁に画像/GIF 貼り付け。**1.21.8 で 1,840 ファイルの大人気実績**。`FuguMediaBridge`（チャット画像）や `B-234`（動画 TV）と棲み分け完璧 | [Modrinth](https://modrinth.com/plugin/imageframe/version/6krhHOy4) |
| **InteractionVisualizer** | 1.18.16.0 | **`2026.1.5`** (2026-12-10) | 作業台・かまど・エンチャント台・金床の作業を 3D 浮遊アイテムで可視化（見た目最高）。ProtocolLib なしで動作するか要検証 | [Modrinth](https://modrinth.com/plugin/interactionvisualizer/version/lrHWok24) |
| **VeinMiner** ＋ **Enchantment** | 2.5.0 / 2.2.2 | **`2.14.1`** / **`2.14.1`** (2026-12-01) | 鉱石一括破壊＆専用エンチャント。**注意**: `FuguEnchantBridge` の高 Lv 効率強化 AoE・`Jobs` XP・`B-233` カスタムブロックとの挙動を検証スロットで要確認 | [VeinMiner](https://modrinth.com/plugin/veinminer/version/br3NnBxO) / [Enchantment](https://modrinth.com/plugin/veinminer-enchantment/version/8PcSaPJW) |
| **Villager in a Bucket** | 1.3.0 | **`1.6.4`** (2026-10-11) | 村人をバケツに入れて運搬（超人気 QoL）。代替に [ClickVillagers 1.6.4](https://modrinth.com/plugin/clickvillagers/version/doOhiqAV) も有 | [Modrinth](https://modrinth.com/plugin/villager-in-a-bucket/version/dxwZ7agW) |
| **SilkSpawners** | 2.3.2 | **`3.1.0`** (2026-08-11) | シルクタッチでスポナー回収（設定で確率・権限調整可） | [Modrinth](https://modrinth.com/plugin/silkspawners/version/DeJkR4Fb) |
| **TreeRecovery** | 2.1 | **`3.3`** (2026-11-06) | 伐採した木の自動再植林・再生（大幅更新のため設定確認推奨） | [Modrinth](https://modrinth.com/plugin/tree-recovery/version/YbnSGXCl) |
| **Hopplet** *(HopperFilter 後継)* | 0.3.7 | **`0.1.22`** (2026-07-28) | 同作者による全面書き直し。ホッパーに名前を付けてアイテム仕分けフィルタ | [Modrinth](https://modrinth.com/plugin/hopplet/version/pjxHUP6Z) |
| **Bookshelf** | 3.1.16.0 | **`2026.1.4`** (2026-12-10) | バニラ本棚を実インベントリ化して本を格納 | [Modrinth](https://modrinth.com/plugin/bookshelf/version/Ssuz0ytR) |
| **PatPat** | 1.2.0 | **`1.2.5`** (2026-02-17) | シフト右クリックで他プレイヤーやモブの頭をなでなで。`B-206`（契約ペット＆動物撫で）とキー競合しないか要確認 | [Modrinth](https://modrinth.com/plugin/patpat/version/5GCMlK4e) |
| **Magnetic** | 3.7.1 | **`3.17.0-26.1+paper`** (2026-12-08) | ドロップアイテム・経験値の磁力吸引（`26.2` 明示対応） | [Modrinth](https://modrinth.com/plugin/magnetic/version/1KTgSna4) |

### 3.2 小粒 QoL（Modrinth 導入も可／FuguQoL へ自作統合も可）

| プラグイン | 1.21.8 版 | 26.2 最新版 | 内容・判断ポイント | 配布リンク |
|---|---:|---:|---|---|
| **AttackThrough** | 1.0.2 | **`1.0.2`** (26.2 明示) | 草越し攻撃透過。超軽量なのでそのまま導入でも `FuguQoL` 統合でも OK | [Modrinth](https://modrinth.com/plugin/attack-through/version/tFB4Oa1C) |
| **AutoTool** | 1.2 | **`1.4`** (26.2 明示) | 採掘ブロックに合わせてホットバー自動切替。`FuguCombat` 戦闘モード中の誤切替防止が欲しいなら自作統合が有利 | [Modrinth](https://modrinth.com/plugin/autotool/version/8iSkM4gk) |
| **FarmProtect** | 1.0 | **`1.1`** (26.2 明示) | 農地踏み荒らし防止。`FuguQoL` に自動植え直しと一緒に統合すると設定一元化できる | [Modrinth](https://modrinth.com/plugin/farmprotect/version/olAChofR) |
| **Dragon-dmg** | 1.4.5 | **`1.4.6`** (2026-07-13) | エンドラ討伐与ダメ順位発表。ふぐコイン報酬連動したいなら自作統合もアリ | [Modrinth](https://modrinth.com/plugin/dragon-dmg/version/rsQsOAeJ) |
| **Infinite Villager Trading** *(InstantRestock)* | 2.5.3 | **`2.6.8`** (2026-12-10) | バニラ村人取引の即補充。**注意**: `FuguVillagerBridge`（Price Oracle 通貨化）との経済インフレ影響を確認して導入 | [Modrinth](https://modrinth.com/plugin/infinite-villager-trading/version/9M9nEfaP) |
| **TabTPS** | 1.3.28 | **`1.4.3`** (2026-11-04) | BossBar/ActionBar TPS 表示。`FuguCore` Companion パフォーマンス HUD で足りるなら不要 | [Modrinth](https://modrinth.com/plugin/tabtps/version/y2pMABDy) |

### 3.3 条件付き・要注意（インフラ・クライアント配布・競合確認が必要）

| プラグイン | 1.21.8 版 | 26.2 最新版 | 注意点 | 配布リンク |
|---|---:|---:|---|---|
| **InteractiveChat** ＋ **DiscordSRV Addon** | 4.3.2.0 | **`2026.1.3`** (2026-11-01) | チャットに `[item]` `[inv]` 表示＆Discord 画像化。**注意**: `FuguDiscordHub`（`B-168` 絵文字・チャット描画）との競合検証が必須 | [IC](https://modrinth.com/plugin/interactivechat/version/XMxzktgX) / [Addon](https://modrinth.com/plugin/interactivechat-discordsrv-addon/version/g3aF7t3Q) |
| **Simple Voice Chat** ＋ **VoiceMessages** | 2.5.35 / 1.0.10 | **`bukkit-2.6.25`** (安定) / **`paper-1.0.14`** | 近接ボイスチャット＆ボイスメモ。**条件**: 全員クライアントへ Fabric SVC Mod 追加（`fabric-2.6.22+26.2`）＋ playit UDP トンネル設定が必要 | [SVC Paper](https://modrinth.com/plugin/simple-voice-chat/version/5OqsnSs7) / [SVC Fabric](https://modrinth.com/plugin/simple-voice-chat/version/DKSq5wO6) / [VoiceMessages](https://modrinth.com/plugin/voicemessages/version/ih88DLMd) |
| **ExecutableItems** ＋ **MyFurniture** ＋ **SCore** | 7.25.9 / 1.25.9 / 5.25.9 | **`7.26.12.8`** / **`1.26.12.8`** / **`5.26.12.8`** (2026-12-08) | 1.21.8 で大量データ実績あり（47.6MB＋4.5MB）。ただし重量級＋`B-233`（AI カスタムブロック）や `FuguCombat` と役割重複するため、1.21.8 家具/アイテム資産を引き継ぎたい場合のみ導入 | [EI](https://modrinth.com/plugin/executableitems/version/ckmYYIBv) / [MyFurniture](https://modrinth.com/plugin/myfurniture/version/E4ajjto6) / [SCore](https://modrinth.com/plugin/score/version/ufYgQ07o) |
| **FurnitureLib** | 3.2.8 | **`3.3.3SNAPSHOT`** (beta) | `ProtocolLib` 依存（26.2 は不安定 dev 版のみ）。MyFurniture か `B-233` 優先を推奨 | [Modrinth](https://modrinth.com/plugin/furniturelib/version/pbCY0pG9) |
| **MinecartTrains** ＋ **PuddingAPI** | 1.4.1 / 250315 | **`1.4.3`** (beta) / **`2611162255`** (beta) | トロッコ連結。両方とも beta 版のため検証スロットで実動作テスト必須 | [MinecartTrains](https://modrinth.com/plugin/minecart-trains/version/bqO3tdXq) / [PuddingAPI](https://modrinth.com/plugin/puddingapi/version/G2YwbBLw) |

---

## 4. 分類 D: 26.2 非対応・競合リスク → Fugu ネイティブ「再構築」or 26.2 代替導入（25 件＋残存 2 件）

### 4.1 ★ Fugu ネイティブ再構築を強く推奨（外部版なし・または Fugu 独自仕様と衝突するため）

| # | 旧 1.21.8 プラグイン | 26.2 状況 | Fugu 再構築すべき理由 | 代替外部リンク（外部で済ませたい場合） |
|---|---|---|---|---|
| 1 | **DurabilityAlertReloaded** | 26.1.2 止まり | **最優先再構築候補**。外部版は `FuguEnchantBridge` の拡張耐久プール（`UnbreakingDurability`）を読めず誤警報する。Fugu 内製なら正確な残耐久＋Companion HUD/SE 通知が可能 | [旧 Modrinth (26.1.2)](https://modrinth.com/plugin/durability-alert-continued/version/EI3W56XR) |
| 2 | **TotemReplacer** | 1.21.10 止まり（26.2 代替なし） | 不死のトーテム発動時にインベントリからオフハンドへ自動補充。`FuguCombat` 戦闘・レイド仕様と整合させやすく数十行で堅牢に実装可能 | 26.2 該当なし |
| 3 | **Anvil** (`Anvil-1.1.0`) | 1.21.8 止まり | 鉄インゴットで金床修理・黒曜石で損傷。`FuguEnchantBridge`（Shift+右クリ鍛造 `/forge`）と干渉せず安全共存できる | [旧 Modrinth](https://modrinth.com/plugin/anvill) |
| 4 | **DoubleDoors** ＋ **B's KnockOnDoor** | 1.21.10 / 1.21.9 止まり | 両開きドア連動＋ドアノック音。超軽量 QoL のため `FuguQoL` に内製統合するか、26.2 代替 `DoorsReloaded` 1 本で解決 | [DoorsReloaded 2.4.0](https://modrinth.com/plugin/doorsreloaded/version/Hb79Yhd0) / [Double Doors Server](https://modrinth.com/plugin/double-doors-server/version/vxKxMqw6) |
| 5 | **FarmAssistReboot** | 1.21.7 止まり（nightly のみ） | 作物右クリック収穫＋自動植え直し。`FuguQoL` 統合なら `Jobs` XP 二重計上防止や `FarmProtect` 一体化が可能 | [AutoReplantCrop](https://modrinth.com/plugin/autoreplantcrop/version/c5JudLFH) / [SimpleCrops](https://modrinth.com/plugin/simplecrops/version/PiCViA8A) / [Reap](https://modrinth.com/plugin/reap-invv/version/6OO3THwg) / [GitHub Nightly](https://github.com/sarhatabaot/FarmAssistReboot/releases) |
| 6 | **ConcreteMixer** | 1.21.3 止まり | 大釜/水へコンクリートパウダー投入で即コンクリート化。超軽量で内製容易 | [Cauldron Concrete](https://modrinth.com/plugin/cauldron-concrete/version/AMEf2XMn) |
| 7 | **Attollo**（エレベーター） | 1.21.10 止まり | 鉄ブロック等のジャンプ上昇/スニーク下降エレベーター。内製すればレイド/ハント保護エリア遮断・音演出を統一可能 | [Block Elevator 3.1.2](https://modrinth.com/plugin/blockelevator/version/htemxGPY) / [The Smooth Elevator 1.4](https://modrinth.com/plugin/the-smooth-elevator/version/ivzyMUQ3) |
| 8 | **Catnip** ＋ **No More Axolotl Despawns** | 1.21.4 / 1.21.8 止まり | 猫が逃げない＋ウーパールーパー非デスポーン。各 20 行程度で内製完結、外部依存ゼロ | 26.2 該当なし |
| 9 | **SnowballFight** | 1.21.4 止まり | 雪合戦ダメージ/ノックバック演出。内製なら PvP 保護エリア・レイド中無効化を安全制御可能 | [旧 GitHub](https://github.com/xGinko/SnowballFight/releases/tag/1.3.2) |
| 10 | **BetterMending** / **Disenchantment** / **AnvilUnlocker** *(※外部 26.2 版は存在)* | 外部版は **Fugu 競合危険** | **超重要**: 外部版を入れると `FuguEnchantBridge` の `fugu:enchant_true_*` PDC（2048LV）と拡張耐久プールが破損・複製バグを起こす危険大。機能が欲しい場合は **`FuguEnchantBridge` 側へネイティブ実装**すべき | *(参考・競合注意)* [BetterMending](https://modrinth.com/plugin/better-mending-spigot/version/tmiNkQj0) / [Disenchantment](https://modrinth.com/plugin/disenchantment/version/WSlw1a3f) / [AnvilUnlocker](https://modrinth.com/plugin/anvilunlocker/version/GxrEEQqw) |
| 11 | **KokkoTradingCards** | 1.21.11 止まり（Codeberg） | 1.21.8 で 73KB の利用実績あり。Fugu 内製（`FuguCards`）にすれば Companion 専用図鑑 UI・ガチャ/レイド/釣りドロップ連動・`/trade`＆`/auction` 売買まで完全統合可能（別バッチ推奨） | [Chum Cards 1.1](https://modrinth.com/plugin/chum-cards/version/Sj0brNK2) / [旧 Codeberg](https://codeberg.org/kokko/trading-cards/releases) |
| 12 | *(1.21.8 残存)* **CreeperRecover** ＋ **InvisibleFrames** | 残存フォルダ組 | クリーパー爆破地形の時間経過自動復元＋透明額縁クラフト/切替。`FuguQoL` へ軽量内製または Modrinth 代替導入 | [No Creeper Grief](https://modrinth.com/plugin/no-creeper-grief/version/HQfkWMaZ) / [CreeperGuard](https://modrinth.com/plugin/creeper-guard/version/a7Vx0eb1) / [Creeper Confetti](https://modrinth.com/plugin/creeper-confetti/version/4ClShwbc) / [Craftable Invisible Frames](https://modrinth.com/plugin/craftableinvframes/version/snCgr9QJ) |

### 4.2 26.2 代替プラグイン導入がおすすめ（または方針確認が必要なもの）

| 旧 1.21.8 プラグイン | 26.2 状況 | 推奨対応 | 26.2 代替リンク（Modrinth / 代替） |
|---|---|---|---|
| **Beer** | 1.20.6 止まり | 本格酒造りなら **`BreweryX`**（26.2 公式・7.7 万 DL）。または `FuguPotions` 3D 錬金炉へ酒レシピ追加も可 | [BreweryX 3.7.1](https://modrinth.com/plugin/breweryx/version/XmLbPZhp) |
| **Sleepwithyohomies** | 1.19.2 止まり | Paper バニラ `gamerule playersSleepingPercentage` で十分。演出付きなら **`Sleep`**（29.8 万 DL）または **`Sleep Animation`** | [Sleep 4.5.1](https://modrinth.com/plugin/sleep/version/N031woYg) / [Sleep Animation](https://modrinth.com/plugin/sleep-animation/version/g0b7vQdc) |
| **Drop Head** | 1.21.11 止まり | **`Head Drop`** または **`Player Drops Head`**（26.2 公式対応） | [Head Drop 3.1.0](https://modrinth.com/plugin/head-drop/version/j0dOHL8P) / [Player Drops Head](https://modrinth.com/plugin/player-drops-head/version/R2AiEWik) |
| **SeeMore** | 1.21.8 止まり | **`ViewDistanceTweaks`**（推奨）または後継フォーク `SeeMoreNext` / `BetterView` | [ViewDistanceTweaks](https://modrinth.com/plugin/viewdistancetweaks/version/aDfV1suf) / [BetterView](https://modrinth.com/plugin/betterview/version/MLM7Hsep) / [SeeMoreNext (alpha)](https://modrinth.com/plugin/seemore-next/version/DSBdFY2q) |
| **InvRestore** | 1.21.8 止まり | **`AxInventoryRestore`**（推奨）または `InventoryRollbackPlus` | [AxInventoryRestore](https://modrinth.com/plugin/axinventoryrestore/version/SpCSiN01) / [InventoryRollbackPlus](https://modrinth.com/plugin/inventoryrollbackplus/version/eDsOfX6z) |
| **Vanish** | 26.1.1 止まり（現行 JAR） | **`Chunkful Vanish`** または **`Vanish++`** または **`ProVanish`**（26.2 タグ付き） | [Chunkful Vanish](https://modrinth.com/plugin/chunkful-vanish/version/b3UoI7TS) / [Vanish++](https://modrinth.com/plugin/vanish-plus-plus/version/dSkM8pe4) / [ProVanish](https://modrinth.com/plugin/provanish/version/upXEIsWr) |
| **JustAnnouncements** | 1.21.3 止まり | **`Simple Announcement`**（26.2 対応）または FuguCore へ軽量統合 | [Simple Announcement](https://modrinth.com/plugin/simple-announcement/version/X5oE9WlO) |
| **EssentialsX** | 26.1.2 止まり（安定版） | **そのまま導入は非推奨**（経済・`/baltop`・`/trade`・`/rtp` が Fugu と競合）。必要管理コマンドのみモジュール切替できる **`EssentialsC`**（26.2 対応）を推奨 | [EssentialsC 4.3.7](https://modrinth.com/plugin/essentialsc/version/lnuKk7yp) / [EssentialsX 開発版 CI](https://essentialsx.net/downloads.html) |
| **Bibliothecary** | 1.21.8 止まり | 司書エンチャント学習リバランス。Fugu 2048LV ガチャ/鍛造環境で本当に必要か要確認（必要なら内製可） | [旧 Modrinth](https://modrinth.com/plugin/bibliothecary) |
| **MultiMine** | 1.21.10 止まり | ブロック破壊進捗の永続化＆複数人共同掘り。パケット制御が必要（高優先なら内製検討） | [旧 GitHub](https://github.com/Sideways-Sky/MultiMine) |
| **ProtocolLib** | 安定版なし（dev のみ） | 現代 Paper 26.2 は **`PacketEvents`** が主流。`FurnitureLib` 等を入れない限り **導入不要** | [GitHub dev-build](https://github.com/dmulloy2/ProtocolLib/releases/tag/dev-build) / 推奨代替: [PacketEvents 2.15.1](https://modrinth.com/plugin/packetevents/version/qayhOCO2) |

---

## 5. 分類 B: Fugu Platform で完全置換・強化済み（導入不要・競合注意 23 件）

| 旧 1.21.8 プラグイン | Fugu 側の置換先（現行 or 計画中） | 26.2 参考リンク（原則導入不要） |
|---|---|---|
| **DiamondEconomy** / **PlayerPoints** / **Vault (旧)** | **`FuguCore`**（ふぐコイン単一 SQLite 台帳）＋ **`VaultUnlocked`**（導入済み） | [VaultUnlocked 2.21.0](https://modrinth.com/plugin/vaultunlocked/version/m3BBeOb5) |
| **EconomyShopGUI** / **QuickShop-Hikari** | **`FuguVillagerBridge`**（`/shop`＋3D 商人）＋ **`FuguSignShop`**（看板店・`B-188` UI）＋ **`FuguAuction`** ＋ **`FuguTrade`** | *(不採用確定: `B-055`/`B-142`)* |
| **BackpackPlus** | **`FuguBags`**（レアリティ別自作バッグ・本番＋検証稼働済み） | [BackpackPlus 3.2.0](https://modrinth.com/plugin/backpack-plus/version/vsRfbexG) |
| **Blackjack** / **Roulette** / **DiamondCasino** *(+残存 CoinFlipZ)* | **`FuguLounge`**（3D ワールドルーレット/BJ/コイントス/チンチロ/人生ゲーム）＋ **`FuguGacha`**（スロット/ガチャ） | [BJ 2.6](https://modrinth.com/plugin/bjplugin/version/Ccn5mvqw) / [Roulette 3.3.1](https://modrinth.com/plugin/roulette/version/c0QCvGdF) |
| **CustomDiscs** ＋ **lavaplayer-lib** | **`FuguJukebox`**（YouTube/ローカル音楽同期再生）＋ **`FuguSoundboard`**（カスタム角笛・SVC/UDP 不要） | [Navoei CustomDiscs 6.0.4](https://modrinth.com/plugin/customdiscs-plugin/version/sEv4epDj) |
| **Coordinates** / **DeathCoords** / **TabLocation** | **`FuguCore`** `/coords` ＋ **`FuguPlayerUx`** `/deathcoords` ＋ **`TAB`** ＋ **`B-242` Fugu Map** | [TabLocation 2.0](https://modrinth.com/plugin/tablocation/version/9Kn5c13O) |
| **GraveBox** *(+残存 DeathChest)* | **`FuguPlayerUx`** `/deathkeep`（選択買い戻し）＋ **`B-242`** 3 状態死亡追跡（デスポーン実測タイマー付き）。墓箱自体が欲しい場合のみ `AxGraves` 併用可 | *(参考)* [AxGraves 1.33.0](https://modrinth.com/plugin/axgraves/version/a3mrvvjT) / [GravesX](https://modrinth.com/plugin/gravesx/version/4n77mgrV) |
| **BlueMap** | **`B-242` Fugu Map**（完全自作 3D/2D Web マップ＋ミニマップ・AI ブロック/Jukebox 統合・Discord 認証限定）計画進行中 | *(参考)* [BlueMap 5.31-paper](https://modrinth.com/plugin/bluemap/version/wTJt3v7t) |
| **AnvilEnhanced** | **`FuguEnchantBridge`**（2048LV 鍛造 `/forge`・通常金床保護）。同時導入すると競合危険 | [AnvilEnhanced 3.0.4](https://modrinth.com/plugin/anvilenhanced/version/FXUeozFF) |
| **Harder** | **`LevelledMobs`** ＋ **`FuguMobBridge`**（稼働日数連動＋虹モブ/強敵パック） | *(非対応・導入不要)* |
| **Resourceloader** | **`B-219` FuguCore 統合リソースパック単一ホスト**（完全置換済み） | [Resourceloader 2.5.2](https://modrinth.com/plugin/resourceloader/version/X5QBWMAd) |
| **DriveBackupV2** | **`B-221a` バックアップ＆リストア基盤**（SQLite `VACUUM INTO`＋整合検査＋クラウド同期・26.2 対応版も未更新） | [DriveBackupV2 1.8.1 (26.1.2)](https://modrinth.com/plugin/drivebackupv2/version/ACUmNLdS) |
| **BottleExp (`1.4`)** | 現行 26.2 に **`BottledExp 3.2.4.0`**（Zrips 版）が既に導入済み | [SpigotMC](https://www.spigotmc.org/resources/bottledexp.2815/) |

### 参考: 1.21.8 フォルダのみ残存していた 12 プラグインの扱い

- **`spark` / `MLAntiXray`**: **Paper 26.2 標準内蔵**（`paper-global.yml` / `paper-world-defaults.yml`）のため導入不要。
- **`CreeperRecover` / `InvisibleFrames`**: 上記 §4.1 へ反映（再構築または Modrinth 代替）。
- **`MultipleBedSpawn`**: 必要なら Modrinth 26.2 対応 [BedBackBetter](https://modrinth.com/plugin/bedbackbetter/version/eeLdSw1R) または内製。
- **`ImageOnMap`**: `ImageFrame` へ完全統合済み。
- **`CoinFlipZ` / `DeathChest`**: Fugu 置換済み（`FuguLounge` / `DeathKeep`）。
- **`BKCommonLib` / `CTCommons` / `RoseGarden` / `Firesparks`**: 旧依存ライブラリ／試用残骸のため不要。

---

## 6. 次のアクション（ユーザー確認 → 計画書策定 → 最終監査官提出 → 実装）

1. ユーザーへ「**何を Fugu ネイティブ再構築するか**」「**どの Modrinth 外部プラグインを検証スロットへ組み込むか**」「**`ExecutableItems`/`MyFurniture`・`Simple Voice Chat`・`TradingCards`・`BreweryX` の採否**」を確認する。
2. 確定した範囲で正式な作業計画書 `docs/batches/B-243-....md` を作成し、**最終監査官へ計画書パスを提出**して承認を得る。
3. 承認後、爆速実装係（Muse Ember 1.1）へ実装委譲し、独立パトロール（`agy gemini-4-neon-xhigh`）＋単体テスト＋検証スロット（`slot-2`）実機検証（スクリーンショット証拠付き）で仕上げる。

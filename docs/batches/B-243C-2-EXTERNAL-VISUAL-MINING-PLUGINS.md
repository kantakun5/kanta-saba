# Batch B-243c-2: 外部 Paper 26.2 プラグイン — 建築・見た目・採掘6本

- **状態**: `CLOSED PASS`（2026-12-20 実運用設定確定・Fugu連携実装・単体テスト292件PASS・`slot-2` ライブ2連続PASS・ImageFrame `8517` 非公開実測・SHA-256完全復元・独立パトロール4体 P0=0/P1=0 完了 — 監査記録: [2026-12-20-B-243c-2-verification](../audits/2026-12-20-B-243c-2-verification.md)）
- **作成日**: 2026-12-20
- **親計画 / 共通基盤**: [B-243C-EXTERNAL-PAPER-PLUGINS](./B-243C-EXTERNAL-PAPER-PLUGINS.md)
- **対象 split ID**: **`B-243c-2`**（マニフェストの `split` が `B-243c-2` の6件）
- **担当モジュール**: `distribution`（`distribution/configs/b243c/` 実運用設定シード確定・検証実行）／`fugu-enchant-bridge`（2048LV 拡張耐久・効率 AoE・TreeRecovery 保護/消滅ガード・3秒苗木自動再植・単体テスト）／`docs`（監査記録・計画 CLOSED 化）
- **保護境界**: 本番（`26.2 - コピー`）・`pins.json`・`artifacts.lock.json`・`stage-beta-26.2.ps1`・共通 B-243c スクリプト群・本番データ・`secrets/`・`.env` 等は非接触・非出力。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。

## 1. 対象6本（旧 1.21.8 引き継ぎ・`group=legacy`）
| # | pluginName | バージョン | ファイル |
|---:|---|---|---|
| 1 | ImageFrame | 2026.1.6 | `ImageFrame-2026.1.6.0.jar` |
| 2 | InteractionVisualizer | 2026.1.5 | `InteractionVisualizer-2026.1.5.0.jar` |
| 3 | Veinminer | 2.14.1 | `veinminer-paper-2.14.1.jar` |
| 4 | Veinminer_Enchantment | 2.14.1 | `veinminer-enchant-2.14.1.jar`（Veinminer 必須） |
| 5 | TreeRecovery | 3.3 | `treerecovery-3.3.jar` |
| 6 | magnetic | 3.17.0-26.1+paper | `magnetic-3.17.0-26.1+paper.jar` |

## 2. ゴール / 非ゴール
- **ゴール**:
  1. ユーザー確定済み実運用設定テンプレート一式を `distribution/configs/b243c/` 配下（`ImageFrame/`・`InteractionVisualizer/`・`Veinminer/`・`magnetic/`）へ確定配置する。
  2. `fugu-enchant-bridge` に外部採掘・見た目プラグイン連携＆競合ガード（① Veinminer 連鎖時の効率強化 AoE 再連鎖・シルク宝箱多重抽選抑止＋VeinminerDropEvent への 2048LV 幸運反映、② 2048LV 拡張耐久ツールの Veinminer 残耐久誤判定停止解消、③ TreeRecovery 樹皮復元時の HIGHEST 保護領域完全尊重＆2048LV 拡張耐久斧消滅防止、④ 葉接続の自然木を斧伐採した 3 秒後の苗木自動再植〔建築原木・保護除外〕）と単体テストを実装する。
  3. `-Split B-243c-2` でピン検証 → 静的検証（6件・Veinminer 依存含む・衝突0） → `slot-2` 予約キュー経由でステージ／Paper 26.2 実起動・2回連続ライブ PASS・ImageFrame `0.0.0.0:8517` 非公開実測確認・Fugu/Via エラー0 → SHA-256 完全復元 → リース解放 → `fugu-enchant-bridge` 単体テスト全 PASS → 独立パトロール4体 P0=0/P1=0 → 監査記録・計画 CLOSED → `main` 統合。
- **非ゴール**: 他分割（B-243c-1/3/4/5）、`stage-beta-26.2.ps1` や共通 B-243c スクリプトの編集、本番配備、通常時の Fugu 効率強化 AoE 仕様変更、追加34件、ユーザー実機目視の代替主張。

## 3. ユーザー合意済み仕様（Q1〜Q19 確定値）

### 3.1 ImageFrame（`distribution/configs/b243c/ImageFrame/`）
- **Q1 権限・透明額縁棲み分け**: 一般プレイヤー（LuckPerms `default` 権限シード `luckperms-default-permissions.txt` 同梱）に自分の静止画/GIF 作成・選択・オーバーレイ・複製・再生操作・マーカー・更新・改名・削除・取得・公開設定（15権限）を開放し、`admin*`/`purge*`/`giveinvisibleframe`/`reload` 等は OP 限定維持。`InvisibleFrame.MaxConversionsPerSplash: 0` で無効化し、透明額縁は `FuguQoL`（Shift+ハサミ・空枠自動可視復帰）へ一本化。
- **Q2 保有・サイズ上限**: `PlayerCreationLimit` は `default: 30` / `vip: 50` / `moderator: 100`（OP 無制限）、`Settings.MaxSize: 64` 枚、`Settings.MaxImageFileSize: 15728640`（15MB）、`Settings.MaxProcessingTime: 30` 秒。
- **Q3 アイテム消費**: `Settings.RequireEmptyMaps: false`（白紙の地図消費なし・無料）、`Settings.MapMarkerLimit: 20`。
- **Q4 URL 制限（SSRF/ローカルIP遮断）**: `Settings.RestrictImageUrl.Enabled: true`、JAR 既定 5 ドメインの `https://` のみ許可（`https://i.imgur.com`, `https://storage.googleapis.com`, `https://cdn.discordapp.com`, `https://media.discordapp.net`, `https://textures.minecraft.net` ※平文 `http://` は除外）。
- **Q5 Web 公開封鎖**: `UploadService.Enabled: false` かつ `UploadService.WebServer.Host: "127.0.0.1"`（`Port: 8517` 非バインドの二重封鎖）。
- **Q6 描画・キャッシュ**: `Settings.MapPacketSendingRateLimit: 30`（30 pkt/tick/人）、`Settings.CacheControlMode: "DYNAMIC"`、非同期処理維持（`HandleAnimatedMapsOnMainThread: false`, `SendAnimatedMapsOnMainThread: false`）。

### 3.2 InteractionVisualizer（`distribution/configs/b243c/InteractionVisualizer/config.yml`）
- **Q7 Fugu 干渉除外（10種 OFF・残り作業設備 ON）**:
  - `Enabled: false`: `Blocks.Campfire`, `Blocks.SoulCampfire`（`FuguCooking` 6大3D器具熱源）、`Blocks.Anvil`（`/forge` 3D鍛造）、`Blocks.JukeBox`（`FuguJukebox`）、`Blocks.Chest`, `Blocks.DoubleChest`, `Blocks.Barrel`, `Blocks.Hopper`（看板店・保護チェスト露出およびホッパー負荷防止）、`Entities.Item`（`magnetic` 飛翔演出重複防止）、`Entities.Villager`（3D商人競合防止）。
  - `Enabled: true`: 作業台・自動作業台・かまど・溶鉱炉・燻製器・醸造台・エンチャント台・石切台・鍛冶台・機織り機・製図台・砥石・ビーコン・コンジット・養蜂箱/巣・書見台・音符ブロック・旗・エンダーチェスト・シュルカーボックス・ディスペンサー・ドロッパー・スポナー。
- **Q8 表示半径・周期**: `TileEntityUpdate.CheckingRange: 1`（3×3チャンク）、全ブロックの `CheckingPeriod: 20` ticks（1.0秒）統一、`GarbageCollector.Period: 600`、`Settings.HideIfViewObstructed: false`。
- **Q9 個人トグル**: `Settings.DefaultDisableAll: false`（初期 ON ＋ 全員 `/iv toggle` で個人 ON/OFF 切替可）。

### 3.3 Veinminer + Veinminer_Enchantment（`distribution/configs/b243c/Veinminer/`）
- **Q10 発動方式**: `minEnchantLevel: 1`（専用エンチャ `veinminer_enchantment:veinminer` 必須）、`mustSneak: "ON"`（スニーク時のみ発動）、`permissionRestricted: false`、`client.allowClientGroups: false`、`enchantmentSettings.json` は `supportedItems: "#minecraft:enchantable/mining"`（ツルハシ・斧対応）、エンチャ台・村人取引・戦利品・金床（`anvilCost: 7`）すべて ON。
- **Q11 一括破壊上限**: `maxChain: 100` ブロック、`cooldown: 20` ticks（1.0秒）、`delay: 0`、`mergeItemDrops: true`（ドロップ合体 ON）。
- **Q12 耐久・満腹度消費＋拡張耐久対応**: `decreaseDurability: true`、`hungerPerBlock: 0.005`（バニラ相当）、`fugu-enchant-bridge` で 2048LV 拡張耐久ツールの残耐久誤判定停止を解消。
- **Q13 対象ブロックグループ**: `groups.json` に `Ores`（`#c:ores` 19種 × `#minecraft:pickaxes`）および `Logs`（`#minecraft:logs` × `#minecraft:axes`）の 2 グループを設定。
- **Q14 Fugu 競合ガード**: `VeinminerEvent` 連鎖ブロックでは効率強化 AoE の再連鎖とシルク宝箱ガチャ券抽選（起点 1 回のみ）を抑止し、`VeinminerDropEvent` に 2048LV 幸運（自然生成ブロックのみ）を反映、`FuguLife` / `Jobs` 報酬と `/forge` 共存を維持。

### 3.4 TreeRecovery（JAR `treerecovery-3.3.jar` ＋ `fugu-enchant-bridge` 連携）
- **Q15 樹皮復元ガード＋3秒後苗木自動再植**:
  1. 全 `STRIPPED_*` × 斧右クリック樹皮復元を採用。`fugu-enchant-bridge` 側で `HIGHEST` を含む全保護キャンセルおよび `BlockPlaceEvent` 保護判定を完全尊重し、2048LV 拡張耐久斧でも `ItemStack#damage(1, player)` 経由で正規減算して `setAmount(0)` 消滅バグを 100% 防止する。
  2. 葉（非 `persistent` 自然葉またはネザーウォートブロック）接続の自然木（非 `STRIPPED_*`・`PlacedBlockTracker` 未記録・保護未キャンセル）をサバイバル/アドベンチャーで斧伐採した際、有効土壌上の根元原木位置へ **3秒（60 ticks）後** に対応する苗木/むかご/キノコを自動再植する（単発伐採・Veinminer `Logs` 一括伐採の両対応）。

### 3.5 magnetic（`distribution/configs/b243c/magnetic/magnetic.json`）
- **Q16 発動条件**: `version: 6`、`config.conditionStatement: "ENCHANTMENT"`（専用エンチャ `magnetic:magnetic` 付与装備のみ自動回収）、`itemsAllowed: true`、`expAllowed: true`。
- **Q17 吸引速度・除外半径**: `animation.enabled: true`、`animation.blocksPerSecond: 16.0`、`animation.canOtherPlayersPickup: false`、`ignoredEntitiesRangeMin: 50.0`、`fullInventoryAlert` 有効（音・テキスト警告 ON）。
- **Q18 ボス除外**: `ignoreEntities` に大型ボス 4 種 `["minecraft:ender_dragon", "minecraft:wither", "minecraft:warden", "minecraft:elder_guardian"]` を設定。

### 3.6 配備範囲（Q19）
- `distribution/configs/b243c/` への設定シード一式配置 ＋ `fugu-enchant-bridge` への競合ガード・自動再植・単体テスト実装を行う（`stage-beta-26.2.ps1`・共通スクリプト・本番・`pins.json`・`artifacts.lock.json` 非接触）。

## 4. 手順
1. `feat/b243c-2-visual-mining` worktree 隔離 ＋ `fugu-coord lane-register -Modules distribution,docs,fugu-enchant-bridge -Batch B-243c-2` 登録、本計画書を `IN PROGRESS` 更新。
2. `opencode-go/muse-ember-1.1#max` 実装サブエージェント（ファイル非重複）へ設定シード作成と `fugu-enchant-bridge` 競合ガード・自動再植・単体テスト実装を委譲。
3. Gradle `:fugu-enchant-bridge:test` 単体テスト全実行 PASS ＆ JAR ビルド、`pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-2`、`verify-b243c-external-plugins-static.ps1 -Split B-243c-2` PASS。
4. `slot-2` 予約リース下でビルド済み `FuguEnchantBridge.jar` を反映のうえ、`verify-b243c-external-plugins.ps1 -Slot slot-2 -Split B-243c-2 -EvidenceDir "docs\audits\2026-12-20-b243c-2-evidence"` を実行（外部ポート監視で `8517` 非公開も同時実測）→ ライブ2回連続 PASS・SHA-256 完全復元 PASS・リース解放確認。
5. 独立パトロール4体（Read-Only：`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）で P0=0 / P1=0 合格。
6. 監査記録 `docs/audits/2026-12-20-B-243c-2-verification.md` 作成、本計画書を `CLOSED PASS` 化 → コミット → `merge` リース＆`check-main-clean` → `main` 統合 → リース解放・`lane-done`・worktree 片付け。

## 5. 完了条件
- [x] `distribution/configs/b243c/` に B-243c-2 対象設定テンプレート一式が合意値どおり配置されている
- [x] `:fugu-enchant-bridge:test` 単体テスト全 PASS（39スイート292件、うち新規 `ExternalMiningVisualCompatTest` 29件 PASS）
- [x] `-Split B-243c-2` ピン6/6・静的検証 PASS（依存不足0・衝突0）および自己テスト 68/68 PASS
- [x] ライブ検証 2 回連続 PASS（6プラグイン＋設定シード8ファイル＋更新後 `FuguEnchantBridge`＋Fugu 回帰、ImageFrame `8517` 非公開 `observedOpen=false`、Fugu/Via エラー0）
- [x] スロット SHA-256 復元（421/421・`extraFiles=0`・外部台帳一致）・リース解放（`lease-057cbbdb4ecb`）
- [x] 独立パトロール4体 P0=0/P1=0（`ses_d6ed5ce52ffeY90ND7e1bghV7K` / `ses_d6ed5ce4dffeTI1gZuQ8jhZ6Z4` / `ses_d6ed5ce4cffebKQE4yaVy9fqy6` / `ses_d6ed5ce20ffec6rQlexkDiQ4Hc`）
- [x] 監査記録（`docs/audits/2026-12-20-B-243c-2-verification.md`）・計画 CLOSED・`main` 統合・片付け
- **未検証明記**: 各プラグインの実クライアント画面上の見た目・手触り最終確認（ユーザー担当）、本番配備

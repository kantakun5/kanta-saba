# B-130 P5 検証台帳（CLOSED）

- 実施日: 2026-11-30
- 対象ワークツリー: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`
- 親計画書: [B-130-MODULAR-RAID.md](../batches/B-130-MODULAR-RAID.md)
- 設計メモ: [B-130-P5-DESIGN.md](../batches/B-130-P5-DESIGN.md)
- 建築・戦利品・モブカタログ: [B-130-P5-CATALOG.md](../batches/B-130-P5-CATALOG.md)（Kimi K3.1 Pro デザイン）
- パトロール監査: [B-130-P5-PATROL.md](B-130-P5-PATROL.md)（Kimi K3.1 Pro 単独セッション Round 1〜3）
- 最終判定: **CLOSED（自動検証 2 連続 PASS・人間の実クライアント目視確認は未実施）**

---

## 1. 独立パトロール結果

| Round | 担当 | 判定 | 内容 |
|---|---|---|---|
| Round 1（実装前設計監査） | Kimi K3.1 Pro | P0=6 / P1=10 / P2=7（23 件） | `B-130-P5-DESIGN.md` v2 へ全 23 件反映 |
| Round 2（実装後コード＆テスト監査） | Kimi K3.1 Pro | P0=2 / P1=3 / P2=2（16 CLOSED / 7 OPEN、NO-GO） | P0-05（地上 `self_drop` 回収優先）・P0-06（非アクティブ `/raid test` CHEST/ItemSpawn/Pickup 流出遮断）・P1-05/06/08・P2-01/04 を検出 |
| Round 3（最終再監査） | Kimi K3.1 Pro | **P0 = 0 / P1 = 0 / P2 = 0（全 23/23 CLOSED、新規 0 件、GO）** | 7 件全修正と 9 本の退行テストを実コードで裏付け |

---

## 2. 公式 Gradle ビルド＆単体テスト

- ログ（UTF-8）: [b130-p5-gradle-test.log](b130-p5-gradle-test.log)
- 実行コマンド: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-raid:test :fugu-raid:jar --rerun-tasks --no-daemon --console=plain`
- 結果: **BUILD SUCCESSFUL — 24 スイート / 305 / 305 PASS（failures=0, errors=0, skipped=0）**
- 主な網羅範囲:
  - 厳密 36 テンプレート（`FACILITY` 12 + `ARCHIVE` 12 + `VAULT_FORGE` 12、重複 ID 0）× W=8..25 × D=8..25 × 全 16 接続 = **186,624 室**＋長尺スタブ **36,864 室** の幾何・通行・チェスト直上 AIR・モブ安全・六面封鎖アサーション
  - 4 ティア換金戦利品表（weight 129/107/87/76、解析期待値 T1=827.888372 / T2=1717.396262 / T3=3908.103448 / T4=11505.263158）＋11 モブドロップ決定論
  - `RaidLootTag.clearToVanilla()` の全 50 換金品＋11 モブドロップ `isSimilar(new ItemStack(type)) == true` と自前カスタム装備 meta 保護
  - `PaperRaidBlockApplier` のメインスレッド `BlockData` preflight fail-closed・厳密 `equals` スキップ・全中身持ち TileEntity 事前クリア
  - `RaidSessionGuardListener` の 27+ 種装飾プロップ遮断（main/offhand/物理/ホッパー/エンティティ）および非アクティブ時 `/raid test` CHEST/ItemSpawn/Pickup 流出 0
  - `RaidMobService` 全 11 アーキタイプ・`SpawnReason.CUSTOM`・友好射撃/日光燃焼/着弾矢除去・安全地帯侵入戻し・厳格所有掃除（sentinel/防具立て/未回収 `self_drop` 保護）
  - `RaidSelfDropRecoveryP5Test`（地上 `self_drop` の抽出/死亡/時間切れ/退出/切断/shutdown 回収と失敗時生存）
  - per-tick `p50TickMs`/`p95TickMs`/`maxTickMs`/`overBudgetTicks` と実チェスト按分 `expectedLootValue`

---

## 3. 検証サーバー `26.2` 配備記録

- ビルド成果物: `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-raid\libs\FuguRaid-0.1.0-RAID.jar`
- 配備先: `C:\Users\12100f\Desktop\26.2\plugins\FuguRaid.jar`
- SHA-256（ビルド元 / 配備先一致）: `66BE50D150A93F4F1338937B57E6AA1DBFC971B4823918AAB1922A8AD642409F`
- バックアップ: `C:\Users\12100f\Desktop\26.2\plugin-backups\FuguRaid-before-b130-p5.jar`（SHA-256: `FD338886C604F5BB06DDD82DBFBE177CEB440D56A2CD3992A812C58A432FCC18`）
- 設定反映: `C:\Users\12100f\Desktop\26.2\plugins\FuguRaid\config.yml` へ `raid.loot.*`（`custom-treasure: true`, `rolls-multiplier: 1.0`）および `raid.mobs.*`（`enabled: true`, `spawn-in-test: false`, `max-per-floor: 12`）を追記。

---

## 4. ライブ検証 2 回連続 PASS（`raidmap-p5-content`）

| 回数 | レポート JSON | 結果 | 所要時間 | ビルド＆性能実測 | `/shop sell` 実換金 | 掃除・エラー |
|---|---|---|---|---|---|---|
| 1 回目 | `distribution/spikes/evidence/live-test/20261130-100036-raidmap-p5-content.json` | **PASS (10/10)** | 143.3s | `templates=24/36 mobs=36/36 edits=384552 synthMs=18..27 p50TickMs=3.00 p95TickMs=4.04 expectedLootValue=41069.49` | `diamond x2` → `+600.00`（`137415.26 -> 138015.26`） | `mobs=0 lootItems=0 arrows=0` / `fuguOrViaErrorCount=0` |
| 2 回目 | `distribution/spikes/evidence/live-test/20261130-100422-raidmap-p5-content.json` | **PASS (10/10)** | 141.5s | `templates=24/36 mobs=36/36 edits=384552 synthMs=10..26 batchMs=23 maxTickMs=3.00 overBudgetTicks=0 expectedLootValue=41069.49` | `diamond x2` → `+600.00`（`138020.20 -> 138620.20`） | `mobs=0 lootItems=0 arrows=0` / `fuguOrViaErrorCount=0` |

- 実確認された 3 階層テーマ＆実 `BlockData` 内装（Paper 26.2-87 実機）:
  - 1F `FACILITY` (`FACILITY_LOOT_STORAGE`): `barrel`, `iron_chain`, `#minecraft:stairs`
  - 2F `ARCHIVE` (`ARCHIVE_LOOT_RELIC_CABINET`): `iron_bars`, `iron_chain`
  - 3F `VAULT_FORGE` (`VAULT_FORGE_LOOT_DEEPCORE_GUARD` + `ELITE_FORGE_CHAMPION`): `blast_furnace`, `iron_chain`
- モブ討伐ドロップ: `ARCHIVE_HUSK` 討伐で `minecraft:gold_ingot x1` が現行 `runId` の `fugu_raid:raid_loot` タグ付き（`orphan=false`）で生成。
- カスタム換金チェスト: 3F `TIER_4_ELITE_VAULT`（`LootTable` なし）から取得 → `LODESTONE` 5 秒抽出 → PDC 完全剥離 → 実 `/shop sell` で即時換金＆残高加算を確認。
- 両回とも `properties` / `ops.json` SHA-256 完全一致、`ViaVersion`/`ViaBackwards` 後片付け完了、唯一の `newErrorLines` 1 件は検証環境既知の `[FuguProposalBridge] DEVELOPMENT shared secret`（`fuguOrVia: false`）。

### 保存スクリーンショット（2 回目 PASS 分: `docs/audits/b130-p5-shots/`）

| ファイル | サイズ | 内容 |
|---|---:|---|
| [01-floor1-facility.png](b130-p5-shots/01-floor1-facility.png) | 59,091 B | 1F `FACILITY` 部屋内装 |
| [02-floor2-archive.png](b130-p5-shots/02-floor2-archive.png) | 337,982 B | 2F `ARCHIVE` 部屋内装 |
| [03-floor3-vault-forge.png](b130-p5-shots/03-floor3-vault-forge.png) | 326,054 B | 3F `VAULT_FORGE` 部屋内装 |
| [04-raid-mob-room.png](b130-p5-shots/04-raid-mob-room.png) | 362,527 B | レイドモブ配置部屋 |
| [05-treasure-chest.png](b130-p5-shots/05-treasure-chest.png) | 200,103 B | 3F エリート金庫 換金チェスト |

---

## 5. 非接触・未実施事項の明記

- **非接触確認**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、playit、秘密ファイル、プレイヤー DB、`bags.yml`、`docs/design/`、他プラグイン（`fugu-server-shop` / `fugu-villager-bridge` / `fugu-mob-bridge` / `fugu-bags` / `fugu-auction` / `fugu-player-ux` / `fugu-core`）はいずれも一切変更なし。UAC 昇格操作 0。
- **未実施（ユーザーへ引き継ぎ）**: **人間の実クライアントによる目視確認（P2〜P5 の建築美観・照明・戦闘体感・操作感）は未実施**。自動ボット検証（2 連続 PASS＋スクショ保存）まで完了。

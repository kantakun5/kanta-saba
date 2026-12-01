# B-130 P4 検証台帳（レイドループ・2箇所抽出・死亡/時間切れ精算・Bags/Auction/DeathKeep 接続）

実施日: 2026-11-29〜2026-11-30  
対象: `fugu-raid`（B-130 P4）  
設計メモ: [B-130-P4-DESIGN.md](../batches/B-130-P4-DESIGN.md)（v5）  
パトロール記録: [B-130-P4-PATROL.md](B-130-P4-PATROL.md)（Round 1〜6＋追補）  
判定: **CLOSED（自動検証 2 回連続 PASS・本番未変更）**

> 注: 本検証は `live-test.ps1`（SwiftShader WebGL 撮影＋mineflayer＋RCON）による自動検証です。**人間の実クライアント目視確認（2F 緑マーカー／3F 抽出室の見た目・ActionBar/BossBar 視認性）は未実施**です。

---

## 1. 独立パトロール・ビルド・単体テスト

| 項目 | 結果 | 証跡 |
|---|---|---|
| 独立パトロール（Kimi K3.1 Pro） | Round 6＋実機追補 **P0 = 0 / P1 = 0 / P2 = 1**（P0 累計 13 件・P1 累計 9 件を全件解消） | [B-130-P4-PATROL.md](B-130-P4-PATROL.md) |
| 公式 Gradle 単体テスト `:fugu-raid:test` | **257 / 257 PASS**（失敗 0 / エラー 0 / スキップ 0、既存 P1〜P3 128 件＋P4 追加 129 件） | [b130-p4-gradle-test.log](b130-p4-gradle-test.log) |
| ビルド JAR `:fugu-raid:jar` | `FuguRaid-0.1.0-RAID.jar` 正常ビルド・検証反映済み | SHA-256 `FD338886C604F5BB06DDD82DBFBE177CEB440D56A2CD3992A812C58A432FCC18` |
| 検証サーバー配置 | `C:\Users\12100f\Desktop\26.2\plugins\FuguRaid.jar` へ配置（旧 JAR は `plugin-backups\FuguRaid-before-b130-p4.jar` へ退避、`config.yml` へ `raid.run.*` 7 キー反映） | コピー元・先 SHA-256 一致確認済み |

### 実機テストで発見・修正した Paper 26.2 固有バグ

- 初回実機検証で、再生成時に開封済み旧チェストへ `block.setType(AIR, false)` を呼ぶと Paper 26.2 の `Containers.dropContentsOnDestroy` により旧戦利品が床へドロップされる挙動を検出。
- `PaperRaidBlockApplier.applyBlock` でコンテナ系のみ置換前に `getState(false)` で `getBlockInventory().clear()` を実行する根本修正と、`RaidWorldService` の `READY` 遷移直前 `purgeRaidItemEntities()` 多層防御・単体テスト 2 件を追加し、Kimi 追補監査（P0/P1=0）・Gradle 257/257 PASS 後に再配置して完全解消を確認。

---

## 2. 実機ライブ検証（`raidmap-p4-loop`・2 回連続 PASS）

| 回 | 証跡 JSON | 結果 | ステップ | `fuguOrViaErrorCount` | 所要時間 | 主な実測値 |
|---|---|---|---|---|---|---|
| 1 回目 | `distribution/spikes/evidence/live-test/20261129-235458-raidmap-p4-loop.json` | **PASS** | 15 / 15 | **0** | 214.1s | 2F 予備抽出 `kept=2`、死亡 `lost=2`（消滅呪いヘルメット無傷・DeathKeep escrow 0）、時間切れ `5→kept=2/lost=3`、抽出後 `/bag` 2 回開閉＋`/auction` 再開 |
| 2 回目 | `distribution/spikes/evidence/live-test/20261129-235903-raidmap-p4-loop.json` | **PASS** | 15 / 15 | **0**（`newErrorCount=0`） | 214.3s | 同全項目再現（`run1`: 26 ticks `avgTickMs=2.72ms`、`run2`: 25 ticks `avgTickMs=2.71ms`、`run3`: 23 ticks `avgTickMs=2.99ms`、`extracts=2`） |

### 確認した 15 ステップ内訳（2 回連続完全一致）

1. 自前装備（`diamond_sword`×1、`cooked_beef`×8、**消滅呪い付き `iron_helmet`×1**）＋実 FuguBag（`/bag give fugubot1 common`）準備、Paper 26.2 `PublicBukkitValues` PDC セレクタ自己テスト PASS。
2. `/raid start 12345` → `state=READY`、`run=ACTIVE`、`extracts=2`、`remainingSec` が `1200 → 1193` へ単調減少。
3. `/raid map` → 最上階 `primary`（3F `574,64,87`）＋2F `secondary`（`293,64,87`）＋チェスト 10 個を検証。
4. `ACTIVE` 中の `/raid rebuild 99999` および二重 `/raid start 99999` が明示拒否され、`runId`・`seed=12345` が破壊されないこと。
5. レイド中の `/bag`・`/fugubags:bag`・`/auction sell 100` がすべて Allowlist 遮断（`レイド中はそのコマンドを使用できません。`）されること。
6. 1F 戦利品チェスト（`57,64,9`、`simple_dungeon`）から 2 個取得し、`fugu_raid:raid_loot=1b` と `fugu_raid:raid_run_id` の両方付与を確認（自前装備 4 種はすべて `tag=N`）。
7. 2F 予備抽出点（`secondary`）で 5 秒待機 → 自動抽出（`Raid P4 extract ... point=secondary lootItems=2`）、通常ワールド元座標（`home distance=0.0`）へ帰還、自前装備＋消滅呪いヘルメット＋FuguBag 維持、戦利品 2 個保持かつ PDC タグ完全除去を確認。
8. 通常ワールド帰還後に `/bag` GUI を **2 回連続開閉**（`Lock.OPEN` リークゼロ）＋空手で `/auction sell 100` が通常応答することを確認。
9. 抽出完了後のランが自動で `run=IDLE` / `runId=none` / `participants=0` へ復帰することを確認。
10. 2 回目ラン（`/raid start 12346`）でチェストから 2 個取得・PDC タグ付与を確認。
11. `RCON kill fugubot1` → `PlayerDeathEvent` LOW キャンセルで即座に `Raid P4 death ... lostItems=2` ＆通常ワールド帰還（`home distance=0.0`）、戦利品 100% 消滅、自前装備＋FuguBag＋**消滅呪い付き `iron_helmet`（`vanishing_curse` 残存確認）** 100% 保護、`/deathkeep` で「未処理の死亡 escrow がありません」を確認。
12. 死亡後のランが自動で `run=IDLE` へ復帰することを確認。
13. 3 回目ラン（`/raid start 12347`）でチェストから 5 個（`coal:1, bone:1, string:1, string:2`）取得・PDC タグ付与を確認。
14. 3F `primary` 抽出室付近（半径外）で撮影後、OP `/raid end` で時間切れ精算 → `Raid P4 timeout ... keptItems=2 lostItems=3`（`floor(5 * 0.5) = 2`）、通常ワールド帰還、自前装備＋消滅呪いヘルメット＋FuguBag 100% 保護、PDC タグ完全除去、`run=IDLE` を確認。
15. インベントリ初期化・通常ワールド帰還・`deop` 後始末、`propertiesByteMatch=true` / `opsJsonMatch=true` / `viaJarsRemoved=true`、`26.2/plugins/FuguRaid/pending-recoveries.yml` 残留なし。

---

## 3. スクリーンショット証拠（2 回目 PASS 分を保存）

| ファイル | サイズ | SwiftShader 描画確認 | 撮影場面 |
|---|---|---|---|
| [01-01-raid-loot.png](b130-p4-shots/01-01-raid-loot.png) | 176,012 bytes | 2170ms, `terrain colors=20`, `shotErrors=[]` | ラン #1 1F 戦利品チェスト取得直後 |
| [02-02-secondary-extract.png](b130-p4-shots/02-02-secondary-extract.png) | 304,675 bytes | 385ms, `terrain colors=35`, `shotErrors=[]` | ラン #1 2F 予備抽出室（エメラルド＋ロードストーン、半径外） |
| [03-03-before-death.png](b130-p4-shots/03-03-before-death.png) | 165,146 bytes | 368ms, `terrain colors=20`, `shotErrors=[]` | ラン #2 死亡テスト前の戦利品取得後 |
| [04-04-primary-extract.png](b130-p4-shots/04-04-primary-extract.png) | 291,695 bytes | 398ms, `terrain colors=31`, `shotErrors=[]` | ラン #3 最上階 3F 本抽出室（シーランタン＋ロードストーン、半径外） |

---

## 4. 安全制約チェック

- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`: **未接触**
- 秘密ファイル（`*.secret` / `secrets/` / `ai-worker/`）・playit・プレイヤー DB・`bags.yml`・デザイン領域: **未接触**
- UAC 昇格操作: **0 回**
- 使用ボット: `fugubot1` のみ
- 残件（任意・P5 以降）: 人間の実クライアント目視確認、および Kimi P2 指摘（実 Bukkit / 実 Core を通した故障注入結合テストの追加）

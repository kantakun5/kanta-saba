# B-130 P2 検証結果・証拠台帳

実施日: 2026-11-29（JST）  
対象: `fugu-raid` (`FuguRaid-0.1.0-RAID.jar`)  
検証環境: `C:\Users\12100f\Desktop\26.2`（Paper 26.2-87 / ポート 1123 / JDK 25）  
設計メモ: [B-130-P2-DESIGN.md](../batches/B-130-P2-DESIGN.md)  
パトロール記録: [B-130-P2-PATROL.md](B-130-P2-PATROL.md)（Round 4 判定: **P0: 0 / P1: 0 / P2: 0**）  
最終判定: **検証済み（合格）**

---

## 1. 成果物・安全境界の確認

| 項目 | 結果 |
|---|---|
| ビルド済み JAR | `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-raid\libs\FuguRaid-0.1.0-RAID.jar` |
| 検証サーバー配置先 | `C:\Users\12100f\Desktop\26.2\plugins\FuguRaid.jar` |
| JAR SHA-256（両者一致） | `7C693F06BFBF29F041CFC7DA1B050F985FDD52E338723ECADF3ED2A8A5715515` |
| 旧 JAR 退避 | `C:\Users\12100f\Desktop\26.2\plugin-backups\FuguRaid-before-b130-p2.jar` |
| 本番 `26.2 - コピー` | **未変更** |
| 秘密ファイル・プレイヤー DB・`bags.yml` | **未接触・未変更** |
| UAC（管理者昇格）操作 | **0 回（使用せず）** |
| 独立検証 | 実装: Gemini 4 Hydrogen / DeepSeek V4.1 Flash 1017、監査＋Gradle: Kimi K3.1 Pro、実機2回連続検証＋最終受入: 指揮官（Gemini 4 Neon） |

---

## 2. Gradle ビルド・単体テスト結果（77 / 77 PASS）

- 実行日時: 2026-11-29 16:37 JST（Kimi パトロール実行）
- コマンド: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`, `.\gradlew.bat :fugu-raid:test :fugu-raid:jar --no-daemon --console=plain`
- 結果: **BUILD SUCCESSFUL in 24s**（77 tests, 0 failures, 0 errors, 0 skipped）
- 全文ログ: [b130-p2-gradle-test.log](b130-p2-gradle-test.log)

| テストスイート | 件数 | 失敗 | エラー | スキップ | 時間 |
|---|---:|---:|---:|---:|---:|
| `dev.fugu.raid.RaidLayoutGeneratorTest` | 4 | 0 | 0 | 0 | 0.003s |
| `dev.fugu.raid.RaidModuleSynthesizerTest` | 11 | 0 | 0 | 0 | 0.192s |
| `dev.fugu.raid.RaidBlockBatcherTest` | 12 | 0 | 0 | 0 | 0.085s |
| `dev.fugu.raid.RaidBuildMetricsTest` | 16 | 0 | 0 | 0 | 0.008s |
| `dev.fugu.raid.RaidBuildLifecycleAndCommandTest` | 34 | 0 | 0 | 0 | 0.020s |
| **合計** | **77** | **0** | **0** | **0** | **0.308s** |

---

## 3. 実機ライブ検証（`raidmap-p2-batch` 2 回連続 PASS）

コマンド: `powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Scenario raidmap-p2-batch`

### 3.1 2 回連続の総合結果

| 回 | 実施日時（JST） | 結果 | ステップ | Fugu/Via エラー | 設定/ops 復元 | 証拠 JSON |
|---|---|---|---|---:|---|---|
| **1 回目** | 2026-11-29 17:43:58〜17:44:25 | **PASS (exit 0)** | 10 / 10 | 0 | 一致・Via削除済 | `distribution/spikes/evidence/live-test/20261129-174346-raidmap-p2-batch.json` |
| **2 回目** | 2026-11-29 17:45:01〜17:45:28 | **PASS (exit 0)** | 10 / 10 | 0 | 一致・Via削除済 | `distribution/spikes/evidence/live-test/20261129-174448-raidmap-p2-batch.json` |

※ Paper 起動ログで `FuguRaid enabled (P2 async/batch, world=fugu_raid, grid=3x4, module=16x16x4, workers=4, budgetMs=3.0, maxBlocksPerTick=4096)` を確認。`newErrorLines` 1件は既存の検証環境警告（`FuguProposalBridge` の開発用シークレット警告、`fuguOrVia: false`）のみで、`FuguRaid` / `Via` 起因のエラーは 0 件。

### 3.2 全 10 ステップ検証結果（2 回とも全 PASS）

1. `join bot`: `fugubot1` 参加
2. `enter P2 async layout`: `/raid test 12345` → 待機通知「`レイドを生成中です…完了後に自動で移動します。`」受信 → 再コマンドなしで「`レイドP2へ移動しました。seed=12345 modules=12`」へ自動転送＋指標ログ確認
3. `check status and metrics`: `/raid status`（`state=READY`, `built=true`, `buildingSeed=none`, `seed=12345`, `modules=12`, `budgetMs=3.00`, `workers=4`, `ticks>=1`, `overBudgetTicks` 数値）および `/raid metrics` 確認
4. `outer margins cleared`: 外周・上下マージン 4 座標（`(-4,63,8)`, `(-1,65,8)`, `(8,59,8)`, `(8,72,8)`）が `minecraft:air`
5. `reject invalid seed`: `/raid test abc` → 「`seedは数字で指定`」で拒否、直後の `status` も `seed=12345 state=READY` のまま再生成されない
6. `map and screenshots`: `/raid map` で 12 セル＋チェスト 2 箇所（`36,64,4` / `44,64,12`）確認、入口・出口・戦利品チェスト（葉パス `LootTable` 確認）の 3 枚撮影
7. `same-seed rebuild re-initialises chest`: 外周・上下マージン 4 座標へ実ブロック（gold/iron/emerald/diamond）＋入口内部へ gold_block 設置確認＋既存チェストの `LootTable` 削除＆`minecraft:dirt` 投入確認 → 在場中のまま `/raid rebuild 12345` → 5 マーカーすべて `minecraft:air` へクリア・チェストの `LootTable` 復元＆`minecraft:dirt` 消去・ボットの入口自動帰還（距離 1.0）を確認
8. `async rebuild with different seed`: 在場中のまま `/raid rebuild 54321` → `seed=54321` 完了・新チェスト `20,64,4` の `LootTable` 確認・4 枚目スクショ撮影
9. `leave raid`: `/raid leave` で元位置へ帰還（距離 `0.0`）
10. `cleanup`: `fugubot1` の `deop` 完了

### 3.3 実測パフォーマンス指標（Paper 26.2 実機ログ）

| 回 / 世代 | seed | workers | worldPrepareMs | layoutMs | synthMs | batchMs | totalMs | ticks | maxTickMs | avgTickMs | budgetMs | overBudgetTicks | edits | changed | skipped | chests |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1回目 gen=1 | 12345 | 4 | 122 | 1 | 6 | 22 | 878 | 15 | 4.92 | 1.49 | 3.00 | 1 | 58,254 | 7 | 58,247 | 2 |
| 1回目 gen=2（同seed再生成） | 12345 | 4 | 0 | 0 | 1 | 6 | 753 | 15 | 3.35 | 0.46 | 3.00 | 1 | 58,254 | 7 | 58,247 | 2 |
| 1回目 gen=3（別seed再生成） | 54321 | 4 | 0 | 0 | 1 | 21 | 760 | 15 | 15.06 | 1.41 | 3.00 | 1 | 58,254 | 110 | 58,144 | 2 |
| 2回目 gen=1 | 12345 | 4 | 116 | 1 | 7 | 26 | 921 | 16 | 5.85 | 1.69 | 3.00 | 2 | 58,254 | 110 | 58,144 | 2 |
| 2回目 gen=2（同seed再生成） | 12345 | 4 | 0 | 0 | 1 | 6 | 724 | 15 | 1.92 | 0.42 | 3.00 | 0 | 58,254 | 7 | 58,247 | 2 |
| 2回目 gen=3（別seed再生成） | 54321 | 4 | 0 | 0 | 1 | 9 | 726 | 15 | 4.26 | 0.63 | 3.00 | 1 | 58,254 | 110 | 58,144 | 2 |

- 並列合成 `synthMs` は **1〜7ms**（4 ワーカー）、メインスレッド平均占有 `avgTickMs` は **0.42〜1.69ms/tick**（予算 3.00ms 以内）、総生成時間は **0.72〜0.92秒**。
- 15〜16 tick に分割配置され、単一操作・JIT ウォームアップによる一時超過も `overBudgetTicks` と `maxTickMs` として正確に可視化されている。

---

## 4. スクリーンショット証拠（2 回目 PASS 回を同ディレクトリ配下へ保存）

保管先: `docs/audits/b130-p2-shots/`（原本: `distribution/spikes/evidence/live-test/20261129-174448-raidmap-p2-batch-shots/`、1 回目原本: `20261129-174346-raidmap-p2-batch-shots/`）。撮影エラー `shotErrors: []`（0 件）。

| # | 手順ステップ | 撮影日時（JST） | 保存ファイル | サイズ | 描画確認（SwiftShader レンダラ） |
|---|---|---|---|---:|---|
| 1 | Step 6 入口（seed=12345） | 2026-11-29 17:45:13 | [01-entrance.png](b130-p2-shots/01-entrance.png) | 161,288 B | `terrain colors=26` / 座標 `(8.5, 64.0, 8.5)` |
| 2 | Step 6 出口（seed=12345） | 2026-11-29 17:45:14 | [02-exit.png](b130-p2-shots/02-exit.png) | 174,832 B | `terrain colors=21` / 座標 `(40.5, 65.0, 54.5)` |
| 3 | Step 6 戦利品チェスト（seed=12345） | 2026-11-29 17:45:15 | [03-loot.png](b130-p2-shots/03-loot.png) | 176,815 B | `terrain colors=34` / チェスト `(36, 64, 4)` 前 |
| 4 | Step 8 別シード再生成チェスト（seed=54321） | 2026-11-29 17:45:26 | [04-rebuilt-loot.png](b130-p2-shots/04-rebuilt-loot.png) | 153,636 B | `terrain colors=22` / チェスト `(20, 64, 4)` 前 |

※ 注記: 実クライアント（Fabric Companion 導入）での人間による目視確認は未実施（ボット視点 PNG による自動検証済み）。

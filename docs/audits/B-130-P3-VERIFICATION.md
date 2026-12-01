# B-130 P3 検証結果・証拠台帳

実施日: 2026-11-29（JST）  
対象: `fugu-raid` (`FuguRaid-0.1.0-RAID.jar`)  
検証環境: `C:\Users\12100f\Desktop\26.2`（Paper 26.2-87 / ポート 1123 / JDK 25）  
設計メモ: [B-130-P3-DESIGN.md](../batches/B-130-P3-DESIGN.md)  
パトロール記録: [B-130-P3-PATROL.md](B-130-P3-PATROL.md)（Round 2 判定: **P0: 0 / P1: 0 / P2: 1**）  
最終判定: **検証済み（合格）**

---

## 1. 成果物・安全境界の確認

| 項目 | 結果 |
|---|---|
| ビルド済み JAR | `C:\Users\12100f\AppData\Local\Temp\fugu-build\fugu-raid\libs\FuguRaid-0.1.0-RAID.jar` |
| 検証サーバー配置先 | `C:\Users\12100f\Desktop\26.2\plugins\FuguRaid.jar` |
| JAR SHA-256（両者一致） | `20B399C6F377AFBAF73A5CBD39ABE8A7F0182E0809EE95922049018470BF2375` |
| 旧 JAR 退避 | `C:\Users\12100f\Desktop\26.2\plugin-backups\FuguRaid-before-b130-p3.jar` |
| 検証 config 更新 | `26.2\plugins\FuguRaid\config.yml` に `floors: 3`, `floor-separation-x: 256`, `min-size: 8`, `max-size: 25` を追記（既存キー保持） |
| 本番 `26.2 - コピー` | **未変更** |
| 秘密ファイル・プレイヤー DB・`bags.yml` | **未接触・未変更** |
| UAC（管理者昇格）操作 | **0 回（使用せず）** |
| 独立検証 | 実装: Gemini 4 Hydrogen / DeepSeek V4.1 Flash 1017、監査＋Gradle＋検証配置: Kimi K3.1 Pro、実機2回連続検証＋最終受入: 指揮官（Gemini 4 Neon） |

---

## 2. Gradle ビルド・単体テスト結果（128 / 128 PASS）

- 実行日時: 2026-11-29 18:38 JST（Kimi パトロール実行）
- コマンド: `JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`, `.\gradlew.bat :fugu-raid:test :fugu-raid:jar --no-daemon --console=plain`
- 結果: **BUILD SUCCESSFUL**（128 tests, 0 failures, 0 errors, 0 skipped）
- 全文ログ: [b130-p3-gradle-test.log](b130-p3-gradle-test.log)

| テストスイート | 件数 | 失敗 | エラー | スキップ | 時間 |
|---|---:|---:|---:|---:|---:|
| `dev.fugu.raid.RaidLayoutGeneratorTest` | 15 | 0 | 0 | 0 | 0.029s |
| `dev.fugu.raid.RaidModuleSynthesizerTest` | 21 | 0 | 0 | 0 | 0.541s |
| `dev.fugu.raid.RaidBlockBatcherTest` | 20 | 0 | 0 | 0 | 0.088s |
| `dev.fugu.raid.RaidBuildMetricsTest` | 20 | 0 | 0 | 0 | 0.007s |
| `dev.fugu.raid.RaidBuildLifecycleAndCommandTest` | 37 | 0 | 0 | 0 | 0.022s |
| `dev.fugu.raid.RaidCoordinatesAndElevatorTest` | 15 | 0 | 0 | 0 | 0.010s |
| **合計** | **128** | **0** | **0** | **0** | **0.697s** |

---

## 3. 実機ライブ検証（`raidmap-p3-multifloor` 2 回連続 PASS）

コマンド: `powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Scenario raidmap-p3-multifloor`

### 3.1 2 回連続の総合結果

| 回 | 実施日時（JST） | 結果 | ステップ | Fugu/Via エラー | 設定/ops 復元 | 証拠 JSON |
|---|---|---|---|---:|---|---|
| **1 回目** | 2026-11-29 18:41:20〜18:42:19 | **PASS (exit 0)** | 13 / 13 | 0 | 一致・Via削除済 | `distribution/spikes/evidence/live-test/20261129-184108-raidmap-p3-multifloor.json` |
| **2 回目** | 2026-11-29 18:42:50〜18:43:48 | **PASS (exit 0)** | 13 / 13 | 0 | 一致・Via削除済 | `distribution/spikes/evidence/live-test/20261129-184238-raidmap-p3-multifloor.json` |

※ `newErrorLines` 1件は既存の検証環境警告（`FuguProposalBridge` の開発用シークレット警告、`fuguOrVia: false`）のみで、`FuguRaid` / `Via` 起因のエラーは 0 件。

### 3.2 全 13 ステップ検証結果（2 回とも全 PASS）

1. `join bot`: `fugubot1` 参加
2. `enter P3 multifloor layout`: `/raid test 12345` → 待機通知「`レイドを生成中です…完了後に自動で移動します。`」→ 自動転送「`レイドP3へ移動しました。seed=12345 floors=3 modules=36`」＋`Raid P3 built` ログ検証
3. `check status, metrics and variable map`: `floors=3`, `modules=36`, `chests=10`, `elevators=3`, `sizeRange=8-25`, `floorSepX=256`。`/raid map` で各階 12 セル（計 36 セル）、**27 種類の異なる部屋サイズ（`8x8`〜`22x25`）**、エレベーター 3 箇所（`12,64,37` / `268,64,37` / `524,64,37`）を確認
4. `map floor filter (1-based) and invalid floor rejection`: `/raid map 1` が `floor=0` の 12 セル・昇降 1 件のみ返し、`/raid map 99`・`/raid map abc` は「`階層は 1〜3 の数字で指定`」で拒否
5. `reject invalid seed`: `/raid test abc` を「`seedは数字で指定`」で拒否、状態維持
6. `1F entrance and 1F elevator, downward refused`: 1F 入口（`x=12.5`）撮影 → 1F センサー `(12,64,37)` 撮影 → 1F しゃがみ下方向拒否（`moved=0.0`）
7. `elevator up 1F -> 2F -> 3F, top floor upward refused`: 1F ジャンプ → **2F (`x=268.5`)** 撮影 → 2F ジャンプ → **3F (`x=524.5`)** → 3F ジャンプ上方向拒否（`moved=0.0`）
8. `elevator down 3F -> 2F -> 1F`: 3F しゃがみ → **2F (`x=268.5`)** → 2F しゃがみ → **1F (`x=12.5`)**
9. `3F exit and loot chest`: 3F 出口 `(574, 87)` の `LODESTONE` 確認・撮影、戦利品チェスト `(57, 64, 9)` の葉パス `LootTable` 確認・撮影
10. `same-seed rebuild clears multi-floor markers and resets chest`: 1F `(-4,63,8)` gold・2F `(252,63,8)` iron・3F `(520,72,8)` diamond の 3 階層マーカー設置確認＋既存チェストの `LootTable` 削除＆`minecraft:dirt` 投入確認 → 在場中のまま `/raid rebuild 12345` → 3 マーカー全 `air`・チェスト `LootTable` 復元＆`dirt` 消去・1F 入口 `(12.5, 65.0, 12.5)` 帰還確認
11. `async rebuild with different seed`: `/raid rebuild 54321` → `seed=54321`, `floors=3`, `modules=36`, `chests=14`, チェスト `(32, 64, 9)` の葉パス `LootTable` 確認
12. `leave raid`: `/raid leave` で元位置へ帰還（距離 `0.0`）
13. `cleanup`: `fugubot1` の `deop` 完了

### 3.3 実測パフォーマンス指標（Paper 26.2 実機ログ・3階層36モジュール）

| 回 / 世代 | seed | floors | workers | worldPrepareMs | layoutMs | synthMs | batchMs | totalMs | ticks | maxTickMs | avgTickMs | budgetMs | overBudgetTicks | edits | changed | skipped | chests | elevators |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1回目 gen=1 | 12345 | 3 | 4 | 1,077 | 2 | 24 | 74 | 2,450 | 27 | 5.87 | 2.76 | 3.00 | 17 | 384,552 | 31,047 | 353,505 | 10 | 3 |
| 1回目 gen=2（同seed再生成） | 12345 | 3 | 4 | 1 | 0 | 49 | 22 | 670 | 13 | 3.09 | 1.75 | 3.00 | 2 | 384,552 | 13 | 384,539 | 10 | 3 |
| 1回目 gen=3（別seed再生成） | 54321 | 3 | 4 | 0 | 0 | 11 | 38 | 844 | 17 | 3.30 | 2.27 | 3.00 | 5 | 384,552 | 19,392 | 365,160 | 14 | 3 |
| 2回目 gen=1 | 12345 | 3 | 4 | 173 | 2 | 23 | 85 | 1,749 | 31 | 6.52 | 2.76 | 3.00 | 22 | 384,552 | 19,393 | 365,159 | 10 | 3 |
| 2回目 gen=2（同seed再生成） | 12345 | 3 | 4 | 1 | 0 | 15 | 23 | 628 | 13 | 3.04 | 1.80 | 3.00 | 1 | 384,552 | 13 | 384,539 | 10 | 3 |
| 2回目 gen=3（別seed再生成） | 54321 | 3 | 4 | 0 | 0 | 11 | 36 | 812 | 16 | 3.29 | 2.28 | 3.00 | 7 | 384,552 | 19,392 | 365,160 | 14 | 3 |

- 3階層 384,552 ブロック規模でも 4 ワーカー並列合成 `synthMs=11〜49ms`、メインスレッド平均 `avgTickMs=1.75〜2.76ms/tick`（予算 3.00ms 以内）、再生成完了 **0.63〜0.84 秒**（初回 1.75〜2.45 秒）。

---

## 4. スクリーンショット証拠（2 回目 PASS 回を同ディレクトリ配下へ保存）

保管先: `docs/audits/b130-p3-shots/`（原本: `distribution/spikes/evidence/live-test/20261129-184238-raidmap-p3-multifloor-shots/`、1 回目原本: `20261129-184108-raidmap-p3-multifloor-shots/`）。撮影エラー `shotErrors: []`（0 件）。

| # | 手順ステップ | 撮影日時（JST） | 保存ファイル | サイズ | 描画確認（SwiftShader レンダラ） |
|---|---|---|---|---:|---|
| 1 | Step 6 1F 入口（`x=12.5`） | 2026-11-29 18:43:07 | [01-01-floor1-entrance.png](b130-p3-shots/01-01-floor1-entrance.png) | 176,325 B | `terrain colors=26` / 1F 入口室 |
| 2 | Step 6 1F 昇降室（`12,64,37`） | 2026-11-29 18:43:08 | [02-02-floor1-elevator.png](b130-p3-shots/02-02-floor1-elevator.png) | 212,798 B | `terrain colors=17` / 日照センサー昇降室 |
| 3 | Step 7 2F 部屋（`x=268.5`） | 2026-11-29 18:43:12 | [03-03-floor2-room.png](b130-p3-shots/03-03-floor2-room.png) | 260,508 B | `terrain colors=31` / 1F→2F 水平移動後 |
| 4 | Step 9 3F 出口（`574,65,87`） | 2026-11-29 18:43:24 | [04-04-floor3-exit.png](b130-p3-shots/04-04-floor3-exit.png) | 257,614 B | `terrain colors=40` / 3F 出口ロードストーン |
| 5 | Step 9 戦利品チェスト（`57,64,9`） | 2026-11-29 18:43:26 | [05-05-loot-chest.png](b130-p3-shots/05-05-loot-chest.png) | 189,426 B | `terrain colors=24` / 戦利品チェスト前 |

※ 注記: 実クライアント（Fabric Companion 導入）での人間による目視確認は未実施（ボット視点 PNG 5 枚による自動検証済み）。Kimi Round 2 の P2-R2-01（`Chest.update()` の戻り値検査）は軽微な P2 として記録済み（次回 P4 等で必要に応じ対応）。

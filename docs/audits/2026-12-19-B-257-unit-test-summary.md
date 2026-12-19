# 2026-12-19 B-257 単体テスト結果サマリー

- 対象: `feat/b257-raid-boundary-protection`（実装 `0e0b78de` ＋ R1 P1 修正 `d426a722`）
- コマンド: `gradlew.bat :fugu-command-hub:test :fugu-player-ux:test :fugu-fishing:test :fugu-trade:test :fugu-auction:test :fugu-bags:test :fugu-combat:test :fugu-rpg:test :fugu-mob-bridge:test :fugu-potions:test :fugu-crafting:test --rerun-tasks --no-daemon`
- 環境: `JAVA_HOME=C:\fugu-work\tools\jdk-25`、`GRADLE_USER_HOME=C:\gradle-home-fugu`、最終ビルドルート `%LOCALAPPDATA%\Temp\fugu-build\b257-raid-boundary-prote-a5c65d2f`
- 結果: **BUILD SUCCESSFUL / 243 suites / 1,453 tests / failures=0 / errors=0 / skipped=0**（2 回実行、修正後も全 PASS）
- ログ: [2026-12-19-B-257-unit-test.log](2026-12-19-B-257-unit-test.log)（PowerShell の UTF-16 出力を UTF-8 テキストへ変換して保存）
- 最新 `main`（`5e77acad`）統合後再実行: **BUILD SUCCESSFUL / 243 suites / 1,454 tests / failures=0 / errors=0 / skipped=0**（`fugu-command-hub` が main 側 B-234b2/B-267 の `HubCatalog` 変更で +1）。ログ: [2026-12-19-B-257-unit-test-postmain-merge.log](2026-12-19-B-257-unit-test-postmain-merge.log)

| モジュール | suites | tests | 主な新規テスト |
|---|---:|---:|---|
| `fugu-command-hub` | 14 | 83 | `HubBoundaryProtectionTest`（7）: HELLO 非特権応答・旧画面/世代無効化・境界/権限・ダッシュボード購読整理 |
| `fugu-player-ux` | 31 | 193 | `B257BoundaryProtectionTest`（6）、`PetBoundaryFollowTest`（8）: ペット呼出/復活/自動回収、RTP/鏡の課金前・確定前境界、抱っこ/リュック同行遮断・効果停止 |
| `fugu-fishing` | 16 | 71 | `B257FishingBoundaryTest`（8）: コマンド/Companion/GUI/水槽/売却購入/大会の受理＋確定時判定 |
| `fugu-trade` | 4 | 42 | `TradeLogicTest`+2: 預入・確定前の禁制再判定、fail-closed、返却保全 |
| `fugu-auction` | 6 | 58 | `AuctionHouseTest`+4、`AuctionRecoveryAndBidTest`+3: 出品/入札/精算前再判定、捕捉済み段階ゲート、未捕捉中止返却 |
| `fugu-bags` | 9 | 37 | `BagBoundaryProtectionTest`（12）: 開閉/収納取出/自動預入/足元ドロップ排除/遅延クリック/ESCROW 維持 |
| `fugu-combat` | 51 | 307 | `B257CombatBoundaryTest`（6）、`B257PlayerCombatStoreTest`（11）: ネクロ跨ぎ撤退・孤児掃除、ダミー保護区域拒否・単回補償、`players.yml` 保全/世代順 |
| `fugu-rpg` | 58 | 344 | `JobSkillCastNetBoundaryTest`（9）: 水のみ判定・レイド/コロシアム拒否・通常水対照 |
| `fugu-mob-bridge` | 15 | 90 | `CrazyPackSpawnerBoundaryTest`（9）: 保護/液体/ネザー天井/明るさ除外 |
| `fugu-potions` | 11 | 80 | `BossDamageCapContractTest`（2）: ハント＋汎用＋レイド/ミニボス/柱＋バニラ4大のボス契約統一、通常モブ対照 |
| `fugu-crafting` | 28 | 148 | `B257CraftBoundaryTest`（7）: `plugin.yml` 権限・fail-closed 権限・レイド内クリック拒否/クローズ |
| **合計** | **243** | **1,453** | 新規回帰テスト 94 件 |

- 既知環境依存の 2 件（`PlayerdataPathsTest` / `PhaseAClaimOrchestrationEvidenceTest`）は対象モジュール外のため未実行・影響なし。
- 最終ログは全 11 モジュールの `:test` タスクを実行し、`UP-TO-DATE` による空回りなし。

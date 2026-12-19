# B-243a main 統合記録（2026-12-19）

- **対象ブランチ**: `feat/b243-legacy-plugins`（Gate 3 PASS 先端 `4e6386d7`）
- **ブランチ側 main 取り込み**: `5cd7648c`（parents: `4e6386d7` = B-243a 側 / `e2aa4ec8` = `main` 取り込み時点）
- **`main` 統合コミット**: `c7725443`（parents: `acc21ffb` = 統合直前の `main` / `5cd7648c` = B-243a ブランチ先端）
- **merge リース**: `lease-1c8fde056a09`（取得 → check-main-clean → 統合・検証・記録後に解放）
- **ユーザー指示**: 2026-12-19「それやろ」（前回の競合中止報告を受け、競合解消・統合の続行を指示）

## 競合解消（15 ファイル）

`main` が 462 コミット先行していたため、初回統合試行（`e2aa4ec8` 時点）で 15 ファイルが競合し、ルールに従い中止・リース解放した。その後ブランチ側で `main` を取り込み、双方の機能を保って解消した。

- `settings.gradle.kts`: `main` 新規 6 モジュールと `fugu-qol` を全保持。
- `distribution/scripts/stage-prod-26.2.ps1`: `main` 最新のステージ手順を土台に、B-243a の FuguQoL build/jar/StageNext 削除リストを追加。
- `FuguCombatPlugin` / `FuguCookingPlugin` / `FuguFishingPlugin` / `FuguGachaPlugin` / `FuguJukeboxPlugin` / `FuguLoungePlugin` / `FuguMarketPlugin` / `FuguPotionsPlugin` / `FuguRpgPlugin`: QoL クエリブリッジ・SPI 登録／解除と `main` 側の新機能・終了処理を併記。
- `StationListener` / `PotionSpecialEffects`: QoL API 呼び出しと `main` の ActionBarOutbox／ActionBarCompat を併記。
- `RaidRecoveryStore` / `RaidRecoveryStoreTest`: `main` の LoadReport 分類・復旧機能を土台に B-243a の `loadedSuccessfully`/`loadGeneration`/0バイト隔離を統合。空白ファイルは `main` の `EMPTY_NORMAL` に統一（`RaidB243aLocalLayerTest` の期待値も同旨で更新）。

## 検証結果（ブランチ merge `5cd7648c`、main 統合後 `c7725443` も同一ツリー）

| 項目 | 結果 |
|---|---|
| Gradle 13 モジュール一括テスト | **BUILD SUCCESSFUL / 合計 3,755 tests PASS**（qol 419 / sign-shop 102 / enchant-bridge 256 / raid 651 / jukebox 196 / combat 318 / cooking 318 / fishing 91 / gacha 317 / lounge 459 / market 140 / potions 107 / rpg 381、failures=0 / errors=0 / skipped=1） |
| PowerShell パーサ | `stage-prod-26.2.ps1` / `verify-b243a-sandbox.ps1` エラー 0 |
| 埋め込み C# | `verify-b243a-sandbox.ps1` 3 ブロック コンパイル OK |
| `.mjs` 構文 | 変更 52 ファイル `node --check` OK |
| 競合マーカー | ステージ済み全ファイルで残存 0 |
| 独立パトロール | Ember 1.1 Max×3＋SubQ Savant 1.4 Max×1 の Read-Only 並列 4 体で **P0/P1/P2 なし** |
| 保護 docs | `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は merge 前 `main` と差分なし（未編集） |
| `main` 側既存ファイル削除 | 意図しない削除なし |

## 参考

- 統合計画書: `docs/batches/B-243a-main-integration.md`（CLOSED）
- Gate 3 監査記録: `docs/audits/2026-12-19-B-243a-gate3-verify-report.md`
- Gate 3 証拠: `docs/audits/evidence/B-243a/`
- 本番環境・`pins.json`・本番 DB / Gateway / 秘密情報・人間 OP 名は未接触。

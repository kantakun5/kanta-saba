# B-243a Gate 3 実機隔離検証 監査記録

- 実施日: 2026-12-19
- 結果: **PASS**（`GATE3_EXIT=0`）
- 実行 ID: `20261219-125611-p44420`（12:56:11〜13:30:34 JST、約 34 分 23 秒、UAC 昇格 1 回）
- 実行コマンド: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\verify-b243a-sandbox.ps1 -PaperSeedDir "C:\Users\12100f\AppData\Local\fugu-b243a-seed"`
- 証拠ディレクトリ: `docs/audits/evidence/B-243a/`（33 ファイル、665,077 bytes）
- 不変シード: `seed-manifest.json` 1,146 / 1,146 ファイル検証（`session-ownership-attestation.json`）。本番 `26.2 - コピー`、`pins.json`、本番 DB / `playerdata` / `bags.yml`、本番 Gateway / playit は未接触。
- `distribution/live-test/run.mjs`: SHA-256 ピン `ade59bf9981ebdfd7a81d9fed302d42a4dbf935860fc1fda308a9b3aa88b6def` 一致。

## 証拠サマリ

| 区分 | 証拠ファイル | 結果 |
|---|---|---|
| Step 4-1 Profile S | `profile-inventory-S.json` | JAR 1 本、隔離 WFP 稼働下で起動・identity/SPI 検証 PASS |
| Step 4-2 純デプロイ F-ON1 → F-OFF → F-ON2 | `profile-inventory-F-ON1.json` / `profile-inventory-F-OFF.json` / `profile-inventory-F-ON2.json`、`perf-baseline-comparison.json` | 各プロファイル検証・idle 性能ゲート PASS（jars 15 / 14 / 15） |
| Step 4-3 負荷ベースライン F-ON / F-OFF | `load-baseline-F-ON.json` / `load-baseline-F-OFF.json` | 各 4 / 4 ステップ PASS（129,469 ms / 128,902 ms、`fuguVia=0`） |
| Step 4-3 2-Bot 連続実行 run1 | `03-live-2bot-run1.json` / `qol-diag-metrics-run1.json` | 17 / 17 ステップ PASS（154,151 ms、`fuguVia=0`） |
| Step 4-3 2-Bot 連続実行 run2 | `03-live-2bot-run2.json` / `qol-diag-metrics-run2.json` | 17 / 17 ステップ PASS（152,441 ms、`fuguVia=0`） |
| Step 4-3 Q-22 正常再起動 claim | `03-live-q22-restart-claim.json` | 2 / 2 ステップ PASS（12,303 ms、`fuguVia=0`。owner 受取・非 owner 拒否・重複拒否） |
| Step 4-3 OP 隔離実行 | `03-live-op-isolated.json` / `op-audit.json` | 4 / 4 ステップ PASS（25,297 ms、`fuguVia=0`）。隔離 OP は `fugubot3` のみ、`humanOpsPresent=0`、`ops.json` は SHA-256 バイト一致復元 |
| Step 4-4 Evidence 1-A クラッシュ隔離 | `01a-crash-asset-isolation.json` | attempt 1 で `confirmed=true`。`CONCRETE_MIX state=HOLDING_UNPERSISTED` 検知→即時停止（`detectToKillMs=0.5564`）、再起動後 `previous_clean_shutdown=0`（`runtime_meta` 前回 boot 行）＋隔離状態（`qol_ops:REVIEW_REQUIRED` ×2、`diag_metrics_token`）を確認 |
| Step 4-4 Evidence 1-B ドラゴン報酬隔離・解決 | `01b-crash-dragon-payout-isolation.json` | attempt 1 で `confirmed=true`。`DRAGON_PAYOUT state=DISPATCHING` 検知→即時停止（`detectToKillMs=0.4698`、`within50msTarget=true`）、再起動後 `UNKNOWN_NEEDS_REVIEW` 到達。Core SQLite 一次事実照合は `CONFIRMED_UNPAID_VOID`（operations 0 件＋JVM インスタンス変化証明）、RCON `/qol ops resolve` の一度限り CAS 確定を dragon status ポーリングで確認（`resolvedConfirmed=true`、`coreEvidenceHash=9b4e54bba4a7cdf222d140a82813299e908a0e452e8c9974aafb22734ef2abc2`） |
| Step 4-4 Evidence 2 静寂チェックポイント／復元 | `02-rollback-sha256.json` / `profile-inventory-step4-4-rollback.json` | source / checkpoint / restored 各 1,219 ファイル、`corruptionCount=0`、`pathSetExactMatch=true`、`spiMatrixVerified=true`、旧版復元 F-OFF 起動検証 PASS |
| オーナーシップ検証 | `session-ownership-attestation.json`、`expected-ownership.json` | Profile S / F-ON1 / F-OFF / F-ON2 の 4 ステージ、シード 1,146 ファイル、固定成果物ハッシュ一致 |
| 動的 WFP / FW 境界と後片付け | `egress-block-proof.json` | 昇格ヘルパー `boundaryRemoved=true`、除去 WFP 6 / FW 2、残留 `remainingWfpFilters=0` / `remainingActiveStoreFw=0`、`probeDenyPortReachableAgain=true`、ポート 1127 / 25579 解放済み |

### 性能ゲート実測（`perf-baseline-comparison.json`）

| 条件 | TPS (ON/OFF) | avg mspt (ON/OFF, Δ) | p95 mspt (ON/OFF, Δ) | heap ON−OFF | 備考 |
|---|---|---|---|---|---|
| idle | 20 / 20 | 0.844 / 0.283（+0.561） | 2.566 / 0.463（+2.103） | 2,335,744 bytes（約 2.23 MiB） | 10 分ソーク増分 2,233,344 bytes（約 2.13 MiB、承認済み `<= 4 MiB/10m` 内） |
| loaded | 20 / 20 | 0.961 / 0.534（+0.427） | 2.827 / 1.948（+0.879） | 4,118,528 bytes（約 3.93 MiB） | `gate_idle` / `gate_loaded` とも `pass=true`・`failures=0` |

### QoL 内部メトリクス（`qol-diag-metrics-run1.json` / `qol-diag-metrics-run2.json`）

- run1: `tx_count=7444`、`mending_tx_count=3`、`peak_active_loader_tickets=1`、`peak_actual_plugin_tickets=1`、`queue_depth=0`、`tx_p95_ms=0.418`、`db_health=healthy`、`creeper_non_main_thread_event_count=0`、`creeper_sealed_chunk_count=991`。
- run2: `tx_count=6307`、`mending_tx_count=3`、`peak_active_loader_tickets=1`、`peak_actual_plugin_tickets=1`、`queue_depth=0`、`tx_p95_ms=0.380`、`db_health=healthy`、`creeper_non_main_thread_event_count=0`、`creeper_sealed_chunk_count=1011`。

## 3 ストリーム証拠の扱い

- `bot_runtime`（自動 PASS 対象）: 上記ボット実測ステップ（Q/E 各ケース、Q-22、Dragon、負荷）は `.json` / `.cases.json` の PASS を確認。
- `spi_manifest`（自動 PASS 対象）: `profile-inventory-<stage>.json`、`expected-ownership.json`、`session-ownership-attestation.json`、`op-audit.json` を確認。
- `user_visual`（自動 PASS 対象外・未実施）: 実クライアントでの最終目視・手触り・表示・音/パーティクル目視はユーザー確認項目。本 Gate 3 はゲーム内スクリーンショットを取得しておらず、視覚項目を「検証済み」とは主張しない。

## Gate 3 までに解消した主な不具合（概要）

- **FuguSignShop**: 空ストア保存時に `shops` セクションが未作成となる保存バグを修正。
- **FuguEnchantBridge**: Paper 26.2 のプレイヤー `.dat` NBT レイアウト（`minecraft:enchantments` 直接 map 等）対応と、PDC 整合性検証のキー／翻訳非依存指紋化を修正。
- **FuguQoL**: DoubleDoors の次 tick 検証、AttolloElevator の足元 Y 解決、ConcreteMixer の `PlayerDropItemEvent` ゲート撤去、VanillaLevelDatChecker の 26.2 SavedData レイアウト対応、CreeperRecover/ChunkSealTracker の遅延 first-shot・スキャン予算・同一 boot 再ロード対応＋pending seal の in-flight 重複 DB 書込排除、StopDropNRoll の回転リセット分離、DragonRewardsListener の spawn 仮追跡＋次 tick `confirmOrigin`、FuelChunkLoader の自ローダー給油再検証＋`LOADER_BREAK`/`LOADER_REFUEL` の world Y 範囲永続化を修正。
- **検証ハーネス／シナリオ**: `verify-b243a-sandbox.ps1` の Node `--import` URL 化、空 JSON 配列対応、`DETACHED_PROCESS`、WFP ハートビート、例外捕捉、weight `0xFFFE` 許容、spark TPS フォールバック、ソーク閾値 4 MiB/10m（別記録 `docs/audits/2026-12-19-B-243a-gate3-soak-threshold-change.md`）、`Measure-HeapProbe`、`LogKillWatcher` の 1ms スピン監視＋優先度、SQLite ダンプ行パーサの先頭列キー正規化、Evidence 1-A/1-B の単一要素配列・行参照修正、Via JAR 削除リトライを反映。`b243a-qol` ほか各シナリオは Paper 26.2 実挙動に合わせて調整し、Q-12 はランダムティック停止と対象チャンク封印待ちで決定的化した。

## 付記

- 2026-12-19 の Gate 3 本番実行は、上記修正とローカルプリフライト（UAC 不要）での複数回確認を経て、1 回の UAC 昇格で完遂した。
- 実行後のサンドボックス残存プロセスなし、ポート 1127 / 25579 解放、動的 WFP / `ActiveStore` FW 残留 0 を確認済み。
- 本番サーバー・本番プレイヤーデータ・`pins.json`・本番 Gateway / playit への変更は行っていない。

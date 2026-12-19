# B-260b main 統合記録（2026-12-19）

- **対象**: `feat/b260b-frozen-villager-noai-recovery`（先端 `823cfc4f`、main `a6d7721d` を `873084da` で取り込み済み）→ `main`
- **統合コミット**: `47b91f3b`（parents: `a6d7721d` = main 統合前 / `823cfc4f` = B-260b ブランチ先端、`--no-ff`）
- **merge リース**: `lease-6da8418cbf55`（取得 → `check-main-clean` clean=true → 統合・検証・記録後に解放）
- **コンフリクト**: なし（ブランチ側で main 取り込み時の `FuguJukeboxPlugin.java` 2 箇所を解消済み。B-260b のリスナー登録・有効化時走査と main/B-243a の `registerEvents(this, this)`・QoL SPI 登録／`onPluginEnable` を両方保持）

## 統合内容

- 凍結した名前付き村人・行商人の NoAI 残留対策: PDC マーカー `fugujukebox:headbang_frozen_noai`（BYTE 1）を凍結時に付与し、通常解放・`reloadConfig` OFF・`close()` で AI 復帰＋マーカー削除。`EntitiesUnloadEvent` / `EntitiesLoadEvent` / プラグイン有効化時走査でマーカー付き個体の AI 復帰＋マーカー削除＋stale 記録除去（マーカーなし＝プレイヤー設定 NoAI は不触）。
- config キー・確定数値・演出・Companion 契約は不変。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。
- 追加ファイル: 実装 2（`FrozenVillagerRecoveryListener` 新規ほか）、テスト 2、ライブシナリオ `distribution/live-test/scenarios/b260b-frozen-villager-recovery.mjs`、計画・検証・パトロール記録・証跡。

## 統合後検証（main / `47b91f3b`）

| 項目 | 結果 |
|---|---|
| `:fugu-jukebox:test --rerun-tasks`（main） | **33 suites / 222 tests PASS**（failures=0 / errors=0 / skipped=0、BUILD SUCCESSFUL in 45s）ログ `docs/audits/2026-12-19-B-260b-gradle-test-main.log` |
| `:fugu-companion-fabric:compileClientBotJava`（main） | **PASS** |
| 最終 JAR（main 取り込み後ブランチで検証） | `FuguJukebox-0.1.0-JUKEBOX.jar` 1,075,444 B / SHA-256 `4F703E4FB03BF27D17399120D2CC9893C1C080057D25AB8F27CDAE6B3AC3A6EB` |
| 新規ライブ `b260b-frozen-villager-recovery`（最終 JAR・slot-3） | **2 回連続 PASS**（runC `194426-p51112` / runD `194530-p38516`、各 6/6 steps、`fuguOrViaErrorCount=0`） |
| 実クライアント `jukebox-v2` 回帰（最終 JAR・slot-3） | **2 回連続 PASS**（attempt1 `194639-slot-3-p34608` / attempt2 `194826-slot-3-p21648`、各 15 steps・14 枚・`serverFuguErrorCount=0`・CUT04 全ゲート PASS・`yawOffsetApplied=False`） |
| 独立パトロール | A/B/C/D 全員 **PASS（P0=0/P1=0）** ＋ main 取り込み差分・最終証跡パトロール **PASS（P0=0/P1=0）** |
| 検証スロット復元 | slot-3 元 SHA 一致復元（JAR `95472068…` / config `98BE1186…` / MobBridge `DE856F85…`）、リース `lease-edc5a1f2629a` 解放済み。slot-2 参考 run 分も元 SHA 一致復元・リース解放済み。slot-1 未接触 |

詳細: [計画](../batches/B-260b-FROZEN-VILLAGER-NOAI-RECOVERY.md) / [検証記録](2026-12-19-B-260b-verification.md) / [パトロール総括](2026-12-19-B-260b-patrol-summary.md) / [証跡](2026-12-19-B-260b-evidence/)。

## 残存課題（非ブロッキング・検証記録 §6 より）

- ライブは Unload+Load 合算経路のみ実証。サーバー再起動・有効化時走査・Load 単独・stale 記録除去は単体テストで担保（ライブ未実施）。
- シナリオ cleanup の応答確認・`doMobSpawning` 照会構文差異、b165 回帰の未再実施、パトロール A/B/D の P2/P3（低確率の再凍結レースと次回ロード自己修復、復帰失敗時の次回ロード再試行、等）。
- 未追跡の B-260 生フレーム `frames-run{1,3,4}` は worktree ローカルのみ（main 未収録）。本番・`pins.json`・秘密・本番データ・人 OP 名（テスト・コード使用なし）・他レーン成果物は未接触。

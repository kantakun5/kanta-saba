# B-305 検証記録（じならし P0 原本保全 Wave 2A: CB05 fugu-combat / CB101 fugu-rpg）

- **作成日**: 2026-12-20
- **バッチ計画**: [B-305-P0-DATA-PRESERVATION-WAVE2-COMBAT-RPG.md](../batches/B-305-P0-DATA-PRESERVATION-WAVE2-COMBAT-RPG.md)
- **設計メモ**: [2026-12-20-B-305-p0-combat-rpg-design.md](2026-12-20-B-305-p0-combat-rpg-design.md)
- **パトロール記録**: [2026-12-20-B-305-patrol.md](2026-12-20-B-305-patrol.md)
- **起点 `main` コミット**: `e5716648a96b05e670fd1edbdb78c5d09ae9ac8f`
- **作業ブランチ / worktree**: `feat/b305-p0-combat-rpg`（`C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b305-p0-combat-rpg`）

---

## 1. 実装範囲サマリ（22変更ファイル＋新規単体テスト3本）

1. **CB101 `fugu-rpg`（3正本原本保全＋呼出元副作用ゲート）**:
   - `LifetimeXpStore`（`lifetime-xp.yml`）・`CatchUpLedger`（`catch-up.yml`）・`AttackTreeService`（`attack-tree.yml`）: `YamlConfiguration.loadConfiguration`（構文無視・不正行スキップ・無条件上書き）を全廃し、厳格YAML読込4分類（①真の未作成 `!exists(NOFOLLOW) && !isSymbolicLink`、②正規空 `{}` / `players: {}`、③完全正常読込、④劣化 fail-closed `loadedSuccessfully=false` / `loadGeneration=0`）、既存通常ファイル失敗時の原本不変 `.corrupt-<epochMillis>`（衝突時 `-1`, `-2`…、`CREATE_NEW`＋`force(true)`＋読戻し照合）保全コピー、正規空出力による0バイト自己遮断防止、`CREATE_NEW`（`tmpCreated` ガード）一時ファイル＋`force(true)`＋世代フェンス＋非フォールバック `ATOMIC_MOVE`＋読戻しバイト完全一致検証（不一致時は `markDegraded` で即 fail-closed 遷移）へ統一。
   - 呼出元ゲート: `SkillPointService`、`AttackTreeService.tryUnlock`（`LifetimeXpStore` 劣化時も拒否）、`CatchUpBonus`（`isHealthy()` 2ストア事前検査・補償 `lifetime.trySave()` 失敗時の `lifetime.markDegraded` fail-closed 隔離）、`ProgressCommand`（`grant`/`setXp`）、`RpgHubPanelProvider`（`op_rpg` `req_xp_grant`/`confirm_xp_grant`/`req_xp_set`/`confirm_xp_set` の `TONE_DANGER` 保護エラー化・偽成功抑止）、`LifetimeXpListener`。
   - 新規単体テスト: `fugu-rpg/src/test/java/dev/fugu/rpg/RpgB305PreservationTest.java`。

2. **CB05 `fugu-combat`（`players.yml` 原本保全＋RPG移行境界＋現物スキル/証/UI副作用ゲート）**:
   - `PlayerCombatStore`（`players.yml`）: 真の未作成と symlink/非通常ファイルの厳格分離、既存通常ファイル失敗時の非上書き `.corrupt-<epochMillis>` 保全コピー、正規空 `players: {}\n`、`CREATE_NEW`（`tmpCreated` ガード）＋`force(true)`＋世代フェンス＋非フォールバック `ATOMIC_MOVE`＋読戻し不一致時 fail-closed 化、純粋ゲッター互換を維持した `ensureHealthy()`。
   - RPG→Combat 移行境界: `RpgTreeBridge`（`isLifetimeXpReady` / `isAttackTreeReady` が接続先ストアの `isLoadedSuccessfully()` を要求）および `CombatTreeService`（攻撃ツリー未準備時の `rpgMigrated=true` 恒久刻印抑止、`Math.max` マージと健全時のみ保存による `0L` 上書き防止、全ツリー/ルーン変更の劣化ゲート）。
   - 現物消費・報酬・UI境界: `CombatStatsService.migratePaperSkills`（`trySaveAll()` 成功後にのみインベントリ紙削除、失敗時ロールバック）、`SkillForgeService`（全変更経路の劣化ゲート、現物スロット `dismantle`/`upgrade`/`evolve` の単一 `trySaveAll()` 成功後のみ現物変更・失敗時証/loadout完全ロールバック）、`RaidCombatRewardServiceImpl`（劣化/保存失敗時に仮想格納成功を偽装せず郵便フォールバックまたは `ok=false` で封印書保持、レイド脱出ボーナスの5項目ロールバック＋保存確定後通知）、`CombatParticipationService`（劣化時仮想倉庫スキップ・pity維持・正確な保護文言）、`ClassService`（`select`/`unlock`/`giveStarter`）、`LifeRuneXpProvider`（劣化時 `seen` 未消費）、`CombatCommand`・`CombatGui`・`CombatModeService`・`CombatCompanionBridge`（全変更操作の劣化ゲートと偽成功通知抑止）、`SkillItemFactory`（テスト用 package-private DI コンストラクタ追加、本番公開コンストラクタ挙動不変）。
   - 新規単体テスト: `CombatB305StoreAndMigrationPreservationTest.java`、`CombatB305ItemAndForgePreservationTest.java`。

---

## 2. 単体テスト検証（`--rerun-tasks`・UP-TO-DATE 0件）

- **対象モジュール全再実行**:
  - コマンド: `.\gradlew.bat :fugu-rpg:test :fugu-combat:test --rerun-tasks --no-daemon --console=plain`
  - ログ: [unit-tests-b305-final.log](2026-12-20-B-305-evidence/unit-tests-b305-final.log)（`BUILD SUCCESSFUL`, `UP-TO-DATE` 0件）
  - JUnit XML 集計（[junit-and-restore-manifest.json](2026-12-20-B-305-evidence/junit-and-restore-manifest.json)）:
    - `fugu-rpg`: **65 suites / 409 tests / failures 0 / errors 0 / skipped 0**
    - `fugu-combat`: **55 suites / 348 tests / failures 0 / errors 0 / skipped 0**
    - 対象2モジュール合計: **120 suites / 757 tests PASS（失敗 0・エラー 0・skip 0）**
- **下流モジュール回帰全再実行**:
  - コマンド: `.\gradlew.bat :fugu-raid:test :fugu-core-plugin:test --rerun-tasks --no-daemon --console=plain`
  - ログ: [downstream-tests-b305-final.log](2026-12-20-B-305-evidence/downstream-tests-b305-final.log)（`BUILD SUCCESSFUL`, `UP-TO-DATE` 0件）
  - JUnit XML 集計:
    - `fugu-raid`: **69 suites / 714 tests / failures 0 / errors 0 / skipped 0**
    - `fugu-core-plugin`: **67 suites / 397 tests / failures 0 / errors 0 / skipped 1**（※既知環境依存の1件 skip、合格数には含めない）

---

## 3. S0 Preflight・隔離 `slot-3` ライブ検証（連続2回 PASS）と完全原状回復

- **S0 Preflight**: [preflight-local.json](2026-12-20-B-305-evidence/preflight-local.json)（SHA-256 `8A31ADFA891CBBBB1D044D2CAB1B45F6A0A7AEAFC3D5AFD2521E2C595AA58772`, `passed=true`, `errorCode=OK`, `findings=[]`）。
- **シナリオ選定経緯と先行実機観測**:
  1. 先行診断 `hunter-p2-forge`（`20261220-164045-slot-3-p60596-hunter-p2-forge.json`）では `FuguRpg` / `FuguCombat` 起動エラー0件のもと、現物スキル紙 `dismantle`×3（`proofs=12`）・`upgrade`×4（`Lv5`）・`evolve`（`連弩`, `proofs=1`）の全6ステップが実 Paper 26.2 上で PASS することを確認（最終ステップ7のみ Combat Reborn 以前の素手ダメージ閾値 `15.8 < 30.0`、および退避前 `slot-3` 既設未ジャーナル `cooking.db` 等の B-271 fail-closed ログを確認）。
  2. 先行診断 `combat-reborn-p1`（`20261220-164424-slot-3-p52620-combat-reborn-p1.json`、B-271 初回承認付きジャーナル状態で **`fuguOrViaErrorCount=0`**）では、`ClassService`（ハンター選択）・`CombatModeService`（`戦闘モード -> 生活モード -> 戦闘モード`）・`CombatStatsService.migratePaperSkills`（紙スキル取り込み `storage 89 -> 90` 原子保存）・`autoequip`（6枠自動装備）の4ステップが実機 PASS し正常停止保存されることを確認（ステップ5の `combat admin dummy-backfill-scan` のみ `slot-3` 既設大ワールド全 `.mca` 非同期走査45秒待ち超過）。
  3. 以上を踏まえ、チャンク全走査に依存しない現行戦闘シナリオ **`combat-reborn-p3`** で、`slot-3` 実データ（`players.yml`・`lifetime-xp.yml`・`attack-tree.yml`・`catch-up.yml`）を維持したまま **連続2回 PASS** を実施した:
- **連続ライブ検証1回目**: `distribution/spikes/evidence/live-test/20261220-164935-slot-3-p56932-combat-reborn-p3.json`
  - 予約 `res-a6c118ccc309` / リース `lease-71555e5c3037`
  - **`pass=true`、全5ステップ PASS、`fuguOrViaErrorCount=0`、`nodeExit=0`**、スクリーンショット `01-01-studio-dummy.png` 撮影、`server.properties` / `ops.json` / `config.yml` SHA-256 一致復元、Via JAR 除去確認。
  - 前回保存された `players.yml`（`仮想倉庫:90 / 証:1`）が厳格読込を劣化なく通過し、停止時に再保存されたことを確認。
- **連続ライブ検証2回目**: `distribution/spikes/evidence/live-test/20261220-165345-slot-3-p6068-combat-reborn-p3.json`
  - 予約 `res-9c279a7afcc6` / リース `lease-1817f97fd6e3`
  - **`pass=true`、全5ステップ PASS、`fuguOrViaErrorCount=0`、`nodeExit=0`**、スクリーンショット `01-01-studio-dummy.png` 撮影、`server.properties` / `ops.json` / `config.yml` SHA-256 一致復元、Via JAR 除去確認。
  - 2回目終了後のロールバック前ディスク点検で、`FuguCombat\players.yml`（25,518 B）・`FuguRpg\lifetime-xp.yml`（254 B）・`attack-tree.yml`（159 B）・`catch-up.yml`（165 B）がいずれも非空で存在し、`.corrupt-*` 発生が `0` 件であることを確認。
- **`slot-3` 完全原状回復 & リース解放**:
  - `rollback-26.2.ps1`（`stage-20261220-163333`、33ファイル）で全プラグイン JAR と `traders.yml` をステージ前へ巻き戻し。
  - 事前退避マニフェスト130件（11プラグインデータフォルダ全128ファイル＋`controller\desired-state.json` `ACTIVE`/`dc7dd225…`＋外部台帳1件）を完全復元し、新規派生ファイルの除去（`STRAY_AFTER=0`）および全ファイルの SHA-256 完全一致（`VERIFY_MISMATCH=0`）を検証後、一時退避フォルダを削除し `slot-3` リースを解放済み（保持中リース `0`）。

---

## 4. 検証済み範囲と未実施・未検証の境界明記

- **ライブ検証済み**: Paper 26.2 全プラグイン同時起動（`FuguRpg` + `FuguCombat` + `RpgTreeBridge` 接続、`fuguOrViaErrorCount=0`）、実マルチプレイヤー `players.yml`・`lifetime-xp.yml`・`attack-tree.yml`・`catch-up.yml` の厳格読込と連続再起動を跨いだ原子保存（`combat-reborn-p3` 連続2回完全PASS、および先行診断での現物 `SkillForge` 分解/強化/進化・紙スキル移行 `migratePaperSkills`・`CombatModeService` 切替・`autoequip` 実機動作）。
- **単体テストで検証（実機ライブでは未注入）**: 破損 YAML / 0バイト / 重複キー / 非通常ファイル / symlink の注入と `.corrupt-<epochMillis>` 退避、保存失敗時のロールバック、および `FuguRpg` OPパネル/コマンドでの XP 付与・設定・攻撃ツリー解放の劣化遮断（これらは `fugu-rpg` 409件・`fugu-combat` 348件の非skip単体テストで検証済み、実機破損注入ライブや人間実クライアント目視は未実施）。
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`slot-1`（`Desktop\26.2`）、`pins.json`、本番データ、`secrets/`、`ai-worker/`、人間OP名5名への接触なし。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチ上では未編集（ユーザー承認後の `main` 統合時に `merge` リース下で更新）。

---

## 5. main 統合・クローズ記録（2026-12-20）

- ユーザー承認を受け、merge リース（$(@{ok=True; leaseId=lease-cb5c456db22c; slot=; targetPath=; serverPort=0; rconPort=0; resources=System.Object[]; expiresAt=2026-12-20T08:34:23.5769432+00:00; reservationId=}.leaseId)）および check-main-clean（clean=true）確認のもと eat/b305-p0-combat-rpg（77f471b3）を main へ --no-ff 統合（マージコミット $mergeSha）。
- 計画書を CLOSED PASS へ更新し、docs/STATUS.md および docs/NEXT-CONTEXT.md を更新済み。次順の LP10（ugu-potions）は並行レーン採番（B-306/B-307）と衝突しない **B-308** として実施する。

# B-305: じならし P0 原本保全 Wave 2A（CB05 fugu-combat / CB101 fugu-rpg）

- **状態**: `CLOSED PASS（2026-12-20・main 統合 35af94be）`
- **作成日**: 2026-12-20
- **起点 main HEAD**: `e5716648a96b05e670fd1edbdb78c5d09ae9ac8f` / 作業ブランチ: `feat/b305-p0-combat-rpg` / 専用 worktree: `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b305-p0-combat-rpg`
- **関連監査**: `docs/audits/2026-12-19-jinarashi-recheck/01-P0-再検証.md`（CB05 / CB101）、先行 Wave 1 [B-271-P0-DATA-PRESERVATION.md](B-271-P0-DATA-PRESERVATION.md)
- **設計メモ**: [2026-12-20-B-305-p0-combat-rpg-design.md](../audits/2026-12-20-B-305-p0-combat-rpg-design.md)
- **ユーザー確定方針（2026-12-20 15:48 JST）**:
  1. 稼働中レーン `B-304` と `fugu-potions` が重複するため、重複ゼロの **`CB05`（`fugu-combat`）＋`CB101`（`fugu-rpg`）を `B-305` として先行**し、`LP10`（`fugu-potions`）は直後の `B-308`（※`B-306`/`B-307` は並行レーン採番済み） で順番に実施する（1-A）。
  2. **Store 原本保全（厳格読込分類・保存抑止・非上書き `.corrupt-*` 保全コピー・`fsync` 原子保存＋読戻し・世代フェンス）＋ 劣化時・保存失敗時の呼出元副作用ゲート（素材/スキル現物消費・`0 XP` / 空攻撃ノード誤移行・未保存変更の成功通知遮断）** まで実施し、新規操作ジャーナル（TSV/SQLite）は追加しない（2-A）。
  3. `AGENTS.md` 標準品質ゲート（計画書 → Ember×3＋Savant×1 独立パトロール `P0/P1=0` → 単体テスト `--rerun-tasks` 全実行＋隔離スロット代表ライブ連続 2 回 PASS → ユーザー承認後 `main` 統合）で進行する（3-A）。

## ゴール

1. **CB05（`fugu-combat`: `players.yml` 原本保全＋呼出元副作用ゲート）**:
   - `PlayerCombatStore`（`B-243a` 厳格読込導入済み）に残存する原本保全ギャップを解消する:
     - 非通常ファイル・シンボリックリンク検知（`!Files.exists(NOFOLLOW_LINKS) && !Files.isSymbolicLink` のみ真の初回未作成扱いとし、ディレクトリ・壊れた symlink 等は劣化 `loadedSuccessfully=false` として保護）。
     - 既存通常ファイルの読込失敗時に、元ファイルを一切動かさず非上書き保全コピー `players.yml.corrupt-<epochMillis>`（衝突時は `-1`, `-2`… 連番、`CREATE_NEW`＋`FileChannel.force(true)`＋バイト長/内容照合）を作成する。
     - 保存（`trySaveAll()` / `saveAll()` / `flush()`）を一時ファイル書込 → `FileChannel.force(true)` → `ATOMIC_MOVE`（非原子 `REPLACE_EXISTING` フォールバック廃止）→ 読戻しバイト完全一致検証 → 世代フェンス確認へ強化し、保存成否を `boolean` で呼出元へ返せるようにする。
   - 劣化時（`!store.isLoadedSuccessfully()`）および現物消費を伴う保存失敗時に、呼出元の不可逆副作用・虚偽成功通知を遮断する:
     - `CombatStatsService.migratePaperSkills`: 劣化時は即時 `0` を返してインベントリ非変更。正常時も `trySaveAll()` 成功確認後にのみインベントリのスキル紙アイテムを除去し、保存失敗時はステージ追加分をロールバックして現物を保持する。
     - `SkillForgeService`: 劣化時は全変更操作（現物スロット `dismantle`/`upgrade`/`evolve`、仮想倉庫 `toggleLockByUid`/`dismantleByUid`/`upgradeByUid`/`evolveByUid`/`bulkDismantle`/`rerollStatByUid`/`promoteRarityByUid`/`craftEpicUlt`）を副作用前に拒否。現物スロット `dismantle`/`upgrade`/`evolve` は `trySaveAll()` 成功確認後にのみインベントリアイテムを変更し、保存失敗時はメモリ変更をロールバックして現物を保持する。
     - `RaidCombatRewardServiceImpl`: `openSealedSkillTome` は劣化時または仮想倉庫 `trySaveAll()` 失敗時（追加スキルはロールバック）に一時メモリへの仮想格納成功（`PLACEMENT_VIRTUAL_STORAGE`）を偽装せず、`fallbackDeliver`（耐久郵便/所持品）または `ok=false`（`PLACEMENT_FAILED` で封印書保持）へ安全遷移する。`grantRaidExtractionBonus` も劣化・保存失敗時は `false` を返す。
     - `CombatParticipationService`: 劣化時は仮想倉庫格納をスキップしてスキルドロップを `deliverFallback`（`MailboxRewards`）へ回し、未保存の証/XPをあたかも保存されたかのように扱わない。
     - `ClassService`（`select` / `unlock`）・`CombatTreeService`（`unlockRune` / `toggleRuneEquip` / `respecRunePool` / `respecLegacyTree` 等）・`ComboMacroService`（保存系）・`LifeRuneXpProvider`（劣化時は at-most-once `seen` を消費せずスキップ）で未保存変更の成功応答を抑止する。
     - **RPG→Combat 恒久移行ゲート（`RpgTreeBridge` / `CombatTreeService.syncAndMigrate` / `totalSp` / `lifePoolTotalSp`）**: `FuguRpg` 側の `AttackTreeService` が未読込・劣化中は `rpgMigrated=true` 刻印（空ノード移行の恒久確定）を絶対に行わず、`LifetimeXpStore` が未読込・劣化中は `liveLifetimeXp` 同期を行わない。

2. **CB101（`fugu-rpg`: 3 正本 `lifetime-xp.yml` / `attack-tree.yml` / `catch-up.yml` 原本保全＋呼出元副作用ゲート）**:
   - `LifetimeXpStore`（`lifetime-xp.yml`）および `CatchUpLedger`（`catch-up.yml`）を `YamlConfiguration.loadConfiguration`（構文無視・型強制・非UUID行スキップ・無条件上書き）から厳格読込＋fail-closed 保全へ刷新する:
     - 真の未作成（`!Files.exists(NOFOLLOW_LINKS) && !Files.isSymbolicLink`）または正規の空マップ（`{}`）のみ空の正常読込（`loadedSuccessfully=true`、`loadGeneration++`）。0 バイト/空白、重複キー、非マップ root、非 UUID キー、大文字小文字重複 UUID、非整数または負数の値、非通常ファイル/symlink は全件不採用（稼働中マップ不変、`loadedSuccessfully=false`、`loadGeneration=0`）とし、既存通常ファイルには非上書き `.corrupt-<epochMillis>` 保全コピーを作成する。
     - 空状態の保存は `"{}\n"` を出力して次回再起動時の 0 バイト自己遮断を防止し、一時ファイル `FileChannel.force(true)` ＋ `ATOMIC_MOVE` ＋ 読戻しバイト一致検証で原子置換する（`trySave()` が `boolean` を返す）。
     - `LifetimeXpStore.isLoaded()` は `loadedSuccessfully` と一致させ、劣化時に `RpgTabSource` が `TabState.UNKNOWN` を返すようにする。劣化中の `add` / `set` / `save` はメモリ汚染・ファイル上書きを行わない。
   - `AttackTreeService`（`attack-tree.yml`）についても、非通常ファイル/symlink 検知、既存通常ファイル読込失敗時の非上書き `.corrupt-<epochMillis>` 保全コピー、`FileChannel.force(true)` ＋ 非フォールバック `ATOMIC_MOVE` ＋ 読戻しバイト一致検証、`LifetimeXpStore` 劣化時の `tryUnlock` 拒否へ統一する。
   - `FuguRpg` 呼出元（`ProgressCommand.grant` / `setXp`、`CatchUpBonus.setProgress` / `trySetProgress`、`RpgHubPanelProvider` 管理 XP 操作、`LifetimeXpListener`、`RunesGui`）で劣化時・保存失敗時にロールバックと保護メッセージを返し、虚偽の成功表示を行わない。

## 非ゴール

- `LP10`（`fugu-potions`: `AlchemyProgressStore` / `AlchemyCauldronStore`）の修正 — 稼働中 `B-304` との重複を避け、直後の **`B-308`** で実施する。
- 破損 YAML の自動修復、新規管理コマンド・新規設定キー・新規操作ジャーナル（TSV/SQLite）の追加、既存の正常 YAML スキーマ変更。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の作業ブランチ上での編集（`main` 統合時に `merge` リース下で更新）。
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、本番プレイヤーデータ、`secrets/`、`ai-worker/`、人 OP 名 5 名への接触。

## ロックした判断

| 項目 | 確定内容 |
|---|---|
| 読込4分類 | ①真の未作成（`!exists(NOFOLLOW) && !isSymbolicLink`）、②正規の空（`players.yml`/`attack-tree.yml` は `players: {}`、`lifetime-xp.yml`/`catch-up.yml` は `{}`）、③完全正常読込、④劣化（0バイト/空白・構文破損・重複キー・未知キー・非UUID/重複UUID・型/範囲異常・非通常ファイル）。④は `loadedSuccessfully=false` / `loadGeneration=0` で全保存を抑止。 |
| 保全コピー | 既存通常ファイルの④検知時は原本を移動・変更せず、`CREATE_NEW`（衝突時 `-1`, `-2`…）＋ `FileChannel.force(true)` ＋ バイト一致確認で `<file>.corrupt-<epochMillis>` を作成する。 |
| 原子保存 | 一時ファイル書込 → `FileChannel.force(true)` → `Files.move(..., REPLACE_EXISTING, ATOMIC_MOVE)`（非原子フォールバックなし）→ 読戻しバイト完全一致確認。空保存時も正規空形式（`players: {}\n` または `{}\n`）を出力し 0 バイトファイルを生成しない。 |
| 呼出元・移行境界 | 劣化時・保存失敗時はインベントリアイテム除去・証消費・成功通知・`rpgMigrated=true` 刻印を行わない。既存単体テストの未 `load()` 直接生成パターンは `ensureLoaded()`（初回変更操作時の1回遅延読込、純粋状態ゲッター `isLoadedSuccessfully()`/`loadGeneration()` は遅延読込しない）で 100% 互換維持。 |
| 並列実装・パトロール | 実装は `opencode-go/muse-ember-1.1#max` をファイル非重複の 3 レーンで並列委譲（指揮官の直接実装・自己検証禁止）。パトロールは新規 Read-Only 4 体（`Muse Ember 1.1 max` × 3 ＋ `SubQ Savant 1.4 max` × 1）で全員 `P0=0 / P1=0` 必須。 |

## 手順 / レーン分割（ファイル完全非重複）

1. **Lane 1（`fugu-rpg` CB101 全域 — Muse Ember 1.1 max）**:
   - `LifetimeXpStore.java`, `CatchUpLedger.java`, `AttackTreeService.java`, `CatchUpBonus.java`, `ProgressCommand.java`, `LifetimeXpListener.java`, `RpgHubPanelProvider.java`, および `fugu-rpg/src/test/**` の新規・更新テスト。
2. **Lane 2（`fugu-combat` Store・RPG移行境界・ツリー/クラス/マクロ/報酬 — Muse Ember 1.1 max）**:
   - `PlayerCombatStore.java`, `RpgTreeBridge.java`, `CombatTreeService.java`, `ClassService.java`, `ComboMacroService.java`, `LifeRuneXpProvider.java`, `RaidCombatRewardServiceImpl.java`, `CombatParticipationService.java`, および対応単体テスト（`CombatB305StoreAndMigrationPreservationTest.java` 等、既存テストとファイル非重複）。
3. **Lane 3（`fugu-combat` 現物アイテム/証消費境界 — Muse Ember 1.1 max）**:
   - `CombatStatsService.java`, `SkillForgeService.java`, `CombatCommand.java`, および対応単体テスト（`CombatB305ItemAndForgePreservationTest.java`、Lane 2 とファイル完全非重複）。
4. **単体テスト全実行 & 隔離スロット連続 2 回ライブ検証**:
   - `:fugu-rpg:test :fugu-combat:test --rerun-tasks --no-daemon` 全実行 PASS。
   - 予約キュー経由で隔離スロット（`slot-3`）を事前バックアップ（130ファイル SHA-256 マニフェスト）付きでステージし、代表戦闘シナリオ `combat-reborn-p3` **2 回連続 PASS**（1回目保存データ `仮想倉庫:90 / 証:1` を2回目起動で再読込、`fuguOrViaErrorCount=0`。※先行診断 `hunter-p2-forge` での現物分解/強化/進化 PASS・`combat-reborn-p1` でのモード切替/紙スキル移行 `89->90` PASS とチャンク全走査非依存シナリオ選定経緯、および RPG XP変更操作は非skip単体テスト 409 件で検証した境界は [2026-12-20-B-305-verification.md](../audits/2026-12-20-B-305-verification.md) §3〜§4 に明記）＋ SHA-256 完全原状回復・リース解放。
5. **独立パトロール 4 体（Read-Only・新規セッション）**:
   - Patrol A（Ember）: `fugu-rpg` 3 ストア＆呼出元
   - Patrol B（Ember）: `fugu-combat` Store＆RPG移行/報酬/ツリー境界
   - Patrol C（Ember）: `fugu-combat` 現物アイテム移行/鍛冶/コマンド/GUI/Companion境界
   - Patrol D（Savant）: 横断整合・テスト XML 独立再集計・ライブ証跡・保護境界スキャン

## 完了条件

- [x] `fugu-rpg`（409件） / `fugu-combat`（348件）全単体テスト `--rerun-tasks` PASS（計757件、失敗 0・エラー 0・skip 0、下流 `fugu-raid` 714件・`fugu-core-plugin` 397件 `--rerun-tasks` PASS）
- [x] 独立パトロール 4 体（Ember×3＋Savant×1）全員 `P0=0 / P1=0`（[2026-12-20-B-305-patrol.md](../audits/2026-12-20-B-305-patrol.md)）
- [x] 隔離スロット（`slot-3`）代表ライブテスト `combat-reborn-p3` 2 回連続 PASS（`fuguOrViaErrorCount=0`）＋ 130 エントリ SHA-256 完全復元・リース解放
- [x] 検証記録 [2026-12-20-B-305-verification.md](../audits/2026-12-20-B-305-verification.md) 作成済み、ユーザー承認後に `merge` リース＋`check-main-clean` 経由で `main` 統合・`CLOSED PASS` 化・`STATUS.md`/`NEXT-CONTEXT.md` 更新

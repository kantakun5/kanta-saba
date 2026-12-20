# B-308: じならし P0 原本保全 Wave 2B（LP10 fugu-potions）

- **状態**: `CLOSED PASS（2026-12-20・main 統合 9cdd8d48）`
- **作成日**: 2026-12-20
- **起点 main HEAD**: `25fe9b410366572b87e047ba8d765213bee2f6ef` / 作業ブランチ: `feat/b308-p0-potions` / 専用 worktree: `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b308-p0-potions`
- **関連監査**: `docs/audits/2026-12-19-jinarashi-recheck/01-P0-再検証.md`（LP10）、`docs/audits/2026-12-19-jinarashi-recheck/p0-cross/LP10.md`、先行 Wave 1 [B-271-P0-DATA-PRESERVATION.md](B-271-P0-DATA-PRESERVATION.md)、先行 Wave 2A [B-305-P0-DATA-PRESERVATION-WAVE2-COMBAT-RPG.md](B-305-P0-DATA-PRESERVATION-WAVE2-COMBAT-RPG.md)
- **設計メモ**: [2026-12-20-B-308-p0-potions-design.md](../audits/2026-12-20-B-308-p0-potions-design.md)
- **ユーザー確定方針（2026-12-20 `B-305` 確定 1-A / 2-A / 3-A ＆ 統合後継続指示）**:
  1. `B-305`（`CB05` `fugu-combat` ＋ `CB101` `fugu-rpg`）の `main` 統合（`35af94be` / `25fe9b41`）完了を受け、直後の Wave 2B として **`LP10`（`fugu-potions`: `alchemy-progress.yml` / `alchemy-cauldrons.yml` 独立 2 正本）** を `B-308`（※`B-306` / `B-307` は並行レーン採番済み、`B-304` は計画監査待ちで `fugu-potions` Java 差分ゼロを確認済み）として実施する。
  2. **Store 原本保全（厳格読込 4 分類・ステージング一括切替・保存抑止・非上書き `.corrupt-<epochMillis>` 保全コピー・`fsync` 原子保存＋読戻し検証・世代フェンス）＋ 劣化時・保存失敗時の呼出元副作用ゲート（Companion 直接調合素材消費・物理 2×2 錬金炉の設置/撤去/素材投入/攪拌/瓶消費・虚偽の成功/XP/新発見/コンプ通知・劣化ストアからの報酬再試行や既存表示エンティティ誤削除の遮断）** まで実施し、新規操作ジャーナル（TSV/SQLite）は追加しない（2-A）。
  3. `AGENTS.md` 標準品質ゲート（計画書 → `Muse Ember 1.1 max` ファイル非重複並列委譲 → `Ember×3＋Savant×1` 独立 Read-Only パトロール `P0=0 / P1=0` → 単体テスト `--rerun-tasks` 全実行＋隔離スロット代表ライブ連続 2 回 PASS＋SHA-256 完全原状回復）で進行する（3-A）。

## ゴール

1. **`AlchemyProgressStore`（`plugins/FuguPotions/alchemy-progress.yml`）の原本保全（LP10 進捗正本）**:
   - `YamlConfiguration.loadFromString` の黙示型強制・`players` 節欠落時の無言空戻り・不正 UUID/非セクション/未知薬種の `continue` スキップ・例外時のみの `Files.move` 原本移動退避を全廃し、厳格読込 4 分類へ刷新する:
     - ①真の未作成（`!Files.exists(NOFOLLOW_LINKS) && !Files.isSymbolicLink`）または ②正規の空（`players: {}`）のみ空マップとして正常読込（`loadedSuccessfully=true`, `loadGeneration++`）。
     - ④劣化: 非通常ファイル/symlink、不正 UTF-8、0 バイト/空白/コメントのみ、重複キー（SnakeYAML `allowDuplicateKeys=false`）、root `{}` または `players` 以外の未知トップレベルキー、`players` 非マップ、非正規 UUID キー・大小無視重複 UUID キー、空または非マップの行、未知の行キー、各フィールドの型/範囲異常（負数・浮動小数・文字列・null 等）、`discovered` 非マップ・未知/非正規文字種の `PotionKind` キー・非整数または `< 1` の発見回数を 1 件でも検知した場合は全件不採用（稼働中メモリマップ不変、`loadedSuccessfully=false`, `loadGeneration=0L`）とし、既存通常ファイルには原本を一切移動・変更せず非上書き `.corrupt-<epochMillis>`（衝突時 `-1`, `-2`…、`CREATE_NEW`＋`FileChannel.force(true)`＋元バイト一致読戻し検証）保全コピーを作成する。
   - 保存（非同期 `writeExecutor`・同期 `trySaveSync()` / `saveSync()`・停止 `shutdown()`）を `ioLock -> lock` 単方向ロック階層と世代フェンス下で統一:
     - 空マップ保存時は正規空 `"players: {}\n"` を出力し、0 バイト自己遮断を防止する。
     - 一意一時ファイル `CREATE_NEW`（`tmpCreated` ガード）→ `FileChannel.force(true)` → 世代フェンス再確認 → `Files.move(..., REPLACE_EXISTING, ATOMIC_MOVE)`（非原子フォールバック廃止）→ 読戻しバイト完全一致検証（不一致または非同期書込失敗時は `markDegraded` で即 fail-closed 遷移し `writtenSeq` を進めない）。
     - 劣化時（`!loadedSuccessfully`）は `recordFuguBrew` / `recordVanillaBrew` / `tryToggleMinigame` / `toggleMinigame` / `markCompletionRewardClaimed` / `saveSync` / `shutdown` の全経路でメモリ汚染とファイル上書きを抑止する。`tryToggleMinigame` と `markCompletionRewardClaimed` は同期保存成否を検証し、失敗時はメモリ変更を完全ロールバックする。

2. **`AlchemyCauldronStore`（`plugins/FuguPotions/alchemy-cauldrons.yml`）の原本保全（LP10 設置正本）**:
   - `cauldrons` 節欠落時の無言空戻り・座標/向き欠落行や重複座標行の `continue` スキップ・不正 owner UUID の `null` 丸め・重複 ID のランダム再採番・非原子フォールバック書込・`writeAtomically` 成否未確認での `writtenSeq` 前進を全廃し、厳格読込 4 分類へ刷新する:
     - ①真の未作成または ②正規の空（`cauldrons: {}`）のみ空インデックスとして正常読込（`loadedSuccessfully=true`, `loadGeneration++`）。
     - ④劣化: 非通常ファイル/symlink、不正 UTF-8、0 バイト/空白/コメントのみ、重複キー、root `{}` または未知トップレベルキー、`cauldrons` 非マップ、空キー、非マップ行、未知の行キー、`id` 不一致/重複、`world` 欠落/空白、`x`/`y`/`z` 欠落/非整数、`facing` 欠落/非文字列/不正値（旧 B-187 向き欠落レコードも無言消去せず原本保全の対象として fail-closed 保護）、`owner` 存在時の非正規 UUID、`placed-at` 存在時の非整数/負数、ステージング上の炉空間重複（`hasOverlap`）を 1 件でも検知した場合はステージング全破棄（稼働中インデックス不変、`loadedSuccessfully=false`, `loadGeneration=0L`）とし、既存通常ファイルには非上書き `.corrupt-<epochMillis>` 保全コピーを作成する。
   - 空インデックス保存時は正規空 `"cauldrons: {}\n"` を出力する。
   - `put` / `tryPut` / `removeById` は `ioLock -> lock` 下で同期原子保存（`CREATE_NEW` `.tmp`＋`force(true)`＋世代フェンス＋非フォールバック `ATOMIC_MOVE`＋読戻し一致検証）を行い、劣化時または保存失敗時はメモリ上の全インデックスを完全ロールバックして `null` / `false` を返す。

3. **呼出元の副作用ゲートと 2 正本独立縮退（`FuguPotionsPlugin` / `AlchemyCauldronManager` / `AlchemyCompanionBridge` / `AlchemyCommand`）**:
   - **設置正本（`cauldronStore`）劣化・保存失敗時**:
     - `PotionsQolQueryBridge.isReady()` は `false`（`UNKNOWN` fail-closed）を維持する。
     - `AlchemyCauldronManager.start()` / `onEntitiesLoad()` / `handleEntityRightClick()` / `handleEntityLeftClick()` で未読込ストアを根拠にワールド内の錬金炉エンティティを削除しない。
     - `tryPlaceFurnace` は `BARRIER` 敷設および手持ち錬金炉アイテム消費より前に `cauldronStore.ensureHealthy()` と地域保護プローブと `cauldronStore.put(...)` 同期保存成功を確定させ、失敗時はワールドブロック変更ゼロ・アイテム消費ゼロで保護通知を返す。
     - `handleShiftLeftClick` / `removeFurnace` は炉内素材の返却（ゼロロスト救出）は維持しつつ、炉本体の撤去は `cauldronStore.removeById(...)` 同期保存成功後のみ `BARRIER` 撤去・アイテム返却を実行する（劣化・保存失敗時は複製返却を遮断）。
   - **進捗正本（`progressStore`）劣化・保存失敗時**:
     - 設置正本が健全であれば既設 2×2 錬金炉のブロック保護・QoL 保護はそのまま継続する（2 正本の独立性維持）。
     - `AlchemyCompanionBridge` の直接調合（`BREW_FUGU` / `BREW_VANILLA`）はインベントリ素材・瓶・精錬残滓の消費前に `progressStore.ensureHealthy()` を検査して拒否する。`TOGGLE_MINIGAME` も `tryToggleMinigame` 失敗時は虚偽の切替完了通知を出さない。
     - `AlchemyCauldronManager` の物理炉素材投入（右クリック `tryInsertHeldItem`・ドロップ吸収 `onDropItem`/`tryAbsorbDrop`）・攪拌開始（`startStirring`）は両ストア健全時のみ受け付ける。攪拌中に万一進捗ストアが劣化した場合は `completePot` が瓶消費前に投入素材を全返却し、虚偽の XP/新発見/ランクアップ/コンプリート通知・`tryRetryCompletionReward` を一切発火しない。
     - `AlchemyCommand`（`/alchemy toggle`・`/alchemy`・`/alchemy dex`・`/alchemy cauldron`）および Companion UI スナップショット通知欄で保護モード状態を明示し、偽成功通知や `0/23` 誤認を防ぐ。

## 非ゴール

- 破損 YAML の自動修復、新規管理コマンド・新規設定キー・新規操作ジャーナル（TSV/SQLite）の追加、既存の正常 YAML スキーマや `FAL1`/`FAK1` ワイヤ形式の変更。
- 稼働計画中 `B-304` の広場シード機能追加（`B-304` は未着工を確認済み。本バッチは最小・明確な境界で先行完了させる）。
- 作業ブランチ上での `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の編集（`main` 統合時に `merge` リース下で更新）。
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`slot-1`（`Desktop\26.2`）、`pins.json`、本番プレイヤーデータ、`secrets/`、`ai-worker/`、人 OP 名 5 名への接触。

## ロックした判断

| 項目 | 確定内容 |
|---|---|
| 読込4分類 | ①真の未作成（`!exists(NOFOLLOW) && !isSymbolicLink`）、②正規の空（進捗: `players: {}`、炉: `cauldrons: {}`）、③完全正常読込、④劣化（0バイト/空白/コメントのみ・不正UTF-8・構文破損・重複キー・root `{}`・未知キー・非UUID/重複UUID・型/範囲異常・向き欠落・炉重複・非通常ファイル/symlink）。④は稼働中マップ不変かつ `loadedSuccessfully=false` / `loadGeneration=0` で全保存を抑止。 |
| 旧0バイト空ファイル運用注意 | 旧 `YamlConfiguration.saveToString()` は 0 件時に 0 バイトを出力していたが、外部切り詰め破損とディスク上で区別不能なため厳格読込では fail-closed（④劣化＋`.corrupt-*` 保全）とする。配備時（検証スロット更新・`B-092`）に既存 0 バイトファイルがある場合は、真に 0 件であることを確認のうえ削除または正規空（`players: {}` / `cauldrons: {}`）へ初期化してから起動する。 |
| 保全コピー | 既存通常ファイルの④検知時は原本を一切移動・削除・変更せず、`CREATE_NEW`（衝突時 `-1`, `-2`…）＋ `FileChannel.force(true)` ＋ 元バイト一致読戻し確認で `<file>.corrupt-<epochMillis>` を作成する（旧 `.corrupt-*.bak` への `Files.move` は廃止）。 |
| ロック階層と原子保存 | 両ストアとも `ioLock -> lock` 単方向ロック階層でデッドロックを排除。一意 `.tmp` へ `CREATE_NEW`（`tmpCreated` ガード）書込 → `FileChannel.force(true)` → 世代フェンス再確認 → `Files.move(..., REPLACE_EXISTING, ATOMIC_MOVE)`（非原子フォールバックなし）→ 読戻しバイト完全一致検証（不一致時は `markDegraded`）。 |
| 並列実装・パトロール | 実装は `opencode-go/muse-ember-1.1#max` をファイル完全非重複の 2 レーンで並列委譲（指揮官の直接実装・自己検証禁止）。パトロールは新規 Read-Only 4 体（`Muse Ember 1.1 max` × 3 ＋ `SubQ Savant 1.4 max` × 1）で全員 `P0=0 / P1=0` 必須。 |

## 手順 / レーン分割（ファイル完全非重複）

1. **Lane 1（2 正本 Store 原本保全 — `opencode-go/muse-ember-1.1#max`）**:
   - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyProgressStore.java`
   - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronStore.java`
   - `fugu-potions/src/test/java/dev/fugu/potions/alchemy/PotionsB308StorePreservationTest.java`（新規）
2. **Lane 2（呼出元副作用ゲート＆プラグイン配線 — `opencode-go/muse-ember-1.1#max`）**:
   - `fugu-potions/src/main/java/dev/fugu/potions/FuguPotionsPlugin.java`
   - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCauldronManager.java`
   - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCompanionBridge.java`
   - `fugu-potions/src/main/java/dev/fugu/potions/alchemy/AlchemyCommand.java`
   - `fugu-potions/src/test/java/dev/fugu/potions/alchemy/PotionsB308CallerGatesTest.java`（新規）
3. **Lane 3（代表ライブシナリオ `B-238` 設備棚 lore ＆ `B-271` 購入受付停止ゲート同期 — `opencode-go/muse-ember-1.1#max`）**:
   - `distribution/live-test/scenarios/b187-alchemy-potions.mjs`（① `B-238` `86e05d2e` 設備棚 `VillagerTradeGui.equipmentDisplay` の現行 lore `設備・郵便でお届け` 厳格一致化、② 現行 `main` で `B-271` `VillagerPurchaseService.isPurchaseAcceptanceStopped() == true` により BUY クリック時に返る `購入受付を停止しています` ゲート応答＋残高不変検証＆`fugupotion givecauldron` による SELL 買取拒否検証の継続、および `B-309` 再開後の郵便受取フロー両対応。他並行 worktree で当該ファイル差分ゼロを確認済み）
4. **単体テスト全実行 & 独立パトロール 4 体（Read-Only・新規セッション）**:
   - `:fugu-potions:test --rerun-tasks --no-daemon` 全実行 PASS（JUnit XML 全スイート独立集計、失敗 0・エラー 0・skip 0）。
   - Patrol A（Ember）: `AlchemyProgressStore` 厳格読込・保全コピー・原子保存・並行/停止境界
   - Patrol B（Ember）: `AlchemyCauldronStore` 厳格読込・空間インデックスロールバック・QoL ブリッジ連携
   - Patrol C（Ember）: `AlchemyCauldronManager` / `AlchemyCompanionBridge` / `AlchemyCommand` / `FuguPotionsPlugin` 呼出元副作用遮断（＋Lane 3 シナリオ最小差分確認）
   - Patrol D（Savant）: 2 正本独立縮退・ロック順序・テスト XML 集計・ライブ証跡・保護境界横断監査
5. **隔離スロット連続 2 回ライブ検証 & 完全原状回復**:
   - 予約キュー経由で隔離スロット（`slot-2` または `slot-3`）を事前全バックアップ（SHA-256 マニフェスト）付きでステージし、代表錬金シナリオ `b187-alchemy-potions` **2 回連続 PASS**（1 回目で生成・保存された `alchemy-progress.yml` と正規空 `alchemy-cauldrons.yml` を 2 回目再起動で厳格読込し図鑑カウント増加・8 基設置撤去・リラ購入を通過、`fuguOrViaErrorCount=0`）＋ SHA-256 完全原状回復・リース解放。

## 完了条件

- [x] `:fugu-potions:test --rerun-tasks` 全単体テスト PASS（`fugu-potions` 138件・失敗 0・エラー 0・skip 0、下流 `fugu-villager-bridge` 309件（skip 3）・`fugu-raid` 714件 `--rerun-tasks` PASS）
- [x] 独立パトロール 4 体（Ember×3＋Savant×1）全員 `P0=0 / P1=0`（[2026-12-20-B-308-patrol.md](../audits/2026-12-20-B-308-patrol.md)）
- [x] 隔離スロット（`slot-2`）代表ライブテスト `b187-alchemy-potions` 2 回連続 PASS（`fuguOrViaErrorCount=0`）＋ 379 エントリ SHA-256 完全原状回復・リース解放（[2026-12-20-B-308-verification.md](../audits/2026-12-20-B-308-verification.md)）
- [x] 検証記録 [2026-12-20-B-308-verification.md](../audits/2026-12-20-B-308-verification.md) 作成済み、ユーザー承認後に `merge` リース＋`check-main-clean` 経由で `main` 統合・`CLOSED PASS` 化・`STATUS.md`/`NEXT-CONTEXT.md` 更新

## main 統合記録（2026-12-20）

- ユーザー承認を受け、`merge` リース `lease-4545483222c3` および `check-main-clean`（`clean=true`）確認のもと、`feat/b308-p0-potions`（`86e78552`）を `main` へ `--no-ff` 統合（マージコミット `9cdd8d48`）。
- 統合時点の `main` 先端は `bf0b559c`（`B-309`・`B-243d-1` 等統合済み）。`fugu-potions`・`distribution/live-test/scenarios/b187-alchemy-potions.mjs`・`distribution/configs/axminions/messages.yml` は `main` 側変更なしで自動マージ成功（競合ゼロ）。
- 計画書を `CLOSED PASS` へ更新し、[検証記録](../audits/2026-12-20-B-308-verification.md) §6 へ統合記録を追記、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を更新済み。
- 付随修復: `B-305` 統合記録の制御文字化け・未展開変数（`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` / `docs/audits/2026-12-20-B-305-verification.md`）をコミット `389a3c2d` で修復。

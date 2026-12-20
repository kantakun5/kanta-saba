# B-308 検証記録（じならし P0 原本保全 Wave 2B: LP10 fugu-potions）

- **作成日**: 2026-12-20
- **バッチ計画**: [B-308-P0-DATA-PRESERVATION-WAVE2B-POTIONS.md](../batches/B-308-P0-DATA-PRESERVATION-WAVE2B-POTIONS.md)
- **設計メモ**: [2026-12-20-B-308-p0-potions-design.md](2026-12-20-B-308-p0-potions-design.md)
- **パトロール記録**: [2026-12-20-B-308-patrol.md](2026-12-20-B-308-patrol.md)
- **起点 `main` コミット**: `25fe9b410366572b87e047ba8d765213bee2f6ef`
- **作業ブランチ / worktree**: `feat/b308-p0-potions`（`C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b308-p0-potions`）

---

## 1. 実装範囲サマリ（7変更ファイル＋新規単体テスト2本＋代表ライブシナリオ同期）

1. **LP10 `AlchemyProgressStore`（`plugins/FuguPotions/alchemy-progress.yml` 原本保全）**:
   - `YamlConfiguration.loadFromString` の黙示型強制・`players` 節欠落時の無言空戻り・不正行の `continue` スキップ・例外時のみの `Files.move` 原本退避を全廃し、厳格読込 4 分類へ刷新（①真の未作成 `!Files.exists(NOFOLLOW_LINKS) && !Files.isSymbolicLink`、②正規空 `players: {}`、③完全正常読込、④劣化 fail-closed `loadedSuccessfully=false` / `loadGeneration=0L`）。不正 UTF-8・0 バイト/空白/コメントのみ・重複キー（`allowDuplicateKeys=false`）・root `{}`/未知トップレベルキー・`players` 非マップ・非正規 UUID/大小無視重複 UUID・空行/未知行キー・型/範囲異常・`discovered` の未知/非正規 `PotionKind` と `< 1` 回数を 1 件でも検知したら全件不採用（稼働中マップ不変）。
   - 既存通常ファイルの④検知時は原本を移動・変更せず、非上書き `.corrupt-<epochMillis>`（衝突時 `-1`, `-2`…、`CREATE_NEW`＋`FileChannel.force(true)`＋元バイト一致読戻し検証）保全コピーを作成。非通常ファイル/symlink ではコピー非生成。
   - 保存を `ioLock -> lock` 単方向ロック階層と世代フェンス下で統一。空マップ保存は正規空 `"players: {}\n"` を出力し 0 バイト自己遮断を防止。一意一時ファイル `CREATE_NEW`（`tmpCreated` ガード）→ `FileChannel.force(true)` → 世代フェンス再確認 → 非フォールバック `ATOMIC_MOVE` → 読戻しバイト完全一致検証（不一致・`IOException`・非同期失敗時は `markDegraded` で即 fail-closed 遷移し `writtenSeq` を進めない）。
   - 劣化時は `recordFuguBrew` / `recordVanillaBrew` / `tryToggleMinigame` / `toggleMinigame` / `markCompletionRewardClaimed` / 同期・非同期保存 / `shutdown()` の全経路でメモリ汚染・ファイル上書きを抑止。`tryToggleMinigame` / `markCompletionRewardClaimed` は同期保存成否を検証し、失敗時はメモリ変更を完全ロールバック。`loadGeneration` は劣化を挟んでも単調増加。

2. **LP10 `AlchemyCauldronStore`（`plugins/FuguPotions/alchemy-cauldrons.yml` 原本保全）**:
   - `cauldrons` 節欠落時の無言空戻り・座標/向き欠落行や重複座標行の `continue` スキップ・不正 owner UUID の `null` 丸め・重複 ID のランダム再採番・非原子フォールバック書込を全廃し、厳格読込 4 分類へ刷新。非通常ファイル/symlink・不正 UTF-8・0 バイト/空白/コメントのみ・重複キー・root `{}`/未知キー・`id` 不一致/重複・`world`/`x`/`y`/`z` 整数必須・`facing` 必須（旧 B-187 向き欠落レコードも原本保全対象）・`owner` 正規 UUID・`placed-at` 非負整数・ステージング上の空間重複（`hasOverlap`）を検知したら全件不採用（稼働中 6 索引不変・`loadGeneration=0L`）＋非上書き `.corrupt-*` 保全コピー。
   - `.` を含む ID も SnakeYAML 直接直列化で往復可能とし、空インデックス保存は正規空 `"cauldrons: {}\n"` を出力。
   - `put` / `tryPut` / `removeById` は `ioLock -> lock` 下で同期原子保存（一意 `.tmp` `CREATE_NEW`＋`force(true)`＋世代フェンス＋非フォールバック `ATOMIC_MOVE`＋読戻し一致検証）を行い、劣化時・保存失敗時は全インデックス（byId / byWorld / byBlock / byProtected / byOwner / overlap）を完全ロールバックして `null` / `false` を返す。`tryPut` は空間重複を保存前に拒否。

3. **呼出元の副作用ゲートと 2 正本独立縮退（`FuguPotionsPlugin` / `AlchemyCauldronManager` / `AlchemyCompanionBridge` / `AlchemyCommand`）**:
   - **設置正本劣化・保存失敗時**: `PotionsQolQueryBridge.isReady()` は `cauldronStore` のみに委譲し `false`（`UNKNOWN` fail-closed）。`start()` / `onEntitiesLoad()` / `handleEntityRightClick()` / `handleEntityLeftClick()` / `shutdown()` で未読込ストアを根拠に既設錬金炉エンティティを削除しない。`tryPlaceFurnace` は `ensureHealthy()` → 保護プローブ → `cauldronStore.put(...)` 同期保存成功後に初めて `BARRIER` 敷設・3D 表示生成・手持ち消費を行う（失敗時はブロック変更ゼロ・消費ゼロ）。`handleShiftLeftClick` / `removeFurnace` は素材返却救出を維持しつつ、炉本体の撤去・アイテム返却は `removeById(...)` 同期保存成功後のみ実行。
   - **進捗正本劣化・保存失敗時**: 設置正本が健全なら既設炉のブロック保護・QoL 保護は継続（2 正本独立縮退）。`AlchemyCompanionBridge` の直接調合（`BREW_FUGU` / `BREW_VANILLA`）は素材・瓶・精錬残滓の消費前に `progressStore.ensureHealthy()` を検査して拒否。`TOGGLE_MINIGAME` は `tryToggleMinigame` 失敗時に虚偽の切替完了通知を出さない。物理炉の素材投入・ドロップ吸収・攪拌開始は両ストア健全時のみ受け付け、`completePot` は瓶消費前に再検査して劣化時は全素材返却・虚偽の XP/新発見/ランクアップ/コンプリート通知と `tryRetryCompletionReward` を遮断。`AlchemyCommand`・Companion UI スナップショット通知欄で保護モード状態を明示。
   - ヘッドレス単体テスト環境向けに `Material.isAir()` 等の `org.bukkit.Registry` 初期化を回避するヘルパー（`isAirMaterial` / `isItemMaterial` / `refinedIdOfSafe`）を追加。

4. **Lane 3 代表ライブシナリオ同期（`distribution/live-test/scenarios/b187-alchemy-potions.mjs`）**:
   - Step 8 の BUY スロット検出を `B-238` 現行設備棚 lore `設備・郵便でお届け` の単独厳格一致（商品名・価格・素材 `cauldron` との三条件）へ修正（旧 `買うだけ・買取不可` OR 条件を撤去）。
   - 現行 `main` の `B-271` 購入受付停止ゲート（`購入受付を停止しています`）時に残高不変を厳密検証し、`fugupotion givecauldron` で同一 PDC の錬金炉アイテムを付与して SELL 買取拒否を継続検証。購入受付再開後の購入完了＋`/fugu claim`＋SELL 買取拒否の両分岐に対応（`node --check` OK、独立 Re-Patrol C3 `PASS`）。

5. **新規単体テスト**:
   - `fugu-potions/src/test/java/dev/fugu/potions/alchemy/PotionsB308StorePreservationTest.java`（17 テスト）
   - `fugu-potions/src/test/java/dev/fugu/potions/alchemy/PotionsB308CallerGatesTest.java`（14 テスト）

---

## 2. 単体テスト検証（`--rerun-tasks`・UP-TO-DATE 0件）

- **対象・下流モジュール全再実行**:
  - 実行タスク: `:fugu-potions:test`、`:fugu-villager-bridge:test`、`:fugu-raid:test`（`--rerun-tasks --no-daemon`）
  - ログ: [unit-tests-b308-final.log](2026-12-20-B-308-evidence/unit-tests-b308-final.log)（SHA-256 `1B679636FFE0F92C691CCB623F5996E68B2CB088242B7D4FBE893646F8D8A73C`、`BUILD SUCCESSFUL`、27 tasks executed）
  - JUnit XML 集計（[junit-manifest.json](2026-12-20-B-308-evidence/junit-manifest.json)、SHA-256 `0555565B6454A5D552FDEF6DED7B07FD90C529C12B279BF45DDE85C91EEE0BEC`）:
    - `fugu-potions`: **16 suites / 138 tests / failures 0 / errors 0 / skipped 0**
      - 内訳: 既存 14 suites / 107 tests＋新規 `PotionsB308StorePreservationTest` 17 tests＋新規 `PotionsB308CallerGatesTest` 14 tests
    - `fugu-villager-bridge`: **37 suites / 309 tests / failures 0 / errors 0 / skipped 3**（既知環境依存の 3 件 skip、合格数には含めない）
    - `fugu-raid`: **69 suites / 714 tests / failures 0 / errors 0 / skipped 0**
  - 途中履歴（`unit-tests-b308-r1.log` は失敗、`unit-tests-b308-r2.log` は再実行成功）は最終集計に非参照。`junit-manifest.json` は final ログと実 JUnit XML にのみ紐付け。

---

## 3. S0 Preflight・隔離 `slot-2` ライブ検証（連続2回 PASS）と完全原状回復

- **S0 Preflight**: [preflight-local.json](2026-12-20-B-308-evidence/preflight-local.json)（SHA-256 `F677AF22A78DE9D53817FFD095F048952924CFFB794EEB886F01396E9B4D7A4C`、`passed=true`、`errorCode=OK`、`findings=[]`、target `slot-2`、`deploymentId=2f00687c…`）。
- **スロット選定と事前状態**:
  - 並行レーンが `slot-3` を使用中のため、予約キュー経由で隔離 `slot-2` を取得（予約 `res-d25a2e722ffc` / リース `lease-bdd90a13177b`）。
  - 実行前 prebackup マニフェスト: 379 エントリ・41 JAR・外部台帳 `C:\Users\12100f\AppData\Local\fugu-core-ledger\slot-2\restore-ledger.jsonl`（存在記録・SHA 取得）、`controller\desired-state.json` は `ACTIVE` / `dc7dd225…`。
  - `slot-2` 既存の `alchemy-progress.yml` 316 B（SHA-256 `C9D23438…`、実データ）は保持し、旧 0 バイトの `alchemy-cauldrons.yml` は正規空 `cauldrons: {}\n`（14 B）へ初期化して起動（計画書「旧0バイト空ファイル運用注意」に基づく検証スロット運用）。
- **先行失敗とシナリオ同期**:
  - 初回実行 `20261220-192811-custom-p60484-b187-alchemy-potions.json` は `pass=false`（Step 8 で `chat timeout`）。現行 `main` の `B-271` `VillagerPurchaseService.isPurchaseAcceptanceStopped()` が固定 `true` で「現在、購入受付を停止しています（受領確認の照合待ち）」を返す仕様に旧シナリオが未対応だったことが原因（`fuguOrViaErrorCount=0`、原状回復は完全）。
  - シナリオ Step 8 を上記 1-4 のとおり厳格一致＋B-271 ゲート分岐へ更新し、独立 Re-Patrol C2（P2-1）→ C3 `PASS`（`P0=0 / P1=0 / P2=0 / P3=2`）を確認後に再実行。
- **連続ライブ検証1回目**: `distribution/spikes/evidence/live-test/20261220-193944-custom-p64964-b187-alchemy-potions.json`（SHA-256 `6ECFFFE6E849DE271FCFB9F55EAC6E1E4BA3679F4407B4EE8B19E7F300B59008`）
  - **`pass=true`、全9ステップ PASS、`fuguOrViaErrorCount=0`、`nodeExit=0`**、`newErrorCount=2`（FuguProposalBridge DEVELOPMENT shared secret 警告と PlaceholderAPI cloud HTTP 524 のみで `fuguOrVia=false`/`notable=false`）。
  - 主な実機確認: `FuguPotions enabled mixes=13 kinds=23`、3D リソースパック HTTP 200（1259 entries, port 8265）、新ポーション属性・ミルク解除・ミニゲーム切替、2×2 錬金炉（`base=3, floor_protected=ok`、バニラ `swiftness`、Fugu `magnet(13->14, dex=4->4/23)`、返却＋2クリック回収 `0_entities`、既設保護・`b185_conflict=0`）、8 基上限と撤去、Lyla 購入は B-271 ゲート作動（`現在、購入受付を停止しています（受領確認の照合待ち）`、残高不変 `762194.67`）＋SELL 買取拒否（`この品は買い取れません`）。
  - 実行後ディスク: `alchemy-progress.yml` 316 B / SHA `996FE3A0…`（`xp: 1165, total-brews: 40, magnet: 14`）、`alchemy-cauldrons.yml` 14 B `cauldrons: {}\n`、`.corrupt-*` 0 / `.tmp` 0。
- **連続ライブ検証2回目**: `distribution/spikes/evidence/live-test/20261220-194303-custom-p52048-b187-alchemy-potions.json`（SHA-256 `7B2B902CA273E95E672EABD3D3E1B4743EA495C56FA2CA0561BBADF3D26558D1`）
  - **`pass=true`、全9ステップ PASS、`fuguOrViaErrorCount=0`、`nodeExit=0`**、`newErrorCount=2`（1 回目と同一の許容2件）。
  - 1 回目保存状態の引き継ぎを確認: 1 回目終了後の `alchemy-progress.yml` を厳格読込で通過し、`fugu=magnet(14->15, dex=4/23)`・`total-brews 40->42`・`xp 1165->1205` に更新。実行後ディスクは 316 B / SHA `79D62F29…`、`alchemy-cauldrons.yml` は 14 B 不変、`.corrupt-*` 0 / `.tmp` 0。
- **`slot-2` 完全原状回復 & リース解放**（[slot2-live-and-restore.json](2026-12-20-B-308-evidence/slot2-live-and-restore.json)、SHA-256 `6004F16DE0F20446ECCC69A1D823D3195CC5C5ED7332F60AF34E4A2CFAC81DFE`）:
  - `rollback-26.2.ps1`（`stage-20261220-193909`、33 ファイル＋`traders.yml` 等）で全プラグイン JAR・設定をステージ前へ巻き戻し。
  - 事前退避マニフェスト 379 エントリ・41 JAR・外部台帳 1 件を SHA-256 照合で完全復元し、`verifyMismatch=0` / `jarMismatch=0` / `strayAfter=0` / `rollbackOk=true`、`finalMaintenanceState=CLEAR` / `finalDesiredState=ACTIVE` / `finalDeploymentId=dc7dd225…` を確認。リース解放済み・一時退避フォルダ削除済み。
  - 復元後ディスク状態: `alchemy-progress.yml` は 316 B / SHA `C9D23438…`（実行前と同一）、`alchemy-cauldrons.yml` は prebackup 時点の 0 B / SHA `E3B0C442…`（空バイト列）へ復元。※JSON の `beforeRun1` はハーネスが正規空へ初期化した後（14 B / `cauldrons: {}\n`）の状態を記録しており、原状回復の照合基準は prebackup マニフェスト（`verifyMismatch=0`）である。次回 `slot-2` 起動時は計画書「旧0バイト空ファイル運用注意」に従い正規空初期化が必要（検証スロットのみ・本番影響なし）。
  - ステージ検証用に一時 LF 化した `distribution/configs/axminions/messages.yml` は実行後に `git checkout` で原状復元済み（コミット対象外）。

---

## 4. 独立パトロール結果（異種混成・全員 `P0=0 / P1=0`）

| パトロール | モデル | 判定 | 件数 |
|---|---|---|---|
| Re-Patrol A（`AlchemyProgressStore`） | `Muse Ember 1.1 max` | **PASS** | `P0=0 / P1=0 / P2=0 / P3=0` |
| Re-Patrol B（`AlchemyCauldronStore`） | `Muse Ember 1.1 max` | **PASS** | `P0=0 / P1=0 / P2=0 / P3=3` |
| Re-Patrol C（呼出元副作用ゲート） | `Muse Ember 1.1 max` | **PASS** | `P0=0 / P1=0 / P2=0 / P3=2` |
| Re-Patrol C3（Lane 3 シナリオ最終差分） | `Muse Ember 1.1 max` | **PASS** | `P0=0 / P1=0 / P2=0 / P3=2` |
| Re-Patrol D（異種横断監査） | `SubQ Savant 1.4 max` | **PASS** | `P0=0 / P1=0 / P2=0 / P3=3` |

- 詳細・初回パトロールからの修正経緯・残置 P3 一覧は [2026-12-20-B-308-patrol.md](2026-12-20-B-308-patrol.md) を参照。
- Re-Patrol D は実 JUnit XML の独立再集計、ライブ証跡 2 本の実ファイル SHA-256 一致、`slot2-live-and-restore.json` の復元検証、2 正本独立縮退、`ioLock -> lock` 単一方向ロック、保護境界（本番・`slot-1`・`pins.json`・`secrets/`・`ai-worker/`・`STATUS.md`/`NEXT-CONTEXT.md` 非変更）を確認済み。

---

## 5. 検証済み範囲と未実施・未検証の境界明記

- **ライブ検証済み**: Paper 26.2 全プラグイン同時起動（`FuguPotions enabled mixes=13 kinds=23`）、2×2 錬金炉設置・バニラ/Fugu 調合・返却/2クリック回収・既設保護/B-185 隔離・8 基上限・撤去、Lyla 購入 B-271 ゲート（残高不変）＆SELL 買取拒否、および `slot-2` 実データ `alchemy-progress.yml` の厳格読込と連続再起動を跨いだ原子保存（`b187-alchemy-potions` 連続2回完全 PASS、`fuguOrViaErrorCount=0`、`.corrupt-*`/`.tmp` 0）、正規空 `alchemy-cauldrons.yml` の厳格読込。
- **単体テストで検証（実機ライブでは未注入）**: 破損 YAML・0 バイト・不正 UTF-8・重複キー・非通常ファイル/symlink の注入と非上書き `.corrupt-<epochMillis>` 保全、空間重複（`hasOverlap`）拒否、`.` 含み ID 往復、保存失敗時の全索引/メモリ完全ロールバック、読戻し不一致・`IOException` 時の `markDegraded`、2 正本独立縮退、呼出元副作用ゲート（設置・撤去・素材投入・ドロップ吸収・攪拌・`completePot` 瓶消費前再検査・Companion 直接調合・コマンド/UI 保護表示・`PotionsQolQueryBridge` 遷移）。これらは `fugu-potions` 138 件（新規 17＋14 を含む、skip 0）と下流 `fugu-villager-bridge` 309 件・`fugu-raid` 714 件の非skip単体テストで検証済み。
- **未実施・未検証**: 実機破損注入ライブ、人間実クライアントでの目視確認、旧 0 バイト/旧空ファイルからの移行実機確認、QoL/既設炉保護の実機確認、`hasOverlap` 置換専用単体ケース、`.corrupt-*` 部分書込残骸、`completePot` 自動攪拌開始直後の微小競合（P3）。`slot-2` 復元後の `alchemy-cauldrons.yml` は実行前の 0 バイトへ戻っている（上記 §3 注記）。
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`slot-1`（`Desktop\26.2`）、`pins.json`、本番データ、`secrets/`、`ai-worker/`、人 OP 名 5 名への接触なし。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチ上では未編集（ユーザー承認後の `main` 統合時に `merge` リース下で更新）。

---

## 6. main 統合・クローズ記録（2026-12-20）

- ユーザー承認を受け、merge リース `lease-4545483222c3` および `check-main-clean`（`clean=true`）確認のもと、`feat/b308-p0-potions`（`86e78552`）を `main` へ `--no-ff` 統合（マージコミット `9cdd8d48`、統合時 `main` 先端 `bf0b559c`）。
- 統合は競合ゼロで完了（`fugu-potions`・`b187-alchemy-potions.mjs`・`messages.yml` は `main` 側変更なし）。計画書を `CLOSED PASS` へ更新し、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を更新済み。
- 付随修復: `B-305` 統合記録の制御文字化け・未展開変数（`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` / `docs/audits/2026-12-20-B-305-verification.md`）をコミット `389a3c2d` で修復。

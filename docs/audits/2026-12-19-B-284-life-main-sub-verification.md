# B-284 検証記録: 生活職 メイン／サブ格差（非メイン作業XP×0.5・高Lv報酬メイン限定・KantaLab生活職説明更新）

- **実施日**: 2026-12-19
- **状態**: `CLOSED PASS`（単体テスト・独立パトロール4体 P0/P1=0・ライブ2回連続PASS・実クライアントUI/Visual QA PASS・KantaLab公開反映確認・`main` 統合 `48b6be7f`・作業ブランチ `842be5d1` まで完了）
- **対象バッチ**: [B-284](../batches/B-284-LIFE-MAIN-SUB-DIFFERENTIATION.md)
- **ブランチ / worktree**: `feat/b284-life-main-sub-diff` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b284-life-main-sub-diff`（起点 `main` `4146c12e`）
- **外部反映先**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab 生活職カード B-245c 文面）
- **ユーザー依頼（2026-12-19）**: 「そもそもメインで職をもってるひとと片手間で何でもややって勝手にレベル上がってるひとの差をつけないとまずいなって思ってるんだが どうだろう」→ 案提示後「Bがいいな」「一日一回でいいよ そのまま進めて」

## 確定仕様（ユーザー選択 B）

- 全7職 Lv1〜100 維持（非メインも Lv100 到達可能）
- メイン2枠: 作業報酬・作業XP **+20%**（12,000 bps、現行維持）
- 非メイン: **作業XP ×0.5**（5,000 bps、新規）。**コイン報酬は100%のまま**（10,000 bps、従来どおり）
- 依頼の固定XP（初級250 / 中級600 / 熟練1,200 / 完走500）はメイン・非メイン共通で満額（変更なし）
- Lv40進化・Lv60マルチ特典はメイン限定（実効果は準備中）。Lv60/80/100マイルストーン報酬（12,000C/20,000C/35,000C）はメイン限定、Lv10/25/40（1,500C/3,500C/7,000C）は全職対象。マイルストーン受取機能自体は現行未実装のまま（表示・判定ルールのみ追加）
- メイン切替は現行の1日1回無料を維持（有料切替OFFのまま）
- 既存のレベル・XP・進行度は減らさず、凍結済み予約は旧値のまま。新規作業イベントから新XPルールを適用。DBスキーマ変更なし（`life_activity_parents.main_bps` はコイン倍率専用のまま、XPは `LifePayoutCalculator.xpBps` で分離）

---

## 1. 結果サマリ

| ゲート | 結果 | 内容 |
|---|---|---|
| 実装（サーバー・UI・シナリオ・KantaLab文面） | **完了** | `LifePayoutCalculator` に `xpBps`／非メインXP×0.5／マイルストーン純ルール、`LifeCompanionUiService` のstatus、Companion UI表記、ライブシナリオ6本の期待値、KantaLab B-245c文面 |
| `fugu-life-core:test` | **PASS** | **129 tests / 9 suites / failures=0 / errors=0 / skipped=0** |
| `fugu-life:test` | **PASS** | **462 tests / 55 suites / failures=0 / errors=0 / skipped=0** |
| `fugu-life:verifyLifeArtifacts` | **PASS** | `verdict: PASS failures=0`（lifeEntries=311 / coreEntries=2357） |
| `fugu-companion-client:test` | **PASS** | **905 tests / 136 suites / failures=0 / errors=0 / skipped=0** |
| `fugu-companion-fabric:test` | **PASS** | **516 tests / 78 suites / failures=0 / errors=0 / skipped=0**、`compileClientBotJava` PASS |
| 単体テスト合計 | **PASS** | **2,012 tests / 278 suites / 失敗0** |
| 独立パトロール 4体（ember×3＋subq-savant×1） | **P0=0 / P1=0** | A PASS（初回P2=2→修正）、B PASS（初回P2=2→修正）、C 初回FAIL（P1=1）→修正→再確認PASS（P2=2）、D 初回FAIL（P1=2）→修正→再確認PASS（P2=5） |
| ライブテスト `b245b-life-slice2b`（slot-3） | **PASS 2回連続** | Run1/Run2 とも `pass=true`・9/9ステップ・`fuguOrViaErrorCount=0`・`newErrorCount=1`（ProposalBridge DEVELOPMENT警告のみ）・config/properties/ops SHA一致 |
| 実クライアント UI（`b245c-life-ui -RequireCompanion`） | **PASS** | `reportPass=true`・`clientExitCode=0`・Companionゲート `verified=True`・スクリーンショット12枚（host 10＋peer 2）・`fuguErrors=0` |
| 実画面 Visual QA（`gemini-4-neon-high`） | **PASS** | スキル表記・左ドック表記・マイルストーンフッターを実クライアント画像で確認。**P0=0 / P1=0**（既知の省略P2のみ） |
| KantaLab Platform | **PASS** | `pytest` **254 passed**・`node --check lab.js` PASS、B-245c 文面更新（B-245c差分のみ、17キャプション・他feature・他レーン不変） |
| 検証スロット復元（slot-3） | **PASS** | バックアップ 2,437ファイル / 2,227,564,353 B。最終復元 **ok=2437 / total=2437 / diff=0 / missing=0 / extra=0**、FuguLife.jar/データなし、lease解放済み |
| 保護対象 | **未接触** | 本番・`pins.json`・本番DB/playerdata・`secrets/`・`.env` 値・ゲーム本体/リソースパック未変更。`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は作業ブランチ未編集 |

---

## 2. 実装内容

### 2.1 サーバー／コア（`fugu-life-core` / `fugu-life`）

- `LifePayoutCalculator`:
  - 既存の `MAIN_BPS=12_000` / `NON_MAIN_BPS=10_000` / `mainBps(isMain)` は**コイン倍率用**として維持。
  - 新規 `NON_MAIN_XP_BPS=5_000` / `xpBps(isMain)`（メイン12,000・非メイン5,000）を追加し、コイン計算の `calculatePayout` ではなく `calculateWorkXp` のみ `xpBps` を使用。端数は既存 `xp_carry_rem`（0〜9,999）で繰越。`calculateWorkEvent` のXPと `reservedRune = gainedXp*30/100` が連動。
  - 新規 `isMainOnlyMilestoneLevel(level)`（**60/80/100のみtrue・例外なし**）と `isMilestoneAllowedForJob(level, isMain)`（10/25/40は全職true、60/80/100はメインのみtrue、非マイルストーンはfalse）。
- `LifeActivityService`: ロジック変更なし。`life_activity_parents.main_bps` は従来どおりコイン倍率（10,000/12,000）を保存し、凍結済み予約・再送・バックフィルは既存どおり予約値を正本とする。`ParentRow.mainBps` と受理箇所に「コイン倍率専用・XPは `xpBps` 別計算・`main_bps` からXP再計算禁止」のJavadoc/コメントを追加（+11行・コメントのみ）。
- `LifeCompanionUiService.buildStatePages`: マイルストーンstatusを未達→0、到達済みでもメイン専用Lv（60/80/100）かつ非メイン→0、それ以外の到達済み→1へ変更。受取処理（`MilestoneClaim` → `handleDisabled`/`FEATURE_DISABLED`）は既存の無効状態を維持。
- 依頼固定XP（250/600/1,200/500）は `QuestClaimService` の `rewardXp` 直接使用経路で倍率なし・変更なし。
- テスト: 非メインXP半減・コイン不変・メイン+20%不変・端数繰越（3XP→gained 1,2,1,2 / carry 5,000→0）・`mainBps`/`xpBps` 分離・マイルストーン純ルール・非メインLv100到達時のLv10/25/40=1、Lv60/80/100=0、メインは全段階1、未達=0を検証。既存テストの非メイン期待値を新仕様へ更新し、Lv跨ぎシードも整数論に合わせ再計算（Lv25/40/100跨ぎの意味は維持）。

### 2.2 UI（`fugu-companion-client` / `fugu-companion-fabric`）

- `LifeScreenModel`: `LifeRosterView.mainTagLabel()`（`（メイン +20%）` / `（サブ XP 50%）`）、`mainSlotTagLabel()`（`（メイン1 +20%）`等）、`MilestoneRowView.mainOnly(...)` / `statusLabel(...)`、`isMainOnlyMilestoneLevel`（**`level == 60 || level == 80 || level == 100`** の厳密一致）を追加。
- `FuguLifeScreen`:
  - スキル＆熟練ヘッダーを `（メイン +20%）` / `（サブ XP 50%）` へ変更。右側の「進化形は Lv40＋メイン」と幅計算し、収まらない場合のみ肩書→Lvを落としてタグを切らない。
  - 左ドックのメイン枠2行目を `見習い（メイン1 +20%）` 形式に変更（幅に応じ括弧なし短縮フォールバック、切れ防止）。
  - 実績＆マルチ特典: 非メイン到達済みLv60/80/100（server status=0）を `メイン限定` と表示。Lv10/25/40未達・メイン到達済みは従来どおり。受取無効（claimable=false）は維持。フッターを `1-6 / 42 ホイール Lv60/80/100はメイン限定 工房Wave4予定` に短縮共存（`LifeMilestoneScrollMath.MAIN_ONLY_FOOTER_NOTE`）。
- テスト: タグ文言・mainOnly判定（60/80/100肯定、59/61/70/79/81/99/101/0/-1否定、Lv70仮行がロック中）・フッター定数を追加。既存テストの削除・緩和なし。

### 2.3 ライブシナリオ（`distribution/live-test/scenarios/`）

- `b245b-life-slice2b.mjs`: 非メインLv1の期待値を更新（石3個 jobXp=6、精錬 `miner_smelt` 600C不変・XP 8→4・rune 2→1、醸造 `alch_brew` 1800C不変・XP 24→12・rune 7→3、反ファーム後自然石 +2）。依頼は 400,000 minor=4,000C・固定XP1,200・rune360不変。
- 他シナリオも同じ仕様変更に追随: `b245b-life-slice1.mjs`・`b245b-life-slice2a.mjs`（`4*goal`→`2*goal`等）、`b245b-life-slice3.mjs`（全職canonical XP半減、家畜の繰越7/8/7を厳密化、コイン不変）、`b245b-life-slice4-fishing.mjs`（魚レア度XP 9/19/41/75/110、コイン不変）、`b268-boss-life-unlock.mjs`（非メインのボス加工XP `floor(base*5000/10000)`、メイン+20%維持）。全6本 `node --check` PASS（ライブ実行は slice2b のみ）。

### 2.4 KantaLab 生活職カード（外部 Platform、B-245c）

- バックアップ: `%LOCALAPPDATA%\Temp\opencode\b284-kantalab-backup\`（collector.py / test_collector.py / test_ai_search.py）。外科的編集のみ・全体復元なし。
- `collector.py` の `_CURATED_BATCH_FEATURES["B-245c"]` の `title` / `summary` / `detail` / `specs` を詳細化:
  - 生活職＝戦わずに稼ぐ7職であること、7職ごとの仕事内容（採掘師／農林料理師／漁師／鍛冶職人／錬金術師／建築士／探検家）、現行で動いている範囲と準備中の区別
  - メイン2枠 +20%／非メイン作業XP50%（コイン不変）、依頼固定XPは共通満額、Lv40進化・Lv60マルチはメイン限定（**実効果は準備中**）、Lv60/80/100マイルストーンはメイン限定（受取機能は準備中）、Lv10/25/40は全職、メイン切替1日1回無料
  - ギルド依頼3枠（初級1,000C＋250XP／中級2,500C＋600XP／熟練4,000C＋1,200XP／完走追加2,500C＋500XP、合計10,000C税引前、東京02:00更新、受取即時反映、**リロールは準備中**）、5タブ、生活HUD、同意フロー、戻り導線、17点メディア内訳
- 独立パトロール D の初回 P1（依頼リロールを現行機能と誤記／Lv60マルチ特典・Lv40進化の実効果を断定）を是正済み。テストの B-245c 期待フレーズも追随。
- 17メディア・キャプション・他feature・他レーン変更・`lab.js`/`lab.css`/`index.html`/`ai_search.py` は未変更。公開安全禁止語・内部名・パス・ポート・バッチIDなし。
- Platform `pytest` **254 passed**、`node --check lab.js` PASS。

---

## 3. 独立パトロール（Read-Only 4 体）

| 班 | モデル | 観点 | 初回結果 | 指摘対応と最終状態 |
|---|---|---|---|---|
| A | Muse Ember 1.1 Max | core XP計算・マイルストーン純ルール・DB互換 | **PASS**（P0=0/P1=0/P2=2） | コイン/XP倍率分離・凍結予約・固定XP不変・端数繰越を確認。P2 2件（コメントの繰越説明、境界79/81追加）を修正 → PASS |
| B | Muse Ember 1.1 Max | サーバー統合・テスト・ライブシナリオ | **PASS**（P0=0/P1=0/P2=2） | マイルストーンstatus、二重半減なし、テスト実効性、slice2b期待値を確認。P2-1（他5シナリオの旧期待値）→全件更新、P2-2（コメント誤記）→修正 → PASS |
| C | Muse Ember 1.1 Max | Companion UI表記・レイアウト・テスト | **FAIL**（P0=0/**P1=1**/P2=2） | P1-1: `isMainOnlyMilestoneLevel` が `level >= 60` でコア仕様と不一致 → `level == 60 || 80 || 100` の厳密一致へ修正、否定境界テスト追加。**再確認 PASS（P0=0/P1=0/P2=2受容）** |
| D | SubQ Savant 1.4 Free Max | 敵対的横断・KantaLab文面・計画整合 | **FAIL**（P0=0/**P1=2**/P2=7） | P1-1 依頼リロールを現行機能と誤記→削除し準備中へ、P1-2 Lv60マルチ・Lv40進化の実効果断定→準備中明記、P2-2 `main_bps`コイン専用コメント追加、P2-7 ユーザー確認・既存非メイン高Lv移行を計画書へ明記。**再確認 PASS（P0=0/P1=0/P2=5）** |

### 残置 P2（非ブロッキング）

1. スキルヘッダーの `メイン +20%` は作業報酬・XP両方、`サブ XP 50%` はXPのみで対象名詞が非対称（KantaLab詳細文で補完。仕様文言維持として受容）。
2. `LifeMilestoneScrollMathTest` のソース文字列検証は画面組み立ての完全検証ではない（述語・ラベルは単体テストで実効検証、実画面はVisual QAで担保）。
3. KantaLab B-245c detail が単一段落（可読性改善は将来課題）。
4. メイン限定レベル定数が core と client で重複（両方テストで厳密一致を担保。共有契約化は将来課題）。
5. マイルストーン行はメイン到達時に「受取可能」表示・受取ボタン有効のまま（受取機能自体は既存どおり `FEATURE_DISABLED`。KantaLab文面では受取準備中と明記。UIフッターへの準備中注記は将来課題）。
6. 依頼タブの「リロール」ボタンはACTIVEかつ未使用時に有効表示だが、押下するとサーバーが `FEATURE_DISABLED` を返す（既存UI。KantaLab・計画書は準備中と明記。UI側の無効表示化は将来課題）。

---

## 4. ライブテスト・実クライアント検証・Visual QA

### 4.1 ライブテスト（`b245b-life-slice2b`・slot-3・2回連続PASS）

- 証跡: [live-test-run1.json](./2026-12-19-B-284-evidence/live-test-run1.json)（元 `20261219-162845-custom-p22172-b245b-life-slice2b`） / [live-test-run2.json](./2026-12-19-B-284-evidence/live-test-run2.json)（元 `20261219-163038-custom-p46832-b245b-life-slice2b`）
- 両Runとも `pass=true`・**9/9ステップPASS**・`fuguOrViaErrorCount=0`・`newErrorCount=1`（`FuguProposalBridge` DEVELOPMENT secret 警告のみ）・`propertiesByteMatch=true`・`opsJsonMatch=true`・`configByteMatch=true`。
- 実測（両Run同値）:
  - Step 3: 自然石3個採掘で **jobXp=6**（非メインLv1・1個2XP）、依頼slot2 COMPLETED、`LIFE_PAY` 3行 CONFIRMED gross=net=900、treasury=0（コイン不変）。
  - Step 4: 依頼受取 400,000 minor（4,000C）CONFIRMED、固定XP1,200・ルーン +360（1200の30%・変更なし）。
  - Step 6: 設置石破壊は記録なし（parents 3→3・jobXp6→6）、直後の自然石で parents=4・**jobXp=8（+2）**・LIFE_PAY CONFIRMED。
  - Step 7: outbox 5行すべて CONFIRMED・treasury_minor=0。
  - Step 8: 手動精錬 `miner_smelt` count=1・`main_bps=10000`・claims=`COIN_PAYOUT,JOB_XP,RUNE_XP`・LIFE_PAY **gross=net=600** CONFIRMED・treasury=0・MINER total_xp **8→12（+4）**・ルーン life-xp **+1**・iron_ingot所持。
  - Step 9: 手動醸造 `alch_brew` count=1・`main_bps=10000`・claims=`COIN_PAYOUT,JOB_XP,QUEST_PROGRESS,RUNE_XP`・LIFE_PAY **gross=net=1800** CONFIRMED・treasury=0・ALCHEMIST total_xp **0→12（+12）**・依頼slot1 progress 0→1・ルーン life-xp **+3**・potion所持。
- ハーネス前提（製品コード起因ではない）: `FuguLife.jar`（B-284ビルド）をslot-3へステージ、`b245b-life-slice2b` overlay適用、各Run前にベースライン復元＋`claim-proofs-anchor.json`/`claim-proofs.db`/`evidence/last-claim.json` と外部台帳・bot1の高所セーブデータを削除して初期化。Run後に完全復元。初回試行は`claim-proof lineage partial`とbot高所落下で失敗→上記準備で2回連続PASS。

### 4.2 実クライアント UI 検証（`b245c-life-ui -RequireCompanion`・slot-3）

- 最終PASS: `20261219-164626-slot-3-p45536-b245c-life-ui`、`reportPass=true`・`clientExitCode=0`・`companionGateVerified=true`・`fuguErrors=0`・スクリーンショット12枚（host 10＋peer 2）。ホスト／ピアのreportは [real-client-report.json](./2026-12-19-B-284-evidence/real-client-report.json) / [real-client-peer-report.json](./2026-12-19-B-284-evidence/real-client-peer-report.json)、[summary.json](./2026-12-19-B-284-evidence/real-client-summary.json)、画像は [real-client/](./2026-12-19-B-284-evidence/real-client/)。
- 確認ステップ（host 19/19 PASS・peer 7/7 PASS）: `join_life_mode`、`peer_ready_flag`、`life_screen_open`、`life_tab_roster`、`main_job_toggle_crown`（メイン職設定）、`life_tab_skills`、`life_tab_quests`、`life_tab_economy`、`life_tab_milestones`、`direct_command_button`、`life_reopen_after_direct`、`esc_close`/`esc_reopen_same_version`、`life_vfx_hud_overlay`（sonarPoints=5/wandCells=3）、`hud_layout_life_hud`（11パート）、`peer_consent_approve`、`consent_caster_status`、`back_to_menu`、`cleanup`。
- ハーネス前提（slot-3のみ・復元済み）: `FuguLife.jar`ステージ、`verification-fixture: true`（`/life vfx`・同意検証コマンド用）、テストスロットのbot高所セーブ削除、`FuguPlayerUx/onboarding.yml` の peer `welcome-state` を一時 `SKIPPED_EXISTING` へ変更（既存 `OFFER_PENDING` によるWelcomeGuideScreenがpeerの同意画面を塞ぐのを回避。ベースラインへ復元済み）。製品コードは未変更。途中試行は fixture未設定/bot高所/onboarding待ちで失敗しており製品差分起因ではない。

### 4.3 Visual QA（実クライアント画像・`gemini-4-neon-high`）

- `02-life-tab-skills.png`: ヘッダー左に「採掘師 Lv1 見習い（メイン +20%）」、右に「進化形は Lv40＋メイン」、2行目に生活技キー表示を確認。重なり・文字切れ・はみ出しなし → **PASS（P0=0/P1=0/P2=0）**。
- `06-life-reopen.png`: 左ドックに「採掘師 Lv1」「見習い（メイン1 +20%）」「0/120 XP」「メイン未設定（2枠目）」を確認。重なり・枠外なし。既知の省略文字切れ（生…／収支・税・…／実績＆マル…／/alche…）はP2 → **PASS（P0=0/P1=0/P2=4）**。`01-life-tab-jobs.png` は王冠トグル前の撮影で「メイン未設定」表示（仕様どおり）。
- `05-life-tab-milestones.png`: フッター「1-6 / 42 ホイール Lv60/80/100はメイン限定 工房Wave4予定」が全文化けせず表示され、余白あり・重なりなし → **PASS（P0=0/P1=0/P2=0）**。

---

## 5. 検証スロット復元・保護対象

- 使用スロット: `slot-3`（2,437ファイル / 2,227,564,353 B を `%LOCALAPPDATA%\Temp\opencode\b284-slot3-backup` へrobocopy `/MIR`＋SHA-256マニフェスト保存）。Run間・最終で復元し、最終 **ok=2437 / diff=0 / missing=0 / extra=0**、FuguLife.jar・FuguLifeデータなし、外部台帳削除、一時バックアップ削除。lease `lease-aff20bd3566e` は解放済み。
- 保護対象: 本番 `26.2 - コピー`、`pins.json`、本番DB/playerdata、`secrets/`、`.env`値、ゲーム本体・リソースパックは未接触・非出力。人OP名・検証ボット以外の操作なし（ボットは `fugubot1`/`fugubot2` のみ）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチ未編集。

---

## 6. `main` 統合・公開確認

- **main 統合**: merge lease `lease-f58fe0390eda` 取得。`main`（当時 `a3577666`、他レーン未追跡2件は未接触）へ作業ブランチコミット `842be5d1` を `--no-ff` で統合 → **統合コミット `48b6be7f`**。競合なし。
- **共有 mc-live-hub `:8002` 再起動**: `start-mc-live-hub-only.ps1 -Restart -RepoPath <main>` で `:8002` のみ再起動（新PID 35272/31976、16:52:51起動）。他Platformサービス（site_hub `:8780` PID 25384/19088）はPID・起動時刻とも不変、`.env` 未変更。
- **公開API確認（`https://knt5.com/api/lab/catalog`）**: feature_count **71**、先頭3件 `feat-life-jobs-real-showcase:17` / `feat-six-job-real-showcase:15` / `feat-boss-latest-real-showcase:20`。生活職 feature は新タイトル「戦わずに稼ぐ全7職…」、summary/detail/specs に7職の仕事内容・メイン2枠+20%・サブ作業XP50%（コイン不変）・依頼固定XP共通・Lv60/80/100メイン限定・受取準備中・リロール準備中・Lv40/60実効果準備中を確認。sanitizer違反なし。公開E2E（`kantalab-e2e-b274.mjs --baseUrl=https://knt5.com --repoMode=main-after-B284`）**`ok:true`**：先頭3カード（全17件/全15件/全20件）、ドロワー全サムネイル17/15/20、ライトボックス全件、アニメーション一覧18本、壊れ画像0、横溢れ0、コンソール/ページ/HTTP/失敗リクエスト0。
- **Platform**: `pytest` 254 passed（フル実行）、`node --check lab.js` PASS。B-245c 文面は他feature・他レーン・17キャプションを変更せず、バックアップとの差分は当該ブロックとテスト期待語のみ。
- **KantaLab**: `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を main 側で更新し、計画書CLOSED化・監査ログ更新をコミット。片付け（merge lease解放・`lane-done`・worktree/ブランチ削除）を実施。

## 7. 残課題・注意

- 既存プレイヤーで非メインのままLv60/80/100に到達済みの職は、レベル・XPを保持したまま高Lvマイルストーン表示が `CLAIMABLE` → `LOCKED`（メイン限定）になる。仕様変更としてリリースノート／STATUS に記載する。
- マイルストーン受取機能・依頼リロール・Lv40進化/Lv60マルチの実効果・14アクティブ技・同意実スキル接続・建築ワンド実施工・フィールド修理/錬金共鳴は引き続き準備中（本バッチの範囲外）。
- 前項 §3 の残置 P2 6件は非ブロッキング。将来の Wave C 等で整理する。
- 他レーン B-275/B-278 等の Platform 共有変更は保持（全体復元なし）。KantaLab公開反映は `main` 統合後の共有 `:8002` 再起動・公開API確認で記録する。

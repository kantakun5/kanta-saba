# B-287 冒険ガイド 検証記録

- 実施: 2026-12-19（指揮官セッション `ses_d72a229faffeDu4Ih2uxhl6SBa`）
- ブランチ: `feat/b287-tutorial-guide`（worktree `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b287-tutorial-guide`）
- 基準 `main`: `6509c10b`
- 計画書: [B-287-ADVENTURE-GUIDE.md](../batches/B-287-ADVENTURE-GUIDE.md)（CLOSED）
- 設計: [2026-12-19-B-287-tutorial-guide-design.md](2026-12-19-B-287-tutorial-guide-design.md)
- パトロール: [第1回](2026-12-19-B-287-patrol-1.md) / [第2回](2026-12-19-B-287-patrol-2.md) / 追補（本文 §3）
- Visual QA: [2026-12-19-B-287-visual-qa.md](2026-12-19-B-287-visual-qa.md)
- 状態: **完了（コード・検証・記録・main統合済み `f37d492d`）**。詳細は本文 §8

---

## 1. 実装サマリ（ユーザー確定仕様との対応）

- カスタム実績タブ「ふぐ冒険ガイド」: ルート `fugu:guide/root`（報酬対象外）＋7章×（3ステップ＋章完了1）＝**29ノード登録（うち報酬対象28）**。
- 新実績報酬は既存 `achievement-cover-all`／`achievement-defaults.other` 経路: **1件=300.00コイン＋Commonガチャチケット1枚**（全章達成時 合計8,400.00コイン＋Common28枚）。既存バニラ実績・既存報酬額・冪等キー・バックフィルは不変。
- 進行は `plugins/FuguPlayerUx/guide.yml`（schema 1・単一ライターatomic・`flushSync`）で独立管理。**遡及なし**（保存済み状態のcriteria再同期のみ）。全21ステップは再実行可能な成功行動。
- 表示: 実績新タブ＋`/guide`チェストGUI（トップ＋章詳細）＋`/guide ui` Companion専用 `AdventureGuideScreen`（`fugu:guide_s2c` FGS1 v1）＋`/menu` settings `adventure_guide`＋`/kasegi` WALKカード。既存 B-239 オンボーディングは不変。
- フック: 21ステップを各プラグインの成功確定点へ `AdventureGuideSignals.markStep`（try/catch Throwable、ガイド不在/無効時 no-op）。旧ライブオークション `/auction sell` 経路も追加対応。
- ステージ/マニフェスト: `distribution/manifests/platform-s0-s3.json` FuguCore sha256（main統合後）`f76d54097622dce4b470f2814fb6f8dccac0e6fc5118f62e409bb3596084bd51` / deploymentId `46b047bdd1ec14bdbd9fa0500d97bd2b859fc9ff78f316d43d2b7f72c85a568f`（`compute-deployment-id.ps1` 出力と一致）。統合前検証時は `98c16be2…` / `72b566ca…`（どちらも preflight PASS 確認済み）。

## 2. 単体テスト・ビルド（最終コード）

- 実行: 全19モジュール `cleanTest`→`test`、`:fugu-companion-fabric:compileClientJava`、`:fugu-companion-fabric:compileClientBotJava`、`:fugu-life:verifyLifeArtifacts`（`--no-daemon --continue`）。
- 結果: **BUILD SUCCESSFUL / 6,082 tests / failures 0 / errors 0 / skipped 1（既知）**（統合前コード。main 取り込み後は §8 のとおり **6,602 tests / failures 0 / errors 0 / skipped 2**）。
  - 内訳: `fugu-core-api` 286、`fugu-core-plugin` 388（skip 1）、`fugu-player-ux` 214、`fugu-command-hub` 80、`fugu-companion-client` 935、`fugu-companion-fabric` 557、`fugu-combat` 313、`fugu-life` 463、`fugu-cooking` 318、`fugu-fishing` 86、`fugu-rpg` 377、`fugu-raid` 631、`fugu-villager-bridge` 193、`fugu-auction` 53、`fugu-market` 136、`fugu-gacha` 309、`fugu-lounge` 459、`fugu-jukebox` 82、`fugu-enchant-bridge` 202。
  - `verifyLifeArtifacts`: `verdict: PASS failures=0`。
- ログ: [2026-12-19-B-287-unit-tests.txt](2026-12-19-B-287-unit-tests.txt)
- カスタム実績実機確認: Paper 26.2 起動ログ `B-287 guide advancements registered=29 total=29 skippedExisting=0`、`achievement reward ok player=fugubot1 advancement=fugu:guide/ch1/goal minor=30000 ticket=COMMONx1 replay=false` 等を確認。

## 3. 独立パトロール

- **第1回**（独立4体: Ember×3＋SubQ Savant×1）: P0=0 / P1=2 / P2=11。Fix-1〜4で全P1・P2解消（残P3は記録）。詳細 [2026-12-19-B-287-patrol-1.md](2026-12-19-B-287-patrol-1.md)。
- **第2回**（再パトロール独立4体）: **全4体 PASS（P0=0 / P1=0）**。追加検出のP2（シナリオ偽FAIL競合、Villager設備クラシック購入オフライン時、単体テスト証跡、loadAdvancement null検査）も修正・再テスト済み。詳細 [2026-12-19-B-287-patrol-2.md](2026-12-19-B-287-patrol-2.md)。
- **追補パトロール**（再パトロール後の追加修正: 旧ライブオークション出品フック＋テスト、シナリオ残高集計、manifest）: **PASS（P0/P1/P2なし、P3のみ）**。`fugu-auction` の `sell()` 成功確定点（保存成功・告知後）でフックされ失敗経路は早期return、manifest sha/deploymentId一致を確認。
- **Visual QA 修正後の追加差分**（`GuideChestGui` タイトル色、clientBot 撮影手順）: 単体テスト追加＋実クライアント再撮影・再判定で確認（§5）。

## 4. 2-Bot ライブ検証（`b287-adventure-guide`、slot-3）

実行: `live-test.ps1 -Scenario b287-adventure-guide`（`slot-3` 予約キュー経由、最終ステージ: FuguCore `98c16be2…` / deploymentId `72b566ca…`、最終コード）。**fresh → persisted の2回連続 PASS**。
1. **fresh実行（1回目）: PASS** — `20261219-211641-slot-3-p48900`（[evidence](2026-12-19-B-287-evidence/live-fresh-run1.json)）
   - 登録29ノード、初期 `/guide status` 0/21・next=`ch1/menu`（遡及なし）、B-239スナップショット受信
   - ch1（menu ack / kasegi / combat_mode / goal）・ch2（loginreward / daily / achievements / goal）の全インライン検証PASS
   - 冪等再実行: guide報酬行（replay問わず）0件、残高/yml/status不変
   - 任意ステップ到達 10/15（合計16/21）: ch3/fish, ch4/combat_skill, ch4/hunt_hit, ch5/auction, ch5/market, ch6/gacha, ch6/lounge, ch6/jukebox, ch7/hunt_defeat, ch7/forge
2. **persisted実行（2回目）: PASS** — `20261219-212515-slot-3-p5300`（[evidence](2026-12-19-B-287-evidence/live-persisted-run2.json)）
   - 進行16/21・yml/goals保持を確認、再実行で新規ガイド報酬なし、2回連続PASS
- 環境要因の既知エラー1件/run: `[FuguProposalBridge] ... DEVELOPMENT shared secret`（`fuguVia=0`、シナリオPASSを阻害せず）。
- 備考: 検証途中のfreshリセットでは検証スロットのclaim-proof台帳とCore DB操作行の不整合を検知したため、検証スロットのテストデータ初期化時にclaim-proof台帳もバックアップ退避して再初期化した（本番・コードには影響なし）。
- **未到達（5件・必須ではない任意ステップ）**: `ch3/cook`（検証台のまな板設置タイムアウト）、`ch3/life`（検証台の採掘配置が生活職判定に乗らず）、`ch4/raid_enter`（`/raid start tier1 <seed>` 実行後の未検出、環境条件未確認）、`ch5/shop`（新規プレイヤーの商人未解放による売却タイムアウト）、`ch7/pet`（アレイ契約チャット未観測）。いずれもコード経路のフックは単体/ソース契約テストで固定済みだが、**ライブ実到達は未検証**として明記する（失敗ではなく検証環境の準備不足/タイムアウト）。

## 5. 実クライアント検証・Visual QA（最終コード）

### 実クライアント `adventure-guide-ui -RequireCompanion`（slot-3、2回連続 PASS）
- Run1: `20261219-213146-slot-3-p39644`（[report](2026-12-19-B-287-evidence/real-client-run1/report.json)、7 PNG）
- Run2: `20261219-213251-slot-3-p13512`（[report](2026-12-19-B-287-evidence/real-client-run2/report.json)、7 PNG）
- 両Run: `reportPass=true` / `fuguErrors=0` / `COMPANION_GATE verified=True gateEnabled=True configureAccepted=True legacyFailOpen=False` / `companion-required=true` 一時切替復元SHA一致・props/ops/config復元一致。
- 撮影済み画面（2Run×7枚）: `/guide`チェストGUIトップ、同 章詳細（第1章）、Companion「冒険ガイド」画面（第3章自動選択・第2章切替・第7章相当）、`/menu settings`（冒険ガイド導線表示）、`/kasegi` WALK（冒険ガイドカード）。
- 撮影前にカーソルを隅へ退避しツールチップ除去、`/menu` は `settings` タブで撮影（Visual QA P1対応）。
- **SKIP/未検証**: 実績画面の新タブ（`AdvancementsScreen` を clientBot で開けず `advancementsSkipped=true`）、スクロール動作（現行解像度では第7章含め全内容が収まり `guideScrollSkipped=true`／`scrollNotNeeded`）。

### 独立 Visual QA（`gemini-4-neon-high`、Read-Only）
- 第1回: **FAIL（P0=0 / P1=3 / P2=4 / P3=2）** — ①章詳細タイトル白文字低コントラスト、②`/menu`が初期ホームタブでガイド導線非写、③`/kasegi`カードがツールチップで遮蔽。
- 修正: `GuideChestGui` 詳細タイトル章名を `DARK_GRAY` 化＋単体テスト追加、clientBot を `/menu settings`＋カーソル退避へ修正。
- 第2回: **PASS（P0=0 / P1=0 / P2=2 / P3=2）** — 前回P1 3点の解消を確認、2Run間のレイアウト・文言・色・ボタン状態の完全一致を確認。
  - 残P2: 左ペイン章一覧の3/7章末尾省略（詳細側に全文・機能支障なし）、羊皮紙右上進捗数値のやや明るい色＋影（判読可）。
  - 残P3: 次ステップ強調枠の下部余白1〜2px、チェストGUI最下段ボタンのわずかな左寄り。
  - 詳細: [2026-12-19-B-287-visual-qa.md](2026-12-19-B-287-visual-qa.md)

## 6. 既存回帰

- `b239-onboarding-and-quick-action`（`-B239OnboardingMode auto`、slot-3、`20261219-193218-slot-3-p50700`）: **PASS**（15ステップ・`pass=true`・`fuguVia=0`、既存オンボーディングの進行・トースト・報酬・スナップショットが不変）。証跡: [b239-regression.json](2026-12-19-B-287-evidence/b239-regression.json)。
  - 注: `fresh/same` 厳格モードは「1スロットにつき1回のfresh」前提で Core の `onboarding-v1-<uuid>` 冪等キーを再利用するため、他検証で既に報酬履歴のある slot-3 では `auto` モードで回帰確認した。
- 既存関連単体テストは §2 の全19モジュール実行で全PASS（既知skip 1のみ）。

## 7. 既知の残置（P3・未検証・制約）

- パトロールP3（詳細は patrol-1/2 参照）: `GuideChestGui` disable時closeAllなし／在飛行sync hop／`saveAsync`失敗時award継続／ペット・チェストGUIクリックの直接単体テストなし／`GuideNetworking` が任意の `AbstractContainerScreen` を閉じる／`AchievementGui` 固定スロット配列／`RaidRunService.joinRun` 追加2フック／一部フックの失敗時 mark なしテスト限定／`GuideWireCodec.encode` 上限超過拒否の直接テストなし／`guide.yml` タイムスタンプ非保存／旧オークション `GuideHookSourceTest` のメソッド範囲限定なし（追補P3）。
- Visual QA 残P2/P3（§5）。
- ライブ未到達5件（§4）。
- **未検証（明示）**: 実績画面の新タブ外観、実スクロール操作、最小画面 360×226 の実写、ライブ未到達5ステップの実到達、実クライアントでのユーザー手触り・最終目視（ユーザー確認事項）。
- Dot監査（最終監査官）: 受付ID `387a6b64032e574944cf9c19bb1deb9ab770a0985ddead85dbc66c9d191a6f00` を計画書提出時にqueued済み。提出後の `bridge.ps1 -Mode result -Id ...` 継続確認では本記録作成時点まで未返却（`not_returned`）。実装・検証は提出後実施。
- 保護対象（本番・`pins.json`・本番DB・secrets・人OP名・`docs/STATUS.md`/`docs/NEXT-CONTEXT.md`）は作業ブランチでは非接触（`STATUS.md`/`NEXT-CONTEXT.md` は main 統合後に B-287 項目のみ追記）。

## 8. 統合・片付け状況

- **main統合済み（2026-12-20）**: 作業ブランチ `feat/b287-tutorial-guide`（`bdcdd5ab`＋記録 `a4bf1c18`）。`main`（`60319cb5` 時点）を取り込み、競合2件（`distribution/manifests/platform-s0-s3.json`・`distribution/scripts/real-client-test.ps1`）を解消して feature 側にマージコミット `d1cf5169` を作成。統合後ビルドの FuguCore sha256 `f76d54097622dce4b470f2814fb6f8dccac0e6fc5118f62e409bb3596084bd51` / deploymentId `46b047bdd1ec14bdbd9fa0500d97bd2b859fc9ff78f316d43d2b7f72c85a568f` を manifest へ反映。統合後19モジュール **6,602 tests / failures 0 / errors 0 / skipped 2**・`compileClientJava/Bot`・`verifyLifeArtifacts` PASS。`main` へ `--no-ff` で統合（`f37d492d merge(B-287): 冒険ガイド（必須プラグイン相互連携チュートリアル＋カスタム実績7章）を統合`）、`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` を更新し、merge リース `lease-bd0f06021e21` を解放。
- 検証スロット `slot-3` は実行ごとに lease 解放済み。テスト用に変更した slot-3 データ（freshリセット）は検証スロット内のもの。バックアップは `%LOCALAPPDATA%\Temp\opencode\b287-slot3-*` に保持。

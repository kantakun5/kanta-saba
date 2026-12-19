# B-283 Wave C 検証記録（達人マスタリー M1〜M10・週次巨匠試練・達人図鑑）

- **実施日**: 2026-12-19
- **ブランチ / Worktree**: `feat/b283-life-wave-c` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b283-life-wave-c`（レーン `ses_d76b1186effe0wZKjSHOzXnzy5`・Batch `B-283`）
- **基準 main**: `4146c12e`（B-251 Wave A / 追補① / Wave B=B-275 統合済み）
- **計画書**: [B-283-LIFE-WAVE-C.md](../batches/B-283-LIFE-WAVE-C.md)（親: [B-251-BOSS-LIFE-CIRCULATION.md](../batches/B-251-BOSS-LIFE-CIRCULATION.md) §3.3/§3.5/§3.6/§4.3/§4.4/§5）
- **最終検証コード**: `e21c9bc4`（main `6509c10b` 取り込み後）＋検証記録追記コミット（実装・修正履歴は §1）
- **保護**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 Gateway/playit/DB・`secrets/`・人 OP 名 5 名は未接触。検証ボットは `fugubot1`/`fugubot2` のみ。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチ未編集（`main` 統合後に更新）。

## 0. 総括

| ゲート | 判定 | 概要 |
|---|---|---|
| 単体テスト（4 モジュール `--rerun-tasks`） | **PASS** | ブランチ最終: **2,096 tests / failures 0 / errors 0 / skipped 1**。main 取り込み後（`e21c9bc4`）: **2,151 tests / failures 0 / errors 0 / skipped 1**（`fugu-life-core` 167 / `fugu-life` 502 / `fugu-companion-client` 928 / `fugu-companion-fabric` 554、skip は `LifeBossProcessedItemsTest` 1 件のみ）。[単体一覧](2026-12-19-B-283-unit-tests.txt) |
| 独立パトロール（初回 4 体: Ember×3＋SubQ Savant×1） | 指摘あり → 修正 | Ember A: P0 1 / P2 2 / P3 6、Ember B: P1 1 / P3 5、Ember C: P1 1 / P2 3 / P3 6、SubQ Savant: 条件付き PASS（P0/P1=0・P2 3） |
| 独立再パトロール（Ember×3）＋SubQ 再確認 | **PASS** | A1/B1/C1: P0/P1/P2=0（C1 残 P2 は追修正後 PASS）、SubQ 再確認: **PASS（P0/P1/P2=0）**。残 P3 のみ |
| 2-Bot ライブ（`b283-life-mastery`） | **PASS（2 回連続）** | `slot-2`、各 8/8 ステップ、`fuguVia=0`、`errors=1`（既知 `FuguProposalBridge` DEVELOPMENT 警告のみ）。Run1 `20261219-165558` / Run2 `20261219-165657`（最終ビルド `688318d0`） |
| 実クライアント OpenGL（`life-mastery -RequireCompanion`） | **PASS（2 回連続、main 取り込み後も再実施）** | `slot-3`、各 **9 枚**・`reportPass=True`・`clientExitCode=0`・`serverFuguErrorCount=0`・Companion ゲート `verified=True`。ブランチ: `20261219-174951` / `175105`、main 取り込み後: `20261219-180756` / `180927`（`e21c9bc4`） |
| 既存回帰（実クライアント `b245c-life-ui`） | **PASS** | `slot-3`、`reportPass=True`・12 枚（host 8＋peer 4）・`serverFuguErrorCount=0`。`20261219-175551` |
| 独立 Visual QA（Gemini 4 Neon High・18 枚×4 回） | **PASS（最終）** | 初回 FAIL（P2=2）→ `307cb14c` → 再 FAIL（P2=1）→ `77cd9f9d` → **PASS（P0/P1/P2=0、P3=4）**。main 取り込み後（`e21c9bc4`）の統合 UI 再撮影も **PASS（P0〜P3=0、B-284 の +20% タグ・フッター文言含む）** |
| 検証スロット復元・リース | **PASS（slot-2 / slot-3）** | `slot-2` 3,631/3,631 ファイル復元・外部 claim-proof 台帳 1/1 復元、`slot-3` 2,437/2,437 ファイル復元・外部台帳 10,074 bytes 復元、取得リース全解放済み。詳細は §7 |
| main 統合 | **PASS** | main `6509c10b` を取り込み（`e21c9bc4`、競合2ファイル解消）→ 4 モジュール **2,151 tests PASS** → main へ統合 **`a7f27ffe`**。取り込み後実クライアント再2連続＋統合 UI Visual QA PASS |

## 1. 実装・修正コミット

| コミット | 内容 |
|---|---|
| `6827431f` | 計画書 `docs/batches/B-283-LIFE-WAVE-C.md` 作成 |
| `64b55a61` | C1 コア/サーバー: 4 テーブル DDL（`life_mastery_progress/ledger/weekly_trials/collection`）・`LifeMasteryCatalog/Passives`・週キー・sections 7/8/9・`WeeklyTrialAction` 0x0B・`LifeMasteryRepository`・`LifeActivityService` JOB_XP 統合・`LifeCompanionUiService` スナップショット/週次ハンドラ・`LifeCompanionBridge` 納品・`LifeBossProcessedItems`・`/lifeadmin` 追加 6 コマンド・テスト |
| `8330d606` | C2 Companion UI/通信: `LifeScreenModel` マスタリー/週次/図鑑モデル、`LifeUiLayoutMath` タブ 2/5 再構成（`masteryWell`/`weeklyWell`/`weeklyHeadingRect` 等・`codexWell` 35 セル）、`LifeClientState`/`LifeClientNetworking`/`FuguLifeScreen` 統合、`LifeMasteryBotScenario`（`life-mastery`）追加 |
| `da50e711` | C3 2-Bot ライブシナリオ `distribution/live-test/scenarios/b283-life-mastery.mjs`（8 ステップ）追加 |
| `1bb9804f` | 初回パトロール指摘修正: 週次受取 `source_key` をプレイヤー別化（`weekly_claim:<playerUuid>:<weekKey>:<jobId>`）＋2 プレイヤー同一職テスト、管理コマンド拒否枝・COIN+JOB_XP 併持親・backfill 週キーテスト、図鑑セル寸法、週次見出し帯、ライブシナリオ再実行性 |
| `28b5421c` | 再パトロール C1 残 P2/P3: 週次行 2 行表示（`LifeSkillLabels.weeklyRowText`）・図鑑セルガード `<9`・Bot javadoc |
| `467c87bb` | `distribution/manifests/platform-s0-s3.json` の FuguCore.jar sha256 / deploymentId を main の B-272 統合後ビルドへ同期（後述 §3.4） |
| `688318d0` | SubQ Savant 監査 P2 修正: `COMMIT_UNKNOWN` 時に納品アイテムを返却しない（`C2SReply.deliveryOutcomeUnknown`/`isOutcomeUnknown`/`shouldReturnRemovedItem`）、`reduceMotion` 静止画 9 枚目追加、ライブシナリオの RCON 非同期コマンドを DB/状態ポーリング化 |
| `307cb14c` | 独立 Visual QA P2 修正: マイルストーン行の 2 行目下余白（`row.y()+2`/`+11`）、週次行の stone card 背景追加、図鑑列見出し・装飾ラベル・タブ2ヘッダの `INK_PRIMARY` 化 |
| `77cd9f9d` | 独立 Visual QA 再判定 P2 修正: 週次行高を 21〜22px へ拡張（`weeklyH = clamp(h*25/100,34,66)`、`activeWell` 58px）し 2 行テキスト下余白 2px 以上を確保 |
| `e21c9bc4` | main（`6509c10b`、B-279/B-284 等含む）取り込み merge。競合解消: `platform-s0-s3.json` は main 側（B-279 の FuguCore ビルド済み manifest `f3a31fb7…`/`b7c5bced…`）を採用、`FuguLifeScreen` フッターは B-284 文言（メイン限定報酬注記・工房Wave4予定）を採用。`LifeMasteryActivityXpTest` を B-284 非メイン XP 50% に合わせ base XP を 2 倍化（観測値 10,000/3,000 は不変）。main 取り込み後 4 モジュール **2,151 tests PASS** |

### 実装要点（計画書 §2 との一致）
- マスタリー: 25,000 XP/ランク・M1〜M10・上限 250,000（`rank = xp/25000` を DDL CHECK でも固定）・Lv100 後の JOB_XP のうち Lv100 到達分を超える分を `total_xp` 差分から算出して同一 tx で 1:1 蓄積（`life_job_progress` CHECK 不変）。CD −1%/ランク（`base - base*rank*100/10000`、最大 −10%）。M1 達人バッジ／M2 極意パッシブ I（例示値の半分）／M5 極意 II（例示値全量・置換）／M8 極意レシピ（図鑑 slot3）／M10 称号『究極』＋非ネオン演出（`FovClientSettings.reduceMotion()` 時静止）。極意 7 職の判定値は `LifeMasteryPassives` に固定し単体テストで検証（外部モジュールへの実効果配線は計画書どおり対象外＝既存実スキル効果 OFF）。
- 週次巨匠試練: 月曜 02:00 JST の業務日週キー（月曜日付）、メイン職 Lv100・最大 2 枠/週、選択 1 回固定（再抽選なし）。①納品はメインスレッドで本番 PDC（`fugu_bosslife:tool_id`=`boss_whetstone`/`boss_reinforce_kit`、`fugu_bosslife:boss_prep_item`=1＋`fugupotions:kind` 王殺し 4 種、`boss_prep_item`=1＋`fugu_cooking:dish_id` ボス料理 4 種）を厳密判定した有効品 1 個を一時除去→DB 確定時のみ消費（確定拒否・リプレイ・queue 飽和は返却、`COMMIT_UNKNOWN` は返却せず保留）。②は同一週の `JOB_XP` 台帳 `earned_job_xp` 合計（選択前獲得分含む）2,000 で完了。受取でマスタリー +5,000（上限クランプ）＋巨匠の証 +1・図鑑 slot4、コイン/通常 XP/依頼/ルーンなし。`source_key=weekly_claim:<playerUuid>:<weekKey>:<jobId>`＋ジャーナル＋既存 `STALE_STATE_VERSION`/`REQUEST_ID_CONFLICT`/時計逆行ガード。
- 達人図鑑: 7 職×5=35（slot0 王殺しの霊薬・slot1 ボス料理・slot2 砥石/補強・slot3 極意品・slot4 週次納品）。装飾導出 3/5 称号・4/5 バッジ・5/5 粒子（コイン/XP なし）。既存 `FuguLifeScreen` タブ 2/5 統合、新規タブ/画面/HUD/チャネル/モジュールなし。
- 通信: `WIRE_VERSION=1` 不変、既存セクション 1..6/メッセージ非変更、state page へ任意セクション 7/8/9 追加（各最大 1・省略可、新クライアントは欠落時フォールバック）、C2S 0x0B `WeeklyTrialAction` 追加（既存 `fugu:life_c2s`、境界検証・リクエストジャーナル）。
- `/lifeadmin` 検証専用追加（`fugu.life.admin`・ユーザー名バイパスなし）: `mastery`（同期 1 行）／`setmasteryxp`／`grantxp`／`resetmastery`／`setmain`／`giveprep`。既存 3 コマンド不変。

## 2. 単体テスト（最終）
- `fugu-life-core` 162 / `fugu-life` 501（skip 1: `LifeBossProcessedItemsTest.verificationFactoryItemsClassifyConsistentlyWhenServerAvailable`＝Bukkit サーバー必須の環境前提 Assumption、純判定・fake アダプタ・ライブ step6 で担保）/ `fugu-companion-client` 914 / `fugu-companion-fabric` 519 = **2,096 tests / failures 0 / errors 0 / skipped 1**（`--rerun-tasks --no-daemon`、最終コミット `688318d0`）。
- 主な追加検証: DDL CHECK/FK/既存 23 テーブル・6 トリガ不変、rank 境界・クランプ・冪等・2 プレイヤー同一職 claim、Lv99→100 溢れ分のみ/Lv100 1:1/非 Lv100 0、COIN+JOB_XP 併持親・backfill 週キー、週キー月曜 02:00 JST 境界、C2S 拒否/リプレイ/競合/stale/時計逆行/納品消費返却/COMMIT_UNKNOWN 注入（`FAIL_COMMIT_AFTER_WORK`）、wire 7/8/9・0x0B 境界・既存 Golden 非破壊、layout 全解像度 containment/非重複・35 セル・`weeklyHeadingRect`・週次 2 行ラベル、`reduceMotion` 契約、`/lifeadmin` 拒否枝。

## 3. 独立パトロール

### 3.1 初回（4 体: Ember Max×3＋SubQ Savant 1.4 Free max×1）
- **A（コア/DDL/マスタリー/週次/管理）: FAIL** — P0-1: `weekly_claim:<weekKey>:<jobId>` がプレイヤー UUID を含まず、同一週・同一職の 2 人目以降が受取不可（`source_key` グローバル UNIQUE と衝突）。P2: 管理コマンド拒否枝テスト不足、COIN+JOB_XP 併持親テスト不足。P3: 不要メソッド `xpToNextRankTotal` 等。
- **B（UI サービス/通信/ブリッジ/PDC）: FAIL** — P1-1: 同上（2 人目受取不可の誤表示経路）。P3: オフライン返却消失窓（計画許容）、固定 Golden 未追加、`LifeBossProcessedItemsTest` skip、Assembler 横断整合等。
- **C（クライアント UI/レイアウト/Bot/ライブ）: FAIL** — P1-1: `b283-life-mastery.mjs` が同一スロット 2 回連続実行で step1 失敗（`resetmastery` がレベルを戻さない）。P2: 基準解像度で週次見出し省略、小解像度図鑑セルはみ出し、Bot 初期化の固定待ち。P3: 週次行テキスト省略・コントラスト 等。
- **SubQ Savant（異種クロス）**: 初回呼び出しはタイムアウト 2 回 → バックグラウンド subagent（`opencode-go/subq-savant-1.4-free#max`）で実施し **条件付き PASS（P0/P1=0、P2 3: reduceMotion 静止証跡なし・COMMIT_UNKNOWN でアイテム返却・manifest ピン再現性）**。

### 3.2 指摘修正（`1bb9804f` / `28b5421c` / `467c87bb` / `688318d0`）
- `weekly_claim:<playerUuid>:<weekKey>:<jobId>` へ修正、Repository/C2S 双方に 2 プレイヤー同一週・同一職 claim テスト（各 +5,000/証 1/slot4/台帳 2 行/再 claim 不可）。計画書 §2.1 も更新。
- 管理コマンド拒否枝を純関数分離＋単体テスト追加、COIN_PAYOUT+JOB_XP 併持親と backfill 週キー（親 acceptedAtMs 基準）の実 DB テスト追加、`xpToNextRankTotal` 削除、javadoc 更新。
- 週次見出し帯 `weeklyHeadingRect()`（基準 288×10px）＋行を 288×18px・ボタン 52% に再構成、行テキストは職名/状態の 2 行表示（`LifeSkillLabels.weeklyRowText`、進捗 `/2,000` を落とさない）、図鑑セルは `<9px` で記号省略、`INK_PRIMARY/INK_DEEP_AMBER/INK_GREEN` 等でコントラスト改善、M10 は `reduceMotion()` 時静止。
- `b283-life-mastery.mjs`: step1 冒頭で `resetmastery`＋全 7 職 `setlevel 1`＋status 確認→DB 初期検証、grantxp 拒否は 3 秒ポーリング。実機で RCON 非同期コマンドの完了メッセージが返らない事象を確認したため、非同期系は DB/状態ポーリングへ変更（`lifeadmin status`/`mastery` の同期 RCON のみ出力利用）。
- `COMMIT_UNKNOWN`: `C2SReply.deliveryOutcomeUnknown`＋例外チェーン検出、`LifeCompanionBridge` は成否不明時に返却しない。`FAIL_COMMIT_AFTER_WORK` 注入テスト・返却判定テスト追加。
- `reduceMotion` 静止画: `LifeMasteryBotScenario` に `09-skills-m10-reduced-motion.png`（OFF→toggle ON→10tick 待ち→撮影→元値復元、cleanup/失敗時も復元）。
- manifest: main の B-272 統合で stale になった FuguCore.jar ピンを本ビルド SHA-256 `e30baae289b784b8a7524dcd4939c72397ce2280286eaf9cbbcfe0c9b21a1e27` へ同期、`compute-deployment-id.ps1` で `ba0e748554fb75069c52d5e39318350d799e46c185aacb5bb24eaab53fd18b3f` を再計算。stage-prod preflight PASS・実起動ログ `deployment=ba0e…` 一致を確認（SubQ 再確認で解消）。

### 3.3 再パトロール・最終確認
- **再 A1（コア/DDL/週次）: PASS（P0/P1/P2=0、P3 3）** — 2 プレイヤー claim、管理コマンド、併持親、backfill 週、DDL/6 トリガ不変、JOB_XP 式、CD/週キー/極意表を確認。
- **再 B1（通信/ブリッジ/PDC）: PASS（P0/P1/P2=0、P3 6）** — wire 境界・既存不変、スナップショット、ジャーナル/リプレイ/`deliveryAccepted`、ブリッジのメインスレッド制約、PDC 本番定数一致、シナリオ整合を確認。
- **再 C1（UI/レイアウト/Bot/シナリオ）: PASS（P0/P1/P2=0、P3 2）** — 追修正後、2 行テキストの 131px 収まり・全組合せテスト、図鑑ガード、`reduceMotion`、見出し全幅、Bot prep 堅牢化を確認。
- **SubQ Savant 再確認: PASS（P0/P1/P2=0）** — P2 3 件（reduceMotion 証跡・COMMIT_UNKNOWN・manifest 実ビルド/起動 deploymentId 一致）すべて解消を確認。残 P3 のみ。

### 3.4 既知の非ブロッキング事項（まとめ）
- 極意パッシブは判定表・CD 補正・表示まで（実スキル効果および外部モジュール配線は既存 OFF・計画書のレーン外）。
- `LifeBossProcessedItemsTest` 1 件はサーバー必須のため単体テストで Assumption skip（実 PDC 付与/分類はライブ step6 と純判定テストで担保）。
- オフライン/キュー配送落ち時の納品アイテム返却消失窓、`COMMIT_UNKNOWN` で実際にロールバックだった場合の救済未実装（保守的保持で二重取得は防止）。
- 旧サーバー（セクション欠落）時のマスタリー欄が「Lv100 で解放」ではなく M0 表示、小解像度で週次見出し trim、週跨ぎ未受取 COMPLETED 試練は次週へ持ち越さない、ledger の週検索インデックスなし、クライアント側の定数ミラー重複、仮想週次行 2 行上限による表示制約、`/lifeadmin mastery`/`grantxp` のメインスレッド同期 DB 読み取り（検証専用・低頻度）。
- 週次行 2 行目最悪ケースは 131px に対し余白約 1px（実クライアント目視で最終確認）。

## 4. 2-Bot ライブテスト（`b283-life-mastery`）
- **環境**: `slot-2`（Paper 26.2-87、port 1124 / RCON 25576）。使用前バックアップ `D:\fugu-temp\b283-slot2-backup-20261219-1634`（3,631 ファイル）＋外部 claim-proof 台帳バックアップ。coord リース `lease-694bc2d569d0`（〜17:05:30、`heartbeat` 延長）取得後、`stage-prod-26.2.ps1 -Target slot-2 -StageNext -StageS5 -StageS6F -StageS9 -StageS10 -SkipCoord` で配備し、`FuguLife-0.1.0-LIFE.jar`（最終 `:fugu-life:jar`）を `plugins/FuguLife.jar` へ配置。新 deploymentId に伴い slot の claim-proof anchor/db と外部台帳を一時クリーン初回化（終了時バックアップから復元）。`live-test.ps1 -Scenario b283-life-mastery -NoCoord` を 2 回連続実行。
- **Run1（最終ビルド `688318d0`）**: `20261219-165558-custom-p13256-b283-life-mastery.json` → **PASS（8/8、`fuguVia=0`、`errors=1` 既知 ProposalBridge 警告のみ）** — [live-test-run1.json](2026-12-19-B-283-evidence/live-test-run1.json)
- **Run2（最終ビルド `688318d0`）**: `20261219-165657-custom-p34024-b283-life-mastery.json` → **PASS（8/8、同上）** — [live-test-run2.json](2026-12-19-B-283-evidence/live-test-run2.json)
- 参考: 途中 1 回は RCON 非同期コマンドの完了メッセージ待ちで step1 タイムアウト（シナリオ側を DB/状態ポーリングへ修正後、上記 2 連続 PASS）。

| # | 確認内容 | 結果 |
|---|---|---|
| 1 | 両Bot join・`resetmastery`・全7職 `setlevel 1`・初期状態（23+4 テーブル・6 トリガ・DDL 不変・mastery ゼロ・trials=none） | PASS |
| 2 | Lv100 後の 1:1 蓄積（非メイン精錬 base8 → `total_xp=340923`・mastery 8・台帳 `JOB_XP` earned8/delta8・outbox 増分0） | PASS |
| 3 | メイン職でも 1:1（`status` totalXp 差分 Δ＝mastery 増分＝台帳2行目と一致・コイン0） | PASS |
| 4 | マスタリー境界（`setmasteryxp` 24999→rank0 / 25000→1 / 50000→2 / 125000→5 / 200000→8 で図鑑 slot3 解禁 / 250000→10・台帳不変） | PASS |
| 5 | `grantxp`（上限で delta0・`admin_grant:` 台帳1件・週一致・trials 不変／Lv1 職は拒否・台帳/mastery 不変） | PASS |
| 6 | `giveprep` PDC（tool=`fugu_bosslife:tool_id=boss_whetstone` / potion=`fugupotions:kind=boss_slayer_guard`＋`boss_prep_item` Byte1 / dish=`fugu_cooking:dish_id=boss_ignis_grill`＋prep Byte1・基材一致） | PASS |
| 7 | 両Bot `/life` エラーなし、`setmain MINER HARVESTER_CHEF`（`main_job_0=0, main_job_1=1` 昇順） | PASS |
| 8 | `resetmastery` 両Bot で 4 新テーブル0行・既存 27 テーブル/6 トリガ残存・既存テーブル不変 | PASS |

## 5. 実クライアント OpenGL 検証
- **環境**: `slot-3`（Paper 26.2-87、port 1125 / RCON 25577）。使用前バックアップ `D:\fugu-temp\b283-slot3-backup-20261219-1727`（2,437 ファイル）＋外部 claim-proof 台帳 `%TEMP%\opencode\b215r-slot3-restore-ledger.jsonl`（10,074 bytes）を取得。coord リース `lease-deffce460f64`（verify-server slot-3）＋`lease-059de40578bc`（gui-client）を取得し、`stage-prod-26.2.ps1 -Target slot-3 -StageNext -StageS5 -StageS6F -StageS9 -StageS10 -SkipCoord` で最終ビルドを配備、`FuguLife-0.1.0-LIFE.jar` を `plugins/FuguLife.jar` へ配置。claim-proof は新 deploymentId でクリーン初回化（起動ログの claim-proof エラー 0 を確認）。`FuguLife/config.yml` は `verification-fixture: true`（既存 `b245c-life-ui` 回帰用・終了時バックアップ復元）に一時変更。
- **`life-mastery -RequireCompanion` 2 回連続**（最終コード `77cd9f9d`）:
  - Run1: `20261219-174951-slot-3-p40316-life-mastery` → **PASS**（9 枚、`reportPass=True`、`clientExitCode=0`、`serverFuguErrorCount=0`、Companion ゲート verified=True/configureAccepted=True） — [real-client-run1/](2026-12-19-B-283-evidence/real-client-run1/)
  - Run2: `20261219-175105-slot-3-p44752-life-mastery` → **PASS**（同上） — [real-client-run2/](2026-12-19-B-283-evidence/real-client-run2/)
  - 撮影内容: `01-life-roster` / `02-codex-before`（CHEF 極意品のみ 1/35） / `03-skills-m5-miner`（M5・2,000/25,000・CD -5%・極意 II 鉱脈ソナー +2.0 秒・週次見出し「週次 巨匠の試練 2026-12-14 月02:00更新」・2 行未選択） / `04-weekly-xp-ready`（②XP 2,000/2,000 受取可） / `05-weekly-claimed`（+5,000・証 1・受取済） / `06-weekly-boss-delivered`（①納品済 受取可） / `07-skills-m10-chef`（M10 MAX 250,000・CD -10%・称号『究極』・料理★率 +1pt・受取済） / `08-codex-after`（4/35・証 2・CHEF 3 枠＋称・MINER 1 枠） / `09-skills-m10-reduced-motion`（reduceMotion ON 静止・撮影後元値復元）。
  - `report.json` の状態アサーション全 PASS（週次 MINER: 選択→COMPLETED→claim で xp 127,000→132,000／CHEF: 納品→mask 28 count3 title=true→claim proof1／cleanup `resetmastery`・9/9 枚確認）。
- **既存回帰 `b245c-life-ui -RequireCompanion`**（最終コード）: `20261219-175551-slot-3-p13056-b245c-life-ui` → **PASS**（12 枚、`reportPass=True`、`serverFuguErrorCount=0`、Companion ゲート verified、既存 5 タブ・クラウン・直接コマンド・ESC 再オープン・FLV1 vfx・HUD レイアウト・同意/拒否フロー） — [real-client-regression-b245c-life-ui/](2026-12-19-B-283-evidence/real-client-regression-b245c-life-ui/)。
  - 補足: 回帰初回実行（`20261219-173105`）は `verification-fixture: false` のまま `/life vfx` を呼び FLV1 待ちで失敗（環境設定）。同設定を一時 true にして `20261219-173334` で PASS。最終 UI 修正後の再実行では 1 回目 `20261219-175227` が既存の FuguPlayerUx ウェルカムガイド画面（`WelcomeGuideScreen`）が peer の同意プロンプト画面を覆う環境フレークで失敗したが、再実行 `20261219-175551` で PASS。B-283 差分起因のエラーは 0。
- **main 取り込み後（`e21c9bc4`）の再確認**: 最終 main 統合 UI（B-284 の左ドック `+20%` タグ・タブ2ヘッダ `（メイン +20%）` タグ・タブ5フッター「メイン限定報酬…工房Wave4予定」を含む）で `life-mastery` を **2 回連続再実行**し PASS（`20261219-180756-slot-3-p49024-life-mastery` / `20261219-180927-slot-3-p51804-life-mastery`、各 9 枚、`reportPass=True`、`serverFuguErrorCount=0`、claim-proof エラー 0）。証跡は上記 `real-client-run1/` / `real-client-run2/` を最終版へ差し替え。独立 Visual QA も統合 UI 18 枚を再確認し **PASS（P0〜P3=0）**（B-284 タグ・フッターの折り返し/省略/重なりなし）。
- 注意: `real-client-test` の `b245c-life-ui` は peer クライアント（`b245c-life-peer`）を伴い、初回環境では `slot` の FuguLife config が既定 false のため `verification-fixture: true` が必要（本検証では一時変更し、バックアップ復元で原状回復）。

## 6. 独立 Visual QA
- **担当**: Gemini 4 Neon High（画像入力モデル・`harness_bus_call_agy`）。実クライアント 2 回分 × 9 枚 = 18 枚を各ラウンド目視（合計 3 ラウンド）。
- **Round 1（`688318d0` 時点の画像）: FAIL（P0=0 / P1=0 / P2=2 / P3=3）**
  - P2-1: タブ5マイルストーン一覧 2 行目テキスト下端がカード下枠へ接触・1px 重なり（`02`/`08` 全 5 行）。
  - P2-2: `WELL_BG` 上の週次行「受取可」緑文字・図鑑列見出し・装飾ラベルが低コントラスト（WCAG AA 4.5:1 未満）。
  - P3: 装飾「称」の凡例なし、既存ヘッダ淡色、テスト環境 Toast 重なり。
- **修正（`307cb14c`）→ Round 2（18 枚）: FAIL（P0=0 / P1=0 / P2=1 / P3=4）**
  - R1 の P2-1/P2-2 は解消確認（マイルストーン下余白・週次行カード背景＋濃色テキスト・図鑑/ヘッダ `INK_PRIMARY`）。
  - 新規 P2-1: 週次行カード内 2 行テキストの下余白不足（行高 18px に対し 2 行目下端が下枠接触）。
- **修正（`77cd9f9d`: 週次行高 21〜22px 化・`row.y()+2`/`+11`）→ Round 3（最終 18 枚）: PASS（P0=0 / P1=0 / P2=0 / P3=4）**
  - 週次行 2 行テキスト下余白 2px 以上・行間・ボタン中央揃え、`#C6C6C6` カード＋濃色テキスト、図鑑見出し/装飾 `INK_PRIMARY`、マイルストーン下余白、非ネオン原則、activeWell 58px の既存パッシブ 3 行・スキルスロット 2 枚、期待状態全一致、Run1/Run2 再現性を確認。
  - 残 P3（4 件・非ブロッキング）: ①図鑑「称」の凡例なし、②タブ2 は選択職（証 1）・タブ5 は全職合計（証 2）で集計単位が読み取りにくい、③既存パッシブ値「現在 - 次段階 -」の淡色表示、④テスト環境のバニラ Toast 重なり（Run1 `01`/`06`）。いずれも改修必須としない。
- **Round 4（main 取り込み後 `e21c9bc4` の統合 UI・18 枚）: PASS（P0=0 / P1=0 / P2=0 / P3=0）** — B-284 の `+20%` メインタグ（左ドック・タブ2ヘッダ）と B-284 フッター文言が折り返し・省略・重なりなく表示され、B-283 の全状態・余白・コントラスト・非ネオン・Run 間再現性も維持。テスト環境 Toast のみ非表示 Run で確認。

## 7. 検証スロット復元・保護
- **slot-2**: 検証前バックアップへ `robocopy /MIR` で復元、**3,631 / 3,631 ファイル一致**（`FuguLife.jar` 不在の原状へ復帰）。外部 claim-proof 台帳 `C:\Users\12100f\AppData\Local\fugu-core-ledger\slot-2` もバックアップから復元（1/1 ファイル）。coord リース `lease-694bc2d569d0` は 16:58 に解放。
- **slot-3**: バックアップ `D:\fugu-temp\b283-slot3-backup-20261219-1727`（2,437 ファイル）へ `robocopy /MIR` で復元、**2,437 / 2,437 ファイル一致**。外部 claim-proof 台帳 `%TEMP%\opencode\b215r-slot3-restore-ledger.jsonl`（10,074 bytes）をバックアップから復元。取得リース `lease-6044f5946220`/`lease-dfac2293d3f0`・`lease-deffce460f64`/`lease-059de40578bc` をすべて解放。途中検証で `slot-3` の FuguLife config を一時 `verification-fixture: true` に変更したがバックアップ復元で原状回復。
- **リース**: `lease-694bc2d569d0`（slot-2）・`lease-6044f5946220` / `lease-dfac2293d3f0` / `lease-deffce460f64` / `lease-059de40578bc` / `lease-5457d1bc0100` / `lease-508ce436ab64`（slot-3/gui-client）すべて解放済み。予約 `res-088fb210ede9`・`res-ed662ceaf97c` は消費済み。main 取り込み後の再検証でも `slot-3` は 2,437/2,437 ファイル復元・外部台帳（10,074 bytes）復元済み。
- **保護**: 本番 `26.2 - コピー`・`pins.json`・本番 Gateway/playit/DB・`secrets/`・人 OP 名 5 名は未接触。

## 8. main 統合・片付け
- main（`6509c10b`、B-279 ガチャ改修・B-284 生活職メイン/サブ格差ほか）をブランチへ取り込み（merge `e21c9bc4`）。競合 2 ファイルを解消:
  - `distribution/manifests/platform-s0-s3.json`: main 側（B-279 が FuguCore 更新時に同期済みの `f3a31fb7…` / deploymentId `b7c5bced…`）を採用。
  - `fugu-companion-fabric/.../FuguLifeScreen.java`: B-284 のタブ5フッター文言（`Lv60/80/100はメイン限定 … 工房Wave4予定`）を採用し、B-283 の図鑑解禁数は図鑑ヘッダへ集約（重複排除）。B-284 の +20% タグ等は自動マージで共存。
  - 追随修正: `LifeMasteryActivityXpTest` の base XP を B-284 非メイン XP 50% に合わせ 2 倍化（観測値 10,000/3,000 は不変、テスト意図維持）。
- 取り込み後 4 モジュール単体テスト（`--rerun-tasks`）: **2,151 tests / failures 0 / errors 0 / skipped 1**（`fugu-life-core` 167 / `fugu-life` 502 / `fugu-companion-client` 928 / `fugu-companion-fabric` 554）。注: main ワークツリー（`C:\Users\12100f\Desktop\じさく`）での再実行では `fugu-life-core`/`fugu-life`/`fugu-companion-client` は実行できたが、`fugu-companion-fabric:test` のみテスト worker の Minecraft クラス未解決（`NoClassDefFoundError: net/minecraft/network/chat/Component`）で discovery error となった。同一ソースツリー（`e21c9bc4`）を隔離 worktree の ASCII ビルドルートで実行した 4 モジュール 2,151 tests PASS を最終コードの単体証跡とし、main 側は環境要因（既存 `.gradle`/main パス）として記録する。
- main 取り込み後の統合 UI で実クライアント `life-mastery -RequireCompanion` を **2 回連続再実行**（`20261219-180756` / `20261219-180927`、各 9 枚・`reportPass=True`・`serverFuguErrorCount=0`・claim-proof エラー 0）し、証跡を差し替え。独立 Visual QA（Round 4、統合 UI 18 枚）も **PASS（P0=0/P1=0/P2=0/P3=0）**。`slot-3` は 2,437/2,437 ファイル復元・外部台帳（10,074 bytes）復元・リース全解放済み。
- `feat/b283-life-wave-c` を main へ統合: **merge commit `a7f27ffe`**（`merge(B-283): B-251 Wave C（達人マスタリー・週次巨匠試練・達人図鑑）を統合`）。main の既存未コミット文書（`docs/audits/2026-12-19-commander-session-analysis.md`・`jinarashi-recheck/`・`distribution/spikes/cooking-models/__pycache__/`）は未接触のまま保持。
- 統合後の main docs コミットで `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を更新し、本検証記録の統合結果を反映。作業 worktree・ブランチ・レーン・merge リースを片付ける。

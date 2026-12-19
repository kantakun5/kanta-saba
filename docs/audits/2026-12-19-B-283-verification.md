# B-283 Wave C 検証記録（達人マスタリー M1〜M10・週次巨匠試練・達人図鑑）

- **実施日**: 2026-12-19
- **ブランチ / Worktree**: `feat/b283-life-wave-c` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b283-life-wave-c`（レーン `ses_d76b1186effe0wZKjSHOzXnzy5`・Batch `B-283`）
- **基準 main**: `4146c12e`（B-251 Wave A / 追補① / Wave B=B-275 統合済み）
- **計画書**: [B-283-LIFE-WAVE-C.md](../batches/B-283-LIFE-WAVE-C.md)（親: [B-251-BOSS-LIFE-CIRCULATION.md](../batches/B-251-BOSS-LIFE-CIRCULATION.md) §3.3/§3.5/§3.6/§4.3/§4.4/§5）
- **最終検証コード**: `688318d0`（実装・修正履歴は §1）
- **保護**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 Gateway/playit/DB・`secrets/`・人 OP 名 5 名は未接触。検証ボットは `fugubot1`/`fugubot2` のみ。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチ未編集（`main` 統合後に更新）。

## 0. 総括

| ゲート | 判定 | 概要 |
|---|---|---|
| 単体テスト（4 モジュール `--rerun-tasks`） | **PASS** | **2,096 tests / failures 0 / errors 0 / skipped 1**（skip 1 は `LifeBossProcessedItemsTest` のサーバー必須 Assumption。既知環境依存 2 件は対象外モジュール）。[単体一覧](2026-12-19-B-283-unit-tests.txt) |
| 独立パトロール（初回 4 体: Ember×3＋SubQ Savant×1） | 指摘あり → 修正 | Ember A: P0 1 / P2 2 / P3 6、Ember B: P1 1 / P3 5、Ember C: P1 1 / P2 3 / P3 6、SubQ Savant: 条件付き PASS（P0/P1=0・P2 3） |
| 独立再パトロール（Ember×3）＋SubQ 再確認 | **PASS** | A1/B1/C1: P0/P1/P2=0（C1 残 P2 は追修正後 PASS）、SubQ 再確認: **PASS（P0/P1/P2=0）**。残 P3 のみ |
| 2-Bot ライブ（`b283-life-mastery`） | **PASS（2 回連続）** | `slot-2`、各 8/8 ステップ、`fuguVia=0`、`errors=1`（既知 `FuguProposalBridge` DEVELOPMENT 警告のみ）。Run1 `20261219-165558` / Run2 `20261219-165657`（最終ビルド `688318d0`） |
| 実クライアント OpenGL（`life-mastery -RequireCompanion`） | _TBD_ | §5 で記録 |
| 既存回帰（実クライアント `b245c-life-ui`） | _TBD_ | §5 で記録 |
| 独立 Visual QA（Gemini 4 Neon High） | _TBD_ | §6 で記録 |
| 検証スロット復元・リース | **PASS（slot-2）** | `slot-2` 3,631/3,631 ファイル復元（バックアップ `D:\fugu-temp\b283-slot2-backup-20261219-1634`）・外部 claim-proof 台帳 1/1 復元・リース `lease-694bc2d569d0` 解放済み。`slot-3` は §7 |
| main 統合 | _TBD_ | §8 で記録 |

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

_TBD（実施後に記録）_

## 6. 独立 Visual QA

_TBD（実施後に記録）_

## 7. 検証スロット復元・保護
- **slot-2**: 検証前バックアップへ `robocopy /MIR` で復元、**3,631 / 3,631 ファイル一致**（`FuguLife.jar` 不在の原状へ復帰）。外部 claim-proof 台帳 `C:\Users\12100f\AppData\Local\fugu-core-ledger\slot-2` もバックアップから復元（1/1 ファイル）。coord リース `lease-694bc2d569d0` は 16:58 に解放。
- **slot-3**: _TBD（§5 後に記録）_
- **保護**: 本番 `26.2 - コピー`・`pins.json`・本番 Gateway/playit/DB・`secrets/`・人 OP 名 5 名は未接触。

## 8. main 統合・片付け

_TBD（統合後に記録）_

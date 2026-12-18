# B-239 導線再編 Wave D 検証記録（2026-12-18〜19）

- ブランチ: `feat/b239-navigation-wave-d`（基点 `47fdde5a`、worktree `wt-b239-navigation-wave-d`、session `ses_d76bd375bffeSgYBQA54DcBy2i`）
- main 統合: `df92ef9a`（main `edae8aab` へ fast-forward、競合3件解消済み）
- 計画書: [B-239-NAVIGATION-WAVE-D-INTERACTION-AND-ONBOARDING.md](../batches/B-239-NAVIGATION-WAVE-D-INTERACTION-AND-ONBOARDING.md)
- 設計メモ: [2026-12-18-B-239-design.md](2026-12-18-B-239-design.md) / パトロール: [2026-12-18-B-239-patrol.md](2026-12-18-B-239-patrol.md)
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、本番 DB、`secrets/`、`ai-worker/` は本作業で未接触（検証スロットのみ使用）。

## 1. 実装結果（要約）

| 領域 | 実装内容 |
|---|---|
| 対面クイックメニュー | メインハンド空手＋Shift+右クリック（<=5.0m・他プレイヤーのみ）。`PlayerQuickActionScreen`（MC UI v2 石×木ヘッダー＋顔＋5ボタン、PAY は常時無効）。サーバーは OPEN/ACTION の両方で再利用不可のワンタイムセッション＋距離/LOS/視野角/戦闘/制限ワールド/騎乗/死亡を fail-closed 再検証し、固定コマンド表のみ実行。 |
| 1章完結オンボーディング | `WelcomeGuideScreen`（H/G/左Alt（利用可能時）/商人案内の行送り修正済み）→ 独立ミニ HUD 3ステップ（H メニューの実表示 ack／商人1人解放／クラス＋戦闘モード切替）→ `HOLD` → 完了演出で HUD 消滅＋入門報酬 Common ガチャチケット×3 を郵便へ生涯1回（`onboarding-v1-<uuid>`・PENDING 永続・再送 replay 安全）。既存プレイヤーは過去進捗を自動反映。 |
| 初回アクション toast | 6種を生涯1回・6秒・ack/抑制永続・`reduceMotion` 対応。独立 `HudElementRegistry` オーバーレイ（`HudPart` 11パーツ不変）。文言は現行仕様（魚56種・毎時00分から10分大会・実在入口のみ）。日本語可読性のため等倍描画＋3行収まりに修正。 |
| 復帰1行ダイジェスト | 6h以上不在時のみ `JoinDigestGate` で1行表示（`/matome` は権限なしでも自動要約を維持・mailbox・sales）。6h未満は従来どおり。discord-hub/sign-shop は gate 時のみ6h+スキップ。 |
| `/kasegi` 総合ガイド刷新 | 先頭 `WALK` タブ追加の6タブ、タイトル「サーバー総合ガイド（歩き方＆稼ぎ方）」（視認性のため濃灰・非太字）。`/menu` 設定にようこそ画面・最初の一歩の再表示導線（報酬・フラグ非変更）。 |

## 2. 単体テスト・ビルド

- 作業ブランチ単独（main統合前）: 対象8モジュール `--rerun-tasks`（`:fugu-core-api:test :fugu-combat:test :fugu-discord-hub:test :fugu-sign-shop:test :fugu-player-ux:test :fugu-command-hub:test :fugu-companion-client:test :fugu-companion-fabric:test`）＋`:fugu-companion-fabric:compileClientBotJava`＋`:fugu-companion-fabric:jar`＋`:fugu-command-hub:jar`:
  - **2,001 tests / 0 fail / 0 error / 0 skip / EXIT=0**（`b239-gradle-test7.log`、最終変更 `3113fa3e` 後。内訳: core-api 141 / combat 219 / discord-hub 207 / sign-shop 76 / player-ux 154 / command-hub 75 / companion-client 727 / companion-fabric 402）。
  - 既知の環境依存2件は対象テストに含まれず（`PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent` / `PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence` 相当）。
- 最新 main 統合後（`df92ef9a`）: 競合解消（`FuguCombatPlugin` は B-239 の `CombatOnboardingQuerySpi` 登録と main の `LifeRuneXpSpi`/TAB 登録を両立、指揮官分析メモは main 版を採用、`platform-s0-s3.json` は統合後の `FuguCore.jar` から再生成）後、同じ対象8モジュール＋`compileClientBotJava`＋jar を再実行し **2,277 tests / 0 fail / 0 error / 0 skip / EXIT=0**（`b239-gradle-test8-merged.log`。内訳: core-api 181 / combat 236 / discord-hub 256 / sign-shop 76 / player-ux 154 / command-hub 76 / companion-client 859 / companion-fabric 439）。
- `platform-s0-s3.json`: main統合後の `FuguCore.jar`（`fugu-core-plugin:jar`）sha256 `95dcb76129426eb81fa3494ad1da530ded38a3dd19ec88122cff932f86c773a5` / deploymentId `09aad6fbff2f4d84bb71d080cb3fb8458a7e201759dae5a358e353b9ff79d4bd` に更新済み（`df92ef9a`）。

## 3. 独立パトロール・最終監査

- Round 1: Ember A（サーバー）PASS / Ember B（クライアント）FAIL P1=2 / Ember C（検証）FAIL P1=2 / Savant 初回タイムアウト → 全 P1 修正（`29b668cc`）。
- Round 2: Ember B2 PASS / Ember A2 P1=1（celebrate 部分配送）修正 / Ember C2 P1=1（hard-kill backup marker）修正 / **SubQ Savant PASS（P0=0 / P1=0 / P2=7 / P3=7）**、残 P2 2件修正（`b44ac739`）。
- 最終差分パトロール:
  - `d25e2fa3..7e1adc51`: P0=0 / P1=2 / P2=2 → 修正 `90d66550`、再パトロール **P0=0 / P1=0 / P2=0 / P3=2**。
  - `90d66550..3113fa3e`: 実クライアント検証ハーネス（clientBot / real-client-test）の安定化修正とトースト等倍化・`/kasegi` タイトル視認性修正を確認し **P0=0 / P1=0 / P2=0 / P3=4**（極小画面・待機余裕・診断ログ・early marker 失敗時のみの残余窓）。
- 最終監査官 Dot 監査キュー提出済み（受付 `57a6ce5fa5afee6d676fecbf9bc9421d2222df20c1494dc8a1b5963188a68a53`）だが、本検証時点で結果は `not_returned`。

## 4. 2-Bot ライブテスト（b239-onboarding-and-quick-action）

- `slot-3`: fresh PASS（`distribution/spikes/evidence/live-test/20261219-005200-custom-p2020-b239-onboarding-and-quick-action.json`、15 steps、fuguVia=0）→ same PASS（`20261219-010423-custom-p1396-b239-onboarding-and-quick-action.json`、15 steps、fuguVia=0）。
- `slot-2`: fresh PASS（`20261219-011512-custom-p752-b239-onboarding-and-quick-action.json`、15 steps、fuguVia=0、新規エラー1件は既知の非Fugu環境ログ）→ same PASS（`20261219-012144-custom-p28728-...json`、15 steps、fuguVia=0）。
- 検証項目: WELCOME_SHOWN、HUB_SHOWN ack によるステップ1、商人解放＋クラス/戦闘モード、CELEBRATE/ISSUED、重複 ack 無再付与、再接続ダイジェスト（`onboarding.return-digest-offline-hours: 0` 一時切替）、`/fugu claim` fresh=3枚 / same=0枚・2回目不変、初回トースト6種（fresh 実表示、same は永続マスク）、クイックアクション OPEN/ACTION と各拒否（TOO_FAR/COMBAT/RESTRICTED/UNAVAILABLE/BLOCKED/EXPIRED/PAY）、ACTION 時再検証、連打1回実行。
- `fugu-command-hub` の `/matome` 権限なし自動要約維持・ACTION 時再検証はユニット＋2-Bot で補完。

## 5. 実クライアント OpenGL（navigation-wave-d -RequireCompanion）

- 検証環境: `slot-3`、Paper 26.2-87、Companion 必須ゲート一時有効化＋終了時 byte 復元、MobBridge pack-spawn 一時無効＋byte 復元、view 復元、fresh データ復元 SHA-256 一致。
- PASS 証跡（同一製品コード `7e1adc51` 以降のクライアント/サーバー実装、違いは検証ハーネスのみ）:
  - `distribution/spikes/evidence/real-client/20261219-022449-slot-3-p17540-navigation-wave-d` — **reportPass=true / 7 screenshots / fuguErrors=0 / companionGateVerified=true / fresh restore 全一致**。全必須項目（welcome/hub/toast/celebrate/kasegi/quickShown/quickExec）PASS、quick invite `RESULT_EXECUTED(0)`、peer 正常終了。
  - `distribution/spikes/evidence/real-client/20261219-025026-slot-3-p27032-navigation-wave-d` — **reportPass=true / 7 screenshots / fuguErrors=0**（当時一時追加した RCON ピン留めのチャットが写るため証跡画像には不採用。製品実装は上記と同一）。
- 検証中に発見したハーネス/UI 問題と対応:
  - ようこそ画面の G 行と商人案内行の重なり → `WelcomeGuideScreen` 行送り修正（`7e1adc51`）。
  - トーストのスライドイン途中撮影／消滅後撮影／resource pack 再読込中の消失 → active id=0・壁時計 300ms 静定・remaining>700ms・抑制時再採掘リトライ・採掘前25秒待機（`612d981e`〜`f8faf43e`）。
  - `FuguMobBridge pack-spawn` の一時OFF書換えの marker 未登録窓・大文字 True 未置換 → marker 登録後書換え＋大文字小文字非依存＋置換検証（`90d66550`）。
  - GSit の PlayerSit が右クリック保持2tick目にバニラ操作として発動しホストが peer に騎乗→落下 → クイックアクションを単発 `startUseItem`＋画面待機に変更（`707a0663`）。peer の ready は初期チャンク読込後（地上100tick）に安定化（`0afdc634`）。
  - トースト本文 0.8 倍縮小による日本語ストローク欠け・`/kasegi` 明背金色タイトルの低コントラスト/枠接触（独立 Visual QA P1）→ 等倍描画（3行収まり）＋濃灰・非太字タイトル（`3113fa3e`）。
- 独立 Visual QA（`gemini-4-neon-high`）:
  - 初回（旧実装）: **P0=2 / P1=2 / P2=5**（ようこそ重なり、トースト右端切れ、文字潰れ、ガイドタイトル）。
  - 修正後（`20261219-022449` 証跡）: **P0=0 / P1=2 / P2=7**（トースト 0.8 倍の文字潰れ、`/kasegi` タイトルの低コントラスト・右枠接触）。→ `3113fa3e` で修正済み。
  - 最終 `3113fa3e` の実クライアント再撮影・再 QA は、`gui-client` を他セッションが長時間保持し続けたため、本検証時点では実施待ち（最終節の残課題）。ユニットテスト・独立パトロールでは回帰なしを確認。

## 6. 証跡スクリーンショット

`docs/audits/2026-12-18-B-239-evidence-shots/`（`20261219-022449` PASS 実行から保存）:
- `01-welcome-guide.png` — ようこそ画面（重なり解消）
- `02-mini-hud-steps.png` — ミニ HUD 3ステップ（未達）
- `03-hub-menu-step1.png` — `/menu` Hub（HUB_SHOWN 経路）
- `04-first-toast-mining.png` — 初回採掘トースト（スライド完了後・全文）
- `05-celebrate-hud-gone.png` — 完了後 HUD 消滅＋達成チャット
- `06-kasegi-walk-guide.png` — `/kasegi` 総合ガイド WALK タブ
- `07-quick-action-menu.png` — 対面クイックメニュー（fugubot2・5ボタン）
- `peer-01-arena-host.png` — peer 側初期画面

※ 上記 04/06 は `3113fa3e` の等倍トースト／濃灰タイトル反映前の撮影。最終版は再撮影待ち（残課題）。

## 7. 未検証・残課題

- `3113fa3e`（トースト等倍描画・`/kasegi` タイトル濃灰化）の実クライアント2連続 PASS と最終スクリーンショット再撮影・再 Visual QA は `gui-client` 競合のため未完了。コード・単体テスト・独立パトロールは PASS。
- 復帰1行ダイジェストの実クライアント表示（6h以上不在フィクスチャ）は 2-Bot（config-swap）＋ユニットテストのみで、実クライアント未検証。
- ユーザー実機での手触り・最終目視合格（[USER-REAL-CLIENT-TEST-CHECKLIST.md](../ops/USER-REAL-CLIENT-TEST-CHECKLIST.md)）。
- GSit `PlayerSit` とクイックアクションの共存: ボットは単発発火で回避したが、高遅延環境で右クリック長押し時にバニラ操作が GSit に届く可能性は残る（製品側で cooldown 時もキャンセルするか要検討）。
- 既知の P2/P3（極小画面でのトースト3行目欠落、待機延長による peer 180秒上限への余裕、MobBridge early marker 失敗時のみの残余窓、復帰ダイジェスト実クライアント未検証）。
- 本番配備・`pins.json` 更新は未実施（本番非接触）。

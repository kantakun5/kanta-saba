# B-270 検証記録（チャット内 AI アシスタント `fugu-chat-ai`）

- 作成: 2026-12-19
- 結果: **実装・単体テスト・JAR 検証・独立パトロール（初回 4 観点→修正→再 4 観点→A 最終検証）・ポストライブ差分検証 2 観点・2-Bot ライブ 2 回連続 PASS・実クライアント OpenGL 2 回連続 PASS・独立 Visual QA PASS まで完了。main 統合済み（merge commit `d8868a7b`）・計画書 CLOSED・`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` 更新済み（別承認済み）。**
- ブランチ / worktree: `feat/b270-chat-ai` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b270-chat-ai`
- レーン: `ses_d743adcafffej0wUBxywdtZ6Ff`（B-270 登録、統合後に `lane-done`）
- 正本（変更なし・Dot 再監査 revised 値と一致を各パトロールが SHA-256 実測確認）:
  - 計画書 `docs/batches/B-270-CHAT-AI-ASSISTANT.md` = `DF6F347A7504F4D108F92C92044F8F6FF7A91BABC84EF8BC54FE8F42698693CF`
  - 設計メモ `docs/audits/2026-12-19-B-270-chat-ai-design.md` = `93C646DE10BDCEBC9038578C1CC7E74A399F9A5036DA9B77C6E723BCB51863A0`
  - 追加設計 `docs/audits/2026-12-19-B-270-chat-ai-additional-design.md` = `3FEE2F0BB559A18DFAB35F39EAE7D4B349A87025CBC8E0379D51C215B37F1C67`
- 保護遵守: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、本番 Gateway/playit/DB、`secrets/`・`*.secret`・`ai-worker/`、人 OP 名 5 名、他レーンの計画書・製品コード、`docs/STATUS.md`/`NEXT-CONTEXT.md`（作業ブランチ）には未接触。検証ボットは `fugubot1`/`fugubot2` のみ、合成データ・隔離ループバックモックのみ使用。実 API 接続なし。

---

## 1. コミット履歴（`feat/b270-chat-ai`）

| コミット | 内容 |
|---|---|
| `15cd66a6` | main（`4146c12e`）取り込み |
| `a0b7e5bc` | L0 骨格（`fugu-chat-ai` 新設・公開シグネチャ 41 クラス・`data/` は `.gitignore` を回避し force-add） |
| `f412e354` | L1〜L5 実装・`docs/player/` 19 本・`b270-chat-ai` シナリオ・`ChatAiUiBotScenario`・実装/パトロール記録（当時 357 tests・パトロール P0/P1=0） |
| `19ce8efb` | ライブ検証で検出: LOCAL プロンプトの `player_data` を `neededCategories` のみに限定（`ChatPromptBuilder`＋回帰テスト） |
| `5d280132` | ライブ検証で検出: `b270-chat-ai.mjs` の `payloadOf` を復号メッセージ本文ビューへ修正 |
| `a32edf80` | ライブ検証で検出: ステップ 17 の `player_data` 実開閉タグ判定＋外部経路の履歴トークン非混入検査 |
| `70a8e7cf` | 実クライアント検証で検出: `ChatAiUiBotScenario` の新着検出を最新 `GuiMessage` 参照方式へ修正 |
| （本記録コミット） | 最終検証ログ（361 tests）・証跡一式・Visual QA・ポストライブ検証パトロール・本検証記録 |

> 並列レーン状況により main は基準 `4146c12e` 以降に進行（統合時点の main へ取り込み）。`distribution/manifests/platform-s0-s3.json` の FuguCore ハッシュはブランチ基準時点のもので現行ビルドと一致しないため、`stage-prod-26.2.ps1` の preflight は使用せず、B-270 変更の `FuguChatAi.jar` のみをビルド済み SHA 確認のうえ slot-2 へ手動配置した（B-272 の前例と同様。他モジュール JAR は未変更）。

---

## 2. 単体テスト・ビルド・JAR

- 実行コマンド: `.\gradlew.bat :fugu-chat-ai:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon`
- 結果: `BUILD SUCCESSFUL`（exit=0）。ログ: `docs/audits/2026-12-19-B-270-unit-test.log`（末尾に実行サマリ追記）
  - `:fugu-chat-ai:test`: **34 suites / 361 tests / failures=0 / errors=0 / skipped=1**
    - skipped 1: `KnowledgeBaseTest.symlinkedExternalFileFallsBack`（Windows 非管理者で symlink 作成不可のため Assumption aborted）
  - `:fugu-companion-fabric:test`: **78 suites / 514 tests / failures=0 / errors=0 / skipped=0**
  - `:fugu-companion-fabric:compileClientBotJava`: BUILD SUCCESSFUL
- `FuguChatAi.jar`（`FuguChatAi-0.1.0-CHATAI.jar`）: **426,946 bytes / SHA-256 `A959A1DB7DC8F215A9A20F72783E60D59FB3C0B02F9B16E3883F7F0DEA9C63A6`**
  - `plugin.yml` 同梱=True / `config.yml` 同梱=True / `knowledge/` 18 本（01〜18）＋`README.md` / クラス 149 / `BOT_HITS=0`
  - 注: この JAR は製品コード最終更新 `19ce8efb` の内容。以降のコミット（`5d280132`・`a32edf80`・`70a8e7cf`・本記録）はシナリオ・ドキュメントのみで製品コード非変更。

---

## 3. 独立パトロール（4 観点＋再＋最終＋ポストライブ差分）

初回 4 観点（`ember-patrol`×3＋Savant×1・新規セッション・Read-Only）→ P0/P1 修正 → 再パトロール 4 体 → A 残存 P1 修正 → A 最終検証。ライブ/実クライアントで見つかった修正後にポストライブ差分検証 2 体を追加実施。総括は `docs/audits/2026-12-19-B-270-patrol-summary.md`。

| 観点 | 初回 | 再 | 最終／差分 |
|---|---|---|---|
| A: L1 本体（コマンド・サービス・レート・クライアント・セキュリティ・同意・段階表示・ActionBarLease） | FAIL（P0=0/P1=4/P2=4/P3=5） | FAIL（P0=0/P1=1/P2=3/P3=8） | **PASS（P0=0/P1=0/P2=4/P3=8）** `patrol-A-verify.md` |
| B: L2（DB・台帳・予算・履歴・知識・プロンプト・整形） | FAIL（P0=0/P1=3/P2=9/P3=13） | **PASS（P0=0/P1=0/P2=8/P3=12）** `patrol-B-recheck.md` | 差分（プロンプト修正）: **PASS（P0=0/P1=0/P2=0/P3=2）** `post-live-patrol-prompt.md` |
| C: L3（データ収集アダプタ・実フォーマット整合） | FAIL（P0=0/P1=1/P2=6/P3=8） | **PASS（P0=0/P1=0/P2=1/P3=9）** `patrol-C-recheck.md` | — |
| D: L4/L5（`docs/player`・ハーネス・設定/plugin.yml/build） | PASS（P0=0/P1=0/P2=3/P3=3） | **PASS（P0=0/P1=0/P2=2/P3=5）** `patrol-D-recheck.md` | 差分（ハーネス・証跡）: **PASS（P0=0/P1=0/P2=1/P3=7）** `post-live-patrol-harness.md` |

修正した P1: 同意撤回の耐久 write-ahead tombstone と書込失敗時 DB フォールバック・不正行 fail-closed（A-1/A-r1）、個人日次 50 回の同一 TX 耐久照合＋reload のリミッタ状態保持（A-2/B-3）、reload の非ブロッキング `HttpClient.shutdown()`（A-3）、受付前フレームの閉鎖エポック同期＋受理時 dayKey 固定（A-4/A-5）、世代アンカー欠落/不正時の fail-closed（B-1）、handoff ロック内での再照合〜残時間判定〜送信開始の直列化（B-2）、Life 過去依頼履歴（直近 7 日）の同梱と外部経路常時非送信（C-1）。

残存 P2/P3（P0/P1 非該当）は各パトロールレポート参照。主な残存 P2: 外部個人同意の再起動後復元（A-r2）、禁止パターン検出の対象一覧が正本未定義（A-r3）、タイムアウト後の通信枠保持（A-r4）、複合故障時の tombstone 復活条件（A-v1）、成功確定 TX のログイン/構成世代再照合（B-4）、予算超過時の経路停止フラグ（B-5）、予算実費逆算渡し（B-6）、見積枠組み定数（B-7）、`purgeExpiredAsync` 未配線（B-8）、外部知識承認アンカー配置（B-9）、manifest 読込順序（B-10）、予約 TX 分裂（B-12）、Combat SP ラベル意味論（C-6・正本 §2.3 の式どおり現状維持・ラベル改訂は指揮官判断）、Core 不在実クライアント・未検査ライブ項目（D 差分 P2-1・承認記録で扱い）。

---

## 4. 2-Bot ライブ検証（`b270-chat-ai`・slot-2・合成モックのみ）

- 枠: `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`、Paper 1124/RCON 25576）。予約キュー経由で実行（Run1 予約 `res-987c083387bf` → lease `lease-d5a5e3ffd154`、Run2 予約 `res-c4118483f482` → lease `lease-756cb565d091`、各 Run 終了時解放・予約消込済み）。
- ステージ: B-270 変更の `FuguChatAi.jar`（SHA `A959A1DB…`）と初期 `config.yml`（`configSwaps` overlay はハーネスがバイト復元）のみ配置。他 41 JAR は事前バックアップから未変更。
- 検証中に検出・修正した問題（すべて公式 PASS 前に修正・再検証）:
  1. LOCAL プロンプトが未収集「所持金」見出しを `player_data` に描画（`ChatPromptBuilder` を必要カテゴリのみへ修正、`19ce8efb`）。
  2. シナリオ `payloadOf` が生 JSON 文字列のため行頭 regex が不一致（復号本文ビューへ修正、`5d280132`）。
  3. ステップ 17 の `player_data` 判定が安全ルール文中のリテラルに誤反応（実タグペア判定＋履歴トークン検査追加、`a32edf80`）。
- **公式 Run1 PASS**: `docs/audits/2026-12-19-B-270-evidence/live-b270-run1.json`＋`live-b270-run1-01-b270-chat-ai.png`
  - `pass=true` / **23 ステップ全 PASS** / 所要 785,412ms（2026-12-19T09:05:11Z〜09:18:16Z）/ `fuguOrViaErrorCount=0` / `newErrorCount=1`（既知: FuguProposalBridge DEVELOPMENT secret 警告のみ）/ `shotErrors` なし / notes: ハンター 2 系統 `combatHunter=true`・`jobsHunter=true`、外部経路 `hasPersonaSentinel=false`・`hasPlayerDataBlock=false`・`hasHistoryToken=false`、モック 25 リクエスト。
- **公式 Run2 PASS**: `docs/audits/2026-12-19-B-270-evidence/live-b270-run2.json`＋`live-b270-run2-01-b270-chat-ai.png`
  - `pass=true` / **23 ステップ全 PASS** / 所要 784,711ms（09:19:00Z〜09:32:05Z）/ `fuguOrViaErrorCount=0` / `newErrorCount=1`（同上）/ notes 同等。
- 後始末（各 Run）: `server.properties` SHA-256 `6DD5476B…EB391` 前後一致、`ops.json` `7EA86EA9…D088D` 前後一致、`FuguChatAi/config.yml` `5381AF60…923D7` 前後一致、`FuguCore/config.yml` `401D7833…3E223D` 前後一致、Via JAR 削除、lease 解放。

## 5. 実クライアント OpenGL 検証＋独立 Visual QA（`chat-ai-ui -RequireCompanion`・slot-2）

- 実行: `real-client-test.ps1 -Scenario chat-ai-ui -RequireCompanion` 2 回連続（予約キューで `verify-server`＋`gui-client` をオート取得）。実 Minecraft 26.2 クライアント＋Fabric Companion＋clientBot、モック LLM は clientBot JVM 内蔵の `127.0.0.1:28999`。実検証中に `ChatAiUiBotScenario` のチャット新着検出が最新先頭順と逆だった不具合を発見し、`70a8e7cf` で修正後に公式 2 回を実施。
- **公式 Run1 PASS**: `docs/audits/2026-12-19-B-270-evidence/real-b270-run1/`（`report.json`・`summary.json`・スクショ 6 枚）
  - `pass=true` / **21/21 ステップ PASS** / 82,894ms / `fuguErrors=0` / `mockRequests=2` / `slowStageCount=2`（`質問を受け付けました`＋`回答を作成中`）/ fast 回答 102ms / `companionGateVerified=true` / `timedOut=false` / screenshots=6（`01-consent-guide`・`02-consent-granted`・`03-slow-stages`・`04-answer`・`05-docs`・`06-fast-answer`）
- **公式 Run2 PASS**: `docs/audits/2026-12-19-B-270-evidence/real-b270-run2/`（同上）
  - `pass=true` / **21/21 ステップ PASS** / 83,394ms / `fuguErrors=0` / `mockRequests=2` / `slowStageCount=2` / fast 回答 100ms / `companionGateVerified=true` / `timedOut=false` / screenshots=6
- 各 Run のコンソールログ: `COMPANION_GATE verified=True gateEnabled=True configureAccepted=True legacyFailOpen=False`、`server.properties`/`ops.json`/`FuguChatAi config`/`FuguCore config` の SHA 前後一致、lease 解放。
- **独立 Visual QA PASS**: `docs/audits/2026-12-19-B-270-visual-qa.md`（`gemini-4-neon-high`・harness_bus_call_agy・画像入力・Read-Only）。Run1/Run2 全 12 枚を目視し **P0=0 / P1=0 / P2=0 / P3=4**。同意ガイド・4 ボタン・同意保存行・遅いモックの段階 2 行＋`[フグAI]` 回答・`/ai docs` 18 項目一覧・速いモック回答が文字化け/重なり/欠け/ネオンなしで描画され、アクションバー領域は全 12 枚で空（チャットのみ既定と整合）。P3 は同意ガイドの灰色コントラスト・保持説明の語中折返し、Run2 03 撮影の 99ms タイミング差（次枚で確認済み）、05/06 連番と docs 20 行上限、速い回答でも 2 行出る点。

## 6. 検証枠の原状復元

- 事前バックアップ: `%LOCALAPPDATA%\Temp\opencode\b270-slot2-backup`（slot-2 プラグイン JAR 41 本＋`server.properties`/`ops.json`＋SHA マニフェスト）
- 復元結果: プラグイン JAR 41 本すべて SHA-256 一致（mismatches=0、余剰なし）、`FuguChatAi.jar` 削除・`plugins/FuguChatAi/` 削除、Via JAR 0、`server.properties`/`ops.json` SHA 事前値一致、marker なし、ポート 1124/25576 非 LISTEN、coord の lease/予約すべて解放済み（slot-2・gui-client・merge とも FREE）。
- slot-2 の合成 Bot 検証データ（`fugubot1`/`fugubot2` の playerdata 等）は検証スロット内のみで、本番・実プレイヤーデータは未接触。

## 7. 未確認・限界（正直な記録）

- 2-Bot ライブは合成モック LLM・ループバックのみで、実プロバイダー接続・実課金・本番配備を証明しない。B-270 は実 API 接続・本番配備を実施していない。
- ライブで直接未検査の項目（単体テストで補完済みの範囲を含む）: 02:00 跨ぎ実時間、DB 再起動往復復旧、予算台帳の `CONFIRMED`/`UNKNOWN_PENDING` 内部状態、同時 2 件超の全体同時枠（3 人目）、外部経路の個人データ送信（既定 OFF の質問のみ経路を確認）、Core 不在構成。自由文アイテムセンチネルの live 投入は両 Run とも `freeItemSeeded=false`（送信文字列への非混入は単体テストで検証済み）。
- 実クライアント §7.4(b)（Core 不在・旧 API 構成）は別構成・別承認のため未実施（`ChatAiUiBotScenario` の Javadoc と L5 レポートに明記）。アクションバー仲裁の実機ケースは別承認までチャットのみ運用（既定 fail-closed、直接・空送信 0 を単体・ライブ・Visual QA で確認）。
- 新規エラー警告: 両ライブ Run とも `newErrorCount=1` は既知の FuguProposalBridge DEVELOPMENT secret 警告のみ。`fuguOrViaErrorCount=0`。
- 独立パトロール残存 P2/P3（§3 参照）および Visual QA P3 4 件は本バッチでは未修正（P0/P1 なし）。Combat SP のラベル意味論（C-6）は正本 §2.3 の算出式どおり維持し、ラベル改訂・算出切替えは正本判断事項として残す。
- `platform-s0-s3.json` の FuguCore ハッシュは本ブランチ基準時点の値のため、`stage-prod` の preflight を通過する本番相当ステージは未実施（現行 main 取り込み後に別途）。

## 8. 関連証跡

- 単体テストログ: `docs/audits/2026-12-19-B-270-unit-test.log`
- パトロール総括: `docs/audits/2026-12-19-B-270-patrol-summary.md`（個別: `2026-12-19-B-270-patrol-*.md`・`post-live-patrol-*.md`）
- 実装レポート: `docs/audits/2026-12-19-B-270-L0-impl-report.md`・`2026-12-19-B-270-L1a-impl-report.md`・`L1b`・`L2`・`L3a`・`L3b`・`L4`・`L5-impl-report.md`
- 証跡: `docs/audits/2026-12-19-B-270-evidence/`（ライブ Run1/Run2 JSON＋PNG、実クライアント Run1/Run2 report/summary＋18 PNG）
- Visual QA: `docs/audits/2026-12-19-B-270-visual-qa.md`
- ライブ/実クライアント生ログ（gitignore 領域）: `distribution/spikes/evidence/live-test/20261219-180458-slot-2-p7056-b270-chat-ai*`・`20261219-181847-slot-2-p52056-b270-chat-ai*`、`distribution/spikes/evidence/real-client/20261219-183619-slot-2-p27968-chat-ai-ui/`・`20261219-183821-slot-2-p49504-chat-ai-ui/`

## 9. main 統合・統合後確認（2026-12-19）

- `merge` リソース取得（lease `lease-9f71340f23c7`）後、非破壊 `git merge-tree --write-tree main HEAD` で競合なしを確認。main の事前状態は `6e8aa427`、未コミットは他セッションの未追跡 3 件（`distribution/spikes/cooking-models/__pycache__/`・`docs/audits/2026-12-19-commander-session-analysis.md`・`docs/audits/2026-12-19-jinarashi-recheck/`）のみで、これらには触れず保持した。`check-main-clean` はこれら未追跡 3 件により clean=false だったが、追跡ファイルの変更・競合はなかった。
- **main merge commit: `d8868a7b18a44d40a538d555e3954f57be11991d`**（parents `6e8aa427` ＋ `2e98bb7a`、`merge --no-ff feat/b270-chat-ai`）。コンフリクトなし。merge 後に未追跡 3 件がそのまま残存することを確認。
- 統合後確認（main worktree `C:\Users\12100f\Desktop\じさく`）:
  - `:fugu-chat-ai:test`: **BUILD SUCCESSFUL（361 tests PASS / skipped=1 既知 symlink）**
  - `:fugu-companion-fabric:compileClientBotJava`: **BUILD SUCCESSFUL**
  - `:fugu-companion-fabric:test`: **失敗 1 件（initializationError）** — `PetBackAccessoryGeometryTest$WindingCheckingVertexConsumer` が `com/mojang/blaze3d/vertex/VertexConsumer` を解決できない。当該テストは **pre-merge main `6e8aa427` に既存**（`git log` で B-208/B-183 由来 `322d9101` 等、B-270 merge `d8868a7b` の変更ファイルに含まれない）。B-270 ブランチ（統合前）では companion-fabric 514 tests PASS を確認済み。B-270 変更外の既存 main 事象として記録し、他モジュール製品コードは保護のため本バッチでは未修正。
- 統合後ドキュメント更新（本書・計画書 CLOSED 化・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`）は main の docs コミットで実施。merge リソースは統合完了後に解放。

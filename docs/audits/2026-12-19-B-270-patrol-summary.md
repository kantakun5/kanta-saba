# B-270 独立パトロール総括（初回 4 体 → 修正 → 再パトロール → 最終検証）

- 日付: 2026-12-19
- ブランチ: `feat/b270-chat-ai`、基準 HEAD `a0b7e5bc`（L0 骨格）＋L1〜L5 実装（作業ツリー）
- 正本: `docs/batches/B-270-CHAT-AI-ASSISTANT.md`（`DF6F347A…693CF`）、`docs/audits/2026-12-19-B-270-chat-ai-design.md`（`93C646DE…863A0`）、`docs/audits/2026-12-19-B-270-chat-ai-additional-design.md`（`3FEE2F0B…F1C67`）。各パトロールが Dot 再監査判定票 `2026-12-19-B-270-dot-audit-3.md` の revised 値との一致を確認（本文書群は無変更）。
- 体制: A/B/C = `ember-patrol`（Muse Ember 1.1 Max・独立 Read-Only）、D = Savant 1.4 Free Max（`opencode-go/subq-savant-1.4-free#max`・general サブエージェント）。全員が新規セッションで、製品コード・他レポート・正本を編集せず各自のレポートのみ作成。
- 制約: 静的読取り・grep・`javap`・`node --check`・PowerShell パーサのみ。Gradle・ライブ・実クライアント・実 API・実データ・本番・秘密・Git 統合は実施していない（別承認）。単体テストの最終実行は指揮官が担当し `2026-12-19-B-270-unit-test.log` に記録（chat-ai 357 tests / failures=0 / skipped=1、companion-fabric 514 tests、compileClientBotJava PASS、JAR 同梱確認）。

## 判定推移（P0 / P1 / P2 / P3）

| 観点 | 初回 | 再パトロール | 最終 |
|---|---|---|---|
| A: L1 本体（コマンド・サービス・レート・クライアント・セキュリティ・同意・段階表示・ActionBarLease） | FAIL（0/4/4/5） | FAIL（0/1/3/8） | **PASS（0/0/4/8）** `patrol-A-verify.md` |
| B: L2（DB・要求台帳・予算・履歴・知識検索・プロンプト・整形） | FAIL（0/3/9/13） | **PASS（0/0/8/12）** `patrol-B-recheck.md` | — |
| C: L3（データ収集アダプタ・実フォーマット整合） | FAIL（0/1/6/8） | **PASS（0/0/1/9）** `patrol-C-recheck.md` | — |
| D: L4/L5（`docs/player`・ハーネス・設定/plugin.yml/build） | PASS（0/0/3/3） | **PASS（0/0/2/5）** `patrol-D-recheck.md` | — |

全観点で **P0=0 / P1=0**。文書一覧:

- 初回: `2026-12-19-B-270-patrol-{A,B,C,D}.md`
- 再: `2026-12-19-B-270-patrol-{A,B,C,D}-recheck.md`
- 最終（A-r1 修正確認）: `2026-12-19-B-270-patrol-A-verify.md`

## P1 指摘と解消（すべて修正済み・解消確認済み）

| 指摘 | 内容 | 解消 |
|---|---|---|
| A-1 → A-r1 | 同意撤回の耐久化：DB 撤回 TX 未コミットで再起動復活 → 耐久 write-ahead tombstone を追加。再パトロールで「tombstone 書込失敗時に DB 撤回を試みず再起動復活」「不正行 skip の fail-open」を A-r1 として検出し、書込失敗時も DB 撤回を必ず試行（DB 成功で耐久成功扱い、両方失敗のみ false）＋不正行は全体 fail-closed へ修正 | 解消（`ConsentService`、`ConsentServiceTest` 再起動相当テスト） |
| A-2 / B-3 | 個人日次 50 回の耐久確認なし・reload でリミッタ初期化 → `RequestLedger.reserveAsync(accepted, dailyLimit)` の同一 TX 照合（`chat_usage` 成功数＋未解決 ACCEPTED/SENT/UNKNOWN）＋`DailyLimitExceededException` のサービス処理（メモリ枠戻し・日次拒否）＋`ChatRateLimiter.reconfigure` で reload 状態保持 | 解消 |
| A-3 | `/ai reload` がメインスレッドで `HttpClient.close()` 待機 → `HttpClient.shutdown()`（非ブロッキング）へ委譲 | 解消 |
| A-4 / A-5 | 受付前（flight 未登録）フローが revoke/clear の即時閉鎖を取りこぼす・dayKey 固定がワーカー開始後 → プレイヤー閉鎖エポックの同期更新・受理時 dayKey 捕捉・`closeLocally` 同期実行・各ゲート照合 | 解消 |
| B-1 | 世代アンカー欠落時に旧バックアップ DB を権威採用 → DB に痕跡があるのにアンカーが欠落/空/不正なら `initialize()` 失敗・ready=false（無痕跡 virgin DB のみ初回許可） | 解消 |
| B-2 | handoff 判定〜`completeAsync` 開始のロック外競合窓・残時間判定が送信後 → 同一 `handoffLock` 内で再照合・残時間判定・非ブロッキング送信開始まで直列化。両順序＋期限切れテスト | 解消 |
| C-1 | Life 過去依頼履歴（直近7日）がモデル送信経路へ未同梱 → `LifeDataReader.readRecentHistoryEntries`（日付・職名・テンプレート名・状態、最大21件）→ `PlayerDataSnapshot` 第16節 → `FieldAllowList` の `lifehistory.*` 常時除外＋`LOCAL_VERIFIED`＆`LIFE_QUESTS` 描画ゲート。EXTERNAL 全承認でも非送信。旧15引数コンストラクタ互換維持 | 解消 |

併せて対応した主な P2/P3: B-11（同意 tombstone 恒久化）、B-13（`splitForChat` 前進保証）、B-21（アンカー親 fsync）、C-2（Core 通貨アダプタ遅延リンク）、C-3（Life 読取専用 URI 統一・plain open フォールバック削除・WAL テスト）、C-4（Jobs 負センチネル全体 unavailable）、C-5（Advancement/Inventory 失敗時 null 返却）、C-7（ハント残滓ラベル保持範囲明示）、C-11（句読点テスト追加）、D-2（段階表示 PASS 判定＋速いモック）、D-3（ハンター2系統個別検査）、D-4（「ダート（土）」表記）、D-5（`budgetMs` 30 分）、D-6（証跡 notes の UUID 除去）、D-1（ライブ step 13b/13c 追加、一部は未検査として正直に記録）、A-10（空 usage の `Optional.empty` 化）。

## 残存 P2/P3（P0/P1 非該当・各レポートに詳細）

- A: 外部個人同意の再起動後復元なし（A-r2）、禁止パターン検出の対象一覧が正本未定義（A-r3）、タイムアウト後の通信枠保持（A-r4）、複合故障時の tombstone 復活条件（A-v1）ほか P3。
- B: 成功確定 TX のログイン/構成世代再照合（B-4）、予算超過時の経路停止フラグ（B-5）、予算実費の逆算渡し（B-6）、見積枠組み定数の根拠固定（B-7）、`purgeExpiredAsync` 未配線（B-8）、外部知識承認アンカーの配置（B-9）、manifest 読込順序（B-10）、予約 TX 分裂（B-12）ほか P3（B-14〜B-25、新規 R-1）。
- C: Combat SP 算出ラベル意味論（C-6・正本 §2.3 の式どおり現状維持とし、ラベル改訂か算出切替えは指揮官判断事項）、ほか P3 9 件。
- D: ライブ未検査項目（02:00 跨ぎ・DB 再起動復旧・予算台帳内部状態・3件目同時・Core 不在構成）の単体代替可否の責任者判断、Core 不在構成の実クライアント未実施、ほか P3 5 件。

## ポストライブ差分検証（ライブ・実クライアントで検出した修正後）

初回パトロール P0/P1=0 の後、2-Bot ライブ・実クライアント検証でシナリオ／実装の不具合を検出して修正し、その差分を独立 `ember-patrol` 2 体で再検証した。

| 差分検証 | 対象 | 結果 |
|---|---|---|
| `post-live-patrol-prompt.md` | `19ce8efb`: LOCAL プロンプトの `player_data` を必要カテゴリのみへ限定（Life 質問の所持金見出し混入を解消） | **PASS（P0=0 / P1=0 / P2=0 / P3=2）** |
| `post-live-patrol-harness.md` | `5d280132`・`a32edf80` シナリオの `payloadOf` 復号化・ステップ 17 実ブロック判定・履歴トークン検査、`70a8e7cf` `ChatAiUiBotScenario` 新着検出、証跡整合 | **PASS（P0=0 / P1=0 / P2=1〈承認記録事項〉/ P3=7）** |

最終単体テスト（`2026-12-19-B-270-unit-test.log`）: chat-ai **361 tests / 34 suites / failures=0 / skipped=1**、companion-fabric **514 tests / 78 suites PASS**、JAR `FuguChatAi-0.1.0-CHATAI.jar` 426,946 bytes / SHA-256 `A959A1DB7DC8F215A9A20F72783E60D59FB3C0B02F9B16E3883F7F0DEA9C63A6`（knowledge 18 本＋README・149 クラス・`BOT_HITS=0`）。詳細は `docs/audits/2026-12-19-B-270-verification.md`。

## 最終検証状況（2026-12-19 完了）

- **2-Bot ライブ**: `b270-chat-ai` 2 回連続 PASS（slot-2・予約キュー・23 ステップ全 PASS・`fuguOrViaErrorCount=0`・開始時 SHA 復元一致・lease 解放）。証跡 `docs/audits/2026-12-19-B-270-evidence/live-b270-run{1,2}.json`
- **実クライアント OpenGL**: `chat-ai-ui -RequireCompanion` 2 回連続 PASS（21/21 ステップ・`fuguErrors=0`・Companion ゲート true・スクショ 6 枚×2）。証跡 `docs/audits/2026-12-19-B-270-evidence/real-b270-run{1,2}/`
- **独立 Visual QA**: PASS（`gemini-4-neon-high`・P0=0/P1=0/P2=0/P3=4）。`docs/audits/2026-12-19-B-270-visual-qa.md`
- **slot-2 原状復元**: 41 JAR SHA 一致・合成データ削除・marker なし・ポート非 LISTEN・lease 解放済み

## 未実施（対象外・別承認事項）

- 実 API 接続・実データ送信・本番配備・`pins.json` 更新
- 実クライアント §7.4(b)（Core 不在・旧 API 構成）の別構成検証、および ActionBar owner `FuguChatAi` 使用の別承認（当面チャットのみ既定）
- ライブ未検査項目（02:00 跨ぎ実時間・DB 再起動復旧・予算台帳内部状態・同時 3 件目・自由文アイテム live 投入）の単体テスト代替の承認記録（`docs/audits/2026-12-19-B-270-verification.md` §7 に明記）

# B-270 独立パトロール B・再パトロール報告書（DB・要求台帳・予算台帳・履歴・知識検索・プロンプト・整形 = L2 中心）

- 日付: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max、独立 Read-Only・自己検証禁止）
- 対象: ブランチ `feat/b270-chat-ai`、基準 HEAD `a0b7e5bc0d219d275f637f91d921d168a1bfc995`（修正は作業ツリー未コミット）
- 対象実装: `store/*`・`prompt/*`・`knowledge/*`・`AnswerFormatter.java`・`ChatJson.java` と対応テスト。境界確認として `ChatAiService` の予算/台帳/同意/送信前再照合・`PlayerDataSnapshot` の新 16 引数互換・`FuguChatAiPlugin` の DB 初期化失敗処理を読取りのみ確認（製品コード編集なし）。
- 必読正本の版確認（SHA-256 が Dot 再監査判定票 `2026-12-19-B-270-dot-audit-3.md` の revised 正本値と一致。判定票自体は変更なし）:
  - `docs/batches/B-270-CHAT-AI-ASSISTANT.md` = `DF6F347A7504F4D108F92C92044F8F6FF7A91BABC84EF8BC54FE8F42698693CF`
  - `docs/audits/2026-12-19-B-270-chat-ai-design.md` = `93C646DE10BDCEBC9038578C1CC7E74A399F9A5036DA9B77C6E723BCB51863A0`
  - `docs/audits/2026-12-19-B-270-chat-ai-additional-design.md` = `3FEE2F0BB559A18DFAB35F39EAE7D4B349A87025CBC8E0379D51C215B37F1C67`
  - 併読: 前回レポート `2026-12-19-B-270-patrol-B.md`、修正レポート `2026-12-19-B-270-L2-impl-report.md` §6、`2026-12-19-B-270-L1a-impl-report.md` §7、`2026-12-19-B-270-L1b-impl-report.md` §13、`2026-12-19-B-270-L3a-impl-report.md` §8、`2026-12-19-B-270-unit-test.log` 末尾サマリ（chat-ai 354 tests / failures=0 / errors=0 / skipped=1、companion 514 tests PASS、jar 確認。Gradle 再実行は制約により未実施）。

## 結論

**VERDICT: PASS（P0=0 / P1=0）**

`P0=0 / P1=0 / P2=8（残存） / P3=12（残存 11＋新規 R-1）`

前回 P1 の B-1（世代アンカー検証不能時の fail-closed）・B-3/A-2（本人日次上限の耐久照合）はコード・テスト実体で解消を確認した。B-2 は L1b の handoff 直列化で解消されており、DB 境界で新たな P1 相当の指摘はない（`markSent` の TX 内再照合なしは前回 B-12 の P2 として残存）。任意修正の B-11/B-13/B-21 も解消を確認した。修正による新たな P0/P1 の混入は認められない。

## 前回 P1 の解消確認（コード・テスト実体）

### [P1 B-1] 世代アンカー欠落/空/不正時の fail-closed — 解消

- `ChatAiDatabase.java:751-760`: `loadGenerationAnchors()` が検証不能（`false`）で DB に痕跡がある場合は `IllegalStateException` を投げ、`openAndReconcile` の catch（`:731-747`）で `ready=false`・接続クローズまで行う。以後の読取・保存は全て例外完了になる。「アンカーを消せば DB が権威になる」経路は閉じた。
- `ChatAiDatabase.java:857-894`: 欠落（`:861-863`）・空白のみ（`:865-868`）・外国形式（ヘッダ不一致）は検証不能として `false`、番号行の不正形式は `IOException` で落とす（`:876-891`、従来どおり）。読取不能（権限・ディレクトリ等）は `readAllLines` の `IOException` がそのまま伝播して fail-closed。
- `ChatAiDatabase.java:897-920`: 痕跡判定は全 9 テーブル（`chat_history_state`/`chat_messages`/`chat_consents`〈撤回済み含む全行〉/`chat_requests`/`chat_usage`/`chat_personas`/`chat_budget_reservations`/`chat_budget_ledger`/`chat_meta`）を `EXISTS` で確認しており、漏れはない。無痕跡の virgin DB のみ初回として許可され、アンカーが作成される（`:835` の書込）。
- 初期化順序: スキーマ適用後にアンカー読込→痕跡判定→世代 reconcile（`:709-730`、`:751-836`）の順で、痕跡チェック前にアンカーが上書きされる経路はない。通常起動（アンカー存在）での DB 側世代・撤回行の学習とアンカー再書込（`:786-807`、`:835`）、アンカー先行時の履歴 purge＋撤回再適用（`:774-822`）は前回どおり維持されている。
- アンカー親 fsync（B-21）: atomic move の後に親ディレクトリを `FileChannel.force(true)` する処理が追加された（`ChatAiDatabase.java:964-978`、非対応環境は無視する best-effort）。
- テスト実体: `ChatAiDatabaseTest.java:179-191` virgin 初回成功＋アンカー作成、`:194-203` アンカー欠落＋痕跡で fail-closed（`ready=false`・読戻し不能）、`:206-213` 空アンカー、`:216-224` 不正形式行でいずれも `initialize()` 失敗。既存の旧 DB 復元検知（`ChatAiDatabaseTest.java:126-146`、`HistoryStoreTest.java:170-204`）と通常起動はアンカー存在前提でそのまま通過する（unit-test.log の 354 PASS に含まれる）。
- 配線境界: `FuguChatAiPlugin.java:65-71` は初期化例外を捕捉して警告ログのうえサービス生成を継続する（ready=false のまま質問は閉じ、docs/撤回は到達可能）。サーバ起動自体を落とさず fail-closed する形で、通常起動（アンカーあり）の回帰はない。

### [P1 B-3 / A-2] 本人日次上限の耐久照合 — 解消

- `RequestLedger.java:65-73`: `DailyLimitExceededException`（`public static final`、無引数＋メッセージ付きコンストラクタ）を新設。
- `RequestLedger.java:98-144`: `reserveAsync(accepted, dailyLimit)` が単一 TX 内で、既存 `request_id` は同一性検証後に読戻し（`:107-114`、日次再判定なし）、新規挿入時のみ `enforceDailyLimit`（`:115-117`）を通してから挿入する（`:122-142`）。`dailyLimit<=0` は 1 として扱う（`:102`）。
- `RequestLedger.java:152-183`: 同一 TX で `chat_usage` 成功数（`:157-166`）＋未解決 `ACCEPTED/SENT/UNKNOWN` 件数（`:168-179`）を集計し、`>= effectiveLimit` で `DailyLimitExceededException` を投げる（`:180-182`）。両 SQL ともプレースホルダ 2 個に bind 番号 1,2 を正しく設定している（目視照合済み）。COMMITTED は `chat_usage` 側のみで数えられ二重計上されない（pending 側は COMMITTED を含まない）。
- 例外処理: `runInTransaction`（`ChatAiDatabase.java:520-561`）は COMMIT 前の失敗を確定的ロールバックして元例外を再throwする（`:542-553`）ため、日次拒否は挿入なし・ロールバック確定のまま future の cause 連鎖で検出可能になる。SQL 故障時は `SQLException` が伝播して汎用失敗（送信前 abort）側に倒れ、日次拒否と誤認される経路はない。
- 旧互換: `reserveAsync(accepted)` は `Integer.MAX_VALUE` 委譲で従来どおり（`RequestLedger.java:84-86`、上限チェック自体をスキップ）。production のサービス経路は 2 引数版のみを使うことを grep で確認した（`ChatAiService.java:891,2837-2842`）。
- L1b 配線との整合: `ChatAiService.java:886` で受理時設定値から `dailyLimitFor`（`:2462-2465`、`max(1, ...)`）を渡し、`:894-917` で cause 連鎖（`:2471-2483`、12 段まで・クラス名マッチ含む）から日次拒否を検出してメモリ枠を戻し REJECTED とする（送信・表示・履歴なし、CD は契約どおり残存）。reload ではリミッタを差し替えず `reconfigure` する（`:524-528`）ため、CD/日次/処理中状態が消えない。
- テスト実体: `RequestLedgerTest.java:273-282` cause 連鎖検証ヘルパ、`:305-321` 成功 50 件相当（`chat_usage` 投入）→新インスタンスで 51 件目拒否・行が増えない（再起動相当）、`:324-342` ACCEPTED/SENT/UNKNOWN の枠計上と FAILED での解放、`:345-369` COMMITTED の一重計上（limit 1 拒否 / limit 2 許可 / 2 件目拒否）、`:372-389` プレイヤー・日付スコープ、`:392-404` `dailyLimit=0` の 1 扱いと既存 ID の再判定なし。サービス側は `ChatAiServiceTest.java:894-933`（フェイク台帳での再起動相当・送信 0・枠戻し）と `:936-953`（reload で同一リミッタ維持）。実 DB ＋サービス同時の E2E テストはない点は残存 P3（B-25）に含めた。

### [P1 B-2] handoff 直列境界（DB 境界の確認）— 解消（L1b 側）

- `ChatAiService.java:1127-1146`: 最終再照合（`canHandOffLocked`）・残時間判定（`remainingMillis > 0`）・非ブロッキング送信開始（`completeAsync` の呼び出しと future 取得）までを同一 `handoffLock` 区間で行い、HTTP 結果待ちのみロック外。送信開始前の残時間判定も開始前に移っている。
- DB 境界での追加確認: `RequestLedger.markSentAsync`（`RequestLedger.java:189-218`）自体は状態確認のみで同意・世代の再照合を持たないが、production 経路では `markSent` の後に上記ロック内ゲートを通ってからクライアントを呼ぶため、撤回/clear/reload がゲート前に挟まれば送信開始自体が起きない。ゲートで止まった場合は `abortBeforeSend` が `sentPersisted` でも立証済み無課金として `fail(..., true)` で確定する（`ChatAiService.java:1454-1463`）が、これは `completeAsync` が未呼出であることがコード上保証されるため正当であり、新たな P1 にはしない。TX 内再照合を持たない点自体は前回 B-12（P2）として残存させる。

### 任意修正の確認

- **[P2 B-11] `saveConsentAsync` の tombstone 恒久化 — 解消**: `ChatAiDatabase.java:347-364` の upsert が `revoked_at_ms=COALESCE(既存値, 新規値)` となり、同一 `consent_id` の無撤回再保存では DB の撤回を解消しない。アンカー連動は TX 確定後の読戻し値で行い（`:371-379`）、tombstone の remove は行わない。テスト `ChatAiDatabaseTest.java:226-246`（再保存で復活しない＋再起動後も失効維持）で確認。
- **[P3 B-13] `splitForChat` の前進保証 — 解消**: `KnowledgeDoc.java:33-36` で上限 2 未満を `IllegalArgumentException` とし、`:48-56` でサロゲート調整後の防御的 +2 前進を併記。production 呼出は 1500 字固定（`ChatAiCommand.java:193`）で不変。テスト `KnowledgeSearchTest.java:90-101`（上限 1/0/負数の例外、サロゲート境界の前進）で確認。
- **[P3 B-21] アンカー親 fsync — 解消（best-effort）**: `ChatAiDatabase.java:969-978`。Windows 等でディレクトリ fsync が非対応の場合は無視されるため、効果はプラットフォーム依存である旨を残存注意として下記に記す。

## 修正による新たな P0/P1 の混入確認

- TX 内集計 SQL の bind/例外処理: `chat_usage`・pending 両 SQL の bind 数・番号を目視照合し漏れなし。日次例外はロールバック確定で再throwされ、仮に rollback に失敗しても suppressed 付きで元の `DailyLimitExceededException` が cause 先頭に残るため、サービス側検出が壊れる経路はない。
- `runInTransaction` とのラッパー: `DailyLimitExceededException` は `RuntimeException` のため `callSerial` の `CompletionWrapper` に包まれず直接 future の例外になる。`SQLException` 系は包まれるがサービス側で汎用失敗に倒れる（fail-closed）ことを確認。
- アンカー検知の SQL・初期化順序: 痕跡判定は全 9 テーブルで漏れなし。検証不能＋痕跡時はスキーマ TX コミット後に失敗するが、データ行は一切変更されず `ready=false` で閉じる。virgin DB（スキーマのみ・アンカー書込前に落ちた初回起動を含む）は再起動で再試行可能であり、通常運用（初回起動でアンカー作成済み）に回帰はない。
- L3a の `PlayerDataSnapshot` 16 引数化と L2 互換: canonical record は 16 コンポーネント（`PlayerDataSnapshot.java:21-37`）、旧 15 引数互換コンストラクタが末尾に unavailable な `lifeHistory` を補って委譲する（`:44-77`）。`empty()` も 15 引数版経由（`:170-188`）。L2 の `ChatPromptBuilderTest.java:26-42` は 15 引数版で構築しており互換がテストで担保される。builder の `formatForModel(scope, approved, needed)` 呼出（`ChatPromptBuilder.java:143-157`）はシグネチャ不変で、外部では `lifehistory.*` が射影層で落とされ（`FieldAllowList.java:136,174`）、LOCAL のみ描画される（`PlayerDataSnapshot.java:509-514`）。unit-test.log の 354 PASS が全域の回帰がないことの裏付けになる。
- `RequestLedger` 新旧テスト: 既存 11 件（1TX 成功確定・冪等・同意/世代拒否・予算遷移・再予約競合等）は 1 引数 `reserveAsync` 委譲のまま通過し、新規 5 件（日次系）が追加されている（`RequestLedgerTest.java:304-404`）。旧 `reserveAsync(accepted)` の無制限委譲が production から使われていないことも grep で確認済み。

## 前回 PASS の回帰確認

- 1TX 成功確定（COMMITTED＋ペア＋100 ターン剪定＋受理日 usage、既 COMMITTED は読戻しのみ）: `RequestLedger.java:246-299` と `RequestLedgerTest.java:86-184` は不変で通過。
- 予算 ready/保存単価確定/不一致 UNKNOWN_PENDING: `BudgetLedger.java` は今回の修正対象外で不変（`confirmAsync` の保存単価再計算 `:352`、見積検算テスト含め通過）。
- 履歴 200 行/100 ターン/関連 5/clear: `HistoryStore.java` は不変（`recentAsync:66`、`relatedAsync:98`、`clearAsync` の 1TX＋世代+1 も不変）。
- 知識 18 本/外部フォールバック・プロンプト安全ルール/外部除外・整形/JSON: 対応ファイルは `KnowledgeDoc`（B-13）・`ChatJson`（L1a の空 usage 是正）以外は契約不変で、unit-test.log の全 PASS が裏付けになる。
- 設定既定: `config.yml` の既定（予算 OFF・`allow-external-dir:false`・保持 365 日）は前回確認から不変。

## 残存・新規指摘（重大度順）

### P2（前回からの残存 8 件。再評価しても昇格なし）

- **[P2 B-4] 成功確定 TX がログイン/構成世代・期限を再照合しない**: `RequestLedger.java:259-267` の照合は履歴世代・同意のみ。サービス側では commit 決定前に同一ロック内でプレイヤー単位エポックを照合する（`ChatAiService.java:1337-1346`）ため窓は狭まったが、決定後の TX await 中（`:1361-1367`）に reload/再ログインが起きても TX は履歴＋usage を確定する（表示はゲートで止まる）。TX 内再照合の情報源（現行世代の取得コールバック）がない点は前回どおり。
- **[P2 B-5] 予約超過で経路を停止する仕組みがない**: `BudgetLedger.java:352-355` は不一致時に `UNKNOWN_PENDING` 保持のみで、`chat_meta` 等への経路停止フラグは存在しない（grep 確認）。超過額は当該日キャップに算入されるが、残キャップがある限り同日後続送信は継続できる。
- **[P2 B-6] 予算実費を現行設定単価から逆算して confirm へ渡す**: `ChatAiService.java:1504,1523` の `computedCostMicros` が現行 config で計算し `BudgetLedger.confirmAsync`（`BudgetLedger.java:298-299`）へ渡す。台帳側は保存単価で再計算して不一致を弾くため誤確定は起きないが、reload で単価が変わった飛行中要求は検証可能な実 usage があっても `UNKNOWN_PENDING` に固定され回復不能になる。API を「実トークンのみ受け取り費用は台帳側算定」への是正は未実施。
- **[P2 B-7] トークン見積の枠組み定数（16＋8/件）が根拠未固定**: `BudgetLedger.java:165-166`。テキスト部のバイト上界は妥当な上限になり得るが、枠組み分はプロバイダ/モデル仕様に根拠付けされておらず、超過時は事後的に `UNKNOWN_PENDING` へ倒れるのみで送信前の予防にはならない。
- **[P2 B-8] `purgeExpiredAsync` が production から呼ばれていない**: 定義（`HistoryStore.java:292-305`）のみで、起動時・日次の呼出配線がない（`src/main` 全域 grep で呼出ゼロを確認）。読取時 cutoff はあるため表示・文脈には出ないが、365 日超の本文が物理残留し続ける。
- **[P2 B-9] 外部知識の承認アンカーが外部 dir の親直下**: `KnowledgeBase.java:248-255`。親へ書込可能な主体が docs・manifest・アンカーを一貫改変すれば指紋照合を通る。同バイト検証自体は堅牢だが承認の起点が攻撃可能領域にある。
- **[P2 B-10] 外部知識のサイズ上限チェック前の全文読込**: `KnowledgeBase.java:263-265` は `readAllBytes` の後に長さ判定をし、`:334-340` は `Files.size` 確認後に `readAllBytes` する（確認〜読込間の肥大化は SHA 不一致で落とすが読込自体は発生）。巨大 manifest での OOM/停止の窓が残る。
- **[P2 B-12] 予約が複数 TX に分裂（台帳/予算/SENT が別 TX）**: `RequestLedger.java:98-144,189-218`、`ChatAiService.java:1090-1116` の順序呼出。崩壊窓は全て安全側で起動時 reconcile が回収するが、正本 §3.3 の「同じ TX」契約には未達。`markSentAsync` は状態確認のみで同意・世代・予算予約の存在を TX 内で再照合しない（サービス側 handoff ゲートに依存。B-2 の DB 境界確認を参照）。

### P3（残存 11 件＋新規 1 件）

- **[P3 R-1・新規] `v1` ヘッダのみのアンカーは「検証可能」扱いで痕跡チェックを迂回する**: `ChatAiDatabase.java:866-893` はヘッダ一致かつ全行パース可能であればエントリ 0 でも `true` を返し、`reconcileAnchors`（`:753`）は痕跡判定を行わない。clear/撤回が起きた後にアンカーがヘッダのみへ書き換えられた（または atomic move の喪失で旧内容へ戻った）状態で旧 DB が復元されると、世代・撤回が復活しうる。ただし通常の未 clear/未撤回状態ではヘッダのみが正規状態であり、起動時に DB 側の世代・撤回行からアンカーが再構築される（`:786-807,835`）ため、顕在化には「アンカーの内容喪失」と「旧 DB 復元」の複合が必要で P1 には昇格させない。厳密には、DB に generation>=1 または撤回済み行がある場合にエントリ 0 のアンカーを検証不能として扱う選択肢と、運用条件の明記を検討されたい。
- **[P3 B-14] 同梱知識の不採用ファイルで番号が詰められる**: `KnowledgeBase.java:191,359` の `numberDocs` は採用分のみに連番を振る。将来 1 本が破損すると後続番号がずれ `/ai docs <番号>` の案内が狂う（現行 18 本は全て有効のため潜在的）。
- **[P3 B-15] jar 同梱に README.md が含まれる**: `build.gradle.kts:41-44` の `include("*.md")` が `docs/player/README.md` も `knowledge/` へコピーする。採用はされない（無害）が、「knowledge/*.md（18 本）」の数え方と齟齬する。unit-test.log の jar 確認は「採用 18 本（README 除く）」と記録されている。
- **[P3 B-16] 関連履歴が行単位選択のため不完全ペア・非交互列を持ち込み得る**: `HistoryStore.java:66,98`。送信先によっては非交互メッセージ列を拒否されうる。
- **[P3 B-17] プロンプト知識の合計 3600 字にタイトル行が含まれない**: `ChatPromptBuilder.java:181-194`。残量は抜粋長のみ減算し、空抜粋は `continue` で件数枠も消費しない。抜粋自体の上限は満たすため軽微。
- **[P3 B-18] rollback 失敗時も元例外を再throwし、`setAutoCommit(false)` が try 外**: `ChatAiDatabase.java:526,542-549`。コミット不明と確定的失敗の区別が rollback 失敗時に崩れる。
- **[P3 B-19] `AnswerFormatter` の行頭処理の残存エッジ**: `AnswerFormatter.java:112-114` の全行字下げ除去（フェンス内コードのインデントも消える）は現行仕様として固定されている旨が報告されている。チャット平文としては軽微。
- **[P3 B-20] `ChatJson` の孤立サロゲート受理・重複キー後勝ち**: 空 usage の扱いは是正済み（`ChatJson.java:113-117`、L1a §7）。残りは `\u` のペア検証なしの `(char)` 化（`:314-320`）と重複キーの後勝ち（`:257`）。サービス側は usage の null フィールドを UNKNOWN 側へ倒すため実害なし。
- **[P3 B-22] `HistoryStore.appendPairAsync` は台帳を経由しない死コード**: `HistoryStore.java:253`。production 呼出ゼロ（テストのみ）を確認。package-private 化等の誤用防止が望ましい。
- **[P3 B-23] 保存 ON/OFF の設定が config に存在せず常時保存**: `ChatAiService.java:1365-1366` が `saveHistory=true` を固定で渡す。台帳側は false 経路を実装・テスト済みだが、per-player 保存 OFF の設定・配線はない。仕様として常時保存なら明記が望ましい。
- **[P3 B-24] 予算スコープが `external_all` のみ**: `BudgetLedger.java:447`。現行 config は単一外部経路のため全体キャップとしては保守的で実害なし。複数経路化時にスコープ分割が必要。
- **[P3 B-25] テスト網羅の残り**: B-1/B-3/B-11/B-13 の回帰テストは追加されたが、(1) COMMIT 不明/ロールバック確定の障害注入テスト、(2) B-8 の purge 配線テスト、(3) 関連履歴への保持期限 cutoff 確認、(4) 外部知識のアンカー SHA 不一致（manifest 側改変）テスト、(5) R-1 のヘッダのみアンカーケース、(6) 実 DB＋サービスを通した日次再起動 E2E（現状は実台帳テストとフェイクサービステストの分離担保）、(7) `RequestLedgerTest.java:151-166` は再保存後の同意失効（B-11 修正後）のため、世代失効と同意失効のどちらで拒否されたかが読み分けられない点が残る。

## 未確認事項・限界

- Gradle 実行・ライブ検証・実クライアント検証は制約により未実施。単体テストの green は指揮官実行ログ（`2026-12-19-B-270-unit-test.log`、chat-ai 354 PASS / skipped 1 は symlink 前提条件、companion 514 PASS、`:fugu-chat-ai:jar` 確認）への依存であり、テスト結果 XML・生成 jar の実物は作業ツリーの `build/` に残っていないため独立に再確認できなかった（javap によるクラス確認も実行できず、シグネチャ同一性はソースとコンパイル成功ログで確認した範囲に限る）。
- `ChatAiService`/`ChatAiCommand`/`ConsentService`/`FuguChatAiPlugin` は B 観点の配線 slice のみ読取した（コマンド権限・同意 UI・レート制限詳細の判定はパトロール A 担当。B-6 はその範囲で得た所見）。
- `FieldAllowList`/`PlayerDataSnapshot` の射影詳細はパトロール C 担当。本報告書は 16 引数互換と builder 経由の契約までを確認した。
- `docs/player/*.md` 本文の事実正確性はパトロール D 担当。
- B-21 の親ディレクトリ fsync は best-effort で、Windows ではディレクトリの `FileChannel.open` が失敗し無視される。対象サーバー OS での実効性は未確認。
- R-1 は静的読解による所見であり、実ファイルでの再現実験は行っていない（コード上の経路は追えるため推測ではないと明記する）。

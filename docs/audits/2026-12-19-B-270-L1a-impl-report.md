# B-270 L1a 本体基盤 実装報告書

- 実施日: 2026-12-19（B-270 L1a 担当・サブエージェント）
- 作業場所: `wt-b270-chat-ai`（ブランチ `feat/b270-chat-ai`、基準 HEAD `a0b7e5bc` L0骨格）
- 正本: `B-270-CHAT-AI-ASSISTANT.md`／設計メモ／追加設計メモ（revised v3）／Dot判定票3（変更なし）
- **Gradle 未実行**（指示どおり。統合コンパイル・テストは指揮官実行。静的精読のみで検証）。git commit なし。実API・本番・秘密への接触なし

## 1. 実装ファイル（所有範囲のみ）

| ファイル | 内容 |
|---|---|
| `ChatAiConfig.java` | `from(FileConfiguration)` 厳密読込を実装。全キー（設計§4.2＋追加§1.3/§4.2/§7）を `config.yml` 既定値で補完し、範囲は config コメントどおり clamp。欠損キーは既定値、型不正（数値位置の文字列・小数、真理値位置の文字列、文字列位置の数値）・不明/非文字列 provider・有効経路（base-url が http/https でクエリ/フラグメント/ユーザ情報なし、model 非空、env 名が `[A-Za-z_][A-Za-z0-9_]*` かつ128字以内）は `enabled=false` へ倒す fail-closed（暗黙フォールバックなし、不明 provider 時は不活性プレースホルダ `LOCAL`＋停止）。`temperature` 非有限は設計どおり `0.6`、有限範囲外は clamp。秘密値は保持せず env 名のみ（不正な env 名はクリアして停止）。非活性 provider の値はそのまま保存し、活性化時に再検証。コンストラクタは null 部分レコード/文字列を既定へ寄せる（`defaults()` との相互再帰を避けるため既定ファクトリ経由） |
| `ChatAiCommandParser.java` | 予約語8語（大文字小文字無視）、引数なし→HELP、自由文→QUESTION（連結）、docs（番号正規化/検索語は text・argument 両方へ）、persona（表示/reset 完全一致のみリセット、それ以外は自由文保存）、clear/status/reload、consent（表示/grant/deny/revoke、nonce欠落は空文字、未知動詞→UNKNOWN）、history（既定5、1..20、それ以外→UNKNOWN）。長さ上限（質問 `limits.max-question-chars` 既定200／persona `persona.max-chars` 既定200）は設定依存のためパーサは切詰めず全量を返し、**上限判定は L1b のコマンド/サービス層**（下記§4）。タブ補完: 第1引数（admin のみ status/reload）、第2引数（persona=reset／consent動詞／docs番号1..N／history件数 1,5,10,20）、第3引数以降なし（nonce を補完しない） |
| `ChatAiClient.java` | OpenAI互換 `/chat/completions`、常に `stream:false`、既定 Transport は `Redirect.NEVER`＋接続10秒＋`Accept-Encoding: identity`、読取中バイト上限（`request.response-max-bytes`、超過は IOException として送出側で UNKNOWN 化）。鍵は設定の env 名→注入 envLookup のみ、Authorization は空なら付けず、鍵・URL・本文は errorCode に入れない。分類: 未送出証明できる局所拒否（空メッセージ/無効経路・モデル/閉鎖後）のみ `FAILURE_NOT_BILLED`、Transport 到達後（タイムアウト/IO/中断/実行時例外/非2xx含むリダイレクト/非identity/上限超過/不正JSON）は全て `FAILURE_BILLING_UNKNOWN`（追加§3.5 の厳密解釈）。2xx＋内容ありは usage 欠落でも SUCCESS（usage=null、予算確定は L2 台帳側）。再送・フォールバックなし。`enabled=false` でも送信自体は行う（有効化ゲートはサービス層の責務） |
| `ChatRateLimiter.java` | インメモリ契約: 個人 in-flight 1（同時再取得→PERSONAL_IN_FLIGHT、優先順位は 実行中>CD>日次>全体）、CD は受理時単調時計で開始し失敗後も残存、境界ちょうどで解除。日次は**保留予約時点で加算**し、`complete(success)` で確定維持・`complete(false)` で受理日キーから戻す（exactly-once、未知/二重完了は no-op）。全体同時は `request.max-concurrent`（1..8 に防御 clamp）。`dayKeyTokyo` は Asia/Tokyo−2時間の日付。null プレイヤーは無変更で拒否。**DB 要求/予算台帳（正本§3）が権威であり、本クラスは高速ゲート。統合は L1b `ChatAiService` の責務**（§4） |
| `AnswerFormatter.java` | 空→`""`、改行正規化、フェンス行除去（中身は平文維持）、見出し/引用/罫線処理、箇条書き3種→`・`（番号リストは維持）、リンク/画像/自動リンクは可視文字のみ、太字/斜体（snake_case を壊さない）/コード/取消線のマーカー除去、タブ→空白・他制御文字除去、行頭行末の空行除去と空行3連→2連圧縮、行数→文字数の順で切詰め（省略記号なし、サロゲートペアを割らない） |
| `ChatJson.java` | 依存なし厳密 JSON パーサ（深さ64、末尾ゴミ・制御文字・不正エスケープ拒否）。`chatCompletionsBody` は `stream:false` 常時、max_completion_tokens は正値のみ、temperature は有限のみ、reasoning_effort は非空のみ出力。`extractContent` は `choices[0].message.content`（文字列のみ）。`extractUsage` は prompt/completion/total＋input/output 別名、負数/非整数/文字列は不正として空（課金不明側） |
| `core/ActionBarLease.java` | Dot P1 準拠。`Gateway` 注入境界のまま。**既定は無効ゲートウェイでチャットのみ**（`outboxGateway()` は常時不活性）。実 `ActionBarOutbox` 配線は `outboxGateway(boolean)` の明示承認境界越しのみ（`true` は別承認＋B-270固有証跡後に限る旨を Javadoc に明記）で、`status→State.NONE` 確認と同一処理連続区間内の `acquire` 一回のみ、空白テキストはゲートウェイへ触れる前に拒否、`renew` は前回送信から4 tick以上かつ開始から単調時計30秒未満（境界ちょうどは拒否）のときだけ送信し、4 tick未満は送信せず停止もしない（終端省略→release 可能）、30秒到達/空白/`false`/例外は恒久停止・再取得なし、`release` は自トークンのみ最大1回試行（停止後も可、例外は握り潰し）。Core不在/旧API（`LinkageError`）/未登録/停止は全て fail-closed でチャット継続。直接送信・生パケット・反射送信なし。`LeaseToken` はクラス外へ出ない。TTL は B-272 既定 2,000ms。描画保証とはしない旨を明記 |

## 2. 公開シグネチャ変更（最小追加のみ）

- 変更なし（既存公開メソッド/レコード/enum は維持）。追加は次の2点のみ:
  - `ChatAiCommandParser.DEFAULT_HISTORY_COUNT` / `MAX_HISTORY_COUNT`（定数追加）
  - `ActionBarLease.outboxGateway(boolean ownerUseApproved)`（オーバーロード追加。無引数版は従来どおり常時無効を返し、既存呼び出し `ProgressNotifier()` の挙動は不変）
- 非公開の変更: `ActionBarLease` の private コンストラクタへ tick 起点引数を追加、`ChatAiClient` の private フィールド/生成ロジック、`ChatAiConfig` の private 既定ファクトリ群。

## 3. テスト（新規6ファイル・JUnit5・フェイク/一時データのみ・実HTTPなし）

| ファイル | 件数 | 主な検証観点 |
|---|---|---|
| `ChatAiConfigTest` | 11 | 既定値と config.yml 全キーの一致、null/空、正常ラウンドトリップ、provider 大小文字と env 名解決、不明/非文字列 provider の停止、数値全範囲 clamp、temperature 非有限フォールバックと clamp、型不正（文字列数値/小数/真理値/数値文字列）の停止、活性経路不正（スキーム/クエリ/空白モデル）の停止と非活性ゴミの無害さ、秘密様 env 名のクリア＋停止、空白 persona/policy の既定復帰 |
| `ChatAiCommandParserTest` | 13 | 引数なし/null→HELP、予約語大小文字、自由文連結、質問200/201字と persona 200/201字の無切詰め保存（上限判定はサービス層）、docs番号/前方ゼロ/検索語/負数、persona表示/reset完全一致/複合文、consent各動詞と nonce 欠落・未知動詞、history 既定/1/20/境界外/非数値、clear/status/reload の付随引数、補完（第1引数 admin差、第2引数各種、docs番号、history件数、第3引数なし） |
| `ChatAiClientTest` | 13 | フェイク Transport で成功（内容・usage・URL・Bearer・timeout・`stream:false`・鍵が本文/errorCodeに入らない）、endpoint 正規化（末尾スラッシュ/完全URL/不正スキーム）、HTTP500/301 の単回 UNKNOWN、タイムアウト/IO/中断/Runtime の分類と秘密非混入、非identity拒否（小文字大文字）、不正2xx（非JSON/choices欠落/空内容/末尾ゴミ）、usage欠落でも成功、usage別名と不正usage、65KiB超過拒否、空メッセージ/無効経路は未送信 NOT_BILLED、env 名のみ参照（値なし/名前なしで Bearer 空）、close 後拒否。併せて ChatJson のエスケープ・本体形状・usage抽出・unicode surrogate 抽出を検証 |
| `ChatRateLimiterTest` | 10 | CD境界（10秒ちょうど解除・残量ms）、CD0、個人実行中優先、保留予約の日次加算と失敗時戻し・成功時維持・日キー分離、失敗後もCD残存、全体同時2の解放、complete冪等、受理日と異なる完了日でも受理日を戻す、null無変更、東京02:00境界（01:59:59→前日/02:00:00→当日） |
| `AnswerFormatterTest` | 11 | 空入力、インライン装飾除去（太字/斜体/snake_case維持/コード/取消/リンク/画像/自動リンク）、行頭変換（見出し/引用/箇条書き→・/番号維持/罫線）、フェンス中身維持、改行・タブ・制御文字、空行圧縮、25行・1200字切詰め、サロゲート境界（割らない/ちょうど含む）、カスタム上限、数式・時刻テキストの維持 |
| `core/ActionBarLeaseTest` | 18 | 空きで1回取得・保持（TTL/env不使用）、既存他ownerありで初回送出0、空白/null でゲートウェイ未参照、非テキスト部品は送信可、null引数 fail-closed、取得拒否でチャットのみ、4 tick境界（3で未送信・4で送信・成功で起点更新）、4 tick内終端は完了renew省略＋自トークンrelease、30秒境界（直前可/到達時不可・恒久停止・release可）、gateway false で恒久停止・再取得なし、空白renew未送信、release冪等・自トークンのみ、renew失敗後もrelease試行、例外（Runtime/LinkageError）各経路の fail-closed、旧要求 cleanup が新リースへ触らない、既定ゲートウェイ無効・承認ゲートウェイも未登録Coreでは不活性、直接送信0を各ケースで確認。描画は主張しない |

実行は指揮官側の統合テスト待ち（**Gradle 未実行**）。コンパイル面は L0 シグネチャと `ActionBarOutbox` 実API（`status/acquire/renew/release` の静的メソッド＋`ActionBarStatus.State`）を精読して静的に合わせた。

## 4. 未確認・他レーン依存（L1b/L2 への申し送り）

- **長さ上限の適用点**: 質問200字（`limits.max-question-chars`）と persona 200字（`persona.max-chars`）は設定可変のためパーサでは判定せず、L1b コマンド層で設定値により拒否すること（CD非消費・保存なし）。拒否文言の文字数は設定値から出すこと。
- **レート制限と台帳の統合**: `ChatRateLimiter` はインメモリ契約のみ。受理予約の永続化（`chat_requests`/`chat_budget_*`、保留予約も日次上限へ加算、成功TXでの確定）を L2 台帳＋L1b サービスで接続すること。本クラスの日次カウントは再起動で消える点に注意（起動時は台帳から再照合し、本クラスへ再投入する設計が要る）。
- **クライアントの有効化**: `ChatAiClient` 自体は `enabled` を見ない。機能ON・経路許可・同意・予算の各ゲートはサービス層。`usage=null` の成功応答は予算側で UNKNOWN_PENDING 保持とし、解放しないこと（追加§4.2）。全体同時2はリミッタ側で担保済み（クライアント内セマフォなし）。
- **アクションバー配線**: `ProgressNotifier`（既定コンストラクタ）は無引数 `outboxGateway()`＝無効のまま。**実送信は別承認＋B-270固有証跡までは有効化しない**こと。有効化する場合は `outboxGateway(true)` へ切替え、`tryStart` は同一要求につき最大1回・メインスレッド・表示ゲート通過直後に呼ぶこと（本クラスはサービス側の本人/世代/権限/同意/期限を再確認できない）。終端は「renew 成功時のみ完了 renew→release、失敗/間隔外は renew 省略して release」の順序を通知側で守ること。
- `ChatAiService`/`ChatAiCommand`/`FuguChatAiPlugin`/`consent/*`/`store/*`/`data/*` は他レーン所有のため未編集。上記申し送り以外に必要なシグネチャ変更の要請はない（L0 固定シグネチャで実装可能だった）。
- `docs` の番号最大値や `/ai history` の総表示量上限など、表示分割の上限は知識ベース（L2）側の責務。本パーサの docs 番号は `0..1_000_000` を数値として渡し、範囲外は知識側で案内する想定。

## 5. 残課題

- 統合コンパイル・単体テストの実走は指揮官待ち（本レポート時点で未確認）。エラーが出た場合は差し戻しを希望。
- `ChatAiConfig.from` の「型不正で全体停止」は安全側の解釈であり、欠損キーの既定補完とは非対称。運用で設定ミス時に docs ヘルプ等まで止まる懸念がある場合は、指揮官判断で「項目別フォールバック＋経路のみ停止」への緩和も可能（現状は正本の「無効設定は停止」に寄せた）。
- `AnswerFormatter` の行頭処理は通常行の字下げも除去する（引用解除と同一処理）。コード寄り回答のインデント保持が必要なら要調整。
- アクションバーの実相当証跡・owner 使用承認は未取得。本実装は証跡なしでもチャットのみで完結する設計であり、承認取得後に `outboxGateway(true)` 配線＋実クライアント検証（追加§8ケース）を行う必要がある。

## 6. 追記: AnswerFormatterTest 文字化け再作成と直接検証（2026-12-19 差し戻し対応）

- **事象**: 統合コンパイルで `AnswerFormatterTest.java` のみ文字化け（UTF-8→CP932 往復破損とみられ、日本語リテラルの引用符が壊れて構文エラー49件）。原因は前回作業時の当該ファイルへの PowerShell `Get-Content`/`Set-Content` 書き戻し。他ファイルは該当なし。
- **対応**: 当該ファイルを `write` ツールで UTF-8 のまま全面的に書き直し（PowerShell 書き戻し不使用）。意図した観点（設計メモ§5 AnswerFormatterTest: Markdown除去・行頭変換・1200字/25行切詰・サロゲート境界・空応答・制御文字正規化）を実装に合わせて復元。絵文字は `Character.toChars(0x1F600)`、制御文字は `(char) 1` 結合で生成し、生リテラル混入を回避。
- **直接検証（Gradle不使用）**: JDK25 `javac -encoding UTF-8` で所有実装7＋所有テスト6（＋コンパイル用に `fugu-core-api` の actionbar サブセットを一時出力へ、編集なし）をコンパイルし EXIT=0。JUnit Platform ランチャー直接実行結果: `AnswerFormatterTest` 11/11、`ChatAiConfigTest` 12/12、`ChatAiCommandParserTest` 13/13、`ChatAiClientTest` 15/15、`ChatRateLimiterTest` 10/10、`core/ActionBarLeaseTest` 19/19（直接実行 classpath に bungeecord-chat を追加。Gradle 実行時は推移依存で解決される環境差でありコード起因ではない）。
- **検証中に見つけた追加修正（いずれも所有テスト内）**:
  1. サロゲート検証ヘルパーの誤り（正常なペアの後半まで「孤立」と判定していた）を修正し、ペア消費式へ是正。観点は不変・強化方向。
  2. 空行圧縮（3連以上→2連、実装Javadocの契約）とリンク後空白保持の期待値を実装契約に合わせた。Markdown除去・上限・サロゲート・空応答等の観点自体は弱めていない。
  3. `ChatAiConfigTest`/`ChatAiClientTest` の `MemoryConfiguration`→`YamlConfiguration` 型修正（前者は `FileConfiguration` のサブタイプでなく、`ChatAiConfig.from(FileConfiguration)` へ渡せない。統合時の構文エラーに隠れて検出できていなかった）。
- **UTF-8 再スキャン**: 所有13ファイル（実装7＋テスト6）を UTF-8 strict で再読込し、全て decode OK・文字化けマーカー0・BOMなし・生制御文字0を確認（`TOTAL_BAD=0`）。
- Gradle 統合テストの再実行は指揮官側でお願いする（本追記時点では未実施）。所有外ファイルは未編集、git commit なし。

## 7. 追記: 独立パトロール A 指摘修正（A-2リミッタ部・A-3・A-10）

対象: `docs/audits/2026-12-19-B-270-patrol-A.md`。Gradle 未実行（並列修正中のため）。所有ファイル（実装3＋テスト2）のみ編集し、所有外は未接触。

- **[P1 A-2 リミッタ部] `ChatRateLimiter.reconfigure(ChatAiConfig)` を追加**: 正確なシグネチャ `public synchronized void reconfigure(ChatAiConfig config)`。`limits` と `maxConcurrent`（clamp 1..8、既存コンストラクタと同一ロジックへ共通化）だけを差し替え、`lastAcceptNanos`・`inFlightDayByPlayer`・`dailyCounts` は保持する。null config は `ChatAiConfig.defaults()`。再設定後の cooldown/dailyLimit/maxConcurrent は保持状態へ即時適用され、in-flight 枠が新上限以下になっても既存予約は追い出さず、新規受理だけが上限未満へ戻るまで止まる。L1b の reload はリミッタを差し替えず本メソッドを呼ぶ契約（シグネチャ不変で提供）。なお A-2 の永続化（起動時播種/台帳照合）は L2 台帳側の課題であり、本修正は「制限変更 reload で状態が消えない」部分のみを担う。
  - テスト追加（`ChatRateLimiterTest` 10→12件）: 受理→確定済み成功＋処理中予約の状態を作ってから再設定し、状態保持（in-flight/日次/CD起点）と新 cooldown=0・新日次上限・新同時上限の適用、解放後の正常受理を検証。`reconfigure(null)` が既定値へ戻しつつ状態を保持することも検証。
- **[P1 A-3] `ChatAiClient.close()` のメインスレッドブロック解消**: JDK25 `HttpClient.close()` は実行中リクエスト完了まで待機するため、`/ai reload`（メインスレッド）での `old.close()` が処理中リクエストの間メインを止めていた。`public void shutdown()` を追加し `HttpClient.shutdown()`（順序付き・非ブロッキング）で所有クライアントを閉じ、`close()` はこれへ委譲する（`HttpClient.close()` は呼ばない）。Javadoc に理由を明記。`closed=true` は従来どおり即時に立てて新規送信を局所拒否し、実行中リクエストは背景で自前のタイムアウトまで継続する（枠解放は呼出側の結了処理のまま）。冪等性は `AtomicBoolean` で保証し、例外は best-effort で外へ漏らさない。呼出側（L1b reload の `old.close()`）は変更不要でそのまま非ブロッキングになる。外部から注入された `HttpClient`（`ownsHttpClient=false`）には触れない。
  - テスト追加（`ChatAiClientTest` 15→20件）: shutdown の拒否・冪等、ブロックするフェイク Transport の処理中でも `close()/shutdown()` が2秒未満で戻ること（実行中リクエスト自体は背景で成功結了）、所有クライアント（実JDK HttpClient生成・ネットワーク不使用）の即時・冪等な閉鎖と以後拒否、外部注入クライアントの所有フラグ false と無傷のままの閉鎖通過。
- **[P3 A-10] `ChatJson.extractUsage`**: 3フィールド全て null（空オブジェクト・全null・認識可能フィールドなし）の usage は `Optional.empty()` を返すよう是正。部分的に存在する usage は従来どおり present で欠落分 null。サービス側が null usage を UNKNOWN 側へ倒す既存動作は不変（クライアントは SUCCESS＋usage=null のまま）。
  - テスト追加: 空オブジェクト・全null→empty、部分null→present（欠落null＋値あり）、`{"usage":{}}` の2xxでも SUCCESS＋usage=null。
- **検証（Gradle不使用）**: JDK25 `javac -encoding UTF-8` で所有実装7＋所有テスト6（＋コンパイル用 `fugu-core-api` actionbar サブセット、一時出力・編集なし）をコンパイル EXIT=0。JUnit直接実行: `ChatAiClientTest` 20/20、`ChatRateLimiterTest` 12/12、`ChatAiConfigTest` 12/12、`ChatAiCommandParserTest` 13/13、`AnswerFormatterTest` 11/11、`core/ActionBarLeaseTest` 19/19。編集5ファイルは UTF-8 strict で再読込し文字化けマーカー0・BOMなしを確認。Gradle 統合再実行は指揮官側でお願いする。所有外で必要な変更はない（L1b 側は `reconfigure` 呼出と reload の `close()` 維持のみ）。

# B-270 L1b（ChatAiService・ChatAiCommand・FuguChatAiPlugin・ProgressNotifier・同意）実装報告書

- 実施日: 2026-12-19（B-270 L1b 担当・サブエージェント）
- 作業場所: `wt-b270-chat-ai`（ブランチ `feat/b270-chat-ai`、基準 HEAD `a0b7e5bc` L0骨格）
- 正本: `B-270-CHAT-AI-ASSISTANT.md`／設計メモ／追加設計メモ（revised v3・特に §0〜§5・§8・§10）／Dot判定票3（変更なし）
- **Gradle 未実行**（指示どおり。同一モジュール並列ビルド衝突回避のため統合コンパイル・テストは指揮官実行。エラーが出た場合は差し戻しを希望）。git commit なし。実API・実データ・本番・秘密には非接触。並行レーン（L1a/L2/L3/L4/L5）のファイルと報告書は同一ツリーで進行中のため読み取り参照のみ行い、編集していない。
- 本レポートの対象は下表の L1b 所有ファイルのみ（テスト共有フェイク1本を含む）。

| ファイル | 区分 |
|---|---|
| `fugu-chat-ai/src/main/java/dev/fugu/chatai/ChatAiService.java` | 本実装 |
| `fugu-chat-ai/src/main/java/dev/fugu/chatai/ChatAiCommand.java` | 本実装 |
| `fugu-chat-ai/src/main/java/dev/fugu/chatai/FuguChatAiPlugin.java` | 本実装 |
| `fugu-chat-ai/src/main/java/dev/fugu/chatai/ProgressNotifier.java` | 本実装 |
| `fugu-chat-ai/src/main/java/dev/fugu/chatai/consent/ConsentPolicy.java` | 本実装 |
| `fugu-chat-ai/src/main/java/dev/fugu/chatai/consent/ConsentService.java` | 本実装 |
| `fugu-chat-ai/src/test/java/dev/fugu/chatai/ChatAiServiceTest.java` | 新規テスト |
| `fugu-chat-ai/src/test/java/dev/fugu/chatai/ChatAiCommandTest.java` | 新規テスト |
| `fugu-chat-ai/src/test/java/dev/fugu/chatai/ProgressNotifierTest.java` | 新規テスト |
| `fugu-chat-ai/src/test/java/dev/fugu/chatai/consent/ConsentPolicyTest.java` | 新規テスト |
| `fugu-chat-ai/src/test/java/dev/fugu/chatai/consent/ConsentServiceTest.java` | 新規テスト |
| `fugu-chat-ai/src/test/java/dev/fugu/chatai/ChatAiTestFakes.java` | 新規（テスト共有フェイク。追加ファイル） |

## 1. 実装内容

### 1.1 ConsentPolicy（追加設計 §1.1/§1.4）
- `currentPolicy()` は設定 provider から scope（local_verified/external）を決め、`policyFor(scope, categories)` は送信ポリシーを正規化して組み立てる。provider は小文字化、destination は前後空白と末尾 `/` を除去、model/版は trim する。
- 送信項目は scope で固定する: ローカル＝質問・型付きプレイヤーデータ・直近履歴・関連履歴・人格。外部（質問のみ）＝質問・公開知識のみ。外部個人データ（`sarashina.personal-data=true` のときだけ）＝質問・知識＋`player_data:<カテゴリ>`（本人選択分のみ）。
- 保持条件は設定値（履歴保持日数）から決定的に生成し、`consent.policy-version` と同意文面版 `v1` も hash に入れる。`computePolicyHash` は正規化した構造化フィールド（カテゴリ・送信項目はソート）を単位区切りで連結した SHA-256（64 hex）。集合の順序・末尾スラッシュ・provider 大文字小文字では hash が変わらず、provider/scope/送信先/model/カテゴリ/送信項目/保持/ポリシー版/文面版のいずれが変わっても変わる。
- `consentTextLines` は送信先（scope説明付き）・モデル・送信項目（日本語説明）・保持・撤回方法（`/ai consent revoke`）・「同意後も自動再送しない」旨を出す。外部では「質問文そのものが送信先に渡り、書いた個人情報は完全検出できない」警告も出す。クリックイベントは付けない（ボタンはサービス側）。

### 1.2 ConsentService（追加設計 §1.2/§1.3、Dot P1）
- nonce は SecureRandom 32文字（Base64url・24バイト）、有効期限は設定 `consent.nonce-ttl-seconds`（既定300秒）、発行時に本人の旧 nonce を失効させ、プレイヤー／ログイン世代／提示ポリシー／選択カテゴリに束縛する。
- `grant` は本人の一致・未使用・期限内・ログイン世代・最新ポリシー hash・カテゴリ一致を原子的（同期ブロックで消費）に検証し、単回消費後に永続化（`saveConsentAsync`）が成功した場合だけキャッシュして `true` を返す。失敗すれば何もキャッシュせず閉じる。他人の nonce は消費しない（本人だけが使える）。期限切れ・世代不一致・ポリシー不一致はその nonce を落として `false`。
- `deny` は nonce を無効化するのみで同意を与えない。`grantIssued`（追加）は発行時ポリシーを最新ファクトリで再構築してから `grant` するコマンド用入口。
- 有効同意判定はキャッシュのみ（非ブロッキング）で行う: `hasValidConsent`（hash一致・未期限・未撤回）と `hasValidConsentFor`（scope 一致＋保存カテゴリから最新ポリシーを再構築して hash 照合するため、設定変更で失効する）。DB 再読込は `refreshAsync(player, policy)`（追加）が非同期で行い、撤回済み行は tombstone、読込失敗は閉鎖状態を維持する。
- `revokeAll` は本人同一性のみで動作する（利用権限・機能ON・経路ONを一切見ない）。先にチャレンジ失効＋キャッシュ除去＋tombstone で即時閉鎖し、その後に耐久化（`revokeConsentsAsync`）を試み、成功した場合だけ `true`。失敗時は tombstone を残して閉鎖を維持し、成功通知は出さない（コマンド側）。tombstone は明示的な再同意（grant 成功）まで残り、再読込でも旧同意を同一実行内で復活させない。期限は設定 `consent.validity-days`（既定90日）を保存行の `expires_at_ms` へ固定する。
- 永続化は package 可視の seam ではなく `public ConsentService.ConsentStore`（追加）越しに行う。本番配線は `ChatAiDatabase` の L0 同意メソッドへ委譲し、テストはインメモリ版を使う。同意文面は `consentTextLines` を改行連結して行へ保存する（DB の `consent_text` 列）。

### 1.3 ChatAiService（追加設計 §3/§4/§6、Dot P1）
- 処理順序: 権限・空・文字数（コードポイント数、設定上限）・停止/経路可否の同期判定 → 非同期で起動時照合完了を待つ → 同意ガード（DB再読込＋キャッシュ判定。無効ならデータ取得・収集・台帳記録を一切せず同意案内を表示）→ 履歴世代の durable 再読込 → レート受理（`ChatRateLimiter.tryAcquire`。CD/日次/個人in-flight/全体同時）→ 受理固定値（requestId・受理日キー（東京02:00）・login/history/config 世代・provider・consentId・policyHash）を固定して台帳 `ACCEPTED` を耐久予約 → 受付チャット開始 → メインスレッド最小キャプチャ（Jobs/進捗/インベントリの `LivePlayerData.capture`）→ 非同期収集（ローカル＝必要なカテゴリだけ収集＋直近20/関連5＋人格。外部質問のみ＝収集自体を省略し履歴・人格も空。外部個人＝承認∩必要カテゴリのみ収集）＋知識検索（上位3件）→ プロンプト構築 → 予算見積＋耐久予約 → `SENT` 耐久化 → 送信直前再照合（同一ロックで取消と直列化。本人・接続世代・履歴/構成世代・権限・同意・期限）→ クライアントへ一度だけ引渡し → 成功時は commit 決定を同ロックで裁定し、単一TX（台帳確定＋履歴ペア＋使用回数）を確定してから予算実績（検証可能な usage のみ。欠落・超過は UNKNOWN_PENDING 保持）を確定し、メインスレッドで同一セッション本人へ表示する。
- 失敗分類: 未送信が立証できる失敗（`FAILURE_NOT_BILLED`・予約/見積/送信前 abort）は予算解放・履歴なし・成功回数なし（CD は残る）。課金不明（`FAILURE_BILLING_UNKNOWN`・クライアント例外/タイムアウト・空整形・commit 例外）は予算を解放せず UNKNOWN_PENDING とし、自動再送・再課金はしない。commit の確定的 `false`（ロールバック確定）は表示・保存・回数なし、予算は実績が検証できる場合のみ確定する。送信後・commit 決定前に clear/revoke/reload/切断が入った場合は回答を破棄する（履歴・表示・回数なし。課金実績は確定/保持で会計する）。
- 世代・資格: login 世代は join ごとに採番し quit で忘却、config 世代は reload/stop で単調増加（再利用なし）、history 世代は受理時に durable 値を再読込して固定する。表示ゲート（`canDisplay` と通知用内部ゲート）は送信直前・表示直前に本人同一性・オンライン・login/history/config 世代・現行権限・cache 同意・期限（終端通知のみ期限超過を許す）・停止状態を再照合し、分割送信中も各チャンクで再確認する。`/ai clear` との競合は受付時点で in-flight を取消に閉じ、TX 確定後の遅延表示中の失効もゲートで抑止する（履歴には残り、再ログインへの自動転送はしない）。
- `/ai status` 用の読取は状態を変更しない（`inFlightCount`・生成・知識件数等の getter のみ。ProgressNotifier の `isTracking` も純粋な contains 確認）。
- `/ai reload`（`reload(newConfig)`）は config 世代を更新し全 in-flight を取消、同意チャレンジを失効し、同意サービスへ新設定を再配線、知識を再読込する。レート制限は入力（limits/max-concurrent）が変わらない限り既存インスタンスを維持して CD/日次/settlement を壊さず、変わる場合だけ差し替える。クライアント/プロンプト/整形/履歴ストア/知識ベースは新設定用に差し替える。
- `enabled:false` でも質問は DISABLED として扱う（データ取得・送信なし）。docs/persona/clear/consent/history/help はコマンド側がサービス稼働に依存せず動作させる（1.4）。
- 段階表示は ProgressNotifier へ委譲する（チャット常時。THINKING は受付から300ms、INVESTIGATING は前回表示から500msを満たさない場合は省略し、処理は遅らせない）。
- 主題→必要カテゴリはキーワード写像で最小化する（クエスト/依頼→LIFE_QUESTS、ハンター→COMBAT+JOBS、お金→BALANCE、レベル→LIFE_JOBS+JOBS、釣り/料理/レイド/ハント/RPG/進捗/装備 等）。外部ではこれを承認カテゴリと交叉させる。
- 履歴保存は設定に保存ON/OFFキーが無いため常に保存ONとして commit する（L2連携事項2への回答。オフが必要なら設定追加が別途必要）。
- Core API 型は直接参照しない。アクションバーは ProgressNotifier（`ActionBarLease` ゲートウェイ）経由のみで、既定無効（1.5）。

### 1.4 ChatAiCommand / FuguChatAiPlugin
- `/ai`（alias `a` は plugin.yml）を受付ける。意図判定は `ChatAiCommandParser`、ペイロード（質問文・人格・docs引数・nonce・件数）は生 args から読む（パーサの text/argument 規約に依存しない）。同意カテゴリ選択 `/ai consent categories [カテゴリ] ` はパーサに種別が無いため生 args で先行処理し、最終確認（同意ボタン付き案内）を別途提示する。
- 権限: help/docs/persona/clear/consent表示・grant・deny/history と質問は `fugu.chatai.use`、status/reload は `fugu.chatai.admin`（コンソールは status/reload のみ可、それ以外は「プレイヤーのみ」）。**`consent revoke` だけは raw args を先に判定し、利用権限・機能ONに依存せず本人同一性のみで受理する**（メインスレッドで即時 in-flight を閉じ、耐久撤回は非同期実行し、成功通知は耐久確定後のみ）。
- 機能OFFでも docs（番号表示・検索・本文分割送信）・persona 表示/設定/リセット（上限は設定値で判定、保存/読込は非同期）・clear（受付即閉鎖、成功通知は耐久確定後のみ）・consent 表示/grant/deny/revoke・history（完全ペア表示、モデル送信なし・回数非消費）・help は動作する。
- status は読取専用で、知識件数/版・送信先・モデル・処理中件数・構成世代を表示する（鍵値は出さない）。reload はプラグイン配線時だけ `reloadAction`（`reloadConfig()`→`ChatAiConfig.from`→`service.reload`）を実行し、失敗時は成功と主張しない。
- タブ補完はパーサへ委譲する（docs 件数は知識 seam から取得し、例外時は空リスト）。
- Plugin: `saveDefaultConfig`→設定読込（失敗時は無効化コピーで fail-closed 起動）→DB初期化（失敗時もサービス生成を継続し、質問は耐久予約失敗で閉じる）→知識読込（同梱 opener）→同意/クライアント（生成失敗時は null で閉鎖）/レート/収集器（生成時の LinkageError を捕捉し null=収集不可へ劣化）/プロンプト/整形/通知の配線→サービスへ Bukkit スケジューラの main dispatcher と有界ワーカーを渡す→コマンド登録・join/quit リスナー・オンライン中プレイヤーの login 世代登録・`service.start()`。初期化の致命的失敗時は null サービスの graceful コマンドを登録して起動自体は落とさない。onDisable はサービス停止→DB終了→ワーカー終了の順。秘密・質問・回答・nonce はログに出さない。

### 1.5 ProgressNotifier / アクションバー境界（Dot P1）
- チャット進行（受付・思考中・調査中・回答作成中・回答・失敗・結果確認中）は常時実施する。段階の最小間隔（THINKING 300ms / INVESTIGATING 500ms、前回表示基準）と順序単調性を守り、速い回答では未表示段階を省略する。回答は500字チャンクに分割し（人格ヘッダ `[フグAI]`／カスタム人格時 `[AI]`、非ネオン色 GRAY/GOLD/WHITE/RED）、各チャンク送信前にゲートを再確認する。
- アクションバーは**既定無効**（チャットのみ）。既存コンストラクタは無効ゲートウェイを使い、明示有効化コンストラクタ（package-private 追加）でのみ `ActionBarLease.tryStart` を要求ごとに最大1回試行する。renew は前回送信から4 tick以上・開始から単調時計30秒未満のときだけ試行し、false/例外/30秒到達で自リースを恒久停止して自トークンだけ release する。終端 renew は同一条件を満たすときだけ1回試みてから release する。空送信・直接送信・生パケットは一切ない。`/ai status` 経路はリースを一切変更しない。

## 2. 公開シグネチャ変更（理由）

L0 の公開シグネチャは維持した。追加は以下の最小限のみ（すべてレポート対象）。

| 追加 | 場所 | 理由 |
|---|---|---|
| `ConsentPolicy.CONSENT_TEXT_VERSION`、`Scope.fromConfigValue` | ConsentPolicy | 文面版を hash に入れるための定数。DB行からの scope 復元用 |
| `public ConsentService.ConsentStore`、`ConsentService(config, factory, store)`、`grantIssued`、`hasValidConsentFor`、`refreshAsync`、`reconfigure`、`invalidateAllChallenges`、`policyFactory()`、`joinCategories` の公開化 | ConsentService | DB 非同期APIへの委譲 seam と、commands/service が必要とする「キャッシュ＋最新ポリシー再照合」「非同期再読込」「reload 再配線」。grant/deny/revoke の L0 シグネチャは不変 |
| `ProgressNotifier(gateway, enabled, nanoTicker, tickSupplier)`（package-private）、`complete(..., customPersona)`、`failUnknown`、`isActionBarEnabled`（package-private） | ProgressNotifier | 既定無効のまま将来承認時に有効化できる境界、設計の人格ヘッダ規則、課金不明の専用終端文言のため。L0 の `begin/stage/complete/fail/cancel/isTracking` は不変。既定コンストラクタは従来どおり無効ゲートウェイを返すが、LinkageError 時は null へ倒す（起動保護） |
| package-private `Hooks` と11引数コンストラクタ、seam interface 群（MainDispatcher/CompletionClient/RequestStoreLike/BudgetStoreLike/HistoryProvider/KnowledgeProvider/DataProvider/PromptProvider/PersonaStore） | ChatAiService | L0 10引数コンストラクタでは executor/scheduler/台帳インスタンスを注入できず、Bukkit 外での単体テストとプラグイン配線（メインスレッド通知）が不可能なため。既定動作は L0 store/client への委譲 |
| `onPlayerJoin/onPlayerQuit/loginGenerationOf/isRunning/isStartupReady/inFlightCount`、`prepareConsentChallenge`、`grantConsentByNonce/denyConsentByNonce/revokeConsent`、`consentStatusFor`、`currentHistoryGeneration/reloadHistoryGeneration/historyForDisplay`（世代指定版は package-private）、`clearHistory`、`personaOf/savePersona/resetPersona`、`currentInstant/currentScope`（package-private）、`runAsync/dispatchMain`（package-private）、知識アクセサ5点 | ChatAiService | コマンド/プラグインが L0 getter だけでは果たせない配線（login世代供給・非ブロッキングな同意/履歴/人格操作・メインスレッド返信）のため。L0 の `submitQuestion/cancelRequest/invalidatePlayer/canDisplay/start/stop/reload` と getter 群は不変 |
| `setReloadAction`（package-private） | ChatAiCommand | 設定ファイル再読込はプラグインだけが持つため（テスト時は未配線でも世代更新＋知識再読込として動作） |
| `service()/database()/loadedConfig()`（package-private）、LoginListener、workerExecutor フィールド | FuguChatAiPlugin | 配線診断と join/quit 通知のため。L0 の `onEnable/onDisable/onCommand` は保持し onCommand は登録済み executor へ委譲する |

変更していないもの: 既存の公開メソッド/レコード/enum のシグネチャ、コンストラクタ引数の並び。`ChatAiConfig`/`ChatAiClient`/`ChatRateLimiter`/`AnswerFormatter`/`ChatJson`/`ActionBarLease`（L1a）、`store/*`（L2）、`data/*`（L3）、`prompt/*`・`knowledge/*`（L2 本体）には手を入れていない（4引数プロンプトと BudgetLedger 設定バインドは下記参照）。

## 3. テスト一覧とカバレッジ

JUnit5・Mockitoなし・動的プロキシの FakePlayer/コンソール・手動フェイク（DB/台帳/予算/履歴/知識/収集/プロンプト/人格/クライアント/ゲートウェイ）・フェイク単調時計/壁時計/tick。実ネットワーク・実API・実データ・秘密は使用していない。L0/JUnit の実行は指揮官側（Gradle未実行のため、以下は静的作成時点の件数）。

| ファイル | 件数 | 主な検証観点 |
|---|---|---|
| `consent/ConsentPolicyTest` | 9 | hash の決定的一致（順序/末尾スラッシュ/大文字小文字の無影響）と全フィールド変更での変化、ローカル固定送信項目、外部質問のみ強制OFF、外部個人の選択カテゴリのみ、文面（送信先/model/保持日数/撤回/外部警告）、保持日数・ポリシー版変更での hash 変化 |
| `consent/ConsentServiceTest` | 16 | grant 成功と90日期限、nonce 単回使用、他人 nonce 拒否かつ未消費、期限切れ300秒境界、ログイン世代不一致、発行後ポリシー変更、カテゴリ不一致（外部個人）、deny の無効化、再発行での旧nonce失効、invalidate、耐久撤回と再起動後も閉鎖、撤回失敗時の fail-closed（成功通知なし・再読込でも復活なし・再試行成功）、既存同意なし撤回、保存失敗 fail-closed、空白/未知 nonce 拒否 |
| `ProgressNotifierTest` | 15 | 受付表示のゲート、THINKING 300ms/INVESTIGATING 500ms の省略と表示、段階順序・逆行抑制、速い応答での省略、カスタム人格ヘッダ、complete の exactly-once、チャンク間ゲート閉鎖での残り抑制、fail/unknown 文言と tracking 消去、cancel/cancelPlayer の範囲、既定ではゲートウェイ無接触（直接送信0）、有効化しても相手ownerありでチャットのみ、isTracking 読取専用、未知要求の無視 |
| `ChatAiServiceTest` | 26 | 未起動/設定OFF/経路未準備の DISABLED、文字数超過、未同意案内（収集・送信なし）→grant→再送なし確認、成功時の単一commit・履歴保存フラグ・受理固定値（世代/日キー/provider）・予算確定・日次確定・本人だけ表示、CD拒否、日次上限（上限1+CD経過後）、個人in-flight拒否、全体同時2の3人目拒否、`FAILURE_NOT_BILLED` の戻しと非保存、課金不明/タイムアウト例外/空整形の UNKNOWN_PENDING 非解放、予算予約空での送信前失敗、commit確定的false（非表示・非計数）、commit例外（再送なし・UNKNOWN）、pending中の clear/撤回/reload での破棄と次質問の正常化、commit後・表示前の失効（commit保持・表示抑制・回数確定）、外部質問のみ（収集0・履歴/人格空）、外部個人（承認∩必要のみ収集・プロンプトへ承認/必要を伝達・未承認カテゴリは収集なし）、遅い回答の段階順、canDisplay のライフサイクル、主題→カテゴリ写像、権限なし拒否 |
| `ChatAiCommandTest` | 20 | help/引数なし（OFF時も）、docs 一覧/番号/欠番、persona 表示/設定/リセット/長さ拒否、clear 成功通知（耐久後のみ）と失敗非通知、history 空/ペア表示、consent 表示（未同意→同意済み）、権限なし・OFF時でも revoke 可能、grant/deny の不正nonce、質問の委譲、status の管理者必須と in-flight/リース不変、status/reload のコンソール可否、reload の管理者必須、タブ補完の委譲、categories の無効時拒否と外部個人時の最終確認表示 |

カバレッジの範囲: 同意・台帳連携・予算連携・履歴世代競合・段階表示・権限分離・OFF時動作・status 読取専用は上記の単体フェイクで網羅した。実DB（SQLite）での同意/topic は ConsentService のフェイク store 経由であり、L2 実DBとの往復は L2 側テスト（ChatAiDatabaseTest 等）が担う。実クライアントでのチャット/アクションバー描画、実API、予約枠検証は未実施（別承認・L5の領分）。

## 4. L1a/L2/L3 への依存・想定差異

統合ツリー上で他レーンの実装（進行中の版）を読み取り、以下を確認・吸収した。

- **L1a `ChatRateLimiter`**: 拒否優先順位は実行中＞CD＞日次＞全体。受理時に日次予約を加算し `complete(false)` で戻す契約のため、サービスは受理済み要求を settle 時に exactly-once で完了させる。全体同時数は `request.maxConcurrent` 由来（既定2）。
- **L1a `ChatAiConfig.from`**: 不正値は例外ではなく `enabled=false` へ倒す。プラグインは防御的に try/catch も維持する。`ChatAiClient` は `enabled=false` でも送る設計のため、経路ゲートはサービス側で担保する（実施済み）。usage 欠落の成功は予算側で UNKNOWN_PENDING とする申し送りも実施済み。
- **L1a `ActionBarLease`**: 既定 `outboxGateway()` は無効、`outboxGateway(true)` は明示承認境界。通知側は既定無効のまま `tryStart` を最大1回・4tick/30秒規則で使う。L1a の renew は「4tick未満は停止せず false」を返すため、通知側でも間隔未満は renew 自体を呼ばない二重防御にした。
- **L2 `BudgetLedger`（必須連携・吸収済み）**: L2 は (database, config) コンストラクタと `updateConfig` を追加し、単引数版は既定config（予算OFF）結縛で予約が恒常 empty になる。L2報告の連携事項1どおり、サービスのアダプタは2引数で生成し reserve ごとに `updateConfig(現行config)` してから予約する。commit 後の `confirmAsync` は現行設定の単価で費用を計算するが、L2 は予約行の保存単価で再計算するため、reserve後に reload で単価が変わった場合は不一致→UNKNOWN_PENDING（安全側）になる。
- **L2 `RequestLedger`**: commit は DB 内の履歴世代と同意行（consentId/hash/期限/未撤回）を再照合する。このため受理前に履歴世代を durable 再読込する処理を追加した（再起動直後のメモリ世代0のままでは commit が恒常 false になる問題への対策）。fail/cancelNotSent が予算遷移も同一TXで行うため、サービス側の予算 release/markUnknown は冪等な二重防御として残る。
- **L2 `HistoryStore/ChatAiDatabase`**: 世代は直列タスク内で DB 行から再読される。同意検索は期限内・未撤回のみを返す。撤回・clear の世代は兄弟アンカー（`chat-ai.db.generations`）へも耐久固定されるため、L1b 側の tombstone と二重で再出現を防ぐ（アンカー運用条件は L2 報告参照）。
- **L2 `ChatPromptBuilder`（吸収済み）**: 外部個人データは4引数 `build(input, scope, approved, needed)` でのみ描画される（2引数版は常に非送信）。サービスは4引数 seam 経由で承認∩必要を渡すようにした。ローカルでは builder が全カテゴリで描画するが、収集自体を必要カテゴリに絞っているため送信項目は最小化される。
- **L2 `KnowledgeBase`**: 同梱は `knowledge/index.txt` 優先・無ければ正規18名。番号は採用順（ファイル名順）で振られる。`/ai docs` の一覧・番号は採用スナップショット基準であり、index を同梱するかは L5/指揮官判断（L2報告連携事項3）。
- **L3 `PlayerDataCollector/LivePlayerData`**: 収集は必要カテゴリのセクションだけを読む。Live キャプチャはメインスレッド専用としてサービスが main dispatcher 経由で呼ぶ。所持金は L3 の Core アダプタ（遅延解決・fail-closed）越しであり、Core 不在時は unavailable として扱われる。プラグインは収集器の生成失敗（LinkageError含む）を捕捉して null（収集不可）へ劣化させ、起動・チャット・docs を止めない。

## 5. 残課題

1. **plugin.yml のコマンド権限（解消済み）**: 当初は `commands.ai.permission: fugu.chatai.use` があるため利用権限を明示拒否されたプレイヤーの `consent revoke` が Bukkit 層で遮断される懸念があったが、統合コンパイル対応として当該行を削除し、権限判定を executor（本実装）へ委ねた（§7参照）。
2. **外部個人同意の再起動後復元**: L0 の DB API には「最新の同意行」取得が無いため、カテゴリ付き外部個人同意は同一実行内のキャッシュでは判定できるが、再起動後は質問のみポリシーから再案内され、再同意が必要になる（fail-closed で安全側）。解消するには L2 へ `findLatestConsentAsync` 相当の追加が要る。
3. **撤回失敗の完全な耐久化**: 撤回 DB 失敗時、同一実行内は tombstone で閉鎖するが、プロセス再起動後に DB が復旧していると旧同意行が有効なまま残る場合は復活しうる（DB への tombstone 書込手段が L0 API に無いため）。L2 の世代アンカー（撤回 consent_id を兄弟ファイルへ固定し起動時に再適用）で実害は抑えられるが、直列キューが落ちている間に対象 consent_id を特定できないケースの解消には L2 側の追加確認が望ましい。
4. **reload 時のレート制限**: limits/maxConcurrent が変わる reload では新リミッタへ差し替えるため、メモリ上の CD/日次/処理中がリセットされる（durable な日次上限は台帳側に無いため、再起動・reload 直後は高速ゲートのみに依存する）。入力が変わらない reload では同一インスタンスを維持して影響を最小化した。恒常対策は L2 側で durable 日次を権威化すること。
5. **知識 index の同梱**: `knowledge/index.txt` を jar に含めるかどうかは未決定（無ければ正規18名のみ採用、README は不採用）。L5 の配備手順で決めること。
6. **カテゴリ選択UI**: `/ai consent categories BALANCE,RPG` というテキスト入力で選択し、最終確認ボタンで同意する方式にした（チャット内ボタンだけでのトグル選択は L0 パーサに種別が無いため未実装）。クリック式トグルが必要ならパーサ拡張（L1a）と合わせて再設計が要る。
7. **未確認事項**: 統合コンパイル・単体テスト実走（Gradle未実行。ただし統合コンパイルで検出された下記2件のエラーは修正済み・指揮官の再コンパイル待ち）、実DB往復での本サービスの挙動、実クライアントでの段階表示・同意ボタン操作、アクションバーの実相当証跡と owner 使用承認（未取得のためチャットのみ）、実API接続はすべて未実施・未確認。

## 6. 統合コンパイル修正

指揮官の統合コンパイルで L1b 所有ファイルに2件のコンパイルエラーが検出され、修正した（Gradleは未実行。再コンパイルは指揮官担当）。

1. **`ChatAiCommand.java` の型違い（修正）**: `displayConsentStatus` 内で `ConsentPolicy.Policy#policyFor(...)` の戻り値を `ConsentPolicy` 型の変数に代入していたため、`ConsentPolicy.Policy fresh = new ConsentPolicy(service.config()).policyFor(...)` へ修正した。`ConsentPolicy.Policy` は record で、コンポーネント `policyHash` のアクセサ `policyHash()` を持つことを確認した。周辺では `ConsentPolicy` 型の変数への `policyFor`/`currentPolicy` 戻り値の代入が他に無いことを `policyFor(...)` の全使用箇所（ChatAiService/ChatAiCommand/ConsentService/ConsentPolicy）で精読確認した（ファクトリ変数自体は `new ConsentPolicy(...)` を受ける `ConsentPolicy` 型が正しく、問題なし）。
2. **`plugin.yml` のコマンド権限行（修正）**: §7のとおり `commands.ai` から `permission: fugu.chatai.use` 行を削除した（`usage`・`aliases` は維持）。本修正に限り plugin.yml の所有を拡張するものとして実施した。

## 7. plugin.yml 権限行削除の理由と確認結果

- **理由**: `commands.ai.permission: fugu.chatai.use` があると、Bukkit は executor 到達前に権限を判定するため、利用権限を持たない（明示拒否された）プレイヤーの `/ai consent revoke` が遮断され、Dot P1 の「本人撤回は利用権限・機能ONに依存させない」を満たせなかった。権限判定を `ChatAiCommand` executor 側へ一元化するため、plugin.yml 側のコマンド権限行を削除した。`permissions` 節の `fugu.chatai.use`（既定true）・`fugu.chatai.admin`（既定op）の定義自体は維持する。
- **確認結果（ChatAiCommand コード精読）**:
  - プレイヤーの通常サブコマンド・質問（help/docs/persona/clear/consent表示・grant・deny/history・カテゴリ選択・質問・未知→help）はすべて `PERM_USE` チェック後の `handlePlayerCommand` / `handleConsentCategories` を通り、権限なしでは「このコマンドを使用する権限がありません。」を返して実行しない。サービス層でも質問は利用権限なしを REJECTED とする。
  - `consent revoke` は raw args 判定で最優先に処理され、パーサ種別 `CONSENT_REVOKE` も同一ハンドラへ入る。ハンドラは `Player` 本人であることのみを条件とし、`fugu.chatai.use`・`enabled`/経路ON・サービス停止状態のいずれも見ない（既存テスト `consentRevokeWorksWithoutUsePermissionWhileDisabled` で権限なし・機能OFFでも撤回できることを検証済み）。
  - `status`/`reload` は `hasAdminPermission`（コンソールは可、プレイヤーは `fugu.chatai.admin` 必須）でガードし、権限なしでは権限メッセージのみで状態を変更しない（status は読取専用処理のまま）。
  - コンソールは status/reload のみ可とし、それ以外（質問・revoke・categories・通常サブコマンド）は「プレイヤーのみ」を返す。
  - 以上のため plugin.yml 側の権限行削除後も、権限なしプレイヤーが executor 経由で通常機能に到達する経路は無い。不足は無く、ChatAiCommand 側の追加修正は不要だった。
- 残る注意点: タブ補完は権限なしプレイヤーにも予約語候補を返す場合がある（機微情報は含まない）。正本に補完の権限ゲート要求は無いため現状維持する。

## 8. ラムダ捕捉エラー修正（再コンパイル対応）

指揮官の再コンパイルで検出された `ChatAiService.java` のラムダ捕捉エラー3件を修正した（Gradle未実行）。

- 該当1（受付チャット開始のラムダ）: `runFlow` 内の `flight` は `null` 初期化後に再代入されるため事実上 final でない。ラムダ用に `final Player beginPlayer` / `final InFlight beginFlight` / `final UUID beginRequestId` へコピーし、`progressNotifier.begin(beginPlayer, beginRequestId, gateFor(beginFlight, false))` とした。ゲートは同一の InFlight オブジェクトを参照するため、同一要求・同一世代条件での表示判定は変わらない。
- 該当2（成功回答表示のラムダ）: `formatted` は try/catch の両方で代入されるため事実上 final でない。表示直前に `final Player displayPlayer` / `final InFlight displayFlight` / `final UUID displayRequestId` / `final String displayAnswer` / `final boolean displayCustomPersona` へコピーしてからラムダへ渡した。いずれも同一の値・同一オブジェクトへの参照であり、表示条件・送信内容は変わらない。
- 他ラムダの確認: `ChatAiService.java` 内の全ラムダ（開始時照合・キャプチャ・同意案内・abort/失敗/不明表示・段階表示・`runAsync`・メインスレッド通知・各種 seam アダプタ）について、捕捉するローカル変数が再代入されていないこと（パラメータまたは単一代入のローカル）を精読で確認した。同種のエラーは他に無い。他ファイルは変更していない。

## 9. テストコンパイル時の import 漏れ修正

指揮官のテストコンパイルで検出された import 漏れを修正した（Gradle未実行）。

- `ChatAiTestFakes.java`: `java.util.concurrent.ExecutorService` と `dev.fugu.chatai.data.PlayerDataCollector` の import を追加（`Harness.executorService` フィールド/代入と `new PlayerDataCollector(...)` で使用）。
- 連鎖確認で発見した追加の実エラー1件も修正: `ChatAiCommandTest.java` が `java.util.UUID` を import せずに `UUID.fromString(...)` を使用していたため、`import java.util.UUID;` を追加した。
- その他の確認: `ChatAiServiceTest` / `ChatAiCommandTest` / `ProgressNotifierTest` / `consent/*Test` の import と使用型（同一パッケージ型・完全修飾名・JUnit/`java.util` 系）を静的に再確認し、上記以外の実エラーは見つからなかった。`create()` 等の「見つからない」系エラーは ChatAiTestFakes 自体の失敗による連鎖として解消する想定。

## 10. `ChatAiTestFakes.create()` 解決エラー修正

再コンパイルで `ChatAiTestFakes.create()` 解決エラー27件（Service/Commandテストからの呼出）が検出されたため修正した（Gradle未実行）。

- 原因は `create()` / `create(ChatAiConfig)` が内側の `Harness` クラス内にだけ定義されており、外側の `ChatAiTestFakes.create()` 呼出を解決できなかったこと。
- 修正として、`Harness` クラス終了直後（「Small shared helpers」の前）に外側クラスへの static 委譲ファクトリ `ChatAiTestFakes.create()` / `create(ChatAiConfig)` を追加した。`Harness.create(...)` はそのまま残し、両方の呼出形式が解決する。`enabledLocalConfig` 等の既存 public static ファクトリの可視性・型は変更なし。他ファイルは変更していない。

## 11. Adventure 5.2.0 ClickEvent API 修正

再コンパイルで残った1件（テスト側の `ClickEvent.RunCommand` 不在）を修正した（Gradle未実行）。

- 原因は Adventure 5.2.0 で `ClickEvent` が再設計され、旧 `ClickEvent.RunCommand` レコードが存在しないこと。`ClickEvent.runCommand(String)` の戻り値は `ClickEvent<ClickEvent.Payload.Text>` で、action は `ClickEvent.Action.RUN_COMMAND`、文字列ペイロードは `ClickEvent.Payload.Text#value()` から取得する。
- 修正として `ChatAiServiceTest#runCommandOf` を新 API（`event.action()` の `RUN_COMMAND` 照合＋`event.payload()` の `Payload.Text` パターンマッチで `text.value()` を返す）へ書き換えた。同意案内ボタンから `/ai consent grant <nonce>` を抽出するというテストの意図は維持する。メイン側の `ClickEvent.runCommand(...)` 生成箇所は5.2.0でも有効なため変更なし。
- ファイル内に旧 ClickEvent API（`Action` の enum 扱い・`clickEvent().value()` 等）の残存が無いことを確認した。他ファイルは変更していない。

## 14. 再パトロール A 残存 P1 [A-r1] 修正

再パトロールAの残存P1 [A-r1]（tombstone書込失敗分岐＋読込時不正行の fail-open）を修正した（Gradle未実行・テスト再実行は指揮官担当）。

- **書込失敗時のDBフォールバック（`ConsentService.revokeAll`）**: 従来は `persistTombstone` 失敗時に即 `false` でDB撤回を一切試みず、耐久記録がどこにも残らない経路があった。新しい分岐では、メモリ上の tombstone 登録（`persistTombstone` 内で書込み前にマージ済み）による同一ランタイム閉鎖を維持したまま、`store` が非nullなら必ず `store.revokeAsync` を試行する。DB成功時は DB行＋世代アンカーで耐久化されるため `true`（成功通知は耐久化成功時のみ）を返し、DBも失敗（例外/InterruptedException）または store==null の場合は従来どおり `false` とする。tombstone成功＋DB失敗時の既存挙動（`false`・閉鎖維持）は維持し、既存テストは壊れない。Javadocも新分岐に合わせて更新した。`ChatAiCommand.handleConsentRevoke` は `closeLocally` の戻り値に依存せず非同期 `revokeConsent`→`revokeAll` を呼ぶ既存構造のため変更不要であることを確認した。
- **読込時不正行の fail-closed（`loadTombstones`）**: 空行・`#` コメント以外で形式不正（分割数≠2、UUID/long不正）な行を従来は skip していたため部分破損時に fail-open だった。1行でも不正なら例外として既存catchへ倒し、`tombstoneRevokedAtMs.clear()`・`tombstoneUnavailable=true`・固定文警告ログの全体閉鎖とする（正常行が混在しても検証不能として閉鎖を優先する）。
- **回帰テスト（`ConsentServiceTest` に3件追加）**: (a) 書込不能パス（通常ファイル配下）で revoke→DBフォールバック成功で `true`・store撤回済み・同一ランタイム閉鎖、同一storeの新インスタンス（再起動相当）でも DB撤回行により閉鎖維持で旧同意が復活しないこと。(b) 書込不能＋`store.failRevoke=true` の両方失敗で `false`・同一ランタイム閉鎖維持・成功通知なしに相当する戻り値であること。(c) 他プレイヤーの正常行＋不正行を混在させた tombstone ファイルで新インスタンスを構築すると全体閉鎖（`hasValidConsent=false`・status撤回扱い）になること。

## 13. 独立パトロール P1 修正（A-1 / A-4 / B-2 / B-3・A-2 reload）

パトロールA [P1 A-1][P1 A-4][P2 A-5]、パトロールB [P1 B-2][P1 B-3] および A-2 の reload 部を修正した（Gradle未実行のためテスト再実行は指揮官担当。`ChatRateLimiter.reconfigure(ChatAiConfig)` と `RequestLedger.reserveAsync(AcceptedRequest, int)` / `RequestLedger.DailyLimitExceededException` は他レーン追加分を前提に呼び出す）。

- **[A-1] 同意撤回の write-ahead tombstone（`ConsentService`/`FuguChatAiPlugin`）**: DBキューに依存しない耐久 tombstone ファイル（プラグインデータフォルダの `consent-tombstones.dat`、形式は `<UUID> <撤回epoch ms>` 行）を新設した。書込みは一時ファイルへ `force(true)` → atomic move（不可時は通常move）→親ディレクトリsync（ベストエフォート）で行い、読込は起動時コンストラクタで行う。`revokeAll` はチャレンジ失効・キャッシュ除去の後、DB撤回より先に tombstone を耐久化してから DB を試みる（書込み失敗時は閉鎖維持のまま `false`、DB失敗時も tombstone を残す）。判定は「同意付与時刻 ≦ tombstone時刻なら無効」とし、新規 grant は DB保存成功後にのみ tombstone を解除する（書換え失敗時は時刻比較により新同意は有効なまま）。読込不能時は全同意を閉鎖する fail-closed とした。本番配線は新コンストラクタでファイルパスを渡し、既存コンストラクタ（インメモリ）は互換維持する。メインスレッド用の同期閉鎖 `closeLocally` を追加し、revokeコマンドは非同期耐久化の前にこれを呼ぶ。
- **[A-4] 受付前フローへの影響を閉じるプレイヤー単位エポック（`ChatAiService`/`ChatAiCommand`）**: プレイヤー単位の単調エポックを用意し、revoke/clear/quit/reload/stop（および再ログイン）で同期的に進める。`submitQuestion` の同期区間でエポックを捕捉し、同意確認後・台帳予約前・handoff・commit決定・表示ゲートの各所で現在エポックと照合する（flight未登録のキュー内フローにも効く）。clear完了後に履歴世代を再読込した旧フローもエポック不一致で遮断される。
- **[A-5] dayKey の受理時固定**: 受理壁時計と東京02:00日キーを `submitQuestion` の同期区間で捕捉し、ワーカー開始・02:00跨ぎ後も受理時点の日付でレート・台帳・Life根拠日を固定する。
- **[B-2] handoff の直列境界**: 最終再照合・残時間判定（`remainingMillis > 0` を送信開始前に判定）・非ブロッキング送信開始（`completeAsync` の呼び出しとfuture取得）までを同一 `handoffLock` 区間で行うようにした。同期例外時は送信有無不明として課金不明側へ倒す。HTTP結果待ちはロック外。
- **[B-3 / A-2] 個人日次上限の耐久確認と reload**: `RequestStoreLike.reserve(accepted, dailyLimit)` へ変更し、サービスは受理時に固定した設定値（`max(1, limits.dailyLimit())`）を渡す。`DailyLimitExceededException`（cause連鎖含む）は日次上限拒否として扱い、メモリ受理枠を戻し（CDは契約どおり残る）、送信・表示・履歴なしで REJECTED とする。reload ではリミッタを差し替えず既存インスタンスへ `reconfigure(newConfig)` を呼ぶため、CD・日次・処理中状態が保持される。
- **回帰テスト**: 同意の再起動相当（DB撤回失敗→同一tombstoneファイルで新インスタンスでも閉鎖→新規grantで解除→再起動相当で有効、tombstoneが旧grantより新しい場合の無効化、closeLocallyの即時閉鎖）、固定2スレッドexecutorでの「先行2件処理中＋キュー内質問＋revoke/clearで送信されない」、submit 01:59:59→ワーカー02:00:01で前日キー維持、handoff両順序（取消が先で送信0／引渡しが先で送信1・取消で破棄・表示なし）と期限切れ送信0、日次耐久（再起動相当で51件目相当が拒否されメモリ枠が戻ること）、reloadで同一リミッタと日次カウントが維持されることを追加した。既存テスト（登録済みフローの取消・表示・成功保存等）はエポック追加後も同一条件で成立する構造を維持した。
- **留意**: 本修正時点で他レーンの `reconfigure` / 2引数 `reserveAsync` は作業ツリー未反映のため、コンパイル・テストの最終確認は全レーン統合後の指揮官再実行に依存する。パトロールA-3（reload時の旧HttpClient close待機）は本ラウンドの対象外であり未修正。

## 12. 統合テスト失敗20件の修正（真因: テスト用設定の `enabled=false` 誤指定）

統合テスト309件中 L1b 所有テスト20件（ChatAiServiceTest 18件・ChatAiCommandTest 2件）が失敗した。真因は実装ではなくテストハーネスの設定誤りであり、1行を修正した（Gradle未実行・指揮官が再実行）。

- **真因**: `ChatAiTestFakes.enabledLocalConfig()` が `localConfig(false, true, ...)` と第1引数 `enabled=false` を渡していた。`ChatAiService.submitQuestion` は権限・文字数チェックの後に `!config.enabled()` で `DISABLED` を返すため、ローカル経路を使う全テストが `DISABLED` になり（直接実行系11件）、pending系7件＋コマンド2件はクライアントへ到達せずタイムアウトした。`enabledLocalConfig()` を `localConfig(true, true, ...)` へ修正した。
- **切り分けの根拠**: 同一ハーネスでも `enabledExternalConfig(...)`（正しく `enabled=true`）を使う外部テスト2件と、明示的に `localConfig(true, true, ...)` を渡す日次上限テストは通過しており、サービス本体の同意・台帳・予算・表示フローは動作していた。`ChatAiConfig` のフィールド順・予算条件（ローカルは `allowVerifiedLocal=true`＋ハーネスの予算seamでも ready=true）・レート制限にも問題は無く、正本契約は変更していない。
- **再確認**: 修正後、`localConfig` の全呼出箇所（無効化テストの意図的な `false` 指定を含む）が意図どおりであること、`disabledBeforeStart` テスト（未起動＋有効設定）が従来どおり DISABLED になること、通過済みテスト（ProgressNotifier/Consent系・外部系・日次系）の前提を壊さないことを確認した。

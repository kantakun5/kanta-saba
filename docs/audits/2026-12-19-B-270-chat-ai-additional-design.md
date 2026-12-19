# B-270 追加設計メモ: Dot 監査修正版の追加要件（同意・台帳・世代・所有権）

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 状態: **改訂 v3（B-272 仲裁基盤統合反映）／着工・実接続保留（Dot 再監査提出）**。実装・実接続・本番は未実施。
- 親: [B-270-CHAT-AI-ASSISTANT.md](../batches/B-270-CHAT-AI-ASSISTANT.md) / [設計メモ](2026-12-19-B-270-chat-ai-design.md)（Dot 修正版・独立再読済み・SHA 固定）
- 監査: 受付ID `f653253197b04feb54eccd311e0d51f857879f75dfab8b61168233e93538d9b8`・判定「文書修正・独立再読済み／着工・実接続保留」／記録 [判定票](2026-12-19-B-270-dot-audit.md)
- ユーザー確定（2026-12-19 追加確認）: 追加要件の設計を先に確認 → 同意 UI は**チャット内クリックボタン**。数値確定: 同意 **90 日**・nonce **300 秒**／履歴保持 **365 日**／ローカル全体上限 **500 回・入力 500 万・出力 50 万トークン/日**／外部（Sarashina）は**個人データも送る設計**（既定は送らない・別承認＋項目別同意）／アクションバーは**期限付き 30 秒・空で消さない**

この文書は初回修正版の安全要件を保持した追加の規範契約。3文書を同一版・SHAセットとして管理する。実装、隔離枠での合成検証、実接続・実データ利用、公開/統合は別承認。

### 改訂 v3 要約（B-272 統合反映・旧版 v2 からの変更）
- **B-272 アクションバー仲裁基盤は CLOSED PASS・main 統合済み**（merge `c5158397`、docs `4146c12e`、2026-12-19）。既存13モジュール＋追加 `fugu-crafting` の全送信を移行し、直接 `sendActionBar` は `PaperActionBarService`＋Compat 4 の計5箇所のみ。任意依存4モジュールを除く通常モジュールは `ActionBarOutbox`（`fugu-core-api` の `dev.fugu.api.actionbar`）で正規 FuguCore サービスへ委譲する。
- v2 の旧来前提（仲裁基盤が無いためチャットのみとする扱い）を撤回し、B-272 仲裁基盤を利用可とする具体契約（§0・§5・§8・§9・§10）へ置換した。チャット進行・完了表示は常に実施し、アクションバーは任意の追加表示とする。
- `fugu-chat-ai` は `ActionBarOutbox` のみを使用し（owner `FuguChatAi`）、直接送信・生パケット・リフレクション送信を持たない。サービス未確認時はチャットのみ（fail-closed）。検証は (a) サービス有効構成と (b) 未登録/利用不可/旧版相当構成を分けて確認する。
- B-272 の design §4.3 owner 一覧への `FuguChatAi` 追加（承認）は実装フェーズで必要であり、本改訂メモに明記する。B-272 の公開API・生成世代・状態・コマンド（`/fugu actionbar status`、権限 `fugu.actionbar.status` 既定 OP）は変更しない。
- 同意・予算・要求台帳・履歴世代・外部送信・秘密・保護の確定仕様は変更しない。

## 0. 優先契約と禁止事項

- **既定OFF**。本番と実送信が無許可という扱いは3文書共通。確認済みローカルと外部は別の明示設定・許可・同意。処理先、転送・保持、全費用の根拠が未確認なら経路OFF。予算・同意等の別ゲートを一つでも満たさなければ、保護データを読み出さず送らない。暗黙フォールバック/自動再送はない。
- **項目単位**: 公開情報のみを使う外部回答を選べる。外部個人データは、管理者の別承認と本人が選択したカテゴリがそろった場合、`許可カテゴリ ∩ 本人選択 ∩ 当該質問に必要` の最小限のみ。正確な座標・名称などの本人特定子・メタデータ自由文・履歴・人格は外部非送信のまま。
- **送信境界**: 同意・経路・設定・ログイン・履歴の現在世代を、データ取得前・送出の不可逆境界・回答確定/表示前それぞれで確認。撤回・clear・切断・無効化・reload・期限を送出受付と直列化し、先に確定した側を起点とする。既に渡したデータは取り消せず、その後応答の採用・表示をしない。課金は別に照合する。
- **表示**: チャット進行・完了表示は常に実施する。アクションバーは任意の追加表示であり、B-272 仲裁基盤の `ActionBarOutbox` でトークン保持できた場合のみ最大30秒・4 tick 間隔で更新する（30秒は B-270 側が単調時計で管理する絶対上限であり、占有の許可ではない）。直接送信・生パケット・リフレクション送信は持たず、正規サービス未確認時はチャットのみ（fail-closed）。空文字による消去禁止。合成モックの証拠を実接続や本番可否に使わない。

---

## 1. 同意フロー（チャット内クリックボタン）

### 1.1 同意の単位
- 同意は「**送信ポリシー**」単位。`policy_hash = SHA-256(正規化・構造化した provider, scope, destination, model, 承認済みカテゴリ集合, 送信項目セット, 保持条件, ポリシー版, 同意文面版)`。
- 次のいずれかが変わると `policy_hash` が変わり、旧同意は無効（**再同意必須**）。処理中要求も送信直前・表示直前の再照合で失効。
  - provider / scope（local_verified / external） / base-url（正規化） / model / 送信項目セット / 保持条件 / `consent.policy-version`
- 同意有効期限: 設定 `consent.validity-days`（**90 日**、1..365、既定 90）。期限切れは再同意。
- 同意は質問の送信・コマンド使用と別操作。**本人向けボタンが提示する一回限りの明示確認でのみ付与**（同じコマンドを手入力したかどうかはサーバーで区別しない）。同意後に質問を自動再送しない（「もう一度 `/ai <質問>` と入力してください」）。

### 1.2 チャット内ボタン（本人だけに表示）
`/ai <質問>`（同意なし）時の表示例:

```text
[AI] 質問を送信するには、AIへの送信内容への同意が必要です。
[AI] 送信先: <destination>（<scope の説明: 確認済みローカル / 外部>）
[AI] モデル: <model>
[AI] 送信する項目: <項目一覧>
[AI] 保持: サーバー内 DB に会話履歴最大100ターン・保持期間 N 日 / 送信先の保持: <プロバイダー方針（有効化前に別承認・告知済み。未確認の経路はOFF）>
[AI] 撤回: /ai consent revoke または [撤回] ボタン
[同意する]  [拒否]  [撤回]  [同意を確認]
```

- ボタンは `ClickEvent.Action.RUN_COMMAND` でプライベート実行コマンドへ:
  - `[同意する]` → `/ai consent grant <nonce>`（nonce はそのプレイヤー・ログイン世代・最新 policy_hash・提示版とカテゴリ選択に紐づく単回トークン・**有効期限 300 秒**）
  - `[拒否]` → `/ai consent deny <nonce>`（案内のみ。拒否を記録し、その案内を無効化）
  - `[撤回]` → `/ai consent revoke`（既存同意を全撤回）
  - `[同意を確認]` → `/ai consent`（現在の同意状態を表示）
- 回答にクリックイベント・ホバーイベント・自動リンクは付けない（同意案内のボタンのみ例外。ボタンは本人実行コマンドで秘密を含まない）。
- `/ai consent grant <nonce>` は本人・同一接続・未使用nonce・期限内・最新ポリシーとカテゴリ一致を確認。単回消費と同意永続化の両方が成功した後だけ同意成功を通知する。nonce は再案内・切断・reload・拒否・撤回で失効し、補完・ログ・公開チャットに出さない。不一致は「同意の有効期限が切れました。もう一度 `/ai <質問>` からやり直してください。」
- 外部拡張はカテゴリ別の選択（既定は全てOFF）に続き、送信先・選択一覧・保持・撤回を示す別の最終確認を設ける。質問のみは別ポリシー。UIトークンを再利用せず、保存するのは本人が承認したカテゴリ集合・版。

### 1.3 コマンド・設定の追加
- 追加予約語: `consent`、`history`。
  - `/ai consent`（状態表示: 有効同意の送信先・モデル・項目・付与日・期限・撤回方法）
  - `/ai consent grant <nonce>` / `/ai consent deny <nonce>` / `/ai consent revoke`
  - `/ai history [件数]`（確定済みローカル履歴の表示。1..20 既定 5。モデルに送らない・回数非消費・成功回数にも関係しない）
- 設定追加:
  - `consent.validity-days: 90`
  - `consent.nonce-ttl-seconds: 300`
  - `local.allow-verified-local: false`（既存）
  - `local.model` / `sarashina.external-enabled: false`（既存） / `sarashina.personal-data: false`（外部へ個人データを送る拡張の明示スイッチ・既定 false）
  - `budget.*`（§4）
- 同意撤回 `revoke` は本人の有効同意すべてに `revoked_at_ms` を設定。撤回受付で新規送信を即時に閉じ、永続化確認前は成功を通知しない。保存失敗・状態未読込も閉じたまま。送信済みのデータは回収できず応答は保存・表示しない（既に確定済みの過去履歴は clear と別）。

### 1.4 同意文面に表示する送信項目
- `local_verified`: プレイヤーデータ許可リスト（§2）、質問文、直近会話履歴（最大20行）＋関連過去発言（最大5）、人格設定。
- `external`（`personal-data: false`・既定）: **質問文＋公開知識DB（docs/player）の抜粋のみ**（§2.2）。プレイヤーデータ・履歴・人格は送らない。
- `external`（`personal-data: true`・別承認＋項目別同意）: 上記に加え、§2.1 の型付き許可リストのうち最小項目（所持金・生活職・依頼進捗・戦闘職/Jobs・図鑑/レイド集計・Material名＋数量集計）。履歴・人格・正確な座標/名前/UUID・自由文/NBT は送らない。
- 保持: サーバー内 `chat-ai.db` に会話履歴最大100ターン、保持期間 `history.retention-days`。バックアップ・WAL に残る場合がある旨を明記。送信先の確認済み方針を明記し、制御外の保持・消去は保証しない。保持方針が未確認なら経路OFF。

---

## 2. プレイヤーデータの型付き許可リスト（送信前にアプリで射影）

### 2.1 `local_verified` 経路で送信する許可項目（型付き）
| 項目 | 型・内容 | 送らないもの |
|---|---|---|
| 所持金 | 整数（コイン、scale 2） | 口座ID・UUID |
| 生活職 | 7 職のレベル・レベル内XP・次レベルまでの残り（整数、職名はカタログ名） | 内部ID |
| Life 依頼 | 受理時当日セットの正規3枠のみ（回答時に02:00を跨いだ場合は再取得または旧日付を示して当日案内保留。課金日は変えない）: 職名・ティア名・テンプレート日本語名（カタログ）・進捗/必要数・報酬・状態（ACTIVE/COMPLETED/CLAIMED 等）。過去履歴は別許可のローカル質問に必要な日付・職名・テンプレート名・状態だけ（直近7日） | 未確認値の断定、会話履歴を根拠にした補完 |
| 戦闘職 | 現在職名、ジョブ別 XP（整数）と算出 SP、解放スキル数（集計） | ロードアウト生ID・スキルUID |
| Combat ハンター | `job-xp.hunter` と算出 SP、時点表示（読取時点と確認可能な鮮度を注記。保存周期を最大遅延の保証としない） | 未導入時の推測 |
| Jobs ハンター／全ジョブ | Jobs 名の表示名、レベル、現在XP、最大XP、残りXP（未導入・欠損・最大時は「未確認」等） | Jobs 内部ID |
| RPG | 生涯 XP、スキルポイント、解放攻撃ノード数（整数） | 攻撃ツリー生ID |
| MC 進捗 | 達成数とタイトル表示名（カタログ）上位/抜粋 | 未達成・内部キー |
| 釣り | 図鑑 n/67、レア度別数（カタログ）、最大記録（数値）、大会入賞回数 | 内部UUID・生ID |
| 料理 | 図鑑 n/40、シェフランク・XP、3つ星回数、来客数 | 内部UUID |
| レイド | 出走/生還/死亡/ボス討伐数、総戦利品、最高戦利品、最速クリア（数値） | 内部ID |
| ハント | 残滓受取数など集計（取得可能な範囲） | 内部ID |
| 装備・所持品 | Material 名（カタログID）と数量の集計。エンチャントは「あり/なし」またはレベル概要のみ（数値） | カスタム表示名・Lore・本の内容・NBT・自由文・インベントリ生スロットの説明 |
| 死亡地点 | **送らない**（正確な座標・ワールドは送信対象外） | 座標全般 |
| プレイヤー名・UUID | **送らない**（回答では「あなた」と呼ぶ） | 名前・UUID |
| 現在地・座標 | **送らない** | 座標 |
| エンダーチェスト等 | Material 名と数量の集計のみ | カスタム名・NBT |

- 取得失敗は「（取得できませんでした）」と明示。未確認を 0 と書かない。
- 送信文字列は必ず「見出し＋型付き値」で生成（自由文の埋め込みなし）。上限 8,000 文字（優先度順に省略）。
- 外部で個人データ許可がない場合は、当該質問本文と公開知識抜粋だけ。外部の拡張は別途 §2.2 に限定。

### 2.2 外部（sarashina）経路の送信項目（初期状態は制限・個人データは別承認＋項目別同意）
- 既定 `sarashina.external-enabled: false` は一切送らない。明示許可と同意を得た `external-enabled: true` で `personal-data: false` またはカテゴリ未承認の場合、送信項目は「**質問文**＋**公開知識DB（docs/player）上位3件の抜粋**」のみ。会話履歴・人格設定・プレイヤーデータ・座標・名前・UUID は送らない。
- **個人データも送る設計（2026-12-19 ユーザー確定・別承認＋項目別同意が前提）**: 管理者が `sarashina.external-enabled: true` と予算・費用単価を版固定許可し、かつ `sarashina.personal-data: true` を明示設定し、本人が「外部への個人データ送信」を含む policy_hash に同意した場合のみ、§2.1 の型付き許可リストの最小項目（所持金・生活職レベル/依頼進捗・戦闘職XP/SP・Jobs・RPG集計・図鑑集計・レイド統計・アイテムのMaterial名＋数量集計）のうち本人が選び、当該質問に必要な項目に限定して送る。複数項目の一括強制はしない。
- 外部へは、いずれの場合も**会話履歴・人格設定・正確な座標/現在地/死亡地点・プレイヤー名・UUID・自由文（カスタム表示名/Lore/本/NBT）**を送らない。`personal-data` の有無で同意文面と policy_hash を分ける。
- 有効化条件: `sarashina.external-enabled: true`、接続先/モデル、認証（承認済み専用環境変数名）、予算（§4）、費用単価と上限を版固定で設定。1 つでも欠ける・保存不能なら外部経路 OFF（fail-closed）。実 API・実鍵での検証は別承認（本バッチは合成モックのみ）。

---

## 3. 要求台帳・履歴世代・原子確定

### 3.1 追加テーブル（`chat-ai.db`、WAL・synchronous=FULL・単一直列非同期）
```sql
CREATE TABLE IF NOT EXISTS chat_requests (
  request_id TEXT PRIMARY KEY,
  player_uuid TEXT NOT NULL,
  day_key TEXT NOT NULL,
  login_generation INTEGER NOT NULL,
  history_generation INTEGER NOT NULL,
  config_generation TEXT NOT NULL,
  provider TEXT NOT NULL,
  consent_id TEXT NOT NULL,
  policy_hash TEXT NOT NULL,
  status TEXT NOT NULL CHECK(status IN ('ACCEPTED','SENT','COMMITTED','FAILED','CANCELLED','UNKNOWN')),
  created_at_ms INTEGER NOT NULL,
  updated_at_ms INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS chat_requests_player ON chat_requests(player_uuid, created_at_ms);

CREATE TABLE IF NOT EXISTS chat_history_state (
  player_uuid TEXT PRIMARY KEY,
  generation INTEGER NOT NULL,
  updated_at_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS chat_consents (
  player_uuid TEXT NOT NULL,
  consent_id TEXT NOT NULL,
  policy_hash TEXT NOT NULL,
  provider TEXT NOT NULL,
  scope TEXT NOT NULL,
  approved_categories TEXT NOT NULL,
  destination TEXT NOT NULL,
  model TEXT NOT NULL,
  policy_version TEXT NOT NULL,
  consent_text TEXT NOT NULL,
  granted_at_ms INTEGER NOT NULL,
  expires_at_ms INTEGER NOT NULL,
  revoked_at_ms INTEGER,
  PRIMARY KEY(player_uuid, consent_id)
);
CREATE INDEX IF NOT EXISTS chat_consents_player ON chat_consents(player_uuid, granted_at_ms);
```
- `chat_messages` に `request_id TEXT NOT NULL` と `UNIQUE(player_uuid, request_id, role)` を追加（Dot 修正版 §4.4 のとおり）。
- 台帳に質問の本文・本文由来の識別値は置かない。要求IDだけで冪等化。履歴ペアは本人の保存設定が有効な場合だけ保持し、それ以外は確定情報と回数のみを保存。履歴OFF時の未着回答は後から読めない。履歴・人格・同意・要求/予算台帳は用途・アクセス・保持期限を別管理し、外部保留中の請求根拠は照合を終えるまで保持する。
- 履歴の 200 行/100 完全ターン剪定は、本人の完全なペアを確定時刻＋要求IDの決定順で並べ、100ターンを超過した古いペアだけを同一 TX 内で削除（`request_id` 単位で user+assistant をペア削除、途中で片方だけ残さない）。他人の行は変更しない。
- 保持期間 `history.retention-days`（**365 日**、1..3650、既定 365）。起動時と日次（または参照時）に期限超過行を削除/除外し、テストで「期間超過の履歴が文脈・関連検索・`/ai history` に出ない」ことを確認。

### 3.2 受理（メインスレッド、DB 待機なし）
- 固定値: `request_id`（UUID）、`day_key`（受理時 Asia/Tokyo 02:00 境界）、`login_generation`（PlayerJoin ごとに採番する単調増加 long。同一ログイン中のみ表示可）、`history_generation`（メモリ内現在値）、`config_generation`（単調な稼働世代ID。設定・知識・同意ポリシーの指紋は別に照合し、同内容へ戻しても旧世代を再使用しない）。
- メモリでのみ判定: 機能/経路許可/同意（最新 policy_hash と期限・撤回を DB 非同期結果のキャッシュで暫定確認。初期ロードや再同期中は閉じる）、in-flight（個人 1）・全体同時 2・CD 10 秒（単調時計）・日次上限 50（メモリ予約）・質問 200 文字。
- 拒否は DB を待たず即応答。可なら仮受付。DBでの永続的な個人枠・予算予約と最新同意を確認するまで保護情報を取得しない。準備完了後に同一接続を再照合し、メインスレッドでは許可済みの必要最小限の不変スナップショットだけを短く取得、I/Oは有界の非同期キューへ。

### 3.3 送信前の再照合と予約（非同期）
- 日次の本人成功数＋未解決の受理枠を durable な直列処理で確認する。受付IDで `ACCEPTED` と個人枠・全体/経路予算を同じ TX に予約し、実際の通信枠は終端まで確保。件数に不確定な状態があれば再照合まで受け付けない。
- 正規化した接続先、モデル、許可カテゴリ、同意ID・撤回/有効期限・ログイン/履歴/構成世代、現在要求・単調期限、予約を結び付ける。撤回等と同じゲートで、この一回の不可逆な送出の受付直前に照合し、 `ACCEPTED → SENT` の条件付き確定から送出。予約処理と送出の間に失効が先に入れば送信禁止。ネット待機中にメインスレッドを止めない。
- クラッシュで送出有無が不明な `SENT` は送らず再開。未送出を確実に証明できない限り `UNKNOWN_PENDING`。十分な整合証拠を永続化できない場合は経路OFF。自動再送なし。

### 3.4 成功の原子確定（単一直列 DB 処理の 1 TX）
同一 `request_id` について、以下を 1 TX で実行（既に `COMMITTED` なら読戻しのみ、通知・課金・挿入を再実行しない）:
1. `chat_requests.status='COMMITTED'` 条件付き更新（直列ゲートと同じ判定で、対象が未終端の SENT かつ同一request_id・本人・ログイン・履歴・構成・現在の同意、取消無し・期限内を条件に1行だけ遷移。不一致なら回答・履歴・成功回数を確定しない。予算処理は別に保全）。
2. 保存ONのときだけ `chat_messages` へ user+assistant の 2 行を同一 `request_id` で挿入（`UNIQUE(player_uuid, request_id, role)`）。
3. 100 ターン超出の古いペアを削除。
4. `chat_usage(player_uuid, day_key)` を +1（受理日 `day_key` を使用。日付を取り直さない）。
5. 検証可能な請求/使用量のみ §4 の条件で予算予約を `CONFIRMED`。不明時は予約を保持し、回答の成功と費用解放を連動させない。
- TX 成功後にのみ、メインスレッドへ戻り「同一ログイン世代・オンライン・同一要求がまだ有効」を確認して回答を表示。チャット回答表示は常に実施する。アクショバーの完了表示は、保持中の同一トークンで `ActionBarOutbox.renew(player, token, <完了Component>)` が true のときのみとし、false/上限超過では送らない。表示時に他機能のアクションバーを空で消さない（§5）。
- TX 失敗時: 回答は表示しない（エラー通知）。課金が発生している可能性があるため予算予約は `UNKNOWN_PENDING` として解放しない（状態を書けなければ停止して保全）。履歴・成功回数はなし。

### 3.5 失敗・取消・切断・再起動
- 課金がないと立証された失敗（未送出と確定、または承認済み請求証跡でゼロ。HTTPエラー・不正JSON・パース失敗だけでは立証できない）: `FAILED`、予算 `RELEASED`、履歴なし、成功回数なし、メモリ日次予約戻し。CD は残る。
- 課金不明（タイムアウト・送信後の中断・切断・応答途中）: `UNKNOWN`、予算 `UNKNOWN_PENDING`（解放しない・照合まで保持）、履歴なし、成功回数なし。**自動再送・再課金なし**。
- 切断以後は送出受付・成功確定・表示を拒否。既送信は可能なら停止し、通信終了と会計照合だけ継続。切断より先に確定した保存ONの回答は、再ログイン後に本人が `/ai history` を開いたときのみ表示（自動転送なし）。
- 起動時復旧: `chat_requests` の 確実に未送出の `ACCEPTED` は取消、`SENT` 等の不明状態は `UNKNOWN` に更新。永続台帳と日次/通信枠の整合が確認できるまで新規受付を閉じる。`chat_budget_reservations` の `RESERVED` は `UNKNOWN_PENDING` に更新。再送・再課金しない。
- `/ai clear` と競合: `/ai clear` は 1 TX で `chat_messages` 全削除＋`chat_history_state.generation+1` を行い、完了後に通知。旧世代の非同期保存は §3.4 の WHERE 条件で拒否、旧世代の表示は表示前確認で拒否、旧世代の関連検索は対象外。

---

## 4. 予算台帳（全体上限・費用上限）

### 4.1 テーブル
```sql
CREATE TABLE IF NOT EXISTS chat_budget_ledger (
  day_key TEXT NOT NULL,
  budget_scope TEXT NOT NULL, -- local_all / external_all / 承認済み外部経路
  request_count INTEGER NOT NULL,
  input_tokens INTEGER NOT NULL,
  output_tokens INTEGER NOT NULL,
  cost_micros INTEGER NOT NULL,
  PRIMARY KEY(day_key, budget_scope)
);
CREATE TABLE IF NOT EXISTS chat_budget_reservations (
  request_id TEXT PRIMARY KEY,
  day_key TEXT NOT NULL,
  provider TEXT NOT NULL,
  reserved_requests INTEGER NOT NULL,
  reserved_input_tokens INTEGER NOT NULL,
  reserved_output_tokens INTEGER NOT NULL,
  reserved_cost_micros INTEGER NOT NULL,
  actual_input_tokens INTEGER,
  actual_output_tokens INTEGER,
  actual_cost_micros INTEGER,
  status TEXT NOT NULL CHECK(status IN ('RESERVED','CONFIRMED','RELEASED','UNKNOWN_PENDING')),
  created_at_ms INTEGER NOT NULL,
  updated_at_ms INTEGER NOT NULL
);
```

### 4.2 上限設定（確定値・既定は有効化されない）
```yaml
budget:
  enabled: false                      # false の間は予算台帳経由の送信をしない（全経路 OFF 相当）
  max-requests-per-day: 500           # 確認済みローカル上限。外部は別途承認された設定が必須
  max-input-tokens-per-day: 5000000   # ローカル確定値
  max-output-tokens-per-day: 500000   # ローカル確定値
  max-cost-micros-per-day: 0          # 外部は 0 なら外部 OFF（費用上限未設定）。有効化時に管理者が設定
  input-cost-micros-per-mtok: 0       # プロバイダー単価（100万分の1通貨/100万トークン）。外部は要設定
  output-cost-micros-per-mtok: 0      # 同上
  # 応答上限は request.response-max-bytes を単一正本とする
```
- `local_verified` 経路: `allow-verified-local: true` かつ `budget.enabled: true` かつ上限が設定済みなら送信可（費用 0 として台帳管理。`max-cost` は無視）。
- `external` 経路: `sarashina.external-enabled: true` かつ `budget.enabled: true` かつ `max-cost-micros-per-day > 0` かつ入力/出力単価が > 0 なら送信可。1 つでも欠ける・台帳保存不能なら OFF。`sarashina.personal-data` は同意文面/送信項目の切替にのみ用いる。
- 上限はローカル全体（500回/500万入力/50万出力）と外部の承認済み経路・全体の上限を別々に適用。キーの切替で枠を再取得させない。全メッセージ、枠組み・モデル内部の課金対象、最大出力、単価・通貨・切り上げを含む上界を、経路とモデルごとに根拠ある算出で固定する。単純な文字数・バイト比は上界ではない。検証不能・整数上限超過・設定不一致の経路はOFF。
- 承認済み請求仕様で確認できた実値は一度だけ確定。usage 欠損、形式不良、予約超過、料金不明は予約を保持して UNKNOWN_PENDING。超過は経路停止し責任者が実証跡で照合する。額を予約に丸めて成功扱いしない。
- 応答読取: `stream:false`・`Accept-Encoding: identity`。非 identity、SSE・断片・不正JSONを拒否。展開せず受信中にバイト上限を適用し、全経路30秒で完了しなければ取消、実際のストリーム終端まで通信枠を保持。
- 台帳・予約が壊れて読めない/保存できない場合は fail-closed で送信しない。

---

## 5. アクションバー所有権（B-272 仲裁基盤・v3）

- B-272 は CLOSED PASS・main 統合済み（merge `c5158397`、2026-12-19）。`fugu-chat-ai` は `fugu-core-api` の `dev.fugu.api.actionbar.ActionBarOutbox` のみを使用し、**`Player#sendActionBar` 等の直接送信・生パケット・リフレクション送信を一切持たない**（`fugu-core-api` は `compileOnly(project(":fugu-core-api"))`、テスト用に `testImplementation(project(":fugu-core-api"))` も追加）。競合する機能や既存表示を変更しない。owner 識別子は **`FuguChatAi`**（B-272 の design §4.3 owner 一覧への追加は実装フェーズで別途行う。改訂メモ参照）。
- チャット進行・完了表示は**常に実施**する。アクションバーは追加の任意表示であり、チャットを置き換えない。文言は既存の非ネオン設計（`GRAY` 等）に従い、短文・非空のみ（スピナー段階表示・必要なら短い完了表示）とする。
- 受理・進行開始時（**メインスレッド専用**）に `ActionBarOutbox.acquire("FuguChatAi", player, <非空スピナーComponent>, ttlMs)` を試行する。`acquire` は初回非空送信が受理されたときのみ `Optional<LeaseToken>` を返す（空・空白のみは不可）。トークンが空（未登録・正規サービス未確認・未受理・空/空白）なら**アクションバーは使わずチャットのみ**とし、例外・未登録でも直接送信へ落ちない。正規 FuguCore（`FuguCore` プラグインの正規提供世代・`ActionBarSessionResolver` 検証）が確認できない場合（未登録・旧版・異常・停止）は何も送らず失敗する（直接送信フォールバックなし・fail-closed）。B-272 の TTL は既定2,000ms・clamp 100..15,000ms。
- トークンを保持できた場合のみ、**4 tick 間隔（最大4 tickに1回）・絶対上限30秒**（単調時計で B-270 側が別途管理する。B-272 の `renew` 更新で30秒を超えない）で `ActionBarOutbox.renew(player, token, <非空スピナーComponent>)` を呼ぶ。`renew` は接続・提供世代・トークン一致・期限内で非空送信が受理されたときのみ true を返し、成功時は記憶 TTL で期限を更新する（最大15,000ms）。
- `renew` が false（所有喪失・接続/提供世代不一致・期限・利用不可・トークン不一致）または非受理なら、**即座にアクションバー更新を停止し再取得・自動リトライしない**（チャットのみ継続）。トークンは破棄/`release` 試行する。30秒上限到達時はそれ以上 renew せず `ActionBarOutbox.release(player, token)` する（一致時のみ解除され、空文字は送らない＝自然フェード）。
- 完了表示（成功/失敗/タイムアウトの短い完了メッセージ）も**所有確認がある場合のみ**とする。同一トークンで `renew(player, token, <完了Component>)` が true のときのみ送られる扱いとし、false/上限超過なら送らない。完了表示は所有確認の例外にしない。
- 完了/失敗/取消/切断（PlayerQuit・表示時点でオンライン/世代不一致）/`/ai clear`・同意撤回・`/ai reload`・`/ai status` による停止・プラグイン disable では更新を止め、保持トークンがあれば `ActionBarOutbox.release(player, token)` を試みる（空送信なし・再取得なし）。他機能のアクションバーを空文字で消さない。所有が不確実ならチャットのみ。
- 検証は構成を分けて確認する（§8）: (a) 仲裁サービス有効構成で、進行中のみ4 tick更新・最大30秒・完了表示は所有時のみ・所有喪失/世代不一致/利用不可/期限/切断/clear/撤回/reload/停止で更新停止・`release`・空パケット0・`/fugu actionbar status`（権限 `fugu.actionbar.status` 既定 OP）の所有者 `FuguChatAi` と整合、(b) 仲裁サービス未登録/利用不可/旧版相当の構成でチャットのみ・直接送信0（fail-closed）。

---

## 6. 知識 DB 外部ディレクトリ
- 既定は jar 同梱 `knowledge/*.md`（`docs/player` の承認済み 18 本）。`knowledge.dir` は空。
- `knowledge.dir` 指定時のみ、明示許可と、その外部ディレクトリとは別に版固定して承認したマニフェストの指紋を確認。サイズ・リンク・パス・公開可否を含め、読み取った同じバイトを検証して不変のスナップショットで公開し、後からパスを読み直さない。外部ファイルとマニフェストの同時変更だけでは承認にならない。採用版が変わったら構成世代更新・必要な再同意を適用。次は同梱版へフォールバック（無ければ知識空）:
  - manifest 欠損・不正 JSON・版不一致・ファイル欠損・SHA 不一致・シンボリックリンク/親ディレクトリ逸脱・合計サイズ超過（1 MiB 上限・単一 256 KiB 上限）・.md 以外。
- 不正変更は起動時・`/ai reload` 時に検出。採用した版情報と件数だけを `/ai status` に表示（内容はログに出さない）。

---

## 7. 追加コマンド・権限・設定まとめ

| 入力 | 動作 | 権限 |
|---|---|---|
| `/ai consent` | 同意状態・送信先・項目・期限・撤回方法を表示 | `fugu.chatai.use` |
| `/ai consent grant <nonce>` | 同意付与（本人・nonce・期限・最新 policy 一致時のみ） | `fugu.chatai.use` |
| `/ai consent deny <nonce>` | 同意案内の拒否 | `fugu.chatai.use` |
| `/ai consent revoke` | 自分の有効同意を全撤回 | `fugu.chatai.use` |
| `/ai history [件数]` | 確定済みローカル履歴を表示（最大20完全ターン、既定5、結果を総表示量で制限。モデル送信なし・回数非消費） | `fugu.chatai.use` |

追加設定（既定値・clamp）:
- `consent.validity-days: 90`（1..365）
- `consent.nonce-ttl-seconds: 300`（10..600）
- `consent.policy-version: "v1"`
- `history.retention-days: 365`（1..3650）
- `knowledge.allow-external-dir: false`
- `budget.enabled: false` ほか §4.2
- `request.response-max-bytes: 65536`（4096..1048576）

タブ補完: `help/docs/persona/clear/consent/history/status/reload`、`consent` の第 2 引数 `grant/deny/revoke`、`docs` 番号、`history` 件数。

---

## 8. テスト追加（Dot 修正版 + 本設計）

- 同意: 未同意で取得・送信なし／grant で付与／deny／revoke／期限切れ／policy_hash 変更（provider・destination・model・項目・保持）で再同意／nonce 再利用・他人 nonce 拒否／送信直前再照合で撤回時取消。
- 要求台帳: `request_id` 冪等（再送・二重送信で課金しない）、受理日 `day_key` 固定（日跨ぎでも変わらない）、TX 失敗で履歴・回数なし、成功 TX で履歴ペア＋回数＋予算が同時確定、再起動後の ACCEPTED/SENT→UNKNOWN 復旧、予算 RESERVED→UNKNOWN_PENDING。
- 履歴: 200 行/100 完全ペア剪定、他人不干渉、`/ai clear` と競合する旧世代保存/検索/表示の拒否、clear 完了前は成功通知しない、保持期間超過履歴の除外、切断より前に確定した保存ONの回答の `/ai history` 取得（モデル非送信・回数非消費）。
- 予算: 上限内予約、上限超過拒否、費用単価未設定で外部 OFF、`local` で費用 0、実 usage での確定、タイムアウトで UNKNOWN_PENDING 非解放、応答サイズ上限・非 identity 拒否。
- 送信項目: 型付き許可リストの射影、アダプタ由来の自由文・NBT・Lore・本・名前・座標・UUID が送信文字列に混入しないこと、外部経路で履歴・人格は常に非送信、既定は個人データも非送信。別承認のカテゴリだけ必要項目を送信し、他カテゴリを混ぜない。自由記入の質問には入力者自身が個人情報を書けることを明示し、禁止パターンは送らず警告するが完全検出とは称さない。
- アクションバー（B-272 `ActionBarOutbox` 実API契約・owner `FuguChatAi`・直接送信0）: (a) サービス有効構成で `acquire` トークン保持時のみ進行更新（4 tick 間隔・最大30秒、単調時計で B-270 側管理）・完了表示は同一トークンの `renew` true のときのみ、所有喪失（`renew` false）/世代不一致・利用不可/期限到達/切断（PlayerQuit・表示時点のオンライン/世代不一致）/`clear`/同意撤回/`reload`/停止（`/ai status` による停止含む）/disable で更新停止・`release` 試行・再取得/リトライなし・空パケット0、上書きなし、`/fugu actionbar status` の所有者 `FuguChatAi` と整合。(b) サービス未登録/利用不可/旧版相当ではチャットのみ・直接送信0（fail-closed）。偽クライアントでも所有なし・喪失・他機能表示・期限・取消・完了を分けて確認する。
- 知識 DB: 外部 dir の manifest 照合・不正時フォールバック・サイズ/リンク拒否。
- 既存の設計メモ §5 のテスト群は維持。

---

## 9. 確定値（2026-12-19 ユーザー回答反映）

| 項目 | 確定値 | 備考 |
|---|---|---|
| 同意有効期限 | **90 日** | `consent.validity-days: 90` |
| 同意 nonce 期限 | **300 秒** | `consent.nonce-ttl-seconds: 300` |
| 履歴保持期間 | **365 日**（上限100ターン/200行は別途維持） | `history.retention-days: 365` |
| ローカル全体上限 | **500 リクエスト/日・入力 500 万トークン/日・出力 50 万トークン/日** | 個人上限 50 回/日・CD10秒・同時2とは別 |
| 外部（Sarashina） | **個人データも送る設計**（既定 `external-enabled: false` / `personal-data: false`。別承認＋項目別同意＋予算・単価設定時のみ、座標・名前・UUID・自由文・履歴・人格を除く型付き許可項目を送る） | 実 API 検証は別承認・合成モックのみ |
| アクションバー | **最大30秒・4 tick・空文字消去なし。B-272 `ActionBarOutbox`（owner `FuguChatAi`）でトークン保持できた場合のみ更新し、完了表示も同一トークンの `renew` true のときのみ。チャット進行・完了は常時実施し、サービス未確認時はチャットのみ（fail-closed・直接送信なし）** | 他機能のアクションバーを空で消さない |
| 履歴保存上限 | 200 行（100 完全ターン） | 既存設計どおり |
| 同意 UI | チャット内クリックボタンと本人のカテゴリ選択 | ユーザー確定 2026-12-19 |

---

## 10. 追加クラス構成（想定・L1/L2/L3 所有）

| クラス | 所有レーン | 役割 |
|---|---|---|
| `consent/ConsentPolicy.java` | L1 | 送信ポリシー正規化・`policy_hash` 計算・同意文面生成（送信先/モデル/項目/保持/撤回） |
| `consent/ConsentService.java` | L1 | 同意 nonce 発行（300 秒・単回）・`/ai consent grant/deny/revoke` 処理・有効同意の判定（キャッシュ＋送信直前再照合） |
| `core/ActionBarLease.java` | L1 | `ActionBarOutbox.acquire/renew/release` による所有確認付きリース（`ProgressNotifier` から利用）。owner `FuguChatAi`、受理・進行開始時（メインスレッド）に非空スピナーで `acquire` を試行し、トークン保持時のみ最大30秒・4 tick 間隔で `renew`。`renew` false・30秒到達・完了/失敗/取消/切断/`clear`・同意撤回/`reload`・停止/disable では更新停止して `release` 試行（空文字なし・再取得/リトライなし）。完了表示は同一トークンの `renew` true のときのみ。サービス未確認・トークン空ではチャットのみ（fail-closed）。直接送信・生パケット・リフレクション送信は持たない |
| `store/ChatAiDatabase.java` | L2 | 単一直列非同期 SQLite。`chat_requests`/`chat_history_state`/`chat_consents`/`chat_budget_*`/`chat_messages`/`chat_personas`/`chat_usage`/`chat_meta` |
| `store/RequestLedger.java` | L2 | 受理固定値（request_id/day_key/login_generation/history_generation/config_generation）、送信前再照合・成功 TX（履歴ペア＋剪定＋回数＋予算）、失敗/取消/復旧 |
| `store/BudgetLedger.java` | L2 | 予算上限判定・予約/確定/解放/UNKNOWN_PENDING、トークン見積・費用計算 |
| `store/HistoryStore.java` | L2 | 直近 20＋関連 5 検索、`/ai history` 取得、保持期間 365 日・100 ターン剪定 |
| `ChatAiService.java`（拡張） | L1 | 受付→同意ガード→非同期収集→送信前照合→予算予約→LLM→成功 TX→表示の順序制御、切断時の表示抑止 |
| `ChatAiCommandParser.java`（拡張） | L1 | `consent` / `history` / `consent grant`・`deny`・`revoke` の解析、タブ補完 |
| `data/FieldAllowList.java` / `data/TypedValue.java`（新規） | L3 | 型付き許可リストで射影。外部 `personal-data` 用の最小項目切替。自由文・NBT・Lore・本・名前・UUID・座標を送信文字列へ通さない |
| `ChatAiClient.java`（拡張） | L1 | `Accept-Encoding: identity`・非 identity 拒否・64 KiB 応答上限・`usage` パース・リダイレクト不追従 |
| `knowledge/KnowledgeBase.java`（拡張） | L2 | `knowledge.dir` 外部マニフェスト照合・サイズ上限・フォールバック |

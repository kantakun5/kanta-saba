# B-270 追加設計メモ: Dot 監査修正版の追加要件（同意・台帳・世代・所有権）

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 状態: **追加設計 確定（2026-12-19 ユーザー回答反映）・着工前（Dot 再監査待ち／実装未着手）**
- 親: [B-270-CHAT-AI-ASSISTANT.md](../batches/B-270-CHAT-AI-ASSISTANT.md) / [設計メモ](2026-12-19-B-270-chat-ai-design.md)（Dot 修正版・独立再読済み・SHA 固定）
- 監査: 受付ID `f653253197b04feb54eccd311e0d51f857879f75dfab8b61168233e93538d9b8`・判定「文書修正・独立再読済み／着工・実接続保留」／記録 [判定票](2026-12-19-B-270-dot-audit.md)
- ユーザー確定（2026-12-19 追加確認）: 追加要件の設計を先に確認 → 同意 UI は**チャット内クリックボタン**。数値確定: 同意 **90 日**・nonce **300 秒**／履歴保持 **365 日**／ローカル全体上限 **500 回・入力 500 万・出力 50 万トークン/日**／外部（Sarashina）は**個人データも送る設計**（既定は送らない・別承認＋項目別同意）／アクションバーは**期限付き 30 秒・空で消さない**

この文書は Dot 修正版計画書・設計メモの要求を実装可能な契約へ落とす補足である。Dot 修正版の 2 文書は変更せず、確定後に計画書へ取り込んで再提出（`-Resubmit`）する。

---

## 1. 同意フロー（チャット内クリックボタン）

### 1.1 同意の単位
- 同意は「**送信ポリシー**」単位。`policy_hash = SHA-256(provider|scope|destination|model|送信項目セット|保持条件|ポリシー版|同意文面版)`。
- 次のいずれかが変わると `policy_hash` が変わり、旧同意は無効（**再同意必須**）。処理中要求も送信直前・表示直前の再照合で失効。
  - provider / scope（local_verified / external） / base-url（正規化） / model / 送信項目セット / 保持条件 / `consent.policy-version`
- 同意有効期限: 設定 `consent.validity-days`（**90 日**、1..365、既定 90）。期限切れは再同意。
- 同意は質問の送信・コマンド使用と別操作。**同意ボタンのクリック（明示操作）でのみ付与**。同意後に質問を自動再送しない（「もう一度 `/ai <質問>` と入力してください」）。

### 1.2 チャット内ボタン（本人だけに表示）
`/ai <質問>`（同意なし）時の表示例:

```text
[AI] 質問を送信するには、AIへの送信内容への同意が必要です。
[AI] 送信先: <destination>（<scope の説明: 確認済みローカル / 外部>）
[AI] モデル: <model>
[AI] 送信する項目: <項目一覧>
[AI] 保持: サーバー内 DB に会話履歴最大100ターン・保持期間 N 日 / 送信先の保持: <プロバイダー方針（不明は「不明」）>
[AI] 撤回: /ai consent revoke または [撤回] ボタン
[同意する]  [拒否]  [撤回]  [同意を確認]
```

- ボタンは `ClickEvent.Action.RUN_COMMAND` でプライベート実行コマンドへ:
  - `[同意する]` → `/ai consent grant <nonce>`（nonce はそのプレイヤー・その policy_hash・未処理の要求に紐づく単回トークン・**有効期限 300 秒**）
  - `[拒否]` → `/ai consent deny <nonce>`（案内のみ。拒否を記録し、その案内を無効化）
  - `[撤回]` → `/ai consent revoke`（既存同意を全撤回）
  - `[同意を確認]` → `/ai consent`（現在の同意状態を表示）
- 回答にクリックイベント・ホバーイベント・自動リンクは付けない（同意案内のボタンのみ例外。ボタンは本人実行コマンドで秘密を含まない）。
- `/ai consent grant <nonce>` は本人のみ・nonce 一致・期限内・最新 policy_hash 一致時のみ `chat_consents` に INSERT。不一致は「同意の有効期限が切れました。もう一度 `/ai <質問>` からやり直してください。」
- 既存同意が有効な場合は同意案内を出さず通常フローへ。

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
- 同意撤回 `revoke` は本人の有効同意すべてに `revoked_at_ms` を設定。進行中の要求は送信直前／表示前の再照合で失効（送信済みの応答は保存しない）。

### 1.4 同意文面に表示する送信項目
- `local_verified`: プレイヤーデータ許可リスト（§2）、質問文、直近会話履歴（最大20行）＋関連過去発言（最大5）、人格設定。
- `external`（`personal-data: false`・既定）: **質問文＋公開知識DB（docs/player）の抜粋のみ**（§2.2）。プレイヤーデータ・履歴・人格は送らない。
- `external`（`personal-data: true`・別承認＋項目別同意）: 上記に加え、§2.1 の型付き許可リストのうち最小項目（所持金・生活職・依頼進捗・戦闘職/Jobs・図鑑/レイド集計・Material名＋数量集計）。履歴・人格・正確な座標/名前/UUID・自由文/NBT は送らない。
- 保持: サーバー内 `chat-ai.db` に会話履歴最大100ターン、保持期間 `history.retention-days`。バックアップ・WAL に残る場合がある旨を明記。送信先プロバイダーの保持は「不明（設定されたプロバイダー方針に従う。本サーバーは保証しない）」と明記。

---

## 2. プレイヤーデータの型付き許可リスト（送信前にアプリで射影）

### 2.1 `local_verified` 経路で送信する許可項目（型付き）
| 項目 | 型・内容 | 送らないもの |
|---|---|---|
| 所持金 | 整数（コイン、scale 2） | 口座ID・UUID |
| 生活職 | 7 職のレベル・レベル内XP・次レベルまでの残り（整数、職名はカタログ名） | 内部ID |
| Life 依頼 | 受理時当日セットの正規3枠のみ: 職名・ティア名・テンプレート日本語名（カタログ）・進捗/必要数・報酬・状態（ACTIVE/COMPLETED/CLAIMED 等）。過去履歴は日付・職名・テンプレート名・状態の許可済みのみ（直近7日） | 未確認値の断定、会話履歴を根拠にした補完 |
| 戦闘職 | 現在職名、ジョブ別 XP（整数）と算出 SP、解放スキル数（集計） | ロードアウト生ID・スキルUID |
| Combat ハンター | `job-xp.hunter` と算出 SP、時点表示（保存値の遅延最大20秒の注記） | 未導入時の推測 |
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
- `external` 経路: 上表の一切を送らない。送信は質問文＋公開知識DB 抜粋のみ。

### 2.2 外部（sarashina）経路の送信項目（初期状態は制限・個人データは別承認＋項目別同意）
- 既定（`sarashina.external-enabled: false` または `sarashina.personal-data: false`）: 送信項目は「**質問文**＋**公開知識DB（docs/player）上位3件の抜粋**」のみ。会話履歴・人格設定・プレイヤーデータ・座標・名前・UUID は送らない。
- **個人データも送る設計（2026-12-19 ユーザー確定・別承認＋項目別同意が前提）**: 管理者が `sarashina.external-enabled: true` と予算・費用単価を版固定許可し、かつ `sarashina.personal-data: true` を明示設定し、本人が「外部への個人データ送信」を含む policy_hash に同意した場合のみ、§2.1 の型付き許可リストの最小項目（所持金・生活職レベル/依頼進捗・戦闘職XP/SP・Jobs・RPG集計・図鑑集計・レイド統計・アイテムのMaterial名＋数量集計）を送る。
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
  status TEXT NOT NULL CHECK(status IN ('ACCEPTED','SENT','COMMITTED','FAILED','CANCELLED','UNKNOWN')),
  question_sha256 TEXT NOT NULL,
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
- `chat_requests` の `question_sha256` は質問文の SHA-256（台帳に本文は置かない。履歴テーブルにのみ保存）。
- 履歴の 200 行/100 完全ターン剪定は、本人の `rowid` 順位で 100 ターン超出の古いペアだけを同一 TX 内で削除（`request_id` 単位で user+assistant をペア削除、途中で片方だけ残さない）。他人の行は変更しない。
- 保持期間 `history.retention-days`（**365 日**、1..3650、既定 365）。起動時と日次（または参照時）に期限超過行を削除/除外し、テストで「期間超過の履歴が文脈・関連検索・`/ai history` に出ない」ことを確認。

### 3.2 受理（メインスレッド、DB 待機なし）
- 固定値: `request_id`（UUID）、`day_key`（受理時 Asia/Tokyo 02:00 境界）、`login_generation`（PlayerJoin ごとに採番する単調増加 long。同一ログイン中のみ表示可）、`history_generation`（メモリ内現在値）、`config_generation`（config+knowledge+同意ポリシーの SHA-256）。
- メモリでのみ判定: 機能/経路許可/同意（最新 policy_hash と期限・撤回を DB 非同期結果のキャッシュで確認）、in-flight（個人 1）・全体同時 2・CD 10 秒（単調時計）・日次上限 50（メモリ予約）・質問 200 文字。
- 拒否は DB を待たず即応答。可なら受付表示＋ProgressNotifier 開始、メインスレッドで必要なオンライン状態（Player/インベントリ/進捗/Jobs）を同期取得（短時間）、非同期ワーカー（固定プール）へ。

### 3.3 送信前の再照合と予約（非同期）
- `request_id` の世代（login/history/config）が現在と一致し、同意が有効（policy_hash 一致・未撤回・未期限切れ）かつ経路許可ありであることを再確認。不成立 → 送信せず `CANCELLED`。
- 予算台帳（§4）へ永続予約（1 TX: `chat_budget_reservations` に RESERVED 追加＋`chat_budget_ledger` を上限内で加算＋`chat_requests.status='SENT'`）。上限超過・保存不能なら送信しない（`CANCELLED` または `FAILED`、fail-closed）。
- 予約成功後にのみ LLM へ送信。自動再送なし。

### 3.4 成功の原子確定（単一直列 DB 処理の 1 TX）
同一 `request_id` について、以下を 1 TX で実行（既に `COMMITTED` なら冪等に成功扱い・再課金/再挿入なし）:
1. `chat_requests.status='COMMITTED'` 条件付き更新（`history_generation` が現在の `chat_history_state.generation` と一致することを WHERE で検証。不一致なら TX を拒否し履歴を保存しない）。
2. `chat_messages` へ user+assistant の 2 行を同一 `request_id` で挿入（`UNIQUE(player_uuid, request_id, role)`）。
3. 100 ターン超出の古いペアを削除。
4. `chat_usage(player_uuid, day_key)` を +1（受理日 `day_key` を使用。日付を取り直さない）。
5. 予算予約を実値（応答 usage があれば実トークン、無ければ予約値）で `CONFIRMED` にし台帳へ反映。
- TX 成功後にのみ、メインスレッドへ戻り「同一ログイン世代・オンライン・同一要求がまだ有効」を確認して回答を表示。表示時に他機能のアクションバーを空で消さない（§5）。
- TX 失敗時: 回答は表示しない（エラー通知）。課金が発生している可能性があるため予算予約は `UNKNOWN_PENDING` として解放しない。履歴・成功回数はなし。

### 3.5 失敗・取消・切断・再起動
- 確定的失敗（HTTP 4xx/5xx・不正 JSON・パース失敗・接続拒否など課金なしと判断できるもの）: `FAILED`、予算 `RELEASED`、履歴なし、成功回数なし、メモリ日次予約戻し。CD は残る。
- 課金不明（タイムアウト・送信後の中断・切断・応答途中）: `UNKNOWN`、予算 `UNKNOWN_PENDING`（解放しない・照合まで保持）、履歴なし、成功回数なし。**自動再送・再課金なし**。
- プレイヤーが切断: 処理自体は継続可。DB 確定後もオンライン・同一ログイン世代でなければチャットへ表示しない（再ログインへ自動転送しない）。確定済みの回答は `/ai history` で本人が明示的に確認できる。
- 起動時復旧: `chat_requests` の `ACCEPTED`/`SENT` は `UNKNOWN` に更新。`chat_budget_reservations` の `RESERVED` は `UNKNOWN_PENDING` に更新。再送・再課金しない。
- `/ai clear` と競合: `/ai clear` は 1 TX で `chat_messages` 全削除＋`chat_history_state.generation+1` を行い、完了後に通知。旧世代の非同期保存は §3.4 の WHERE 条件で拒否、旧世代の表示は表示前確認で拒否、旧世代の関連検索は対象外。

---

## 4. 予算台帳（全体上限・費用上限）

### 4.1 テーブル
```sql
CREATE TABLE IF NOT EXISTS chat_budget_ledger (
  day_key TEXT NOT NULL,
  provider TEXT NOT NULL,
  request_count INTEGER NOT NULL,
  input_tokens INTEGER NOT NULL,
  output_tokens INTEGER NOT NULL,
  cost_micros INTEGER NOT NULL,
  PRIMARY KEY(day_key, provider)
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
  max-requests-per-day: 500           # 全経路合計（ローカル確定値）
  max-input-tokens-per-day: 5000000   # ローカル確定値
  max-output-tokens-per-day: 500000   # ローカル確定値
  max-cost-micros-per-day: 0          # 外部は 0 なら外部 OFF（費用上限未設定）。有効化時に管理者が設定
  input-cost-micros-per-mtok: 0       # プロバイダー単価（100万分の1通貨/100万トークン）。外部は要設定
  output-cost-micros-per-mtok: 0      # 同上
  input-token-divisor: 2              # 入力トークン見積: ceil(UTF-8 bytes / divisor) + messages*8
  response-max-bytes: 65536           # 応答ボディ上限（展開後）
```
- `local_verified` 経路: `allow-verified-local: true` かつ `budget.enabled: true` かつ上限が設定済みなら送信可（費用 0 として台帳管理。`max-cost` は無視）。
- `external` 経路: `sarashina.external-enabled: true` かつ `budget.enabled: true` かつ `max-cost-micros-per-day > 0` かつ入力/出力単価が > 0 なら送信可。1 つでも欠ける・台帳保存不能なら OFF。`sarashina.personal-data` は同意文面/送信項目の切替にのみ用いる。
- 予約額: 入力 = `ceil(全 messages の UTF-8 バイト数 / divisor) + messages.size()*8`、出力 = `max-completion-tokens`、費用 = `ceil(input*input単価/1e6) + ceil(output*output単価/1e6)`。
- 応答に `usage.prompt_tokens`/`completion_tokens` があれば実値で CONFIRMED、無ければ予約値で CONFIRMED。
- 応答読取: `Accept-Encoding: identity` を送り、非 identity の `Content-Encoding` は拒否。ボディは上限バイト数で打ち切る（展開処理なし）。
- 台帳・予約が壊れて読めない/保存できない場合は fail-closed で送信しない。

---

## 5. アクションバー所有権

- 既存プラグインは各自 `sendActionBar` を直接呼び、共通の所有権レジストリは存在しない（`sendActionBar(` 使用箇所を全走査で確認）。新設モジュールから他機能の表示所有は確認できない。
- 実装契約:
  - 進行表示のアクションバー更新は**自セッション・自要求が有効な間のみ・最大 30 秒の期限付き**（期限切れで自動停止）。
  - 更新間隔は 4 tick（0.2 秒）。更新は「自分がまだ表示を所有しているか」を **自要求がアクティブかつ同一ログイン世代かつ期限内** で判定し、外れたら更新しない。
  - **完了時に空文字を送らない**。最後に「`AI 完了`」等の完了表示へ置換して更新停止（クライアント側のフェードで消える。他機能のアクションバーを空で消さない）。
  - 切断・`/ai clear`・同意撤回・reload・プラグイン無効化・タイムアウトで即更新停止。
  - 他機能がアクションバーを上書きした場合の検知は API 上不能。その制約を明記し、更新は期限付き・短時間に限定する。
  - テスト: 完了時に空文字を送らないこと、最大 30 秒で停止、切断/reload で停止、期限後の更新なし、をフェイク Player で検証。

---

## 6. 知識 DB 外部ディレクトリ
- 既定は jar 同梱 `knowledge/*.md`（`docs/player` の承認済み 18 本）。`knowledge.dir` は空。
- `knowledge.dir` 指定時のみ、外部ディレクトリ内の `manifest.json`（`version`, `files[{path, sha256}]`）と全ファイルを照合。次は同梱版へフォールバック（無ければ知識空）:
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
| `/ai history [件数]` | 確定済みローカル履歴を表示（最大 20 件、既定 5。モデル送信なし・回数非消費） | `fugu.chatai.use` |

追加設定（既定値・clamp）:
- `consent.validity-days: 30`（1..365）
- `consent.nonce-ttl-seconds: 120`（10..600）
- `consent.policy-version: "v1"`
- `history.retention-days: 90`（1..3650）
- `knowledge.allow-external-dir: false`
- `budget.enabled: false` ほか §4.2
- `request.response-max-bytes: 65536`（4096..1048576）

タブ補完: `help/docs/persona/clear/consent/history/status/reload`、`consent` の第 2 引数 `grant/deny/revoke`、`docs` 番号、`history` 件数。

---

## 8. テスト追加（Dot 修正版 + 本設計）

- 同意: 未同意で取得・送信なし／grant で付与／deny／revoke／期限切れ／policy_hash 変更（provider・destination・model・項目・保持）で再同意／nonce 再利用・他人 nonce 拒否／送信直前再照合で撤回時取消。
- 要求台帳: `request_id` 冪等（再送・二重送信で課金しない）、受理日 `day_key` 固定（日跨ぎでも変わらない）、TX 失敗で履歴・回数なし、成功 TX で履歴ペア＋回数＋予算が同時確定、再起動後の ACCEPTED/SENT→UNKNOWN 復旧、予算 RESERVED→UNKNOWN_PENDING。
- 履歴: 200 行/100 完全ペア剪定、他人不干渉、`/ai clear` と競合する旧世代保存/検索/表示の拒否、clear 完了前は成功通知しない、保持期間超過履歴の除外、切断後の `/ai history` 取得（モデル非送信・回数非消費）。
- 予算: 上限内予約、上限超過拒否、費用単価未設定で外部 OFF、`local` で費用 0、実 usage での確定、タイムアウトで UNKNOWN_PENDING 非解放、応答サイズ上限・非 identity 拒否。
- 送信項目: 型付き許可リストの射影、自由文・NBT・Lore・本・名前・座標・UUID が送信文字列に混入しないこと、外部経路で履歴・人格・個人データがプロンプトに含まれないこと。
- アクションバー: 空文字を送らない、期限停止、切断/reload で停止、完了表示への置換。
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
| アクションバー | **最大 30 秒・4 tick 更新・完了時に空で消さず完了表示に置換して停止** | 他機能のアクションバーを空で消さない |
| 履歴保存上限 | 200 行（100 完全ターン） | 既存設計どおり |
| 同意 UI | チャット内クリックボタン | ユーザー確定 2026-12-19 |

---

## 10. 追加クラス構成（想定・L1/L2/L3 所有）

| クラス | 所有レーン | 役割 |
|---|---|---|
| `consent/ConsentPolicy.java` | L1 | 送信ポリシー正規化・`policy_hash` 計算・同意文面生成（送信先/モデル/項目/保持/撤回） |
| `consent/ConsentService.java` | L1 | 同意 nonce 発行（300 秒・単回）・`/ai consent grant/deny/revoke` 処理・有効同意の判定（キャッシュ＋送信直前再照合） |
| `core/ActionBarLease.java` | L1 | 期限付き（最大 30 秒）4 tick 更新・完了表示置換・切断/reload 停止（空文字で消さない） |
| `store/ChatAiDatabase.java` | L2 | 単一直列非同期 SQLite。`chat_requests`/`chat_history_state`/`chat_consents`/`chat_budget_*`/`chat_messages`/`chat_personas`/`chat_usage`/`chat_meta` |
| `store/RequestLedger.java` | L2 | 受理固定値（request_id/day_key/login_generation/history_generation/config_generation）、送信前再照合・成功 TX（履歴ペア＋剪定＋回数＋予算）、失敗/取消/復旧 |
| `store/BudgetLedger.java` | L2 | 予算上限判定・予約/確定/解放/UNKNOWN_PENDING、トークン見積・費用計算 |
| `store/HistoryStore.java` | L2 | 直近 20＋関連 5 検索、`/ai history` 取得、保持期間 365 日・100 ターン剪定 |
| `ChatAiService.java`（拡張） | L1 | 受付→同意ガード→非同期収集→送信前照合→予算予約→LLM→成功 TX→表示の順序制御、切断時の表示抑止 |
| `ChatAiCommandParser.java`（拡張） | L1 | `consent` / `history` / `consent grant`・`deny`・`revoke` の解析、タブ補完 |
| `data/FieldAllowList.java` / `data/TypedValue.java`（新規） | L3 | 型付き許可リストで射影。外部 `personal-data` 用の最小項目切替。自由文・NBT・Lore・本・名前・UUID・座標を送信文字列へ通さない |
| `ChatAiClient.java`（拡張） | L1 | `Accept-Encoding: identity`・非 identity 拒否・64 KiB 応答上限・`usage` パース・リダイレクト不追従 |
| `knowledge/KnowledgeBase.java`（拡張） | L2 | `knowledge.dir` 外部マニフェスト照合・サイズ上限・フォールバック |

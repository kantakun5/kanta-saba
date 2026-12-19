# B-270 追加設計メモ: Dot 監査修正版の追加要件（同意・台帳・世代・所有権）

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 状態: **改訂 v3（B-272 仲裁基盤統合反映）／着工・実接続保留（Dot 再監査提出）**。実装・実接続・本番は未実施。
- 親: [B-270-CHAT-AI-ASSISTANT.md](../batches/B-270-CHAT-AI-ASSISTANT.md) / [設計メモ](2026-12-19-B-270-chat-ai-design.md)（Dot 修正版・独立再読済み・SHA 固定）
- 監査: 受付ID `f653253197b04feb54eccd311e0d51f857879f75dfab8b61168233e93538d9b8`・判定「文書修正・独立再読済み／着工・実接続保留」／記録 [判定票](2026-12-19-B-270-dot-audit.md)
- ユーザー確定（2026-12-19 追加確認）: 追加要件の設計を先に確認 → 同意 UI は**チャット内クリックボタン**。数値確定: 同意 **90 日**・nonce **300 秒**／履歴保持 **365 日**／ローカル全体上限 **500 回・入力 500 万・出力 50 万トークン/日**／外部（Sarashina）は**個人データも送る設計**（既定は送らない・別承認＋項目別同意）／アクションバーは**期限付き 30 秒・空で消さない**

この文書は初回修正版の安全要件を保持した追加の規範契約。3文書を同一版・SHAセットとして管理する。実装、隔離枠での合成検証、実接続・実データ利用、公開/統合は別承認。

### 改訂 v3 要約（B-272 統合反映・旧版 v2 からの変更）
- **B-272 アクションバー仲裁基盤は CLOSED PASS・main 統合済み**（merge `c5158397`、docs `4146c12e`、2026-12-19）。既存13モジュール＋追加 `fugu-crafting` の全送信を移行し、直接 `sendActionBar` は `PaperActionBarService`＋Compat 4 の計5箇所のみ。任意依存4モジュールを除く通常モジュールは `ActionBarOutbox`（`fugu-core-api` の `dev.fugu.api.actionbar`）で正規 FuguCore サービスへ委譲する。
- v3ではB-272仲裁の追加候補を定義する。B-270固有の証跡・別承認まではチャットのみ。チャットは仲裁の成否に依存しない標準表示。ただし本人・現行接続・要求・各世代・現行権限・同意・期限がすべて有効な場合だけ表示し、取消・失効後の旧出力は送らない。
- `fugu-chat-ai` は `ActionBarOutbox` のみを使用し（owner `FuguChatAi`）、直接送信・生パケット・リフレクション送信を持たない。サービス未確認時はチャットのみ（fail-closed）。検証は (a) サービス有効構成と (b) 未登録/利用不可/旧版相当構成を分けて確認する。
- owner識別子 FuguChatAi の使用は別承認。固定APIにowner名の許可リストがあるとはみなさない。正規・互換の提供、およびB-270固有の実相当証跡を確認できるまでチャットのみ。B-272の設計文書やCoreコードはこのバッチで変更しない。
- 同意・予算・要求台帳・履歴世代・外部送信・秘密・保護の確定仕様は変更しない。

## 0. 優先契約と禁止事項

- **既定OFF**。本番と実送信が無許可という扱いは3文書共通。確認済みローカルと外部は別の明示設定・許可・同意。処理先、転送・保持、全費用の根拠が未確認なら経路OFF。予算・同意等の別ゲートを一つでも満たさなければ、保護データを読み出さず送らない。暗黙フォールバック/自動再送はない。
- **項目単位**: 公開情報のみを使う外部回答を選べる。外部個人データは、管理者の別承認と本人が選択したカテゴリがそろった場合、`許可カテゴリ ∩ 本人選択 ∩ 当該質問に必要` の最小限のみ。正確な座標・名称などの本人特定子・メタデータ自由文・履歴・人格は外部非送信のまま。
- **送信・表示境界**: 現行の本人権限・許可・同意・経路・構成・接続・履歴・要求・期限をデータ取得前、実引渡し直前、回答確定、各表示直前で照合する。撤回・clear・切断・権限喪失・停止・reload・期限は§3の実引渡しと順序を裁定する。既送信データは回収できず、その後の旧応答を採用・表示しない。課金は別途照合。
- **表示**: チャットは仲裁の成否に依存しない標準表示。ただし本人・現行接続・要求・各世代・現行権限・同意・期限がすべて有効な場合だけ表示し、取消・失効後の旧出力は送らない。 アクションバーは§5の別承認・正規互換・空き・所有・期限に従う。空・直接・生パケット・反射送信は禁止。合成モック証拠を本番可否に使わない。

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
- 外部の最終確認では、公開情報だけの経路でも質問文そのものが外部に渡り、本人入力中の個人情報は完全検出できないと示す。表示する送信先・モデル・項目・保持・撤回方法は実際のpolicyと一致させる。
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
- `revoke` は本人の対象同意をすべて即時閉鎖し `revoked_at_ms` を耐久化。本人認証以外の利用権限や機能ONを要求せず、新しい利用・取得許可は与えない。保存成功まで完了通知なし。保存失敗・照合不能・未読込みは閉鎖を維持し、再起動・reload時も§3.5に従って旧同意を自動復活させない。既送信は回収不可・未確定の応答は保存／表示不可。確定済み履歴の削除はclearと別。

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
- 外部へは全経路で履歴・人格・正確な座標・現在地/死亡地点・プレイヤー名・UUID・自由文ゲームメタデータ（カスタム表示名/Lore/本/NBT）を送らない。`personal-data` の有無で同意文とpolicy_hashを分ける。本人の質問入力はアダプタのメタデータと区別し、秘密・個人情報を書かないよう事前に案内する。禁止パターンが見つかった入力は送信・履歴保存せず警告し、本文をログに出さない。完全検出とは称さない。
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
- 正規化した処理先・モデル・許可カテゴリ・同意IDと失効、権限・各世代・現在要求・期限・永続予約を照合し、`ACCEPTED → SENT` の耐久行を送出前に保存する。`SENT` は実送出の証明ではない。停止／世代失効と、ワーカーが外部処理へ取消不能に渡す実際の非ブロッキング引渡しを同じ直列境界で一度だけ裁定する。予約・DB更新・enqueueだけを送出権にせず、引渡し直前に同じ要求と条件を再照合。外部I/O完了は境界の外で待つ。直列化できない経路はOFF。送出の有無が不明なら照合のみ、自動再送なし。
- クラッシュで送出有無が不明な `SENT` は送らず再開。未送出を確実に証明できない限り `UNKNOWN_PENDING`。十分な整合証拠を永続化できない場合は経路OFF。自動再送なし。

### 3.4 成功の原子確定（単一直列 DB 処理の 1 TX）
同一 `request_id` について、以下を 1 TX で実行（既に `COMMITTED` なら読戻しのみ、通知・課金・挿入を再実行しない）:
1. `chat_requests.status='COMMITTED'` は未終端SENTの同一要求・本人・ログイン/履歴/構成/同意世代・現行権限・送出実績・取消なし・期限内を直列ゲートで確認して一度だけ更新。不一致なら回答・履歴・成功回数を確定せず、予算は別途保全。
2. 保存ONのときだけ `chat_messages` へ user+assistant の 2 行を同一 `request_id` で挿入（`UNIQUE(player_uuid, request_id, role)`）。
3. 100 ターン超出の古いペアを削除。
4. `chat_usage(player_uuid, day_key)` を +1（受理日 `day_key` を使用。日付を取り直さない）。
5. 検証可能な請求/使用量のみ §4 の条件で予算予約を `CONFIRMED`。不明時は予約を保持し、回答の成功と費用解放を連動させない。
- TX成功後に限り、メインスレッドの表示ゲートで本人・現行の接続・要求・履歴/構成/同意世代・現行権限・期限・停止状態を照合し、一致した場合のみ段階・回答・エラーを表示する。分割表示も各送信を個別に再照合。旧要求の出力は送らない。チャットは仲裁の有無に依存しない。任意完了表示は§5の同一トークンでrenewが受理された場合だけ。空送信は禁止。
- TXロールバックが確実なら履歴・成功計数を反映しない。コミットや読戻しが不明なら、元記録と予約を保全し、再送・成功表示・履歴再挿入・回数再加算をせず、DB正本で同一要求を再照合する。

### 3.5 失敗・取消・切断・再起動
- 課金がないと立証された失敗（未送出と確定、または承認済み請求証跡でゼロ。HTTPエラー・不正JSON・パース失敗だけでは立証できない）: `FAILED`、予算 `RELEASED`、履歴なし、成功回数なし、メモリ日次予約戻し。CD は残る。
- 課金不明（タイムアウト・送信後の中断・切断・応答途中）: `UNKNOWN`、予算 `UNKNOWN_PENDING`（解放しない・照合まで保持）、履歴なし、成功回数なし。**自動再送・再課金なし**。
- 切断以後は送出受付・成功確定・表示を拒否。既送信は可能なら停止し、通信終了と会計照合だけ継続。切断より先に確定した保存ONの回答は、再ログイン後に本人が `/ai history` を開いたときのみ表示（自動転送なし）。
- 起動時は台帳・日次・通信枠・同意失効を公開前に照合し、完了までデータ取得・送信・旧出力を閉じる。権威ある記録で未送出と証明できる要求だけ `CANCELLED`／予算 `RELEASED` を同一TXで確定。送出不明は `UNKNOWN`／`UNKNOWN_PENDING`、確定済みの要求と請求は上書きしない。非正常停止、撤回保存失敗、その他耐久的な失効又は適用済みの停止を証明できないときは旧同意を自動復元せず、対象を、範囲不明なら経路全体をOFF。権威照合または明示的な新規同意と他の全ゲートを満たすまで依存取得・送信・保存・表示は禁止。再送・再課金なし。
- `/ai clear` の本人認証後は受付時に旧検索・送出・確定・表示を閉鎖。本人の `player_uuid` に限定し、全ロール・全世代のローカル履歴の削除とその本人だけの履歴世代更新を同一TXで確定。他人の記録・要求や本人の利用回数・人格・同意は変更しない。成功通知は耐久確定後のみ。失敗は照合まで閉鎖。復元時もバックアップ外の権威あるclear/撤回世代を照合できなければ履歴検索・表示・送出を止める。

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
- 予約は受理日、対象スコープ（ローカル全体、または外部全体＋承認固定経路ID）、承認された単価の改訂ID・通貨・計算単位を要求単位に耐久固定する。表に必要な列・対応表または同等の正本を着工前に承認・確定。予約から確定・解放まで全スコープを同一TXで扱い、現行設定から逆算せず、通貨を混算せず、鍵・reload・経路改訂で旧保留枠を復活・解放しない。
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

- `ActionBarOutbox`（owner識別子 `FuguChatAi`）のみ使用。owner使用は別承認で、B-272の設計文書を編集しない。固定APIにowner名の技術的許可リストがあるとはみなさない。Core API型は起動・コマンド・基本チャットから分離した任意アダプタに閉じ込め、正規互換を確認してからだけリンクする。Core不在・旧API・クラス/メソッド非互換・サービス停止では当該アダプタを無効化する。未確認の通貨等Core依存項目も取得・送信しない。ハード依存化・API同梱・直接送信・生パケット・反射送信は不可。
- チャットは仲裁の成否に依存しない標準表示。ただし本人・現行接続・要求・各世代・現行権限・同意・期限がすべて有効な場合だけ表示し、取消・失効後の旧出力は送らない。 バーは上書きの強制をせず、短文・非空・非ネオン色（例 `GRAY`）に限る。
- B-270固有の証跡・owner使用の別承認がそろうまではチャットのみ。承認後も、正規・互換サービスの同一提供世代で対象の `ActionBarStatus.State.NONE` を確認し、同じメインスレッド処理の連続区間でだけ `acquire` を一度試す。既存の管理対象リースが有効、または正規状態不明ならその要求はチャットのみ。 初回非空送信がサーバーに受理されトークンが返った場合だけ保持する。TTLはB-272の記憶上の期限（既定2,000ms、範囲100〜15,000ms）で、B-270の送出上限も画面表示寿命も拡張しない。
- 初回送出も間隔の起点にし、進行・任意完了の全 `renew` を、前回から4 tick以上かつ開始から単調時計30秒未満に限る。間隔内に完了した場合はチャットを遅らせず、バーの完了を省略して自分のトークンだけ `release` を試行する。`false` で以後停止し再取得・再送しないが、未描画の証拠とはしない。30秒は新規送出開始の上限で画面からの即消去ではない。空送信なし。
- `renew=true` はサーバーでの受理と有効所有であってクライアント描画の保証ではない。`false` で再取得・自動リトライせず、自トークンのreleaseを試行。`release` はvoidで、解除実効や画面消去の確認とは別。別ownerは空で消さない。
- 終端の任意表示は、その要求が今も表示可能で、同じトークン・前回から4 tick以上・単調時計30秒未満のときだけ1回renewしてreleaseを試行。それ以外は完了バーを省略。失効した応答をチャットにも出さない。
- 完了・失敗・取消・切断・clear・撤回・権限喪失・reload・disable・期限・所有喪失で更新停止。遅れた旧要求の処理は後続要求のトークンを更新・解放しない。停止状態を読み取るだけの `/ai status` は、停止やリース変更を起こさない。
- 現行Core空き／既存他ownerあり（初回送出0）／取得後に他ownerが取得／提供世代の切替／失効後の旧完了・cleanup／4 tick内の終端／30秒境界／falseでも描画不明／Core不在・旧API・サービスなし・途中停止を別ケース化。本人要求が有効ならチャットは継続し、直接・空送信0。診断は所有状態だけの証跡で、画面とは分ける。予約枠の試験は別承認。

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
| `/ai consent revoke` | 本人の有効同意をすべて撤回。受理時点で停止、完了通知は耐久化後 | 本人認証のみ。`fugu.chatai.use`・経路ONに依存させない |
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

- 同意: 未同意・期限切れ・policy_hash変更時に取得・送信なし、grant/deny/revoke、nonce再利用・他人nonce拒否。利用権限剥奪・機能OFFでも本人撤回可。撤回DB失敗から再起動／reload、権限喪失と引渡し競合を分け、旧同意・旧要求を復活させず未耐久の成功通知なし。 カテゴリ集合・提示文面版の変更は再同意。選択の仮受付と最終同意を分け、古い選択nonceで新しい方針を承認させない。質問だけの外部経路への切替も別提示。
- 台帳: 冪等ID・受理日固定・TX失敗で履歴/回数なし・成功TXで履歴設定に応じて確定。停止と実引渡しを両順序で確認。起動時に未送出確証 `CANCELLED`/`RELEASED`、不明 `UNKNOWN`/`UNKNOWN_PENDING`、既確定不変を別ケース化。台帳故障時は送らない。 ロールバック確定とコミット／読戻し不明を分離し、不明で履歴・回数・請求を追加しない。
- 履歴: 200行/100完全ペア、本人のみ、clear受付で旧検索・確定・表示を停止、完了通知は耐久化後。TX確定→表示遅延中のclear/revoke/reload/権限失効/切断、通知を行分割中の失効、clear失敗と再起動を個別に確認。保持期限超過を除外。切断前の保存ON確定履歴は本人の明示historyだけ（モデル非送信、回数非消費）。 2人分のデータを用い、clear対象以外の要求・履歴・世代、本人の利用回数・人格・同意が不変。旧バックアップ復元と削除世代不明では再出現しない。
- 予算: 上限内予約、上限超過拒否、費用単価未設定で外部 OFF、`local` で費用 0、実 usage での確定、タイムアウトで UNKNOWN_PENDING 非解放、応答サイズ上限・非 identity 拒否。
- 送信項目: 型付き許可リストの射影、アダプタ由来の自由文・NBT・Lore・本・名前・座標・UUID が送信文字列に混入しないこと、外部経路で履歴・人格は常に非送信、既定は個人データも非送信。別承認のカテゴリだけ必要項目を送信し、他カテゴリを混ぜない。自由記入の質問には入力者自身が個人情報を書けることを明示し、禁止パターンは送らず警告するが完全検出とは称さない。
- アクションバー: 現行Core空き／既存他ownerあり（初回送出0）／取得後に他ownerが取得／提供世代の切替／失効後の旧完了・cleanup／4 tick内の終端／30秒境界／falseでも描画不明／Core不在・旧API・サービスなし・途中停止を別ケース化。本人要求が有効ならチャットは継続し、直接・空送信0。診断は所有状態だけの証跡で、画面とは分ける。予約枠の試験は別承認。 `/ai status` を実行しても状態・リースが変化しないことを確認。合成と実相当の証跡・利用承認は別。
- 知識 DB: 外部 dir の manifest 照合・不正時フォールバック・サイズ/リンク拒否。
- 既存の設計メモ §5 のテスト群は維持。

---

## 9. 確定値（2026-12-19 ユーザー回答反映）

| 項目 | 確定値 | 備考 |
|---|---|---|
| 同意有効期限 | **90 日** | `consent.validity-days: 90` |
| 同意 nonce 期限 | **300 秒** | `consent.nonce-ttl-seconds: 300` |
| 履歴保持期間 | **365 日**（上限100ターン/200行は別途維持） | `history.retention-days: 365` |
| ローカル全体上限 | **500 リクエスト/日・入力500万トークン/日・出力50万トークン/日** | 個人50回/日、CD10秒、個人in-flight 1・全体同時2とは別 |
| 外部（Sarashina） | **個人データも送る設計**（既定 `external-enabled: false` / `personal-data: false`。別承認＋項目別同意＋予算・単価設定時のみ、座標・名前・UUID・自由文・履歴・人格を除く型付き許可項目を送る） | 実 API 検証は別承認・合成モックのみ |
| アクションバー | 別承認と正規互換条件成立後の任意表示。§5に従い、空きでのみ初回取得、全renewは4 tick以上の間隔・単調時計30秒未満。同一要求トークンと有効な本人送信条件が必要。 | 失効・不明時は旧表示せず、自トークンだけ解放試行。空送信なし、描画は別確認。 |
| 履歴保存上限 | 200 行（100 完全ターン） | 既存設計どおり |
| 同意 UI | チャット内クリックボタンと本人のカテゴリ選択 | ユーザー確定 2026-12-19 |

---

## 10. 追加クラス構成（想定・L1/L2/L3 所有）

| クラス | 所有レーン | 役割 |
|---|---|---|
| `consent/ConsentPolicy.java` | L1 | 送信ポリシー正規化・`policy_hash` 計算・同意文面生成（送信先/モデル/項目/保持/撤回） |
| `consent/ConsentService.java` | L1 | 同意 nonce 発行（300 秒・単回）・`/ai consent grant/deny/revoke` 処理・有効同意の判定（キャッシュ＋送信直前再照合） |
| `core/ActionBarLease.java` | L1 | 起動・基本チャットから分離した互換アダプタの所有境界。§5の別承認・空きの同一世代照合、同一要求トークン、全renew間隔/期限/終端規則。不一致では停止して自トークンだけrelease試行。直接・空送信なし |
| `store/ChatAiDatabase.java` | L2 | 単一直列非同期 SQLite。`chat_requests`/`chat_history_state`/`chat_consents`/`chat_budget_*`/`chat_messages`/`chat_personas`/`chat_usage`/`chat_meta` |
| `store/RequestLedger.java` | L2 | 受理固定値（request_id/day_key/login_generation/history_generation/config_generation）、送信前再照合・成功 TX（履歴ペア＋剪定＋回数＋予算）、失敗/取消/復旧 |
| `store/BudgetLedger.java` | L2 | 予算上限判定・予約/確定/解放/UNKNOWN_PENDING、トークン見積・費用計算 |
| `store/HistoryStore.java` | L2 | 直近 20＋関連 5 検索、`/ai history` 取得、保持期間 365 日・100 ターン剪定 |
| `ChatAiService.java`（拡張） | L1 | 受付→同意ガード→非同期収集→送信前照合→予算予約→LLM→成功 TX→表示の順序制御、切断時の表示抑止 |
| `ChatAiCommandParser.java`（拡張） | L1 | `consent` / `history` / `consent grant`・`deny`・`revoke` の解析、タブ補完 |
| `data/FieldAllowList.java` / `data/TypedValue.java`（新規） | L3 | 型付き許可リストで射影。外部 `personal-data` 用の最小項目切替。自由文・NBT・Lore・本・名前・UUID・座標を送信文字列へ通さない |
| `ChatAiClient.java`（拡張） | L1 | `Accept-Encoding: identity`・非 identity 拒否・64 KiB 応答上限・`usage` パース・リダイレクト不追従 |
| `knowledge/KnowledgeBase.java`（拡張） | L2 | `knowledge.dir` 外部マニフェスト照合・サイズ上限・フォールバック |

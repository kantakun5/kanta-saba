# B-270 改訂メモ v3: B-272 アクションバー仲裁基盤統合の反映

- 作成: 2026-12-19
- 対象3文書: [計画書](../batches/B-270-CHAT-AI-ASSISTANT.md) / [設計メモ](2026-12-19-B-270-chat-ai-design.md) / [追加設計メモ](2026-12-19-B-270-chat-ai-additional-design.md)
- 状態: 改訂 v3（B-272 仲裁基盤統合反映）／着工・実接続保留（Dot 再監査提出）。実装・実接続・本番は未実施。本改訂は文書のみで、コード・テスト・既存判定票・`STATUS.md`/`NEXT-CONTEXT.md` は変更していない。
- **Dot 再監査（受付 `b9641d23…70e1f`）反映**: 判定「文書修正・独立再読済み / 着工・実接続・統合保留」。判定票の `revised/` 3 文書を独立再読済み正本として採用し、本ブランチの 3 文書を差し替えた（詳細・SHA-256 は [再監査判定票](2026-12-19-B-270-dot-audit-3.md)）。本メモ §1〜§5 は提出時点（v3 初版・`4aef1df1`）の変更履歴であり、§6 の SHA-256 は提出原本のもの。**正本 SHA は再監査判定票を参照**。Dot 修正で「B-270 固有の実相当証跡・owner `FuguChatAi` 使用の別承認まではチャットのみ」「既存管理リースを初回取得で奪わない」等が追加された。

## 1. 変更点（ファイル別一覧）

### 計画書 `docs/batches/B-270-CHAT-AI-ASSISTANT.md`
- ヘッダ状態を「改訂 v3（B-272 仲裁基盤統合反映）／着工・実接続保留（Dot 再監査提出）」へ統一。関連として [B-272-ACTIONBAR-ARBITER.md](../batches/B-272-ACTIONBAR-ARBITER.md)（CLOSED PASS・main `c5158397`）を追加し、改訂履歴（v3）を追記。基準 main を `4146c12e`（2026-12-19、B-272 CLOSED 時点）へ更新。
- §1 進行表示・§2 ゴール2・§3 表示: 旧来のチャットのみ前提を、B-272 仲裁基盤利用可の契約（チャット常時実施、アクションバーは任意追加・最大30秒・4 tick・直接送信なし・fail-closed）へ更新。
- §4: 主要クラスへ `core/ActionBarLease`（`ActionBarOutbox.acquire/renew/release` の所有確認付きラッパ）を追加し、進行表示の箇条書きを実API契約へ置換。
- §5 手順7: 実クライアント検証を (a) サービス有効構成と (b) サービス未登録/利用不可/旧版相当構成に分けて確認する内容へ更新。
- §6 完了条件: アクションバー契約の検証項目（所有時のみ更新・完了表示、4 tick・絶対上限30秒、所有喪失等で停止・`release`・空パケット0・`/fugu actionbar status` 所有者 `FuguChatAi` 整合、未確認時はチャットのみ・直接送信0）を追加。
- §7.5: 旧「将来の仲裁があるときに限り」記述を、B-272 実API契約（acquire/renew/release・owner `FuguChatAi`・TTL・fail-closed・停止事象・完了表示条件）へ全面的に置換。

### 設計メモ `docs/audits/2026-12-19-B-270-chat-ai-design.md`
- ヘッダ状態・基準 main（`4146c12e`）・B-272 関連を更新し、冒頭の併読注記へ B-272 契約（追加設計 §5）への参照を追加。
- §1 #3 進行表示、§3 フロー図・段階表示の詳細: チャット常時実施＋`ActionBarOutbox` 所有時のみアクションバー追加表示の契約へ更新（acquire 試行、トークン空時はチャットのみ、4 tick・絶対上限30秒を単調時計で B-270 側管理、renew false で即時停止・再取得なし、30秒到達で `release`、完了表示は同一トークンの renew true のときのみ、停止事象、空送信なし、非ネオン短文）。
- §4.1 `build.gradle.kts`: `compileOnly(project(":fugu-core-api"))` とテスト用 `testImplementation(project(":fugu-core-api"))` を追記（§4.8 の既存記述と整合）。
- §4.8: `fugu-core-api` 依存を `CurrencyService` と `ActionBarOutbox` の双方に使う旨を明記し、直接送信を持たないこと・未確認時はチャットのみ（fail-closed）を追加。
- §5 ファイル一覧へ `core/ActionBarLease.java` を追加。単体テスト群へ `ActionBarLeaseTest`（実API契約を記録するフェイク境界＋偽 player/scheduler、直接送信0・空パケット0・停止条件）を追加。
- §6 レーン表 L1 の所有ファイル・内容へ `core/ActionBarLease` と段階表示の内訳を反映。
- §7.4 実クライアント検証: (a) サービス有効構成と (b) 未登録/利用不可/旧版相当構成を分けて確認する内容へ更新。
- §7.5 完了条件: アクションバー契約の (a)(b) 検証を明記。

### 追加設計メモ `docs/audits/2026-12-19-B-270-chat-ai-additional-design.md`
- ヘッダ状態を改訂 v3 へ統一し、冒頭に「改訂 v3 要約（B-272 統合反映・旧版 v2 からの変更）」を追加（B-272 CLOSED PASS・main `c5158397`/docs `4146c12e`・2026-12-19、移行範囲と直接送信5箇所の事実を含む）。
- §0 表示: チャット常時実施＋仲裁基盤利用可の契約へ更新。
- §3.4 成功確定後の表示: チャット回答は常時実施し、アクションバー完了表示は同一トークンの `renew` true のときのみとする条件を明記。
- §5 アクションバー所有権: 旧前提（仲裁なしのためチャットのみ／将来の別承認時）を撤回し、B-272 実API契約へ全面的に置換（owner `FuguChatAi`、`fugu-core-api` 依存追加、acquire/renew/release の条件、停止事象、検証 (a)(b)、`/fugu actionbar status` 所有者整合）。
- §8 テスト追加のアクションバーボ項目を実API契約と検証 (a)(b) へ更新。
- §9 確定値表のアクションバー行を v3 契約へ更新（最大30秒・4 tick・空文字消去なしは不変）。
- §10 `core/ActionBarLease.java` の役割を「`ActionBarOutbox.acquire/renew/release` による所有確認付きリース。最大30秒・4 tick・空文字なし・失敗時チャットのみ」へ更新。

## 2. B-272 から受け取った契約の要約

- B-272 アクションバー仲裁基盤は **CLOSED PASS・main 統合済み**（merge `c5158397`、docs `4146c12e`、2026-12-19）。既存13モジュール＋追加 `fugu-crafting` の全送信を移行し、直接 `sendActionBar` は `PaperActionBarService`＋Compat 4 の計5箇所のみ。任意依存4モジュールを除く通常モジュールは `ActionBarOutbox`（`fugu-core-api` の `dev.fugu.api.actionbar`）で正規 FuguCore サービスへ委譲する。B-270 は通常モジュールとして同経路を使う。
- 公開API（`dev.fugu.api.actionbar.ActionBarOutbox`、メインスレッド専用）:
  - `acquire(String owner, Player player, Component firstText, long ttlMs)` → `Optional<LeaseToken>`（初回非空送信が受理されたときのみトークン。空・空白のみは不可）
  - `renew(Player player, LeaseToken lease, Component text)` → `boolean`（接続・提供世代・トークン一致・期限内で非空送信が受理されたときのみ true。成功時は記憶 TTL で期限更新、最大15,000ms）
  - `release(Player player, LeaseToken lease)`（一致時のみ解除。空文字は送らない）
  - `status(Player player)`、`show(...)` 等。
  - TTL: 既定2,000ms・clamp 100..15,000ms。正規 FuguCore（`FuguCore` プラグインの正規提供世代・`ActionBarSessionResolver` 検証）が確認できない場合（未登録・旧版・異常・停止）は何も送らず失敗する（直接送信フォールバックなし・fail-closed）。
  - 管理コマンド `/fugu actionbar status [player]`（権限 `fugu.actionbar.status` 既定 OP）が所有者・リースID・残りms・なし/確認不可を返す。
- B-270 の owner 識別子は正規に **`FuguChatAi`** とする。
- 検証済み範囲の注意: B-272 ライブ `b272-actionbar-arbiter` 2回連続 PASS、実クライアント `b272-actionbar` 2回連続 PASS＋Visual QA PASS、独立パトロール全 PASS。ただし統合時に追加移行した6経路（cooking 2・potions 3・crafting 1）は実機未検証。Core 非配置では FuguRaid のみ実証され、他3互換境界は既存依存で不可だった。B-270 は通常モジュールとして `ActionBarOutbox` を使うため、正規サービス未確認時はチャットのみで fail-closed とし、検証 (b) で分けて確認する。

## 3. 未変更の確定仕様

以下は v3 でも変更していない（3文書とも従来どおり）:

- 同意UI=チャット内クリックボタン。同意有効期限90日・nonce300秒・`policy_hash` 単位・変更時再同意・送信直前/表示直前の再照合。
- 履歴保持365日・最大100ターン/200行・直近20＋関連5・`/ai clear` の1TX世代更新・旧世代拒否。
- ローカル全体上限500回・入力500万・出力50万トークン/日（予算台帳・予約・UNKNOWN_PENDING・再送なし）。個人上限50回/CD10秒/同時2・回答1200文字25行も不変。
- 要求台帳・履歴世代・単一直列DBの1TX原子確定・起動時復旧（再課金・再送なし）。
- 外部（Sarashina）は個人データも送る設計（既定OFF・管理者の版固定許可＋本人の項目別同意＋予算/単価設定時のみ、座標・名前・UUID・自由文・履歴・人格は送らない）。
- 秘密の扱い（承認済み専用環境変数のみ、保護パス・既存キーへ非接触、ログ・証跡へ本文や鍵を出さない）、本番・`pins.json`・人OP名・他レーン非接触等の保護ルール。
- アクションバーの確定値そのもの（最大30秒・4 tick間隔・空文字で消さない・完了表示も所有確認時のみ）は不変。v3 で変更したのは「所有確認の手段（B-272 仲裁基盤の実API契約）」と「サービス未確認時の扱い（チャットのみ・fail-closed）」の具体化のみ。

## 4. 実装時に必要な B-272 側追記

- **owner 一覧への追加**: B-272 の design §4.3 の owner 一覧に B-270 は未記載である。B-270 実装時に `FuguChatAi` を正規 owner 識別子として追加する承認・追記が必要（本改訂では「B-270 の owner は `FuguChatAi`」と明記した）。B-272 の公開API・生成世代・状態・コマンド自体は変更しない。

## 5. 要確認事項

- **`/ai status` による停止の解釈**: v3 は停止事象の一覧に「`/ai status` による停止」を含めて列挙した（指示どおり）。`/ai status` は通常読み取り系コマンドであるため、実装時に「status 実行そのもので進行中要求を止める」のか「status で停止中と確認された要求・構成世代では更新しない」のかを要確認とする。確定するまでは安全側（更新停止）を既定とする。
- **`acquire` 時の `ttlMs` の確定値**: v3 は B-272 の TTL（既定2,000ms・clamp 100..15,000ms）を前提に `ttlMs` をプレースホルダで記載した。B-270 が実際に渡す値（B-272 既定2,000ms を使うか等）は L0/L1 で固定する。いずれの場合も B-272 の clamp 内とし、絶対上限30秒は B-270 側の単調時計とは別に管理する（B-272 の renew 更新で30秒を超えない）。
- **単体テストでのフェイク境界**: `ActionBarOutbox` は静的APIであるため、`ActionBarLeaseTest` で実API契約を記録するフェイク境界をどう差し替えるか（`ActionBarLease` 内に注入可能な境界を持つか等）は L0/L1 で固定する。設計メモ §5 の要件（直接送信0・空パケット0・停止条件の確認）はその境界で満たす。
- **検証 (b)「旧版相当」の再現手順**: サービス未登録/利用不可の構成手順はスロット検証の設計時に確認する。契約上は、正規サービスが確認できない構成では通常モジュール経路でもチャットのみで fail-closed する（直接送信へ落ちない）。

## 6. 3文書の SHA-256（改訂 v3 時点）

- `docs/batches/B-270-CHAT-AI-ASSISTANT.md`: `2D68F12C36BEB1E0CCFC92EC1A4467F2080EFC5E7FB616E5844C9CE8D937634A`
- `docs/audits/2026-12-19-B-270-chat-ai-design.md`: `B8FDFDDD209D016BF8A3F342FC134F8C292BE622D1F2A125443A994DE6FC896F`
- `docs/audits/2026-12-19-B-270-chat-ai-additional-design.md`: `AF33228576D458F4D592DF75AFC58E7BC0E362FACA68AE2C62A880674AD8E689`

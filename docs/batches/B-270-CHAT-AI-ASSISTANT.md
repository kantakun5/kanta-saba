# B-270: チャット内 AI アシスタント（`/ai` `/a`・思考中表示・プレイヤーデータ参照・プレイヤー向け知識DB）

- **状態**: **改訂 v3（B-272 仲裁基盤統合反映）／着工・実接続保留（Dot 再監査提出）**。実装・実接続・本番は未実施。静的監査は外部API・実ブリッジ・本番・実行・Git変更を認可しない。実装・予約枠検証・実接続・公開／統合はそれぞれ対象版・条件の別承認が必要。モック検証は合成データだけ、本文や鍵を証跡に残さない。
- **作成日**: 2026-12-19
- **設計メモ**: [2026-12-19-B-270-chat-ai-design.md](../audits/2026-12-19-B-270-chat-ai-design.md)
- **追加設計メモ**: [2026-12-19-B-270-chat-ai-additional-design.md](../audits/2026-12-19-B-270-chat-ai-additional-design.md)（Dot 判定の追加要件を実装可能な契約へ落とし、ユーザー確定値を反映）
- **関連**: [B-272-ACTIONBAR-ARBITER.md](B-272-ACTIONBAR-ARBITER.md)（CLOSED PASS・main `c5158397`）。B-272 の正規仲裁基盤（`dev.fugu.api.actionbar.ActionBarOutbox`）を利用し、owner 識別子は `FuguChatAi`。
- **Dot 監査（初回）**: 受付ID `f653253197b04feb54eccd311e0d51f857879f75dfab8b61168233e93538d9b8`／判定「文書修正・独立再読済み／着工・実接続保留」／[判定票](../audits/2026-12-19-B-270-dot-audit.md)
- **改訂履歴（追加設計 v2）**: 2026-12-19、Dot 判定の追加要件（同意・要求台帳・履歴世代・予算台帳・アクションバー所有権・外部経路の分離）を [追加設計メモ](../audits/2026-12-19-B-270-chat-ai-additional-design.md) へ具体化し、ユーザー回答（同意UI=チャット内クリックボタン／同意90日・nonce300秒／履歴保持365日／ローカル全体上限500回・入力500万・出力50万トークン/日／外部は個人データも送る設計（既定OFF・別承認＋項目別同意）／アクションバーは期限付き30秒・空で消さない）を反映。Dot 再監査へ提出する。
- **改訂履歴（v3・B-272 統合反映）**: 2026-12-19、B-272 アクションバー仲裁基盤の CLOSED PASS・main 統合（`c5158397`）を受け、旧来のチャットのみ前提を `ActionBarOutbox` 利用契約（owner `FuguChatAi`・最大30秒・4 tick・空文字なし・fail-closed・直接送信なし）へ更新。変更点の一覧は [改訂メモ](../audits/2026-12-19-B-270-v3-revision-notes.md)。他の確定仕様（同意・予算・台帳・履歴・外部送信・秘密・保護）は変更しない。
- **対象モジュール**: 新設 `fugu-chat-ai`、`fugu-companion-fabric`（`src/clientBot` 検証シナリオのみ）、`distribution`（scripts・live-test シナリオ/overlays）、`settings.gradle.kts`、`docs/player/`（新設）、`docs/audits/`（記録）
- **保護（厳守）**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit/DB、`secrets/`・`*.secret`・`ai-worker/`、他レーンの計画書（B-260/B-257/B-251/B-245b/B-234b/B-266 等）、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`（作業ブランチでは編集しない）、既存モジュールの製品コードは一切触らない。検証ボットは `fugubot1`〜`fugubot3` のみ（人 OP 名・本番 DB 非接触）。
- **レーン**: 新規 worktree 隔離＋`fugu-coord.ps1 lane-register`（modules=`fugu-chat-ai,fugu-companion-fabric,distribution,docs`）。`fugu-companion-fabric` は B-260 レーンと重複するため、**`src/clientBot` 配下の新規ファイル 1 本と `real-client-test.ps1` の追記のみ**に限定する。
- **設計参照**: 基準 main `4146c12e`（2026-12-19、B-272 CLOSED 時点）。初回提出HEADは `af689019aede01bd3a97a23c59b3209eb103ca76`、追加版の受付時HEADは `aa7117356583955de8ac37e589e79946297adfe3`。着工時の基準取り込みは別作業。

---

## 1. ユーザー確定仕様（2026-12-19 質問ツール回答）

| 項目 | 確定内容 |
|---|---|
| 目的 | ゲーム内チャットから AI にサーバー仕様・遊び方を質問できる。プレイヤー依存の情報（次のクエスト、ハンターのレベルまであと何 XP 等）にも回答 |
| コマンド | `/ai` と `/a` の両方で反応（`aliases: [a]`）。質問は `/ai <質問文>` |
| AI 接続先 | 既定OFF。両プロバイダーの設定互換は保つが、管理者が経路と処理先・保持条件を確認するまでデータを取得・送信しない。localhostは非転送の証明にならない。外部送信は、管理者が接続先・モデル・認証・予算を版固定で許可し、本人が送信先・項目・保持・撤回方法を送信前に明示同意した場合のみ。許可がなければ質問を保留してdocsを案内。経路・処理先・項目が変われば再同意し、撤回・設定変更で旧要求を失効。暗黙の切替・転送・再試行なし。 |
| 進行表示 | **チャットは常に実施する**。アクションバーは任意の追加表示で、チャットを置き換えない。「受付 → 思考中 → 調査中 → 回答作成中 → 回答」の段階表示。アクションバーは B-272 仲裁基盤の `ActionBarOutbox` で所有（トークン）を取得できた場合のみ、スピナー風表示を最大30秒・4 tick 間隔で更新する。直接送信は持たず、サービス未確認時はチャットのみ（fail-closed） |
| 表示範囲 | 結果は同一ログインセッションの質問者本人のみ。処理先への送信や、サーバーのログまで非公開という意味ではない。 |
| 会話履歴 | 成功した会話ペアのみを SQLite に保存、本人ごと直近最大200行。直近20と古い履歴から関連最大5を使うのは許可された経路のみ。`/ai clear` は本人のローカル会話のみ。削除と履歴世代更新を同じDB直列処理の一つのTXにし、完了前に削除成功と返さない。旧世代の非同期保存・関連検索・表示は拒否。利用回数・人格とは別。WAL、バックアップ、モデル側の保持や複製が同時に消える保証はしない。アクセスを限定し、保存期間とバックアップ・WALの扱いは有効化前に設定・告知する。 |
| キャラ付け | プレイヤーが**自由文で設定**：`/ai persona <自由文>`（最大 200 文字・永続）／`/ai persona reset` で既定「フグAI（丁寧な案内役）」へ戻す。自分限定 |
| プレイヤーデータ | 機能として本人のゲームデータを参照可能。本人の情報を参照できる範囲と、モデルに送る範囲は別。対象本人・同一ログイン世代・質問主題を照合し、必要な項目だけ型付き許可リストで射影。本人以外・UUID・秘密・生ファイル・自由文アイテム名／本／Lore／NBTは送らない。外部は個人スナップショット、正確な座標、履歴・人格を初期状態では送らない。別承認・項目別同意があっても最小化し、生の位置や自由文メタデータは非送信。入力前に秘密を書かない旨を示し、通常のコマンド監査ログ等に残らない保証はしない。 |
| ハンターのレベル | **両方**：FuguCombat の戦闘職ハンター（ジョブ XP・SP）と Jobs Reborn の職業ハンター（レベル・現在 XP・次のレベルまでの残り XP） |
| 達成履歴 | **主要コンテンツ全部**：MC 進捗、Life 依頼の完了/受取履歴、釣り図鑑/料理図鑑/レイド/ハント実績など取得可能な範囲を統合 |
| クエスト | Life依頼は受理時の当日セット（東京02:00、正規3枠）が根拠。ACTIVEは進行可、COMPLETEDだけ受取案内、CLAIMEDは受取済み。CLAIMING／UNKNOWN_PENDING／QUARANTINEDまたはセット全体の隔離は案内のみで再受取を勧めない。未生成・欠損・不整合は「未確認」。日付を跨いだ旧スナップショットを当日扱いせず、再取得または当日案内を保留。会話履歴は事実根拠にしない。 |
| 知識DB | **一般プレイヤーが触れるドキュメント DB を新設**（`docs/player/*.md`）。ゲーム内 `/ai docs [番号|検索語]` で誰でも閲覧・検索でき、AI も同じ DB を検索して回答（AI 無効時も docs は閲覧可） |
| 利用制限 | CD10秒・日次50・全体同時2・全経路30秒・質問200文字。受理時に本人・要求ID・受理時の東京02:00日付・ログイン／履歴／構成世代を固定。個人1件・全体2件、保留予約も日次上限に加え、CDと30秒の全経路期限は単調時計で判定。メインスレッドでDB・通信を待たない。成功は同一IDの回答・履歴ペア・利用回数を単一直列DB処理の一つのTXで確定してから、同一セッションの本人にだけ表示。失敗・拒否・期限前取消は成功回数に加えず、受理済のCDは残る。終端を一回だけ確定し、通信枠は実際の通信終端まで維持。再起動後は確定済みと未確定を区別し、同じ要求は再課金・再送しない。DB確定後に切断・再起動した場合、未着の回答は本人の履歴として確認できるが再ログインへ自動転送しない。 |
| 回答長 | 標準 **最大 1,200 文字・25 行（履歴UIには別途総送信量の上限）** |
| 管理者コマンド | `/ai status`（稼働状態・利用状況）／`/ai reload`（設定・知識再読込）。権限 `fugu.chatai.admin`（既定 OP） |

---

## 2. ゴール / 非ゴール

### ゴール
1. 新設 Paper プラグイン `fugu-chat-ai`（`FuguChatAi.jar`）で `/ai` `/a` を提供し、OpenAI 互換 `/chat/completions` で AI 応答を取得・本人チャットへ表示する。
2. 「触っている感」のある段階表示（チャットは常に実施し、アクションバーは `ActionBarOutbox` の所有確認時（トークン保持時）のみスピナーを最大30秒・4 tick 間隔で更新。直接送信なし・fail-closed）を実装する。
3. 必要な本人データだけを読み取り専用で取得。本人の情報を参照できる範囲と、モデルに送る範囲は別。対象本人・同一ログイン世代・質問主題を照合し、必要な項目だけ型付き許可リストで射影。本人以外・UUID・秘密・生ファイル・自由文アイテム名／本／Lore／NBTは送らない。外部は個人スナップショット、正確な座標、履歴・人格を初期状態では送らない。別承認・項目別同意があっても最小化し、生の位置や自由文メタデータは非送信。入力前に秘密を書かない旨を示し、通常のコマンド監査ログ等に残らない保証はしない。
4. プレイヤー向けドキュメント DB `docs/player/`（18 本）を新設し、`/ai docs` 閲覧と AI 検索参照（関連抜粋をプロンプト注入）を実装する。
5. 永続会話履歴・人格設定・レート制限・利用回数・管理コマンド・失敗時フォールバックを実装する。
6. 受入は承認済み隔離モックを前提にし、実API・実データの検証とは分離。

### 非ゴール
- 通常チャット発言への自動反応（「@ai」等）・Discord 側での AI 応答・音声。
- 圧縮/ストリーミング表示・複数 AI の同時比較・会話要約の自動生成。
- プレイヤーによる知識 DB の編集/投稿・Web サイト（KantaLab/Platform 側）への公開反映。
- AI によるサーバー操作・コマンド実行・他プレイヤーのデータ参照・秘密情報参照。
- 既存モジュール（`fugu-life`/`fugu-rpg`/`fugu-combat` 等）の製品コード変更。
- 本番配備・`pins.json` 更新・`STATUS.md`/`NEXT-CONTEXT.md` 更新（merge 時）。

---

## 3. ロックした判断（このバッチで変えないこと・契約）

| 項目 | 固定内容 |
|---|---|
| モジュール | 新設 `fugu-chat-ai`、JAR `FuguChatAi.jar`。既存製品コードは対象外。配布準備スクリプトの編集は着工承認後に限定し、本番配置コマンドは実行しない。 |
| 設定既定 | 既定OFF。両プロバイダーの設定互換は保つが、管理者が経路と処理先・保持条件を確認するまでデータを取得・送信しない。localhostは非転送の証明にならない。外部送信は、管理者が接続先・モデル・認証・予算を版固定で許可し、本人が送信先・項目・保持・撤回方法を送信前に明示同意した場合のみ。許可がなければ質問を保留してdocsを案内。経路・処理先・項目が変われば再同意し、撤回・設定変更で旧要求を失効。暗黙の切替・転送・再試行なし。 |
| 接続 | OpenAI互換の指定経路のみ・Redirect.NEVER・非ストリーミング。成功50回／人は料金上限ではない。外部は全体の要求数・入力/出力トークン・費用の別上限を永続予約してから送信する。非 identity 応答を拒否し、応答バイト数を読取中に制限し、全messagesを上限に含める。自動再送なし。課金が不明な失敗・中断は照合まで枠を解放しない。上限または料金根拠がない・保存不能なら外部経路OFF。 |
| 秘密 | B-270用に承認された専用環境変数の参照のみ。保護パスや既存キーへアクセス・転用しない。鍵・質問・回答・データをログ・障害表示に出さない。 |
| コマンド | `/ai`＋`aliases: [a]`。予約語 `help/docs/persona/clear/consent/history/status/reload`。`/ai <自由文>` は質問。`help/docs/persona/clear/consent/history` と質問は `fugu.chatai.use`（既定 true）、`status/reload` は `fugu.chatai.admin`（既定 op）。docs/persona/clear/consent（確認・拒否・撤回のみ）/history/help は `enabled: false` でも動作 |
| 表示 | チャット進行・完了表示は**常に実施**する。アクションバーは追加の任意表示でありチャットを置き換えない。`fugu-chat-ai` は `fugu-core-api` の `ActionBarOutbox` のみを使用し、`Player#sendActionBar` 等の直接送信・生パケット・リフレクション送信を一切持たない。受理・進行開始時にメインスレッドで `ActionBarOutbox.acquire("FuguChatAi", player, <非空スピナーComponent>, ttlMs)` を試行し、トークンが空（未登録・正規サービス未確認・未受理・空/空白）ならアクションバーを使わずチャットのみ継続する（直接送信へ落ちない）。トークン保持時だけ **4 tick 間隔（最大4 tickに1回）・絶対上限30秒**（単調時計で B-270 側が別途管理。B-272 の renew 更新で30秒を超えない）で `renew` する。`renew` が false または非受理なら即座に更新停止・再取得・自動リトライせず、トークンを破棄/`release` 試行してチャットのみ継続する。30秒上限到達時は `release`（空文字は送らない＝自然フェード）し、それ以上 renew しない。完了表示も同一トークンの `renew` が true のときのみ。完了/失敗/取消/切断（PlayerQuit・表示時点のオンライン/世代不一致）/`/ai clear`・同意撤回・`/ai reload`・`/ai status` による停止・プラグイン disable では更新を止め、保持トークンがあれば `release` を試みる（空送信なし・再取得なし）。他機能のアクションバーを空文字で消さない。 |
| 履歴 | 成功ペアを同じTXで追加、本人の実行数順位で最大100ターン。直近20行と重複しない古い履歴から関連最大5。`/ai clear` は本人のローカル会話のみ。削除と履歴世代更新を同じDB直列処理の一つのTXにし、完了前に削除成功と返さない。旧世代の非同期保存・関連検索・表示は拒否。利用回数・人格とは別。WAL、バックアップ、モデル側の保持や複製が同時に消える保証はしない。アクセスを限定し、保存期間とバックアップ・WALの扱いは有効化前に設定・告知する。 |
| 利用回数 | 受理時に本人・要求ID・受理時の東京02:00日付・ログイン／履歴／構成世代を固定。個人1件・全体2件、保留予約も日次上限に加え、CDと30秒の全経路期限は単調時計で判定。メインスレッドでDB・通信を待たない。成功は同一IDの回答・履歴ペア・利用回数を単一直列DB処理の一つのTXで確定してから、同一セッションの本人にだけ表示。失敗・拒否・期限前取消は成功回数に加えず、受理済のCDは残る。終端を一回だけ確定し、通信枠は実際の通信終端まで維持。再起動後は確定済みと未確定を区別し、同じ要求は再課金・再送しない。DB確定後に切断・再起動した場合、未着の回答は本人の履歴として確認できるが再ログインへ自動転送しない。 |
| データ収集 | 本人の必要項目のみ。アダプタは参照専用、未対応・時点不一致は案内不能。DB/YAMLを変更、移動、複製しない。 |
| プロンプト | 安全ルールは補助であり、データ許可・外部送信・権限の判断はアプリで先に実施。許可済みの値だけを型付きで渡す。回答は実行不能なプレーンテキスト、1200文字25行上限。 |
| 知識DB | `docs/player/` の承認済み公開ガイドを同梱。外部ディレクトリは既定未使用、承認範囲・リンクなし・サイズ上限・内容を照合し、不正変更は旧承認版または空に倒す。 |
| ハンター | CombatハンターのジョブXP/SPとJobsハンターのレベル/次までの残りを分離。保存データは時点表示。未導入・最大・欠損時の残りを0と断定しない。 |
| クエスト | Life依頼は受理時の当日セット（東京02:00、正規3枠）が根拠。ACTIVEは進行可、COMPLETEDだけ受取案内、CLAIMEDは受取済み。CLAIMING／UNKNOWN_PENDING／QUARANTINEDまたはセット全体の隔離は案内のみで再受取を勧めない。未生成・欠損・不整合は「未確認」。日付を跨いだ旧スナップショットを当日扱いせず、再取得または当日案内を保留。会話履歴は事実根拠にしない。 |
| 保護 | 本番・`pins.json`・秘密・人 OP 名・他レーン計画書は非接触。`fugu-companion-fabric` 変更は `src/clientBot` 新規シナリオ 1 本のみ。検証は予約キュー＋検証スロット＋終了後 SHA-256 完全復元 |

---

## 4. 実装設計（詳細は設計メモ §3〜§5）

追加設計メモ §0・§1–7を、同意・送信・個人情報・台帳・履歴・表示・承認の実装契約とする。既存記述と齟齬があれば安全側で機能を停止し、独立再読した同版3文書に揃うまで着工しない。

- 新設ファイル・クラス構成・SQL スキーマ・config キー・プロンプト構成・データ取得元・テスト群・検証計画は [設計メモ](../audits/2026-12-19-B-270-chat-ai-design.md) を正本とする。
- 主要クラス: `FuguChatAiPlugin`、`ChatAiConfig`、`ChatAiCommand`/`ChatAiCommandParser`、`ChatAiService`、`ChatAiClient`、`ChatRateLimiter`、`ProgressNotifier`、`core/ActionBarLease`（`ActionBarOutbox.acquire/renew/release` の所有確認付きラッパ）、`AnswerFormatter`、`ChatJson`、`store/ChatAiDatabase`、`prompt/ChatPromptBuilder`、`knowledge/KnowledgeBase`、`data/PlayerDataCollector` 以下の読み取りアダプタ群。
- 進行表示は同じ接続と要求の世代だけに送信。段階時間は表示間隔であり処理を止めない。短い応答では途中を省略。チャット進行・完了表示は常に実施し、アクションバーは任意の追加表示として `ActionBarOutbox` のみで更新する（直接送信・生パケット・リフレクションなし）。受理・進行開始時に owner `FuguChatAi` で `acquire` を試行し、トークン保持時だけ最大30秒・4 tick 間隔で `renew`、30秒到達・所有喪失（`renew` false）・完了/失敗/取消/切断/`/ai clear`・同意撤回・`/ai reload`・`/ai status` による停止・disable では更新停止して `release` 試行（空送信なし・再取得/リトライなし）。完了表示は同一トークンの `renew` が true のときのみ。正規サービス未確認（未登録・旧版・異常・停止）では何も送らずチャットのみ（fail-closed）。契約の詳細は追加設計メモ §5・§8・§10。
- テストは設計メモ §5 の一覧（設定/コマンド/レート/クライアント/整形/DB/知識/プロンプト/各データリーダー/スナップショット/サービス統合）。

---

## 5. 手順 / レーン分割（ファイル非重複・2 段階）

1. **準備**: `fugu-coord.ps1 status` → `check-main-clean` 確認。新規 worktree＋ブランチ `feat/b270-chat-ai` 作成＋`lane-register -Modules fugu-chat-ai,fugu-companion-fabric,distribution,docs`。
2. **L0 骨格（実装係 1 体・`ember-max`）**: `settings.gradle.kts` 追記、`fugu-chat-ai/build.gradle.kts`、`plugin.yml`、`config.yml`、全クラスの公開インターフェース雛形、`FuguChatAiPlugin` 最小配線。`.\gradlew.bat :fugu-chat-ai:compileJava :fugu-chat-ai:processResources --no-daemon` が通る状態で終了。
3. **L1〜L5 並列実装（各 `ember-max`・所有ファイルは設計メモ §6 のとおり）**:
   - L1 本体（コマンド・サービス・クライアント・レート・整形・段階表示＋テスト）
   - L2 永続・知識・プロンプト（DB・KnowledgeBase・PromptBuilder＋テスト）
   - L3 データ収集アダプタ群（Life/Combat/Jobs/Rpg/Fishing/Cooking/Raid/Hunt/PlayerUx/Advancement/Inventory＋テスト）
   - L4 `docs/player/*.md` 18 本＋README（現行コード/設定から裏取り。数値・コマンド名の正確性重視）
   - L5 配線・検証（`stage-prod-26.2.ps1` 追記、`live-test/scenarios/b270-chat-ai.mjs`、overlays、`ChatAiUiBotScenario`、`real-client-test.ps1` 追記）
   - 実装者の自己検証は参考。承認後の合成データ検証と独立判定を分離。
4. **統合テスト**: `.\gradlew.bat :fugu-chat-ai:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon` → ログを `docs/audits/2026-12-19-B-270-unit-test.log` に保存。JAR 同梱物・`plugin.yml` を `jar tf` で確認。
5. **独立パトロール 4 体並列**（`ember-patrol`×3＋Savant×1・観点 A〜D は設計メモ §7.2）→ P0/P1 修正 → 再パトロール全員 `P0=0/P1=0`。
6. **2-Bot ライブ検証** `b270-chat-ai`（設計メモ §7.3・`slot-2` 優先・予約キュー・overlay でモック LLM `127.0.0.1:28999` 使用・2 回連続 PASS・スロット SHA-256 完全復元）。
7. **実クライアント検証** `chat-ai-ui -RequireCompanion`（設計メモ §7.4・2 回連続 PASS・合成内容のチャット段階を証跡保存）。アクションバーは (a) 仲裁サービス有効構成（正規 FuguCore サービス確認可）で、進行中のみ 4 tick 更新・最大30秒・完了表示は所有時のみ・所有喪失/世代不一致/利用不可/期限/切断/clear/撤回/reload/停止で更新停止・`release`・空パケット0・`/fugu actionbar status` の所有者 `FuguChatAi` と整合すること、(b) 仲裁サービス未登録/利用不可/旧版相当の構成でチャットのみ・直接送信0（fail-closed）を分けて確認する。`fuguErrors=0`・独立 Visual QA PASS。
8. **記録・完了**: 証跡は合成データの検証範囲・対象版・未確認点を記録。実装CLOSED／main統合は責任者が別判断。

---

## 6. 完了条件

- [ ] L0〜L5 全レーン実装完了（所有ファイル外の変更なし、既存モジュール製品コード変更なし）
- [ ] `:fugu-chat-ai:test --rerun-tasks --no-daemon` 全 PASS、`:fugu-companion-fabric:test` / `:compileClientBotJava` PASS、結果をファイル保存
- [ ] `FuguChatAi.jar` に `plugin.yml`・`config.yml`・`knowledge/*.md`（18 本）・必要クラスが同梱、`BOT_HITS=0`
- [ ] 独立パトロール 4 体（ember×3＋Savant×1）＋再パトロール全員 `P0=0/P1=0`（`docs/audits/2026-12-19-B-270-patrol-*.md`）
- [ ] 2-Bot ライブ `b270-chat-ai` 2 回連続 PASS（`fuguOrViaErrorCount=0`・検証後 `slot-2` SHA-256 完全復元）
- [ ] 実クライアント OpenGL `chat-ai-ui -RequireCompanion` 2 回連続 PASS（`fuguErrors=0`・Companion ゲート検証・スクリーンショット証跡保存）
- [ ] 独立 Visual QA PASS（P0=0/P1=0）
- [ ] 検証記録と対象版の独立確認を保存。CLOSEDやGit統合は別承認。
- [ ] 追加設計メモ §8 の必須テスト（同意・要求台帳・履歴世代・予算・送信項目・アクションバー・知識DB外部dir）全 PASS
- [ ] アクションバー契約（`ActionBarOutbox`・owner `FuguChatAi`・直接送信0）の検証: (a) サービス有効構成で所有時のみ進捗更新・完了表示、4 tick 間隔・絶対上限30秒、所有喪失（renew false）/世代不一致・利用不可・期限到達・切断・`clear`・同意撤回・`reload`・停止で更新停止・`release` 試行・空パケット0・`/fugu actionbar status` の所有者 `FuguChatAi` と整合、(b) サービス未登録/利用不可/旧版相当ではチャットのみ・直接送信0（fail-closed）
- [ ] 合成モックのライブ検証で同意/撤回・再同意・clear競合・切断/再接続/reload・予算/上限・02:00跨ぎ・外部経路の既定送信項目制限を確認
- [ ] 本番・`pins.json`・秘密・人 OP 名・他レーン計画書 未接触

---

## 7. 追加設計（Dot 判定の追加要件・確定 2026-12-19）

詳細契約は [追加設計メモ](../audits/2026-12-19-B-270-chat-ai-additional-design.md) を正本とする。主要点:

### 7.1 同意（チャット内クリックボタン）
- 同意は送信ポリシー単位（`policy_hash`＝provider/scope/destination/model/送信項目/保持条件/ポリシー版/文面版）。同意有効期限 **90 日**、同意ボタン nonce **300 秒**。
- `/ai <質問>` で有効同意が無ければ**データ取得・送信を一切行わず**、本人だけに送信先・モデル・項目・保持・撤回方法＋`[同意する]/[拒否]/[撤回]/[同意を確認]` ボタンを表示（`ClickEvent` は本人実行コマンド `/ai consent grant|deny <nonce>`・`/ai consent revoke`）。
- 同意後の質問自動再送はしない。経路・送信先・モデル・項目・保持条件・ポリシー版の変更で再同意。送信直前・表示直前に再照合し、撤回・変更で旧要求を失効。
- 追加コマンド: `/ai consent [grant|deny|revoke]`、`/ai history [件数]`（確定済みローカル履歴の表示・モデル送信なし・回数非消費）。

### 7.2 送信項目の分離
- `local_verified`（`local.allow-verified-local: true`・既定 false）: 同意済みなら型付き許可リストの本人データ・直近履歴20行＋関連5・人格を送信。
- `external`（`sarashina.external-enabled: false` 既定）: 既定OFFでは送信なし。経路の承認と基本同意を得た場合だけ質問文＋公開知識DB。**個人データも送る設計**（`sarashina.personal-data: false` 既定・別承認＋項目別同意＋予算/単価設定時のみ型付き最小項目）。外部へ履歴・人格・正確な座標/名前/UUID・アイテム等の自由文/NBTは自動送信しない。質問本文自体に入力した情報は別扱い。
- プレイヤーデータは型付き許可リストで射影（所持金・生活職・受理時当日のLife依頼3枠・戦闘職/Jobsハンター・Jobs・RPG集計・MC進捗数・図鑑/レイド/ハント集計・Material名＋数量集計）。名前・UUID・座標・自由文・NBT・Lore・本は送らない。Life依頼は受理時当日セットの正規状態（ACTIVE=進行可／COMPLETED=受取案内のみ／CLAIMED=受取済み／CLAIMING・UNKNOWN_PENDING・QUARANTINED・隔離=案内のみ／未確認=断定しない）。

### 7.3 要求台帳・履歴世代・原子確定
- 追加テーブル: `chat_requests`, `chat_history_state`, `chat_consents`, `chat_budget_ledger`, `chat_budget_reservations`（`chat_messages` に `request_id`＋UNIQUE）。
- 受理時に `request_id`・`day_key`（東京02:00受理日固定）・`login_generation`・`history_generation`・`config_generation` を固定。
- 永続予算予約後も、世代・同意・経路・期限を送出受付の不可逆な境界で取消と直列に再確認する。
- 成功は単一直列 DB の **1 TX** で 要求COMMITTED・保存ONの場合の履歴ペア追加・100ターン剪定・利用回数+1を確定。予算の実値確定は検証できる場合のみ、他は保全する→TX成功後に同一ログイン世代の本人へ表示。失敗/取消は履歴・成功回数なし、予算は確定的失敗のみ RELEASED、不明は UNKNOWN_PENDING で解放せず再送なし。
- `/ai clear` は 1 TX で全削除＋`history_generation+1`、完了後に通知。旧世代の保存・検索・表示を拒否。起動時復旧で未送出の立証済み受付だけ取消、送出有無不明のSENTと予約は保留（再課金・再送なし）。
- 切断後は自動転送せず、保存ONで切断前に確定した回答だけ `/ai history` で本人が確認。履歴保持 **365 日**・最大100ターン/200行。

### 7.4 予算台帳
- `budget.enabled: false` 既定。ローカル全体上限 **500 リクエスト/日・入力 500 万トークン/日・出力 50 万トークン/日**。外部は `max-cost-micros-per-day > 0`・入出力単価 > 0 が必須（未設定なら外部 OFF）。
- 応答は `Accept-Encoding: identity`・非 identity 拒否・64 KiB 上限で読み取り。請求仕様で検証できた実値だけ確定し、予約超過・欠落・課金不明は予約を解放しない。

### 7.5 アクションバー所有権（B-272 仲裁基盤・v3）
- B-272（CLOSED PASS・main `c5158397`）の `ActionBarOutbox`（`fugu-core-api` の `dev.fugu.api.actionbar`）のみを使用する。owner 識別子は **`FuguChatAi`**。`Player#sendActionBar` 等の直接送信・生パケット・リフレクション送信は一切持たない（`fugu-core-api` は `compileOnly(project(":fugu-core-api"))`＋テスト用 `testImplementation(project(":fugu-core-api"))`）。
- チャット進行・完了表示は常に実施し、アクションバーは追加の任意表示とする。受理・進行開始時（メインスレッド）に `ActionBarOutbox.acquire("FuguChatAi", player, <非空スピナーComponent>, ttlMs)` を試行する。トークンが空（未登録・正規サービス未確認・未受理・空/空白）なら使わずチャットのみとし、例外・未登録でも直接送信へ落ちない（fail-closed）。トークン保持時のみ、**4 tick 間隔（最大4 tickに1回）・絶対上限30秒**（単調時計で B-270 側で別途管理し、B-272 の renew 更新で30秒を超えない）で `ActionBarOutbox.renew(player, token, <非空スピナーComponent>)` を呼ぶ。
- `renew` が false（接続・提供世代・トークン不一致・期限・利用不可）または非受理なら、即座に更新停止し再取得・自動リトライしない（チャットのみ継続）。トークンは破棄/`release` 試行する。30秒上限到達時はそれ以上 renew せず `ActionBarOutbox.release(player, token)`（空文字は送らない＝自然フェード）する。
- 完了表示（成功/失敗/タイムアウトの短い完了メッセージ）は、同一トークンで `renew(player, token, <完了Component>)` が true のときのみ送る扱いとし、false/上限超過では送らない。完了/失敗/取消/切断（PlayerQuit・表示時点でオンライン/世代不一致）/`/ai clear`・同意撤回・`/ai reload`・`/ai status` による停止・プラグイン disable では更新を止め、保持トークンがあれば `release` を試みる（空送信なし・再取得なし）。文言は既存の非ネオン設計（`GRAY` 等）に従う短文・非空のみとし、他機能のアクションバーを空文字で消さない。所有が不確実ならチャットのみ。
- 検証は (a) サービス有効構成と (b) サービス未登録/利用不可/旧版相当構成を分けて確認する（§5 手順7・§6）。

### 7.6 知識 DB 外部ディレクトリ
- 既定は jar 同梱 `knowledge/*.md`。`knowledge.dir` 指定時も外部ディレクトリとは別に承認固定した manifest・公開可否・同じバイトを照合、欠損/不一致/リンク/サイズ超過は同梱版へフォールバック。`knowledge.allow-external-dir: false` 既定。

---

## 8. 実装チャットへの依頼文

（対象版への着工・対象検証の明示承認後にのみ使用）

> `docs/batches/B-270-CHAT-AI-ASSISTANT.md` 、`docs/audits/2026-12-19-B-270-chat-ai-design.md` と `docs/audits/2026-12-19-B-270-chat-ai-additional-design.md` の承認済み同版3本を熟読し、まず L0 骨格を 1 体で作成してビルドを通してください。その後 L1〜L5 をファイル非重複で並列実装してください。所有ファイル以外は編集禁止、既存モジュールの製品コード変更禁止、本番・`pins.json`・秘密・人 OP 名は非接触です。実装担当は自己検証を完了扱いにせず、単体テスト結果・未確認点をファイルに書き出して報告してください。

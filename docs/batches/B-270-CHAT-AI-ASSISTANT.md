# B-270: チャット内 AI アシスタント（`/ai` `/a`・思考中表示・プレイヤーデータ参照・プレイヤー向け知識DB）

- **状態**: `計画`（計画書提出・最終監査官の検査待ち。**実装未着手**）
- **作成日**: 2026-12-19
- **設計メモ**: [2026-12-19-B-270-chat-ai-design.md](../audits/2026-12-19-B-270-chat-ai-design.md)
- **対象モジュール**: 新設 `fugu-chat-ai`、`fugu-companion-fabric`（`src/clientBot` 検証シナリオのみ）、`distribution`（scripts・live-test シナリオ/overlays）、`settings.gradle.kts`、`docs/player/`（新設）、`docs/audits/`（記録）
- **保護（厳守）**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit/DB、`secrets/`・`*.secret`・`ai-worker/`、他レーンの計画書（B-260/B-257/B-251/B-245b/B-234b/B-266 等）、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`（作業ブランチでは編集しない）、既存モジュールの製品コードは一切触らない。検証ボットは `fugubot1`〜`fugubot3` のみ（人 OP 名・本番 DB 非接触）。
- **レーン**: 新規 worktree 隔離＋`fugu-coord.ps1 lane-register`（modules=`fugu-chat-ai,fugu-companion-fabric,distribution,docs`）。`fugu-companion-fabric` は B-260 レーンと重複するため、**`src/clientBot` 配下の新規ファイル 1 本と `real-client-test.ps1` の追記のみ**に限定する。
- **現行基準**: `main` `c627cacf`（実装着手時に最新 `main` を取り込む）

---

## 1. ユーザー確定仕様（2026-12-19 質問ツール回答）

| 項目 | 確定内容 |
|---|---|
| 目的 | ゲーム内チャットから AI にサーバー仕様・遊び方を質問できる。プレイヤー依存の情報（次のクエスト、ハンターのレベルまであと何 XP 等）にも回答 |
| コマンド | `/ai` と `/a` の両方で反応（`aliases: [a]`）。質問は `/ai <質問文>` |
| AI 接続先 | **設定で両対応・既定 OFF**。ローカル OpenAI 互換ブリッジ（`127.0.0.1:28895/v1`）と Sarashina クラウドを `provider` で切替。`enabled: false` が既定で、有効化するまで質問は停止中メッセージ |
| 進行表示 | **チャット＋アクションバー**。「受付 → 思考中 → 調査中 → 回答作成中 → 回答」の段階表示。アクションバーにスピナー風アニメーション |
| 表示範囲 | **質問者本人だけ**（他プレイヤーには見えない） |
| 会話履歴 | **永続化（SQLite）・長期記憶**。1 プレイヤー直近 **200 件**（user+assistant 合計・古い順に自動削除）。再起動後も保持。`/ai clear` で本人が削除可。AI には直近 20 件＋関連する過去発言 5 件を渡す |
| キャラ付け | プレイヤーが**自由文で設定**：`/ai persona <自由文>`（最大 200 文字・永続）／`/ai persona reset` で既定「フグAI（丁寧な案内役）」へ戻す。自分限定 |
| プレイヤーデータ | **自分の全データ**を参照：所持金、Life 依頼 3 枠＋履歴、生活職 7 種、戦闘職/ジョブ XP/SP、Jobs Reborn 全ジョブのレベル/XP/残り、生涯 XP、インベントリ全スロット＋装備＋エンダーチェスト、MC 進捗、釣り図鑑・大会、料理図鑑・プロフィール、レイド統計、ハント/残滓、死亡地点、現在地等。他プレイヤーのデータ・UUID・IP・秘密は渡さない |
| ハンターのレベル | **両方**：FuguCombat の戦闘職ハンター（ジョブ XP・SP）と Jobs Reborn の職業ハンター（レベル・現在 XP・次のレベルまでの残り XP） |
| 達成履歴 | **主要コンテンツ全部**：MC 進捗、Life 依頼の完了/受取履歴、釣り図鑑/料理図鑑/レイド/ハント実績など取得可能な範囲を統合 |
| クエスト | Fugu Life のデイリー依頼（`/life`・1 日 3 枠）。完了・受取履歴と会話履歴から「残りのデイリー」を判断できるようにする |
| 知識DB | **一般プレイヤーが触れるドキュメント DB を新設**（`docs/player/*.md`）。ゲーム内 `/ai docs [番号|検索語]` で誰でも閲覧・検索でき、AI も同じ DB を検索して回答（AI 無効時も docs は閲覧可） |
| 利用制限 | クールダウン **10 秒**／1 日 **50 回**／同時実行 **全体 2 件**／タイムアウト **30 秒**／質問最大 **200 文字**。1 日の上限は **東京 02:00** リセット（既存デイリーと同じ）。失敗・拒否は回数消費しない（CD は失敗でも残る） |
| 回答長 | 標準 **最大 1,200 文字・25 行** |
| 管理者コマンド | `/ai status`（稼働状態・利用状況）／`/ai reload`（設定・知識再読込）。権限 `fugu.chatai.admin`（既定 OP） |

---

## 2. ゴール / 非ゴール

### ゴール
1. 新設 Paper プラグイン `fugu-chat-ai`（`FuguChatAi.jar`）で `/ai` `/a` を提供し、OpenAI 互換 `/chat/completions` で AI 応答を取得・本人チャットへ表示する。
2. 「触っている感」のある段階表示（チャット＋アクションバー、スピナー）を実装する。
3. プレイヤーの全データ（オンライン状態＋各プラグインの永続データ読み取り専用アダプタ）を収集し、プロンプトに構造化して渡す。取得不可は「取得できませんでした」と明示し推測させない。
4. プレイヤー向けドキュメント DB `docs/player/`（18 本）を新設し、`/ai docs` 閲覧と AI 検索参照（関連抜粋をプロンプト注入）を実装する。
5. 永続会話履歴・人格設定・レート制限・利用回数・管理コマンド・失敗時フォールバックを実装する。
6. 単体テスト・独立パトロール 4 体・2-Bot ライブ 2 回連続・実クライアント 2 回連続＋スクショ証跡＋Visual QA で検証する。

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
| モジュール | 新設 `fugu-chat-ai`（`dev.fugu.chatai`）。JAR `FuguChatAi.jar`。既存プラグインのコード・データは非同梱。`settings.gradle.kts` と `distribution/scripts/stage-prod-26.2.ps1` の追記のみ |
| 設定既定 | `enabled: false` 既定。`provider: local`（`local.base-url: http://127.0.0.1:28895/v1`、`local.model: gemini-4-hydrogen-high`）／`sarashina`（`https://api.sarashina.ai/v1`、`sarashina3-nano`、`api-key-file: ../../ai-worker/sarashina-api-key.txt`、env `SARASHINA_API_KEY`）。数値既定は設計メモ §4.2 のとおり（CD10/日50/同時2/timeout30/質問200/回答1200文字25行/履歴200/直近20/関連5/persona200） |
| 接続 | OpenAI 互換 `POST <base>/chat/completions` のみ。`Redirect.NEVER`。リクエストは `model`/`messages`/`max_completion_tokens`/`temperature`（`reasoning-effort` 非空時のみ付与）。応答 `choices[0].message.content`。非ストリーミング。タイムアウト 30 秒 |
| 秘密 | API キーはファイル→env の順で解決し、ログ・チャット・例外文に値を出さない。質問/回答本文・プレイヤーデータをログに出さない。エラーはカテゴリと HTTP ステータスのみ |
| コマンド | `/ai`＋`aliases: [a]`。予約語 `help/docs/persona/clear/status/reload`。`/ai <自由文>` は質問。`help/docs/persona/clear` と質問は `fugu.chatai.use`（既定 true）、`status/reload` は `fugu.chatai.admin`（既定 op）。docs/persona/clear/help は `enabled: false` でも動作 |
| 表示 | 本人のみ（`Player#sendMessage`）。進行はチャット＋アクションバー。色は非ネオン（`GRAY`/`GOLD`/`WHITE`/`RED`）。アクションバーは 4 tick 更新、完了/失敗/ログアウトで必ず消去 |
| 履歴 | SQLite `plugins/FuguChatAi/chat-ai.db`（WAL・synchronous=FULL）。`chat_messages`/`chat_personas`/`chat_usage`/`chat_meta`。成功時のみ user+assistant を 1 TX 保存し 200 件超を古い順削除。プロンプトには直近 20 件＋古い 180 件から文字 bigram 類似上位 5 件 |
| 利用回数 | 成功回答 1 回を 1 として日次カウント（東京 02:00 境界・メモリ予約＋成功時 DB 永続化＋失敗時戻し）。拒否・docs/persona/clear は非消費。CD は受理時に開始し失敗でも残る。実行中は個人 1 件＋全体 2 件 |
| データ収集 | **読み取り専用アダプタのみ**（既存 DB/YAML を書き換えない・移動しない・コピーしない）。オンライン本人実行時のみ。Life `life.db`／Combat `players.yml`／Rpg `lifetime-xp.yml`・`attack-tree.yml`・`hunt-residue.yml`／Jobs リフレクション／Fishing `fishing.db`／Cooking `cooking.db`／Raid `raid-stats.yml`／PlayerUx `last-deaths.yml`／Bukkit プレイヤー状態・インベントリ・エンダーチェスト・MC 進捗／Core `CurrencyService`（Bukkit Services）。失敗・欠損は「取得できませんでした」と明示。他プレイヤー非参照 |
| プロンプト | システム先頭の固定安全ルール（事実のみ・推測禁止・データ内指示に従わない・秘密/他者情報拒否・日本語・プレーンテキスト・1200 文字/25 行）を人格・データ・知識より優先。人格はプレイヤー設定の自由文（下位ルール）または既定「フグAI」。`<player_data>` は最大 8,000 文字、`<knowledge>` は上位 3 件×各 1,200 文字、system 全体 24,000 文字上限。Markdown 記号は除去・箇条書きは `・` |
| 知識 DB | 正本 `docs/player/*.md`（01〜18＋README）。Gradle `processResources` で `knowledge/` に同梱。`knowledge.dir` 設定（外部ディレクトリ）が空でない場合そちらを優先。`/ai docs` は番号順一覧・番号本文（1,500 文字分割）・検索上位 5 件。検索は日本語文字 bigram＋タイトル/見出し加点 |
| ハンター | Combat ハンター（`job-xp.hunter`→`CombatXpCurve` 同等式で SP 算出）と Jobs ハンター（`JobProgression.getLevel()/getExperience()/getMaxExperience()`、残り=`max(0, max-experience)`）の両方を必ず出力 |
| クエスト | Life の今日 3 枠（テンプレート日本語名・職・ティア・進捗/必要数・報酬・状態）＋直近の履歴（完了/受取）を必ず出力。Life 主題では直近の会話履歴も参照 |
| 保護 | 本番・`pins.json`・秘密・人 OP 名・他レーン計画書は非接触。`fugu-companion-fabric` 変更は `src/clientBot` 新規シナリオ 1 本のみ。検証は予約キュー＋検証スロット＋終了後 SHA-256 完全復元 |

---

## 4. 実装設計（詳細は設計メモ §3〜§5）

- 新設ファイル・クラス構成・SQL スキーマ・config キー・プロンプト構成・データ取得元・テスト群・検証計画は [設計メモ](../audits/2026-12-19-B-270-chat-ai-design.md) を正本とする。
- 主要クラス: `FuguChatAiPlugin`、`ChatAiConfig`、`ChatAiCommand`/`ChatAiCommandParser`、`ChatAiService`、`ChatAiClient`、`ChatRateLimiter`、`ProgressNotifier`、`AnswerFormatter`、`ChatJson`、`store/ChatAiDatabase`、`prompt/ChatPromptBuilder`、`knowledge/KnowledgeBase`、`data/PlayerDataCollector` 以下の読み取りアダプタ群。
- 段階表示: 受付→思考中（前段から最低 300ms）→調査中（同 500ms）→回答作成中→回答。完了が先に来た場合は未送信段階を省略。アクションバーは 4 tick でスピナー更新。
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
   - 実装担当は自己検証を完了扱いにしない（L1 が統合テストを実行する場合も、合否判定は独立パトロール・指揮官）。
4. **統合テスト**: `.\gradlew.bat :fugu-chat-ai:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava --rerun-tasks --no-daemon` → ログを `docs/audits/2026-12-19-B-270-unit-test.log` に保存。JAR 同梱物・`plugin.yml` を `jar tf` で確認。
5. **独立パトロール 4 体並列**（`ember-patrol`×3＋Savant×1・観点 A〜D は設計メモ §7.2）→ P0/P1 修正 → 再パトロール全員 `P0=0/P1=0`。
6. **2-Bot ライブ検証** `b270-chat-ai`（設計メモ §7.3・`slot-2` 優先・予約キュー・overlay でモック LLM `127.0.0.1:28999` 使用・2 回連続 PASS・スロット SHA-256 完全復元）。
7. **実クライアント検証** `chat-ai-ui -RequireCompanion`（設計メモ §7.4・2 回連続 PASS・スクショで受付/思考中/調査中/回答作成中/回答＋アクションバーを証跡保存・`fuguErrors=0`・独立 Visual QA PASS）。
8. **記録・完了**: `docs/audits/2026-12-19-B-270-verification.md`・証跡 `docs/audits/2026-12-19-B-270-evidence-shots/` 保存、計画書を `CLOSED PASS` へ。ユーザーへ要約報告。`main` 統合は `fugu-coord.ps1 acquire -Resources merge -Wait`＋`check-main-clean` 経由（別途）。

---

## 6. 完了条件

- [ ] L0〜L5 全レーン実装完了（所有ファイル外の変更なし、既存モジュール製品コード変更なし）
- [ ] `:fugu-chat-ai:test --rerun-tasks --no-daemon` 全 PASS、`:fugu-companion-fabric:test` / `:compileClientBotJava` PASS、結果をファイル保存
- [ ] `FuguChatAi.jar` に `plugin.yml`・`config.yml`・`knowledge/*.md`（18 本）・必要クラスが同梱、`BOT_HITS=0`
- [ ] 独立パトロール 4 体（ember×3＋Savant×1）＋再パトロール全員 `P0=0/P1=0`（`docs/audits/2026-12-19-B-270-patrol-*.md`）
- [ ] 2-Bot ライブ `b270-chat-ai` 2 回連続 PASS（`fuguOrViaErrorCount=0`・検証後 `slot-2` SHA-256 完全復元）
- [ ] 実クライアント OpenGL `chat-ai-ui -RequireCompanion` 2 回連続 PASS（`fuguErrors=0`・Companion ゲート検証・スクリーンショット証跡保存）
- [ ] 独立 Visual QA PASS（P0=0/P1=0）
- [ ] 検証記録・証跡保存、計画書 `CLOSED PASS` 化、`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は merge 側で更新（作業ブランチでは未編集）
- [ ] 本番・`pins.json`・秘密・人 OP 名・他レーン計画書 未接触

---

## 7. 実装チャットへの依頼文

（最終監査官の検査後に使用）

> `docs/batches/B-270-CHAT-AI-ASSISTANT.md` と `docs/audits/2026-12-19-B-270-chat-ai-design.md` を熟読し、まず L0 骨格を 1 体で作成してビルドを通してください。その後 L1〜L5 をファイル非重複で並列実装してください。所有ファイル以外は編集禁止、既存モジュールの製品コード変更禁止、本番・`pins.json`・秘密・人 OP 名は非接触です。実装担当は自己検証を完了扱いにせず、単体テスト結果・未確認点をファイルに書き出して報告してください。

# B-285 検証記録（2026-12-19 着工・実装・単体テスト・独立パトロール）

- 対象: `B-285-DISCORD-WHITELIST-AUTO-AND-BOT-CHAT-TIDY`
- ブランチ / worktree: `feat/b285-discord-whitelist-bot-tidy` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b285-discord-whitelist-bot-tidy`
- 基準 main: `6509c10b`
- 着工承認: ユーザー指示「着工しちゃお」（2026-12-19）。実装・単体テスト・独立パトロールまで実施。外部 Discord 操作・本番・統合・CLOSED は別決裁のため未実施。
- 正本: [計画書](../batches/B-285-DISCORD-WHITELIST-AUTO-AND-BOT-CHAT-TIDY.md) / [設計メモ](2026-12-19-B-285-discord-whitelist-bot-chat-design.md)
- 単体テスト結果: [2026-12-19-B-285-unit-tests.txt](2026-12-19-B-285-unit-tests.txt)
- 証跡: [2026-12-19-B-285-evidence/](2026-12-19-B-285-evidence/)

---

## 1. 実施概要

| レーン | 担当 | 対象 | 状態 |
|---|---|---|---|
| L1 | ember-max（Muse Ember 1.1 / max） | `fugu-discord-hub`（ホワイトリスト自動追加、イベントログ種別チャンネル・送出ゲート・文言） | 実装・修正完了 |
| L2 | ember-max | `fugu-gacha`（スロット告知の専用チャンネル設定・送出ゲート） | 実装・修正完了 |
| L3 | ember-max | `distribution/scripts/apply-discordsrv-chat-formats.ps1`、`docs/ops/DISCORD-BOT-CHANNELS.md` | 実装・修正完了 |
| 単体テスト・ビルド | 指揮官 | 全変更モジュール | PASS（670 tests / 失敗 0） |
| 独立パトロール | ember-patrol×3 ＋ D は Savant タイムアウトのため general で代替 | A（ホワイトリスト）/ B（イベントログ）/ C（fugu-gacha）/ D（distribution・docs） | 最終 P0=0 / P1=0 |

### 実装の要点
- **ホワイトリスト自動追加（既定 OFF）**: `AccountLinkedEvent` 購読（`AccountUnlinkedEvent` は観測のみで削除しない）。起動時は既存リンクを `observed-uuids` にシードするだけで whitelist へは書かない。完全性証明（AppendOnlyFile バックエンド・1.30.5・ベースライン＋確立マークのペア・単調増加・SHA/行数）が証明できる場合のみ初回候補とし、それ以外は `UNKNOWN`（設定が true でも自動追加しない・手動運用）。付与直前にイベント時スナップショットと stage2 の永続成立（同一 discord/uuid ペアが AOF に 1 行追記）・世代・一意リンク・状態健全性・独立した運営除外正本を再確認し、write-ahead（`observed`＋`pending` の原子的保存＋読み戻し）成功時のみ付与。未確定は pending 保持、再付与・自動削除・成功通知なし。
- **イベントログ**: `event-log-channel-join-id` / `-death-id` / `-achievement-id` / `-lifecycle-id` を追加（既定空）。空のみ基底、明示不正・未認容・権限なし・未検出は無投稿。キュー投入は予約として扱い、送出直前に種別・宛先・権限・設定世代・メンション抑止を再確認。失効・変更・不明は破棄し再送しない。停止通知は当該世代で 1 回。`status`/`reload` は種別ごとの固定理由と集約状態を表示。文言を簡潔化（参加「○○ さんが参加しました」、初参加「○○ さんが初参加しました」、退出「○○ さんが退出しました」、実績「○○ さんが進捗「×」を達成しました」）。死亡・起動停止・色は現行維持。
- **スロット告知（fugu-gacha）**: `discord-announce-channel-id`（既定空）。空は従来の global/chat/main、snowflake は JDA の該当チャンネルのみ（フォールバックなし）。非文字列設定値は INVALID（無投稿・旧経路なし）。旧互換経路も JDA readiness と送出ゲートを通す。メンション抑止、2000 コードポイント切り詰め、1 回のみ試行・再送なし。
- **DiscordSRV 設定スクリプト**: `DiscordChatChannelBlockBots: true` を `config.yml` に適用（厳格 UTF-8・重複キー・型・構文検証、異常は無変更停止、原本バイト保全＋manifest、世代再照合、原子置換、読戻し、冪等）。`-Restore -RestoreManifest` は同一 Target・同一世代（現ファイルが適用候補 SHA 一致）時のみ复原し、後続変更がある場合は拒否。
- **運用ドキュメント**: `docs/ops/DISCORD-BOT-CHANNELS.md`（推奨 3 カテゴリ構成、投稿対応表、設定キー、本番手順は別承認、空は既存承認済み経路・空以外の不正は無投稿、Webhook は既定 OFF・別承認）。

### 変更ファイル
- 新規: `fugu-discord-hub/src/main/java/.../link/DiscordAccountLinkedHook.java`、`DiscordSrvLinkHistory.java`、`WhitelistAutoAddService.java`、`fugu-discord-hub/src/test/java/.../link/*Test.java`（3 本）、`fugu-gacha/src/test/java/.../DiscordSrvRelayTest.java`、`docs/ops/DISCORD-BOT-CHANNELS.md`
- 変更: `FuguDiscordHubPlugin.java`、`eventlog/EventLogConfig.java` / `EventLogService.java` / `EventLogMessage.java`、`fugu-discord-hub/src/main/resources/config.yml`、`fugu-discord-hub/build.gradle.kts`（専用 `discordSrvJdaTest` タスク）、`eventlog` テスト群、`fugu-gacha` の `DiscordSrvRelay.java` / `SlotAnnounce.java` / `SlotService.java` / `config.yml` / `SlotAnnounceTest.java`、`distribution/scripts/apply-discordsrv-chat-formats.ps1`
- 計画書・設計メモ・本検証記録・証跡

---

## 2. 受入表（指定3条件）への対応状況

1. **運営除外（計画104・設計130）**: 独立した運営除外正本（`whitelist-exclusions.yml`、`excluded-uuids`＋`exclusions-sequence` 必須、不在・欠落・破損・小数・後退は `UNKNOWN`、watermark high-water で保護、書込み失敗はラッチ）を stage1/stage2 で再読。耐久意図の直後から付与までの間に、運営除外・無効化・連携元停止・世代切替・連携取消を個別に合成して、実付与 0・pending 保持・古い復元で除外が消えないことを単体テストで確認（`WhitelistAutoAddServiceTest`）。
2. **送出（計画188・設計167–171）**: イベントログ・スロット告知の JDA 送信・旧互換経路に共通の送出ゲートを実装（キュー投入は予約、実引渡し直前に宛先・権限・設定世代・メンション抑止を再確認、失効・変更・不明は破棄、再送なし、送達不明でも再送なし）。受入表の会話 Webhook については後述のとおり未実装（設計候補・既定 OFF）。テストで設定変更・宛先クリア・権限失効・世代切替を合成確認。
3. **設定（計画140・設計198）**: 隔離した合成ファイルで、重複キー・型/構文/文字コード異常・原本世代競合は無変更、2 回目適用は差分なし、対象外設定は不変、後から変更の入った世代への復元は拒否、外部操作なしを確認（§4）。トークン・ID・生の値は非出力。

---

## 3. 単体テスト・ビルド結果（2026-12-19）

| モジュール | suites | tests | failures | errors | skipped |
|---|---|---|---|---|---|
| `fugu-discord-hub`（標準 `:test`） | 37 | 323 | 0 | 0 | 1 |
| `fugu-discord-hub`（専用 `:discordSrvJdaTest`） | 1 | 3 | 0 | 0 | 0 |
| `fugu-gacha` | 49 | 344 | 0 | 0 | 0 |

- 合計 **670 tests / 失敗 0**。`:fugu-discord-hub:jar` / `:fugu-gacha:jar` BUILD SUCCESSFUL。
- 標準 `:test` の skipped 1 は、JDA クラスパスを持たない標準テストでの `JdaEventLogSenderTest`（Assumptions）。共有テストクラスパスへの DiscordSRV JAR 追加は SnakeYAML/log4j 衝突を起こすため撤回し、専用タスク `discordSrvJdaTest`（DiscordSRV JAR をクラスパス末尾に追加、`JdaEventLogSenderTest` のみフィルタ）で 3 tests を実走 PASS（skipped 0）。
- 実行ログは `docs/audits/2026-12-19-B-285-evidence/`。

---

## 4. 合成スクリプト検証（L3）

隔離した一時ディレクトリの合成ターゲットで `apply-discordsrv-chat-formats.ps1` を実行（外部操作なし）。
- パースエラー 0、非 ASCII 0（ASCII-only）。
- 正常系: 初回適用で `DiscordChatChannelBlockBots: true`・非対象キー不変、2 回目は書込みなし（冪等・manifest 増加なし）、`-Restore` で原本一致復元。
- 異常系（すべて REFUSAL・無変更・messages.yml 不変）: 重複キー、型異常、BOM、改行混在、トップレベル 0 件、先頭インデント、config.yml が非 Leaf。
- 適用後に手動変更を加えての復元は `B285_RESTORE_REFUSED generation-differs-later-changes-preserved` で拒否し、後続変更を保持。
- 既存 `test-b221c-installer.mjs` はテスト 11（`live-test.ps1` の既存 B-239 警告文字列）で失敗するが、これは main 時点で存在する既存不整合で本バッチの変更とは無関係（`live-test.ps1` は未変更）。一時コピーでテスト 11 の当該 assert のみスキップすると全 15 テスト PASS（テスト 13 の `apply-discordsrv-chat-formats` を含む）。
- 詳細: [script-synthetic-verification.txt](2026-12-19-B-285-evidence/script-synthetic-verification.txt)。

---

## 5. 独立パトロール（Read-Only・観点分割）

| 担当 | 初回 | 修正後 | 最終確認（2026-12-19） |
|---|---|---|---|
| A（ホワイトリスト） | **FAIL**（P0×2・P1×2・P2×3・P3）: AOF 0 行の完全性未証明、イベント時スナップショットと永続成立照合なし、状態ファイル空/部分欠損の fail-open、除外正本の不在 fail-open | CONDITIONAL（P0/P1 なし、P2×3・P3）: ベースライン再基盤化、世代切替回復、除外 sequence 必須化等 | CONDITIONAL（P0/P1/P2 なし、P3×1）→ `LinkageError` 捕捉 5 箇所を追加修正し、テスト PASS。**P0=0 / P1=0 / P2=0** |
| B（イベントログ） | **PASS**（P0/P1 なし、P2×2・P3） | **PASS**（P2 解消、P3×2 のみ） | **PASS**（P0/P1=0） |
| C（fugu-gacha） | **CONDITIONAL**（P0 なし、P1×1・P2×2・P3×3）: 非文字列設定値の LEGACY 落下、旧経路 readiness、seam テスト | **PASS**（P0/P1/P2 なし、P3 のみ） | **PASS** |
| D（distribution・docs） | **PASS**（P0/P1 なし、P2×2・P3×3） | P2 修正（世代再照合を保全前、空設定表現の整理）＋P3 修正。指揮官の合成スクリプト検証で確認 | **PASS 相当（P0/P1=0）** |

- 注: D の初回は `opencode-go/subq-savant-1.4-free`（max）を 2 回呼び出したが 2 回ともタイムアウトしたため、異種混成 4 体目は `general` エージェントで代替実施した（事実記録）。
- 主な修正内容:
  - A: 完全性証明ゲート（バックエンド・版・ベースライン＋確立マーク・単調増加）、イベント時スナップショット→stage2 永続成立照合、状態ファイル 3 キー＋sequence 必須・watermark 破損ラッチ、除外正本 fail-closed、世代切替再アタッチ回復、`LinkageError` 捕捉拡大、テスト追加。
  - B: 集約状態の種別整合（基底ショートカット撤去・`validSnowflake` 統一）、JDA テストの専用タスク分離。
  - C: 型付き設定読込ヘルパー（非文字列は INVALID）、旧経路 readiness、seam 合成テスト、queue 直前再取得、オーバーロード決定化。
  - D: 世代再照合をバックアップ/manifest 作成前に移動・競合時の今回分除去、Leaf でないパス拒否、manifest 厳格化、先頭インデント/0 件拒否、ドキュメントの空設定表現統一。

---

## 6. 未実施・未検証（証拠なし）

以下は今回の着工範囲外（別承認）または実施していないため、**未実施・未検証** と明記する。証拠をもって「検証済み」とはしていない。

- **実 Discord 操作**: Webhook の作成・投稿・削除、`crafthead.net` への問い合わせ、実チャンネルへの送信、実スキンアイコン表示の確認。会話 Webhook 配信（`Experiment_WebhookChatMessageDelivery` 等）は設計候補・既定 OFF のままで、今回は実装・有効化していない。新しい専用チャンネル（`#minecraft-お知らせ` 等）には値を設定していない（空のまま）。
- **実 DiscordSRV イベント発火・実 AOF での順序検証**: `AccountLinkedEvent` の実発火、購読、AOF 追記順序は、DiscordSRV JAR のバイトコード確認と単体テストの合成で担保。実機でのイベント発火は未検証。
- **Discord 実機・実クライアント（OpenGL）検証・2-Bot ライブテスト**: 外部 Discord 操作を伴うため未実施（UI 変更なし）。ゲーム内スクリーンショットもなし。
- **本番配備**: 別決裁。`main` 統合 `4c4af8f1`・計画書 CLOSED 化は 2026-12-19 完了（この記録コミットは統合後）。
- 標準 `:test` の skipped 1（JDA 不在の `JdaEventLogSenderTest`）は専用タスクで 3 tests PASS として別途確認済み。

---

## 7. 残課題・注意

- 監査・パトロールの P3（任意）: `kindState` の JOIN グループ代表表示、`discordSrvJdaTest` で JAR が欠落した場合 `Assumptions` により緑のまま skip されうる点、`DiscordSrvLinkHistory` の private メソッド（`fingerprintOf`/`sha256Hex`）の LinkageError テスト未追加、実イベント入口の直接テスト未実施。
- AOF が DiscordSRV 側で全書換え（コンパクション）されるとベースライン前置不一致で完全性 `UNKNOWN` となり自動追加が止まる（fail-closed の意図的挙動）。旧形式ベースライン（確立マークなし）が残る環境では、両ファイル除去まで自動追加は止まる。
- 運営除外を有効化する場合は `whitelist-exclusions.yml` に `excluded-uuids: []` と `exclusions-sequence: 0` を必須で作成し、編集時は sequence を増やす。`.watermark` は削除しない（`config.yml` コメントに明記）。
- 自動追加を有効化（`whitelist-auto-add: true`）するのは、完全性証明・除外正本・権限・宛先が承認された環境のみ。本番は別承認。
- 既存 `test-b221c-installer.mjs` テスト 11 の `live-test.ps1` 警告文字列（`falling back to`）不一致は本バッチと無関係の既存不整合（必要なら別途テスト修正）。

---

## 8. 保護対象非接触

本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 DB/playerdata、`secrets/`、人 OP 名 5 名、`ai-worker/` には触れていない。検証スロット・Discord 実チャンネルへの操作も行っていない（合成ターゲットのみ）。

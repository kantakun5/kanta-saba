# B-215 TAB 総合刷新＆`/pay` 送金（旧 B-134 / B-135 / B-136 の最新 `main` 統合・専用チャネル＆MC UI v2 刷新）

状態: **DESIGN（設計メモ確定・実装着手前）**  
作成日: 2026-12-09  
作業ブランチ / Worktree: `feat/b215-tab-overhaul-pay` / `fugu-wt/wt-b215-tab-overhaul-pay`（`main` `322d9101` 起点）  
参照元アーカイブ: `wip/jolly-wolf-tab-pay` (`d758a9e2`) — 旧 `B-134-TAB-DATA` / `B-135-TAB-INTERACTION` / `B-136-PAY`

---

## 1. ゴールと確定仕様（2026-12-09 ユーザー合意済み）

1. **3 本一括で最新 `main` へ移植・刷新し完結させる**:
   - **Part A（サーバー TAB データ・プライバシー・索引）**: 外部 TAB 6.1.0 + PlaceholderAPI（`%fugutab_*%`）で通常一覧（名前 / Discord 状態 / 戦闘職 / Jobs 略式 / 公開現在地 / 共同状態 / VC / AFK）を提供。非公開値はサーバー側で除外（マスク文字のみ隠す実装を禁止）。`player_directory`（新規参加分のみ・`playerdata` 非参照）を Core DB **V15** で追加。
   - **Part B（Companion Alt 長押し詳細 UI・取引＆送金入口）**: Fugu Companion 必須方針（`B-200`）に合わせ、旧チャット応答（`ALLOW_GAME`）を廃止し、**専用カスタムペイロードチャネル（`fugu:tab_s2c` / `fugu:tab_c2s`）** へ刷新。UI は **`docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`（MC UI v2: 非ネオン石造り `#C6C6C6`・トウヒ木ヘッダー・羊皮紙詳細ボックス・WCAG AA 高コントラスト・1.0x 日本語）** へ刷新し、既存の `PlayerTabOverlayMixin`（FuguJukebox 聴取チップ）と完全共存させる。
   - **Part C（`/pay` 送金・3 秒最終確認・オフライン通知・履歴）**: Core DB **V16**（`pay_intent` / `pay_notification`）＋ `PayService` / `/pay <target> <amount>` / `/pay cancel` / `/pay history`（1 回 100 万コイン上限・日次上限なし・税なし・3 秒待機後本人クリック最終確認・固定冪等キー `player-pay-<intentId>`・`UNKNOWN` 時同一キー照会のみ・無期限通知＆履歴）。
2. **共同状態（`coop`）の確定定義**:
   - **同じワールドにいるときのみ表示**（vanish / spectator / private world 保護を厳守。別ワールド・非公開時は非表示／`UNKNOWN`）。
3. **保護・運用制約（厳守）**:
   - 本番（`[home]/Desktop/26.2 - コピー`）・`pins.json`・本番プレイヤーデータ・秘密ファイル・人 OP 名 5 名は一切触らない。
   - UAC（管理者昇格）絶対禁止。必要時は `NEEDS-ADMIN.md` に記録して続行。
   - 既存 `plugins/TAB/groups.yml` を stage で自動上書きしない。
   - `FuguCompanion` 本番 JAR に `src/clientBot/` クラスを混入させない（`BOT_HITS=0`）。

---

## 2. アーキテクチャ＆通信契約

### 2.1 Core DB マイグレーション（`fugu-core-paper`）
`main` は `V14__trader_unlock_and_stock.sql` まで使用済みのため、直列に以下を追加する：
- **`V15__player_directory.sql`**: `player_directory`（`player_uuid`, `current_name`, `current_name_lower`, `last_seen_epoch_ms`, `updated_at_utc`）
- **`V16__pay.sql`**: `pay_intent`（固定冪等キー・状態機械 `PENDING/AWAITING_CONFIRM/SENDING/COMMITTED/FAILED/UNKNOWN/EXPIRED/CANCELLED`）＋ `pay_notification`（無期限保持・次ログイン時 1 回通知）

### 2.2 専用 Companion チャネル（`fugu:tab_s2c` / `fugu:tab_c2s`）
- **C2S (`fugu:tab_c2s`, max 512B UTF-8)**:
  - `FGT1|detail|<nonce>|<uuidOrName>` — 単一プレイヤーのサーバー権威詳細照会（ホバー 300ms / 検索確定時。全員先読み禁止）
  - `FGT1|trade|<nonce>|<uuid>` — サーバー側で UUID / オンライン / 自己除外 / `FuguTrade` / `fugu.trade.use` を再検証して `/trade <currentName>` をディスパッチ
  - `FGT1|pay|<nonce>|<uuid>|<amount>` — サーバー側 `PayService` へ送金開始を委譲（3 秒確認 GUI 起動・既存 `/pay` と同一検証＆冪等経路）
- **S2C (`fugu:tab_s2c`, max 16,384B UTF-8)**:
  - `FGT1|detail|<nonce>|<uuid>|<json>` — 公開制御済み `TabPlayerSummary` JSON（非公開フィールドは値を含めず `HIDDEN` のみ）
  - `FGT1|trade|<nonce>|<result>|<message>`
  - `FGT1|pay|<nonce>|<result>|<message>`
  - `FGT1|error|<nonce>|<code>|<message>`
- レート制限（250ms / プレイヤー）・nonce 形式検証（`[A-Za-z0-9_-]{1,32}`）・サニタイズは既存の `TabWireFormat` / `TabWireParse` を継承。

### 2.3 モジュール責務と既存機能との非干渉
| モジュール | 追加・改修内容 | 既存機能保護 |
|---|---|---|
| `fugu-core-api` | `dev.fugu.api.tab.*`（`coop` 同ワールド対応含む）, `dev.fugu.api.pay.*`, `dev.fugu.api.trade.TradeSessionView` | 既存 API 非破壊 |
| `fugu-core-paper` | `V15`/`V16` SQL & `MigrationRunner`, `PlayerDirectoryCore`, `PayIntentStore`, `PayNotificationStore`, `PayAmount`, `FuguCore` 公開メソッド | V1〜V14 互換・既存経済/トレーダー非破壊 |
| `fugu-core-plugin` | `dev.fugu.paper.tab.*`（`TabCompanionChannelHandler` 追加・`coop` 同ワールド判定）, `dev.fugu.paper.pay.*`, `FuguCorePlugin` / `plugin.yml` / `config.yml` | 既存 `/fugu transfer`・`B-200` ゲート非破壊 |
| `fugu-discord-hub` | `PresenceViewService`, `VoiceStateTracker`, `DiscordSrvVoiceLookup`, `PresencePrivacyStore` 登録 | `B-168`/`B-189`/`B-194` 絵文字・イベントログ非破壊 |
| `fugu-rpg` | `RpgTabSource`, `AfkTracker`, `AfkListener`, `JobsSnapshotService`, `JobsTabCache`, `TabRpgPreferences` 登録 | `B-190`/`B-197` ハント・ボス非破壊 |
| `fugu-combat` | `CombatClassView` サービス登録（クラス名のみ・Lv なし） | `B-131`〜`B-193` 戦闘ロジック非破壊 |
| `fugu-trade` | `TradeSessionViewImpl` サービス登録 | `B-180` 0% 税率・取引フロー非破壊 |
| `fugu-companion-client` | `dev.fugu.companion.client.tab.*`（`FGT1` パケット送受信・レイアウト・状態・3 秒キャッシュ・`TabPayEntry`） | 既存 UI / パレット非破壊 |
| `fugu-companion-fabric` | `TabNetworking`（`fugu:tab_s2c`/`c2s`）, `TabOverlayController`, **MC UI v2 `TabOverlayScreen`**, `PlayerTabOverlayMixin`（Jukebox チップ共存）, `src/clientBot` 検証シナリオ | 既存 Jukebox チップ・HUD 群・`B-200` hello 非破壊 |
| `distribution` | `configs/tab/groups.yml` seed, `apply-tab-groups.ps1`, `tab-groups-diff.ps1`, `test-tab-seed.ps1` | 既存 `groups.yml` 自動上書き禁止 |

---

## 3. 実行計画（編成と工程）

1. **Wave 1（爆速実装係・基盤）**: `fugu-core-api` + `fugu-core-paper` + `fugu-core-plugin`（V15/V16・TAB Core・`fugu:tab_*` チャネルハンドラ・`/pay` 一式・単体テスト）
2. **Wave 2（爆速実装係・プロバイダ並列）**:
   - レーン 2A: `fugu-discord-hub` + `fugu-combat` + `fugu-trade` + `distribution`
   - レーン 2B: `fugu-rpg`（AFK / Jobs / 生涯 XP TAB プロバイダ）
3. **Wave 3（爆速実装係・Companion UI）**: `fugu-companion-client` + `fugu-companion-fabric`（専用チャネル `TabNetworking`・MC UI v2 石造り `TabOverlayScreen`・`PlayerTabOverlayMixin` Jukebox 共存・`src/clientBot` シナリオ）
4. **独立パトロール（パトロール担当・Read-Only）**: 実装担当とは別セッションで全モジュール差分・プライバシー境界・DB 移行・チャネル安全・UI 設計準拠・フリーズ防止を監査し `docs/audits/2026-12-09-B-215-patrol.md` へ出力。指摘は爆速実装係が修正し再パトロール。
5. **結合ビルド＆全単体テスト**: 触った全モジュールの `--rerun-tasks` テストおよび `BOT_HITS=0` を実行し、`docs/audits/2026-12-09-B-215-test-results.md` へ出力。
6. **実機検証＆スクリーンショット証拠**: 検証スロット（`slot-3` 優先、空き次第 `gui-client`）で実 Paper＋実クライアント OpenGL 検証を実施し、スクリーンショットを `docs/audits/2026-12-09-B-215-shots/` へ保存、`docs/audits/2026-12-09-B-215-verification.md` に手順・日時と対応づけて記録。

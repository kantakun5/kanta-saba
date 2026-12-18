# B-215R: B-215 TAB 再統合（最新 main 載せ替え・Phase 1: TAB＋player_directory V16）

- **状態**: `CLOSED`（2026-12-19・単体2,706 PASS・独立パトロール P0/P1=0・実クライアント2回連続 PASS・Visual QA PASS・2-Bot回帰2回連続 PASS・main統合）
- **作成日**: 2026-12-18
- **ブランチ / Worktree**: `feat/b215r-tab-reintegration` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b215r-tab-reintegration`
- **レーン**: `ses_d76b1186effe0wZKjSHOzXnzy5`
- **参照元（原実装）**: `feat/b215-tab-overhaul-pay` 先端 `ae0e7243`（2026-12-10）。そのままマージせず参照実装として最新 main へ再統合する。
- **基準 main**: `47fdde5a`（2026-12-18 時点。統合直前に最新 main を再確認）
- **設計メモ（同時提出）**: [2026-12-18-B-215R-tab-design.md](../audits/2026-12-18-B-215R-tab-design.md)
- **関連**: B-215 旧計画（旧ブランチ `feat/b215-tab-overhaul-pay` 先端 `ae0e7243` の `docs/batches/B-215-TAB-OVERHAUL-AND-PAY.md`） / [衝突分析](../audits/2026-12-18-B-215-merge-conflict-analysis.md)

## 1. ゴール / 非ゴール

### ゴール（Phase 1）
1. B-215 の **TAB 系機能**（通常 TAB 6列表示、左 Alt 統合 TAB UI・検索・詳細、Companion 専用チャネル、サーバー TAB 集約/プライバシー/vanish/座標/現金制御、戦闘職・Jobs/AFK/生涯XP・Discord presence/VC データ源、TAB 取引ブリッジ、外部 TAB シード）を現行 main に再統合する。
2. Core DB に **`V16__player_directory`** を追加し、B-238 の V15 契約を維持したまま V15→V16 へ安全に昇進できるようにする。
3. 単体テスト・独立パトロール4体・実クライアント2回連続＋スクリーンショット・ライブ回帰2回連続を通過し、`main` へ統合・計画 CLOSED 化する。
4. Phase 1 では `/pay` を有効化せず、TAB 内の送金 UI/アクションを安全に無効化した状態で合流させる。

### 非ゴール（Phase 2 以降・本バッチ対象外）
- `/pay` 送金機能（`PayService`/`PayRuntime`/`PayConfirmGui`/通知/履歴、`V17__pay.sql`、`pay_intent`/`pay_notification`、`/pay` コマンド・権限、`CurrencyCore` の pay 用追加メソッド）。
- B-239（Navigation Wave D）のオンボーディング・遠隔4操作 UI 完成。
- 本番サーバー `26.2 - コピー`、本番 DB/playerdata/bags.yml、`distribution/client-installer/pins.json`、本番 Gateway/playit 設定への変更。
- B-215 が変更していた旧リソースパック ZIP バイナリの取り込み。
- 旧 B-215 の既知の未検証範囲（物理 Alt 長押し・狭幅・実 `/pay` 確定等）のうち、実機で確認できないものを「検証済み」と扱うこと。

## 2. ロックした判断（変えないこと）

1. **2段階分割**: Phase 1 は TAB＋`player_directory` V16 のみ。`/pay` は別バッチ（Phase 2）。`/pay` 関連クラス・テーブル・コマンド・権限・CurrencyCore 差分は持ち込まない。
2. **送金導線の無効化**: TAB 詳細の送金ボタン/入力は非表示または明確に無効。`FGT1|pay` 送信時もサーバーは金銭操作なしで既存拒否コードを返す。TAB コードは `dev.fugu.paper.pay.*` を参照しない。
3. **Migration 契約**:
   - 現行 V15 `V15__b238_claim_intent_and_npc_encounter` の定義・履歴 description 厳密検証・3表構造検証を弱めない。
   - 追加は `V16__player_directory`（description 完全一致）と `MAX_SCHEMA_VERSION = 16` のみ。V16 構造検証と未知 version 拒否を追加する。
   - 本番 DB・検証スロット DB のコピー/改変は行わず、単体テストの一時 SQLite のみで移行検証する。
4. **`player_directory` 仕様維持**: ログイン/ログアウト時のみ更新。既存 playerdata を読まない・バックフィルしない。
5. **TAB 仕様維持**: B-215 で確定済みの表示・文言・数値（6列、442×256 基準・狭幅1ペイン、座標は `coords-visible-worlds` の NORMAL ワールドのみ、NETHER/END 非公開、現金キャッシュ下限1000ms、TAB スナップショット TTL 5000ms、AFK 300秒、Discord presence opt-out 等）を変更しない。**新規の数値仕様・友達に見える仕様変更は行わない**（必要になったらユーザー確認）。
6. **既存機能非破壊**: 現行 main の B-238/B-240/B-242/B-245/B-248/B-250/B-253、Discord 絵文字/イベントログ、Companion 全画面/Networking/HUD、Trade 保護、Jukebox チップを保持する。
7. **リソースパック**: B-215 の `FuguGachaTickets.zip`/`FuguLounge3D.zip`/`FuguPotions3D.zip` 差分は取り込まない。現行ソース・統合パック手順を維持する。
8. **外部 TAB シード**: stage は `plugins/TAB/groups.yml` が無い時のみコピー。既存ファイル上書きは明示スクリプト＋バックアップ＋`-ConfirmApply` のみ。stage の旧ログ文言と `test-tab-seed.ps1` の不整合（既知 FAIL 1件）を解消する。
9. **ドキュメント制限**: 作業ブランチで `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない（統合時に更新）。本計画書・設計メモ・`docs/audits/` のみ。
10. **品質規律**: 実装は `meta/muse-ember-1.1#max` へ委譲し自己検証させない。検証は別担当（指揮官＋独立パトロール）。証拠のない動作を「検証済み」としない。

## 3. 対象モジュール・主な変更点

| モジュール | Phase 1 の変更 |
|---|---|
| `fugu-core-api` | `dev.fugu.api.tab.*`、`dev.fugu.api.trade.TradeSessionView` とテスト（`api.pay.*` は除外） |
| `fugu-core-paper` | `PlayerDirectoryCore`、`V16__player_directory.sql`、`MigrationRunner`（V16追加・V15維持）、`FuguCore` の `playerDirectory()` 配線、移行/ディレクトリテスト（`pay` パッケージ・`V17`・CurrencyCore差分は除外） |
| `fugu-trade` | `TradeSessionViewImpl`、`FuguTradePlugin` の TAB 取引ビュー公開（既存取引処理は不変） |
| `fugu-core-plugin` | `dev.fugu.paper.tab.*`、`TabDirectoryListener`、`FuguCorePlugin` 登録（TAB/presence ディレクトリ）、`plugin.yml`（`/fugu tab` usage＋TAB権限のみ）、`config.yml` TAB設定。`paper/pay/**`・`/pay`コマンド・`fugu.pay.use` は追加しない |
| `fugu-combat` | `combat/tab/*`、`FuguCombatPlugin`/`CombatConfig`/`config.yml` の TAB 登録・設定、テスト |
| `fugu-rpg` | `rpg/tab/*`、`FuguRpgPlugin`/`ProgressCommand`/`JobsMembership`/`LifetimeXpStore`/`config.yml`/`plugin.yml` の TAB データ源配線、テスト |
| `fugu-discord-hub` | `presence/*`、`FuguDiscordHubPlugin`/`FuguDiscordExpansion`/`PresenceBridge`/`HubTexts`/`config.yml`/`plugin.yml`/`build.gradle.kts` の presence/VC 配線、テスト。既存絵文字・イベントログ・guild固定を保持 |
| `fugu-companion-client` | `client/tab/*`（通常TABレイアウト、詳細、入力、状態、通信解析）とテスト。送金は Phase 1 無効表示 |
| `fugu-companion-fabric` | `client/tab/*`（`NormalTabHudRenderer`, `TabNetworking`, `TabOverlayController`, `TabOverlayScreen`, `TabRow*`）、`PlayerTabOverlayMixin`、`FuguCompanionClient`、`FuguClientBotMod`、`TabOverhaulUiBotScenario`、テスト |
| `distribution` | `configs/tab/groups.yml` 新シード、`apply-tab-groups.ps1`/`tab-groups-diff.ps1`/`test-tab-seed.ps1`、`stage-prod-26.2.ps1` の TAB シードログ整合。旧リソースパックZIPは変更しない |
| `docs` | 本計画書、設計メモ、`docs/audits/2026-12-18-B-215R-*` 検証・パトロール・証跡 |

## 4. 手順 / レーン分割（実装は並列・検証は別担当）

### 4.1 実装レーン（ファイル非重複・`meta/muse-ember-1.1#max` へ委譲）
- **Lane A Core/DB/API/Trade**: `fugu-core-api`, `fugu-core-paper`, `fugu-trade`。V16移行・`PlayerDirectoryCore`・TAB API・TradeSessionView。
- **Lane B Core Plugin TAB**: `fugu-core-plugin` の `paper/tab/**`＋`FuguCorePlugin`＋`plugin.yml`＋`config.yml`。Pay 非依存化・PAY拒否・TAB登録。
- **Lane C データ源**: `fugu-combat`, `fugu-rpg`, `fugu-discord-hub`。TAB データ源・presence/VC・tying。既存機能保持。
- **Lane D1 Companion Client**: `fugu-companion-client/src/main/java/.../tab/**` とテスト。純 Java 契約・レイアウト・状態・送金無効化。
- **Lane D2 Companion Fabric**: `fugu-companion-fabric` の `client/tab/**`、`PlayerTabOverlayMixin`、`FuguCompanionClient`、`FuguClientBotMod`、clientBot シナリオ、テスト。現行登録群を保持。
- **Lane E Distribution**: `distribution/configs/tab/groups.yml`、TABスクリプト3本、`distribution/scripts/stage-prod-26.2.ps1` のログ整合。リソースパックZIP非変更。

各レーンは参照元 `ae0e7243` の該当ファイルを出典として使い、現行 main との差分を手動統合する。実装担当はテスト実行・自己検証を完了根拠にせず、実装後に指揮官へ報告する。

### 4.2 検証（実装後に指揮官が直接実行）
1. 差分レビュー（git diff / 変更ファイル一覧、Pay残存参照ゼロ、旧ZIP差分ゼロ、V15検証維持、STATUS/NEXT-CONTEXT非変更を確認）。
2. ビルド＆単体テスト全実行:
   - `:fugu-core-api:test :fugu-core-paper:test :fugu-trade:test :fugu-core-plugin:test :fugu-combat:test :fugu-rpg:test :fugu-discord-hub:test :fugu-companion-client:test :fugu-companion-fabric:test --rerun-tasks --no-daemon`
   - `:fugu-companion-fabric:compileClientBotJava`
   - 必要に応じ `:fugu-core-plugin:jar :fugu-companion-fabric:jar` と `BOT_HITS=0` 検査
   - 既知環境依存2件（`PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`, `PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`）は結果と理由を記録。
3. 独立パトロール4体（Muse Ember 1.1 Max ×3 ＋ SubQ Savant 1.4 Max ×1、新規 Read-Only、担当分割）:
   - P1: Core/DB/API/Trade（V15→V16、fail-closed、player_directory）
   - P2: Core plugin TAB（プライバシー/vanish/座標/現金、PAY拒否、情報漏洩）
   - P3: Companion UI/Fabric/Bot（描画安全、Alt、狭幅、HUD/Jukebox共存、登録漏れ）
   - P4: データ源/Distribution/横断（combat/rpg/discord、groups.yml、stageログ、全体整合）
   全員 `P0=0 / P1=0` になるまで修正・再実行。
4. 実クライアント検証: 予約キュー経由、`slot-2`/`slot-3` で `real-client-test.ps1 -Scenario tab-overhaul-ui` を **2回連続 PASS**。スクリーンショット4種以上（通常TAB6列・Alt一覧・詳細・送金非表示/無効）を `docs/audits/2026-12-18-B-215R-evidence-shots/` に保存し、検証ドキュメントへ手順・日時・画像対応表を記録。`fuguErrors=0`、Companion必須ゲート確認、スロット復元一致。
5. 画像入力モデルによる独立 Visual QA（PASS、非ネオン/MC UI v2/文字化け・重なりなし）。
6. ライブ回帰: `live-test.ps1` の既存安定シナリオ（例 `b200-companion-required`）を 2回連続 PASS（`fuguVia=0`）。
7. 検証記録 `docs/audits/2026-12-18-B-215R-verification.md`、パトロール記録、未検証範囲を明記。

### 4.3 main 統合
- `fugu-coord.ps1 acquire -Owner ses_d76b1186effe0wZKjSHOzXnzy5 -Resources merge -Wait` を取得、`check-main-clean` 確認。
- 統合直前に `main` 最新を取り込み、`git merge` の競合は機能を落とさず手動解消。再テスト・必要なら再パトロール。
- `main` へ統合後、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` へ B-215R CLOSED を記録し、計画書を CLOSED 化。
- `release` → `lane-done` → worktree 片付け。本番・`pins.json` は非接触。

## 5. 完了条件
- [ ] V15（B-238）契約を維持した `V16__player_directory` が実装され、V15→V16 昇進・冪等・不正履歴/構造/未知版拒否・B-238 回帰テストが PASS。
- [ ] TAB 機能（通常TAB6列、Alt統合UI、検索・詳細、データ源、privacy/vanish/座標/現金、Tradeブリッジ、groups.yml シード）が現行 main 上で動作。
- [ ] `/pay` 関連の本番コード・コマンド・権限・V17テーブルが無く、TAB の送金 UI/アクションが無効で金銭操作ゼロ。Pay残存参照ゼロ。
- [ ] 変更9モジュール単体テスト全実行（既知環境依存2件を除き全PASS、失敗0/エラー0）、`compileClientBotJava` PASS、`BOT_HITS=0`。
- [ ] 独立パトロール4体（Ember Max×3＋SubQ Savant Max×1）全員 `P0=0/P1=0`。
- [ ] `real-client-test.ps1 -Scenario tab-overhaul-ui` 2回連続 PASS、スクリーンショット証拠保存＋対応表、独立 Visual QA PASS。
- [ ] `live-test.ps1` 既存安定シナリオ 2回連続 PASS（`fuguVia=0`）。
- [ ] `docs/audits/2026-12-18-B-215R-verification.md` とパトロール記録作成、未検証範囲明記、計画 CLOSED、main 統合完了。
- [ ] 本番・`pins.json`・本番DB非接触、旧リソースパックZIP差分なし、作業ブランチで STATUS/NEXT-CONTEXT 非編集。

## 5.1 完了記録（2026-12-19）
- 単体テスト: 9 モジュール **2,730 tests / failures 0 / errors 0 / skipped 1**（最新 main `629e37f2` マージ後。既知 `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`）、`compileClientBotJava` PASS、`BOT_HITS=0`、`test-tab-seed.ps1` PASS。
- 独立パトロール: 異種混成 4 体＋再パトロールで全領域 **P0=0 / P1=0**（残存 P2/P3 は [パトロール記録](../audits/2026-12-18-B-215R-patrol.md) §3 に明記）。
- 実クライアント: `tab-overhaul-ui -RequireCompanion` **2 回連続 PASS**（`20261219-002055-slot-3-p33396-tab-overhaul-ui` / `20261219-002158-slot-3-p29524-tab-overhaul-ui`、各4枚・`fuguErrors=0`、[検証記録](../audits/2026-12-18-B-215R-verification.md)）。
- Visual QA: 初回 FAIL（P1=2）→ バッジ修正・TAB シード適用後 **PASS（P0/P1/P2=0、P3=2）**（[Visual QA](../audits/2026-12-18-B-215R-visual-qa.md)）。
- 2-Bot 回帰: `b200-companion-required` **2 回連続 PASS**（`fuguVia=0`）。
- 計画書の最終監査官提出: Dot 監査キュー受付ID `ada0156404b2649df2c03fbde3a949cd431ecd6c13dbb324139b63700dd2c2ca`（本記録時点で判定票未返却）。
- Phase 2（`/pay`・V17）は本計画の対象外として継続。

## 6. 実装チャットへの依頼文（要約）
「最新 main 基準の `feat/b215r-tab-reintegration` で、参照ブランチ `feat/b215-tab-overhaul-pay` 先端 `ae0e7243` の TAB 実装を Phase 1 として再統合してください。`/pay` 関連（api/pay, core/pay, V17, paper/pay, `/pay`コマンド・権限, CurrencyCore差分, PayRuntime等）は一切持ち込まず、TAB から Pay 参照を除去して送金 UI と PAY アクションを無効化してください。`player_directory` は V16 として追加し、B-238 の V15 検証を維持してください。設計メモ `docs/audits/2026-12-18-B-215R-tab-design.md` と本計画書に従い、ファイル非重複のレーン（Core/Plugin/DataSources/CompanionClient/CompanionFabric/Distribution）で並列実装し、自己検証で完了宣言せず指揮官へ報告してください。」

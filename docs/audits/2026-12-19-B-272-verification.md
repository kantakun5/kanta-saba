# B-272 検証記録（アクションバー仲裁基盤）

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 状態: **実装・単体テスト・JAR 検査・独立パトロール（初回／再）・2-Bot ライブ検証 PASS・実クライアント検証＋Visual QA PASS まで完了。Core 非配置構成スモークは実施（FuguRaid のみ実証・他 3 モジュールは既存 Core API 依存で不可）。main 取り込み（`17052594`、main `17073a3f`）と統合修正（`a58da75e`・`8a18ae39`）・16 モジュール統合再テスト 4,158 件 PASS・統合再パトロール 4 体 PASS まで完了。`main` へのマージ・`docs/STATUS.md`/`NEXT-CONTEXT.md` 更新・計画書 CLOSED 化・B-270 再監査／着工は別承認待ち（統合 docs コミットで `main` マージ記録を追記）** → **2026-12-19 最終: `main` マージ済み（`c5158397`）・STATUS/NEXT-CONTEXT 更新・計画書 CLOSED 化済み。B-270 再監査／着工のみ別承認待ち**
- ブランチ / worktree: `feat/b272-actionbar-arbiter` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b272-actionbar-arbiter`
- レーン: `ses_d743adcafffej0wUBxywdtZ6Ff`（B-272 登録、B-270 レーンは `lane-done` 済み）
- 着工時正本（Dot 改訂版・独立再読済み）:
  - 計画書 `docs/batches/B-272-ACTIONBAR-ARBITER.md` — SHA-256 `1A7DB32CCE42367DE34E4F0EC63E2806492FC2A2AFD458869E1213ADBB6B376E`
  - 設計メモ `docs/audits/2026-12-19-B-272-actionbar-arbiter-design.md` — SHA-256 `BCE71C780F70305F5B04627186B948AAA134A01EC9391731891A0AF2B0B41C18`
  - 着工台帳 `docs/audits/2026-12-19-B-272-pre-implementation-ledger.md`
- Dot 監査: 受付ID `c281f71d1ed960015144f87da817975d0a69c2f92448ef18e816ea71e18ef05f`・判定「文書修正・独立再読済み／着工・統合保留」→ 修正版文書についてユーザー着工承認（2026-12-19・案 B「最小差分で先行」）
- 取り込み main: `b58228c0`（マージ `a000a4ab`）

---

## 1. 実装サマリ

| レーン | コミット | 内容 |
|---|---|---|
| L0 | `ba951049` | `fugu-core-api` に `dev.fugu.api.actionbar` 10 型（`ActionBarSessionResolver` 追加 SPI を含む）、`fugu-core-plugin` に `PaperActionBarService` 他 4 クラス・`FuguCorePlugin`/`plugin.yml` 配線・`/fugu actionbar status [player]`、自身 2 箇所移行 |
| L1 | `6e18a65e` | `fugu-combat` 11 ファイル・91 置換（＋テスト 3 ファイル調整） |
| L2 | `ea5a3847` | `fugu-cooking` 7 ファイル・89 置換 |
| L3 | `f073d81b` | `fugu-raid` 9 ファイル・42 置換＋互換境界（`RaidActionBarCompat`/`RaidActionBarArbiterLink`）、`fugu-rpg` 3 ファイル・4 置換＋`HuntHud` 空送信削除 |
| L4 | `9cc8e121` | `fugu-potions` 41 置換＋互換境界、`fugu-lounge` 23 置換＋`DartManager` 空送信削除＋互換境界（helper 2 削除で Compat 経由 19 呼び出し） |
| L5 | `df98d30e` | `fugu-fishing` 14 / `fugu-gacha` 7 / `fugu-player-ux` 4 / `fugu-market` 2 / `fugu-auction` 1 置換、`fugu-mob-bridge` 1 置換＋互換境界 |
| L6 | `edbc1a14` | `distribution/live-test/scenarios/b272-actionbar-arbiter.mjs` 新規（未実行・別承認） |
| パトロール修正 | `ff40d9b7` | P2/P3 修正（仲裁コア・Core 配線・Raid テスト・L6 シナリオ） |
| 記録 | `28850c67`, `27ff6881`, `858ec8ca`, `f311240e`＋本記録コミット | 単体テストログ、パトロール記録、再テストログ、台帳 3b 追記、パトロール指摘の台帳補足 |

- 323 呼び出し = **321 置換 + 2 削除**（`HuntHud.java`・`DartManager.java` の空文字送信）。直接 `sendActionBar(` の残存は任意依存 4 モジュールの互換境界内 1 箇所ずつのみ（Raid / Potions / Lounge / MobBridge）。
- 正規構成の単一 publisher は `FuguCore` の `PaperActionBarService` のみ。移行 12 プラグインに `dev/fugu/api/actionbar` クラスの複製なし。

---

## 2. 単体・ビルド

- **初回（L0〜L6）**: `:fugu-core-api:test :fugu-core-plugin:test` ＋移行 13 モジュール `test --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL、3,480 tests / failures=0 / errors=0 / skipped=1**（ログ `docs/audits/2026-12-19-B-272-unit-test.log`、コミット `28850c67`）
- **P2/P3 修正後（再実行）**: 14 モジュール `test --rerun-tasks --no-daemon` → **BUILD SUCCESSFUL（2m57s）、3,492 tests / failures=0 / errors=0 / skipped=1**（ログ `docs/audits/2026-12-19-B-272-unit-test-rerun.log`、コミット `858ec8ca`）
  - 内訳: core-api 236 / core-plugin 375（skip 1: 既知環境依存 `PlayerdataPathsTest`）/ combat 291 / cooking 305 / raid 602 / potions 87 / lounge 457 / fishing 85 / gacha 264 / rpg 335 / player-ux 179 / market 134 / auction 51 / mob-bridge 91
- **JAR 同一性検査**:
  - 初回: `fugu-core-api`・`FuguCore.jar` に `dev/fugu/api/actionbar/*` 17 エントリ、移行 12 プラグイン JAR に API クラス複製 0、任意依存 4 モジュールに Compat＋Link 同梱、各 Compat の ConstantPool に `dev/fugu/api/actionbar` 参照 0、`plugin.yml` に `fugu.actionbar.status` あり（`...unit-test.log` 末尾）
  - 修正後: `:fugu-core-api:jar :fugu-core-plugin:jar` を再ビルドし、`FuguCore.jar` の actionbar 17 エントリ・`ActionBarArbiter.class`・`ActionBarSessionResolver.class`・`fugu.actionbar.status` を再確認。移行プラグインの JAR は修正対象外で構成不変。

---

## 3. 独立パトロール

### 初回（4 体・全員 PASS、`P0=0 / P1=0 / P2=6 / P3=22`）

| パトロール | 担当 | 対象 | 判定 | P2 | P3 | 記録 |
|---|---|---|---|---:|---:|---|
| A | ember-patrol | 仲裁コア `fugu-core-api` | PASS | 2 | 5 | [patrol-A](2026-12-19-B-272-patrol-A.md) |
| B | ember-patrol | `fugu-core-plugin` 配線・管理コマンド | PASS | 1 | 5 | [patrol-B](2026-12-19-B-272-patrol-B.md) |
| C | ember-patrol | 移行 A（combat/cooking/raid/rpg） | PASS | 1 | 2 | [patrol-C](2026-12-19-B-272-patrol-C.md) |
| D | Savant 1.4 Free Max | 移行 B（8 モジュール）＋L6 シナリオ | PASS | 2 | 10 | [patrol-D](2026-12-19-B-272-patrol-D.md) |

サマリ: `docs/audits/2026-12-19-B-272-patrol-summary.md`（コミット `27ff6881`）

### P2 修正（`ff40d9b7`）

- A-1: `ActionBarArbiter.invalidateAll()` のオフメイン変異 → 揮発フラグのみ無条件・`states.clear()` はメイン判定後のみ（無変異テスト追加）
- A-2: `ActionBarOutboxTest` に `isEnabled=false`（同一提供者）・classloader 不一致のケース追加
- B-1: `FuguCorePlugin` 起動部分失敗時の listener 解除・service `invalidate()`・null 化（各 cleanup 独立保護）＋`RuntimeException | LinkageError` 捕捉・Registrar の登録成否反映・onDisable teardown 例外保護・MAINTENANCE 文言更新
- C-1: `RaidActionBarCompatTest` に Core 配置時の実経路テスト 2 件（実 `BukkitLookup` 経由）＋`serverCaptured` フラグ分離
- D-1: L6 シナリオに両 Bot のアクションバーパケット収集（`set_action_bar_text` / `action_bar` / `bot.on("actionBar")`）を追加し、A/B 区間の非空 ≥1・空 0・Bot2 0 を evidence に保存
- D-2: Core 非配置構成の実行時証跡 → 台帳 §5 3b に「別承認・未実施」の隔離検証メニューとして追記（`f311240e`）。実行時証跡が取れるまで実証済みと記録しない
- P3 同時修正: renew の送信後時計再取得・旧期限内再確認、NBSP 等の空白判定（`isWhitespace || isSpaceChar`）、テスト 3 ケース、シナリオの期限計算（`startedAt + remainingMs`）・到達不能分岐整理・`budgetMs` 20 分・B 発火中の Bot2 対照・委譲明記

### 再パトロール（4 体・全員 PASS、`P0=0 / P1=0 / P2=0 / P3=5`）

| 再パトロール | 担当 | 対象 | 判定 | P2 | P3 | 記録 |
|---|---|---|---|---:|---:|---|
| A | ember-patrol | 仲裁コア修正 | PASS | 0 | 1 | [A-recheck](2026-12-19-B-272-patrol-A-recheck.md) |
| B | ember-patrol | Core 配線修正 | PASS | 0 | 1 | [B-recheck](2026-12-19-B-272-patrol-B-recheck.md) |
| C | ember-patrol | Raid テスト修正 | PASS | 0 | 0 | [C-recheck](2026-12-19-B-272-patrol-C-recheck.md) |
| D | Savant 1.4 Free Max | L6 シナリオ修正 | PASS | 0 | 3 | [D-recheck](2026-12-19-B-272-patrol-D-recheck.md) |

サマリ: `docs/audits/2026-12-19-B-272-patrol-recheck-summary.md`。初回 P2 6 件はすべて解消（D-2 は未実施を台帳に明記）。

### 残置 P3（5 件・修正任意）

- A: `ActionBarArbiterTest` のメイン経路で `states.clear()` を `stateCount()==0` で直接検証する assert が未追加（検証の穴のみ）
- B: Registrar の実登録・解除と `defaultPublisher` の実送信成功／`NOT_SENT`／`UNKNOWN` はサーバー必須で単体未検証（ライブ検証で確認）
- D-1: シナリオの非空パケット確認が A/B 文言に未紐付け＋`markB1` 位置（A 遅着が B 区間判定に入り得る）
- D-2: `statusBot2DuringB` の RCON 遅延で対照が真空になり得る（パケット側 0 件と併用のため実害小）
- D-3: L6 実装レポートの旧記述（8 分・100ms・`polledAt` 基準）→ 冒頭に注記を追記済み

初回パトロールから継続の残置 P3: LinkageError ログ水準の不統一（Mob のみ WARNING）、Mob の `getPluginManager()` null チェックなし、Billiard/Roulette の helper 削除に伴う Core 非配置時の `isOnline()` ガード消失（呼び出し元はオンライン確認済み）、承認済み 2 件以外の動的空送信抑制、空白判定の 4 箇所複写、`ComboMacroTest` の反射依存、L6 旧 A renew/release 等は L0 単体テストへ委譲。

---

## 4. ライブ・実クライアント・隔離検証（2026-12-19 実施）

### 4.1 2-Bot ライブ検証（PASS）

- 枠: `slot-3`（`%LOCALAPPDATA%\fugu-verify\slot-3`）、coord lease `lease-0743c77d5524`（取得 13:13:38 JST / expires 14:23:38 JST、終了・復元確認後に release。証跡 JSON の `coordLeaseId` は `-NoCoord` 実行のため空）。検証ビルドは本ブランチのビルド JAR 13 本（`FuguCore` ＋移行 12 モジュール）を配置前バックアップのうえ手動配置（`stage-prod-26.2.ps1` は manifest の `fugu-core-plugin` SHA 不一致で preflight 失敗するため、B-209 の前例に倣い手動配置）。
- **`b272-actionbar-arbiter` 2 回連続 PASS**（証跡: `docs/audits/2026-12-19-B-272-evidence/live-test-b272-run1.json` / `-run2.json` ＋各スクショ PNG）:
  - Run1 `20261219-132411-custom-p46624`: pass=true / 9/9 ステップ / 67,054ms / `fuguOrViaErrorCount=0` / newErrorCount=1（既知の FuguProposalBridge DEVELOPMENT secret 警告のみ）。A: `[ActionBar] 仲裁所有者: FuguCombat / リース: L-22 / 残り 1890ms（有効）`・`packetA=生活モード`。B: `FuguPlayerUx / L-23 / 残り 1835ms`・`packetB=ウシを優しくなでた！ ♥`・Bot2 NONE・A 推定期限 `1797654289316` > B `polledAt=1797654288173`。期限後 NONE。権限あり/なし・コンソール・オフライン/未存在を確認。
  - Run2 `20261219-132603-custom-p21692`: pass=true / 9/9 ステップ / 65,816ms / `fuguOrViaErrorCount=0` / newErrorCount=1（同上）。
  - 送信記録（両 Run 共通傾向）: A 区間 Bot1 count=1（非空 1・空 0）／Bot2 count=0、B 区間 Bot1 count=1（非空 1・空 0）／Bot2 count=0、累計 Bot1 count=2（非空 2・空 0）／Bot2 count=0。
  - 各 Run 終了時: `server.properties` SHA-256 `24bc1b0b…fbe4e1` 前後一致、`ops.json` SHA-256 `b61550b2…6f287a` 前後一致、Via JAR 削除確認。
- **既存回帰 `b173-raid-abyss-events` 2 回連続 PASS**（証跡: `.../live-test-reg-b173-run1.json` / `-run2.json` ＋各 6 PNG。当該シナリオは b257 レーンで最近 2 回連続 PASS したものと同一 SHA）:
  - Run1 `20261219-132739-custom-p17828`: pass=true / 5/5 ステップ / 98,430ms / `fuguOrViaErrorCount=0` / newErrorCount=1。
  - Run2 `20261219-132949-custom-p45604`: pass=true / 5/5 ステップ / 103,327ms / `fuguOrViaErrorCount=0` / newErrorCount=1。
- 検証後復元: 配置前バックアップから JAR 13 本を復元し事前ハッシュと全一致（mismatch=0）、Fugu JAR 目録は配置前と完全一致、`server.properties`/`ops.json` は既知ハッシュ一致、marker なし、ports 1125/25577 非 listen、lease 解放済み。`slot-1`/`slot-2`・本番は未使用。
- 補足: 初回 Run は worktree の `distribution/live-test/node_modules` 不在のため `npm ci` が実行され 7 分を要した（2 回目以降は不要）。

### 4.2 実クライアント検証＋独立 Visual QA（PASS）

- 資源: `slot-3`（上記）＋ `gui-client` lease `lease-2726fcad3c4d`（取得 13:32:10 JST / expires 14:07:10 JST、終了後 release）。実 Minecraft 26.2 クライアント＋Fabric Companion＋clientBot（`real-client-test.ps1 -RequireCompanion`）。全 Run で `COMPANION_GATE verified=True gateConfigured accepted`・`fuguErrors=0`、FuguCore config/`server.properties`/`ops.json` SHA 前後一致。
- **専用シナリオ `b272-actionbar` 2 回連続 PASS**（新規 `ActionBarArbiterBotScenario.java`＋`FuguClientBotMod` 登録。証跡: `docs/audits/2026-12-19-B-272-evidence/real-b272-run1/`・`real-b272-run2/`）:
  - Run1 `20261219-133219-slot-3-p40824-b272-actionbar`: report pass=true / 26,803ms / 8 screenshots / `quickPetSent=true` / 牛距離 3.00m / セットアップ→A 間隔 11,500ms。連続フレーム 10fps（`FUGU_BOT_FRAMES_DIR`・`FUGU_BOT_FRAMES_FPS=10`・errors=0）166 枚 → 5.8 秒アニメーション WebP（`b272-actionbar-run1-5.8s.webp` 421,700 B・RIFF/WEBP VP8X anim）＋ 12 コマコンタクトシート PNG を生成（フレーム記録の `frames-capture-summary.txt`・`frames-timing.tsv` を証跡へ同梱）。`aSentElapsedMs=19631`・`bQuickElapsedMs=22215`（差 2,584ms のため実クライアント画面での B 上書きは A のサーバーリース期限内ではなかった。リース期限内の後勝ちは 2-Bot 側 Run で管理コマンドにより確認済み）。
  - Run2 `20261219-133350-slot-3-p45352-b272-actionbar`: report pass=true / 26,643ms / 8 screenshots / `quickPetSent=true`。
- **独立 Visual QA**（`gemini-4-neon-high`・harness_bus_call_agy・画像入力）: **PASS** `P0=0/P1=0/P2=0/P3=2`。Run1/Run2 全 16 枚＋コンタクトシートを目視: `01_before` 空 → `02/03` 「生活モード」（AQUA）→ `04-06` 「ウシを優しくなでた！ ♥」（LIGHT_PURPLE・A 同時表示なし）→ `07/08` 自然フェード後空・安定。P3 は依頼文の HP 表記差と桃色文字のコントラスト感のみ。WebP のアニメ再生はビューア仕様で未確認（コンタクトシートで遷移確認済み）。詳細: `docs/audits/2026-12-19-B-272-visual-qa.md`。
- 実クライアント固有の仕様確認: 実 Companion は `fugu:pet_emote_s2c` を登録するため Mineflayer 用バニラ double-tap フォールバック（`!hasEmoteChannel` ゲート）は発火しない。シナリオは同一サーバー処理（`performWildOrMountPetting` → `ActionBarOutbox.show("FuguPlayerUx", ...)`）へ 3 層（ダブルタップ／素手ホールド 16tick／`PetNetworking` QUICK_PET）を重ねて到達を試みる構成とし（実 Companion ではダブルタップ層は `!hasEmoteChannel` ゲートで発火せず、ホールド＋QUICK_PET 層が到達）、Run1/Run2 とも `quickPetSent=true`・画面に B 表示を確認。なお `report.json` の `trigger_b` ステップ詳細文言は「overwrites A within 2s lease」と固定だが、実測 `aToQuickMs` は Run1 2,584ms・Run2 2,556ms でリース超過後の上書きであり、文言と metrics の不整合は検証ツールの軽微な既知事項（P2・判定に影響なし）。
- **既存代表 `raid-reborn` 2 回連続 PASS**（証跡: `.../real-raid-reborn-run1/`・`real-raid-reborn-run2/`）:
  - Run1 `20261219-133508-slot-3-p14788-raid-reborn`: report pass=true / 12 ステップ / 46,293ms / 10 screenshots。
  - Run2 `20261219-133727-slot-3-p37988-raid-reborn`: report pass=true / 12 ステップ / 47,700ms / 10 screenshots。

### 4.3 Core 非配置構成スモーク（FAIL＝1/4 実証）

- パトロール D-2 / 台帳 §5 3b 対応。隔離 ephemeral（`%LOCALAPPDATA%\Temp\opencode\b272-core-absent-smoke`: 準備時は `paper.jar`＋対象 4 JAR のみ・`FuguCore.jar` なし。実行中は live-test が ViaVersion/ViaBackwards 2 JAR を一時追加し終了時削除＝実行時 plugins 6 JAR、ports 1127/25579・終了後削除）で `b272-core-absent-smoke` を実行 → exit 1 / `pass=false` / 129,773ms / `fuguOrViaErrorCount=17`。証跡: `docs/audits/2026-12-19-B-272-evidence/core-absent-smoke/`（JSON＋latest.log）。
- **FuguRaid のみ PASS**: enable 成功（`HubPanelProvider`/`MapEventProvider` はガードで skip）、`/raid test 12345` → `/raid map` → リフト盤右クリックで非空アクションバー **10 件**（例 `▲ 2F へ上昇 [░░░░░░░░░░] 2.0s`）・`emptyInWindow=0`。FuguCore.jar 不在＋actionbar API 不在の実構成で Compat 直接 one-shot を実行時実証。
- **FuguPotions FAIL**: `NoClassDefFoundError: dev/fugu/api/trader/TraderEquipmentProvider`（`FuguPotionsPlugin.onEnable:52`）で enable 失敗。
- **FuguLounge FAIL**: `NoClassDefFoundError: dev/fugu/contracts/ids/AccountId`（`LoungeEconomy.<clinit>:31` → `FuguLoungePlugin.onEnable:116`）で enable 失敗。
- **FuguMobBridge FAIL**: enable 成功するも 15 秒周期の `CrazyPackSpawner.spawnPack:204` が `NoClassDefFoundError: dev/fugu/api/difficulty/ServerDayQuery` で例外、90 秒観測でアクションバー 0 件。
- 原因は `FuguCore.jar` が唯一の供給元である `fugu-core-api`/`fugu-contracts` への **B-272 以前からの非アクションバー依存**（設計メモ §2.2 の想定内。git blame で登録時期が B-272 以前であることを確認）。B-272 の変更に起因しない。**「Core 非配置構成で 4 モジュール動作」とは記録しない**（1/4 実証、3/4 は既存依存により不可）。設計メモ §7.1 の検証項目「Core 非配置で任意依存 4 本がロードでき」は未達。3 モジュールの Compat 直接経路は各モジュールの Compat 単体テスト（`RaidActionBarCompatTest`・`PotionsActionBarCompatTest`・`LoungeActionBarCompatTest`・`MobActionBarCompatTest`、seam 強制）・静的検査で検証済み。
- 付随: 隔離スクリプトが LF のみの改行で Windows PowerShell 5.1 に誤解釈されたため CRLF へ変換して実行（製品コード非影響）。RCON `plugins` の文字列包含による `enabledByPlugins` は無効プラグイン名も拾う粗さがあるが、`enabledByLog` は正しく false で最終判定は実態どおり FAIL。詳細: `docs/audits/2026-12-19-B-272-core-absent-smoke-report.md`。

### 4.4 未実施・別承認待ち（「検証済み」に含めない）

1. **統合・`main` マージ・CLOSED 化**: main 取り込み・統合修正・16 モジュール再テスト・統合再パトロール 4 体までは §4.6 で実施済み。`main` へのマージ、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新、計画書 CLOSED 化は統合・別承認の最終段（本書は作業ブランチで編集し、`STATUS`/`NEXT-CONTEXT` は `main` 側で更新）。
2. **B-270 の再監査・着工**: 本バッチは B-270 を解除しない。実対象と同じ承認済み構成での全経路排他性・実画面・正規サービス世代の確認と、B-270 正本の改訂・別監査・別承認が別途必要。
3. **統合で追加移行した 6 経路（cooking 2・potions 3・crafting 1）の実機確認**: 既存の 2-Bot・実クライアント検証は統合前コード（`a621a924` 時点）に対するもので、main 追加分 6 経路は対象外（コード・単体テスト・静的検査・独立再パトロール済み）。実画面確認は統合後の別承認事項。

### 4.5 独立検証パトロール（新規検証ツール・記録整合性）

- **検証パトロール A**（`ember-patrol`・実クライアント検証ツール・証跡整合性・Read-Only）: **PASS** `P0=0/P1=0/P2=1/P3=6` — [patrol-verify-A](2026-12-19-B-272-patrol-verify-A.md)。P2 はシナリオの `trigger_b` ステップ詳細固定文言と実測（`aToQuickMs` 2,584/2,556ms）の不整合（既知・判定影響なし・本文に明記）。P3 は証跡メタ同梱・文言修正・実装レポート注記済み／残置あり。
- **検証パトロール B**（Savant 1.4 Free Max・Core 非配置スモーク・記録整合性・Read-Only）: **PASS** `P0=0/P1=0/P2=0/P3=7` — [patrol-verify-B](2026-12-19-B-272-patrol-verify-B.md)。記録面の P3（Via 2 JAR 一時追加の明記、§7.1 未達の併記、Compat 単体テスト名、lease 情報）は反映済み。スクリプトの `$BuildDirName` 固定は `fugu-env.ps1` からの動的解決へ修正（構文解析 PASS）。シナリオ regex の広さは残置明記。

### 4.6 main 取り込み・統合修正・統合再検証（2026-12-19 実施・PASS）

- **取り込み**: `main` `17073a3f`（21 コミット先行：B-268-BOSS-LIFE・B-281・B-276・B-274・B-251 補完 等）を自動マージ（衝突なし、マージコミット `17052594`、merge-base `b58228c0`）。`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は main の内容を保持（main と同一）。
- **統合で必要になった追加移行**: main 追加コードに直接 `sendActionBar` が 6 箇所あったため既存移行先へ置換（`a58da75e`）— cooking `StationListener` 2 件（`ActionBarOutbox.show("FuguCooking", ...)`）、potions `AlchemyCauldronManager` 3 件（`PotionsActionBarCompat.show("FuguPotions", ...)`）、crafting `BossToolCraftListener` 1 件（`ActionBarOutbox.show("FuguCrafting", ...)`、`FuguCrafting` は 14 番目 owner）。再パトロール B の P2（`BossToolCraftListener` の `LinkageError` 捕捉漏れ）を `catch (RuntimeException | LinkageError)` へ修正（`8a18ae39`、crafting 169 件再 PASS）。詳細: [merge-integration-report](2026-12-19-B-272-merge-integration-report.md)。
- **統合後不変条件**: 非テストソースの直接 `.sendActionBar(` は `PaperActionBarService`＋Compat 4 の計 5 箇所のみ。show 総数 327（Outbox 221＝呼出し元 217＋Link 内部 4、Compat 系 106・60 ファイル）。main 新機能の損失 0、ブランチ専用 193 ファイルの差分 0、削除 0。
- **統合再テスト**: 16 モジュール（core-api / core-plugin / combat / cooking / crafting / raid / potions / lounge / fishing / gacha / rpg / life / player-ux / market / auction / mob-bridge）を `--rerun-tasks --no-daemon` → **BUILD SUCCESSFUL（2m42s）、4,158 tests / failures=0 / errors=0 / skipped=1**（既知 `PlayerdataPathsTest` のみ）。ログ: `docs/audits/2026-12-19-B-272-post-merge-unit-test.log`。修正後 crafting 単体 169 件も再 PASS。
- **統合再パトロール 4 体**（A cooking・B potions/crafting・C マージ全体・D 包括監査）: **4/4 PASS** `P0=0/P1=0/P2=0`（B の P2 1 件は修正済み、残置 P3 9 件は記録・対応済み）。記録: [サマリ](2026-12-19-B-272-post-merge-patrol-summary.md)・`post-merge-patrol-A〜D.md`。
- **main 再進行（B-275 統合 `275d32de`）の再取り込み**: `main` が B-275 統合で進んだため再度取り込み（マージ `1a60f573`、main 親 `275d32de`、merge-base `92725b34` の前回 main 取り込み状態から main 側 17 コミット）。競合は 4 ファイルの import 行のみ（`CombatModeService`・`SkillService`・`WarriorSkillExecutor`・`HuntBossKit`）で、両側 import を併記して解消（main 新機能の損失なし）。main 側 B-275 追加分に新規 `sendActionBar` は 0 件で、マージ後の直接送信は 5 箇所のみを維持。
- **B-275 取り込み後 統合再テスト**: 16 モジュール `--rerun-tasks --no-daemon` → **BUILD SUCCESSFUL（2m45s）、4,279 tests / failures=0 / errors=0 / skipped=1**（既知 `PlayerdataPathsTest` のみ。B-275 の追加テスト含む: core-api 278・core-plugin 375・combat 311・cooking 317・crafting 169・raid 629・potions 103・lounge 457・fishing 85・gacha 264・rpg 375・life 461・player-ux 179・market 134・auction 51・mob-bridge 91）。ログ: `docs/audits/2026-12-19-B-272-post-b275-merge-unit-test.log`。
- **main 統合**: merge リース `lease-80a332735432`（`ses_d743adcafffej0wUBxywdtZ6Ff`）を取得し、`main` へ `--no-ff` マージ → **main 統合コミット `c5158397`**（`merge(B-272): アクションバー仲裁基盤（全13モジュール移行・統合修正・検証完了）`）。main の他レーン未コミット 6 件（B-260 計画書・未追跡監査メモ等）は未接触・非重複で残置。docs コミットで `STATUS.md`/`NEXT-CONTEXT.md` 更新・計画書 CLOSED 化・本検証記録更新を実施。リース解放済み。

---

## 5. 保護・未接触

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 Gateway/playit/DB、`secrets/`・`*.secret`・`ai-worker/`、人 OP 名 5 名、他レーン計画書は未接触。
- 検証ボットは `fugubot1`/`fugubot2`（2-Bot ライブ）、`fugubot1`（実クライアント）、オフライン照会の名前 `fugubot3`（RCON 照会のみ・未参加）。実人 OP 名・本番・`pins.json`・秘密は未接触。検証は `slot-3`（lease 確保・復元確認・解放済み）と隔離 ephemeral（`%TEMP%` 配下、実行後削除）のみで、他レーンの Java/Paper プロセスは停止していない。レーン登録は B-272（`ses_d743adcafffej0wUBxywdtZ6Ff`）。
- 重複レーン（b257 / b251 / b271）は稼働中で、本バッチはユーザー承認の案 B として各モジュールの置換・import・空送信削除・L0 配線の最小差分で先行した。統合時に順次調整する。
- **統合時追補（2026-12-19 main 取り込み `17073a3f`）**: main 取り込みで追加された直接送信 6 件（cooking 2・potions 3・crafting 1）を追加移行し、`FuguCrafting` を 14 番目の owner として追加（詳細は `docs/audits/2026-12-19-B-272-merge-integration-report.md`）。実測 show 総数は 327（Outbox 221＝呼出し元 217＋ArbiterLink 内部 4、Compat 系 106）。台帳 §4.5 の「互換境界 107 置換」は lounge の helper 2 削除・集約（23→19）等により直接呼び出しは 103（Raid 42・Potions 41・Lounge 19・MobBridge 1）で、Link 内部等を含む show 総数と台帳件数の差はこの集約による（要注記 P3）。統合後の直接送信は `PaperActionBarService`＋Compat 4 の計 5 箇所のみ。

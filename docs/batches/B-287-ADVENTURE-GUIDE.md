# B-287: 冒険ガイド — 必須プラグイン相互連携チュートリアル導線＋カスタム実績7章

- **作成日**: 2026-12-19
- **状態**: `CLOSED`（2026-12-19 実装・検証完了、コミット `bdcdd5ab`。2026-12-20 `main` を取り込み manifest・real-client-test 競合解消のうえ **`main` 統合済み `f37d492d`**）
- **ブランチ / Worktree / レーン**: `feat/b287-tutorial-guide` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b287-tutorial-guide` / `ses_d72a229faffeDu4Ih2uxhl6SBa`
- **技術設計正本**: [docs/audits/2026-12-19-B-287-tutorial-guide-design.md](../audits/2026-12-19-B-287-tutorial-guide-design.md)
- **参照**: [docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) / [docs/ops/LIVE-TEST.md](../ops/LIVE-TEST.md) / [docs/ops/VISUAL-CHECKS.md](../ops/VISUAL-CHECKS.md) / [docs/batches/README.md](README.md)
- **基準**: `main` `6509c10b`

---

## 1. 状態・位置づけ

ユーザー要望「各必須プラグインを相互に繋いでチュートリアル的導線を作りたい／行動を過剰に制限したくない／マイクラの実績を新しく作りつつ今ある導線も活かしたい」に対する新規バッチ。既存の B-239 オンボーディング（ようこそ画面・3ステップHUD・初回トースト・入門報酬）、`/kasegi`、`/menu`、`/achievements` を土台に、**非強制・非制限の7章ガイド**と**カスタム実績タブ**を追加する。

ユーザー確定仕様（2026-12-19 質問ツール）:
- 対象範囲: **基盤＋全7章**（7章×3ステップ＋章完了）。
- 新実績: **28実績**（＋報酬対象外ルート1＝29ノード）。既存 `other` 既定（**1件＝300.00コイン＋Commonチケット1枚**）を適用。全章達成時 **8,400.00コイン＋Commonチケット28枚**。
- 表示: 実績新タブ＋`/guide`チェストGUI＋**Companion専用「冒険ガイド」画面**＋`/menu`・`/kasegi`導線＋既存 B-239 導線の活用。
- 既存 B-239 の表示・報酬（Common×3）は不変。**過去分の遡及なし**（全員ゼロから、全ステップ再実行可能な行動）。
- 稼働中レーンとファイル非重複で並行着手可。

---

## 2. ゴール / 非ゴール

### ゴール
1. **カスタム実績タブ「ふぐ冒険ガイド」**: `fugu:guide/root`（報酬対象外ルート）＋ 7章 ×（3ステップ＋章完了1）＝28実績を Paper 26.2 で登録し、サーバー側の成功イベントで criteria を付与。既存 `AchievementRewardService` 経由で 1件＝300C＋Commonチケット1枚が自動付与される（既存設定・既存コードの既定経路をそのまま利用）。`/achievements` で `guide` カテゴリが「冒険ガイド」として一覧・タブ補完される。
2. **ガイド進行基盤（`fugu-core-api`＋`fugu-player-ux`）**: `AdventureGuideSink`／`AdventureGuideSignals`／`AdventureGuideSteps`、`GuideCatalog`・`GuideState`・`GuideStore`（`plugins/FuguPlayerUx/guide.yml` schema 1）・`GuideService`（スレッド安全・冪等・遡及なし・障害分離）・`GuideAdvancementRegistrar`。
3. **ガイド表示**:
   - `/guide`（チェストGUI: 7章一覧・進捗・次の一歩・章詳細、表示専用）
   - `/guide ui`（Companion 専用 `AdventureGuideScreen`、`fugu:guide_s2c` `FGS1` v1、非ネオン MC UI v2）
   - `/guide status|next|help`（チャット）
   - `/menu`（settings に `adventure_guide`）・`/kasegi` WALK カードから導線
   - 既存 B-239 オンボーディング画面/HUD/トースト/報酬は不変
4. **全7章×3ステップの実配線（21ステップ）**: 設計メモ §3 の表どおり、各プラグインの成功点に `AdventureGuideSignals.markStep(...)` を1行挿入（プラグイン不在/ガイド無効時は no-op、既存処理を変えない）。
5. **検証シナリオ・証跡**: 2-Bot ライブ `b287-adventure-guide`、実クライアント `adventure-guide-ui`（スクリーンショット証跡）、既存 B-239 回帰、単体テスト全実行、独立パトロール4体、Visual QA。

### 非ゴール
- 既存 B-239 オンボーディングの3ステップ・ようこそ画面・トースト・入門報酬・設定の変更/置換。
- 既存バニラ実績報酬の額・対象・冪等キー・バックフィル仕様の変更（新カスタム実績は既存 `other` 既定に自然に乗るのみ）。
- 行動制限（順番強制・機能ロック・強制テレポート・強制画面・未達成ペナルティ）。
- FuguBlocks（stage-prod 未配備）・FuguTv（既定ゲート OFF）を必須ステップにする。
- 新規経済数値・確率・上限・倍率の変更。
- 本番配備・`pins.json`・本番 DB/`playerdata`・`secrets/`・人 OP 名・`docs/STATUS.md`／`docs/NEXT-CONTEXT.md` の作業ブランチ上での編集。

---

## 3. ロックした判断（安全契約・互換性制約）

1. **非制限**: ガイドは案内・記録・実績解除のみ。コマンド/移動/操作をロックしない。新規の自動ポップアップ・強制 HUD なし。`/guide` は表示と S2C 送信のみで任意コマンド実行機能を持たない。
2. **判定はサーバー正本・成功点のみ**: クライアント自己申告なし。既存プラグインの成功確定点で `AdventureGuideSignals.markStep` を呼ぶ。ガイド不在/無効/例外時は no-op（呼び出し元の処理を止めない・例外を投げない）。
3. **遡及なし**: 参加時・起動時に既存プラグイン状態（商人解放・クラス・実績等）をスキャンしてステップを埋めない。全21ステップは新規・既存どちらでも再実行可能な行動（設計メモ §3 の表で確定）。
4. **実績キー・報酬の互換性**:
   - キー: `fugu:guide/root`、`fugu:guide/<ch1..ch7>/<step>`（21）、`fugu:guide/<ch1..ch7>/goal`（7）。
   - ルートは `skip-roots` で報酬対象外。他28件は `categoryOf` が `guide` → `achievement-defaults.other`（300C＋Commonチケット1枚）にフォールバック。既存 `AchievementRewardConfig` の値・既存カテゴリ・既存実績の扱いは変更しない。
   - `/achievements`（`AchievementRewardService.categoryLabel`・`AchievementRewardCommand`・`AchievementGui`）に `guide` = 「冒険ガイド」を追加（GUI は6カテゴリが収まるようスロット調整）。
5. **永続化・冪等**: `plugins/FuguPlayerUx/guide.yml`（schema-version 1）。単一ライター async、temp+ATOMIC_MOVE、破損退避、`onDisable` flushSync。既達成ステップは no-op。保存済みで criteria 未付与の場合は参加時に再同期（報酬は既存 `achievement:<uuid>:<key>` 冪等キーで二重付与なし）。
6. **スレッド規律**: `markStep` は任意スレッドから安全（内部でメインスレッドへディスパッチ）。Bukkit API はメインスレッドのみ。ストアは単一ライター。メインスレッド I/O 禁止。
7. **障害分離**: ガイド初期化・実績登録失敗は `FuguPlayerUx` の他機能と既存オンボーディングを巻き込まない（try/catch 隔離・ログ）。`guide.enabled`（新規 config、既定 true）で停止可能。disable 時は実績を削除しない（進捗保護）。
8. **プロトコル**: `fugu:guide_s2c` = `[4B "FGS1"][1B version=1][4B len BE][UTF-8 JSON]` 最大16,384B。C2S なし。厳格 decode（件数・長さ・ID重複・アイコン/コマンド文字列検証・未知キー拒否）。
9. **UI 正本**: 新画面・チェスト GUI は `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` 準拠（石/木/羊皮紙・非ネオン・1.0x 日本語・`McUiPalette`/`McGuiChrome`・`reduceMotion` 対応・最小 360×226 で崩れない）。
10. **保護対象**: 本番 `26.2 - コピー`、`pins.json`、本番 DB/`playerdata`、`secrets/`、人 OP 名 5 名、`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は非接触。検証スロット内のテストデータ操作のみ許可。

---

## 4. 手順 / レーン分割（ファイル非重複）

実装は `ember-max`（Muse Ember 1.1/max）の並列サブエージェントへ委譲。各レーンの担当ファイルを重複させない。実装後に指揮官が統合ビルド・単体テスト・独立パトロール・ライブ/実クライアント検証を実施する。

### レーン A: 基盤（core-api＋player-ux）
- 担当: `fugu-core-api/src/main/java/dev/fugu/api/guide/**`（新規 `AdventureGuideSink`・`AdventureGuideSignals`・`AdventureGuideSteps`）、テスト、`fugu-player-ux/src/main/java/dev/fugu/playerux/guide/**`（新規 `GuideCatalog`・`GuideState`・`GuideStore`・`GuideService`・`GuideAdvancementRegistrar`・`GuideCommand`・`GuideChestGui`＋Listener・`GuideCompanionBridge`・`GuideWireCodec`）、`FuguPlayerUxPlugin.java` 配線、`plugin.yml`（`guide` コマンド・`fugu.guide.use`）、`config.yml`（`guide.enabled: true` 既定）、`OnboardingBukkitBridge.java`（`HUB_SHOWN` で `ch1/menu`）、`PetRpgService.java`（`performPetting`/`feedTreat` 成功で `ch7/pet`）、各テスト。
- 成果物: 上記の単体テスト（カタログ/ストア/サービス/実績JSON/コマンド/GUI/プロトコル/障害分離/遡及なし）、カスタム実績 JSON 形式の実機スパイク結果（最初に1ノードで登録→criteria→報酬を確認）。
- 注意: 既存 `onboarding` の挙動・文言・報酬・テストは不変（`OnboardingBukkitBridge` への追加は `HUB_SHOWN` 受信時の `markStep` 1呼び出しのみ）。`FuguPlayerUxPlugin` の既存初期化順・失敗隔離を崩さない。

### レーン B: Companion クライアント（protocol＋画面）
- 担当: `fugu-companion-client/src/main/java/dev/fugu/companion/client/guide/**`（新規 `GuideProtocolCodec`・`GuideSnapshot` 等）とテスト、`fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/guide/**`（新規 `GuideNetworking`・`AdventureGuideScreen`＋レイアウト計算の純ロジック）、Fabric クライアント初期化への登録、`fugu-companion-fabric/src/test/java/.../guide/**`、`fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/AdventureGuideUiBotScenario.java`（新規）＋`FuguClientBotMod.java` のディスパッチ追加。
- 契約: 設計メモ §4.2 の `fugu:guide_s2c` フレーム/JSON。サーバー側（レーン A）と field 名・上限を完全一致させる。`AdventureGuideScreen` は 7章一覧＋章詳細（3ステップ＋章ゴール）、進捗、次の一歩、ヒント・コマンド、スクロール、戻る/Esc、360×226 対応、非ネオン。`fuguErrors=0` を目標に既存ガード流儀へ従う。

### レーン C: Hub・Core 統合
- 担当: `fugu-command-hub`（`HubCatalog.java` に `adventure_guide` 追加＋`HubCatalogTest.java` 期待値更新、`EarningGuideCatalog.java` WALK ガイドカード＋テスト、`EarningGuideGui.java` の `open` で `ch1/kasegi`）、`fugu-core-plugin`（`AchievementRewardService.java` の `categoryLabel`＋`guide`、`AchievementRewardCommand.java` の `CATEGORIES`/help/tab、`AchievementGui.java` の6カテゴリ対応/スロット＋`guide` アイコン、各関連テスト、`LoginRewardCommand.java` の GUI 表示で `ch2/login`、`DailyChallengeCommand.java` の GUI 表示で `ch2/daily`、`AchievementGui.open` で `ch2/achievements`）。
- 注意: 既存 Hub エントリの ID・コマンド・権限・並びを壊さない。`HOME_RECOMMENDED` は不変（`onboarding_guide` 直後など `settings` に追加）。既存 `/kasegi` カードの文言・動作は不変。

### レーン D: 第1〜4章プラグインフック（Combat/Life/Cooking/Fishing）
- 担当: `fugu-combat`（`CombatModeService.setMode` 成功で `ch1/combat_mode`、`SkillService.cast` 成功で `ch4/combat_skill`）、`fugu-life`（`LifeActivityService.recordActivity` が `ACCEPTED` のとき `ch3/life`）、`fugu-cooking`（調理完了コールバック成功で `ch3/cook`）、`fugu-fishing`（`FishingGameplayService.deliverCaughtFish` 成功で `ch3/fish`）＋各最小テスト。
- 注意: フックは成功確定点のみ。処理順・課金・通知・キャンセル判定は不変。`markStep` の戻り値・例外に依存しない。既存テスト全実行。

### レーン E: 第4・5・7章プラグインフック（Rpg/Raid/Villager/Auction/Market）
- 担当: `fugu-rpg`（`HuntService.onDamage` 成功で `ch4/hunt_hit`、`HuntBossDefeatedEvent` 対象者へ `ch7/hunt_defeat`）、`fugu-raid`（`RaidRunService.onRunBuildReady` の入場者へ `ch4/raid_enter`）、`fugu-villager-bridge`（購入成功 `afterFixedBuy` ほか4系統＋売却成功 `afterPay` で `ch5/shop`）、`fugu-auction`（`AuctionHouseService.postListing` 成功で `ch5/auction`）、`fugu-market`（`MarketBroker` 買い/売り成立で `ch5/market`）＋各最小テスト。

### レーン F: 第6・7章プラグインフック（Gacha/Lounge/Jukebox/Enchant）
- 担当: `fugu-gacha`（`GachaPullService` 履歴記録成功で `ch6/gacha`）、`fugu-lounge`（`CoinTossManager` ソロ/対戦決着で `ch6/lounge`）、`fugu-jukebox`（`FuguJukeboxPlugin.openUiForPlayer` 成功で `ch6/jukebox`）、`fugu-enchant-bridge`（`ForgeSessionService.finalizeRun` で `outcome.isWin()` のとき `ch7/forge`）＋各最小テスト。

### レーン G: 検証シナリオ・配布物
- 担当: `distribution/live-test/scenarios/b287-adventure-guide.mjs`（新規 2-Bot ライブシナリオ）、必要なら `distribution/live-test/overlays/` の専用 overlay、`distribution/scripts/real-client-test.ps1` の `adventure-guide-ui` 分岐追加、`distribution/manifests/platform-s0-s3.json` の FuguCore sha256/deploymentId 更新（最終ビルド後）。`distribution/scripts/live-test.ps1` は原則変更不要（必要最小限）。
- 注意: 既存シナリオ・既存スクリプト分岐を壊さない。`real-client-test.ps1` は他レーンも触るため差分を最小限にし、既存関数・分岐を保持。

### 実装順序
1. レーン A がカスタム実績 JSON 形式を Paper 26.2 実機スパイクで確定（最小1ノード）→ レーン A/B/C 並行実装。
2. レーン D/E/F 並行実装（契約 `AdventureGuideSteps` の定数名は実装前に指揮官が固定し、各レーンへ同一仕様を渡す）。
3. レーン G 検証シナリオ作成（A/B/C の契約確定後）。
4. 統合ビルド・単体テスト全実行 → 独立パトロール4体 → 修正 → 再パトロール → 2-Bot ライブ2回連続 → 実クライアント2回連続＋スクショ → Visual QA → 検証記録 → 計画書 CLOSED → merge リース経由で統合。

---

## 5. 完了条件

1. **ビルド・単体テスト**: 変更全モジュール（§5-1 設計メモ記載の19モジュール）の `:test` 全実行で失敗0（既知環境依存2件のみ既知として記録）。`:fugu-companion-fabric:compileClientJava` / `compileClientBotJava`、`:fugu-life:verifyLifeArtifacts`、jar ビルド PASS。結果を `docs/audits/` に保存。
2. **カスタム実績の実機確認**: 起動後に29ノード登録、成就 criteria 付与で `PlayerAdvancementDoneEvent` 発火→既存報酬（300C＋Commonチケット1枚/件）付与、ルートは無報酬、章完了で追加1件、既存バニラ実績額不変。ライブログ/DB/残高で証拠化。
3. **新規 2-Bot ライブ `b287-adventure-guide`**: `slot-2`/`slot-3` 予約経由で **2回連続 PASS**。全21ステップのうちシナリオで到達可能な全ステップ（全章の代表〜全項目を目標、難しい準備は検証スロット内で RCON/コマンド準備）について、達成・冪等・遡及なし・章/全章完了・報酬を検証。実装難所でシナリオ到達不可の項目は未検証と明記し、単体テスト/実クライアントで代替範囲を明記（黙って省略しない）。
4. **実クライアント検証 `adventure-guide-ui -RequireCompanion`**: **2回連続 PASS**、`fuguErrors=0`、Companion ゲート検証、スロット復元 SHA 一致。スクリーンショット証跡（`/guide` チェスト GUI、章詳細、Companion 冒険ガイド画面、`/menu`、`/kasegi`、可能なら実績画面の新タブ）を `docs/audits/2026-12-19-B-287-evidence/` に保存。ゲーム内動作の主張はスクショ/実測ログがあるもののみ「検証済み」、ないものは「未検証」。
5. **既存回帰**: `b239-onboarding-and-quick-action` 回帰 PASS（既存オンボーディング不変）、既存関連単体テスト全 PASS。
6. **独立パトロール 4 体**: `ember-patrol`×3＋`subq-savant-1.4-free#max`×1（対象分割: ①基盤/API/サービス/実績登録・報酬 ②Companion プロトコル/画面/clientBot ③Hub/Core/生活・基本操作フック ④戦闘/経済/遊びフック・横断規律）。P0=0/P1=0（P2 は記録・必要なら修正）。初回指摘→修正→再パトロール合格。
7. **独立 Visual QA**: 画像入力モデル（例 `gemini-4-neon-high`）でスクショ確認、P0/P1=0（再判定 PASS）。
8. **記録・統合**: `docs/audits/2026-12-19-B-287-verification.md`（実行コマンド・結果・証跡・未検証・既知制約）、計画書 CLOSED 化。`main` 統合は `fugu-coord.ps1 acquire -Resources merge`＋`check-main-clean` 経由、統合後に `docs/STATUS.md`/`docs/NEXT-CONTEXT.md` 更新。保護対象非接触。

---

## 6. 実装チャットへの依頼文

```
B-287「冒険ガイド（必須プラグイン相互連携チュートリアル＋カスタム実績7章）」の実装を担当レーンごとにお願いします。
正本: docs/audits/2026-12-19-B-287-tutorial-guide-design.md と docs/batches/B-287-ADVENTURE-GUIDE.md。
ユーザー確定: 全7章×3ステップ＋章完了＝28実績（既存other既定=1件300C+Commonチケット1枚、全章合計8,400C+28枚）、ルートfugu:guide/rootは報酬対象外、遡及なし（全員ゼロから・再実行可能な成功行動のみ）、既存B-239オンボーディングは不変、非強制・非制限（ロック/強制テレポート/強制画面/任意コマンド実行なし）。
担当ファイルはレーンA〜Gで重複させないこと。ガイド不在・無効・例外時はプラグインの既存処理を止めない（AdventureGuideSignals.markStepはno-op契約）。Bukkit APIはメインスレッドのみ、guide.ymlは単一ライター・atomic・flushSync、既達成はno-op、既存報酬の金額/対象/冪等キーは変えない。
カスタム実績JSONは最初にPaper 26.2実機で最小1ノードのスパイク（loadAdvancement→awardCriteria→PlayerAdvancementDoneEvent→300C+Commonチケット1枚）を確認してから29ノードへ展開すること。
完了時は変更ファイル一覧・単体テスト実行結果（ログ保存先）・未解決事項を日本語で報告。自己検証はせず、独立パトロール・ライブ・実クライアント検証は指揮官が手配します。
```

---

## 7. 完了記録（2026-12-19）

- **状態**: `CLOSED`（実装・検証完了。2026-12-20 `main` 取り込み・競合解消のうえ **`main` 統合済み `f37d492d`**）
- **単体テスト**: 全19モジュール `cleanTest`→`test` → **6,082 tests / failures 0 / errors 0 / skipped 1（既知）**、`compileClientJava`・`compileClientBotJava`・`:fugu-life:verifyLifeArtifacts` PASS（統合前）。`main` 取り込み後の統合ツリーでも **6,602 tests / failures 0 / errors 0 / skipped 2**・同タスク PASS。ログ: [2026-12-19-B-287-unit-tests.txt](../audits/2026-12-19-B-287-unit-tests.txt)
- **独立パトロール**: 第1回4体（P1=2/P2=11）→ Fix-1〜4 → 再パトロール4体 **全PASS（P0=0/P1=0）** → 追補パトロール **PASS**。記録: [第1回](../audits/2026-12-19-B-287-patrol-1.md) / [第2回](../audits/2026-12-19-B-287-patrol-2.md)
- **2-Botライブ**: `b287-adventure-guide` on `slot-3` **fresh→persisted 2回連続 PASS**（最終コード、`fuguVia=0`）。証跡: [2026-12-19-B-287-evidence/](../audits/2026-12-19-B-287-evidence/)
- **実クライアント**: `adventure-guide-ui -RequireCompanion` **2回連続 PASS**（`reportPass=true` / `fuguErrors=0` / 7枚×2、Companionゲート検証、スロット復元一致）。証跡: [real-client-run1](../audits/2026-12-19-B-287-evidence/real-client-run1/report.json) / [real-client-run2](../audits/2026-12-19-B-287-evidence/real-client-run2/report.json)
- **独立 Visual QA**: 初回FAIL（P1=3）→ 修正（章詳細タイトル濃色化・`/menu settings`・撮影前カーソル退避）→ **再判定 PASS（P0=0/P1=0/P2=2/P3=2）**。記録: [2026-12-19-B-287-visual-qa.md](../audits/2026-12-19-B-287-visual-qa.md)
- **既存回帰**: `b239-onboarding-and-quick-action`（auto）PASS（`fuguVia=0`）。証跡: [b239-regression.json](../audits/2026-12-19-B-287-evidence/b239-regression.json)
- **詳細・未検証/残置**: [2026-12-19-B-287-verification.md](../audits/2026-12-19-B-287-verification.md)
- **最終監査官（Dot監査）**: 計画書提出受付ID `387a6b64032e574944cf9c19bb1deb9ab770a0985ddead85dbc66c9d191a6f00`（queued）。実装・検証期間中の結果確認では未返却（`not_returned`）。
- **未検証（明示）**: 実績画面の新タブ外観（撮影SKIP）、実スクロール操作（コンテンツ収まりSKIP）、最小360×226実写、ライブ任意5ステップ（`ch3/cook`, `ch3/life`, `ch4/raid_enter`, `ch5/shop`, `ch7/pet`）の実到達、ユーザー実機手触り・最終目視。
- **保護対象**: 本番・`pins.json`・本番DB・`secrets/`・人OP名は非接触。`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` は作業ブランチでは未編集、2026-12-20 の `main` 統合後に B-287 項目のみ追記。
- **main統合（2026-12-20）**: `main` `60319cb5` を取り込み、競合2件（`distribution/manifests/platform-s0-s3.json`・`distribution/scripts/real-client-test.ps1`）を解消（feature 側マージ `d1cf5169`）。統合後ビルドの FuguCore sha256 `f76d5409…` / deploymentId `46b047bd…` へ manifest 更新。`main` へ `--no-ff` 統合 **`f37d492d`**、merge リース `lease-bd0f06021e21` 解放。

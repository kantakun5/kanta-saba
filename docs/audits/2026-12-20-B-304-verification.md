# B-304 検証・独立パトロール記録（冒険者広場 — 専用チュートリアル・拠点ワールド `fugu_hub` 自動構築 ＋ 全7章トリガー施設網羅）

- **状態**: `CLOSED PASS`（2026-12-21）
- **検証日**: 2026-12-20〜2026-12-21
- **計画書**: [B-304-ADVENTURE-HUB-PLAZA.md](../batches/B-304-ADVENTURE-HUB-PLAZA.md)
- **技術設計正本**: [2026-12-20-B-304-adventure-hub-plaza-design.md](2026-12-20-B-304-adventure-hub-plaza-design.md)（特に §1.2・§2 全30項目マトリクス）
- **計画パトロール＆Dot監査記録**: [2026-12-20-B-304-plan-patrol.md](2026-12-20-B-304-plan-patrol.md)（Dot静的文書監査 受付 `f13a808f78f781fca73702186e6d12ee576216d6f0000836a3ddfe67c66a5e0d` R1〜R3 全件反映済み）
- **コードパトロール記録**: [2026-12-20-B-304-patrol.md](2026-12-20-B-304-patrol.md)
- **Visual QA 記録**: [2026-12-20-B-304-visual-qa.md](2026-12-20-B-304-visual-qa.md)
- **単体テスト束縛ログ**: [2026-12-20-B-304-unit-tests.log](2026-12-20-B-304-unit-tests.log)
- **証跡ディレクトリ**: [2026-12-20-B-304-evidence/](2026-12-20-B-304-evidence/)
- **基準 `main`**: `7e027be4`（`B-271`・`B-296`・`B-302`・`B-305`・`B-307`・`B-308`・`B-309`・`B-310`・`B-312`・`B-243d-2` 統合済み）
- **作業ブランチ / Worktree**: `feat/b304-adventure-hub-plaza` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b304-adventure-hub-plaza`
- **`main` 統合コミット**: `e7da0c52`（作業ブランチコミット `4faf6478`）
- **対象リリース段階（B-307 4段階フロー）**: **Stage 1（検証環境＋隔離検証スロット `slot-3` での確認・問題解消＋設定 SHA-256 完全復元）**。設定既定は `plaza.enabled: false`。Stage 2（ベータ統合パック作成）・Stage 3（実 `Desktop\26.2 beta` への反映・`plaza.enabled: true` 有効化）・Stage 4（本番配備）はユーザー明示指示時に別段階で実施する。

---

## 1. 保護境界・非接触確認

- **本番サーバー**: `C:\Users\12100f\Desktop\26.2 - コピー` 一切未接触。
- **実ベータ環境**: `C:\Users\12100f\Desktop\26.2 beta` 一切未接触。
- **人間用検証環境**: `C:\Users\12100f\Desktop\26.2`（`slot-1`）一切未接触。使用した検証スロットは隔離用 `slot-3`（`%LOCALAPPDATA%\fugu-verify\slot-3`、Paper ポート `1125`）のみ。
- **配布ピン**: `distribution/client-installer/pins.json` 未接触。
- **本番プレイヤーデータ・秘密**: 本番プレイヤーDB・`playerdata`・`bags.yml` のコピー／上書き／移行なし。`secrets/`・`*.secret`・`ai-worker/`・APIキー・webhook 非接触。
- **OP 名保護**: ボットは `fugubot1` / `fugubot2` のみ使用。人OP名5名（`kanntakun05` / `poterian0818` / `kantatest` / `sato` / `ttmhs417`）不使用。
- **作業ブランチ上の記録制限**: `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 未編集。変更はバッチ計画書・`docs/audits/`・対象12モジュールのコード／テスト・検証シナリオ／撮影ハーネスに限定。

---

## 2. 単体テスト・ビルド＆ボット隔離検証

- **束縛ログ**: [2026-12-20-B-304-unit-tests.log](2026-12-20-B-304-unit-tests.log)（先頭ヘッダ `TIMESTAMP_UTC=2026-12-20T18:17:21.921668+00:00` / `BASE_HEAD=7e027be4e6df76cbffea1cda3c677646746a3a0c` / `GRADLE_EXIT=0` / `SWAP_EXIT=0`）
- **結果**: 変更全12モジュール **合計 `427 suites / 3,691 tests / failures 0 / errors 0 / skipped 11`**、`BUILD SUCCESSFUL`。`config-swap.mjs selftest ok`。なお当該集計値（`427 suites / 3,691 tests / failures 0 / errors 0 / skipped 11`）は、`2026-12-20-B-304-unit-tests.log` の `--rerun-tasks` 実行（`GRADLE_EXIT=0` / `BUILD SUCCESSFUL`）時に生成された各モジュール JUnit XML レポートの集計値である。

| モジュール | suites / tests | 備考 |
|---|---|---|
| `fugu-core-api` | 46 / 354 | |
| `fugu-player-ux` | 47 / 604 | skipped 8 |
| `fugu-command-hub` | 15 / 91 | |
| `fugu-companion-fabric` | 97 / 689 | `compileClientJava` / `compileClientBotJava` 含む全ビルド PASS |
| `fugu-villager-bridge` | 40 / 355 | skipped 3 |
| `fugu-cooking` | 36 / 457 | |
| `fugu-lounge` | 55 / 476 | |
| `fugu-potions` | 17 / 146 | |
| `fugu-trade` | 5 / 45 | |
| `fugu-auction` | 8 / 58 | |
| `fugu-sign-shop` | 20 / 110 | |
| `fugu-enchant-bridge` | 41 / 306 | |

- **Companion JAR ボット隔離**: `FuguCompanion-0.1.6-S9.jar`（17,791,324 bytes、`SHA256=6C4523D6E34C2FA7BA21FC382B861F4412B682DA0537AB604C53DD809539008A`、`BOT_HITS=0`、`JIJ_BOT_HITS=0`）。

| ステージ済みプラグイン JAR | バイト数 | SHA-256 |
|---|---|---|
| `FuguCore.jar` | 18,566,781 | `7B3975A7E6E4A8D9A3812B00460FBEA7447B03E6563E928947AF0111E7D0DE98` |
| `FuguPlayerUx.jar` | 1,043,082 | `914C7AD2ACC0B39ED21BAAE3CB4F75F7DED02F0D86577973DB3295D01B8A748F` |
| `FuguCommandHub.jar` | 180,676 | `165950859259D32C5D9CDFC5483C676F76BB7C0863C8A8CBF92A81224C22B702` |
| `FuguVillagerBridge.jar` | 657,939 | `B197852741943DDADB65C16180AC33A019684511F4BCB2B4A5BF68C27072CB95` |
| `FuguCooking.jar` | 959,654 | `60A56E09DDB807AA2E1F07DA124FEF300B0E5B8ACC61C6FAA67F8A2CCE97B1A1` |
| `FuguLounge.jar` | 1,284,936 | `1979C3E7711B4A4FAD929C57C9D44E17B7B4B7312B7BB5FA9C75644523BDD01F` |
| `FuguPotions.jar` | 382,719 | `C7A035ACC4D2B06FC6E7D2B82C771C564E866FEDDAA802F4586ACFB47F40CA7D` |
| `FuguTrade.jar` | 128,344 | `3E223CEC68ED213491F6EB50954DAD6E72BEAE8F2F319537BEAD1942F4BA7CAC` |
| `FuguAuction.jar` | 250,917 | `47A9FCE8A79D0B2A63D45666FD015A9637A787B234E1C502910C29B4F1DCA268` |
| `FuguSignShop.jar` | 395,595 | `0D8547107894716A273B2D7BA1E064FEC7C7B1C8078EA268F04F40E84C965BE5` |
| `FuguEnchantBridge.jar` | 570,846 | `F783F0B3E0DAAC525CAF156766B513C3D5B8318B826B5E92A6910D88BDEA4D18` |

---

## 3. 独立 Read-Only コードパトロール結果サマリ

詳細は [2026-12-20-B-304-patrol.md](2026-12-20-B-304-patrol.md)。編成規律は新規セッション・Read-Only・自己検証禁止・異種混成並列監査（`opencode-go/muse-ember-1.1#max` ＋ `opencode-go/subq-savant-1.4-free#max`）。

- **Round 1（初回実装後・4体並列）**: 班A・班B・班D FAIL（P1 計4件・P2 計8件を含む）、班C PASS のうえ、非重複4レーン並列是正 **Fix-1〜Fix-4**（稼働中不健全化時の即時退避＋`updateCommands()` 再送、大皿設置経路での trial タグ剥離封鎖、ホットバー数字キー／副手F／エンダーチェスト／素焚き火／投擲／アレイ保護の穴埋め、`config-swap.mjs` 未存在セクション追記と Phase 0／`persisted` 両 Run の冪等性整備）を実施。
- **Round 2（是正後再監査・異種混成4体並列）**: R2班A〜R2班D（うち1体は異種モデル `subq-savant-1.4-free#max`）**全員 PASS（`P0=0 / P1=0 / P2=0`）**。Round 1 の P1・P2 は全件解消し、新規デッドロック・メインスレッドブロッキング・正規体験への誤遮断がないことを確認。
- **Round 3（実機配備・ライブ検証整合差分の独立再監査）**: `R3班A`〜`R3班I2` までを異種モデル `subq-savant-1.4-free#max` 含む複数班で逐次再監査（Fix-5〜Fix-15b）。途中 FAIL 指摘（`resolveLevelRoot` 親走査、釣り堀の早期成立可能性、南西ラウンジ撮影視点の入射角、`persisted` 時の野生スロットUUID照合等）はすべて是正・再監査を経て解消し、**最終差分は全班 PASS（`P0=0 / P1=0 / P2=0`）**。

---

## 4. 隔離 2-Bot ライブ検証（`slot-3` 予約キュー経由・同一候補 JAR）

- **シナリオ**: `distribution/live-test/scenarios/b304-adventure-hub-plaza.mjs`（`SHA256=354FD48E83B78B3737D56BDF47E535E6D3E48D907FAA08F225002E8E5D299E40`）
- **候補 JAR**: 全ラン同一 `FuguPlayerUx.jar` `914C7AD2ACC0B39ED21BAAE3CB4F75F7DED02F0D86577973DB3295D01B8A748F`（§2 のステージ済み束）。各ラン `fuguVia=0`（`fuguOrViaErrorCount=0`）、`newErrorCount=1` は `FuguProposalBridge` 開発用シークレット警告（verify のみ・既知）。

| ラン | 結果 | steps / checks | 証跡 JSON | SHA-256 |
|---|---|---|---|---|
| Phase 0 既定OFF互換 | **PASS** | 4 steps / 6 checks | [live-b304-phase0-off.json](2026-12-20-B-304-evidence/live-b304-phase0-off.json) | `854772D4D0CACE39855298D9C9E4B3BCA236A22D8126EBD594806924C290944A` |
| Phase 1 Run 1 `fresh` | **PASS** | 13 steps / 57 checks | [live-b304-run1-fresh.json](2026-12-20-B-304-evidence/live-b304-run1-fresh.json) | `2E355A00EF91BB4145C74A2323F2727A9DDBA1A456F00441EBA150D5E5D0486A` |
| Phase 1 Run 2 `persisted`（2回連続） | **PASS** | 13 steps / 55 checks | [live-b304-run2-persisted.json](2026-12-20-B-304-evidence/live-b304-run2-persisted.json) | `1E0BE3C1AEE339AFC0D8ABBE1B2A154BE102A87275EF8E4FDAF2EFFF09B9CBFD` |

- **Phase 0（既定OFF互換）確認内容**: `plaza.enabled=false`、`/plaza` 休止案内（「冒険者広場は現在無効です（/menu をご利用ください）」）、`/hub`→`/menu` チェストフォールバック（座標不変）、`/guide` スロット50 空、広場へのテレポートなし。
- **Phase 1 確認内容**: 所有証明（`fugu_hub` フォルダ生成・`plaza-ownership.yml` の `uid=201d9aae-f0b5-4c77-b15e-90d59363772a`・`blueprintGeneration=1` 一致）、3秒静止詠唱（移動中断・10秒CD・`/hub back` 広場内限定）、練習キット生涯1回（空き不足拒否→7スタック `CLAIMED`→2回目拒否・売却／オークション／直接トレード／醸造拒否）、キオスク4種＋郵便会計、商人対面解放→木材購入→作業台クラフト→通常品オークション出品、公共調理「ふぐ刺し」完成＋試作刺身の出品拒否（証跡 JSON 上の完成アイテム表記は `cooked_salmon#Cooked Salmon` で試作刺身アイテムを表現し、同アイテムに対するオークション出品拒否（`練習キット品は出品できません`、`listed=false`）で `fugu:trial_kit_item` タグ伝播を確認）、釣り堀実釣（`ch3/fish`＋`ANGLER` 経由 `ch3/life`。合成 fixture 初期化により Phase 0／Run 1 `fresh` 開始前の `guide.yml` は空（`ymlSteps=0`）にリセット済みであり、Run 1 `fresh` の `east: fishing pond real catch` ステップで実釣果（`cast1: bite, total 24->25 fish 1->2`）が成立した際に `ch3/fish` と同時に `ANGLER` ブリッジ経由で `guide.yml` の `ch3/life` が達成遷移し（ラン終了時 `ymlSteps=13` に `ch3/life` 収録）、直後の `ch3/life` 確認ステップでは先行実釣で既に書込済みのため `via=yml(pre)` として観測された。`ANGLER ACCEPTED` のサーバー生ログ文字列自体は JSON に別途保存しておらず、空初期状態からの実釣後遷移＋直後の再生採集練習4回での残高不変により担保）、再生練習（上限3回・60 tick 復元・残高／ドロップ不変）、大鍋破壊拒否・金床／かまど／醸造台窓開放、西街区 職選択＋戦闘モード＋かかしスキル＋チャンク再読込復帰、南街区 ラウンジ卓7種設置・非所有者回収拒否・コイントス対戦・ペット契約（スニーク右クリック→おやつ→スロット補充・非スニーク複製拒否）。
- **既存回帰3本**（すべて同一 `slot-3` 候補 JAR・`fuguVia=0`・設定 SHA-256 完全復元一致）:

| 回帰シナリオ | 結果 | steps | 証跡 JSON | SHA-256 |
|---|---|---|---|---|
| `b239-onboarding-and-quick-action` | **PASS** | 15/15 | [live-reg-b239-onboarding.json](2026-12-20-B-304-evidence/live-reg-b239-onboarding.json) | `C7414C7F2364A94C12DD14FB4303F3D9F13EC7C99CC5A1543900720BBB5C09A4` |
| `b135-menu-hub` | **PASS** | 7/7 | [live-reg-b135-menu-hub.json](2026-12-20-B-304-evidence/live-reg-b135-menu-hub.json) | `CAC3D2B6E2F159F74C1D5EB25ABDC8BBF6FE365F82DF76103B8C6C821A02C2A3` |
| `b287-adventure-guide` | **PASS** | 20/20 | [live-reg-b287-adventure-guide.json](2026-12-20-B-304-evidence/live-reg-b287-adventure-guide.json) | `67BEBDBCF9B77CBF355DAD148AF6FEBE66CBF0D324B8E7CDDAF9987B06E2BB63` |

- **設定 SHA-256 完全復元（各ラン終了後一致）**: `server.properties`（`dcf432f8fd25bb0ea927056ae50522812cf4e5e3946cfb1b3a4eae985c816323`）、`ops.json`（`b61550b259a04721955078ef551c50e05c3e029b7e7b617465c81c71796f287a`）、`FuguPlayerUx/config.yml`（`6c20f966...`）、`FuguMarket/config.yml`（`3e4efe38...`）、`FuguAuction/config.yml`（`a4fdc500...`）。各 JSON の `harness.configByteMatch=true` / `propertiesByteMatch=true` / `opsJsonMatch=true` / `viaJarsRemoved=true` を確認済み（Via JAR 除去確認含む）。

---

## 5. 設計 §2 全30項目（B-239 9項目＋B-287 21項目）の検証裁定マトリクス（水増し禁止・厳格3区分）

区分の定義: **①広場体験実証** = 広場内で実イベント／実達成を `b304` 2-Bot（Run 1 `fresh`）で直接観測。**②案内・設備配置＋既存回帰** = 広場案内台・設備配置と `b239`／`b287` 回帰で担保（広場内での実達成発火は計上しない）。**③案内のみ・実入場未測** = 案内台配置のみで、費用を伴う実入場は未測として合格数へ計上しない。

集計: ① **20項目** / ② **9項目** / ③ **1項目**（合計30項目）。`ID_MINING` と `ch4/raid_enter` は下表で特に分離明記する。

### 5.1 B-239 オンボーディング（9項目）

| 期待ID | 広場施設 | 検証区分 | Run 1 `fresh` 観測結果 | Run 2 `persisted` または回帰観測結果 |
|---|---|---|---|---|
| `HUB_SHOWN` | 中央「メニュー案内台」／`H`キー | ②案内・設備配置＋既存回帰 | `b304` 内に直接チェックなし | `b239` 回帰 PASS（`HUB_SHOWN` ack→ステップ）＋実クライアント `/menu`・ガイド表示 PASS で担保 |
| `TRADER_UNLOCKED` | 北「9商人商店街」 | ①広場体験実証 | 対面解放 PASS（「旅商人 ポッケ を /shop から遠隔利用できるようになりました！」） | 2回目は解放済み状態を維持 PASS（再解放なしを正直に記録） |
| `COMBAT_READY` | 西「訓練道場」案内板＋`G`キー | ①広場体験実証 | `/class hunter` 選択＋戦闘モードON PASS（`ch1/combat_mode` と同一経路） | `guide.yml` 到達済み維持 PASS |
| `ID_MINING` | 東「再生採集練習場（練習のみ・非発火）」＋通常ワールド案内 | ②案内・設備配置＋既存回帰 | 広場内再生資源全22箇所の設計図定義および共通 `EventPriority.LOWEST` キャンセルハンドラ契約は単体テストで検証済み。実機 `b304` では代表ノード1箇所×4回採掘プローブにより報酬0（残高不変）・ドロップ0（`0->0`）・視覚プレースホルダ→60 tick 復元・上限3回・`ch3/life` 非発火を実証。広場内採掘での達成発火は**計上しない** | `b239` 回帰（`auto` モード）では通常ワールド採掘ステップの通過（`mining trigger done (bitAlreadySet=true)` 冪等確認）を確認 |
| `ID_CRAFT` | 東「工房」常設 `CRAFTING_TABLE` | ①広場体験実証 | 購入木材16個→作業台クラフト PASS（`crafting_table=1`） | 同様にクラフト PASS |
| `ID_ANVIL` | 東「鍛造工房」常設 `ANVIL` | ①広場体験実証 | 金床窓開放 PASS（`container.repair`） | 同様に PASS |
| `ID_BREWING` | 東「錬金工房」常設 `BREWING_STAND` | ①広場体験実証 | 醸造台窓開放 PASS（`container.brewing`）＋練習空き瓶の投入拒否 PASS | 同様に PASS |
| `ID_COOKING` | 東「工房」常設 `FURNACE` / `SMOKER` | ①広場体験実証 | かまど窓開放 PASS（`container.furnace`） | 同様に PASS |
| `ID_FISHING` | 東「冒険者釣り堀」 | ①広場体験実証 | 実釣果 PASS（cast1 で咬み・魚総数増加） | 実釣果 PASS（23→24） |

### 5.2 B-287 冒険ガイド（全7章21項目）

| 章・ステップID | 広場施設 | 検証区分 | Run 1 `fresh` 観測結果 | Run 2 `persisted` または回帰観測結果 |
|---|---|---|---|---|
| `ch1/menu` | 中央「メニュー案内台」／`H`キー | ②案内・設備配置＋既存回帰 | `b304` 内に直接チェックなし | `b287` 回帰 PASS＋実クライアント `HubMenuScreen` 表示 PASS で担保 |
| `ch1/kasegi` | 中央「総合ガイド書見台」 | ①広場体験実証 | キオスク右クリック→`/kasegi` GUI 開放＋`guide.yml` 記録 PASS | 到達済み維持 PASS |
| `ch1/combat_mode` | 西「訓練道場」 | ①広場体験実証 | 職選択＋戦闘モード実受理＋`guide.yml` PASS | 到達済み維持 PASS |
| `ch2/login` | 中央「ログイン報酬台」 | ①広場体験実証 | `/loginreward` GUI 開放＋`guide.yml` PASS | 到達済み維持 PASS |
| `ch2/daily` | 中央「デイリー掲示板」 | ①広場体験実証 | `/daily` GUI 開放＋`guide.yml` PASS | 到達済み維持 PASS |
| `ch2/achievements` | 中央「実績トロフィー台」＋郵便ポスト | ①広場体験実証 | `/achievements` GUI 開放＋`guide.yml` PASS（郵便は `mailbox empty` で会計デルタ0を照合） | 到達済み維持 PASS |
| `ch3/cook` | 東「公共キッチン」（調理台全6種） | ①広場体験実証 | 練習フグ＋昆布投入→リズム切りで刺身完成。証跡 JSON（`live-b304-run1-fresh.json`）上の完成アイテム表記は `cooked_salmon#Cooked Salmon`（試作刺身アイテム表現）であり、同アイテムに対するオークション出品拒否（`練習キット品は出品できません`、`listed=false`）で `fugu:trial_kit_item` タグ伝播を確認 PASS | 到達済み維持＋試作刺身の出品拒否 PASS |
| `ch3/fish` | 東「冒険者釣り堀」 | ①広場体験実証 | `FishingGameplayService` 経由の実釣果＋`guide.yml` PASS | 実釣果 PASS |
| `ch3/life` | 東「冒険者釣り堀」（実釣） | ①広場体験実証 | 合成 fixture 初期化により Phase 0／Run 1 `fresh` 開始前の `guide.yml` は空（`ymlSteps=0`）にリセット済み。Run 1 `fresh` の `east: fishing pond real catch` ステップで実釣果（`cast1: bite, total 24->25 fish 1->2`）が成立した際に `ch3/fish` と同時に `ANGLER` ブリッジ経由で `guide.yml` の `ch3/life` が達成遷移し（ラン終了時 `ymlSteps=13` に `ch3/life` 収録）、直後の `ch3/life` 確認ステップでは先行実釣で既に書込済みのため `via=yml(pre)` として観測された。`ANGLER ACCEPTED` のサーバー生ログ文字列自体は JSON に別途保存しておらず、空初期状態からの実釣後遷移＋直後の再生採集練習4回での残高不変により担保（再生採集練習自体は `ch3/life` を発行しないことを別途実証） | 維持 PASS（再生上限到達後も残高不変） |
| `ch4/combat_skill` | 西「訓練かかし×3体」 | ①広場体験実証 | 職選択＋戦闘モード＋スキル発動成功＋チャンク再読込復帰 PASS | かかし維持＋再読込復帰 PASS（スキル自体は到達済みのため再発動なし） |
| `ch4/hunt_hit` | 西「協力ハント出発案内台」 | ②案内・設備配置＋既存回帰 | 出発案内台配置を確認（実達成は `fugu_hunt_arena` 遷移後のボス命中） | 実達成は `b287` 回帰 PASS で担保。`b304` 内での命中発火は計上しない |
| `ch4/raid_enter` | 西「レイド出発リフト案内台」 | ③案内のみ・実入場未測 | 案内台のみ。**900C を伴う実入場（`enterActiveRun`）は未測** | 未測のまま。契約は `fugu-raid` 単体テストで担保し、合格数へ計上しない |
| `ch5/shop` | 北「9商人商店街」 | ①広場体験実証 | 対面解放後に `/shop` 遠隔購入（木材16個）成立＋`guide.yml` PASS | 購入 PASS（到達済み維持） |
| `ch5/auction` | 北「オークションカウンター」 | ①広場体験実証 | 練習品（生・試作刺身）の出品拒否＋通常品（ダイヤ）出品成功を観測 PASS | 同様に PASS |
| `ch5/market` | 北「証券取引ボード」 | ②案内・設備配置＋既存回帰 | `b304` JSON にボード起動の実行チェックなし | 実株取引は `b287` 回帰 PASS で担保。広場内での発火は計上しない |
| `ch6/gacha` | 南「ガチャ祭壇」 | ②案内・設備配置＋既存回帰 | `b304` JSON に開封の実行チェックなし（祭壇配置は実クライアント撮影で確認） | 実開封は `b287` 回帰 PASS で担保。広場内での発火は計上しない |
| `ch6/lounge` | 南「社交ラウンジ」（コイントス＋公共3D卓7種） | ①広場体験実証 | 卓7種設置・非所有者回収拒否・コイントス対戦成立＋`guide.yml` PASS | 設置・拒否・キオスク相互作用 PASS（対戦は到達済み維持） |
| `ch6/jukebox` | 南「音楽ステージ」常設 `JUKEBOX`＋案内台 | ②案内・設備配置＋既存回帰 | 設備配置を確認（実再生の実行チェックなし） | 実再生は `b287` 回帰 PASS で担保。広場内での発火は計上しない |
| `ch7/hunt_defeat` | 西「協力ハント出発案内台」 | ②案内・設備配置＋既存回帰 | 出発案内台配置を確認 | ボス討伐達成は `b287` 回帰 PASS で担保。`b304` 内での討伐発火は計上しない |
| `ch7/forge` | 東「鍛造工房」常設 `ANVIL` | ②案内・設備配置＋既存回帰 | 金床窓開放は観測したが、鍛造達成発火の実行チェックはなし。練習ツール保護は6層保護（単体テスト＋`b304` の各拒否プローブ）で担保 | 通常装備鍛造による達成は `b287` 回帰 PASS で担保 |
| `ch7/pet` | 南「ペット契約体験牧場」（物理分離3区画） | ①広場体験実証 | スニーク右クリック契約→おやつ付与＋`guide.yml` PASS・スロット補充（UUIDローテーション）・非スニーク複製拒否 PASS | 3区画の野生個体生存維持＋非スニーク拒否 PASS（到達済み維持） |

---

## 6. 隔離実クライアント OpenGL 検証＆独立 Visual QA

- **実行**: `real-client-test.ps1 -Scenario adventure-hub-plaza -Target <slot-3> -RequireCompanion` **2回連続 PASS**（`fuguErrors=0`、27/27 steps PASS 両ラン、リソースパック読込完了・`resourcePackLoaded=true`）。ハーネス要約は [summary.json](2026-12-20-B-304-evidence/summary.json) を参照（Run 2 の `requireCompanion: true`・`fuguErrors: 0`・`server.properties` / `ops.json` SHA-256 復元一致を記録。Run 1 は同一連続実行コマンド内の先行 `-RequireCompanion` ランであり、フラット証跡フォルダの `report.json` / `summary.json` は最終 Run 2 保存分）。独立 Visual QA の詳細記録は [2026-12-20-B-304-visual-qa.md](2026-12-20-B-304-visual-qa.md) を参照。

| ラン | 実行ID | 証跡 JSON | SHA-256 |
|---|---|---|---|
| Run 1 | `20261221-023955-slot-3-p40908-adventure-hub-plaza` | [real-client-run1-report.json](2026-12-20-B-304-evidence/real-client-run1-report.json) | `F1518A077609C83372EC6E2252F5FB41CFE05C164023AD3B5C7CAD06A328AFF9` |
| Run 2 | `20261221-024121-slot-3-p67044-adventure-hub-plaza` | [real-client-run2-report.json](2026-12-20-B-304-evidence/real-client-run2-report.json)（同内容の `report.json` 含む） | `283EC4AD4AC7FBC6502C34D7A21FC814C73E99C9EB5E2A4FCD3678BE4035B7CE` |

- **保存スクリーンショット全10枚**（Run 2 の証跡保存分。撮影座標・確認内容は Run 2 レポート、`steps` の `tp_shotpoint_*`／`shot_*` 詳細に基づく）:

| ファイル | バイト数 | SHA-256 | 撮影座標（Run 2） | 確認内容 |
|---|---|---|---|---|
| `01-central-lobby.png` | 522,923 | `98E618C0568F912107C06670696E4B032AF63958A38B446AA74B577199B943E9` | `6.2,65.0,6.5` yaw=164.0 | 中央ロビー（支給台・キオスク・帰還ゲート） |
| `02-north-traders.png` | 456,603 | `41F2C8A958D95D10740F3551E5C97E4256F144F7983075EC12DC848D2CCB230B` | `-9.5,65.0,-35.2` yaw=172.0 | 北街区（最大9商人屋台・看板） |
| `03-east-kitchen-fishing-alchemy.png` | 539,549 | `81B80A78F5B1070C6E9E674EE6C0F17164F7334569001C9C58E94584AEC003BB` | `18.5,65.0,-14.5` yaw=292.0 | 東街区（調理台・釣り堀・錬金炉） |
| `04-west-training-dojo.png` | 489,867 | `5BE8D62EF1E524435ACB1110787211940C0F4FB1F6BB96873BE24A538B381D1A` | `-21.5,65.0,-21.5` yaw=81.0 | 西街区（訓練道場・かかし） |
| `05-south-lounge-pet-ranch.png` | 465,895 | `F3BC095AD201DF309696685743EB6FE01AB148E9E1F0436286BBFF6E167A16CB` | `47.5,65.0,24.5` yaw=12.0 | 南街区（ペット牧場3区画） |
| `05b-south-lounge-tables.png` | 499,309 | `6779CD27498816A8B87982EF404873FD8997437381D41297FFDCBC43DECB12E5` | `-28.5,65.0,48.5` yaw=154.0 | 南西 3D ラウンジ卓7種の近接カット |
| `05c-south-stage-gacha-cointoss.png` | 472,085 | `FCC7D0C52134AEC3C6E46059B0D46CCCE34220E78F9B4F88B043F061C06ED12D` | `0.5,65.0,19.5` yaw=17.0 | 南ステージ（ガチャ・コイントス・JB） |
| `06-guide-chest-slot50.png` | 145,960 | `611DF5F141B691A27D4E2387C59E127644AF6985AB6FD632C65C5A91CD6E966E` | ガイドチェスト GUI | `/guide` スロット50「冒険者広場へ行く」 |
| `07-companion-guide-hub-button.png` | 129,382 | `4EFB22DE0C10AEF8C6FDFA5F76AC101158C7A0FDA6E94E890F44B30EE052DA99` | Companion ガイド画面 | `AdventureGuideScreen` の広場ボタン（フッターヒント非重複） |
| `08-menu-adventure-hub-entry.png` | 171,612 | `BDFBDB53CD549E699B11EA1CA923567B6F93A922B008B08B133979EA99EA1A7A` | `/menu` adventure タブ | `adventure_hub` エントリ表示 |

- **独立 Visual QA Round 5**（画像入力対応モデル `gemini-4-neon-high`、会話 `630916d1-70b2-4f3f-8ca8-88c8f2d21ce4`、詳細記録: [2026-12-20-B-304-visual-qa.md](2026-12-20-B-304-visual-qa.md)）: 全10枚 **PASS（`P0=0 / P1=0 / P2=0 / P3=3`）**。紫黒チェッカー欠損 0件、屋台・牧場・キオスクの `Brightness(15,15)` 看板視認良好、3D ラウンジ7卓・ダーツ盤・調理台・錬金炉のカスタムモデル描画正常、Companion `AdventureGuideScreen` フッターヒント非重複＆押下時非強制閉鎖を確認。

---

## 7. 未検証境界・次段階への申し送り

1. **`ch4/raid_enter` 実入場（900C）は未測**: 広場案内台の確認に留め、費用を伴う実入場の検証は本バッチの対象外（契約は `fugu-raid` 単体テストで担保）。実入場検証は別途、ユーザー指定タイミングの隔離検証で実施する。
2. **実人間クライアントでの最終手触り・目視確認はユーザー担当**: [USER-REAL-CLIENT-TEST-CHECKLIST.md](../ops/USER-REAL-CLIENT-TEST-CHECKLIST.md) に従い、広場の操作感・表示崩れの最終確認を行う。
3. **設定既定は `plaza.enabled: false` のまま統合**: Stage 2（ベータ統合パック作成）・Stage 3（実 `Desktop\26.2 beta` での `plaza.enabled: true` 有効化）・Stage 4（本番配備 `26.2 - コピー`）はユーザー明示指示時に別段階で実施する。本バッチ完了時点では本番・実ベータ・`pins.json` は未接触。

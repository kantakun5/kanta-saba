# B-279 検証記録: ガチャ周り改修 — 堅牢化（A）・Companion 画面修正（B）・D 候補

- 実施日: 2026-12-19
- 計画書: [B-279-GACHA-OVERHAUL.md](../batches/B-279-GACHA-OVERHAUL.md)
- 設計メモ: [2026-12-19-B-279-gacha-design.md](./2026-12-19-B-279-gacha-design.md)
- 検証手順書: [2026-12-19-B-279-verification-plan.md](./2026-12-19-B-279-verification-plan.md)
- 証跡: [2026-12-19-B-279-evidence/](./2026-12-19-B-279-evidence/)
- Visual QA: [2026-12-19-B-279-visual-qa.md](./2026-12-19-B-279-visual-qa.md)
- 対象モジュール: `fugu-gacha`, `fugu-companion-client`, `fugu-companion-fabric`, `fugu-core-plugin`, `fugu-core-api`, `fugu-core-paper`, `distribution`, `docs`
- 保護境界: 本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・人 OP 名は未接触／非出力。他レーン変更は未編集。

---

## 1. 実装内容（概要）

### パッケージ A（サーバー堅牢化）
- **A-1（EC105）**: `GachaTicketListener` のスロット着席/スピン中の券使用拒否、`SlotMachineListener` のガチャ進行中操作拒否、`FuguGachaPlugin` による相互配線。
- **A-2（GUX01）**: `GachaMenusListener`/`GachaReelGuiListener` に `ignoreCancelled=true`・トップ Inventory 確認・`ClickType.LEFT/RIGHT` 限定。
- **A-3（GUX02）**: `GachaMenuGui` の open10 ボタン lore を対象券種・所持数・最大枚数の動的表示に（コマンド挙動は不変）。
- **A-4（CB131）**: `GachaChestListener.onPlace` 冒頭で `RegionProbeContext.isProbing()` なら印を付けず return。
- **A-5（EC72）**: 破損セッション検出を `GachaSessionStore` に追加し全抽選入口で拒否（「（要復旧）」）。管理コマンド `/gacha admin ledger discard-corrupt-session <player|uuid> <evidence>` を追加（破損判定ゲート・証跡必須・監査記録）。
- **A-6（EC86）**: `GokujoPrizePool` の内蔵 4 品フォールバック・重みクランプを撤去。空・重み 0 以下・確率範囲外は例外→onEnable fail-closed。
- **A-7（EC78）**: 極上 Companion 一括の TX 失敗時に成功結果を返さない。`gokujo_prepare_attempts` に準備情報（成否・claimId・景品）を TX 前に永続化。
- **A-8（EC83）**: gacha/core 両 `GachaTicketItems` の非極上 lore を「1枚→1ランク下×9枚」に修正、極上 lore の確率固定値を撤去。

### パッケージ B（Companion ガチャ画面）
- **B-1（GUX03）**: 券種切替の `pendingRaritySelection`（2 秒タイムアウト・エコー一致解除・送信失敗解除）。pending 中は有料系を無効化。
- **B-2（GUX04）**: notice 幅超過時の「開封完了」差替を撤去し失敗通知を優先。
- **B-3（GUX05）**: 未受取件数・CLAIM を台帳優先に（未オープン時のみ旧 store フォールバック）。受取可能/凍結の分割案内。
- **B-4（GUX06）**: S2C `balanceOk` 追加、取得失敗時は「残高取得失敗」表示。
- **B-5（GUX07）**: 他カスタム画面表示中は `pendingGachaOpen` を保持し、閉じた後に開く。
- **B-6（GUX09）**: `GachaNetworking` の送信結果 `SendResult` 化。成功時のみ操作音、失敗時は日本語 notice。
- **B-7（EC87）**: コイン 1 回行を「コイン1回: ¥…（コモン）」にし選択中チケットの天井併記を撤去。
- **B-8（EC93/EC94）**: `formatCoins` 0..6 桁対応、`rarityBandHintJaFromConfig` で実設定の排出目安を生成（旧サーバーは固定文言）。
- **B-9（GUX10）**: 最小 360×226 を維持し 360 未満非対応を明記（320 は非ゴール）。
- **B-10（EC89）**: 再抽選後の上振れ通知を `upside` 実値で判定。
- **B-11（HNVS21）**: 「天井」ラベルを非無料の天井実発動のみに付与（純関数化・テスト）。
- **B-12（EC388）**: 今回対象外（東京 02:00 現状維持）。

### パッケージ D
- **D-1**: スキーマ v2 `gacha_pull_history`（保持 300 件/人）、S2C `historyPresent/history`（直近 30 件）/`codex`/`bandHints`/`enchantMaxLevel`、Companion 3 タブ目「履歴・図鑑」（履歴 10 件/ページ・図鑑はレアリティ 11 種＋極上 4 種＋直近 30 件の収集景品一覧、収集数はサーバー `ownedCount` 合計＋極上 `won`、GOKUJO 行除外）。Visual QA 指摘を受け Fix-4 で履歴行（右端日時固定・入手元バッジ）・図鑑行（短縮表記）・図鑑 2/3 ページ撮影を追加。
- **D-2（EC84/EC85）**: `oddsLines` から GOKUJO を除外し極上説明を `GokujoPrizePool` に一本化。券面の確率固定値を撤去。
- **D-3（EC90/EC92/EC398）**: `rerollSession` のフォールバック引き直し撤去（解決不能は失敗・返金）、0 円再抽選の表示統一、`GachaRerollCosts` の負値・オーバーフロー検査。
- **D-4（EC393/EC395）**: `enchantKey` を `namespace:path` 正規形で保存、解決は完全一致のみ（旧 bare は `minecraft:` のみ互換）、`POOL_VERSION=2` 記録、版不一致の再構築は再構成不能扱い。
- **D-5（EC69/EC70/EC73）**: Core 照会 API `CurrencyService.lookupSinkChargeAsync`（`currencyId` 付き 6 引数・default fail-closed）を新設し `CurrencyCore` で読み取り専用照会。起動時に `PENDING_CHARGE` を **単一 3 秒デッドライン**で照会し `FOUND`(COMMITTED)→`CHARGE_CONFIRMED_PENDING_FULFILL`、`NOT_FOUND`→`CHARGE_REJECTED_DEFINITIVE`、`PAYLOAD_MISMATCH`→`LEDGER_CONTRADICTION_FROZEN`、不明→凍結。課金確定済みの自動再履行（失敗時は `demoteConfirmedPendingFulfillToFrozen` で凍結復帰）、ログイン時の消費再検証・再履行、shutdown 未実行タスク回収。
- **D-7（PL235/EC390）**: `LifeNotes.rareTicket(rarity, upside)` の実効分類、店購入成功後の `LifeNotes.ticket` 1 回発行。
- **D-8（EC396/EC397）**: レベル帯の両重み正・合計オーバーフロー拒否・非整数拒否、free-spin 0..100 有限値検証の純関数化。
- **設定検証**: 上記不正値は onEnable で捕捉し disable＋ログ（fail-closed）。

---

## 2. 単体テスト

- 実行: `:fugu-core-api:test :fugu-core-paper:test :fugu-gacha:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-core-plugin:test --no-daemon --continue`
- 最終結果（Fix-4 後）: **BUILD SUCCESSFUL / 375 suites / 2,472 tests / failures 0 / errors 0 / skipped 1（既知: `PlayerdataPathsTest#liveWorldFolderUsesModernLayoutWhenPresent`）**
- 証跡: [unit-tests.txt](./2026-12-19-B-279-unit-tests.txt) / [unit-tests-summary.txt](./2026-12-19-B-279-unit-tests-summary.txt)

| モジュール | suites | tests | failures | errors | skipped |
|---|---:|---:|---:|---:|---:|
| fugu-core-api | 33 | 211 | 0 | 0 | 0 |
| fugu-core-paper | 29 | 180 | 0 | 0 | 0 |
| fugu-gacha | 48 | 306 | 0 | 0 | 0 |
| fugu-companion-client | 134 | 902 | 0 | 0 | 0 |
| fugu-companion-fabric | 75 | 514 | 0 | 0 | 0 |
| fugu-core-plugin | 56 | 359 | 0 | 0 | 1（既知） |
| **合計** | **375** | **2,472** | **0** | **0** | **1** |

- 4 組互換テスト（`GachaProtocolCompat4WayTest`）、スキーマ v1→v2 移行テスト（`B279S2LedgerBridgeRecoveryTest`）、サーバー側末尾キー往復テスト（`B279WireCodecTailTest`）、PureRules テスト（`FuguGachaScreenPureLogicTest`）を含む。
- `compileClientBotJava` PASS。本番 JAR `FuguCompanion-0.1.6-S9.jar` は 709 entries・`BOT_HITS=0`（clientBot/FuguClientBot クラス混入なし）。

---

## 3. 独立パトロール

### 初回（4 体並列）
| 担当 | 判定 | 件数 | レポート |
|---|---|---|---|
| Patrol-A（S1 サーバー本体） | PASS | P0=0 / P1=0 / P2=6 / P3=6 | [A](./2026-12-19-B-279-patrol-A-server.md) |
| Patrol-B（S2 台帳・自動再開・Core 照会） | FAIL | P0=0 / **P1=1**（B-01 照会タイムアウトの行ごと累積）/ P2=3 / P3=8 | [B](./2026-12-19-B-279-patrol-B-ledger.md) |
| Patrol-C（Companion 画面・互換） | FAIL | P0=0 / **P1=1**（C-01 図鑑収集数の二重定義）/ P2=3 / P3=5 | [C](./2026-12-19-B-279-patrol-C-companion.md) |
| Patrol-D（Savant 横断） | 初回呼出タイムアウト→修正後再実行 | — | — |

### 修正（Fix-1 / Fix-2 / Fix-3 ＋ 極上収集数 小修正 ＋ Fix-4 Visual QA）
- **Fix-1（S1）**: A-01 再履行失敗時の凍結復帰、A-02 ログイン復旧のセッション/破損ガード、A-03 破損マーカー自動消去撤去、A-04 enchantLabel フォールバックを blank key のみに、A-08 重み合計オーバーフロー拒否、A-09 素材解決共通化。`B279S1FixTest` 8 件追加。
- **Fix-2（S2）**: **B-01 単一 3 秒デッドライン化**（Phase1 と recovery フック共有・超過後は即凍結）、B-02 破損判定ゲート、B-03 pending 分割案内、B-04 設定検証テスト追加、B-07 GOKUJO `ownedCount` は `gokujo_hit=1` のみ、B-09 再履行 boolean 集計、C-05 履歴読取失敗時 `historyPresent=false`、C-02 `B279WireCodecTailTest` 追加、A-01 `demoteConfirmedPendingFulfillToFrozen` 追加。
- **Fix-3（C1）**: **C-01 収集数をサーバー `ownedCount` 合計＋極上 `won` に統一**（GOKUJO 行除外・一覧は「直近30件から抽出」と明記）、C-03 `SendResult`・PureRules テスト追加、C-04 `HARD_TIMEOUT_MS=300_000`、C-06 pending-aware 枚数、C-07 帯ヒント片側潰れフォールバック、C-08 stride 定数共有。極上 GOKUJO 行の合算除外を追加。
- **Fix-4（C1・Visual QA 対応）**: 履歴行（右端日時固定・入手元バッジ・中央中略）、図鑑行の短縮表記、図鑑 2/3 ページ目カット（`12b`/`12c`）、ページ表示上の暗色帯除去、狭幅見出しの `✦...` 解消、図鑑レアリティ色リボン。PureRules 8 件＋レイアウト 3 件追加。

### 再パトロール（4 体並列）
| 担当 | 判定 | 件数 | レポート |
|---|---|---|---|
| 再 Patrol-A（S1 修正確認） | **PASS** | P0=0 / P1=0 / P2=1 / P3=5 | [A 再](./2026-12-19-B-279-patrol-A-recheck.md) |
| 再 Patrol-B（S2 修正確認） | **PASS** | P0=0 / P1=0 / P2=0 / P3=7 | [B 再](./2026-12-19-B-279-patrol-B-recheck.md) |
| 再 Patrol-C（C1 修正確認） | **PASS** | P0=0 / P1=0 / P2=0 / P3=6 | [C 再](./2026-12-19-B-279-patrol-C-recheck.md) |
| Patrol-D（Savant 横断） | **PASS** | P0=0 / P1=0 / P2=2 / P3=7 | [D](./2026-12-19-B-279-patrol-D-savant.md) |

- 残置 P2（非ブロッキング）: A-01/A-02 の S1 統合テスト不足（AR-01）、`LEDGER_CONTRADICTION_FROZEN` の管理コマンド解消経路なし（D-01）、ログイン時消費復旧の判定分岐の単体テスト不足（D-02）。
- Fix-4 は Visual QA 起点の画面修正（C1 のみ）で、再パトロールは Fix-4 前の状態に対する確認。Fix-4 差分は単体テスト 2,472 件・実クライアント 2 回連続・Visual QA 再判定で確認した。

---

## 4. 2-Bot ライブ回帰（実機検証）

- 配備: `stage-prod-26.2.ps1 -Target auto -StageS5 -StageS6F -StageNext -StageS9 -StageS10` を成功（`FuguCore.jar` sha256 `fa6db178616de2672a014e7b2c02ab551360da910e1b2c0706abf6b5225ba8d8`、`distribution/manifests/platform-s0-s3.json` を deploymentId `3b7c3f59b3ebc93816222e2e11837d3240e805874233c2d872cadbf7d8a4a950` へ更新）。新 deploymentId に伴い検証スロットの旧 claim-proof 台帳（anchor/db/外部台帳）を Temp へ退避して再初期化。
- **b175-gacha-reborn-core（slot-3）: 2 回連続 PASS**
  - Run1 `20261219-150936-slot-3-p31916-b175-gacha-reborn-core.json` / Run2 `20261219-151015-slot-3-p21300-b175-gacha-reborn-core.json`。各 7/7 ステップ（B-279 追加の A-3 lore ステップ含む）・`fuguVia=0`・errors=1（既知の ProposalBridge verify 警告のみ）・properties/ops SHA 一致。
  - 証跡: [live/b175-run1.json](./2026-12-19-B-279-evidence/live/b175-run1.json) / [live/b175-run2.json](./2026-12-19-B-279-evidence/live/b175-run2.json)
- **b248-gacha-ticket-pity（slot-2）: 2 回連続 PASS**
  - Run1 `20261219-154844-slot-2-p28396-b248-gacha-ticket-pity.json` / Run2 `20261219-155353-slot-2-p43884-b248-gacha-ticket-pity.json`。各 15/15 ステップ（B248-0〜12 ＋ B279-1 履歴記録 ＋ B279-2 管理コマンド負対照）・`fuguVia=0`・errors=1（既知の ProposalBridge 警告のみ）・properties/ops/config SHA 一致。
  - 証跡: [live/b248-run1.json](./2026-12-19-B-279-evidence/live/b248-run1.json) / [live/b248-run2.json](./2026-12-19-B-279-evidence/live/b248-run2.json)
- 検証中の環境要因と対処（B-279 のコード変更とは無関係）:
  - slot-3 初回の b248 は B248-7 のスロット勝ち分送金 `win_transfer_minor=110,000` minor が国庫残高 `78,748` minor を超過し `slot leg3 failed` で FAIL（証跡 [live/b248-run1-slot3-fail-treasury.json](./2026-12-19-B-279-evidence/live/b248-run1-slot3-fail-treasury.json)）。国庫残高に余裕のある slot-2（330,935 minor）へ切替。
  - slot-2 は別レーンの古い未確定 CLASSIC セッション（`gacha_sessions` 1 行）と旧 deployment の台帳が残っており、`/gacha open10` が拒否されてタイムアウト。`plugins/FuguGacha/` 全体を Temp へ退避して完全初回状態（DB・WAL/SHM・migrated.bak・manifest なし、config v2 未満）から起動し、クリーン DB で 2 回連続 PASS。

---

## 5. 実クライアント OpenGL（`auction-gacha-ui -RequireCompanion`）

- **2 回連続 PASS（Fix-4 後・slot-2）**
  - Run1 `20261219-162014-slot-2-p44964-auction-gacha-ui` / Run2 `20261219-162139-slot-2-p7184-auction-gacha-ui`。
  - 各 15 スクリーンショット（01〜13 ＋ `12b-gacha-codex-page2.png` ＋ `12c-gacha-codex-page3.png`）、`reportPass=true`・`clientExitCode=0`・`timedOut=false`・`fuguErrors=0`・`COMPANION_GATE verified=True`（gateEnabled=True configureAccepted=True legacyFailOpen=False）・`B279 evidence ok=True`（found 11-/12-、steps: auction_history, gacha_history_demo, gacha_codex_demo, gacha_codex_page2_demo, gacha_codex_page3_demo, gacha_history_page2_demo）・FuguCore config / server.properties / ops.json SHA-256 一致復元・properties/ops/config 復元一致。
  - 証跡: [run1/](./2026-12-19-B-279-evidence/run1/) / [run2/](./2026-12-19-B-279-evidence/run2/)（各 15 PNG＋report.json＋summary.json＋ログ）。
- Visual QA 初回 FAIL を受け Fix-4 を実施し、上記 2 回連続を再取得した（初回の実行は最終証跡から置き換え）。

---

## 6. Visual QA

- 記録: [2026-12-19-B-279-visual-qa.md](./2026-12-19-B-279-visual-qa.md)
- 初回（8 枚・`gemini-4-neon-high`）: **FAIL（P0=0 / P1=3 / P2=2 / P3=1）** — 履歴行の `...` 切れによる必須情報欠落、図鑑の帯切れ、図鑑 2〜3 ページ目未撮影、ページ表示上の暗色帯、狭幅見出し `✦...`。
- Fix-4 後再判定（11 枚・`gemini-4-neon-high`）: **PASS（P0=0 / P1=0 / P2=0 / P3=2）**。前回 Fail 5 点はすべて解消。残 P3 は狭幅タイトルバー末尾の省略（左棚で確認可）と履歴（結果ティア色）／図鑑（チケット色）のリボン色基準の差（非ブロッキング）。

---

## 7. 項目別検証マトリクス・未検証事項

| 項目 | 検証方法 | 結果 | 証拠・備考 |
|---|---|---|---|
| A-1 入力競合排他 | 単体（probe デフォルト/セッター）＋コード監査 | 単体のみ検証済み | `B279S1FixTest`。実 `PlayerInteractEvent` での着席中クリック操作は未実施 |
| A-2 旧 GUI クリック限定 | 単体（コード）＋ライブ b175 既存操作回帰 | 検証済み（間接） | b175 Run1/Run2 PASS。ClickType 限定の実機負対照は単体なし |
| A-3 open10 lore 明示 | 単体＋ライブ b175 追加ステップ | **検証済み** | b175 Run1/Run2 の `slot19 lore dynamic target ok` |
| A-4 模擬設置の印なし | コード監査＋ライブ b248 の設置箱負対照 | ライブ負対照 PASS・単体なし | b248 Run1/Run2 の B248-2。模擬イベント単体テストは未実施 |
| A-5 破損セッション凍結＋管理コマンド | 単体＋ライブ b248 B279-2 | **検証済み** | `B279S2LedgerBridgeRecoveryTest`（破損ゲート・evidence 空 ERR）＋b248 `^ERR` 負対照 PASS |
| A-6 極上 Fail-Closed | 単体 | **検証済み（単体）** | `GokujoPrizePoolTest`（空/重み0/確率範囲外の例外） |
| A-7 極上失敗返却＋準備永続化 | 単体（コード）＋コード監査 | 単体のみ検証済み | 実機の TX 失敗挙動は未検証 |
| A-8 券面誤記 | 単体（gacha/core 両方） | **検証済み（単体）** | `GachaTicketItemsLoreTest`・`B279S1ContractTest` |
| B-1 券種切替ロック | 単体（PureRules）＋コード監査 | 単体のみ検証済み | `FuguGachaScreenPureLogicTest`。実機操作カットなし |
| B-2 失敗通知優先 | 単体（PureRules）＋コード監査 | 単体のみ検証済み | 実機の失敗通知カットなし |
| B-3 未受取件数の台帳化・案内 | 単体＋実クライアント 05/11 表示 | **検証済み（単体＋補助）** | `B279S2LedgerBridgeRecoveryTest` |
| B-4 残高取得成否 | 単体 | 単体のみ検証済み | 失敗表示の実機カットなし |
| B-5 画面遷移保留統一 | コード監査のみ | 未検証（ロジック監査） | tick ドレインは走査のみ |
| B-6 送信失敗の可視化 | 単体（`GachaSendResultTest`） | 単体のみ検証済み | 実機の失敗通知は未検証 |
| B-7 コイン価格行 | 実クライアント 05 目視＋単体 | **検証済み** | Visual QA 初回・再判定とも OK（`コイン1回: ¥100 (コモン)`） |
| B-8 桁・排出目安の設定追従 | 単体＋実クライアント 05/12 | **検証済み** | `GachaSnapshotFormatTest`＋VQA OK（主帯 Lv.1〜9 / 上振れ Lv.10） |
| B-9 最小 360×226 維持 | 実クライアント 10 目視＋レイアウトテスト | **検証済み** | VQA 再判定 OK（重なりなし） |
| B-10 上振れ通知の実値判定 | 単体（サーバー側ロジック）＋コード監査 | 単体のみ検証済み | クライアント `PullOutcome` に upside なし（設計注記） |
| B-11 天井ラベル誤付与修正 | 単体（`B279S1FixTest`）＋ライブ b248 B248-11 | **検証済み** | 天井ステップ PASS・`pityLabelSuffix` テスト |
| B-12 日次境界 | — | 対象外（現状維持） | ユーザー確認 Q2 |
| D-1 履歴・図鑑 | 単体＋ライブ b248 B279-1＋実クライアント 11/12/12b/12c/13 VQA | **検証済み** | `B279S2LedgerBridgeRecoveryTest`（移行・prune300・distinct）＋`B279WireCodecTailTest`＋b248 履歴行増加＋VQA 再判定 PASS。保持 300 件超過の prune は単体 |
| D-2 極上説明の一本化・券面 | 単体 | **検証済み（単体）** | `GachaLevelBandsTest`（GOKUJO 除外）・`GachaTicketItemsLoreTest` |
| D-3 再抽選修正 | 単体＋ライブ b248 B248-11 リロール導線 | **検証済み** | `GachaRerollCostsTest`・b248 Run1/Run2 PASS |
| D-4 正規キー化・プール版 | 単体 | **検証済み（単体）** | `B279S1ContractTest`・`GachaSessionStoreTest`・`B279S1FixTest` |
| D-5 台帳自動再開 | 単体（照会 5 分岐・単一デッドライン・再履行・demote・二重履行防止） | **単体のみ検証済み（実機再開は未検証）** | `B279S2LedgerBridgeRecoveryTest`・`CurrencyCoreChargeLookupTest`。実機再起動を挟む自動再開はライブに含めず（起動スモークのみ） |
| D-7 履歴通知 | 単体 | 単体のみ検証済み | `LifeNotesTest`（UNCOMMON 上振れ）。店購入イベントの実機確認は未実施 |
| D-8 設定検証 | 単体＋onEnable 検証テスト | **検証済み（単体）** | `B279S1FixTest` freeSpin 境界・`B279S2` 設定検証（enchant-max-level 0、reroll 巨大値、非整数重み、NaN） |
| スキーマ v1→v2 移行 | 単体＋ライブ b248 B248-0＋実クライアント起動 | **検証済み** | `B279S2LedgerBridgeRecoveryTest`（v1 行保持・21 テーブル） |
| Core 照会 API | 単体（read-only・payload hash・currencyId） | **検証済み（単体）** | `CurrencyCoreChargeLookupTest`・`CurrencyServiceChargeLookupDefaultTest` |

### 未検証事項（明記）
- **D-5 の実機再起動を挟む自動再開**: 単体テストが正本。Paper 再起動＋凍結行作成を挟むライブ手順は実施していない。
- **A-1** の実イベントでの入力競合排他、**A-4** の模擬イベント単体テスト、**A-7** の極上 TX 失敗実機、**A-2** の ClickType 実機負対照。
- **B-1/B-2/B-4/B-5/B-6** の実クライアント操作カット（単体・コード監査のみ）、**B-3** の CLAIM 案内分岐実機、**D-7** の店購入イベント実機。
- ユーザーによる実クライアント手触り・最終目視（B-279 全体の操作感）。

---

## 8. 保護対象・検証スロットの残置

- 保護対象（本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・人 OP 名）は未接触／非出力。
- `distribution/manifests/platform-s0-s3.json`: `fugu-core-plugin` sha256 `fa6db178…` / deploymentId `3b7c3f59…` へ更新（FuguCore.jar 変更に伴う正規手順）。
- 検証スロットの退避物（`%LOCALAPPDATA%\Temp\opencode\`）: `b279-claim-proof-backup-slot-3`、`b279-claim-proof-backup-slot-2`、`b279-ledger-backup-slot-2`、`b279-fugugacha-dir-backup-slot-2`、`b279-preflight-temp`。
- `slot-3` の残置: `gacha-ledger.db` に `WIN_TRANSFER_FAILED_FROZEN` スピン 1 行（`371da496-b373-4de0-89ff-0dc351483980`、国庫残高不足による検証データ）。管理コマンド `/gacha admin casino mark-spin-resolved 371da496-b373-4de0-89ff-0dc351483980 <evidence>` で解決可能。slot-3 の国庫残高は 78,748 minor と少ないため、スロット検証には slot-2（検証後 1,173,966 minor 以上）または slot-1 を使うのが安全。
- `slot-2` は初回クリーン化済み・b248/実クライアント検証後も未確定セッションなし。claim-proof 台帳は新 deploymentId で再初期化済み。
- パトロール残置 P2: AR-01（S1 統合テスト不足）、D-01（`LEDGER_CONTRADICTION_FROZEN` の管理コマンド解消経路なし）、D-02（ログイン時消費復旧判定の単体テスト不足）。P3 は各パトロールレポート参照。
- Visual QA 残置 P3: 狭幅タイトルバー末尾の省略、履歴/図鑑リボン色基準の差。

---

## 9. main 統合

- main 基準 `4146c12e`（B-272 統合後）へ `feat/b279-gacha-overhaul`（`cc005da9`）を `--no-ff` マージし、マージコミット **`3430cf62`** を作成（2026-12-19 16:29 JST 頃、merge lease `lease-62660eedb60f`）。
- コンフリクトは `distribution/manifests/platform-s0-s3.json` の `fugu-core-plugin` sha256 / deploymentId の 1 ファイルのみ（`GachaPullService.java` は B-272 ActionBar 仲裁と自動マージ成功）。main の B-272＋B-279 統合ソースで `:fugu-core-plugin:jar` を再ビルドし、新 FuguCore.jar sha256 `f3a31fb7e4b487fe87f6d3731c28501da5c306b9a3d0714cd6c287a1892bfc55` / deploymentId `b7c5bced5af0fb3f3ce3fe342ee43b04fa68262b6f20545366bb664048b4c0e8` を算出して manifest を解消。
- マージ後コードでの単体テスト再実行（`--no-daemon --continue`、`:fugu-core-api:test :fugu-core-paper:test :fugu-gacha:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-core-plugin:test`）: **BUILD SUCCESSFUL / 393 suites / 2,609 tests / failures 0 / errors 0 / skipped 1（既知 `PlayerdataPathsTest`）**（[unit-tests-main-merge.txt](./2026-12-19-B-279-unit-tests-main-merge.txt)）。
- 注: 実機検証（b175/b248/実クライアント）は B-279 単独ビルド（FuguCore.jar sha256 `fa6db178…`）に対して実施済み。main 統合後の FuguCore.jar は B-272 ActionBar 仲裁を含む再ビルド版のため sha256 が変わるが、統合後単体テストと ActionBar 仲裁の既存検証（B-272）で担保。
- main の未追跡分析メモ 2 件（本バッチの設計メモ・改善候補メモ）はコミットに同一内容が含まれるため、マージ前に Temp へ退避して整合を確認。他の未追跡物（`distribution/spikes/cooking-models/__pycache__/`、`docs/audits/2026-12-19-jinarashi-recheck/`）は未接触。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を本バッチ完了内容で更新し、`docs/batches/B-279-GACHA-OVERHAUL.md` を `CLOSED PASS` に確定。

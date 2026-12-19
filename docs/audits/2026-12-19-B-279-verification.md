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

### Fix-5 監査対応後（2026-12-19 19:05 JST 頃）

- 実行コマンドは上記と同じ（`:fugu-core-api:test :fugu-core-paper:test :fugu-gacha:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-core-plugin:test --no-daemon --continue`）。
- 結果: **BUILD SUCCESSFUL / 394 suites / 2,637 tests / failures 0 / errors 0 / skipped 1（既知: `PlayerdataPathsTest#liveWorldFolderUsesModernLayoutWhenPresent`）**。
- 証跡: [fix5-unit-tests.txt](./2026-12-19-B-279-fix5-unit-tests.txt) / [fix5-unit-tests-summary.txt](./2026-12-19-B-279-fix5-unit-tests-summary.txt)
- 内訳: `fugu-core-api` 38/282、`fugu-core-paper` 29/181、`fugu-gacha` 49/313、`fugu-companion-client` 137/925、`fugu-companion-fabric` 80/559、`fugu-core-plugin` 61/377（skip 1 既知）。
- 追加・更新テスト: `B279AuditRemediationTest`（極上準備行必須・TX内検証・consumption業務完了ガード・破損セッション take/put 保護・天井 48/49/50 境界・NOT_FOUND→UNKNOWN_FREEZE）、`B279S2LedgerBridgeRecoveryTest`（NOT_FOUND 凍結・Phase2 証拠ゲート・破損削除拒否）、`B279S1FixTest`（破損原本保護）、`B279WireCodecTailTest`／`GachaProtocolCompat4WayTest`（`selectionEchoRequestId` 往復・欠落既定・取消・順序逆転・非既定価格）、`FuguGachaScreenPureLogicTest`／`GachaSendResultTest`（因果エコー・タイムアウト復帰・pending open triple・価格不明）、`CurrencyCoreChargeLookupTest`（currencyId 必須・別通貨 PAYLOAD_MISMATCH）。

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

### Fix-5 監査対応パトロール（受付 47fd3588・4 体並列・2026-12-19）

| 担当 | 判定 | 件数 | 主な確認範囲 |
|---|---|---|---|
| Patrol-A（サーバー台帳・復旧） | **PASS** | P0=0 / P1=0 / P2=2 / P3=4 | A-7 準備必須化、D-5 証拠条件、A-5 原本保全、回帰 |
| Patrol-B（Protocol・Core 照会） | **PASS** | P0=0 / P1=0 / P2=1 / P3=2 | `selectionEchoRequestId` 互換、Bridge 配線、currencyId 必須・read-only |
| Patrol-C（クライアント画面・通信） | **PASS** | P0=0 / P1=0 / P2=0 / P3=1 | B-1 因果エコー、B-5 triple 保留、B-7 価格不明、Codec 互換 |
| Patrol-D（Savant 横断） | **PASS** | P0=0 / P1=0 / P2=3 / P3=7 | 監査 P1 4 件・全ゲートの横断照合 |

- パトロール後の P2/P3 小修正: 極上ミス演出を永続化・TX成功後へ移動、`prepareGokujo` 例外時の凍結/終了保証、`GachaSessionStore.take/put` の破損原本保護と `fromRow` の Registry 非依存 air 判定、準備行の hit=0/1 厳密検証、B-5 非 actionable 時の保留維持、`pullCoin` の scale 検証、`hasLegacyB279TailDefaults` に echo 追加、履歴・図鑑ツールチップへの参照表示注記、天井 streak=50 境界テスト追加。追加修正後も単体 **2,637 tests PASS**。
- 残置 P2（非ブロッキング）: Bridge の echo 設定/クリア配線に直接単体テストなし（codec・UI 側で検証）／サービス層の persist 読戻し失敗・ログイン復旧の直接単体テスト不足（台帳 TX 検証とコード監査で確認）。残置 P3 は各パトロール結果参照。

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

### Fix-5 監査対応後（slot-2・2026-12-19 19:06〜19:30 JST）

- 配備: `stage-prod-26.2.ps1 -Target auto -StageS5 -StageS6F -StageNext -StageS9 -StageS10`（ビルド込み）を成功。Fix-5 の **FuguCore.jar sha256 `2e5805fe49763bbe417853d4c658c75a9a3faf1c5f897b2b4ac67bd3cd18939b` / deploymentId `9c4a0b984d040b7717461eb581df03c1ab71e6b81b096e6b94b1f357cdb4459b`** へ `platform-s0-s3.json` を更新（[fix5-stage-prod-slot2-log.txt](./2026-12-19-B-279-evidence/fix5-stage-prod-slot2-log.txt)）。
- 新 deploymentId に伴い slot-2 の旧 claim-proof 台帳（anchor/db/外部 ledger）を `b279-fix5-claim-proof-backup-slot-2` へ退避して再初期化。初回 b248（19:00 頃）は deployment id mismatch の claim-proof 検証エラーで `fuguVia=1`／FAIL となったため環境要因として切り分け、退避・再初期化後に再実行（失敗証跡 [fix5/live/b248-run1-initial-deploy-mismatch.json](./2026-12-19-B-279-evidence/fix5/live/b248-run1-initial-deploy-mismatch.json)）。
- **b248-gacha-ticket-pity（slot-2）: 2 回連続 PASS**
  - Run1 `20261219-190649-slot-2-p49324-b248-gacha-ticket-pity.json` / Run2 `20261219-191221-slot-2-p51768-b248-gacha-ticket-pity.json`。各 15/15 ステップ・`fuguVia=0`・errors=1（既知の ProposalBridge verify 警告のみ）・properties/ops/config SHA 一致。証跡: [fix5/live/...run1](./2026-12-19-B-279-evidence/fix5/live/20261219-190649-slot-2-p49324-b248-gacha-ticket-pity.json) / [run2](./2026-12-19-B-279-evidence/fix5/live/20261219-191221-slot-2-p51768-b248-gacha-ticket-pity.json)。
- **b175-gacha-reborn-core（slot-2）: 2 回連続 PASS**
  - Run1 `20261219-191855-slot-2-p50540-b175-gacha-reborn-core.json` / Run2 `20261219-193011-slot-2-p22368-b175-gacha-reborn-core.json`。各 7/7 ステップ・`fuguVia=0`・errors=1（既知の ProposalBridge 警告のみ）・properties/ops/config SHA 一致。証跡: [fix5/live/...run1](./2026-12-19-B-279-evidence/fix5/live/20261219-191855-slot-2-p50540-b175-gacha-reborn-core.json) / [run2](./2026-12-19-B-279-evidence/fix5/live/20261219-193011-slot-2-p22368-b175-gacha-reborn-core.json)。

---

## 5. 実クライアント OpenGL（`auction-gacha-ui -RequireCompanion`）

- **2 回連続 PASS（Fix-4 後・slot-2）**
  - Run1 `20261219-162014-slot-2-p44964-auction-gacha-ui` / Run2 `20261219-162139-slot-2-p7184-auction-gacha-ui`。
  - 各 15 スクリーンショット（01〜13 ＋ `12b-gacha-codex-page2.png` ＋ `12c-gacha-codex-page3.png`）、`reportPass=true`・`clientExitCode=0`・`timedOut=false`・`fuguErrors=0`・`COMPANION_GATE verified=True`（gateEnabled=True configureAccepted=True legacyFailOpen=False）・`B279 evidence ok=True`（found 11-/12-、steps: auction_history, gacha_history_demo, gacha_codex_demo, gacha_codex_page2_demo, gacha_codex_page3_demo, gacha_history_page2_demo）・FuguCore config / server.properties / ops.json SHA-256 一致復元・properties/ops/config 復元一致。
  - 証跡: [run1/](./2026-12-19-B-279-evidence/run1/) / [run2/](./2026-12-19-B-279-evidence/run2/)（各 15 PNG＋report.json＋summary.json＋ログ）。
- Visual QA 初回 FAIL を受け Fix-4 を実施し、上記 2 回連続を再取得した（初回の実行は最終証跡から置き換え）。

### Fix-5 監査対応後（slot-2・2026-12-19 19:30/19:32 JST）

- **2 回連続 PASS**
  - Run1 `20261219-193051-slot-2-p48424-auction-gacha-ui` / Run2 `20261219-193202-slot-2-p26740-auction-gacha-ui`。
  - 各 15 スクリーンショット（01〜13＋`12b`/`12c`）、`reportPass=true`・`clientExitCode=0`・`timedOut=false`・`fuguErrors=0`・`COMPANION_GATE verified=True`・`B279 evidence ok=True`・config/properties/ops SHA 一致復元（[fix5-real-client-run1.log](./2026-12-19-B-279-evidence/fix5-real-client-run1.log) / [run2.log](./2026-12-19-B-279-evidence/fix5-real-client-run2.log)）。
  - 証跡: [fix5/run1/](./2026-12-19-B-279-evidence/fix5/run1/) / [fix5/run2/](./2026-12-19-B-279-evidence/fix5/run2/)（各 15 PNG＋report/summary/ログ）。

---

## 6. Visual QA

- 記録: [2026-12-19-B-279-visual-qa.md](./2026-12-19-B-279-visual-qa.md)
- 初回（8 枚・`gemini-4-neon-high`）: **FAIL（P0=0 / P1=3 / P2=2 / P3=1）** — 履歴行の `...` 切れによる必須情報欠落、図鑑の帯切れ、図鑑 2〜3 ページ目未撮影、ページ表示上の暗色帯、狭幅見出し `✦...`。
- Fix-4 後再判定（11 枚・`gemini-4-neon-high`）: **PASS（P0=0 / P1=0 / P2=0 / P3=2）**。前回 Fail 5 点はすべて解消。残 P3 は狭幅タイトルバー末尾の省略（左棚で確認可）と履歴（結果ティア色）／図鑑（チケット色）のリボン色基準の差（非ブロッキング）。
- Fix-5 後再確認（9 枚・`gemini-4-neon-high`、call_id `bcall_01a28ddd-40fe-788b-835d-87df761b2520`）: **PASS（P0=0 / P1=0 / P2=0 / P3=0）**。対象は [fix5/run1](./2026-12-19-B-279-evidence/fix5/run1/) の 05/10/11/12/12b/12c/13 と [fix5/run2](./2026-12-19-B-279-evidence/fix5/run2/) の 11/12。表示回帰・文字化け・切れ・重なりなし。参照表示注記はツールチップ追記のため静止画のレイアウトは不変。

---

## 7. 項目別検証マトリクス・未検証事項

| 項目 | 検証方法 | 結果 | 証拠・備考 |
|---|---|---|---|
| A-1 入力競合排他 | 単体（probe デフォルト/セッター）＋コード監査 | 単体のみ検証済み | `B279S1FixTest`。実 `PlayerInteractEvent` での着席中クリック操作は未実施 |
| A-2 旧 GUI クリック限定 | 単体（コード）＋ライブ b175 既存操作回帰 | 検証済み（間接） | b175 Run1/Run2 PASS。ClickType 限定の実機負対照は単体なし |
| A-3 open10 lore 明示 | 単体＋ライブ b175 追加ステップ | **検証済み** | b175 Run1/Run2 の `slot19 lore dynamic target ok` |
| A-4 模擬設置の印なし | コード監査＋ライブ b248 の設置箱負対照 | ライブ負対照 PASS・単体なし | b248 Run1/Run2 の B248-2。模擬イベント単体テストは未実施 |
| A-5 破損セッション凍結＋管理コマンド | 単体＋ライブ b248 B279-2 | **検証済み** | Fix-5: 削除経路を無効化し原本・関連台帳を非破壊保持（`GachaCommand`/`GachaLedgerDb`/`GachaSessionStore.take/put` ガード、`B279S2LedgerBridgeRecoveryTest`・`B279AuditRemediationTest`・`B279S1FixTest`）。b248 B279-2 は `ERR` 負対照 PASS |
| A-6 極上 Fail-Closed | 単体 | **検証済み（単体）** | `GokujoPrizePoolTest`（空/重み0/確率範囲外の例外） |
| A-7 極上失敗返却＋準備永続化 | 単体（台帳 TX・準備行検証・復旧）+コード監査 | 単体のみ検証済み（実機TX失敗は未検証） | Fix-5: 準備保存＋読戻し一致必須、失敗時凍結のみ、TX内準備行一致、復旧は保存行のみ再利用。`B279AuditRemediationTest` |
| A-8 券面誤記 | 単体（gacha/core 両方） | **検証済み（単体）** | `GachaTicketItemsLoreTest`・`B279S1ContractTest` |
| B-1 券種切替ロック | 単体（PureRules）＋コード監査 | 単体のみ検証済み | Fix-5: `selectionEchoRequestId` 因果一致（requestId+rarity+epoch+gen）、タイムアウトは確定選択へ復帰。実機の選択操作カットなし |
| B-2 失敗通知優先 | 単体（PureRules）＋コード監査 | 単体のみ検証済み | 実機の失敗通知カットなし |
| B-3 未受取件数の台帳化・案内 | 単体＋実クライアント 05/11 表示 | **検証済み（単体＋補助）** | `B279S2LedgerBridgeRecoveryTest` |
| B-4 残高取得成否 | 単体 | 単体のみ検証済み | 失敗表示の実機カットなし |
| B-5 画面遷移保留統一 | 単体（triple 一致）+コード監査 | 単体のみ検証済み | Fix-5: `(connectionEpoch, screenGen, seq)` 最新のみ保持、open=false/切断/世代変更で破棄、非 actionable は保持。`GachaSendResultTest` |
| B-6 送信失敗の可視化 | 単体（`GachaSendResultTest`） | 単体のみ検証済み | 実機の失敗通知は未検証 |
| B-7 コイン価格行 | 実クライアント 05 目視＋単体 | **検証済み** | Fix-5: サーバー `pullCostMinor` 表示、seq<=0/負値/scale負は「価格不明」＋有料操作保留。VQA 再確認 OK（`コイン1回: ¥100 (コモン)`） |
| B-8 桁・排出目安の設定追従 | 単体＋実クライアント 05/12 | **検証済み** | `GachaSnapshotFormatTest`＋VQA OK（主帯 Lv.1〜9 / 上振れ Lv.10） |
| B-9 最小 360×226 維持 | 実クライアント 10 目視＋レイアウトテスト | **検証済み** | VQA 再判定 OK（重なりなし） |
| B-10 上振れ通知の実値判定 | 単体（サーバー側ロジック）＋コード監査 | 単体のみ検証済み | クライアント `PullOutcome` に upside なし（設計注記） |
| B-11 天井ラベル誤付与修正 | 単体（`B279S1FixTest`）＋ライブ b248 B248-11 | **検証済み** | 天井ステップ PASS・`pityLabelSuffix` テスト |
| B-12 日次境界 | — | 対象外（現状維持） | ユーザー確認 Q2 |
| D-1 履歴・図鑑 | 単体＋ライブ b248 B279-1＋実クライアント 11/12/12b/12c/13 VQA | **検証済み** | `B279S2LedgerBridgeRecoveryTest`（移行・prune300・distinct）＋`B279WireCodecTailTest`＋b248 履歴行増加＋VQA 再判定 PASS。保持 300 件超過の prune は単体 |
| D-2 極上説明の一本化・券面 | 単体 | **検証済み（単体）** | `GachaLevelBandsTest`（GOKUJO 除外）・`GachaTicketItemsLoreTest` |
| D-3 再抽選修正 | 単体＋ライブ b248 B248-11 リロール導線 | **検証済み** | `GachaRerollCostsTest`・b248 Run1/Run2 PASS |
| D-4 正規キー化・プール版 | 単体 | **検証済み（単体）** | `B279S1ContractTest`・`GachaSessionStoreTest`・`B279S1FixTest` |
| D-5 台帳自動再開 | 単体（照会分岐・単一デッドライン・証拠ゲート再履行・demote・二重履行防止） | **単体のみ検証済み（実機再開は未検証）** | Fix-5: `NOT_FOUND` は UNKNOWN_FREEZE、Phase2 は UNFULFILLED_FROZEN＋COMMITTED＋許可 action_kind のみ、`hasConsumptionBusinessCompletion` ガード。`B279S2LedgerBridgeRecoveryTest`・`B279AuditRemediationTest`・`CurrencyCoreChargeLookupTest`。実機再起動を挟む自動再開はライブに含めず |
| D-7 履歴通知 | 単体 | 単体のみ検証済み | `LifeNotesTest`（UNCOMMON 上振れ）。店購入イベントの実機確認は未実施 |
| D-8 設定検証 | 単体＋onEnable 検証テスト | **検証済み（単体）** | `B279S1FixTest` freeSpin 境界・`B279S2` 設定検証（enchant-max-level 0、reroll 巨大値、非整数重み、NaN） |
| スキーマ v1→v2 移行 | 単体＋ライブ b248 B248-0＋実クライアント起動 | **検証済み** | `B279S2LedgerBridgeRecoveryTest`（v1 行保持・21 テーブル） |
| Core 照会 API | 単体（read-only・payload hash・currencyId 必須） | **検証済み（単体）** | Fix-5: `currencyId` 非空必須・推測フォールバック撤去・別通貨は `PAYLOAD_MISMATCH`。`CurrencyCoreChargeLookupTest`・`CurrencyServiceChargeLookupDefaultTest` |

### 未検証事項（明記）
- **D-5 の実機再起動を挟む自動再開**: 単体テストが正本。Paper 再起動＋凍結行作成を挟むライブ手順は実施していない。
- **A-1** の実イベントでの入力競合排他、**A-4** の模擬イベント単体テスト、**A-7** の極上 TX 失敗・書込読戻し失敗の実機、**A-2** の ClickType 実機負対照。
- **B-1/B-2/B-4/B-5/B-6** の実クライアント操作カット（単体・コード監査のみ）、**B-3** の CLAIM 案内分岐実機、**D-7** の店購入イベント実機。Fix-5 の実クライアント 2 回連続は正常系の画面回帰・スクリーンショット検証であり、選択競合・送信失敗・残高取得失敗・保留 open の実操作カットを合格扱いしない。
- **Fix-5 の履歴・図鑑参照表示注記**: ツールチップ文字列の単体テストで確認。ホバー表示の実機スクリーンショットは未取得（静止画レイアウトは VQA 済み）。
- ユーザーによる実クライアント手触り・最終目視（B-279 全体の操作感）。

---

## 8. 保護対象・検証スロットの残置

- 保護対象（本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・人 OP 名）は未接触／非出力。
- `distribution/manifests/platform-s0-s3.json`: 初回は `fa6db178…`/`3b7c3f59…`、main 統合後は `f3a31fb7…`/`b7c5bced…`、**Fix-5 ブランチ版は `2e5805fe49763bbe417853d4c658c75a9a3faf1c5f897b2b4ac67bd3cd18939b` / deploymentId `9c4a0b984d040b7717461eb581df03c1ab71e6b81b096e6b94b1f357cdb4459b`**、**Fix-5 main 取り込み後は `b0d4b29335a4f38305d26e10caa3bd1c20fa54b1b5f375ecaec2e763eb5185ac` / deploymentId `dc7dd2253631d758d92ecdfbb8dec21502a9409e1ee0d6b2bcdef7d4ebfef523`** へ更新（FuguCore.jar 変更に伴う正規手順。保護対象への操作許可ではない）。
- 検証スロットの退避物（`%LOCALAPPDATA%\Temp\opencode\`）: `b279-claim-proof-backup-slot-3`、`b279-claim-proof-backup-slot-2`、`b279-ledger-backup-slot-2`、`b279-fugugacha-dir-backup-slot-2`、`b279-preflight-temp`、`b279-fix5-claim-proof-backup-slot-2`、`b279-fix5-merged-claim-proof-backup-slot-2`、`b279-fix5-preflight`、`b279-main-untracked-backup`。
- `slot-3` の残置: `gacha-ledger.db` に `WIN_TRANSFER_FAILED_FROZEN` スピン 1 行（`371da496-b373-4de0-89ff-0dc351483980`、国庫残高不足による検証データ）。管理コマンド `/gacha admin casino mark-spin-resolved 371da496-b373-4de0-89ff-0dc351483980 <evidence>` で解決可能。slot-3 の国庫残高は 78,748 minor と少ないため、スロット検証には slot-2（検証後 1,173,966 minor 以上）または slot-1 を使うのが安全。
- `slot-2` は Fix-5 配備後、claim-proof 台帳を deploymentId `9c4a0b98…` で再初期化済み。b248/b175/実クライアント 2 回連続後も未確定セッションなし。今回の Fix-5 検証用 manifest は main 統合時に他レーンとの競合を再確認する。
- パトロール残置 P2: 初回（AR-01 S1 統合テスト不足、D-01 `LEDGER_CONTRADICTION_FROZEN` 管理コマンド経路なし、D-02 ログイン時消費復旧判定の単体テスト不足）、Fix-5（Bridge echo 設定/クリア配線の直接単体テストなし、サービス層の persist 読戻し失敗・ログイン復旧直接テスト不足）。P3 は各パトロール結果参照。
- Visual QA 残置 P3: 初回・Fix-4 の 2 件（狭幅タイトルバー末尾の省略、履歴/図鑑リボン色基準の差）。Fix-5 再確認は P0〜P3=0。

---

## 9. main 統合

- main 基準 `4146c12e`（B-272 統合後）へ `feat/b279-gacha-overhaul`（`cc005da9`）を `--no-ff` マージし、マージコミット **`3430cf62`** を作成（2026-12-19 16:29 JST 頃、merge lease `lease-62660eedb60f`）。
- コンフリクトは `distribution/manifests/platform-s0-s3.json` の `fugu-core-plugin` sha256 / deploymentId の 1 ファイルのみ（`GachaPullService.java` は B-272 ActionBar 仲裁と自動マージ成功）。main の B-272＋B-279 統合ソースで `:fugu-core-plugin:jar` を再ビルドし、新 FuguCore.jar sha256 `f3a31fb7e4b487fe87f6d3731c28501da5c306b9a3d0714cd6c287a1892bfc55` / deploymentId `b7c5bced5af0fb3f3ce3fe342ee43b04fa68262b6f20545366bb664048b4c0e8` を算出して manifest を解消。
- マージ後コードでの単体テスト再実行（`--no-daemon --continue`、`:fugu-core-api:test :fugu-core-paper:test :fugu-gacha:test :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-core-plugin:test`）: **BUILD SUCCESSFUL / 393 suites / 2,609 tests / failures 0 / errors 0 / skipped 1（既知 `PlayerdataPathsTest`）**（[unit-tests-main-merge.txt](./2026-12-19-B-279-unit-tests-main-merge.txt)）。
- 注: 実機検証（b175/b248/実クライアント）は B-279 単独ビルド（FuguCore.jar sha256 `fa6db178…`）に対して実施済み。main 統合後の FuguCore.jar は B-272 ActionBar 仲裁を含む再ビルド版のため sha256 が変わるが、統合後単体テストと ActionBar 仲裁の既存検証（B-272）で担保。
- main の未追跡分析メモ 2 件（本バッチの設計メモ・改善候補メモ）はコミットに同一内容が含まれるため、マージ前に Temp へ退避して整合を確認。他の未追跡物（`distribution/spikes/cooking-models/__pycache__/`、`docs/audits/2026-12-19-jinarashi-recheck/`）は未接触。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を本バッチ完了内容で更新し、`docs/batches/B-279-GACHA-OVERHAUL.md` を `CLOSED PASS` に確定。

---

## 10. Fix-5 監査対応（受付 47fd3588・2026-12-19）

### 10.1 監査結果と対応
- 静的監査（受付 `47fd358857763e7402e88d839b0c8b4040da6050d7b1be8830637975aee221ed`、比較用 worktree `wt-b279-audit`）で「保留（P1 4 件＋照合保留）」を受け、[監査対応記録](./2026-12-19-B-279-audit-remediation.md)・計画書 §9・設計メモ §7 のとおり Fix-5 を実施。
- **P1-1 A-7**: `persistGokujoPrepare` を保存＋読戻し検証必須化、失敗時は凍結のみ（履行 TX・通知・履歴なし）。`fulfillConsumptionTx` で準備行（player/hit/claim/prize/label）を再検証、ログイン復旧は保存済み準備行のみ再利用し欠落時は再抽選せず凍結。ミス演出は永続化・TX 成功後へ移動。
- **P1-2 D-5**: Core `NOT_FOUND` は `UNKNOWN_FREEZE`（`CHARGE_REJECTED_DEFINITIVE` 自動遷移停止）。Phase2 再履行は `CHARGE_CONFIRMED_UNFULFILLED_FROZEN`＋`chargeOpId` 非空＋`COMMITTED`＋許可 action_kind のみ、業務完了行ありはスキップ。ログイン消費復旧は `.dat` 証明＋既存業務行なし＋単一 TX 原子履行経路に限定し、`hasConsumptionBusinessCompletion` を TX 内でもガード。
- **P1-3 A-5**: `gacha_sessions` の破損セッション削除 DELETE 経路を撤去し、管理コマンドは破損判定後も `ERR INVALID_STATE_OR_CAS` で拒否（DB 変更・refresh なし）。`GachaSessionStore.take/put` も破損原本を削除・上書きしない。将来は原本保全・権利照合・別承認のオフライン手順（本バッチ対象外）。
- **P1-4 B-1/B-5**: S2C 末尾任意キー `selectionEchoRequestId` を追加（C2S 契約不変、旧サーバー欠落 `""`）。クライアントは requestId・rarity・connectionEpoch・screenGen が一致する echo のみで pending 解除、旧サーバーは 2 秒で直前の確定選択へ復帰。`pendingGachaOpen` は `(connectionEpoch, screenGen, seq)` 最新のみ保持し、open=false・切断・世代変更で破棄、非 actionable は保持して次 tick 再判定。
- **その他**: `ChargeLookupRequest.currencyId` 必須化・`CurrencyCore` の明示通貨単一照合（別通貨は `PAYLOAD_MISMATCH`）、B-7 価格不明時「価格不明」＋送信拒否（固定 100C フォールバックなし）、履歴・図鑑ツールチップに参照表示注記、天井境界 48/49/50 テスト、4 組互換テスト拡充。

### 10.2 検証結果（Fix-5 版）
- **単体（Fix-5 ブランチ版）**: **394 suites / 2,637 tests / failures 0 / errors 0 / skipped 1（既知）**。証跡 [fix5-unit-tests.txt](./2026-12-19-B-279-fix5-unit-tests.txt) / [fix5-unit-tests-summary.txt](./2026-12-19-B-279-fix5-unit-tests-summary.txt)。
- **独立パトロール**: 4 体（Ember×3＋Savant×1）すべて **PASS（P0=0 / P1=0）**。P2/P3 の実害防止項目を追加修正後、上記単体テスト再実行 PASS。
- **実機・実クライアント（Fix-5 ブランチ版 FuguCore.jar `2e5805fe…` / deploymentId `9c4a0b98…`、slot-2）**:
  - `b248-gacha-ticket-pity`: **2 回連続 PASS**（各 15/15、`fuguVia=0`、errors=1 ProposalBridge のみ）
  - `b175-gacha-reborn-core`: **2 回連続 PASS**（各 7/7、`fuguVia=0`、errors=1 ProposalBridge のみ）
  - `auction-gacha-ui -RequireCompanion`: **2 回連続 PASS**（各 15 枚、`fuguErrors=0`、Companion ゲート検証、SHA 一致復元）
  - Visual QA（9 枚、`gemini-4-neon-high`）: **PASS（P0=0 / P1=0 / P2=0 / P3=0）**
  - 証跡: [fix5/](./2026-12-19-B-279-evidence/fix5/) / [fix5-stage-prod-slot2-log.txt](./2026-12-19-B-279-evidence/fix5-stage-prod-slot2-log.txt) / [fix5-real-client-run1.log](./2026-12-19-B-279-evidence/fix5-real-client-run1.log) / [fix5-real-client-run2.log](./2026-12-19-B-279-evidence/fix5-real-client-run2.log)

### 10.3 main 取り込み後（統合版）
- 作業ブランチへ `main`（`a6d7721d`、B-243a/B-285/B-283/B-260/B-270 等を含む）をマージし、統合後コードで単体テストを再実行: **405 suites / 2,773 tests / failures 0 / errors 0 / skipped 1（既知）**（[fix5-unit-tests-merged.txt](./2026-12-19-B-279-fix5-unit-tests-merged.txt) / [summary](./2026-12-19-B-279-fix5-unit-tests-merged-summary.txt)）。内訳: core-api 41/324、core-paper 29/181、gacha 52/362、companion-client 137/935、companion-fabric 85/594、core-plugin 61/377（skip 1）。
- 統合版 FuguCore.jar: sha256 `b0d4b29335a4f38305d26e10caa3bd1c20fa54b1b5f375ecaec2e763eb5185ac` / deploymentId `dc7dd2253631d758d92ecdfbb8dec21502a9409e1ee0d6b2bcdef7d4ebfef523` を `platform-s0-s3.json` へ反映し、slot-2 へ `stage-prod` 成功（[fix5-merged-stage-prod-slot2-log.txt](./2026-12-19-B-279-evidence/fix5-merged-stage-prod-slot2-log.txt)）。旧 claim-proof 台帳は `b279-fix5-merged-claim-proof-backup-slot-2` へ退避して再初期化。
- 統合版実機: `b248-gacha-ticket-pity` **2 回連続 PASS**（19:41/19:47、各 15/15、`fuguVia=0`）／`b175-gacha-reborn-core` **2 回連続 PASS**（19:52/19:53、各 7/7、`fuguVia=0`）／properties/ops/config SHA 一致。証跡: [fix5-merged/live](./2026-12-19-B-279-evidence/fix5-merged/live/) と [fix5-merged-live-*.log](./2026-12-19-B-279-evidence/)。
- 統合版の実クライアント再実行は、他レーン（`b243a-showcase`）が `gui-client` を 20:51 JST まで保持していたため実施できず。Fix-5 ブランチ版の実クライアント 2 回連続（同一 B-279 変更、main 取り込みは非 Gacha モジュール）を証跡とし、統合版実クライアントは未実施と明記する。
- **版の区別**: 初回実機は単独版 `fa6db178…`、初回 main 統合後単体は統合版 `f3a31fb7…`、Fix-5 ブランチ版実機は `2e5805fe…`、Fix-5 main 取り込み後実機は `b0d4b293…`。各証跡・ログの対象版を混同しない。未撮影の B-1/B-2/B-4/B-5/B-6 の実操作カット、D-5 実機再起動再開、A-7 実機 TX 失敗等は引き続き未検証。

## 11. Fix-5 main 統合記録

- 基準 main `a6d7721d`（取り込み時点の main 最新は `84e81ac3` まで進行、該当ファイル重複なし）へ作業ブランチ `fix/b279-audit-remediation`（`7b606b60`、main `a6d7721d` 取り込み済み）を `--no-ff` マージし、**merge `fe6ff328`** を作成（2026-12-19 20:15 JST 頃、merge lease `lease-1d3122b9f521`）。
- 単体（main 取り込み後）: **405 suites / 2,773 tests / failures 0 / errors 0 / skipped 1（既知）**。
- 統合版 FuguCore.jar: sha256 `b0d4b29335a4f38305d26e10caa3bd1c20fa54b1b5f375ecaec2e763eb5185ac` / deploymentId `dc7dd2253631d758d92ecdfbb8dec21502a9409e1ee0d6b2bcdef7d4ebfef523`。slot-2 へ `stage-prod` 成功、`b248`/`b175` 各 2 回連続 PASS。統合版実クライアントは他レーンの `gui-client` 占有（20:51 JST まで）により未再実行（Fix-5 ブランチ版 2 回連続を証跡とし未実施を明記）。
- main の既存未追跡物・他レーン変更は未接触。保護対象（本番・`pins.json`・本番 DB・`secrets/`・人 OP 名）非接触。
- 監査再提出: 計画書・設計メモ・検証記録・監査対応記録の最終版をキューへ提出（結果は受付 ID とともに追記）。

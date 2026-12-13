# B-228a: Fugu Lounge 既存ボードゲーム・ラウンジ一括強化＆監査欠陥是正（`#43 fugu-lounge` 全 14 件 ＋ Companion ラウンジ 3 画面）

- **作成日**: 2026-12-13（最終監査反映済み）
- **状態**: **`CLOSED`**（2026-12-13 完了：全 14 件＋Companion 3 画面解消、単体 941 テスト PASS、独立パトロール全 8 レーン `P0=0/P1=0` PASS、2-Bot 5 シナリオ PASS、実クライアント 2 連 PASS＆独立マルチモーダル Visual QA 2 巡目 `P0=0/P1=0` PASS。証跡: [2026-12-13-B-228a-test-report.md](../audits/2026-12-13-B-228a-test-report.md) / [2026-12-13-B-228a-patrol.md](../audits/2026-12-13-B-228a-patrol.md)）
- **ブランチ / Worktree**: `feat/b235-lounge-lifegame` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b235-lounge-lifegame`
- **レーン ID**: `ses-b235-lounge-lifegame`（`B-228a+B-235` 統合レーン）
- **設計メモ（改訂 v2）**: [2026-12-13-B-228a-B-235-design.md](../audits/2026-12-13-B-228a-B-235-design.md)（監査反映済み：`synchronous=FULL` 維持・停止時一律返金廃止・受取権契約・単一参加予約）
- **参照監査元**: [2026-12-11-B-222-MASTER-DEFECT-LEDGER.md](../audits/2026-12-11-B-222-MASTER-DEFECT-LEDGER.md) / [group8.md](../audits/2026-12-11-B-222-group8.md) / [group2.md](../audits/2026-12-11-B-222-group2.md)
- **対象モジュール**:
  - `fugu-lounge`（`#43`：`[G8-M43-01]`〜`[G8-M43-14]` の `P0` 5 件・`P1` 8 件・`P2` 1 件＝計 14 件全件解消）
  - `fugu-companion-fabric`（`lounge/` パッケージ限定：`[G2-M11-04]` 対象のうちラウンジ 3 画面 `FuguLoungeScreen` / `FuguCardTableScreen` / `FuguRouletteScreen` の `removed()` クローズ通知・`DISCONNECT`/ワールド移動クローズ統一・`LoungeNetworking` 読取サイズ上限防御 ※`FuguCompanionClient.java` 非接触）
- **非接触対象**: `fugu-soundboard` / `fugu-jukebox-core` / `fugu-jukebox`（後続 `B-228b` で別途対応）、`fugu-core-paper`、`fugu-gacha`、`FuguCompanionClient.java`、`docs/STATUS.md`、`docs/NEXT-CONTEXT.md`、`pins.json`、本番環境・本番データ

---

## 1. 目的と位置づけ

`B-235`（3D フグ人生ゲーム）の実装に先立ち（または Wave 1 の純 Java エンジン＆3D モデル生成と並行して）、同じ `fugu-lounge` 基盤（エスクロー・家具購入・家具アイテム保護・SQLite DB・既存カード/ポーカー/ビリヤード/ダーツ/ルーレット/ブラックジャック/チンチロ・Companion ラウンジ 3 画面）に存在する `B-222` 監査指摘 **全 14 件＋Companion ラウンジ側 3 画面欠陥** を一括解消する。

既存ゲームで遊べなくなる・ゲーム内コインや家具を失う事象を個別に是正し、`B-235` で再利用する耐久性のある精算・座席・受取契約を先に固定する。安全性の保証は試験と独立レビューで裏付ける。`B-235` の先行は独立した純 Java 盤面・数学に限り、Lounge 共通経済・家具・UI 共通ファイルに触れない。

---

## 2. 対象欠陥一覧と修正方針

### 2.1 `P0` ブロッカー（5 件・全件必須解消）

| ID | 対象箇所 | 事象 | 修正方針 |
|---|---|---|---|
| **`[G8-M43-01]`** | `ChinchiroManager.java` | 確定対局の切断処理 | 結果を出すより前に、確定結果・参加者・精算操作 ID を保存。切断や停止は同じ結果を再開し、二重精算せず演出だけを終了する。結果未確定の中止は取得済み保持の解放のみ。 |
| **`[G8-M43-02]`** | `LoungeCommand.java`, `DartManager.java`, `BilliardManager.java` | 一般権限で `/lounge throw <u> <v>`・`/lounge shoot <power> [yaw]` が揺れ・ゲージ・距離検証をバイパスし確定 T20 / DBULL チート可能 | 座標/角度・強さ直指定は **`fugu.lounge.admin` かつ非賭け（`stakeMinor == 0`）ソロ練習限定** に制限。一般プレイヤーは引数なし（現在の視線・振動ゲージ値確定）のみ許可し、同一ワールド・距離 8m 以内検証を必須化。 |
| **`[G8-M43-03]`** | `LoungeProtectionListener.java`, `LoungeItems.java` | 木材ハーフブロック基底の高額家具アイテム（5,000〜20,000C）がかまど燃料・バニラクラフト・ホッパー搬入・オフハンド設置で焼失 | `PrepareItemCraftEvent` / `CraftItemEvent` / `CrafterCraftEvent` / `FurnaceBurnEvent` / `InventoryClickEvent`（かまど系燃料スロット・Shift移動）/ `InventoryMoveItemEvent`（ホッパー→かまど）で `LoungeItems.isLoungeItem` を完全遮断。`onPlayerInteract` の `OFF_HAND` 家具アイテム右クリックも確実にキャンセル（または設置抑止＋案内）し素設置を封鎖。 |
| **`[G8-M43-04]`** | `WagerEscrowCoordinator.java`, `LoungeEconomy.java`, `ChinchiroManager.java`, `LoungeDatabase.java` | 精算の途中停止・未確定保持 | §2.4 の永続状態を取得前に保存し、敗者の保持を直接回収する。既存システム口座の併用は対局別の原資・分配計画と市場からの独立性を必須条件にする。 |
| **`[G8-M43-05]`** | `LoungeInstallationManager.java`, `LoungeDatabase.java`, `WagerEscrowCoordinator.java` | 購入時のゲーム内コイン・家具の保全 | 課金前に購入意図を永続化。成功後は冪等な受取権作成、または先に永続化した返金の一方へ。満杯時は受取権を維持する。照会不能は保留のまま、回数上限で破棄しない。 |

### 2.2 `P1` 重要欠陥（8 件＋Companion 3 画面・全件解消）

| ID | 対象箇所 | 修正方針 |
|---|---|---|
| **`[G8-M43-06]`** | `TexasHoldemEngine.java`, `CardGameManager.java`, `CardGameSession.java`, `LoungeCommand.java`, `LoungeCompanionBridge.java`, `FuguCardTableScreen.java` | `HAND_OVER` のキャッシュアウトは、卓終了方式と個人離席方式を区別して §3 で選択。既存 `cashOut()` は卓全体を `MATCH_OVER` にするため個人操作へ直結しない。コイン持分、端数の割当、途中退出と残りプールの整合を検証。ブラインド上昇値も承認後に適用。 |
| **`[G8-M43-07]`** | `UnoEngine.java`, `OldMaidEngine.java`, `DaifugoEngine.java`, `CardGameManager.java` | 3 エンジンすべてに `eliminateOrForfeitSeat(int seat)` を実装。UNO＝手札を捨て札山へ返却し手番・`0`/`7` 対象から除外、ババ抜き＝ペア除去後残札を生存隣席へ分配し輪から除外、大富豪＝手札破棄＋最下位確定・手番スキップ。幽霊席勝利・山札枯渇を根絶。 |
| **`[G8-M43-08]`** | `BilliardManager.java`, `DartManager.java`, `SpeedEngine.java`, `CardGameManager.java` | ビリヤード・ダーツに手番タイムアウト（超過ペナルティ＋連続超過敗北）を追加。対人 `Speed` に片側「せーの！」後の自動めくりタイマーおよび全体無操作タイムアウトを追加（下記 §3 で秒数確認）。 |
| **`[G8-M43-09]`** | `BlackjackManager.java`, `RouletteManager.java`, `LoungeInstallationManager.java`, `LoungeCommand.java` | 非スピン/非ディール待機中（未ベット着席）の無操作タイムアウトおよびテーブル距離離脱（異ワールド含む）での自動退席を追加。`/lounge roulette`・`/lounge blackjack` コマンドにも同一ワールド・距離・禁止ワールド検証を強制。管理者 `/lounge admin remove` は非ロック着席者を強制退席させて回収可能にする（下記 §3 で数値確認）。 |
| **`[G8-M43-10]`** | `RouletteManager.java:1940-1961` | `releaseLockedHoldsRollback` の `ActiveHold` に実プレイヤー UUID を保持（または `Map<UUID, ActiveHold>` 渡し）し、`PendingOpRecord.playerUuid` に `new UUID(0L, 0L)` ではなく実プレイヤー UUID を記録。 |
| **`[G8-M43-11]`** | `ChinchiroManager.java` | ハードコード `MAX_STAKE_COINS` を廃止し `config.maxWagerMinor() / 100L` を参照。挑戦・受諾・ソロ全経路で `config.isDisallowedWorld(...)` を遮断。クイック設定 GUI タイトルを `LoungeTexts.guiTitle(...)`（`#3F3F3F` 規約）へ統一。 |
| **`[G8-M43-12]`** | `fugu-lounge/src/main/resources/plugin.yml` | `FuguGacha` 主コマンドと衝突する `coinflip`・`blackjack` エイリアスを撤去し、代替エイリアスへ整理（下記 §3 でユーザー確認）。 |
| **`[G8-M43-13]`** | `LoungeDatabase.java`, `LoungeInstallationManager.java`, `BilliardManager.java`, `CoinTossManager.java`, `LoungeCommand.java`, `LoungeMenuGui.java`, `LoungeCompanionBridge.java` | 現行 WAL＋`synchronous=FULL` を維持し、単一 DB 実行レーンで家具・耐久記録・戦績を非同期化。コイントス・チンチロの戦績 6 列を追加し、ブラックジャックも含め既存統計の表示 3 経路に反映。起動時は移行・復旧が確定するまで新規金融操作を受けない。 |
| **`[G2-M11-04]`（Lounge 範囲）** | `FuguLoungeScreen.java`, `FuguCardTableScreen.java`, `FuguRouletteScreen.java`, `LoungeNetworking.java` | 画面購読の終了は `removed()` と `onClose()` から冪等に行う。座席はサーバー側状態で管理し、単なる画面閉鎖を退席・返金にしない。切断・ワールド移動の全 3 画面クリアと、受信配列割当て前の上限確認を追加。 |

### 2.3 `P2` 保守性・性能欠陥（1 件・同時解消）

- **`[G8-M43-14]`**:
  1. `BlackjackManager.handlePlayerQuit` の練習チップ/選択チップマップ（または上限付き LRU 整理）および `ChinchiroManager.onPlayerQuit` の `soloCooldownUntil` を解放。
  2. `BilliardTableVisuals` / `CardTableVisuals` / `PokerTableVisuals` / `RouletteTableVisuals` / `BlackjackTableVisuals` の `purgeTaggedEntities` を全ワールド走査から近傍 `world.getNearbyEntities(center, 6.0, 5.0, 6.0, ...)` へ統一。
  3. `LoungeCommand.handleLeave` で `CoinTossManager` / `ChinchiroManager` の保留挑戦キャンセルに対応、`Bukkit.getOfflinePlayer(String)` を `getOfflinePlayerIfCached`＋DB 名前検索へ置換、非同期コールバックへ `plugin.isEnabled()` ガード追加、`FuguLoungePlugin.reloadLoungeConfig` で `LoungeEconomy` の `currencyId` 更新対応。

---

## 2.4 共通の停止・精算・受取契約（最終監査確定）

1. `INTENT → HELD → SETTLEMENT_DECIDED → CAPTURED → PAYOUT_PENDING → SETTLED` を永続記録し、取消側は `RELEASE_PENDING → RELEASED` へ分ける。取得前に対局 ID、プレイヤー UUID、金種、額、相手口座、冪等キー、想定結果を DB で確定してから金融 API を呼ぶ。結果不明は同一キー・同一内容で照会／再試行。確定失敗・拒否・不明・照会サービス停止を区別する。DB 障害・停止で未確定になったら新規受付を止め、起動時は記録主体（オフラインを含む）との照合完了から順に再開する。運用通知は結果と ID 区分だけで、秘密は記録しない。
2. 現行 `CurrencyService.java:136–148` の回収は全額。敗者保持を直接預かり先へ回収し、**同一保持・同一回収操作の確定**後だけ、余剰と勝者への配分を冪等に出す。対局ごとの確定回収額を超える出金は不可。市場と同じ既存口座を使う場合、口座残高を対局の原資の証拠にしない。市場・別卓と同時に処理しても、各対局の配分総額が回収額に一致すること。停止は新規受付を閉じ、復旧用状態を残して終える。確定結果や処理途中の分配に一律返金を適用しない。
3. 現行 `LoungeEconomy.java:283–319` の空一覧は照会不能時にも返る。結果型で「確認済みの空」と「未確認」を分離し、未確認では回収・返金を決めない。復旧が所有権を確定した保持だけを解放する。旧データで帰属不明のものは隔離して確認し、理由名の一致だけで一括解放しない。
4. 家具の購入・設置・回収は、操作 ID に対応する受取権または確定返金を一つ残す。既存郵便 API を使う場合も家具 PDC 付き品が取り出せる契約を先に確認し、対応しない時は確実に記録できる専用受取権へ。受渡し前後の強制停止、満杯、同時購入・設置、回収失敗を扱う。設置は占有予約と数量確認が成立してから反映し、再開時はワールド・所持品・台帳を照合して二重引渡しを防ぐ。
5. 画面購読・未確定ロビー・確定対局を分離。ロビー退席は席を解放し、確定対局では閉画面だけで退出せず、サーバーの切断・ワールド・距離・タイマー方針を適用する。卓／対局／画面世代で通知を照合し、明示退席、棄権、復帰を単一の参加予約で管理する。`LoungeCompanionBridge.java:514–520`、`RouletteCompanionBridge.java:228–233` は現行では購読のみ終了。

---

## 3. ユーザー確定項目（2026-12-13 全 5 件承認確定済み）

以下の 5 項目は 2026-12-13 にユーザー承認により確定ロック済み：

| # | 項目 | いまの値 | **確定値（承認済み）** | 理由・不変条件 |
|---|---|---|---|---|
| 1 | ポーカー ブラインド上昇＆キャッシュアウト（`[G8-M43-06]`） | 固定（初期 10/20）・ゲーム終了用 `cashOut()` のみ | **個人離席キャッシュアウト（`HAND_OVER` で希望者のみ保有チップ比率 `floor(totalMinor * seatChips / remainingTotalChips)` を精算退席、端数 minor は残卓プールへ保持、残 2 人以上で継続・残 1 人で卓終了）＋ 5 ハンドごとに 1.5 倍上昇（上限 200/400）** | 既存 `cashOut()`（全卓終了）と分離し `cashOutSeat(seat)` を新設。コイン持分＋端数残プール＋途中離脱の総和保存（総額＝初期賭け合計）を単体テストで機械証明 |
| 2 | ビリヤード・ダーツ・Speed 手番制限時間（`[G8-M43-08]`） | 制限時間なし（無制限） | **ビリヤード `45 秒/打`（超過ファウル・2 連続で敗北）、ダーツ `30 秒/投`（超過 MISS・2 連続で敗北）、対人 Speed 片側めくり後 `5 秒` 自動めくり＋無操作 `90 秒` 終了** | 賭け試合での放置人質化を封じつつ、通常のエイム操作に十分な余裕を確保するため |
| 3 | ルーレット・BJ 未ベット放置／距離離脱の自動退席（`[G8-M43-09]`） | 自動退席なし（ログアウトまで永久占有） | **未ベット待機中の無操作 `120 秒` またはテーブルから `12m` 以上離脱（別ワールド含む）で自動退席** | 触り逃げによる満席ロック・撤去不能・遠隔コマンド賭博を完全に防ぐため |
| 4 | `/lounge throw`・`/lounge shoot` の座標/角度直指定（`[G8-M43-02]`） | 一般権限・賭け試合でも座標/角度直指定可 | **直指定は `fugu.lounge.admin` かつ非賭けソロ練習限定。一般は引数なし確定＋`8m` 以内必須** | 賭けダーツ/ビリヤードでの確定 T20・精密角度チートを 100% 遮断するため |
| 5 | `/coinflip`・`/blackjack` 重複エイリアス整理（`[G8-M43-12]`） | `FuguLounge` が `coinflip`・`blackjack` エイリアスを持ち `FuguGacha` 主コマンドと衝突 | **`FuguLounge` から `coinflip`・`blackjack` エイリアスを撤去（`/cointoss`, `/ct`, `/toss` および `/lounge blackjack`, `/bj3d` を使用）** | `FuguGacha` とのコマンド乗っ取り衝突を解消し導線を明確化するため |

---

## 4. 実装・検証フェーズと担当編成

- **指揮官（Gemini 4 Neon）**: 設計判断・タスク分解・担当割当・最終受入判断（実装は行わない）。
- **爆速実装係（Muse Ember 1.1-max）**: サブエージェントとして下記 2 段階レーンを実行。
  - **Lane 0A（共通経済・家具・DB・単一参加予約）**: `WagerEscrowCoordinator`、`LoungeEconomy`、`LoungeDatabase`、設置・受取権契約、単一参加予約を先に固定。保護イベント・SQLite 移行・停止順を実装する。安全契約にかかわる境界を独立監査後に公開。
  - **Lane 0B（各ゲーム・コマンド・画面）**: 新契約への配線を担当。`LoungeInstallationManager`、`LoungeCommand`、`LoungeNetworking` 等の共有ファイルは同時編集せずリードを一人にする。`B-237` の同じ 3 画面と `B-235c` 用チャネル登録の統合順を確定し、変更範囲の例外が必要なら先に確認。`B-228b`・`B-231` の未対応まで完了としない。
- **パトロール（agy `gemini-4-neon-xhigh`）**: 実装完了後に Read-Only で独立レビュー・不変条件監査を実施し `docs/audits/2026-12-13-B-228a-patrol.md` を出力（自己検証禁止）。

---

## 5. 完了条件（品質ゲート）

1. **ビルド＆単体テスト 100% PASS**:
   - `./gradlew :fugu-lounge:test :fugu-companion-client:test :fugu-companion-fabric:test --rerun-tasks --no-daemon` が全 PASS（テスト結果を `docs/audits/2026-12-13-B-228a-test-report.md` へ保存）。
   - `group8.md` §(3) の未カバー 8 項目の回帰単体テスト＋Companion 3 画面 `removed()` 契約テストをすべて追加・緑化。
   - `FuguCompanionClient.java` 差分 0・本番 Companion JAR `BOT_HITS=0`。
2. **独立パトロール合格**: `docs/audits/2026-12-13-B-228a-patrol.md` で **`P0=0 / P1=0`**。
3. **隔離検証スロット（`slot-2` / `slot-3`）ライブテスト 2 回連続 PASS**:
   - 予約キュー経由で既存ラウンジ回帰、切断から復帰・確定精算、幾何と家具保護、自動退席を 2 回連続確認（`fuguVia=0` / `fuguErrors=0`）。
4. **耐久・権威境界を独立確認**: 取得前保存の失敗、コールバック未到達、回収済み未分配、分配途中、未確定照会、オフライン、受取権確定前後、DB 障害／停止からの再起動で、二重精算・架空配当・受取消失・所属不明の一括解放がないこと。市場との並行・旧版 SQLite の移行も検査する。
5. **既存 3 画面を実クライアントで確認**: `onClose()` と `removed()` の重複、死亡・別画面・ワールド切替・切断、遅延通知、未確定席の終了と確定席の継続を分離して証跡化。実行側でシナリオ実装が選ばれた根拠を保存し、既定シナリオへのフォールバックを合格扱いしない。

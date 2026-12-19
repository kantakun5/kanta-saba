# ミニオン周り 現状分析・設計メモ（B-302）

作成: 2026-12-20 / 指揮官（分析時点の main: `13a2f10f`）
状態: 静的文書監査・着工保留。現行B-302の静的差分監査案（HEAD c578e62bf6479a41b6d6e9a95cee0a8663d51a0c）。OpenCodeの正式受付は未着。文書だけを修正する。着工、実行、テストスロット起動、配備、外部接続、本番、統合、CLOSEDは承認しない。
追補: [2026-12-20-B-302-implementation-contract-addendum.md](2026-12-20-B-302-implementation-contract-addendum.md)（監査返却・パトロール D・追加ユーザー確認への実装契約回答。未確認条件が解消するまで機能 OFF・着工不可）。

---

## 1. 現行実装の全体像（コード確認済み）

| 領域 | 実装 | 場所 |
|---|---|---|
| ミニオンプラグイン本体 | AxMinions `1.0.20-all`（上流 OSS、H2 `plugins/AxMinions/data.mv.db`） | `distribution/artifacts` / `distribution/configs/axminions/` |
| Fugu 側ブリッジ | `fugu-minion-bridge`（`/minionsell`、定期自動売却、`/menu` インラインパネル） | `fugu-minion-bridge/src/main/java/dev/fugu/minion/` |
| seller 禁止 | `fugu-jobs-bridge` の `AxSellerDenyListener` が `/axminions give ... seller` と配置を拒否 | `fugu-jobs-bridge/.../AxSellerDenyListener.java:18-66` |
| メニュー導線 | `HubCatalog` の `minionsell` エントリ（経済タブ）＋インラインパネル `MinionHubPanelProvider` | `fugu-command-hub/.../HubCatalog.java:427-436`, `MinionHubPanelProvider.java` |
| ガイド | `/kasegi` の仕事ガイドカード 21「ミニオン自動売却で不労所得」1 枚のみ | `fugu-command-hub/.../EarningGuideCatalog.java:279-283` |
| プレイヤー文書 | `/minionsell` の 1 行のみ | `docs/player/17-qol.md:61-63`, `docs/player/02-commands.md:104` |
| ライブ検証 | `minion-autosell.mjs` はオン/オフ・seller 拒否・無人 `run` のみ。**実配置・チェスト接続・実入金は未検証と明記** | `distribution/live-test/scenarios/minion-autosell.mjs:19-24` |

### AxMinions 側の機能（jar 内 `plugin.yml`/`config.yml`/`messages.yml`・minions/*.yml・API を確認）
- コマンドは **管理者用のみ**: `/axminions give|add|reload|convert|stats|reset|extraSlot`（プレイヤー向けコマンドなし）。
- ミニオン 8 種: `collector` / `crafter` / `farmer` / `fisher` / `lumber` / `miner` / `seller` / `slayer`。
- プレイヤー操作は配置したミニオンを右クリックして開く 27 枠チェスト GUI（向き変更・チェスト接続・ツール・アップグレード・統計）。
- 既定 config: `default-minion-limit: 5`、`place-permissions: true`（`axminions.place.<type>` が必要）、`charge.enabled: false`、`hooks.economy: Vault`、`hooks.prices: ShopGUIPlus`（未導入のためログ上はフォールバック）。
- `messages.yml` は上流の英語のまま（`distribution/configs/axminions/` に `messages.yml` シードなし）。

### Fugu 側 `fugu-minion-bridge` の現行仕様
- `/minionsell [on|off|status]`（＋OP 用 `run`）。`minionsell` は `fugu.minion.sell` 既定 true、`run` は `fugu.minion.admin` 既定 op（`plugin.yml:12-24`）。
  - 注: `MinionTexts.usage()`（`MinionTexts.java:78-80`）と `plugin.yml` の usage に `run` が無い軽微な表記ずれ。
- 自動売却: 10 分ごと（`interval-minutes`）、`daily-cap-coins: 0`＝上限なし、既定 OFF（`config.yml`）。
- 対象: **seller 以外の全ミニオン**のリンクチェスト。稼働中/停止中・ツール有無・警告・チャージは**見ていない**（`MinionBatchRunner.java:1129-1157`）。同一チェストは 1 バッチ 1 回。
- 売却対象/保護: Oracle 価格がある物のみ。バッグ・ガチャ・極端ポーション・中身入り容器・ミニオンヘッド・呪い・レイド/料理/ボスライフ PDC・装備保護ポリシー・取引購入印などはスキップ（`MinionStackRules.java`）。
- 会計: 台帳 `postSourceRewardAsync`（`minion_sell`）でオーナーへ入金。ジャーナル v2・ディスク保存証明・Core 照会・取引ログ・`owners.txt` の多段検証あり（B-238 で強化済み、`MinionBatchRunner.java`）。
- 通知: バッチで売れたときオーナーがオンラインなら 1 行、`/minionsell on|off` 時に警告 1 行。
- `/menu` インラインパネル: 状態・本日の売却額・日次上限・残り・買取レート・実行間隔、ON/OFF ボタン、OP には「今すぐ実行」確認付き（`MinionHubPanelProvider.java:243-367`）。

---

## 2. 発見した課題（ギャップ・不具合候補）

### P1. ミニオンのアップグレード代金が実質徴収されていない【重大・経済】
- AxMinions のアップグレードは `EconomyIntegration.getBalance` → `EconomyIntegration.takeBalance` を呼ぶ（`MinionInventoryListener` バイトコード確認）。
- `hooks.economy: Vault` のため `VaultIntegration.takeBalance` → Vault `withdrawPlayer` を呼ぶが、FuguCore の Vault プロバイダは **同期書込を常に FAILURE で拒否**する設計（`FuguVaultEconomy.java:163-201,296-299`、D-017）。
- `VaultIntegration.takeBalance` は `EconomyResponse` を**捨てて**戻り、`MinionInventoryListener` は結果を確認せずレベルアップへ進む。
- 結果: 残高が要件以上に見えれば、**1,000〜5,000,000 ふぐコインの要件が 1 円も引かれずに Lv10 まで上げられる**（コード上確定・実機未検証）。
- 併せて: `upgrade` の `money` 要件・`charge.price`（無効化中）も同じ Vault 経路。

### P2. 入手導線が皆無
- プレイヤーがミニオンを入手する手段が無い（`/axminions give` は管理者専用）。ショップ・クラフト・クエスト・初期配布・メニュー購入のいずれも未実装。
- `place-permissions: true` の `axminions.place.<type>` をプレイヤーへ付与する仕組みも Fugu 側に無い（LuckPerms 実設定は未確認。付与されていなければ配置自体不可）。

### P3. ガイド・案内・日本語化の不足
- `/kasegi` カード 1 枚とプレイヤー文書 1 行のみ。入手方法・必要ツール・チェスト接続（スニーク操作）・アップグレード・警告の見方・上限 5 体・自動売却の注意（自分で入れた物も売れる）が説明されていない。
- AxMinions の `messages.yml` と警告ホログラムは英語のまま。GUI も上流既定の 27 枠チェスト。

### P4. ミニオン管理 UI が `/minionsell` パネルだけ
- 現状の `/menu` インライン `minionsell` は「自動売却の ON/OFF・売却額・上限」のみ。
- 自分のミニオン一覧（種類・レベル・座標/ワールド・ツール・リンクチェスト有無・稼働/警告・アクション数）を見る UI、Companion ネイティブ画面、アップグレード画面は無い。

### P5. 自動売却の仕様面の検討余地（数値は要確認）
- 稼働条件を見ない: ツール切れ・チェスト未接続・チャンク未ロード以外でも、リンクチェストに売却可能物があれば売る。
- 既定上限なし（`daily-cap-coins: 0`）・間隔 10 分・ON/OFF はプレイヤー単位のみ（ミニオン単位/チェスト単位の制御なし）。
- 所有者オンライン時のみの 1 行通知（オフライン時は次回オンライン時の通知なし？ 要確認）。

### P6. seller ミニオンは禁止のまま（既存制約）
- `AxSellerDenyListener` により give/place を拒否。`FuguMinionBridge` 側も `seller` をスキップし、別方式（リンクチェスト自動売却）で代替。この制約を維持するかは要確認。

### P7. 実機検証シナリオの穴
- `minion-autosell.mjs` は「配置ミニオン・リンクチェスト・実入金」を対象外と明記。今回の改修では実配置〜売却〜入金（およびアップグレード徴収）のライブ検証を追加すべき。

### P8. 生活職/Jobs との報酬連携なし
- ミニオン作業はアイテムを生むだけ（Jobs 二重付与防止は S5-4 の意図的仕様）。生活職 XP 等を付けるかは設計判断（数値・経済影響の確認必須）。

---

## 3. 改修パッケージ案（履歴・現行要件ではない）

- **A. アップグレード会計の修正（必須候補）**
  - 例: ①Fugu 独自のアップグレード導線（コマンド/Companion UI）で Core 台帳の非同期決済→成功後に `minion.setLevel`、AxMinions 純正の金銭アップグレードは無効化 or 要件 0 化、②AxMinions `Integrations.register` で独自 `EconomyIntegration` を差し込み、確実な徴収経路を用意（同期 API の制約上、残高確認後の非同期徴収は二重取得/不整合リスクがあり要設計）。
  - どちらの方式にするか・金額（現行 AxMinions の 1,000 → 5,000,000 を維持するか）を確認したい。
- **B. 入手導線**
  - 例: ショップ販売（価格・在庫・上限）、初期/進行報酬、クラフト、`/menu` からの購入、管理者 `/axminions give` の権限整備。
  - 価格・種類・上限は要ユーザー決定。
- **C. 導線・ガイド・日本語化**
  - `/kasegi`・`/menu` の説明拡充、プレイヤーガイド追記、AxMinions `messages.yml` 日本語シード配備、`/minions` ヘルプ（または既存 `/minionsell` 拡張）、`place-permissions` の権限設計。
- **D. ミニオン管理 UI（Companion / `/menu`）**
  - 自分のミニオン一覧・状態・リンクチェスト・稼働状況、自動売却の ON/OFF、可能ならアップグレード実行・入手導線。
  - 規模が大きいので B/C と分割も可。
- **E. 自動売却の調整**
  - 既定上限（現行 0＝なし）、実行間隔（現行 10 分）、稼働条件、通知、対象/exclude の見直し。数値は要確認。
- **F. 生活職・経済連携**
  - ミニオン作業への生活職 XP/依頼進捗、あるいは対象外維持。
- **G. 検証強化**
  - 実配置→リンク→売却→台帳入金、アップグレード徴収のライブシナリオ追加。

---

## 4. ロックすべき既存契約（改修でも維持・変更時は明記）
- seller 禁止（`AxSellerDenyListener`）は変更指示があるまで維持。
- 自動売却の保護ルール（`MinionStackRules`：バッグ/ガチャ/極端ポーション/中身入り容器/ボスライフ/料理/レイド/呪い/装備保護）は弱めない。
- 台帳支給は `postSourceRewardAsync`（`minion_sell`）の冪等契約・ジャーナル v2 の保存証明・墓石を維持。
- 本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・人 OP 名は不接触。
- UI を作る場合は `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`（`/menu` 準拠・非ネオン・`McUiPalette`/`McGuiChrome`）に従う。

---

## 5. 未確認事項（実装前に確認）
- 一般プレイヤーの必要権限は別途承認された隔離合成設定・実効権限で確認。現物の本番DBは読まない。
- クリック取消を安全根拠にしない。Ax純正の更新を止められることの実測・統合は別承認。
- AxMinions `messages.yml` の置き換え耐性（起動時に再展開するか）。
- 現行の実機挙動は未検証。別承認のない起動・再現・実操作を行わない。

---

## 6. 進行の記録（静的監査と実行承認は別）
1. ~~ユーザーへスコープ・数値・優先度を質問~~ → §7 のとおり確定。
2. 回答を反映して `docs/batches/B-302-MINION-OVERHAUL.md` 計画書を作成。
3. 計画の静的判定と着工・隔離検証・統合の承認を分ける。
4. 未確認の安全境界が片付くまでは機能を有効化しない。

---

## 7. 提出側の仕様記録（現行候補・実行承認ではない）

| 項目 | 確定した仕様 |
|---|---|
| 改修スコープ | **A〜G すべて**（A アップグレード会計 / B 入手導線 / C ガイド・日本語化 / D 管理UI / E 自動売却調整 / F 生活職XP連携 / G 実機検証） |
| A 支払い | **Core台帳で確実に徴収**。現行 AxMinions 金額を維持（Lv2〜10で 1,000 / 3,000 / 10,000 / 20,000 / 50,000 / 150,000 / 500,000 / 1,000,000 / 5,000,000、計 6,734,000 ふぐコイン）＋アクション数要件（累計 `getActionAmount`） |
| B 入手ルール | **全職コンプリート型**: 生活職 7 職すべてが Lv10 に到達で 1 体、全職 Lv20 で 1 体…全職 Lv100 で 1 体（最大 10 体/人）。`min(7職レベル) / 10` の切り捨てで達成数 |
| B 種類 | **受取時に 7 種から選ぶ**: Miner / Lumberjack / Farmer / Fisher / Crafter / Collector / Slayer（seller は対象外） |
| B 受取 | /menuから手動で選択。未付与が確定した場合は未消費、結果不明は権利を保留 |
| C 配置権限 | 一般プレイヤーの配置を開く案。配置済み上限5は維持する案で、所持や生涯受取上限とは別。実効上限を確認するまで開放しない |
| D UI | 対応Companionの既存 /menu インラインを利用。バニラ側は既存状態表示のみ。詳細は§8D |
| E 自動売却 | **5 分ごと・全非 seller ミニオン**（稼働状態は現行どおり不問）・**日次上限なし維持** |
| F 生活職XP | 5分ごとにアクション増分を観測。売却成功や自動売却ON/OFFと独立。対応職・1回=1 base XP・500/人/日、メイン+20%/サブ50%、Collectorなしを維持 |
| G 検証 | 実機検証シナリオ追加（実配置・チェスト接続・実入金・アップグレード徴収・マイルストーン受取）。スクリーンショット等の証拠を `docs/audits/` に保存 |

## 8. 実装設計の要点（計画書 B-302 に反映）

### A. アップグレード徴収
- AxMinions の `MinionInventoryListener.onInventoryClickEvent` は `event.isCancelled()` を確認せず処理することをバイトコードで確認 → クリック横取り（cancel）では阻止できない。
- ネイティブ更新の停止案は計画§3Aを参照。GUI非表示やno-op口座だけで全経路を止めたと主張しない。制御を証明できなければ課金・本番導入を停止。
- アップグレードは配置ごとに再利用不能な個体ID・設置世代と所有者、from/to、費用と通貨、取引キーを不変の意図として送出前に耐久保存。Core確定結果を同一操作に結び付ける。適用直前に同じ個体・世代と要件、現行レベルを主スレッドで再確認し、適用を証明できる手続がなければ徴収も適用も開始しない。AxMinionsの同一操作に対する永続読戻し、または同等の耐久証拠で確定するまで権利と意図を保持。高いレベル、同じ座標、インメモリ値、一般的なNOT_FOUNDだけでは確定としない。不明は再受付・再課金・変更・自動返金・記録削除なし。

### B. マイルストーン報酬
- 達成数は7職の有効なプロフィールから計算。不在・取得失敗は0や失効ではなく未確認表示。既存の受取権は保持し、新規付与は停止。
- 達成段階・所有者・選択した種類・引渡し操作IDを一意な受取権として、生成や引渡しの前に耐久保存。引渡し前拒否の根拠と、引渡し中・結果不明を区別する。インベントリの空き確認は予約ではないため確定直前に再確認。本人限定の永続受取権は発行・保持の証拠であって受領の証拠ではない。同一操作で本人が品物を受領し耐久的に確認できたときだけ受取済みを確定。確認手段を実装仕様として示せるまでは新規引渡しをOFFにする。未付与が証明できた場合だけ権利を戻し、結果不明なら権利・種類を保持し再付与も消費もしない。受取数だけの先行加算・巻き戻しでは代替しない。
- 最大 10 体/人（配置上限 5 体は AxMinions 側）。

### E. 間隔
- `FuguMinionBridge` の既定・同梱 config を `interval-minutes: 5` に変更（既存サーバーの config は運用で 5 に更新する旨を明記）。対象条件は現行どおり（非 seller 全ミニオン）。`/minionsell run`（OP）は即時実行として維持。

### F. 生活職XP
- `fugu-life` に外部ソース `fugu_minions` の親仕様（例: `("minion","action",3)`）と専用アクションキー（`minion_action_miner` / `_lumber` / `_farmer` / `_fisher` / `_crafter` / `_slayer`）を追加。価格: `unitBaseXp=1, unitBaseMinor=0, maxCount=500, branches={JOB_XP} のみ`（コイン・クエスト進捗・ルーンXPは付与しない）。`RegisteredSourceRegistry` へ登録。
- ミニオンの個体ID・設置世代・所有者・職・連続アクション区間・帰属日で操作を固定する。置換や所有者変更など連続性が不明なら基準のみ保存。東京02:00で増分の帰属日を判定できない区間は推測で当日付与しない。送出前に同一所有者・日で耐久的に上限を予約し、予約・履歴・活性接続を同じ直列境界で管理。操作IDと内容を保ち、成功や同一結果を記録できたときだけ確定し、不明は水位を進めず予約を保持。失敗を未付与と推定して別名で再送しない。
- 割当・帰属日・上限・固定操作の成功を同一候補の証跡で確認。状態ファイルの原子的置換単独でLife側との原子性を主張しない。

### C. ガイド・日本語化
- `HubCatalog` の `minionsell` 表示文言と `EarningGuideCatalog` のミニオンカードを最新仕様へ更新（必要ならカード追加、テスト更新）。
- `docs/player/17-qol.md` / `02-commands.md` に入手（全職Lv10/20/…/100）・受取・配置・ツール・チェスト接続・自動売却（5分）・アップグレード（/menu）・XP連携・注意（自分で入れた物も売れる）を追記。
- 日本語メッセージとAx設定は既存調整を保全して承認済みの差分だけ適用。原本・元不在・世代と復元を確認。段階スクリプトの全面置換をそのまま流用しない。

### D. パネル
- 選択は表示行の番号ではなく、表示時に固定した所有者・接続/パネル世代・不変の個体ID・設置世代に結び付ける。一覧変動・再接続・別画面・権限失効なら選択や確認を破棄し、副作用なし。受取/アップグレードの最終実行は現在の操作権・対象・要件・再実行抑止を確認。既存アクション/配線は維持し、新規アクションが既存パネルの操作可能領域に収まることを隔離検証まで未確認とする。 一度限りの確認を、所有者・接続・画面世代・固定個体・元/先Lv・表示価格または受取対象段階/種類へ結び付ける。古いクリックを次の段階や別個体に読み替えない。照合できなければ操作OFF。
- 本人決定（05:50 JST）：受取・育成は対応Companionを使い、かつ既存の売却権限 fugu.minion.sell が有効なプレイヤーに限定。既存の所有者・資格・接続検証も維持。バニラ /menu は既存の状態表示のみ。非対応や権限なしは理由と必要条件を案内し、取得済み・未取得の権利を消さない。売却運用・管理者権限・既存コマンドを広げない。
### G. 検証
- 単体テスト（`fugu-minion-bridge` / `fugu-life` / `fugu-command-hub`）＋既存回帰。
- 実機検証は別承認後に合成データ・隔離先だけ。各2回は候補/実効設定/ロード実体の一致、表示と耐久台帳の別証拠、復元の証跡を含める。未実施/未確認はPASSに含めない。

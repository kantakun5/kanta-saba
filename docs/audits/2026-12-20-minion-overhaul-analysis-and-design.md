# ミニオン周り 現状分析・設計メモ（B-300 候補）

作成: 2026-12-20 / 指揮官（分析時点の main: `13a2f10f`）
状態: 設計メモ（ユーザー要件確認前・計画書/監査提出前・実装未着手）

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

## 3. 改修パッケージ案（ユーザー選択用）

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
- LuckPerms で `axminions.place.*`・`fugu.minion.sell` が一般プレイヤーに付与されているか（検証スロットの実 DB を確認）。
- AxMinions のアップグレード UI クリックをキャンセルして Fugu 側で代替処理できるか（リスナー優先度・キャンセル扱いの実装確認）。
- AxMinions `messages.yml` の置き換え耐性（起動時に再展開するか）。
- 実機での P1 再現（余力があれば検証スロットで確認）。

---

## 6. 次の一手（更新: 2026-12-20 ユーザー回答反映済み）
1. ~~ユーザーへスコープ・数値・優先度を質問~~ → §7 のとおり確定。
2. 回答を反映して `docs/batches/B-300-MINION-OVERHAUL.md` 計画書を作成。
3. 最終監査官（Dot 監査）へ計画書＋本設計メモを提出し、GO（P0/P1=0）まで実装しない。
4. GO 後、Muse Ember 実装係へ分割委譲 → 単体テスト → 独立パトロール4体 → ライブ/実クライアント検証（証跡保存）→ 完了報告。

---

## 7. ユーザー確定仕様（2026-12-20 質問ツール回答）

| 項目 | 確定した仕様 |
|---|---|
| 改修スコープ | **A〜G すべて**（A アップグレード会計 / B 入手導線 / C ガイド・日本語化 / D 管理UI / E 自動売却調整 / F 生活職XP連携 / G 実機検証） |
| A 支払い | **Core台帳で確実に徴収**。現行 AxMinions 金額を維持（Lv2〜10で 1,000 / 3,000 / 10,000 / 20,000 / 50,000 / 150,000 / 500,000 / 1,000,000 / 5,000,000、計 6,734,000 ふぐコイン）＋アクション数要件（累計 `getActionAmount`） |
| B 入手ルール | **全職コンプリート型**: 生活職 7 職すべてが Lv10 に到達で 1 体、全職 Lv20 で 1 体…全職 Lv100 で 1 体（最大 10 体/人）。`min(7職レベル) / 10` の切り捨てで達成数 |
| B 種類 | **受取時に 7 種から選ぶ**: Miner / Lumberjack / Farmer / Fisher / Crafter / Collector / Slayer（seller は対象外） |
| B 受取 | **`/menu` ミニオン管理パネルから手動受取**（受取待ち表示＋ボタン）。インベントリ満杯時は受取不可・保留（アイテム未付与・消費なし） |
| C 配置権限 | `place-permissions: false` にして **誰でも配置可**（所持上限は AxMinions 既定 5 体のまま） |
| D UI | **`/menu` インラインパネル拡張**（既存 `minionsell` をミニオン管理へ拡張。一覧・状態・ON/OFF・受取・アップグレード・OP実行） |
| E 自動売却 | **5 分ごと・全非 seller ミニオン**（稼働状態は現行どおり不問）・**日次上限なし維持** |
| F 生活職XP | **アクション比例＋日次上限**: 対応職（Miner→採掘師、Lumber/Farmer→農林料理師、Fisher→漁師、Crafter→鍛冶職人、Slayer→探検家。Collector は対応職なし＝XPなし）、売却バッチ時のアクション増分 1 回 = 1 XP、**1 日上限 500 XP/人**、既存のメイン +20% / サブ 50% ルールを適用 |
| G 検証 | 実機検証シナリオ追加（実配置・チェスト接続・実入金・アップグレード徴収・マイルストーン受取）。スクリーンショット等の証拠を `docs/audits/` に保存 |

## 8. 実装設計の要点（計画書 B-300 に反映）

### A. アップグレード徴収
- AxMinions の `MinionInventoryListener.onInventoryClickEvent` は `event.isCancelled()` を確認せず処理することをバイトコードで確認 → クリック横取り（cancel）では阻止できない。
- 代替: (1) AxMinions GUI から `gui.items.upgrade` 定義を除去してアップグレード項目を表示させない（`distribution/configs/axminions/config.yml`。起動時に自動復元されないことを実機確認）、(2) 防衛線として FuguMinionBridge が AxMinions API `getIntegrations().register(...)` で **fail-closed の独自 `EconomyIntegration`**（`getBalance`→0、`giveBalance`/`takeBalance`→no-op）を登録し、AxMinions 純正の金銭アップグレードを常に不成立にする（seller は禁止済み・charge は無効のため副作用なし）。
- Fugu 側アップグレード: `/menu` パネルから実行。要件は AxMinions と同一（`minion.getType().getDouble("requirements.money", nextLevel)` / `"requirements.actions"`、`getActionAmount()` 判定、`hasReachedMaxLevel`）。Core `CurrencyService.postSinkChargeAsync`（冪等キー `minion-upgrade-<uuid>`、理由 `minion_upgrade`）で非同期徴収し、**COMMITTED 確認後のみ** `minion.setLevel(nextLevel)`。不明時は `lookupSinkChargeAsync` で照合。課金先行の永続ジャーナル（`upgrades/`）＋起動時復旧＋同一ミニオンの in-flight ロックで二重課金・二重適用・支払い済み未適用を防ぐ。失敗・残高不足はレベル変更なし。

### B. マイルストーン報酬
- 達成数 = `floor(min(7職レベル)/10)`（0..10）。`LifeSkillService.getProfile` から取得（未接続は 0／案内表示）。
- 受取済み数（0..10）を `milestone-claims.txt` に原子的保存。受取は「残高再計算 → 7種のいずれか（seller 拒否）→ インベントリ空き確認 → 受取数+1 永続化 → AxMinions API `MinionTypes.valueOf(type).getItem(...)` でアイテム生成し付与」。空き不足・保存失敗・生成失敗は付与せずロールバック。二重受取なし。
- 最大 10 体/人（配置上限 5 体は AxMinions 側）。

### E. 間隔
- `FuguMinionBridge` の既定・同梱 config を `interval-minutes: 5` に変更（既存サーバーの config は運用で 5 に更新する旨を明記）。対象条件は現行どおり（非 seller 全ミニオン）。`/minionsell run`（OP）は即時実行として維持。

### F. 生活職XP
- `fugu-life` に外部ソース `fugu_minions` の親仕様（例: `("minion","action",3)`）と専用アクションキー（`minion_action_miner` / `_lumber` / `_farmer` / `_fisher` / `_crafter` / `_slayer`）を追加。価格: `unitBaseXp=1, unitBaseMinor=0, maxCount=500, branches={JOB_XP} のみ`（コイン・クエスト進捗・ルーンXPは付与しない）。`RegisteredSourceRegistry` へ登録。
- FuguMinionBridge の 5 分定期処理で各ミニオンの `getActionAmount()` の前回値との差分を計算し、対応職へ `LifeSkillService.recordActivity` を非同期記録（初回観測は基準保存のみ・遡及なし・自動売却 ON/OFF と独立）。1 日上限 500 base XP/人（`MinionDay` の東京 02:00 区切り）を超える分は切り捨て（翌日繰越なし）。冪等性は `(minionKey, fromAction, toAction)` から決定的に作る operationId/parentId と LifeActivityService の重複検出で担保。メイン/サブ倍率は既存 `LifeActivityService` が自動適用。
- 状態ファイル（前回アクション値・当日付与数）は原子的保存。破損時は付与せずログ（fail-closed）。

### C. ガイド・日本語化
- `HubCatalog` の `minionsell` 表示文言と `EarningGuideCatalog` のミニオンカードを最新仕様へ更新（必要ならカード追加、テスト更新）。
- `docs/player/17-qol.md` / `02-commands.md` に入手（全職Lv10/20/…/100）・受取・配置・ツール・チェスト接続・自動売却（5分）・アップグレード（/menu）・XP連携・注意（自分で入れた物も売れる）を追記。
- `distribution/configs/axminions/messages.yml` の日本語版を追加し stage で配置。`config.yml` は `place-permissions: false`・`gui.items.upgrade` 除去。stage スクリプト/運用ドキュメント（`docs/ops/S5-4-AXMINIONS.md` 等）を更新。

### D. パネル
- `HubPanelView` の上限（metrics 4 / sections 6 / rows 24 / actions 8 / input 1、actionId は `[a-z0-9_]{1,32}`、行 actionId は HubMenuScreen でクリック可能）内で、メトリクス（自動売却 ON/OFF・受取待ち数・本日の売却額・日次上限）、セクション（設定と状況／自分のミニオン一覧＋選択行／選択中ミニオンの詳細とアップグレード要件／生活職マイルストーン状況／受取 7 種の選択行）、アクション（既存 toggle_on/off・OP run_now/confirm_run/cancel_run 互換＋upgrade_selected・claim_* は行 actionId を使用）で構成。既存テスト互換と新テストを両立。

### G. 検証
- 単体テスト（`fugu-minion-bridge` / `fugu-life` / `fugu-command-hub`）＋既存回帰。
- ライブ 2-Bot シナリオ（`distribution/live-test/scenarios/`）と実クライアント OpenGL シナリオ（`fugu-companion-fabric/src/clientBot`）で、配置・ツール・チェスト接続・自動売却入金・アップグレード徴収・マイルストーン受取・`/menu` パネル表示を検証し、各 2 回連続 PASS＋スクリーンショット証跡を保存（未実施項目は未検証と明記）。

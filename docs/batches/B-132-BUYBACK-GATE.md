# B-132 BUYBACK GATE — EC-01 / EC-02

状態: **CLOSED（2026-11-14）。実装・単体 54 件 PASS・同一 build 実機 8/8 × 2 回 PASS（承認は 4 Material のみ。独立検証済み）。未コミット。**  
親: 統合監査 `08-selected-critical-fix-plan.md` の Batch B（`C:\Users\12100f\.opencode\plan\fugu-total-audit-2026-11-14\`）  
対象モジュール: `fugu-server-shop`、`fugu-villager-bridge`（闇市）。共通化で `fugu-core-api` / `fugu-core-paper` を触る場合は事前に総監督へ報告。  
関連: [B-131](B-131-ENCHANT-SAFETY.md) / [B-133](B-133-RAID-SAFETY-GATE.md)

---

## 1. ゴール

1. サーバーショップと闇市の**買取可否を1つのポリシー**で判定し、EC-01 の「無制限の通貨鋳造」経路を閉じる。
2. 同じ品が **GUI とコマンド**で同じ可否になる。サーバーショップと闇市でも同じ可否になる。
3. 判定は**アイテムを渡す前・コインを鋳造する前**に行う。拒否時はアイテムを手元に残す。
4. ポリシー未設定・不正・空のときは**買取しない**（fail-closed）。
5. 単体テストとライブシナリオを**同一ビルドで2回連続PASS**。
6. EC-02（日次上限）は**今回実装しない**。残存リスクとして記録する。

## 2. 非ゴール

- **価格CSVの変更**（`distribution/prices/oracle-base.csv`、`generate-oracle-prices.py`）。
- **B-102 の価格再設計**（既定10.0の廃止、エンチャント本の内容価格化、CSV再生成、`resetToTable`）。
- **EC-02 の日次上限**。上限値、DB migration、日次カウンタ、ミニオン共通カウンタを**追加しない**（ユーザーが「今回は上限なし」を選択）。
- **固定トレーダー7人のテーマ別 `buyback` の変更**（武器屋・防具屋・食料品・薬屋・鉱石商・魔術師・建築士）。既存のテーマ制限を維持する。
- **ミニオンの自動売却**（`daily-cap-coins`）の変更。
- 新店・新通貨・税体系、看板店、オークション、トレード。
- デザイン（見た目・GUI配置・色・文言・サイト・素材）。新しいプレイヤー向け文言は仮文で実装し、結果欄に「文言: デザイン待ち」と一覧を書く。
- 本番配備、B-092、stage、秘密、実DB。
- EC-03 以降、RQ / MD / CT / PC / CB の他ID。

## 3. ロックした判断

### 3.1 ユーザー決定（変更禁止）

| # | 判断 | 内容 |
|---|---|---|
| L-1 | 対象範囲 | **サーバーショップと闇市のみ**。固定トレーダー7人・ミニオン・看板店は今回変えない。 |
| L-2 | 一貫性 | サーバーショップと闇市は**同じ候補ポリシー**を使う。GUI とコマンドで同じ判定。 |
| L-3 | 承認手順 | 実装担当が **denylist / allowlist の候補表**を作り、**ユーザー承認後に実装**。 |
| L-4 | 公開仕様 | **未承認のリストで公開仕様を変えない**。承認前は分析と表の作成だけ。 |
| L-5 | EC-02 | **日次上限は今回実装しない**。上限値・DB migration・ミニオン共通カウンタを勝手に追加しない。EC-02 は残存リスクとして記録する。 |
| L-6 | 検証環境 | 危険検証は新規の使い捨て環境。実DB・`playerdata`・`bags.yml` をコピー・再利用しない。既存検証サーバーを使わない。 |

### 3.2 この計画でロックした技術判断（ユーザー決定ではない）

| # | 判断 | 理由 |
|---|---|---|
| T-1 | 判定は「アイテム受取 → 支払い」より前。拒否時はインベントリを変えない | アイテム消失と通貨鋳造の両方を防ぐ。 |
| T-2 | 売却価格は変えない（Oracle × 80% のまま） | 直すのは「売れる品の集合」であり、価格ではない。 |
| T-3 | 既存の拒否（売値<1、ポーション、中身入りコンテナ、バッグ）を維持する | 既存仕様を弱めない。 |
| T-4 | 闇市の `buyback-all: true` でも denylist を優先する | 闇市だけの例外を作らない。 |
| T-5 | 判定失敗・設定不正は売却拒否、ログに理由を残す | fail-open を作らない。 |
| T-6 | EC-02 の「上限なし」は現状の仕様として明記し、コードで黙って作らない | ユーザー決定の範囲を超えない。 |

## 4. ロック解除が必要なユーザー承認

| ゲート | 承認するもの | 承認前にやってよいこと | 承認前にやってはいけないこと |
|---|---|---|---|
| **G1（必須）** | 買取ポリシーの**候補表**（denylist か allowlist か、対象アイテム、除外理由、既知の増殖経路、影響） | 売却経路の棚卸し、Oracle価格の照合、増殖経路の分析、表の作成、単体テストの設計 | リストを `config.yml` に書く、判定コードを有効化する、公開仕様を変える |
| G2（都度） | 新しいプレイヤー向け文言（拒否メッセージ） | 仮文で実装 | 文言表・デザインの変更 |
| G3（都度） | Core（`fugu-core-api` / `fugu-core-paper`）へ共通クラスを置くこと | 2案の比較・提示 | 総監督の了解なしの Core 変更 |

**G1 の候補表に載せる列（必須）**: Material / 日本語名 / 現在の売却可否 / Oracle価格 / 既知の増殖・循環 / 推奨（deny / allow / 保留）/ 理由 / GUI・コマンド・闇市での期待結果。1,434件をそのまま並べず、**危険な品と境界例を先に**出す。

## 5. 正確な対象IDと成立条件

| ID | 重要度 | 正確な成立条件（要約） | 今回の扱い | 受入 |
|---|---|---|---|---|
| **EC-01** | P1（経済P0相当） | サーバーショップの SELL または `/shop sell` で、Oracle価格のあるアイテムを売る。価格CSVの category/manual 暫定値が有効。**本番DBは未シードのため現時点の本番では成立せず、B-092以降に成立**。検証環境では成立。 | 買取ポリシーで閉じる | VP-07 |
| **EC-02** | P1（EC-01の増幅器） | サーバーショップ・固定トレーダー・ミニオンのいずれかで売る。日次コイン上限がないことは従来の意図的な仕様。 | **今回実装しない**（L-5）。残存リスクとして記録 | 対象外 |

**監査で確認済みの危険例（事実。候補表の材料）**:
- 雪ブロック → 雪玉の循環で約13倍。
- エンチャント本が20〜100倍。
- 葉 / 草 / 花 / 雪玉が無制限に売れる。
- これらは「価格が高い」のではなく「売却可否のゲートがない」ことが原因。

**重要な前提**: 価格CSVを直しても `INSERT OR IGNORE` のため既存DBの価格は変わらない。今回は CSV を触らない。`resetToTable` も使わない。

## 6. 対象モジュール / ファイル候補

### 6.1 サーバーショップ（`fugu-server-shop`）

| ファイル | 触る内容 |
|---|---|
| `src/main/java/dev/fugu/servershop/ShopBuyback.java` | 買取可否の入口。ポリシー判定をここへ集約する候補 |
| `src/main/java/dev/fugu/servershop/ShopPurchaseService.java` | 売却処理。判定・アイテム受取・`postSourceRewardAsync` の順序 |
| `src/main/java/dev/fugu/servershop/ShopGuiListener.java` | GUI 売却の判定 |
| `src/main/java/dev/fugu/servershop/ShopCommand.java` | `/shop sell` の判定 |
| `src/main/resources/config.yml` | `buyback` の denylist / allowlist（**G1承認後のみ**） |
| `src/main/java/dev/fugu/servershop/ShopPricing.java` | **読むだけ**（価格は変えない） |
| `src/test/java/dev/fugu/servershop/ShopBuybackTest.java` | 既存テスト。ポリシーの単体を追加 |

### 6.2 闇市（`fugu-villager-bridge`）

| ファイル | 触る内容 |
|---|---|
| `src/main/java/dev/fugu/villager/TraderSellService.java` | 売却処理。`buybackAll` でも共通ポリシーを先に通す |
| `src/main/java/dev/fugu/villager/TraderBuyback.java` | 買取品目の評価。闇市の全アイテム経路 |
| `src/main/java/dev/fugu/villager/VillagerTradeGui.java` | 売却タブの表示（**表示は既存の作りを維持**。新規デザインをしない） |
| `src/main/resources/config.yml` | 共通ポリシーの写し（採用案による。**G1承認後のみ**） |
| `src/main/resources/traders.yml` | **読むだけ**。テーマ別 `buyback` と `blackmarket: buyback-all` を変えない |
| `src/test/java/dev/fugu/villager/` | ポリシーの単体を追加 |

### 6.3 共通化の候補（実装案。G3が必要）

1. **各プラグインの config に同じリストを持ち、単体とライブで一致を固定**（Coreを触らない。更新漏れリスクはライブVPで検出）。
2. `fugu-core-api` に純粋な `BuybackPolicy` クラスを置き、両プラグインが参照（一貫性は高いが Core 変更。G3）。
3. サーバーショップのポリシーを API で公開し、闇市が参照（依存が増える）。

**推奨**: まず 1。Core 変更が必要になった時点で止めて総監督に報告し、G3 を取る。

## 7. 実施順

```
B-132-0 読み取り棚卸し（コード変更なし）
  ├ サーバーショップの売却経路（GUI / コマンド）を列挙
  ├ 闇市の buyback-all 経路と、固定トレーダー7人のテーマ制限を確認
  ├ 既存の拒否（売値<1、ポーション、コンテナ、バッグ）を列挙
  ├ 危険品・境界例の候補表（denylist / allowlist）を作成
  ├ 価格CSVとOracleの照合（変更しない）
  └ 「日次上限は今回なし」を明記
        ↓
G1 ユーザー承認（候補表）
        ↓
B-132-A ポリシー本体（純粋クラス＋単体）
        ↓
B-132-B サーバーショップ GUI / コマンドへ適用
        ↓
B-132-C 闇市へ適用（buyback-all でも denylist 優先）
        ↓
単体 → ビルド → 使い捨て環境でライブ（2回連続）
```

**並列**: B-131（`fugu-enchant-bridge`）と B-133（`fugu-raid`）とはモジュールが重ならないため並列可。ただし**ステージ・ライブ・コミットは逐次**。Core を触る場合は B の Core 部分だけ直列化し、A/C のライブ前にレビューする。

## 8. テスト

### 8.1 単体

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-server-shop:test :fugu-server-shop:build :fugu-villager-bridge:test :fugu-villager-bridge:build --no-daemon
```

必須ケース:

| 対象 | ケース |
|---|---|
| ポリシー | allow / deny / 未設定 / 空 / 不正値 / 大文字小文字 / Material 名の揺れ |
| サーバーショップ | GUI と `/shop sell` が同じ結果、拒否時にアイテムが減らない、コインが増えない、売値<1・ポーション・コンテナ・バッグの既存拒否 |
| 闇市 | `buyback-all: true` でも denylist が優先、テーマ別7人の制限が不変、拒否時にアイテムが減らない |
| 一貫性 | 同じ Material が両方で同じ可否（サンプルセット） |
| ログ | 拒否理由が取引ログ/サーバーログに残る |

### 8.2 ライブ（新規シナリオ、2回連続PASS）

シナリオ名: `buyback-policy`

| # | 確認 |
|---|---|
| 1 | 危険品（承認済みの代表例）が GUI で売れない |
| 2 | 同じ品が `/shop sell` でも売れない |
| 3 | 同じ品が闇市でも売れない |
| 4 | 許可品は GUI・コマンド・闇市のすべてで売れる |
| 5 | 拒否時にアイテムが手元に残り、コインが増えない |
| 6 | 固定トレーダー7人のテーマ別 buyback が従来どおり |
| 7 | 取引ログに拒否/許可が残る |
| 8 | 10分の連続売却でコイン供給が承認済みの範囲に収まる |

証拠は `distribution/spikes/evidence/live-test/` に、jar SHA256・起動ログ・2回の結果・失敗を含めて残す。**実装者が自分のPASSを確定しない**。

## 9. 環境と禁止事項

- **新規の使い捨て環境**（新しいフォルダ・ポート・ワールド/DB）。既存検証サーバーを使わない。
- 実DB、`playerdata`、`bags.yml` をコピー・上書き・移行しない。実プレイヤーのコインを使わない。
- 本番、playit、秘密、`secrets/`、`ai-worker/` を触らない・読まない。
- ボットは `fugubot1`〜`fugubot3` のみ。
- 負荷テストは使い捨て。失敗（refund/failed/skipped/capture/rollback の WARN）は FAIL として残す。
- コミットはユーザーの明示指示があるまでしない。`distribution/resourcepack/FuguGachaTickets.zip` は毎回外す。

## 10. Roll back

| 対象 | 方法 |
|---|---|
| コード | このバッチの変更を revert |
| ポリシー | 設定を旧値へ戻す。ただし**旧挙動は危険**（無制限鋳造）なので、共用環境・本番では「無効化して旧挙動」を選ばず、コード revert か `enabled: false` で**売却停止**にする |
| DB | **変更なし**（日次カウンタ・migration を追加しない） |
| ワールド | 使い捨て環境ごと破棄 |

**ロールバック時の安全側**: 迷ったら「買取しない」。アイテムは手元に残す。

## 11. 安全側の挙動

| 場面 | 挙動 |
|---|---|
| ポリシー未設定・空・不正 | 買取しない（fail-closed）。ログに理由 |
| ポリシー判定が例外 | 売却を中止し、アイテムを減らさない。コインを鋳造しない |
| GUI とコマンドで設定がずれた | 起動時/テストで検出。片方だけ塞がない |
| 闇市の `buyback-all` | denylist を優先。闇市だけの例外を作らない |
| 上限（EC-02）が無い | 現状どおり。**今回作らない**。残存リスクに記録 |
| 価格が不当に高い | 今回は価格を変えない。B-102 へ送る |

## 12. 完了条件

- [x] B-132-0 の候補表がこの計画書に追記され、G1 承認を得た。→ §15 の候補表に対し、2026-11-14 に「G-1（雪・氷）＋エンチャント本の **4 Material のみ**」で承認（§16.1）。
- [x] 承認済みポリシーがサーバーショップ（GUI・`/shop sell`）と闇市で同じ結果になる。→ §16.4 / §16.9。`runA` 8/8・`runB` 8/8 で 3 経路＋闇市を確認。
- [x] 危険な循環（雪ブロック→雪玉、エンチャント本、葉/草/花）が閉じる。→ **承認範囲の雪ブロック→雪玉とエンチャント本は閉じた。葉/草/花はユーザー非承認のため今回の対象外**（§16.1 / §16.10 R-1 の残存リスク）。
- [x] 拒否時にアイテムが減らず、コインが増えない。→ §16.9 #2/#3/#5、`failclosed` / `force` / `restored` も PASS。
- [x] 固定トレーダー7人・ミニオン・看板店・価格CSV・B-102 を変えていない。→ §16.3 と `non-goal-git.txt`（非ゴールの git 差分なし）。
- [x] EC-02 の日次上限を実装していない（上限値・DB migration・共通カウンタなし）。→ §16.10 R-2。
- [x] 単体と `buyback-policy` が同一ビルドで2回連続PASS。→ 単体 54 件（ServerShop 32 / Villager 22）、実機 `runA` 8/8・`runB` 8/8。同一 jar SHA256。
- [x] evidence に commit（未コミットと HEAD）/ jar SHA256 / 起動ログ / 2回の結果 / 失敗が揃っている。→ [20261114-b132-buyback-verification](../../distribution/spikes/evidence/live-test/20261114-b132-buyback-verification/)（`README.md` / `identity.json` / `summary.json` / `runA` / `runB` / `failclosed` / `force` / `restored` / `attempts/`）。
- [x] 本番・実DB・`playerdata`・`bags.yml` を触っていない。**本番配備はしていない。** → 証拠 README の環境欄。

> **2026-11-14 追記**: G1 の回答は「候補 135 件ではなく G-1（雪・氷）＋エンチャント本の **4 Material のみ**」。実装・単体・実機 2 回連続 PASS まで完了し、CLOSED。**葉/草/花などの非承認候補は今回の完了条件に含めない**（残存リスク §16.10）。§8.2 の元のライブ項目のうち、2304 個の購入→クラフト反復は未実施（§16.9 #10 は「部分」）。ただし承認済み 4 品の売却拒否は 3 経路で成立している。

## 13. 結果

**CLOSED（2026-11-14）。実装・単体 PASS・実機 2 回連続 PASS（独立検証）。** 本番・実DB・`playerdata`・`bags.yml`・既存検証・秘密は未使用。コミットは未実施。

| 項目 | 実測 |
|---|---|
| 判定 | **CLOSED（2026-11-14）** |
| 実装日 | 2026-11-14 |
| 対象 commit | 未コミット（作業ツリー）。HEAD `81c5ada` + B-132 の未コミット変更 |
| jar SHA256 | `FuguServerShop-0.1.0-SHOP.jar` = `939334548d1084cc7a915fb4b179c7e3b67c9728dbb5fe7a6fea796fc03e4f5a` / `FuguVillagerBridge-0.1.0-VILLAGER.jar` = `a650d6a39a2552456014d072a7bca7059e09cc4060bf432cff1d8278046dcb18`（同一 Gradle 実行） |
| ポリシー | 両 jar の `buyback-policy.yml` は正本と同一バイト。2,252 bytes / SHA256 `e35ccc7364a5ae3497646150d1480fcd1167e0298cb3015b00a6cedf4ae13621` |
| 起動ログ | ServerShop / Villager 各 1 行 `buyback policy mode=denylist deny-exact=4 deny-suffix=0 source=jar` |
| 単体 | `fugu-server-shop` 32 件 / `fugu-villager-bridge` 22 件 = **54 件 0 失敗** |
| ライブ 1 回目 | **PASS 8/8**（[runA-buyback-policy.json](../../distribution/spikes/evidence/live-test/20261114-b132-buyback-verification/runA-buyback-policy.json) / `runA-paper.log`） |
| ライブ 2 回目 | **PASS 8/8**（[runB-buyback-policy.json](../../distribution/spikes/evidence/live-test/20261114-b132-buyback-verification/runB-buyback-policy.json) / `runB-paper.log`） |
| ポリシー欠如/破損 | **PASS 5/5**（[failclosed-buyback.json](../../distribution/spikes/evidence/live-test/20261114-b132-buyback-verification/failclosed-buyback.json)。ServerShop は欠如、Villager は `mode: nonsense`。買取全停止、7 人は従来どおり） |
| 闇市 強制経路 | **PASS 3/3**（[force-buyback.json](../../distribution/spikes/evidence/live-test/20261114-b132-buyback-verification/force-buyback.json)。stale GUI + `buyback-all: true` へ reload。`TraderSellService.sell` が拒否） |
| 正常復帰 | **PASS 3/3**（[restored-buyback.json](../../distribution/spikes/evidence/live-test/20261114-b132-buyback-verification/restored-buyback.json)。正しい jar と元の `traders.yml` に戻し、許可品は売れ、4 品は拒否） |
| 証拠 | [20261114-b132-buyback-verification](../../distribution/spikes/evidence/live-test/20261114-b132-buyback-verification/)（[README.md](../../distribution/spikes/evidence/live-test/20261114-b132-buyback-verification/README.md)・[identity.json](../../distribution/spikes/evidence/live-test/20261114-b132-buyback-verification/identity.json)・[summary.json](../../distribution/spikes/evidence/live-test/20261114-b132-buyback-verification/summary.json)・全 JSON・paper/console ログ・fixtures・scenarios） |

**ライブの要点**:
- 拒否 4 品はサーバーショップ GUI 一覧・GUI インベントリ・`/shop sell`・闇市 GUI/強制経路で拒否。拒否時にアイテム数・コイン・`item_trade_log` の sell 行は不変。
- 許可品は経路ごとに従来どおり: GUI 一覧 `SNOW_BLOCK` +1.60、GUI インベントリ `DIRT` +0.16、`/shop sell` `DIRT` +0.32 / `WHEAT` +3.60 / `SNOW_BLOCK` +3.20、闇市 `DIRT` +0.16、固定食料品 `APPLE` +8.00。開始 2,000.00 → 2,017.04 で、売った対価の合計 +17.04 と一致。
- 固定トレーダーは起動時 `Loaded 8 fixed traders`、食料品の APPLE 売却が成立。ミニオン・看板店・オークション・プレイヤー間 trade は今回の対象外。
- 非ゴールの git 差分なし: `traders.yml`・`ShopPricing.java`・価格 CSV・`generate-oracle-prices.py`・Core・sign-shop・minion-bridge。
- 注意: 出荷カタログには 4 品が無いため、GUI 一覧経路は使い捨て Target の `FuguServerShop/config.yml` に 4 品 + `SNOW_BLOCK` を一時追加して観測した。リポジトリ・本番のカタログは未変更。闇市の強制経路も Target の `traders.yml` を一時的に使って stale GUI を作った（実 jar / 実ポリシーのコード経路）。

**既知の残存リスク（このバッチ後も残る）**:
- **EC-02 の日次上限がない。** 承認済みの品を大量に生産できるため、通貨供給はアイテム生産量に比例する。今回はユーザー決定により実装しない。
- **本番DBは未シード**のため、EC-01 の本番確認は B-092 以降の別作業。
- ポリシーは共有正本 1 ファイルを両 jar に同梱済み。将来リストを増やすときは両方の再ビルドが必要（片方だけ古いと起動ログの count がずれ、単体 conformance でも検出できる）。
- エンチャント本の「内容価格」や既定10.0は B-102 の範囲。今回は価格を直さない。
- 葉/草/花など、許可したままなら増殖が続く品が残る可能性。候補表で明示する。

## 14. 実装チャットへの依頼文

```text
B-132 BUYBACK GATE を開始してください。計画書は docs/batches/B-132-BUYBACK-GATE.md。

最初にやること:
1. 計画書 §3 のロックを守る。対象はサーバーショップと闇市だけ。価格CSV・B-102・日次上限（EC-02）・固定トレーダー7人・ミニオンは触らない。
2. B-132-0 の読み取り棚卸しと denylist/allowlist 候補表の作成だけを行う。承認前に config へリストを書かない。公開仕様を変えない。
3. 候補表をユーザーに提示して G1 承認を待つ。承認後にポリシー本体 → サーバーショップ GUI/コマンド → 闇市の順で実装する。
4. 判定はアイテム受取とコイン鋳造より前。拒否時はアイテムを残す。未設定・不正は買取しない。
5. サーバーショップと闇市、GUI とコマンドで同じ結果になることを単体とライブで確認する。
6. 単体は :fugu-server-shop:test と :fugu-villager-bridge:test。ライブは新規の使い捨て環境で fugubot1〜3のみ。実DB・playerdata・bags.yml・本番・既存検証サーバーを使わない。
7. 2回連続PASSを確認し、結果と証拠を計画書に追記する。EC-02 は「今回なし」の残存リスクとして書く。コミットは指示があるまでしない。
```

---

## 15. B-132-0 読み取り棚卸し・買取ポリシー候補表（G1 承認待ち）

**この節は分析のみ。コード・設定・CSV・DB は変更していない。** 承認（G1）まで `config.yml` にリストを書かない。公開仕様も変えない。

### 15.1 買取経路の正確な棚卸し

#### 15.1.1 サーバーショップ（`fugu-server-shop`）

価格は 3 経路とも `ShopPricing` の **Oracle × 80%**（`sell-bps: 8000`、`ShopSpread.sellMinor`）。買値は Oracle × 120%。売値は必ず買値を下回るよう丸める。

| # | 入口 | コード | 現在の判定 | 通る品 |
|---|---|---|---|---|
| R1 | GUI カテゴリ一覧クリック（買取モード） | `ShopGuiListener.handleItem` → `ShopPurchaseService.trySell` | `Material` 単位。`new ItemStack(material)` と `isSimilar` で個数集計。`source=oracle` 必須。売値 < 1 は拒否 | **メタ無しの普通アイテムのみ**（エンチャント・名前・ロア付きは `isSimilar` 不一致で売れない） |
| R2 | GUI 下部インベントリクリック（買取モード） | `ShopGuiListener.onClick` → `trySellPlayerSlot` | 実際の `ItemStack` を評価。Fugu ポーション拒否、中身入りコンテナ拒否、中身入りバッグ拒否、空バッグは別価格 | **最も広い経路。エンチャント付き装備も売れる（`ShopBuyback.enchantBonusMinor` で +最大 2,000/個）** |
| R3 | `/shop sell <item> [qty]` | `ShopCommand` → `sellByCommand` | `Material.matchMaterial` なので**カタログ外の品も売れる**。1〜2304。Oracle 必須 | メタ無しの普通アイテム |
| R4 | 空バッグ売却 | `trySellBagOfRarity` → `sellEmptyBag` | `ShopBagCatalog` の仮価格（Oracle ではない） | `BUNDLE` + FuguBags の PDC |
| R5 | ポーション | `trySellPlayerSlot`（`ShopPotionRules.refusesSell`） | **Fugu ポーションだけ拒否**。バニラ `POTION` / `SPLASH_POTION` / `LINGERING_POTION` / `TIPPED_ARROW` は素通り | バニラポーション（Oracle 100.00 → 売値 80.00） |

#### 15.1.2 闇市・固定トレーダー（`fugu-villager-bridge`）

価格は `traders.yml` の `progression.sell-rate-bps: 8000` で **Oracle × 80%**（`price-minor` 指定品はその値 × 80%）。

| # | 入口 | コード | 現在の判定 | 備考 |
|---|---|---|---|---|
| V1 | 闇市 売却タブ（`buyback-all: true`） | `VillagerTradeGui.populateSellAll` → `TraderSellService.sell` | プレイヤーの**普通アイテム**を Material ごとに最大 54 枠表示。`TraderSellService.isPlain` のみ | エンチャント装備・名前/ロア付き・ポーション・中身入りコンテナ・バナー・花火・地図・本は不可 |
| V2 | 闇市 `sell`（GUI に出ない品） | `TraderSellService.sell`（`offer.material()` 直渡し） | サーバー側は Material を再評価するだけ。GUI フィルタだけが実質の入口 | ポリシーはここ（`removePlain` の前）に置く |
| V3 | 固定トレーダー7人 | `TraderSellService.sell`（`def.findBuyback`） | **`traders.yml` の明示リストのみ**。テーマ外は「買取対象外」 | **今回は変更しない（L-1）** |
| V4 | ミニオン自動売却 | `fugu-minion-bridge`（`daily-cap-coins: 0`） | 別モジュール | **今回対象外（L-1）** |

**コードから確認した重要な穴（未実機確認）**: 闇市の `isPlain` は `meta instanceof BookMeta` を見るが、**エンチャント本の ItemMeta は `EnchantmentStorageMeta` で `BookMeta` ではない**。また stored enchant は `hasEnchants() == false`。つまり**エンチャント本は闇市の「普通アイテム」判定を通り、Oracle 500.00 → 400.00 で売れる**。サーバーショップ側は R2 でボーナス込み最大 2,400.00。→ **両方で塞ぐ必要がある。**

#### 15.1.3 既存の拒否（維持する / T-3）

売値 < 1、Oracle 価格なし、Fugu ポーション、中身入りコンテナ、中身入りバッグ。闇市はさらに「メタ付きは不可」（ただし §15.1.2 のエンチャント本の穴あり）。

### 15.2 判定基準（恣意的な線を引かないための基準）

| # | 基準 | 意味 |
|---|---|---|
| C1 | **購入→加工→売却で利益** | サーバーショップで買った材料を、そのまま／作業台・かまど・醸造で加工して売ると `売値 > 買値`。ゲーム内の時間以外のコストが無い確実な鋳造 |
| C2 | **入力コスト無しの無限再生産で 1 個 ≥ 4.00** | 骨粉・成長・湧き・釣りなどで無限に増え、売値が 4.00 以上。生産量＝通貨供給になる |
| C3 | **価格が CSV の既定値（`category` / `manual`）で、入手手段に対して過大** | 生成器がレシピから価格を作れず既定 10.00 / 50.00 / 100.00 等になった品（§15.2.1） |
| C4 | **エンチャント本の内容価格が無い**（Oracle 500 固定＋ボーナス） | 原価（本 6.00＋ラピス 12.00＋XP）に対して 20〜130 倍 |
| C5 | 既存の拒否（売値 < 1・ポーション・中身入り・バッグ）を弱めない | T-3 |

**使わない基準**: 「価格が高いから」「レアだから」「運営が嫌いだから」。高価でも非再生（エリトラ・古代の残骸など）は**許可のまま**にする。

#### 15.2.1 なぜ既定値が残るのか（B-102 に送る事実）

`generate-oracle-prices.py` は 40 ラウンドのクラフトレシピ計算を**先に**行い、`category` 既定値を**後**に付ける（`:446-469`）。そのため「材料の価格が既定値でしか決まらない品」は、たとえレシピが存在しても `crafted` 価格になれない。例: `COD 10.00 (category)` → `COOKED_COD 20.00 (category)`（`:_cod` 規則）、`YELLOW_WOOL 4.00 (category)` → `YELLOW_BED 50.00 (category)`。**価格表を直すのが本筋（B-102）だが、今回の非ゴールなので買取ゲートで閉じる。**

### 15.3 危険な循環の実測（候補表の材料）

「買値」＝ Oracle × 1.2、「売値」＝ Oracle × 0.8（`currency-scale: 2`、単位はふぐコイン）。**すべて既存コードと CSV の値から計算した。実機の再現は未実施。**

| # | 循環 | 入力 | 売却 | 倍率 | 根拠 | 確度 |
|---|---|---|---|---|---|---|
| 1 | **雪ブロック → 雪玉** | `SNOW_BLOCK` 2.00 → 買 2.40 | 4 × `SNOWBALL` 8.00 = **32.00** | **13.3 倍** | バニラクラフト（1 ブロック = 4 雪玉）。雪ゴーレム・雪層でも無限 | 確定 |
| 2 | **エンチャント本** | `BOOK` 5.00（買 6.00）+ ラピス 3 個 12.00 + XP | 400.00 + ボーナス ≤ **2,400.00** | **20〜130 倍** | `ShopBuyback` base 45 / cap 2,000。B-131 の対象外 | 確定 |
| 3 | 原木 → 葉（ハサミ） | 苗木は落葉から無料、骨粉は `BONE` 2.40 → 3 個 | `*_LEAVES` 8.00/個 | 無限 | 大木 1 本で数百ブロック | 確定 |
| 4 | 草ブロック + 骨粉 → 草・花 | 骨粉 1 個 ≒ 0.80、草ブロック 2.40 | `SHORT_GRASS` / 花 8.00/個 | 無限 | 1 回の骨粉で複数発生 | 確定 |
| 5 | ツタ・シーグラス・グロウリケン + 骨粉 | 骨粉のみ | `VINE` 等 8.00/個 | 無限 | 設置 → 骨粉 → 収穫の反復 | 確定 |
| 6 | **土 → 整地 / 農地 / 菌糸 / ポドゾル** | `DIRT` 0.20 → 買 0.24 | `DIRT_PATH` / `FARMLAND` / `MYCELIUM` / `PODZOL` / `ROOTED_DIRT` 8.00 | **33 倍** | シャベル・クワ＋シルクタッチ。菌糸/ポドゾルは伝播 | 確定 |
| 7 | **バケツ → 水 / 牛乳 / 溶岩** | `BUCKET` 36.00 → 買 43.20 | `WATER_BUCKET` / `MILK_BUCKET` / `LAVA_BUCKET` 80.00 | **+36.80/回** | 無限水源・無限の牛。メタ無しで売れる | 確定 |
| 8 | **色付きバンドル** | `BUNDLE` 10.20 → 買 12.24 + 染料（花から無料） | `*_BUNDLE` 40.00 | **3.3 倍** | 作業台。`BUNDLE` 本体は 8.16 で安全 | 確定 |
| 9 | 黄・橙のベッド / 旗 | 黄羊毛 3 + 板材 3 = 18.00 / 羊毛 6 = 29.52 | ベッド 40.00 / 旗 40.00 | 2.2 倍 / 1.36 倍 | CSV の既定 50.00（§15.2.1） | 確定 |
| 10 | 黄・橙のハーネス | 白ハーネス相当の材料（買 46.66） | 80.00 | 1.7 倍 | 既定 100.00。**レシピは実機確認が必要** | 要確認 |
| 11 | **シュルカーボックス** | `SHULKER_SHELL` 買 1,200 + `CHEST` 買 11.52 | `SHULKER_BOX` **1,929.21** | **+717.69/回** | CSV `shulker_box = 2411.52 (crafted)`。1 回の作業台で確実 | 確定 |
| 12 | 生魚 → 焼き魚 | `COD` / `SALMON` 買 12.00 | `COOKED_COD` / `COOKED_SALMON` 16.00 | 1.33 倍 | かまど（燃料は僅少） | 確定 |
| 13 | 怪しげなシチュー | キノコ 2 + ボウル + 花 | `SUSPICIOUS_STEW` 40.00 | 1.6〜3 倍 | 花は無料、`mushroom_stew` は 8.00 で安全 | 確定 |
| 14 | **バニラポーション** | ネザーウォート・スパイダーアイ・グロウストーン（1 本あたり買 10〜12） | `POTION` / `SPLASH_POTION` / `LINGERING_POTION` / `TIPPED_ARROW` 80.00 | **約 7〜8 倍** | 醸造。§15.1.1 R5 の穴 | 確定 |
| 15 | アメジスト / ドリップストーン / ハチミツ / 樹脂 | 成長・ミツバチ・斧 | 4.00〜32.00/個 | 無限 | ミツバチの巣・鍾乳石・アメジストの芽は無限成長。`HONEY_BOTTLE` 12.00、`AMETHYST_CLUSTER` 32.00 | 確定 |
| 16 | （参考）高単価ファーム品 | 湧き・釣り・レイド | `BLAZE_ROD` 200.00 / `ENDER_PEARL` 100.00 / `GHAST_TEAR` 500.00 / `TOTEM_OF_UNDYING` 500.00 / `WITHER_SKELETON_SKULL` 1,400.00 / `MUSIC_DISC_*` 800.00 / `SHULKER_SHELL` 800.00 / `NETHERITE_SCRAP` 2,000.00 | 上限なし | **加工不要の「farm 収入」。これは増殖バグではなく EC-02（日次上限）の領域** | 確定 |

**監査（EC-01）の 3 例との関係**: 雪ブロック→雪玉・エンチャント本・葉/草/花は再現できた。**今回の棚卸しで 4 件を追加**（バケツ、色付きバンドル、シュルカーボックス、バニラポーション）＋ 4 件（土の置き換え、焼き魚、シチュー、黄/橙系）。

### 15.4 方式の比較

| 案 | 中身 | 長所 | 短所 | 判定 |
|---|---|---|---|---|
| **A. 最小 denylist（推奨）** | 既知の循環・増殖だけを Material 名で拒否（§15.5）。他は今までどおり | 影響が読める。承認が速い。価格も CSV も触らない。プレイヤーの換金手段をほぼ残せる | **未発見の循環と「farm 収入」（#16）は残る** | **推奨** |
| B. 安全 allowlist | 売ってよい品だけを列挙（例: 鉱石・ログ・作物・低単価素材 50〜100 品） | 通貨供給を確実に抑えられる | 1,434 品から選ぶ必要があり、**ユーザーが全品を承認できない**。未知の品が売れない苦情。テーマ別 7 人との差が説明しにくい | 非推奨（将来 EC-02 と一緒なら再検討） |
| C. ハイブリッド（A＋価格帯ルール） | A ＋「Oracle 100 以上は拒否」等 | 実装は簡単 | **価格を基準にした恣意的な線**になる（「高価だから禁止」）。ダイヤもブレイズロッドも一律で売れなくなる | 非推奨 |

**推奨: A（最小 denylist）＋ §15.6 の任意拡張をユーザーが選ぶ。** 理由: 今回のロック（価格を変えない・ループだけ止める・EC-02 はやらない）に一致し、被害の大きい「確実な鋳造」を全部閉じられる。

### 15.5 最終推奨リスト（コア denylist・G1 承認単位）

現状は **どのグループも 3 経路（GUI・`/shop sell`・闇市）で売れる**。承認後は **3 経路すべてで拒否**（拒否時はアイテムが手元に残り、コインは増えない）。

| グループ | 内容（代表 Material / 日本語名） | 点数 | 売値/個 | 主な理由 | 影響（代替の入手・売却先） | 検証 |
|---|---|---|---|---|---|---|
| **G-1 雪・氷** | `SNOWBALL`（雪玉）`SNOW`（雪）`ICE`（氷） | 3 | 8.00 | #1、雪ゴーレム・氷ファームで無限 | `SNOW_BLOCK` は**売れる**（売値 1.60 は買値 2.40 を下回る）。氷は拒否するので氷ファームの換金は不可（装飾・圧縮用に使う） | 単体＋ライブ 1・2・3 |
| **G-2 エンチャント本** | `ENCHANTED_BOOK`（エンチャント本） | 1 | 400 + ボーナス | #2。`isPlain` の穴で闇市も通る | エンチャント付き**装備**は今回許可のまま（論点 E-1）。本は図書館・ガチャ・取引で使う | ライブ 6 |
| **G-3 植物（骨粉・自然再生）** | `_LEAVES`（各種の葉）`_SAPLING`（苗木）`VINE`（ツタ）`GLOW_LICHEN`（グロウリケン）`SHORT_GRASS`（草）`FERN`（シダ）`DANDELION`/`POPPY`/`*_TULIP`（花）`BROWN_MUSHROOM`/`RED_MUSHROOM`（キノコ）`SHROOMLIGHT`（シュルームライト）`SEAGRASS`（シーグラス）`LILY_PAD`（睡蓮）`CHORUS_FRUIT`（コーラスフルーツ）`APPLE`（リンゴ）ほか | 57 + 葉 11 + 苗木 8 | 4.00〜40.00 | #3〜#5、C2/C3 | 原木・作物・竹・サトウキビ・ケルプは**売れる**（低単価の採取収入として残す）。花は装飾・染料・シチューに使う | ライブ 1〜3 |
| **G-4 土の置き換え** | `FARMLAND`（農地）`DIRT_PATH`（土の道）`MYCELIUM`（菌糸）`PODZOL`（ポドゾル）`ROOTED_DIRT`（根付いた土） | 5 | 8.00 | #6（33 倍） | `DIRT`（0.16）`GRASS_BLOCK`（1.60）`MOSS_BLOCK` は売れる。建築で使う分はそのまま | ライブ 4 |
| **G-5 液体バケツ** | `WATER_BUCKET`（水入りバケツ）`MILK_BUCKET`（ミルク入り）`LAVA_BUCKET`（溶岩入り）`POWDER_SNOW_BUCKET` `*_BUCKET`（魚・アホロートル・タツノオトシゴ・硫黄） | 11 | 80.00 | #7 | **空の `BUCKET` は売れる**（28.80 < 買値 43.20）。中身は捨てればよい | ライブ 1 |
| **G-6 既定値の取りこぼし** | `SHULKER_BOX`（シュルカーボックス）`SUSPICIOUS_STEW` `COOKED_COD`/`COOKED_SALMON`（焼き魚）`YELLOW_BED`/`ORANGE_BED` `YELLOW_BANNER`/`ORANGE_BANNER` `YELLOW_HARNESS`/`ORANGE_HARNESS` `*_BUNDLE`（色付きバンドル） | 10 + 16 | 16.00〜1,929.21 | #8〜#12、C1 | `BUNDLE` 本体・`SHULKER_SHELL`・白/赤など他色のベッド・旗は**売れる**。焼き魚は食べる分は自由 | ライブ 4・5・レシピ循環テスト |
| **G-7 ポーション類** | `POTION` `SPLASH_POTION` `LINGERING_POTION` `TIPPED_ARROW` | 4 | 80.00 | #14、T-3 の徹底 | 醸造・飲む・矢は自由。Fugu ポーションは従来どおり拒否 | ライブ 7 |
| **G-8 無限成長** | `POINTED_DRIPSTONE`（鍾乳石）`AMETHYST_SHARD`（アメジストの欠片）`AMETHYST_CLUSTER`/`SMALL_AMETHYST_BUD`/`MEDIUM_AMETHYST_BUD`/`LARGE_AMETHYST_BUD`（アメジストの芽）`RESIN_CLUMP`（樹脂）`HONEY_BOTTLE`（ハチミツ入り瓶）`HONEYCOMB`（ハニカム） | 9 | 8.00〜32.00 | #15 | アメジスト・ハチミツは装飾・醸造・ロウ付けに使う | ライブ 4 |

**合計 135 件**（exact 89 ＋ suffix 46）。完全な一覧は §15.13 付録A。**日本語名は代表のみ**（実装は Material 名で行うため、全 135 件の和訳は誤りの元になるので付けない）。

**明示的に許可のまま残す境界例**（「なぜ売れるのか」を説明できるようにする）:

| Material | 売値 | 残す理由 |
|---|---|---|
| `SNOW_BLOCK` | 1.60 | 買値 2.40 を下回る。雪玉が売れないので循環しない |
| `BUNDLE` / `BUCKET` | 8.16 / 28.80 | 買値 12.24 / 43.20 を下回る。FuguBags の空バッグ売却もここ |
| `SHULKER_SHELL` | 800.00 | 非再生（エンドシティ）。**加工した箱だけを拒否** |
| `BLUE_ICE` | 16.00 | 9 個のパックドアイス（10.00）から作るので原価割れ。`PACKED_ICE` の扱いは §15.5.1 の保留 |
| `WHITE_BED` / `RED_BED` ほか | 37.44〜49.54 | `crafted` 価格で原価割れ（黄・橙のみ既定値で利益） |
| `DIRT` / `COBBLESTONE` / `WHEAT` / `OAK_LOG` | 0.16 / 0.40 / 1.20 / 3.20 | 低単価の採取・栽培収入。ここを残すのが今回の方針 |
| `DIAMOND` / `NETHERITE_SCRAP` / `ELYTRA` / `ANCIENT_DEBRIS` | 300 / 2,000 / 12,000 / 1,920 | **高価だが非再生**。「高いから禁止」はしない（C2 を満たさない） |

#### 15.5.1 保留（今回は拒否しない。ユーザーが「閉じる」と言えば同じ仕組みで追加できる）

| Material | 売値 | 判断が要る理由 |
|---|---|---|
| `PACKED_ICE` / `CALCITE` / `RED_SAND` / `COBWEB` | 8.00 | 再生はしないが、探索で事実上無限。氷（再生）は G-1 で拒否済みなのに、こちらは残る非対称 |
| `CRIMSON_NYLIUM` / `WARPED_NYLIUM` / `SHORT_DRY_GRASS` / `TALL_DRY_GRASS` | 8.00 | シルクタッチ採取。ネザー・砂漠は事実上無限 |
| `SULFUR` / `SULFUR_SPIKE` / `POLISHED_SULFUR` / `CHISELED_SULFUR` / `POTENT_SULFUR` / `CINNABAR` / `POLISHED_CINNABAR` / `CHISELED_CINNABAR` | 8.00 | 26.2 の新素材。**再生手段が未確認**だから今は拒否しない（憶測で禁止しない） |
| `BUDDING_AMETHYST` | 8,000.00 | 非再生（1 ジオードに数個）。ただし 1 個 8,000 は大きい。ガラス越しのシルクタッチで持ち帰れる |
| `*_HORSE_ARMOR`（鉄・金・ダイヤ・ネザライト） | 800.00 | 1,000.00 が既定値。**レザーだけ `crafted` なので、他はクラフト不可と推定**。レシピが実在すれば C1 になる（要実機確認） |
| `MUSIC_DISC_*` | 800.00 | クリーパー＋スケルトンで再生。C2 に該当するが「加工不要のファーム収入」（#16）に分類した |
| `CHORUS_FLOWER` | 40.00 | コーラスはエンドストーンで増殖する（再生）。花だけ高いのは既定値のため |
| `GOLDEN_DANDELION` / `WITHER_ROSE` | 80.00 | 再生は可能（ウィザー・新花）だが手段が重い。**26.2 の入手手段が未確認**なので今回は拒否しない |
| `ECHO_SHARD` / `EXPERIENCE_BOTTLE` / `DRAGON_BREATH` | 500 / 40 / 100 | 入手が限定的。farm 化できるか未確認 |

### 15.6 任意拡張（G-X）: 高単価ファーム品 — 推奨は「今回は追加しない」

#16 は加工不要の farm 収入で、**denylist では閉じきれない**（閉じるなら allowlist か EC-02 の日次上限）。今回のユーザー決定（上限なし・ループだけ止める）に沿って**追加しない**ことを推奨する。ただし数値は提示する。

| Material | 売値/個 | 入手 |
|---|---|---|
| `BLAZE_ROD` | 200.00 | ブレイズファーム |
| `ENDER_PEARL` | 100.00 | エンダーマンファーム |
| `GHAST_TEAR` | 500.00 | ガストファーム |
| `TOTEM_OF_UNDYING` | 500.00 | レイドファーム |
| `WITHER_SKELETON_SKULL` | 1,400.00 | ウィザスケファーム |
| `SHULKER_SHELL` | 800.00 | エンドシティ（非再生） |
| `MUSIC_DISC_*` | 800.00 | クリーパー＋スケルトン |
| `NETHERITE_SCRAP` | 2,000.00 | 古代の残骸（事実上無限に採掘） |
| `GOLD_INGOT` / `IRON_INGOT` | 20.00 / 8.00 | ゴーレムトラップ |
| `HONEY_BOTTLE` | 12.00 | G-8 で拒否済み |

**「時給」は書かない**（ファーム設計で変わるため、根拠のない数字を出さない）。承認する場合は §15.13 の `deny-exact` に追記するだけで実装できる（追加コード不要）。

### 15.7 一貫性（GUI・コマンド・2 店舗）

| 場所 | 拒否品の見え方（承認後） |
|---|---|
| サーバーショップ GUI 一覧 | 買取モードの lore を「買取 不可」に切り替える（既存の `q.sellMinor() > 0` 分岐をそのまま使う。新デザインなし）。**カタログ内の `CHORUS_FRUIT` と `HONEY_BOTTLE` が該当** |
| サーバーショップ GUI インベントリ | クリックしても拒否メッセージのみ。**アイテムは減らない・コインは増えない** |
| `/shop sell` | 同じメッセージで拒否（`ShopTexts.cannotSell()` を再利用。新文言なし） |
| 闇市 売却タブ | 一覧から**除外**（`populateSellAll` のフィルタのみ。配置・色・文言は変えない） |
| 闇市 強制売却 | 拒否（`TraderSellService` で `removePlain` の前に判定） |
| 固定トレーダー7人 | **従来どおり**（ポリシーを通さない） |

**文言**: 拒否メッセージは既存文を再利用するので**新規文言なし**。ただし買取モードの見出し「なんでも買取」（`ShopGui`）は実態と合わなくなる。**今回は文言を変えない（デザイン領域）**。結果欄に「文言: デザイン待ち（『なんでも買取』の見直し）」と記録する。

### 15.8 実装形態の推奨（Core を触らない最小案）

**推奨: 「正本 1 ファイル＋両プラグインの jar に同じ内容を焼き込む＋判定は各プラグインの純粋クラス（同一実装）＋共通の適合テスト」。**

1. **正本** `distribution/config/buyback-policy.yml` を 1 つだけ作る（`distribution/prices/` と同じ共有物の置き場）。編集はここだけ。
2. 両モジュールの `build.gradle.kts` の `processResources` に `from(rootProject.file("distribution/config/buyback-policy.yml"))` を足す。**両方の jar に同一バイトで入る**（設定の二重管理をなくす）。ランタイムで `saveResource` しない＝`plugins/<name>/` に写しを作らない＝jar と設定がずれない。
3. 各プラグインに純粋クラス `BuybackPolicy`（Bukkit 非依存、`String` 名で判定）を置く。実装は同一（約 50 行）。`mode: denylist|allowlist`、`deny-exact` / `deny-suffix`、空・不正・未知 mode は **全拒否（fail-closed）**。
4. **適合テスト（同一の期待表）**: 正本ファイルに `conformance:` 節（拒否すべき代表・許可すべき代表）を持たせ、両モジュールの単体テストが**同じファイルを読んで同じ結果**を検証する。片方の実装だけがずれたら、そのモジュールのテストが落ちる。
5. 起動ログ: `buyback policy mode=denylist deny-exact=89 deny-suffix=4 source=jar` / 失敗時は WARN＋全拒否。

**なぜ Core に置かないか**: `fugu-core-api` に置くのが技術的には最短（両プラグインは `compileOnly` で Core を参照しており、shade 不要）だが **G3（総監督の了解）が必要**。今回は「Core を触らずに一致を保つ」条件なので上記を推奨し、G3 が取れるなら後日その形へ移してよい（判定の正本は同じファイルのまま）。

**採らない案**: 各自 `config.yml` に同じリストを書く（更新漏れが起きる）／サーバーショップの API を闇市が参照（依存追加）。

### 15.9 検証方法

#### 単体（`:fugu-server-shop:test` / `:fugu-villager-bridge:test`）

| 対象 | ケース |
|---|---|
| ポリシー | deny / allow / 未設定 / 空 / 不正 mode / 未知 Material / 小文字・空白 / suffix 一致（`OAK_LEAVES` は拒否、`BUNDLE` は許可、`WATER_BUCKET` は拒否、`BUCKET` は許可） |
| フェイルクローズ | 正本が無い・壊れている → 全拒否 |
| サーバーショップ | GUI 一覧・GUI インベントリ・`/shop sell` の 3 経路が同じ判定。拒否時に個数とコインが変わらない。既存拒否（売値<1・Fugu ポーション・中身入り・バッグ）が不変 |
| 闇市 | `buyback-all` で拒否品が一覧に出ない・強制売却も拒否。**7 人のテーマ別 buyback が不変**（`IRON_INGOT`・`LEATHER` など） |
| 一貫性 | 同じ代表セット（`conformance`）が両モジュールで同じ可否 |

#### レシピ循環テスト（新規・`distribution/tools/check-buyback-arbitrage.py`）

CSV と正本ポリシーを読み、**約 20 の「買う→加工する→売る」の表**（雪・シュルカー・バンドル・ベッド・旗・ハーネス・焼き魚・シチュー・ポーション・バケツ・土）で `売値 > 買値` が残っていないことを検査する。価格が変わったとき（B-102）に再実行する。**これは今回の分析スクリプトをそのまま道具化するもの**（新規の重い仕組みは作らない）。

#### ライブ（`buyback-policy`・新規の使い捨て環境・2 回連続 PASS）

| # | 確認 |
|---|---|
| 1 | `SNOWBALL` / `WATER_BUCKET` が GUI・`/shop sell`・闇市で売れない。アイテムが残り、コインが増えない |
| 2 | `SNOW_BLOCK` を 2304 購入 → クラフト → 雪玉の売却が全部拒否（コイン増加 0） |
| 3 | 葉・草・花・ツタ・土の道・農地・苗木が 3 経路で拒否 |
| 4 | 許可品（`COBBLESTONE` / `DIRT` / `DIAMOND` / `OAK_LOG`）は 3 経路で従来どおり売れる |
| 5 | `SHULKER_BOX` / `*_BUNDLE` / 黄ベッド / 焼き魚が拒否。材料（`SHULKER_SHELL` / `BUNDLE`）は許可 |
| 6 | エンチャント本が**サーバーショップ R2 と闇市の両方**で拒否 |
| 7 | バニラポーション 4 種が拒否。Fugu ポーションも従来どおり拒否 |
| 8 | 固定トレーダー7人の buyback（例: 武器屋の `IRON_INGOT`）が従来どおり成立 |
| 9 | 拒否時に `item_trade_log` へ sell 行が増えない。拒否理由がサーバーログに残る |
| 10 | 許可品だけを 10 分売り、コイン増加が「売った個数 × 承認済み売値」と一致（拒否品では 0） |

証拠は `distribution/spikes/evidence/live-test/` に jar SHA256・起動ログ・2 回の結果・失敗を残す。**実装者が自分の PASS を確定しない。**

### 15.10 残存リスク（このバッチ後も残る）

| # | リスク | 扱い |
|---|---|---|
| E-1 | **エンチャント付き装備のボーナス買取**（R2・最大 2,000/個 + 売値）。本を禁じても、金床で本の効果を安い装備に移して売る道は残る | 今回は止めない（B-110 の設計値。エンチャント経済は B-131 / B-102 の範囲）。ユーザーが望むなら「エンチャント付きは一律拒否」を追加できる（`ShopEnchantments.totalLevels(stack) > 0` で判定） |
| E-2 | **固定トレーダー7人経由**。7 人の buyback に `APPLE`・`AMETHYST_SHARD` が含まれるため、この 2 品は**7 人に売れる**（L-1 で今回対象外） | 次バッチで 7 人にも同じポリシーを適用するかユーザーが決める（§15.11 D） |
| E-3 | **高単価ファーム品（#16）** | EC-02（日次上限）の残存リスクとして記録。今回は追加しない（§15.6） |
| E-4 | **未発見のレシピ循環**（CSV の既定値は 569 行が `category`） | §15.9 の循環テストで代表を固定。全数は B-102 の価格再設計でしか閉じない |
| E-5 | 闇市の「54 枠」表示上限 | 仕様のまま（表示のみ）。拒否品を除いた分だけ許可品が多く出る |
| E-6 | 本番 DB は未シード | EC-01 の本番確認は B-092 以降の別作業 |

### 15.11 承認してほしいこと（G1 チェックリスト）

| # | 決めること | 選択肢 | 推奨 |
|---|---|---|---|
| A | 方式 | 最小 denylist / allowlist / ハイブリッド | **最小 denylist** |
| B | G-1〜G-8 を承認するか | グループ単位で ○× 可（例: G-8 は外す） | **全部承認** |
| C | 高単価ファーム品（§15.6）を今回追加するか | 追加する / しない | **しない**（EC-02 の範囲） |
| D | 固定トレーダー7人の buyback にも将来同じ denylist を適用するか | 次バッチで適用 / 今回は触らない | **次バッチで相談**（今回は `APPLE`・`AMETHYST_SHARD` が 7 人に売れる） |
| E | エンチャント付き**装備**のボーナス買取を今回止めるか | 止める / 本だけ | **本だけ**（装備は B-131/B-102） |
| F | 実装形態 | 共有正本ファイル方式 / Core 共通クラス（G3） | **共有正本ファイル方式** |
| G | 「なんでも買取」の文言 | 今回は変えない / 仮文に差し替え | **変えない**（デザイン待ちとして記録） |

### 15.12 非対象の再確認（この候補表でも変えない）

価格 CSV・`generate-oracle-prices.py`・`resetToTable`・B-102・EC-02（日次上限・DB migration・日次カウンタ）・固定トレーダー7人の `buyback`・ミニオン・看板店・オークション・トレード・税・デザイン・本番・実 DB・`playerdata`・`bags.yml`。

### 15.13 付録A: ポリシー正本の案（**承認後に有効化する。今はまだどの config にも書かない**）

> **2026-11-14 追記: この 135 件版は候補であって、承認・実装されたのは 4 件だけ**（`SNOWBALL` / `SNOW` / `ICE` / `ENCHANTED_BOOK`）。実際に jar へ同梱した正本は §16.2 の 4 件版。この節の YAML は「全候補を採る場合の案」として残す。ユーザーは採らなかった。

置き場所（実装時）: `distribution/config/buyback-policy.yml`（正本）→ 両プラグインの `processResources` で jar に同梱。

```yaml
# B-132 買取ポリシー正本（G1 承認待ち。承認まで有効化しない）
version: 1
mode: denylist            # denylist | allowlist。不正・空・未知は全拒否（fail-closed）

deny-exact:
  # G-1 雪・氷
  - SNOWBALL
  - SNOW
  - ICE
  # G-2 エンチャント本
  - ENCHANTED_BOOK
  # G-3 植物（骨粉・自然再生）
  - MANGROVE_PROPAGULE
  - AZALEA
  - FLOWERING_AZALEA
  - SHORT_GRASS
  - TALL_GRASS
  - FERN
  - LARGE_FERN
  - BUSH
  - FIREFLY_BUSH
  - LEAF_LITTER
  - DANDELION
  - POPPY
  - BLUE_ORCHID
  - ALLIUM
  - AZURE_BLUET
  - OXEYE_DAISY
  - CORNFLOWER
  - LILY_OF_THE_VALLEY
  - TORCHFLOWER
  - PITCHER_PLANT
  - PITCHER_POD
  - SPORE_BLOSSOM
  - WILDFLOWERS
  - SUNFLOWER
  - LILAC
  - ROSE_BUSH
  - PEONY
  - PINK_PETALS
  - OPEN_EYEBLOSSOM
  - CLOSED_EYEBLOSSOM
  - CACTUS_FLOWER
  - RED_TULIP
  - ORANGE_TULIP
  - WHITE_TULIP
  - PINK_TULIP
  - BROWN_MUSHROOM
  - RED_MUSHROOM
  - VINE
  - GLOW_LICHEN
  - TWISTING_VINES
  - WEEPING_VINES
  - SEAGRASS
  - SEA_PICKLE
  - NETHER_SPROUTS
  - CRIMSON_ROOTS
  - WARPED_ROOTS
  - HANGING_ROOTS
  - BIG_DRIPLEAF
  - SMALL_DRIPLEAF
  - LILY_PAD
  - CRIMSON_FUNGUS
  - WARPED_FUNGUS
  - SHROOMLIGHT
  - APPLE
  - CHORUS_FRUIT
  - CHORUS_PLANT
  - CHORUS_FLOWER
  # G-4 土の置き換え
  - FARMLAND
  - DIRT_PATH
  - MYCELIUM
  - PODZOL
  - ROOTED_DIRT
  # G-6 既定値の取りこぼし
  - SHULKER_BOX
  - SUSPICIOUS_STEW
  - COOKED_COD
  - COOKED_SALMON
  - YELLOW_BED
  - ORANGE_BED
  - YELLOW_BANNER
  - ORANGE_BANNER
  - YELLOW_HARNESS
  - ORANGE_HARNESS
  # G-7 ポーション類
  - POTION
  - SPLASH_POTION
  - LINGERING_POTION
  - TIPPED_ARROW
  # G-8 無限成長
  - POINTED_DRIPSTONE
  - AMETHYST_SHARD
  - AMETHYST_CLUSTER
  - SMALL_AMETHYST_BUD
  - MEDIUM_AMETHYST_BUD
  - LARGE_AMETHYST_BUD
  - RESIN_CLUMP
  - HONEY_BOTTLE
  - HONEYCOMB

# suffix は Material 名の末尾一致（大文字小文字は無視）。
# _BUCKET は空の BUCKET を巻き込まない。_BUNDLE は BUNDLE を巻き込まない。
deny-suffix:
  - _LEAVES      # 11: 各種の葉
  - _SAPLING     # 8: 各種の苗木（MANGROVE_PROPAGULE は exact 側）
  - _BUCKET      # 11: 液体・魚入り（空の BUCKET は許可）
  - _BUNDLE      # 16: 色付きバンドル（BUNDLE は許可）

# mode: allowlist のときだけ使う（今回は未使用）
allow-exact: []
allow-suffix: []

# 両プラグインの単体テストが共有する適合表（実装のずれを検出する）
conformance:
  deny:
    - SNOWBALL
    - OAK_LEAVES
    - SPRUCE_SAPLING
    - WATER_BUCKET
    - WHITE_BUNDLE
    - DIRT_PATH
    - ENCHANTED_BOOK
    - SHULKER_BOX
    - YELLOW_BED
    - COOKED_COD
    - POTION
    - AMETHYST_CLUSTER
    - AMETHYST_SHARD
  allow:
    - BUCKET
    - BUNDLE
    - SNOW_BLOCK
    - DIRT
    - COBBLESTONE
    - OAK_LOG
    - WHEAT
    - DIAMOND
    - SHULKER_SHELL
    - WHITE_BED
```

### 15.14 実装予定ファイル（承認後）

| モジュール | ファイル | 内容 |
|---|---|---|
| 共有 | `distribution/config/buyback-policy.yml`（新規） | §15.13 の正本 |
| 共有 | `distribution/tools/check-buyback-arbitrage.py`（新規） | レシピ循環テスト |
| `fugu-server-shop` | `build.gradle.kts` | `processResources` に正本を追加 |
| `fugu-server-shop` | `.../servershop/BuybackPolicy.java`（新規） | 純粋クラス（fail-closed） |
| `fugu-server-shop` | `ShopPurchaseService.java` | `trySell` / `trySellPlayerSlot` / `sellByCommand` の 3 経路に判定（受取・支払いの前） |
| `fugu-server-shop` | `ShopGui.java` | 買取モードの lore を「買取 不可」に（既存分岐の利用） |
| `fugu-server-shop` | `FuguServerShopPlugin.java` | ポリシー生成・起動ログ・失敗時 WARN |
| `fugu-server-shop` | `src/test/.../BuybackPolicyTest.java`（新規） | 適合表＋フェイルクローズ |
| `fugu-villager-bridge` | `build.gradle.kts` | `processResources` に正本を追加 |
| `fugu-villager-bridge` | `.../villager/BuybackPolicy.java`（新規） | 同一実装 |
| `fugu-villager-bridge` | `TraderSellService.java` | `buybackAll` のときだけ判定（`removePlain` の前） |
| `fugu-villager-bridge` | `VillagerTradeGui.java` | `populateSellAll` で拒否品を除外 |
| `fugu-villager-bridge` | `FuguVillagerBridgePlugin.java` | ポリシー生成・起動ログ |
| `fugu-villager-bridge` | `src/test/.../BuybackPolicyTest.java`（新規） | 適合表＋7 人不変 |

**触らない**: `ShopPricing.java`（読むだけ）、`traders.yml`、`config.yml` の価格キー、`oracle-base.csv`、`generate-oracle-prices.py`、`fugu-core-*`、`fugu-minion-bridge`。

---

## 16. 実装記録: 4 Material のみ（2026-11-14）

### 16.1 ユーザー決定の変更（承認の範囲）

| 項目 | §15 の候補 | 今回の決定 |
|---|---|---|
| 拒否する品 | G-1〜G-8 の **135 件** | **G-1（雪・氷）＋エンチャント本の 4 件だけ** |
| 具体的な Material | — | `SNOWBALL` / `SNOW` / `ICE` / `ENCHANTED_BOOK` |
| 植物・土・バケツ・色付きバンドル・黄/橙ベッド/旗/ハーネス・焼き魚・シチュー・シュルカーボックス・バニラポーション・無限成長資源 | 拒否 | **非承認。実装しない（残留リスク §16.10）** |
| EC-02 日次上限 | 今回なし | **今回なし（不変）** |
| 固定トレーダー7人・ミニオン | 対象外 | **対象外（不変）** |

「雪と本だけ」なので、**雪ブロック→雪玉の循環は売却側で閉じ、エンチャント本はサーバーショップの 3 経路と闇市で閉じる**。他の候補は今までどおり売れる。

### 16.2 実装したポリシー（正本）

`distribution/config/buyback-policy.yml`（新規・単一の正本）

```yaml
version: 1
mode: denylist
deny-exact: [SNOWBALL, SNOW, ICE, ENCHANTED_BOOK]
deny-suffix: []
allow-exact: []
allow-suffix: []
conformance: ...   # 単体テスト専用（実行時は読まない）
```

- 実行時に `plugins/<name>/` へ写しを作らない（`saveResource` しない）。**jar と設定がずれない**。
- **fail-closed**: リソース欠落・空・未知の `mode`・パース不能・denylist が空 → **全拒否**。
- **正常時は 4 件だけ拒否**。他の Material は明示的に許可（勝手に増やさない）。
- 起動ログ: 正常 `buyback policy mode=denylist deny-exact=4 deny-suffix=0 source=jar` / 異常 `buyback policy is fail-closed: ...`。

### 16.3 変更ファイル

| 種別 | ファイル | 内容 |
|---|---|---|
| 新規 | `distribution/config/buyback-policy.yml` | 正本（4 件） |
| 新規 | `fugu-server-shop/src/main/java/dev/fugu/servershop/BuybackPolicy.java` | 純粋クラス（Bukkit の YAML だけ使用） |
| 新規 | `fugu-villager-bridge/src/main/java/dev/fugu/villager/BuybackPolicy.java` | 同一実装（package だけ違う） |
| 新規 | `fugu-server-shop/src/test/java/dev/fugu/servershop/BuybackPolicyTest.java` | 8 テスト |
| 新規 | `fugu-villager-bridge/src/test/java/dev/fugu/villager/BuybackPolicyTest.java` | 8 テスト（同一内容） |
| 変更 | `fugu-server-shop/build.gradle.kts` | `processResources` で正本を jar へ同梱＋欠落時は build 失敗 |
| 変更 | `fugu-villager-bridge/build.gradle.kts` | 同上 |
| 変更 | `ShopPurchaseService.java` | 売却 3 経路に判定（`begin` 後・受取/鋳造前）。拒否ログ |
| 変更 | `ShopGui.java` | 買取モードの lore を既存の「買取  不可」分岐へ |
| 変更 | `FuguServerShopPlugin.java` | ポリシー読込・起動ログ |
| 変更 | `TraderSellService.java` | `buybackAll` のときだけ判定（`removePlain` の前）。拒否ログ |
| 変更 | `VillagerTradeGui.java` | 闇市の売却タブ一覧から拒否品を除外 |
| 変更 | `FuguVillagerBridgePlugin.java` | ポリシー読込・起動ログ・`buybackPolicy()` |

**触っていない**: `ShopPricing.java`、`config.yml`、`traders.yml`、`oracle-base.csv`、`generate-oracle-prices.py`、`fugu-core-*`、`fugu-minion-bridge`、`fugu-sign-shop`。

### 16.4 判定の適用箇所（実在する全売却経路）

| # | 経路 | メソッド | 拒否のタイミング | 拒否時 |
|---|---|---|---|---|
| 1 | サーバーショップ GUI 一覧クリック | `ShopPurchaseService.trySell` | `begin()` 直後（価格読取・個数集計の前） | メッセージのみ。アイテムもコインも動かない |
| 2 | サーバーショップ GUI インベントリクリック | `trySellPlayerSlot` | ポーション／コンテナ／バッグの既存分岐の後、`takeFromSlot` の前 | 同上。**バッグ売却（BUNDLE）は既存処理のまま** |
| 3 | `/shop sell <item> [qty]` | `sellByCommand` | 数量検証の後、価格取得の前 | 同上 |
| 4 | 闇市 売却タブ（表示） | `VillagerTradeGui.populateSellAll` | 一覧を作るとき | 拒否品は**一覧に出ない**（54 枠の無駄も減る） |
| 5 | 闇市 売却（強制経路を含む） | `TraderSellService.sell` | `def.buybackAll()` かつ `removePlain` の前 | 「このアイテムは買取対象外です」。アイテムは残る |
| 6 | 固定トレーダー7人 | `TraderSellService.sell`（`findBuyback`） | **判定しない（従来どおり）** | 変更なし |
| 7 | ミニオン自動売却 | `fugu-minion-bridge` | 対象外 | 変更なし |

**順序の意図**: 2 は既存の拒否（Fugu ポーション・中身入りコンテナ・中身入りバッグ・空バッグの専用価格）を**先に**通す。ポリシーはその後に置き、既存仕様を弱めない（T-3）。

### 16.5 実装形態の判断（記録）

| 判断 | 採用 | 理由 |
|---|---|---|
| 正本の置き場 | `distribution/config/buyback-policy.yml` 1 ファイル | `distribution/prices/` と同じ共有物の場所。編集は 1 か所だけ |
| jar への入れ方 | 両モジュールの `processResources` で `from(rootProject.file(...))` | 新モジュール・Core 変更・shade 変更が不要。両 jar に**同一バイト**が入る（実測: 3 か所とも SHA256 `E35CCC73…`） |
| 欠落時の安全 | `processResources.doFirst` で存在チェック→**build 失敗** | 黙って「ポリシー無し jar（全拒否）」を配らない。**実測で BUILD FAILED を確認** |
| 判定クラス | 各モジュールに**同一実装をコピペ**（package だけ違う） | Core 共通化は G3 が必要。新モジュールは shade と stage の変更が要る。4 件・約 200 行ならコピペの方が安全で小さい |
| 実装ずれの検出 | 正本の `conformance:` 表を**両モジュールのテストが同じように読む** | 片方の実装だけが変わると、そのモジュールのテストが落ちる（期待値をテスト側に二重に書かない） |
| 実行時コピー | しない（jar のリソースを毎回読む） | `plugins/` に古いリストが残らない。ステージ処理の追加も不要 |

### 16.6 fail-closed の運用（重要）

- 正本が**欠落・破損・空・未知 mode** のときは、**サーバーショップの買取と闇市の買取が全停止**する（7 人は動く）。これは T-5 の設計どおり。
- 復旧は「jar を正しいものに戻す」。`plugins/` の設定ファイルを直す運用ではない。
- 起動ログに必ず 1 行出る。実機確認ではこの行を evidence に残す。

### 16.7 単体テスト・ビルド結果（2026-11-14）

実行:
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-server-shop:test :fugu-villager-bridge:test `
  :fugu-server-shop:build :fugu-villager-bridge:build --no-daemon
```

| モジュール | テスト | 結果 |
|---|---|---|
| `fugu-server-shop` | `BuybackPolicyTest` 8 / `ShopBuybackTest` 6 / `ShopPotionRulesTest` 6 / `ShopSearchTest` 5 / `ShopSpreadTest` 5 / `ShopTradeLogDecisionTest` 2 | **32 件 0 失敗** |
| `fugu-villager-bridge` | `BuybackPolicyTest` 8 / `TraderCatalogTest` 5 / `TraderRestockServiceTest` 1 / `VillagerPricingMathTest` 2 / `VillagerTradeLogDecisionTest` 3 / `VillagerVanillaAdjustMathTest` 3 | **22 件 0 失敗** |
| 合計 | — | **54 件 0 失敗 / 0 エラー** |
| build | 両モジュール | **BUILD SUCCESSFUL** |

- 追加したテストの観点: 同梱ポリシーが**4 件だけ**拒否／非承認候補（葉・草・バケツ・バンドル・シュルカー・ポーション・土系・アメジスト・焼き魚）が**許可**／`conformance` 表の一致／欠落・空・未知 mode・壊れた YAML が**全拒否**／小文字・前後空白の正規化／suffix 規則（`_BUCKET` が `BUCKET` を巻き込まない）／allowlist モードの動作。
- 注意: PowerShell 5.1 は Gradle の deprecation 注意（stderr）を `NativeCommandError` として扱い、**見かけ上 exit code 1** になる。`cmd /c` 経由では **exit 0**、ログも `BUILD SUCCESSFUL`。既知の環境挙動（NEXT-CONTEXT §2）で、テスト失敗ではない。
- 成果物（参考値。再ビルドで変わる）: `FuguServerShop-0.1.0-SHOP.jar` SHA256 `939334548D1084CC7A915FB4B179C7E3B67C9728DBB5FE7A6FEA796FC03E4F5A` / `FuguVillagerBridge-0.1.0-VILLAGER.jar` SHA256 `A650D6A39A2552456014D072A7BCA7059E09CC4060BF432CFF1D8278046DCB18`。
- 両 jar 内の `buyback-policy.yml` は**正本と同一バイト**（2,252 bytes / SHA256 `E35CCC7364A5AE3497646150D1480FCD1167E0298CB3015B00A6CEDF4AE13621`）。

### 16.8 GUI・文言

| 場所 | 変更 |
|---|---|
| サーバーショップ 買取モードの一覧 lore | `q.sellMinor() > 0` に `buybackPolicy.allows(...)` を足し、既存の「**買取  不可**」表示（DARK_GRAY）へ落とす。**新しい文言は追加していない** |
| 拒否メッセージ | 既存の `ShopTexts.cannotSell()`（「この品は買い取れません」）と、闇市の既存「このアイテムは買取対象外です」を再利用。新規文言なし |
| 買取モードの見出し「なんでも買取」 | **未変更**。4 件は売れないので実態と少しずれる。**文言: デザイン待ち**（このバッチでは触らない） |
| 配置・色・アイコン | 変更なし（デザイン領域に踏み込まない） |

なお、今回の 4 件はサーバーショップのカタログ（`config.yml` の categories）に含まれないため、**一覧 lore の見た目は実質変わらない**。分岐だけ将来の追加に備えて入れてある。

### 16.9 実機確認（2026-11-14 独立検証 完了）

新規使い捨て環境（Paper 26.2-87、port 11332、新規 world/DB、`fugubot1` のみ）で実施。`buyback-policy` 相当のシナリオを Temp 側に置き、リポジトリのシナリオは追加していない。

| # | 確認 | 結果 |
|---|---|---|
| 1 | 起動ログに `buyback policy mode=denylist deny-exact=4 deny-suffix=0 source=jar` | **PASS**（両プラグイン各 1 行） |
| 2 | 雪玉を GUI インベントリから売却 → 拒否、アイテムが残り、コインが増えない | **PASS**（`path=gui_slot`、個数 3→3、残高不変） |
| 3 | `/shop sell snowball 2` → 拒否（4 品とも） | **PASS**（`SNOWBALL`/`SNOW`/`ICE`/`ENCHANTED_BOOK` 各 2 個で拒否。sell 行 0、残高不変） |
| 4 | 闇市の売却タブに雪玉・エンチャント本が出ない。強制経路でも拒否 | **PASS**（タブは 4 品非表示、DIRT のみ。強制経路は stale GUI + reload で拒否） |
| 5 | エンチャント本を GUI インベントリから売却 → 拒否。闇市でも拒否 | **PASS**（Material 判定。plain `ENCHANTED_BOOK` で GUI 一覧 lore「買取 不可」＋クリック拒否、闇市タブ非表示。`stored_enchantments` 付きは RCON の give 構文が通らず未実施だが、判定は Material 名で先行する） |
| 6 | `SNOW_BLOCK` は売れる（1.60）。`/shop buy` も従来どおり | **PASS**（一覧 +1.60、`/shop sell` +3.20/2個。`/shop buy` 自体は今回の検証手順では未使用） |
| 7 | 許可品が各経路で従来どおり売れる | **PASS**（GUI 一覧 `SNOW_BLOCK`、GUI インベントリ `DIRT`、`/shop sell` `DIRT`/`WHEAT`/`SNOW_BLOCK`、闇市 `DIRT`。買取拒否は 4 件のみ） |
| 8 | 固定トレーダー 7 人（例: 食料品の APPLE 買取）が従来どおり | **PASS**（起動時 8 人ロード、食料品 APPLE +8.00） |
| 9 | 拒否時に `item_trade_log` に sell 行が増えない。サーバーログに `buyback refused material=... path=...` | **PASS**（GUI 一覧・GUI インベントリ・コマンド・闇市で確認） |
| 10 | 雪ブロック 2304 購入 → クラフト → 雪玉売却が全部拒否（コイン増加 0） | **部分**: 雪玉の売却拒否は 3 経路で確認。2304 個の購入→クラフト反復は未実施（GUI 一覧の拒否で循環は閉じる）。**この項目は完了条件 §12 の必須項目ではない** |

- 2 回連続 PASS（8/8、8/8）と evidence（jar SHA256・起動ログ・2 回の結果・失敗）は [20261114-b132-buyback-verification](../../distribution/spikes/evidence/live-test/20261114-b132-buyback-verification/) に保存。
- ポリシー欠如（ServerShop）/ 破損（Villager）は **買取全停止**、7 人は従来どおり。正常 jar と元 `traders.yml` に戻した後の sanity も PASS。
- **CLOSED（統合担当が検収、2026-11-14）**。コード・設定ポリシーはこの検証で変更していない。

### 16.10 残存リスク（正確に）

| # | 内容 | 状態 |
|---|---|---|
| R-1 | **非承認候補は未実装**。葉/草/花/苗木/ツタ（8.00/個）、土→農地/道/菌糸/ポドゾル（33 倍）、液体バケツ（+36.80/回）、色付きバンドル（3.3 倍）、**シュルカーボックス（+717.69/回）**、黄/橙ベッド・旗・ハーネス、焼き魚（1.33 倍）、シチュー、**バニラポーション 4 種（約 7〜8 倍）**、アメジスト/ドリップストーン/ハチミツ/樹皮 | **依然として売れる**（ユーザー非承認） |
| R-2 | EC-02 の日次上限なし | 不変（残存リスクとして維持） |
| R-3 | エンチャント**本**は閉じたが、**エンチャント付き装備**のボーナス買取（最大 2,000/個 + 売値）は残る | 今回は対象外（B-131 / B-102 の範囲） |
| R-4 | 7 人の固定トレーダーはポリシーを通さない | 設計どおり（`APPLE`・`AMETHYST_SHARD` も今回は非承認なので全経路で売れる） |
| R-5 | 未発見のレシピ循環（CSV の `category` 既定値 569 行） | B-102 の価格再設計まで残る |
| R-6 | 本番 DB は価格 CSV 未シード | EC-01 の本番確認は B-092 以降の別作業 |
| R-7 | ポリシーが壊れると買取が全停止する（fail-closed） | 設計どおり。起動ログで検知。復旧は jar を戻す |

### 16.11 このバッチの現在地

- 判定: **CLOSED（2026-11-14）**。
- 実装: **完了（4 Material）**。単体テストと build: **PASS**。
- 実機: **独立検証で 2 回連続 PASS（8/8、8/8）**。新規使い捨て環境、`fugubot1` のみ。ポリシー欠如/破損の全停止、闇市の強制経路、正常復帰も PASS。
- 証拠: `distribution/spikes/evidence/live-test/20261114-b132-buyback-verification/`。
- コミット: **未実施**（指示待ち）。`distribution/resourcepack/FuguGachaTickets.zip` はコミット時に外す。
- 本番・実 DB・`playerdata`・`bags.yml`・秘密・既存検証サーバー: **触っていない**。

### 16.12 進捗投稿（2026-11-14）

- 実行検討: `progress-report.ps1` の dry-run を実施。`-Scenario buyback-policy` は証拠が標準の `YYYYMMDD-HHMMSS-<scenario>.json` 形式ではなくサブディレクトリにあるため発見できない。**5 つの実証拠 JSON を `-Run` で明示**して素材を確認した（`runA` / `runB` / `failclosed` / `force` / `restored`）。
- 送信: **保留（未送信）**。この作業 worktree には `secrets/progress-report/` が無く、`KIMI_API_KEY` / `FUGU_WEBHOOK_DEV` / `FUGU_WEBHOOK_FRIENDS` も未設定のため、Kimi 生成も Discord 投稿もできない。**偽装せず保留**。CLOSED 判定は維持する。
- 参考: レポートは計画書の `## 13. 結果` を拾わず（`## 結果` のみ）、goal/result が空になる。実投稿するときは main workspace の secrets と、必要なら見出しの調整が要る。



# B-238: 導線再編 Wave C — 初期スポーン街アンロック連動 × `/shop` 4 商人への全 3D 設備集約＆解放連動ハイブリッド購入導線

> **監査指摘を反映した修正版**: `C:\Users\12100f\Desktop\監査\B-238-NAVIGATION-WAVE-C-TRADER-3D-CATALOG-AND-UNLOCK.md`

- **作成日**: 2026-12-12
- **状態**: `計画`（ユーザーヒアリング全項目確定・実装未着手）
- **ブランチ / Worktree**: `feat/b236-navigation-waves` / `[fugu-wt]/wt-b236-navigation-waves`（実装着手時は独立ブランチ `feat/b238-navigation-wave-c` 分離可）
- **レーン ID**: `ses-b236-navigation-waves`
- **本計画フェーズ対象**: `docs`（計画書作成のみ。`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・実装コード・本番・`pins.json` 未接触）
- **実装フェーズ対象モジュール（予定）**:
  - `fugu-core-api`（必要時のみ：3D 設備カタログ提供用軽量 SPI `PlaceableCatalogProvider` または既存サービス参照）
  - `fugu-villager-bridge`（4 商人 `blocks` / `potion` / `food` / `weapons` への全 3D 設備ラインナップ集約・100% SINK 定価販売・値切り＆転売封鎖）
  - `fugu-lounge`, `fugu-fishing`, `fugu-market`, `fugu-combat`（および合流後 `fugu-cooking`, `fugu-tv`：専用 UI 内購入ボタンの `TraderStateService#isUnlocked` 連動＆未解放時の街案内表示）
  - `fugu-companion-client` / `fugu-companion-fabric`（未解放時の購入ボタンツールチップ／案内表示の文言対応が必要な箇所のみ最小更新）

---

## 1. 状態・位置づけ

導線再編 4 ウェーブの第 3 弾（Wave C）。
これまで 3D 設置家具・アトリエ設備の購入導線は、「禁断の錬金炉＝薬屋リラ」「ラウンジ卓＝`/lounge`」「水槽・魚拓＝`/fish`」「壁掛け株価ボード＝`/kabu board buy`」「調理器具＝`/cook`」「テレビ＝`/tv`」とモジュールごとに完全に分散しており、プレイヤーが「このサーバーにどんな 3D 家具・設備があって、どこで買えるのか」を一望できなかった。

ユーザー確定方針に基づき、**① 初期スポーンの街での現地アンロック対象は「9 商人（`/shop`）」のみに絞る（他機能は初期から遠隔 OK、街には無料の共用 3D 卓・共用 TV・案内所を設置）**、**② 全 3D 設置設備を世界観に沿って 4 人の商人（建築士トビ・薬屋リラ・食料品マロン・武器屋ガルド）の売場へ集約する**、**③ 街で該当商人に話しかけて解放した後は `/shop` でも各専用 UI 内の購入ボタンでも両方そのまま買える「解放連動ハイブリッド」にする** という統一空間・買い物導線を確立する。

### 既存バッチとの前後・並列関係
- `B-185`（料理 5 器具）、`B-234`（Fugu TV 3 サイズ）、`B-235`（3D フグ人生ゲーム卓）とは `SoftDep`（プラグイン有効時のみ動的商品登録）で疎結合に接続するため、本バッチが先でも後でもコンパイル依存ゼロで安全に合流できる。
- `B-222` 経済・商人監査修正バッチと `fugu-villager-bridge` が重なる場合は、`fugu-coord.ps1 status` で順次実行する。

---

## 2. ゴール / 非ゴール

### ゴール（ユーザー確定仕様）
1. **4 商人（トビ・リラ・マロン・ガルド）への全 3D 設置設備ラインナップ集約**:
   - `traders.yml` の実トレーダー ID と 100% 整合する以下の分担で、`/shop`（`TraderShopScreen` および 54 枠代替 GUI・`/shop search` 横断検索）に全 3D 設置設備を陳列する：

   | 担当商人（`traders.yml` ID） | ジャンル | 陳列する 3D 設置家具・設備ラインナップ | 販売価格（現行正本値維持・100% SINK） |
   |---|---|---|---|
   | **建築士 トビ** (`blocks`) | 建材＆3Dインテリア総合 | ・3D ビリヤード台（3色）<br>・3D ダーツボード<br>・2×2 八角カードテーブル<br>・3×2 専用楕円ポーカーテーブル<br>・3×2 欧州ルーレットテーブル<br>・3×2 ブラックジャックテーブル<br>・3×2 フグ人生ゲーム卓（`B-235` 合流時）<br>・Fugu TV 3 サイズ（`1×1` / `3×2` / `4×3`・`B-234` 合流時）<br>・生きているガラス水槽 ＆ サイズ比例魚拓フレーム<br>・リアルタイム壁掛け株価ボード（`1×1` / `2×2` / `4×4` / `6×2` / `2×6`） | ・ビリヤード: `15,000 C`<br>・ダーツ: `5,000 C`<br>・カード卓: `8,000 C`<br>・ポーカー/ルーレット/BJ/人生ゲーム卓: 各 `20,000 C`<br>・TV: `5,000` / `15,000` / `30,000 C`<br>・水槽: `5,000 C` / 魚拓: `1,500 C`<br>・株価ボード: `fugu-market` 現行設定定価 |
   | **薬屋 リラ** (`potion`) | 霊薬＆錬金工房 | ・2×2 専用 3D「禁断の錬金炉」（`B-199` 実装済・維持） | `5,000 C`（既存維持） |
   | **食料品 マロン** (`food`) | 食材＆調理器具 | ・3D 鉄フライパン / 3D 檜まな板＆包丁台 / 3D レンガ石窯オーブン / 3D 喫茶・スイーツ台 / 3D 囲炉裏・燻製器（`B-185` 合流時自動出現） | フライパン `500 C` / まな板 `500 C` / 石窯 `800 C` / 喫茶台 `400 C` / 囲炉裏 `600 C` |
   | **武器屋 ガルド** (`weapons`) | 武器＆訓練設備 | ・設置型 訓練かかし（`fugu-combat`） | `fugu-combat` 現行設定定価 |

2. **「解放連動ハイブリッド」購入ルール**:
   - 初期スポーンの街で該当商人 NPC（例：建築士トビ）を右クリックして `TraderStateService#unlockTrader` が完了したプレイヤーは、**① `/shop` のトビの購入棚** と **② 各専用 UI（`/lounge`・`/fish`・`/kabu`・`/cook`・`/tv`）内の既存購入ボタン** の **両方からいつでも直接購入できる**。
   - 該当商人が **未解放** のプレイヤーが専用 UI 内の購入ボタンを押した場合（または購入タブを開いた場合）は、コインを引き落とさず **`「初期スポーンの街にいる『建築士 トビ』に話しかけると購入が解放されます！」`**（設定された街スポーン座標がある場合は座標案内付き）を通知する。
3. **初期スポーン街の共用フリー設備運用サポート**:
   - OP が初期スポーンの街に設置した共用 3D ラウンジ卓・共用 Fugu TV・設置 Jukebox は、商人を未解放の初参加プレイヤーでも **その場で右クリックして無料試遊・同時視聴できる** 状態を維持する（購入のみ商人解放連動、現地プレイは初期から全員開放）。

### 非ゴール（今回やらないこと）
- 9 商人以外の機能（ログイン報酬・Jobs・戦闘・ハント・レイド・ガチャ等）への現地ロック追加（ユーザー確定により 9 商人のみ現地解放）。
- 10 人目の新規商人モデル作成（既存の建築士トビ `blocks` をインテリア総合商人に拡張することで世界観とコストを最適化する）。
- 各 3D 設備の既存価格や個人設置上限数の変更（すべて現行バッチで確定済みの価格・上限値を 100% そのまま参照する）。

---

## 3. ロックした判断（経済不変条件・アーキテクチャ・安全契約）

1. **経済破綻ゼロ契約（100% SINK 定価固定・値切り＆好感度割引除外・転売封鎖）**:
   - 商人の通常商品にはティア割引（最大 8%）と AI 交渉割引（`TraderHaggleService`）が存在するが、**3D 設置設備アイテムを割引対象にすると「専用 UI の定価」と「`/shop` の割引価格」に二重価格が生じる**。
   - そのため、3D 設置設備カテゴリの商品は **`fixed-sink-price: true`（ティア割引 0%・AI 値切り対象外・日次在庫制限なし、ただし個人設置上限や所持警告知は表示）** として扱い、`/shop` と各専用 UI の価格を 1 minor の誤差もなく完全一致させる。
   - 購入代金は全額 `postSinkChargeAsync`（100% SINK・`item_trade_log` Oracle 非汚染）で処理し、購入した全 3D 設備アイテムは全 9 商人・ミニオン自動売却での買取を完全拒否する。
2. **コンパイル非結合（`PotionSoftDep` パターンの横展開）**:
   - `fugu-villager-bridge` から `fugu-lounge` / `fugu-fishing` / `fugu-market` / `fugu-combat` / `fugu-cooking` / `fugu-tv` への硬い Gradle 依存は作らず、`fugu-core-api` の軽量 SPI（または `PotionSoftDep` と同じサービスレジストリ経由の動的解決）で商品一覧・定価・`ItemStack` ファクトリを取得する。
   - 逆方向（`fugu-lounge` 等 → 商人解放判定）も `fugu-core-api` 既存の `TraderStateService#isUnlocked(PlayerId, traderId)` のみを参照し、`TraderStateService` 未登録環境（単独モジュール単体テストや `FuguVillagerBridge` 無効時）では既存テストを壊さないよう設定フラグ（既定：サービス稼働時は厳密検査、サービス不在時はフォールバック許可）で安全に扱う。
3. **満杯インベントリ＆Write-Ahead 配送保護（`B-222` 基準）**:
   - `/shop` で 3D 設備を購入した際にインベントリに空きがない場合は購入前に拒否（または郵便 `Entitlement` 安全配送）し、アイテム消失や地面ドロップによる他人横取りをゼロにする。

---

## 4. 手順 / レーン分割（並列非重複）

1. **Wave C-0（薄い共通契約・必要な場合のみ `fugu-core-api`）**:
   - 各 3D 設備プラグインが自分の販売可能設備（`itemId`, `assignedTraderId` [`blocks`/`potion`/`food`/`weapons`], `displayName`, `priceMinor`, `lore`, `createItemStack(Player)`）を公開する軽量 SPI `TraderEquipmentProvider` を `fugu-core-api` に定義する。
2. **並列実装レーン**:
   - **Lane C1（`fugu-villager-bridge` — 4 商人棚統合＆検索・定価 SINK 決済）**:
     - `TraderCatalog` / `ShopCompanionBridge` / `ShopHubGui` / `TraderSearch` / `VillagerPurchaseService` に `TraderEquipmentProvider` 動的収集商品を統合。
     - `/shop search テレビ` `/shop search ルーレット` `/shop search 水槽` `/shop search フライパン` 等で該当商人が即ヒットするようにし、ティア割引・AI 値切り除外ガードと単体テストを実装する。
   - **Lane C2（`fugu-lounge`, `fugu-fishing`, `fugu-market`, `fugu-combat` — 専用 UI 購入の解放連動）**:
     - 各プラグインの `TraderEquipmentProvider` 登録と、専用 UI / コマンド購入時の `TraderStateService#isUnlocked` 検査（トビ=`blocks`、ガルド=`weapons` 等）＆未解放時の日本語案内メッセージを実装する（`B-185` 料理＝`food`、`B-234` TV＝`blocks` も合流時に同じ 1 クラス実装で自動接続）。

---

## 5. 完了条件（品質ゲート＆証跡規律）

1. **単体テスト＆ビルド完全通過**:
   - 触った全モジュールの `./gradlew ... test --rerun-tasks --no-daemon` が 100% PASS。
   - 単体テストで ① `/shop` 価格と各専用 UI 価格の完全一致（ティア 4・最大 haggle 状態でも 3D 設備が割引されないこと）、② 未解放時の購入拒否＆残高非減少、③ 解放後の `/shop`・専用 UI 双方での購入成功＆Oracle ログ非汚染、④ 購入した 3D 設備の商人売却拒否が証明されていること。
2. **独立 Read-Only コードパトロール合格**:
   - `docs/audits/YYYY-MM-DD-B-238-patrol.md` にて **`P0=0 / P1=0`**。
3. **検証スロット 2-Bot ＆ 実クライアント検証 2 回連続 PASS**:
   - 新規シナリオ `b238-trader-3d-unlock-catalog`（未解放プレイヤーが `/lounge` 購入試行→トビ案内で拒否 → 街のトビ NPC 右クリックで解放 → `/shop` トビ棚および `/lounge` 双方から 100% SINK 購入成功）**2 回連続 PASS**（`fuguVia=0`）。
   - 実クライアント OpenGL で `TraderShopScreen`（建築士トビの 3D 設備陳列・`/shop search` 検索ヒット・未解放時の案内表示）を撮影し、`docs/audits/YYYY-MM-DD-B-238-evidence-shots/` 保存＆Visual QA `P0=0 / P1=0`。

---

## 6. 実装チャットへの依頼文（着手用テンプレート）

```text
最新の AGENTS.md・docs/NEXT-CONTEXT.md・docs/batches/B-238-NAVIGATION-WAVE-C-TRADER-3D-CATALOG-AND-UNLOCK.md を読み、fugu-coord.ps1 status と check-main-clean を確認したうえで、専用 worktree 上で B-238（導線再編 Wave C：TraderEquipmentProvider SPI による建築士トビ・薬屋リラ・食料品マロン・武器屋ガルドへの全3D設置設備集約、100% SINK 定価固定＆値切り/転売封鎖、および TraderStateService#isUnlocked 連動ハイブリッド購入導線）を実装し、単体テスト全PASS・独立パトロール・2-Bot＆実クライアント検証2回連続PASSまで完了させてください。本番環境・pins.json・docs/STATUS.md・docs/NEXT-CONTEXT.md には触れないでください。
```

# B-131 ENCHANT SAFETY — PC-03 / PC-04 / PC-05 / PC-01 / PC-02 / PC-06

状態: **B-131-A（PC-05 / PC-01 / PC-02 / PC-06）、B-131-B（PC-03 / PC-04、ユーザー選択値）、Piercing / Efficiency AoE、Riptide（緩い12.0 b/t / 5 tick）、Silk設置移動追跡・ダブルチェスト・Infinity瓶、Sweeping再帰ガード、Fire/Frostの合計上限、爆発復元の次tick配布を実装・単体テストPASS（2026-11-14）。ライブ未実施・未コミット。B-131全体は CLOSED ではない。mainOffProduct の softCap clamp はユーザーが拒否したため未導入（効果出口で制御）。**  
親: 統合監査 `08-selected-critical-fix-plan.md` の Batch A（`C:\Users\12100f\.opencode\plan\fugu-total-audit-2026-11-14\`）  
対象モジュール: `fugu-enchant-bridge`（単独所有。A内は逐次）  
関連: [B-132](B-132-BUYBACK-GATE.md) / [B-133](B-133-RAID-SAFETY-GATE.md)

---

## 1. ゴール

1. 先行実装する4件（Thorns、Infinity、爆発、Silk）を先に塞ぐ。
2. ユーザー承認後、PC-03/PC-04 の**全11効果・全8個の `0=無制限` cap** を安全側にする。**`mainOffProduct` の両手積はユーザーが残すと決定**（2048×2048=4,194,304 のまま）。softCap clamp は導入せず、各効果の出口でロック値に止める。long→int のキャストだけをガードする。
3. 触ったモジュールの単体テストと、新規ライブシナリオを**同一ビルドで2回連続PASS**。
4. 危険検証は**新規の使い捨て環境**だけで行い、実DB・`playerdata`・`bags.yml`・本番に触れない。
5. 結果（PASS/FAIL、証拠、残存リスク）をこの計画書へ追記する。実装者は自分のPASSを単独で確定しない。

## 2. 非ゴール

- エンチャントの最大レベル、ガチャの抽選仕様・景品プールの変更。
- Protection 系・Thorns の**加算式**の変更（Thorns の反射率はユーザー決定どおり500%を維持）。
- 既に clamp 済みの効果の再設計（Efficiency / Quick Charge / Piercing / Multishot / Loyalty / Channeling / Luck of the Sea など）。
- RQ-06 Riptide、PC-07 以降、RQ / MD / CT / EC / CB の他ID。
- 価格表（B-102）、経済、レガシー、レイド。
- デザイン（見た目・GUI配置・色・文言・サイト・素材）。
- 本番配備、B-092、stage スクリプト、manifest、BOM、backup。
- 監査 02 の全164件の一括修正、docs 全体の棚卸し。
- `mainOffProduct` の積を `softCap` 以下にする共通clamp（**ユーザーが明示的に拒否**）。
- 1tick 512個の追加ドロップ制限（**ユーザーが「導入しない」と選択**）。
- `depth_strider` の変更（**ユーザーが「変更しない」と選択**）。
- ~~Riptide の上限変更~~ → 2026-11-14 にユーザー選択（**12.0 b/t / 5 tick / メインハンドのみ**）で実装済み（§21）。落下ダメージ無効化はユーザー未選択のため追加しない。

## 3. ロックした判断

### 3.1 ユーザー決定（変更禁止）

| # | 判断 | 内容 |
|---|---|---|
| L-1 | Thorns | **500%反射を維持**する（`thorns-reflect-percent-at-max: 500.0` を下げない）。反射ダメージは **THORNS 由来を無視**し、**再帰深度は1**。ユーザーが選んだ値であり、実装者が100%以下へcapしてはいけない。 |
| L-2 | Infinity | free-use は**消費アイテムのみ返却**。**ブロック・コンテナ・バケツは返却しない**。コンテナの中身を clone しない。 |
| L-3 | Silk | **バニラのシルク対象のみ**。**プレイヤー設置→破壊ではチケット抽選をしない**。許可リストで任意ブロックを広げない。 |
| L-4 | PC-03 の進め方 | 全効果・全capを**現状と候補の表**にし、**ユーザー承認後に実装**。2026-11-14 に全値を承認済み（§18〜§19）。**承認値以外を入れない**。 |
| L-5 | 実施単位 | 上記と爆発を**1モジュール内で順次**に実施。`fugu-enchant-bridge` を複数エージェントで同時編集しない。 |
| L-6 | 検証環境 | 危険検証は**新規の使い捨て環境**。実DB・`playerdata`・`bags.yml` をコピー・再利用しない。既存の検証サーバーを使わない。 |

### 3.2 この計画でロックした技術判断（ユーザー決定ではない）

| # | 判断 | 理由 |
|---|---|---|
| T-1（**ユーザーにより撤回**） | `mainOffProduct` の戻り値を `softCap` で clamp し、long→int 前に `Integer.MAX_VALUE` で clamp | 当初案。**2026-11-14 のユーザー決定で softCap clamp は不採用**。両手積 4,194,304 は残す。long→int のキャスト前だけ `Integer.MAX_VALUE` でガードする（T-1'）。 |
| T-1' | `mainOffProduct` は積のまま。`(int)` キャスト前に `Integer.MAX_VALUE` でガードし、全11効果の出口でロック値にclamp | ユーザー選択。2048×2048=4,194,304 の既存仕様を維持しつつ、負値反転・int切捨てだけを防ぐ。 |
| T-2 | 爆発は `BlockExplodeEvent` / `EntityExplodeEvent` の両方で、復元対象を `blockList` から除去し `setType(AIR, false)` で消す | 除去だけではブロックが残って複製になる。`setYield(0)` は爆発全体に効くので使わない。`setDropItems` は爆発イベントに存在しない。 |
| T-3 | cap が未設定・不正・負値のときは**安全側の既定**へフォールバックし、無制限にしない | fail-open を作らない。ただし**新しい数値は承認後**に入れる。 |
| T-4 | 判断に迷う返却・抽選は**増やさない** | 「増殖より損失を選ぶ」。Infinity は返却しない、Silk は抽選しない。 |
| T-5 | `chestProcChance` は 1.0 で clamp（上限正規化のみ） | 確率の新規値は入れない。100%超を許さないだけ。 |

## 4. ロック解除が必要なユーザー承認

| ゲート | 承認するもの | 承認前にやってよいこと | 承認前にやってはいけないこと |
|---|---|---|---|
| **G1（2026-11-14 承認済み）** | PC-03/PC-04 の**全11効果・全8capの値**（ユーザー選択値は §18〜§19）。`mainOffProduct` の clamp は**不採用** | 承認後、B-131-B の実装と単体テストまで | 承認値を実装者が変更すること、承認されていない追加の数値・1tick 512制限の導入 |
| G2（都度） | プレイヤーに見える仕様変更（反射率、返却対象、シルク対象の追加） | 監査で決まった範囲の実装 | 決定済みの値を実装者の判断で変更 |
| G3（都度） | 数値（上限、tick、roll、半径、倍率）の追加・変更 | 表の提示 | 仮置き・独断の数値投入 |

**G1 の候補表に載せる列（必須）**: 効果/capキー、現状のコード経路、現状既定値、候補値、その根拠、最大レベル時の影響、テスト方法、ロールバック。候補値が未記入の間は「未承認」と明記する。

## 5. 正確な対象IDと成立条件

| ID | 重要度 | 正確な成立条件（要約） | 修正の柱 | 受入 |
|---|---|---|---|---|
| **PC-03** | P0 | 同じエンチャントがメイン/オフの両手にあり、両方の soft レベルが高い。かつ該当 cap が `0`（無制限）。`offhand` はツールでなくてよい。**本番configの実値は未確認**（リポジトリ既定は0）。 | **`mainOffProduct` clampはユーザーが拒否**。全capの正値化、全効果の出口clamp、intキャストガード | VP-01 |
| **PC-04** | P1（PC-03と同根） | Fortune / Looting が高レベルで `fortune-rolls-cap: 0` / `looting-rolls-cap: 0`。 | roll上限、XP上限（1tick 512制限は導入しない） | VP-01 |
| **PC-05** | 条件付きP0 | 双方が Bridge Thorns を5部位相当で持ち発動率100%、片方の反射率が100%超、イベントがキャンセルされない、反射が前回を上回る。 | THORNS 由来の無視、深度1、自己反射の除外 | VP-02 |
| **PC-01** | P1（中身・競合はP0級） | 非クリエイティブ、ブロックアイテム、Infinity soft>0、残予算>0、返却成功。コンテナは中身ごと clone。設置ブロックの存在を確認しない。 | 返却対象の限定、設置確認、予算会計、失敗時スナップショット復活 | VP-03 |
| **PC-02** | P1 | エンチャント付き設置ブロックが爆発で壊れ、`doTileDrops=true`、yield>0、`blockList` から除去していない。 | 除去＋空気化、両イベント、中身の二重防止 | VP-04 |
| **PC-06** | P1 | Silk Touch>0 で任意ブロックを破壊。設置→再設置の反復。claim ストアを通らないチケット抽選。 | バニラ対象限定、設置判定、抽選の claim 化、確率上限 | VP-05 |

## 6. PC-03 で網羅する全11効果（現状）

> 下表は 2026-11-14 のユーザー選択値を反映した**実装済み**の内容。現状（修正前）のコード経路と最大値は §17。

| # | 効果 | 現状の機序 | 今回の修正対象 |
|---|---|---|---|
| 1 | Fortune | 積 × `fortune-rolls-cap: 0` でロールが青天井 | 出口roll上限（128）。1tick 512制限は導入しない |
| 2 | Looting | 積 × `looting-rolls-cap: 0` でドロップ/XPが青天井 | 出口roll上限（128）＋XP上限（128） |
| 3 | Sharpness | 積 × `bonus-damage-cap: 0` | 出口ダメージ上限（10240） |
| 4 | Smite | softCap `0=無制限` × `bonus-damage-cap: 0` | 出口ダメージ上限＋soft cap 2048＋intキャストガード |
| 5 | Bane of Arthropods | 同上 | 同上 |
| 6 | Impaling | 同上 | 同上 |
| 7 | Sweeping Edge | 積を softCap で割るため半径・角度が巨大化 | 出口で soft を softCap にclamp（半径8/360°） |
| 8 | Fire Aspect | `fire-ticks-cap: 0` | tick 上限400＋long計算 |
| 9 | Knockback | `knockback-cap: 0` | 強さ上限4.0 |
| 10 | Wind Burst | 積に比例 | 入力上限16 |
| 11 | Density | 積 × 落下 | 出口ダメージ上限（10240） |

**保護系の扱い**: Protection / Fire Protection / Blast Protection / Projectile Protection / Feather Falling は**加算**。Efficiency / Quick Charge / Piercing / Multishot / Loyalty / Channeling / Luck of the Sea は**既に clamp 済み**。これらを「積の修正」で巻き込まない。

## 7. PC-03 で網羅する全8個の `0=無制限` cap（現状）

| # | キー | 旧既定 | 旧意味 | 効く効果 | ユーザー選択値（実装済み） |
|---|---|---|---|---|---|
| 1 | `bonus-damage-cap` | `0` | 0 = 無制限 | Sharpness / Smite / Bane / Impaling / Density | **10240** |
| 2 | `fortune-rolls-cap` | `0` | 0 = 無制限（旧 hard 24 を撤廃） | Fortune | **128** |
| 3 | `looting-rolls-cap` | `0` | 0 = 無制限（旧 hard 20 を撤廃） | Looting（XPも同じ128） | **128** |
| 4 | `fire-ticks-cap` | `0` | 0 = 無制限 | Fire Aspect / Flame / Bane鈍足 | **400 tick（20秒）** |
| 5 | `knockback-cap` | `0` | 0 = 無制限 | Knockback / Punch | **4.0** |
| 6 | `frost-walker-radius-cap` | `0` | 0 = 半径の追加上限なし | Frost Walker | **8** |
| 7 | `soul-speed-scalar-cap` | `0` | 0 = スカラーの上限なし | Soul Speed | **1.5** |
| 8 | `swift-sneak-speed-cap` | `0` | 0 = 速度の上限なし | Swift Sneak | **0.6** |

追加のユーザー選択: Wind Burst入力上限 **16**、Sweeping Edge半径 **8** / 角度 **360°**、`smite` / `bane_of_arthropods` / `impaling` の soft cap **各2048**。`depth_strider` は変更しない。1tick 512ドロップ制限は導入しない。

**softCap 側の別枠**: `smite` / `bane_of_arthropods` / `impaling` / `depth_strider` は `soft-caps.enchants` が `0=無制限`。PC-03 の効果側で扱うが、**softCapの数値そのものは G1 の承認対象**。`thorns` の softCap は 2048 のままとし、反射率 500% を維持する（L-1）。

## 8. 対象モジュール / ファイル候補

### 8.1 本体（`fugu-enchant-bridge`）

| ファイル | 触る内容 | 担当 |
|---|---|---|
| `src/main/java/dev/fugu/enchant/EnchantHands.java` | **softCap clamp は入れない**。`productOf` の long→int ガードのみ（B-131-B） | B-131-B |
| `src/main/java/dev/fugu/enchant/EnchantBridgeConfig.java` | cap の読み取り（0/負値/不正→ロック既定、上限clamp）、Wind Burst上限、Thorns、Silk | 全ステップ |
| `src/main/resources/config.yml` | cap の既定値（G1承認後のみ）、Thorns/Infinity/Silk のキー | 全ステップ |
| `src/main/java/dev/fugu/enchant/ArmorEnchantListener.java` | THORNS 由来の無視、深度1、自己反射除外 | B-131-A |
| `src/main/java/dev/fugu/enchant/InfinityItemListener.java` | 返却対象の限定、設置確認、予算会計 | B-131-A |
| `src/main/java/dev/fugu/enchant/InfinityUses.java` | 予算（スタック分割で増えない会計） | B-131-A |
| `src/main/java/dev/fugu/enchant/PlacedEnchantSnapshotListener.java` | 爆発の `blockList` 除去＋空気化、復元失敗時の安全側 | B-131-A |
| `src/main/java/dev/fugu/enchant/ToolEnchantListener.java` | シルク対象、Fortune clamp（PC-03） | B-131-A → B-131-B |
| `src/main/java/dev/fugu/enchant/SilkMining.java` | バニラのシルク対象判定 | B-131-A |
| `src/main/java/dev/fugu/enchant/LootingEnchantListener.java` | roll / XP 上限 | B-131-B |
| `src/main/java/dev/fugu/enchant/CombatEnchantListener.java` | A: THORNSイベントを武器ヒット扱いしないガード（PC-05）。B: Sweeping / Fire / Knockback / Wind / Density / Smite 系の出口clamp（実装済み） | B-131-A / B |
| `src/main/java/dev/fugu/enchant/EnchantMaterials.java` | 追加（A）: レジストリ非依存の空気判定 | B-131-A |
| `src/main/java/dev/fugu/enchant/ExplosionRestore.java` | 追加（A）: 爆発の復元成功/失敗の処理方針 | B-131-A |
| `src/main/java/dev/fugu/enchant/PiercingBridge.java` | PiercingのsoftCap clampと16m上限（§15.5） | B-131-B' |
| `src/main/java/dev/fugu/enchant/EfficiencyMining.java` | AoEの走査予算 `scanVolume`（§15.5） | B-131-B' |

### 8.2 参照のみ（変更しない）

- `fugu-gacha` の `GachaChestListener` / claim ストア / `GachaPrizePool`（抽選仕様・景品プールは変えない）。
- `fugu-enchant-bridge` の `EnchantSoftCaps.java`（読む。数値は G1 承認後）。
- `fugu-core-*`（変更しない。claim 連携で API 追加が必要になったら**別バッチ**へ分離し、総監督に報告）。

### 8.3 テスト

既存: `EnchantHandsTest`、`EnchantSoftCapsTest`、`EnchantBridgeConfigTest`、`AquaMiningTest`、`LootingEnchantListenerTest`、`PlacedEnchantSnapshotListenerTest`。  
追加（実装済み）: `ThornsRecursionTest`、`InfinityFreeUseTest`、`SilkPlacedBlockTest`、`ExplosionRestoreTest`、`ExplosionDropQueueTest`、`CapsConfigTest`、`RiptideSafetyTest`、`PlacedBlockTrackerTest`、`DoubleChestSnapshotTest`、`SweepRecursionTest`、`FireFrostTotalCapTest`。

## 9. 実施順（1モジュール・逐次）

```
B-131-0 読み取り棚卸し（コード変更なし）
  ├ 11効果 × 8cap の対応表
  ├ 既存テストが保証していない点の列挙
  ├ PC-03/04 の候補表（G1提出）
  └ Thorns/Infinity/爆発/Silk の現状再確認
        ↓
B-131-A 決定済み分（G1不要）を順次
  1. PC-05 Thorns（500%維持、THORNS無視、深度1）
  2. PC-01 Infinity（消費アイテムのみ返却）
  3. PC-02 爆発（blockList 除去＋空気化）
  4. PC-06 Silk（バニラ対象のみ、設置破壊は抽選なし）
        ↓
G1 ユーザー承認（全11効果・全8cap）
        ↓
B-131-B PC-03/04
  1. mainOffProduct は clamp しない（ユーザー選択）。int キャストガードのみ
  2. 8cap を承認値へ
  3. 11効果を個別 clamp
  4. 単体テスト更新・追加
        ↓
ビルド → 単体 → 使い捨て環境でライブ（A → B の順、逐次）
```

**進捗（2026-11-14）**: B-131-0 の棚卸しは §17〜§19 に記入済み。B-131-A（§15.1）、B-131-B（§15.3）、Piercing / Efficiency AoE（§15.5）、Riptide 12.0/5tick（§21）まで実装・単体PASS。**ライブは未実施のため CLOSED ではない。**

**注意**:
- B-131-A と B-131-B は同じ `config.yml` / `ToolEnchantListener.java` を触る。**別ブランチ・別worktreeで同時に進めない**。A の変更を確定してから B に入る。
- A と B の差分は**同一ファイル上で順に積む**。B の着手時に A の差分を土台にし、最後に単体・ビルドで統合を確認する。A の変更を別ファイルへ逃がさない。
- G1 は 2026-11-14 に承認済み。B-131-B も実装済み（§15.3）。
- ステージ・ライブ・コミットは逐次。**この会話ではコミットしない**。

## 10. テスト

### 10.1 単体（`fugu-enchant-bridge`）

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-enchant-bridge:test :fugu-enchant-bridge:build --no-daemon
```

必須ケース:

| 対象 | ケース |
|---|---|
| PC-03 | 両手 2048/2048、2048/1、consumed 併用、`softCap=0`、`softCap=Integer.MAX_VALUE`、long→int 境界。**値の期待は G1 承認後**。 |
| PC-04 | Fortune/Looting の roll 上限、XP 上限、1tick の追加数。 |
| PC-05 | 相互、片側のみ、4部位、反射100%、キャンセル、THORNS タグ、深度超過、`attacker==victim`。 |
| PC-01 | ブロック、コンテナ（中身あり）、バケツ、設置確認、次tick競合、予算、スタック分割、返却失敗時のスナップショット。 |
| PC-02 | `BlockExplodeEvent` / `EntityExplodeEvent`、`doTileDrops` true/false、yield 0/1、コンテナ中身。 |
| PC-06 | バニラ対象、非対象、設置→破壊、未claim、抽選回数、`chestProcChance` 上限。 |

### 10.2 ライブ（新規シナリオ、各2回連続PASS）

| シナリオ | 内容 | 回数 |
|---|---|---|
| `enchant-thorns-recursion` | 2人PvPで相互Thorns、片側、4部位、反射100%、TPS・死亡・ログ | 2回連続 |
| `enchant-infinity-freeuse` | 矢/食料/ポーションは返る、ブロック/コンテナ/バケツは返らない、中身が増えない、予算 | 2回連続 |
| `enchant-explosion-drop` | 復元1個＋バニラ0個、両イベント、コンテナ中身 | 2回連続 |
| `enchant-silk-placed` | バニラ対象のみ取れる、設置→再破壊でチケット抽選なし、既存鉱石抽選は維持 | 2回連続 |
| `enchant-caps`（G1後） | 11効果・8cap を実機で1回ずつ。**419万ループの再現はしない** | 2回連続 |

証拠は `distribution/spikes/evidence/live-test/` に、ビルドの SHA256・起動ログ・2回の結果・失敗も含めて残す。**実装者が自分のPASSを確定しない**（検証担当を分ける）。

## 11. 環境と禁止事項

- **新規の使い捨て環境**（新しいフォルダ・新しいポート・新しいワールド/DB）。既存検証サーバー（`C:\Users\12100f\Desktop\26.2`）を使わない。
- 実DB、`playerdata`、`bags.yml` を**コピー・上書き・移行しない**。
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、playit、秘密、`secrets/`、`ai-worker/` を触らない・読まない。
- ボットは `fugubot1`〜`fugubot3` のみ。人の op 名を使わない。
- 危険テストは他のプレイヤーが居ない状態で行う。
- 失敗（refund/failed/skipped/capture/rollback の WARN を含む）は FAIL として残す。
- コミットはユーザーの明示指示があるまでしない。`distribution/resourcepack/FuguGachaTickets.zip` はコミット対象から毎回外す。

## 12. Roll back

| 対象 | 方法 |
|---|---|
| コード | このバッチの変更を revert（コミットしていない間は作業ツリーから戻す） |
| `config.yml` | 変更前の値を復元（cap 8キー、Thorns、Infinity、Silk、`soft-caps.enchants`） |
| DB | **変更なし**（migration を追加しない） |
| ワールド | 使い捨て環境ごと破棄。実ワールドは触らない |
| 部分ロールバック | 原則しない。PC-03 の cap だけ戻すと無制限の危険が戻るため、危険な状態を本番・共用環境へ残さない |

## 13. 安全側の挙動

| 場面 | 挙動 |
|---|---|
| cap 未設定・不正・負値・明示0 | ロックした安全側既定へフォールバック（無制限にしない）。正の小さい値は下限側として尊重し、ロック上限を超える値は上限へclamp |
| Thorns の深度超過 | 反射しない（ダメージを増やさない）。ログに残す |
| Infinity の返却判定が不明 | 返却しない。コンテナ中身は clone しない |
| 爆発の復元失敗 | ブロックを消さず、バニラドロップに任せる（アイテムを消さない） |
| Silk の設置判定が不明（再起動後） | 抽選は最大1回/ブロック。置き直すと再記録されるため周回できない。恒久対策（claim化）は別バッチ。バニラ対象外は取れない |
| アイテム/コインの判断に迷う | 「増やさない・減らさない」を優先し、ログに残す |

## 14. 完了条件

- [x] B-131-0 の棚卸し表と PC-03/04 の確定値がこの計画書に追記され、G1 承認を得た。
- [ ] PC-05 / PC-01 / PC-02 / PC-06 が決定済みの内容で実装され、単体とライブ各2回連続PASS。**単体はPASS、ライブは未実施。**
- [ ] PC-03 の全11効果・全8cap がユーザー選択値で実装され、単体と実機で確認。**単体はPASS、実機は未実施。**
- [x] `mainOffProduct` の積はユーザー選択どおり残す（2048×2048=4,194,304）。`(int)` キャスト前の `Integer.MAX_VALUE` ガードで負値反転しない。**softCap clamp は入れていない。**
- [x] Piercing が全経路で既存16m以内。Efficiency AoE が half 7 / tunnel 10 / 走査2,475以内（既定形状）。
- [x] Riptide の 12.0 b/t / 5 tick / メインハンドのみを実装（§21）。単体PASS。**実機は未実施のためCLOSED不可。**
- [x] Silk設置マーカーの落下/ピストン移動追跡と、水流/燃焼/フェード/爆発/消滅の整理（§15.7）。再起動後は既知制限。
- [x] ダブルチェストは半身の `getBlockInventory()` だけを復元し、相方/他Container/Door/Bedに副作用なし（§15.7）。
- [x] Infinityの瓶は「消費後に正確に+1」のときだけ1個取り除いて返却（§15.7）。
- [x] Thorns の条件（双方5部位 / 反射100%超 / 非キャンセル）が単体テストで固定され、深さ1・THORNS無視・自己除外がある。
- [ ] Infinity の free-use 境界（消費アイテムのみ / ブロック・コンテナ・バケツは返さない）が説明できる。
- [ ] Silk がバニラ対象のみで、設置→再破壊のチケット抽選がない。
- [ ] 爆発で `setYield(0)` を使っておらず、`blockList` 除去＋空気化で二重がない。
- [ ] evidence に commit / jar SHA256 / 起動ログ / 2回の結果 / 失敗が揃っている。
- [ ] 本番・実DB・`playerdata`・`bags.yml` を触っていない。**本番配備はしていない。**

## 15. 結果

### 15.1 B-131-A（決定済み4件）

| 項目 | 結果 |
|---|---|
| 実装日 | 2026-11-14 |
| 対象commit | 未コミット（作業ツリーのみ。`git commit` はしていない） |
| 変更モジュール | `fugu-enchant-bridge` のみ |
| 単体 | `:fugu-enchant-bridge:test` **PASS**（95 tests / 0 failures / 0 skipped。うちB-131-Aの新規20件） |
| ビルド | `:fugu-enchant-bridge:build` **PASS**（B-131-A時点のjar SHA256 `3E2FD2DE61EE4F643A3BA5049B169FE657F26734F8FBD598AA24F79F698F3C6B`。最終jarは §15.3） |
| ライブ（VP-02〜VP-05） | **未実施**（使い捨て環境の実機検証は別担当。シナリオも未作成・未実行） |
| ステージ | 未実施（既存検証サーバーへ入れていない） |
| PC-03/PC-04（B-131-B） | **実装・単体PASS**（§15.3）。確定値は §18〜§19、ライブ手順は §20。実機は未実施 |

| ID | 変更内容 | 単体テスト |
|---|---|---|
| PC-05 Thorns | 反射を `DamageType.THORNS` の `DamageSource` で発行。`DamageCause.THORNS` を無視。`attacker == victim` を除外。`ThreadLocal` の深さ1（`try/finally` で復元）。反射率500%は不変。NaN/Infinity の incoming は反射しない。`CombatEnchantListener` は THORNS イベントを武器ヒットとして扱わない（Sharpness等で反射を増幅しない）。 | `ThornsRecursionTest` 7件 |
| PC-01 Infinity | ブロック設置の返却を全面撤去。バケツ（空/汲み）の返却を撤去。`PlayerItemConsumeEvent` の消費アイテムだけを、消費の**次tick**に返却。返却は「同じ手の同じスタックがちょうど1個減った」または「最後の1個が消え、インベントリ全体でも1個・1スタックだけ減った」と証明できたときだけ。移動・分割・競合は返却しない。予算は返却が成立したときだけ消費。ポーション/ハニーボトルのガラス瓶は1:1で置換。ミルク入りバケツは対象外。スナップショットの「Infinity設置はスナップショットを消す」分岐を撤去し、エンチャント付き設置ブロックは常に復元。 | `InfinityFreeUseTest` 7件 |
| PC-02 爆発 | `BlockExplodeEvent` / `EntityExplodeEvent` の両方で、復元に成功したブロックだけ `blockList` から除去し `setType(AIR, false)`。復元失敗はリストに残してバニラに任せる。`setYield(0)` / `setDropItems` は使わない。コンテナ中身は既存の `restoreCurrentContents` で復元アイテムへ取り込んでから空気化。 | `ExplosionRestoreTest` 2件 |
| PC-06 Silk | バニラのシルク対象だけを、サーバーのルートテーブルに Silk Touch 1 のプローブ工具を渡して判定（`getDrops`）。対象外（budding amethyst 等）は何も落とさない。TileState（コンテナ・講壇・壺・蜂の巣・スポナー）は従来どおりバニラ/スナップショット経路に任せる。**抽選率は両手積 `mainOffProduct` を維持し、softCap 2048 へ入力制限しない。両手2048で100%になる現仕様をユーザーが許容**（`chestProcChance` は1.0でclamp）。プレイヤー設置ブロックは位置キーで記録し、破壊時に抽選しない。設置ブロックが落ちる/ピストンで動く場合は新位置へ記録を移し、水流・燃焼・フェード・爆発・消滅では記録を消す。再起動・10万件超では記録が消える（既知制限）。`doTileDrops=false` では手動ドロップしない。 | `SilkPlacedBlockTest` 4件＋`PlacedBlockTrackerTest` 5件 |

補助: `EnchantMaterials`（レジストリ非依存の空気判定）と `ExplosionRestore`（爆発時の処理方針）を追加。

**この時点で言えないこと**: ライブ2回連続PASS、実クライアント目視、本番configの実値、ステージ後の挙動。**B-131全体は CLOSED ではない。**

### 15.2 既知の残存リスク（このバッチ後も残る）

- 本番 `config.yml` の実値は未確認（リポジトリ既定と本番が違う可能性）。本番確認は B-092 前の別作業。
- PC-03/PC-04 は実装済み。`mainOffProduct` の積（最大4,194,304）はユーザー選択で残るが、**Fortune/Lootingは128回、ダメージは10,240、tickは400、速度は4.0で止まるため、11効果の419万ループは閉じた**。Piercing / Efficiency AoE / Riptide も §15.5 / §21 で制御済み。**残るのは実機検証のみ**。
- Infinity の予算はアイテムのPDCに載っている。**プレイヤーが手動でスタックを分割すると、PDCの使用回数がコピーされて予算が実質増える**（既存設計の残存。返却の競合・移動・分割は今回の判定で拒否するが、分割自体は防げない）。恒久対策はプレイヤー単位の台帳で、別バッチ相当。
- Infinity の返却は次tick。消費と同一tickにアイテムを捨てた/別スロットへ移した場合は返却しない（増殖より損失を選ぶ）。
- Silk の設置判定はメモリのみ。落下（FallingBlock）・ピストン・水流・燃焼・フェード・爆発・エンティティ変更の移動/消滅は追跡するが、**サーバー再起動後、または記録が10万件を超えてクリアされた後は、設置ブロック1個につき1回だけ抽選され得る。** 恒久対策（claim ストア連携）は `fugu-gacha` の API 追加が必要で、今回は実施していない（§8.2 の参照範囲を守った）。
- Silk の抽選率は両手積のため、**softCap 2048を超えると100%**になる。ユーザーが明示的に許容。ロア表示（`SilkMining.chestProcChancePercent`）と実際の入力がズレる可能性があり、**表示文言の調整はデザイン領域の別作業**。
- Silk は TileState を対象外にしているため、Bridge のシルク（バニラSilk未満のツール）ではスポナー等を取れない。バニラ Silk Touch 付きツールならバニラが落とす。
- 爆発の復元は **次tickに1バッチ配布**へ変更（§23.5）。BlockBreak/通常破壊は同期のまま。ワールド/チャンクが次tickに利用不可、またはプラグイン無効化/クラッシュで配布前に止まった場合は、snapshotを消さずログに残す（アイテムはその場では出ない既知制限）。
- ライブ未実施のため、Thorns の THORNS ダメージが他プラグイン（LastPlayerDamager・Looting・死亡判定）へ与える影響は実機で要確認。
- **全11効果外**: Piercing / Efficiency AoE は §15.5、Riptide は §21 で制御済み。**実機は未実施**。
- **Sweeping再帰**: §22.6 で再入ガードを実装。単体PASS、実機の再帰完了確認は別担当。
- **Fire Aspect / Frost Walker**: ユーザー選択で**バニラLv255込みの合計**をFire 400 tick / Frost半径8へ制限（§22.7）。既存の火は消さず、Frostは新規生成のみ制限。実機は未実施。

### 15.3 B-131-B（PC-03 / PC-04、ユーザー選択値）

| 項目 | 結果 |
|---|---|
| 実装日 | 2026-11-14 |
| 対象commit | 未コミット（作業ツリーのみ） |
| 単体 | `:fugu-enchant-bridge:test` **PASS**（105 tests / 0 failures / 0 skipped。B-131-A/B合計） |
| ビルド | `:fugu-enchant-bridge:build` **PASS**（B-131-B時点・Piercing/Eff前のjar SHA256 `58D1D896C3F46081E2FE8A2E4CEFAD5FD5C40FEC2D08F4BB3F763E529CB35DA4`。最終jarは §15.5） |
| ライブ（VP-01） | **未実施** |
| 1tick 512ドロップ制限 | **導入していない**（ユーザー選択） |

**実装した出口**:

| 対象 | 実装 |
|---|---|
| 8cap | `bonus-damage-cap` 10240 / `fortune-rolls-cap` 128 / `looting-rolls-cap` 128 / `fire-ticks-cap` 400 / `knockback-cap` 4.0 / `frost-walker-radius-cap` 8 / `soul-speed-scalar-cap` 1.5 / `swift-sneak-speed-cap` 0.6。未設定・0・負値・NaN/Infinity はロック既定。正の小さい値は尊重。ロック上限を超える値は上限へclamp。 |
| Fortune | `fortuneRolls` は常に 128 以下。4,194,304 を渡しても 128 回。 |
| Looting | `lootingRolls` は常に 128 以下。**1ドロップ行あたり最大128回**追加抽選（各行が独立にロール）。XPはイベント合計で+128が上限。 |
| Sharpness / Smite / Bane / Impaling | 武器の `bonus` 合計に `clampBonusDamage` 10240 を適用。Smite/Bane/Impaling の soft cap は 2048（0/欠落→2048、正の明示値は尊重）。 |
| Sweeping Edge | `sweepingRadius` / `sweepingAngleDegrees` の入口で `soft=min(soft,softCap)`。4,194,304 でも半径8m / 360°。 |
| Fire Aspect / Flame / Bane鈍足 | `clampFireTicks(long)` を追加し、`80L×power` / `20L+10L×power` を400tickでclamp（intの掛け算overflowを回避）。 |
| Knockback / Punch | `clampKnockback` は常に 4.0 以下。NaN/Infinity は0。 |
| Wind Burst | `wind-burst-level-cap: 16` を追加し、入力レベルを16でclamp。上方向6.45 / 前方向2.4が上限。 |
| Density | `0.5×density×落下距離` を `bonus` に合算し、`clampBonusDamage` 10240で停止。 |
| `mainOffProduct` | **softCap clamp なし**。`productOf` で `(int)` キャスト前に `Integer.MAX_VALUE` ガードのみ。2048×2048=4,194,304 はそのまま（テストで固定）。 |
| `gearPower` | 念のため同じ int ガード（通常は `EnchantGearSlots` の cap 10 で影響なし）。 |
| `depth_strider` | **変更なし**（0=無制限のまま）。 |

**単体テストで固定したこと**: 8capの既定/0/負値/上限超過/小さい正値、4,194,304入力での Fortune/Looting 128、Fire/Bane/Flame 400、Knockback/Punch 4.0、Sweeping 8m/360°、Wind 16→6.45/2.4、Density/Smite/Bane/Impaling/Sharpness 10240、`productOf(2048,2048,2048)=4,194,304`、`softCap=Integer.MAX_VALUE` の int ガード、smite/bane/impaling の 2048、depth_strider の不変。

既存テストのうち旧「0 = 無制限」を前提にしていた8件（frost/soul/swift/smite/fortune/punch/flame/bonus）は、新仕様に合わせて期待値を更新した（テスト削除はなし）。

### 15.4 `mainOffProduct` 全利用箇所の棚卸し

| 利用箇所 | 出口 | 状態 |
|---|---|---|
| `CombatEnchantListener`（Sharpness / Smite / Bane / Impaling / Density / Fire Aspect / Knockback / Wind Burst / Sweeping / Breach） | 10240 / 400 / 4.0 / 16 / 8m・360° / Breachは既存clamp | **安全** |
| `LootingEnchantListener` | 1ドロップ行あたり最大128ロール。XPはイベント合計+128 | **安全** |
| `ToolEnchantListener.onDropFortune` | rolls 128 | **安全** |
| `ToolEnchantListener.refreshEfficiency` | `efficiency-attribute-cap` 250 | **安全**（属性値） |
| `ToolEnchantListener.onBreakSilk` / `onSilkChestProc` | 両手積の抽選率（100%までユーザー許容）＋設置マーカー（落下/ピストン移動追跡、水流/燃焼/フェード/爆発で削除） | **安全（ユーザー選択）** |
| `RangedEnchantListener` Quick Charge / Power / Punch / Flame / Multishot / Infinity / Luck of the Sea | 1tick下限 / 10240 / 4.0 / 400 / 64 / boolean / 32・1.0 | **安全** |
| `TridentEnchantBridgeListener` Loyalty / Channeling | 12・64 / 64 | **安全** |
| `EnchantLoadoutCatalog.combinedLevel` | 表示のみ | **ゲーム制御なし** |
| `EnchantGearSlots` / `EnchantHands.gearPower` | cap 10（積≤100） | **安全** |
| **`PiercingReachListener` / `RangedEnchantListener` の Piercing** | `PiercingBridge.meters` は入力softをsoftCapにclampし、結果を既存 `piercing-meters-at-max`（上限16）へclamp。積4,194,304でも **16m以内** | **解決済み（§15.5）** |
| **`ToolEnchantListener.onEfficiencyAoe`** | 入力softを2048へclamp（half 7 / tunnel 10）。全候補（空気含む）を消費する走査予算 `scanVolume(7,10)=2,475` を追加 | **解決済み（§15.5）** |
| **`TridentEnchantBridgeListener.onRiptide`** | メインハンドのみのsoftに変更。`riptideStrength` は **12.0 b/t** でclamp。`hasCooldown(TRIDENT)` を確認し、成功時だけ `setCooldown(TRIDENT, 5)`。 | **解決済み（§21）** |

**結論**: 全11効果・全8cap・指定soft cap・Piercing・Efficiency AoE・Riptideは実装済み。ただしすべて**実機未実施**のため、B-131は CLOSED にしません。

### 15.5 追加実装（2026-11-14）: Piercing / Efficiency AoE

| 対象 | 実装 |
|---|---|
| Piercing（全経路） | `PiercingBridge.meters` で `soft=min(soft,softCap)` とし、結果を `min(piercing-meters-at-max, 16m)` にclamp。`PiercingReachListener` の reach属性・近接の `getNearbyEntities`、弓の `setPierceLevel`、ロア表示がすべて同じ関数を通る。**soft≤2048の既存値は不変**（1024→8m、2048→16m）。新しい数値なし。 |
| Efficiency AoE | `EnchantBridgeConfig.efficiencyAoeHalfExtent` / `efficiencyAoeTunnelDepth` の入力を **既存softCap 2048** にclamp（half 7 / tunnel 10）。`EfficiencyMining.scanVolume(half,depth)` を追加し、`ToolEnchantListener` の三重ループで**空気・除外ブロックを含む全候補を1回ずつ予算消費**。破壊数は既存 `efficiency-aoe-max-extra-breaks: 48` のまま。既定形状の走査上限は **15×15×11 = 2,475**。 |

**単体**: `PiercingBridge.meters(4,194,304,2048,16)=16`、`meters(4,196,352,...)=16`、`meters(1024,...)=8`、`efficiencyAoeHalfExtent(4,194,304)=7`、`efficiencyAoeTunnelDepth(4,194,304,true)=10`、`scanVolume(7,10)=2,475` を固定。

| 項目 | 結果 |
|---|---|
| 単体 | `:fugu-enchant-bridge:test` **PASS**（106 tests / 0 failures / 0 skipped） |
| ビルド | `:fugu-enchant-bridge:build` **PASS**（jar SHA256 `E623E16DBB20183D38D1307F8C15210F96CB2AFB833CD18A10A30BF1B4711432`） |
| ライブ | 未実施 |

### 15.6 追加実装（2026-11-14）: Riptide（ユーザー選択「緩い12.0」）

| 項目 | 実装 |
|---|---|
| 設定 | `riptide-strength-cap: 12.0`、`riptide-cooldown-ticks: 5` を追加。未設定・0・負値・NaN/Infinityは12.0/5。正の小さい強さは尊重。**12.0を超える強さは12.0へclamp**。クールダウンは5未満にできない（5〜任意の長い値）。 |
| 入力 | **メインハンドのみ**。`mainOffProduct` は使わない。`EnchantLevels.level(main, RIPTIDE)` → `EnchantHands.soft(..., softCap)`。オフハンドのレベルは意図的に無視。 |
| 強さ | `1.2 + 0.6×mainSoft` を **12.0 b/t** でclamp。2048でも12.0。 |
| 発動 | 既存条件（メインがTRIDENT、水中/游泳/雨/雷）を維持。`player.hasCooldown(Material.TRIDENT)` を確認し、**成功時だけ** `setCooldown(Material.TRIDENT, 5)`。クールダウン中はイベントをキャンセルしてバニラの高レベルRiptideを抑止するが、**CDは消費しない**。`useItemInHand() == DENY` でもCDを消費しない。方向ゼロ・強さ0でもCDを消費しない。 |
| 落下 | `setFallDistance(0)` は発射時のみ。**着地の落下ダメージ無効化は追加していない**（ユーザー未選択）。 |
| 単体 | `RiptideSafetyTest` 5件と `AquaMiningTest` の更新。 |

**単体で固定**: 既定12.0/5、0・負値・NaN・Infinity→12.0/5、小さい強さ3.0と長いCD10を尊重、12超えは12、メイン1＋オフハンド2048でも1.8のまま、メイン2048で12.0、`canStartRiptide` がCD中/環境外/エンチャントなしを拒否。

| 項目 | 結果 |
|---|---|
| 単体 | `:fugu-enchant-bridge:test` **PASS**（111 tests / 0 failures / 0 skipped） |
| ビルド | `:fugu-enchant-bridge:build` **PASS**（jar SHA256 `30A1C48AE8BB866DFD0939D0DB9742BF07FAF3943BCAD7D98690787A518252DE`） |
| ライブ | **未実施** |

### 15.7 追加実装（2026-11-14）: Silk設置移動 / ダブルチェスト / Infinity瓶

| 対象 | 実装 |
|---|---|
| Silk設置マーカー | `PlacedBlockTracker` を追加。FallingBlock着地（`EntityChangeBlockEvent`）で発生源→着地位置へ移動。FallingBlockが着地せず消滅（`EntityRemoveEvent`、UNLOAD以外）したら旧位置を削除。ピストン伸縮/引戻しは `BlockPistonExtendEvent` / `BlockPistonRetractEvent` の移動先へ一括移転。`BlockFromToEvent`（水/溶岩の流入先）、`BlockBurnEvent`、`BlockFadeEvent`（サンゴの生→死は同位置なので維持）、非Fallingの`EntityChangeBlockEvent`、爆発で不要マーカーを削除。上限10万件は維持。 |
| ダブルチェスト | `inventoryForSnapshot` を追加し、`Chest` は **`getBlockInventory()`（半身27枠）**、それ以外の `Container` は `getInventory()` を使用。`Chest#getInventory()` のDoubleChest全体コピーを禁止。復元品は「壊した半身の中身」だけを所有し、残った半身はその場のチェストとして自分の26/27枠を保持。両半身にスナップショットがあれば各自の半身だけを復元。Door/Bedの `pairedHalf` と爆発処理は変更なし。 |
| Infinity瓶 | 消費前にガラス瓶の総数を記録し、次tickで**ちょうど+1**のときだけ返却。`ADD_ONE`/`CREATE_ONE` では生成された瓶を1個インベントリから取り除いてから本体を返す（別スロット・オフハンドも対象）。`REPLACE_REMAINDER` は手持ちの瓶を1:1で置換。瓶が増えない（満杯/ドロップ/移動）場合は返却しない。予算は返却成立時だけ消費。 |

**単体テスト**: `PlacedBlockTrackerTest` 5件（add/remove、移動元が未追跡なら新規作成しない、ピストン連鎖、未追跡、上限）、`DoubleChestSnapshotTest` 2件（Chestは半身、他Containerは単一Inventoryを選ぶ）、`InfinityFreeUseTest` に瓶ゲート2件を追加。`CapsConfigTest` の文字化けコメントと恒真assertを修正。

**Silkの表示**: ロア文言（デザイン領域）は変更していない。両手2048で実際の抽選率が100%になる一方、表示が別の基準で出る可能性があるため、**表示と実確率の一致はデザイン調整が別途必要**。

| 項目 | 結果 |
|---|---|
| 単体 | `:fugu-enchant-bridge:test` **PASS**（120 tests / 0 failures / 0 skipped） |
| ビルド | `:fugu-enchant-bridge:build` **PASS**（jar SHA256 `576B9EAF220112183BE6727CA5E34F6B337A991F18ACA23E1991D36CCA9B96DB`） |
| ライブ | **未実施**（実機検証は別担当） |

## 16. 実装チャットへの依頼文（当初の文面・実装済み）

> 下は着手時の依頼文。現在は B-131-A / B とも実装・単体PASS済み（§15.1 / §15.3）。ライブのみ未実施。

```text
B-131 ENCHANT SAFETY を開始してください。計画書は docs/batches/B-131-ENCHANT-SAFETY.md。

最初にやること:
1. 計画書 §3 のロックした判断（Thorns 500%維持＋THORNS無視＋深度1、Infinityは消費アイテムのみ返却、Silkはバニラ対象のみ＋設置破壊は抽選なし、PC-03は承認後に実装）を守る。
2. B-131-0 の読み取り棚卸しだけを行い、全11効果×全8capの現状表と候補表を作る。候補値はまだコードに入れない。
3. 候補表をユーザーに提示して承認（G1）を待つ。承認まで PC-03/PC-04 のコードと数値を書かない。
4. 承認待ちの間、決定済みの PC-05 / PC-01 / PC-02 / PC-06 だけを、fugu-enchant-bridge 内で順次実装する。同じファイルを並列編集しない。
5. 単体は :fugu-enchant-bridge:test。ライブは新規の使い捨て環境で、fugubot1〜3のみ。実DB・playerdata・bags.yml・本番・既存検証サーバーを使わない。
6. 2回連続PASSを確認し、結果と証拠を計画書に追記する。コミットは指示があるまでしない。
```

---

## 17. B-131-0 棚卸し: 全11効果の現状（実装前の記録）

> この節は 2026-11-14 の実装前スナップショット。実装後の値は §15.3 / §18 / §19。

**共通の根**: 攻撃/道具系の多くは `EnchantHands.mainOffProduct`（両手の積）を使い、`min(softCap², main×off) + consumed` を返す。softCap 2048 のとき最大 **4,194,304 + 2,048 = 4,196,352**。移動系（Frost Walker / Soul Speed / Swift Sneak）は `gearPowerSum`（防具4＋両手の**加算**）で、最大 **14,336**（4×2048 + 2×2048 + consumed 2048）。以下は「全スロット2048、consumedなし」での現状最大値。cap が `0=無制限` のものは、この値がそのまま効果量になる。

| # | 効果 | コード経路 | softCap既定 | 使うcap | 現状の最大（全スロット2048） | 主なリスク |
|---|---|---|---|---|---|---|
| 1 | Fortune | `ToolEnchantListener.onDropFortune` → `config.fortuneRolls(fortune)` | 2048 | `fortune-rolls-cap: 0` | `fortuneRolls=4,194,304` 回のループ。1回95%で追加ドロップ | 1ブロックで数百万個のアイテム生成、TPS/経済崩壊（監査の419万ループ） |
| 2 | Looting | `LootingEnchantListener.onDeath` → `config.lootingRolls(bridgePower)`、`event.setDroppedExp(+rolls)` | 2048 | `looting-rolls-cap: 0` | 4,194,304 ロール、XP +4,194,304 | モブ1体で数百万ドロップ／XP。プレイヤー死は対象外だが、1tickでイベントが詰まる |
| 3 | Sharpness | `CombatEnchantListener.onHit` → `0.5×power+0.5` | 2048 | `bonus-damage-cap: 0` | `0.5×4,194,304+0.5 = 2,097,152.5` ダメージ | 1発で即死。`event.setDamage` のdoubleは通るが、他プラグインの想定外 |
| 4 | Smite | `onHit` → `2.5×power×2.0`（アンデッド） | **0=無制限** | `bonus-damage-cap: 0` | 約2,097万。`softCap=Integer.MAX_VALUE` のため、保存レベルが46,340超だと `(int)` 切捨てで負値になり得る | 1発で即死。int オーバーフロー時は負のダメージ／無敵時間の破壊 |
| 5 | Bane of Arthropods | `onHit` → `2.5×power×2.0` + `clampFireTicks(20+10×power)` | **0=無制限** | `bonus-damage-cap: 0`, `fire-ticks-cap: 0` | ダメージ約2,097万、鈍足 `20+10×power` tick（約4,194万tick） | 同上＋事実上の永久拘束 |
| 6 | Impaling | `onHit` → `2.5×power×2.0`（水中/水生） | **0=無制限** | `bonus-damage-cap: 0` | 約2,097万（Smiteと同じ。レベル46,340超でint切捨て） | 同上 |
| 7 | Sweeping Edge | `CombatEnchantListener.applySweeping` → `sweepingRadius/Angle`（soft/softCap） | 2048 | `sweeping-edge-radius-at-max: 8.0` / `angle: 360` | `soft=4,194,304` → 半径 `8×2048 = 16,384`、角度は360でclamp済み | `getNearbyEntities(半径16,384)` のワールド走査でサーバー停止級 |
| 8 | Fire Aspect | `onHit` → `clampFireTicks(80×power)` | 2048 | `fire-ticks-cap: 0` | 335,544,320 tick（約194日） | 燃焼の永久化、他プラグインのtick処理負荷 |
| 9 | Knockback | `onHit` → `clampKnockback(0.4×power)` | 2048 | `knockback-cap: 0` | 速度 `1,677,721.6` | 座標爆発・即死落下・クライアント切断 |
| 10 | Wind Burst | `onHit` → `up=0.85+0.35×power`、`forward=0.15×power` | 2048 | なし（個別clamp） | 上方向 `1,468,007.25`、前方向 `629,145.6` | 同上。メイス攻撃のたびにテレポート級 |
| 11 | Density | `onHit` → `0.5×power×fallDistance` | 2048 | `bonus-damage-cap: 0` | 落下100で `209,715,200` | 同上。落下距離に比例して青天井 |

**保護系の確認**: Protection / Fire / Blast / Projectile / Feather Falling は `mainOffSum` / `gearPowerSum` の**加算**で、`protection-flat-cap` がある。Thorns も加算で、反射率500%はユーザー決定として維持（PC-05 で再帰だけ停止済み）。**積の修正に巻き込まない。**

**既にclamp済み**: Efficiency（`efficiency-attribute-cap: 250`）、Quick Charge（1tick下限）、Piercing（16m）、Multishot（64本）、Loyalty（12/64）、Channeling（64）、Luck of the Sea（32）、Lure（0tick下限）、Breach（300%）、Vanishing（100%）。**今回の11効果には含めない。**

**既存テストが保証していない点**:
- `mainOffProduct` の結果が **softCap を超えること（4,194,304）**はユーザー選択どおり `productOf` テストで固定済み。超えた値を各効果の出口が止めることをテストする。
- `softCap=Integer.MAX_VALUE` の long→int。
- 8cap の既定値が 0 のときの上限（テストは「0なら無制限」を追認している）。
- Fortune/Looting の1イベントあたりの追加数・XP上限。
- Sweeping の半径が softCap を超えないこと。
- Wind Burst / Density の上限。

---

## 18. G1 確定値: 全8個の `0=無制限` cap（2026-11-14 承認・実装済み）

> **この表の値はユーザーが個別に決定し、`config.yml` と `EnchantBridgeConfig` に入っている。** 未設定・0・負値・不正はこの値へフォールバックし、正の小さい値は尊重、上限を超える値はこの値へclampする。

| # | capキー | 現状既定 | 現状の意味・最大影響 | 推奨候補 | 根拠 | 最大レベル時の影響 | テスト方法 | ロールバック |
|---|---|---|---|---|---|---|---|---|
| 1 | `bonus-damage-cap` | `0`（無制限） | Sharpness 約209万、Smite/Bane/Impaling 約2,098万（オーバーフローあり）。1発で即死 | **10240** | softCap 2048 の Smite/Bane/Impaling の単手最大 `2.5×2048×2 = 10240` を上限にすれば、既存の「Lv2048の1本」体験を保ったまま積の暴走だけを止められる。Sharpness は 1024.5 で影響なし | 両手2048でも与ダメージ追加は 10,240 で頭打ち。Density の超落下もここで止まる | `clampBonusDamage(1e9)==10240`、`clampBonusDamage(1024.5)==1024.5`、負値→0 | config を `0` に戻しコードrevert |
| 2 | `fortune-rolls-cap` | `0`（無制限） | 1ブロック最大 4,194,304 ロール。旧hard capは24 | **128** | 旧24の約5倍。Lv2048でも「1ブロック＝約122個」で止まり、経済とTPSを守る。128ロールは1イベントの処理として現実的 | 1ブロックの追加ドロップは最大128回（95%で約122個）。Lv100（soft100）は従来どおり100回で、cap未満 | `fortuneRolls(4196352)==128`、`fortuneRolls(100)==100`、`fortuneRolls(0)==0` | 同上 |
| 3 | `looting-rolls-cap` | `0`（無制限） | モブ1体 4,194,304 ロール、XP +4,194,304。旧hard capは20 | **128** | Fortuneと揃える。XPも同じ `rolls` で増えるため、この1キーで止める（別キーを増やさない） | **1ドロップ行あたり最大128回**追加抽選。XPはイベント合計+128。Lv20以下は従来どおり | `lootingRolls(4196352)==128`、`lootingRolls(20)==20` | 同上 |
| 4 | `fire-ticks-cap` | `0`（無制限） | Fire Aspect 約194日、Baneの鈍足 約4,190万tick | **400**（20秒） | バニラFire Aspect V相当の20秒。バニラ最大（FA II=4秒）の5倍で、高レベル感は残しつつ永久燃焼を防ぐ。Baneの鈍足も同じ20秒で止まる | 燃焼・鈍足は最大20秒。soft5以下は従来どおり（80×soft ≤ 400） | `clampFireTicks(1e9)==400`、`clampFireTicks(80*5)==400`、`clampFireTicks(80*2)==160` | 同上 |
| 5 | `knockback-cap` | `0`（無制限） | 速度 1,678,540（Knockback/Punch共通） | **4.0** | バニラKnockback II = 0.8 の5倍。速度4.0でも既に強烈だが、座標爆発・即死落下・切断は避けられる | ノックバック・パンチの速度は最大4.0。soft10以下は従来どおり（0.4×10=4.0） | `clampKnockback(1e9)==4.0`、`clampKnockback(0.8)==0.8` | 同上 |
| 6 | `frost-walker-radius-cap` | `0`（無制限） | 半径 `2+soft` = 最大14,338。1回の移動で約8.2億ブロックを走査 | **8** | バニラFrost Walker IIの半径2の4倍。半径8なら17×17＝289ブロック/移動で、TPSにほぼ影響しない | 凍る範囲は最大17×17。soft6以下は従来どおり（2+soft ≤ 8） | `frostWalkerRadius(2048)==8`、`frostWalkerRadius(6)==8`、`frostWalkerRadius(2)==4` | 同上 |
| 7 | `soul-speed-scalar-cap` | `0`（無制限） | `0.105×soft+0.3` = 最大1,505.88（約1,506倍速） | **1.5** | 上限+150%（2.5倍速）。バニラSoul Speed IIIの式（この実装で0.615）の約2.4倍で、座標ズレ・トンネリングを防ぐ | ソウルサンド上の速度は最大2.5倍。soft11以下は従来どおり | `soulSpeedScalar(2048)==1.5`、`soulSpeedScalar(10)==1.35` | 同上 |
| 8 | `swift-sneak-speed-cap` | `0`（無制限） | `0.15×soft` = 最大2,150.4の加算 | **0.6** | バニラSwift Sneak III = 0.45 の1.33倍。スニーク速度の上限を現実的な範囲に置く | スニーク速度の加算は最大0.6。soft4以下は従来どおり（0.15×soft ≤ 0.6） | `swiftSneakSpeed(2048)==0.6`、`swiftSneakSpeed(3)==0.45` | 同上 |

**追加の確定値**（8capの外）: Wind Burst入力上限 **16**（`wind-burst-level-cap`）、Sweeping Edge上限 **半径8 / 角度360°**、`smite` / `bane_of_arthropods` / `impaling` の soft cap **各2048**。`depth_strider` は変更しない。

**soft-cap 側の別枠（G1の承認対象）**:

| キー | 現状 | 推奨候補 | 根拠 |
|---|---|---|---|
| `soft-caps.enchants.smite` | `0`（無制限） | **2048** | 他の戦闘エンチャントと同じ上限に揃える。`softCap=Integer.MAX_VALUE` による long→int の温床を消す |
| `soft-caps.enchants.bane_of_arthropods` | `0` | **2048** | 同上 |
| `soft-caps.enchants.impaling` | `0` | **2048** | 同上 |
| `soft-caps.enchants.depth_strider` | `0` | **2048**（任意） | 8capには含まれないが `0=無制限` のまま。速度は `level/3` で、2048なら約682。今回は変更必須ではない |

---

## 19. G1 確定値: 全11効果の個別clamp（実装済み）

| # | 効果 | 修正候補（コード） | 新しい数値 | 備考 |
|---|---|---|---|---|
| 1 | Fortune | `fortuneRolls` を cap で止める（既存）＋1イベントの追加数を cap 以下に固定 | なし（#2 cap 128） | ループ回数を `min(rolls, cap)` に。`rolls` が int でも 4.19M を回さない |
| 2 | Looting | `lootingRolls` を cap で止める＋XPも同じ値で止める | なし（#3 cap 128） | `event.setDroppedExp(+min(rolls, cap))` |
| 3 | Sharpness | 積のまま。`bonus-damage-cap` を出口に適用（`mainOffProduct` の softCap clamp は禁止） | なし（#1 cap） | intキャストガードのみ |
| 4 | Smite | softCapを2048へ＋`bonus-damage-cap`（出口） | softCap 2048（承認対象） | int オーバーフローを先に潰す |
| 5 | Bane | 同上＋`fire-ticks-cap` | softCap 2048 | 鈍足は #4 の400tickで止まる |
| 6 | Impaling | 同上 | softCap 2048 | 同上 |
| 7 | Sweeping Edge | `sweepingRadius` / `sweepingAngleDegrees` の入口で `soft=min(soft, cap)`（効果出口） | なし（既存 8.0 / 360） | 半径が `radius-at-max` を超えない。`getNearbyEntities` の走査を8m以内に固定 |
| 8 | Fire Aspect | `clampFireTicks`（既存） | なし（#4 cap 400） | Flame/Baneも同じcap |
| 9 | Knockback | `clampKnockback`（既存） | なし（#5 cap 4.0） | Punchも同じ |
| 10 | Wind Burst | `wind` の入力を上限でclamp（例: 16） | **16** | 上方向 ≤ 6.45、前方向 ≤ 2.4。最終速度でclampする案（4.0）でも可。どちらかを選ぶ |
| 11 | Density | `bonus-damage-cap` で止める。必要なら落下距離の寄与をclamp | なし（#1 cap） | 追加キーは増やさない |

**共通コード修正（最終・ユーザー選択を反映）**:
1. `mainOffProduct` の積は**そのまま**（2048×2048=4,194,304）。`EnchantHands.productOf` で `(int)` キャスト前に `Integer.MAX_VALUE` ガードのみ。**softCap clamp は入れない。**
2. 各効果の出口で §18 の値を適用（`clampBonusDamage` / `clampFireTicks(long)` / `clampKnockback` / `fortuneRolls` / `lootingRolls` / `sweepingRadius/Angle` / `windBurstPower`）。
3. capの読み取りは「未設定・0・負値・非数」をロック既定へ。**無制限に戻さない。** 正の小さい値は尊重し、上限超えはロック上限へclamp。
4. 1tickの追加ドロップ制限（512個案）は**ユーザーが導入しないと選択**。実装していない。

**やらないこと**: エンチャントの最大レベル変更、ガチャ抽選仕様・景品プール、Protection/Thornsの加算式、Efficiency等の再設計、Riptide。

---

## 20. ライブ検証の手順（未実施・シナリオ未作成）

> この会話では**ライブを実行していない**。`.mjs` シナリオも追加していない（他モジュールや既存検証サーバーに触れないため）。実機担当は以下を**新規の使い捨て環境**で行い、各2回連続PASSを取る。証拠は `distribution/spikes/evidence/live-test/` に jar SHA256・起動ログ・2回の結果・失敗も含めて残す。

### 共通の前提
- 新規フォルダ・新規ポート・新規ワールド。`C:\Users\12100f\Desktop\26.2` は使わない。
- ボットは `fugubot1`〜`fugubot3` のみ。人のop名を使わない。
- 実DB・`playerdata`・`bags.yml` をコピーしない。
- 修正前の419万ループは再現しない。

### VP-02 Thorns（PC-05）
1. `fugubot1` / `fugubot2` に Thorns 2048 の防具4部位＋オフハンドを装備（`/fuguenchant` の付与で可）。
2. 互いに素手で攻撃。**死亡しないこと、StackOverflow・無限連鎖・TPS低下がないこと**、ログに THORNS 反射が1層だけ出ることを確認。
3. 片側だけ Thorns、4部位のみ、反射率100%相当（`thorns-reflect-percent-at-max: 100` の一時config）でも同じ。
4. `attacker == victim`（自分で自分を傷つける）で反射しないこと。
5. 期待: 反射ダメージは1回だけ。反射された側のThornsは発動しない。

### VP-03 Infinity（PC-01）
1. Infinity 2048 のパン16個をメインに持つ。食べる→**次tickで16個に戻る**。ロアの残り回数が1減る。
2. 1個だけのパンを食べる→1個戻る。インベントリに同じパンが別スタックであっても、合計が1個だけ減っていれば戻る。
3. 食べた直後にスタックを別スロットへ移す/分割する→**戻らない**（増殖しない）。
4. Infinity付きの石を設置→**返却されない**（インベントリの石が1個減る）。壊すとスナップショットでエンチャント付きの石が1個戻る。
5. Infinity付きのチェスト（中身あり）を設置→返却されない。壊すと中身ごと1個戻る。中身が2倍にならない。
6. Infinity付きの水入りバケツを設置/汲む→**返却されない**。
7. ポーション（Infinity 2048）を飲む→ガラス瓶がポーションに戻る（瓶は増えない）。
8. **ハニーボトル16個**をメインに持つ。1個飲む→ハニーボトルは16個に戻り、ガラス瓶は**増えない**。別スロットに瓶がある状態、最後の1個、インベントリ満杯でも瓶が増えないこと。
9. 予算を使い切る（残り0）→返却されず、通常どおり消費される。
10. 弓のInfinity（矢）は既存の `RangedEnchantListener.setConsumeItem(false)` 経路のままで、今回変更していない。矢が消費されないことを確認する。

### VP-04 爆発（PC-02）
1. エンチャント付きの設置ブロック（土/チェスト）をTNTで爆破。**復元アイテム1個＋バニラの土/チェスト0個**。
2. `BlockExplodeEvent`（ベッド/リスポーンアンカー）と `EntityExplodeEvent`（TNT）の両方。
3. `doTileDrops=true/false`、爆発のyield 0/1の組み合わせで、他のブロックのドロップが消えないこと。
4. チェストの中身が復元アイテムに1セットだけ入り、地面にもう1セット落ちないこと。
5. **ダブルチェスト**: 片側だけエンチャント、両側エンチャントの両方で、通常破壊とTNT/ベッド爆発を試す。壊した半身の27枠だけが復元品に入り、**残った半身の27枠はその場に残る**。両側エンチャントでは各半身が自分の27枠だけを復元し、二重でも消失でもないこと。他のContainer（樽/シュルカー）とドア/ベッドに副作用がないこと。
6. 復元に失敗する状態（スナップショットを壊す/消す）では、ブロックが消えずバニラドロップに任されること。

### VP-05 Silk（PC-06）
1. Silk 2048 のツルハシで石を掘る→石が1個。budding amethyst を掘る→**何も落ちない**（バニラ同様）。
2. プレイヤーが石を設置→壊す。**チケット抽選のメッセージが出ない**（`[ガチャ] 宝箱抽選 シルクタッチ` が出ない）。
3. 天然の鉱石を掘る→**従来どおり抽選メッセージが出る**（確率は `chestProcChance`）。
4. **設置した砂/砂利/concrete powderを落とす**→着地位置で壊しても抽選メッセージが出ない。**ピストンで押す/引く**→移動先で壊しても抽選なし。水流で消える/燃える/フェードする/爆発で消える場合は、その位置のマーカーが残らないこと。
5. サーバー再起動後に設置→破壊を1回行い、抽選が最大1回までであること（既知の残存リスク）。記録10万件超のクリアも同じ。
6. バニラSilk Touch I のツルハシでも同じ結果（二重ドロップしない）。
7. 両手2048のSilkで抽選率が100%になること（ユーザー許容）。ロア表示と実確率がズレる場合は**デザイン調整の別作業**として記録する。

### VP-01 PC-03/PC-04（実装済み・実機は未実施）
1. **両手積は残っている**ことを前提に、Fortune/Looting 2048×2048 のツルハシ／剣で1ブロック／1モブを処理し、**追加ドロップが128回以下・XPが+128以下**で止まること、TPSが落ちないことを確認する。**419万ループの再現はしない。**
2. Sharpness / Smite / Bane / Impaling / Density を2048×2048で1回ずつ当て、**追加ダメージが10,240で止まる**こと（Smite/Bane/Impalingはアンデッド／虫／水生で確認）。
3. Fire Aspect / Flame / Bane鈍足が**400tick（20秒）で止まる**こと。
4. Knockback / Punch が**速度4.0で止まる**こと。
5. Sweeping Edge が**半径8m・360°**を超えないこと（4,194,304の積でも）。
6. Wind Burst が**入力16相当（上6.45／前2.4）**で止まること。
7. Frost Walker が**半径8（17×17）**、Soul Speed が**+1.5**、Swift Sneak が**+0.6**で止まること。
8. 全capを一度 `0` にした一時configでも**無制限に戻らず**、ロック既定で動くこと（実機は1回だけ）。
9. Piercing は **16m以内**、Efficiency AoE は **half 7 / tunnel 10 / 走査2,475以内**であることを確認する（§15.5）。
10. Riptide（§21）は **メインハンドのみ・12.0 b/t・5 tick CD** を実装済み。実機では上向き/横向き、水中/雨、CD連打、TPS/ラバーバンド、落下ダメージ、地形貫通を確認する。**それでも12 b/tは高リスクなので、修正前の危険再現や本番での試験はしない。**

---

## 21. Riptide（RQ-06）: ユーザー選択と実装（緩い12.0 / 5 tick / メインハンドのみ）

### 21.1 実装前のコードの事実（分析の記録）

| 項目 | 内容 |
|---|---|
| 発火 | `TridentEnchantBridgeListener.onRiptide` の `PlayerInteractEvent`（`RIGHT_CLICK_AIR` / `RIGHT_CLICK_BLOCK`） |
| 条件 | メインハンドが `TRIDENT`、`canRiptide()`（水中・游泳中、または `world.hasStorm()` / `isThundering()`）。**メインハンドにRiptideが無くても、オフハンドのRiptideがproductに入る** |
| 強さ | `riptideStrength(soft) = 1.2 + 0.6 × soft`。`soft = mainOffProduct(RIPTIDE, softCap2048)`。**上限なし** |
| 単位 | `Player#setVelocity(dir.multiply(strength))` の **blocks per tick（b/t）**。視線方向の**総速度を置き換える**（加算ではない） |
| 現状の最大 | 片手2048 → **1,230 b/t**（約24,600 b/s）。両手2048×2048 → **2,517,812 b/t**（約5,000万 b/s） |
| バニラ | 最大LvIII、**メインハンドのみ**（両手持ちでも倍化しない）。`trident_spin_attack_strength` = 1.5 / 2.25 / 3.0。距離は雨・水 (6L+3)、水中 (4L+3) → LvIIIで21 / 15ブロック。1回で耐久1 |
| 現在の差分 | バニラのスピン/投擲モーションを `event.setCancelled(true)` で置き換え、**即座に速度を設定**。クールダウン・耐久・`hasCooldown` の確認がない。右クリック連打で連発できる（実機未確認） |
| 落下 | 発射時に `setFallDistance(0)` を1回だけ実行。**着地時の落下ダメージを無効化しない**。上向きに撃つと高所から落ちる |
| 地形/サーバー | 速度が大きいほど1tickの移動量が増え、経路上のチャンクロード/生成、当たり判定の飛び越え、岩盤・奈落への侵入が起きる。2.5M b/tは実質テレポート/停止級 |
| クライアント | 極端な速度は補正・ラバーバンド・「moved too quickly」系の切断を起こし得る。約6 b/t（120 b/s）はバニラのRiptide+エリトラ帯（Wiki: 最大125 b/s）に近い。エリトラ滑空中はさらに加速し得る（Wiki: 500 b/s級） |

### 21.2 単位の注意（混同しない）

- `riptideStrength` は **プレイヤー自身の総速度（b/t）を置き換える**。
- `knockback-cap: 4.0` は **相手に加える速度（b/t）の上限**。値の単位は同じだが、**意味が違う**。Riptideの4.0を「knockbackと同じだから安全」と判断しない。
- Wind Burst は **上方向6.45 / 前方向2.4（b/t）をプレイヤーに加える**。これも加算で、Riptideの総速度置換とは違う。
- `setFallDistance(0)` は落下距離のリセットであり、落下ダメージ無効ではない。

### 21.3 候補とユーザー選択

> いずれも **メインハンドのみ**（バニラ準拠。両手積を使わない）を前提。クールダウンは右クリック連打の抑制。

| 案 | 強さ上限 | 入力 | クールダウン | 体感・距離の目安 | リスク | 判定 |
|---|---|---|---|---|---|---|
| **厳しい** | **3.0 b/t** | メインのみ | 20 tick（1秒） | バニラRiptide IIIと同等。雨/水で約21ブロック、水中約15ブロック | 最も安全。高レベル札の「飛距離」はバニラ並みで物足りない可能性 | 不採用 |
| **標準** | **6.0 b/t** | メインのみ | 10 tick（0.5秒） | バニラIIIの約2倍。6ブロック/tick ≒ 120 b/sで、バニラのRiptide+エリトラ帯（Wiki: 125 b/s）に近い。距離は約60ブロック級（実測必要） | 1tick 6ブロックでチャンクロード/落下死は増える。CD10tで連打を抑制 | 不採用 |
| **緩い（採用）** | **12.0 b/t** | メインのみ | **5 tick（0.25秒）** | バニラIIIの4倍。12ブロック/tick ≒ 240 b/s。距離は約150〜200ブロック級（実測必要） | 12 b/tはチャンク境界を毎tick跨ぐ。ラバーバンド・切断・落下死・地形貫通の可能性大 | **ユーザーがリスクを承知で採用（2026-11-14）** |

**保守的な代替（不採用）**: 4.0 b/t（バニラIIIの1.33倍、約90 b/s）。既存 `knockback-cap: 4.0` と同じ数値だが、**意味は別**（21.2）。

**両手持ち**: バニラはメインのみ。今回は**メインハンドのみ**で実装し、オフハンドは無効。

### 21.4 実装結果（2026-11-14）

- `riptide-strength-cap: 12.0` / `riptide-cooldown-ticks: 5` を追加。
- 入力は**メインハンドのみ**（`mainOffProduct` 不使用）。オフハンドのRiptideレベルは無視。
- `1.2 + 0.6×mainSoft` を12.0でclamp。**2048でも12.0**。
- `hasCooldown(Material.TRIDENT)` を発動前に確認。成功時のみ `setCooldown(TRIDENT, 5)`。CD中はバニラRiptideを抑止するためイベントをキャンセルするが、**CDは消費しない**。
- `useItemInHand()==DENY`、方向ゼロ、強さ0ではCDを消費しない。
- `event.setCancelled(true)` によりバニラのスピン/投擲を置き換える。**ダメージ処理なし・耐久消費なし・スピンアニメーションなしの「移動ダッシュ」**として実装されている（バニラとの差。耐久は減らない）。
- `setFallDistance(0)` は発射時のみ。**着地の落下ダメージ無効化は入れていない**（ユーザー未選択）。
- 単体: `RiptideSafetyTest` 5件＋既存 `AquaMiningTest` 更新。全体 **111 tests / 0 failures**。ビルドPASS（SHA256 `30A1C48AE8BB866DFD0939D0DB9742BF07FAF3943BCAD7D98690787A518252DE`）。

**残る実機リスク（未確認）**:
- 12 b/tは1tickで12ブロック。チャンクロード/生成、ラバーバンド、クライアント切断、地形貫通、奈落への侵入。
- 上向き発射後の着地で**落下ダメージを受ける**（落下死回避は未実装・ユーザー未選択）。
- メインハンドのみにしたため、オフハンドのRiptide札は無効（意図どおり）。
- クールダウン5tickは短い。連打で完全に抑えられるかは実機で要確認。
- バニラの耐久消費/スピンアニメーションとの差（`event.setCancelled(true)` の置換）は未確認。
- 水中と雨で同じ強さ。上向き/横向きで距離が変わる。

**実機で見る項目（未実施）**: 上向き/横向き、水中/雨、着地と落下ダメージ、5tick CD（連打で抜けない）、TPSとラバーバンド、切断、チャンクロード、奈落・岩盤への侵入、オフハンドRiptideが無効なこと。**Riptideの実機試験は未実施**。B-131はCLOSEDにしない。

---

## 22. 独立検証（2026-11-14、新jar `576B9EAF…`、使い捨て環境）

> 実装者とは別の検証担当が、新jarだけで実施した実測。**B-131はCLOSEDではない。** 旧jar `30A1C48A…` の結果は比較用で、最終判定には使っていない。

### 22.1 対象ビルドと環境
| 項目 | 内容 |
|---|---|
| jar | `FuguEnchantBridge-0.1.0-S10.jar` / SHA256 **576B9EAF220112183BE6727CA5E34F6B337A991F18ACA23E1991D36CCA9B96DB**（報告値と一致） |
| 単体 | `:fugu-enchant-bridge:test --rerun-tasks` → **120 tests / 0 failures / 0 skipped** |
| 環境 | 新規フラットworld、`127.0.0.1:11431`、online-mode=false、新規DB。ViaVersion/ViaBackwards＋FuguEnchantBridge＋FuguCore/FuguGacha（fresh）＋検証専用B131Probe（製品外）。本番・既存検証・実DB・`playerdata`・`bags.yml`・秘密は未使用 |
| 証拠 | `C:\Users\12100f\AppData\Local\Temp\opencode\b131-enchant-verify\evidence\`（F1/F2/S1/S2-suite.json、sweep-recursion.json、diag*.json、*-server*.log、*-chat.log）と `target\plugins\b131-damage.log` |

### 22.2 2回連続PASSした実測（同一新jar）
| 項目 | 実測（F1 / F2） | 判定 |
|---|---|---|
| Sharpness 両手2048 | 与ダメージ **10,375**（= 10,240 + バニラ分 + 基礎7）。片手のみ **1,031.5** | PASS ×2 |
| Smite 両手2048 | **10,884.5**（= 10,240 + バニラ637.5 + 7） | PASS ×2 |
| Impaling 両手2048（水中） | **10,247**（= 10,240 + 7。バニラImpalingは剣に乗らない） | PASS ×2 |
| Fire Aspect | 両手 **20,399 tick**（バニラ保存Lv255分）／片手のみ **399 tick** | 片手はPASS、両手は**目標400 tickを超過（下記22.3）** |
| Frost Walker | 両手（Lv255）はプール全氷（x=13〜25）。Bridge単独は半径8 | **目標8mをバニラ分が超過（22.3）** |
| Soul Speed / Swift Sneak | Bridge modifier **1.5 / 0.6**（属性NBTで実測。バニラの追加modifierなし） | PASS ×2 |
| Piercing | `entity_interaction_range` **19.0**（基礎3.0 + 16.0）、近接で2体に同時ヒット | PASS ×2 |
| Efficiency AoE | 1回の破壊で **24ブロック**（上限48以内）、破壊 21ms、空中走査 52ms、TPS 20 | PASS ×2 |
| Thorns（双方5部位） | THORNSイベント **1回のみ**、片側5部位も1回、自己反射0 | PASS ×2（S1/S2） |
| Thorns 反射率 | 攻撃 **1,159.5** → THORNS **5,797.5**（比 **5.00**、武器のSharpnessで増幅されない） | PASS ×2 |
| Infinity ハニーボトル3個＋瓶2個 | 3→3、瓶2→2、予算 102399/102400 | PASS ×2 |
| Infinity パン | 最後の1個 1→1、満杯64→64 | PASS ×2 |
| Infinity 水バケツ | 設置後 water_bucket 0 / bucket 1（返却なし） | PASS ×2（S1/S2） |

### 22.3 実測で判明した問題（新jarでも再現）
1. **Sweeping Edge の再帰（P0級）**: 両手Sweeping 2048で1回攻撃すると、**27ms以内に `ENTITY_ATTACK` が120回**、同一ゾンビに連鎖（ダメージ 0.05→0.07…と増加）。15分TPSが **9.0** まで低下（`sweep-recursion.json`）。`splashSweep` の `living.damage(splash, attacker)` が再び `applySweeping` を呼ぶため。高HP・複数体ではさらに増える。**最小修正案**: `ArmorEnchantListener` のTHORNSと同様の再入ガード（ThreadLocal/攻撃中Set）を `applySweeping` に入れる、またはsplashダメージを `ENTITY_SWEEP_ATTACK` 系のDamageSourceにして `ENTITY_ATTACK` 分岐に入れない。
2. **Fire Aspect の合計が400 tickを超える**: 両手2048の実測は **20,399 tick**（バニラ保存Lv255のFire AspectがBridgeの400を上書き）。Bridge単独は399。計画の「400 tickで止まる」は**合計では未達**。
3. **Frost Walker の合計が半径8を超える**: 両手（Lv255）はx=25まで全氷（バニラFrost Walkerの効果）。Bridge単独は半径8。計画の「8m」は**合計では未達**。
4. **Fortune の実測追加ドロップが想定より少ない**: 片手2048（Bridgeのみ）で **20個（F1）/31個（F2）**。128ロール×95%の期待値（約122）に届かず。暴走はしないが、「128ロール」を実機で示せていない。
5. **Looting のXP実測が 80（F1）/61（F2）**。上限超過はないが、+128を実機で示せていない。
6. **Knockback の実測Motionは約2.4 b/t**（攻撃から約3tick後、摩擦込み）。Bridgeの4.0は単体テストで固定。バニラLv255分を含む合計は未分離。

### 22.4 未完・実測できなかった項目（PASSにしない）
- **爆発（PC-02）**: 設置・TNT・復元の一連を安定して再現できず（items 0/1）。ダブルチェスト27+27、`doTileDrops=false`、相方ブロック、復元失敗は**未確認**。
- **Silk（PC-06）**: ローカル掘削でブロックが破壊されず（`air=false`）、バニラ対象・budding・設置→破壊抽選なし・落下砂・ピストン・水流・マーカ掃除の**実測が未完**。抽選100%はユーザー承認済みでFAIL扱いにしない。単体の `PlacedBlockTracker` / `SilkMining` はPASS。
- **Riptide（§21）**: ボットの `use_item` がVia経由でサーバーに届かず、`Motion` が0のまま（水中・雨・上向き・CD・オフハンドすべて）。**発火自体を実機で確認できていない**。コード/単体はPASS。
- **Wind Burst / Density**: スマッシュ攻撃の再現が不安定（wind null、densityは落下3.2で3,299のみ）。上限10,240の実測は未完。単体はPASS。
- **Bane の400tick鈍足**: 抵抗付き個体で計測しようとしたが effect を読めず（-1）。単体は400でPASS。
- **Infinity のブロック/チェスト/移動・分割**: 水バケツと食料はPASS。ブロック設置・コンテナ中身・移動/分割の実測は未完。
- **Riptide/爆発/Silkの「2回連続PASS」は未達**。B-131全体の2回連続PASS・カバー完了まで**CLOSEDにしない**。

### 22.5 判定
- 新jarの**単体120件はPASS**。A/B/Dの主要cap（Sharpness/Smite/Impaling/Piercing/AoE/Thorns/Soul/Swift/Infinity食料・バケツ）は**2回連続PASS**。
- ただし **Sweeping再帰（P0）**、**Fire/FrostのバニラLv255による上限超過**、Fortune/Lootingの実測不足、爆発/Silk/Riptide/Wind/Densityの未完了により、**B-131はCLOSEDではない**。修正は実装担当へ戻す。

---

## 23. 追加修正後の再検証（2026-11-14、jar `BEA777BB…`）

> Sweeping再帰ガード・Fire合計400・Frost合計半径8の追加修正を受けた、新jarだけでの再実測。旧jarの結果は最終判定に使っていない。**B-131はCLOSEDではない。**

### 23.1 ビルド
| 項目 | 内容 |
|---|---|
| jar | `FuguEnchantBridge-0.1.0-S10.jar` / SHA256 **BEA777BBCE44C65C763B8362B2CE3F9DE2980032498AF0053F812062AD0B418A** |
| 単体 | `:fugu-enchant-bridge:test --rerun-tasks` → **126 tests / 0 failures / 0 skipped** |
| 環境 | 新規フラットworld、`127.0.0.1:11431`、新規DB、Via＋FuguEnchantBridge＋fresh Core/Gacha＋検証専用B131Probe。本番・既存検証・実DB・秘密は未使用 |
| 証拠 | `…\b131-enchant-verify\evidence\R1-suite.json` / `R2-suite.json` / `T1-suite.json` / `T2-suite.json` / `V1-suite.json`、`*-server*.log`、`*-chat.log` |

### 23.2 修正後の2回連続PASS（R1/R2、T1/T2）
| 項目 | 実測 | 判定 |
|---|---|---|
| **Sweeping** 両手2048・3体 | **4イベント / 5ms**、TPS 19.9 / 19.9 / 19.0（旧: 120イベント / 27ms / TPS 9.0） | **PASS ×2**。再帰なし・線形・TPS回復 |
| **Fire** 両手Lv255 | 攻撃直後 **399**、150ms後 **395**、450ms後 **387** tick。既存火1,000は **993 / 994** のまま（消さない） | **PASS ×2**（合計400以下、既存火保持） |
| **Frost** 両手Lv255 | 新規氷は中心から8以内（x=13/16のみ）。x=19〜24は水。既存のx=25の氷は残存 | **PASS ×2**（新規は8以内、既存氷は消さない） |
| 回帰（変更外） | Sharpness **10,375**、Smite **10,884.5**、Piercing reach **19.0**、Soul **1.5**、Swift **0.6** | **PASS ×2**。他のcapに変化なし |

Fireの既存火は自然減衰で993/994（1,000から数tick分）。400へ切り下げていないことを確認。**Flame**は矢が命中せず `-1`（未確認）。

### 23.3 追加修正後に残った問題
1. **爆発の復元アイテムが近距離TNTで消える**: エンチャント土をTNT（1.5ブロック）で爆破 → ブロックは空気、復元アイテムは **0個**（`V1-suite.json`）。スナップショットは復元処理で消費されている（`placed-enchant-snapshots.yml` が停止時0バイト）。ダブルチェスト（TNT 2ブロック）は16アイテムが残ったが、チェスト本体のNBTを特定できず、**27+27の正確性は未確認**（最初の3個はダイヤで、チェスト本体ではなかった）。**復元ドロップを爆発処理の後（次tick）または爆風外へ出す**必要がある。近距離TNTで「復元1個」を保証できない。
2. **Silk**: 天然石は **1個ドロップ＋抽選1回（100%）** を確認（`V2-suite.json`。以前の0個はボットの自動ピックアップによる数え漏れ）。**設置→破壊、落下砂、ピストン、水流、budding、鉱石の従来抽選は今回未完了**。設置マーカー移動の実機確認は未完。
3. **Riptide**: 明示 `use_item`（hand/sequence/rotation）でも `Motion` が0のまま。`block_place` は届くがRiptideは発火しない。**ボット/Via経由の発火は未確認**（製品コード・単体はPASS）。
4. **Flame**: 矢が命中せず未確認。
5. Infinityのブロック/チェスト/移動・分割、Wind/Density、Bane鈍足は**新jarで未再検証**。

### 23.4 判定
- 追加修正の主目的（Sweeping再帰・Fire合計400・Frost合計8）は**2回連続PASS**。126単体もPASS。
- ただし**爆発の復元アイテム消失（近距離TNT）**、Silkの設置移動系、Riptide、Flame、Infinity残り、Wind/Density、Baneが未完。**B-131はCLOSEDではない**。

---

## 24. 爆発「次tick配布」修正後の再検証（jar `55EAC676…`）

> 最新jarのみで実施。旧jarの結果は最終判定に使っていない。**B-131はCLOSEDではない。**

### 24.1 ビルド
| 項目 | 内容 |
|---|---|
| jar | SHA256 **55EAC6762695895787B1491AC5695642B167FE6C97C6693A6D60F071AC16A9D2** |
| 単体 | **128 tests / 0 failures / 0 skipped** |
| 環境 | 新規フラットworld・`127.0.0.1:11431`・新規DB・fresh Core/Gacha＋検証専用B131Probe。本番/既存検証/実DB/秘密は未使用 |
| 証拠 | `…\b131-enchant-verify\evidence\R3/R4-suite.json`（Sweep/回帰）、`T3/T4-suite.json`（Fire/Frost）、`X1-suite.json`（爆発）、`W1-suite.json`（Silk/爆発）、`riptide-diag.json`、`*-server*.log`、`target\plugins\b131-probe.log` |

### 24.2 最新jarで2回連続PASS（R3/R4、T3/T4）
| 項目 | 実測 | 判定 |
|---|---|---|
| Sweeping 両手2048・3体 | **4イベント / 6〜7ms**、TPS 19.9 / 19.9 / 19.9 | **PASS ×2** |
| Fire 両手Lv255 | 直後399、150ms後395、450ms後387。既存火1,000は993/994のまま | **PASS ×2** |
| Frost 両手Lv255 | 新規氷は中心から8以内。既存x=25の氷は残存 | **PASS ×2** |
| 回帰（変更外） | Sharpness 10,375 / Smite 10,884.5 / Piercing 19.0 / Soul 1.5 / Swift 0.6 | **PASS ×2** |
| Silk 天然石（ボット退避） | **stone 1個＋抽選1回（100%）**（W1） | PASS（最新jarで1回） |

### 24.3 爆発「次tick配布」の実測（未解決）
1. **近距離TNT（1.5）**: エンチャント土1個を爆破 → **エンチャント土アイテムが2個**（両方PDC付き）。1個のはずが**重複**。X1。実行後の `placed-enchant-snapshots.yml` は1行残存。
2. **両側エンチャントのダブルチェスト**: 27+27を充填してTNT → **チェスト本体0個**、**ダイヤ52個がバラで落下**（中身がバニラ経路で出た）。X2。
3. **片側エンチャント**: 実行により**0個**（X3）と、**チェスト1個（中身27）＋ダイヤ27個＝54**（W1）が混在。**再現性なし**。
4. **BlockExplode（リスポーンアンカー）**: アンカーは空気になったが、隣のエンチャント土は**0個**（爆風範囲/ blockList の確認が必要）。X4。
5. **doTileDrops=false**: エンチャント土は**0個**（X5）。
- 例外・`Deferred enchant restore` WARNはログに確認できず（文字コードのため未確定）。**次tick配布は一貫して「復元1個」を保証できていない**。修正は実装担当へ戻す。

### 24.4 Riptide の原因切り分け（最新jar）
- 検証専用Probeの `PlayerInteractEvent` ログで、水中・サバイバル・メインハンドTRIDENT・CDなしで
  `action=RIGHT_CLICK_AIR / hand=HAND / useItem=DEFAULT / inWater=true` が発火。
- **しかし `cancelled=true`**。`TridentEnchantBridgeListener.onRiptide` は `@EventHandler(priority=HIGH, ignoreCancelled=true)` のため、**HIGHより前にキャンセルされている場合は実行されない**。これが `Motion=0` の原因候補。
- 次の確認は HIGH 優先度のProbeで `cancelled` を測ること（今回未実施）。修正案は `ignoreCancelled=false` にしてアクション/アイテムを自前で検証する、または優先度を下げる。
- **単体PASSを実機PASSとして扱わない。**

### 24.5 未完（最新jar）
- 爆発の両側/片側チェスト・相方ブロック・復元失敗救済の**安定したPASS**。
- Silkの設置→破壊、落下砂、ピストン、水流、budding、天然鉱石の抽選（最新jarで未実施。天然石はW1でPASS）。
- RiptideのHIGH優先度でのキャンセル確認と発火。
- Flame（矢が命中せず-1）、Infinityブロック/チェスト/移動分割、Wind/Density、Bane鈍足（最新jarで未実施）。
- **B-131はCLOSEDではない。**

### 23.5 爆発復元の次tick配布 — 実装修正（2026-11-14）

**原因**: `BlockExplodeEvent` / `EntityExplodeEvent` の処理中に `dropItemNaturally` していたため、復元アイテムが同じ爆風に巻き込まれて即死し、snapshotだけが消費されていた（`V1-suite.json` の dirt 0）。

**修正**:
- 爆発時は `restoreSnapshot` を即時実行しない。`buildRestoredItems` で復元アイテム（チェストなら**壊した半身の `getBlockInventory()` 27枠**を内包）を作り、`ExplosionDropQueue` に**snapshotキー単位で1回だけ**予約する。
- `blockList` から除去＋`setType(AIR, false)` は予約成功時だけ。復元失敗（不正snapshot/デシリアライズ失敗）はブロックを残してバニラに任せる。
- **爆発処理の次tickに1バッチで配布**する。`dropItemNaturally` は爆発終了後なので爆風に巻き込まれない。複数の爆発・複数復元・BlockExplode/EntityExplodeの両方が同じキューにまとまる。
- **BlockBreak経路は従来どおり同期**（`onBreak` → `restoreSnapshot` 即時）。爆発だけがdeferred。
- 配布時はワールド/チャンクが利用可能か確認。利用不可なら**snapshotを消さず**ログを残す（その場では配布されない既知制限）。プラグイン無効化/クラッシュで次tick前に止まった場合もsnapshotは残る。
- ダブルチェストは、各半身のsnapshotから**その半身の27枠だけ**を復元し、相方の半身は残存ブロック/バニラドロップに任せる。両側にsnapshotがあれば27+27を別々のチェストアイテムとして1回ずつ。既存の `Chest#getBlockInventory()` 方針を維持。
- `setInvulnerable(true)` 等の新しい永続無敵仕様は追加していない。
- 配布成功後にsnapshotを削除するため、`placed-enchant-snapshots.yml` が0バイトになること自体は正常。**0バイト＝アイテム消失ではない**。実機ではアイテム実体（チェストNBT/中身）を確認する。

**単体**:
- `ExplosionDropQueueTest` 2件: 同じsnapshotキーを二重予約しない、drainで1回だけ取り出して空になる、次の爆発では再予約できる。
- `ExplosionRestoreTest` 2件（既存）: 復元成功=CLEAR、失敗=LEAVE_FOR_VANILLA。
- `DoubleChestSnapshotTest` 2件（既存）: Chestは半身Inventory、他Containerは単一Inventory。
- BlockBreakが同期であること、Block/Entity両イベントが同じキューを使うことはコード経路で確認（サーバー依存のため単体では時刻を模倣しない）。

| 項目 | 結果 |
|---|---|
| 単体 | `:fugu-enchant-bridge:test` **PASS**（128 tests / 0 failures / 0 skipped） |
| ビルド | `:fugu-enchant-bridge:build` **PASS**（jar SHA256 `55EAC6762695895787B1491AC5695642B167FE6C97C6693A6D60F071AC16A9D2`） |
| ライブ | **未実施**。B-131はCLOSEDにしない。 |

---

## 25. 爆発復元の安定化と Riptide キャンセル原因の修正（2026-11-15、jar `1FB1F0C4…`）

> 独立検証の失敗（§24.3）を実ログで切り分け、最小修正した。新規Temp Targetのみで自己確認。**正式な独立2回連続PASSは別担当。B-131はCLOSEDではない。**

### 25.1 実際の原因（推測ではなく実測）

1. **X1/X3/X5の「0個」の主因はハーネス側の床**（製品の復元失敗ではない）
   - 検証Probeに `ItemSpawnEvent` / `EntityRemoveEvent` を追加して実測したところ、復元DIRTは `item_spawn` され、その後に **y=85まで落下して `item_remove cause=DEATH`** していた。TNTで1層の床（y=99）が消え、下が空洞だったため。`stats` の半径8の外へ落ちたので0個に見えていた。
   - 床を y=91..99 の9層にした新規Targetでは、同じjarで **dirt 1個（PDC付き）** を安定して回収。X3の「0個」も同じ床落下で、復元チェストはスポーンしていた。
   - `setblock` の支持ブロックだけ残して床を厚くしないと、この検証は成立しない。**ハーネス由来を製品不具合と取り違えないこと。**

2. **ダブルチェスト中身のバラ54個は「復元アイテム＋バニラの二重ドロップ」**
   - 旧実装は `buildRestoredItems` で中身を復元アイテムへコピーした後、**ブロック側のlive inventoryを空にせず** `setType(AIR, false)` していた。爆発処理（`finalizeExplosion`）が同じ中身をもう一度ドロップするため、X2で **27+27がバラ**になり、その後復元チェストも27ずつスポーンしていた（Probeで `item_spawn` の時刻・座標・個数を確認）。
   - 修正: `clearRestoredContents(Block)` を追加し、`setType(AIR, false)` の**直前**に復元対象の半身だけを空にする。Chestは `getBlockInventory()`（半身27枠）、他Containerは `getInventory()`、Lectern/DecoratedPotも同様。`getState(false)`（live state）を使う。
   - `Chest#getBlockInventory()` 方針は維持。片側だけsnapshotの場合は、snapshot側27をチェストに、相方27をバニラのバラとして合計54（復元チェスト1＋素チェスト1＋ダイヤ27）。

3. **近距離TNTの「復元2個」は同一snapshotの二重処理**
   - `setType(AIR)` に伴う物理/イベント経由で `restoreSnapshot` が再度呼ばれ得る。既に予約済みのsnapshotキーは `pendingDrops.contains(locKey)` で復元しないガードを追加（前回追加分を今回の新jarで実測確認）。
   - 失敗時（不正snapshot/デシリアライズ不能）はブロックを残してバニラに任せる。配布成功後にのみsnapshotを削除する（配布前に消さない）。

4. **Riptide は「PaperがRIGHT_CLICK_AIRをLOWEST時点でキャンセル済み」だった**
   - 検証Probeを LOWEST / NORMAL / HIGHEST / MONITOR に置いて段階測定した結果、**水中・メインハンドTRIDENT・CDなし・useItem=DEFAULT** でも、**LOWESTの時点で `cancelled=true`**。素のTRIDENTでも同じ。Paperは「バニラが何もしない操作」を最初からキャンセル状態で発火する。
   - 旧 `HIGH + ignoreCancelled=true` はこのイベントを受け取れず、Riptideが不発だった。
   - 修正: `LOWEST, ignoreCancelled=false` で「既にキャンセル済み（バニラ由来）」を記録し、`HIGHEST, ignoreCancelled=false` で判定。
     - LOWESTでキャンセル済み（バニラ）→ 処理対象。
     - LOWESTでは未キャンセルで、後からキャンセル（他プラグイン/保護）→ **処理しない**。
     - `useItemInHand() == DENY` は常に拒否（キャンセルもCooldownも消費しない）。
     - メインハンドのみ。オフハンドのRiptideは引き続き無効。対象外操作（TRIDENT以外、水/雨外、CD中）は `false` のまま何もしない。
   - 補足: Bukkitの `setCancelled(true)` は `useItemInHand` もDENYにするため、他プラグインの「正当なキャンセル」はDENY判定でも止まる（実測: NORMALでキャンセル→発火せずCDも付かない）。

### 25.2 変更ファイル
- `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/PlacedEnchantSnapshotListener.java`
  - `clearRestoredContents(Block)` 追加、`setType(AIR)` 前に呼び出し。
  - `pendingDrops.contains(locKey)` による二重復元ガード。
  - 失敗時にsnapshotを消さずWARNを残す。
- `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/TridentEnchantBridgeListener.java`
  - LOWESTの事前キャンセル記録＋HIGHESTの二段判定（`shouldHandleInteract`）。
  - `ignoreCancelled=false`、`useItemInHand()==DENY` 拒否、メインハンド限定は維持。
- `fugu-enchant-bridge/src/test/java/dev/fugu/enchant/RestoredContentsClearTest.java`（新規2件）
- `fugu-enchant-bridge/src/test/java/dev/fugu/enchant/RiptideSafetyTest.java`（二段判定1件追加）

### 25.3 単体・ビルド
| 項目 | 結果 |
|---|---|
| 単体 | `:fugu-enchant-bridge:test` **PASS**（**131 tests / 0 failures / 0 skipped / 24 suites**） |
| ビルド | `:fugu-enchant-bridge:build` **PASS** |
| jar SHA256 | **1FB1F0C4494F0334E4D7C080C7FA8C58E34585A4036A8D2CF9D137DD2ACB1A0A** |

新規単体:
- `RestoredContentsClearTest`: Chestは `getBlockInventory()` だけをclearし、combined `getInventory()` はclearしない。他Containerは自分のInventoryをclearする。
- `RiptideSafetyTest#vanillaPreCancelIsHandledButLaterPluginCancelIsRespected`: `(pre=true, now=true)=true`、`(false,false)=true`、`(false,true)=false`。

### 25.4 自己確認（新規Temp Target `b131-verify2`、`127.0.0.1:11434`）
- world/DB/probeログは新規。本番・既存検証・実DB・`playerdata`・`bags.yml`・秘密は未使用。Probeは検証専用で製品外。
- 最終jar（`1FB1F0C4…`）で `explosion3.mjs` を実行（E6）: **X1〜X5 全PASS**
  - X1 近距離TNT: dirt **1個**（PDCあり）
  - X2 両側エンチャントダブルチェスト: **チェスト2個 × 中身27**、**バラのダイヤ0**
  - X3 片側エンチャント: 復元チェスト27＋素チェスト0＋バラ27＝**合計54**
  - X4 BlockExplode（リスポーンアンカー）: 隣のdirt **1個**
  - X5 `doTileDrops=false`: dirt **1個のみ**（余分なアイテムなし）
  - 実行後の `placed-enchant-snapshots.yml` は **0バイト**（配布成功後に削除。残留行なし）
- 同jarで `one_side_repeat.mjs`（片側チェスト3連続）: **3/3 PASS**（各27＋0＋27＝54）
- 同jarで `riptide_fix.mjs`（R6）:
  - 水中・素TRIDENT: LOWESTから `cancelled=true / useItem=DEFAULT`、HIGHESTもDEFAULT。**発火せずCDも付かない**
  - 水中・Riptide 2048: HIGHESTで処理され **CD=true**（=製品が発火経路に入った）。`item_spawn`/motionはmineflayerが水中でサーバー設定velocityを反映しないため0のまま（一時ログで `vel=(11.99,-0.50,0), inWater=true` を確認）
  - 他プラグイン相当の `useItemInHand=DENY`: **発火せずCD=false**
  - 他プラグイン相当の `setCancelled(true)`（useItem DENYになる）: **発火せずCD=false**
  - 雨・陸上: **Motion (0, 6.61, 3.53)** で実際に移動（発火を実測）
- 一時的な診断ログ（Queued/Delivering/Dropped deferred/RIPTIDE dbg）は最終jarから削除済み。失敗時のWARNのみ残す。

### 25.5 独立検証に残す条件
- 正式な**2回連続PASS**（爆発X1〜X5、片側チェスト、Riptide）。今回は自己確認1回＋片側3連続のみ。
- Riptideの**実クライアント**での水中発火（mineflayerは水中でプラグイン設定velocityを反映しない。サーバー側のvelocity/Cooldown設定までは確認済み）。
- MC 26.2のコンソールでは `/gamerule` が未登録のため、`doTileDrops` はBukkit API（検証Probeの `b131rules`）で設定した。製品の `GameRule.DO_TILE_DROPS` 判定コードは変更していない。
- 爆発配布が次tickまでに走らなかった場合（チャンク不在・例外）は、snapshotを残してWARNする既知制限のまま。中身はqueued item側にあり、配布されない限りメモリのみ（再起動で失われる）。今回はこの経路を実機で発火させていない。
- **B-131はCLOSEDではない。**


### 22.6 実装対応（2026-11-14）

#### Sweeping Edge 再帰（P0）— 修正済み

- `CombatEnchantListener` に **ThreadLocal の再入深度（最大1）** を追加。`applySweeping` の先頭で `canApplySweeping(selfTarget, depth)` を確認し、`splashSweep` は `guardedSweepDepth(...)` の **try/finally** 内で実行。splashダメージが `ENTITY_ATTACK` で再入しても、2世代目はSweepしない。攻撃者==対象もSweepしない。
- Paper 26.2の `DamageType` には Sweep 専用の型がない（`ENTITY_SWEEP_ATTACK` はバニラSweepの `DamageCause` で、任意の `damage()` に付与できない）。そのため **DamageSource依存ではなく再入ガード**を採用。バニラSweepの `ENTITY_SWEEP_ATTACK` 分岐と単一ヒットの処理は残した。
- 単体 `SweepRecursionTest` 4件: 深度0のみ許可、深度1/2拒否、自己対象拒否、ガード中の深度1、正常終了後の0復元、例外時のfinally復元、ネストで深度が戻ること。
- 実機での再帰完了確認は別担当（27ms/120イベント/TPS9.0の再現はしない。1回攻撃で `ENTITY_ATTACK` が増殖しないこと、TPSが戻ることを確認）。

#### Fortune の実測20/31 — コード変更なし（計測方法の問題）

- 入力は片手/オフハンドのFortune 2048で `mainOffProduct=2048`、`fortuneRolls=128`、`fortuneChance=0.95`。**ロール数は減っていない**。
- 検証ハーネスは `@e[type=item,distance=..10]` の**エンティティ数**を数えている。追加ドロップは1個ずつ別エンティティとして出るため、サーバーが近接スタックに**マージ**すると20/31エンティティでも中身の合計は約122個になり得る。**正しい確認は `Item.Count` の合計**（またはマージ無効の使い捨て環境）。上限128を超えないことは単体で固定済み。ゲーム挙動は変更しない。

#### Looting のXP実測80/61 — コード変更なし（ハーネスとXPオーブの問題）

- コードは死亡イベントの `droppedExp` に `rolls`（最大128）を加算する。**1死亡あたり+128**の静止仕様は維持。
- 検証ハーネスのkillループは「ゾンビが消えたらbreak」となっており、**1体だけ倒して終了**する（10体ループの意図と逆）。また `xp query points` は**拾った後のポイント**で、XPオーブは分割・飛散し、1.5秒では全部拾えない。80/61は「+128が発火していない」証拠にはならない。
- 実機の再測は「10体を確実に倒す」「XPオーブの合計 or しばらく待ってポイント」で行う。ドロップ行ごとの128ロールは変更しない。

#### Fire Aspect / Frost Walker — 当時の保留（のち §22.7 で合計上限を実装）

- 実測の20,399 tick / 半径25は、**バニラ保存Lv255の寄与**を含む合計。Bridge単体の上限は400 tick / 半径8で、単体テストはそのまま。
- 当時はユーザー判断待ちで変更しなかった。**2026-11-14 の選択で §22.7 の合計上限を実装済み。**

#### テストとビルド

| 項目 | 結果 |
|---|---|
| 単体 | `:fugu-enchant-bridge:test` **PASS**（124 tests / 0 failures / 0 skipped） |
| ビルド | `:fugu-enchant-bridge:build` **PASS**（jar SHA256 `648F4F224C8BF71DE2764C595A7C41176A2D74B5AF003A51C1B95D8B5E71DFF1`） |
| ライブ | **未実施**。B-131はCLOSEDにしない。 |

### 22.7 Fire / Frost の合計上限（2026-11-14 ユーザー選択）

**ユーザー決定**: Bridge寄与だけでなく、**バニラ保存Lv255や他リスナー由来も含めた最終結果**で、Fireは400 tick以内、Frostは半径8m以内。既存の他エンチャント上限・通常のアイテム使用は変えない。**Silk 100%許容、Riptide 12.0/5、mainOffProduct softClampなしの決定は変更しない。**

#### Fire Aspect / Flame

- `CombatEnchantListener` はFire Aspectのヒット時、**攻撃前の火tick**を捕まえて、**次tickに1回だけ**最終tickをclampする（全エンティティ走査なし。被害者ごとに1タスク）。
  - 未燃焼の被害者: バニラLv255が後から20,399 tickを入れても **400 tick**。
  - 既に1,000 tick燃えている被害者: 攻撃で消火しない（`max(400, 1000)=1000`）。**対象攻撃由来の上書き分だけ**を抑える。溶岩など既存の火は縮小しない。
  - 同じtickに複数ヒットしても、被害者ごとに1タスク・最も早い攻撃前値を使う。
- Flame（矢）は `RangedEnchantListener` で、次tickに矢の最終fire tickを400へclampする。新しい矢なので既存火の保持は不要。
- Baneの鈍足は火ではないため、既存の400 tick clamp（Bridge分）のまま。バニラBaneの合計は今回の対象外。
- 他プラグインが**次tickより後**に火を上書きした場合は対象外（残存リスク）。バニラのFire Aspectはダメージイベント後に適用されるため、この次tickで捕捉する。

#### Frost Walker

- `MovementEnchantListener` に `EntityBlockFormEvent`（Frost Walkerが作るFROSTED_ICEのイベント）を追加。**プレイヤーがFrost Walkerを所持**し、生成ブロックが既存実装と同じ**ブロック座標の円（dx²+dz² > r²）**で半径8を超える場合だけ `setCancelled(true)`。
- 既存の氷は消さない。新規生成だけを止める。Bridgeの `applyFrostWalker` も同じ中心・円で半径8のまま。
- 別プレイヤーの通常Frost（半径4以下）や、アーマースタンド/キツネのFrostは対象外（Bridge対象のプレイヤーに限定）。
- 設定 `frost-walker-radius-cap` が8未満なら、その値が合計上限になる。

#### 単体テスト・ビルド

- `FireFrostTotalCapTest` 2件: `capAttackFireTicks(20_399,0,400)=400`、既存1,000 tickは保持、低いcap、負値。`isOutsideFrostRadius(25,0,8)=true`、`(8,0)=false`、`(6,6)=true`、`(5,5)=false`。
- これらの単体は**最終イベント順序を保証しない**。実機の2回連続PASSは別担当で、Fireは「攻撃直後〜数tick後の `Fire` NBT」、Frostは「中心から8を超える新規FROSTED_ICEがない」ことを確認する。

| 項目 | 結果 |
|---|---|
| 単体 | `:fugu-enchant-bridge:test` **PASS**（126 tests / 0 failures / 0 skipped） |
| ビルド | `:fugu-enchant-bridge:build` **PASS**（jar SHA256 `BEA777BBCE44C65C763B8362B2CE3F9DE2980032498AF0053F812062AD0B418A`） |
| ライブ | **未実施**。B-131はCLOSEDにしない。 |

---

## 26. 爆発live clear・Riptide二段判定の修正後 独立再検証（2026-11-15、jar `1FB1F0C4…`）

> 最新jarのみで実施。**B-131はCLOSEDではない。**

### 26.1 ビルド・環境
| 項目 | 内容 |
|---|---|
| jar | SHA256 **1FB1F0C4494F0334E4D7C080C7FA8C58E34585A4036A8D2CF9D137DD2ACB1A0A** |
| 単体 | **131 tests / 0 failures / 0 skipped** |
| 環境 | 新規フラットworld・`127.0.0.1:11431`・新規DB・fresh Core/Gacha＋検証専用Probe（`b131rules`/`b131deny`/`b131cancel`/stage）。本番/既存検証/実DB/秘密は未使用 |
| 証拠 | `…\b131-enchant-verify\evidence\I1/I2-suite.json`（爆発X1〜X5）、`I1O/I2O-suite.json`（片側3連続）、`I1R/I2R-suite.json`（Riptide）、`R5/T6-suite.json`（回帰）、`S3-suite.json`（Silk）、`target\plugins\b131-probe.log` |

### 26.2 爆発（厚い床 y=91..99、TNT y=100）
- **I1: X1〜X5 全PASS**（dirt 1/PDC、両側チェスト27+27/バラ0、片側27+0+27=54、アンカーdirt 1、doTileDrops=falseでdirt 1）。X後 `placed-enchant-snapshots.yml` は **0バイト**（残留なし）。
- **I2: X1/X2/X4/X5 PASS、X3は 27+0+26=53**（バラが1個消失）。**両側エンチャントX2は2回連続安定**（27+27、バラ0）。
- **片側3連続**: I1Oは **54/54/54**、I2Oは **54/33/54**（2回目でバラが6個に減少）。**素の半身（バニラ側）の中身は爆風で消失し得る**。Bridgeが復元するエンチャント半身は常に27。
- 結論: 次tick配布・live clear・pending二重ガードは**dirt/両側チェスト/アンカー/doTileDropsで有効**。**片側チェストの「バラ27」はバニラ爆発の巻き添えで不安定**。X1〜X5の2回連続PASSは未達（X3 53）。製品側で素の半身も次tick配布するか、仕様としてバニラ損失を許容するかの判断が必要。

### 26.3 Riptide（2回連続PASS）
- I1R/I2R とも、水中・メインハンドTRIDENT: `LOWEST cancelled=true/useItem=DEFAULT` → `HIGHEST useItem=DENY`、**CD=true**、サーバーvelocity **vx=11.9895 / vy=-0.5025**（12 b/t）。
- 素Trident: HIGHEST DENYなし、**CD=false / v=0**。
- プラグインDENY: NORMAL/HIGHEST DENY、**CD=false / v=0**。プラグインcancel（DENY化）も **CD=false**。
- 雨天: **CD=true**、サーバーvelocity **(0, 8.7045, 8.2603)**（合成約12）。NBT Motionは陸上/雨天で **(0, 6.61, 3.53)**、水中は0（mineflayerの水中同期制約）。
- 結論: **イベント段階・サーバー側velocity・CDは2回連続で確認**。実クライアントの見た目/水中の同期は未確認。

### 26.4 回帰（最新jar）
- R5: Sweeping **4イベント / 12ms**、TPS 19.9/19.9（15mは起動直後0）。Sharpness **10,375**、Smite **10,884.5**、Piercing **19.0**、Soul **1.5**、Swift **0.6**。
- T6: Fire 直後**399** / 150ms **394** / 450ms **387**、既存火1,000は**993**。Frostは新規8以内・既存氷残存。
- 最新jarでの回帰は**各1回**（爆発/Riptide以外のコードは55EAと同一。55EAで2回連続済み）。

### 26.5 Silk（最新jar）
- 天然石: **stone 1個**。Gachaの抽選メッセージはチャットに **@36,100,-45** を確認（自動カウントは色コード/到着タイミングで0になり不安定）。
- budding: **0個**。落下砂: **1個・抽選0**（PASS）。
- 設置→破壊/ピストン/水流は、設置後に**メインハンドが空**（Silkはオフハンド）のまま掘ったため、`onBreakSilk` のバニラdrop probeが空手になり**ドロップ0**。**ハーネス不備**であり、製品の設置マーカー判定そのものは未完了。
- 副次発見: **オフハンドのみSilk**でメインハンドが空だと、BridgeのSilkレベルはあってもdrop probeが空手で**ドロップしない**（メインハンドにSilk工具が必要）。仕様/実装の確認対象。
- 天然鉱石の抽選はチャットメッセージで確認したが、自動カウントは不安定。**設置→破壊/ピストン/水流の完了にはメインハンドSilkで再試験が必要**。

### 26.6 未完（最新jar）
- 片側チェストの「バラ27」安定化（バニラ半身の爆風損失）。
- Silk設置→破壊/ピストン/水流（メインハンドSilkでの再試験）。
- Infinityブロック/チェスト/移動分割、Flame命中、Wind/Density、Bane鈍足（最新jarで未実施）。
- 爆発X1〜X5の2回連続PASS（X3 1回53）。
- 実クライアントでのRiptideの見た目・水中同期。
- **B-131はCLOSEDではない。**

---

## 27. 片側Bridgeダブルチェストの「素の半身も含めて全体保護」（2026-11-15、jar `36F44A6A…`）

> ユーザー確定: 片側だけBridgeエンチャントのダブルチェストも、爆発で消える**両半身・各27枠・本体2個**を1セットで復元する。**実際に爆発blockListへ入った側だけ**配布し、爆発範囲外で残った半身はその場に残す。**B-131はCLOSEDではない。**

### 27.1 ユーザー選択と実装
- 対象: `Material.CHEST` / `TRAPPED_CHEST` の**連結したダブルチェスト**で、片方だけがBridgeの設置snapshotを持つ場合。
- 追加した判断（`shouldQueuePlainChestHalf`）:
  - その半身自身はsnapshotを持たない（snapshot側は従来の復元経路）。
  - 連結した相方は実在するChestで、**相方がsnapshotを持つ**。
  - その半身自身が**今回の爆発blockListに入っている**。
  - まだqueueされていない。
- 追加した処理（`queuePlainChestHalf`）:
  - 素の半身の**その半身の27枠だけ**（`Chest#getBlockInventory()`）を、素のチェスト本体（`CHEST`/`TRAPPED_CHEST`）の`minecraft:container` componentへ1回だけ詰めて次tick配布キューへ。
  - 配布成功後にのみキューから外す。素の半身には元々snapshotが無いため、snapshot削除は起きない。
  - キュー投入後に**素の半身のlive inventoryもclear**してから `setType(AIR)`。バニラが残り中身を二度出さない。
- 連結判定（`pairedChestHalf`）: 同じfacingのLEFT/RIGHTで、`getInventory()`が `DoubleChestInventory` のときだけ相手とみなす。単チェスト・不完全な連結・別facingは `null`。
- 失敗時（Chestでない、`DoubleChestInventory`でない、loot table付き、読み取り例外）は**queueもclearもせず**、その半身をblockListに残してバニラへ返す（データを消さない）。
- 通常破壊（`BlockBreakEvent`）・単チェスト・他Container・両側snapshotの従来経路は変更していない。`BlockExplodeEvent` / `EntityExplodeEvent` は同じ `clearRestored` を通る。

### 27.2 正確な期待値（曖昧にしない）
| ケース | 爆発blockList | 復元アイテム | ワールドに残る半身 | snapshot |
|---|---|---|---|---|
| 片側Bridge・両半身が対象 | 2半身 | **本体2個（Bridge 1＋素 1）、中身54（27+27）、バラ0** | なし（両方AIR） | Bridge側の行は配布後削除。素側は元々なし |
| 両側Bridge・両半身が対象 | 2半身 | **本体2個（両方PDC付き）、中身54、バラ0** | なし | 2行とも配布後削除 |
| 両側Bridge・片側だけ対象 | 1半身 | **本体1個（PDC付き27）** | 残った半身は**その場に27のまま**（アイテム化しない） | 残った側の行は**保持**、配布側は削除 |
| 片側Bridge・Bridge半身だけ対象 | 1半身 | **本体1個（PDC付き27）** | 素の半身はその場に27のまま | Bridge側の行は削除 |
| 片側Bridge・素の半身だけ対象 | 1半身 | **本体1個（素、27）** | Bridge半身はその場に27のまま | Bridge側の行は**保持** |
| 単チェスト（snapshot有/無） | — | 従来どおり（snapshot有=復元1個、無=バニラ） | 従来どおり | 従来どおり |
| 両半身とも素（Bridgeなし） | — | **何もしない（バニラ）** | 従来どおり | なし |

補足: 素のチェスト本体はバニラのチェストdropと同じくカスタム名/ロックを引き継がない（中身は`container` componentで保持）。loot table付きの素チェストはロール前のため対象外（バニラへ返す）。

### 27.3 変更ファイル
- `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/PlacedEnchantSnapshotListener.java`
  - `pairedChestHalf(Block)`、`shouldQueuePlainChestHalf(...)`、`queuePlainChestHalf(...)`、`buildPlainChestItems(...)` を追加。
  - `clearRestored` で「破壊されたblockListの位置集合」を作り、snapshot半身の処理後に、同じ爆発で壊れる連結素半身もqueue。
  - 既存の `clearRestoredContents` / `pendingDrops` 二重ガード / 次tick配布をそのまま利用。
- `fugu-enchant-bridge/src/test/java/dev/fugu/enchant/OneSidedDoubleChestTest.java`（新規10件）
  - 判断行列: 両側snapshot、片側snapshot、素の半身がblockList内、blockList外、両方素、単チェスト、既にqueue済み。
  - 連結判定: 同じfacingの左右、SINGLE、別facing、`DoubleChestInventory`でない、の5件。

### 27.4 単体・ビルド
| 項目 | 結果 |
|---|---|
| 単体 | `:fugu-enchant-bridge:test` **PASS**（**141 tests / 0 failures / 0 skipped / 25 suites**） |
| ビルド | `:fugu-enchant-bridge:build` **PASS** |
| jar SHA256 | **36F44A6A6D3615395E75775413C94E5E1A65DFB035E2B0C623AA147E86F9C12E** |

### 27.5 自己確認（新規Temp Target `b131-verify2`、`127.0.0.1:11434`）
- world/DB/probeログは新規。本番・既存検証・実DB・`playerdata`・`bags.yml`・秘密は未使用。
- **実TNT・片側Bridgeダブルチェスト（両半身が爆発）**: `one_side_protect.mjs` を最終jarで **P4: 3/3 PASS**、**P5: 3/3 PASS**（計6回）。
  - 毎回 **チェスト2個（PDC有1・無1）× 各27＝54**、**バラのダイヤ0**、両ブロックAIR、`placed-enchant-snapshots.yml` は0バイト。
- **合成EntityExplodeEventでblockListの片側ケース**（検証専用Probeの`b131synth`、製品外）: 最終jarで **Y10: 4/4 PASS**、**Y11: 4/4 PASS**（計8回）。
  - 1) Bridge半身だけ対象: 復元チェスト1（PDC・27）＋残存素半身27。
  - 2) 素の半身だけ対象: 復元素チェスト1（27）＋残存Bridge半身27＋snapshot行保持。
  - 3) 両半身対象: チェスト2（PDC有1・無1）×27、バラ0、両方AIR。
  - 4) 両側Bridgeで片側だけ対象: 復元1（PDC・27）＋残存Bridge半身27＋残存側snapshot保持。
  - `b131synth` の `remaining=0` は**製品がqueueしたblockをblockListから除去したため**（不具合ではない）。またハーネスは配布直前にボットを遠ざけないと復元アイテムを拾うため、`pair()`後にテレポートしてから計測する（Y9の1件はこの拾いによるハーネス不備。製品は配布済み）。
- **回帰E9（最終jar）**: X1〜X5 全PASS。X1 dirt 1/PDC、X2 27+27/バラ0、X3 **27+27（本体2）/バラ0**、X4 アンカーdirt 1、X5 doTileDrops=falseでdirt 1のみ。`placed-enchant-snapshots.yml` 0バイト。
- **Riptide R7（jar `4986…`。Tridentコードは今回未変更）**: 水中RiptideはCD=true・サーバーvelocity `(11.9895, -0.5025, 0)`、素TridentはCD=false、DENY/キャンセルはCD=false、雨天はvelocity約12で発火。変更前と同一。
- Sweeping/Sharpness等の回帰は、今回の変更が`PlacedEnchantSnapshotListener`のみで他コードを触っていないため、§26の既存2回連続結果を維持（再実行はしていない）。

### 27.6 独立実機で確認すべきこと
- 実TNT・片側Bridgeダブルチェストの**正式2回連続PASS**（自己確認は各3回だが、独立担当の再実行が必要）。
- 実TNTで**片側だけが爆発blockListに入る**状況（遮蔽物などで片半身が残る）の再現。今回は合成イベントで確認。
- 実クライアントで、復元された素チェスト本体の見た目（カスタム名なし）と中身27が期待どおりか。
- `TRAPPED_CHEST` の片側ペア、loot table付き素チェスト（対象外でバニラへ返る）の実機確認。
- Silk設置→破壊/ピストン/水流、Infinity残り、Flame、Wind/Density、Bane、Riptideの水中同期は§26から継続。
- **B-131はCLOSEDではない。**

---

## 28. 「素の側も全体保護」修正後の独立受入（2026-11-15、jar `36F44A6A…`）

> 最新jarのみで実施。**B-131はCLOSEDではない。**

### 28.1 ビルド・環境
| 項目 | 内容 |
|---|---|
| jar | SHA256 **36F44A6A6D3615395E75775413C94E5E1A65DFB035E2B0C623AA147E86F9C12E** |
| 単体 | **141 tests / 0 failures / 0 skipped** |
| 環境 | 新規フラットworld・`127.0.0.1:11431`・新規DB・fresh Core/Gacha＋検証用Probe（`b131synth`/`b131rules`/`b131deny`/`b131cancel`/stage/velocity）。本番/既存検証/実DB/秘密は未使用 |
| 証拠 | `…\b131-enchant-verify\evidence\J1/J2-suite.json`（実TNT片側）、`K1/K2-suite.json`（合成blockList）、`I3/I4-suite.json`（X1〜X5）、`R1/R2-suite.json`（Riptide）、`S4/S5-suite.json`＋`*-chat.log`（Silk）、`R6/T7-suite.json`（回帰）、`target\plugins\b131-probe.log` |

### 28.2 実TNT・片側Bridgeダブルチェスト（2回連続）
- J1/J2 各 **3/3 PASS（計6/6）**: 両半身が爆発対象。
- 復元は**チェスト本体2個（PDC有1・無1）× 各27 = 54**、**バラのダイヤ0**、両方AIR。`placed-enchant-snapshots.yml` は配布後0バイト。
- 両側Bridge（X2）も I3/I4 で2回連続 27+27 / バラ0。

### 28.3 片側だけblockListに入る合成ケース（2回連続）
- K1/K2 各 **4/4 PASS（計8/8）**:
  1. Bridge半身だけ対象: 復元 **PDCチェスト1（27）**、残った素半身は**その場に27**、バラ0。
  2. 素半身だけ対象: 復元 **素チェスト1（27）**、残ったBridge半身は**その場に27**、Bridge側snapshotは保持。
  3. 両半身対象: **2本体（PDC有1・無1）× 27**、バラ0、両方AIR。
  4. 両側Bridgeで片側だけ対象: 復元 **PDC 27**、残存Bridge半身27、残存側snapshot保持。
- 単チェスト・通常BlockBreakの回帰は既存経路のまま（X1/I3、S2/S5の通常破壊で副作用なし）。

### 28.4 X1〜X5（2回連続）
- I3/I4 全PASS: X1 dirt 1/PDC、X2 27+27/バラ0、**X3 27+27（本体2）/バラ0**、X4 アンカーdirt 1、X5 doTileDrops=falseでdirt 1のみ。全滅ケースのsnapshotは0バイト。

### 28.5 Riptide（2回連続）
- R1/R2: 水中Riptideは **CD=true / サーバーvelocity vx=11.99, vy=-0.50**（12 b/t）。素Tridentは **CD=false / v=0**。DENY/キャンセルは **CD=false / v=0**。雨天は **CD=true / v=(0, 8.70, 8.26)**。
- NBT Motionは陸上/雨天 **(0, 6.61, 3.53)**、水中は0（mineflayerの水中同期制約）。**イベント/CD/サーバーvelocityは2回連続PASS**。

### 28.6 Silk（最新jar、メインハンドSilkで再設定）
- 天然石: **1個**、チケットメッセージ `@36,100,-36` あり。天然ダイヤ鉱石: **1個**、`@36,100,-45` あり。
- 設置→破壊: **1個・チケットなし**（`@36,100,-39` なし）。ピストン移動: **1個・チケットなし**（`@38,100,-31` なし）。
- budding: **アイテム0**（`@36,100,-42` の抽選メッセージはあり。自然ブロックの抽選であり設置・移動由来ではない）。
- **落下砂: アイテム1個だがチケットメッセージ `@34,100,-36` あり → 「movingで0」失敗**。設置砂のマーカーが着地後に消える/引き継がれない製品問題。
- 水流テストは石が壊れず**ハーネス未完**（水設置前の石配置確認が必要）。
- 自動rollカウントはチャットの色コード/到着タイミングで0になり不安定。判定はチャットの座標メッセージで行った。

### 28.7 回帰（最新jar）
- R6: Sweeping **4イベント / 7ms**、TPS 19.8/19.8。T7: Fire **399 → 395 → 387**、既存火1,000は**994**。Frostは新規8以内・既存氷残存。
- Soul/SwiftのR7はパーサの250文字窓がsoulの1.5を拾い「swift 1.5」でFAIL（**ハーネス解析不備**。36F44は該当コード未変更、1FB1で1.5/0.6を実測済み）。

### 28.8 未完（最新jar）
- **落下砂の設置マーカー移動（ticket 0）**。
- 水流テスト（ハーネス）。
- Infinityブロック/チェスト/移動分割、Flame命中、Wind/Density、Bane（36F44で未実施。発動条件の個別確立が必要）。
- 実クライアントでのRiptideの見た目・水中同期、復元された素チェスト本体の見た目。
- Soul/SwiftのR7パーサ修正後の再確認。
- **B-131はCLOSEDではない。**

---

## 29. 落下砂の設置マーカー移転（S4/S5のチケット抽選）修正（2026-11-15、jar `67EFFCB3…`）

> 独立受入S4/S5で再現した「設置した砂が落下→着地→破壊で抽選1回」の原因を実イベント順で特定し、最小修正した。**B-131はCLOSEDではない。**

### 29.1 実際の原因（Probe実測）
- Paperは落下ブロック1個につき `EntityChangeBlockEvent` を**2回**発火する（検証Probeで実測）。
  1. **source→AIR**（落下開始）: `origin=null`、`block=34,102,-36`、`from=SAND`、`to=AIR`
  2. **landing**（着地）: `origin=34,102,-36`、`block=34,100,-36`、`from=AIR`、`to=SAND`
  - 直後に `EntityRemoveEvent`（`cause=DESPAWN`、`origin=34,102,-36`）。
- 旧 `ToolEnchantListener.onFallingLand` は、1回目の `to=AIR` を「落下失敗」とみなし、`fallingOrigin()` の `getLocation()` フォールバック（originがnullなので現在位置＝source）で **sourceの設置マーカーを削除** していた。
- 2回目の着地で `transfer(source, landing)` を実行しても、sourceマーカーは既に無いため移転されず、着地位置は「自然ブロック」になった。`onFallingRemove` はsourceをremoveするだけ（landingは残らない）。
- 結果: 着地した設置砂をSilkで壊すと `PlacedBlockTracker` に載っておらず、`onSilkChestProc` が抽選を1回実行（S4/S5の `@34,100,-36`）。砂・砂利・concrete powderで共通。

### 29.2 修正
- 新規 `FallingMarkerTracker`（`PlacedBlockTracker` の上に載る小さな状態機械）:
  - **source→AIR**: 位置を記録するだけ。マーカーは**消さない**。
  - **landing**: `origin`（無ければ記録したsource）から着地位置へ `transfer`。`landed` にUUIDを記録。
  - **remove**: `landed` の場合は**何もしない**（着地位置のマーカーを消さない）。未着地（void/爆発/kill）の場合だけsourceマーカーを削除。
  - `noteSource` は着地後の遅延/重複sourceイベントを無視。
- `ToolEnchantListener`:
  - `fallingOrigin()` の `getLocation()` フォールバックを廃止（着地後の現在位置でsourceを誤削除しない）。
  - `onFallingLand`/`onFallingRemove` を上記トラッカーへ委譲。
- 自然に発生したFallingBlockはsourceマーカーが無いため `transfer` が失敗し、**着地位置にマーカーを作らない**（自然砂の抽選は従来どおり）。
- ピストン移動・水流・設置そのままの経路は変更なし。`PlacedBlockTracker` の10万件上限（超過時は全消去してガードを弱める既存仕様）も変更なし。

### 29.3 変更ファイル
- `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/FallingMarkerTracker.java`（新規）
- `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/ToolEnchantListener.java`
- `fugu-enchant-bridge/src/test/java/dev/fugu/enchant/FallingMarkerTrackerTest.java`（新規7件）

### 29.4 単体・ビルド
| 項目 | 結果 |
|---|---|
| 単体 | `:fugu-enchant-bridge:test` **PASS**（**148 tests / 0 failures / 0 skipped / 26 suites**） |
| ビルド | `:fugu-enchant-bridge:build` **PASS** |
| jar SHA256 | **67EFFCB3932EB2A837078F0BE0302680E793202171E86C685DD41AC416A570BE** |

単体で固定した順序:
- source→AIRではマーカーが残る。
- landingでsource→着地位置へ移り、続くremove（DESPAWN）でも着地マーカーが残る。
- 未着地removeはsourceマーカーを消す。
- 自然落下はマーカーを作らない。
- 複数同時落下で各UUIDが独立。
- 着地後の遅延sourceイベントを無視。

### 29.5 自己確認（新規Temp Target `b131-verify2`、`127.0.0.1:11434`）
- 最終jar（`67EFFCB3…`）で `falling_fix.mjs` を **F3: 6/6 PASS**、**F4: 6/6 PASS**（計12回）。
  - 設置砂・その場破壊: 抽選0
  - 設置砂・落下→着地→破壊: **抽選0**（修正前F1は1）
  - 設置砂利・落下: 抽選0
  - 設置concrete powder・落下（乾燥着地はpowderのまま）: 抽選0
  - **自然砂・落下の対照**: 抽選1（過剰抑止なし）
  - 設置砂2個同時落下: 抽選0
- 独立検証と同じ `silk_final.mjs` を新規Targetへコピーして実行（S6）:
  - **S4-falling-sand PASS（rolls 0）**。チャットに `@34,100,-36` は出ず、自然の `@36,100,-36` / `@36,100,-42` / `@36,100,-45` のみ。
  - S2-placed-stone / S5-piston もPASS。
  - S1/S3は既知のロールパーサ（文字化け正規表現）で0カウント、S6-waterはハーネス未完（製品の問題ではない）。

### 29.6 独立検証で確認すべき残件
- 修正jarでS4/S5の**正式2回連続PASS**（自己確認はF3/F4の12回とS6の1回）。
- 水流テストのハーネス修正（水設置前の石配置確認）。
- S1/S3のロールカウントをチャット座標で判定するよう修正。
- concrete powderを**水中着地**させた場合のマーカー移転（乾燥着地はpowderのまま）。
- 100k上限到達時に移転が全消去される既知の弱化（従来仕様）の実機影響確認。
- **B-131はCLOSEDではない。**

---

## 30. 最新jar `67EFFCB3…` の独立最終検証（2026-11-15）

> 同一jar **67EFFCB3932EB2A837078F0BE0302680E793202171E86C685DD41AC416A570BE** のみ。単体 **148 tests / 0 failures / 0 skipped**。新規フラットworld・`127.0.0.1:11431`・新規DB・fresh Core/Gacha＋検証Probe。本番/既存検証/実DB/playerdata/bags.yml/秘密は未使用。製品コード・単体テストは未変更。**B-131はCLOSEDにしない。**

### 30.1 Silk（v3ハーネス S9 / S10 の2回連続、全PASS）

| ステップ | 実測（S9 / S10） |
|---|---|
| S0 天然石・素のダイヤピッケル | 1個・チケット**0**（両方） |
| S1 天然石・両手Silk 2048 | 1個・チケット**1** `@36,100,-36`（到着 **317ms / 316ms**） |
| S2 設置→破壊 | 1個・チケット**0**（両方） |
| S3 budding | **アイテム0**（自然ブロック抽選1は許容済み）／天然ダイヤ鉱石は1個・チケット**1** `@36,100,-45`（到着 **4555ms / 4567ms**、遅延到着） |
| S4 落下砂（設置→着地→破壊） | 1個・チケット**0**（両方） |
| S5 ピストン移動 | 1個・チケット**0**（両方） |
| S6 水流（石の直上に水、周囲を遮蔽） | **破壊成立**（穴は水で埋まるため`air`ではなく`broken`判定）・1個・チケット**0**（両方） |

- チケット判定は文字化けしていた旧正規表現を廃止し、`宝箱抽選`＋座標で判定。ロール率は両手2048の`mainOffProduct`仕様（ユーザー許容の100%）。
- 天然鉱石のチケット到着が約4.5秒遅れるため、旧ハーネスの即時カウントは0になっていた（製品不具合ではない）。

### 30.2 落下マーカー（F2 / F3 の2回連続、全PASS）

- 設置砂・その場破壊: 抽選0
- 設置砂・落下→着地→破壊: **抽選0**
- 設置砂利・落下: 抽選0
- 設置concrete powder・乾燥着地: 抽選0
- **設置concrete powder・水中着地（設置→水→硬化→破壊）: 抽選0**（F2/F3で2回）
- 自然砂の対照: **抽選1**
- 設置砂2個同時落下: **抽選0**
- F1（concrete水中ステップ追加前）は6/6、F2/F3は7/7。

### 30.3 Infinity（N8 / N9 の2回連続、全PASS）

| 項目 | 実測（両run同値） |
|---|---|
| ブロック | 設置で返却0、破壊で**1個**、snapshot 774B→破壊後**0B** |
| チェスト | 中身3個を持つ**本体1**のみ（増殖なし）、snapshot 0B |
| offhand | メインハンドが素ピッケル／空手／素パンの3構成すべてで**offhand Infinity 1→1**。地上ドロップ0 |
| 移動・分割・結合 | 8個スタック→**4+4に分割**→**8に再結合**→使用中に移動。総数 **[8,8,8,8,8]**、地上0 |
| 最後の1個 | **1→1**（消滅も増殖もなし） |
| 満杯（36スロット） | **36→36**、地上0 |
| ミルク | ミルク1→0、空バケツ0→1（バニラの返却、増殖なし）、地上0 |
| loot table付き単チェスト | 破壊で**本体1＋バニラのルート**のみ。プラグイン由来の追加なし、snapshot 0B |
| loot table付き素の半身＋Bridge半身（実TNT） | **本体2（Bridge 27個入り1・素のloot table半身0個入り1）**、バラのダイヤ**0**、snapshot 0B。loot table半身は`buildPlainChestItems`の除外どおりバニラへ返る（二重化なし） |

- 旧Z1/Z2の「ブロック破壊FAIL」は、前段の水バケツ水流がテスト座標まで到達していた**ハーネス汚染**。床を追加し座標を分離したN8/N9で解消（製品不具合ではない）。
- 旧Z1/Z2のoffhand 1→0は、ボットが奈落へ落下した状態での計測によるハーネス不備。床上の3構成で再計測し、消失なしを確認。

### 30.4 片側ダブルチェスト（67EFで2回連続）

- 実TNT: **J3 / J4 各3/3 PASS**（計6/6）。復元は**本体2（PDC有1・無1）×27＝54**、バラ0、両方AIR。
- 合成blockList: **K3 / K4 各4/4 PASS**（計8/8）。片側だけ対象でも残存半身はその場に27、復元は対象27のみ、二重化なし。

### 30.5 X1〜X5（67EFで2回連続）

- **I5 / I6 全PASS**。X1 dirt 1/PDC、X2 27+27/バラ0、X3 27+27（本体2）/バラ0、X4 アンカーdirt 1、X5 doTileDrops=falseでdirt 1のみ。全滅ケースのsnapshotは0B。

### 30.6 回帰（67EFで2回連続）

- **R7 / R8**: Sweeping **4イベント / 6〜7ms**、TPS 19.8。Sharpness **10,375**、Smite **10,884.5**、Piercing **19**、Soul **1.5**、Swift **0.6**。Riptideステップも2回PASS（水中CD・サーバーvelocityの短い回帰。12 b/tの詳細はTridentコード未変更の`36F44` R1/R2で実測済み）。
  - R7/R8内のR2〜R5（旧jarの期待値を持つ重複ステップ）は両runともFAILだが、**製品判定には使わない**。Fire/FrostはT8/T9、爆発はI5/I6・J3/J4・K3/K4、SilkはS9/S10で置き換え済み。
- **T8 / T9**: Fire **399 → 395 → 387**、既存火 **993〜994**。Frostは新規氷が範囲内・既存氷残存（サンプル x=13/16/25 で氷、19〜24は非氷）。Explosion/Silkの既存ステップもPASS。

### 30.7 Wind Burst 16 / Density 10240（実機は未確認、技術的制約を明記）

- 実スマッシュを複数方式で試行したが、**バニラのメイススマッシュ自体が成立しなかった**。
  - 素のメイスで落下中に攻撃 → ダメージ**6**（バニラのスマッシュ加算なし）。
  - ゾンビ/エンダーマンを台上に置き、サーバー座標ポーリング・クライアント座標トリガー・Slow Falling・実TNTなしの直接落下を試行。
  - 攻撃イベントは`ENTITY_ATTACK`として届く（Probe実測 damage 6）が、`fallDistance >= 1.5`かつ`!isOnGround()`の条件がサーバー側で成立しない。
  - mineflayer/Viaのクライアント位置がサーバーより先行し、攻撃パケット処理時に着地済み（`onGround=true`）になるため、`Player#getFallDistance()`がリセットされる。
- したがって**Wind 6.45/2.4・Density 10240の実機VPは未確認**。単体テスト（148件）とコード（`windBurstPower` cap16、`clampBonusDamage` 10240）で数値は固定されているが、ライブPASSとしては扱わない。**製品不具合の検出ではない**（バニラスマッシュ不成立のハーネス制約）。

### 30.8 残件

- Wind Burst / Densityのライブ発動（上記の技術的制約。実クライアントまたは別方式のProbeが必要）。
- `PlacedBlockTracker` 10万件上限到達時の全消去（既知の弱化、従来仕様）の実機影響。
- 実クライアント目視: Riptide水中の見た目・同期、復元された素チェスト本体の見た目と中身。
- **B-131はCLOSEDではない。**

### 30.9 証拠

`C:\Users\12100f\AppData\Local\Temp\opencode\b131-enchant-verify\evidence\`
- `S9/S10-suite.json`・`S9/S10-chat.log`（Silk v3、到着時刻付き）
- `F2/F3-suite.json`（落下マーカー、concrete水中含む）
- `N8/N9-suite.json`（Infinity・loot table）
- `J3/J4-suite.json`・`K3/K4-suite.json`（片側）
- `I5/I6-suite.json`（X1〜X5）
- `R7/R8-suite.json`・`T8/T9-suite.json`（回帰）
- `W1〜W6-suite.json`・`X1/X2-suite.json`（Wind/Density試行と不成立の記録）
- `target\plugins\b131-probe.log`


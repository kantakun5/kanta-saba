# ミニオン・rarity付きバッグ

更新基準日: 2026-08-08  
優先度: P2

## 1. 目標

- 既存ミニオン製品を流用し、サーバー経済と進行に合う独自type/upgrade/rewardへ拡張する。
- bundle風の携帯収納へrarityを付け、容量、収納種類、内部stack上限を段階化する。
- 自動化と大容量収納による資源供給・複製・経済破壊を防ぐ。

## 2. 採用製品（D-021）

### AxMinions 1.0.20

採用確定:
- [Hangar 1.0.20](https://hangar.papermc.io/Artillex-Studios/AxMinions/versions/1.0.20)（Paper 1.20–26.2明記、MIT）
- farming / mining / fishing / slaying / collecting / logging / crafter / seller（組み込み8 type）
- tool/enchant/durability、range/speed/level
- custom `MinionType` API（公開ドキュメントあり）
- chunk loaded時のみtick。製品側offline catch-upなし
- 自前H2 DB（backup必須）

### MVP範囲

- 対象: 配置、基本作業、linked chest、基本upgrade
- **後phase**: seller/自動売却、`MINION_SELL`、Price Oracle、高度custom type、Fugu offline simulation
- MVP運用: seller配布を出さない。charge default OFFを維持。upgrade money要件は0推奨

## 3. ミニオン拡張方針

本体forkより公開APIでcustom type/adapterを追加する。

### 拡張候補

- 独自resource generator
- 職業pluginに対応する作業type（Jobs連動は既定無効）
- fuel/maintenance
- upgrade tree
- linked chest/backpack
- economyへ自動売却（後phase）
- owner不在時のoffline progress（製品外。将来Fugu側検討）
- season/day difficultyに応じる効率

### economy境界

- 自動売却はEconomy Governorへ`MINION_SELL`理由で記録（後phase）
- itemを無から生成する場合は通貨sourceではなくitem sourceとして量を集計
- Price Oracleの価格を使う場合も`currency_id`、unit/total `amount_minor`、quote ID/expiry/versionを持ち、quantity×priceはD-018のbounded `BigInteger`→`longValueExact`で再計算する
- 1tickごとに売らずbatch settlement。operation/request/leg/SOURCE上限を適用し、floating amountや暗黙rounding/FXを禁止する
- owner上限、type上限、world上限
- 職業収益との二重計上を避ける。ミニオン作業でJobs報酬を出すかは既定で無効

### chunk/offline

AxMinions MVP既定（D-021 / D-022）:
- **chunk loaded時のみ**動作。unload中・server停止中のcatch-upは製品側にない
- 常時chunk loaderを乱用しない（運用抑制）
- 将来offline simulationを足す場合だけ、最後の状態と経過時間から上限付きでまとめて計算し、block実破壊前提にしない

### 保護・所有権

- WorldGuard/claim/region permission
- owner UUID、team共有、移譲
- placement/break/upgrade権限
- hopper/chestアクセス
- owner ban/delete時の処理
- explosion/fire/piston/world reset

## 4. ミニオン失敗・悪用ケース

- linked chest破壊中のoutput
- chest満杯
- fuel itemのstack/dupe
- tool破損/交換中のrace
- chunk unload/reloadで二重tick
- server restartでoffline output二重付与
- silk touch/fortune/lootingの過剰適用
- mob stackerとのkill/drop二重計上
- shop価格更新直前/直後の売却race

各work batchはoutput生成前にdurableな一意IDとplanned outputをreserveし、commit後に同じbatchを再生成しない。生成前の予約がない状態でchunk unload/crashした場合は、二重生成を避けるため状態を照合してから再開する。batchのreserve/commitとauto-sell settlementはD-016/D-017どおりCore共通admission gateを通り、仮受理時の`control_epoch`をqueue commandへ伝播してbatch/control行のCOMMIT後だけdurable受付とする。offline catch-upや`MINION_SELL` postingのcommit直前にCoreが現行epochを再検証し、maintenance fenceを跨いだ旧batchは同じepochで自動settle/自動再生成せず、状態照合の上で現行epochの新しいoperationとして明示的に再開するか`operation_status=UNKNOWN/QUARANTINED`へ隔離する。

### 製品方針（D-057 → 2026-08-13 確定）

- 第一試験候補だった **ProbablyBackpacks は不採用**
  - Hangar license = **Unspecified**（D-057: 確認必須。不可なら採用しない）
  - 製品の stack upgrade 上限 **1024** では D-036 の仮想 **131,072** に足りない
- **自作 `FuguBags`**（DB/YAML 正本 + 仮想 stack）。Minepacks adapter も不要
- rarity／仮想stack／死亡keep原子／内容入り取引不可は **D-036／D-050が正本**
- **空bagのみAH出品可**。slot目安は 9/18/27／36／54 のまま微調整なし

### ProbablyBackpacks（第一候補の適合メモ）

- 6 tier、27〜120 slot、upgrade slot、最大1024 stack upgrade
- CuriosPaper依存、装備/3D model、26.2対応表記
- Fuguの仮想stack上限（〜131072）とは差がある → 不足分はadapter側で補うか、製品上限内で運用して後で拡張

### Minepacks（フォールバック）

OSS/API/DB保守を優先する代替:
- permission別1〜6 row、filter、自動回収、storage/API、GPL-3.0
- 標準ではitem rarity/巨大stack要件に一致しないため、独自bag item + API adapterが必要

## 6. バッグdata model

- bag instance UUID
- ownership policy
- rarity/tier
- slot count
- per-item stack multiplier/max
- allowed/denied item tags
- upgrade slots
- inventory revision
- content checksum
- created_by/version

item loreを正本にせず、server DB/PDCにinstance IDを保存する。内容をitem NBTだけに全て埋めると、copy/rollback/巨大packetの危険が増すため、独自実装ではDB-backed inventoryを優先検討する。ただしProbablyBackpacksを採用する場合は同製品のstorageを正本とし、独自DBを二重に持たない。既存製品採用案と独自Bag案は排他的なarchitectureとして比較する。

## 7. rarity設計（D-036）

| rarity | slot目安 | 内部1stack上限（仮想） | 種類制限 |
|---|---|---|---|
| Common | 9 | **512** | **なし** |
| Uncommon | 18 | **2,048** | **なし** |
| Rare | 27 | **8,192** | **なし** |
| Epic | 36 | **32,768** | **なし** |
| Legendary | 54 | **131,072** | **なし** |

- 種類・カテゴリのallowlistはかけない（D-036）
- **入れ子だけ禁止**: bagの中にbag / shulker / bundle 等のcontainer系は不可
- 仮想countは`long`安全帯で扱い、vanilla ItemStackへは分割表示だけする（1024超を他pluginへ生で渡さない）

## 7.1 死亡保持（D-035）との制御（D-036）

心配点は「中身付きbagをkeepすると複製・中身抜け・料金ズレが起きないか」。次で抑える。

1. **原子単位**: bag instance（UUID）は常に **殻＋中身セット**。死亡escrowでも中身を単独スロットとして出さない
2. **正本分離**: 手持ちにあるのはinstance ID付きbag item。中身はDB（または採用製品storage）。lore/NBTに全中身を埋め込まない
3. **死亡時**: 開いていたら強制close → bag itemだけをescrow。中身はinstanceに紐づいたままロック
4. **escrow中ロック**: open / deposit / withdraw / transfer 全部拒否
5. **料金**: Oracle(殻) + Σ Oracle(中身) の合計の **80%**（D-035）。GUIは中身プレビュー可だが、選択は **bag単位のみ**（中身だけkeep不可）
6. **未選択**: bag itemを通常drop相当で放出。instance IDは維持。拾った人が所有者になるまで中身は同じinstanceのまま（複製しない）
7. **二重化防止**: 同一instanceをinventoryとescrowと地面に同時存在させない。generation/tombstoneで古いコピーは開けない
8. **rollback**: itemだけ戻ってDB中身が古い、を検出したらquarantine（受け入れ条件）

結論: 制御は可能。条件は「中身をインベントリ扱いしない」「escrow中ロック」「keepはbag単位」を実装で守ること。

## 8. 収納・取り出し

### deposit

- cursor/shift-click/hotkey/自動回収を区別
- item identityごとにvirtual countを加算
- max count、unique type、categoryを検証
- 同じitem判定にPDC/component/enchant/affix/damage/nameを含める
- nested containerを既定で禁止

### withdraw

- player inventory空きとvanilla max stackへ分割
- 一部だけ取り出す場合もrevision lock
- disconnect/GUI closeでcursor itemを失わない
- 失敗時にcountを減らさない

### concurrency

- 同じbagを2画面/2playerで開かせない、またはoptimistic revisionで衝突検出
- item copyを置く、ender chest、auction、death drop、hopperとの同時操作を制御
- duplicate bag instance IDを検出してquarantine
- rollbackで古いtokenが戻る場合に備え、generation、tombstone、所有権移譲履歴を持ち、古いgenerationを開かない

## 9. 他製品との競合

重点試験:
- Auction/直接取引へ内容入りbagを出せるか
- Shop/hopperがvirtual 1024 countを誤認しないか
- rollback pluginがitemだけ戻しDB内容を戻さない問題
- death/keepInventory/tombstone
- shulker、bundle、CuriosPaper
- item stacker、custom items、affix、unsafe enchant
- inventory backup/restore

初期は「内容入りbagはauction/直接取引/通常containerへ入れられない」制約を推奨し、所有権移譲を専用commandでtransaction化する。空bagの譲渡・AHは可。

**soulboundは付けない**（D-050）。譲渡・ドロップ・拾いは通常itemと同様（内容入りは上記制約のみ）。

死亡時は袋ごとdrop（中身はinstanceに残る）。死亡keepとの関係は §7.1 / D-036。

## 10. command・permission案

permission、既存製品GUI、OPはD-019のFugu authorizationではない。bag/minionのredacted auditはR0、確定状態とversioned上限に基づく可逆なownership/output correctionやpending再開はCore typed operationのR2 + step-up、配布済み/高価値bag entitlement修正、posting/deliveryを伴うquarantine解決、limit緩和はR3 + 独立human 2名双方のstep-up dual approval必須とする。scheduler/minion tickは独立service principalとしてscope/target/件数/期限を限定し、human roleを付けない。raw console、wildcard、RCON、plugin console dispatch、直接DB/PDC/storage編集を認可・修復経路にしない。

| Command | 説明 | Permission |
|---|---|---|
| `/minions` | 既存GUI | 製品既存permission |
| `/minion stats` | output/効率/経済影響 | `fugu.minion.stats` |
| `/bag` | 装備中/手持ちbagを開く | `fugu.bag.use` |
| `/bag settings` | filter/自動回収 | `fugu.bag.use` |
| `/bag transfer <player>` | 安全な所有権移譲 | `fugu.bag.transfer` |
| `/bag audit <id>` | revision/content監査 | `fugu.bag.audit` |

## 11. MVP

### ミニオン
- 導入製品を確定
- 既存typeを限定導入
- linked chest、fuel、owner limits
- output batch IDと統計
- 自動売却はGovernor接続後に追加

### バッグ
- 自作 `FuguBags`（ProbablyBackpacks 不採用）
- rarity / 仮想 stack / 入れ子禁止 / 内容入り取引不可 / 死亡keep原子
- auction、death、restart、hopper の dupe 試験（検証鯖）

## 12. 受け入れ条件

- chunk unload/reload/restartで同じミニオンbatchを二重生成せず、maintenance fenceを跨いだ旧epoch batchは自動settleせず現行epochで照合・再開または隔離する。
- chest満杯、fuel切れ、tool破損時にitemを消失/複製しない。
- ミニオン売却がJobs報酬と二重sourceにならない。
- duplicate bag instance、同時open、GUI closeで複製しない。
- virtual countをvanilla/他pluginへ不正なItemStackとして渡さない。
- item metadataの異なる装備を同一stackへ混ぜない。
- inventory満杯のwithdrawでbag countだけ減らない。
- 内容入りbagのauction/death/rollback方針が明示どおり動く。
- tier downgradeで超過内容を削除せず、downgrade拒否または共通DeliveryServiceのoverflow entitlement等で安全に扱う。
- bag/minionのrepair、ownership/output correction、quarantine解決がD-019のtyped operation、risk tier、step-up/必要なdual approval、監査を通り、OP/wildcard/raw console/RCON/scheduler/直接storage編集で迂回できない。

## 13. 未決事項

- AxMinionsはD-021で採用済み。残件は26.2/Jobs同時smoke、SHA-256
- seller有効化タイミングと`MINION_SELL` Bridge設計着手条件（後phase）
- バッグ: **自作 FuguBags**（PB不採用・D-057適用）。soulboundなし。空bag AH可
- slot数の最終調整（D-036の目安から微調整可）
- rarity・種類制限なし・内部stack馬鹿上げ・死亡keep原子制御はD-036で決定済み

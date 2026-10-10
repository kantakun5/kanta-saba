# エンチャント・3リールガチャ

更新基準日: 2026-08-06  
優先度: P2

## 1. 目標

- 任意アイテムへvanilla enchantを付与できるようにする。
- 通常上限を超えるレベルを扱う既存製品と競合しないよう、上限・金床・付与経路を一本化する。
- `アイテム`、`エンチャント`、`レベル`の3リールを順に止める、操作感のあるガチャを作る。
- 支払い、抽選、付与を監査可能かつ再送安全にする。

## 2. 既存導入

### UberEnchant 8.12.11

第一候補。26.2対応が明記され、任意itemへのunsafe enchantと1〜255のレベルを扱える。

注意:
- enchantごとに`保存可能`、`表示可能`、`実効果保証`を別判定にする。dataを付けられても、vanillaが対象item/slotで効果を参照しなければ実効果はない。
- block itemを設置するとitem側dataが失われる場合がある。
- 現候補製品とPaper data component上の運用範囲として1〜255を暫定上限にする。これはユーザーが決めたbalance上限ではなく、採用前に再確認する。
- 高レベルはdamage、速度、loot等のoverflow/性能負荷を実機確認する。

### CustomAnvil

金床での上限、XP cost、`Too Expensive`まで変更したい場合の候補。UberEnchantと同じ責務を二重に設定しない。

### 責務案

- ガチャの抽選・session・支払い: 独自ガチャplugin + `FuguCore`
- **enchant効果の載せる処理**: 新規独自plugin（仮称 `FuguEnchantBridge`）。可能なものから効果を載せる。未実装でも付与・表示可（D-031）
- レベル上限・金床: UberEnchant / CustomAnvil を共通max policyへ揃える候補。効果本体の正本は独自Bridge
- 独自非vanilla効果（affix等）: enchant名を流用せず別systemへ分離

## 3. 互換性policy

- Item: サバイバル入手可能なバニラitemを広く許可。ブロック・食料・素材も含む。意味不明な組合せを許容する。
- Enchant: バニラenchantを基本すべて対象。itemとのvanilla相性は見ない。
- Bridge: 効果実装は最善努力。未実装でも **data付与と表示は行う**（意味不明枠）。可能なものから効果を載せていく。
- curse: ガチャpoolに含める（D-031）。
- min/max level、共通max policy、trade/auction、anvil、repair は別途設定。

## 4. 3リールガチャ

### リール

1. Item Reel
   - material/custom item template
   - rarity、耐久、個数、初期metadata
2. Enchant Reel
   - バニラenchant全般（curse含む）。itemとのvanilla相性は問わない
3. Level Reel
   - ticketレア別の主帯 / 上振れ帯（D-028）
   - 帯内levelは**均等weight**（D-030）
   - enchantごとの絶対上限内でのみ抽選。上限外は出さない

### 結果決定（D-027）

**決定済み**: durable session作成と支払いholdの後、capture/commit前にserver CSPRNGでitem/enchant/levelの全結果を確定・永続化する。停止clickは演出のみ。技量・ping・FPS・macroで当たりやすさを変えない。

理由:
- client改造で結果を操作できない
- 切断後も同じ結果を再開できる
- 監査と確率検証が可能

click技量を結果へ反映するskill modeは採用しない。将来別gameとして出す場合も、見た目上の位置をclient申告させない。

### 3列の独立性（D-027）

**決定済み**: UIは3列に見せるが、抽選は条件付きとする。統計的完全独立は採らない。

1. itemを抽選
2. そのitemに許可されたenchant poolを構築して抽選
3. item/enchantとticketレアに許可されたlevel poolを構築して抽選

条件付き確率であることを`/gacha odds`とGUI説明に明示する。

### accessibility（D-027）

- animation skipを許可
- reduce motionを許可
- flashing頻度を制限
- 色だけでrarityを表現しない
- 音量categoryと個別mute

### flow

```mermaid
sequenceDiagram
    participant P as Player
    participant G as GachaPlugin
    participant T as FuguCore
    participant D as DeliveryService

    P->>G: ガチャ開始
    G->>G: 設定・権限・cooldown検証
    G->>T: idempotency key付き支払いhold
    alt hold成功
        T-->>G: held
        G->>G: 3結果をserverで確定
        G->>T: session/result + capture + item entitlementをcommit
        alt 同一DB transaction成功
            T-->>G: committed / entitlement ID
            G-->>P: リール演出開始
            P->>G: 各列stop actionまたはskip
            G-->>P: 確定済み結果を段階表示
            P->>D: entitlement IDで冪等claim
            D-->>P: item付与またはpending保持
        else commit拒否
            T->>T: holdをrelease
            T-->>G: rejected
            G-->>P: 課金せず開始失敗
        end
    else hold拒否
        T-->>G: rejected
        G-->>P: 開始失敗
    end
```

ガチャBridgeは`FuguCore.jar`のversion付きservice APIだけを利用し、金融posting、ガチャsession/result、item entitlementはCoreが同じFugu DB transactionで確定する。BridgeはFugu DBへ直接書かない。実inventory投入はcommit後のclaimであり、claim失敗時に決済を巻き戻さずpending entitlementを維持する。gacha operationはD-016/D-017どおりCore共通admission gateを通り、仮受理時の`control_epoch`をqueue commandへ伝播してsession/result行のCOMMIT後だけdurable受付とし、commit・claim直前にCoreが現行epochを再検証する。maintenance fenceを跨いだ旧sessionは同じepochで自動再開せず、永続状態をreconciliationして現行epochの新しいclaim attemptとして明示的に再開する。

## 5. 支払い方式

D-026により、基軸通貨`ふぐコイン`（`fugu_coin`）とガチャticketを使う。

- **ticket 1枚 = ガチャ1回**。
- レア度5段階（正式名）: `Common` / `Uncommon` / `Rare` / `Epic` / `Legendary`。
- **手に持って右クリック**でそのticketを消費しガチャsessionを開始する。inventory自動消費や優先度は持たない。
- 通貨直回しはCommon相当として扱う。
- 通貨直回し（Common相当）: **`100` ふぐコイン / 回**（`10000` minor）。
- Common ticket店: **`100` ふぐコイン / 枚**、日次上限 **`5` 枚**（`Asia/Tokyo`）。
- **流通（D-026）**: `Common`のみ店売り可。`Uncommon`以上は報酬・宝箱・協力コンテンツ・P2P。全レアの無制限店売りはしない。

支払いproviderは`quote`→`reserve`→`capture`または`release/compensate`を扱う。右クリック開始も同じ契約へ載せる。通貨を使う場合はD-018の`currency_id` + positive canonical `amount_minor`を使う。item ticketは**レア度を含むitem identity**、個数、transaction IDを検証し、異なるレアを同一stackへ混ぜない。

## 6. Poolと確率

- pool versionを保存し、抽選後の設定変更で結果を変えない。
- 各リールのweightと組合せ条件をserverで正規化する。
- 除外条件適用後に候補0件なら課金前に拒否する。
- 浮動小数の累積比較ではなく整数weightを使う。
- 同一item/enchant/levelの重複entryは意図したweightか検証する。
- probability tableを`/gacha admin validate`で検査する。

### ticketレア別 level 帯（D-028）と帯内weight（D-030）

enchant絶対上限と共通max policyの内側でのみ抽選する。帯外levelは出さない。

1. まず主帯 / 上振れを引く。公開概算weight: **主帯90 / 上振れ10**。
2. 当たった帯の中では、各levelの整数weightを**すべて等しく**する（まんべんなく）。

例: Common主帯1-3 → level 1,2,3 に各weight `1`（合計3）。Common上振れ4-5 → 各 `1`。  
Legendary上振れでenchant上限が12なら 11,12 に各 `1`。上限が10以下なら上振れ帯を上限へclampし、残ったlevelを均等にする。

| Ticket | 主帯 | 上振れ帯 |
|---|---|---|
| Common | 1-3 | 4-5 |
| Uncommon | 2-4 | 5-6 |
| Rare | 3-5 | 6-8 |
| Epic | 4-7 | 8-10 |
| Legendary | 6-10 | 11以上（enchant上限内、上限が10以下なら上振れを上限へclamp） |

ticketレアは **levelリールだけ** を変える。item/enchantリールへのレア補正はMVPでは行わない。

### Item / Enchant pool方針（D-030・D-031）

- **Item**: サバイバル入手可能なバニラを広く。ブロック・食料・素材含む。意味不明OK（D-031）。
- **Enchant**: バニラenchantを初めから全部。相性不問。curse含む（D-031）。
- Bridge効果は後追い可。未実装でも付与・表示して当選。
- poolはregistry生成＋excludeで管理し、`pool_version`を保存する。

### Item pool（D-031確定）

- **意味が通らなくてもよい**。ブロック、食料、素材などにもenchantを付けて出してよい。
- サバイバルで入手できるバニラitemを広く対象にする（クラフト・採掘・モブ・チェスト・釣り・交易・畜産等）。
- コマンド専用品、運営用スポーンエッグ、デバッグitemは除外。
- 一覧内 **均等weight**。種類が多いのでregistry/タグ生成＋明示excludeで管理する。

#### 含める例
- 武器・ツール・防具・盾・エリトラ・釣竿・弓類・メイス等
- **ブロック**: 石、土、原木、鉱石、建材、26.2硫黄/シナバー系など
- **食料**: 肉、パン、リンゴ、金リンゴ、シチュー等
- **素材・その他**: インゴット、宝石、粉、種、卵、雪玉等

#### 除外
- `command_block`、構造ブロック、バリア、ライト、知識の書など非サバイバル入手
- 独自plugin専用品（後から明示exclude）

設置でdataが消えるblockはネタとして許容（oddsで注意してよい）。

### Enchant pool（D-031確定）

- **はじめからバニラenchant全部**。相性不問。curseも含む。
- Phase開放でpoolを絞らない。効果未実装でもdata付与＋表示で当選可。
- 一覧はゲームversionのregistryから生成し、`pool_version`にhashを残す。
- 1回1enchantのため同時付与の排他はMVP不要。

### 抽選weight

- Item / Enchant: 対象内 **均等**
- Level: 主帯90 / 上振れ10、帯内均等

### 確率公開と天井（D-028）

- `/gacha odds` でレア別のlevel帯と概算weight（主帯/上振れ）、条件付き抽選である旨を公開する。
- **天井**: 同一ticketレア（通貨直回しはCommon）について、上振れ帯以外が連続で `90` 回出た次の1回は、そのレアの上振れ帯を保証する。カウンターは上振れ帯が出たら0に戻す。レアを跨いで共有しない。
- プレイヤーごとの隠れ確率補正（弱者catch-up）はガチャ本体に入れない。catch-upは Q-074 側の別企画とする。
- duplicate救済（同じitemの重複保証）はMVPでは設けない。

### 組合せ生成（D-027・D-031）

1. サバイバル入手可能なバニラitem（ブロック・食料含む）から抽選
2. バニラenchant全件から抽選（相性不問、curse含む）
3. ticketレアのlevel帯から抽選（帯内均等。天井時は上振れのみ）

### Bridge効果の扱い（D-031）

- 理想は全組合せで効果を載せる。
- 実効果未実装でもガチャ結果として付与・表示してよい（意味不明OK）。
- 効果実装は優先度付きで後追い可能。pool開放をPhaseで待たない。

## 7. GUI/animation（D-029）

### MVP

- **正本はPaper側session**。MVP UIは server inventory GUI。
- 3列reel、clickでstop要求、stop済みはlock、timeout時は自動停止。
- closeしてもsessionを破棄せず`/gacha resume`で再開/受取可能。
- animation skip / reduce motion対応。

### Fabric

専用画面は任意の見た目強化のみ。結果確定とstop受付はPaperが管理する。client-only animationが落ちても結果は変わらない。

## 8. unsafe / curse / 金床 / 効果Bridge（D-029・D-031）

- vanilla相性外・ブロック・食料への付与を許可。意味不明でよい。
- **curseもガチャで出す**（D-031でD-029の初期OFFを上書き）。
- 金床・ガチャ・管理付与は **共通max policy** を正本にする。
- Bridgeは効果を可能な限り載せるが、未実装でも付与自体は成功とする。

## 9. ticket供給（D-029・D-030）

| 経路 | 内容 |
|---|---|
| 連続接続60分 | Common 1枚（D-025） |
| **ログイン報酬** | **必ず Common 1枚** + **独立に10%で Uncommon 1枚を追加**（D-030）。将来はRare以上も枠追加可 |
| デイリー | 当面ログインと同方針でも可。詳細％はログボに合わせる |
| **通常チェスト**（ダンジョン等のバニラloot） | 下表 |
| **エンド系チェスト**（エンドシティ等） | 下表。通常より少し厚いが上位は極めて低確率 |
| 協力ハント（I-065 / D-034） | Uncommon〜Rare主、Epic以上は薄い。レア寄りlootの一部。**具体％は残件** |
| Common店 / 通貨直回し | Commonのみ（D-026） |
| P2P / auction | Uncommon以上の主流通 |

### 宝箱ドロップ率（D-030・1回のloot抽選あたり）

「そのチェストを開けた／lootが生成されたとき、ticket付与を追加で判定する」確率。複数レアは同時抽選せず、**上から1回だけ**（Legendary→…→Commonの順で最初に当たった1枚、または独立判定のどちらかを実装で固定。初期推奨は**レアごとに独立判定**だが同時複数枚もあり得るので、運用上は独立・重複可とする）。

初期採用（独立判定・重複可）:

（レア度順: Dirt→Poteto→Common→Uncommon→Rare→Epic→Ultimate→Legendary→God→かんたもりもり。指定どおり Legendary 以上はより貴重）

| レア | 通常チェスト | エンド系チェスト |
|---|---|---|
| Dirt | 15.0% | 25.0% |
| Poteto | 7.0% | 10.0% |
| Common | 3.0% | 5.0% |
| Uncommon | 1.2% | 2.0% |
| Rare | 0.30% | 0.60% |
| Epic | 0.09% | 0.18% |
| Ultimate | 0.03% | 0.06% |
| Legendary | 0.008% | 0.01% |
| God | 0.0025% | 0.0030% |
| かんたもりもり | 0.0009% | 0.0010% |

上位は意図どおり「めちゃくちゃ低い」。バランス見てconfigで調整する。

## 10. deliveryと失敗処理

- inventory空きは開始前と付与直前に再確認する。
- 満杯なら地面へdropせず共通DeliveryServiceのpending entitlementとして保持する。
- disconnect/restart後もsessionと結果を復元する。ただしmaintenance fenceを跨いだ旧epoch sessionは自動再開せず、現行epochで照合・reconciliationしてから再開する。
- 二重stop、順不同stop、未知session、古いsequenceを無視する。
- item構築失敗時は管理者reviewか全額補償。別結果へ勝手にrerollしない。
- Fugu DB transactionのcommit応答が失われた場合は、同じidempotency keyでoperation statusを照会し、blindな再課金・再抽選をしない。epochが古い、または成否不明のときは自動再試行せず`operation_status=UNKNOWN/QUARANTINED`へ移す。
- inventoryへの直接付与を決済完了の正本にせず、`EntitlementCore`の受取権を正本にする。claimは受取票と保存barrierで照合する。
- 抽選後にplugin/enchantが消えた場合はresult snapshotから安全に復元できなければ補償する。
- player死亡やworld移動でsessionを失わない。
- 天井カウンターはplayer×ticketレアで永続化し、再起動後も維持する。

## 11. command・permission案

permission、OP、Fabric/server GUIは入力入口であってD-019のFugu authorizationではない。pool validation/session auditのredacted readはR0、確定状態に基づく上限内pending claim再開はR2 + step-up、配布済み/高価値result entitlement修正またはposting/deliveryを伴うquarantine解決はR3 + 独立human 2名双方のstep-up dual approval必須とする。管理item/enchant生成はCore typed entitlement operationとしてscope/target/件数/上限/期限を限定し、高価値/不可逆配布をtime-lock eligibleにしない。raw console、wildcard、RCON、client timing/GUI confirmation、直接DB/item書換えで迂回しない。

| Command | 説明 | Permission |
|---|---|---|
| `/gacha` | ガチャGUI（通貨直回し入口も含む） | `fugu.gacha.use` |
| `/gacha resume` | 未完了session再開 | `fugu.gacha.use` |
| `/gacha mailbox` | pending item受取 | `fugu.gacha.use` |
| `/gacha odds` | レア別level帯・概算weight・天井説明 | `fugu.gacha.odds` |
| `/gacha admin validate` | pool整合性検査 | `fugu.gacha.admin` |
| `/gacha admin session <id>` | session監査 | `fugu.gacha.audit` |

## 12. MVP

- 広範囲バニラitem（ブロック・食料含む）× バニラenchant全件の3リール
- 独自`FuguEnchantBridge`（仮称）で効果を後追い実装。未実装でも付与・表示は行う
- 共通max policyとUberEnchant/CustomAnvilの突合
- 基軸通貨`ふぐコイン` + 5レアticket（D-026）
- server inventory GUI、結果先行確定、skip可（D-027）
- level帯・天井90・帯内均等（D-028/D-030）
- ログボ: Common必須 + 10% Uncommon
- probability validator、`/gacha odds`（意味不明結果があり得る旨を明記）

## 13. 受け入れ条件

- 候補0、weight 0/負数、未知enchant、level上限超過を設定検査で拒否する。
- 二重click、再送、GUI close、logout、restartで二重課金/付与しない。
- client timing/skipで確率が変わらない。
- ブロック・食料等の「意味不明」結果も正当な当選として扱う。
- 帯内levelが均等。天井90が動作する。
- inventory満杯時に失わない。
- pool変更後も既存session結果が変わらない。
- D-019の管理経路を迂回できない。

## 14. 未決事項（細部の残り）

- item生成を「全サバイバルitem自動」にするか、巨大excludeリストの粒度
- Bridge効果の実装優先順（付与自体は全開放）
- 協力ハント（I-065 / D-034）のticket具体％（方針は決定済み）
- ログイン報酬の未受取保持上限（Q-040残件）
- 宝箱を最高レア1枚制にするか

### 決定済みサマリ

- D-026〜D-030: 支払い、結果決定、level帯、宝箱％、ログボticket等
- D-031: itemはブロック・食料含め広く、enchantはバニラ全件を初回から、意味不明OK、curseも出す

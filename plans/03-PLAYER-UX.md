# プレイヤーUX・運営表示

更新基準日: 2026-08-08  
優先度: P1

## 1. 目的

座標共有、Discord状態、TPS、所持金、経済差分、管理者エラー、死亡時の有料アイテム保持を、チャットを埋め尽くさず即座に把握・操作できるようにする。サーバーが正値を持ち、Fabric Companionは表示と入力だけを担当する。

## 2. 表示領域の方針

- 右上: TPS/MSPTと小さなserver health
- 満腹度/経験値付近: 所持金と短時間の増減animation
- TAB: player名、公開が許可された座標、Discord状態、資産rankingへの導線
- chat: 座標share、管理者向け要約error、詳細commandへのclick action
- GUI: 詳細ranking、表示設定、privacy設定

他Modのoverlayと衝突しないよう、各widgetにanchor、offset、scale、ON/OFF、debug bounding boxを持たせる。GUI scale変更やultrawideでも画面外へ出さない。

## 3. 座標共有（I-020 / D-044）

### 操作

- Fabric keybind（初期候補: 未割当、pack設定で割当）
- `/coords [public|party|player]`（その場シェア）
- `/coords visibility <mode>`（TAB常時表示の切替）
- chat componentのclickでclipboard copyまたはcommand suggestion

### 権威とprivacy（D-044）

clientは「共有したい」というactionだけ送る。Paperがその時点のworld、x/y/zを取得し、permission、cooldown、公開設定を確認してmessageを作る。

player設定（TAB常時表示）:
- `public`: 全員へ正確表示 ← **初期default（身内・だいたい常時公開）**
- `approximate`: 100 block単位に丸め
- `party`: 同一partyだけ正確表示（**製品未導入・D-046で一旦飛ばし**。選択肢は隠す）
- `hidden`: TABに出さない

本人はいつでも締められる。versioned privacy policyは座標data class等を定義する。必須field欠落時は収集・共有を止める（`approximate`へ勝手fallbackしない）。非公開座標の**管理者閲覧**はD-019のtyped capability＋監査を正とする（error通知のOP受けとは別）。

### world別規則（D-044）

- survival / resource: 個人設定に従う（default public）
- PvP/イベント: 初期は個人設定のまま（必要なら後で強制丸めを足せる）
- private/admin world: world名を隠す／座標出さないを推奨設定で上書き可

### boundary/failure

- dimension名をallowlist表示名へ変換し、内部world pathを出さない。
- teleport直後はserver側現在地を使う。
- spectator/vanish playerは通常playerへ表示しない。
- key連打にcooldownを設ける。
- TAB placeholder評価時にviewer/targetを取り違えない。

## 4. TABのDiscord状態

Discord Hubが生成する短期cacheをTAB API/placeholderへ渡す。

- Minecraft online + Discord online/idle/DND
- 必要ならVC中の簡易表示
- invisibleはofflineとして扱う
- private VC channel名、custom status、activity本文は既定で非表示
- 本人のopt-outを尊重

TABの有限slotを圧迫するため、Discord-only member一覧はMVPに含めず、linked playerの横表示を優先する。

## 5. TPS/MSPT HUD（D-044一部）

### 誰に見せるか

- **Minecraft OP権限があるplayerだけ**に表示する（一般playerには出さない）
- 表示可否はserverが判定してCompanionへ送る（clientが勝手に出さない）

### 値

- Paper APIからTPSと平均tick timeを取得
- server healthはMSPTを主指標にする。TPSが20でもMSPTのtrendを表示可能にする
- 約1秒間隔でstate snapshotをFabricへ送信（OPのみ）

表示候補:
- `20.0 TPS / 12.4 ms`
- warning thresholdは設定可能
- 一時的な1tick spikeで点滅させず、短い移動平均を使う
- debug profilerの代替にはしない

server停止やpayload timeout時は古い値を最新として見せず、`--`またはdisconnected状態へ移る。

## 6. 所持金HUDと差分animation

### 値の同期とexact formatting（D-018）

- join時に`currency_id`、server確定のsigned int64 `balance_minor`、currency metadata/policy versionを含むfull balance snapshotを送る
- economy provider固有eventがあれば、同じ`currency_id`のexactな`delta_minor`と新absolute balanceを即時送る
- eventで捕捉できない変更に備えて1〜2秒間隔で低頻度reconcileする
- sequence番号、`amount_contract_version`、display metadata versionを送り、別versionや未知currencyを混ぜない

Fabric側はdeltaだけを累積して正本にしない。packet欠落・順序逆転時は新しいabsolute integer balanceへ収束させる。clientはserver確定minor integerをscaleに従って桁区切りするexact formattingだけを行い、税・換算・丸め・clamp等の経済計算をしない。locale/grouping、表示名、symbolは表示にだけ使い、送信requestや残高正本へ戻さない。

受信した`currency_id`、`amount_contract_version`、scaleがhandshakeで許容したregistry snapshotと不一致、またはdisplay metadata versionが未知/古い場合は、その通貨表示をstale/更新中として隠すかmetadataを再取得する。基軸通貨へのfallback、古いsymbol/scaleでの推測表示、client側の再解釈は禁止する。

### animation

- `+120.00`、`-45.00`等、対象通貨のscale/display metadataに従うexactな差分popup
- 旧balanceから新balanceへ短時間で数値補間する場合も、画面上の中間frameだけに限定する。最終値と経済状態は常にserverのinteger minor値とし、中間値をrequest・残高・quoteへ戻さない
- 同時transactionはreasonごとにmergeするかqueue上限を設定
- 大量の小額取引で画面を埋めないよう、短時間windowで集約
- 色だけに依存せず`+`/`-`とiconを使う
- reduce motion設定では補間を無効化して即時更新

### 複数通貨

MVPは基軸通貨1つを常時表示する。基軸通貨はD-024により`currency_id=fugu_coin`、表示名`ふぐコイン`、専用symbolなし（`{amount} ふぐコイン`）、`scale=2`。複数通貨はMVP対象外。serverからimmutableな`currency_id`/scale/`amount_contract_version`とversion付きdisplay metadataを送り、clientにeconomic rounding ruleや暗黙FXを持たせない。

### 配置（D-044）

- 満腹度／XP付近に常時表示
- `/hud`でON/OFFとプリセット数種（自由ドラッグは後段可）

## 7. 資産leaderboard（D-044）

### 指標

- 初期公開: **`cash`（ふぐコイン残高）のみ**
- `liquid` / `net worth`は後段（Oracle安定後）

### privacy（D-044）

- **top 10を全員に公開**＋自分の順位を表示
- **opt-out可**（榜から外れ、匿名経済集計からも除外）
- staff用表示と一般表示を分離

### 性能

- 表示のたびに全inventoryをscanしない
- 定期snapshotをDBで作り、TAB/GUIはcacheを読む
- offline account、負残高、未確定escrowの扱いを明示する

## 8. 管理者エラー通知（D-046）

### 誰に届けるか（D-046・身内向け）

- game内のredact済み要約通知の受信者は **Minecraft OP** に寄せる（追加のFugu human role必須にしない）
- これは **通知の届け先** の緩和。残高・決済・特権operationの認可は引き続き **D-019**（OP丸投げにしない）
- `/fugu errors` の詳細閲覧も当面OP到達で可。stack全文・secretは出さないルールは維持

### 捕捉範囲

- Paper `ServerExceptionEvent`等の捕捉可能なrecoverable exception
- 独自plugin内のuncaught/failed task
- Economy Governorのreconcile drift、DB失敗、補償取引
- Discord/Kimi/media circuit breaker open

捕捉できないもの:
- JVM crash、OOM、OS/storage/power障害
- notifier起動前の失敗
- 別processの障害
- loggerへ書かれた全ERRORを完全に保証すること

これらはprocess外監視を別途使う。

### game内message

表示内容:
- severity
- plugin/module名
- exception classまたは短いcause
- trace ID
- 直近window内の発生回数
- clickで`/fugu errors <traceId>`を提案

stack trace全文、token、DB URL、IP、Discord webhookはchatへ出さない。privacy policy欠落時はraw detailを出さずredacted＋trace IDへ縮退。

### storm対策

- stack trace fingerprintでdeduplicate
- moduleごとのrate limit
- 初回、回数が閾値到達、復旧時だけ通知
- notifier自身のexceptionを再帰通知しない
- 任意でDiscord管理channelにも残せる（必須にしない）

## 9. 死亡時の有料アイテム保持（I-023 / D-035）

リスポーン後にふぐコインを払い、死亡時アイテムの一部を自分で選んで取り戻す。

### 対象（D-035）

- **含む**: インベントリ（手持ち）・防具・オフハンド
- **初期対象外**: 経験値（後でオプション化可）
- `keepInventory`が有効なworldでは本機能は動かない（既に落ちないため）

### flow（D-035）

1. 死亡時: 対象スロットのitemを **death escrow** へ移す（地面dropを正本にしない）
2. リスポーン後: GUIでescrow一覧を表示
3. プレイヤーが **残したいitemを自分で選択**
4. 選択分の料金を表示 → 支払成功で選択分だけ返却（Delivery/claim）
5. 未選択分は **死亡地点付近へ通常drop相当で放出**（D-050）
6. 何も選ばず閉じる／拒否 → 全額未払いとして未選択扱い
7. escrow期限 **48時間**（D-050）。切れたら未払い分はすべてdrop相当へ（複製なし）

### 料金（D-035・価値はPrice Oracle）

- **選択したitemだけ**が課金対象（全部まとめて強制課金しない）
- 各itemの推定価値は **Price OracleのDB上カタログ／snapshot** を正とする（通常の所持item評価と同じ経路。`05-ECONOMY-GOVERNOR.md`）
- **AI（EconomyProposalWorker）** が匿名化経済状況を見て価格改定を提案し、検証後にOracleへ反映する。AIはDB/残高を直接書かない
- 死亡保持料金 = 選択itemのOracle価値合計の **80%**（**最低料金なし**）
- GUI表示〜支払確定まで **同一quote version** を固定（途中でAI更新が入ってもその決済では変えない）
- 残高不足時は、払える範囲までしか確定できない（選択を減らすか、支払不可）
- 支払いはEconomy Governor / Core operation。ふぐコインのみ
- Oracle停止・stale時は前回有効snapshotまたは保守的floorへfail-closed（無料keepや0円はしない）

### bagとの関係（D-036）

- **内容入りbagは原子単位**でescrowする（中身をインベントリ行としてバラさない）
- keep選択もbag単位。料金は殻＋中身のOracle合計の80%
- escrow中はbagを開けない。同一instanceの二重存在を禁止
- 詳細は`08-MINIONS-BAGS.md` §7.1

### 例外（D-035）

- **PvP・自殺・void死も同じルール**（例外テーブルは初期なし）
- 切断・再起動を跨いでもescrowと支払状態を失わない
- 支払い失敗・COMMIT不明時: itemを複製も消失もさせない（UNKNOWN/再照会）

### UX

- GUIはPaper inventory GUIを正（Companionは補助可）
- 選択中に合計金額・残高・不足をリアルタイム表示
- clientが「払ったことにする」改ざんは不可

## 9.5 ペット装備・抱っこ／リュック（I-090 / D-069）

### 装備

- **飼いならした自分のペット**に **Shift＋右クリック** → GUI（補助 `/pet`）
- スロット: **頭・胴・足・武器1**
- 防具は **外見なし**（内部ステータスのみ）。被ダメ軽減は弱く反映（％は後調整）
- **狼・狐だけ**: 武器を口にくわえて見える。他種は武器外見なしでも保持可
- 攻撃ペットは武器で攻撃に寄与。非攻撃ペットは保持のみ
- **オーナーのみ**操作。他人はGUI不可
- ペット死亡時: 装備は **その場ドロップ**
- 実装: **Fugu自作**優先

### 抱っこ／ペットリュック

| モード | 対象 | 見た目・操作 |
|---|---|---|
| **抱っこ** | 対象種（馬系除く） | プレイヤー前／腕付近にpassenger |
| **ペットリュック** | **おすわりできる系**（猫・狼など） | 背中のリュック枠に座っている感じ。**できれば肩から顔をのぞかせる** |
| **対象外** | **馬系**（馬・ロバ・ラマ・駱駝等） | **実装しない**（きつい場面が多い） |

- 抱っことリュックは **同時不可**（どちらか一方）
- **下ろす**: **Shift＋Q**（GUIの「下ろす」でも可）
- 乗せている間も **敵の攻撃はペットに通る**。**窒息・押しつぶしも通る**（保護しない＝ネタ／リスクありでよい）
- 乗せ中のペット攻撃はオフ寄り（暴れない）

### 後段

- 防具％の最終値、対象モブの正式allowlist、顔のぞきの見た目調整

## 9.6 地上ランダムTP（I-091 / D-070）

- **ランダムな安全な地上**へTP（拠点戻りの魔法の鏡とは別）
- 入口: **アイテム**（巻物等・右クリック）＋補助 **`/rtp`**（同じ料金・CD）
- 次元: **オーバーワールドのみ**（ネザー／エンドは初期なし）
- 安全: 溶岩・虚空・水中・葉上・不安定足場を避け、**露出地表の固体**を探す
- **見つからなくても失敗で終わらせない**。サーバが **上限付きで何度か再探索**し、見つかるまで探す（負荷上限・タイムアウトはconfig。極端にダメならそのときだけ消費なしで中止）
- 料金: **ふぐコイン 500**／回 → treasury
- CD: **3分**（個人）
- 戦闘中（直近被弾の短いウィンドウ）は使用不可
- 範囲: ワールドスポーン基準で半径帯 **500〜3000**（config）

## 9.7 魔法の鏡（I-092 / D-071）

Terraria風の **拠点戻り**（RTPとは別）。

- 戻り先: ①有効な **ベッド／個人リスポーン** → ②なければ **ワールドスポーン**
- アイテム「魔法の鏡」を右クリック。再利用（壊れない）
- 短い詠唱: **約3秒静止**。動いたらキャンセル（その回の1500は取らない）
- **鯖店で 50,000 ふぐコイン**で販売
- 使用1回あたり **1,500 ふぐコイン** 消費 → treasury
- CD: **5分**（個人）
- 戦闘中（直近被弾）は使用不可
- 全次元から利用可（ネザー／エンドからも戻り先へ）

## 10. command・permission案

HUD、chat click、Fabric GUI、Minecraft OPは、error要約の **受信／表示**（D-046）や通常UI到達に使える。一方、残高・決済・特権operation・非公開座標の管理者peekはD-019のtyped capabilityを正とし、OPだけで金融認可しない。stack trace、secret、credentialをHUD/chatへ出さない。

| Command | 説明 | Permission |
|---|---|---|
| `/coords [scope]` | 現在座標を共有 | `fugu.coords.share` |
| `/coords visibility <mode>` | TAB座標privacy | `fugu.coords.visibility` |
| `/hud` | HUD設定GUI | `fugu.hud.use` |
| `/hud money toggle` | 所持金表示切替 | `fugu.hud.use` |
| `/hud performance toggle` | TPS/MSPT表示切替 | `fugu.hud.use` |
| `/wealth <cash/liquid/networth>` | 資産ranking | `fugu.wealth.view` |
| `/deathkeep` | 死亡escrowの選択・支払GUI | `fugu.deathkeep.use` |
| `/pet` | ペット装備・抱っこ／リュックGUI（対象を見てなくても開ける場合の補助） | `fugu.pet.use` |
| `/rtp` | 地上ランダムTP（アイテムと同じ料金・CD） | `fugu.rtp.use` |
| `/fugu errors [traceId]` | error詳細 | `fugu.errors.view` |
| `/fugu errors mute <fingerprint>` | 通知抑制 | `fugu.errors.manage` |

## 11. MVP

1. Companion handshakeとHUD ON/OFF
2. `/coords`とkeybind、**初期public**、`approximate`/`hidden`切替
3. TABへ許可済み座標とlinked Discord状態
4. TPS/MSPT右上HUD（**OPのみ**）
5. 基軸通貨の所持金、差分animation、periodic reconcile
6. cash leaderboard（top10＋opt-out）
7. 管理者向けdeduplicated error summary
8. 死亡escrow + 選択保持 + ふぐコイン支払（価値式は仮値でも可）
9. ペット装備GUI（頭胴足＋武器）＋狼狐の口くわえ（見た目）
10. 抱っこ／おすわり系ペットリュック（馬系除く）
11. 地上ランダムTP（再探索・500コイン）
12. 魔法の鏡（店5万・使用1500）

## 12. 受け入れ条件

- clientが偽座標・偽残高を送っても表示/共有へ採用されない。
- vanish／admin private worldの座標を漏らさない。本人が`hidden`にした座標を他人TABへ出さない。
- TPS/MSPTはOP以外のclientに出さない（D-044）。
- packet欠落・再順序化後も残高がserverの`currency_id`付きinteger正値へ戻る。
- `0.01`、`0.1`、`0.29`、Long境界内の大きな値をscaleどおりexact表示し、locale/grouping変更で経済値が変わらない。
- metadata version/scale不一致や未知currencyを基軸通貨へfallbackせず、stale表示停止と再取得へ進む。
- 1秒に多数の入出金があってもanimation queueが無限増加しない。
- HUD無効、reduce motion、GUI scale変更を尊重する。
- leaderboard更新がmain threadを長時間占有しない。opt-outしたplayerがtop榜に出ない。
- 同一errorが毎tick発生してもchatを埋めず、trace IDで追跡できる。
- JVM/外部障害を「全てgame内で捕捉できる」と誤認させない。
- Fabric GUI/chat clickが残高・決済のFugu認可を迂回できない（D-019維持）。
- **error要約通知の受信はOPで可**（D-046）。secret／stack全文は出さない。
- private coordinateの管理者peekと金融operationはD-019のまま。
- privacy policy欠落時にもtyped target-specific erasureが利用でき、audit/outboxと最小非内容tombstoneを残しつつ、audit purge/保持短縮へ転用されない。
- 死亡保持: 未払いitemをinventoryへ勝手に戻さない。支払成功分だけ返却。二重支払・二重返却しない。選択していないitemを保持扱いにしない。
- 内容入りbagをkeepする場合、殻と中身が分裂・複製せず、escrow中にopenできない（D-036）。
- オーナー以外が装備・抱っこ／リュックできない。馬系を乗せられない。
- 運搬中のペットに被弾・窒息が通る（無敵にしない）。
- Shift+Qで下ろせる。下ろし後に装備が消えない・複製しない。
- `/rtp`とアイテムで二重に料金を取らない。再探索中に切断しても二重課金しない。見つかるまで再探索し、極端タイムアウト時のみ未消費で中止。
- 魔法の鏡: 詠唱キャンセル時に1500を取らない。使用成功時のみ1500。店価格5万と使用料の二重表記を混同しない。

## 13. 未決事項

- party製品は **一旦飛ばし**（D-046）。再開時に選ぶ
- 所持金widgetの正確なpixel位置・icon
- 死亡保持の未選択放出とescrow期限 → **死亡地点drop／48時間**（D-050）
- チャット着信音 → **D-067**（Companion再生・`/chatsound`）
- ペット装備・抱っこ／リュック → **D-069**
- 地上ランダムTP → **D-070**（再探索・500コイン）
- 魔法の鏡 → **D-071**（店5万・使用1500）

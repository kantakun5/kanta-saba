# ログイン報酬・デイリーチャレンジ

更新基準日: 2026-07-28  
優先度: P1

## 1. 目標

毎日サーバーへ戻る理由を作りつつ、報酬内容を後から自由に変更できる構造にする。ログイン報酬とデイリーチャレンジはUI/進捗を既存製品へ任せ、最終付与だけを共通Reward Adapterで安全に行う。

## 2. 既存導入候補

### AxRewards 3.9.1

- 日次/週次/任意cooldown
- GUI、permission別reward
- 複数storage backend
- 26.2対応表記

採用前にclaim API/event、time zone、同時server利用、reload時の挙動を確認する。公開APIでclaim interceptionが難しい場合は、安定したcompletion IDをidempotency keyとして渡せる「共通reward command 1つ」へ寄せる。IDを渡せず再実行安全性を保証できない場合、重要な通貨・item・複合報酬には採用しない。

### Quests

- 多数のobjective/requirement/reward
- custom objective/reward API
- repeat設定

26.2で保存・repeat・custom moduleを実機確認する。毎日候補からN件を選ぶ機能は独自Daily Schedulerで補う。

## 3. Reward Adapter

### reward type

- currency
- item/custom item
- command（allowlistされたtemplateのみ。冪等性/補償を保証できないため重要な複合報酬では非推奨）
- permission/role（期限付き可）
- XP/skill XP
- gacha ticket
- casino token
- minion fuel/upgrade
- rune progress（生涯XPとは別の進行を許すか未決定。許可しない場合はreward typeから除外）
- composite bundle

### 共通field

- reward definition ID/version
- recipient UUID
- period IDまたはquest completion ID
- idempotency key
- type。通貨rewardは`currency_id` + positive canonical `amount_minor`、amount/policy version。その他は型固有のamount/item snapshot/command template
- Coreが発行する`entitlement_id` / `claim_id`と、D-019 `claim_status` v1（`CLAIMING`/`PENDING_RETRY`/`DELIVERED`/`CLAIMED`/`UNKNOWN`/`QUARANTINED`）。sole owner/writerは`FuguCore.jar` Entitlement/Delivery Coreで、Reward Adapter/AxRewards/Questsはread-only
- source campaign
- economy transaction ID
- expires_at（必要な場合）

### 安全規則

- 任意のconsole command文字列をplayer入力から組み立てない。
- placeholderをallowlistし、改行/quote/command separatorを検査する。
- Rewards/Quests Bridgeは`FuguCore.jar`のversion付きservice APIだけを利用し、Fugu DBへ直接書かない。currency postingとitem/permission等の受取権はCoreへ渡し、複合報酬では同じDB transactionで確定する。
- reward operationはD-016/D-017どおりCore共通admission gateを通り、仮受理時の`control_epoch`をqueue commandへ伝播してoperation/control行のCOMMIT後だけdurable受付とする。posting/entitlement commit直前にCoreが現行epochを再検証し、旧epochのcommitを拒否する。
- Fuguが管理する全ての非通貨報酬はCore内`EntitlementCore`へ登録し、即時付与はcommit後のclaimとする。inventory満杯、offline、Bridge/依存製品停止時は受取権をCoreに保持し、開始済みretryable claimだけを`claim_status=PENDING_RETRY`として永続化する。
- permission付与も受取権として状態を持ち、期限切れjobと再起動復元を備える。再起動復元はcontrol contextを照合し、maintenance fenceを跨いだ旧attemptは自動再実行せず現行epochの新しいclaim attemptとして再開する。
- composite各要素にsub-operation IDを持たせ、同じidempotency keyの再送で二重posting・二重受取権を作らない。
- command実行後・完了記録前のcrashを安全に再実行できないcommandはcompositeから除外する。
- AxRewards/Quests側のclaim完了とReward Adapterのdelivery完了を二重の正本にせず、`EntitlementCore`の`entitlement_id`/`claim_id`と`claim_status` v1へ一本化する。Bridgeはgeneric delivery statusを永続化せず、Core-owned `claim_status`を書き換えない。未知version/value、wrong namespace、case mismatch、裸の`Pending`は拒否する。

## 4. ログイン報酬

I-030。連続接続ボーナス（I-032 / D-025）とは別企画。

### ticket報酬（D-030）

- **必ず** Common ガチャticket `1` 枚
- それに加え、**独立10%** で Uncommon ticket `1` 枚を追加付与（出なければ追加なし）
- 将来、Rare以上の追加抽選枠を足せる構造にする（初期はCommon必須 + Uncommon 10%のみ）
- DeliveryService / entitlement経由。inventory満杯時はpending

### period / 受け取り（D-032）

- timezone: `Asia/Tokyo`
- 日の境界: **毎日 02:00**（午前2時）。`period_id` はこの切替で進む（0:00ではない）
- rolling 24hは使わない
- joinしただけでは付与しない
- **お知らせ風の専用GUI**でclaimする（通常の雑多なrewardメニューに埋もれさせない）
- 未claim分は消さず残す（バックログ）。保持上限 **90日**（D-050）。超過分から古いperiodを落とす

### streak（D-032）

両方を同時に持つ。

1. **連続streak（猶予1日）**  
   - 連続してログイン報酬periodをclaimした日数  
   - 1 period空けても連続は維持（猶予）  
   - 2 period以上空けると連続だけリセット  
2. **累積days**  
   - claimした日数の合計。途切れても減らない  

表示例: `連続 5日（猶予あり） / 累計 42日`

### マイルストーン（D-032追記・累積）

スタンプカード型。累積claim日数で追加報酬。連続マイルストーンはMVPでは作らない。

| 累計日 | 追加報酬 |
|---|---|
| 7日 | **Rare** ガチャticket `1` 枚 |
| 30日 | **Epic** ガチャticket `1` 枚 |

- その日の通常ticket（Common必須 + 10% Uncommon）とは別枠で追加する
- 同じ累計閾値は1回だけ（再付与しない）
- DeliveryService経由。満杯時はpending

### claim flow

1. period、eligibility、既claim、バックログ一覧を確認
2. reward definition versionをsnapshot
3. claim rowを一意制約付きでreserve（periodごと1回）
4. Reward Adapterで付与（ticket + 該当マイルストーン）
5. Core-owned `claim_status` で照合
6. 失敗はpending / retry。二重claimしない

## 4b. 連続接続ボーナス

I-032 / D-025。

- I-030とは別システム。共通Reward Adapterだけ共有する。
- 連続オンライン時間を計測し、切断時点で即リセット（再接続猶予なし）。
- 報酬はGUI claim。自動付与しない。
- 日次上限・period表示のtimezoneは`Asia/Tokyo`。
- 接続維持を促しオンライン人数を厚く見せる意図を含む。MVPのAFK判定はゆるめ。
- マイルストーン:
  - **15分ごと**: **`150` ふぐコイン**（`15000` minor）（D-056）。
  - **60分ごと**: ガチャticket `1`枚（Common）。60分到達時は15分枠も両方付与。
- ticketは5レア（D-026）。連続接続配布はCommon（D-025/D-029）。
- ログイン報酬/デイリーからのticketは **Common必須1 + 10%でUncommon追加**（D-030）。将来高レア枠可。
- 日次cap（初期base）: 15分枠 `8`回 / 60分枠 `4`回。
- **cap upgrade（D-056）**:
  - 累積接続時間で段解放: **累計20時間ごと**に1段（最大 **4段**）
  - 1段あたり 15分枠 **+2**／60分枠 **+1**
  - 天井: **16 / 8**（base 8/4 + upgrade）
  - 課金・現金・店売りupgrade itemはなし
- ticket item identityはガチャCommonと共通（例: `fugu:gacha_ticket_common`）
- AFK強化は **MVPなし**（ゆるめ維持・D-056）
- UI: `/onlinebonus` で残り時間・今日のcap・upgrade段を表示

## 5. デイリーチャレンジ

I-031 / D-033。ログイン報酬（I-030）とは別。日区切りはログボと同じ `Asia/Tokyo` **02:00**。

### assignment（D-033）

- **共同枠 1件**（全員共通）+ **個人枠 2件**（計3）
- 個人枠のカテゴリ抽選: **簡単 weight 25 / 変化球 weight 75**（＝変化球が出やすい）
- 各枠はカテゴリ内objectiveをserver secret + `period_id`（+個人枠はplayer UUID）で決定。reroll不可
- 前日と同じobjectiveの連続回避
- assignment後はsnapshot固定

### カテゴリとお題（D-033 / D-052）

例に挙げたお題は **正式poolに全部採用**（D-052）。必要数Nは下表。

#### 簡単（個人枠・weight 25）

| objective | N |
|---|---|
| 釣る | 8 |
| 掘る（ブロック破壊） | 64 |
| 食べる | 8 |
| ダメ与える | 40 |
| 歩く | 500 m |
| 置く | 32 |
| 焼く/精錬 | 16 |
| クラフト | 16 |
| 繁殖 | 2 |
| XPを得る | 50 |
| 睡眠する | 1 |
| アイテムを拾う | 32 |

#### 変化球（個人枠・weight 75）

| objective | N |
|---|---|
| 特定エフェクトを受ける（日替わり1種） | 1 |
| ディメンション移動 | 1 |
| 土の材質を変える | 8 |
| 特定バイオームに入る | 1 |
| 天候を変える | 1 |
| エンチャントする | 1 |
| 金床を使う | 1 |
| 村人を治療する | 1 |
| ボート/トロッコ移動 | 200 m |
| 花火で飛ぶ | 1 |
| スカルクを起動 | 1 |
| ハチミツ採取 | 1 |
| 粉雪に触れる | 1 |
| ブラシで磨く | 8 |
| 音符ブロックを鳴らす | 1 |

#### 共同（全員共通枠）

| objective | 条件 |
|---|---|
| ボスを倒す | 対象ボス撃破。貢献: 与ダメ **≥1%** または参加 **≥30秒**（D-052） |
| プレイヤーと取引 | 直接取引またはshop購入 **1回** |
| お金を稼ぐ | Jobs等SOURCE収入累計 **200** ふぐコイン |
| カジノをする | **1回**以上プレイ |
| AH出品または落札 | **1回** |
| Discord連携チャット | **3回**（spam上限付き） |
| 協力ハント参加 | **1回**（資格あり） |

鯖全体の共同メータ系は後段。

### ミニオン / 自動化（D-033）

- **進行に数える（有効）**
- 簡単枠の採掘・戦闘などはミニオンでも進みうる
- 変化球・共同の「人との取引」「ディメンション移動」等は事実上手作業寄り

### 報酬（D-033）

| 条件 | 報酬 |
|---|---|
| 共同枠クリア | ふぐコイン `50` + Common ticket `1` |
| 個人枠1件目クリア | ふぐコイン `30` |
| 個人枠2件目クリア | ふぐコイン `30` |
| **3件すべてクリア** | 追加で Uncommon ticket `1` |

- 各クリア報酬はGUI claim。DeliveryService / Governor経由

### progress

- server eventを正値とする
- cancelled / creative / admin / rollbackは除外
- ミニオン由来は簡単枠などで加算可
- reload後も継続。二重加算しない

### claim

- 自動付与しない。`/daily` GUIでclaim
- periodごと・objectiveごとに一意claim

## 6. 経済との関係

- currency報酬はD-018の明示SOURCE system account legと受取account legを同じcurrency内でbalanceさせ、理由付き記録する
- player/reason別・server/currency別daily SOURCE発行上限を必須とし、具体値は未決定
- 経済状況で報酬を変える場合も、claim時に提示済み内容を下げない
- Kimiは次回periodのreward proposalだけを行い、進行中assignmentを変更しない
- item rewardはPrice Oracleの推定価値も記録し、通貨以外の資産供給を観測する

## 7. UI/command案

permissionとGUIは操作入口であり、D-019の管理認可ではない。Reward/Quest管理操作はhuman principalを保持するauthenticated typed admin APIからCoreのentitlement operationへ変換する。未claimかつversioned上限内の発行/取消、確定状態に基づくpending再開はR2 + step-up、配布済み/高価値entitlement修正、posting/deliveryを伴うquarantine解決、上限超過SOURCE rewardはR3 + 独立human 2名双方のstep-up dual approval必須とする。高価値または不可逆配布はtime-lock代替対象にしない。raw console、OP、wildcard、RCON、Discord role、client GUI確認、任意command templateをauthorizationにせず、直接entitlement/DB編集を禁止する。

| Command | 説明 | Permission |
|---|---|---|
| `/rewards` | ログイン報酬GUI | `fugu.rewards.use` |
| `/daily` | 今日のchallenge | `fugu.daily.use` |
| `/daily track <id>` | HUD追跡 | `fugu.daily.use` |
| `/rewards mailbox` | 未受取報酬 | `fugu.rewards.use` |
| `/daily admin validate` | objective/reward検査 | `fugu.daily.admin` |

Fabric HUDには追跡中objectiveを1件だけ表示し、全一覧はGUIへ置く。

## 8. MVP

- AxRewardsでcalendar daily claim
- Reward Adapter: currency、item、allowlist command、gacha ticket
- Questsの固定daily objectiveを1〜3件
- period ID、一意claim、共通DeliveryServiceのmailbox view
- Economy Governorへのsource記録

次段階でrandom assignment、streak、community challengeを追加する。

## 9. 受け入れ条件

- 同じperiod/questを同時clickしても1回だけ付与する。
- timezone/DST/server clock変更で二重claimしない。
- inventory満杯、economy停止、permission付与失敗を未受取entitlementまたは`claim_status=PENDING_RETRY`として復旧でき、maintenanceを跨ぐ旧epoch attemptは自動再実行せず現行epochで再開・照合する。
- assignment後のconfig reloadでobjective/rewardが別物にならない。
- creative/admin/cancelled eventを誤加算しない。
- 候補0でも課題生成全体を壊さずfallbackする。
- 通貨報酬が台帳にsourceとして残る。
- command rewardへplayer入力を注入できない。
- entitlement発行/取消/repair/retryがD-019のtyped operation、risk tier、step-up/必要なdual approval、request/approval/auditのD-017 transaction記録を通り、OP/wildcard/raw console/RCON/直接DB編集で迂回できない。
- rewardのportable delivery stateが`entitlement_id`/`claim_id` + exact `claim_status` v1としてserializeされ、generic delivery status、operation `PENDING`、未知/case-mismatched tokenを受理せず、Reward Adapter/BridgeからCore-owned statusを書けない。

## 10. 未決事項

- dailyの具体objective表と必要個数N → **D-052で決定**。GUI見た目は後詰め
- ログボ未受取の保持日数 → **90日**（D-050）。お知らせGUIの見た目詳細は後詰め
- 連続接続: 15分 **150**コイン／upgrade・cap天井はD-056。GUI見た目の細部は後詰め可

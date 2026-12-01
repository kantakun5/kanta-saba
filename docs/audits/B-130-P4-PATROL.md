# B-130 P4 常時パトロール（実装前設計レビュー）

実施日: 2026-11-29  
対象: `docs/batches/B-130-P4-DESIGN.md`、現行 `fugu-raid/src/main/**`  
連携先: `DeathKeepListener` / `BagService` / `BagQueryService` / `BagInteractListener` / `BagPickupListener` / `AuctionCommand` / `MailboxRewards`  
補助参照（読み取りのみ）: ロック・自動収納・死亡優先度を確定するため、FuguBags の GUI/保存呼出側と関連死亡リスナー  
結果: **P0 = 5 件 / P1 = 8 件 / P2 = 7 件**

> 現行 `fugu-raid/src/main` は P3 までであり、P4 実装はまだ存在しない。本稿は設計メモをこのまま実装した場合の脱出・増殖・データ喪失経路と、実装開始前に固定すべき契約を示す。ソースコード、テスト、本番、秘密領域、デザイン領域は変更していない。

## 1. 総評

2 抽出点、PDC による自前品との分離、`keepInventory=true` による DeathKeep 抑制、個数単位の 50% 精算という方向自体は妥当である。P2/P3 の非同期合成・配置バッチ・退避フェイルクローズも、P4 から独立した安全境界として維持しやすい構造になっている。

一方、現設計は「開いたチェストと一部クリックへ後からタグを付ける」方式であり、戦利品の全ライフサイクルを所有していない。カーソル、ホッパー、クリエイティブ操作、死亡時 keep-list、地面 Item、切断・再起動、郵便失敗までを同じ不変条件で扱わないと、タグなし持出し・複製・自前品喪失が残る。また、既存 FuguBags と FuguEnchantBridge は設計メモの優先度前提どおりには動かない。

**実装開始ゲート: 下記 P0/P1 を設計へ反映し、各イベント処理の順序と再入防止を単体テスト可能な状態機械へ落とすまでは実装しない。**

---

## 2. P0（致命的。戦利品持出し・複製・自前品喪失を防ぐため必須）

### P0-01 「オープン時＋一部クリックの後付タグ」では、未タグの搬出・地面経由を閉じられない

**箇所**

- P4 設計 §3.1（50〜58 行）、§3.2（60〜76 行）
- `PaperRaidBlockApplier.java:30-48`（loot table を設定するが内容物へ PDC は付けない）
- `RaidBuildGuardListener.java:29-43`（現行は PLACING 中だけを対象）

**問題**

チェストの通常取得だけでなく、少なくとも次の経路が現設計から抜ける。

- Shift クリック、数字キー、オフハンド入替、ダブルクリック集約、ドラッグ、クリエイティブの複製/中クリック、`ClickType.CREATIVE`。
- 未開封 loot chest を含む `InventoryMoveItemEvent`（ホッパー/ドロッパー等）と `InventoryPickupItemEvent`。オープン時タグだけでは搬出経路の出所保証にならない。
- BlockBreak による内容物ドロップ。P4 設計が対象をサバイバル/アドベンチャーに限定すると、OP/クリエイティブがタグ付与前の内容物を壊して取れる。
- ItemFrame、ArmorStand、Chest/Hopper Minecart、DecoratedPot、かまど・醸造台・金床・砥石・鍛冶台等の GUI/エンティティ退避。
- クラフト結果は材料タグを通常引き継がない。`CraftItemEvent` だけの記述では、Prepare 系やクリエイティブ経路までの契約が不明である。
- タグ付き戦利品の Q ドロップを許すと、死亡・退出・時間切れで所持品を消しても地面側は残る。同じ ACTIVE ランへ再参加して回収すれば、全ロスト規則を回避できる。

**必須の修正条件**

1. **どこにあっても現行 run の戦利品には `raid_loot + raid_run_id` があり、通常領域へ出る瞬間だけ正当精算でタグが外れる**ことを不変条件とする。`raid_run_id` 一致を判定に必須とし、別 run / 不明 run のアイテムを正規品として清算しない。
2. チェストのオープン、全 `InventoryClickEvent` / `InventoryDragEvent`、全コンテナ転送、`ItemSpawnEvent` / `BlockDropItemEvent` / `EntityDeathEvent` / `EntityPickupItemEvent` の各出口で出所を検査する。単に `getCurrentItem()` だけでなく、raw slot、cursor、old/new cursor、drag new items、hotbar button、source/destination inventory の world/location を見る。
3. ラン中は raid world のプレイヤーによる破壊・設置を GameMode に関係なく遮断し、戦利品の外部コンテナ/エンティティ格納を遮断する。ホッパー類が raid 内インベントリからも raid 内地面 Item からも取得できないことを明示する。
4. `raid_loot` の `PlayerDropItemEvent` は原則キャンセル（または即時除去）とし、地面に逃がさない。自前品だけは既存の所有品保護のため拾得時に誤タグ化しないこと。
5. 戦利品のクラフト、金床、砥石、鍛冶、バンドル、シュルカー、FuguBag、バッグ GUI を、材料のいずれかが現行/不明 run の raid loot なら必ず拒否する。結果タグを付け直すだけでは通常化防止にならない。
6. run 終了・再生成時には raid world 内の対象 `Item` エンティティも run ID を見て除去し、古い地面戦利品を次 run へ残さない。

### P0-02 カーソルと死亡時 keep-list が精算対象から抜け、戦利品が残る/複製される

**箇所**

- P4 設計 §4.2（95 行）、§4.3（100〜103 行）、§4.5（115〜118 行）
- `BindingCurseListener.java:135-172`（HIGH で `event.getItemsToKeep()` へ clone を追加し得る）

**問題**

抽出時にカーソルを「空きへ移す」だけでは、`InventoryCloseEvent`、death、quit、timeout、再生成で同じカーソル品の所有権が確定しない。`player.getInventory()` と `getItemOnCursor()` の処理順・close による返却・地面 drop が設計されていない。クラフト台・チェスト・バッグ GUI を開いたままの死亡/切断では特に危険である。

さらに `PlayerDeathEvent.getDrops().clear()` だけでは、先行する HIGH リスナーが作った `getItemsToKeep()` のタグ付き clone まで除去できる保証がない。バインド呪い付きの戦利品が復帰する余地がある。

**必須の修正条件**

1. 精算入力は **PlayerInventory の storage 36、防具 4、オフハンド 1、カーソル 1** を一意の slot ID で列挙する。`getContents()` と個別防具/オフハンドを二重処理しない。
2. 死亡 HIGHEST では、player inventory と cursor に加えて `event.getDrops()`、`event.getItemsToKeep()` にも同じ run 判定を適用する。タグ付きは keep-list からも除き、自前品は後述 P0-05 の後続 MONITOR まで含めて保護する。
3. close をトリガーとする全処理で、`closeInventory()` の前後に cursor と両側インベントリを再検査し、意図しない返却/drop を行わない。close による返却を利用して精算を二重実行しない。
4. 抽出時も cursor のみ特別扱いせず、同一トランザクションでタグ除去する。どうしてもインベントリへ入らない分だけを郵便トランザクション（P0-03）へ渡す。
5. timeout は同一 slot の個数を減らすだけなので新たな溢れを作らないこと。死亡/退出/切断では対象品を複製せず確実に null/AIR へ置換すること。

### P0-03 抽出・時間切れ・死亡・退出の二重精算と郵便失敗時の扱いが未定義

**箇所**

- P4 設計 §4.2〜§4.5（90〜118 行）
- `MailboxRewards.java:59-111`（Core 不在/失敗時に online なら地面 drop、offline なら lost ログ）

**問題**

同 tick の抽出到達と timeout、`/raid end` とタイマーの次 tick、quit と death、quit による InventoryClose と精算、再生成とチャンネル完了が競合する。参加者除外を最後にする実装では、複数経路が同じ戦利品に対して郵便付与・タグ除去・帰還を繰り返せる。

郵便についても `MailboxRewards` の地面 drop フォールバックをそのまま使うと、抽出先がまだ raid の場合に再タグ化/再拾得できる。また Core が無くてログだけにすると戦利品が失われる。逆に郵便成功を確認する前に手元を消せば、再試行による重複と喪失のどちらも避けられない。

**必須の修正条件**

1. プレイヤーごとに `ACTIVE -> SETTLING -> EXTRACTED|DEAD|TIMED_OUT|LEFT|QUIT` の一回きり状態遷移を設ける。run 自体にも `STARTING|ACTIVE|FINISHING|ENDED` を持たせ、timeout 全体と個別抽出を相互排他にする。
2. Bukkit API・インベントリ走査・帰還はメインスレッドで直列化し、各精算の入口で **run ID と参加者状態を必ず再検査**する。走査は clone した入力に対して一度だけ行い、計算前後で個数を照合する。
3. `SETTLING` の再入、close/quit/death の再入、連打、同 tick 連続 timeout は no-op とする。`FINISHING` 後に新規 join / extract 完了 / rebuild を受け付けない。
4. 郵便は **対象 clone と元 slot を同時にロックし、RewardGrant の OK を確認後にだけ元 slot を消す**。失敗時は元のタグ付き品を保持し、地面 drop や通常化をしない。ログだけで喪失確定もしない。
5. 郵便の idempotency key は run、player、精算種別、slot/overflow 単位で安定させ、同じ失敗処理を再試行しても重複しないようにする。例外/結果不明時は新 key を発行せず同 key で再照合する。
6. `serializeAsBytes()` 後の `item_b64` には実際の amount を持つ溢れ stack を入れる。Core 未導入/非 ACTIVE はログ＋安全保留を必須とし、`MailboxRewards` の ground-drop fallback は再利用しない。

### P0-04 死亡画面の切断・再起動・再ログイン時に、古いタグ品と帰還先が復元できない

**箇所**

- P4 設計 §4.5（115〜118 行）
- `FuguRaidPlugin.java:67-82`（現行は quit で lifecycle 通知、disable で world shutdown を行うだけ）
- `RaidBuildLifecycle.java:136-154`（quit/leave の return 処理は P4 参加者精算を含まない）

**問題**

死亡画面で切断すると `PlayerRespawnEvent` は来ない。quit 時の「次回ログイン時に raid 内なら帰還」だけでは、死亡済みで座標が raid のまま・リスポーン予約が消える・通常世界で復活するがタグ品だけ残る場合を扱えない。サーバー強制停止では onDisable も来ず、メモリ上の参加者と run は消えるが playerdata 側のタグ品は復帰しうる。

一方、死亡で参加者除外した後の quit が再度精算されれば、P0-03 の二重処理になる。

**必須の修正条件**

1. 帰還先と精算済み結果を参加者一覧から分離し、quit しても消さない。再ログイン時に alive か、respawn 待ちかを区別し、join の次 tick / `PlayerRespawnEvent` の両方から一回だけ帰還する。
2. quit 時に close/cursor を含めて loot を削除したことを記録し、death 済み quit や後続 close が再精算しない。teleport 不可なら帰還フラグを残す。
3. プラグイン再起動・強制停止後の join 時には、**有効な現在 run の正当な状態がない全 raid タグを fail-closed で除去/隔離**する。オフライン playerdata を直接読み書きして解決しない。
4. onDisable は全員について個別に try/finally し、戦利品を消し、BossBar/task/channel を解放してから既存 `world.shutdown()` の cancel 処理へ進む。1 人の帰還失敗で残りの参加者処理を中断しない。
5. 強制停止後・死亡画面 quit・通常死亡直後 quit・respawn 前 plugin reload のそれぞれで、自前品/バッグは保持、戦利品 0、帰還先は raid 外を検証する。

### P0-05 `keepInventory=true` でも VanishingCurseListener が MONITOR で自前品を消すため、死亡保護は成立しない

**箇所**

- P4 設計 §4.3（100〜104 行）
- `DeathKeepListener.java:36-59`
- `VanishingCurseListener.java:29-52, 73-99`
- `SoulListener.java:53-57`

**問題**

DeathKeep の契約自体は正しい。`DeathKeepListener` は MONITOR で `event.getKeepInventory()` が true なら早期 return するため、新しいエスクローも BagSoftDep の ESCROW lock も作らない。FuguCombat の SoulListener も keepInventory を変更せず、Soul を 0 にするだけである。

しかし `VanishingCurseListener` は MONITOR で keepInventory を見ず、消滅呪い付きの自前品を inventory / drops / itemsToKeep から必ず除去する。条件によっては inventory 全体を wipe する。したがって P4 の HIGHEST 処理の後で、**自前装備100%保護が確定的に破られる**。

**必須の修正条件**

1. `VanishingCurseListener.onDeath` が `event.getKeepInventory()==true` の場合は一切の inventory 操作を行わない契約を追加する（最も単純で、DeathKeep と同じ意味論になる）。設計だけで fugu-raid HIGHEST 内の処理を増やしても、この後続 MONITOR には対抗できない。
2. 連携モジュールを原則変えない方針を維持するなら、P4 非ゴールと実現可能性の矛盾を解消する設計変更が必要。respawn 復元で逃げる場合も、死亡画面 quit との整合が必要で、安易なスナップショット復元を許可しない。
3. 消滅/バインド呪いの自前品、消滅/バインド呪いの raid loot、通常自前品を混在させた死亡テストを必須とする。新規 DeathEscrow ゼロ、Bag lock=NONE、自前経験値/装備完全保持、raid loot=0 を同時に確認する。

---

## 3. P1（実装・受入前に必須修正）

### P1-01 FuguBags の実イベント順序とロック解放手段が設計と一致しない

**確認した実装**

- 手持ち bag 右クリック: `BagInteractListener.java:25-43` は **HIGH、ignoreCancelled=false（既定）**。LOWEST で cancel しても `open()` が走る。
- インベントリ内 bag 右クリック: 同 45〜70 行は HIGH、ignoreCancelled=true。
- `BagService.open`: 63〜86 行で **GUI open 前に `tryLockOpen()`** する。
- `BagQueryService.closeOpenView`: `BagService.java:182-195` で unlock し、該当 viewer なら close する。
- `BagGui.Holder`: `BagGui.java:63-84` は package-private で、id メソッドも package-private。fugu-raid から通常の型参照を設計どおり書けない。

**必須の修正条件**

1. 「LOWEST cancel で手持ち開封を防げる」と誤解しない。手持ち操作、インベントリ内右クリック、`/bag` をそれぞれ遮断し、最終的に `InventoryOpenEvent` も HIGHEST で拒否する。
2. `BagService.open()` が進んだ場合も、開封キャンセル後に同一 bag instance の `closeOpenView()` を必ず呼び、`finally` で unlock を確認する。開封がキャンセルされたのに `Lock.OPEN` が残る状態を許さない。
3. `BagGui.Holder` の直接参照を前提にしない。手持ち/クリック元の ItemStack から `BagQueryService.instanceId()` を取得し、参加時・退出時の sweep と組み合わせる。全 instance を無差別 close して他人 viewer を切らないこと。
4. FuguBags を plugin.yml の softdepend に加え、サービス未登録時は bag を開けない他経路に依存せず、コマンド/インベントリ open 遮断で fail-closed にする。
5. 参加前の bag 開封、手持ち右クリック、インベントリ右クリック、`/bag`、`/fugubags:bag`、抽出後の再開を連続実行し、各段階で `BagQueryService` / `/bag audit` による lock=NONE を確認する。

### P1-02 自動収納の停止手段と「bags.yml を一切変更しない」の意味を厳密化する

**確認した実装**

- `BagPickupListener.java:23-48` は HIGH、ignoreCancelled=false。事前 cancel だけでは自動収納を止められない。
- ただし `BagSlot.java:57-64` は `prototype.isSimilar(probe)` を使うため、通常品と raid PDC 付き品は一致しない。
- `closeOpenView()` 自体は保存しないが、`player.closeInventory()` に反応する `BagGuiListener.java:71-83` が `refreshShell()` し、`BagService.java:110-129` 経由で `store.saveAsync()` を呼ぶ。

**必須の修正条件**

1. raid 内拾得は LOWEST などで **BagPickup HIGH より先に raid_loot / raid_run_id を付与**する。PDC 差によって autoDeposit=0 になることを保証し、BagPickup の cancel だけに依存しない。
2. 同種の通常品を事前収納したバッグで、同 Material の raid loot を拾い、袋の仮想 count とプレイヤー所持数が保存前後どおりであることを検証する。既にタグ汚染された bag prototype へは不用意に寄せない。
3. 「bags.yml 未変更」が **ファイルへの一切の save を禁止**という意味なら、現行 `closeOpenView -> closeInventory -> saveAsync` と矛盾する。FuguRaid が `BagStore` / save / lockEscrow / unlockEscrow / 内容変更 API を呼ばず、FuguBags の通常 close に伴う保存だけを許すのかを設計へ明記する。
4. 厳密に save すら禁止するなら FuguBags 側 API 変更を正式なスコープへ追加するまで実装しない。どちらでも `bags.yml` のコピー・上書き・直接編集を行わない。

### P1-03 ラン状態と P2/P3 再生成状態を一本化しないと、ACTIVE 中再生成・二重 start・消費済みマップ再利用が起こる

**箇所**

- P4 設計 §4.1（84〜88 行）
- `RaidWorldService.java:142-261`（再生成は前 BuildHandle を supersede）
- `RaidWorldService.java:264-306`（現行 join/test 待機）
- `RaidWorldService.java:727-838`（完了時に全待機者と raid 在場者を入口へ送る）

**必須の修正条件**

1. STARTING は build 開始前に確定し、同じ run の二重 start/build は拒否する。STARTING 参加待機者は teleport 成功後にだけ ACTIVE participant とする。
2. ACTIVE/FINISHING の raid run がある間は `/raid test`、`/raid rebuild`、別 seed の run start を拒否するか、明示的な一括終了精算を完了してから実行する。P3 supersede を暗黙に流用しない。
3. 新規 run は runId を新規採番し、**必ず新しい generation またはすべての run chest/Item を初期化した map** を使う。前 run の空 chest を `/raid start` でそのまま再利用しない。join は既存 ACTIVE にのみ許可する。
4. 既存 `/raid test` / PLACING 退避で自動転送される非参加者を、P4 participant に勝手に昇格させない。P4 start wait queue と P2/P3 lifecycle queue の対応をメイン側で明示する。
5. build failed / cancelled / superseded では run 開始しない。participants、BossBar、extract progress、returnLocations、task を開始前状態へ巻き戻し、P2/P3 既存失敗ハンドリングと二重 clear を起こさない。

### P1-04 抽出チャンネルに即時キャンセル、再入防止、全終了時の BossBar/task 解放が必要

**必須の修正条件**

1. 1 秒 task だけで離脱判定せず、3.0m 外 / `|dy|>2.5` への move と teleport で即時 reset する。task と move の境界で pointId、floor、world、runId、participant state を再検査する。
2. 未キャンセルの `EntityDamageEvent` で reset し、死亡、quit、leave、world changed、run end、OP `/raid end`、再生成、plugin disable も同じ cancel 口を通す。純粋な距離復帰だけを「継続」とみなさない。
3. 進行状態は wall-clock 依存の `progress++` にせず、単調時計または server tick deadline で 5 秒以上を保証する。ActionBar の 5→1 と実際の成功タイミングを一致させ、lag 中に 5 秒未満成功しない。
4. 成功処理に入る前に `alive && online && !dead && correct world && ACTIVE participant` を再検査する。死亡精算との同 tick 競合は P0-03 の状態遷移で解決する。
5. BossBar は player から確実に remove し、進捗 map も削除する。timer は plugin の単一 owner で管理し、最終参加者 0、run end、rebuild、shutdown の全経路で cancel する。

### P1-05 2 抽出点は座標生成だけでなく、2〜4 階の実到達性と通行安全を保証する

**箇所**

- P4 設計 §2（32〜44 行）
- `RaidLayoutGenerator.java:58-186, 211-260`
- `RaidModuleSynthesizer.java:573-686`
- `RaidCoordinates.java:23-63`

**必須の修正条件**

1. primary は生成済み最上階 EXIT と完全同一 cell / 座標系を使い、secondary は `max(0,floorCount-2)` 内で ENTRANCE、EXIT、全 ELEVATOR、既存抽出点を除外して決定論的選出する。2F なら 1F secondary、4F なら 3F secondary を検証する。
2. secondary へ変換しても LOOT が全体に 1 室以上残ることを選出前に判定し、候補不足は生成失敗として分かる形にする。seed と各 floor の選出順を固定する。
3. `RaidExtractPoint` を immutable な純データで plan/layout に保持し、map の `extract`、合成ブロック、session の検索に同じ値を使う。成功世代の `cellStride / floorY / floorSeparationX` から解決し、現行 config 再読でずらさない。
4. 設計の LODESTONE `floorY+1` と SEA_LANTERN/EMERALD_BLOCK `floorY+2` では、player feet=`floorY+2` の位置が solid block になる。feet/head を AIR に保つ配置へ直し、実際に点直上または点隣で 5 秒立てることを確認する。
5. secondary marker が中央灯、チェスト、日照センサー、入口マーカー、壁/廊下 carve と重ならないことを全タイプ・2/3/4F・min/max room size で単体テストする。

### P1-06 コマンド遮断は root 名のブラックリストだけでは不足。正規化と許可コマンドを固定する

**必須の修正条件**

1. raw message の先頭 `/`、連続空白、root のみの namespace `plugin:`、大文字小文字を正規化し、root と第 1 引数を分離する。実在する `/fugubags:bag`、`/fuguauction:auction`、`/fuguraid:raid` と、`/backpack`、`/bp`、`/ah` を含める。
2. `/fugu claim` は第 1 引数まで評価してブロックし、単なる `/fugu status` のような文字列一致にしない。不要なエスケープや追加空白、別 namespace を受入テストにする。
3. オークションは `AuctionCommand` 自体にレイド判定がなく、sell/join/cancel が全部許可される。`/auction sell` だけでなく `/auction` 文言経路と alias を全域遮断し、抽出成功後に初めて通常利用可能へ戻す。
4. `/menu` 等から item 移動・teleport・外部 GUI を開く抜け道があるため、列挙漏れで安全な allowlist（少なくとも安全な raid 系、必要なチャット系）へ切り替えることを推奨する。ブラックリストを維持するなら teleport、買売/売却、保管、メール、各プラグイン GUI の root を実サーバー登録コマンドから棚卸しする。
5. `block-commands-for-op=true` では permission 判定前に OP を含めて遮断する。ただし OP の `/raid end` と admin 以外の `/raid leave/status/map` は run 状態に応じて実行できる。ボットが通常 player/OP の両条件で確認する。

### P1-07 Difficulty.NORMAL は新規作成時だけでなく既存ワールドにも毎回適用する

**箇所**

- P4 設計 §2.1（44 行）
- `RaidWorldService.java:81-103`

**問題／必須の修正条件**

`ensureWorld()` は既存ワールドで即 return するため、84〜103 行の後半へ到達しない。新規作成時だけ PEACEFUL→NORMAL に変える実装では、検証サーバー再起動後も PEACEFUL のままで、死亡/飢えの受入が意味を持たない。

共通の `configureWorld(World)` を作成・既存ロードの両方で呼び、`DO_MOB_SPAWNING=false`、`KEEP_INVENTORY=true`、`DO_DAYLIGHT_CYCLE=false`、`DO_WEATHER_CYCLE=false`、`autoSave=false`、NORMAL、時刻/天候を同じ場所で適用する。WorldBorder など現在の成功世代値を上書きしないよう、P2/P3 の apply 順と分離する。

NORMAL 化で PEACEFUL 時の自動回復/飢えの挙動が変わる。落下ダメージと自然回復を P4 戦闘検証の対象として明示し、既存 P2/P3 単体 128 件と 2 つの live scenario を回帰実行する。DO_MOB_SPAWNING=false は維持し、自然湧きの回帰で誤検証しない。

### P1-08 50% 分割は「slot の metadata を保持した個数保存」として実装する

**必須の修正条件**

1. 入力は現行 run ID の raid loot だけを一意 slot で列挙し、`long totalUnits = sum(amount)`、`keepUnits=floor(totalUnits*ratio)` とする。0、1、2、3、4、10、64 超の複数スロットで `keep+lost=total` を確認する。
2. Random 注入の部分選択は各個体が同確率になるアルゴリズムとし、元 slot へ選択数を集計する。新たに Material から ItemStack を生成し直さず、**元 stack を clone して amount だけ変更する**ことで ItemMeta、耐久、エンチャント、カスタムモデル、その他 PDC を保持する。
3. 保持分のみ `raid_loot` / `raid_run_id` を除去し、残り 0 の slot は AIR/null にする。保持分と消滅分の clone が同じ参照を共有しない。setItemMeta 前後で耐久・エンチャント・個数を比較する。
4. `keepRatio` は finite かつ 0..1 に制限し、`totalUnits * ratio` を int に落とす前に境界を保証する。timeout 中に同一 inventory を二度列挙しない。
5. timeout では元スロットが容量内のままのため郵便は不要を原則とし、cursor 等の例外的溢れだけ P0-03 の安全な郵便に回す。Core 不在でも通常品 drop はしない。

---

## 4. P2（設計明確化・診断・回帰防止）

### P2-01 PDC の実際の namespace が設計本文と異なる

P4 設計 §1 では `fugu_raid:raid_loot`、§3.1 では `NamespacedKey(plugin,"raid_loot")` となっている。後者は通常プラグイン名から `fuguraid:raid_loot` となる。live シナリオや手動検査が別 key を見ると擬似失敗/見落としが起こる。

**修正条件:** helper の定数 1 箇所だけで key を決め、ユーザー確定 key を使うなら `NamespacedKey.fromString("fugu_raid:raid_loot")` 相当を使用する。`raid_run_id`、自前 drop 印も同様に設計・実装・テストを一致させる。

### P2-02 wall clock、設定境界、残秒/ログの数え方を固定する

`endEpochMillis - System.currentTimeMillis()` は OS 時刻変更の影響を受ける。設定も duration 以外の正規化が未定義である。

**修正条件:** duration=30..7200、extract-seconds、radius、ratio、secondary、OP block を RaidConfig の typed getter で検証し、NaN/Infinity/負数を安全値へ処理する。残秒とチャンネルは単調時計を優先し、status の `remainingSec` の切上/切捨を固定する。`lootItems`、`keptItems`、`lostItems` がスタック数か個数かを明記し、50% 検算は個数で行う。

### P2-03 既存 DeathEscrow があるプレイヤーは Raid death 後に古い GUI を開きうる

`DeathKeepListener.java:72-93` は death ごとの新規 escrow 作成有無にかかわらず、respawn 時に `escrowStore.openFor()` があれば 20 tick 後に GUI を開く。Raid death で新規 escrow=0 でも、以前の未処理 escrow は開きうる。

**修正条件:** 今回の受入は「Raid death で新規 escrow を作らない」「BagSoftDep.lockEscrow が走らない」と限定し、過去 escrow の表示を誤って失敗扱いにしない。旧 escrow 保持、bag shell 内容/lock、通常世界での GUI 利用を結合テストして、P4 が古い DeathKeep データを壊していないことを確認する。

### P2-04 推奨部屋サイズと config 範囲が交差しないときの正規化に既存バグがある

`RaidLayoutGenerator.determineRoomSize()` は `lo>hi` を swap する。例えば secondary 推奨 12..16、config min=20/max=25 なら 16 と 20 が混在し、「[minRoomSize,maxRoomSize] へクランプ」に反する。既存 ENTRANCE/EXIT 等にも同じ条件がある。

**修正条件:** 下限制御を swap せず、実効 `lo<=hi` と全戻り値の `min<=width/depth<=max` を不変条件にする。shared helper を変える場合は P3 の決定性を考慮して単体テストを追加し、少なくとも SECONDARY_EXIT で min=8、12、16、20、25 を検査する。

### P2-05 現在の受入列だけでは高リスク境界を網羅できない

設計 §7.2〜§7.3 は 2 抽出、基本 death/timeout、基本 bag/auction が中心で、dupe の負のテストが不足している。

**修正条件:** §6 の必須検証マトリクスを単体/ライブ受入へ追加する。特にイベントキャンセル後に cursor、bag count、inventory、ground Item、mailbox の総数を照合し、単に「GUI が閉じた」「メッセージが出た」を PASS としない。

### P2-06 自前ドロップ印の所有者/run/再生成後の寿命が不明である

`raid_overworld_drop` は Item エンティティ側の 1 BIT だけのため、別 run の印付き地面 Item が残ると正しい出所を判別できない。また名称は overworld だが使用場所は raid 内 drop である。

**修正条件:** 自前 drop を自前品として誤タグ化しない対象を owner と run ID で判断するか、少なくとも run 開始/再生成で対象 Item を掃除し、印が次 run に効かないようにする。部分拾得で残った Item エンティティと誰が拾った場合もタグ判定が変わらないことを定義する。

### P2-07（P3 残件 P2-R2-01）`Chest.update()` の false が READY に進む

現行 `PaperRaidBlockApplier.java:45-48` は `chest.update(true,false)` の boolean を無視する。`RaidBlockBatcher.java:86-98` は `applyChest=true` を受けて成功数を加算するため、state 反映失敗を成功扱いできる。

**修正条件:** `if (!chest.update(true, false)) throw new IllegalStateException(...)` を適用し、失敗時に applyChest=true、配置数加算、READY を出さないことを単体テストする。正常時は `clear -> seeded loot table -> update` の従来順を維持する。

---

## 5. P2/P3 安全境界の非劣化チェックリスト

以下は P4 実装後の再監査で一項目ずつ確認する。本実装前レビューではテスト未実施であり、既存 PASS を P4 PASS とみなさない。

| # | 現行確認 | P4 完了条件 |
|---|---|---|
| 1 | `RaidModuleSynthesizer` の合成は Worker で純データ生成し、World/Block/Player に触れていない | extractPoints や SECONDARY_EXIT を加えても、Worker で World/Location/Block/Chest/ItemStack/PDC/BossBar/RaidSession を参照・変更しない。Bukkit 操作は main callback に限定 |
| 2 | `BuildHandle.cancel()` が synthesis、全 chunk future、preload、batcher、batchTask を所有・停止する | P4 の generation supersede / shutdown から同じ cancel を通す。新規ラン task/channel progress は別 owner で全解放し、旧 generation が run/map/metrics を更新しない |
| 3 | PLACING 前と各 batch tick に全員退避・在場ゼロを検査し、失敗時は配置しない | P4 start/rebuild を統合しても退避失敗 1 人で 0 block FAILED を維持。精算 teleport 失敗を握り潰して PLACING へ進まない |
| 4 | PLACING の参加/再参加/respawn/外部 teleport/操作を遮断する | STARTING と ACTIVE の参加判定を追加しても、P2/P3 wait/evacuated return の意味と `internalTeleportAllow` を広げすぎない |
| 5 | clearRegions は現行＋旧領域、AIR emission は全現行 moduleRegions を除外する | secondary room を追加しても floorClearRegions / clearRegions / dirty snapshot の immutable 置換を維持。P4 成功時に dirty を moduleRegions へ縮めない |
| 6 | 完了時 `dirtyRegions=plan.floorClearRegions()` で旧階縮小時の外周・上下を追跡する | 2/3/4F 間切替と 4→2 縮小を P4 抽出点込みで再現し、旧 secondary marker と ground Item の残骸も除去する（memory dirty の再起動非対象は P3 既知制限どおり） |
| 7 | `RaidCoordinates` が slot/floor 分離・中央・detector/feet Y を単一定義する | extract/map/session/テストが同じ成功世代の cellStride/floorY/floorSeparationX を使用し、座標計算をクラス別に再実装しない |
| 8 | チェストは block edits 完了後、clear、seeded loot table、update。applyChest=false は例外 | P2-07 の update 戻り値検査を追加し、対応単体 false 経路と正常経路を通す。P4 で chest タグ化しても既存 seed 再初期化を壊さない |
| 9 | metrics/status/map、seed/floor 入力、1-based floor などの P2/P3 契約が存在する | 既存項目を残し extracts/run のみ末尾追加。P4 ログ prefix を変えるなら対応テストだけを意図的に更新し、他の数値・語彙を変えない |
| 10 | P3 単体 128 件、`raidmap-p2-batch`、`raidmap-p3-multifloor` が安全境界を保持している | P4 実装後に全単体テストを実行し、P2/P3 live も必要な回帰確認を行う。NORMAL 化だけを既存失敗の理由にして旧テストを削除しない |

---

## 6. 実装前後の必須検証マトリクス

### 6.1 戦利品の移動・増殖（キャンセル後は必ず個数照合）

- チェスト: 左右クリック、Shift、1..9 数字キー、F オフハンド、ダブルクリック、Q/Ctrl+Q、単発/均等ドラッグ、クリエイティブ/中クリック。
- 自動移動: ホッパー、ドロッパー、ホッパー付きトロッコ、チェスト破壊（各 GameMode）、爆発や他プラグイン搬出を想定した ItemSpawn/BlockDrop。
- 外部退避: クラフト、金床、砥石、鍛冶台、バンドル、シュルカー、FuguBag、外部 chest、エンダーチェスト、アイテムフレーム/ArmorStand。
- Cursor/main/armor/offhand へ戦利品を散らし、extract / timeout / death / quit / plugin disable / rebuild を実施。view close の前後と通常世界帰還後も raid タグと総数を確認。
- 自前品 Q drop と再拾得、他人拾得、部分拾得、通常品と raid loot のマージ不可、地面 raid loot の next-run 非残存。
- `extract` と `/raid end`、`/raid end` の連打、`death` と quit、`extract` と quit を同 tick 化し、mailbox 付与・タグ除去・ログは一回だけ。
- Core ACTIVE/停止/非 ACTIVE、serialize 失敗、grant 失敗、grant 成功後の再試行で inventory+cursor+mailbox+world drop の総数を照合。Core 不在時は安全保留で地面 drop=0。

### 6.2 FuguBags / DeathKeep

- 参加前に開いた bag を閉じること、run 中の手持ち/インベントリ内/コマンド開封を止めること、各処理後に Lock.OPEN が残らないこと。
- `/bag`、`/backpack`、`/bp`、`/fugubags:bag`、通常/OP、FuguBags 未導入時。
- 通常スタックを事前収納した bag で、同 Material の raid loot を拾う。袋 count と通常世界帰還後の内容が変更されず、抽出後は通常収納できること。
- FuguRaid が BagStore や bags.yml、escrow lock API、バッグ内容を直接変更しないこと。close による通常 save を許容するかの仕様を先に固定すること。
- 消滅/バインド/通常の自前品と raid loot の混合 death。新規 DeathEscrow=0、Bag ESCROW lock 増分=0、自前品/XP 完全保持、raid loot=0。
- 既存 escrow ありの死亡画面 quit、再ログイン、respawn で、古い escrow データを消さず帰還 GUI の誤判定をしないこと。FuguCombat は Soul reset のみで keepInventory を変更しないことを現行どおり維持。

### 6.3 抽出・マップ・難易度

- 2F/3F/4F で primary=最上階、secondary=floorCount-2、非衝突、seed 決定性、LOOT>=1、marker feet/head 通行、actual 5 秒抽出。
- 3.0m 境界内外、`|dy|>2.5`、点間 teleport、エレベーター移動、damage、death、quit、run end、再生成で即キャンセルし、BossBar/task/progress が残らない。
- `/fuguauction:auction sell`、`/fugubags:bag` を含む名前空間・alias・大文字・空白・OP と抽出後利用再開。
- 既存ロード済み world でも NORMAL、DO_MOB_SPAWNING=false、KEEP_INVENTORY=true が維持されること。飢え・自然回復・落下・死亡・P2/P3 回帰を確認。

---

## 7. 実装開始／再レビューのゲート

1. P0-01〜05 と P1-01〜08 を設計メモへ反映し、特に BagInteract の実優先度、Vanishing の MONITOR 処理、カーソル/keep-list、精算状態機械、郵便失敗時安全保留を明文化する。
2. §5 の P2/P3 非劣化条件を維持し、P3 残件の `Chest.update()` boolean 検査を同時に解消する。
3. §6 の負のテストを単体/ライブへ実装し、**個数保存・lock 回復・再入 no-op** を確認する。
4. パトロール再監査で **P0/P1 = 0**、`:fugu-raid:test` 全 PASS、対象 live scenario 2 回連続 PASS を得るまでは受入しない。
5. 本番、playit、秘密ファイル、プレイヤー DB、`bags.yml` の直接編集、デザイン領域には引き続き触れない。

---

# Round 2 再監査（実装後・2026-11-29）

対象: 設計 v2、`fugu-raid/build.gradle.kts`、`fugu-raid/src/main/**` 全件、`fugu-raid/src/test/java/dev/fugu/raid/**` 全件、`distribution/live-test/scenarios/raidmap-p4-loop.mjs`  
実施範囲: 静的独立監査のみ。ソースコード・テスト・設定は変更していない。  
結果: **P0 = 3 件 / P1 = 0 件 / P2 = 2 件。受入ゲート FAIL。P0 が残るため公式 Gradle テスト・ビルドおよび検証サーバー反映は実施しない。**

## R2-1. 新規 P0

### R2-P0-01 精算済みプレイヤーが同じ ACTIVE run へ再参加でき、一回きり精算を無限に反復できる

- `RaidRunSession.java:145-155` の `addParticipant()` は `ACTIVE` / `SETTLING` だけを拒否し、`EXTRACTED` / `DEAD` / `TIMED_OUT` / `LEFT` / `QUIT` を再び `ACTIVE` へ上書きする。
- `RaidRunService.java:189-218` の `joinRun()` は過去の終端状態を検査せず `enterActiveRun()` を許可する。`completeSettlement()` が終端状態を変更しないだけでは再参加を防げない。
- 他の参加者が残って run が ACTIVE の間、抽出者が `/raid join` → 再取得 → 再抽出を繰り返せる。死亡・退出後の再参加も可能で、P0-03 の「参加者・run ID ごとの一回きり精算」と戦利品精算の非増殖条件が成立しない。

**必須修正:** 同じ run で終端状態へ到達した UUID の再登録を拒否し、`addParticipant(EXTRACTED|DEAD|TIMED_OUT|LEFT|QUIT)`、抽出後 `/raid join`、死亡後 `/raid join` の単体／ライブ負のテストを追加する。

### R2-P0-02 満杯インベントリ＋自前品カーソルの死亡／退出で、自前品を地面へ落として purge する

- `RaidRunService.java:975-983` は自前カーソル品を `addItem()` するが、満杯で leftover が残るとカーソルに残したまま返る。
- 死亡経路は直後に `player.closeInventory()`（381-383 行）を呼ぶ。通常の close 返却に失敗した自前品は raid world へ地面 drop され、`onItemSpawn()` によって戦利品タグを付けられる。
- 最後の参加者なら `finishRunIfEmpty()` → `purgeRaidItemEntities()`（1068-1076 行）でその地面 Item を削除する。自前品を保護するどころか確定的に失い得る。`handleLeave()` にも同じ close/purge 経路がある。

**必須修正:** 精算前に自前カーソル品の無損失退避先を保証し、close の前後にインベントリ・カーソル・地面 Item の個数を照合する。42 スロット全満杯＋自前カーソル品の death/leave/quit/shutdown テストを追加するまでは解消扱いにしない。

### R2-P0-03 郵便失敗時の安全保留が close/帰還で破られ、戦利品喪失と timeout 超過持出しの両方が起こり得る

- 抽出の crafting matrix で郵便失敗した場合（`RaidRunService.java:945-955`）、`retainedCursorOverflow` は立たず、`settleExtract()` が close する（640-644 行）。timeout の matrix 失敗時も同様（822-838 行）。タグ付き残留品は close 時にインベントリ／地面へ移動し、run 終了時の地面 purge で失われ得る。P0-03 の「失敗時は元スロットのタグ付き品を保持し、地面 drop・無断喪失をしない」に反する。
- カーソル郵便失敗時は close を省略する一方、そのまま `recordAndTeleportReturn()` と終端状態確定を行う（624-675、718-863 行）。run が IDLE になれば `RaidSessionGuardListener.isGuarded()` も外れるため、未正規化戦利品を通常世界へ持ち込める。timeout では選択外の個数まで残留し得るため、`floor(total*ratio)` 超過の持出しとなる。

**必須修正:** 全対象スロットの郵便結果を一つの精算トランザクションとして扱い、失敗品を close/drop/purge しない。失敗品を raid 外へ持ち出さない回復・再試行契約と、inventory+cursor+crafting+mailbox+ground の総量テストが必要である。

## R2-2. 新規 P1 / P2

新規 P1 はなし。P2 は次の 2 件。

### R2-P2-01 Round 1 の高リスク負の検証マトリクスが実装されていない（P2-05 継続）

新規単体テストは純 Java の生成・時計・分割・状態遷移が中心で、`RaidRunService` の実 Bukkit 精算を検査していない。live シナリオも基本抽出・RCON kill・timeout・通常の bag/auction のみであり、次が未検証である。

- terminal 後の再参加、全 42 スロット＋crafting＋cursor の混合、全クリック／ドラッグ／Creative／ホッパー／Item merge
- 通常品入り bag のカウント不変・Lock.OPEN=NONE、手持ち／インベントリ内 bag 開封、部分拾得・他人拾得
- Core 不在／失敗／結果不明時の郵便、extract と timeout/death/quit の同 tick 競合、強制停止・死亡画面切断・再ログイン
- 消滅／バインド自前品と raid loot の混合死亡、旧 DeathEscrow 非破壊

上記 R2-P0-01〜03 は、まさにこの未検証領域で残った不具合である。

### R2-P2-02 P2-07 の実装はあるが、`Chest.update()` 専用の false/正常単体テストがない（検証ギャップ）

`PaperRaidBlockApplier.java:45-55` は要求どおり `clear -> seeded loot table -> update` で、`update(true,false)==false` を例外化している。一方 `RaidBlockBatcherTest` が検査するのは抽象 `RaidBlockApplier.applyChest()` の false であり、Paper の実 `Chest.update()` false 経路ではない。設計 §7.2 が明示した専用正常／異常テストは未追加である。

## R2-3. Round 1 指摘の解消判定

| 指摘 | 判定 | 根拠・残件 |
|---|---|---|
| P0-01 | 解消（コード上） | chest open/click/drag、drop、ground spawn/pickup、container transfer、craft/prepare、全 GameMode break/place、entity storage をLOWEST/HIGHESTで遮断 |
| P0-02 | **未解消** | 42 スロット化と死亡時 keep-list clear は実装済みだが、自前 cursor の満杯処理が R2-P0-02。終端再参加も R2-P0-01 |
| P0-03 | **未解消** | run/participant FSM と安定した idempotency key はあるが、終端再参加と郵便失敗経路が R2-P0-01/03 |
| P0-04 | 解消（コード上） | PendingRecovery、quit、join、respawn、onDisable、再起動後 join の fail-closed 削除を実装。実再起動検証は P2-01 の未検証扱い |
| P0-05 | **未解消** | LOW death cancel により後続 curse/DeathKeep を skip できるが、自前 cursor の close/drop/purge が残る |
| P1-01 | 解消（コード上） | hand/inventory/command/open の四重防御、class-name holder、自前 bag のみ closeOpenView、softdepend を実装 |
| P1-02 | 解消（コード上） | 拾得 LOWEST で PDC 付与し、BagPickup HIGH より先に prototype 不一致を作る。通常 close のみ許容する境界も設計どおり |
| P1-03 | **未解消** | 新 generation・run queue 分離・busy 拒否はあるが、終端済み UUID の再参加を拒否していない |
| P1-04 | 解消（コード上） | nanoTime、即時 move/teleport/damage/world/death/quit/end/disable cancel、成功直前検査、BossBar/task 解放を実装 |
| P1-05 | 解消 | 2〜4F の primary/secondary、LOOT 保持、immutable point、成功世代座標、feet/head AIR とテストを実装 |
| P1-06 | 解消 | root-only namespace 正規化と厳格 allowlist、OP 先判定、名前空間付き raid 許可を実装・単体テスト済み |
| P1-07 | 解消 | 新規・既存双方で `configureWorld()`、NORMAL／各 GameRule／autoSave=false を毎回適用 |
| P1-08 | 解消（算術・clone 実装） | 一意 slot、個数 floor、partial Fisher-Yates、clone して amount 変更、ratio 検証。郵便例外経路は R2-P0-03 |
| P2-01 | 解消 | `fugu_raid:*` を単一定数化し、drop owner/run ID も固定 |
| P2-02 | 解消 | typed config、finite 検査、単調時計、残秒 ceil、個数ログを実装 |
| P2-03 | 解消（コード上） | death cancel で新規 escrow/lock を発生させない。旧 escrow の結合確認は P2-01 の未検証 |
| P2-04 | 解消 | 推奨範囲の交差なしで一方へ collapse、全 type を config 範囲へ収めるテストを実装 |
| P2-05 | **未解消** | R2-P2-01 の負の検証不足が残る |
| P2-06 | 解消（コード上） | owner+run ID、他人拾得拒否、残余 entity 印維持、run/map の Item purge を実装 |
| P2-07 | **部分解消** | 実装は解消、専用単体テストは R2-P2-02 のとおり不足 |

## R2-4. P2/P3 非劣化 10 項目

| # | 判定 | 確認結果 |
|---|---|---|
| 1 | PASS（静的） | worker は純データ配列と `Material` のみで、World/Block/Player/session/PDC を触らない |
| 2 | PASS（静的） | BuildHandle が synthesis/chunk/preload/batcher/task を所有。run task/progress も終了・disable で解放 |
| 3 | PASS（静的） | PLACING 前・各 batch tick の全員退避と残留時例外を維持 |
| 4 | PASS（静的） | join/test/rebuild の統合拒否を追加しつつ、PLACING の内部 teleport allow は狭いまま |
| 5 | PASS（コード＋生成テスト） | moduleRegions を除外した sparse clear と immutable dirty 置換を維持 |
| 6 | PASS（コード＋生成テスト） | 成功後 floorClearRegions、4→2F retired extract marker テスト、run/build ground Item purge を維持 |
| 7 | PASS | extract/map/session が成功世代の plan point と RaidCoordinates を共有 |
| 8 | **未完全** | update boolean は fail-closed、seeded 再初期化順も維持。ただし Paper 実 false/正常専用単体テストが不足（R2-P2-02） |
| 9 | PASS（静的） | 既存 status/map/metrics を保持し extracts/run/runId/remainingSec/participants を末尾追加、log token も固定 |
| 10 | **未実施** | P0=3 のため Step 2 の公式 Gradle test/build はゲートにより実施していない。live 回帰も未実施 |

## R2-5. 受入ゲート

- **P0=3 / P1=0 / P2=2 のため不合格。**
- 公式 Gradle テスト・JAR ビルド、検証サーバー `26.2` への JAR/config 反映、ライブテストは実行せず、ここで停止する。
- `TestPluginSupport` は JDK 25 の `sun.misc.Unsafe.allocateInstance` による初期化回避で、実行上の静的な当然障害は見当たらないが、実証はゲート後の公式 Gradle 実行に委ねる。
- 再監査時は少なくとも R2-P0-01〜03 の負のテスト追加と全 10 項目完了を必須とする。

---

# Round 3 再監査（最終・2026-11-29）

対象: 設計 v3 §4.7、`RaidRunSession` / `RaidMailboxFallback` / `RaidSettlementPlanner` / `RaidRunService` / `PaperRaidBlockApplier`、指定単体テスト、`raidmap-p4-loop.mjs`  
実施範囲: 静的独立監査のみ。ソースコード・テスト・設定は変更していない。  
結果: **P0 = 2 件 / P1 = 0 件 / P2 = 1 件。受入ゲート FAIL。P0 が残るため公式 Gradle テスト・ビルドおよび検証サーバー反映は実施しない。**

## R3-1. 新規 P0

### R3-P0-01 退避済みの自前品・時間切れ保持品がメモリ上だけで、再起動を挟む切断で確定喪失する

- `RaidRunService.java:52-64, 73-75` の `PendingRecovery` / `pendingRecoveries` は `ItemStack` を保持するだけのインメモリ record / map であり、永続化も別サービスへの確定委譲もない。
- quit は `applyStripPlan()` で自前カーソル・クラフト欄をクリアした後（493-514 行）、Core 失敗分をこの map にだけ保存する。timeout も保持分カーソル・クラフト欄をクリアし（868-878 行）、郵便失敗分を同じ map にだけ保存する。
- `shutdown()`（580-645 行）は active participant の処理だけで、既存 `PendingRecovery` を保存・配送せずに終了する。新プロセスでは map が空になり、次回 join の `onPlayerJoin()`（535-578 行）にも復旧対象が残らない。
- したがって「満杯＋自前カーソル品で raid から quit → サーバー再起動 → 再ログイン」で自前品が消失する。「timeout の保持抽選・郵便失敗 → quit/再起動 → 再ログイン」でも承認済み保持品が消失し、自前品無喪失および時間切れ郵便失敗時の喪失ゼロを満たさない。同一 JVM 内の再接続だけを回復可能とする実装では、R2-P0-02/03 を完全には解消できない。

**必須修正:** 一時領域から抜き出した全アイテムと安定した郵便キーを永続化／Core 等の永続領域へ委譲し、quit・通常再起動・強制停止後の join で自前品と承認済み保持品をちょうど 1 回回復する実テストを追加する。`PendingRecovery` をメモリ限定にする設計なら、少なくとも元の自前品／保持品を撤去しない形へ戻す必要がある。

### R3-P0-02 郵便の結果不明を失敗扱いした後、インベントリへ先に戻すため戦利品を複製し得る

- `RaidMailboxFallback.java:76-96` は例外を一律 `false` にする。Core 側で commit 済みの例外（結果不明）と未 commit の失敗を区別せず、状態照合も行わない。
- timeout では false を受けて保持品を `pendingMailboxRetries` へ積み（`RaidSettlementPlanner.java:484-503`）、実スロットをクリアする。回復時の `RaidRunService.java:1251-1274` は **同じ冪等キーで先に郵便結果を確定させるのではなく、まず `player.getInventory().addItem()` で全量を戻し**、余った分だけ郵便再試行する。
- 最初の呼出しが実は commit 済みだった場合、既に mailbox へある保持品がインベントリにも戻り複製される。さらに一部だけ入った後の再試行では amount が変わり、同じ key に別 payload を送って `IDEMPOTENCY_CONFLICT` となりうる。自前品の quit 回復も同じ順序で結果不明を処理するため、同種の二重返却経路がある。

**必須修正:** 回復時は同一 key・同一 payload の grant 照合を addItem より先に行い、既付与ならインベントリへ戻さず未付与の場合だけ戻す。commit 済み例外と未 commit 失敗の両方について、storage+cursor+crafing+mailbox+ground の個数保存と未正規化品ゼロを実証する。

## R3-2. 新規 P1 / P2

新規 P1 はなし。P2 は次の継続検証ギャップ 1 件。

### R3-P2-01 R2-P2-01 は純 Java テスト中心から脱しておらず、実精算・実ライブの負の検証がまだない

- 追加された `RaidSettlementPlannerTest` はカーソル／クラフト欄を含む個数保存を検査するが、`RaidRunService` の Bukkit 適用、`PendingRecovery`、実 Core 郵便を通さない。`RaidRunSessionTest` は終端状態ごとの `addParticipant` 拒否を検査するが、実 `/raid join` の負の検証ではない。
- `RaidMailboxFallbackTest` は null/早期 return のみであり、成功・失敗・結果不明・既付与重複・実 idempotency key を検査しない。コメントに「live raid scenario で key を検証」とあるが、`raidmap-p4-loop.mjs` には mailbox 溢れや key の確認工程がない。
- live シナリオも基本抽出・死亡・timeout の成功路で、終端後再参加、満杯＋カーソル／クラフト欄、Core 不在／失敗／結果不明、切断・再起動回復を扱っていない。R2-P2-01 で指摘された高リスク領域は未解消である。

## R3-3. Round 2 指摘の解消判定

| 指摘 | 判定 | 根拠・残件 |
|---|---|---|
| R2-P0-01 | 解消（コード上） | `containsKey` による全状態の再登録拒否、`hasParticipated`、service の二重検査と全終端状態の session 単体テストを確認。実 join/live の負の検証は R3-P2-01 |
| R2-P0-02 | **未解消** | 一時領域の clear → 郵便／退避は実装されたが、退避物の再起動非永続性が R3-P0-01 |
| R2-P0-03 | **未解消** | 通常 false の extract rollback と timeout queue はあるが、結果不明の二重付与が R3-P0-02、再起動喪失が R3-P0-01 |
| R2-P2-01 | **未解消** | 純 Java 追加テストはあるが、実精算・実 Core・切断再起動・live 負の検証が不足（R3-P2-01） |
| R2-P2-02 | 解消 | 実 `PaperRaidBlockApplier.applyChest` の `clear -> setLootTable -> update(true,false)` 正常順、`update=false` 例外、`chestsPlaced=0`・非完了を直接テスト |

## R3-4. 受入ゲート

- **P0=2 / P1=0 / P2=1 のため不合格。** 指定の Step 2 は全てスキップした。
- 公式 Gradle 単体テスト・JAR ビルド、検証サーバー `26.2` への JAR/config 反映、ライブテストは実行していない。
- 再監査では R3-P0-01/02 の実回復経路と実 Bukkit/Core 検証を必須とする。既存 P2/P3 非劣化項目のうち専用 chest テストは解消、公式 Gradle 実行項目はゲートにより未実施、その他のコード上の境界は変更なし。

---

# Round 4 再監査（最終・2026-11-29）

対象: 設計 v4 §4.8、`RaidMailboxFallback` / `RaidRecoveryStore` / `RaidRecoveryReconciler` / `RaidRunService`、`RaidMailboxFallbackTest` / `RaidRecoveryStoreTest` / `RaidRecoveryReconcilerTest`  
実施範囲: 静的独立監査のみ。ソースコード・テスト・設定は変更していない。  
結果: **P0 = 2 件 / P1 = 1 件 / P2 = 1 件。受入ゲート FAIL。P0/P1 が残るため公式 Gradle テスト・ビルドおよび検証サーバー反映は実施しない。**

## R4-1. Round 3 指摘の解消判定

| 指摘 | 判定 | 根拠・残件 |
|---|---|---|
| R3-P0-01 | **未解消** | `pending-recoveries.yml` の原子 move、constructor load、精算前 Write-Ahead 呼出し、`shutdown()` 最終保存は追加された。しかし永続化失敗を握り潰して元アイテムを消す R4-P0-01 と、回復後の状態確定が crash-atomic でない R4-P0-02 がある。通常の save→new store load はテストされているが、書込／強制停止境界は未検証。 |
| R3-P0-02 | **コード上の指定要件は解消、回復全体は未解消** | `DeliveryOutcome` 4 値、`COMMIT_UNKNOWN`→`OUTCOME_UNKNOWN`、同一 key/payload の郵便再照合を `addItem()` より先へ移動、unknown 時の `addItem()` 禁止、部分収納の `:rem<n>` 採番を確認。一方、実 Bukkit adapter と永続状態の確定に R4-P0-02 / R4-P1-01 が残る。 |
| R3-P2-01 | **未解消** | 追加テストは増えたが、依然として pure Java の正常系中心で、実 `RaidRunService` の Bukkit 適用・保存失敗・addItem と保存の間の crash・deserialize 失敗を検査していない（R4-P2-01）。 |

なお、`RaidMailboxFallbackTest` は key format、4 値、null/例外の unknown 化、同一 key/payload replay を確認し、`RaidRecoveryReconcilerTest` は replay 優先、unknown 保留、explicit rejection 後の格納、`:rem1`→`:rem2`、store restart の理想経路を検査している。設計 §4.8 の主要分岐に対するテスト追加自体は確認できたが、以下の故障経路を合格とはみなさない。

## R4-2. 新規 P0

### R4-P0-01 Write-Ahead 保存の I/O 失敗を成功扱いし、アイテムを消去する

- `RaidRecoveryStore.save()`（173〜225 行）は一時ファイル write または move の `IOException` をログ出力するだけで、戻り値も例外も呼出側へ返さない。空 map の保存でも `deleteIfExists(storeFile)` の失敗を同様に握り潰す。
- `RaidRunService.persistRecoveries()`（1318〜1320 行）は成否を検査しない。leave/death/quit/extract/timeout/shutdown の各呼出側は、`mergeAndPersistPendingRecovery()` の復帰後に必ず `applyStripPlan()` / `applySlotMutations()` / `applyTransientMovesToStorage()` を実行し、カーソル・クラフト欄を null 化して close する（例: quit は 541〜544 行、timeout は 962〜967 行）。
- したがってディスク full、permission、atomic/non-atomic move の失敗時に、旧YAMLには回復物が無い（または更新されていない）まま唯一の実物だけが消える。Write-Ahead の必要条件「永続化成功を確認してから元を抜く」が成立せず、R3-P0-01 の自前品・承認済み保持品の確定喪失が残る。
- 逆に `load()`（82〜170 行）も YAML 破損／読取失敗時に空 map を返すので、起動時の故障を「回復対象なし」と区別できず、後続の空保存で最後の復旧手掛かりを消し得る。

**必須修正:** store の保存・削除を fail-closed にし、原子置換の成功を確認するまで一時領域・元スロットを一切変更しない。読取／構文／検証失敗は空データとして受理せず、原本を保全した quarantine/read-only 回復とする。write/move/delete 失敗、破損 load、保存後 load の故障注入テストを追加する。

### R4-P0-02 `addItem()`／drop の後でしか回復済み状態を永続化せず、再起動で同じ品を再付与する

- `reconcilePendingRecovery()`（1354〜1381 行）は `RaidRecoveryReconciler` 内で `tryPutStoredItem()`（1384〜1410 行）による `player.getInventory().addItem(stack)`、または `dropStoredItemInOverworld()`（1413〜1429 行）を先に実行する。その全副作用の完了後に初めて `pendingRecoveries` から除去し、`persistRecoveries()` を呼ぶ。
- 強制停止が `addItem()` 成功後かつ pending 保存前に入ると、YAML には同じ item/key/count が残る。次回起動でも Core unavailable なら `outcomeUnknown=false` の自前品は replay 後に再び `addItem()` され、前回格納分と複製される。最終保存自体が失敗した場合も、メモリ上は削除済みでも古い YAML が次回 load されて同じ経路を踏む。
- 部分収納でも同じ境界があり、ファイルには部分前の全量が残る。`:rem<n>` は「部分後のremainderを正常保存できた場合」にしか別 payload 衝突を防げず、副作用と永続状態の crash gap を解決しない。R3-P0-01/02 の「ちょうど 1 回回復」「storage+mailbox の個数保存」を満たさない。

**必須修正:** 回復副作用と回復状態の確定を crash-safe な状態遷移／トランザクションとして設計し、各 crash 点で inventory+ground+mailbox+pending YAML の個数保存を証明する。少なくとも full add、partial add、drop の各直後・pending 削除前・最終 save 失敗から再起動する実テストを追加する。

## R4-3. 新規 P1

### R4-P1-01 復旧アイテムの deserialize 失敗を「全量返却成功」扱いして queue から消す

- `deserializeCleanItem()`（1431〜1448 行）は Base64／ItemStack decode に失敗した場合 null を返す。
- `tryPutStoredItem()`（1384〜1388 行）は null を `new PutResult(true, null)` へ変換するため、reconciler は `addedToInventory` として queue から除去する。`dropStoredItemInOverworld()`（1422〜1425 行）も null を true（drop 成功）として扱う。
- YAML の必須文字列チェックを通ったが deserialize できない item は、インベントリ・足元・郵便のどこへも行かずに復旧対象から消える。破損 data を無断喪失せず、元YAMLと対象 item を保持して明示的に隔離する必要がある。

## R4-4. 新規 P2

### R4-P2-01 追加テストは理想経路の純 Java 検証に限定され、故障境界の非増殖／無喪失を証明していない（R3-P2-01 継続）

- `RaidRecoveryStoreTest` は正常 save→new instance load のみで、write/move/delete/load 失敗がない。
- `RaidRecoveryReconcilerTest.restartCycleRecoversSelfAndTimeoutItemsExactlyOnce` は、RecordingPut の正常完了と空 map 保存成功を前提とし、`RaidRunService`、実 `ItemStack`、Bukkit inventory、保存失敗、crash 境界を通さない。
- COMMIT_UNKNOWN の CoreBridge 直接分岐、実 `deliverAndCaptureOutcome`→Write-Ahead→slot clear、unknown→restart、deserialize 失敗も未検証である。今回残った P0/P1 はこの未検証領域に対応するため、成功系テストの追加だけでは R3-P2-01 を解消としない。

## R4-5. 受入ゲート

- **P0=2 / P1=1 / P2=1 のため不合格。**
- 公式 Gradle 単体テスト・JAR ビルド、検証サーバー `26.2` への JAR/config 反映、ライブテストは実行せず、ここで停止する。
- 次回は R4-P0-01/02 と R4-P1-01 の故障注入を含む実回復経路テストを追加し、既存 P2/P3 境界を維持した上で再監査する。

---

# Round 5 再監査（最終・2026-11-29）

対象: 設計 v5 §4.9、`RaidRecoveryStore` / `RaidRecoveryReconciler` / `RaidLootTag` / `RaidRunService` / `RaidWorldService` / `RaidMailboxFallback`、`RaidRecoveryStoreTest` / `RaidRecoveryReconcilerTest` / `RaidMailboxFallbackTest` / `RecoveryFileOps`  
実施範囲: 静的独立監査のみ。ソースコード・テスト・設定は変更していない。  
結果: **P0 = 1 件 / P1 = 0 件 / P2 = 1 件。受入ゲート FAIL。P0 が残るため公式 Gradle テスト・ビルドおよび検証サーバー反映は実施しない。**

## R5-1. Round 4 指摘の解消判定

| 指摘 | 判定 | 根拠・残件 |
|---|---|---|
| R4-P0-01 | 解消（コード上） | `save()` が `boolean` を返し、write/move/delete 失敗を `false` 化。破損 load は `.corrupt-<epochMs>` へ退避し、退避失敗時は `readOnlyDegraded` で save/delete を拒否する。`RaidRunService` は Write-Ahead 失敗時に未永続 transient slot を保持して close を抑制し、抽出は ACTIVE へ即 rollback する。write/move/delete と quarantine の故障注入テストを確認。 |
| R4-P0-02 | **未解消** | 地面 drop 廃止、PDC 台帳の replay/inventoryPut より先の照会、`player.saveData()` の同期 flush、全量・部分・no-space・最終 YAML 保存失敗の純 Java テストは追加された。しかし flush 失敗直後の未保存 PDC を成功済み台帳として再利用する R5-P0-01 が残る。 |
| R4-P1-01 | 解消 | `PutStatus.CORRUPT_PAYLOAD` を追加し、実 adapter の deserialize 失敗を `PutResult.corrupt()` へ変換、reconciler は key/payload/count を保持して SEVERE ログを出す。flush や queue 削除を行わない単体テストを確認。 |
| R4-P2-01 | **未解消** | 故障注入は増えたが、実 `RaidRunService` の Write-Ahead 失敗・実 Bukkit PDC/playerdata・部分収納時の flush 失敗・同一 Player での再 reconcile は未検証。R5-P0-01 は理想 restart モデルだけでは検出できない（R5-P2-01）。 |

## R5-2. 新規 P0

### R5-P0-01 `saveData()` 失敗後もメモリ上の PDC 台帳が残り、次回 reconcile が未保存品を「回復済み」として pending YAML から消す

- `RaidRecoveryReconciler.java:215-225, 227-255` は、全量・部分収納とも `inventoryPut` 後に **先へ** `claimLedger.recordClaimed()` を実行し、その後 `stateFlusher.flush()` を呼ぶ。flush が `false` でも remaining に元 item を戻すだけで、書き込んだ PDC は元へ戻していない。
- 実 adapter の `RaidRunService.java:1508-1535` は、この record を直接 `RaidLootTag.recordClaimedRecoveryAmount(player, ...)` へ反映する。したがって `player.saveData()` が失敗しても、**ディスクへ保存されていない claimedAmount が同じオンライン Player のメモリ PDC には残る**。
- 次に同一 Player を reconcile すると、`RaidRecoveryReconciler.java:142-149` の `priorClaimed >= item.count()` が真となり、mail replay・inventoryPut・**saveData の再試行**を全て skip して回復済みを返す。`RaidRunService.java:1569-1590` はそれを受けて pending recovery を削除し、YAML の空保存／削除を行い得る。
- 再 reconcile は `handlePlayerRespawn()` の `scheduleOverworldReconcile()` など現行コードから到達できる。最初の playerdata flush だけ失敗し、後の YAML 削除は成功した場合、その後のクラッシュで「インベントリにも PDC にも保存されていない・アイテムの最後の複製である pending YAML には無い」状態となり、自前品／承認済み保持品を確定喪失する。部分収納も同じ事前 record 経路のため同種の喪失・個数不整合があり得る。

`crashPoint1FlushFailureRetainsQueueAndRecoversExactlyOnce` は、flush 失敗直後にメモリ inventory と ledger を両方破棄して新しい Ledger で restart するため、この「クラッシュせず同じ Player の未保存 PDC を残したまま二度目を実行する」境界を通らない。flush 失敗時に残った PDC を無条件に commit 済みとみなす限り、R4-P0-02 の全クラッシュ点での無喪失は成立しない。

**必須修正:** flush 失敗した claim を成功済み台帳として再利用しないこと（例: flush 失敗時に PDC を直前状態へ戻す、または priorClaimed があっても queue 完了前に必ず playerdata 保存を再確認し、失敗時は pending を保持する）。全量・部分の両方で、flush=false → **同一 Player／同一 PDC のまま再 reconcile** → YAML 保存成功 → 未保存 playerdata を破棄した crash restart を追加し、失敗した saveData が再試行され、inventory+mailbox+pendingYAML の個数が保存されることを検証する。

## R5-3. 新規 P1 / P2

新規 P1 はなし。P2 は継続検証ギャップ 1 件。

### R5-P2-01 実回復境界の故障注入が純 Java の単発／理想 restart モデルに留まる（R4-P2-01 継続）

- `RecoveryFileOps` と store テストは write/move/delete/quarantine を検査するが、`readString` の I/O 失敗注入はない。また `RaidRunService` の Write-Ahead false 時に、実スロット非クリア・close 抑制・抽出 rollback を検査するテストはない。
- PDC 台帳の実 `RaidLootTag` 読み書きと `player.saveData()` adapter を通す検証がなく、テスト用 Ledger は実装と異なり `merge` する。flush 失敗は全量 ADDED_ALL の 1 経路で、部分収納の flush 失敗や、同一 Player での二回目、Core offline→復帰の組合せを網羅していない。
- 今回の P0 はこの未検証領域に対応するため、追加テスト数だけをもって R3/R4 の高リスク検証ギャップは解消としない。

## R5-4. その他の確認と受入ゲート

- `RaidRecoveryReconciler` 内に地面 drop はなく、`fugu_raid` ソース全体にも `dropItemNaturally` / `dropStoredItemInOverworld` の残存がないことを確認した。
- `priorClaimed` は replay と inventoryPut より先であり、PDC key は `fugu_raid:claimed_recovery_keys`、`player.saveData()` の同期呼出しも確認できた。
- `RaidWorldService` の既存 P2/P3 境界に今回対象箇所の変更による新規 P0/P1 は認めなかった。
- **P0=1 / P1=0 / P2=1 のため不合格。** 指定の Step 2（公式 Gradle test/JAR build、検証サーバー `26.2` への JAR/config 反映、ライブテスト）は全てスキップする。

---

# Round 6 再監査（最終・2026-11-29）

対象: `RaidRecoveryReconciler` / `RaidRecoveryReconcilerTest` / `RaidRecoveryStoreTest` / `RecoveryFileOps`。実 adapter・store の契約照合のため `RaidRunService` / `RaidLootTag` / `RaidRecoveryStore` も読み取り専用で参照。  
実施範囲: 静的独立監査のみ。ソースコード・テスト・設定は変更していない。  
結果: **P0 = 0 件 / P1 = 0 件 / P2 = 1 件。P0/P1 受入ゲート PASS。公式 Gradle テスト・ビルドおよび検証サーバー反映へ進む。**

## R6-1. R5-P0-01 の解消判定

| 必須修正・確認項目 | 判定 | 根拠 |
|---|---|---|
| `priorClaimed >= item.count()` の全量除去前に保存を再確認 | 解消 | `RaidRecoveryReconciler.java:145-152` が queue 除去前に必ず `stateFlusher.flush()` を実行する。mail replay・inventoryPut は従来どおり実行しない。 |
| 全量 flush 失敗時に元 item を保持 | 解消 | 同 `147-150` で `remaining.add(item)` して継続し、次回も同じ key/payload/count を再照合する。 |
| 部分 `:rem<n>` 置換の確定前に保存を再確認 | 解消 | 同 `154-175` で remainder の B64 を作成した後、`:rem<n>` 採番・queue 置換より先に `stateFlusher.flush()` を実行する。 |
| 部分 flush 失敗時に元 item を保持 | 解消 | 同 `161-164` で元の key・全量 count・元 `remSeq` の item を保持し、縮小済み remainder へ置き換えない。 |
| 同一 Player の連続 reconcile（全量／部分） | 解消（純 Java 境界） | `fullClaimFlushFailureRetriesFlushOnSamePdcThenRecoversOnceAfterCrash` は flush=false の同じ ledger を使って Core unavailable／復帰の双方を再試行し、元 5 個保持・flush 再実行・未保存 playerdata 破棄後の 5 個復旧を検証。`partialClaimFlushFailureKeepsOriginalTenThenRecoversAllAfterCrash` は元 10 個保持・未保存 6 個を成功扱いしないこと・再起動後の 10 個復旧を検証。成功側も `fullClaimFlushSuccessOnSecondReconcileRemovesQueueWithoutReplayOrPut` / `partialClaimFlushSuccessMintsRem1ThenRecoversRemainingFour` で個数保存を確認。 |
| テスト用 `ClaimLedger` が実装どおり置換する | 解消 | `RaidRecoveryReconcilerTest.java:61-67` は `claimed.put(key, addedAmount)` で置換し、加算しない。実 `RaidLootTag.recordClaimedRecoveryAmount` も remove 後 put の置換であり一致する。 |
| `readString` I/O 故障注入 | 解消 | `RecoveryFileOps.java:53-59` に `failRead` を追加。`RaidRecoveryStoreTest.java:267-310` が read 失敗後の quarantine 成功時の原本保全、quarantine 失敗時の degraded／全 save 拒否・原本非変更を検証する。 |

これにより、flush 失敗直後に残ったメモリ PDC を次回の無条件な回復済み証拠には使わず、queue 完了前に `player.saveData()` を再確認する。flush 失敗が続く間は pending YAML の最後の複製を除去しないため、R5-P0-01 の自前品／承認済み保持品の確定喪失経路はコード上および指定された連続 reconcile モデル上で解消した。

## R6-2. 新規 P0 / P1

**新規 P0 = 0 件、新規 P1 = 0 件。** 対象 4 ファイルの差分範囲と、実 adapter の claimedAmount 置換・`saveData()` 例外の false 化・reconcile 結果の pending 保存契約を照合しても、R5-P0-01 の修正による新たな無喪失／非増殖の破壊、破損 payload の queue 除去、または flush 省略は認めなかった。

## R6-3. P2（継続する検証ギャップ）

### R6-P2-01 実 Bukkit／実 `RaidRunService` を通す故障注入は未追加（R5-P2-01 の縮小継続）

`readString` 故障、テスト用 Ledger の置換、全量・部分・同一 Player 連続 reconcile、Core unavailable／復帰を含む純 Java テスト上の欠落は解消した。一方、実 `RaidLootTag` の PDC 文字列と実 `Player.saveData()`、実 `RaidRunService` の Write-Ahead false 時のスロット非クリア・close 抑制・抽出 rollback を直接通すテストは今回対象にもなく、実 Bukkit 結合面の故障注入は別途残る。P0 の純 Java 再現境界は検証されたため本件は P2 とし、ビルド／配置ゲートは遮断しない。

## R6-4. 受入ゲート

- **P0=0 / P1=0 / P2=1 のため Step 2 の公式 Gradle test/JAR build と検証サーバー `26.2` への反映を実施する。**
- テスト結果 XML の総件数・失敗／エラー／スキップ、JAR の SHA-256、config 反映は実行後に確認する。
- ライブテスト実行は今回の担当範囲外とし、指揮官による 2 回連続実行へ委ねる。本番・秘密・プレイヤーデータ・`bags.yml`・デザイン領域には触れない。

---

# Round 6 追補（実機発見: 再生成時コンテナドロップ防止・2026-11-29）

対象: `PaperRaidBlockApplier` / `RaidWorldService` / `PaperRaidBlockApplierTest`。実機 `raidmap-p4-loop` で開封済み旧チェストの `setType(AIR,false)` が Paper 26.2 の `Containers.dropContentsOnDestroy` により中身を床へ落とす挙動を確認した差分。  
実施範囲: 対象差分の静的独立監査。ソースコード・テストは変更していない。  
結果: **新規 P0 = 0 件 / 新規 P1 = 0 件 / P2 = 1 件（R6-P2-01 継続）。P0/P1 ゲート PASS。**

- `applyBlock()` は既存材質を確認し、同一なら何もせず、対象コンテナだけ `getState(false)` の live inventory を `clear()` してから `setType(material,false)` へ進む。非コンテナでは `getState` を呼ばない。
- `applyChest()` も既存が別コンテナの場合は同じ事前 clear を通り、従来の `setType -> clear -> seeded loot table -> update` と update=false の fail-closed を維持する。
- `onBatchCompleted()` は全ブロック・チェスト処理後、`READY` 遷移より先に残存 Item entity を除去するため、仮に配置中のドロップがあっても完了後のレイドへ残らない。配置開始前の既存 purge も維持される。
- `PaperRaidBlockApplierTest` は既存 CHEST の `getState(false) -> getBlockInventory -> clear -> setType(AIR,false)` の厳密順、非コンテナの `getState` 非呼出を直接検査する。新たな P0/P1 の回帰は認めなかった。
- 引き続き実 Bukkit／実 `RaidRunService` の故障注入不足（R6-P2-01）は P2 として残す。公式 Gradle の全件結果と検証サーバー JAR 反映は別途確認し、ライブテストは指揮官へ委ねる。

# B-130 P5 独立設計パトロール — Round 1（実装前）

実施: 2026-11-30  
対象: `B-130-P5-DESIGN.md`、指定された既存 `fugu-raid` 6 Java ファイル、および実装直結カタログ `B-130-P5-CATALOG.md`  
範囲: **設計監査のみ**。本番、playit、秘密情報、DB、`bags.yml`、`docs/design/`、他 plugin、既存コードには未接触。Paper 実サーバーでの実行・目視は未実施。  
判定: **P0=6 / P1=10 / P2=7（計 23・全 OPEN）**。実装前レビューであるため現時点の P0/P1=0 合格とはしない。下記修正を設計へ反映し、実装後 Round 2 で再監査する。

## 1. 既存コードで確認した安全境界と変更点

| 現行事実 | P5 で守るべき境界 |
|---|---|
| `RaidLayoutGenerator`: floor 0 入口、最終 floor 右下出口、`secFloor=max(0,floorCount-2)` に第二出口。room size は 8..25、廊下は 3×3、全域 spanning tree＋loop | 入口・出口・第二出口・elevator の cell 選定を変えない。theme と内装だけを差し替え、2 抽出点を削らない |
| `RaidCoordinates`: detector は slot 中心 `S/2`、`floorY+1`。floor は X 方向に分離 | 部屋中心を独自に再計算して検出器をずらさない。すべて slot 中心 M を共通利用 |
| `RaidModuleSynthesizer`: cell ごとに `S*S*(height+2)` の単独グリッド、stable future list 順 merge、stub 幅 5 | BlockData/内装を同一グリッドの Material/spec として入れ、追加の重複 edit を出さない。worker 1/4 の決定論を維持 |
| `PaperRaidBlockApplier`: 現在は Material 一致だけで skip、LootTables.SIMPLE_DUNGEON、container clear は CHEST/TRAPPED/BARREL/HOPPER/DISPENSER/DROPPER | BlockData 比較、専用 tier chest、装飾 block の中身完全除去を追加するまで P5 の内装を有効化しない |
| `RaidSessionGuardListener`: active participant/world 中の操作制限、通常 CHEST だけを loot 許可。block 破壊設置と非プレイヤー pickup は阻止 | 通常 CHEST のみ許可を保ちつつ、新内装の右クリック・ホッパー・entity/projectile を塞ぐ。player 自前 self-drop の保護を弱めない |
| `RaidLootTag`: mark は 2 key、clear は remove 後に同じ meta を set。self-drop owner/run と recovery ledger を保持 | 戦利品の完全 vanilla 化と、自前装備・他 PDC を消さない処理を分離する。recovery ledger を変更しない |

**API 解釈の確定**: Worker の「純 Java」は、設計書が明示する `org.bukkit.Material` enum と Java 文字列だけを許す意味とする。`Bukkit.createBlockData`、`World`、`Block`、`BlockData`、entity、scheduler、plugin config を worker から参照しない。新しい Pure-Java test で Bukkit server bootstrap を要求してはいけない。

---

## 2. P0 — 実装前に必ず解消（6 件）

### P0-01 `RaidLootTag.clear()` の現行処理だけでは vanilla 類似性を保証できない

- 根拠: `RaidLootTag.java:80-97` は PDC 2 key を remove した meta を再設定するだけで、`stack.setItemMeta(null)` 等の正規化がない。
- 危険: 空 PDC／CraftMetaItem インスタンス／実装依存の残存タグにより、`stack.isSimilar(new ItemStack(material))` が false となり得る。設計どおり名前・Lore なしでも `/shop sell`・trader・Bags の vanilla 照合から外れる。
- 必須修正:
  1. **P5 生成戦利品専用**の `clearToVanilla` 経路を用意し、2 key remove 後に `setItemMeta(null)` 相当で完全初期化する。P5 table は全て clean vanilla なので失う正当な meta はない。
  2. 既存の一般 `clear` は、表示名・Lore・エンチャント・耐久・他 PDC を勝手に消さない。player self-drop / 外部由来 item へ無条件の vanilla 化を適用しない。
  3. 実装フォークを隠さず、4 tier 全 Material・複数 amount で `hasItemMeta()` と PDC だけを見るのではなく、**最終的に** `isSimilar(new ItemStack(type))==true` を検証。
- 受入: 抽出と時間切れ持帰りの両方で即 `/shop sell` が成功し、トレーダー／FuguBags でも判定一致。非戦利品のカスタム装備 meta は保存。

### P0-02 装飾 block を使う格納・取出し・タグ回避が網羅されていない

- 根拠: `RaidSessionGuardListener.java:551-577` の遮断は外部 storage と一部加工台中心。設計で追加予定の `CHISELED_BOOKSHELF/LECTERN/CAULDRON/FLOWER_POT/JUKEBOX/CAMPFIRE/COMPOSTER/CANDLE` 等は見落とせない。
- 危険: 右クリック・main/offhand・direct insertion・燃焼・釣瓶取り・本取り出し等で untagged item を隠し、再 build の clear 後や別経路から外部へ出す。`InventoryOpen` 遮断だけでは non-GUI interaction が残る。
- 必須修正:
  - `PlayerInteractEvent(LOWEST)` で通常 `CHEST` 以外の下記は `useInteractedBlock=DENY` 等で先に遮断: BARREL、FURNACE/BLAST_FURNACE/SMOKER、BREWING_STAND、CHISELED_BOOKSHELF、DECORATED_POT、LECTERN、CAULDRON 系、COMPOSTER、FLOWER_POT（POTTED_* を含む）、JUKEBOX、CAMPFIRE/SOUL_CAMPFIRE、CANDLE 系、HOPPER、DISPENSER、DROPPER、CRAFTER、BED 系、RESPAWN_ANCHOR、ANVIL 系。
  - 物理 interaction、InventoryMoveItem、InventoryPickupItem、entity holder、projectile の activate も world/region guard で止める。offhand も event 単一処理で同じ結果にする。
  - カタログは格納可能 block を BOOKSHELF 等で代替して圧倒的に減らしたが、BARREL/FURNACE/SMOKER を残したため本件は必須。単にメッセージを出すだけでは不十分。
- 受入: 全対象で main hand/offhand 右クリック、燃料/材料 insert、本/皿/pot item の insert+extract 試行後、アイテム数の収支がゼロ。通常 raid CHEST のみ利用可能。

### P0-03 現行の container 事前 clear が不足し、再 build で物品流出／床ドロップ化する

- 根拠: `PaperRaidBlockApplier.java:32-51` は Container の一部だけ。FURNACE/BLAST_FURNACE/SMOKER、BREWING_STAND など P5 事前設計の対象が現行 Material switch に無い。CHISELED_BOOKSHELF/LECTERN/JUKEBOX/CAMPFIRE/DECORATED_POT は `Container` 以外の API を持ち得る。
- 危険: `setType` による消去前の spill、`BlockState` への clear が live world に反映されない、loot table による再生成。build 時に地面 item が出て `onItemSpawn` のタグ経路へ混入する。
- 必須修正:
  1. Paper 26.2 実 API で全中身持ち block を網羅し、`clear → setLootTable(null) → state.update(true,false)` をそれぞれ適用。Container だけを想定しない。
  2. 実際の Material/BlockData 変更前にのみ clear し、update 失敗は build abort。未変更 CHEST を applyBlock 段階で不用意に空にし、`applyChest` 二重生成しない。
  3. 装飾は初期状態で空／fuel 0／loot table null。build 前と終了時に item entity を走査し、**自分の raid item だけ**を除去。self-drop 回復は P0-05 に従う。
- 受入: 各対象ブロックへ敵対的に物品を入れた再 build fixture で、地上 Item・inventory・loot table が全て 0。それでも self-drop は残る／回復される。

### P0-04 不正 BlockData の黙った fallback と、parse 後の part-realized world を禁止する

- 根拠: 現行 applier は BlockData を持たず、P5 の cache/parse は未実装。設計には invalid spec 時の挙動が明記されていない。
- 危険: `Bukkit.createBlockData(spec)` の例外を握りつぶして Material-only で置くと、鉄格子封鎖・階段・向き・ランタン支え等が欠ける。batch 途中失敗だと溶岩封鎖やドアだけ未完の world が残る。
- 必須修正:
  1. build 反映前に main thread で **全一意 spec を preflight**。`spec==null` は `Bukkit.createBlockData(material)`、non-null は namespace 込み spec を parse。
  2. parse 失敗・`target.getMaterial()!=edit.material()`・unsupported Material は `IllegalArgumentException/IllegalStateException` で fail closed。Material-only fallback 禁止。
  3. preflight 全通過後だけ batch apply を開始。apply 中の想定外失敗は run/build を失敗扱いにし、world 復旧・旧 region clear の既存安全手段を使って READY にしない。
- 受入: 不正 property、存在しない block、Material/spec 不一致がいずれも **最初の world 変更前**に中止され、既存正常 build を誤って半分残さない。

### P0-05 Cleanup の対象誤認は「他 plugin の entity 削除」と「自前装備の永久損失」を招く

- 根拠: 設計の `purgeRaidMobs(World): fugu_raid 内の全非プレイヤー敵対モブ完全除去` は、本来の所有 run tag より広い。別途 P4 は self-drop owner/run による自前装備保護を持つ。
- 危険: world 全体の敵対 Mob、他 plugin の entity、player の死亡 drop を一括削除。逆に所有 Mob を限定しすぎると残骸が残る。
- 必須修正:
  1. Mob の正規所有識別は `fugu_raid_mob` tag＋PDC runId/archetype。world `CUSTOM` という理由だけ、敵対というだけでは他所有 entity を消さない。専用 instance world でも非干渉を優先。
  2. 終了順を `new drop 停止 → self-drop/recovery 精算 → 自分の raid Mob 除去 → 自分の raid item/projectile/経験値除去` に固定。owner/run 一致 self-drop は回復完了まで清掃しない。
  3. runId 不明な古い raid Mob は drop を出さずに除去。現行・過去 run の raid loot が新 run で再抽選／再利用される抜け道も塞ぐ。
- 受入: sentinel の他 plugin Mob・防具立ては生存し、owned Mob/投射物は 0。死亡・時間切れ・切断それぞれで自前装備が 100% 戻る。

### P0-06 アクティブ run の無い item/drop に `orphan` タグを付けて持ち出し可能にしてはならない

- 根拠: `RaidSessionGuardListener.onItemSpawn/onEntityPickupItem` は `activeRunId()` を取得し、`RaidLootTag.mark` は null/blank を `orphan` に変換する。P5 の `/raid test`、mob drop、build 中 item が新たな入口になる。
- 危険: 非 active／test／終了直後の item が run 分離外で生成され、後工程で一般戦利品と混ざる。旧 runId の drop を新 run の価値として扱う事故も起きる。
- 必須修正:
  - `isRunActive && activeRunId 非空` の時だけ新規戦利品に mark。active でない test/build/終了処理では drop そのものを出さないか回収する。null を戦利品 runId に昇格しない。
  - Mob 死亡は Mob PDC runId==active runId、Chest loot は active participant＋run 内 chest、地面 item は現行 run 再検証を必須とする。
  - 古い run key は新しい runId で上書きせず、隔離／破棄。`orphan` key は互換読み取り専用とし、P5 の正常系で生成しない。
- 受入: `/raid test` での item spawn/pickup、run 終了と同 tick の死亡、chest 開封、shutdown/restart で orphan 生成 0、他 run アイテム流出 0。

---

## 3. P1 — P5 実装の品質ゲート（10 件）

### P1-01 Material-only skip は向き・状態の戻しを見逃す

- 根拠: `PaperRaidBlockApplier.java:20-29` は `existing==material` で skip する。設計どおり non-null は targetData 比較へ改修が必要で、さらに **spec=null も defaultData と equals** にしなければならない。
- 試験必須: east→west stairs、top→bottom stairs、top→bottom slab、hanging true→false lantern、lit/facing の異なる furnace、barrel open/facing、chain axis。
- 対策: targetData を作って `block.getBlockData().equals(targetData)` を必ず比較。Material が同じでも状態が違えば `setBlockData(targetData,false)`。default へ戻す場合を忘れない。

### P1-02 BlockData cache は spec＋Material を正にし、mutable key/例外 cache を防ぐ

- key は canonical spec 文字列だけで充分だが、debug/保守のため `Material + spec` record を推奨。少なくとも Material と違う spec を通さない。
- `computeIfAbsent` で二度目から parse 0、キャッシュ値は immutable な Bukkit BlockData として扱う。返却後に外部から mutable 操作しない。
- null/default も spec ごと同じ cache 方針で管理。namespace 無し等の別表記を包含したい場合は key を編集せず、別 key にする（動作を推測で統合しない）。
- キャッシュ構築・アクセスは main thread。worker は整形済み文字列だけを生成し、Bukkit API を pre-load しない。

### P1-03 Worker の非接触と merge/cancel の決定論を code test で防ぐ

- 現行は `Material` enum 以外の World/BlockData 使用なし。P5 builder/catalog/mob/loot からも `Bukkit`、`World`、`BlockData`、scheduler、plugin singleton、Bukkit Shared Random を排除。
- cell future list の merge 順を変更しない。新しい template/mob spec を `HashMap`/`HashSet`/`CompletableFuture` 完了順から出さない。
- template/chest/mob は cell seed 専用乱数を持ち、cancel 後の late spec を計画へ加えない。legacy overload の戻り値互換を維持。

### P1-04 36 種の幾何不変条件を全 dimension/connection で検査する

- カタログ §1 の P0、C/I anchor、予約通路、安全検出器をそのまま実装。room の実中心ではなく M が必要。
- 検査範囲は **36 × 18W × 18D × 16 connections=186,624 室**。CORRIDOR 等の本来 degree だけでなく 16 全てを試す。
- 全チェスト直上 ly=2 AIR＋hub 連結、全 Mob ly=0 solid/ly=1..3 AIR、全ドア 3×3、detector ly=2..3 AIR、安全部屋 Mob 0、slot seam、world 座標重複 0。
- assertion 失敗を AIR で隠さない。装飾候補不足だけは仕様の減衰 fallback とし、チェスト／Mob spec を消してまで見た目を優先しない。

### P1-05 `max-per-floor:12` と template 選択は stable order で切り詰める

- まず TIER_4 部屋の必須 elite slot 0 を `(z,x)` 順で最大 2 体確保し、残りを `(floor,z,x,slotIndex)` 順で 12 体まで fill する。Random 選択後の HashSet 順や thread 完了順では決めない。この限定的な elite 予約以外の優先繰上げはせず、通常枠の欠落で TIER_4 が無護衛になることを防ぐ。
- `RAID status` の alive/planned、build log の mobSpawns は切り詰め後を出す。work=1/4 で planned list が一致。
- CORRIDOR/JUNCTION/LOOT 別 weight の合計、hasEliteGuard と lootTier は table と一致。安全地帯は選択 weight 以前に Mob 0 を保証。

### P1-06 友好射撃・infight・地面投射物・経験値を専用に掃除する

- Skeleton/Stray/Pillager は味方へ命中し得る。shooter 解決後、両者が自分の raid Mob なら `EntityDamageByEntityEvent(LOWEST)` cancel。targeting も raid tag単位でフィルタし、誤射による infight を起こさない。
- Arrow/AbstractArrow の PDC に runId、block 着弾と hit 後除去。終了時には自分の Projectile/AreaEffectCloud/ExperienceOrb を除去。全 world の矢を無差別削除しない。
- 自分の Mob 死亡は `getDrops().clear()`、`setDroppedExp(0)`、装備 dropChance=0。カスタム drop のみ mark する。Stray の矢や Pillager の Ominous Bottle がこぼれない。

### P1-07 各 EntityType の特殊安全設定を spawn 直後に完全適用する

- ZOMBIE/SKELETON/STRAY は helmet に加え日光燃焼対策（Paper の対応 API がある型で burn-in-day off、または raid mob combustion guard）。ヒットした fire と日照を設計上区別できない場合は、封鎖溶岩を利用する本カタログでは raid mob の combustion を許さなくてよい。
- Piglin Brute は `setImmuneToZombification(true)`、pickup false、金 item への装備入替不可。
- Illager は `setPatrolLeader(false)` と `setCanJoinRaid(false)`、状態の save/load 後再確認。Vindicator の Johnny name、custom raid wave を付けない。
- `setPersistent(false)` と `setRemoveWhenFarAway(false)` の両方を明示し、chunk unload/restart では自然残留に期待せず_owned purge_ を使う。HP・装備・attribute は spawn の完了後 main thread で設定。

### P1-08 build/READY/start/end/shutdown と chunk unload を跨いで完全掃除する

- 全遷移から同一 idempotent cleanup を呼ぶ。player 退出だけ、plugin disable だけに依存しない。
- `setRemoveWhenFarAway(false)` は loaded 中の despawn 抑止であり、restart 永続保証ではない。shutdown 前に loaded chunk を処理し、start/READY の際は runId 付き残留 entity と地面 loot を再走査。
- 新 run では旧 planned/alive map を破棄。同一 UUID/entity へ二度 death reward を出さない。`/raid test` も同じ清掃を使うが、self-drop の復旧順は変えない。

### P1-09 「安全地帯 0 spawn」だけでなく侵入・討伐妨害も封じる

- ENTRANCE/ELEVATOR/EXIT/SECONDARY_EXIT の初期 spawn 0 のほか、waypoint/AI が安全 cell へ入る経路を扱う。現実には Mob は中央を追跡できるため、spawn 0 の assertion だけでは不十分。
- 安全体積を cell room/stub の P0 含む内部と定義し、安全室内の player を target しない。侵入検出時のみ自分の raid Mob を自室 I へ戻す／除去。プレイヤーをテレポートさせない。
- EXIT の抽出は P4 の移動/ダメージ中断仕様を維持したまま、安全室での mob damage 自体を発生させない。ELEVATOR 上で拾い食い・弓射撃を起こさせない。

### P1-10 P2/P3/P4 非退行を独立に証明する

- worker 1 vs 4、建物・chest/elevator/extract 座標、room slot 境界、sparse clear、world border を比較。
- 2 抽出点の detector が中央 M、第二出口 secFloor から消えないこと、入口から全 cell/elevator/出口への connectivity を既存 test で確認。
- 自前装備保護・recovery ledger・時間切れ 50% の既存 rounding/根拠を P5 経済表で変更しない。Mob 討伐品だけを戦利品として追加。
- block 破壊/設置不可、bag lock の必ず unlock、通常 chest 以外の GUI 拒否、コマンド allowlist を退行させない。

---

## 4. P2 — 性能・仕様精度・保守性（7 件）

### P2-01 3.0ms/tick の計測条件を BlockData 込みで再定義する

- edit 数の上限を従来の `S*S*6/cell` とし、内装は edit 増量なし。parse cache は一意 spec 数だけを計測。
- 同じ Material の `getBlockData()/equals` や container clear が新たな main-thread ホットスポットになるため、batch 実時間・p50/p95/max・停止遅延を計測。平均だけで 3.0ms/tick PASS としない。
- chunk 単位適用順・merge・clear の既存安全性を変えない。必要ならサイズのみ調整し、物理演算を全 block で ON にして逃げない。

### P2-02 設計文の「36種以上」と受入の「厳密 36種」を統一する

- `B-130-P5-DESIGN.md §2.2` の `RaidRoomCatalog（純 Java、全36種以上）` は今回の要件「厳密 36 種・重複 ID なし」と幅がある。
- 実装・`/raid status`/`templates=<unique>/<catalogTotal>` は catalogTotal=36 で固定。将来追加時も ID 重複を許さず、P5 完了条件は 36 過不足なし。
- 内訳も 12+12+12、LOOT=3/4/4、T3×2、T4×2 を単体 test で固定。

### P2-03 全 blockDataSpec を Paper 26.2-87 で予備 parse し、文書上の詩的表現を実行仕様にしない

- 実装前に単体／検証サーバーで階段 shape/half、slab type、lantern hanging、barrel open/facing、furnace lit/facing、chain axis、detector、lodestone を検証。
- parse 可能でも流体系の neighbor physics、lantern の支え、blast furnace の向きはライブ確認。文字列が Material enum と一致するかを別 assertion にする。
- カタログの「水槽模型」「配電」等は実水・動作回路を意味しない。仕様外の water/redstone entity を追加しない。

### P2-04 戦利品の決定論・統計テストを厳密値と分布検査に分ける

- 同 seed 完全一致、thread 数非依存、weight 0/範囲外がないこと、全 amount が stack 上限内、LootTable null を検査。
- 計算値: E(chest) T1=827.888372、T2=1717.396262、T3=3908.103448、T4=11505.263158。weight 合計は 129/107/87/76。
- 統計は乱数 flake 防止のため大標本＋寛容な区間で補助確認し、正確な単体判定は全行走査の解析式で行う。
- リファレンスラン 24 chest=82,015.74 は固定構成の参考値。実 run の「期待総額」は実チェスト数へ按分してログ/report し、保底額と誤表示しない。

### P2-05 8×8 の見た目退化を許すが、安全関連の減衰だけは例外にする

- 3×3 展示が入らない場合は単一装飾に縮小し、SEALED_LAVA/SEALED_MAGMA は実液体・MAGMA なし fallback。小型でも battles/戦利品が増減しない。
- AIR 上書きでチェストや detector、2 抽出点を消す「見た目優先 fallback」を禁止。fallback 後の両者の spec 数を確認する。
- 25×25 は中央が空洞化しないように wallSlots/四隅/SE を使うが、通路を蛇行させて P0 を塞がない。

### P2-06 溶岩封鎖は「隣接するだけ」ではなく六面・液伝・item 経路で検証する

- SEALED_LAVA の中心 LAVA に対し、N/S/E/W が GLASS、上が GLASS、下が OBSIDIAN。再生成前後で neighbor が AIR/CHEST になっていないか確認。
- neighbor update、爆発相当の外部 plugin event、除去／置換中の一瞬の露出を考慮し、LAVA 自体は最後ではなく preflight 成功後に一塊として配置。不要なら MAGMA/LAVA を使わない fallback を優先。
- 床・壁・鉄格子の隙間経路も item entity を投げて検証。装飾の着火以外に fire tick を利用しない。

### P2-07 既存 API・257 test・legacy 単層に新規依存を逆流させない

- `RaidBlockEdit` 4 引数、`RaidBlockApplier` 旧 method、`RaidChestSpec` 旧 constructor を設計どおり残し、null spec/tier default の意味を test 固定。
- legacy single-floor はカタログ対象外とし、SIMPLE_DUNGEON 等の legacy 挙動を不用意に全体置換しない。multi-floor P5 でだけ RaidTreasureGenerator/36 template/Mob service を有効化。
- 新規 spec record の equals/toString/list 順が決定論テストに使えるようにする。P5 追加 test と既存 257 test を両方走らせ、「新規だけ PASS」を完了扱いしない。

---

## 5. Round 2 必須検証マトリクス

| 区分 | 自動＋検証サーバーで残す証拠 |
|---|---|
| 純 Java/決定論 | worker=1/4 の build plan 等価、36×18×18×16 幾何、world 座標重複 0、Bukkit server なし pure unit |
| BlockData | default 戻し・向き違い・hanging・lit/open/axis、cache 2 回目 parse 0、invalid spec で world 変更 0 |
| 容器・interaction | BARREL/FURNACE 系と対象 interactive block の main/offhand/hopper/entity 試験、再 build 時 item 0、通常 chest のみ許可 |
| 換金 | 全 tier loot seed、clear 後 vanilla isSimilar、`/shop sell` 実換金、trader、FuguBags、時間切れ 50% 非退行 |
| Mob | CUSTOM・他 plugin non-interference、pickup/drop 0、日光/Piglin/Illager、friendly fire 0、projectile/XP 残留 0、13 体以上の計画を cap 12 で決定論的に切詰め |
| 安全地帯・抽出 | ENTRANCE/ELEVATOR/EXIT/SECONDARY_EXIT の初期＋侵入 Mob 0、2 箇所 detector と死亡時 self gear 復帰 |
| 終了 | READY/start/end/timeout/death/disconnect/test/shutdown/chunk reload で owned residual 0、orphan 0、他 plugin sentinel 生存 |
| 非退行・性能 | 既存 257＋新規 tests、3.0ms/tick の p95/max、2 連続 raidmap-p5-content、1F/2F/3F 実目視は人間へ引継ぎ |

## 6. 最終判断と修正リスト（優先順）

1. **Stop-ship**: P0-01〜06 の vanilla 化、interactive/container、preflight fail closed、cleanup 所有権、active run tag。
2. **P5 builder 実装前**: P1-01〜05 の equals/cache/worker/geometry/cap を実装し、fail する単体を先に用意。
3. **Mob 有効化前**: P1-06〜09 と P0-05/06 の end-to-end test を通すまで `raid.mobs.enabled` を実サーバーで true にしない。
4. **live 実換金前**: P0-01/02/03/06 と P1-10 を PASS。P2 の性能・テスト長期維持項目も同じ PR で確認。
5. Round 2 で証拠を添えて各項目を CLOSED に更新し、**P0=0/P1=0** になるまで P5 設計受入条件 2/4 を満たしたと宣言しない。

> Round 1 の 23 件は「現在バグが 23 個本番で発火した」という意味ではない。P5 の未実装設計に実装断片を落とした際の blocker と、その防止策を、実装前に確定させるための一覧である。

---

## Round 2: 実装後パトロール（2026-11-30）

### 1. 監査範囲・方法

指定ワークツリーの実装と新規・既存テストを独立に targeted read / grep した。本番、playit、秘密情報、プレイヤー DB、`bags.yml`、`docs/design/`、他 plugin には未接触。既存 `.java` / `.mjs` / `.yml` は変更せず、この監査ファイルのみを更新した。Paper 実サーバー、実換金、実クライアント目視は実施していない。

テストソースには 23 スイート・296 個の `@Test` があることを grep で照合した。委託時点の事前実行結果 296/296 PASS を参照するが、これは仕様違反をテスト自身が許容していないかまで別途確認したことを意味する。特に `RaidSessionGuardP5Test:453-473` と `RaidMobServiceTest:1125-1145,1232-1238` は、下記の未解消挙動を PASS 条件にしており、テスト緑だけを根拠に CLOSED としていない。

### 2. Round 1 全 23 件の実コード判定

| ID | Round 2 の実コード根拠 | 判定 |
|---|---|---|
| P0-01 | `RaidLootTag.java:108-163` の一般 `clear` と `clearToVanilla` を分離。`isCleanVanillaMeta`（165-216）は custom name/Lore/エンチャント/耐久/他 PDC 等を保存し、clean loot だけ `setItemMeta(null)`。全経路は `RaidLootSettlement.java:182-205`、`RaidRecoveryReconciler.java:274-297`、`RaidMailboxFallback.java:108-133`、`RaidRunService.java:1189-1195,1229,1249,1300-1306,1332-1336,1691-1694,1736-1738,1757-1758` に配線。全 tier・全 mob drop の `isSimilar`、装備属性別保存を `RaidLootTagVanillaTest:89-359` が検証。 | **CLOSED** |
| P0-02 | `RaidSessionGuardListener.java:87-118` は main/offhand/PHYSICAL を `DENY` + cancel。対象判定 645-696 は要求列、POTTED/CANDLE/BED/ANVIL/SHELF/CHEST 系を網羅し CHEST と DAYLIGHT_DETECTOR のみ許可。InventoryMove/Pickup は 253-266、非 player `EntityInteract` は 268-276、entity holder は 346-365 で遮断。`RaidSessionGuardP5Test:191-420` が hand 両方・物理・hopper・entity を直接検証。 | **CLOSED** |
| P0-03 | `PaperRaidBlockApplier.java:115-125` は一致時だけ skip し、実変更前に `clearTileContentsBeforeReplace`。263-356 は live state へ loot table null、Chest/DecoratedPot/Bookshelf/Lectern/Jukebox/Container/Campfire/BrushableBlock を clear、失敗時 `update` 後の block write 前に throw。370-401 の Material 網羅に FURNACE 系・BREWING_STAND・CRAFTER・SUSPICIOUS_* を含む。`PaperRaidBlockApplierP5Test:488-890` が clear 順と update=false fail-closed を検証。 | **CLOSED** |
| P0-04 | `PaperRaidBlockApplier.java:79-89,220-260` は全 edit を Material+spec で parse し、blank/null parse/非 block/Material 不一致を fail-closed。`RaidBlockBatcher.java:65-97` は初回 write 前に全 preflight。`RaidWorldService.java:909-929,1118-1159` は途中失敗を FAILED にして READY にしない。`PaperRaidBlockApplierP5Test:249-320` は world write 0 を確認。 | **CLOSED** |
| P0-05 | 所有判定と stop→mob→entity の基本順は `RaidMobService.java:138-169,489-564`、`RaidRunService.java:1847-1868` にある。**しかし地上 self-drop は pending recovery へ回収されず、`pendingRecoveries.isEmpty()` なら二回目の purge で `isSelfDrop` を削除する**（`RaidRunService.java:1864-1868`、`RaidMobService.java:547-556`）。成功精算後も「回復完了前に残らない」条件を満たさず自前装備を永久損失し得る。さらに 557-559 が無印の cloud/XP を全削除する（P1-06 と共通）。テストは実回収ではなく settled self-drop の削除自体を確認（`RaidMobServiceTest:1248-1259`）。 | **OPEN** |
| P0-06 | `RaidLootTag.java:70-106` の null/blank 非 mark・既存 tag 非上書き、`RaidSessionGuardListener.java:512-518` の active runId 限定、mob drop の runId 一致（`RaidMobService.java:727-758`）は実装済み。**ただし非 active の ItemSpawn は単に return し、非 active かつ untagged item の player pickup を許可する**（`RaidSessionGuardListener.java:387-404,436-443`）。`/raid test` の既存 custom chest も非 active では loot 化されず vanilla のまま持ち出せる。`RaidSessionGuardP5Test:450-473` が `spawnEvent.isCancelled()==false` と idle pickup 非キャンセルを明示しているため、orphan 生成 0 でもアイテム流出 0 ではない。 | **OPEN** |
| P1-01 | `PaperRaidBlockApplier.java:115-125` は explicit spec/default spec のどちらも `existingData.equals(targetData)` で比較し `setBlockData(...,false)`。`PaperRaidBlockApplierP5Test:382-484` は向き・slab・hanging・lit/default 戻し・厳密一致 skip を検証。axis/open も同一の generic equals 経路。 | **CLOSED** |
| P1-02 | `PaperRaidBlockApplier.java:44-48,57,220-234` は immutable `BlockDataKey(Material,spec)` の main-thread cache。hit 時 parse せず、例外値は put しない。`PaperRaidBlockApplierP5Test:324-378` は一意 2 key の parse 2 回と再 preflight/apply の追加 parse 0 を検証。 | **CLOSED** |
| P1-03 | `RaidRoomCatalog.java:1109-1147` は cell seed 専用 SplitMix64。`RaidModuleSynthesizer.java:298-391` は future list 順を保持し、merge/cancel を checkAbort で fail。1077-1182 も stable future 順 merge。Template/Chest/Mob は `RaidRoomTemplate.java:449-477,1719-1725` の per-cell seed。worker 1/4、入力逆順・shuffle を `RaidP5SynthesizerAndCapTest:77-145,296-308` が検証し、pure unit は Bukkit server bootstrap を要求しない。 | **CLOSED** |
| P1-04 | `RaidRoomTemplate.java:241-268,449-521,1340-1602` は C/I 予約、fundamental spec emit、中心検出器、P0/door/chest/mob/六面封鎖の fail-closed assertion。カタログ 36 種と `IRON_CHAIN` は `RaidRoomCatalog.java:25-33,1014-1060`、`RaidRoomTemplate.java:20-27,1228-1256`。`RaidRoomCatalogTest:80-670` は strict 36、内訳、36×18×18×16=186,624、max-stride、重複 edit、chest/mob headroom、sealed hazard を網羅。world 座標重複は `RaidP5SynthesizerAndCapTest:104-135`。 | **CLOSED** |
| P1-05 | Stage 1 elite 予約と canonical sort は `RaidModuleSynthesizer.java:765-802` に実装。**しかし Stage 2 の 807-815 が 2 体以降の elite を fill 対象から恒久的に skip する**。Round 1 は「最大 2 体を先に予約」後、残りを stable order で cap まで fill する仕様であり、elite 総数 2 の禁止ではない。3 個以上の TIER_4 部屋が同一 floor にあると、cap 未満の欠落または予定と異なる fill になる。既存 fixture は elite 部屋 2 個だけ（`RaidP5SynthesizerAndCapTest:183-337`）でこの分岐を検出しない。 | **OPEN** |
| P1-06 | Friendly fire/target/projectile tag/arrow hit cleanup/own death drops+XP0 は `RaidMobService.java:650-758` に実装。**一方 `purgeOwnedEntities` は 557-559 ですべての AreaEffectCloud/ExperienceOrb を所有検証なしに削除し、onEntitiesLoad も 793-796 で無所有の同 entity を消す**。「全 world の矢を無差別削除しない」趣旨と同じ non-interference 違反。`RaidMobServiceTest:1125-1145,1232-1238` は無印 proxy を owned cloud/XP として removal を期待しており、所有 sentinel 生存を証明していない。 | **OPEN** |
| P1-07 | `RaidMobService.java:327-415` は 11 archetype に対し CUSTOM 経由 spawn（258-323）、pickup=false、persistent=false、removeWhenFarAway=false、burn-in-day、Piglin zombification 防止、Raider patrol/raid 防止、Johnny=false、Pillager inventory/loot table、装備 dropChance 6 種 0、HP/attribute を spawn 時 consumer で適用。`RaidMobArchetype.java:13-178` が全 11 種を定義し、`RaidMobServiceTest:571-700` がそれぞれを検証。 | **CLOSED** |
| P1-08 | 終了・timeout・leave/death/shutdown の one-shot と owned purge、二重払い出し防止、chunk load の stale sweep は `RaidRunService.java:282-367,472-553,578-645,692-794,1002-1047,1834-1868`、`RaidMobService.java:727-797` にある。**しかし `FuguRaidPlugin.java:18-86` の onEnable には起動時の owned residual sweep がなく、world は既に読み込み済みのため listener 登録後の EntitiesLoadEvent だけでは再起動残留を保証できない。また `RaidWorldService.java:411-428` の `/raid test` leave は teleport だけで owned mob cleanup を呼ばない**。よって start/READY/test を含む全遷移の完全掃除ではない。 | **OPEN** |
| P1-09 | `RaidMobService.java:201-242,570-685` は安全 cell/stub の box を作り、safe player target、mob-on-mob target、safe player damage を防ぎ、侵入 mob のみ home へ戻す/除去する。非 participant への teleport はない。非 player pickup は `RaidSessionGuardListener.java:427-435` で全体遮断。4 種の safe room、侵入復帰を `RaidMobServiceTest:967-1073` が検証。 | **CLOSED** |
| P1-10 | P2/P3/P4 の legacy overload/単層・NONE tier・SIMPLE_DUNGEON を `RaidModuleSynthesizer.java:843-1016`、`PaperRaidBlockApplier.java:193-218` が保持。入口/exit/secFloor は `RaidLayoutGenerator.java:79-81,346-381`、抽出 detector M は `RaidModuleSynthesizer.java:1185-1210`、block 破壊設置・allowlist・bag lock と timeout planner は既存経路のまま。`RaidP5SynthesizerAndCapTest:147-181`、`PaperRaidBlockApplierP5Test:1032-1076` と既存 257 件を含む計 296 テストに非退行検査がある。 | **CLOSED** |
| P2-01 | `RaidBlockBatcher.java:69-133` は preflight・strict equals・tile clear を含む実 tick 時間を budget 比較し、`RaidBuildMetrics.java:174-243` は maxTickMs と applyMs を出力。**ただし per-tick 標本の p50/p95 が metrics に存在せず、avg/max のみ**。Round 1 が要求した BlockData 込み p50/p95/max と停止遅延の証明が未実装で、現行 live 実測証拠もない。 | **OPEN** |
| P2-02 | `RaidRoomCatalog.java:25-36,1014-1060` は厳密 36・ID 重複禁止・各 theme 12 を static initializer で強制。`RaidCommand.java:33-42,114-131` は `templates=<unique>/36`。`RaidRoomCatalogTest:80-169` が 12+12+12、LOOT=3/4/4、T3/T4 各 2 を検証。 | **CLOSED** |
| P2-03 | generator 全 spec は `RaidRoomTemplate.java:1473-1494,1604-1625` で Material/spec の静的整合を全 voxel fail-closed 検査し、Paper 反映前には `PaperRaidBlockApplier.java:79-89,236-260` が全一意 spec を本物の Bukkit parser へ通す。水・redstone entity は生成せず、26.2 `IRON_CHAIN` を使用。`RaidRoomCatalogTest:402-425,672-700` と `PaperRaidBlockApplierP5Test:249-320` が機構を検証。実サーバーでの physics/支えの目視は後段の live 検証として切り分ける。 | **CLOSED** |
| P2-04 | `RaidTreasureGenerator.java:242-346,359-407` と `RaidTreasureGeneratorTest:29-265` は weight 129/107/87/76、解析 EV、同 seed、stack 上限、mob rare drop の広い統計 presence を検証。**しかし実 chest 構成へ按分した期待総額を log/report する経路がなく、`RaidBuildMetrics.java:174-195` にも期待総額がない**。reference 24 chest を固定構成の参考値と実 run 期待値に分ける表示が未実装。 | **OPEN** |
| P2-05 | `RaidRoomTemplate.java:881-1003` は 3×3 非対応時に lava/magma を出さず単一装飾へ縮退。後段の central detector/preflight safety（480-502,1294-1385）と spec count assertion（1396-1435）で見た目 fallback による機能除去を拒否。全寸法/接続の検査は `RaidRoomCatalogTest:616-669`。 | **CLOSED** |
| P2-06 | `RaidRoomTemplate.java:943-983,1058-1079` は LAVA に対し N/S/E/W/上 GLASS、下 OBSIDIAN を一塊として生成し、小部屋では hazard 非生成。1576-1602 の全 voxel fail-closed と `RaidRoomCatalogTest:616-669` が再生成 plan の六面を全寸法/接続で検証。BlockData 適用は preflight 通過後・physics=false（`PaperRaidBlockApplier.java:115-125`）。爆発相当の外部 plugin と流体 tick は live 検証対象として残す。 | **CLOSED** |
| P2-07 | `RaidBlockEdit` 4 引数（5 引数派生を追加）、`RaidBlockApplier.java:12-25` の legacy default、`RaidChestSpec` の既存 default tier、`RaidModuleSynthesizer.java:196-258,601-754` の legacy 単層を保持。`RaidP5SynthesizerAndCapTest:147-181`、`PaperRaidBlockApplierP5Test:1032-1076`、`RaidModuleSynthesizerTest` 等の既存テストを含む 296 テスト構成で新規依存の逆流を検査。 | **CLOSED** |

### 3. OPEN 指摘の具体的修正箇所

1. **P0-05 — 地上 self-drop を回復してから掃除する（Stop-ship）**  
   `RaidRunService.purgeAfterSettlement`（1864-1868）を `pendingRecoveries.isEmpty()` だけで `purgePendingSelfDrops=true` にしない。`RaidMobService.purgeOwnedEntities`（511-564）の削除前に owner/run 一致 self-drop を当該参加者の Crash-Atomic recovery queue へ直列化するか、回復完了が実証されるまで絶対に削除しない。teleport/mail/inventory が失敗した場合も保持する end-to-end test を追加し、少なくとも drop→extract／death／timeout／disconnect の回収を検査する。
2. **P0-06 — 非 active の物品生成・拾得を戦利品経路として成立させない（Stop-ship）**  
   `RaidSessionGuardListener.onItemSpawn`（387-404）と `onEntityPickupItem`（427-462）で、非 active の untagged item を現在のまま拾える経路を塞ぐ。`/raid test` の custom chest vanilla loot も含め、生成しない・open/取出しを許可しない・回収までタグ維持のいずれかを一貫させ、`RaidSessionGuardP5Test:450-473` の許容 assertion を流出 0 の検査へ置き換える。現行 run 以外の既存 self-owned 品の保護とは分離すること。
3. **P1-05 — elite 予約を総数上限にしない**  
   `RaidModuleSynthesizer.applyPerFloorMobCap`（803-815）の `spec.archetype().elite() && elitesSelected >= 2 -> continue` を除去し、Stage 1 の reserved elite を skip した後は全残 spec を `(floor,z,x,slotIndex)` で cap まで fill する。elite 部屋が同じ template も含めて 3 個以上になる fixture を追加し、cap 未到達にならないことと worker/入力順不変を検査する。
4. **P1-06 — cloud/XP に所有境界を付ける**  
   `RaidMobService.java:557-559,793-796` の `instanceof AreaEffectCloud || ExperienceOrb` 無条件削除を撤去する。自分の生成物にだけ発行時 runId を付与して一致削除するか、所有を証明できない実体は温存する。無印 cloud/XP sentinel 生存と own projectile/cloud のみ削除を別々に検査する。
5. **P1-08 — enable と test leave にも残存掃除を配線する**  
   `FuguRaidPlugin.onEnable` 登録完了後、既存 world の owned mob/projectile/loot を runId 方針に沿って即時 sweep する。`RaidWorldService.leave` では test 参加者 0 時にも owned test mob を同じ idempotent cleanup へ渡す。restart 済み loaded entity と test-only residual の fixture を追加する。
6. **P2-01 / P2-04 — 計測と期待値表示を完了させる**  
   `RaidBlockBatcher` に per-tick 標本を保持して p50/p95/max と停止遅延を metrics/log へ出す。`RaidBuildPlan` の実 chest 構成を tier 別に集計し、`RaidTreasureGenerator.expectedChestValue` を按分した `expectedLootValue` を build log/report へ追加する（固定構成 24 chest の reference と混同しない）。

### 4. 新規指摘・最終判定

Round 1 の各 ID に直接対応しない新しい不具合は確認されなかったため、**新規指摘 0 件**。OPEN はいずれも Round 1 の解消不足であり、別 ID を重複発行していない。

**最終 Round 2 判定: P0 = 2 / P1 = 3 / P2 = 2（OPEN 件数、CLOSED=16）。NO-GO。**

P0/P1 が 0 ではないためライブ検証へ進めない。特に P0-06 の非 active vanilla loot 持出しと、P0-05 の self-drop 未回収削除は経済整合性・自前装備保護の stop-ship。上記 1〜5 を実装し、対応する退行 test を追加した後に Round 3 で再監査する。P2 の計測・期待値表示も同じ live 受入前に完了させる。

## Round 3: 最終再監査（2026-11-30）

### 1. 監査範囲・方法

Round 2 で OPEN だった 7 件について、指定箇所の実コードと新規退行テストを独立に targeted read した。テストソースは `24` スイート・`305` 個の `@Test` であることを再集計し、委託時点の事前実行結果 `305/305 PASS` を参照する。本ラウンドでも Java/テスト/設定/ライブシナリオ/他 plugin/本番には未接触で、この監査ファイルのみを追記した。Paper 実サーバー・実クライアント目視は実施していない。

### 2. Round 2 OPEN 7 件の最終判定

| ID | Round 3 の実コード・退行テスト根拠 | 判定 |
|---|---|---|
| P0-05 | `RaidLootTag.java:245-294` が ground Item と ItemMeta の双方から self-drop 所有・runId を判定。`RaidRunService.java:1878-1885` は精算後 purge 前に当該 run の地上 self-drop を必ず `recoverGroundSelfDrops` へ渡す。1898-2050 は online inventory、mailbox、crash-atomic `RaidRecoveryStore` の順で返却/永続化し、成功後だけ `Item.remove()`、部分返却は残数へ縮小、直列化・mail・disk が全て失敗した場合は地上実体を保持する。`RaidMobService.java:529-581` は self-drop を削除対象から常に除外し、`purgePendingSelfDrops=true` でも未回収品を消さない。`RaidSelfDropRecoveryP5Test.java:349-630` が extract、inventory full、teleport failure、death、timeout、disconnect、leave、shutdown、全回復経路失敗時の生存と明示 purge 非削除を検証。 | **CLOSED** |
| P0-06 | `RaidSessionGuardListener.java:111-119,150-181` は非 active の raid CHEST interact/open/click を DENY/cancel。428-450 は非 active の non-self-drop `ItemSpawn` を全て cancel しタグを作らず、473-500 は untagged/raid_loot/他人 self-drop の pickup を遮断して、所有者本人の非 raid_loot self-drop 回収だけを許可する。`RaidSessionGuardP5Test.java:483-607` は untagged ItemSpawn/Pickup の cancel、orphan tag 0、CHEST の main/offhand/PHYSICAL・open/click/drag 遮断、DAYLIGHT_DETECTOR 許可、self-drop owner/他人の区別を直接検証。 | **CLOSED** |
| P1-05 | `RaidModuleSynthesizer.java:773-817` は canonical `(floor,cellZ,cellX,slotIndex)` 順で Stage 1 に最大 2 体の slot-0 elite を予約した後、Stage 2 では elite による skip を廃止し、未選択 spec を cap まで全て fill する。`RaidP5SynthesizerAndCapTest.java:340-465` は同一 floor に重複 template を含む elite 部屋 4 個を置き、3/4 体目の elite 保持、cap=12 の充足、3 部屋 9 spec の欠落なし、canonical order と入力順不変を検証。 | **CLOSED** |
| P1-06 | `RaidMobService.java:175-189` は非 blank runId PDC を持つ cloud/orb のみを raid-owned と認定し、575-578 と 835-850 はその所有物だけを purge/stale sweep する。735-763 と 968-980 は owned mob/projectile 由来の cloud に限って runId を継承する。`RaidMobServiceTest.java:1128-1185,1260-1362` は owned cloud/orb 削除と無印 sentinel 生存を purge・EntitiesLoadEvent の双方で検証し、1368-1440 は owned/foreign source の tag 境界と lingering potion 由来タグを検証。 | **CLOSED** |
| P1-08 | `FuguRaidPlugin.java:19-55,92-110` は service/listener/command 初期化後に既に loaded な raid world を `stopNewDrops` + `purgeOwnedEntities(...,false)` で即時 sweep する。`RaidWorldService.java:415-457` は leave/quit 後、run 系が busy でなく raid world の参加 player が 0 になった時だけ owned test entity を掃除する。`RaidMobServiceTest.java:1444-1538` は再起動後 loaded な owned mob/projectile/loot の即時削除と foreign/orb sentinel 生存、1540-1640 は最後の test player 退場時の owned test mob 削除・在館中は保持・foreign sentinel 生存を検証。 | **CLOSED** |
| P2-01 | `RaidBlockBatcher.java:68-137` は preflight・block/chest 実処理を含む各 tick の実時間を標本化し、max と strict `tickElapsed > budgetNanos` の `overBudgetTicks` を更新。182-225 は nearest-rank p50/p95 と全 tick snapshot、228-275 は metrics への配線を行う。`RaidBuildMetrics.java:236-262` は `maxTickMs/p50TickMs/p95TickMs/overBudgetTicks` を構造化 log へ出力。`RaidBlockBatcherTest.java:674-728` は 1〜20ms の 20 標本で p50=10、p95=19、max=20、overBudget=5 を数値と log token の両方で検証。 | **CLOSED** |
| P2-04 | `RaidTreasureGenerator.java:303-321` は実 `List<RaidChestSpec>` の各 tier について `expectedChestValue` を合算し、clamp 済み rolls multiplier を按分する。`RaidBuildPlan.java:150-152` が plan 自身の chest 構成を渡し、`RaidBlockBatcher.java:247-275` が custom treasure 有効時だけ実 run の EV を metrics へ入れ、`RaidBuildMetrics.java:236-262` が `expectedLootValue` を出力する。`RaidBlockBatcherTest.java:730-805` は固定 24 chest とは異なる 8 chest/混合 4 tier で期待総額、倍率 clamp、metrics/log、無効時 0 を検証。 | **CLOSED** |

### 3. 新規指摘・最終判定

Round 2 OPEN 7 件は実コードと対応退行テストの双方で解消を確認した。監査範囲内で Round 1/2 の各 ID に直接対応しない新たな不具合は確認されず、**新規指摘 0 件**。

**最終 Round 3 判定: 全 23 件 CLOSED（P0 = 6/6、P1 = 10/10、P2 = 7/7）。OPEN = 0。ライブ検証への GO。**

P0/P1 の stop-ship は全て解消済みで、P2 の計測・実チェスト按分 EV も完了した。以降は Paper 実サーバー上のライブ受入・目視確認を別工程として実施する。

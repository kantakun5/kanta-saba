# 01 マスターバグ台帳（全 156 件ユニーク / 157 件検出・全 16 スイープ完結版）

- 作成日: 2026-11-30
- 更新日: 2026-12-01
- 状態: **全 156 件 `CLOSED`**（Wave 1〜4F 全修正完了・全 43 モジュール単体 1,747 テスト PASS・Wave 4F PS1 検証 83/83 PASS・Kimi K3.1 Pro 独立パトロール Round 1〜6 全件 GO（`P0=0 / P1=0 / P2=0`）・検証サーバー `26.2` 反映＆主要 5 シナリオ各 2 回連続ライブ PASS。詳細は [B-132-VERIFICATION.md](B-132-VERIFICATION.md) および [B-132-PATROL.md](B-132-PATROL.md)）
- 根拠: 各行番号は `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf` 上の実コードに基づく。

---

## [P0] 致命的欠陥（17 件: `BUG-001`〜`BUG-010`, `BUG-100`〜`BUG-103`, `BUG-132`〜`BUG-133`, `BUG-144`）

### BUG-001 [P0 / Wave 1] DeathKeep GUI: 決済中の選択トグルで任意アイテム複製／永久消失
- **モジュール**: `fugu-player-ux`
- **根拠**: `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepService.java:37,70-83`, `DeathKeepGuiListener.java:63-70,91-103`
- **成立経路・再現**: 返却対象は `beginPay` 時の `selected` スナップショットだが、未選択品のドロップは決済完了時の現在選択から再計算され、決済中も GUI クリック・全選択・解除を禁止していない。品 A 選択→支払→非同期完了前に A 解除で「A 手持ち返却＋A 死亡地点ドロップ」の **2 倍複製**。逆に待ち中に B を追加選択すると B は返却もドロップもされず **永久消失**。
- **修正方針**: 決済開始時に選択変更・全選択・解除をロックし、返却と残余ドロップ双方を同一の不変インデックス集合から算出する。

### BUG-002 [P0 / Wave 1] Blackjack: 同一ミリ秒連打で「負け 0 円・勝ち利益のみ獲得」ノーリスク無限増殖
- **モジュール**: `fugu-gacha`（参照: `fugu-core-paper`）
- **根拠**: `fugu-gacha/src/main/java/dev/fugu/gacha/BlackjackService.java:106-133,180-183,538-591,699-713`, `fugu-core-paper/src/main/java/dev/fugu/core/currency/CurrencyCore.java:351-353`
- **成立経路・再現**: 同一 tick・同一 ms に `/blackjack 100` を 2 回実行。双方 106 行を通過し 133 行の idem key が一致して Core が同一 hold を返す。片方が 205 行で session 作成、もう片方が 180-182 行の競合経路でその hold を `release`。精算側は capture/release 失敗を `thenApply(r -> null)` で握り潰すため、負けても元手没収ゼロ・勝てば 562-583 行の利益送金だけ実行される。
- **修正方針**: hold 前に per-player 開始予約（in-flight lock）を原子登録し、idem key を一意 UUID 化。精算は `PostingResult` を必須検査し失敗時は利益送金しない。

### BUG-003 [P0 / Wave 1] Raid × 魔法の鏡: 未精算のレイド戦利品をレイド外へ持ち出し可能
- **モジュール**: `fugu-raid`, `fugu-player-ux`
- **根拠**: `fugu-player-ux/src/main/java/dev/fugu/playerux/MirrorItemListener.java:19-32`, `MirrorService.java:58-60`, `fugu-raid/src/main/java/dev/fugu/raid/RaidSessionGuardListener.java:408-412,523-528`, `RaidRunService.java:864-866`
- **成立経路・再現**: ACTIVE レイド参加者が戦利品を持ち、非戦闘で通常世界の自宅へ魔法の鏡を使用。`RaidSessionGuardListener` の TP ハンドラは抽出中断のみで TP 自体をキャンセルしない。tick はレイド外参加者を skip し、ドロップ禁止も `isInRaid` 限定のため、外出後に戦利品を落として他者へ譲渡できる。
- **修正方針**: guarded 参加者のレイド外テレポートを内部精算経路以外すべて拒否。Mirror/RTP 側でも Raid 参加照会を二重防御し、レイド外でも未精算 `raid_loot` の drop/pickup/保管を拒否する。

### BUG-004 [P0 / Wave 1] Bags × Raid（＋全保護プラグイン）: `BagPickupListener` がキャンセル済み拾得を突破して他人ドロップを吸い取り奪取
- **モジュール**: `fugu-bags`（連携影響: `fugu-raid` ほか全保護プラグイン）
- **根拠**: `fugu-bags/src/main/java/dev/fugu/bags/BagPickupListener.java:23-45`, `BagService.java:230-258`, `fugu-raid/src/main/java/dev/fugu/raid/RaidSessionGuardListener.java:425,474-507`
- **成立経路・再現**: `BagPickupListener` に `ignoreCancelled = true` がない。Raid で A が通常装備を落とすと `self_drop` 所有者 PDC が Item に付くが、同種 prototype 袋を持つ B が近づくと Raid LOWEST はキャンセルするのに BagPickup HIGH が `autoDeposit` を強行し `entity.remove()` する。A の装備が奪取され `recoverGroundSelfDrops` 対象も消滅（Sweep 3A P1-1 と Sweep 8 P0-2 を統合）。
- **修正方針**: `@EventHandler(priority = ..., ignoreCancelled = true)` を必須化し、キャンセル済みイベントおよび他者所有 PDC 付きエンティティの `autoDeposit`/`remove` を禁止する。

### BUG-005 [P0 / Wave 1] Core 配送 (`DeliveryCore`): `QUARANTINED` 隔離後に同一 entitlement の新規 claim を開始できアイテム複製
- **モジュール**: `fugu-core-paper`
- **根拠**: `fugu-core-paper/src/main/java/dev/fugu/core/delivery/DeliveryCore.java:131-149,177-186`
- **成立経路・再現**: `inventoryAccepted=true`・`playerdataSaveObserved=false` で claim が `QUARANTINED`、entitlement が `AVAILABLE` へ戻るが、`loadActiveClaim` が `QUARANTINED` を除外するため次の `startClaim` が同一 entitlement へ新規 attempt を生成して二重配布。
- **修正方針**: `QUARANTINED` も新規 claim 禁止対象に含め、インベントリ照合後に同一 attempt を冪等再開する設計へ変更する。

### BUG-006 [P0 / Wave 2] Trade: コイン capture 済み `SETTLING` 取引を再起動時 `recoverOnEnable()` が無条件キャンセル → 価値二重化
- **モジュール**: `fugu-trade`
- **根拠**: `fugu-trade/src/main/java/dev/fugu/trade/TradeService.java:489-535,584-587,88-99`
- **成立経路・再現**: `cap-left`/`cap-right` は不可逆実行されるが `CAPTURED` 保存は全非同期完了後。`SETTLING` のままクラッシュすると再起動時に無条件キャンセルされ、支払済みコインは戻らず双方の出品アイテムも元持ち主へ返却される。
- **修正方針**: capture ごとに永続化する再開可能ステートマシンへ改め、capture 開始後の `SETTLING` はキャンセルせず同一冪等キーで精算再開→物品交付へ進める。

### BUG-007 [P0 / Wave 2] DeathKeep: 死亡ドロップ撤去が非同期永続化より先でクラッシュ時に全所持品消滅
- **モジュール**: `fugu-player-ux`
- **根拠**: `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepListener.java:47-59`, `DeathEscrowStore.java:62-65,129-155`
- **成立経路・再現**: `:54` で通常ドロップ全撤去後に `saveAsync()` するだけのため、YAML 保存完了前にハードクラッシュすると元ドロップも `death-escrow.yml` も残らず全消滅。
- **修正方針**: ドロップ撤去前に escrow を同期・原子的に永続化し、保存失敗時はドロップ撤去を行わない（通常ドロップへフォールバック）。

### BUG-008 [P0 / Wave 2] DeathKeep: 返却・残余ドロップ後の CLOSE 保存が非同期でクラッシュ再起動により全品再買い戻し複製
- **モジュール**: `fugu-player-ux`
- **根拠**: `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepService.java:77-83`, `DeathEscrowStore.java:68-76,129-155,183-191`
- **成立経路・再現**: アイテム返却・ドロップ後に `saveAsync()` で CLOSE を書くため、保存前クラッシュで旧 YAML の `OPEN` が復活し、再起動後に同一 escrow を再買い戻し可能。
- **修正方針**: 決済 ID 付き `PAID`/`SETTLING` を先に原子的永続化し、受渡し完了まで `OPEN` へ戻さない冪等再開構造にする。

### BUG-009 [P0 / Wave 2] Raid 回復: `OUTCOME_UNKNOWN`（実 commit 済み）後の replay 拒否を未 commit と誤認し二重付与
- **モジュール**: `fugu-raid`, `fugu-core-paper`
- **根拠**: `fugu-raid/src/main/java/dev/fugu/raid/RaidRecoveryReconciler.java:179-213`, `RaidMailboxFallback.java:181-188`, `fugu-core-paper/src/main/java/dev/fugu/core/operation/OperationCoordinator.java:54-65,95-114`
- **成立経路・再現**: 初回郵便が DB commit 後にタイムアウトし `outcomeUnknown=true` で保留。次回 replay が `STALE_CONTROL_EPOCH` 等を返すと `EXPLICIT_REJECTED` へ変換され、Reconciler が未 commit と誤認して `inventoryPut.tryPut` → メール＋インベントリ二重化。
- **修正方針**: `item.outcomeUnknown()==true` の間は `DELIVERED` 以外すべて安全保留とし、inventory fallback へ進めない。

### BUG-010 [P0 / Wave 2] Raid 抽出: Write-Ahead 保存失敗ロールバック時に郵便成功済み戦利品の元スロット減算漏れで複製
- **モジュール**: `fugu-raid`
- **根拠**: `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:906-935,947-961,976-979`, `RaidSettlementPlanner.java:268-303`
- **成立経路・再現**: 満杯時の overflow 抽出で戦利品郵便は `DELIVERED`、別自前品は非 DELIVERED、その pending YAML 保存が失敗すると 949-961 行で `plan.transientUpdates()` 未適用のまま ACTIVE へ戻り、郵便済み戦利品が元スロットにも残留。
- **修正方針**: 当該ロールバックでも郵便成功分の元スロット減算（rollbackClears 相当）を必ず適用するか、全メール成功分を WAL へ記録してから返却/再試行する。

### BUG-100 [P0 / Wave 1] EnchantBridge Sweeping Edge: 両手高レベル乗算で 16,384 ブロック全周囲スキャン → 1 撃メインスレッド完全フリーズ DoS
- **モジュール**: `fugu-enchant-bridge`
- **根拠**: `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/CombatEnchantListener.java:128-154,162-176`, `EnchantHands.java:27-30`, `EnchantBridgeConfig.java:326-340`
- **成立経路・再現**: 両手に Sweeping Edge Lv2048 相当を装備すると `EnchantHands` が `2048 * 2048 = 4,194,304` へ乗算し、`8 * 4,194,304 / 2048 = 16,384` ブロック半径・360 度を `getNearbyEntities` へ渡す。1 回の攻撃で広大領域のチャンク/エンティティ探索がメインスレッドで同期実行されサーバー凍結。
- **修正方針**: 正規化入力を `min(softCap, soft)` で飽和させたうえで、半径・最大対象数にハード物理上限を設ける。

### BUG-101 [P0 / Wave 1] EnchantBridge Fortune: 両手高レベル乗算＋既定 `rolls-cap=0` で 419 万ロール同期ドロップ生成 → サーバー凍結/OOM
- **モジュール**: `fugu-enchant-bridge`
- **根拠**: `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/ToolEnchantListener.java:363-381`, `EnchantHands.java:27-30`, `EnchantBridgeConfig.java:305-319`
- **成立経路・再現**: 両手 Fortune Lv2048 かつ既定 `rolls-cap=0` で 1 ブロック採掘すると `4,194,304` ロールが同期ループ実行され、約 398 万個の個別 `dropItemNaturally` エンティティが 1 tick で生成されて OOM／完全フリーズ。
- **修正方針**: ロール数・生成エンティティ数に絶対上限を課し、追加個数はロール毎エンティティ生成せずスタック集約してからドロップする。

### BUG-102 [P0 / Wave 1] EnchantBridge Looting: 両手高レベル乗算で 419 万ロール・3.2 万超 ItemStack 同期生成 → エンティティ爆発/凍結
- **モジュール**: `fugu-enchant-bridge`
- **根拠**: `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/LootingEnchantListener.java:40-76,91-126`, `EnchantHands.java:27-30`
- **成立経路・再現**: 両手 Looting Lv2048 で Mob を 1 体倒すと `4,194,304` ロールが同期実行され、ドロップ種別ごとに 32,768+ 個の overflow `ItemStack` が 1 tick で生成されサーバー凍結・OOM（XP 加算も overflow 危険）。
- **修正方針**: Fortune と共通のハードロール/スタック上限を導入し、XP 加算も飽和演算化する。

### BUG-103 [P0 / Wave 1] EnchantBridge Thorns: 相互 5 部位 Thorns＋Resistance V（最終ダメ 0）で無限同期再帰 → `StackOverflowError` サーバークラッシュ
- **モジュール**: `fugu-enchant-bridge`
- **根拠**: `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/ArmorEnchantListener.java:109-157`
- **成立経路・再現**: 双方 5 部位高レベル Thorns（100% 発動・500% 反射）かつ `Resistance V`（`getFinalDamage()==0`, `getDamage()>0`）の状態で 1 発攻撃すると、153 行が `finalDamage==0` を生ベースダメージへフォールバックし、再入ガードなしで 156 行の `attacker.damage(...)` を同期連鎖呼び出しし `StackOverflowError` でサーバー即死。
- **修正方針**: `try/finally` のスレッドローカル再入ガードを追加し、`finalDamage <= 0` の場合は反射を行わない。

### BUG-132 [P0 / Wave 1] Core 配送 (`PlayerdataSaveBarrier`): 別ワールド (`fugu_raid` 等) および初回保存時に誤パス監視 → `/fugu claim` 恒久失敗＋ディスク残存複製
- **モジュール**: `fugu-core-plugin`
- **根拠**: `fugu-core-plugin/src/main/java/dev/fugu/paper/claim/PlayerdataSaveBarrier.java:21-25,27-48`, `PlayerdataPaths.java:18-37`, `FuguCorePlugin.java:1689-1711`
- **成立経路・再現**: `playerdataPath()` がプレイヤー現在ワールド (`fugu_raid` 等独自 `level.dat` 持ち別ワールド) を解決するが、Paper の `player.saveData()` は常にメインワールド `world/players/data/<uuid>.dat` へ保存するため、`observeSave()` が 100% `false` を返す（初回保存で `players/` 未生成時も `playerdata/` へ誤フォールバック）。しかし `saveData()` 自体は成功済みでメインワールド `.dat` にアイテムが書き込まれており、`saveObserved=false` 経路が `removeItem()` をメモリ上だけ行って `QUARANTINED/AVAILABLE` へ戻すため、次自動保存前クラッシュで複製成立・通常時も Raid 内で `/fugu claim` が永久不能。
- **修正方針**: 監視対象を常にメインワールド (`Bukkit.getWorlds().get(0)`) の `players/data/<uuid>.dat` へ固定し、`saveData()` 後の失敗巻き戻しでも削除後保存または pending ジャーナル照合を必須化する。

### BUG-133 [P0 / Wave 1] Core 配送 (`PlayerdataSaveBarrier`): `FileTime.toMillis()` 切捨て＆厳密 `after > before` 要求により同一 ms 連続 `/fugu claim` が誤失敗＋複製窓形成
- **モジュール**: `fugu-core-plugin`
- **根拠**: `fugu-core-plugin/src/main/java/dev/fugu/paper/claim/PlayerdataSaveBarrier.java:30,41-42,52-54,56-63`, `FuguCorePlugin.java:1563-1569,1689-1711`
- **成立経路・再現**: `claimFirst()` は最大 64 件を同一 tick 内で連続 `claimOne()` → `observeSave()` する。Windows NTFS の粗いファイル時刻粒度（〜15.6ms）や高速 NVMe 同一 ms 書き込みでは 2 件目の `player.saveData()` 後に `after == before` となり `advanced(T, T) == false` で誤失敗。2 件目はディスク `.dat` に書き込まれているのにメモリ上だけ `removeItem`＋`QUARANTINED/AVAILABLE` となり、バッチ受取が破綻しかつ次自動保存前クラッシュで複製可能。
- **修正方針**: ms 単位 mtime の厳密単調増加依存を廃止し、保存内容/世代トークン等の決定的証跡で検証する。判定不能時は即 `AVAILABLE` へ戻さず pending 照合へ送る。

### BUG-144 [P0 / Wave 1] Deploy (`stage-prod-26.2.ps1` / `controller-set-desired.ps1`): 再ステージ時に `controlEpoch=1` 固定上書き → 既存サーバー次回起動で `FuguCore` 即 disable
- **モジュール**: `distribution/scripts`（影響: `fugu-core-paper`, `fugu-core-plugin`）
- **根拠**: `distribution/scripts/stage-prod-26.2.ps1:257-258`, `distribution/scripts/controller-set-desired.ps1:7,23-32`（Core 側: `ControlPlane.java:78-85`, `FuguCorePlugin.java:209-213`）
- **成立経路・再現**: `stage-prod-26.2.ps1` は `controller-set-desired.ps1 -Target $Target -DesiredState ACTIVE` を `-ControlEpoch` なしで呼ぶため常に `controlEpoch=1` を書き出す。`FuguCore.jar` 更新等で canonical 64-hex `deploymentId` が変化して再ステージすると、既存 `fugu-core.db` の `(oldDeploymentId, epoch=1)` と衝突し `ControlPlane.adoptTx` が `INVALID_ARGUMENT`（既存 epoch>=2 なら `STALE_CONTROL_EPOCH`）を返し、`FuguCorePlugin` が起動時即 `disablePlugin(this)` して経済全体が停止する。
- **修正方針**: 既存 `desired-state.json` または DB の現在 `controlEpoch` を読み取り、同一 `deploymentId` なら維持・変更時は必ず `currentEpoch + 1` を採番して原子的書き込みする。

---

## [P1] 高優先度欠陥（90 件ユニーク: `BUG-011`〜`BUG-070`, `BUG-104`〜`BUG-107`, `BUG-109`, `BUG-112`, `BUG-116`, `BUG-119`〜`BUG-120`, `BUG-124`〜`BUG-129`, `BUG-134`〜`BUG-138`, `BUG-145`〜`BUG-154`）

### Core (`fugu-core-paper`, `fugu-core-plugin`)
- **BUG-011 [P1 / Wave 2]** `fugu-core-paper/.../CurrencyCore.java:245-275,525-528,708-723`: 残高加算 `balance_minor + ?` が 64bit overflow で SQLite `REAL` 化し整数台帳と乖離。→ writer TX 内で `Math.addExact` 計算し overflow 拒否。
- **BUG-012 [P1 / Wave 2]** `fugu-core-paper/.../SingleWriterSqliteEngine.java:53-63,81-93,145-156`: `close()` が即 interrupt し `runLoop` が `InterruptedException` で即 break → キュー残留タスクの Future が永久未完了。→ 新規受付停止後 interrupt せず drain 完了、破棄時は全 Future を例外完了。
- **BUG-013 [P1 / Wave 4]** `fugu-core-plugin/.../FuguCorePlugin.java:217-229`, `CompanionHandshakeListener.java:54-60`: `companion-required=true` 設定を 228 行で強制 `false` 化し全クライアント素通し。→ 未配線なら黙って `false` 化せず fail-closed 拒否。

### Trade / Auction / ServerShop / SignShop
- **BUG-014 [P1 / Wave 2]** `fugu-trade/.../TradeService.java:584-630`, `fugu-auction/.../AuctionService.java:744-753,1030-1055`: 物品交付 (`addItem`/enqueue) 後に `replaceDeliver`/`itemDelivered=true` を保存 → 間のクラッシュで再交付複製。→ 交付前ジャーナル／冪等受取トークン化。
- **BUG-015 [P1 / Wave 1]** `fugu-sign-shop/.../ShopListener.java:42-49,91-99,118-140`, `ShopStore.java:277-283`: ダブルチェスト片側のみ登録・保護のため未登録側から第三者が開封/破壊して全在庫奪取可能＋`InventoryMoveItemEvent` 不在でホッパー抜き取り無防備。→ 両ハーフ索引保護＋ホッパー送受拒否。
- **BUG-016 [P1 / Wave 2]** `fugu-server-shop/.../ShopPurchaseService.java:509-535,580-631,800-827`, `InventoryFit.java:88-115`: GUI 売却の `takeFromSlot` 後に非同期報酬が失敗した際、オフラインだと返却せず永久消失。オンラインでも `restoreToSlot` の最終 `addItem` 余剰を破棄。→ 永続返品箱＋leftover 完全保存。
- **BUG-017 [P1 / Wave 2]** `fugu-auction/.../AuctionService.java:486-529,542-579,701-725`: 同一最高入札者が締切直前に増額すると新 hold 前に旧 standing を解除し、締切跨ぎで新 commit が拒否されて旧 hold 未復元→無入札終了。→ 差額/追加 hold 化または新 commit 失敗時の旧 hold 復元。
- **BUG-018 [P1 / Wave 2]** `fugu-sign-shop/.../ShopPurchaseService.java:424-470`: 税が初期 hold 外で交付後に別送金され、失敗しても警告のみで `finish()` → 残高使い切りで税回避。→ 総額 escrow 後に capture 内で net/tax 分割。

### Bags (`fugu-bags`)
- **BUG-019 [P1 / Wave 1]** `fugu-bags/.../BagProtectListener.java:39-60`: 外部コンテナ上段スロットへの `NUMBER_KEY`/`SWAP_OFFHAND` で移動元ホットバー/オフハンドを未検査 → 中身入り袋をチェストへ格納可能 (D-036 突破)。→ 上段宛クリックでも `getHotbarButton()`・offhand を検査。
- **BUG-020 [P1 / Wave 1]** `fugu-bags/.../BagProtectListener.java:99-105`: `onFrame` がメイン手のみ検査しオフハンドの中身入り袋が額縁へすり抜け。→ `event.getHand()` 側のアイテムを検査。

### Gacha & Casino (`fugu-gacha`)
- **BUG-021 [P1 / Wave 2]** `fugu-gacha/.../GachaPullService.java:400-437,940-974`, `GachaSessionStore.java:118-123`: コインガチャ連打で 2 回課金成立後、単一 player key への `beginSession` 上書きで先景品消失。→ hold 前〜session 生成完了まで per-player in-flight lock。
- **BUG-022 [P1 / Wave 2]** `fugu-gacha/.../GachaPullService.java:254-303,952-974`: コインガチャ／コモンチケット購入で `captureHoldAsync` 失敗時に hold を release せず資金塩漬け。→ capture 失敗時 release＋再起動 open-hold 照合。
- **BUG-023 [P1 / Wave 2]** `fugu-gacha/.../GachaPullService.java:669-758,761-765`, `GachaReelGuiListener.java:76-93`: 再抽選課金待機中に Esc で GUI 閉鎖すると session 消去後に capture 完了して返金・再抽選なし没収。別種連打で二重課金。→ 課金前 in-flight 予約＋stale session 補償。
- **BUG-024 [P1 / Wave 2]** `fugu-gacha/.../SlotService.java:295-324,340-354,525-545`: 追加配当 transfer 失敗時に `retryHold(..., release=true)` を呼んで既 release の hold を叩き、配当 transfer が永久欠落。→ 配当完了まで pending 保持し同一 idem key で transfer 再試行。
- **BUG-025 [P1 / Wave 2]** `fugu-gacha/.../BlackjackService.java:36,197-205,538-675`, `CoinflipService.java:174-301`, `FuguGachaPlugin.java:109-137`: BJ/CF が進行中 hold を永続化せず、起動回復も `reason="slot"` 限定で再起動/非 OK 精算後に HELD 資金回収不能。→ hold ID・精算状態永続化＋全 reason 回復スキャン。
- **BUG-026 [P1 / Wave 2]** `fugu-gacha/.../GachaPendingStore.java:48-86`, `GachaSessionStore.java:129-159`, `GachaPullService.java:635-643`: `/gacha claim`・`finalizeSession` が付与後に保存失敗を握り潰し、再起動で景品復活複製。→ atomic 保存＋保存失敗時は呼び出し元へ返し付与を進めない。

### EnchantBridge (`fugu-enchant-bridge`)
- **BUG-027 [P1 / Wave 1]** `fugu-enchant-bridge/.../PlacedEnchantSnapshotListener.java:434-459,465-516`: TNT 等爆発で復元品をドロップしつつ `event.blockList()` から除外/バニラドロップ抑止せず二重ドロップ（中身付きコンテナは中身ごと複製）。→ 爆発専用処理で通常ドロップ抑止・無ドロップ空気化。
- **BUG-028 [P1 / Wave 1]** `fugu-enchant-bridge/.../PlacedEnchantSnapshotListener.java:226-249`: Enderman 持ち上げ (`EntityChangeBlockEvent`, `to==AIR`) で即復元しつつイベント未キャンセル→復元品＋持ち運びブロック分離複製。→ Enderman 持ち上げをキャンセルまたは carriedBlock へ転送。
- **BUG-029 [P1 / Wave 1]** `fugu-enchant-bridge/.../PlacedEnchantSnapshotListener.java:216-224,276-284,394-410`: `isFallingMaterial` に `ANVIL` 系と `DRAGON_EGG` が欠落し、落下時に復元品＋無印 FallingBlock が二重化。→ スナップショット持ち全 FallingBlock へ PDC 転送統一。
- **BUG-030 [P1 / Wave 1]** `fugu-enchant-bridge/.../BindingCurseListener.java:149-163`, `BindingDeaths.java:72-85`: 束縛の最終死亡 (`left <= 0`) で clone だけ呪い解除して破棄し、実ドロップが永久束縛のまま残る。→ 実ドロップ側を解除済み `kept` で置換。
- **BUG-031 [P1 / Wave 1]** `fugu-enchant-bridge/.../BindingCurseListener.java:157-172`: `isSimilar` が個数未比較で別スロットの 1 個スタックを消し 64 個スタックを drop 残留＋keep → 64 個複製。→ 実スロット・個数一致で drop 分離。

### Combat (`fugu-combat`)
- **BUG-032 [P1 / Wave 3]** `fugu-combat/.../MailboxRewards.java:59-65,89-110`, `CombatParticipationService.java:172-185`: オフライン参加者のスキル報酬が Core 失敗時に警告のみで永久消失し、呼出側が `pity=0` 保存。→ 永続 pending 報酬箱へ保存・成功まで pity 未確定。
- **BUG-033 [P1 / Wave 3]** `fugu-combat/.../CombatParticipationService.java:129-137`: `EntityRemoveEvent.Cause.UNLOAD` で貢献台帳を削除→チャンク再読込後の討伐で全員無報酬。→ `Cause.UNLOAD` では削除しない。
- **BUG-034 [P1 / Wave 3]** `fugu-combat/.../SkillService.java:645-648,837-857`: `victim.damage(...)` のキャンセル・無敵成否を見ず無条件 Soul 加算→保護対象への 0 ダメで無限 Soul 稼ぎ。→ `EntityDamageByEntityEvent` MONITOR `ignoreCancelled=true` 成立時のみ加算。
- **BUG-035 [P1 / Wave 3]** `fugu-combat/.../SkillService.java:77,758-782`: Rain AoE の 5 tick タイマーが偶数 500ms バケット内で 2 回発火し Soul 二重発行。→ Rain ごとの最終 AoE 時刻で明示的に 1 回/周期制御。

### RPG (`fugu-rpg`)
- **BUG-036 [P1 / Wave 3]** `fugu-rpg/.../hunt/HuntRewards.java:58-75,80-108`, `HuntService.java:743-775`: Core 非 ACTIVE / 失敗時に「報酬保留」表示のみで永続化せずボス・参加者データを消去→基礎・MVP 報酬永久消失。→ 永続 outbox 保存＋同一 idem key 再送。
- **BUG-037 [P1 / Wave 3]** `fugu-rpg/.../hunt/HuntService.java:653-675,722-778`, `HuntSpawner.java:111-118,146-153`: チャンクアンロード等で `Bukkit.getEntity` が null になると未撃破でも通常報酬付与＋永続ボス残留。→ アリーナチャンク保持＋null は未撃破扱い・無報酬 abort/一時停止。
- **BUG-038 [P1 / Wave 3]** `fugu-rpg/.../hunt/HuntSpawner.java:111-118`, `HuntService.java:222-233,844-866`, `FuguRpgPlugin.java:104-112,163-169`: 異常終了後の再起動で永続ボス・眷属を掃除せず `clearStrays` も hunt-tag を除外→次回 encounter へ混入。→ 起動時・チャンク読込時に孤立 `fugu_hunt_*` を照合掃除。
- **BUG-039 [P1 / Wave 3]** `fugu-rpg/.../hunt/HuntGuardListener.java:58-94,147-153`: 地形保護判定が `hunt.isParticipant(player)` 限定のため非参加者が外からケージ・アリーナ破壊可能。→ 対象ブロックが active arena 内なら参加有無を問わず拒否。
- **BUG-040 [P1 / Wave 3]** `fugu-rpg/.../jobskill/JobSkillVeinListener.java:40-75`: 元ブロック破壊前に最大 24 extra を壊し途中耐久 0 でも継続→素手化で残り鉱石と元ブロックのドロップ消失。→ 次 tick 分割・毎回復耐久/手持ち再検査・耐久 0 で即中断し元ブロック分を保護。

### Villager / Jobs / Minions
- **BUG-041 [P1 / Wave 2]** `fugu-villager-bridge/.../VillagerPurchaseService.java:403-445,462-541`: 村人/レシピ単位の決済直列化不在で最終 1 在庫を複数人へ同時販売（`uses > maxUses`）。→ 村人/レシピ単位の在庫予約原子化・直列化。
- **BUG-042 [P1 / Wave 2]** `fugu-villager-bridge/.../TraderDeliveryService.java:93-130`: `postSourceRewardAsync` の同期 `RuntimeException` 未捕捉で納品物未返却＋`inFlight` 永久ロック。→ try/catch で即返却・`async=false`・ロック解除。
- **BUG-043 [P1 / Wave 1]** `fugu-villager-bridge/.../VillagerBarter.java:213-225` (`TraderDeliveryService.java:69-71,93`, `VillagerPurchaseService.java:186-202`): 同一 Material の複数要求を個別カウントし削除不足も無視→必要素材の半分以下で満額報酬・商品取得。→ Material 単位事前集計＋実削除数検証＆不足時全ロールバック。
- **BUG-044 [P1 / Wave 2]** `fugu-jobs-bridge/.../JobsPaymentBridgeListener.java:150-172`, `JobsPayAccumulator.java:37-46,55-69`: `remainderAfterBatch` が pending を無視し `flush > reconcile` 設定で Jobs 報酬二重支払い。→ 再調整前に必ず drain または pending＋credited 統合照合。
- **BUG-045 [P1 / Wave 2]** `fugu-jobs-bridge/.../JobsPayAccumulator.java:37-46,64-69`, `JobsPaymentBridgeListener.java:362-390`: drain 時点で `credited` 加算し Core 失敗時に戻さず後続 batch 照合で失敗分を消費→報酬消失。→ Core 成功後確定＋失敗額の永続再試行。
- **BUG-046 [P1 / Wave 2]** `fugu-jobs-bridge/.../JobsPaymentBridgeListener.java:264-300,416-451`: gross 送金後の国庫 transfer/burn 失敗を無視して `true` 変換→累進課税回避。→ 税操作を永続 pending 化し同一 idem key で完遂まで再試行。
- **BUG-047 [P1 / Wave 2]** `fugu-minion-bridge/.../MinionBatchRunner.java:202-238`, `SellJournal.java:43-75`: チェスト削除完了後に pending ジャーナル作成→間のクラッシュでアイテム永久消失。→ 削除前に WAL 準備レコード永続化。
- **BUG-048 [P1 / Wave 2]** `fugu-minion-bridge/.../MinionBatchRunner.java:395-453`: `seenChests` が座標のみで所有者を無視し、共有チェストの全売上が走査順先勝ち所有者に帰属。→ 1 チェスト 1 所有者強制または共有検出時 batch 拒否。

### PlayerUX (`fugu-player-ux`)
- **BUG-049 [P1 / Wave 2]** `fugu-player-ux/.../DeathKeepService.java:53-83`, `DeathEscrowStore.java:44-47,80-90,116-126`: 決済待機中の連続死亡・TTL 失効で旧 escrow が close され、決済成功時に返金なしで課金のみ成立。→ `PAYING` escrow を置換・失効除外または失敗時必ず返金。
- **BUG-050 [P1 / Wave 2]** `fugu-player-ux/.../DeathEscrowStore.java:68-90,97-113`: world 未解決で `dropItems()` が警告のみ返るのに呼出側が `markClosed()` して永久消失。→ ドロップ成功まで CLOSE せず再試行保持または永続退避箱へ移送。
- **BUG-051 [P1 / Wave 3]** `fugu-player-ux/.../RtpService.java:11-14,44-70`, `MirrorService.java:36-61`: 課金開始前のみ戦闘判定し、待機中に被弾しても TP 発動。→ `teleport` 直前にオンライン・生存・非戦闘を再検証し不可なら返金。
- **BUG-052 [P1 / Wave 3]** `fugu-player-ux/.../RtpService.java:51-70`, `MirrorService.java:49-60`: 課金後オフラインや他プラグインの TP キャンセル時 (`teleport` 戻り値無視) に返金・CD 解除なし。→ オフライン・`teleport()==false` で返金＋CD 解除。
- **BUG-053 [P1 / Wave 3]** `fugu-player-ux/.../SafeGroundSearch.java:26-29,34-50`, `RtpService.java:31-43,63`: `LAVA`/`MAGMA` と liquid のみ除外し `FIRE`・着火 `CAMPFIRE`・`CACTUS`・`WITHER_ROSE` を安全地点として通す。→ 危険ブロック拒否リストを足元・頭上・地面へ追加。

### Soundboard / DiscordHub / CompanionBridge
- **BUG-054 [P1 / Wave 4]** `fugu-soundboard/.../DiscordSoundImporter.java:327-340`: 2 MiB 制限が `BodyHandlers.ofFile` 全量書込後チェックで無制限ディスク消費 DoS。→ Content-Length 事前拒否＋上限+1 byte ストリーム打切り。
- **BUG-055 [P1 / Wave 4]** `fugu-soundboard/.../DiscordSoundImporter.java:213-235`: 再取込失敗時 232 行が既存正常 `discord_<id>.ogg` まで `deleteIfExists` し manifest 整合破損。→ 一時 Ogg へ変換し成功後のみ atomic move 置換。
- **BUG-056 [P1 / Wave 4]** `fugu-soundboard/.../DiscordSoundImporter.java:82-85,132-133`, `FuguSoundboardPlugin.java:72`, `ResourcePackBuilder.java:24-32`: import 完了処理がメインスレッドで全 Ogg 同期読込・ZIP 圧縮しサーバー停止。→ ZIP 生成を非同期ワーカーへ移し差替のみメインスレッド化。
- **BUG-057 [P1 / Wave 4]** `fugu-discord-hub/.../FuguDiscordHubPlugin.java:201-213,263-299`: `link-required=true` でも DiscordSRV 未接続＆許可リスト空ならゲート未登録で未連携ログイン許可・attach 後も既存在席者を未再評価。→ 未準備を fail-closed deny で起動時からゲート登録＋attach 時全員再評価。
- **BUG-058 [P1 / Wave 4]** `fugu-discord-hub/.../summary/ChatSummaryService.java:96,125-130,141-150`: `/matome` がレート制限判定前にメインスレッド同期 `Files.readAllLines` 実行し連打ディスク DoS。→ `rate.tryAccept` を先頭へ移動＋ログ読込を非同期化。
- **BUG-059 [P1 / Wave 4]** `fugu-companion-bridge/.../ConfigurationHandshakeGate.java:66-74,91-108`: `HelloC2S.serverNonce` を検証せずゼロや過去 nonce リプレイを受理。→ 接続ごとの発行 nonce と完全一致必須化＋1 回消費。

### AI Proposal / Controller / Preflight / Identity / Audit
- **BUG-060 [P1 / Wave 4]** `fugu-economy-proposal-worker/.../EconomyProposalWorkerMain.java:42,56-69,94-96,681-687`: 既定秘密 `dev-only-change-me` や空 `--secret ""` を起動時拒否せず認証通過。→ `ProposalSecretPolicy` 相当を共有し空・既定秘密を起動時拒否。
- **BUG-061 [P1 / Wave 4]** `fugu-proposal-bridge/.../OracleApplier.java:39-45,149-150`, `ProposalSchemaValidator.java:144-156`: bootstrap 中の `Double.MAX_VALUE / Double.MIN_VALUE` が `Infinity` → `Math.round` で `Long.MAX_VALUE` (`~9.22e16`) 飽和して有限価格適用。→ 各段階 finite/上下限検査（または BigDecimal 化）。
- **BUG-062 [P1 / Wave 4]** `fugu-proposal-bridge/.../ProposalInbox.java:31,126-140`, `FuguAiCommand.java:319-332`, `OracleApplier.java:59-65`, `PriceOracleCore.java:397-465`: 適用済み管理がメモリのみで DB も `proposal_id` 非 UNIQUE → 再起動後に同一署名提案を二重適用可能。→ Core TX 内で `(deployment_id, proposal_id)` 一意消費記録を永続化。
- **BUG-063 [P1 / Wave 4]** `fugu-controller/.../LifecycleController.java:71-103,139-146`: `markTransition` が epoch 未検査で古い処理が新 epoch を `ACTIVE_READY` へ上書き。→ `WHERE id=1 AND control_epoch=?` 付き更新にし 0 行時は `STALE_CONTROL_EPOCH`。
- **BUG-064 [P1 / Wave 4]** `fugu-controller/.../LifecycleController.java:74-115`, `fugu-identity-registry/.../IdentityRegistry.java:63-109`, `fugu-audit-sink/.../AuditSink.java:40-73`: 単一 JDBC Connection を無同期共用しスレッド間で TX 境界・rollback・autoCommit が混入。→ インスタンス内排他＋操作単位 Connection / `BEGIN IMMEDIATE` / busy timeout。
- **BUG-065 [P1 / Wave 4]** `fugu-preflight/.../PreflightVerifier.java:142-145`, `PlatformManifestHasher.java:73-91`: `resolvedShaById` が pinned 64 hex SHA-256 まで無条件上書きし別 content で deployment_id 通過。→ `COMPUTE_AT_PREFLIGHT` 宣言時のみ resolved を採用。
- **BUG-066 [P1 / Wave 4]** `fugu-controller/.../LifecycleController.java:152-175,178-199`: state seed と watermark seed が別 auto-commit で途中クラッシュすると `controller_state missing` で DB 恒久破損。→ 単一 TX 化または独立した `INSERT OR IGNORE` で冪等補修。

### Raid & Backpack Jukebox Cross-Plugin
- **BUG-067 [P1 / Wave 2]** `fugu-raid/.../RaidRunService.java:936-944,1267-1289`, `RaidSettlementPlanner.java:305-316`, `OperationCoordinator.java:106-114`: 部分郵便ロールバック後の再抽出で同一 slot idem キーを再利用→同内容補充は replay OK で消失、別内容は `IDEMPOTENCY_CONFLICT` 固着。→ 元取引の同一再試行のみ旧 key・内容変化時は新 attempt key 発行。
- **BUG-068 [P1 / Wave 1]** `fugu-raid/.../RaidDeathListener.java:29-43`, `fugu-jukebox/.../BackpackProtectionListener.java:504-518`, `BackpackService.java:572-592`: `onPlayerDeath` に `ignoreCancelled=true` がなく、Raid LOW が死亡キャンセルしても背負い JB を `RECOVERY` へ剥奪。→ `ignoreCancelled = true` 追加。
- **BUG-069 [P1 / Wave 1]** `fugu-trade/.../TradeListeners.java:28-29,85-88,168-209`, `TradeService.java:302-307`, `fugu-jukebox/.../BackpackProtectionListener.java:348-398`, `BackpackService.java:372-386`: TradeListener (NORMAL) が Jukebox 防御 (HIGH) より先に背負い JB をエスクロー受入 → `/jb backpack` 再発行で 2 実体化＆相手側 wrong-owner 消失。→ Trade 受入 validation で `fugu_jb_instance` PDC を拒否。
- **BUG-070 [P1 / Wave 1]** `fugu-auction/.../AuctionService.java:217-249,1030-1059`, `BagSoftDep.java:49-57`, `fugu-jukebox/.../BackpackService.java:372-386`: `/auction sell` が背負い JB を出品受入 → 再発行で 2 実体化＆落札者側 wrong-owner 消失。→ Auction 出品受入でも `fugu_jb_instance` PDC を拒否。

### EnchantBridge 残領域（Sweep 9: `fugu-enchant-bridge`）
- **BUG-104 [P1 / Wave 1]** `fugu-enchant-bridge/.../DurabilityEnchantListener.java:24-41`, `UnbreakingDurability.java:60-76,84-100`: 拡張耐久装備の残耐久が `<= baseMax` へ到達するとレガシー再スケール（`fraction = baseMax/baseMax = 1.0`, `newDamage = 0`）が誤発火し耐久全回復して永久破壊不能化。→ 1 回限りマイグレーションフラグを導入し通常更新は常に `remaining / oldMax` を使う。
- **BUG-105 [P1 / Wave 1]** `fugu-enchant-bridge/.../InfinityItemListener.java:39-75,149-173`: Infinity 付きシュルカーボックス等の `BlockStateMeta` コンテナを設置すると、中身入りコンテナをワールド配置しつつ中身ごと手元へ複製返却し 1 回使用で 27 スタック丸ごと増殖。→ コンテナ/中身保持 `BlockStateMeta` を Infinity 設置返却対象から除外。
- **BUG-106 [P1 / Wave 1]** `fugu-enchant-bridge/.../EnchantHands.java:27-32,124-128`, `EnchantSoftCaps.java:101-104`: `soft-cap=0` (`Integer.MAX_VALUE`) 時に `(int) prod` の狭小キャストが overflow（例: 両手 Lv65,536 で `2^32 -> 0` に消失または負値化）。→ キャスト前に `Math.min(Integer.MAX_VALUE, prod)` で飽和し `gearPower` も統一。
- **BUG-107 [P1 / Wave 1]** `fugu-enchant-bridge/.../ToolEnchantListener.java:281-316`: Silk Touch 手動ドロップを `HIGH` 優先度で生成するため、`HIGHEST` の領域保護プラグインが `BlockBreakEvent` をキャンセルしてもドロップだけ発生し無限ブロック複製。→ `MONITOR` かつ `!isCancelled()` 確定後にドロップ生成。

### Core 基盤＆配送（Sweep 10 / 15: `fugu-core-paper`, `fugu-core-plugin`）
- **BUG-109 [P1 / Wave 2]** `fugu-core-plugin/.../FuguCorePlugin.java:1671,1689,1713-1722`, `fugu-core-paper/.../DeliveryCore.java:70-77`: `/fugu claim` が `addItem`→`player.saveData()`→`completeClaim` の順で進み、`saveData()` 後〜`completeClaim` COMMIT 前にクラッシュすると `AVAILABLE / CLAIMING` のまま残り、再開時の `/fugu claim` が既存交付を照合せず再度 `addItem` して 2 倍複製。→ 交付アイテム/playerdata 配送ジャーナルへ `claimAttemptId` を記録し、`CLAIMING` 再開時は照合完了まで再付与禁止。
- **BUG-134 [P1 / Wave 2]** `fugu-core-plugin/.../FuguCorePlugin.java:1713-1727`: `saveObserved=true` 後に `completeClaim(..., true, true)` が非 OK/非 CLAIMED を返した際、1726 行がメモリ上の `removeItem()` のみ実行し `player.saveData()` で削除を永続化しないため、次自動保存前クラッシュでディスク上の品＋DB 未完了状態から複製成立。→ 削除後の永続保存確認または pending 照合を必須化。
- **BUG-135 [P1 / Wave 2]** `fugu-core-paper/.../ControlPlane.java:90-111,120-131`, `SingleWriterSqliteEngine.java:98-106`: `adoptTx()` が `COMMIT` 完了前に `adopted` と `localState` を個別 `AtomicReference` へ公開するため、COMMIT 失敗/ROLLBACK 後もメモリ上だけ未コミット epoch・`ACTIVE` が残留し、通常時も新 context＋旧 state の非原子区間が生じる。→ 両者を単一不変 snapshot 化し COMMIT 成功後のみ公開。
- **BUG-136 [P1 / Wave 2]** `fugu-core-paper/.../AdmissionGate.java:39-59`, `FuguCore.java:92-101`: `admit()` が `effectiveState()` と `requireAdopted()` を分離取得し、`FuguCore.controlPlaneView` が writer ロック外で `setControllerDesired()` を呼ぶため、MAINTENANCE 遷移中に新契約を ACTIVE と誤許可・古い呼び出しが desired を上書き可能。→ context/localState/desired を同一不変 snapshot かつ writer 順序内で一体管理。
- **BUG-137 [P1 / Wave 2]** `fugu-core-paper/.../PriceOracleCore.java:260-277,289-292,320-339,494-499`: `refreshCatalogQuietly()` 失敗時に `catalogWarm=false` だけ設定して古い `catalogCache` を残す一方、`getQuote()` が `catalogWarm` より先に `catalogCache.get()` を返すため、apply/reset 後も旧価格を恒久返却。→ `catalogWarm` 確認前ヒット廃止＋失敗時キャッシュ即時無効化。
- **BUG-138 [P1 / Wave 2]** `fugu-core-plugin/.../FuguVaultEconomy.java:92,112,139,291-305,312-326`: `resolveUuid()` が未キャッシュ名に対し `Bukkit.getOfflinePlayer(playerName)` を同期実行（必ず失敗する `refuseWrite` でも実行）し、オンラインモードでメインスレッド同期 Mojang HTTP 停止を引き起こす。また `name==null` の `OfflinePlayer` を UUID 文字列経由で `getBalance(String)` へ渡し誤 UUID を生成。→ オンライン/キャッシュ済みのみ参照し未キャッシュ名は即未解決扱い、OfflinePlayer は直接 UUID を参照。

### Market / Gacha Slot / Raid 残領域（Sweep 11〜13: `fugu-market`, `fugu-gacha`, `fugu-raid`）
- **BUG-112 [P1 / Wave 2]** `fugu-market/.../FxHttp.java:27`: `BodyHandlers.ofString` に応答バイト上限がなく、過大 HTTP 200／chunked 応答で Paper JVM が OOM。→ `Content-Length` 事前拒否＋`ofInputStream` で厳密上限打切り。
- **BUG-116 [P1 / Wave 2]** `fugu-gacha/.../SlotSitBridge.java:56-58,71-74`, `SlotMachineManager.java:393-413,427-434,451-464,502-515`: `isSitting` が任意の乗り物（ボート/トロッコ等）を着席扱いし、`occupy` が旧筐体を解放せず `occupantToMachine` を上書きするため、A 着席→B クリックや乗物利用で A を永久ロック＆離れた場所から遠隔 `/slot` 可能。→ 対象筐体シートへの実着席検証・1 人 1 台原子解放・スピン時距離/着席再検証。
- **BUG-119 [P1 / Wave 3]** `fugu-raid/.../RaidCommand.java:147-175,200-217`, `RaidWorldService.java:226-243,361-409`, `fugu-raid/src/main/resources/plugin.yml:15-17`: 全員既定付与の `fugu.raid.use` で非 OP が `/raid test <seed>` をクールダウンなし連打でき、進行中ビルド中断 (`onSupersede`) と無制限マップ再生成 DoS が可能。→ seed 指定/再生成は `fugu.raid.admin` 限定または supersede 禁止。
- **BUG-120 [P1 / Wave 3]** `fugu-raid/.../RaidBuildGuardListener.java:29-58`, `RaidWorldService.java:892-906,944-952`: `PLACING` 保護が `EntityExplode`/`BlockExplode`/`BlockPistonExtend`/`Retract` を遮断せず事前掃除も着火 TNT を残すため、配置途中にマップを破壊しつつ `READY` 確定可能。→ `PLACING` 中の爆発・ピストン全遮断＋事前着火爆発物パージ。

### MediaGateway (非 Jukebox)＆Companion（Sweep 14: `fugu-media-gateway`, `fugu-companion-client`, `fugu-companion-fabric`）
- **BUG-124 [P1 / Wave 4]** `fugu-media-gateway/.../MediaGatewayMain.java:680,820,1261-1280`: `/packs/` にのみある request deadline watchdog が `/v1/token`・`/v1/upload` に欠落し、8 本の低速 POST（または 24 本の低速アップロード）で全制御/ストリームスレッドが永久枯渇する DoS。→ 全 `/v1` ハンドラの body 読込前に絶対期限 watchdog を付与。
- **BUG-125 [P1 / Wave 4]** `fugu-media-gateway/.../AssetStore.java:150-159`: `consumedJti` が 100,000 件到達で `.clear()` 全消去するため、TTL 内の既消費ワンタイム upload/read トークンが決定的にリプレイ可能。→ JTI ごとに `exp` を保持し期限切れのみ掃除、`.clear()` 廃止、満杯時は fail-closed 拒否。
- **BUG-126 [P1 / Wave 4]** `fugu-media-gateway/.../AssetStore.java:28-30,150-159`, `MediaGatewayMain.java:547-553`: `consumedJti` がメモリ保持のみで、TTL 内の MediaGateway 再起動により既消費ワンタイムトークンをリプレイ可能。→ 成功応答前に `JTI + exp` を永続化し起動時/定期で期限切れ掃除。
- **BUG-127 [P1 / Wave 4]** `fugu-media-gateway/.../GifPreview.java:42-50,59-86`, `GatewayActions.java:174-175`: GIF の Logical Screen 寸法のみ検査し各フレーム `ImageDescriptor` の幅/高さを未検査のまま `reader.read(i)` するため、`1x1` 画面＋`65535x65535` フレームの GIF Image Bomb で未捕捉 OOM。→ フレーム毎に `ImageDescriptor` 寸法・オフセットおよび累積デコード画素/時間上限を検証。
- **BUG-128 [P1 / Wave 4]** `fugu-companion-client/.../media/MediaUploadClient.java:53-56,82-85,108-111`: upload/issueToken/fetchAssetMeta の全 3 応答経路で無制限 `readAllBytes` を使用し異常応答でクライアント OOM。→ `Content-Length` 事前検査＋`readNBytes(limit + 1)`＋`finally { disconnect(); }`。
- **BUG-129 [P1 / Wave 4]** `fugu-companion-fabric/.../media/MediaPreviewClient.java:168-178`, `MediaPreviewController.java:22-29,46-48,85-87`, `InlineThumbs.java:65-71,781-817`: 20 秒の read timeout のみで総合期限がなく、19 秒毎 1 バイトの低速配信で `BUSY=true` と単一サムネイル読込スレッドが永久固着。→ 単調増加クロックの総合期限を設け超過時 `disconnect()`。

### 運用・デプロイ・テスト・インストーラ PS1（Sweep 16: `distribution/scripts`）
- **BUG-145 [P1 / Wave 4]** `distribution/scripts/stage-prod-26.2.ps1:137-149` (139 行): `artifacts.lock.json` の `localPath` エントリで `sha256` が欠損または 64 hex 以外だと `continue` で存在確認もハッシュ照合も丸ごとスキップする fail-open。→ 欠損・不正 `sha256` は即 `throw`。
- **BUG-146 [P1 / Wave 4]** `distribution/scripts/stage-prod-26.2.ps1:257-258,549-558`: 外部 `powershell -File` 実行 (`controller-set-desired.ps1`, `build-gacha-resourcepack.ps1`) 直後に `$LASTEXITCODE` を確認せず、失敗しても旧 `desired-state.json` や旧 `FuguGachaTickets.zip` のままステージ続行。→ 両箇所に `$LASTEXITCODE -ne 0` 即 `throw` を追加（ZIP は一時生成後置換）。
- **BUG-147 [P1 / Wave 4]** `distribution/scripts/stage-prod-26.2.ps1:476-484,564-581`: `QuickShop-Hikari/config.yml` と `FuguGacha/config.yml` を `-Encoding UTF8` なしの `Get-Content`（日本語 Windows PS5.1 で CP932 誤読→文字化け）で読み `Set-Content -Encoding UTF8`（UTF-8 BOM 付与）で書き戻す。→ UTF-8 読み込み＋`UTF8Encoding($false)` BOM なし書き込みへ統一。
- **BUG-148 [P1 / Wave 4]** `distribution/scripts/stage-prod-26.2.ps1:215-221,286,369,379,415,496,534,595,603,649,657`: 全 worktree 共有の `%LOCALAPPDATA%\Temp\fugu-build` から更新時刻最新 JAR を拾うため、`-SkipBuild` や他 worktree ビルド後に別ブランチの JAR を誤ステージ（Companion 以外は `-sources`/`-javadoc`/`-plain` 除外も欠落）。→ worktree 固有出力先またはビルド結果の明示パス・ハッシュ照合化。
- **BUG-149 [P1 / Wave 4]** `distribution/scripts/live-test.ps1:73-85,160-173,293-345,580-587,834`: `#Requires -Version 5.1` のスクリプト内で日本語リテラル `"コピー"` を直接使用（BOM なし UTF-8 時に CP932 文字化けで一致不能）、さらに Paper 起動は相対 `-jar paper.jar --nogui`＋`-WorkingDirectory` のため `Win32_Process.CommandLine` にディレクトリパスが含まれず 166/311 行の本番プロセス判定が機能しない。→ `stage-prod-26.2.ps1` 同様の UTF-8 バイト列検出＋実行元ディレクトリ/絶対パス識別へ統一。
- **BUG-150 [P1 / Wave 4]** `distribution/scripts/live-test.ps1:347-390,650-671,788-795`: `ops.json` が未作成の新規環境で無条件 `Get-Sha256`/`Copy-Item` して即クラッシュし、マーカーにも元存在フラグがないためテスト中に新規生成された `ops.json` を復元時削除できず OP 情報が残留し得る。→ `OriginalOpsExists` を記録し不在時は復元時削除・存在時のみハッシュ照合。
- **BUG-151 [P1 / Wave 4]** `distribution/scripts/live-test.ps1:450-456`: `& $tailscale serve status 2>&1 | Out-String` が `$ErrorActionPreference = "Stop"` 下で任意の stderr 出力で即異常終了する一方、`$LASTEXITCODE` 未確認のため非ゼロ終了でも標準出力が非一致なら公開判定を fail-open 通過。→ 一時的に `Continue` で出力取得し `$LASTEXITCODE -ne 0` は fail-closed `REFUSAL`。
- **BUG-152 [P1 / Wave 4]** `distribution/scripts/build-client-installer.ps1:147-166`: `C:\fugu-work\gradlew.bat` が存在すると `$Root` ではなく `C:\fugu-work` で `:fugu-companion-fabric:jar` をビルドし、現在 worktree の変更と無関係な別ブランチの Companion を同梱してしまう。→ 常に `$Root` でビルドし出力も repo 固有パスから取得。
- **BUG-153 [P1 / Wave 4]** `distribution/scripts/build-client-installer.ps1:141-145,168-169,339`: `payload/mods` の旧 JAR を清掃せず `mods\*` を丸ごと ZIP へコピーするため、`pins.json` でファイル名/版更新すると新旧 2 本の Mod JAR が同梱されプレイヤーの Fabric クライアントが重複 Mod クラッシュ。→ `pins.json` 明示ファイルのみステージし最終 ZIP 内 Mod 一覧を検証。
- **BUG-154 [P1 / Wave 4]** `distribution/scripts/build-client-installer.ps1:61-71,141-145,177-179`: `Save-Url` が `$Dest` へ直接ダウンロードしてから `Assert-Sha256` するため、ハッシュ不一致・中断時の汚染ファイルがディスクに残留し、次回 `-SkipDownload` 実行で検証を迂回してそのまま ZIP/`.mrpack` に同梱可能。→ 一時ファイルへ DL→SHA256 合格後に atomic move、`-SkipDownload` 時も既存 pin ハッシュ検証必須。

---

## [P2] 中優先度欠陥（49 件: `BUG-071`〜`BUG-099`, `BUG-108`, `BUG-110`〜`BUG-111`, `BUG-113`〜`BUG-115`, `BUG-117`〜`BUG-118`, `BUG-121`〜`BUG-123`, `BUG-130`〜`BUG-131`, `BUG-139`〜`BUG-143`, `BUG-155`〜`BUG-156`）

| ID | Wave | モジュール / 根拠 | 問題要約と修正方針 |
|---|---|---|---| 
| `BUG-071` | W2 | `fugu-core-plugin/.../OnlineBonusService.java:56,132-152,170-179` | 報酬単価の負値・乗算 overflow で未付与のまま受給消費。→ 単価 `>=0` 検証＋`Math.multiplyExact`。 |
| `BUG-072` | W2 | `fugu-trade/.../TradeService.java:80-99` | 回復ループの `return` 誤記で 2 件目以降と pending 配達全スキップ。→ `return` を `continue` へ修正。 |
| `BUG-073` | W2 | `fugu-sign-shop/.../ShopPurchaseService.java:72-81,150-158`, `ShopTax.java:18-23`, `SignShopPlugin.java:346-364` | 高額価格の税乗算 `Math.multiplyExact` overflow 未捕捉で `inFlight` 永久ロック。→ 価格上限・overflow 耐性税計算＋`finally` 解除。 |
| `BUG-074` | W1 | `fugu-bags/.../BagProtectListener.java:99-105` | `onFrame` が Entity 種別未確認で中身入り袋を持つと村人右クリック等まで全キャンセル。→ `ItemFrame`/`GlowItemFrame`（＋必要なら `ArmorStand`）に限定。 |
| `BUG-075` | W2 | `fugu-gacha/.../CasinoWagerGate.java:120-129`, `CasinoWagerBook.java:148-174` | 日次賭け保存失敗無視で再起動時に日次上限巻き戻し。→ atomic 保存＋失敗時 fail-closed。 |
| `BUG-076` | W2 | `fugu-gacha/.../GachaTicketShopStore.java:32-45`, `GachaPullService.java:303-320` | コモンチケット日次購入数保存失敗無視で再起動時 5 枚上限回避。→ atomic 保存＋失敗時購入停止。 |
| `BUG-077` | W1 | `fugu-enchant-bridge/.../BindingCurseListener.java:89-119` | `NUMBER_KEY`/`SWAP_OFFHAND` で束縛品をチェストへ格納可能。→ hotbarButton・offhand 側も検査。 |
| `BUG-078` | W1 | `fugu-enchant-bridge/.../BindingCurseListener.java:135-147` | 通常ストレージ枠の束縛品が死亡カウント・keep 対象外。→ storage/extra 枠も重複なく走査。 |
| `BUG-079` | W1 | `fugu-enchant-bridge/.../CraftEnchantMath.java:10-19`, `CraftEnchantListener.java:64-67` | クラフト合算 int overflow で真レベル 1 巻き戻り。→ `long` 合算＋`Integer.MAX_VALUE` 飽和。 |
| `BUG-080` | W1 | `fugu-enchant-bridge/.../PlacedVehicleSnapshotListener.java:39-60` | ディスペンサー設置ボート/トロッコが `player==null` でスナップショット未保存→無印化。→ 実 ItemStack から非プレイヤー設置も PDC 保存。 |
| `BUG-081` | W3 | `fugu-combat/.../CombatDamageListener.java:54-76,95-110` | 全 Projectile をクロスボウ扱い＆直接クロスボウ殴打にも遠距離補正。→ 発射武器識別＋近接/射撃分離。 |
| `BUG-082` | W3 | `fugu-combat/.../SkillService.java:45-47,309-314,507-508,678-696` | Backstep/Ult 一時 Map が quit/期限切れで未回収蓄積。→ quit 時 `clearPlayer`＋tick 期限掃除。 |
| `BUG-083` | W3 | `fugu-mob-bridge/.../RainbowMobHandler.java:114-188` | 永続 Rainbow mob の RGB タスク・Display がチャンク再読込/再起動で喪失。→ ChunkLoad/onEnable で再 attach。 |
| `BUG-084` | W3 | `fugu-combat/.../SoulService.java:33-37`, `SoulMath.java:14-18` | Soul 加算 int overflow で 0 消失。→ `long` 飽和加算へ変更。 |
| `BUG-085` | W3 | `fugu-combat/.../SkillForgeService.java:55-60`, `CombatPlayer.java:66-72` | 分解時の証加算 int overflow で素材消失＋全証 0。→ `long` 飽和加算＋除去前確定。 |
| `BUG-086` | W3 | `fugu-mob-bridge/.../CrazyPackSpawner.java:44,105-117` | pack 冷却 Map の期限切れ未削除で無制限蓄積。→ tick で期限切れ `removeIf`。 |
| `BUG-087` | W3 | `fugu-rpg/.../hunt/HuntGuardListener.java:96-105`, `HuntService.java:76-78,123-143`, `JobSkillService.java:72-99` | コマンド TP でケージ脱出＆hunt 版スキル外部使用。→ 参加者のアリーナ外 world TP 拒否または離脱処理。 |
| `BUG-088` | W3 | `fugu-rpg/.../AttackReachService.java:68-97`, `AttackReachListener.java:26-69` | インベントリ移動・drop・剣破壊で ATK05 剣リーチ補正が残留/未適用。→ Click/Drag/Drop/ItemBreak を次 tick 再適用へ接続。 |
| `BUG-089` | W3 | `fugu-rpg/.../catchup/CatchUpListener.java:93-136`, `CatchUpLedger.java:58-64`, `FuguRpgPlugin.java:176-181` | 進捗保存が正常終了限定でクラッシュ時ロールバック→追いつきボーナス再受給。→ 短周期 atomic 永続化。 |
| `BUG-090` | W2 | `fugu-villager-bridge/.../TraderSellService.java:252-271,284-302,309-327` | 売却失敗返却で `new ItemStack` 再生成し耐久新品化・メタ消失。→ 実除去 ItemStack の clone を保持して返却。 |
| `BUG-091` | W2 | `fugu-villager-bridge/.../TraderSellService.java:309-327`, `TraderDeliveryService.java:245-252` | オフライン失敗返却が地面ドロップ（5 分デスポーン・盗難）。→ 永続返却 mailbox へ退避。 |
| `BUG-092` | W4 | `fugu-soundboard/.../SoundboardCommand.java:50-55`, `DiscordSoundImporter.java:34,72-75` | コマンド毎に `new DiscordSoundImporter` し排他 `AtomicBoolean` 無効化。→ plugin 共有インスタンス/共有フラグ化。 |
| `BUG-093` | W4 | `fugu-media-bridge/.../MediaCommand.java:231-237`, `AssetRegistry.java:34-35` | 不正 assetId の `/media info` で `ConcurrentHashMap.get(null)` NPE。→ canonical null 時はエラー返却。 |
| `BUG-094` | W4 | `fugu-proposal-bridge/.../FuguAiCommand.java:294-302,325-329` | 承認待ち PENDING を適用済みと同等 `true` 返し dirty target 消去。→ 実適用・NO_CHANGE 成功時のみ clear。 |
| `BUG-095` | W4 | `fugu-proposal-bridge/.../FuguAiCommand.java:473-483,658-683`, `ProposalInbox.java:83-87` | 自動適用失敗後に approve 可と案内するが `APPLY_FAILED` は terminal。→ retry 遷移実装または案内修正。 |
| `BUG-096` | W4 | `fugu-preflight/.../PreflightVerifier.java:107-127` | SHA-256 shape 検査が長さ 64 のみで optional artifact の非 hex 通過。→ `[0-9A-Fa-f]{64}` 厳格検査。 |
| `BUG-097` | W4 | `fugu-preflight/.../PreflightVerifier.java:56-62` | `Number.intValue()` で `schema_version=1.5` 等を 1 と誤認。→ 厳密整数 1 のみ受理。 |
| `BUG-098` | W4 | `fugu-economy-proposal-worker/.../EconomyProposalWorkerMain.java:82,99-118,138` | read timeout 不在＋body 読込前 semaphore 取得で Slowloris 2 本による永久 BUSY。→ deadline 設定＋body 完了後 permit 取得＋有界プール。 |
| `BUG-099` | W4 | `fugu-economy-proposal-worker/.../EconomyProposalWorkerMain.java:357-364` | 診断 JSON が既存ファイル直接 truncate 書込でクラッシュ破損。→ 一時ファイル書込＋fsync＋`ATOMIC_MOVE`。 |
| `BUG-108` | W1 | `fugu-enchant-bridge/.../InfinityItemListener.java:116-145` | バケツイベントで変換後アイテム `event.getItemStack()`（メタなし）を検査するため Infinity バケツが常に不発。→ `event.getHand()` 入力側を検査し `setItemStack` へ PDC/使用回数を伝播。 |
| `BUG-110` | W2 | `fugu-core-plugin/.../LoginRewardService.java:231-233,258-277,288-305` | `recordClaim` COMMIT 後〜`tryMilestone` 前にクラッシュすると同日再請求が `ALREADY` で終了しマイルストーン（例: 30 日 Epic）付与が次回別日請求まで欠落。→ `ALREADY` 分岐でも決定的冪等キーで未達マイルストーンを再評価。 |
| `BUG-111` | W2 | `fugu-core-paper/.../DailyChallengeCore.java:227-239`, `fugu-core-plugin/.../DailyChallengeService.java:422-446` | `progress + delta` の `int` 加算が負値 overflow し Core で DB CHECK 違反・Service flush で 0 へ退行。→ `long` 化 (`Math.min((long) targetN, (long) progress + delta)`)。 |
| `BUG-113` | W2 | `fugu-market/.../MarketMath.java:43`, `MarketBook.java:618-624` | 過大購入額で `unitsForCost()` の `Math.multiplyExact` が未捕捉 `ArithmeticException` 送出。→ 注文受付時に overflow 捕捉し `AMOUNT` 拒否へ変換＋設定上限導入。 |
| `BUG-114` | W2 | `fugu-market/.../MarketBook.java:161-165,609-616,657,756-764` | `cost + amount > cap` / `used + profit > cap` の素 `long` 加算が負値ラップしポジション・利益上限を突破。→ `amount > cap - cost` 等の減算比較と `Math.addExact` 集計へ変更。 |
| `BUG-115` | W2 | `fugu-market/.../MarketSettings.java:119-125` | `value * 100` (`multiplyExact`) の未捕捉 `ArithmeticException` で `MarketEconomy` 起動自体が失敗。→ `value > Long.MAX_VALUE / 100` を事前拒否し既定値フォールバック。 |
| `BUG-117` | W2 | `fugu-gacha/.../SlotMachineListener.java:145-165`, `SlotMachineManager.java:171-175,265-284,670-679` | 可燃/可動な `DARK_OAK_STAIRS` スロット席に対する `BlockPistonExtend`/`Retract`・`BlockBurn` 保護が欠落し非管理者が席を破壊・孤立 Display 残留可能。→ `isProtected` 対象のピストン・燃焼をキャンセル。 |
| `BUG-118` | W2 | `fugu-gacha/.../SlotMachineListener.java:121-143`, `SlotMachineManager.java:342-356,451-471,502-515,557-565` | 死亡・強制降車・テレポートで `vacate` されず定期掃除もオフラインのみ検査のため筐体占有ロック＆遠隔スピンが継続。→ 死亡/降車/TP/リスポーン時 `vacate`＋定期/スピン前着席検証。 |
| `BUG-121` | W3 | `fugu-raid/.../RaidWorldService.java:411-428,1256-1267`, `RaidBuildLifecycle.java:144-154` | `/raid leave` が `teleportPlayer()` 戻り値確認前に帰還先を消費するため、TP キャンセル時にレイド内へ取り残されたうえ元帰還先も喪失。→ `teleport==true` 確認後にのみ消費（失敗時復元）。 |
| `BUG-122` | W3 | `fugu-raid/.../RaidBlockBatcher.java:72-88`, `PaperRaidBlockApplier.java:79-88` | 初回 `stepTick()` が 3ms 予算を見ずに全編集分 `preflightBlockData(plan.edits())` を 1 tick 同期実行し大レイアウトでメインスレッドスパイク。→ preflight フェーズも tick 予算分割。 |
| `BUG-123` | W3 | `fugu-raid/.../RaidElevatorService.java:144-174` | エレベーター着地安全判定が `isPassable()` のみで `FIRE`/`LAVA`/`WATER` を安全着地先として受理。→ `AIR`（または明示安全 allowlist）限定にし液体・火・危険ブロックを拒否。 |
| `BUG-130` | W4 | `fugu-companion-fabric/.../media/MediaPreviewClient.java:103-112,127-136,172-178,204-205`, `GatewayActions.java:154` | HTTP 200 応答受信後の通信切断も retryable 扱いになり、消費済みワンタイムトークンをフォールバック URL へ再送して `TOKEN_REPLAY` 誤爆。→ `responseReceived` 追跡し応答ヘッダ受信後は `retryable=false`。 |
| `BUG-131` | W4 | `fugu-companion-client/.../media/MediaUploadClient.java:35-37`, `MediaUploadMain.java:25-26` | `upload(Path)` が 2MB 上限検査前に無制限 `Files.readAllBytes` を実行し巨大ファイル指定で CLI が OOM。→ `Files.size` 事前確認＋`readNBytes(MAX + 1)`。 |
| `BUG-139` | W2 | `fugu-core-paper/.../MigrationRunner.java:72-95,107-109` | `splitStatements()` が単純 `sql.split(";")` のみで文字列リテラル・コメント・SQLite `CREATE TRIGGER ... BEGIN ...; END` を破壊し将来の該当 migration で起動不能。→ 引用符/コメント/`BEGIN..END` 対応 SQLite statement reader へ置換。 |
| `BUG-140` | W2 | `fugu-core-plugin/.../FuguVaultEconomy.java:169,189,328-334` | `nameOf(OfflinePlayer)` が `name==null` かつ `uuid==null` で `getUniqueId().toString()` の NPE を送出し「例外非送出」契約違反。→ null UUID ガードを追加し通常 `FAILURE` 返却。 |
| `BUG-141` | W2 | `fugu-core-paper/.../PriceOracleCore.java:450-463,590` | 監査ログ `detail_json` を `" -> '` 置換のみの文字列連結で生成し `\`・改行・制御文字をエスケープしないため不正 JSON 生成（`targetId` 形式検証も不在）。→ Jackson 構造化シリアライズ＋`targetId` 形式検証。 |
| `BUG-142` | W4 | `fugu-controller/.../DesiredStateSnapshot.java:66-84`, `ControllerBootGate.java:21-30` | `DesiredStateSnapshot.write()` が既存ファイルを直接 truncate 上書き（かつ `parent==null` で NPE）するため、書込中クラッシュ/同時 boot 読込で破損 JSON となり `MAINTENANCE` 落下。→ 同一ディレクトリ一時ファイル書込＋`ATOMIC_MOVE`。 |
| `BUG-143` | W4 | `fugu-controller/.../DesiredStateSnapshot.java:46-60`, `ControllerBootGate.java:25-30` | `root.path("controlEpoch").asLong(0L)` が小数 `1.9` 等を黙って `1` へ切捨て受理し不正 snapshot を ACTIVE 通過させる。→ `isIntegralNumber()`＋厳密 `long` 範囲検証で不正値は `LoadResult.fail`。 |
| `BUG-155` | W4 | `distribution/scripts/stage-prod-26.2.ps1:622,675`（関連: `fugu-media-bridge/config.yml:17`, `fugu-proposal-bridge/config.yml:9`） | `start-gateway.bat` / `start-worker.bat` に旧固定 `--deployment-id "deploy-s3-paper-26.2-87"` が残存し、Core の canonical 64-hex BOM `deploymentId` (`B-111b`) と乖離。→ stage で確定した単一 canonical `deploymentId` を全コンポーネントへ伝播。 |
| `BUG-156` | W4 | `distribution/scripts/stage-prod-26.2.ps1:706-716`, `distribution/scripts/live-test.ps1:717-725,774,806-813` | `live-test.ps1` が `level-name`/`server-ip`/`enforce-secure-profile`/`enable-rcon`/`rcon.password`/`rcon.port` 必須かつ読み取った `rcon.port` を 25575 固定で上書きするため、`stage-prod-26.2.ps1` が新規生成した `server.properties` で即クラッシュ。→ 不在キー補完または stage 既定テンプレート整合＋読み取り済み `rcon.port` 一貫使用。 |

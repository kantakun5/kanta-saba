# B-133 常時パトロール兼デザイン/UX 検証報告

- 実施日: 2026-12-01
- 担当: Kimi K3.1 Pro（1 セッション単独・読み取り専用レビュー）
- 対象: B-133 Phase 1A 全 4 レーン / 全 10 モジュール、計画書、Gradle ログ、全変更・新規ファイル（Round 1 時点: 57 変更 / 35 新規。Round 2 は追加差分も再確認）
- 最終判定（Round 3）: **GO（P0=0 / P1=0 / P2=0。Round 2 の残存 3 件も全て CLOSED）**
- 編集範囲: 本報告書のみ。ソース・設定・他ドキュメント・本番環境・プレイヤーデータ・秘密ファイルには未接触

## 1. 検証範囲と Gradle 証拠

以下を実ファイルと `git diff` / `git status --short` で照合した。

- 計画書: `docs/batches/B-133-PHASE1A-ECONOMY-COMBAT-SAFETY.md`
- Lane 1: `fugu-gacha`, `fugu-server-shop`, `fugu-minion-bridge`, `fugu-villager-bridge`, `fugu-core-plugin`
- Lane 2: `fugu-enchant-bridge`
- Lane 3: `fugu-combat`, `fugu-rpg`, `fugu-mob-bridge`
- Lane 4: `fugu-player-ux`
- 付随する新規テスト、関連元監査・システムガイド、`docs/STATUS.md` の差分
- リフレクション先・クラフト側・Drop 保護側など対象外モジュールのうち、差分の安全性判断に必要な実装

`docs/audits/b133-gradle-test.log` は UTF-16 として読み取り、次を確認した。

- `BUILD SUCCESSFUL in 35s`
- `72 actionable tasks: 72 executed`
- 対象 10 モジュールの `:test` タスクがすべて実行済み
- PowerShell の `NativeCommandError` 表記は javac の deprecation 警告を stderr へ出したことによるノイズであり、最終 Gradle 結果は成功

ただし、このログは「タスク成功」の証拠であり、後述の経済・イベント・異常系の正しさを証明するものではない。実際、新規テストを通過しているコードに経済抜け道と決済不整合が残っている。

---

## 2. P0（即時のデータ破壊・重大障害）

**0 件。** 今回の静的レビューで確証できる P0 は検出しなかった。

---

## 3. P1（修正完了まで GO 不可）

### P1-01: クラフトで `fugu:gacha_prize` が脱落し、ガチャ買取禁止を完全に迂回できる

- レーン: Lane 1（関連: `fugu-enchant-bridge` の既存クラフト合算）
- 根拠:
  - `fugu-gacha/src/main/java/dev/fugu/gacha/GachaPrizePool.java:94-145`
  - `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/CraftEnchantListener.java:50-69`
  - `fugu-server-shop/src/main/java/dev/fugu/servershop/ShopPurchaseService.java:529-607`
- 問題:
  - 新しいタグは `buildPrize()` が新規生成する景品へだけ付く。
  - 一方、`CraftEnchantListener` はレシピ結果の Meta にエンチャントと真 Lv だけを合成し、材料の `fugu:gacha_prize` を一切コピーしない。レシピ結果の普通の表示名/Lore になるため、レガシー判定にもかからない。
  - 結果として、生成直後の景品は拒否されても、クラフト後の同価値アイテムは GUI「なんでも買取」を普通に通過する。
- 具体的再現:
  1. エンチャント付きガチャダイヤを 9 個集める。
  2. 作業台でダイヤブロックへクラフトする。
  3. `CraftEnchantListener` が材料のエンチャントを結果へ合算するが、`fugu:gacha_prize` は結果に無い。
  4. `/shop` 買取 GUI でダイヤブロックを売ると、`ShopGachaRules.isGachaPrize()` が false となり、Oracle 価格＋エンチャント加点で買い取られる。
  5. 同様に、修理クラフトや他の Material 変換でもタグだけを剥がせる。
- リスク: B-133 の中核であるガチャ裁定封鎖が一手のクラフトで無効化され、無限のコイン発行経路が残る。
- 修正方針:
  - 材料のいずれかがタグ付きまたはレガシーガチャ景品なら、結果の Meta にも必ず `fugu:gacha_prize=BYTE 1` を伝播させる。タグ伝播は EnchantBridge 内で独立して判定できるよう、レガシー条件も含める。
  - タグを維持したまま各種クラフト・修理・個数変換を行い、Shop/Minion/Villager が結果を拒否することを実アイテムで回帰テストする。

### P1-02: Thorns Lv2048 未満でも攻撃者を即死させられる

- レーン: Lane 2
- 根拠:
  - `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/ArmorEnchantListener.java:153-176`
  - `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/EnchantBridgeConfig.java:679-697`
- 問題:
  - キャップ未満の反射は `incoming × (80% × soft/2048)` であり、攻撃者の残 HP/吸収を考慮していない。
  - 「即死フラグが false」でも、反射量が攻撃者の残 HP を超えれば普通に死亡する。「未満は非即死」という要件を満たしていない。
- 具体的再現:
  1. 防具 4 部位＋オフハンドへ Thorns Lv2047 を付け、発動率を 100% にする。
  2. 攻撃者の残 HP を 1 とし、防御側の最終被ダメを 20 とする。
  3. 反射量は約 `20 × 0.7996 = 15.99` で、Lv2048 到達即死処理を通らなくても攻撃者が死亡する。
- リスク: Lv2048 専用の確殺という戦闘バランスが成立せず、低 HP 攻撃者には中レベルでも確殺反射となる。
- 修正方針:
  - キャップ未満の反射量を `health + absorption` 未満へ制限し、最低 1 HP（または小さい正の残量）を必ず残す。キャップ到達時だけ現在の lethal 経路を使う。
  - 実際の `onThorns` で「Lv2047・高被ダメ・攻撃者低 HP」でも生存し、「Lv2048」だけ死亡すること、および `IN_THORNS` の finally 復帰と `THORNS` 再帰遮断を検証する。

### P1-03: Oracle の 0 円異常値を無料キープ枠が覆し、無料回収を許してしまう

- レーン: Lane 4
- 根拠:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepPricing.java:353-384`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepService.java:140-146,165-193`
  - `fugu-player-ux/src/test/java/dev/fugu/playerux/DeathKeepUpgradeStoreTest.java:193-218`
- 問題:
  - `quoteSelection()` は、選択数と無料枠数だけで `allCoveredByFreeSlots=true` にし、アイテム価値が有効かを保持しない。
  - Oracle が異常な `0.0` を返した素アイテムは `quote.totalMinor()=0` だが、選択数以上の無料枠があれば `allCoveredByFreeSlots=true` となる。
  - `beginPay()` はその場合に「Oracle 停止」へ進まず、`OPEN -> PAID` を保存して無料配布する。要件の「無料枠による正当な 0 円」と「査定不能による 0 円」を区別できていない。
- 具体的再現:
  1. Oracle が対象 Material に `price=0.0` の Quote を返すよう障害注入する。
  2. FreeSlots Lv1 以上のプレイヤーが、その無エンチャント素アイテムを 1 個だけ選択する。
  3. `allCoveredByFreeSlots=true` となり、査定不能にもかかわらず決済なしで CLOSED まで回収できる。
- テストの盲点:
  - 現行テストは「Oracle 0＋無料枠なし」と「正常価格＋無料枠あり」しか試していない。必須の「Oracle 0＋無料枠あり」を追加していない。
- 修正方針:
  - `SelectionQuote` に `valuationValid` / `hasInvalidQuote` を持たせ、1 件でも無効なら無料枠数に関係なく決済・無料回収を拒否する。
  - 正常価格を無料枠が全カバーした場合だけ 0 円回収を許可する。

### P1-04: 両強化 GUI の `OUTCOME_UNKNOWN` 再試行で二重課金できる

- レーン: Lane 4
- 根拠:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepUpgradeListener.java:26,90-140`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetUpgradeListener.java:28,101-156`
  - 比較（正しく同じ試行を再送する既存実装）: `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepService.java:130-163,263-271`
- 問題:
  - `inFlight` は同時クリックだけを防ぎ、結果到着時にはすぐ解除される。
  - `OUTCOME_UNKNOWN` では強化しないが、次のクリックで毎回新しい `UUID.randomUUID()` を使う。
  - 実際には capture 成功済みで応答喪失だけだった場合、初回強化は反映されないまま、2 回目は別 idempotency key で再請求される。
- 具体的再現:
  1. hold/capture は成功させ、callback だけ `OUTCOME_UNKNOWN` にする。
  2. ユーザーは「保留・再試行」の案内どおり同じ強化を押す。
  3. 初回分は強化されず、2 回目の CHARGED でも 1 Lv しか上がらない一方、コインは 2 回引かれる。
  4. DeathKeep 強化とペット強化の両方で同じ構造である。
- 修正方針:
  - DeathKeep 本体の `pendingAttempt` と同様に、請求前に対象（player / petId / type / nextLv）と idem を永続化し、UNKNOWN 後も必ず同じ試行・同じ idem を照合/再送する。
  - 単に「残高確認後に再度お試しください」と新規請求を促さない。UNKNOWN の回復フローもテストする。

### P1-05: 強化失敗時の返金が best-effort 一回だけで、返金失敗時にコインを喪失する

- レーン: Lane 4
- 根拠:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepUpgradeListener.java:130-140`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetUpgradeListener.java:142-160`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/EconomyClient.java:190-267`
  - 比較（永続返金キュー）: `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepService.java:330-364`
- 問題:
  - DeathKeep 強化の保存失敗、ペット消滅/所有者変更、最大 Lv 競合のそれぞれで `refundAsync()` を呼ぶが、結果を受け取らず、永続キューも再試行も無い。
  - Core 未接続/非 ACTIVE の場合、`EconomyClient.refundAsync()` は警告を出すだけで終了する。
  - 従って「保存に失敗したため返金しました」等のメッセージを出しても、実際には返金されないまま強化も無い状態になりうる。
  - ペット側は `upgradeStore.setLevel()` の結果や例外も確認していないため、課金後処理の完了確認もない。
- 修正方針:
  - 両強化について、決済試行・レベル更新・返金を永続トランザクションとする。少なくとも pending refund を idem とともに同期保存し、起動時/参加時/定期 sweep で必ず再試行する。
  - 返金成功を確認するまで未完了を保持し、プレイヤーへの「返金しました」表示はコミット確認後に限定する。
  - 保存失敗＋Core 停止、返金 timeout、再起動後返金の各ケースを追加する。

### P1-06: ペットの直接 `addItem/remove` が Bukkit/他プラグインのドロップ保護を迂回する

- レーン: Lane 4
- 根拠:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetPickupService.java:116-153`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetPickupRules.java:55-141`
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidSessionGuardListener.java:474-517`（ pickup をイベントで保護する既存実装）
- 問題:
  - `owner.getInventory().addItem()` と `item.remove()/setItemStack()` を直接実行しており、通常の `EntityPickupItemEvent` を通らない。
  - `Item#canPlayerPickup()` / `canMobPickup()` の標準保護も確認していない。
  - そのため、他プラグインが pick up event で守っているドロップや、標準 API で拾得禁止にしたドロップを、ペットがオーナーのインベントリへ送れる。
  - Raid 専用の `fugu_raid` / `raid_loot` / escrow token の明示除外は良いが、それは汎用保護の代替にならない。
- リスク: 他プラグイン所有物・保護ドロップの持ち去り、権限境界の崩壊。通常 pickup 時に行われる保護側のタグ付与・記録もスキップされる。
- 修正方針:
  - 少なくとも `canPlayerPickup()` を必須条件にし、通常 pickup と同じ権限セマンティクスを通すキャンセル可能な連携を用意する。保護 API を持つ主要プラグインとの結合テストを行う。
  - 保護状態の読取に失敗した場合は fail-closed（拾わない）とする。部分回収・満杯・同一 tick 競合は現行の単純な残量計算を維持してよい。

---

## 4. P2（GO 前に修正・テスト追加を強く推奨）

### P2-01: 実績 backfill は予約後の GameMode 変更を再検査しない

- 根拠: `fugu-core-plugin/src/main/java/dev/fugu/paper/reward/AchievementRewardService.java:136-197,238-263`
- 参加時の初回 GameMode は検査するが、20 件ごとの `drainBackfill` 継続タスクと最終 `grant()` には検査がない。
- SURVIVAL で参加して backfill を開始し、後続 tick までに CREATIVE/SPECTATOR へ切り替えると、以降の報酬を不適格モードで受け取れる。
- 各バッチのプレイヤー再取得時と `grant()` 中央口でも `shouldSkipPayout()` を確認する。なお、実績コイン額と `achievement-cover-all` の設定値自体は変更されていないことを確認した。

### P2-02: 0 コイン回収の保存失敗後、そのプロセス内では「もう一度」が常に拒否される

- 根拠:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepService.java:102-107,167-179`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathEscrowStore.java:377-393`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathEscrow.java:273-325`
- 無料回収は `trySettle()` 後に `markPaid()` する。保存失敗時は `revertPaidToOpenKeepSettled()` が OPEN へ戻すが `settled=true` は解除しないため、次の `beginPay()` が先頭の `escrow.isSettled()` で永続的に拒否される。アイテムは消えず再起動で復帰するが、案内どおりの再試行はできない。
- 保存失敗時は gather lock だけを確実に戻すか、失敗理由と再起動必要性を正しく示す。通常課金経路にも同じ滞留経路があるため、共通で回帰テストする。

### P2-03: `enchanterCover` の味方条件が「参加中」ではなく全 SURVIVAL/ADVENTURE になっている

- 根拠:
  - `fugu-rpg/src/main/java/dev/fugu/rpg/hunt/HuntBossKit.java:863-891`
  - `fugu-rpg/src/main/java/dev/fugu/rpg/hunt/HuntService.java:166-172,660-674`
- 術者は `HuntService.onSkill()` で参加・在場を確認されるが、周囲 8m の対象には `HuntService.guarded()`（モード判定のみ）しかかけていない。非参加の近接プレイヤーにも Resistance II / 4 秒が無料付与される。
- 味方へ適用する前に encounter membership と同一アリーナ在場も確認する。新規テストは「予告なしで効果なし」だけなので、有効予告・参加者 2 人・非参加者 1 人で効果対象を検証する。

### P2-04: ペット拾得/回復タスクは全世界の `LivingEntity` を定期全走査する

- 根拠: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetPickupService.java:63-113`
- 拾得は 10 tick、回復は 40 tick ごとに、全ロード済みワールドの全 `LivingEntity` を列挙してから対象ペットを絞る。モブ密集時はアップグレード済みペットが少数でも走査コストが全体に比例する。
- `EntityAddToWorldEvent` / 読込時の登録と remove 時の解除で強化済みペットだけを追跡するか、対象 pet registry を持たせる。多数モブ＋多数ペットの負荷テストを追加する。

### P2-05: 新規テストは純粋関数とスタブ中心で、最も危険な Listener 経路をカバーしていない

- 実例:
  - `B133EnchantSafetyTest` は Thorns の割合だけを見て、実 `onThorns` の死亡・再帰を検証しないため P1-02 を見逃す。
  - `DeathKeepUpgradeStoreTest` は P1-03 の組合せを欠く。
  - `DeathKeepUpgradeListener` / `PetUpgradeListener` / `PetPickupService` を直接呼ぶ新規テストが無く、UNKNOWN・返金失敗・保護ドロップを検出できない。
  - `HuntKitB133Test` は enchanterCover の正しい付与対象・半径・参加判定を実際に確認しない。
  - Shop は `ShopGachaRules` の単体判定で、実際のクラフト→買取を通さないため P1-01 を見逃す。
- 合計タスク PASS は維持しつつ、少なくとも今回の各 P1 を再現する failing test を先に加え、修正後に反転させること。

### P2-06: Thorns 本体も MONITOR のまま副作用を実行しており、実イベント契約の回帰テストがない

- 根拠: `fugu-enchant-bridge/src/main/java/dev/fugu/enchant/ArmorEnchantListener.java:109-110,171-177`
- `onThorns` は MONITOR で `attacker.damage()` を実行する。他 MONITOR ハンドラが前提とする最終ダメージとイベント順を乱し、再帰時の挙動も追いにくい。
- 反射処理はダメージ変更段階（例: HIGH など）へ移し、最終記録用ハンドラとの優先度を決める。`EventHandler` 優先度・`THORNS` 除外・ThreadLocal 初期値/finally の実テストを追加する。

---

## 5. レーン別の確認結果（問題のなかった主要点）

### Lane 1

- `buildPrize()` には BYTE=1 の正本タグがあり、再抽選も同じ `prizeBuilder` 経路で生成される。無料スピンも通常のセッション生成経路を使う。
- Shop の GUI 個別売却と `/shop sell`、Minion `skip`、Trader `isPlain` に拒否が追加されている。
- `/shop sell` は従来どおり素 Material のみを対象とし、所持ガチャ景品がある Material は fail-closed で拒否する。
- コインガチャに新しい回数制限は入っていない。SURVIVAL/ADVENTURE 以外の pull と共通券購入は課金前に拒否される。
- 実績報酬額の削減や設定変更はない。`onJoin` 入口と `onAdvancementDone` 双方にゲートがあるが、P2-01 の継続処理が残る。
- **ただし P1-01 のクラフト迂回により、レーン全体は不合格。**

### Lane 2

- Protection は Lv2048 合計で 100%、Lv40 で約 1.95% となり、原因別 Protection 系、装着＋両手＋消費エンチャントの真 Lv 合算は実装されている。
- Thorns は真 Lv を合算し、旧来の vanilla store 差し引きで Lv2048 を下回らない。`IN_THORNS` は try/finally で戻される。
- Binding は実装・config・Lore/コメント・テストで `max(1, soft/4)` に整合している。
- 牛乳自体のエンチャント付与より解除を優先し、死亡解除も残っている。
- Vanishing HIGH → DeathKeep MONITOR の順で、wipe 時の drops/itemsToKeep も消え、DeathKeep が対象を capture しない。
- **ただし P1-02 の未満即死と P2-06 が残る。**

### Lane 3

- `StatRoll` は 6 種を除外した 12 種で、`StatKey` と `rollFrom` の互換を維持している。
- `CombatDamageListener` は HIGH。
- リフレクション先は現行コードと一致する:
  - `FuguRaidPlugin#isActiveRaidParticipant(UUID)` — 存在・public・戻り値 boolean
  - `FuguRpgPlugin#isActiveHuntParticipant(UUID)` — 存在・public・戻り値 boolean
  - `FuguRpgPlugin#isInActiveHuntArena(Location)` — 存在・public・戻り値 boolean
- `personalSurvive` の無条件 true、`HuntGui` 動的文章、`JobSkillType` 誤字、`HuntGuardListener` の crazy mob 拒否を確認した。
- `HealthNametagService` の全経路は `HealthNametag.refreshEntityName` を通り、Raid/Hunt タグを持つ実体の `customName` と visibility は上書きされない。TextDisplay は元名＋HP を使う。
- `CrazyPackSpawner` は参加候補と実スポーン座標の双方を除外する。
- **P2-03 の enchanterCover 参加条件だけ残る。**

### Lane 4

- DeathKeep のエンチャント（per-enchant 真 Lv / 旧 pair / vanilla / stored book）と affix rarity の査定、未収載 fallback 10,000 minor、無料枠の高価値順計算を確認した。
- GUI 上は無料枠カバーと通常課金を表示し、選択インデックス全体を paid 対象として保存するため、無料枠分だけ未配送になる設計にはなっていない。
- 双方の強化 GUI と DeathKeep/Pet Gear GUI は、上部クリックを cancel し、上部への drag は遮断する。Pet Gear の既存 click policy でも chrome 抜取りを拒否している。
- ペット強化の実クリック時には live pet と所有者を再確認し、決済後にも消滅/所有権を再確認する。
- 拾得は `fugu_raid` world、`raid_loot`、escrow token、他オーナー指定、pickup delay、生存/距離/モードを除外し、`addItem` leftover の全・一部・なしを分けるため、単体の残量計算自体は妥当。
- **しかし P1-03〜P1-06 により、最重点レーンとして不合格。**

---

## 6. 再パトロールに必要なもの

1. P1-01〜P1-06 の全修正（P2-01〜P2-06 の解消も推奨）。
2. 上記各再現を直接実行する回帰テスト。特にクラフト→買取、Thorns Lv2047 低 HP、Oracle 0＋無料枠、UNKNOWN 再送、返金失敗＋再起動、保護ドロップ。
3. 対象 10 モジュールの公式 Gradle 再テスト成功ログ。
4. `git diff --check` を含む最終全差分の再レビュー。
5. 修正後も P0=0 かつ P1=0 を確認してから、検証サーバーでのライブ 2 連続検証へ進むこと。

# Round 1 判定: **NO-GO**

理由: **P1 が 6 件残っており、ガチャ買取規制の迂回、Thorns の仕様外即死、Oracle 異常時の無料回収、UNKNOWN/返金時のコイン事故、保護ドロップ迂回を解消できていないため。**

---

# Round 2 検証結果（2026-12-01）

## R2-1. 検証方法とテスト証跡

Round 1 の全 12 指摘について、指摘箇所の現行実装・新旧呼出し元・追加テストを再読した。特に決済の idempotency、保存失敗後の再起動、バッグ内査定、保護ドロップへの pickup event 連携を個別に追った。

- `docs/audits/b133-gradle-test.log`: **BUILD SUCCESSFUL in 34s / 72 actionable tasks: 72 executed**、対象 10 モジュールの `:test` 実行を確認
- 指揮官報告の公式 `--rerun-tasks` 結果: **159 スイート / 625 テスト、失敗 0・エラー 0**
- `git diff --check`: **EXIT=0** を確認
- ただし、全テスト成功は今回特定したバッグ内 Oracle 異常値の経路をカバーしていない

## R2-2. 各指摘の CLOSED / REOPEN 判定

| Round 1 指摘 | 判定 | 実コード・テストによる確認 |
|---|---|---|
| **P1-01 ガチャタグ伝播** | **CLOSED** | `GachaPrizePropagationListener` が craft / anvil / grindstone / smithing / furnace / crafter の結果へタグとレガシー判定を伝播し、`FuguGachaPlugin` で登録されている。`CraftEnchantListener` は無エンチャ時にも mark し、`lore.refresh` 後も再付与する。`PlacedEnchantSnapshotListener` / `PlacedVehicleSnapshotListener` も無エンチャ景品を snapshot 対象とし、復元時にタグを保持する。`GachaPrizePropagationTest`, `B133GachaPrizePropagationTest` で各分岐を確認。 |
| **P1-02 Thorns 未満即死** | **CLOSED** | `ArmorEnchantListener.computeThornsDamage` は cap 未満を `health + absorption - 1.0` に制限し、cap 到達時だけ lethal 経路を使う。実 `onThorns` 経路テストで Lv2047・残 HP1 は反射 0、残 HP10 は 9、Lv2048 は lethal、例外後の `IN_THORNS` 復帰、`THORNS` 原因除外を確認。 |
| **P1-03 Oracle 0 円異常値** | **REOPEN（バッグ内アイテム経路）** | 素アイテム／選択全体については `ItemQuote.valid`・`SelectionQuote.valuationValid`・`beginPay` 先頭拒否が入り、FreeSlots Lv5＋Oracle 0 の `p103...` も正しい。しかし `quoteUnitMinor` がバッグ内の無効価格を落として 0 扱いにするため、後述のバッグ内包経路で依然として無料回収できる。詳細は **R2-N1**。 |
| **P1-04 UNKNOWN の二重課金** | **CLOSED** | `UpgradeTransactionStore` が請求前に player / pet / type / fromLevel / targetLevel / cost / idem を永続化。両 Listener は UNKNOWN 後に `pendingChargeFor` を読み、異なる強化を拒否し、同一強化だけを同一 idem で再送する。`UpgradeTransactionListenersTest` で DK・Pet の UNKNOWN retry と別強化拒否を確認。 |
| **P1-05 返金失敗時のロスト** | **CLOSED** | 保存失敗・ペット消滅・最大 Lv 競合が `PENDING_REFUND` へ遷移し、同一 `refundIdem` で起動時・join・600 tick sweep から再試行される。`refundWithOutcomeAsync` は OK 確認時だけ完了削除する。Pet の `setLevel` も boolean と読戻し検証になった。永続返金失敗→再起動→成功のテストを確認。ただし別の完了保存失敗時 UX は **R2-N2**。 |
| **P1-06 ペット拾得保護** | **CLOSED（主経路）／補足 P2=R2-N3** | `canPlayerPickup` の取得失敗を拒否し、通常提供の `EntityPickupItemEvent` を発火してキャンセル／例外を拒否、event 後の ItemStack も使って実残量を決める。既存の raid / escrow / owner / delay 条件と部分回収への対応を確認。テストは標準保護・cancel・例外・正常拾得を実 `PetPickupService` でカバー。ただし一部 PDC 保護タグ読取は依然 fail-open。 |
| **P2-01 backfill のモード切替** | **CLOSED** | `drainBackfill` の各バッチ再取得時と `grant` 最終口で `shouldSkipPayout` を再検査する。`AchievementRewardGameModeTest.backfillStopsWhenGameModeChangesMidway` が 8 件目の後 CREATIVE へ切替え、残り 12 件と直接発達時の支給を拒否する。報酬額・回数上限の非変更も維持。 |
| **P2-02 0 円回収保存失敗時の settled** | **CLOSED** | 無料回収で `trySettle` 後の `markPaid` 失敗時のみ `resetSettledOnPrePersistFailure()` により `settled=false` へ戻す。`p202ZeroCoinMarkPaidFailureAllowsSameProcessRetry` が同一プロセスで保存復旧→正常回収まで確認。課金なし・配布前の限定条件で、既存の決済保護を弱めていない。 |
| **P2-03 enchanterCover 対象** | **CLOSED** | 本番生成経路は `HuntService#isActiveParticipantInArena` を `coverAlly` に渡す。条件は guarded・encounter membership・アリーナ在場の全てで、術者と 8m 以内参加者のみへ付与する。`enchanterCoverWardsOnlyParticipantsInsideTheArena` で参加者・非参加者・遠方参加者を確認。 |
| **P2-04 ペット拾得の全走査** | **CLOSED** | `trackedPets` レジストリを start 時の初回 register、`EntityAddToWorldEvent` / `ChunkLoadEvent` / 強化完了で構築・追跡し、death/remove で解除する。tick 中は全世界全 `LivingEntity` を走査せず UUID を lookup する。テストは全世界走査を禁止にして tickPickup/tickRegen を確認。 |
| **P2-05 テスト品質** | **CLOSED** | 純粋関数だけでなく、Thorns 反射本体、両強化 Listener、保存失敗＋再起動、Pickup event、backfill、coverTargets、各 propagation / snapshot ゲートの直接回帰テストが追加された。今回の REOPEN 経路だけ追加テストが不足している。 |
| **P2-06 Thorns 優先度** | **CLOSED** | Bukkit event annotation が `EventPriority.HIGH` と `ignoreCancelled=true` であることを実メソッドから確認し、annotation テストでも検証されている。MONITOR 副作用は解消された。 |

**集計: CLOSED=11 / REOPEN=1。**

## R2-3. 新規・残存指摘

### R2-N1【P1・P1-03 REOPEN】バッグ内の Oracle 異常値が `ItemQuote.valid` に伝播しない

- 根拠:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepPricing.java:181-194`
  - 同 `:197-211`（bag 内容物用 `quoteUnitMinor`）
  - 同 `:381-422`（選択全体の valuationValid / freeSlots）
  - `fugu-bags/src/main/java/dev/fugu/bags/BagInstance.java:259-268`
- 問題:
  - `quoteItem` の外側は `oracleInvalid` を見るが、`BagSoftDep.contentsValueMinor(stack, this::quoteUnitMinor)` の各内容物は `quoteUnitMinor` を使う。
  - `quoteUnitMinor` は Oracle の非有限値・0 以下を検査せず、`majorToMinor` に通す。無エンチャ内容物は単に **0 coin の正常価格** のようになり、invalid 情報が外側の `valid` へ伝わらない。
  - 外側のバッグに fallback / 正常 Oracle 価格があれば `total>0 && !oracleInvalid` となり、選択全体の `valuationValid=true` が維持される。
- 再現:
  1. 有効な fallback 価格を持つバッグに、Oracle 異常値 `price=0.0` の素アイテムを入れる。
  2. FreeSlots Lv1 以上でそのバッグだけを選択する。
  3. 内容物の異常値は `quoteUnitMinor` で 0 へ落ちるが、外側バッグの評価額が正のため `valid=true` となる。
  4. `quoteSelection()` は `allCoveredByFreeSlots=true` を返し、`beginPay()` は調査不能を知らないままバッグを中身ごと無料回収する。
- 影響: P1-03 の正本要件「無料枠による正当な 0 円と Oracle 異常 0 円を厳密区別する」が、中身入りバッグだけ破られる。
- 修正方針:
  - `quoteUnitMinor` を `long` だけでなく `(valueMinor, valid)` を返す API に変え、内容物 1 件でも無効なら外側の `ItemQuote.valid=false` にする。または `quoteItem` を内容物ごとに再利用し、valid を AND 集計する。
  - 「正常バッグ＋無効な内容物」「無料枠あり」「有償枠あり」「内容物のエンチャント加算」までテストし、常に Oracle 停止拒否となることを確認する。

### R2-N2【P2】強化実反映後の `completeCharge()` 保存失敗で、永続 PENDING_CHARGE と現在レベルが不整合になる

- 根拠:
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/DeathKeepUpgradeListener.java:187-204`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/PetUpgradeListener.java:205-222`
  - `fugu-player-ux/src/main/java/dev/fugu/playerux/UpgradeTransactionStore.java:203-217`
- 再現:
  1. 課金と DeathKeep/Pet レベル反映が成功した直後、取引削除用 `upgrade-transactions.yml` の保存だけ失敗させる。
  2. `completeCharge=false` の結果を確認せず、画面には強化成功を通知する。ディスク上の取引は PENDING_CHARGE のまま。
  3. 次回クリック時、currentLevel はすでに targetLevel へ進んでいるため、既存取引の fromLevel/targetLevel/cost と一致せず、同じ強化にも別の強化にも進めない。
- 影響: コイン・レベル・取引ログの三重状態が確定せず、成功したはずのプレイヤーが以後の強化をブロックされる。同一 idem を既に使っているので安易な再請求はできない。
- 修正方針:
  - `latestLevel == tx.targetLevel()` は「反映済み・完了削除の再試行のみ」として扱い、再課金も再レベル加算もせず `completeCharge` をリトライできるようにする。`completeCharge` 失敗時は成功メッセージを出さず保留案内にする。
  - 課金成功→レベル保存成功→取引削除失敗→再起動→削除再試行のテストを DK と Pet に追加する。

### R2-N3【P2】escrow / raid PDC 保護タグの読取例外は依然として「タグなし」扱いになる

- 根拠: `fugu-player-ux/src/main/java/dev/fugu/playerux/PetPickupRules.java:90-167`
- 問題:
  - `canPlayerPickup` と `PluginManager.callEvent` の例外は fail-closed になった。
  - しかし `hasStringKey` / `hasByteFlag` / `hasAnyKey` は `RuntimeException` を全て false へ変換するため、PDC 破損・読取失敗でも `hasEscrowToken=false` / `hasRaidLoot=false` と判断して拾得を続行する。
- 修正方針:
  - 保護タグ検査を `PRESENT / ABSENT / ERROR` の三値にし、ERROR は対象ドロップを skip する。PDC からの取得・has の各段階で例外をテストする。

## R2-4. 最終判定

# **NO-GO**

- Round 1 指摘: **CLOSED=11 / REOPEN=1**
- 新規（残存）指摘: **P1=1（R2-N1）、P2=2（R2-N2 / R2-N3）**
- R2-N1 のバッグ内 Oracle 異常値を拒否しない限り、0 円無料回収の区別要件を満たせない。直接の選択アイテム経路は修正済みだが、全回収経路を対象とした監査基準では P1 が残るため GO にはできない。

---

# Round 3 検証結果（2026-12-01）

## R3-1. 検証方法と公式テスト証跡

Round 2 の残存 3 件について、現行コード・呼出し側・追加テスト・Gradle ログを単独 Kimi セッションで再監査した。Java ソース・テストは編集せず、gradlew も実行していない。

- `docs/audits/b133-gradle-test.log` は **BUILD SUCCESSFUL in 35s / 72 actionable tasks: 72 executed** で終了する。
- 対象 10 モジュールの `:test` と `:jar` が各 10 件ずつログに存在し、全対象プラグインがテスト・JAR ビルドまで完了したことを確認した。
- 指揮官の公式 `--rerun-tasks` 集計は **GRADLE_EXIT=0 / 159 スイート / 630 テスト / 失敗 0 / エラー 0 / スキップ 1 / `fugu-player-ux` 64/64 PASS**。公式記録とログの成功・全対象タスク実行が整合する。
- `git diff --check`: **EXIT=0** を確認した。

## R3-2. Round 2 残存指摘の最終判定

### R2-N1（P1 / P1-03 REOPEN）: **CLOSED**

- `DeathKeepPricing.BagPort` と `BagSoftDep.contentsValueMinor` は実際の FuguBags 内容物を `quoteUnitForBag` へ渡す。
- `quoteUnitForBag` は各内容物について `!Double.isFinite(price) || price <= 0.0` を検出し、単価も不正な 0 円の場合も invalid flag を立てる。従って **0・負数・NaN** が同じ終端で保護される。
- `quoteItem` はその flag を外側の `oracleInvalid` に反映し、`ItemQuote.valid=false` にする。`quoteSelection` は invalid なアイテムがあると `valuationValid=false`、`allCoveredByFreeSlots=false` にし、`DeathKeepService.beginPay` が FREE_SLOTS 有無・有償/無償に関係なく先頭で拒否する。
- 正常時は、外側バッグの Material のみ `unitMinor` に使い、内容物の Oracle 価格・真/通常エンチャント・付加価値を `totalMinor` へ加算する既存構造を維持している。テストでは bag 単体 `unitMinor=1,000`、外側 1,000＋内側剣 2,000＋Sharpness IV 9,000 の `totalMinor=12,000` を実査定しており、二重加算や内容物の単価二重積算はない。
- `DeathKeepUpgradeStoreTest#r2N1...` は同一経路で、(a) Oracle 0 内容物＋FreeSlots Lv5、(b) FreeSlots 0 の有償経路の双方を拒否し、(c) 正常な中身エンチャント入りバッグでは課金・配布が進むことを検証している。`givenItems` / `holdCalls` まで見ており、flag だけの自己満足テストではない。

### R2-N2（P2）: **CLOSED**

- `isChargeAlreadyApplied` は DeathKeep/Pet の実レベルが取引の `targetLevel` 以上かを実ストア・実 Entity から確認する。`completeCharge` は保存成功のときだけ取引を消すため、未反映取引を誤って消費しない。
- 両 Listener の retry は、まず反映済みを確認し、反映済みなら再課金・再レベル加算を行わず取引削除だけを試みる。一致判定前にこの処理があるため、レベルが target へ進んだ PENDING_CHARGE で永久ロックすることはない。
- `FuguPlayerUxPlugin` は両ストアを Listener へ接続し、起動 1 tick 後と 600 tick 周期の `reconcileAppliedCharges` を配線した。DeathKeep listener の `onJoin` も DK/Pet 両ストアを使って自己修復する。
- 保存失敗時の成功通知は抑制され、「反映済みだが取引記録の完了保存に失敗」という実態表示になった。`refreshIfOpen(...)` は現在開いている top inventory の holder 同一性を確認してから既存の `upgradeGui.refresh` を呼ぶため、閉じた GUI や別ペット・別 GUI を不用意に書き換えない。
- `r2N2DeathKeep...` は Lv1 の retry 自己修復・onJoin 自己修復・その後 Lv3 通常決済、`r2N2Pet...` は retry・周期 reconcile・その後 Lv3 を検証する。いずれも再チャージ回数とレベルが増えないことを assert している。

### R2-N3（P2）: **CLOSED**

- `PetPickupRules.TagState` の `isProtected()` は **PRESENT と ERROR の双方を保護対象** にする。Item entity / ItemStack metadata のどちらかが例外でも `hasEscrowToken` / `hasRaidLootTag` は true となり、`isItemEntityCollectible` が拾得を拒否する。
- 正常な PDC・タグなしは従来どおり ABSENT で、正常アイテムを過剰に拒否しない。既存の `canPlayerPickup` / pickup event cancel / PluginManager 例外の fail-closed も維持されている。
- `PetPickupRulesTest#r2N3...` は entity PDC 取得例外、PDC.has/get 例外、ItemStack metadata 例外を個別に確認する。`PetPickupServiceTest#r2N3...` は実 tick で pickup event 非発火・Item 非削除・インベントリ非付与を確認する。正常アイテム回収は別の既存サービステストでも検証済み。

## R3-3. 新規問題・最終判定

追加差分の監査で、Round 2 残存 3 件を再発させる経路、新たな P0/P1/P2、二重課金・二重強化・保護ドロップ迂回・通常価格破綻は確認しなかった。

# **GO（P0=0 / P1=0 / P2=0）**

Round 1 の 12 件および Round 2 の残存 3 件は全て **CLOSED**。公式 Gradle は全 10 モジュールのテスト・JAR ビルド成功、`git diff --check` も PASS。次段階の検証サーバー反映・ライブ 2 連続検証へ進んでよい。

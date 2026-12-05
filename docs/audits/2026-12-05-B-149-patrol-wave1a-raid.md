# B-149 独立パトロール監査レポート（Wave 1A: `fugu-raid`）

- **監査日**: 2026-12-05
- **監査担当**: 独立パトロール（Gemini 4 Neon）
- **対象ブランチ / worktree**: `feat/b149-raid-reborn`（`C:\Users\12100f\.local\share\opencode\worktree\779a04\b149-raid-reborn`）
- **対象モジュール**: `fugu-raid`（Wave 1A: `e6a7315` 選別移植・保護境界・`RaidTier`・可変天井高・`BOSS_ARENA`・`RaidLiftService`・パーティ＆`/raid` ロビー GUI）
- **単体テスト実行結果**: `:fugu-raid:test --rerun-tasks --no-daemon` — **32 ファイル / 332 テスト全 PASS（FAIL=0 / ERR=0 / SKIP=0）**

---

## 総合判定: **FAIL**（修正後・再監査が必要）

| 重要度 | 件数 | 修正要否 | 概要 |
|---|---:|:---:|---|
| **P0** | **0** | — | 重大な脆弱性・アイテム複製/消失・ビルド失敗・禁止領域汚染なし |
| **P1** | **3** | **要修正** | ① オフライン／レイド内メンバーのパーティ混入・欠員開始ガード欠落<br>② `/raid` ロビー GUI のソロ開始が 1 人パーティを恒久残留させ以降の招待/参加を阻害<br>③ `RaidLiftService.onPlayerInteract` の `OFF_HAND` 素通しによるバニラボタン押下＆オフハンド装備誤発動 |
| **P2** | **4** | 推奨 | ① パーティ開始時の他メンバー側ロビー GUI 未更新/未クローズ<br>② リフトチャージ中の再クリックで ActionBar が一瞬 `0.0%` へ巻き戻る<br>③ バッグ所持中のリフト右クリック二重反応＆着地ボタン直下ブロック検証の補強余地<br>④ 旧「レイドP3」文言・`config.yml` `interior-height` 値・Javadoc 件数・縮小後 `WorldBorder` 範囲の軽微な不整合 |

---

## 指摘事項詳細

### [P1-1] オフライン／既にレイド内（`fugu_raid` 滞在・参加中）メンバーのパーティ混入および欠員開始ガード欠落

- **重要度**: **P1（要修正）**
- **該当箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:275-328` (`startPartyRun`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidCommand.java:328-393` (`handlePartyCommand`: `create` / `invite` / `join`)
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:234-273` (`startRun`)
- **問題内容**:
  1. `RaidRunService.startPartyRun` (L296-305) は `party.members()` から `p != null && p.isOnline()` のメンバーのみを抽出して開始しており、**オフラインメンバーが含まれていても拒否・通知せず残メンバーだけでサイレント開始**してしまう（全員同時突入の前提に反する）。
  2. `RaidCommand.handlePartyCommand` (`create` / `invite` / `join`) および `RaidRunService.startPartyRun` に、**対象または実行者が既に `fugu_raid` ワールド内（`/raid test` 等）あるいは進行中ラン参加中（`world.isInRaid(p)` / `runService.isActiveParticipant(uuid)`）であるかを拒否する境界チェックが存在しない**。
  3. `RaidCommandGuard.DEFAULT_ALLOWED_ROOTS` に `raid` が含まれるため、アクティブなレイド参加中のプレイヤーでも `/raid party create`・`invite`・`join` を実行でき、レイド滞在中のプレイヤーが外部パーティへ混入する経路が開いている。
- **修正方針**:
  1. `RaidCommand.handlePartyCommand` の `create` / `invite` / `join` で、実行者および対象が `world.isInRaid(...)` または `runService.isActiveParticipant(...)` に該当する場合はエラーメッセージを出して拒否する。
  2. `RaidRunService.startPartyRun` で `session.beginStarting(...)` より前に全 `party.members()` を検証し、(a) 1 人でもオフライン (`p == null || !p.isOnline()`)、(b) 1 人でも `worldService.isInRaid(p)` または `session.isParticipant(memberId)` の場合はランを開始せず `false` を返してリーダーへ理由を通知する。`startRun` でも `worldService.isInRaid(initiator)` を事前ガードする。
  3. オフライン／レイド内メンバー混入拒否の単体テストを追加する。

---

### [P1-2] `/raid` ロビー GUI のソロ「レイド開始」が 1 人パーティを恒久登録・残留させ、以降の招待・他パーティ参加を阻害する

- **重要度**: **P1（要修正）**
- **該当箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidLobbyGuiListener.java:103-125`（特に L109）
- **問題内容**:
  - ソロ状態（`lobbyService.partyOf(uuid) == null`）のプレイヤーが `/raid` ロビー GUI の「レイド開始」（`raid:start`）をクリックすると、L109 で `lobbyService.getOrCreateSoloParty(uuid)` が呼ばれ、**`RaidLobbyService.partyByMember` へ 1 人パーティが恒久登録**される。
  - ラン終了後にこのパーティは自動解散されないため、プレイヤーは意図せず 1 人パーティ所属のまま残留し、以降他プレイヤーから `/raid party invite <自分>` を受けると `TARGET_ALREADY_IN_PARTY` で拒否され、自分から `/raid party join <他者>` を実行しても `ALREADY_IN_PARTY` で失敗する。
  - 一方 CLI の `RaidCommand.handleStartCommand` (L293-313) では `party == null` 時にパーティを作成せず `runService.startRun(player, parsed.seed(), tier)` を直接呼んでおり、GUI と CLI で状態遷移が不整合になっている。
- **修正方針**:
  - `RaidLobbyGuiListener.dispatchAction` の `"raid:start"` では `RaidParty party = lobbyService.partyOf(uuid);` を参照し、`party == null` の場合は `getOrCreateSoloParty` を呼ばずに `lobbyService.preferredTier(uuid)` で `runService.startRun(player, null, tier)` を直接呼び出す（CLI と完全統一）。
  - ソロ GUI 開始後に `lobbyService.partyOf(uuid) == null` が維持され、他者から招待を受けられる回帰テストを追加する。

---

### [P1-3] `RaidLiftService.onPlayerInteract` がオフハンド（`EquipmentSlot.OFF_HAND`）をキャンセルせず素通しし、バニラボタン押下およびオフハンド装備誤発動を引き起こす

- **重要度**: **P1（要修正）**
- **該当箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidLiftService.java:331-345`
- **問題内容**:
  - L333-336 で `if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND) { return; }` と判定しているため、**リフト盤ブロック（`POLISHED_BLACKSTONE_BUTTON` / 直下 `COPPER_BLOCK`）であっても `OFF_HAND` の `PlayerInteractEvent` が一切キャンセルされずバニラ処理へ抜ける**。
  - Minecraft / Paper では `MAIN_HAND` の `PlayerInteractEvent` をキャンセルすると、同一クリックに対して直後に `OFF_HAND` の `PlayerInteractEvent` が発火する仕様であるため、毎回のリフト右クリックで (a) バニラの石ボタンが押下（`powered=true`＋ボタン音＋レッドストーン信号）され、(b) オフハンドに盾・スプラッシュポーション・エンダーパール・食料等を装備している場合は誤使用・誤消費が発生する。
  - `RaidSessionGuardListener.onPlayerInteract` (L101-109) は `HAND`/`OFF_HAND` 両方を `DENY`＋キャンセルした上でメッセージのみ `OFF_HAND` 抑止しているが、`RaidLiftService` は `OFF_HAND` のキャンセルが漏れている。
- **修正方針**:
  - `event.getAction() != Action.RIGHT_CLICK_BLOCK` のみ先頭で弾き、ワールド確認および `resolveClickedPadKey(clicked) != null` を確認した時点で **ハンドを問わず `event.setCancelled(true)`（および `setUseInteractedBlock(Event.Result.DENY)` / `setUseItemInHand(Event.Result.DENY)`）を実行**し、その後に `if (event.getHand() != EquipmentSlot.HAND) { return; }` で二重チャージ開始を抑止する。
  - `EquipmentSlot.OFF_HAND` でリフト盤を右クリックした際にイベントがキャンセルされ、かつ二重起動しない単体テストを追加する。

---

### [P2-1] パーティ開始時に他メンバーが開いているロビー GUI が閉じられず・更新されない

- **重要度**: **P2（推奨）**
- **該当箇所**: `fugu-raid/src/main/java/dev/fugu/raid/RaidLobbyGuiListener.java:123-124`, `fugu-raid/src/main/java/dev/fugu/raid/RaidRunService.java:314-322`
- **問題内容**: リーダーが GUI から「レイド開始」を押した際、`player.closeInventory()` はリーダー本人のみ実行されるため、他のパーティメンバーが開いている `/raid` ロビー GUI は `STARTING` 中も「待機中（出撃可能）」等の古い表示のまま残る（実転送時 `enterActiveRun` L904 で閉じられるため実害は限定的）。
- **推奨修正**: `startPartyRun` 成功時に参加全メンバーの `RaidLobbyHolder` を閉じるか `lobbyGui.refreshIfViewing` を呼ぶ。

### [P2-2] リフトチャージ中に同方向へ再クリックすると ActionBar が一瞬 `0.0%` へ巻き戻る

- **重要度**: **P2（推奨）**
- **該当箇所**: `fugu-raid/src/main/java/dev/fugu/raid/RaidLiftService.java:268-273, 373-374`
- **問題内容**: チャージ中に同パッド・同方向を再度右クリックすると `tryBeginCharge` は既存 `ActiveCharge` を返してタイマーを維持するが、`onPlayerInteract` が無条件で `BLOCK_BEACON_ACTIVATE` を鳴らし `sendChargingFeedback(player, charge, 0.0, true)` を送るため、一瞬残り `2.0s` に戻ったように見える。
- **推奨修正**: 既に同一 `ActiveCharge` が進行中だった場合は新規開始エフェクトをスキップするか、実際の経過 progress を渡す。

### [P2-3] `FuguBag` 所持中のリフト盤クリック二重反応および着地支持ブロック検証の補強余地

- **重要度**: **P2（推奨）**
- **該当箇所**: `fugu-raid/src/main/java/dev/fugu/raid/RaidLiftService.java:331-345, 566-571`, `fugu-raid/src/main/java/dev/fugu/raid/RaidSessionGuardListener.java:122-127`
- **問題内容**:
  1. ラン中に `FuguBag` をメインハンドに持ってリフト盤を右クリックすると、`RaidSessionGuardListener` (`LOWEST`) がイベントをキャンセルしバッグ禁止メッセージを送り、続けて `RaidLiftService` (`NORMAL`, `ignoreCancelled` なし) もリフトを起動する（チャット拒否と ActionBar 起動が同時発生）。
  2. `RaidLiftService.isSafeDestination` (L566-571) は `destPad`（`POLISHED_BLACKSTONE_BUTTON`）・`destFeet`・`destHead` を検証しているが、ボタン直下 `destination.y() - 1` の支持ブロック（`COPPER_BLOCK` / solid）は未確認。
- **推奨修正**: `isSafeDestination` に支持ブロックの solid チェック（任意）を加え、バッグ所持時の優先挙動を整理する。

### [P2-4] 旧「レイドP3」文言・`config.yml` `interior-height`・Javadoc 件数・縮小後 `WorldBorder` の軽微な不整合

- **重要度**: **P2（推奨）**
- **該当箇所**:
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidWorldService.java:408, 1088, 1145`（プレイヤー向けメッセージに旧 `"レイドP3"` が残存）
  - `fugu-raid/src/main/resources/config.yml:16`（`interior-height: 6` と記載されているが `RaidConfig.java:89-91` は常に `RaidRoomHeight.MAX_INTERIOR_HEIGHT` (`9`) を返却）
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidRoomCatalog.java:19, 1146, 1168`（Javadoc が旧 36/12 テンプレート表記のまま、実装は `CATALOG_SIZE = 39` / 各テーマ 13）
  - `fugu-raid/src/main/java/dev/fugu/raid/RaidWorldService.java:1050`（`onBatchCompleted` の `applyWorldBorder` が旧階領域を含む `plan.clearRegions()` を渡しており、3F→2F 縮小直後のランのみボーダーが 3F 分広い）

---

## 観点別検証結果サマリー

| # | 監査観点 | 判定 | 根拠・確認内容 |
|---|---|:---:|---|
| 1 | 計画書 (`B-149-RAID-REBORN.md`) ＆ UI 規約 (`MINECRAFT-UI-DESIGN-SYSTEM.md` §5) | **PASS** | `RaidLobbyGui` は 54 スロット、`GOLD`+`BOLD` タイトル `ふぐレイド ロビー`、`GRAY_STAINED_GLASS_PANE` フィラー（空スペース・`ITALIC=false`）、全ボタン/ロア `ITALIC=false`、色使い（`AQUA`/`YELLOW`/`GREEN`/`RED`/`GRAY`）、`UI_BUTTON_CLICK` (`0.4f`/`1.2f`) すべて §5 準拠。 |
| 2 | 選別移植＆保護境界（`RaidProtectionListener` / `RaidSessionGuardListener` / P4 契約 / 禁止領域） | **PASS** | `FuguRaidPlugin.onEnable` で全 7 リスナー正常登録。`BlockBreak`/`BlockPlace` は `SessionGuard(LOWEST)`＋`Protection(HIGHEST)`＋`BuildGuard(HIGHEST)` で非 OP・ラン中・`PLACING` とも穴なし。爆発・バケツ・着火保護維持。`RaidDeathListener(LOW)` の `setCancelled(true)`＋`setKeepInventory(true)`＋`drops.clear()` により `DeathKeepListener(HIGHEST, ignoreCancelled=true)` は確実に非発動。42 スロット走査・PDC 分離・`pending-recoveries.yml` 原子書込・`RaidCommandGuard` Allowlist 退行なし。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の作業ブランチ編集なし（`git diff HEAD` 差分 0）。他モジュール変更は並列レーン（Wave 1B/2B/2C/4B）分と確認。 |
| 3 | `RaidTier`・可変天井高 (`RaidRoomHeight`)・`BOSS_ARENA` | **PASS** | `RaidTier` 全数値（T1: 2F/900s/1000/CD600/HP2000、T2: 3F/1200s/5000/CD900/HP4500、T3: 3F/1500s/15000/CD1800/HP8000/Mutator）一致。`RaidRunService`/`RaidWorldService` 配線で T1 2F・900s 動作および 3F→2F 再生成時の `dirtyRegions`→`previousRegions` による旧階クリア確認。`RaidRoomHeight` (5/6/7/9) と `carveZStub`/`carveXStub` の `isRoomWall` (`ly=4..interiorHeight` 閉塞)・`emittedCellBounds` による重複ゼロ編集・`floorClearRegions` (`floorY-4 .. floorY+14`)・`BlockData` preflight (`polished_blackstone_button[face=floor,facing=north]`) 正常。`BOSS_ARENA` 最上階配置・`LOOT>=1` 保証・20..25×9・`bossSpawn()` 中央足場整合・`RaidMobService.isSafeRoomType(BOSS_ARENA) == false` 確認。 |
| 4 | 専用リフト盤 (`RaidLiftService`) | **FAIL (P1-3)** | ジャンプ/しゃがみハンドラ皆無（旧 `RaidElevatorService`・`DAYLIGHT_DETECTOR` 参照 0）。`RaidSessionGuardListener.isBlockedInteractiveProp` でボタン/銅ブロック許可済み。非リフト銅ブロック/ボタン無反応・2.0s 単調時計・2.5m 離脱/死亡/退出/切断/ラン終了キャンセル・着地安全確認・中間階 Shift 切替すべて正常。**ただし `onPlayerInteract` L334 で `OFF_HAND` をキャンセルせず抜けるため P1-3 指摘。** |
| 5 | パーティ編成 ＆ `/raid` ロビー GUI・権限境界 | **FAIL (P1-1, P1-2)** | 最大 4 人上限・招待 60s TTL・リーダー移譲/解散・切断クリーンアップ・進行中ラン二重開始防止・GUI クリック/ドラッグ/シフト/番号キー全面遮断・`/raid` 権限境界（`seed`/`end`/`rebuild`/`map`/`metrics`/`test` の `fugu.raid.admin` 限定）は正常。**ただしオフライン/レイド内メンバー混入ガード欠落（P1-1）および GUI ソロ開始時の 1 人パーティ残留（P1-2）のため要修正。** |

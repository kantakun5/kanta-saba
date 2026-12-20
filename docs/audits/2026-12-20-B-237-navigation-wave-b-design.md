# B-237 詳細設計・監査契約照合書 — 専用 UI `← メニュー` 確定帰還 ＆ バニラ 3 設備コンテキストチップ

- **日付**: 2026-12-20
- **対象バッチ**: [B-237](../batches/B-237-NAVIGATION-WAVE-B-BACK-BUTTON-AND-VANILLA-HOOKS.md)
- **監査原典**: `C:\Users\12100f\Desktop\監査\B-237-NAVIGATION-WAVE-B-BACK-BUTTON-AND-VANILLA-HOOKS.md`
- **基準 `main`**: `8c4fc449`

---

## 1. 全 35 具象 `Screen` 完全照合表（対象 27 画面 ＋ 除外 8 画面）

`fugu-companion-fabric/src/client/java` 配下の全 `Screen` サブクラス 35 件を漏れなく照合し、各画面の **帰還先 `targetEntryId`（フォーカスのみ・自動実行なし）**、**離脱禁止ロック条件**、**確定時終了処理（画面所有・一回性）**、**通常 `ESC` の戻り先** を以下に定義する。

### 1.1 `← メニュー` 搭載・契約統一対象（27 画面）

| # | 画面クラス | 区分 | 帰還先 `targetEntryId` | 配置方式 | ロック（非活性 `active=false`）条件と理由表示 | `OPEN_MENU` 確定時の画面所有終了処理（1回のみ） | 通常 `ESC` の既存戻り先（不変） |
|---:|---|---|---|---|---|---|---|
| 1 | `TraderShopScreen` | 新規 | `"shop"` | 左ドック上端帯 | レイド中のみ | `draggingModel=false; notifyServerCloseOnce()` (`ShopNetworking.close()`) | `returnScreen` |
| 2 | `SignShopScreen` | 新規 | `"fugushop_browse"` | 左ドック上端帯 | レイド中のみ | `notifyCloseOnce()` (`SignShopNetworking.close()`) | `parent` |
| 3 | `FuguAuctionScreen` | 新規 | `"auction"` | 右ペイン上端帯（左は3タブ） | レイド中のみ | `notifyCloseOnce()` (`AuctionNetworking.close()`) | `parent` |
| 4 | `MarketTerminalScreen` | 新規 | `"kabu"` | 左ドック上端帯 | レイド中のみ | `notifyCloseOnce()` (`MarketNetworking.sendAction(close)`) | `parent` |
| 5 | `TreasuryTaxScreen` | 新規 | `"tax"` | 左ドック上端帯 | レイド中のみ | `notifyCloseOnce()` (`TreasuryNetworking.close()`) | `parent` |
| 6 | `CombatMenuScreen` | 新規 | `"combat_hub"` | トップバー（インベントリ戻ると閉じるの間） | レイド中のみ | `draggingModel=false`（サーバー close 不要） | `null`（ワールド） |
| 7 | `CombatRuneTreeScreen` | 新規 | `"combat_passives"` | トップバー2段目左端 | レイド中のみ | `pressedNodeId=""; draggingCanvas=false; draggingMinimap=false` | `returnScreen` |
| 8 | `HuntLobbyScreen` | 新規 | `"hunt"` | パネル上端帯（短画面時はヘッダ内安全枠） | レイド中のみ | `notifyServerCloseOnce()` (`HuntLobbyNetworking.sendAction("close")`) | `parent` |
| 9 | `FuguRaidScreen` | 移行 | `"raid_ui"` | 既存 `left.backToMenuBtn()` | レイド中（`RaidHudState` active） | `playClickSound(1.1f); notifyServerCloseOnce()` | `parent` |
| 10 | `FuguKomaBattleScreen` | 新規 | `"koma_loot"` | パネル上端帯（短画面時はヘッダ内安全枠） | `ANIMATING_BATTLE` 抽選決戦中（理由: `コマ決戦の抽選演出中はメニューへ戻れません`）＋レイド中 | `notifyServerCloseOnce()` (`KomaNetworking.close(encounterId)`) | `parent` |
| 11 | `FishingTerminalScreen` | 新規 | `"fishing"` | 左ドック上端帯 | レイド中のみ | `transitioningOut=true; notifyServerCloseOnce()` (`FishingNetworking.closeUi`) | `parent` |
| 12 | `EnchantForgeScreen` | 新規 | `"enchant_forge"` | 左ドック上端帯（短画面時は左ヘッダ右端） | `PHASE_FORGING`（3.8秒鍛造進行中、理由: `鍛造進行中はメニューへ戻れません`）＋レイド中（`PHASE_FORGING` 中は `ESC` も無視してサーバー確定まで保護） | `notifyServerCloseOnce()` (`ForgeNetworking.sendAction(close())`) | `null`（`PHASE_FORGING` 中は非離脱） |
| 13 | `FuguAlchemyScreen` | 新規 | `"alchemy"` | 左ドック上端帯 | レイド中のみ | `notifyServerCloseOnce()` (`AlchemyNetworking.close()`) | `parent` |
| 14 | `PetTerminalScreen` | 新規 | `"pet"` | 左ドック上端帯 | レイド中のみ | `transitioningOut=true; notifyServerCloseOnce()` (`PetNetworking.close()`) | `parent` |
| 15 | `FuguCookingScreen` | 移行 | `"cooking"` | 既存 `layout.menuBackBtn()` | レイド中のみ | `transitioningOut=true; notifyServerCloseOnce()`（※先行 `setScreen(parent)` を廃止し確定時のみ実行） | `parent` |
| 16 | `FuguLifeScreen` | 移行 | `"life"` | 既存 `layout.backButton()` | レイド中のみ | `transitioningOut=true; closeNotified=true; LifeClientNetworking.noteManualClose()` | `parent` |
| 17 | `FuguMapScreen` | 移行 | `"fugu_map"` | 既存ヘッダ左端 `76x18` | `returnScreen != null` 時は従来どおり `returnScreen` 復帰、`returnScreen == null` 時はレイド中ロック | サーバー close 不要（確定時に `HubMenuScreen` へ遷移、先行 `new HubMenuScreen()` 空画面生成を廃止） | `returnScreen` |
| 18 | `FuguGachaScreen` | 新規 | `"gacha"` | 左ドック上端帯（短画面時は右ヘッダ `旧`/スキップ左隣） | `juice.isAnimating()` 抽選演出中（理由: `ガチャ抽選演出中はメニューへ戻れません（スキップ後に移動可）`）＋レイド中 | `notifyServerCloseOnce()` (`GachaNetworking.close()`) | `parent` |
| 19 | `FuguCasinoScreen` | 新規 | `"casino"` | 筐体上端帯またはヘッダ内黒金枠ボタン（カジノ例外パレット調和） | Crash `FLYING` / Roulette `SPINNING` / Slot `SPINNING` / Coinflip `FLIPPING` / Blackjack `PLAYING`・`INSURANCE` 進行中（理由: `ゲーム進行中はメニューへ戻れません`）＋レイド中 | `notifyServerCloseOnce()` (`CasinoNetworking.close()`) | `parent` |
| 20 | `FuguLoungeScreen` | 新規 | `"lounge"` | パネル上端帯（短画面時はヘッダ内安全枠） | レイド中のみ | `notifyCloseOnce()` (`LoungeScreenCloseGuard` 一回性保証) | `parent` |
| 21 | `FuguCardTableScreen` | 新規 | `"lounge"` | パネル上端帯（短画面時はヘッダ内安全枠） | 着席かつ確定対局進行中（`isActiveCardMatchLocked(snapshot)`、理由: `対局進行中はメニューへ戻れません`）＋レイド中 | `notifyCloseOnce()` (`LoungeScreenCloseGuard` UI 購読解除のみ・対局放棄なし) | `parent` |
| 22 | `FuguRouletteScreen` | 新規 | `"lounge"` | パネル上端帯（短画面時はヘッダ内安全枠） | ベット確定済み（`viewerTotalBetUnits > 0`）または `SPINNING` 回転中（理由: `ベット確定・回転中はメニューへ戻れません`）＋レイド中 | `notifyCloseOnce()` (`LoungeScreenCloseGuard` 一回性保証) | `parent` |
| 23 | `FuguLifeGameScreen` | 移行 | `"lounge"` | 既存 `layout.backRect()` | `snapshot.viewerInConfirmedMatch()` 対局中（理由: `人生ゲーム対局中はメニューへ戻れません`）＋レイド中 | `playClick(); notifyCloseOnce()` | `parent` |
| 24 | `JukeboxSettingsScreen` | 移行 | `"jukebox_ui"` | 既存 `layout.backToMenuButton()` | レイド中のみ | 入力欄フォーカス解除（先行 `onClose()` を廃止し確定時のみ遷移） | `parent` |
| 25 | `TvControlScreen` | 新規 | `"fugu_tv"` | パネル上端帯（短画面時は木製ヘッダ右端） | レイド中のみ | サーバー close 不要（URL 未送信入力は拒否・タイムアウト時に保持） | `null` |
| 26 | `CombatHudLayoutScreen` | 新規 | `"hud_layout"` | ツールバー下段アクション行（HUD プレビュー非干渉） | レイド中のみ | `draggingPart=null; snappedX=false; snappedY=false; CombatClientSettings.flush(); MapClientSettings.flush(); setExternalEditorSuppressed(false)` | `returnScreen` |
| 27 | `ImagePickScreen` | 新規 | `null`（ホーム） | トップバー左端 `(8, 2, 72, 18)` | `osBusy || checking` ファイルダイアログ／検証中（理由: `ファイル処理中はメニューへ戻れません`）＋レイド中 | `loadTicket++; osTicket++; pickTicket++; loading=false; checking=false; osBusy=false; if (!finished) { finished=true; onCancel.run(); }` | `null`（`onCancel`） |

### 1.2 対象外（除外 8 画面 — 監査除外理由表）

| # | 画面クラス | 除外理由 |
|---:|---|---|
| 1 | `HubMenuScreen` | `/menu` 帰還先そのもののため対象外 |
| 2 | `ImagePreviewScreen` | チャット画像クリック拡大の一時ビューア。Dot 監査 §1 明記どおり既存の閉じ方と GPU テクスチャ解放ライフサイクルを維持 |
| 3 | `TabOverlayScreen` | `左Alt` 長押し中のみ表示されるホールド連動オーバーレイ（キー解放で即閉じる）のため対象外 |
| 4 | `PlayerQuickActionScreen` | プレイヤー Shift+右クリックで開く対面クイックアクション一時ポップアップのため対象外 |
| 5 | `WelcomeGuideScreen` | 初回参加時の「ようこそ」オンボーディングモーダル（`WELCOME_SHOWN` 一回性 ACK 契約・`はじめる` 単一導線）のため対象外 |
| 6 | `VoiceInputSettingsScreen` | バニラ `SoundOptionsScreen` から開くマイク入力デバイス設定サブ画面（親＝バニラサウンド設定へ `戻る`）のため対象外 |
| 7 | `VoiceMessageScreen` | バニラ `ChatScreen` から開く音声メッセージ録音サブモーダル（B-296 状態機械でチャット入力へ戻る）のため対象外 |
| 8 | `AdventureGuideScreen` | B-287 冒険ガイド（フッター `戻る` 既存）。現在並行稼働中の `B-304`（`wt-b304-adventure-hub-plaza`）が同ファイルを編集中につき、2026-12-20 ユーザー確認に基づきファイル競合防止のため本バッチ非接触 |

> 備考: `FuguBlockStudioScreen` は現行 `main`（`8c4fc449`）に未合流のため、Dot 監査 §1「先行スタブを作らない」に従いスタブ作成を行わない。

---

## 2. `MenuReturnCoordinator`（表示成功確定帰還の状態機械）

1. **要求開始 (`tryBeginReturn`)**:
   - 引数: `(nowMs, connected, serverSupported, raidActive, connectionGen, worldGen, screenToken, targetEntryId, canLeaveSupplier, onConfirmedExit)`。
   - `!connected` / `!serverSupported` / `raidActive` / `!canLeaveSupplier.getAsBoolean()` の場合は即 `REJECTED` を返し、`onConfirmedExit` もパケット送出も行わない（コマンド単発 `/menu` フォールバックでは表示成功を検証できないため閉じない）。
   - 同一 `(connectionGen, worldGen, screenToken)` で有効期限内（`5,000ms`）の未決要求がある場合は `DUPLICATE_IN_FLIGHT` として拒否する。
   - 直前要求から `250ms` 未満は `DEBOUNCED` として拒否する。
   - 通過時のみ `PendingReturn` を記録し、`HubNetworking.sendOpenRequest()` を送信する（送信失敗時は `PendingReturn` を即破棄して元画面を維持）。
2. **`OPEN_MENU` 到着時 (`onOpenMenuArrived`)**:
   - 現在表示中画面がロック中（`!HubMenuReturnGuard.canLeaveScreen(currentScreen)` または `raidActive`）であれば、未決要求の有無にかかわらず `OPEN_MENU` による画面上書きを**拒否**し、ロック迂回を防ぐ。
   - `PendingReturn` が存在する場合:
     - `nowMs <= expiresAtMs`、`connectionGen` 一致、`worldGen` 一致、`currentScreen == pending.screenToken`（元画面がまだ生きていること）、`pending.canLeaveSupplier.getAsBoolean() == true` をすべて満たす場合のみ確定する。
     - 元画面から別画面へ切り替わっていた場合やサーバー強制終了後（`currentScreen != pending.screenToken`）、期限切れ、ロック発生時は `PendingReturn` を破棄してこの遅延 `OPEN_MENU` 遷移を**無視**する（別画面を潰さず、消えた元画面も復活させない）。
   - 確定時: `PendingReturn` を先に消費クリアしてから `onConfirmedExit.run()` を **1 回だけ** 呼び、`HubMenuState` にスナップショット適用＋`targetEntryId` フォーカス（存在時のみカテゴリ＆カード選択、コマンド実行は一切しない）を行い、`new HubMenuScreen(focused)` を表示する。

---

## 3. バニラ 3 設備サイドチップ＆サーバー金床実コンテナ検証

### 3.1 金床（`AnvilScreen`）— 開いている実コンテナ検証（`fugu-enchant-bridge`）
- `ForgeAction.Kind.OPEN_CURRENT_ANVIL`（`fugu:forge_c2s` wire action `"OPEN_CURRENT_ANVIL"`）および `/forge open-current` を追加する（`ForgeEligibility.java` は一切編集しない）。
- `ForgeSessionService.tryOpenFromCurrentAnvilContainer(Player player, boolean companionSupported)`:
  1. `player.getOpenInventory().getTopInventory()` が `AnvilInventory` であることを確認。
  2. `top.getLocation()` が非 null、ワールド一致（`loc.getWorld().equals(player.getWorld())`）、禁止ワールドでない（`!fugu_raid*`）、ブロックが金床（`ForgeEligibility.isAnvilBlock(block.getType())`）、距離 `<= 6.5m`（`MAX_ANVIL_REACH`）であることを確認。
  3. プレイヤー権限、`!isForgeBusy(player.getUniqueId())`、`!worldStage.isAnvilBusy(anvilKey, player.getUniqueId())`、`!isAnvilChargingOrActive(block)` を確認。
  4. いずれか不成立ならチャット案内のみ送り、**開いている `AnvilScreen` を閉じず別の近傍金床も選ばない**。
  5. 全成立時: `useClassic = prefersClassic(playerId) || !companionSupported` を維持。`useClassic=true` は 54 枠 GUI でコンテナ入替、`useClassic=false` はサーバー側で先に `player.closeInventory()` を呼んで金床内アイテムをインベントリへ返却させてから `openAtAnvil(player, block, false)` で最新スナップショットを `fugu:forge_s2c` 送出する。
- `ForgeNetworking.java`: `ForgeSnapshotPayload` 受信時に `active == null || active instanceof AnvilScreen` を受け入れ、`AnvilScreen` がまだ開いていれば該当 `containerMenu` のみ閉じて `EnchantForgeScreen` へ遷移する。

### 3.2 醸造台（`BrewingStandScreen`）
- `AlchemyNetworking.canSend()` が `false`（未導入）なら `Mode.HIDDEN`。
- CTA `錬金図鑑を開く` 押下時は先に閉じず `AlchemyNetworking.open("DEX")` を送出。`FAL1` `open=true` 到着時に該当 `BrewingStandMenu` と一致する古いコンテナのみ閉じて `FuguAlchemyScreen`（図鑑タブ・薬屋リラ入手案内）を開く。炉の購入・設置・起動は一切しない。

### 3.3 かまど・燻製器（`FurnaceScreen` / `SmokerScreen`、溶鉱炉 `BlastFurnaceScreen` 除外）
- 3 状態判定:
  1. `COMPANION_UI`: `CookingNetworking.canSend() == true`。要約文言は `CookingClientState.get().hasSnapshot()` かつ `classicDishes().size() > 0` のとき `"6種の3D調理器具・定番" + count + "種＆AI料理"`、未受信時は `"レシピ図鑑・調理器具・AI料理"`。CTA 押下時は `/cook`（サーバー `CookingCompanionBridge.openUi("classic")`）を送出し、`FGCS` `open=true` 受信時に該当古いコンテナのみ閉じて `FuguCookingScreen` へ遷移。
  2. `CLASSIC_ONLY`: `CookingNetworking.canSend() == false` かつ Brigadier コマンドルート `cook`（または Hub 可視エントリ `cooking`）が存在。要約文言は `"レシピ図鑑・調理器具・AI料理"`。CTA 押下時はクライアントで `closeContainer()` を送らず `/cook dex` を送信し、サーバーの `openInventory` コンテナ入替に委ねる。
  3. `UNAVAILABLE`: 上記いずれもない場合は `Mode.HIDDEN`（オンボーディング初回フラグ等も非消費）。

### 3.4 `ContainerSideChipInputGuard`（`slot -999` 誤ドロップ完全遮断）
- `mouseDown(mx, my, button)` 時点で `plan.mode() != HIDDEN` かつ `(panelRect || toggleRect || ctaRect)` 内であれば当該 `button` ビットを `chipOwnedButtons` にラッチする。
- `button == 0` かつ有効ボタン（`toggleRect` / `ctaRect`）上のクリックのみ Widget へ通し、パネル地や `button != 0` の押下は `allowMouseClick` で `false` を返して `AbstractContainerScreen` への伝播を遮断する。
- 押下後にチップが折りたたみ縮小・移動・非表示化しても、ラッチ済みの `button` に対する `allowMouseRelease` で確実に `setDragging(false)`＋`return false` を返し、カーソル保持アイテムのコンテナ外ドロップ（`slot -999`）を 100% 防止する。

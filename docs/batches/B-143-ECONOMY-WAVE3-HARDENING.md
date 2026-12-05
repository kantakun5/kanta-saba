# B-143: 経済全体改修 Wave 3（P2P・市場・ガチャ・バッグ・保有集計・UX・周辺堅牢化）

- **状態**: 実装中（2026-12-05 起票）
- **前提**:
  - `B-140`（Wave 0 緊急止血）CLOSED PASS
  - `B-141`（Wave 1 経済コア・国庫分離・Oracle・AI・Jobs 累積課税・報酬基盤）CLOSED PASS
  - `B-142`（Wave 2 `fugu-server-shop` → `fugu-villager-bridge` 完全統合・`FuguServerShop` 廃止）CLOSED PASS
- **根拠監査書**: `C:\Users\12100f\.opencode\plan\economy-full-audit-2026-12-04.md`
- **対象モジュール（13 モジュール・5 非重複レーン並列）**:
  - **レーン 3A（P2P 取引・店舗・オークション）**: `fugu-trade`, `fugu-sign-shop`, `fugu-auction`
  - **レーン 3B（市場・ガチャ＆カジノ）**: `fugu-market`, `fugu-gacha`
  - **レーン 3C（バッグ・保有集計）**: `fugu-bags`, `fugu-holdings`
  - **レーン 3D（プレイヤー UX・エンチャント補強）**: `fugu-player-ux`, `fugu-enchant-bridge`
  - **レーン 3E（クラフト・戦闘・RPG・コマンドハブ）**: `fugu-crafting`, `fugu-combat`, `fugu-rpg`, `fugu-command-hub`

---

## 1. ユーザー確定方針（本バッチで厳守）

1. **通貨フロー 100% `SINK` 統一の完遂**:
   - ガチャ購入系（コモンチケ購入・`/gacha pull`・再抽選 `requestReroll`）→ **100% `SINK`（`postSinkChargeAsync`）** へ切替
   - プレイヤー UX 課金系（RTP・魔法の鏡・デスキープ）→ **100% `SINK`（`postSinkChargeAsync`）** へ切替
   - カジノ（Blackjack / Slot / Coinflip）→ **国庫（`00000000-0000-0000-0000-000000000001`）バンクロール維持**
   - 課税（SignShop / Trade / Auction / Market 手数料）→ **50% 国庫＋50% SINK 維持**
2. **Market 株価モブ討伐シグナル（ECO-C09）**:
   - `signal-cap-bps: 15 < noise-bps: 40` とし、基準活動量（baseline）との差分で正負両方向に反映＋平均回帰を導入（モブ 20 体で 100% 確定上昇 ATM を根絶）。
3. **非干渉制約**:
   - `docs/design/`・サイト・素材・本番 `C:\Users\12100f\Desktop\26.2 - コピー`・秘密ファイル・`playerdata`/`bags.yml` には触れない。
   - `fugu-combat`・`fugu-rpg` の既存未コミット B-131〜B-136（戦闘職/ルーンツリー/`Attack*`/`Runes*`/`JobSkillService`）を一切壊さない。

---

## 2. 各レーン実装タスク

### レーン 3A: `fugu-trade`, `fugu-sign-shop`, `fugu-auction`
1. **`fugu-trade`（ECO-C18, H-20, H-21, M）**:
   - 精算の attempt 番号化＋ステップ永続化：全額先ホールド、左税→右税の途中失敗時ロールバック、片側 `capture` 成功後はキャンセルせず完了まで再試行可能化、Core 非 ACTIVE 起動時は削除せず `ACTIVE` 待ち復旧。
   - `Phase.CAPTURED` になったら即座にペンディング移管して相手側プレイヤーの `/trade` ロックを即時解放（H-20）。
   - 取引中の死亡（`PlayerDeathEvent`）でエスクロー退避によるデス保険回避を防止（取引即時キャンセル＋通常死亡ドロップ/デスキープへ戻す）、`isDead()` 時の操作・承認拒否。
   - `TradePendingStore` / `TradePersistence` の原子的保存（一時ファイル書込→`ATOMIC_MOVE`＋付与前保存でクラッシュ Dupe 防止）。
   - `tax-percent` を `0..100` にクランプ、相手同意なしの強制 GUI ハイジャック抑止（招待承認式または距離・戦闘・GUI 開放チェック）。
2. **`fugu-sign-shop`（ECO-C15 完遂, H-16, H-17, H-18, H-19, M）**:
   - `inFlight` を全経路 `try/finally` で必ず解放、`ShopPriceParser` / 計算の `long` オーバーフロー防御（H-16）。
   - 課税の先ホールド化：`net + tax` を先に押さえて課税＋capture 完了後にのみアイテム引渡し（後払い免税の根絶）。
   - 決済中切断・死亡（`isDead()`）・店舗変更時の消失/地面ドロップ防止（オンライン満杯・オフライン・買取溢れを安全返却または郵便/ペンディング箱へ保全）。
   - バッグ（`fugu:bag_instance`）・中身入りシュルカー/バンドルの店舗格納・売買を PDC 直判定込みで完全拒否（H-18）。
   - 手動価格ウォッシュトレード抑制：Oracle 価格から極端に乖離した手動価格（または 0.01 コイン等の超低額）を `item_trade_log` へ流さないガードを追加（H-19）。
   - `readOnly()` 時の破壊保護（ゴースト店舗防止）、`ChestStock.canAddOne` の非破壊計算化＆非チェスト `Container`（かまど・シュルカー等）除外、`/fugushop browse|search` の未ロードチャンク同期ロード回避。
3. **`fugu-auction`（H-14, H-15, H-21, M）**:
   - `recovered == false`（起動復旧未完了）または `CANCELLED` 処理中の `/auction sell` を拒否（既存出品アイテム消失防止）。
   - `taxHoldId` の先解放廃止（本体 capture 完了後に税精算または分離ホールド化）、`sweep` が国庫保留分を勝者へ誤返金しないよう修正、`store.save` をメインスレッド上スナップショット＋原子的書込（`tmp`→`ATOMIC_MOVE`）化。
   - `AuctionPendingStore` の付与前保存＆原子的保存、`tax-percent` `0..100` クランプ、延長回数上限（例: 既定 5 回）、`isDead()` 検査。

### レーン 3B: `fugu-market`, `fugu-gacha`
1. **`fugu-market`（ECO-C09, ECO-C19, M）**:
   - `MarketCatalog` / `MarketBook` / `config.yml`: モブ討伐シグナルを `signal-cap-bps: 15`, `noise-bps: 40` に変更し、基準活動量との差分で正負両方向（低活動なら負）＋平均回帰（基準値への穏やかな引き戻し）を導入。
   - `MarketBroker`（ECO-C19）：売却は最初から **ネット額（`proceeds - fee`）** を支払い（手数料はエスクロー側精算、後払い手数料失敗による `SELL_GROSS_PAID` 全体フリーズを構造根絶！）、買付は **`notional + fee` 一括 hold**（片側焼却防止）。
   - 手数料下限（最小 1 minor＝0.01 コイン、1 コイン売買 0% 免除防止）、FX 急変停止の自動/管理者解除手段（`/market fx-resume` または自動クールダウン）、レート無変化時の毎時 60 秒ブラックアウト回避、過去日データ掃除。
2. **`fugu-gacha`（H-23, H-24, H-25, H-26, M）**:
   - **通貨フロー統一**: コモンチケ購入・`/gacha pull`・`requestReroll` の課金をすべて **`currency.postSinkChargeAsync(...)`（100% 焼却 SINK）** へ統一（カジノ BJ / Slot / Coinflip は国庫バンクロール維持）。
   - `GachaPullService`: Pull / Reroll のプレイヤー単位排他ロック＆ESC 閉鎖競合保護、`buyCommonTicket` の `UUID` 付与 `idem`、オフライン/満杯時の景品・チケ `/fugu claim` 郵便フォールバック。
   - `BlackjackService`: 孤立 hold 全回収、精算エラー検査（失敗時に勝利/返金嘘チャットを出さない）、固定キー `"bj-rel-ins-stale"` をセッション/UUID 一意化、ダブル＋ヒット同時操作遮断。
   - `SlotService`: 孤立 hold 回収と新規スピンのプレイヤー排他、勝利送金失敗時の明確ログ/リトライ安全化、`onDisable` 時の未付与当選チケを郵便フォールバック保全。
   - `CoinflipService`: 片側精算失敗時の返金/復旧処理、孤立 hold 回収、上限メッセージの minor→major 表示修正。

### レーン 3C: `fugu-bags`, `fugu-holdings`
1. **`fugu-bags`（H-29, H-30, M）**:
   - `BagStore.saveAsync()`: メインスレッド上で全バッグ内容のイミュータブルスナップショットを作成し、非同期 IO で一時ファイル書込→`ATOMIC_MOVE`（ConcurrentModification・クラッシュ破損・複製防止）。
   - 再オープン時の `OPEN` ロック喪失防止（既に別ビューで開いているバッグへの二重オープン抑止・クローズ時所有チェック）。
   - `BagHoldingsReporter`: サーバー再起動・バッグ消滅時に残留ファントム在庫を確実にゼロ更新／パージできるよう連携。
2. **`fugu-holdings`（H-30, L）**:
   - メモリ保持フラグ依存のファントム在庫を解消（セッション ID / リセット機構または起動時/初回スキャン時の古いソース別残存レコード掃除で、再起動後の二重計上を防止）。
   - `StackReader`: バニラ `BundleMeta`（中身入りバンドル）、`DecoratedPot`（飾り壺）、シュルカー本体の計上整合。

### レーン 3D: `fugu-player-ux`, `fugu-enchant-bridge`
1. **`fugu-player-ux`（H-31, H-32, M）**:
   - **通貨フロー統一**: `EconomyClient` および `RtpService` / `MirrorService` / `DeathKeepService` の課金を **100% `SINK`（`postSinkChargeAsync`）** へ統一（残存 hold 経路があれば `captureHoldAsync` 失敗時に必ず `releaseHoldAsync`）。
   - RTP / 魔法の鏡 / デスキープ課金完了後の切断・戦闘突入・期限切れ時に確実に返金（`postSourceRewardAsync`）するガードを追加。
   - `DeathKeepPricing`: シュルカー/バンドル中身再帰査定・エンチャント査定・極端ポーション（`fugupotions:kind`）・ガチャチケ（`fugu:gacha_ticket_rarity`）査定を網羅、Oracle 停止時は 0.80 コイン格安回収ではなく安全フォールバック下限を適用、`long` オーバーフロー防御。
   - `DeathKeepListener`: `PlayerDeathEvent` 優先度を `HIGH` 等へ調整（`VanishingCurseListener` との `MONITOR` 競合・消滅の呪い回避を防止）、`DeathEscrowStore.byId` の期限切れ定期掃除。
   - `RtpItemListener` / `MirrorItemListener`: 簡易表示名判定から専用 PDC 判定へ強化（金床改名による権限バイパス防止、既存品との後方互換は設定/移行に配慮）。
2. **`fugu-enchant-bridge`（H-34）**:
   - `ToolEnchantListener`: 超高レベル幸運（Fortune）での未成熟作物（`Ageable` age < maxAge）・`SEA_PICKLE`・`GLOWSTONE`（設置ブロック含む）無限増殖を遮断。
   - シルクタッチ（または採掘）でのプレイヤー自前設置ブロック破壊による無限ガチャチケ掘りを遮断（プレイヤー設置ブロック除外）。

### レーン 3E: `fugu-crafting`, `fugu-combat`, `fugu-rpg`, `fugu-command-hub`
1. **`fugu-crafting`（H-35）**:
   - `CraftListener`: 革防具染色・作業台修理レシピでのアフィックス破壊および染料 1 個による無限リロールを遮断（染色/修理時は既存アフィックスを保持または再抽選禁止）。
   - カーソル満杯連打等で実際にクラフト結果を受け取れていない（キャンセル/未消費）場合はクラフト XP 付与・アフィックス生成を行わない。
2. **`fugu-combat` & `fugu-rpg`（H-36, M）※B-131〜136 非干渉厳守**:
   - `HuntListener`（`fugu-rpg`）× `CombatParticipationService`（`fugu-combat`）：ハントボス演出死亡時でも Combat 側報酬（XP/証/ボススキル）が確実に発火するようにし、`ignoreCancelled = true` 付与、非演出時のコイン二重付与を防止。
   - `HuntRewards` / `CombatRewards` / `MailboxRewards`: メインスレッド同期 DB ブロックを非同期化し、Core 非 ACTIVE 時に虚偽の「保留」チャットを出さない。
   - `CombatParticipationService` / 仮想倉庫満杯時：満杯でスキルを付与できない場合はドロップまたは郵便フォールバックしてスキル消失・天井リセットを防止。
3. **`fugu-command-hub`（M）**:
   - `PriceBasketCommand` / `PriceBasketHistory`: `/bukka` 実行ごとのメインスレッド同期ファイル読書きをメモリキャッシュ＋非同期保存へ変更（連打 DoS 防止）、一時的な Oracle 欠損時に当日履歴ファイルを空/欠損値で上書き破壊しない保護。

---

## 3. 検証・受け入れ条件

1. 全 13 対象モジュールのクリーンビルド＆単体テスト **失敗 0**（新規追加の回帰テストを含む）。
2. 独立パトロール（Gemini 4 Neon・複数班並列）で全レーン **P0: 0 / P1: 0 PASS**。
3. 検証サーバー `C:\Users\12100f\Desktop\26.2` へ変更 JAR をバックアップ退避後にステージし、新規実機検証シナリオ `b143-wave3-hardening.mjs` **2 回連続 PASS**＋既存主要回帰（`auction`, `casino-limits`, `tax`, `market-basic` / `trade` / `sign-shop` / `b142-shop-unification` 等）全 PASS、スクリーンショット証跡を目視確認。
4. 検証報告書 `docs/audits/2026-12-05-B-143-verification.md` を作成し、`docs/STATUS.md` を更新してクローズ。本番 `26.2 - コピー` は未変更維持。

# B-109b — 実クライアント指摘の追補

状態: **実装・検証サーバー反映済み（実クライアント確認待ち）**（2026-10-25）  
親: B-109（同期DB・表示）。B-109 は実クライアント目視待ちのため、その指摘をここで直す。本番は触らない。

## 直すこと

### 1. エンチャント付き階段の二重ドロップ

- `PlacedEnchantSnapshotListener.onPlace` が手元スタックをそのまま保存している
- 階段を2個スタックから1個置くと、スナップショットに2個分が残り、壊すと2個返る
- 保存時に `amount=1` を強制する
- 既存 `placed-enchant-snapshots.yml` の amount>1 も読み込み時に1へ補正する
- `ToolEnchantListener.onBreakSilk` の手動ドロップは `event.getDrops().clear()` + `setDropItems(false)` をセットにする

### 2. 壺・書見台のエンチャント剥げ

- `PlacedEnchantSnapshotListener.restoreSnapshot` が先に `snapshots.remove` してから
  `TileState && !Container` を拒否している
- 壺・書見台は非ContainerのTileStateなので、スナップショットだけ消えてバニラの剥げたアイテムが落ちる
- 削除を復元確定後へ移し、非ContainerのTileStateも復元対象にする
- Container（チェスト/シュルカー）は今までどおり中身を復元する
- 書見台の本など中身は必要なら個別に返す（今回はエンチャント保持を優先し、中身の扱いをコメントで明記）

### 3. UIの右下統一と「閉じる＝一つ前へ」

- 54枠は slot 53、27枠は slot 26 に「閉じる」を統一
- `/menu` の閉じるを 8 → 53
- `/menu` のサウンドボードを 36 → 46。ブラックジャック 46→47、コイントス 47→48、スロット 48→49
- `/soundboard` に 53 の「閉じる」を追加（メニューへボタンは置かない）。押したら `/menu` に戻る
- `/trade` の相手選択GUIに 53 の「閉じる」と、相手不在時の表示を追加
- `/gacha` の閉じるを 22 → 26
- `/shop` の閉じるは、カテゴリ一覧ではカテゴリへ、HOME では `/menu` へ
- 既存の `/daily` / `/loginreward` / `/onlinebonus` などは `MenuItems.closeToHub` の挙動に合わせる
- `HubCatalogTest` に「コンテンツ行は0列目を使わない」を追加

### 4. `/shop` チケットの 4/5 表示

- 購入は非同期なのに、`ShopGuiListener` が購入直後に refresh している
- 購入完了コールバックで refresh する
- `/gacha` の BUY1/BUY5 も同じ
- `/shop` の固定文言「Common 100コイン・日5枚」と `(minor/100)+".00"` を service の値へ

### 5. トレード

- 相手不在時は正常。相手選択GUIの空表示と閉じるだけ追加
- 実取引は2クライアントで確認する（自動化するなら検証だけ一時 offline-mode + fugubot）

## 検証

- `./gradlew test` **BUILD SUCCESSFUL**（159 tasks）
- 検証サーバー: Paper PID 10080、全 Fugu 23 プラグイン、起動エラーは ProposalBridge の verify 用 dev secret 警告のみ
- 実クライアント確認済み: `/menu` の行揃え、`/shop` チケット 5/5、`/trade` 相手不在表示
- 扉の上側を壊した時のエンチャント保持は再テスト待ち（下側スナップショットの組を追加）
- 本番、playit、秘密、プレイヤーDBを触っていない

## 結果（2026-10-25）

### 1. 階段の二重ドロップ

- `PlacedEnchantSnapshotListener.onPlace` の保存を `one(hand)` に変更し、常に amount=1 にした
- `placed-enchant-snapshots.yml` の読み込み時に amount>1 を1へ補正して保存し直す
- これで「2個スタックから1個置いたのに2個返る」を止めた

### 2. 壺・書見台のエンチャント剥げ

- `restoreSnapshot` が先にスナップショットを消して `TileState && !Container` を拒否していたのを修正
- 非ContainerのTileStateも復元対象にし、元のエンチャント付きアイテムをドロップ
- 書見台は本、壺は中身も個別にドロップ
- Container（チェスト/シュルカー）は従来どおり中身を復元

### 3. UI

- `/menu` の閉じるを 8 → **53**、サウンドボードを 36 → **46**
- ブラックジャック 47、コイントス 48、スロット 49 に移動
- `/soundboard` に 53 の「閉じる」を追加。押すと `/menu` へ戻る
- `/gacha` の閉じるを 22 → **26**
- コアの 27枠メニュー（実績・座標・難易度・残高・HUD・ログイン・接続）の閉じるを **26** に統一
- `/trade` の相手選択に閉じる53、相手不在時のバリア表示を追加
- `/shop` はカテゴリ一覧で閉じるとカテゴリへ、HOMEで閉じると `/menu` へ
- `HubCatalogTest` に「コンテンツ行は0列目を使わない」を追加

### 4. `/shop` チケットの 4/5

- `GachaTicketShopService.buyCommonTickets(Player, int, Runnable after)` を追加
- 購入完了（成功・失敗）のメインスレッド処理の最後に `after`
- `/shop` と `/gacha` の購入後 refresh をコールバックへ移動
- `/shop` の固定「100コイン・日5枚」を service の値と `currency-scale` に変更

### 5. トレード

- ログでは相手不在の `/trade` のみ。コード不具合はなし
- 相手選択GUIの空表示と閉じるを追加
- 実取引は2クライアントで確認する

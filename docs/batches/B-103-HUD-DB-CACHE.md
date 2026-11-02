# B-103 — HUD の日次DB負荷を下げる

状態: **CLOSED**（2026-10-24。実クライアントでHUDの残高表示・取引後の更新を確認）  
親: B-100（本番前の総点検）。監査の P1「HUD が5tickごとに同期DB」の対応。

## 問題

`CompanionHudPublisher` は 5 tick（約4回/秒）ごとに、オンラインの各プレイヤーについて
`CurrencyService.getBalance` を呼んでいた。

`CurrencyCore.getBalance` は SQLite の単一ライターに `submitAndJoin` し、
`ensurePlayerAccount`（UPSERT）＋残高SELECTを毎回実行する。
プレイヤー数 × 4回/秒の同期DBアクセスになり、HUDの更新のたびにメインスレッドが待つ。

## 方針

- 残高は **プレイヤーごとに5秒キャッシュ**（`companion-hud-balance-cache-ms`）
- HUD tick はキャッシュを読むだけで、SQLiteを待たない
- キャッシュが古いときは **非同期で1回だけ** `getBalance` を投げ、完了後にHUDを再送
- 残高が変わる取引は `CurrencyCore.addCommitListener` → `refresh(playerId)` で
  キャッシュを即時無効化し、次のHUDで新残高を返す
- 初回参加時は、残高取得が終わるまで state を送らず、0が一瞬出るのを避ける
- `HudStatePublisher.snapshotWithBalance(long)` を追加し、DBを触らずに
  `StateS2C` を組み立てられるようにする

## 変更

- `CompanionHudPublisher`
  - `balanceCache`（minor / fetchedAt / loading）
  - `ensureBalance` / `fetchBalanceAsync` / `sendToAfterFetch`
  - join / hello / commit refresh は取得完了待ち、通常の5tick配信はキャッシュ読み
- `HudStatePublisher.snapshotWithBalance(long)`
- `fugu-core-plugin/src/main/resources/config.yml`:
  - `companion-hud-balance-cache-ms: 5000`
- `CompanionBridgeServicesTest`: cache経由のsnapshotが `getBalance` を呼ばないことを確認

## 結果（2026-10-24）

- `:fugu-companion-bridge:test` / `:fugu-core-plugin:test` 成功
- 検証サーバー: Paper PID 6008、`Companion HUD balance cache ms=5000`、`intervalTicks=5`
- DBアクセスはプレイヤーあたり **最大0.2回/秒**（5秒に1回）。取引時は即時1回
- 残り: 実クライアントで (a) 参加時に残高が正しく出る、(b) 買い物/売却後に1秒以内に更新、
  (c) `/hud` の表示切替が壊れていない、を確認 → **2026-10-24 ユーザー確認「いいねできてる」**
- 必要なら `companion-hud-interval-ticks` を 10 に上げてパケットも半減できる（今回は5のまま）

## 非ゴール

- HUDプロトコル/Companionの変更
- 残高のDBスキーマ変更
- 本番配備（B-092）

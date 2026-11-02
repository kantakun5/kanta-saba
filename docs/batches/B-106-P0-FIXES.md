# B-106 — P0だけ先に直す

状態: **CLOSED**（2026-10-25。3件のP0を修正し、検証環境へ反映）  
親: B-105（浅い実装の総ざらい）。ユーザー判断: P0だけ先に。

## 対象（3件）

### P0-1 Trade の SETTLING 中キャンセル

- `TradeService.cancel` / `cancelByPlayer` が `SETTLING` を弾く
- GUI のキャンセルボタンを精算中は「精算中…」の無効表示にする
- `TradeLogic.canCancel(Phase)` を追加し、単体テスト
- 目的: 返却と capture の二重実行を止める

### P0-2 `link-required` の fail-open

- DiscordSRV の link source が attach していない、かつ allowlist も空なら、
  **link enforcement を登録しない**（全員キックを避ける）
- attach 成功後に enforcement を登録する
- 起動時に一度だけ SEVERE で「fail-open 中」と出す
- `DiscordSrvLinkSource.tryCreate` の 2秒ごとの warning を FINE に下げる
- `LinkEnforcementPolicy` を純関数化し、単体テスト
- 目的: DiscordSRV のトークン不正・起動遅延で全員ロックアウトしない

### P0-3 LevelledMobs の本番手順

- `merge-levelledmobs-rules.ps1` に `-AllowProduction` を追加
- 本番 Target + `-ApplyLevelledMobsRules` のときだけ stage が `-AllowProduction` を渡す
- 検証 Target では従来どおり本番パスを拒否
- 目的: B-092 手順6が実行可能になり、stage が途中で throw しない

## 非ゴール

- B-105 の他のP1/P2（SignShop、Villager、orphan hold、PriceOracle apply、Jobs、RTP/鏡/デスキープ、Hunt、media token 等）
- B-092 本番配備そのもの
- 本番、playit、秘密、プレイヤーDB

## 検証

- `:fugu-trade:test` / `:fugu-discord-hub:test`
- `merge-levelledmobs-rules.ps1 -AllowProduction` を temp 出力で実行
- `stage-prod-26.2.ps1` の構文確認
- FuguTrade / FuguDiscordHub を検証環境へ反映し、Paper 再起動
- 検証サーバーは `link-required=false` のまま。fail-open は単体テストで担保
- Trade の2人実クライアントは環境が無いため、phase guard の単体テストで担保

## 完了条件

- [x] Trade の SETTLING キャンセルがコード・GUI・テストで塞がっている
- [x] link-required の fail-open がコード・テストで担保されている
- [x] LevelledMobs の本番手順が `-AllowProduction` で通る
- [x] 検証環境に反映し、起動ログにエラーがない
- [x] 本番、playit、秘密、プレイヤーDBを触っていない

## 結果（2026-10-25）

- **Trade**: `TradeLogic.canCancel` を追加。`cancel` / `cancelByPlayer` は SETTLING を拒否。GUI は精算中「精算中…」の無効表示。`TradeLogicTest` 成功
- **link-required**: `LinkEnforcementPolicy` を追加。DiscordSRV未attach＋allowlist空なら enforcement を登録せず SEVERE で fail-open。attach 後に登録。`DiscordSrvLinkSource` の2秒warningをFINEへ。`LinkEnforcementPolicyTest` 成功
- **LevelledMobs**: `merge-levelledmobs-rules.ps1 -AllowProduction` を追加。stage は本番＋`-ApplyLevelledMobsRules` のときだけ渡す。temp 出力で 16,979 bytes / `fugu-day-scaling` を確認
- 検証環境: `FuguTrade` / `FuguDiscordHub` を反映し、Paper PID 7316 で再起動。`Link enforcement=off`（検証は link-required=false）、DiscordSRV attach 成功、エラーなし
- 2人実クライアントの Trade キャンセルと、DiscordSRV停止時の link-required は環境が無いため単体テストで担保

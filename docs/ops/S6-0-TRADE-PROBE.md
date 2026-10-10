# S6-0 LIVE — trade primitives probe

親: [S6-MARKET.md](../progress/S6-MARKET.md)  
前提: stage 済み FuguCore（V2 migration 適用）

## コマンド（プレイヤー名でOK・UUID不要）

| コマンド | 意味 |
|----------|------|
| `/fugu hold <売り手名> <金額>` | 自分の金を預かり中にする |
| `/fugu capture` | 直前の hold を売り手へ確定 |
| `/fugu capture <売り手名>` | その相手向け hold を確定 |
| `/fugu release` / `/fugu release <売り手名>` | 預かりを自分へ戻す |
| `/fugu transfer <相手名> <金額>` | 即時送金（hold なし） |
| `/fugu holds` | 自分の未確定 hold 一覧 |

## 手順（短）

1. 二人オンライン
2. 買い手: `/fugu hold sato_u 1.00`
3. 買い手: `/fugu capture`（または `/fugu capture sato_u`）
4. どちらも `/fugu balance` で確認
5. 任意: `/fugu transfer sato_u 0.50`

結果をくれれば `s6-0-live-*.json` を埋めて S6-0 をクローズする。

## LIVE 結果（2026-08-08）

**PASS** — `kanntakun05` / `poterian0818`

- capture 1.00 → 残高 26.72 / 状態=完了
- release 1.00 → 残高 27.72 / 状態=取消し済み
- transfer 1.00 → 残高 26.72
- `sato_u` 向け capture 失敗は hold 相手違い（想定どおり）
- 証拠: `distribution/spikes/evidence/s6-market/s6-0-live-2026-08-08.json`

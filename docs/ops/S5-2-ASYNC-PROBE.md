# S5-2 LIVE probe

親: [S5-JOBS-AXMINIONS.md](../progress/S5-JOBS-AXMINIONS.md)  
前提: `stage-prod-26.2.ps1 -StageS5` 済み（FuguCore に `asyncreward` 同梱）

## 手順

1. サーバ再起動（`Desktop\26.2\start.bat`）
2. OP で参加
3. 実行:

```text
/fugu status
/fugu balance
/fugu asyncreward 1.00
/fugu balance
```

## 期待

| チェック | 期待 |
|----------|------|
| status | `currencyService=FuguCore` |
| asyncreward | `asyncreward ok replay=false operation=<uuid> after=<before+1>` |
| balance | 直前より **+1.00** |
| ログ | `[FuguCore] asyncreward ok player=... operation=...` |

結果を教えてくれれば `s5-2-live-*.json` を埋めて S5-2 をクローズし、S5-3 に入る。

## LIVE 結果（2026-08-06）

**PASS** — 証拠: `distribution/spikes/evidence/s5-jobs-axminions/s5-2-live-2026-08-06.json`

- `currencyService=FuguCore`
- `2.00` → `asyncreward 1.00` → `3.00`
- `operation=bcaf1df6-dbec-44ce-b1e6-aa75dce1edf2` / `replay=false`

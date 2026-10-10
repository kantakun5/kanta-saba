# S0〜S3 サーバー側 — 片付けチェックリスト

更新: 2026-08-03  
前提: サーバー側仕上げの受入（claim / nosave / ACTIVE / Vault）は LIVE PASS 済み。  
**この片付けバッチは完了。** 当時の「次は S4」は記録。いまの位置は [STATUS.md](../STATUS.md) / [ROUTE-VS-NOW.md](ROUTE-VS-NOW.md)。

## A. 書類・証拠の整合 — **完了**

| ID | 作業 | 状態 |
|----|------|------|
| A1〜A5 | STATUS / S4 PAUSED / 古い記述修正 / evidence 索引 / README 整合 | **済** |

## B. 残り穴 — **完了**

| ID | 項目 | 状態 | 片付け結果 |
|----|------|------|------------|
| B3 | vault-exclusive 競合 | **済・対象外** | `b3-vault-exclusive-out-of-scope.json` |
| B4 | BootGate deploymentId 照合 | **済・意図的に薄い** | `b4-bootgate-intentionally-thin.json` |
| B5 | stage Discord 混入 | **済** | `stage-prod-26.2.ps1 -SkipDiscord` |
| B2 | login 報酬冪等 LIVE 証拠 | **済** | `b2-login-reward-replay-2026-08-03.json` |
| B6 | selftest / claim path | **済** | `b6-selftest-claim-path-2026-08-03.json` |
| B1 | companion-required=true 実機 | **PASS** | キック `MISSING_MOD` + restore 後通常参加（`b1-companion-required-pass-2026-08-03.json`） |

## C. 意図的に触らない（片付け対象外）

- Fabric Companion / packwiz / HUD  
- D-019 dual approval / D-016 完全 FSM  
- Vault 非同期 write  
- S4 の identity registry adopt / TAB / 画像  
- Jobs / AxMinions / QuickShop  

## D. 完了の定義 — **満たした**

1. STATUS 本線 → **S0〜S3 片付け完了 → S4 再プラン**  
2. B 全項目が PASS / 対象外 / 意図的に薄い と文書化  
3. evidence に最終スナップショットあり（`s0-s3-cleanup/`）  
4. S4 停止時点の到達点が progress に残っている  

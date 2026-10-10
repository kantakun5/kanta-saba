# S4 Discord Hub — 実装記録

更新: 2026-08-03  
状態: **フル S4 ゲート LIVE PASS**（画像・外部 AI・emoji/Soundboard は対象外のまま）  
いまの位置: [STATUS.md](../STATUS.md) / [ROUTE-VS-NOW.md](ROUTE-VS-NOW.md)  
再プラン: [S4-DISCORD-REPLAN.md](S4-DISCORD-REPLAN.md)  
範囲: DiscordSRV 必須リンク + 双方向テキスト + identity adopt + TAB presence + catch-up stub  
（画像・emoji・Soundboard・外部 AI は対象外）

## LIVE 到達点（2026-08-03 停止時点＝ベースライン）

| ゲート | 結果 |
|--------|------|
| DiscordSRV online (JDA) | PASS |
| FuguDiscordHub 有効（HandlerList 修正後） | PASS |
| `/fugudiscord status` / youLinked | PASS |
| MC↔Discord 双方向チャット | PASS |
| link grace | PASS |

## 再プラン決定

- **フル S4**（選択肢③）  
- chat 正本は DiscordSRV 維持  
- stage `-SkipDiscord` は S0〜S3 再検証用に残す  

## 実装フェーズ進捗

| Phase | 状態 |
|-------|------|
| 1 identity adopt | **LIVE PASS**（revision=3 / ALREADY_BOUND） |
| 2 evidence matrix | **PASS**（`phase2-link-deny-matrix-2026-08-03.json`） |
| 3 presence → TAB | **LIVE PASS** — PAPI `online` + TAB 表示確認 |
| 4 catch-up stub | **LIVE PASS** — `[MC→DC] … test` 表示 |

## TAB / PlaceholderAPI

- Pin: TAB **6.1.0** / PlaceholderAPI **2.12.3**
- Expansion: `%fugudiscord_presence%` `%fugudiscord_discordid%`
- Seed: `distribution/configs/tab/groups.yml` → stage 時に `plugins/TAB/groups.yml` が無いときだけコピー
- 確認: `/papi parse me %fugudiscord_presence%` → TAB リストに `[online|unknown|…]`

## Phase 1 LIVE

- `personId=person-1ee71dfe-929b-4408-bba3-f91226483664`
- `identityRevision=3` / adopt `ALREADY_BOUND`
- evidence: `distribution/spikes/evidence/s4-discord/phase1-identity-live-2026-08-03.json`

## Phase 1 メモ

- DB: `plugins/FuguDiscordHub/identity-registry.sqlite`
- principals: `mc:<uuid>` / `discord:<id>` → 同一 `person_id`
- 競合: fail-closed + 既定 kick（`identity-kick-on-conflict`）
- コマンド: `/fugudiscord status`（personId/revision）、`/fugudiscord adopt`

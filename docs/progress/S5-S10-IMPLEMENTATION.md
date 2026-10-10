# S5〜S10 実装ロードマップ（ゲートの採用正本）

更新: 2026-08-21（S5〜S10 縦スライスは閉じた。8/10 以降の積み上げは STATUS / [ROUTE-VS-NOW.md](ROUTE-VS-NOW.md)）  
由来: 別チャットの canvas `s5-s10-implementation-roadmap.canvas.tsx`（Cursor canvases）を docs に採用  
ゲート定義の原文: [ROADMAP-S4-S10.md](../ROADMAP-S4-S10.md)  
進捗正本: [STATUS.md](../STATUS.md)

このファイルは **S5〜S10 の entry/exit ゲート**。閉じたあとの体験積み上げと「次は何か」は書かない。

## 方針

- Stage は「実装完了」ではなく **本番有効化ゲート**
- 金額・率・容量・UX・製品別パラメーターは **別相談完了まで deferred**（コード既定値で埋めない）
- 未検証 artifact の `UNVERIFIED_PLACEHOLDER` は production BOM に載せない
- Bridge → Core API 一方向。Bridge に SQLite/SQL を持ち込まない

## 推奨順序

| Stage | 内容 | いま |
|-------|------|------|
| S5 | Jobs Reborn + AxMinions（seller なし） | **CLOSED PASS（2026-08-08）** |
| S6 | Market / 自作 shop | **CLOSED PASS（2026-08-09）** |
| S7 | Gacha / Casino | **LIVE PASS** + 深化（loot / coinflip / BJ / スロット）— [ops/S7-S8-FRIEND-SMOKE.md](../ops/S7-S8-FRIEND-SMOKE.md) |
| S8 | RPG Progression | **LIVE PASS**（攻撃スポーク）。他スポークは D-066 で停止 |
| S9 | Media Gateway | **S9-0〜S9-3 + I-005 LIVE PASS** — [S9-MEDIA.md](S9-MEDIA.md) |
| S10 | AI workers（proposal-only） | **S10-0〜S10-3 LIVE PASS** — [S10-AI-WORKERS.md](S10-AI-WORKERS.md) |

## S5 フェーズ（詳細は [S5-JOBS-AXMINIONS.md](S5-JOBS-AXMINIONS.md)）

| ID | 内容 | 並行 |
|----|------|------|
| S5-0 | 基準線・スコープ固定 | spike 準備可 |
| S5-1 | CMILib/Jobs/AxMinions 互換 spike | S5-2 設計と並行可 |
| S5-2 | Core 非同期 API + Bridge 境界 | — |
| S5-3 | Jobs 縦スライス | — |
| S5-4 | AxMinions 基本縦スライス | S5-3 契約後並行可 |
| S5-5 | 統合・復旧・本番 gate | — |

## S6〜S10 対応（要約）

| Stage | 先に必要なもの | 最初のフェーズ |
|-------|----------------|----------------|
| S6 | S5 完了 + 取引プリミティブ | S6-0 共通 transfer/hold/capture → [S6-MARKET.md](S6-MARKET.md) |
| S7 | S6 + D-019 高リスク修復 | S7-0 policy 受領（未決は disabled） |
| S8 | S5 minion 基準 + entitlement | S8-0 進行 source 決定 CP |
| S9 | Companion + Discord + privacy | S9-0 脅威/privacy gate → [S9-MEDIA.md](S9-MEDIA.md) |
| S10 | D-019 + 契約 | S10-0 契約/threat model |

## D-022 との関係

フル D-022（Fabric 必須・dual approval・完全 maintenance FSM・HUD）は **S5〜S10 の各本番有効化とは別軸**。  
不足している cross-cutting は各 Stage の entry で明示し、足りなければ有効化しない。

# S4 Discord Hub — 再プラン（フル ROADMAP）

更新: 2026-08-03  
決定: ユーザー選択 **③ フル S4**（`person_id` adopt + TAB presence + catch-up stub）  
前提 LIVE: 必須リンク + DiscordSRV 双方向チャット（2026-08-03 PAUSE 時点）

## ゴール（ROADMAP S4 ゲート）

| ゲート | 方針 |
|--------|------|
| Identity binding | DiscordSRV リンク確認後に Hub が `mc:<uuid>` / `discord:<id>` を同一 `person_id` へ bind。競合は fail-closed |
| Bidirectional chat | **正本は DiscordSRV のまま**（Hub は中継しない・観測 + catch-up buffer のみ） |
| Async / circuit | catch-up・presence 更新は main thread をブロックしない。障害時は該当機能だけ停止 |
| TAB presence | Hub 内 cache。invisible → offline。TAB/Placeholder へ供給（TAB 本体 pin は本バッチで実施） |
| Catch-up stub | `/fugudiscord catchup` — 短期 buffer の redact 抜粋。**外部 AI なし** |
| Images / emoji / Soundboard | **対象外**（I-005 / P3+） |

## 責務境界（確定）

```mermaid
flowchart LR
  Player --> DiscordSRV
  DiscordSRV -->|link + chat SOT| Discord
  Player --> Hub
  Hub -->|join policy + grace| DiscordSRV
  Hub -->|bind mc/discord principals| IdentityRegistry
  Hub -->|presence cache| TabPlaceholders
  Hub -->|redacted buffer| CatchUp
```

- DiscordSRV: account link DB、MC↔Discord chat 配送  
- FuguDiscordHub: link 強制、identity adopt、presence、catch-up stub、観測  
- IdentityRegistry: Hub データ dir の独立 SQLite（Core DB に混ぜない）  
- link 情報を DiscordSRV から別 DB へ丸コピーしない（person 相関だけ書く）

## フェーズ

| Phase | 内容 | 受入 |
|-------|------|------|
| **1** | `LinkIdentityAdopter` + join/grace 後 adopt + status 表示 | 単体 + LIVE: `/fugudiscord status` に personId/revision |
| **2** | link/deny / conflict 証拠マトリクス | evidence JSON |
| **3** | `PresenceBridge` + DiscordSRV poll + TAB 6.1.0 + PlaceholderAPI 2.12.3 + `%fugudiscord_presence%` | TAB に presence が出る / invisible=offline |
| **4** | catch-up stub + retention 設定 | `/fugudiscord catchup` が redact 済み抜粋 |

## 明示 defer（フル S4 でもやらない）

- D-019 dual approval / 署名付き registry revision adopt を Core control-lane へ載せる完全形  
- 外部 AI catch-up（契約前）  
- InteractiveChat 地図 preview / 実画像 upload  
- membership/required-role gate（必要なら Phase 2 追記候補）  

## 運用

- stage: 通常は Discord を載せる。S0〜S3 再検証は `-SkipDiscord`  
- secrets: `apply-discordsrv-secrets.ps1`  
- 進捗正本: [../STATUS.md](../STATUS.md)

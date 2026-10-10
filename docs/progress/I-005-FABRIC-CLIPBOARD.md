# I-005 — Fabric clipboard → MediaGateway

更新: 2026-08-09  
状態: **LIVE PASS（2026-08-09）** — `kantatest` clipboard PNG → assetId `1d784342-…`  
親: [S9-MEDIA.md](S9-MEDIA.md) / [plans/01-DISCORD-HUB.md](../../plans/01-DISCORD-HUB.md) §9

## Outcome

クリップボード画像を **Paper に載せず** MediaGateway へ uploadし、`assetId` を出して既存 `/media complete` → `/media discord` につなぐ。

## Entry

| 条件 | 状態 |
|------|------|
| S9-0〜S9-3 LIVE | **PASS** |
| MediaGateway loopback | **PASS** |
| Fabric Loader 0.19.3 + Fabric API 0.156.0+26.2 | クライアント側 |

## Exit（I-005 MVP）

- 実クリップボード画像（URL貼付のみではない）
- Gateway 経由 upload（Paper バイナリ無し）
- ゲーム内に `assetId` 表示 → `/media complete` 可能

## 部品

| 部品 | 役割 |
|------|------|
| `ClipboardImageReader` | OS clipboard → PNG bytes |
| `ClipboardUploadMain` | ヘッドレス I-005 スモーク |
| `fugu-companion-fabric` | キー（既定 **U**）で session 取込 / 画像 upload |
| Paper `/media session` | click-to-copy session + `media-gateway/last-session.txt` |

## 操作（一撃）

1. Gateway 起動済み  
2. 画像をクリップボードへコピー  
3. キー **U** → token 発行 + upload + `/media complete` + `/media discord`（設定で切替可）

設定: `.minecraft/config/fugu-companion/media.properties`

```properties
gateway=http://127.0.0.1:8787
autoComplete=true
autoDiscord=true
```

Discord まで自動で出したくないときは `autoDiscord=false`。

## Deferred

- Discord→MC click-to-load preview  
- File picker  
- 必須 Companion handshake（D-022）

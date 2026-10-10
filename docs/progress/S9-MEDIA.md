# S9 — Media Gateway（進捗）

更新: 2026-08-09  
状態: **S9-0〜S9-3 LIVE PASS** / **I-005 Fabric LIVE PASS**  
親ロードマップ: [S5-S10-IMPLEMENTATION.md](S5-S10-IMPLEMENTATION.md)  
ゲート原文: [ROADMAP-S4-S10.md](../ROADMAP-S4-S10.md) §S9  
設計: [plans/01-DISCORD-HUB.md](../../plans/01-DISCORD-HUB.md) §9 / D-013 process 分離

## Outcome（S9 全体）

画像バイナリは Paper JVM に載せない。外部 `MediaGateway` が HTTPS・MIME/magic・再encode・EXIF strip・TTL を担い、Companion / Paper はメタデータと短命トークンだけを扱う。

## Entry（着手条件）

| 条件 | 状態 |
|------|------|
| S4 Discord テキスト経路 LIVE | **PASS** |
| S7/S8 本線がブロックしていない（並行可） | **PASS** |
| Companion 実画像 upload / Discord 投稿キー | **deferred（I-005）** — S9-0 はローカル stub のみ |
| versioned privacy policy 本番値 | **deferred** — S9-0 は fixture policy で fail-closed 境界だけ固定 |

## Exit（本番有効化・全体）

- 画像バイナリが plugin messaging / Paper heap decode に乗らない
- 署名トークンが `deployment_id` / audience / expiry を束縛し replay 拒否
- sandbox quota / circuit breaker / gateway kill でもゲーム継続
- I-005（clipboard → Discord）は別フェーズで閉じる

## Deferred

- Companion clipboard / file picker — **clipboard MVP 実装**（[I-005-FABRIC-CLIPBOARD.md](I-005-FABRIC-CLIPBOARD.md)）/ file picker・Discord→MC preview は残  
- Discord CDN 投稿・preview の Fabric clipboard 起点 — Gateway webhook は S9-2 LIVE、Fabric 起点は I-005 LIVE 待ち
- EXIF strip + re-encode 本番パイプライン
- malware scanner 製品選定
- Soundboard / MediaConversionSandbox（別角）
- privacy retention 本番数値

## フェーズ

| ID | 内容 | 状態 |
|----|------|------|
| **S9-0** | 脅威/privacy 境界固定 + Gateway stub（health / token / inspect reject）+ Paper Bridge（メタのみ） | **LIVE PASS（2026-08-09）** |
| S9-1 | Companion → Gateway upload（実画像） | **LIVE PASS（2026-08-09）** — CLI upload + `/media complete`（Fabric clipboard deferred） |
| S9-2 | 検査済み asset → Discord（I-005） | **LIVE PASS（2026-08-09）** — webhook 投稿・Paper は assetId のみ |
| S9-3 | TTL / 削除伝播 / kill 耐性 LIVE | **LIVE PASS（2026-08-09）** — forget DELETED→ASSET_DELETED（`kantatest`） |

## S9-3 成果物

| 部品 | 役割 |
|------|------|
| `--asset-ttl-seconds` | Gateway ローカル copy の寿命（token TTL とは別） |
| 定期 purge | 期限切れファイル + meta を物理削除 |
| `DELETE /v1/assets/{id}` | secret 付き明示削除（tombstone=DELETED） |
| Paper `/media forget <assetId>` | Gateway 削除依頼 + Paper メタ除去 |
| kill 耐性 | Gateway DOWN でも Paper/ゲーム継続（`/media status` = DOWN） |

**境界:** Discord へ投稿済みの CDN 添付は Gateway TTL の対象外（Discord 側 retention）。Gateway は自前 copy だけ消す。

## S9-1 成果物

| 部品 | 役割 |
|------|------|
| Gateway `POST /v1/upload` | Bearer token + 実バイト → inspect → `assetId`（jti 一回限り） |
| Gateway `GET /v1/assets/{id}/meta` | メタのみ |
| `MediaUploadClient` / `MediaUploadMain` | Companion 相当 CLI（Fabric clipboard は deferred） |
| Paper `/media session` | gateway URL + token を data folder に保存（チャットは preview） |
| Paper `/media complete <assetId>` | メタデータのみ登録（バイナリ未受信） |
| [ops/S9-MEDIA-SMOKE.md](../ops/S9-MEDIA-SMOKE.md) | S9-1 手順 |

**境界:** 画像バイトは Gateway のみ。Paper / plugin messaging に画像は載せない。

## S9-2 成果物

| 部品 | 役割 |
|------|------|
| Gateway `POST /v1/discord/post` | `X-Fugu-Media-Secret` + assetId → webhook で Discord 投稿 |
| `discord-webhook.url` | Gateway 横のローカル秘密（git に載せない） |
| Paper `/media discord <assetId>` | メタ依頼のみ。戻りは message/attachment URL テキスト |

Discord BotToken は使わない（Webhook のみ）。投稿チャネルは webhook 作成先。

# S9 Media — ホストスモーク（S9-0）

更新: 2026-08-09  
ランタイム: Paper `Desktop\26.2` + 別プロセス MediaGateway

## 範囲

| 見る | 見ない |
|------|--------|
| Gateway `/health` | Companion clipboard |
| 短命 upload token 発行 | Discord 実投稿 |
| MIME/magic/サイズ拒否（unit + CLI） | EXIF strip 本番 |

## 起動

### 1. MediaGateway（別窓）

```powershell
$env:JAVA_HOME = "C:\fugu-work\tools\jdk-25"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
java -jar "C:\Users\12100f\Desktop\26.2\media-gateway\FuguMediaGateway.jar" `
  --port 8787 `
  --secret "dev-only-change-me" `
  --deployment-id "deploy-s3-paper-26.2-87"
```

または `Desktop\26.2\media-gateway\start-gateway.bat`。

S9-0 は **loopback HTTP**（TLS は後続）。本番 HTTPS は deferred。

### 2. Paper stage

```powershell
powershell -File "C:\Users\12100f\Desktop\じさく\distribution\scripts\stage-prod-26.2.ps1" -StageS5 -StageS6F -StageNext -StageS9
```

`start.bat` 後 `/plugins` に `FuguMediaBridge`。

## ゲーム内

```text
/media status
/media token
```

期待:
- status: `gateway=UP`（Gateway 停止時は `DOWN` でも鯖は生きる）
- token: `OK token=... exp=...`（バイナリはチャットに出ない）

## 拒否 fixture（ホスト）

Gateway 起動中:

```powershell
# B-108: /v1/inspect は control secret 必須。値は表示しない。
$secret = (Get-Content .\media-gateway.secret -Raw).Trim()
# 不正 magic → REJECT
curl -s -X POST "http://127.0.0.1:8787/v1/inspect" -H "X-Fugu-Media-Secret: $secret" -H "Content-Type: application/octet-stream" --data-binary "@fake.exe"
```

## S9-1 実画像 upload（Companion CLI 相当）

Fabric clipboard は未配線。境界確認は CLI で行う。

1. Gateway 起動済み
2. ゲーム内 `/media session` → `plugins/FuguMediaBridge/last-session-<name>.txt` に token
3. ホスト:
   ```powershell
   powershell -File "C:\Users\12100f\Desktop\じさく\distribution\scripts\s9-1-upload-smoke.ps1"
   ```
   または session ファイルの token で:
   ```powershell
   java -cp "...\FuguCompanionClient-*.jar" dev.fugu.companion.client.media.MediaUploadMain --url http://127.0.0.1:8787 --token <tok> --file tiny.png
   ```
4. 出た `assetId` をゲームで:
   ```text
   /media complete <assetId>
   /media info <assetId>
   ```

期待: UPLOAD_OK → Paper `OK complete …（バイナリ未受信）`

## S9-2 Discord 投稿

1. Discord チャンネルで **Webhook を作成**し URL をコピー  
2. `Desktop\26.2\media-gateway\discord-webhook.url` に **1行だけ** URL を保存（コミット禁止）  
3. Gateway を再起動（`start-gateway.bat`）— `/health` の `"discord":true`  
4. S9-1 どおり upload → `/media complete <assetId>`  
5. ゲーム内:
   ```text
   /media discord <assetId>
   ```

期待: `Discord OK url=https://cdn.discordapp.com/...` とチャンネルに画像。  
未設定時: `DISCORD_DISABLED`。  
注: CLI スモークは可視 PNG を使う（1×1 だと Discord UI でほぼ見えない）。

**LIVE PASS 2026-08-09** — `kantatest` / asset `82500dee-…` / チャンネルに画像確認。

## S9-3 TTL / 削除 / kill 耐性

### TTL + 明示削除（ホスト）

1. Gateway を `--asset-ttl-seconds 15` などで起動（または通常 3600）  
2. upload → meta に `expires`  
3. 期限前: `DELETE http://127.0.0.1:8787/v1/assets/<id>` + header `X-Fugu-Media-Secret`  
4. 期限後 / 削除後: `GET …/meta` → `410 ASSET_EXPIRED` or `ASSET_DELETED`

スクリプト:

```powershell
powershell -File "C:\Users\12100f\Desktop\じさく\distribution\scripts\s9-3-ttl-smoke.ps1"
```

### ゲーム内

```text
/media complete <assetId>
/media forget <assetId>
```

期待: `OK forget … gateway=DELETED paper=removed`

### kill 耐性

1. Gateway プロセスを止める  
2. `/media status` → `gateway=DOWN（kill 耐性: ゲーム継続・media のみ不可）`  
3. 鯖自体・他プラグインは通常どおり

Discord CDN 側の添付は Gateway TTL では消えない（自前 copy のみ）。

## I-005 Fabric clipboard

詳細: [progress/I-005-FABRIC-CLIPBOARD.md](../progress/I-005-FABRIC-CLIPBOARD.md)

1. Fabric 26.2 + Fabric API + `FuguCompanion-*.jar`（`:fugu-companion-fabric:remapJar`）  
2. `/media session` → クリックで session コピー  
3. チャット入力欄で **Ctrl+V**: クリップボード画像を upload（B-288 で旧キー U は廃止・Ctrl+V に統合）  
4. `/media complete <assetId>`

ヘッドレス（Fabric なし）:

```powershell
# 画像をクリップボードに載せた状態で
java -cp FuguCompanionClient.jar dev.fugu.companion.client.media.ClipboardUploadMain `
  --session-file "C:\Users\12100f\Desktop\26.2\media-gateway\last-session.txt"
```

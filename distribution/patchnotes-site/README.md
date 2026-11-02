# knt5.com

公開ハブ（Minecraft 案内・制作物一覧・インストーラー）と、ログインして使うワークスペースを **knt5.com** に載せます。マンション回線（CGNAT）でもポート開放なしです。

## 構成

```
distribution/patchnotes-site/
  index.html          … 公開ハブ（/）
  projects/index.html … 制作物一覧（/projects）
  fugu/index.html     … Minecraft 案内（/fugu）
  fugu/slot.html      … スロット確率
  styles.css
  client/latest.json  … インストーラー案内
  downloads/          … zip（gitignore）
  scripts/
    serve.ps1         … ローカル静的サーバ (127.0.0.1:8780)
    start.ps1         … serve + cloudflared（窓を開いたまま）
    start-knt5.ps1    … ハブ + アプリ + トンネル + ブラウザ
  knt5.comを開く.bat  … ワンタップ起動（デスクトップにもコピー）
  cloudflare/
    config.yml.example
```

同じドメインの `/progress` は sintyoku（127.0.0.1:3847）。`/app` `/api` `/auth` `/ws` `/static` は FastAPI（`castle_project`、127.0.0.1:8000）。トンネルは **この config.yml 一本**。FastAPI 側の cloudflared は起動しない。

## 初回セットアップ（Cloudflare）

### 1. cloudflared を入れる

```powershell
winget install Cloudflare.cloudflared
```

### 2. Cloudflare にログイン

```powershell
cloudflared tunnel login
```

ブラウザが開くので **knt5.com** を管理している Cloudflare アカウントで承認。

### 3. トンネルを作成

```powershell
cloudflared tunnel create knt5-patchnotes
```

表示された **Tunnel UUID** と `%USERPROFILE%\.cloudflared\<UUID>.json` を控える。

### 4. config.yml を置く

```powershell
$cf = "$env:USERPROFILE\.cloudflared"
New-Item -ItemType Directory -Force -Path $cf | Out-Null
Copy-Item "distribution\patchnotes-site\cloudflare\config.yml.example" "$cf\config.yml"
```

`config.yml` を編集:

- `credentials-file` を実際の JSON パスに
- `tunnel:` は create 時の名前（`knt5-patchnotes`）のまま

### 5. DNS を Cloudflare に向ける

**Zero Trust → Networks → Tunnels → knt5-patchnotes → Public Hostname** から:

| サブドメイン | サービス |
|-------------|----------|
| `@` (knt5.com) | `http://127.0.0.1:8780` |
| `www` | `http://127.0.0.1:8780` |

CLI でも可:

```powershell
cloudflared tunnel route dns knt5-patchnotes knt5.com
cloudflared tunnel route dns knt5-patchnotes www.knt5.com
```

### 6. Cloudflare ダッシュボード（ドメイン側）

knt5.com の DNS が Cloudflare ネームサーバを向いていること（Proxied = オレンジ雲 推奨）。

SSL/TLS モード: **Full**（トンネル経由ならこれで OK）。

## 起動（全部落としたあと）

デスクトップの **`knt5.comを開く.bat`** をダブルクリックする。

ハブ（8780）・アプリ（8000）・Cloudflare トンネルを起こして、ブラウザで https://knt5.com を開きます。すでに動いていれば、起動は飛ばしてブラウザだけ開きます。

同じファイルは `distribution/patchnotes-site/knt5.comを開く.bat` にもあります。

手でやる場合:

```powershell
cd C:\Users\12100f\Desktop\じさく\distribution\patchnotes-site\scripts
.\start-knt5.ps1
```

- ローカル確認: http://127.0.0.1:8780 （ハブと /fugu）
- アプリのローカル確認: http://127.0.0.1:8000/app
- 公開: https://knt5.com

止めるとき: タスクバーの最小化ウィンドウ（cloudflared / python / ハブ用 PowerShell）を閉じる。

### オプション（ハブだけ）

```powershell
.\start.ps1 -ServeOnly    # トンネルなし（LAN/ローカルのみ）
.\start.ps1 -TunnelOnly  # サーバは別プロセスで既に起動済みのとき
```

## 常時公開したい場合

1. **タスクスケジューラ**でログオン時に `start.ps1` を実行
2. または **Cloudflare Pages** に静的ファイルをデプロイ（PC 常時起動不要）
   - Pages ならトンネル不要。`index.html` + `styles.css` をアップロード
   - ドメイン `knt5.com` → Pages プロジェクトにカスタムドメイン設定

マンションで PC を落とすとトンネル公開も落ちる。**24h 公開なら Pages が楽**。

## MC サーバーとの共存

| 用途 | 手段 |
|------|------|
| Minecraft | playit `atoms-buy.tun.ply.gg`（既存） |
| 公開 Web（/ と /fugu と downloads） | Cloudflare Tunnel → 127.0.0.1:8780 |
| 進捗（/progress） | 同じトンネル → 127.0.0.1:3847 |
| アプリ（/app /api /auth） | 同じトンネル → 127.0.0.1:8000 |

公開ハブ・Minecraft 案内・downloads は 8780、アプリは 8000。トンネルは一本です。

## 内容の更新

`index.html` を編集 → ブラウザ更新で反映（serve 再起動不要）。

クライアント zip は `downloads/`（gitignore）。新しい版を出す:

```powershell
powershell -ExecutionPolicy Bypass -File distribution\scripts\build-client-installer.ps1 -Notes "変更内容"
```

既定でパッチ番号が +1 され、`client/latest.json` と `downloads/FuguClientInstaller-<ver>.zip` がサイトに載る。ゲーム側は `https://www.knt5.com/client/latest.json` を見て更新を促す。

## トラブルシュート

| 症状 | 確認 |
|------|------|
| knt5.com が開かない | `cloudflared tunnel run knt5-patchnotes` が動いているか |
| 502 / 521 | 127.0.0.1:8780 で serve が起動しているか |
| DNS が効かない | CNAME `@` → `<UUID>.cfargotunnel.com` があるか |
| 証明書エラー | SSL/TLS を Full、Proxied ON |

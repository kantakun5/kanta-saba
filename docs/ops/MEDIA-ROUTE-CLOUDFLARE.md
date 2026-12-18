# Media 経路を Cloudflare HTTPS へ分離する運用手順（`media.knt5.com`）

更新: 2026-12-18（B-256 レーン B）。目的は、playit Singapore 経由で遅い
リソースパック／メディア取得を、Cloudflare HTTPS の東京エッジ経由へ逃がすこと。
**レーン B ではトンネルを起動しない。実測検証ステップで一時起動し、終了後に停止する
（常駐永続化は本バッチでは未登録）。本番（`26.2 - コピー`）設定変更・slot 設定変更は行わない。**
本番適用は別ステップ（本番はその会話での明示 OK が必要）。

## 現状構成

| 経路 | 入口 | 転送先 | 備考 |
|---|---|---|---|
| ゲーム参加 | `atoms-buy.tun.ply.gg`（playit Tokyo、約10ms） | `127.0.0.1:25565` | 変更しない |
| メディア／パック（旧） | `practically-terrier.tun.ply.gg:58136`（playit Singapore、実測 84ms、過去約206KB/s。B-098） | `127.0.0.1:8787`（MediaGateway） | ロールバック先として維持 |
| メディア／パック（新） | `https://media.knt5.com`（Cloudflare HTTPS） | `127.0.0.1:8787`（MediaGateway） | 本手順の対象。`/packs/*.zip` と必要 API パスだけを最小 allowlist で公開する |

素材の現況（2026-12-18 調査、B-256 設計メモ §1-2）:

- Cloudflare トンネル `fugu-media`（`d4559ec6-f4ae-411b-9341-5c9e15812836`）が存在し、
  `media.knt5.com` は Cloudflare の A レコードとして解決済み（2026-12-18 時点コネクション 0＝未起動）。
- 資格情報ファイルは `%USERPROFILE%\.cloudflared\d4559ec6-f4ae-411b-9341-5c9e15812836.json`
  （リポジトリ外。中身は表示・複写・コミットしない）。
- 既存の稼働中 cloudflared は別トンネル `knt5-patchnotes`
  （`%USERPROFILE%\.cloudflared\config.yml`）の 1 プロセスのみ。本手順のスクリプトは
  `--config` の対象設定で media 用プロセスを判別するため、このプロセスには触れない。
- slot 側に既存の `cloudflared-media.yml` があるが、本手順ではリポジトリの
  [cloudflared-media.yml.example](cloudflared-media.yml.example) を正として配置する。

## 配置手順（ユーザー権限・管理者不要）

1. 設定例の `<USER>` を実際のユーザー名に置き換えて、配置先へ複写する。

   ```powershell
   New-Item -ItemType Directory -Force -Path "$env:USERPROFILE\.cloudflared" | Out-Null
   $example = [System.IO.File]::ReadAllText((Resolve-Path "docs\ops\cloudflared-media.yml.example"), [System.Text.Encoding]::UTF8)
   $example = $example.Replace('<USER>', $env:USERNAME)
   [System.IO.File]::WriteAllText("$env:USERPROFILE\.cloudflared\fugu-media.yml", $example, (New-Object System.Text.UTF8Encoding($false)))
   ```

   `Get-Content` / `Set-Content` は使わないこと。PS5.1 は BOM なし UTF-8 を ANSI 解釈するため、
   日本語コメント付きの設定例が改行破壊・制御文字混入を起こし、
   cloudflared が `yaml: control characters are not allowed` で失敗する実測がある。
   配置後の内容確認が必要な場合は `Get-Content -Encoding UTF8` を使う。
   数値を書き換えるのは `<USER>` のみ。`tunnel:` の ID と ingress の allowlist は変更しない。
   資格情報ファイル（`*.json`）の中身は開かない・画面に出さない。

2. 設定の検証（`--config` は `tunnel` の後ろに置く。逆順は現行 cloudflared で
   exit 0 の偽成功になるため使わない）:

   ```powershell
   cloudflared tunnel --config "$env:USERPROFILE\.cloudflared\fugu-media.yml" ingress validate
   ```

3. DNS ルートが未作成の場合だけ、別ステップの明示承認後に行う
   （本バッチでは実行しない。2026-12-18 時点は解決済み）:

   ```powershell
   # 実行はしないこと（手順の記録のみ）
   # cloudflared tunnel route dns fugu-media media.knt5.com
   ```

## 起動・状態・停止・再起動

起動スクリプトは [start-media-tunnel.ps1](../../distribution/scripts/start-media-tunnel.ps1)（PS5.1・UTF-8 BOM）。
既定の設定は `%USERPROFILE%\.cloudflared\fugu-media.yml`、
ログと PID ファイルは `%LOCALAPPDATA%\fugu-media-tunnel` 配下
（`cloudflared-media.out.log` / `cloudflared-media.err.log` / `media-tunnel.pid`）。

```powershell
# 状態確認（既定動作。未起動でも exit 0 で状態を表示するだけ）
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\start-media-tunnel.ps1 -Status

# 起動（既に稼働中なら二重起動せず exit 0）
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\start-media-tunnel.ps1 -Ensure

# 再起動（media トンネルのみ停止して起動し直す。knt5-patchnotes には触れない）
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\start-media-tunnel.ps1 -Restart

# 停止（media トンネルのみ。PID ファイルも削除。未起動なら exit 0）
powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\start-media-tunnel.ps1 -Stop
```

`-ConfigPath` / `-LogDir` / `-CloudflaredExe` を省略時は既定値と探索（`start-all.ps1` と同等）を使う。
モードは 1 つだけ指定できる。`-WhatIf` は書込・停止・起動を一切行わない（読取専用のプロセス列挙は行う）:

- `-Ensure -WhatIf`: 既存トンネル稼働中なら「既に稼働中のため起動しません」、未稼働なら起動計画を表示する。
  設定ファイルや exe が不在でも計画表示のみで exit 0。
- `-Restart -WhatIf`: 再起動計画のみ表示する（副作用なし・exit 0）。
- `-Stop -WhatIf`: 停止対象 PID（未稼働ならその旨）だけを表示し、停止しない（exit 0）。
- `-Status -WhatIf`: 通常の `-Status` と同じ読取専用動作（tunnel ID 検証・プロセス列挙を行い、
  不一致や列挙失敗は通常どおり exit 1）。

`-Ensure`（`-Restart` の起動側を含む）は、起動後にログへ `Registered tunnel connection` が
現れるまで最大 15 秒待って接続を確認する。確認できない場合は起動した自身のプロセスを停止し、
ログパスだけを提示して exit 1 とする（プロセス即死時も生ログ末尾の無加工転記はしない）。
`-Status` は稼働有無に加えて接続登録ログの件数を表示する（生ログ行は出さない）。

永続化（再起動後の自動起動）は本バッチでは未登録。Windows のスタートアップ等への登録は
別途の運用判断（無断で OS 常駐を増やさない）。

## 検証コマンド例（MediaGateway 起動後に実施）

Windows 標準の `curl.exe` で行う。`/health` とパック取得時間、`Range` 指定時の応答、
404 境界、旧 playit 経路との比較を記録する。

```powershell
# 1) 疎通とヘッダ (cf-cache-status 等を見る)
curl.exe -i https://media.knt5.com/health

# 2) 統合パックの取得時間 (約14MB を実際に落とす。帯域に注意)
curl.exe -sS -o NUL -w "`ncode=%{http_code} total=%{time_total}s speed=%{speed_download}B/s size=%{size_download}`n" https://media.knt5.com/packs/FuguUnifiedPack.zip

# 3) Range 指定の確認 (Gateway の /packs/ は元々 GET 全量配信のため、206 ではなく
#    200 全量が返る場合がある。ステータスと size_download の実測を記録し、206 を前提にしない)
curl.exe -sS -D - -o NUL -r 0-1023 -w "`ncode=%{http_code} total=%{time_total}s size=%{size_download}`n" https://media.knt5.com/packs/FuguUnifiedPack.zip

# 4) 404 境界 (すべて edge で止まる。Jukebox は ingress にルールなし)
curl.exe -i https://media.knt5.com/v1/inspect
curl.exe -i https://media.knt5.com/v1/assets/00000000-0000-0000-0000-000000000000/meta
curl.exe -i https://media.knt5.com/packs/FuguUnifiedPack.zip/extra
curl.exe -i https://media.knt5.com/v1/jukebox/audio/0000000000000000000000000000000000000000000000000000000000000000

# 5) playit (旧経路) との比較用に同条件で測る
curl.exe -sS -o NUL -w "`ncode=%{http_code} total=%{time_total}s speed=%{speed_download}B/s size=%{size_download}`n" http://practically-terrier.tun.ply.gg:58136/packs/FuguUnifiedPack.zip
```

読み方の目安:

- `/health` は Gateway が `200` と JSON（`ok` / `jukeboxMode` 等）を返す。
- 制御系（`/v1/inspect`、assets の `meta` 等）は ingress で通さないため、応答は Cloudflare の 404。
- `/v1/jukebox/audio/<64桁>` は ingress に Jukebox ルールが無いため、Cloudflare エッジで
  常時 404 になる（Gateway まで届かない）。Jukebox 音声を `media.knt5.com` で有効化することはしない。
  Jukebox の外部音声は専用リスナー（`jukebox.knt5.com` → `127.0.0.1:8786`）で別承認まで OFF。
  詳細は [MEDIA-GATEWAY-PLAYIT.md](MEDIA-GATEWAY-PLAYIT.md) の「Jukebox 経路の物理分離」。
- パックの `Cache-Control: no-store` は Gateway 側の応答ヘッダ。Cloudflare のキャッシュ有無は
  応答ヘッダの `cf-cache-status` で実測確認する（キャッシュが効く前提で速度を主張しない）。

## ロールバック

1. トンネルを止める（公開経路は閉じる。設定値の戻しは次項）:

   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\start-media-tunnel.ps1 -Stop
   ```

2. プラグイン設定で `https://media.knt5.com` を指している値は、**切替前に旧値を記録しておき、
   その記録した旧値へ戻す**（該当キーは [設定キー監査](../audits/2026-12-18-B-256-media-config-audit.md) を参照）。
   本番は監査 §5 の状態（旧配備で `media.knt5.com` 未使用）であり、切替前に playit 経路を使っていた
   場合はそちらへ戻す。一律に playit 値へ書き戻すとは限らない。
   本バッチでは設定切替自体を行っていないため、原状回復はトンネル停止のみ。
3. 配置した `%USERPROFILE%\.cloudflared\fugu-media.yml` の削除は任意（次回起動に備えて残してもよい）。
   資格情報ファイルは削除しない。

## 注意

- **本番適用は別ステップ**。本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、
  playit / Cloudflare 本番設定は、その会話での明示 OK なしに触らない（B-092 配備手順を守る）。
  本番は旧配備状態で `media.knt5.com` 未使用（設定キー監査 §5）。
- **control 系は loopback 維持**。Paper → Gateway の制御呼び出し（secret 付き）は
  `http://127.0.0.1:8787` のままで、公開 URL へ secret は送らない。ingress の allowlist も
  制御系を意図的に含めない。
- **`/v1/token` を公開 allowlist に入れる前提条件**。Gateway は `--production` のときに
  匿名トークン発行を不可とし、無認証リクエストには 401 を返す
  （`--allow-anonymous-token` と `--production` の同時指定は起動拒否）。
  したがって ingress で `/v1/token` を通しても無認証発行にはならず、外部からは
  Paper 発行の短命 grant（Bearer）を提示した Companion だけが upload token を得られる。
  Paper 自身の secret 経路は loopback 制御（`control-base-url`）のまま使う。
- **起動・停止は `start-media-tunnel.ps1` を絶対パスで使う**。スクリプトは
  `cloudflared.exe` のコマンドラインから `--config` と対象設定パス（絶対パス）の一致で
  対象プロセスを判別するため、手動で相対パスや短縮名で起動した cloudflared プロセスは
  検出できないことがある。手動起動したプロセスを前提に `-Stop` 等で止めようとしないこと。
- **`-ConfigPath` は fugu-media トンネル専用**。対象は tunnel id
  `d4559ec6-f4ae-411b-9341-5c9e15812836` の設定だけであり、スクリプトは設定ファイルの
  `tunnel:` 行を大文字小文字区別で全行走査し、一致行がちょうど1行で値がその ID の場合だけ
  許可する（重複行や `TUNNEL:` 等は exit 1。資格情報ファイルは読まない）。
  別トンネルの設定を渡して誤って停止する事故を防ぐため、`-ConfigPath` には必ず絶対パスで
  この設定を指定する（`-Ensure`/`-Restart`/`-Stop` の `-WhatIf` 時は検証しないが、
  `-Status -WhatIf` は通常どおり検証する）。
- **Jukebox は `media.knt5.com` では有効化しない**。ingress に Jukebox ルールは置かず、
  `/v1/jukebox/*` はエッジで常時 404 にする。専用リスナー
  （`jukebox.knt5.com` → `127.0.0.1:8786`）の有効化は別承認まで行わない。
- **秘密は出力しない**。資格情報ファイル・共有 secret・webhook・API キーは
  設定例・ログ・証跡・チャットに出さない。`start-media-tunnel.ps1 -Status` も設定の中身は表示しない。
- **既存トンネルを止めない**。`knt5-patchnotes` 用 cloudflared（`%USERPROFILE%\.cloudflared\config.yml`）は
  別プロセスで稼働中。本スクリプトは `--config` と対象 `fugu-media.yml` の一致で media 用だけを扱う。
- **Cloudflare 無料枠・キャッシュ**。帯域・リクエスト上限やエッジキャッシュの扱いはプラン依存。
  速度主張は `cf-cache-status` と実測時間の記録に基づくこと。`/packs/` の Gateway 応答は
  `Cache-Control: no-store` のため、キャッシュヒットしない場合は毎回オリジン配信になる。
- **playit はフォールバックとして残す**。旧トンネル（Singapore）は新経路の実測が揃うまで消さない。
- ゲーム参加用の playit Tokyo（`atoms-buy.tun.ply.gg`）には一切触れない。

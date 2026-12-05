# B-127 全サービス一括起動バッチ

状態: **CLOSED（2026-11-11）**  
対象: ローカルで動かしている Fugu / knt5 のサービス一式。

---

## 1. ゴール / 非ゴール

### ゴール

- デスクトップから1回で、いま使うサービスをすべて起動できる。
- すでに起動しているサービスは二重起動しない。
- 起動したサービス、待機中、失敗を最後にまとめて表示する。
- 失敗したときは、どのログを見ればよいかを出す。

起動対象（既定）:

| サービス | ポート | 起動方法 |
|---|---:|---|
| Paper 検証サーバー | 1123 | `Desktop\26.2\paper.jar` を JDK 25 で起動 |
| MediaGateway | 8787 | `Desktop\26.2\media-gateway\start-gateway.bat` |
| knt5 アプリ | 8000 | `Desktop\castle_project\venv\Scripts\python.exe main.py` |
| knt5 静的サイト | 8780 | `distribution\patchnotes-site\scripts\serve.ps1` |
| cloudflared | - | `cloudflared tunnel run` |

起動順は **Paper → MediaGateway → アプリ → 静的サイト → cloudflared**。  
Paper は起動が長いので先に始め、最後に完了を待つ。

### 非ゴール

- 本番 `C:\Users\12100f\Desktop\26.2 - コピー` は起動しない。本番用 `start.bat` がサイトやトンネルにも触る可能性があるため、このバッチには入れない。ユーザーの明示 OK と別計画で扱う。
- 旧 sintyoku 3847 は起動しない（`/progress/` は 8780 の静的ページ）。
- 停止・再起動・ポート変更はしない。
- プレイヤー DB、`playerdata`、`bags.yml`、秘密の中身は読まない・触らない。
- サービスを強制終了して入れ替えることはしない。

---

## 2. ロックした判断

1. **入口は2つ。** リポジトリ根の `start-all.bat` をダブルクリックする。実体は `distribution\scripts\start-all.ps1`。
2. **本番は対象外。** 25565 は起動しない。本番用 `start.bat` はサイト・トンネルにも触る可能性があるため、明示 OK と別計画なしでは使わない。
3. **冪等。** ポート、HTTP `/health`、PID ファイル、`cloudflared` プロセスで起動済みを判定する。起動済みなら触らない。
4. **サイトのルートはスクリプトからの相対パス。** メインリポジトリ（`C:\fugu-work`）のコピーを実行すると、公開中の `distribution\patchnotes-site` をそのまま配信する。worktree のコピーなら worktree のサイトを配信する。
5. **ログは `%LOCALAPPDATA%\Temp\fugu-start-all\`。** 起動した Gateway / アプリ / サイト / cloudflared の標準出力と標準エラーを残す。Paper は通常のコンソールウィンドウと `26.2\logs\latest.log`。
6. **PID ファイルは同じ場所。** 起動直後でポートがまだ開いていないサービスの二重起動を防ぐ。プロセスが終わっていれば古い PID は捨てる。
7. **Paper はワールドのロックでも二重起動を防ぐ。** ポートが閉じていても `world\session.lock` が使用中なら、既に Paper が起動中とみなして待つ。`start.bat` など別の経路で起動した場合も、同じワールドを二重に開かない。
8. **秘密は存在確認だけ。** `media-gateway.secret` は `Test-Path` のみ。中身を読まない・表示しない。

---

## 3. 手順

1. `distribution\scripts\start-all.ps1` を作る。
2. リポジトリ根に `start-all.bat` を作る（`chcp 65001`、終了時に `pause`）。
3. メインリポジトリへ同じ2ファイルを置く（サイトはメイン側を配信）。
4. 全サービス停止状態から実行し、5つが起動することを確認する。
5. もう一度実行し、二重起動せず「起動済み」になることを確認する。
6. `https://knt5.com/` と `https://knt5.com/progress/` が 200 を返すことを確認する。
7. 計画書を CLOSED にし、STATUS を更新する。

---

## 4. 完了条件

- `start-all.bat` のダブルクリックで、全サービスが起動する。
- 2回目の実行で、プロセスが増えない。
- Paper 1123、Gateway 8787 `/health`、アプリ 8000、サイト 8780 `/` が応答する。
- cloudflared が起動し、公開 URL が 200 を返す。
- 本番 25565 は起動しない。
- 失敗時に、結果表とログの場所が出る。

---

## 5. 結果

2026-11-11 検証。全サービス停止状態（8000 / 8780 / 8787 / 1123 / 25565 がすべて閉鎖）から実行した。

| 項目 | 結果 |
|---|---|
| Paper 1123 | OK（PID 20128、`Done (14.786s)`、ポート開通） |
| Gateway 8787 | OK（`/health` 200、PID 21080） |
| App 8000 | OK（PID 20400、ポート開通） |
| Site 8780 | OK（`/` 200） |
| cloudflared | OK（PID 21588） |
| Paper の二重起動防止 | OK。起動中の `world\session.lock` を検出（実プロセスで確認） |
| 2回目の実行 | OK。すべて「起動済み」、プロセスの増加なし |
| サイト単体の再起動 | OK。8780 を止めてから実行し、起動完了 |
| `start-all.bat` | OK。終了コード 0、`pause` で停止 |
| 公開 URL | `https://knt5.com/` 200、`https://knt5.com/progress/` 200 |
| `/progress` | 301 → `/progress/` |
| 本番 25565 | 閉じたまま。起動していない |

ログ: `%LOCALAPPDATA%\Temp\fugu-start-all\`。  
実行ファイル: `start-all.bat`（リポジトリ根）、`distribution\scripts\start-all.ps1`。


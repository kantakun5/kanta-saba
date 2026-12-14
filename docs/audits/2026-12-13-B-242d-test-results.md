# B-242d ビルド・単体テスト・fat-JAR 実起動スモーク検証結果

- バッチ: `B-242d`（Wave 4: `fugu-map-gateway` ＆ Three.js Web 3D/2D ビューア）
- ブランチ / worktree: `feat/b242d-map-gateway` / `wt-b242d-map-gateway`
- 実行日時: 2026-12-13 18:05〜18:08 JST
- 実行環境: Paper `26.2-87` / JDK `C:\fugu-work\tools\jdk-25` / Gradle `C:\gradle-home-fugu`

## 1. Gradle ビルド＆単体テスト一式（`--rerun-tasks --no-daemon`）

実行コマンド:
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-map:test :fugu-map-gateway:test :fugu-map:jar :fugu-map-gateway:jar --rerun-tasks --no-daemon
```

| モジュール | テストクラス数 | テスト数 | 失敗 | エラー | スキップ | 成果物 JAR (bytes) | 判定 |
|---|---:|---:|---:|---:|---:|---|---|
| `:fugu-map` | 16 | 206 | 0 | 0 | 0 | `FuguMap-0.1.0-MAP.jar` (310,990) | **PASS** |
| `:fugu-map-gateway` | 14 | 95 | 0 | 0 | 0 | `FuguMapGateway-0.1.0-MAP.jar` (17,415,878) | **PASS** |
| **合計** | **30** | **301** | **0** | **0** | **0** | 全 13 Web 資産 JAR 同梱検証通過 | **PASS** |

### `:fugu-map-gateway` 網羅テストクラス（14 クラス・95 テスト）
- 設定・認証・CSRF: `MapGatewayConfigTest`, `SessionStoreTest`, `SessionCookieSignerTest`, `DiscordOAuthServiceTest`, `HttpDiscordOAuthClientTest`, `CsrfGuardTest`
- Paper 8790 互換・可視性・キャッシュ・4 プロキシ: `PaperStreamClientTest`, `GatewayWorldStateTest`, `MeshDiskCacheTest`, `VanillaTextureArrayPackerTest`, `ProxiesSecurityTest`
- HTTP/1.1＋RFC 6455 WS サーバ・Main 統合: `WebSocketFrameTest`, `MapHttpWsServerTest`
- Web 同梱資産・厳格 CSP・Node.js クロスコーデック／`jukebox.js` 検証: `WebBundleIntegrityTest`

## 2. `.gitignore` 秘密・DB・キャッシュ除外検証（`git check-ignore -v`）

- `map-gateway/map-gateway.secret` → `.gitignore:46:*.secret` (**PASS**)
- `map-gateway/discord-oauth.secret` → `.gitignore:46:*.secret` (**PASS**)
- `map-gateway/cookie-signing.secret` → `.gitignore:46:*.secret` (**PASS**)
- `map-gateway/sessions.db` / `map-gateway/sessions.db-wal` → `.gitignore:54:**/map-gateway/sessions.db*` (**PASS**)
- `map-gateway/cache/meshes/world/0_0_0.fm3d` → `.gitignore:53:**/map-gateway/cache/` (**PASS**)

## 3. fat-JAR 実プロセス起動スモーク（`java -jar FuguMapGateway-0.1.0-MAP.jar`）

一時ディレクトリ＋一時ポート（`18789`）でビルド済み fat-JAR を直接実行し以下を実証:

| 確認項目 | 実測結果 | 判定 |
|---|---|---|
| `--production=true --allow-dev-mock-auth=true` Fail-Closed 起動拒否 | ExitCode = `1` | **PASS** |
| `GET /map/health` | `200 OK` (`{"ok":true,"paperConnected":false}`) | **PASS** |
| 未認証 `GET /map` | `302 Found`, `Location: /map/login`, `Cache-Control: no-store`, 厳格 CSP + `nosniff` | **PASS** |
| `Host: www.knt5.com` `GET /map` | `301 Moved Permanently`, `Location: https://knt5.com/map`, 厳格 CSP | **PASS** |
| `GET /map/login` | `200 OK` (1,477 bytes), 厳格 CSP ヘッダ付与 | **PASS** |

## 4. 独立 Read-Only パトロール結果

- 詳細ログ: [docs/audits/2026-12-13-B-242d-patrol.md](2026-12-13-B-242d-patrol.md)
- 最終判定（Round 4 確定）: 全 3 班すべて **`PASS`（`P0=0 / P1=0 / P2=0`）**

## 5. 未検証事項（明記）

- 隔離検証スロット（Paper＋Gateway＋実ブラウザ Playwright Chromium）での 2-Bot ライブテストおよび実ブラウザ 3D/2D 描画・スクリーンショット証跡採取は、Wave 5（`B-242e`）の総合検証（配布/起動スクリプト・`B-242c` Companion・双方向チャット/ウィスパー結合後）で実施予定であり、本単体フェーズでは未実施。

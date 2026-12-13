# B-242f テスト＆隔離ライブテスト検証結果（2026-12-14）

- **対象バッチ**: [B-242f-MAP-WEB-UI-V2.md](../batches/B-242f-MAP-WEB-UI-V2.md)
- **ブランチ**: `feat/b242f-map-web-uiv2`

---

## 1. 単体テスト＆ビルド（`--no-daemon`・クリーン実行）

コマンド:
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-map-gateway:clean :fugu-map-gateway:test :fugu-map-gateway:jar --no-daemon
```

| モジュール | テストクラス数 | テスト数 | 失敗 | エラー | スキップ | 結果 |
|---|---:|---:|---:|---:|---:|---|
| `fugu-map-gateway` | 18 | **129** | 0 | 0 | 0 | **BUILD SUCCESSFUL（20s）** |

主な追加テスト:
- `UiTexturePackTest`: 全 10 種の PNG 8B 署名・16×16/18×18 寸法・非一様テクスチャ・決定論・防御クローン、モック JAR の `McGuiChrome` 同一合成/乗算厳密数式、非存在/破損/部分/過大（>128KiB）JAR の個別フォールバック、`readBounded` の厳密上限＆10MiB 非無制限停止検証
- `MapHttpRouterTest`: 未認証 `GET` / `HEAD /map/assets/ui/stone-panel.png`・`spruce-header.png` の `200 image/png`・CSP・`nosniff`・`Cache-Control`、未知＆トラバーサル `404`、未認証 `POST` `401`
- `WebBundleIntegrityTest`: MC UI v2 トークン・実テクスチャ参照・`pixelated`・`[hidden]` 順序・5 クリエイティブタブ＆`tabpanel`・`inert` 同期・`loading="lazy"` 順序・Visual QA R1 4 件の回帰防止・XSS/CSP/CDN ゼロ

構文チェック:
- `node --check fugu-map-gateway/src/main/resources/web/assets/app.js` → **PASS（exit 0）**
- `node --check distribution/live-test/scenarios/b242-fugu-map.mjs` → **PASS（exit 0）**

---

## 2. 隔離検証スロット（`slot-2`）2 回連続ライブテスト（`b242-fugu-map`）

配備 JAR: `FuguMapGateway-0.1.0-MAP.jar`（17,451,172 bytes → `%LOCALAPPDATA%\fugu-verify\slot-2\map-gateway\FuguMapGateway.jar`）  
起動ログ確認: `Loaded 10 UI textures (extractedFromJar=true)`（ローカル Minecraft 26.2 Client JAR から全 10 素材を実抽出）

| 回 | 実行 ID | 所要時間 | ステップ | UI テクスチャ | 5 タブ＆ドック開閉 | 3D セクション (`05` / `07`) | 実絵文字 | エラー (`fuguVia` / `app` / `5xx`) | 復元 SHA-256 | 判定 |
|---|---|---:|---|---|---|---|---|---|---|---|---|
| **Run 1** | `20261214-061828` | 57.7s | **5/5 PASS** | 200 PNG 8B + 404 OK | 全 5 タブ＋格納/展開 OK | `724` / `1192` | `:image_rust:` OK | `0 / 0 / 0` | 全 3 ファイル一致 | **PASS (`EXIT 0`)** |
| **Run 2** | `20261214-062007` | 54.5s | **5/5 PASS** | 200 PNG 8B + 404 OK | 全 5 タブ＋格納/展開 OK | `1152` / `1152` | `:image_rust:` OK | `0 / 0 / 0` | 全 3 ファイル一致 | **PASS (`EXIT 0`)** |

---

## 3. 確定版スクリーンショット証跡（Visual QA R2 `PASS: 0/0/0`）

- 保存先: [docs/audits/2026-12-14-B-242f-evidence/](2026-12-14-B-242f-evidence/)（全 8 枚）
- 非接触確認: 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`renderer3d.js`・`renderer2d.js`・`VanillaTextureArrayPacker.java`・人の OP 名 5 名すべて未接触。

# B-242e 検証・テスト証跡レポート

- **実施日**: 2026-12-13
- **ブランチ / Worktree**: `feat/b242e-map-chat-dist` / `wt-b242e-map-chat-dist`
- **レーン ID**: `ses-b242e-map-chat-dist`
- **設計メモ**: `docs/audits/2026-12-13-B-242e-design-memo.md`
- **独立パトロール監査ログ**: `docs/audits/2026-12-13-B-242e-patrol.md`
- **最終スクリーンショット証跡（7 枚）**: `docs/audits/2026-12-13-B-242e-evidence/`

---

## 1. 単体テスト＆JAR ビルド（`--rerun-tasks --no-daemon`）

実行コマンド:
```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat :fugu-core-api:test :fugu-discord-hub:test :fugu-map:test :fugu-map-gateway:test :fugu-preflight:test :fugu-core-plugin:jar :fugu-discord-hub:jar :fugu-map:jar :fugu-map-gateway:jar --rerun-tasks --no-daemon
```

| モジュール | テストクラス数 | テスト件数 | Fail | Error | Skip | 結果 |
|---|---:|---:|---:|---:|---:|---|
| `fugu-core-api` | 12 | 61 | 0 | 0 | 0 | **PASS** |
| `fugu-discord-hub` | 30 | 203 | 0 | 0 | 0 | **PASS** |
| `fugu-map` | 22 | 283 | 0 | 0 | 0 | **PASS** |
| `fugu-map-gateway` | 17 | 119 | 0 | 0 | 0 | **PASS** |
| `fugu-preflight` | 2 | 13 | 0 | 0 | 0 | **PASS** |
| **合計** | **83** | **679** | **0** | **0** | **0** | **PASS（100%）** |

- `WebBundleIntegrityTest.java` の最終 P2 追加後も `:fugu-map-gateway:test --no-daemon` 全件 PASS を確認済み。
- `node --check distribution/live-test/scenarios/b242-fugu-map.mjs` PASS。
- `distribution/manifests/platform-s0-s3.json` の `fugu-core-plugin` SHA-256（`a96cdfa710b90818d87fb932c74d1adcba9e09ebcec42e3ce0adefc6ba27d247`）および BOM `deploymentId`（`82133d5680e59ff2ac4651ad00fa506f6e9ba9c45b87b4560671df3bbd01f015`）を更新し、`stage-prod-26.2.ps1` ローカル preflight **`passed=true`** を確認済み。

---

## 2. 隔離スロット 2-Bot＋Playwright 実ブラウザ総合ライブテスト（2 回連続 PASS）

- **対象スロット**: `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`、Paper `1124` / RCON `25576` / Gateway `8889` / Internal `8890`）
- **使用ボット**: `fugubot1` / `fugubot2` / `fugubot3`（人の OP 名不使用）
- **ステージ配備**: `stage-prod-26.2.ps1 -Target ...\slot-2 -Owner ses-b242e-map-chat-dist -SkipBuild -SkipBackup -StageS5 -StageS6F -StageNext -StageS9 -StageS10`（`PREFLIGHT passed=true`）

| 回 | Run ID | 所要時間 | ステップ | `05` / `07` 3D セクション | 実 Discord 絵文字 | `povWsSeen` | `fuguVia` / AppErr / PageErr / 5xx | 終了復元（SHA-256） | 判定 |
|---|---|---:|---|---|---|---|---|---|---|
| **Run 1** | `20261213-221646-slot-2-p23120` | 58.1s | 5/5 PASS | `1072` / `1072` | `:image_rust:` OK | `true` | `0 / 0 / 0 / 0` | `properties`/`ops`/`FuguMap config.yml` 全一致・Via 除去 | **PASS (`EXIT 0`)** |
| **Run 2** | `20261213-221842-slot-2-p28608` | 58.9s | 5/5 PASS | `1120` / `1120` | `:image_rust:` OK | `true` | `0 / 0 / 0 / 0` | `properties`/`ops`/`FuguMap config.yml` 全一致・Via 除去 | **PASS (`EXIT 0`)** |

### 全 5 ステップ実測検証内容
1. **Gateway 接続と Fail-Closed 認証ゲート**: `/map/health` OK、未認証 `302/401`、`X-Forwarded-*` 偽装 `403`、CSRF ヘッダ欠落 `403`、`04`/`04b` 撮影、認証 WS `ws1`+`ws2` 確立。
2. **パーティ・位置バイパス・ピン・共有・イベント**: `/party create/invite/accept`、`/coords visibility hidden` 状態でのパーティ内 `FULL_DETAIL` 精細バイパス、個人ピン作成＆一覧、`/coords` 共有、運営 `/map event add` の `FULL_SYNC` v3 経由 `/map/api/state` 反映、パーティ脱退後の再非公開化＆テストデータ掃除。
3. **死亡 3 状態と `/map nav death`**: 死亡記録生成および `/map nav death` 案内開始。
4. **絵文字同期・双方向チャット・全経路ウィスパー**: 動的 Discord 絵文字同期（`00_maptest` 含む）＆実ギルド絵文字配信、`Web↔MC↔Discord` 双方向ループ防止チャット（`@everyone` 無害化、`[Web]` 表記）、MC→Web 閲覧中ウィスパー（`[Web閲覧中へ送信]`）・Web→MC 返信・MC `/r` 往復、MC `/w @a` 日本語セレクタ拒否＆Web `@a` HTTP 400 拒否。
5. **実ブラウザ 3D/2D・視点＆`pov_revoked`・絵文字ピッカー**: SwiftShader WebGL2 による Overworld 3D 地形描画（`1072`〜`1120` セクション）・2D 切替・Nether 3D 手動 Y スライス UI・`3P`/`1P` 視点＆`/coords visibility hidden` 即時 `pov_revoked` 解除バナー・Overworld 3D 復帰・展開済み絵文字ピッカー＆実 Discord 絵文字 `:image_rust:` インライン描画（7 カット撮影）。

---

## 3. 独立 Visual QA（全 7 カット目視確認）

- **モデル**: `google-ai-plan/gemini-4-neon#high`（Read-Only 画像目視）
- **証跡フォルダ**: `docs/audits/2026-12-13-B-242e-evidence/`
  1. `04-web-auth-gate.png` — **PASS**（未認証ログインゲート・非ネオン配色）
  2. `04b-web-auth-denied.png` — **PASS**（未紐付け拒否バナー）
  3. `05-web-map-3d-2d.png` — **PASS**（Overworld 3D 地形＋2 アバター・HUD 非干渉）
  4. `05c-web-map-2d-overworld.png` — **PASS**（Overworld 2D 地形＆`2D` active 強調・3D 重なりなし）
  5. `05b-web-map-2d-nether.png` — **PASS**（Nether 3D＋`Y スライス` スライダー `122` 表示）
  6. `06-web-pov-and-revoked.png` — **PASS**（`#pov-hud` 非表示＋日本語解除バナー「公開設定の変更」＋3D 地形）
  7. `07-web-chat-emoji-whisper.png` — **PASS**（Overworld 3D 復帰地形＋展開済み絵文字ピッカー `?` フォールバック＆1 行省略＋実 Discord 絵文字インライン描画＋日本語チャット/ウィスパー）
- **最終判定**: **PASS（`P0=0 / P1=0 / P2=0`）**

---

## 4. 未実施・ユーザー確認待ち範囲（明記）
- 実人間による実クライアント／実ブラウザ手触り確認（[USER-REAL-CLIENT-TEST-CHECKLIST.md](../ops/USER-REAL-CLIENT-TEST-CHECKLIST.md)）
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番 `%USERPROFILE%\.cloudflared\config.yml`・本番プレイヤーデータへの反映（すべて非接触）
- ゲーム内 Companion UI（`B-242c` Wave 3）および `B-221` 本番 watchdog/preflight 実機結合（仕様書 [B-242-MAP-GATEWAY-B221-HOOKS.md](../ops/B-242-MAP-GATEWAY-B221-HOOKS.md) 整備済み）

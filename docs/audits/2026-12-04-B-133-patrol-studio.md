# B-133 Phase 3 独立監査報告書（Web 3D Combat Studio・ランチャー・検証・サーバーライブシナリオ）

- 実施日: 2026-12-04
- 担当: 独立パトロール（Gemini 4 Neon）
- 対象設計書: `docs/batches/B-133-COMBAT-REBORN-P3.md`
- 監査範囲:
  - `distribution/combat-studio/**`（`server.mjs`, `verify-studio.mjs`, `motions/*.json`, `public/**`）
  - `distribution/scripts/combat-studio.ps1`
  - `distribution/live-test/scenarios/combat-reborn-p3.mjs`
  - 単一ソース照合対象: `fugu-companion-client/src/main/resources/fugu-companion/motions/*.json`, `MotionTimelineJson.java`, `MotionTimeline.java`, `MotionTimelineEvaluator.java`
  - サーバー応答照合対象: `CombatCommand.java`, `CombatStudioService.java`
- **総合判定: PASS** — P0: **0件** / P1: **0件** / P2: **6件**

---

## 1. 実行検証サマリー

| コマンド / 検査 | 結果 | 出力要点 |
|---|---|---|
| `node distribution/combat-studio/verify-studio.mjs` | **PASS (exit 0)** | 3D WebGL 4技描画・1280x720収まり・コマ送り・0.25x・カメラ視点・オニオンスキン・A-Bループ・Mute/Solo・`hunter_ult` 14Fカットイン・指摘整形・コンソールエラー0件・PNG 3枚生成（105,561B / 86,946B / 119,517B）全合格 |
| `node --check distribution/live-test/scenarios/combat-reborn-p3.mjs` | **PASS (exit 0)** | 構文エラーなし |
| PowerShell AST 構文検査（`distribution/scripts/combat-studio.ps1`） | **PASS (0 errors)** | `PS1_PARSE_ERRORS=0` |
| 4 JSON バイト一致検証（studio vs companion resources） | **PASS (4/4 一致)** | `hunter_basic_1.json` (5,056B), `hunter_heavy.json` (5,765B), `hunter_rapid.json` (7,419B), `hunter_ult.json` (7,644B) すべて `Buffer.equals === true` |
| スキーマ全キー・型厳密検証（vs `MotionTimelineJson.java`） | **PASS (0 errors)** | ルート15キー＋全7トラック項目のキー名・型・Easing・ParticleKind・フレーム範囲すべて 100% 一致 |
| `server.mjs` セキュリティ実測プローブ（エフェメラル `port=0`） | **PASS（軽微 P2 あり）** | 非ループバック拒否・各種トラバーサル遮断・不正ID/JSON/スキーマ拒否・256KB超遮断を確認（詳細は下記） |

---

## 2. 重点監査観点別チェック結果

### 2.1 HTTP サーバーセキュリティ（`distribution/combat-studio/server.mjs`）

| 検査項目 | 判定 | 根拠（file:line）＆実測結果 |
|---|---|---|
| ループバック限定バインド | **合格** | `server.mjs:10, 13, 28, 38-39, 44-46`。既定 `DEFAULT_HOST = "127.0.0.1"`、許可リスト `LOOPBACK_HOSTS = new Set(["127.0.0.1", "localhost", "::1"])`。`--host 0.0.0.0` 指定時は `server.listen` 前に例外送出・exit 1 で起動拒否（実測確認済）。`--port` も `0..65535` 整数検証済（`32-37`）。 |
| 静的ファイル配信のパストラバーサル防御 | **合格（P2-1, P2-3）** | `server.mjs:162-163, 299-318`。`path.resolve` + `path.relative` により `GET /..%2Fserver.mjs` → `403`、`/%2e%2e/server.mjs` → `404`、`/%2e%2e%5cserver.mjs` → `403`、`/%5cWindows%5cwin.ini` → `403`、`/C:/Windows/win.ini` → `403`、`/index.html%00.png` → `404` を実測確認。なおシンボリックリンク透過防止（`fs.realpathSync`）および不正パーセントエンコードの `400` 化は P2 として記録。 |
| `/api/motions/:id` GET/PUT 検証＆サイズ上限＆原子的保存 | **合格（P2-2, P2-4）** | `server.mjs:11-12, 63-79, 87-93, 95-104, 128-148, 198-253`。<br>- `ID_REGEX = /^[a-z0-9_-]{1,48}$/`（`12, 96`）で `..%2Fserver`・`%2e%2e%5cserver`・`UPPERCASE`・49文字 ID をすべて `400` 拒否（実測確認済）。<br>- `MAX_BODY_BYTES = 256 * 1024`（`11, 69-73, 221`）で超過ペイロードをパース前に遮断（ただし `req.destroy()` による `ECONNRESET` 化は P2-2）。<br>- `validateMotionPayload`（`128-148`）で `schemaVersion === 1`・`id === expectedId`・`fps > 0`・整数 `totalFrames > 0`・`bones` オブジェクトを検証（不正 JSON / `schemaVersion: 2` / `id` 不一致 / `totalFrames: 0` すべて `400` 実測確認済）。<br>- `atomicWriteUtf8`（`87-93`）で同一ディレクトリへ一時ファイル書込後 `fs.renameSync` で原子的置換（同一 ms 衝突耐性は P2-4）。 |
| `?syncClient=1` / `POST /api/sync-all` の書込先限定 | **合格（P2-5）** | `server.mjs:81-85, 237-246, 255-269`。書込先は `getClientMotionsTargetDir()` の固定値 `path.join(process.env.APPDATA, ".minecraft", "config", "fugu-companion", "motions")` のみで、クエリやボディから任意パスを指定する経路は存在しない。本番 `26.2 - コピー` や任意ディレクトリへの書込経路は **0件**。 |

### 2.2 単一ソース・スキーマ整合性

| 検査項目 | 判定 | 根拠（file:line）＆検証結果 |
|---|---|---|
| 4 JSON ファイルのバイト同一性 | **合格** | `distribution/combat-studio/motions/` と `fugu-companion-client/src/main/resources/fugu-companion/motions/` のファイル一覧は完全一致（4ファイルのみ）かつ全ファイル 100% バイト同一：<br>- `hunter_basic_1.json`（5,056 bytes）<br>- `hunter_heavy.json`（5,765 bytes）<br>- `hunter_rapid.json`（7,419 bytes）<br>- `hunter_ult.json`（7,644 bytes） |
| `MotionTimelineJson.java` / `MotionTimeline.java` とのフィールド名・型一致 | **合格** | 全4 JSON の全階層を `MotionTimelineJson.java:44-76, 381-546` および `MotionTimeline.java:15-268` と突合：<br>- ルート15項目（`schemaVersion`, `id`, `name`, `job`, `fps`, `totalFrames`, `weapon`, `keyFrames`, `bones`, `trails`, `particles`, `hitboxes`, `camera`, `cutin`, `sounds`）の欠落・余剰キー **0件**。<br>- `bones` 必須7ボーン（`head`, `body`, `rightArm`, `leftArm`, `rightLeg`, `leftLeg`, `weapon`）および `BoneKeyframe`（`frame`, `pos`, `rot`, `ease`）、`TrailEvent`（9項目）、`ParticleEvent`（11項目）、`HitboxEvent`（7項目）、`CameraEvent`（9項目）、`CutinEvent`（9項目）、`SoundEvent`（5項目）のキー名・数値型・Vec3長・Easing 6種・ParticleKind 5種すべて **0件不一致**。<br>- 評価ロジックも `motion-eval.js:25-138` と `MotionTimelineEvaluator.java:116-199`（ボーン補間・カメラエンベロープ `u < 0.85`・シェイク減衰 `1 - u * 0.4`）が完全一致。 |
| WebGL リソース解放（リーク確認） | **合格** | `viewer3d.js:553-559, 585, 604-624, 627` で毎フレーム再生成される `trailGroup` / `hitboxGroup` は `_clearGroup` で `geometry.dispose()`・`material.dispose()` を徹底し、パーティクルは `particlePool` + 共有 `particleGeom` 再利用、軌跡テクスチャ `this.trailTexture` も使い回しで GPU リークなし。 |

### 2.3 ランチャー（`distribution/scripts/combat-studio.ps1`）＆ 検証スクリプト（`verify-studio.mjs`）

| 検査項目 | 判定 | 根拠（file:line） |
|---|---|---|
| UAC 不要・ローカル起動・クリーン終了 | **合格（P2-6）** | `combat-studio.ps1:1-61`。管理者昇格（`#Requires -RunAsAdministrator` / `-Verb RunAs`）なし。`--host 127.0.0.1` 固定起動（`15, 21`）、`/api/health` 準備待機（`24-43`、異常終了検知含む）、`-NoOpen` 分岐（`46-50`）、`finally` での確実な `Stop-Process`（`56-61`）。 |
| 外部 CDN 呼び出しゼロ | **合格** | `distribution/combat-studio/` 全ファイルで `http://` / `https://` / `cdn` を検索し、ヒットは `server.mjs:162, 337` のローカルURLのみ。`index.html:7-13` は `importmap` でローカル `/vendor/three/three.module.js` を参照し、`server.mjs:271-297` がローカル `distribution/live-test/node_modules/three` から配信（`OrbitControls.js` の `from 'three'` もローカルパスへ書換済）。 |
| `verify-studio.mjs` 検証カバレッジ＆終了処理 | **合格** | `verify-studio.mjs:34-76, 123-320`。`--host 127.0.0.1 --port 0` で分離起動し、API・スキーマ・トラバーサル・1280x720 レイアウト・全4技 WebGL 描画・UI操作全般・コンソールエラー0件・PNG 3枚を検証し、`finally`（`315-320`）で `browser.close()` と `child.kill()` を確実実行。 |

### 2.4 サーバーライブテストシナリオ（`distribution/live-test/scenarios/combat-reborn-p3.mjs`）

| 検査項目 | 判定 | 根拠（file:line） |
|---|---|---|
| 11秒スパム対策間隔 | **合格** | `combat-reborn-p3.mjs:9, 49-58`。`COMMAND_GAP_MS = 11_000`、`sendCommand` 内で毎回 `waitCommandGap()` を強制してから `lastCommandAt = Date.now()` を記録し、全13件のチャットコマンドが 11秒以上空く設計。各ステップのタイムアウト（45s / 60s / 150s / 60s）および全体 `budgetMs = 360_000` も十分な余裕あり。 |
| OP 拒否検証＋再 OP 付与 | **合格** | `combat-reborn-p3.mjs:108-129`。`deop fugubot1` → `opped = false`（`111-112`）後に `/combat studio enter` で `OPのみ` 拒否応答（`CombatCommand.java:292` 一致）をアサート（`115-121`）、直後に `opped = true; op fugubot1` で復帰（`123-125`）。`opped = true` を `rcon` 前に立てているため通信異常時も `finally` で確実に `deop` される。 |
| スタジオダミー出現・削除＆全コマンド応答アサート | **合格** | - 出現（`23-44, 131-154`）: `/combat status` の `戦闘モード` & `ソウル:100/`（`CombatCommand.java:178-183` 一致）＋ RCON `if entity @e[tag=fugu_combat_studio_dummy,distance=..10]` と Bot クライアント側 `armor_stand` 認識の二重確認。<br>- 再生/停止系8コマンド（`156-204`）: `list` / `play hunter_ult 0.5` / `pause` / `frame 14` / `speed 0.25` / `reload` / `capture hunter_ult` / `stop` の全述語が `CombatCommand.java:309-312`・`CombatStudioService.java:139-249` の出力文字列と 100% 一致。<br>- 終了・削除（`206-228`）: `/combat studio exit` の `終了` 応答確認後、`if entity` 非通過 AND `unless entity` 通過の二重アサートでスタジオダミー完全撤去を検証。 |
| `finally` クリーンアップ | **合格（P2-6）** | `combat-reborn-p3.mjs:242-265`。`kill @e[tag=fugu_combat_studio_dummy]`・`kill @e[tag=fugu_combat_training_dummy]` → `forceload remove 9990 9990 10010 10010`（エンティティ削除をチャンク解放前に実施する正しい順序）→ `if (opped) deop fugubot1` を個別 `try/catch` で保護。異常終了時の石足場撤去未実施のみ軽微 P2。 |

---

## 3. 指摘一覧（P0 / P1 / P2）

### P0（クリティカル・即時ブロッカー）

なし（**0件**）。

### P1（重要修正・仕様逸脱・実害バグ）

なし（**0件**）。

### P2（軽微・多層防御・エッジケース品質改善）

#### [P2-1] 静的ファイル配信・モーション操作で `fs.realpathSync` によるシンボリックリンク透過チェックが未実装
- **該当箇所**: `distribution/combat-studio/server.mjs:95-104, 300-310`
- **詳細**: `path.resolve` + `path.relative` による語彙的パストラバーサル防御は完全に機能しているが、`public/` や `motions/` 配下にシンボリックリンク／NTFS ジャンクションが置かれた場合、`fs.statSync(candidate).isFile()` がリンク先を辿るためルート外ファイルへ到達し得る。
- **推奨改善**: 存在確認後に `fs.realpathSync(candidate)` と `fs.realpathSync(resolvedPublicDir)`（および `resolvedMotionsDir`）の包含関係を再検証する。

#### [P2-2] 256KB 超ペイロード受信時に `req.destroy()` でソケット即断し、HTTP `413` ではなく `ECONNRESET` になる
- **該当箇所**: `distribution/combat-studio/server.mjs:67-73, 321-324`
- **詳細**: `total > maxBytes` 時に `reject({ statusCode: 413 })` の直後で `req.destroy()` を呼ぶため、後段の `sendError(res, 413, "Payload too large")` がフラッシュされる前に TCP 接続が切断される（実測で `ECONNRESET` を確認）。サイズ制限による DoS 防止自体は成立しているが、クライアントは `413` ステータスを受け取れない。
- **推奨改善**: `rejected` フラグを立てて `req.pause()` し、`sendError(res, 413, ...)` 送信時（`Connection: close` 付き）に応答完了後切断する。

#### [P2-3] 不正パーセントエンコーディング URL で `500 Internal error` が返る
- **該当箇所**: `distribution/combat-studio/server.mjs:163, 321-324`
- **詳細**: `GET /%E0%A4%A` 等で `decodeURIComponent(urlObj.pathname)` が `URIError` を投げ、そのまま `500 {"ok":false,"error":"URI malformed"}` が返却される（実測確認済）。また `server.mjs:280, 316` の `fs.createReadStream(...).pipe(res)` にストリーム `error` リスナが無い。
- **推奨改善**: `decodeURIComponent` を `try/catch` で囲んで `400 Bad Request` を返し、ReadStream に `.on("error", ...)` を付与する。

#### [P2-4] `atomicWriteUtf8` の同一ミリ秒一時ファイル名衝突リスク＆失敗時 `.tmp` 未削除
- **該当箇所**: `distribution/combat-studio/server.mjs:87-93`（関連: `distribution/combat-studio/public/app.js:291-305`）
- **詳細**: 一時ファイル名が `.${basename}.tmp.${process.pid}.${Date.now()}` のみのため、同一ミリ秒内の並行 `PUT` / `sync-all` でファイル名が重複し得る。また `renameSync` 失敗時に `.tmp` が残る。なお `app.js:293-298` の「ゲームへ即反映」は `PUT ?syncClient=1` と `POST /api/sync-all` を連続実行するため、編集中の 1 ファイルが `%APPDATA%` へ二重書込される（無害）。
- **推奨改善**: 一時ファイル名に単調増加カウンタまたは `crypto.randomBytes(4).toString("hex")` を付与し、`catch` で `fs.rmSync(tmpPath, { force: true })` を行う。

#### [P2-5] `POST /api/sync-all` の `Origin` 未検証（ローカル CSRF 耐性）＆ `feedback.js:189` の未エスケープ `innerHTML`
- **該当箇所**:
  - `distribution/combat-studio/server.mjs:255-269`
  - `distribution/combat-studio/public/feedback.js:189`
- **詳細**:
  1. `POST /api/sync-all` はプリフライト不要の単純 `POST` であり、スタジオ起動中に外部 Web ページからトリガー可能（影響は検証済みローカル JSON の `%APPDATA%` 再同期に限定されるが、多層防御として `PUT`/`POST` で `Origin` を `127.0.0.1` / `localhost` または未指定のみに制限するのが望ましい）。
  2. `feedback.js:189` で `this.selected.id` をエスケープせず `header.innerHTML` に埋め込んでいる（他の UI 出力はすべて `textContent`）。ローカル JSON 由来だが、`createElement` + `textContent` への統一で DOM XSS シンクを完全に除去できる。

#### [P2-6] `combat-studio.ps1` のスペース含有 `-MotionsDir` クォート耐性＆`combat-reborn-p3.mjs` `finally` の足場ブロック撤去非対称
- **該当箇所**:
  - `distribution/scripts/combat-studio.ps1:15-21`
  - `distribution/live-test/scenarios/combat-reborn-p3.mjs:232-234, 242-265`
- **詳細**:
  1. Windows PowerShell 5.1 の `Start-Process -ArgumentList $nodeArgs` は配列要素内のスペースを自動クォートしないため、`-MotionsDir` に空白を含むカスタムパスを指定すると引数が分割される（既定リポジトリパスには空白が無いため通常起動は問題なし）。
  2. `combat-reborn-p3.mjs` は正常終了時（`232-233`）に `clear` と石足場撤去（`fill 9990 149 9990 10010 155 10010 minecraft:air`）を行うが、途中失敗時の `finally`（`242-265`）はダミー削除・`forceload remove`・`deop` のみで石足場撤去を含まない（次回実行時に上書き撤去されるため実害は軽微）。

---

## 4. 最終判定

- **判定: PASS**
- **件数**: P0 **0件** / P1 **0件** / P2 **6件**
- Web 3D Combat Studio のループバック限定・パストラバーサル防御・スキーマ厳密一致・`%APPDATA%` 限定同期・外部 CDN ゼロ・UAC 不要起動・ライブテストシナリオの 11秒間隔＆OPゲート＆クリーンアップのすべてが設計契約を満たしており、Phase 3 完了およびライブテスト進行に支障なし。P2 項目は次バッチまたはメンテナンス時に反映推奨。

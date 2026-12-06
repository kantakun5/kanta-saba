# B-168 Wave 2 独立実クライアント OpenGL 検証レポート

- **実施日時**: 2026-12-06 13:06〜13:09 JST
- **担当**: B-168 Wave 2 独立実クライアント OpenGL 検証（ソースコード無変更）
- **対象 Worktree**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b168-discord-chat-emoji`（`feat/b168-discord-chat-emoji`）
- **最終判定**: **PASS**（実クライアント `discord-emoji` 2 回連続 6/6 PASS ＋ 回帰 `b168-discord-chat-wave1` 6/6 PASS ＋ 関連エラー 0 件 ＋ 全復元・資源解放確認済み）

> [!NOTE]
> 自動化クライアント OpenGL 検証・ピクセル差分・ログ監査はすべて証拠付きで **PASS** しました。スクリーンショット 6 枚は [docs/audits/2026-12-06-B-168-evidence-shots/](2026-12-06-B-168-evidence-shots/) へ格納済みです。実クライアントの手触り・最終目視合格はユーザー確認担当です。

---

## 1. 使用スロット・リソース管理

| 項目 | 値 |
|---|---|
| 確保リース ID | `lease-83f1850c8440`（owner: `ses-b168-discord-chat-emoji`） |
| 確保資源 | `verify-server`, `gui-client`, `media-gw` |
| 使用スロット | `slot-2`（`C:\Users\12100f\AppData\Local\fugu-verify\slot-2`、本番コピーパスではないことを確認） |
| ポート | Paper `127.0.0.1:1124` / RCON `25576` / MediaGateway `127.0.0.1:8787` |
| 既存プラグイン退避先 | `C:\Users\12100f\AppData\Local\fugu-verify\slot-2\plugin-backups\20261206-pre-b168-w2\`（`FuguDiscordHub.jar`, `FuguMediaBridge.jar`） |
| MediaGateway 起動構成 | JDK 25 / 作業ディレクトリ `%TEMP%\b168-w2-gw-run` / ポート `8787` / 認証方式 `secret-file`（`FuguMediaBridge\config.yml` の `deployment-id`・`shared-secret-file` に準拠、秘密値非出力） |
| 終了時クリーンアップ | MediaGateway（PID `17760`）停止完了（`hasExited=True`、ポート `8787` 残存リスナー `0`） / `fugu-coord.ps1 release` 完了 / `fugu-coord.ps1 status` で `slot-2`・`gui-client`・`media-gw` 全 FREE 確認済み |

---

## 2. 成果物・配置 JAR SHA-256 照合

ビルド出力ベース: `C:\Users\12100f\AppData\Local\Temp\fugu-build\b168-discord-chat-emoji-d94f1d32`

| 成果物 | 期待・実測 SHA-256 | 照合結果 | 配置先 |
|---|---|---|---|
| `fugu-discord-hub\libs\FuguDiscordHub-0.1.0-S4.jar` | `CF9C1043B0CC9D8810277BE3EC578E8AE8159B32A429E6DDE5AB215D0E1A3CD2` | **一致** | `slot-2\plugins\FuguDiscordHub.jar`（配置後 SHA-256 一致） |
| `fugu-media-bridge\libs\FuguMediaBridge-0.1.0-S9.jar` | `687893D6F44A0D90B37A2A3279A3E066E06EB0B3C682AE2320767DA3974F6125` | **一致** | `slot-2\plugins\FuguMediaBridge.jar`（配置後 SHA-256 一致） |
| `fugu-media-gateway\libs\FuguMediaGateway-0.1.0-S9.jar` | `7D506D0D3B70AC636F969244EC7800B0EDBD01CD8E0C749BEAA70409094660FD` | **一致** | `127.0.0.1:8787` にて直接起動 |
| `fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar` | `5CEC7582326DD42A224D812CFA7D19C4F08E840B0B81049F85DF6D197C76FD2C` | **一致** | `:fugu-companion-fabric:runClientBot` 実クライアント検証 |

---

## 3. MediaGateway `/health`・絵文字キャッシュ確認

| 時点 | HTTP | `ok` | `emojis` 件数 | 補足 |
|---|---:|---|---:|---|
| 起動直後（初期） | 200 | `true` | `0` | `assetTtlSec=3600`, `assets=0`, `liveBytes=0` |
| Run 1 (`discord-emoji`) 完了後 | 200 | `true` | **`51`** | Paper `FuguDiscordHub` → `FuguMediaBridge` → Gateway 同期確認 |
| Run 2 (`discord-emoji`) 完了後 | 200 | `true` | **`51`** | `emojis > 0` 維持 |
| 回帰 (`b168-discord-chat-wave1`) 完了後 | 200 | `true` | **`52`** | 実サーバー絵文字 51 件＋テスト注入 `:00_fugutest:` 1 件の同期確認 |

- 実クライアントログ確認: `media routing localServer=true localGateway=http://127.0.0.1:8787`、`discord emoji catalog synced version=8126b7ed4ddf42e5 total=51 usable=51`
- Gateway ローカルキャッシュ（`%TEMP%\b168-w2-gw-run\media-assets\emoji-cache`）: **25 件**生成を確認（静止画 `*-still.png` 24 件 ＋ アニメーション `1130867329077608508-anim.fani` 14,544 bytes 1 件）。実 Discord 絵文字のプロキシ取得・変換・ローカル配信が E2E で動作していることを確認。

---

## 4. 実クライアント OpenGL 検証結果（`discord-emoji` 2 回連続）

実行コマンド: `distribution\scripts\real-client-test.ps1 -Scenario discord-emoji -Target C:\Users\12100f\AppData\Local\fugu-verify\slot-2 -NoCoord -TimeoutSec 240`

### 4.1 総合メトリクス比較

| 項目 | Run 1 | Run 2 |
|---|---|---|
| 証拠ディレクトリ | `distribution\spikes\evidence\real-client\20261206-130659-custom-p27024-discord-emoji` | `distribution\spikes\evidence\real-client\20261206-130756-custom-p5704-discord-emoji` |
| 終了コード / 判定 | `0` / **PASS** | `0` / **PASS** |
| 所要時間 (`elapsedMs`) | `12705 ms` | `10043 ms` |
| `catalogCount` / `usableCount` | `51` / `51` | `51` / `51` |
| `animFrame1` → `animFrame2` | `4` → `1` | `1` → `3` |
| **`animPixelDelta`** | **`710601`** | **`730992`** |
| `autocompleteMatches` | `1` | `1` |
| `fuguErrors` (client) | `0` | `0` |
| `serverErrorCount` / `serverFuguErrorCount` | `0` / `0` | `0` / `0` |
| スクリーンショット枚数 | `6 / 6` | `6 / 6` |

### 4.2 全ステップ詳細

| # | ステップ名 | Run 1 | Run 2 | 詳細 |
|---:|---|---|---|---| 
| 1 | `catalog_sync` | **PASS** (`6972 ms`) | **PASS** (`6186 ms`) | `catalog=51 usable=51 static=zyagaimo anim=453434dde54342e09a99034651eac7dd` |
| 2 | `chat_inline_static_emoji` | **PASS** (`1141 ms`) | **PASS** (`602 ms`) | `alias=:zyagaimo:` |
| 3 | `chat_inline_anim_emoji` | **PASS** (`1551 ms`) | **PASS** (`1253 ms`) | Run 1: `frame1=4 frame2=1` / Run 2: `frame1=1 frame2=3` |
| 4 | `emoji_picker_stone_ui` | **PASS** (`1643 ms`) | **PASS** (`599 ms`) | `usable=51` |
| 5 | `shortcode_autocomplete` | **PASS** (`359 ms`) | **PASS** (`346 ms`) | `matches=1` |
| 6 | `fallback_and_hover` | **PASS** (`835 ms`) | **PASS** (`848 ms`) | `missing=:missing_emoji_test:` |

### 4.3 コピー済み Run 2 証拠ファイル一覧

格納先: `docs/audits/2026-12-06-B-168-evidence-shots/`

| ファイル名 | 種別 / 解像度 | サイズ (bytes) | SHA-256 先頭 16 桁 |
|---|---|---:|---|
| `01-chat-inline-static-emoji.png` | PNG `1280x720` | `494284` | `344526d11473945c` |
| `02-chat-inline-anim-frame1.png` | PNG `1280x720` | `473352` | `ed9bd62ee724fb4d` |
| `03-chat-inline-anim-frame2.png` | PNG `1280x720` | `456766` | `3b454794e3d7b2cf` |
| `04-emoji-picker-stone-ui.png` | PNG `1280x720` | `466924` | `4cc755d2814ba495` |
| `05-shortcode-autocomplete.png` | PNG `1280x720` | `427938` | `2e4545f8e2a73a4c` |
| `06-fallback-and-hover.png` | PNG `1280x720` | `410660` | `a3451f699eb6fd49` |
| `report.json` | JSON | `2911` | `9fca2d67bea84a2d` |
| `summary.json` | JSON | `9247` | `d06af0e384fd9233` |

---

## 5. Wave 1/2 統合回帰ライブテスト（`b168-discord-chat-wave1`）

- **実行コマンド**: `distribution\scripts\live-test.ps1 -Scenario b168-discord-chat-wave1 -Target C:\Users\12100f\AppData\Local\fugu-verify\slot-2 -NoCoord`
- **証拠ファイル**: `distribution\spikes\evidence\live-test\20261206-130843-custom-p30700-b168-discord-chat-wave1.json`
- **終了コード / 判定**: `0` / **PASS**（所要 `25000 ms`、6/6 ステップ PASS）
- **ハーネス検査**: `viaJarsRemoved=true`, `configByteMatch=true`, `propertiesByteMatch=true`, `opsJsonMatch=true`, `fuguOrViaErrorCount=0`

| # | ステップ名 | 結果 | 時間 | 詳細 |
|---:|---|---|---:|---|
| 1 | 参加 | **PASS** | `1885 ms` | `both joined` |
| 2 | D-068 と本文非破壊 | **PASS** | `19 ms` | `fugubot1: こんにちは :x: (raw=こんにちは :x:)` |
| 3 | Discord注入と絵文字(`:x:`とカスタム) | **PASS** | `113 ms` | `EmojiBot: :blobcat: ❌ hello` |
| 4 | チャット通知音トグルと永続化 | **PASS** | `11234 ms` | `off->on ok prefsBytes=39` |
| 5 | サーバー絵文字カタログ注入と `/emoji search`・`list` | **PASS** | `11122 ms` | `search=:00_fugutest: header=サーバー絵文字一覧 (1/4ページ・全52件)` |
| 6 | catchup と非同期 chat-log | **PASS** | `107 ms` | `catchup ok chatLogBytes=549` |

---

## 6. ログ監査

| 対象ログ | `FuguMediaGateway` / `FuguMediaBridge` / `FuguDiscordHub` 起因エラー | 備考 |
|---|---:|---|
| MediaGateway (`gateway.stdout.log` / `gateway.stderr.log`) | **0 件** | stdout 1 行（正常起動ログ）、stderr 0 行 |
| Run 1 (`paper.stdout/stderr`, `client.stdout/stderr`) | **0 件** | `serverErrorCount=0`, `serverFuguErrorCount=0`, client `fuguErrors=0` |
| Run 2 (`paper.stdout/stderr`, `client.stdout/stderr`) | **0 件** | `serverErrorCount=0`, `serverFuguErrorCount=0`, client `fuguErrors=0` |
| 回帰 (`b168-discord-chat-wave1`) | **0 件** | `fuguOrViaErrorCount=0`（`newErrorCount=1` は他プラグイン `FuguProposalBridge` の検証用 dev secret 通知のみで本件無関係） |

---

## 7. 復元ハッシュ確認（全 3 ラン共通・完全一致）

| 対象ファイル | Before SHA-256 | After SHA-256 | 一致判定 |
|---|---|---|---|
| `server.properties` | `140deafa1653c7d58957e8d8e93d4b7acc0566d332a77bf42e86361f08c2fcc2` | `140deafa1653c7d58957e8d8e93d4b7acc0566d332a77bf42e86361f08c2fcc2` | **一致 (`propertiesByteMatch=true`)** |
| `ops.json` | `b61550b259a04721955078ef551c50e05c3e029b7e7b617465c81c71796f287a` | `b61550b259a04721955078ef551c50e05c3e029b7e7b617465c81c71796f287a` | **一致 (`opsJsonMatch=true`)** |

- Run 1・Run 2・回帰 `b168-discord-chat-wave1` いずれも `restoreOk=true`（および回帰の `configByteMatch=true`）を確認。
- `exposureNote`: 全 3 ランとも `no tunnel config pointed at port 1124`。

---

## Round 2 再検証結果

- **実施日時**: 2026-12-06 13:29〜13:30 JST
- **担当**: B-168 Wave 2 独立実クライアント OpenGL 検証 Round 2（ソースコード無変更）
- **最終判定**: **PASS**（実クライアント `discord-emoji` 2 回連続 `6/6` PASS ＋ インライン実描画・24/24 ピッカー READY・絵文字 BBox ピクセル差分・ホバーツールチップ全確認 ＋ 関連エラー 0 件 ＋ 全復元・資源解放確認済み）

### R2-1. 使用スロット・リソース管理

| 項目 | 値 |
|---|---|
| 確保リース ID | `lease-b00ca550a763`（owner: `ses-b168-discord-chat-emoji`） |
| 確保資源 | `verify-server`, `gui-client`, `media-gw` |
| 使用スロット | `slot-3`（`C:\Users\12100f\AppData\Local\fugu-verify\slot-3`、本番コピーパスではないことを確認） |
| ポート | Paper `127.0.0.1:1125` / RCON `25577` / MediaGateway `127.0.0.1:8787` |
| 既存プラグイン退避先 | `C:\Users\12100f\AppData\Local\fugu-verify\slot-3\plugin-backups\20261206-pre-b168-w2-r2\`（`FuguDiscordHub.jar`, `FuguMediaBridge.jar`） |
| MediaGateway 起動構成 | JDK 25 / 作業ディレクトリ `%TEMP%\b168-w2-r2-gw-run` / ポート `8787` / 認証方式 `secret-file`（`FuguMediaBridge\config.yml` の `deployment-id`・`shared-secret-file` に準拠、秘密値非出力） |
| 終了時クリーンアップ | MediaGateway（PID `28456`）停止完了（`hasExited=True`、ポート `8787` 残存リスナー `0`） / `fugu-coord.ps1 release` 完了 / `fugu-coord.ps1 status` で `slot-3`・`gui-client`・`media-gw` 全 FREE 確認済み |

### R2-2. 成果物・配置 JAR SHA-256 照合

ビルド出力ベース: `C:\Users\12100f\AppData\Local\Temp\fugu-build\b168-discord-chat-emoji-d94f1d32`（[2026-12-06-B-168-wave2-gradle-test.log](2026-12-06-B-168-wave2-gradle-test.log) 照合済み）

| 成果物 | 実測 SHA-256 | 照合結果 | 配置先 |
|---|---|---|---|
| `fugu-discord-hub\libs\FuguDiscordHub-0.1.0-S4.jar` | `CF9C1043B0CC9D8810277BE3EC578E8AE8159B32A429E6DDE5AB215D0E1A3CD2` | **一致** | `slot-3\plugins\FuguDiscordHub.jar`（配置後 SHA-256 一致） |
| `fugu-media-bridge\libs\FuguMediaBridge-0.1.0-S9.jar` | `687893D6F44A0D90B37A2A3279A3E066E06EB0B3C682AE2320767DA3974F6125` | **一致** | `slot-3\plugins\FuguMediaBridge.jar`（配置後 SHA-256 一致） |
| `fugu-media-gateway\libs\FuguMediaGateway-0.1.0-S9.jar` | `7D506D0D3B70AC636F969244EC7800B0EDBD01CD8E0C749BEAA70409094660FD` | **一致** | `127.0.0.1:8787` にて直接起動 |
| `fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar` | `E39D3E166C8BBFDBD7FEE1688970E6148CD58CA1B20B833096EF7A5DCCF9560C` | **一致** | `:fugu-companion-fabric:runClientBot` 実クライアント検証 |
| `fugu-companion-client\libs\FuguCompanionClient-0.1.0-S0.jar` | `43DDED088424846712D42977A0A6F05E0C90FCFA2CDAFD749DE6DE44CE4DDB7C` | **一致** | Companion Client ライブラリ |

### R2-3. MediaGateway `/health`・絵文字キャッシュ確認

| 時点 | HTTP | `ok` | `emojis` 件数 | 補足 |
|---|---:|---|---:|---|
| 起動直後（初期） | 200 | `true` | `0` | `assetTtlSec=3600`, `assets=0`, `liveBytes=0` |
| Run 1 (`discord-emoji`) 完了後 | 200 | `true` | **`51`** | Paper `FuguDiscordHub` → `FuguMediaBridge` → Gateway 同期確認 |
| Run 2 (`discord-emoji`) 完了後 | 200 | `true` | **`51`** | `emojis=51` 維持 |

- 実クライアントログ確認（Run 1 / Run 2 共通）: `media routing localServer=true localGateway=http://127.0.0.1:8787`、`discord emoji catalog synced version=8126b7ed4ddf42e5 total=51 usable=51`
- Gateway ローカルキャッシュ（`%TEMP%\b168-w2-r2-gw-run\media-assets\emoji-cache`）: **25 件**生成（静止画 `*-still.png` 24 件 ＋ アニメーション `1130867329077608508-anim.fani` 14,544 bytes 1 件）。
- Gateway ログ: `stdoutLines=1`, `stderrLines=0`（エラー 0 件）。

### R2-4. 実クライアント OpenGL 検証結果（`discord-emoji` 2 回連続）

実行コマンド: `distribution\scripts\real-client-test.ps1 -Scenario discord-emoji -Target C:\Users\12100f\AppData\Local\fugu-verify\slot-3 -NoCoord -TimeoutSec 240`

#### 総合メトリクス比較

| 項目 | Run 1 | Run 2 |
|---|---|---|
| 証拠ディレクトリ | `distribution\spikes\evidence\real-client\20261206-132900-custom-p24972-discord-emoji` | `distribution\spikes\evidence\real-client\20261206-132947-custom-p11276-discord-emoji` |
| 終了コード / 判定 | `0` / **PASS**（6/6 ステップ PASS） | `0` / **PASS**（6/6 ステップ PASS） |
| 所要時間 (`elapsedMs`) | `11064 ms` | `10245 ms` |
| `catalogCount` / `usableCount` | `51` / `51` | `51` / `51` |
| `renderedEmojiIds` 実描画確認 | **静止画 (`zyagaimo`) ＋ 動画 (`453434dde54342e09a99034651eac7dd`) 両方 PASS**（`renderedEmojiCount`: 1 → 3） | **静止画 (`zyagaimo`) ＋ 動画 (`453434dde54342e09a99034651eac7dd`) 両方 PASS**（`renderedEmojiCount`: 1 → 3） |
| `pickerReadyCount` / `pickerExpectedCount` | **`24 / 24`**（全可視スロット READY） | **`24 / 24`**（全可視スロット READY） |
| `animFrame1` → `animFrame2` | `2` → `4` | `3` → `4` |
| **`animEmojiBboxPixelDelta`** (`metrics.animPixelDelta`) | **`1032`**（絵文字 BBox ±4px 実差分 > 0） | **`1032`**（絵文字 BBox ±4px 実差分 > 0） |
| `autocompleteMatches` | `1` | `1` |
| ホバーツールチップ（shot 06） | **ACTIVE**（`hoverAlias=:zyagaimo:`） | **ACTIVE**（`hoverAlias=:zyagaimo:`） |
| クライアント `fuguErrors` | `0` | `0` |
| サーバー `serverErrorCount` / `serverFuguErrorCount` | `0` / `0` | `0` / `0` |
| サーバー/クライアント B-168・Via・Mixin エラー | `0` | `0` |
| スクリーンショット枚数 | `6 / 6` | `6 / 6` |
| `restoreOk`（`propertiesByteMatch` / `opsJsonMatch`） | `true`（`true` / `true`） | `true`（`true` / `true`） |

#### 全ステップ詳細

| # | ステップ名 | Run 1 | Run 2 | 詳細 |
|---:|---|---|---|---|
| 1 | `catalog_sync` | **PASS** (`6531 ms`) | **PASS** (`6103 ms`) | `catalog=51 usable=51 static=zyagaimo anim=453434dde54342e09a99034651eac7dd` |
| 2 | `chat_inline_static_emoji` | **PASS** (`839 ms`) | **PASS** (`689 ms`) | `alias=:zyagaimo: rendered=1` |
| 3 | `chat_inline_anim_emoji` | **PASS** (`1351 ms`) | **PASS** (`1349 ms`) | Run 1: `frame1=2 frame2=4` / Run 2: `frame1=3 frame2=4` |
| 4 | `emoji_picker_stone_ui` | **PASS** (`745 ms`) | **PASS** (`502 ms`) | `ready=24/24` |
| 5 | `shortcode_autocomplete` | **PASS** (`347 ms`) | **PASS** (`348 ms`) | `matches=1` |
| 6 | `fallback_and_hover` | **PASS** (`1060 ms`) | **PASS** (`1048 ms`) | `missing=:missing_emoji_test: hoverAlias=:zyagaimo: rendered=3` |

### R2-5. ログ監査・復元ハッシュ確認

- **ログ監査**: Run 1・Run 2 いずれも `FuguDiscordHub` / `FuguMediaBridge` / `FuguMediaGateway` / `FuguCompanion` / `ViaVersion` / `ViaBackwards` / `Mixin` 起因のエラーは **0 件**（`serverErrorCount=0`, `serverFuguErrorCount=0`, `fuguErrors=0`）。なお `slot-3` 起動初期ログ（テスト計測開始 `logOffset` 以前）に本件無関係の既存プラグイン通知（`FuguPotions` の `HubPanelProvider` 不在、`FuguProposalBridge` の検証用 dev secret 通知）が存在するが B-168 動作への影響なし。
- **復元ハッシュ（Run 1・Run 2 完全一致）**:
  - `server.properties`: `222408311e20d9d9744b737a0b5e9aea69fc0f5a88d8577c10217e3b90e341cd`（Before/After 一致、`propertiesByteMatch=true`）
  - `ops.json`: `b61550b259a04721955078ef551c50e05c3e029b7e7b617465c81c71796f287a`（Before/After 一致、`opsJsonMatch=true`）
  - `exposureNote`: Run 1・Run 2 とも `no tunnel config pointed at port 1125`。

### R2-6. 上書き更新済み Run 2 証拠ファイル一覧

格納先: `docs/audits/2026-12-06-B-168-evidence-shots/`（旧 R1 ファイル全削除のうえ R2 Run 2 成果物 8 点のみ配置）

| ファイル名 | 種別 / 解像度 | サイズ (bytes) | SHA-256 先頭 16 桁 |
|---|---|---:|---|
| `01-chat-inline-static-emoji.png` | PNG `1280x720` | `487590` | `6f0f61f331d90147` |
| `02-chat-inline-anim-frame1.png` | PNG `1280x720` | `460417` | `b977cfca745d3ad9` |
| `03-chat-inline-anim-frame2.png` | PNG `1280x720` | `443544` | `dfb9cc08f70695a4` |
| `04-emoji-picker-stone-ui.png` | PNG `1280x720` | `481186` | `56071e4fe94926c3` |
| `05-shortcode-autocomplete.png` | PNG `1280x720` | `416593` | `9b766201b883f12e` |
| `06-fallback-and-hover.png` | PNG `1280x720` | `396530` | `347d2a51bcc7e5e0` |
| `report.json` | JSON | `3050` | `aa8da263e0f0ade5` |
| `summary.json` | JSON | `9485` | `a6ff7387a79400ab` |

# B-168 Wave 1 独立実機ライブ検証レポート

- **実施日**: 2026-12-06 (JST)
- **バッチ**: `B-168` Wave 1（Worktree: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b168-discord-chat-emoji`）
- **対象モジュール**: `fugu-discord-hub`（コード変更なし・独立検証のみ）
- **使用スロット**: `slot-1`（`C:\Users\12100f\Desktop\26.2`、Paper `26.2-87`、`127.0.0.1:1123` / RCON `25575`）
  - ※ 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・`secrets/`・`*.secret` には一切未接触。
  - ※ `fugu-coord.ps1 acquire` 実行時点で `slot-2` 使用中・`slot-3` 予約直前のため `slot-1` が自動割当された。
- **最終判定**: **FAIL（Run 1 `b168-discord-chat-wave1` Step 2 タイムアウトのため中断・再修正要）**

---

## 1. リース取得・解放の証跡

全実行を PowerShell の `try { ... } finally { fugu-coord.ps1 release ... }` で包囲し、失敗・中断時を含め確実にリースを解放した。

| 回 | 用途 | `leaseId` | スロット | 対象パス | 解放終了コード | `status` 解放確認 |
|---|---|---|---|---|---:|---|
| 1 回目 | `stage-prod-26.2.ps1` フルステージ試行 | `lease-c7dcdcddd565` | `slot-1` | `C:\Users\12100f\Desktop\26.2` | `0` | 解放済み確認（`11:29:40 JST`） |
| 2 回目 | 単体 JAR ステージ＋ライブテスト | `lease-48ddf1cb28d0` | `slot-1` | `C:\Users\12100f\Desktop\26.2` | `0` | 解放済み確認（`11:42:28 JST` 時点で他レーン `ses-b166-market-boards` が取得済み） |

---

## 2. ビルド＆ステージ配備結果

### 2-1. `stage-prod-26.2.ps1` フルステージ試行（FAIL・B-168 外部要因）
- コマンド: `distribution\scripts\stage-prod-26.2.ps1 -Target C:\Users\12100f\Desktop\26.2 -StageS5 -StageS6F -StageNext -StageS9 -StageS10 -SkipCoord`
- Gradle 全 104 タスクビルド: **`BUILD SUCCESSFUL`（49s）**
- Local Preflight（`run-preflight-local.ps1`）: **`exit=1`（target untouched で中断）**
  - エラー抜粋:
    ```
    FAIL LOCAL_HASH fugu-core-plugin: expected 73926f41a9da16b7f6943a3f5f5db6af9f0878c7a7a7f7bac0cae4713340d80b got 2a2d687d892d4d98722a82fd127f9628bc94e898476c7db56f534e1566a772bc
    PREFLIGHT passed=false evidence=C:\Users\12100f\.local\share\opencode\worktree\779a04\b168-discord-chat-emoji\distribution\spikes\evidence\s0-preflight-stage-164\preflight-local.json
    preflight failed — aborting stage (target untouched)
    ```
  - 原因: `main` コミット `9367860`（B-154）で `fugu-core-plugin` が変更された際、`distribution/manifests/platform-s0-s3.json` の `fugu-core-plugin` SHA-256 が未再生成のまま残っていたため（B-168 の変更とは無関係）。

### 2-2. 変更モジュール単体 JAR ステージング（`B-160`/`B-157` 準拠フォールバック・SUCCESS）
- コマンド: `.\gradlew.bat :fugu-discord-hub:jar --no-daemon` → **`BUILD SUCCESSFUL`（`10.2s`）**
- 既存バックアップ退避先: `C:\Users\12100f\Desktop\26.2\plugin-backups\20261206-pre-b168\FuguDiscordHub.jar`（旧サイズ `14,676,711` bytes、更新日時 `2026-12-03 18:26:39`）
- 配置済み JAR 確認:
  - パス: `C:\Users\12100f\Desktop\26.2\plugins\FuguDiscordHub.jar`（元成果物: `FuguDiscordHub-0.1.0-S4.jar`）
  - サイズ: **`14,691,720` bytes**
  - 更新日時: **`2026-12-06 11:15:25`**
  - SHA-256: `1C3DF53C1FCFFD3ED20D2B66B16BD28067161F6D040E8C4DCEB992112ADBCD8E`

### 2-3. `DiscordSRV\messages.yml` 読み取り専用チェック
- `distribution\scripts\apply-discordsrv-chat-formats.ps1` は引数が `-Target`（`-ServerDir` / `-CheckOnly` なし）かつファイルを直接書き換える実装のため、実行せず `C:\Users\12100f\Desktop\26.2\plugins\DiscordSRV\messages.yml` の対象 5 キーを読み取り専用で照合した。
- 結果: **4/5 一致、1/5 未適用（差分あり）**
  - `MinecraftChatToDiscordMessageFormat`: **不一致** — 実測 `"**%primarygroup%** %message%"`（B-168 期待値 `"%message%"`）
  - `MinecraftChatToDiscordMessageFormatNoPrimaryGroup`: 一致（`"%message%"`）
  - `DiscordToMinecraftChatMessageFormat`: 一致
  - `DiscordToMinecraftChatMessageFormatNoRole`: 一致
  - `DiscordToMinecraftMessageReplyFormat`: 一致

---

## 3. ライブテスト実行結果（全 5 シナリオ）

Run 1（`b168-discord-chat-wave1`）が Step 2 で失敗したため、手順に従い無意味なリトライを行わず Run 2 および回帰 3 シナリオを中断した。

| 順 | 区分 | シナリオ | 終了コード | 判定 | 所要時間 | 証跡パス | 残留 Via JAR | `fuguOrViaErrorCount` | `server.properties` / `ops.json` 復元 |
|---:|---|---|---:|---|---:|---|---:|---:|---|
| 1 | Run 1 | `b168-discord-chat-wave1` | `1` | **FAIL**（1/2 steps） | `479.3s`（`npm ci` 7m 含 / シナリオ本体 `22.7s`） | `distribution\spikes\evidence\live-test\20261206-114037-custom-p10480-b168-discord-chat-wave1.json` | `0`（`viaJarsRemoved=true`） | `6`（※下記注記、`FuguDiscordHub` 起因は `0`） | `propertiesByteMatch=true` / `opsJsonMatch=true` |
| 2 | Run 2 | `b168-discord-chat-wave1` | — | **SKIP（Run 1 失敗により中断）** | — | — | — | — | — |
| 3 | Reg 1 | `discord-emoji` | — | **SKIP（Run 1 失敗により中断）** | — | — | — | — | — |
| 4 | Reg 2 | `chat-summary` | — | **SKIP（Run 1 失敗により中断）** | — | — | — | — | — |
| 5 | Reg 3 | `chat-summary-sources` | — | **SKIP（Run 1 失敗により中断）** | — | — | — | — | — |

### Run 1 詳細（`b168-discord-chat-wave1`）
- Step 1 `参加`: **PASS**（`2,105 ms`、`both joined` — `fugubot1` / `fugubot2`）
- Step 2 `D-068 と本文非破壊`: **FAIL**（`20,009 ms`）
  - エラー内容:
    ```
    Error: chat timeout
        at Timeout._onTimeout (file:///C:/Users/12100f/.local/share/opencode/worktree/779a04/b168-discord-chat-emoji/distribution/live-test/lib/bots.mjs:79:16)
        at listOnTimeout (node:internal/timers:635:17)
        at process.processTimers (node:internal/timers:571:7)
    ```
  - 環境復元ハッシュ確認:
    - `server.properties`: `37d8e623a1d888635b722ff7b215c19cb65ea8c7fe3dd2fabce321a4565a674f`（前後一致 `match=True`）
    - `ops.json`: `b61550b259a04721955078ef551c50e05c3e029b7e7b617465c81c71796f287a`（前後一致 `match=True`）
    - Via JAR 撤去: `viaJarsRemoved=true`、テスト後 `plugins\Via*.jar` = **0 件**

---

## 4. 証跡ファイル＆サーバーログ監査結果

### 4-1. `FuguDiscordHub` データファイル確認（`C:\Users\12100f\Desktop\26.2\plugins\FuguDiscordHub\`）

| ファイル | 存在 | サイズ | 行数 | 備考 |
|---|---|---:|---:|---|
| `chatsound-prefs.tsv` | あり | `0 bytes` | `0 行` | Step 4（`/chatsound`）未到達のため空ファイルのみ生成 |
| `chat-log.tsv` | あり | `105 bytes` | `3 行` | 実行前 `59 bytes` / `2 行` → Step 2 の `fugubot1` 発言により非同期追記を確認 |

### 4-2. `logs\latest.log` 監査（総行数 `562 行`）
- **`dev.fugu.discord.hub` / `FuguDiscordHub` 起因の ERROR / Exception**: **0 件**
- 主な正常起動・動作ログ抜粋（秘密値・トークンなし）:
  - `L308`: `[FuguDiscordHub] Enabling FuguDiscordHub v0.1.0-S0`
  - `L309`: `[FuguDiscordHub] Identity registry open revision=3`
  - `L310`: `[FuguDiscordHub] chat summary on`
  - `L315`: `[FuguDiscordHub] FuguDiscordHub enabled linkRequired=false graceSeconds=120 identityRevision=3 catchup=true`
  - `L404`: `[FuguDiscordHub] Attached DiscordSRV AccountLinkManager`
  - `L412`: `[DiscordSRV] API listener dev.fugu.discord.hub.summary.SummaryVoiceFeed$Listener が購読を開始しました (メソッド数: 1 )`
  - `L414`: `[DiscordSRV] API listener dev.fugu.discord.hub.chat.DiscordSrvEmojiBridge$Listener が購読を開始しました (メソッド数: 2 )`
  - `L415`: `[FuguDiscordHub] emoji hook subscribed`
  - `L417`: `[Craft Scheduler Thread - 3 - FuguDiscordHub/INFO]: [FuguDiscordHub] emoji catalog count=51`
  - `L447`: `[11:40:53] [Async Chat Thread - #0/INFO]: [Not Secure] fugubot1: こんにちは :x:`
  - `L472-L474`: 終了時に `DiscordSrvEmojiBridge$Listener` / `SummaryVoiceFeed$Listener` とも正常に購読解除
- 他プラグイン起因エラー（`newErrorCount=7`, `fuguOrViaErrorCount=6` の内訳）:
  - `slot-1` の既存 `FuguPotions` / `FuguMediaBridge` / `FuguJukebox`（3 プラグイン × ヘッダ＋`Caused by` = 6 件）が `java.lang.ClassNotFoundException: dev.fugu.api.hub.HubPanelProvider` で起動失敗（上記 2-1 の `stage-prod-26.2.ps1` preflight 中断により `slot-1` の旧他プラグイン群を更新できなかったため）。
  - 残り 1 件は `FuguProposalBridge` の既知検証用 dev secret 通知（`fuguOrVia=false`）。

---

## 5. 原因分析と次のアクション（実装担当向け）

1. **主因（B-168 Wave 1 のライブ検証 FAIL）: `AsyncChatEvent.renderer(...)` 移行後のクライアント受信タイムアウト**
   - サーバー側 `latest.log` L447 では `[Not Secure] fugubot1: こんにちは :x:` と D-068 形式で正しくレンダリングされており、`chat-log.tsv` にも追記されている。
   - 一方で受信側ボット `fugubot2`（Mineflayer `version: "26.1"` + ViaBackwards `5.12.1`）は `bot.on("messagestr", ...)` で `line.includes("fugubot1") && line.includes("こんにちは :x:")` を 20 秒待ってタイムアウトした。
   - B-168 で `MinecraftChatListener` を `AsyncPlayerChatEvent.setFormat("%2$s")` から Paper `AsyncChatEvent.renderer(...)` へ切り替えた点に着目し、Paper 26.2 + ViaBackwards 5.12.1 + Mineflayer 間で `AsyncChatEvent.renderer` の送信パケット（`unsignedContent` / 動的 `ChatType`）が `messagestr` にどう渡るか（`fugubot1:` 欠落か未配送か）を確認・修正する必要がある。
2. **副因（インフラ / 環境）: `stage-prod-26.2.ps1` の preflight 不整合と `slot-1` の旧プラグイン残存**
   - `distribution/manifests/platform-s0-s3.json` の `fugu-core-plugin` SHA-256 が `9367860`（B-154）以降未更新のため、`stage-prod-26.2.ps1` が毎回 preflight で失敗する。
   - 再検証時は (a) `slot-2` / `slot-3`（他プラグイン版数が揃っているスロット）を確保して `fuguOrViaErrorCount=0` を達成するか、(b) マニフェスト整合後にフルステージで再実施すること。

---

## Round 2 再検証結果

- **実施日時**: 2026-12-06 11:50–11:51 (JST)
- **使用スロット / リース**: `slot-1`（`C:\Users\12100f\Desktop\26.2`、`127.0.0.1:1123` / RCON `25575`、`lease-47517b931ff4` — `finally` にて解放 `exit=0`、`fugu-coord.ps1 status` で `slot-1: 空き (FREE)` 確認済み）
- **配置 JAR**: `FuguDiscordHub-0.1.0-S4.jar` → `C:\Users\12100f\Desktop\26.2\plugins\FuguDiscordHub.jar`（`14,691,720` bytes、SHA-256 `1C3DF53C1FCFFD3ED20D2B66B16BD28067161F6D040E8C4DCEB992112ADBCD8E` 一致、`plugin-backups\20261206-pre-b168\FuguDiscordHub.jar` 退避済み）
- **Round 2 最終判定**: **FAIL（Step 1〜3 PASS 達成・Step 4 で `ChatSoundService.flushSync` の Windows `AccessDeniedException` 実バグを検出して中断）**

### R2-1. テストシナリオ独立チェック（安全規則・アサーション厳格性）
- `node --check distribution\live-test\scenarios\b168-discord-chat-wave1.mjs`: **PASS**（`exit=0`）
- `git diff`: 新規未追跡ファイルのためファイル全文を読み取り監査。
  - 安全規則: ボットは `fugubot1` / `fugubot2` のみ、`serverRoot()` に `コピー` 拒否ガードあり、コマンド間隔 11s 維持、本番・秘密未接触 → **適合**。
  - アサーション厳格性: Step 2 で `msg?.unsigned ?? msg` の D-068 表示検証に加えて生 `plainMessage` 非破壊（`raw === "こんにちは :x:"`）を厳格化、Step 3 で `fugu_emoji:123456789012345678:blobcat` の `insertion` メタデータ到達検証を追加、Step 5 で `00_fugutest` による 1 ページ目先頭整列対応 → **妥当（緩和なし）**。

### R2-2. ライブテスト実行結果（全 5 シナリオ）

| 順 | 区分 | シナリオ | 終了コード | 判定 | 所要時間 | 証跡パス | `viaJarsRemoved` | `propertiesByteMatch` / `opsJsonMatch` | `fuguOrViaErrorCount` |
|---:|---|---|---:|---|---:|---|---|---|---:|
| 1 | Run 1 | `b168-discord-chat-wave1` | `1` | **FAIL**（3/4 steps 到達） | `39.1s`（シナリオ本体 `18.2s`） | `distribution\spikes\evidence\live-test\20261206-115037-custom-p31208-b168-discord-chat-wave1.json` | `true`（残留 `0`） | `true` / `true` | `7`（うち **`FuguDiscordHub` 起因 `1`**、他プラグイン `6`） |
| 2 | Run 2 | `b168-discord-chat-wave1` | — | **SKIP（Run 1 失敗により中断）** | — | — | — | — | — |
| 3 | Reg 1 | `discord-emoji` | — | **SKIP（Run 1 失敗により中断）** | — | — | — | — | — |
| 4 | Reg 2 | `chat-summary` | — | **SKIP（Run 1 失敗により中断）** | — | — | — | — | — |
| 5 | Reg 3 | `chat-summary-sources` | — | **SKIP（Run 1 失敗により中断）** | — | — | — | — | — |

#### Run 1 ステップ別結果
1. `参加`: **PASS**（`2,083 ms`、`both joined`）
2. `D-068 と本文非破壊`: **PASS**（`26 ms`、`fugubot1: こんにちは :x: (raw=こんにちは :x:)`）
3. `Discord注入と絵文字(:x:とカスタム)`: **PASS**（`114 ms`、`EmojiBot: :blobcat: ❌ hello`、wire JSON 内 `fugu_emoji:123456789012345678:blobcat` 到達確認）
4. `チャット通知音トグルと永続化`: **FAIL**（`15,424 ms`）
   - 1 回目の `/chatsound`（OFF）は `chatsound-prefs.tsv` へ `<uuid>\t0` の永続化に成功。
   - 11 秒後の 2 回目の `/chatsound`（ON）で、`FuguDiscordHub` の非同期保存スレッドが `AccessDeniedException` を送出して保存に失敗し、ファイルが `<uuid>\t0` のまま更新されずタイムアウト。

### R2-3. 証跡ファイル＆`latest.log` 監査結果
- **データファイル（`C:\Users\12100f\Desktop\26.2\plugins\FuguDiscordHub\`）**:
  - `chatsound-prefs.tsv`: 存在あり、`39 bytes` / `1 行`（OFF 状態の `<uuid>\t0` が残存）
  - `chat-log.tsv`: 存在あり、`197 bytes` / `5 行`（Run 1 の MC チャット＋Discord 注入分が追記済み）
- **`logs\latest.log`（総行数 `554 行`）**:
  - **`FuguDiscordHub` / `dev.fugu.discord.hub` 起因のエラー・例外**: **1 件（ブロッカー）**
    ```
    L427: [11:51:04] [fugu-chatsound-io/WARN]: [FuguDiscordHub] Failed to save chatsound prefs
    L428: java.nio.file.AccessDeniedException: plugins\FuguDiscordHub\chatsound-prefs.tsv.tmp -> plugins\FuguDiscordHub\chatsound-prefs.tsv
    L434:     at FuguDiscordHub.jar//dev.fugu.discord.hub.chat.ChatSoundService.flushSync(ChatSoundService.java:249) ~[?:?]
    ```
  - 他プラグイン起因（`fuguOrViaErrorCount` 残 6 件）: Round 1 と同じく `slot-1` 既存の `FuguPotions` / `FuguMediaBridge` / `FuguJukebox` の `ClassNotFoundException: dev.fugu.api.hub.HubPanelProvider`（計 6 行）＋`FuguProposalBridge` dev secret 通知 1 行。

### R2-4. 検出された実バグと修正ポイント（実装担当向け）
- **原因箇所**: `fugu-discord-hub/src/main/java/dev/fugu/discord/hub/chat/ChatSoundService.java:249`（`flushSync()`）
- **メカニズム**: Windows NTFS 環境で `chatsound-prefs.tsv` が外部プロセス（Windows Defender スキャンやテストの読み取り等）に一瞬参照されている最中に `Files.move(tmp, prefsFile, REPLACE_EXISTING, ATOMIC_MOVE)` を実行すると `java.nio.file.AccessDeniedException` が発生する。現行コードは `AtomicMoveNotSupportedException` のみキャッチしており、`AccessDeniedException` 時の短時間リトライおよび非アトミック `Files.move(..., REPLACE_EXISTING)` / 直接上書きフォールバックがないため、設定保存がサイレントに欠損する。
- **推奨対応**:
  1. `ChatSoundService.flushSync()` に Windows 向け `AccessDeniedException`（および `FileSystemException`）時の短いバックオフ付きリトライ（例: 3〜5 回、20〜50ms 間隔）＋非アトミック置換フォールバックを追加し、回帰単体テストを添えること。
  2. 同様の `.tmp -> target` パターンを持つ `SummaryIo` 等の他永続化ヘルパーも合わせて確認すること。

---

## Round 3 再検証結果

- **実施日時**: 2026-12-06 11:56–11:59 (JST)
- **使用スロット / リース**: `slot-1`（`C:\Users\12100f\Desktop\26.2`、`127.0.0.1:1123` / RCON `25575`、`lease-f0671f1b6da9` — `finally` にて解放 `exit=0`、`fugu-coord.ps1 status` にて `slot-1: 空き (FREE)` 確認済み）
- **配置 JAR**: `FuguDiscordHub-0.1.0-S4.jar` → `C:\Users\12100f\Desktop\26.2\plugins\FuguDiscordHub.jar`（`14,692,634` bytes、更新日時 `2026-12-06 11:54:53`、SHA-256 `965462B513C582390C2F05D8DA69D5DE74FA6F37CBEAA72636BC57307C2563BD` 照合一致）
- **Round 3 最終判定**: **FAIL（Step 1〜4 PASS・`ChatSoundService` `AccessDeniedException` 修正＆`FuguDiscordHub` エラー 0 件を確認／Step 5 `/emoji list 1` 整列順不一致により中断）**

### R3-1. ライブテスト実行結果（全 5 シナリオ）

| 順 | 区分 | シナリオ | 終了コード | 判定 | 所要時間 | 証跡パス | `viaJarsRemoved` | `propertiesByteMatch` / `opsJsonMatch` | `fuguOrViaErrorCount` |
|---:|---|---|---:|---|---:|---|---|---|---:|
| 1 | Run 1 | `b168-discord-chat-wave1` | `1` | **FAIL**（4/5 steps 到達） | `71.9s`（シナリオ本体 `45.2s`） | `distribution\spikes\evidence\live-test\20261206-115813-custom-p29080-b168-discord-chat-wave1.json` | `true`（残留 `0`） | `true` / `true` | `6`（**`FuguDiscordHub` 起因 `0`**、他プラグイン `6`） |
| 2 | Run 2 | `b168-discord-chat-wave1` | — | **SKIP（Run 1 失敗により中断）** | — | — | — | — | — |
| 3 | Reg 1 | `discord-emoji` | — | **SKIP（Run 1 失敗により中断）** | — | — | — | — | — |
| 4 | Reg 2 | `chat-summary` | — | **SKIP（Run 1 失敗により中断）** | — | — | — | — | — |
| 5 | Reg 3 | `chat-summary-sources` | — | **SKIP（Run 1 失敗により中断）** | — | — | — | — | — |

#### Run 1 ステップ別結果
1. `参加`: **PASS**（`2,105 ms`、`both joined`）
2. `D-068 と本文非破壊`: **PASS**（`49 ms`、`fugubot1: こんにちは :x: (raw=こんにちは :x:)`）
3. `Discord注入と絵文字(:x:とカスタム)`: **PASS**（`110 ms`、`EmojiBot: :blobcat: ❌ hello` + wire JSON `fugu_emoji:123456789012345678:blobcat`）
4. `チャット通知音トグルと永続化`: **PASS**（`11,303 ms`、`off->on ok prefsBytes=39` — **Round 2 の Windows `AccessDeniedException` は完全解消を確認**）
5. `サーバー絵文字カタログ注入と /emoji search・list`: **FAIL**（`31,129 ms`、`Error: chat timeout` at `distribution/live-test/lib/bots.mjs:79:16`）
   - `latest.log` L426–L427 より `fugudiscord inject-emoji 00_fugutest 123456789012345678 false` と `/emoji search 00_fugutest` は成功し、11 秒後に `/emoji list 1` を実行した直後に 20 秒タイムアウト（計 `31.1s`）。

### R3-2. 証跡ファイル＆`latest.log` 監査結果
- **データファイル（`C:\Users\12100f\Desktop\26.2\plugins\FuguDiscordHub\`）**:
  - `chatsound-prefs.tsv`: 存在あり、`39 bytes` / `1 行`
  - `chat-log.tsv`: 存在あり、`289 bytes` / `7 行`
  - `*.tmp` 残留ファイル: **0 件**
- **`logs\latest.log`（総行数 `542 行`）**:
  - **`FuguDiscordHub` / `dev.fugu.discord.hub` 起因の ERROR / Exception**: **0 件**（起動・DiscordSRV 接続・`emoji catalog count=51`・シャットダウン購読解除まですべてクリーン）
  - 他プラグイン起因（`fuguOrViaErrorCount=6`, `newErrorCount=7` の内訳）: `slot-1` 既存 `FuguPotions` / `FuguMediaBridge` / `FuguJukebox` の `ClassNotFoundException: dev.fugu.api.hub.HubPanelProvider`（計 6 件）＋`FuguProposalBridge` dev secret 通知（1 件、`fuguOrVia=false`）。

### R3-3. Step 5 タイムアウトの正確な原因（実装担当向け）
- `EmojiCatalog.resolveCatalog`（`EmojiCatalog.java:204`）は `sorted.sort(Comparator.comparing(Entry::id))` で**絵文字 ID（文字列）昇順**に並べて `state.get().all()` に保持しており、`EmojiCatalog.search("", ...)`（`EmojiCatalog.java:135`、`/emoji list 1` が呼び出す）は **alias 昇順へソートせず `all()` の順（ID 文字列昇順）のまま返却**している。
- そのため、テスト絵文字の名前を `00_fugutest` にしても `EMOJI_ID = "123456789012345678"` が既存 51 件の Discord Snowflake ID（例: `"10..."` / `"11..."` / `"120..."` 等）より文字列順で後ろに配置され、1 ページ目（先頭 15 件）に含まれなかった。
- **推奨対応**: `/emoji list` の視認性・一貫性の観点でも `EmojiCatalog.search("", ...)`（または `EmojiCommand.sendList`）を `alias` 昇順（大文字小文字無視＋ID タイブレーク）でソートするか、意図的に ID 昇順仕様とする場合はシナリオ側の `EMOJI_ID`／検証ページを仕様に合わせること。

---

## Round 4 再検証結果

- **実施日時**: 2026-12-06 12:03–12:13 (JST)
- **使用スロット / リース**: `slot-1`（`C:\Users\12100f\Desktop\26.2`、`127.0.0.1:1123` / RCON `25575`）
  - Run 1: `lease-c99be624dcb7`（`finally` にて解放 `exit=0`）
  - Run 2〜Reg 3: `lease-28f32d97a019`（`finally` にて解放 `exit=0`、`12:13:52 JST` の `fugu-coord.ps1 status` にて `slot-1: 空き (FREE)` 確認済み）
- **配置 JAR**: `FuguDiscordHub-0.1.0-S4.jar` → `C:\Users\12100f\Desktop\26.2\plugins\FuguDiscordHub.jar`
  - サイズ: `14,692,655` bytes / 更新日時: `2026-12-06 12:02:10`
  - SHA-256: `AB39E80D86E957A25439458DD69967F15EC6230E9C869F166A335F3D530E0EA7`（ソース・配置後ともに照合一致）
- **Round 4 最終判定**: **PASS（B-168 Wave 1 全 5 シナリオ・全 28/28 ステップ PASS、`b168-discord-chat-wave1` 2 回連続 6/6 PASS、`FuguDiscordHub` 起因エラー全 5 Run すべて 0 件、`*.tmp` 残留 0 件）**
  - ※ `live-test.ps1` の終了コードは全 5 Run とも `1`（`pass=false`, `fuguOrViaErrorCount=6`）だが、内訳はすべて `slot-1` 既存の他 3 プラグイン（`FuguPotions` / `FuguMediaBridge` / `FuguJukebox`）の `ClassNotFoundException: dev.fugu.api.hub.HubPanelProvider` 由来であり、**`FuguDiscordHub` 起因のエラー・例外は 0 件**であることを各証跡 JSON および `latest.log` で全件確認済み。

### R4-1. ライブテスト全 5 シナリオ結果表

| 順 | 区分 | シナリオ | ステップ結果 | `live-test` 終了コード | 所要時間（本体 / 全体） | `viaJarsRemoved` | `properties` / `ops` 復元 | `fuguOrViaErrorCount` 内訳 | 証跡パス |
|---:|---|---|---|---:|---:|---|---|---|---|
| 1 | **Run 1** | `b168-discord-chat-wave1` | **6/6 PASS** | `1`（※他プラグイン由来） | `24.9s` / `43.2s` | `true`（残留 `0`） | `true` / `true` | `6`（**Hub=`0`**, 他 3 種=`6`） | `distribution\spikes\evidence\live-test\20261206-120820-custom-p18464-b168-discord-chat-wave1.json` |
| 2 | **Run 2** | `b168-discord-chat-wave1` | **6/6 PASS（2 連続）** | `1`（※他プラグイン由来） | `25.4s` / `43.1s` | `true`（残留 `0`） | `true` / `true` | `6`（**Hub=`0`**, 他 3 種=`6`） | `distribution\spikes\evidence\live-test\20261206-121023-custom-p39600-b168-discord-chat-wave1.json` |
| 3 | **Reg 1** | `discord-emoji` | **6/6 PASS** | `1`（※他プラグイン由来） | `2.8s` / `19.8s` | `true`（残留 `0`） | `true` / `true` | `6`（**Hub=`0`**, 他 3 種=`6`） | `distribution\spikes\evidence\live-test\20261206-121106-custom-p8808-discord-emoji.json` |
| 4 | **Reg 2** | `chat-summary` | **5/5 PASS** | `1`（※他プラグイン由来） | `27.9s` / `46.0s` | `true`（残留 `0`） | `true` / `true` | `6`（**Hub=`0`**, 他 3 種=`6`） | `distribution\spikes\evidence\live-test\20261206-121125-custom-p15216-chat-summary.json` |
| 5 | **Reg 3** | `chat-summary-sources` | **5/5 PASS** | `1`（※他プラグイン由来） | `62.1s` / `85.9s` | `true`（残留 `0`） | `true` / `true` | `6`（**Hub=`0`**, 他 3 種=`6`） | `distribution\spikes\evidence\live-test\20261206-121211-custom-p7220-chat-summary-sources.json` |

### R4-2. シナリオ別ステップ確認ハイライト
- **`b168-discord-chat-wave1`（Run 1 / Run 2 共通・全 6 ステップ 2 回連続 PASS）**:
  1. `参加`: `both joined`（Run 1: `1,816 ms` / Run 2: `2,077 ms`）
  2. `D-068 と本文非破壊`: `fugubot1: こんにちは :x: (raw=こんにちは :x:)`（Run 1: `16 ms` / Run 2: `16 ms`）
  3. `Discord注入と絵文字(:x:とカスタム)`: `EmojiBot: :blobcat: ❌ hello`＋wire JSON `fugu_emoji:123456789012345678:blobcat`（Run 1: `107 ms` / Run 2: `120 ms`）
  4. `チャット通知音トグルと永続化`: `off->on ok prefsBytes=39`（Run 1: `11,232 ms` / Run 2: `11,449 ms`）
  5. `サーバー絵文字カタログ注入と /emoji search・list`: `search=:00_fugutest:` / `header=サーバー絵文字一覧 (1/4ページ・全52件)` / `list=:00_fugutest: ...` 1 ページ目先頭整列確認（Run 1: `11,123 ms` / Run 2: `11,112 ms`）
  6. `catchup と非同期 chat-log`: Run 1 `chatLogBytes=381` / Run 2 `chatLogBytes=473`（Run 1: `103 ms` / Run 2: `108 ms`）
- **`discord-emoji`（Reg 1・6/6 PASS）**: カスタム絵文字 `:blobcat:`、フォント外絵文字 `:grinning:`、BMP 記号 `❤`、`@everyone`、ゲーム内 `:smile: こんにちは` 全件 PASS（Discord クライアント不在の既存明示 SKIP 2 件のみ）。
- **`chat-summary`（Reg 2・5/5 PASS）**: 閾値設定・不在中 2 発言・復帰まとめ・`/matome` 10 分クールダウン全件 PASS。
- **`chat-summary-sources`（Reg 3・5/5 PASS）**: 9 件非発火・10 件自動要約発火・Kimi 実要約生成（`inputChars=328 outputChars=38 latencyMs=5193`）・`/matome` 間隔制御全件 PASS。

### R4-3. データファイル＆`latest.log` 最終監査
- **データファイル（`C:\Users\12100f\Desktop\26.2\plugins\FuguDiscordHub\`）**:
  - `chatsound-prefs.tsv`: 存在あり、`39 bytes` / `1 行`
  - `chat-log.tsv`: 存在あり、`1,680 bytes` / `35 行`
  - `*.tmp` 残留ファイル: **0 件**
- **環境復元（全 5 Run 共通）**:
  - `server.properties` SHA-256 前後一致（`37d8e623a1d888635b722ff7b215c19cb65ea8c7fe3dd2fabce321a4565a674f`）
  - `ops.json` SHA-256 前後一致（`b61550b259a04721955078ef551c50e05c3e029b7e7b617465c81c71796f287a`）
  - `plugins\Via*.jar` 残留: **0 件**
- **`logs\latest.log`（最終 Run 終了時 `573 行`、および全 5 Run 毎の個別監査）**:
  - **`FuguDiscordHub` / `dev.fugu.discord.hub` 起因の ERROR / Exception**: **全 5 Run すべて `0 件`**
  - 起動・DiscordSRV 接続（`AccountLinkManager` / `SummaryVoiceFeed$Listener` / `DiscordSrvEmojiBridge$Listener`）・`emoji catalog count=51`・Kimi 要約・シャットダウン購読解除すべて正常。
  - 各 Run 共通の `fuguOrViaErrorCount=6`（`newErrorCount=7`）は、`slot-1` 既存の他 3 プラグイン（`FuguPotions` / `FuguMediaBridge` / `FuguJukebox`）の `ClassNotFoundException: dev.fugu.api.hub.HubPanelProvider`（計 6 行）＋`FuguProposalBridge` 既知検証用 dev secret 通知（1 行、`fuguOrVia=false`）のみ。

# B-243c-4（外部 Paper 26.2 プラグイン：管理・チャット5本）検証記録（2026-12-20）

- **状態**: `CLOSED PASS`（2026-12-20 ユーザー全11項目実装・設定単体テスト・ピン/静的検証・`slot-2` ライブ2連続PASS・独立パトロール4体 `P0=0 / P1=0` 完了）
- **計画書**: [B-243C-4-EXTERNAL-ADMIN-CHAT-PLUGINS](../batches/B-243C-4-EXTERNAL-ADMIN-CHAT-PLUGINS.md)（親計画: [B-243C-EXTERNAL-PAPER-PLUGINS](../batches/B-243C-EXTERNAL-PAPER-PLUGINS.md)、スコープ正本: [2026-12-13-B-243-selected-scope-and-links](./2026-12-13-B-243-selected-scope-and-links.md)）
- **作業ブランチ / worktree**: `feat/b243c-4-admin-chat` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243c-4-admin-chat`（起点 `main` `08ee7d90`）
- **対象 split ID**: `B-243c-4`（5 JAR: `InteractiveChat 2026.1.3`, `InteractiveChatDiscordSrvAddon 2026.1.3`, `Maintenance 5.1.1`, `MiniMOTD 2.2.5`, `Plan 5.9+build.3945` ＋ `InteractiveChat` 必須 PacketEvents ブリッジ `InteractiveChat-PacketEvents 1.3.2`）

---

## 1. 実装・配備物一覧

### 1.1 ピン留め対象5 JAR ＋ PacketEvents プロトコルブリッジ

| # | 区分 | pluginName | バージョン | ファイル | サイズ | SHA-256 | 配置先 |
|---:|---|---|---|---|---:|---|---|
| 1 | `split=B-243c-4` | `InteractiveChat` | `2026.1.3` | `InteractiveChat-2026.1.3.0.jar` | 2,940,398 | `8a159a6546016b841cf8824da60b0f6857210878a142620f70cfba542f9c0f38` | `distribution/artifacts/b243c/` |
| 2 | `split=B-243c-4` | `InteractiveChatDiscordSrvAddon` | `2026.1.3` | `InteractiveChatDiscordSrvAddon-2026.1.3.0.jar` | 12,188,695 | `d0772ab64626c203363f9e59641dc6643a99c62f4b87e3c3ec0ef8ef44924c2a` | `distribution/artifacts/b243c/` |
| 3 | `split=B-243c-4` | `Maintenance` | `5.1.1` | `Maintenance-Paper-5.1.1.jar` | 1,750,823 | `56dd1df8ac6b807c07941d74e9d38a62d8cf844a62a0dc234e4cf676fa088705` | `distribution/artifacts/b243c/` |
| 4 | `split=B-243c-4` | `MiniMOTD` | `2.2.5` | `minimotd-paper-2.2.5.jar` | 1,039,587 | `a1f5bff3abf4c9c907b670939ba265bd20069e838823c976b7934f973b219ae9` | `distribution/artifacts/b243c/` |
| 5 | `split=B-243c-4` | `Plan` | `5.9+build.3945` | `Plan-5.9-dev-build-3945.jar` | 20,765,019 | `326298a86cb1b945963be774b76e835398c3737c6bb0cc372dc8fc1a93c5328d` | `distribution/artifacts/b243c/` |
| S1 | `runtimeSupportArtifacts` | `InteractiveChat-PacketEvents` | `1.3.2` | `InteractiveChat-PacketEvents-1.3.2.jar` | 76,271 | `ae320b1acca23888fdf40025e9312121facc5372ef95ae02ae182dcc9dfc0713` | `distribution/artifacts/b243c/b243c-4-bridge/`（Modrinth 公式 `ZCj3UtlF` / `6enmQZBN`） |

> **技術注記（`InteractiveChat-PacketEvents 1.3.2` 同伴理由）**: B-243 選定方針（`ProtocolLib` 見送り・`PacketEvents` 統一）の下、`InteractiveChat 2026.1.3.0` は `InteractiveChat.onEnable()`（`InteractiveChat.java:466`）で `ProtocolPlatform` プロバイダ不在時に `IllegalStateException: No protocol provider was found!` を投げて無効化される。他 Split と共有する `b243c-external-plugins.json` の `artifacts` 31件不変条件および `distribution/artifacts/b243c/` 直下フラット走査を一切壊さないよう、サブディレクトリ `b243c-4-bridge/` に LOOHP 公式 Modrinth Paper 26.2 対応モジュール `InteractiveChat-PacketEvents-1.3.2.jar` を配置して `runtimeSupportArtifacts` にピン留めし、`InteractiveChat` 選択時に `packetevents-spigot-2.15.1.jar`（未導入時のみフォールバック）と共にステージ・検証・完全復元するよう統合した。

### 1.2 実運用準拠設定シード・別置き実運用シード・手順書・ベータ配備連携

すべてユーザー確定の全11項目（2026-12-20 一括ヒアリング合意値）に基づき、UTF-8 BOMなし・スペースインデントで整備した。

| # | ファイル | 合意仕様の主要確定値 |
|---:|---|---|
| 1 | `distribution/configs/b243c/InteractiveChat/config.yml` | `Language: ja_jp`, `Updater: false`, `UniversalCooldown: 3`, `MaxPlaceholders: 3`、`[item]`/`[i]`（5秒・空手不可）, `[inv]`/`[inventory]`（30秒）, `[ender]`/`[e]`（30秒）, `CustomPlaceholders.'1'` `[pos]` のみ有効（10秒・`&e[座標: &f%fugucoords_world% &b%fugucoords_line%&e]`・既定6種全削除）, `Commands` `[{Command}]`（`SUGGEST_COMMAND`）。外部未導入 PAPI を排除し `%fugutab_name%` 統一。`@` メンション ON（CD 10秒・`@here`/`@everyone` 無効・`BLOCK_NOTE_BLOCK_BELL`・画面演出全 OFF・`&e` 強調のみ）。`UsePaperModernChatEvent: false`、`UsePlayerNameInteraction: false`、`TranslateAltColorCode: ""`、`AllowRGBTags: false`、`AllowFontTags: false` |
| 2 | `distribution/configs/b243c/InteractiveChatDiscordSrvAddon/config.yml` | `Language: ja_jp`, `Updater: false`、`/playerlist`・`/item`・`/inv`・`/ender` のみ ON（対象指定3種すべて `AllowAsOthers: false` 本人限定）、`/playerinfo`・`/resourcepack` OFF、`PlayerFormat: "%fugutab_name%"`。`DiscordAttachments.Convert: false` / `ShowImageUsingMaps: false`（`FuguMediaBridge`＋Companion 一本化）、`DeathMessage.*: false`、`Advancements.*: false`、`DiscordMention` ベル音のみ・画面演出全 OFF |
| 3 | `distribution/configs/b243c/Maintenance/config.yml` | `language: ja`, **`maintenance-enabled: false`**（初期値・検証契約厳守）, `active-reason: "定期点検・アップデート作業中"`, 3段ウォームゴールド日本語 `kickmessage`（`%REASON%`）, 通常＆`%TIMER%` 終了タイマー2行 MOTD, 16色右上 `<red>メンテ中` / `<red>残り <yellow>%TIMER%` ＆日本語ホバー, `timer-broadcast-for-seconds: [600, 300, 180, 60, 30, 10, 5, 4, 3, 2, 1]`, `send-join-notification: true`, `update-checks: false` |
| 4 | `distribution/configs/b243c/Maintenance/language-ja.yml` | `language-version: 5`、上流同梱版の `<greenINDEX%` タグ破損修正および英語残存メッセージをすべて自然な日本語へ統一 |
| 5 | `distribution/configs/b243c/MiniMOTD/main.conf` | `motd-enabled=true`, `icon-enabled=true`、1行目ウォームゴールド（`#E0A838`）＋パーチメント（`#ECE4D0`）ブランド固定＋2行目3パターンランダム、`max-players-enabled=false`（JAR既定 `69` を無効化し実上限 `20` 表示）、偽装人数 OFF、ホバー ON。`Maintenance(HIGHEST)` > `MiniMOTD(NORMAL)` 優先順を `javap` 実測確認 |
| 6 | `distribution/configs/b243c/MiniMOTD/plugin_settings.conf` | `update-checker=false`, `virtual-host-test-mode=false` |
| 7 | `distribution/configs/b243c/Plan/config.yml` | 検証スロット用：`ServerName: "Fugu 26.2"`, `Locale: JA`, `Check_for_updates: false`, `Geolocations: false`, `Accept_GeoLite2_EULA: false`, `Join_addresses.Enabled: false`, `AFK: 3 MINUTES`, 時系列 `90 DAYS` / 非アクティブ `365 DAYS` / Ping `14 DAYS` / ログ `7d` / アクセスログ `14d`, `Internal_IP: 127.0.0.1`, `Port: 8804`, `IP_whitelist` ループバック限定, **`Disable_Webserver: true`** |
| 8 | `distribution/configs/admin-chat-seeds/Plan/config.yml` | 実運用 / β配備用：上記 `b243c/Plan/config.yml` と単一1行差分のみ **`Disable_Webserver: false`**（`127.0.0.1:8804` ループバックバインド＋IP ホワイトリストで外部非公開のままローカル Web ダッシュボード有効） |
| 9 | `distribution/configs/admin-chat-seeds/InteractiveChat-PacketEvents/config.yml` | `Debug: false` |
| 10 | `distribution/configs/admin-chat-seeds/README.md` | シード二層構成一覧・自動/手動配備手順・`FuguDiscordHub`/`FuguMediaBridge` 5経路競合防止・`Maintenance` と `FuguCore` 二段分担・`Plan` ローカル Web 閲覧手順 |
| 11 | `distribution/scripts/stage-beta-26.2.ps1` | 純 ASCII・PS 5.1 準拠で任意スイッチ **`[switch]$IncludeB243c4`**（既定 OFF）を追加。指定時に5 JAR＋`InteractiveChat-PacketEvents-1.3.2.jar`（＋未導入時 `packetevents-spigot-2.15.1.jar`）を size/SHA-256/SHA-512 検証の上で配備し、4プラグインは `configs/b243c/` から、`Plan` と `InteractiveChat-PacketEvents` は `configs/admin-chat-seeds/` からシード配備 |
| 12 | `distribution/scripts/test-b243c4-admin-chat-configs.ps1` | 構文/ASCII/BOM検査・全設定キー＆日本語文面アサート・JDK 25 上での `MiniMOTD` `ConfigLoader` 実パース検証・`Plan` 2シード単一行差分検証・`-Split B-243c-4` ダミースロット stage→verify→restore 往復自己テスト |

---

## 2. 単体テスト・ピン検証・静的検証結果

1. **B-243c-4 設定・配備単体テスト**:
   - コマンド: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\test-b243c4-admin-chat-configs.ps1`
   - 結果: **`passed=168 failed=0 overallOk=True`**（`MiniMOTD` 実 `ConfigLoader` ロード `motds.size=3, maxPlayersEnabled=false, updateChecker=false`、`Plan` 2シード単一行差分、ダミースロット 5 JAR＋サポート2 JAR＋7シード stage→verify→restore 完全復元を含む全項目 PASS）。
2. **B-243c 共通基盤自己テスト回帰**:
   - コマンド: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\test-b243c-external-plugins.ps1`
   - 結果: **`passed=68 failed=0 overallOk=True`**（68/68 PASS）。
3. **ピン検証・静的検証**:
   - `pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-4` および `-VerifyOnly`（全体）: **PASS**（主要5/31 JAR＋`runtimeSupportArtifacts` 1 JAR の size / SHA-512 / SHA-256 完全一致）。
   - `verify-b243c-external-plugins-static.ps1 -Split B-243c-4 -BaselinePluginsDir "$env:LOCALAPPDATA\fugu-verify\slot-2\plugins"`: **PASS**（`ok=true`, `pinned=5`, `supportCount=2`, `failures=0`, `missingHardDepends=0`, `unknownHardDepends=0`, `commandCollisions=0`）。

---

## 3. `slot-2` ライブ検証（2回連続 PASS・実運用設定適用）

### 3.1 試行履歴

| 試行 | 時刻（JST） | リースID | 結果 | 原因と処置 |
|---|---|---|---|---|
| attempt 1 | 09:30:35〜09:42:01 | `lease-f70b740a8607` | FAIL（run-1） | ① `ProtocolLib` 不在下で `InteractiveChat` に `InteractiveChat-PacketEvents` ブリッジが未同伴だったため `No protocol provider was found!` で無効化（Addon も連鎖無効化）。② `Plan` の `BukkitCommand.onCommand` が全サブコマンドを `UnscheduledTask.runTaskAsynchronously()` で非同期実行するため同期 RCON `plan` 応答が空文字となった（`javap` 実測）。スロット復元・リース解放正常完了後、§1.1 の公式 `InteractiveChat-PacketEvents 1.3.2` ブリッジ同伴と OP ボット `/plan info` ＋ 2ボット `[pos]` 実チャット展開プローブを追加 |
| **attempt 2（最終）** | **09:55:02〜10:00:01** | **`lease-6d5cf43695de`** | **PASS（2/2 連続）** | **`overallOk=true` / `pinOk=true` / `staticOk=true` / `stageOk=true` / `runs=2/2` / `allRunsPass=true` / `cleanupOk=true` / `releaseOk=true` / `errors=[]`**。証跡: `docs/audits/2026-12-20-b243c-4-evidence/` |

### 3.2 最終実行（attempt 2）の詳細実測値

- **ステージ内容**: 主要外部 JAR **5本** ＋ ランタイムサポート JAR **2本**（`InteractiveChat-PacketEvents-1.3.2.jar`, `packetevents-spigot-2.15.1.jar`）＋ 設定シード **8ファイル**（`InteractiveChat/config.yml`, `InteractiveChatDiscordSrvAddon/config.yml`, `Maintenance/config.yml`, `Maintenance/language-ja.yml`, `MiniMOTD/main.conf`, `MiniMOTD/plugin_settings.conf`, `Plan/config.yml`, `InteractiveChat-PacketEvents/config.yml`）。変更前 `slot-2\plugins` バックアップ **516ファイル**。
- **Live Run 1/2**（`20261220-095736-custom-p56068-b243c-external-plugins.json`、`durationMs=18648`、`pass=true`）:
  - 11/11 ステップ PASS：
    1. RCON `plugins` で **56プラグイン（Paper 3 + Bukkit 53）** 中に B-243c-4 5本＋`InteractiveChat-PacketEvents`＋`packetevents`＋Fugu代表7本すべて有効確認
    2. `fugubot1` / `fugubot2` 2ボット参加確認
    3. ボット間通常チャット往復成功（`FuguDiscordHub` チャット経路非破壊）
    4. `fugubot1` OP付与＆`/fugu balance` 経済照会応答（`[Fugu] 残高: 761194.67 fugu_coin`）
    5. `/beds list` 応答確認
    6. OP ボット `fugubot1` `/plan info` 日本語ステータス受信確認（`Plan Minecraft Server Analytics` / `バージョン: 5.9 build 3945` / `アクティブデータベース: SQLite (OPEN)` / `利用可能なアップデート: いいえ`）
    7. `fugubot1` から `[pos]` 送信 → `fugubot2` で **`[座標: Overworld 10001 150 10001]`**（`%fugucoords_world%`＋`%fugucoords_line%` 実展開）を受信確認
    8. RCON 外部プローブ：`papi version`（`2.12.2`）、`interactivechat`（`2026.1.3.0`）、`maintenance status`（`[メンテナンス] メンテナンスモードは現在無効です。`）すべて応答確認
    9. `127.0.0.1:8804` 非待受監視：`pollCount=277`、**`observedOpen=false`**、`preExistingOpen=false`
    10. `Maintenance` 検証中設定：ステージ先 `plugins/Maintenance/config.yml` の **`maintenance-enabled: false`** 維持確認
    11. 起動・稼働ログ検査：`loadFail=0`, `externalMentions=0`, **`fuguOrViaErrorCount=0`**（`newErrorCount=1` は既知の検証環境専用 `[FuguProposalBridge] ... DEVELOPMENT shared secret` 警告のみ）
- **Live Run 2/2**（`20261220-095853-custom-p31560-b243c-external-plugins.json`、`durationMs=18187`、`pass=true`）:
  - 同一ステージ環境のまま連続2回目も 11/11 ステップ全項目 PASS（`8804` `pollCount=211` `observedOpen=false`、`[pos]` → `[座標: Overworld 10001 150 10001]`、`/plan info` SQLite OPEN、`maintenance status` 日本語無効応答、`loadFail=0`、**`fuguOrViaErrorCount=0`**）。
- **スロット SHA-256 完全復元＆リース解放**（`slot-restore-verify.json` / `coord-release.log` / `verification-summary.json`）:
  - `restore.ok=true`、`fileCount=516`、`filesVerified=516`、`extraFiles=0`、`externalLedger`（`existed=true`, `restored=true`, `verified=true`：SHA-256 完全一致復元）、`server.properties`・`ops.json`・`FuguCore/config.yml` すべて実行前後 SHA-256 完全一致、`lease-6d5cf43695de` 解放済み（`releaseOk=true`）。

---

## 4. 保護境界・未検証事項の明記

- **保護対象未接触**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`slot-1`（`Desktop\26.2`）、`Desktop\26.2 beta` 実フォルダ、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/manifests/platform-s0-s3.json`、共有 `distribution/configs/b243c/README.md`、本番プレイヤーデータ、`secrets/`、`ai-worker/`、`.env` の秘密値は一切未接触・非出力。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。
- **ボット・保護対象 OP 名機械スキャン**: ライブ検証で使用したボットは `fugubot1`・`fugubot2` のみ。証跡ディレクトリ `docs/audits/2026-12-20-b243c-4-evidence` 配下全ファイルを保護対象 OP 名 5 名で機械スキャンした結果、テスト操作としての使用は **0件**。`slot-2` 既存 Jobs DB 由来の起動時 `Duplicate in database` 通知行として保護対象 OP 名 1 名が `run-1`・`run-2` の `paper.log` に各1件・計2件のみ出現している（共通基盤・B-243c-1 と同一の既存 DB 由来ログであり、証跡保全のため未改変。他4名は0件）。
- **未検証・対象外（正直な境界）**:
  1. 実クライアント（FuguCompanion 導入 GUI）でのサーバー一覧 MOTD 配色・右上ホバー・チャット `[item]`/`[inv]`/`[ender]` クリック展開 GUI の人間最終目視確認。
  2. 本番または実 Discord Bot トークン接続下での Discord チャンネル上スラッシュコマンド（`/playerlist`, `/item`, `/inv`, `/ender`）画像カード描画および Discord↔MC メンション双方向実チャンネル確認（`slot-2` は検証用の無効トークン環境のためプラグイン有効化・設定読込・MC側チャット非干渉までを実測）。
  3. `-IncludeB243c4` または `admin-chat-seeds/Plan/config.yml` 適用環境におけるブラウザからの `http://127.0.0.1:8804` Plan ローカル Web UI 画面目視確認。
  4. 他4分割（`B-243c-1`〜`3`, `5`）との31本同時ステージ検証および本番サーバー配備（`B-092` ゲート待ち）。

---

## 5. 独立パトロール（4体並列・異種混成・Read-Only）

| パトロール | モデル | セッションID | 担当範囲 | 判定 | 指摘内訳・処置 |
|---|---|---|---|---|---|
| **A** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6f081ad6ffeGVv52I0KidQGv4` | 全11項目設定値・日本語文面・PAPI・`FuguDiscordHub`/`FuguMediaBridge` 競合防止・`admin-chat-seeds` | **PASS** | `P0=0 / P1=0 / P2=1` — P2: 計画書 §3.1 の `/playerlist` に関する `AllowAsOthers` 表記明確化（スキーマ上 `ShareItem`/`ShareInventory`/`ShareEnderChest` の3種のみが対象指定キーを持つ） → 計画書 §3.1 と本記録 §1.2 に反映済み |
| **B** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6f081ad1ffer0HR88UjpEpb1e` | `stage-beta-26.2.ps1 -IncludeB243c4`（純ASCII・ハッシュ検証・非指定時無影響）＆ B-243c 共通スクリプト拡張・単体テスト | **PASS** | `P0=0 / P1=0 / P2=0` — 指摘なし |
| **C** | `opencode-go/muse-ember-1.1 (max)` | `ses_d6f081acbffet9607Yif2argq0` | `slot-2` ライブ2連続PASS証跡・`8804` 非待受・`maintenance-enabled: false`・516/516 SHA-256復元・リース解放 | **PASS** | `P0=0 / P1=0 / P2=3` — P2: 将来ハードニング余地（シナリオ内の `InteractiveChat-PacketEvents` 明示必須検査追加余地等；実ログ・実JSONで2ランともロード・動作・完全復元確認済みのため非阻害として記録） |
| **D** | `opencode-go/subq-savant-1.4-free (max)` | `ses_d6f081acaffe222D2Pc17Yq7Wi` | 異種モデル敵対的横断監査（保護境界・秘密値/OP名露出・ループバックバインド・他Split非干渉） | **PASS** | `P0=0 / P1=0 / P2=1` — P2: `slot-2` 既存 DB 由来 `paper.log` 起動行の既存ユーザー名1件言及 → §4 に機械スキャン結果と既存 DB 由来・未改変理由を明記 |

- **最終判定**: **全4体 PASS（P0=0 / P1=0）**。

# B-189 独立実クライアント検証 & マルチモーダル視覚 QA レポート

- **実施日時**: 2026-12-06 17:16〜17:21 JST
- **担当**: B-189 独立実クライアント検証者 & マルチモーダル視覚 QA 監査（Java/Python ソースコード無変更）
- **対象 Worktree**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\b168-discord-chat-emoji`（`feat/b189-discord-emoji-guild-pin`）
- **対象範囲**: `emoji-guild-id` による「ゲーム鯖」絵文字 71 件ピン留め実機検証 ＋ かんたラボ掲載用プレイヤー向けショーケース画像 6 枚の再撮影・独立視覚 QA
- **最終判定**: **PASS**（実クライアント `discord-emoji-showcase` 2 回連続 7/7 PASS ＋ ゲーム鯖 71 件限定 / さくらんぼ組 0 件確認 ＋ 生 Guild ID / BotToken リーク 0 件 ＋ 独立視覚 QA 6/6 PASS `P0:0 / P1:0 / P2:2` ＋ 全資源解放確認済み）

> [!NOTE]
> 自動化クライアント OpenGL 検証・ログ監査・独立マルチモーダル視覚 QA はすべて証拠付きで **PASS** しました。更新済みショーケース画像 6 枚は [docs/audits/2026-12-06-B-168-kanta-lab-shots/](2026-12-06-B-168-kanta-lab-shots/) へ上書き格納済みです。実クライアントの手触り・最終目視合格はユーザー確認担当です。

---

## 1. 使用スロット・リソース管理・安全確認

| 項目 | 値 |
|---|---|
| 確保リース ID | `lease-21d21b090aa2`（owner: `ses-b189-discord-emoji-guild-pin`） |
| 確保資源 | `verify-server`, `gui-client`, `media-gw` |
| 使用検証スロット | `slot-2`（`C:\Users\12100f\AppData\Local\fugu-verify\slot-2`、本番コピー `26.2 - コピー` 非接触） |
| ポート | Paper `127.0.0.1:1124` / RCON `25576` / MediaGateway `127.0.0.1:8787` |
| 既存プラグイン退避先 | `C:\Users\12100f\AppData\Local\Temp\opencode\b189-plugin-backup-20261206-171621\`（`FuguDiscordHub.jar`, `FuguMediaBridge.jar`） |
| 検証スロット配置状態 | B-189 新 JAR（`FuguDiscordHub.jar`, `FuguMediaBridge.jar`）および `emoji-guild-id` 設定を `slot-2` に維持済み（ユーザー方針 2-b 準拠） |
| ゲーム鯖 Guild ID 解決 | PowerShell メモリ内のみで Discord API `users/@me/guilds`（所属 3 サーバー）から `name=ゲーム鯖` / 末尾 `****5369`（19 桁）を一意解決し、検証スロット `plugins/FuguDiscordHub/config.yml` へ反映（生 ID・BotToken・`media-gateway.secret` は一切非出力） |
| MediaGateway 起動構成 | JDK 25 / 作業ディレクトリ `%TEMP%\opencode\b189-gw-run-20261206-171621` / `--production --port 8787 --deployment-id 19c1e5a24eb5dfcdf859133a0448e41ed69d0a1166086a2db63d740eb0270e92 --secret-file <slot-2 secret>` |
| 終了時クリーンアップ | MediaGateway（PID `16876`）停止完了（`gatewayHasExited=true`、ポート `8787` リスナー `0`） / Paper ポート `1124` リスナー `0` / `fugu-coord.ps1 release -LeaseId lease-21d21b090aa2` 完了（`exit=0`） |
| 解放後 `fugu-coord.ps1 status` | 17:18:37 JST 時点で `ses-b189-discord-emoji-guild-pin` 保有リース `0` 件、`media-gw` は `FREE`（`slot-2` は解放直後に他セッション `ses-b183-vanilla-textures` が正常取得済み） |

- **セキュリティ・保護対象確認**: 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）、メインリポジトリ（`C:\Users\12100f\Desktop\じさく`）、`distribution/client-installer/pins.json`、人間の OP 名 5 名には一切接触していません（ボット `fugubot1` のみ使用）。
- **補足（初回試行）**: 初回実行（`lease-377fcab9e45e` / `slot-1`）で Run 1 PASS 後に MediaGateway 標準出力ログの共有読み取りロック（`IOException`）で中断したため、`finally` で MediaGateway 停止（`port 8787=0`）および `lease-377fcab9e45e` 解放を確認後、`FileShare.ReadWrite` 対応を加えて 2 回連続実行を再取得・完走させました。

---

## 2. ビルド成果物・配置 JAR SHA-256 照合

ビルド出力ベース: `C:\Users\12100f\AppData\Local\Temp\fugu-build\b168-discord-chat-emoji-d94f1d32`

| 成果物 | SHA-256 | 照合結果 | 配置先 / 用途 |
|---|---|---|---|
| `fugu-discord-hub\libs\FuguDiscordHub-0.1.0-S4.jar` | `B33601AE05BF1D4FB64553406F60D82A70A6C5578902F7691BF81AC6F96A29BF` | **期待値・配置後とも一致** | `slot-2\plugins\FuguDiscordHub.jar` |
| `fugu-media-bridge\libs\FuguMediaBridge-0.1.0-S9.jar` | `587FE5591C58ED406F5A027CA052D13B9CBA2ADB0CB0EAE30A79D239E06368BB` | **配置後一致** | `slot-2\plugins\FuguMediaBridge.jar` |
| `fugu-media-gateway\libs\FuguMediaGateway-0.1.0-S9.jar` | `FED5B6B03AFBE0B5DEB2D753877D9E388428DA0E7CB934926885DC5495A63371` | **確認済み** | `127.0.0.1:8787` にて直接起動 |

---

## 3. MediaGateway `/health` 確認

| 計測時点 | HTTP | `ok` | `emojis` | 補足 |
|---|---:|---|---:|---|
| 起動直後（初期） | 200 | `true` | `0` | `service=MediaGateway`, `assetTtlSec=3600`, `assets=0`, `liveBytes=0` |
| Run 1 完了後 | 200 | `true` | **`71`** | ゲーム鯖絵文字 71 件のみ同期 |
| Run 2 完了後 | 200 | `true` | **`71`** | 2 回目も 71 件で安定維持 |

---

## 4. 実クライアント OpenGL 検証結果（`discord-emoji-showcase` 2 回連続）

実行コマンド: `distribution\scripts\real-client-test.ps1 -Scenario discord-emoji-showcase -Target C:\Users\12100f\AppData\Local\fugu-verify\slot-2 -NoCoord -TimeoutSec 240`

### 4.1 Run 1 / Run 2 テレメトリ比較

| 項目 | Run 1 | Run 2 | 基準 |
|---|---|---|---|
| 証拠ディレクトリ | `distribution\spikes\evidence\real-client\20261206-171624-custom-p26984-discord-emoji-showcase` | `distribution\spikes\evidence\real-client\20261206-171716-custom-p26984-discord-emoji-showcase` | — |
| 終了コード / 総合判定 | `0` / **PASS** | `0` / **PASS** | `exit == 0` / PASS |
| 所要時間 (`elapsedMs`) | `12451 ms` | `11861 ms` | — |
| `catalogCount` / `usableCount` | **`71` / `71`** | **`71` / `71`** | `71`（ゲーム鯖のみ） |
| `hasZyagaimo`（さくらんぼ組混入） | **`false`** | **`false`** | `false`（混入 0 件） |
| `pickerReadyCount` | **`24 / 24`** | **`24 / 24`** | `24 / 24` READY |
| `autocompleteMatches` | `6` | `6` | `> 0` |
| `renderedEmojiCount` | `3` | `3` | `3` |
| `fuguErrors` (client) | **`0`** | **`0`** | `0` |
| `serverErrorCount` / `serverFuguErrorCount` | **`0` / `0`** | **`0` / `0`** | `0` / `0` |
| `restoreOk` (`properties` / `ops` SHA-256) | **`true`** (`True` / `True`) | **`true`** (`True` / `True`) | `true` |
| スクリーンショット枚数 | `6 / 6` | `6 / 6` | `6` |

### 4.2 全ステップ詳細（7/7 PASS × 2 回連続）

| # | ステップ名 | Run 1 | Run 2 | 詳細 |
|---:|---|---|---|---| 
| 1 | `catalog_sync` | **PASS** (`6701 ms`) | **PASS** (`6660 ms`) | `catalog=71 usable=71 static=image_rust anim=image_VALORANT` |
| 2 | `showcase_emoji_picker_stone_ui` | **PASS** (`1196 ms`) | **PASS** (`653 ms`) | `ready=24/24` |
| 3 | `showcase_shortcode_autocomplete` | **PASS** (`363 ms`) | **PASS** (`354 ms`) | `matches=6` |
| 4 | `showcase_chat_inline_japanese_emojis` | **PASS** (`1135 ms`) | **PASS** (`1144 ms`) | `primary=:Minecrafticon: secondary=:image_VALORANT: third=:apexicon: rendered=3` |
| 5 | `showcase_chat_inline_hover_tooltip` | **PASS** (`363 ms`) | **PASS** (`354 ms`) | `hoverAlias=:image_VALORANT:` |
| 6 | `showcase_emoji_list_command` | **PASS** (`1143 ms`) | **PASS** (`1147 ms`) | `command=/emoji list` |
| 7 | `showcase_emoji_search_and_chatsound` | **PASS** (`1147 ms`) | **PASS** (`1150 ms`) | `search=Minecraft chatsound=toggled` |

### 4.3 ログ監査・生 Guild ID / 秘密情報リーク検査

| 検査項目 | Run 1 | Run 2 | 判定 |
|---|---:|---:|---|
| `paper.stdout.log` 内 `emojiGuildPinned=true` | `1` 件 | `1` 件 | **PASS** |
| `paper.stdout.log` 内 `emoji catalog count=71` | `1` 件 | `1` 件 | **PASS** |
| `client.stdout.log` 内 `discord emoji catalog synced ... total=71 usable=71` | `1` 件 | `1` 件 | **PASS** |
| 生 Guild ID 出現数（`paper.stdout.log`） | **`0`** 件 | **`0`** 件 | **PASS** |
| 生 Guild ID 出現数（`client.stdout.log`） | **`0`** 件 | **`0`** 件 | **PASS** |
| 生 Guild ID 出現数（`summary.json` / `report.json` / `gateway.*.log`） | **`0`** 件 | **`0`** 件 | **PASS** |
| `BotToken` 出現数（全ログ・JSON 横断） | **`0`** 件 | **`0`** 件 | **PASS** |

代表的なログ抜粋（Run 2）:
- `[17:17:28 INFO]: [FuguDiscordHub] FuguDiscordHub enabled linkRequired=false graceSeconds=120 identityRevision=3 catchup=true emojiGuildPinned=true`
- `[17:17:31 INFO]: [FuguDiscordHub] emoji catalog count=71`
- `[17:17:56] [Render thread/INFO] (fugu-companion) discord emoji catalog synced version=b6228ab76395468f total=71 usable=71`

---

## 5. 更新済みショーケース PNG 一覧（Run 2 由来 6 枚のみ）

格納先: [docs/audits/2026-12-06-B-168-kanta-lab-shots/](2026-12-06-B-168-kanta-lab-shots/)（対象ディレクトリ内は下記 6 枚のみであることを確認済み）

| # | ファイル名 | 解像度 | サイズ (bytes) | SHA-256 |
|---:|---|---|---:|---|
| 1 | `01-emoji-picker-stone-ui.png` | `1280x720` | `504085` | `80EA1C145EEDF2BF4CC294705C69A0AFDC09B7FEAB954C3C26B26BEC706E4EAD` |
| 2 | `02-shortcode-autocomplete.png` | `1280x720` | `449670` | `2D82452CF36CBE5605A51B445C71307EAB9FEBC4A6B01BBFDDAE6FF5891640D2` |
| 3 | `03-chat-inline-japanese-emojis.png` | `1280x720` | `449709` | `5FCCEDFC8D8F0F418C7B25AD4D975102EE04E387B49B96424CB14BC230784711` |
| 4 | `04-chat-inline-hover-tooltip.png` | `1280x720` | `439808` | `131CEC7F7B00580B2CAF04A7A57F841AE07AFDF00CCC001255C6F517ADB3E378` |
| 5 | `05-emoji-list-command.png` | `1280x720` | `410385` | `F81DE776EA946454D0920D9C17FBF9F6314F5443CE583E4C1ADD8C80B37EB7F7` |
| 6 | `06-emoji-search-and-chatsound.png` | `1280x720` | `381718` | `1C4253B0FA1623A70E8995560A7125095DCF4F6F14DE6BF7B41CC2F8EBE9B25E` |

---

## 6. 独立マルチモーダル視覚 QA 監査結果（全 6 枚）

- **実施環境**: リース完全解放後に `harness_bus_call_agy`（`model: gemini-4-neon-high`, `mode: read_only`, `conversation_id: 9db8bfd1-9399-4a93-9d6e-da4266504705`）を起動し、全 6 枚の PNG をネイティブ `read_file` で直接視覚検査。
- **仕様裏取り注記**: 初回監査時に当方の指示文誤記（`/emoji list`・`/emoji search` にインラインアイコン描画を要求）で Shot 05・06 に P1 が付いたため、監査者へ `EmojiCommand.java`（L89-137）の本来の実装仕様（クリック挿入用の水色 `:alias:` テキスト出力・インラインアイコン非展開が正）を共有し、監査者自身が `EmojiCommand.java` を `read_file` で裏取りしたうえで再判定を実施。
- **最終視覚 QA 判定**: **PASS（6/6 合格・P0: `0` 件 / P1: `0` 件 / P2: `2` 件）**

### 6.1 ショット別視覚検査サマリー

| ショット | ファイル | 判定 | 目視確認内容 |
|---|---|---|---|
| Shot 01 | `01-emoji-picker-stone-ui.png` | **PASS** | バニラ石調 v2 絵文字ピッカー（`絵文字`・`アニメ:ON`・検索バー・`最近`・`一覧` 6×4=24 枠・スクロールバー・`絵` ボタン）。24/24 がゲーム鯖アイコン（Rust・VALORANT ロゴ・Valorant ランク・Apex ランクバッジ）。個人顔写真・さくらんぼ組アイコン **0 件**。グリッド整列・可読性良好。 |
| Shot 02 | `02-shortcode-autocomplete.png` | **PASS** | チャット欄 `:val` 入力直上に石調 v2 補完ポップアップ 6 行（`:valorantbronze1:`〜`:valorantdiamond3:`）が鮮明なランクアイコン付きで整列表示。見切れ・HUD 干渉なし。 |
| Shot 03 | `03-chat-inline-japanese-emojis.png` | **PASS** | 自然な日本語 2 行（`おはよう！ [Minecraft] サーバー絵文字がチャットにそのまま出るよ！`、`ゲーム鯖の絵文字がいっぱい使えるよ [VALORANT] [Apex]`）に 3 個のゲームアイコンがくっきりインライン描画。未展開ショートコード・さくらんぼ組・英語 dev テキストなし。 |
| Shot 04 | `04-chat-inline-hover-tooltip.png` | **PASS** | 日本語チャット行の VALORANT アイコン付近に Mojang 標準紫枠＋黒背景ツールチップ `:image_VALORANT:` が白文字で鮮明に表示。文字化け・見切れなし。 |
| Shot 05 | `05-emoji-list-command.png` | **PASS** | `サーバー絵文字一覧 (1/5ページ・全71件)`（金色）と水色ショートコード 15 件（`:__:`〜`:EFTicon:`）が仕様通り鮮明に表示。ゲーム鯖絵文字のみ（さくらんぼ組混入 0 件）。 |
| Shot 06 | `06-emoji-search-and-chatsound.png` | **PASS** | `検索結果 (1件): Minecraft`（金色）、`:Minecrafticon:`（水色）、`チャット通知音をオフにしました`（白色）がいずれも文字化け・見切れなく明瞭に表示。 |

### 6.2 横断チェック（全 6 枚）

| チェック項目 | 結果 | 件数 |
|---|---|---:|
| テクスチャ欠損（紫/黒チェッカー） | **PASS** | `0` |
| 豆腐（`□`）・日本語文字化け | **PASS** | `0` |
| 個人顔写真・さくらんぼ組アイコン混入 | **PASS** | `0` |
| 絵文字機能内の英語 dev/debug 用語 | **PASS** | `0` |
| 生 Discord Guild ID・シークレット露出 | **PASS** | `0` |

### 6.3 軽微メモ（P2・2 件／ブロッカーなし）

1. **P2**: 全 6 枚の画面上部中央に開発クライアント由来の `更新あり v未導入 -> v1.0.6 knt5.com` バナーが表示されている（公開用ショーケース撮影時の将来改善候補）。
2. **P2**: Shot 05 の `/emoji list` 1 ページ目先頭 2 件が `:__:` `:a_:` となっている（ゲーム鯖実登録 71 件の辞書順データ由来）。

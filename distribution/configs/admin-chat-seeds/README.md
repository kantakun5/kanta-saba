# B-243c-4 実運用シード適用ガイド（admin-chat-seeds）

外部 Paper 26.2 プラグイン5本（管理・チャット系）の実運用準拠シードと適用手順です。対象プラグインの JAR 本体はシードに含みません（`distribution/manifests/b243c-external-plugins.json` の `split == "B-243c-4"` 5件に加え、ランタイム必須の同伴 JAR 2件を `stage-beta` が解決・検証します）。

## 1. シード正本対応表

| プラグイン | バージョン | 実運用（β）シード正本 | 備考 |
|---|---|---|---|
| InteractiveChat | 2026.1.3 | `distribution/configs/b243c/InteractiveChat/config.yml` | チャット共有・メンション・座標プレースホルダ |
| InteractiveChatDiscordSrvAddon | 2026.1.3 | `distribution/configs/b243c/InteractiveChatDiscordSrvAddon/config.yml` | Discord 側共有・スラッシュコマンド |
| Maintenance | 5.1.1 | `distribution/configs/b243c/Maintenance/config.yml` ＋ `language-ja.yml` | 初期値 `maintenance-enabled: false`（検証契約・厳守） |
| MiniMOTD | 2.2.5 | `distribution/configs/b243c/MiniMOTD/main.conf` ＋ `plugin_settings.conf` | 通常時 MOTD（ランダム3パターン）・人数表示 |
| Plan | 5.9+build.3945 | `distribution/configs/admin-chat-seeds/Plan/config.yml` | 実運用版のみ `Disable_Webserver: false`（ローカル限定 Web 有効） |

Plan の検証スロット用シードは `distribution/configs/b243c/Plan/config.yml` で、実運用版と常に「`Disable_Webserver` の1行のみ」異なる二層構成です。検証環境へ実運用版を誤って持ち込まないでください（検証では `8804` 非待受が契約です）。

## 2. 配備方法

### βサーバーへ自動配備（推奨）

```powershell
distribution\scripts\stage-beta-26.2.ps1 -Target <空フォルダ> -IncludeB243c4
```

`-IncludeB243c4`（既定 OFF）を指定したときだけ、上記5 JARと同伴必須の2 JAR（size / SHA-256 / SHA-512 検証付き）とシードが配備されます。Plan は `admin-chat-seeds/Plan/config.yml`（ローカル Web 有効版）が `plugins/Plan/config.yml` へコピーされます。未指定時は従来どおりの配備内容と変わりません。

### InteractiveChat-PacketEvents ブリッジ（同伴必須）

InteractiveChat 2026.1.3 は ProtocolLib なし（Fugu 26.2 の標準方針）では単体で稼働しません。そのため、LOOHP 公式のブリッジ `InteractiveChat-PacketEvents-1.3.2.jar`（`distribution/artifacts/b243c/b243c-4-bridge/InteractiveChat-PacketEvents-1.3.2.jar`）と `packetevents`（`packetevents-spigot-2.15.1.jar`）の同伴が必須です。`stage-beta-26.2.ps1 -IncludeB243c4` では、この2 JAR（size / SHA-256 / SHA-512 検証付き）と `admin-chat-seeds/InteractiveChat-PacketEvents/config.yml`（`Debug: false`）が自動検証・自動同梱されます（ブリッジは `plugins/InteractiveChat-PacketEvents/config.yml`、JAR は `plugins/` 直下へ配備されます）。

### 手動コピー

JAR を `plugins/` へ入れたうえで、各シードを対応する `plugins/<PluginName>/` フォルダへコピーしてください。

- `b243c/InteractiveChat/config.yml` → `plugins/InteractiveChat/config.yml`
- `distribution/artifacts/b243c/b243c-4-bridge/InteractiveChat-PacketEvents-1.3.2.jar` → `plugins/InteractiveChat-PacketEvents-1.3.2.jar`（InteractiveChat 同伴必須ブリッジ）
- `distribution/artifacts/b243c/packetevents-spigot-2.15.1.jar` → `plugins/packetevents-spigot-2.15.1.jar`（上記ブリッジ同伴必須）
- `admin-chat-seeds/InteractiveChat-PacketEvents/config.yml` → `plugins/InteractiveChat-PacketEvents/config.yml`（`Debug: false`）
- `b243c/InteractiveChatDiscordSrvAddon/config.yml` → `plugins/InteractiveChatDiscordSrvAddon/config.yml`
- `b243c/Maintenance/config.yml`・`language-ja.yml` → `plugins/Maintenance/`
- `b243c/MiniMOTD/main.conf`・`plugin_settings.conf` → `plugins/MiniMOTD/`
- `admin-chat-seeds/Plan/config.yml` → `plugins/Plan/config.yml`（検証スロットでは `b243c/Plan/config.yml`）

> **注意**: 本番サーバー（`26.2 - コピー`）への適用は、B-092 本番配備ゲート時にその会話でユーザー明示 OK が出た場合のみです。β / 検証スロットへの適用と混同しないでください。

## 3. 競合防止設計の要点

- **FuguDiscordHub（`:name:` 絵文字71件・B-194 イベントログ分離）**: InteractiveChat の `Settings.UsePaperModernChatEvent: false` を維持し、Hub の `AsyncChatEvent` レンダラと `fugu_emoji:<id>:<alias>` insertion を保護します。ホバー/クリック上書き（`Player.OverrideOriginal.*`・`Player.Hover/Click.Enable`）と RGB タグ変換（`Chat.TranslateAltColorCode`・`Settings.FormattingTags.AllowRGBTags` 等）は OFF とし、`:name:`・URL・`#番号` 前後の誤変換を遮断します。死亡メッセージ／進捗の干渉も Addon 側で OFF に固定しています。
- **FuguMediaBridge（Discord 画像インラインサムネ）**: Discord 添付画像は FuguMediaBridge ＋ Companion のインラインサムネへ一本化します。Addon の `DiscordAttachments.Convert: false`・`ShowImageUsingMaps: false` で二重ダウンロード・二重表示を防ぎます。
- **FuguCore（`%fugutab_name%` / `%fugucoords_*%` 座標秘匿）**: プレイヤー名参照は `%fugutab_name%`、座標参照は `%fugucoords_world%` / `%fugucoords_line%` を使用します。外部 PAPI eCloud 拡張（Player / Vault / Server）が無くても未展開プレースホルダが露出せず、非公開ワールドの座標秘匿ルールにも従います。チャット共有キーワードは `[item]` / `[inv]` / `[ender]` / `[pos]` のみ有効です。

## 4. Maintenance と FuguCore の運用分担・MOTD 切替

| 担当 | 役割 |
|---|---|
| Maintenance | 入口ゲート（ログイン遮断・キック文面）・事前タイマー告知・MOTD 切替 |
| FuguCore（`desired-state.json`） | 経済凍結ゲート（台帳・市場・株などの経済処理を止める独立二段目） |

- Maintenance の初期値は `maintenance-enabled: false` です。運用時は `/maintenance setreason <理由>` でキック文面の理由を更新し、タイマー告知（開始10分前から `[600, 300, 180, 60, 30, 10, 5, 4, 3, 2, 1]` 秒で放送）を行ってから有効化します。通過権限は OP（`maintenance.bypass` / `maintenance.admin`）および `/maintenance add <player>` の個別登録者のみです。
- 入口を塞ぐ（Maintenance）と経済を凍結する（FuguCore `desired-state.json`）は独立した操作です。作業内容に応じて両方を段取りし、再開時は逆順に解除してください。Maintenance の `commands-on-maintenance-enable/disable` は空（自動連動なし）がシード既定です。
- MOTD の優先順位: MiniMOTD は `PaperServerListPingEvent(NORMAL)`、Maintenance は `(HIGHEST)` で登録されるため、メンテナンス ON 時のみ Maintenance の MOTD・右上人数欄（`<red>メンテ中`、タイマー時は残り時間）・ホバーへ自動で切り替わります。OFF に戻れば MiniMOTD の通常 MOTD（ランダム3パターン）へ自動で戻ります。手動で MOTD を切り替える操作は不要です。

## 5. Plan ローカル限定 Web ダッシュボード

- 閲覧先: `http://127.0.0.1:8804`（実運用版シードのみ `Disable_Webserver: false`）。検証用シードは `true` で Web は起動せず、ポートも待受けしません。
- 外部非公開の担保: `Webserver.Internal_IP: 127.0.0.1`（ループバックバインド）＋ `Security.IP_whitelist.Enabled: true`（`127.0.0.1` と `0:0:0:0:0:0:0:1` のみ）＋ CORS / `External_Webserver_address` も同一アドレスに固定しています。playit 等を経由して外部公開しないでください。
- プライバシー: `Data_gathering.Geolocations: false`・`Accept_GeoLite2_EULA: false` で GeoIP を無効化し、`Join_addresses.Enabled: false`・`Filter_out_from_data: []` で接続先アドレス（playit ホスト名等）を収集しません。更新通知チェックも OFF です。
- 確認方法: βサーバーを起動し、ブラウザで `http://127.0.0.1:8804` を開いて Plan のログイン画面が表示されること、サーバーログにバインドエラーが無いことを確認します（初回は Plan のアカウント登録が必要です）。
- ポート競合時: `8804` が使用中の場合は起動に失敗します。競合するプロセスを止めるか、配備先コピー側で `Webserver.Port`・CORS・`External_Webserver_address` を一貫して変更してください（シード正本は変更しないでください）。なお検証スロットでは `8804` 非待受が契約のため、検証用シード（`Disable_Webserver: true`）のまま待ち受け確認を行うことが正解です。

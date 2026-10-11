# S — 角笛 Soundboard 下調べ（B-070）

親: [B-070-SOUNDBOARD-SPIKE.md](../batches/B-070-SOUNDBOARD-SPIKE.md)  
設計: [plans/01-DISCORD-HUB.md](../../plans/01-DISCORD-HUB.md) §10  
調査日: 2026-10-11  
対象ランタイム: Paper **26.2**（build 87） / クライアント Fabric **26.2** + 必須 Fugu Companion（packwiz）

jar 実物確認（リポジトリ外）: `C:\fugu-work\spikes\soundboard\`

---

## 1. 結論（要約）

| 論点 | 判定 |
|------|------|
| CustomDiscs + SVC + PacketEvents の **26.2 対応版** | **あり**（Modrinth / Hangar で 6.0.0–6.0.4 + bukkit/fabric 2.6.24） |
| **ヤギの角笛**でカスタム音 | **可**（Navoei CustomDiscs 6.x の正式機能） |
| Discord サウンドボードの **一覧・CDN 取得** | **可**（REST + 認証不要 CDN。Bot トークンは一覧 API 用） |
| playit 経由の **SVC（UDP）** | **MC TCP とは別トンネルが必要**（[playit 公式手順](https://playit.gg/support/svc-minecraft/)） |
| 推奨 | **案 A を検証サーバーで 1 回試す価値あり**。最大リスクは **playit UDP** と **全員 SVC クライアント必須**。UDP が無理なら **案 B（縮小）** か **案 D（やめる）**。 |

---

## 2. コンポーネント一覧

| コンポーネント | 版 | 配布 URL | SHA-256（ローカル jar） | 26.2 | ライセンス |
|----------------|-----|----------|-------------------------|------|------------|
| **CustomDiscs**（Navoei、正本） | **6.0.4** | [Modrinth](https://modrinth.com/plugin/customdiscs-plugin/version/6.0.4) / [GitHub Navoei/CustomDiscs](https://github.com/Navoei/CustomDiscs) / [Hangar Athar/CustomDiscs](https://hangar.papermc.io/Athar/CustomDiscs) | `CF4E78987AF6C82787A72E72C0A727400C3CC9E67CF8E9D1707DE2ADE8ECCE7D` | **はい**（公式マトリクス 26.2 → 6.0.0–6.0.4） | **MIT**（[Modrinth](https://modrinth.com/plugin/customdiscs-plugin) / [GitHub](https://github.com/Navoei/CustomDiscs)） |
| **Simple Voice Chat**（Paper プラグイン） | **bukkit-2.6.24** | [Modrinth](https://modrinth.com/plugin/simple-voice-chat/version/bukkit-2.6.24) | `AF3D4E2AD318D3065959248C1370AE32A619752CB4D2A4FEC2F7A79B10067769` | **はい**（game_versions に 26.2） | **All Rights Reserved**（[Modrinth](https://modrinth.com/plugin/simple-voice-chat) / jar `fabric.mod.json` 同旨） |
| **Simple Voice Chat**（Fabric クライアント） | **fabric-2.6.24+26.2** | [Modrinth](https://modrinth.com/plugin/simple-voice-chat/version/fabric-2.6.24+26.2) | `6721500F14A655D7AD139A5297F24FFB4AE7B0F81D63232721CD4638042CD87E` | **はい**（`minecraft: 26.2.x`, `java: >=25`） | 同上 |
| **PacketEvents**（Spigot/Paper） | **2.13.0+spigot**（26.2） / 最新 **2.14.0**（26.3 含む） | [Modrinth 2.13.0](https://modrinth.com/plugin/packetevents/version/2.13.0+spigot) | `6D9ECE0D87EE727A79A20B7FFBD432021609C6F52BAFCB654FC2D3E9B6F064C5` | **はい** | **GPL-3.0-only**（[Modrinth](https://modrinth.com/plugin/packetevents)） |

**Modrinth SHA-1（参考）**: CustomDiscs 6.0.4 `96a512fba05801c1a8157886da4a5a8a8de33b53` / Fabric SVC `216af39db149777f02b05ae6340a5379c21a5821`

### 2.1 CustomDiscs — どれが「生きている正本」か

- **Navoei/CustomDiscs**（Modrinth `customdiscs-plugin`）が現行。**6.0.4**（2026-09-25）。Paper **1.21.7–26.3**、**26.2 → 6.0.0–6.0.4**。
- README: henkelmax Audio Player の Paper fork。**Athar42** がメンテ協力（[readme](https://github.com/Navoei/CustomDiscs/blob/main/readme.md)）。
- Hangar の [Athar/CustomDiscs](https://hangar.papermc.io/Athar/CustomDiscs) は同一系統のミラー扱い。実装 jar の `main` は `me.Navoei.customdiscsplugin.CustomDiscs`。
- 古い **CustomDiscs-SVC**（g0ldyy 等 fork）は YouTube 連携 README 中心。**本プロジェクトの 26.2 正本には Navoei 6.x を使う**。

### 2.2 jar から読んだ制約（`custom-discs-6.0.4.jar`）

- `api-version: '26.1.2'`（Paper 26.2 でロード想定）
- `paper-plugin.yml` 依存: **`voicechat`**（Simple Voice Chat）、**`packetevents`** — いずれも **required: true**
- **Java 25+**（6.0.0 以降、README 明記）
- ProtocolLib: **5.1.4 まで**。5.2.0+ は **PacketEvents 2.12.1+**（26.2 実運用は **2.13.0+** 推奨）

---

## 3. CustomDiscs 詳細

### 3.1 ヤギの角笛

- **カスタム角笛は正式サポート**（disc / goat horn / player head）。
- 有効化: `custom-horn-enable: true`（既定 true）。
- 作成: 音声を `plugins/CustomDiscs/musicdata/` に置き、**`/cd` ヘルプ**（README では create 系。旧 fork 文書では `/cd createhorn <file> "<name>"`）。6.x も `customdiscs.create` で horn 作成権限あり。
- 使用: バニラ同様 **角笛使用** → SVC 経由の positional 再生。
- **クールダウン**: 既定 `horn-cooldown: 140` tick。**`/cd goatcooldown <ticks>`**（1〜`horn-max-cooldown`、既定 max 6000）。設計 **D-049（cooldown なし）** との差: 設定 **`horn-cooldown: 1`** + 各角笛 **`/cd goatcooldown 1`** で実質連打可能（0 tick は不可）。
- **距離**: 既定 `custom-horn-distance: 16`。**`/cd range <blocks>`** でアイテム単位（max は config の `custom-horn-max-distance`、既定 256）。設計 **32 ブロック** → config 既定 32 + `/cd range 32` で整合。

### 3.2 音源の渡し方（コマンド / API）

| 手段 | 内容 |
|------|------|
| **`/cd download "<url>" <name.ext>`** | URL から `musicdata/` へ保存。Filebin / 直リンク等（[readme](https://github.com/Navoei/CustomDiscs/blob/main/readme.md)） |
| **ローカルファイル** | `.wav` / `.flac` / `.mp3` |
| **形式・サイズ** | `max-download-size: 50`（MB）、`filename-maximum-length: 100` |
| **API** | `CustomDiscsAPI.get()` / `LavaPlayerManager` で positional 再生（例: `play(block, "song.mp3", null)`）。Maven API あり（[Modrinth 説明](https://modrinth.com/plugin/customdiscs-plugin) / コミュニティ解説 [ModDex](https://moddex.gg/mod/customdiscs-svc)） |

**設計との接続**: Discord CDN → **MediaConversionSandbox**（Paper 外）→ `musicdata` 相当ファイル → CustomDiscs が参照するファイル名を PDC/NBT に載せた角笛、または API 再生。Paper JVM 内 decode は設計どおり避ける。

### 3.3 音量

- **サーバー全体**: `music-disc-volume`（0–1）。角笛専用の別キーは README 上 disc 系と共有表記。
- **プレイヤー別**: CustomDiscs 2.1 時代から **SVC クライアントの「Adjust Player Volumes」** が案内されている（[release 2.1](https://github.com/Navoei/CustomDiscs/releases/tag/v2.1)）。**D-049「プレイヤーが音量調整」**は SVC UI + 必要なら item/設定の組み合わせが現実的（Soundboard 音ごとの永続スライダーは **自前 adapter** が要る可能性）。

### 3.4 依存関係まとめ

| 依存 | 必須 | 備考 |
|------|------|------|
| Simple Voice Chat | ✅ | **2.6.1+**（26.2 は **2.6.24** をペア） |
| PacketEvents | ✅ | **2.12.1+**（26.2 は **2.13.0**） |
| ProtocolLib | ❌ | 5.2.0 以降不要 |

---

## 4. Simple Voice Chat（26.2）

| 側 | 版 | 備考 |
|----|-----|------|
| サーバー（Paper） | `voicechat-bukkit-2.6.24.jar` | `plugins/`。設定 `plugins/voicechat/voicechat-server.properties` |
| クライアント（Fabric） | `voicechat-fabric-2.6.24+26.2.jar` | **必須**（無 mod ＝ 音が聞こえない）。packwiz に **新規追加**が必要（現状 Companion のみ） |
| UDP | 既定 **24454/UDP** | [Modrinth / Wiki](https://modrinth.com/plugin/simple-voice-chat) |

サーバーは Paper プラグイン、プレイヤーは Fabric mod — **クロス構成が SVC の想定どおり**。

---

## 5. playit.gg と UDP（`atoms-buy.tun.ply.gg`）

- Minecraft 参加用 **TCP トンネル**（例: `atoms-buy.tun.ply.gg`）と、SVC 用 **UDP トンネルは別**。
- [playit: Using Simple Voice Chat with playit](https://playit.gg/support/svc-minecraft/): トンネル種別 **「MC: Simple Voice Chat」** または **Custom UDP**、`Local Port: 24454`（または `voicechat-server.properties` の `port` に合わせる）。
- **`voice_host=<playitのUDPホスト:ポート>`** を設定（Paper では `plugins/voicechat/voicechat-server.properties`）。`bind_address=` は空でよい例が多い。
- クライアントは MC には TCP で入り、SVC だけ **voice_host 先 UDP** に接続する（[playit ディスカッション](https://discuss.playit.gg/t/how-to-use-simple-voice-chat-for-minecraft-with-playit-gg/70)）。

**検証サーバー試運転の Gate**: ログ `Voice chat server started at port …` + クライアント V メニューで接続確認。

---

## 6. Discord サウンドボード API

公式: [Soundboard Resource](https://docs.discord.com/developers/resources/soundboard)

### 6.1 一覧・メタデータ（Bot REST）

| 操作 | メソッド | パス | 権限・備考 |
|------|----------|------|------------|
| デフォルト音一覧 | GET | `/soundboard-default-sounds` | Bot トークン |
| ギルド音一覧 | GET | `/guilds/{guild.id}/soundboard-sounds` | 応答 `{ "items": [ ... ] }` |
| 1 件取得 | GET | `/guilds/{guild.id}/soundboard-sounds/{sound.id}` | |
| `user` フィールド | — | — | Bot が **`CREATE_GUILD_EXPRESSIONS`** または **`MANAGE_GUILD_EXPRESSIONS`** のとき |

ベース URL: `https://discord.com/api/v10/...`

### 6.2 音声ファイル（CDN）

```
https://cdn.discordapp.com/soundboard-sounds/{sound_id}
```

- 形式: **MP3 または Ogg**（拡張子は URL に無い。保存時は Content-Type / 魔数で判断）。
- **CDN GET に Bot トークンは不要**（公開 CDN。[gist 例](https://gist.github.com/Autovot/ec226cd13370b667e1bee94f5a82da01) 等）。

### 6.3 Gateway イベント（catalog 同期）

- Intent **`GUILD_EXPRESSIONS` (1 << 3)** で:  
  `GUILD_SOUNDBOARD_SOUND_CREATE` / `UPDATE` / `DELETE` / `GUILD_SOUNDBOARD_SOUNDS_UPDATE`  
  （[Gateway ドキュメント](https://docs.discord.com/developers/events/gateway)）
- 設計の **allowlist + hash cache + delete 追随** に REST 初回同期 + Gateway 差分が適合。

### 6.4 制限・レート・ToS

| 項目 | 内容 |
|------|------|
| アップロード上限（Discord 側） | **512 KB / 最大 5.2 秒**（ギルド音作成 API） |
| HTTP レート | ルート別 429 + `retry_after`（[Rate Limits](https://docs.discord.com/developers/topics/rate-limits)） |
| Bot が VC で鳴らす | **`POST .../send-soundboard-sound`** は **ユーザー権限**（SPEAK, USE_SOUNDBOARD 等）。**Bot 単体では不要**（MVP は MC 内再生のみ） |
| ToS / Developer Terms | **API Data** は目的外保持・第三者再配布に制限。**IP は権利者ライセンスが必要**（[Developer Terms §5](https://support-dev.discord.com/hc/en-us/articles/8562894815383)）。キャッシュは **削除要求・用途変更・終了時に purge**（§5b）。 |
| ゲーム内再配布 | **自鯖 allowlist + 管理者 denylist**（設計 §10）は運用緩和。**法的には自サーバー/community 内利用の範囲で整理**（弁護士ではない）。 |

**SoundboardBridge 向け**: `sound_id`, `name`, `volume`, `available`, `guild_id` は REST で取得可能。音声本体は CDN → sandbox 変換 → サーバー側ファイルキャッシュ（hash）。

---

## 7. 外部プラグインなしの代替

### 7.1 案 B — リソースパック + `playsound` + 角笛イベント

| 項目 | 内容 |
|------|------|
| 仕組み | `assets/<ns>/sounds/*.ogg` + `sounds.json`。**Ogg Vorbis・mono** で positional（[Wiki sounds.json](https://minecraft.wiki/w/Sounds.json)） |
| 角笛 | 使用イベントで **`/playsound <ns>:event`**。カスタムイベントはパックに **都度追加** |
| パックサイズ | クライアント DL 上限 **約 100 MB**（1.15-pre1 以降、Wiki 慣例）。Discord 1 音 ~512 KB でも **音数 × パック rebuild** |
| 同意 | サーバーリソースパック **必須接受**（拒否プレイヤーは無音） |
| 距離 | バニラ `playsound` の減衰。32 ブロックは **`volume` / 距離計算で近似** |
| Discord 連携 | 音追加のたび **パック再ビルド + 配布** — Soundboard 同期には不向き |

### 7.2 案 C — Companion がサーバーから音声再生

| 項目 | 内容 |
|------|------|
| 現状 | Companion は `fugu:notice_s2c` 等。**チャット着信音（D-067）は Paper 側 `player.playSound`**（`ChatSoundService`）。`ChatSoundCue` は HUD 処理スキップ用で **クライアント decode 再生は未実装** |
| 拡張案 | 新チャネル or notice で **OGG/Opus バイナリ or URL** を送り、Fabric 側 OpenAL / `SoundManager` で再生 |
| 利点 | SVC / CustomDiscs / UDP 不要 |
| 課題 | **ペイロードサイズ**、ストリーミング、**positional 3D**、全員 Companion 必須、セキュリティ（任意 URL 禁止）、開発・保守コスト **中〜大** |
| SVC API 流用 | 理論上は可能だが **Companion に SVC 相当を埋め込む**のは本末転置 |

---

## 8. 案の比較

| 案 | 概要 | 実装工数（目安） | 主なリスク | 設計適合 |
|----|------|------------------|------------|----------|
| **A** | CustomDiscs + SVC + PacketEvents + SoundboardBridge + Sandbox | **大**（adapter + 変換 + GUI + 角笛 PDC + packwiz SVC） | playit **UDP**、**全員 SVC mod**、Java 25、GPL PacketEvents、Discord ToS/IP | **◎**（§10 そのまま） |
| **B** | RP + horn + `playsound` | **中**（パック pipeline + 同期なし） | 音追加ごとパック、positional/音量弱、Discord 自動同期不可 | **△**（縮小 MVP） |
| **C** | Companion 音声 payload | **大〜特大** | プロトコル・性能・3D 音 | **△**（SVC 設計と不一致） |
| **D** | やめる | — | — | — |

---

## 9. 推奨

1. **ユーザー判断待ち前の技術推奨**: **案 A を 1 回だけ検証**する価値が高い。26.2 用 jar・Discord API・角笛機能は **下調べ上問題なし**。
2. **Go / No-Go の主判定軸**: playit で **SVC UDP トンネル + `voice_host`** が安定するか。失敗時は **案 B（固定少数音）** か **案 D**。
3. **試運転最小セット**（親作業）: `voicechat-bukkit-2.6.24` + `packetevents-spigot-2.13.0` + `custom-discs-6.0.4`、クライアント `voicechat-fabric-2.6.24+26.2`、手動で 1 音を角笛に載せて 32 ブロック聴こえ確認。
4. **本番に載せる場合の配布**: packwiz に **Simple Voice Chat Fabric** を追加（Companion と並列）。サーバー `plugins/` に 3 jar。`MediaConversionSandbox` は B-070 外の既存設計どおり。

---

## 10. ユーザー判断（記録）

| 日付 | 判断（作る / 簡単版 / やめる） | メモ |
|------|--------------------------------|------|
| 2026-10-11 | **簡単版** | ボイスチャット（Simple Voice Chat）は入れない。Discord のサウンドボードともつながない。角笛で、用意した音（バニラの音）を鳴らすだけ → [B-071](../batches/B-071-HORN-SOUNDBOARD.md) |

---

## 11. 参考 URL

- CustomDiscs: https://github.com/Navoei/CustomDiscs / https://modrinth.com/plugin/customdiscs-plugin  
- Simple Voice Chat: https://modrinth.com/plugin/simple-voice-chat / https://modrepo.de/minecraft/voicechat/overview  
- PacketEvents: https://modrinth.com/plugin/packetevents  
- Discord Soundboard: https://docs.discord.com/developers/resources/soundboard  
- Discord Gateway (GUILD_EXPRESSIONS): https://docs.discord.com/developers/events/gateway  
- Discord Developer Terms: https://support-dev.discord.com/hc/en-us/articles/8562894815383  
- playit + SVC: https://playit.gg/support/svc-minecraft/  

---

## 12. 検証サーバー試運転（親追記用）

| 日付 | 結果 | メモ |
|------|------|------|
| | | |

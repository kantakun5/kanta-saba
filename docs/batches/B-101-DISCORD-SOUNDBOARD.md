# B-101 — Discord サウンドボード連携（判断待ち）

状態: **CLOSED**（2026-10-24。ゲーム内再生・ギルド24音の取り込み・角笛への割り当てを実クライアントで確認。距離/他人音量の追加確認だけ任意）  
親: B-070 / B-071 の続き。B-100（本番前の総点検）とは分ける。  
決定: 2026-10-24 ユーザー選択「ゲーム内の周囲に鳴らす」→ 案 A（リソースパック + `playsound`）を実装。

## なぜ今出てきたか

`/soundboard` は B-071 の「簡単版」で、**バニラの音 24 個を角笛で鳴らすだけ**。B-071 の非ゴールに「Discord のサウンドボードとの同期、任意の音声ファイル、リソースパック」と明記してあり、Discord の音は意図的に入っていない。

2026-10-24 のユーザー指摘:
> サウンドボードの内容に discord 内のサウンドボードを使えるようにしてないな

## 前提（2026-10-24 時点の Discord API）

- 一覧: `GET /guilds/{guild.id}/soundboard-sounds`、`GET /soundboard-default-sounds`（Bot トークン）
- 音声ファイル: `https://cdn.discordapp.com/soundboard-sounds/{sound_id}`
  - 2026-10-24 に default sound `1` を確認: `Content-Type: audio/mpeg`、17,554 bytes、先頭 `FF FB`（MP3）。`?format=ogg` は効かず、`.ogg` は 404。
- 再生: `POST /channels/{channel.id}/send-soundboard-sound`
  - `SPEAK` + `USE_SOUNDBOARD`（他ギルドの音は `USE_EXTERNAL_SOUNDS` も）
  - **実行者がそのボイスチャンネルに接続していること**（`deaf` / `self_deaf` / `mute` / `suppress` なし）
  - Discord クライアント側で音が鳴る。Minecraft 側には音声は来ない。
- 既存 DiscordSRV の voice は検証環境で **無効**。DiscordSRV の JDA をそのまま使う前提は置かない。

## 選択肢

| 案 | 何ができる | 音が聞こえる場所 | 主なコスト | リスク |
|----|------------|------------------|------------|--------|
| **A. リソースパック + `playsound`** | Discord の音を Ogg に変換し、角笛で**ゲーム内に位置付きで鳴らす** | ゲーム内の周囲 32 ブロック | 中〜大 | MP3→Ogg 変換、パック再ビルド/配布、既存パックとの共存、GUI のページ送り |
| **B. Bot を VC に入れて `send-soundboard-sound`** | ゲームから Discord のサウンドボードを**Discord のボイスチャンネルで鳴らす** | Discord の VC 参加者だけ | 中 | Bot トークン、VC 常時接続、別サービス、Discord の権限/レート |
| **C. Companion が音声を再生** | ゲーム内に位置付きで鳴らす | ゲーム内（Companion 必須） | 大 | 音声ペイロード、3D 音、全員 Companion |
| **D. SVC + CustomDiscs（B-070 の元設計）** | ゲーム内に位置付きで鳴らす | ゲーム内（SVC mod 必須） | 大 | 全員 SVC、playit UDP、変換 sandbox |
| **E. やらない** | バニラ音のまま | ゲーム内 | 0 | なし |

## 技術メモ（案 A を選んだ場合）

- `FuguSoundboard` は現在 `Registry.SOUND_EVENT` の `Sound` しか受け付けない。カスタム音は `Player#playSound(Location, String, SoundCategory, float, float)` に切り替える必要がある。
- GUI は 27 スロットで、24 音 + 音量 2 個。Discord 音を足すには**ページ送り**か GUI 拡大が要る。
- リソースパック:
  - `pack.mcmeta` + `assets/<ns>/sounds/<id>.ogg` + `sounds.json`
  - 既存のガチャパックは `player.setResourcePack`（単一）、RPG の BetterModel は `player.addResourcePack`（追加）。音声パックを足すときは**適用順**に注意。
  - 公開用 HTTP: ガチャは 8165、RPG は 8166。新しいポート/トンネルを増やさず、既存の公開媒体 Gateway（58136）かガチャの HTTP に相乗りする案が安い。
- 変換: `C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe` が開発機にある。本番にも必要（または変換済み Ogg を同梱）。
- Discord の音は 512KB / 5.2 秒まで。24 音でも最大 ~12MB。初回DLは許容範囲だが、パック更新のたびに再DLが要る。
- Discord API のデータを再配布する扱いは B-070 §6.4 の整理に従う（自サーバー内利用、削除要求に追随）。

## 技術メモ（案 B を選んだ場合）

- 小さな Node.js サービス（discord.js + @discordjs/voice）を想定。
  - 起動時に Bot ログイン → 設定された VC に参加（`selfDeaf: false`, `selfMute: false`）
  - `GET /sounds` で guild + default の一覧
  - `POST /play` で `VoiceChannel#sendSoundboardSound`
  - ローカル専用 HTTP + 共有秘密。Paper からは `127.0.0.1` で叩く。
- Bot トークン、ギルド ID、VC ID が必要。トークンは `*.secret` か環境変数で、リポジトリに置かない。
- ゲーム内の角笛の音量/距離設定は関係ない（Discord 側の音量）。
- 「ゲーム内で鳴らす」要件なら案 B は不適。

## 推奨

1. 目的が **「ゲーム内の周囲に Discord の音を鳴らす」** なら **案 A**。B-070 の元設計に一番近く、mod を増やさない。まず「固定 1〜3 音を手動で Ogg 化してパックに入れ、角笛で鳴らす」小さな試作から。
2. 目的が **「Minecraft から Discord の VC に音を流す」** なら **案 B**。ゲーム内の音は鳴らないことを明示。
3. どちらも、いまのバニラ音の簡単版を壊さずに追加できる形にする。

## 実装の進捗（2026-10-24）

- [x] `CustomSoundCatalog`: `plugins/FuguSoundboard/custom/sounds.yml` + `.ogg` を読み込み、検証する
- [x] `ResourcePackBuilder`: `pack.mcmeta`（format 88）、`assets/fugu_soundboard/sounds.json`、Ogg を zip にまとめる
- [x] `ResourcePackHost`: `8167` で配信し、参加時に `addResourcePack` で送る。`/soundboard reload` で再生成
- [x] `FuguSoundboard` を `Sound` 決め打ちから文字列キーに変更。カスタム音も `Player#playSound(Location, String, ...)` で位置付き再生
- [x] GUI を `gui-size: 54`（51 音 + 音量 2）に拡張。カスタム音の表示名は manifest の `name`
- [x] `/soundboard reload` と `/soundboard importdiscord`（管理者）を追加
- [x] `importdiscord`: Bot トークンで一覧取得 → CDN から MP3 → ffmpeg で Ogg（mono 44.1kHz）→ manifest 更新 → パック再生成
- [x] `FuguGacha` のパック送信を `setResourcePack` から `addResourcePack` に変更（複数パック共存）
- [x] 単体テスト: `ResourcePackBuilderTest`、`DiscordImportSettingsTest`、既存の soundboard テスト
- [x] 検証サーバーでパック生成と配信を確認（25 sounds、`discord_1` = Discord default quack を手動配置）
- [x] **実クライアント確認（2026-10-24）**: ユーザーが「アヒル」を実際に鳴らせた。パック承認 → `/soundboard` → 角笛の再生まで成功
- [x] **実ギルド音の取り込み（2026-10-24）**: Bot トークンで 24 音を取得 → Ogg 変換 → パック再生成 → `/soundboard` で割り当て・再生まで成功
- [ ] 距離（32ブロック）・他人の音量の追加確認（既存の `SoundFalloff` ロジック。2人での確認は任意）
- [ ] **本番/外部公開**: いまの URL は MediaGateway の `/packs/` 経由（`http://practically-terrier.tun.ply.gg:58136/packs/FuguSoundboardPack.zip`）。`gateway-pack-path` で `26.2/media-gateway/packs/` にミラーする。外部プレイヤーも同じ URL を使える
- [x] MediaGateway の公開 `/packs/` 経由で外部プレイヤーにも配信
- [x] **実ギルド音の取り込み**: `discord.guild-id` と `plugins/FuguSoundboard/discord-bot-token.txt` を用意して `/soundboard importdiscord`

## 検証メモ

- 検証サーバー: Paper PID 10712、`127.0.0.1:1123`、パックは `http://practically-terrier.tun.ply.gg:58136/packs/FuguSoundboardPack.zip`（7,455 bytes、SHA1 `3f41354dcf30560677b6bffea512ab9b4f69bd83`）。MediaGateway は PID 14464、`/packs/` は `26.2/media-gateway/packs/` を配信
- テスト音: `plugins/FuguSoundboard/custom/discord_1.ogg`（Discord default sound `1`、ffmpeg で Ogg Vorbis mono 44.1kHz）
- `sounds.yml`:
  ```yaml
  sounds:
    - id: discord_1
      name: アヒル
      description: Discord サウンドボード
      file: discord_1.ogg
  ```
- クライアントは参加時に「Fugu サウンドボード」パックを承認する必要がある。拒否するとカスタム音は無音。
- 2026-10-24 ユーザー確認: `/soundboard` の「アヒル」を角笛で鳴らせた。

## 結果（2026-10-24）

- 実ギルドから **24 音** を取り込み、`custom/sounds.yml` に 24 エントリ、Ogg 24 個（合計 ~545KB）
- パックは **524,870 bytes**、`sounds.json` のイベント 24 個。公開 URL は 200
- ユーザーが `/soundboard` で割り当て・再生を確認
- テスト用の `discord_1.ogg`（アヒル）は取り込み後に削除。残っているのはギルド音 24 個
- **副作用**: 同じ Bot のトークンを Reset した場合、DiscordSRV 側の `BotToken` が古いままだと `The bot token is invalid` で切断される（2026-10-24 20:16 に発生）。DiscordSRV のトークンも新しくするか、別 Bot を使う
- 残り任意: 距離 32 ブロック・他人音量の 2 人確認、Discord デフォルト音も混ぜる設定、本番配備（B-092）

## 決めること

- [ ] 目的: ゲーム内で聞きたい / Discord の VC で聞きたい / 両方
- [ ] 対象: ギルドのカスタム音だけ / Discord のデフォルト音も / 固定の数個だけ
- [ ] 同期: 手動インポートでよい / 追加・削除を自動追随
- [ ] 配布: 既存のリソースパックに相乗り / 新しいパック

## 次の実装順（案 A が選ばれた場合）— MVP 実装済み

1. [x] `FuguSoundboard` にカスタム音キー（`fugu_soundboard:<id>`）を追加し、`Sound` 決め打ちを外す
2. [x] Ogg を置くフォルダと `sounds.json` / `pack.mcmeta` の生成、SHA1 と配布 URL
3. [x] GUI を 54 スロット（51 音 + 音量 2）に拡張
4. [x] 管理コマンド `/soundboard importdiscord`（一覧取得 → MP3 DL → ffmpeg → パック再生成）
5. [x] 実クライアントで 1 音、ギルド音の取り込み、割り当てを確認（距離・他人音量は任意）
6. [x] MediaGateway の公開 `/packs/` 経由で外部プレイヤーにも配信

本番、秘密、DB は触らない。

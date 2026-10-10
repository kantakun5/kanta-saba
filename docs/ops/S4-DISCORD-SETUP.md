# S4 Discord セットアップ手順

対象: `C:\Users\12100f\Desktop\26.2`  
進捗正本: [STATUS.md](../STATUS.md)

## 前提（Discord Developer Portal）

1. Application / Bot を作成
2. **Message Content Intent** と **Server Members Intent** を ON
3. Bot を自分の Discord サーバーに招待（チャット読取・送信権限）
4. チャット用テキストチャンネルの **Channel ID** を控える（開発者モード）

## 手順

### 1. シークレットファイル

```powershell
cd C:\fugu-work
copy distribution\secrets\discordsrv.secrets.example.ps1 distribution\secrets\discordsrv.secrets.ps1
# discordsrv.secrets.ps1 を編集して BotToken と GlobalChannelId を入れる
```

`*.secrets.ps1` は gitignore 済み。コミットしない。

### 2. ステージ＆初回起動（config 生成）

```powershell
powershell -ExecutionPolicy Bypass -File distribution\scripts\stage-prod-26.2.ps1
# Desktop\26.2\start.bat で一度起動 → DiscordSRV フォルダ生成を確認 → 停止
```

### 3. Token / Channel を書き込み

`distribution\secrets\discordsrv.secrets.ps1` の `PASTE_...` を実値に置換してから:

```powershell
powershell -ExecutionPolicy Bypass -File distribution\scripts\apply-discordsrv-secrets.ps1
```

すでに `plugins/DiscordSRV/config.yml` に BotToken / Channels を手で入れ済みなら、このスクリプトはスキップしてよい。

**重要:** Bot token がチャットやログに出たら、Developer Portal で **Reset Token** してから新 token を入れ直す。

### 4. 再起動してリンク

1. `start.bat` で起動
2. 参加（`link-grace-seconds=120` のあいだにリンク）
3. ゲーム内 `/discord link` → Discord 側で完了
4. `/fugudiscord status` で `youLinked=true` を確認
5. MC ↔ Discord 双方向チャットを確認
6. TAB: `/papi parse me %fugudiscord_presence%` → Tab リストに `[online|unknown|…]`
7. 任意: `/fugudiscord presence set online` で表示更新を確認

### 5. 証拠

`distribution/spikes/evidence/s4-discord/` に boot ログ抜粋と `/fugudiscord status` 結果を残す。

## TAB / PlaceholderAPI

- Stage が `PlaceholderAPI-2.12.3.jar` と `TAB.v6.1.0.jar` を載せる
- Hub が `%fugudiscord_presence%` を登録
- `plugins/TAB/groups.yml` が無いときだけ seed（`%fugudiscord_presence%` 付き）をコピー
- 既存 `groups.yml` がある場合は `_DEFAULT_.tabprefix` に `&8[&b%fugudiscord_presence%&8] ` を手で足すか、一度リネームして再 stage

## トラブル

| 症状 | 確認 |
|------|------|
| Bot offline | Token / Intent |
| チャット片方向だけ | Channels.global ID、bot のチャンネル権限 |
| すぐキック | `/discord link` を grace 内に完了。一時的に `link-required: false` |
| Hub が allowlist | DiscordSRV が enable されていない |
| TAB に presence が出ない | PAPI/TAB 起動順、`/papi list` に fugudiscord、groups.yml の placeholder |

# S5 友達テスト — 接続とコマンド

更新: 2026-08-08  
ランタイム: `C:\Users\12100f\Desktop\26.2`  
前提: **友達もコマンドを叩いて確認する**（OP 権限を渡す想定）

## 接続

| 誰 | アドレス |
|----|----------|
| 同じ家の Wi‑Fi / 有線 | `192.168.11.10:25565` |
| 外の友達（推奨） | **`atoms-buy.tun.ply.gg`**（playit・Japan・友達は導入不要） |
| 外の友達（任意） | Tailscale → `100.83.252.38:25565`（友達もアプリ＋招待が必要） |
| 公開IP直 | ~~`183.180.185.8:25565`~~ **不可（CGNAT）** |

- `online-mode=true` → 正規 Microsoft アカウント必須
- Discord リンクは一時オフ（`link-required=false`）

### playit.gg（鯖側だけ・推奨）— **稼働中 2026-08-08**

公開アドレス: **`atoms-buy.tun.ply.gg`**（リージョン Japan）  
トンネル名: `minecraft` / ローカル想定: `127.0.0.1:25565`

**Agents に Download しか無いのは初回の話。** いまは claim 済み。

運用:
1. スタートメニュー／トレイの **Playit.gg** を常駐
2. MC は `Desktop\26.2\start.bat`
3. 友達には **`atoms-buy.tun.ply.gg`** を共有（ポート省略でOKなことが多い）
4. Origin を変えたら [Tunnels](https://playit.gg/account/tunnels) の Overview / Origin Configuration を確認

---

## 起動前（ホスト）

1. `/stop`（必要なら）
2. **`plugins/FuguSpikeJobs.jar` を削除**（残っていると二重観測。S5-3 では不要）
3. playit エージェント起動（上記）＋トンネル作成済みであること
4. `start.bat`
5. `/plugins` で確認:
   - あるべき: `FuguCore`, `FuguJobsBridge`, `Jobs`, `LuckPerms`, `AxMinions`, `FuguMobBridge`, `LevelledMobs`, …
   - **あってはいけない**: `FuguSpikeJobs`

---

## 友達用コマンドシート（共有用）

いちばん楽: **`/menu`**（クリックで全部）。下は同じことのチャット版。

OP なら全部使える。順番どおりで OK。

### A. 自分の状態

```text
/fugu balance
/fugu status
```

期待: `economyActive=true`、`currencyService=FuguCore`、残高が数字で出る。

### B. Jobs → 給料が Core に入る（S5-3 本命）

```text
/jobs browse
/jobs join Woodcutter
```

（木を数本切る）

```text
/fugujobs
/fugu balance
```

期待:
- `/fugujobs` に `OK player=<名前> minor=... operation=...`
- 残高が作業前より **増える**
- `DROP missing-services` が出ないこと

### C. AxMinions（S5-4・seller は触らない）

ホストが先に配布してもよい:

```text
/axminions give <プレイヤー名> lumber 1 1
```

友達側:
1. 頭を木の近くに設置
2. 斧をミニオンに渡す
3. 木が切れる／アイテムが増えることを確認
4. **ミニオンだけ動かして** `/fugujobs` → **新しい OK が増えない**（お金はミニオンから出ない＝正しい）
5. 自分が木を切ると `/fugujobs` と `/fugu balance` が増える
6. **seller タイプは使わない**（将来の課金用。いまは無効）

詳細マトリクス: [S5-4-AXMINIONS.md](S5-4-AXMINIONS.md)

### D. Discord（任意）

```text
/discord link
/fugudiscord status
```

リンク必須はオフなので未リンクでもキックされない。

### E. やってほしくないこと

- `/axminions give … seller`
- サーバ停止・`op` 付与・プラグイン無効化（ホスト以外）
- `FuguSpikeJobs` 関連コマンド（もう使わない）

---

## ホスト確認（友達が遊んでいる間）

| 見るもの | OK |
|----------|----|
| コンソール | `[FuguJobsBridge] jobs_pay OK …` |
| 友達の `/fugujobs` | `OK` 行 |
| 友達の `/fugu balance` | 増加 |
| コンソールに `DROP missing-services` | **無い** |

証拠メモ: プレイヤー名、before/after 残高、`operation=` UUID。
ervices` | **無い** |

証拠メモ: プレイヤー名、before/after 残高、`operation=` UUID。

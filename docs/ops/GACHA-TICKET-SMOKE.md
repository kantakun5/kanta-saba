# ガチャチケット（D-026〜031）スモーク

対象: `FuguGacha` + `FuguCore` ticket item  
前提: Controller `ACTIVE`、フル再起動、`-StageNext` で FuguGacha stage

## 動き

| 項目 | 内容 |
|------|------|
| 発動 | メインハンドで ticket を **右クリック**、または `/gacha pull`（coin） |
| 消費 | ticket ×1 / coin hold→capture |
| 結果 | **条件付き抽選** item→enchant→level帯（D-027/028）。開封後 **再抽選1回**（全部 or リール1本・固定coin）。受け取り後 **無料スピン** 抽選 |
| UX | **浮遊3Dアイテム＋大きな文字の3段階開示**（① アイテム→② エンチャント→③ レベル溜め→結果。結果はサーバ先確定・`sessions.yml` 耐久、チェストUIなし）→ チャット下部のクリックボタン `[ 受け取る ]` / `[ 再抽選 ]` で付与・再抽選。切断・再起動後は `/gacha resume` |
| 満杯 | 地面ドロップなし → **pending** → `/gacha claim` |
| 供給 | `/gacha buy [1-5]` Common 100 coin・日次5枚（Tokyo 02:00）／チェスト open で独立％ドロップ／釣りは 1/50＋宝釣り |
| クラフト | 作業台 **同レア9枚→1ランク上** / **1枚→9ランク下**。**かんたもりもり×9 → 極上**（実物リターン） |
| 極上 | 開封はエンチャガチャと別。**0.0001%** 当たり → 仮景品抽選（Nitro/Amazon3000/旅行券/SSD）。ハズレは演出のみ。当選は `gokujo-wins.yml` + `/gacha gokujo list\|fulfill` |
| 見た目 | レア別 CustomModelData + `resourcepacks/FuguGachaTickets.zip`（`-StageNext` で stage）。26.2 は `assets/minecraft/items/paper.json`（min/max_format 88）必須。zip は `/` 区切り必須（`Compress-Archive` 禁止） |
| レア | 10段（Dirt→Poteto→Common→Uncommon→Rare→Epic→Ultimate→Legendary→God→かんたもりもり） |
| 釣り | `CAUGHT_FISH` で **1/50** ゲート。開水域の **宝釣り** で上昇し、**Lv2048でゲート20%**。当たり時は D-030 重みでレア1枚（Nether/End=END重み）。ダート絶対は通常 **11.26%** / Nether・End **11.67%** |
| Creative | 拒否 |
| 満杯 | **空きスロット必須**（無いと開封不可）。景品が収まらない場合のみ pending → `/gacha claim` |

## 手順 — ticket 右クリック

1. stage: `distribution/scripts/stage-prod-26.2.ps1 -StageNext`（少なくとも FuguGacha + Core）
2. Paper フル再起動
3. ticket が無いとき（OP）: `/gacha ticket give common 5`
4. メインハンドに持って右クリック（空中でも可）
5. 大きな文字3段階開示＋浮遊3Dアイテム（`reel-gui-enabled: true`、チェストUIなし）→ チャット下部の `[ 受け取る ]` で確定付与（`[ 再抽選 ]` も可）

## リソースパック（テクスチャ）

1. `-StageNext` で `resourcepacks/FuguGachaTickets.zip` がサーバ直下にコピーされる
2. **FuguGacha が port 8165 で zip を配信し、join 時に自動 prompt**
3. LAN 外（playit 等）では `plugins/FuguGacha/config.yml` の `ticket-resource-pack.public-base-url` をトンネル URL に設定（本番コピーは `distribution/configs/FuguGacha/prod-public-base-url.txt` を stage 時に自動反映）
4. `/gacha resourcepack` — 配信 URL / SHA1 確認、`/gacha resourcepack resend` — 再送
5. `/gacha ticket give legendary 1` で紙がレア別チケット絵になること

**テクスチャが紙のまま**: ログの URL が `192.168.x.x` なら playit 向け `public-base-url` 未設定。`/gacha resourcepack` で URL 確認 → 再起動 → `resend`。

## 手順 — shop / pending / chest / resume

1. `/gacha buy 1` — 100 coin、日次上限内で Common ticket
2. インベ満杯で pull → `/gacha claim` で回収（Core mailbox とは別）
3. ダンジョン等の宝箱（**自分で置いたチェストは対象外**）を初めて開ける → `[gacha] 宝箱抽選` 表示＋低確率 ticket（同一宝箱はプレイヤーごとに1回）
     - 当たり時のみ追加で `宝箱チケット …`（D-030 本番値）
    - 通常: Dirt15.0 / Poteto7.0 / Common3.0 / Uncommon1.2 / Rare0.30 / Epic0.09 / Ultimate0.03 / Legendary0.008 / God0.0025 / かんたもりもり0.0009 %
    - END: Dirt25.0 / Poteto10.0 / Common5.0 / Uncommon2.0 / Rare0.60 / Epic0.18 / Ultimate0.06 / Legendary0.01 / God0.0030 / かんたもりもり0.0010 %
   - 以前の claim 記録はリセット済み（同じ宝箱でも再テスト可）
4. 抽選中切断 → 再ログイン後 `/gacha resume`
5. リール中（または未受取 session あり）に `/stop` → Paper 再起動 → join で案内 → `/gacha resume` で **同一結果**（`plugins/FuguGacha/sessions.yml`）

## 手順 — チケット合成（9→1 / 1→9）

1. **合成**: `/gacha ticket give dirt 9` → 3×3 同レア → 1ランク上
2. **分解**: `/gacha ticket give rare 1` → 作業台に **1枚だけ** 置く → 1ランク下×9
3. **極上**: `/gacha ticket give morimori 9` → 3×3 → 極上×1（暫定テクスチャ=レジェンダリー流用 CMD 10011）
4. 普通の紙・レア混在・Dirt分解・極上9枚合成 → 結果なし
5. **Epic以上** を釣り/宝箱/合成/ give で入手 → タイトル＋連続音＋パーティクル演出

## 手順 — 極上ガチャ（実物）

1. `/gacha ticket give gokujo 1` → 右クリック
2. 通常は **ハズレ**（0.0001%以外）。検証時のみ config `gokujo.debug-always-hit: true`（本番は必ず false）
3. 当選時: 全鯖ブロードキャスト + OP通知 + claimId。発送後 `/gacha gokujo fulfill <claimId>`
4. `/gacha gokujo list` / `/gacha odds` で景品表確認

## `/gacha odds`

条件付き抽選（item→enchant→level）の説明が出ること。

## PASS

- coin 残高が ticket 経路では減らない（`/gacha buy` / coin pull は減る）
- ticket 1枚消費
- 満杯時に地面ドロップしない
- GUI または resume で結果が1回だけ付与される
- 再起動後も未受取 session が `/gacha resume` で同じ景品を受け取れる（二重付与なし）

## LIVE（履歴）

- `kanntakun05`: Survival + ブロック向き右クリック → `チケット COMMON → 結果: Common → COAL` **PASS（2026-08-09）**
- 空中右クリックが効かない件 → main-hand 直読み + `ignoreCancelled=false` で修正
- give + 再検証: COMMON×複数 → Rare/Uncommon/Common 混在 **PASS（2026-08-09）**
- level帯 + item×enchant thin **PASS（2026-08-10）** → [GACHA-LEVEL-BAND-SMOKE.md](GACHA-LEVEL-BAND-SMOKE.md)
- shop / chest / reel / pending / conditional: **コード完了（2026-08-10）**
- 宝箱: 開閉連打対策 + 置いたチェスト除外 + D-030 確率復帰 — **抽選メッセージ LIVE PASS（2026-08-11 END）**
- 本番反映先: `Desktop\26.2 - コピー`（プレイヤーDB非同期）

## 触ってよい / まだ仮

- **触ってよい**: ticket 右クリック、`/gacha buy|claim|resume|odds|pull`
- **まだ仮**: 協力ハント ticket、Legendary 入手経路、Efficiency の掘削速度完全再現、全 enchant 網羅

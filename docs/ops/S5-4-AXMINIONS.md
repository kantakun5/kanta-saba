# S5-4 — AxMinions 基本縦スライス（LIVE）

親: [S5-JOBS-AXMINIONS.md](../progress/S5-JOBS-AXMINIONS.md)  
方針: **配置・作業・linked chest**。seller / ミニオン課金は後phase（ユーザー方針: 将来は稼いでよい）。

## 前提

- `seller.yml` が無いこと（あるのは `seller.yml.disabled-mvp` だけ）
- `FuguJobsBridge` 有効、`FuguSpikeJobs` なし
- 友達テスト可（OP 渡し想定）→ [S5-FRIEND-SMOKE.md](S5-FRIEND-SMOKE.md)

## LIVE マトリクス（必須）

| ID | 手順 | 期待 |
|----|------|------|
| A1 | `/axminions give <player> lumber 1 1` → 設置 → 斧を渡す | 木が切れる／アイテムが増える |
| A2 | ミニオン作業中に **自分は何もしない** → `/fugujobs` | **新しい OK が増えない**（Jobs 非二重） |
| A3 | 自分が Woodcutter で木を切る → `/fugujobs` + `/fugu balance` | OK が増え、残高が増える |
| A4 | `/axminions give … seller` または seller 頭を設置 | **拒否**（`Fugu MVP: seller minion is disabled`） |

## seller 無効化の注意

AxMinions は起動時に jar から `seller.yml` を**再生成**する。ファイルを消す／リネームするだけでは足りない。

S5-4 のハードゲート:
- `FuguJobsBridge` の `AxSellerDenyListener`（give / place を cancel）
- 補助: `place-permissions: true`（`axminions.place.seller` を渡さない）

既に置いた seller は **壊して回収**すること。

任意: miner / farmer も A1 相当だけ。

## お金の整理（混乱防止）

| いま | 将来（後phase） |
|------|----------------|
| プレイヤー Jobs → `jobs_pay` → Core | 同じ |
| ミニオン → **アイテムのみ** | seller Bridge / `MINION_SELL` で台帳へ（設計後） |
| upgrade の Money 表示 | コスト。MVP は `requirements.money: 0` 推奨 |

## 証拠に残すもの

- A1〜A4 の結果（スクショ or チャット）
- `plugins/AxMinions/minions/` に `seller.yml` が無いこと
- 証拠 JSON: `distribution/spikes/evidence/s5-jobs-axminions/s5-4-*.json`

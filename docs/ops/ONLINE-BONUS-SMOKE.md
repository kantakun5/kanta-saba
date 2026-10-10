# 連続接続ボーナススモーク（D-025 / D-056）

対象: `FuguCore` `/onlinebonus`  
前提: Controller `ACTIVE`、フル再起動

## 動き

| 項目 | 内容 |
|------|------|
| 計測 | 連続オンライン。**切断でタイマー即リセット**（pendingは残る） |
| 15分ごと | pending +1 → claimで **150 coin**（`15000` minor） |
| 60分ごと | pending +1 → claimで **Common ticket**（15分枠も同時に立つ） |
| 日次cap | base 8/4、upgrade段で最大 16/8（累計20hごと） |
| Claim | `/onlinebonus` GUI / `claim`（自動付与なし） |
| OP | `/onlinebonus smoke-credit` — 待たずに pending 加算 |

## 手順

1. stage FuguCore → Paper フル再起動
2. `/onlinebonus` で GUI（session / pending / cap）を確認
3. OP: `/onlinebonus smoke-credit` → pending が増える（GUI更新）
4. GUI「受け取る」または `/onlinebonus claim` → coin +（あれば）mailbox ticket
5. `/fugu claim` で ticket

## PASS

- `/onlinebonus` でチェストGUIが開く
- smoke-credit → claim で +150.00 coin
- 再 claim で NONE
- 切断後 session が 0 に戻る（pending は残っていれば claim 可）

## LIVE

- `/onlinebonus` 表示: period / session / 次の15分 / cap 8/4 / upgrade0 → **PASS（2026-08-09）**（テキスト）
- `smoke-credit` → claim → **+150.00 coin + Common ticket**、今日 1/8・1/4 → **PASS（2026-08-09）**
- GUI（DEF-022 thin）→ **PASS（2026-08-10）**（claim 15×8/+1200 · 60×4 Common、今日 cap 満杯）

### 注意（混乱しやすいところ）

- `smoke-credit` は **待たずに pending を足す OP 用**。session が4分でも 15/60 枠が立つのは仕様（本番は実時間で溜まる）
- **累計接続 h** は切断時に加算（接続中は session のみ増える）

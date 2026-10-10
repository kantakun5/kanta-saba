# デイリーチャレンジスモーク（D-033 MVP）

対象: `FuguCore` `/daily`  
前提: Controller `ACTIVE`、フル再起動（V7 migration）

## 動き（薄い切片）

| 項目 | 内容 |
|------|------|
| 区切り | ログイン報酬と同じ Tokyo **02:00** |
| 枠 | 共同1（ブロック破壊64）+ 個人2（歩く/食べる/ダメから決定論抽選） |
| Claim | `/daily claim`（自動付与なし） |
| 報酬 | 共同: 50 coin + Common / 個人各: 30 coin / 3件: Uncommon |
| OP | `/daily smoke-complete [shared\|personal1\|personal2\|all]` |

## 手順

1. stage FuguCore → Paper フル再起動
2. `/daily` で period・3枠・進捗を確認
3. OP: `/daily smoke-complete all`
4. `/daily claim` → 110 coin + Common + Uncommon（mailbox）
5. `/fugu claim` で ticket
6. 再 claim → 受け取りなし

## PASS

- status に共同・個人1・個人2が出る
- smoke → claim で coin + ticket
- 再 claim で二重付与なし

## LIVE

- `/daily` 表示 + `smoke-complete` → claim（共同/個人/bonus）→ `/fugu claim` Common ticket → **PASS（2026-08-10）**
- ticket 使用（COMMON → Common/Uncommon 結果）確認済み

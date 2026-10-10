# ログイン報酬スモーク（D-032 / D-050 / D-030）

対象: `FuguCore` `/loginreward`  
前提: Controller `ACTIVE`、Paper フル再起動（`/reload` 不可）

## 何が動くか

| 項目 | 内容 |
|------|------|
| 日区切り | `Asia/Tokyo` **02:00** |
| Join | 当日 period を **open** するだけ（自動付与しない） |
| Claim | `/loginreward` **お知らせGUI** / `claim` / `claim all` |
| バックログ | open 済み・未claim を最大 **90日** |
| 付与（D-030） | **Common ticket×1** 必須 + 独立 **10% Uncommon×1**（coinなし） |
| マイルストーン | 累計 **7→Rare** / **30→Epic**（各1回） |
| Delivery | mailbox → `/fugu claim` で PAPER ticket（PDC `fugu:gacha_ticket_*`） |
| OP | `/loginreward smoke-uncommon` / `smoke-milestone [7\|30]` |

## 手順

1. stage: `distribution/scripts/stage-prod-26.2.ps1`
2. Paper **フル再起動**
3. **今日すでに claim 済み**なら、別アカウントか `login_reward_claims` の該当行を削除
4. 参加 → ヒント → `/loginreward claim`
5. `/fugu claim` ×1（または Uncommon 付きなら ×2）→ PAPER ticket
6. OP: 未claim期間で `/loginreward smoke-uncommon` → Common+Uncommon
7. OP マイルストーン: `/loginreward smoke-milestone 7` → Rare mailbox
8. **`/fugu mailbox`** で `gacha_ticket_rare` が並んでいるか確認 → `/fugu claim` を繰り返し（**FIFO**: 古い Common/Uncommon が先に出る）

## PASS 条件

- join だけでは ticket / coin が増えない
- claim で Common ticket mailbox、二重 claim 不可
- smoke-uncommon で Uncommon も mailbox
- smoke-milestone 7 で Rare、30 で Epic（各1回）
- item 表示名に「ガチャチケット Common/Uncommon/Rare/Epic」
- ※ `/fugu claim` 1回目が Rare 以外でも、mailbox に Rare が残っていれば OK（FIFO）

## LIVE

### 2026-08-09（coin+diamond 切片）

- `kantatest`: claim all +1.00 coin → PASS（旧仕様）

### D-030 ticket（再検証）

- `kanntakun05`: `/fugu claim` → payload `fugu:gacha_ticket_common` / CLAIMED / FULFILLED / physicalDelivered=true → **PASS（2026-08-09）**
- claim mid-crash の CLAIMING 残留 → resume + Adventure ticket item で修復済み
- お知らせGUI `/loginreward` 表示確認 → **PASS（2026-08-09）**

### マイルストーン

- `smoke-milestone 7` → Rare×1 / status Rare7受取済、mailbox に `fugu:gacha_ticket_rare` → **PASS（2026-08-10）**
  - 先に出た Common/Uncommon は mailbox FIFO（古い entitlement）

## まだ後詰め

- お知らせ GUI 見た目細部（DEF-002）

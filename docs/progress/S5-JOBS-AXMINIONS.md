# S5 — Jobs Reborn + AxMinions（進捗）

更新: 2026-08-08  
状態: **S5 CLOSED PASS → S6 入口**  
親ロードマップ: [S5-S10-IMPLEMENTATION.md](S5-S10-IMPLEMENTATION.md)  
ゲート原文: [ROADMAP-S4-S10.md](../ROADMAP-S4-S10.md) §S5

## Outcome

Jobs の通貨支払いを Fugu 台帳へ一本化し、seller なしの AxMinions 基本体験を安全に有効化する。

## Entry（着手条件）

| 条件 | 状態 |
|------|------|
| S4 LIVE PASS を証拠から追跡できる | **PASS**（`distribution/spikes/evidence/s4-discord/`） |
| Jobs/AxMinions MVP は D-020〜D-022 どおり（seller なし） | **方針固定** |
| 本番で未検証 artifact を許可しない | **方針固定**（S5-1 で SHA pin） |

## Exit（本番有効化条件）

- Jobs MONEY 経路は Fugu SOURCE posting のみ、operation ID 追跡可
- AxMinions seller 無効、ミニオン作業は Jobs へ二重支払いしない
- main thread 上で DB COMMIT / Future を待たない
- restart / backpressure / 依存停止 / backup·restore の証拠
- BOM・manifest・STATUS が一致

## Deferred（別相談）

- 支払額、上限、税率、報酬倍率
- **seller / ミニオン課金**（ユーザー方針: 将来は稼いでよい。S5 MVP では無効のまま → 後phase Bridge）
- Governor 連携、高度 upgrade、offline simulation
- queue 容量、timeout 等の具体値

## フェーズ進捗

| ID | 内容 | 状態 |
|----|------|------|
| S5-0 | 基準線とスコープ固定 | **済**（2026-08-04） |
| S5-1 | 外部製品互換 spike | **CLOSED PASS**（2026-08-06） |
| S5-2 | Core / Bridge 共通基盤（非同期 API） | **CLOSED PASS**（2026-08-06） |
| S5-3 | Jobs 縦スライス | **CLOSED PASS**（2026-08-07） |
| S5-4 | AxMinions 基本縦スライス | **CLOSED PASS**（2026-08-07） |
| S5-5 | 統合・復旧・本番 gate | **CLOSED PASS**（2026-08-08） |

## S5-0 成果物

### 1. 証拠索引

| id | 内容 |
|----|------|
| `s4-discord/` | S4 LIVE PASS（前提） |
| `s5-jobs-axminions/` | 本 Stage の証拠置き場（作成） |
| `s5-jobs-axminions/s5-0-baseline-2026-08-04.json` | 本基準線スナップショット |

### 2. Stateful store / rollback 分類（暫定）

| 製品 | 想定 state | backup epoch 参加 | rollback |
|------|------------|-------------------|----------|
| Jobs Reborn | Jobs DB / 設定 | **要**（S5-1 でパス実測） | irreversible 相当として一式 restore |
| CMILib | 設定・依存 jar | 設定のみ／製品依存 | Jobs と同時 pin |
| AxMinions | ミニオン配置・進捗 | **要**（S5-1 でパス実測） | irreversible 相当 |
| FuguCore | SQLite ledger | 既存どおり必須 | 既存 |
| FuguJobsBridge | 状態を持たない（予定） | なし | jar 差し替えのみ |

### 3. S6〜S10 / D-022 対応

| 後続 | S5 からの引き継ぎ |
|------|-------------------|
| S6 | 非同期 Core API・Bridge 境界が運用実証済みであること |
| S7+ | entitlement / SOURCE posting 契約の再利用 |
| D-022 | Fabric・dual approval・完全 FSM は S5 有効化の必須条件にしない（不足時は薄いまま文書化） |

## S5-1 boot 観測（2026-08-05）

証拠: `distribution/spikes/evidence/s5-jobs-axminions/s5-1-boot-observations-2026-08-05.json`

10 プラグイン同時 load は成功。重要な所見:

| id | 種別 | 要点 |
|----|------|------|
| F1 | info | AxMinions が 1.0.19 と名乗るのは upstream の plugin.yml bump 漏れ。SHA は 1.0.20 pin と一致 |
| F2 | **blocker** | Jobs の MONEY は Vault→FuguCore で D-017 fail-closed。給料が落ちない → S5-2 Bridge が必須という裏付け |
| F3 | warn | Vault permission provider 不在 → **LuckPerms 5.5.65 を pin して採用**（2026-08-05 決定） |
| F4 | warn | S4 seed の `customtagname` が TAB 6.1.0 に無い property → 配布側・実機とも修正済み |
| F5 | warn | TAB の GROUPS ソートは permission plugin 前提。F3 の LuckPerms 採用で解消 |
| F6 | warn | online-mode=true 化で UUID 変更 → **リセット受容**（2026-08-05 決定）。identity registry は discord principal 経由で同一 person に自己修復、Core 残高のみゼロから |
| F7 | info | AxMinions の root は `axminions`（別名 `minion` / `minions`）。単体では不完全でサブコマンド必須 |
| F8 | info | CMILib / Paper の更新通知は pin 運用のため据え置き |

## S5-1 支払い経路実測（2026-08-06）

証拠: `distribution/spikes/evidence/s5-jobs-axminions/s5-1-payment-path-2026-08-06.json`

| 項目 | 結果 |
|------|------|
| JobsPaymentEvent | **捕捉**（money 合計 ≈ 8.08、cancelled=false） |
| `/fugu balance` | **2.00 → 2.00**（増えない） |
| F2 | **実測確定** — S5-2 Bridge 必須 |

## S5-1 クローズ（2026-08-06）

証拠索引: `s5-1-close-2026-08-06.json`

| 完了条件 | 結果 |
|----------|------|
| 同時起動・停止 smoke | **PASS** |
| JobsPaymentEvent 実測 | **PASS**（event 有・残高不変） |
| artifact SHA pin | **PASS** |
| AxMinions seller 非使用 | **PASS**（lumber 配置・作業 OK） |
| state パス記録 | Jobs=`plugins/Jobs/jobs.sqlite.db` / AxMinions=`plugins/AxMinions/data.mv.db` |

## S5-2 実装（2026-08-06）

証拠: `distribution/spikes/evidence/s5-jobs-axminions/s5-2-unit-2026-08-06.json`

| 項目 | 結果 |
|------|------|
| `CurrencyService.postSourceRewardAsync` | **済**（`SingleWriterSqliteEngine.submit`、COMMIT 後に完了） |
| `reason` を payload_hash に含める | **済**（`jobs_pay` / `s5_2_probe` 等） |
| queue-full fail-closed | **unit PASS** |
| Bukkit `CurrencyService` 登録 | **済**（`CurrencyServiceRegistrar`） |
| LIVE probe | **PASS** — `/fugu asyncreward 1.00` → 2.00→3.00、operation=`bcaf1df6-dbec-44ce-b1e6-aa75dce1edf2` |

## S5-2 クローズ（2026-08-06）

証拠索引: `s5-2-close-2026-08-06.json`（unit + live）

| 完了条件 | 結果 |
|----------|------|
| async commit / idempotency / queue-full | **PASS** |
| LIVE balance↑ + operation id | **PASS** |
| CurrencyService 可視 | **PASS**（`currencyService=FuguCore`） |

## 次アクション

1. **S6** — Market / QuickShop（または代替看板ショップ）  
2. S5 deferred: seller / ミニオン課金、金額・税、Governor

## S5 クローズ（2026-08-08）

証拠: `s5-close-2026-08-08.json` / `s5-5-live-2026-08-08.json`

| Gate | 結果 |
|------|------|
| Jobs → Core SOURCE + operation id | **PASS** |
| seller 無効・Jobs 非二重 | **PASS** |
| async / SHA pin / backup 分類 | **PASS** |
| R1 restart | **PASS**（スクショ + 運用確認） |
| R2 Bridge 停止 fail-closed | **PASS**（運用確認・数値は未記録） |

## S5-5 offline（2026-08-07）

証拠: `s5-5-offline-2026-08-07.json`

| 項目 | 結果 |
|------|------|
| SHA pin 再検証 | **PASS**（Jobs/CMILib/AxMinions/LuckPerms） |
| backpressure unit | **PASS** |
| backup パス分類 | **PASS** |
| 証拠索引 | S5-0〜S5-4 一覧化 |
| restart / 依存停止 | **LIVE 待ち** |

## S5-4 クローズ（2026-08-07）

証拠: `s5-4-close-2026-08-07.json` / `s5-4-live-2026-08-07.json`

| ID | 結果 |
|----|------|
| A1 lumber 設置 | **PASS**（友達 `poterian0818`） |
| A2 ミニオンのみ → jobs_pay なし | **PASS**（`no jobs_pay posts yet`） |
| A3 プレイヤー Jobs | **PASS**（先行 LIVE） |
| A4 seller 拒否 | **PASS**（`blocked seller place`） |

証拠: `s5-3-close-2026-08-07.json` / `s5-3-live-2026-08-07.json`

| 項目 | 結果 |
|------|------|
| tester | **poterian0818**（友達） |
| `/fugujobs` | **OK** ×2（minor 300+100、operation 付き） |
| balance | **1.00 → 5.00** |
| `DROP missing-services` | **なし**（thin jar 修正後） |
| FuguSpikeJobs | **なし** |

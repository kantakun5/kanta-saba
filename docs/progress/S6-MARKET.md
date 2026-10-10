# S6 — Market / QuickShop（進捗）

更新: 2026-08-09  
状態: **CLOSED PASS（S6-F offline close + S6-0 LIVE）**  
親ロードマップ: [S5-S10-IMPLEMENTATION.md](S5-S10-IMPLEMENTATION.md)  
いまの位置: [STATUS.md](../STATUS.md) / [ROUTE-VS-NOW.md](ROUTE-VS-NOW.md)  
ゲート原文: [ROADMAP-S4-S10.md](../ROADMAP-S4-S10.md) §S6

## Outcome

プレイヤー間の資金移動を Core 台帳の hold / capture / release / transfer に一本化し、その上に **自作看板・チェスト shop（D-006 Fallback）** を載せる。QuickShop-Hikari は Paper 26.2 で不採用。

D-006 解釈: QS 公開 API / UX が 26.2 で使えないため、設計どおり **自作看板・チェスト shop** に切替（原文: `plans/10-OPEN-QUESTIONS.md`）。

## Entry（着手条件）

| 条件 | 状態 |
|------|------|
| S5 CLOSED PASS | **PASS**（`s5-close-2026-08-08.json`） |
| 非同期 Core API・Bridge 境界が運用実証済み | **PASS**（JobsBridge） |
| 金額・税率・製品選定は deferred のまま着手可 | **方針固定** |

## Exit（本番有効化条件）

- Escrow / hold-capture が Core 経由（Vault sync 決済なし）
- quote identity + cancel/refund 経路と operation status replay
- price oracle は投影のみ（ledger 正本にしない）
- shop schema が platform manifest / backup epoch に分類済み
- buy/sell/cancel 黄金経路 LIVE

## Deferred（別相談）

- 税率・手数料・Governor
- 自作 shop UX・在庫モデル詳細（S6-F 以降で固定）
- item entitlement 同梱 capture（ショップ商品）
- オークション・直接取引 GUI
- quote expiry 強制・escrow 強制解放（D-019）
- 価格 oracle — **LIVE PASS 2026-08-09**（`/fugushop create oracle`）→ [ops/S6-F-SIGN-SHOP.md](../ops/S6-F-SIGN-SHOP.md) / [s6-oracle-live-2026-08-09.json](../../distribution/spikes/evidence/s6-market/s6-oracle-live-2026-08-09.json)

## フェーズ進捗

| ID | 内容 | 状態 |
|----|------|------|
| S6-0 | 共通 transfer / hold / capture | **CLOSED PASS**（2026-08-08） |
| S6-1 | QuickShop-Hikari 互換 spike | **CLOSED Fallback（2026-08-08）** |
| S6-2 | ~~FuguQuickShopBridge~~ | **キャンセル**（QS 不採用） |
| S6-F | 自作看板・チェスト shop（D-006） | **CLOSED** — [ops/S6-F-SIGN-SHOP.md](../ops/S6-F-SIGN-SHOP.md) |
| S6-3 | buy/sell/cancel 黄金経路 | **CLOSED**（看板左クリック購入パス + offline） |
| S6-4 | shop DB backup epoch + restore | **CLOSED**（`plugins/FuguSignShop/shops.yml`） |
| S6-5 | 統合・復旧・本番 gate | **CLOSED PASS**（`s6-close-2026-08-09.json`） |

## S6-0 成果物

### 1. 証拠索引

| id | 内容 |
|----|------|
| `s5-jobs-axminions/s5-close-2026-08-08.json` | S5 前提 |
| `s6-market/` | 本 Stage の証拠置き場 |
| `s6-market/s6-0-baseline-2026-08-08.json` | 本基準線 |
| `s6-market/s6-0-offline-2026-08-08.json` | unit + API offline PASS |

### 2. S6-0 Exit（プリミティブ）

| 条件 | 証拠 |
|------|------|
| hold → capture（buyer 減・seller 増） | unit |
| hold → release（buyer 復帰） | unit |
| idempotency replay | unit |
| stale epoch / 非 ACTIVE fail-closed | unit |
| async（COMMIT 待ちなし） | unit |
| OP probe `/fugu hold|capture|release|transfer` | LIVE 推奨 |

### 3. Stateful store（暫定・S6-1 で更新）

| 製品 | 想定 state | backup epoch | 備考 |
|------|------------|--------------|------|
| FuguCore | SQLite ledger + holds | 必須 | V2 schema |
| QuickShop-Hikari | 店舗 DB（不採用） | 本番 BOM から外す | LIVE Fallback |
| Fugu 自作 shop | `plugins/FuguSignShop/shops.yml` | 必須 | S6-F |

## 次アクション

1. （任意）友達 LIVE F2–F5 — [ops/S6-F-SIGN-SHOP.md](../ops/S6-F-SIGN-SHOP.md)
2. 本番 stage: `-StageS5 -StageS6F -StageNext`
3. LIVE から QS jar 除去済み（`QuickShop-Hikari.bak-s6-1-fallback/`）

## S6 CLOSED（2026-08-09）

証拠: `s6-close-2026-08-09.json` / `s6-f-offline-close-2026-08-09.json`

| 項目 | 結果 |
|------|------|
| 決済プリミティブ | S6-0 LIVE PASS |
| 看板購入パス | hold→在庫→capture / 失敗時 release |
| shop state | `shops.yml` backup epoch 必須 |
| 友達 F2–F5 LIVE | **任意フォロー**（offline で経路検証済） |

## S6-F baseline（2026-08-08）

証拠: `s6-f-baseline-2026-08-08.json`

| 項目 | 結果 |
|------|------|
| `fugu-sign-shop` / `FuguSignShop.jar` | 実装 |
| stage `-StageS6F` | 配線 |
| QS 除去 | LIVE jars 削除 + bak |
| F1–F5 | **F1 LIVE PASS** / F2–F5 offline PASS（2026-08-09）。友達 LIVE 任意 |

## S6-1 CLOSED Fallback（2026-08-08）

証拠: `s6-1-live-fallback-2026-08-08.json` · ops: [S6-1-QUICKSHOP-SPIKE.md](../ops/S6-1-QUICKSHOP-SPIKE.md)

| Gate | 結果 |
|------|------|
| G1 enable | **PASS** |
| G2 決済前 cancel | **FAIL**（購入経路が使えない） |
| G3 shop ID 安定 | **INCONCLUSIVE** |
| G4 shop/item/qty trace | **FAIL** |
| G5 cancel 後残高不変 | **FAIL** |
| G6 stateful パス | **PASS**（`plugins/QuickShop-Hikari/`） |
| **判定** | **Fallback** → 自作 shop。S6-2 QuickShop Bridge はしない |

原因要約: チャット CONTROL_PANEL はヘッダのみ空。GUI は `SemverException: 26.2.build.87` でクラッシュ。友達購入も不可。

## S6-1 offline（2026-08-08）

証拠: `s6-1-offline-2026-08-08.json` / `s6-1-baseline-2026-08-08.json`

| 項目 | 結果 |
|------|------|
| QuickShop-Hikari 6.2.0.11 pin | **PASS**（SHA lock） |
| `fugu-spike-quickshop` / `/fuguqs` | **PASS**（compile + stage） |
| stage `-StageS5 -StageS6` | **PASS** |
| G1–G6 LIVE / Adopt·Fallback | **Fallback 確定** |

## S6-0 クローズ（2026-08-08）

証拠: `s6-0-close-2026-08-08.json` / `s6-0-live-2026-08-08.json`

| Gate | 結果 |
|------|------|
| hold → capture（buyer→seller） | **PASS**（`kanntakun05`→`poterian0818` 1.00） |
| hold → release（buyer 復帰） | **PASS**（残高 26.72→27.72） |
| transfer | **PASS** |
| プレイヤー名 UX（UUID 不要） | **PASS** |
| unit offline | **PASS** |

## S6-0 offline（2026-08-08）

証拠: `s6-0-offline-2026-08-08.json`

| 項目 | 結果 |
|------|------|
| hold → capture | unit PASS |
| hold → release | unit PASS |
| transfer / idempotency / NSF / stale epoch | unit PASS |
| async hold/capture | unit PASS |
| schema V2 + MigrationRunner | 適用（in-memory + **V1→V2 file upgrade** unit） |
| `/fugu hold|capture|release|transfer` | 実装済・LIVE 待ち |

※ V2 初版の `DROP TABLE accounts` は writer TX 内で FK fail → 本番起動失敗。holds のみ追加に修正済み（2026-08-08）。
# 経済指標ワーカー（AI 価格提案ワーカー）現状調査メモ — 2026-12-20

- 作成: 2026-12-20 00:00 JST
- 作成者: 指揮官セッション（DeepSeek V4.1 Flash 1214）
- 基準: `main` `e7b1a2fa`（作業ツリー clean）
- 種別: ユーザー懸念「経済のところが気になる。特によくワーカーがダウンする経済指標？だっけ基準になるやつを変動させるやつが大丈夫か」に対する現行コード・運用実態調査。**実装・修正は未着手**（計画書作成前）。
- 保護対象非接触: 本番 `26.2 - コピー` はファイル一覧・ログ・設定値の読み取りのみ（書き込み・起動停止なし）。`secrets/`・API キー・`shared-secret` の値は表示していない。人 OP 名・ボット操作なし。

---

## 1. 結論（先に要点）

1. ユーザーの言う「経済指標を変動させるワーカー」は **`fugu-economy-proposal-worker`（FuguEconomyProposalWorker、127.0.0.1:8788）＝AI 価格提案ワーカー**と判断（要ユーザー確認）。
   - マクロ経済指標（総通貨供給量・ジニ係数・SINK/SOURCE 24h フロー・物価かご指数 `basketIndex`・プレイヤー数・カタログ価格＋取引フロー／保有量）を入力に、TypeSafe Jev（`jev-1.13.0`）で品目ごとの ±3% 価格提案を署名付きで返す。
   - 実際に価格（Oracle）を動かすのは `fugu-proposal-bridge` の検証・承認・`OracleApplier`→`PriceOracleService.apply` 経路。価格が変わると `/shop`・看板店・村人・物価かご指数（`basketIndex`）が変わる。
2. **リポジトリ上の既知欠陥が未修正のまま残っている**（B-222 監査 2026-12-11・Group 3 `#26`）:
   - `[G3-M26-01]` **P1**: `JsonMini` のネスト深さ制限なし再帰パース → 深い JSON で `StackOverflowError`、HTTP ハンドラが `catch (Exception)` のみで `Error` を捕捉せず応答ハング・スレッド死亡。
   - `[G3-M26-02]` **P1**: 保有量・取引高の未保護 `long` 加算オーバーフロー（`fugu-holdings` の `Long.MAX_VALUE` 飽和値が負数反転）＋ `metrics(json)` の単純 `indexOf` 抽出。
   - `[G3-M26-03]` **P2**: `--production` シークレット強度検査が Bridge の `ProposalSecretPolicy` と不一致、CLI 引数末尾欠落時の `ArrayIndexOutOfBoundsException`、停止時 `ExecutorService`/`HttpClient` 未クローズ。
   - 修正予定だった `B-226` の計画書は `docs/batches/` に存在せず、`git log -- fugu-economy-proposal-worker` でも `JsonMini` は B-058 以降、worker 全体は B-221-W1 以降の変更なし。**現行コードに欠陥が残存**（本メモで再確認）。
3. **検証スロットではワーカーが常駐していない**:
   - `slot-3` 23:50:55 / `slot-1` 23:42:49 の `logs/latest.log` に `[FuguProposalBridge] schedule skip: worker DOWN` を確認。Paper 起動 30 秒後の初回スケジュールで 8788 が応答しないため。
   - watchdog は予定タスク・プロセスとも稼働なし（`Get-ScheduledTask` に Fugu/watchdog 系 0 件、watchdog プロセス 0 件）。`watchdog-services.example.json` には `proposal-worker` 定義（`autoRestart: true`、`{{DEPLOYMENT_ID}}` 使用）があるが実運用に未適用。
4. **検証スロットの起動スクリプトと Bridge 設定の deployment-id が不一致**:
   - `slot-1/2/3` の `ai-worker/start-worker.bat` は `--deployment-id "deploy-s3-paper-26.2-87"` 固定（`stage-prod-26.2.ps1:1892` も固定文字列）。
   - 一方、`slot-1/2/3` の `plugins/FuguProposalBridge/config.yml` は `deployment-id: "19c1e5a24eb5dfcdf859133a0448e41ed69d0a1166086a2db63d740eb0270e92"`（64 hex・2026-12-15 16:52 更新）。
   - `ProposalVerifier.verify` は不一致を `BAD_DEPLOYMENT` で拒否する。したがって `start-worker.bat` で普通に起動すると提案が検証で落ちる。`live-test` の `ai-price` は Bridge config から deployment-id を読んで専用ポート 8791 で worker を起動するため通る（運用起動との差分）。
5. **本番 `26.2 - コピー` は現行経済スタックが動いていない旧スナップショット**:
   - ディレクトリ最終更新 2026-09-01、`logs/latest.log` は 2026-09-01 19:49 が最終、`ai-worker/FuguEconomyProposalWorker.jar` は 2026-08-11 の 31,163 B（Kimi 時代）。
   - `ai-worker/start-worker.bat` は `--kimi-key-file` を渡す旧形式で、現行 jar では unknown arg になる。
   - 127.0.0.1:8788 は接続不可、該当 java プロセスなし、Fugu/watchdog 系の予定タスクなし。
   - 本番設定 `plugins/FuguProposalBridge/config.yml` は `auto-apply-within-guardrail: true`・`require-dual-approve: true`・`bootstrap-until: 2026-08-12`（期限切れ）＝現行ルールでは 2 OP 承認待ち。deployment-id は `deploy-s3-paper-26.2-87`（旧）。
   - → 「本番で最近ワーカーが落ちている」状態ではなく、**本番全体が 9 月時点で停止したままの旧スナップショット**。触るにはその会話の明示 OK が必要。
6. **ワーカー自体は API 障害で落ちない設計**: Jev 呼び出し失敗時は heuristic へフォールバック（`--jev-required` 指定時を除く）。プロセスが落ちるのは起動失敗（ポート使用中・CLI 引数不正・production で開発シークレット・`--jev-required` でキーなし）や、上記 JsonMini の `StackOverflowError` のような `Error` 系。落ちても自動再起動する仕組みが現状の検証・本番環境にはない。

---

## 2. 現行の仕組み（コード確認）

### 2.1 経済指標 → 価格提案 → 価格反映

```
Core: AnonymousAggregateSnapshot（匿名集計）
  playerCount / totalSupplyMinor / gini / sourceVolumeMinor / sinkVolumeMinor / basketIndex / catalog[] / itemFlows[] / itemHoldings[]
    ↓ FuguProposalBridge.FuguAiCommand.runAuto（起動時・24h 安全網・dirty 取引後）
    ↓ worker.healthAsync() 3秒タイムアウト → DOWN なら "schedule skip: worker DOWN"
    ↓ POST http://127.0.0.1:8788/v1/propose（X-Fugu-Proposal-Secret）
EconomyProposalWorker
  - Jev あり & catalog あり: JevClient.evaluate → 品目ごと 7 段階 Score（-3%..+3%）→ JevAssembly.assemble → 署名付き ProposalDocument
  - Jev 失敗 or 未設定: heuristic（metrics + catalog + tradeSignals から決定的に提案）
  - assertSchema でローカル検証してから返却
    ↓ ProposalVerifier.verify（deployment-id・期限・スキーマ・禁止内容・HMAC）
    ↓ require-dual-approve / auto-apply に応じて PENDING または OracleApplier.apply
PriceOracleService.apply（±3% ガードレール・クールダウン）
    ↓ /shop・看板店・村人・物価かご（basketIndex）
```

### 2.2 該当ファイル

| 役割 | パス |
|---|---|
| ワーカー本体 | `fugu-economy-proposal-worker/src/main/java/dev/fugu/proposal/worker/EconomyProposalWorkerMain.java`（714 行） |
| 簡易 JSON | `.../JsonMini.java`（307 行・深さ制限なし） |
| Jev クライアント | `.../JevClient.java`（766 行・HttpClient 保持） |
| 提案組み立て | `.../JevAssembly.java` |
| Bridge スケジュール | `fugu-proposal-bridge/src/main/java/dev/fugu/proposal/bridge/FuguAiCommand.java:224-335` |
| Bridge プラグイン | `fugu-proposal-bridge/src/main/java/dev/fugu/proposal/bridge/FuguProposalBridgePlugin.java:55,107-140` |
| 検証 | `fugu-proposal-contract/src/main/java/dev/fugu/proposal/ProposalVerifier.java`（deployment-id 不一致は `BAD_DEPLOYMENT`） |
| 起動スクリプト生成 | `distribution/scripts/stage-prod-26.2.ps1:1872-1908`（`--deployment-id "deploy-s3-paper-26.2-87"` 固定） |
| watchdog 例 | `distribution/scripts/lib/watchdog-services.example.json`（proposal-worker・autoRestart true・`{{DEPLOYMENT_ID}}`） |
| 監視本体 | `distribution/scripts/watchdog-prod.ps1`（proposal-worker は `GET /health` 200 判定） |

### 2.3 設定差（読み取り確認・秘密値は非表示）

| 項目 | 本番 `26.2 - コピー` | 検証 `slot-1/2/3` |
|---|---|---|
| FuguProposalBridge `deployment-id` | `deploy-s3-paper-26.2-87` | `19c1e5a2…70e92`（64 hex） |
| `production` | 未設定 | `false` |
| `auto-apply-within-guardrail` | `true` | `false` |
| `require-dual-approve` | `true` | `true` |
| `bootstrap-until` | `2026-08-12T02:00:00+09:00`（期限切れ） | 同左（期限切れ） |
| `schedule-enabled` / `schedule-interval-ticks` | `true` / `1728000`（24h） | `true` / `1728000`（24h） |
| `start-worker.bat` の deployment-id | `deploy-s3-paper-26.2-87`（旧 Kimi 引数） | `deploy-s3-paper-26.2-87`（固定） |
| worker jar | 2026-08-11・31,163 B | 2026-12-19・79,461 B |
| ポート 8788 | 接続不可 | 未起動（Paper ログに worker DOWN） |

### 2.4 B-222 監査の該当欠陥（現行コードで残存確認）

| ID | 重要度 | 内容 | 現行コード確認 |
|---|---|---|---|
| `[G3-M26-01]` | P1 | `JsonMini` 深さ制限なし再帰 → `StackOverflowError`、ハンドラは `catch (Exception)` のみで応答ハング | `JsonMini.java` に depth 管理なし。`EconomyProposalWorkerMain.java:131` は `catch (Exception err)` |
| `[G3-M26-02]` | P1 | 保有量・取引高の `long` 加算オーバーフロー、`metrics(json)` の `indexOf` 抽出 | `EconomyProposalWorkerMain.java:618-626`（`metrics`）・`:684-700`（`num` の `indexOf`）に残存 |
| `[G3-M26-03]` | P2 | `--production` シークレット強度検査不一致、CLI 引数境界未チェック、`ExecutorService`/`HttpClient` 未クローズ | `validateSecret`（`:656-670`）は DEV シークレットのみ拒否、`:60-66` は `args[++i]` 境界なし、停止フックなし |

- `B-222-MASTER-DEFECT-LEDGER.md` の該当 ID: `B222-D136` / `B222-D137` / `B222-D251`。
- `docs/batches/` に `B-226` 計画書なし。`git log -- fugu-economy-proposal-worker` の最新は `b86a1b9d`（B-221-W1）。修正は未実施。
- 付随して観測: `num(json, key, def)` は文字列内の同名キーも拾う（`indexOf("\"totalSupplyMinor\"")` 方式）ため、悪意ある／壊れた入力で指標が汚染され得る（`[G3-M26-02]` の指摘どおり）。

---

## 3. 「よくワーカーがダウンする」の実態（確認できたこと）

1. **検証スロット起動ごとの `schedule skip: worker DOWN`**:
   - `slot-3/logs/latest.log` 23:50:23 `oracle schedule started delayTicks=600 …` → 23:50:55 `schedule skip: worker DOWN`。
   - `slot-1/logs/latest.log` 23:42:18 `oracle schedule started …` → 23:42:49 `schedule skip: worker DOWN`。
   - ワーカーは別 OS プロセスで、Paper や live-test 終了時に止まる。常駐・自動起動の仕組みが検証スロットにないため、Paper を起動するたびに DOWN 警告が出る。
2. **本番はそもそも稼働していない旧スナップショット**（§1-5）。本番に watchdog も予定タスクもなし。
3. **プロセスを落とし得るコード起因**: `JsonMini` の `StackOverflowError`（P1・未修正）。ただし通常の集計 JSON は浅く、実運用で即座に踏むものではない。悪意・異常入力や将来の入力変化で顕在化するタイプ。
4. **API 障害では落ちない**: Jev 失敗時は heuristic フォールバック＋warnings。`--jev-required` 指定時のみ 500 応答。
5. **起動失敗要因**: ポート 8788 競合、CLI 引数末尾欠落（P2）、`--production` で開発シークレット、`--jev-required` で API キーなし。検証スロットの `start-worker.bat` は deployment-id 不一致で、起動できても提案が `BAD_DEPLOYMENT` で拒否される（§1-4）。
6. **未確認**: 実際の「ダウン」がどのログ・どの時点を指しているか（ユーザーが最近見たのが検証スロットの `worker DOWN` なのか、別の運用ログなのか、本番の状況なのか）。必要なら質問ツールで確認する。

---

## 4. 推奨対応案（未着手・計画書前）

### 案 A（推奨）: 経済提案ワーカー堅牢化＋検証スロット運用整合のバッチ（例: B-294）
1. `[G3-M26-01]` `JsonMini` に最大深さ（例: 32）を導入し超過時は `IllegalArgumentException`、`/v1/propose` ハンドラを `try-with-resources`＋`catch (Throwable)` で確実に応答・クローズ。
2. `[G3-M26-02]` 加算を飽和加算（`Long.MAX_VALUE` クランプ）へ統一、`metrics` を `JsonMini.parse` ベースの型安全抽出へ。
3. `[G3-M26-03]` `ProposalSecretPolicy` を `fugu-proposal-contract` へ引き上げて Bridge と worker で共通検証、CLI 境界チェック、終了時 `shutdown`（可能なら `JevClient` の close も）。
4. `start-worker.bat` の `--deployment-id` を `stage-prod-26.2.ps1` で BOM の deployment-id（または FuguCore 設定と整合する値）へ動的化。watchdog-services 例との整合確認。
5. 単体テスト（深い JSON 拒否・飽和加算・文字列内同名キー耐性・CLI 境界・秘密強度）＋ `ai-price` ライブ 2 回連続 PASS＋独立パトロール。
6. 検証スロットでの常駐運用（watchdog 登録 or 起動スクリプト）は別途要確認（UAC/タスク登録を伴う）。

### 案 B: 案 A ＋ 本番配備（B-092 系）
- 本番は明示 OK が必要。旧 Kimi 起動スクリプト・旧 deployment-id・旧 jar の更新を含むため別ゲート。

### 案 C: 調査・監視のみ
- まずは状況把握として、コード修正は保留。

---

## 5. 要ユーザー確認事項

1. 「経済指標を変動させるワーカー」＝ **AI 価格提案ワーカー（FuguEconomyProposalWorker）** で合っているか。
2. 対応範囲はどれか（案 A / 案 B / 案 C、または別対象）。
3. 検証スロットでワーカーを常駐・自動再起動させる運用（watchdog）まで今回に含めるか。
4. 本番の旧スナップショット状態をどう扱うか（今回のスコープ外／別途配備相談）。

# B — 店売り価格の調整 AI を Kimi から TypeSafe AI の Jev へ（I-041）

状態: **CLOSED**（2026-10-10。単体テスト PASS、検証ライブ `ai-price` PASS、本物の Jev 1 回は検証通過。本番未変更）  
実装は **このファイルを渡したサブエージェント** で行う。  
進捗正本: [STATUS.md](../STATUS.md) / 元の設計: [plans/05-ECONOMY-GOVERNOR.md](../../plans/05-ECONOMY-GOVERNOR.md) §9–10（D-047 / D-051）、[progress/S10-AI-WORKERS.md](../progress/S10-AI-WORKERS.md)

| | パス |
|--|------|
| 検証 | `C:\Users\12100f\Desktop\26.2` |
| 本番 | `C:\Users\12100f\Desktop\26.2 - コピー`（**触らない**） |

ユーザー判断（2026-10-10）: Kimi をやめて Jev にする。対象は Oracle の全品目。上げ下げの幅も Jev が決める。Kimi のコードは消す。API キーはユーザーが持っている。

## 今の流れ（変えない部分）

Core が匿名集計 v2 を作る → 外部プロセス `EconomyProposalWorker` の `POST /v1/propose` → 署名付き `ProposalDocument` → Bridge が検証 → `OracleApplier` が現在値に載せ替えて丸める → `PriceOracleService.apply`（±3%、クールダウン、`price_oracle_apply_log`）→ `/shop`・看板店・村人が Oracle を読む。

**変えるのは worker の中で AI を呼んで提案を組み立てる部分だけ。** 集計、署名、`ProposalSchemaValidator`、`ProposalVerifier`、`OracleApplier`、Core の ±3% とクールダウン、自動適用の設定は触らない。

## Jev について（2026-10-10 調査。実装前に公式ドキュメントで再確認）

- TypeSafe AI の判断型 API。文章は書かない。選択（choice）・数値（score）・noul を確率付きで返す
- `POST https://api.typesafe.ai/v1/systemone`、`Authorization: Bearer <key>`、body `{model, state, questions}`
- モデル `jev-1.13.0` に固定（`jev-latest` は使わない）
- Java SDK なし。`java.net.http` で直接呼ぶ
- 英語が最も得意。`state` は数値中心の JSON なので問題ない想定
- docs: https://docs.typesafe.ai/api / https://docs.typesafe.ai/models

## ゴール

1. `JevClient`（新規）が匿名集計を `state` に入れ、**Oracle の全品目それぞれに 1 問**: その品目の価格を何 % 動かすかを **score（-3.0〜+3.0）** で聞く
2. 返った値と確率から提案を組む: |変化率| が大きく確信の高い順に **最大 12 品目**。小さすぎる変化（|δ| < 0.25%）は据え置き。全部据え置きなら `noChangeReason`
3. `risk` は確信度から決める（例: 高 → low、中 → medium、低 → 提案に入れない）。境界は単体テストで固定
4. 文章欄（`analysisPeriod`、`noChangeReason`、`warnings`）は決まった型の文で組む。`warnings` に `jev-1.13.0`。`observations` は集計から機械的に写す（今の計算式経路と同じ）
5. **Kimi を消す**: `KimiClient`、`--kimi-*` 引数、`MOONSHOT_API_KEY` / `KIMI_API_KEY`、`kimi-api-key.txt`、stage スクリプトの bat 生成、`/health` の `kimi` 項目、関連テスト。worker の選択肢は **Jev か計算式** の 2 つ
6. Jev が落ちている・タイムアウト・形式違いのときは、今と同じく計算式の提案に落とす（`--jev-required` のときだけ失敗にする）
7. ライブテストで提案から価格反映まで通す（偽 Jev サーバー）。本物の Jev は 1 回だけ叩いて、提案が検証を通ることを確かめる（反映はしない）

## 非ゴール

- ±3% 上限、クールダウン、自動適用、二人承認の変更
- 匿名集計の項目追加、Oracle の品目追加・削除
- 本番 `26.2 - コピー` への配備、本番 DB
- Discord 側やサイト側（castle_project）の Kimi 利用。**このバッチは経済 worker だけ**
- プロンプトの「上げ寄り」方針のような文章指示（Jev は文章指示を受けない。必要なら `state` に数値として入れる）

## ロックした判断

| 項目 | 判断 |
|------|------|
| キー | 環境変数 `TYPESAFE_API_KEY`、または worker の隣の `typesafe-api-key.txt`（`ai-worker\` 配下）。**`.gitignore` に入れ、ログ・evidence・チャットに一切出さない**。`*.example` だけ commit |
| モデル | `jev-1.13.0` 固定。引数 `--jev-model` で上書き可 |
| 問いの形 | 品目ごとに score 1 問（範囲 -3.0〜+3.0、単位 %）。1 リクエストに全品目。リクエスト上限に当たったら分割 |
| 範囲 | steady の ±3% に合わせる。bootstrap 期間（`2026-08-11` で終了済み）は扱わない |
| 確信度 | API の返す確率・分布から 0〜1 に正規化。正規化の式は単体テストで固定 |
| 失敗時 | 計算式へ。`warnings` に `jev-fallback-heuristic` |
| 費用 | 入力 $0.042 / 100 万トークン、出力無料。1 回数千トークンなので無視できるが、1 回の呼び出しで使ったトークンを `/health` に出す |
| 偽サーバー | `distribution/live-test/` に Node の偽 Jev（`/v1/systemone` を真似る）。worker を `--jev-base-url http://127.0.0.1:<port>` で向ける |
| ライブの検証 DB | 検証の Oracle 価格は 1 回で最大 ±3% 動く。検証なので許容。クールダウン（24h）で 2 回目の反映が拒否されるのは **正しい挙動として判定する**（Core の値は変えない） |
| 本物の 1 回 | キーがあるときだけ `POST /v1/propose` を直接叩き、返った提案が `ProposalVerifier` を通ること、`warnings` に `jev-1.13.0` があることを確認。**Oracle には反映しない** |
| 設計書 | D-051（Kimi 採用）を Jev に改める追記を `plans/05-ECONOMY-GOVERNOR.md` と `plans/10-OPEN-QUESTIONS.md` に。過去の文は消さず「2026-10-10 Jev に変更」と足す |

## 手順

1. 公式 API リファレンスで score 問題の正確な形（範囲指定、返り値、確率の形、エラー）を確認。計画の想定と違えば **止まって報告**
2. `JevClient` と、返り値 → `ProposalDocument` の組み立て（純関数）。単体テスト: 品目数・12 件上限・据え置きしきい値・risk 境界・範囲外の値の丸め・形式違いで計算式へ
3. Kimi の削除と引数・stage スクリプト・docs（S10-AI-SMOKE、S10-AI-WORKERS）の更新。`/health` の `mode` は `jev` / `aggregate-heuristic`
4. 偽 Jev と `scenarios/ai-price.mjs`: worker 起動 → 偽 Jev が決まった答えを返す → RCON `/fuguai pull` → `相場価格更新` ログと `/fuguai prices` の変化が ±3% 以内 → 2 回目はクールダウン拒否が出る → worker 停止。Bridge の config は overlay で worker の向き先だけ変え、スケジュールは切る
5. 本物の Jev を 1 回（キーがあるとき）
6. `:fugu-economy-proposal-worker:test :fugu-proposal-contract:test :fugu-proposal-bridge:test`、ライブ `ai-price` 2 回（1 回目反映、2 回目クールダウン）
7. 設計書の追記、計画書 CLOSED、STATUS / ROUTE-VS-NOW

## 完了条件

- [x] リポジトリに `Kimi` / `moonshot` の経済 worker 向けコードと設定が残っていない（Discord・サイト側は対象外）
- [x] 単体テストで、score → 提案の組み立て（12 件上限、据え置き、risk、丸め、計算式への切り替え）が固定されている
- [x] ライブ `ai-price`: 1 回目で Oracle に反映（±3% 以内、監査ログあり）、2 回目でクールダウン拒否。設定はバイト一致で復元
- [x] 本物の Jev 1 回で、検証を通る提案が返る（キーの文字列はどこにも出ていない）
- [x] 本番未変更。本番 DB 未コピー
- [x] 設計書追記、計画書 CLOSED、STATUS 一致

## 結果（2026-10-10）

公式 Score は数値の範囲指定ではなく、2〜10 段階の rubric である。7 段階を -3%〜+3% に線形対応した（`percent = -3 + score`、score は 0〜6 にクランプ）。確信度は応答の `confidence` を写さず、公式 Score 式を `probabilities` から計算する。

- 単体: `JevAssemblyTest` 8 件、`JevClientTest` 8 件中 1 件スキップ（本物呼び出しは環境変数があるときだけ）。契約テストも失敗なし。Bridge のテストソースは無い
- ライブ: `distribution/spikes/evidence/live-test/20261010-194341-ai-price.json`。`minecraft:blaze_rod` 40.0→40.8（+2%）、ログ `相場価格更新`、2 回目 `APPLY_FAILED` / `COOLDOWN`。`configByteMatch=true`
- 本物 1 回: `distribution/spikes/evidence/jev-once.json`。`verifier=OK`、`warnings=jev-1.13.0`、提案 0 件（全部据え置き）、`input_tokens=9116`、`output_tokens=695`。Oracle には反映していない

## 実装チャットへの依頼文

```text
docs/batches/B-058-JEV-PRICE.md に従って、経済 worker の AI を Kimi から TypeSafe AI の Jev に替えて。
変えるのは worker の中だけ。±3%、クールダウン、自動適用、署名と検証は触らない。Kimi のコードと設定は消す。
API キーは TYPESAFE_API_KEY か ai-worker\typesafe-api-key.txt。ログにもチャットにも出さない。
最初に公式 API リファレンスで score 問題の形を確認し、計画と違えば止まって報告。
終わったら ai-price を 2 回（反映→クールダウン）通し、本物を 1 回叩き、設計書・計画書・STATUS を更新して。
```

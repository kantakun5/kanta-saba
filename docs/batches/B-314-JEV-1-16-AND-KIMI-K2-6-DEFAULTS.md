# B-314: 経済提案 Jev 既定モデル `jev-1.16.0` ＆ Discord チャット要約既定モデル `kimi-k2.6` 更新

- **作成日**: 2026-12-20
- **状態**: **CLOSED PASS（2026-12-20・`main` 統合 `acd04a9f`）**
- **作業ブランチ / worktree**: `feat/b314-jev116-kimi-k26-defaults`（`C:\Users\12100f\.local\share\opencode\worktree\fbc582\wt-b314-jev116-kimi-k26`）
- **担当モジュール**: `fugu-economy-proposal-worker`, `fugu-discord-hub`, `distribution`（`live-test` Jev ハーネス 4 ファイルのみ）, `docs`
- **検証記録**: [2026-12-20-B-314-verification.md](../audits/2026-12-20-B-314-verification.md) / [証跡フォルダ](../audits/2026-12-20-B-314-evidence/)
- **ユーザー確定判断（2026-12-20）**:
  - 経済提案ワーカー（TypeSafe System One / Jev）の既定ピン留めモデルを `jev-1.13.0` から最新 LTSafe 版 **`jev-1.16.0`** へ更新する（エイリアス `jev-latest` は引き続き不使用、`--jev-model` 上書き互換は維持）。
  - Discord チャット要約（`fugu-discord-hub`）の既定モデルを `kimi-k2.7-code` から **`kimi-k2.6`** へ更新する（`config.yml` 上書き互換は維持）。
  - 実ベータ `C:\Users\12100f\Desktop\26.2 beta` には先行反映＆実 API HTTP 200 疎通確認済みのため、本バッチではリポジトリ正本既定値・単体テスト・ライブテストハーネスを同期し、今後の再ステージ・配備でも既定で新モデルが使われるようにする。

---

## 1. ゴール / 非ゴール

### ゴール
1. **`fugu-economy-proposal-worker` 既定モデル更新**:
   - `JevClient.DEFAULT_MODEL` を `"jev-1.13.0"` → **`"jev-1.16.0"`** へ更新し、Javadoc を同期する。
   - `--jev-model` 引数による上書き仕様・Score 7 段階 rubric・確信度閾値・少数取引ゲート等の経済数値ロジックは一切変更しない。
   - 単体テスト（`JevClientTest`, `JevAssemblyTest`, `EconomyProposalWorkerMainTest`）を同期し、引数省略時の既定モデルが `"jev-1.16.0"` になることと `--jev-model` 明示指定時の上書き契約を検証する。
2. **`distribution/live-test` Jev ハーネス同期**:
   - `distribution/live-test/lib/fake-jev.mjs` および `distribution/live-test/scenarios/{ai-price,item-flows,holdings}.mjs` の期待モデル ID を `"jev-1.16.0"` に更新する。
3. **`fugu-discord-hub` チャット要約既定モデル更新**:
   - `fugu-discord-hub/src/main/resources/config.yml` の `kimi-model` を **`kimi-k2.6`** へ更新する。
   - `KimiSummaryClient`（モデル null/空文字時のフォールバック）および `FuguDiscordHubPlugin`（`getConfig().getString("kimi-model", "kimi-k2.6")`）の既定値を **`"kimi-k2.6"`** に統一する。
   - `KimiSummaryClientTest` を同期し、フォールバック既定値 `"kimi-k2.6"` および同梱 `config.yml` の `kimi-model: kimi-k2.6` 検証テストを追加する。

### 非ゴール
- 経済提案の価格変動幅（±3%）・クールダウン・確信度閾値・チャット要約の発火条件／文字数／レート制限の変更。
- `distribution/progress-report/`（開発者用バッチ進捗投稿スクリプト）の変更。
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/`（`pins.json` 含む）への接触。

---

## 2. 並列実装レーン分割（ファイル完全非重複）

- **Lane A（`opencode-go/muse-ember-1.1#max` / `ses_d6c3aefaaffeio2alN9mKjrhuW`）**:
  - `fugu-economy-proposal-worker/src/main/java/dev/fugu/proposal/worker/JevClient.java`
  - `fugu-economy-proposal-worker/src/test/java/dev/fugu/proposal/worker/JevClientTest.java`
  - `fugu-economy-proposal-worker/src/test/java/dev/fugu/proposal/worker/JevAssemblyTest.java`
  - `fugu-economy-proposal-worker/src/test/java/dev/fugu/proposal/worker/EconomyProposalWorkerMainTest.java`
  - `distribution/live-test/lib/fake-jev.mjs`
  - `distribution/live-test/scenarios/ai-price.mjs`
  - `distribution/live-test/scenarios/item-flows.mjs`
  - `distribution/live-test/scenarios/holdings.mjs`
- **Lane B（`opencode-go/muse-ember-1.1#max` / `ses_d6c3aefa7ffetL3nuVtsz1TodV`）**:
  - `fugu-discord-hub/src/main/resources/config.yml`
  - `fugu-discord-hub/src/main/java/dev/fugu/discord/hub/summary/KimiSummaryClient.java`
  - `fugu-discord-hub/src/main/java/dev/fugu/discord/hub/FuguDiscordHubPlugin.java`
  - `fugu-discord-hub/src/test/java/dev/fugu/discord/hub/summary/KimiSummaryClientTest.java`

---

## 3. 完了条件（Definition of Done）

- [x] `:fugu-economy-proposal-worker:test :fugu-economy-proposal-worker:check :fugu-economy-proposal-worker:jar :fugu-discord-hub:test :fugu-discord-hub:check :fugu-discord-hub:jar --rerun-tasks --no-daemon` が全件 PASS（`worker` 4 suites / 59 tests / 0 fail、`discord-hub` 38 suites / 359 tests / 0 fail）。
- [x] 予約キュー経由の検証スロット（`slot-2`、`res-be142051125f` / `lease-e8911f4114a6`）へ新 JAR を配置し、`live-test.ps1 -Scenario ai-price` が **2 回連続 PASS**（6/6 steps・`fuguOrViaErrorCount=0`・設定＆JAR SHA-256 完全復元）。
- [x] 独立 Read-Only パトロール並列 4 体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）が全件 PASS（`P0=0 / P1=0`）。
- [x] `merge` リース取得＆`check-main-clean` 確認のうえ `main` へ統合、`STATUS.md` / `NEXT-CONTEXT.md` 更新、リース解放・`lane-done`・worktree 片付け完了。

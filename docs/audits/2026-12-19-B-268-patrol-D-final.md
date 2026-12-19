# B-268 最終パトロール D（SubQ Savant・敵対的統合監査）

- 担当: `opencode-go/subq-savant-1.4-free#max`（Read-Only・pytest は許可された読み取り専用実行のみ）
- 実施: 2026-12-19（最終スナップショット監査）
- **初回判定: FAIL（P0=0 / P1=1 / P2=0 / P3=3）** — P1（effective worktree 切替による一時的な公開メディア消失）は main merge `c8628aa1` で解消し、[再確認](2026-12-19-B-268-patrol-D-recheck.md)で **PASS（P0=0/P1=0/P2=0/P3=2）** を確認済み。

## P1 指摘（唯一のブロッカー）
- **公開メディア 4 枚が effective worktree 依存で、監査時点の公開カタログから消失**（`collector.py:1297-1301`, `collector.py:2196-2197`）。
  - `verify-api.json`（取得時点）と `e2e-result.json` は 4 枚（1084×610・HTTP 200・image/png・nosniff・lightbox 1/4〜4/4）を確認済みだったが、監査時点のローカル／公開カタログは `v-677bb9e76596d057` で `feat-chat-voice-messages.screenshots == []`（0 枚）。
  - 原因: サービスが参照する実効リポジトリが他レーン（B-264）worktree に切り替わっており（`_resolve_effective_repo_path` が staging `fugu-preflight.json` を読む）、同 worktree に B-268 の新規ショットが存在しない。当方 worktree では staged 済み・未 commit、main 未マージだった。
  - 修正方針: B-268 ブランチを `main` へ merge し（ショットを main に常在化）、`collector` の fallback（`self.mc_repo_path` = main）経由で解決させる。merge 後にローカル／公開カタログの `screenshots == 4` とメディア 200 を再確認する。

## 独立検証（監査時点）
- `pytest -q -p no:cacheprovider` → **246 passed**、`node --check web/lab.js` → **exit 0**（証跡と一致）。
- ローカル／公開カタログ 200・同一バージョン・先頭 `feat-chat-voice-messages`（メディア以外は一致）・AI 検索 8/8 200・公開 progress ページ 200/lab.js/nosniff。
- 保護対象: `.env`・`pins.json`・`secrets/`・本番ディレクトリは本日未更新（値非出力）。ゲームコード差分なし。`cloudflared` PID 16700 不変。8002 のみ listen（監査時点）。
- 公開安全: feature/rates/コマンド/caption の禁止語 0 件。`is-voice-chat` は `feat-chat-voice-messages` 限定スコープ（`lab.js:373/3770`, `lab.css:2906/2911`）。
- 他レーン保持: カタログに Fugu Map・料理系 feature あり。pytest 246 passed。カタログ 64 件は B-137/B-138 の md 不在によるもので上限切捨てではない。
- 前回 D 指摘の解消: タイトル断定→「Discord連携にも対応」＋「テスト公開中」留保、verify-api ヘッダ記録、lightbox 1/4〜4/4 別画像、計画/設計のトリミング記述更新、ショット追跡は main マージで完了予定。

## P3（非ブロッキング）
1. `e2e-console.log` の日本語化けに見える件 — 実ファイルは UTF-8 の正常 JSON（`firstCardTitle` 等が正しく読めることを Python UTF-8 で確認済み）。PowerShell コンソール表示の文字化けであり、ファイル自体の問題ではない。
2. `_VOICE_CHAT_SYNONYMS` が部分一致で広め。look-alike 負例テスト（音楽・通知音 等）は未追加（残置）。
3. `test_collector.py` の固定値 `len(_CURATED_BATCH_FEATURES) == 66` は並行レーン追加で壊れやすい（残置）。

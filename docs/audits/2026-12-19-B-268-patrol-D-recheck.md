# B-268 パトロール D 再確認（P1 解消確認）

- 担当: `opencode-go/subq-savant-1.4-free#max`（Read-Only）
- 実施: 2026-12-19（main merge 後）
- 対象: 前回 P1「effective worktree 依存で `feat-chat-voice-messages.screenshots` が 0 枚」
- **判定: PASS（P0=0 / P1=0 / P2=0 / P3=2）**

## P1 解消の実測
- `main` HEAD **c8628aa1**（`merge(B-268)`）。`docs/audits/2026-12-19-B-268-kantalab-voice-shots/` の 4 枚は main で tracked（`git ls-files` 4 件）。
- ローカル／公開カタログ: 64 features・先頭 `feat-chat-voice-messages`・**screenshots 4 枚**。4 メディアは local/public とも 200 / image/png / nosniff（267103 / 255498 / 212001 / 209601 バイト一致）。
- メディア ID は main リポジトリ内パスの SHA-256 先頭 16 桁と一致。`_collect_feature_screenshots` は `[effective_repo, main]` 順で探索するため、他レーンの worktree が実効中でも main 常在ファイルで解決可能（`watcher.py:150-158`, `collector.py:2561-2565`）。
- 原因（main 未コミット＋他 worktree 実効）は main へのコミットと `MC_REPO_PATH`（main）フォールバックで解消。

## 証跡整合
| 証跡 | 内容 | 判定 |
|---|---|---|
| `verify-api.json`（10:41:50） | local/public 同 version・4 shots・メディア 4 件 200/png/nosniff/バイト一致・AI 検索 8/8 `hasFeature=true` | 一致 |
| `e2e-result.json`（10:42:14） | `ok=true`・エラー 0・lightbox 1/4〜4/4 別画像・rates Desktop/Mobile 2 件・specs 4 件・overflow 0・broken 0 | 一致 |
| `pytest-final.log` | 246 passed（69.05s）※Platform ファイルは 10:20-10:21 以降不変 | 一致（独立実行も 246 passed） |
| `node-check.log` | `node --check exit=0` | 一致（独立実行も exit 0） |
| `e2e-console.log` | UTF-8 正常 JSON（Python UTF-8 で `json.loads` 成功・`ok=true`） | 一致（前回の文字化け指摘は撤回） |

## 保護対象・他レーン
- `cloudflared` PID **16700** 不変、8002 のみ listen（mc-live-hub）。`.env`・`pins.json`・`secrets/`・本番は本日未更新（値非出力）。
- main の他レーン未コミット 5 件は merge により変更されず残存。
- 8780 は監査時点で listen なし（当方変更に起因する証拠なし）。

## 残置（P3・非ブロッキング）
- P3-1: `_VOICE_CHAT_SYNONYMS`（`ai_search.py:236-253`）の広い部分一致に対する look-alike 負例テスト未追加。
- P3-2: `tests/test_collector.py:2254` の固定値 `len(_CURATED_BATCH_FEATURES) == 66`（並行レーン追加で壊れやすい）。
- 未検証: 画素目視（テキストモデル。別途 `gemini-4-neon-high` の Visual QA 最終 PASS 記録あり）、実マイク、Discord→MC 実受信、実聴感（「テスト公開中」留保）。

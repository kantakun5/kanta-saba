# B-260 L4 追加修正報告（改訂5・F5 指摘対応: NoAI タグ不在文言とリトライ）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / 新規セッション `ses_d7420147effeGqtrEN6JYE9vnS`）
- 状態: 修正完了・`node --check` exit 0（ライブ未実行・独立検証は指揮官側）

## 背景
パトロール F5 が Paper 26.2 jar を javap 解析し、`Mob.addAdditionalSaveData` は `NoAI` を `isNoAi()` が true のときだけ書くため、AI-on 個体では NBT タグが存在せず、`data get entity ... NoAI` は `Can't get NoAI; tag doesn't exist` を返すことを確認（P1）。前回の `readNoAIWithReply` の不在正規表現がこの文言を拾わず、Phase A のブタ読み取り・OFF 後の解放確認が parse throw する状態だった。

## 変更ファイル（1件のみ）
- `distribution/live-test/scenarios/b165-jukebox-sync.mjs`（48 insertions / 60 deletions）

## 修正内容
1. **P1（2102行付近）**: タグ不在正規表現へ `tag doesn't exist` を追加（`/has no data|no data tag|found no elements|tag doesn't exist/i`）。個体不在チェック（`No entity was found` 等）が先に評価される順序は維持。
2. **文言更新**: NoAI の「0b」表現を「`1b`＝凍結 / タグ不在＝AI on（false）」へ統一（コメント・`waitForNoAI` エラー文言・Phase 各コメント）。
3. **P2（2111–2138行付近）**: `waitForNoAI` の各試行で読み取り例外（個体不在・parse 不能・RCON 一時エラー）を捕捉し `lastError` に保持して 150ms×20 リトライ。期限後は最終値・最終返答・最終例外を含むメッセージで throw（fail-safe 維持）。未使用化した `readNoAI` ヘルパーを削除。
4. **P2（Phase A/OFF/再ON/Phase D）**: 単発読みを `waitForNoAI` に統一（Phase A: 名前付き村人 true・無名村人 true・ブタ false、OFF 後: 名前付き村人 false・ブタ false、再 ON 後: 名前付き村人 true・ブタ false、Phase D: 名前付き村人 true・無名村人 true・ブタ false）。
5. **P3**: Phase D に無名村人 `VIL_TAG` の true（NoAI:1b 不変）再確認を追加し、`noaiFinalNote`・戻り値サマリへ反映。
6. pitch ゲート・`finally` の ON 復帰/kill・240s タイムアウト・他ステップは不変。

## 確認
- `node --check distribution/live-test/scenarios/b165-jukebox-sync.mjs` → exit 0（実装者・指揮官とも）。
- NoAI 関連の `0b` 表現・単発 `readNoAI(` 呼び出しは grep で残存なし。
- ライブ実行・実機確認は未実施（次の独立再パトロール後、予約キュー経由で Step 7 を再実行）。

## 注記（前回 L4 報告の訂正）
- 前回報告 `2026-12-19-B-260-implementation-L4-fix3-report.md` の「タグ未設定は既知文言で false」は `tag doesn't exist` を含んでおらず、Paper 26.2 の実文言と不一致だった。本修正で解消。

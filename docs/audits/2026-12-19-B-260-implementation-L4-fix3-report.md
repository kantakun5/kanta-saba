# B-260 L4 追加修正報告（改訂5: Step 7 NoAI ライフサイクル検証）

- 実施日: 2026-12-19
- 担当: `ember-max`（Muse Ember 1.1 Max / 新規セッション `ses_d7429661effemvurHFcRrR07zZ`）
- 状態: 修正完了・`node --check` exit 0（ライブ未実行・独立検証は指揮官側）

## 変更ファイル（1件のみ）
- `distribution/live-test/scenarios/b165-jukebox-sync.mjs`（+104 / −0、既存行の削除・変更なし）

## 追加した検証（Step 7 内）
1. **NoAI 読み取りヘルパー（2087–2123行付近）**: `readNoAIWithReply` / `readNoAI` / `waitForNoAI`（150ms×20＝約3秒ポーリング）。`data get entity @e[tag=...,limit=1] NoAI` の `1b`/`0b` を boolean 化。NoAI タグ未設定（設定上 false）は既知文言で false、個体不在・解釈不能は返答付きで throw。
2. **Phase A（default ON・`/jb headbang off` 前）**: 名前付き村人 `NoAI=true`（1b 凍結）、無名村人 `true`（召喚時 `NoAI:1b` 不変）、ブタ `false`（0b）を検証し `ctx.note`。
3. **OFF 後**: 名前付き村人が `false`（0b 解放）になるまでポーリングし、失敗なら throw。ブタは `false` のまま確認。
4. **再 ON 後**: 名前付き村人が `true`（1b 再凍結）になるまでポーリングし、失敗なら throw。ブタは `false` のまま確認。
5. **Phase D（未知引数テスト後）**: 名前付き村人 `true` 維持、ブタ `false` 維持を確認。
6. **戻り値サマリ**: `NoAI lifecycle ok (ON frozen/OFF released/re-ON frozen, unnamed unchanged, pig unchanged)` と各観測ノートを追加。既存 pitch ゲート・`finally` の ON 復帰/kill・240s タイムアウトは不変。

## 確認
- `node --check distribution/live-test/scenarios/b165-jukebox-sync.mjs` → exit 0（指揮官再実行でも exit 0）。
- 範囲外移動での解放→復帰はライブでは実施せず（単体テスト担保）。停止・reload・close 解放も単体テスト担保。
- ライブ実行・実機確認は未実施。

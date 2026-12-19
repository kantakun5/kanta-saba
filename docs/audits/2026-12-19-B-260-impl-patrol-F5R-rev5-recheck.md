# B-260 改訂5 追加修正 独立パトロール F5R（F5 FAIL 修正の再確認）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d741dfa0dffeZ1nQhFGoJ9QT8Y`
- 対象: コミット `9ad982b7`（親 `db3ada6b`）の `b165-jukebox-sync.mjs` 差分、F5 記録、L4 fix4 報告、計画書 §3.5/§3.8、Step 7 全体、`lib/rcon.mjs`
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=0 / P3=3）

## 重大度別指摘表

P0 / P1 / P2: なし（F5 の P1＝`tag doesn't exist` 取りこぼし、P2＝`waitForNoAI` 例外即時伝播・Phase A/D 単発読み非対称はいずれも解消済み）

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3 | 計画書 `:10`,`:249`、調査メモ `:40` | 「OFF 後 `0b`」「ブタ（`0b`）」表現が実態（AI-on ではタグ不在）とずれる。シナリオ本文・L4 fix4 報告では正しく訂正・管理され実害なし | 指揮官判断で注記（renumber-note に追記済み。計画書 SHA 維持のため本文は変更せず） |
| P3 | `b165-jukebox-sync.mjs:2111-2138` | `waitForNoAI` の catch 時に `lastReply` をクリアしないため、成功観測後に例外試行が続くと最終 throw の `last reply:` が最後の成功返答になる。例外メッセージにも返答が含まれ情報は失われず、誤って成功扱いになる経路もない | 任意: catch で `lastReply=null` または表記明確化 |
| P3 | `b165-jukebox-sync.mjs:2256-2264`、CUT04 区間開始 | Phase A の NoAI 確認は pitch ゲート通過後で pitch 失敗時に凍結ノートが残らない。CUT04 区間開始直後の遷移中値混入余地は未変更（任意・F5 判定時点で致命的でない） | 任意対応 |

## 確認した整合点（要点）
- **P1 解消**: `readNoAIWithReply` は個体不在チェック→タグ不在（`/has no data|no data tag|found no elements|tag doesn't exist/i`）→末尾 `\b([01])b\b`→想定外 throw の順序。`/i` で大小文字差を吸収、STRAIGHT アポストロフィの実文言 `Can't get %s; tag doesn't exist` に一致、`%s` 展開差に強く、別失敗文言を false にする分岐なし（fail-safe）。`lib/rcon.mjs` の Brigadier 失敗は throw せず返答文字列を返す仕様と整合。
- **P2 解消**: `waitForNoAI` は例外を捕捉して 150ms×20（約3秒）リトライ、成功時に `lastError` クリア、期限後は最終値・返答・例外付きで throw。例時に成功扱いへ倒れる経路なし、返却は厳密一致 boolean のみ。
- **Phase 期待値・順序**: Phase A（名前付き true→無名 true→ブタ false）、OFF 後（名前付き false→ブタ false）、再 ON 後（名前付き true→ブタ false）、Phase D（名前付き true→無名 true→ブタ false）がすべて `waitForNoAI` に統一され、`ctx.note` と戻り値サマリ 4 ノートへ反映。召喚 NBT（ブタ NoAI なし、無名村人 `NoAI:1b`、名前付き村人 `CustomName`＋NoAI なし）と期待値・凍結仕様が一致。Phase D 無名村人再確認も追加済み。
- **削除完全性・回帰**: `readNoAI(` 残存なし、旧 `.value` 参照なし、シナリオ内の NoAI 関連 `0b` 残存なし。差分は `:2087-2138`・`:2256-2367` 周辺のみで、既存 pitch ゲート・`waitForHeadbangSetting`・`finally` の ON 復帰/kill・240s タイムアウト不変。追加 RCON は成功経路で実質 +1 回程度、失敗時は最初の期限切れ wait で throw するため 240s 枠への影響限定。
- **静的構文**: 正規表現・try/catch・テンプレート・識別子参照に問題なし（`node --check` exit 0 は実装者報告＋指揮官ログ `2026-12-19-B-260-node-check-rev5.log` と一致）。

## 確認範囲・未確認点
- 確認: F5 記録、L4 fix4 報告、計画書 §3.5/§3.8、`9ad982b7` ファイル一覧と `00cdcb31..9ad982b7` シナリオ差分、Step 7 全体、`lib/rcon.mjs`、調査メモ該当箇所、CUT04 が対象外であること。Read-Only 厳守。
- 未確認（実行禁止）: Paper 26.2 の実 RCON 応答実測（英語 locale 含む）、Step 7 ライブ・CUT04 実クライアント挙動、`node --check` の再実行（指揮官側ログで確認済み）、jar の再 javap。

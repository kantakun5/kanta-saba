# B-260 改訂5 追加修正 独立パトロール F5（Step7 NoAI 検証・CUT04 整合）

- 実施日: 2026-12-19
- 担当: `ember-patrol`（Muse Ember 1.1 Max / Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d74238262ffeBi8aXdrfKLB8WD`
- 対象: コミット `00cdcb31` の `b165-jukebox-sync.mjs` 差分、`db3ada6b` のサービス差分、計画書改訂5、調査メモ、F2 記録、L4 報告、Step 7 全体、ハーネス RCON 実装、CUT04、Paper 26.2 jar の read-only javap 解析
- 判定: **VERDICT: FAIL**（P0=0 / **P1=1** / P2=1 / P3=3）

## 重大度別指摘表

### P1（修正必須）

| 場所 | 内容 | 修正案 |
|---|---|---|
| `distribution/live-test/scenarios/b165-jukebox-sync.mjs:2100-2107`（`readNoAIWithReply`） | **タグ不在応答の想定文言が Paper 26.2 の実文言と不一致。** Paper 26.2 jar の javap で `DataCommands.getData(path)` はタグ不在（EndTag）時に `commands.data.get.unknown` = `Can't get %s; tag doesn't exist`（`%s`=`NoAI`）を返すことを確認。現行正規表現 `/has no data|no data tag|found no elements/i` は拾わない。一方 `Mob.addAdditionalSaveData` は `NoAI` を `isNoAi()` が true のときだけ書くため、AI-on 個体ではタグ不在で必ず上記文言になる。結果、正常な false 判定が成立せず Phase A のブタ読み取りで parse throw → Step 7 必ず FAIL、OFF 後の解放確認 `waitForNoAI(false)` も解放成功（タグ不在）で throw する。 | 不在分岐に `tag doesn't exist` を追加（`/has no data|no data tag|found no elements|tag doesn't exist/i`）。個体不在チェックを先に評価する順序は維持。コメント・エラー文言の「0b」を「`1b`＝凍結 / タグ不在＝AI on（false）」へ更新。L4 報告の「既知文言」記述も修正。 |

### P2（改善推奨）

| 場所 | 内容 | 修正案 |
|---|---|---|
| `b165-jukebox-sync.mjs:2112-2123`（`waitForNoAI`）、`:2244-2263`・`:2370-2377`（Phase A/D） | `waitForNoAI` は読み取り例外（個体不在・parse 不能・RCON 一時エラー）を捕捉せず即時伝播するため、ポーリングが一時エラーで打ち切られる。Phase A/D は単発読みのみで OFF/再 ON 側と非対称。想定タイミングでは問題ない見込みだが遅延時のフレーク要因 | `waitForNoAI` 内で各試行例外を捕捉し最終例外を保持して継続、期限後に返答付き throw。Phase A/D も `waitForNoAI` に寄せて対称化（失敗は約3秒後に同じく throw され fail-safe 維持） |

### P3（軽微・任意）
- `b165-jukebox-sync.mjs:2250-2255`: 無名村人 NoAI 不変確認は Phase A のみ。計画書の「不変であることも記録」に対し証跡が Phase A に留まる。Phase D へ再確認追加（2行程度）が望ましい。
- `docs/batches/B-260-...md:249`、調査メモ `:40`、L4 報告 `:11`、シナリオ `:2088`・`:2121`: 「OFF 後 `0b`」表現は実態（AI-on ではタグ不在）とずれる。文言を「`1b`＝凍結 / タグ不在＝AI on」へ統一。Phase A は pitch ゲート通過後に NoAI を読むため pitch 失敗時に凍結状態ノートが残らない（任意で先に観測）。
- `JukeboxV2BotScenario.java:938-946,948-978,980-1012`: CUT04 区間開始直後数 tick に遷移中の値混入余地。振幅はピーク差中央値で 60 tick 中数 tick は吸収見込みで致命的ではない（任意対応）。

## 確認した整合点（要点）
- **RCON 失敗時挙動**: `rcon()` は `strip` のみ、実体 `lib/rcon.mjs` の `command()` は Brigadier コマンド失敗で throw せず返答文字列を返す（throw は認証・タイムアウト・ソケットエラーのみ）。ヘルパーが失敗文言を解釈する設計は妥当。
- **1b パース**: 成功応答は `%s has the following entity data: %s` で `1b`/`0b` が末尾、表示名固定で UUID なし、末尾採用で誤判定する経路は現実的でない。個体不在チェックが先にあり、想定外文言も parse throw 側に落ち fail-safe。
- **Phase A 位置**: NoAI 確認は `pollPhase(10)`＋pitch ゲート後、`capture` と `/jb headbang off` 前。5Hz スキャン＋適用に対して十分凍結が成立。pitch ゲート通過自体が凍結＋`setRotation` 適用の証跡。
- **OFF 解放**: per-player 設定はインメモリ即時反映で毎 tick 読まれるため永続化待ちと無関係に解放が進む。同 tick の `releaseUnappliedFrozenVillagers`（20Hz）で `setAI(true)`。`pollPhase(8)`＋`waitForNoAI(false)` 150ms×20 は十分。ブタ pitch 停止ゲートが先にある整合も保たれる。
- **再 ON**: 設定キー集合変化で即時再スキャン＋5Hz、凍結は次適用 tick。永続化ポーリング＋`pollPhase(8)` 後で余裕。Phase D は凍結個体が毎 tick 時刻更新されるため安定。
- **240秒・finally・召喚NBT**: 追加分は十数秒で 240s に収まる。OFF コマンド成功直後に `headbangCurrentlyOff` が立つため、どの地点で throw しても ON 復帰→全タグ kill。召喚 NBT と期待値（ブタ false・無名村人 true 不変・名前付き村人 true）は `isFreezeEligible` と一致。
- **pitch ゲート**: 凍結個体は `setRotation(bodyYaw, ±40 pitch)` 直接適用で NBT Rotation の pitch に現れる。HUMANOID の振れ幅から `pitchMoving` 閾値（範囲≥8° or 最大≥15°）は見込み。
- **CUT04**: 村人は `CustomName` 付き・NoAI なしで凍結対象。ON 区間は体 yaw 一定（bodyDrift≈0）・水平変位≈0・pitch は直接適用で振れるため、歩行個体向け相対ゲート（ON>OFF pitchAmp、bodyDrift OFF+5°以内、disp OFF+0.5以内、yaw は記録のみ）を満たす方向。OFF は解放後 LookControl 復帰で settle 成立見込み。`setRotation`→`Entity.forceSetRotation` でクライアント `getXRot()` へ同期される見込み。
- **L4 報告の正確さ（P1 以外）**: 変更は対象1ファイルのみ、既存 pitch ゲート・finally・240秒不変は diff と一致。サービス改訂5 の前提と矛盾なし。

## 確認範囲・未確認点
- 確認: `00cdcb31` シナリオ差分全体、`db3ada6b` のサービスゲート関連精読、計画書 §3.5/§3.8、調査メモ、F2 記録、L4 報告、Step 7 全体、既存ヘルパー、`lib/rcon.mjs`、CUT04 個体定義・召喚・観測・相対ゲート・settle・片付け、ライブ run1 ログ、`slot-2` の `paper-26.2.jar` read-only javap／言語ファイル確認（`DataCommands`、`Mob` の NoAI 保存条件、CraftEntity `setRotation`）。Read-Only 厳守。
- 未確認（実行禁止）: RCON 実応答の実測（`Can't get NoAI; tag doesn't exist` の実物・英語 locale）、Step 7 ライブ・CUT04 実クライアント挙動、凍結中の取引 UI・解放後 AI 復帰。

## 対応
- L4 修正担当（新規セッション `ses_d7420147effeGqtrEN6JYE9vnS`）へ P1（`tag doesn't exist` 追加・文言更新）＋P2（`waitForNoAI` 例外リトライ・Phase A/D 統一）＋P3（Phase D 無名村人再確認）を委譲。

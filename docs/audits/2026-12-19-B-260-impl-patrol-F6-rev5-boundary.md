# B-260 改訂5 追加修正 独立パトロール F6（計画整合・境界・証跡・異種モデル枠）

- 実施日: 2026-12-19
- 担当: `opencode-go/subq-savant-1.4-free#max`（Read-Only・静的レビュー・新規セッション）
- セッションID: `ses_d74238257ffe6Glk36OmpVb57p`
- 対象: `e2e80934..db3ada6b` 差分、計画書改訂5、調査メモ、F1/F2 記録、L2-fix2/L4-fix3 報告、Gradle rev5 ログ・テスト要約、ライブ run1 記録・証跡、改番/SHA メモ、`MobHeadbangService`/Test と b165 Step 7 差分、JUnit XML 集計、JAR エントリ一覧
- 判定: **VERDICT: PASS**（P0=0 / P1=0 / P2=0 / P3=5）

## 重大度別指摘表

P0 / P1 / P2: なし

| 重大度 | 場所 | 内容 | 修正案 |
|---|---|---|---|
| P3 | `docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md:3` | 状態行の承認記録は改訂4まで。改訂5は適用方式の変更（凍結個体 `lookAt`→`setRotation`・凍結個体 yawOffset 非適用）を含むが、その位置づけ（2026-12-19「村人向け追加対策を調査・実装」の範囲内の方式修正）が明記されていない | 状態行か改訂5履歴に「承認済みの村人向け追加対策の範囲内」と1行追記（新規数値・仕様の承認ではない旨） |
| P3 | `docs/audits/2026-12-19-B-260-live-b165-run1-result.md:20` | 「現在: 計画書改訂4 … L2 追加修正 … 実装中」が改訂5コミット後は陳腐化（当時の記録としては有効） | 「（run1 当時の記録）」注記または現状追記 |
| P3 | Gradle rev5 ログ `:84` / テスト要約 `:11-14` | ログは `BUILD SUCCESSFUL` のみで 592 件内訳なし（XML 集計由来）。当方が XML を read-only 再集計し fugu-jukebox 184 / fugu-companion-fabric 408、failures/errors/skipped 0 を独立確認 | ログ側にも XML 集計行を追記すると監査容易 |
| P3 | `docs/audits/2026-12-19-B-260-test-summary-rev5.md:16`、L4-fix3 報告 `:19` | `node --check` exit 0 の実行ログ未保存 | 出力を `docs/audits/` に保存 |
| P3 | `distribution/live-test/scenarios/b165-jukebox-sync.mjs:2250` | 無名村人の NoAI 不変確認は Phase A の1回のみ（OFF 後・再 ON 後はブタのみ）。実害小 | 任意で OFF 後・再 ON 後にも1回ずつ追加 |

## 確認した整合点（要点）
- **計画書改訂5との整合**: 凍結個体は `setRotation(bodyYaw, clampedPitch)`（体 yaw 維持・yawOffset 非適用・±40 clamp）、通常個体は `lookAt`。例外安全（解放個体別 try/catch・freeze 失敗時未登録・適用ループ try/finally・`close()` try/finally で Executor 停止到達・`isValid()` 例外保持）、管理下 `hasAI()` 再凍結、適用成功後 `appliedThisTick` 登録が計画どおり。
- **数値・仕様非変更**: `e2e80934..db3ada6b` は `MobHeadbangChoreography`・`JukeboxConfig`・`MobHeadbangFilter` 非変更、定数変更なし。hype 0.62・位相 90ms・yaw ±18°・ホップ 0.18・8グループ・config 12キー、`allow-tamed-pets` 緩和は不変。
- **既知リスク・受入境界**: NoAI 残留（NBT 永続）、Brain 全体停止、行商人デスポーン進行、凍結中プレイヤー NoAI 上書き、取引 UI・解放後 AI 復帰の実機未確認が計画書・調査メモ・L2-fix2 報告に明記。「検証済み」と誤認させる表現なし。範囲外移動は可能ならライブ、停止・reload・close は単体担保と切り分け明記。
- **変更境界**: `git diff --name-status e2e80934..db3ada6b` は docs、b165 scenario、fugu-jukebox Service/Test のみ。本番パス・`pins.json`・`secrets/`・他モジュール・`STATUS.md`/`NEXT-CONTEXT.md` 非変更。ブランチ全体 `8c95c460..db3ada6b` も計画 §4.4 の対象に収まる。HEAD=`db3ada6b`、追跡ファイル clean。
- **SHA・受付ID**: 計画書 `1A80E23E…`、調査メモ `673F00F3…` を現ファイルから再計算し renumber-note と一致。設計メモ `054A9B96…` 不変。Dot 受付ID `95c605a2…` 記録済み。
- **証跡**: JUnit XML 184+408=592 全 PASS（failures/errors/skipped 0）、`FuguCompanion-0.1.6-S9.jar` を `jar tf` 検査し BOT_HITS=0 を独立確認。ライブ run1 は FAIL のまま証跡 JSON・ログ・結果 md 保存、「未検証」扱い。計画書 §5 全項目未チェック、テスト要約が未実施（ライブ2回・CUT04 2回・4シナリオ回帰・Animated WebP・tick 計測）を明記。次手順記録あり。
- **コミット列**: `8b63a1b5` → `00a726ff` → `00cdcb31` → `db3ada6b` を確認。

## 確認範囲・未確認点
- 確認: rev5 コミット差分、計画書改訂4・5 全節、調査メモ、F1/F2 記録、L2-fix2/L4-fix3 報告、Gradle ログ・要約、run1 結果・ログ・証跡 JSON、改番/SHA メモ、サービス・テスト・b165 Step7 差分、JUnit XML 集計、JAR エントリ一覧。Read-Only・実行なし。
- 未確認（実行禁止）: 実機の凍結中 pitch 保持・NoAI ライフサイクル・取引 UI・解放後 AI 復帰、改訂5 ライブ再実行2回、実クライアント CUT04 2回、4シナリオ回帰、Animated WebP、多数セッション tick 計測。CLOSED は責任者独立レビュー後。
- 備考: パトロール中に F3/F4 記録の未追跡ファイルを確認（並列パトロール成果物、変更なし）。

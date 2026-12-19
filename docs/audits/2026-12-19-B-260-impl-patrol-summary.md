# B-260 実装後 独立パトロール 総括（全観点 PASS）

- 実施日: 2026-12-19
- 対象: 実装コミット `3630cff8`（L1〜L4）→ `4d68dbda`（パトロール④1回目修正）→ `d82f6608`（パトロール④ D2 修正、現 HEAD）
- 編成: 観点分割4体並列（① 純ロジック `ember-patrol`、② フィルタ/config/コマンド `ember-patrol`、③ サービス統合/性能/回帰 `ember-patrol`、④ シナリオ/証跡/境界 `opencode-go/subq-savant-1.4-free#max`）。各 Read-Only・新規セッション。④ は修正後に新規セッションで再確認を2回実施。
- 最終状態: **全観点で P0=0 / P1=0（受入可）**。

## 1. 判定履歴

| 観点 | 1回目 | 修正 | 再確認 | 最終 P0/P1/P2/P3 |
|---|---|---|---|---|
| ① 純ロジック | PASS | — | — | 0 / 0 / 0 / 5 |
| ② フィルタ/config/コマンド | PASS | — | — | 0 / 0 / 0 / 3 |
| ③ サービス統合/性能/回帰 | PASS | — | — | 0 / 0 / 1 / 5 |
| ④ シナリオ/証跡/境界 | FAIL（P1=1） | `4d68dbda` | FAIL（P1=1）→ `d82f6608` → **D3 PASS** | 0 / 0 / 0 / 7 |

- 記録: `2026-12-19-B-260-impl-patrol-A-choreography.md` / `-B-filter-config.md` / `-C-service-io.md` / `-D-audit-evidence.md` / `-D2-recheck.md` / `-D3-recheck.md`

## 2. 主な指摘と解消
- **④ P1（1回目）**: ブタ再召喚用 UUID ペア（attempt1〜3）の seed 差が 0.2075/0.2346/0.3079 で `|Δseed|>=0.5` を満たさず、再召喚で回復不能 → `4d68dbda` で実測 seed 判定＋kill→再召喚ループ＋360 tick タイムアウトへ全面改修、全候補ペア最小差 0.9409 を自己照合に追加。**解消**。
- **④ P1（D2）**: `settings.json` の直接確認が非同期永続化フラッシュ（100 tick=5秒周期）と競合し誤 FAIL → `d82f6608` で 200ms×35回（約7秒）ポーリング＋null は検証不成立 FAIL へ変更。**解消**。
- **④ P2（1回目・D2）**: `findCut04Mob` の type フィルタ、クモ 3×3 セル、歩行個体の相対ゲート、`ON_CALM2` ゲート、`confined` 導入によるクモ/歩行個体の判定分離（yaw は生値記録のみ）、Step 7 の settings 直接確認、未カバー項目の注記、拡張床の cleanup、`FUGU_SEED_EXCLUDE_CUT04` スイッチ。**解消**（拡張床の7ブロック残のみ P3）。

## 3. 残存 P2/P3（受入を妨げない）
- **③ P2-1**: 選定結果ゼロの eligible セッションがあると再スキャン判定のキー不一致で `getNearbyEntities` が 20Hz 化し得る（旧コード踏襲の既存挙動、正しさ・上限は不変）。§5 の tick 計測証跡で定量化してから次スライスで判断。
- **③ P3**: 再確認の短絡順序、close と遅延 Executor 生成の競合防御、失敗時捕捉、再確認コメント、テストギャップ。
- **④ D3 P3**: 拡張床 7 ブロック残（x9996..10002 / z10003）、ポーリング 7 秒固定（低 TPS 時の余裕）、既定 ON 確認の settings null 素通し、クモ Hype 相対 Pos ゲートなし、`node --check` ログ未保存、seed 除外時の過去 t3 メディア行、L4 報告の試行回数 note 記述。
- ①/② の P3: テストの境界ケース追加・コメント整合（任意）。

## 4. テスト・JAR 証跡（指揮官実行）
- 最終: `:fugu-jukebox:test` **165/165 PASS**、`:fugu-companion-fabric:test` **408/408 PASS**（計 573、failures=0/errors=0/skipped=0）、`compileClientBotJava` 成功、`node --check` 2件 exit 0、`FuguCompanion-0.1.6-S9.jar`（16,963,917 bytes）**BOT_HITS=0**。
- ログ: `docs/audits/2026-12-19-B-260-gradle-test-final.log`、要約 `docs/audits/2026-12-19-B-260-test-and-jar-summary.md`。

## 5. 次の工程
- 予約キュー経由の実機検証（ユーザー承認済み・非本番）:
  1. 2-Bot ライブ `b165-jukebox-sync` 2回連続
  2. 実クライアント `jukebox-v2` 2回連続（`-TimeoutSec 420` 必須）
  3. 共有シード影響の 4 シナリオ回帰（`jukebox-menu`/`jukebox-hud-customizer`/`jukebox-sub-import`/`jukebox-discover`）
  4. 証跡（スクショ・per-tick CSV/JSON・Animated WebP・status 出力・実効設定・timing.tsv 突合）を `docs/audits/2026-12-19-B-260-evidence-shots/` へ保存
- 結果は未検証のまま管理し、2回連続 PASS と独立確認後に計画書を CLOSED 化する。

# B-290 検証記録: 手持ちチケット右クリック単体引きの3リール演出強化

- 実施日: 2026-12-19
- 計画書: [B-290-GACHA-HELD-TICKET-REEL-JUICE.md](../batches/B-290-GACHA-HELD-TICKET-REEL-JUICE.md)
- 設計メモ: [2026-12-19-B-290-held-ticket-reel-juice-design.md](./2026-12-19-B-290-held-ticket-reel-juice-design.md)
- 証跡: [2026-12-19-B-290-evidence/](./2026-12-19-B-290-evidence/)
- 対象モジュール: `fugu-gacha`, `distribution`, `docs`
- 保護境界: 本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・人 OP 名は未接触。他レーン変更は未編集。

---

## 1. 実装概要
- **`GachaReelCeremony`（新規・純ロジック）**: レア/上振れ/天井/無料スピンから演出タイムラインを決定（通常 44 ticks≒2.2秒、高レア 54≒2.7秒、最高峰 60≒3.0秒、最大60）。停止 tick（16/28/final）、フェイク開始36/昇格44、ファンフレーム拍数・パーティクル数・タイトル色・ボスバー色・結果タイトル/サブタイトル・花火数を純関数化。
- **`GachaReelGui` / `GachaReelGuiListener`**: 既存27スロット・スロット番号・クリック契約・受取/再抽選/中断フローを維持しつつ、開封タイトル・ボスバー溜め・毎tickのデコイ更新・停止ごとの音/パーティクル/アクションバー・フェイク昇格・装飾ガラスを追加。完了時はボスバー非表示→結果表示→`GachaFx.revealHeldTicket`。閉じる/中断/再抽選時にボスバー・タスクを破棄し、中断時はタイトルも消去。
- **`GachaFx`**: `revealHeldTicket`（レア別タイトル/サブタイトル、レア別ファンファーレ音階、パーティクル、EPIC以上の実花火1〜3発、軽い `Particle.FLASH`、ActionBarOutbox結果サマリー）、`heldFakeout`（未昇格/昇格のタイトル・音・パーティクル・FLASH）、`tickSpin`/`stopReel` オーバーロード追加。既存FXメソッドの互換・挙動は不変。
- **抽選・台帳・確率・価格・天井・再抽選料金・C2S/S2Cプロトコル・Companion画面は未変更**。

---

## 2. 単体テスト
- 実行: `:fugu-gacha:test --no-daemon`
- 結果: **BUILD SUCCESSFUL / 53 suites / 399 tests / failures 0 / errors 0 / skipped 0**
- 内訳: 新規 `GachaReelCeremonyTest`（タイムライン境界・全レア×フラグの順序不変条件・最大60・色/文言/サブタイトル/花火数/fanfare/particle単調性・progressクランプ・null安全）＋既存 `fugu-gacha` テスト全件。`GachaFxTest` は既存維持＋純ガード追加。
- 証跡: [unit-tests.txt](./2026-12-19-B-290-unit-tests.txt) / [unit-tests-summary.txt](./2026-12-19-B-290-unit-tests-summary.txt)
- ライブシナリオ構文確認: `node --check distribution/live-test/scenarios/b290-held-ticket-reel.mjs` exit 0。

---

## 3. 独立パトロール（4 体並列）
| 担当 | 判定 | 件数 | 主な確認範囲 |
|---|---|---|---|
| Patrol-A（純ロジック・テスト） | **PASS** | P0=0 / P1=0 / P2=0 / P3=3 | タイムライン・境界・色/文言・純演出性・テスト |
| Patrol-B（GUI・ライフサイクル） | **PASS** | P0=0 / P1=0 / P2=0 / P3=4 | 既存スロット/クリック契約不変、tick処理、閉じる/再抽選/例外時の後始末、装飾 |
| Patrol-C（FX・ライブシナリオ） | **PASS** | P0=0 / P1=0 / P2=2 / P3=4 | 音/花火/パーティクル上限・onlineガード、シナリオ API/時間余裕、未検証明記 |
| Patrol-D（Savant 横断） | **PASS** | P0=0 / P1=0 / P2=3 / P3=7 | 計画/設計整合、不変契約、性能、検証十分性 |

- パトロール後修正: 軽い画面フラッシュ（`Particle.FLASH` 1〜2個、昇格時1個）を追加、閉じる時の `player.clearTitle()` 追加、ライブシナリオに「スピン中断→`/gacha resume` 再開→受取」ステップ追加、設計/計画の表現（通常区分にRARE単独含む・1tick更新）を修正。追加修正後に単体テスト再実行 PASS。
- 残置 P2/P3（非ブロッキング）: シナリオのチケット名JSON依存と消費確認フォールバックの弱さ（景品≥1と窓クローズで実質判定）、`heldFakeout` の未使用引数、高レア花火/竜音の二重演出（意図的な強め演出）、`abortSpinOnClose` 後方互換ラッパー、`Timeline` の fanfare/particle フィールドが GUI 未使用（Fx 側で再計算）、演出の主観評価。

---

## 4. ライブ実機検証（slot-2・2026-12-19 21:02〜21:11 JST）
- 配備: `stage-prod-26.2.ps1 -Target auto -StageS5 -StageS6F -StageNext -StageS9 -StageS10` 成功（manifest の FuguCore `b0d4b293…` / deploymentId `dc7dd225…` は変更なし、B-290 は FuguGacha.jar のみ更新）。証跡 [stage-prod-slot2-log.txt](./2026-12-19-B-290-evidence/stage-prod-slot2-log.txt)。
- **新規 `b290-held-ticket-reel`（slot-2）: 2 回連続 PASS**
  - Run1 `20261219-210203-slot-2-p43196` / Run2 `20261219-210248-slot-2-p35344`。各 5/5 ステップ・`fuguVia=0`・errors=1（既知 ProposalBridge verify 警告のみ）・properties/ops/config SHA 一致。
  - 観測結果: common 3リール停止 item≈0.88s / enchant≈1.38〜1.49s / level≈2.13〜2.24s、claimed。ボスバー「抽選中」観測・開封後クリア。legendary は停止 item≈0.87s / enchant≈1.50s / level≈2.24sで `fakeout=true`（「何かが光っている」系）観測。中断ステップ: スピン中 closeWindow→`bossbarBeforeClose=true`/`clearedAfterAbort=true`→`/gacha resume` で 27スロット再表示→停止順→受取成功。
  - 証跡: [run1 json](./2026-12-19-B-290-evidence/20261219-210203-slot-2-p43196-b290-held-ticket-reel.json) / [run2 json](./2026-12-19-B-290-evidence/20261219-210248-slot-2-p35344-b290-held-ticket-reel.json) / [run1 log](./2026-12-19-B-290-evidence/live-b290-run1.log) / [run2 log](./2026-12-19-B-290-evidence/live-b290-run2.log)
  - 初回（21:00 頃）は他レーン利用後の FuguCore claim-proof 台帳不整合（`core operations regressed below ledger minimum`）で `fuguVia=1`/FAIL。旧 anchor/db/外部 ledger を `b290-claim-proof-backup-slot-2` へ退避して再初期化後に上記 2 回連続 PASS（環境要因、5ステップ自体は初回も pass。証跡 [b290-run1-initial-claim-proof-mismatch.json](./2026-12-19-B-290-evidence/b290-run1-initial-claim-proof-mismatch.json)）。
- **既存回帰 `b175-gacha-reborn-core`（slot-2）: 2 回連続 PASS**
  - Run1 `20261219-210334-slot-2-p8064` / Run2 `20261219-210416-slot-2-p21040`。各 7/7 ステップ・`fuguVia=0`・errors=1（ProposalBridge のみ）・SHA 一致。証跡 [run1](./2026-12-19-B-290-evidence/20261219-210334-slot-2-p8064-b175-gacha-reborn-core.json) / [run2](./2026-12-19-B-290-evidence/20261219-210416-slot-2-p21040-b175-gacha-reborn-core.json)。
- **追加回帰 `b248-gacha-ticket-pity`（slot-2・1 回）: PASS**
  - `20261219-210507-slot-2-p47160`。15/15 ステップ・`fuguVia=0`・errors=1（ProposalBridge のみ）・SHA 一致（再抽選導線の回帰確認）。証跡 [json](./2026-12-19-B-290-evidence/20261219-210507-slot-2-p47160-b248-gacha-ticket-pity.json) / [log](./2026-12-19-B-290-evidence/live-b248-regression.log)。

---

## 5. 未検証・ユーザー最終確認
- **音の聴感・音量バランス**（ファンファーレ/雷/竜/花火）と**画面フラッシュ/実花火の実際の見え方**は Mineflayer では観測できないため未検証。コード・タイトル/ボスバー/スロット遷移/花火スポーン実装で担保し、最終的な「ゴリゴリ感」はユーザーの実クライアント確認とする。
- 実クライアント OpenGL のスクリーンショット目視（Visual QA）はチェストGUI/演出タイミングのため今回未実施。ロジック・スロット・ボスバー・中断/再開はライブ実機で 2 回連続確認済み。
- `b248` 追加回帰は 1 回のみ（新規 `b290` 2 回連続・`b175` 2 回連続が品質ゲート）。
- 保護対象（本番・`pins.json`・本番 DB・`secrets/`・人 OP 名）は未接触。

---

## 7. Fix-1（`Particle.FLASH` データ不足・2026-12-19）
- 初回 B-290 ライブ検証後、Paper ログに `[FuguGacha] gacha reel tick failed: missing required data class org.bukkit.Color` を確認。`Particle.FLASH` は Color データ必須で、未有効だったため legendary のフェイク昇格 tick で catch→即 finishReveal となり結果表示が早まっていた（スロット遷移は PASS していたが警告を見落としていた）。
- 修正: `Particle.FLASH` に `org.bukkit.Color.WHITE` を渡す。`revealHeldTicket` / `heldFakeout` の例外で本演出が止まらないよう try/catch で装飾フォールバック。
- 再検証: 単体 **53 suites / 399 tests PASS**、`b290-held-ticket-reel` **2 回連続 PASS**（Run1 `20261219-213010-slot-2-p44480` / Run2 `20261219-213057-slot-2-p52356`、各 5/5、`fuguVia=0`。legendary の最終停止が 2990ms / 2999ms＝約60tick に正常化し、Paper ログに `gacha reel tick failed` / `missing required data` なし）。`slot-2` の claim-proof 台帳は他レーン利用後の不整合を `b290-flash-claim-proof-backup-slot-2` へ退避・再初期化して再実行（環境要因）。証跡 [flash-fix-run1.json](./2026-12-19-B-290-evidence/flash-fix-run1.json) / [run2.json](./2026-12-19-B-290-evidence/flash-fix-run2.json) / [flash-fix-stage-prod-slot2-log.txt](./2026-12-19-B-290-evidence/flash-fix-stage-prod-slot2-log.txt) / [flash-fix-live-b290-run1.log](./2026-12-19-B-290-evidence/flash-fix-live-b290-run1.log) / [run2.log](./2026-12-19-B-290-evidence/flash-fix-live-b290-run2.log)。`b175` 2 回連続は Fix-1 前の同一ブランチ実装で確認済み（Fix-1 は手持ち演出の FLASH のみで b175 経路に影響なし）。
- main 統合: merge `5deb6e36`（2026-12-19、基準 main `d1bb2067`）。単体 53 suites / 399 tests PASS、`b290-held-ticket-reel` Fix-1 後 2 回連続 PASS（legendary 最終停止 2990ms/2999ms、警告なし）、`b175` 2 回連続は Fix-1 前の同一実装で確認済み。

## 6. main 統合
- 基準 main `506eb048`（B-288 統合後）へ `feat/b290-held-ticket-reel-juice` を `--no-ff` マージし、**merge `948eb93f`** を作成（2026-12-19 21:14 JST 頃、merge lease `lease-98efdf11e004`）。main 取り込み前に作業ブランチへ main をマージ済み（`8980f288`、対象ファイル重複なし）。取り込み後 `:fugu-gacha:test` は UP-TO-DATE で PASS。
- 実機検証は `1a0f8f54` 基準の B-290 実装に対して実施（main 取り込み差分は非 Gacha モジュールのみ）。manifest の FuguCore/deploymentId は変更なし（`b0d4b293…` / `dc7dd225…`）。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を main 上で更新。

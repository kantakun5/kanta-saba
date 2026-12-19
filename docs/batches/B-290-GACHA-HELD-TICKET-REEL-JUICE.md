# B-290: 手持ちチケット右クリック単体引きの3リール演出強化

- **状態**: `CLOSED PASS`
- **作成日**: 2026-12-19
- **基準 main**: `1a0f8f54`
- **ブランチ / worktree**: `feat/b290-held-ticket-reel-juice` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b290-held-ticket-juice`
- **設計メモ**: [2026-12-19-B-290-held-ticket-reel-juice-design.md](../audits/2026-12-19-B-290-held-ticket-reel-juice-design.md)
- **対象モジュール**: `fugu-gacha`（演出・チェストGUI・単体テスト）、`distribution`（ライブ検証シナリオ追記）、`docs`
- **保護境界**: 本番 `26.2 - コピー`、`pins.json`、本番 DB/playerdata、`secrets/`、人 OP 名は未接触。他レーン変更を削除・上書きしない。作業ブランチで `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は編集しない。

---

## 1. ユーザー確定仕様（2026-12-19 質問ツール回答）

| 項目 | 確定内容 |
|---|---|
| 対象 | **手持ちチケットを右クリックして単体（1枚）で引く経路**（`GachaTicketListener` → `GachaPullService.pullWithTicket` → `GachaReelGui`） |
| 演出の方向性 | **既存3リールチェストGUIを超強化**（既存スロット・受取/再抽選の流れ・中断動作を維持） |
| 強さ | **強め・操作優先**（タイトル/ボスバー溜め・レア別ファンファーレ・花火/パーティクル・フェイク昇格・軽い画面フラッシュ。過度な画面揺れや長すぎる拘束はなし） |
| 変更しないもの | 抽選確率・価格・天井・景品・チケット消費・台帳・再抽選料金・スロット番号・Companion画面。演出と表示のみ |
| 時間 | 既存 36 ticks（約1.8秒）→ 通常 44 ticks（約2.2秒）／高レア 54 ticks（約2.7秒）／最高峰 60 ticks（約3.0秒）。閉じれば従来どおり中断可能 |

---

## 2. ゴール / 非ゴール

### ゴール
- 手持ち右クリック単体引きの3リール開封が「ゴリゴリ」に感じられること。
  - 開封開始のタイトル＋ボスバー進行＋リールごとの停止音/パーティクル/アクションバー通知
  - レアリティ/上振れ/天井/無料スピンに応じたフェイク昇格と結果演出（タイトル・サブタイトル・花火・雷/竜・ファンファーレ）
  - 結果表示後は従来どおり「受け取る」「再抽選」が即操作可能。操作不能や過剰な拘束を起こさない
- 抽選・消費・再抽選・受取の既存挙動と台帳記録は **完全に不変**。
- 既存スロット番号（11/13/15/22/24/10/12/14/16）と `GachaReelGuiListener` の操作契約を維持。
- 閉じる/中断/再抽選リプレイ時にボスバー・タスク・表示が残留しない。
- 新規ライブシナリオで右クリック→3リール停止→受取までを実機 2 回連続検証する。

### 非ゴール
- Companion 全画面演出への統一（今回は選ばず）
- 画面揺れ・強いフラッシュ・3秒超の溜め
- 抽選ロジック、確率、価格、天井、景品、台帳スキーマ、C2S/S2C プロトコル変更
- GOKUJO 単体当選演出（既存 `GachaFx.gokujoWin` のまま）

---

## 3. ロック判断（このバッチで変えないこと・契約）

| 項目 | 内容 |
|---|---|
| 抽選結果 | 開封前にサーバーで確定済み。演出は結果を参照するだけで再抽選・確率変更・早送り抽選をしない |
| 台帳/消費 | `pullWithTicket` の `consumeTicketWithProof` → 単一TX履行 → `openSessionGui` 導線は不変。チケット1枚消費・履歴・pity・LifeNotes は変更なし |
| GUI契約 | 27スロット、slot 11=アイテム / 13=エンチャント / 15=レベル / 22=受取（再抽選メニューではキャンセル）/ 24=再抽選 / 10/12/14/16=再抽選種別。`ClickType.LEFT/RIGHT` のみ有効、SPINNING中クリック無効、ドラッグ取消を維持 |
| 中断/閉じる | スピン中に閉じた場合は従来のメッセージ（`/gacha resume` 案内）を出し、タスク停止・ボスバー非表示。結果表示後の閉じるは従来どおり確定 |
| 再抽選 | `replayAfterReroll` は新結果でタイムラインを再計算して再生。料金・回数制限・確定処理は不変 |
| パフォーマンス | 音/パーティクルは 1 回あたり最大 3 秒。実花火エンティティは高レア以上のみ少数、竜/雷音は控えめ音量。既存の単一 `BukkitTask` 内で 1 tick あたりリール3枠・ボスバー進捗・タイマーを更新（1 tick 1 タスク、最大60 tick）。`Particle.FLASH` は高レア/上振れ/昇格時のみ1〜2個の軽いフラッシュで、画面揺れ・白画面はなし |
| UIデザイン | 既存チェストGUIの枠・色・非ネオン方針を維持。装飾ガラスは既存の落ち着いた色（灰/茶/レア色）で、Win95/ネオン背景や意味不明な `...` 切れを入れない |
| 保護対象 | 本番・`pins.json`・本番 DB・`secrets/`・人 OP 名は非接触 |

---

## 4. 実装概要（詳細は設計メモ）

### 4.1 新規純ロジック `GachaReelCeremony`
- レアリティ/上振れ/天井/無料スピンから演出タイムラインを決定（通常44 / 高レア54 / 最高峰60 ticks、停止tick・フェイク開始/昇格tick・ファンファーレ拍数・パーティクル数）。
- レア別タイトル色・ボスバー色・結果タイトル/サブタイトル文字列・パーティクル種別を純関数で提供。
- 単体テストで時間境界・停止順・最大3秒以内・タイトル文言・色・ランキング（通常 < 高レア < 最高峰）を固定。

### 4.2 `GachaReelGui` / `GachaReelGuiListener`
- 27スロットを装飾ガラスで整え、開始時にタイトル「✦ ガチャ開封 ✦」＋サブタイトル（券種/1枚）を表示。
- 開封中はボスバー（抽選中 → フェイク昇格で色/文言変更）とアクションバー（`ActionBarOutbox.show("FuguGacha", ...)`）で進行を表示。
- 1 tick ごとにリールのデコイ表示更新、停止 tick で各リール確定＋停止音＋小パーティクル＋アクションバー通知。
- 高レア/上振れ/天井/無料スピンでは終盤にフェイク演出「…何かが光っている…！」、最高峰では「✦ 昇格!! ✦」を追加。
- 完了時はボスバーを非表示にし、`GachaFx.revealHeldTicket` を呼び出して結果演出。`Holder` にボスバー/タイムライン/フェイク状態を保持し、閉じる/中断/再抽選で後始末。
- `GachaReelGuiListener.onClose` は `GachaReelGui.onInventoryClosed` 経由に統一し、ボスバー非表示・タスク停止・従来メッセージを保証。

### 4.3 `GachaFx` 結果演出
- `revealHeldTicket(player, session, plugin)`: レア別タイトル/サブタイトル（上振れ/天井/無料スピン表記）、ファンファーレ音階、パーティクル（レア別＋高レアは花火/トーテム/END_ROD）、高レア以上の実花火（LEGENDARY 1 / GODLIKE・MORIMORI 2 / GOKUJO 3 発、色はレア色）、アクションバー結果サマリー、既存の上振れチャット表示は維持。
- `heldFakeout(player, upgraded, rarity, plugin)`: フェイク開始/昇格のタイトル・ハートビート/雷音・END_ROD パーティクル。
- 既存 `ticketAcquired` / `gokujoWin` / `gokujoMiss` / `reveal` の挙動は不変（他経路を壊さない）。

### 4.4 ライブ検証シナリオ
- `distribution/live-test/scenarios/b290-held-ticket-reel.mjs` 新規:
  - RCON で `fugubot1` にチケット付与 → ホットバー選択 → `bot.activateItem()` 右クリック
  - 27スロット「ガチャ」ウィンドウが開くこと、`bossBarCreated` で「抽選中」を確認
  - 時間経過で slot11/13/15 が順に確定表示へ変わること（各停止順）、終了後 slot22「受け取る」と再抽選ボタン、ボスバー消滅を確認
  - slot22 をクリックして受け取り、ウィンドウが閉じ、チケット消費・景品付与を確認
  - 追加で高レア（例: `gacha ticket give legendary 1`）を右クリックし、高レア用の長いタイムライン／ボスバー文言（`…何かが光っている…`）が観測できること（可能なら）。Mineflayer で検出不能な音/画面フラッシュは未検証と記録し、UIの見た目・手触りはユーザー確認。
- 既存 `b175-gacha-reborn-core` も回帰として 2 回連続実行。

---

## 5. 検証計画

1. **単体テスト**: `:fugu-gacha:test --no-daemon` 全実行（新規 `GachaReelCeremonyTest` と既存 `GachaFxTest`、全 fugu-gacha テスト）。必要なら `:fugu-core-plugin:test` は未変更のため対象外。結果を `docs/audits/2026-12-19-B-290-unit-tests.txt` に保存。
2. **独立パトロール 4 体**（Ember×3＋Savant×1、Read-Only）: 演出タイムライン/操作・中断・台帳不変/テスト/コード品質を観点分割。P0/P1=0 まで修正。
3. **ライブ実機（slot-2 予約・2 回連続）**: `stage-prod` 前に `:fugu-gacha:jar` ビルド・必要なら `stage-prod-26.2.ps1` で配備し、新規 `b290-held-ticket-reel` 2 回連続 PASS＋回帰 `b175-gacha-reborn-core` 2 回連続 PASS。証跡を `docs/audits/2026-12-19-B-290-evidence/` に保存。演出の主観（音の気持ちよさ・画面の派手さ）はユーザー確認。
4. **ドキュメント**: 計画書 `CLOSED`、`docs/audits/2026-12-19-B-290-verification.md`、`main` 統合後に `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新。
5. **保護対象**: 本番・`pins.json`・本番 DB・`secrets/`・人 OP 名は非接触。他レーン変更を保持。

---

## 6. 完了結果（2026-12-19）
- **単体**: `:fugu-gacha:test` **53 suites / 399 tests / failures 0 / errors 0 / skipped 0**（[unit-tests-summary.txt](../audits/2026-12-19-B-290-unit-tests-summary.txt)）。
- **独立パトロール**: 4 体（Ember×3＋Savant×1）すべて **PASS（P0=0 / P1=0）**。パトロール後小修正: `Particle.FLASH` 追加、閉じる時 `clearTitle`、中断→`/gacha resume` ライブ検証追加。
- **実機（slot-2）**: 新規 `b290-held-ticket-reel` **2 回連続 PASS**（各 5/5・`fuguVia=0`。3リール停止順、ボスバー、legendary フェイク、スピン中中断→`/gacha resume`→受取を確認）。既存回帰 `b175-gacha-reborn-core` **2 回連続 PASS**（各 7/7）、`b248-gacha-ticket-pity` 追加回帰 1 回 PASS（15/15）。初回の claim-proof 台帳不整合は他レーン利用後の環境要因として退避・再初期化済み。
- **証跡・詳細**: [2026-12-19-B-290-verification.md](../audits/2026-12-19-B-290-verification.md) / [2026-12-19-B-290-evidence/](../audits/2026-12-19-B-290-evidence/)。
- **未検証**: 音の聴感・画面フラッシュ/実花火の見え方・実クライアント目視（ユーザー最終確認）。実クライアント Visual QA は未実施。
- **保護**: 本番・`pins.json`・本番 DB・`secrets/`・人 OP 名は未接触。
- **main 統合**: merge `948eb93f`（2026-12-19、基準 main `506eb048` へ `--no-ff`。対象ファイル重複なし。main 取り込み後 `:fugu-gacha:test` PASS）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新済み。

## 7. Fix-1（`Particle.FLASH` データ不足の修正・2026-12-19）
- **不具合**: Fix-5 後の画面フラッシュ追加で `World.spawnParticle(Particle.FLASH, location, count, 0,0,0,0)` をデータなしで呼んだため、Paper 26.2 で `missing required data class org.bukkit.Color` の `RuntimeException` が発生。legendary 開封のフェイク昇格 tick（44）で例外→`GachaReelGui` の catch が `finishReveal` を即実行し、3リール最終停止（59 tick目）前に結果表示へフォールバックしていた（ライブシナリオはフォールバックでも PASS していたため見逃し。Paper ログの WARN で検知）。`revealHeldTicket` の FLASH も同例外で、花火・ファンファーレ・ActionBar の一部が実行されない可能性があった。
- **修正**: `Particle.FLASH` のスポーンに `org.bukkit.Color.fromRGB(0xFFF8E0)` の data を渡すオーバーロードへ変更（count=1）。`revealHeldTicket` と `heldFakeout(upgraded=true)` の全箇所を try/catch で隔離し、FLASH 失敗時も本演出を継続。
- **検証**: `:fugu-gacha:test` **53 suites / 399 tests PASS**、slot-2 再配備、`b290-held-ticket-reel` **2 回連続 PASS**（legendary 最終停止 2990ms/2999ms、Paper ログに `gacha reel tick failed` なし）。main 統合 `5deb6e36`。

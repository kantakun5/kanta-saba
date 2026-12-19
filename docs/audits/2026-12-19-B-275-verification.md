# B-275 Wave B 検証記録（弱点属性・体勢ゲージ・9ボス固有深化）

- **実施日**: 2026-12-19
- **ブランチ / Worktree**: `feat/b275-boss-wave-b` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b275-boss-wave-b`
- **基準 main**: `5e6fc95a`
- **計画書**: [B-275-BOSS-WAVE-B.md](../batches/B-275-BOSS-WAVE-B.md)（親: [B-251-BOSS-LIFE-CIRCULATION.md](../batches/B-251-BOSS-LIFE-CIRCULATION.md) §3.4）
- **最終検証コード**: `0f48428a`（下記コミット履歴参照）
- **保護**: 本番 `26.2 - コピー`・`pins.json`・本番 Gateway/playit/DB・`secrets/`・人 OP 名 5 名は未接触。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は本ブランチでは未編集（統合後に main 側で更新）。

## 0. 総括

| ゲート | 判定 | 概要 |
|---|---|---|
| 単体テスト（7 モジュール `--rerun-tasks`） | **PASS** | **3,284 tests / failures 0 / errors 0 / skipped 1**（既知 `PlayerdataPathsTest` のみ）。main 取り込み後（fabric 新規テスト込み）**3,318 tests / failures 0 / errors 0 / skipped 1**。[単体一覧](2026-12-19-B-275-unit-tests.txt) |
| 独立パトロール（初回） | 指摘あり → 修正 | Ember 3 体 FAIL（P0 1・P1 3・P2 多数）／SubQ Savant はツールタイムアウト後、再パトロールで実施 |
| 独立パトロール（再・4 体） | **PASS** | Ember ×3 + SubQ Savant ×1（異種クロス）すべて **P0/P1/P2 = 0**（残件は P3 のみ） |
| 2-Bot ライブ（`b275-boss-wave-b`） | **PASS（2 回連続）** | `slot-2`、各 10/10 ステップ、`fuguVia=0`、`errors=1`（既知 `FuguProposalBridge` DEVELOPMENT 警告のみ）。Run1 `20261219-134240` / Run2 `20261219-134424` |
| 既存回帰ライブ（レイド） | **PASS** | `b149-raid-reborn`（5/5、`fuguVia=0`）、`b173-raid-abyss-events`（5/5、`fuguVia=0`） |
| 既存回帰ライブ（combat） | 実行不可（環境要因） | `combat-b241`（実クライアント）・`combat-reborn-p1`（ライブ）は検証スロットの訓練かかし設置台帳が `ledger unavailable`（`inspectPlacedDummyOriginsAsync` の backfill 未完了）で停止。B-275 差分起因のエラーなし（`fuguErrors=0`）。代替として `fugu-combat` 全 310 テスト PASS＋実クライアント `boss-wave-b` で `TARGET_BAR` を検証 |
| 実クライアント OpenGL（`boss-wave-b -RequireCompanion`） | **PASS（2 回連続）** | `slot-2`、各 **10 枚**撮影・全ステップ PASS、`reportPass=True`・`clientExitCode=0`・`serverFuguErrorCount=0`・Companion ゲート `verified=True`。Run1 `20261219-142017` / Run2 `20261219-142153`（シナリオ改善後の最終撮影） |
| 独立 Visual QA（Gemini 4 Neon High・20 枚） | **PASS** | 初回 12 枚は P0 2・P1 1 → シナリオ改善（`e2b4e165`）・再撮影 20 枚で **P0=0 / P1=0 / P2=0 / P3=4**（軽微のみ） |
| 検証スロット復元 | **PASS** | `slot-2` 3,570 / 3,570 ファイル SHA-256 一致（diff=0/missing=0/extra=0）、外部 claim-proof 台帳 1/1 一致。`slot-3` は使用前バックアップへ復元（2,363 ファイル・外部台帳ハッシュ一致）後にリース解放、以後の差分は同スロットを取得した別レーンの利用分 |
| main 統合 | **PASS** | main（`17073a3f`）取り込みの競合なし（`71f7af41`）→ main へ統合 **`76f5862d`**。取り込み後 7 モジュール **3,318 tests / failures 0 / errors 0 / skipped 1** |

## 1. 実装コミット

| コミット | 内容 |
|---|---|
| `9d46728e` | 計画書 `docs/batches/B-275-BOSS-WAVE-B.md` 作成 |
| `5988dfd0` | Wave B 本体（共通コア・ハント 5 ボス深化・レイド 4 ボス深化・元素伝播・TARGET_BAR/ロビー弱点表示） |
| `73f95436` | 検証シナリオ（ライブ `b275-boss-wave-b`・実クライアント `boss-wave-b`）追加 |
| `f2687258` | 初回パトロール指摘修正（Zone リーク・レイド TARGET_BAR 対象化・テレグラフ維持・ウォーデン同時発動順序・UI 幅/圧縮・氷牢/帯電/遷移デバッグ等） |
| `5f0aba75` | FuguCore.jar 更新に伴う `distribution/manifests/platform-s0-s3.json` の sha256 / deploymentId 更新（`efbd5238...` / `45e22ee9...`） |
| `8015e9e8` / `8e8b6b30` / `98affa7e` / `28293470` | ライブシナリオ修正（コロシアム合流・近接 TP・耐性/ヒット間隔・残存ボス掃除） |
| `20a10676` | 実クライアント Bot のボス検出 fallback・診断 |
| `72af26f3` | 再パトロール 4 の P2/P3 対応（0 ダメージ蓄積ガード、メテオ二段目予兆のパーティクル化） |
| `0f48428a` | 実クライアント検証で顕在化した `CombatCompanionBridge.pushImmediate` の非同期呼び出し（SQLite ライタ → AsyncCatcher）をメインスレッドホップで解消 |
| `e2b4e165` | 実クライアント Bot シナリオ改善（全 5 ボス選択ロビー撮影・TARGET_BAR 描画待ち・レイドチェスト lore ホバー） |

### 実装要点（確定仕様との一致）
- 弱点 9 件: ニッキルム=雷、チョガス=光、イグニス=氷、グラキエス=炎、アシュヴァルド=自然、アイアン・ウォーデン=雷、アーク・リッチ=光、フォージ・タイタン=氷、ヴォイド・ソヴリン=光（`BossWeaknessCatalog` に固定、`BossResidueCatalog` ID と一致テスト）。
- 共通体勢: 0〜100、+2/+4（弱点×2）/ジャスト回避 +12/カウンター +12/部位破壊 +25、100 で 3.0 秒崩し＋被ダメ 1.5 倍、終了後 20 秒再蓄積停止。config `hunt.stance.*` / `raid.stance.*` で調整可。
- 既存ブレイク窓との優先: アーク・リッチ（0.50/1.35）、フォージ・タイタン（1.40）、ヴォイド・ソヴリン（0.50/1.45）の既存倍率は不変。既存窓・過熱中は共通蓄積を凍結し、共通 1.5 倍は既存倍率 1.0 のときのみ（非乗算）。柱破壊 +25 は凍結中も加算し、凍結解除後の初回有効打で崩しを発動（自動発動なし）。
- アシュヴァルド: 既存 `AshvaldStanceTracker`・10 技・2 形態・パリィ/ヒット・スタッガーは不変。`BossStanceRegistry` へ可視化専用ビュー（`displayOnly`、進捗=(1-current/max)×100）のみ公開。
- 固有深化: ニッキルム（ビーム中背面×2、帯電中雷ヒットに追加 +4 を 1 回）、チョガス（雄叫びは既存醸造解除・Priest 浄化・BossPrep POTION_CLEANSE 短縮と整合、棘床 3 箇所 r=2.0/4.0s/0.5s 毎 1.5、`HuntGroundAoE` 予兆）、イグニス（溶岩床 3 箇所 r=2.2/8.0s/2.0＋着火 20t、氷属性ヒットで 4.5m 以内最近接を 10s 安全床・再燃なし、メテオ二段目はパーティクル内側リングで表示枠を追加消費せず）、グラキエス（氷牢耐久 20・炎ヒット −10・他者攻撃肩代わり −5・右クリック −5/0.5s CD・解除演出/自然失効/浄化対応）、アシュヴァルド（可視化のみ）、ウォーデン（初回 6s/以降 12s 間隔/4s 鉄壁構え、正面 120° 被ダメ −50%、背面 +20/弱点 +40 でシールドブレイク 2s 窓・共通崩しと非同時）、アーク・リッチ（呪縛詠唱中に最大 HP 8% 累積で中断・爆発なし）、フォージ・タイタン（既存維持・優先）、ヴォイド・ソヴリン（斬り/パルス解決後 1.5s 反撃窓の弱点ヒット ×2）。
- 表示・通信: `TARGET_BAR` は `target` JSON の任意キー（`weakness/stance/stanceMax/stanceBroken/staggerRemainMs/stanceLockedMs`）のみ追加し省略時は従来 JSON と完全一致。旧 7 引数/12 引数互換維持。矩形 192×35・`CombatHudLayout` 不変。弱点チップ・体勢細バー・崩し/ロック残り時間はサーバー値のみ使用、F9 低モーション時静止。`/hunt` 54 枠 GUI・Companion ハントロビー（FHL1 v1 不変で既存 lore 行に弱点追加、圧縮時も元素保持）・レイド チェスト GUI・Companion レイド画面（幅実測で弱点保持、ツールチップに体勢説明）へ追記。新規画面/タブ/チャネル/モジュールなし。

## 2. 単体テスト
- 最終（`0f48428a`）: 7 モジュール **3,284 tests / failures 0 / errors 0 / skipped 0（1 件は既知環境依存 `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`）**。内訳・新規テストは [2026-12-19-B-275-unit-tests.txt](2026-12-19-B-275-unit-tests.txt)。
- main 取り込み後（`71f7af41`、B-281/B-276 等の新規テスト込み）: 7 モジュール **3,318 tests / failures 0 / errors 0 / skipped 1**（`fugu-companion-fabric` 480→514。内訳は単体一覧末尾参照）。
- 既存テスト期待値変更は `HuntLobbyCodecTest`（FHL1 v1 の lore 先頭に弱点行 +1、ワイヤ形式・末尾契約は不変）のみ。その他は新規テスト追加のみで既存期待値無修正 PASS。
- パトロール修正中の一時的な統合テスト失敗（B1 並行追記中の旧コンパイル拾い 1 回）は再実行で解消済み。

## 3. 独立パトロール

### 3.1 初回（`5988dfd0`、Ember ×3）
- **パトロール 1（コア・ハント）: FAIL**
  - P0-1: 棘床/溶岩床の `HuntGroundAoE.Zone` リーク（`pollDue`/`spawn` 等の暗黙 prune により `close()` 未実行→全域表示枠 160 を枯渇）。
  - P2-1: グラキエス氷牢が醸造 `cleanse` 後も残存、自然失効時の効果除去なし。
  - P2-2: ニッキルム帯電ボーナスが崩し/ロック中でも消費され、`endCharged` の終了保証なし。
  - P2-3: チョガス未使用メタデータの残留。
  - P3: 遷移デバッグ取りこぼし、Ashvald 過渡時刻、`HuntIncomingDebugTest` の Unsafe 依存、`HuntGui` lore テスト無し。
- **パトロール 2（レイド・戦闘同期）: FAIL**
  - P1-1: `CombatTargetTracker.isBossTarget` に `fugu_raid_boss` タグが無く、レイド 4 ボスの `TARGET_BAR` 体勢任意フィールドが常時省略。
  - P2-1: レイド共通崩し開始で進行中テレグラフを取消（計画 §2.2「進行中テレグラフはそのまま解決」違反）。
  - P2-2: ウォーデンで同一ヒットに共通崩しとシールドブレイクが同時発動し得る。
  - P3: ヴォイド反撃窓の負クロック、鉄壁開始通知の取りこぼし、投射物帰属テスト。
- **パトロール 3（クライアント UI・通信）: FAIL**
  - P1-1: Companion ハントロビー圧縮（`compactGuideLine`）でアシュヴァルド等の弱点元素が消える。
  - P1-2: Companion レイド画面のカード/詳細で `trimText` により弱点元素が切れる。
  - P2-1: 可視性・座標非重なり・F9 のテスト不足。
  - P3: デバフポップと体勢バーの 1px 重なり、レイド画面の体勢説明不足、`HuntLobbyCodecTest` 変更記録。
- **SubQ Savant 初回**: 呼び出しがツールタイムアウト（結果未取得）。修正後の再パトロールで実施。

### 3.2 再パトロール（`f2687258`、4 体・新規セッション）
- **再パトロール 1（Ember・コア/ハント）: PASS（P0/P1/P2=0、P3 4 件）** — Zone リーク解消（明示 `pruneExpired` のみ削除・prune→close→pollDue 順・`coolNearest` 失効除外）、氷牢 cleanse/自然失効/退出、帯電トークン＋ブロック中未消費、雄叫びマーカー全撤去、遷移デバッグ/Ashvald 時刻/`HuntGui` lore テストを確認。
- **再パトロール 2（Ember・レイド/戦闘同期）: PASS（P0/P1/P2=0、P3 3 件）** — `fugu_raid_boss` 対象化＋PIGLIN_BRUTE/STRAY テスト、崩し開始時のテレグラフ維持、ウォーデン処理順序（シールド先行・共通崩し中スキップ・凍結同期）、負クロック反撃窓、開始通知ワンショット、投射物帰属を確認。
- **再パトロール 3（Ember・クライアント UI/通信）: PASS（P0/P1/P2=0、P3 3 件）** — ハントロビー弱点行の元素保持（全 5 ボス）、`RaidTierDisplayLines` の 134/282px 幅検証（実 Tier 名で収まること）、HUD 座標非重なり・F9、ポップ重なり解消、ツールチップ説明、JSON/引数互換を確認。
- **再パトロール 4（SubQ Savant 1.4 Free max・異種クロス）: PASS（P0/P1/P2=0、P3 5 件）** — B-251 §3.4 網羅、9 ボス弱点・数値・優先・深化・増殖/消失/多重計上・後方互換・既存非破壊を確認。P2 2 件（計画書の雄叫びメタデータ記述不一致、0 ダメージヒットの蓄積ガード）および P3 1 件（メテオ内側リングの表示枠枯渇）は `72af26f3` と計画書更新で是正済み。

### 3.3 残 P3（非ブロッキング・後続改善候補）
- ハント床 tick の prune 先行によりラグ時に未処理ダメージ間隔が落ちる可能性（通常間隔では実害なし）。
- Ashvald 可視化残り時間の数 ms ドリフト（表示専用）。
- 氷牢の死亡リスポーン経路の即時解放なし（最大 7 秒で自然失効）、`shutdown` 時の凍結/鈍足効果除去は自然終了に委譲。
- 深化床・氷牢の時刻が壁時計（単調クロック方針はゲージ本体では遵守）。
- 棘床/溶岩床の円が一部重なり、重複位置ではダメージが 2 床分になる（3 箇所配置の幾何による）。
- ウォーデン鉄壁の正面 −50% は共通崩し 1.5 倍と乗算され 0.75 倍になり得る（計画の独立適用どおり）。
- `HuntIncomingDebugTest` / `RaidBossStanceWaveBTest` のモック生成に `sun.misc.Unsafe` を使用（JDK/Paper 固定環境向け）。
- `RaidTierDisplayLinesTest` のフィクスチャが合成表示名（実 `RaidTier` 名でも幅内であることは再パトロール 3 が数値確認）。
- 不可視の実機手触り（F9 低モーションの動き・アニメーション）は静止画とコードテストでの確認に留まる。

## 4. 2-Bot ライブテスト
- **環境**: `slot-2`（Paper 26.2-87、port 1124 / RCON 25576）。`slot-2` をバックアップ後に stage-prod で最終コードを配備し、`live-test.ps1 -NoCoord`（外部 coord リース取得）で実行。
- **Run1**: `20261219-134240-custom-p648-b275-boss-wave-b.json` → **PASS（10/10、`fuguVia=0`、`errors=1` 既知 `FuguProposalBridge` DEVELOPMENT 警告のみ）**
- **Run2**: `20261219-134424-custom-p34628-b275-boss-wave-b.json` → **PASS（10/10、同上）**
- 証跡: [live-test-run1.json](2026-12-19-B-275-evidence/live-test-run1.json) / [live-test-run2.json](2026-12-19-B-275-evidence/live-test-run2.json)

### 確認ステップ（両 Run 共通・計 10 ステップ）
| # | 確認内容 | 結果 |
|---|---|---|
| 1 | 2 ボット join・コロシアム設定/合流・残存ボス/追加モブ掃除・耐性/再生付与 | PASS |
| 2 | `hunt start nikillum`（`encounter=` / `kit=nikillum` / HP 580 / participants=2）＋ボス近接配置 | PASS |
| 3 | 通常ヒット 1 回目: `hunt debug stance ... kind=NORMAL weak=false gained=2.0 gauge=2.0 breakStarted=false blocked=false` | PASS |
| 4 | 2〜50 回目: 既定 +2 で 50 回目に `gauge=100`・`breakStarted=true`、49 回目以前は早期崩しなし | PASS |
| 5 | 崩し中ヒット: `blocked=true gained=0 gauge=100`、`hunt debug stance incoming multiplier=1.5` | PASS |
| 6 | 崩し終了: `event=break_end gauge=0`（3 秒後） | PASS |
| 7 | ロック中ヒット: `blocked=true gained=0 gauge=0` | PASS |
| 8 | 20 秒ロック終了: `event=lock_end gauge=0` | PASS |
| 9 | ロック終了後再開: `gained=2.0 gauge=2.0 blocked=false` | PASS |
| 10 | クリーンアップ（`hunt stop`・ボス/追加モブ削除・deop 等） | PASS |

- 補足: 検証前の試行で、検証スロット固有の環境要因（永続アリーナがコロシアムだった／`/damage` の無敵時間とボット被弾死亡／コロシアム残存ボスの誤選択／他レーンの FuguMap 8890 ポート使用）をシナリオ側で吸収した（耐性 V・ヒット間隔 0.8 秒・コロシアム残存掃除・検証中のみ `internal-port: 8895` へ変更し、バックアップ復元で 8890 に戻した）。
- **既存回帰（レイド・最終ステージ）**:
  - `b149-raid-reborn`: **PASS（5/5、`errors=1` 既知 ProposalBridge、`fuguVia=0`）** — [live-test-b149-raid-reborn.json](2026-12-19-B-275-evidence/live-test-b149-raid-reborn.json)
  - `b173-raid-abyss-events`: **PASS（5/5、`errors=1` 同上、`fuguVia=0`）** — [live-test-b173-raid-abyss-events.json](2026-12-19-B-275-evidence/live-test-b173-raid-abyss-events.json)
- **既存回帰（combat）実行不可の詳細**: `combat-b241`（実クライアント、`slot-3`）および `combat-reborn-p1`（ライブ、`slot-3`）は、`/combat admin dummy` が「所有上限（2体）に達しているか確認できないため配布できません」となり停止。サーバーログは `[FuguCombat] dummy quote failed: ledger unavailable`（`TrainingDummyPlacementStore.inspectPlacedDummyOriginsAsync` の `backfillComplete=false`/`hasPendingTransition`）で、検証スロットの既存訓練かかし設置台帳状態による環境要因。B-275 差分起因のエラーはなし（`fuguErrors=0`、`combat-b241` のうちダミー以前の 6 ステップ—B-241 メニュー・`TARGET_BAR` レイアウト 192×35・スタンス/盾表示—はすべて PASS）。`combat-reborn-p1` も同原因でダミー配置のみ失敗。代替証跡として `fugu-combat` 全 310 単体テスト PASS と、実クライアント `boss-wave-b` での `TARGET_BAR` 通常/崩し/ロック表示 PASS を記録する。`slot-3` は使用前にバックアップし、検証後すみやかに完全復元・リース解放済み。

## 5. 実クライアント OpenGL 検証（`boss-wave-b -RequireCompanion`）
- **実行**: `slot-2` で 2 回連続。`reportPass=True`、`clientExitCode=0`、`timedOut=False`、`serverFuguErrorCount=0`、Companion ゲート `verified=True` / `gateEnabled=True` / `configureAccepted=True` / `legacyFailOpen=False`。`config.yml`/`server.properties`/`ops.json` の SHA-256 復元一致。
- **Run1**: `20261219-142017-slot-2-p45088-boss-wave-b` → **PASS（10 枚、hits=51）**
- **Run2**: `20261219-142153-slot-2-p17168-boss-wave-b` → **PASS（10 枚、hits=51）**
- 証跡: [real-client-run1/](2026-12-19-B-275-evidence/real-client-run1/) / [real-client-run2/](2026-12-19-B-275-evidence/real-client-run2/)（各 10 PNG＋`report.json`＋`summary.json`）
- 補足: 初回の 6 枚撮影（Run1 `20261219-134610` / Run2 `20261219-134749`、各 `reportPass=True`・`fuguErrors=0`）に対し独立 Visual QA が「`02` で TARGET_BAR 未描画（状態受信直後の同一フレーム撮影）、`06` でチェスト lore ツールチップ未ホバー、`01` で選択中ニッキルム以外の 4 ボス弱点が画面外」を指摘。`e2b4e165` でクライアント Bot シナリオを改善（TARGET_BAR 条件 4 tick 保持後撮影、5 ボスすべてを順に選択して `01`〜`01e` 撮影、Tier 1 スロットへカーソルホバーしてツールチップ表示）し、同一の製品コード（`0f48428a`）を再ステージして 2 回連続で再撮影した（各 `reportPass=True`・`fuguErrors=0`）。

### 撮影内容とステップ結果（最終・両 Run 共通）
| 画像 | 確認内容 | 結果 |
|---|---|---|
| `01-hunt-lobby-weakness.png` | Companion `/hunt` ロビー（ニッキルム選択）: `弱点: 雷（弱点命中で体勢蓄積×2）` | PASS |
| `01b-hunt-lobby-chogath.png` | チョガス選択: `弱点: 光（弱点命中で体勢蓄積×2）` | PASS |
| `01c-hunt-lobby-ignis_rex.png` | イグニスレックス選択: `弱点: 氷（弱点命中で体勢蓄積×2）` | PASS |
| `01d-hunt-lobby-glacies_mech.png` | グラキエス選択: `弱点: 炎（弱点命中で体勢蓄積×2）` | PASS |
| `01e-hunt-lobby-ashvald.png` | アシュヴァルド選択: `弱点: 自然（弱点表示のみ・既存体勢は不変）` | PASS |
| `02-target-bar-weakness-stance.png` | ニッキルム戦 TARGET_BAR（4 tick 保持後撮影）: `active=true boss=true weakness=LIGHTNING stance=2.0/100.0 broken=false` | PASS |
| `03-target-bar-staggered.png` | 50 ヒットで崩し: `stance=100.0/100.0 broken=true staggerRemainMs=2771` を撮影 | PASS |
| `04-target-bar-locked.png` | 崩し終了後ロック中: `stance=0.0/100.0 broken=false staggerRemainMs=0 lockedMs=19272` | PASS |
| `05-raid-companion-weakness.png` | Companion レイド画面 Tab0 Sortie: TIER_1=LIGHTNING/雷、TIER_2=LIGHT/光、TIER_3=ICE/氷、TIER_4=LIGHT/光 | PASS |
| `06-raid-chest-weakness.png` | `/raid` チェスト GUI（ふぐレイド ロビー）Tier 1 スロットへホバーし、弱点・体勢説明 lore のツールチップを表示 | PASS |

- 補足: 初回実クライアント試行で、既存 `CombatCompanionBridge.pushImmediate` が SQLite 単一ライタの非同期コールバック（`isUnlockedAsync` 等）から呼ばれ、`CombatTargetTracker.resolveSnapshot`→`Bukkit.getServer().getEntity` が Paper AsyncCatcher に抵触（`serverFuguErrorCount=8`）。`0f48428a` で `pushImmediate` 冒頭にメインスレッドホップを追加し、再実行 2 回連続で `serverFuguErrorCount=0` を確認。ボス検出はクライアント API にタグが無いため、カスタム名一致＋大型エンティティ fallback（`bossScale 5.0`）で安定化。

## 6. 独立 Visual QA
- **実行**: 画像入力対応モデル（Gemini 4 Neon High）へ実クライアント 2 回分の画像を提示し目視確認。
- **初回（6 枚 ×2・Run1 `134610` / Run2 `134749`）: FAIL** — P0 2 件（`02` で TARGET_BAR 未描画＝状態受信直後の同一フレーム撮影、`06` でチェスト lore ツールチップ未ホバー）、P1 1 件（`01` で選択中ニッキルム以外の 4 ボス弱点が画面外）。製品コードの不具合ではなく Bot シナリオの撮影手順による欠落。`e2b4e165` で「TARGET_BAR 条件 4 tick 保持後撮影」「5 ボスを順に選択して `01`〜`01e` 撮影」「Tier 1 スロットへホバー」を実装し、同一製品コードを再ステージして 2 回連続再撮影（10 枚 ×2）。
- **再判定（20 枚・Run1 `142017` / Run2 `142153`）: PASS（P0=0 / P1=0 / P2=0 / P3=4）**
  - 前回 P0/P1 の解消確認: `02` に TARGET_BAR（`◆弱点 雷` チップ＋通常蓄積中の体勢細バー）が描画、`06` の Tier 1 ツールチップに `弱点: 雷 (弱点命中で体勢蓄積 2 倍)` を含む全 8 行が切れなく表示、`01`〜`01e` の 5 枚すべてで選択ボスと弱点行（ニッキルム=雷、チョガス=光、イグニスレックス=氷、グラキエス=炎、アシュヴァルド=自然）が一致して可読。
  - `03`（崩し中 2.9 秒・金色満タンバー）、`04`（体勢ロック中 19.4 秒・灰青バー）、`05`（4 Tier 弱点: 雷/光/氷/光）も良好。全 20 枚で文字化け・豆腐・ローディング画面写り込み・極端な重なりなし、非ネオン配色で Run1/Run2 再現性あり。
  - 残 P3（4 件）: ①`◆弱点 雷` の文字色がやや暗く下辺余白が 1〜2px と狭い（前回 P3 継続・判読に支障なし）、②`02` の体勢バー塗りが撮影条件（0.5 ダメージ直後）で 1〜5% と細い、③既存技ガイド長文行の末尾省略（B-275 外・弱点行は切れなし）、④`体勢蓄積×2` と `体勢蓄積 2 倍` の表記揺れ（意味は明瞭）。
  - 静止画から未確認: F9 低モーションの動きの差、リアルタイムのカウントダウン遷移、Tier 2〜4 ツールチップのホバー追従（コード/単体テストで補完）。

## 7. 検証スロット復元・証跡・保護
- **slot-2**: 使用前バックアップ `D:\fugu-temp\b275-slot2-backup-20261219-1256`（3,570 ファイル・3.27GB）へ `robocopy /MIR` で復元。実クライアント再撮影後の最終復元でも **3,570 / 3,570 ファイル SHA-256 一致（diff=0 / missing=0 / extra=0）**。外部 claim-proof 台帳 `C:\Users\12100f\AppData\Local\fugu-core-ledger\slot-2` はバックアップ `...-external-claim` から復元し **1/1 一致**。
- **slot-3**: `combat-b241` / `combat-reborn-p1` 再試行のため使用前バックアップ `D:\fugu-temp\b275-slot3-backup-20261219-1404`（2,363 ファイル）を取得し、使用後 14:11:47〜48 に完全復元（ファイル数 2,363 一致）・外部台帳 `%TEMP%\opencode\b215r-slot3-restore-ledger.jsonl` も検証前ハッシュ `2987993CDE1D6C695457D720F0B133C924916DF71087C0B56728CBE385711E1C` へ復元してリース解放。その直後（14:12）に別レーンが `slot-3` を取得して使用を開始したため、後続の全件ハッシュ照合（14:13〜）では同レーンの書き込みによる差分（diff=37 / missing=6 / extra=8、台帳ハッシュ変化）が検出されたが、これは別レーンの正当な利用によるもので B-275 の復元漏れではない（復元完了時点のファイル数・台帳ハッシュは一致確認済み。現在は別レーン使用中のため再上書きしない）。
- **ライセンス/リース**: 取得した全 coord リース（`lease-79172dd714c5`, `lease-28f8191f8d34`, `lease-8adf5e9c87e3`, `lease-d6ff1e8fd02a`, `lease-e9309c673bc2` 等）を解放済み。検証中のみ slot-2 FuguMap `internal-port` を 8895 に変更したが、バックアップ復元で 8890 に復帰。
- **保護**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 Gateway/playit/DB・`secrets/`・人 OP 名 5 名は未接触。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチ未編集。
- **証跡**: 本ディレクトリ `docs/audits/2026-12-19-B-275-evidence/`（live JSON 4 件、real-client 2 回分 12 PNG＋report/summary）および `docs/audits/2026-12-19-B-275-unit-tests.txt`。

## 8. 既知の非ブロッキング事項（まとめ）
- 上記 §3.3 の P3 群。
- `combat-b241` / `combat-reborn-p1` は検証スロットの訓練かかし設置台帳 `ledger unavailable`（環境要因）で実行不可。B-275 差分起因のエラーなし。`fugu-combat` 単体 310 件と実クライアント `boss-wave-b` の TARGET_BAR 検証で代替。
- 検証スロットの外部 claim-proof 台帳は manifest deploymentId 更新（`45e22ee9...`）に伴い一時クリーン初回化が必要だったが、終了時に元の台帳・アンカー・DB へ完全復元済み（§7）。
- `distribution/manifests/platform-s0-s3.json` の deploymentId / FuguCore sha256 を更新（`5f0aba75`）。他レーンが FuguCore.jar を変更した場合は統合順に応じて再更新が必要。

## 9. main 統合
- main HEAD `17073a3f` をブランチへ取り込み（`71f7af41`、競合なし）。取り込み後 7 モジュール単体テスト（`--rerun-tasks`）: **3,318 tests / failures 0 / errors 0 / skipped 1**（`fugu-core-api` 241 / `fugu-core-plugin` 357 skip1 / `fugu-rpg` 375 / `fugu-raid` 617 / `fugu-combat` 310 / `fugu-companion-client` 904 / `fugu-companion-fabric` 514）。
- merge リース `lease-36e5af9e8d28` 取得下で `feat/b275-boss-wave-b` を main へ統合: **merge commit `76f5862d`**（`merge(B-275): B-251 Wave B（9ボス弱点属性・体勢ゲージ・固有深化）を統合`）。main の既存未コミット文書（B-260 等）は未接触のまま保持。
- 統合後の main docs コミットで `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` に B-275 完了を追記し、本計画書・検証記録へ統合結果を反映。作業ブランチの最新は `8a250df2`。

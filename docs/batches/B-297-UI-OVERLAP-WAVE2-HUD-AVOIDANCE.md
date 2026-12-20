# B-297: UI 被り改修 Wave 2 — HUD 同士の動的自動回避・レイド中ミニマップ一時抑止・上部中央縦積み＆二重 HP 抑止・HUD エディタ重なり警告

- **作成日**: 2026-12-20
- **状態**: `CLOSED PASS`（2026-12-20・`main` 統合 `af484270`：単体テスト 1,765 件 PASS・本番 JAR `BOT_HITS=0`・異種 4 体パトロール `P0=0/P1=0`・`slot-2` 実クライアント OpenGL 2 回連続 PASS・Visual QA `P0=0/P1=0`）
- **検証・監査記録**: [2026-12-20-B-297-verification.md](../audits/2026-12-20-B-297-verification.md) / [2026-12-20-B-297-patrol.md](../audits/2026-12-20-B-297-patrol.md) / [2026-12-20-B-297-visual-qa.md](../audits/2026-12-20-B-297-visual-qa.md)
- **ブランチ / Worktree / レーン**: `feat/b297-ui-overlap-wave2` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\wt-b297-ui-overlap-wave2` / `ses_d7440dce5ffezgR7753Igm09mv`
- **基準 `main`**: `40090b2a`（`B-296` Wave 1 統合済み `bb23ee91`・`B-308` 統合済み `9cdd8d48`）
- **対象モジュール**: `fugu-companion-client`, `fugu-companion-fabric`, `docs`
- **設計メモ**: [2026-12-20-B-297-ui-overlap-wave2-design.md](../audits/2026-12-20-B-297-ui-overlap-wave2-design.md)
- **前提・関連文書**: [B-296 Wave 1 計画](B-296-UI-OVERLAP-WAVE1-SCREEN-GATE-AND-CHAT-UI.md) / [UI 被り分析レポート](../audits/2026-12-20-ui-overlap-analysis.md) / [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)

---

## 1. 位置づけ・ユーザー確定仕様（2026-12-20）

`B-296`（Wave 1：Screen 開放中の live HUD 一斉抑止 `FuguHudGate` ＋ 音声専用画面分離 ＋ チャット付随 UI 追従）に続く **UI 被り改修 Wave 2（系統 B：プレイ中 HUD 同士の重なり解消 ＆ HUD エディタ衝突可視化）** である。

着手前のユーザー確認（質問ツール 4 項目）により、以下の仕様を確定した：

| 確認項目 | ユーザー確定判断 |
|---|---|
| **ロードマップ② 着手順と並行確認** | **`B-297 → B-236 → B-237` の順で 1 本ずつ完了・統合**（計画待機中の `B-304` と並行可として専用 worktree 隔離で着工） |
| **既定位置と回避方式** | **既定値維持＋動的自動退避**：`CombatHudLayout.HudPart` 11 種の初期既定比率と保存済み設定は一切書き換えず、複数 HUD が実際に同時表示されたフレームのみ優先度順に下／横へ自動退避し、非表示化で元の位置へ自動復帰 |
| **右上 HUD の退避ルール** | **レイド中はミニマップ非表示**：`RaidHudState` アクティブ中は `MINIMAP_HUD` のライブ描画を自動一時抑止して `RAID_HUD` のみ右上に表示し、レイド終了で自動復帰（設定値は不変）。非レイド時は性能行・ミニマップ・かかし DPS・市場トースト・Onboarding スタックを動的退避で非重複化 |
| **上部中央と HUD エディタ** | **縦積み＋二重 HP 抑止＋警告**：上から `上端更新通知 / バニラ BossBar（実表示本数分） → MAP_NAV_HUD → ボス大枠（Ashvald / RAID_BANNER） → TARGET_BAR` の順で縦積み自動押し下げし、`Ashvald` 専用 HP 表示中は同一ボス対象の `TARGET_BAR` を自動抑止。エディタに「全 HUD 同時表示切替」と非ネオン重なり警告枠を追加し、所持金増減ポップ行分離（`HUD13`）・小画面拡縮クランプ（`HEUI06`）・Jukebox 自動配置障害物不足・通常 TAB 上端/右端予約も一括解消 |

---

## 2. ゴール / 非ゴール

### ゴール
1. **純 Java 汎用 HUD 衝突回避ソルバ（`HudOverlapSolver`）の新設（`fugu-companion-client`）**:
   - Minecraft / Fabric 非依存の純関数として、フレーム内の有効 HUD 状態から各 HUD の実効描画矩形・抑止フラグ・エディタ重なりペアを決定論的に算出する（描画登録順 `Combat → Raid → Ashvald → ... → Minimap → MapNav` に左右されない単一真実源）。
2. **右上帯の重なり解消（`HEUI07`・B-242l 付随観察・Onboarding 予約高ズレ解消）**:
   - レイド中（`RaidHudSnapshot.active() == true`）は `MinimapHudOverlay` を自動一時抑止し、レイド終了時に自動復帰させる。
   - 非レイド時は `MoneyHudOverlay` 性能行（TPS 等）→ `MINIMAP_HUD` → `DUMMY_PANEL` の順で交差時のみ下へ押し下げ、市場トーストは右上パネル（`MINIMAP_HUD` / `RAID_HUD`）と交差する場合に左隣横シフト（狭幅時は下段縦積み）＋上部中央バナーとの交差時も下へ退避させる。
   - `OnboardingLayoutMath` は既存 `MINIMAP_BASE_HEIGHT = 114` を既存テスト後方互換のため維持し、3 引数 `computeMiniHud`/`computeToast` および `OnboardingStackLayoutResolver` の動的 `rightColumnBottomForOnboarding` で 2 行座標ミニマップ高を解決して実効右上占有下端を反映し、ミニマップ・かかし・市場トーストとの 2〜14px 重なりを解消する。
3. **上部中央帯の縦積み自動退避＆Ashvald 二重 HP 抑止（`HEUI08`・B-296 残置解消）**:
   - バニラ `BossHealthOverlay` の実表示本数を考慮した占有帯と `MoneyHudOverlay` 上端更新通知を最上段に置き、交差時のみ `MAP_NAV_HUD` → `AshvaldBossHudOverlay` / `RAID_BANNER` → `TARGET_BAR` を縦積みで押し下げる（ホットバー保護帯 `sh - 56` を侵食しないクランプ付き）。
   - `Ashvald` 専用ボス HUD が表示中かつ `TARGET_BAR` がボス（Ashvald）を指している場合は `TARGET_BAR` を自動抑止し、二重 HP 表示を防ぐ（別雑魚ターゲット時は `Ashvald` プレート直下へ縦積み表示）。
4. **既知 HUD 被り P2/P3 の一括解消（`HEUI06`・`HUD13`・中央下・通常 TAB・Jukebox 障害物）**:
   - **`HEUI06`**: 小画面（`320×240` 等）で拡大率 `130%` 設定時に `SKILL_BAR` 等が画面右端からはみ出さないよう、保存設定値を維持したまま描画時の実効スケールをビューポート幅・高さ内にクランプする（`CombatHudLayout.computeViewportFitRect`）。
   - **`HUD13`**: `MoneyHudOverlay` の所持金増減フロート（最大 4 行、`reduceMotion` 含む）が同一 Y に重ならないよう、新しい行から古い行へ最小行ピッチ（`10px` フォント座標）を保証する純関数を導入する。
   - **中央下**: `PetPettingHudOverlay`（なでなでゲージ `sh/2 + 16`）表示中は `MoneyHudOverlay` の与ダメポップをその直下へ退避させる。
   - **通常 TAB**: `NormalTabHudRenderer` / `NormalTabLayout` で、非レイド時は実効 `MINIMAP_HUD`・レイド時は実効 `RAID_HUD` の右端予約を行い、さらに上部中央 HUD 群がアクティブな場合はパネル上端を押し下げて非重複化する。
   - **Jukebox 自動配置**: `JukeboxHudLayout` に実効障害物リスト（`PET_HUD`・`MINIMAP_HUD`・`MAP_NAV_HUD`・`TARGET_BAR`・`DUMMY_PANEL`・`LIFE_HUD`・`Ashvald`・`Onboarding`）と `PET_HUD` 直下候補を追加し、640×360 での `Jukebox × PET_HUD` 重なりを解消する。
5. **HUD エディタ（`CombatHudLayoutScreen`）の同時表示切替＆非ネオン重なり警告**:
   - ツールバー下段アクション行に **`全表示: OFF / ON`** トグルを追加。`OFF`（既定）でもレイド部品選択時は確定仕様どおり `MINIMAP_HUD` のみ非表示として他 HUD との位置関係を確認でき、`ON` では全 11 パーツを同時表示して配置干渉を確認できる。
   - 配置矩形が他パーツと重なっている部品には `McUiPalette.BAR_LOW`（落ち着いたレンガ赤 `0xFFC44040`・非ネオン）の警告枠とピル表記（`⚠重なり:<相手名>`）を描画する。

### 非ゴール（別バッチ対象）
- **系統 D（`B-298`）**: サーバー側 BossBar 配信自体の優先度集約、非 Ashvald ハントボスのサーバー側バニラ BossBar 配信抑止、Title キュー、ActionBar 迂回 2 箇所（`fugu-qol` / `fugu-potions`）、`HealthNametagService` 改修。
- **導線再編 Wave A/B（`B-236` / `B-237`）**: 本バッチ `main` 統合後に次順で順次実施（`CombatHudLayoutScreen` への `← メニュー` 追加も `B-237` で一括適用）。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・実ベータ（`C:\Users\12100f\Desktop\26.2 beta`）・`slot-1`・`distribution/client-installer/pins.json`・本番 DB・`secrets/`・人 OP 名 5 名への接触、および作業ブランチ上での `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 編集。

---

## 3. 手順・並列実装レーン分割（ファイル完全非重複）

1. **Phase 1（設計固定）**: 本計画書と技術設計書 `docs/audits/2026-12-20-B-297-ui-overlap-wave2-design.md` を作成する。
2. **Phase 2A（基盤純 Java レーン L1 — `opencode-go/muse-ember-1.1#max`）**:
   - **Lane L1（`fugu-companion-client` のみ）**:
     - `HudOverlapSolver.java`（新規）、`CombatHudLayout.java`（`computeViewportFitRect` 追加）、`AshvaldHudLayoutMath.java`（`topOffsetY` オーバーロード追加）、`BalanceDeltaAnimator.java`（非重複 Y 解決ヘルパー追加）、`JukeboxHudLayout.java`（追加障害物オーバーロード＆`PET_HUD` 下候補追加）、`OnboardingLayoutMath.java`（既存 `MINIMAP_BASE_HEIGHT = 114` は既存テスト後方互換のため維持し、3 引数 `computeMiniHud`/`computeToast` および `OnboardingStackLayoutResolver` の動的 `rightColumnBottomForOnboarding` で 2 行座標ミニマップ高を解決する予約上端オーバーロード）、`NormalTabLayout.java`（`reservedTop` オーバーロード）および単体テスト `HudOverlapSolverTest.java`・`HudOverlapWave2ClientMathTest.java` を実装。
     - 指揮官が `:fugu-companion-client:test` を実行して基盤 API を確定させる。
3. **Phase 2B（Fabric 並列 3 レーン L2 / L3 / L4 — `opencode-go/muse-ember-1.1#max`・ファイル非重複）**:
   - **Lane L2（ライブ HUD 配線＆単体テスト）**:
     - `LiveHudLayoutCoordinator.java`（新規）、`CombatHudOverlay.java`、`MinimapHudOverlay.java`、`MapNavHudOverlay.java`、`RaidHudOverlay.java`、`AshvaldBossHudOverlay.java`、`MoneyHudOverlay.java`、`PetPettingHudOverlay.java`、`MarketNewsToastOverlay.java`、`OnboardingMiniHudOverlay.java`、`FirstActionToastOverlay.java`、`OnboardingStackLayoutResolver.java`、`OnboardingRenderGuards.java`、`JukeboxNowPlayingHud.java`、`NormalTabHudRenderer.java`、`LiveHudOverlapWave2Test.java`（新規）。
   - **Lane L3（HUD エディタ `CombatHudLayoutScreen` 改修＆単体テスト）**:
     - `CombatHudLayoutScreen.java`（全 11 種同時表示トグル・レイド選択時の実戦準拠ミニマップのみ非表示・非ネオン重なり警告枠＆ピル・小画面 `computeViewportFitRect` 適用）、`CombatHudLayoutScreenOverlapTest.java`（新規）。
   - **Lane L4（実クライアント検証シナリオ `ui-overlap-wave2`）**:
     - `fugu-companion-fabric/src/clientBot/java/dev/fugu/companion/bot/UiOverlapWave2BotScenario.java`（新規）、`FuguClientBotMod.java`（`"ui-overlap-wave2"` 分岐 1 箇所追加）。
4. **Phase 3（単体テスト＆ビルド検証）**:
   - `:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon` 全件 PASS、および本番 Companion JAR `BOT_HITS=0` を確認し、ログを `docs/audits/2026-12-20-B-297-evidence/` に保存する。
5. **Phase 4（独立 Read-Only パトロール 4 体並列）**:
   - `opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1 の異種混成 4 体で変更ファイルと設計書を監査し、`P0=0 / P1=0` になるまで是正・再監査する。
6. **Phase 5（隔離検証スロット実クライアント OpenGL 2 回連続 PASS ＆ Visual QA）**:
   - `fugu-coord.ps1 reserve` で空き検証スロット（`slot-2` 優先）と `gui-client` を予約し、`real-client-test.ps1 -Scenario ui-overlap-wave2 -RequireCompanion -TimeoutSec 360` を **2 回連続 PASS**（`fuguErrors=0`・スロット SHA-256 復元一致）させる。
   - スクリーンショット証跡を `docs/audits/2026-12-20-B-297-evidence/` に保存し、`harness_bus_call_agy`（`gemini-4-neon`）による独立 Visual QA で `P0=0 / P1=0` を確認する。
7. **Phase 6（検証記録・統合承認確認・`main` 統合）**:
   - `docs/audits/2026-12-20-B-297-verification.md` とパトロール・Visual QA 記録を整え、`main` 統合・`CLOSED PASS` 化・後片付けを行った後、次順 `B-236` へ進む。

---

## 4. 完了条件

1. `:fugu-companion-client:test`・`:fugu-companion-fabric:test`・`:fugu-companion-fabric:compileClientBotJava`・`:fugu-companion-fabric:jar` が `--rerun-tasks` で全件 PASS（失敗 0・エラー 0）、本番 Companion JAR に `dev/fugu/companion/bot/` 混入 0 件。
2. 独立 Read-Only パトロール異種混成 4 体（Ember×3＋Savant×1）で **`P0=0 / P1=0`**。
3. 隔離検証スロットでの実クライアント OpenGL シナリオ `ui-overlap-wave2 -RequireCompanion` が **2 回連続 PASS**（①レイド中の `MINIMAP_HUD` 自動非表示＆終了後復帰、②上部中央のバニラ BossBar／更新通知／`MAP_NAV_HUD`／`Ashvald` または `RAID_BANNER`／`TARGET_BAR` 縦積み非重複、③`Ashvald` 表示中の同一ボス `TARGET_BAR` 自動抑止、④非レイド右上 性能行／`MINIMAP_HUD`／`DUMMY_PANEL`／市場トースト／Onboarding 非重複、⑤小画面 `320×240` `130%` スキルバー非はみ出し＆所持金増減 4 行分離、⑥`CombatHudLayoutScreen` 全表示切替＆重なり警告枠を実測矩形とスクリーンショットで証明、`fuguErrors=0`、スロット SHA 復元一致）。
4. 独立 Visual QA（`gemini-4-neon`）で **`P0=0 / P1=0`**。
5. 本番・実ベータ・`slot-1`・`pins.json`・本番 DB・`secrets/`・人 OP 名 5 名すべて未接触。

# B-297 技術設計書 — UI 被り改修 Wave 2（HUD 同士の動的自動回避・HUD エディタ衝突警告）

- **作成日**: 2026-12-20
- **対象バッチ**: [B-297-UI-OVERLAP-WAVE2-HUD-AVOIDANCE.md](../batches/B-297-UI-OVERLAP-WAVE2-HUD-AVOIDANCE.md)
- **基準 `main`**: `40090b2a`
- **デザイン準拠**: [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)（非ネオン・`McUiPalette` / `McGuiChrome` 準拠）

---

## 1. 設計原則

1. **保存設定・既定比率の不変性**:
   - `CombatHudLayout.HudPart` 11 種の初期既定値（`xRatio`, `yRatio`, `scale`, `opacity`）および `CombatClientSettings` / `MapClientSettings` の保存値は一切書き換えない。
   - 自動退避・一時非表示はすべて **描画フレーム時の純粋な座標解決** として行い、競合相手が消えた次フレームでは元の設定位置へ即復帰する。
2. **描画登録順に依存しない単一真実源（`HudOverlapSolver`）**:
   - Fabric の HUD 登録順は `Money → SlotOdds → Combat → Life → Raid → Ashvald → MarketToast → OnboardingMini → FirstActionToast → PetStatus → PetPetting → CombatStudio → Jukebox → Minimap → MapNav` であり、後段の `MapNav` や `Ashvald` より先に `Combat`（`TARGET_BAR`/`DUMMY_PANEL`）が描画される。
   - そのため「前段が描画した座標を後段が読む」方式ではなく、各クライアントシングルトン状態から `SolverInput` を組み立てて **`HudOverlapSolver.solve(SolverInput)`** を呼ぶことで、どの HUD から参照しても同一フレーム内で完全に一致する `SolvedHudLayout` を得る。
3. **後方互換オーバーロードの徹底**:
   - `CombatHudLayout.computeRect`、`AshvaldHudLayoutMath.compute`（8 引数）、`JukeboxHudLayout.compute`/`computeStyled`、`OnboardingLayoutMath.computeMiniHud`/`computeToast`、`NormalTabLayout.compute`（10/11 引数）の既存シグネチャと既存単体テスト期待値は 100% 維持し、新機能は追加メソッド／オーバーロードとして提供する。

---

## 2. `fugu-companion-client` 純 Java 設計（Lane L1）

### 2.1 小画面拡縮クランプ（`HEUI06` 解消 — `CombatHudLayout`）
- 追加レコード・メソッド:
  - `public record ViewportFitRect(ScreenRect rect, float effectiveScale) {}`
  - `public static float effectiveScaleForViewport(int screenW, int screenH, int baseW, int baseH, float desiredScale)`:
    - `float s = clampScale(desiredScale);`
    - `int maxW = Math.max(1, screenW - SAFE_MARGIN_PX * 2);`
    - `int maxH = Math.max(1, screenH - SAFE_MARGIN_PX * 2);`
    - `if (baseW > 0 && Math.round(baseW * s) > maxW) s = Math.min(s, maxW / (float) baseW);`
    - `if (baseH > 0 && Math.round(baseH * s) > maxH) s = Math.min(s, maxH / (float) baseH);`
    - `return Math.max(0.20f, s);`
  - `public static ViewportFitRect computeViewportFitRect(int screenW, int screenH, int baseW, int baseH, HudPartConfig cfg)`:
    - `effectiveScale` を算出し、`scaledW = Math.max(1, Math.round(Math.max(0, baseW) * effectiveScale))`（ただし `baseW > 0` かつ `screenW > SAFE_MARGIN_PX * 2` のとき `Math.min(maxW, scaledW)`）で `xRatio`/`yRatio` に基づく `ScreenRect` を返す。
    - `320×240` で `SKILL_BAR`（`278×56`）を `130%` 設定にしても、`effectiveScale ≈ 312 / 278 = 1.122f`、`rect.width <= 312`、`rect.x + rect.width <= 316 <= 320` となり右端はみ出しが 0px になる。

### 2.2 `AshvaldHudLayoutMath` の縦オフセット対応
- 既存 8 引数 `compute(...)` は `compute(..., 0)` へ委譲。
- 新設 9 引数 `compute(..., boolean active, int topOffsetY)`:
  - `int safeOffset = Math.max(0, topOffsetY);`
  - 基準 `baseBarY = TOP_MARGIN_PX + TITLE_OFFSET_ABOVE_BAR_PX`（`36`）に `safeOffset` を加算し、下端がホットバー保護帯（`screenHeight - 56`）を超えないよう `barY` をクランプする。
  - `titleY`, `frameRect`, `barRect`, `fillRect`, `trailRect`, `subtitleY`, `damageTextY` がすべて同一 `barY` から導出されるため、プレート全体・警告行・ソウルバナーが一体で平行移動する。
- 補助メソッド `estimatePlateBounds(int screenWidth, int screenHeight, HudLayout layout, boolean showStance, boolean hasSeparateWarning)`:
  - `AshvaldBossHudOverlay` のプレート外枠（`barX - 10 .. barX + barW + 10`, `titleY - 4 .. bottom + 5`）と同寸の `ScreenRect` を純 Java で算出し、ソルバおよび Jukebox / TAB が正確な占有高を参照できるようにする。

### 2.3 `HudOverlapSolver`（`dev.fugu.companion.client.hud.HudOverlapSolver`）
- `STACK_GAP_PX = 4`、上部系押し下げ下限 `hotbarFloorY(sh) = Math.max(32, sh - 56)`。
- **入力 `SolverInput`**:
  - `screenW`, `screenH`
  - 上端固定情報: `updateNoticeWidth`（`<=0` なら非表示）, `vanillaBossBarCount`（`>=0`）, `perfLineWidth`（`<=0` なら非表示）
  - 各 HUD アクティブ状態＆希望矩形（`computeViewportFitRect` 適用後）:
    - `mapNavActive`, `mapNavDesired`
    - `ashvaldActive`, `ashvaldBasePlateRect`（`topOffsetY=0` 時のプレート矩形）
    - `raidActive`, `raidHudDesired`, `raidBannerActive`, `raidBannerDesired`
    - `minimapConfiguredVisible`, `minimapDesired`
    - `targetActive`, `targetBoss`, `targetName`, `targetDesired`
    - `dummyActive`, `dummyDesired`
    - `marketToastCount`
    - `petPettingActive`
- **解決アルゴリズム `solve(SolverInput)` → `SolvedHudLayout`**:
  1. **最上段固定占有**:
     - `updateNoticeRect`: `updateNoticeWidth > 0` のとき `ScreenRect((sw - updateNoticeWidth) / 2, 4, updateNoticeWidth, 8)`（`y=4..12` に置くことで `y=12` 開始のバニラ BossBar 1 本目とも非重複）。
     - `vanillaBossRect`: `vanillaBossBarCount > 0` のとき、バニラ描画上限 `maxBars = Math.max(1, (Math.max(12, sh / 3) - 12) / 19 + 1)`、`shown = Math.min(vanillaBossBarCount, maxBars)` から `ScreenRect(Math.max(0, (sw - 184) / 2), 12, Math.min(sw, 184), shown * 19 - 3)`。
     - `perfLineRect`: `perfLineWidth > 0` のとき `ScreenRect(Math.max(0, sw - 6 - perfLineWidth), 6, Math.min(sw, perfLineWidth), 8)`。
  2. **上部中央縦積み（上から順）**:
     - `mapNavRect`: `mapNavActive` のとき `mapNavDesired` を `{updateNoticeRect, vanillaBossRect}` と交差しない最小 `y >= desired.y` へ押し下げ（下限 `sh - h - 2`）。
     - `ashvaldTopOffsetY` & `ashvaldPlateRect`: `ashvaldActive` のとき `ashvaldBasePlateRect` を `{updateNoticeRect, vanillaBossRect, mapNavRect}` と交差しない最小 `y >= base.y` へ押し下げ（下限 `hotbarFloorY - h`）、`ashvaldTopOffsetY = Math.max(0, shiftedY - base.y)`。
     - `raidBannerRect`: `raidActive && raidBannerActive` のとき `raidBannerDesired` を `{updateNoticeRect, vanillaBossRect, mapNavRect, ashvaldPlateRect}` と交差しない最小 `y` へ押し下げ（下限 `hotbarFloorY - h`）。
     - `targetBarSuppressed` & `targetBarRect`: `targetActive` のとき、**`ashvaldActive && isAshvaldDuplicateTarget(targetBoss, targetName)`**（`targetBoss == true` または正規化名に `"アシュヴァルド"` / `"ashvald"` を含む）なら `targetBarSuppressed = true`・`EMPTY`。それ以外は `targetDesired` を `{updateNoticeRect, vanillaBossRect, mapNavRect, ashvaldPlateRect, raidBannerRect}` と交差しない最小 `y` へ押し下げ（下限 `hotbarFloorY - h`）。
  3. **右上帯（レイド中ミニマップ抑止＋動的退避）**:
     - `minimapSuppressed = raidActive || !minimapConfiguredVisible`（**ユーザー確定仕様：レイド中はミニマップ自動一時非表示**）。
     - `minimapRect`: `!minimapSuppressed` のとき `minimapDesired` を `{perfLineRect, updateNoticeRect, vanillaBossRect}` と交差しない最小 `y` へ押し下げ。
     - `raidHudRect`: `raidActive` のとき `raidHudDesired` を `{perfLineRect}` と交差しない最小 `y` へ押し下げ。
     - `dummyRect`: `dummyActive` のとき `dummyDesired` を `{perfLineRect, minimapRect, raidHudRect, mapNavRect, targetBarRect}` と交差しない最小 `y` へ押し下げ（下限 `sh - h - 4`）。
     - `marketToastRects`: `marketToastCount > 0` のとき:
       - 右上パネル障害物 `rightPanel = raidActive ? raidHudRect : (isTopRightPanel(minimapRect, sw) ? minimapRect : EMPTY)`。
       - デフォルト右寄せ `xRight = Math.max(6, sw - 6 - toastW)` で `rightPanel` と X 範囲が重なる場合、`xLeft = rightPanel.x() - 6 - toastW` が `>= 6` なら左隣 `xLeft` を採用。狭幅で `xLeft < 6` なら `xRight` のまま `rightPanel`（および右端の `dummyRect`）の下段へ縦積み開始 `startY` を下げる。
       - 採用した `x` 範囲と水平交差する上端障害物（`perfLineRect`, `updateNoticeRect`, `vanillaBossRect`, `mapNavRect`, `ashvaldPlateRect`, `raidBannerRect`, `targetBarRect` 等）の下端 `+ 4px` 以上に `startY` を引き上げ、`y + TOAST_HEIGHT <= sh - 40` の範囲で最大 3 件積む。
     - `rightColumnBottomForOnboarding`: 右端 Onboarding 幅（`sw - 4 - 200 .. sw - 4`）と水平交差する `{perfLineRect, minimapRect, dummyRect, marketToastRects}` の最大 `bottom()`（該当なしは `-1`）。
  4. **中央下（与ダメポップ × なでなでゲージ）**:
     - `petPettingRect = petPettingActive ? ScreenRect((sw - 96) / 2, sh / 2 + 16, 96, 22) : EMPTY`。
     - `damagePopupY = petPettingActive ? (sh / 2 + 16 + 22 + 4) : (sh / 2 + 16)`。
  5. **エディタ用重なり検出 `detectEditorOverlaps(java.util.Map<CombatHudLayout.HudPart, CombatHudLayout.ScreenRect> visibleRects)`**:
     - 可視パーツ間の矩形交差（面積 > 0）を全ペア検査し、`Map<HudPart, List<HudPart>>`（順序安定 `EnumMap`）と重複ペア総数 `overlapPairCount` を返す。

### 2.4 所持金増減フロート行分離（`HUD13` — `BalanceDeltaAnimator`）
- 新設純関数 `public static int[] resolveNonOverlappingLocalYs(List<Line> lines, long nowMillis, boolean reduceMotion, float textScale, int floatBaseOffset, int minPitchLocalPx)`:
  - 各行 `i` の希望ローカル Y `rawY = -floatBaseOffset + (int) (floatOffsetY(lines.get(i).progress(nowMillis), reduceMotion, lines.get(i).rainbow()) / safeScale)` を計算。
  - 最新行 `i = n - 1` は `ys[n - 1] = rawY[n - 1]`。
  - 古い行 `i = n - 2 .. 0` は `ys[i] = Math.min(rawY[i], ys[i + 1] - Math.max(1, minPitchLocalPx))`（`minPitchLocalPx = 10`）。
  - 1 行単独時は従来と 1px も変わらない。複数行同時・`reduceMotion=true`・虹色ジャックポット混在時も絶対に行同士が重ならない。

### 2.5 Jukebox 障害物拡張・通常 TAB 上端/右端予約・Onboarding 予約高同期
- `JukeboxHudLayout`: `computeStyled(HudContext ctx, JukeboxHudStyle style, boolean showCover, boolean showVisualizer, boolean customPosition, HudPartConfig customCfg, List<Rect> extraObstacles)` を追加。`extraObstacles` を障害物リストへ合流し、さらに各左寄せ障害物（`x < sw / 2`）の直下 `(HUD_MARGIN, obs.bottom() + 4)` を候補リストに追加することで、`PET_HUD (6,8,136×96)` 存在時に `(6,108)` を自動選択して `136×60` 重なりを完全回避する。
- `NormalTabLayout`: 12 引数 `compute(..., int reservedRight, int reservedTop)` を追加。`reservedTop > TOP_MARGIN` のとき、最低 1 行＋ヘッダ/フッターが収まる範囲で `panelY` を `reservedTop` まで押し下げる。
- `OnboardingLayoutMath`: 既存 `MINIMAP_BASE_HEIGHT = 114` は既存テスト後方互換のため維持し、3 引数 `computeMiniHud(int screenW, int screenH, int minReservedTop)` / `computeToast(int screenW, int screenH, int minReservedTop)` および `OnboardingStackLayoutResolver` の動的 `rightColumnBottomForOnboarding` で 2 行座標ミニマップ高を解決する（実効予約下端を受け取る）。

---

## 3. `fugu-companion-fabric` 配線＆エディタ設計（Lane L2 / L3 / L4）

### 3.1 `LiveHudLayoutCoordinator`（Lane L2）
- `BossHealthOverlay` の `events` マップ `size()` をキャッシュ済み反射フィールドで取得（例外・null 時は `0` フォールバック）。
- 各 live HUD の現在設定・スナップショットから `SolverInput` を構築して `HudOverlapSolver.solve` を返す。同一フレーム内（または直近描画パス）で全 HUD が同じ解決結果を使うため、描画順序に依存せず完全に整合する。
- 各 HUD の変更点:
  - `MinimapHudOverlay`: `solved.minimapSuppressed()` ならライブ描画スキップ（レイド中自動非表示・終了後自動復帰）。描画座標・スケールは `solved.minimapRect()` と `ViewportFitRect.effectiveScale()` を使用。
  - `MapNavHudOverlay`: 旧固定 `+30px` を `solved.mapNavRect().y()` に置換。
  - `AshvaldBossHudOverlay`: `AshvaldHudLayoutMath.compute(..., solved.ashvaldTopOffsetY())` を使用。
  - `RaidHudOverlay`: `RAID_HUD` / `RAID_BANNER` に `solved.raidHudRect()` / `solved.raidBannerRect()`（および `effectiveScale`）を適用。
  - `CombatHudOverlay`: `SKILL_BAR` / `HINT_PANEL` に `computeViewportFitRect`、`DUMMY_PANEL` に `solved.dummyRect()`、`TARGET_BAR` に `solved.targetBarSuppressed()` チェック＋`solved.targetBarRect()` を適用。
  - `MoneyHudOverlay`: 更新通知 Y を `solved.updateNoticeRect().y()`（`4px`）、増減行 Y を `BalanceDeltaAnimator.resolveNonOverlappingLocalYs(..., 10)`＋`FovClientSettings.reduceMotion()` 連動、与ダメポップ Y を `solved.damagePopupY()` に更新。
  - `MarketNewsToastOverlay`: `solved.marketToastRects()` を使用。
  - `OnboardingMiniHudOverlay` / `FirstActionToastOverlay` / `OnboardingStackLayoutResolver`: `solved.rightColumnBottomForOnboarding()` を `marketBottom` と統合して反映。
  - `JukeboxNowPlayingHud`: `PET_HUD`・`MINIMAP_HUD`・`MAP_NAV_HUD`・`TARGET_BAR`・`DUMMY_PANEL`・`LIFE_HUD`・`Ashvald`・`Onboarding` の実効矩形を `extraObstacles` として渡す。
  - `NormalTabHudRenderer`: レイド中は `solved.raidHudRect()`・非レイド時は `solved.minimapRect()` から `reservedRight` を計算し、上部中央の実効最大 `bottom + 4` を `reservedTop` として `NormalTabLayout.compute` に渡す。

### 3.2 `CombatHudLayoutScreen`（Lane L3）
- アクション行を 3 ボタン化: **`全表示: OFF`（トグルで `全表示: ON`） | `全リセット` | `保存`**（1 行モード狭幅時は短縮ラベル `"全表示"` / `"全ON"`）。
- プレビュー可視ルール `isPartVisibleInPreview(HudPart, HudPart selectedPart, boolean showAllParts)`（パッケージ可視 static メソッド化して単体テスト可能にする）:
  - `showAllParts == true`: 全 11 パーツ `true`。
  - `showAllParts == false` かつ `isRaidPart(selectedPart)`:
    - 確定仕様「レイド中はミニマップ非表示」に合わせ **`MINIMAP_HUD` のみ `false`** とし、`TARGET_BAR`・`MAP_NAV_HUD`・`SKILL_BAR`・`HINT_PANEL`・`PET_HUD`・`LIFE_HUD`・`DUMMY_PANEL`・`JUKEBOX_HUD` は隠さず同時表示する（実戦のレイド画面構成をそのまま確認可能）。
  - `showAllParts == false` かつ非レイド部品選択時: `!isRaidPart(part)`（通常プレイの 9 パーツ同時表示）。
- 重なり警告描画（非ネオン・`McUiPalette` トークン厳守）:
  - `HudOverlapSolver.detectEditorOverlaps(partRects)` で交差相手リストを取得。
  - 交差ありのパーツは外枠を `McUiPalette.BAR_LOW`（`0xFFC44040` レンガ赤）で描画（選択中パーツは内側 `CREATIVE_TAB_GOLD` 枠＋外側 1px `BAR_LOW` 枠で選択状態と警告を両立）。
  - 情報ピルに `" ⚠重なり:" + others.get(0).displayName()` を付与し、ヘルパー帯にも重複組数が 1 組以上ある場合は `"⚠重なり" + pairCount + "組(実戦は自動退避) | "` を前置する。
- 各パーツのプレビュー描画と `partRects` も `computeViewportFitRect` と整合させ、小画面 `320×240` `130%` で右端が切れないようにする。

## 4. レーン間 Java API 厳密契約（L1 / L2 / L3 / L4 共通インターフェース）

並列サブエージェント間のシグネチャ不一致を防ぐため、以下の公開シグネチャを厳密契約として固定する。

1. **`dev.fugu.companion.client.combat.CombatHudLayout`（L1 実装）**:
   - `ScreenRect` に追加:
     - `public int right() { return x + width; }`
     - `public int bottom() { return y + height; }`
     - `public boolean isEmpty() { return width <= 0 || height <= 0; }`
     - `public boolean intersects(ScreenRect other)`（`other != null && !isEmpty() && !other.isEmpty() && x < other.right() && right() > other.x() && y < other.bottom() && bottom() > other.y()`）
   - `public record ViewportFitRect(ScreenRect rect, float effectiveScale) {}`
   - `public static float effectiveScaleForViewport(int screenW, int screenH, int baseW, int baseH, float desiredScale)`
   - `public static ViewportFitRect computeViewportFitRect(int screenW, int screenH, int baseW, int baseH, HudPartConfig cfg)`（既存 `computeRect` は完全不変）
2. **`dev.fugu.companion.client.boss.AshvaldHudLayoutMath`（L1 実装）**:
   - 既存 8 引数 `compute(...)` は `compute(..., 0)` に委譲。
   - `public static HudLayout compute(int screenWidth, int screenHeight, double currentHp, double maxHp, double trailHp, double recentDamage, int phase, boolean active, int topOffsetY)`
   - `public static CombatHudLayout.ScreenRect estimatePlateRect(int screenWidth, int screenHeight, HudLayout layout, boolean showStance, boolean hasSeparateWarning)`
3. **`dev.fugu.companion.client.hud.HudOverlapSolver`（L1 新規作成）**:
   - `public static final int STACK_GAP_PX = 4;`
   - `public static final CombatHudLayout.ScreenRect EMPTY_RECT = new CombatHudLayout.ScreenRect(0, 0, 0, 0);`
   - `public record SolverInput(int screenW, int screenH, int updateNoticeWidth, int vanillaBossBarCount, int perfLineWidth, boolean mapNavActive, CombatHudLayout.ScreenRect mapNavDesired, boolean ashvaldActive, CombatHudLayout.ScreenRect ashvaldBasePlateRect, boolean raidActive, CombatHudLayout.ScreenRect raidHudDesired, boolean raidBannerActive, CombatHudLayout.ScreenRect raidBannerDesired, boolean minimapConfiguredVisible, CombatHudLayout.ScreenRect minimapDesired, boolean targetActive, boolean targetBoss, String targetName, CombatHudLayout.ScreenRect targetDesired, boolean dummyActive, CombatHudLayout.ScreenRect dummyDesired, int marketToastCount, boolean petPettingActive) {}`
   - `public record SolvedHudLayout(CombatHudLayout.ScreenRect updateNoticeRect, CombatHudLayout.ScreenRect vanillaBossRect, CombatHudLayout.ScreenRect perfLineRect, CombatHudLayout.ScreenRect mapNavRect, int ashvaldTopOffsetY, CombatHudLayout.ScreenRect ashvaldPlateRect, CombatHudLayout.ScreenRect raidBannerRect, boolean targetBarSuppressed, CombatHudLayout.ScreenRect targetBarRect, boolean minimapSuppressed, CombatHudLayout.ScreenRect minimapRect, CombatHudLayout.ScreenRect raidHudRect, CombatHudLayout.ScreenRect dummyRect, java.util.List<dev.fugu.companion.client.market.MarketLayoutMath.Rect> marketToastRects, int rightColumnBottomForOnboarding, CombatHudLayout.ScreenRect petPettingRect, int damagePopupY, int topCenterReservedBottom) {}`
   - `public static SolvedHudLayout solve(SolverInput input)`
   - `public static boolean isAshvaldDuplicateTarget(boolean ashvaldActive, boolean targetBoss, String targetName)`
   - `public record EditorOverlapReport(java.util.Map<CombatHudLayout.HudPart, java.util.List<CombatHudLayout.HudPart>> overlapsByPart, int pairCount) {}`
   - `public static EditorOverlapReport detectEditorOverlaps(java.util.Map<CombatHudLayout.HudPart, CombatHudLayout.ScreenRect> visibleRects)`
4. **`dev.fugu.companion.client.BalanceDeltaAnimator`（L1 実装）**:
   - `public static int[] resolveNonOverlappingLocalYs(java.util.List<Line> lines, long nowMillis, boolean reduceMotion, float textScale, int floatBaseOffset, int minPitchLocalPx)`
5. **`dev.fugu.companion.client.jukebox.JukeboxHudLayout`（L1 実装）**:
   - 既存 6 引数 `computeStyled` は `List.of()` で 7 引数へ委譲（既存 `HudContext` レコード 10 要素は不変）。
   - `public static HudLayout computeStyled(HudContext ctx, JukeboxHudStyle style, boolean showCover, boolean showVisualizer, boolean customPosition, CombatHudLayout.HudPartConfig customCfg, java.util.List<JukeboxLayoutMath.Rect> extraObstacles)`
6. **`dev.fugu.companion.client.onboarding.OnboardingLayoutMath`（L1 実装）**:
   - 既存 `MINIMAP_BASE_HEIGHT = 114` および 2 引数 `computeMiniHud(int, int)` / `computeToast(int, int)` は既存テスト互換のため不変とし、動的予約上端を受け取る 3 引数 `computeMiniHud(int screenW, int screenH, int minReservedTop)` / `computeToast(int screenW, int screenH, int minReservedTop)` を追加。
7. **`dev.fugu.companion.client.tab.NormalTabLayout`（L1 実装）**:
   - 既存 10/11 引数 `compute` は不変とし、12 引数 `public static Layout compute(int screenWidth, int screenHeight, int totalPlayers, int bracketWidth, int pingWidth, boolean hasJukeboxChip, int nameWant, int classWant, int jobsWant, int coordsWant, int reservedRight, int reservedTop)` を追加。
8. **`dev.fugu.companion.fabric.client.LiveHudLayoutCoordinator`（L2 新規作成）**:
   - `public static HudOverlapSolver.SolvedHudLayout resolveLive(net.minecraft.client.Minecraft client, long nowMs)`
   - `public static HudOverlapSolver.SolverInput buildLiveInput(net.minecraft.client.Minecraft client, long nowMs)`
   - `public static int countVisibleVanillaBossBars(net.minecraft.client.Minecraft client)`
   - `public static void setTestVanillaBossBarCountOverride(Integer countOverride)`（テスト・ClientBot 用、既定 `null`）
   - なお `CombatHudOverlay` / `RaidHudOverlay` / `MinimapHudOverlay` / `MapNavHudOverlay` / `PetStatusHudOverlay` / `LifeHudOverlay` / `JukeboxNowPlayingHud` の既存プレビュー描画メソッドのシグネチャは一切変更しない（L3 `CombatHudLayoutScreen` との非干渉保証）。
9. **`dev.fugu.companion.fabric.client.CombatHudLayoutScreen`（L3 実装）**:
   - `public boolean isShowAllPartsPreview()`
   - `public void setShowAllPartsPreview(boolean showAll)`
   - `public java.util.Map<CombatHudLayout.HudPart, java.util.List<CombatHudLayout.HudPart>> currentOverlaps()`
   - `public int currentOverlapPairCount()`
   - `public static boolean isPartVisibleInPreview(CombatHudLayout.HudPart part, CombatHudLayout.HudPart selectedPart, boolean showAllParts)`

---

### 3.3 実クライアント検証シナリオ `ui-overlap-wave2`（Lane L4）
- `UiOverlapWave2BotScenario.java`（新規、`fugubot1` 単一クライアント・外部通信ゼロ・インメモリスナップショット駆動で決定論検証）:
  1. **Cut 01（非レイド右上複合）**: `640×360` で性能行 ON＋`MINIMAP_HUD`＋`DUMMY_PANEL`＋市場トースト 2 件＋Onboarding ミニ HUD を同時アクティブ化し、全矩形が互いに `intersects == false` であることを実測検証＆スクショ撮影。
  2. **Cut 02（レイド中ミニマップ自動非表示＆復帰）**: `RaidHudState` をアクティブ化して `MINIMAP_HUD` が非描画・`RAID_HUD` と左シフト市場トーストと `RAID_BANNER` が非重複であることを検証＆スクショ撮影 → `RaidHudState` 終了で `MINIMAP_HUD` が自動復帰することを検証＆スクショ撮影。
  3. **Cut 03（上部中央フル縦積み＆Ashvald 二重 HP 抑止）**: 上端更新通知＋`MAP_NAV_HUD`＋`Ashvald` ボス HUD＋ボス `TARGET_BAR` 同時投入時に `TARGET_BAR` が自動抑止され上端 3 段が非重複であることを検証＆スクショ撮影 → 非ボス雑魚 `TARGET_BAR` に切替えると `Ashvald` 直下の第 4 段に非重複で縦積み表示されることを検証＆スクショ撮影。
  4. **Cut 04（Jukebox × PET_HUD 回避 ＆ 所持金増減 4 行分離 `HUD13` ＆ なでなで×与ダメポップ分離）**: `PET_HUD` 3 体＋`Jukebox` 自動配置＋所持金増減 4 行同時＋なでなで＆与ダメポップ同時で全矩形非重複を検証＆スクショ撮影。
  5. **Cut 05（小画面 `320×240` `130%` スキルバー `HEUI06` クランプ）**: ウィンドウ／論理寸法 `320×240`（または実スケール調整）で `SKILL_BAR` `130%` が `x >= 4 && x + width <= sw - 4` に収まることを検証＆スクショ撮影。
  6. **Cut 06（`CombatHudLayoutScreen` レイド選択＆`全表示: ON` トグル＆重なり警告枠）**: HUD エディタを開き、①レイド部品選択時にミニマップのみ消え他 HUD が見えること、②`全表示: ON` ボタン実クリックで全 11 パーツ同時表示＋既定重なりペアに警告枠・ピルが出ること、を検証＆スクショ撮影し、設定を初期値へ戻して `report.json`（`pass=true`）を書き出す。

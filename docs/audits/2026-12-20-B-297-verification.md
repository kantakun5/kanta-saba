# B-297 検証記録 — UI 被り改修 Wave 2（HUD 同士の動的自動回避・HUD エディタ重なり警告）

- **検証日**: 2026-12-20
- **対象バッチ**: [B-297-UI-OVERLAP-WAVE2-HUD-AVOIDANCE.md](../batches/B-297-UI-OVERLAP-WAVE2-HUD-AVOIDANCE.md)
- **技術設計書**: [2026-12-20-B-297-ui-overlap-wave2-design.md](2026-12-20-B-297-ui-overlap-wave2-design.md)
- **独立パトロール記録**: [2026-12-20-B-297-patrol.md](2026-12-20-B-297-patrol.md)（異種混成 4 体全員 **`PASS` / `P0=0・P1=0`**）
- **独立 Visual QA 記録**: [2026-12-20-B-297-visual-qa.md](2026-12-20-B-297-visual-qa.md)（Gemini 4 Neon 全 3 班 **`PASS` / `P0=0・P1=0・P2=0・P3=0`**）
- **作業ブランチ / 基準 `main` / `main` 統合**: `feat/b297-ui-overlap-wave2` / `40090b2a` / `af484270`（`CLOSED PASS`）

---

## 1. 実装サマリ

1. **`fugu-companion-client`（純 Java HUD 衝突回避ソルバ＆後方互換レイアウト拡張）**:
   - `HudOverlapSolver`: 描画登録順に依存しない単一真実源として、最上段固定帯（更新通知・バニラ BossBar 実表示本数・右上性能行）、上部中央縦積み（`MAP_NAV_HUD` → `Ashvald` ボスプレート → `RAID_BANNER` → `TARGET_BAR`）、`Ashvald` 専用 HP 表示中の同一ボス `TARGET_BAR` 自動抑止、レイド中 `MINIMAP_HUD` 自動一時抑止＆終了後復帰、非レイド右上縦積み（性能行 → `MINIMAP_HUD` → `DUMMY_PANEL`）＆市場トースト左隣／下段退避、Onboarding 用右カラム実効下端、なでなでゲージ×与ダメポップ分離、通常 TAB 上端予約高、およびエディタ重なりペア検出 `detectEditorOverlaps` を純関数で実装。
   - `CombatHudLayout.computeViewportFitRect`（`HEUI06` 小画面拡縮クランプ）、`AshvaldHudLayoutMath` 9 引数 `topOffsetY`＆`estimatePlateRect`、`BalanceDeltaAnimator.resolveNonOverlappingLocalYs`（`HUD13` 所持金増減 10px 行ピッチ保証）、`JukeboxHudLayout` 7 引数 `extraObstacles`＆左障害物直下候補、`OnboardingLayoutMath` 3 引数動的予約（既存 `MINIMAP_BASE_HEIGHT=114` 後方互換維持）、`NormalTabLayout` 12 引数 `reservedTop` オーバーロードを追加。
2. **`fugu-companion-fabric`（ライブ HUD 配線・HUD エディタ改修・実クライアント Bot シナリオ）**:
   - `LiveHudLayoutCoordinator`: バニラ `BossHealthOverlay.events` 反射カウント（0 フォールバック＋テスト用 override）と各クライアント状態から `SolverInput` を構築し、値等価キャッシュ付きで `SolvedHudLayout` を供給。`B-296` の `FuguHudGate.allowLiveHud` 入口ゲートとプローブ単一チョークポイントを 100% 維持。
   - 11 種のライブ HUD オーバーレイと `NormalTabHudRenderer` を `SolvedHudLayout`／`ViewportFitRect` へ接続。`CombatHudOverlay` では狭幅 `320×240` 時の左下 `[生活]` チップおよび `HINT_PANEL` のバニラ下部 HUD／`SKILL_BAR` 退避も追加。
   - `CombatHudLayoutScreen`: `全表示: OFF / ON` トグル、レイド選択時の実戦準拠プレビュー（ミニマップのみ非表示）、非ネオン `McUiPalette.BAR_LOW`（`0xFFC44040`）重なり警告枠・明色面ピル・暗色面ヘルパー帯、Jukebox 自動→カスタム配置シード修正、小画面 `computeViewportFitRect` 適用を実装。
   - `UiOverlapWave2BotScenario`（`ui-overlap-wave2`、`clientBot` 専用）: `fugubot1` 単一クライアント・外部通信ゼロで Cut 01〜06b（全 9 カット）を決定論的に実測検証＆OpenGL スクリーンショット撮影。

---

## 2. 単体テスト＆本番 Companion JAR クリーン検証（`--rerun-tasks`）

- **実行コマンド**:
  ```powershell
  .\gradlew.bat :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar --rerun-tasks --no-daemon --console=plain
  ```
- **証跡**:
  - ログ: `docs/audits/2026-12-20-B-297-evidence/unit-tests-b297-final.log`（SHA-256: `65E926D6C614F24945FF705D97E70B1B216081B450A27AFC35A444FD5A38F1FF`）
  - マニフェスト: [junit-manifest.json](2026-12-20-B-297-evidence/junit-manifest.json)
- **JUnit XML 集計結果**:
  - `fugu-companion-client`: **145 suites / 1,048 tests PASS**（failures=0 / errors=0 / skipped=0）
  - `fugu-companion-fabric`: **99 suites / 717 tests PASS**（failures=0 / errors=0 / skipped=0）
  - 合計: **244 suites / 1,765 tests PASS**（失敗 0・エラー 0・スキップ 0）
- **本番配布 JAR 混入検査**:
  - `FuguCompanion-0.1.6-S9.jar`（17,821,878 bytes、SHA-256: `4E36F3EA549C3FDE9575884EF2E3864EDC08D2B754B04DC2BE3856B3B74B1141`）
  - `dev/fugu/companion/bot/*` エントリ混入: **`0` 件**（`botHits = 0`, `jijBotHits = 0`）

---

## 3. 隔離検証スロット（`slot-2`）実クライアント OpenGL 2 回連続 PASS

- **環境**: `slot-2`（port `1124` / RCON `25576`）、`fugu-coord.ps1 reserve` 予約キュー経由（`verify-server,gui-client`）、`-RequireCompanion -TimeoutSec 360`、Bot `fugubot1`（終了時にリース解放済み）。
  - ※ 検証 PC モニタが縦置き `1080×1920` のため、OS ウィンドウ幅クランプを避け厳密な論理 `640×360` を得る `640×360@1`（Cut 05 は `320×240@1`）へ自動適合して計測・撮影。
- **連続 Run 1**:
  - Run ID: `20261220-220840-slot-2-p26032`（予約 `res-b2b160467a40` / リース `lease-b5b4326604e2`）
  - 結果: **`EXIT 0` / `summary.pass=true` / `report.pass=true` / `screenshots=9` / `fuguErrors=0` / `companionGateVerified=true`**
  - 証跡: `docs/audits/2026-12-20-B-297-evidence/real-client-run1/`
- **連続 Run 2**:
  - Run ID: `20261220-221010-slot-2-p66740`（予約 `res-59b5cd6eccc8` / リース `lease-c83dba0b4334`）
  - 結果: **`EXIT 0` / `summary.pass=true` / `report.pass=true` / `screenshots=9` / `fuguErrors=0` / `companionGateVerified=true`**
  - 証跡: `docs/audits/2026-12-20-B-297-evidence/real-client-run2/`
- **両 Run 実測値ハイライト（全矩形一致・増減アニメのみ経過 ms 差で 10px 以上ピッチ成立）**:
  - **Cut 01（非レイド右上）**: `perf=(565,6,69×8)`、`minimap=(520,18,112×120)`、`dummy=(523,142,108×41)`、`marketToasts=[(336,6,178×38),(336,48,178×38)]`、`onboarding=(480,187,156×54)` → **`overlapPairs=0`**
  - **Cut 02a/02b（レイド中ミニマップ非表示＆復帰）**: Cut 02a `minimapSuppressed=true`・`raidHud=(500,18,136×146)`・`raidBanner=(212,33,216×33)`・`marketToasts=[(316,70,178×38),(316,112,178×38)]`（`overlapPairs=0`）→ Cut 02b `minimapSuppressed=false`・`minimap=(520,18,112×120)`（Cut 01 同一座標へ完全復帰）
  - **Cut 03a/03b（上部中央縦積み＆二重 HP 抑止）**: `update=(296,4,48×8)` → `vanillaBoss=(228,12,184×16)` → `mapNav=(210,32,220×26)` → `ashvald=(173,62,294×57, offsetY=44)`。ボス対象時は `targetBarSuppressed=true`、雑魚対象（`灰の眷属`）時は第 4 段 `targetBar=(224,123,192×35)` に縦積み（`overlapPairs=0`）
  - **Cut 04（Jukebox×Pet・所持金増減 4 行・なでなで×与ダメ）**: `petHud=(6,8,136×96)` vs `jukeboxLivePanel=(6,135,198×90)` 非重複、増減 4 行 `ys` Run 1 `[-43,-33,-23,-10]` / Run 2 `[-46,-36,-26,-10]`（いずれも隣接 10px 以上ピッチ確保）、`petPetting=(272,196,96×22)` vs `damagePopupY=222` 分離
  - **Cut 05（`320×240` `SKILL_BAR` 130% クランプ）**: `fitRect=(4,135,312×63)`（`effectiveScale=1.1223`, 左右 4px 安全マージン内完全包含）
  - **Cut 06a/06b（HUD エディタ）**: レイド選択時 `minimapRect=null`（ミニマップのみ非表示）、`全表示` ボタン（`150,322,134×18`）実クリックで `showAll=true`・全 11 パーツ可視・`overlapPairCount=7` 警告検出
- **スロット設定 SHA-256 完全復元（両 Run とも `match=True`）**:
  - `FuguCore/config.yml`: `401d783336542de6dfe77310cdca9d16058ca654117199715d0accbb706e223d`
  - `server.properties`: `4f9beb9699e2187e5c64f098d82fb81af040bb9a3aceb6b1e39dac5ec2c58bcf`
  - `ops.json`: `7ea86ea9b96c15de83c21fe978cb0643bf6bf3a9291fb08744cd9d3fbb3d088d`

---

## 4. 保護境界・次工程

- **保護境界遵守**: 本番サーバー（`26.2 - コピー`）、実ベータ（`26.2 beta`）、`slot-1`、`distribution/client-installer/pins.json`、本番 DB、`secrets/`、`ai-worker/`、人 OP 名 5 名すべて未接触。作業ブランチ上で `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は未編集。
- **人間確認チェックリスト**: `docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md` §8 に B-297 実機手触り確認項目を追記済み。
- **次工程**: `merge` リース（`lease-d9e19569d803`）経由で `main` 統合（`af484270`）・`CLOSED PASS` 化完了。導線再編 Wave A（旧 `B-236`）は並行バッチ `B-312`（`f35abfb1`）で完遂済みのため、ロードマップ②次順 `B-237`（全画面 `← メニュー` 標準化＋バニラ 3 設備右横チップ）へ進む。

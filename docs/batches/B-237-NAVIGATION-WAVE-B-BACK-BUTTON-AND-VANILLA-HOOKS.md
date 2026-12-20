# B-237: 導線再編 Wave B — 全 Companion 専用 UI `← メニュー` 表示成功確定帰還 ＆ バニラ金床・醸造台・かまど右横石造りチップ

> **Dot 監査反映・現行 `main` 整合版**: `C:\Users\12100f\Desktop\監査\B-237-NAVIGATION-WAVE-B-BACK-BUTTON-AND-VANILLA-HOOKS.md` の全指摘および 2026-12-20 ユーザー確定判断を反映。

- **作成日**: 2026-12-12（2026-12-20 監査反映・現行 `main` `8c4fc449` 基準へ更新）
- **状態**: `CLOSED PASS`（2026-12-21 `main` 統合 `dc99f461`・作業ブランチ `0ac3ae78`・単体 2,144 件 PASS＋`main` 統合後結合テスト PASS・独立パトロール 4 体 PASS・`slot-2` 2 クライアント OpenGL 2 連続 PASS・ライブ 2 連続 PASS・Visual QA 3 班 PASS・`slot-2` SHA-256 完全復元＆リース解放済み）
- **基準 `main`**: `8c4fc449`（`B-312` Wave A 残務統合 `f35abfb1`・`B-297` UI 被り Wave 2 統合 `af484270` 済み）
- **`main` 統合コミット**: `dc99f461`（作業ブランチ `feat/b237-navigation-wave-b` `0ac3ae78`）
- **ブランチ / Worktree / レーン ID**: `feat/b237-navigation-wave-b` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\wt-b237-navigation-wave-b` / `ses_d7440dce5ffezgR7753Igm09mv`
- **対象モジュール**: `fugu-companion-client`, `fugu-companion-fabric`, `fugu-enchant-bridge`, `distribution`, `docs`（`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` は作業ブランチ未編集）
- **並列レーン非重複契約**:
  - 稼働中 `B-304`（`wt-b304-adventure-hub-plaza`）編集ファイル（`AdventureGuideScreen.java` / `GuideUiLayout.java` / `GuideUiLayoutTest.java` / `AdventureHubPlazaBotScenario.java` / `ForgeEligibility.java`）には一切触れない。
  - 稼働中 `B-313`（`feat/b313-beta-memory-distance`）のベータ構成スクリプトには一切触れない（`distribution` は `real-client-test.ps1` の `navigation-wave-b` シナリオ配線のみ）。
- **保護対象（絶対非接触）**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、実ベータ `C:\Users\12100f\Desktop\26.2 beta`、`slot-1`、`distribution/client-installer/`（`pins.json` 含む）、本番 DB、`secrets/`、`ai-worker/`、人 OP 名 5 名。
- **詳細設計書（全 35 具象 `Screen` 照合表・終了所有権表）**: [2026-12-20-B-237-navigation-wave-b-design.md](../audits/2026-12-20-B-237-navigation-wave-b-design.md)

---

## 1. 位置づけ・ユーザー確定仕様（2026-12-20）

導線再編 4 ウェーブの第 2 弾（Wave B）。前提の Wave A（`/menu` 9 カテゴリ最終整理 `B-312` ＋ `H` キー等キーバインド再配置 `B-242c`）および UI 被り改修 Wave 2（`B-297`）が完了したため、Dot 監査（`Desktop\監査\B-237-...`）の安全契約を全面反映して実装する。

### 着手前ユーザー確認（2026-12-20 確定）

| 確認項目 | ユーザー確定判断 |
|---|---|
| **並列レーンと対象画面** | **ファイル非重複で並行着工**：`B-304` 編集中の `AdventureGuideScreen`（既存 `戻る` あり）と一時ビューア／サブモーダル 7 画面（計 8 画面）を監査除外表へ明記し、残り **27 専用画面**＋バニラ 3 設備チップ＋金床実コンテナ検証をファイル非重複で実装する |
| **`← メニュー` の帰還先** | **元機能のカテゴリ＆カード選択**：`/menu` に対応エントリがある画面はそのカテゴリ＆カードを選択表示（自動実行はしない）で開き、対応カードがない画面（`ImagePickScreen` 等）はホームタブを開く |
| **かまど／燻製器チップ要約文言** | **同期件数＋未同期は汎用**：`CookingSnapshot` 同期済み時はサーバー確定カタログ件数から動的表示（現行 `6種の3D調理器具・定番40種＆AI料理`）し、未同期または従来 54 枠環境では数値を固定しない `レシピ図鑑・調理器具・AI料理` を表示する |

---

## 2. ゴール / 非ゴール

### ゴール
1. **表示成功（`OPEN_MENU` 成功応答）確定型の `← メニュー` 共通契約と対象 27 専用 Screen への統一適用**:
   - `BackToMenuButtonMath` および `MenuReturnCoordinator`（`fugu-companion-client` 純 Java）と `HubBackButtons` / `McGuiChrome`（`fugu-companion-fabric`）を新設する。
   - **クリック受付や `beforeSend` で元画面を先に閉じない**。クリック時は接続・Hub 対応能力（`isServerSupported()`）・レイド禁止・画面固有ロック・250ms デバウンス・同一画面の重複要求のみ検査して `OPEN_REQUEST` を送出し、対応する `OPEN_MENU` 成功応答が同一接続世代・同一ワールド世代・同一元画面で到着し、かつ遷移確定時点でも離脱可能（ロック未発生）であることを再確認した後にのみ、**画面所有の終了処理を一度だけ実行して `HubMenuScreen` へ遷移**する。
   - 拒否・無応答・タイムアウト・非対応フォールバック時は元画面と入力状態を完全維持し、遅延・重複・切断後・別画面遷移後の `OPEN_MENU` 応答は無効化する（サーバー側が強制終了した元画面も復活させない）。またロック中は `H` キーや外部 `OPEN_MENU` でも既存ロックを迂回させない。
   - 現行 `fugu-companion-fabric` の全 35 具象 `Screen` を監査表で全件照合し、対象 27 画面（新規搭載 21 画面＋既存 `← メニュー` 6 画面の確定帰還契約への移行）と除外 8 画面を固定の画面数ではなく具象クラス単位で管理・検証する。
2. **バニラ 3 設備（金床・醸造台・かまど／燻製器）の右横石造りコンテキストチップ（`VanillaStationOverlay`）**:
   - `MINECRAFT-UI-DESIGN-SYSTEM.md` v2（`#C6C6C6` 石目パネル＋トウヒ木見出し＋WCAG AA 4.5:1 等倍 `1.0x` 日本語・非ネオン）準拠で、`EXPANDED` / `COLLAPSED_MANUAL` / `COLLAPSED_AUTO` / `HIDDEN` と折りたたみ設定保存（`station-chips.properties`）を実装する（溶鉱炉 `BlastFurnaceScreen` は対象外）。
   - **金床（`AnvilScreen` → `鍛造を開く`）**: 視線・近傍探索（`/forge open`）やカードフォーカスを使わず、`fugu-enchant-bridge` 側で**現在サーバーが開いている `AnvilInventory` の実座標（`getLocation()`）**から同一ディメンション・金床ブロック実在・距離（`<= 6.5m`）・権限・禁止ワールド・鍛造中ロックを検証する。確認できなければ案内のみで `AnvilScreen` を勝手に閉じず別の金床も選ばない。確認成功時は Classic 選好を維持し、Companion モードでは先に旧 `AnvilInventory` をサーバー側で閉じてスロット内アイテムを返却した上でスナップショットを生成し `EnchantForgeScreen` へ直行する。
   - **醸造台（`BrewingStandScreen` → `錬金図鑑を開く`）**: 炉の購入や起動は一切行わず、`AlchemyNetworking.open("DEX")` でサーバーから `FAL1` `open=true`（図鑑タブ・薬屋リラの入手案内込み）を受信した時点で旧コンテナのみ閉じて `FuguAlchemyScreen` を開く（未導入環境では非表示）。
   - **かまど／燻製器（`FurnaceScreen` / `SmokerScreen` → `レシピ手帳を開く`）**: 料理の 3 状態（①未導入／未同期＝チップ非表示 `HIDDEN`・初回フラグ非消費、②従来 54 枠のみ＝`/cook dex` サーバー側コンテナ入替、③専用 UI 提供＝`FGCS` `open=true` 受信確定後に旧コンテナのみ閉じて `FuguCookingScreen` 遷移）を厳密に分離する。
   - **コンテナ外 `slot -999` 誤ドロップ完全遮断（`ContainerSideChipInputGuard`）**: マウス押下起点・ドラッグ・対応するボタン解放をボタン番号単位で追跡し、押下後にチップが折りたたみ・移動・非表示化・画面遷移しても、パネル由来の解放イベントを `AbstractContainerScreen` へ漏らさず、カーソル保持アイテムの誤ドロップをゼロにする（通常スロット操作・ドラッグ分配は維持）。

### 非ゴール
- バニラ金床・醸造台・かまど／燻製器のレシピ・スロット座標変更、非 Mod 向け新規チェスト GUI 作成。
- レイド中・鍛造 3.8 秒ロック中・カジノ Crash／スピン中・ラウンジ確定ベット／対局進行中・コマバトル抽選演出中の強制メニュー離脱、および通常 `ESC` の既存戻り先変更。
- `B-304` 編集中の `AdventureGuideScreen` や一時ビューア `ImagePreviewScreen` 等除外 8 画面への `← メニュー` 追加。
- 本番・実ベータ・`slot-1`・`pins.json`・本番 DB・`secrets/`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` の変更。

---

## 3. 手順 / 並列実装レーン分割（ファイル完全非重複）

1. **Lane B1（`fugu-companion-client` 純 Java 契約・レイアウト・状態機械 ＋ `fugu-enchant-bridge` 開いている金床コンテナ直行検証）**:
   - `BackToMenuButtonMath`, `MenuReturnCoordinator`, `VanillaStationChipLayout`, `VanillaStationChipState`, `ContainerSideChipInputGuard`、および `ForgeAction` / `ForgeProtocolCodec` の `OPEN_CURRENT_ANVIL` 拡張＋単体テスト。
   - `fugu-enchant-bridge`: `ForgeWireCodec` / `ForgeCompanionBridge` / `ForgeSessionService` / `ForgeCommand`（`ForgeEligibility.java` 非接触）に開いている `AnvilInventory` 厳格検証＆遷移と単体テストを追加。
2. **Lane B2-A（`fugu-companion-fabric` 共通帰還基盤 ＋ バニラ 3 設備オーバーレイ ＋ 商店・経済・装備・生活 13 画面）**:
   - `HubClientMod`（`MenuReturnCoordinator` 統合・ロック中 `H`/`OPEN_MENU` 迂回防止）、`HubBackButtons`、`VanillaStationOverlay`、`FuguCompanionClient`、`ForgeNetworking` / `AlchemyNetworking` / `CookingNetworking` コンテナ安全クローズ。
   - 画面適用（13 画面）: `TraderShopScreen`, `SignShopScreen`, `FuguAuctionScreen`, `MarketTerminalScreen`, `TreasuryTaxScreen`, `FishingTerminalScreen`, `EnchantForgeScreen`, `FuguAlchemyScreen`, `PetTerminalScreen`, `FuguCookingScreen`, `FuguLifeScreen`, `FuguMapScreen`, `TvControlScreen`。
3. **Lane B2-B（`fugu-companion-fabric` 戦闘・探索・娯楽・音楽・クライアント作業 14 画面）**:
   - 画面適用（14 画面）: `CombatMenuScreen`, `CombatRuneTreeScreen`, `HuntLobbyScreen`, `FuguRaidScreen`, `FuguKomaBattleScreen`, `FuguGachaScreen`, `FuguCasinoScreen`, `FuguLoungeScreen`, `FuguCardTableScreen`, `FuguRouletteScreen`, `FuguLifeGameScreen`, `JukeboxSettingsScreen`, `CombatHudLayoutScreen`, `ImagePickScreen`（ロック判定ヘルパー・単体テスト込み）。
4. **Lane B3（実機検証シナリオ `navigation-wave-b` / `navigation-wave-b-peer` 配線）**:
   - `src/clientBot` に Companion 必須 2 クライアント検証シナリオ `NavigationWaveBBotScenario` ＋ `NavigationWaveBPeerBotScenario` を追加し、`FuguClientBotMod` と `distribution/scripts/real-client-test.ps1`（`$PeerScenarioMap`・タイムアウト）へ最小追記する。

---

## 4. 完了条件（品質ゲート＆証跡規律）

- [x] `./gradlew :fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava :fugu-companion-fabric:jar :fugu-enchant-bridge:test --rerun-tasks --no-daemon` 全件 PASS（290 suites / 2,144 tests PASS / 失敗 0、証跡: [2026-12-20-B-237-verification.md](../audits/2026-12-20-B-237-verification.md)）。
- [x] 本番 `FuguCompanion` JAR（`FuguCompanion-0.1.6-S9.jar`）の `BOT_HITS=0` / `JIJ_BOT_HITS=0`。
- [x] 全 35 具象 `Screen` の対象 27 / 除外 8 照合、拒否・250ms 連打・遅延・切断・別画面・途中ロック・固有終了処理（HUD 保存/ドラッグ解放、画像選択チケット無効化、各画面 `CLOSE` 一回性）、複数金床/消失/距離超過、料理 3 状態、カーソルアイテム保持時の押下/折りたたみ/解放 `slot -999` 非漏洩が単体テストで証明されていること。
- [x] 異種混成・独立 Read-Only パトロール 4 体（`opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1）＋ Delta 再監査全員 **`PASS`（`P0=0 / P1=0`）**（[2026-12-20-B-237-patrol.md](../audits/2026-12-20-B-237-patrol.md)）。
- [x] 予約キュー経由の隔離検証スロット（`slot-2`、`lease-4ecacf631c29`）で:
  - 実クライアント OpenGL 2 クライアント検証 `real-client-test.ps1 -Scenario navigation-wave-b -RequireCompanion` **2 回連続 PASS**（`20261221-001154` / `20261221-001345`、`fuguErrors=0`、全 13 カット・27 ステップ PASS、設定 SHA-256 完全復元）。
  - サーバー側関連ライブ回帰 `b202-enchant-forge` **2 回連続 PASS**（`fuguOrViaErrorCount=0`）＆スロット全 5,386 ファイル SHA-256 完全復元（`verifyMismatch=0 / strayAfter=0`）＆リース解放済み。
- [x] 独立 Visual QA 3 班で全 13 カット **`PASS`（`P0=0 / P1=0 / P2=0`）**（[2026-12-20-B-237-visual-qa.md](../audits/2026-12-20-B-237-visual-qa.md)）、ユーザー実機確認チェックリスト（`docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md` §9）追記済み。

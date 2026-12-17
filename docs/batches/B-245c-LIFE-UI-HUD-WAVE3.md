# B-245c: Fugu Life Wave 3 — 専用 Companion UI・生活モード HUD・FLV1 3D 補助描画 計画書

- **作成日**: 2026-12-16
- **状態**: **`CLOSED`（2026-12-17）** — 実装・単体テスト・独立パトロール・実クライアント 2 回連続・2-Bot ライブテスト 2 回連続・独立 Visual QA（P0=0/P1=0）・検証環境復元・コミット・`main` 統合まで完了（feat `8c367ed5` / main 統合 `e1bd0538`）
- **親計画（凍結・未改変）**: [B-245-FUGU-LIFE-REBORN.md](B-245-FUGU-LIFE-REBORN.md) §4.4
- **設計（凍結・未改変）**: [B-245-LIFE-JOBS-REVIVAL-DESIGN.md](../design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md) §6
- **UI デザイン**: [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) v2
- **ブランチ / Worktree**: `feat/b245c-life-ui-hud` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b245c-life-ui-hud`（起点 `main` `95728d4f`）
- **P2-02 所有者契約確認票（別票）**: [2026-12-16-B-245c-p2-02-ownership-contract.md](../audits/2026-12-16-B-245c-p2-02-ownership-contract.md)
- **対象モジュール（予定）**:
  - `fugu-companion-client`（純 Java レイアウト・画面モデル・HUD クライアント状態・設定移行）
  - `fugu-companion-fabric`（`FuguLifeScreen` / `LifeHudOverlay` / `FLV1` 補助描画 / ネットワーク受信 / キー転送）
  - `fugu-life-core`（既存 `LifeWireCodec` / 受信状態機械をクライアントへ同梱・再利用。仕様変更なしを基本）
  - `fugu-command-hub`（`/menu` 生活職導線・`/kasegi` ガイド更新）
  - `fugu-life`（スコープ B の場合のみ: コマンド・UI 状態配信の最小配線）
- **本番・検証環境**: 本番サーバー・`pins.json`・本番プレイヤーデータ・凍結 3 文書は未変更。検証は P1-11 承認（2026-12-16）に基づき `slot-3` のみ一時使用し、検証ハーネス（`distribution/scripts/real-client-test.ps1`・`distribution/live-test/**`）を追加、終了時に `slot-3` をバックアップへ完全復元済み

---

## 1. 目的と位置づけ

`B-245a-sandbox` で隔離基盤（`fugu-life-core` の契約・受信状態機械、`fugu-life` の永続化・模擬）を完了した。Wave 3 では、設計 §6 に従って **生活モード専用の Companion UI/HUD/3D 補助描画** を実装し、生活職をゲーム内で見て操作できる導線を整える。

本計画は P2-02（Wave 3 着手前条件: B-235/236/237/240/241/242/246 の実装状態確認と所有契約の固定・別票確認）を独立監査票で確認したうえで着工する。2026-12-16 にユーザー確認済み（P2-02 所有者契約・§3 仕様はすべて提案どおり確定、**スコープ B 選択**、`fugu-companion-fabric` の並行所有承認済み）。これから実装へ着手する。実サーバー投入・検証スロット利用・実クライアント検証は **P1-11 の別承認後** に行う。

### 1.1 既存バッチの実装状態確認（P2-02 調査結果・2026-12-16 時点）

| バッチ | 文書上の状態 | `main` の実装状態（実測） | B-245c への所有契約 |
|---|---|---|---|
| **B-235**（ラウンジ・フグ人生ゲーム） | `CLOSED` PASS（`main` `3b4d91b6` 系） | `FuguLifeGameScreen` / `LifeGameLayoutMath` 等が存在 | `fugu-companion-fabric/.../lounge/**` は B-235 所有。B-245c は変更しない。ゲーム内 `H` キーは画面内ローカル処理であり、グローバル `H`（`/menu`）とは競合しない（画面表示中はグローバルキーバインド非発火）。 |
| **B-236**（導線再編 Wave A） | `計画`（文書上は実装未着手） | キー既定値は実装済み観測: `HubClientMod.DEFAULT_HUB_MENU_KEY = H`、`FuguCompanionClient.jobSkill1Key = ;` / `jobSkill2Key = '`、`JukeboxClientMod` の `,` / `.`。`HubCatalog` のカテゴリは 10 件（9 プレイヤー＋OP）で、`jobs_browse` / `jobskill` は現状 `combat` に配置 | キー既定値（`H` / `;` / `'` / `G`）は B-236 契約を維持し、B-245c は変更しない。B-236 の全カタログ整理は B-245c の範囲外。 |
| **B-237**（導線再編 Wave B） | `計画`（文書上は実装未着手） | `McGuiChrome` 共通 `← メニュー` ヘルパー / `VanillaStationOverlay` は未実装（`← メニュー` は各画面が個別実装） | `← メニュー` の挙動契約（250ms デバウンス、`HubClientMod.requestOpenMenuEntry` の `beforeSend` 内でのみ現画面クローズ通知、事前 `onClose()` 禁止）を B-245c の `FuguLifeScreen` / `CombatHudLayoutScreen` に適用する。B-245c では B-237 の全画面展開・バニラ 3 設備チップは実装しない。 |
| **B-240 / B-246**（料理 UI・AI 3D） | `CLOSED` PASS（`main` `b3c1fcc4` / `43a5cfd2`） | `FuguCookingScreen`・`cooking` クライアント状態・3D 描画資産が存在 | `dev.fugu.companion.*.cooking.*` は変更しない。`FuguCompanionClient` の描画・キー処理で料理 UI を阻害しない。 |
| **B-241**（戦闘ビジュアル刷新） | `CLOSED` PASS（`main` `c26293e5`） | `CombatHudOverlay`・`CombatHudLayout`（10 `HudPart`）・`CombatHudLayoutScreen`・`TARGET_BAR`・`CombatKeyBindings`（`G/Q/E/R/Z/X/F/V/C/I/K/L`）が存在 | 戦闘 HUD・照準・ターゲットバー・キー既定値を維持。B-245c は `HudPart.LIFE_HUD`（11 番目）追加・`CombatHudOverlay` の `renderLifeChip` 切替のみ最小変更し、戦闘表示を退行させない。 |
| **B-248 / B-249h 等** | `CLOSED` PASS（`main` 統合済み） | 既存 Companion UI 変更を含む | 変更しない。ただし稼働レーン `ses-b249h-kantalab-mocap-reel` が `fugu-companion-fabric` を所有しているため、モジュール重複の事前確認を別途行う（§6）。 |

---

## 2. ゴール / 非ゴール

### 2.1 ゴール（凍結設計 §6・B-245 正本 §4.4 準拠）
1. **専用生活職ハブ画面 `FuguLifeScreen`（`/life`、`442×256` 石造り 2 ペイン、5 タブ）**
   - 左上ドックに共通 **`← メニュー`** ボタン常設（B-237 デバウンス安全契約準拠）。
   - タブ: ①生活職一覧（7 職カード、メイン 2 枠、レベル・称号・XP バー・王冠バッジ、各 Fugu 画面への直通ボタン `/fish` `/alchemy` `/craftlevel` `/forge` `/cook` `/shop`）②スキル＆熟練（パッシブ 3 種、アクティブ技 2 枠、割当スロット動的キー表示）③ギルド依頼（3 件の進捗バー・受取・1 日 1 回リロール・リセット残時間）④収支・税・国庫（本日収入・15k/50k 税ゲージ・国庫ブースト・`/treasury` 直通）⑤実績＆マルチ特典（マイルストーン受取・メイン専門特典・Wave 4 安全委託工房ガイド）。
   - 受信データ: `FLF1 STATE_PAGE`（`sectionKind 1..6`）を `LifeStatePageAssembler` で組み立てた現行状態ページ、`ACTION_RESULT`、`CONSENT_PROMPT` / `CONSENT_STATUS`。送信: `FLK1` 各操作（`fugu:life_c2s`）。
   - 文言・配色・タイポグラフィは `MINECRAFT-UI-DESIGN-SYSTEM.md` v2（非ネオン・等倍日本語・WCAG AA）および `McUiPalette` / `McGuiChrome` に完全準拠。
2. **生活モード専用 HUD `LifeHudOverlay` と `CombatHudLayout.HudPart.LIFE_HUD` 統合**
   - `fugu:life_hud_s2c`（`FLH1`）受信中は `CombatHudOverlay#renderLifeChip` を非表示化し、`LifeHudOverlay` を描画する。受信失効・切断・世界移動・モード切替時は旧チップへ安全に復帰する。
   - 表示要素: メイン職バッジ＋Lv＋スリム XP バー（獲得時フロート、`F9` 低モーション準拠）、生活技 2 スロット（`CombatKeyBindings.keyLabel(...)` 由来の動的キー表記・CD 残秒・モード発動中ゲージ）、ピン留め依頼 1 件またはナブラ/鉱脈ソナー通知のミニ 1 行チップ。
   - `CombatHudLayout.HudPart` に `LIFE_HUD` を追加（11 パート）。`CombatHudLayoutScreen` の編集対象・描画順・ヒット順・設定永続化（`combat.properties`）へ統合し、**旧設定（10 パートのみの既存ファイル）を保持したまま新パートを既定値で追加する移行** を実装。
   - `G` キーで戦闘モードへ入ると即座に戦闘 HUD へ切り替わり、画面干渉ゼロ。
3. **キー転送と同時発火防止**
   - 生活技キー（既定 `;` = スロット 1、`'` = スロット 2）の転送先を新コマンド体系へ切り替える（詳細は §3 の確認事項）。
   - 旧 `R` / `H` からの生活技（`/js1` `/js2`）転送経路・新割当キーの同時発火を禁止し、単体テストで固定。
4. **`FLV1` 3D 補助描画**
   - `fugu:life_vfx_s2c` の `SONAR_POINTS`（最大 64 点、TTL 15 秒以内）および `WAND_GHOST`（最大 27 セル、TTL 5 秒以内）をクライアントのワールド描画へ補助表示（既存の Condenser/ディメンション等の手法に準拠し、バニラ/Sodium/Iris 互換の標準 `RenderTypes` のみ）。
   - 状態機械は既存 `LifeVfxSyncState`（単一 `vfxSeq` 空間・TTL・不明世界閉鎖）を使用。ghost モデルの単体判定を実クライアント描画合格と混同しない。
5. **`/menu` と `/kasegi` の生活職導線**
   - `HubCatalog` に生活職ハブ `/life` のエントリを追加（プラグイン `FuguLife` 有効時のみ表示する `plugin` ガード付き）。
   - `EarningGuideCatalog`（`/kasegi`）に生活職 7 職・依頼・成長の案内を追加（数値は確定値の範囲のみ。未確定単価・確率は書かない）。

### 2.2 非ゴール（今回やらないこと）
- Wave 2（`B-245b`）の既存生活プラグイン SPI 接続・`FuguRpg` 旧スキル抑止・`FuguJobsBridge` 分離・実経済/税/保護/同意の実作用・Core 拡張。
- Wave 4（`B-245d`）安全委託工房エスクロー・Jobs Reborn 引退・実機 2-Bot/実クライアント必須シナリオの完了判定。
- B-236 の `/menu` 全カテゴリ再整理・B-237 の全画面 `← メニュー` 一括展開・バニラ 3 設備チップ。
- B-240/B-246 料理 UI・3D 品質、B-241 戦闘 HUD、B-235 ラウンジ画面、`LoungeNetworking` 等の変更。
- 本番サーバー・`pins.json`・本番プレイヤーデータ・凍結 3 文書・`LifeDatabase` DDL の変更。

---

## 3. 確認が必要な仕様（いまの値 / 案 / 理由）

> **2026-12-16 ユーザー確認結果**: 下記 1〜6・8 は **提案どおり確定**、#7 は **スコープ B を選択**（キー既定維持＋`;`→`/life1`・`'`→`/life2`、`LIFE_HUD`=`lifeHud`/`生活HUD`/`0.85`/`0.92`/`0.01`/`0.99`、既存 10 パート設定保持移行、`FuguLifeScreen` 仕様、`/menu` `life` を `economy` 追加、`/kasegi` 更新、並行所有可）。

| # | 項目 | いまの値 | 案（推奨） | 理由 |
|---|---|---|---|---|
| 1 | キー割当の所有 | `H`=`/menu`、`;`=生活技 1、`'`=生活技 2、`G`=戦闘切替（B-236 実装値）。`;` / `'` の送信先コマンドは現在 `/js1` `/js2` | 既定キーは変更せず、送信先を `/life1` `/life2` に切替（`FuguLife` コマンド仕様準拠）。旧 `R`/`H` からの `/js1` `/js2` 転送経路は削除または無効化し、同時発火テストを追加 | 正本 §3.7 で `FuguLife` は `/life /life1 /life2` のみ宣言、`fugu-rpg` は Wave 2 で `/js1 /js2` をフォワードする計画。クライアントが旧コマンドを送り続けると新基盤で発火しない |
| 2 | `LIFE_HUD` メタデータ・既定配置 | 新規（`HudPart` は現 10 件） | key=`lifeHud`、表示名=`生活HUD`、既定 `scale=0.85` / `opacity=0.92` / `xRatio=0.01` / `yRatio=0.99`（左下・既存チップ位置準拠） | 旧 `renderLifeChip` が左下（x=6, y=sh-20）にあり、既存 `HINT_PANEL` と同じ操作感の既定値。数値はユーザー確認対象 |
| 3 | ライフ HUD 受信の表示制御 | `CombatHudOverlay` が常時 `renderLifeChip` を描画 | `fugu:life_hud_s2c` の有効スナップショット保持中のみ `LifeHudOverlay` を表示し旧チップを非表示。切断・世界移動・期限切れ・モード切替で旧チップへ復帰。`HudPart.LIFE_HUD` の表示トグルは `CombatClientSettings` の既存 HUD 保存に従う | 正本 §4.4 の受信失効時旧チップ復帰・戦闘表示維持の要求。追加の独自設定キーは作らない |
| 4 | 旧設定移行 | `combat.properties` に 10 パート分の `hudPart.*` を保存 | 既存ファイル読込時、欠落する `LIFE_HUD` のみ `defaultConfig()` で補完し、既存 10 パート値は保持。保存時は 11 パートを書き出す。既存テストの 10→11 のみ期待値更新 | 既存プレイヤーの配置・拡大率を失わない。既存 `CombatClientSettings` の読み書き契約と最小差分 |
| 5 | `FuguLifeScreen` 基本仕様 | 未実装 | `442×256`、石造り 2 ペイン（左 `134×256` ドック + `4px` 間隔 + 右 `304×256` トレイ）、5 タブ、左上 `← メニュー`、`McUiPalette` / `McGuiChrome` 使用、1.0x 日本語 | 凍結設計 §6.1 と既存 `FishingTerminalScreen` / `JukeboxSettingsScreen` / `FuguRaidScreen` の Plan C レイアウトに一致 |
| 6 | `/menu`・`/kasegi` 追加内容 | `/life` エントリなし。`/kasegi` に生活職案内なし | `HubCatalog` に `life`（表示名「生活職ハブ」、コマンド `life`、プラグイン `FuguLife`、権限 `fugu.life.use`）を `economy` カテゴリへ追加。`EarningGuideCatalog` に 7 職・デイリー依頼・成長の案内節を追加（金額は確定済み `10,000 C` 税引前額面等のみ記載） | B-236 の `economy` 導線と整合。プラグイン不在時は既存 `plugin` フィルタで自動非表示 |
| 7 | 実サーバー接続を伴う完了範囲 | `B-245a` は隔離 sandbox のみ、`fugu-life` は未登録 | §4 のスコープ A（クライアント UI/HUD/単体検証まで先行、実通信・実表示は別ゲート）を推奨。スコープ B は `fugu-life` 実登録・検証スロット・P1-11 別承認が必要 | Wave 2・P1-11 未承認の現状で、実クライアント検証を完了条件にすると別承認待ちで停止するため。スコープ A でも単体テスト・静的パトロール・コードレビューは完了可能 |
| 8 | モジュール重複の並行所有 | 稼働レーン `ses-b249h-kantalab-mocap-reel` が `fugu-companion-fabric` を所有（STALE `ses-b215-tab-overhaul-pay` は `fugu-companion-client` / `fugu-companion-fabric` を所有表記） | 並行所有をユーザー確認のうえ `lane-register`（`fugu-life-core,fugu-companion-client,fugu-companion-fabric,fugu-command-hub,fugu-life`）を実行し、マージ時は `merge` リースで順次統合 | AGENTS.md 複数セッション並列ルール「担当モジュール重複時のみ事前確認」 |

---

## 4. スコープ（確定: スコープ B）

**2026-12-16 ユーザー選択: スコープ B（サーバー配線＋実機検証まで一括）**。

### 4.1 クライアント UI/HUD（スコープ A 部分・確定仕様）
- `fugu-companion-client`（純 Java）:
  - `LifeUiLayoutMath`（`442×256` 2 ペイン・5 タブ・戻るボタン座標）
  - `LifeHudLayoutMath` / `LifeHudClientState`（`FLH1` スナップショット保持・`LIFE_HUD` 表示判定・旧チップ復帰条件）
  - `LifeVfxPreviewState`（`FLV1` 補助描画用座標変換）
  - `CombatHudLayout` へ `LIFE_HUD` 追加（`lifeHud` / `生活HUD` / `0.85` / `0.92` / `0.01` / `0.99`）
  - `CombatClientSettings` の既存 10 パート保持・`LIFE_HUD` 既定値補完移行
  - 画面モデル（7 職カード・5 タブ・依頼・税・マイルストーン表示データ変換）
- `fugu-companion-fabric`:
  - `FuguLifeScreen`（`McUiPalette` / `McGuiChrome`・戻るボタンは B-237 デバウンス契約準拠）
  - `LifeHudOverlay`（HUD 要素登録・`CombatHudOverlay#renderLifeChip` 切替・受信失効復帰）
  - `CombatHudLayoutScreen` の 11 パート対応
  - `LifeClientNetworking`（`fugu:life_s2c` / `fugu:life_hud_s2c` / `fugu:life_vfx_s2c` 受信、`fugu:life_c2s` 送信、`LifeWireCodec` / 受信状態機械の利用）
  - `LifeVfxWorldRenderer`（`FLV1` 3D 補助描画・標準 `RenderTypes` のみ）
  - `FuguCompanionClient` の生活技キー転送を `/life1` `/life2` へ切替・旧 `R`/`H` 同時発火防止
  - `fugu-companion-fabric` の Gradle に `fugu-life-core` を `implementation` + `include` で 1 回同梱
- `fugu-life-core`: 仕様変更なしを基本（既存コードをそのまま同梱。不具合判明時のみ別途確認）。

### 4.2 サーバー側最小配線（スコープ B 部分）
- `fugu-life`:
  - `FuguLifePlugin` を実登録可能な構成へ拡張（ただし Wave 2 の SPI 接続・実経済作用・Jobs/RPG 連携・保護/修理の実効果は **OFF 固定**、`featureFlagsMask = 0x00000000` 固定）。
  - `/life` `/life1` `/life2` の実コマンド受付（`LifeCommand` / `LifeCommandEligibility` 既存純モデルを利用）。`/life` で Companion へ UI 状態ページ（`FLF1 STATE_PAGE`）を配信し `FuguLifeScreen` を開かせる。`/life1` `/life2` は生活技スロット発動要求（`CAST_SKILL` 相当）を Companion 経由またはサーバー内で処理する（実際のスキル効果は Wave 2 まで OFF、結果通知のみ）。
  - Companion からの `fugu:life_c2s`（`FLK1`）受信: 既存 `LifeSingleWriterSqliteEngine` / `LifeDatabase` と純モデルを用い、UI 操作用の最小ハンドラ（`SYNC_STATE_REQUEST`、`TOGGLE_SETTING`、`SWITCH_MAIN_JOBS`（無料切替、有料は `FEATURE_DISABLED` 拒否）、`ASSIGN_SKILL`、`QUEST_CLAIM`、`QUEST_REROLL`、`MILESTONE_CLAIM`、`CAST_SKILL` は機能 OFF 理由で拒否、`CONSENT_RESPONSE` は同意基盤の範囲で処理可否を精査）を実装。
  - `fugu:life_hud_s2c`（`FLH1`）: ログイン・状態変更・`SYNC_STATE_REQUEST` 時にスナップショットを配信し、更新時は `HUD_DELTA` / `HUD_CLEAR` を配信。
  - `fugu:life_vfx_s2c`（`FLV1`）: ソナー/ワンドゴーストの補助通知を配信（テスト用トリガー含む。実効果 OFF）。
  - SQLite DB 配置・設定は検証環境（P1-11）で別途固定し、本番プレイヤーデータには触れない。
- 実機検証: **P1-11 の別承認後**、検証専用構成の `slot-2`/`slot-3` で `fugu-life` を含む検証用サーバー構成を起動し、Companion 実クライアント（OpenGL・`-RequireCompanion`）で `FuguLifeScreen` 全 5 タブ・`LifeHudOverlay`・キー転送・戻る操作・同意/拒否/失効・切断時消去・3D 補助描画を実測し、スクリーンショット・ログ証跡と独立 Visual QA を取得する。2-Bot シナリオ（ライブテスト）も 2 回連続 PASS を取得する。
- **検証用 fixture の扱い**: Wave 2 の依頼カタログ生成が未接続のため、検証環境では `fugu-life/config.yml` の `verification-fixture: true` で確定値ベースの固定依頼セットを seed して UI を実証する。本番既定は `false` であり、依頼カタログ未設定時は `/life` が「生活職カタログ未設定」を返して状態ページを捏造しない（Wave 2 接続後に本番カタログを別承認で確定）。
- 必要な別承認（P1-11）: 検証環境排他構成、検証スロット・`gui-client` 予約、検証用サーバー構成、JAR 配置。**本承認（スコープ B 選択）は P1-11 の環境構成自体の承認を兼ねない** ため、実機検証開始前に別票で明示承認を得る。

### 4.3 スコープ外
- Wave 2（SPI 接続・Jobs 移行・実経済/税/保護/鍛造/修理の実作用）、Wave 4（安全委託工房エスクロー）、B-236 全体・B-237 全体の未実装範囲、本番サーバー・`pins.json`・検証 `slot-1`・本番プレイヤーデータ。`fugu-life-core` の既存 23 表+6 トリガ DDL は変更しない。

---

## 5. 実装レーン分割案（ファイル非重複・`meta/muse-ember-1.1#max` へ委譲）

| レーン | 担当ファイル範囲 | 内容 |
|---|---|---|
| Lane 1（純 Java モデル） | `fugu-companion-client/src/main/java/dev/fugu/companion/client/life/**`、`combat/CombatHudLayout.java`、`combat/CombatClientSettings.java`、対応テスト | レイアウト数学・画面モデル・HUD 状態・設定移行・`LIFE_HUD` 追加 |
| Lane 2（Fabric UI/HUD/通信） | `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/life/**`、`CombatHudOverlay.java`、`CombatHudLayoutScreen.java`、`FuguCompanionClient.java`、`fugu-companion-fabric/build.gradle.kts`、対応テスト | `FuguLifeScreen`・`LifeHudOverlay`・`LifeClientNetworking`・`LifeVfxWorldRenderer`・キー転送・同梱設定 |
| Lane 3（Command Hub） | `fugu-command-hub/src/main/java/dev/fugu/hub/HubCatalog.java`、`EarningGuideCatalog.java`、対応テスト | `/menu` 生活職エントリ・`/kasegi` 案内 |
| 統合・検証 | 独立パトロール 4 班（Read-Only）＋指揮官で差分確認 | 触ったモジュール全単体テスト、独立パトロール、証跡文書 |

Lane 1 と Lane 2 は `CombatHudLayout` のインターフェースを先に固定してから並列化するか、Lane 1 → Lane 2 の順次実行とする。Lane 3 は独立並列。

| Lane 4（サーバー配線・スコープ B） | `fugu-life/src/main/java/dev/fugu/life/**`（新規 `companion/**` 等）、`fugu-life/build.gradle.kts`、`plugin.yml`、対応テスト（`fugu-life/src/test/java/**`） | `FuguLifePlugin` 実登録、`/life` `/life1` `/life2` コマンド、`fugu:life_s2c`/`fugu:life_c2s`/`fugu:life_hud_s2c`/`fugu:life_vfx_s2c` ブリッジ、UI 状態ページ・HUD スナップショット配信、最小 UI 操作ハンドラ。既存 `LifeDatabase` DDL・既存サンドボックス純モデルは不変 |

Lane 4 は Lane 1 の画面モデル・Lane 2 の受信プロトコルと並行可能だが、`LifeWireCodec` のメッセージ定義を正本仕様（§3.6）に従って確認してから着手する。`FuguLifePlugin` の実登録可否は単体テストで「`SANDBOX_MODE` 相当の機能フラグ OFF」を維持したまま行い、Wave 2 実作用は実装しない。

---

## 6. 着手条件・確認済み事項

1. ~~P2-02 所有者契約のユーザー確認~~ → **2026-12-16 承認済み**（[2026-12-16-B-245c-p2-02-ownership-contract.md](../audits/2026-12-16-B-245c-p2-02-ownership-contract.md)）。
2. ~~§3 の仕様確認~~ → **2026-12-16 提案どおり確定**（スコープ B 選択）。
3. ~~モジュール重複の事前確認~~ → **2026-12-16 並行所有承認済み**。`fugu-coord.ps1 lane-register -Session <id> -Branch feat/b245c-life-ui-hud -Worktree <path> -Modules fugu-life-core,fugu-companion-client,fugu-companion-fabric,fugu-command-hub,fugu-life -Batch B-245c` を実行する。
4. ~~**P1-11 検証環境の別承認**~~ → **2026-12-16 承認済み・2026-12-17 実施済み**（[承認申請票](../audits/2026-12-16-B-245c-p1-11-verification-env-approval-request.md) / [検証証跡](../audits/2026-12-17-B-245c-p1-11-verification-evidence.md)）。

---

## 8. 実施結果（2026-12-17・完了記録）

- **単体テスト**: client 689 / fabric 352 / hub 71 / life 221 / life-core 124 = **1,457 テスト全 PASS**（failures=0 / errors=0 / skipped=0）、`:fugu-life:verifyLifeArtifacts` **PASS**（failures=0）。
- **独立パトロール**: 実装後 4 班（異種混成）P0=0 / P1=0、QA 修正後再パトロール 4 班 P0=0 / P1=0。
- **実クライアント検証（OpenGL・`-RequireCompanion`）**: `20261217-233959-slot-3-p14948-b245c-life-ui` / `20261217-234235-slot-3-p15920-b245c-life-ui` の **2 回連続 PASS**（各 `fuguErrors=0`、`reportPass=true`、`peerReportPass=true`、`companionGateVerified=true`、12 スクリーンショット）。
- **2-Bot ライブテスト**: `20261217-232238-custom-p972-b245c-life.json` / `20261217-232322-custom-p10628-b245c-life.json` の **2 回連続 PASS**（各 5 ステップ PASS、`fuguOrViaErrorCount=0`、fixture DB 整合）。
- **独立 Visual QA**: 初回 FAIL（P0=0 / P1=3 / P2=7）→ 同意バー残留・peer 低解像度・生活 HUD 重なりを是正 → 再撮影で **PASS（P0=0 / P1=0 / P2=6）**（[Visual QA 票](../audits/2026-12-17-B-245c-visual-qa.md)）。
- **検証環境復元**: `slot-3` をバックアップへ完全復元（2,256 ファイル missing=0 / extra=0 / diff=0）、Paper/クライアント残存 0、`coord` リース解放。
- **コミット・`main` 統合（2026-12-17 ユーザー指示「統合以降」で実施）**: ブランチ `feat/b245c-life-ui-hud` コミット `8c367ed5`、`main` 取り込み `4a9cacb7`、`main` への `--no-ff` 統合 `e1bd0538`、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新 `32c30792`。統合後 5 モジュール単体テスト・`:fugu-life:verifyLifeArtifacts` 再実行 PASS。詳細は [2026-12-17-B-245c-p1-11-verification-evidence.md](../audits/2026-12-17-B-245c-p1-11-verification-evidence.md)。

---

## 7. 完了条件（スコープ B）

1. 実装レーン完了: Lane 1〜4 のコード・単体テスト作成、触った全モジュール（`fugu-life-core` 回帰含む）の単体テスト全 PASS（既知環境依存 2 件を除く）。
2. 凍結文書・既存他バッチ所有ファイル（B-235/B-240/B-241/B-246 の画面・戦闘 HUD・料理 UI、`LifeDatabase.java` DDL、本番・検証環境・`pins.json`）が未変更であること。
3. 独立パトロール 4 班（異種混成）が **`P0=0 / P1=0`** で PASS。
4. P1-11 承認後、検証環境で実クライアント（OpenGL・`-RequireCompanion`）検証（`FuguLifeScreen` 全 5 タブ・`LifeHudOverlay`・`LIFE_HUD` 設定移行・キー転送同時発火なし・`← メニュー`・同意/拒否/失効・切断時消去・`FLV1` 3D 補助描画・既存料理/戦闘 UI 非退行）および 2-Bot ライブテスト 2 回連続 PASS、独立 Visual QA（`P0=0 / P1=0`）。
5. 証跡文書（`docs/audits/2026-12-16-B-245c-...md`）に、変更ファイル・テスト結果・実機/Visual QA 証跡・未検証範囲を明記。
6. コミット・`main` 統合はユーザー指示に従う（無断で行わない）。

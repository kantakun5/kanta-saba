# B-245c（Wave 3）P2-02 所有者契約・確認票（別票）

- **作成日**: 2026-12-16
- **状態**: **承認済み（2026-12-16 ユーザー確認済み・全項目提案どおり確定・スコープ B 選択・並行所有可）** — B-245c 着工可（実機検証は P1-11 別承認後）
- **対象**: `B-245-FUGU-LIFE-REBORN.md` §4.4 / P2-02、および `docs/design/B-245-LIFE-JOBS-REVIVAL-DESIGN.md` §6
- **凍結文書の SHA-256（測定元を区別）**:
  - **B-245a 監査票に記録された当時の作業木バイト値（履歴スナップショット、現在の checkout では再現しない）**: 正本 `2A0D2A0986CA08874DE9131BC4A45FE6274420177333A3EF8C87F254AD4050A2` / 背景設計 `660E9584B80C81D1D74F6A360AC13A6828A846CB418A6E6F5CB51BD7797CB3A8` / v9 マニフェスト `55DF49F2124D7605DBE04C43CAF45F75AC63C9D724681FF5FCC2D1DD4A17249F`
  - **本 worktree 実ファイル（`core.autocrlf=true` による CRLF checkout バイト、Python で実測）**: 正本 `2A0D2A0986CA08874DE9131BC4A45FE6274420177333A3EF8C87F254AD4050A2` / 背景設計 `80DF25CEA78C64553DCE2DB9395184BB11A4D41346EB86100386384F99FD6337` / v9 マニフェスト `C45A36F8D992FA1D34F6788C39AB3985683726B1A79DA35D3724E476CC8B9BDA`
  - **参考: Git blob（LF 正規化後）**: 正本 `53AF01B84D1866A437A9842AE342555A190F6C8C5EEE55887874881EDCAE8EC3` / 背景設計 `4803F642E9E5687B60B7AB9C0AE42EA6CF2645F8FCFCCAA5B24B8135886BB49D` / v9 マニフェスト `487C63C6EDA4E11C86CBC08F7D9B162D66A108D363CCEB07BD548D5B727878AD`
  - いずれも内容は不変（凍結文書は未編集、改行コード差のみ）。
- **関連計画書**: [B-245c-LIFE-UI-HUD-WAVE3.md](../batches/B-245c-LIFE-UI-HUD-WAVE3.md)（本確認票の承認後に状態を更新）

---

## 1. 実装状態の実測（2026-12-16、`main` `95728d4f` 時点）

| バッチ | 文書状態 | 実測した主なファイル・挙動 | B-245c が触る範囲 |
|---|---|---|---|
| B-235 ラウンジ・フグ人生ゲーム | `CLOSED` PASS（`main` 取込済） | `fugu-companion-fabric/.../lounge/FuguLifeGameScreen.java`、`fugu-companion-client/.../lounge/LifeGameLayoutMath.java`。画面内 `H` キーはローカル処理 | 触らない |
| B-236 導線再編 Wave A | `計画`（実装未着手） | キー既定値は `HubClientMod.DEFAULT_HUB_MENU_KEY = H`、`FuguCompanionClient` の `jobSkill1Key = ;` / `jobSkill2Key = '`、`JukeboxClientMod` の `,` / `.` を確認。`HubCatalog` は 10 カテゴリ（`admin` 含む）、`jobs_browse`・`jobskill` は `combat` に所在 | 既定キーは変更しない。`/menu` に `life` エントリ追加のみ（`economy` 案） |
| B-237 導線再編 Wave B | `計画`（実装未着手） | `McGuiChrome` に共通 `← メニュー` ヘルパーなし。`FuguCookingScreen`・`JukeboxSettingsScreen`・`FuguRaidScreen` 等は個別に戻るボタン実装 | `FuguLifeScreen` と `CombatHudLayoutScreen` の戻るボタンを契約準拠で実装（B-237 全画面展開は触らない） |
| B-240 / B-246 料理 UI・AI 3D | `CLOSED` PASS（`b3c1fcc4` / `43a5cfd2`） | `cooking/FuguCookingScreen.java`、`cooking/*` モデル・3D 資産あり | 触らない（`FuguCompanionClient` の既存処理を退行させない） |
| B-241 戦闘ビジュアル刷新 | `CLOSED` PASS（`c26293e5`） | `CombatHudLayout.HudPart` は 10 件（`SKILL_BAR`〜`MAP_NAV_HUD`）、`TARGET_BAR` あり。`CombatHudOverlay#renderLifeChip` あり。`CombatKeyBindings` に `G` 戦闘モード等 | `LIFE_HUD` 追加・`renderLifeChip` 切替・`CombatHudLayoutScreen` 11 パート対応のみ。戦闘表示・照準・`TARGET_BAR` は不変 |
| 参考: `fugu-life-core` / `fugu-life` | `CLOSED` PASS（B-245a） | `LifeWireCodec`・受信状態機械 4 種・`LifeStatePageAssembler`・`LifeHudSyncState`・`LifeVfxSyncState`・`LifeConsentClientState` は既存。`FuguLifePlugin` は B-245a 時点では `SANDBOX_MODE=true`・未登録（B-245c スコープ B で実登録化） | `fugu-life-core` は既存仕様を維持しつつ Fabric へ同梱。`fugu-life` はスコープ B としてコマンド・状態配信・チャンネル配線を実装（実経済・実効果・Wave 2 SPI は OFF 固定） |

## 2. 所有者契約（提案）

### 2.1 キー・コマンド転送
| キー | 既定値 | 所有者 | B-245c の扱い |
|---|---|---|---|
| ハブメニュー | `H`（`GLFW_KEY_H`） | `HubClientMod.DEFAULT_HUB_MENU_KEY`（B-236 契約） | 変更しない。`FuguLifeScreen` 表示中は画面ローカル操作を優先 |
| 生活技スロット 1 | `;`（`GLFW_KEY_SEMICOLON`） | `FuguCompanionClient.jobSkill1Key` | 既定値維持。転送先を `/life1` へ切替（案） |
| 生活技スロット 2 | `'`（`GLFW_KEY_APOSTROPHE`） | `FuguCompanionClient.jobSkill2Key` | 既定値維持。転送先を `/life2` へ切替（案） |
| 戦闘モード切替 | `G`（`GLFW_KEY_G`） | `CombatKeyBindings.combatModeKey`（B-241 契約） | 変更しない。戦闘＝即時 Combat HUD、生活＝Life HUD |
| 旧経路 | `R` / `H` からの `/js1` `/js2` 転送 | B-236 が旧競合を解消済みの建前 | 旧経路が残る場合は無効化し、新キーとの同時発火を禁止（テストで固定） |

### 2.2 HUD パート
- `CombatHudLayout.HudPart.LIFE_HUD` を追加（既存 10 パートの列挙順・`defaultConfig`・描画順・ヒット順を壊さない）。
- 提案値: key=`lifeHud`、表示名=`生活HUD`、既定 `scale=0.85f` / `opacity=0.92f` / `xRatio=0.01f` / `yRatio=0.99f`。
- `CombatClientSettings`（`config/fugu-companion/combat.properties`）は既存 10 パートを保持したまま、欠落 `LIFE_HUD` のみ既定値補完（旧設定移行）。保存後は 11 パート。
- 旧 `CombatHudOverlay#renderLifeChip`（`[生活] [G] 戦闘へ`）は `fugu:life_hud_s2c` の有効データ保持中は非表示、受信失効・切断・世界移動時は復帰。

### 2.3 画面・戻るボタン・描画
- `FuguLifeScreen` は `442×256`（左ドック `134×256` ＋ `4px` 間隔 ＋ 右トレイ `304×256`）、5 タブ、左上 `← メニュー` 常設。`McUiPalette` / `McGuiChrome` を使用し、`docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` v2 に従う。
- `← メニュー` は `HubClientMod.requestOpenMenuEntry(mc, targetEntryId, beforeSend)` の `beforeSend` コールバック内でのみ現画面クローズ通知を送る（250ms デバウンス、事前 `onClose()` 禁止。B-237 契約準拠）。
- `FLV1` 3D 補助描画は標準 `RenderTypes` のみ（カスタムコアシェーダ・Sodium/Iris 非互換 API 禁止）。ghost モデルの単体判定を実クライアント描画合格とみなさない。
- `/menu`: `HubCatalog` に `life` エントリ（表示名「生活職ハブ」、コマンド `life`、プラグイン `FuguLife`、権限 `fugu.life.use`）を追加。`/kasegi` は `EarningGuideCatalog` に生活職案内を追加。

### 2.4 非干渉（触らない・退行させない）
- B-235 ラウンジ画面/キー、B-240/B-246 料理 UI/3D、B-241 戦闘 HUD・照準・`TARGET_BAR`・戦闘キー。
- `LifeDatabase.java` DDL、`fugu-life` の既存 sandbox プラグイン設定（スコープ A）。
- 凍結 3 文書、本番サーバー、`pins.json`、`distribution/**`、検証スロット、本番プレイヤーデータ。

## 3. ユーザー確認欄（2026-12-16 記入済み）

- [x] P2-02 所有者契約（§2.1〜2.4）を承認する。
- [x] `;` / `'` の転送先を `/life1` `/life2` へ切り替えることを承認する（現状は `/js1` `/js2`）。
- [x] `LIFE_HUD` 既定値（`lifeHud` / `生活HUD` / `0.85` / `0.92` / `0.01` / `0.99`）を承認する。
- [x] `/menu` の `life` エントリを `economy` カテゴリへ追加することを承認する。
- [x] スコープ B（サーバー配線＋実機検証まで一括）を選択する。
- [x] モジュール重複（`ses-b249h-kantalab-mocap-reel` の `fugu-companion-fabric`）の並行所有を承認する。

**承認者**: ユーザー（本会話での選択回答）　**承認日時**: 2026-12-16 12:34 JST 頃

> 備考: スコープ B の選択は P1-11（検証環境排他・検証用サーバー構成）の個別環境承認を包含しない。実機検証着手前に別票で承認を得る。

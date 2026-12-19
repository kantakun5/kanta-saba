# B-281 パトロール B 再確認（P2 コントラスト修正・P3 ガード・04 証跡確認）

- 担当: `ember-patrol`（Read-Only） / 実施: 2026-12-19
- **判定: PASS（P0=0 / P1=0 / P2=0 / P3=1）**
- 対象: `VoiceInputSettingsScreen`/`SoundOptionsScreenMixin` 修正実ソース、04 追加シナリオ、言語・Jukebox 回帰、検証記録 §3・§3-2、Visual QA 最終記録、証跡

## 前回 P2 の解消
- none メッセージ色が `TEXT_PRIMARY` へ変更済み（ファイル内 `TEXT_MUTED` 残存 0）。`#222222` on 凹み井戸 `#8B8B8B` は **4.67:1** で WCAG AA を満たす。契約テストにも none 周辺で `TEXT_PRIMARY` 必須・`TEXT_MUTED` 禁止の回帰チェックを追加（パトロール実行 PASS）。
- **04 実環境スクリーンショット**: `VoiceInputSettingsBotScenario` に fixture 解除後の再列挙画面 `04-voice-input-settings-no-devices.png` 撮影フェーズを追加（PASS 条件に `screenshot04Ok`、metrics に `realDeviceCount`）。証跡 `real-client-run1/`・`real-client-run2/` の 04 は 1084×720・report 記録バイト数と実ファイル一致、両 Run とも `pass=true`・`pressedViaButton=true`・`screenshot04Ok=true`・`realDeviceCount=1`・選択/復元ステップ PASS（Run1 `20261219-135707-slot-3-p31440` / Run2 `20261219-135754-slot-3-p34024`）。
- 最終 Visual QA 記録（8 画像 PASS、P0〜P3=0、04 の `TEXT_PRIMARY` 明瞭化）は検証記録 §3・§3-2 と整合。

## 前回 P3 の解消・回帰確認
- mixin クリックハンドラの `mc2 != null && mc2.gui != null` ガード、`onClose` の `gui != null`、`rowIndexAt` 負 index ガード、サム高 `listH` クランプを確認。通常寸法・実ラン動作に回帰なし（`pressedViaButton=true` 両 Run）。
- 言語ファイル・`FuguCompanionClient` は前回確認から不変。Jukebox 注入不変、`JukeboxLocalizationAndPaletteTest` 回帰 PASS（パトロール実行 BUILD SUCCESSFUL）。
- 全件 502 tests / 0 failures は `fabric-tests-summary.txt`（76 スイート、13:59:07）と整合。

## 残置 P3（文書のみ・非ブロッキング）
- `VoiceInputSettingsBotScenario` の Javadoc に旧「three screenshots」表記が残る（実装・PASS 条件は 4 枚必須）。その他、検証記録・Visual QA 記録の旧記載は更新済み。

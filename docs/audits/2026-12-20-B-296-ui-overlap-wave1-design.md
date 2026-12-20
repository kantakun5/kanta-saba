# B-296 設計メモ — UI 被り改修 Wave 1（Screen 抑止統一 ＋ チャット付随 UI 追従・排他）

現行設計は以下の改訂仕様。後段の受領時原案は根拠と旧案の比較用。

## 監査・パトロール記録（2026-12-20）
- **Dot 監査 R1**: 受付 `68cb0fb8…`（HEAD `9e70e584`）→ 改訂版返却。**Dot 監査 R3**: 受付 `5197da4d…`（HEAD `82f1d532`）→ 全文修正版 6 本（着工・試験・統合・本番は別承認）。
- **パトロール**: 1・2 巡目 → 追補 §12、R3 → [統合記録](2026-12-20-B-296-plan-patrol-4-r3.md)（P0×1/P1×24）→ 追補 §13 → 再パトロール（2 巡目、P0×0/P1×16）→ 追補 §14 → [3 巡目](2026-12-20-B-296-plan-patrol-4-r3-r3.md)（P0×0/P1×13）→ 追補 §15 → 4 巡目（P0×0/P1×11）→ 追補 §16 → [5 巡目](2026-12-20-B-296-plan-patrol-4-r3-r5.md)（A/B/C CONDITIONAL・D GO・P0×0/P1×6）→ 追補 §17 → [6 巡目](2026-12-20-B-296-plan-patrol-4-r3-r6.md)（B/C/D GO・A CONDITIONAL・P0×0/P1×4）→ 追補 §18 → [7 巡目](2026-12-20-B-296-plan-patrol-4-r3-r7.md)（B/C/D GO・A CONDITIONAL・P0×0/P1×1）→ 追補 §19 → [8 巡目](2026-12-20-B-296-plan-patrol-4-r3-r8.md)（**4 班 GO・P0/P1=0**）→ Dot 再監査。
- **基準 main**: 起草時 `1aecd8f1` / 追補 3.1 反映時 `13a2f10f` / 追補 3.2 反映時 `cd297c13` / 追補 3.3 反映時 `88c54324` / 追補 3.4 反映時 `b2413f36` / 追補 3.5 反映時 `6ff46e7c` / 追補 3.6 反映時 `a332ece3`。

## B-296 改訂仕様・着工ゲート（Wave 1の正本）

02:50 JST の本人決定：音声操作は専用画面に分離する。この節は旧稿の音声パネル追従・同一チャット画面での音声／絵文字排他・旧検証手順の記述に優先する。A/Cだけを扱い、B-297のHUD同士の自動回避とB-298のサーバー側仲裁は実装しない。

### 専用画面と入力の所有者
- チャットの「声」を専用画面の入口とし、クリックしただけでは録音や送信を始めない。専用画面で録音開始を明示操作し、録音、停止、試聴、送信、破棄は専用画面が所有する。元のチャットには音声パネルを重ねない。音声画面で絵文字候補・バニラのチャット候補は表示も操作もしない。遷移要求が受理されたクリックは一度だけ消費。
- 遷移前に主入力の本文、カーソル、選択、可視位置を現在の画面世代に結び付けて記録する。元のチャットでピッカーの検索欄・候補選択・フォーカスを終了させる。正常に戻るときだけ同じ接続の元のチャットへ主入力を復元し、候補を現在の本文から再計算。既存のチャット終了時処理を遷移に流用して音声の新セッションを破棄しない。world変更、切断、別画面、古い非同期完了では旧の画面／操作を復活させない。
- 「声」は専用画面へ移るだけで録音・送信しない。録音中に戻ると停止して同じ画面の未送信プレビューへ。確実に未送信のデータを持って退出する場合は明示の破棄確認。送信結果不明は破棄・再送せず、同一操作を保留して閉じる。非同期完了は画面・接続・操作世代と安全寸法を再照合し、無効な録音ハンドルは停止・解放。切断・強制終了では旧完了を無効化し、サイズ変更や閉鎖で自動送信・自動破棄しない（接続終了時のローカル保持終了は遠隔削除と別）。
- 専用画面の表示、ヒット領域、キーボードのフォーカスは同じ実効矩形に従う。狭い場合は操作群を縦配置・スクロール可能にし、フォーカス先を可視化する。サポートする最小論理寸法は実測で着工時に確認し、必要操作を安全に提供できない寸法では新しい録音を開始しない。既に録音中に範囲外になった場合は録音だけを安全に止め、未送信プレビューを維持して復帰時に操作を戻す。自動送信・自動破棄なし。
- チャットの絵文字は元入力の上端に追従し、正の高さでも検索欄や候補が実効領域に収まらなければ表示・当たり判定とも無効とし、表示可能な行だけ操作できる。描画、最前面、キー・スクロール・マウスの所有権を同じ状態から判定し、不可視候補はEnter/Tabを消費しない。バニラ候補が有効な時はバニラを優先し、Fugu候補を表示・操作しない。候補のY調整はチャットのみ、別画面や既存キーを変えない。追従の未対応ケースは既知残置とし非重複の合格に含めない。固定下端40は契約上の固定帯であり、追加HUDも含む実占有とは区別する。

### HUDの非表示と状態更新を分離
- Screen／F1／cut-in／既存外部抑止はlive HUDの描画に適用。cut-in主体、編集画面のプレビュー、バニラHUDの制御は既存の例外と責務を保持。復帰は他の抑止理由がなくなったときだけ。
- 残高表示の期限・待ち行列上限・ナビ到着の一度だけの処理・戦闘の準備完了遷移は描画の早期returnに巻き込まない。既存のF1/地図/エディター条件は別に保持。画面復帰で古い増減や音を再トリガーしない。

### 証拠と承認境界
- 根拠は ChatScreenMixin:85–152,178–193、ChatEmojiUi:118–163,572–598、ChatVoiceUi:107–138,207–219,245–268,447–465、ChatMultilineText:245–273、MapNavHudOverlay:112–120,145–172,181–207、CombatHudOverlay:428–444,472–486、MoneyHudOverlay:39–45、CompanionHudState:119–122、BalanceDeltaAnimator:38–65,84–98。
- 同一候補SHA・設定・論理寸法／スケールを記録し、HUDごとの表示→開画面中非表示→閉じて復帰の対、F1、cut-in主体、外部抑止と編集プレビューを検証。長時間開閉でナビ到着一回・残高期限・ready通知の非再生を確認。音声は長文下書き・選択復帰、開始待ち中の閉じる／サイズ変更、古い完了、停止・試聴・送信・破棄、二重操作、Enter/Tab/Esc・スクロールを実効座標と実入力で検証する。最小付近、542×360最大行（旧案では操作域ゼロ）、640×360を含む。描画・キー・マウスのいずれかが不一致なら失敗。
- 確認は既存のGateway搬送型ChatVoiceUiBotScenarioをそのまま使わず、外部搬送なしのローカル模擬で新座標・状態を観測。送信は模擬の意思イベントまで。実マイク、実投稿・Discord/API、実サーバー検証（本番サーバーを指す）は別承認。未実施・証拠不足を合格・CLOSED・統合としない。
- 04:21再提出 5197da4d（HEAD 82f1d5324e340af7c4b6f7d3c17e1e281e082315）の静的文書監査版。本人の専用音声画面の選択を反映。他の数値・運用記載は提出側の設計案で、実測や別承認を代替しない。今回の文書返却は着工、コード変更、試験・検証スロット起動、実マイク・実送信、外部接続、統合・本番、CLOSEDの承認ではない。 旧受付9e70e584と分析・パトロール各時点は履歴。本受付は旧コード観測や過去の判定を実装・検証済みと扱わない。【§15.4/§16.4 で上書き: G1 は着工〜実装・ローカル検証・Visual QA、G5（main 統合）/G6（本番等）は別承認】

### 指揮官追補（実装契約・2026-12-20）
- 提出側4班の指摘と専用音声画面の選択を扱う [実装契約追補](2026-12-20-B-296-implementation-contract-addendum.md)。状態表、復帰と結果照合、レーンは今回修正した追補と合わせて読む。
- 専用音声画面への分離は本人の選択。細部・寸法・2 Runは提出側の設計・受入案。【§15.4/§16.4 で上書き】再監査 GO 後のローカル検証スロット（slot-2/3）・実クライアント検証は G1 承認範囲に含まれる。
- **旧稿の有効/無効は追補 §9 に従う。旧稿の音声パネル追従・同一画面排他・CommandSuggestions Y 追従必須・`hudTop=sh-40` 解釈は無効**。
- **追補 3（R3 パトロール反映）**: 同ファイル **§13**（§1〜§12 に優先）。ユーザー確定: 本番の送信成功判定＝**B-261 の厳密チャット行照合を権威扱い**／旧 chat-voice-ui は**休眠資産として残置**／**再監査 GO 後に実装＋ローカル検証（slot-2/3）まで承認済み**。状態機械・CloseReason・復帰トークン・2 軸絵文字解決・プローブ・証跡の確定は §13 を正とする。
- **追補 3.1（R3 再パトロール反映）**: 同ファイル **§14**（§1〜§13 に優先）。送信結果判定の再定義（NOT_SENT＝publish 未投入確定／UNKNOWN＝publish 投入後・成否不定）、`resolve` 信号 set/clear、CloseReason 状態×理由マトリクス、絵文字 no-fit=close／バニラ競合=suppress、承認ゲート（G1 に L1〜L6＋ローカル検証）、run ID（env）、境界寸法（guiScale 1）を正とする。
- **追補 3.2（3 巡目パトロール反映）**: 同ファイル **§15**（§1〜§14 に優先）。`sending` は送信受理で true、publish 三値（`PublishOutcome`）、本番 query は SENT/UNKNOWN のみ（NOT_SENT は fake 専用）、拒否行は 5 秒満了で SEND_UNKNOWN＋watch 継続、`EmojiResolution.vanillaKeyPriority` 真理表、rect 不能時は全軸 `VANILLA_SUPPRESSED`、`terminateExternal` 優先順位と差分適用、承認ゲート G1＝承認範囲（G2〜G4 包含）、実ロード元は対象モジュール別取得を正とする。
- **追補 3.3（4 巡目パトロール反映）**: 同ファイル **§16**（§1〜§15 に優先）。絵文字真理表確定（NO_FIT ＞ VANILLA_SUPPRESSED）、render 純 resolve、watch 60 秒停止＋held 欄、upload watchdog、worker 蓄積規則、CloseReason 作用集合の和集合差分、実ロード元の一致必須、G4 予約、活性化 10 本は目標。
- **追補 3.4（5 巡目パトロール反映）**: 同ファイル **§17**（§1〜§16 に優先）。絵文字ボタンは解決前 toggle（`vanillaKeyPriority=false` なら開く、true なら開かず false、NO_FIT は開かない）、refocus 述語確定、opGen は受理時新規採番＋`(gateway, grant)` 受理時固定、コールバック世代二層化、held 書込み順序、retention 定義、作用集合に (j) 操作世代無効化、(g) は SEND_UNKNOWN に適用せず、(i) は現在画面が当該専用画面のときのみ、承認境界注記・追補旧記述の撤回注記。
- **追補 3.5（6 巡目パトロール反映）**: 同ファイル **§18**（§1〜§17 に優先）。状態×heldWritten フェーズ表、`(j)` 対象世代と二層目 settle、retention/manual query 分離、anchor 捕捉例外の held 書込み、publish 順序、clearHeld 対応表、基準 main `b2413f36`。
- **追補 3.6（7 巡目パトロール反映）**: 同ファイル **§19**（§1〜§18 に優先）。同期 settle の `heldUnknown` 設定、フェーズ表の差分位置づけ、settle/owner 解除の区別、`(h)` 停止フラグ永続、§8 ボタン検証追加、監査記録ファイル新設。

## 受領時の原案／分析（参照用、旧方針は非適用）

> 【無効・参照のみ】以下の旧稿（§1〜§8）は参照用。実装には改訂仕様と指揮官追補（§13・§14）のみを使う。旧 §4.3・§4.4・§5 は無効。

- 作成: 2026-12-20
- バッチ: B-296
- 状態: 計画（最終監査官の検査待ち）
- 基準: `main` `a6b52bdc`
- 関連計画書: [B-296 計画書](../batches/B-296-UI-OVERLAP-WAVE1-SCREEN-GATE-AND-CHAT-UI.md)
- 分析レポート: [2026-12-20-ui-overlap-analysis.md](2026-12-20-ui-overlap-analysis.md)

---

## 1. 系統 A の現状（コード根拠）

- 描画順: `GameRenderer.extract` → `Gui.extractRenderState` で HUD を先に extract → その後 `Screen.extractRenderStateWithTooltipAndSubtitles`。Screen の暗幕 `McGuiChrome.drawScreenBackdrop` は 56〜66% の半透明（`McUiPalette.SCREEN_DIM_TOP/BOTTOM`）。
- よって「HUD が Screen の上に被る」のではなく、**Screen 開放中も live HUD が描画され続け、暗幕越しに透ける**。
- 現行の描画条件のばらつき:

| オーバーレイ | 現行ガード | 問題 |
|---|---|---|
| `MoneyHudOverlay` | cut-in のみ | 全 Screen・F1 で止まらない |
| `SlotOddsHudOverlay` | cut-in、`screen != null` | F1 で止まらない |
| `CombatHudOverlay` | cut-in、`hud.isHidden()`、`screen instanceof CombatHudLayoutScreen` のみ。reticle は `screen == null`、非戦闘チップは ChatScreen のみ除外 | Chat/インベントリ/専用 Screen/TabOverlay で残る |
| `LifeHudOverlay` | `hud.isHidden()`、`CombatHudLayoutScreen` のみ。cut-in 未対応 | Screen で残る |
| `RaidHudOverlay` | cut-in、`externalEditorSuppressed`、`hud.isHidden()`、`CombatHudLayoutScreen` のみ | Screen で残る |
| `AshvaldBossHudOverlay` | cut-in、`hud.isHidden()` | Screen 判定なし |
| `MarketNewsToastOverlay` | cut-in、`hud.isHidden()` | Screen 判定なし |
| `OnboardingMiniHudOverlay` / `FirstActionToastOverlay` | `OnboardingRenderGuards`（hudHidden/screen/cut-in/raid/boss/market） | 既に screen 対応済み（共通化のみ） |
| `PetStatusHudOverlay` | cut-in、`externalEditorSuppressed`、`hud.isHidden()`、`screen != null` | 既に対応済み（共通化のみ） |
| `PetPettingHudOverlay` | `screen != null` のみ | F1・cut-in 未対応 |
| `CombatStudioOverlay` | `hud.isHidden()`、cut-in は `!hasOpenScreen` 条件 | Screen でも cut-in/badge を描画 |
| `JukeboxNowPlayingHud` | cut-in、`hud.isHidden()`、`JukeboxSettingsScreen`/`CombatHudLayoutScreen` のみ | 他 Screen で残る |
| `MinimapHudOverlay` / `MapNavHudOverlay` | cut-in、`externalEditorSuppressed`、`hud.isHidden()`、`CombatHudLayoutScreen`/`FuguMapScreen` のみ | 他 Screen で残る |

## 2. 共通ゲート `FuguHudGate` の仕様

置き場: `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguHudGate.java`（新規）。

```java
public final class FuguHudGate {
    private FuguHudGate() {}

    /** Pure decision; unit-testable without Minecraft. */
    public static boolean allowLiveHud(
            boolean screenOpen, boolean hudHidden, boolean cutinHiding, boolean externalSuppressed) {
        return !screenOpen && !hudHidden && !cutinHiding && !externalSuppressed;
    }

    /** Null-safe client wrapper. */
    public static boolean allowLiveHud(Minecraft client, boolean cutinHiding, boolean externalSuppressed) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return false;
        }
        return allowLiveHud(client.gui.screen() != null, client.gui.hud.isHidden(), cutinHiding, externalSuppressed);
    }
}
```

- 各オーバーレイは `extractRenderState` の先頭で `client` を取得し、`FuguHudGate.allowLiveHud(client, ...)` が false なら return する。
- `cutinHiding` には `CombatStudioOverlay.isCutinHidingOtherHud()` を渡す（`LifeHudOverlay` / `PetPettingHudOverlay` も追加）。
- `externalSuppressed` は `MinimapHudOverlay` / `MapNavHudOverlay` / `RaidHudOverlay` / `PetStatusHudOverlay` の既存フラグを渡す。
- `CombatStudioOverlay` 自身は `FuguHudGate.allowLiveHud(client, false, false)`（screen / F1 のみ）で判定し、cut-in 中も自身の描画は続ける。
- `OnboardingRenderGuards` は既存の `isHudHidden` / `isScreenOpen` を `FuguHudGate` ベースに整理（レイド/ボス/市場トーストの追加条件は維持）。
- `CombatHudOverlay` の非戦闘チップ（`ChatScreen` 除外）・レティクル（`screen == null`）は共通ゲートで包含されるため、個別の screen 分岐を整理する。
- 既存の `setExternalEditorSuppressed` API は呼び出し（`CombatHudLayoutScreen`）を含め維持する。
- **副作用の確認**: `MoneyHudOverlay` は `hud.tick()` を描画時に呼んでいる。Screen 中は `tick()` も止まるが、cut-in 時も従来止まっているため挙動は一貫する（実装時に確認）。

### 2.1 適用マトリクス

| オーバーレイ | 共通ゲート | 備考 |
|---|---|---|
| MoneyHudOverlay | ○ | F1 新規対応 |
| SlotOddsHudOverlay | ○ | F1 新規対応 |
| CombatHudOverlay | ○ | 個別 screen 分岐整理 |
| LifeHudOverlay | ○ | cut-in 新規対応 |
| RaidHudOverlay | ○ | externalEditorSuppressed 引数維持 |
| AshvaldBossHudOverlay | ○ | |
| MarketNewsToastOverlay | ○ | |
| OnboardingMiniHudOverlay | ○（OnboardingRenderGuards 経由） | raid/boss/market 条件維持 |
| FirstActionToastOverlay | ○（同上） | |
| PetStatusHudOverlay | ○ | |
| PetPettingHudOverlay | ○ | F1・cut-in 新規対応 |
| CombatStudioOverlay | △（screen/F1 のみ） | cut-in 主体のため自身は停止しない |
| JukeboxNowPlayingHud | ○ | 個別画面除外を整理 |
| MinimapHudOverlay | ○ | externalEditorSuppressed 引数維持 |
| MapNavHudOverlay | ○ | externalEditorSuppressed 引数維持 |

Screen 自前描画（対象外・不変）: `CombatHudLayoutScreen` のプレビュー、`InventoryEnchantOverlay` / `InventoryRuneBuffOverlay` / `InventoryCombatTabOverlay` / `WorkbenchOverlay`（`ScreenEvents`）、`TabOverlayScreen` の本体描画、`ChatEmojiUi` / `ChatVoiceUi` のボタン・パネル。

## 3. 系統 C の現状（コード根拠）

- 入力欄: `ChatInputEnhancements.syncLayout` が `ChatMultilineText.widgetY(...)` で `EditBox` の Y/高さを更新（`ChatMultilineText.java:246-285`）。`widgetY = (sh-12) - (rows-1)*lineHeight`。背景上端 = `widgetY - 2`。
- 付随パネル（現行、すべて単一行入力の下端固定）:
  - 絵文字ピッカー: `EmojiPickerLayout.pickerLayout` → `x≈sw-168`, `h=min(190,max(118,sh-20))`, `y=max(4, sh-16-h)`。
  - オートコンプリート: `autocompleteLayout` → `x=4`, `h=rows*16+6`, `y=max(4, sh-16-h)`。
  - 録音/プレビュー: `VoiceUiLayout.panelRect` → `inputY=max(2,sh-14)`, `y=inputY-h-4`（`sh-52..sh-18` / `sh-64..sh-18`）、`w=min(196, sw-8)`、ピッカー開時は幅キャップ。
  - 絵文字/声ボタン: 下端固定（`y=max(2, sh-14)`、22×12）。
- 描画順・クリック順: バニラ候補 → Fugu オートコンプリート/ピッカー → 声パネル（`ChatScreenMixin.java:137-152, 178-193`）。
- バニラ履歴下端 `sh-40`、バニラ下部 HUD 帯（ハート/XP/ホットバー）は概ね `sh-40..sh`。
- バニラ `CommandSuggestions`: `anchorToBottom=true`。`SuggestionsList` は private 内部クラスで `private final Rect2i rect` を持ち、`showSuggestions` で `y = screen.height - 12` を基準に生成される（`javap` 確認済み）。

## 4. `ChatOverlayAnchor` とレイアウト拡張

### 4.1 純ロジック（新規、`fugu-companion-client` の `dev.fugu.companion.client.emoji` パッケージ）

```java
public final class ChatOverlayAnchor {
    public static final int VANILLA_HUD_BAND = 40; // 履歴下端・下部 HUD 帯上端
    public static final int INPUT_GAP = 2;         // 入力欄背景上端(widgetY-2)に接する
    public static final int TOP_MARGIN = 4;

    public static int anchorBottom(int inputTopY, int screenHeight) {
        int hudTop = Math.max(0, screenHeight - VANILLA_HUD_BAND);
        return Math.min(inputTopY - INPUT_GAP, hudTop);
    }

    public static int panelTop(int panelHeight, int inputTopY, int screenHeight) {
        return Math.max(TOP_MARGIN, anchorBottom(inputTopY, screenHeight) - Math.max(0, panelHeight));
    }
}
```

### 4.2 座標の例（論理 542×360 と 640×360）

`inputTopY` は `EditBox.getY()`（1 行: `sh-12`、2 行: `sh-21`、3 行: `sh-30`、4 行: `sh-39`、5 行: `sh-48`）。

| 行数 | inputTopY | anchorBottom = min(inputTop-2, sh-40) | 録音パネル top (h=34) | プレビュー top (h=46) | ピッカー top (h=190) |
|---|---|---|---|---|---|
| 1 行 | 348 | 320 | 286 | 274 | 130 |
| 2 行 | 339 | 320 | 286 | 274 | 130 |
| 3 行 | 330 | 320 | 286 | 274 | 130 |
| 4 行 | 321 | 319 | 285 | 273 | 129 |
| 5 行 | 312 | 310 | 276 | 264 | 120 |

- 1〜3 行は下端 `sh-40` に固定され、バニラ下部 HUD 帯（ハート/XP/ホットバー）と非重複。
- 4 行以上は入力欄上端に追従し、入力欄背景とも非重複。
- 上端は `max(4, ...)` でクランプ。パネルの高さは利用可能域 `anchorBottom - 4` に収まる範囲で縮小（低解像度対応）。

### 4.3【無効・参照のみ】既存シグネチャとの互換（旧稿・§12.6/§13）

- 既存 `EmojiPickerLayout.pickerLayout(sw, sh)` / `autocompleteLayout(...)` / `VoiceUiLayout.geometry(...)` / `panelRect(...)` は現行計算・現行テストのまま残す。
- 新規オーバーロード（例）:
  - `EmojiPickerLayout.pickerLayoutAnchored(int screenWidth, int screenHeight, int inputTopY)`
  - `EmojiPickerLayout.autocompleteLayoutAnchored(int screenWidth, int screenHeight, int matchCount, int inputTopY)`
  - `VoiceUiLayout.panelRect(int screenWidth, int screenHeight, boolean preview, boolean emojiPickerOpen, int inputTopY)`
  - 内部で `ChatOverlayAnchor` を使用。既存メソッドは新オーバーロードに委譲せず現行式を維持する（既存テスト互換のため）。
- 配線（1C）は `ChatScreen` の入力欄 `EditBox` から `getY()` を取得して新オーバーロードへ渡す。`ChatEmojiUi` は `searchBox` 等の他 EditBox をアンカーに使わないこと（必ずチャット入力欄）。

### 4.4【無効・参照のみ】排他仕様（声パネル優先・旧稿）

状態:
- `voicePanelActive = ChatVoiceUi.isPanelActive()`（録音中またはプレビュー表示中、実装 1C で既存状態から判定メソッドを追加/利用）。
- `pickerOpen = ChatEmojiUi.isPickerOpen()`（既存状態）。

ルール:
1. `voicePanelActive == true` の間、`ChatEmojiUi` はピッカーを開かない（絵文字ボタン押下で開かない）・絵文字オートコンプリートを描画しない・クリック判定を行わない。
2. ピッカー表示中に声ボタンが押されたら、ピッカーを閉じてから録音を開始する（既存の声ボタン処理の前段でピッカーを閉じる）。
3. 録音/プレビューの停止・送信・破棄ボタンの操作は常に維持する。
4. 既存の「ピッカー開時の声パネル幅キャップ」は新配線では実質不要になるが、既存 `VoiceUiLayout` の旧オーバーロード互換として残す。

## 5.【無効・参照のみ】バニラ `CommandSuggestions` Y 追従（旧稿・§12.6/§13 で無効）

- `CommandSuggestions` のフィールド: `input`（EditBox）、`screen`、`suggestions`（`SuggestionsList`）。`SuggestionsList` は `private final Rect2i rect` を持ち、`showSuggestions` 内で `new SuggestionsList(x, y, width, list, ...)` を生成する（`y = screen.height - 12` 基準）。
- 方針: 新規 `CommandSuggestionsMixin`（`@Mixin(CommandSuggestions.class)`）で `showSuggestions` の `SuggestionsList` 生成時の Y 引数を `ChatOverlayAnchor` 基準（`anchorBottom(input.getY(), screen.height) - listHeight` 等）へ変更する。`@Shadow` で `input`/`screen` を参照。X 座標（複数行時の `getScreenX` ずれ）は本バッチの対象外（既知残置）。
- Phase 1 で `javap -p -c` により `showSuggestions` の生成箇所と引数順を確認し、`@ModifyArg` / `@ModifyVariable` 等の具体的な Mixin 方法を設計メモへ追記する。
- 実装が困難（final フィールド・複数生成箇所・バニラ内部クラス依存等）と判断した場合は、無理に実装せず理由と代替（Fugu 側オートコンプリートの非重複を優先し、バニラ候補は既知残置）を `docs/audits/2026-12-20-B-296-implementation-notes.md` に記録する。

## 6. テスト計画

| テスト | 内容 |
|---|---|
| `FuguHudGateTest`（新規） | `allowLiveHud(boolean×4)` の全 16 パターン真理値表。null セーフのラッパ（可能な範囲） |
| `ChatOverlayAnchorTest`（新規） | 1〜最大行の anchorBottom/panelTop、542×360・640×360・427×240、上端クランプ、負値・0 寸法 |
| `EmojiPickerLayoutTest`（追加） | anchored 版ピッカー/オートコンプリートが `sh-40` 帯と非重複、入力欄追従、既存テスト不変 |
| `VoiceUiLayoutTest`（追加） | anchored 版 `panelRect` が 542×360 でホットバー帯（y < sh-40）に収まる、複数行追従、狭幅クランプ、既存テスト不変 |
| 既存 Chat テスト | `ChatMultilineTextTest`、`ChatInputUi` 関連、その他全件 PASS 維持 |
| `compileClientBotJava` | PASS（bot 側コンパイル回帰） |

## 7. 後続 Wave のロードマップ（別バッチ・順次計画）

### Wave 2 = `B-297`（系統 B: HUD 同士の自動回避・既定位置整理）
- **方針（ユーザー確定）**: 自動で避ける。
- 概要:
  - 上部中央スロットの共有レイアウト: `TARGET_BAR` / `RAID_BANNER` / `Ashvald` ボスHUD / `MAP_NAV_HUD` / バニラ BossBar（本数動的）の占有を積み上げ・退避ルールで非重複化。
  - 右上スロット: `MINIMAP_HUD` / `DUMMY_PANEL` / 市場トースト / 性能行 / `RAID_HUD` の動的退避（レイド時はミニマップ退避 or 右パネル下げ等）。
  - 既定位置の見直し（HudPart 既定値の変更はユーザー確認が必要なため計画時に確認）。汎用衝突ソルバの `fugu-companion-client` 純ロジック化＋単体テスト（矩形交差・優先度・退避候補）。
  - HUD エディタ: 部品同士の重なり警告・スナップ、レイドプレビューでミニマップ等を隠さず実際の重なりが見える切替。HEUI06/07/08・HUD13（増減行分離）対応。
  - 通常 TAB と上端 HUD、Onboarding 予約高の実寸一致、Jukebox 障害物追加（ミニマップ・PET_HUD・TARGET_BAR・MAP_NAV・かかし）。
- 想定対象: `fugu-companion-client`, `fugu-companion-fabric`, `docs`。

### Wave 3 = `B-298`（系統 D: サーバー側表示の仲裁）
- 概要:
  - BossBar 調停（優先度付きスロット／Companion 向け集約）。Fishing 大会・Auction の全オンライン無条件表示の条件見直し（レイド/ハント/ガチャ開封中/別ワールド）。JobSkill Explorer のハント解除漏れ。
  - 非 Ashvald ハントの `TARGET_BAR` とバニラ BossBar の二重 HP 解消（Companion チャネル購読者へのハントバー抑止 or TARGET_BAR 側抑止。仕様確認要）。
  - Title キュー/優先度（ガチャ開封・受取・カスケード・ハント警告・カジノ）。`tryGrantFreeSpin` デッドコード整理。
  - ガチャのチャット操作行を画像スペーサー等で流されにくくする（固定 UI or チャット外ボタン。仕様確認要）。
  - `WelcomeGuideScreen` 割り込み防止（ガチャ開封中・BossBar 表示中）。
  - ActionBar 仲裁迂回 2 箇所（`DurabilityAlertFeature` / `AlchemyCauldronManager`）の `ActionBarOutbox` 移行。
  - `HealthNametagService` のボス/レイド/ハント名保護。
- 想定対象: `fugu-gacha`, `fugu-auction`, `fugu-fishing`, `fugu-raid`, `fugu-rpg`, `fugu-core-api`, `fugu-core-plugin`, `fugu-player-ux`, `fugu-companion-fabric`, `fugu-qol`, `fugu-potions`, `docs` 等（複数モジュール横断）。ユーザー仕様確認が必要な項目が多いため、B-296 完了後に質問ツールで確認してから計画書を作る。

## 8. 未確認・リスク

- 実機スクリーンショットでの現状再現確認は未実施（座標は式からの計算値）。
- `ChatOverlayAnchor` の `sh-40` 境界は、GUI スケールや解像度、バニラのレイアウト変更で数 px 変動し得る。実クライアント検証で 542×360・640×360 等を撮影して確認する。
- `HudElementRegistry` の描画順・バニラ TAB/Toast との前後関係は未実機確認（Wave 2 で扱う）。
- `CommandSuggestions` Mixin はバニラ内部クラス依存のため、Minecraft 26.2 の実バイトコードで実装可否を確認する。
- 他レーン（B-277 / B-287）と `fugu-companion-fabric` / `fugu-companion-client` のモジュールが重なる。ファイル単位の重複を Phase 1 で確認し、競合時は調整する。

## 06:44受付のDot静的監査補記（a3ba1464・着工保留）

この補記は当該文書一式の §1〜§19 および提出側のパトロール記録のうち、次の論点に限り優先する。専用音声画面の本人選択は維持する。原本は保存し、静的監査のみ。実装・試験・外部接続・本番・統合・CLOSEDを承認しない。

1. **投稿の確認と出所（P1）**: assetId完全一致は候補の特定に使うが、それだけで正当な送信完了とは扱わない。現行ChatVoiceUi.java:862–901は履歴から本文とクリックコマンドを抽出し、VoiceMessages.java:69,96–105は本文・コマンド・assetIdだけを照合。現在の送信操作・接続・worldに対応し、サーバーが当該投稿を確定した信頼できる結果だと区別できる根拠がない場合はUNKNOWNのまま、再送や保留データの削除を開けない。旧・一般・相反・出所不明の行は確定に使わない。新たな外部問い合わせや実投稿は本監査で行わない。追補261,447,535に優先。
2. **送信呼出し前の失敗**: アンカー取得に失敗して送信呼出しを一度も行っていないと確実な場合は未送信（NOT_INJECTED_CERTAIN→SEND_FAILED）。録音プレビューを保持し、新規のheld/pending/watchを作らない。実際に呼んだ後の例外で結果が不明な場合のみINJECTION_UNKNOWN、再送なし。fake受入は「未呼出しで保持・監視なし」と「呼出し後の不明で再送なし」を別々に確認する。追補638,682に優先。
3. **権限・検証（P1）**: 文書内のG1承認済み記載や静的判定を着工・実行の許可にしない。別に確認できる本人承認記録と対象・環境・範囲が一致した場合だけ、その範囲をG1で行える。G5 main統合とG6本番・外部等は個別承認が必要。未確認なら何も始めない。完成候補は起動前に独立してHEAD・候補出力とSHAを固定し、実ロードSHAを照合。実ロードから同一値を候補に採ったものは診断のみで2 RunのG4合格に数えない。必須HUD代表の実観測ゼロや対象一覧欠落も証跡不足。ゲート計数のみを実描画とみなさない。追補312,316,414–415,488,493,559–561,603、計画監査記録37に優先。
4. **絵文字の読替え**: 可視性取得不能時は、開いた枠だけを維持し候補は描画・消費しない。閉時は無描画・開かずバニラへ。開時の明示閉鎖だけを例外とし、NO_FIT優先と現行復帰規則を維持。閉時に通常条件を満たした場合は開ける。旧表の存在しない行への参照を規範にしない。追補511,523,579を補正し576,649の挙動を維持。

提出者の過去の4班GOは当時の再提出判断で、今回候補の実画面・実送信・本番の検証実績ではない。出所の確認手段は未立証であり、OpenCodeへの通常返却は保留。

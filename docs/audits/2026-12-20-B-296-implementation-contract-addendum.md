# B-296 指揮官追補（実装契約）— 改訂仕様の未定義事項・パトロール指摘の確定（2026-12-20）

- 作成: 2026-12-20（指揮官セッション）
- 位置づけ: Dot 監査改訂版（受付 `68cb0fb8…`）の各文書冒頭「B-296 改訂仕様・着工ゲート（Wave 1 の正本）」を補完する**実装契約**。改訂仕様と本追補が優先し、後段の旧稿は §9 の有効/無効に従う。
- パトロール記録: [2026-12-20-B-296-plan-patrol-4.md](2026-12-20-B-296-plan-patrol-4.md)（A: NO-GO / B: CONDITIONAL GO / C: CONDITIONAL / D: CONDITIONAL の P0×4・P1×22 を反映）
- 対象モジュール: `fugu-companion-client`, `fugu-companion-fabric`, `distribution`, `docs`（A/C のみ。B-297/B-298 は実装しない）

---

## 1. ユーザー確定仕様（2026-12-20 質問ツール回答）

| 論点 | 確定内容 |
|---|---|
| 専用音声画面の見た目 | **最小構成**（状態表示と操作ボタンだけの簡素な画面。既存の石調トーン `McGuiChrome`/`McUiPalette` に合わせるが、2 ペイン装飾・カード・イラストは載せない） |
| 送信成功後 | **元のチャットへ復帰**（音声画面を閉じ、遷移前の下書きを復元、音声データ消去） |
| 送信不明時 | **再確認 → 保留して閉じる可**（「状態を再確認」で 送信済み→復帰／未送信→再送可／依然不明→未送信の可能性を表示したまま二段確認で「保留して閉じる」。自動再送・破棄なし） |
| サポート最小論理寸法 | **320×240 下限・縦積み**（縦配置＋スクロール＋フォーカス可視化で操作可。それ未満は新規録音開始不可、戻る・破棄確認・保留クローズ等の出口は常に可） |
| 検証単位・実サーバー定義 | **寸法巡回 1 Run × 2 連続 PASS**（最小付近・542×360・640×360 を 1 Run 内で巡回）。**検証スロット（slot-2/slot-3）は通常の実装検証として可**。本番/外部公開サーバー・実マイク・実投稿・Discord/API・実 MediaGateway 送信は別承認 |

---

## 2. 音声専用画面の状態機械（PA-01/02/03/05/06・PB-05/09）

### 2.1 正規状態（`VoiceMessageScreenModel.State`）
| 状態 | 表示 | 許可操作 | 戻る/Esc |
|---|---|---|---|
| `IDLE`（待機） | 「録音を押して開始」・経過 0:00 | 録音開始（寸法 320×240 以上かつ保留中セッションなしの時のみ有効） | 元チャットへ復帰（下書き復元） |
| `STARTING`（録音開始待ち） | 「準備中…」 | 取消（操作世代を進めハンドル解放） | 取消と同義（IDLE へ） |
| `RECORDING`（録音中） | 録音中 m:ss・波形/経過 | 停止／戻る（停止して同じ画面で ENCODING→PREVIEW） | 停止して PREVIEW へ（未送信データ保持） |
| `ENCODING`（変換中） | 「変換中…」 | なし（完了待ち） | 不可（完了後に状態遷移） |
| `PREVIEW`（未送信プレビュー） | 波形/長さ | 試聴／再録音（旧未送信を明示破棄して STARTING）／音声を送信／破棄 | 破棄確認 `DISCARD_CONFIRM` へ |
| `PREVIEW_PLAYING`（試聴中） | 「試聴中」 | 試聴停止／送信／破棄 | 試聴停止→`DISCARD_CONFIRM` |
| `SENDING`（送信中） | 「送信中…」 | なし（二重送信・破棄・閉じる禁止） | **拒否（画面内に留まる）** |
| `SEND_FAILED`（明示失敗） | 「送信に失敗しました（未送信）」 | 再送／破棄 | 破棄確認 `DISCARD_CONFIRM` |
| `SEND_UNKNOWN`（結果不明） | 「送信結果を確認できません（未送信の可能性）」 | 状態を再確認／保留して閉じる（二段確認） | 保留して閉じるの二段確認に合流（破棄不可） |
| `SEND_RECHECKING`（再確認中） | 「状態を確認中…」 | なし（再確認の二重押し無効） | 拒否 |
| `DISCARD_CONFIRM`（破棄確認） | 「未送信の音声を破棄しますか？」 | 破棄する→画面を閉じて元チャットへ／やめる→元状態へ | やめる（元状態へ） |
| `HOLD_CONFIRM`（保留クローズ確認） | 「未送信の可能性がある音声を保留して閉じますか？」 | 保留して閉じる→元チャットへ／やめる→`SEND_UNKNOWN` へ | やめる（`SEND_UNKNOWN` へ） |

- **補助フラグ** `layoutInsufficient`（論理寸法が 320×240 未満）。状態ではなく、許可操作・表示を絞る。
- **保留セッション**: `HOLD_CONFIRM` で「保留して閉じる」を選んだ場合、音声セッションは破棄も送信もせずクライアントメモリに `SEND_UNKNOWN` のまま保持し、次に「声」ボタンを押したとき `SEND_UNKNOWN` で画面を開く（自動再送・破棄なし）。切断/強制終了時は保留も破棄（メモリのみ）。

### 2.2 主要遷移
| 現在 | 事象 | 次状態 | 動作 |
|---|---|---|---|
| チャット | 「声」クリック（受理時のみ一度だけ消費） | `IDLE`（保留中なら `SEND_UNKNOWN`） | 遷移前スナップショット保存。ピッカー検索欄・選択・フォーカス終了。録音は開始しない。遷移 one-shot フラグを立て「入る」 |
| `IDLE` | 録音開始 | `STARTING` | 寸法 320×240 以上のみ。操作世代を進め worker で録音開始 |
| `STARTING` | 非同期開始完了（画面・接続・操作世代・安全寸法を再裁定） | 有効→`RECORDING`／無効→`IDLE` | 無効時は得られたハンドルを停止・解放（`discardUpTo`）。録音状態へ進めない |
| `RECORDING` | 停止 | `ENCODING` | 停止。有効性（録音フレーム > 0 かつ Ogg 生成成功）を満たせば `PREVIEW`、満たさなければ `IDLE`＋画面内に「録音されていません」 |
| `ENCODING` | エンコード失敗 | `IDLE` | 画面内に「録音を変換できませんでした。もう一度お試しください」。セッション破棄（現行 `applyEncodeResult:617-622` に合わせる） |
| `RECORDING` | 320×240 未満へリサイズ | `ENCODING`→`PREVIEW`（録音だけ停止） | 送信・破棄しない。寸法復帰で操作を戻す |
| `PREVIEW` | 送信 | `SENDING` | 送信ポートへ。二重送信不可 |
| `SENDING` | 成功 | 画面を閉じて元チャットへ復帰 | 音声データ消去。下書き復元。履歴通知は送信結果 1 行のみ |
| `SENDING` | 明示失敗 | `SEND_FAILED` | 未送信のままプレビュー表示。再送可（回数制限なし・同一データ） |
| `SENDING` | 結果不明 | `SEND_UNKNOWN` | 自動再送しない。確認操作待ち |
| `SEND_UNKNOWN` | 状態を再確認 | `SEND_RECHECKING` → 送信済み: 成功と同じ復帰／未送信: `PREVIEW`／依然不明: `SEND_UNKNOWN` | 結果は `VoiceSendPort.query` の戻り（SENT / NOT_SENT / UNKNOWN） |
| `SEND_UNKNOWN` | 破棄 | 不可 | 送信済みと断定できない破棄は禁止 |
| `SEND_UNKNOWN` | 保留して閉じる（二段確認） | 画面を閉じて元チャットへ復帰（保留保持） | 自動再送・破棄なし |
| `PREVIEW`/`SEND_FAILED` | 戻る/Esc | `DISCARD_CONFIRM` | 未送信データがあるため確認。破棄→復帰／やめる→元状態 |
| `DISCARD_CONFIRM` | 破棄する | 元チャットへ復帰 | 音声データ破棄。下書き復元 |
| `STARTING` | 戻る/Esc | `IDLE` | 操作世代を進め、取得済みハンドルを解放 |
| 全状態 | 切断／強制終了 | 画面終端 | マイク停止・旧完了無効化・送信しない。保留も破棄。接続世代加算 |
| 全状態 | world 変更／別画面遷移（メニュー等） | 画面を閉じ終端 | 旧完了無効化。復帰・再送しない（保留があれば保持のまま次回再表示） |
| `IDLE`/`PREVIEW` 等 | リサイズ | 同状態 | 送信・破棄しない。レイアウト再計算のみ（`init` で状態を触らない） |

- 音声の有効性条件: 録音フレーム > 0 かつ Ogg/Opus 生成成功。Ogg でなく PCM のみの状態は PREVIEW にしない。
- `SENDING` 中の Esc/閉じるは拒否。既存チャット閉時 abort（`ChatVoiceUi:758-761`）とは別扱い。

---

## 3. 入力スナップショット・同一性・復元（PA-04/05・PB-03/04/10/11）

- **スナップショット** `VoiceDraftSnapshot(value, cursor, highlightPos, multilineScrollLine)`:
  - `value` は生文字列（改行含む）、`cursor` は `EditBox.getCursorPosition()`、`highlight` は `MultilineChatAccessor.fugu$highlightPos()`、縦スクロールは `EditBox` の `fugu$multilineScrollLine`（accessor 追加）。
  - 入口クリック時（`ChatVoiceUi.onMouseClicked(ChatScreen, MouseButtonEvent, doubleClick, EditBox input)` に input を追加して取得）に記録。
- **世代キー**（pending token に保持）: `connectionGen`（JOIN/DISCONNECT/LEVEL で加算・`FuguCompanionClient` の既存フック `:203,240-317,318-368`）、`worldKey`（次元・レベル名/ハッシュ）、`screenInstanceId`（専用画面ごとの一意 ID）、`opGen`（操作世代。開始/停止/送信/再確認/破棄/遷移で加算。既存 `SEND_SEQ`/`CAPTURE_GEN` に `opGen` を追加）。
- **正常復帰条件**: 同一接続世代・同一 world・pending token 未消費・復帰先が元の `ChatScreen` でない新規チャット（`ChatScreen` は再生成される）。`ChatVoiceUi.onChatInit`（mixin 順: emoji→multiline→voice の最後）で token を 1 回だけ消費し復元。
- **復元手順**: `setValue` の raw 設定＋`onValueChange`（既存 `ChatInputEnhancements:178-181` パターン）→ `setCursorPosition(cursor)` → `setHighlightPos(highlight)` → 縦スクロールを clamp → `ChatEmojiUi.onChatEdited(input)`（候補再計算・レイアウト同期）→ 入力欄へフォーカス。
- **復元失敗時**: 条件不成立（切断・world 変更・別画面経由・古い非同期完了）は復元せず通常チャット表示。旧画面・旧操作を復活させない。
- **復帰後の最終状態**: ピッカーは閉じたまま、検索語クリア、候補は現在の本文から再計算、履歴位置 `historyPos` はリセット（受容）。
- **切断時の下書き**: vanilla `ChatScreen.removed()` は `exitReason=INTERRUPTED` で `ChatComponent.discardDraft` を実行する。切断を挟むと下書きは復元されない（仕様として明記）。遷移 one-shot フラグ時は `ChatVoiceUi.onChatRemoved` → `discardAll` をスキップ（試聴停止は維持）。新画面 `init()` で非 IDLE なら防御的に破棄。
- **遷移 one-shot**: `setScreen` 前にフラグを立て、`try/finally` で解除。`removed()` 連鎖で音声セッションを破棄しない。

---

## 4. 専用画面レイアウト・フォーカス・最小寸法（PA-06・PB-07/08/11）

- **最小構成**の画面: タイトル「音声メッセージ」、状態ラベル、経過/波形（最小限）、操作ボタン、戻る。背景は既存の石調トーン（`McGuiChrome`/`McUiPalette`）。2 ペイン装飾・カード・イラストは載せない。
- **単一レイアウト関数** `VoiceMessageScreenLayout.computeLayout(width, height, state, layoutInsufficient, scrollOffset)` を描画・ヒット・フォーカス・スクロールで共有。ボタン矩形・フォーカス可能要素のリストは同一結果から取得。
- **最小寸法**: `width >= 320 && height >= 240` で新規録音開始可。未満（`layoutInsufficient`）は録音開始ボタン無効＋理由表示（「画面が小さすぎて録音を開始できません」）。戻る/破棄確認/保留クローズ/再確認は常に操作可能（縦積み＋スクロール）。
- **狭幅時の縦積み・スクロール**: 幅が足りない場合は操作ボタンを縦配置。可視高を超える場合はホイール/↑↓でスクロールし、フォーカス移動（Tab/Shift+Tab/矢印）で ensureVisible。当たり判定はスクロール量を反映した可視矩形のみ（可視外はクリック不可）。
- **フォーカス**: 自前フォーカス index 方式（Tab/Shift+Tab/矢印で移動、Enter/Space で実行、Esc は戻る）。フォーカス枠を明示描画。フォーカス順は上から下（状態に応じた許可操作のみ）。
- **試聴**: 専用画面内で `playPreview`/`stopPreview` を利用。`VoicePlaybackService.tick` の停止ゲートを「`ChatScreen` または（専用音声画面かつ PREVIEW 種別）」へ拡張（PB-02）。遠隔再生（REMOTE）は従来どおり。
- **リサイズ**: `Screen.resize`→`init()` 再実行で状態を初期化しない。レイアウト再計算・フォーカスクランプのみ。録音中の範囲外検出はリサイズ時と非同期開始完了時の再裁定で行う（PB-07）。
- **`tell()` 通知**: 画面内に現在状態、チャット履歴には結果通知（送信完了など）のみ。二重の状態表示を整理（PB-13）。

---

## 5. 送信ポート・状態導出（PB-05/09・PD-07）

- 専用画面の依存ポート: `VoiceRecorderPort`（開始/停止/discard、既存 `VoiceRecorder` アダプタ）、`VoiceSendPort`（`send(payload, callback)`・`query(operationId)` 戻り値 SENT/NOT_SENT/UNKNOWN・`cancelDiscard` 等）、`Clock`（確認タイマー）。
  - 本番実装だけが既存の MediaGateway アップロードと `/media voice` 送信を呼ぶ。
  - テスト実装は意図を記録し、ラッチ遅延・OK/FAIL/UNKNOWN/クエリ結果を返す。
- 状態導出は純関数 `VoiceMessageScreenModel.resolve(SessionSignals)`（`SESSION`・`SENDING`・`ENCODING`・`pendingConfirm`・`timedOut`・`layoutInsufficient` から UI 状態を決定）。
- 既存の `VoiceUiLayout` のボタン/入力幅部（声ボタンの位置・`chatInputWidth`）は維持。旧パネル幾何・同一画面排他は削除（PB-12）。旧 `ChatVoiceUiBotScenario` は B-261 回帰専用として温存し、B-296 の合格根拠にしない。

---

## 6. チャット絵文字候補の契約（PA-07/08・PC-03/04/05/06・PD-08/09）

- **アンカー式**: `anchorBottom = min(chatInput.getY() - 2, screenHeight - 40)`、上端 `4`、実効領域 `y ∈ [4, anchorBottom]`、`availableHeight = anchorBottom - 4`。
- **ピッカー** `EmojiPickerLayout.pickerLayoutAnchored(sw, sh, inputTopY)`:
  - 必要最小高 = 検索欄下端（パネル上端 + 22 + 14）＋最小グリッド 1 行。`availableHeight` がこの最小高未満なら**全体無効**（描画・ヒット・キー消費・スクロール消費なし）。同時に searchBox を非表示・unfocus しメイン入力へフォーカスを戻す。
  - 収まる場合は高さを `availableHeight` にクランプし、表示可能行数 `min(4, (利用可能グリッド高 - 4) / 22)` に切捨て。表示できた行のみクリック/選択可。
- **オートコンプリート** `EmojiPickerLayout.autocompleteLayoutAnchored(sw, sh, matchCount, inputTopY)`:
  - 行数 = `min(6, matchCount, floor((availableHeight - 6) / 16))`。0 行なら無効（非描画・キー非消費）。選択 index も切捨て後の行数に限定。
- **バニラ優先**: `ChatScreen.commandSuggestions.isVisible()`（`ChatScreenMixin` に accessor 追加）が true のとき Fugu オートコンプリートは描画・操作・キー消費を一切しない。ピッカーは手動パレットとして独立、no-fit 時のみ無効。
- **単一解決状態**: `resolveEmojiState(screen, input)` → 無効／ピッカー有効（可視行数）／候補有効（可視行数）／バニラ優先。`ChatEmojiUi` の描画・キー・マウス・スクロールの全経路で同じ関数の結果を使う。
- **キー所有権**: 候補無効（0 行・no-fit）時は Enter/Tab/↑↓/Esc/スクロールを消費しない。バニラ候補有効時は Up/Down を含め Fugu 候補はキーを消費しない（PC-05 は「含める」を採用。複数行行移動はバニラ優先を崩さない）。ピッカー無効時の Esc はバニラ/通常へ渡す。
- **Y 調整はチャット画面のみ**。固定下端 40 は契約上の固定線（画面高−40）であり、追加 HUD を含む実占有境界とは区別する（「sh-40 基準で非重複」を合格条件にしない）。

---

## 7. HUD ゲート・状態更新分離（PA-09/10・PC-01/02/07/09/10・PD-04/05）

- **対象 live HUD 15 本**: `MoneyHudOverlay` / `SlotOddsHudOverlay` / `CombatHudOverlay` / `LifeHudOverlay` / `RaidHudOverlay` / `AshvaldBossHudOverlay` / `MarketNewsToastOverlay` / `OnboardingMiniHudOverlay` / `FirstActionToastOverlay` / `PetStatusHudOverlay` / `PetPettingHudOverlay` / `CombatStudioOverlay` / `JukeboxNowPlayingHud` / `MinimapHudOverlay` / `MapNavHudOverlay`。
- **`FuguHudGate.allowLiveHud(screenOpen, hudHidden, cutinHiding, externalSuppressed)`**（純関数）＋クライアントラッパ。`externalSuppressed` は既存フラグを持つ 4 本（Minimap/MapNav/Raid/PetStatus）のみ渡す。
- **例外・既存責務の保持**:
  - `CombatStudioOverlay` 自身は `screen != null || hud.isHidden()` のみで停止し、cut-in フラグでは停止しない（Screen 中も自身の cut-in/バッジは現行どおり描画。進行は `CombatMotionRuntime.tick` 側）。`replaceElement` ラッパは既存の `!hasOpenScreen` 条件を維持。
  - `OnboardingRenderGuards` の追加条件（raid/boss/market）、`FuguMapScreen`/`CombatHudLayoutScreen`/`JukeboxSettingsScreen` の既存条件は保持（描画条件の重複整理のみ。`resetSessionState`・preview 経路・`setExternalEditorSuppressed` API は削除しない）。
  - `PetPettingHudOverlay` は `render()`（CROSSHAIR 後 attach）に Game ゲートを適用（`extractRenderState` 前提の文言を修正）。
- **状態更新の分離（描画早期 return に巻き込まない）**:
  - `MoneyHudOverlay`: `hud.tick()` を `END_CLIENT_TICK`（`FuguCompanionClient` 既存 tick フック）へ移設し `extractRenderState` から削除（二重実行防止）。残高の stale 判定・`BalanceDeltaAnimator` の期限/待ち行列上限を Screen 開閉に関わらず進める。復帰時に古い増減を**再トリガーしない**（消費済み・期限切れは表示しない）。
  - `CombatHudOverlay`: 遷移記録（`recordCooldownTransition`）・`resetSessionState`・target/debuff 追跡を tick 側へ分離（`advanceLiveState`）。ready 音は「遷移を消費した時点で抑止が解除されている場合のみ。復帰時に旧遷移で鳴らさない」。preview は前進させない。
  - `MapNavHudOverlay`: 到着処理一式（cancel 送信・到着フラグ消費）と不活時 reset を `MapClientMod.onClientTick` へ移設。到着確定時、Screen 中なら画面内 toast は抑制し復帰時に再表示しない（到着処理は二重実行しない）。preview=true は処理しない。
  - `JukeboxNowPlayingHud`: `lastFrameNanos` 更新をゲート前へ移動（または dt 0.25 秒 clamp）で復帰時 dt 肥大を防止。
  - `AshvaldBossHudOverlay`: trail は絶対 dt のため復帰時 snap 追いつき（再生しない）を許容。
  - その他（MarketToast/LifeHud/PetStatus 等）は絶対時刻・読取中心のためゲートのみで可。
- **テスト用プローブ**: `FuguHudGate` に HUD ID 別の allowed/blocked カウンタ・reset・snapshot（既定 OFF、テスト有効化）。15 本の対判定に使う（ゲート判定であり描画そのものではない限界を検証記録に明記）。

---

## 8. 検証契約（PD-05/06/07/10-18）

- **新規シナリオ** `ui-overlap-wave1`（`UiOverlapWave1BotScenario.java`、`FuguClientBotMod` 分岐、`real-client-test.ps1` 登録・Timeout 600 秒）。既存 `chat-voice-ui`（`ChatVoiceUiBotScenario`）は B-261 回帰専用で温存し、B-296 の合格根拠にしない。
- **依存ポート注入**: 専用音声画面の Recorder/SendPort/Clock をテスト実装に差し替え（ラッチ遅延・OK/FAIL/UNKNOWN/クエリ SENT/NOT_SENT/UNKNOWN）。テスト時は `MediaUploadClient` 生成 0・`/media voice` 送信 0 をカウンタで report に記録。
- **寸法巡回（1 Run 内）**: `window.setWindowed`＋`screen.resize` で **320×240 付近（最小）・542×360・640×360** を巡回（GUI scale 2 等、report に実測を記録）。**同一候補 JAR（SHA-256）・同一 HEAD で 2 Run 連続 PASS**。
- **report/証跡**: `report.json` に window 生寸法・`guiScale`・論理寸法・options スナップショット・`hudSettingsHash`・候補 JAR SHA-256・ブランチ HEAD・実行時刻・HUD プローブ snapshot・寸法/状態ごとの実効座標と入力結果を含める。証跡: `docs/audits/2026-12-20-B-296-evidence/real-client-run1/`・`real-client-run2/`（report.json・summary.json・スクショ・logs）＋ `unit-tests.log` ＋ `visual-qa.md`。
- **シナリオ PASS 条件**: 全寸法・全プローブ・全ボタンで 描画矩形＝ヒット矩形＝フォーカス矩形、中心クリックで期待動作、外側クリック不発、キー（Enter/Space/Tab/Shift+Tab/矢印/Esc/ホイール）一致、`fuguErrors=0`、Companion ゲート検証、SHA 復元一致。不一致は FAIL。
- **検証項目**:
  - HUD 対: 画面なし→チャット→インベントリ→`/menu`→Alt TAB（`TabOverlayController.openOverlayForBot`）→HUD エディタ→閉じて復帰。全 15 本プローブで allowed→blocked→allowed。F1 は Phase 1 で `KeyboardHandler.keyPress` の `javap` 可否を確認し、可能なら実キー・不可なら `hud.toggle()` と限界記録。cut-in 主体は `/combat studio play hunter_ult` 等で `CombatStudioOverlay` のみ許可継続・他 HUD 停止。外部抑止フラグ、編集プレビュー。
  - 長時間開閉: 25 秒以上（ジャックポット 20 秒包含）開画面を保持し、`StateS2C.encode()` 注入の残高増減・`MapClientState.applyStateFrame` の到着ナビ・CD 遷移を各 1 回発生→復帰後に再表示・再音・到着二重処理がないこと。
  - 音声専用画面: 長文下書き＋選択復帰、開始待ち中（Recorder ラッチ）の戻る／サイズ変更、古い完了（世代不一致）、停止・試聴・再録音・送信・破棄・保留、二重操作、送信失敗→再送、送信不明→再確認（送信済み/未送信/依然不明）→保留して閉じる→再オープン、切断/world 変更/別画面終端、Enter/Tab/Esc/スクロール、実効座標一致、320×240 付近・542×360・640×360。復帰後、元の本文・カーソル・選択が復元され、ピッカーは閉じ候補再計算。
  - 絵文字候補: 1 行/複数行/最大行で追従、no-fit 全体無効＋フォーカス復元、行切捨て、バニラ候補有効時の Fugu 非描画・非消費、不可視候補の Enter/Tab 非消費、スクロール/クリック所有権。
- **未実施・別承認**: 実マイク録音・実聴感、実投稿・Discord/API・実 MediaGateway 送信、本番サーバー・`pins.json`・本番 DB・人 OP 名。検証スロット（slot-2/slot-3）のローカル実クライアント検証は通常の実装検証として実施可。

---

## 9. 旧稿の有効/無効（節単位）

- **有効（根拠・参考）**: 分析レポート全体（改修前の静的観測）、計画書旧 §3 の保護対象・環境、設計メモ旧 §1（現状）・§2.1 適用マトリクス・§3（チャット現状）・旧 §4 アンカー式骨子（数値は本追補で上書き）・旧 §5 CommandSuggestions 現状。
- **無効（実装に使わない）**: 計画書旧 §6 実装チャットへの依頼文（音声パネル追従・同一画面排他・CommandSuggestions Y 追従必須）、旧 Phase 2 の 1B `VoiceUiLayout` anchored パネル／1C チャット内音声パネル配線、旧ロック表の `hudTop=sh-40＝下部 HUD 帯上端` 解釈。
- 旧稿の該当節は参照用として残すが、矛盾時は本追補と改訂仕様が優先する。

---

## 10. 実装レーン（旧 Phase 2 を置換・L0 完了＝Dot 再監査 GO 後）

| レーン | モジュール／対象ファイル | 内容 | 依存 |
|---|---|---|---|
| **L0 追補・計画改訂・再監査** | `docs/batches/B-296-*`、`docs/audits/2026-12-20-B-296-*` | 本追補・計画書/設計メモの追記・Dot 再監査 | なし（完了済み・再監査待ち） |
| **L1 音声画面 純ロジック** | `fugu-companion-client/.../client/voice/VoiceMessageScreenModel.java`（新規）、`VoiceMessageScreenLayout.java`（新規）＋テスト | 状態機械・resolve・ボタン構成・320×240 判定・縦積み・スクロール・フォーカス順 | L0 |
| **L2 チャットアンカー** | `fugu-companion-client/.../client/emoji/ChatOverlayAnchor.java`（新規）、`EmojiPickerLayout.java`＋テスト | アンカー式・fits・可視行切捨て・無効契約 | L0 |
| **L3 HUD ゲート・状態分離** | `fugu-companion-fabric/src/client/.../FuguHudGate.java`（新規・プローブ）、live HUD 15 本、`OnboardingRenderGuards`、`FuguCompanionClient` tick 移設、`MapClientMod`、`CompanionHudState`/`BalanceDeltaAnimator`＋テスト | 共通ゲート・F1/cut-in/外部抑止・状態更新分離 | L0 |
| **L4 音声専用画面・チャット配線** | `fugu-companion-fabric/src/client/.../voice/VoiceMessageScreen.java`（新規）、`ChatVoiceUi`、`ChatEmojiUi`、`ChatInputEnhancements`、`ChatScreenMixin`、`ChatScreen` input accessor、`FuguCompanionClient`（接続世代・画面閉鎖）、`VoicePlaybackService`、`mixins.json`＋テスト | 遷移・所有権・復元・描画/キー/マウス配線・接続世代 | L1, L2（L3 と並列可） |
| **L5 ClientBot 検証** | `fugu-companion-fabric/src/clientBot/.../UiOverlapWave1BotScenario.java`（新規）、`FuguClientBotMod.java`、`distribution/scripts/real-client-test.ps1` | ローカル模擬・寸法巡回・プローブ・スクショ・report/PASS 条件 | L3/L4 のポート契約（L1/L2 純ロジック） |
| **L6 証跡・記録** | `docs/audits/2026-12-20-B-296-*` | 検証記録・Visual QA・証跡整理・未実施明記 | L5 |

- L1・L2・L3 を并列（ember-max×3）、L4 を L1/L2 完了後に実施、L5 を並列、L6 を最後。
- 他レーン（B-277, B-287）と `fugu-companion-fabric`/`fugu-companion-client` が重複するため、Phase 1 で両 worktree の差分を read-only 確認しファイル単位で調整。`FuguClientBotMod.java`・`real-client-test.ps1`・`mixins.json` は L4/L5 の単独所有を原則とする。

## 11. 完了条件（追補反映）

1. Dot 再監査（`-Resubmit`）で GO（P0/P1=0）。
2. L1〜L4 単体テスト PASS・`compileClientBotJava` PASS、`docs/audits/2026-12-20-B-296-unit-tests.txt` 保存（既知 `PetBackAccessoryGeometryTest` は main 既存確認）。
3. 独立パトロール 4 班（実装後）P0/P1=0。
4. `ui-overlap-wave1` 実クライアント 2 Run 連続 PASS（同一候補 JAR・寸法巡回 1 Run 内）・`fuguErrors=0`・Companion ゲート・SHA 復元一致・証跡保存（`docs/audits/2026-12-20-B-296-evidence/`・UTF-8・report.json/summary/screenshots/logs）・Visual QA PASS。
5. 未検証（実マイク・実投稿・外部送信・本番）を検証記録に明記。計画書 CLOSED 化・main 統合（merge リース）後 STATUS/NEXT-CONTEXT 更新。

---

## 12. 再パトロール（2 巡目）指摘の確定 — 本節は §1〜§11 に優先する

対象: 2 巡目パトロール（A: RA-01〜08 / B: RB-01〜11 / C: RC-01〜09 / D: RD-01〜10）。すべて P0 なし・P1 計 13 件を以下で確定する。

### 12.1 音声専用画面のタイムアウト・状態・保留（RA-01/02/04/05/06/08・RB-01/02/03/06/11）

- **タイムアウト（RA-01）**: 既存 `ChatVoiceUi` の確認窓（送信中確認 5 秒・遅延確認 60 秒）を `Clock` ポートで再利用する。SENDING は期限超過で自動的に `SEND_UNKNOWN` へ遷移。`SEND_RECHECKING` も同じ確認窓で期限超過なら `SEND_UNKNOWN` に戻す。SENDING 中の Esc/戻る拒否時は画面内に理由（「送信中は閉じられません」）を表示し無言拒否にしない。
- **保留セッション `heldUnknown`（RA-02・RB-03）**: `pendingConfirm` とは別の独立フラグとして保持し、確認 watch 失効後も `SEND_UNKNOWN` として扱う。送信ハンドラ・破棄ハンドラは `heldUnknown` または送信不明中は拒否する（watch 失効による PREVIEW 格下げ・二重 publish を禁止）。クリア条件: ①再確認で SENT 確定→復帰時に消去、②NOT_SENT 確定→`PREVIEW` へ移行（以後は破棄または再送成功で消去）、③切断/強制終了で消去、④world 変更で破棄。保留保持中の late 確認成立時は保留状態を更新し（SENT なら消去、NOT_SENT なら次回 `PREVIEW` で開く）、チャット側に戻っていても次回「声」ボタンでその状態から再開する。
- **閉鎖理由付き close 要求（RB-02）**: `VoiceMessageScreen.requestClose(CloseReason)` を新設し、全終端を集約する。`CloseReason = RETURN_TO_CHAT`（正常戻る・token 消費・保留は保持）／`SENT_RETURN`（送信成功・保留消去）／`HOLD_CLOSE`（保留クローズ）／`DISCARD_CLOSE`（破棄）／`DISCONNECT`（切断・保留破棄・token 失効）／`WORLD_CHANGE`（world 変更・保留破棄・token 失効）／`OTHER_SCREEN`（別画面遷移・token 失効）。Esc・戻る・`FuguCompanionClient` の切断/レベル閉鎖（既存前例 `:261-281,341-361`）はすべてここへ集約。全終端で `VoicePlaybackService.stopPreview` を呼び試聴を停止する。pending token の失効は `RETURN_TO_CHAT`/`SENT_RETURN` 以外の終端と、画面 ID/世代不一致時。
- **新画面 init の防御破棄（RB-01）**: **初回 init のみ**・`heldUnknown` を除外・resize 時の init は対象外（レイアウト再計算とフォーカスクランプのみ）。録音中の寸法外停止は resize/再裁定で別処理。
- **STARTING 取消（RB-06）**: 録音開始時の generation（`startGen`）を捕捉し、取消・Esc/戻るでは ops/SEND 系世代を無効化したうえで `queueRecorderDiscardUpTo(startGen)` を実行する。既存 `cancelRecording` の流用は禁止。同一世代でないコールバックは `SESSION.start` を復活させない。
- **PREVIEW_PLAYING（RA-04）**: 試聴開始成功→`PREVIEW_PLAYING`、失敗は `PREVIEW` のまま画面内「再生できません」。自然終了/停止→`PREVIEW`。試聴中の送信は再生停止→`SENDING`、試聴中の破棄は再生停止→`DISCARD_CONFIRM`。`DISCARD_CONFIRM` の「やめる」は再生停止後の `PREVIEW` に戻る（PLAYING に戻さない）。
- **`layoutInsufficient` 時の許可操作（RA-05）**: 録音開始・再録音=不可／停止=可／送信・再送=不可／試聴=不可／状態を再確認=可／保留して閉じる=可／破棄確認・戻る=可。寸法復帰で元状態の操作を戻す（録音中範囲外は録音だけ停止し `PREVIEW` 維持、送信・破棄しない）。
- **IME・画面 ID・細部（RA-06/08・RB-11）**: 入口クリック時に IME 変換中なら未確定文字列は記録せず確定済み本文のみ保存、復元時に未確定変換を持ち込まない。`screenInstanceId` は専用画面生成時に pending token へ書き戻し、非同期完了・復帰時の同一性判定に使う。アンカー式は `anchorBottom = min(input.getY() - 2, max(0, screenHeight - 40))`。↑↓はフォーカス移動（スクロールはホイール/PageUp/Down）に統一し、状態ごとの初期フォーカス index を `VoiceMessageScreenModel` に持たせる。`VoiceMessageScreen.isPauseScreen() = false` を明記。試聴中に戻る→再生停止→`DISCARD_CONFIRM`。

### 12.2 状態所有権・resolve・tick 駆動・送信ポート（RB-04/05/09/10）

- **単一所有権（RB-05）**: 専用音声画面の状態正本は `VoiceMessageScreenModel.resolve(VoiceSignals)` とする。既存 `ChatVoiceUi` の静的状態（`SESSION`/`pendingConfirm*`/`ENCODING`/`SENDING`/`previewOgg` 等）はアダプタへ閉じ込め、画面ハンドラは `resolve` が許可した操作のみ実行する。信号は `session存在`・`heldUnknown`・`pendingConfirm`・`timedOut`・`sending`・`encoding`・`encodingError`・`lastSendError`・`previewOgg有無`・`playing`・`loading`・`layoutInsufficient`・世代整合 を必須とし、`PREVIEW_PLAYING`/`SEND_FAILED` も導出可能にする。
- **tick 駆動（RB-05）**: 30 秒自動停止・確認 watch・タイムアウトは既存 `END_CLIENT_TICK` の `ChatVoiceUi.tick`（画面非依存）を維持。画面描画は参照・入力のみ。
- **本番 `query` 意味論（RB-04）**: 本番 `VoiceSendPort.query` は既存チャット走査の再走査＝確認行あり→`SENT`／拒否行あり→`NOT_SENT`／どちらもなし・例外→`UNKNOWN`。再確認中は再確認ボタンの二重押しを無効化。
- **カウンタ・fake 規約（RB-09/10）**: `MediaUploadClient` 生成カウンタはコンストラクタ、`/media voice` 送信カウンタは publish 専用 `runCommand`（既定 OFF の静的カウンタ、L4 所有）に置く。テスト時の主保証は「画面へテスト SendPort を注入し本番 SendPort を一切経由しない」こと。fake コールバックはクライアントスレッド保証（`client.execute`）。`tell()` の振り分け: 画面内表示へ置換するもの（マイク開始失敗・空録音・送信失敗・タイムアウト・拒否・再生失敗）と、履歴に残す結果通知（送信完了の 1 行）を分ける（詳細表は L4 実装時に `VoiceMessageScreenModel` の付随表として作成）。

### 12.3 絵文字候補の確定数式・2 軸解決（RA-03/08・RC-02/03/05）

- **ピッカー幾何（RC-02/RA-03）**: 既存オフセット（searchBox +22、recentWell +49、gridWell +88、grid +90）を再利用する。`availableHeight = anchorBottom - 4`。`panelHeight = min(190, availableHeight)`。**無効条件は `availableHeight < 120`**（1 行時パネル下端 +114＋余白 6）。可視行数 `min(4, (panelHeight - 98) / 22)`、利用可能グリッド高 `= panelHeight - 88 - 6`。
- **解決状態を 2 軸に分離（RA-03）**: 単一の共有解決結果 `EmojiResolution(pickerValid, pickerVisibleRows, autocompleteState, autocompleteRows)` とし、`pickerValid`（開いている・no-fit でない・可視行数）と `autocompleteState`（無効／有効＋行数／バニラ優先）を別々に導出する。ピッカーは手動パレットとして独立、バニラ優先はオートコンプリートに適用。
- **無効化の実行主体（RC-03）**: 純判定 `resolveEmojiState` と副作用を分離し、冪等ヘルパ `applyPickerInvalidation`（searchBox 非表示・unfocus・メイン入力へフォーカス・`pickerOpen=false`）を `ChatEmojiUi` の init/リサイズ/描画入口で 1 回だけ適用する。
- **バニラ優先の射程（RC-05）**: バニラ候補が可視（`CommandSuggestions.isVisible()`）の間は、`ChatInputEnhancements` の複数行 Up/Down を含む Fugu 側候補キー消費を一切行わない（`/` 入力中の複数行 Up/Down 無効を受容。Shift+Enter 改行・Ctrl+V は不変）。実装は Up/Down 分岐前のガード 1 箇所で行う。`ChatScreen.commandSuggestions` accessor と `isVisible()` は Phase 1 の `javap` 必須確認とする（D: RD-04）。

### 12.4 HUD ゲート・状態分離の確定（RC-01/04/06/07/08/09・RD-08）

- **CombatStudio 停止条件（RC-01）**: `CombatStudioOverlay` 自身の停止条件は **`hud.isHidden()` のみ**（現行維持、Screen 判定なし）。cut-in の進行は `CombatStudioController.tick`（`END_CLIENT_TICK` 系）で `CombatMotionRuntime.tick` ではない。`replaceElement` ラッパは既存 `!hasOpenScreen` 条件を維持。
- **Combat 描画側の残存副作用（RC-04）**: `renderSkillBarAt`・`renderTargetBarAt` 内の `recordCooldownTransition`・`firstSeen` 記録・空スロット tracking clear を tick 側へ移し、描画・プレビューは前進させない（live フラグで分離しプレビューは純描画）。
- **ready 音の抑止述語（RC-06）**: 共通ゲートと同一の blocked 述語（Screen/F1/cut-in/外部抑止）で判定する。遷移は消費時点で判定し後追い再生しない。
- **MapNav 移設（RC-07）**: `renderAt` から `handleArrival` 呼出を削除し `MapClientMod.onClientTick` 専用とする。Screen 中は cancel 送信・到着フラグ消費のみ行い toast は表示しない（復帰時再表示しない）。
- **Money tick（RC-08）**: 20Hz（END_CLIENT_TICK）移設による pending flush の最大 50ms 遅延は許容（期限は絶対時刻基準で表示影響なし）。
- **プローブ API（RC-09・RD-08）**: `allowLiveHud(hudId, screenOpen, hudHidden, cutinHiding, externalSuppressed)` のラッパ内単一チョークポイントで HUD ID（登録 Identifier 文字列）ごとに allowed/blocked を計数（既定 OFF・volatile 有効化・reset/snapshot）。各 HUD の描画入口先頭（他の早期 return より前）に配置する。非活性 HUD は blocked にならないため、検証の対判定は「活性な HUD を状態強制（`StateS2C` 注入・cut-in コマンド等）して実施」する。

### 12.5 検証・証跡・旧シナリオ（RD-02/03/05/06/07/10）

- **旧 `ChatVoiceUiBotScenario` 退役（RD-02）**: 旧パネル幾何削除に伴い `chat-voice-ui` シナリオは退役（削除）。B-261 回帰はライブ 2-Bot `b261-voice-chat` のみで担保し、`compileClientBotJava` は L5 で通す（旧シナリオの更新・削除は L5 所有）。
- **report 生成主体（RD-03）**: `real-client-test.ps1` 側で HEAD・候補 JAR SHA-256・options・`hudSettingsHash` を計算して `summary.json` に出力し、bot へは `-Dfugu.bot.*` で渡す（候補 JAR は検証スロットに配置した JAR を指す）。Phase 1 で実装方法を確認。
- **CD 遷移の注入（RD-05）**: 既定 OFF のテスト用公開フックを追加するか、実スキル使用手順で遷移を起こすかを Phase 1 で確定（どちらも可、検証記録に明記）。
- **シナリオ予算（RD-06）**: 600 秒の根拠を Phase 1 でステップ予算として見積もり、超過見込みなら HUD 対を別シナリオ `ui-overlap-hud` に分割、または `real-client-test.ps1` の当該シナリオのみ TimeoutSec を根拠付きで延長する。
- **証跡コピー（RD-07）**: `distribution/spikes/evidence/real-client/<runId>-<Scenario>` から `docs/audits/2026-12-20-B-296-evidence/real-client-run1|2/` へ L6 がコピーする手順を完了条件に含める。
- **最小寸法境界**: 319×240・320×240・320×239 で開始可否を確認（record.json に記録）。

### 12.6 旧稿の一括無効（RA-07・RD-09）

- §9 の有効節以外は**参照のみで実装に使わない**（計画書旧 §2・§4・§5・§6、設計メモ旧 §2 本文・§4.3（`VoiceUiLayout` anchored パネル）・§4.4（同一画面排他）・§5 の CommandSuggestions Y 追従必須・§6 を含む）。追補・改訂仕様に矛盾する記述はすべて無効。

### 12.7 レーン所有権の確定（RD-01・RB-08/09）

- **`FuguCompanionClient.java` は L4 の単独所有**とする。L3 は新規 `FuguHudStateTicker`（クライアント tick 登録を自前の `register()` で完結）を作成して HUD 状態更新の移設を行い、`FuguCompanionClient.java` を**編集しない**。`MapClientMod.java` は L3 の単独所有（L4 は触らない）。
- L4 が `FuguCompanionClient.java` に接続世代・画面閉鎖・`FuguHudStateTicker.register()` 呼び出しを追加する。
- `ChatVoiceUiBotScenario` の更新/退役は L5 所有。カウンタ・テスト用フックは L4 所有（`MediaUploadClient` コンストラクタ・publish 用 `runCommand`・テスト送信ポート注入）。
- 実装順: L1・L2・L3 並列 → L4（L1/L2 完了後、L3 と並列可）→ L5 → L6。Phase 1 で B-277/B-287 の worktree 差分を read-only 確認（対象: `FuguCompanionClient.java`・`mixins.json`・`FuguClientBotMod.java`・`real-client-test.ps1`・Chat/voice 系）。
- **main 統合**は merge リース取得＋`check-main-clean` を前提とし、ユーザー指示のみで省略しない。
- 実装着手は **Dot 再監査（`-Resubmit`）GO 後**。

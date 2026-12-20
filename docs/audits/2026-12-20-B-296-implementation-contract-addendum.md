# B-296 指揮官追補（実装契約）— 改訂仕様の未定義事項・パトロール指摘の確定（2026-12-20）

- 作成: 2026-12-20（指揮官セッション）
- 位置づけ: 専用音声画面に分ける方針を補足する候補契約。04:21再提出 5197da4d（HEAD 82f1d5324e340af7c4b6f7d3c17e1e281e082315）の静的文書監査版。本人の専用音声画面の選択を反映。他の数値・運用記載は提出側の設計案で、実測や別承認を代替しない。今回の文書返却は着工、コード変更、試験・検証スロット起動、実マイク・実送信、外部接続、統合・本番、CLOSEDの承認ではない。
- パトロール記録: [1 巡目](2026-12-20-B-296-plan-patrol-4.md)（P0×4・P1×22）→ [2 巡目](2026-12-20-B-296-plan-patrol-4-r2.md)（P1×13）→ [R3](2026-12-20-B-296-plan-patrol-4-r3.md)（P0×1・P1×24）→ [R3-r2](2026-12-20-B-296-plan-patrol-4-r3-r2.md)（P1×16）→ [R3-r3](2026-12-20-B-296-plan-patrol-4-r3-r3.md)（P1×13）→ [R3-r4](2026-12-20-B-296-plan-patrol-4-r3-r4.md)（P1×11）→ [5 巡目](2026-12-20-B-296-plan-patrol-4-r3-r5.md)（P1×6）→ 追補 §17（3.4）→ [6 巡目](2026-12-20-B-296-plan-patrol-4-r3-r6.md)（B/C/D GO・A CONDITIONAL P1×4）→ 追補 §18（3.5）→ [7 巡目](2026-12-20-B-296-plan-patrol-4-r3-r7.md)（B/C/D GO・A CONDITIONAL P1×1）→ 追補 §19（3.6）→ [8 巡目](2026-12-20-B-296-plan-patrol-4-r3-r8.md)（4 班 GO・P0/P1=0）→ Dot 再監査
- 対象モジュール: `fugu-companion-client`, `fugu-companion-fabric`, `distribution`, `docs`（A/C のみ。B-297/B-298 は実装しない）

---

## 1. 本人選択と提出側の設計案

| 論点 | 確定内容 |
|---|---|
| 専用音声画面の見た目 | **最小構成**（状態表示と操作ボタンだけの簡素な画面。既存の石調トーン `McGuiChrome`/`McUiPalette` に合わせるが、2 ペイン装飾・カード・イラストは載せない） |
| 送信成功後 | **元のチャットへ復帰**（音声画面を閉じ、遷移前の下書きを復元、音声データ消去） |
| 送信不明時 | **再確認 → 保留して閉じる可**（「状態を再確認」で 送信済み→復帰／未送信→再送可／依然不明→未送信の可能性を表示したまま二段確認で「保留して閉じる」。自動再送・破棄なし） |
| サポート最小論理寸法 | **320×240 下限・縦積み**（縦配置＋スクロール＋フォーカス可視化で操作可。それ未満は新規録音開始不可、戻る・破棄確認・保留クローズ等の出口は常に可） |
| 検証案 | 同一の候補JAR・HEADと比較可能な設定で寸法巡回を2 Run連続。slot-2/slot-3は承認後の隔離候補で、起動の許可ではない【§15.4/§16.4/§18.2 で上書き: G1 承認範囲にローカル検証スロットを含む】。実マイク、実投稿、実サーバー（本番サーバー）、外部接続は別承認 |

---

## 2. 音声専用画面の状態機械（PA-01/02/03/05/06・PB-05/09）

### 2.1 正規状態（`VoiceMessageScreenModel.State`）
| 状態 | 表示 | 許可操作 | 戻る/Esc |
|---|---|---|---|
| `IDLE`（待機） | 「録音を押して開始」・経過 0:00 | 録音開始（寸法 320×240 以上かつ保留中セッションなしの時のみ有効） | 元チャットへ復帰（下書き復元） |
| `STARTING`（録音開始待ち） | 「準備中…」 | 取消（操作世代を進めハンドル解放） | 取消と同義（IDLE へ） |
| `RECORDING`（録音中） | 録音中 m:ss・波形/経過 | 停止／戻る（停止して同じ画面で ENCODING→PREVIEW） | 停止して PREVIEW へ（未送信データ保持） |
| ENCODING（変換中） | 「変換中…」 | 完了待ち。期限超過は理由表示・安全な保留退出・明示取消の選択へ | 期限前は理由を表示、期限超過では保留退出可 |
| `PREVIEW`（未送信プレビュー） | 波形/長さ | 試聴／再録音（旧未送信を明示破棄して STARTING）／音声を送信／破棄 | 破棄確認 `DISCARD_CONFIRM` へ |
| `PREVIEW_PLAYING`（試聴中） | 「試聴中」 | 試聴停止／送信／破棄 | 試聴停止→`DISCARD_CONFIRM` |
| `SENDING`（送信中） | 「送信中…」 | なし（二重送信・破棄・閉じる禁止） | **拒否（画面内に留まる）** |
| `SEND_FAILED`（明示失敗） | 「送信に失敗しました（未送信）」 | 再送／破棄 | 破棄確認 `DISCARD_CONFIRM` |
| `SEND_UNKNOWN`（結果不明） | 「送信結果を確認できません（未送信の可能性）」 | 状態を再確認／保留して閉じる（二段確認） | 保留して閉じるの二段確認に合流（破棄不可） |
| `SEND_RECHECKING`（再確認中） | 「状態を確認中…」 | なし（再確認の二重押し無効） | 拒否 |
| `DISCARD_CONFIRM`（破棄確認） | 「未送信の音声を破棄しますか？」 | 破棄する→画面を閉じて元チャットへ／やめる→元状態へ | やめる（元状態へ） |
| `HOLD_CONFIRM`（保留クローズ確認） | 「未送信の可能性がある音声を保留して閉じますか？」 | 保留して閉じる→元チャットへ／やめる→`SEND_UNKNOWN` へ | やめる（`SEND_UNKNOWN` へ） |

- **補助フラグ** `layoutInsufficient`（論理寸法が 320×240 未満）。状態ではなく、許可操作・表示を絞る。
- 保留して閉じると同一接続・world内で音声を保持する。次回は当該操作の確認済み状態から明示的に開く（不明ならSEND_UNKNOWN、確実な未送信ならPREVIEW）。切断等ではローカル保持のみ終了し、遠隔結果の確定・取消にはしない。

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
| SENDING | 当該操作に対する権威ある未送信確定、または確実な送信前失敗 | SEND_FAILED | 明示操作による再試行のみ。送出後の不明・タイムアウト・相反証拠はSEND_UNKNOWN |
| `SENDING` | 結果不明 | `SEND_UNKNOWN` | 自動再送しない。確認操作待ち |
| `SEND_UNKNOWN` | 状態を再確認 | `SEND_RECHECKING` → 送信済み: 成功と同じ復帰／未送信: `PREVIEW`／依然不明: `SEND_UNKNOWN` | 結果は `VoiceSendPort.query` の戻り（SENT / NOT_SENT / UNKNOWN） |
| `SEND_UNKNOWN` | 破棄 | 不可 | 送信済みと断定できない破棄は禁止 |
| `SEND_UNKNOWN` | 保留して閉じる（二段確認） | 画面を閉じて元チャットへ復帰（保留保持） | 自動再送・破棄なし |
| `PREVIEW`/`SEND_FAILED` | 戻る/Esc | `DISCARD_CONFIRM` | 未送信データがあるため確認。破棄→復帰／やめる→元状態 |
| `DISCARD_CONFIRM` | 破棄する | 元チャットへ復帰 | 音声データ破棄。下書き復元 |
| `STARTING` | 戻る/Esc | `IDLE` | 操作世代を進め、取得済みハンドルを解放 |
| 全状態 | 切断／強制終了 | 画面終端 | マイク停止・旧完了無効化・送信しない。保留も破棄。接続世代加算 |
| 全状態 | world変更／別画面遷移 | 画面を閉じ終端 | 旧完了から画面を開かず、復元・再送しない。world変更は旧保留を終了、同じworldの別画面では保留の所有権だけ維持し、次の利用者操作まで画面を開かない |
| `IDLE`/`PREVIEW` 等 | リサイズ | 同状態 | 送信・破棄しない。レイアウト再計算のみ（`init` で状態を触らない） |

- 音声の有効性条件: 録音フレーム > 0 かつ Ogg/Opus 生成成功。Ogg でなく PCM のみの状態は PREVIEW にしない。
- `SENDING` 中の Esc/閉じるは拒否。既存チャット閉時 abort（`ChatVoiceUi:758-761`）とは別扱い。

---

## 3. 入力スナップショット・同一性・復元（PA-04/05・PB-03/04/10/11）

- **スナップショット** `VoiceDraftSnapshot(value, cursor, highlightPos, multilineScrollLine)`:
  - `value` は生文字列（改行含む）、`cursor` は `EditBox.getCursorPosition()`、`highlight` は `MultilineChatAccessor.fugu$highlightPos()`、縦スクロールは `EditBox` の `fugu$multilineScrollLine`（accessor 追加）。
  - 入口クリック時（`ChatVoiceUi.onMouseClicked(ChatScreen, MouseButtonEvent, doubleClick, EditBox input)` に input を追加して取得）に記録。
- 音声操作は接続世代・world・専用画面ID・操作世代/送信操作IDで照合。入力復帰は別の使い切りトークンに起点・指定した復帰先・接続世代・worldを記録し、音声操作世代の更新だけで無効にしない。
- **正常復帰条件**: チャット復帰トークンと音声操作世代を分離する。正常な同一接続・同一worldで、起点の専用画面から明示作成した復帰先チャット1個だけに一度だけ復元する。RETURN_TO_CHAT、SENT_RETURN、HOLD_CLOSE、DISCARD_CLOSE がその条件で戻る場合に限る。切断・world変更・別画面・宛先または世代不一致では復元しない。他画面や遅い結果は復帰を起こさない。
- **復元手順**: `setValue` の raw 設定＋`onValueChange`（既存 `ChatInputEnhancements:178-181` パターン）→ `setCursorPosition(cursor)` → `setHighlightPos(highlight)` → 縦スクロールを clamp → `ChatEmojiUi.onChatEdited(input)`（候補再計算・レイアウト同期）→ 入力欄へフォーカス。
- **復元失敗時**: 条件不成立（切断・world 変更・別画面経由・古い非同期完了）は復元せず通常チャット表示。旧画面・旧操作を復活させない。
- **復帰後の最終状態**: ピッカーは閉じたまま、検索語クリア、候補は現在の本文から再計算、履歴位置 `historyPos` はリセット（受容）。
- **切断時の下書き**: 旧接続の下書きは復元しない。意図した画面遷移では不要な破棄を抑止。初回initの防御破棄は§12.1で所有者がいないクリップにだけ適用し、resizeには適用しない。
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
  - 本番アダプタ候補は既存経路のみ。画面・接続・world・操作世代を送出直前に確認し、新規照会API、自動送信は追加しない。今回は実際に呼ばない。
  - テスト実装は意図を記録し、ラッチ遅延・OK/FAIL/UNKNOWN/クエリ結果を返す。
- 状態導出は純関数 `VoiceMessageScreenModel.resolve(SessionSignals)`（`SESSION`・`SENDING`・`ENCODING`・`pendingConfirm`・`timedOut`・`layoutInsufficient` から UI 状態を決定）。【§15/§16 で `timedOut` は廃止し `heldUnknown` に統合】
- 既存の `VoiceUiLayout` のボタン/入力幅部（声ボタンの位置・`chatInputWidth`）は維持。旧パネル幾何・同一画面排他は削除（PB-12）。旧 `ChatVoiceUiBotScenario` は B-261 回帰専用として温存し、B-296 の合格根拠にしない。

---

## 6. チャット絵文字候補の契約（PA-07/08・PC-03/04/05/06・PD-08/09）

- **アンカー式**: `anchorBottom = min(chatInput.getY() - 2, screenHeight - 40)`、上端 `4`、実効領域 `y ∈ [4, anchorBottom]`、`availableHeight = anchorBottom - 4`。
- **ピッカー** `EmojiPickerLayout.pickerLayoutAnchored(sw, sh, inputTopY)`:
  - 必要最小高 = 検索欄下端（パネル上端 + 22 + 14）＋最小グリッド 1 行。`availableHeight` がこの最小高未満なら**全体無効**（描画・ヒット・キー消費・スクロール消費なし）。同時に searchBox を非表示・unfocus しメイン入力へフォーカスを戻す。
  - 収まる場合は高さを `availableHeight` にクランプし、表示可能行数 `min(4, (利用可能グリッド高 - 4) / 22)` に切捨て。表示できた行のみクリック/選択可。
- **オートコンプリート** `EmojiPickerLayout.autocompleteLayoutAnchored(sw, sh, matchCount, inputTopY)`:
  - 行数 = `min(6, matchCount, floor((availableHeight - 6) / 16))`。0 行なら無効（非描画・キー非消費）。選択 index も切捨て後の行数に限定。
- **バニラ優先**: 可視のバニラ候補があるときFugu候補は描画・入力とも無効。手動ピッカーはバニラ候補の領域・操作を奪わない場合だけ操作可、競合/不明なら抑止。詳細は§12.3。
- **単一解決状態**: `resolveEmojiState(screen, input)` → 無効／ピッカー有効（可視行数）／候補有効（可視行数）／バニラ優先。`ChatEmojiUi` の描画・キー・マウス・スクロールの全経路で同じ関数の結果を使う。
- **キー所有権**: 候補無効（0 行・no-fit）時は Enter/Tab/↑↓/Esc/スクロールを消費しない。バニラ候補有効時は Up/Down を含め Fugu 候補はキーを消費しない（PC-05 は「含める」を採用。複数行行移動はバニラ優先を崩さない）。ピッカー無効時の Esc はバニラ/通常へ渡す。
- **Y 調整はチャット画面のみ**。固定下端 40 は契約上の固定線（画面高−40）であり、追加 HUD を含む実占有境界とは区別する（「sh-40 基準で非重複」を合格条件にしない）。

---

## 7. HUD ゲート・状態更新分離（PA-09/10・PC-01/02/07/09/10・PD-04/05）

- **対象 live HUD 15 本**: `MoneyHudOverlay` / `SlotOddsHudOverlay` / `CombatHudOverlay` / `LifeHudOverlay` / `RaidHudOverlay` / `AshvaldBossHudOverlay` / `MarketNewsToastOverlay` / `OnboardingMiniHudOverlay` / `FirstActionToastOverlay` / `PetStatusHudOverlay` / `PetPettingHudOverlay` / `CombatStudioOverlay` / `JukeboxNowPlayingHud` / `MinimapHudOverlay` / `MapNavHudOverlay`。
- **`FuguHudGate.allowLiveHud(screenOpen, hudHidden, cutinHiding, externalSuppressed)`**（純関数）＋クライアントラッパ。`externalSuppressed` は既存フラグを持つ 4 本（Minimap/MapNav/Raid/PetStatus）のみ渡す。
- **例外・既存責務の保持**:
  - CombatStudioはcut-in主体の例外。F1の非表示で止め、通常Screen中も自身の進行・描画を維持する。進行はCombatStudioController.tick、置換ラッパは既存条件を維持（§12.4）。
  - `OnboardingRenderGuards` の追加条件（raid/boss/market）、`FuguMapScreen`/`CombatHudLayoutScreen`/`JukeboxSettingsScreen` の既存条件は保持（描画条件の重複整理のみ。`resetSessionState`・preview 経路・`setExternalEditorSuppressed` API は削除しない）。
  - `PetPettingHudOverlay` は `render()`（CROSSHAIR 後 attach）に Game ゲートを適用（`extractRenderState` 前提の文言を修正）。
- **状態更新の分離（描画早期 return に巻き込まない）**:
  - MoneyHudOverlayのlive状態はL3の専用tick（FuguHudStateTicker）で一度だけ更新し描画入口から外す。Screen開閉で期限を止めず、期限切れや消費済みの増減を復帰時に再発火しない。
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
- **証跡**: 承認後の合成データのみ、不要な識別子や機密を除く。summary.jsonは隔離先・HEAD・配置JAR SHA・設定の要約・開始終了、report.jsonは同一run ID、実効寸法・GUI倍率・HUDプローブ・入力/描画の観測結果。スクリーンショットとログをrun IDで結び付ける。実行していなければ未検証。
- **シナリオ PASS 条件**: 全寸法・全プローブ・全ボタンで 描画矩形＝ヒット矩形＝フォーカス矩形、中心クリックで期待動作、外側クリック不発、キー（Enter/Space/Tab/Shift+Tab/矢印/Esc/ホイール）一致、`fuguErrors=0`、Companion ゲート検証、SHA 復元一致。不一致は FAIL。
- **検証項目**:
  - HUDは対象の活性化を確かめ、通常live対象ごとに可視→抑止→復帰を描画観測と別にプローブで確認。常時抑止・例外（CombatStudio主体）などの分類と不適用理由を記録。F1は実キーを検証できた場合のみPASS、内部toggleは代替範囲を示し実キー未検証とする。
  - 長時間開閉: 25 秒以上（ジャックポット 20 秒包含）開画面を保持し、`StateS2C.encode()` 注入の残高増減・`MapClientState.applyStateFrame` の到着ナビ・CD 遷移を各 1 回発生→復帰後に再表示・再音・到着二重処理がないこと。
  - 音声はfakeで、閉じ方ごとの下書き復帰、録音・変換・アップロード遅延、保留中の遅いNOT_SENTと再オープン、重複・別操作結果、境界寸法と実入力を確認。外部通信・実投稿なし。
  - 絵文字候補: 1 行/複数行/最大行で追従、no-fit 全体無効＋フォーカス復元、行切捨て、バニラ候補有効時の Fugu 非描画・非消費、不可視候補の Enter/Tab 非消費、スクロール/クリック所有権、**ボタン toggle 4 ケース**（閉時: `vanillaKeyPriority=false`→開く true／true→開かず false／NO_FIT→開かず false・検索語保持／開時: 通常閉じ true・検索語保持）。
- **未実施・別承認**: 検証スロットの起動、実クライアント、実マイク、実投稿、実MediaGateway/Discord/API、本番。予定や候補という記載は実行許可ではない。【§15.4/§16.4/§18.2 で上書き: 検証スロット起動・ローカル実クライアント検証は G1 承認範囲。実マイク・実投稿・Discord/API・実 MediaGateway 送信・本番は別承認】

---

## 9. 旧稿の有効/無効（節単位）

- **有効（根拠・参考）**: 分析レポート全体（改修前の静的観測）、計画書旧 §3 の保護対象・環境、設計メモ旧 §1（現状）・§2.1 適用マトリクス・§3（チャット現状）・旧 §4 アンカー式骨子（数値は本追補で上書き）・旧 §5 CommandSuggestions 現状。
- **無効（実装に使わない）**: 計画書旧 §6 実装チャットへの依頼文（音声パネル追従・同一画面排他・CommandSuggestions Y 追従必須）、旧 Phase 2 の 1B `VoiceUiLayout` anchored パネル／1C チャット内音声パネル配線、旧ロック表の `hudTop=sh-40＝下部 HUD 帯上端` 解釈。
- 旧稿の該当節は参照用として残すが、矛盾時は本追補と改訂仕様が優先する。

---

## 10. 実装レーン候補（文書監査と別承認後）

| レーン | モジュール／対象ファイル | 内容 | 依存 |
|---|---|---|---|
| **L0 追補・計画改訂・再監査** | `docs/batches/B-296-*`、`docs/audits/2026-12-20-B-296-*` | 本追補・計画書/設計メモの追記・Dot 再監査 | なし（完了済み・再監査待ち） |
| **L1 音声画面 純ロジック** | `fugu-companion-client/.../client/voice/VoiceMessageScreenModel.java`（新規）、`VoiceMessageScreenLayout.java`（新規）＋テスト | 状態機械・resolve・ボタン構成・320×240 判定・縦積み・スクロール・フォーカス順 | L0 |
| **L2 チャットアンカー** | `fugu-companion-client/.../client/emoji/ChatOverlayAnchor.java`（新規）、`EmojiPickerLayout.java`＋テスト | アンカー式・fits・可視行切捨て・無効契約 | L0 |
| **L3 HUD ゲート・状態分離** | 新規 FuguHudGate・FuguHudStateTicker、対象HUD、OnboardingRenderGuards、MapClientMod、CompanionHudState/BalanceDeltaAnimator＋テスト | 共通描画ゲートとlive状態更新分離。FuguCompanionClient.javaは変更しない | L0 |
| **L4 音声専用画面・チャット配線** | `fugu-companion-fabric/src/client/.../voice/VoiceMessageScreen.java`（新規）、`ChatVoiceUi`、`ChatEmojiUi`、`ChatInputEnhancements`、`ChatScreenMixin`、`ChatScreen` input accessor、`FuguCompanionClient`（接続世代・画面閉鎖）、`VoicePlaybackService`、`VoiceUiLayout.java`（L4 所有・旧パネル描画の撤去・旧幾何メソッドは休眠残置）、`VoiceMessages.java`（`scanConfirm` 2 パス書換え）、`MediaUploadClient`（生成カウンタ）、`mixins.json`＋テスト | 遷移・所有権・復元・描画/キー/マウス配線・接続世代 | L1, L2（L3 と並列可） |
| **L5 ClientBot 検証** | `fugu-companion-fabric/src/clientBot/.../UiOverlapWave1BotScenario.java`（新規）、`FuguClientBotMod.java`、`distribution/scripts/real-client-test.ps1` | ローカル模擬・寸法巡回・プローブ・スクショ・report/PASS 条件 | L3/L4 のポート契約（L1/L2 純ロジック） |
| **L6 証跡・記録** | `docs/audits/2026-12-20-B-296-*` | 検証記録・Visual QA・証跡整理・未実施明記 | L5 |

- L1・L2・L3 を並列（ember-max×3）、L4 を L1/L2 完了後に実施、L5 を並列、L6 を最後。
- 他レーン（B-277, B-287）と `fugu-companion-fabric`/`fugu-companion-client` が重複するため、Phase 1 で両 worktree の差分を read-only 確認しファイル単位で調整。`FuguClientBotMod.java`・`real-client-test.ps1`・`mixins.json` は L4/L5 の単独所有を原則とする。

## 11. 完了条件（追補反映）

1. 文書静的監査の判定と、承認された個別パス・着工の別確認を記録。
2. L1〜L4 単体テスト PASS・`compileClientBotJava` PASS、`docs/audits/2026-12-20-B-296-unit-tests.txt` 保存（既知 `PetBackAccessoryGeometryTest` は main 既存確認）。
3. 独立パトロール 4 班（実装後）P0/P1=0。
4. `ui-overlap-wave1` 実クライアント 2 Run 連続 PASS（同一候補 JAR・寸法巡回 1 Run 内）・`fuguErrors=0`・Companion ゲート・SHA 復元一致・証跡保存（`docs/audits/2026-12-20-B-296-evidence/`・UTF-8・report.json/summary/screenshots/logs）・Visual QA PASS。
5. 未試験を明記。統合・CLOSEDは証跡と対象を別々に確認し、別承認。文書返却だけで更新・統合しない。

---

## 12. 再パトロール（2 巡目）指摘の確定 — 本節は §1〜§11 に優先する

P1は表のA 3・B 6・C 3・D 2の合計14件（班別延べ）。旧集計13件に対応する重複控除の根拠は示されないため、14件とする。

### 12.1 音声専用画面のタイムアウト・状態・保留（RA-01/02/04/05/06/08・RB-01/02/03/06/11）

- タイムアウト: アップロード待ちの処理期限と、publish直前に始まる投稿確認窓は別。5秒・遅延監視60秒は既存確認の参考値。送出結果がないSENDINGとSEND_RECHECKINGの期限超過はいずれもSEND_UNKNOWNに移り、再確認・保留閉鎖に進める。待機中に戻るを拒むなら画面内に理由を出す。失効・画面遷移・UNKNOWN移行後のアップロード完了から新規publishを始めない。既に送出済みの取消は保証しない。 変換にも独立した有限期限を設け、超過時は理由を表示。停止済みローカルデータは自動送信・破棄せず、明示取消か同じ接続・worldでの安全な保留退出を選べる。退出時は旧変換コールバックを失効させ、再開は所有権のあるデータだけを対象にする。
- **保留セッション**: 保留クリップの所有権を状態・確認watchと分離し、同じ接続・world・同じ送信操作に限り保持。watch失効はUNKNOWN。明示の状態再確認は同一操作の確認のみで、再送・破棄・追加アップロードにはならない。遅い権威結果がSENTなら保持を終了し、NOT_SENTなら次回の明示再オープンでPREVIEWを表示しデータを保持。古い・不明・相反結果はUNKNOWN。切断・world変更・強制終了ではローカルの保持を終え、送信結果の確定や遠隔削除とは扱わない。
- **閉鎖処理**: CloseReasonで理由を分け、全終端でマイクや試聴ハンドルを適切に停止・解放し、古い音声操作から画面を復活させない。チャット復帰トークンと音声操作世代を分離する。正常な同一接続・同一worldで、起点の専用画面から明示作成した復帰先チャット1個だけに一度だけ復元する。RETURN_TO_CHAT、SENT_RETURN、HOLD_CLOSE、DISCARD_CLOSE がその条件で戻る場合に限る。切断・world変更・別画面・宛先または世代不一致では復元しない。他画面や遅い結果は復帰を起こさない。
- **初回init**: 所有者がいない古いクリップだけを防御破棄する。保留中のクリップと、保留中のNOT_SENT確定後のPREVIEW引継データは、所有権が有効なら破棄しない。resizeでは破棄を一切起こさない。
- **STARTING 取消（RB-06）**: 録音開始時の generation（`startGen`）を捕捉し、取消・Esc/戻るでは ops/SEND 系世代を無効化したうえで `queueRecorderDiscardUpTo(startGen)` を実行する。既存 `cancelRecording` の流用は禁止。同一世代でないコールバックは `SESSION.start` を復活させない。
- **PREVIEW_PLAYING（RA-04）**: 試聴開始成功→`PREVIEW_PLAYING`、失敗は `PREVIEW` のまま画面内「再生できません」。自然終了/停止→`PREVIEW`。試聴中の送信は再生停止→`SENDING`、試聴中の破棄は再生停止→`DISCARD_CONFIRM`。`DISCARD_CONFIRM` の「やめる」は再生停止後の `PREVIEW` に戻る（PLAYING に戻さない）。
- **`layoutInsufficient` 時の許可操作（RA-05）**: 録音開始・再録音=不可／停止=可／送信・再送=不可／試聴=不可／状態を再確認=可／保留して閉じる=可／破棄確認・戻る=可。寸法復帰で元状態の操作を戻す（録音中範囲外は録音だけ停止し `PREVIEW` 維持、送信・破棄しない）。
- **IME・画面ID・操作**: 未確定IMEを持ち越さず、確定済み本文とカーソル・選択・スクロールを復元対象にする。音声操作のscreenInstanceId確認と復帰トークンの照合は別。アンカーを論理寸法にクランプし、↑↓はフォーカス移動、ホイール/PageUp/Downはスクロール。試聴中の戻るは再生停止→破棄確認。専用画面はpauseしない。

### 12.2 状態所有権・resolve・tick 駆動・送信ポート（RB-04/05/09/10）

- **単一所有権（RB-05）**: 専用音声画面の状態正本は `VoiceMessageScreenModel.resolve(VoiceSignals)` とする。既存 `ChatVoiceUi` の静的状態（`SESSION`/`pendingConfirm*`/`ENCODING`/`SENDING`/`previewOgg` 等）はアダプタへ閉じ込め、画面ハンドラは `resolve` が許可した操作のみ実行する。信号は `session存在`・`heldUnknown`・`pendingConfirm`・`timedOut`・`sending`・`encoding`・`encodingError`・`lastSendError`・`previewOgg有無`・`playing`・`loading`・`layoutInsufficient`・世代整合 を必須とし、`PREVIEW_PLAYING`/`SEND_FAILED` も導出可能にする。【§15/§16 で `timedOut` は廃止し `heldUnknown` へ統合、世代は接続/world と操作に分割】
- **tick 駆動（RB-05）**: 30 秒自動停止・確認 watch・タイムアウトは既存 `END_CLIENT_TICK` の `ChatVoiceUi.tick`（画面非依存）を維持。画面描画は参照・入力のみ。
- **送信結果判定**: SENTは当該接続・world・操作IDに紐付く権威ある完了、NOT_SENTは同一操作が受理・確定されていないことを権威側が確定した場合（または送信前の確実なローカル拒否）のみ。一般的なチャット履歴の成功/拒否行、照合キー不足、相反、期限切れ、通信失敗、旧結果はUNKNOWN。現行経路で権威結果を取得できない場合はUNKNOWNを維持し、再送・破棄は開けない。B-296で結果照会APIを追加せず、再確認で実送信・外部要求を行わない。
- **カウンタ・fake 規約（RB-09/10）**: `MediaUploadClient` 生成カウンタはコンストラクタ、`/media voice` 送信カウンタは publish 専用 `runCommand`（既定 OFF の静的カウンタ、L4 所有）に置く。テスト時の主保証は「画面へテスト SendPort を注入し本番 SendPort を一切経由しない」こと。fake コールバックはクライアントスレッド保証（`client.execute`）。`tell()` の振り分け: 画面内表示へ置換するもの（マイク開始失敗・空録音・送信失敗・タイムアウト・拒否・再生失敗）と、履歴に残す結果通知（送信完了の 1 行）を分ける（詳細表は L4 実装時に `VoiceMessageScreenModel` の付随表として作成）。

### 12.3 絵文字候補の確定数式・2 軸解決（RA-03/08・RC-02/03/05）

- **ピッカー幾何（RC-02/RA-03）**: 既存オフセット（searchBox +22、recentWell +49、gridWell +88、grid +90）を再利用する。`availableHeight = anchorBottom - 4`。`panelHeight = min(190, availableHeight)`。**無効条件は `availableHeight < 120`**（1 行時パネル下端 +114＋余白 6）。可視行数 `min(4, (panelHeight - 98) / 22)`、利用可能グリッド高 `= panelHeight - 88 - 6`。
- **2軸の共有解決**: 現在本文・寸法・可視候補を入力とし、ピッカーと候補の有効性/可視領域を別々に出す。手動パレットでもバニラ候補との重なり、または競合を判定できない場合は安全側で抑止。
- **無効化**: 描画だけでなく、編集・resizeと各入力イベントの配線の入口でも最新状態を再解決。no-fit/競合時に検索フォーカスを冪等に解除して本文へ戻し、次描画まで隠れた領域が入力を取らない。
- **単一入力所有者**: バニラ候補の領域・候補キーが優先（Enter/Tab/↑↓、該当領域のhover/scroll/click）。別の入力源が同じイベントを二重消費しない。不可視・no-fitは非消費。非競合のパレット操作、Shift+Enter、Ctrl+Vは不変。重なりと再描画前の入力を別ケースで検証。

### 12.4 HUD ゲート・状態分離の確定（RC-01/04/06/07/08/09・RD-08）

- **CombatStudio 停止条件（RC-01）**: `CombatStudioOverlay` 自身の停止条件は **`hud.isHidden()` のみ**（現行維持、Screen 判定なし）。cut-in の進行は `CombatStudioController.tick`（`END_CLIENT_TICK` 系）で `CombatMotionRuntime.tick` ではない。`replaceElement` ラッパは既存 `!hasOpenScreen` 条件を維持。
- **Combat 描画側の残存副作用（RC-04）**: `renderSkillBarAt`・`renderTargetBarAt` 内の `recordCooldownTransition`・`firstSeen` 記録・空スロット tracking clear を tick 側へ移し、描画・プレビューは前進させない（live フラグで分離しプレビューは純描画）。
- **ready 音の抑止述語（RC-06）**: 共通ゲートと同一の blocked 述語（Screen/F1/cut-in/外部抑止）で判定する。遷移は消費時点で判定し後追い再生しない。
- **MapNav 移設（RC-07）**: `renderAt` から `handleArrival` 呼出を削除し `MapClientMod.onClientTick` 専用とする。Screen 中は cancel 送信・到着フラグ消費のみ行い toast は表示しない（復帰時再表示しない）。
- **Money tick**: END_CLIENT_TICKの通常20Hzで間隔の目安は50ms。停止や負荷で延び得るため、50msを最大と断定せず絶対期限を維持し、古い表示を復帰時に再発火させない。
- **プローブ**: 指定対象のゲート分岐にあるallow/blockの観測点をIDごとに明記し、休止状態・例外は不適用とその理由を整理。計数は描画・音・入力そのものを証明しない。対応する描画観測や操作結果を別記。

### 12.5 検証・証跡・旧シナリオ（RD-02/03/05/06/07/10）

- **既存回帰の扱い**: 旧chat-voice-uiはB-261側の履歴・回帰資産として温存し、B-296の合格根拠に数えない。旧テスト削除・退役は同等範囲の確認と別承認が揃うまで行わない。B-261のライブ2-Botを今回の検証に代用せず、起動・実送信もしない。
- 配置とロードの照合: summary.jsonに配置先・HEAD・候補JAR SHA・run ID、report.jsonに実効GameDirと実際のロード元・実測SHAを記録し結び付ける。起動引数で渡しただけの値では代替しない。不一致・不明は実機PASSとしない。
- **CD 遷移の注入（RD-05）**: 既定 OFF のテスト用公開フックを追加するか、実スキル使用手順で遷移を起こすかを Phase 1 で確定（どちらも可、検証記録に明記）。
- **シナリオ予算（RD-06）**: 600 秒の根拠を Phase 1 でステップ予算として見積もり、超過見込みなら HUD 対を別シナリオ `ui-overlap-hud` に分割、または `real-client-test.ps1` の当該シナリオのみ TimeoutSec を根拠付きで延長する。
- **証跡コピー（RD-07）**: `distribution/spikes/evidence/real-client/<runId>-<Scenario>` から `docs/audits/2026-12-20-B-296-evidence/real-client-run1|2/` へ L6 がコピーする手順を完了条件に含める。
- **最小寸法境界**: report.jsonに319×240・320×239は録音開始拒否、320×240も実効操作面が成立するときに限り開始可として記録。サイズ不足でも安全な退出、録音中の停止と未送信保持を別々に確認する。

### 12.6 旧稿の一括無効（RA-07・RD-09）

- §9 の有効節以外は**参照のみで実装に使わない**（計画書旧 §2・§4・§5・§6、設計メモ旧 §2 本文・§4.3（`VoiceUiLayout` anchored パネル）・§4.4（同一画面排他）・§5 の CommandSuggestions Y 追従必須・§6 を含む）。追補・改訂仕様に矛盾する記述はすべて無効。

### 12.7 レーン所有権の確定（RD-01・RB-08/09）

- **`FuguCompanionClient.java` は L4 の単独所有**とする。L3 は新規 `FuguHudStateTicker`（クライアント tick 登録を自前の `register()` で完結）を作成して HUD 状態更新の移設を行い、`FuguCompanionClient.java` を**編集しない**。`MapClientMod.java` は L3 の単独所有（L4 は触らない）。
- L4 が `FuguCompanionClient.java` に接続世代・画面閉鎖・`FuguHudStateTicker.register()` 呼び出しを追加する。
- B-296では旧ChatVoiceUiBotScenarioの退役を要求しない。新試験のカウンタとテストポートはL4、シナリオはL5の候補。変更には対象ごとの別承認が要る。
- 実装順: L1・L2・L3 並列 → L4（L1/L2 完了後、L3 と並列可）→ L5 → L6。Phase 1 で B-277/B-287 の worktree 差分を read-only 確認（対象: `FuguCompanionClient.java`・`mixins.json`・`FuguClientBotMod.java`・`real-client-test.ps1`・Chat/voice 系）。
- **main 統合**は merge リース取得＋`check-main-clean` を前提とし、ユーザー指示のみで省略しない。
- 実装・試験・統合・CLOSEDはそれぞれ別承認。Dotの静的文書判定と、承認後に実装・試験・証跡検査を行う順序を分離する。

---

## 13. 指揮官追補 3（R3 パトロール反映・2026-12-20）— 本節は §1〜§12 に優先

対象: Dot R3 修正版（`fa4587f5`）へのパトロール 4 班（[2026-12-20-B-296-plan-patrol-4-r3.md](2026-12-20-B-296-plan-patrol-4-r3.md)）の P0×1・P1×24・主要 P2 と、ユーザー回答（2026-12-20 質問ツール）。

### 13.0 ユーザー確定（追加）
| 論点 | 確定 |
|---|---|
| 本番の送信成功判定（PB3-01） | **B-261 の厳密チャット行照合を権威完了として扱う**。当該アップロードの assetId に完全一致する送信完了行（`[ボイス]` 行＋RunCommand `media voice show <assetId>`、`VoiceMessages.java:96-105`）を SENT とする。汎用・照合不能な行や照合キー不足・矛盾・期限切れ・旧結果は UNKNOWN 維持。Dot 修正版の「一般のチャット行では確定しない」は「照合不能な行では確定しない。当該 assetId に完全一致する完了行は権威結果」と読み替える（再監査で文言確認） |
| 旧 chat-voice-ui | **休眠資産として残置**（`VoiceUiLayout` 旧パネル幾何・旧テスト・旧 `ChatVoiceUiBotScenario` はコンパイル保全のため残し、本番経路から撤去・実行しない。B-296 の合格根拠にしない。削除・退役は別承認） |
| 進め方 | 追補 3 → 再パトロール → Dot 再監査 |
| 実装・検証の承認範囲 | **Dot 再監査 GO 後に L1〜L3 並列で実装＋単体テスト＋検証スロット（slot-2/3）でのローカル実クライアント検証まで**。実マイク・実投稿・実 Discord/API・実 MediaGateway 送信・本番・`pins.json`・本番 DB は別承認。main 統合は merge リース＋完了報告後 |

- 追補 §1 の各項目はユーザー確定。§13 の数値（320×240・120/190/98・5 秒/60 秒・25 秒・600 秒 等）は本節で確定する設計値。

### 13.1 音声専用画面の状態機械・契約（PA3-01〜06/08/11・PB3-01/03/04/06・PC3-07/12・PD3-09/10/17/18）

- **送信結果の判定（PB3-01 確定）**:
  - **SENT**: 当該アップロードの assetId に完全一致する送信完了行（`VoiceMessages` の `[ボイス]` 行＋`media voice show <assetId>`）。確認は既存の受信済みチャット履歴の走査のみ（追加の外部要求なし）。
  - **NOT_SENT**: ①送信前の確実なローカル拒否（プレビューなし・assetId 空・接続 null でコマンド未投入・候補 0）、②Gateway アップロードの HTTP 明示拒否（4xx・`ok:false`、publish 未実行）、③同一 operationId/assetId に紐付くと確定できる拒否。拒否文（`VoiceMessages.java:125-127`）は assetId 照合が無いため単独では NOT_SENT にせず UNKNOWN 維持。
  - **UNKNOWN**: 上記以外（HTTP 5xx・タイムアウト・IO 例外・トークン空・アップロード成功後の publish コマンド未投入・確認窓超過・矛盾・旧結果）。UNKNOWN 中は再送・破棄不可、再確認は受信履歴の再走査のみ（即時）で、見つからなければ UNKNOWN のまま。出口は「保留して閉じる」（二段確認）・切断・world 変更。
  - **SENDING の期間**: アップロード成功＋publish コマンド投入成功から、確認完了行検出（SENT）または確認窓超過（UNKNOWN）まで。同期成功応答が無いためアップロード成功時点では SENT としない。
  - 本番アダプタの分類表（`onSendFinished` 各分岐 → SENT/NOT_SENT/UNKNOWN）を L4 の単体テスト対象にする。
- **SEND_FAILED（PA3-01）**: 「エラー表示付き PREVIEW」として扱い、試聴・再録音・破棄・再送（新操作 ID で SENDING）を許可。`DISCARD_CONFIRM` の「やめる」は元状態（SEND_FAILED なら SEND_FAILED、PREVIEW なら PREVIEW、PREVIEW_PLAYING から来た場合は再生停止後の PREVIEW）へ戻す。
- **resolve の優先順位・確認状態・世代不一致（PA3-02）**:
  - 信号優先順位（上から）: ①世代不一致/切断 → `TERMINATED`（画面は描画しない・IDLE を返さない）、②`sending` → `SENDING`、③`rechecking` → `SEND_RECHECKING`、④`heldUnknown || timedOut`（再確認待ち）→ `SEND_UNKNOWN`、⑤`encoding` → `ENCODING`、⑥`lastSendError`（NOT_SENT）→ `SEND_FAILED`、⑦`starting` → `STARTING`、⑧`recording` → `RECORDING`、⑨`playing` → `PREVIEW_PLAYING`、⑩`previewOgg` あり → `PREVIEW`、⑪それ以外 → `IDLE`。`sending` は期限超過時に `timedOut=true`＋`sending=false` へ更新する。【§14.1/§15.1 で優先順位・信号表を改訂（`timedOut` は `heldUnknown` に統合、`sending` は送信受理で true）】
  - `DISCARD_CONFIRM`・`HOLD_CONFIRM` は画面ローカル overlay（戻り状態を保持）とし、resolve の基本状態に含めない。
  - `encodingError` は録音開始・画面終端でクリア。`lastSendError` は再送・録音開始・破棄でクリア。
- **操作 ID・送信ポート契約（PA3-03）**: `VoiceSendPort.send(operationId, payload, callback)`／`query(operationId)`。operationId は操作ごとに発行（**再送＝新 ID**、**再確認・保留再オープン＝同一 ID**）。結果型 `SendResult { SENT, NOT_SENT, UNKNOWN }`／`QueryResult { SENT, NOT_SENT, UNKNOWN }`。遅い結果は同一 operationId・同一世代かつ画面が開いているときだけ基本状態へ反映し、画面クローズ後は保留セッションの状態更新のみ（画面を復活させない）。
- **保留再オープン・watch（PA3-04）**: 再オープン時の表示は確認済み状態により `SEND_UNKNOWN` または `PREVIEW`（NOT_SENT 確定後）。確認 watch は同一接続・同一 world の間、保持終了（SENT 確定・明示破棄・切断・world 変更）まで継続し、再オープン後も同じ operationId で再確認可能。
- **ENCODING 期限超過（PA3-05）**: 変換は有限期限（5 秒）で打ち切り、未送信データなしとして `IDLE` へ戻す（画面内「録音を変換できませんでした」）。ENCODING からの保留退出は行わない。
- **CloseReason 全終端表（PA3-06・PB3-03）**: 復帰意図 `RETURN_TO_CHAT`／`SENT_RETURN`／`HOLD_CLOSE`／`DISCARD_CLOSE` と、外部終端 `DISCONNECT`／`WORLD_CHANGE`／`OTHER_SCREEN`／`FORCED` を別 enum にする。
  - 復帰意図（専用画面 → チャット）: マイク・試聴を停止し、復帰トークンを作成（呼出直後に同期 `setScreen(new ChatScreen)`、未消費なら破棄する one-shot）。クリップは `HOLD_CLOSE`=保持、`SENT_RETURN`=消去、`RETURN_TO_CHAT`/`DISCARD_CLOSE`=未送信なし/破棄。
  - 外部終端（専用画面のまま）: マイク・試聴停止、復帰トークン破棄、下書きスナップショット破棄。クリップは `DISCONNECT`/`WORLD_CHANGE`=ローカル保持終了、`OTHER_SCREEN`=保留所有権のみ維持、`FORCED`=破棄。
  - **チャット側 `onChatRemoved`（チャットを Esc 等で閉じる）**: 保留クリップは破棄しない。未消費の復帰トークンは破棄。チャット側試聴は停止。
  - 下書きスナップショットは復帰トークンにのみ紐付け、外部終端・別画面遷移では破棄して次回チャットへ持ち越さない。
- **復帰トークン（PB3-04・PA3-07）**: アダプタ static（client スレッドのみ）。専用画面の close 処理が `setScreen(new ChatScreen)` を同期的に呼び、その直後に未消費なら破棄。消費は `ChatScreenMixin` の init 連鎖末尾 `ChatVoiceUi.onChatInit` で 1 回だけ。条件は同一接続世代・同一 world 世代（新設 static カウンタ。`FuguCompanionClient.java:240` DISCONNECT・`:318` LEVEL で加算、L4 追加）・起点専用画面 ID 一致・直後に作成された ChatScreen。別画面・別チャット init が先に来た場合は破棄。
- **タイムアウト値・開始点（PA3-08）**: 送信確認窓 5 秒（`ChatVoiceUi:778`）→遅延監視 60 秒（`:849`）、開始点は SENDING 開始（publish コマンド投入完了）。期限超過で `timedOut=true`・`SENDING→SEND_UNKNOWN`。再確認窓 5 秒（`SEND_RECHECKING`）。ENCODING 期限 5 秒。録音自動停止 30 秒は既存維持。【§15/§16 で `timedOut` 廃止・`heldUnknown` 統合、再確認は同期即時で窓なし、確認窓は publish 投入成功後から 5 秒】
- **確認画面の初期フォーカス（PA3-11）**: `DISCARD_CONFIRM`／`HOLD_CONFIRM` は常に「やめる」を初期フォーカス。遷移時は許可リストで index をクランプ。
- **最小寸法の判定式・巡回寸法（PD3-09/10）**: 論理寸法で定義。`canStartRecording = logicalWidth >= 320 && logicalHeight >= 240 && 録音開始ボタンがスクロール后在可視域に収まりヒット可能`（`computeLayout` 由来）。巡回: **319×240 拒否・320×239 拒否・320×240 条件付可（実効操作面成立時）・321×241 可・542×360 可・640×360 可**。report に論理・物理・guiScale を併記（320×240 論理＝640×480 物理@scale2）。

### 13.2 絵文字候補・HUD・Combat の確定（PA3-09・PC3-01〜13・PD3-07）

- **2 軸解決の一本化（PA3-09・PC3-07）**: §6 の単一 enum は廃止し、`EmojiResolution(pickerValid, pickerVisibleRows, autocompleteState, autocompleteRows)` に一本化する（§12.3 の数式が正）。旧 §6・旧命令文は参照のみ。
- **バニラ候補の領域判定（PC3-01・PB3-05）**: Phase 1 の `javap` で `ChatScreen.commandSuggestions` フィールド・`CommandSuggestions.isVisible()`・`SuggestionsList.rect` 到達可否を確認し、L4 の範囲に accessor を追加する。**rect が取れない場合は boolean 保守方式**を採用: バニラ候補が可視または判定不能なら競合とみなし、Fugu オートコンプリートは描画・入力とも無効、手動ピッカーはパネル描画を残しつつ入力（キー・スクロール・クリック）を全面抑止して検索フォーカスを解除（`pickerOpen` は維持し、バニラ消失後の入口再解決で操作復帰）。rect が取れる場合は矩形交差で判定し非競合ならピッカー操作可。
- **入口再解決時の Y（PC3-02）**: `resolveEmojiState` 冒頭で `ChatMultilineText.visibleRows/widgetY` から `inputTopY` を純計算する（`getY()` の陳値に依存しない）。
- **無効化（PC3-03）**: no-fit/競合時は既存 `setPickerOpen(false)` 相当（冪等・検索フォーカス解除・メイン入力へ復帰・searchBox 非表示）を実行し、入口で `return false`（キー/スクロール/クリック非消費）。検索語・スクロール位置は破棄する。
- **バニラ優先の射程（PC3-04）**: バニラ候補が可視/判定不能の間は `ChatInputEnhancements.moveVertically` の Up/Down を含め Fugu 側候補キーを一切消費しない（複数行 `/` 入力中の行移動無効を受容。Shift+Enter・Ctrl+V は不変）。`ChatScreenMixin` のキー処理で `ChatInputEnhancements` の Up/Down 分岐前にガードを置く。
- **searchBox 矩形（PC3-10）**: 入口解決時に `searchBox.setRectangle` を同期する（描画時のみ更新しない）。`setPickerOpenForTest` も解決を通す。
- **Combat プレビュー純描画（PC3-05）**: `renderSkillBarAt`・`renderTargetBarAt` へ明示 `live` 引数を追加（`CombatHudLayoutScreen` のプレビューは live=false）。遷移記録・初見記録・空スロット clear・tracking reset・対象 HP アニメは tick 側（`advanceLiveState`）でのみ前進し、描画・プレビューは純描画（プレビューは現在値直描き）。
- **プローブ（PC3-06・PD3-07・PC3-08）**: L3 完了条件に「15 HUD の ID 別表（ゲート分岐の置き場所・活性化手順・休止/例外の不適用理由・描画観測方法）」を追加。プローブは live 入口のラッパ単一チョークポイントのみ（`renderAt`/preview・`OnboardingRenderGuards` 内側・`isCutinHidingOtherHud` 内側には置かない）。休止 HUD は「不適用（理由）」と記録し、描画・音・入力はスクショ/状態読取で別途観測。CombatStudio は専用分岐 `studioAllowLiveHud(client)`（`!hud.isHidden()` のみ）で、プローブは内容無し判定の後段。
- **CombatStudio・各種（PC3-12/13）**: 非 studio の actor cut-in は時刻サンプリング、`CombatMotionRuntime.tick` は prune のみ。Ashvald trail は snap 許容。Jukebox は「ゲート前更新＋0.25 秒 clamp」を推奨明記。
- **MapNav toast（PC3-09）**: cancel 送信＋フラグ消費は常時、toast は共通 blocked 述語（Screen/F1/cut-in/外部抑止）のとき出さない（統一）。
- **Money 期限（PC3-11）**: 「絶対期限」は表示行の期限（flush 時点から）。保留中マージ期限（80ms）は別。ticker 常時稼働で実害小さい。
- **細部（PA3-12）**: `tell()` 振り分け表と §7 対象外 HUD 棚卸しを L3/L4 完了条件に追加。`FuguHudStateTicker.register()` は冪等。試聴中 resize は再生継続。音声入口はマウス操作前提。

### 13.3 検証・証跡・承認ゲート（PD3-01〜05/08/11〜16/19）

- **run ID 一本化（PD3-01）**: 検証実行ごとに正規 run ID を 1 本化（op-lock の `New-FuguRunId` とは別）。全シナリオ起動引数へ `-Dfugu.bot.runId=$runId` を渡し、summary（PS）と report（bot）双方に記録。証跡コピー時は manifest に元 run ID を保持。
- **候補成果物の定義（PD3-02）**: 実ロード元を `FabricLoader` の mod origin から取得。JAR は SHA-256、ディレクトリはソート済み相対パス＋各ファイル SHA の内容ハッシュ。Gradle ソース実行では実効 classpath エントリ一覧を「候補」として同様に記録。summary に「候補（実行前スナップショット）」と「実ロード元（実行時取得）」を分けて記録し照合する。起動引数の値で代替しない。
- **描画矩形の観測（PD3-04）**: L4 にテスト用フック（テストモードで render/hit/focus が実際に使った矩形を返す `VoiceMessageScreen.lastLayoutForTest()` 等）を追加。PASS 条件は「layout 矩形一致（描画/ヒット/フォーカスが同一 `computeLayout` 由来）＋中心/外側クリック実測＋フォーカス移動実測＋スクショ Visual QA」。
- **寸法定義（PD3-05）**: すべて論理寸法（`getGuiScaledWidth/Height`）。物理＝論理×guiScale。report に論理・物理・guiScale を併記。
- **設定要約・識別子（PD3-08）**: summary に options.txt の guiScale・論理/物理寸法・resourcePacks・描画距離、対象 properties 一覧＋SHA-256、Companion/プラグイン版を記載。実行前に run-bot 設定を正規化。識別子は slot 名＋相対パス、ボット名 `fugubot1` のみ許可。UUID・assetId・チャット本文・絶対ユーザーパスは除外。
- **2 Run 照合ゲート（PD3-11）**: L6 で run1/run2 の summary を比較（HEAD・候補/実ロード SHA・guiScale・設定ハッシュ・manifest）。不一致は FAIL。
- **fuguErrors=0（PD3-12）**: bot カウンタ・クライアントログ走査・サーバーログ走査の 3 系統別件数を記録し既知除外を明記。
- **summary/report 所有者（PD3-13）**: summary は PS 単一所有、report は bot 単一所有（bot の summary 書き込みは廃止・別名化）。PS summary に `startedAt`・`runId` を追加。
- **600 秒予算（PD3-06）**: L5 着手前にステップ予算表を作成し、超過見込みなら `ui-overlap-hud` 分割または当該シナリオの TimeoutSec 延長を先に決定。bot 側 HARD_TIMEOUT は PS 側より短くし report を残す。
- **旧回帰資産（PD3-03・PB3-02・RB-08）**: `VoiceUiLayout` の旧パネル幾何・旧テストパネル部・旧 `ChatVoiceUiBotScenario` は**休眠資産として残置**（コンパイル保全、本番経路から撤去・B-296 では実行しない・合格根拠にしない）。削除・退役は別承認。L4 は旧シナリオが参照するテストフック（`ChatVoiceUi` の `*ForTest`・`onDisconnect` 等）を壊さない。`VoiceUiLayout.java` は L4 所有。
- **レーン（PD3-18/19）**: L5 は L3/L4 のポート interface 凍結後に着手し、シナリオ本体は L4 完了後。他レーン競合は Phase 1 で `git worktree list`＋`fugu-coord status`＋対象 5 ファイル（`FuguCompanionClient.java`, `mixins.json`, `FuguClientBotMod.java`, `real-client-test.ps1`, Chat/voice 系）の差分を read-only 確認し、B-296 のファイル所有を優先して調整・記録。
- **承認ゲート表（PD3-16）**:
  - **G0 文書監査**: Dot 監査（追補 3 反映後に再提出）。記録: `docs/audits/2026-12-20-B-296-plan-audit.md`。
  - **G1 着工**: ユーザー回答（2026-12-20）により「再監査 GO 後に実装＋ローカル検証まで」承認済み。
  - **G2 実装・単体テスト**: L1〜L4＋単体 PASS。記録: `docs/audits/2026-12-20-B-296-unit-tests.txt`。
  - **G3 独立パトロール（実装後）**: P0/P1=0。
  - **G4 ローカル実クライアント検証**: 検証スロット（slot-2/3）・`-RequireCompanion`・2 Run 連続 PASS・Visual QA。G1 に含む。
  - **G5 main 統合**: merge リース＋`check-main-clean`＋完了報告後に実施。
  - **G6 本番・実マイク・実投稿・Discord/API・実 MediaGateway 送信**: 別承認。
  - ユーザー実機手触り確認（`USER-REAL-CLIENT-TEST-CHECKLIST.md`）は G4 後の別項目。
- **§9 有効節の限定（PD3-14）**: 旧 §4 は §4.1/§4.2 のアンカー骨子のみ有効。§4.3/§4.4 は無効（§12.6）。
- **監査記録・基準 main（PD3-15）**: 冒頭に監査記録節（受付 `68cb0fb8…` R1 改訂版返却、受付 `5197da4d…` R3 全文修正版、対象 HEAD、判定）を追加。基準 main は現行 `1aecd8f1`、起草時基準（`a6b52bdc`/`82f1d532`）は「起草時」と明示。
- **旧記録の注記（PA3-12・PD3-20）**: 2 巡目記録の旧要約は現行 §12・§13 が優先。`并列` → `並列`。旧稿の無効節は節頭に【無効・参照のみ】を付す。

### 13.4 実装順・完了条件の更新
- 実装順は L1・L2・L3 並列 → L4 → L5 → L6（L3 は `FuguHudStateTicker` で完結し `FuguCompanionClient.java` を編集しない。`VoiceUiLayout.java` は L4 所有）。
- L1 完了条件に「`tell()` 振り分け表」、L3 完了条件に「15 HUD ID 別表・対象外 HUD 棚卸し」、L5 完了条件に「ステップ予算表・run ID/候補/実ロード取得・summary/report 所有者分離」を追加。
- 完了条件は §11 のとおり＋§13 の確定事項を反映。実装着手は Dot 再監査 GO 後（G0 → G1 は取得済み）。

---

## 14. 指揮官追補 3.1（R3 再パトロール反映・2026-12-20）— 本節は §1〜§13 に優先

対象: 追補 3 への再パトロール 4 班（A: RA4-01〜08 / B: RB4-01〜06 / C: RC4-01〜08 / D: RD4-01〜16）。P0 なし・P1 計 16 件を以下で確定する。

### 14.1 送信結果判定・resolve・時間契約（RA4-01/02/03/06・RB4-01/02/05/06）

- **NOT_SENT / UNKNOWN の再定義（RA4-02・RB4-01/02）**:
  - **NOT_SENT（`SEND_FAILED`）**: **アップロードが完了せず publish コマンドを一度も投入していないと確定できる全事象** — 送信前ローカル拒否（プレビューなし・接続 null・候補なし）、トークン取得失敗、HTTP 4xx/5xx、タイムアウト、IO 例外、`ok:true` だが assetId 空、取消（cancelled）、publish 未投入が確定した失敗。**HTTP ステータス（4xx/5xx）の区別は不要**（`UploadResult` に `httpStatus` は追加しない。§13.1 の「4xx→NOT_SENT／5xx→UNKNOWN」を撤回）。
  - **UNKNOWN（`SEND_UNKNOWN`）**: **publish コマンドを投入した後、成否が確定しない状態** — 投入成功〜確認窓超過、投入したか不明な例外、publish 後の拒否行（assetId 照合なしで同一操作と確定できない）、矛盾・旧結果。
  - **SENT**: assetId 完全一致の完了行（`[ボイス]` 行＋`media voice show <assetId>`）。完了行と拒否行が共存する場合は SENT 優先。走査は既存アンカー以降（trim 時の既存 fallback を含む）。
  - **publish 投入の boolean 化（RB4-05）**: コマンド投入を「接続確認＋例外捕捉つき boolean」にし、**投入成功を返してから確認窓（5 秒）を開始**する。未投入が確実なら NOT_SENT、投入成否が不明な例外なら UNKNOWN。
  - **発生源 enum（RB4-02）**: 送信スレッド側で `SendOutcome { NO_PREVIEW, NO_CANDIDATE, TOKEN_EMPTY, UPLOAD_REJECTED, UPLOAD_IO_ERROR, UPLOAD_OK_EMPTY_ID, PUBLISH_NOT_INJECTED, PUBLISH_INJECTION_UNKNOWN, CANCELLED, UPLOADED }` を確定してコールバックへ渡し、`onSendFinished` はパラメタからの復元をやめてこの enum で分岐する。文言は位相付き（「ok:true だが assetId 空」「接続 null は送信前チェック」）に統一。
  - **publish 拒否後の閉じ込め（RB4-06）**: 拒否文は assetId 照合なしのため同一操作と確定できず UNKNOWN 維持。クールダウン等で publish が拒否された場合、切断／world 変更／「保留して閉じる」まで再送・破棄不可（現行 B-261 の「再送可」から変わる）。この帰結を仕様として明記する。
- **resolve 信号ライフサイクル（RA4-01）**:
  - **世代の区別**: **接続世代/world 世代の不一致 → `TERMINATED`（閉鎖処理を伴う終端）**。**操作世代の不一致 → 当該コールバック/イベントを無視**（画面状態を変えない）。
  - **信号 set/clear 表**:
    - `starting`: 録音開始要求で true、開始完了/取消/終端で false。
    - `recording`: 開始コールバック成功で true、停止/終端で false。
    - `encoding`: 停止で true、変換完了（成功→previewOgg セット／失敗→encodingError）・5 秒期限・終端で false。
    - `encodingError`: 変換失敗で true、録音開始・終端で false。
    - `previewOgg`: 変換成功で保持、破棄・送信成功・終端で null。
    - `sending`: publish 投入成功で true、SENT 確定／5 秒超過／NOT_SENT 失敗／終端で false。
    - `heldUnknown`: 確認窓 5 秒超過で true。**再確認（同期走査）で NOT_SENT を検出したら `heldUnknown=false` にして PREVIEW へ**。SENT 検出で消去、明示破棄（NOT_SENT 確定後のみ）・切断・world 変更で false。
    - `rechecking`: 同期再走査の実行中のみ true（一瞬の表示状態）。
    - `lastSendError`: NOT_SENT 確定で true、再送・録音開始・破棄・終端で false。
    - `playing`: 試聴開始成功で true、停止・自然終了・失敗・終端で false。`SEND_FAILED` 中の試聴は**副状態**（基本状態は SEND_FAILED のまま、画面が `playing` を参照して試聴中表示・停止操作を出す）。
  - **優先順位（改訂）**: ①接続/world 不一致 → `TERMINATED`、②`sending` → `SENDING`、③`rechecking` → `SEND_RECHECKING`、④`heldUnknown` → `SEND_UNKNOWN`、⑤`encoding` → `ENCODING`、⑥`lastSendError` → `SEND_FAILED`（playing は副状態）、⑦`starting` → `STARTING`、⑧`recording` → `RECORDING`、⑨`playing`（SEND_FAILED 以外）→ `PREVIEW_PLAYING`、⑩`previewOgg` あり → `PREVIEW`、⑪`encodingError` 表示付き → `IDLE`、⑫それ以外 → `IDLE`。
  - **NOT_SENT の行き先一本化**: **直接送信の失敗（NOT_SENT）→ `SEND_FAILED`**、**再確認で NOT_SENT 検出 → `heldUnknown` クリアで `PREVIEW`**（エラーなし）。
- **時間契約（RA4-03）**:
  - `VoiceSendPort.query` は**同期即時**（受信履歴の再走査のみ・外部要求なし）。`SEND_RECHECKING` は同期処理中の一瞬の状態で、**再確認窓 5 秒は設けない**（§13 の記述を撤回）。
  - SENDING の確認窓は **publish 投入成功から 5 秒**。超過時点で `sending=false`・`heldUnknown=true` → `SEND_UNKNOWN`。
  - 遅延監視 60 秒: 同一接続・world で `heldUnknown` の間は継続。受動的に受信した完了行で SENT を検出した場合、**画面が開いていて同一世代・同一 operationId なら基本状態へ反映して自動復帰（SENT_RETURN）**、画面クローズ後は保留セッションを消去し次回オープン時は IDLE。60 秒満了後も保留の assetId/operationId を保持し、再確認（同期走査）で SENT を検出可能。watch の終了は保持終了（SENT 確定・破棄・切断・world 変更）。
- **ENCODING 中 Esc・upload 総期限（RA4-06）**: ENCODING 中は Esc/戻るを拒否し画面内に理由（「変換中です」）を表示。アップロード総期限は候補ごとの既存タイムアウト合計＋確認窓 5 秒を上限とし、超過時はアップロード未完了＝NOT_SENT（SEND_FAILED）。送信中（SENDING/SEND_RECHECKING）の Esc 拒否は維持。
- **最小寸法（RA4-07）**: 式に「保留中セッションなし」を含める（`IDLE` で保留なしのときのみ録音開始可）。**IDLE 時の初期レイアウト（スクロール 0）で 320×240 の録音開始ボタンが可視・ヒット可能であること**を L1 の完了条件に追加。320×240 はその条件成立時に「可」、未成立なら拒否を report に記録。
- **EmojiResolution 不変条件（RA4-08）**: 無効時は rows=0（§14.3 の型に統合）。

### 14.2 CloseReason 全終端マトリクス・発火定義（RA4-05・RB4-04）

- **単一入口**: `terminateExternal(ExternalCloseReason)` を冪等な単一入口とし、`FuguCompanionClient` の DISCONNECT/LEVEL から呼ぶ。`terminated` フラグで二重終端を防止。`FORCED` は明示呼出専用（通常経路では使わない）。
- **発火定義**: `RETURN_TO_CHAT`=待機/PREVIEW からの戻る（トークン作成）／`SENT_RETURN`=SENT 確定（トークン作成）／`HOLD_CLOSE`=SEND_UNKNOWN から二段確認で保留クローズ（トークン作成・クリップ保持）／`DISCARD_CLOSE`=破棄確認で破棄（トークン作成）／`DISCONNECT`=`FuguCompanionClient` DISCONNECT ハンドラ／`WORLD_CHANGE`=LEVEL ハンドラ／`OTHER_SCREEN`=専用画面 `removed()` が未終端時に呼ばれるフォールバック／`FORCED`=明示強制終了呼出。
- **状態×理由マトリクス**:

| 現在状態 | 復帰4理由 | 外部終端（DISCONNECT/WORLD_CHANGE/OTHER_SCREEN） |
|---|---|---|
| IDLE | 戻る→トークン（クリップなし） | マイク不要・試聴停止・トークン破棄・下書き/入口スナップショット破棄・クリップなし |
| STARTING | 取消→STARTING 取消手順→IDLE→戻る（トークン） | 開始世代無効化＋`queueRecorderDiscardUpTo(startGen)`・下書き破棄 |
| RECORDING | 停止→ENCODING→PREVIEW（同一画面） | 録音停止・PCM 破棄（マイク解放）・下書き破棄 |
| ENCODING | **拒否（理由表示）** | 変換結果失効（世代不一致）・PCM 破棄・下書き破棄 |
| PREVIEW / SEND_FAILED | 戻る→DISCARD_CONFIRM→破棄→トークン／SEND_FAILED は再送可 | 試聴停止・未送信プレビュー破棄・下書き破棄（OTHER_SCREEN も破棄） |
| PREVIEW_PLAYING | 再生停止→DISCARD_CONFIRM（やめる→PREVIEW） | 試聴停止・未送信プレビュー破棄・下書き破棄 |
| SENDING / SEND_RECHECKING | **拒否（理由表示）** | 送信コールバック失効・試聴停止・クリップ破棄（保留扱いにしない）・下書き破棄 |
| SEND_UNKNOWN（heldUnknown） | HOLD_CLOSE のみ（二段確認）／破棄不可 | ローカル保持終了（DISCONNECT/WORLD_CHANGE）／OTHER_SCREEN は保留所有権のみ維持（クリップ保持）・下書き/入口スナップショットは破棄 |
| DISCARD_CONFIRM / HOLD_CONFIRM overlay | やめる→元状態／破棄・保留→トークン | overlay 破棄→元状態の外部終端規則に従う |

- 下書き（入口スナップショット）はアダプタ側の保持欄（`entrySnapshot`）に置き、復帰 4 理由の直後に復帰トークンへ移す。外部終端・トークン未消費破棄時に必ず消去する。
- 抑止中（バニラ競合）の例外: `Escape` はピッカーを閉じる、絵文字ボタンはトグル（閉じる）として扱う。

### 14.3 絵文字 resolver 契約の確定（RA4-04・RB4-03・RC4-01〜04/06/08）

- **原因別の扱い（§13.2 の矛盾解消・一本化）**:
  - **no-fit（実効領域に収まらない）**: **close 補助** ＝ `pickerOpen=false`・検索フォーカス解除・メイン入力へ復帰・検索語/スクロール位置クリア・`searchBox` 非表示。描画・ヒット・キー・スクロール・クリックすべて無効。
  - **バニラ競合（可視または判定不能）**: **suppress 補助** ＝ `pickerOpen` 維持・パネル描画は継続・入力（キー・スクロール・クリック）は全面抑止して false を返す・検索フォーカス解除・`searchBox` は表示維持し unfocus・editable 解除・メイン入力へフォーカス復帰。バニラ消失後の入口再解決で自動復帰（`pickerOpen=true` のまま）。
- **型（RC4-02）**: `EmojiResolution(pickerState【VALID / NO_FIT / VANILLA_SUPPRESSED】, pickerVisibleRows, pickerGeometry, autocompleteState【NONE / VALID / VANILLA_PRIORITY】, autocompleteRows, autocompleteGeometry, inputTopY, anchorBottom)`。不変条件: `pickerState != VALID` なら `pickerVisibleRows == 0`、`autocompleteState != VALID` なら `autocompleteRows == 0`、`autocompleteState == VANILLA_PRIORITY` のとき autocomplete の描画・入力なし。`pickerOpen == false` のときは `pickerState` に関わらず描画しない。
- **純計算と適用（RC4-02/03）**: `resolveEmojiState(...)` は純計算（副作用なし）。副作用（close 補助・suppress 補助・refocus）の適用は**入力入口（init / onAfterSetInitialFocus / edited / key / scroll / click）のみ**。`render` は読取のみで適用を呼ばない。
- **復帰遷移**: 抑止中は `pickerOpen` 分岐の全キー消費をやめ、キー・スクロール・クリックとも false を返す（Escape・絵文字ボタンの例外を除く）。blocked→VALID 復帰時は入力入口冒頭で refocus してから当該イベントを処理する（キー 1 回分は searchBox 側が消費する）。`onAfterSetInitialFocus` は抑止中の再フォーカスをしない。
- **inputTopY 純計算（RC4-05）**: `totalLines = lineCount(input.getValue())`、`lineHeight = screen.getFont().lineHeight`（fallback 9）、`visibleRows`/`widgetY` は `ChatMultilineText` と同一式。resolver 冒頭で純計算し、`ChatInputEnhancements.syncLayout` による実体 `EditBox` の Y/高さも同じ入口で同期する（init 時は未登録 no-op のため純計算値を採用）。
- **rect 取得時の行列（RC4-04）**: キー軸＝バニラ候補が可視または判定不能の boolean で一律 non-consumption（`ChatInputEnhancements.moveVertically` の Up/Down を含む。Escape 例外）。マウス/スクロール/描画軸＝矩形交差時のみピッカーを VANILLA_SUPPRESSED、非交差なら操作可。autocomplete はキー軸と同じ boolean で描画・入力とも無効。ガード具体形は `ChatScreenMixin.onKeyPressed` で Up/Down 時に `ChatInputEnhancements` 呼出をスキップして `ChatEmojiUi.onKeyPressed` へ渡す（抑止・候補無効時は false でバニラへ）。
- **テストフック（RC4-06）**: `setChatInputForTest` は解決適用後の状態を保存、`autocompleteMatchCountForTest` は解決後の可視行数を返す。L5 の assert は入力入口経由の観測に限定。
- **Jukebox（RC4-08）**: dt 更新を extract 冒頭（client null ガード直後）へ移し 0.25 秒 clamp を必須化。`renderPreviewAt` は `updateVisualizerSamples` を進めない純描画。Combat プレビューの CD 静止表示は受容事項。

### 14.4 承認境界・検証・証跡（RD4-01〜16）

- **承認ゲート再整理（RD4-01）**: ユーザー回答（2026-12-20）の「再監査 GO 後に実装＋ローカル検証まで」は **B-296 の L1〜L6 全体（実装・単体テスト・検証スロットでのローカル実クライアント検証・Visual QA まで）** と解釈し G1 に含める。
  - **G0** 文書監査（Dot）→ **G1** 着工＋実装（L1〜L6）＋単体＋ローカル実クライアント検証・Visual QA（ユーザー承認済み）→ **G2** 単体 PASS → **G3** 独立パトロール（実装後）P0/P1=0 → **G4** ローカル実クライアント 2 Run 連続 PASS＋Visual QA → **G5** main 統合（merge リース＋完了報告後）→ **G6** 本番・実マイク・実投稿・Discord/API・実 MediaGateway 送信（別承認）。
- **run ID チャネル（RD4-02）**: 正規チャネルは**環境変数 `FUGU_BOT_RUN_ID`**（全経路で bot JVM まで継承。ピア経路の `-Dfugu.bot.runId` は互換として同値）。`build.gradle.kts` は編集しない。全シナリオ起動で同一 runId になることを L5 で確認。
- **候補・実ロード元（RD4-03/05）**: 対象モジュールは bot が依存する全 Fugu モジュール（`fugu-companion`(fabric), `fugu-companion-client`, `fugu-companion-bridge`, `fugu-contracts`, `fugu-map-core`, `fugu-life-core`, `fugu-tv-core` 等）。実ロード元は「対象 classpath エントリの集合ハッシュ」（JAR=SHA-256、ディレクトリ=内容ハッシュ）。照合は actual ⊆ candidate かつ各エントリ一致、不一致は FAIL。【§15.4/§16.4 で撤回・置換: candidate 対応モジュールは一致必須、単純 subset で合格にしない】候補は実行前スナップショット（全経路で classpath 記録を生成。できない経路は bot 起動直後の記録を候補とし summary に明記）。
- **境界寸法の実測（RD4-04）**: 319×240・320×239・320×240・321×241 は **guiScale 1** で実測（物理＝論理）。542×360・640×360 は guiScale 2。report に要求論理・実測論理（`getGuiScaledWidth/Height`）・物理・guiScale を併記し、要求≠実測なら FAIL（合成 resize を使わない）。
- **fuguErrors 3 系統（RD4-06）**: bot カウンタ／クライアントログ走査（stdout/stderr と client log の Exception/ERROR、所有者 PS、既知除外明記）／サーバーログ走査。3 系統の件数を report/summary に記録し、クライアントログ走査も overallPass に含める。
- **summary/report 所有者（RD4-07）**: **新規 `ui-overlap-wave1` 限定**で report は bot 単一所有・summary は PS 単一所有（既存シナリオの挙動は変更しない）。PS summary は report のパス・SHA-256・pass を参照（report 全体を埋め込まない）。
- **描画/ヒット/フォーカス矩形（RD4-08）**: テストモードのフックは `lastRenderRectForTest()`・`lastHitRectForTest()`・`lastFocusRectForTest()` を別々に公開し、三者一致・外側クリック不発・フォーカス移動を実測。
- **プローブ N/A（RD4-09）**: 休止 HUD は「N/A（理由）」として一覧化。PASS は「活性化可能な HUD がすべて allowed→blocked→allowed を満たし、N/A は理由付きで記録、最低活性化本数（10 本以上）を満たす」【§16 で撤回・置換: 10 本は目標、理由付き N/A で PASS 可】。N/A は合格でも不合格でもなく記録項目。描画はスクショ・状態読取で補完。
- **パス表記（RD4-10）**: summary/report のパスは slot 名＋GameDir 相対（絶対ユーザーパスを書かない。既存 summary の `target` は slot 名に置換）。同一性は内容ハッシュで担保。生ログは保存するが検証記録に貼らない。
- **数値の区分（RD4-11）**: ユーザー確定＝最小構成・送信成功後元チャット復帰・送信不明は再確認→保留して閉じる可・320×240 下限・縦積み・寸法巡回 1 Run×2 連続・検証スロット通常可・厳密チャット行照合権威・休眠資産残置。設計値（指揮官確定）＝120/190/98・5 秒/60 秒・30 秒・25 秒・600 秒・最小高 120・活性化 10 本等。
- **manifest（RD4-12）**: L6 が作成。run1/run2 比較は安定フィールド（HEAD・候補/実ロード集合ハッシュ・guiScale・設定ハッシュ・対象モジュール）のみ。runId・時刻・パスは別セクションとし比較対象外。
- **文書反映（RD4-13/14・RA4-08）**: 計画書・設計メモの冒頭に監査記録節（受付 68cb0fb8 R1、受付 5197da4d R3、対象 HEAD、判定）を追加。基準 main は「起草時 1aecd8f1／当時 13a2f10f／現行 b2413f36（追補 3.4 まで、§18.2 で追記）」と明示。旧稿の無効節（計画書旧 §4・§6、設計メモ旧 §4.3/§4.4 等）の先頭に【無効・参照のみ】を付す。L 表に `VoiceUiLayout.java`（L4）を明記し `build.gradle.kts` は編集しない。旧パネル幾何「削除」表現に「§13/§14 により休眠残置が正」注記。
- **G4 運用手順（RD4-15）**: `fugu-coord.ps1 reserve` で `slot-2`/`slot-3` と `gui-client` を予約し、EstimateMinutes 目安（2 Run＋起動で 25〜30 分）を reserve に記載。Visual QA は画像入力対応モデル（`gemini-4-neon` 系等）で実施。【§15.4/§16.4/§17.4 で撤回・置換: `-Owner` 必須・`-Resource verify-server -Slot slot-2`／`-Resource gui-client`・`-DurationMinutes`・`-ReservationId` または `-Target` 併用】
- **ユーザー確認チェックリスト（RD4-16）**: `USER-REAL-CLIENT-TEST-CHECKLIST.md` に B-296 の音声専用画面（状態表示・操作・最小構成・下書き復元）と HUD ゲート（Screen 中の非表示・復帰）の確認項目を L6 で追記。
- **次アクション**: 本 §14 を計画書・設計メモへ反映（監査記録節・【無効】マーカー含む）→ 差分再パトロール（4 班）→ Dot 監査へ再提出。

---

## 15. 指揮官追補 3.2（3 巡目パトロール反映・2026-12-20）— 本節は §1〜§14 に優先

対象: 追補 3.1 への再パトロール 4 班（A: RA5-01〜12 / B: RB5-01〜10 / C: RC5-01〜08 / D: RD5-01〜08）。P0 なし・新規 P1 13 件（重複控除で 10 系統）を以下で確定する。§13.3 の runId 起動引数・FabricLoader mod origin のみ・summary 一般化の 3 点は §14/§15 で置換する。

### 15.1 送信パイプラインのフェーズ・三値・状態（RA5-01/02/03/04・RB5-01/02/04/05/06/07/08/09）

- **フェーズ分離（RB5-01）**:
  - (a) **ポート入口（クライアントスレッド）**: プレビューなし・送信中でない等の同期拒否（`NO_PREVIEW` はコールバックを発行せず画面内エラー表示）。
  - (b) **worker 側 `SendOutcome`**: `NO_CANDIDATE`（本番は候補が常時補完されるため到達しない・fake 用）/ `TOKEN_EMPTY` / `UPLOAD_REJECTED` / `UPLOAD_IO_ERROR` / `UPLOAD_OK_EMPTY_ID` / `UPLOADED`。**蓄積規則**: 最終候補の結果を優先、`UPLOADED` は他の結果を上書きして終端、HTTP 応答（`ok` の成否とも）は終端。`CANCELLED` は世代チェックを優先し現世代では到達しない（取消・破棄・切断後はコールバック無視。NOT_SENT 表から取消を外す）。
  - (c) **`onSendFinished`（クライアントスレッド）**: `UPLOADED` を受けたときだけ publish を試行し、`PublishOutcome` に変換する。
- **publish 三値（RA5-02・RB5-02）**: `PublishOutcome { INJECTED, NOT_INJECTED_CERTAIN, INJECTION_UNKNOWN }`。
  - 手順: アンカーを投入前に捕捉 → 同一クライアントスレッド内で接続確認＋送信 → 接続 null は `NOT_INJECTED_CERTAIN`（NOT_SENT→`SEND_FAILED`）、正常戻りは `INJECTED`（投入成功として確認窓 deadline をこの時点から設定）、送信呼出からの例外は**すべて** `INJECTION_UNKNOWN`（例外を false に変換しない。即 `sending=false`・`heldUnknown=true` → `SEND_UNKNOWN`＋watch 開始）。
  - `sendCommand` の戻り値は三値化し、boolean にしない。
- **`sending` の期間（RA5-01・RB5-08・RD5-08）**: **送信受理（SENDING 開始）で `sending=true`**、publish 投入成功後も維持し、SENT 確定／5 秒超過／NOT_SENT 確定／INJECTION_UNKNOWN／終端で false。確認窓 deadline（5 秒）は `INJECTED` 時のみ設定。`timedOut` 信号は廃止し `heldUnknown` に統合。優先順位②は `sending`（アップロード中・publish 投入後確認待ちの両方を含む）。
- **本番 query 写像（RA5-03・RB5-09）**: 本番 `query` は受信履歴の再走査のみ。**assetId 完全一致の完了行あり → SENT、それ以外（行なし・一般的拒否行・照合不能）→ UNKNOWN。NOT_SENT は本番では返さない。** `SEND_RECHECKING` は同期処理中の内部状態で描画上は一瞬（観測用に `lastResolution` で参照可）。再確認 NOT_SENT→PREVIEW はモデル単体テスト（fake query）専用の遷移で、本番到達不能である旨を明記。§1 の「再送可」は送信前〜publish 未投入の失敗（SEND_FAILED）に限る。
- **拒否行検出・watch（RA5-04・RB5-07）**: 拒否行は状態を変えない観測として扱い、**5 秒満了時点で `heldUnknown=true`→`SEND_UNKNOWN`**。watch は **SENT 確定（または保持終了）まで継続**し、拒否行では終了しない（`pendingConfirmAssetId`・アンカーを保持）。`scanConfirm` は **2 パス化**し、走査範囲（アンカー以降・trim 時 fallback）全体から自己完了行を先に探す（完了行優先。拒否行が新しくても SENT を返す）。`heldUnknown` の set 点は「確認窓 5 秒超過」「INJECTION_UNKNOWN」「拒否検出」の 3 点。
- **upload 総期限（RB5-06・RA5-10）**: 既存タイムアウト（候補ごとの token 発行＋upload）の帰結とし、上限は候補数×既存タイムアウト＋確認窓 5 秒。`ChatVoiceUi.tick`（既存 20Hz）の watchdog が期限超過を検知したら `MediaUploadClient.cancel()`（socket 遮断）を呼び、`SendOutcome` は `UPLOAD_IO_ERROR`（NOT_SENT→`SEND_FAILED`）へ寄せる。期限超過後の遅延成功は世代失効で結果を破棄し publish させない。upload 中の取消・破棄・切断も世代チェックで遅延結果を無視する。
- **SEND_FAILED＋playing 副状態（RA5-06）**: 副状態からの離脱操作（送信・再録音・破棄・戻る）はすべて `stopPreview`→`playing=false` を前置する。`DISCARD_CONFIRM` の「やめる」は再生停止済みで元状態（`SEND_FAILED`）へ戻る。
- **世代入力の分割と TERMINATED 検知（RA5-07）**: resolve 入力は `connectionWorldMismatch`（接続世代/world 世代の不一致）と `operationGenerationStale`（コールバック側で個別判定）を分けて持つ。専用画面の tick 冒頭（単一検知点）で `connectionWorldMismatch` を確認し、真なら `terminateExternal(reason)` を呼んで画面を閉じる（描画なし画面の滞留を防ぐ）。
- **ENCODING 期限と開始失敗（RA5-09）**: 5 秒期限で `encoding=false` に加えて **encode 世代を進め**、遅延成功コールバックを無視する（`previewOgg` の後付けなし）。録音開始失敗の理由は画面ローカル表示フィールド（`localNotice`）に保持し、録音開始・画面終端でクリア。同様に空録音・変換失敗の文言も `localNotice` を使う。

### 15.2 CloseReason の確定（RB5-03・RA5-08・RA5-11）

- **優先順位**: `DISCONNECT`/`WORLD_CHANGE` ＞ `OTHER_SCREEN` ＞ `FORCED`。`terminateExternal` の 2 回目以降は「上書き禁止」ではなく**強い理由への差分適用**（保持終了・接続/world 世代加算・スナップショット消去・マイク/試聴停止を未実施分だけ実施）。`OTHER_SCREEN` の後に `DISCONNECT` がキュー越しに届くケースでも保持終了が実行される。
- **`terminated` スコープ**: 画面インスタンスではなくアダプタ static（保持セッションを所有する側）で管理し、新規音声セッション/画面生成時にリセット。画面クローズ後の held 状態にも `DISCONNECT`/`WORLD_CHANGE` が届く。
- **`RETURN_TO_CHAT` の定義修正**: 「待機（未送信なし）から戻る」に限定。PREVIEW/SEND_FAILED からの戻るは `DISCARD_CONFIRM`→`DISCARD_CLOSE`、SEND_UNKNOWN は `HOLD_CLOSE`、SENT は `SENT_RETURN`。
- **FORCED 列をマトリクスに追加**: `FORCED` は全状態でマイク/試聴停止・トークン破棄・スナップショット破棄・未送信バッファ破棄・保留クリップ破棄（明示強制終了専用）。
- **抑止中の Escape／絵文字ボタンによる閉じ（RA5-11）**: **通常閉じ**として検索語・スクロール位置を保持する（クリアは no-fit close 補助のみ）。

### 15.3 絵文字キー軸の真理表とフォールバック（RA5-05・RC5-01/02/03/04/05/06）

- **型に `vanillaKeyPriority:boolean` を追加（RC5-01）**: キー・スクロール等の候補キー軸はバニラ候補が可視または判定不能のとき true。true のときは Escape 例外を除き Fugu の候補キー入力は全て false（`ChatInputEnhancements.moveVertically` の Up/Down 含む）、`autocompleteState = VANILLA_PRIORITY`。`pickerState` はマウス/描画軸の判定のまま（rect 非交差なら VALID）。
- **真理表（RA5-05・一本化）**:

| vanillaKeyPriority | pickerState（マウス/描画軸） | pickerOpen | 描画 | キー | スクロール/クリック | 適用する補助 |
|---|---|---|---|---|---|---|
| false | VALID | true | パネル描画（収まる行） | 有効（候補操作） | 有効 | なし（必要なら refocus） |
| false | NO_FIT | true | なし | 全 false | 全 false | **close 補助**（閉じる＋query/scroll クリア＋searchBox 非表示＋フォーカス復帰） |
| false | NO_FIT | false | なし | 全 false（autocomplete も NONE） | 全 false | なし（既に閉） |
| true | VALID（rect 非交差） | true | パネル描画継続 | 全 false（**Escape 例外**=通常閉じ） | 全 false | **suppress 補助**（pickerOpen 維持・フォーカス解除・editable 解除・メイン復帰） |
| true | VALID（rect 交差） | true | パネル描画継続 | 全 false（Escape 例外） | 全 false（抑止） | suppress 補助 |
| true | VANILLA_SUPPRESSED | true | パネル描画継続 | 全 false（Escape 例外） | 全 false（抑止） | suppress 補助 |
| true/false | — | false | なし | autocomplete のみ（key 軸次第） | autocomplete のみ | — |

- **rect 取得不能時のフォールバック（RC5-02）**: `vanillaKeyPriority=true` をマウス/スクロール/描画軸にも適用し、ピッカーは `VANILLA_SUPPRESSED`（描画継続・入力全面抑止・suppress 補助）とする（§13.2 の boolean 保守方式を §14.3 の rect 交差判定と併記で継続）。
- **refocus の入口（RC5-03）**: ブロック→VALID 復帰時の自動 refocus は **key/click 入口のみ**。edited 入口では refocus せず（記録のみ、次回 key/click で refocus）。`onAfterSetInitialFocus` は抑止中（suppress 適用済みなら `pickerOpen` 維持のまま searchBox へ再フォーカスしない）。
- **Escape 例外の射程（RC5-04）**: Escape 例外は picker の suppress 中のみ（通常閉じ・検索語保持）。autocomplete が `VANILLA_PRIORITY` のときは Escape も false でバニラへ渡す。
- **テストフック（RC5-05）**: `setPickerOpenForTest`・`setSearchQueryForTest` は setup 専用（assert 禁止）と明記し、`setChatInputForTest`・`autocompleteMatchCountForTest` は解決適用後の状態を返す。L5 の assert は入力入口経由の観測に限定。
- **入口適用点（RB5-10）**: `render` は**純 resolve の読取のみ**（描画抑止判定に使用可、apply は呼ばない）。apply（close 補助/suppress 補助/refocus）は入口のみ。init の適用点は searchBox 生成後（`onChatInit` 内の生成直後）。`onAfterSetInitialFocus` は抑止中ガード付き。resolve の font null fallback は 9。
- **geometry と描画（RC5-07）**: `VANILLA_SUPPRESSED` でも anchored geometry を返し、パネル枠・検索欄・recent は描画継続、grid は行数 0（空）で描画。render は入口適用時にキャッシュした `lastResolution` を読む（入口イベントがない間はバニラ側の変化を検知できないため、`render` は純 resolve の再計算を許容し、描画抑止判定と geometry はその結果を使う）。apply は `pickerOpen=true` のときのみ実行（閉時は状態遷移させない）。`VANILLA_SUPPRESSED` のとき `pickerVisibleRows` は 0。
- **Combat プレビュー（RC5-06）**: `renderSkillBarAt`・`renderTargetBarAt` への明示 live 引数化は存続（`CombatHudLayoutScreen` は live=false 固定）。「CD 静止は受容」は live=false 時の静的表示のみを指し、target HP アニメ・初見記録・tracking reset の tick 移設も存続する。
- **Jukebox（RC5-08）**: `renderPreviewAt` では `updateVisualizerSamples` を呼ばず、session==null 分岐の `VIZ_SCRATCH` への書込みも行わない（共有スクラッチ汚染防止）。

### 15.4 承認ゲート・実ロード元・その他（RD5-01〜08）

- **承認ゲートの二重定義解消（RD5-01）**: **G1 ＝ 承認範囲（G2〜G4 を包含）**と明記する。G2（単体 PASS）・G3（独立パトロール）・G4（ローカル実クライアント 2 Run＋Visual QA）は**別承認を要しない確認チェックポイント**であり、ゲートの順序は G0（Dot 監査）→ G1（着工承認・実装〜G4 まで）→ G5（main 統合）→ G6（本番等・別承認）。計画書の「検証スロットは別承認後・現時点の実行許可ではない」「L1〜L3…まで承認済み」の行は §14/§15 で上書き（承認範囲は L1〜L6＝並列開始は L1〜L3）。
- **実ロード元の取得源（RD5-02）**: 対象モジュールごとに actual を取得する。
  - Fabric mod（`fugu-companion` / `fugu-client-bot` 等）: `FabricLoader.getModContainer(id).getOrigin().getPaths()`。
  - 非 mod（`fugu-companion-client`、`fugu-contracts`、`fugu-map-core`、`fugu-life-core`、`fugu-tv-core` 等）: 各モジュールの代表クラスの `ProtectionDomain.getCodeSource().getLocation()`（ディレクトリ/JAR）から取得。
  - 合格条件: 対象モジュールごとに「actual が取得でき、候補の対応エントリとハッシュ一致」または「未ロード（理由を明記）」のいずれかを必須とし、**単純な集合の subset 判定で合格にしない**。
  - 候補は非ピア経路でも `writeClientBotLaunchSpec` を実行して事前スナップショットを取得する（起動直後記録の fallback は明示時のみ）。
- **パス相対化の範囲（RD5-03）**: 絶対パスの相対化・除外は**新規 `ui-overlap-wave1` と本バッチで追加する記録に限定**（既存シナリオの summary 形式は変更しない）。絶対パスを含み得るフィールドを列挙（`target`・`fatalError`・`serverErrorLines`・スクショパス・バックアップパス）し、`target` は slot 名、その他は相対化または除外。生ログは保存し検証記録に貼らない。
- **最低活性化 10 本（RD5-04）**: 10 本は設計値（目安）。L3 着手前に 15 HUD の活性化可否表（手段・必要状態・N/A 理由）を作成し、10 本に届かない見込みなら活性化フック追加またはシナリオ分割を先に決定する。届かない場合は理由付き N/A を記録し、検証記録に明記。
- **G4 予約コマンド（RD5-05）**: `fugu-coord.ps1 reserve -Resource slot-2 -DurationMinutes <分> -Purpose <理由>` と `-Resource gui-client -DurationMinutes <分> -Purpose <理由>` の 2 回（`-EstimateMinutes` は存在しないパラメータ名だったので撤回）。`real-client-test.ps1` へは予約 ID を渡す。目安 25〜30 分。
- **§13.3 旧条項の置換（RD5-06）**: runId は env `FUGU_BOT_RUN_ID`、実ロード元は上記対象モジュール別取得、summary 所有者は新規シナリオ限定、を §14/§15 の正とする。
- **§10 L4 表（RD5-07）**: L4 の対象ファイルに `VoiceUiLayout.java`（休眠残置・旧パネル描画の撤去）を明記する。
- **最小寸法の初期可視（RA5-10）**: IDLE 時の初期レイアウト（スクロール 0）で 320×240 の録音開始ボタンが可視・ヒット可能であることは **L1 の設計完了条件**（`canStartRecording` 式はスクロール后可視の現行定義を維持し、初期可視は別条件）。
- **用語統一（RA5-12）**: `SEND_RECHECKING` は内部一瞬（観測用 `lastResolution` 参照可）、`EmojiResolution` の geometry は無効時も anchored 計算値を返す、resize は init 経由（`Screen.resize`→`init` 再実行、状態不変）、60 秒満了は watch の一区切りで保持終了ではない（再確認可）。
- **次アクション**: 本 §15 を計画書・設計メモへ反映 → 差分再パトロール（4 班・4 巡目）→ P0/P1=0 なら Dot 監査へ再提出。

---

## 16. 指揮官追補 3.3（4 巡目パトロール反映・2026-12-20）— 本節は §1〜§15 に優先

対象: 追補 3.2 への再パトロール 4 班（A: RA6-01〜11 / B: RB6-01〜09 / C: RC6-01〜09 / D: RD6-01〜09）。P0 なし・新規 P1 11 件（重複控除で実質 5 系統）を確定する。§14.4 の「最低活性化 10 本以上」「publish 三値以外の旧 `SendOutcome`」「§5/§12/§13 の `timedOut` 参照」は本節で置換・廃止する。

### 16.1 絵文字真理表の確定（RA6-01/02/08・RC6-01/02/03・RB6-06・RA6-07・RC6-05/06/07/08）【§17.1/§18.1 で表記訂正（行6 参照・—（不問））・ボタン/可視性不能時補足】

- **pickerState の優先**: **NO_FIT ＞ VANILLA_SUPPRESSED**（close 補助が先）。`pickerOpen=false` のときは pickerState に関わらず picker は描画せず、autocomplete 軸のみで判定する（行 3 は廃止し行 7 に統合）。
- **確定真理表**（`vanillaKeyPriority` × `pickerState` × `pickerOpen`）:

| vanillaKeyPriority | pickerState | pickerOpen | 描画 | キー | スクロール/クリック | 補助 |
|---|---|---|---|---|---|---|
| false | VALID | true | パネル描画（収まる行） | 有効（候補操作） | 有効（パネル外クリックは通常閉じ） | なし |
| false | NO_FIT | true | なし | 当該入口イベントのみ全 false（close 後は次回から行 6＝`pickerOpen=false` の行） | 当該入口イベントのみ全 false | **close 補助**（閉じる＋query/scroll クリア＋searchBox 非表示＋フォーカス復帰。開時ボタンは例外＝通常閉じ・true・検索語保持）【§18.1】 |
| true | VALID | true | パネル描画継続 | 全 false（**Escape 例外**＝通常閉じ・検索語保持） | **有効**（パネル操作可。パネル外クリックは通常閉じ、絵文字ボタンは通常閉じ・true） | **suppress 補助**（pickerOpen 維持・検索フォーカス解除・editable 解除・メイン復帰） |
| true | NO_FIT | true | なし | 当該入口イベントのみ全 false | 当該入口イベントのみ全 false | **close 補助**（NO_FIT 優先） |
| true/false | VANILLA_SUPPRESSED | true | パネル描画継続（grid は 0 行） | 全 false（Escape 例外＝通常閉じ） | 全 false（**絵文字ボタン矩形のみ例外**＝通常閉じ・true。パネル外クリックは false でバニラへ） | **suppress 補助** |
| true/false | —（不問） | false | なし | autocomplete 軸のみ（`vanillaKeyPriority=true` なら全 false・Escape も false） | autocomplete 軸のみ | autocomplete の `NONE`/`VALID`/`VANILLA_PRIORITY` で判定 |

- **絵文字ボタンの扱い（RC6-03）**: `pickerOpen=false` のときはバニラ候補の有無に関わらず開かない（false でバニラへ）。開いているときのボタンは click 列の例外（通常閉じ・検索語保持・true）。パネル外クリックは非抑止時は通常閉じ、`VANILLA_SUPPRESSED` 時は false（バニラへ）。
- **rect 軸の意味論（RA6-02 の (a) を採用）**: §14.3 の軸分離を維持。キー軸＝バニラ可視/判定不能 boolean（全キー非消費、Escape 例外は picker suppress 中のみ）。マウス/描画軸＝rect 交差時のみ `VANILLA_SUPPRESSED`、非交差なら VALID でパネル操作可。
- **rect 取得不能時のフォールバック（RC5-02/RC6-09）**: 可視性（`isVisible` 等）が取得不能 → `vanillaKeyPriority=true` を常時適用。可視性は取れるが rect のみ取得不能 → 可視時のみ全軸 `VANILLA_SUPPRESSED`（描画継続・入力全面抑止・suppress 補助）。
- **render の真理源（RA6-07・RC6-05）**: **render は毎回純 resolve して描画判定・geometry に使う**（`lastResolution` は入口適用の記録用で render は更新しない）。resolver 入力は「入口キャッシュ（match 数・検索語・scroll・pickerOpen）＋時点読取（バニラ可視・寸法・font、null 時 9）」。`updateAutocomplete` の呼出は入口（init/edited/key/click）に限定し render からは削除。`scrollRow` clamp は入口。`searchBox.setRectangle` は入口同期＋render の純計算でも設定可。
- **init / onAfterSetInitialFocus / edited（RA6-08・RC6-06）**: init の適用点は searchBox 生成後・`focusSearchBox` 前（抑止中は focusSearchBox を呼ばない）。`onAfterSetInitialFocus` は searchBox 非 null かつ抑止中でない場合のみフォーカス。**edited 入口は補助 apply（close/suppress）を行い、refocus だけを除外する**（次回 key/click 入口で refocus）。
- **テストフック（RC6-07）**: `setChatInputForTest`＝edited 相当（refocus なしの apply）、`autocompleteMatchCountForTest`＝純 resolve の `autocompleteRows` を返す。`setPickerOpenForTest`・`setSearchQueryForTest` は setup 専用（assert 禁止）。
- **Jukebox（RC6-08）**: dt 更新は extract 冒頭（client null ガード直後）へ移し 0.25 秒 clamp を必須化（§14.3 を再掲・存続）。preview は live の `VIZ_SCRATCH` を書かず読まない（preview 専用のローカル波形を描画チェーンへ渡すか静止表示）。
- **`moveVertically` ガード（RC6-04）**: `ChatScreenMixin.onKeyPressed` の `ChatInputEnhancements` 呼出前で Up/Down のみスキップし `ChatEmojiUi.onKeyPressed` へ渡す（Shift+Enter・Ctrl+V は不変）。§14.3 の具体形を再掲・存続。

### 16.2 送信パイプライン・watch・held 欄の確定（RA6-03/04/09/10・RB6-01/02/04/05/07/08/09）

- **watch 60 秒の意味（RA6-03）**: **60 秒満了で自動（passive）`scanConfirm` を停止**し、pending（自動 watch 用）は消してよい。ただし **held 欄は保持**し、以降は手動 query のみ走査する。§15.1 の「watch は SENT 確定まで継続」は「自動 watch は 60 秒まで、手動再確認は held がある限り可能」と読み替える。
- **held 保持欄（RB6-02）**: アダプタに `heldOperationId / heldAssetId / heldAnchor / heldConnGen / heldWorldGen` を新設。publish 試行前に held と pending の両方へ書き、`NOT_INJECTED_CERTAIN` では書かない（既存があれば消す）。自動 watch は INJECTED=試行+5 秒→late 60 秒、INJECTION_UNKNOWN=試行+60 秒で停止可。**query は held 欄のみ参照**し、不一致・held なし→UNKNOWN、完全一致の完了行→SENT、それ以外→UNKNOWN。held の消去は SENT 確定・NOT_SENT 確定（fake）・その後の明示破棄・DISCONNECT・WORLD_CHANGE・FORCED のみ（拒否行・60 秒満了・保留 close では消さない）。
- **upload watchdog（RA6-04・RB6-01）**: 受理時（クライアントスレッド）に候補列を確定（`uploadOrder` は純関数＋volatile 状態のため移設可能）し、`uploadDeadline = 受理時刻 + 候補数 × 46 秒`（既存の token 3s+20s と upload 3s+20s の 2 呼出分＝46 秒/候補）と `expiredOpGen` を保持。watchdog（`ChatVoiceUi.tick`）は `expiredOpGen=opGen; sendCancelFlag.set(true); sendClient.cancel()` **のみ**（世代は進めず画面状態も変えない）。worker は expired 起因の取消を `break` して `UPLOAD_IO_ERROR`。コールバックは ①世代不一致→無視 ②`expiredOpGen==opGen`→asset 有無に関わらず `UPLOAD_IO_ERROR` 確定（publish しない）③通常 `UPLOADED`→publish の順で判定し、caller（クライアントスレッド）が `sending=false`・`lastSendError=true` へ遷移する。watchdog は INJECTED または UPLOADED 処理完了で解除。+5 秒確認窓は publish 後の別期限（総上限に含めない）。
- **worker 蓄積規則表（RB6-04）**: token 空→`TOKEN_EMPTY` で次候補へ継続／IO 例外→`UPLOAD_IO_ERROR` で次候補へ継続／upload 応答→`UPLOAD_OK_EMPTY_ID`・`UPLOAD_REJECTED`・`UPLOADED` で終端／置換なし終了→`NO_CANDIDATE`（本番到達なし）。メッセージは最終 outcome のみから生成。token 発行の HTTP エラーは「200 だが token なし」と区別不能のため `TOKEN_EMPTY` として継続。`CANCELLED` enum は廃止（世代不一致で無視）。§14.1 の旧 `SendOutcome`（PUBLISH_* 含む）は §15 で置換・廃止。
- **拒否行の扱い（RB6-05）**: 拒否検出時は `heldUnknown=true` を立てるのみで `sending`・deadline・pending は一切変えない。resolve は `sending` 優先（②＞④）で SENDING を維持し、deadline 満了の tick で `sending=false` となり `SEND_UNKNOWN` へ移る。tick の判定順序は「2 パス scan（SENT 優先）→拒否観測の記録→deadline 判定」に固定。拒否時の `tell()` は出さない。`scanConfirm` は純関数（副作用なし）とし、`heldUnknown` の set は caller が行う（query 時も同様）。
- **コールバック冒頭の消去順序（RB6-07）**: `uploadInFlight`/`sendThread`/`sendCancelFlag` の消去は世代・操作一致確認の**後**に行い、操作トークン所有時のみ null 化する。
- **スレッド開始失敗（RB6-08）**: `thread.start()` 失敗時は `sending`/`uploadInFlight` を巻き戻し画面内エラー（`localNotice`）を表示。CAS 失敗（送信中）は画面が SENDING のため到達不能。
- **publish 細部（RA6-10）**: アンカー捕捉を含む publish 試行全体を try で包み、例外はすべて `INJECTION_UNKNOWN`。publish 前条件として upload 時と同一の接続世代・world 世代であることを確認（不一致はコールバック無視）。三値化は publish 専用メソッド（`publishCommand`）に閉じ、通常の `runCommand` は巻き込まない。
- **ENCODING 期限・localNotice（RA6-09）**: 5 秒期限満了時は `encoding=false`・encode 世代加算に加えて `encodingError=true`＋`localNotice=「録音を変換できませんでした」` を立てる。`localNotice` は画面ローカル表示で、録音開始・変換成功・画面終端でクリア（信号 `encodingError` は変換失敗/期限の間 true）。空録音は既存どおり ENCODING 経由で IDLE へ戻す（`localNotice=「録音されていません」`）。
- **試聴ゲート・playing 導出（RB6-09）**: L4 チェックリストとして、`VoicePlaybackService.tick:177` の `ChatScreen` 判定を「`ChatScreen` または（専用音声画面かつ PREVIEW 種別）」へ拡張（REMOTE は従来どおり停止）、`playing` 信号は `playPreview` 戻り値ではなく `isPreviewPlayingForTest` 相当のモデル状態から導出する旨を §15.1 末尾に転記する。
- **ローカル通知の置き換え**: 録音開始失敗・空録音・変換失敗・送信失敗・スレッド開始失敗の理由文言は `localNotice`（画面内表示）に集約し、`tell()` は送信完了など結果通知のみ。

### 16.3 CloseReason 作用集合・terminated・検知点（RA6-05/06・RB6-03）

- **作用集合の和集合差分（RA6-05）**: 強弱比較をやめ、各理由の作用集合を列挙し、2 回目以降の `terminateExternal` は**未実施の作用だけを追加**する（和集合 diff）。【§17.3/§18.1 で (j) 追加・(g)(i) 範囲確定・状態×heldWritten フェーズ表を追加】
  - 作用要素: (a) マイク停止・録音破棄、(b) 試聴停止、(c) 送信中断（`cancelInFlightSend`）、(d) 復帰トークン破棄、(e) 入口スナップショット破棄、(f) 保留クリップ保持終了（held/クリップ消去）、(g) 未送信プレビュー・中断クリップの破棄、(h) 監視停止（自動 watch 停止・pending 消去。held は f に含む）、(i) 画面閉鎖。
  - 理由別: `DISCONNECT`/`WORLD_CHANGE`＝a〜i（f 含む）／`OTHER_SCREEN`＝a〜e・g・i（f は保持＝含まない、h は保持継続のため含まない）／`FORCED`＝a〜i（f＝保持含む破棄）。復帰 4 理由はトークン作成側の作用（a/b/d/e＋トークン、クリップは個別）。
  - **FORCED の呼出主体**: テストフック（`*ForTest`）および異常終了ハンドラ等の明示呼出専用（通常経路では使用しない）。
- **世代加算の単一所有（RB6-03）**: 接続/world 世代の加算は `FuguCompanionClient` のハンドラ側に一元化し、`terminateExternal` は読取のみ（tick 検知は比較のみ）。`terminated` はアダプタ static で、入口クリック／画面コンストラクタからのアダプタ呼出でのみリセット（init/resize には置かない。held クリップは消さない）。
- **検知点と理由選択（RA6-06）**: handler からの即時 `terminateExternal` を正とし、screen tick 冒頭の検知は fallback。検知点は接続世代不一致・world 世代不一致の両 bool を保持して理由（DISCONNECT / WORLD_CHANGE）を決定する。watch 継続条件は「保持セッション有効かつ retention 未終了」で定義し、`terminated` は画面終端専用に分離する。
- **再入順序**: (1) フラグ・作用の和集合更新 → (2) 画面閉鎖マーク（`closeHandled`）→ (3) 停止・消去 → (4) `setScreen(null)`。`removed()` は `closeHandled` なら何もしない。`HOLD_CLOSE` 後は「画面は閉じたが終端していない（held は PENDING）」として扱い、`DISCONNECT` は初回終端として作用する。チャット側 `onChatRemoved` は遷移 one-shot 時に held/preview を消さない。

### 16.4 実ロード元・予約・活性化・パス・文書修正（RD6-01〜09）

- **実ロード元（RD6-01/02/04）**:
  - 代表クラスは `Class.forName(name, false, loader)` で明示ロードして `CodeSource` を取得する。**candidate に対応エントリがあるモジュールは一致必須**、未ロード（理由）を許容するのは candidate に対応エントリが無い場合のみ。少なくとも `fugu-companion`・`fugu-client-bot`・`fugu-companion-client` は一致必須。
  - 対象モジュールの規則: clientBot の runtimeClasspath に含まれる Fugu プロジェクト出力（現在: `fugu-companion-client`, `fugu-companion-bridge`, `fugu-contracts`, `fugu-core-api`, `fugu-map-core`, `fugu-jukebox-core`, `fugu-life-core`, `fugu-tv-core`）＋ mod 2 件（`fugu-companion`, `fugu-client-bot`）。
  - モジュール→candidate エントリの全対応表を L5 で作成し、`java.class.path` の実測と origin/CodeSource を併用して全エントリを照合する（Gradle の classes と resources の複数エントリを考慮）。nested JAR で CodeSource が外側 mod JAR を返す場合は「外側 JAR の一致」を記録。起動直後記録を candidate にする fallback は actual と同一源のため「非独立」と記録する。
- **G4 予約コマンド（RD6-03）**: `fugu-coord.ps1 reserve -Owner <owner> -Resource verify-server -Slot slot-2 -DurationMinutes <分> -Purpose <理由>` と `reserve -Owner <owner> -Resource gui-client -DurationMinutes <分> -Purpose <理由>`（`-Resource slot-2` は不正・`-Owner` 必須）。`real-client-test.ps1` へ同じ `-Owner`（予約 ID を渡す場合はその対応）を明記。
- **最低活性化 10 本（RD6-05）**: §14.4 の「10 本以上」を上書きし、**10 本は L3 の目標**とする。PASS 条件は「活性化可能な HUD すべての対成立＋N/A は理由付きで記録」。10 本を下回る見込みなら L3 着手前に活性化フック追加またはシナリオ分割を先行決定する。届かない場合も理由付き N/A で overallPass 可（記録に明記）。
- **パス（RD6-08）**: 新規シナリオの bot report は絶対パス禁止。summary の相対化・除外対象に `restore.error`・埋め込み `report`/`peerReport`・`b239FreshState.backupDir` を追加。
- **文書修正（RD6-06/07/09）**: 計画書の「実装・試験・統合・CLOSEDはそれぞれ別承認」と設計メモの「検証スロットは別承認後…実行許可ではない」に【§15.4/§16.4 で上書き】（G1 に包含・G2〜G4 は別承認不要のチェックポイント）を付す。追補 §5・§12.1・§13.1 の `timedOut` 参照に【§15 で廃止・heldUnknown へ統合】を付す。監査記録に 3・4 巡目パトロールと §15/§16 を追記。予約注記の `-EstimateMinutes` は §15.4 で撤回済み（`-DurationMinutes`）。
- **次アクション**: 本 §16 を正本へ反映 → 差分再パトロール（5 巡目・4 班）→ P0/P1=0 なら Dot 監査へ再提出。

---

## 17. 指揮官追補 3.4（5 巡目パトロール反映・2026-12-20）— 本節は §1〜§16 に優先

対象: 追補 3.3 への再パトロール 4 班（A: RA7-01〜11 / B: RB7-01〜07 / C: RC7-01〜04 / D: GO・RD7-01〜05）。D 班は GO（P0/P1=0）。A/B/C の P1 6 件（重複控除）を以下で確定する。

### 17.1 絵文字ボタン・真理表・refocus の確定（RA7-04/05/09・RB7-06・RC7-01/02/03/04）

- **閉じているときの絵文字ボタン（RA7-04・RC7-01）**: ボタンは解決前 toggle 判定の既存順序（`ChatEmojiUi.onMouseClicked` 先頭）を維持する。`vanillaKeyPriority=false` なら**トグルして開く（true 消費）**、`vanillaKeyPriority=true` なら**開かず false でバニラへ**。NO_FIT は開かない（false、検索語は保持）。開いているときのボタンは通常閉じ（true、検索語保持）。これにより本番の開導線（ボタン）は維持される。
- **refocus 述語（RC7-02）**: `pickerOpen && pickerState == VALID && !vanillaKeyPriority && searchBox != null`。edited 入口では refocus しない（補助 apply のみ）。**行3（`vanillaKeyPriority=true × VALID`）の searchBox クリックは `focusSearchBox` せずパネル内クリックとして true を返す**（補助を打ち消さない）。行1（false × VALID）は従来どおりフォーカス＋`mouseClicked`。行5（SUPPRESSED）は false。
- **パネル外クリック（RC7-04）**: 非抑止（VALID）は現行踏襲＝入力欄上なら false、それ以外は通常閉じて true。ただし rect 取得時でバニラ候補矩形上なら false でバニラへ。`VANILLA_SUPPRESSED` 時は false（バニラへ）。通常閉じは検索語・スクロール位置を保持。
- **可視性取得不能時（RC7-03）**: NO_FIT を除き**常時 `VANILLA_SUPPRESSED`**（全軸抑止・描画継続）。resolver の入力列挙に「rect（または不能フラグ）」を追加する。
- **真理表の表記（RA7-09）**: 行2 の「次回から行8」は「次回から行6（`pickerOpen=false` の行）」へ、行6 の `pickerState「NG」` は「—（不問）」へ訂正。NO_FIT 初回 Escape がバニラへ抜けうる帰結は受容事項として記録。

### 17.2 送信 opGen・世代二層・held 書込み・watchdog（RB7-01/02/03/04/05/06/07・RA7-06/07/08/10）

- **opGen（RB7-01）**: 受理時（クライアントスレッド）に**新規採番する操作 ID**（`AtomicLong` インクリメント。再送＝新 ID。`SEND_SEQ` とは分離）。受理時に `expiredOpGen=0`・`uploadDeadline=受理時刻 + 候補数 × 46 秒`を設定し、**候補列と `(gateway, grant)` ペアを受理時に固定**する（worker が `MediaGatewayState` を再読しない）。watchdog（`ChatVoiceUi.tick`）は `uploadInFlight && 現行 opGen 一致 && 期限超過` のときのみ `expiredOpGen=opGen; sendCancelFlag.set(true); sendClient.cancel()`。`expiredOpGen`/`uploadDeadline` は受理時に上書きし、`onSendFinished` の全 outcome 処理完了（`UPLOAD_*`/`NOT_INJECTED_CERTAIN`/`INJECTION_UNKNOWN`/巻き戻し含む）で解除・無効化する。`expiredOpGen` は volatile/AtomicLong（client 書込み→worker 読取）。候補 0（fake のみ）は deadline=受理時刻で即発火。46 秒は per-read タイムアウト（3s+20s×2）からの名目上限で、watchdog の `cancel()` が実効上限。
- **コールバック世代の二層化（RB7-02）**: token（`CAPTURE_GEN`/`SENDING_GEN`）不一致→完全無視。token 一致だが `SEND_SEQ`/接続/world 不一致→owner clear＋settle して無音 return（既存 `discardAll:127-133` の仕様を維持）。`sendThread`/`sendCancelFlag` は identity 一致時のみ null 化。
- **held 書込み順序（RB7-03・RA7-10）**: publish 試行は「アンカー捕捉（`chatHeadMessage` の例外握り潰しを流用せず、捕捉例外は anchor=null＋`INJECTION_UNKNOWN`）→ held と pending へ書込み → 送信」。publish 三値は `sendCommand` のみを対象とする。
- **watch 期限（RA7-06）**: INJECTED の自動 scan 終端は **publish 試行時刻 + 60 秒（絶対時刻）**。INJECTION_UNKNOWN は試行 + 60 秒。
- **retention 定義（RA7-08）**: retention ＝ 自動 watch 期間（受理〜試行 + 60 秒）。watch 継続条件は「保持セッション有効かつ（retention 未終了または held あり手動 query 可）」と定義し、`terminated`（画面終端専用）と分離する。
- **clearHeld 分離（RB7-05）**: `clearPendingConfirm` と held 消去を別関数にする。通常のチャット閉じで held/preview を消さない対応表を追記。
- **スレッド開始失敗の巻き戻し（RB7-07）**: CAS 後の clone を含む受付全体を try（Error を含む `Throwable`）で包み、`SENDING_GEN`/`sendThread`/`sendCancelFlag`/deadline/`expiredOpGen`/`opGen` を含む全 field を巻き戻して `localNotice` 表示。
- **L4 所有（RB7-06）**: `VoiceMessages.java`（`scanConfirm` 2 パス書換え）を §10 の L4 対象ファイルに追加する。

### 17.3 CloseReason 作用集合の補正（RA7-01/02/03）

- **作用集合に (j) 操作世代無効化**（遅延コールバック全無視・publish 禁止）を追加し、**全外部終端**（DISCONNECT/WORLD_CHANGE/OTHER_SCREEN/FORCED）に適用する。
- **作用集合（確定 10 要素）**: (a) マイク停止・録音破棄、(b) 試聴停止、(c) 送信中断（`cancelInFlightSend`）、(d) 復帰トークン破棄、(e) 入口スナップショット破棄、(f) 保留クリップ保持終了、(g) 未送信プレビュー・中断クリップ破棄、(h) 監視停止（retention 停止・pending 消去、held は (f) に含む）、(i) 画面閉鎖、(j) 操作世代無効化。
- **(g) の適用範囲（RA7-02）**: PREVIEW/SEND_FAILED の未送信分と RECORDING/ENCODING 中断分のみ。**`SEND_UNKNOWN` の held クリップには適用しない**（(f) で保持）。
- **(i) の適用条件（RA7-03）**: **現在画面が当該専用画面インスタンスのときのみ `setScreen(null)`**。OTHER_SCREEN は遷移先画面を維持、held PENDING 中の別画面表示時は画面操作なし。
- **理由別作用**: `DISCONNECT`/`WORLD_CHANGE`＝a〜j（f 含む）／`OTHER_SCREEN`＝a〜e・g（上記範囲）・j・i（条件付き。f は保持、h は retention 停止のみで held 維持）／`FORCED`＝a〜j（保持を含む破棄）。復帰 4 理由の作用は「a/b＋トークン作成（d は破棄ではなく切替）＋e＋クリップ個別（保持/消去/破棄）」と書き分ける。

### 17.4 文書修正（RD7-01〜05・RA7 細部）

- 計画書 L35・設計メモ L29 の「今回の文書返却は着工…承認ではない」に【§15.4/§16.4 で上書き: G1 は着工〜実装・ローカル検証・Visual QA、G5/G6 は別承認】を付す。計画書 L34・設計メモ L28 の「実サーバー検証は別承認」は**本番サーバー**を指す旨を明記。
- 追補 §14.4 の旧「EstimateMinutes…reserve に記載」と「最低活性化本数（10 本以上）」に【§15/§16 で撤回・置換】を付す。追補冒頭のパトロール記録に 2〜4 巡目を追記。
- 実ロード元の `Class.forName(name, false, loader)` の loader 選定（例: `FabricLoader` のローダーまたはスレッド文脈ローダー）と各モジュール代表クラスを L5 対応表に明記する。
- G4 予約は `-ReservationId`（slot 強制）または `-Target <slot パス>` を併用する旨を手順に明記（同一 owner の予約は acquire で同一所有者スキップになり得るため）。`real-client-test.ps1:17` のコメント `-EstimateMinutes` はリポジトリ内コメントのため本バッチでは編集しない（L5/L6 で必要なら注記）。
- **次アクション**: 本 §17 を正本へ反映 → 差分再パトロール（6 巡目・4 班）→ P0/P1=0 なら Dot 監査へ再提出。

---

## 18. 指揮官追補 3.5（6 巡目パトロール反映・2026-12-20）— 本節は §1〜§17 に優先

対象: 追補 3.4 への再パトロール 4 班（A: CONDITIONAL・RA8-01〜10 / B: **GO**・RB8-01〜06 / C: **GO**・RC8-01〜03 / D: **GO**・RD8-01〜10）。B/C/D は GO（P0/P1=0）。A 班 P1 4 件を以下で確定する。

### 18.1 CloseReason 作用のフェーズ・世代・retention 確定（RA8-01〜04・RB8-01/02/03/04/05）

- **状態×heldWritten フェーズ表（RA8-01）**:

| 状態（フェーズ） | heldWritten | OTHER_SCREEN | DISCONNECT/WORLD_CHANGE/FORCED |
|---|---|---|---|
| IDLE / STARTING | false | (a)(c)(j)(i)。クリップなし | 同左 |
| RECORDING / ENCODING | false | (a)(b)(g)(j)(i)。中断バッファ破棄 | 同左＋(f) 不要 |
| PREVIEW / SEND_FAILED / **PREVIEW_PLAYING**（PREVIEW 系） | false | (b)(g)(j)(i)。未送信プレビュー破棄 | 同左 |
| **SENDING（upload 中、publish 試行前）** | false | (b)(c)(g)(j)(i)。未公開データを破棄 | 同左 |
| **SENDING（publish 試行後・確認待ち）** | true | (b)(j)(i)。**(g) を適用せず held を保持**、自動 scan 停止 | (f) で held 消去 |
| SEND_UNKNOWN / SEND_RECHECKING | true | (b)(j)(i)。held 保持、自動 scan 停止 | (f) で held 消去 |
| DISCARD_CONFIRM / HOLD_CONFIRM overlay | — | overlay 破棄後、元状態の規則に従う | 同左 |

- **(j) 操作世代無効化の対応表（RA8-02）**:
  - (j) が進めるもの: `SEND_SEQ`（送信シーケンス）、`opGen`（操作 ID。§13.1 の `operationId` と同一物）、encode 世代（変換遅延成功の無効化）。**`SENDING_GEN`（token）は settle 用に維持し進めない**。
  - 遅延 worker コールバック: token 不一致＝完全無視（既に無効）／token 一致だが `SEND_SEQ`・`opGen` 不一致＝owner clear＋settle（`sending=false`・`uploadInFlight=false`・watchdog 解除）して無音 return、publish しない。encode 遅延成功は encode 世代不一致で無視。
  - `terminateExternal` は同期 settle を実行（`cancelInFlightSend`、`sending=false`・`uploadInFlight=false`・deadline/expired 解除）。遅延コールバックは二層目で owner clear＋無音 return。capture 側 owner clear には `queueRecorderDiscardUpTo(startGen)` の救済を含める。**settle 責任者は終端処理側と二層目コールバック**（(j) の「全無視」は遅延結果の状態反映・publish 禁止の意味）。
  - **manual query は held identity（operationId/assetId/conn/world）で有効**であり、(j) では held を消さない（held 消去は SENT 確定・NOT_SENT 確定（fake）・明示破棄・DISCONNECT・WORLD_CHANGE・FORCED のみ）。
- **retention と manual query の分離（RA8-03）**:
  - 自動 scan（watch）継続条件: `自動 watch 期間（retention）未終了 かつ (h) により停止されていない`。
  - manual query 可条件: `held 欄が残っている（held identity 有効）`。
  - `OTHER_SCREEN` 後: (h) により自動 scan 停止・pending 消去。held は保持し manual query のみ可。**再オープンしても自動 scan は復活しない**（手動「状態を再確認」のみ）。
- **anchor 捕捉例外（RA8-04・RB8-02）**: publish 試行でアンカー捕捉が例外を投げた場合、`sendCommand` は行わず、held と pending へ（operationId・assetId・conn/world・`anchor=null`）書き込んで `INJECTION_UNKNOWN` で settle する（`sending=false`・`heldUnknown=true`、自動 watch 開始）。query は anchor=null の既存 fallback（全履歴走査）で行う。`chatHeadMessage` の例外握り潰しは流用せず、捕捉例外を区別できる新規取得メソッドを使う。
- **publish 順序（RB8-03）**: 接続確認（同一 client スレッド内、conn null なら `NOT_INJECTED_CERTAIN` で終了）→ held/pending 書込み → `sendCommand`（例外は `INJECTION_UNKNOWN`、書込み後に `NOT_INJECTED_CERTAIN` が判明した場合は held/pending を消去）で最終状態を一致させる。
- **onSendFinished の owner 限定（RB8-01）**: `uploadInFlight` と watchdog 解除も token・opGen・`SEND_SEQ` 一致の owner のみが行う（無条件 finally は新 opGen の watchdog を壊す）。
- **opGen sentinel（RA8-07）**: `AtomicLong(0)` で `incrementAndGet`（初回 1）。`expiredOpGen=0` は未設定 sentinel で衝突しない。解除値は 0。ロールバックでもカウンタは戻さない（next 値を使用）。`expiredOpGen`/`opGen` は volatile/AtomicLong（client 書込み→worker 読取）。
- **fake 候補 0 の競合（RB8-05・RD8-08）**: ロールバックで opGen カウンタは戻さない。fake 候補 0 の `NO_CANDIDATE` は fake テストでは tick を走らせず直接コールバックで確認する（port 注入主保証が優先）。実アダプタでは候補が常時補完されるため候補 0 は到達しない。
- **clearHeld 対応表（RA8-10）**:
  - 通常チャット閉じ（HOLD_CLOSE 後のチャット Esc 等）: held 保持、pending のみ消去。
  - one-shot 遷移中（声ボタン→専用画面）: held/preview を消さない。
  - `clearPendingConfirm`: 自動 watch 用 pending のみ。`clearHeld`: held 欄のみ（SENT 確定・NOT_SENT 確定（fake）・明示破棄・DISCONNECT・WORLD_CHANGE・FORCED）。
  - `discardAll`（チャット側 `removed()`）: one-shot 遷移時はスキップ、通常閉じでは試聴停止＋未消費トークン破棄のみ（held/preview 保持）。
- **専用画面インスタンス参照（RA8-09）**: アダプタ static の画面参照はコンストラクタで登録し `removed()` で解除（`closeHandled` と併用）。`HOLD_CLOSE` 後の stale 参照は `requestClose` 完了時にクリア。
- **真理表の補足（RA8-05/06・RA8-08・RC8-01/02/03）**: NO_FIT 開時の絵文字ボタンは例外（通常閉じ・true・検索語保持。ボタン判定は入口 apply より先行）。可視性取得不能時は閉時ボタンも開かず false（安全側）。行3 の searchBox クリックは `focusSearchBox` も `searchBox.mouseClicked` も呼ばず true のみ返す。パネル外クリックは `VALID` 時は入力欄上でも通常閉じで false（現行踏襲）、`VANILLA_SUPPRESSED` 時は閉じずに false（バニラへ）。「解決前 toggle」は「補助 apply 前（純 resolve 後）」の意。

### 18.2 文書修正（RD8-01〜10）

- **基準 main（RD8-01）**: 監査・パトロール記録に `b2413f36`（追補 3.4 反映時）を追記。追補 §14.4 の「現行 `13a2f10f`」に現行値の更新注記。
- **§8 L155 の未注記（RD8-02）**: 「検証スロットの起動、実クライアント…は別承認」に【§15.4/§16.4/§18.2 で上書き: G1 承認範囲に含む。本番・実マイク・実投稿・Discord/API は別承認】を注記。
- **§14.4 L417 の subset 記述（RD8-03）**: 「actual ⊆ candidate」に【§15.4/§16.4 で撤回・置換: candidate 対応モジュールは一致必須、単純 subset で合格にしない】を注記。
- **検証項目（RD8-04）**: §8 の絵文字検証項目にボタン toggle の観測ケースを追加（閉時: `vanillaKeyPriority=false`→開く true／true→開かず false／NO_FIT→開かず false・検索語保持／開時: 通常閉じ true・検索語保持）。
- **旧表記の注記（RD8-05/06・RC8-01〜03）**: §16.1 の旧表記（行8・NG・ボタン・可視性不能）と §16.3 の旧作用 (a)〜(i) に【§17 で訂正】を注記。
- **実サーバー検証の注記（RD8-09）**: 追補 §1 L18・分析レポート L23 にも「実サーバー＝本番サーバー。ローカル検証スロットは G1 に含む」を注記。
- **パトロール記録（RD8-10）**: 冒頭記録の 5 巡目にリンク `[5 巡目](2026-12-20-B-296-plan-patrol-4-r3-r5.md)` を追加。
- **名称整理（RD8-07）**: `opGen` は「操作 ID（§13.1 の `operationId` と同一物。`SEND_SEQ` は送信シーケンス）」と注記。
- **レーン表（RB8-06）**: §10 L4 表に `MediaUploadClient` 生成カウンタを追記。
- **次アクション**: 本 §18 を正本へ反映 → 差分再パトロール（7 巡目・4 班）→ P0/P1=0 なら Dot 監査へ再提出。

---

## 19. 指揮官追補 3.6（7 巡目パトロール反映・2026-12-20）— 本節は §1〜§18 に優先

対象: 追補 3.5 への再パトロール 4 班（A: CONDITIONAL・RA9-01〜05 / B: GO・RB9-01〜03 / C: GO・RC9-01 / D: GO・RD9-01〜05）。B/C/D は GO。A 班 P1 1 件と P2/P3 を以下で確定する。

### 19.1 同期 settle の heldUnknown 設定（RA9-01）

- **publish 試行後の SENDING で `OTHER_SCREEN` 等の外部終端が来た場合**: `terminateExternal` の同期 settle は `heldWritten=true` のとき、`sending=false` に加えて **`heldUnknown=true` を必ず立てる**。これにより再オープン時の resolve は優先順位④ `heldUnknown` で `SEND_UNKNOWN` になり、`PREVIEW` として再送（重複 publish）・破棄される窓を塞ぐ。
- §15.1 の `heldUnknown` set 点に「**終端時（heldWritten=true の場合）**」を追加する（既存 3 点＝確認窓 5 秒超過／`INJECTION_UNKNOWN`／拒否検出）。
- 代替として resolve 信号に「held 存在」を追加する場合は優先順位④相当に配置する（採用しない・上記 set 点方式を正とする）。
- それ以外の `sending=false` 化（upload 中・held 未書込みの終端、NOT_SENT 確定等）では `heldUnknown` を立てない。

### 19.2 フェーズ表の位置づけ・settle と解除の区別・(h) 停止フラグ（RA9-02/03/04・RB9-01/02/03）

- **フェーズ表の位置づけ（RA9-02・RB9-02）**: §18.1 の状態×heldWritten フェーズ表は **§17.3 の理由別作用（基底集合 a〜j）への状態依存差分**である。`(d)` 復帰トークン破棄・`(e)` 入口スナップショット破棄は全外部終端で基底どおり適用し、表の作用列は省略表記。`DISCONNECT`/`WORLD_CHANGE`/`FORCED` 列は「`OTHER_SCREEN` 列＋`(f)`（＋必要なら `(h)` の retention 停止）」と読む。
- **settle と owner 限定解除の区別（RA9-03・RB9-01）**: 二層目コールバックの settle（token 一致・`opGen`/`SEND_SEQ` 不一致でも `uploadInFlight`・watchdog を解除し無音 return）は**無効化経路**。通常完了経路の `onSendFinished` の owner 限定解除（token・`opGen`・`SEND_SEQ` 一致時のみ）とは適用場面が異なる。二層目の clear 述語は「token 一致＋thread/flag の identity 一致」。**新操作の受理時に `SENDING_GEN` を進めてから捕捉**し、旧コールバックが新操作の状態を壊さない。
- **`(h)` 停止フラグの永続範囲（RA9-04）**: `(h)` による自動 scan 停止フラグは `terminated`（画面終端・入口/コンストラクタでリセット）と分離し、**held 消去または次回の新規受理まで保持**する。再オープン・resize・`terminated` リセットで自動 scan は復活しない（manual query のみ）。
- **anchor 捕捉順序と例外（RA9-05・RB9-03）**: publish 試行は「接続確認（同一 client スレッド、conn null なら `NOT_INJECTED_CERTAIN` で終了）→ アンカー捕捉（例外は `anchor=null` 扱い）→ held/pending 書込み → `sendCommand`（例外は `INJECTION_UNKNOWN`）」の順に統一。アンカー捕捉例外時は `sendCommand` せず `anchor=null` で held/pending 書込み＋`INJECTION_UNKNOWN` settle（§18.1 と同じ）。
- **画面参照の解除（RA9-05）**: アダプタ static の画面参照は `removed()` で冪等に解除する（`closeHandled` ガードより前）。`HOLD_CLOSE` 後は `requestClose` 完了時にクリア。
- **opGen 巻き戻しの優先（§17.2 補足）**: ロールバックで opGen カウンタは戻さない（§18.1 が §17.2 に優先）。`expiredOpGen`/`uploadDeadline` は 0/未設定へ巻き戻す。

### 19.3 文書修正（RD9-01〜05・RC9-01）

- **§8 の絵文字検証項目（RD9-01）**: §8 の検証項目にボタン toggle の観測 4 ケースを実際に追記する（閉時: `vanillaKeyPriority=false`→開く true／true→開かず false／NO_FIT→開かず false・検索語保持／開時: 通常閉じ true・検索語保持）。分かりやすさのため §8 本文へ記入。
- **監査記録の基準 main（RD9-03）**: 監査・パトロール記録に `6ff46e7c`（追補 3.5 反映時）を追記。
- **§16 旧表記の個別注記（RD9-04・RC9-01）**: §16.1 真理表の該当行・§16.3 作用列に【§17/§18 で訂正・追加】の短い個別注記を付す。§18.1 末尾のパネル外クリック文に「`VALID` 時は」の限定を補う。
- **監査記録ファイル（RD9-05）**: `docs/audits/2026-12-20-B-296-plan-audit.md` を新規作成し、Dot 監査の受付（R1 `68cb0fb8…`・R3 `5197da4d…`）、対象 HEAD、判定（静的文書監査・改訂版／全文修正版返却。着工・試験・統合・本番は別承認）、再パトロール記録一覧を記録する（計画書・追補の参照先を実在化）。
- **次アクション**: 本 §19 を正本へ反映 → 差分再パトロール（8 巡目・4 班）→ P0/P1=0 なら Dot 監査へ再提出。

## 06:44受付のDot静的監査補記（a3ba1464・着工保留）

この補記は当該文書一式の §1〜§19 および提出側のパトロール記録のうち、次の論点に限り優先する。専用音声画面の本人選択は維持する。原本は保存し、静的監査のみ。実装・試験・外部接続・本番・統合・CLOSEDを承認しない。

1. **投稿の確認と出所（P1）**: assetId完全一致は候補の特定に使うが、それだけで正当な送信完了とは扱わない。現行ChatVoiceUi.java:862–901は履歴から本文とクリックコマンドを抽出し、VoiceMessages.java:69,96–105は本文・コマンド・assetIdだけを照合。現在の送信操作・接続・worldに対応し、サーバーが当該投稿を確定した信頼できる結果だと区別できる根拠がない場合はUNKNOWNのまま、再送や保留データの削除を開けない。旧・一般・相反・出所不明の行は確定に使わない。新たな外部問い合わせや実投稿は本監査で行わない。追補261,447,535に優先。
2. **送信呼出し前の失敗**: アンカー取得に失敗して送信呼出しを一度も行っていないと確実な場合は未送信（NOT_INJECTED_CERTAIN→SEND_FAILED）。録音プレビューを保持し、新規のheld/pending/watchを作らない。実際に呼んだ後の例外で結果が不明な場合のみINJECTION_UNKNOWN、再送なし。fake受入は「未呼出しで保持・監視なし」と「呼出し後の不明で再送なし」を別々に確認する。追補638,682に優先。
3. **権限・検証（P1）**: 文書内のG1承認済み記載や静的判定を着工・実行の許可にしない。別に確認できる本人承認記録と対象・環境・範囲が一致した場合だけ、その範囲をG1で行える。G5 main統合とG6本番・外部等は個別承認が必要。未確認なら何も始めない。完成候補は起動前に独立してHEAD・候補出力とSHAを固定し、実ロードSHAを照合。実ロードから同一値を候補に採ったものは診断のみで2 RunのG4合格に数えない。必須HUD代表の実観測ゼロや対象一覧欠落も証跡不足。ゲート計数のみを実描画とみなさない。追補312,316,414–415,488,493,559–561,603、計画監査記録37に優先。
4. **絵文字の読替え**: 可視性取得不能時は、開いた枠だけを維持し候補は描画・消費しない。閉時は無描画・開かずバニラへ。開時の明示閉鎖だけを例外とし、NO_FIT優先と現行復帰規則を維持。閉時に通常条件を満たした場合は開ける。旧表の存在しない行への参照を規範にしない。追補511,523,579を補正し576,649の挙動を維持。

提出者の過去の4班GOは当時の再提出判断で、今回候補の実画面・実送信・本番の検証実績ではない。出所の確認手段は未立証であり、OpenCodeへの通常返却は保留。

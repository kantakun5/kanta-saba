# B-296: UI 被り改修 Wave 1 — Screen 表示中の HUD 抑止統一 ＋ チャット付随 UI の追従・排他

現行計画は以下の改訂仕様。後段の受領時原案は比較用で実装指示として使わない。

## 監査・パトロール記録（2026-12-20）
- **Dot 監査 R1**: 受付 `68cb0fb8…`（HEAD `9e70e584`）→ 静的文書監査・改訂版返却（専用音声画面）。
- **パトロール 1・2 巡目**: [統合 1 巡目](../audits/2026-12-20-B-296-plan-patrol-4.md)・[2 巡目](../audits/2026-12-20-B-296-plan-patrol-4-r2.md)（P0×4/P1×22 → 追補 §12）。
- **Dot 監査 R3**: 受付 `5197da4d…`（HEAD `82f1d532`）→ 静的設計文書監査・全文修正版 6 本（着工・試験・統合・本番は別承認）。
- **パトロール R3**: [統合記録](../audits/2026-12-20-B-296-plan-patrol-4-r3.md)（B 班 NO-GO・P0×1 / P1×24 → 追補 §13）。
- **再パトロール（R3 追補 3 対・2 巡目）**: 4 班 CONDITIONAL・P0×0 / P1×16 → 追補 **§14**（3.1）。
- **再パトロール（追補 3.1 対・3 巡目）**: [統合記録](../audits/2026-12-20-B-296-plan-patrol-4-r3-r3.md) 4 班 CONDITIONAL・P0×0 / P1×13 → 追補 **§15**（3.2）。
- **再パトロール（追補 3.2 対・4 巡目）**: 4 班 CONDITIONAL・P0×0 / P1×11 → 追補 **§16**（3.3）。
- **再パトロール（追補 3.3 対・5 巡目）**: [統合記録](../audits/2026-12-20-B-296-plan-patrol-4-r3-r5.md) A/B/C CONDITIONAL・D **GO**（P0×0 / P1×6）→ 追補 **§17**（3.4）。
- **再パトロール（追補 3.4 対・6 巡目）**: [統合記録](../audits/2026-12-20-B-296-plan-patrol-4-r3-r6.md) B/C/D **GO**・A CONDITIONAL（P0×0 / P1×4）→ 追補 **§18**（3.5）。
- **再パトロール（追補 3.5 対・7 巡目）**: [統合記録](../audits/2026-12-20-B-296-plan-patrol-4-r3-r7.md) B/C/D **GO**・A CONDITIONAL（P0×0 / P1×1）→ 追補 **§19**（3.6）。
- **再パトロール（追補 3.6 対・8 巡目）**: [統合記録](../audits/2026-12-20-B-296-plan-patrol-4-r3-r8.md) **4 班 GO（P0=0 / P1=0）** → Dot 再監査へ再提出。
- **Dot 監査（受付 `a3ba1464…`）**: 着工保留の監査保留記録（4 論点）を正本 6 文書へ反映（`042951e7`）→ [ユーザー回答・着工承認記録](../audits/2026-12-20-B-296-user-approval-and-scope.md)（`809e40ac`）。
- **再パトロール（保留記録・回答対・9 巡目）**: [統合記録](../audits/2026-12-20-B-296-plan-patrol-4-r3-r9.md) **4 班 CONDITIONAL・P0=0**（P1×14）→ 実装契約を r9 §2 に確定。**着工可（G1: 承認記録により実施。Dot 再提出なし）**。
- **基準 main**: 起草時 `1aecd8f1` / 追補 3.1 反映時 `13a2f10f` / 追補 3.2 反映時 `cd297c13` / 追補 3.3 反映時 `88c54324` / 追補 3.4 反映時 `b2413f36` / 追補 3.5 反映時 `6ff46e7c` / 追補 3.6 反映時 `a332ece3` / 着工時 `809e40ac`（実行時は最新 main）。
- **状態**: `検証完了（G4 PASS）`（2026-12-20: L1〜L6 実装・単体 1688 件 PASS・独立パトロール GO・`ui-overlap-wave1` slot-2 2 Run 連続 PASS・Visual QA PASS。証跡: [検証記録](../audits/2026-12-20-B-296-verification.md)。G5 main 統合は承認待ち。G6 本番・実マイク・実投稿等は別承認）。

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
- 提出側4班の指摘と専用音声画面の選択を扱う [実装契約追補](../audits/2026-12-20-B-296-implementation-contract-addendum.md)。改訂仕様と今回修正した追補を現行文書とする。
- 専用音声画面への分離は本人の選択。細部・寸法・2 Runは提出側の設計・受入案。【§14.4/§15.4 で上書き】再監査 GO 後のローカル検証スロット（slot-2/3）は G1 承認範囲に含まれる。
- **旧稿の有効/無効は追補 §9 に従う。旧 §6 依頼文・Phase 2 表・ロック表の `sh-40` 解釈は無効**（追補 §10 の L1〜L6 レーンに置換）。
- 【§15.4/§16.4 で上書き】G1 は承認範囲（L1〜L6＋単体＋ローカル実クライアント検証＋Visual QA を含み、並列開始は L1〜L3）、G2〜G4 は別承認不要の確認チェックポイント。G5（main 統合）は merge リース＋完了報告後、G6（本番・実マイク・実投稿等）は別承認。Dot の静的文書判定と、承認後に実装・試験・証跡検査を行う順序は維持。承認後の候補レーン順は L1/L2/L3 → L4 → L5 → L6。
- **追補 3（R3 パトロール反映・2026-12-20）**: 追補 **§13**（§1〜§12 に優先）。ユーザー確定: 本番の送信成功判定は **B-261 の厳密チャット行照合（assetId 完全一致の完了行）を権威扱い**／旧 chat-voice-ui は**休眠資産として残置**（本番経路から撤去・実行しない・合格根拠にしない）／**再監査 GO 後に L1〜L6（並列開始は L1〜L3）の実装＋単体テスト＋検証スロット（slot-2/3）でのローカル実クライアント検証＋Visual QA まで承認済み**（実マイク・実投稿・Discord/API・本番は別承認）。
- **追補 3.1（R3 再パトロール反映・2026-12-20）**: 追補 **§14**（§1〜§13 に優先）。NOT_SENT＝publish 未投入が確定できる全事象（HTTP 4xx/5xx の区別不要）／UNKNOWN＝publish 投入後・成否不定のみ、再確認は同期即時（再確認窓なし）、`resolve` 信号の set/clear・世代分離（接続/world 不一致＝終端、操作世代不一致＝コールバック無視）、CloseReason 状態×理由マトリクス、絵文字は no-fit=close／バニラ競合=suppress 維持、承認ゲート G0〜G6（**G1 に L1〜L6＋単体＋ローカル実クライアント検証を含む**）、run ID は env `FUGU_BOT_RUN_ID`、境界寸法は guiScale 1 で実測。
- **追補 3.2（3 巡目パトロール反映・2026-12-20）**: 追補 **§15**（§1〜§14 に優先）。`sending` は送信受理で true（publish 後も維持）、publish 三値 `PublishOutcome { INJECTED, NOT_INJECTED_CERTAIN, INJECTION_UNKNOWN }`、本番 query は SENT/UNKNOWN のみ（NOT_SENT は fake 専用）、拒否行は 5 秒満了で SEND_UNKNOWN＋watch 継続（`scanConfirm` 2 パス化）、`EmojiResolution.vanillaKeyPriority` の真理表、rect 不能時は全軸 `VANILLA_SUPPRESSED`、`terminateExternal` 優先順位（DISCONNECT/WORLD_CHANGE ＞ OTHER_SCREEN ＞ FORCED）と差分適用、承認ゲート G1＝承認範囲（G2〜G4 包含）、実ロード元は対象モジュール別取得（Fabric mod=mod origin／非 mod=CodeSource）。
- **追補 3.3（4 巡目パトロール反映・2026-12-20）**: 追補 **§16**（§1〜§15 に優先）。絵文字真理表の確定（NO_FIT ＞ VANILLA_SUPPRESSED、rect 非交差なら VALID でパネル操作可、絵文字ボタンは例外）、render は毎回純 resolve、watch 60 秒で自動 scan 停止・held 欄保持・手動 query 可、upload watchdog（期限＝候補数×46 秒・expiredOpGen・世代は進めない）、worker 蓄積規則表、CloseReason は作用集合の和集合差分・FORCED は明示呼出専用、実ロード元は candidate 対応モジュール一致必須・明示ロード、G4 予約は `-Owner`/`-Resource verify-server`/`-DurationMinutes`、10 本は目標で理由付き N/A なら PASS 可。
- **追補 3.4（5 巡目パトロール反映・2026-12-20）**: 追補 **§17**（§1〜§16 に優先）。絵文字ボタンは解決前 toggle（`vanillaKeyPriority=false` なら開く、true なら開かず false、NO_FIT は開かない）、refocus 述語確定、opGen は受理時新規採番＋`(gateway, grant)` 受理時固定、コールバック世代二層化、held 書込み順序、retention 定義、CloseReason 作用集合に (j) 操作世代無効化追加・(g) は SEND_UNKNOWN に適用せず・(i) は現在画面が当該専用画面のときのみ。
- **追補 3.5（6 巡目パトロール反映・2026-12-20）**: 追補 **§18**（§1〜§17 に優先）。状態×heldWritten フェーズ表（upload 中 SENDING は `(g)` 破棄、publish 試行後は OTHER で held 保持）、`(j)` の対象世代（`SEND_SEQ`・`opGen`・encode 世代、`SENDING_GEN` は settle 用に維持）と二層目 settle、retention と manual query の分離（OTHER 後は自動 scan 復活なし）、anchor 捕捉例外は `anchor=null` で held 書込み＋UNKNOWN settle、publish 順序、owner 限定解除、clearHeld 対応表、基準 main `b2413f36`。
- **追補 3.6（7 巡目パトロール反映・2026-12-20）**: 追補 **§19**（§1〜§18 に優先）。publish 試行後の SENDING で外部終端が来たときは同期 settle が `heldWritten=true` なら `heldUnknown=true` も立てる（再オープンで SEND_UNKNOWN、再送・破棄の窓を塞ぐ）。フェーズ表は §17.3 基底への差分、settle と owner 限定解除の区別、`(h)` 停止フラグは held 消去/次回受理まで保持、anchor 捕捉順序統一、§8 にボタン toggle 検証追加、監査記録 `docs/audits/2026-12-20-B-296-plan-audit.md` 新設。

## 受領時の原案／分析（参照用、旧方針は非適用）

> 【無効・参照のみ】以下の旧稿（§1〜§6）は参照用。実装には改訂仕様と指揮官追補（§13・§14）のみを使う。旧 §4・§6 の指示文は無効。

- **状態**: `計画`（最終監査官の計画検査待ち。GO まで実装に入らない）
- **作成日**: 2026-12-20
- **基準 main**: `a6b52bdc`（実装着手時に最新 main へ追随）
- **作業ブランチ / worktree**: `feat/b296-ui-overlap-wave1`（実装着手時に最新 main から作成。レーン ID は `fugu-coord.ps1 lane-register` で発行）
- **対象モジュール**: `fugu-companion-client`, `fugu-companion-fabric`, `distribution`（検証シナリオ追加時のみ）, `docs`
- **分析レポート**: [2026-12-20-ui-overlap-analysis.md](../audits/2026-12-20-ui-overlap-analysis.md)
- **設計メモ**: [2026-12-20-B-296-ui-overlap-wave1-design.md](../audits/2026-12-20-B-296-ui-overlap-wave1-design.md)
- **後続（順次計画）**: Wave 2 = `B-297`（系統 B: HUD 同士の自動回避・既定位置整理・HUD エディタ）、Wave 3 = `B-298`（系統 D: サーバー側 BossBar/Title/チャット操作行の仲裁）。概要は設計メモ §7。

---

## 1. ユーザー確定仕様（2026-12-20 質問ツール回答）

| 論点 | 確定した仕様 |
|---|---|
| 困っている場面 | **全選択**: 上部中央のバー同士／右上の HUD 同士／チャット画面の重なり／画面を開くと HUD が透ける／レイド・ハント中の HUD |
| 改修スコープ | **全部（A〜D）を順次計画**する。本バッチ B-296 では Wave 1（A: Screen 抑止 ＋ C: チャット付随 UI）を実装し、B-297（B: HUD 自動回避）・B-298（D: サーバー側表示）は順次計画書を作成する |
| HUD 同士の重なり方針 | **自動で避ける**（重なり検出で退避・押し下げ。Jukebox 方式の一般化）。これは Wave 2（B-297）で実装 |
| 実機の具体例 | 特になし（分析レポートの候補を基に進める） |

---

## 2. ゴール / 非ゴール

### ゴール

1. **系統 A: Screen 表示中の live HUD 抑止を共通ゲートへ統一**
   - 新規 `FuguHudGate`（`fugu-companion-fabric` client）を追加。`screen != null`（チャット・インベントリ・チェスト・全専用 Screen・`TabOverlayScreen`・`CombatHudLayoutScreen` を含む任意の Screen）または `hud.isHidden()`（F1）または cut-in 抑止中または `externalEditorSuppressed` のとき、**live HUD を描画しない**純関数 + 薄いクライアントラッパを提供する。
   - live HUD オーバーレイ 15 本すべてを共通ゲート経由に統一: `MoneyHudOverlay` / `SlotOddsHudOverlay` / `CombatHudOverlay` / `LifeHudOverlay` / `RaidHudOverlay` / `AshvaldBossHudOverlay` / `MarketNewsToastOverlay` / `OnboardingMiniHudOverlay` / `FirstActionToastOverlay` / `PetStatusHudOverlay` / `PetPettingHudOverlay` / `CombatStudioOverlay` / `JukeboxNowPlayingHud` / `MinimapHudOverlay` / `MapNavHudOverlay`。
   - 既存の個別 Screen 判定（`CombatHudLayoutScreen` / `FuguMapScreen` / `JukeboxSettingsScreen` のみ除外）は共通ゲートに包含されるため整理する。
   - `MoneyHudOverlay` / `SlotOddsHudOverlay` / `PetPettingHudOverlay` の F1（`hud.isHidden()`）無視を修正。
   - `CombatStudioOverlay` は cut-in の描画主体なので、自身は `screen != null || hud.isHidden()` のみで停止する（cut-in フラグでは自身を止めない）。
   - `LifeHudOverlay` に cut-in 抑止を追加して他 HUD と統一。`PetPettingHudOverlay` にも cut-in 抑止を追加。
   - `CombatHudLayoutScreen` のプレビュー描画（Screen 自前）と Screen 内オーバーレイ（インベントリ系・Workbench・`TabOverlayScreen` 自前）は対象外・不変。
   - Screen を閉じると live HUD が即時復帰する。
2. **系統 C: チャット付随 UI の追従・排他・下部 HUD 帯回避**
   - 新規 `ChatOverlayAnchor`（純ロジック）を追加。パネル下端アンカーを `min(inputTopY - 2, screenHeight - 40)`（`screenHeight - 40` はバニラのチャット履歴下端＝下部 HUD 帯の上端）とし、上端は `max(4, ...)` でクランプする。
   - `EmojiPickerLayout`（絵文字ピッカー・絵文字オートコンプリート）と `VoiceUiLayout`（録音/プレビューパネル）に、入力欄上端を受け取ってアンカーへ追従する**新しいオーバーロード**を追加（既存シグネチャと既存テストは後方互換維持）。
   - 描画配線（`ChatEmojiUi` / `ChatVoiceUi`）を新オーバーロードへ切り替え、複数行入力時は入力欄の上端に追従、1〜3 行時は `screenHeight - 40` でバニラ下部 HUD（ハート/XP/ホットバー）帯を避ける。
   - **排他**: 音声パネル（録音中・プレビュー表示中）がアクティブな間は、絵文字ピッカーを開かない・絵文字オートコンプリートを描画しない。ピッカー表示中に声ボタンを押した場合は声操作を優先してピッカーを閉じる。これにより「オートコンプリート×声パネル」「ピッカー×声パネル（狭幅含む）」の重なりを構造的に排除する。
   - **バニラ `CommandSuggestions`**: 複数行入力欄と下端固定のバニラ候補の重なりを解消するため、`CommandSuggestions.showSuggestions` の `SuggestionsList` 生成 Y を入力欄上端アンカーへ寄せる Mixin を調査・実装する（実装可否は Phase 1 で確定。困難なら既知残置として記録し、Fugu 側オートコンプリートの非重複を優先）。
   - **任意（P3）**: 複数行時の拡張背景（`ChatInputEnhancements`）の右端を入力欄右端＋2 に制限し、右下ボタン直上の暗帯（B-288 V-2）を解消する。
3. **テスト・証跡**
   - 共通ゲート・アンカー・各レイアウトの単体テストを追加。既存テストは壊さない。
   - 実クライアント OpenGL で「Screen 開放中の HUD 非表示」「チャット複数行＋ピッカー/音声パネルの非重複」「下部 HUD 帯回避」をスクリーンショット証拠付きで確認する（2 回連続 PASS・`fuguErrors=0`・Companion ゲート・SHA 復元一致）。スクリーンショットは `docs/audits/2026-12-20-B-296-evidence/` に保存。

### 非ゴール

- **系統 B**（HUD 同士の自動回避・既定位置整理・HUD エディタ衝突対策・右上/レイド/ハント HUD の再配置）→ `B-297`。
- **系統 D**（サーバー側 BossBar/Title/ActionBar 仲裁拡張・チャット操作行・WelcomeGuide 割り込み・頭上表示）→ `B-298`。
- バニラ HUD（ハート・ホットバー・XP・ポーション効果等）自体の非表示化・位置変更。
- 新規 HUD パーツ・新規設定キー・チャット UI の見た目刷新（寸法・色・文言・ボタン配置は不変）。
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・人 OP 名 5 名・他レーンファイル。
- 系統 B/D の実装。

---

## 3. ロックした判断（このバッチで変えないこと・契約）

| 項目 | ロック内容 |
|---|---|
| Screen 抑止の原則 | **live HUD は任意の Screen 開放中（`client.gui.screen() != null`）に描画しない**。`ChatScreen`・インベントリ・チェスト・全専用 Screen・`TabOverlayScreen`（Alt 長押し）・`CombatHudLayoutScreen` を含む。例外は Screen 自身が描画するプレビュー/画面内オーバーレイのみ |
| F1 | 全 live HUD が `client.gui.hud.isHidden()` を尊重する（未対応だった Money / SlotOdds / PetPetting を修正） |
| cut-in | 既存の cut-in 一斉非表示（`CombatStudioOverlay.isCutinHidingOtherHud()`）を全 HUD に統一（LifeHud / PetPetting の漏れを修正）。`CombatStudioOverlay` 自身は cut-in フラグで停止しない |
| 共通ゲート | 判定ロジックは純関数（`allowLiveHud(boolean screenOpen, boolean hudHidden, boolean cutinHiding, boolean externalSuppressed)`）に集約し単体テスト可能にする。既存の公開 API（`setExternalEditorSuppressed` 等）は維持 |
| HUD の見た目・設定 | HUD の寸法・色・フォント・文言・既定座標・`HudPart` 11 種・保存キー・永続化形式は不変（系統 B で扱う） |
| チャットアンカー | `hudTop = screenHeight - 40`（バニラチャット履歴下端・下部 HUD 帯上端）。`panelBottom = min(inputTopY - 2, hudTop)`、`panelTop = max(4, panelBottom - panelHeight)`。`inputTopY` は入力欄（`EditBox`）の現在の `getY()` |
| 既存シグネチャ互換 | `EmojiPickerLayout` / `VoiceUiLayout` の既存メソッドは現行計算のまま残す（既存テスト・呼び出し互換）。アンカー対応は新しいオーバーロードまたは新メソッドで追加 |
| パネル寸法 | ピッカー 164×最大190（最小118）、オートコンプリート幅・行高、録音パネル 196×34、プレビューパネル 196×46、ボタン 22×12、ギャップ等は不変。画面内に収まらない分は高さ縮小・クランプで対応 |
| 排他 | 音声パネル（録音/プレビュー）アクティブ中は絵文字ピッカーを開かない・絵文字オートコンプリートを描画しない。ピッカー表示中に声ボタン押下時は声操作を優先してピッカーを閉じる。録音/プレビューの停止・送信・破棄ボタンは常に操作可能に保つ |
| バニラ CommandSuggestions | 変更は Mixin で最小限（`SuggestionsList` の Y 追従）。既存のコマンド候補・プレイヤー名候補・キー操作・マウス操作の動作を変えない。実装困難なら既知残置として検証記録に明記 |
| 拡張背景の右端 | 任意（P3）。行う場合も複数行時のみ入力欄右端＋2 に制限し、1 行時・ボタン・入力幅計算は不変 |
| 保護対象 | 本番・`pins.json`・本番 DB/playerdata・`secrets/`・人 OP 名 5 名・他レーンファイルは未接触。検証は `fugu-coord.ps1` 予約キュー経由で `slot-2`/`slot-3` を使用 |

---

## 4.【無効・参照のみ】手順 / レーン分割（旧稿・実装には §12.7・§13.4・§14 の L1〜L6 を使う）

### Phase 0: 計画検査（実装前）
1. 本計画書＋設計メモを最終監査官へ提出し、`docs/audits/2026-12-20-B-296-plan-audit.md` に判定を記録。**GO（P0/P1=0）まで実装に入らない**。

### Phase 1: レーン準備・前提調査
2. `fugu-coord.ps1 status` / `check-main-clean` を確認し、最新 main から worktree `wt-b296-ui-overlap-wave1` ＋ブランチ `feat/b296-ui-overlap-wave1` を作成。
3. `fugu-coord.ps1 lane-register -Modules fugu-companion-client,fugu-companion-fabric,distribution,docs -Batch B-296` を実行。
4. 他レーン（B-277 `feat/b277-companion-installer`、B-287 `feat/b287-tutorial-guide`、B-295 等）の未コミット変更と対象ファイルが重複しないか確認。特に `fugu-companion-fabric` / `fugu-companion-client` は B-277・B-287 とモジュールが重なるため、ファイル単位で確認し競合時は調整する。
5. 実装 1C 着手前に、Minecraft 26.2 クライアント JAR の `CommandSuggestions.showSuggestions` バイトコードを `javap` で確認し、`SuggestionsList` の Y を変更できる Mixin ポイント（`@ModifyVariable`/`@ModifyArg`/`@Shadow` 等）を特定して設計メモへ追記する。

### Phase 2: 実装（`ember-max` 並列・ファイル非重複・依存順あり）

| 担当 | 対象ファイル | 内容 | 依存 |
|---|---|---|---|
| **実装 1A** | `fugu-companion-fabric/src/client/java/dev/fugu/companion/fabric/client/FuguHudGate.java`（新規）／`src/test/.../client/FuguHudGateTest.java`（新規）／`MoneyHudOverlay.java`・`SlotOddsHudOverlay.java`・`CombatHudOverlay.java`・`life/LifeHudOverlay.java`・`raid/RaidHudOverlay.java`・`boss/AshvaldBossHudOverlay.java`・`MarketNewsToastOverlay.java`・`onboarding/OnboardingMiniHudOverlay.java`・`onboarding/FirstActionToastOverlay.java`・`onboarding/OnboardingRenderGuards.java`・`PetStatusHudOverlay.java`・`PetPettingHudOverlay.java`・`CombatStudioOverlay.java`・`jukebox/JukeboxNowPlayingHud.java`・`map/MinimapHudOverlay.java`・`map/MapNavHudOverlay.java` | 共通ゲート新設と全 live HUD の描画条件統一（Screen・F1・cut-in・externalEditorSuppressed）。既存個別 Screen 判定の整理、LifeHud/PetPetting の cut-in 追加、CombatStudio の Screen 停止 | なし |
| **実装 1B** | `fugu-companion-client/src/main/java/dev/fugu/companion/client/emoji/ChatOverlayAnchor.java`（新規）／`EmojiPickerLayout.java`／`src/test/.../emoji/ChatOverlayAnchorTest.java`（新規）・`EmojiPickerLayoutTest.java`／`fugu-companion-fabric/src/main/java/dev/fugu/companion/fabric/media/VoiceUiLayout.java`／`fugu-companion-fabric/src/test/.../media/VoiceUiLayoutTest.java` | アンカー純ロジック新設。`EmojiPickerLayout` に anchored 版（ピッカー・オートコンプリート）、`VoiceUiLayout` に anchored 版 `panelRect` をオーバーロード追加。既存シグネチャ・既存テストは不変。単体テスト追加 | なし（1A と並列可） |
| **実装 1C** | `ChatEmojiUi.java`／`voice/ChatVoiceUi.java`／`ChatInputEnhancements.java`／`mixin/ChatScreenMixin.java`／必要なら新規 `mixin/CommandSuggestionsMixin.java`＋`src/client/resources/fugu-companion.client.mixins.json`／関連テスト（`ChatInputUi` 系・`VoiceUiLayoutTest` 追加分は除く） | 1B の新 API を使った描画配線。入力欄 `getY()` をアンカーへ渡す。音声パネル優先の排他（ピッカー・オートコンプリート抑止、声ボタン押下でピッカーを閉じる）。バニラ `CommandSuggestions` の Y 追従 Mixin（Phase 1 調査に基づく。困難なら未実装理由を記録）。任意: 拡張背景の右端制限（P3） | **1B の完了後**（1A とは並列可） |

- **触らないファイル**: `docs/STATUS.md` / `docs/NEXT-CONTEXT.md`（main 統合時のみ更新）、他レーンの計画書・監査ログ、`distribution/client-installer/pins.json`。
- 実装完了後、統合してビルド＋単体テスト: `:fugu-companion-client:test :fugu-companion-fabric:test :fugu-companion-fabric:compileClientBotJava`。結果を `docs/audits/2026-12-20-B-296-unit-tests.txt` に保存（既知の `PetBackAccessoryGeometryTest` 初期化エラー 1 件は main 既存か確認し、既存ならその旨を明記）。
- 実装担当は自己検証・自己パトロール禁止。完了報告は変更ファイル・テスト結果・未解決点のみ。

### Phase 3: 独立パトロール（`ember-patrol` ×3 ＋ `subq-savant` ×1・並列・読取専用）
- **A 班**: 共通ゲート `FuguHudGate` の真理値表、全 HUD オーバーレイの適用漏れ・二重判定・回帰（cut-in/外部抑止/Onboarding 条件の維持）。
- **B 班**: `ChatOverlayAnchor` / `EmojiPickerLayout` / `VoiceUiLayout` の純ロジック境界（1〜最大行・低解像度・狭幅・下端クランプ・既存互換）。
- **C 班**: 描画配線・排他・CommandSuggestions Mixin・`ChatInputEnhancements`（録音操作の維持、描画順・クリック判定、NPE/例外安全性）。
- **D 班（Savant）**: テスト網羅性・設計メモとの整合・非ゴール混入・保護対象非接触の確認。
- P0/P1 が 1 件でもあれば修正→差分再パトロール。P0/P1=0 になるまで先へ進まない。

### Phase 4: 検証（証拠必須）
- **実クライアント OpenGL**（`real-client-test.ps1`、`fugu-coord.ps1 reserve` → `gui-client` 取得、`slot-2`/`slot-3`）:
  - 既存の `chat-input-ui` / `chat-voice-ui` 回帰に加え、本バッチの新シナリオ（例 `ui-overlap-wave1`）または既存シナリオ拡張で、① Menü/インベントリ/チャット/Alt TAB 開放中に live HUD が描画されないこと ② チャット 2〜4 行入力時にピッカー/音声パネル/オートコンプリートが入力欄上端に追従し重ならないこと ③ 録音/プレビューパネルが下部 HUD 帯（ハート/XP/ホットバー）と重ならないこと ④ 録音中はピッカー/オートコンプリートが抑止されること、をスクリーンショット証拠付きで確認。
  - **2 回連続 PASS**・`fuguErrors=0`・Companion ゲート検証・使用スロット SHA 復元一致。
  - スクリーンショットは `docs/audits/2026-12-20-B-296-evidence/` に保存（検証手順・日時と対応づけ）。
- **Visual QA**: 画像対応モデルで主要スクリーンショットを確認（重なりゼロ・既存 UI の退行なし）。
- 実機検証は **スクリーンショット等の証拠が揃ったものだけを「検証済み」** とし、未実施項目は検証記録に明記する。

### Phase 5: 統合・片付け
- `docs/audits/2026-12-20-B-296-verification.md` 作成、計画書を CLOSED 化。
- merge リース取得 → `check-main-clean` → `main` へ統合 → `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新 → リース解放 → `lane-done` → worktree 片付け。

---

## 5. 完了条件

1. **計画監査**: 最終監査官 GO（P0/P1=0）。
2. **単体テスト**: `:fugu-companion-client:test`・`:fugu-companion-fabric:test`・`:fugu-companion-fabric:compileClientBotJava` PASS（結果を `docs/audits/2026-12-20-B-296-unit-tests.txt` に保存）。新規テストが 1A/1B/1C をカバー。
3. **独立パトロール**: 4 班並列＋差分再確認で **P0=0 / P1=0**。
4. **実クライアント検証**: 2 回連続 PASS・`fuguErrors=0`・Companion ゲート検証・SHA 復元一致、スクリーンショット証拠保存（`docs/audits/2026-12-20-B-296-evidence/`）。
5. **Visual QA**: PASS（P0=0/P1=0。残 P2/P3 は検証記録に明記）。
6. **記録**: `docs/audits/2026-12-20-B-296-verification.md` に検証結果・未検証事項・証跡パスを記載。計画書 CLOSED 化。main 統合後に STATUS/NEXT-CONTEXT 更新。
7. 未検証・残置（例: CommandSuggestions Mixin を見送った場合）は「未検証」と明記。

---

## 6.【無効・参照のみ】実装チャットへの依頼文（旧稿・§12.6/§13 で無効）

### 実装 1A（共通ゲート・HUD 統一）
- 計画書 `docs/batches/B-296-UI-OVERLAP-WAVE1-SCREEN-GATE-AND-CHAT-UI.md` と設計メモ `docs/audits/2026-12-20-B-296-ui-overlap-wave1-design.md` の §1〜§3 を読むこと。
- 新規 `FuguHudGate.java` を作成し、`allowLiveHud(boolean screenOpen, boolean hudHidden, boolean cutinHiding, boolean externalSuppressed)` の純関数と Minecraft クライアント用ラッパを実装する。
- 対象 live HUD 15 本すべての `extractRenderState` 冒頭を共通ゲートに統一する。既存の個別 Screen 判定・F1 判定・cut-in 判定を置換・整理し、二重判定を残さない。`CombatStudioOverlay` 自身は cut-in フラグで停止しないこと。`OnboardingRenderGuards` は既存の追加条件（レイド/ボス/市場トースト）を維持したままゲート経由にする。
- `FuguHudGateTest` を追加し真理値表を全網羅する。既存テストを壊さない。
- 対象外: Chat 系ファイル（1C 担当）、`fugu-companion-client`（1B 担当）。

### 実装 1B（アンカー純ロジック・レイアウト拡張）
- 計画書・設計メモ §4 を読むこと。
- `fugu-companion-client` に `ChatOverlayAnchor` を新規作成する（`hudTop = screenHeight - 40`、`panelBottom = min(inputTopY - 2, hudTop)`、`panelTop = max(4, panelBottom - height)`）。
- `EmojiPickerLayout` に inputTopY を受け取る anchored 版（ピッカー・オートコンプリート）をオーバーロードで追加。`VoiceUiLayout` に anchored 版 `panelRect` をオーバーロードで追加。既存メソッドの計算・既存テストは一切変えない。
- 単体テスト（`ChatOverlayAnchorTest`、`EmojiPickerLayoutTest` 追加、`VoiceUiLayoutTest` 追加）で 1 行〜最大行、542×360 での下部 HUD 帯回避、低解像度クランプ、狭幅を検証する。
- 対象外: fabric client の描画配線（1C 担当）、HUD オーバーレイ（1A 担当）。

### 実装 1C（チャット描画配線・排他・CommandSuggestions）
- 計画書・設計メモ §5 を読むこと。1B の成果物（anchored オーバーロード）を使って `ChatEmojiUi` / `ChatVoiceUi` を配線する。入力欄 `getY()` をアンカーに渡す。
- 音声パネル（録音/プレビュー）アクティブ中は絵文字ピッカーを開かない・絵文字オートコンプリートを描画しない。ピッカー表示中に声ボタンを押したらピッカーを閉じて声操作を優先する。録音/プレビューの停止・送信・破棄操作を阻害しない。
- Minecraft 26.2 の `CommandSuggestions` を `javap` で確認し、`SuggestionsList` の Y を入力欄上端アンカーへ追従させる Mixin を実装可能なら追加する（`@Mixin`・必要なら mixins.json 更新）。困難なら理由と代替を `docs/audits/2026-12-20-B-296-implementation-notes.md` に記録する。
- 任意（P3）: `ChatInputEnhancements` の複数行拡張背景の右端を入力欄右端+2 に制限し、ボタン直上の暗帯を解消。
- 対象外: 1A の HUD 系ファイル、1B のレイアウトファイル、サーバー側表示。

## 06:44受付のDot静的監査補記（a3ba1464・着工保留）

この補記は当該文書一式の §1〜§19 および提出側のパトロール記録のうち、次の論点に限り優先する。専用音声画面の本人選択は維持する。原本は保存し、静的監査のみ。実装・試験・外部接続・本番・統合・CLOSEDを承認しない。

1. **投稿の確認と出所（P1）**: assetId完全一致は候補の特定に使うが、それだけで正当な送信完了とは扱わない。現行ChatVoiceUi.java:862–901は履歴から本文とクリックコマンドを抽出し、VoiceMessages.java:69,96–105は本文・コマンド・assetIdだけを照合。現在の送信操作・接続・worldに対応し、サーバーが当該投稿を確定した信頼できる結果だと区別できる根拠がない場合はUNKNOWNのまま、再送や保留データの削除を開けない。旧・一般・相反・出所不明の行は確定に使わない。新たな外部問い合わせや実投稿は本監査で行わない。追補261,447,535に優先。
2. **送信呼出し前の失敗**: アンカー取得に失敗して送信呼出しを一度も行っていないと確実な場合は未送信（NOT_INJECTED_CERTAIN→SEND_FAILED）。録音プレビューを保持し、新規のheld/pending/watchを作らない。実際に呼んだ後の例外で結果が不明な場合のみINJECTION_UNKNOWN、再送なし。fake受入は「未呼出しで保持・監視なし」と「呼出し後の不明で再送なし」を別々に確認する。追補638,682に優先。
3. **権限・検証（P1）**: 文書内のG1承認済み記載や静的判定を着工・実行の許可にしない。別に確認できる本人承認記録と対象・環境・範囲が一致した場合だけ、その範囲をG1で行える。G5 main統合とG6本番・外部等は個別承認が必要。未確認なら何も始めない。完成候補は起動前に独立してHEAD・候補出力とSHAを固定し、実ロードSHAを照合。実ロードから同一値を候補に採ったものは診断のみで2 RunのG4合格に数えない。必須HUD代表の実観測ゼロや対象一覧欠落も証跡不足。ゲート計数のみを実描画とみなさない。追補312,316,414–415,488,493,559–561,603、計画監査記録37に優先。
4. **絵文字の読替え**: 可視性取得不能時は、開いた枠だけを維持し候補は描画・消費しない。閉時は無描画・開かずバニラへ。開時の明示閉鎖だけを例外とし、NO_FIT優先と現行復帰規則を維持。閉時に通常条件を満たした場合は開ける。旧表の存在しない行への参照を規範にしない。追補511,523,579を補正し576,649の挙動を維持。

提出者の過去の4班GOは当時の再提出判断で、今回候補の実画面・実送信・本番の検証実績ではない。出所の確認手段は未立証であり、OpenCodeへの通常返却は保留。

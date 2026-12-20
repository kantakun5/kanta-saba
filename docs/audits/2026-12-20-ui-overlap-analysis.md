# UI 被り問題 分析レポート（2026-12-20）

後段は改修前の静的分析で、実機の測定ではない。現行対策と保証の範囲は以下の改訂仕様に従う。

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
- 確認は既存のGateway搬送型ChatVoiceUiBotScenarioをそのまま使わず、外部搬送なしのローカル模擬で新座標・状態を観測。送信は模擬の意思イベントまで。実マイク、実投稿・Discord/API、実サーバー検証（本番サーバーを指す）は別承認。【§15.4/§16.4/§18.2 で上書き: ローカル検証スロット（slot-2/3）は G1 承認範囲に含む】未実施・証拠不足を合格・CLOSED・統合としない。
- 04:21再提出 5197da4d（HEAD 82f1d5324e340af7c4b6f7d3c17e1e281e082315）の静的文書監査版。本人の専用音声画面の選択を反映。他の数値・運用記載は提出側の設計案で、実測や別承認を代替しない。今回の文書返却は着工、コード変更、試験・検証スロット起動、実マイク・実送信、外部接続、統合・本番、CLOSEDの承認ではない。 旧受付9e70e584と分析・パトロール各時点は履歴。本受付は旧コード観測や過去の判定を実装・検証済みと扱わない。 この分析本文は改修前の観測で、専用音声画面の規範は現行設計・追補を参照。

## 受領時の原案／分析（参照用、旧方針は非適用）

- 作成: 2026-12-20（指揮官セッション / DeepSeek V4.1 Flash 1214）
- 基準: `main` `5278c56f`（作業ツリー clean）
- 目的: ユーザー指摘「画面上に表示する系のやつが、別の UI と被ったりする」の原因分析（実装前）
- 方法: 並列 5 観点の静的調査（① HUD 登録・位置 ② チャット画面 ③ 専用 Screen と HUD 抑止 ④ サーバー側表示の競合 ⑤ 既知指摘の収集）。Minecraft 26.2 クライアント JAR を `javap` で解析し描画順を確認。
- **注意: 実機スクリーンショットでの再現確認は未実施。** 座標・重なり量は `CombatHudLayout.computeRect` や各 LayoutMath の式から再計算した値であり、GUI スケール・ユーザーの HUD 配置設定・画面解像度で変わる。推測は「推測」と明記。

---

## 1. 結論（要約）

「画面上に表示する系」の被りは、次の **4 系統** に大別される。

| 系統 | 内容 | 主な原因 |
|---|---|---|
| **A. Screen と HUD** | 専用画面・インベントリ・チャット・Alt TAB を開くと HUD が暗幕越しに透けて見える | HUD 側の Screen 抑止が「`CombatHudLayoutScreen` のみ」等の個別実装で、共通ポリシーがない。Screen の暗幕が 56〜66% の半透明 |
| **B. HUD 同士** | 既定位置のまま複数 HUD を同時表示すると重なる | 上部中央（TARGET_BAR／RAID_BANNER／Ashvald／MAP_NAV／バニラ BossBar）と右上（MINIMAP／かかしDPS／市場トースト／性能行／RAID_HUD）に集中。汎用の衝突判定なし |
| **C. チャット画面の付随 UI** | 絵文字ピッカー／オートコンプリート／音声パネル／複数行入力欄／下部 HUD が重なる | B-288 で入力欄だけ上方向可変になり、付随パネルは単一行入力の下端固定式のまま。パネル間の排他も不足 |
| **D. サーバー側表示** | 上部中央のバニラ BossBar が複数機能で縦積み、TARGET_BAR と二重、Title は上書き合戦、チャット操作行が押し流される | B-272 仲裁は ActionBar のみ。BossBar／Title／Toast／TAB／頭上表示に仲裁・優先度なし |

最も体感されやすいのは **A（Screen 越しの HUD 透け）** と **B（上部中央・右上の既定重複）** と **C（B-261/B-288 の残置 P2）** と **D（TARGET_BAR×ボスHUD／バニラ BossBar）**。

---

## 2. A. Screen と HUD の重なり（抑止漏れ）

### 2.1 描画順の事実（`javap` で確定）
1. `GameRenderer.extract` → `Gui.extractRenderState` は **先に HUD を extract**（画面が開いていてもワールド内なら HUD は描画される）。
2. その後に `Screen.extractRenderStateWithTooltipAndSubtitles`（背景 → Screen 本体）が別 stratum として描画される。
3. したがって HUD が Screen パネルの**上に z-order で被ることは原則起きない**。実際に起きているのは:
   - **(A) 暗幕越しの透け**: `McGuiChrome.drawScreenBackdrop` は `0x90101010`〜`0xA8101010`（56〜66% の半透明）。パネル外（四隅・画面端）の HUD がそのまま見える。`HubMenuScreen` はさらに薄い 53%。
   - **(B) 二重描画**: `CombatHudLayoutScreen` は Screen 上にプレビューを描く一方、抑止されない live HUD が暗幕下に残る。
   - **(C) 無駄な extract/更新**: Screen 中も HUD のレイアウト計算等が走り続ける。

### 2.2 HUD 別の Screen 抑止状況（`currentScreen != null` 時）

| オーバーレイ | Screen 中の描画 | 根拠 |
|---|---|---|
| `MoneyHudOverlay` | **される（全 Screen・F1 も無視）** | `MoneyHudOverlay.java:39-60`（cut-in のみ） |
| `CombatHudOverlay` | **される（`CombatHudLayoutScreen` のみ除外）** | `CombatHudOverlay.java:119-121`。reticle だけ `screen==null`（:175）。非戦闘チップのみ ChatScreen 除外（:142-145） |
| `LifeHudOverlay` | **される（editor のみ除外）** | `LifeHudOverlay.java:60-62`。cut-in チェックも無し |
| `RaidHudOverlay` | **される（editor のみ除外）** | `RaidHudOverlay.java:250-252` |
| `AshvaldBossHudOverlay` | **される（全 Screen）** | `AshvaldBossHudOverlay.java:120-131`。エッジ全周のビネット/フラッシュも残る |
| `MarketNewsToastOverlay` | **される（全 Screen）** | `MarketNewsToastOverlay.java:42-55` |
| `MinimapHudOverlay` / `MapNavHudOverlay` | **される（editor / FuguMapScreen のみ除外）** | `MinimapHudOverlay.java:172-185`、`MapNavHudOverlay.java:145-157` |
| `JukeboxNowPlayingHud` | **される（JukeboxSettingsScreen / editor のみ除外）** | `JukeboxNowPlayingHud.java:88-91` |
| `CombatStudioOverlay` | **される（cut-in / studio badge、全 Screen）** | `CombatStudioOverlay.java:95-145` |
| `SlotOddsHudOverlay` | されない（`screen != null` で停止） | `SlotOddsHudOverlay.java:36-38`（F1 は無視） |
| `PetStatusHudOverlay` | されない | `PetStatusHudOverlay.java:165-167` |
| `PetPettingHudOverlay` | されない | `PetPettingHudOverlay.java:28-32`（F1 は無視） |
| `OnboardingMiniHudOverlay` / `FirstActionToastOverlay` | されない | `OnboardingRenderGuards.java:45-51` |

### 2.3 特に目立つ穴
- **Alt 長押しの `TabOverlayScreen` に HUD 抑止が一切ない**（`TabOverlayScreen.java:185-189`。バニラ TAB だけ `PlayerTabOverlayMixin.java:47-53` で cancel）。通常プレイで最も再現しやすい。
- **`CombatHudLayoutScreen`（HUD エディタ）で Money / Ashvald / 市場トースト / Studio が live のまま**（`HudPart` に無く preview もされない）。ボス戦・レイド・市場トースト中に編集すると二重に見える。
- **`setExternalEditorSuppressed` の呼び出しは Minimap/MapNav のみ**（`CombatHudLayoutScreen.java:130-131`）。Pet/Raid の同名 API は未使用。
- **F1（`hud.isHidden()`）で消えない HUD が 3 種**: `MoneyHudOverlay` / `SlotOddsHudOverlay` / `PetPettingHudOverlay`。
- cut-in 一斉非表示（`CombatStudioOverlay.isCutinHidingOtherHud`）は **画面開放中は false になる**ため、Screen を開いたまま cut-in が走ると帯が残る（推測）。

---

## 3. B. HUD 同士の既定位置重複

### 3.1 登録の全体像
`HudElementRegistry.addLast` 登録の HUD レイヤは **15 本**（`FuguCompanionClient.java:179-202, 407`、`MapClientMod`、`JukeboxClientMod`）。
登録順（後勝ちで前面）: Money → SlotOdds → Combat → Life → Raid → Ashvald → MarketToast → OnboardingMini → FirstActionToast → PetStatus → PetPetting(CROSSHAIR直後) → CombatStudio → Jukebox → Minimap → MapNav。
加えて Screen イベント系 4 本（InventoryEnchant/RuneBuff/CombatTab、Workbench）と TAB 差し替え（`PlayerTabOverlayMixin`）。

### 3.2 HUD エディタ対象 11 パーツの既定値（`CombatHudLayout.java:20-31`）
| パーツ | 基準サイズ | scale | 既定 xRatio / yRatio | 640×360 の矩形 |
|---|---|---|---|---|
| `SKILL_BAR` | 278×56 | 0.85 | 0.50 / 0.775 | (202,240) 236×48 |
| `HINT_PANEL` | ≧96×36 | 0.85 | 0.01 / 0.99 | (10,322) 82×31 |
| `DUMMY_PANEL` | ≧96×46 | 0.90 | 0.99 / 0.18 | (545,60) 86×41 |
| `JUKEBOX_HUD` | 198×90 | 1.00 | 0.01 / 0.50（既定は自動配置） | (6,135)〜 |
| `RAID_HUD` | 136×198 | 1.00 | 1.00 / 0.00 | (500,4) 136×198 |
| `RAID_BANNER` | 最大216×79 | 1.00 | 0.50 / 0.09 | (212,29) 216×79 |
| `PET_HUD` | 最大136×96 | 1.00 | 0.004 / 0.014 | (6,8) 136×96 |
| `TARGET_BAR` | 192×35 | 1.00 | 0.50 / 0.075 | (224,28) 192×35 |
| `MINIMAP_HUD` | 112×120（2行座標128） | 1.00 | 0.992 / 0.014 | (520,7) 112×120 |
| `MAP_NAV_HUD` | 220×26 | 1.00 | 0.50 / 0.015 | (210,9) 220×26 |
| `LIFE_HUD` | 200×46 | 0.85 | 0.01 / 0.99 | (9,314) 170×39 |

固定 HUD（エディタ対象外）: `MoneyHudOverlay`（残高 右下 y=sh-72、性能行 右上 y=6、更新通知 上部中央 y=6、ダメージポップ 中央下 sh/2+16）、`SlotOdds`（左中央）、`Ashvald` ボスHUD（上中央 y=18..75）、市場トースト（右上 y=6、レイド時は 148px 左）、Onboarding（右上スタック）、CombatStudio バッジ（左上 8,8）、ペット撫でゲージ（中央下 sh/2+16）、レガシー生活チップ（左下 sh-20）。

### 3.3 既定位置で重なる主な組み合わせ（計算値）

| 組み合わせ | 条件 | 重なり例（640×360） |
|---|---|---|
| `DUMMY_PANEL` × `MINIMAP_HUD` | かかし近く＋ミニマップ | 86×41（かかし全面がミニマップ内） |
| `MINIMAP_HUD` × 市場トースト／性能行 | ミニマップ＋市場速報／TPS行 | 112×37 ／ 78×7 |
| `TARGET_BAR` × Ashvald ボスHUD | アシュヴァルド戦＋戦闘モード | 192×35（完全重複） |
| `TARGET_BAR` × `RAID_BANNER` | レイド中＋ターゲット表示 | 192×31〜35 |
| `RAID_HUD` × `MINIMAP_HUD` | レイド中 | 112×120（右パネル上部がミニマップに隠れる） |
| `TARGET_BAR` × `MAP_NAV_HUD` | ナビ＋ターゲット、sh≤384 | 192×7〜14 |
| `MAP_NAV_HUD`（バニラ BossBar 退避 +30px）× `TARGET_BAR` | バニラ BossBar 表示中＋ナビ | 192×24 |
| 市場トースト（レイド左シフト）× レイドバナー／MAP_NAV | レイド中＋市場速報 | 120×15 ／ 122×26 |
| `TARGET_BAR` / `RAID_BANNER` / `MAP_NAV` × バニラ BossBar | 先頭バー 1 本（y≈12..31） | 数 px〜13px |
| `RAID_HUD` × `DUMMY_PANEL` | レイド＋かかし | 86×41 |
| Jukebox 自動配置 × `PET_HUD` | 640×360 候補② | 136×60 |
| 与ダメポップ × ペット撫でゲージ | 同時表示 | 中央下で重複 |
| 通常 TAB × 上端 HUD 群 | Tab 長押し | PET_HUD/MAP_NAV/TARGET_BAR/MarketToast/Ashvald と重複 |
| Onboarding ミニHUD × ミニマップ下端 | ミニHUD 表示 | 2〜10px（予約高が実寸より小さい） |
| 小画面（427×240 等） | 多数 | ほぼ全パーツが相互重複 |

### 3.4 既存の衝突回避（5 系統のみ）
- **Jukebox 自動配置**（`JukeboxHudLayout.java:411-581`）: 障害物リスト＋6 候補。ただし障害物にミニマップ・ペットHUD・ターゲットバー・MAP_NAV・かかし・Onboarding・スコアボード・チャットが無い。
- **MapNav のバニラ BossBar 退避**（`MapNavHudOverlay.java:126-132, 387-411`）: +30px 固定・1 本分のみ・自前ボス UI は不可視。
- **通常 TAB のミニマップ右予約**（`NormalTabHudRenderer.java:199-238`）: ミニマップのみ。
- **Onboarding スタック**（`OnboardingLayoutMath.java:134-196`）: 既定ミニマップ/かかし/市場トーストを予約。実寸より小さい定数で 2px ズレ。
- **市場トーストのレイド左シフト・性能行 +12px**（`MarketLayoutMath.java:262-287`）。

**汎用の衝突判定・重なり警告・自動回避は存在しない。**

### 3.5 HUD エディタの限界（`CombatHudLayoutScreen`）
- ドラッグ自由配置＋中央線スナップ（±2%）のみ。部品同士のスナップ・重なり拒否・警告なし。
- レイド部品選択時はミニマップ/マップ案内/ジュークボックス/かかしを自動非表示にするため、**実戦の重なり（RAID_HUD×ミニマップ、TARGET_BAR×RAID_BANNER）はエディタで見えない**。
- ツールバー回避は `MINIMAP_HUD` 選択時のみ実測プレビューを考慮。既知 P2: 小画面で 130% スキルバー右端はみ出し（HEUI06）、中央上 3 部品の既定競合（HEUI08）、レイド×ミニマップ（HEUI07）、所持金増減の重ね描き（HUD13）。

---

## 4. C. チャット画面の付随 UI の重なり

### 4.1 座標系の分裂（主因）
- B-288 で入力欄（`EditBox`）だけが「下端行固定・上方向可変」になった（`ChatInputEnhancements.java:57-72`、`ChatMultilineText.java:246-285`）。
- 絵文字ボタン・声ボタン・絵文字ピッカー・オートコンプリート・音声録音/プレビューパネルは **単一行入力（`sh-14` / `sh-16`）の下端固定式のまま**（`EmojiPickerLayout.java:147-217`、`VoiceUiLayout.java:69-122`）。
- → 2 行目以降で入力欄背景・入力行と各パネルが重なる（B-288 残置 P2 A-4/D-3）。

### 4.2 パネル同士の排他不足
- 排他済み: ピッカー表示中は絵文字オートコンプリートをクリア（`ChatEmojiUi.java:618-621`）、ピッカー表示中は声パネル幅をキャップ（狭幅 `sw<200` では効かず残置 P3）。
- **未排他**: オートコンプリート × 声パネル（声パネルが最前面で候補を隠す）、Fugu オートコンプリート × バニラ `CommandSuggestions`（両方左下固定、Fugu が上書き）、声パネル × バニラ候補。
- 描画順・クリック順: バニラ候補 → Fugu オートコンプリート/ピッカー → 声パネル（`ChatScreenMixin.java:137-152, 178-193`）。重なった下側の候補行は押せない。

### 4.3 下部 HUD との重なり（B-261 P2 の直接原因）
- 録音パネル: `x=4..200, y=sh-52..sh-18`（高さ 34）、プレビューパネル: `y=sh-64..sh-18`（高さ 46）。
- バニラ下部 HUD（ホットバー `y=sh-22..sh`、ハート/XP `y≈sh-39..sh-25`）と縦に必ず重なる。論理幅 542 ではホットバー左端 `x=180` に食い込む（B-261 Visual QA の記述と一致）。
- `LifeHudOverlay`（既定左下 0.01/0.99・640×360 で 9..179 × 314..353）は ChatScreen を考慮せず、声パネル・オートコンプリート・入力欄・履歴下端と恒常的に重なる。
- 戦闘モードの `CombatHudOverlay`（スキルバー 202..438 × 240..288、ヒントパネル左下）・`MoneyHudOverlay`・`JukeboxNowPlayingHud`・`RaidHudOverlay` 等も ChatScreen で描画継続。

### 4.4 バニラ履歴との関係
- チャット履歴は下端 `sh-40` から上へ（`ChatComponent`）。パネル群は下端 `sh-16` / `sh-14` 基準で、履歴最下 1〜2 行（`sh-40..sh-22`）の左端 200px に直接被さなる（パネルは不透明）。
- バニラ `CommandSuggestions` は `anchorToBottom` 固定（下端 `sh-15`、最大 10 行）。複数行入力欄の背景上端と 2 行目から重なる。
- 停止チップは履歴内の通常行（`[fugu] ボイスメッセージ再生中 … [■ 停止]`）で、新規行が増えると押し上げられる。

### 4.5 既知残置 P2/P3
- B-261 P2: 録音/プレビューパネル × 下部 HUD（HP ハート左2・XP バー左端・ホットバー1枠目左上）。
- B-261 P3: 狭幅でピッカーと声パネルが重なる余地。
- B-288 P2 (A-4/D-3): ピッカー/候補/音声パネルが下端固定のまま複数行入力欄と重なる。
- B-288 P3 (V-2): 複数行時、入力背景の全幅拡張で右下ボタン直上に約 9px の暗帯。
- 未確認: 3 行以上・長文・IME 変換中。

---

## 5. D. サーバー側表示の競合

### 5.1 ActionBar（B-272 仲裁あり・ただし限界）
- 対象は `ActionBarOutbox` 経由の ActionBar のみ。**後勝ち・単一リース**（既定 TTL 2,000ms・最大 15,000ms）。優先度・予約なし。
- 周期ティッカーが `show` を繰り返すため、他 owner の単発メッセージを奪い返す（CombatHud 10t〔非購読者〕、HuntHud 20t、釣り引き上げ 2t、料理 毎tick 級、Raid 抽出 10t、Core 予備 5t）。
- **仲裁を迂回する直接 `sendActionBar` が 2 箇所**: `fugu-qol/DurabilityAlertFeature.java:450`、`fugu-potions/alchemy/AlchemyCauldronManager.java:577-578`（Core 非配置時の Compat 4 本は仕様上の互換境界）。

### 5.2 BossBar（無仲裁・6 系統が独立）
| 系統 | モジュール | 対象 | 特記事項 |
|---|---|---|---|
| オークション入札タイマー | fugu-auction | **全オンライン** | 入札中ずっと。ワールド/UI 無関係 |
| 釣り大会タイマー | fugu-fishing | **全オンライン** | 毎時 :00。レイド・ハント・ガチャ開封中も無条件 |
| レイド残り時間 | fugu-raid | レイド参加者 | **Companion の `raid_hud_s2c` 購読者には非表示**（RaidHud が代替） |
| ハントボス HP | fugu-rpg | ハントメンバー | **Ashvald のみ非表示**。他ボスは Companion にも出て `TARGET_BAR` と二重 HP 表示 |
| 生活職タイムモード | fugu-rpg | 個人 | Explorer はハント開始時の解除対象外（`JobSkillType.java:15,60-63`）で残り得る |
| ガチャ開封 | fugu-gacha | 開封者 | 自分のバーだけ hide。他バーは残り終了時に位置がシフト |

- バニラ BossBar は複数同時保持で縦積み。Companion 側でバニラ BossBar を隠す mixin はなく、`CombatStudioOverlay` の cut-in 時のみ非表示。
- **`TARGET_BAR`（既定 y≈28..63@360）はバニラ BossBar・`RAID_BANNER`・Ashvald プレート・+30px 下がった `MAP_NAV_HUD` と重なる。**
- レイド中は Companion でレイドバニラバーが消える一方、Fishing/Auction/JobSkill/Gacha バーは抑止されず `RAID_BANNER` に被さる。
- `MapNavHudOverlay` はバニラ BossBar の存在だけを反射で見て +30px 下げる（本数は見ない）。

### 5.3 Title / Subtitle（無仲裁）
- ガチャ開封の 4 段タイトル（`GachaReelGui`）、結果（`GachaFx`）、受取 `announce`（`GachaPullService:5557`）、高レアチケット取得・極上当選 4 秒（`GachaFx`）、カジノ（`CasinoJuice` / `SlotFx`）、ハント警告（`HuntBossKit.warnNear`）、スロット台席/勝利（`SlotFx`）が互いを即座に消す。
- 例: 開封結果タイトル表示直後に `[ 受け取る ]` を押すと `announce` の既定タイトル（0.5/3.5/1.0 秒）が即置換。スロット JACKPOT は `SlotFx.win` → `CasinoJuice.playWinFx(JACKPOT)` が同一精算で連続発火。

### 5.4 チャット下部クリックボタン（ガチャ `[ 受け取る ] [ 再抽選 ]` 等）
- 画面上のチャット HUD は約 10 秒・約 10 行。他通知・オークション/釣り大会ブロードキャスト・画像サムネイルのスペーサー（**1 枚で既定 8 行**、`InlineThumbSettings.java:31`）で押し上げられ、閉じたチャットから消える。
- ガチャ再抽選メニューを開くと旧「操作:」行が残ったまま新メニューが積まれる。古いボタンは押せるがエラー文が返るだけ（安全）。

### 5.5 その他
- **`WelcomeGuideScreen` がガチャ開封中・バニラ BossBar 表示中に割り込める**（`OnboardingWelcomeGate.java:26-40` の入力に該当条件なし）。
- **`HealthNametagService`（fugu-mob-bridge）が全 `Enemy` の `customName` を「❤ cur/max」に上書き**し、ダメージ数字とほぼ同じ高さに重なる。ハント/レイドボスのカスタム名も置換される。
- 通常 TAB パネルはミニマップのみ退避。`TARGET_BAR`・`RAID_BANNER`・`RAID_HUD`・Ashvald・`MAP_NAV`・MarketToast 等は TAB 押下を検査しない（描画順の最終確認は未実機・推測あり）。
- スコアボード: `MoneySidebarHud` のみ。外部/別機能が `setScoreboard` すると奪い合い（5 tick の更新で再登録され得る・推測）。
- `tryGrantFreeSpin`（`GachaPullService.java:4624-4668`）は未使用デッドコード（配線されると「無料スピン！」と開封タイトルが二重発火）。

---

## 6. 既知の残置・未解決（docs 横断）

- **B-261 P2**: 録音/プレビューパネル × 下部 HUD。P3: 狭幅ピッカー重なり。
- **B-288 P2**: 複数行入力 × 下端固定ポップアップ。P3: 入力背景の暗帯。
- **B-245c P2**: 生活 HUD × バニラチャット通知（既定左下）、同意バー × 7 職目カード（一時）。
- **じならし再検証（2026-12-19・静的 UNFIXED）**: **HEUI07**（レイド右パネル×ミニマップ）、**HEUI08**（TARGET_BAR/MAP_NAV/RAID_BANNER 中央上競合）、**HEUI06**（小画面 130% スキルバー右端）、**HUD13**（所持金増減の重ね描き）、HUD17（所持金はエディタ対象外）、IVUI02/03（インベントリ欄が幅/ポーションで消える）、IVUI07、MXUI13/25/29、CMUI10、PL470、PET13（HUD 表示競合）等。
- **B-251/B-268 P3**: ミニマップ端 × バニラ効果アイコン（右上）。**B-242l 付随観察**: ミニマップ右上ベベル × TPS 表記。
- **未検証（ユーザー確認待ち）**: B-292 浮遊 3D アイテム・大文字とタイトル等の重なり、B-239 最終修正の再撮影、B-245c 他 GUI スケールでの重なり、B-288 3 行以上。

---

## 7. 改修候補の優先度（指揮官案・未確定）

| 優先 | 内容 | 対象 |
|---|---|---|
| **P1-A** | **Screen 表示中の HUD 抑止ポリシー統一**（`screen != null` で live HUD を止める共通ゲート。例外は明示。F1 無視の 3 HUD も修正。`TabOverlayScreen`・editor の残存解消） | `fugu-companion-fabric` の各 HUD オーバーレイ |
| **P1-B** | **上部中央・右上の既定位置整理**（TARGET_BAR／RAID_BANNER／Ashvald／MAP_NAV／バニラ BossBar の排他・退避、RAID_HUD×ミニマップ、DUMMY×ミニマップ、市場トースト、HUD エディタの衝突警告/回避） | `fugu-companion-client`＋fabric＋（必要なら server） |
| **P1-C** | **チャット付随 UI の追従・排他・下部 HUD 回避**（パネル下端を入力欄の上端に追従、オートコンプリート×声パネル排他、声パネルを下部 HUD 帯の外へ、LifeHud の ChatScreen 扱い） | `fugu-companion-fabric`（Chat系・VoiceUiLayout・EmojiPickerLayout）＋client |
| **P1-D** | **サーバー表示の仲裁拡張**（BossBar の優先度/単一スロットまたは Companion 集約、TARGET_BAR×ハントボスバー二重解消、Title キュー、チャットクリック行の固定 UI 化検討） | 複数モジュール（gacha/auction/fishing/raid/rpg/core/fabric）横断・要仕様確認 |
| **P2** | 仲裁迂回 2 箇所の移行、HealthNametagService のボス/レイド除外、TAB と HUD の退避、WelcomeGuide 割り込み防止、Onboarding の予約高修正、Jukebox 障害物追加、所持金増減の行分離 | 各モジュール |

> P1-D は複数モジュール横断＋ゲーム体験の仕様判断（BossBar を 1 本に集約するか等）が必要なため、P1-A〜C より重い。段階分けを推奨。

---

## 8. 未確認・前提
- 実機スクリーンショットでの再現確認・GUI スケール実測は未実施（静的解析のみ）。
- 座標は `computeRect` 等の計算値。ユーザーが HUD エディタで動かした位置・スケールには依存しない既定値ベース。
- `HudElementRegistry.addLast` の順序＝描画順（後勝ち）は Fabric API 仕様からの前提。バニラ TAB・バニラ Toast と Fugu レイヤの最終前後関係は未実機確認。
- HINT_PANEL 幅・Money 文字幅・TAB 行数などは仮定値。
- Ashvald 戦・レイド中にバニラ BossBar が併用されるかはサーバー実装依存（上記の通り非 Ashvald ハントは併用）。

---

## 9. ユーザーへの確認事項（ヒアリング）
1. **実際に被って困っている場面**（複数可）: 専用画面/インベントリ/チャットを開いたとき HUD が透ける／チャット画面のポップアップと入力欄・下部 HUD／上部中央のバー同士／右上のミニマップ×かかし・市場トースト・TAB／レイド・ハント中の HUD／その他（具体的な画面・組み合わせ）。
2. **改修スコープの優先**: 全部（A〜D を段階的に）か、まず A+B（HUD 基盤）か、C（チャット）か、D（サーバー表示）まで含めるか。
3. **HUD 同士の望ましい挙動**: 自動回避（重なり検出で退避・押し下げ）／既定位置の整理＋衝突警告／排他（同時表示しない）／現状の自由配置維持。
4. 実機のスクリーンショットがあれば共有（なくても可）。

## 06:44受付のDot静的監査補記（a3ba1464・着工保留）

この補記は当該文書一式の §1〜§19 および提出側のパトロール記録のうち、次の論点に限り優先する。専用音声画面の本人選択は維持する。原本は保存し、静的監査のみ。実装・試験・外部接続・本番・統合・CLOSEDを承認しない。

1. **投稿の確認と出所（P1）**: assetId完全一致は候補の特定に使うが、それだけで正当な送信完了とは扱わない。現行ChatVoiceUi.java:862–901は履歴から本文とクリックコマンドを抽出し、VoiceMessages.java:69,96–105は本文・コマンド・assetIdだけを照合。現在の送信操作・接続・worldに対応し、サーバーが当該投稿を確定した信頼できる結果だと区別できる根拠がない場合はUNKNOWNのまま、再送や保留データの削除を開けない。旧・一般・相反・出所不明の行は確定に使わない。新たな外部問い合わせや実投稿は本監査で行わない。追補261,447,535に優先。
2. **送信呼出し前の失敗**: アンカー取得に失敗して送信呼出しを一度も行っていないと確実な場合は未送信（NOT_INJECTED_CERTAIN→SEND_FAILED）。録音プレビューを保持し、新規のheld/pending/watchを作らない。実際に呼んだ後の例外で結果が不明な場合のみINJECTION_UNKNOWN、再送なし。fake受入は「未呼出しで保持・監視なし」と「呼出し後の不明で再送なし」を別々に確認する。追補638,682に優先。
3. **権限・検証（P1）**: 文書内のG1承認済み記載や静的判定を着工・実行の許可にしない。別に確認できる本人承認記録と対象・環境・範囲が一致した場合だけ、その範囲をG1で行える。G5 main統合とG6本番・外部等は個別承認が必要。未確認なら何も始めない。完成候補は起動前に独立してHEAD・候補出力とSHAを固定し、実ロードSHAを照合。実ロードから同一値を候補に採ったものは診断のみで2 RunのG4合格に数えない。必須HUD代表の実観測ゼロや対象一覧欠落も証跡不足。ゲート計数のみを実描画とみなさない。追補312,316,414–415,488,493,559–561,603、計画監査記録37に優先。
4. **絵文字の読替え**: 可視性取得不能時は、開いた枠だけを維持し候補は描画・消費しない。閉時は無描画・開かずバニラへ。開時の明示閉鎖だけを例外とし、NO_FIT優先と現行復帰規則を維持。閉時に通常条件を満たした場合は開ける。旧表の存在しない行への参照を規範にしない。追補511,523,579を補正し576,649の挙動を維持。

提出者の過去の4班GOは当時の再提出判断で、今回候補の実画面・実送信・本番の検証実績ではない。出所の確認手段は未立証であり、OpenCodeへの通常返却は保留。

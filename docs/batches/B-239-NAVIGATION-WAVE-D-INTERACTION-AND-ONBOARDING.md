# B-239: 導線再編 Wave D — 距離別マルチ対人導線（対面クイックメニュー）＆ 1 章完結オンボーディング・総合ガイド刷新

> **2026-12-18 改訂 V2（最終監査官 2026-12-13 監査版反映＋現行 main 照合＋ユーザー確定 7 項目）**
> - 監査版正本: `C:\Users\12100f\Desktop\監査\B-239-NAVIGATION-WAVE-D-INTERACTION-AND-ONBOARDING.md` の要件（サーバー両時点検証・Fail-Closed・トースト表示確定保存・報酬 PENDING 先保存・復帰通知の重複排除・総合ガイド刷新・2 クライアント実機検証）を全面採用。
> - 現行 main（基点 `47fdde5a`）では **B-236 / B-237 / B-215 が未実装/未マージ**、H キーは既存、釣りは 56 種。これらに合わせて前提・文言・スコープを補正した（詳細: [設計メモ](../audits/2026-12-18-B-239-design.md)）。
> - ユーザー確認 7 項目（2026-12-18）確定: ①入門報酬 Common ガチャチケット×3 ②新規・既存問わず生涯 1 回（既存は過去進捗自動反映・ようこそ画面強制なし） ③メニュー達成は実際の表示成功（経路不問） ④6h 以上不在は復帰 1 行ダイジェストに一本化（既存閾値・設定・手動コマンド不変） ⑤対面の手持ち条件は空手のみ ⑥トースト文言を現行仕様へ整合修正 ⑦B-255/B-242j と並列着手・ファイル非重複厳守。

- **作成日**: 2026-12-12（**2026-12-18 V2 改訂**）
- **状態**: `CLOSED`（実装・単体テスト・独立パトロール・2-Bot fresh/same・実クライアント検証・Visual QA 修正まで完了。検証詳細と残課題は [2026-12-18-B-239-verification.md](../audits/2026-12-18-B-239-verification.md)）
- **ブランチ / Worktree / レーン ID**: `feat/b239-navigation-wave-d` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b239-navigation-wave-d` / `ses_d76bd375bffeSgYBQA54DcBy2i`
- **技術設計正本**: [2026-12-18-B-239-design.md](../audits/2026-12-18-B-239-design.md)
- **参照**: [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) / [LIVE-TEST.md](../ops/LIVE-TEST.md) / [VISUAL-CHECKS.md](../ops/VISUAL-CHECKS.md) / [USER-REAL-CLIENT-TEST-CHECKLIST.md](../ops/USER-REAL-CLIENT-TEST-CHECKLIST.md)
- **本計画フェーズ対象**: `docs`（計画書・設計メモのみ。実装コード・本番・`pins.json`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 未接触）
- **実装フェーズ対象モジュール（10）**:
  - `fugu-core-api`（新規 SPI のみ: `dev.fugu.api.onboarding.JoinDigestGate` / `ChatSummaryProbe` / `SignShopSalesProbe`、`dev.fugu.api.combat.CombatOnboardingQuerySpi`）
  - `fugu-combat`（`CombatOnboardingQuerySpi` プロバイダ登録のみ）
  - `fugu-discord-hub`（`ChatSummaryProbe` 登録・`SummaryCoordinator` の 6h+ 自動要約スキップ・`ChatSummaryService.hasPendingAuto`）
  - `fugu-sign-shop`（`SignShopSalesProbe` 登録・`ShopSalesLedger.hasUnreadOffline`・`ShopNotifier` の 6h+ オフラインまとめスキップ）
  - `fugu-player-ux`（オンボーディングストア/サービス/通信/リスナー・対面クイックアクションサーバー検証・復帰 1 行ダイジェスト・`/onboarding`・初回トースト検知）
  - `fugu-command-hub`（`/kasegi` 総合ガイド刷新・HubCatalog `settings` に再表示 1 枠）
  - `fugu-companion-client`（オンボーディング/クイックアクションのコーデック・純 Java 状態/レイアウト・画面モデル）
  - `fugu-companion-fabric`（`WelcomeGuideScreen`・`OnboardingMiniHudOverlay`・`FirstActionToastOverlay`・`PlayerQuickActionScreen`・Mixin・ネットワーク登録・clientBot シナリオ）
  - `distribution`（`b239-onboarding-and-quick-action` 2-Bot シナリオ・`real-client-test.ps1` の `navigation-wave-d` 2 クライアント対応）
  - `docs`（本計画書・設計メモ・検証/パトロール記録）
- **完全非接触**: 本番 `26.2 - コピー`、`pins.json`、本番 DB/`playerdata`、`docs/STATUS.md`、`docs/NEXT-CONTEXT.md`、`fugu-contracts`、`secrets/`、`ai-worker/`、B-242j 所有の `CombatHudLayoutScreen`/`MapUi*`、釣り UI 群。

---

## 1. 状態・位置づけ

導線再編 4 ウェーブの完結編（Wave D）。Wave A（B-236）・Wave B（B-237）・B-215（左 Alt 遠隔 TAB・`/pay`）は現行 `main` に未実装/未マージだが、H キー・`/menu`・既存コマンド群は揃っているため、**B-215 未統合でも対面クイックメニューと 1 章完結オンボーディングは単独で完結実装できる**（監査版 §1）。左 Alt 案内・遠隔画面は出さず、送金ボタンは正式入口連携まで無効表示とする。

- 遠隔（B-215 将来連携）: 左 Alt 長押しの 4 操作（送金・直接取引・Jukebox 同期聴取・パーティ招待）は **本バッチ対象外**。B-215 合流時に B-239 の対面メニューと共存させる。
- 対面: 目の前の実プレイヤー（`<= 5.0m`）へスニーク＋右クリック（空手のみ）で `PlayerQuickActionScreen` を開く 5 枠。
- オンボーディング: ようこそ画面→達成消滅型 3 ステップミニ HUD→6 種の初回行動トースト→生涯 1 回の入門報酬、復帰 1 行ダイジェスト、`/kasegi` 総合ガイド刷新。

---

## 2. ゴール / 非ゴール（ユーザー確定仕様）

### ゴール
1. **対面クイックメニュー（目の前の実プレイヤーへスニーク＋右クリック・`<= 5.0m`・メインハンド空手のみ）**:
   - 石造りコンパクト浮遊パネル（相手の顔アイコン＋名前ヘッダ、MC UI v2 準拠 `McUiPalette`/`McGuiChrome`）に 5 枠:
     1. `🎲 チンチロ対戦を申し込む`（既存 `/chinchiro <相手>`）
     2. `🪙 コイントス対戦を申し込む`（既存 `/cointoss <相手>`）
     3. `🤝 直接トレード`（既存 `/trade <相手>`・手数料は既存契約のまま）
     4. `💰 コインを送る`（**B-215 の正式送金入口連携まで無効表示**。相手名だけの `/pay` を送金入口と見なさない）
     5. `⚔ レイド / ハントに招待`（既存 `/party invite <相手>`）
   - 対戦・取引・招待の相手側承諾、賭け金・表裏・BO1/BO3 等の条件選択は既存公式フローへ委譲。**独自決済・任意コマンド実行は追加しない**。
   - サーバーは開始時（OPEN_REQUEST）とボタン確定時（ACTION_REQUEST）の両方で同一対象 UUID・接続・同一ワールド・距離・遮蔽のない照準・実プレイヤー/可視/権限を再検証。戦闘モード・交戦状態・制限ワールド（`fugu_raid*`/`fugu_hunt_arena`）・レイドダウンはサーバー正本で拒否（取得不能は閉じる）。消失/観戦/NPC/オフラインは汎用 `UNAVAILABLE` で秘匿。条件不成立時はクライアントで入力を消費しない。
2. **1 章完結リレー式オンボーディング**:
   - **Stage 1 `WelcomeGuideScreen`**: 新規参加者のみ自動 1 回（接続・ワールド・リソースパック安定後、他画面/戦闘/レイド/演出に割り込まない）。H（ふぐメニュー）・G（戦闘モード）の実キー割当を表示（未割当は設定へ案内）。左 Alt は B-215 利用可能時のみ（現行 false）。商人が利用可能なときだけ初期スポーン街案内。**実際に表示成功（画面 init 到達）で `WELCOME_SHOWN` ack・初回消費**（要求送信だけでは消費しない）。既存プレイヤー（初回エントリ時 `hasPlayedBefore()` true）には強制しない。
   - **Stage 2 ミニ HUD『最初の一歩』（独立オーバーレイ・`HudPart` 追加なし・達成で完全消滅）**:
     - ① ふぐメニューを開く — **経路不問で `HubMenuScreen` の実際の表示成功（client ack）**
     - ② 街の商人を 1 人解放 — サーバー正本の商人解放事実（9 商人のいずれか・非同期照会）
     - ③ 6 職から 1 職を選び戦闘モードを試す — クラス選択＋サーバー認可の戦闘モード切替成功の両方（1 秒ポーリング・fail-closed）
     - 全達成で HUD 消滅・初回祝福サウンド＋チャット 1 回・入門報酬を **PENDING 先保存→固定冪等キー `onboarding-v1-<uuid>` で Core `OperationService.executeReward` 非同期付与**（Common ガチャチケット×3・SOURCE 0・郵便）。再表示・再接続・再起動で再付与しない。一時失敗は PENDING 維持で同一キー再試行、競合・異内容は `FAILED_STOP` で停止・記録。
     - 既存者にも過去進捗（商人解放・クラス選択）を自動反映し、新規・既存問わず生涯 1 回の報酬資格。`/onboarding hide|show` でいつでも非表示可。商販/戦闘機能が揃わない環境は案内のみ・達成/失敗/報酬を記録しない。
   - **Stage 3 6 種の初回行動トースト（各生涯 1 回・6 秒・`reduceMotion` 対応・羊皮紙）**: 採掘/伐採、作業台クラフト、金床開放、醸造台開放、かまど/燻製器開放、釣り上げ成功。キャンセル済みイベント・単なる要求では判定しない。レイド/ボス/カットイン/別画面/多忙時は表示せず `TOAST_SUPPRESSED`（ビットを消費しない）。表示開始 ack で初めて生涯ビットを保存。文言は現行仕様（魚 56 種・毎時 00 分から 10 分間の大会・実在する入口のみ）へ整合済み。未提供プラグインのトーストは提案しない。
3. **復帰 1 行ダイジェスト（6h 以上不在時）**:
   - 利用可能なリンクだけを 1 行で表示: `[📖 不在まとめ(/matome)]`（`ChatSummaryProbe` が新着あり・モデル生成はクリック後）・`[📬 未受取の郵便を受け取る(/fugu claim)]`（`MailboxPendingQuery.availableCount > 0`）・`[🏪 看板店の売上履歴(/fugushop sales)]`（`SignShopSalesProbe` 未読あり・表示後消費）。1 つも無ければ送らない。
   - 6h 以上は `JoinDigestGate` により `SummaryCoordinator` の自動要約と `ShopNotifier` のオフライン売上まとめを抑止（既存の閾値・設定値・遅延・手動 `/matome`・売り切れ通知は不変）。6h 未満は既存配信のまま。
4. **`/kasegi` サーバー総合ガイド刷新**:
   - `EarningGuideCatalog.Tab` 先頭に `WALK`（`歩き方・基本操作`・navSlot 1、既存タブは 2〜6 へ連番再配置）を追加し、無引数既定を `WALK` に変更（既存キー・エイリアス・引数は維持）。
   - タイトルを **『サーバー総合ガイド（歩き方＆稼ぎ方）』** へ。基本キー、初期スポーン街の歩き方、3D 家具・設備の買い方（商人解放→購入→`/fugu claim`）、デスキープ/鏡、復帰導線等のカード 6 枚以上。
   - `/menu` `settings` に「ようこそ画面・最初の一歩を見る」再表示 1 枠（`onboarding guide`・閲覧のみで進捗/報酬資格/生涯フラグを初期化しない）。`HOME_RECOMMENDED` は B-236 未実装のため変更しない。

### 非ゴール
- 左 Alt 遠隔 TAB 画面・`/pay` 実装・B-236/B-237 の未完部分（9 カテゴリ再編・右横バニラチップ・全画面戻りボタン）。
- 戦闘中・レイド中のポップアップ、未達成者への機能制限・強制継続、数値・経済バランスの変更、既存コマンド・既存配信の閾値変更。
- 本番配備、`pins.json`、`docs/STATUS.md`/`docs/NEXT-CONTEXT.md` の作業ブランチ上での編集。

---

## 3. ロックした判断（安全契約・互換性制約）

1. **対面操作の Fail-Closed 4 重ガード**: クライアントローカルガード（非戦闘・非制限ワールド・画面なし・非観戦/乗車/使用中・スニーク・空手・非ペット抱っこ・EntityHitResult が他 Player・距離 ≤5m）＋サーバー再検証（開始/実行の両時点・canSee/NPC metadata・LOS レイキャスト・視線角度・戦闘 SPI 取得不能時拒否・レート制限 500ms・セッション TTL 30 秒・単回消費）。条件不成立時は入力を消費しない。拒否理由は不可視対象を明かさない。
2. **専用通信・任意コマンド禁止**: 新規 4 チャネル（`fugu:onboarding_s2c/c2s` magic `FOS1`/`FOC1`、`fugu:quick_action_s2c/c2s` magic `FQS1`/`FQC1`）、版=1・長さ上限・厳格パース。既存 `FPA1`（ペット）流用禁止。クライアントから任意コマンド文字列・任意テキストを受け取らず、サーバー固定 enum→既存公式コマンドテーブル＋サーバー保持の相手名のみ実行。
3. **オンボーディング永続化・冪等報酬**: `plugins/FuguPlayerUx/onboarding.yml`（schema-version 1・UUID 単位・単一ライター順序保証 async 保存・temp/ATOMIC_MOVE・onDisable flushSync・破損退避）。メインスレッド I/O 禁止。報酬は `PENDING`（キー＋内容）を先に耐久保存してから非同期 Core 呼び出し、固定 `onboarding-v1-<uuid>`、`OK`/同一 replay のみ `ISSUED`、競合・異内容は `FAILED_STOP`、一時失敗は PENDING 維持で同一内容再試行。郵便発行と受取を分離。既存者の報酬資格は新規と同じ（ユーザー確定）。
4. **トースト表示確定の永続化**: 未提供・抑制・未表示・切断（ack 前）は生涯ビットを消費しない。`TOAST_SHOWN` ack のみで確定、`pending-toast` の再送とクライアント重複排除、6 種は 2 回目以降再発火しない。
5. **`HudPart` 非追加**: 11 パーツ契約・既存テスト・`CombatHudLayoutScreen`（B-242j 所有）を触らず、独立 `HudElementRegistry` オーバーレイで実装。既存 HUD/トースト/ボス/レイド/カットインと非干渉。
6. **復帰通知の責務分界**: 6h 以上の不在時のみ player-ux ダイジェストが担当（`JoinDigestGate`）。discord-hub/sign-shop は gate がある場合のみ既存 join 自動配信をスキップし、probe を提供。各種閾値・設定・手動コマンド・既存テストの既定挙動は gate 不在/6h 未満で不変。
7. **UI デザイン正本**: 新規画面/HUD/トーストは `McUiPalette`＋`McGuiChrome`・石/木/羊皮紙・非ネオン・1.0x 日本語・WCAG AA。既存 `reduceMotion` 準拠。

---

## 4. 手順 / レーン分割（並列・ファイル非重複）

1. **S**: 共有契約・連携（`fugu-core-api` 新規 SPI、`fugu-combat` プロバイダ、`fugu-discord-hub` probe+gate、`fugu-sign-shop` probe+gate+台帳 peek）
2. **B**: サーバー本体（`fugu-player-ux` 全機能、`fugu-command-hub` 総合ガイド＋設定枠）
3. **C**: クライアント本体（`fugu-companion-client` コーデック/状態/レイアウト、`fugu-companion-fabric` 画面/オーバーレイ/Mixin/通信/単体テスト）
4. **D**: 検証ハーネス（`src/clientBot` の `navigation-wave-d`＋peer シナリオ、`distribution/live-test/scenarios/b239-onboarding-and-quick-action.mjs`、`real-client-test.ps1` 2 クライアント対応の最小変更）
5. 実装は **Muse Ember 1.1-max** 並列サブエージェントに委譲（指揮官は実装しない・自己検証禁止）。S/B/C/D は上記ファイル所有で非重複。S の SPI シグネチャは設計メモ §3-1 で確定済みのため B/C/D と並列着手可能。
6. 検証は予約キュー経由（`slot-2`→`slot-3`→`slot-1` 優先・`user` ブロック回避）。詳細は設計メモ §3〜§5。

---

## 5. 完了条件（品質ゲート＆証跡規律）
1. 対象全モジュール単体テスト `--rerun-tasks` 全 PASS（既知環境依存 2 件を除く）＋`:fugu-companion-fabric:jar`＋`compileClientBotJava`、`BOT_HITS=0`/`JIJ_BOT_HITS=0`。必須証明 ①②③ は設計メモ §4-1 の通り。
2. 独立 Read-Only コードパトロール **異種混成 4 体並列**（`Muse Ember 1.1-max` ×3 ＋ `SubQ Savant 1.4-max` ×1、観点分割）で `P0=0 / P1=0`。記録: `docs/audits/2026-12-18-B-239-patrol.md`。
3. 2-Bot ライブテスト `b239-onboarding-and-quick-action` **2 回連続 PASS（`fuguVia=0`）** — 異なる 2 組の新品データ＋同一データ再接続/再起動で、成立/拒否/永続性/報酬 1 回・二重付与 0・誤消費 0・無限再試行 0。画面の代用にしない。
4. 実クライアント OpenGL `navigation-wave-d -RequireCompanion`（host+peer 2 クライアント）**2 回連続 PASS（`fuguErrors=0`）**＋スクリーンショット証拠（`docs/audits/2026-12-18-B-239-evidence-shots/`、検証結果文書と同場所・日時/手順対応）＋独立 Visual QA `P0=0 / P1=0`。証拠の無いゲーム内主張は未検証と明記。
5. 結果・未検証項目・JAR/コミット/スロット情報を `docs/audits/2026-12-18-B-239-verification.md` に記録。本計画書を `CLOSED` 化。ユーザー実機手触り確認は残課題として明記。本番未接触。

---

## 6. 実装チャットへの依頼文（着手用テンプレート）

```text
最新の AGENTS.md・docs/NEXT-CONTEXT.md・docs/batches/B-239-NAVIGATION-WAVE-D-INTERACTION-AND-ONBOARDING.md・docs/audits/2026-12-18-B-239-design.md を読むこと。作業ツリーは feat/b239-navigation-wave-d（C:\Users\12100f\.local\share\opencode\worktree\779a04\b239-navigation-wave-d）、レーン登録済みである。担当レーンの所有ファイル以外は編集せず、B-242j 所有の CombatHudLayoutScreen/MapUi* と釣り UI、本番・pins.json・docs/STATUS.md・docs/NEXT-CONTEXT.md には触れないこと。設計メモ §3 の確定契約（専用チャネル/magic、SPI シグネチャ、空手のみ、サーバー両時点検証、報酬 PENDING 先保存＋onboarding-v1-<uuid>、6h+ 復帰ダイジェスト一本化、HudPart 非追加、現行整合トースト文言、/kasegi 総合ガイド）に厳密に従い実装し、単体テスト全 PASS・BOT_HITS=0 を確認したら報告すること（自己パトロールはしない）。
```

# B-300: /fugu と かんたラボの仕様更新（既存記述の最新化）＋ かんたラボ AI 検索強化

- **状態**: `CLOSED PASS`（2026-12-20 実装・検証完了。詳細は [検証記録](../audits/2026-12-20-B-300-verification.md)）
- **作成日**: 2026-12-20
- **基準 main**: `13a2f10f`（2026-12-20 05:19 JST 時点）
- **作業ブランチ / worktree**: `feat/b269-fugu-page-current` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b269-fugu-page-current`（前回 B-278 と同一レーン継続）
- **設計メモ（契約正本）**: [2026-12-20-B-300-spec-refresh-search-design.md](../audits/2026-12-20-B-300-spec-refresh-search-design.md)
- **対象**:
  - `/fugu`（Minecraft の案内）: `C:\Users\12100f\Desktop\Platform\services\site-hub\src\site_hub\web\fugu.html`、`Platform\services\site-hub\tests\test_site_hub.py`
  - かんたラボ（KantaLab / `https://knt5.com/progress/`）: `Platform\services\mc-live-hub\src\mc_live_hub\catalog\collector.py`、`services\ai_search.py`、`web/index.html`、`web/lab.js`、`web/lab.css`、`tests/test_ai_search.py`、`tests/test_collector.py`、`tests/test_frontend_routes.py`
  - 計画・設計・検証・証跡: `docs/batches/`・`docs/audits/`（本 worktree）
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、本番 DB/`playerdata`/`bags.yml`、`secrets/`・APIキー・webhook URL、`ai-worker/`、`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`（作業ブランチでは編集しない）、`じさく` のゲーム本体コード、Platform の他サービス（cloudflared・workspace-api・kanta-cloud・feedback-docs・discord-bridge）は未変更。他レーンの同時変更を上書きしない。KantaLab は編集直前の現物へ最小 edit で追記する。
- **バックアップ**: `%LOCALAPPDATA%\Temp\opencode\b300-backup\` に変更予定 10 ファイルと `manifest.json`（SHA-256）、`catalog-before.json`（変更前カタログ: features 77 / commands 74 / rates 79、version `v-e53d5368a8b6a6b5`）を保存済み。

---

## 1. ユーザー確定仕様（2026-12-20 質問ツール回答）

| 論点 | 確定内容 |
|---|---|
| 「マインクラフトボード」の対象 | **`/fugu`（Minecraft の案内）** |
| 仕様の更新内容 | **既存記述の最新化が中心**（新機能の大規模追加はしない。ただし既存記述と実装が矛盾する箇所は現行 main に合わせて書き換える） |
| 検索強化の方向 | **かんたラボの AI 検索を改善**（`/fugu` への検索追加はしない） |

元依頼（2026-12-20）: 「カンタラボとマインクラフトボードの仕様の更新どちらもしてほしい／多分AIに仕様を聞くやつを流用して、検索機能も強化できると思うので、そちらも更新しつつ、反映してください」

---

## 2. ゴール / 非ゴール

### ゴール
1. **`/fugu` の既存記述を main `13a2f10f` に合わせて最新化**（2026-12-20 時点の開発版スナップショットへ日付更新）:
   - ガチャ: 手持ちチケット右クリックのチェスト UI 廃止・浮遊 3D アイテム＋3 段階開示・チャット下部の受け取る/再抽選ボタン（`B-292`/`B-294`）、`/gacha accept`・`/gacha reroll`・履歴/図鑑タブ（`B-279`）、50 連天井の維持。
   - 生活職: 非メインの作業 XP 50%（コインは 100%・依頼固定 XP は共通満額）、Lv60/80/100 マイルストーンはメイン限定（`B-284`）、達人マスタリー M1〜M10・週次巨匠試練・達人図鑑 35 枠（`B-283`）、準備中範囲の明記を維持。
   - チャット・ボイス: 最大 30 秒録音→プレビュー→送信、Discord 連携送信・公開チャットのクリック再生・7 日保存・10 秒間隔（`B-261`）、`Shift+Enter` 改行・`Ctrl+V` 画像貼り付け・`U` キー廃止（`B-288`）。実マイクの聴感・Discord→MC 実受信は未確認として留保。
   - ボス残滓: ハント 5 体＋レイド 4 体の計 9 種（`B-251`）に更新し「レイド側は準備中」を削除。個別残滓名は列挙しない。
   - スロット: 全体告知は ×12 以上の当選のみ（既定・`B-289`）。
   - マップ: Web 版リアルタイムマップ／囁き連携を開発版実装として記載（`B-242`。公開 `knt5.com/map` は現状 404 のため「公開提供は未確認」と明記）。
   - 更新履歴に 2026-12-20 エントリを追加し、既存履歴は当時の記録として保持。
   - 既存アンカー・共通ナビ・デザイン規則・公開安全境界・必須テスト文言を維持。
2. **かんたラボの既存カタログ記述を main `13a2f10f` に合わせて最新化**（新規 feature/rate カードは追加せず、件数・順序を維持）:
   - コマンド辞典の古い記述: `/gacha`（90 連→50 連天井・accept/reroll 追加）、`/fish`（全 35 種→全 67 種）、`/hunt`（4 ボス→5 ボス）、`/menu`（M/H→H キー）、`/jobskill`（R/G→生活モード `;` / `'`）、`/coords`（`party` 追加）、`/raid`（`ui` 追加）、`/life`・`/life1`・`/life2`・`/ai`・`/map`・`/discordstatus` の日本語プレイヤー向け説明整備（検証専用の内部文言を除去）。
   - 確率・数値一覧: ガチャ天井 50 連、釣り全 67 種（Common 20 / Uncommon 19 / Rare 14 / Epic 11 / Legendary 3）・図鑑報酬合計 249,000 コイン、ハント 5 ボス、ペット 7 種族固有パッシブ、スロット告知 ×12、ボス残滓 9 種の注記更新。
   - 既存 showcase カードの古い数値: ガチャ 90 連→50 連、釣り 35 種→67 種と報酬、ハント 4→5 ボス/全 8→9 体、ペット 6→7 種族、レイド Tier 1〜3/3 体→Tier 1〜4/4 体、トレーダー 8→9 人。古いスクリーンショットキャプションの数値も中立化。
   - 既存カードの仕様追記: ガチャ最上位カードへ履歴/図鑑タブ（保持 300 件/人・直近 30 件を 10 件/ページ・極上 4 種当選マーク）、生活職カードへ達人マスタリー/週次巨匠試練/達人図鑑/ボス残滓加工、チャットカードへ複数行入力・Ctrl+V 画像貼り付け・U キー廃止。
3. **かんたラボ AI 仕様検索の強化**（API レスポンススキーマは不変）:
   - カタログ最新化に伴い、新仕様の語句（マスタリー・巨匠の試練・複数行入力・Ctrl+V・履歴/図鑑・ボス残滓・スロット告知など）で正しい feature/command/rate が上位に出るようにする。
   - 検索品質改善: ①単漢字＋送り仮名語（例:「釣り」）の主語抽出、②「サブ」が「サブスク」に誤一致する短語誤爆の防止、③該当なし時の「もしかして」候補提示（カタログ内の feature 名・コマンド・数値名から文字バイグラム類似で最大 3 件を `answer_points` に提示）。同点時の既存順位契約（汎用語 `3D` 等）は維持する。
   - 検索 UI 強化: 入力中のリアルタイム検索候補ドロップダウン（feature/command/rate を最大 6 件、矢印キー・Enter・Esc・クリック対応、`aria-*` 付き、既存の `innerHTML` 禁止・CSS 禁止規則を遵守）と、最新仕様のワンタップ例チップ 2 件追加（既存 5 チップの順序は維持）。
4. **品質ゲート**: `site-hub`／`mc-live-hub` pytest 全件 PASS、`node --check lab.js` PASS、実ブラウザ E2E（Desktop/Mobile・実クリック・コンソール/HTTP エラー 0・横溢れ 0）、独立パトロール 4 体（Read-Only）P0/P1=0、独立 Visual QA（画像対応モデル）P0/P1=0、検証記録・証跡・計画 CLOSED 更新。KantaLab は共有 `:8002` を再起動して公開反映を確認。

### 非ゴール
- `/fugu` への検索機能追加、新規大規模セクション・新機能カードの追加（最小限の既存記述の書き換えのみ）。
- KantaLab の feature/rate 件数・並び順の変更、新規 API・DB・認証・SSE の変更。
- ゲーム本体（`じさく` 配下）のコード・数値・確率・価格・設定・DB の変更。
- 本番サーバー・`pins.json`・秘密・他 Platform サービス・cloudflared の変更。
- Git の `main` 統合・worktree 片付けは当初非ゴールだったが、完了後の追補で実施（`main` 統合 `66a9df68`・merge lease `lease-5fec30485ce7`・ブランチ/worktree 削除済み）。

---

## 3. 根拠（現行確認の要約。詳細は設計メモ）

| テーマ | 根拠（main `13a2f10f` 時点） |
|---|---|
| ガチャ | `B-279`（50 連天井・履歴 300 件/人・直近 30 件を 10 件/ページ・図鑑 11 レアリティ＋極上 4 種・再抽選）、`B-292`（チェスト UI 廃止・浮遊 3D アイテム・3 段階開示・レベル溜め・チャット下部ボタン・`/gacha accept`・`/gacha reroll`）、`GachaCommand.java` 実装 |
| 生活職 | `B-283`（達人マスタリー M1〜M10・25,000XP ごと・上限 250,000・CD -1%/ランク最大 -10%・M1/2/5/8/10・週次巨匠試練 最大 2 枠/週・月曜 02:00 JST・達人図鑑 35 枠）、`B-284`（非メイン XP 50%・コイン 100%・Lv60/80/100 メイン限定・Lv10/25/40 全職・依頼固定 XP 不変） |
| チャット | `B-261`（録音 30 秒・プレビュー・Discord 送信・公開チャットのクリック再生・7 日保存・10 秒間隔。実マイク聴感・Discord→MC 実受信は未確認）、`B-288`（Shift+Enter 改行・Enter 送信・Ctrl+V 画像貼り付け・U キー廃止・J ファイル選択維持）、`B-276`/`B-281` |
| 残滓 | `B-251`（9 ボス残滓: ハント 5＋レイド 4。ハント日次上限 3・アシュヴァルド 2、レイドは抽出成功で全員 1＋MVP+1・上限なし、取引不可・売却 0C・死亡保持）、`BossResidueCatalog.java` |
| 釣り | `B-255`（全 67 種: Common 20 / Uncommon 19 / Rare 14 / Epic 11 / Legendary 3、溶岩 4・エンド 3、マイルストーン 10/20/30/35/45/56/67 = 2k/5k/12k/30k/40k/60k/100k 計 249,000＋称号） |
| ハント | `B-209`（第 5 ボス灰燼の覇王アシュヴァルド）、`HuntLobbyScreen` の 1〜5 キー対応。`plugin.yml` の 4 ボス表記は古いため実装・バッチ記録を優先 |
| ペット | `B-183`（熱帯魚を加えた全 7 種族・アクアの癒し）、`B-201` |
| レイド | `B-149`→`B-173`→`B-230` で Tier 1〜4・固有ボス 4 体（ヴォイド・ソヴリン含む） |
| トレーダー | 全 9 名（`B-147`/`B-151` 以降） |
| スロット | `B-289`（全体チャット＋Discord 告知は ×12 以上の当選のみ・既定 12） |
| Web マップ | `B-242` main 統合済み（Web 3D/2D・囁き連携）。公開 `https://knt5.com/map` は現状 404・gateway 未起動のため「公開提供は未確認」と記載 |
| キー | `CombatKeyBindings.java`（G/Q/E/R/Z/X/F/V/C/I/K/L）、`FuguCompanionClient.java`（J / `;` / `'`）、`HubClientMod.java`（H）。`/menu` の M/H・`/jobskill` の R/G 表記は古い |
| 現行カタログ | 変更前 API スナップショット: features 77 / commands 74 / rates 79（`b300-backup/catalog-before.json`） |

---

## 4. 実装概要（詳細・旧→新の対応は設計メモ）

1. **L1 `fugu.html`（ember-max）**: 日付 2026-12-20 化、キー行（Ctrl+V / Shift+Enter）、ボイス節・新コンテンツカード・世界ルール・FAQ のボイス更新、ガチャ節・コマンド・開始手順の浮遊演出/履歴図鑑/accept/reroll 更新、生活職節の B-283/B-284 追記、ボス残滓 9 種化、Web マップ記述、スロット告知、履歴 12-20 追加。既存アンカー・CSS クラス・ナビは不変。
2. **L2 `collector.py`（ember-max）**: コマンド辞典の古い記述更新、`/life`・`/life1`・`/life2`・`/ai`・`/map`・`/discordstatus` の日本語化/内部文言除去、rates の数値修正（`rate-gacha-pity` の 50 連化含む）、既存 feature カードの古い数値・仕様追記、キャプション中立化。新規 feature/rate は追加しない。
3. **L3 `ai_search.py`（ember-max）**: 主語抽出の改善（単漢字＋送り仮名語）、短語誤爆防止（「サブ」vs「サブスク」）、新仕様の同義語・ひらがな展開、no-match 時の「もしかして」候補提示。既存の全プロンプト防御・ハルシネーション検証・キャッシュ・公開安全検証・同点時の順位契約は不変。
4. **L4 `index.html` / `lab.js` / `lab.css`（ember-max）**: AI 検索入力のリアルタイム候補ドロップダウン（`#aiSuggestions`、role/aria、最大 6 件、キーボード・クリック、DOM API のみで `innerHTML` 不使用）、新チップ 2 件追加（既存 5 件の後ろ）。`!important`・`-gradient(`・`box-shadow` 禁止を遵守。
5. **L5 テスト（ember-max。L1〜L4 の後に実施）**: `test_site_hub.py`・`test_collector.py`・`test_ai_search.py`・`test_frontend_routes.py` を新仕様に更新し、回帰テスト（新語句の検索上位・もしかして・誤爆防止・候補ドロップダウン・新数値・禁止語/古い数値の除去）を追加。
6. **指揮官**: 検証（pytest 全件・node check・実ブラウザ E2E・API/公開確認）、独立パトロール 4 体＋Visual QA、`:8002` 再起動と公開反映、検証記録・証跡・計画 CLOSED 更新。

---

## 5. 検証・完了条件

- [x] **バックアップ**: `%LOCALAPPDATA%\Temp\opencode\b300-backup\`（manifest・catalog-before）保存済み。編集直前に現物 SHA-256 を再確認。
- [x] **単体**: `site-hub` pytest 全件 PASS、`mc-live-hub` pytest 全件 PASS（件数・実行ログ保存）、`node --check lab.js` PASS。
- [x] **実ブラウザ E2E**（Chrome headless CDP・実クリック）:
  - `/fugu`（Desktop 1440 / Mobile 390）: 更新文言（2026-12-20・Ctrl+V・Shift+Enter・達人マスタリー・巨匠の試練・浮遊・9 種・×12 等）表示、旧文言（U のクリップボード・ボイス準備中・レイド残滓準備中・90 連・全 35 種）なし、横溢れ 0、エラー 0、スクリーンショット保存。
  - `/progress/`（Desktop/Mobile）: 候補ドロップダウンの表示→矢印キー→Enter/クリックで AI 検索実行、新チップ、更新語句（「達人マスタリー」「手持ちチケットの開封演出」「釣りは何種類」「複数行入力」）で正しい結果表示、確率一覧の 50 連/67 種/5 ボス/7 種族、コマンド一覧の日本語化、横溢れ 0、コンソール/HTTP エラー 0、スクリーンショット・`report.json` 保存。
- [x] **公開反映**: `site-hub`（8780 → `https://knt5.com/fugu`）はディスク読込のため即時反映を確認。`mc-live-hub` 共有 `:8002` は他レーン非干渉を確認のうえ再起動し、ローカル/公開 `https://knt5.com/progress/` の `/api/lab/catalog` と画面で反映確認。他サービス・cloudflared は変更しない。
- [x] **独立パトロール 4 体**（`ember-patrol`×3＋Savant×1、Read-Only・観点/ファイル分割）: 全員 **P0=0 / P1=0**（指摘は修正→再確認）。
- [x] **独立 Visual QA**（画像対応モデル）: Desktop/Mobile スクリーンショットで **P0=0 / P1=0**。
- [x] **記録**: `docs/audits/2026-12-20-B-300-verification.md`、証跡 `docs/audits/2026-12-20-B-300-evidence-shots/`、パトロール/Visual QA 記録、本計画の CLOSED 更新。
- [x] **保護確認**: 本番・`pins.json`・秘密・他サービス・ゲーム本体は未変更、他レーン変更を保持。`STATUS.md`/`NEXT-CONTEXT.md` は作業ブランチでは未変更とし、main 統合記録で更新。
- [x] **main 統合・片付け**: docs を `feat/b269-fugu-page-current` にコミット（`22bb18fc` ほか）し `main` 統合 `66a9df68`。merge lease `lease-5fec30485ce7` を release 後に `lane-done`、worktree とブランチを削除し `check-main-clean` 確認。

---

## 6. 実装チャットへの依頼文（要点）

- 対象ファイルは設計メモの該当箇所のみ **最小 edit**。全体上書き・無関係な整形・リファクタは禁止。
- 数値・固有名詞は設計メモの確定値のみ使用。不確かな表現を追加しない（未確認は「未確認」と明記）。
- 公開安全: `B-xxx`・内部モジュール名・ポート・私用 IP・内部サービス名・ボット名・秘密を公開 HTML/JS/カタログに入れない。
- テスト禁止規則: `lab.js` に `innerHTML`/`outerHTML`/`insertAdjacentHTML`/`document.write` 禁止、`lab.css` に `!important`/`-gradient(`/`box-shadow` 禁止、`index.html` に `innerHTML` 等禁止。
- 各レーン完了時は変更ファイル・差分概要・自己チェック結果（自己検証は独立パトロールを代替しない）を報告すること。

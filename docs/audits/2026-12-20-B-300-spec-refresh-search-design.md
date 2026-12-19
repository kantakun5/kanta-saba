# B-300 設計メモ: /fugu・かんたラボ仕様更新（既存記述の最新化）＋ かんたラボ AI 検索強化

- 日付: 2026-12-20
- 計画書: [B-300-FUGU-KANTALAB-SPEC-REFRESH-AND-AI-SEARCH.md](../batches/B-300-FUGU-KANTALAB-SPEC-REFRESH-AND-AI-SEARCH.md)
- 基準 main: `13a2f10f`（2026-12-20 05:19 JST）
- 本書は実装担当・パトロール・Visual QA の契約正本。ユーザー確定: 対象「マインクラフトボード」= `/fugu`、仕様更新は既存記述の最新化中心、検索強化は「かんたラボの AI 検索を改善」（`/fugu` に検索は追加しない）。
- 変更前バックアップ: `%LOCALAPPDATA%\Temp\opencode\b300-backup\`（`manifest.json`・各ファイル・`catalog-before.json`）。

---

## 1. 現行確認（接続点）

### 1.1 `/fugu`
- `Platform/services/site-hub/src/site_hub/web/fugu.html`（102,061 B / 1,109 行、12/19 11:14 版）
- 主要アンカー: `#join` `#before-join` `#install` `#vanilla` `#start` `#new-content` `#cooking` `#fishing` `#alchemy` `#lounge` `#life` `#raid` `#economy` `#map` `#voice` `#team` `#commands` `#money` `#gacha` `#enchant` `#rpg` `#jobs` `#hunt` `#travel` `#world` `#faq` `#history`（不変）
- 既存テスト `site-hub/tests/test_site_hub.py` は 19 トークン・禁止語（私用 IP/内部語/`B-xxx`/`fugu-[a-z]`/`plugin.yml`/`.java`）・CSS セレクタ・必須政策文言・古い数値の除去を検証。
- 現在の誤り/古い記述:
  - 日付: 2026-12-19 時点（hero 42/45、新コンテンツ 177、FAQ 923）。
  - 120 行: `<kbd>U</kbd> クリップボード画像`（B-288 で U キー廃止・Ctrl+V 統合）。
  - 163/668/673/710/712: ガチャの手持ち開封が旧説明（B-279/B-292 未反映）。
  - 216/518–526/908/971–973: ボイスメッセージが「開発版 UI・実マイク/Discord 送受信は準備中」（B-261 で実装済み）。
  - 384/397–399/967–969: 生活職に B-283 達人マスタリー/週次巨匠試練/達人図鑑、B-284 非メイン XP50%・Lv60/80/100 メイン限定が未反映。
  - 513: 「Web 版の地図表示や囁き連携は準備中（未確認）」（B-242 で main 実装済み。ただし公開 `/map` は現状 404）。
  - 718: スロット告知 ×12（B-289）未記載。
  - 904: 「ハント5体の残滓…レイド側の残滓は準備中」（B-251 で 9 種＝ハント5＋レイド4 実装済み）。
  - 履歴に 2026-12-20 エントリなし。

### 1.2 かんたラボ
- `Platform/services/mc-live-hub/src/mc_live_hub/catalog/collector.py`（473,818 B）
  - `_COMMAND_JA_GLOSSARY`（L1245〜）がコマンド説明・usage・改名チップを上書き。
  - `_collect_rates`（L3080〜）が確率・数値カードを生成。
  - `_CURATED_BATCH_FEATURES`（L46〜）に 79 件の showcase（最新: `feat-gacha-held-ticket-floating-reveal`）。
  - 現在カタログ: features 77 / commands 74 / rates 79（`catalog-before.json`）。
- `services/ai_search.py`（65,982 B）: `_expand_terms_detailed`→`_score_and_collect`→`AISearchService.search`（LLM→fallback）、シノニム群 `_SYNONYM_GROUPS`、`_HIRAGANA_TO_CANONICAL`、`build_local_fallback_response`、`_validate_no_hallucinated_commands`。
- `web/index.html`（12,288 B）: `.ai-search-card` 内 `#aiSearchForm`・`#aiQueryInput`・`#aiChips`（5 チップ、Jukebox→Gacha の順序テストあり）。
- `web/lab.js`（188,872 B、12/20 00:27 他レーン更新済み）: `runAiSearch`/`renderAiResultContent` 等（L3410〜）。`innerHTML`/`outerHTML`/`insertAdjacentHTML`/`document.write` 禁止テストあり。`state` に `features`/`commands`/`rates`/`aiSearchSeq` を保持。
- `web/lab.css`（55,915 B）: `.ai-search-card` 等。`!important`・`-gradient(`・`box-shadow` 禁止。
- テスト: `test_ai_search.py`（多数のシノニム境界・上位表示テスト）、`test_collector.py`（fixture ベース。`/menu` usage、`/fish` usage、`/hunt` desc、`rate-hunt-colosseum-4bosses` の `全4ボス体制` 等を検証）、`test_frontend_routes.py`。

### 1.3 実装根拠（読取確認済み）
- `B-279-GACHA-OVERHAUL.md` / `2026-12-19-B-279-gacha-design.md`: 本体天井 **50 連**（49 回未達の次の 50 回目）、主帯 90%/上振れ 10%、Lv2048、日次購入 5 枚、無料+1 3.0%、極上 0.0001%、履歴 300 件/人・直近 30 件を 10 件/ページ、図鑑 11 レアリティ＋極上 4 種当選マーク。
- `B-292-GACHA-HELD-TICKET-FLOATING-REVEAL.md` / `GachaCommand.java`: 手持ちチケット右クリックでチェスト UI なし、浮遊 3D アイテム＋3 段階開示（①アイテム→②エンチャント→③レベル溜め→Lv.）、チャット下部 `[受け取る]` `[再抽選]`、`/gacha accept`、`/gacha reroll [full|item|enchant|level|cancel]`。
- `B-283-LIFE-WAVE-C.md` / `B-284-LIFE-MAIN-SUB-DIFFERENTIATION.md`: 非メイン作業 XP 50%（コイン 100%）、メイン 2 枠 +20%、依頼固定 XP 不変。Lv10/25/40（1,500/3,500/7,000C）全職、Lv60/80/100（12,000/20,000/35,000C）メイン限定。達人マスタリー M1〜M10（Lv100 後の JOB_XP 1:1、25,000XP/ランク・上限 250,000、CD -1%/ランク最大 -10%、M1 バッジ・M2/M5 極意パッシブ・M8 極意レシピ・M10 称号「究極」、実スキル効果は準備中）。週次巨匠試練（メイン Lv100・最大 2 枠/週・月曜 02:00 JST 週キー・選択固定・ボス加工品 1 個 or 当該職作業 XP 2,000 → マスタリー 5,000XP＋巨匠の証 1・コイン/通常 XP なし）、達人図鑑 35 枠（7 職×5、装飾中心）。準備中: 依頼リロール、Lv40 進化/Lv60 マルチ実効果、マイルストーン受取、生活技スロット実効果。
- `B-261` / `B-288`: ボイス最大 30 秒、停止後プレビュー（再生/送信/破棄）、Discord 連携チャンネルへボイスメッセージ送信、公開チャット `[ボイス] 名前 ▶ m:ss` をクリックした本人だけ再生（自動再生なし・同時 1・停止可・画面/切断で停止）、7 日保存、10 秒間隔（既定）。未確認: 実マイクの聴感・Discord→MC 実受信 E2E。文字チャット: Shift+Enter 改行・Enter 1 通送信、Ctrl+V でクリップボード画像貼り付け（画像がある場合のみ）、U キー廃止、J ファイル選択維持。
- `B-251` / `BossResidueCatalog.java`: 9 ボス残滓（ハント: ニッキルム/チョガス/イグニスレックス/グラキエス/アシュヴァルド＝5、レイド: アイアン・ウォーデン/アーク・リッチ/フォージ・タイタン/ヴォイド・ソヴリン＝4）。ハントは日次初回 1＋MVP+1＋追加 25%、日次上限 3（アシュヴァルド 2）、東京 02:00。レイドは抽出成功で参加者全員 1＋MVP+1、日次上限なし。取引・オークション・看板店・村人/ミニオン売却・ガチャ・ホッパー・クラフト・自動作業台・入れ子容器不可、売却 0C、死亡保持。
- `B-255` / `FishingConfig.java` / `FishCatalog.java`: 全 67 種（Common 20 / Uncommon 19 / Rare 14 / Epic 11 / Legendary 3）、溶岩 4・エンド 3、マイルストーン 10/20/30/35/45/56/67 = 2,000/5,000/12,000/30,000/40,000/60,000/100,000（合計 249,000）、全 67 種で称号「海神の釣り師」。
- `B-209`: 協力ハント第 5 ボス「灰燼の覇王・アシュヴァルド」（★★★★★、基礎 HP 10,000、人数 +45%/人＝4 人 23,500）。
- `B-183`: 熱帯魚追加で全 7 種族（熱帯魚パッシブ「アクアの癒し」）。
- `B-173` / `B-230`: レイド Tier 1〜4（Tier 4 深淵）、固有ボス 4 体。
- `B-289`: スロット全体告知（MC チャット＋Discord）は ×12 以上の当選のみ（既定 12、設定変更可）。チケットボーナス告知は従来どおり。
- `B-242`: Fugu Map Web 3D/2D リアルタイムマップ＋囁き連携は main 統合済み。公開 `https://knt5.com/map` は 404、gateway 未起動のため「公開提供未確認」と記載。
- キー: `CombatKeyBindings.java`（G/Q/E/R/Z/X/F/V/C/I/K/L）、`FuguCompanionClient.java`（J / `;` / `'`）、`HubClientMod.java`（H）。

---

## 2. `/fugu` 変更契約（既存記述のみ。新規セクション/新機能列挙はしない）

> 行番号は変更前の目安。文言は意味を保ちつつ自然な日本語でよいが、下記の確定事実・禁止語条件を守る。既存の CSS クラス・アンカー・ID・ナビ・デザインは不変。

1. **スナップショット日付**
   - 42/45/177/923 行の「2026-12-19 時点」→「2026-12-20 時点」（履歴内の 12-19 は保持）。
2. **キー・入力**
   - 120 行: `J 画像ファイル / U クリップボード画像` → `J 画像ファイル / Ctrl+V クリップボード画像 / Shift+Enter 改行`（`Ctrl+V`・`Shift+Enter` の文字列を含める）。
   - 524 行: ボイス節の画像案内を `J` ファイル選択＋`Ctrl+V` 貼り付け＋`Shift+Enter` 改行・`Enter` 送信に更新。
3. **ガチャ（既存箇所の更新）**
   - 163 行（はじめの一歩）: チケット右クリック開封が浮遊 3D＋大きな文字の演出＋チャット下部の「受け取る」「再抽選」ボタンになることを反映。`/gacha open10` は同レア最大 10 枚・極上は 1 枚ずつ右クリック。
   - 668 行（ガチャ概要「開封」）: 右クリックでチェスト画面なし・浮遊 3D アイテム・3 段階開示（①アイテム→②エンチャント→③レベル溜め→Lv.）・結果後はチャット下部の「受け取る」「再抽選」ボタン。`/gacha open10`・`/gacha pull` の既存説明は維持。
   - 673 行（`/gacha` 説明）: 3 タブ目「履歴・図鑑」（直近 30 件を 10 件/ページ・保持 300 件/人、11 レアリティのレベル帯・極上 4 種の当選マーク）と、`/gacha accept`・`/gacha reroll [full|item|enchant|level|cancel]` を追記。
   - 710 行: 結果後の再抽選メニュー（全部/アイテム/エンチャント/レベル/やめる）と `/gacha accept`・保留分は `/gacha claim` を案内。
   - 712 行: 極上チケットは 1 枚ずつ右クリックで開封する一文を追加（当選率 0.0001%・景品説明・合成経路は維持）。
   - 718 行（スロット）: 「全体チャットと Discord への当たり告知は ×12 以上の当選のみ（既定・設定で変更可能）」を追記。
   - コマンド一覧（569–577 行）: ガチャカードに `/gacha accept`（結果受取）・`/gacha reroll [full|item|enchant|level|cancel]`（再抽選）を追加。`/gacha open10` の「極上は開けられません」は維持。
4. **ボイスメッセージ（既存箇所の更新）**
   - 216 行（新コンテンツカード）: 「開発版のUI…準備中」→ 最大 30 秒録音→プレビュー（再生/送信/破棄）→送信、Discord 連携チャンネルへ送信、公開チャットの `[ボイス]` 行をクリックした本人だけ再生（自動再生なし・開発版）に更新。
   - 518–526 行（`#voice`）: 実装済み仕様へ書き換え。
     - チャット画面のマイクボタンから最大 30 秒録音、停止後プレビューで再生/送信/破棄。
     - Discord 連携チャンネルへボイスメッセージとして送信、公開チャットに `[ボイス] 名前 ▶ m:ss` 行。行クリックで本人だけ再生（自動再生なし・同時 1 件・停止可・画面を閉じる/切断で停止）。
     - 音声は 7 日保存、送信間隔 10 秒（開発版の既定値。公開サーバーの実効設定と異なる場合あり）。
     - 文字チャットは Discord 連携・絵文字・画像共有対応。画像は `J` ファイル選択／`Ctrl+V` クリップボード貼り付け、入力は `Shift+Enter` 改行・`Enter` 送信。
     - 留保: 実マイクの聴感・Discord→ゲーム内の受信動作は実機環境での確認が必要（未確認）。
   - 908 行（世界ルール Discord 行）: ボイス「準備中」を実装済み説明に更新し、`Shift+Enter`／`Ctrl+V` を追記。
   - 971–973 行（FAQ ボイス）: 同上（30 秒・プレビュー・Discord 送信・クリック再生・7 日保存・10 秒間隔・実マイク聴感/Discord→MC 未確認）。
5. **生活職（既存箇所の更新）**
   - 384 行: 非メイン（サブ）は作業 XP 50%・コイン報酬 100%・依頼固定 XP は共通満額。Lv60/80/100（12,000/20,000/35,000C）はメイン限定、Lv10/25/40（1,500/3,500/7,000C）は全職対象。
   - 384 行後に達人マスタリー／週次巨匠試練／達人図鑑の段落を追加（上記 §1.3 の数値。極意パッシブ/レシピ等の実スキル効果は準備中と明記）。
   - 397 行: 作業 XP はメイン +20%・非メイン 50%、コインは非メインも 100%、依頼固定 XP は共通満額、を明記。
   - 399 行: 準備中の範囲（依頼リロール、Lv40 進化・Lv60 マルチ特典の実効果、マイルストーン報酬の受取、生活技スロットの実効果）を明記。
   - 967–969 行（FAQ 生活職）: 上記差分を簡潔に追記。`/life1` `/life2` の実効果が準備中であることは維持。
   - 188–190 行（新コンテンツ生活職カード）: 「Lv100 後は達人マスタリーと週次巨匠試練」を 1 行追記（任意）。
6. **ボス残滓（904 行）**
   - 「ハント5体とレイド4体の計9種のボス残滓」に更新。「レイド側の残滓は準備中です」を削除。
   - ハント: その日初回確定 1＋MVP +1、2 回目以降 25%、日次上限 3（アシュヴァルドは 2）、東京 02:00 リセット。レイド: 抽出成功で参加者全員 1＋MVP+1、日次上限なし。
   - 地面ドロップなし・所持品/郵便 `/fugu claim`・取引等不可・売却 0C・新規コイン 0・死亡保持、を維持。個別残滓名（鉄心の残滓等）は列挙しない。
7. **マップ（513 行）**
   - 「Web 版の地図表示や囁き連携は準備中」→「開発版では、Discord メンバー限定の Web 版リアルタイムマップ（3D/2D 切替・Overworld／ネザー／エンド・パーティ連携）や、ゲームと Web をまたぐ囁き連携も実装されています。公開環境での提供状況は配備・設定により異なります。」（URL・`knt5.com/map`・「Webマップ」という語は書かない）。
8. **履歴（984〜）**
   - 先頭に `2026-12-20` の `article.patch-entry.latest` を追加（既存 12-19 の `latest` クラスは外す。履歴内容は当時の記録として保持）。
   - 箇条書き: 手持ちチケット開封演出（浮遊 3D・3 段階・下部ボタン・履歴/図鑑）、生活職のメイン/サブ差・達人マスタリー・週次巨匠試練・達人図鑑、ボイスメッセージ実装・Shift+Enter 改行・Ctrl+V 画像貼り付け・U キー廃止、スロット告知 ×12、ボス残滓 9 種、Web リアルタイムマップ/囁き連携の開発版記載。
   - 現在記述（`#history` 外）に `90連`・`全35種`・`U</kbd>`・「レイド側の残滓は準備中」・「実マイク録音・…準備中」を残さない。

---

## 3. かんたラボ `collector.py` 変更契約（新規カードなし・既存のみ更新）

### 3.1 `_COMMAND_JA_GLOSSARY`
| キー | 変更内容 |
|---|---|
| `/menu` | desc の「M/Hキー対応」→「Hキー対応」（他は不変。usage `/menu [カテゴリ|chest]` 不変） |
| `/gacha` | desc を「…11レアリティ・10連一括開封 /gacha open10・**50連天井**・履歴/図鑑タブ・日次購入・確率確認・/gacha classic でチェスト切替」に。usage に `accept|reroll` を追加（`/gacha [open10|pull|buy|odds|claim|resume|accept|reroll|pity|classic]`） |
| `/fish` | desc の「全35種魚図鑑」→「全67種魚図鑑」 |
| `/hunt` | desc を 5 ボス（ニッキルム・チョガス・紅蓮竜帝イグニスレックス・氷結機神グラキエス・灰燼の覇王アシュヴァルド）に更新。usage は `[status|join|leave|start|vote|claim]` のまま（`arena`/`stop` を入れない：既存テスト契約） |
| `/raid` | usage に `ui` を追加（`/raid [party|start|join|leave|status|ui]`）。desc は現行維持 |
| `/jobskill` | desc「職業スキルを生活モードの2枠（既定 `;` / `'` キー）に割り当てる」、usage `/jobskill [bind|slot|use]` |
| `/coords` | desc にパーティ公開を追加、usage `/coords [gui|visibility <public|approximate|party|hidden>]` |
| `/life`（新規 glossary キー・既存コマンド） | desc「生活職ハブを開く（全7職の育成・ギルド依頼1日3枠・達人マスタリー/週次巨匠試練/達人図鑑・収支と実績の確認）」、usage `/life`、chips `["生活職", "このままOK"]`。plugin.yml 由来の `vfx`/`verification-fixture` 文言を公開面から除去 |
| `/life1` `/life2`（新規 glossary キー・既存コマンド） | desc を「生活技スロット1/2を発動する（既定は準備中・実効果OFF）」に。internal 文言除去 |
| `/ai`（新規 glossary キー・既存コマンド） | desc「チャット内 AI アシスタントにサーバー仕様や自分の進捗を質問する（利用には同意が必要・既定OFF。案内は /ai docs）」、usage `/ai [質問|docs [番号|検索語]|persona [reset|text]|history|consent|clear|help]`、play `life` |
| `/map`（新規 glossary キー・既存コマンド） | desc「全体マップ・ピン・ナビを操作する（個人ピンの追加/一覧/削除、死亡地点・プレイヤー・ピンへの案内、状態確認）」、usage `/map [pin add|pin list|pin remove <番号|UUID>|nav death|nav player <名前>|nav pin <番号|UUID>|nav stop|status]`、play `life` |
| `/discordstatus`（新規 glossary キー・既存コマンド） | desc「Discord のプレイ状況公開を確認・切替する」、usage `/discordstatus [status|toggle]`、play `social` |

- いずれも公開安全（`verification-fixture`・内部ポート・モジュール名・B-xxx 等を入れない）。

### 3.2 `_collect_rates`
| rate id / 場所 | 変更内容 |
|---|---|
| `rate-gacha-pity`（L3207 付近） | 旧 HTML 判定を `any(tok in text for tok in ("90連", "50連", "50回"))` にし、value `"50連"`、note `"同じレアで上振れ以外が49回続いた次の50回目が確定枠。エンチャントレベル上限は 2048"` |
| `rate-gacha-reborn-ten-pull` | value を `"最大 10連一括開封 / 50連天井 / 3%無料+1ボーナス / F9低モーション対応"`。note に「手持ちチケットは右クリックで浮遊3Dアイテム＋3段階開示＋チャット下部の受け取る・再抽選ボタンに対応」を追記 |
| `rate-fishing-catalog-economy` | name `"本格釣り・67種図鑑・餌＆売却上限 (/fish)"`、value `"全67種（Common 20・Uncommon 19・Rare 14・Epic 11・Legendary 3） / 日次売却上限 25,000コイン / 図鑑報酬 計249,000コイン"`、note のコンプ報酬を `10/20/30/35/45/56/67種コンプ報酬（2,000〜100,000コイン＋称号「海神の釣り師」）` に更新（溶岩4・エンド3は維持） |
| `rate-boss-red-aoe-windup` | note「協力ハント全4体」→「協力ハント全5体」 |
| `rate-hunt-colosseum-4bosses`（id は維持） | name `"協力ハント5ボス・専用コロシアム＆専用装備 (/hunt)"`、value `"全5ボス体制（アシュヴァルド含む） / 人数連動HP / 専用装備4種（呪いゼロ・最大Lv2048）"`、note の「固有4技」は各ボス仕様として維持し必要なら現行 5 体に合わせる |
| `rate-pet-reborn-rpg` | note「6種族固有パッシブ」→「7種族固有パッシブ」 |
| `rate-slot-rtp`（「スロット理論還元率」） | note に「全体チャット・Discord への当たり告知は×12以上の当選のみ（既定）」を追記 |
| `rate-mob-boss-drops`（「イカれモブ・群れ・協力ハントボス報酬」） | note に「ハント5体＋レイド4体の計9種のボス残滓は取引不可・売却0コインで、精錬残滓やボス向け攻略準備品の材料（一部準備品は設定でOFF）」を追記 |

### 3.3 `_CURATED_BATCH_FEATURES` / キャプション（既存文言のみ更新）
| 対象 | 変更内容 |
|---|---|
| `B-292` `feat-gacha-held-ticket-floating-reveal` | specs に履歴・図鑑タブ（保持 300 件/人・直近 30 件を 10 件/ページ・11 レアリティ＋極上 4 種当選マーク）を追記。既存の浮遊・3 段階・下部ボタン説明は維持 |
| `B-245c`（`feat-life-jobs-real-showcase`） | summary/detail/specs に B-283 達人マスタリー（M1〜M10・25,000XP ごと・上限 250,000・CD -1%/ランク最大 -10%・M1 バッジ/M2・M5 極意パッシブ/M8 極意レシピ/M10 称号「究極」・実スキル効果は準備中）、週次巨匠試練（メイン Lv100・最大 2 枠/週・月曜 02:00 JST・ボス加工品 1 or 作業 XP 2,000・マスタリー 5,000XP＋巨匠の証 1・コインなし）、達人図鑑 35 枠、ボス残滓 9 種（ハント 5＋レイド 4）の精錬・攻略準備品（一部設定 OFF）を追記。既存の B-284 メイン/サブ記述は維持 |
| `B-261` `feat-chat-voice-messages` | detail/specs に B-288 の複数行入力（`Shift+Enter` 改行・`Enter` 送信）と `Ctrl+V` 画像貼り付け（U キー廃止・J ファイル選択維持）を追記。既存のボイス説明・「テスト公開中」は維持 |
| `B-177` `feat-auction-gacha-stone-ui` | detail/specs の「90連天井」→「50連天井」 |
| `B-175` `feat-gacha-reborn-ten-pull-and-casino` | detail/specs の「90連天井」→「50連天井」 |
| `B-184` `feat-fishing-zukan-tank-tourney` | 全 35 種→全 67 種（title/summary/detail/specs）、レア度内訳、図鑑報酬 10/20/30/35/45/56/67 種・合計 249,000 コイン＋称号に更新 |
| `B-197` `feat-boss-aaa-motions-vfx-red-aoe` | 全 8 体→全 9 体、協力ハント全 4 体→全 5 体（アシュヴァルド含む）、レイド全 4 体は維持 |
| `B-190` `feat-boss-3d-models-and-hunt-overhaul` | 4 ボス→5 ボス/全 5 体（選択画面・体制）。新ボス 2 体の歴史的記述は残してよいが現行数を明記 |
| `B-169` `feat-pet-reborn-rpg-and-ui` | 6 種族→7 種族（熱帯魚・アクアの癒しを追記） |
| `B-149` `feat-raid-reborn` | 3 難易度・固有ボス 3 体→Tier 1〜4・固有ボス 4 体（Tier 4 深淵・ヴォイド・ソヴリン追記） |
| `B-123` `feat-trader-sell-tab` / `B-110C` `feat-fixed-traders` | 8 人→9 人 |
| キャプション（`_CURATED_BATCH_SHOT_SPECS`・`_SHOT_CAPTION_OVERRIDES`） | 「全35種」→「魚図鑑」、「90連天井」→「天井メーター」、「全4体のボスカード」→「ボスカード一覧」等に中立化（実画像の古いUIを現行数値と誤認させない） |

- feature/rate 件数・順序・ID は変更しない（features 79 件維持のテストあり）。

---

## 4. かんたラボ AI 検索（`ai_search.py`）

1. **主語抽出**: 単漢字＋送り仮名の語（例:「釣り」）を `_expand_terms_detailed` の primary に追加する（stopword で全覆いされた語は除外）。既存の `_KANA`/`_KANJI`/alnum/分割トークン処理は維持。`釣りは何種類` の結果に `/fish` と釣り feature/rate（67種）が含まれ、釣り関連が検索結果から外れないこと。
2. **短語誤爆防止**: `_score_text` 相当で term `サブ` が `サブスク` の内部に一致する場合を不一致扱いにする（`サブ(?!スク)`）。`生活職のメインとサブの違い` でジュークボックス/サブスクの rate が上位に出ないこと。`サブスク` 単体の検索は従来どおりジュークボックスへ一致。
3. **順位契約の維持**: feature の並び替えは既存の `(-score, id)` を維持する（同点時実装日優先は既存の汎用語 `3D` 順位テストと競合するため不採用。スコアが高い新仕様カードが上位になる効果で足りる）。
4. **新仕様の同義語/ひらがな**:
   - `_HIRAGANA_TO_CANONICAL` に `ふぃっしゅ`→`("釣り","/fish")`、`らいふ`→`("生活職","/life")`、`ますたりー`→`("マスタリー","達人マスタリー")` を追加。
   - 必要に応じ小規模なシノニム群（例: 達人マスタリー/巨匠の試練/非メイン/メイン職、複数行入力/Shift+Enter/Ctrl+V/画像貼り付け、ガチャ履歴/図鑑/50連、ボス残滓/精錬残滓、スロット告知/全体告知/×12）を `_SYNONYM_GROUPS` に追加してよい。ただし裸の汎用語（「生活職」「チャット」「ガチャ」「ボス」「スロット」）だけで当該群が展開されない境界テストを追加すること（`_B292` の既存境界テストと同様）。
5. **もしかして候補**: `no_match=True` のローカル fallback 応答で、カタログの feature タイトル・コマンド名・rate 名から正規化文字バイグラムの Jaccard/Dice 類似度上位（閾値以上・最大 3 件）を選び、`answer_points` に「もしかして：<候補>」を追加する。候補はカタログ由来のみ（ユーザー入力を反射しない・公開安全）。`blocks == []`・`source == "fallback"`・LLM 未呼出は維持。
6. **不変**: リクエスト/レスポンス schema、`assert_public_safe`、ハルシネーション検証、キャッシュ、プロンプトインジェクション防御、レート制限、`source` 値。

---

## 5. かんたラボ検索 UI（`index.html` / `lab.js` / `lab.css`）

1. `index.html`:
   - `#aiQueryInput` に `role="combobox"`・`aria-autocomplete="list"`・`aria-controls="aiSuggestions"`・`aria-expanded="false"` を付与（既存 id/class/placeholder 維持）。
   - `#aiSearchForm` の直後に `<div class="ai-suggestions" id="aiSuggestions" role="listbox" aria-label="検索候補" hidden></div>` を追加。
   - `#aiChips` の既存 5 チップは順序・`data-query` 文字列を維持し、末尾に `data-query="手持ちチケットの開封演出"` と `data-query="生活職のメインとサブの違い"` を追加。
2. `lab.js`（DOM API のみ・`innerHTML` 禁止）:
   - カタログ（`state.features`/`state.commands`/`state.rates`）から候補索引を作り、入力イベントで NFKC 小文字部分一致（前方一致優先）の候補を最大 6 件表示。種別ラベル（機能/コマンド/数値）・表示名・補足（先頭 1 行）を各候補に表示。
   - 候補クリックまたは候補選択中の Enter で `runAiSearch(候補の検索語)` を実行して候補を閉じる（機能はタイトル、コマンドは `cmd`、数値は rate 名の括弧前）。
   - キーボード: ArrowDown/ArrowUp で選択移動（`aria-selected`）、Escape で閉じる、IME 変換中（`isComposing`）は反応しない。入力欄外クリックで閉じる。候補非表示時は通常のフォーム送信（Enter）を妨げない。
   - 既存 `#aiChips .chip-btn` は既存どおり `runAiSearch` を呼ぶ。
3. `lab.css`（`!important`/`-gradient(`/`box-shadow` 禁止）:
   - `.ai-search-card` を位置基準にし、`.ai-suggestions` をフォーム下のドロップダウンとして紙面色・ヘアライン・角丸で表示。`[hidden]{display:none}`、最大高さ＋スクロール、`.ai-suggestion-item` の hover/`.is-active`、種別ピル、モバイル 390px で横溢れなし。
4. テスト: `test_frontend_routes.py` に `aiSuggestions`・`aria-autocomplete`・新チップ・CSS 禁止規則維持の検証を追加。`test_ai_search.py` に新クエリ/もしかして/誤爆防止のテストを追加。`test_collector.py` に修正値（50連・67種・5ボス・7種族・`/life`日本語説明等）と旧数値非残存の検証を追加・更新。

---

## 6. 実装時の確定補足（差分なしの記録）

- 生活職 showcase の辞書キーは `B-245c`（feature id `feat-life-jobs-real-showcase`）。B-274 は別カード（六職戦闘）。
- スロット還元率 rate の実 ID は `rate-slot-rtp`。
- 「もしかして」候補は誤提示防止のため、閾値 0.3・バイグラム重なり 2 以上・クエリ側カバー率 0.4 以上・比較時の末尾括弧書き除去を追加（表示候補は元名のまま）。`jukebx`→`/jukebox` は維持、`rainyday`/`mountain` は候補なし。
- 検索候補ドロップダウンの照合正規化は NFKC → 小文字 → ひらがな→カタカナ → 空白除去（表示名は変換しない）。これにより「がちゃ」入力で「ガチャ」候補が表示される。
- feature の同点順位は既存 `(-score, id)` を維持（実装日優先は不採用）。
- `/fugu` の「巨匠の試練」は「週次巨匠試練（巨匠の試練）」の表記、KantaLab は「週次巨匠試練」。

---

## 7. 検証・証跡・ロールバック

- 変更前後 SHA-256 を記録。編集前に対象 10 ファイルの現物 SHA-256 が `b300-backup/manifest.json` と一致することを確認（他レーン変更があれば最新内容を正として最小 edit）。
- 単体: `Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider` を site-hub / mc-live-hub で実行（全件・ログ保存）。`node --check lab.js`。
- KantaLab 再起動: 共有 `:8002`（uvicorn コマンドライン・作業ディレクトリ・環境を再確認）を他レーン非干渉確認後に再起動し、`GET /health`・`/api/lab/catalog` で更新値（features 77? 現行件数維持・commands/rates の修正値）を確認。失敗時はバックアップから戻して旧プロセスを復旧。
- 実ブラウザ E2E: `%LOCALAPPDATA%\Temp\opencode\b300-e2e.mjs`（Chrome headless CDP、実クリック）。`/fugu` と `/progress/` の Desktop 1440×900／Mobile 390×844。`docs/audits/2026-12-20-B-300-evidence-shots/` に PNG と `report.json` を保存。公開 `https://knt5.com/fugu`・`https://knt5.com/progress/` も確認。
- 独立パトロール 4 体（`ember-patrol`×3＋Savant×1）: A=`fugu.html`・site-hub テスト/公開安全、B=`collector.py` と facts、C=`ai_search.py`・検索テスト、D=UI（`index.html`/`lab.js`/`lab.css`）・E2E 証跡・非破壊/他レーン保持。全員 P0/P1=0。
- 独立 Visual QA（`agy-neon` 等の画像対応モデル）: Desktop/Mobile のスクリーンショットを確認、P0/P1=0。
- 記録: 検証記録 `docs/audits/2026-12-20-B-300-verification.md`、パトロール記録、Visual QA 記録、計画書 CLOSED 更新。ロールバックは `b300-backup` の対象ファイルを SHA-256 確認して戻し、`:8002` を旧状態で再起動。

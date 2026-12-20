# B-269 検証記録: knt5.com/fugu（開発版の実装状況 2026-12-19）全面更新＋トップ・制作物一覧同期

- **実施日**: 2026-12-19（JST）
- **計画書**: [B-269-FUGU-PAGE-CURRENT-UPDATE.md](../batches/B-269-FUGU-PAGE-CURRENT-UPDATE.md)（最終監査官修正版）
- **設計メモ**: [2026-12-19-B-269-fugu-page-design.md](2026-12-19-B-269-fugu-page-design.md)（最終監査官修正版）
- **対象**: `C:\Users\12100f\Desktop\Platform\services\site-hub`（git 管理外）／証跡・記録は じさく worktree `wt-b269-fugu-page-current`（branch `feat/b269-fugu-page-current`）
- **公開 URL**: `https://knt5.com/fugu`（ローカル `http://127.0.0.1:8780/fugu`）
- **証跡フォルダ**: `docs/audits/2026-12-19-B-269-evidence-shots/`（PNG 35枚＋`report.json`）
- **最終監査官（Dot）受付ID**: `3d17016f43b5621bb175081a13c788214cb066e23a64b4bd37b832e575661578`（判定: 「文書修正・独立再読済み／着工・公開保留」。修正版計画書・設計メモを受領し、受領後に下記のとおり是正しました）

---

## 1. 変更ファイルと SHA-256（最終状態 2026-12-19 10:37 JST）

| ファイル（Platform\services\site-hub 配下） | サイズ | SHA-256 |
|---|---:|---|
| `src/site_hub/web/fugu.html` | 101,985 B | `CE1CD3D5559D0108A57A38710231419BD05136D0F10BF07594E4DBAA6804CE09` |
| `src/site_hub/web/index.html` | 3,930 B | `F0B2DA0CBA36E6194B21887A2E4819562B173A2DE454CBBA39442F931C60083D` |
| `src/site_hub/web/projects.html` | 4,865 B | `50D66508D79DF231A8E75AC536B879A5088AEA305FC281A185827FDC5CD37C4E` |
| `src/site_hub/web/slot.html` | 13,585 B | `8F5E350E35B320DE574874A41B4D5A91DE19551D59FB5583BA8F0148F6AF295B` |
| `src/site_hub/web/site.css` | 17,726 B | `E29871B3124EC14CF2C427F4976CA8FE847EEEF6720DA72C22B35A3E3BA32284` |
| `tests/test_site_hub.py` | 27,318 B | `9C24E71D192F973221D7B3D776DEF16C035F7580A6DE16DFC790D59551FB6D3C` |
| （未変更確認）`src/site_hub/main.py` | 7,933 B | `BB71FDE8C67A959FD077280D32DFC3ED83FA09287892C1089A58A63BDDBD86E3` |
| （未変更確認）`src/site_hub/config.py` | 5,713 B | `2C013ED12B72035BA50553720A4AF41C2D726BC582B9CF1072A0595967FAB912` |
| （未変更確認）`src/site_hub/web/fugu-client.js` | 2,456 B | `D545A904EBB2EE35BE19A23D8139639B4B639496E07DB870100E9E3573B5820C` |

- じさく側ドキュメント（計画書・設計メモ）は最終監査官の修正版をそのまま配置（SHA-256 は修正版原本と一致: 計画書 `12283BCC…97DFF` / 設計メモ `291BB8BE…14EAC`）。
- `site.css` の変更は 2 箇所のみ: (1) `.cmd-card code { overflow-wrap: anywhere; }`（モバイル 390px で長いコマンドコードがカード幅を押し広げる不具合の修正）、(2) `@media (max-width: 900px)` 内の `#feel`/`#coin`/`#ticket` 表セルへの `white-space: nowrap; padding: 6px 5px; font-size: 11px;`（Visual QA P1 のモバイル版スロット表 1 文字縦積みの修正）。禁止スタイル・直下子セレクタ契約への影響なし。

---

## 2. 実装内容（最終監査官修正版の反映）

1. **`/fugu` 全面更新（2026-12-19 main 時点の開発版紹介）**
   - 新セクション 10 件を追加: `#cooking` `#fishing` `#alchemy` `#lounge` `#life` `#raid` `#economy` `#map` `#voice` `#team`。既存セクション・アンカー・共通ナビ・JS ID を維持。
   - 料理（40種/48種/種100コイン/デイリー250コイン＋おまかせ種/ガイド/AI創作）、釣り（67種・図鑑マイルストーン・毎時大会・ナブラ・餌4種・日次25,000コイン）、錬金（独自23種＋バニラ19種・2×2錬金炉5,000コイン・8基）、ラウンジ（家具7種・各種ゲーム・フグ人生ゲーム）、生活職7職（1日3枠ギルド依頼・合計10,000コイン）、レイド Tier1〜4（最大35,000コイン・ヴォイド・ソヴリン）、協力ハント5体（アシュヴァルド等）、ボス残滓（ハント5種のみ、レイド側は準備中）、マップ・パーティ、ボイスメッセージ（開発版UI・準備中表現）、TAB/メニュー/オンボーディング等を記載。
   - 旧仕様の是正: 天井の旧表記、`Hunter`、`ATK01`、`割合軽減・無敵・即死反射・512回`、`/pet upgrade`、旧スロットプリセット、旧キー配置（R/G 等）を現行仕様へ更新（旧語は 2026-12-01 履歴内の当時記録のみに残置）。
   - **最終監査官修正版への対応**:
     - 開発版の実装状況であり「公開サーバーで遊べる内容とは異なる」旨を meta description・hero 直後・`#new-content`・FAQ 先頭・`#history` の 5 箇所に明記。
     - 未確認・延期機能: ボイスメッセージは開発版UI（「声」ボタン・プレビュー再生/送信/破棄・最大30秒）に限定し、実マイク・Discord実送信/実受信・保存期間/全員送信は準備中/未確認と記載。公開チャットの閲覧者各自再生・自動再生なし・DMでないことを区別。Web版地図・MC↔Web囁きは準備中。レイド残滓4種は記載せずハント5種のみ（レイド側は準備中）。攻略準備品・精錬は非掲載。
     - 私用IP `192.168.11.10` をヒーロー・FAQから削除（接続先は公開アドレス `atoms-buy.tun.ply.gg` のみ）。
     - 履歴: 2026-12-19 を「開発版の実装記録」と明示し冒頭注記を追加。2026-12-01 の履歴は原本へ復元し「当時の記録。現在の仕様は『エンチャント』欄を参照」注記を追加。他の旧履歴は保持。
     - ガチャ確定回数に開発版既定値・公開サーバー実効設定との区別を追記。スロットプリセットにも開発版既定と明記。
   - Visual QA 指摘の軽微是正: 料理節の「Companion 未接続時はチェスト図鑑」矛盾表現を削除、「最大の受け取り」→「まとめての受け取り」、全角「６」→半角「6」。
2. **`index.html` / `projects.html`**: Minecraft 案内カード説明文を修正版設計の完全一致文へ統一:  
   `入り方、インストーラー、コマンド、コインとガチャ。開発版で追加された遊びも紹介します。公開サーバーでの提供状況は異なります。`
3. **`slot.html`**: 最小是正のみ。ルール文の賭け金プリセット（100 / 500 / 1000 / 5000 / 10000、最低100）と基準バンド（1/10/100/1000/10000）・最寄り適用の注記を追加し、基準表見出しを「基準バンド（コイン）」へ。追加の早見表は削除、フッター確認日は `2026-10-18` を維持。既存5バンド表・`22.83%`・`13.425`・`/slot odds`・`スロット配当・確率`・`98%` を維持。
4. **`tests/test_site_hub.py`**: 既存15テスト維持＋最小更新（`割合軽減`→`固定ダメージ軽減`、`/pet upgrade`→`/pet revive`、`192.168.11.10` 必須削除）。新規4テスト（カード同期、スロット現行プリセット＋早見表不在、2026-12-19 開発版必須トピック、現行本文の旧語・私用IP・未確認機能・内部語の不在）。履歴セクションを除外した現行本文へ旧語判定を行うよう修正版 §4.4 に準拠。

---

## 3. 品質ゲート実測

### 3.1 単体テスト（site-hub）
- コマンド: `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider`（cwd: `C:\Users\12100f\Desktop\Platform\services\site-hub`）
- 結果: **19 passed**（最終実行 `1.51s`、失敗・スキップ 0）— 2026-12-19 10:42 JST 最終実行（初回 10:35 実行も 19 passed）

### 3.2 実ブラウザ E2E（Chrome headless CDP・公開 URL `https://knt5.com`）
- スクリプト: `%LOCALAPPDATA%\Temp\opencode\b269-e2e.mjs`（Node v24 + Chrome `--headless=new`、Desktop 1440×900 / Mobile 390×844）
- 証跡: `docs/audits/2026-12-19-B-269-evidence-shots/report.json` ＋ PNG **41枚**
- 結果: **pass=true / failedChecks=0**
  - consoleErrors=0 / pageErrors=0 / HTTP>=400=0 / failedRequests=0
  - `/fugu` 必須トークン欠落 0 / 現行本文の禁止語 0 / 私用IP 0 / 内部語 0 / リンク切れアンカー 0 / 壊れ画像 0
  - `#clientVerPill = v1.0.5`（`/client/latest.json` 連携）、`#clientHistory` 6件
  - `#history` 先頭に 2026-12-19・開発版表記あり
  - 横溢れ: desktop `/fugu` 0px / mobile `/fugu` 0px（`mobileOverflowing=0`）/ mobile `/` 0px / mobile `/projects` 0px / mobile `/fugu/slot.html` 0px
  - `/fugu/slot.html`: 現行プリセット・基準バンド表記あり、早見表なし、フッター `2026-10-18` 維持
  - `/`・`/projects`: 新カード説明文トークンあり
- 撮影スクショ一覧（41枚）:
  - Desktop 24枚: `desktop-01-fugu-top.png` 〜 `desktop-18-projects.png`（`01` トップ、`02` 新コンテンツ、`03` 料理、`04` 釣り、`05` 錬金、`06` ラウンジ、`07` 生活職、`08` レイド、`09` 経済、`10` マップ、`11` ボイス、`12` TAB/チーム、`13` エンチャント、`14` 戦闘、`15` コマンド、`16` 履歴、`17` ホーム、`18` 制作物）、`desktop-19-slot.png` `desktop-20-slot-feel.png` `desktop-21-slot-coin.png` `desktop-22-fugu-forge.png`（鍛造本文）`desktop-23-slot-ticket.png` `desktop-24-slot-footer.png`
  - Mobile 17枚: `mobile-01-fugu-top.png` 〜 `mobile-09-fugu-history.png`（`02` 新コンテンツ、`03` 料理、`04` 釣り、`05` ラウンジ、`06` 生活職、`07` レイド、`08` ボイス、`09` 履歴）、`mobile-10-home.png` `mobile-11-projects.png` `mobile-12-slot.png` `mobile-13-slot-feel.png` `mobile-14-slot-coin.png` `mobile-15-fugu-forge.png` `mobile-16-slot-ticket.png` `mobile-17-slot-footer.png`

### 3.3 公開・ローカル HTTP 確認（2026-12-19 10:36 JST）
| URL | ステータス | 備考 |
|---|---:|---|
| `http://127.0.0.1:8780/health` | 200 | `{"status":"ok","service":"site-hub"}` |
| `http://127.0.0.1:8780/` `/fugu` `/projects` `/fugu/slot.html` `/client/latest.json` | 200 | `Cache-Control: no-store` |
| `https://knt5.com/fugu` | 200 | `no-store`、開発版・公開サーバー・準備中トークンあり、`192.168.` なし |
| `https://knt5.com/` | 200 | カード同期文あり |
| `https://knt5.com/projects` | 200 | カード同期文あり |
| `https://knt5.com/fugu/slot.html` | 200 | 最小是正済み・早見表なし |
| `https://knt5.com/client/latest.json` | 200 | `installerVersion 1.0.5` 系（既存） |
| `https://knt5.com/site-assets/site.css` | 200 | 17,726 B 相当（公開応答に `white-space: nowrap` 反映確認） |

### 3.4 site-hub 単独起動・他サービス非接触
- 起動: `%LOCALAPPDATA%\Temp\opencode\b269-sitehub-start.ps1`（`C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m uvicorn site_hub.main:app --host 127.0.0.1 --port 8780 --app-dir ...\services\site-hub\src`、ログ `Platform\data\logs\site-hub.{out,err}.log`、`data\logs\pids\site-hub.json` 更新）。
- 起動プロセス: venv PID 25384（子 19088）、2026-12-19 10:22:27 JST 起動。`start-platform.ps1` は不使用（他サービスを起動していない）。
- `cloudflared` は既存 PID 16700（起動 2026-12-17 22:49:55）を継続、未操作。`start-platform.ps1`/トンネル設定/他サービス（workspace-api / kanta-cloud / feedback-docs / discord-bridge / mc-live-hub）は操作していない。他セッションが mc-live-hub を随時起動・再起動しているため mc-live-hub の PID は固定比較対象にしない。
- 公開はユーザーが質問ツールで選択した「site-hub のみ起動して公開反映（他サービスは触らず、公開 URL の HTTP 200 と実ブラウザ確認まで）」に基づき実施。

---

## 4. 独立パトロール・Visual QA

| 担当 | 判定 | 主な確認・残指摘 |
|---|---|---|
| パトロール A（ember・事実/監査準拠） | **PASS（P0/P1=0）** | 開発版明示5箇所、未確認/延期機能の扱い、私用IP削除、ハント残滓5種のみ、履歴保持と注記、数値・コマンド・アンカー・構造を確認。P2: 本体天井文（`fugu.html:669`）の局所的な「開発版の既定」限定がやや曖昧（ページ全体・同一summary内の区別文あり、P1非該当）。 |
| パトロール B（ember・公開安全） | **PASS（P0/P1=0）** | 内部語・バッチID・私用IP・内部ポート・秘密が4HTML/メタデータ/履歴内にも0件、公開アドレス `atoms-buy.tun.ply.gg` のみ。開発版/公開版の区別、参加方針、ナビ正本、JS ID 4件、アンカー17件、CSS直下子契約、§4.4テスト適合を確認。P2: テストがアンカー/JS ID や `/fugu` 以外のページの内部語・私用IPを直接検証していない（現物は適合）。P3: カード同期テストは部分一致、`fugu-[a-z]` 除去は初出1回、`開発版（main）` のブランチ語等。 |
| パトロール C（ember・デザイン/テスト） | **PASS（P0/P1=0）** | 既存クラスのみ、禁止スタイルなし、`site.css` 追加1宣言のみ、直下子契約維持、アンカー/JS ID維持、履歴除外regex・私用IPv4regex・slotテストの妥当性確認。P2: 私用IPv4/B-xxx regex の語境界は日本語密着時に弱いが現行ページはクリーン。P3: 早見表検査は固定語のみ等。 |
| パトロール D（Savant・回帰） | **PASS（P0/P1=0）** | `pytest` 19 passed（1.47s）。修正版 §4.4 契約一致（history 除外出禁判定、私用IP不在、未検証/延期機能の非必須化、slot早見表不在、カード説明文完全一致）、公開安全・不変条件・E2E report.json を照合。P3: `site.css` 旧版現物なしのため+27B/mtime/テストによる代替確認、隔離環境ブラウザ証跡は無し（公開 URL 実行のみ）、mobile は snapshot のみ。 |
| 独立 Visual QA（agy gemini-4-neon・1回目） | FAIL（P0=0 / P1=3 / P2=3 / P3=5） | 撮影位置ズレは解消。P1: (a) モバイル版スロット「重み」表の1文字縦積み＋右端列見切れ、(b) スロット下部・フッター未撮影、(c) 鍛造本文の見切れ。→ CSS 修正＋追加撮影で対応。 |
| 独立 Visual QA（agy gemini-4-neon・最終再判定） | **PASS（P0=0 / P1=0）** | 前回 P1 3件すべて解消を確認（モバイルスロット表セルが1行表示・フッター `2026-10-18` 確認・鍛造本文の全7項目確認）。回帰なし。残 P2/P3 は既存デザイン由来（高彩度カードの黒文字コントラスト、一部の途中改行・表記ゆれ）と、モバイル版スロット表の右側白余白（P3・任意改善）。 |

---

## 5. 既知の残事項・制約

- **本番サーバー・ゲーム本体・pins.json は未接触**。本番 `26.2 - コピー` のプラグインは8月時点で、ページは「2026-12-19 の開発版（main）の実装状況」であり公開サーバーでの提供状況とは異なる旨を明記した。公開サーバーでの実際の利用可否は配備版・実効設定・対象版の証跡で別途確認が必要。
- **最終監査官（Dot）の判定は「文書修正・独立再読済み／着工・公開保留」**。監査結果が実装・公開後に返却されたため、修正版の要求（開発版/公開版の分離、未検証・延期機能の非掲載、私用IP削除、スロット最小化、公開手順の分離）をページ・テストへ反映した。監査が別承認とする Git 統合・worktree 片付け・責任者による CLOSED 判断は本記録では未実施。
- **変更前バックアップ**: 作業開始時に `%LOCALAPPDATA%\Temp\opencode\b269-site-hub-backup\` へ対象6ファイルを退避したが、検証中に同 temp フォルダが消失しており、旧版とのバイト比較・完全復元用バックアップは現存しない（`site.css`/`fugu-client.js`/`main.py`/`config.py` の未変更はサイズ・更新時刻・SHA-256 で確認。旧 `fugu.html` の内容は本会話ログおよび旧 `distribution/patchnotes-site/fugu/index.html`（別版）を参照可能）。
- **P2/P3 残置**: 本体天井の限定文言の局所明確化（A P2）、regex 語境界・アンカー/JS ID や他ページの内部語直接テストの不足（B/C P2）、コマンド途中改行・高彩度カードのコントラスト・`scroll-margin` 等の既存デザイン由来の軽微指摘（Visual QA P2/P3）、モバイル版スロット表の右側白余白（Visual QA P3・任意）、テストの早見表検出が固定語のみ（C P3）。いずれも P0/P1 ではなく、公開・受入を妨げるものではない。
- ゲーム内検証・実クライアント検証は本バッチの対象外（Web サイト更新のみ）。

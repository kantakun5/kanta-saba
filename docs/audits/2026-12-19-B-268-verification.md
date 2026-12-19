# B-268 検証記録: チャット ボイスメッセージ（B-261）の KantaLab 公開ショーケース反映

- 実施日: 2026-12-19
- 計画書: [B-268-KANTALAB-VOICE-CHAT.md](../batches/B-268-KANTALAB-VOICE-CHAT.md)（CLOSED PASS）
- 設計メモ: [2026-12-19-B-268-kantalab-voice-chat-design.md](2026-12-19-B-268-kantalab-voice-chat-design.md)
- Visual QA: [2026-12-19-B-268-visual-qa.md](2026-12-19-B-268-visual-qa.md)（最終 PASS）
- 証跡: [2026-12-19-B-268-evidence/](2026-12-19-B-268-evidence/) / 公開メディア [2026-12-19-B-268-kantalab-voice-shots/](2026-12-19-B-268-kantalab-voice-shots/)
- 反映先: 外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（git 管理外・直接反映）
- **総合判定: CLOSED PASS**（Platform テスト・ローカル/公開 API・実ブラウザ E2E・Visual QA・独立パトロール すべて PASS）

## 1. 変更ファイル（Platform のみ・ゲーム本体コード非接触）

| ファイル | 変更概要 |
|---|---|
| `src/mc_live_hub/catalog/collector.py` | B-261 curated feature 先頭追加（`feat-chat-voice-messages`・2026-12-19・stage テスト公開中・play social）、タイトル「チャットでボイスメッセージ！最大30秒を録音してそのまま送信・Discord連携にも対応（声ボタン）」、summary/detail に「（テスト公開中）」留保、`_CURATED_BATCH_SHOT_SPECS["B-261"]` にトリミング 4 枚（`docs/audits/2026-12-19-B-268-kantalab-voice-shots/`）、`/media` コマンド辞書更新、`has_voice_chat`＋rates 2 件（`rate-voice-chat-message` / `rate-voice-chat-playback`） |
| `src/mc_live_hub/services/ai_search.py` | `_VOICE_CHAT_SYNONYMS` 追加、`_VOICE_CHAT_SPECIFIC_SYNONYMS` による jukebox/soundboard 群の展開抑制（Fugu Map 同型）、ひらがな正規化追加（`ぼいす`/`ろくおん`/`おんせい`/`まいく`/`こえぼたん`/`ぼいすめっせーじ`） |
| `src/mc_live_hub/web/lab.js` | B-261 feature 限定 `is-voice-chat` クラス（wrapper/section）。他機能・アニメーション・ライトボックス不変 |
| `src/mc_live_hub/web/lab.css` | `.is-voice-chat` 限定で `feature-thumb-badge`（全4枚）・`drawer-gallery-zoom-hint`（クリックで拡大）を右上へ退避（右下の「声」「絵」ボタン非隠蔽）。末尾追記のみ |
| `tests/test_collector.py` | `test_collector_b261_voice_chat_curated_and_shots` 追加・タイトル期待値更新 |
| `tests/test_ai_search.py` | `test_ai_search_voice_chat_synonyms_match_and_stay_public_safe` 改訂（競合 jukebox/soundboard 入り・rank1・非破壊・ひらがな/voice） |

- 公開メディア: 元画像 `docs/audits/2026-12-19-B-261-evidence/real-client-run2/01..04`（1084×720）の下部 610px を PIL で無再圧縮トリミングした 1084×610（16:9）4 枚を `docs/audits/2026-12-19-B-268-kantalab-voice-shots/` に保存。05〜08（`fugubot1`・`DISCORD_DISABLED` 露出）は非使用。
- 並行レーン保持: B-264（Fugu Map）・B-267（作物/調理アニメーション）の変更保持。curated 辞書 **66 件**・`_MAX_CURATED_FEATURES=80`・API 公開 **64 件**（既存バッチ md 不在分を除くため。上限切捨てではない）。`test_ai_search.py` は B-264 が 10:29:22 に追記した最終状態で全件 PASS。

## 2. テスト

| 種別 | コマンド | 結果 | 証跡 |
|---|---|---|---|
| pytest 全件（最終） | `.venv\Scripts\python.exe -B -m pytest -q -p no:cacheprovider`（`PYTHONDONTWRITEBYTECODE=1`） | **246 passed in 69.05s**（2026-12-19 10:33:20） | [pytest-final.log](2026-12-19-B-268-evidence/pytest-final.log) |
| `node --check` | `node --check src/mc_live_hub/web/lab.js` | **exit 0**（10:31:50） | [node-check.log](2026-12-19-B-268-evidence/node-check.log) |
| AI 検索単体（再パトロール） | `pytest tests/test_ai_search.py -q` | **72 passed** | パトロール B 再確認 |

## 3. サービス反映・状態

- `mc-live-hub` のみ `infra/scripts/stop-platform.ps1 -Service mc-live-hub` → 専用起動スクリプトで再起動。`.env` の値は非出力・不変、`start-platform.ps1` は未使用。
- 初回再起動後（10:26 時点）: listen は 8002（mc-live-hub）のみ、8000/8001/8003/8780 は停止、`cloudflared` PID **16700** 不変。
- 途中（10:28:59）他レーンが `mc-live-hub` を再起動し、staging `fugu-preflight.json` 経由で実効リポジトリが B-264 worktree へ切替。当時 B-268 ショットが main 未マージだったためカタログの B-261 screenshots が一時 0 枚になった（パトロール D が検出）。→ B-268 を main へ merge して解消。
- 最終確認（10:40〜10:42 時点）: カタログ `catalog_version` **v-f025229614e47808**（ローカル／公開同一）、`features` 64 件、`features[0].id = feat-chat-voice-messages`（2026-12-19）、**screenshots 4 枚**（effective worktree 非依存で main フォールバックから解決）、`rates` 77 件。`cloudflared` PID **16700** 不変。8000/8001/8003 停止（8780 は他レーンが起動、当方無関係）。`.env`・`pins.json`・本番・secrets 不変。

## 4. API・E2E 検証

### 4-1. API・公開メディア（[verify-api.json](2026-12-19-B-268-evidence/verify-api.json)）
- ローカル `http://127.0.0.1:8002/api/lab/catalog` / 公開 `https://knt5.com/api/lab/catalog`: 200、`features[0] == "feat-chat-voice-messages"`、`date == "2026-12-19"`。
- メディア 4 件: local/public とも HTTP **200**・`Content-Type: image/png`・`X-Content-Type-Options: nosniff`・ソースファイルとバイト一致（267103 / 255498 / 212001 / 209601 bytes）。
- AI 検索（ローカル 8 クエリ＋公開 1 クエリ）: 全 **200**・`hasFeature=true`。クエリ: ボイスメッセージ / ボイス再生 / クリック再生 / 録音 / 声で送る / ろくおん / 声ボタン / ぼいす。
- 公開ページ `https://knt5.com/progress/`: 200・`lab.js` 参照あり・nosniff。
- 最終再取得（main merge 後 10:41:50、`catalog_version=v-f025229614e47808`）: local/public カタログ 200・`features[0]=feat-chat-voice-messages`（2026-12-19）・screenshots 4・メディア 4 件 local/public 200/image/png/nosniff/バイト一致・AI 検索 8/8 200・`hasFeature=true`・公開検索 200・公開ページ 200。

### 4-2. 実ブラウザ E2E（[e2e-result.json](2026-12-19-B-268-evidence/e2e-result.json) / [e2e-console.log](2026-12-19-B-268-evidence/e2e-console.log)）
- Chrome＋Playwright（Desktop 1440×900 / Mobile 390×844・390×844 は deviceScaleFactor 2）、公開 `https://knt5.com/progress/`。**`ok=true`**（最終再実行 2026-12-19T01:41:54Z〜01:42:14Z・merge 後カタログ `v-f025229614e47808` で再取得）。
- コンソールエラー / ページエラー / 失敗リクエスト / HTTP≥400: Desktop・Mobile とも **すべて 0**（favicon 例外も 0）。
- 一覧: 先頭カード＝B-261、カード数 64、横溢れ 0、壊れ画像 0、`feature-thumb-wrap is-voice-chat`、バッジ上端オフセット 9px（右上へ退避）。
- ドロワー: タイトル・ボイス文言あり、`drawer-section drawer-gallery is-voice-chat`、`クリックで拡大` 上端オフセット 11px、壊れ画像 0。
- 仕様リスト 4 項目（最大30秒・10秒間隔・7日保存・プレビュー等）表示確認。
- ライトボックス: 画像 1/4〜4/4 すべて `complete=true`・naturalWidth 1084・カウンタ前進。
- 確率・数値一覧タブ「ボイス」絞り込み: Desktop/Mobile とも 2 行（`ボイスメッセージ録音・送信 最大30秒 (/media)` / `ボイスメッセージ再生 クリックした本人だけ (/media)`）と数値・説明表示確認。
- Mobile: 横溢れ 0・壊れ画像 0・一覧/ドロワーとも `is-voice-chat` 付与。

## 5. 独立パトロール・Visual QA

| 担当 | 判定 | 記録 |
|---|---|---|
| パトロール A（collector/B-261 追加内容） | PASS（P3=2→後続修正） | [patrol-A](2026-12-19-B-268-patrol-A.md) |
| パトロール B（AI 検索）初回→修正→再確認 | 初回 FAIL（P1=1/P2=2）→ **PASS**（P0=0/P1=0/P2=0/P3=3） | [patrol-B](2026-12-19-B-268-patrol-B.md) / [再確認](2026-12-19-B-268-patrol-B-recheck.md) |
| パトロール C（テスト品質・並行レーン） | PASS（P2=2/P3=3→後続修正） | [patrol-C](2026-12-19-B-268-patrol-C.md) |
| パトロール D（SubQ Savant 統合監査）初回→最終 | 初回 PASS（P2=3/P3=6→修正）→ 最終 [patrol-D-final](2026-12-19-B-268-patrol-D-final.md) で **FAIL（P1=1: merge 前の一時的メディア消失）** → main merge 後の [再確認](2026-12-19-B-268-patrol-D-recheck.md) で **PASS** | [patrol-D](2026-12-19-B-268-patrol-D.md) / [最終](2026-12-19-B-268-patrol-D-final.md) |
| Visual QA（`gemini-4-neon-high`・画像目視） | 3 回 FAIL→修正→最終 **PASS（P0=0/P1=0/P2=0/P3=1）** | [visual-qa](2026-12-19-B-268-visual-qa.md) |

## 6. main 統合

- ブランチ: `feat/b268-kantalab-voice-chat`（コミット `072d1139` 計画書・設計メモ、`2d6d77d0` 検証記録・証跡・パトロール/Visual QA）。
- 統合先: `main`。merge 前 HEAD `992573f6`（他レーン B-264 merge 済み）、merge コミット **`c8628aa1`**（`--no-ff`、2026-12-19。変更は B-268 の docs/証跡/公開メディアのみ）。
- `check-main-clean` は merge 時点で **false（dirty 5 件）** だったが、いずれも他レーンの未コミット物（`docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md`、`distribution/spikes/cooking-models/__pycache__/`、`docs/audits/2026-12-19-B-260-villager-headbang-investigation.md`、`docs/audits/2026-12-19-commander-repo-analysis-design-memo.md`、`docs/audits/2026-12-19-jinarashi-recheck/`）で、B-268 変更ファイルとのパス重複 0 を確認。これらには未接触のまま merge し、merge 後も同じ 5 件がそのまま残存していることを確認した。
- merge リース: `lease-7eda89e7f07e`（`fugu-coord.ps1 acquire -Owner ses_d75fb4993ffelzTRyrX15MSMOX -Resources merge`）を取得し、merge 後に `release`。
- merge 後確認: `main` に `docs/audits/2026-12-19-B-268-kantalab-voice-shots/` 4 枚が常在。watcher によりカタログが `v-f025229614e47808` へ更新され、実効 worktree が他レーンにあっても main フォールバック経由で `feat-chat-voice-messages.screenshots` が 4 枚解決されることをローカル／公開 API・メディア 4 件 200・E2E 再実行・パトロール D 再確認（PASS）で確認。以後も並行レーンにより `catalog_version` は更新されるが、B-261 は先頭・shots 4 を維持（最終確認 10:44 時点 `v-3f1bfd716b2756d2`）。

## 7. 保護対象・未検証・残置

- **非接触**: 本番 `26.2 - コピー`、`distribution/client-installer/pins.json`、本番プレイヤー DB / `playerdata` / `bags.yml`、`secrets/`、`ai-worker/`、`.env` の値。ゲーム本体コード・他バッチ計画書は未編集。
- **未検証（B-261 から継続・「テスト公開中」表現で留保）**: 実マイクでの録音 E2E、Discord→MC の実 Discord サーバー経由ボイスメッセージ受信 E2E、実聴感（音声品質）。KantaLab タイトルは「Discord連携にも対応」、summary/detail は「（テスト公開中）」とし断定しない。
- **残置（非ブロッキング）**:
  - Visual QA P3: `kantalab-mobile-rates-full.png` の固定ヘッダー重なりは fullPage 撮影アーティファクト（通常ビューポートでは正常）。
  - パトロール B P3: `/media` で voice が rank1（意図）、bare「音声」混合クエリ、競合フィーチャは部分集合・`_JUKEBOX_SYNONYMS` インデント不揃い。
  - パトロール D P3: `_VOICE_CHAT_SYNONYMS` の広い部分一致に対する look-alike 負例テスト未追加、`test_collector.py` の固定件数 `len(_CURATED_BATCH_FEATURES) == 66`（並行レーン追加で壊れやすい）。`e2e-console.log` は UTF-8 正常 JSON（コンソール表示の文字化けのみでファイル問題なし）。
  - `/lounge` 使い方テキスト右端クリップ（B-268 対象外の既存 UI）。
  - Dot 監査: 計画書提出 ID `fbd9a8f131565842740f2f0530c6719b6de3de677a6f82e031215e8fb7430b75`、結果未返却。

# B-273 検証記録: KantaLab 実調理アニメーション（切る→炒める→盛り付け）追加反映

- **実施日**: 2026-12-19
- **状態**: **PASS**（CLOSED）
- **対象バッチ**: [B-273](../batches/B-273-KANTALAB-COOKING-PROCESS-ANIMATION.md)（対象機能: [B-253](../batches/B-253-COOKING-INGREDIENTS-EXPANSION.md)）
- **ブランチ**: `feat/b273-kantalab-cooking-action-animation` → `main` 統合（統合コミットは §7 に記載）
- **外部反映先**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（公開 URL: `https://knt5.com/progress/` / ローカル `127.0.0.1:8002`）

---

## 1. 生成メディア・スクリプト（じさくリポジトリ）

- 生成スクリプト: `distribution/spikes/cooking-models/generate_crop_cooking_showcase.py`（61,185 B / SHA-256 `BC1568B71ECC57E97ADC1825FB0877EB961D828F71F75AF09963B5A871DE42A1`）
  - 既存の生成関数（静止画・成長アニメ・既存調理アニメ）は不変のまま、`generate_cooking_process_animation()` と補助抽出処理を追加。`generate_cooking_models.py` の `render_model_from_disk` を読み取り専用で import し、既存3Dモデルのみ描画（リソースパック・ゲーム資産は未変更）。PIL でフレーム合成、`C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe` の `libwebp_anim` で Animated WebP 化。乱数は新関数内のローカル固定シードのみ。一時領域は終了時削除。
  - 実装方式: 工程1は `cutting_board_active` の3Dレンダーからまな板本体を抽出＋`cutting_board` の3Dレンダーから一体型包丁（柄＋刃）を切り出して8F周期トントン、豚バラを打撃ごとに段階縮小。工程2は `iron_skillet` のみを上下動＋傾き±4°でトスし背面炎・湯気・常時表示の具材アーチ。工程3は `dish_katsudon` バウンス登場・薬味落下・完成バッジ。工程境界はクリーン切替。
- 出力4点（`docs/audits/assets/b253/`）:

| ファイル | 種別 | サイズ / 寸法 | SHA-256 | 内容 |
|---|---|---|---|---|
| `new-crops-growth-preview.png` | 静止画 | 129,320 B / 960×540 | `D5DEA3633DA3975C15E928DBA8A9BB75C85FEB326C4ABF3FC0125E3EAFECDBE9` | B-267から不変。追加作物6種の S0〜S3 と収穫食材。 |
| `new-crops-growth-animation.webp` | Animated WebP | 830,914 B / 960×540 / 72F / 12fps | `D0FC6A9AAA1B072FA7D7DE1F04178E92B9EEBBACFE257545B32797101FFCBC1A` | B-267から不変。6作物の成長アニメ。 |
| `cooking-rice-bowl-animation.webp` | Animated WebP | 1,088,654 B / 960×540 / 84F / 12fps | `24782758C45975795BA451B358EA26B428DEE48ACF2B49397D96B588A52C5C47` | B-267から不変。既存の食材→調理→かつ丼アニメ。 |
| `cooking-process-animation.webp` | Animated WebP（新規） | **920,896 B / 960×540 / 96F / 12fps（7,999ms）** | **`AACD0B3AF265DAD7E5728C8AE0AE4A2A65B6FF8638F203D4E6CB90B9127CFFEA`** | 「実際に調理する — かつ丼づくりの3工程」。①まな板で切る 0–31F（一体型包丁トントン、豚バラ176→140→110→80→56px、刻み片ホップ）→②フライパンで炒める 32–64F（単一柄 `iron_skillet`、背面炎・湯気、具材が消えず弧を描く）→③盛り付けて完成 65–92F（完成皿65F即表示、薬味落下→82Fから完成バッジ＋スパークル）→93–95F工程1へクリーン切替・チョップ周期継続。 |

- 新WebPの機械検証: `RIFF`/`WEBP`/`VP8X`、byte20 `0x12`（ANIMビット）、ANMF 96個、duration 83/84ms合計 **7,999ms**、PILで 96F の複数フレーム確認、2 MiB以下（上限の約44%）。全96Fで四隅背景画素が完全一致、平均輝度 46.4〜52.6 で暗転なし。画像内テキストは日本語のみでバッチID・内部ID・英字スネークケース・ツール名なし。
- 再実行性: 生成スクリプトを再実行し、新WebPが同一バイト（SHA一致）であること、既存3出力のSHAが変更前と完全一致することを確認。

## 2. KantaLab 変更（Platform 2ファイル）

- `src/mc_live_hub/catalog/collector.py`
  - `_CURATED_BATCH_SHOT_SPECS["B-253"]` の末尾（既存3件は不変）に4番目を追加:
    `("docs/audits/assets/b253/cooking-process-animation.webp", "まな板で切る→フライパンで炒める→盛り付けるまでを3Dモデルで描いた実調理アニメーション。")`
  - B-253 の `summary` 末尾に「…3Dモデル調理アニメーション、まな板で切る→フライパンで炒める→盛り付ける工程を3Dモデルで描いた実調理アニメーションも公開中です。」を追記（フィードカード説明文で4件目を明示）。
  - B-253 の `detail` / `specs` に「まな板で切る→フライパンで炒める→盛り付ける工程を3Dモデルで描いた実調理アニメーションも公開中です。」を追記。既存の必須文言・数値（新作物6種/全12作物、新食材36種/全48食材、種ドロップ草8%/成熟バニラ15%、大釜クラフト9種、定番40種不変、3Dモデル全190点、種ショップ100C等）と公開安全は維持。
- `tests/test_collector.py`
  - `test_collector_b253_cooking_expansion_curated_and_media` の期待タプルを4件へ更新し完全一致を維持。`screenshots=4`、`kind=["image","animation","animation","animation"]`、4番目キャプション部分文字列（まな板で切る/フライパンで炒める/盛り付ける/3Dモデルで描いた実調理アニメーション）、`summary`/`detail`/`specs` 個別assertを追加。
  - 既存検証（キャプション完全一致、HTTP 200、Content-Type PNG1＋WebP3、`nosniff`、バイト一致、公開安全・禁止語・ポート非混入）を維持。
- `src/mc_live_hub/web/lab.js` / `src/mc_live_hub/services/ai_search.py`: 変更不要（B-253 feature id は `SHOWCASE_MEDIA_FEATURE_IDS`・シノニム登録済みで、新アニメは自動的にライトボックス4/4とアニメーション一覧3本目に表示）。
- **並行レーン注記**: 外部 Platform は git 管理外かつ他レーンと共有で、他レーンが B-257/B-230/B-269 等の変更を同居させている。B-273 は B-253 関連行のみを最小編集し、ファイル全体の復元は行っていない。共有カタログでは他レーン feature が先行するため順位は固定 index でなく ID で検証する（B-253 は検証時 index 7、feature_count 67）。`tests/test_ai_search.py` の汎用「料理」1位期待（B-253）は並行レーン側の同時更新で、B-273 の文言変更後も全テストPASS。

## 3. 単体テスト・静的検証

- `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider`（`PYTHONDONTWRITEBYTECODE=1`）: **252 passed**（failures/errors/skipped 0）
  - 内訳: `tests/test_collector.py` **58 passed**（B-253単体 1 passed含む）、`tests/test_ai_search.py` **75 passed**
  - 指揮官実行・監査パトロール（SubQ）の独立再実行でも 252 passed を確認。
- `node --check src/mc_live_hub/web/lab.js`: exit 0
- 他レーンが共有ファイルを同時編集しているため、テスト実行時点のカタログ version/count は変動し得る（B-253 IDベースで検証）。

## 4. 統合前ライブ検証（専用一時インスタンス `:8013`・worktree参照）

- 他レーンが共有 `:8002` を頻繁に再起動するため、統合前は worktree を `MC_REPO_PATH` にした専用 `mc-live-hub`（`127.0.0.1:8013`）を起動して検証（終了後に停止）。`.env` は未変更、ゲームスロット・cloudflared・他 Platform サービスは未操作。
- **API／メディア**（`%LOCALAPPDATA%\Temp\opencode\b273-private-verify.json`、カタログ version は共有環境の並行更新で `v-dbbd990b7eb1ee4e`→`v-2e00291fa4bf48ce` と変動、feature_count 67・B-253 index 7）:
  - `/api/lab/catalog`: HTTP 200、`feat-cooking-expanded-ingredients-and-crops` が存在、`screenshots=4`、`kinds=["image","animation","animation","animation"]`、4件キャプション一致、`summary`/`detail`/`specs` の必須文言あり。
  - 4メディア配信: 全件 HTTP 200・`nosniff`。PNG `image/png` 129,320 B、WebP3件 `image/webp` 830,914 B / 1,088,654 B / **920,896 B**、各 SHA-256 がローカル実体と一致（新WebPは `AACD0B3A…7CFFEA`、VP8X ANIMビットあり）。
  - B-253 feature 公開安全スキャン: 禁止語ヒット0（バッチID/内部ID/tool名/ポート等）。B-262（既存2メディア）も維持。
- **AI検索**（ローカル `:8013`、`/api/lab/ai-search`、13クエリ: 新作物/追加食材/ねぎ/だいこん/キャベツ/さつまいも/大豆/にんにく/畑/かつ丼/育成アニメーション/調理アニメーション/実調理アニメーション）: **13/13** が HTTP 200・`no_match=false`・B-253 が1位。
- **実 Chromium CDP E2E**（Chrome 159.0.8154.59、Desktop 1440×900 / Mobile 390×844、`docs/audits/2026-12-19-B-273-kantalab-shots/e2e-result.json`）: **`ok:true`**（`repoMode="worktree-override-private-8013"`）
  - コンソールエラー0・ページエラー0・HTTP≥400エラー0・失敗リクエスト0（`/favicon.ico` 404は `ignoredFaviconErrors` に分離）。
  - B-253フィードカード（全4件バッジ、説明文に実調理アニメの言及）・詳細ドロワー（見出し全4件、画像5点＝ステージ1＋サムネイル4、壊れ画像0）・ライトボックス1/4（画像960×540）〜4/4（新アニメ、バッジ「アニメ 4 / 4」、新キャプション1行、960×540）・アニメーション一覧「その他のモーション・動画」先頭3本（成長・既存調理・実調理、全読込）・モバイル1列表示・横溢れ0px・壊れ画像0。証跡PNG10枚＋`e2e-result.json` を収蔵。
- Visual QA・パトロール詳細は §5・§6。

## 5. 独立 Visual QA（`gemini-4-neon-high`）

- 初回: **FAIL** `P0=0 / P1=3 / P2=5 / P3=2`（工程1包丁の空中分解/切る進行不明、工程2二重柄/カウンター越え、フィード説明文に実調理アニメ言及なし、境界二重写り、ループ不連続、醤油瓶ノイズ、一覧カード3行化/バッジ近接、ライトボックスキャプション折返し、完成バッジ先行）。
- 修正後再判定（最終）: **PASS** `P0=0 / P1=0 / P2=1 / P3=1`（前回P1 3件・P2/P3 6件すべて解消。残P2は工程1終盤の豚バラ縮小位置と刃先の軽微なずれ、残P3はタイトルcx=510のわずかな右寄りで、いずれも公開支障なし）。
- 詳細: [Visual QA 記録](./2026-12-19-B-273-kantalab-visual-qa.md)。

## 6. 独立パトロール（Read-Only 4体）

- 初回:
  - パトロール1（collector・B-253仕様・公開安全）: **PASS** `P0=0/P1=0/P2=0/P3=3`
  - パトロール2（メディア生成・生成物）: **PASS** `P0=0/P1=0/P2=0/P3=3`
  - パトロール3（AI検索・E2E・計画）: **PASS** `P0=0/P1=0/P2=1/P3=3`（P2: 計画書の検証ポートが `:8012` のまま）
  - パトロール4（SubQ 敵対的）: **PASS** `P0=0/P1=0/P2=2/P3=8`（P2: バックアップ丸ごと復元リスクの明記不足、証跡未コミット）
- 対応・再確認:
  - Visual QA初回FAILを受け、実調理アニメを再生成（`062c86e0`）し、Platform文言・キャプション・テストを更新。計画書を実態（`:8013`、新サイズ/SHA、キャプション、summary追記、工程2醤油削除）へ更新。
  - パトロール1〜3再確認: すべて **PASS `P0=0/P1=0/P2=0`**（P3はそれぞれ2/4/4件の非ブロッキングのみ）。P3指摘（detail/specsの3Dモデル明記、summary/detail/specs個別assert）は対応済み。
  - パトロール4 P2: 証跡・計画・QA記録はコミット `82a23306` で収蔵済み。バックアップは他レーン更新前の古いスナップショットのため丸ごと復元せず、B-253関連行のみ外科的除去する方針を本記録 §8 と計画書に明記。再確認は **PASS P0=0/P1=0/P2=0/P3=8**（worktree clean・証跡収蔵・方針明記・機械値不変を確認）。
- 詳細: [パトロール記録](./2026-12-19-B-273-kantalab-patrols.md)。

## 7. `main` 統合後（通常 `.env`・公開環境）の最終確認

- **統合**: `main` へ **`4ee33ec4`**（`merge(B-273)`）で統合。統合時 main は `6a173da5`（他レーン B-245b docs）まで進んでいたが、B-273 の変更パスと非重複でクリーンにマージ。ブランチ先端は `d184086a`。他レーンの未コミット変更（`docs/batches/B-260-...` の1件）はマージ前後で SHA-256 `1A80E23E9B615DBD74CF000880CDB1119EAAB9EAD55A047F484EE39A05339D22` が完全一致し未接触。`check-main-clean` は他レーンの未コミット／未追跡物により dirty 判定だったため、**B-273 関連パスのみ**をマージコミットに含めた（他レーンのファイルは一切ステージ・変更していない）。
- **サービス**: 通常 `.env`（`MC_REPO_PATH=C:\Users\12100f\Desktop\じさく`）で `mc-live-hub`（`:8002`）を `start-mc-live-hub-only.ps1 -Restart` により再起動して確認。`.env` ファイル自体は未変更。共有 `:8002` は他レーンも利用するため、以降の最終確認時も通常環境（B-253 `shots=4`）で稼働を確認。検証用の専用 `:8013` は確認後に停止した。
- **公開カタログ（最終）**: `https://knt5.com/api/lab/catalog` HTTP 200、`catalog_version=v-621729eaf307e4b8`、`feature_count=67`、B-253 は index 7（他レーン feature が先行するため ID で確認）・`screenshots=4`・`kinds=["image","animation","animation","animation"]`・4キャプション一致・summary/detail/specs に実調理アニメーション（3Dモデル）文言あり・公開安全スキャン禁止語ヒット0。B-262（既存2メディア）も維持。
- **公開メディア4枚**: 全件 HTTP 200・`nosniff`、ハッシュはローカル main リポジトリ実体と一致。
  - PNG: `image/png` 129,320 B / `D5DEA3633DA3975C15E928DBA8A9BB75C85FEB326C4ABF3FC0125E3EAFECDBE9`
  - 成長WebP: `image/webp` 830,914 B / `D0FC6A9AAA1B072FA7D7DE1F04178E92B9EEBBACFE257545B32797101FFCBC1A`
  - 既存調理WebP: `image/webp` 1,088,654 B / `24782758C45975795BA451B358EA26B428DEE48ACF2B49397D96B588A52C5C47`
  - **新実調理WebP**: `image/webp` **920,896 B / `AACD0B3AF265DAD7E5728C8AE0AE4A2A65B6FF8638F203D4E6CB90B9127CFFEA`**（VP8X ANIMビットあり）
- **公開実ブラウザ E2E**: `docs/audits/2026-12-19-B-273-kantalab-shots/e2e-result.json` を `repoMode="main-env-after-merge"` で再取得し **`ok:true`**（Chrome 159.0.8154.59、Desktop 1440×900 / Mobile 390×844、コンソールエラー0・ページエラー0・HTTP≥400エラー0・失敗リクエスト0、B-253フィードカード「全4件」＋説明文の実調理アニメ言及、ドロワー imageCount=5（ステージ1＋サムネイル4）、ライトボックス1/4（画像）〜4/4（新アニメ、バッジ「アニメ 4 / 4」、新キャプション1行、各960×540）、アニメーション一覧3枚（成長・既存調理・実調理）すべて読込、モバイル横溢れ0・壊れ画像0）。公開版スクリーンショット10枚も最終状態へ更新。
- **公開AI検索**: `https://knt5.com/api/lab/ai-search` で13クエリ（新作物/追加食材/ねぎ/だいこん/キャベツ/さつまいも/大豆/にんにく/畑/かつ丼/育成アニメーション/調理アニメーション/実調理アニメーション）を確認。**13/13** が HTTP 200・`no_match=false`・B-253 が1位。
- **片付け**: 専用 `:8013` インスタンスを停止。merge リース（`lease-46107360d36f`）を解放し、レーン完了登録のうえ worktree・ローカルブランチを削除（`STATUS.md`/`NEXT-CONTEXT.md` 更新）。

## 8. 安全境界・残課題

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）、`distribution/client-installer/pins.json`、本番 DB/playerdata、`secrets/`、`ai-worker/`、`.env` の値・ゲーム本体コード/リソースパックは未変更・非出力。リソースパックは読み取り専用。
- メディアは既存3Dモデルを描画した **3Dモデル調理工程アニメーション**であり、実クライアントの録画ではない（本文・キャプション・画像内注記に明記）。実機クライアントでの最終目視・手触り確認はユーザー確認事項として残す。
- 外部 Platform は git 管理外かつ他レーンと共有のため、`%LOCALAPPDATA%\Temp\opencode\b273-kantalab-backup\` のバックアップは B-273 編集前（他レーン更新前）の古いスナップショットであり、**丸ごと復元してはならない**。ロールバックが必要な場合も B-253 関連の追加行（summary/detail/specs追記、4番目メディア、テスト追加assert）のみを外科的に除去する。
- 残 P3（公開支障なし）: `encode_webp` 品質フォールバックの最終ガード簡易さ、一時領域prefixが `b267_frames_` のまま、工程1の跳ね位相の軽微な粗さ、Windowsフォント/ffmpeg固定パス依存、E2Eの一意src数assert未追加、`test_ai_search.py` の汎用「料理」期待が並行レーン更新由来のfixture限定である点。

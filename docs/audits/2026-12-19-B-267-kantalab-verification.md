# B-267 検証記録: 追加作物の成長画像・育成/調理アニメーションの KantaLab 反映

- **実施日**: 2026-12-19
- **状態**: **PASS**（CLOSED）
- **対象バッチ**: [B-267](../batches/B-267-KANTALAB-CROPS-AND-COOKING-ANIMATIONS.md)（対象機能: [B-253](../batches/B-253-COOKING-INGREDIENTS-EXPANSION.md) / [B-262](../batches/B-262-COOKING-GATHERING-FLOW.md)）
- **ブランチ**: `feat/b267-kantalab-crop-cooking-animations` → `main` 統合（統合コミットは §7 に記載）
- **外部反映先**: `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（公開 URL: `https://knt5.com/progress/` / ローカル `127.0.0.1:8002`）

---

## 1. 生成メディア・スクリプト（じさくリポジトリ）

- 新規 `distribution/spikes/cooking-models/generate_crop_cooking_showcase.py`（42,870 B / SHA-256 `4C8AE7A6DE662C187F7958A1DA07BE166BB8B4E2CF7CAF92C5D98830B473261F`）
  - 既存 `generate_cooking_models.py` の `render_model_from_disk` を読み取り専用で import し、既存3Dモデル JSON/PNG のみ描画（リソースパック・ゲーム資産は未変更）。PIL でフレーム合成、`C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe` の `libwebp_anim` で Animated WebP 化。乱数固定・一時領域は終了時削除。
- 出力3点（`docs/audits/assets/b253/`）:

| ファイル | 種別 | サイズ / 寸法 | SHA-256 | 内容 |
|---|---|---|---|---|
| `new-crops-growth-preview.png` | 静止画 | 129,320 B / 960×540 | `D5DEA3633DA3975C15E928DBA8A9BB75C85FEB326C4ABF3FC0125E3EAFECDBE9` | 追加作物6種（ねぎ・だいこん・キャベツ・さつまいも・大豆・にんにく）の S0〜S3 と収穫食材。2行×3列カード・日本語のみ・内部IDなし。左上バッジ回避（ヘッダー x=270開始）、右下無地余白（下段カード下端 y=448、x≥660/y≥448 は背景色 `#161922` で27,600画素一致）。 |
| `new-crops-growth-animation.webp` | Animated WebP | 830,914 B / 960×540 / 72F / 12fps | `D0FC6A9AAA1B072FA7D7DE1F04178E92B9EEBBACFE257545B32797101FFCBC1A` | 6作物が S0→S1→S2→S3 と育つ3Dモデル成長アニメ。ラベル帯・モデル専用セーフエリア（bboxフィット）・進捗バーを分離、S3収穫スパークル、クロスフェードでループ。 |
| `cooking-rice-bowl-animation.webp` | Animated WebP | 1,088,654 B / 960×540 / 84F / 12fps | `24782758C45975795BA451B358EA26B428DEE48ACF2B49397D96B588A52C5C47` | 「ご飯を作る — かつ丼ができるまで」。食材（米・豚バラ肉・パン粉・醤油）→鉄フライパン調理（背面炎・湯気）→かつ丼完成。3ステップ表示、全フレーム一定の明るさ（暗転なし）、ステップ③はかつ丼登場と同期。 |

- 両WebPとも `RIFF`/`WEBP`/`VP8X`、byte20 `0x12`（ANIMビット）、PILで 72F / 84F の複数フレームを確認、各2 MiB以下。画像内にバッチID・内部ID・ツール名なし。
- **注記（ユーザー提示画像との関係）**: 初回提示の縦長プレビュー（内部モデルID入り）は、KantaLab の16:9カバーで見切れることと公開安全のため、同じ6作物・同じ成長モデル・同じ収穫食材の内容を維持したまま 960×540 の2行×3列レイアウトへ再構成した（独立 Visual QA の指摘対応）。元の未追跡プレビューは削除済み。

## 2. KantaLab 変更（Platform 変更ファイル）

- `src/mc_live_hub/catalog/collector.py`
  - `_CURATED_BATCH_FEATURES` の `"B-262"` の直後（`"B-249h"` より前）に `"B-253"`（`id="feat-cooking-expanded-ingredients-and-crops"`, `play="life"`, `stage="テスト公開中"`, `stage_class="is-blue"`）を追加。
  - 本文で新作物6種・全12作物、新食材36種（作物由来6＋非作物30）・全48食材、畑栽培 S0→S3・骨粉/収穫踏襲、種ドロップ枠 草8%／成熟バニラ作物15%・既存率不変、討伐/採取＋大釜クラフト9種、既存レシピ40種不変・料理追加なし、3Dモデル全190点（旧124＋新66）、3Dモデル成長/調理アニメ、種ショップ100C を公開安全な日本語で記載。
  - `_CURATED_BATCH_DATES["B-253"]="2026-12-18"`、`_CURATED_BATCH_COMMANDS["B-253"]=("/cook","/menu","/kasegi")`。
  - `_CURATED_BATCH_SHOT_SPECS["B-253"]` に上記3メディア＋正確なキャプションを登録（`image`/`animation`/`animation`）。
- `src/mc_live_hub/web/lab.js`
  - `SHOWCASE_MEDIA_FEATURE_IDS` に `"feat-cooking-expanded-ingredients-and-crops"` を追加（アニメーション一覧の「その他のモーション・動画」先頭に成長/調理アニメ2本を表示）。
- `src/mc_live_hub/services/ai_search.py`
  - 独立シノニムグループ `_COOKING_EXPANSION_SYNONYMS`（新作物/追加作物/作物追加/新食材/追加食材/食材追加/ねぎ/だいこん/キャベツ/さつまいも/大豆/にんにく/畑/かつ丼/調理・成長・育成アニメーションのみ。汎用単独語なし）とひらがな正規化（しんさくもつ/しんしょくざい/はたけ/かつどん）を追加。B-253固有語一致時は旧グルメ・経済ショップグループを展開しない。
- `tests/test_collector.py`: 件数・先頭順を他レーン追加分（B-242/B-239/B-261等）と整合するよう連動更新し、新規 `test_collector_b253_cooking_expansion_curated_and_media` を追加（期待パス・キャプションのハードコード完全一致、3メディア kind/caption/HTTP 200/Content-Type/nosniff/バイト一致、公開安全・禁止語・内部ポート非混入）。
- `tests/test_ai_search.py`: 新規 `test_ai_search_cooking_expansion_synonyms_match_and_stay_public_safe`（20クエリすべてで `feat_ids[0]` が B-253）、新規 `test_ai_search_generic_queries_do_not_expand_cooking_expansion_group`（汎用語非展開＋B-253固有語で旧グルメ/経済ショップ語が展開されない直接assert）を追加。
- **並行レーン注記**: 外部 Platform では他レーンが B-242（FuguMap）・B-239・B-261 等を並行反映しており、`collector.py` / `ai_search.py` / `lab.js` / tests にそれらの変更が同居する。本バッチはバックアップからの丸ごと復元を行わず、B-253関連行のみを追加・検証した。共有カタログでは他レーンfeatureが先行するため、B-262/B-253 の index は固定されない（IDで検証）。

## 3. 単体テスト・静的検証

- `C:\Users\12100f\Desktop\Platform\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider`（`PYTHONDONTWRITEBYTECODE=1`）: **246 passed**（failures/errors/skipped 0）
  - 内訳確認: `tests/test_ai_search.py` **72 passed**、`tests/test_collector.py` **55 passed**
- `node --check src/mc_live_hub/web/lab.js`: exit 0
- 他レーンの同時編集により一時的にテストが揺れた時間帯があったが、最終状態で全件 PASS を再確認。

## 4. 統合前ライブ検証（専用一時インスタンス `:8012`・worktree 参照）

- 他レーンが共有 `:8002` を頻繁に再起動するため、統合前は worktree を `MC_REPO_PATH` にした専用 `mc-live-hub`（`127.0.0.1:8012`）を起動して検証（終了後に停止）。`.env` は未変更、ゲームスロット・cloudflared・他 Platform サービスは未操作。
- **API／メディア**:
  - `/api/lab/catalog`: HTTP 200、`feat-cooking-expanded-ingredients-and-crops` が存在（他レーンfeature先行のため index 4）、`screenshots=3`（`image`/`animation`/`animation`）。
  - 3メディア配信: 各 HTTP 200・`nosniff`、PNG は `image/png` 129,320 B（SHA一致）、WebP×2 は `image/webp` 830,914 B / 1,088,654 B（SHA一致、VP8X ANIMビットあり）。
  - 新規feature公開安全スキャン: 禁止語ヒット0。既存 B-262（2メディア）も維持。
- **AI検索**（ローカル `:8012`、12クエリ: 新作物/追加食材/ねぎ/だいこん/キャベツ/さつまいも/大豆/にんにく/畑/かつ丼/育成アニメーション/調理アニメーション）: 全件 HTTP 200・`no_match=false`・B-253が1位。
- **実 Chromium CDP E2E**（Chrome 159.0.8154.59、Desktop 1440×900 / Mobile 390×844、`docs/audits/2026-12-19-B-267-kantalab-shots/e2e-result.json`）: **`ok:true`**（`repoMode="worktree-override-private-8012"`）
  - コンソールエラー0・ページエラー0・HTTP≥400エラー0・失敗リクエスト0（`/favicon.ico` は404を `ignoredFaviconErrors` に分離）。
  - B-253カード（画像/全3件バッジ）・詳細ドロワー・ライトボックス1/3（画像 960×540）・2/3（成長アニメ 960×540）・3/3（調理アニメ 960×540）・アニメーション一覧「その他のモーション・動画」先頭2本の読込・モバイル1列表示・横溢れ0px・壊れ画像0。
- Visual QA・パトロール詳細は §5・§6。

## 5. 独立 Visual QA（`gemini-4-neon-high`）

- 初回: **FAIL** `P0=0 / P1=6 / P2=2 / P3=2`（内部ID露出・縦長見切れ・S3モデルのはみ出し・調理アニメの暗転/ステップ同期/重なり）。
- 修正1回目後: **FAIL** `P0=0 / P1=1 / P2=1 / P3=0`（静止画右下の余白不足で「全3件」「クリックで拡大」が「にんにく」文字に重なる＋左上余白タイト）。
- 修正2回目後（最終）: **PASS** `P0=0 / P1=0 / P2=0 / P3=2`（モバイル「全3件」バッジ上端がにんにくカード下枠に数px近接、アニメーション一覧2本目で「▶アニメ」バッジとステップピルが近接するが重なり・判読障害なし）。
- 詳細: [Visual QA 記録](./2026-12-19-B-267-kantalab-visual-qa.md)。

## 6. 独立パトロール（Read-Only 4体）

- 初回:
  - パトロール1（collector・B-253仕様・公開安全）: **PASS** `P0=0/P1=0/P2=0/P3=0`
  - パトロール2（メディア生成・生成物）: **PASS** `P0=0/P1=0/P2=0/P3=5`（スクリプトコメント旧80F等の軽微事項）
  - パトロール3（AI検索・テスト・UI）: **PASS** `P0=0/P1=0/P2=2/P3=2` → P2 の検索テスト先頭/抑制 assert 追加と公開AI検索の統合後確認で対応
  - パトロール4（SubQ 敵対的）: **PASS** `P0=0/P1=0/P2=6/P3=11` → 計画書の寸法定義・順位条件・PNG枚数・一時物/未追跡物・バックアップ復元方針を修正し、公開最終確認を統合後へ
- 再確認: パトロール3・4の再確認を実施（結果は [パトロール記録](./2026-12-19-B-267-kantalab-patrols.md) に記載）。
- 残 P3（公開支障なし）: スクリプト旧コメント（80F）/2MiB超過時最終ガード・PIL代替経路の簡易さ、Windowsフォント依存、アニメーション一覧見出しが既存の「ペット・ボス・演出」表記のまま、E2E/API検証スクリプトがTemp運用、モバイルバッジ数px近接。

## 7. `main` 統合後（通常 `.env`・公開環境）の最終確認

- **統合**: `main` へ **`5e77acad`**（`merge(B-267)`）で統合。最新 main（`d781db68` 時点）をブランチへ取り込み済み（`4f6bd972`、ブランチ先端 `961c4609`）。他レーンの未コミット変更（`docs/batches/B-260-...` の1件）はマージ前後で diff SHA-256 が完全一致し未接触。`check-main-clean` は他レーンの未コミット／未追跡物により dirty 判定だったため、**B-267 関連パスのみ**をマージコミットに含めた（他レーンのファイルは一切ステージ・変更していない）。
- **サービス**: 通常 `.env`（`MC_REPO_PATH=C:\Users\12100f\Desktop\じさく`）で `mc-live-hub`（`:8002`）を再起動して確認。他レーンが共有 `:8002` を自 worktree 参照で再起動する時間帯があり、その間は一時的に B-253 `shots=0` や 502 が発生したが、通常環境へ戻して最終確認し、終了時も通常環境で稼働中。`.env` ファイルは未変更。
- **公開カタログ（最終）**: `https://knt5.com/api/lab/catalog` HTTP 200、`catalog_version=v-021bf05fb0ff53d0`、`feature_count=65`、B-253 は index 5（他レーン feature が先行するため。IDで確認）・`screenshots=3`・`kinds=["image","animation","animation"]`・公開安全スキャン禁止語ヒット0。B-262（2メディア）も維持。
- **公開メディア3枚**: 全件 HTTP 200・`nosniff`、ハッシュはローカル main リポジトリ実体と一致。
  - PNG: `image/png` 129,320 B / `D5DEA3633DA3975C15E928DBA8A9BB75C85FEB326C4ABF3FC0125E3EAFECDBE9`
  - 成長WebP: `image/webp` 830,914 B / `D0FC6A9AAA1B072FA7D7DE1F04178E92B9EEBBACFE257545B32797101FFCBC1A`
  - 調理WebP: `image/webp` 1,088,654 B / `24782758C45975795BA451B358EA26B428DEE48ACF2B49397D96B588A52C5C47`
- **公開実ブラウザ E2E**: `docs/audits/2026-12-19-B-267-kantalab-shots/e2e-result.json` を `repoMode="main-env-after-merge"` で再取得し **`ok:true`**（Chrome 159.0.8154.59、Desktop 1440×900 / Mobile 390×844、コンソールエラー0・ページエラー0・HTTP≥400エラー0・失敗リクエスト0、カード／ドロワー／ライトボックス1/3〜3/3／アニメーション一覧先頭2本／横溢れ0／壊れ画像0）。実画面スクリーンショットも最終状態へ更新。
- **公開AI検索**: 12クエリ（新作物/追加食材/ねぎ/だいこん/キャベツ/さつまいも/大豆/にんにく/畑/かつ丼/育成アニメーション/調理アニメーション）を公開APIで確認。初回一括確認では9件が HTTP 200・B-253先頭、3件（ねぎ・だいこん・キャベツ）が他レーン再起動中の一時502だったため、再起動後に3件を再実行し全て HTTP 200・`no_match=false`・B-253先頭を確認（合計12/12）。ローカル／専用インスタンスでも12/12を確認済み。
- **片付け**: merge リース解放・レーン完了登録のうえ、worktree・ローカルブランチを削除。`STATUS.md`／`NEXT-CONTEXT.md` に B-267 を追記。

## 8. 安全境界・残課題

- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）、`distribution/client-installer/pins.json`、本番 DB/playerdata、`secrets/`、`ai-worker/`、`.env` の値・ゲーム本体コード/リソースパックは未変更・非出力。リソースパックは読み取り専用。
- メディアは既存3Dモデルを描画した **3Dモデルプレビューアニメーション**であり、実クライアントの録画ではない（本文・キャプションに明記）。実機クライアントでの最終目視・手触り確認はユーザー確認事項として残す。
- 提示画像はKantaLab表示に合わせて16:9へ再レイアウトした（内容は同一、内部ID除去）。旧プレビューは削除済み。
- 外部 Platform は git 管理外かつ他レーンと共有のため、バックアップは他レーン更新前のものであり丸ごと復元しない（B-253関連行のみ外科的除去が安全）。

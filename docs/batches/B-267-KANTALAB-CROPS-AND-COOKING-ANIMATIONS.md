# Batch B-267: 追加作物の成長画像・育成アニメーション・ご飯調理アニメーションの KantaLab 反映

- **状態**: `IN_PROGRESS`（検証・パトロール・専用インスタンス E2E 完了、`main` 統合と公開最終確認待ち）
- **作成日**: 2026-12-19
- **関連**: [B-253](./B-253-COOKING-INGREDIENTS-EXPANSION.md) / [B-262](./B-262-COOKING-GATHERING-FLOW.md) / [B-263](./B-263-KANTALAB-COOKING-GATHERING.md) / [B-247](./B-247-KANTALAB-COOKING-SHOWCASE.md)
- **担当モジュール**: `distribution`（3Dモデルプレビューアニメーション生成スクリプト）／`docs`（生成メディア・計画・監査）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab）
- **作業ブランチ / worktree**: `feat/b267-kantalab-crop-cooking-animations` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b267-kantalab-crop-cooking-animations`
- **保護境界**: 本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。ゲーム本体コード・リソースパックは変更しない（既存3Dモデルを読み取り専用で描画）。

---

## 1. ゴール / 非ゴール

### ゴール
1. ユーザー承認済みの **追加作物6種（ねぎ・だいこん・キャベツ・さつまいも・大豆・にんにく）成長段階プレビュー画像** を KantaLab 公開用に整備して反映する（見た目・内容は維持し、公開メディア内の内部バッチ表記のみ除去）。
2. **育てるアニメーション**（追加作物6種が S0 芽→S1→S2→S3 収穫まで育つ 3Dモデルアニメーション）を作成し、KantaLab に反映する。
3. **ご飯を作るアニメーション**（食材を炒めて「かつ丼」のご飯が完成するまでを既存3Dモデルで描く調理アニメーション）を作成し、KantaLab に反映する。
4. KantaLab の curated feature に **B-253（新作物6種・新食材36種）** を追加し、上記3メディア（静止画＋アニメーション2本）を掲載。アニメーション一覧（`SHOWCASE_MEDIA_FEATURE_IDS`）・AI検索・テストも更新する。

### 非ゴール
- ゲーム内の作物・食材・レシピ・ドロップ率・3Dモデル・リソースパックの変更。
- 実クライアントでの新規 OpenGL 撮影（今回は既存の3Dモデルから生成するプレビューアニメーション。実機クライアントの手触り確認はユーザー担当のまま）。
- B-253 以外の未反映バッチの追加。

---

## 2. メディア生成設計（じさくリポジトリ）

### 2-1. 生成スクリプト
- 新規 `distribution/spikes/cooking-models/generate_crop_cooking_showcase.py`:
  - 既存 `generate_cooking_models.py` の `render_model_from_disk` を読み取り専用で利用し、既存の3Dモデル JSON/PNG（`distribution/resourcepack/fugu-cooking/...`）から各フレームを描画する。
  - PIL でフレーム合成、`C:\fugu-work\tools\ffmpeg\bin\ffmpeg.exe` の `libwebp_anim` で Animated WebP（VP8X `ANIM`）へエンコードする。
  - 出力先 `docs/audits/assets/b253/`。再実行可能（乱数固定）。
- 変更前 Platform ファイル（`collector.py` / `ai_search.py` / `lab.js` / `test_collector.py` / `test_ai_search.py`）は `%LOCALAPPDATA%\Temp\opencode\b267-kantalab-backup\` へ退避。

### 2-2. 出力メディア（3点・すべて公開安全）
1. `docs/audits/assets/b253/new-crops-growth-preview.png`（静止画・**960×540 16:9**・129,320 B・SHA-256 `D5DEA3633DA3975C15E928DBA8A9BB75C85FEB326C4ABF3FC0125E3EAFECDBE9`）
   - 追加作物6種のカードを **2行×3列** で配置し、各カードに日本語の作物名、S0〜S3の成長モデル、収穫食材を表示（日本語のみ・内部ID/英語IDなし）。`render_model_from_disk` で3Dモデルを描き直す。
   - 左上は「▶ 動きあり」バッジ回避の安全余白（ヘッダーは x=270 開始）、右下は「全3件」「クリックで拡大」バッジ回避の無地余白（下段カード下端 y=448、x≥660/y≥448 は背景色のみ）。フッター注記は左下に1回。
2. `docs/audits/assets/b253/new-crops-growth-animation.webp`（Animated WebP・960×540・12fps・**72フレーム**・830,914 B・SHA-256 `D0FC6A9AAA1B072FA7D7DE1F04178E92B9EEBBACFE257545B32797101FFCBC1A`）
   - 追加作物6種（ねぎ・だいこん・キャベツ・さつまいも・大豆・にんにく）が S0→S1→S2→S3 と育つ様子を、既存3Dモデルを実際に描画して成長段階ごとにクロスフェード。
   - 各カードはラベル帯・モデル専用セーフエリア（bboxフィットで枠/ラベルに非接触）・進捗バーを分離。S3で収穫スパークル、ループ境界はクロスフェードで自然につなぐ。
3. `docs/audits/assets/b253/cooking-rice-bowl-animation.webp`（Animated WebP・960×540・12fps・**84フレーム**・1,088,654 B・SHA-256 `24782758C45975795BA451B358EA26B428DEE48ACF2B49397D96B588A52C5C47`）
   - 「ご飯を作る」調理アニメーション: 食材（米・豚バラ肉・パン粉・醤油）を四隅に配置 → 鉄フライパン（`iron_skillet` / `iron_skillet_toss`）へ吸い込んで調理（背面レイヤーの炎・湯気） → **かつ丼**（`dish_katsudon`）が完成し湯気・スパークル。
   - 見出し「ご飯を作る — かつ丼ができるまで」、3ステップ表示（① 食材をあつめる / ② フライパンで炒める / ③ かつ丼 完成！）。全フレーム一定の明るさ（全画面暗転なし）、ステップ③はかつ丼登場と同期。

### 2-3. 品質条件
- 2本とも `RIFF`/`WEBP`/`VP8X` の `ANIM` ビットあり、PIL で複数フレーム認識、960×540、**各2 MiB 以下**、破損フレームなし。
- 画像内に内部語（バッチID、`fugu-*`、ツール名、パス等）を入れない。3Dモデルの見た目・色・形は既存アセットのまま。

---

## 3. KantaLab 反映設計（Platform 5ファイル）

- `src/mc_live_hub/catalog/collector.py`
  - `_CURATED_BATCH_FEATURES` の `"B-262"` の次（`"B-249h"` より前）に `"B-253"` を追加:
    - `id="feat-cooking-expanded-ingredients-and-crops"`, `play="life"`, `stage="テスト公開中"`, `stage_class="is-blue"`。
    - 新作物6種（ねぎ・だいこん・キャベツ・さつまいも・大豆・にんにく）・新食材36種・合計12作物/48食材・既存レシピ40種不変・既存ドロップ率枠（草8%/成熟バニラ作物15%）・大釜クラフト9種・全190点3Dモデル・畑でS0→S3成長・`/cook` ガイド等を公開安全な日本語で記述（内部語禁止）。
  - `_CURATED_BATCH_DATES["B-253"]="2026-12-18"`、`_CURATED_BATCH_COMMANDS["B-253"]=("/cook","/menu","/kasegi")`。
  - `_CURATED_BATCH_SHOT_SPECS["B-253"]` に上記3メディアと正確なキャプション（静止画：成長段階S0〜S3＋収穫食材、成長：3Dモデル成長アニメーション、調理：ご飯（かつ丼）ができるまでを3Dモデルで描いた調理アニメーション）を登録。
- `src/mc_live_hub/web/lab.js`
  - `SHOWCASE_MEDIA_FEATURE_IDS` に `"feat-cooking-expanded-ingredients-and-crops"` を追加（アニメーション一覧／その他のメディアに2本を表示）。
- `src/mc_live_hub/services/ai_search.py`
  - 料理拡張用の独立シノニムグループ `_COOKING_EXPANSION_SYNONYMS`（新作物/追加作物/作物追加/新食材/追加食材/食材追加/ねぎ/だいこん/キャベツ/さつまいも/大豆/にんにく/畑/かつ丼/調理・成長・育成アニメーション）を追加。汎用単独語は入れず、B-253固有語一致時は旧グルメ・経済ショップグループを展開しない。ひらがな正規化に `しんさくもつ/しんしょくざい/はたけ/かつどん` を追加。
- `tests/test_collector.py`
  - 他レーン追加分を含む定義件数・カタログ件数・先頭順の連動更新。
  - 新規 `test_collector_b253_cooking_expansion_curated_and_media`: 一時リポジトリで B-253 feature が先頭、フィールド・コマンド・3メディア（PNG＋WebP×2、`kind` が `image`/`animation`/`animation`、HTTP 200、`image/png`・`image/webp`、`nosniff`、バイト一致）・公開安全を検証。期待パス・キャプションはハードコードし collector 定義と完全一致検証。
- `tests/test_ai_search.py`
  - 新規 `test_ai_search_cooking_expansion_synonyms_match_and_stay_public_safe`: 20クエリで B-253 が先頭一致、公開安全・禁止語なしを検証。
  - 新規 `test_ai_search_generic_queries_do_not_expand_cooking_expansion_group`: 汎用クエリ非展開、B-253固有クエリで旧グルメ/経済ショップ語が展開されないことを検証。
- 既存の B-242/B-239/B-261/B-262/B-246/B-249h テスト・機能は非破壊維持。

---

## 4. 検証・公開反映ゲート

1. 実装はサブエージェントへ委譲（メディア生成と KantaLab 実装を並列、ファイル非重複）。指揮官は検証・統合・報告を担当。
2. 独立 Read-Only パトロール 4 体（Muse Ember 1.1 Max ×3 ＋ SubQ Savant 1.4 ×1、観点分割）で **P0=0 / P1=0**（指摘は修正・再確認）。
3. `pytest` 全件・`node --check lab.js` PASS。メディアの `VP8X ANIM`・複数フレーム・960×540・2 MiB 以下を機械検証。
4. サービス検証: 他レーンが共有 `mc-live-hub`（`:8002`）を頻繁に再起動するため、統合前は worktree 参照の専用一時インスタンス（`127.0.0.1:8012`）で完全検証し、`main` 統合後は通常 `.env`（main 参照）の共有サービス／公開 `https://knt5.com` で最終再確認する。`.env` ファイル自体は変更しない。共有サービスでは他レーン追加機能（B-242/B-239等）が B-262/B-253 より先頭に並ぶため、順位は固定indexではなくIDで確認する。
   - ローカル／公開 `/api/lab/catalog`: B-253 が存在し `screenshots=3`（`kind`＝image/animation/animation）、関連コマンド・公開安全。B-262の既存2メディアも維持。
   - 3メディア URL が HTTP 200、PNG/WebP の Content-Type・`nosniff`・SHA-256 一致。
   - 実 Chromium E2E（Desktop 1440×900 / Mobile 390×844）: B-253カード・ドロワー・3メディア・ライトボックス1/3〜3/3・アニメーション一覧先頭2本・横溢れ0・壊れ画像0・コンソールエラー0。
   - AI 検索 API で B-253 固有クエリが先頭一致（ローカル全12クエリ、公開はレート制限回避のため間隔調整して確認）。
5. 独立 Visual QA（`gemini-4-neon-high`）: 静止画、両アニメーションのキーフレーム（開始・中間・終了）、KantaLab 実画面スクリーンショットを目視し **P0=0 / P1=0**。ゲーム内 GUI の最終目視はユーザー確認事項として残す。
6. 検証記録・パトロール記録・Visual QA 記録を作成し、計画書を `CLOSED` 化。`main` へ安全にマージ（merge リース取得・最新 main 取り込み）、統合後通常環境で最終再確認、`STATUS.md`／`NEXT-CONTEXT.md` 更新、worktree／ブランチ／レーンを片付ける。

---

## 5. 完了条件
- [x] 静止画（公開安全版・960×540）・成長アニメーション（72F）・調理アニメーション（84F）生成、VP8X ANIM・960×540・各2 MiB以下を機械検証
- [x] KantaLab 実装・テスト更新、`pytest` 全件 PASS、`node --check lab.js` PASS
- [x] 独立パトロール 4 体 PASS（P0=0 / P1=0、指摘修正・再確認済み）
- [ ] 3メディア HTTP 200・SHA一致・実 Chromium E2E PASS（統合前は専用一時インスタンスで確認済み、統合後の公開環境で最終再確認）
- [x] 独立 Visual QA PASS（P0=0 / P1=0、初回P1=6→修正→最終PASS）
- [ ] 検証記録・計画書 CLOSED・`main` 統合・STATUS/NEXT-CONTEXT 更新・worktree 片付け

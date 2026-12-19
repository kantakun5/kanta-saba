# Batch B-273: 実調理アニメーション（切る→炒める→盛り付け）の KantaLab 追加反映

- **状態**: `IN_PROGRESS`
- **作成日**: 2026-12-19
- **関連**: [B-267](./B-267-KANTALAB-CROPS-AND-COOKING-ANIMATIONS.md) / [B-253](./B-253-COOKING-INGREDIENTS-EXPANSION.md) / [B-262](./B-262-COOKING-GATHERING-FLOW.md) / [B-247](./B-247-KANTALAB-COOKING-SHOWCASE.md)
- **担当モジュール**: `distribution`（調理工程アニメ生成スクリプト・出力）／`docs`（メディア・計画・監査）／外部 `C:\Users\12100f\Desktop\Platform\services\mc-live-hub`（KantaLab）
- **作業ブランチ / worktree**: `feat/b273-kantalab-cooking-action-animation` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b273-kantalab-cooking-action-animation`
- **保護境界**: 本番 `26.2 - コピー`・`pins.json`・本番 DB・`secrets/`・`ai-worker/`・`.env` の値は未接触／非出力。ゲーム本体・リソースパックは読み取り専用（既存3Dモデルのみ描画）。

---

## 1. ゴール / 非ゴール

### ゴール
1. 既存の B-253 KantaLab ショーケース（画像＋成長アニメ＋調理アニメの3メディア）を維持したまま、**実際に調理している様子が分かる新しい実調理アニメーション**を追加する。
2. 新アニメは既存3Dモデルを使い、**「① まな板で切る → ② フライパンで炒める → ③ 盛り付けて完成」**の3工程を明確に描く（かつ丼づくり）。960×540・12fps・96F・Animated WebP（VP8X ANIM）・2 MiB以下・ループ・全フレーム一定の明るさ。
3. KantaLab の `_CURATED_BATCH_SHOT_SPECS["B-253"]` に4番目のメディアとして追加し、フィードカード説明文・詳細ドロワー・ライトボックス4枚・アニメーション一覧（同featureの3本目）に自動表示させる。B-253の `summary` / `detail` / `specs` にも実調理アニメ追加を追記。
4. テスト・独立パトロール4体・Visual QA・E2E・公開最終確認を PASS して `main` 統合・記録更新・片付け。

### 非ゴール
- 既存3メディア（成長画像・成長アニメ・既存調理アニメ）の差し替え・変更（SHA不変を維持）。
- ゲーム内コード・3Dモデル・リソースパック・レシピ・確率の変更。
- 実クライアントでの OpenGL 録画。今回は既存3Dモデルを描画した **調理工程アニメーション**（3Dモデルプレビュー）であり、その旨をキャプション・本文で明記。
- KantaLab のグローバルUI（カード枠・バッジ・見出し等）の変更。

---

## 2. 新アニメーション設計（`docs/audits/assets/b253/cooking-process-animation.webp`）

- 生成: 既存 `distribution/spikes/cooking-models/generate_crop_cooking_showcase.py` の `generate_cooking_process_animation()`。既存3出力は再実行しても同一バイト（既存SHA不変）。乱数固定・一時領域後始末。
- 仕様: 960×540・12fps・96フレーム（7,999ms）・Animated WebP（`RIFF`/`WEBP`/`VP8X`、byte20 `0x12` ANIMビット）・920,896 B（2 MiB以下）・ループ。SHA-256 `AACD0B3AF265DAD7E5728C8AE0AE4A2A65B6FF8638F203D4E6CB90B9127CFFEA`。
- 見た目: B-267 の調理アニメと統一した濃色の温かいキッチン背景＋下部カウンター帯（y=500）。タイトル「実際に調理する — かつ丼づくりの3工程」（cx=510・28px）、サブ「3Dモデルによる調理工程アニメーション」、3ステップピル（y=96〜134, 幅288: ① まな板で切る / ② フライパンで炒める / ③ 盛り付けて完成！）を上部に配置。KantaLabアニメーション一覧の左上「▶ アニメ」バッジ（概ね x<220, y<95）を避けるセーフエリア。全フレーム一定の明るさ（全画面暗転なし）。画像内テキストは日本語のみ・バッチID/内部ID/ツール名なし。
- **工程1（切る / 0–31F）**: 既存 `cutting_board_active` の3Dレンダーからまな板本体（刻み済み食材）を抽出し、`cutting_board` の3Dレンダーから切り出した一体型包丁（柄＋刃）を幅78pxで8F周期に上下（トントン）。まな板中央の豚バラ `ing_pork_belly` は打撃フレーム（2/10/18/26F）ごとに 176→140→110→80→56px と刻まれて小さくなり、刻み小片（`ing_negi`/`ing_cabbage`/`ing_pork_belly`）がリズムよく跳ねる。浮遊包丁パーツは描画しない。炎や別工程の器具と重ならない。
- **工程2（炒める / 32–64F）**: `iron_skillet` のみ（単一の柄・クロスフェードなし）を上下動-26px＋傾き±4°でトス。フライパン内/周囲に具材（豚バラ・ねぎ・キャベツ・パン粉）が**消えずに残り**、8F周期で弧を描いて舞い上がり再び戻る。背面レイヤーに炎（カウンター線 y=500 を越えない）、湯気・油はねスパークル。フライパンは単一柄・下端 y<=480 に収める。醤油瓶演出はノイズ・視認性の観点で初回Visual QA後に削除。
- **工程3（盛り付け / 65–92F）**: 64Fまでフライパン表示。65Fでクリーンに切替し、`dish_katsudon` が幅340px以上で明確に登場（バウンスで所定位置へ）。上から刻んだ薬味（`ing_negi` 小片）がパラパラ落ちてトッピングされ、全着地後の82Fから「完成！」バッジ＋金色スパークル、湯気が立つ。65–92Fは常に完成料理が表示され、空の器具だけの状態を作らない。
- **ループ（93–95F→0F）**: 92→93Fで工程1ピルへ切替＋まな板・包丁フル表示へクリーン切替（クロスフェードなし）。93–95Fもチョップ周期 `frame%8` が継続し、96%8=0 のため 95→0F で自然につながる。工程境界（31→32F, 64→65F, 92→93F）でモデルの二重写り・空フレームなし。
- キャプション（公開安全・完全一致でテスト固定）:
  `まな板で切る→フライパンで炒める→盛り付けるまでを3Dモデルで描いた実調理アニメーション。`

## 3. KantaLab 反映設計（Platform 2ファイル）

- `src/mc_live_hub/catalog/collector.py`
  - `_CURATED_BATCH_SHOT_SPECS["B-253"]` の末尾に `("docs/audits/assets/b253/cooking-process-animation.webp", 上記キャプション)` を追加（既存3件は不変）。
  - B-253 の `summary` 末尾に実調理アニメーション公開中を追記（フィードカードで4件目を説明）。`detail` / `specs` にも「まな板で切る→フライパンで炒める→盛り付ける工程を3Dモデルで描いた実調理アニメーションも公開中です。」を追記（既存の必須文言・数値は維持、公開安全）。
- `tests/test_collector.py`
  - `test_collector_b253_cooking_expansion_curated_and_media` の期待タプルを4件へ更新し、完全一致検証を維持。
  - `screenshots` 4件・`kind=["image","animation","animation","animation"]`・Content-Type（PNG1＋WebP3）・nosniff・バイト一致・公開安全・禁止語/ポート非混入を検証。新キャプションの部分文字列、`summary`/`detail`/`specs` 個別の必須文言も検証。
- `web/lab.js`: 変更不要（feature id は既に `SHOWCASE_MEDIA_FEATURE_IDS` 登録済み。新アニメは自動的にアニメーション一覧へ表示）。
- `ai_search.py`: 変更不要（`_COOKING_EXPANSION_SYNONYMS` 登録済み）。並行レーンが `test_ai_search.py` の汎用「料理」1位期待を B-253 へ更新しており、B-273後の全テスト252件PASSを確認。
- 共有カタログでは他レーンfeatureが先行するため順位は固定indexでなくIDで確認。

## 4. 検証・公開反映ゲート

1. 実装はサブエージェントへ委譲（メディア生成修正と KantaLab 実装を並列、ファイル非重複）。変更前 Platform 2ファイルを `%LOCALAPPDATA%\Temp\opencode\b273-kantalab-backup\` へ退避。同バックアップは他レーン更新前の古いスナップショットであり、**丸ごと復元せず**ロールバック時も B-253 関連行のみ外科的除去する。指揮官は検証・統合・報告。
2. 新アニメの機械検証: 960×540・VP8X ANIM・96F・7,999ms・2 MiB以下・既存3メディアSHA不変・背景一定/暗転なし。
3. `pytest` 全件（252 passed）・`node --check lab.js` PASS。
4. 独立 Read-Only パトロール4体（Muse Ember 1.1 Max ×3 ＋ SubQ Savant 1.4 ×1）で **P0=0 / P1=0**（指摘は修正・再確認）。
5. 独立 Visual QA（`gemini-4-neon-high`）: 新アニメの各工程キーフレーム、KantaLab 実画面（カード全4件バッジ・ドロワー・ライトボックス1/4〜4/4・アニメーション一覧に3本・モバイル）を目視し **P0=0 / P1=0**。初回FAIL指摘（工程1包丁・工程2二重柄/はみ出し・カード説明文等）を修正後に再QA。
6. 統合前検証は worktree 参照の専用一時インスタンス（`:8013`）で実施（共有 `:8002` は他レーンが頻繁に再起動するため）。`main` 統合後は通常 `.env`（main参照）で再起動し、公開 `https://knt5.com` の4メディア HTTP 200・SHA一致・E2E・AI検索既存動作を最終確認。
7. 検証記録・パトロール記録・Visual QA 記録を作成し、計画書を `CLOSED` 化。`STATUS.md`／`NEXT-CONTEXT.md` 更新、worktree／ブランチ／レーンを片付ける。

## 5. 完了条件
- [ ] 新実調理アニメ生成（920,896 B・960×540・96F・VP8X ANIM・2 MiB以下・既存3メディアSHA不変）
- [ ] KantaLab 4メディア登録・summary/detail/specs/キャプション更新、`pytest` 全件 PASS、`node --check lab.js` PASS
- [ ] 独立パトロール4体 PASS（P0=0 / P1=0）
- [ ] 独立 Visual QA PASS（P0=0 / P1=0）
- [ ] 専用インスタンスE2E・統合後公開4メディア/E2E/公開安全 PASS
- [ ] 検証記録・計画書 CLOSED・`main` 統合・STATUS/NEXT-CONTEXT 更新・worktree 片付け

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
2. 新アニメは既存3Dモデルを使い、**「① まな板で切る → ② フライパンで炒める → ③ 盛り付けて完成」**の3工程を明確に描く（かつ丼づくり）。960×540・12fps・約96F・Animated WebP（VP8X ANIM）・2 MiB以下・ループ・全フレーム明るさ一定。
3. KantaLab の `_CURATED_BATCH_SHOT_SPECS["B-253"]` に4番目のメディアとして追加し、詳細ドロワー・ライトボックス4枚・アニメーション一覧（同featureの3本目）に自動表示させる。B-253本文にも実調理アニメ追加を追記。
4. テスト・独立パトロール4体・Visual QA・E2E・公開最終確認を PASS して `main` 統合・記録更新・片付け。

### 非ゴール
- 既存3メディア（成長画像・成長アニメ・既存調理アニメ）の差し替え・変更（SHA不変を維持）。
- ゲーム内コード・3Dモデル・リソースパック・レシピ・確率の変更。
- 実クライアントでの OpenGL 録画。今回は既存3Dモデルを描画した **調理工程アニメーション**（3Dモデルプレビュー）であり、その旨をキャプション・本文で明記。

---

## 2. 新アニメーション設計（`docs/audits/assets/b253/cooking-process-animation.webp`）

- 生成: 既存 `distribution/spikes/cooking-models/generate_crop_cooking_showcase.py` を拡張し、新規出力1点を追加。既存3出力は再実行しても同一バイト（既存SHA不変）を維持する。乱数固定・一時領域後始末。
- 仕様: 960×540・12fps・約96フレーム（約8秒）・Animated WebP（`RIFF`/`WEBP`/`VP8X`、ANIMビット）・2 MiB以下・ループ。
- 見た目: B-267 の調理アニメと統一した濃色の温かいキッチン背景＋下部カウンター帯、上部にタイトル「実際に調理する — かつ丼づくりの3工程」、サブ「3Dモデルによる調理工程アニメーション」、3ステップピル（① まな板で切る / ② フライパンで炒める / ③ 盛り付けて完成！）。全フレーム一定の明るさ（全画面暗転なし）。画像内テキストは日本語のみ・バッチID/内部ID/ツール名なし。
- **工程1（切る）**: 既存 `cutting_board` / `cutting_board_active` を交互切替して包丁のトントン動作を表現。まな板の上に食材（例: `ing_pork_belly` 等）を置き、刻まれた小片（`ing_negi` / `ing_cabbage` 等）がリズミカルに跳ねる/飛び散る。炎や別工程の器具と重ならないレイアウト。
- **工程2（炒める）**: `iron_skillet` / `iron_skillet_toss` を軽くトス。フライパン内/上に具材（肉・野菜・パン粉等）が**消えずに残り**、トスに合わせて弧を描いて舞い上がり再び戻る。背面レイヤーに炎、湯気・油はねスパークル。`ing_soy_sauce` を傾けて調味料の滴が落ちる演出（具材やラベルと重ならない）。
- **工程3（盛り付け）**: `dish_katsudon` が中央にバウンス登場し、上から刻んだ薬味（`ing_negi` 等）がパラパラ落ちてトッピングされ、湯気・スパークル・「完成！」表示。フライパン/まな板は退場し、空の器具だけが③点灯で残る状態を作らない。
- ループ: 最終数フレームでモデルのみフェード/スライドして工程1開始状態へ自然に戻す（背景・ヘッダー・ステップバーは明るいまま）。
- キャプション（公開安全・完全一致でテスト固定）:
  `まな板で切る→フライパンで炒める→盛り付けるまで、かつ丼づくりの調理工程を3Dモデルで描いた実調理アニメーション。`

## 3. KantaLab 反映設計（Platform 2ファイル）

- `src/mc_live_hub/catalog/collector.py`
  - `_CURATED_BATCH_SHOT_SPECS["B-253"]` の末尾に `("docs/audits/assets/b253/cooking-process-animation.webp", 上記キャプション)` を追加（既存3件は不変）。
  - B-253 の `detail` / `specs` に、切る→炒める→盛り付ける実調理アニメーションを追加した旨を追記（既存の必須文言・数値は維持、公開安全）。
- `tests/test_collector.py`
  - `test_collector_b253_cooking_expansion_curated_and_media` の期待タプルを4件へ更新し、完全一致検証を維持。
  - `screenshots` 4件・`kind=["image","animation","animation","animation"]`・Content-Type（PNG1＋WebP3）・nosniff・バイト一致・公開安全・禁止語/ポート非混入を検証。ダミーAnimated WebPは追加パスへ配置。
- `web/lab.js` / `ai_search.py`: 変更不要（feature id は既に `SHOWCASE_MEDIA_FEATURE_IDS` 登録済み。新アニメは自動的にアニメーション一覧へ表示）。
- 共有カタログでは他レーンfeatureが先行するため順位は固定indexでなくIDで確認（B-267と同じ）。

## 4. 検証・公開反映ゲート

1. 実装はサブエージェントへ委譲（メディア生成と KantaLab 実装を並列、ファイル非重複）。変更前 Platform 2ファイルを `%LOCALAPPDATA%\Temp\opencode\b273-kantalab-backup\` へ退避。指揮官は検証・統合・報告。
2. 新アニメの機械検証: 960×540・VP8X ANIM・複数フレーム（約96F）・2 MiB以下・既存3メディアSHA不変。
3. `pytest` 全件・`node --check lab.js` PASS。
4. 独立 Read-Only パトロール4体（Muse Ember 1.1 Max ×3 ＋ SubQ Savant 1.4 ×1）で **P0=0 / P1=0**（指摘は修正・再確認）。
5. 独立 Visual QA（`gemini-4-neon-high`）: 新アニメの各工程キーフレーム、KantaLab 実画面（カード全4件バッジ・ドロワー・ライトボックス1/4〜4/4・アニメーション一覧に3本・モバイル）を目視し **P0=0 / P1=0**。
6. 統合前検証は worktree 参照の専用一時インスタンス（`:8012`）で実施（共有 `:8002` は他レーンが頻繁に再起動するため）。`main` 統合後は通常 `.env`（main参照）で再起動し、公開 `https://knt5.com` の4メディア HTTP 200・SHA一致・E2E・AI検索既存動作を最終確認。
7. 検証記録・パトロール記録・Visual QA 記録を作成し、計画書を `CLOSED` 化。`STATUS.md`／`NEXT-CONTEXT.md` 更新、worktree／ブランチ／レーンを片付ける。

## 5. 完了条件
- [ ] 新実調理アニメ生成（960×540・約96F・VP8X ANIM・2 MiB以下・既存3メディアSHA不変）
- [ ] KantaLab 4メディア登録・本文追記、`pytest` 全件 PASS、`node --check lab.js` PASS
- [ ] 独立パトロール4体 PASS（P0=0 / P1=0）
- [ ] 独立 Visual QA PASS（P0=0 / P1=0）
- [ ] 専用インスタンスE2E・統合後公開4メディア/E2E/公開安全 PASS
- [ ] 検証記録・計画書 CLOSED・`main` 統合・STATUS/NEXT-CONTEXT 更新・worktree 片付け

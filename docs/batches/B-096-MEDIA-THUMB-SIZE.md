# B-096 — チャット画像サムネイルの大きさを設定できるようにする

状態: **CLOSED（主要目的。既定 200×72 とプレビュー全体表示を実クライアントで確認済み。追加目視は任意）**（2026-10-22）

親: B-074 / B-094 の続き。ユーザー要望（2026-10-22）「画像サイズがちょっと小さすぎる。設定からサイズを変えられるようにし、デフォルトを大きくしたい。解像度に大きさを依存されたくない」。

## ゴール

1. チャットに出る画像サムネイルの最大サイズを `config/fugu-companion/media.properties` で変えられる
2. 既定を今より大きくする。16:9 の画像で、現状の 64×36 GUI px から 128×72 GUI px（2 倍）にする
3. サイズは GUI スケールを掛ける前の GUI 単位で決める。GUI スケールを変えても、チャット文字に対する論理的な大きさは変えない
4. 既存の `inlineThumbHeightLines` は読み続ける。旧既定の 4 は新しい既定 72 px に移行する
5. 画像の縦横比を維持し、元画像より拡大しない。チャットの行予約・クリック・スクロールを壊さない
6. 設定変更はクライアントを入り直すと反映される。ゲーム内の設定画面は作らない

## 非ゴール

- 大きな閲覧画面（`ImagePreviewScreen`）のサイズ変更。画面いっぱいに近く、今回の不満はチャットの小さいサムネイル
- 物理ピクセルを完全に固定するモード。GUI スケール変更時にスペーサー行を作り直す必要があり、スクロール・履歴・クリックを壊すリスクが高い
- ゲーム内の設定画面・キー切替。画面の配置と文言はデザイン領域なので別バッチ
- サーバー、プロトコル、握手の mod 版 `0.1.0`、`fugu:media_offer` v1、`fugu:media_config` v1
- 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、playit、秘密、配布ピン
- プレイヤー DB、`playerdata`、`bags.yml`
- チャット履歴の 100 件上限を根本から減らすこと（1 行 = 1 スペーサーのまま。8 行で画像 1 枚あたり 9 メッセージ）

## ロックした判断

| 項目 | 判断 |
|------|------|
| 座標系 | GUI 単位（`guiScale` を掛ける前の px）。チャットの行予約・クリック・スクロールと同じ座標系 |
| 幅のキー | `inlineThumbWidthPx`。既定 200、範囲 32〜320。実際の幅は `min(設定, innerWidth - 8)` |
| 高さのキー | `inlineThumbHeightPx`。既定 72、範囲 18〜90 |
| 旧キー | `inlineThumbHeightLines`（2〜10）。新しい高さキーが無いときだけ使う |
| 旧既定の移行 | `inlineThumbHeightLines=4` は旧既定とみなし、72 px として読む。4 を維持したいときは `inlineThumbHeightPx=36` |
| 行数への丸め | `rows = clamp(round(heightPx / lineHeight), 2, 10)`。実高さは `rows * lineHeight`（設定値と完全一致しないことがある） |
| 既定の見た目 | 行間 0 で 8 行 = 72 GUI px。16:9 は 128×72、正方形は 72×72。現状の 2 倍 |
| 幅の上限 | 旧 140 を 200 に上げる。10 行 16:9 の 160×90 をカバーする |
| 縦横比 | `fit` で維持。元画像より拡大しない。設定は「最大枠」であって exact サイズではない |
| 大きな閲覧画面 | 変更しない。`ImagePreviewScreen` は `width-40` × `height-70` のまま |
| 反映 | 入り直し（`InlineThumbs.reload` は JOIN / リソース再読込時）。既存メッセージの行数は変えない |
| 既存メッセージ | 設定を変えても、すでにチャットにある画像の行数は変えない。次の入室・次の画像から |
| 履歴消費 | 8 行 = 画像 1 枚あたり 9 メッセージ。100 件上限で約 11 枚。10 行で約 9 枚。これは許容し、docs に書く |
| ゲーム内画面 | 作らない。`media.properties` のキーと docs のみ |

## 触るモジュール

- `fugu-companion-fabric` のクライアント表示と設定
  - `InlineThumbSettings`
  - `InlineThumbLayout`
  - `InlineThumbs`
  - `ChatThumbMixin`
  - `FuguCompanionClient` の新規ファイルテンプレート
  - `InlineThumbTest`
- `docs/ops/VISUAL-CHECKS.md` の「チャットに小さいサムネが出る」と B-095 のキー表記
- `docs/STATUS.md`

触らない: `fugu-media-bridge`、`fugu-media-gateway`、`fugu-core-plugin`、`fugu-companion-bridge` の握手、`fugu-companion-client` のメディア API。

## 手順

1. この計画書を書き、`STATUS.md` の「いまここ」に B-096 を足す
2. `InlineThumbSettings` に新キーと範囲、旧キーのフォールバックを足す。純粋な読み取りロジックにして単体テストを先に書く
3. `InlineThumbLayout` に `maxWidth(innerWidth, configuredWidth)` と `rowsForHeight(heightPx, lineHeight)` を足す。既定の `LINES` と `MAX_WIDTH` を新しい既定に合わせる
4. `InlineThumbs` で設定を読み、`thumbWidthPx` / `thumbHeightPx` / `heightLines` を保持する。`spacerLines` と `paint` が同じ行数を使うようにする。`schedule` の最大幅・最大高さも同じ設定から計算する
5. `ChatThumbMixin` から `spacerLines` へ `getLineHeight()` を渡す
6. `FuguCompanionClient.ensureConfig` の新規ファイルテンプレートに新キーとコメントを足す。既存ファイルには `InlineThumbs.reload` が不足キーを追記する（旧キーが 4 のときだけ高さ 72 を追記）
7. 単体テスト:
   - 新キーの既定 200×72
   - 範囲のクランプ（幅 32/320、高さ 18/90）
   - 高さ 72 が行間 0/1/2 で 8/4/3 行になる
   - 高さ 90 が 10/5/3 行になる
   - 新キーが旧キーより優先される
   - 旧キー 4 が 72 px に移行する
   - 旧キー 6 は 6 行のまま
   - 幅 200 / チャット幅 320 で 200、チャット幅 100 で 92
   - 16:9 / 正方形 / 縦長 / 小さい元画像の `fit`
   - `textureSize` の 512 cap が guiScale 4 でも維持される
8. `:fugu-companion-fabric:test` と `:fugu-companion-fabric:build` を通す
9. 検証 `C:\Users\12100f\Desktop\26.2\client-mods\FuguCompanion.jar` を更新し、ゲーム停止中に `.minecraft/mods` へ差し替える。旧 jar は `mods-backup`
10. 検証サーバーへ入り、既定で画像が今より大きく出ること、`media.properties` の `inlineThumbWidthPx` / `inlineThumbHeightPx` を変えると次の入室で変わることを目視する
11. B-095 の再送修正も同じクライアントで再確認する。`media config received gateway=<公開URL>` と `media upload gateway=<公開URL>` が両方出るまで B-095 は CLOSED にしない
12. 結果をこの計画書に追記し、`STATUS.md` を更新する

## 完了条件

- [x] `inlineThumbWidthPx` / `inlineThumbHeightPx` でサイズを変えられる（実装・テスト済み）
- [x] 新規ファイルの既定が 200×72 GUI px。16:9 で 128×72（現状の 2 倍）
- [x] 既存の `inlineThumbHeightLines=4` が 72 px に移行する（テスト済み）
- [ ] GUI スケールを変えても論理サイズが変わらない（物理ピクセルとテクスチャ解像度だけが変わる。追加目視は任意。今はやらない）
- [x] 画像の縦横比が維持され、元画像より拡大されない（チャットは確認。プレビュー全体表示は 2026-10-22 にユーザー確認）
- [ ] チャットの行予約・クリック・スクロールが壊れない（行間・幅変更時の二重/縮小は B-097 で `RESERVED_ROWS` 方式に修正。追加目視は任意。今はやらない）
- [ ] `inlineThumbnails=false` は今までどおり効く（追加目視は任意。今はやらない）
- [x] `fugu-companion-fabric` の単体テストが成功する
- [x] 検証クライアントで、既定の大きさが大きくなったことをユーザーが目視した（2026-10-22）
- [ ] 設定変更後の大きさをユーザーが目視する（追加目視は任意。今はやらない）
- [x] B-095 の公開 URL 受信を同じクライアントで再確認する（2026-10-22 21:14〜21:15）
- [x] 本番、playit、秘密、配布ピンを触っていない

> **2026-10-22 判定: B-096 は CLOSED（主要目的）。** 既定 200×72、旧キー移行、設定キー、プレビュー全体表示は確認済み。残る追加目視（設定変更、GUI スケール、`inlineThumbnails=false`、行間・幅変更時のスクロール）は低優先度の任意確認とし、今は再起動・jar 差し替えをしてまでやらない。必要になったときだけ追加確認する。

## 結果（2026-10-22）

- 実装: `InlineThumbSettings` / `InlineThumbLayout` / `InlineThumbs` / `ChatThumbMixin` / `FuguCompanionClient` のテンプレート。最初のクライアント jar は `0.1.3-S9`（SHA256 `E3B5FD3B6E23C7DFF643AAE1B57F1387D51B446B0553EE529F5165EC0461B327`）
- 2026-10-22 21:33: B-097 のプレビュー/速度修正と行数修正を入れた `0.1.4-S9`（SHA256 `5A88B73A984F6D451EAA0F6FE339B5C6A8A2B64D210D6D55936772328A3D8774`）をビルドし、`26.2/client-mods/FuguCompanion.jar` にステージ。ゲーム終了後に `.minecraft/mods` へ差し替え済み
- 実クライアント: クライアントログ `inline thumbnails on (200x72 GUI px)`。ユーザーが「チャットの画像サイズが大きくなっている」と確認
- 既存 `inlineThumbHeightLines=4` は残っていてよい。新高さキーが無いときだけ 72 px として読み、`media.properties` には `inlineThumbWidthPx=200` / `inlineThumbHeightPx=72` を追記した（新キーが優先）
- プレビューと速度は [B-097](B-097-MEDIA-PREVIEW-PERF.md) の 0.1.4-S9 で修正。2026-10-22 にユーザーが「表示も改善された」「かなり早くなった」と確認し、プレビューは元画像全体を表示した
- コードレビュー中-1: チャットの行間・幅を変えたときに、スペーサー作成時と描画時の行数がずれて二重・縮小しうる。B-097 の 0.1.4-S9 で、スペーサー作成時の行数を `RESERVED_ROWS` に保存し、描画時の `blockFull` 再分割をやめる修正を入れた。追加目視は任意（今はやらない）
- 物理 px 固定は、GUI スケール変更時にスペーサー行を作り直す必要があり、既存メッセージ・スクロール・クリックを壊すため非ゴールにした
- 大きな閲覧画面は既に画面いっぱいなので、サイズ設定は共有しない

## 実装チャットへの依頼文

B-096。チャット画像サムネイルの大きさを `config/fugu-companion/media.properties` で変えられるようにする。新キー `inlineThumbWidthPx`（既定 200、32〜320）と `inlineThumbHeightPx`（既定 72、18〜90）を GUI 単位で持ち、旧 `inlineThumbHeightLines`（2〜10）は新しい高さキーが無いときだけ使う。旧既定の 4 は 72 px に移行する。行数は `round(heightPx / lineHeight)` を 2〜10 にクランプし、実高さは行数 × 行の高さ。16:9 は 128×72 で現状の 2 倍。大きな閲覧画面、ゲーム内設定画面、物理 px 固定、サーバー、プロトコル、握手、本番、playit、秘密、配布ピンは触らない。単体テストのあと、検証クライアントで既定と設定変更を目視する。B-095 の公開 URL 受信も同じクライアントで再確認する。計画書を先に書き、STATUS を更新してから実装する。

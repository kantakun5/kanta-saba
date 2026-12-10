# B-092 — 本番に載せる

状態: **計画（ユーザーの本番 OK 待ち）**（2026-10-18、2026-12-10 更新）

波: **最後**。B-081〜B-098 が CLOSED になり、その時点でユーザーが本番への OK を出してから。第1波・第2波とは並列にしない。

このバッチは機能を足さない。検証まで終わったものを、本番へまとめて移す。

> **更新（2026-12-07・B-200 完了）:** 方針は **参加に Fugu Companion（Fabric 26.2 Mod）必須（`companion-required: true`）**（バニラ未導入では参加不可）。`B-200`（[B-200-COMPANION-REQUIRED-GATE.md](B-200-COMPANION-REQUIRED-GATE.md)）で Paper 26.2 + Fabric 26.2 の configuration-phase hello（`fugu:hello_c2s` / `fugu:hello_s2c`）を実装・実機 2 回連続検証済み。**本番配備時は `companion-required: true` へ切り替え、最新 `FuguCompanion-0.1.6-S9.jar` を同時配布する**（未導入クライアントはワールド入場前に日本語案内付きで `MISSING_MOD` 切断される）。
>
> **更新（2026-12-10・B-219 完了）:** [B-219-UNIFIED-RESOURCEPACK-HOST.md](B-219-UNIFIED-RESOURCEPACK-HOST.md) で静的 3 パック（`fugu-gacha` / `fugu-lounge` / `fugu-potions`）を単一 ZIP（`FuguUnifiedPack.zip`）で配信する `FuguCore` 統合リソースパックホストを導入済み。本番では `FuguCore/config.yml` の `unified-resource-pack`（`gateway-pack-path: media-gateway/packs/FuguUnifiedPack.zip` / `public-base-url: http://<gateway公開URL>/packs`）を MediaGateway と合わせ、起動後に `/fugu pack status` を確認する。
>
> **P0注意（2026-10-25）:** B-106 で Trade / link-required / LevelledMobs のP0は直した。**B-107（stage停止・config保持・lock検証・preflight実走・live-test -Stage）も CLOSED**。本番 stage はユーザーの明示 OK 待ち。

## 決定事項

全部のスイッチを付けてステージする。そのあと設定を入れる。

- **`companion-required: true`**（`B-200` で configuration-phase hello 実装＆実機検証済み。最新 `FuguCompanion-0.1.6-S9.jar` 配布とセットで有効化し、MOD 未導入者の参加を遮断する）
- Discord とつないだ人だけ入れる（`link-required: true`。DiscordSRV 未attach＋allowlist空の間は B-106 の fail-open でキックしない。attach 後に enforcement 開始）
- 本番に Kimi のキーを置く。親がコピーする。値は印刷しない
- 画像の仕組みを playit で公開する（B-091 の手順）
- Companion の配布版を新しくする

日数モブは、B-089 のコマンドで日数を決めてから有効にする。コマンドは `/difficulty setday <n>`（[B-089](B-089-LM-CAP-CATCHUP.md)）。`-ApplyLevelledMobsRules` はそのあと。

実際のクライアントで目で見る項目（画像、視野、角笛）は、ユーザーに頼む。

進捗の投稿は今までどおり自動で行う。

本番へ進める直前に、あらためてユーザーの OK が要る。この計画書ができたことは、その OK ではない。

## ゴール

1. 検証で載っている一式が、本番フォルダへ 1 回で入る
2. 同じ日に Companion 必須と、Discord リンク必須になる
3. Kimi のキー、gateway の playit、Companion のピンとインストーラが本番の形になる
4. 日数をユーザーが決めた値にしてから、日数モブの rules を有効にする
5. 目視 3 件はユーザーの結果が残るまで「未確認」のまま

## 非ゴール

- B-081〜B-098 の未完了を、このバッチの中で実装すること
- dual approval、完全な maintenance FSM、verified cold backup
- プレイヤー DB のコピー、上書き、移行
- キー、合言葉、webhook URL をチャット・ログ・git に出すこと
- `secrets/`、`ai-worker/`、`*key*.txt` を実装チャットが読むこと（親が本番のファイルへコピーするだけ）
- OK の前に本番 Target へ stage すること
- 進捗投稿の経路を止めること、手投稿に変えること

## 触るモジュール

機能モジュールは触らない。OK のあと、親が次だけを操作する。

- `distribution/scripts/stage-prod-26.2.ps1` の本番 Target（`C:\Users\12100f\Desktop\26.2 - コピー`）
- 本番の設定（`companion-required`、`link-required`、Kimi のキーファイル、gateway の合言葉ファイル、`FuguCore` の `unified-resource-pack`（`file: resourcepacks/FuguUnifiedPack.zip` / `public-base-url` / `gateway-pack-path: media-gateway/packs/FuguUnifiedPack.zip`）、`FuguSoundboard` の `custom-pack.public-base-url` / `gateway-pack-path`、`FuguRpg` の `hunt.enabled: true` / `hunt.min-players: 4`）
- `distribution/packwiz/` と Companion のインストーラ
- B-091 の playit 手順に沿った、gateway 用 TCP トンネル

第1波・第2波のモジュールとは同時に編集しない。

## 変えないもの

- 検証フォルダ `C:\Users\12100f\Desktop\26.2` を本番と取り違えない
- プレイヤー DB は触らない
- 進捗投稿は `distribution\scripts\progress-report.ps1` の自動のまま
- 日数モブは、日数を決める前に有効にしない
- 画像の中身を止めるシステムは足さない（Discord のルール）

## ロックした判断

| 順番 | やること |
|------|----------|
| 0 | B-081〜B-098 が CLOSED。ユーザーが「本番へ載せてよい」と言う。この一言が無いときは止める |
| 1 | 検証と同じスイッチで、本番 Target へ stage する。プレイヤー DB は含めない |
| 2 | 同じ日に **`companion-required: true`**（`B-200` 実装＆実機検証済み・最新 `FuguCompanion` 配布と同日切替）と `link-required: true` |
| 3 | 親が Kimi のキーを本番の `plugins/FuguDiscordHub/kimi-api-key.txt` へコピーする。コマンドの出力に中身を出さない |
| 4 | gateway の合言葉は B-091 のファイル経由。playit の TCP を gateway の待受へ向ける。ゲーム用トンネルとは別。`start-gateway.bat` の `--pack-root "%~dp0packs"` と、`FuguCore` の `unified-resource-pack`（`enabled: true` / `file: resourcepacks/FuguUnifiedPack.zip` / `http-port: 0` / `http-path: /FuguUnifiedPack.zip` / `gateway-pack-path: media-gateway/packs/FuguUnifiedPack.zip` / `public-base-url: http://<gateway公開URL>/packs` / `prompt: "Fugu 統合リソースパック"` / `required: false` / `send-on-enable: true`、公開パス `/packs/FuguUnifiedPack.zip`）および `FuguSoundboard` の `gateway-pack-path: media-gateway/packs/FuguSoundboardPack.zip` / `public-base-url: http://<gateway公開URL>/packs` を合わせる |
| 5 | Companion の packwiz ピンとインストーラを `FuguCompanion-0.1.6-S9.jar` に合わせる（`pins.json`、installer-manifest、packwiz、patchnotes の latest を作り直す） |
| 6 | 本番で `/difficulty status` を見る。ユーザーが決めた n で `/difficulty setday <n>`。そのあと `-ApplyLevelledMobsRules`（B-106 の `-AllowProduction` で本番パスが通る） |
| 7 | ユーザーが画像（B-095 の公開 URL 受信、B-096 のサムネイルサイズ、B-097 のプレビュー全体表示、B-098 の圧縮/即時行を含む）、視野、角笛、サウンドボードの追加音（B-101）を実クライアントで見る。代理で合格にしない |
| 8 | 計画を閉じたあとの進捗投稿は、今までどおり自動 |

## B-108 で追加された本番設定

B-092 の前に、次を本番へ入れる。値は画面に出さない。

- **MediaGateway の secret**: `media-gateway/media-gateway.secret` と `plugins/FuguMediaBridge/media-gateway.secret` に同じランダム値（16文字以上）を置く。`start-gateway.bat` は `--production --secret-file` で起動する
- **MediaBridge**: `plugins/FuguMediaBridge/config.yml` を次にする
  - `control-base-url: "http://127.0.0.1:8787"`（Paper → Gateway の制御は loopback。公開 URL に secret を送らない）
  - `public-gateway-url: "http://<公開ホスト>:<ポート>"`（Companion に配る URL）
  - `production: true`
  - `shared-secret: ""`
  - `shared-secret-file: "media-gateway.secret"`
  - `allow-dev-secret: false`
- **ProposalBridge**: `plugins/FuguProposalBridge/config.yml` を次にする
  - `production: true`
  - `allow-dev-secret: false`
  - `shared-secret` は本番用のランダム値（または `shared-secret-file`）
  - `auto-apply-within-guardrail: false`（人間承認を必須にする）
  - `require-dual-approve: true`
  - 必要なら `approver-allowlist` に承認者の UUID を列挙する
- **Worker**: `ai-worker/proposal-secret.txt` に ProposalBridge と同じ secret を置く。`start-worker.bat` は `--secret-file` で読む
- **DiscordSRV**: `distribution/scripts/apply-discordsrv-chat-formats.ps1 -Target <本番>` を実行し、MC 名の二重表示と `%name%`（ニックネーム）を消す
- **公開前の確認**: `distribution/scripts/security-smoke.ps1` を実行し、無認証 `/v1/token` が 401、公開 meta に `sub` が無いことを確認する

## 手順

1. OK が会話にあることを確認する。無いなら本番のファイルを変えない
2. **本番を止めてから stage する。** `stage-prod-26.2.ps1` は `session.lock` / `server-port` を見て、起動中なら何も書かずに止まる（B-107）
3. stage は `artifacts.lock.json` の必須 jar / SHA を検証し、Paper / FuguCore / Vault の preflight が通ってから target を書き換える（B-107）
4. stage は既存の `FuguCore/config.yml` を保持する。既定へ戻したいときだけ `-ResetCoreConfig` を付ける（B-107）
5. 上の表の順。検証 Target と本番 Target をコマンドに明示する
6. 秘密はコピー先のパスだけを結果に書く。値は書かない
7. 目視が終わるまで、画像・視野・角笛を合格にしない
8. CLOSED は、stage が終わり、設定が入り、目視は「ユーザー待ち」か「ユーザーが合格」と結果に書いたあと

## テスト

このバッチに単体テストは無い。直前の検証ライブが B-081〜B-098 の各計画に残っていることを、着手時に確認する。

本番で親が見るもの:

- サーバーが起動し、`link-required` が true、`companion-required` が true（`B-200` 実装＆実機検証済み。`Companion configuration gate: required=true` ログ確認＋Companion クライアントが `CONFIGURE accept` で参加でき、バニラが `MISSING_MOD` で切断されること）
- `/difficulty setday` のあとで rules を置いたこと
- `/fugu pack status`（`fugu.admin` / OP）で `unified-pack active=true`・公開 URL（`.../packs/FuguUnifiedPack.zip`）・SHA-1・ポートが正常であることを確認（必要時は `/fugu pack reload` / `/fugu pack resend [player]`）
- キーファイルが本番にあり、中身を表示していないこと

## ライブシナリオ

本番そのものが確認の場。検証での再ライブは、このバッチの必須にしない。

ユーザーへの目視:

1. 画像（png に加え、webp と動く GIF）。送り先がサーバーの公開 URL になること（B-095）
2. チャットサムネイルの既定サイズと設定変更（B-096）、プレビューが元画像全体を表示すること（B-097）、2MB超の圧縮と`[画像]`行の即時表示（B-098）
3. 視野ポーション
4. 角笛を 1 回開く（自分用と他人用の音量）

## 完了条件

- [ ] 着手時の OK が結果の表にある
- [ ] 本番へ一式を stage した。プレイヤー DB は未変更
- [ ] 同じ日に Companion 必須とリンク必須
- [ ] Kimi のキーを置いた（値は未記載）
- [ ] gateway の playit を開いた
- [ ] Companion のピンとインストーラを更新した
- [ ] `setday` のあとで日数モブを有効にした
- [ ] 目視 5 件はユーザーの結果だけを書いた
- [ ] 進捗投稿の自動は残っている

## 実装チャットへの依頼文

B-092 は、B-081〜B-098 が CLOSED で、ユーザーが本番 OK を出したあとの親の作業。機能コードは書かない。OK が無いなら本番 Target を触らない。秘密の値は読まない、出さない。日数は `/difficulty setday` のあとで `-ApplyLevelledMobsRules`。画像（B-095 の公開 URL 受信、B-096 のサムネイルサイズ、B-097 のプレビュー全体表示、B-098 の圧縮/即時行）、視野、角笛の合格はユーザーの目視だけ。進捗投稿は自動のまま。

## 結果

| 日付 | 判断 | メモ |
|------|------|------|
| | | 未着手。本番 OK はまだ無い |

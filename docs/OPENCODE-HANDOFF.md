# opencode への引き継ぎ（計画と目標の全部）

作成: 2026-10-21  
対象: opencode のハーネスで動くエージェント  
状態の正本は `docs/STATUS.md`。この文書は「何を、どの順で、どの決まりでやるか」をまとめたもの。STATUS と食い違ったら STATUS が正しい。

## 0. この文書の読み方

1. この文書を最後まで読む
2. `docs/STATUS.md` の「いまここ」を読む
3. 着手する計画書（`docs/batches/`）を読む
4. 触るモジュールのコードを読む

ユーザーは英語を読まない。ユーザーへの返事、質問、報告、計画書、コミットメッセージの本文は日本語で書く。コード中の識別子は英語でよい。

---

## 1. 分担

### opencode がやること（デザイン以外の全部）

- 計画書を書く、STATUS を更新する、計画書を CLOSED にする
- Java / Gradle の実装、設定ファイル、スクリプト（PowerShell、Node の mineflayer シナリオ）
- 単体テスト、ビルド、検証サーバーへのステージ、ライブテスト（ボット）
- コミット
- 本番への配備（ユーザーの OK があるときだけ。§4 の決まりに従う）
- 進捗の Discord 投稿（`progress-report.ps1`。自動）
- 調査（プラグインの互換、API、規約、ログ）
- ユーザーへの質問（判断が要るとき。選択肢を短く並べる）

### opencode がやらないこと（デザイン）

デザインは別の担当がやる。opencode は手を出さない。

| 範囲 | 例 |
|------|----|
| 見た目 | GUI・HUD・画面の配置、色、アイコン、アニメーションの見え方 |
| 文言表 | `docs/design/*-COPY.md` の新規作成と文の書き直し |
| サイト | `distribution/patchnotes-site/` などの Web ページの見た目、knt5 サイトの画面 |
| 素材 | リソースパック、テクスチャ、モデル（BetterModel）、フォント |
| デザインの道具 | `.cursor/skills/refero-design/` を使う仕事 |

境目の決まり:

- 新しい機能に、プレイヤーに見える文が要るとき: 既存の文言表の調子で**仮の文**を入れて実装を進める。計画書の結果欄に「文言: デザイン待ち」と、仮の文の一覧（ファイルと行）を書く
- 既存の文言表に文があるときは、その文をそのまま使う
- 画面の配置は、既存の画面と同じ作りで最小限にする。見た目の作り込みはしない
- 数値（値段、確率、時間、倍率）は「デザイン」ではない。opencode の担当。ただし決めるのはユーザー（§6）

### ユーザーにしかできないこと

- 本番へ載せる OK を出す
- 実際のクライアント（Companion を入れたゲーム）で目で見る確認。opencode が代わりに合格にしない
- 日数モブの日数 n を決める
- 値段・確率・税率などの数値を決める
- playit のトンネルを作る、Discord の設定画面を触る

---

## 2. プロジェクトの目標

**Fugu** は、身内（友達）だけの Minecraft Java 26.2 サーバー。Paper のプラグイン群と、Fabric のクライアント mod（Fugu Companion）の monorepo。

目指していること:

1. 友達が毎日入って遊べる、独自の経済（ふぐコイン）とやり込み要素があるサーバー
2. 経済が壊れない（物価が AI の提案で動き、税で通貨が消え、稼ぎすぎ・賭けすぎに上限がある）
3. Discord と一体（リンク必須、双方向チャット、画像、不在中のまとめ）
4. 本番の友達のデータを絶対に壊さない（DB と playerdata は触らない）
5. テストは人ではなくエージェントが回す。人の目が要るのは見た目だけ

元の設計台帳は `plans/INDEX.md`、元ルートとの対応は `docs/progress/ROUTE-VS-NOW.md`。

---

## 3. 場所とコマンド

### 二つのホーム（取り違えない）

| | 検証 | 本番 |
|--|------|------|
| パス | `C:\Users\12100f\Desktop\26.2` | `C:\Users\12100f\Desktop\26.2 - コピー` |
| ポート | 1123（online-mode） | 25565 |
| 役割 | ステージの既定 Target。ライブテストの場 | 友達が来る側 |
| 触ってよいか | よい | **ユーザーの OK があるときだけ** |

Paper 26.2-87。JDK は `C:\fugu-work\tools\jdk-25`。本番の起動は本番フォルダの `start.bat`。友達用のゲームのトンネルは playit `atoms-buy.tun.ply.gg`。

### ビルド

```powershell
$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'
$env:GRADLE_USER_HOME='C:\gradle-home-fugu'
.\gradlew.bat <タスク> --no-daemon
```

出力先は `%LOCALAPPDATA%\Temp\fugu-build\<モジュール>`。モジュールの一覧は `settings.gradle.kts`。

### 検証へのステージ

```powershell
distribution\scripts\stage-prod-26.2.ps1 -Target 'C:\Users\12100f\Desktop\26.2' -StageS5 -StageS6F -StageNext -StageS9 -StageS10
```

- `-StageNext` は必ず付ける
- jar は既存の設定ファイルを上書きしない。新しい設定キーは、検証（本番なら本番）の `plugins/<名前>/config.yml` へ手で足す
- `FuguMobBridge.jar` が無いと警告が出る。先に `:fugu-mob-bridge:jar` をビルドする

### ライブテスト（ボット）

```powershell
distribution\scripts\live-test.ps1 -Scenario <名前>
```

- シナリオは `distribution/live-test/scenarios/*.mjs`。証拠は `distribution/spikes/evidence/live-test/`
- 合格は **2 回連続 PASS**
- 手順の詳細は `docs/ops/LIVE-TEST.md`
- ボット名は `fugubot1`〜`fugubot3` だけ

### 進捗の投稿

```powershell
distribution\scripts\progress-report.ps1 -Batch B-xxx -Scenario <名前>
```

計画書を CLOSED にしたら叩く。友達向けと開発ログの 2 チャンネルに、Kimi が書いた文とライブのスクショが出る。自動のまま。手投稿に変えない。

### コミット

```powershell
git -c user.name=kanta -c user.email=kanta@local commit -m "..."
```

- `distribution/resourcepack/FuguGachaTickets.zip` は**毎回外す**（変更が出ていても入れない）
- `.gradle/`、`build/`、秘密のファイルは入れない
- リモートは無い。push しない

---

## 4. 絶対の決まり

破ったら取り返しがつかないもの。迷ったら止まってユーザーに聞く。

### 秘密

次の中身を**読まない、表示しない、ログに出さない、コミットしない**。確かめるときはサイズかハッシュだけ。

- `C:\Users\12100f\Desktop\26.2\ai-worker\typesafe-api-key.txt`（TypeSafe / Jev のキー）
- `secrets/progress-report/` の中身（Kimi のキー、webhook URL）
- 各サーバーの `plugins/FuguDiscordHub/kimi-api-key.txt`
- メディアゲートウェイの `media-gateway.secret` と、すべての `*.secret`
- webhook URL を書いたファイル

コピーが要るときは `Copy-Item` だけを使い、中身を出力しない。

### 本番

- ユーザーの「本番へ載せてよい」がその会話に無いときは、本番フォルダのファイルを 1 つも変えない
- 計画書ができたことは OK ではない。前の会話の OK も使わない。着手の直前に聞く
- 本番 Target をコマンドに書くときは、パスを明示する（既定値に頼らない）

### プレイヤーのデータ

- プレイヤー DB、`playerdata`、`bags.yml` をコピー・上書き・移行しない（検証→本番、本番→検証のどちらも）

### ボットと人

- ボットは `fugubot1`〜`fugubot3` だけ
- 人の op 名（`kanntakun05`、`poterian0818`、`kantatest`、`sato`、`ttmhs417`）をボットやテストに使わない
- offline-mode にするときは 127.0.0.1 だけで待ち受ける

### 日数モブ

- 本番の LevelledMobs の rules（`-ApplyLevelledMobsRules`）は、本番で `/difficulty status` を見て、ユーザーが決めた n で `/difficulty setday <n>` をしたあと。ユーザーの OK も要る

### 止めたもの

- ルーンの他スポーク（D-066 で停止）は再開しない

---

## 5. 作業の進め方

Cursor 側の決まり（`.cursor/rules/work-batch-plans.mdc`）を写したもの。opencode でも同じに守る。

### 計画書なしで実装しない

1. `docs/batches/` に計画書を 1 ファイル書く。テンプレは `docs/batches/README.md`（状態 / ゴール・非ゴール / ロックした判断 / 手順 / 完了条件 / 実装チャットへの依頼文）
2. `docs/STATUS.md` の「いまここ」をその計画書へ向ける
3. 実装は、計画書のゴール・非ゴール・手順だけをやる。計画に無いことを思いついたら、別の計画書にする
4. 終わったら計画書を CLOSED にし、結果の表を書く。STATUS を更新する。元ルートの位置が変わったら `docs/progress/ROUTE-VS-NOW.md` も更新する
5. 次の番号は B-098 から（B-097 まで作成済み）

### 並列

- 「実装中」の計画書は複数あってよい。条件は**触るモジュールが重ならないこと**（ビルドの出力先 `fugu-build\<モジュール>` を共有するため）
- 1 つの計画書の中も、モジュールで分けたレーンを並列にしてよい。レーンの境目（API の形など）は計画書で先に決めておく
- 各レーンは自分のモジュールの単体テストだけ回す
- **ステージ・ライブテスト・コミットは 1 本ずつ、順番に**（検証サーバーが 1 台）
- 同じモジュールを触る計画書は、前のものをコミットしてから着手する

### テスト

- 単体テストは触ったモジュールの分を全部回す
- 前から落ちているテスト（触っていないなら無視してよい）: `fugu-core-plugin` の `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent` と `PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`。検証ワールドの特定の player dat を期待するため。環境依存
- 新しい機能には、ライブシナリオ（`*.mjs`）を足して 2 回連続 PASS を取る
- ボットで確かめられない見た目は `docs/ops/VISUAL-CHECKS.md` に「どこ / 何を / 何秒」で書き、ユーザーに頼む

### ユーザーへの報告

- 日本語。結果を先に書く。短く
- 何を決めてほしいかがあるときは、選択肢を並べる。おすすめを 1 つ示す
- ログやスタックトレースをそのまま貼らない。要点を日本語で書く

---

## 6. 決めるのはユーザー（勝手に決めない）

- 値段、確率、税率、上限、倍率、時間などの数値
- 新しい機能を足すかどうか、どの順でやるか
- 本番へ載せるかどうか
- 外部サービス（API、プラグイン、トンネル）を増やすかどうか
- 友達に見える仕様の変更（入れる人の条件、必須 mod など）

調べて案を出すのは opencode。案は「いまの値 / 案 / 理由」を短く並べる。

---

## 7. Companion（クライアント mod）を触るときの決まり

2026-10-18 に、フリーズと「この画像は表示できません」を何度も出した。そこで学んだこと。

- 画面は `gui.setScreen` で開く。tick やクリックの処理から `setScreenAndShow` を呼ばない（描画が止まる）
- 描画のスレッドを止めない。ダウンロード、デコード、フォルダの読み込みは別スレッドでやる。テクスチャの登録は描画スレッドで、次の tick 以降にやる
- 描画の中の例外は捕まえる（落とさない）
- `extractBackground` を 1 フレームで 2 回呼ばない（ぼかしは 1 フレーム 1 回まで。2 回目で例外になる）
- 閉じるときはテクスチャを解放する。キャッシュから追い出すときも解放する
- 握手の mod 版は `0.1.0`、フレームの版は 1 のまま。変えると全員が参加を拒否される
- 既定キー: 画像をファイルから送る = J（O はバニラのフレンド一覧）、クリップボードから送る = U、職スキル = R / G
- jar をユーザーの `%APPDATA%\.minecraft\mods\` に入れるのは、Minecraft のクライアントが止まっているときだけ。動いていたらユーザーに閉じてもらう
- ボットは Companion を持たない。Companion の見た目は単体テストと、ユーザーの目視で確かめる

---

## 8. いまの状態（2026-10-24）

- コンテキスト圧縮後の引き継ぎは [NEXT-CONTEXT.md](NEXT-CONTEXT.md) を最初に読む。計画書は B-092 が計画、B-095 が CLOSED、B-096 が CLOSED（主要目的。追加目視は任意）、B-097 が CLOSED（ローカル短絡・プレビュー確認済み。取得側フォールバックは別件）、B-098 が主要目的 CLOSED（圧縮・即時行・サムネ）、B-099 が CLOSED（取得フォールバック）。B-081〜B-094 は検証ライブまたは単体テストで CLOSED
- 最後のコミットは `7596c9e`。作業ツリーには B-095/B-096/B-097 のコードと docs が未コミット。`FuguGachaTickets.zip` はコミットしない
- 検証サーバーは 2026-10-29 14:42 に B-109c 修正版を反映して起動（PID 2644、`Done`、`127.0.0.1:1123`、`Link enforcement=off`、`autoApply=false`、`dualApprove=true`）。B-109c でエンチャント付きボート/トロッコの復元、チェスト付きの中身の二重ドロップ修正、サンゴの死骸への引き継ぎ、落下砂の着地先引き継ぎ、エンチャント土＋クワのスナップショット上書き防止、クラフトのエンチャント合算（255超え・呪い保持）、食べ物/ポーションの常時エンチャント（死亡まで）を実装し、ユーザーが実クライアントで全項目を確認済み。**B-100 / B-106 / B-107 / B-108 / B-109 / B-109b / B-109c は CLOSED**。MediaGateway は前回 PID 2636（`--production` + secret file）。扉・行揃え・チケット5/5・トレード相手不在表示も確認済み。`FuguSoundboard` 48 sounds、価格オラクル **1,435行**。次は B-110 / B-111。B-092 本番配備はユーザーの明示 OK 待ち
- メディアゲートウェイは開発用の設定で `127.0.0.1:8787` に起動中（PID 9392、2026-10-24 再起動）。本番用ではない
- playit のトンネル `practically-terrier.tun.ply.gg:58136` → `127.0.0.1:8787` は 2026-10-18 と 2026-10-22 に `/health` HTTP 200
- Companion `FuguCompanion-0.1.6-S9.jar`（SHA256 `736790A9F210DB164CA1F4A0F05F82BE5FC1D8ACA16073275C24AC004D2E4507`）を `26.2/client-mods/FuguCompanion.jar` と `.minecraft/mods` にインストール済み。旧 `0.1.5-S9` は `mods-backup/FuguCompanion-0.1.5-S9-before-b099.jar` に退避
- Gateway は新jarで再起動済み（PID 20544、開発モード）。Paper plugin は `26.2/plugins/FuguMediaBridge.jar` に差し替え、Paper再起動済み（PID 12172、`FuguMediaBridge enabled`）
- 外部プレイヤーは loopback ではないので、ローカル短絡の速さにならない。公開 URL 経由の画像送信・取得は画像サイズに比例して遅い。
- 2026-10-22 B-098 調査: 媒体トンネルが Mumbai2 `209.25.143.16`（`data_center_id 28`、ping 140ms）、ゲーム用は Tokyo1 `69.9.190.16`（`data_center_id 16`、11〜18ms）、Asia は Singapore1（`data_center_id 18`、90ms）。直接 upload は約40Mbps、媒体は約0.7Mbps。回線ではなく経路が主因の候補。無料の新トンネル / Premium 東京・アジア / サムネ endpoint を比較する計画を [B-098](batches/B-098-MEDIA-EXTERNAL-SPEED.md) に作成。2026-10-23、TCP Asia `signaling-exporters.tun.ply.gg:19791` が HTTP 200、562KB の upload は Asia 3.22秒 / Mumbai 4.37秒。さらに既存の `practically-terrier.tun.ply.gg` を Asia に変更でき、ホスト名・ポート58136のまま A レコードだけ `209.25.142.16`（Singapore）に変わった。同じ562KB upload は 2.73秒（約206KB/s）。サーバー設定は変更不要。Asia は約1.4〜1.6倍だがまだ不足。2026-10-23 18:38、実クライアントで3.2MB→465KBの圧縮と`[画像]`行の即時表示、Discord投稿まで成功。サムネは`maxEdge=512`のGatewayバグ（縮小ループ下限640）で一度失敗し、下限64に修正してGateway再起動済み（PID 8924）。18:50 / 18:54 の再送でサムネ・プレビューも表示され、ユーザーが「いいねできてる」と確認。**B-098 は主要目的 CLOSED**（1.5MB/2秒の厳密計測と東京HTTPSは任意）。2026-10-24、B-099 で死んだローカルGateway（8788）から公開URLへの upload / サムネ / プレビューのフォールバックを実クライアントで確認。**B-099 は CLOSED**。同日夜、B-100 の全モジュール棚卸しを開始し、ガチャ二重付与・stageのMobBridge/Companionビルド漏れ・`companion-required=true` の全員キック危険、claim/playerdata、media forget/Gateway body、bags/lot atomic、soundboard/HuntModelPack/ChatSummary、plugin.yml版を修正。Paper PID 7892 / Gateway PID 9392 で再起動し、`Done`・`companionRequired=false`・エラーなしを確認。詳細は [B-100](batches/B-100-PRE-PROD-CLEANUP.md) / [棚卸し](audits/2026-10-24-module-review.md)。
- 本番は 2026-10-18 時点で止まっていた。`/trade`（B-050）、オークション（B-056 / B-057）と、2026-10-10 以降に検証で CLOSED にしたものは、まだ本番に載っていない

ユーザーの目視（2026-10-18 / 2026-10-22、検証）:

| 項目 | 結果 |
|------|------|
| 角笛の画面と音量 | OK |
| 画像を送る・見る | OK（フリーズを直したあと） |
| チャット内のサムネ | OK。B-096 で既定 200×72 GUI px に拡大（2026-10-22 ユーザー確認）。プレビューは元画像全体、ローカル送信は同一秒で完了（B-097、2026-10-22 ユーザー確認）。外部は公開 URL 経由で別 |
| 視野ポーション（設定 110 / 30） | OK（上限下限を外したあと） |
| 視野の変化 0% でもかかる | ユーザーの判断どおり（かかってよい） |
| ミルクで視野が戻る | OK |
| 金床の改名で付加が残る | OK |
| ハントの見た目 3 件（チョガス、のこぎり、ニッキルムの予告） | 未確認。本線ではない |

---

## 9. 目標と計画（この順でやる）

### 目標 1: 本番へまとめて載せる（B-092）

計画書: `docs/batches/B-092-PROD-DEPLOY.md`。そこに書いてある順番・非ゴール・完了条件が正。ここには、計画書を書いたあとで分かったことを足す。

**着手の条件:** ユーザーが、その会話で「本番へ載せてよい」と言うこと。言っていないなら、下の「本番の前にやること」だけ進めて止まる。

本番の前にやること（本番を触らない。OK 無しで進めてよいのは 1〜3・6 だけ）:

> 4・5 は本番の配布物・本番 Gateway に触れるため、**B-092 の明示 OK があるまで実行しない**。この2つは「OK 後にやる」に移したものとして扱う。

1. `7596c9e` の分（視野ポーションの説明文の変更を含む）を検証へステージする。検証で `potion-tuning` と `media-webp-gif` と `smoke` を回す
2. **画像の送り先を友達が手で書かなくて済むようにする。** B-095 で実装・実クライアント確認済み。サーバーが入室時に `fugu:media_config` で公開 URL を送り、Companion が使う。B-097 以降は loopback 接続のときだけ `media.properties` のローカル `gateway=` を優先し、失敗時は公開 URL に戻す（取得側も B-099 で実装済み）。リモートは公開 URL。握手の版は変えない。残リスクは再送が約10秒で打ち切られること（将来 request/ack）
3. 本番で手で足す設定キーの一覧を作る。検証の `plugins/*/config.yml` と本番のものを比べ、検証にだけあるキーを並べる（値は秘密でないものだけ書く）。少なくとも、株の `noise-bps: 40`、ポーションの `kinds.*` と `tuning.*` と `fov-*`、ミニオンの上限撤廃、店のエンチャント上乗せ、税の段、カジノの上限、日数モブの上限、会話まとめの材料
4. **B-092 の OK 待ち（今は触らない）:** Companion のピンを `FuguCompanion-0.1.6-S9.jar` に合わせる: `distribution/client-installer/pins.json` の `companion.filename`、`distribution/client-installer/installer-manifest.json`、`distribution/patchnotes-site/client/latest.json` の `companionFilename`。packwiz（`distribution/packwiz/`）とインストーラのビルド（`distribution/scripts/build-client-installer.ps1`）
5. **B-092 の OK 待ち（今は触らない）:** ゲートウェイの本番起動を準備する（`docs/ops/MEDIA-GATEWAY-PLAYIT.md`）: `media-gateway.secret` を 16 文字以上で作る（中身を出さない）。`start-gateway.bat` を `--production --secret-file` で起動。`plugins/FuguMediaBridge/config.yml` に `production: true`、`shared-secret-file`、`gateway-base-url: "http://practically-terrier.tun.ply.gg:58136"`。開発用のゲートウェイ（PID 8924）は止めてから本番用を起動する
6. ユーザーに、日数モブの n を決めてもらう（本番の `/difficulty status` は OK のあとでしか見られないので、そこで聞いてもよい）

OK のあと（B-092 の表の順）:

1. 本番 Target を明示して全部のスイッチでステージ。プレイヤー DB は含めない
2. 3 で作った一覧どおり、本番の設定へ新しいキーを足す
3. 同じ日に `companion-required: false`（configuration-phase hello 実装まで。true は全員キック）と `link-required: true`
4. Kimi のキーを本番の `plugins/FuguDiscordHub/kimi-api-key.txt` へコピー（中身を出さない）
5. ゲートウェイを本番用で起動し、playit を確認
6. Companion のピンとインストーラを更新
7. 本番を起動。`/difficulty status` → `/difficulty setday <n>` → `-ApplyLevelledMobsRules`
8. ユーザーに本番で、画像（B-095 の公開 URL 受信、B-096 のサムネイルサイズ、B-097 のプレビュー全体表示）、視野、角笛を 1 回ずつ見てもらう
9. 計画書を CLOSED、STATUS と ROUTE-VS-NOW を更新、進捗を投稿、コミット

### 目標 2: 書類の後片付け

1. `docs/progress/ROUTE-VS-NOW.md` が 2026-10-11 で止まっている。「残件の三層」の 3 番に、もう済んだもの（角笛、税、株、付加、作業台、ペット、絵文字）が「まだ」と書いてある。B-092 のあとの状態に直す
2. 友達向けチャンネルへの投稿が Kimi のタイムアウトで失敗した B-082、B-084、B-086 を投稿し直す（開発ログ側は投稿済み）。ユーザーに「投稿し直すか」を 1 回聞く
3. STATUS の「いまここ」から古い節（2026-10-10〜10-12 のバッチ一覧）を、下の「積み上げ」節へ寄せて短くする

### 目標 3: 小さい技術の残り（どれも計画書を書いてから）

| 件 | 中身 | ユーザーの判断 |
|----|------|----------------|
| ステージの警告 | `stage-prod-26.2.ps1` が `FuguMobBridge.jar` を作らずに古い jar を使う。スクリプトの前に `:fugu-mob-bridge:jar` を必ず作るようにする | 要らない |
| 環境依存のテスト | `fugu-core-plugin` の 2 件。ワールドのファイルが無いときは skip（`Assumptions`）にする | 要らない |
| 絵文字の未確認 | I-004。Discord 側のピン、ゲーム→Discord のカスタム絵文字 | 要らない（調べて報告） |
| ミニオンの実入金 | I-070。置いたミニオンの自動売却と実際の入金がライブ未確認。ボットで確かめるシナリオを足す | 要らない |
| 砥石・鍛冶台の付加 | I-061。B-086 で 2026-10-18 に PASS x2 済み（砥石・ネザライト化）。金床の改名だけ人の目視（ボットを切断しうる） | 不要（完了済み） |

### 目標 4: ユーザーの判断を待つもの（聞いてから計画書）

| 件 | いま | 聞くこと |
|----|------|----------|
| ハントの人数 | 本番も検証も `min-players=1`。仕様は 3 人以上（D-034） | いつ 3 に戻すか |
| 本番のハントの見た目 | 本番は巨大ゾンビ。検証は BetterModel のニッキルム・チョガス | 本番へ載せるか（素材そのものはデザイン側。載せる作業は opencode） |
| バッグの店売り | 25,000〜2,500,000 の仮の値段のまま | B-081 の新しい値段表に合わせて決め直すか |
| 職業のツリー | 仮のまま | 中身をどうするか |
| ハントの目視 3 件 | `docs/ops/VISUAL-CHECKS.md` の前半 | ユーザーが見るか |

### 目標 5: 後回し（ユーザーが「やる」と言うまで触らない）

元ルートの工程 3〜8（D-022）。身内のサーバーなので、触らない選択もある。触るならコンテンツの追加を止めて戻る。

- 人 2 名の承認（dual approval、D-019）
- 完全なメンテナンスの状態遷移（D-016）
- 検証済みのコールドバックアップ（D-010 / D-015）
- 外部コントローラーの独立した保存先（工程 3）

---

## 10. よく使う資料

| 資料 | 中身 |
|------|------|
| `docs/STATUS.md` | いま何が終わっていて、次は何か（正本） |
| `docs/batches/` | 計画書。番号順。CLOSED のものは結果の表が残っている |
| `docs/progress/ROUTE-VS-NOW.md` | 元ルートといまの位置 |
| `plans/INDEX.md` | 元の設計と要件（D-xxx、I-xxx） |
| `docs/ops/LIVE-TEST.md` | ライブテストの使い方 |
| `docs/ops/VISUAL-CHECKS.md` | ユーザーに頼む目視の一覧 |
| `docs/ops/MEDIA-GATEWAY-PLAYIT.md` | ゲートウェイの公開と本番の合言葉 |
| `docs/design/*-COPY.md` | プレイヤーに見える文の表（デザイン側の持ち物。読むのはよい） |
| `README.md`（リポジトリ根） | ビルド、モジュール、ホームのパス |
| `distribution/scripts/` | ステージ、ライブ、投稿、ピン、インストーラ |

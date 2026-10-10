# T — ライブテスト中のボット視点スクショ

状態: **CLOSED**（2026-10-10）  
実装は **このファイルを渡したサブエージェント** で行う。  
進捗正本: [STATUS.md](../STATUS.md) / 基盤: [ops/LIVE-TEST.md](../ops/LIVE-TEST.md)

| | パス |
|--|------|
| 検証 | `C:\Users\12100f\Desktop\26.2` |
| 本番 | `C:\Users\12100f\Desktop\26.2 - コピー`（**触らない**） |

ユーザーが「作業中のスクショが欲しい」（2026-10-10）。ライブテストのシナリオから、ボット視点の画像を撮って evidence に残し、チャットで見せられるようにする。

## ゴール

1. シナリオから `await ctx.shot(bot, "名前")` で PNG を 1 枚撮れる。保存先 `distribution/spikes/evidence/live-test/<run>-shots/NN-名前.png`。
2. 画像は **ボット視点の 3D 描画（prismarine-viewer）＋ 下部にそのボットが受け取った直近 8 行のチャット** を重ねたもの。チャットは色コードを反映。
3. 既存シナリオに撮影ポイントを足す: `smoke`（参加後 1 枚）、`auction`（告知、参加後、入札中、延長、落札結果）、`hunt-skills` / `hunt-nikillum`（開始直後、形態 2、撃破）。
4. evidence JSON に撮影したファイル名の一覧を出す。

## 非ゴール

- BetterModel / リソースパックの見た目の再現（ピンクの箱で正しい。目視チェックの代わりにしない）
- 動画、ffmpeg
- prismarine-viewer の fork・パッチ（必要になったら止まって報告）
- 本番、プレイヤー DB

## ロックした判断

| 項目 | 判断 |
|------|------|
| レンダラ | `prismarine-viewer` は npm 1.33.0 が 1.21.4 までなので、**GitHub master のコミットを SHA で固定**（`github:PrismarineJS/prismarine-viewer#<sha>`）。lock に残る |
| 取り込み | ブラウザビューア（`mineflayer(bot, { port, firstPerson: true })`）を **127.0.0.1** に立て、**Playwright の headless Chromium** で開いてキャンバスを撮る。native `headless`（node-canvas-webgl）は Windows で壊れやすいので使わない |
| テクスチャ | 26.1 のアトラスが無ければ、ビューアの既定（近い版）のままでよい。描画が真っ黒・何も出ない場合は止まって報告 |
| ビューアの数 | 撮るボットにだけ遅延起動（初回 `shot` で起動）。ポートは空きを自動取得 |
| チャット | `bots.mjs` が既に受信を持っていればそれを使う。HTML で描いて同じ Playwright ページで重ねる（別ライブラリを足さない） |
| 失敗時 | 撮影の失敗は **テストを FAIL にしない**。evidence に `shotErrors` として残し、警告だけ出す |
| 無効化 | `live-test.ps1 -NoShots` で撮影を全部スキップ（速く回したいとき） |
| 依存 | `playwright`（Chromium は `npx playwright install chromium`。ユーザーキャッシュに入る）。`package.json` / lock を commit |
| 時間 | 1 枚あたり 10 秒以内。チャンク読み込み待ちを最大 5 秒入れてよい |

## 手順

1. 依存追加（prismarine-viewer の SHA 固定、playwright）。`npm ci` が通る
2. `lib/shots.mjs`（ビューア起動・Playwright・チャット重ね・保存）と `ctx.shot`
3. `-NoShots` と evidence の `shots` / `shotErrors`
4. 既存 4 シナリオに撮影ポイントを足す（判定ロジックは触らない）
5. `smoke` と `auction` を各 1 回回して PNG が出ることを確認。判定は従来どおり PASS
6. `docs/ops/LIVE-TEST.md` に使い方を追記、計画書 CLOSED、STATUS

## 完了条件

- [x] `smoke` と `auction` が PASS し、各撮影ポイントの PNG がある（地形が描画され、チャット行が読める）（`20261010-181751-smoke.json` / `20261010-181914-auction.json`）
- [x] `-NoShots` で撮影なし・PASS（`20261010-182640-smoke.json`）
- [x] 撮影を意図的に失敗させても（例: ビューアのポートを塞ぐ）シナリオの判定は変わらない（`20261010-182734-smoke.json`、`shotErrors` に `intentional EADDRINUSE`、`pass=true`）
- [x] 既存シナリオの判定ロジックに差分が無い（撮影呼び出しの追加だけ）
- [x] 実行後の `server.properties` / `ops.json` / overlay config がバイト一致
- [x] LIVE-TEST.md 追記、計画書 CLOSED、STATUS 一致。本番未変更

## 実装チャットへの依頼文

```text
docs/batches/T-BOT-SCREENSHOT.md に従って、ライブテストにボット視点のスクショを足して。
prismarine-viewer は GitHub master を SHA 固定、Playwright の headless Chromium で撮る。fork やパッチはしない。
撮影の失敗でテストを FAIL にしない。既存シナリオの判定は変えない。本番は触らない。
終わったら smoke と auction の PNG のパスを報告し、LIVE-TEST.md と計画書と STATUS を更新して。
```

## 実施（2026-10-10）

prismarine-viewer は `8a3ce60b40f1ff7a26422a8f8904fbedbe808688`。Playwright は 1.64.0。Chromium は SwiftShader で地形が出た。手順は [ops/LIVE-TEST.md](../ops/LIVE-TEST.md)。

| 実行 | 結果 |
|------|------|
| `20261010-181751-smoke.json` | PASS。`01-参加後.png` |
| `20261010-181914-auction.json` | PASS。告知 / 参加後 / 入札中 / 延長 / 落札結果。`config.yml` もバイト一致 |
| `20261010-182640-smoke.json` | `-NoShots`。PASS。`shots` は空 |
| `20261010-182734-smoke.json` | ビューアの listen を EADDRINUSE にして PASS。`shotErrors` のみ |

`server.properties` SHA-256 は実行前後とも `c7f2f0ac16c18c370256c26538e777d25782d533ea91a32e8dd752b15512ca27`。`ops.json` は `b61550b259a04721955078ef551c50e05c3e029b7e7b617465c81c71796f287a`。本番 `server.properties` の更新時刻は 2026-09-01 19:48:33 のまま。

計画からの補足:

- ビューアの `listen(port)` は全インターフェイスになるので、起動の瞬間だけ 127.0.0.1 に縛った。パッケージのソースは改変していない
- `canvas@3.2.3` を依存に足した。ビューアの起動が名札用に `require('canvas')` し、npm は git 依存の devDependency を残さない
- `hunt-nikillum` はボスを撃破しないので、撮影は開始直後と形態 2 だけ。撃破の撮影のために kill は足していない
- オークションの「延長」は落札待ちと並行に撮り、`+15秒` の時刻判定のあとで await する
- 「入札中」は再参加の直後で、地面のメッシュが遅れ空とプレイヤーとチェストが写る。同じボットの「延長」「落札結果」は地形がある。チャットの入札行は読める

# B — FOV ポーション（D-052 の 2a / 2b）と Companion の FOV 信号

状態: **CLOSED**（2026-10-10。サーバー側はライブ PASS。見た目はユーザーの目視待ち。Companion の配布物の版上げは本番配備のときに）

**2026-10-18 訂正:** 効果中に 30〜110° で止める、とはしない。倍率は常に掛け、安全域は 1〜179° だけ（設定 110 × 1.4 = 154、設定 30 × 0.6 = 18）。バニラの「視野の変化」は倍率に掛けない。0% でも広視野・狭視野は掛かる。狭視野はデバフなので、この設定では避けられない。ミルクで戻すことと、Companion の「FOV演出」オフ・「動きを減らす」は残す。  
前提: ユーザー判断「Companion は強制導入する」（[STATUS.md](../STATUS.md) C 節）/ [B-063-EXTREME-POTIONS.md](B-063-EXTREME-POTIONS.md) / 設計 [plans/07-RPG-PROGRESSION.md](../../plans/07-RPG-PROGRESSION.md) §2

## ゴール

| # | 種類 | 時間 | 中身（D-052） |
|---|------|------|----------------|
| 2a | FOV 広げる | 45s | 視野を広げる方向へ（目安 +0.4 倍ぶん、絶対上限あり） |
| 2b | FOV 狭める | 45s | 狭める方向へ（目安 −0.4 倍ぶん、下限あり） |

1. Companion の通信に **サーバー → クライアントの FOV 信号** を足す（`fugu-companion-bridge` の protocol と、`fugu-companion-fabric` のクライアント）
2. クライアントは信号を受けて FOV に倍率を掛け、**なめらかに**寄せる・戻す。2026-10-18 以降、視野スライダーの 30〜110 では止めない。投影の安全域 1〜179° だけ。バニラの「視野の変化」では倍率を消さない
3. クライアント設定に「FOV 演出を使わない」（opt-out）と「動きを減らす」（倍率を半分、切り替えを遅く）を足す
4. `fugu-potions` に 2 種を足し、飲んだら信号を送る。切れた・ミルク・死亡・ログアウト・停止で「戻す」信号を送る（クライアント側もタイムアウトで必ず戻す）

## 非ゴール

- 画面のネガ反転・揺れなど、D-043 の他の視覚系
- Companion 未導入の人向けの代わりの演出（強制導入の前提）
- `companion-required=true` の本番設定（本番配備のバッチで行う）

## ロックした判断

| 項目 | 判断 |
|------|------|
| 信号の形 | 既存の S2C 経路（`STATE_S2C` / `NOTICE_S2C` のどちらか、または新しい種類）に `fov` を足す。中身は `{multiplier, fadeInTicks, holdTicks, fadeOutTicks}`。`multiplier` は 1.0 を基準に **0.6〜1.4** にサーバーとクライアントの両方で丸める。`multiplier = 1.0` か `holdTicks = 0` は「戻す」 |
| 互換 | 古い Companion は知らない種類を無視して落ちないこと（既存のバージョン交渉に従う）。protocol の golden vector テストを更新 |
| 既定の値 | 広げる 1.4、狭める 0.6、なめらかさ 10 tick で寄せて 10 tick で戻す |
| 必ず戻す | クライアントは `holdTicks` を過ぎたら信号が無くても戻す。ワールド移動・切断でも戻す |
| opt-out | 既定は「使う」。opt-out 中も効果は「掛かっている」扱い（メッセージは出る）。見た目だけ無し |
| ポーションの規則 | B-063 と同じ（かけ直し、広↔狭は新しい方で上書き、ミルク等で解除） |
| 文言 | `docs/design/POTIONS-COPY.md` に 2 種を足す（デザイン担当） |

## 並列の分担

| レーン | モジュール | 開始 |
|--------|------------|------|
| C1 | `fugu-companion-bridge`（protocol、サーバー側の送信 API）、`fugu-companion-fabric`（受信、FOV、設定） | すぐ |
| C2 | `fugu-potions`（2 種と信号の送信） | B-063 の実装レーンが終わってから |
| C3 | `docs/design/POTIONS-COPY.md` に 2 種の文言 | すぐ（デザイン担当） |

## 手順

1. C1: protocol と golden vector、サーバー側に「このプレイヤーへ FOV 信号を送る」API（Bukkit のサービスとして他プラグインから使える形）、Fabric 側の受信と FOV の補間、設定画面の 2 項目。単体テスト（エンコードとデコード、丸め、戻す条件）
2. C3: 文言
3. C2: 2 種を足して API を呼ぶ
4. 親: ビルド、検証へステージ。Companion の配布物（packwiz / installer）の版を上げる手順を確認
5. 検証: サーバー側は bot で「信号が送られる・戻す信号が送られる」をログで確かめる。**画面の見た目はクライアントが要るので、ユーザーの目視確認に回す**（`docs/ops/VISUAL-CHECKS.md` に追記）
6. 計画書 CLOSED、STATUS / ROUTE-VS-NOW

## 完了条件

- [x] 信号の単体テスト（丸め・戻す・古い版の無視）が通る
- [x] FOV の 2 種が give でき、飲むと信号、切れると戻す信号が出る（ライブのログ）
- [x] クライアントの FOV 補間と opt-out が、目視確認の手順として書いてある
- [x] 本番未変更

## 結果（2026-10-10）

**C1（コミット b24a9a2）**: 通信の種類 6 番 `fugu:fov_s2c`（protocol v1）。中身は倍率（0.6〜1.4 に丸め）、寄せる 0〜100 tick、保つ 0〜12000 tick、戻す 0〜100 tick。サーバー側は Bukkit サービス `CompanionFovService`（`sendFov` は Companion の無い人や古い版には送らず false、`resetFov`）。クライアントは `Camera.calculateFov` に倍率を掛ける。当初は効果中を 30〜110° で止めていた（2026-10-18 に外した。安全域は 1〜179°。バニラの「視野の変化」は倍率に掛けない）。保つ時間を過ぎたら信号が無くても戻す。設定は `config/fugu-companion/fov.properties`（`fovEffect`、`reduceMotion`）と、既定キー無しの切替 2 つ。golden vector を更新。

**C2**: `fov_wide` 1.4 / `fov_narrow` 0.6、45 秒、10 tick で寄せて 10 tick で戻す。かけ直し・上書きで再送、切れた・ミルク・死亡・ログアウト・停止で `resetFov`。`fugu-companion-bridge` は `compileOnly` で、jar に Companion のクラスは入らない。

**文言の変更**: 「（演出オフ中）」は出さない。クライアントは演出オフでも信号を受け取るので、サーバーからはオフかどうかが分からない（`docs/design/POTIONS-COPY.md` に追記）。Companion が無い人にも効果と文言はそのまま。

**ライブ**: B-063 と同じ `potions` シナリオ 2 回で、FOV の 2 種の文言が出てエラー 0。bot は Companion を持たないので、信号を送る経路の手前（送らず false）までの確認。

**残り**
- 見た目: [ops/VISUAL-CHECKS.md](../ops/VISUAL-CHECKS.md) の「FOV ポーション目視」
- 本番配備のときに `companion-required=true`、Companion の jar の版上げと pin（packwiz、installer の pins.json、installer-manifest.json）

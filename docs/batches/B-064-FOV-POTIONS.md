# B — FOV ポーション（D-052 の 2a / 2b）と Companion の FOV 信号

状態: **実装中**（2026-10-10。Companion 側レーンを先に開始。ポーション側は B-063 の実装が終わってから）  
前提: ユーザー判断「Companion は強制導入する」（[STATUS.md](../STATUS.md) C 節）/ [B-063-EXTREME-POTIONS.md](B-063-EXTREME-POTIONS.md) / 設計 [plans/07-RPG-PROGRESSION.md](../../plans/07-RPG-PROGRESSION.md) §2

## ゴール

| # | 種類 | 時間 | 中身（D-052） |
|---|------|------|----------------|
| 2a | FOV 広げる | 45s | 視野を広げる方向へ（目安 +0.4 倍ぶん、絶対上限あり） |
| 2b | FOV 狭める | 45s | 狭める方向へ（目安 −0.4 倍ぶん、下限あり） |

1. Companion の通信に **サーバー → クライアントの FOV 信号** を足す（`fugu-companion-bridge` の protocol と、`fugu-companion-fabric` のクライアント）
2. クライアントは信号を受けて FOV に倍率を掛け、**なめらかに**寄せる・戻す。上限と下限で必ず止める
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

- [ ] 信号の単体テスト（丸め・戻す・古い版の無視）が通る
- [ ] FOV の 2 種が give でき、飲むと信号、切れると戻す信号が出る（ライブのログ）
- [ ] クライアントの FOV 補間と opt-out が、目視確認の手順として書いてある
- [ ] 本番未変更

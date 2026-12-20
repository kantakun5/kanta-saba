# S5-4 — AxMinions 基本縦スライス（LIVE）

親: [S5-JOBS-AXMINIONS.md](../progress/S5-JOBS-AXMINIONS.md)  
方針: **配置・作業・linked chest**。seller は引き続き禁止。アップグレードは Fugu パネル（`/menu` ミニオン管理）経由で Core 台帳から徴収する設計（B-302。設定適用・有効化は検証と個別承認が前提で、既定は OFF）。

> B-302 更新（2026-12-20）: 配置権限は `place-permissions: false`（一般プレイヤーが配置可、同時配置上限の既定5は維持）へ移行する設定マイグレーションを用意した。`messages.yml` は日本語訳シード、`hooks.economy: custom` と `gui.items.upgrade` 除去（補助）も同マイグレーションに含む。詳細は下記「設定マイグレーション」と [MINION-OPERATIONS.md](MINION-OPERATIONS.md)。

## 前提

- `seller.yml` が無いこと（あるのは `seller.yml.disabled-mvp` だけ）
- `FuguJobsBridge` 有効、`FuguSpikeJobs` なし
- 友達テスト可（OP 渡し想定）→ [S5-FRIEND-SMOKE.md](S5-FRIEND-SMOKE.md)

## LIVE マトリクス（必須）

| ID | 手順 | 期待 |
|----|------|------|
| A1 | `/axminions give <player> lumber 1 1` → 設置 → 斧を渡す | 木が切れる／アイテムが増える |
| A2 | ミニオン作業中に **自分は何もしない** → `/fugujobs` | **新しい OK が増えない**（Jobs 非二重） |
| A3 | 自分が Woodcutter で木を切る → `/fugujobs` + `/fugu balance` | OK が増え、残高が増える |
| A4 | `/axminions give … seller` または seller 頭を設置 | **拒否**（`Fugu MVP: seller minion is disabled`） |

## seller 無効化の注意

AxMinions は起動時に jar から `seller.yml` を**再生成**する。ファイルを消す／リネームするだけでは足りない。

S5-4 のハードゲート:
- `FuguJobsBridge` の `AxSellerDenyListener`（give / place を cancel）
- seller は入手導線（マイルストーン受取の7種選択）にも含めない

なお `place-permissions` は B-302 で `false` に移行するため、seller の補助ゲートとしては使わない（旧 `true` 前提の記述は廃止）。一般プレイヤーの配置は開放されるが、seller アイテム自体は配布・受取導線に入らない。

既に置いた seller は **壊して回収**すること。

任意: miner / farmer も A1 相当だけ。

## お金の整理（混乱防止）

| いま | B-302 後の扱い |
|------|----------------|
| プレイヤー Jobs → `jobs_pay` → Core | 同じ |
| ミニオン収穫物 → **アイテムのみ**（seller ミニオンは使わない） | 同じ。自動売却は `FuguMinionBridge` が5分ごとに台帳（`minion_sell`）へ入金する |
| upgrade の Money 表示 | seller を除く7種 × Lv2〜10 の `requirements.money` を 0 → 1,000 / 3,000 / 10,000 / 20,000 / 50,000 / 150,000 / 500,000 / 1,000,000 / 5,000,000（各ミニオン計6,734,000）へ明示設定し、強化は `/menu` パネルから Core 台帳で徴収する（設定適用・有効化は別承認。既定 OFF の間は課金しない） |

## 設定マイグレーション（B-302）

- 全上書きはしない。`distribution/scripts/stage-prod-26.2.ps1` は AxMinions 設定を全面コピーせず、**不在のファイルだけをシード**してから `distribution/scripts/apply-axminions-minion-config.ps1` を呼ぶ。
- 適用ケースは `distribution/configs/axminions/migrations/B-302.v1.json` に固定する（money 63キー、`place-permissions: false`、`hooks.economy: custom`、`gui.items.upgrade` 除去、日本語 `messages.yml` シード。各ケースの期待旧値・新値・原文SHAを明記）。
- 各ケースは「旧値→適用 / 新値→no-op / 想定外→無変更で中止」の3状態のみ。適用前に原本（元不在も含む）を `<serverRoot>\fugu-backups\axminions-migration\generation-<n>\` へ保存し、`-Restore -Generation <n>` で現状SHAが適用時と一致するときだけ原本へ戻せる。サーバー稼働中は `-Force` 無しで適用を拒否する。
- `gui.items.upgrade` 除去は補助（AxMinions の自動更新で復活し得る）。ネイティブ強化の停止は Fugu 側の fail-closed Economy と money>0 で担保し、隔離検証で証明するまで A 機能は開放しない。

## 証拠に残すもの

- A1〜A4 の結果（スクショ or チャット）
- `plugins/AxMinions/minions/` に `seller.yml` が無いこと
- 証拠 JSON: `distribution/spikes/evidence/s5-jobs-axminions/s5-4-*.json`

# B-163 商人 AI 個性ディープ化＆マルチターン記憶 ＋ ゲーム内「稼ぎ方ガイド」

- **作成日**: 2026-12-06
- **状態**: **CLOSED (PASS — 2026-12-06)**
- **検証レポート**: `docs/audits/2026-12-06-B-163-verification.md`
- **対象モジュール**: `fugu-villager-bridge`, `fugu-command-hub`
- **ブランチ / 隔離 worktree**: `feat/b163-trader-persona-and-earning-guide`
- **関連バッチ**: `B-145`, `B-147`, `B-151`（ショップ UI V2・全 9 商人 3D・Sarashina AI 交渉）

---

## 1. 目的と背景

1. **商人 AI の個性を深く作り込む（`fugu-villager-bridge`）**
   - 現行の `TraderPersonality` は各商人 1 行の性格メモと共通の反応ルールのみ、`TraderAiClient` も単発 1 発言送信のみで 2 ターン目以降が前の会話内容を記憶できていない。
   - 全 9 名（ポッケ・ザン・リラ・ガルド・ベルカ・マロン・ドルガ・セラ・トビ）に、生い立ち・一人称/二人称・口癖・交渉のツボ＆地雷・**他商人同士の関係性/噂話**・なじみ度ティア別態度・few-shot 発話見本・**キャラ別交渉プロファイル**を整備する。
   - 当日会話ログ（直近 6 発話）と代表取扱商品を安全なロール分離＆`<player_utterance>` 保護付きで Sarashina API へ渡し、会話の文脈が通じる掛け合いを実現する。
   - 設置済み `sarashina-api-key.txt`（秘密本体は非閲覧・非出力）で全 9 名の実疎通テストを実施し、口調・JSON 安定性・プロンプトインジェクション耐性を確認する。
2. **ゲーム内「稼ぎ方ガイド」を実装する（`fugu-command-hub`）**
   - `/kasegi`（エイリアス `/guide`, `/earn`, `/moneyguide`）と `/menu` 最上段スロット 6 に、序盤・中盤・上級/一攫千金・毎日 02:00 ルーティン・コインの使い道の 5 タブ構成 GUI を実装し、各カードからワンクリックで対象コマンドを開けるようにする。
   - 現行サーバーの実数値（Jobs 累進税、9 商人買取＆納品、ミニオン自動売却、レイド闇市査定 1 万〜8 万、株/為替の日次配当、カジノ仕事連動上限等）と完全整合させる。

## 2. スコープ外（厳守）

- **サイト（`Platform` / `knt5.com` / かんたラボ / `/fugu`）は本バッチでは一切変更しない**（ユーザー明示指示により保留）。
- カジノ本体改修（ドーパミン特化リデザイン）は次バッチ `B-164` / `B-165` へ分離する。
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、プレイヤー DB、秘密ファイル内容には非接触。
- ショップ画面の 3D ドラッグ回転や交渉上限 `-10%` のネタバレ記載は入れない。
- 並列進行中 `ses-b158` との衝突を避けるため、`fugu-villager-bridge` は AI 交渉ファイル（`TraderPersonality`, `TraderAiClient`, `TraderHaggleService`）のみ変更し、エンチャント/売却関連ファイルには非接触。

## 3. 受け入れ条件

1. 全 9 商人に構造化キャラシート（背景・口癖・関係性・ティア別態度・few-shot 見本・キャラ別交渉プロファイル）が実装され、既存 7 引数 API と下位互換を維持する。
2. `TraderAiClient` が当日会話履歴を安全にマルチターン `messages` として送信し、Sarashina 互換制約（`max_completion_tokens`、禁止フィールド非送信、非思考モデル `reasoning_effort` 非送信、プロンプトインジェクション無害化、エラー時キャラ別フォールバック）を 100% 維持する。
3. `fugu-command-hub` に `/kasegi` 5 タブ GUI と `/menu` スロット 6 導線が追加され、全タブ・全カードのクリック遷移・バニラ互換・`HubCatalogTest` / 新規 `EarningGuideCatalogTest` が PASS する。
4. Gradle クリーンビルド＆単体テスト全 PASS、独立パトロール PASS、全 9 商人ライブ Sarashina 疎通テスト PASS、`slot-2` 実サーバー確認 PASS。

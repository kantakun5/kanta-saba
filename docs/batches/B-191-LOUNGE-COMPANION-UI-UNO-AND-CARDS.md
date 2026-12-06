# B-191: Fugu Lounge 2.0 — 専用 Companion UI ＆ 設置型 3D カードテーブル（UNO・大富豪・ババ抜き・7並べ・スピード）＆ 専用 3D ポーカーテーブル（テキサスホールデム）

- **作成日**: 2026-12-06
- **状態**: CLOSED（検証完了・全ゲート PASS）
- **作業ブランチ / worktree**: `feat/b191-lounge-cards-poker-ui`（`C:\fugu-wt\wt-b191-lounge-cards-poker-ui`）
- **レーン ID**: `ses-b191-lounge-cards-poker-ui`（担当モジュール: `fugu-lounge` 単独 ＋ `fugu-companion-client` 新設パッケージ `lounge` ＋ `fugu-companion-fabric` 新設パッケージ `lounge`＆`FuguCompanionClient` 1 行登録のみ）
- **指揮体制**:
  - 指揮官: Gemini 4 Neon（設計・契約固定・並列指揮・最終受入）
  - 爆速実装係: Gemini 4 Hydrogen (agy)（並列サブエージェント実装）
  - 独立パトロール＆Visual QA: Gemini 4 Neon (agy)

---

## 1. ユーザー確定仕様（2026-12-06 質問ツール確定）

| 項目 | 確定仕様 |
|---|---|
| **専用 Companion GUI** | ビリヤード・ダーツ・カードテーブル・ポーカーテーブルすべてに **専用石造り＆マホガニー＋ラシャ Companion UI** を新設（非ネオン・1.0x 日本語・`MINECRAFT-UI-DESIGN-SYSTEM.md` v2 準拠）。非 Mod／`/lounge classic` ではチェスト／チャット代替 UI を維持（`companion-required: false`）。 |
| **設置型 3D カードテーブル** | 2×2 八角マホガニー＆3 色ラシャ（緑・紺・ワイン）テーブル（**8,000 コイン・上限 3 台・100% SINK**）。卓上 3D 山札＆捨て札＆頭上ランプ対応。 |
| **専用 3D ポーカーテーブル** | 3×2 楕円ラグジュアリーポーカーテーブル（West+East 無隙間接合・革製アームレスト＋6 真鍮カップホルダー・ベッティングライン・3 色ラシャ・卓上 3D コミュニティカード＆色別クレイチップポット＆ディーラーボタン `D`・頭上 3 連ランプ／**20,000 コイン・上限 2 台・100% SINK**）。 |
| **UNO（2〜6 人＋AI Bot）** | 公式フルセット＋卓ごと ON/OFF 可能な人気ハウスルール（`ドロー2/4 重ね`・`7 指定交換 / 0 全員回転`・`ジャンプイン`）＋ `UNO!` 宣言ボタン＆忘れ指摘（+2 ペナルティ）＋ 4 色ワイルドホイール＋スマート AI Bot 補充。 |
| **トランプ 5 種（2〜6 人＋AI Bot）** | ①**大富豪**（革命・8 切り・縛り・階段・スペ 3 返し・反則上がり・ジョーカー 2 枚・階級表示）②**ババ抜き**（隣の相手の手札扇から選んで引く・ペア自動捨て・シャッフル）③**7 並べ**（4 スート 13 枠ボード・パス上限 3 回・ドボン）④**スピード**（1v1／vs AI 3 段階・リアルタイム 2 山＋「せーの！」）⑤**テキサスホールデム（専用ポーカーテーブル）**（ブラインド・プリフロップ〜リバー・フォールド/チェック/コール/レイズ/オールイン・サイドポット・7 枚厳密役判定・次ハンド連続進行）。 |
| **コイン賭け＆経済不変条件** | 家具購入 = 100% SINK。対戦賭け（`0 / 100 / 500 / 1,000 / 5,000` コイン、ポーカーはバイイン対応）= **人間同士のみ**純 P2P ゼロサムエスクロー（`holdFunds`/`captureHold`/`releaseHold`・`SOURCE` 発行 0・AI Bot 混在卓は 0 コイン無料限定・切断 30s 猶予・停止時全返金）。 |

---

## 2. 共有契約（厳守）

### 2.1 新規 3D モデル ID（`fugu_lounge` / MC 26.2 `pack_format 88`）
- カードテーブル: `card_table_{green,navy,wine}`, `card_deck_uno`, `card_deck_trump`, `card_discard_uno_{red,blue,green,yellow,wild}`, `card_discard_trump`, `card_table_item`
- 専用ポーカーテーブル: `poker_table_{west,east}_{green,navy,wine}`, `poker_chip_pot_{low,mid,high}`, `poker_community_cards`, `poker_dealer_button`, `poker_table_item`
- 既存 B-182 の 32 モデル・29 テクスチャは完全保持。全要素 `[-16, 32]` 厳守・Z-fighting 0・forward-slash ZIP。

### 2.2 カードコード体系
- トランプ: `[S|H|D|C][A|2..9|T|J|Q|K]`（例: `SA`, `H8`, `DT`, `CK`）、ジョーカー `JR` / `JB`
- UNO: `U:[R|B|G|Y|W][0..9|SK|RV|D2|WD|W4]`（例: `U:R7`, `U:YD2`, `U:WW4`）
- 裏面: `BACK`（他人の非公開手札は絶対に送信しない — パケット改ざんチート完全封鎖）

### 2.3 双方向通信プロトコル（`fugu:lounge_s2c` `FLG1` v1 / `fugu:lounge_c2s` `FLA1` v1）
- マジック: S2C `0x464C4731` (`FLG1`), C2S `0x464C4131` (`FLA1`), version `1`, 上限 `262,144` bytes。
- `fugu-companion-client`（`LoungeProtocolCodec`）と `fugu-lounge`（`LoungeWireCodec`）がバイト単位 1:1 互換。

---

## 3. レーン分割

- **Wave 1（並列 3 班）**:
  - `Lane 1A`: 3D カードテーブル＆専用ポーカーテーブルモデル生成＋`FuguLounge3D.zip` 更新＋プレビュー PNG → Art Director Visual QA ゲート #1
  - `Lane 1B`: 純 Java 6 ゲームエンジン（UNO / 大富豪 / ババ抜き / 7 並べ / スピード / テキサスホールデム）＋AI Bot＋網羅 JUnit 5
  - `Lane 1C`: `fugu-companion-client` プロトコル・ステート・レイアウト数学・60fps カード演出エンジン＋JUnit 5
- **Wave 2（並列 3 班）**:
  - `Lane 2A`: `fugu-lounge` 家具 2 種追加・マルチ P2P ゼロサムエスクロー・3D テーブル描画・`CardGameManager`・バニラ代替 UI
  - `Lane 2B`: `fugu-lounge` `LoungeCompanionBridge`（`FLG1`/`FLA1`）・コマンド/保護/GUI 統合
  - `Lane 2C`: `fugu-companion-fabric` `LoungeNetworking`・`LoungeCardRenderer`・`FuguLoungeScreen`・`FuguCardTableScreen`（専用ポーカーテーブル UI 含む）
- **Wave 3（検証・パトロール・実機撮影・カンタラボ反映）**:
  - 3 モジュール単体テスト全 PASS（`BOT_HITS=0` / `JIJ_BOT_HITS=0`）＋ローカル mods 配置
  - 独立クロスパトロール（Gemini 4 Neon）PASS
  - 2-Bot ライブテスト 2 連続 PASS＋B-182 回帰 PASS
  - 実クライアント OpenGL 撮影＆独立マルチモーダル Visual QA PASS
  - `main` 統合・検証スロット配備・カンタラボ（`mc-live-hub`）反映＆ライブ確認

---

## 4. 完了条件（Definition of Done）

- [x] Art Director 3D テーブルプレビュー Visual QA PASS（P0: 0 / P1: 0 / P2: 0 — Gate #1 R2 `bcall_01a24a75-cc14-7065-8dc2-4ae61c88efc4`、`FuguLounge3D.zip` 150 エントリ・1,015,460 B・SHA-1 `61ab5c3ac32aa9f766f9b0a58182f20ae2583425`）
- [x] `fugu-lounge` / `fugu-companion-client` / `fugu-companion-fabric` 単体テスト全 PASS＆`BOT_HITS=0` / `JIJ_BOT_HITS=0`（`FuguCompanion-0.1.6-S9.jar` `2,734,591 B`・`FuguLounge.jar` `534,285 B`）
- [x] 独立コードパトロール（Server + Client）PASS（P0: 0 / P1: 0 / P2: 0 — Client R3 + Server R2 合格）
- [x] 2-Bot ライブテスト 2 回連続 PASS（`b191-lounge-cards-poker` 最終ビルド 2 連続 9/9 PASS: `20261206-192603-slot-1-p2724-b191-lounge-cards-poker.json`・`20261206-192906-slot-1-p9344-b191-lounge-cards-poker.json` + 初回 `slot-2` 9/9 PASS + B-182 回帰 `20261206-192020-slot-1-p22312-b182-lounge-billiards-darts.json` 6/6 PASS、全件 `fuguVia=0`）
- [x] 実クライアント OpenGL スクショ撮影＆独立 Visual QA PASS（`lounge-cards-ui` 13/13 ステップ・8/8 枚・`fuguErrors=0`、証跡: `docs/audits/2026-12-06-B-191-evidence-shots/real-client/`、Gate #2A R2 `bcall_01a24ae3-db0a-7480-9baa-1122f5a00bc4`・Gate #2B R2 `bcall_01a24ae4-889d-7a3d-91d6-2699edd9ad14` ともに `P0=0 / P1=0 / P2=0` PASS）
- [x] `main` 統合・`STATUS.md`/`NEXT-CONTEXT.md` 更新・ローカル mods＆検証スロット反映・カンタラボ反映＆ライブ HTTP 200 確認

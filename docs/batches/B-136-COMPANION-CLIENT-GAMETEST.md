# B-136: 実 Fabric 26.2＋FuguCompanion クライアント自動 UI テスト＆実機スクショ撮影基盤

- 作成日: 2026-12-03
- **状態**: `CLOSED`（2026-12-03 実 Minecraft 26.2＋Fabric＋`FuguCompanion` 自動起動＆実 UI スクショ 7 枚撮影・ピクセル差分検証 PASS・Gemini 4 Neon agy 独立パトロール Round 2 GO）
- パトロール: [B-136-PATROL.md](../audits/B-136-PATROL.md)（Round 1〜2 → **GO / P0=0 / P1=0 / P2=0**）
- 検証台帳: [B-136-VERIFICATION.md](../audits/B-136-VERIFICATION.md)（スクショ 7 枚: `docs/audits/b136-shots/`）
- 編成:
  - 指揮官: Gemini 4 Neon（設計・計画・実行統括・最終受入）
  - 爆速実装係: Gemini 4 Hydrogen（agy）サブエージェント（Gradle 設定・Client GameTest 実装）
  - 独立パトロール: Gemini 4 Neon（agy）サブエージェント（差分・本番 JAR 非混入・スクショ整合性の独立監査、`docs/audits/B-136-PATROL.md`）
- 対象: `fugu-companion-fabric/build.gradle.kts`, `fugu-companion-fabric/src/gametest/**`（隔離ソースセット）

---

## 1. ゴール / 非ゴール

### ゴール
1. **実 Minecraft 26.2 + Fabric + `FuguCompanion` 自動起動＆実 UI スクショ撮影**:
   - Fabric API 公式の `fabric-client-gametest-api-v1`（`6.0.0+515ac5339e`）＋Fabric Loom `fabricApi.configureTests` を `fugu-companion-fabric` に導入し、ボット名 `fugubot1` の隔離ランタイム（`%APPDATA%\.minecraft` 未接触・リポジトリ内無汚染）で本物の Minecraft 26.2 クライアントを自動起動できるようにする。
2. **`HubMenuScreen` 実 UI 検証＆実画面スクショ 7 枚自動撮影**:
   - 実ワールド進入後、`HubWireCodec` と 100% 同一スキーマの `HELLO_ACK` / `OPEN_MENU`（9 カテゴリ・52 エントリ・未受取郵便 3 件）を実 `HubClientMod` へ投入し、本物の `HubMenuScreen` 上で以下を自動検証・PNG 撮影する:
     1. `01-companion-hub-home-unread.png`: ホーム画面（未受取 3 件、`mailbox_pending.png` 差分テクスチャ表示）
     2. `02-companion-hub-rewards-unread.png`: `rewards` タブ（`husbandry` 進捗背景・郵便 2 カード未受取差分テクスチャ）
     3. `03-companion-hub-rewards-claimed.png`: `STATE_UPDATE`（`mailboxPending=0`, 残高更新）後のライブ反転（`mailbox.png` 既読テクスチャへ切替）
     4. `04-companion-hub-combat-nether.png`: `combat` タブ（`nether` 進捗背景）
     5. `05-companion-hub-casino-end.png`: `casino` タブ（`end` 進捗背景）
     6. `06-companion-hub-search-hiragana.png`: ひらがな検索（`ゆうびん`）絞り込み結果（加えて全角空白 `\u3000` 非クラッシュ・0 件検索時選択クリアを実クライアント上で自動検証）
     7. `07-companion-hub-small-window.png`: 低解像度 `640×360` ウィンドウでの崩れなし描画
   - `02`（未受取）と `03`（既読）の実 PNG ピクセル差分が存在すること（実画面上で差分テクスチャが切替描画された物理確認）を自動検証する。
3. **本番成果物へのゼロ混入**:
   - `FuguCompanion-0.1.7-S9.jar` に `gametest` クラスや `fugu-companion-test` リソースが一切混入しないこと、および通常の `:fugu-companion-fabric:test` が従来どおり高速に全通過することを保証する。

### 非ゴール
- 既存 Mineflayer ボット（`distribution/live-test/`）への Fabric MOD 導入（技術的に不可）。
- 本番サーバー `C:\Users\12100f\Desktop\26.2 - コピー` やユーザーの `%APPDATA%\.minecraft` の変更。
- UAC 昇格を伴うドライバ・システム導入。

---

## 2. 手順

1. 本計画書を作成し、爆速実装係（Gemini 4 Hydrogen agy）へ `fugu-companion-fabric` の `fabricApi.configureTests` と `src/gametest/` 実装を割り当てる。
2. 指揮官が `:fugu-companion-fabric:runClientGameTest` を実行し、本物の Minecraft 26.2 クライアント起動＆7 枚の PNG 実画面スクショ撮影を検証する。
3. 指揮官が `:fugu-companion-fabric:test :fugu-companion-fabric:jar --rerun-tasks --no-daemon` を実行し、既存 90 テスト PASS・本番 JAR への `gametest` 非混入を確認する。
4. 独立パトロール（Gemini 4 Neon agy）が全差分・JAR 内容・撮影済み PNG 実画面（サイズ・解像度・未受取/既読ピクセル差分）を独立監査し、`docs/audits/B-136-PATROL.md` で **GO** を取得する。
5. 撮影済みスクショを `docs/audits/b136-shots/` へ保存し、`docs/audits/B-136-VERIFICATION.md`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` を更新する。

---

## 3. 完了条件

- [x] `:fugu-companion-fabric:runClientGameTest` が EXIT=0 で完走（28s）し、実 Minecraft 26.2 画面 PNG 7 枚が `docs/audits/b136-shots/` に保存される。
- [x] `02`（未受取 `mailbox_pending.png`）と `03`（既読 `mailbox.png`）の UI パネル枠内ピクセル差分（6,335 px・赤バッジ `681→0`・未受取枠 `472→0`・赤ドット `48→0`・全 7 枚欠損マゼンタ `0 px`）および全角空白検索非クラッシュ・0 件検索選択クリアが実クライアント描画フレーム上で自動通過する。
- [x] `:fugu-companion-fabric:test` 全通過（22 スイート / 90 テスト）・`FuguCompanion-0.1.7-S9.jar` への `gametest` クラス/リソース混入 0 件・配布同期＆PS1 148/148 PASS。
- [x] Gemini 4 Neon（agy）独立パトロール **GO（P0=0 / P1=0 / P2=0）**（Round 1〜2、`docs/audits/B-136-PATROL.md`）。
- [x] 本番・ユーザー `.minecraft`・秘密ファイル未接触、`git diff --check` EXIT=0。

# B-233: AI カスタムブロック生成スタジオ（Fugu Block Studio）— 3D 回転・部位選択 AI 編集 × 動的スクリプト × 無限カタログ基盤

> **監査反映正本（親計画）**: `C:\Users\12100f\Desktop\監査\B-233-AI-CUSTOM-BLOCK-STUDIO.md`
> **監査反映正本（Wave 1）**: `C:\Users\12100f\Desktop\監査\B-233a-BLOCKGEN-WORKER-AND-SPI.md`
> **技術設計メモ（承認記録・予算台帳）**: [B-233-BLOCK-STUDIO-ARCHITECTURE.md](../design/B-233-BLOCK-STUDIO-ARCHITECTURE.md)
> **Wave 1 実行計画書**: [B-233a-BLOCKGEN-WORKER-AND-SPI.md](B-233a-BLOCKGEN-WORKER-AND-SPI.md)

- **作成日**: 2026-12-12（最終更新: 2026-12-13 14:40 JST `B-233a` Wave 1 完了・CLOSED）
- **状態**: `Wave 1 (B-233a) CLOSED`（Wave 1 単体 270/270 PASS・PoC 分離証跡・独立パトロール R1〜R3 PASS 完了。Wave 2〜4 および実推論・実機・本番は未着手）
- **基準コミット**: `main d6310f12`（初版基準 `e6e25c13` からリベース統合）
- **実装レーン（Wave 1）**: `ses-b233a-blockgen-worker-and-spi`（ブランチ `feat/b233a-blockgen-worker-and-spi`）
- **全体対象モジュール**:
  - 新設: `fugu-blockgen-worker`（Wave 1 完了）, `fugu-blocks`（Wave 2）
  - 既存連携: `fugu-contracts`, `fugu-core-api`, `fugu-media-gateway`（Wave 1 完了）, `fugu-companion-client`, `fugu-companion-fabric`（Wave 3）, `fugu-enchant-bridge`, `fugu-minion-bridge`, `fugu-sign-shop`, `fugu-villager-bridge`, `fugu-auction`, `fugu-trade`, `fugu-command-hub`, `distribution`（Wave 4 / 後続統合）

---

## 1. 状態・位置づけ

Fugu Platform（Paper 26.2 + Fabric 26.2 `FuguCompanion` 必須環境）において、プレイヤーが欲しい `1×1×1` 立方体ブロックを自然言語プロンプトから生成し、専用 Companion 石造り v2 UI 上で 3D 回転・拡大とモード分離された矩形範囲選択で部位編集でき、さらに宣言的ギミック（`BlockScript v1`）とサバイバル互換を備えつつ**サーバー無停止・`F3+T` リソパ再読込なし・固定レジストリ枠非依存**で運用する動的基盤「**Fugu Block Studio**」のマスター作業計画書である（全リソースに有限予算を課す）。

### 既存バッチとの前後・並列関係
- **採掘・ミニオン連携（`B-233d`）**: `B-222` 欠陥マスター台帳（791–800 行）正本に基づき、効率強化一括破壊・ミニオンの是正先は **`B-224`**（`B-225` は戦闘）。`B-233d` は `B-224`・看板店/商人 **`B-226`**・Auction/Trade **`B-227`** と直列調整する。
- **Companion / Gateway 連携（`B-233a`・`B-233c`）**: `fugu-media-gateway`（`B-232`）の既存欠陥（`G4-M23-01..05`）を `B-233a` で完了扱いせず、新規クラス分離で非干渉実装する。
- **導線契約（`B-236`〜`B-239` 監査反映版準拠）**: `B-236` `gear/block_studio` の単一有効化、`B-237` `← メニュー` の `OPEN_MENU` 確定後クローズを遵守し、`B-238`/`B-239` へ無断追加しない。

---

## 2. ロックした仕様（2026-12-13 ユーザー承認記録反映）

詳細は [技術設計メモ §2](../design/B-233-BLOCK-STUDIO-ARCHITECTURE.md) を正本とする。

| カテゴリ | 項目 | 確定仕様 |
|---|---|---|
| **通貨** | 表現・単位 | `CurrencyId("fugu_coin")`、`scale = 2`（`1 C = 100 minor`） |
| **生成・登録** | ドラフト生成 | 無料、レート `6 秒/回`、保持上限 `3 件`（同時推論枠とは別）、絶対保持期限 `24 時間` |
| | カタログ本登録（初回 16 個込み・100% SINK） | `16²` = `1,500 C` (`150_000 minor`) / `32²` = `2,500 C` (`250_000 minor`) / `64²` またはギミック付き = `3,500 C` (`350_000 minor`、重複時も上限 `350_000 minor`)。初期はふぐコイン専用 |
| **量産・流通** | 登録後の量産（64 個） | `100 C` (`10_000 minor`, 100% SINK) または対応バニラ基材 `64 個` |
| | 公開カタログ販売と既存税率 | 初期は作成者専用（非公開）。公開 ON 時は作成者設定価格（既定 `200 C` = `20_000 minor`、無料 `0` 可、上限 `10_000_000_000 minor`）、**公開カタログ販売税率 `0%`（非課税）**。**既存経路（看板店 `2%`・競り `2%`・Auction House 既定 `5%`・対面 `/trade` `0%`）は一切変更しない** |
| **物理・保護** | 物理優先・非公開・削除・AxMinions | ①必須物理優先＋候補内 CIELAB $\Delta E_{76}$ 最小 `MapColor` 近似（候補なしは `UNSUPPORTED`、緩和禁止）。②非公開化は既存出品取消＋新規/二次流通停止、既所持・既設置維持。③論理削除は正本とホスト一致の既設置のみ `STONE` 置換。④AxMinions 採掘/設置は PoC-3 で副作用前制御の証拠がなければ併用無効化、誤売却防止のみ別合否で先行可 |
| **AI 橋運用** | 接続先・下流中継・Wave 1 範囲 | Worker は `http://127.0.0.1:28895/v1/chat/completions`（既定 `gemini-4-hydrogen-high`）限定・リダイレクト/URL 変更禁止。下流のローカル `agy` 互換橋へは造形プロンプトのみ中継（秘密・Bearer・個人識別子は絶対非送信）で合意。**Wave 1 はモック契約試験のみ実施（実推論は別承認待ち）** |
| **有限予算** | ワールド / VM / PNG / Worker / Gateway / GPU | 512 個/チャンク、周期 16/チャンク（最短 10 tick）、**全ワールド 64 トリガー/tick**、VM 256 ステップ・連鎖 3・32 ノード、PNG 64 KiB（超過時は自動縮小せず明示失敗＋旧版保持）、Worker 推論 2/ラスタ 8/待機 32/1 人同時 1/入力 512 KiB/60s・75s/冪等 128 件・5 分、Gateway LRU 16 MiB・`world` 1 GiB・`draft` 256 MiB・32 版・一時 64・掃除 60s/512 件・同時読取 64/1 人 8（ループバック限定）、Companion GPU 64 MiB LRU |

---

## 3. サブバッチ分割（`B-233a` 〜 `B-233d`）

| サブバッチ | 担当モジュール | 主な内容・状態 |
|---|---|---|
| **B-233a（Wave 1）** | `fugu-contracts`, `fugu-core-api`, `fugu-blockgen-worker`（新設）, `fugu-media-gateway`, `settings.gradle.kts` | Pure Java 共有契約＆ワイヤ＆物理カタログ、ゲーム側 SPI、外部 Worker、Gateway 認可分離配信（ループバック限定）、PoC-1(モック)/2/3。[詳細](B-233a-BLOCKGEN-WORKER-AND-SPI.md)（**進行中**） |
| **B-233b（Wave 2）** | `fugu-blocks`（新設）, `settings.gradle.kts`, `distribution` | SQLite WAL 正本＋PDC ミラー、物理ホスト・削除時 `STONE` 置換、`BlockScriptVm` 実行時強制、100% SINK 登録・量産冪等配送、Paper 権威トークン発行（未着手） |
| **B-233c（Wave 3）** | `fugu-companion-client`, `fugu-companion-fabric` | 5 チャネル配線、石造り v2 3D 回転＆矩形選択分離 UI（`B-237` 準拠）、64 MiB LRU 動的描画・資源解放（未着手） |
| **B-233d（Wave 4）** | `fugu-enchant-bridge`, `fugu-minion-bridge`, `fugu-sign-shop`, `fugu-villager-bridge`, `fugu-auction`, `fugu-trade`, `fugu-command-hub` | 採掘統一（`B-224`）、ミニオン誤売却保護＆PoC 確定方針（`B-224`）、全 9 商人＆看板店（`B-226`）、AH/Trade 全時点再照合＆非公開化取消（`B-227`・既存税率不変）、`/menu` `block_studio` 単一有効化（`B-236`）（未着手） |

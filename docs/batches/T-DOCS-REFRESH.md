# T-DOCS-REFRESH: AI セッション初回読み込み文書の一括整理・スリム化・最新化

- **作成日**: 2026-12-05
- **状態**: CLOSED PASS（2026-12-05 完了・独立パトロール PASS・P2 2 件反映済み）
- **ゴール**:
  1. AI がセッション開始時に読む入口文書（`AGENTS.md` / `docs/NEXT-CONTEXT.md` / `docs/OPENCODE-HANDOFF.md` / `docs/STATUS.md`）の合計サイズを **約 162 KB → 約 35 KB 以下**（初回必須 3 本 `AGENTS` + `NEXT-CONTEXT` + `STATUS` 冒頭で **25 KB 以下**）へスリム化する。
  2. `2026-10`〜`11` 時点の古い情報・廃止済みモジュール（`fugu-server-shop`）・完了済みの古い「次は〜」・旧ビルド/1 台検証サーバー制約・旧エージェント構成をすべて 2026-12-05 時点の最新実態（`B-131〜136`・`B-140〜145`・`T-PARALLEL-COORD`・40 モジュール・3 スロット並列・実クライアント Bot）へ統一する。
  3. 過去の完了履歴（2026-08〜11-07）は 1 行も削除せず `docs/progress/STATUS-ARCHIVE-2026-08-11.md` へ無損失退避する。
  4. Tier 2 / Tier 3 の案内・ルール・テスト・目視チェック文書を最新体制と完全に整合させる。
- **非ゴール**:
  - デザイン領域（`docs/design/*-COPY.md`、サイト、素材）の変更。
  - 秘密ファイル（`secrets/`, `*.secret`, `ai-worker/`）の閲覧・出力。
  - ソースコード（Java / Gradle / PowerShell）や本番環境 `26.2 - コピー` の変更。

---

## 1. ロックした情報アーキテクチャ（役割分担・重複排除）

| ファイル | 確定した役割 | 目標サイズ |
|---|---|---:|
| `AGENTS.md` | 全セッション自動読込の最優先入口。言語・絶対禁止事項（UAC 禁止含む）・初回読む順番・複数セッション並列ルール | ~4 KB |
| `docs/NEXT-CONTEXT.md` | **「いまの状態・最新完了ライン・やらないこと・次にやること」** だけの超鮮明引き継ぎ書（1 回の read で確実に全文読めるサイズ） | 5〜9 KB |
| `docs/OPENCODE-HANDOFF.md` | **「不変の分担・決まり・環境・コマンド・Companion 開発鉄則・凍結プロトコル」** ハンドブック（進捗スナップショットや完了済み残件は置かない） | 9〜13 KB |
| `docs/STATUS.md` | **「実装進捗の正本」**。更新日 `2026-12-05`、`T-PARALLEL-COORD` / `B-145〜B-130` 中心＋現行 40 モジュール表＋現役残件＋本番ホーム＆ピン。8〜11 月初旬の詳細履歴はアーカイブへリンク退避 | 15〜24 KB |
| `docs/progress/STATUS-ARCHIVE-2026-08-11.md` | 旧 `STATUS.md` の 2026-08〜2026-11-07 詳細履歴の無損失退避先 | ~65 KB |
| `README.md` / `docs/README.md` / `docs/batches/README.md` / `.cursor/rules/work-batch-plans.mdc` | リポジトリ・`docs/`・バッチ計画の最新案内＆新 3 スロット並列ルール同期 | 各 1〜5 KB |
| `docs/ops/LIVE-TEST.md` | 2-Bot ライブテスト（`-Target auto` / 3 スロット / 予約キュー / 9 ポート分離）＋実クライアント Bot（`real-client-test.ps1` / `verify-server,gui-client`）の最新ガイド | ~12 KB |
| `docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md` / `VISUAL-CHECKS.md` / `SERVER-SHOP-SMOKE.md` | 最新目視チェック統合（`B-136` ルーンツリー・`B-140〜145` 経済＆ショップ 3D UI 追加）、旧目視アーカイブ案内、廃止済み `FuguServerShop` 注記 | 各適正 |

---

## 2. 絶対に欠落させてはいけないルール・事実

- **絶対禁止事項**: デザイン非介入 / 計画書先行 / 秘密非閲覧・非出力・非コミット / 本番 `26.2 - コピー` はその会話の明示 OK 時のみ / プレイヤー DB・`playerdata`・`bags.yml` 非コピー・非上書き / ボットは `fugubot1`〜`fugubot3` のみ（人の OP 名 `kanntakun05`, `poterian0818`, `kantatest`, `sato`, `ttmhs417` をテストに使わない） / コミットから `distribution/resourcepack/FuguGachaTickets.zip` を毎回除外 / UAC（管理者昇格）絶対禁止 / 勝手に push しない（リモートなし）。
- **Companion・プロトコル鉄則**: `gui.setScreen` のみ（`setScreenAndShow` 禁止）、描画スレッド非ブロック、`extractBackground` 1F 1 回、テクスチャ解放、稼働中 `.minecraft/mods` 上書き禁止、Bot コードは `src/clientBot/` に完全隔離（本番 JAR 混入 0 件）。凍結プロトコル（`HelloC2S 0.1.0`, `fugu:media_*` v1, `FCS1`, `FCI1`, `FCM1`, `FCA1`, `FCT1`, `FCR1`, `FSH1`, `FSA1`）は互換破壊しない。
- **現行ランタイム & ピン**: Paper `26.2-87` / VaultUnlocked `2.20.2` / DiscordSRV `1.30.5` / LuckPerms `5.5.65` / Jobs `5.2.6.6` / CMILib `1.5.9.6` / AxMinions `1.0.20` / LevelledMobs `4.5.3.2-b159` / Companion `FuguCompanion-0.1.6-S9.jar`（`companion-required` は当面 `false`）。検証 3 スロット（`slot-1` 1123/25575/8165-8167、`slot-2` 1124/25576/8265-8267、`slot-3` 1125/25577/8365-8367）。本番 `26.2 - コピー`（25565・playit `atoms-buy.tun.ply.gg`）。MediaGateway 公開 URL `http://practically-terrier.tun.ply.gg:58136`（Asia / loopback 時のみ `127.0.0.1:8787` 短絡＋失敗時公開 URL フォールバック）。
- **最新到達点（2026-12-05）**:
  - 戦闘系: `B-131`〜`B-136` 検証・実クライアント Bot・目視 QA 全 PASS（6 職・48 スキル・48 進化・96 モーション・Web 3D Studio・肩越しカメラ・MMO HUD 編集・458 ノード 3 ツリー放射状ルーンツリー）。次は `B-137`（各職 16 スキル＝全 96 スキル拡張）。
  - 経済・ショップ系: `B-140`〜`B-145` 検証・実クライアント Bot・目視 QA 全 PASS（経済緊急止血〜コア改修〜`fugu-server-shop` を `fugu-villager-bridge` へ完全統合廃止〜周辺 13 モジュール堅牢化〜`rollback-26.2.ps1`/epoch 安全化〜ショップ専用 3D UI＆AI 自由交渉値切り＆代表 3 商人刷新）。残りはユーザー目視後に残り 6 商人の 3D 刷新 Phase 2。
  - レイド系: `B-130 P0/P1` CLOSED（次は `B-130 P2`）。
  - 開発基盤: `T-PARALLEL-COORD` CLOSED PASS（worktree 別ビルド分離・`distribution/artifacts` 自動リンク・予約キュー `fugu-coord.ps1`・3 スロット実 Paper 2 台同時稼働 2/2 PASS）。
  - 本番配備 `B-092`: ユーザー帰宅後の実機手触り確認＆明示 OK 待ち。

---

## 3. 並列レーン分割（ファイル重複ゼロ）

| レーン | 担当 | 対象ファイル |
|---|---|---|
| **Docs Lane 1** | Hydrogen #1 | `AGENTS.md`, `docs/NEXT-CONTEXT.md`, `docs/OPENCODE-HANDOFF.md` |
| **Docs Lane 2** | Hydrogen #2 | `docs/STATUS.md`, `docs/progress/STATUS-ARCHIVE-2026-08-11.md`（新規） |
| **Docs Lane 3** | Hydrogen #3 | `README.md`, `docs/README.md`, `.cursor/rules/work-batch-plans.mdc`, `docs/batches/README.md`, `docs/ops/LIVE-TEST.md`, `docs/ops/USER-REAL-CLIENT-TEST-CHECKLIST.md`, `docs/ops/VISUAL-CHECKS.md`, `docs/ops/SERVER-SHOP-SMOKE.md` |

---

## 4. 完了条件（Definition of Done）

- [x] `NEXT-CONTEXT.md` <= 10 KB、`OPENCODE-HANDOFF.md` <= 14 KB、`STATUS.md` <= 28 KB へスリム化され、旧履歴は `docs/progress/STATUS-ARCHIVE-2026-08-11.md` に無損失退避されている。
- [x] 更新・新規作成した全 13 ファイル内の相対 Markdown リンク切れ 0 件。
- [x] 廃止済み `fugu-server-shop` の現役扱い・旧 `7596c9e`・旧 MiniMax・旧 1 台検証制約・矛盾する古い「次は〜」が入口文書から完全除去されている。
- [x] 独立パトロール（Gemini 4 Neon）によるリンク・事実整合・禁止ルール無欠損・非デザイン厳守監査が PASS（P0: 0 / P1: 0）。
- [x] 既存テスト（`test-parallel-coord.ps1` / `test-stage-epoch-rollback.mjs` / 代表 Gradle ビルド）が PASS し、`merge` リース経由で `main` へ安全統合＆worktree 片付け完了。

### 監査・検証資料

- 独立パトロールレポート: [2026-12-05-T-DOCS-REFRESH-patrol.md](../audits/2026-12-05-T-DOCS-REFRESH-patrol.md)
- 検証サマリ: [2026-12-05-T-DOCS-REFRESH-verification.md](../audits/2026-12-05-T-DOCS-REFRESH-verification.md)
- テスト・ビルド実測ログ: [2026-12-05-T-DOCS-REFRESH-tests.log](../audits/2026-12-05-T-DOCS-REFRESH-tests.log)

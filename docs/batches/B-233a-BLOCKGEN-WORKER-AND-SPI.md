# B-233a: Fugu Block Studio Wave 1 — 共通契約、外部 Worker、画像配信、先行 PoC

> **最終監査官レビュー反映済み正本**: `C:\Users\12100f\Desktop\監査\B-233a-BLOCKGEN-WORKER-AND-SPI.md`
> **技術設計メモ（承認記録・予算台帳・詳細契約）**: [B-233-BLOCK-STUDIO-ARCHITECTURE.md](../design/B-233-BLOCK-STUDIO-ARCHITECTURE.md)
> **親計画書**: [B-233-AI-CUSTOM-BLOCK-STUDIO.md](B-233-AI-CUSTOM-BLOCK-STUDIO.md)

- **作成日**: 2026-12-13（改訂: 2026-12-13 10:40 JST 最終監査官全指摘＆ユーザー承認 4 項目反映・着手許可受領）
- **状態**: `CLOSED`（2026-12-13 14:39 JST 完了：全 4 モジュール 270/270 単体テスト PASS・Fat JAR 実起動確認・PoC 分離証跡・独立パトロール Round 1〜3 最終 **`PASS` (`P0=0 / P1=0 / P2=0 / P3=3`)** 達成）
- **基準コミット**: `main e6e25c132decab484823b5766e5e73f75ff33887`
- **ブランチ / Worktree**: `feat/b233a-blockgen-worker-and-spi` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b233a-blockgen-worker-and-spi`
- **レーン ID**: `ses-b233a-blockgen-worker-and-spi`
- **対象モジュール**: `fugu-contracts`, `fugu-core-api`, `fugu-blockgen-worker`（新設＋`settings.gradle.kts` 登録）, `fugu-media-gateway`, `docs`（新規設計/計画/監査証跡のみ。`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` は非編集）
- **レーン競合確認（2026-12-13 10:35 JST `fugu-coord.ps1 status` 実測）**: アクティブ他レーン（`b185`, `b209`, `b240`, `b241`, `b234a`）と実装モジュール非重複（`b242` は `docs` 別ファイル、`b215` は `[STALE]`）。`slot-1/2/3`, `gui-client`, `merge`, `media-gw` はすべて FREE。

---

## 1. 停止条件の解除記録（最終監査官指摘 5 点への対応）

| 監査停止条件 | 対応結果・根拠 |
|---|---|
| **1. 数値・税率・追加予算の承認紐付け** | 2026-12-13 10:39 JST 本会話にてユーザー承認確定：①通貨 `fugu_coin` (`scale=2`, `1C=100 minor`)、本登録 `150_000/250_000/350_000 minor`（上限 `350_000`）、量産 `10_000 minor`、公開既定 `20_000 minor`（`0` 可）。②**公開カタログ販売税率 `0%`（非課税）**とし、既存経路（看板店 `2%`・競り `2%`・AH 既定 `5%`・対面 `0%`）は一切変更しない。③追加予算 2 倍版（Worker 推論 2/ラスタ 8/待機 32/1 人同時 1/入力 512 KiB/60s・75s/冪等 128 件・5 分、Gateway `world` 1 GiB・`draft` 256 MiB・32 版・一時 64・掃除 60s/512 件・同時読取 64/1 人 8・LRU 16 MiB）を設計メモ §2.2 へ台帳化ロック。 |
| **2. A1 契約・型配置・ワイヤ・物理** | 全者共有型・ワイヤコーデック/適合フィクスチャ・物理カタログを **`fugu-contracts`** へ配置し、`fugu-core-api` はゲーム側 SPI のみに限定（逆流禁止）。`LookupStatus`（`NOT_FOUND` vs `UNLOADED/UNKNOWN/DELETED_TOMBSTONE`）分離、`PublicCatalogBlockView` 分離、不可逆点再照合契約、物理 `UNSUPPORTED` 区分を下記 §2 A1 受入表で固定。 |
| **3. Gateway 発行者・認可・保存境界** | `BlockTextureReadToken`（鍵分離 label `fugu-block-texture-read-v1`）とサービス認証を分離。Wave 1 はテスト用発行者（Paper 権威 E2E は Wave 2/3）。PNG 有界検証・原子的メタ確定・再送非延長・削除/スイープ直列化・先認可・`NOFOLLOW_LINKS`/symlink 遮断・ループバック限定を確定。`B-232` 既存欠陥（`G4-M23-01..05`）は改変・完了扱いしない。 |
| **4. Worker 稼働境界・OS 隔離・成果物・AI 下流** | `127.0.0.1:8789` 限定、`--work-dir` 非 symlink/分離検査（不備時は起動拒否・昇格なし）、`/healthz` `/readyz`・graceful shutdown、実行可能 Fat JAR（`FuguBlockGenWorker-0.1.0-S9.jar`、`Main-Class`＋依存同梱検証）。`127.0.0.1:28895/v1` はローカル `agy` 互換橋（下流 `gemini-4-hydrogen-high` へ造形プロンプトのみ中継・秘密/個人識別子非送信でユーザー合意済み）。 |
| **5. PoC 条件・証拠分離** | **PoC-1**: ユーザー確定により **Transport モック契約試験のみ実施**（実推論は未実施・別承認待ちと明記し、モック成功で実推論を隠さない）。**PoC-2**: 固定 Paper 26.2-87 API / JDK 25 上での `Material` 互換表実測。**PoC-3**: `AxMinions-1.0.20-all.jar` 加入版・API・採掘/設置可否の個別検証と別合否記録。 |

---

## 2. A1 共有契約・責任分界受入表（A2/A3 着手前レビュー基準）

Lane A1 完了時に指揮官が以下を直接レビュー＋単体テスト PASS 確認してから Lane A2/A3 を並列起動する。

| 項目 | 配置モジュール | 必須受入条件（単体テストで自動証明） |
|---|---|---|
| 通貨・価格・予算・PDC | `fugu-contracts` (`CustomBlockContract`) | `fugu_coin` (`scale=2`) 大単位/小単位正確変換・上限/負数/オーバーフロー拒否、公開税率 `0%`、保持 3 件と同時推論 2・1 人同時稼働 1 の定数分離、全予算定数台帳一致 |
| ワイヤプロトコル＆適合フィクスチャ | `fugu-contracts` (`BlockWireProtocol`, `BlockWireMessages`) | `FBS1`/`FBA1`/`FBM1`/`FBC1`/`FBD1` の 5B ヘッダ（magic+v1）＋厳格 UTF-8 JSON、画像バイナリ/Base64 拒否、件数とバイト上限の独立検査、最長値・最大 24 件ページでも `FBS1 <= 65,536 B`、最大 64 件でも `FBM1 <= 65,536 B`、`chunkGen`/`seq` 不正・旧応答・欠損再同期規約テスト |
| 物理カタログ | `fugu-contracts` (`BlockArchetypeCatalog`) | `CATALOG_VERSION=1`、必須物理条件の非緩和フィルタ、候補なし=`UNSUPPORTED` vs 色近似=`MATCHED_APPROXIMATE`、CIELAB $\Delta E_{76}$ 最小選定、完全同差の決定論 tie-break テスト |
| 共有 AST / Worker DTO | `fugu-contracts` (`BlockTextureAst`, `BlockScriptAst`, `BlockGenDtos`) | 6 面順固定、解像度 `16/32/64`、`COPY_FACE` 循環禁止、許可トリガー/条件/アクション＋静的費用モデル（32 ノード・256 ステップ・連鎖 3・周期 >=10 tick） |
| ゲーム側 SPI＆投影分離 | `fugu-core-api` (`CustomBlockService`, `BlockLookupResult`, `PublicCatalogBlockView`, `CustomBlockSummary`, `TransferQuery`, `TransferEligibility`) | Pure Java（Bukkit 非依存）、`FOUND`/`NOT_FOUND`/`UNLOADED`/`UNKNOWN`/`DELETED_TOMBSTONE` 分離、識別済みカスタム品の不明時 Fail-Closed、公開投影への非公開品混入不可（コンストラクタ強制）、`TransferQuery` に定義 ID・版・主体・相手・注文 ID 明示、アドバイザリ契約＆決済先後区分明記 |

---

## 3. 非ゴール（Wave 1 でやらないこと）

- `fugu-blocks`（Paper プラグイン・SQLite WAL・PDC 実書き込み・権威トークン発行・`BlockScriptVm` 実行）→ Wave 2 (`B-233b`)。
- `fugu-companion-client` / `fugu-companion-fabric`（UI・GPU 描画・トークン受領）→ Wave 3 (`B-233c`)。
- `fugu-enchant-bridge` / `fugu-minion-bridge` / `fugu-sign-shop` / `fugu-villager-bridge` / `fugu-auction` / `fugu-trade` / `fugu-command-hub` → Wave 4 (`B-233d`)。
- `distribution/scripts/*` 配備スクリプト変更 → 後続承認済み統合。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番 DB・秘密・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md`・`127.0.0.1:28895/v1` 実推論・MediaGateway 外部公開。

---

## 4. 編成・並列レーン分割・実行シーケンス

- **指揮官（Gemini 4 Neon）**: 設計・A1 レビュー・ビルド/テスト/PoC 実行・最終受入（実装コードは書かない）。
- **爆速実装係（Muse Ember 1.1-max サブエージェント）**: ファイル非重複で Lane A1 → Lane A2 & A3 並列実装。
- **独立パトロール（`agy gemini-4-neon-xhigh` サブエージェント）**: 全実装完了後に Read-Only 独立監査（実装担当の自己検証禁止）。

| レーン | 担当範囲（完全非重複） | 主な成果物 |
|---|---|---|
| **Lane A1**（先行） | `fugu-contracts/src/{main,test}/java/dev/fugu/contracts/blocks/**`<br>`fugu-core-api/src/{main,test}/java/dev/fugu/api/blocks/**` | `CustomBlockContract`, `BlockWireProtocol`＆適合フィクスチャ, `BlockArchetypeCatalog`, `BlockTextureAst`, `BlockScriptAst`, `CustomBlockService` SPI ＆単体テスト |
| **Lane A2**（A1 後・A3 と並列） | `settings.gradle.kts`（1 行追加）<br>`fugu-blockgen-worker/**`（新規モジュール） | Fat JAR ビルド（`FuguBlockGenWorker-0.1.0-S9.jar`）, `BlockGenWorkerMain` (`127.0.0.1:8789`, `--work-dir` 隔離検査, `/healthz`, `/readyz`, graceful shutdown), `AgLocalChatClient`（loopback 固定・リダイレクト禁止・非ログ）, `BlockTextureRasterizer`（決定論 Java2D・単純リサイズ・透明画素含む 0 bit マスク検証・64 KiB 超過時エラー＆旧版保持）, `BlockScriptValidator`, 全単体テスト（モック AI サーバ含む） |
| **Lane A3**（A1 後・A2 と並列） | `fugu-media-gateway/src/main/java/dev/fugu/media/gateway/BlockTexture*.java`<br>`fugu-media-gateway/src/main/java/dev/fugu/media/gateway/MediaGatewayMain.java`（最小配線のみ）<br>`fugu-media-gateway/src/test/java/dev/fugu/media/gateway/BlockTexture*Test.java` | `BlockTextureReadToken`（鍵分離）, `BlockTextureStore`（world/draft 分離・IHDR 先行 PNG 検証・原子的メタ確定・再送非延長・削除/掃除直列化・`NOFOLLOW_LINKS`/symlink 遮断・ディスク/一時/リビジョン上限・16 MiB LRU）, `BlockTextureHandler`（先認可・`GET/HEAD/If-None-Match`・クエリトークン拒否・同時読取上限 64/8・`private, no-store`）, 結合テスト |
| **Lane A4**（指揮官＋独立パトロール） | `docs/audits/2026-12-13-B-233a-*.{md,log}` | 全 Gradle テストログ・JAR 構造/起動/SHA-256 証跡・PoC-1(モック)/PoC-2(Paper 26.2 Material 実測)/PoC-3(AxMinions 1.0.20 検証) 報告書・独立パトロール報告書 |

---

## 5. 完了条件（Wave 1 品質ゲート）

1. **単体テスト＆実行可能成果物 100% PASS**（`docs/audits/2026-12-13-B-233a-gradle-test.log` 保存）:
   - `:fugu-contracts:test`, `:fugu-core-api:test`, `:fugu-blockgen-worker:test`, `:fugu-media-gateway:test` が `--rerun-tasks --no-daemon` で失敗 0 件。
   - `:fugu-blockgen-worker:jar`（`FuguBlockGenWorker-0.1.0-S9.jar`）と `:fugu-media-gateway:jar`（`FuguMediaGateway-0.1.0-S9.jar`）の Fat JAR 構造（`Main-Class`・依存クラス同梱）と SHA-256 を検証・記録し、`FuguBlockGenWorker` の実プロセス起動（`/healthz` `/readyz` → graceful shutdown）を確認。
2. **必須不変条件・境界・耐性テスト網羅**:
   - **A1**: 通貨変換/上限、5 チャネル上限＆最大ページ適合、物理必須非緩和・`UNSUPPORTED`・CIELAB 同差決定論、SPI 状態分離・非公開投影除外。
   - **A2**: 全 6 面×`16/32/64`×境界矩形の透明画素含む 0 bit ARGB 不変、`COPY_FACE` 循環拒否、固定シードゴールデン試験、64 KiB PNG 超過時の縮小禁止＆明示失敗、枠の一回解放（タイムアウト/取消/例外/切断）・遅着応答破棄・同一 `requestId` 冪等、秘密/プロンプト非ログ、`--production` dev 秘密拒否、非 loopback/リダイレクト拒否、`--work-dir` symlink 拒否、`BlockScript v1` 静的上限・禁止操作全拒否。
   - **A3**: `world`/`draft` 鍵・スコープ分離、先認可（`GET`/`HEAD`/`If-None-Match`/LRU 命中すべて）、非所有者ドラフト一様 `403`（存在非漏洩）、再送/改版で所有者・絶対期限非変更、削除＆スイープ直列化・孤児回収、IHDR 先行検査/寸法不正/64 KiB 超過/SHA-256 不一致拒否、symlink/junction/パストラバーサル遮断、ディスク/一時/リビジョン/同時読取予算、16 MiB LRU 退避、クエリトークン拒否。
3. **PoC 分離証跡（`docs/audits/2026-12-13-B-233a-poc-report.md`）**:
   - PoC-1: Transport モック試験結果のみ記録し、実推論は「未実施（ユーザー承認によりモック限定・実推論は別承認待ち）」と明記。
   - PoC-2: 固定 Paper 26.2-87 API / JDK 25 上での `BlockArchetypeCatalog` 全ホスト `Material` 実測検証結果。
   - PoC-3: `AxMinions-1.0.20-all.jar` 加入版・API・採掘/設置の個別可否判定（副作用前制御不可なら併用無効化・誤売却防止のみ別合否として Wave 4 引継ぎ）。
4. **独立パトロール合格（`docs/audits/2026-12-13-B-233a-patrol.md`）**:
   - モジュール分割並列＋難所 XHigh ピンポイント再検査による Read-Only 独立監査で **`P0=0 / P1=0`**。
   - 保護対象（本番、`pins.json`、秘密、`docs/STATUS.md`、`docs/NEXT-CONTEXT.md`、`B-232` 既存 Gateway コード）への不要変更 0 件を確認。

---

## 6. 完了実績・証跡リンク（CLOSED: 2026-12-13）

- **統一単体テスト（UTF-8 完全ログ）**: [2026-12-13-B-233a-gradle-test.log](../audits/2026-12-13-B-233a-gradle-test.log) — **270 / 270 PASS（`failures=0, errors=0, skipped=0`）**
  - `:fugu-contracts` 101 / `:fugu-core-api` 16 / `:fugu-blockgen-worker` 48 / `:fugu-media-gateway` 105
- **Fat JAR・実プロセス検証・PoC 分離証跡**: [2026-12-13-B-233a-poc-report.md](../audits/2026-12-13-B-233a-poc-report.md)
  - `FuguBlockGenWorker-0.1.0-S9.jar`（`257,533 B`, SHA-256 `C5A2AABC…73840`）
  - `FuguMediaGateway-0.1.0-S9.jar`（`527,230 B`, SHA-256 `1B3A405F…888E8`）
  - PoC-1: Transport モック契約試験 PASS（実推論は未実施・別承認待ち）／PoC-2: Paper 26.2-87 全 103 ホスト一致（`mismatches=0`）／PoC-3: `AxMinions-1.0.20-all.jar` 採掘・設置は併用無効化、誤売却防止のみ Wave 4 (`B-233d`) 可
- **独立パトロール報告書**:
  - Round 1: [2026-12-13-B-233a-patrol-r1.md](../audits/2026-12-13-B-233a-patrol-r1.md)（FAIL: `P1=4 / P2=18` → 全件修正）
  - 最終判定（Round 2–3）: [2026-12-13-B-233a-patrol.md](../audits/2026-12-13-B-233a-patrol.md)（**PASS**: **`P0=0 / P1=0 / P2=0 / P3=3`**）

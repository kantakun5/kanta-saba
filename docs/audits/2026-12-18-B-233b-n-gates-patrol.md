# B-233b N-* 拒否ゲート試験 独立パトロール記録

- **実施日**: 2026-12-17〜2026-12-18
- **対象**: `N-*` 22 ケース用 Lane V ツール（`OuterGateInspector.java`, `GateRejectionVerifier.java`, `run-gate-rejections.ps1`, `isolation-supervisor.ps1`, gate-fixture, README, 計画書）および最終実走証跡
- **体制**: 各ラウンド独立 Read-Only。基本 4 体混成 = Muse Ember 1.1 ×3（P-1 Inspector/Supervisor、P-2 Verifier、P-3 Runner/Fixture）＋SubQ Savant 1.4 ×1（横断）。実装担当とは別セッション・自己検証禁止・ライブ実行/編集/ git 操作禁止。
- **最終判定**: **`PASS`（P0=0 / P1=0 / P2=0）**

## 1. ラウンド推移

| ラウンド | 対象 | 判定 | 主な指摘と対応 |
|---|---|---|---|
| R1 実走前 | 初回実装 4 体 | P1 PASS（P3 のみ）／P2 FAIL（P1×1, P2×5）／P3 FAIL（P2×1）／SubQ FAIL（P0×1, P1×1, P2×4） | P0/P1: 内側 Paper のバニラ `world/**` 保存をクローン厳密比較が拒否し内側全滅。P1: `N-INNER-01` が `.state` のみ変更で FuguCore の `.desiredState` が ACTIVE のまま。P2: mirror-only ケースの anchor 差分許容過広、`injectedFault` 必須・型不足、runtime-observations 欠落許容、inspection コピー側車非免除、plugins/root 余分ファイル未走査、N-INNER-02b 実 Vault ログ名不一致、gate-tools SHA 未検証、P1 proof 復元意味論未検証、N-INNER-02a 観測弱、失敗時 `portsFreed=true` 未実測。→ 全修正（内側 world 差分別集計、inspection 免除、anchor を mirror-only/残余置換で別 allowlist、fault/runtime 必須化、plugins/root 走査、desiredState 両更新、SHA/P1 proof/02a 強化、失敗時 netstat 再実測）。 |
| R2 再パトロール | P2/P3/SubQ | P2 P1×1（その他解消）／P3 PASS／SubQ FAIL（P1×2, P2×2） | P1: runner が root に書くコンパイルログ 6 種が検証器 allowlist 未登録で全ケース FAIL。N-INNER-02b の stub を Paperclip 経由 `-cp` に載せてもサーバー classloader から不可視。P2: 封印像 temp に manifest 外 SQLite 側車（検証中に誤生成）で停止、supervisor `unobservableChecks` の独立照合なし。→ allowlist 追加、sidecar 除去＋封印像 extra-file 事前拒否、Paper サーバー JAR 直接起動＋API クラス専用 JAR 分離、`unobservableChecks` 3 者一致検証。 |
| R3 再パトロール | P2/P3/SubQ | P3 PASS／SubQ PASS／P2 FAIL（P1×1） | P1: `$fuguBlocksConfigPath` 未代入で `Render-LiveConfigs` が空パスへ書込み全ケース FAIL。→ ベース構築で代入（他パス/ハッシュも使用前代入を確認）。 |
| R4 実走後 | 実走で発見・修正 | — | 初回 22 ケース PASS 後、N-INNER-02b 実ログで stub プラグインがサーバー classpath の parent-first ロードにより `JavaPlugin requires to be created by a valid classloader` で初期化失敗していることを検出。完全版 JAR は `plugins/` のみ、API クラス専用 JAR（`net/milkbowl/vault/economy/*` のみ、plugin.yml/プラグインクラス非含有）をサーバー起動 classpath 先頭に置く方式へ変更。Paper 直接 Main `org.bukkit.craftbukkit.Main` 起動を維持。stub 正常 Loading/Enabling＋rank1 PASS→rank2 `GATE_INNER_VAULT_MISSING` FAIL を実測再確認。新ログ 2 種を検証器 allowlist へ追加。 |
| R5 最終 | 再パトロール 3 体＋SubQ | 3 体 PASS／SubQ FAIL（P1 audit copy 未更新、P2 verifier未強制） | P1: 監査コピーが旧 `02b-01` のまま → 最終 22 ケースを `*-final` RunId で全再実行し、監査コピー 318 ファイルを最終実行へ差替え。P2: 検証器が API 専用 JAR／起動 classpath 分割／ロード失敗拒否を必須化。→ `vault-stub-jars` チェック、gate-tools 両 JAR 必須、runtime observations の mode/main class/classpath 先頭 API jar・完全版非含有、Paper ログの Load failure 拒否を追加。 |
| R6 最終確認 | 3 体＋SubQ | **全 PASS（P0=0/P1=0/P2=0）** | 最終 `*-final` 22 ケース全件 21/21 checks PASS・failed=0、02b 正常ロード、02a 実測、04a/04b Step 分離、multi 3 枠、N-INNER-07 層1差分 attestation のみ、B2 実時刻期限、監査コピー 318 ファイル BOM なし・秘密なし・全て最終 RunId、コンパイル/構文解析 PASS を確認。 |

## 2. 最終チェック確認項目（R6 全 PASS）

- **P1/P2/P3**:
  - `OuterGateInspector`: 本番 Step4＋`StartupClassifier` 実行、read-only 検査コピー、原本/WAL/mirror 前後 SHA 一致、Step マッピング、失敗時 fail-closed。
  - `GateRejectionVerifier`: 22 ケース表・期待値、層1再計算、P1 proof 復元意味論、source manifest 全ファイル＋余分ファイル拒否、clone 差許容（内側 world/inspection 別集計、mirror-only/residual別）、`injectedFault` 厳格型、runtime-observations 必須、supervisor/helper/独立再分類の 3 枠一致、N-INNER-02a/02b/01、gate-tools SHA と必須エントリ、API 専用/完全版 stub JAR 内容検証、起動 classpath 検証、ロード失敗拒否、BOM なし出力、秘密検査。
  - `run-gate-rejections.ps1`: ベース 16 アーティファクト再現・`configProfileId=2117a089…`、22 fault、layer1前後スナップショット、supervisor 呼出生 argv、Paper 専用起動/停止、02b サーバー直接起動、失敗時実測 observations・秘密伏字、封印像余分ファイル事前拒否、gate-tools 先書き。
  - **SubQ 横断**: 設計契約・22 ケース・実証跡・監査コピー・秘密・層1/封印元不変・既存回帰。
- **P3（非ブロッキング）**: ヘルパー補助フィールド欠落時の緩い分岐（実ケースでは独立検証と必須エントリで担保）、`isolation-supervisor.ps1` の BOM（最終的に UTF-8 BOM なしへ統一・構文解析 PASS）、README の旧表現微差、監査時点の総括未作成（本報告・総括で解消）。いずれも合否・安全性に影響なし。

## 3. 実走結果との関係

R5/R6 の最終独立検証器・最終ランナーで 2026-12-18 に全 22 ケースを `*-final` RunId で実行し、全件 `GATE_REJECTION_VERIFIER_VERDICT PASS` / `GATE_REJECTION_RESULT verdict=PASS` を確認。実走証跡は [2026-12-18-B-233b-n-gates.md](2026-12-18-B-233b-n-gates.md) および `docs/audits/2026-12-18-B-233b-n-gates/` を参照。

## 4. 監査・パトロールの制約

- 本記録は N-* 22 ケースの実装・隔離実走・独立検証の完了のみを示す。`P2`/`P2-MAINT`/`P3`、`main` 統合、本番配備、`distribution/` 変更、通常利用開放、`C-ALLOW`、実 AI、共有スロット/共有ポート利用は未実施・別承認待ちである。

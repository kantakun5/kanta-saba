# B-277 Fugu Companion インストーラー改善 検証記録

- 作成: 2026-12-19（指揮官: DeepSeek V4.1 Flash 1214）
- 状態: **Stage 1〜2 完了 / Stage 3（1.0.7 公開）は前提待ち・未実施**
- 計画書: [../batches/B-277-COMPANION-INSTALLER-IMPROVEMENT.md](../batches/B-277-COMPANION-INSTALLER-IMPROVEMENT.md)
- 設計メモ: [2026-12-19-B-277-companion-installer-design.md](2026-12-19-B-277-companion-installer-design.md)
- 作業ブランチ: `feat/b277-companion-installer` / worktree `wt-b277-companion-installer`
- 基準: `main` `3d626bfc`（実装開始時）／検証中の main 先頭は `1d8c1192`（他レーン更新）

---

## 1. ユーザー確定仕様

| 論点 | 確定内容 |
|---|---|
| 改善範囲 | 配布・更新整合まで（P1 全7件＋主要P2/P3＋UX＋ビルド整合） |
| 起動中の扱い | 確認してから終了（`y` / `yes` / `はい` 明示時のみ。既定・空・n・その他・EOF は中止しファイル不変更） |
| 追加 MOD | 残す（Fugu/API 旧 jar のみ mod id で `_removed` 退避。全退避は `-WipeExtras` 明示時のみ） |
| 成果物と配布 | 公開サイト反映まで（ただし main クリーン＋B-221-G2B 統合済みが前提） |
| 公開版 | 1.0.7（注記: 「確認してから更新・追加MOD保持・バックアップ/ロールバック対応」） |

---

## 2. 実装ファイル（Stage 1 完了）

- `distribution/client-installer/Install-FuguClient.ps1`（再構成）
- `distribution/client-installer/FuguInstallerCore.ps1`（新規・副作用なしヘルパー）
- `distribution/client-installer/Install.bat` / `Clean-Mods.bat`（日本語・`chcp 65001`・`-ForceClose` 不渡し）
- `distribution/client-installer/messages.ja.json`（新規キー追加・既存キー維持）
- `distribution/client-installer/README-ja.txt` / `README.txt` / `はじめにお読みください.txt`
- `distribution/patchnotes-site/fugu/index.html`（1.0.7 の案内同期）
- `distribution/scripts/build-client-installer.ps1`
- `distribution/scripts/test-b277-installer-runtime.mjs`（新規 22 テスト）
- `distribution/scripts/test-b277-installer-build.mjs`（新規 8 テスト）
- `distribution/scripts/test-b221c-installer.mjs`（必須テンプレート・mrpack 名・既存 B-239 警告の精密化）

Stage 1〜2 では `pins.json` / `installer-manifest.json` / `version.json` / `releases.json` / `out/**` / `payload/**` / `packwiz/**` / `patchnotes-site/{client/latest.json,downloads/**}` は未変更（`git status` で確認）。

---

## 3. テスト結果（指揮官実行・証跡: `docs/audits/2026-12-19-B-277-evidence/`）

| テスト | 結果 | ログ |
|---|---|---|
| `node distribution/scripts/test-b277-installer-runtime.mjs` | **22/22 PASS** | `test-b277-installer-runtime.log` |
| `node distribution/scripts/test-b277-installer-build.mjs` | **8/8 PASS** | `test-b277-installer-build.log` |
| `node distribution/scripts/test-b221c-installer.mjs`（回帰） | **15/15 PASS** | `test-b221c-installer.log` |
| `node distribution/scripts/test-stage-epoch-rollback.mjs`（回帰） | **36/36 PASS** | `test-stage-epoch-rollback.log` |

- 補足: `test-b221c-installer.mjs` のテスト 11 は、実装開始時点の main で既に B-239 の level-name 警告 `falling back to world` が汎用チェック `falling back to` に引っかかり失敗していた。B-277 でテストの意図を弱めず「許容されるのは level-name 警告のみ」に行単位検証へ精密化し、15/15 PASS を回復した。`live-test.ps1` / `real-client-test.ps1` は未変更。
- PowerShell Parser 構文チェック: 変更した PS1 はすべて PASS（テスト内でも確認）。
- テストはすべて合成 `.minecraft` と一時ディレクトリで実行。実 `.minecraft` / 実 `%APPDATA%` / 実プロセス停止 / 実ネットワーク（B-277 テスト）には未接触。

---

## 4. 独立パトロール（ember-patrol ×3 ＋ Savant ×1）

| 担当 | 1回目 | 修正 | 2回目（再パトロール） | レポート |
|---|---|---|---|---|
| A（ランタイム前半・コア） | FAIL（P1-1: pending 再開の Loader 下限迂回、P2×4、P3×3） | Lane A 修正（P1/P2/P3 対応） | **PASS（P0/P1/P2=0、P3×3）** | `patrol-A.md` / `patrol-A2.md` |
| B（ランタイム後半・mods/退避/復元） | PASS（P0/P1=0、P2×3、P3×6） | Lane A 修正（P2×3 対応） | **PASS（P0/P1/P2=0、P3×3）** | `patrol-B.md` / `patrol-B2.md` |
| C（ビルド・公開整合） | PASS（P0/P1=0、P2×1、P3×6） | Lane B 修正（P2-1・P3 対応） | **PASS（P0/P1/P2=0、P3×4）** | `patrol-C.md` / `patrol-C2.md` |
| D（Savant・横断/文言/契約網羅） | PASS（P0/P1=0、P2×1、P3×6） | Lane C が P2-1（1.0.7先行告知）・P3-1/P3-2 の文言を追修正 | **PASS（P0/P1/P2=0、P3×1・履歴の1.0.7表記は公開時確定）** | `patrol-D.md` |

- 1回目 P1 修正の主な内容: pending state の versionId が Loader 最小版未満なら PinnedVersionId へ差し替え。CleanOnly の旧 MC / `.minecraft` 自身除外。テストモードシーム強化。プロンプト文言・EOF・二重表示。ForceNewInstance 採番 1 開始・CleanOnly 併用エラー。pending 信頼検証。
- パトロール B P2 修正: PS5.1 の `-is [pscustomobject]` が全オブジェクトに真になる落とし穴を `[System.Management.Automation.PSCustomObject]` に修正。同名旧 jar を Clear ではなく配置トランザクションで退避・復元。配置失敗→復元の回帰テスト追加。
- パトロール C P2 修正: `out/` 3 コピーも公開トランザクションへ取り込み、途中失敗時のロールバックと読み戻し検証を追加。版形式検証・TEMP ステージ片付け・テストスナップショット拡張。

---

## 5. 監査指摘カバレッジ（要約）

| ID | 対応 | 根拠（実装/テスト） |
|---|---|---|
| PL175 | CleanOnly は Fugu 所有のみ・追加 MOD 保持・他 Fabric 不選択 | `FuguInstallerCore.ps1` Resolve、テスト2/12 |
| PL176 | `_removed` 相対パス保持・一意バッチ・上書き禁止 | テスト5 |
| PL177 | 対象判定後プロセス確認・確認プロンプト（y/yes/はい）・既定中止・CleanOnly 対象なし早期 exit | テスト11/13/15/22 |
| PL178 | 新規専用で標準 `.minecraft/mods` 不変更（警告のみ） | テスト6、テスト17（明示時のみ） |
| PL179 | 同名旧 jar の SHA 比較→退避→ステージ検証→配置→再検証・ロールバック | テスト8/18/21 |
| PL180 | 明示 gameDir 欠落候補を不採用 | テスト2a |
| PL181 | `.fugu-install-state.json` の profile_pending 再開（Loader 下限含む） | テスト2e/2f/9 |
| PL182 | 退避失敗を非 0 中止・成功表示なし | テスト18 |
| PL183 | ForceNewInstance 一意採番、servers.dat 既存保持マージ・事前控え | テスト2/4/8/10 |
| PL184 | CleanOnly で install.properties 不変更、updateCheck 保持、原子的書換 | テスト4/7/12/14 |
| PL185 | mod id 判定のみ・id 不明 jar 保持・`-WipeExtras` のみ全退避 | テスト5/7/14 |
| PL186 | プロファイル JSON 検証後控え・一意控え・原子的置換・root 形状検証 | テスト3 |
| PL187 | Loader `>= pins.fabricLoader` 必須（pending 再開含む） | テスト1/16/2f |
| PL188 | 旧 MC Fugu 不採用・未使用 ID 採番・既存旧プロファイル不変更 | テスト2b/2h |
| PL191 | 必須テンプレート 9 件検証・ZIP 内必須エントリ検証 | build テスト1/2、b221c テスト12 |
| PL192 | 非隔離 `-SkipSiteCopy` 候補モードで repo 無変更 | build テスト2 |
| PL193 | `.mrpack` 名・versionId を releaseVer に統一 | build テスト2/3、b221c テスト4 |
| PL194 | 公開一時ステージ・バックアップ・全ロールバック・latest 最後・読み戻し | build テスト3/4/7 |
| PL195 | `.mrpack` に install.properties 同梱 | build テスト2/3、b221c テスト4 |
| PL196 | semver `-`/`+` 切断 | runtime テスト1、build テスト5 |
| 監査外 | Java 最小版統一・ログ保存・日本語 BAT・タイムアウト・空 catch 警告化 | runtime テスト6/19/20 ほか |

---

## 6. Stage 3（1.0.7 公開）の現状

- **未実施・ユーザー判断で保留**（2026-12-19 質問ツール回答: 「main クリーン後に公開（推奨）」）。最終パトロール D 再確認は **PASS（P0/P1/P2=0、P3×1）**。残 P3-1 は `index.html` の 1.0.7 履歴エントリが公開前の先行記載である点で、Stage 3 公開時に版・日付を確定する（先行マージしない）。理由:
  1. `main` が他レーンの未コミット 6 件で `check-main-clean=false`（B-260 計画書変更・調査メモ、jinarashi-recheck、分析メモ、gacha 候補メモ、`__pycache__`）。
  2. B-221-G2B（installer 1.0.6 / Companion 0.1.6-S9 ピン更新）が別ブランチ `feat/b221-g2b-pins` に CLOSED 済みだが main 未統合（main の pins は 1.0.5 / 0.1.0-S9 のまま）。
  3. 並列ルール上、他レーンのファイルを無断で触る・main 汚れのまま merge することは禁止。ユーザーは「main クリーン後に公開」を選択した。
- したがって B-277 ブランチは **コミット済みで保持**し、main へは統合しない（HTML の 1.0.7 表記・リリース履歴を 1.0.5 配信中のサイトへ先行投入しないため。パトロール D P2-1 の条件付き指摘もこの順序で解消）。文言は版非依存の表現へ追修正済み。
- 実施条件が整い次第（main クリーン＋B-221-G2B 統合済み）: main 最新取り込み → `:fugu-companion-fabric:jar` 隔離ビルド → `build-client-installer.ps1 -InstallerVersion 1.0.7 -Notes ...` 公開モード → 生成物・ローカル :8780・公開 https://www.knt5.com の HTTP/SHA-256 実測 → 証跡追記 → 計画書 CLOSED 化 → main 統合・レーン完了。
- 公開履歴に 1.0.6 が入る場合、`downloads/FuguClientInstaller-1.0.6.zip` の扱い（B-221-G2B ステージ済み公式 ZIP の配置可否）はユーザー確認のうえ実施する。B-221-G2B のステージ済み成果物（`%LOCALAPPDATA%\fugu-release-staging\B-221-G2B\1.0.6`）の存在は確認済み（未使用・未変更）。

---

## 7. 未検証事項

- **実 `.minecraft` / 実ランチャープロファイルへの実インストール操作**は行っていない（設計 L18・ユーザー実機確認事項）。自動テストは合成フィクスチャのみ。
- 実 BAT ダブルクリックでの日本語表示・`Read-Host` 実コンソール経路は未実行（文字列・Parser・合成リダイレクト経路まで）。
- 実 Java 17/21/25 の探索・Bootstrap JRE 実ダウンロード・Fabric installer 実ネットワーク実行は未実行。
- Stage 3 の公開物・公開サイト実測は上記ブロッカーのため未実施（実施後に本節へ追記予定）。
- 最終監査官（Dot 監査）への計画書提出は受付ID `f945e0953ce24dc0a6013d1a4b0fd7598274838065afc8005d6a994738a850e3` で queued 済みだが、結果は本記録作成時点で未返却。

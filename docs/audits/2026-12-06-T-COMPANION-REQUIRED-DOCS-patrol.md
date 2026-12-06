# 独立パトロール監査レポート: T-COMPANION-REQUIRED-DOCS

- **監査日**: 2026-12-06
- **監査担当**: 独立パトロール（Gemini 4 Neon）
- **対象 worktree**: `C:\Users\12100f\.local\share\opencode\worktree\779a04\t-companion-required-docs`
- **参照計画書 / 設計メモ**:
  - [T-COMPANION-REQUIRED-DOCS.md](../batches/T-COMPANION-REQUIRED-DOCS.md)
  - [2026-12-06-T-COMPANION-REQUIRED-DOCS-design.md](2026-12-06-T-COMPANION-REQUIRED-DOCS-design.md)

---

## 1. 判定サマリー

- **最終判定**: **PASS**（マージ前要確認事項 1 件あり）
- **指摘件数**: **P0: 0 件 / P1: 0 件 / P2: 3 件**
  - 実装差分（Lane A: 7 ファイル / Lane B: 5 ファイル、計 12 ファイル・`+41 / -28` 行）は設計メモ全 12 項目と完全一致しており、禁止対象への接触・内部用語漏洩・HTML 構文破損・UTF-8 文字化けはいずれも **0 件**。
  - ただし **`docs/STATUS.md` L50 の「主な検証結果」欄に設計メモどおりの仮置き `（検証実行後に確定）` が残っている**ため、`main` マージ前に必ず実測の検証結果および監査資料リンクへ差し替えること（下記 P2-1 / マージ前要確認事項）。

---

## 2. 禁止対象非接触・差分境界チェック

`git status -s`、`git diff --stat`、`git diff --cached --name-status`、`git log --oneline main..HEAD` およびパス指定 `git diff` の実測結果:

- `main..HEAD` 先行コミット: **0 件** / ステージ済み変更: **0 件**
- 変更済み追跡ファイル: **12 ファイルのみ**（Lane A 7 件＋Lane B 5 件、計画外ファイル変更 **0 件**）
- 未追跡ファイル（3 件・いずれも本タスクの計画/設計/検証証跡のみ）:
  - `docs/batches/T-COMPANION-REQUIRED-DOCS.md`
  - `docs/audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-design.md`
  - `docs/audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-gradle-test.log`（末尾 `BUILD SUCCESSFUL in 43s` 確認）

| 禁止対象 | 検査結果 | 根拠 |
|---|---|---|
| `distribution/client-installer/pins.json` | **OK（未変更）** | `git status -s` / `git diff --name-only` とも差分 0 |
| `distribution/client-installer/installer-manifest.json` / `version.json` / `out/` / `payload/` | **OK（未変更）** | 差分 0 |
| `distribution/patchnotes-site/client/latest.json` | **OK（未変更）** | 差分 0 |
| Java ソース一式（`*.java`） | **OK（未変更）** | 差分 0 |
| `fugu-core-plugin/src/main/resources/config.yml` | **OK（未変更）** | 差分 0（L10 `companion-required: false` 維持を確認） |
| `distribution/resourcepack/FuguGachaTickets.zip` | **OK（未変更）** | 差分 0 |
| 過去アーカイブ（`docs/progress/STATUS-ARCHIVE-2026-08-11.md` / 過去 `docs/audits/*`） | **OK（未変更）** | 差分 0 |
| 過去バッチ完了行（`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の `B-169`〜`B-196`） | **OK（未変更）** | `git diff` で過去完了行の書き換え 0 件を確認 |

---

## 3. ファイル別チェック表（全 12 項目）

### Lane A: 開発ルール・プロジェクト文書（7 ファイル）

| # | ファイル | 設計仕様照合 | 過渡期注記 (`B-200`) | 文字コード / 改行 | 判定 |
|---|---|---|---|---|---|
| A-1 | `AGENTS.md` | 基本ルール L14（Companion 必須・バニラ参加不可・非 Mod 代替チェスト GUI 新規作成必須化解除）、危険技術制約 1 (L28) および 3 `B-092` (L30) が仕様完全一致 | **OK**（統合前の設定先行 `companion-required: true` 禁止＋切断・fail-open 理由＋統合後 `true` 切替） | UTF-8 (BOM なし) / CRLF / 置換文字 0 | **PASS** |
| A-2 | `README.md` | 冒頭 L5、モジュール表 `fugu-companion-fabric` (L84)、`## Safety defaults` (L143) が仕様完全一致 | **OK**（L143 に正確記載） | UTF-8 (BOM なし) / CRLF / 置換文字 0 | **PASS** |
| A-3 | `docs/NEXT-CONTEXT.md` | §2 本番行 (L92)・Companion 行 (L97)、§4 危険技術制約 (L122、`AGENTS.md` と完全整合)、§5 候補に `B-200` (L128) が仕様完全一致 | **OK**（L92・L122 に正確記載） | UTF-8 (BOM なし) / CRLF / 置換文字 0 | **PASS** |
| A-4 | `docs/STATUS.md` | スコープ表 `D-022` (L19)、最新完了ライン先頭雛形 (L50)、残件 §2 (L133)、ピン欄 (L158)、モジュール表 #9 (L183) が仕様完全一致。過去完了行 `B-169`〜`B-196` 未改変 | **OK**（L19・L50・L133・L158・L183 で統一） | UTF-8 (BOM なし) / CRLF / 置換文字 0 | **PASS** *(L50 マージ前差し替え要)* |
| A-5 | `docs/batches/B-092-PROD-DEPLOY.md` | 4 箇所（P0 注意 L9 / 決定事項 L17 / ロック判断 #2 L74 / 本番確認 L122）すべて統一。ゴール L34・完了条件 L141 と整合 | **OK**（全 4 箇所で `B-200` 統合・検証確認後に `true`、未統合過渡期のみ一時 `false` を明記） | UTF-8 (BOM なし) / CRLF / 置換文字 0 | **PASS** |
| A-6 | `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` | §5 (L228-231) に 2026-12-06 確定方針（参加必須・新規は原則 §4 Companion `Screen`/HUD・非 Mod 代替チェスト GUI 新規作成必須化解除）および §5 の位置づけ（既存/`classic`/2-Bot 互換）を明記 | N/A（UI デザイン正本） | UTF-8 (BOM なし) / CRLF / 置換文字 0 | **PASS** |
| A-7 | `docs/progress/ROUTE-VS-NOW.md` | 工程 9 (L37)、二つのホーム表 (L112)、残件 1 (L120) の 3 箇所が仕様完全一致 | **OK**（L37・L112・L120 に正確記載） | UTF-8 (BOM なし) / CRLF / 置換文字 0 | **PASS** |

### Lane B: プレイヤー向け案内（5 ファイル）

| # | ファイル | 設計仕様照合 | 内部用語非漏洩 | 構文・整合・文字コード | 判定 |
|---|---|---|---|---|---|
| B-1 | `distribution/patchnotes-site/fugu/index.html` | ①`lead-plain` (L35) ②`connect-box` (L50) ③バッジ (L54) ④`#install` ピル・見出し・リード (L62-65) ⑤FAQ「入れません」(L405) ⑥FAQ「バニラのままではダメですか？」(L408-409) の全 6 箇所が仕様完全一致 | **OK**（`B-200` / `companion-required` / `fail-open` / `configuration-phase` すべて 0 件） | Python `HTMLParser` 検証 `unclosed=[] errors=[]`、UTF-8 (BOM なし) / CRLF、既存リンク・クラス・JS・更新履歴 (L437-503) 無傷 | **PASS** |
| B-2 | `distribution/patchnotes-site/index.html` | Minecraft 案内カード (L47) に `<strong>参加に必須の Companion インストーラー</strong>` を反映 | **OK**（内部用語 0 件） | Python `HTMLParser` 検証 `unclosed=[] errors=[]`、UTF-8 (BOM なし) / CRLF、既存リンク・クラス・リダイレクトスクリプト無傷 | **PASS** |
| B-3 | `distribution/client-installer/はじめにお読みください.txt` | L4-5 を「参加には Fugu Companion の導入が必須（バニラのままでは参加できません）」「専用画面・HUD・職スキルキー・画像アップロードなども Companion が必要」へ更新 | **OK**（内部用語 0 件） | `README-ja.txt` と **バイト完全一致**（2,379 B / SHA-256 `1B0058818E6F7356590F722CD4077118E047BA3B8A20628EB5C30053B8BDB0B7`）、UTF-8 (BOM なし) / CRLF | **PASS** |
| B-4 | `distribution/client-installer/README-ja.txt` | L4-5 を設計仕様どおり更新 | **OK**（内部用語 0 件） | `はじめにお読みください.txt` と **バイト完全一致**（同上） | **PASS** |
| B-5 | `distribution/client-installer/README.txt` | L4 を `Fugu Companion (Minecraft 26.2 + Fabric) is REQUIRED to join this server (vanilla clients cannot join).` へ更新 | **OK**（内部用語 0 件） | UTF-8 (BOM なし) / CRLF / 置換文字 0 | **PASS** |

---

## 4. 矛盾・取り残し `grep` 監査結果

リポジトリ全体および現役文書（対象 12 ファイル、`docs/README.md`、`docs/ops/`、`distribution/patchnotes-site/`、`distribution/client-installer/`）に対し、`companion-required`、`接続自体はできる`、`バニラでも`、`バニラのまま`、`非 Mod`、`代替.*GUI`、`未導入`、`B-200`、`fail-open`、`configuration-phase` を横断検査した。

1. **対象 12 ファイル内の取り残し・矛盾**: **0 件**
   - 旧表記「接続自体はできることがありますが〜」「無条件の `companion-required: false` 維持」はいずれも対象 12 ファイルの現役記述から完全に解消済み。
2. **プレイヤー向け案内への内部用語・機密漏洩**: **0 件**
   - `distribution/patchnotes-site/` および `distribution/client-installer/` 全体で `B-200`・`companion-required`・`fail-open`・`configuration-phase`・秘密情報の混入は 0 件。
3. **`docs/README.md`**: 矛盾なし（構造マップ・鮮度ルールのみで `companion-required` やバニラ接続可否の記述なし）。
4. **過去記録・アーカイブの保護**: `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` の過去バッチ完了行（`B-169` / `B-162B` / `B-172` / `B-177` / `B-182` / `B-184` / `B-187` / `B-191`）、過去 `docs/batches/B-*` / `T-*`、および `docs/progress/STATUS-ARCHIVE-2026-08-11.md` に残る `companion-required: false` は当時の検証事実記録であり、非ゴール方針どおり未改変であることを確認。

---

## 5. マージ前要確認事項（必須）

- **`docs/STATUS.md` L50 のプレースホルダ差し替え（必須）**:
  - 現状: `| 12-06 | **T-COMPANION-REQUIRED-DOCS** | ... | （検証実行後に確定） | [計画](batches/T-COMPANION-REQUIRED-DOCS.md) / [設計](audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-design.md) |`
  - 対応: 最終検証（`:fugu-companion-bridge:test :fugu-core-plugin:test` のテスト件数・HTML/UTF-8/バイト一致チェック・本独立パトロール PASS）完了後、`main` マージ前に「主な検証結果」欄の `（検証実行後に確定）` を確定実績へ差し替え、「資料」欄へ `[パトロール](audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-patrol.md)` および `[検証](audits/2026-12-06-T-COMPANION-REQUIRED-DOCS-verification.md)` リンクを追加すること。
  - あわせて `docs/batches/T-COMPANION-REQUIRED-DOCS.md` の状態とチェックボックスを `CLOSED PASS` へ更新すること。

---

## 6. 指摘詳細

### P0（ブロッカー）
- なし（0 件）

### P1（要修正）
- なし（0 件）

### P2（軽微・マージ前作業 / 対象外フォローアップ候補）

1. **[P2-1 / マージ前必須差し替え] `docs/STATUS.md` L50 の仮置き文言**
   - 内容: 最新完了ライン先頭 `T-COMPANION-REQUIRED-DOCS` 行の「主な検証結果」が `（検証実行後に確定）` のまま。「資料」欄もパトロール・検証レポートリンク未追記。
   - 位置づけ: 設計メモ A-4 で「最終テスト後に検証結果を確定させる」と明記された予定プレースホルダのため実装不備ではないが、このまま `main` へマージしないよう最終検証フェーズで必ず確定値へ差し替えること。
2. **[P2-2 / 対象外公開ページの軽微な取り残し] `distribution/patchnotes-site/fugu/slot.html` L189**
   - 現状: `<p>クライアントが古い・未導入なら <code>/slot odds</code>。このページが全文です。</p>`
   - 所見: 今回の対象 12 ファイル外のため本バッチの合否には影響しないが、公開中のプレイヤー向けサブページ（`fugu/index.html` から直接リンク）に「未導入」を想定する表現が残存している。別タイミングで「コマンドで確認する場合は `/slot odds`」等へ揃えると公開案内全体の整合が完全になる。
3. **[P2-3 / 参考・対象外旧スモーク文書および Java 文字列のメモ]**
   - `distribution/spikes/README.md` L52（`Fabric: companion-required は当面 false`）および `docs/ops/SERVER-DAY-SMOKE.md` L85（`未導入: アクションバー`）は旧スモーク手順書だが、将来参照時の混乱防止として適宜更新候補。
   - `fugu-command-hub/src/main/java/dev/fugu/hub/EarningGuideCatalog.java` L443（`バニラでもチャート＆最新NEWSが常時更新`）は今回非対象の Java ソース内ゲーム文言。`B-200` 統合後または今後の文言整理時に整合検討可。

---

## 7. R2 追補監査結果

- **追補監査日**: 2026-12-06
- **最終判定**: **PASS（無条件 GO）**
- **残存指摘件数**: **P0: 0 件 / P1: 0 件 / P2: 0 件**（R1 の P2-1 / P2-2 は完全解消。P2-3 は対象外・参考メモのみ）

### R2 検証チェック表

| 確認項目 | 検証結果 | 実測根拠 |
|---|---|---|
| **P2-1 解消（`docs/STATUS.md` L50）** | **PASS（解消済み）** | `（検証実行後に確定）` が確定実績（31 スイート 125 件 PASS・HTML 3 ページ・SHA-256 一致・禁止対象差分 0・独立パトロール R1→R2 PASS）および 4 資料リンク（`計画`/`設計`/`パトロール`/`検証`）へ差し替え済み。内容サマリーもプレイヤー向け案内 6 本（`fugu/slot.html` 含む）へ整合、過去完了行 `B-169`〜`B-196` は未改変 |
| **P2-2 解消（`distribution/patchnotes-site/fugu/slot.html` L187-189）** | **PASS（解消済み）** | L187「Companion を入れていると」→「座っているあいだ、Companion により」、L189「クライアントが古い・未導入なら」→「コマンドから確認する場合は」へ解消。Python `HTMLParser` 検証 `unclosed=[]` / `errors=[]`、UTF-8（BOM なし・CRLF・置換文字 0）、内部用語・未導入語句漏洩 **0 件** |
| **検証レポート数値・記述照合（`2026-12-06-T-COMPANION-REQUIRED-DOCS-verification.md`）** | **PASS（実測一致）** | 本 worktree 専用ビルド出力 `%LOCALAPPDATA%\Temp\fugu-build\t-companion-required-doc-b6257dee` の JUnit XML を直接集計し、`fugu-companion-bridge` **6 スイート 24/24 PASS**（0 fail / 0 err / 0 skip）、`fugu-core-plugin` **25 スイート 101 件**（0 fail / 0 err / 既知環境依存 skip 1：`PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent()`）、合計 **31 スイート 125 件** が記載と完全一致することを確認。`gradle-test.log` も両 `:test` タスク実行および `BUILD SUCCESSFUL in 43s`（`25 actionable tasks: 25 executed`）を確認。全 13 ファイル網羅・ゲーム内実機検証の対象外明記・安全保護規律の記載も正確 |
| **禁止対象非接触の継続確認** | **PASS（差分 0）** | `git status -s` は計画対象 13 ファイル＋本タスク計画/設計/ログ/監査 5 ファイルのみ。`pins.json`・`out/`・`payload/`・`latest.json`・Java ソース・`config.yml`・`FuguGachaTickets.zip`・過去アーカイブ・過去バッチ完了行の変更はいずれも **0 件** |

> 補足: 最終クローズ手順で `docs/batches/T-COMPANION-REQUIRED-DOCS.md` を `CLOSED PASS` 化する際、完了条件チェックボックスの反映（および L52 の「5 ファイル」→「6 ファイル」整合）を併せて実施すれば完了。

# B-221 G2B 配布ピン更新 検証証跡

## メタデータ

| 項目 | 値 |
|---|---|
| **ゲート** | `G2B`（配布ピン 5 種更新・公開なし。親計画 §5.1「G2B 配布ピン更新（独立）」） |
| **承認** | 2026-12-18 本会話でユーザーが G2B 更新を明示許可（「承認必要なやつやろう」）。**G2C 外部公開・G4 本番配備は含まない** |
| **実施日時 (UTC / JST)** | 隔離生成 `2026-12-18T13:12:13Z`–`13:12:14Z`（`22:12:13–22:12:14 JST`）、指揮官検証・テストは同日 |
| **基準 main** | `fb1f0cdf1a1943cfe30153b58db78e6bb673adb2`（専用ブランチ `feat/b221-g2b-pins`、worktree `wt-b221-infra-impl`） |
| **凍結原本** | `B-221-IMPL-INFRA-FOUNDATION.md` SHA-256 `45ACEC48947968DB08530E379E4ACE1873F79BC8153E6272D075FBDCEC2F4484`／`INFRASTRUCTURE-MASTER-PLAN.md` SHA-256 `764920A51091F5788AC407DDD0BEE657D8BEF0A08A16168F2FA15412BEA85246`（不変・読取のみ） |
| **公式隔離候補** | `<TempOpencode>\b221-g2b\official-1.0.6`（隔離ビルド・隔離 installer 生成先。公開先・リポジトリ 4 ツリーへの書込みなし） |
| **ローカル退避先（非公開）** | `<LocalAppData>\fugu-release-staging\B-221-G2B\1.0.6`（候補の `.zip` / `.mrpack` / Companion JAR と `SHA256SUMS.txt` を保持。公開先ではない） |
| **実装担当** | `meta/muse-ember-1.1#max`（隔離生成・5 種反映・packwiz canonical LF 補正） |

---

## 1. 更新内容（5 種・許可ファイルのみ）

生成値（公式隔離候補の実測）:

| 項目 | 値 |
|---|---|
| `installerVersion` | `1.0.6` |
| `packVersion` | `0.1.6-S9` |
| Companion | `FuguCompanion-0.1.6-S9.jar` / SHA-256 `d36fd49baa7d5007ffc0005b024a392666ad113cdfcac484afae8a4272ca913f` / size `16,809,104` bytes |
| インストーラ ZIP | `FuguClientInstaller-1.0.6.zip` / SHA-256 `afe1ab673f7a1392d55fdc619a0afbe4e183d4925cd21b3397f6af544a2ffa9d` / size `19,782,841` bytes |
| `.mrpack` | `Fugu-0.1.6-S9.mrpack` / SHA-256 `9dff55e99ff83eec4e94ab918fd03984dab2fac8f5bd103f8069e659e416ad7c` / size `16,708,069` bytes |
| 時刻 | `builtAt=2026-12-18T13:12:13Z`、`updatedAt=releasedAt=2026-12-18T13:12:14Z` |
| リリース注記 | `起動中の Minecraft / ランチャーを強制終了してから更新`（UTF-8・1.0.5 と同じ標準文） |
| 隔離ビルド JAR | `<iso>\build-root\fugu-companion-fabric\libs\FuguCompanion-0.1.6-S9.jar`（現行 main の `:fugu-companion-fabric:jar` を新規隔離ビルド） |

更新ファイル:
- `distribution/client-installer/pins.json` — `packVersion=0.1.6-S9`、`companion.filename=FuguCompanion-0.1.6-S9.jar`（他キー不変）
- `distribution/client-installer/installer-manifest.json` — `installerVersion=1.0.6`、`packVersion=0.1.6-S9`、`companion.filename/sha256`、`builtAt`
- `distribution/client-installer/version.json` — `installerVersion=1.0.6`、`updatedAt`
- `distribution/client-installer/releases.json` — 先頭に 1.0.6 エントリ追加。既存 1.0.5〜1.0.0 の 6 エントリは `HEAD` と完全一致で保持
- `distribution/packwiz/index.toml` / `pack.toml` / `mods/fugu-companion.pw.toml`（`mods/fabric-api.pw.toml` は内容不変）

### packwiz canonical LF 補正

生成スクリプトの TOML は Windows PowerShell 由来の CRLF で出力されるが、Git は `core.autocrlf=true` で LF blob として保存するため、既存リポジトリ同様に canonical LF バイト基準でハッシュ連鎖を再計算して保存した（JSON 4 種は隔離生成物と byte 一致のまま）。

| ファイル（LF バイト） | SHA-256 |
|---|---|
| `mods/fabric-api.pw.toml`（297 bytes、HEAD blob と同一内容） | `bb9b99decad4732cb12f4a0505ce71a0f66969ce5fe512f7c7d4fd76bdf18e8d` |
| `mods/fugu-companion.pw.toml`（189 bytes） | `91f945db34b81f42995bd7738ebaee6a11e1bf509047870feafd938aa039017e` |
| `index.toml`（263 bytes。fabric-api / fugu-companion の LF SHA を記載） | `8e239f68859dccb561beccea61ad5c40913dadaf57ef5c4b17e349aabf18de28` |
| `pack.toml`（344 bytes。index.toml の LF SHA を記載、`version = "0.1.6-S9"`） | `57c8bb7261034d04e0e8013436c4229e7b30d8e90681ac819a566087e295d38e` |

`fugu-companion.pw.toml` の内容は filename `FuguCompanion-0.1.6-S9.jar`、hash は実 JAR SHA-256 `d36fd49baa…913f`。

---

## 2. 指揮官独立検証

Node によるディスク上実測（書き換えなし）:

- 実ビルド JAR SHA-256 = `installer-manifest.json.companion.sha256` = `fugu-companion.pw.toml` の hash
- 実 ZIP SHA-256 / size = `releases.json[0].sha256` / `sizeBytes`、`downloadName=FuguClientInstaller-1.0.6.zip`、`notes` は UTF-8 で上記標準文とコードポイント一致
- `releases.json` の過去 6 エントリは `git show HEAD:distribution/client-installer/releases.json` と完全一致
- `pins.json` / `installer-manifest.json` / `version.json` の版・filename・fabricApi SHA が相互一致
- packwiz 4 TOML は CR なし・BOM なしの LF。fabric-api・fugu-companion の LF SHA が `index.toml` の記載と一致、`index.toml` の LF SHA が `pack.toml` と一致
- `git diff --name-only -- distribution/patchnotes-site distribution/client-installer/payload` は空（公開先・payload 無変更）
- `distribution/patchnotes-site/**` の `latest.json` は 1.0.5 のまま（G2C 未実施）
- 隔離候補 ZIP/JAR/mrpack はリポジトリへ未追跡・未コピー。非公開のローカル staging（`<LocalAppData>\fugu-release-staging\B-221-G2B\1.0.6`）へ `.zip` / `.mrpack` / Companion JAR と `SHA256SUMS.txt` を退避し、実 SHA-256 を `releases.json` / manifest と再照合済み（Temp 消去後も G2C で同一成果物を利用可能）
- 同版異物拒否: 現在のリポジトリ状態で `-InstallerVersion 1.0.6 -OutputBaseDir <隔離>` は `VERSION_ARTIFACT_MISMATCH` で拒否されることを独立パトロール（Patrol-2 / Patrol-4）が実測

---

## 3. テスト結果

| テスト | 結果 | 備考 |
|---|---|---|
| `node distribution/scripts/test-b221c-installer.mjs` | **All 15 tests passed（exit 0）** | 隔離 installer・同版異物拒否・4 ツリー無変更・ハーネス検証 |
| `node distribution/scripts/test-stage-epoch-rollback.mjs` | **ALL 36 TESTS PASSED（exit 0）** | 他セッションの昇格済み Java プロセス終了後に再実行して全件 PASS（初回実行時は環境依存で test 24 が停止したが、G2B 差分は JSON/TOML のみでスクリプト非変更） |

- G2B で変更したのは配布メタデータ（JSON/TOML）のみで、スクリプト・Java・ビルド設定は非変更。
- テスト実行による追跡ファイルへの副作用なし。

---

## 4. 非対象・境界・残存 P2 観察

- `distribution/patchnotes-site/**`（`downloads/`・`client/latest.json`）、DNS/Cloudflare/実トンネル、Jukebox 外部公開、本番 `Desktop\26.2 - コピー`、`slot-1`、OS タスク登録、FW、外部通知、実バックアップ退避先、クラウド同期はいずれも未接触・未変更（**G2C/G4 の項目別承認待ち**）。
- 凍結原本 2 本は不変。`pins.json` 等 5 種以外の既存リポジトリファイルは未変更（計画書・監査文書を除く）。
- **残存非ブロッキング P2（R1 パトロール記録）**:
  1. `core.autocrlf=true` のため将来 checkout 時に packwiz TOML が CRLF になり、記録済み canonical LF ハッシュと作業ツリー実ファイルが食い違う（HEAD 時点からの既存構造。G2B の許可範囲外なので `.gitattributes`・スクリプト LF 出力化は将来課題）。
  2. ZIP 内 manifest/JSON は CRLF、Git blob は LF 正規化（JSON パース消費者前提で実害なし）。
  3. 公開先 `patchnotes-site/client/latest.json` は 1.0.5 のままで G2B の想定状態（G2C で同一 1.0.6 ZIP を公開する）。
  4. `fabric-api.pw.toml` は `git status` 上 M 表示になるが内容差分ゼロ（blob `412475af…` 不変）。
- 独立パトロール: [2026-12-18-B-221-g2b-patrol.md](2026-12-18-B-221-g2b-patrol.md)（R1 全 4 体 PASS・P0=0 / P1=0）。

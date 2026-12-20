# B-315 設計メモ — Web 運営コンソール監視対象拡張（slot-1 / beta）＆ start.bat バックグラウンド自動起動連動

- **作成**: 2026-12-20
- **バッチ**: `B-315`
- **状態**: 計画（初回監査指摘 P1×2・P2×4・P3×3 全件反映済み → 再監査提出）
- **作業ブランチ / worktree**: `feat/b315-console-targets-autostart` / `C:\Users\12100f\.local\share\opencode\worktree\fbc582\b314-console-targets-autostart`（※ worktree 作成直後に別セッションが `B-314` を登録したため、本バッチは `B-315`・ブランチ `feat/b315-console-targets-autostart` に繰り上げ済み）
- **レーン ID**: `ses_d73665bddffeP0LJEzmlILecty`
- **担当モジュール**: `distribution`（`distribution/server-console/**`・`distribution/scripts/start-server-console.ps1`・新規 `start-server-console-detached.ps1`・新規 `configure-console-target.ps1`・新規 `test-b315-console-autostart.ps1`・`stage-beta-26.2.ps1`。**`stage-prod-26.2.ps1` は未接触**。並列稼働中 `B-304`/`B-237`/`B-313`/`B-314` の編集ファイルと重複ゼロ・2026-12-20 質問ツールでユーザー事前確認済み）、`docs`（計画書・本設計メモ・監査/検証/Visual QA・`docs/ops/SERVER-CONSOLE.md`）
- **関連正本**: [B-315 計画書](../batches/B-315-CONSOLE-TARGETS-AND-AUTOSTART.md) / [計画監査記録](2026-12-20-B-315-plan-audit.md) / [SERVER-CONSOLE.md](../ops/SERVER-CONSOLE.md) / [ENVIRONMENTS-AND-RELEASE-FLOW.md](../ops/ENVIRONMENTS-AND-RELEASE-FLOW.md) / [B-282 設計メモ](2026-12-19-B-282-server-admin-console-design.md) / [B-293 設計メモ](2026-12-19-B-293-console-system-metrics-design.md) / [B-299 計画書](../batches/B-299-CONSOLE-METRICS-UI-SIMPLIFY.md)

---

## §0. ユーザー確定仕様（2026-12-20 質問ツール回答）

| 論点 | 確定した仕様 |
|---|---|
| 監視対象と反映先 | **検証 3 枠（`slot-1` / `slot-2` / `slot-3`）＋ベータ（`beta` = `C:\Users\12100f\Desktop\26.2 beta`）に対応**（並列他セッションとファイル非重複の専用 worktree 作業も同質問で承認済み）。`stage-beta-26.2.ps1` 更新に加え、Stage 3 として実 `Desktop\26.2 beta` と `Desktop\26.2`（`slot-1`）にもデータ保全差分反映を行う。**本番 `C:\Users\12100f\Desktop\26.2 - コピー` および本番連動 `stage-prod-26.2.ps1` は一切未接触（本番ターゲットは `TARGET_REFUSED` 維持）** |
| `start.bat` 起動時の連動動作 | **バックグラウンド起動のみ**。人間が直接起動する `slot-1`（`Desktop\26.2`）および `beta`（`Desktop\26.2 beta`）の `start.bat`（および `start.ps1`）を立ち上げたら Web コンソールを最小化ウィンドウで裏起動し、**ブラウザタブは自動で開かない**（起動済みなら二重起動しない。AI 自動検証専用スロット `slot-2` / `slot-3` の `start.bat` には自動起動フックを入れず他レーン検証への常駐・reap 干渉をゼロにする。UAC が必要な LibreHardwareMonitor は任意手動起動のまま） |
| `26.2 beta` の TPS/MSPT 表示（RCON） | **RCON 有効化＋Windows Firewall 外部遮断**。CSPRNG 強パスワード（32 バイト＝64 hex 文字・秘密値非出力）＋専用ポート `25578` で `enable-rcon=true` を設定し、Windows Firewall に TCP `25578` の外部受信ブロック規則 `Fugu Console Beta RCON 25578 Block`（UAC 承認済み）を追加する |

---

## §1. ターゲット拡張契約（`distribution/server-console/lib/target.mjs`）

### 1.1 許可ターゲットと定義

```js
export const ALLOWED_TARGETS = Object.freeze(['slot-1', 'slot-2', 'slot-3', 'beta']);

export const SLOT_DEFS = Object.freeze({
  'slot-1': Object.freeze({ serverPort: 1123, rconPort: 25575 }),
  'slot-2': Object.freeze({ serverPort: 1124, rconPort: 25576 }),
  'slot-3': Object.freeze({ serverPort: 1125, rconPort: 25577 }),
});
```

| `--target` | `coordManaged` | `restartSupported` | 実体パス解決（テスト用一時フォルダ限定 env 上書き → 既定） | `server.properties` 検証 | コンソール既定ポート（PS ラッパー用） |
|---|---|---|---|---|---|
| `slot-1` | `true` | `false` | `env.FUGU_CONSOLE_SLOT1_DIR`（一時フォルダ子孫限定） → `path.join(env.USERPROFILE \|\| 'C:\\Users\\12100f', 'Desktop', '26.2')` | `coordStatus.slots['slot-1']` 一致＋`server-port === 1123` ＆ `rcon.port === 25575` | `8901` |
| `slot-2` | `true` | `true` | `env.FUGU_VERIFY_SLOTS_ROOT` → `%LOCALAPPDATA%\fugu-verify\slot-2`（従来不変） | `coordStatus.slots['slot-2']` 一致＋`server-port === 1124` ＆ `rcon.port === 25576` | `8899` |
| `slot-3` | `true` | `true` | `env.FUGU_VERIFY_SLOTS_ROOT` → `%LOCALAPPDATA%\fugu-verify\slot-3`（従来不変） | `coordStatus.slots['slot-3']` 一致＋`server-port === 1125` ＆ `rcon.port === 25577` | `8900` |
| `beta` | `false` | `false` | `env.FUGU_CONSOLE_BETA_DIR`（一時フォルダ子孫限定） → `path.join(env.USERPROFILE \|\| 'C:\\Users\\12100f', 'Desktop', '26.2 beta')` | `coordStatus` 照合なし。`server-port` が `1..65535` 整数必須。`enable-rcon=true` 時は `rcon.port` が `1..65535` 整数かつ `rcon.port !== serverPort` 必須。`enable-rcon` が `true` 以外で `rcon.port` 未設定/空なら `rconPort: null`（記載がある場合は `1..65535` 整数かつ `!== serverPort` 必須） | `8902` |

- **後方互換**: `server.mjs` の CLI `parseArgs` における `--port` 省略時既定値は従来どおり `8899` を維持する（既存単体テスト互換）。ターゲット別ポート（`8899` / `8900` / `8901` / `8902`）は PowerShell 起動ラッパー（`start-server-console.ps1` / `start-server-console-detached.ps1`）で `-Port` 未指定時に適用する。

### 1.2 前方一致取り違え防止・本番別名パス絶対拒否（多層防御）

1. **許可トークン厳格一致**: `ALLOWED_TARGETS.includes(rawTarget)` 以外（`'prod'`, `'production'`, `'26.2 - コピー'`, `'SLOT-1'`, `'BETA'`, 任意パス文字列, `..`, 空, null/数値）は `coord` 呼び出し前に即 `TARGET_REFUSED`。
2. **シンボリックリンク・ジャンクション拒否**: 候補ディレクトリに対し `fs.lstatSync(candidate)` が `isSymbolicLink()` なら `TARGET_REFUSED`。さらに `parentReal = realpathSync(path.dirname(candidate))` と `candidateReal = realpathSync(candidate)` を比較し、`normalizeForCompare(candidateReal) === normalizeForCompare(path.join(parentReal, path.basename(candidate)))` が成立しない場合（末端ジャンクション・リパースポイント）も `TARGET_REFUSED`。
3. **テスト用 env 上書きの一時フォルダ境界制限（P1-1 / P2-1 対応）**:
   - `env.FUGU_CONSOLE_SLOT1_DIR` および `env.FUGU_CONSOLE_BETA_DIR` が指定された場合、解決後の `candidateReal` が許可済み一時ルート（`os.tmpdir()` / `env.TEMP` / `env.TMP` / `path.join(env.LOCALAPPDATA, 'Temp')` の各 `realpathSync`）の **厳密な子孫ディレクトリ** でなければ即 `TARGET_REFUSED` とする。
   - 子孫判定には文字列 `startsWith` を使わず、`isStrictDescendantPath(childReal, baseReal)` として ① `path.relative(baseReal, childReal)` が非空・`'..'` で始まらない（`rel !== '..' && !rel.startsWith('..' + path.sep)`）・`!path.isAbsolute(rel)` であること、かつ ② `childReal` から `path.dirname` で親ディレクトリをルートまで順にたどり `normalizeForCompare(parent) === normalizeForCompare(baseReal)` に到達すること、の二重確認を行う（`Temp\opencode-evil` のような区切り文字境界外パスを完全排除）。
4. **本番フォルダのファイル ID（`dev`＋`ino`）＆パス拒否（P1-1 対応）**:
   - パス文字列比較（末尾名 `'26.2 - コピー'` 大小無視、`path.join(userProfile, 'Desktop', '26.2 - コピー')` および `'C:\\Users\\12100f\\Desktop\\26.2 - コピー'` の正規化完全一致）に加え、本番パス候補が実在する場合は `fs.statSync(prodCandidate, { bigint: true })` と `fs.statSync(candidateReal, { bigint: true })` の 64-bit `(dev, ino)`（`ino !== 0n`）を比較し、一致した場合は `subst` ドライブ・8.3 短縮名・別名経路であっても確実に **`TARGET_REFUSED`** で拒否する。
5. **ターゲット間クロス衝突拒否**: `beta` の解決先が `slot-1` / `slot-2` / `slot-3`（パス一致または `statSync` BigInt `dev`/`ino` 一致）と重なる場合、または `slot-1` の解決先が `beta` / `slot-2` / `slot-3` と重なる場合は `TARGET_REFUSED`。
6. **`assertTargetMatchesCoord(target, coordStatus)`**:
   - `target.slot === 'beta'` のときは `coordStatus` を参照せず（`null` でも成功）、`target.path` 実在・非 symlink・非本番（`dev`/`ino` 含む）・クロス衝突なし・`server.properties` のポート条件を検証して `true` を返す。
   - `slot-1` / `slot-2` / `slot-3` は従来どおり `coordStatus`＋`server.properties` を検証する。

---

## §2. コンソール本体・アクション・UI・稼働ポインタ契約

### 2.1 `server.mjs` と `coord` 呼び出し頻度制御（`beta` 非接触・`slot-1` reap 抑制）

- `startConsoleServer` 冒頭で `!ALLOWED_TARGETS.includes(slotArg)` なら `coordCache` を呼ばず `TARGET_REFUSED`。
- `slotArg === 'beta'`（`coordManaged: false`）のとき:
  - 起動時に `coordCache.get({ force: true })` を呼ばない（`coordStatus = null`）。
  - `createStateCollector` に渡す `getCoordStatus` は `async () => null` とする。これにより `beta` 監視中は `fugu-coord.ps1 status -Json` が **1 回も実行されず**、台帳 reap 書き込みも 0 回となる。
- `slot-1` / `slot-2` / `slot-3`（`coordManaged: true`）のとき（P2-3 対応）:
  - **バックグラウンド待機中（ブラウザ未接続＝SSE クライアント 0 本かつ `/api/state` アクセスなし）**: `http-router.mjs` の `sharedStateInterval` は停止状態のままであるため、起動時の 1 回を除き `fugu-coord.ps1 status -Json` は **0 回**（reap 書き込みゼロ）である。これを単体テストでも検証する。
  - **ブラウザ閲覧中**: `slot-1`（常駐利用が想定される人間用スロット）では `coordCache` および `stateCollector` の `coordCacheMs` TTL を **60,000ms（60 秒）** に設定し（`slot-2`/`slot-3` は従来どおり 30,000ms）、台帳 reap 頻度を抑制する（変更系アクション `prepare`/`execute` 時は従来どおり `force: true` で最新状態を確認する）。

### 2.2 稼働中インスタンスポインタ（`%LOCALAPPDATA%\fugu-console\active-<slot>.json`）

バックグラウンド起動（`--open` なし）されたコンソールへ後からワンコマンド（`start-server-console.ps1 -Target beta -Open` 等）で安全にブラウザ接続し、かつ二重起動を防ぐため、`dataDir` 直下に稼働ポインタを置く。

- **保護境界（P3-1 対応）**: Windows では POSIX `mode: 0o600` は権限強制力を持たないため、保存先を現在ユーザーの `%LOCALAPPDATA%\fugu-console\`（Windows NTFS 継承 ACL により当該ユーザー・`SYSTEM`・`Administrators` のみアクセス可、git 管理外・サーバーフォルダ外・ステージング対象外）に限定することでアクセス境界を担保する。
- **書き込みタイミング・原子性（P3-1 対応）**: `http.listen(requestedPort, '127.0.0.1')` 成功直後のみ、`active-${target.slot}.json.tmp.${process.pid}.${randHex}` を書いてから `fs.renameSync` で置換する。Windows 特有の一時的な `EPERM` / `EACCES` に対しては最大 3 回（20ms 間隔）リトライし、それでも失敗した場合は tmp ファイルを消して握り潰す（起動自体は失敗させず、既存ファイルの誤削除もしない）。
- **JSON 形式**: `{ slot, targetPath, port, pid, startedAt, url }`。
- **削除タイミング（所有権確認付き）**: `close()` 内（および CLI 直接実行 `isDirectRun()` 時の `process.once('exit')` 同期ハンドラ）で `active-${target.slot}.json` を読み、`parsed.pid === process.pid && parsed.startedAt === startedAt` が一致するときのみ `fs.unlinkSync` する。
- **読み取り時の 4 条件検証（PowerShell ラッパー側）**:
  1. 通常ファイル（`ReparsePoint` 属性なし）。
  2. `slot === $Target`（かつ `-Port` 明示指定時は `port === $Port`）であり、`url` が厳格正規表現 `^http://127\.0\.0\.1:(\d+)/\?token=([A-Za-z0-9_-]{16,128})$` に完全一致しポート番号が `port` と一致すること（任意 URL / コマンド注入を完全遮断）。
  3. `Get-Process -Id $pid` で `node` プロセスが生存していること。
  4. `GET http://127.0.0.1:<port>/api/meta`（`X-Fugu-Console-Token` ヘッダ付き・Timeout 2 秒）が HTTP `200` かつ `tool === 'fugu-server-console'` かつ `target.slot === $Target` を返すこと。
  - トークン付き URL は標準出力へ再印字しない。

### 2.3 `lib/actions.mjs` の安全制御

- `SLOT_DEFAULT_PORTS` に `'slot-1': { serverPort: 1123, rconPort: 25575 }` を追加。
- フラグ判定:
  - `isCoordManaged = targetObj.coordManaged !== false && slot !== 'beta'`
  - `isRestartSupported = targetObj.restartSupported !== false && slot !== 'slot-1' && slot !== 'beta'`
- **`server-restart` の Fail-Closed 無効化（`slot-1` / `beta`）**:
  - `start-all.ps1` は `slot-2` / `slot-3` 専用であり `slot-1` と `beta` を起動拒否するため、`!isRestartSupported` のときは `syncUnavailableReason` と `precheck` の先頭（`coordOwner` / RCON 判定より前）で `ACTION_UNAVAILABLE`（理由: `'この対象環境ではコンソールからの自動再起動に対応していません（start.bat で手動再起動してください）'`）として拒否し、絶対に RCON `stop` を送らない。
- **変更系 RCON アクション（`fugu-reload` / `pack-reload`）**:
  - 全ターゲットで `--coord-owner` 必須（未指定時は `OWNER_REQUIRED`）および 2 段階確認トークンを維持。
  - `isCoordManaged === true`（`slot-1` / `slot-2` / `slot-3`）: 従来どおり `fugu-coord.ps1` の空き確認・`acquire`・`finally release`。
  - `isCoordManaged === false`（`beta`）: `fugu-coord.ps1` を呼ばず（`leaseId: null, leaseAcquired: false, leaseReleased: false`）、確認トークン消費後に RCON 実行＋監査ログ記録を行う。

### 2.4 `lib/server-state.mjs`・`lib/http-router.mjs`・`web/app.js`

- `server-state.mjs`: `target?.coordManaged === false` のときは `fetchCoordRaw()` を呼ばず `coord: null` とする。
- `http-router.mjs`: `/api/meta` の `target` に `coordManaged: target?.coordManaged !== false` と `restartSupported: target?.restartSupported !== false` を追加（既存の `slot`, `path` は不変）。
- `web/app.js`: 概要タブの「スロット予約・所有権」カードで、`!coord` かつ `(metaData && metaData.target && (metaData.target.coordManaged === false || metaData.target.slot === 'beta'))` の場合は `kvRow('予約台帳', '対象外（ベータ環境）')` を表示する。HTML ID 58 個・CSP・禁止 API 0 件は完全維持。

---

## §3. `start.bat` / `start.ps1` バックグラウンド自動起動＆RCON 構成スクリプト契約

### 3.1 `stage-prod-26.2.ps1` 非変更と自動起動対象の明確化（P1-2 対応）

- **`stage-prod-26.2.ps1` は一切変更しない**:
  - 本番 `Desktop\26.2 - コピー` 再ステージ時にコンソール起動フックが一切混入しないことを構造的に保証する。
  - AI 自動検証専用スロット `slot-2` / `slot-3`（および `live-test.ps1` / `real-client-test.ps1` / `start-all.ps1`）にも自動起動フックを入れないため、AI 検証実行時に常駐 `node` が残ったり `coord status` reap が他レーンと競合したりすることが一切起きない。
- **`start.bat` / `start.ps1` 連動の自動起動対象は人間が直接起動する `slot-1`（`Desktop\26.2`）と `beta`（`Desktop\26.2 beta`）の 2 環境に限定する**:
  - `beta` 用テンプレート: `stage-beta-26.2.ps1` の生成 `start.bat` / `start.ps1` に埋め込む（同梱ファイル総数 543 件・`fugu-beta-stage.json` `fileCount=542`・プラグイン 100 JAR は完全不変）。
  - 既存実環境（Stage 3 の `Desktop\26.2 beta` と `Desktop\26.2`）: `configure-console-target.ps1` で冪等注入する。
  - `start-server-console-detached.ps1 -ServerDir <dir>` 側でも、自動起動を許可するディレクトリを **`slot-1` と `beta` のみ** とし、`slot-2` / `slot-3` / 一時フォルダ / 本番フォルダが `-ServerDir` に渡された場合は `skipped`（`exit 0`）とする（※手動で `-Target slot-2` / `-Target slot-3` を明示指定したときのみ `slot-2` / `slot-3` を起動可）。さらに全自動化経路向けに `FUGU_SKIP_SERVER_CONSOLE=1` での即時スキップ（`exit 0`）を備える。

### 3.2 純粋 7-bit ASCII フックとリポジトリ解決

- `start.bat` / `start.ps1` に埋め込むフックは **100% 純粋 7-bit ASCII（`<= 0x7F`）**:
  1. `FUGU_SKIP_SERVER_CONSOLE=1` なら即スキップ。
  2. `start.bat` では `set "FUGU_CONSOLE_SERVER_DIR=%~dp0"` で環境変数へ格納してから PowerShell を呼ぶ（末尾 `\` エスケープ破損・空白・特殊文字を回避）。
  3. PowerShell 側で `$env:FUGU_CONSOLE_REPO_ROOT` → 無ければ `Join-Path $env:USERPROFILE ('Desktop\' + (-join @([char]0x3058,[char]0x3055,[char]0x304F)))` の順で `distribution\scripts\start-server-console-detached.ps1` を探索し、存在すれば `& $s -ServerDir $env:FUGU_CONSOLE_SERVER_DIR` を実行する。
  4. スクリプト不在・例外・ポート使用中時も `WARN:` 出力のみで **Paper 本体の起動は絶対に止めない**。

### 3.3 `distribution/scripts/start-server-console-detached.ps1`（新規・純粋 7-bit ASCII・PS 5.1）

- 引数: `[string]$ServerDir = ''`, `[string]$Target = ''`, `[int]$Port = 0`, `[string]$CoordOwner = 'user'`, `[switch]$Open`, `[string]$DataDir = ''`。
- `$env:FUGU_SKIP_SERVER_CONSOLE -eq '1'` 時は即 `skipped (FUGU_SKIP_SERVER_CONSOLE=1)` で `exit 0`。
- `-ServerDir` 指定時:
  - `-LiteralPath` 実在・非 reparse point・`Resolve-FuguRealPath` 正規化フルパス完全一致（および本番ファイル ID 除外）で **`slot-1` または `beta`**（一時フォルダ子孫限定の `FUGU_CONSOLE_SLOT1_DIR` / `FUGU_CONSOLE_BETA_DIR` 上書き対応）のみを自動起動対象として解決する。
  - それ以外（Stage 2 一時コピー `%LOCALAPPDATA%\Temp\opencode\...`、`slot-2`、`slot-3`、本番 `26.2 - コピー`、未知パス）は `skipped (unregistered target dir)` として **`exit 0`** で終了する。
- `-Target` 明示指定時（手動呼び出し用）: `slot-1 | slot-2 | slot-3 | beta` を受け付ける。
- 二重起動防止・バックグラウンド起動:
  - §2.2 の 4 条件で稼働中コンソールを確認できれば新規起動せず（`-Open` 時のみ `Start-Process $validatedUrl`）`exit 0`。
  - ポート競合時は kill せず `WARN:` を出して `exit 0`。
  - 未起動時は `node.exe` を `-WorkingDirectory $consoleDir`（サーバーフォルダを CWD ロックしない）・`-WindowStyle Minimized`（`-Open` 無し時は `--open` を付けずブラウザ非表示）で起動し、最大 5 秒間稼働ポインタ生成と LISTEN を待機してトークン非出力で `exit 0`。

### 3.4 `distribution/scripts/start-server-console.ps1` 更新

- `-Target`: `[ValidateSet('slot-1', 'slot-2', 'slot-3', 'beta')]`、`-Port`: `[int]$Port = 0`（`0` 時は `8899`/`8900`/`8901`/`8902`）。
- `-Open` 指定時に §2.2 の 4 条件を満たす稼働中インスタンスがあれば `Start-Process $validatedUrl` で既存コンソールをブラウザ表示して `exit 0` する。

### 3.5 `distribution/scripts/configure-console-target.ps1`（新規・純粋 7-bit ASCII・PS 5.1）

- 引数: `-Target <path>`, `[switch]$AllowBeta`, `[switch]$AllowSlot1`, `[switch]$EnableLocalRcon`, `[int]$RconPort = 25578`, `[switch]$CheckOnly`。
- 保護ガード（Fail-Closed `exit 2`）:
  - リパースポイント拒否、本番 `26.2 - コピー`（パス一致および NTFS ファイル ID 同一性）無条件 `PRODUCTION_REFUSED`。
  - 実 `Desktop\26.2 beta` は `-AllowBeta` 必須、実 `Desktop\26.2` は `-AllowSlot1` 必須。その他は親ディレクトリ反復たどりで `%LOCALAPPDATA%\Temp\opencode` の厳密な子孫ディレクトリであることを確認できた一時検証ターゲットのみ許可（文字列前方一致は使わない：P2-1 対応）。
  - サーバー稼働中（`server-port` / `rcon.port` LISTEN または `<level-name>/session.lock` 排他保持中）での書込は `SERVER_RUNNING_REFUSED`。
- 冪等更新:
  1. `start.bat` / `start.ps1` の既存 JVM フラグ（`B-313` の `-Xms16G -Xmx16G` 等）・ゲート・`datapacks-seed` コピー行を一切変更せず、マーカー `REM BEGIN FUGU-SERVER-CONSOLE-AUTOSTART` .. `REM END FUGU-SERVER-CONSOLE-AUTOSTART`（PS1 は `# BEGIN ...`）で自動起動ブロックを Paper 起動行の直前に冪等挿入/更新する。
  2. `-EnableLocalRcon` 指定時: `server.properties` の他キーを保持したまま `enable-rcon=true`・`rcon.port=$RconPort` を設定し、既存強パスワード（24 文字以上・非プレースホルダ）が無ければ CSPRNG 32 バイト（64 hex 文字）の `rcon.password` を生成・保存する（秘密値は一切非出力）。

---

## §4. 並列レーン調整（`B-313` 共存手順）と 4 段階リリース手順

### 4.1 実装 3 レーン（ファイル完全非重複・`opencode-go/muse-ember-1.1#max`）

| レーン | 担当ファイル |
|---|---|
| **Lane A（Console Core & UI）** | `distribution/server-console/lib/target.mjs`, `lib/server-state.mjs`, `lib/actions.mjs`, `lib/http-router.mjs`, `server.mjs`, `web/app.js` |
| **Lane B（PowerShell Launchers & Beta Staging）** | `distribution/scripts/start-server-console.ps1`, `distribution/scripts/start-server-console-detached.ps1`（新規）, `distribution/scripts/configure-console-target.ps1`（新規）, `distribution/scripts/stage-beta-26.2.ps1` |
| **Lane C（Tests）** | `distribution/server-console/test/target.test.mjs`, `test/server.test.mjs`, `test/actions.test.mjs`, `test/server-state.test.mjs`, `test/web-behavior.test.mjs`, `test/ui-guard.test.mjs`, `distribution/scripts/test-b315-console-autostart.ps1`（新規） |
| **指揮官（Docs & Stage 1〜3 検証統括）** | `docs/batches/B-315-CONSOLE-TARGETS-AND-AUTOSTART.md`, `docs/audits/2026-12-20-B-315-*`, `docs/ops/SERVER-CONSOLE.md` |

### 4.2 `B-313`（`configure-beta-runtime.ps1`）との Stage 3 適用順・再適用手順（P2-4 対応）

- リポジトリ上の編集ファイルは `B-313` と完全非重複である。
- 実 `Desktop\26.2 beta` の `start.bat` / `start.ps1` / `server.properties` への Stage 3 反映時は、実行直前に `fugu-coord.ps1 status` で `B-313` レーンの状態を確認する:
  1. **推奨順（`B-313` Stage 3 → `B-315` Stage 3）**: `B-313` が完了済みであれば、`B-313` が書き出した `16G` Aikar G1GC 版 `start.bat` / `start.ps1` に対して `configure-console-target.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta" -AllowBeta -EnableLocalRcon -RconPort 25578` を適用する。`configure-console-target.ps1` は既存 JVM フラグを完全保持するため、`configure-beta-runtime.ps1 -CheckOnly` も `READY` のまま維持される。
  2. **`B-313` または `configure-beta-runtime.ps1` が後から再実行された場合の再適用手順**:
     - `configure-beta-runtime.ps1` は `server.properties` を行単位マージするため `enable-rcon=true` / `rcon.port=25578` / `rcon.password` はそのまま保持される。
     - `start.bat` / `start.ps1` は `configure-beta-runtime.ps1` 再実行時にテンプレートで上書きされるため、再実行後は `configure-console-target.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta" -AllowBeta -EnableLocalRcon -RconPort 25578` を 1 コマンド実行するだけで、秘密値も `16G` JVM フラグも維持したまま自動起動フックが冪等復元される。この再適用コマンドを `docs/ops/SERVER-CONSOLE.md` に明記する。

### 4.3 Stage 1 → Stage 2 → Stage 3 → Stage 4 進行順序

1. **Stage 1（検証環境で確認・問題解消）**:
   - `node --check` 全件、Node 単体テスト全件 3 回連続 PASS（`FUGU_COORD_REAL_STATUS_TEST=1` 含む）、opt-in `FUGU_METRICS_REAL_TEST=1` 1 回 PASS、`test-b315-console-autostart.ps1` PASS、既存 `test-b243d2-beta-stage2.ps1` / `test-b243c6-beta-unification.ps1` PASS。
   - `slot-2` 予約リースで Paper＋バックグラウンド起動（ブラウザ非オープン確認）＋RCON TPS/MSPT＋`-Open` 既存接続を実測し、一時 `beta` フィクスチャ／`slot-2` 画面を Chrome headless（1440px/800px、302 後トークン非露出）で撮影 → Visual QA PASS → Paper 停止・コンソール停止・`slot-2` SHA-256 完全復元・リース解放。
2. **Stage 2（ベータステージング束の一時出力検証 — P2-2 / P3-2 対応）**:
   - `%LOCALAPPDATA%\Temp\opencode\b315-stage2-*` へ一時出力（または `stage-beta-26.2.ps1 -SkipBuild` 検証）し、① 同梱ファイル数が **実ファイル 543 件 / `fugu-beta-stage.json` `fileCount=542` / プラグイン 100 JAR 不変** であること、② 生成 `start.bat` / `start.ps1` が純粋 7-bit ASCII かつ必須トークンを持つこと、③ **`FUGU_CONSOLE_REPO_ROOT=<worktree>` 指定で一時コピーの自動起動フックを実走させ `start-server-console-detached.ps1` が `skipped (unregistered target dir)` `exit 0` を返す経路** と **`FUGU_CONSOLE_REPO_ROOT=<不在パス>` 指定でスクリプト不在でも `exit 0` で通過する経路** の両方を確認し、一時出力を破棄する（実ベータ・`client-installer/` 未接触）。
   - 独立パトロール 4 体（`muse-ember-1.1#max` × 3 ＋ `subq-savant-1.4-free#max` × 1、Read-Only）全員 `P0=0 / P1=0` → `merge` リース経由で `main` 統合。
3. **Stage 3（実 `Desktop\26.2 beta`・`Desktop\26.2` 差分反映＋FW 遮断規則）**:
   - `fugu-coord.ps1 status` で `B-313` 状態を確認し §4.2 に従い非競合で実施。
   - UAC 昇格で Windows Firewall `Fugu Console Beta RCON 25578 Block`（Inbound / TCP 25578 / Block / Profile Any / Enabled True）を追加・検証。
   - `%LOCALAPPDATA%\fugu-beta-backups\pre-b315-<timestamp>\` へ変更対象ファイルを SHA-256 退避後、`configure-console-target.ps1` で実 `Desktop\26.2 beta`（未起動クリーン維持・RCON 25578 設定）と実 `Desktop\26.2`（停止確認後・自動起動フック追加）へ差分適用し `-CheckOnly` `READY` を確認。
4. **Stage 4（本番 `Desktop\26.2 - コピー`）**: 完全待機・一切未接触。

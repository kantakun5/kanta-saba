# 複数セッション並列運用ガイド

更新: 2026-12-05  
関連仕様: [T-PARALLEL-COORD](../batches/T-PARALLEL-COORD.md) / 正本ルール: [AGENTS.md](../../AGENTS.md)

複数の AI セッションを同時に走らせても、Gradle ビルド出力・2-Bot 検証サーバー・実クライアントテスト・`main` マージがぶつからないようにする運用ガイドです。

---

## 1. ズボラ運用クイックガイド（人間がやること）

基本は **「複数のチャット／セッションにそのままタスクを投げるだけ」** です。

1. 各 AI セッションは起動直後に `fugu-coord.ps1 status` と `check-main-clean` を自動実行します。
2. 他セッションが動いているか `main` に未コミット作業があれば、AI が **自分で専用 worktree＋専用ブランチに避難** します（担当モジュールが被るときだけ確認します）。
3. ビルド出力先（`<LOCALAPPDATA>\Temp\fugu-build\<slug>-<hash8>`）は worktree ごとに自動分離されるため、同時ビルドしても jar が混ざりません。
4. `live-test.ps1`（既定 `-Target auto`）および `stage-prod-26.2.ps1 -Target auto` は自動で空きスロット（`slot-2` → `slot-3` → `slot-1`）を予約キュー経由で確保してテストし、終わったら自動解放します（`stage-prod-26.2.ps1` は無指定時、後方互換のため `C:\Users\12100f\Desktop\26.2` = `slot-1` が対象です）。
5. あなたがやるのは **「結果報告を見る」** ことと、**「自分で `C:\Users\12100f\Desktop\26.2` を触りたいときだけ `block` を打つ」** ことだけです。

---

## 2. リソース構成と状況確認コマンド

### 検証サーバー 3 スロット＋シングルトン資源

| 資源名 | 場所 / 用途 | Paper ポート | RCON ポート | 優先度・備考 |
|---|---|---:|---:|---|
| `slot-1` | `C:\Users\12100f\Desktop\26.2` | `1123` | `25575` | `priority=9`（人間確認用に温存。他が埋まっている時のみ AI 使用。`FuguGacha=8165` / `FuguSoundboard=8167`） |
| `slot-2` | `%LOCALAPPDATA%\fugu-verify\slot-2` | `1124` | `25576` | `priority=1`（AI 第 1 候補。`FuguGacha=8265` / `FuguSoundboard=8267`） |
| `slot-3` | `%LOCALAPPDATA%\fugu-verify\slot-3` | `1125` | `25577` | `priority=2`（AI 第 2 候補。`FuguGacha=8365` / `FuguSoundboard=8367`） |
| `gui-client` | 実 Minecraft 画面描画・スクショ | — | — | 同時 1 本（`real-client-test.ps1` 用） |
| `merge` | `main` 統合と `docs/STATUS.md` 更新 | — | — | 同時 1 本 |
| `media-gw` | MediaGateway 共有テスト（`8787`）および固定ポート（`8791`/`8792`）を使う `ai-price` / `holdings` / `item-flows` シナリオの直列化 | — | — | 同時 1 本 |

> [!IMPORTANT]
> 本番 `C:\Users\12100f\Desktop\26.2 - コピー` は予約キューの対象外であり、従来通りスクリプト・ルール双方で絶対保護されます。

### 状況確認コマンド

```powershell
# 稼働中のレーン、リース中スロット、事前予約、待機キューを一覧表示
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 status

# JSON で見たい場合
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 status -Json

# main がクリーンか確認（worktree 内から実行しても main 側を自動検査し、FuguGachaTickets.zip は除外判定）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 check-main-clean
```

---

## 3. ユーザー手動ブロック方法（`slot-1` を自分で使うとき）

人間が `C:\Users\12100f\Desktop\26.2`（`slot-1`）を手動確認・手動起動したいときは、先にブロックを入れておきます。`priority=user` で登録されるため、ノーショー自動失効せず、指定時間まで AI の割り込みを完全に防ぎます。

```powershell
# 今から 30 分間、slot-1 を手動確認用にブロック
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 block -Owner user -Slot slot-1 -Minutes 30 -Purpose "手動プレイ確認"

# 10 分後から 45 分間ブロックしたい場合
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 block -Owner user -Slot slot-1 -InMinutes 10 -Minutes 45 -Purpose "手動確認予定"

# 用事が済んだら前倒しで解除
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 unblock -Owner user -Slot slot-1
```

### AI 事前予約・チェックインと `merge` 解放例

- **事前予約して `live-test.ps1` でチェックインする例**（`-Owner` は `reserve` と `live-test.ps1` で**必ず一致**させる必要があります。不一致時は `reservation_owner_mismatch` で拒否されます）:
  ```powershell
  # 1. 15 分後から 20 分間 slot-2 を事前予約（出力の reservationId を控える）
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 reserve -Owner ses-a -Slot slot-2 -InMinutes 15 -DurationMinutes 20 -Purpose "live-test:tax" -Json

  # 2. 予約時刻に同じ -Owner と -ReservationId を渡して実行
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Scenario tax -Owner ses-a -ReservationId <reservationId>
  ```
- **`merge` リソース確保と完了後の必須解放**:
  ```powershell
  # 取得（出力の leaseId を控える）
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 acquire -Owner ses-a -Resources merge -DurationMinutes 10 -TtlMinutes 20 -Purpose "merge:feat/my-branch" -Wait -Json

  # main マージ・check-main-clean 後に必ず解放
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 release -LeaseId <leaseId> -Json
  ```

---

## 4. 既存セッション（すでに動いている会話）からの合流手順

並列基盤の導入前から動いていた既存セッション（例: `main` 上で編集中の会話）を後から安全に合流させる手順です。

### ケース A: 未コミット作業が **ない** 場合

チャットでそのセッションに次のように伝えます:

> 「最新の `AGENTS.md` を読み直し、`fugu-coord.ps1 status` と `check-main-clean` を確認して、並列ルールに切り替えて作業を続けてください。」

これだけで、次のビルド・検証から worktree 隔離と予約キューへ自動合流します。

### ケース B: `main` に未コミット作業が **ある** 場合

未コミット作業を壊さないよう、**2 通り** のどちらかで合流します:

1. **そのセッションに `main` のまま仕上げさせる（他セッションは自動避難）**
   - そのまま既存セッションへ「最新の `AGENTS.md` を読んで、この変更の検証は `-Target auto`（または `fugu-coord.ps1` 経由）で行ってください」と伝えます。
   - 他の新規セッションは `check-main-clean` で `main` の未コミット差分を自動検知し、**無言で別 worktree に避難** するため衝突しません。
   - 既存セッションは作業完了後に通常通りコミットし、`main` をクリーンにします。
2. **既存セッションの未コミット作業ごと専用 worktree へ逃がす**
   - 既存セッションに次を実行させます:
     1. `git diff` や `git status` を確認し、対象ファイルを明示して退避（`git stash push -m "wip-handoff" -- <変更ファイル...>`）する（`-u` は `FuguGachaTickets.zip` や大量の未追跡証跡ファイルを巻き込むため非推奨）
     2. `worktree_create` で専用 worktree を作成し、`session.move` で作業ディレクトリを移す
     3. 移った先の worktree で `git stash apply`（`pop` ではなく `apply` で適用）して差分・動作確認後、元の退避が不要になってから `git stash drop` し、`fugu-coord.ps1 lane-register` で登録する
   - ※ `main` に残った別作業の未コミットファイルがある場合は、自分の変更ファイルだけを `-- <files>` で退避するか、方法 1 を選んでください。

---

## 5. 3 スロット初期化・再同期手順（`verify-slots-init.ps1`）

`slot-2` / `slot-3` を初めて作るときや、`slot-1`（`C:\Users\12100f\Desktop\26.2`）からワールド・設定・プラグインを再同期したいときに実行します。

```powershell
# 初回作成（既存スロットはスキップし、未作成の slot-2 / slot-3 だけを初期化）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\verify-slots-init.ps1

# 再同期（既存 slot-2 / slot-3 を slot-1 に合わせて上書き同期）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\verify-slots-init.ps1 -Refresh
```

> [!WARNING]
> `-Refresh` は **`slot-1` が停止中かつ対象スロット（`slot-2` / `slot-3`）が未使用（リースなし・Paper 停止）** であることを前提に、`robocopy /MIR` でコピー先のみの余分ファイルを削除して完全同期します。

初期化後の確認:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 status
```

- `slot-1` は `server-port=1123` / `rcon.port=25575`（`FuguGacha=8165` / `FuguSoundboard=8167`）
- `slot-2` は `server-port=1124` / `rcon.port=25576` / `FuguGacha=8265` / `FuguSoundboard=8267`
- `slot-3` は `server-port=1125` / `rcon.port=25577` / `FuguGacha=8365` / `FuguSoundboard=8367`

がそれぞれ自動分離・設定されていることを確認してください（`verify-slots-init.ps1` が `slot-2` / `slot-3` の `server.properties` に加えて `plugins\FuguGacha\config.yml` と `plugins\FuguSoundboard\config.yml` の `http-port` も自動書き換えします）。

---

## 6. トラブル復旧（クラッシュ・期限切れリースの回収）

AI セッションや PowerShell が途中で落ちた場合でも、`fugu-coord.ps1` は以下の仕組みで自動復旧できます。

- **期限切れ・死亡 PID の回収 (`reap`)**:
  ```powershell
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 reap
  ```
  - TTL 切れ・所有 PID 死亡の `ACTIVE` リースを自動回収します。
  - 開始猶予（既定 3 分）を過ぎた未チェックインの AI 予約（`priority != user`）を自動失効します。
- **消えた worktree / 24時間超の古いレーン情報も掃除する**:
  ```powershell
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 reap -PruneStale
  ```
- **特定のリース・予約を手動キャンセルしたい場合**:
  ```powershell
  # status で leaseId または reservationId を確認してから実行
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 release -LeaseId <leaseId>
  powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 cancel -ReservationId <reservationId>
  ```
- **`live-test.ps1` が途中で落ちて Paper や `server.properties` が残った場合**:
  - 既定が `-Target auto` のため、そのまま再実行すると別スロットへ回る場合があります。**対象スロットのパスを `-Target` に明示**して（例: `live-test.ps1 -Scenario smoke -Target "$env:LOCALAPPDATA\fugu-verify\slot-2"`）実行すると、先頭の `Restore-FromMarker` が `.fugu-live-test-active` を読んで Paper 停止と設定復元を自動完了してから進みます。

---

## 7. `main` の未コミット `real-client-test.ps1` へ予約キューを組み込む手順

`main` で開発中の未コミット版 `distribution/scripts/real-client-test.ps1`（現在は `C:\Users\12100f\Desktop\26.2` とポート `1123` / `25575` 固定）に、並列予約（`verify-server,gui-client`）とポート可変化を組み込む手順です。

> [!NOTE]
> `real-client-test.ps1` を編集中の既存セッションが完了・コミットしたあと、**1 箇所ずつ** 以下の対応を入れるだけで並列対応になります。

### 変更ポイント一覧

1. **パラメータ追加と既定値変更（`param(...)` ブロック）**
   - `[string]$Target = "auto"` に変更
   - `[string]$Owner = ""`, `[string]$ReservationId = ""`, `[int]$EstimateMinutes = 10`, `[switch]$NoCoord`, `[string]$CoordDir = ""` を追加
2. **`fugu-env.ps1` の読み込み**
   - スクリプト先頭で `distribution\scripts\fugu-env.ps1` が存在すれば dot-source し、`Get-FuguRepoRoot` / `Get-FuguJavaHome` / `Get-FuguGradleUserHome` を使う（無ければ従来の `C:\fugu-work\tools\jdk-25` と `C:\gradle-home-fugu` へフォールバック）
3. **`verify-server,gui-client` の同時確保（オール・オア・ナッシング）**
   - `try { ... }` の冒頭で、`-NoCoord` でなく `$Target` が `"auto"` または登録スロットパスのとき、以下で Paper スロットと実画面 `gui-client` を同時に取得する:
     ```powershell
     fugu-coord.ps1 acquire -Owner $coordOwner -Slot $requestedSlot -Resources verify-server,gui-client -DurationMinutes $EstimateMinutes -TtlMinutes ([Math]::Max(20, $EstimateMinutes + 10)) -Purpose "real-client:$Scenario" -OwnerPid $PID -Wait -Json
     ```
   - `"auto"` の場合は返ってきた `targetPath` を `$Target` に設定し、直後に `Assert-NotProduction $Target` を通す。
4. **`Assert-ServerStopped` と `Get-ServerProp` / `Set-ServerProps` の更新（114〜142 行目・181〜194 行目・847〜852 行目付近）**
   - 他のスロットが `1123` や `25575` を使っていても誤拒否しないよう、`Assert-ServerStopped`（L181〜194）のシグネチャを `Assert-ServerStopped([string]$LockPath, [int]$Port, [int]$RconPort)` に変更し、**対象スロット自身の `$script:ServerPort` と `$script:RconPort` のみ** をチェックする（L852 の呼び出しも 3 引数に合わせる）。
   - `server.properties` に `rcon.port` が未記載でも落ちないよう、`Get-OptionalServerProp` を追加して L847 の `Get-ServerProp $propsText "rcon.port"` を置き換え、`Set-ServerProps`（L123〜142）は `rcon.port` 未存在時に末尾追記できるよう対応する。
   - L848〜850 の `25575` 固定チェック（`if ($listedRcon -and ([int]$listedRcon -ne 25575) -and ...)`）は削除し、`Assert-ServerStopped` に一本化する。
5. **RCON ポートと証跡フォルダの動的化（847〜900 行目・978 行目付近）**
   - `server.properties` の `rcon.port` を読み、無ければ `acquire` 応答の `rconPort`、それも無ければ `25575` を `$script:RconPort` に入れる。
   - L863 の `$script:RconPort = 25575` を削除し、L899 の `"rcon.port" = "25575"` を `"rcon.port" = [string]$script:RconPort` に変更する。
   - L867 の `$script:EvidenceDir = Join-Path $evidenceBase "$stamp-$Scenario"` は同一秒衝突を防ぐため、スロット名と PID を含めた一意名（例: `"$stamp-$slotTag-p$PID-$Scenario"`）に変更する。
   - L978 の `-PfuguBotPort=$($script:ServerPort)` は既に動的化されているためそのまま活かせます。
6. **`finally` ブロックでの確実な解放（1056〜1090 行目付近）**
   - L1059 `Stop-ClientProcessTree` と L1065 `Invoke-Cleanup`（Paper 停止と `server.properties` / `ops.json` 復元）が **終わった後** に、`fugu-coord.ps1 release -LeaseId $script:CoordLeaseId -Json` を呼んで `verify-server,gui-client` を同時に解放する。

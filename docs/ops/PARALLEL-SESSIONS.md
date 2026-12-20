# 複数セッション並列運用ガイド

更新: 2026-12-20  
関連仕様: [T-PARALLEL-COORD](../batches/T-PARALLEL-COORD.md) / 正本ルール: [AGENTS.md](../../AGENTS.md) / 環境3層・リリース運用: [ENVIRONMENTS-AND-RELEASE-FLOW.md](ENVIRONMENTS-AND-RELEASE-FLOW.md)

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
| `slot-1` | `C:\Users\12100f\Desktop\26.2` | `1123` | `25575` | `priority=9`（人間確認用に温存。他が埋まっている時のみ AI 使用。`FuguCore(unified-resource-pack)=8165` / `FuguRpg(hunt.model-pack-port)=8166` / `FuguSoundboard=8167`） |
| `slot-2` | `%LOCALAPPDATA%\fugu-verify\slot-2` | `1124` | `25576` | `priority=1`（AI 第 1 候補。`FuguCore(unified-resource-pack)=8265` / `FuguRpg(hunt.model-pack-port)=8266` / `FuguSoundboard=8267`） |
| `slot-3` | `%LOCALAPPDATA%\fugu-verify\slot-3` | `1125` | `25577` | `priority=2`（AI 第 2 候補。`FuguCore(unified-resource-pack)=8365` / `FuguRpg(hunt.model-pack-port)=8366` / `FuguSoundboard=8367`） |
| `gui-client` | 実 Minecraft 画面描画・スクショ | — | — | 同時 1 本（`real-client-test.ps1` 用） |
| `merge` | `main` 統合と `docs/STATUS.md` 更新 | — | — | 同時 1 本 |
| `media-gw` | MediaGateway 共有テスト（`8787`）および固定ポート（`8791`/`8792`）を使う `ai-price` / `holdings` / `item-flows` シナリオの直列化 | — | — | 同時 1 本 |
| 共有検証ワーカー `8798` | `%LOCALAPPDATA%\fugu-verify\shared-proposal-worker`（OS タスク `FuguVerifyProposalWorker`・B-295） | — | — | **常駐（排他資源ではない）**。`slot-2`/`slot-3` の FuguProposalBridge が `worker-base-url: http://127.0.0.1:8798` で接続。**実 Jev API を呼ぶ（有料・PENDING 保存のみ・自動適用なし）**。`slot-1` は 8788 のまま。`ai-price` テストは overlay で 8791 に退避するため競合しない。管理手順は `docs/ops/ECONOMY-WORKER.md` |

> [!NOTE]
> `8165 / 8265 / 8365` は `B-219`（[B-219-UNIFIED-RESOURCEPACK-HOST.md](../batches/B-219-UNIFIED-RESOURCEPACK-HOST.md)）の `FuguCore` 統合リソースパック単一ホスト（`FuguUnifiedPack.zip`、静的 3 パック `fugu-gacha` / `fugu-lounge` / `fugu-potions` を統合配信、`http-port: 0` でスロット別自動解決）が担当します（統合ホスト非稼働時のみ `FuguGacha` 等が単独フォールバック）。動的 2 パック（`FuguRpg` `8166/8266/8366`、`FuguSoundboard` `8167/8267/8367`）は分離維持です。

> [!IMPORTANT]
> 本番 `C:\Users\12100f\Desktop\26.2 - コピー`（明記まで完全待機）は予約キューの対象外であり、従来通りスクリプト・ルール双方で絶対保護されます。ベータ `C:\Users\12100f\Desktop\26.2 beta`（みんなでβテスト用）も `fugu-coord.ps1` の AI 検証予約キュー対象外です。日常の確認・問題解消は必ず検証スロット（`slot-2`/`slot-3`）または `%LOCALAPPDATA%\Temp\opencode\` 一時隔離コピーで行い、検証合格分は「ベータ統合パック」を作って一時コピーで確認したうえで、ユーザー指定のタイミングでのみ実ベータへ反映します（詳細: [ENVIRONMENTS-AND-RELEASE-FLOW.md](ENVIRONMENTS-AND-RELEASE-FLOW.md)）。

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

- `slot-1` は `server-port=1123` / `rcon.port=25575`（`FuguCore(unified-resource-pack)=8165` / `FuguRpg(hunt.model-pack-port)=8166` / `FuguSoundboard=8167`）
- `slot-2` は `server-port=1124` / `rcon.port=25576` / `FuguCore(unified-resource-pack)=8265` / `FuguRpg(hunt.model-pack-port)=8266` / `FuguSoundboard=8267`
- `slot-3` は `server-port=1125` / `rcon.port=25577` / `FuguCore(unified-resource-pack)=8365` / `FuguRpg(hunt.model-pack-port)=8366` / `FuguSoundboard=8367`

がそれぞれ自動分離・設定されていることを確認してください（`B-219` 稼働時は `FuguCore` の `unified-resource-pack.http-port: 0` が各スロットの `server-port` から `8165/8265/8365` を自動解決します。なお `verify-slots-init.ps1` は統合ホスト非稼働時のフォールバック互換として `plugins\FuguGacha\config.yml` の `http-port` も自動書き換えし、動的 2 パック用の `plugins\FuguSoundboard\config.yml` と `plugins\FuguRpg\config.yml` のポートも分離します）。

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

## 7. `real-client-test.ps1` の予約キュー＆動的ポート統合仕様（統合済み）

`distribution/scripts/real-client-test.ps1` は予約キュー（`verify-server,gui-client` 同時確保）および動的ポートへ **統合済み** です。

### 統合済みの動作仕様

1. **既存互換パラメータと既定値**
   - 既定 `-Target "auto"`（空きスロット `slot-2` → `slot-3` → `slot-1` を自動選択。未指定・空文字時も `"auto"` 扱い）。
   - 追加パラメータ: `-Owner`、`-ReservationId`、`-EstimateMinutes`（既定 `10`）、`-NoCoord`、`-CoordDir`。
2. **`fugu-env.ps1` 連携と本番パスの確実な拒否**
   - `distribution\scripts\fugu-env.ps1` を読み込み、`Ensure-FuguWorktreeArtifacts` / `Get-FuguJavaHome` / `Get-FuguGradleUserHome` / `ConvertTo-FuguFullPath` / `Resolve-FuguRealPath` / `Test-FuguIsProductionPath` を利用（未存在時は従来値へフォールバック）。
   - 本番判定は UTF-8 バイト列比較＋実パス解決（ジャンクション・相対パスを含む）で行い、ファイルを開く前に `REFUSAL:` で拒否します。
3. **`verify-server,gui-client` の同時確保（オール・オア・ナッシング）と解放**
   - `-NoCoord` 未指定かつ `fugu-coord.ps1` 存在時、`-Target auto` または登録スロット（`slot-1`〜`slot-3`）では以下で検証サーバーと実クライアント画面描画を同時に確保します:
     ```powershell
     fugu-coord.ps1 acquire -Owner $coordOwner -Slot $requestedSlot -Resources verify-server,gui-client -DurationMinutes $EstimateMinutes -TtlMinutes ([Math]::Max(20, $EstimateMinutes + 10)) -Purpose "real-client:$Scenario" -OwnerPid $PID -Wait -Json
     ```
   - 未登録のカスタム `-Target` を明示した場合は `-Resources gui-client` のみを確保し、実クライアント画面の同時起動衝突を防ぎます。
   - `finally` ブロックで `Stop-ClientProcessTree` と `Invoke-Cleanup`（Paper 停止および `server.properties` / `ops.json` の SHA-256 復元）の完了後に `fugu-coord.ps1 release` を実行し、確保したリソースを確実に解放します。
4. **動的ポート解決・同一秒証跡衝突の防止**
   - `1123` / `25575` の固定ハードコードチェックを撤廃し、対象スロットの `server.properties`（`server-port` と `rcon.port`、未記載時は `acquire` 応答の `rconPort`、最終既定 `25575`）を動的に参照して `Assert-ServerStopped`・`Set-ServerProps`（`rcon.port` 未存在時は末尾追記）・`-PfuguBotPort` へ適用します。
   - 証跡フォルダは `distribution\spikes\evidence\real-client\<timestamp>-<slotTag>-p<PID>-<Scenario>` とし、並列実行時の同一秒衝突を防止します。

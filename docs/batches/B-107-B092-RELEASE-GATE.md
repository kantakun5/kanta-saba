# B-107 — B-092 release gate

状態: **CLOSED**（2026-10-25。temp target で stage / preflight を実走）  
親: B-105（浅い実装の総ざらい）。B-106 で P0 3件は修正済み。  
目的: B-092 本番配備の前に、stage と preflight を「実際に止まる門」にする。本番は触らない。

## なぜ必要か

B-105 の運用グループで、B-092 の前提が次のように浅いと分かった。

- stage が起動中のサーバーを止めずに jar / config を上書きする
- stage が `FuguCore/config.yml` を毎回既定へ戻す
- stage が `artifacts.lock.json` を読まず、jar 欠落は WARN で続行する
- `run-preflight-local.ps1` は FuguCore の SHA が64文字かしか見ず、`PreflightVerifier` を実 manifest に対して実行しない
- `live-test.ps1 -Stage` が S5/S6F/S9/S10 の jar を削除する

## やること

### 1. stage の停止ガード

- `server.properties` の `level-name` / `server-port` を読む
- `session.lock` が掴まれている、または対象ポートが LISTEN なら **throw**
- 対象が存在しない/未起動ならそのまま進む
- 検証用に `C:\Users\12100f\Desktop\26.2` は起動中なので、temp target で確認する

### 2. `FuguCore/config.yml` の保持

- 既存 config があれば触らない
- 無いときだけ source の既定を seed
- `-ResetCoreConfig` を明示したときだけ上書き
- 本番で調整した `server-day-cap` / `daily-challenge-secret` / `phase-a-auto-verify` を守る

### 3. `artifacts.lock.json` の検証

- `localPath` と 64桁 SHA を持つ artifact を全部読む
- 存在しない / SHA が違う / ローカルパスが無い場合は **throw**
- stage が実際にコピーする jar は、無ければ WARN ではなく **throw**
  - 対象: Vault / DiscordSRV / Hub / PAPI / TAB / LevelledMobs / LuckPerms / StageS5 / S6 / S6F / Next / S9 / S10
- `fugu-stage.json` に、stage 後の `plugins/*.jar` と `paper.jar`、client-mods / media-gateway / ai-worker の jar を SHA 付きで全部記録する

### 4. preflight の実走

- `fugu-preflight` に `PreflightMain` を追加
  - `--manifest` / `--target` / `--evidence` / `--expect-deployment-id` / `--expect-client-contract-id`
  - manifest を読み、`verifyWithLocalArtifacts` 相当を実行
  - Paper / Vault / FuguCore の実 SHA を照合
  - manifest の `deploymentId` / `clientContractId` が FuguCore config と一致するか確認
  - 結果を JSON evidence に書く
- `PreflightVerifier` を少し強くする
  - artifact の `id` / `version` / `sha256` / `bomParticipation` を必須に
  - `REQUIRED_SERVER` の `UNVERIFIED_PLACEHOLDER` を拒否
  - 期待 `deploymentId` / `clientContractId` を受け取れる overload を追加
- `platform-manifest.schema.json` に実 manifest が持つ `productionPolicies` を追加
- `run-preflight-local.ps1` は `:fugu-preflight:installDist` を作り、`PreflightMain` を実行する
- stage は **temp の preflight 用ディレクトリ**に Paper / FuguCore / Vault を置いて先に preflight し、通ってから target を書き換える

### 5. `live-test -Stage` の prune 修正

- `-Stage` は `-StageNext -StageS5 -StageS6F -StageS9 -StageS10` を渡す
- S5/S6F/S9/S10 の jar が stage で消えないようにする

## 非ゴール

- B-092 本番配備そのもの（ユーザーの明示 OK 待ち）
- B-105 の他の P1/P2（SignShop / Villager / orphan hold / Jobs / MediaGateway token 等）
- manifest の `deploymentId` を canonical hash へ移行する設計変更（別バッチ。今回は「runtime config と一致するか」を見る）
- 本番、playit、秘密、プレイヤーDB

## 検証

- `:fugu-preflight:test`
- `run-preflight-local.ps1` を temp target で実行し、PASS と evidence を確認
- `stage-prod-26.2.ps1` を temp target で実行
  - 停止ガード: ダミーの LISTEN ポートで throw すること
  - config 保持: 既存 config を書き換えないこと
  - lock 検証: 改ざんした temp lock で throw すること（任意）
- `live-test.ps1 -Stage` の引数確認（構文 + grep）
- 検証サーバーは起動中なので、stage の実走は temp target のみ

## 完了条件

- [x] stage が起動中サーバーを拒否する
- [x] stage が既存 Core config を保持し、`-ResetCoreConfig` でだけ上書きする
- [x] stage が lock の必須 jar / SHA を検証し、欠落で止まる
- [x] preflight が実 manifest + staged jar を `PreflightVerifier` で検証する
- [x] `fugu-stage.json` に全 jar の SHA が残る
- [x] `live-test -Stage` が S5/S6F/S9/S10 を消さない
- [x] 本番、playit、秘密、プレイヤーDBを触っていない

## 結果（2026-10-25）

### 実装

- `stage-prod-26.2.ps1`
  - `Test-LockHeld` / `Test-PortListen` / `Assert-TargetServerStopped` を追加。`session.lock` か `server-port` が生きていれば、何も書かずに throw
  - `artifacts.lock.json` の `localPath` + 64桁 SHA を全件検証。欠落・不一致は throw
  - `FuguCore` の選択 jar が manifest の version と一致するか確認
  - Paper / FuguCore / Vault を temp に置いて preflight し、**通ってから** target を書き換える
  - `FuguCore/config.yml` は既存を保持。`-ResetCoreConfig` のときだけ source 既定で上書き
  - 有効な switch の jar が無い場合は WARN ではなく throw
  - `fugu-stage.json` に `paper.jar` / `plugins/*.jar` / client-mods / media-gateway / ai-worker の SHA と bytes を記録
  - `:fugu-companion-fabric:remapJar` → `:fugu-companion-fabric:jar`（full build が通らなかった既存バグ）
  - 本番判定の `$Target -like "*コピー*"` は、BOM 無し UTF-8 の `.ps1` を Windows PowerShell 5.1 が ANSI として読むため常に false だった。ASCII の `26.2 - ` と UTF-8 バイト列を見る `Test-ProductionPath` に置き換え。production 名の temp target で `-ApplyLevelledMobsRules` が通ることを確認
- `run-preflight-local.ps1`
  - PowerShell の SHA 長チェックをやめ、`dev.fugu.preflight.PreflightMain` を `installDist` で実行
  - FuguCore config から `deployment-id` / `client-contract-id` を読み、manifest と照合
  - `--release-target` で「実際に配備する先」を evidence に残す
- `PreflightMain`
  - manifest を Jackson で読み、`PreflightVerifier` + `ArtifactHashVerifier` を実走
  - Paper / Vault / FuguCore の実 SHA を照合し、JSON evidence を書く
- `PreflightVerifier`
  - artifact の `id` / `version` / `sha256` / `bomParticipation` を必須化
  - `REQUIRED_SERVER` の `UNVERIFIED_PLACEHOLDER` を拒否
  - 期待 `deploymentId` / `clientContractId` との一致を検証
- `platform-manifest.schema.json`
  - 実 manifest が持つ `productionPolicies` を追加し、必須に
- `live-test.ps1`
  - `-Stage` で `-StageNext -StageS5 -StageS6F -StageS9 -StageS10` を渡す

### 検証

- `:fugu-preflight:test` / `:fugu-preflight:installDist` 成功
- 停止ガード:
  - `server-port=1123`（検証 Paper が LISTEN）で **REFUSAL**、`paper.jar` は作られない
  - `world/session.lock` を別プロセスが掴んだ状態で **REFUSAL**、`paper.jar` は作られない
- lock 検証:
  - 正常時 `LOCK verified 14 pinned artifacts`
  - `QuickShop-Hikari-6.2.0.11.jar` を一時退避すると **LOCK missing** で停止、target は未作成。jar は復元済み
- config 保持:
  - 既存 config に `b107-sentinel: keep-me` を足して再 stage → ハッシュ一致で保持
  - `-ResetCoreConfig` で sentinel が消え、既定に戻る
- preflight:
  - 実検証サーバー `C:\Users\12100f\Desktop\26.2` で **PASS**（Paper / Vault / FuguCore、deploymentId / clientContractId 一致）
  - Paper を Vault に差し替えると **FAIL LOCAL_HASH**
  - `--expect-deployment-id other` で **FAIL DEPLOYMENT_ID**
  - evidence: `distribution/spikes/evidence/s0-preflight/preflight-local.json`
- full stage（temp target、`-StageNext -StageS5 -StageS6F -StageS9 -StageS10`）:
  - `artifacts.lock.json` 14件 OK
  - preflight PASS
  - `plugins/*.jar` 32本、`fugu-stage.json` 36 artifacts
  - `fugu-preflight.json` を target にコピー
- `live-test.ps1 -Stage` の引数は `-StageNext -StageS5 -StageS6F -StageS9 -StageS10` を渡すことを確認（検証 Paper 起動中のため実走はせず）

### 残し

- manifest の `deploymentId` は、いまは「runtime config と一致するか」だけを見る。canonical BOM hash への移行は別バッチ（B-111 候補）
- B-092 本番配備そのものは、ユーザーの明示 OK 待ち


# B-221 Wave 2（G2A）実行計画 — 既定閉鎖物理分離・3 パック連結・世代配備＆完全隔離インストーラ

## 1. 状態

**CLOSED**（2026-12-15 着手 → 2026-12-16 完了。G2A 技術線 PASS・独立パトロール R3 `P0=0 / P1=0`、残存 P2 は非ブロッキング観察として記録。コミット・main 統合・G2B/G2C/G4 は未実施・別承認待ち）。

- 親計画（凍結原本）: [B-221-IMPL-INFRA-FOUNDATION.md](B-221-IMPL-INFRA-FOUNDATION.md) Rev5 §3.6・§3.7・§4.2・§5.1
- 親設計（凍結原本）: [../ops/INFRASTRUCTURE-MASTER-PLAN.md](../ops/INFRASTRUCTURE-MASTER-PLAN.md) Rev5
- G0 監査: Dot 受付 `dcb3451480b20f5ba33a0176c3a0c50e93f1c341348c9bbab656fa28f43596a5`（Rev5 合格）
- G1 証跡: [../audits/2026-12-13-B-221-w1-verification.md](../audits/2026-12-13-B-221-w1-verification.md) / [../audits/2026-12-13-B-221-w1-patrol.md](../audits/2026-12-13-B-221-w1-patrol.md)

## 2. ゴール / 非ゴール

### ゴール（G2A 技術線のみ）

1. **Lane W2-B（`B-221b`）**: `MediaGateway` の Jukebox 経路をメインリスナーから物理分離（既定閉鎖＋専用ループバック分離）、`HuntModelPack` の動的ミラー化と失敗時非フォールバック、Cloudflare テンプレートへのコメントアウト済み `jukebox.knt5.com` 追加、`test-b221b-network-pack.mjs` 新規。
2. **Lane W2-C（`B-221c`）**: `stage-prod-26.2.ps1` / `rollback-26.2.ps1` の事前排他＋停止確認→Step 0〜4 統一、`controller-set-desired.ps1` の `-ForceEpoch` 廃止・外部 HWM＆`proof-history/` 統合、全起動口・ハーネスの排他参加＆`slot-1` 撤廃、`build-unified-resourcepack.ps1 -OutDir`、`build-client-installer.ps1 -OutputBaseDir` 完全隔離＋同版異物無条件拒否、`test-stage-epoch-rollback.mjs` 拡張＋`test-b221c-installer.mjs` 新規。
3. **予約継続所有 `slot-3`** でステージ→ライブ（排他ゲート経由）2 回連続＋3 パック系統個別確認（公開なし）。
4. 独立パトロール（`Muse Ember 1.1 ×3` ＋ `SubQ Savant 1.4 ×1`）で `P0=0 / P1=0` 収束。

### 非ゴール（明示禁止）

- `pins.json` / `installer-manifest.json` / `version.json` / `releases.json` / `distribution/packwiz/**` の更新（**G2B・別承認**）。
- `distribution/patchnotes-site/downloads/`・`latest.json` の外部公開、DNS/Tunnel 反映（**G2C/G4・別承認**）。
- 本番（`Desktop\26.2 - コピー`）、`slot-1`（`Desktop\26.2`）、本番 Gateway・playit・`%USERPROFILE%\.cloudflared` への接触。
- 凍結原本（`B-221-IMPL-INFRA-FOUNDATION.md` / `docs/ops/INFRASTRUCTURE-MASTER-PLAN.md`）の編集。
- Jukebox の外部音声公開・`b165-jukebox-sync.mjs` の GATEWAY 対応改修（別バッチ）。
- `FuguMapGateway` / `BlockGenWorker` の自動起動・Watchdog 対象化（Wave 3・別バッチ）。

## 3. ロックした判断

| # | 判断 | 根拠 |
|---|---|---|
| L1 | G0 凍結原本 2 本はバイト不変（SHA-256 `45ACEC48…` / `764920A5…`） | 凍結原本保護 |
| L2 | 実装は `meta/muse-ember-1.1#max` へファイル非重複の 2 レーン並列委譲。指揮官は実装しない | AGENTS 実装係運用 |
| L3 | W2-B と W2-C の所有ファイルは完全非重複（親 §4.2 の表どおり） | 並列安全 |
| L4 | MediaGateway の旧同居 Jukebox ハンドラは試験専用ソースのみ。製品 CLI は正式引数として受け付けない | 親 §3.6 層 1 |
| L5 | `ServerConfig` の検証は環境変数を参照しない（CLI 層のみ `FUGU_REQUIRE_PRODUCTION`） | 親 §3.6 層 2 |
| L6 | 既定 `start-gateway.bat` は Jukebox 引数なし（外部音声 OFF）。`-EnableJukeboxSplitListener` 明示時のみ `--jukebox-port`＋`--jukebox-root` 同時付与 | 親 §3.6 |
| L7 | インストーラは `-OutputBaseDir` 指定時に全子工程出力を隔離し、同版異物はバイパスなしで非 0 拒否 | 親 §3.7 |
| L8 | G2A 実機検証は `slot-3` のみ。`fugu-coord.ps1 reserve/acquire` でリース取得し、完了まで継続所有、終了時 release | 並列ルール |
| L9 | 変更は未コミットのまま維持。コミット・`main` 統合・G2B はユーザー明示指示待ち | 運用指示 |

## 4. 手順 / レーン分割

### Lane W2-B（`B-221b`）

| 種別 | ファイル |
|---|---|
| 実装 | `fugu-media-gateway/src/main/java/dev/fugu/media/gateway/MediaGatewayMain.java` |
| 試験（新規） | `fugu-media-gateway/src/test/java/dev/fugu/media/gateway/JukeboxListenerIsolationTest.java` |
| 試験（更新） | `JukeboxGatewayTest.java` / `BlockTextureGatewayIntegrationTest.java` / `MediaGatewayViewEndpointTest.java` |
| 実装 | `fugu-rpg/src/main/java/dev/fugu/rpg/hunt/HuntModelPack.java` / `fugu-rpg/src/main/resources/config.yml` |
| 試験（新規） | `fugu-rpg/src/test/java/dev/fugu/rpg/hunt/HuntModelPackTest.java` |
| 実装 | `distribution/patchnotes-site/cloudflare/config.yml.example` / `docs/ops/MEDIA-GATEWAY-PLAYIT.md` |
| 試験（新規） | `distribution/scripts/test-b221b-network-pack.mjs` |
| 無変更実行 | `distribution/scripts/security-smoke.ps1` |

### Lane W2-C（`B-221c`）

| 種別 | ファイル |
|---|---|
| 実装 | `build-unified-resourcepack.ps1` / `build-client-installer.ps1` |
| 実装 | `stage-prod-26.2.ps1` / `rollback-26.2.ps1` / `controller-set-desired.ps1` |
| 実装 | `start-all.ps1` / `start-map-gateway.ps1` / `live-test.ps1` / `real-client-test.ps1` / `verify-slots-init.ps1` |
| 実装 | `smoke-companion-required.ps1` / `verify-phase-a-claim-path.ps1` / `apply-discordsrv-chat-formats.ps1` |
| 試験（拡張） | `distribution/scripts/test-stage-epoch-rollback.mjs` |
| 試験（新規） | `distribution/scripts/test-b221c-installer.mjs` |

### 実行順

1. 計画書作成（本ファイル）・レーン登録更新・`slot-3` リース取得。
2. W2-B / W2-C を並列実装 → 各レーンが自分の単体試験のみ実行（自己検証の最終判定はしない）。
3. 指揮官側で全テスト再実行＋G2A 実機検証（`slot-3` 2 回連続＋3 パック系統＋4 ツリー無変更差分 0）。
4. 独立パトロール 4 体（R1〜収束）。
5. 証跡作成（`w2-verification.md` / `w2-patrol.md`）、リース解放、未コミットのまま報告。

## 5. 完了条件（G2A）

- [ ] `:fugu-media-gateway:test` / `:fugu-rpg:test` 0 fail（新規・更新テスト含む）
- [ ] `test-b221b-network-pack.mjs` PASS（別受入 A/B・Soundboard 3 者 SHA・Cloudflare テンプレート回帰）
- [ ] `security-smoke.ps1` 無変更実行 PASS
- [ ] `test-stage-epoch-rollback.mjs` 全 PASS（5 起動口・全ハーネス排他・Step 0〜4・`proof-history`）
- [ ] `test-b221c-installer.mjs` 全 PASS（4 ツリー差分 0・同版異物拒否・隔離 `latest.json`）
- [ ] `slot-3` でステージ→ライブ 2 回連続 PASS＋3 パック系統個別確認
- [ ] 独立パトロール `P0=0 / P1=0`（`Muse Ember 1.1 ×3` ＋ `SubQ Savant 1.4 ×1`）
- [ ] 本番・`slot-1`・`pins.json`・凍結原本の非接触／不変確認
- [ ] `docs/audits/2026-12-13-B-221-w2-verification.md` と `w2-patrol.md` 作成

## 6. リスクと対策

| リスク | 対策 |
|---|---|
| 他レーン（`ses-b248` / `ses-b215` / `ses-b238`）と `fugu-rpg/config.yml`・`distribution` が重複 | 変更は worktree 内に留め未コミット維持。統合はユーザー指示後に `merge` リース経由で 1 本ずつ |
| `stage-prod-26.2.ps1` が大規模（約 65KB）で回帰リスク | `test-stage-epoch-rollback.mjs` を先に拡張し、既存挙動の固定後に改修 |
| インストーラ隔離が実ネットワークへ漏れる | `-SkipDownload` 基線＋`-OutputBaseDir` 隔離＋4 ツリースナップショット差分 0 を主証拠 |
| Jukebox 分離で既存 3 テストが破綻 | 親 §3.6 の必須更新 3 テストを同一レーンで更新し、`JukeboxListenerIsolationTest` で 10 行決定表を固定 |

## 7. 追加変更範囲（再合意済み・2026-12-16）

G2A 実機検証（`slot-3`）で、W2-C の `Get-FuguGenerationId` が呼ぶ W1-A `sqlite-ops.mjs` の正規 YAML パーサが実 target の正規 YAML を拒否し stage が停止した。ユーザーの明示再承認を得て、以下のみ計画外変更として追加する（親 §4.1 の再合意手続き済み）。

| 対象ファイル | 変更 | 理由 | 試験 |
|---|---|---|---|
| `distribution/scripts/lib/sqlite-ops.mjs`（W1-A 所有） | `canonicalYaml` の最小修正 3 点: ①UTF-8 BOM 除去 ②キー内コロン（`minecraft:story/mine_stone:` 等、コロン後が空白/EOL でないものはキーの一部）対応 ③引用符内の `&`（Minecraft カラーコード `&9` 等）をアンカー/エイリアス誤判定しない（引用符付きスカラーをリテラル扱い、非引用のアンカー/エイリアス拒否は維持）。パトロール R1 補強として、①引用符付きスカラーは正確に 1 つの完結した引用トークンのみバイパス（末尾の `&anchor`/`*alias`/`|`・未閉鎖引用符は `CANONICAL_YAML_INVALID` で拒否）、②引用符付きキー unquote 後に `: `/`:\t` を含む曖昧キーは衝突防止のため拒否（`minecraft:story/mine_stone` 型は維持） | 実 target の `plugins/FuguCore/config.yml`・`FuguMobBridge/config.yml`・third-party `config.yml` を世代識別の実効設定ハッシュ計算が読めないため、および R1 パトロール指摘（曖昧形式の fail-closed） | W2-C `test-stage-epoch-rollback.mjs` へ回帰追加 ＋ 既存 `test-b221a-backup-restore.mjs` 無変更実行 |
| `distribution/scripts/lib/sqlite-ops.mjs`（追加補強） | `yamlUnquote` の引用符付きキー不正エスケープを生文字列フォールバックせず `CANONICAL_YAML_INVALID` で拒否 | R2 パトロール P2（曖昧エスケープの Fail-Closed） | `test-stage-epoch-rollback.mjs` test 28 |
| `distribution/scripts/stage-prod-26.2.ps1`（追加・W2-C 所有内） | パックビルドを一時隔離根で実行し、リポジトリ `distribution/resourcepack` へ書込みゼロ化。`build-unified-resourcepack.ps1 -OutDir` 使用、単純 4 ビルダーは隔離レイアウトのコピーで実行、統一パック manifest をターゲット `resourcepacks/` と `media-gateway/packs/` へコピーし管理パターンへ追加（G2A 全体で 4 ツリー無変更の主証拠成立）。あわせて Jukebox URL 検証の完全階層キー一致化、rollback 再開時の `removed` 安全検証を追加 | R2 SubQ P1-1（G2A 中の `distribution/resourcepack` 書換えにより 4 ツリー無変更主証拠が不成立）＋R2 Patrol-2 P2 | `test-stage-epoch-rollback.mjs` 追加＋G2A 再実行（全体 4 ツリー前後スナップショット） |
| `distribution/scripts/lib/infra-common.ps1`（W1-A 所有・2026-12-16 追加再承認） | `Test-FuguGenerationReadyToOpen` の `-RecomputeGenerationId` ブロックから change-set ベースの `ManagedRelPaths` 絞り分岐を削除し、常に無絞りの `Get-FuguGenerationId -Target $identity.canonicalPath -DeploymentId $dep` を呼ぶよう統一（1 箇所のみ）。W2-C 側は stage/rollback の `ManagedRelPaths` 引数撤去・失敗時 DB 記述子欠落フォールバック廃止・Step 4 独立再計算付与を行い、単一 `generationId` 定義（凍結 §3.4）へ揃える | パトロール R1 P1: stage/rollback の管理集合絞りと単独 Controller 再計算の change-set 絞りが不一致となり、実ステージ済み対象で単独 Controller が `GENERATION_ID_RECOMPUTE_MISMATCH` の楔状態になるため | W2-C `test-stage-epoch-rollback.mjs`（change-set 有り単独 Controller 完走・非 managed 実効設定の世代感度・全件） |

- 上記以外の W1-A/W2 所有ファイル・凍結原本・公開先・`pins.json` 等への変更範囲拡張は行わない。

## 8. 完了記録（2026-12-16・G2A PASS）

- **検証証跡**: [../audits/2026-12-13-B-221-w2-verification.md](../audits/2026-12-13-B-221-w2-verification.md)
- **独立パトロール記録**: [../audits/2026-12-13-B-221-w2-patrol.md](../audits/2026-12-13-B-221-w2-patrol.md)（R1→R3 反復、R3 全 4 体 `VERDICT: PASS / P0=0 / P1=0`、残存 P2 は非ブロッキング観察として記録）
- **主要結果**:
  - `:fugu-media-gateway:test` 117 / `:fugu-rpg:test` 161 / B-219 core-plugin 133・gacha 161・lounge 412・potions 59 全 0 fail
  - `test-b221b-network-pack.mjs` 56 checks PASS / `security-smoke.ps1`（無変更）PASS / `test-stage-epoch-rollback.mjs` 36 PASS / `test-b221c-installer.mjs` 15 PASS / `test-b221a-backup-restore.mjs` 54 PASS / `test-b221e-preflight.mjs` 375 PASS
  - 実機 `slot-3` 隔離コピー（`lease-6c6a1bf436ad`）: stage→live 2 回連続（epoch 8→9→10）＋rollback（11）＋3 パック系統実機一致＋Hunt 失敗時ミラー削除/404＋生成 5 起動口ゲート負対照 5/5×2、終了後 `slot-3` 原状復帰・リース解放
  - G2A 全体 4 ツリー無変更: before=after=`0e7073a7…`（diff 0、16/4/32/944 ファイル）。stage パック隔離＋隔離 installer 実行を含む
  - 凍結原本 2 本・本番・`slot-1`・`pins.json`・`packwiz`・公開先は不変／非接触。コミット・main 統合・G2B/G2C/G4 は未実施（別承認待ち）。

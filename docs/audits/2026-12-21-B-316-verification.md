# Batch B-316 検証記録

- **判定**: `CLOSED PASS`
- **検証日**: 2026-12-21
- **対象バッチ**: [B-316-ADVENTURE-PLAZA-BETA-INTEGRATION.md](../batches/B-316-ADVENTURE-PLAZA-BETA-INTEGRATION.md)
- **技術設計メモ**: [2026-12-21-B-316-adventure-plaza-beta-design.md](./2026-12-21-B-316-adventure-plaza-beta-design.md)
- **計画パトロール記録**: [2026-12-21-B-316-plan-patrol.md](./2026-12-21-B-316-plan-patrol.md)
- **コードパトロール記録**: [2026-12-21-B-316-code-patrol.md](./2026-12-21-B-316-code-patrol.md)
- **単体テストログ**: [2026-12-21-B-316-unit-tests.log](./2026-12-21-B-316-unit-tests.log)
- **証跡ディレクトリ**: `docs/audits/2026-12-21-B-316-evidence/`
- **基準 `main`**: `7a8ad6ebf6ff06139ad92f1eef90df67f93ca5e0`
- **`main` 統合コミット**: `dc9de93a`（作業ブランチ `feat/b316-adventure-plaza-beta` `45d00df4`）
- **Dot 静的設計監査受付ID**: `61f6ba4eaa61cb89b5cd8867d047aa73d95d23294805ab5a10f36453d6535457`（着手前提出＋`final-r3` 静的技術指摘反映）

---

## 1. 保護境界・静的検査

- 変更 PowerShell 4 本すべて `>0x7F` 0 バイト・Parser エラー 0 件・BOM なしを確認した。
  - 対象: `configure-beta-runtime.ps1`、`test-configure-beta-runtime.ps1`、`test-b243d2-voxy-and-beta.ps1`、`test-b243c-e3-configs.ps1`
- シード YAML 3 件すべて UTF-8 BOM なし・LF only を確認した。
  - 対象: `ViewDistanceTweaks/config.yml`、`VoxyServerSide/vss-server-config.yaml`、`BetterStructures/ValidWorlds.yml`
- `fugu-player-ux/src/main/resources/config.yml` の既定 `plaza.enabled: false` は不変である。
- `distribution/client-installer/pins.json` の SHA-256 は `2445b0634f8e56064d6752fa5918a14dc73a0ff7cc395d79d8453dd05ea11e63` で不変である。
- 本番 `Desktop\26.2 - コピー`、検証 `slot-1`〜`slot-3`、`distribution/artifacts.lock.json`、`stage-beta-26.2.ps1`、`stage-prod-26.2.ps1`、`fugu-paper-jvm.ps1` には未接触である。
- 本検証記録および参照証跡に秘密値・人間 OP 名は記載していない。

## 2. Stage 1 単体テスト一式

Gradle `--rerun-tasks` の結果は以下である。

| モジュール | suites | tests | failures | errors | skipped |
| --- | ---: | ---: | ---: | ---: | ---: |
| `fugu-core-api` | 46 | 354 | 0 | 0 | 0 |
| `fugu-player-ux` | 48 | 608 | 0 | 0 | 8 |
| `fugu-qol` | 60 | 594 | 0 | 0 | 1 |
| **合計** | **154** | **1,556** | **0** | **0** | **9** |

PowerShell 6 スイートの結果は以下である。

| スイート | 結果 |
| --- | --- |
| `test-configure-beta-runtime.ps1` | `9/9` PASS（`T02` 21 ケース、`T09` は OFF 不注入・欠落検知・正規化込み） |
| `test-b243d2-voxy-and-beta.ps1` | `93/93` PASS |
| `test-b243c-e3-configs.ps1` | `87/87` PASS |
| `test-b243c6-beta-unification.ps1` | `23/23` PASS |
| `test-b315-console-autostart.ps1` | `5/5` PASS |
| `test-fugu-paper-jvm.ps1` | `9/9` PASS（`PASS=9 / SKIP=0 / FAIL=0`） |

## 3. Stage 2 一時コピー統合パック構築＆2回連続ヘッドレス起動スモーク

証跡は [stage2-smoke-result.json](./2026-12-21-B-316-evidence/stage2-smoke-result.json) である。

### 3.1 サーバー束・クライアント束

- サーバー束は合計 543 件（`fileCount=542`）・100 JAR・実秘密ファイル 0 件であった。
- クライアント束は合計 16 件・12 Mod JAR であった。
- `FuguCompanion-0.1.6-S9.jar` の SHA-256 は `c652646491543c864f11245725d025b789e6d64d9eb705c0847b4d01e3a4518a` で、サーバー側とクライアント側で一致した。
- クライアント束の `BOT_HITS=0`、`JIJ_BOT_HITS=0` を確認した。

| 成果物 | バイト数 | SHA-256 |
| --- | ---: | --- |
| `plugins/FuguCore.jar` | 18,566,895 | `0acd968b6df3605f2b7e3afb215b6448dde8e5c3c213e21d5b172d6bb2a29f54` |
| `plugins/FuguPlayerUx.jar` | 1,043,251 | `3d3428d9b9170661dddef8072aa29064ef511f7e68cc298995f9e02e746bdf78` |
| `plugins/FuguQoL.jar` | 985,803 | `2a4acf30afa21b2ef12fd6fde69bdd6ac34b6fbaaaa30cd6c69610ea6d422131` |
| `plugins/FuguCommandHub.jar` | 180,676 | `165950859259d32c5d9cdfc5483c676f76bb7c0863c8a8cbf92a81224c22b702` |
| `plugins/FuguVillagerBridge.jar` | 657,939 | `b197852741943ddadb65c16180ac33a019684511f4bcb2b4a5bf68c27072cb95` |
| `client-mods/FuguCompanion.jar` | 17,891,734 | `c652646491543c864f11245725d025b789e6d64d9eb705c0847b4d01e3a4518a` |
| `media-gateway/packs/FuguUnifiedPack.zip` | 15,549,167 | `c73a24c7af4e0ac5736f9521f81ac23cd39767bb1fa5fb43d42ec0f1a06e1d07` |
| `plugins/ViewDistanceTweaks/config.yml` | 43,661 | `ddf482ae7d0c0360f523bd31eaebe1cfaa2b0fd40107e27a06883a87ecc323c9` |
| `plugins/VoxyServerSide/vss-server-config.yaml` | 3,071 | `0955de65f60b2aa127444ace013e4320cc257051f383da21ccecd7d9b861cb9a` |
| `plugins/BetterStructures/ValidWorlds.yml` | 192 | `5d58a91314d4f550b61a8bab0908b500718bde69ced014b391fa9f26998575b2` |
| `fugu-beta-stage.json` | 162,255 | `cbfbb94a5db74db2a1033296a748a218d92da77b50f08dd53fa861750ed0b16f` |

### 3.2 既定 16G 検査・Gateway・2回連続起動

- 既定 `16G` の `-CheckOnly` は `READY`、JDK 25 フラグ受理の exit code は `0` であった。
- MediaGateway（`38787`）および Worker（`38788`）の `/health` はいずれも `200` であった。
- `FuguUnifiedPack.zip` は 15,549,167 B で、配信内容の SHA-256 がステージ側と一致した。
- Boot 1 は `Done (246.396s)`、Boot 2 は `Done (44.725s)` で、いずれも exit code `0` であった。
- 両 Boot とも `Enabling 100/100`、`[FuguCore] state=ACTIVE` を確認した。
- 両 Boot とも `worldUid=6786e16a-a994-41bd-94ff-59eabe4f8d1a` で、牧場 4 スロットの UUID は再起動後も全一致で保持された。

| 牧場スロット | UUID |
| --- | --- |
| `allay1` | `ab1dd081-6034-4226-8d4d-c2e36a3e8309` |
| `allay2` | `1a7a4e01-4ed7-456b-89ba-5ad7ac5d10ea` |
| `axolotl1` | `ffe7c16d-6351-441c-890f-902c4e44bc51` |
| `tropical1` | `de803450-3e8f-4f01-9621-82bdb66c0fdc` |

- 実ログに `[VSS] LOD service is off (distance 0) in: world fugu_hub (minecraft:fugu_hub)` の出力があり、`fugu_hub/vss-lod` は 0 件であった。
- 両 Boot とも `SEVERE=0` であった。
- スモーク用一時ディレクトリは掃除済みで、`Desktop\fugu-core-ledger-beta` は不在であった。

## 4. Stage 3 実ベータ `Desktop\26.2 beta` 事前退避付き未起動クリーン反映

証跡は [stage3-apply-result.json](./2026-12-21-B-316-evidence/stage3-apply-result.json) である。

- 反映前の実ベータは未起動クリーン状態で 596 件であった。
- `pre-b316-20261221-082050` へ全 596 件をバイト完全一致で退避し、秘密系 20 件は台帳上 `REDACTED_SECRET` として秘匿した。
- 未起動のまま、Stage 2 で固定した候補からビルド成果物 26 件の差分同期を行い、`client-mods-beta` 16 件も同期した。
- `configure-beta-runtime.ps1 -AllowBeta -SkipHumanOps` は `CONFIGURED` で終了した。
- Runtime の `-CheckOnly` は `READY` で、`opsCount=5`、`paperHeap=16G`、`adventurePlazaEnabled=true`、`adventurePlazaAligned=true`、`voxyDedicatedWorldsExcluded=true`、`betterStructuresDedicatedWorldsExcluded=true`、`viewDistanceTuned=true` を確認した。
- Console の `-CheckOnly` は `READY` で、RCON は `25578` であった。
- 既存保護 15 資産と `server.properties` は 1 バイト不変であった。
- `kimi-k2.6`、`--jev-model "jev-1.16.0"`、コンソール自動起動フックの保持を確認した。
- 適用後の実ベータは 597 件で、未起動クリーン状態を維持した。

## 5. 独立パトロール要約

- 計画パトロールは `subq-savant-1.4-free#max` による `GO`（`P0=0 / P1=0 / P2=4 / P3=9`）で、全 P2 4 件および主要 P3 を実装着手前に計画書・設計メモへ反映した。
- コードパトロール Round 1 は異種 4 体で実施し、指摘に対して `Fix-1` / `Fix-1b` / `Fix-2` による是正を行った。
- Round 2 の異種再監査では、`R2班B`（`subq-savant-1.4-free#max`）、`R2班B2`（`muse-ember-1.1#max`）、`R2班C`（`muse-ember-1.1#max`）の全員が `PASS` で、最終判定は `P0=0 / P1=0 / P2=0` であった。

## 6. 検証済み境界と未検証範囲

検証済みの範囲は、Stage 1 の単体テスト一式、Stage 2 の一時コピー統合パック構築・既定 `16G` 検査・Gateway 配信・2回連続ヘッドレス起動スモーク、および Stage 3 の実ベータへの事前退避付き未起動クリーン反映と事後検査である。

以下はまだ未実施であり、本記録の `CLOSED PASS` には含まれない。

- 実 `Desktop\26.2 beta` の初回 `16G` `start.bat` 起動
- LP 71 権限の貼付
- 実クライアントでの冒険者広場への入場およびガードとの対話
- Playit 越しの多人数同時接続

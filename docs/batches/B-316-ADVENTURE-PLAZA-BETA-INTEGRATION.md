# Batch B-316: 冒険者広場（`fugu_hub`）ベータ統合パック組込・100プラグイン専用ワールド保護整合＆実ベータ反映（`B-304` Stage 2 → Stage 3）

- **作成日**: 2026-12-21
- **状態**: `CLOSED`（2026-12-21 CLOSED PASS）
- **作業ブランチ / Worktree / レーン**: `feat/b316-adventure-plaza-beta` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b316-adventure-plaza-beta` / `ses_d6f8cf36bffeMCD6XRPPL5dyvH`
- **基準 `main`**: `7a8ad6eb`（`B-304` 冒険者広場 `e7da0c52` および `B-237` 導線再編 Wave B `dc99f461` 統合後）
- **担当モジュール**: `fugu-core-api`, `fugu-player-ux`, `fugu-qol`, `distribution`, `docs`（作業ブランチ上では `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 非編集）
- **技術設計正本**: [docs/audits/2026-12-21-B-316-adventure-plaza-beta-design.md](../audits/2026-12-21-B-316-adventure-plaza-beta-design.md)
- **関連正本**: [B-304](B-304-ADVENTURE-HUB-PLAZA.md) / [B-311](B-311-BETA-PRELAUNCH-SETUP.md) / [B-313](B-313-BETA-MEMORY-AND-DISTANCE-TUNING.md) / [B-315](B-315-CONSOLE-TARGETS-AND-AUTOSTART.md) / [B-243d-2](B-243D-2-VOXY-LOD-AND-BETA-PACK.md) / [B-243c-e2](B-243C-E2-GIMMICK-STORAGE-CARRY.md) / [ENVIRONMENTS-AND-RELEASE-FLOW.md](../ops/ENVIRONMENTS-AND-RELEASE-FLOW.md)

---

## 1. 状態・ユーザー確認済み事項

- **現在状態**: `CLOSED`（2026-12-21 CLOSED PASS）。
- **ユーザー確認済み仕様（2026-12-21 確定）**:
  1. **JAR既定 OFF 維持＋βランタイム有効化**: `fugu-player-ux/src/main/resources/config.yml` の既定値 `plaza.enabled: false`（Dot R1〜R3 契約）は不変のまま、`configure-beta-runtime.ps1` に `-EnableAdventurePlaza`（既定 `$true`）を追加し、β環境のみ `plugins/FuguPlayerUx/config.yml` の `plaza.enabled: true` を構成・`-CheckOnly` 検査する（`world-name: fugu_hub`・`cast-ticks: 60`・`cooldown-ms: 10000`・`trial-kit.enabled: true`・`regen-practice.enabled: true` は `B-304` 確定値不変）。
  2. **100プラグインβ環境の専用ワールド除外・保護整合**: `fugu_hub` を既存の専用ワールド（`fugu_raid` / `fugu_hunt_arena` / `fugu_lounge`）と同列に、`VoxyServerSide` LOD `0`（空虚256チャンクLOD生成・配信抑止）、`ViewDistanceTweaks` 自動距離調整除外（`exclude: true, chunk-weight: 0.0`）、`BetterStructures` `false`、および**所有確認済み広場ワールド UID（`PlazaAvailabilitySpi#isOwnedPlazaWorld(UUID)`）に対する `FuguQoL` 外部プラグイン改変遮断**（`BigDoors` 扉化・`SimpleCarryOn` ブロック/エンティティ/プレイヤー運搬・`ChestSorter` コンテナ整頓・`SignManager` 看板編集・`VillagerInABukkit`・`Bookshelf`/`Hopplet` 等を OP バイパス含め遮断、未所有の同名ワールドや `plaza.enabled: false` 時は無干渉）へ統合する。
  3. **Stage 2 → Stage 3 未起動クリーン反映**: `%LOCALAPPDATA%\Temp\opencode\` 一時コピーで 100 JAR サーバー束＋12 Mod クライアント束（`B-304`＋`B-237` 最新 `FuguCompanion` 込み）を構築し、**2回連続ヘッドレス起動スモーク（`fugu_hub` 自動構築・`plaza-ownership.yml` 記録・4 SPI シード＆牧場4スロット初期化・再起動 `OWNED_CANDIDATE` 再利用・Voxy/距離除外・`SEVERE=0`）**合格後、全件退避（`%LOCALAPPDATA%\fugu-beta-backups\pre-b316-<timestamp>\`）のうえ実 `C:\Users\12100f\Desktop\26.2 beta` へ未起動クリーン状態のまま最新ビルド成果物・`client-mods-beta`・設定差分を反映する。

---

## 2. ゴール / 非ゴール

### ゴール
1. **所有証明連動の `FuguQoL` 外部プラグイン保護統合（`fugu-core-api` / `fugu-player-ux` / `fugu-qol`）**:
   - `PlazaAvailabilitySpi` に `default boolean isOwnedPlazaWorld(UUID worldUid)`（既定 `false`）を追加し、`PlazaWorldService` で所有確認済み `activeWorldUid` と照合する（`plaza.enabled: false` や未所有同名ワールドでは常時 `false`）。また `PlazaStore` の実行中停止（`onRuntimeUnavailable`）では `PlazaAvailabilitySpi` 登録を解除せず維持し、`isPlazaAvailable()==false` に縮退させつつ `isOwnedPlazaWorld(activeWorldUid)==true` による `FuguQoL` 保護を継続させる（解除は `shutdown()` のみ）。
   - `B243c3ProtectionLookup` および `B243ce2FacilityProbe`（`BigDoors`・`SimpleCarryOn`・`ChestSorter`・`SignManager`・`B-243c-3` ガード群）が所有確認済み広場ワールドを `PROTECTED_ARENA_WORLD` と同等に扱い、一般デフォルト権限 `bigdoors.user.createdoor.*` や OP `simplecarryon.bypass` 等による広場設備・床・牧場個体の破壊・持ち去りを 100% 遮断する（通常の右クリック会話・GUI開放・プレイヤー自身の `/sp` インベントリ整頓は一切妨げない）。
2. **100プラグインβシード＆`configure-beta-runtime.ps1` 更新（純粋 7-bit ASCII・PS 5.1）**:
   - シード正本 `ViewDistanceTweaks/config.yml`（`fugu_hub` `exclude: true, chunk-weight: 0.0`）、`VoxyServerSide/vss-server-config.yaml`（`"fugu_hub": 0`）、`BetterStructures/ValidWorlds.yml`（`fugu_hub: false`）および関連 README / 自己テストを更新する。
   - `configure-beta-runtime.ps1` に `-EnableAdventurePlaza`（既定 `$true`）・`FuguPlayerUx` 設定生成＆読戻し・`ViewDistanceTweaks` `fugu_hub` 冪等注入・既存 `VoxyServerSide`/`BetterStructures` 設定ファイル存在時の `fugu_hub` 冪等注入（アンカー欠落時は `CONFIG_REPLACE_FAILED` exit `1`）・純粋 7-bit ASCII 英語での `BETA-SETUP-GUIDE.txt` 追記・`-CheckOnly` 検査（`adventurePlazaEnabled` / `adventurePlazaAligned` / `voxyDedicatedWorldsExcluded` / `betterStructuresDedicatedWorldsExcluded`）を実装する（`stage-beta-26.2.ps1` は無編集とし同梱 `543` ファイル / `fileCount=542` / `100` JAR を不変維持）。
3. **Stage 2 一時コピー統合パック構築＆2回連続ヘッドレス起動スモーク**:
   - `%LOCALAPPDATA%\Temp\opencode\b316-stage2-*` でサーバー束（100 JAR）＋`client-mods-beta`（12 Mod JAR・16 ファイル）を構築し、既定 `16G` での `-CheckOnly` `READY`＆JDK 25 フラグ受理、およびスモークコピー（`-PaperHeap 4G`・隔離外部台帳）での **Paper 2回連続起動＋Gateway `/health`・統合RP SHA-256 配信＋Boot 1 `fugu_hub` 新規自動構築＆全公共設備/牧場シード＋Boot 2 `OWNED_CANDIDATE` 冪等再読込（`Enabling 100/100`・`FuguCore state=ACTIVE`・`fugu_hub/vss-lod` 未生成・`SEVERE=0`）** を実証する。
4. **Stage 3 実 `C:\Users\12100f\Desktop\26.2 beta` 退避付き未起動クリーン反映**:
   - 機械的クリーン判定ゲート通過確認 → `pre-b316-<timestamp>` 全件バイト照合退避（秘密10件＋RCONパスワードは台帳上 `REDACTED_SECRET`） → 最新 JAR 群・統合 RP・対象シード3件・`fugu-beta-stage.json` 差分同期＆`export-beta-client-mods.ps1 -CleanTarget -SkipBuild` による `client-mods-beta`（16件・旧版残留ゼロ）ミラー同期 → `configure-beta-runtime.ps1 -AllowBeta -SkipHumanOps` 適用（既存 `ops.json`/`whitelist.json` を 1 バイト不変で保持） → `configure-beta-runtime.ps1 -CheckOnly -AllowBeta` `READY` ＆ `configure-console-target.ps1 -CheckOnly -AllowBeta -EnableLocalRcon -RconPort 25578` `READY` 両立確認（既存秘密7本・外部キー3本・`16G` JVM・`--jev-model "jev-1.16.0"`・`kimi-k2.6`・コンソール裏自動起動フック・RCON `25578`・`init-approval`・OP 5名を完全保持し、未起動クリーン状態を維持）。

### 非ゴール
- `fugu-player-ux/src/main/resources/config.yml` 既定 `plaza.enabled: false` の変更、または `B-304` 確定数値・仕様の変更。
- `stage-beta-26.2.ps1`・`stage-prod-26.2.ps1`・`fugu-paper-jvm.ps1` の変更。
- 実 `Desktop\26.2 beta` での Paper 仮起動（初回 `start.bat` 実行時までワールド・DB・`logs`・外部台帳未生成のクリーン状態を維持）。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/`（`pins.json` 含む）・`distribution/artifacts.lock.json`・検証 `slot-1`〜`slot-3`・本番DB・秘密値露出・テストでの人間OP名5名使用（Stage 4 は本番明記まで完全待機）。

---

## 3. ロックした判断

1. **所有証明なしの名前決め打ち遮断をしない**: `FuguQoL` 側の広場保護は `worldName.equals("fugu_hub")` の無条件決め打ちではなく、`PlazaAvailabilitySpi#isOwnedPlazaWorld(UUID)` を通じて `PlazaOwnershipStore` 照合済みの `activeWorldUid` のみを保護対象とする（Dot R1〜R3 の「既定OFF・未所有同名ワールド無干渉」契約と完全整合）。
2. **Profile S クラスロード隔離維持**: `fugu-qol` の公開シグネチャには `dev.fugu.api.plaza.*` 型を露出させず、パッケージプライベート `B243c3SpiBridgeHelper` 内で `try/catch (LinkageError | RuntimeException)` により安全照会する。
3. **純粋 7-bit ASCII・Fail-Closed**: 変更する PowerShell スクリプト（`configure-beta-runtime.ps1` / `test-configure-beta-runtime.ps1` / `test-b243d2-voxy-and-beta.ps1` / `test-b243c-e3-configs.ps1`）は純粋 7-bit ASCII（`>0x7F` 0バイト・BOMなし）・PowerShell 5.1 Parser エラー 0 件を厳守する。
4. **既存β資産・先行バッチ（`B-311`/`B-313`/`B-314`/`B-315`/`B-237`）完全両立**: Stage 3 反映前後で既存の内部共有秘密7本・外部APIキー3本・`setup-beta-keys.*`・`purchase-orders.init-approval`・`ops.json`・`whitelist.json` の計15ファイルは1バイトも変更せず、`server.properties` の `rcon.port=25578` / `rcon.password` や `start.bat`/`start.ps1` の `-Xms16G -Xmx16G`＆Webコンソール裏自動起動マーカーも完全保持する。

---

## 4. 手順 / レーン分割（ファイル完全非重複・自己検証禁止）

1. **計画書・設計メモ作成＆Dot監査パス提出＋独立計画パトロール**（指揮官 → Dotキュー提出＋`subq-savant-1.4-free#max` Read-Only 計画監査）
2. **並列実装 Stage A（`opencode-go/muse-ember-1.1#max` × 4 レーン並列・ファイル完全非重複）**:
   - **Lane A1（広場所有照会 SPI）**: `fugu-core-api/.../PlazaAvailabilitySpi.java`, `fugu-player-ux/.../PlazaWorldService.java`, `fugu-player-ux/.../PlazaWorldServiceOwnershipTest.java`
   - **Lane B（100プラグイン専用ワールド除外シード＆設定テスト）**: `distribution/configs/b243c/ViewDistanceTweaks/config.yml`, `distribution/configs/b243c-1/README.md`, `distribution/configs/b243c-extra/B-243d-2/VoxyServerSide/vss-server-config.yaml`, `distribution/configs/b243c-extra/B-243d-2/README.md`, `distribution/scripts/test-b243d2-voxy-and-beta.ps1`, `distribution/configs/b243c-extra/B-243c-e3/BetterStructures/ValidWorlds.yml`, `distribution/configs/b243c-extra/B-243c-e3/README.md`, `distribution/scripts/test-b243c-e3-configs.ps1`
   - **Lane C（`configure-beta-runtime.ps1` 拡張）**: `distribution/scripts/configure-beta-runtime.ps1`
   - **Lane D（`test-configure-beta-runtime.ps1` 拡張）**: `distribution/scripts/test-configure-beta-runtime.ps1`
3. **実装 Stage B（Lane A1 完了後・`opencode-go/muse-ember-1.1#max`）**:
   - **Lane A2（`FuguQoL` 所有確認済み広場保護統合＆単体テスト）**: `fugu-qol/.../b243c3/{B243c3SpiBridgeHelper,B243c3ProtectionLookup}.java`, `fugu-qol/.../b243ce2/{B243ce2FacilityProbe,B243ce2BigDoorsGuard,B243ce2SimpleCarryOnGuard,B243ce2ChestSorterGuard}.java`, `fugu-qol/src/test/.../{B243c3ProtectionLookupTest,B243ce2OwnedPlazaProtectionTest}.java`
4. **Stage 1 単体テスト一式実行**:
   - Gradle: `:fugu-core-api:test :fugu-player-ux:test :fugu-qol:test --rerun-tasks --no-daemon`
   - PowerShell: `test-configure-beta-runtime.ps1`, `test-b243d2-voxy-and-beta.ps1`, `test-b243c-e3-configs.ps1`, `test-b243c6-beta-unification.ps1`, `test-b315-console-autostart.ps1`, `test-fugu-paper-jvm.ps1`
5. **Stage 2 一時コピー統合パック構築＆2回連続ヘッドレス起動スモーク（`%LOCALAPPDATA%\Temp\opencode\b316-stage2-*`）**:
   - `stage-beta-26.2.ps1`（100 JAR・543ファイル）＋`export-beta-client-mods.ps1`（12 Mod・16ファイル、`BOT_HITS=0`）構築
   - `configure-beta-runtime.ps1` 既定 `16G` `-CheckOnly` `READY`＆JDK 25 フラグ受理 → スモークコピー（`-PaperHeap 4G`・隔離台帳）で Gateway/Worker `/health` 200・統合RP SHA-256 配信・Paper 2回連続起動（Boot 1 `fugu_hub` 自動構築＆全SPI/牧場4枠シード → Boot 2 `OWNED_CANDIDATE` 再読込・`fugu_hub/vss-lod` 未生成・`SEVERE=0`）確認＆一時ディレクトリ片付け
6. **Stage 3 実 `Desktop\26.2 beta` 退避付き未起動クリーン反映**:
   - クリーン判定ゲート確認 → `pre-b316-<timestamp>` 全596件バイト照合退避（秘密秘匿） → 最新ビルド成果物・シード3件・`fugu-beta-stage.json` 差分同期＋`export-beta-client-mods.ps1 -CleanTarget -SkipBuild` による `client-mods-beta`（16件）ミラー同期 → `configure-beta-runtime.ps1 -AllowBeta -SkipHumanOps` 適用 → `configure-beta-runtime.ps1 -CheckOnly -AllowBeta` ＆ `configure-console-target.ps1 -CheckOnly -AllowBeta -EnableLocalRcon -RconPort 25578` 両方 `READY`・既存15資産バイト不変・未起動クリーン（597ファイル）確認
7. **異種混成4体独立パトロール（`muse-ember-1.1#max` × 3 ＋ `subq-savant-1.4-free#max` × 1、Read-Only）** → 検証記録・パトロール記録作成 → 本計画書 `CLOSED PASS` 化 → `merge` リース＆`check-main-clean` で `main` 統合・`STATUS.md`/`NEXT-CONTEXT.md` 更新 → リース解放・`lane-done`・worktree 片付け

---

## 5. 完了条件

- [x] 本計画書・設計メモを作成し、実装前に Dot 監査へパス提出済み＆独立計画パトロール `P0=0 / P1=0` 確認済み
- [x] `:fugu-core-api:test` / `:fugu-player-ux:test` / `:fugu-qol:test`（`--rerun-tasks`）が失敗 0・エラー 0 で全件 PASS し、未所有ワールド非干渉＆所有確認済み広場での `BigDoors`/`SimpleCarryOn`/`ChestSorter`/`SignManager`/`B-243c-3` 遮断が単体テストで実証されている
- [x] 変更 PowerShell スクリプト 4 本すべて純粋 7-bit ASCII（`>0x7F` 0バイト・BOMなし）・PS 5.1 Parser 構文エラー 0 件、設定シード 3 件すべて UTF-8 BOMなし・LF
- [x] PowerShell 単体テスト 6 スイート（`test-configure-beta-runtime` 9/9 / `test-b243d2-voxy-and-beta` 93/93 / `test-b243c-e3-configs` 87/87 / `test-b243c6` 23/23 / `test-b315-console-autostart` 5/5 / `test-fugu-paper-jvm` 9/9）全件 PASS
- [x] Stage 2 一時コピーで 100 JAR サーバー束（543件・`fileCount=542`）＋12 Mod クライアント束（16件・`BOT_HITS=0`）構築、既定 `16G` `-CheckOnly` `READY`、および Paper 2回連続ヘッドレス起動スモーク PASS（両 Boot `Enabling 100/100`・`FuguCore state=ACTIVE`・Boot 1 `fugu_hub` 生成＆`plaza-ownership.yml` 記録＆牧場4枠/全SPIシード完了・Boot 2 `OWNED_CANDIDATE` 再読込・`fugu_hub/vss-lod` 未生成・Gateway `/health` 200＆RP SHA-256 一致・`SEVERE=0`）
- [x] Stage 3 実 `Desktop\26.2 beta` で事前退避（全596件バイト一致・秘密 `REDACTED_SECRET`）完了、最新 JAR・`client-mods-beta`（`B-304`＋`B-237` 最新 `FuguCompanion` 込み）・`FuguPlayerUx` `plaza.enabled: true`・専用ワールド除外3件反映、`configure-beta-runtime.ps1 -CheckOnly -AllowBeta` と `configure-console-target.ps1 -CheckOnly` がともに `READY`、既存秘密/外部キー/OP等15件バイト不変、未起動クリーン状態維持
- [x] 独立 Read-Only パトロール 4 体（`muse-ember-1.1#max` × 3 ＋ `subq-savant-1.4-free#max` × 1）全員 `P0=0 / P1=0` 合格
- [x] 本番 `Desktop\26.2 - コピー`・`distribution/client-installer/`（`pins.json`）・`artifacts.lock.json`・`stage-prod-26.2.ps1`・検証 `slot-1`〜`slot-3` 未接触、秘密値露出ゼロ、テストでの人間OP名5名不使用
- **未検証明記**: 実 `Desktop\26.2 beta` 初回 `start.bat`（`-Xms16G -Xmx16G`）実起動と LP 71 権限貼付後の友達実クライアント接続・冒険者広場手触り目視、Playit トンネル越しの多人数同時接続

---

## 6. 実装サブエージェントへの依頼契約

詳細は [2026-12-21-B-316-adventure-plaza-beta-design.md](../audits/2026-12-21-B-316-adventure-plaza-beta-design.md) §2〜§5 の凍結契約に従う。各実装サブエージェント（`opencode-go/muse-ember-1.1#max`）は割り当てファイル以外を一切編集せず、ビルド・テスト・実ベータ操作・git commit を行わない（検証は指揮官の単体/Stage 2ハーネスおよび独立パトロール4体が実施する）。

---

## 7. 完了・検証証跡サマリ

- **main 統合コミット**: `dc9de93a`（作業ブランチ `feat/b316-adventure-plaza-beta` `45d00df4`）
- **判定**: `CLOSED PASS`（2026-12-21）
- **検証記録**: [2026-12-21-B-316-verification.md](../audits/2026-12-21-B-316-verification.md)
- **計画パトロール記録**: [2026-12-21-B-316-plan-patrol.md](../audits/2026-12-21-B-316-plan-patrol.md)（`subq-savant-1.4-free#max`、`GO` `P0=0 / P1=0 / P2=4 / P3=9` → 全 P2 反映）
- **コードパトロール記録**: [2026-12-21-B-316-code-patrol.md](../audits/2026-12-21-B-316-code-patrol.md)（Round 2 異種再監査 全員 `PASS`、最終 `P0=0 / P1=0 / P2=0`）
- **単体テストログ**: [2026-12-21-B-316-unit-tests.log](../audits/2026-12-21-B-316-unit-tests.log)
- **Stage 2 証跡 JSON**: [stage2-smoke-result.json](../audits/2026-12-21-B-316-evidence/stage2-smoke-result.json)
- **Stage 3 証跡 JSON**: [stage3-apply-result.json](../audits/2026-12-21-B-316-evidence/stage3-apply-result.json)
- **未検証範囲**: 実 `Desktop\26.2 beta` 初回 `16G` `start.bat` 起動・LP 71 権限貼付・実クライアントでの広場入場／ガード対話・Playit 越しの多人数同時接続（検証記録 §6 に明記）。

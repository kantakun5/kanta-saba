# Batch B-243c: 外部 Paper 26.2 プラグイン 選定31 JAR のピン留め・検証スロット導入・Fugu 競合検証

- **状態**: `IN PROGRESS`（計画起票・実装着手）
- **作成日**: 2026-12-20
- **ユーザー依頼（2026-12-20）**: 「一旦計画書を作って実装を頑張ってしよう」→ 保留分のうち **B-243c 選定分まとめて** を選択
- **関連**:
  - [B-243 確定スコープ一覧（31 JAR 正本）](../audits/2026-12-13-B-243-selected-scope-and-links.md)
  - [B-243 追加候補34件 適合診断](../audits/2026-12-13-B-243-additional-34-links-audit.md)
  - [B-243 成分抽出＆マスタ決定台帳](../audits/2026-12-13-B-243-master-ingredient-decisions.md)
  - [B-243a 計画書](./B-243A-ENCHANT-AND-QOL-REBUILD.md) / [B-243a KantaLab ショーケース](./B-243A-KANTALAB-QOL-SHOWCASE.md)
  - [PARALLEL-SESSIONS](../ops/PARALLEL-SESSIONS.md)
- **担当モジュール**: `distribution`（ピン留め・マニフェスト・検証スロット用ステージ／復元・ライブ検証）／`docs`（計画・監査）
- **作業ブランチ / worktree**: `feat/b243c-external-plugins` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243c-external-plugins`（起点 `main` `042951e7`）
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、本番 Gateway／playit、本番プレイヤー DB／`playerdata`／`bags.yml`、`secrets/`、`ai-worker/`、`.env` の値は未接触・非出力。検証は `slot-2` 優先（競合時は `slot-3`）で予約キューを使用し、変更前バックアップ＋SHA-256 復元後にリース解放。人間 OP 名 5 名は不使用（ボットは `fugubot1`〜`fugubot3` のみ）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。

---

## 1. ゴール / 非ゴール

### ゴール
1. `2026-12-13-B-243-selected-scope-and-links.md` の確定 **31 JAR** を、既存本番/検証 BOM（`artifacts.lock.json`・`pins.json`）と分離した **B-243c 専用マニフェスト**へ、バージョン・取得元・サイズ・**SHA-512（Modrinth 公式）＋SHA-256（実ファイル）**付きで固定する。
2. 31 JAR を再現可能に取得・完全性検証するピンスクリプトを追加する（未取得ならダウンロード、既存ならハッシュ検証のみ）。
3. 31 JAR の静的検証を追加する：JAR 内 `plugin.yml` / `paper-plugin.yml` のプラグイン名・メインクラス・API バージョン・hard/soft depend・コマンド一覧を抽出し、**必須依存の閉包**（31 JAR＋検証スロット既存ベースラインで充足）、**プラグイン名／コマンド衝突**（Fugu モジュール・既存ベースライン含む）、**同じ配置先ファイル名の衝突**を機械検査する。
4. 検証スロット専用の **ステージ／復元スクリプト**を追加する：`slot-2`（または `slot-3`）のプラグイン＋設定を外部バックアップへ退避し、31 JAR と安全側設定テンプレートを配置、終了時に **SHA-256 一致で原状復元**する。本番パスは実パス解決後に拒否する。
5. 全 31 JAR＋検証ベースライン Fugu 群を同時ロードした **実 Paper 26.2 起動・プラグインロード・主要コマンド＋Fugu 回帰のライブ検証シナリオ**を追加し、**2 回連続 PASS** の証跡（起動ログ、RCON 返答、ロード一覧、復元 SHA-256）を保存する。
6. 31 JAR の安全設定テンプレート（必要なもののみ）を `distribution/configs/b243c/` に置き、危険な既定値（例：Plan の Web サーバー公開、Maintenance の即時メンテ突入、チャット横取り等）を検証・将来配備時に事故らない値へ固定する。既存プラグインの設定（TAB/LuckPerms/VaultUnlocked/AxMinions/PacketEvents 等）は上書きしない。
7. 独立パトロール4体（Read-Only、Ember×3＋SubQ Savant×1）P0=0/P1=0、監査記録 `docs/audits/2026-12-20-B-243c-verification.md` 作成、計画書 `CLOSED PASS` 化、`main` 統合・レーン/worktree 片付けまで完了する。

### 非ゴール
- **本番配備・本番 BOM 変更は行わない**（`26.2 - コピー`・`pins.json`・`artifacts.lock.json`・本番用 `stage-prod-26.2.ps1` の本番経路変更は B-092 等の別ゲート・別会話の明示 OK 時のみ）。
- **追加候補34件からの追加選定分**（MyFurniture/SCore、BigDoors、Swinging Lanterns、Leash Fences、Universal Cutter、No Build Limit、WorldEditDisplay、SignManager、BetterStructures、Voxy、Bigger Stack Size/lib-5555ff、SimpleCarryOn、ChestSorter、Simple Enderchest、Sleep、FarmAssistReboot、Custom Breed Cooldown、Better Boat Movement、Freecam、NotEnoughGlints、Slumber、AntiRedstoneClock、StackMob、UltraChunkCollector、ClearLaggEnhanced、Open Inventory、AdvancedReplay）および **B-243d クライアント Fabric Mod** は本バッチ対象外（後続 `B-243c-2` / `B-243d` として分離）。
- Fugu ネイティブ実装 `B-243b`（MultiMine）、`B-244`（FuguCards）、TBD バッチ、KantaLab 更新。
- 外部プラグインの全ゲーム内機能の網羅的バランス調整・値段/確率等の仕様変更・ユーザー実機目視確認（最終目視はユーザー担当）。本バッチは **起動・ロード・依存・衝突・安全設定・代表コマンド・Fugu 回帰** を証拠付きで検証し、未実施の個別機能は監査記録に明記する。
- Java モジュール（`fugu-*`）への機能追加・改修（今回 `distribution` と docs のみ）。

---

## 2. ロックした判断（このバッチで変えないこと）

1. **対象は確定31 JARのみ**（下記 §3）。追加34件の選定分は混ぜない。追加候補のうち見送り確定（LogBlock / zAuctionHouse / CollisionDisabler / Transfer Pet / LagAssist / Realistic Survival 外部版等）は導入しない。
2. **既存 BOM と分離**:
   - 新規 `distribution/manifests/b243c-external-plugins.json` が唯一の正本。`distribution/artifacts.lock.json`・`distribution/client-installer/pins.json`・`distribution/manifests/platform-s0-s3.json` は変更しない。
   - ピン済み JAR の保存先は `distribution/artifacts/b243c/`（`*.jar` は既存 `.gitignore` により非コミット）。コミット対象はマニフェスト・スクリプト・設定テンプレート・検証コード・docs のみ。
3. **ハッシュ固定**: Modrinth API が返す公式 `sha512` と、実際に取得した JAR の `sha256` の**両方**をマニフェストに記録し、ピンスクリプトは両方を検証する。サイズ・ファイル名・URL・バージョン ID も一致必須。
4. **既存プラグイン設定の保持**: アップグレード対象（TAB / LuckPerms / VaultUnlocked / AxMinions / PacketEvents）と既存ベースラインの設定ディレクトリは、検証ステージで**上書きしない**（JAR のみ差し替え）。新規プラグインの設定は、危険な既定値を避ける最小テンプレートがある場合のみ `distribution/configs/b243c/` から配置し、それ以外は検証スロット内で初回生成させる（生成結果はバックアップし復元時に削除）。
5. **安全側の検証設定**:
   - Plan の内蔵 Web サーバーは検証中に外部公開しない（無効化または `127.0.0.1` 限定。実装時に設定キーを確認して決定し監査記録へ明記）。
   - Maintenance は自動メンテナンスを開始しない（コマンド・プラグインロードのみ確認）。
   - 新規プラグインの既定でサーバーをロック・キック・ワールド変更・大量生成する機能は検証中に発動させない。
   - ゲーム内仕様に関わる値変更（価格・確率・上限等）は行わない。
6. **検証スロット運用**: `slot-2` を第一候補（使用中なら `slot-3`）。`fugu-coord.ps1` の `verify-server,gui-client` リソースを取得して実行し、バックアップはスロット外（`%LOCALAPPDATA%\Temp\opencode\` 配下）へ SHA-256 記録付きで保存。実行後に JAR・設定・削除ファイルをバイト一致で復元し、リースを解放する。
7. **プラグイン名・コマンド衝突**: Fugu モジュール名・コマンド（`/qol`, `/beds`, `/chunkloader`, `/menu`, `/fugu`, `/ah`, `/shop` 等）と衝突する場合は Fugu 側優先で設定／無効化を検討し、無断で Fugu コマンドを譲らない。解決不能な衝突は FAIL として監査記録に明記する。
8. **既知環境依存**: 既存の `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`・`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence` は既知 skip/失敗として扱い、新規失敗と区別する。Java コード未変更のため Gradle 全件再実行は必須としないが、`distribution` の新規自己テスト＋該当スクリプト検査は必須。
9. **記録制限**: 作業ブランチでは計画書・監査記録のみ更新。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は `main` 統合時に別途更新する。

---

## 3. 対象 31 JAR（確定内訳）

保存先・正本はマニフェスト `distribution/manifests/b243c-external-plugins.json`。バージョン・バージョン ID・URL は `2026-12-13-B-243-selected-scope-and-links.md` §3 に一致させる。

| 区分 | # | プラグイン | 版 | ファイル名 | 備考 |
|---|---:|---|---|---|---|
| 新規 運用・保護 (8) | 1 | CoreProtect | 25.0 | `CoreProtect-CE-25.0.jar` | Q-23 調査棒の連携先 |
| | 2 | Chunky | 1.5.120 | `Chunky-Paper-1.5.120.jar` | ChunkyBorder の必須依存 |
| | 3 | ChunkyBorder | 1.2.87 | `ChunkyBorder-Paper-1.2.87.jar` | 境界は未設定のまま |
| | 4 | AxInventoryRestore | 3.19.0 | `AxInventoryRestore-3.19.0.jar` | 復元機能は設定確認 |
| | 5 | WorldEdit | 7.4.6 | `worldedit-bukkit-7.4.6.jar` | |
| | 6 | WorldGuard | 7.0.19 | `worldguard-bukkit-7.0.19.jar` | WorldEdit 必須 |
| | 7 | ViewDistanceTweaks | 2.19.1-RELEASE | `view-distance-tweaks-2.19.1-RELEASE.jar` | 既定は待機のみ確認 |
| | 8 | FreedomChat | 1.7.9 | `FreedomChat-Paper-1.7.9.jar` | |
| 旧引き継ぎ (12) | 9 | ImageFrame | 2026.1.6 | `ImageFrame-2026.1.6.0.jar` | |
| | 10 | InteractionVisualizer | 2026.1.5 | `InteractionVisualizer-2026.1.5.0.jar` | |
| | 11 | VeinMiner | 2.14.1 | `veinminer-paper-2.14.1.jar` | 効率強化/MultiMine と競合確認 |
| | 12 | VeinMiner Enchantment | 2.14.1 | `veinminer-enchant-2.14.1.jar` | VeinMiner 必須 |
| | 13 | Villager in a Bucket | 1.6.4 | `VillagerInABukkit-paper-1.6.4.jar` | Fugu 3D 商人誤捕獲防止を確認 |
| | 14 | SilkSpawners | 3.1.0 | `SilkSpawners_v2.jar` | |
| | 15 | TreeRecovery | 3.3 | `treerecovery-3.3.jar` | |
| | 16 | Hopplet | 0.1.22 | `Hopplet-0.1.22.jar` | |
| | 17 | Bookshelf | 2026.1.4 | `Bookshelf-2026.1.4.0.jar` | ライブラリ |
| | 18 | Magnetic | 3.17.0-26.1+paper | `magnetic-3.17.0-26.1+paper.jar` | ペット/ミニオン回収競合確認 |
| | 19 | MinecartTrains | 1.4.3 | `MinecartTrains-1.4.3.jar` | beta・PuddingAPI 必須 |
| | 20 | PuddingAPI | 2611162255 | `PuddingAPI-2611162255.jar` | beta・MinecartTrains 依存 |
| 管理・チャット (5) | 21 | InteractiveChat | 2026.1.3 | `InteractiveChat-2026.1.3.0.jar` | PlaceholderAPI 必須 |
| | 22 | IC DiscordSRV Addon | 2026.1.3 | `InteractiveChatDiscordSrvAddon-2026.1.3.0.jar` | InteractiveChat + DiscordSRV 必須 |
| | 23 | Maintenance | 5.1.1 | `Maintenance-Paper-5.1.1.jar` | 検証中はメンテ開始しない |
| | 24 | MiniMOTD | 2.2.5 | `minimotd-paper-2.2.5.jar` | |
| | 25 | Plan | 5.9+build.3945 | `Plan-5.9-dev-build-3945.jar` | beta・Web サーバーを公開しない |
| 既存更新 (6) | 26 | GSit | 3.9.0 | `GSit-3.9.0.jar` | ベースラインに無い場合は新規追加 |
| | 27 | LuckPerms | v5.5.95-bukkit | `LuckPerms-Bukkit-5.5.95.jar` | 5.5.65 → 更新 |
| | 28 | TAB | 6.2.1 | `TAB v6.2.1.jar` | 6.1.0 → 更新 |
| | 29 | VaultUnlocked | 2.21.0 | `VaultUnlocked-2.21.0.jar` | 2.20.2 → 更新 |
| | 30 | AxMinions | 1.0.21 | `AxMinions-1.0.21-all.jar` | 1.0.20 → 更新 |
| | 31 | PacketEvents | 2.15.1+spigot | `packetevents-spigot-2.15.1.jar` | 2.13.0 → 更新 |

- 依存閉包（hard）: ChunkyBorder→Chunky、VeinMiner Enchantment→VeinMiner、MinecartTrains→PuddingAPI、IC DiscordSRV Addon→InteractiveChat＋DiscordSRV（ベースライン）、InteractiveChat→PlaceholderAPI（ベースライン）。実際の JAR 記述子で最終確認する。

---

## 4. 実装構成（新規ファイル中心・共有スクリプト非改変）

できるだけ既存の共有スクリプト（`stage-prod-26.2.ps1` 等）は編集せず、`distribution` へ B-243c 専用の追加ファイルで実装する（他レーンとの競合最小化）。

1. `distribution/manifests/b243c-external-plugins.json`
   - schemaVersion、batch、generatedAt、sourceDoc、policy、`artifacts[]`（id/group/pluginName/version/versionId/projectId/filename/size/sha512/sha256/url/localPath/upgradeOf 等）。
2. `distribution/scripts/pin-b243c-external-plugins.ps1`
   - `-VerifyOnly` / `-OutDir` / `-Manifest` 対応。curl.exe で欠落分のみ取得、サイズ・SHA-512・SHA-256 不一致で停止。取得後に `b243c` サブディレクトリへ保存。
3. `distribution/scripts/verify-b243c-static.ps1`（または同等の検査スクリプト）
   - 31 JAR 存在＋ハッシュ＋マニフェスト整合
   - JAR 内記述子（`plugin.yml` / `paper-plugin.yml`）のプラグイン名・主要・api-version・depend/softdepend/loadbefore/provides・commands 抽出
   - 必須依存閉包（31＋検証ベースライン JAR から抽出した既知プラグイン名）
   - プラグイン名重複・配置ファイル名衝突・コマンド／エイリアス衝突（Fugu／ベースライン／31 内）
   - 結果を JSON 出力（`--out` / `-Out`）。
4. `distribution/configs/b243c/`（必要最小限）
   - Plan（Web 公開抑止）、Maintenance（自動メンテ無効）、必要と判明したプラグインの安全側テンプレート。既存設定は含めない／上書きしない。
5. `distribution/scripts/b243c-stage-external-plugins.ps1`
   - `-Mode stage|restore|verify`、`-Target`（`slot-2` / `slot-3` 等、本番パス拒否）、`-BackupRoot`
   - stage: 変更前のプラグイン JAR・対象プラグイン設定ディレクトリ・関連設定を外部バックアップへ SHA-256 台帳付きで退避 → 更新/新規 JAR 配置 → テンプレート配置 → 配置台帳を保存
   - restore: 台帳照合のうえ追加物削除・退避物復元、全ファイル SHA-256 一致確認。失敗時は明示エラーで中断し台帳を残す。
6. `distribution/live-test/scenarios/b243c-external-plugins.mjs`
   - RCON＋fugubot1/2 で起動・ロード・主要コマンド・Fugu 回帰を検証（予算内）。
   - `plugins` / `paper plugins` で 31＋Fugu ベースラインのロード確認
   - 安全な範囲のプラグインコマンド・応答確認（JAR 記述子から確認したコマンドのみ、破壊的コマンドは実行しない）
   - `/fugu balance`、チャット疎通、既存 Fugu コマンド応答の回帰
   - 起動ログの欠落依存・enable 失敗・致命的例外がないこと、Fugu/Via エラー0
7. `distribution/scripts/verify-b243c-external-plugins.ps1`
   - `slot-2` 優先の予約キュー（`verify-server,gui-client`）を取得
   - 静的検証 → stage → `live-test.ps1 -Scenario b243c-external-plugins -NoCoord` を **2 回連続** → restore（SHA-256 検証）→ lease 解放（finally）
   - Paper 起動ログ、RCON 結果、プラグイン一覧、Plan ポート非公開確認、復元検証を `docs/audits/2026-12-20-B-243c-evidence/run-<n>/` と summary JSON に保存
   - 本番パス拒否、タイムアウト時も restore/lease 解放を保証
8. `distribution/scripts/test-b243c-external-plugins.ps1`（自己テスト）
   - マニフェスト解析、ハッシュ不一致拒否、依存閉包/衝突検出の陽性・陰性ケース、本番パス拒否、stage/restore のダミーディレクトリ往復（実スロットを使わない）。

### レーン分割（ファイル非重複・並列実装）
- **実装レーン A（ember-max）**: マニフェスト作成・ピン取得・スクリプト 2/3・自己テストの静的部品（上記 1,2,3,8）。31 JAR を実際に `distribution/artifacts/b243c/` へ取得し SHA-256 を確定。記述子・依存・衝突の静的検査結果を報告。
- **実装レーン B（ember-max）**: ステージ／復元スクリプト・安全設定テンプレート・ライブシナリオ・ラッパー（上記 4,5,6,7）。マニフェストのスキーマと保存先パスを共有契約として先に固定し、A と並列着手可能。プラグイン実物の設定キー確認が必要な部分は A の取得完了後に調整。
- 可能なら A 完了後に B が実 JAR で設定テンプレートを詰める。ファイル重複を避け、同一ファイルを 2 体に触らせない。

---

## 5. 手順

1. 計画書コミット（本ファイル）。
2. 実装レーン A/B を並列起動し、上記 1〜8 を実装・静的検証。
3. 実装完了後、指揮官がピン取得＋静的検証＋自己テストを実行し PASS 確認。
4. `fugu-coord` で `slot-2`（競合時 `slot-3`）のリソースを取得し、ラッパーで **ライブ 2 回連続 PASS**。失敗時は原因を修正し再実行。スロット復元 SHA-256 一致とリース解放を確認。
5. メディア/UI 変更は無いが、起動ログ・RCON 結果・一覧・復元証跡を監査ディレクトリへ保存。
6. 独立パトロール 4 体（Read-Only・新規・Ember×3＋SubQ Savant×1）：
   - A: マニフェスト・ピン・ハッシュ・31件完全一致
   - B: ステージ/復元・安全設定・本番パス拒否・保護境界
   - C: ライブシナリオ・証跡・2回連続 PASS・Fugu 回帰
   - D: 敵対的横断（スコープ逸脱・追加34件混入・既存 BOM/本番未変更・docs整合）
   P0/P1 指摘は ember-max で修正→再確認。
7. 監査記録 `docs/audits/2026-12-20-B-243c-verification.md` 作成、計画書 `CLOSED PASS` 化（追記のみ）。
8. コミット → merge リース取得 → `check-main-clean` → 最新 `main` 取込・競合解消 → 必要なら再検証 → `main` 統合。
9. `main` 統合記録（`STATUS.md`/`NEXT-CONTEXT.md` 更新含む）を別コミット、merge リース解放、`lane-done`、worktree 片付け。

---

## 6. 完了条件

- [ ] 専用マニフェストに 31 JAR が正確に記載され、SHA-512＋SHA-256＋サイズ一致（31/31）
- [ ] ピンスクリプトが未取得→取得→ハッシュ検証、破損時停止を自己テストで確認
- [ ] 静的検証で必須依存閉包 0 欠落、プラグイン名・ファイル名・コマンド衝突 0（既知の許容のみ明記）
- [ ] 安全設定テンプレート（Plan/Maintenance 等）が検証スロットで有効、既存設定を上書きしない
- [ ] 検証スロットで全 31＋Fugu ベースライン同時ロード、Paper 起動、Fugu 回帰、主要コマンド検証が **2 回連続 PASS**
- [ ] 実行後にスロットのプラグイン・設定が **SHA-256 完全復元**、リース解放済み
- [ ] 自己テスト PASS、独立パトロール4体 **P0=0 / P1=0**
- [ ] 監査記録（対象一覧・ハッシュ・ロード結果・検証内容・未検証事項・復元証跡）作成、計画書 `CLOSED PASS`
- [ ] `main` 統合・`check-main-clean`・レーン/worktree 片付け、保護対象未接触・`.env` 等非出力
- [ ] **未検証として明記**: 各プラグインのゲーム内機能の網羅的な実プレイ・見た目最終確認、本番配備、追加34件・クライアント Mod

---

## 7. 実装チャットへの依頼文（要約）

- 対象は `docs/batches/B-243C-EXTERNAL-PAPER-PLUGINS.md` の §3/§4。31 JAR の固定・検証スロット用の追加ファイル実装のみで、`stage-prod-26.2.ps1` や `artifacts.lock.json`・`pins.json`・Java モジュール・本番/検証スロットの永続変更は禁止。
- 実装後は変更ファイル一覧・実行したコマンド・静的検証結果・未解決事項を簡潔に報告すること。自己検証を合格扱いせず、実機ライブ検証は指揮官が予約キュー経由で実施する。

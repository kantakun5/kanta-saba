# Batch B-243c: 外部 Paper 26.2 プラグイン 選定31 JAR — 共通基盤＋5分割実行計画

- **状態**: `CLOSED PASS`（2026-12-20 共通基盤完了・検証済み・`main` 統合。後続の5分割 `B-243c-1`〜`5` および横断統合仕上げ `B-243c-6` もすべて `CLOSED PASS`・`main` 統合完了）
- **作成日**: 2026-12-20
- **ユーザー依頼（2026-12-20）**: 「一旦計画書を作って実装を頑張ってしよう」→ 保留分のうち **B-243c 選定分まとめて**を選択。その後「**5分割して各分割をセッションでわけたい**」との指示により、本バッチは **共通基盤** と **5つのサブバッチ（別セッション実行）** に分割した。
- **関連**:
  - [B-243 確定スコープ一覧（31 JAR 正本）](../audits/2026-12-13-B-243-selected-scope-and-links.md)
  - [B-243 追加候補34件 適合診断](../audits/2026-12-13-B-243-additional-34-links-audit.md)
  - [B-243 成分抽出＆マスタ決定台帳](../audits/2026-12-13-B-243-master-ingredient-decisions.md)
  - [B-243a 計画書](./B-243A-ENCHANT-AND-QOL-REBUILD.md) / [B-243a KantaLab ショーケース](./B-243A-KANTALAB-QOL-SHOWCASE.md)
  - [PARALLEL-SESSIONS](../ops/PARALLEL-SESSIONS.md)
- **担当モジュール**: `distribution`（共通マニフェスト・ピン留め・静的検証・検証スロット用ステージ／復元・ライブ検証基盤・自己テスト）／`docs`（計画・監査）
- **作業ブランチ / worktree**: `feat/b243c-external-plugins` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243c-external-plugins`（起点 `main` `042951e7`）
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、本番 Gateway／playit、本番プレイヤー DB／`playerdata`／`bags.yml`、`secrets/`、`ai-worker/`、`.env` の値は未接触・非出力。検証は `slot-2` 優先（競合時 `slot-3`）で予約キューを使用し、変更前バックアップ＋SHA-256 復元後にリース解放。人間 OP 名 5 名は不使用（ボットは `fugubot1`〜`fugubot3` のみ）。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は作業ブランチで編集しない。

---

## 1. ゴール / 非ゴール

### ゴール（このセッション＝共通基盤）
1. `2026-12-13-B-243-selected-scope-and-links.md` の確定 **31 JAR** を、既存 BOM（`artifacts.lock.json`・`pins.json`）と分離した **B-243c 専用マニフェスト**へ、バージョン・取得元・サイズ・**SHA-512（Modrinth 公式）＋SHA-256（実ファイル）**付きで固定する。
2. マニフェストの各 artifact に **5分割 ID `B-243c-1`〜`B-243c-5`** を付け、`-Split` で対象を絞ってピン検証・静的検証・ステージ／復元・ライブ検証・自己テストを実行できる共通スクリプト群を整備する。
3. 検証スロット用の安全側設定テンプレート（Plan / ImageFrame / FreedomChat / ViewDistanceTweaks / Maintenance）を配置し、既存プラグイン設定（TAB/LuckPerms/VaultUnlocked/AxMinions/PacketEvents 等）は上書きしない。
4. 共通基盤を **基盤スモーク `-Split B-243c-base`（外部JAR 0件）でライブ2回連続 PASS**、全分割の静的検証、自己テスト、独立パトロール4体 P0=0/P1=0 まで検証して `main` 統合する。
5. 5分割それぞれの計画書を起票し、**各分割を別セッションで実行できる状態**にする（本セッションでは各分割の本検証は行わない）。

### 非ゴール
- **5分割の個別実行（本セッション）**: `B-243c-1`〜`B-243c-5` の実際の外部プラグイン投入・ライブ検証・監査・統合は各サブバッチ計画書に従い**別セッション**で行う。
- **本番配備・本番 BOM 変更**: `26.2 - コピー`・`pins.json`・`artifacts.lock.json`・`platform-s0-s3.json`・本番用 `stage-prod-26.2.ps1` の本番経路変更は B-092 等の別ゲート・別会話の明示 OK 時のみ。
- **追加候補34件からの追加選定分**（Sleep, FarmAssistReboot, Universal Cutter, BigDoors, No Build Limit 等）および **B-243d クライアント Fabric Mod**。追加34件は分割ID `B-243c-2` とは無関係の別バッチ（仮称 `B-243c-extra`・未起票）として扱う。
- Fugu Java モジュール改修、ゲーム内仕様・価格・確率変更、ユーザー実機目視の代替主張。

---

## 2. 5分割マッピング（各分割の詳細は子計画書）

| Split | 子計画書 | 内容 | 件数 | 依存ペア（同一分割内） |
|---|---|---|---:|---|
| **B-243c-1** | [B-243C-1-EXTERNAL-INFRA-PLUGINS](./B-243C-1-EXTERNAL-INFRA-PLUGINS.md) | 運用・保護の新規8本: CoreProtect, Chunky, ChunkyBorder, AxInventoryRestore, WorldEdit, WorldGuard, ViewDistanceTweaks, FreedomChat | 8 | ChunkyBorder→Chunky / WorldGuard→WorldEdit |
| **B-243c-2** | [B-243C-2-EXTERNAL-VISUAL-MINING-PLUGINS](./B-243C-2-EXTERNAL-VISUAL-MINING-PLUGINS.md) | 建築・見た目・採掘6本: ImageFrame, InteractionVisualizer, Veinminer, Veinminer_Enchantment, TreeRecovery, magnetic | 6 | Veinminer_Enchantment→Veinminer |
| **B-243c-3** | [B-243C-3-EXTERNAL-LOGISTICS-VEHICLE-PLUGINS](./B-243C-3-EXTERNAL-LOGISTICS-VEHICLE-PLUGINS.md) | 物流・村人・乗物6本: VillagerInABukkit, SilkSpawners_v2, Hopplet, Bookshelf, MinecartTrains, PuddingAPI | 6 | MinecartTrains→PuddingAPI |
| **B-243c-4** | [B-243C-4-EXTERNAL-ADMIN-CHAT-PLUGINS](./B-243C-4-EXTERNAL-ADMIN-CHAT-PLUGINS.md) | 管理・チャット5本: InteractiveChat, InteractiveChatDiscordSrvAddon, Maintenance, MiniMOTD, Plan | 5 | Addon→InteractiveChat＋DiscordSRV（ベースライン）/ InteractiveChat→PlaceholderAPI＋Vault（ベースライン） |
| **B-243c-5** | [B-243C-5-EXTERNAL-UPGRADE-PLUGINS](./B-243C-5-EXTERNAL-UPGRADE-PLUGINS.md) | 既存更新6本: GSit, LuckPerms, TAB, VaultUnlocked, AxMinions, PacketEvents | 6 | 旧JAR→新JAR置換 |
| 合計 | | | **31** | |

- 基盤スモーク専用の特殊 Split **`B-243c-base`**（外部JAR 0件、Fugu ベースラインのみ）を許容する。
- 31 JAR の正本・ハッシュ・`pluginName`・`split` は `distribution/manifests/b243c-external-plugins.json`。

---

## 3. ロックした判断（共通基盤）

1. **既存 BOM と分離**: `distribution/manifests/b243c-external-plugins.json` が正本。`artifacts.lock.json`・`pins.json`・`platform-s0-s3.json` は変更しない。ピン JAR は `distribution/artifacts/b243c/`（`*.jar` は `.gitignore` 済み・非コミット）。
2. **ハッシュ**: Modrinth API の公式 `sha512` と実取得ファイルの `sha256` の両方を記録・検証。サイズ・ファイル名・URL も一致必須。
3. **分割キー**: 各 artifact の `split` は上表固定。未知 Split は拒否、`B-243c-base` は対象0件として明示許容。未指定時は全31件（従来互換・基盤検証用）。
4. **既存設定保持**: 既存プラグイン設定ディレクトリは上書きしない。新規プラグインの安全側テンプレートのみ `distribution/configs/b243c/<pluginName>/` から配置し、対象 split のプラグイン分だけコピー。
5. **安全側の検証テンプレート**: Plan（`Webserver.Disable_Webserver: true`）、ImageFrame（`UploadService.Enabled: false`）、FreedomChat（`rewrite-chat: false`）、ViewDistanceTweaks（`enabled: false`）、Maintenance（`maintenance-enabled: false` 確認）。検証中の安全側固定であり、本番の最終設定値はユーザー確認事項。
6. **検証スロット**: `slot-2` 第一候補（競合時 `slot-3`）。`fugu-coord.ps1` の `verify-server,gui-client` を取得し、スロット外バックアップ＋SHA-256 台帳で stage/restore。`live-test.ps1` は `-NoCoord -NoShots` で外側リース保持のまま実行。本番・slot-1 拒否。
7. **本番・追加分は対象外**。追加34件や No Build Limit を混入させない。
8. **記録制限**: 作業ブランチでは計画書・監査記録のみ更新。`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は `main` 統合時に別途。

---

## 4. 共通基盤の構成（ファイル）

| ファイル | 役割 |
|---|---|
| `distribution/manifests/b243c-external-plugins.json` | 31 JAR 正本（`split`, `group`, `pluginName`, versionId, sha512, sha256, size, URL, `replacesFiles` 等） |
| `distribution/scripts/pin-b243c-external-plugins.ps1` | 未取得時 curl 取得＋size/SHA-512/SHA-256 検証。`-Split` 対応 |
| `distribution/scripts/verify-b243c-external-plugins-static.ps1` | JAR 記述子抽出・hard 依存閉包・プラグイン名/ファイル名/コマンド衝突検査。`-Split` 対応、JSON 出力 |
| `distribution/scripts/b243c-stage-external-plugins.ps1` | `plugins` 全量＋FuguCore claim-proof 外部台帳（許可ルート検証）のバックアップ＋SHA-256 台帳、選択 Split の JAR/テンプレート配置（`replacesFiles` 対応）、完全復元、`stage|restore|verify` |
| `distribution/scripts/verify-b243c-external-plugins.ps1` | 予約キュー取得→pin→static→stage→`live-test.ps1` 2回連続→設定/ポート確認→restore→リース解放→証跡 summary。`-Split` 対応 |
| `distribution/live-test/scenarios/b243c-external-plugins.mjs` | RCON `plugins` によるロード確認、2ボット参加・チャット、`/fugu balance` 回帰、安全な読み取りコマンドプローブ、ログ検査。`FUGU_B243C_SPLIT` で対象を絞る |
| `distribution/scripts/test-b243c-external-plugins.ps1` | 本番/対象外拒否、暗号改ざん拒否、一時ダミーでの stage/restore 往復、Split 抽出、構文チェックの自己テスト |
| `distribution/configs/b243c/` | 安全側テンプレート5件＋README（既存設定は含めない） |

- 共有の `stage-prod-26.2.ps1`・`artifacts.lock.json`・`pins.json` 等は編集しない。
- 証跡 JSON は UTF-8 BOM なし。Windows PowerShell 5.1 で読む場合は `Get-Content -Raw -Encoding UTF8` を使う（`ConvertFrom-Json` 単独読込は BOM なしを誤読する）。
- 証跡ディレクトリは新規/空のみ許可（ラッパーが既存非空を拒否）。再実行時は旧証跡を退避名へ変更するか新しい `-EvidenceDir` を指定する。
- ラッパーは Plan 選択時に `Plan/config.yml` の `Disable_Webserver: true` と実行中 8804 非待受を、Maintenance 選択時に `maintenance-enabled: false` の存在・前後確認を fail-closed で必須化する。`slot-3` は現行 FuguCore 外部台帳パスが許可ルート外のため fail-closed 拒否される（子分割はまず `slot-2` を使用）。

---

## 5. 手順（このセッション＝共通基盤）

1. 計画書・5分割計画書を起票。
2. 実装（ember-max 2レーン並列）→ レーンA/B の分割対応（`-Split`、`B-243c-base`）を実装・自己テスト。
3. 指揮官検証:
   - `pin-b243c-external-plugins.ps1 -VerifyOnly`（全31）＋各 `-Split B-243c-1..5 -VerifyOnly`
   - `verify-b243c-external-plugins-static.ps1`（全31＋各 Split＋`B-243c-base`）PASS
   - `test-b243c-external-plugins.ps1` PASS、`node --check`、PowerShell 構文チェック
   - `verify-b243c-external-plugins.ps1 -Slot slot-2 -Split B-243c-base` で **基盤スモーク 2回連続 PASS**（予約キュー・stage/restore・復元 SHA-256・リース解放・証跡）
4. 独立パトロール4体（Read-Only・新規・Ember×3＋SubQ Savant×1）で共通基盤・分割対応・保護境界を確認 → P0/P1=0。
5. 監査記録 `docs/audits/2026-12-20-B-243c-foundation-verification.md` 作成、本計画を `CLOSED PASS`（共通基盤完了・5分割は別セッション）化。
6. コミット→ merge リース→ `check-main-clean` → 最新 `main` 取込→ `main` 統合→ `main` 統合記録（`STATUS`/`NEXT-CONTEXT` 更新可）→ リース解放・lane-done・worktree 片付け。
7. 5分割はそれぞれの子計画書を指定して別セッションを起動する（下記依頼文）。

---

## 6. 完了条件（共通基盤）

- [x] マニフェスト31件に `split` が付与され、全31＋5分割＋`B-243c-base` のピン/静的検証 PASS
- [x] 各 Split のピン対象件数が 8/6/6/5/6、`B-243c-base` が0件で動作
- [x] stage/restore が Split 対応・SHA-256 完全復元・外部台帳対応・本番拒否、自己テスト68/68 PASS
- [x] 基盤スモーク `B-243c-base` が `slot-2` で **2回連続 PASS**（attempt5, 07:42:03〜07:43:32 JST・lease-a30a2dd11371）・復元419ファイル一致・外部台帳復元・リース解放
- [x] 独立パトロール4体 最終 **P0=0/P1=0**（A/B/C/D、B/Cは再確認PASS）
- [x] 監査記録・本計画 CLOSED、`main` 統合・片付け
- **未検証明記**: B-243c-1〜5 の実外部プラグイン投入・機能検証・監査は各分割セッションで実施。本番配備・追加34件・ユーザー実機目視は未実施。

---

## 7. 5分割セッションへの依頼文（テンプレート）

```
B-243c-N を実装・検証してください（共通基盤スクリプト・マニフェストは原則編集しない。必要な修正は最小限にとどめ、他分割セッションと `distribution` を同時編集しない）。
計画書: docs/batches/B-243C-N-<...>.md（親: docs/batches/B-243C-EXTERNAL-PAPER-PLUGINS.md）
最新 main から専用 worktree/ブランチを作成し lane-register（distribution,docs / Batch B-243c-N）。
共通基盤の pin / verify-static / verify wrapper を `-Split B-243c-N`（wrapper は `-EvidenceDir "docs\audits\2026-12-20-b243c-N-evidence"` を明示）で実行し、
ピン検証→静的検証→slot-2（競合時slot-3）で2回連続ライブPASS→SHA-256復元→リース解放→証跡保存→
独立パトロール4体 P0=0/P1=0→監査記録・計画CLOSED→main統合・片付けまで。
本番・pins.json・artifacts.lock.json・他Splitには触れないこと。
証跡JSONはBOMなしUTF-8（PS5.1では -Encoding UTF8 で読む）。
```

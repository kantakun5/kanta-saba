# Fugu 本番インフラ基盤マスター設計・運用計画書（Rev5）

- **文書 ID**: B-221
- **策定・改定履歴**: 2026-12-10 初版策定 ／ **2026-12-14 Rev5 全面同期改定**（Dot 独立再監査 `判定票.md` の全 16 指摘＋末尾 4 条件および計画書 `B-221-IMPL-INFRA-FOUNDATION.md` Rev5 を実コード・現行 `main` と照合のうえ同時反映、基準 `main` `8f756b6ddd9fa69cb69b860b9e4efb4e591ee41a`〔`B-242e`／`B-242f`／`B-249a` 統合済み〕全 50 モジュール・`distribution/scripts/` 46 本照合済み。G0 合格後は凍結原本とし、後日の訓練実測は独立証跡へ分離記録する。Rev4.4／Rev4.5 の過去パトロール記録は Rev5 の合否へ合算せず `【参考：当時の記録】` として分離し、監査は Dot 独立監査へ一本化する）
- **対象環境**: 自宅 Windows PC 上の Paper `26.2-87` サーバーおよび周辺常駐サービス群（**注意**: 本書は設計規範であり、手順の実行・着工・実機変更・権限変更・公開・本番操作の承認書ではない。レビュー許可を操作権限に読み替えない）
- **実装バッチ計画（単一正本・同時更新）**: [B-221-IMPL-INFRA-FOUNDATION.md](../batches/B-221-IMPL-INFRA-FOUNDATION.md)（旧策定記録アーカイブ: [B-221-INFRA-MASTER-PLAN.md](../batches/B-221-INFRA-MASTER-PLAN.md) ／ 実コード突合メモ: [2026-12-13-B-221-infra-analysis.md](../audits/2026-12-13-B-221-infra-analysis.md)）
- **関連文書**: [B-092-PROD-DEPLOY.md](../batches/B-092-PROD-DEPLOY.md) / [B-219-UNIFIED-RESOURCEPACK-HOST.md](../batches/B-219-UNIFIED-RESOURCEPACK-HOST.md) / [MEDIA-GATEWAY-PLAYIT.md](MEDIA-GATEWAY-PLAYIT.md) / [S5-5-PROD-GATE.md](S5-5-PROD-GATE.md)

## 1. 現行インフラ資産（46 スクリプト）と脆弱性マップ（P0 / P1 / P2）

### 1.1 現行スクリプト資産棚卸し（`distribution/scripts/` 計 46 本・`main` `8f756b6ddd9fa69cb69b860b9e4efb4e591ee41a` 時点）

| カテゴリ | 本数 | 主なスクリプト | 役割・現状 |
|---|---:|---|---|
| 配備・ロールバック・起動補助 | 5 | `stage-prod-26.2.ps1`, `rollback-26.2.ps1`, `compute-deployment-id.ps1`, `controller-set-desired.ps1`, `start-map-gateway.ps1` | JAR ステージ配備、事前退避（`plugin-backups/stage-*`）、ロールバック、server-BOM 一部の `deploymentId` 算出、`FuguMapGateway` 単独起動口（`8789` 衝突未合意のため自動起動・Watchdog 対象外。排他目録・秘密/DB 棚卸しのみ整合） |
| クライアント配布・パック | 7 | `build-client-installer.ps1`, `build-unified-resourcepack.ps1`, `build-cooking-resourcepack.ps1`, `build-gacha-resourcepack.ps1`, `build-lounge-resourcepack.ps1`, `build-potions-resourcepack.ps1`, `build-tv-resourcepack.ps1` | B-219 統合パック生成（静的 5 パック自動検出）、各素材パック生成、Fabric Companion インストーラ／packwiz／`.mrpack` 生成 |
| 起動・トンネル・設定適用 | 6 | `start-all.ps1`, `start-playit.ps1`, `fugu-env.ps1`, `apply-discordsrv-chat-formats.ps1`, `apply-discordsrv-secrets.ps1`, `merge-levelledmobs-rules.ps1` | 検証系起動、playit 起動、環境パス解決、DiscordSRV/LevelledMobs 設定適用（本番独立非対話起動口と常駐監視は未整備） |
| 並列開発・検証・スモーク | 14 | `fugu-coord.ps1`, `verify-slots-init.ps1`, `live-test.ps1`, `real-client-test.ps1`, `test-parallel-coord.ps1`, `test-stage-epoch-rollback.mjs`, `security-smoke.ps1`, `run-preflight-local.ps1`, `s9-1-upload-smoke.ps1`, `s9-3-ttl-smoke.ps1`, `smoke-companion-required.ps1`, `verify-phase-a-claim-path.ps1`, `jukebox-v2-seed.mjs`, `generate-tv-test-fixture.ps1` | 3 スロット並列調整・セキュリティ回帰・実機 E2E テスト・制御動画フィクスチャ |
| プラグイン SHA ピン留め | 11 | `pin-auctionhouse.ps1`, `pin-axminions.ps1`, `pin-cmilib.ps1`, `pin-discordsrv.ps1`, `pin-jobs.ps1`, `pin-levelledmobs.ps1`, `pin-luckperms.ps1`, `pin-packetevents.ps1`, `pin-placeholderapi.ps1`, `pin-quickshop.ps1`, `pin-tab.ps1` | サードパーティ JAR の SHA 検証・`artifacts.lock.json` 更新 |
| 開発補助・レポート | 3 | `progress-report.ps1`, `combat-studio.ps1`, `capture-s03-polish-evidence.ps1` | 進捗投稿・開発補助ツール |

※ ほかに `docs/ops/media-gateway-playit.ps1` とリポジトリ直下 `start-all.bat` が存在する。なお `B-242e` 統合済み（`start-map-gateway.ps1` および `docs/ops/B-242-MAP-GATEWAY-B221-HOOKS.md` 存在）。ただし `FuguBlockGenWorker` との `8789` 衝突未合意のため、自動起動・Watchdog 対象外のままとし排他目録・秘密/DB 棚卸しのみ整合する（内訳は 5+7+6+14+11+3=46 本）。

### 1.2 脆弱性・運用ギャップマップ（P0 / P1 / P2）

| 優先度 | ID | 現状の課題・脆弱性 | 影響 | 対応サブバッチ |
|---|---|---|---|---|
| **P0** | V-01 | **完全コールド退避・未決済台帳保護・復元基盤の不在**: `stage-prod-26.2.ps1` の退避は一部 JAR・`desired-state.json`・`traders.yml` のみで、SQLite 11種（既存 Fugu 8＋Jobs 1＋`plugins/FuguMap/map.db`＋`map-gateway/sessions.db`）＋H2 1種＋`sidecar-map` 2種（計14永続DB系統）・非 DB 未決済台帳（`FuguMinionBridge/pending/*.txt`, タブ区切り `cooking-durability-journal.jsonl`, `FuguJukebox/data/players/*/` 等）・所定ワールドの一式保全と現物含む 3 者突合がない。 | DB/台帳破損・誤操作・ディスク障害時にプレイヤー資産が永久喪失または二重計上・不整合を起こす。 | `B-221a` |
| **P0** | V-02 | **BetterModel `8166` の外部配信経路欠如**: `HuntModelPack.java` は `plugins/BetterModel/build.zip` を内蔵 HTTP（`8166`）でのみ配信し、検証済み原子ミラー・破損時既存ミラー削除・従来モード `port` 有効範囲 `1..65535`（現行 `Math.max(1,...)` バグ）／ミラー時内蔵 HTTP 停止が未実装。 | playit 外部クライアントがハントボス 3D モデルを受信できない。 | `B-221b` |
| **P0** | V-03 | **Jukebox 外部経路の未分離**: 現行 `MediaGatewayMain.java` は playit 向け `:8787` 上に `/v1/jukebox/` と `/packs/`・`/v1/token` を同居させており、HTTPS 入口を足すだけでは旧 playit 経路からの音声提供が止まらない。 | 既定閉鎖による平文経路遮断または HTTPS 専用配信が成立しない（**経路分離証拠と別承認が揃うまで外部 Jukebox 音声は OFF**）。旧同居互換経路は配備可能製品・通常 CLI から排除し試験用ソース／成果物へ隔離する。 | `B-221b` |
| **P0** | V-04 | **クライアント配布マニフェスト版ズレ＆子工程隔離欠如**: `pins.json` が `0.1.0-S9` のままで、`build-client-installer.ps1` は旧 `build-gacha-resourcepack.ps1` を呼び、出力・同梱元隔離・旧 JAR 全般清掃・同版異物拒否がない。 | `B-092` 時の配布不整合・旧 JAR 同梱・リポジトリ無断書換を招く。 | `B-221c` |
| **P0** | V-05 | **配備・巻戻しの非原子性＆ガード不足**: `stage-prod-26.2.ps1` に `-AllowProduction` ガード・永続保守ロック・全起動口（`start.ps1` 含む）排他・変更全集合（追加ファイル削除差分）・実効設定ハッシュ含む `generationId`・DB 別 DDL 互換検査・最高 `controlEpoch` 事前予約＆外部保全がなく、`coord` 不在時の `slot-1` フォールバックやパック生成失敗の黙殺がある。 | 誤配備・中断後の半壊混在再開・スキーマ逆行クラッシュ・トークン 401 停止を招く。 | `B-221c` |
| **P1** | V-06 | **独立非対話起動口と状態永続・4 状態分離 Watchdog の不在**: `start-all.ps1` / `start-playit.ps1` は対話・`slot-1` ハードコード・広域強制終了を含み、生存/局所/依存/外部不明を分離判定し再起動後も `CIRCUIT_OPEN`・対象所有を引き継ぐ監視がない。 | 異常終了の長時間放置、他プロセス巻き込み、依存/外部障害時の誤爆再起動を招く。 | `B-221d` |
| **P1** | V-07 | **純粋 Read-Only 秘密検査・秘密 3 分類の不在と `.gitignore` 穴**: 全 11 系統シークレット（`SEC_MAP_GW` は既存の2系統の集約表示）の 2 プロファイル起動前検証、秘密再供給分類・インライン必須キーマスク仕様、`FuguProposalBridge` の `shared-secret-file` 外部化、および `.gitignore` 新規追記 **14 パターン（未保護 11＋H2 明示 3）＋末尾 `!*.example` 新規追加**が未整備。 | dev 値残存や不整合設定での起動、秘密・DB ジャーナルの誤コミットや拡散を招く。 | `B-221e` |
| **P2** | V-08 | **世代・ログ・SQLite WAL・一時領域の安全保守不在**: `COMPLETE_COLD` 後継復元確認済み削除・WAL `journal_mode` 事前判定＆返値 3 列＋負値検証・worktree 逆算＆実行主体照合付きビルド掃除・独立証跡への合成復元訓練の枠組みがない。 | ディスク枯渇による保存失敗・WAL 肥大化・重要バックアップや稼働中ビルド誤削除を招く。 | `B-221f` |

## 2. 設計原則と絶対制約（Rev5 規範）

1. **承認の厳格分離**: 変更、起動、配備、本番データの持ち出し、配布ピン更新、外部公開、外部同期、ファイアウォール、運用タスク/サービス登録、データ移転には**それぞれの項目で独立したその時点の明示承認**が必要。`B-221-IMPL` の各実装波では**リポジトリ内コードと合成隔離対象のみ**を扱い、本番実環境・本番データ・実トンネル・実 OS 登録へ一切触れない。
2. **権限方針（標準ユーザー優先＋別承認時のみ管理者選択可）**: 日常スクリプトは標準ユーザー権限で完結させる。ログオン時ユーザー権限タスクは OS 起動後サインイン前の監視を保証しないため、サインイン前監視が要る場合は本番運用フェーズで別途ユーザー事前確認・UAC 承認を得て管理者タスク/サービスを検討する（無断昇格禁止）。
3. **本番・保護環境ガード＆検証枠の継続所有＆レーン再合意（Fail-Closed）**: 文字列推測を廃止し、`Resolve-FuguTargetIdentity` で正規ルート・環境区分・予約・実行 ID（`runId`）・`coordLeaseId`・`op.lock` の所有を開始から復元終了（クリーン復帰）まで継続照合する。操作許可（`-AllowProduction`）と本番設定モード（`-ProductionMode`）を分離し、`auto`/`any` や `slot-1` への無断フォールバック・復元未完了枠の引継ぎを禁止する。さらに Wave 1 から同一モジュール利用レーンを毎回個別確認し、未登録・計画外の変更は計画書更新と再合意後に限る。共有枠所有はローカル `op.lock` に加え共有予約管理の復元完了まで継続し、期限失効・後継取得が起きても復元未完枠を再貸出し・割当てしない独立保全状態を設ける（成立させられない共有枠は使わず、他者が引き継がない使い捨て隔離に限定する）。
4. **純粋検査とシークレット非露出**: `prod-preflight-check.ps1` は読み取り専用に固定し、実サービス疎通・設定/ACL 変更・昇格を同梱しない。機密の値・文字数・生ハッシュ/指紋・**フルパス（ローカル絶対パス）**・生例外を一切出力しない（項目 ID・秘密分類・供給方式・短い理由コード・非機密の稼働プロファイル構成識別子のみ）。秘密分類はバックアップ本体だけでなく `pre-state`・一時書出し・差分・失敗時退避・ログ・監査票にも適用し、秘密入り実効設定の生コピーを一般証跡へ出さず、発行済み秘密の所在・値をレビュー時に取得しない。無効機能に残る秘密も証跡対象から除外する。
5. **見かけの成功を拒否する世代証拠**: プロセス生存・単一 HTTP コード・Paper 起動ログ・SQLite `integrity_check`・構文確認・ファイルコピー終了コード 0 はいずれも部分証拠にすぎない。`VerifyOnly`・復元起動・パック有効/クライアント配信適用・残高/物品/未決済の実照合・独立パトロール判定を別証拠として確認して初めて受入合格とする。

## 3. バックアップ＆リストア設計（P0：`B-221a`）

### 3.1 実効パス駆動の永続資産レジストリ・統一 5 分類・秘密 3 分類＆インラインマスク（全 50 モジュール照合済み）

拡張子走査のみに頼らず、`distribution/scripts/lib/asset-registry.json` を唯一の台帳とし、作業開始前に **「実行プロファイル × 管理対象 JAR 一覧 × 各コンポーネント設定・起動引数・起動口 CWD およびコード内既定派生から解決した実効書込ルート」** を結合して必須一覧を確定する（合成 fixture の存在だけでは全環境共通の完全一覧にしない）。永続 DB 系統は SQLite 11種（既存 Fugu 8＋Jobs 1＋`plugins/FuguMap/map.db`＋`map-gateway/sessions.db`）＋H2 1種＋`sidecar-map` 2種（計14永続DB系統）として棚卸しする。全動的解決先（各資産・設定・供給先・ログ・退避・バックアップ）は実体単位で当該合成ターゲットの承認範囲に束縛し、対象ルートの判定だけを配下や別物理先への書込み許可としない。リンク・所有不明・別環境は非作用とする。

- **可変・別物理ルート＆CWD 依存ルートの Fail-Closed 解決**: `server.properties`（`level-name`）、`FuguMapGateway`（`sessionsDbPath`, `cacheDir`）、`FuguMediaGateway`（`--pack-root`, `--blocks-root`, `--jukebox-root` および `MediaGatewayMain.java:689,761,795-798` の CWD 相対 `media-assets`・`assetRoot/blocks` 派生）、`FuguJukebox`（`media.media-root`）などの可変・CWD 依存ルートを設定・起動口から解決し、**解決不能または対象外・参照不能なルートが残る場合は `COMPLETE_COLD` を発行しない**。
- **所定ワールド動的派生既定登録＆走査範囲**: `server.properties` の `level-name` キー欠落時は既定 `world`、空欄/空白/パス区切り・`..` は拒否。解決した **`<level-name>`, `<level-name>_nether`, `<level-name>_the_end`**（`level-name=world` 時の既定例：`world`, `world_nether`, `world_the_end`）および構成済みカスタムワールド（`fugu_hunt_arena` 等）を既定登録し、`level.dat` 不在で対象から消さない（欠損は `MISSING_REQUIRED`）。追加ワールドは **`<Target>/*/level.dat`（直下通常ファイルのみ、非再帰、`plugins/`・`logs/`・`quarantine/`・`plugin-backups/`・`.fugu-infra/`・`media-gateway/`・`map-gateway/` の 7 除外を適用）**で検知する。
- **資産 5 分類（`B-221-IMPL` §3.1 と同一番号・同一定義）**:
  1. **静的確定必須**（`ALWAYS_REQUIRED` / `REQUIRED_IF_PLUGIN_INSTALLED` / `REQUIRED_IF_ENABLED`、全件 `allowEmptyWhenValid: false`）
  2. **定義証明付き正当未生成・正当空ファイル**（`REQUIRED_IF_PRESENT_OR_GLOB` / `allowEmptyWhenValid: true | conditional`：`AssetStore.java:198-205,214-267` 準拠で初回消費前不在・期限切れ JTI 掃除後 0B が正当となる `consumed-jti.tsv`、および `CookingDatabase.java:660-666,715` 起動時空コンパクションにより DB 未完了 0 件は必要条件に留まり、独立照合付きでのみ不在/0Bを正当とする `cooking-durability-journal.jsonl` 等。他資産の 0B は常に拒否）。0B・欠損の正当化には真正な初回または照合可能な掃除／保全履歴を要し、料理ジャーナルだけに残る未完配送や有効期間内の消費履歴が DB 未完了 0 に隠れないことを別証拠で照合する（証拠が欠ければ `COMPLETE_COLD` 不可）。
  3. **欠損・異常**（`MISSING_REQUIRED` / `ZERO_BYTE` / `HEADER_MISMATCH` / `READ_ERROR` → `COMPLETE_COLD` 即禁止）
  4. **不明・未分類**（`UNCLASSIFIED_ASSET`：`plugins/Fugu*/` 全深度再帰検知時は即停止、非 Fugu 資産はレジストリ明示パターンでカバー）
  5. **明示除外**（**`excluded-resupply-secret`**〔非取得・再供給秘密：系統正本は §8.1 `SEC_*` 11 系統（`SEC_MAP_GW` は集約表示）、設定動的解決＆Java フォールバック秘密ファイル含む。env 供給は `prod-readiness` 拒否・`verify-synthetic` のみ明示 opt-in〕／**`excluded-documented`**〔文書化除外〕。`map-gateway/cache/**` は `excluded-documented` に含める）
- **インライン秘密キーのキー単位マスク保存＆専用ヘルパー再供給**: 外部ファイル化済みキー（`FuguMediaBridge`/`FuguJukebox`/`FuguProposalBridge`）は `config.yml` インライン空欄を必須検証する一方、構造上インライン保持が必須の設定キー（`FuguCore` `daily-challenge-secret`、`DiscordSRV` `BotToken`、`server.properties` `rcon.password`〔`enable-rcon=true` 時〕）は空欄検証の対象外とし、`prod-preflight-check.ps1` で `__RESUPPLY_REQUIRED__` 残存を明示拒否（`UNRESUPPLIED_PLACEHOLDER`）する。`backup-prod-26.2.ps1` は該当キー値のみを `__RESUPPLY_REQUIRED__` へマスクしたコピー（マスク後 SHA-256 を manifest 記録）を保存し、復元時は**唯一の正本である専用ヘルパー `distribution/scripts/lib/secret-resupply.ps1`**（`-Target`/`-SupplyDir` 必須、`<SupplyDir>/files/`＋ファイル相対パス別ネスト JSON `<SupplyDir>/inline-secrets.json`、欠損 `RESUPPLY_KEY_MISSING`/未知 `RESUPPLY_UNKNOWN_KEY`、`enable-rcon=false` 時不要、`slot-1`/本番拒否）で再供給する（`apply-discordsrv-secrets.ps1` は手動初期設定補助専用）。秘密分類はバックアップ本体だけでなく復元前 `pre-state`・一時書出し・差分・失敗時退避・ログ・監査票にも適用し、秘密入り実効設定の生コピーを一般証跡へ出さない。無効機能に残る秘密も除外する。

| 整合グループ | 対象資産（ルート相対・実効パス解決前提、個別分類は本列を正本） | 取得・整合・保護要件 | クラウド持出し |
|---|---|---|---|
| **`economy-world-core`（SQLite 10 種）** | Fugu 系 9 種〔分類 1〕（`plugins/FuguCore/fugu-core.db` [`schema_history` V1..14], `plugins/FuguDiscordHub/identity-registry.sqlite`, `plugins/FuguMarket/market.db` [V4], `plugins/FuguAuction/auction-house.db` [V2], `plugins/FuguLounge/lounge.db` [**V3**: `lounge_wager_legs`/`lounge_claims`], `plugins/FuguFishing/fishing.db` [`user_version=2`+KV `schema_meta`: `fish_sell_audit`。v1→v2 は一方通行で旧 JAR は v2 を開けないため、旧 JAR へロールバックする場合は移行前バックアップから `fishing.db` を復元すること。v1 本番 DB が残る間はデプロイ前バックアップの `expectedUserVersion=2` と不整合になる移行窓に注意], `plugins/FuguGacha/casino.db`, `plugins/FuguCooking/cooking.db` [DDL]、`plugins/FuguLife/life.db` [B-302: ミニオンXP受理の正本。設定 `database-file` 既定値]）＋Jobs 1 種（`plugins/Jobs/jobs.sqlite.db`） | `sqlite-ops.mjs`（`node:sqlite`, `busy_timeout=15000`）で `VACUUM INTO` → `PRAGMA integrity_check=ok` → ストア別名前空間＋完全構造 DDL 記録。必須 DB の欠損・0B・ヘッダ不良・読取失敗は理由コード記録のうえ `COMPLETE_COLD` 禁止。 | **ローカル限定**（別承認＋データ分類＋暗号化/鍵管理の成立まで `disabled`） |
| **`economy-world-core`（H2・非 DB 台帳・状態）** | `plugins/AxMinions/data.mv.db`（**H2〔分類 1〕：コールド限定・ホット禁止**）<br>非 DB 台帳・状態全件：`plugins/FuguMinionBridge/{owners.txt,pending/*.txt〔分類2〕,upgrades/*.json〔分類2・B-302・未完了intent含む。空可条件: あり（削除は端末確定後のみ）〕,upgrades/apply-evidence.jsonl〔分類2・B-302・適用証跡〕,milestones/*.json〔分類2・B-302・受取権キャッシュ/保留記録（正本はCore）。空可〕,life-xp-journal.jsonl〔分類2・B-302・XP予約・観測カーソルの単一連鎖ジャーナル。空可〕,placement-generations.jsonl〔分類2・B-302〕,restore-generation.json〔分類2・B-302・復元世代マニフェスト（`generationId`＋`axBackupGenerationId` 必須。不在・空欄時はA/B/F fail-closed）〕,generation-pins.json〔分類2・B-302・外部世代ピン〕,fail-closed-economy-audit.jsonl〔分類2・B-302・fail-closed Economy監査ログ〕}`、`<serverRoot>/fugu-restore-anchor/restore-anchor.jsonl`〔復元対象外・B-302外部アンカー（サーバー直下 `fugu-restore-anchor/`。stage退避/復元の対象にしない）〕, **`plugins/FuguCooking/cooking-durability-journal.jsonl`〔分類 2・`allowEmptyWhenValid: conditional`〕**（UTF-8 **タブ区切り** 8 種レコード：`DELIVERY_PROG`/`DELIVERY_DONE`/`PENDING_DELIVERY`/`HIGH_WATER`/`AI_CHARGE`/`AI_CHARGE_RESOLVED`/`REFUND`/`REFUND_RESOLVED`、`DurabilityJournal.java:31-60,401-468,470-524`）, `plugins/FuguSignShop/{shops.yml,sales-ledger.yml,pending-items.yml,pending-items.yml.bak}`, `plugins/FuguTrade/{sessions.yml,pending-items.yml}`, `plugins/FuguAuction/{lot.yml,pending-items.yml}`, `plugins/FuguGacha/{pity.yml,slot-machines.yml,chest-claims.yml,pending-prizes.yml,sessions.yml,ticket-shop.yml,gokujo-wins.yml,casino-wagers.yml,item-pool.txt}`, `plugins/FuguCombat/{players.yml,pending-rewards.yml}`, `plugins/FuguMobBridge/koma-pending.yml`, `plugins/FuguRaid/{raid-stats.yml,pending-recoveries.yml}`, `plugins/FuguPlayerUx/{pets.yml,death-escrow.yml,last-deaths.yml}`, `plugins/FuguBags/{bags.yml,known-bag-holdings.txt}`, `plugins/FuguCore/coords-preferences.yml`（※`plugins/FuguCore/evidence/last-claim.json` は単発診断出力であり `excluded-documented` 専用分類）, `plugins/FuguRpg/{lifetime-xp.yml,attack-tree.yml,catch-up.yml,hunt-state.yml,job-skill-binds.yml,job-skill-cd.yml}`, `plugins/FuguPotions/{alchemy-cauldrons.yml,alchemy-progress.yml}`, `plugins/FuguJobsBridge/treasury-state.yml`, `plugins/FuguEnchantBridge/placed-enchant-snapshots.yml`, `plugins/FuguVillagerBridge/{traders.yml,haggle-state.yml,haggle-state.yml.bak〔分類2〕,trader-locations.yml}`, `plugins/FuguMarket/market.book〔分類2〕`, `plugins/FuguCommandHub/bukka-daily.txt`, `plugins/FuguHoldings/known-sources.txt`, `plugins/FuguDiscordHub/{chat-log.tsv,chatsound-prefs.tsv,last-quit.tsv,life-log.tsv,summary-sent.tsv}`, `plugins/FuguJukebox/data/{jukebox-registry.ndjson,media-index.ndjson}`, `plugins/FuguJukebox/data/players/*/{settings.json,tracks.ndjson,albums.ndjson}〔分類2〕`, `plugins/FuguSoundboard/custom/{sounds.yml,*.ogg}` | Cooking ジャーナルは 5 正規状態（①正当な `PENDING_DELIVERY` journal-only 救済行、②**`DELIVERY_PROG` は live DB 行または journal-only fallback に対応し未完了・数量範囲内整合**、③DB 行残存完了リプレイガード、④`HIGH_WATER` の `CookingDatabase.java:2997-3015` 割当不変条件〔`HIGH_WATER > seq` 正当〕、⑤未解決課金/返金保留と解決済み）を区別突合し、不在/0B は DB 未完了0に加え、真正初回または証跡付き正常掃除・保全履歴、ジャーナル単独未完配送と有効な消費履歴の非喪失を独立照合できる場合のみ正当。未知なら COMPLETE_COLD 不適格、破損/不明は復元後自動配布禁止。全未決済 ID の重複・孤立に加え、ワールド現物（残高・インベントリ・装備）×DB×未決済台帳の 3 者対応を照合。 | **ローカル限定** |
| **`economy-world-core`（所定＋動的ワールド）** | 動的派生既定ワールド〔分類 1〕（`<level-name>`, `<level-name>_nether`, `<level-name>_the_end`, `fugu_hunt_arena` 等）＋直下 `<Target>/*/level.dat` 保有ディレクトリ（`playerdata/`, `advancements/`, `stats/` 含む） | 全起動口排他参加＋OS ロック連続保持＋前後停止・不変証明下でのみ `COMPLETE_COLD` 取得。`save-off/save-all` のみのホット取得を全体復旧候補にしない。 | **ローカル限定** |
| **`controller-runtime-config` / `permissions-models`** | `controller/desired-state.json`〔分類 1〕, `controller/controller-epoch-proof.json`〔分類 2・外部時分類 1〕, 非秘密実効設定〔分類 1〕（`server.properties`〔`rcon.password` キー単位マスク〕, `ops.json`, `whitelist.json`, `banned-*.json`, `plugins/*/config.yml`〔構造上インライン必須キーは `__RESUPPLY_REQUIRED__` マスク保存〕）, 実行配布物（`paper.jar`, `plugins/Fugu*.jar`, `resourcepacks/FuguUnifiedPack.zip`, 周辺 JAR, `start.bat`, **`start.ps1`**, `media-gateway/start-gateway.bat`, `ai-worker/start-worker.bat`, **`map-gateway/start-map-gateway.bat`**（生成起動口 5 本）＋単独 `start-map-gateway.ps1`（自動起動・Watchdog 対象外とし排他目録・秘密/DB 棚卸しのみ整合））, `plugins/LuckPerms/**`, `plugins/BetterModel/{models/**,config.yml,BetterModel*.jar}` | 実効設定ハッシュ（`B-221-IMPL` §3.4 定義の入力集合・形式別正規化・単一計画 `deploymentId`）を `generationId` に含入。`BetterModel/build.zip` は `excluded-documented` 明記。 | **ローカル限定** |
| **`sidecar-media` / `sidecar-map`（SQLite 2種含む。全体は SQLite 11種＋H2 1種＋`sidecar-map` 2種＝計14永続DB系統）** | 実効解決先 `media-assets/consumed-jti.tsv`〔**分類 2**: `REQUIRED_IF_PRESENT_OR_GLOB`＋`allowEmptyWhenValid: true`〕, `blocks/**`〔分類 1〕, `packs/*.zip`〔分類 1〕, `plugins/FuguMap/map.db`〔分類 1〕, `map-gateway/sessions.db`〔分類 1〕 | 有効サービス分のみ必須昇格（`consumed-jti.tsv` は不在・掃除後 0B 正当扱い）。`media-assets/*`（`consumed-jti.tsv`/`blocks/**` 除く）と `map-gateway/cache/**` は `excluded-documented` 明記。 | **ローカル限定** |
| **`excluded-resupply-secret`** | ローカル秘密供給物（系統正本: §8.1 `SEC_*` 11 系統。代表ファイル〔`map-gateway/map-gateway.secret`・`plugins/FuguMap/map-gateway.secret`・`map-gateway/discord-oauth.secret`・`map-gateway/cookie-signing.secret`（`SEC_MAP_GW`）〕＋**設定動的解決＆Java フォールバック秘密ファイル**〔`ai-worker/sarashina-api-key.txt`, `plugins/FuguCooking/sarashina-api-key.txt`, `plugins/FuguVillagerBridge/sarashina-api-key.txt`, `FuguCooking` `ai.visual.*api-key-file`, `FuguDiscordHub` `kimi-api-key-file`, `BlockGenWorker --secret-file`〕＋**構造上インライン必須キー**〔`rcon.password`, `daily-challenge-secret`, `DiscordSRV` `BotToken`〕の実値） | **意図的にバックアップへ取得せず復旧時に `secret-resupply.ps1` で再供給**（秘密拡散防止）。公開ゲートには分類・供給方式・理由コードのみ出力し値・指紋は一切出さない。合成再供給可否を G1/G3 で先行検証。 | **持出し禁止（非取得・再供給）** |
| **`excluded-documented`** | `plugins/FuguJukebox/media/`（最大 4GB・別途ローカル増分ミラー）、`plugins/FuguMediaBridge/last-session-*.txt`・`media-gateway/last-session.txt`（生 Bearer トークン含む一時出力）、`media-assets/*`（**`consumed-jti.tsv`・`blocks/**` を除く** 1h TTL 一時添付・`emoji-cache/`）、`plugins/FuguLounge/backups/*.db`・`plugins/FuguMarket/backups/*.db`（プラグイン自動複製）、`plugins/FuguCore/evidence/last-claim.json`（Phase A 単発診断出力・台帳代用禁止）、`plugins/BetterModel/build.zip`、`map-gateway/cache/**`、`logs/`、`crash-reports/`、`cache/`、`libraries/`、`versions/`、`*.tmp`、`*.lock` | `backup-manifest.json` に除外パス・理由・代替手段を明記（`UNCLASSIFIED_ASSET` 誤発火・生トークン混入防止）。 | 対象外 |

### 3.2 復旧点分類・全起動口連続停止証明・不変 manifest と後続証跡の分離・クラウド境界

- **`FileShare.None` の限界と全起動口・管理/検証/smoke 排他参加**: `op.lock` の `FileShare.None` は同一ロック契約を守る主体にしか効かない。**生成 5 起動口（`start.bat`, `start.ps1`, `media-gateway/start-gateway.bat`, `ai-worker/start-worker.bat`, `map-gateway/start-map-gateway.bat`）および単独 `start-map-gateway.ps1`**（Map は `8789` 衝突未合意のため自動起動・Watchdog 対象外とし、排他目録・秘密/DB 棚卸しのみ整合）、既存 `start-all.ps1`（`-Target` パラメータ化＆`slot-1` 拒否、直下 `start-all.bat` 委譲）、Controller（`controller-set-desired.ps1`）、インフラ管理スクリプト全本（`backup`/`restore`/`stage`/`rollback`/`maintenance`/`watchdog`）、対象書込型補助スクリプト（`secret-resupply.ps1` / `apply-discordsrv-secrets.ps1` / `apply-discordsrv-chat-formats.ps1` / `smoke-companion-required.ps1` / `verify-phase-a-claim-path.ps1`）、検証ハーネス（`live-test.ps1` / `real-client-test.ps1` / `verify-slots-init.ps1`）、稼働中書込スモーク（`s9-1-upload-smoke.ps1`）、ターゲット非接触スモーク（`security-smoke.ps1` / `s9-3-ttl-smoke.ps1`）、手動直接起動の扱いを `B-221-IMPL` §3.2 表にスクリプト単位で漏れなく明記し、共通起動排他（`op.lock`〔子スクリプト再入トークン `FUGU_OP_LOCK_TOKEN` 含む〕＋`maintenance.lock.json`＋`maintenance.flag`）へ参加させる。Wave 1 復元訓練は Wave 2 の起動口更新を暗黙要求せず、`Invoke-FuguGuardedStart` で閉域検証する。**排他参加を保証できない対象は `HOT_DIAGNOSTIC` 以下（または `FAILED_INCOMPLETE`）に分類し、`COMPLETE_COLD` の成功を出さない**。
- **復旧点の厳格 4 分類（`generationClass`）**:
  - **`COMPLETE_COLD`（全体復元適格の唯一区分）**: 全起動口排他参加＋`op.lock` 連続保持＋前後 2 回停止証明＋捕捉窓内連続監視＆サイズ/mtime/ハッシュ不変確認（`MAINTENANCE` は停止証明でない）＋全必須資産実効パス解決＆整合通過＋原子公開を満たす世代のみ。前後一致・連続観測だけで書込元排除としない。合成隔離でも起動主体と書込主体をOS側で認定し、停止・保全・復元の窓全体で非参加を防げる証拠がある場合だけ `COMPLETE_COLD` とする（未証明・監視断・所有不明は格下げし全体復元を許可しない）。Wave 1 内で必要な停止・世代処理を単独で成立させ後続 Wave 未提供の入口に依存させない。既設 `MANAGED` への初期化用生コピー流用を禁止し、復元トランザクション以外で既設データ・制御情報を置換しない。起動側は開始権を保持し、子孫の実体書込みと稼働登録まで同一操作の引継ぎを確認する。遷移途中も停止側は拒否し、ロック保持をPID生存だけで推測しない。
  - **`HOT_DIAGNOSTIC`（診断・単一ストア追加救出専用／全体復元禁止）**: 稼働中または非参加環境からの単体 DB スナップショット等。全体復元候補に混ぜない。
  - **`PARTIAL_SCOPED`（範囲縮小世代）**: 明示除外あり。`COMPLETE_COLD` 代替成功にしない。
  - **`FAILED_INCOMPLETE`**: 公開ディレクトリ配置禁止。
- **取得時 manifest への未来事実先書き禁止**: 取得時固定の `backup-manifest.json`（不変）には取得時点の事実（開始/完了時刻・`highestControlEpoch`・包含/除外・長/SHA-256・スキーマ記述子・ロック取得証拠・`localSyncCopyStatus`）のみ記載する。ロック解放時刻（`opLockReleasedAtUtc`）・遠隔読戻し結果（`remoteReadbackVerified`）・`VerifyOnly`/起動復元結果（`fullRestoreVerified`）・参照先 `manifestEpoch` は、**`captureId`・`manifestSha256`・種別・対象・実行IDを結んだ後続証跡（`<BackupRoot>/verification-ledger/<captureId>/<kind>/<runId>.json`）**へ記録し、未達側を満たしたと扱わない。配備構成を示す `generationId` と個々の取得時点を示す `captureId` を分離し、別バックアップや別復元の証跡は対象・`captureId`・`manifestSha256`・復元 `runId` へ結び、同一構成でも過去復元証拠を上書きしない。
- **自動停止の非実行・`save-off` 構造排除・統一理由コード**: 自動 `/stop` なし、全スクリプトで RCON `save-off` 不使用（将来導入時は `try/finally save-on`・`writeResumedState`・失敗時 `SAVE_RESUME_FAILED` 必須）。明示 `-Mode cold` 拒否＝`COLD_STOP_REQUIRED`（非 0）、定期コールド窓未達＝`COLD_BACKUP_MISSED`（最終健全世代を無傷保持）。
- **保存先とクラウド持出し境界**:
  - **ローカル一次保存先・ZIP 作業領域**: 別物理ドライブ上（候補例: `E:\fugu-backups\prod\` または `G:\fugu-backups\prod\`。本番退避先パスは **G4 の個別承認で確定**し、ZIP 作業領域も同ドライブ分離。合成検証時は `-BackupRoot` で隔離先指定）。
  - **クラウド同期（既定 `disabled`）**: 許可リスト外のデータやアクセス不能な設定は持ち出さない。**生 DB・生設定・生ログ・個人データ・鍵入りファイルのクラウド持出しは、別途承認されたデータ分類と暗号化/鍵管理が成立するまで無効（`disabled`）に固定**する。

### 3.3 仮目標 RPO / RTO と DB 別スキーマ互換・WAL 隔離

| 指標 | 仮目標（測定条件付き） | 前提条件・注記 |
|---|---|---|
| **RPO 仮目標** | 単一 DB 診断: 最大 4 時間（将来ホット診断併用時）、整合全体復旧点: 日次コールド窓（配備直前は停止後 0 分） | 停止完了・同期完了・遠隔保管の各証跡が揃った場合に限る仮目標であり、未達成の運用成績ではない |
| **RTO 仮目標** | 単一ストア復元: **15 分以内**、全体／ディスク障害復元: **60 分以内** | ローカル検証済み `COMPLETE_COLD` 展開を前提。合成データの計測値は本番実容量・遠隔取得・秘密再供給の証明ではない |

- **ストア別名前空間＋完全 DDL スキーマ互換検査**: 単純 `max()` 合算を禁止し、各 DB の `schemaNamespace`（`schema_history` / `schema_meta.version` / KV `schema_meta` / `PRAGMA user_version`［`Lounge` V3 等］/ DDL 指紋）・全構造（列型/制約/外部キー/索引/トリガー/ビュー）・移行方向・所有 JAR 契約を `backup-manifest.json` へ記録。未知・未証明・下位互換なし・比較元不在は **JAR 単独ロールバックを Fail-Closed で禁止**する。
- **WAL 非混入＆所有証明付き隔離**: 入口閉止・停止証明後、既存 DB＋`-wal`/`-shm`（H2 は `.mv.db`/`.trace.db`/`.lock.db`）は**元の組のまま** `quarantine/<runId>/` へ保全する。完全復元時のターゲット側余剰 DB・ワールド・配布物は **所有証明（レジストリ／旧 `change-set.json`）があるもののみ `quarantine/<runId>/` へ隔離し、所有不明・未知は停止（Fail-Closed）**する。所有根拠のない既存ファイルは削除しない。

### 3.4 復元訓練手順（合成データ限定・凍結原本外への 2 方式分離記録）

本バッチ（`B-221-IMPL`）の復元訓練はすべて**合成 fixture データ＋明示予約・継続所有の隔離スロット（`slot-2` / `slot-3`）または隔離一時展開先のみ**を対象とし、本番バックアップや本番由来プレイヤーデータを一切使用しない（`slot-1` からの clone も禁止）。訓練実測は G0 凍結原本（本書）へ追記せず、独立証跡（`docs/audits/2026-12-13-B-221-restore-drill-log.md`）へ記録する。

1. **`VerifyOnly` 訓練（非起動・非変更検証）**: 合成 `COMPLETE_COLD` アーカイブを検証専用隔離先へ展開し、不変 `backup-manifest.json` 全ファイル SHA-256・全 SQLite `integrity_check=ok`・DB 別スキーマ記述子・非 DB 状態整合を自動検証し別記録する。
2. **完全構成起動復元訓練（合成秘密再供給＋3 者現物照合）**: 検証済み合成 `COMPLETE_COLD` 世代を隔離スロットへ復元し、`secret-resupply.ps1` で合成秘密供給物（`<SupplyDir>/files/`＋`<SupplyDir>/inline-secrets.json`）を再供給→`prod-preflight-check.ps1` 一致確認→単調 `controlEpoch` 発行後に起動（排他ラッパ経由）。Paper ログのみではなく、**合成プレイヤー `fugubot1` の残高・インベントリ/装備現物・未決済台帳・DB・ワールドの 3 者一致とパック配信状態**を検証し、所要時間・規模とともに `VerifyOnly` と別記録する。業務復元証跡は対象資産別に操作ID・本人・現物・数量・保全すべき未決を同じ `captureId` と復元 `runId` に照合し、実行していない型や照会不能な型は正常確認欄に混ぜない。
3. **本番実績との区別**: 合成訓練の合格を本番容量・実データ復旧・遠隔取得・本番秘密再供給の実証扱いしない。

## 4. ネットワーク・トンネル・配信トポロジー（P0：`B-221b`）

### 4.1 既定閉鎖トポロジー＆ポート計画

| 経路 / サービス | ローカル bind | 外部入口 | 許可パス / 拒否パス | 状態（`B-221-IMPL` 時点） |
|---|---|---|---|---|
| **Paper 26.2** | `127.0.0.1:25565`（検証 `1124/1125`） | playit TCP (`atoms-buy.tun.ply.gg`) | Minecraft プロトコルのみ | 既存維持（本番非接触） |
| **`FuguMediaGateway` メイン（playit 側）** | `127.0.0.1:8787` | playit TCP (`practically-terrier.tun.ply.gg:58136`) | **許可**: `/packs/*`, `/v1/token`, `/v1/assets/*`, `/v1/emoji/*`, `/v1/blocks/textures/*`, ローカル `/health`（`jukebox:false, jukeboxMode:"disabled"`／分離時 `jukebox:true, jukeboxMode:"split-loopback"`）<br>**既定物理拒否（`--production` 有無によらず常時）**: **`/v1/jukebox`・`/v1/jukebox/*` → `404 JUKEBOX_PATH_ISOLATED`**（CLI 層 10 行決定表とプログラム層 `ServerConfig` 述語の分離仕様は `B-221-IMPL` §3.6 に一意固定） | Wave 2 で既定閉鎖の物理分離実装＆合成検証 |
| **`FuguMediaGateway` Jukebox 専用リスナー** | `127.0.0.1:8786`（ループバック固定・テンプレート提案・試験時は予備ポート） | Cloudflare Tunnel HTTPS（`jukebox.knt5.com` コメントテンプレートを `config.yml.example` 末尾 `404` 前へ新規追加、パス `^/v1/jukebox/(audio|cover)/[0-9a-f]{64}$` 限定） | **許可**: `GET|HEAD /v1/jukebox/audio/{64hex}`, `/v1/jukebox/cover/{64hex}`<br>**物理拒否**: 他全パス（`/v1/jukebox`, `/v1/token`, `/v1/assets/*`, `/packs/*`, `/health` 等）→ `404` | **外部音声は別受入＆別承認（`B-092` とも別項目）まで OFF**（`start-gateway.bat` 既定非付与）。旧同居互換経路は試験用ソース／成果物へ隔離し配備可能製品・通常 CLI から排除する。新リスナー単体応答を旧経路閉鎖の証明にしない |
| **`FuguEconomyProposalWorker`** | `127.0.0.1:8788` | **外部非公開（ループバック専用）** | `/health`, 提案制御 API（共有秘密認証） | ループバック専用維持 |
| **`patchnotes-site` / `sintyoku` / `FastAPI`** | `:8780` / `:3847` / `:8000` | 既存 `cloudflared` (`knt5.com`, `www.knt5.com`) | 既存 `config.yml.example` の先一致ルール＋末尾 `404` および `^/map(/.*)?$` → `http://127.0.0.1:8789` を回帰維持 | テンプレート回帰検証のみ（実機未変更） |
| **`FuguMapGateway` / `FuguBlockGenWorker`** | 公開ポートは `B-242-MAP-GATEWAY-B221-HOOKS.md` §2 の分離表（本番 `8789`／内部 `8790`、検証 `8889/8890`・`8989/8990`）を正本とし、`FuguBlockGenWorker` との既定 `8789` 衝突は未合意 | 未確定（合意まで） | `^/map(/.*)?$` → `http://127.0.0.1:8789`（テンプレート例） | **合意待ち（自動起動・Watchdog 対象外。本バッチでは排他目録・秘密/DB 棚卸しのみ整合）** |

### 4.2 B-219 静的統合パック＆動的 2 パックの独立世代連結（3 証拠分離）

| 種別 | 構成・元データ | 本番 MediaGateway 配信パス | 世代整合・フォールバック・失敗時契約 |
|---|---|---|---|
| **静的統合パック（B-219）** | `distribution/resourcepack/*/assets` 自動検出（現在 5 パック：`fugu-cooking`, `fugu-gacha`, `fugu-lounge`, `fugu-potions`, `fugu-tv`）→ `FuguUnifiedPack.zip` | `/packs/FuguUnifiedPack.zip` | `build-unified-resourcepack.ps1`（`-OutDir`・`buildId`＋`sha256` 出力追加）終了コードを Fail-Closed 検査。`FuguUnifiedPack.manifest.json`・`resourcepacks/`・`media-gateway/packs/` を同一 `buildId`＋SHA-256 で連結。**`UnifiedResourcePackService` 稼働時の旧サービス抑止および非稼働時フォールバックも別々に確認**。統合パックも待受アドレス・公開経路を実効確認し、`localhost` 応答のみで閉域・配信成立と認定しない |
| **Soundboard 動的パック** | `FuguSoundboard` 動的生成 ZIP（`ResourcePackHost.java`, `http-port: 8167`, `gateway-pack-path`） | `/packs/FuguSoundboardPack.zip` | 静的パック・Hunt パックと分離し、**内蔵 HTTP（`8167/FuguSoundboardPack.zip`、非 200 は FAIL）のバイトを比較元としてミラー先ファイルおよび MediaGateway 配信の 3 者 SHA-256 一致を検証（不在・不一致は G2A FAIL）**。比較元呼出先が `localhost` であることを閉域の証明とせず、待受アドレス・公開経路を実効確認する。ミラー不一致時は配信を先に閉止し、所有根拠のない既存ファイルは削除しない。削除不成立を `404` の証明にしない |
| **BetterModel 動的パック（`B-221b`）** | `plugins/BetterModel/build.zip`（`fugu-rpg` `HuntModelPack.java`） | `/packs/<gateway-path の basename>`（推奨例 `/packs/FuguHuntBossPack.zip`） | 新キー `hunt.model-pack-gateway-path`（`<Target>` 相対・絶対パスとも `<Target>` 内限定）／`hunt.model-pack-public-base-url`（末尾 `/` 除去＋basename）と従来モード `port` 有効範囲 `1..65535`（ミラーモード時は port 無関係にミラー優先）・`enabled=false` 行を確定。ミラー設定不正時は内蔵 HTTP へフォールバックせず停止。`build.zip` ZIP 検証（`>0B`・`ZipFile` 正常オープン・`pack.mcmeta` 存在）通過後のみ原子ミラーし、**生成失敗・破損時はメモリ上 `url/zip/sha1` 全消去に加え既存ミラーファイルも `Files.deleteIfExists` で除去して Gateway `/packs/` からの陳腐バイト配信を物理防止**する。所有根拠のある生成ミラーのみ削除し、所有根拠のない既存ファイルは削除しない。Soundboard／Hunt／統合パックはそれぞれ待受アドレスと公開経路を実効確認し、ミラー不一致時は配信を先に閉止する。削除不成立を `404` の証明にしない |

※ **3 証拠分離**: 配布 ZIP ハッシュ・ビルド JAR ハッシュ・実クライアントで適用された証拠は別々に記録し、実クライアント適用が未観測なら「未検証」と明記する。

### 4.3 既定閉鎖・有効化プロファイル・URL 生成元分離と別受入

- **本番起動口の二重モード停止**: 公開を許す本番起動口（`-ProductionMode`）は `FUGU_REQUIRE_PRODUCTION=1` と `--production` を必須とし、必須モード欠損時または旧互換テストフラグ混入時は起動スクリプト側でも MediaGateway CLI 層でも停止する（CLI 層 10 行決定表とプログラム層 `ServerConfig` 述語の分離仕様は `B-221-IMPL` §3.6 準拠）。旧互換を残す試験起動口を運用へ流用しない。旧同居互換経路は試験用ソース／成果物だけへ隔離し、配備可能な製品成果物や通常 CLI で選べる状態にしない。全起動口で実効モードと閉鎖の成立を独立検証してから公開判断へ進む。
- **外部 URL と専用ループバック URL の解決後交差検証**: `FuguJukebox/config.yml` は `media.production: true`, `media.allow-dev-secret: false`, `media.allow-insecure-remote-http: false`, インライン `media.gateway-shared-secret: ""` を厳守する。`prod-preflight-check.ps1`（`-EnableJukeboxSplitListener`/`-JukeboxPort` ⇔ `start-gateway.bat` 双方向突合）と `stage-prod-26.2.ps1` が `FuguJukebox`＋`FuguMediaBridge` 両設定を交差読取し、`JukeboxConfig.java:278-317,399-424` と同一規則で解決後 URL を評価する。専用入口有効時のみ「明示 HTTPS 独自オリジンかつブリッジ URL（host:port）と不一致（playit 誤継承禁止）」「`media.gateway-local-url` が省略既定でなく明示値 `http://127.0.0.1:<jukeboxPort>` 一致」を必須検証し、既定閉鎖時は `start-gateway.bat` へ Jukebox 引数が一切混入していないことを検証する。なお旧共有前提の `b165-jukebox-sync.mjs` は `STANDALONE` モード限定とし、分離 GATEWAY 検証は `test-b221b-network-pack.mjs` で行う。外部音声は OFF を維持する。既存起動口・旧プロセス・旧公開元から専用分離までの有効構成を同じ配備世代で確認する。新リスナー単体の応答は旧経路閉鎖の証明ではなく、別承認の境界確認が終わらない限り外部公開しない。
- **2 つの別受入と公開分離**: ①既定閉鎖（別入口 OFF・playit `:8787` では常時 `404` の検査対象は旧音声パス `/v1/jukebox` および配下に限定。通常のパック／トークンの扱いは別）と ②専用入口有効化時の Jukebox プレイ体験（旧/新双方での許可・拒否・正規認証動作）は別受入とし、実公開・DNS/Tunnel 反映は `B-092` とも独立した別承認まで行わない。
- **Cloudflare テンプレート回帰条件**: `distribution/patchnotes-site/cloudflare/config.yml.example` は既存 `knt5.com`／`www.knt5.com` の先一致ルール＋末尾 `404` に加え、`^/map(/.*)?$` → `http://127.0.0.1:8789` を回帰条件として維持する（実機 `config.yml` の書換えは別承認）。

## 5. クライアント配布＆世代原子的配備・巻戻し（P0：`B-221c`）

### 5.1 クライアント配布の子工程含む完全隔離・型別検証・3 ゲート分離

1. **型別ハッシュ検証契約**:
   - `installer-manifest.json` (`companion.sha256`)・`packwiz`・`.mrpack` 内 JAR ⇔ ビルド済み `FuguCompanion-*.jar`（**内部 JAR SHA-256**、かつ `BOT_HITS=0` / `JIJ_BOT_HITS=0`）。
   - 隔離合成 `latest.json` (`sha256`)・`releases.json` (`sha256`) ⇔ `FuguClientInstaller-<ver>.zip`（**配布 ZIP SHA-256**）。両者を混同しない。
2. **旧呼出し廃止・全出力/同梱元隔離・旧 JAR 全般清掃・バイパス無し同版異物拒否**: `build-unified-resourcepack.ps1` に `-OutDir` を追加し、`build-client-installer.ps1` から旧 `build-gacha-resourcepack.ps1` 呼出しを廃止する。`build-client-installer.ps1 -OutputBaseDir <dir>` 指定時は親処理・子工程すべての出力（Gradle 出力読取のみ〔公開・成果物 4 ツリーへ書込なし、既存共有キャッシュ・共有ビルド先への書込み禁止。全子工程のキャッシュ含め専用の許可済み根のみ書込み可〕・ダウンロード〔`-SkipDownload` 時は repo payload を SHA-256 検証付き読取専用基線として `<dir>/payload/` へ複製〕・`out/`・`packwiz/`・`installer-manifest`/`version`/`releases`・隔離合成 `<dir>/site-preview/client/latest.json`）を `<dir>` 配下へ隔離し、**ZIP 同梱用の生成マニフェスト/版ファイルも `<dir>` 側から読み込む**。コピー前に `pins.json` 参照外の `*.jar` 全般を `payload/mods/` と `packwiz/mods/` の双方から清掃する。**バイパスフラグは設けず**、G2A の候補版隔離生成は新版 `-InstallerVersion <newVer>` 指定に統一し、既存版に対する異物は 3 ファイル対応表（主比較 `installer-manifest.json` の `companion.filename`/`companion.sha256`/`fabricApi.sha256`・既公開 `latest.json` の `companionFilename`・`releases.json` 版存在検査）で無条件に `VERSION_ARTIFACT_MISMATCH` / `BASELINE_MANIFEST_MISSING` 拒否する。読み取るビルド入力は活動中の共有出力ではなく固定済みの専用読取スナップショットとし、子工程キャッシュ・ダウンロード先・一時ファイルは専用許可根へ分離する（対象外との定義で書込みを許さない）。同版の内容同一性はJARだけでなくインストール処理・同梱物・同梱文書・実依存の正規内容指紋を含めて照合し、時刻によるアーカイブ包装差分とは分離する。根拠がなければ同版候補を公開しない。
3. **3 ゲート分離と無変更主証拠**:
   - **Gate 2A（技術線・ローカル隔離生成）**: `-OutputBaseDir <temp> -SkipSiteCopy -InstallerVersion <newVer>` で隔離先合成 `latest.json` を常に生成（リポジトリ非書込）し Pin・最終 ZIP 内 JAR・版・ZIP SHA-256 を照合（`-SkipSiteCopy` 時は公開先ファイルで合格判定しない）。実行前後に `distribution/{client-installer,packwiz,patchnotes-site,resourcepack}` 全ツリー（**無視ファイル・一時上書き含む**）のファイル一覧・サイズ・mtime・SHA-256 差分 `0` を無変更の主証拠とし、`git status` は補助に限定する。前後のファイル一覧・SHA一致は証跡の一部に限定し、既存配備ツリーを全子工程から実効的に書込み不可化する（書込み可能な隔離領域だけを明示する）。一時的な既存公開先変更を事後ハッシュ一致で合格にしない。
   - **Gate 2B（独立明示許可時のみ）**: 当該会話での新規明示 OK 後にのみ `pins.json`, `installer-manifest.json`, `version.json`, `releases.json`, `distribution/packwiz/**` の 5 種を更新。
   - **Gate 2C / G4（別承認）**: `patchnotes-site/downloads/`・`latest.json` 外部公開は制作と別手順・別承認。

### 5.2 `stage-prod-26.2.ps1` / `rollback-26.2.ps1` の世代原子性・4 区分認定・統一更新順

1. **ターゲット識別・検証枠所有継続・権限分離**: `Resolve-FuguTargetIdentity` で正規ルート・環境区分・予約・`runId`・`coordLeaseId`・`op.lock` の継続所有を復元終了まで固定。`-AllowProduction` と `-ProductionMode` を分離し、`slot-1` フォールバック（`start-all.ps1`/`live-test.ps1`/`real-client-test.ps1`/`smoke-companion-required.ps1`/`verify-phase-a-claim-path.ps1`/`apply-discordsrv-chat-formats.ps1`/`apply-discordsrv-secrets.ps1` 含む）・復元未完了枠の引継ぎを禁止する。共有枠所有はローカル `op.lock` に加え共有予約管理の復元完了まで継続し、期限失効・後継取得が起きても復元未完枠を割り当てない独立保全状態を設ける（成立させられない共有枠は使わず、他者が引き継がない使い捨て隔離に限定する）。
2. **初回原子公開 vs 既存排他入替・4 区分認定単位＆配置パス**: 初回原子公開（`CreateNew`）と既存入替（`write(.tmp)→Flush(true)→File.Replace`）を別操作とし、ターゲット実体・`<Target>/.fugu-infra/instance-bootstrap.json`・外部 `<BackupRoot>/state/<instanceId>-epoch-hwm.json`・5 状態 JSON 破損有無の完全真理表（`B-221-IMPL` §3.4 正本表）を唯一単位として `FRESH_INIT`（通常新設は HWM 初期 `committedEpoch:0`、初回 restore 初期化特例は事前検証済み archive 側 floor `max(archiveManifestEpoch, archiveDbEpoch, archiveJsonEpoch)` を `CreateNew` 初期値とする） / `LEGACY_ADOPT`（明示 `-InitializeInfraState` のみ）/ `MANAGED` / `HWM_RECOVERY`（別承認の独立静止復旧主体のみ、`preserved` 含む floor 導出式＋必須源破損時拒否・初期状態 `RECOVERED`）を区別する。両方の状態区分が欠損する既存実体や異常組合せ（`E0B1H1` 等、Step 2 保持者述語例外除く）は新規にせず `DIRTY_ABORTED` とする。状態ファイルは `<Target>/.fugu-infra/{instance-bootstrap,maintenance.lock,generation-state,change-set,op.lock.owner,watchdog-state,watchdog-services}.json`・`maintenance.flag`・`op.lock` および `<BackupRoot>/state/<instanceId>{-epoch-hwm.json,.hwm.lock,/preserved/<runId>/pre-state.json,/proof-history/<controlEpoch>.json}` に固定配置する。単一ファイルの置換を複数 JSON・BOM・ワールド・台帳の同時確定と同一視しない。`FRESH_INIT` 判定では既存ワールド・全対象DB・未決業務台帳と外部保全識別を正負目録で確認し、3ファイル不在のみで新規認定しない（3ファイル不在だけは新規証明としない）。`CreateNew` の存在排他を内容の安全公開と混同せず、原状不明や片側だけの初期化で `ACTIVE` を公開しない。
3. **統一更新順序（事前排他＋停止確認 → Step 0〜4）と各点クラッシュ閉鎖保証**（完全ステップ別閉鎖表・HWM/proof 連鎖保管スキーマ・子スクリプト再入トークン `FUGU_OP_LOCK_TOKEN` の単一正本は [B-221-IMPL-INFRA-FOUNDATION.md](../batches/B-221-IMPL-INFRA-FOUNDATION.md) §3.4）：
   - **事前排他＆停止確認**: `op.lock`（＋`op.lock.owner.json`）と `<BackupRoot>/state/<instanceId>.hwm.lock` を `FileShare.None` で排他取得・全 Step 連続保持し、Step 0 前に `Assert-TargetServerStopped` を通過する（ロック契約参加者の同時実行だけを排除。独立したOS側排除が最初から窓全体で証明できない限り、復元・配備・世代変更は始めない）。
   - **Step 0**: 変更前の元設定・元 BOM・元 `generationId`・現在最高 `controlEpoch`（DB read-only）を run 固有不変 `<BackupRoot>/state/<instanceId>/preserved/<runId>/pre-state.json` へ保全し、次に使う `reservedControlEpoch` を外部 HWM へ `RESERVED` 予約（使い回し禁止。**restore 時は予約源へ検証済み archive 側の `archiveManifestEpoch`〔`manifestSha256` 検証済み `highestControlEpoch`〕および archive 内 `archiveDbEpoch`/`archiveJsonEpoch` も含め、復元先側源および独立予約証跡の既知最大値と合わせて `max + 1` とし `pre-state.json` へ併記する**）。外部 Controller 時は任意引数禁止・`controller-epoch-proof.json` 所有権＋`lastProofSha256` 連鎖＋鮮度検証必須（途中クラッシュ時はターゲット無変更。片側証跡だけの残存と不明時の閉鎖を下記で扱い、旧値再利用を許さない）。外部Controllerの確定証拠は出所を信頼済み権威と独立照合し、対象・復元run・予約世代・計画BOMへ束縛する（内容ハッシュや鮮度だけで発行者の真正性を証明しない）。下限復旧には確定値に加え、確定前でも一度予約した値を対象・実行・世代とともにHWM本体とは別の不変証跡から回収する。独立記録より先に世代を使用しない。欠落時は必要な下限を推定せず閉鎖する。同一の状態列挙をスキーマとStep 3/4で同期し、予約・確定の曖昧な状態では起動しない。 先に対象・run・予約世代を束縛する独立不変記録を作成して読戻し、その後HWMを同値で予約して耐久読戻しする。独立予約記録とHWMの対象・run・値が一致するときだけStep 1を解禁する。間の中断で記録のみ残れば予約候補を再利用しない。記録の欠落・矛盾を解決できない間はStep1に進まない。
   - **Step 1**: 連続保持中の `op.lock` 下で `maintenance.lock.json` (`IN_PROGRESS_*`) → **`infra-common.ps1` (`Set-FuguMaintenanceDesiredState`) が `desired-state.json` を現行 committed `controlEpoch`・現行 `deploymentId` のまま `MAINTENANCE`** → 全起動口停止証明 → `change-set.json`（`modified`/`created[existedBefore:false]`/`removed`/`preserved`）確定＆事前退避（途中クラッシュ時は配布物・DB・ワールド未書換のまま `MAINTENANCE`＋`maintenance.lock != CLEAR` で閉鎖）。
   - **Step 2**: 配布物配置または復元展開（所有証明付き余剰隔離・未知停止）→ 全構成物 SHA-256・**計画 BOM `deploymentId` ⇔ 全設定ファイル `deployment-id` 一致**・**実効設定ハッシュ含む `generationId`**（`B-221-IMPL` §3.4 入力集合・形式別正規化）・DB 別 DDL 互換・未決済 3 者突合を同一実行に固定検証（途中クラッシュ時は `DIRTY_ABORTED` 閉鎖、新規 Step 0 を禁止し 3 種の切戻し/復旧判断へ接続）。 旧世代のCOMMITTED状態だけでは現在runのコミットとは認めない。
   - **Step 3**: 合成local-onlyのWave 1ではW1-Aの共通ライブラリで同一契約を実行し、Wave 2の修正前の入口は呼ばない。Wave 2で同じ処理に接続した`controller-set-desired.ps1`経由時（`FUGU_OP_LOCK_TOKEN`＋`-RunId`＋`-ControlEpoch <reservedControlEpoch>`＋計画 `-DeploymentId`）が `MAINTENANCE` のまま `desired-state.json` へ**計画新 `deploymentId`＋`reservedControlEpoch`** を反映（`local-only` 時は `controller-epoch-proof.json` 更新＆`proof-history/<epoch>.json` 保管、`external-controller` 時は外部 proof 連鎖・鮮度照合＆保管）し外部 HWM `COMMITTED`（`lastProofSha256` 更新）（途中クラッシュ時は閉鎖維持・新下限保全済みで逆行不可）。
   - **Step 4**: 全世代（`generationId`）・`desired-state.json.deploymentId == 計画 BOM deploymentId`・確定済み新 epoch・永続保守状態・全起動口設定を**同一判定関数で照合した最終段階でのみ** `ACTIVE` → `generation-state.json` `COMMITTED` → `maintenance.lock.json` `CLEAR` → `.hwm.lock`・`op.lock` 解放（途中の `ACTIVE` 文字列や世代名単独で開門しない）。
4. **全起動口排他参加・独立静止復旧・3 判断分離**: **生成 5 起動口（`start.bat`, `start.ps1`, `media-gateway/start-gateway.bat`, `ai-worker/start-worker.bat`, `map-gateway/start-map-gateway.bat`）および単独 `start-map-gateway.ps1`**（Map は `8789` 衝突未合意のため自動起動・Watchdog 対象外とし、排他目録・秘密/DB 棚卸しのみ整合）・`start-all.ps1`（`-Target` パラメータ化）・`controller-set-desired.ps1`（`-ForceEpoch` 廃止・外部 HWM＆`proof-history/`・単独/stage ライフサイクル＆再入トークン）・`live-test.ps1`・`real-client-test.ps1`・`verify-slots-init.ps1`（robocopy `/XD` へ `.fugu-infra` を追加し、source からの誤コピーインと `-Refresh`(`/MIR`) による宛先 infra 状態 purge の双方を禁止して `MANAGED` を維持）・`smoke-companion-required.ps1`・`verify-phase-a-claim-path.ps1`・`apply-discordsrv-chat-formats.ps1`・`apply-discordsrv-secrets.ps1`・`secret-resupply.ps1`・Watchdog すべてを共通排他ゲートへ接続する。破損による通常起動閉鎖と、独立した静止復旧主体による読取専用事実採取（`Inspect-FuguInfraState`）および別承認静止復旧を分離する。完全復元後再開・DB スキーマ差分なし証明下での JAR 限定切戻し・同一データ世代復元は別判断とする。
5. **パック失敗遮断＆`start-gateway.bat` 既定 OFF**: 全パックビルダー終了コードを Fail-Closed 検査し、`deployment-id` を単一正本と一致同期する。`start-gateway.bat` は既定 `--jukebox-root`/`--jukebox-port` 非付与（外部音声 OFF）、`-ProductionMode` は `FUGU_REQUIRE_PRODUCTION=1`＋`--production` 必須とし、一時 worktree パスハードコードを排除する。

## 6. 死活監視・独立非対話再起動・クラッシュ検知（P1：`B-221d`）

### 6.1 永続保守共有・所有取得＆adopt・`op.lock` 短窓取得・起動口境界

- **3 系統永続保守共有（現状態保全優先）**: `watchdog-prod.ps1` は ①`<Target>/.fugu-infra/maintenance.lock.json`（`state != CLEAR` または破損）、②`<Target>/controller/desired-state.json`（`MAINTENANCE`）、③`<Target>/.fugu-infra/maintenance.flag`（インスタンス固有）のいずれかが有効な間は自動再起動を絶対抑止する。**保守中は Watchdog だけが再開することを許可せず、通常再起動より現状態の保全を優先する**。`op.lock` はポーリング待機中に常時保持せず、起動・停止・状態遷移の短窓でのみ取得し、他管理スクリプトが保持中なら即退避する。
- **所有取得手順・再起動後 adopt ＆所有不明非作用**: 起動時は `Start-Process -PassThru` の `PID`/`StartTimeUtc` と `Win32_Process.CommandLine` 非機密 SHA-256 指紋を採取し、**起動完了扱いの前に `<Target>/.fugu-infra/watchdog-state.json`（原子置換＋fsync）へ `CIRCUIT_OPEN`・失敗回数・ウィンドウ時刻・対象所有を永続化**する。Watchdog 再起動時は `PID 生存`＋`StartTimeUtc`（±1s）＋`CommandLine 指紋` の **3 点全一致時のみ所有 adopt** とし、不一致・未記録ポート待受・記録前クラッシュ時は **`UNOWNED_PROCESS` として停止・強制終了・同一ポート二重起動を一切行わず警告通知＆停止維持**する。Watchdogは起動より前に対象・予算・開始意図の記録を固定し、起動後の実受入主体と同一IDを照合する。意図と現物のどちらかが不明なら保全し、PIDや応答だけで再起動・停止しない。所有記録前に監視が死んだ対象・別世代・起動確定未確認は非作用として保全し、保守と再起動許可の順序を最終開始権で決め、起動中も同じ世代と所有を検証する。観測不能を異常確定として広域停止や再起動に使わない。起動側は開始権を保持し、子孫の稼働登録まで同一操作の引継ぎを確認する（ロック保持をPID生存だけで推測しない）。
- **独立非対話起動口と権限限界**: 広域プロセス名強制終了や対話プロンプトを使用せず、`distribution/scripts/lib/watchdog-services.example.json`（実行時 `<Target>/.fugu-infra/watchdog-services.json`）で独立非対話起動口を固定する。ログオン権限タスクはサインイン前監視を保証しないため、Wave 3 は `register-user-tasks.ps1 -DryRun` 検証に限定し、実 OS 登録・FW・外部通知は別承認まで保留する。

### 6.2 4 状態分離・観測チャネル別監視マトリクス（未合意サービス除外）

異常を **①生存、②局所異常、③依存先異常、④外部不明** の 4 状態に分離し、**原因不明（外部不明）・依存先異常時は再起動せず停止／通知を維持**する。局所異常と依存先異常は同一時点・実効構成で別に照合し、いずれかが不明なら再起動判断へ進まない。

| # | 対象 | 1. プロセス所有確認 | 2. ローカル健全性（局所異常判定） | 3. 経路遮断 / 4. 依存・外部不明判定 |
|---|---|---|---|---|
| 1 | **Paper** | 固有 PID＋起動時刻＋`Win32_Process.CommandLine` 指紋一致 | 対象ループバック TCP＋`<level-name>/session.lock` 非破壊排他オープン試行（`FileShare.None`） | 外部（playit）はローカル正常下のみ参考観測（不明時通知のみ） |
| 2 | **`FuguMediaGateway`** | 固有 PID＋起動時刻＋`CommandLine` 指紋一致 | `GET http://127.0.0.1:8787/health`（`200`＋`ok=true`） | 常時 `:8787` `/v1/jukebox/audio/<64桁0>`→`404 JUKEBOX_PATH_ISOLATED`；専用 `:8786` 有効時 `/v1/jukebox/audio/<64桁0>`→`401 NO_TOKEN` ＆ `/v1/jukebox/audio/_probe`→`400 BAD_HASH` ＆ `/v1/token`→`404` |
| 3 | **`FuguEconomyProposalWorker`** | 固有 PID＋起動時刻＋`CommandLine` 指紋一致 | `GET http://127.0.0.1:8788/health`（`200`、S10 有効時） | 外部非公開 |
| 4 | **`patchnotes-site` (`:8780`)** | 固有 PID＋起動時刻＋`CommandLine` 指紋一致 | `GET http://127.0.0.1:8780/client/latest.json`（`200`、有効時） | 外部は `cloudflared` 観測と分離 |
| 5 | **`playit` / `cloudflared`** | 固有 PID＋起動時刻＋`CommandLine` 指紋一致（`UNOWNED_PROCESS` 非作用） | 対応ローカルオリジン全正常が前提 | 依存先異常時はトンネル再起動禁止。外部不明時は**再起動せず停止／警告維持** |

※ `FuguMapGateway` と `FuguBlockGenWorker` はポート衝突（`8789`）合意まで監視・自動起動対象外とする（`B-242e` 統合済み。ただし排他目録・秘密/DB 棚卸しのみ整合し、Watchdog 対象へ暗黙に追加しない）。

### 6.3 バックオフ・サーキットブレーカー・秘密非露出通知

- 指数バックオフ `5s → 15s → 45s → 120s`、10 分以内 4 回失敗で `CIRCUIT_OPEN` 永続化停止（手動介入待ち・再起動後も引継ぎ）。
- 通知ペイロードには秘密値・Webhook URL・トークン・フルパス・生例外を含めず、イベント区分・サービス ID・短い理由コードのみ記録する（Wave 3 ではループバックモック受信機のみで検証）。

## 7. 安全ローテーション・WAL 保守・空き容量監視（P2：`B-221f`）

### 7.1 後継復元確認済みの削除保護とローテーションポリシー

- **絶対保護（削除禁止）**: ①最後の検証済み `COMPLETE_COLD` 世代、②**同一対象・後継世代の実復元＋実読戻しの独立判定証拠が未確認の `COMPLETE_COLD` 世代**（`VerifyOnly` は実復元成功証拠としない）（本規則は `COMPLETE_COLD` バックアップ世代専用、`stage-*` には下表の別基準を適用）、③ピン留め世代（`pre-deploy-*` / `pinned: true`）、④確認待ち最新世代、⑤復元隔離フォルダ（`quarantine/`）、⑥進行中 `.staging`/`.tmp`。削除は固有 ID・保持超過・後継復元確認済みのみに限定し、保護後に空き容量不足なら**停止（Fail-Closed）＋CRITICAL 通知**する。最後の健全世代の削除判断には、同じ対象・後継世代の実復元＋実読戻しが独立判定された証拠を要求し、不在・種類不一致では削除しない。監査では削除を一切実行しない。

| 対象 | 保持・ローテーション基準 | 安全条件 |
|---|---|---|
| `plugin-backups/stage-*` | 直近 10 世代保持（`COMPLETE_COLD` 後継規則とは別基準） | ピン留め・現行/直前世代保護、`op.lock` 取得下のみ |
| `logs/*.log.gz` / `crash-reports/*` | 30 日（クラッシュは 30 日または最新 30 件） | 稼働中 `latest.log` 対象外 |
| `playit-agent.log` / Watchdog ログ | 50 MB 超過時 3 世代 / 14 日・20 MB 上限 | インスタンス固有パス一致確認 |
| `%LOCALAPPDATA%\Temp\fugu-build\*` | `git worktree list --porcelain`＋`Get-FuguBuildRoot` 逆算除外＋正規直下非リパースポイント `<slug>-<hash8>`＋24h 超＋非ロック＋**`Win32_Process` 稼働中 Gradle/Java/PS 補助照合** | **照合一致・所有不明・CIM 失敗/権限不足時は列挙のみ（削除禁止）** |

### 7.2 SQLite WAL 事前判定・返値検証（負値拒否）と稼働中非強制

- `sqlite-ops.mjs` は `Resolve-FuguTargetIdentity`＋`asset-registry.json` 所有権確認＋`op.lock` 下で対象 DB を操作し、**操作前に `PRAGMA journal_mode` を確認して `wal` 以外なら `CHECKPOINT_NOT_APPLICABLE`（`(0,0,0)` 偽成功を防止）を返す**。WAL モード時は `PRAGMA wal_checkpoint(...)` 返値 3 列 `(busy, log, checkpointed)` を必須検査し、**`busy != 0`・`log != checkpointed`・`log < 0` または `checkpointed < 0`（負値・WAL 非適用）**はいずれも健全完了に数えず非成功扱いとする。
- **稼働中の強制処理禁止**: ライブ稼働中は既定で `TRUNCATE` を実行せず WAL サイズ監視（64 MB 超過で WARN）または明示時のみ `PASSIVE` に留め、`TRUNCATE` は全書込停止確認済みのコールド保守窓でのみ実行する。

### 7.3 空き容量閾値

- 対象ドライブ（ターゲット・承認済みローカル一次退避先ドライブ等）：20 GB 未満で `WARN`、10 GB 未満で `CRITICAL`（保護対象を削らずに容量不足が解消しない場合はバックアップ・ステージ開始を Fail-Closed 中止）。

## 8. 純粋 Read-Only 秘密検査・設定検証・Git 保護（P1：`B-221e`）

### 8.1 全 11 系統シークレット＆2 プロファイル同一検査表（稼働設定同一性証拠付き・`SEC_MAP_GW` は集約表示）

`distribution/scripts/prod-preflight-check.ps1` は**純粋 Read-Only**（実サービス疎通・ACL 変更・昇格・ファイル生成を一切行わない）で、選択プロファイル（`verify-synthetic` / `prod-readiness`）と有効サービス表に基づき検査し、**項目 ID・秘密分類・供給方式（`file`/`env-synthetic`）・短い理由コード・非機密の稼働プロファイル構成識別子（稼働設定値の組と検査入力が同一プロファイルである証拠）のみ**を出力する（秘密の値・文字数・生ハッシュ/指紋・フルパス〔ローカル絶対パス〕・生例外非露出）。**全プロファイルで `__RESUPPLY_REQUIRED__`（大文字小文字無視）の残存は明示的に `UNRESUPPLIED_PLACEHOLDER` で FAIL 拒否する**。相対パス解決の許可ルートは送信側 Java 契約に厳密一致させる（`FuguMediaBridge`/`FuguSoundboard`/`FuguDiscordHub`/`FuguMap`: 各プラグイン `dataFolder` 配下、`FuguJukebox`: `<Target>/plugins/` 配下、`FuguCooking`/`FuguVillagerBridge`/`FuguProposalBridge`: `<Target>` サーバールート配下。`CookingAiClient`/`TraderAiClient` の `dataFolder/sarashina-api-key.txt` フォールバックも含む）。環境変数供給は `prod-readiness` で拒否（ファイル供給必須）、`verify-synthetic` のみ明示 opt-in 許容。型・ファイル境界・既定値・供給源不明はいずれも停止する。秘密分類はバックアップ本体だけでなく `pre-state`・一時書出し・差分・失敗時退避・ログ・監査票にも適用し、秘密入り実効設定の生コピーを一般証跡へ出さない。無効機能に残る秘密も証跡対象から除外する。

| # | 項目 ID | 供給源（送信側 Java 同一解決契約・`excluded-resupply-secret`） | 共有側・基本検証条件 | プロファイル適用（`verify-synthetic` / `prod-readiness`） |
|---|---|---|---|---|
| 1 | `SEC_MEDIA_GW` | `media-gateway/media-gateway.secret` ⇔ `plugins/FuguMediaBridge/media-gateway.secret`（＋`FuguJukebox` 共有参照） | 16 文字以上、`change-me`/`dev-only-change-me` 禁止、両ファイル一致、インライン空欄必須 | `verify-synthetic`: S9 有効時のみ必須（合成非 dev 秘密で検証）<br>`prod-readiness`: **常時必須**（dev 値・インライン全面拒否） |
| 2 | `SEC_PROPOSAL` | `ai-worker/proposal-secret.txt` ⇔ `plugins/FuguProposalBridge` `shared-secret-file`（`B-221e` 実装） | 16 文字以上、dev 値禁止、ペア一致、`config.yml` インライン空欄必須 | `verify-synthetic`: S10 有効時のみ必須<br>`prod-readiness`: S10 有効時必須（dev 値・インライン全面拒否） |
| 3 | `SEC_KIMI` | `FuguDiscordHub` `kimi-api-key-file` 解決先（既定 `plugins/FuguDiscordHub/kimi-api-key.txt`） | 非空、プレースホルダー禁止 | `verify-synthetic`: 要約有効時のみ必須<br>`prod-readiness`: 要約有効時必須 |
| 4 | `SEC_TYPESAFE` | `ai-worker/typesafe-api-key.txt` | 非空、`PASTE_TYPESAFE_API_KEY_HERE` 禁止 | `verify-synthetic`: Jev 有効時のみ必須<br>`prod-readiness`: Jev 有効時必須 |
| 5 | `SEC_SARASHINA` | `FuguVillagerBridge` `haggle.ai.api-key-file` / `FuguCooking` `ai.api-key-file` 解決先（例 `ai-worker/sarashina-api-key.txt` および `dataFolder/sarashina-api-key.txt` フォールバック） | 非空、プレースホルダー禁止（`prod-readiness` は env 代替禁止） | `verify-synthetic`: AI 値切り／AI レシピ有効時のみ必須<br>`prod-readiness`: いずれか有効時必須 |
| 6 | `SEC_COOK_VISUAL` | `FuguCooking` `ai.visual.api-key-file` / `fallback-api-key-file` 解決先 | 非空、プレースホルダー禁止（`prod-readiness` は env 代替禁止） | `verify-synthetic`: リモート Visual AI 指定時のみ必須<br>`prod-readiness`: リモート Visual AI 有効時必須（ループバック専用時は任意） |
| 7 | `SEC_SOUNDBOARD` | `plugins/FuguSoundboard/discord-bot-token.txt` | 非空、プレースホルダー禁止 | `verify-synthetic`: Discord インポート有効時のみ必須<br>`prod-readiness`: Discord インポート有効時必須 |
| 8 | `SEC_MEDIA_WEBHOOK` | `media-gateway/discord-webhook.url` | `https://discord.com/api/webhooks/` 形式、`CHANGE_ME` 禁止 | `verify-synthetic`: 合成ダミー URL 形式検証（外部送信なし・有効時必須）<br>`prod-readiness`: S9 Discord 投稿有効時必須 |
| 9 | `SEC_MAP_INTERNAL` | `map-gateway/map-gateway.secret` ⇔ `plugins/FuguMap/map-gateway.secret` | 16 文字以上、ペア一致 | `verify-synthetic`: Map 有効プロファイル時のみ必須<br>`prod-readiness`: Map 導入・ポート合意後の有効時必須 |
| 10 | `SEC_MAP_WEB` | `map-gateway/discord-oauth.secret`（16+）, `map-gateway/cookie-signing.secret`（32+） | プレースホルダー禁止 | `verify-synthetic`: MapGateway 有効時のみ必須<br>`prod-readiness`: MapGateway 有効時必須 |
| 11 | `SEC_CORE_MISC` | **構造上インライン必須キー**（`FuguCore` `daily-challenge-secret`、`DiscordSRV` `BotToken`、`server.properties` `enable-rcon=true` 時 `rcon.password`〔16+〕：空欄検証の対象外・バックアップ時は `__RESUPPLY_REQUIRED__` マスク保存・復元時は `secret-resupply.ps1` 単一正本で再供給）＋稼働時 `BlockGenWorker` `--secret-file` | 各開発既定値（`fugu-daily-dev-secret` 等）・`__RESUPPLY_REQUIRED__`・空欄・弱パスワード禁止 | `verify-synthetic`: 合成プロファイル指定項目で dev 値・マスク残存拒否を検証<br>`prod-readiness`: **有効機能全件必須**（既定値・マスク残存・弱パスワード全面拒否） |
| 集約（非加算） | SEC_MAP_GW | 正規 SEC_MAP_INTERNAL と SEC_MAP_WEB の検査結果を集約表示 | 独立の供給物・ファイル検査・コピーを追加しない。両系統の既存検査だけを根拠にする | 適用・必須の判定も両系統の行に委譲。無効時は値・長さ・ハッシュを記録しない。 |

### 8.2 本番モード設定整合検査（Fail-Closed）

- `server.properties`: `online-mode=true`（`enable-rcon=true` 時は強力 `rcon.password` 必須）
- `FuguCore`: `companion-required: true`, `phase-a-auto-verify: false`, `unified-resource-pack.enabled: true`
- `FuguDiscordHub`: `link-required: true`, `identity-kick-on-conflict: true`
- `FuguMediaBridge`: `production: true`, `allow-dev-secret: false`, `allow-remote-control: false`, ループバック `control-base-url`, インライン秘密空欄
- `FuguJukebox`: `media.production: true`, `media.allow-dev-secret: false`, `media.allow-insecure-remote-http: false`, インライン `media.gateway-shared-secret: ""`。`-EnableJukeboxSplitListener` 指定時は `-JukeboxPort` と `<Target>/media-gateway/start-gateway.bat` の `--jukebox-port` 双方向一致・有効範囲 `1..65535`＆メイン `--port` 非衝突を検査（不一致＝`JUKEBOX_PORT_MISMATCH`、未検出＝`JUKEBOX_PORT_UNRESOLVED`、範囲外/衝突＝`INVALID_JUKEBOX_PORT`）のうえ、`FuguMediaBridge/config.yml` と交差読取し解決後 `media.gateway-base-url` が明示 HTTPS かつブリッジ URL の host:port と不一致、かつ `media.gateway-local-url` が省略既定でなく明示値 `http://127.0.0.1:<jukeboxPort>` 一致を必須検証。`-EnableJukeboxSplitListener` 非指定（既定閉鎖）時は `<Target>/media-gateway/start-gateway.bat` に `--jukebox-port`/`--jukebox-root`/旧互換フラグが一切混入していないことを必須検証（混入＝`UNEXPECTED_JUKEBOX_FLAGS`）。
- `FuguProposalBridge`: `production: true`, `allow-dev-secret: false`, `allow-remote-worker: false`, `auto-apply-within-guardrail: false`, `require-dual-approve: true`, インライン秘密空欄
- `FuguMap`（有効時）: `gateway.host` ループバック、`gateway.production: true`、ポート非衝突。Cloudflare テンプレート `^/map(/.*)?$` → `http://127.0.0.1:8789` の回帰維持
- 実効 `deployment-id` 一致：`controller/desired-state.json` 64 桁 hex と全有効プラグイン `config.yml`・全 `start*.bat` の完全一致
- 曖昧な YAML/設定記述・必須キー欠落・サービス間組合せ矛盾はすべて非 0 終了で停止する。

### 8.3 Git 追跡有無と内容機密性の分離（ACL 変更は検査外）

- **新規誤コミット防止（`.gitignore` 新規追記 14 パターン：未保護 11＋H2 明示 3、および末尾へ `!*.example` 新規追加〔既存 `!.env.example` と併せ維持〕）**: `discordsrv.secrets.ps1`, `**/discordsrv.secrets.ps1`, `**/*webhook*.url`, `**/*api-key*.txt`, `**/*secret*.txt`, `**/*token*.txt`, `*.sqlite`, `*.sqlite-wal`, `*.sqlite-shm`, `*.sqlite-journal`, `*.db-journal`, `*.mv.db`, `*.trace.db`, `*.lock.db`。`git check-ignore` 試験は未追跡ファイルの新規抑止のみを検証する。
- **既追跡秘密・DB 監査（別検査）**: `git ls-files` で既に追跡されている秘密・DB ファイルが 0 件であることを独立確認する（`*.example` テンプレートは対象外）。
- **内容機密性の独立管理**: Git 追跡対象外であっても機密内容はバックアップ・クラウド・ログへ流さない（`excluded-resupply-secret` 分類）。`icacls` による ACL 絞り込みは `prod-preflight-check.ps1` から排除し、将来の本番秘密配置ランブック（手動操作）へ分離する。

## 9. 段階実装ロードマップ＆承認・証跡分離

技術合格（単体・合成試験）、独立判定（Dot 独立監査）、配布ピン更新（`G2B`）、外部公開（`G2C`）、本番配備判断（`G4` / `B-092`）はすべて分離する。G0（文書判定）、Wave 1 着工、`G2B`（ピン更新／制作）、`G2C`（外部公開）、`G4`（本番）の各許可は別々に扱い、G0 合格や Wave 1 着工許可を後段許可へ読み替えない。採点対象は計画・親設計・実効 `main` をハッシュで固定し、Rev4.4／Rev4.5 の過去パトロール記録を Rev5 の合否へ合算せず `【参考：当時の記録】` として分離する（監査は Dot 独立監査へ一本化し、予定時点の静的計画・提出側 0 件報告・後日の合成訓練実測を一票に足し合わせない）。G3 実測や後日訓練記録は本書（G0 凍結原本）へ書き込まず独立証跡へ記録し、対象や資産が変われば期限前でも再確認する。

- **G0（文書のみ）**: 設計再提出（本書 Rev5＋[B-221-IMPL-INFRA-FOUNDATION.md](../batches/B-221-IMPL-INFRA-FOUNDATION.md) Rev5 の内容 SHA-256 明示・Dot 独立監査合格。提出計画・親設計・参照報告の SHA、提出基線と観測 `main`、担当範囲を記録し、対象版の異なる並列ゼロ記録を Rev5 の判定へ合算しない）
- **G1（技術線・Wave 1: `B-221a` + `B-221e`）**: 合成データ＋明示予約・継続所有 `slot-2`/`slot-3` でのバックアップ/復元・Cooking タブ区切り 5 正規状態含む 3 者実照合・`secret-resupply.ps1` 合成秘密再供給・純粋 Read-Only 秘密検査 受入必須：OS側排他が監視開始時から終了まで同じrunに有効で、合成元・許可根・全書込主体・開始権引継ぎを観測し、非合成源不参照、所有失効・監視断では合格を出さない。
- **G2A（技術線・Wave 2: `B-221b` + `B-221c`）**: 既定閉鎖の物理リスナー分離・Hunt 失敗時既存ミラー削除・3 パック系統連結・世代原子的配備/巻戻し・子工程含むローカル隔離生成＆4 ツリー無変更主証拠 子計画§5.1 G2Aの同一世代での旧起動口・旧プロセス・旧公開元の閉鎖を技術証拠として参照。局所404だけで実公開閉鎖は認定しない。実経路と承認は別、外部音声は既定OFF。
- **G2B（独立明示許可時のみ）**: 当該会話での別明示許可後にのみ `pins.json` 等 5 種を更新（公開なし）
- **G3（技術線・Wave 3: `B-221d` + `B-221f`）**: 合成対象 4 状態分離・状態永続 Watchdog・安全保守・独立証跡への `VerifyOnly`＆起動復元訓練分離実測
- **G2C / G4（別バッチ `B-092`＋別公開承認）**: `B-223`〜`B-232` 前提および `B-200` 契約を維持したうえで、本番配備・退避先確定・外部公開・外部 Jukebox・実トンネル/DNS・クラウド分類/暗号化・実 OS タスク/FW 登録を項目別にその時点の会話で承認する。

## 10. 障害・復旧ランブック骨子（中断閉鎖・独立静止復旧・人主導再開）

1. **クラッシュ／`CIRCUIT_OPEN` 時**: `<Target>/.fugu-infra/maintenance.lock.json`（または `maintenance.flag`）と `watchdog-state.json` で閉鎖を維持し、通常再起動より現状態の保全を優先する。ログ・クラッシュレポートで原因切り分け後に人の判断で復旧・解除する。
2. **DB・未決済台帳破損時**: 即座に全起動口を停止し、既存 DB＋`-wal`/`-shm`（H2 含む）を元の組のまま `quarantine/<runId>/` へ保全（所有不明・未知の余剰物は停止）。独立した読取専用事実採取（`Inspect-FuguInfraState`）のうえ、別承認の静止復旧主体が検証済み `COMPLETE_COLD` 世代を隔離検証し [S5-5-PROD-GATE.md](S5-5-PROD-GATE.md) 準拠の一式復元＋`secret-resupply.ps1` 秘密再供給を行い、喪失時間幅・未決済 5 正規状態（Cooking タブ区切りジャーナル含む）・現物 3 者対応を突合し、新 `controlEpoch` 確定と独立確認の後にのみ入口を開ける。業務復元証跡は対象資産別に操作ID・本人・現物・数量・保全すべき未決を同じ `captureId` と復元 `runId` に照合し、実行していない型や照会不能な型は正常確認欄に混ぜない。
3. **配備中断・ロールバック時**: 中断や状態不明時は自動再開・不明移行再実行・Step 2 後新規 Step 0 を行わず保守閉鎖を維持する。完全復元後再開・DB スキーマ差分なし証明下での JAR 限定切戻し（`rollback-26.2.ps1`、`created` 削除差分含む）・同一データ世代再復元を別判断として選択する。
4. **トンネル断時**: 生存→局所異常→依存先異常→外部不明の順に切り分け、依存先異常・外部不明時は自動再起動せず停止／通知を維持して人の判断で復旧する。
5. **復帰不能時の責任者・手動経路**: 実機サービス登録や外部公開を行う前に、運用責任者（サーバー管理者）と Watchdog 非依存の手動停止・事実採取・手動静止復旧コマンド経路を確定してから進める。

## 11. 世代の証拠基準および技術参照

1. **識別と構成（不変 manifest と後続証跡の分離）**: 取得時不変 manifest に、対象インスタンス、環境区分、`generationId`（`B-221-IMPL` §3.4 定義の実効設定ハッシュ含む）、正規ルート、BOM/`deploymentId`、`highestControlEpoch`、捕捉開始/完了、全起動口排他参加＋`op.lock` 連続保持＋前後停止/不変証明、依存サービス、包含と除外（理由・秘密再供給分類・供給方式・マスク対象キー付き）、各ファイル長・非機密 SHA-256、DB 別スキーマ記述子、書込再開状態、`localSyncCopyStatus` を固定し、元環境を復元先へ自動再分類しない。ロック解放時刻・遠隔読戻し結果・`VerifyOnly`/起動復元結果・`manifestEpoch` は `captureId`・`manifestSha256`・種別・対象・実行IDを結んだ後続証跡へ分離記録する。`generationId`（配備構成）と `captureId`（個々の取得時点）を分離し、同一構成でも過去復元証拠を上書きしない。
2. **隔離と復元**: 書込前に入力完全性・根拠・対象一致・空き容量・セット範囲・所有証明を評価し、現行の組を `quarantine/` に温存、未知余剰物は停止、隔離作業領域で検証。旧復旧点へ戻す判断前に喪失範囲・未決済台帳・現物対応を突合し、独立確認後にのみ入口を開ける。
3. **見かけの成功を拒否（5 種証拠分離）**: プロセス生存・単一 HTTP コード・Paper 起動ログ・DB `integrity_check`・構文確認・OS コピー成功はいずれも部分証拠とし、`VerifyOnly`・復元起動・パック有効とクライアント配信/適用・残高/物品/未決済の実照合・独立パトロール判定を別々に示す。`VerifyOnly` は実復元成功証拠とせず、最終健全世代の削除には同一対象・後継世代の実復元＋実読戻しの独立判定証拠を要求する（不在・種類不一致では削除せず、監査時削除禁止）。業務復元証跡は対象資産別（操作ID・本人・現物・数量・未決）を同じ `captureId` と復元 `runId` に照合する。
4. **技術参照（一次仕様参照・本環境での稼働証明ではない）**: [.NET File.Replace](https://learn.microsoft.com/dotnet/api/system.io.file.replace)（既存ファイル原子的入替の一次仕様）、[SQLite WAL](https://www.sqlite.org/wal.html)（WAL モードと付随ファイル）、[SQLite VACUUM](https://www.sqlite.org/lang_vacuum.html)（単一 DB スナップショットと中断出力）、[SQLite wal_checkpoint_v2](https://www.sqlite.org/c3ref/wal_checkpoint_v2.html)（ロック・busy・負値返値）、[Cloudflare Tunnel ingress configuration](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/do-more-with-tunnels/local-management/configuration-file/)（先一致ルールと末尾 fallback）。


### Rev5-R1 独立監査で同期した非作用条件（実装・試験は未承認）

1. **復元の入口・引継ぎ**：停止観測とOS上の非参加書込排除は別証拠。開始から解放までの同一対象、実効プロファイル、書込／起動主体と子孫、許可根、継続所有・失効拒否、非合成源が読めないことをG1の必須証拠とする。証拠なしでは復元・世代変更を無変更拒否、取得も完全コールド扱い不可。起動の子への引継ぎは開始意図と実際の引受主体・稼働登録を束縛し、PIDやトークン単独は権原でない。Watchdog にも同じ入口条件を適用する。
2. **初回とWave 1の依存**：FRESH_INITは全資産・外部保全記録の非存在を正負目録で確認した場合に限る。認定・停止・予約・確定はWave 1の共通契約で合成ローカル側だけ成立させ、Wave 2で更新するControllerへ実行時依存しない。外部Controllerは独立した権原の証明・別承認が揃うまでOFF。既設への初回コピー流用なし。
3. **予約と再建**：対象・run・世代値を束縛する独立の予約証跡をHWM本体と別の永続境界に追記し、読戻し確定より先に使用しない。HWM本体と副証跡間の中断で予約有無を確定できなければ新規予約・復元・起動なし。同一runの証跡で正規に回復できたときだけ確定済みと予約済みの最大値を回収し、その次を使う。単純再作成や未確認値の推測は禁止。
4. **後続証跡**：保存キーは captureId／証跡種別／runId の複合キー、対象・取得manifest SHA・実行主体を束縛し作成後は不変。種別間・別capture・別実行の実績は混同しない。HWM再建は同じ格納階層を適用し、回復可否や削除の承認に別runの証跡を転用しない。
5. **実効構成と秘密**：管理対象別に実際に採用される非秘密の起動引数、実効の優先順、CWD由来の解決済み資産・設定、環境上書き、リスナー/保存先の有効値を世代識別に含める。入力のパーサと実行時の意味が一致しない形式や重複キー・曖昧なエスケープ・候補の不一致は無変更停止。秘密値は世代入力・証跡に出さず、別のRead-Only照合で適否のみ記録。秘密は正規11系統で、SEC_MAP_GWは既存Map系統の集約表示に限り独立コピー、供給、件数には算入しない。
6. **配布隔離**：稼働中共有出力は入力とせず、固定済み読取専用スナップショットのみ。同一の許可根・隔離規則をダウンロード、全子工程の作業先・キャッシュ、一時ファイル、同梱処理にも適用。共有先は観測対象から除外するのではなく書込み不可。前後ハッシュだけは隔離成立の証拠にしない。
7. **承認の範囲**：文書監査と実行、Wave 1着工、公開、本番は別。外部音声は独立した経路閉鎖証拠と別承認までOFFを維持する。ここでは訓練・復元・公開の実績を認定しない。
### R2：本体手順に反映した受入の負対照
- 料理ジャーナルはDB未完了ゼロだけで不在を合格させず、独立証拠欠落時は一式復元拒否。
- 予約証跡だけが先に確定した中断を含め、値を再利用しない。同じcaptureIdの2回の復元は別のrunで不変記録を保持する。
- 古いCOMMITTEDが残る、親の起動が中断する、子が引受未確認、連続監視が途切れる場合は正常再開と扱わない。
- 稼働中の共有出力・共有キャッシュ・公開先に書き込まない。合成境界・配布隔離・外部音声OFFのそれぞれの成立証拠は別。
### R3：本文と受入条件の同期範囲
前回の統合宣言・実効確認の記載は提出側の履歴。独立監査は設計文書だけを扱い、実測に進んでいない。配布・監視・復元の各境界で証拠欠落は正常とせず、運用権限・外部音声の公開許可・本番変更を付与しない。
### R4：再読で見つかった残りの同期
空の料理ジャーナル、世代予約の二重読戻し、Wave1/2の確定主体、実効起動値の非秘密限定、旧音声パスの範囲を本文・要約・受入で同期した。設計上の制約であり、実機での成立・着工・公開許可を示さない。
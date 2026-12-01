# 02 Wave 別修正実行計画（Build モード着手用プレイブック・全 156 件）

- 作成日: 2026-11-30（Sweep 1〜16 フルスキャン完結版）
- 前提: 全 156 件（`01-bug-register.md` の `BUG-001`〜`BUG-156`）を**リスク高・即悪用/即クラッシュ可のものから 4 Wave に完全分割**（Wave 1: 34 件 / Wave 2: 52 件 / Wave 3: 26 件 / Wave 4: 44 件、計 156 件・重複/漏れゼロ）し、各 Wave 内で**Gradle モジュールが重複しない並列レーン**に整理した。
- Build モード切替後の最初の作業: 本計画と台帳をリポジトリ正本 `docs/audits/2026-11-30-FULL-BUG-AUDIT.md` および `docs/batches/B-132-BUG-FIX-WAVES.md` に転記してから Wave 1 のコード改修を開始する。

---

## Wave 1 — 即座の複製・無限増殖・1 撃フリーズ/OOM/クラッシュ・再ステージ起動不能（最優先・34 件 / うち P0 12 件）

プレイヤーが通常プレイ操作だけで即座に悪用・サーバークラッシュを引き起こせる P0 11 件＋再ステージで `FuguCore` を即 disable させる運用 P0 1 件＋最優先 P1/P2 22 件を一気に止血する。

| 並列レーン | 担当モジュール（重複ゼロ） | 対象 BUG ID（計 34 件） | 必須単体テスト / 検証 |
|---|---|---|---|
| **W1-A** | `fugu-player-ux` | `BUG-001` (P0) *(1件)* | DeathKeep 決済中クリック/全選択/解除拒否＋不変インデックス算出テスト |
| **W1-B** | `fugu-gacha` | `BUG-002` (P0) *(1件)* | Blackjack 同時 2 連打で 2 回目拒否・UUID idem・精算失敗時無配当テスト |
| **W1-C** | `fugu-raid` | `BUG-003` (P0) *(1件)* | guarded 参加者の外部 TP キャンセル＋レイド外 `raid_loot` drop/pickup 拒否テスト |
| **W1-D** | `fugu-bags` | `BUG-004` (P0), `BUG-019`, `BUG-020`, `BUG-074` *(4件)* | キャンセル済み拾得無視・数字キー/F 格納拒否・オフハンド額縁拒否・村人非拒否テスト |
| **W1-E** | `fugu-core-paper`, `fugu-core-plugin` | `BUG-005` (P0), `BUG-132` (P0), `BUG-133` (P0) *(3件)* | `QUARANTINED` 時 `startClaim` 拒否・メインワールド `players/data` 固定解決・初回/同一 ms 連打保存の耐性・失敗時永続化/pending 化テスト |
| **W1-F** | `fugu-sign-shop` | `BUG-015` *(1件)* | ダブルチェスト未登録側破壊/開封拒否＋`InventoryMoveItemEvent` 遮断テスト |
| **W1-G** | `fugu-enchant-bridge` | `BUG-027`, `BUG-028`, `BUG-029`, `BUG-030`, `BUG-031`, `BUG-077`, `BUG-078`, `BUG-079`, `BUG-080`, `BUG-100` (P0), `BUG-101` (P0), `BUG-102` (P0), `BUG-103` (P0), `BUG-104`, `BUG-105`, `BUG-106`, `BUG-107`, `BUG-108` *(18件)* | Sweeping 半径物理上限・Fortune/Looting ロール/エンティティ上限＆スタック集約・Thorns 再入ガード＆0 ダメ非反射・耐久再スケール 1 回限定・Infinity コンテナ除外＆バケツ修正・`EnchantHands` 飽和・SilkTouch `MONITOR` 化・爆発/Enderman/鉄床/卵非二重化・Binding 修正テスト |
| **W1-H** | `fugu-jukebox`, `fugu-trade`, `fugu-auction`, `fugu-villager-bridge` | `BUG-068`, `BUG-069`, `BUG-070`, `BUG-043` *(4件)* | キャンセル死亡で JB 非剥奪・Trade/Auction で `fugu_jb_instance` 拒否・Villager 同 Material 集計テスト |
| **W1-I** | `distribution/scripts` *(PS1 のみ)* | `BUG-144` (P0) *(1件)* | `stage-prod-26.2.ps1` / `controller-set-desired.ps1` が既存 `controlEpoch` を引継ぎ単調増加させ、再ステージ後に `FuguCore` が正常 `ACTIVE` 起動する検証 |

- **Wave 1 完了ゲート**:
  1. 対象全モジュールの `./gradlew ... test` 全通過（ログを `docs/audits/b132-w1-gradle-test.log` へ保存）。
  2. Kimi K3.1 Pro 独立パトロール（単一セッション・Wave 1 差分全量）で P0/P1 = 0。
  3. 検証環境 `C:\Users\12100f\Desktop\26.2` へ jar 反映（`BUG-144` 修正後の stage 動作確認含む）し、既存 `live-test.ps1`（`jukebox-music`・`raid`・`sign-shop`・`trade`・`auction`・`bags`・`gacha` 系）2 連続 PASS。

---

## Wave 2 — クラッシュ耐性・Write-Ahead 永続化・Core/決済/Hold/Market/Gacha 整合性（52 件 / うち残 P0 全 5 件）

残る P0 5 件（クラッシュ/部分失敗での複製・全ロスト）と Core・経済・Market・ガチャ・スロット・村人・Jobs・ミニオンの永続化/決済レースを根治する。

| 並列レーン | 担当モジュール（重複ゼロ） | 対象 BUG ID（計 52 件） | 重点設計 |
|---|---|---|---|
| **W2-A** | `fugu-core-paper`, `fugu-core-plugin` | `BUG-011`, `BUG-012`, `BUG-071`, `BUG-109`, `BUG-110`, `BUG-111`, `BUG-134`, `BUG-135`, `BUG-136`, `BUG-137`, `BUG-138`, `BUG-139`, `BUG-140`, `BUG-141` *(14件)* | `Math.addExact` overflow 拒否・SQLite engine 正常 drain 停止・`ControlPlane` COMMIT 後 snapshot 公開・`AdmissionGate` 同一 snapshot 判定・`PriceOracleCore` cache 無効化統一＆Jackson JSON 化・`FuguVaultEconomy` 非ブロッキングキャッシュ解決＆null 安全化・`/fugu claim` ジャーナル照合＆ロールバック永続化・`MigrationRunner` SQLite statement reader 化・`LoginReward` `ALREADY` 時マイルストーン回復・`DailyChallenge` `long` 化・`OnlineBonus` 単価検証 |
| **W2-B** | `fugu-player-ux` | `BUG-007` (P0), `BUG-008` (P0), `BUG-049`, `BUG-050` *(4件)* | DeathEscrow 同期 atomic 永続化（撤去前保存・`PAID/SETTLING` 状態機械・`PAYING` 保護・world 未解決時退避） |
| **W2-C** | `fugu-trade`, `fugu-auction` | `BUG-006` (P0), `BUG-014`, `BUG-017`, `BUG-072` *(4件)* | Trade capture 毎永続再開・交付前トークン化・回復ループ `continue` 修正・Auction 同一最高入札者差額/復元 hold |
| **W2-D** | `fugu-raid` | `BUG-009` (P0), `BUG-010` (P0), `BUG-067` *(3件)* | `outcomeUnknown` 安全保留徹底・抽出 WAL 失敗時メール成功分元スロット減算・再抽出 attempt key 分離 |
| **W2-E** | `fugu-server-shop`, `fugu-sign-shop` | `BUG-016`, `BUG-018`, `BUG-073` *(3件)* | ServerShop オフライン返品箱＋leftover 完全保存・SignShop 総額 escrow 内税分割＋価格上限/overflow 耐性 |
| **W2-F** | `fugu-gacha` | `BUG-021`, `BUG-022`, `BUG-023`, `BUG-024`, `BUG-025`, `BUG-026`, `BUG-075`, `BUG-076`, `BUG-116`, `BUG-117`, `BUG-118` *(11件)* | pull/reroll per-player lock・capture 失敗 release・Slot 配当 transfer 再試行・BJ/CF hold 永続回復・atomic YAML 保存（fail-closed）・スロット着席実機検証/1人1台原子切替/ピストン＆燃焼保護/死亡降車TP時 vacate |
| **W2-G** | `fugu-villager-bridge`, `fugu-jobs-bridge`, `fugu-minion-bridge` | `BUG-041`, `BUG-042`, `BUG-044`, `BUG-045`, `BUG-046`, `BUG-047`, `BUG-048`, `BUG-090`, `BUG-091` *(9件)* | 村人在庫直列化・Delivery 例外返却・clone 返却＆オフライン返却箱・Jobs pending/credited/税永続再試行・Minion 削除前 WAL＆1 チェスト 1 所有者 |
| **W2-H** | `fugu-market` | `BUG-112`, `BUG-113`, `BUG-114`, `BUG-115` *(4件)* | `FxHttp` 応答バイト上限打切り・`MarketMath.unitsForCost` overflow を `AMOUNT` 拒否へ変換・`MarketBook` 減算比較＆`Math.addExact`・`MarketSettings` `*100` 上限チェック＋既定フォールバック |

- **Wave 2 完了ゲート**: 全モジュール単体テスト（クラッシュ/部分失敗モック含む）PASS＋Kimi パトロール P0/P1 = 0＋検証サーバー `live-test.ps1` 2 連続 PASS。

---

## Wave 3 — 戦闘・RPG ハント・Mob・RTP/Mirror UX・Raid ワールド/ビルド堅牢化（26 件）

プレイ体験・バランス・メモリリーク・ハント不正報酬・Raid ビルド/コマンド DoS を解消する。

| 並列レーン | 担当モジュール（重複ゼロ） | 対象 BUG ID（計 26 件） | 重点設計 |
|---|---|---|---|
| **W3-A** | `fugu-combat` | `BUG-032`, `BUG-033`, `BUG-034`, `BUG-035`, `BUG-081`, `BUG-082`, `BUG-084`, `BUG-085` *(8件)* | オフライン報酬永続箱・`UNLOAD` 台帳維持・実ダメージ成立時のみ Soul 加算・Rain 1 回/周期・飛翔体武器識別・Map 掃除・`long` 飽和加算 |
| **W3-B** | `fugu-mob-bridge` | `BUG-083`, `BUG-086` *(2件)* | Rainbow mob の ChunkLoad/onEnable 再 attach・pack 冷却 Map の期限切れ掃除 |
| **W3-C** | `fugu-rpg` | `BUG-036`, `BUG-037`, `BUG-038`, `BUG-039`, `BUG-040`, `BUG-087`, `BUG-088`, `BUG-089` *(8件)* | Hunt 報酬永続 outbox・チャンク保持＋未撃破 null 非報酬・起動時孤立ボス掃除・非参加者アリーナ破壊遮断・Vein 次 tick 分割＋耐久 0 中断・TP 離脱処理・剣リーチ再適用イベント追加・CatchUp 定期 atomic 保存 |
| **W3-D** | `fugu-player-ux` | `BUG-051`, `BUG-052`, `BUG-053` *(3件・＋`BUG-003` Mirror/RTP 側二重防御)* | TP 直前戦闘/生存/Raid 再検証・オフライン/キャンセル時返金＋CD 解除・危険ブロック (`FIRE`/`CAMPFIRE`/`CACTUS`/`WITHER_ROSE`) 拒否 |
| **W3-E** | `fugu-raid` | `BUG-119`, `BUG-120`, `BUG-121`, `BUG-122`, `BUG-123` *(5件)* | `/raid test <seed>` admin 権限限定（または supersede 禁止）・`PLACING` 中の爆発/ピストン遮断＆着火 TNT 事前掃除・`/raid leave` TP 成功後のみ帰還先消費・`preflightBlockData` 3ms 予算分割・エレベーター着地危険ブロック (`FIRE`/`LAVA`/`WATER`) 拒否 |

- **Wave 3 完了ゲート**: 全モジュール単体テスト PASS＋Kimi パトロール P0/P1 = 0＋検証サーバーで `hunt`/`combat`/`rtp`/`raid` ライブテスト 2 連続 PASS。

---

## Wave 4 — 運用・MediaGateway/Companion DoS 防御・認証ゲート・AI Proposal・Controller・Deploy Scripts（44 件）

メインスレッド停止・Slowloris/GIF Bomb/OOM DoS・トークンリプレイ・認証バイパス・DB 破損・デプロイ/テスト/インストーラ事故リスクを解消する。

| 並列レーン | 担当モジュール（重複ゼロ） | 対象 BUG ID（計 44 件） | 重点設計 |
|---|---|---|---|
| **W4-A** | `fugu-soundboard`, `fugu-media-bridge` | `BUG-054`, `BUG-055`, `BUG-056`, `BUG-092`, `BUG-093` *(5件)* | ストリーム上限打切り DL・一時 Ogg 変換＋atomic 置換・ZIP 生成非同期化・importer 排他共有化・`/media info` null ガード |
| **W4-B** | `fugu-discord-hub`, `fugu-companion-bridge`, `fugu-core-plugin` | `BUG-013`, `BUG-057`, `BUG-058`, `BUG-059` *(4件)* | `link-required` 起動時 fail-closed 登録＋attach 時全員再評価・`/matome` レート制限先頭移動＋非同期読込・`companion-required` 無言 false 化撤去・handshake nonce 一致検証 |
| **W4-C** | `fugu-proposal-bridge`, `fugu-economy-proposal-worker`, `fugu-core-paper` | `BUG-060`, `BUG-061`, `BUG-062`, `BUG-094`, `BUG-095`, `BUG-098`, `BUG-099` *(7件)* | Worker 空/既定秘密拒否＋read deadline＋body 後 permit 取得＋診断 atomic 書込・bootstrap 価格 finite/上下限検査・Core `(deployment_id, proposal_id)` 一意消費・dirty/APPLY_FAILED 状態遷移修正 |
| **W4-D** | `fugu-controller`, `fugu-preflight`, `fugu-identity-registry`, `fugu-audit-sink` | `BUG-063`, `BUG-064`, `BUG-065`, `BUG-066`, `BUG-096`, `BUG-097`, `BUG-142`, `BUG-143` *(8件)* | `markTransition(expectedEpoch)`・JDBC Connection 排他＋操作毎 Connection/`BEGIN IMMEDIATE`・seed 単一 TX 化・`resolvedShaById` を `COMPUTE_AT_PREFLIGHT` 限定・厳密 hex64＆整数 `schema_version==1`・`DesiredStateSnapshot` atomic write＆`controlEpoch` 厳密整数検証 |
| **W4-E** | `fugu-media-gateway`, `fugu-companion-client`, `fugu-companion-fabric` | `BUG-124`, `BUG-125`, `BUG-126`, `BUG-127`, `BUG-128`, `BUG-129`, `BUG-130`, `BUG-131` *(8件)* | 全 `/v1` ハンドラへ絶対 request deadline watchdog・`consumedJti` 永続化＆期限切れのみ掃除(`.clear()` 廃止・満杯 fail-closed)・`GifPreview` フレーム毎 `ImageDescriptor` 検証＆累積ピクセル/時間上限・`MediaUploadClient` `readNBytes(limit+1)`＆`Files.size` 事前確認＆`disconnect()`・`MediaPreviewClient` 総合期限＋応答受信後リトライ禁止 |
| **W4-F** | `distribution/scripts` *(PS1 のみ)* | `BUG-145`, `BUG-146`, `BUG-147`, `BUG-148`, `BUG-149`, `BUG-150`, `BUG-151`, `BUG-152`, `BUG-153`, `BUG-154`, `BUG-155`, `BUG-156` *(12件)* | `artifacts.lock.json` 欠損/不正 sha256 fail-closed・サブスクリプト `$LASTEXITCODE` 徹底・YAML UTF-8 BOMなし入出力統一・worktree 固有ビルド出力/照合・`live-test.ps1` UTF-8 バイト本番ガード＆絶対パス/起動元照合・`ops.json` 存在有無追跡・`tailscale` stderr/終了コード fail-closed・`build-client-installer` `$Root` 固定＆`payload/mods` 清掃＆一時DL＋atomic move・Gateway/Worker canonical `deploymentId` 伝播・`live-test` 新規 `server.properties` 補完＆`rcon.port` 整合 |

- **Wave 4 完了ゲート**: 全モジュール単体テスト PASS＋`security-smoke.ps1` / `s9-3-ttl-smoke.ps1` PASS＋Kimi パトロール P0/P1 = 0＋検証サーバー `live-test.ps1` 2 連続 PASS。

---

## Build モード切替後の着手依頼文（そのまま送るだけで開始可能）

> Build モードへ切り替えました。`C:\Users\12100f\.opencode\plan\fugu-bug-audit-2026-11-30\` の全 156 件台帳と計画を `docs/audits/2026-11-30-FULL-BUG-AUDIT.md`・`docs/batches/B-132-BUG-FIX-WAVES.md` に正本転記したうえで、まず **Wave 1（34 件 / P0 12 件：`BUG-001`〜`005`, `015`, `019`〜`020`, `027`〜`031`, `043`, `068`〜`070`, `074`, `077`〜`080`, `100`〜`108`, `132`〜`133`, `144`）** から修正実装 → 単体テスト → Kimi パトロール → 検証環境ライブ検証 2 連続 PASS まで進めてください。

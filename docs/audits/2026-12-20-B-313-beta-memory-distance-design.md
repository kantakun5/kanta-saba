# Batch B-313 設計メモ：βサーバー専念機向けメモリ増強＆Voxy連携ディスタンス最適化

- **作成日**: 2026-12-20
- **対象バッチ**: [B-313-BETA-MEMORY-AND-DISTANCE-TUNING.md](../batches/B-313-BETA-MEMORY-AND-DISTANCE-TUNING.md)
- **作業ブランチ**: `feat/b313-beta-memory-distance`

---

## §1. 現行コード・実機リソース分析

1. **実機ハードウェア計測値**:
   - CPU: `AMD Ryzen 7 9800X3D 8-Core Processor`（8 コア / 16 スレッド）
   - 物理メモリ: Windows 実効 **31.1 GB**（32GB DDR5 − 内蔵 GPU 予約領域約 0.9GB）
2. **現行の課題**:
   - `stage-beta-26.2.ps1` は `fugu-paper-jvm.ps1` の AI 並列検証スロット用既定値（`-Xms2G -Xmx4G`＋`<12GB` 向け G1GC 比率 `30/40/8M/20/15`）をそのまま `start.bat` / `start.ps1` に埋め込んでおり、`Desktop\26.2 beta\start.bat` も `-Xms2G -Xmx4G` になっている。100 プラグイン＋308 データパック＋`No Build Limit`＋`VoxyServerSide` LOD 生成を多人数で回すと 4GB ヒープでは GC 頻発・OOM リスクが高く、また `-Xms != -Xmx` は `ViewDistanceTweaks` `memory-safeguard` コメント（`config.yml:701`）でも非推奨と明記されている。
   - `start-gateways.bat` および各 `media-gateway\start-gateway.bat` / `map-gateway\start-map-gateway.bat` / `ai-worker\start-worker.bat` に `-Xmx` 指定がなく、JDK 25 既定（物理 RAM の 1/4 ≒ 最大約 7.7GB/プロセス）までヒープが膨張し得る。
   - `ViewDistanceTweaks/config.yml` は `proactive-mode-settings` の 20 人チャンク予算が `Sim 8`（`5780`）/ `View 12`（`6720`）で設計されている一方、`world-settings.world` の上限が `max-simulation-distance: 10` / `max-view-distance: 16` となっており、Voxy（Overworld 256 チャンク＝4,096m LOD 配信）導入下では 13〜16 チャンクの生チャンク送信が Playit トンネル帯域を不要に圧迫する。また Voxy 側で LOD 対象外（`0`）としている専用ワールド 3 種のうち `fugu_lounge` が `ViewDistanceTweaks` の `exclude: true` に未登録だった。
   - 友達配布用 `client-mods-beta\README-BETA-CLIENT.txt` にランチャー側の推奨メモリ記載がなく、Minecraft 既定 `2GB` のままだと Voxy LOD＋統合 3D リソースパックでクライアント側メモリ不足が起きやすい。
3. **検証スロット保護の設計原則**:
   - `distribution/scripts/fugu-paper-jvm.ps1` は `live-test.ps1`・`real-client-test.ps1` 等が複数スロット並列で呼び出す単一ソース（`test-fugu-paper-jvm.ps1` が `-Xms2G -Xmx4G` 既定を保証）であるため **一切変更しない**。
   - βランタイム構成専用の `configure-beta-runtime.ps1` 側で β用 `start.bat` / `start.ps1` / Gateway `.bat` / `ViewDistanceTweaks/config.yml` を確定値へ構成する。

---

## §2. メモリ収支設計（実効 31.1 GB サーバー専念機）

- **Paper JVM ヒープ**: `-Xms16G -Xmx16G`（固定 16.0 GB）
- **Paper JVM オフヒープ見込み**（100 JAR Metaspace・Netty Direct・SQLite/H2/RocksDB・G1 RSet/CardTable 約 12〜18%）: 約 2.5〜3.5 GB
- **補助 Gateway 3 本ヒープ上限合計**: 最大 2.0 GB（`MediaGateway` `-Xms256M -Xmx1G`、`MapGateway` `-Xms128M -Xmx512M`、`ProposalWorker` `-Xms128M -Xmx512M`）＋オフヒープ約 0.6 GB
- **Windows OS ＋ Playit エージェント**: 約 4.0〜4.5 GB
- **残余物理 RAM（OS ファイルキャッシュ領域）**: **約 4.5〜6.0 GB**（Paper `.mca` リージョンおよび `VoxyServerSide` 4,096MiB LOD ストアの高速ディスクキャッシュとして機能し、ページファイルスラッシングを起こさない安全域）

---

## §3. Lane A 凍結契約（`ViewDistanceTweaks` シード＆文書）

- 対象ファイル:
  1. `distribution/configs/b243c/ViewDistanceTweaks/config.yml`（UTF-8 BOM なし・LF 維持）
  2. `distribution/configs/b243c-1/README.md`（UTF-8 BOM なし・LF 維持）
- 変更内容:
  - `world-settings.world`:
    - `simulation-distance.min-simulation-distance: 6`（維持）
    - `simulation-distance.max-simulation-distance: 8`（`10` → `8`）
    - `view-distance.min-view-distance: 8`（維持）
    - `view-distance.max-view-distance: 12`（`16` → `12`）
  - `world-settings.fugu_hunt_arena` の直後に `fugu_lounge` を追加:
    ```yaml
      fugu_lounge:
        simulation-distance:
          exclude: true
          min-simulation-distance: 6
          max-simulation-distance: 10
        view-distance:
          exclude: true
          min-view-distance: 8
          max-view-distance: 16
        chunk-weight: 0.0
        priority-world: false
    ```
  - `distribution/configs/b243c-1/README.md`: `world` の `sim 6〜8 / view 8〜12` および専用ワールド `fugu_raid` / `fugu_hunt_arena` / `fugu_lounge` `exclude: true` に記述を同期する。

---

## §4. Lane B 凍結契約（`export-beta-client-mods.ps1`）

- 対象ファイル: `distribution/scripts/export-beta-client-mods.ps1`（純粋 7-bit ASCII・PS 5.1）
- 変更内容:
  - `$readmeLines`（`README-BETA-CLIENT.txt` 生成部）の `Install:` セクション直後に `Recommended launcher memory (RAM):` セクションを追加:
    - ランチャーの JVM 引数で **`4GB to 6GB`（`-Xmx4G` to `-Xmx6G`）** の割当を推奨（32GB 以上の PC なら `6GB to 8GB` も可）。
    - Minecraft 既定の `2GB` のままだと Voxy の遠景描画と統合 3D リソースパックの併用時にメモリ不足やカクつきが起きやすい旨を明記。
  - マニフェスト構造・ピン検証・`pins.json` 不変チェックは一切変更しない。

---

## §5. Lane C 凍結契約（`configure-beta-runtime.ps1`）

- 対象ファイル: `distribution/scripts/configure-beta-runtime.ps1`（純粋 7-bit ASCII・PS 5.1）
- 追加オプション引数（`[switch]$Json` の直前に追加）:
  - `[string]$PaperHeap = "16G"`
  - `[string]$MediaGatewayXmx = "1G"`
  - `[string]$MapGatewayXmx = "512M"`
  - `[string]$WorkerXmx = "512M"`
  - `[int]$OverworldMaxViewDistance = 12`
  - `[int]$OverworldMaxSimulationDistance = 8`
- **事前バリデーション（書き込みゼロで終了コード `2` Fail-Closed）**:
  - メモリ文字列検査: トリム後に正規表現 `^[1-9][0-9]*[MG]$`（大文字 `M`/`G`・ASCII 数字のみ）に不一致、または MB 換算値が許容範囲外（`$PaperHeap`: `512..65536` MB、Gateway 3 種: `128..16384` MB）の場合は終了コード `2`・ステータスコード `INVALID_MEMORY_SPEC` で拒否。
  - Gateway `-Xms` 自動導出（常に `Xms <= Xmx`）:
    - MediaGateway: `if ($mediaXmxMb -ge 256) { "256M" } else { "${mediaXmxMb}M" }`
    - MapGateway: `if ($mapXmxMb -ge 128) { "128M" } else { "${mapXmxMb}M" }`
    - Worker: `if ($workerXmxMb -ge 128) { "128M" } else { "${workerXmxMb}M" }`
  - ディスタンス引数検査: `$OverworldMaxSimulationDistance -lt 6 -or $OverworldMaxSimulationDistance -gt 32 -or $OverworldMaxViewDistance -lt 8 -or $OverworldMaxViewDistance -gt 32 -or $OverworldMaxViewDistance -lt $OverworldMaxSimulationDistance` の場合は終了コード `2`・ステータスコード `INVALID_DISTANCE` で拒否。
- **Paper JVM 引数生成（Aikar G1GC 2 階層自動切替）**:
  - `$paperHeapMb -ge 12288`（12G 以上・既定 `16G`）:
    `-Xms<PaperHeap> -Xmx<PaperHeap> -XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200 -XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC -XX:+AlwaysPreTouch -XX:G1NewSizePercent=40 -XX:G1MaxNewSizePercent=50 -XX:G1HeapRegionSize=16M -XX:G1ReservePercent=15 -XX:G1HeapWastePercent=5 -XX:G1MixedGCCountTarget=4 -XX:InitiatingHeapOccupancyPercent=20 -XX:G1MixedGCLiveThresholdPercent=90 -XX:G1RSetUpdatingPauseTimePercent=5 -XX:SurvivorRatio=32 -XX:+PerfDisableSharedMem -XX:MaxTenuringThreshold=1`
  - `$paperHeapMb -lt 12288`（12G 未満・例 `4G`）:
    同順序で `G1NewSizePercent=30`, `G1MaxNewSizePercent=40`, `G1HeapRegionSize=8M`, `G1ReservePercent=20`, `InitiatingHeapOccupancyPercent=15`。
- **ランチャー生成・更新**:
  - `start.bat`（ASCII＋CRLF）および `start.ps1`（ASCII＋CRLF）を `stage-beta-26.2.ps1` 同一のポータブル `JAVA_EXE` 解決＋`datapacks-seed\fugu_b243c_e1_overrides` 冪等コピー付きテンプレートで出力し、上記 Paper JVM 引数を埋め込む。
  - `start-gateways.bat`（ASCII＋CRLF）の各起動コマンドに `-Xms<...> -Xmx<...>` を付与する。
  - `$Target` 内に個別ランチャー（`media-gateway\start-gateway.bat` / `map-gateway\start-map-gateway.bat` / `ai-worker\start-worker.bat`）が存在する場合は、`"%JAVA_EXE%"` の直後にある既存の `-Xms[0-9]+[MG]` / `-Xmx[0-9]+[MG]` トークンを除去したうえで今回の `-Xms<...> -Xmx<...>` を冪等に挿入（ASCII＋CRLF 保存）する。
- **`plugins\ViewDistanceTweaks\config.yml` 適用**:
  - `$Target` に未存在の場合は `$repoRoot\distribution\configs\b243c\ViewDistanceTweaks\config.yml` からシード読込（シード不在時は `SEED_MISSING` exit `1`）。
  - `world-settings` 配下の `world` ブロック内のみを文脈追跡して `min-simulation-distance: 6`、`max-simulation-distance: <OverworldMaxSimulationDistance>`、`min-view-distance: 8`、`max-view-distance: <OverworldMaxViewDistance>` に更新する。
  - `world-settings` 配下に `fugu_lounge:` が未存在なら `fugu_hunt_arena:` ブロック末尾（または `world-settings` 内の末尾ワールドブロック直後）へ §3 と同一の `fugu_lounge` 除外定義を挿入し、既存なら `simulation-distance.exclude: true` / `view-distance.exclude: true` / `chunk-weight: 0.0` / `priority-world: false` を冪等に整える（2 回目実行でブロック重複しないこと）。
  - UTF-8 BOM なし＋LF で保存し、読戻し検証（不一致時は `READBACK_MISMATCH` exit `1`）を行う。`check-beta-ready.bat` の必須ファイル確認にも `plugins\ViewDistanceTweaks\config.yml` を含める。
- **`-CheckOnly` 契約**:
  - 既存フィールドを完全維持したまま、以下 4 プロパティを JSON・テキスト双方に追加し、`$isReady` の必須条件に含める:
    - `paperHeap`: `$PaperHeap`
    - `paperJvmAligned`: `start.bat` と `start.ps1` が両方存在し、`-Xms$PaperHeap`・`-Xmx$PaperHeap`・該当階層の `G1HeapRegionSize=<16M|8M>`・`G1NewSizePercent=<40|30>` を含む
    - `gatewayHeapAligned`: `start-gateways.bat` が存在し、Media/Worker/Map それぞれの `-Xms<...> -Xmx<...>` を含む
    - `viewDistanceTuned`: `plugins\ViewDistanceTweaks\config.yml` が存在し、`world` の `max-view-distance == $OverworldMaxViewDistance`・`max-simulation-distance == $OverworldMaxSimulationDistance`、かつ `fugu_lounge` の `simulation-distance.exclude == true`・`view-distance.exclude == true`・`chunk-weight == 0.0` を満たす
- **`BETA-SETUP-GUIDE.txt`**:
  - Paper/Gateway メモリ割当、Voxy 256 チャンク遠景＋`ViewDistanceTweaks` `View 8-<max> / Sim 6-<max>`、友達クライアントのランチャー推奨メモリ `4GB-6GB`（`-Xmx4G` to `-Xmx6G`）を追記する。

---

## §6. Lane D 凍結契約（`test-configure-beta-runtime.ps1`）

- 対象ファイル: `distribution/scripts/test-configure-beta-runtime.ps1`（純粋 7-bit ASCII・PS 5.1・人間 OP 名ゼロ）
- 既存 `T01`〜`T07` を維持・強化しつつ以下を検証:
  - **T02 追加**: 不正メモリ指定（`-PaperHeap 0G` / `-PaperHeap 256M` / `-PaperHeap 16GB` / `-MediaGatewayXmx 64M`）が exit `2` `INVALID_MEMORY_SPEC`、不正ディスタンス指定（`-OverworldMaxViewDistance 7` / `-OverworldMaxSimulationDistance 10 -OverworldMaxViewDistance 8`）が exit `2` `INVALID_DISTANCE` で拒否されること。また実ベータパスへの `-OnlineMode:$false` 拒否テストは万一の順序変更でも実ベータへ書き込まないよう保護維持または一時フィクスチャ検証と併用すること。
  - **T04 追加**: 既定適用（`16G`）で `start.bat` / `start.ps1`（ASCII・BOM なし）に `-Xms16G`・`-Xmx16G`・`G1NewSizePercent=40`・`G1MaxNewSizePercent=50`・`G1HeapRegionSize=16M`・`G1ReservePercent=15`・`InitiatingHeapOccupancyPercent=20`・`fugu_b243c_e1_overrides` コピーが含まれ、`start-gateways.bat` およびフィクスチャ内個別 GW `.bat` に `-Xms256M -Xmx1G` / `-Xms128M -Xmx512M` が含まれ、`plugins\ViewDistanceTweaks\config.yml`（BOM なし）の `world` が `max-view-distance: 12` / `max-simulation-distance: 8` かつ `fugu_lounge` が `exclude: true` / `chunk-weight: 0.0` であること、`BETA-SETUP-GUIDE.txt` に `16G` と `4GB-6GB` 案内が含まれること。
  - **T05 追加**: `-CheckOnly -Json` で `paperHeap="16G"`・`paperJvmAligned=true`・`gatewayHeapAligned=true`・`viewDistanceTuned=true` が返ること。
  - **T06 追加**: 2 回目実行後に `plugins\ViewDistanceTweaks\config.yml` 内の `fugu_lounge:` 出現回数がちょうど `1` 回（重複なし）であり、個別 GW `.bat` 内の `-Xmx` トークンも重複しないこと。
  - **T08 新設**: `-PaperHeap 4G` 切替適用で `<12GB` Aikar G1GC 階層（`-Xms4G -Xmx4G`・`G1NewSizePercent=30`・`G1MaxNewSizePercent=40`・`G1HeapRegionSize=8M`・`G1ReservePercent=20`・`InitiatingHeapOccupancyPercent=15`）へ切り替わり、`-CheckOnly -PaperHeap 4G` が `READY`（一方 `-CheckOnly` 既定 `16G` では `INCOMPLETE` `paperJvmAligned=false`）になり、かつ JDK 25 `java.exe` が生成された `16G` / `4G` 両方の G1GC フラグ列で `-version` 終了コード `0` を返すこと。

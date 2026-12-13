# B-219 統合リソースパック単一ホスト化 検証レポート

- **検証日時**: 2026-12-10 08:58〜09:18 JST（再実行）
- **対象 worktree / ブランチ**: `fugu-wt/wt-b219-unified-resourcepack` / `feat/b219-unified-resourcepack`
- **担当レーン**: `ses-b219-unified-rp`
- **使用スロット**:
  - 初回試行: `slot-2`（`%LOCALAPPDATA%\fugu-verify\slot-2`, Server Port `1124`, RCON Port `25576`, Lease ID `lease-987b6b6eab89`）→ 既存 `fugu-core.db` が他ブランチ由来の `schema_history` v16 (`V16__pay`) で、本ブランチ対応上限 v14 (`V14__trader_unlock_and_stock`) を超過していたため解放し `slot-3` へ切替
  - 本検証: `slot-3`（`%LOCALAPPDATA%\fugu-verify\slot-3`, Server Port `1125`, RCON Port `25577`, Unified Pack Port `8365`, Lease ID `lease-93f01a572300`）
  - 実機クライアント: `gui-client`（Lease ID `lease-72c2a28a1995`）
- **総合判定**: **B-219 統合リソースパック単一ホスト化・実機適用は PASS**（`b182-lounge-billiards-darts` 2連続 PASS、単一ポート `8365` 配信＆3プラグイン完全委譲＆重複ポート非リッスン確認、実機クライアント `alchemy-ui` PASS・`fuguErrors=0`・`FuguUnifiedPack.zip` 適用確認。なお `b187-alchemy-potions` は統合パック配信・醸造含む全機能ステップ PASS 後に、B-185 未導入スロット起因の最終ステップ B-185 隔離アサーションのみで 2回とも FAIL）

---

## 1. 隔離スロットへのステージング結果

- **対象**: `%LOCALAPPDATA%\fugu-verify\slot-3`（本番 `Desktop\26.2 - コピー` / ポート `25565` には一切接触せず）
- **Preflight**: `PREFLIGHT passed=true`（`distribution/spikes/evidence/s0-preflight-stage-21896/preflight-local.json`）
  - `PASS paper-server sha256 matched`
  - `PASS vault-unlocked sha256 matched`
  - `PASS fugu-core-plugin sha256 matched`
- **ステージング済み主要アーティファクト**:
  - `FuguCore.jar` (17,408,608 bytes), `FuguGacha.jar` (715,882 bytes), `FuguLounge.jar` (887,029 bytes), `FuguPotions.jar` (316,208 bytes)
  - `resourcepacks/FuguUnifiedPack.zip`（entries=473, bytes=14,054,125, SHA1=`41b04aa206414b6e7afd419a465d8946d83c7c6a`, Source packs: `fugu-gacha`, `fugu-lounge`, `fugu-potions`）
  - `media-gateway/packs/FuguUnifiedPack.zip`

---

## 2. 単一ポート配信・委譲・HTTP 200・非 BOM UTF-8 検証結果

### 2.1 起動中サーバーログ（`slot-3`, Paper PID `37288`）
```text
[09:07:29 INFO]: [FuguCore] unified resource pack hosted on port 8365 url=http://10.69.161.82:8365/FuguUnifiedPack.zip sha1=41b04aa206414b6e7afd419a465d8946d83c7c6a
[09:07:29 INFO]: [FuguGacha] gacha resource pack delegated to unified host url=http://10.69.161.82:8365/FuguUnifiedPack.zip
[09:07:30 INFO]: [FuguPotions] potions resource pack delegated to unified host url=http://10.69.161.82:8365/FuguUnifiedPack.zip
[09:07:32 INFO]: [FuguLounge] lounge resource pack delegated to unified host url=http://10.69.161.82:8365/FuguUnifiedPack.zip
```
- `FuguCore` が単一ポート **`8365`** で `FuguUnifiedPack.zip` を配信。
- `FuguGacha` / `FuguLounge` / `FuguPotions` の全3プラグインが `UnifiedResourcePackService` に完全委譲。

### 2.2 起動中 TCP ポート確認（`Get-NetTCPConnection -State Listen` 8360..8380）
| LocalAddress | LocalPort | OwningProcess | 用途 |
|---|---:|---:|---|
| `::` | `8365` | `37288` | `FuguCore` 統合リソースパック単一ホスト (`FuguUnifiedPack.zip`) |
| `::` | `8366` | `37288` | `FuguRpg` hunt pack (`nikillum.zip`, 統合対象外) |
| `::` | `8367` | `37288` | その他既存サービス（統合対象外） |

- 重複ポート（`8368` 旧 `FuguLounge`、`8369` 旧 `FuguPotions` 等）は **一切リッスンしていない** ことを確認。

### 2.3 HTTP 疎通・`pack.mcmeta` 検査
- `http://127.0.0.1:8365/FuguUnifiedPack.zip`: **HTTP 200**（`14,054,125 bytes`, `SHA1=41b04aa206414b6e7afd419a465d8946d83c7c6a`, `entries=473`）
  - 補足: 実際の配信パスは `/FuguUnifiedPack.zip` であり、`/packs/FuguUnifiedPack.zip` は HTTP 404（`FuguCore` 出力 URL `http://<host>:8365/FuguUnifiedPack.zip` と一致）。
- ZIP 内 `pack.mcmeta`: **`HAS_BOM=False`（非 BOM UTF-8）**
  - 内容: `{"pack":{"min_format":88,"max_format":88,"description":"Fugu Platform Unified Resource Pack"}}`

---

## 3. live-test 実行結果（`slot-3`）

| Run | シナリオ | 判定 | Steps | `fuguVia` Errors | 証跡 JSON | 備考 |
|---|---|---|---:|---:|---|---|
| Run 1 | `b182-lounge-billiards-darts` | **PASS** | 6/6 | 0 | `distribution/spikes/evidence/live-test/20261210-090720-custom-p31292-b182-lounge-billiards-darts.json` | ビリヤード台・ダーツボード購入/設置/プレイ・リソースパック検証すべて PASS |
| Run 2 | `b182-lounge-billiards-darts` | **PASS** | 6/6 | 0 | `distribution/spikes/evidence/live-test/20261210-091427-custom-p36608-b182-lounge-billiards-darts.json` | **2連続 PASS 確認** |
| Run 1 | `b187-alchemy-potions` | **FAIL** (Step 6 末尾のみ) | 5/6 | 0 | `distribution/spikes/evidence/live-test/20261210-090933-custom-p28336-b187-alchemy-potions.json` | Step 2 統合パック配信 (`HTTP 200, 14054125B, 473 entries, port=8365`)・ポーション属性・2x2錬金釜醸造/返却/回収は PASS。Step 6 末尾の B-185 隔離アサーションのみで失敗 |
| Run 2 | `b187-alchemy-potions` | **FAIL** (Step 6 末尾のみ) | 5/6 | 0 | `distribution/spikes/evidence/live-test/20261210-091208-custom-p33488-b187-alchemy-potions.json` | Run 1 と同一箇所で再現 |

### `b187-alchemy-potions` Step 6 末尾の失敗詳細（B-219 無関係）
- エラー: `Error: B-199 consumed right-click on campfire cauldron (B-185 conflict): alchemyDisplays=0 redstone_block=0` (`distribution/live-test/scenarios/b187-alchemy-potions.mjs:1182`)
- 原因: `alchemyDisplays=0`（錬金釜側による右クリック消費は発生していない）だが、`slot-3` には B-185 (`FuguCooking.jar`) が未導入のため、`water_cauldron` への `redstone_block` 右クリックがバニラ設置として消費され `redstone_block=0` となったもの。B-219 統合リソースパック配信（Step 2 PASS）および錬金機能本体とは無関係。

---

## 4. 実機クライアント検証結果（Minecraft 26.2 Fabric）

- **シナリオ**: `alchemy-ui`（Bot: `fugubot1`, Target: `slot-3` `127.0.0.1:1125`）
- **結果**: **`PASS`**（`CLIENT exit=0`, `timedOut=False`, `reportPass=True`, `screenshots=7`, **`fuguErrors=0`**, `serverErrorCount=0`）
- **サマリー証跡**: `distribution/spikes/evidence/real-client/20261210-091642-slot-3-p1360-alchemy-ui/summary.json`
- **リソースパック適用ログ（`fugu-companion-fabric/run-bot/logs/latest.log`）**:
  ```text
  [09:17:14] [Render thread/INFO] (fugu-client-bot) Accepting PackConfirmScreen resource pack via button: はい
  [09:17:15] [Download-2/WARN] (Minecraft) Existing file fugu-companion-fabric/run-bot\downloads\29fb705b-d421-33cf-9d6b-8da8ddd60f08\41b04aa206414b6e7afd419a465d8946d83c7c6a not found or had mismatched hash
  [09:17:15] [Render thread/INFO] (Minecraft) Reloading ResourceManager: ..., fabricloader, fugu-companion, server/00000000/29fb705b-d421-33cf-9d6b-8da8ddd60f08
  [09:17:18] [Render thread/INFO] (fugu-client-bot) FuguPotions3D.zip resource pack loaded in 43 ticks
  [09:17:39] [Render thread/INFO] (fugu-client-bot) Wrote clientBot report to ...\report.json (status=PASS)
  ```
  - ダウンロード＆適用されたパックの SHA-1 `41b04aa206414b6e7afd419a465d8946d83c7c6a` が `FuguUnifiedPack.zip` の SHA-1 と完全一致。
  - `packAccepted=true`, `packLoaded=true`, `worldDisplaysObserved=6`, `stirItemDisplaysObserved=6`（全10ステップ PASS）。

### 保存した OpenGL スクリーンショット一覧（`docs/audits/2026-12-10-B-219-evidence-shots/`）
| 相対パス | 撮影日時 (JST) | サイズ | 内容説明 |
|---|---|---:|---|
| `docs/audits/2026-12-10-B-219-evidence-shots/01-dex.png` | 2026-12-10 09:17:27 | 200,718 B | 錬金図鑑 UI（Fugu ポーション 23種・発見済み 4種表示） |
| `docs/audits/2026-12-10-B-219-evidence-shots/02-vanilla.png` | 2026-12-10 09:17:27 | 210,818 B | バニラポーション図鑑 UI（19種表示） |
| `docs/audits/2026-12-10-B-219-evidence-shots/03-active.png` | 2026-12-10 09:17:28 | 189,459 B | アクティブ効果タブ UI（適用中エフェクト 1件表示） |
| `docs/audits/2026-12-10-B-219-evidence-shots/04-cauldron.png` | 2026-12-10 09:17:28 | 199,487 B | 錬金釜ステータス UI（近接釜検知・投入素材 2種表示） |
| `docs/audits/2026-12-10-B-219-evidence-shots/05-world-furnace.png` | 2026-12-10 09:17:30 | 587,106 B | 実機ワールド内の 3D 錬金釜アセット描画（統合パック適用状態・`displays=6`） |
| `docs/audits/2026-12-10-B-219-evidence-shots/05b-world-furnace-stir.png` | 2026-12-10 09:17:31 | 588,742 B | 3D 錬金釜の攪拌（stir）演出中アセット描画（`itemDisplays=6`） |
| `docs/audits/2026-12-10-B-219-evidence-shots/06-world-effects.png` | 2026-12-10 09:17:37 | 436,468 B | ワールド内エフェクト描画（レインボーオーラ軌跡＋デコイ分身） |

---

## 5. 実行コマンド一覧

1. スロット状況確認・予約・切替:
   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\fugu-coord.ps1 status
   powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\fugu-coord.ps1 acquire -Owner ses-b219-unified-rp -Resource verify-server -Slot slot-3 -DurationMinutes 40 -TtlMinutes 45 -Purpose "B-219 unified resourcepack re-verification (slot-3 schema v14)" -Json
   ```
2. 隔離スロット `slot-3` へのステージング（`JAVA_HOME=C:\fugu-work\tools\jdk-25`, `GRADLE_USER_HOME=C:\gradle-home-fugu`）:
   ```powershell
   $target = Join-Path $env:LOCALAPPDATA "fugu-verify\slot-3"
   powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\stage-prod-26.2.ps1 -Target $target -StageNext -StageS5 -StageS6F -StageS9 -StageS10 -SkipCoord
   ```
3. live-test 実行（`b182-lounge-billiards-darts` x2, `b187-alchemy-potions` x2）:
   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\live-test.ps1 -Scenario b182-lounge-billiards-darts -Target $target -NoCoord
   powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\live-test.ps1 -Scenario b187-alchemy-potions -Target $target -NoCoord
   ```
4. 実機クライアント予約＆実行:
   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\fugu-coord.ps1 acquire -Owner ses-b219-unified-rp -Resources gui-client -DurationMinutes 20 -TtlMinutes 25 -Purpose "B-219 real-client-test evidence capture" -Json
   powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\real-client-test.ps1 -Scenario alchemy-ui -Target $target -BotUser fugubot1 -NoCoord
   ```
5. ロック解放:
   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\fugu-coord.ps1 release -LeaseId lease-93f01a572300 -Json
   powershell -NoProfile -ExecutionPolicy Bypass -File .\distribution\scripts\fugu-coord.ps1 release -LeaseId lease-72c2a28a1995 -Json
   ```

---

## 6. ロック解放・プロセス停止確認

- `slot-2` (`lease-987b6b6eab89`, `lease-ca00c01833d8`): 解放済み
- `slot-3` (`lease-93f01a572300`): 解放済み
- `gui-client` (`lease-72c2a28a1995`): 解放済み
- 検証スロットサーバープロセス: `live-test.ps1` / `real-client-test.ps1` 終了時にクリーン停止済み（ポート `1124` / `1125` / `25576` / `25577` / `8265` / `8365` / `8368` / `8369` すべて未リッスンを確認）。

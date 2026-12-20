# Batch B-243c-5: 外部 Paper 26.2 プラグイン — 既存更新6本（設定整合・シード・β昇格込み）

- **状態**: `CLOSED PASS`（2026-12-20 実装・自己テスト27/27・slot-2ライブ2連続PASS＆516件SHA-256復元・β最終58JAR/146件再配備＆2連続起動スモークPASS・独立パトロールP0=0/P1=0完了）
- **検証・監査記録**: [2026-12-20-B-243c-5-verification.md](../audits/2026-12-20-B-243c-5-verification.md)（証跡: `docs/audits/2026-12-20-b243c-5-evidence/`）
- **作成日**: 2026-12-20
- **更新日**: 2026-12-20
- **親計画 / 共通基盤**: [B-243C-EXTERNAL-PAPER-PLUGINS](./B-243C-EXTERNAL-PAPER-PLUGINS.md)
- **スコープ正本**: [2026-12-13-B-243-selected-scope-and-links.md](../audits/2026-12-13-B-243-selected-scope-and-links.md)
- **対象 split ID**: **`B-243c-5`**（`distribution/manifests/b243c-external-plugins.json` の `split == "B-243c-5"` の6件）
- **作業ブランチ / worktree**: `feat/b243c-5-upgrades` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b243c-5-upgrades`
- **担当モジュール**: `distribution`（設定/権限シード・コールド更新補助・β配備昇格・検証・自己テスト）／`docs`（本計画書・監査記録）
- **保護境界**: 本番 `C:\Users\12100f\Desktop\26.2 - コピー`、`distribution/client-installer/pins.json`、`distribution/artifacts.lock.json`、`distribution/scripts/stage-prod-26.2.ps1`、本番データ・`secrets/`・`ai-worker/` 実秘密・`.env` 等は完全非接触・非出力。人間 OP 名 5 名不使用（ボットは `fugubot1`〜`fugubot3` のみ）。作業ブランチでは `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` を編集しない。また並列稼働中の他 Split（`B-243c-1`〜`4`）および Java 改修レーン（`B-302` / `B-304` / `B-257` / `B-271` 等）と編集ファイルを一切重複させない。

---

## 1. 対象6本（既存更新・`group=upgrade`）

| # | pluginName | 新バージョン | 新ファイル（`distribution/artifacts/b243c/`） | 旧ファイル（置換 `replacesFiles`） | SHA-256 |
|---:|---|---|---|---|---|
| 1 | GSit | 3.9.0 | `GSit-3.9.0.jar` | `GSit-3.5.1.jar` | `6e27c8624c822fcb438757f6f7081161b650d823d4f227979287a9c1d2b16799` |
| 2 | LuckPerms | v5.5.95-bukkit | `LuckPerms-Bukkit-5.5.95.jar` | `LuckPerms-Bukkit-5.5.65.jar` | `f559bad1effa0eaa00f44191d13512dcce962f271186043ed7ee1c10f39f36cf` |
| 3 | TAB | 6.2.1 | `TAB v6.2.1.jar` | `TAB.v6.1.0.jar` | `0b6a21af6fd3b113c05821daaed00ff92234a84ca94b29b3aec0ef1bd313b8a9` |
| 4 | Vault（VaultUnlocked） | 2.21.0 | `VaultUnlocked-2.21.0.jar` | `VaultUnlocked-2.20.2.jar` | `4e9fcae67e4fc8253d8025fe82a31ae847b27fff680dcbb29c5af1f7ec9410d3` |
| 5 | AxMinions | 1.0.21 | `AxMinions-1.0.21-all.jar` | `AxMinions-1.0.20-all.jar` | `8020150e5bddadc87307218438483cbe39d78426e3ffc2fc976c8d06ad58895c` |
| 6 | packetevents | 2.15.1+spigot | `packetevents-spigot-2.15.1.jar` | `packetevents-spigot-2.13.0.jar` | `7574f06ce5bbe2fc6c342c220465eeba4bae95b1aa9765d7ae2c636f370ddd53` |

---

## 2. ユーザー合意済み仕様・数値（2026-12-20 一括ヒアリング確定）

| 項目 | ユーザー確定回答 | 反映する設定・数値・実装仕様 |
|---|---|---|
| **Q1-1 GSit 着席条件・通知** | **案B**: 既定8種ブロック・距離無制限・通知OFF | `distribution/configs/gsit/config.yml` 新設: `Lang.lang: ja_jp`, `client-lang: true`, `Options.check-for-update: false`, `Sit.SitMaterials`: 3.9.0 既定8種（`#stairs`, `#slabs`, `#carpets`, `#wool_carpets`, `moss_carpet`, `pale_moss_carpet`, `shelf_mushroom`, `snow`）, `max-distance: 0.0`, `bottom-part-only: true`, `empty-hand-only: true`, `same-block-rest: false`, `center-block: true`, `default-sit-mode: true` |
| **Q1-2 GSit 頭上騎乗** | **プレイヤーのみオン** | `Options.PlayerSit.allow-sit: true`（対プレイヤー ON）、`allow-sit-npc: false`（Fugu 3D 商人/NPC への誤騎乗 OFF）、他は既定（`empty-hand-only: true`, `sneak-ejects: true`, `default-sit-mode: true`） |
| **Q1-3 GSit ポーズ/這う** | **案A**: コマンドON・自動這い/夜干渉OFF | `/lay`, `/spin`, `/legsup`, `/bellyflop`, `/crawl` コマンド全 ON。3.9.0 新規自動ほふく `Crawl.corridor-crawl: false`、`double-sneak: false`。`FuguQoL` Sleep 干渉防止のため `Pose.lay-night-skip: false`、`lay-rest: false` |
| **Q1-4 GSit 干渉ガード** | **案A**: 戦闘ワールド禁止＋被弾即起立 | `Options.WorldBlacklist: ["fugu_hunt_arena", "fugu_raid"]`、`Options.get-up-damage: true`（Java モジュール非編集・他稼働レーンと競合ゼロ。FuguGacha スロット椅子 `GSitAPI` 連携および FuguLounge 卓脇椅子は維持） |
| **Q2-1 LP 一般権限シード** | **案A**: 冪等権限シード＆適用スクリプト整備 | `distribution/configs/luckperms/default-group-seed.commands` ＆ `distribution/scripts/apply-luckperms-default-seed.ps1` 新設: `default` グループに `axminions.place.{miner,farmer,lumber,collector,fisher,slayer,crafter}=true`、`axminions.place.seller=false`、`gsit.{sit,sitclick,sittoggle,playersit,playersittoggle,lay,legsup,bellyflop,spin,crawl,crawltoggle}=true`、`gsit.{crawlsneak,update}=false`、`vault.update=false` |
| **Q2-2 LP config.yml** | **案A**: 現行 `config.yml` を完全維持 | 5.5.65→5.5.95 で同梱 `config.yml` 差分 0 行のため現行維持（変更シード不要） |
| **Q3-1 TAB 6.2.1 設定** | **案A**: 日本語 v7 シード新設（Ping+TPS） | 既存 `distribution/configs/tab/groups.yml`（B-215 固定幅行）は完全維持。`distribution/configs/tab/config.yml`（`config-version: 7`）を新設: 非ネオン配色、ヘッダー（`ふぐサーバー`＋オンライン `%online%人`）、フッター（現在時刻 `%date% %time%`＋`Ping: %ping%ms`＋`TPS: %tps%`）、英語ダミー URL/メモリ露出除去、`locale: ja-JP`、`date-format: "yyyy/MM/dd"`、`time-format: "HH:mm"`、右端 `%ping%`・ソート順維持 |
| **Q4-1 Vault 2.21.0** | **案A**: 小数2桁/通貨維持＋更新チェックOFF | FuguCore `currency-scale: 2` / `fugu_coin` / D-017 同期書込 fail-closed 契約は完全維持。`distribution/configs/vault/config.yml`（`update-check: false`）を新設 |
| **Q4-2 PacketEvents 2.15.1** | **案A**: 公式無改変 JAR 運用（既定 `debug=false`） | 単体 JAR に `config.yml` 読込処理が無いことをバイトコードで確認済み。無効ダミー config は置かず公式ピン JAR 無改変で運用 |
| **Q5-1 AxMinions 1.0.21 数値** | **案A ＋ 燃料あり** | `seller` 3 重無効・設置上限 `default: 5`（`island: 10`）・連携 30m・保存 3 分・全 7 種間隔/範囲/`requirements.money: 0`・耐久消費 ON＋耐久 1 停止を 100% 維持したうえで、`distribution/configs/axminions/config.yml` の **`charge.enabled: true`（燃料あり）** を有効化。**D-017 整合ロック**: バイトコード解析により `VaultIntegration.takeBalance` が同期 `Vault.withdrawPlayer` の `EconomyResponse`（FuguCore D-017 は `FAILURE` 返却・残高減算 0）を無視（`pop`）するため、`charge.price > 0` だと無償無限補給バグになる。よって **`charge.price: 0`（金額減算 0・所持燃料アイテム消費必須化により無償通貨補給バイパスを防止）** とし、`charge.items` にバニラ石炭 `coal`（1800秒=30分）・木炭 `charcoal`（1800秒=30分）・石炭ブロック `coal_block`（16200秒=270分）・カスタム `<red>燃料`（1800秒）を設定（最大蓄電 `max-charge: 1440` 分＝24時間、`minimum-charge: 30` 秒） |
| **Q5-2 H2 DB 退避手順** | **案A**: 実環境用コールド更新補助スクリプト同梱 | `slot-2` の既存退避・SHA-256 復元検証に加え、`distribution/scripts/upgrade-b243c5-external-plugins.ps1` を新設（本番/`slot-1` 拒否、Paper 停止＆`session.lock`/H2 `*.lock.db` 不在確認、AxMinions `data*.db`＆LP `luckperms-h2-v2*.db`＋旧 JAR の外部退避＋SHA-256 マニフェスト出力、新 6 JAR 置換、欠落シード補完、`seller.yml` 除去、`-Mode plan\|upgrade\|rollback` ＆相対パス逸脱拒否対応） |
| **Q6 配備・昇格スコープ** | **案C**: 案A＋実 `Desktop\26.2 beta` 再配備・起動確認 | `stage-beta-26.2.ps1` を更新し、旧 4 本を B-243c-5 新版へ昇格＋`GSit-3.9.0.jar`・`packetevents-spigot-2.15.1.jar` 追加、かつ先行 `main` 統合済みの `B-243c-1`（8 本）・`B-243c-3`（6 本＋`FuguQoL`）・`B-243c-4`（`-IncludeB243c4` 5＋補助2 本・`packetevents` 重複自動スキップ）とも両立統合（単体 43 本 → `B-243c-1` 統合 51 本 → `B-243c-3` 統合後既定 **58 プラグイン JAR / 146 ファイル**、`-IncludeB243c4` 時 **64 プラグイン JAR / 160 ファイル**）＋新設定シード群を同梱（`b243c-external-plugins.json` の SHA-256/512 検証付き、`artifacts.lock.json` / `stage-prod-26.2.ps1` / `pins.json` / 本番は一切非変更）。既存 `C:\Users\12100f\Desktop\26.2 beta` を `%LOCALAPPDATA%\Temp\opencode\` 配下へ SHA-256 台帳付きバックアップ退避後、実 `Desktop\26.2 beta` へ再ステージングし、一時コピー先で **2 回連続ヘッドレス起動スモーク＋LP 権限シード適用確認**まで完遂する |

---

## 3. ゴール / 非ゴール

### ゴール
1. 合意仕様どおりの設定・権限シード（`gsit/config.yml`, `tab/config.yml`, `vault/config.yml`, `luckperms/default-group-seed.commands`, `axminions/config.yml` 燃料有効＋D-017 安全化）を UTF-8 BOM なしで整備する。
2. `apply-luckperms-default-seed.ps1`、`upgrade-b243c5-external-plugins.ps1`、`stage-beta-26.2.ps1`（新 6 JAR＋シード昇格）、`test-b243c5-configs-and-scripts.ps1` を ASCII のみの PowerShell 5.1 互換で整備し自己テスト PASS させる。
3. B-243c 共通基盤（無編集）を用いて `-Split B-243c-5` のピン検証（6/6）→静的検証（`slot-2\plugins` ベースライン・衝突0）→`slot-2` 予約キュー経由 `verify-b243c-external-plugins.ps1` で **ライブ 2 回連続 PASS**（`/fugu balance` 等の回帰 PASS・Fugu/Via エラー 0・旧 JAR と既存設定の SHA-256 完全復元・リース解放）を達成する。
4. 既存 `C:\Users\12100f\Desktop\26.2 beta` を安全退避したうえで実 `Desktop\26.2 beta` へ再配備（マニフェスト全件 SHA-256 一致・秘密/DB/ワールド/ログ混入 0）し、一時コピー先での **2 回連続ヘッドレス起動スモーク＋LuckPerms `default` 権限シード適用・永続確認**を PASS させる。
5. 独立パトロール 4 体（Read-Only：Muse Ember 1.1 max × 3 ＋ SubQ Savant 1.4 max × 1）で **P0=0 / P1=0** 合格後、監査記録作成・本計画 `CLOSED PASS` 化・`merge` リース経由の `main` 統合・リース解放・`lane-done`・worktree 片付けまで完了する。

### 非ゴール
- 他分割（`B-243c-1`〜`4`）、追加候補 34 件、B-243d クライアント Mod。
- 本番 `26.2 - コピー`・`pins.json`・`artifacts.lock.json`・`stage-prod-26.2.ps1` の変更。
- Fugu Java モジュール編集（他稼働レーンとの競合防止）。
- 実クライアント目視確認の代替主張（ゲーム内 UI 見た目・着席手触り等はユーザー実機担当として未検証明記）。

---

## 4. ファイル非重複の実装レーン分割（`opencode-go/muse-ember-1.1#max` 並列委譲）

- **共通基盤非接触ロック**: `distribution/manifests/b243c-external-plugins.json`、`distribution/scripts/*b243c-external-plugins*.ps1`、`distribution/live-test/scenarios/b243c-external-plugins.mjs`、`distribution/configs/b243c/**`、`distribution/configs/tab/groups.yml` は編集しない（`slot-2` の既存設定上書き拒否ルールとも完全整合）。
- **Lane 1（設定・権限シード担当）**:
  - `distribution/configs/gsit/config.yml`（新規）
  - `distribution/configs/tab/config.yml`（新規）
  - `distribution/configs/vault/config.yml`（新規）
  - `distribution/configs/luckperms/default-group-seed.commands`（新規）
  - `distribution/configs/axminions/config.yml`（`charge:` 燃料有効＋`price: 0`＋石炭/木炭/石炭ブロック燃料化のみ更新）
- **Lane 2（運用補助・β昇格スクリプト＆自己テスト担当）**:
  - `distribution/scripts/apply-luckperms-default-seed.ps1`（新規・ASCII PS5.1）
  - `distribution/scripts/upgrade-b243c5-external-plugins.ps1`（新規・ASCII PS5.1）
  - `distribution/scripts/stage-beta-26.2.ps1`（更新・ASCII PS5.1：新 6 JAR＋シード反映＋B-243c-5 SHA-256/512 検証）
  - `distribution/scripts/test-b243c5-configs-and-scripts.ps1`（新規・ASCII PS5.1：全シード・スクリプト・ガード・往復テスト）

---

## 5. 検証・統合手順

1. Lane 1 / Lane 2 実装完了後、構文検査・ASCII 検査・`test-tab-seed.ps1`・`test-b243c-external-plugins.ps1`・`test-b243c5-configs-and-scripts.ps1` を実行。
2. `pin-b243c-external-plugins.ps1 -VerifyOnly -Split B-243c-5` ＆ `verify-b243c-external-plugins-static.ps1 -Split B-243c-5 -BaselinePluginsDir "$env:LOCALAPPDATA\fugu-verify\slot-2\plugins"` 実行。
3. `slot-2` 予約キュー経由で `verify-b243c-external-plugins.ps1 -Slot slot-2 -Split B-243c-5 -EvidenceDir "docs\audits\2026-12-20-b243c-5-evidence"` を実行し、ライブ 2 回連続 PASS・`/fugu balance` 回帰 PASS・Fugu/Via エラー 0・旧 JAR＆既存設定 SHA-256 完全復元・リース解放を確認。
4. 既存 `C:\Users\12100f\Desktop\26.2 beta` を `%LOCALAPPDATA%\Temp\opencode\` 配下へ SHA-256 マニフェスト付きで退避後、空フォルダへ `stage-beta-26.2.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta"` を実行（43 プラグイン JAR・全マニフェスト SHA-256 一致確認）。さらに一時コピー先で Paper ヘッドレス起動スモーク **2 回連続**＋`apply-luckperms-default-seed.ps1` RCON 適用＆H2 永続確認を実行し、証跡を `docs/audits/2026-12-20-b243c-5-evidence/` に保存。
5. 独立パトロール 4 体（Read-Only：Ember×3＋SubQ Savant×1）を並列稼働し、P0/P1 指摘があれば修正・再検証して **P0=0 / P1=0** を達成。
6. `docs/audits/2026-12-20-B-243c-5-verification.md` 作成、本計画書を `CLOSED PASS` 化 → コミット → `fugu-coord.ps1 acquire -Resources merge -Wait` → `check-main-clean` → `main` 統合（＋`main` 側記録更新） → `release` → `lane-done` → worktree 片付け。

---

## 6. 完了条件

- [x] 合意設定シード5点＋権限適用/コールド更新補助スクリプト＋`stage-beta-26.2.ps1` 昇格＋自己テスト一式（27/27）PASS
- [x] `-Split B-243c-5` ピン 6/6・静的検証 PASS（旧置換後の依存不足 0・衝突 0）
- [x] `slot-2` ライブ検証 2 回連続 PASS（更新 6 プラグイン＋Fugu 回帰、Fugu/Via エラー 0）
- [x] `slot-2` 旧 JAR・既存設定・外部台帳含む 516/516 SHA-256 完全復元・リース解放
- [x] 実 `Desktop\26.2 beta` 退避＋再配備（`B-243c-1`・`3` 統合込み 58 JAR / 146 ファイル・全 SHA-256 一致・秘密/DB/ログ 0、`-IncludeB243c4` 64 JAR 両立確認）＋一時コピー 2 回連続ヘッドレス起動スモーク＆LP `default` 22権限シード適用・H2永続確認 PASS
- [x] 独立パトロール 4 体（Ember×3＋SubQ Savant×1）＋差分再確認パトロール **P0=0 / P1=0**
- [x] 監査記録 `docs/audits/2026-12-20-B-243c-5-verification.md`・本計画 `CLOSED PASS`・`main` 統合・リース解放・`lane-done`・worktree 片付け
- **未検証明記**: 実クライアント（Minecraft 実機）での GSit 着席/騎乗/ポーズ手触り・TAB ヘッダー/フッター見た目・AxMinions 石炭/木炭燃料補給 GUI 操作の目視確認、および本番サーバー（`26.2 - コピー`）への配備

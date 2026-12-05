# B-153 (Wave 2) 実機・単体検証レポート

- **バッチ**: `B-153` (`feat/b153-enchant-2048-wave2`)
- **検証日**: `2026-12-05`
- **検証対象スロット**: `slot-2` (`C:\Users\12100f\AppData\Local\fugu-verify\slot-2`, `127.0.0.1:1124`, RCON `25576`, `offline-mode=true`, 外部トンネルなし)
- **検証ボット**: `fugubot1`, `fugubot2`（人間OP不使用）
- **最終判定**: **PASS（実機2連続PASS＋Wave 1回帰PASS＋単体369件PASS＋独立パトロールPASS）**

---

## 1. ステージング記録（変更JAR限定）

`fugu-coord.ps1` で `slot-2` リース取得後、既存JARおよび `config.yml` を `slot-2\plugin-backups\20261205-pre-b153\` へバックアップし、本バッチの変更モジュール2件のみ差し替え。

| ファイル | サイズ (bytes) | SHA-256 |
|---|---:|---|
| `FuguEnchantBridge.jar` (`FuguEnchantBridge-0.1.0-S10.jar`) | `253,483` | `C07E9F80D645DB7FA0635460242B4B0077ABA31C19B4A758DA67FF47AFD1282A` |
| `FuguGacha.jar` (`FuguGacha-0.1.0-S7.jar`) | `503,914` | `10A3A50F01B9412483DE7A7353499A1B420B6D131073BE6237F59606DBF8D8E4` |

- **備考（環境起因の重複JAR解消）**: 初回起動試行時、`slot-2\plugins\` に別先行レーンが残した `FuguVillagerBridge-0.1.0-VILLAGER.jar`（`2026/12/05 23:03:03`）と旧 `FuguVillagerBridge.jar`（`2026/12/05 16:50:52`）の重複による `Ambiguous plugin name 'FuguVillagerBridge'` を検知。両方を `plugin-backups\20261205-pre-b153\` へ退避の上、新しい `23:03:03` 版を `FuguVillagerBridge.jar` に統一して解消（リース制御下）。

---

## 2. 実機検証結果（`slot-2` / Paper 26.2）

### 2.1 `config.yml` v2 → v3 自動マイグレーション（実機確認済み）
- 起動前 `slot-2\plugins\FuguEnchantBridge\config.yml`: `config-version: 2`, `quick-charge-trident-base-ticks: 20`
- 初回起動ログ: `[FuguEnchantBridge] Migrated FuguEnchantBridge config.yml to config-version=3`
- 起動後 `config.yml` 確認済みキー:
  - `config-version: 3`
  - `quick-charge-trident-base-ticks: 10`（旧既定値 `20` → `10` 自動更新）
  - `lunge-impulse-per-level: 0.458`, `lunge-impulse-cap: 5.0`, `lunge-exhaustion-per-level: 4.0`, `lunge-exhaustion-cap: 12.0`
  - `depth-strider-water-speed-cap: 5.0`, `swift-sneak-speed-cap: 5.0`, `mending-repair-per-soft: 6`, `fire-protection-per-level: 0.5`
- `FuguGacha` 起動ログ: `gacha prize pool items=1434 enchants=43`（Paper 26.2 第43エンチャント `LUNGE` 収録確認）

### 2.2 ライブテスト実行サマリ

| 実行 | シナリオ | 結果 | Steps | `fuguVia` | 証跡JSON / スクリーンショット |
|---|---|---|---:|---:|---|
| Run 1 | `b153-enchant-wave2` | **PASS** | 5/5 | 0 | `20261205-235648-slot-2-p9508-b153-enchant-wave2.json`（18.6s, 4 shots） |
| Run 2 | `b153-enchant-wave2` | **PASS** | 5/5 | 0 | `20261205-235739-slot-2-p37016-b153-enchant-wave2.json`（4 shots → コミット済） |
| 回帰 | `b150-enchant-wave1` | **PASS** | 6/6 | 0 | `20261205-235830-slot-2-p37312-b150-enchant-wave1.json`（6 shots） |

### 2.3 コミット済みスクリーンショット（`docs/audits/2026-12-05-B-153-evidence-shots/b153-enchant-wave2/`）
- `01-book-2048-stored.png` (`45,977` bytes): `ENCHANTED_BOOK` へ Sharpness Lv2048 付与（`minecraft:stored_enchantments` = `255`, 直接 `minecraft:enchantments` なし, `fugu:enchant_true_sharpness` = `2048`, Lore 生成）
- `02-book-anvil-transferred.png` (`60,181` bytes): 金床で `ENCHANTED_BOOK` (Lv2048) → `diamond_sword` 合成し `fugu:enchant_true_sharpness = 2048` 継承
- `03-spear-lunge-2048.png` (`65,758` bytes): `diamond_spear` へ `lunge` Lv2048 付与（`fugu:enchant_true_lunge = 2048`, Lore 6行生成）
- `04-prot-2048-kill-worked.png` (`68,058` bytes): `Protection` Lv2048 チェストプレート装備状態で `/kill fugubot1` が即死貫通し、リスポーン復旧

### 2.4 残存・復元確認
- `server.properties` / `ops.json` / `FuguAuction/config.yml` SHA-256 前後一致 (`match=True`)
- `ViaVersion` / `ViaBackwards` 一時JAR撤去 (`VIA=0`), ポート1124残存プロセスなし (`PORT1124=0`)
- `fugu-coord.ps1 status`: `slot-2` = `FREE`, `merge` = `FREE`

---

## 3. 単体テスト＆独立パトロール結果

- Gradle (`--rerun-tasks --no-daemon`, ログ: `docs/audits/2026-12-05-B-153-gradle-test.log`):
  - `:fugu-enchant-bridge:test`: **145 / 145 PASS**（0 fail, 0 err, 0 skip）
  - `:fugu-gacha:test`: **142 / 142 PASS**（0 fail, 0 err, 0 skip）
  - `:fugu-core-plugin:test`: **82 PASS**（0 fail, 0 err, 1 既知環境skip `PlayerdataPathsTest`）
- 独立パトロール（`docs/audits/2026-12-05-B-153-patrol.md`）:
  - Patrol A (`fugu-enchant-bridge` + `b153-enchant-wave2.mjs`): **Round 2 PASS** (`P0=0, P1=0`)
  - Patrol B (`fugu-gacha`): **Round 2 PASS** (`P0=0, P1=0, P2=0`)

---

## 4. 検証スコープ区分（根拠規律）

- **実機検証済み（Paper 26.2 `slot-2` スクリーンショット＋RCON実測ログあり）**:
  - `FuguEnchantBridge` / `FuguGacha` のエラーゼロ起動・停止（`fuguVia=0`）
  - `config.yml` v2 → v3 自動マイグレーション（`quick-charge-trident-base-ticks: 20 → 10` および新キー反映）
  - `ENCHANTED_BOOK` の `stored_enchantments`＋`fugu:enchant_true_*` Lv2048 付与・Lore 生成・金床による `diamond_sword` への Lv2048 継承
  - `diamond_spear` への Paper 26.2 `LUNGE` Lv2048 付与・`fugu:enchant_true_lunge = 2048`・Lore 生成
  - `Protection` Lv2048 装備時の `/kill` 貫通確認
  - `FuguGacha` 43種エンチャント読み込み起動確認
  - Wave 1 回帰シナリオ `b150-enchant-wave1`（6/6 PASS: 岩盤保護・金床・砥石・2-bot オークション・2クリック看板ショップ）
- **単体テスト＋独立パトロール検証済み（ゲーム内未検証）**:
  - `Quick Charge`（弓/クロスボウ/トライデント）の実ティックチャージ短縮・`Flame` 燃焼時間延長・`Depth Strider` / `Swift Sneak` 条件付き速度修飾子・`Respiration` `>1024` 確率減衰
  - 剣 `Looting` Lv2048 補完・`Mending` 高Lv修復・`Fire Protection` 燃焼軽減・純粋液体/粉雪バケツ `Infinity`（モブバケツ除外）・`VanillaFortuneBlocks` 対象拡張
  - `LUNGE` 発動時（`EntityLungeEvent`）の推進力上限 `<=5.0 b/t`・空腹消費上限 `<=12.0` の実戦アクション
  - `AnvilEnchantListener` 純バニラ39Lvリネーム上限維持・`VanishingCurseListener` 本 >255 判定・`FuguGacha` 釣り幸運合算（`main+off+consumed`・未適用本除外）と本景品排出の実戦確認

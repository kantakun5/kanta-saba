# B-154 (Wave 3A) 実機・単体検証レポート

- **バッチ**: `B-154` (`feat/b154-enchant-2048-wave3a`)
- **検証日**: `2026-12-06`
- **検証対象スロット**: `slot-2` (`C:\Users\12100f\AppData\Local\fugu-verify\slot-2`, `127.0.0.1:1124`, RCON `25576`, `offline-mode=true`, 外部トンネルなし)
- **検証ボット**: `fugubot1`, `fugubot2`（人間OP不使用）
- **最終判定**: **PASS（実機2連続PASS＋Wave 1/2 回帰2本PASS＋単体505件PASS＋独立パトロールA/B PASS）**

---

## 1. ステージング記録（変更 7 JAR 限定）

`fugu-coord.ps1` で `slot-2` リース取得後、既存 7 JAR を `slot-2\plugin-backups\20261206-pre-b154\` へバックアップし、本バッチの変更プラグイン 7 本を差し替え。

| ファイル | サイズ (bytes) | SHA-256 |
|---|---:|---|
| `FuguCore.jar` (`FuguCore-0.1.0-S3.jar`) | `17,303,924` | `2A2D687D892D4D98722A82FD127F9628BC94E898476C7DB56F534E1566A772BC` |
| `FuguEnchantBridge.jar` (`FuguEnchantBridge-0.1.0-S10.jar`) | `267,976` | `D8F19DD80FF11799B06B9ACD55D8505D3DE0F62FBC172CE9113714DDCCD51B8C` |
| `FuguCrafting.jar` (`FuguCrafting-0.1.0-CRAFTING.jar`) | `77,820` | `637F6F3C63B8949F6A0ED99A7BBE0F0682F18FFAFB70B60B2E4BB6FB48E55D6C` |
| `FuguBags.jar` (`FuguBags-0.1.0-BAG.jar`) | `81,479` | `7075607BA79AD387A9CE90E53FE889B2CD404F22DEADC96A6DD5E0CAAFAF2513` |
| `FuguPlayerUx.jar` (`FuguPlayerUx-0.1.0-UX.jar`) | `204,697` | `048B4E4A153A584F43996C8CD6C2A3D0E68A0D1FD00B43A6E402B669C91E6036` |
| `FuguTrade.jar` (`FuguTrade-0.1.0-TRADE.jar`) | `123,729` | `205BFEBE0479FA70EF48DF79F26DC0FB29D87F393AF8115B95401DAF3F2AF400` |
| `FuguSignShop.jar` (`FuguSignShop-0.1.0-S6F.jar`) | `267,982` | `A4B067C79FB246A65BB3A84F6EBEA098DA6C06D3376666D4B585D5476E4E9366` |

---

## 2. 実機検証結果（`slot-2` / Paper 26.2）

### 2.1 ライブテスト実行サマリ

| 実行 | シナリオ | 結果 | Steps | `fuguVia` | 証跡JSON / スクリーンショット |
|---|---|---|---:|---:|---|
| Run 1 | `b154-enchant-wave3a` | **PASS** | 6/6 | 0 | `20261206-005211-slot-2-p34112-b154-enchant-wave3a.json`（57.3s, 5 shots） |
| Run 2 | `b154-enchant-wave3a` | **PASS** | 6/6 | 0 | `20261206-005355-slot-2-p23584-b154-enchant-wave3a.json`（5 shots → コミット済） |
| 回帰 | `b153-enchant-wave2` | **PASS** | 5/5 | 0 | `20261206-005534-slot-2-p28568-b153-enchant-wave2.json`（4 shots） |
| 回帰 | `b150-enchant-wave1` | **PASS** | 6/6 | 0 | `20261206-005611-slot-2-p28568-b150-enchant-wave1.json`（6 shots） |

### 2.2 コミット済みスクリーンショット（`docs/audits/2026-12-06-B-154-evidence-shots/b154-enchant-wave3a/`）
- `01-01-nondestructive-anvil-merge.png` (`60,343` bytes): `KeepMeCustomLore` 付き剣＋Lv2048 Sharpness 本の金床合成で `KeepMeCustomLore` と `insertion="fuguenchantbridge/stat_lore"` Bridge Lore (`Lv2048`) が非破壊共存
- `02-02-nondestructive-grindstone-keep.png` (`60,343` bytes): 砥石解除で Bridge Lore・`enchantments`・`enchant_true_sharpness`・`stat_lore_sig` のみ撤去し `KeepMeCustomLore` を保持
- `03-03-bag-curse-blocked.png` (`79,219` bytes): クリエイティブ含む金床での `FuguBag` エンチャント遮断＋`/bag` への `VANISHING_CURSE Lv2048` 預入拒否（`呪い付きアイテム（束縛/消滅）はバッグに入れられません`）
- `04-04-trade-curse-warning.png` (`78,932` bytes): 2-bot `/trade` で `BINDING_CURSE Lv2048` Shift クリック遮断＋`VANISHING_CURSE Lv2048` 提示時に `slot[5]`（赤字 `⚠ 呪い注意: 消滅の呪い Lv2048（死亡時ロスト / 全ロスト危険）`）と `slot[45]` 確認ボタン（`⚠ 相手の提示に呪い付きアイテム 1 件あり`＋`✦ 相手の提示に高Lv(>255)エンチャント 1 件あり`）を実測
- `05-05-deathkeep-lore-preserved.png` (`87,080` bytes): `/kill fugubot1` 後の `/deathkeep` GUI `slot[0]` で `Sharpness Lv2048 +1024.5ダメ` Bridge Lore を保持したまま料金表示

### 2.3 残存・復元確認
- `server.properties` / `ops.json` / `FuguAuction/config.yml` SHA-256 前後一致 (`match=True`)
- `ViaVersion` / `ViaBackwards` 一時 JAR 撤去 (`VIA=0`), ポート 1124 残存プロセスなし (`PORT1124=0`)
- 起動ログ `which is not a depend or softdepend` 警告 0 件（循環依存完全解消）
- `fugu-coord.ps1 status`: `slot-2` = `FREE`, `merge` = `FREE`

---

## 3. 単体テスト＆独立パトロール結果

- Gradle (`--rerun-tasks --no-daemon`, ログ: `docs/audits/2026-12-06-B-154-gradle-test.log`):
  - **合計**: **505 tests, 0 failures, 0 errors, 1 skipped**（`fugu-core-plugin` 既知環境スキップ `PlayerdataPathsTest`）
  - `fugu-contracts` 50 / `fugu-core-api` 3 / `fugu-core-plugin` 85 (skip 1) / `fugu-enchant-bridge` 153 / `fugu-crafting` 47 / `fugu-bags` 25 / `fugu-player-ux` 55 / `fugu-trade` 30 / `fugu-sign-shop` 57
- 独立パトロール（`docs/audits/2026-12-06-B-154-patrol.md`）:
  - Patrol A / B ともに **Round 2 PASS (`P0=0, P1=0, P2=0`)**

---

## 4. 検証スコープ区分（根拠規律）

- **実機検証済み（Paper 26.2 `slot-2` スクリーンショット＋RCON/GUI 実測ログあり）**:
  - 7 プラグイン（`FuguCore`, `FuguEnchantBridge`, `FuguCrafting`, `FuguBags`, `FuguPlayerUx`, `FuguTrade`, `FuguSignShop`）の循環依存・クラスローダ警告ゼロ起動（`softdepWarn=0`, `fuguVia=0`）
  - 非破壊 Lore マージ（`insertion="fuguenchantbridge/stat_lore"`）の金床共存および砥石による Bridge Lore のみ除去・既存 Lore 保持
  - `FuguBag` 金床エンチャント遮断（サバイバル＆クリエイティブ）および `VANISHING_CURSE Lv2048` のバッグ預入拒否
  - 2-bot `/trade` での `BINDING_CURSE Lv2048` Shift クリック遮断、および相手提示スロット・確認ボタン双方の呪い＆高Lv(>255)警告表示
  - `/deathkeep` GUI における Lv2048 Bridge Lore 保持
  - Wave 1（`b150-enchant-wave1` 6/6）＆Wave 2（`b153-enchant-wave2` 5/5）実機回帰 PASS
- **単体テスト＋独立パトロール検証済み（ゲーム内未検証）**:
  - `PlacedEnchantSnapshotListener` の非同期デバウンス書出・爆発時 N+1 同期ストーム回避・`.tmp` 原子リネームの実負荷挙動
  - `DroppedEnchantItemListener` の `EntityRemoveEvent` / `EntitiesLoadEvent` チャンク再読込・ホッパー部分回収、および `LastPlayerDamager` TTL 掃除の実戦挙動
  - `VanishingCurseListener` × `BagCurseSpi` 死亡時バッグ内消滅品スキャン・全消滅時 `bags.yml` 削除、および `DeathKeepListener` / `DeathKeepPricing` 空スロット入りシュルカー価格算定・`PetGear` Lv2048/消滅呪い拒否・`TradeService` `keepInventory=true` フィルタの実戦挙動
  - `EnchantLoadoutCatalog` / `EquipEnchantSummary` / `CombatStats` の `EnchantBridgeQuery` SPI 出力・素手消費エンチャント発動・`CraftListener` 未スタンプ誤付与防止の実戦挙動

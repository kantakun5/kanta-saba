# B-162 検証報告書: モブ・ボス報酬刷新＆バスターズ式「コマバトル」ドロップシステム（Wave 1）

- **実施日**: 2026-12-06
- **対象バッチ**: [B-162-MOB-DROP-REWORK-AND-KOMA-BATTLE.md](../batches/B-162-MOB-DROP-REWORK-AND-KOMA-BATTLE.md)
- **ブランチ**: `feat/b162-mob-drop-koma-battle`（Wave 1: `fugu-mob-bridge` + `fugu-rpg`）
- **本番サーバー保護**: `C:\Users\12100f\Desktop\26.2 - コピー`・`distribution/client-installer/pins.json`・本番 DB は一切未接触
- **Wave 2 (`fugu-combat`) 状況**: 並列稼働レーン（`ses-b169-pet-reborn`）が `fugu-combat` を占有中のため、モジュール競合回避として Wave 1 を先に安全マージし、Wave 2（イカれ単体コイン 30〜60・証 +1・スキル 18%/天井 12、ハントボススキル 100%）は `fugu-combat` 解放後に独立マージ予定

---

## 1. 単体テスト（--rerun-tasks 全件 PASS）

ログ: [2026-12-06-B-162-gradle-test.log](2026-12-06-B-162-gradle-test.log)

| モジュール | 実行数 | 失敗 | エラー | スキップ | 判定 |
|---|---:|---:|---:|---:|---|
| `:fugu-mob-bridge:test` | 51 | 0 | 0 | 0 | **PASS** |
| `:fugu-rpg:test` | 106 | 0 | 0 | 0 | **PASS** |
| **合計** | **157** | **0** | **0** | **0** | **PASS** |

主なカバー範囲:
- `CrazyGearCatalogTest`: 4 ティア（`SINGLE` / `PACK_BOSS` / `HUNT_BOSS` / `RGB_MYTHIC`）のレベル帯・2048LV PDC・`fugu:gacha_prize`・呪い完全除外・`ItemFlag.HIDE_ENCHANTS`・`§c§lR§a§lG§b§lB` 配色・Lore 非露出
- `KomaBattleRulesTest` / `KomaPendingStoreTest` / `KomaBattleGuiTest` / `KomaBattleSessionTest`: 勝率重み（MVP 1.25x）・人数ボーナス（最大 2 大当たり）・Base64 `serializeAsBytes` 永続化＆破損退避・10 名以上ページング・`onDisable` 強制決済・オフライン/満杯時ゼロロスト
- `CrazyPackTrackerTest` / `MobBridgeConfigTest`: 4〜7 体パック全滅判定・デスポーン/変身処理
- `HuntTicketTableTest` / `HuntKomaLootPlannerTest` / `HuntKomaBridgeTest`: `Ticket.NONE` 0% 撤廃・ハント基礎コイン 300〜500・MVP 証 +2・10 名超スロット上限解除・`FuguCombat` 未導入フォールバック

---

## 2. 独立コードパトロール（Gemini 4 Neon）

- **R1** ([2026-12-06-B-162-patrol-r1.md](2026-12-06-B-162-patrol-r1.md)): `FAIL`（P0=4 / P1=5 / P2=3）→ 循環 `softdepend` 解消、`KomaPendingStore` Base64 化＋全報酬種保留、10 名超ページング、`Deque` 複数セッション管理など全 12 件を修正
- **R2** ([2026-12-06-B-162-patrol-r2.md](2026-12-06-B-162-patrol-r2.md)): **PASS**（`P0=0 / P1=0 / P2=2`）→ 残余 P2 2 件（ページング演出時の閉じるボタン位置、`markDirty` 例外耐性）も追修正＋単体テスト追加済み

---

## 3. 検証スロット（`slot-2`）2-Bot ライブテスト（2 回連続 PASS + 回帰 PASS）

| 実行 | シナリオ | 結果 | ステップ | `fuguVia` | 復元 SHA-256 | 証跡 JSON |
|---|---|---|---:|---:|---|---|
| 修正後 Run 1 | `b162-mob-koma-battle` | **PASS** | 7 / 7 | 0 | `match=True` | `20261206-124438-custom-p27140-b162-mob-koma-battle.json` |
| 修正後 Run 2 | `b162-mob-koma-battle` | **PASS** | 7 / 7 | 0 | `match=True` | `20261206-124611-custom-p30064-b162-mob-koma-battle.json` |
| 回帰 | `day-mobs` | **PASS** | 6 / 6 | 0 | `match=True` | `20261206-111427-custom-p33856-day-mobs.json` |

確認済みライブ挙動:
1. 専用イカれ装備 4 ティア（`fugu:gacha_prize=1b`・`fugu:crazy_drop_gear`・2048LV PDC・呪いゼロ）付与＆インベントリ検証
2. ソロ 3 択ドラフト（`/loot demo pack fast`）完了＆即時受取
3. 2-Bot（`fugubot1`＋`fugubot2`）重複希望 → 3 秒短縮 → コマ衝突決戦 → 勝者大当たり＆敗者慰労（`+50コイン / 狩人の証 +1`）
4. イカれパック（`/loot spawnpack 2`）全滅時のミニコマバトル自動発火
5. RGB モブ複数人討伐時の気配通知・全員確定 `かんたもりもり ×1`・RGB コマバトル自動発火
6. `/loot status` アイドル復帰および `server.properties` / `ops.json` バイト完全復元

---

## 4. 実機 OpenGL クライアント撮影＆独立 Visual QA（R2 PASS: P0=0 / P1=0 / P2=0）

- **実行**: `real-client-test.ps1 -Target %LOCALAPPDATA%\fugu-verify\slot-2 -Scenario koma-battle`
- **最終撮影結果**: `PASS`（`20261206-124322-custom-p19040-koma-battle` / `clientExit=0` / `fuguErrors=0` / `restoreOk=True` / 7 枚取得）
- **独立 Visual QA 報告書**: [2026-12-06-B-162-visual-qa.md](2026-12-06-B-162-visual-qa.md)
  - **R1**: `FAIL`（P1-1: `CrazyGearCatalog` の `HIDE_ENCHANTS` 未設定による `enchantment.level.*` 露出＆下端枠見切れ、P2-1〜4: RGB 配色・内部タグ表記・タイトル色・非ホバー全体ショット）
  - **R2**: 全 5 件を修正し再撮影 → **PASS（`P0=0 / P1=0 / P2=0`、全 7 枚個別 PASS）**

### 実機 OpenGL スクリーンショット一覧（`docs/audits/2026-12-06-B-162-shots/`）

| # | ファイル | 検証内容 | Visual QA R2 |
|---|---|---|---|
| 01 | [01-crazy-gear-single-tooltip.png](2026-12-06-B-162-shots/01-crazy-gear-single-tooltip.png) | 単体専用イカれ装備ツールチップ（生キー 0 件・4 辺紫枠完全表示・`[経済保護・査定対象外]`） | **PASS** |
| 02 | [02-crazy-gear-mythic-tooltip.png](2026-12-06-B-162-shots/02-crazy-gear-mythic-tooltip.png) | RGB 神域装備（赤・緑・水色 `RGB` 配色・2048LV 真レベル 3 行・全 14 行枠内完結） | **PASS** |
| 03b | [03b-koma-solo-draft-overview.png](2026-12-06-B-162-shots/03b-koma-solo-draft-overview.png) | ソロ 3 択コマバトル GUI 非ホバー全体（金太字タイトル・3 列ヘッダー＆お宝・下段バー全表示） | **PASS** |
| 03 | [03-koma-solo-draft-gui.png](2026-12-06-B-162-shots/03-koma-solo-draft-gui.png) | ソロ 3 択コマバトル GUI ホバー表示（ツールチップ鮮明・生キー 0 件） | **PASS** |
| 04 | [04-koma-multi-select-contend.png](2026-12-06-B-162-shots/04-koma-multi-select-contend.png) | 複数人お宝競合 GUI（プレイヤー頭 2 個縦積み・`⚔ 希望者 2人 — コマバトル発生！`・`▶ あなたの選択中`） | **PASS** |
| 05 | [05-koma-arena-collision.png](2026-12-06-B-162-shots/05-koma-arena-collision.png) | 3×7 コマ衝突アリーナ演出（黒枠＋灰盤面・赤青コマ・中央橙衝突点・花火の星・賞品表示） | **PASS** |
| 06 | [06-koma-result-chat.png](2026-12-06-B-162-shots/06-koma-result-chat.png) | コマ決着・報酬受取チャット＆HUD（開始〜決着〜完了 7 項目、残高 `+350.00` 反映確認） | **PASS** |

※ 撮影用に一時使用した `fugu-companion-fabric/src/clientBot/` の 2 ファイルは、他稼働レーン（`ses-b165`/`ses-b168`/`ses-b169`）との競合回避のため `main` 統合前に作業ブランチからクリーン除去済みです。

# B-186: みんなで突発ワールドイベント（流星群・秘宝トレジャーハント・黄金スライム大発生・収穫フィーバー／`fugu-events` 新設）

作成: 2026-12-06  
状態: **計画**（独立セッション着手用・数値提案あり／実装前にユーザー確認）  
対象モジュール: **`fugu-events` 新設単独**（他稼働レーンと完全ゼロ競合・`settings.gradle.kts` への 1 行追加はマージ時に統合）  
推奨ブランチ / worktree: `feat/b186-world-events` / `wt-b186-events`  
推奨レーン ID: `ses-b186-events`

---

## 1. ゴール / 非ゴール

### ゴール
- いつものサバイバルワールドに「突発的なお祭り」を定期発生させ、ソロでもマルチでも気軽に参加して盛り上がれる完全独立プラグイン **`fugu-events`** を新設する。
- 既存建築・拠点・チェスト・地形を**絶対に破壊・汚損しない（建築破壊 0・終了時 100% 原状復帰）**安全設計を最優先にする。
- 4 種の突発イベント（流星群採掘・秘宝トレジャーハント・黄金スライム大発生・収穫フィーバー）、投票開催（`/event vote`）、BossBar ライブ順位、戦績＆通知設定 GUI（`/event`）を実装する。

### 非ゴール（このバッチでやらないこと）
- `fugu-raid` / `fugu-combat` / `fugu-rpg` / `fugu-mob-bridge` / `fugu-command-hub` / `fugu-companion-*` 等、他モジュールは編集しない。
- レイドワールド（`fugu_raid*`）ではイベントを発火・スポーンさせない。
- プレイヤーの拠点建築を爆破・上書きする隕石クレーター生成は絶対に行わない。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`pins.json`・本番プレイヤーデータには触れない。

---

## 2. 仕様案と数値テーブル（提案値：着手前にユーザー最終確認）

### 2.1 突発ワールドイベント 4 種（制限時間 6〜8 分）
| # | イベント名 | 制限時間 | 内容＆遊び方 | 安全＆清掃ルール |
|---|---|---:|---|---|
| 1 | **流星群＆星屑採掘** | 7 分 | オンライン参加者の周囲 25〜70m の**開けた自然地表（土/草/石/砂の上の空気マス）**へ空から光の尾＆流星パーティクルが降り、3×3 ではなく **単体 1 ブロックの「星屑鉱石」**（`AMETHYST_CLUSTER` / `GILDED_BLACKSTONE` ＋光柱 `ItemDisplay`）が出現。掘ると星屑ポイント＆鉱石/コイン獲得 | 建築ブロック上・チェスト/看板 8m 以内・スポーン保護圏には出現不可。元ブロック（必ず AIR）を記録し終了時 100% AIR へ復元 |
| 2 | **秘宝トレジャーハント** | 8 分 | ランダム選定された安全地点（参加者周辺 60〜180m の自然地表）に **秘宝チェスト**（光柱＆浮遊 Display 付き）が出現。`/event hint` または ActionBar に「方角＋距離帯（近い/やや遠い/かなり遠い）」が表示され、発見・開封すると発見者ボーナス＆周囲参加者へ分配（1 イベント最大 3 連続ラウンド） | 既存 AIR マスのみ配置・終了時/クラッシュ復元時に 100% 撤去（アイテムドロップ残渣 0） |
| 3 | **黄金スライム大発生** | 6 分 | 周囲 18〜55m に、プレイヤーから逃げ回る無害（非攻撃）の **「黄金スライム」**（小/中/大＋金色パーティクル・ネームタグ・PDC 所有タグ）が出現。叩いて捕獲/撃破するとサイズに応じたスコア＆コイン獲得 | 攻撃力 0・分裂抑止（`SlimeSplitEvent` 制御）・PDC 管理＆終了時/チャンク読込時に 100% 削除 |
| 4 | **採掘＆収穫フィーバー** | 6 分 | 制限時間中に自然生成の鉱石採掘・熟成作物の収穫・釣りを行うとイベントポイント加算（プレイヤー設置ブロックは `placed_block` 簡易追跡で対象外にし無限置き直し悪用を封鎖） | ワールド改変ゼロ・バニラ行動へライブスコア＆BossBar を重ねる純粋ブースト |

### 2.2 開催スケジュール＆投票ルール
- **定期開催**: 既定 **45 分ごと**（オンライン 1 名以上・オーバーワールド在籍者が 1 名以上いる場合のみ開始）。
- **投票開催（`/event vote [種類]`）**: オンラインの過半数（最低 1〜2 名、ソロ時は即 1 票）で任意イベントを開始可能（全体クールダウン **30 分**、同時実行は常に最大 1 イベント）。
- **個人通知トグル**: `/event notify` または GUI で通知・BossBar 表示の ON/OFF 切替可能（既定 ON、レイド中は自動非表示）。

### 2.3 報酬＆経済安全上限（提案値）
- 1 イベント終了時に BossBar 集計を締め切り、ランキング発表＋花火演出＋`CurrencyService`（`fugu-core-api`）で報酬付与。
  - **1 位**: **2,500 コイン** ／ **2 位**: **1,500 コイン** ／ **3 位**: **1,000 コイン** ／ **参加賞（スコア 1 以上）**: **400 コイン**。
  - イベント中の直接拾得/撃破コインにも **1 イベント個人上限 2,000 コイン** を設け、極端なインフレを防止。
  - サーバー日次上限: 1 人 **12,000 コイン/日**（02:00 JST リセット、上限後もランキング＆称号進捗は有効）。
- **通算称号（GUI 表示＆お祝い）**: 累計 5 回参加「お祭り好き」・1 位 3 回「イベント王」・全 4 種制覇「世界の探検家」。

---

## 3. ロックした判断（契約・互換性・安全制約）

1. **建築保護＆ゼロ残渣（最優先不変条件）**:
   - 流星ブロック・秘宝チェストは **必ず元々 `AIR` の 1 マスのみ** へ配置し、下のブロックが自然地表（`GRASS_BLOCK`/`DIRT`/`STONE`/`SAND`/`GRAVEL`/`SNOW_BLOCK`/`DEEPSLATE` 等）かつ半径 8m 以内にチェスト・看板・ベッド・額縁・建築系ブロックが密集していない場所のみを安全地点に選ぶ。
   - 設置した一時ブロック座標と一時エンティティ UUID はすべて SQLite `active_temp_objects` へ即時記録し、イベント終了時・`onDisable()`・**クラッシュ後再起動時の `onEnable()`** および `EntitiesLoadEvent` で 100% 原状復帰・掃討する。
2. **PDC 契約**:
   - 全イベントエンティティ/Display に scoreboard tag `fugu_events_owned` ＋ PDC `fugu_events:event_id` (STRING) ＋ `fugu_events:kind` (STRING) を付与し、他プラグインのエンティティやペットには絶対に触れない。
3. **レイド／他イベント非干渉**:
   - `world.getName().startsWith("fugu_raid")` のプレイヤー・ワールドは完全対象外。
   - 鉱石置き直し悪用防止（シルクタッチ設置ブロックの追跡セット＋`BlockPlaceEvent` 除外）。
4. **永続化**: `plugins/FuguEvents/events.db`（SQLite WAL、`synchronous=FULL`、起動時 `integrity_check`）。テーブル：`event_history`、`player_event_stats`、`player_prefs`、`active_temp_objects`（クラッシュ復旧掃除用）。
5. **GUI デザイン**: [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) 準拠（54 枠 `/event` GUI：進行中状況・次回タイマー・4 種ガイド・投票ボタン・通算ランキング・通知トグル、`#3F3F3F` タイトル、非ネオン）。
6. **コマンド設計**: プレイヤー向け `/event [status|hint|vote|rank|history|notify|help]`、OP 検証用 `/event admin <start <種別>|stop|cleanup|resetcd>`（`fugu.events.admin` `default: op`）。

---

## 4. 手順 / レーン分割

1. **事前準備**:
   - `fugu-coord.ps1 status` / `check-main-clean` 確認 → 専用 worktree（`wt-b186-events`, `feat/b186-world-events`）を作成し `fugu-coord.ps1 lane-register -Session ses-b186-events -Modules fugu-events -Batch B-186` を登録。
   - 着手前に §2 の開催間隔・報酬額・4 種イベント仕様をユーザーへ確認。
2. **Wave 1 — 基盤・安全地点サンプラー・一時オブジェクト原状復帰台帳**:
   - `fugu-events` モジュール雛形、`EventsDatabase`（SQLite WAL＋`active_temp_objects` クラッシュ復旧）、`SafeSpotSampler`（建築保護フィルタ）、`EventScheduler`（定期＋投票＋排他制御）。
3. **Wave 2 — 4 種イベント実装＆報酬決済**:
   - `MeteorShowerEvent`、`TreasureHuntEvent`（方角/距離ヒント＋秘宝チェスト）、`GoldenSlimeEvent`（非攻撃・分裂抑止・逃げ AI）、`HarvestFeverEvent`（置き直し防止）、`EventRewardService`（`CurrencyService`＋日次/イベント上限）。
4. **Wave 3 — BossBar・`/event` 54 枠 GUI・クラッシュ復旧掃討**:
   - ライブ BossBar 順位表示、`/event` 54 枠 GUI、`EntitiesLoadEvent` 孤立エンティティ掃討。
5. **Wave 4 — 単体テスト・独立パトロール・実機ライブ検証・Visual QA**:
   - `:fugu-events:test :fugu-events:jar --rerun-tasks --no-daemon` 全 PASS。
   - 独立コードパトロール（`P0:0 / P1:0`）。
   - ライブシナリオ `distribution/live-test/scenarios/b186-world-events.mjs` 新設＆空きスロットで **2-Bot 2 回連続 PASS**（4 種イベント全実行・流星採掘＆原状復帰・秘宝発見・黄金スライム捕獲＆終了時残留 0・置き直し鉱石非カウント・報酬付与・`/event` GUI・`fuguVia=0`）。
   - スクショ撮影＆独立マルチモーダル Visual QA PASS（流星光柱・秘宝チェスト・黄金スライム・BossBar・`/event` GUI・豆腐 0）。
6. **Wave 5 — `main` 統合＆片付け**:
   - `merge` リース取得 → `settings.gradle.kts` / `stage-prod-26.2.ps1` 反映 → `main` マージ → `STATUS.md` / `NEXT-CONTEXT.md` / 本計画書 `CLOSED` 更新 → マージ後 `:fugu-events:test` → リース解放・`lane-done`・worktree 片付け。

---

## 5. 完了条件

- [ ] `:fugu-events:test` 全スイート PASS（安全地点判定・建築保護・一時ブロック/エンティティ原状復帰・4 種スコア＆置き直し防止・報酬上限・SQLite 永続化）。
- [ ] 独立コードパトロール **PASS（P0: 0 / P1: 0）**（`docs/audits/YYYY-MM-DD-B-186-patrol.md`）。
- [ ] 実 Paper 2-Bot ライブテスト `b186-world-events` **2 回連続 PASS**（`fuguVia=0`、イベント終了後の残留エンティティ 0・一時ブロック 0）。
- [ ] 独立マルチモーダル Visual QA **PASS（P0: 0 / P1: 0）**（`docs/audits/YYYY-MM-DD-B-186-visual-qa.md` + 精選スクショ保存）。
- [ ] `docs/audits/YYYY-MM-DD-B-186-verification.md` 作成、`main` 統合＆後片付け完了。

---

## 6. 実装チャットへの依頼文（別セッション開始用コピペ）

```text
docs/batches/B-186-WORLD-EVENTS-METEOR-TREASURE-FEVER.md に従って B-186（fugu-events 新設：みんなで突発ワールドイベント 4 種）を進めてください。
最初に AGENTS.md の並列ルールに従い fugu-coord.ps1 status と check-main-clean を確認し、専用 worktree とレーン ses-b186-events を作成してください。
着手前に §2 の数値提案（開催間隔・制限時間・報酬額・個人上限）を確認し、OK が出たら実装→単体テスト→独立パトロール→空きスロットで実機 2-Bot ライブ 2 回連続 PASS→Visual QA PASS→main 統合まで完結させてください。
建築破壊ゼロ・終了時原状復帰 100%・他モジュール非接触・本番サーバー保護を厳守すること。
```

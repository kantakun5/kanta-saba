
**独立監査の別作業稿。V6凍結原本、提出者のPASS、既存承認欄を変更しない。この稿は合格・着工・運用承認を示さない。**
これは共有成分決定台帳の全文控え。B-243Aの独立な差分も、後続企画・実行権限に波及しない。
# B-243〜B-244＋後続企画 完全版マスタ決定台帳：全プラグイン成分抽出＆Modrinth 26.2 導入マップ

> **正本優先注記（2026-12-13 V6 改訂・21:55 確定同期）**: `B-243a` の確定機能数（`2+23=25`）・全契約・許可ファイル・状態遷移・試験表・ユーザー確定仕様（`Q-08` 旧案＋CD500ms、`Q-10` 両対応＋満杯足元ドロップ、`Q-11` 旧案ハサミ＋取出し自動可視復帰 ON、`Q-22` 保存点 1→**次回サーバー再起動 Stage A 完全静止照合で自動解禁一本化**→本人限定 `/chunkloader claim`、性能 5 指標、隔離 `java.exe`/`node.exe`［Job Object `ActiveProcessLimit=1`］非動的 WFP 既定遮断＋`ActiveStore` FW＋`hosts.sandbox`＋Node `--import sandbox-dns-guard.mjs`、パトロール `meta/muse-ember-1.1#max` 並列 3 体編成）は [B-243A-ENCHANT-AND-QOL-REBUILD.md](../batches/B-243A-ENCHANT-AND-QOL-REBUILD.md)（V6 改訂稿）が唯一の最優先正本。旧仮番 `B-245`（Fugu Life Reborn と重複）・`B-246`（料理 AI 3D と重複）はそれぞれ `TBD-AuctionPet`・`TBD-RealisticSurvival` へ改番済み。

- **確定日**: 2026-12-13（旧 1.21.8 全 80 件＋新規おすすめ＋追加 34 件の 1 件ずつ全成分仕分け完了）
- **作業ブランチ / worktree**: `feat/b243-legacy-plugins` (`wt-b243-legacy-plugins` / レーン `ses-b243-legacy-plugins`)
- **参照元**:
  - [2026-12-13-B-243-legacy-plugins-audit-and-links.md](2026-12-13-B-243-legacy-plugins-audit-and-links.md)
  - [2026-12-13-B-243-selected-scope-and-links.md](2026-12-13-B-243-selected-scope-and-links.md)
  - [2026-12-13-B-243-34-plugins-ingredients-breakdown.md](2026-12-13-B-243-34-plugins-ingredients-breakdown.md)
- **パトロール運用規律（ユーザー追加指示・全バッチ適用）**:
  - パトロールは対象バッチ／モジュール単位に分割し、複数体を並列で呼ぶ（1 体にリポジトリ全体や複数バッチをまとめて任せない）
  - 確認範囲は **変更ファイルと関連する設計書の節のみ** に限定し、毎回の全走査を禁止する
  - ルーチンの差分チェックは effort を落として呼び、`xhigh` は難所の再検査専用とする

---

## 1. 追加 34 件 成分抜き出し結果（全件記録）

| # | プラグイン | 採用した成分 | 除外した成分 | 実現方式 |
|---|---|---|---|---|
| 1 | **MyFurniture** | 既製3D家具277種／自由角度＆実形状当たり判定／座れる＆27枠収納／クリック連動ギミック／Blockbench取込 | なし | 外部 Paper 26.2 (`SCore` 同梱・`B-219` RP 整合検証) |
| 2 | **BigDoors** | 巨大可動門・跳ね橋／スライド扉・回転ドア／赤石・ボタン連動開閉 | なし | 外部 Paper 26.2 |
| 3 | **Swinging Lanterns** | 風で揺れるランタン・鎖／体当たり・矢・爆風物理リアクション同期 | なし | 外部 Paper 26.2 ＋ Fabric 26.2 セット |
| 4 | **Leash Fences** | フェンス間リード装飾／モブ不要の簡単着脱 | なし | 外部 Paper 26.2 |
| 5 | **Universal Cutter** | 石切台万能 1:1 加工／錆止め剥がし＆逆変換 | なし | 外部 Paper 26.2 |
| 6 | **No Build Limit** | **メインワールドごと Y=2032 開放** | 地下 Y<-64 拡張 | 外部 Paper 26.2（※不可逆のため検証スロット実測＋本番明示 OK・完全バックアップ必須） |
| 7 | **WE Selection Viewer** | パーティクル可視化／球・円柱・多角形／ツール持ち時自動表示 | なし | 26.2 代替: `WorldEditDisplay 2.8.1`（PacketEvents 活用）または `WESV 2.1.10` |
| 8 | **SignManager** | コマンド実行看板／PAPI リアルタイム自動更新／RGB 装飾＆壊さず行編集・ロック | なし | 外部 Paper 26.2（OP 限定・`FuguSignShop` 非干渉検証） |
| 9 | **BetterStructures** | 600+種構造物／モジュラー自動ダンジョン／ボス祠／探索トレジャー（Fugu 経済調整） | なし | 外部 Paper 26.2（`Chunky` 事前生成より前に導入） |
| 10 | **Realistic Survival** | **体温＆喉の渇き（料理連動）／アクセサリ専用枠（Baubles）／多彩な武器種／神話モブ＆氷炎属性鍛造** | **序盤ハードコア（素手伐採不可）** | **別バッチ `TBD-RealisticSurvival`（旧仮番 B-246 は料理 AI 3D と重複のため改番）で Fugu ネイティブ段階実装**（外部は 26.2 非対応＆全面競合） |
| 11 | **Voxy Server Side** | 数百チャンク超遠景 LOD 描画／数千ブロック先フレンド位置表示 | なし | 外部 Paper 26.2 ＋ Fabric `Voxy`＋`Sodium` |
| 12 | **LightningMod** | **雷雨時の落雷頻度アップのみ** | 全バイオーム落雷／スケルトン馬確率調整 | **`fugu-qol` ネイティブ再構築**（約 25 行） |
| 13 | **Stop Drop N Roll** | しゃがみ/回転で自力消火／煙パーティクル＆消火 SE | なし | **`fugu-qol` ネイティブ再構築**（約 40 行） |
| 14 | **No Enderman Grief** | エンダーマン持ち去り防止（全ワールド一律） | ワールド別切替 | **`fugu-qol` 統合（約 5 行）** または外部 Paper 26.2 |
| 15 | **Bigger Stack Size** | **建築・生活品 64 化／ポーション類スタック化／`unstackable` 命名救済** | **トーテム・エンチャ本・シュルカー** | 外部 Paper 26.2（`lib-5555ff` 同梱・`stackable.json` 厳格絞り込み） |
| 16 | **SimpleCarryOn** | **チェスト・かまど中身ごと運搬／動物・村人抱っこ＆積み上げ／フレンド抱っこ＆肩車** | **スポナー運搬** | 外部 Paper 26.2（Fugu 3D 施設/商人/ペット/`FuguSignShop`/スポナー除外設定） |
| 17 | **ChestSorter** | ワンアクション自動整頓／4 種ソート＆個人カスタマイズ | なし | 外部 Paper 26.2（Fugu カスタム GUI 非干渉検証） |
| 18 | **EnderVault** | エンチェス 27→54 枠段階拡張／オフライン管理閲覧 | なし | 26.2 代替: `Simple Enderchest 1.0.0` ＋ `Open Inventory 1.5.1` |
| 19 | **Sleep** | 少人数/割合スキップ／Time Warp 早送り／早送り中 tick 加速／ホットバー表示 | なし | 外部 Paper 26.2（`fugu-qol` の重複実装を削除） |
| 20 | **FarmAssistReboot** | 熟成作物自動再植／耕し自動種まき／個人 ON/OFF トグル | なし | 外部 Paper 26.2（`fugu-qol` から重複削除・`Jobs` 二重 XP 検証） |
| 21 | **Custom Breed Cooldown** | 動物繁殖 CD 短縮／村人繁殖 CD 短縮 | なし | 外部 Paper 26.2 |
| 22 | **Better Boat Movement** | ボート自動段差越え（Paper 単体動作）／手動ジャンプキー（Mod 併用） | なし | 外部 Paper 26.2 ＋ Fabric 26.2 セット |
| 23 | **Freecam (Fair Play)** | 健全フリーカメラ／サーバー側ルール強制ロック | なし | 外部 Paper 26.2 ＋ Fabric 26.2 セット |
| 24 | **NotEnoughGlints** | エンチャント 16 色カスタム／虹色グリント／板ガラス解除 | なし | 外部 Paper 26.2 ＋ Fabric 26.2（`B-219` RP・2048LV PDC 非破壊検証） |
| 25 | **No Locator Bar** | ロケーターバー非表示＆XP バー常時維持 | なし | Paper 26.2 標準 `/gamerule locatorBar false` 優先確認→不足時外部 JAR |
| 26 | **zAuctionHouse** | **一括出品（Bulk Selling）／検索・絞り込み・多通貨使い勝手** | 外部 JAR 本体（`FuguAuction` 重複） | **別バッチ `TBD-AuctionPet`（旧仮番 B-245 は Fugu Life Reborn と重複のため改番）で `FuguAuction` へ機能吸収** |
| 27 | **Transfer Pet** | **本と羽根ペンにフレンド名を書いて渡す RP 譲渡演出のみ** | コマンド譲渡・外部 JAR（DB 破損リスク） | **別バッチ `TBD-AuctionPet` で `fugu-player-ux` へ安全実装**（バニラ＋`B-201` ペット両対応） |
| 28 | **CollisionDisabler** | プレイヤー同士の押し出し無効化 | 外部 JAR | **導入済み `TAB` の `disable-collision: true` 設定のみ（JAR 不要）** |
| 29 | **ChunkLoader** | **設置型ローダー（1 人上限付き）／再起動後自動復元／燃料・コスト消費制限** | なし | **`fugu-qol` ネイティブ燃料式チャンクローダー**（外部版に燃料機能がないため自前が最適＆`Slumber` と整合） |
| 30 | **Slumber** | 無人時自動スリープ（`/tick freeze` 省エネ）／接続時即復帰 | なし | 外部 Paper 26.2（ログイン中のみ ChunkLoader 稼働・無人時は省エネ休止の運用） |
| 31 | **LagAssist** | **高速赤石クロック自動検知・停止／モブ過密リミッター＆合体／チャンク自動回収ホッパー／ドロップ定期掃除＆FPS 軽量化** | なし | 26.2 代替 4 本（`AntiRedstoneClock-Remastered` / `StackMob` / `Ultra Chunk Collector` / `ClearLaggEnhanced`）＋クライアント `Sodium` |
| 32 | **Open Inventory** | オフライン含む即時閲覧編集／履歴スナップショット復元／強制ドロップ・確認付きクリア | なし | 外部 Paper 26.2（`AxInventoryRestore` と履歴保存重複は設定で片方 OFF 推奨） |
| 33 | **LogBlock** | CoreProtect へ一本化＋**調査棒で叩いて履歴表示する操作感** | LogBlock JAR 本体 | `CoreProtect 25.0` に一本化＋`fugu-qol` で調査棒ラッパー補助（`Q-23` 機能数に含む・CoreProtect 任意依存） |
| 34 | **AdvancedReplay** | サーバー側録画＆視点切替・倍速リプレイ再生 | なし | 外部 Paper 26.2 ＋ `ProtocolLib` Dev Build（検証スロットで互換・TPS 負荷検証必須） |

---

## 2. 全体ロードマップ＆バッチ分割（並列パトロール前提）

| バッチ | 対象領域 | 内容 | 優先順位 |
|---|---|---|---|
| **`B-243a`** | 既存変更 13（`fugu-core-api`＋既存 12 提供者）＋新設 `fugu-qol` | **計 25 機能**＝エンチャント 2 機能（`BetterMending`/`AnvilUnlocker`）＋ QoL 23 機能（旧 1.21.8 再構築 18 機能 ＋ 追加抽出 5 機能：`LightningBoost`/`StopDropNRoll`/`NoEndermanGrief`/`FuelChunkLoader`/`InspectStickBridge`）。※確定仕様（`Q-08`/`Q-10`/`Q-11`/`Q-22` 含む）・全契約は `docs/batches/B-243A-ENCHANT-AND-QOL-REBUILD.md` V6 が正本 | **第 1 優先（V6 最終監査待ち）** |
| **`B-243b`** | `fugu-qol` 拡張 | `MultiMine`（ブロック破壊進捗永続化・フェード・複数人共同掘り／効率 AoE・VeinMiner 競合制御） | 第 2 優先 |
| **`B-243c`** | `distribution/` ＋検証隔離環境 | 外部 Paper 26.2 プラグイン **全 57 JAR**（現行更新 6 ＋ 新規運用 8 ＋ 旧引き継ぎ 17 ＋ 追加採用＆代替 26）の SHA-256 ピン留め・検証導入・競合検証＋`TAB` 設定更新 | 第 3 優先（`B-243a` と並行準備可） |
| **`B-243d`** | クライアント Fabric 26.2 パック設計 | クライアント追加 8 Mod（採用 5 ＋ 必須依存 3：`Sodium`/`YACL`/`FabricLanguageKotlin`）の検証クライアント統合（※`pins.json` 反映は本番明示 OK 時のみ） | `B-243c` 連携 |
| **`B-244`** | 新設 `fugu-cards` ＋ Companion UI | `FuguCards`（旧 `KokkoTradingCards` 2,522 行再構築・図鑑/パック開封 UI・ドロップ/売買連動） | Companion 他レーン合流後 |
| **`TBD-AuctionPet`** *(旧仮番 B-245 改番)* | `fugu-auction` ＋ `fugu-player-ux` | `FuguAuction` 強化（一括出品・検索/多通貨改善）＋ペット譲渡証書（本と羽根ペン RP 演出） | 既存安定後・正式採番 |
| **`TBD-RealisticSurvival`** *(旧仮番 B-246 改番)* | 新規/既存 RPG・生活モジュール群 | `Realistic Survival` 抽出 4 大成分：①体温＆喉の渇き（`B-185 料理` 連動）②アクセサリ専用枠（Baubles）③多彩な武器種 ④神話モブ＆氷炎属性鍛造 | `B-185`/`B-209` 合流後・正式採番 |

---

## 3. 確定 外部 Paper 26.2 プラグイン追加＆代替リンク一覧（今回追加分 26 JAR）

※前回確定 31 JAR（新規おすすめ 8 ＋ 旧 1.21.8 定番 12 ＋ 管理連携 5 ＋ 現行更新 6）は [2026-12-13-B-243-selected-scope-and-links.md](2026-12-13-B-243-selected-scope-and-links.md) に記載済み。以下は今回の 34 件仕分けで追加確定した 26 JAR（すべて 2026-12-13 Modrinth API 実測確認済み）。

| カテゴリ | プラグイン | 26.2 版 | ファイル名 | 備考・検証ポイント | リンク |
|---|---|---:|---|---|---|
| 家具 | **MyFurniture** | `1.26.12.8` | `MyFurniture-1.26.12.8.jar` | `B-219` 統合 RP 整合確認 | [Modrinth](https://modrinth.com/project/5bB2tTKm/version/E4ajjto6) |
| 家具依存 | **SCore** | `5.26.12.8` | `SCore-5.26.12.8.jar` | MyFurniture 必須依存 | [Modrinth](https://modrinth.com/project/score/version/ufYgQ07o) |
| 建築ギミック | **BigDoors** | `0.1.8.72` | `BigDoors.jar` | 巨大門・跳ね橋・スライド扉 | [Modrinth](https://modrinth.com/project/RKp8fKrT/version/kpyhYTxA) |
| 装飾物理 | **Swinging Lanterns** *(Paper)* | `1.0.1` | `swinginglanterns-paper-1.0.1.jar` | Fabric 版とセット運用 | [Modrinth](https://modrinth.com/project/3IOcW74j/version/F5D4RTtN) |
| 建築装飾 | **Leash Fences** | `v1.2.2+plugin` | `leash-fences-v1.2.2-paper.jar` | 超軽量・非競合 | [Modrinth](https://modrinth.com/project/z0s7xHgL/version/3uo2Nzy5) |
| 建築加工 | **Universal Cutter** | `v3.2.0+plugin` | `cutter-v3.2.0-paper.jar` | 石切台 1:1 ＆ Uncraft | [Modrinth](https://modrinth.com/project/SZIIbkwh/version/sksdnusv) |
| 建築上限 | **No Build Limit** | `v3.1.3+plugin` | `no-build-limit-v3.1.3-paper.jar` | **不可逆注意**：検証スロットで RAM/Voxy/地図実測必須 | [Modrinth](https://modrinth.com/project/MGG6LgeB/version/coTLAYgE) |
| WE 可視化 | **WorldEditDisplay** *(代替)* | `2.8.1` | `WorldEditDisplay-2.8.1-paper.jar` | 必須 `PacketEvents`（導入済）。代替: [WESV 2.1.10](https://modrinth.com/project/wesv/version/QJkYgQDu) | [Modrinth](https://modrinth.com/project/worldeditdisplay/version/G1wNenKi) |
| 看板 | **SignManager** | `1.0.1` | `SignManager-1.0.1.jar` | OP 限定・`FuguSignShop` 非干渉検証 | [Modrinth](https://modrinth.com/project/Y2CXVODw/version/QkTdWuj9) |
| 冒険生成 | **BetterStructures** | `2.7.17` | `BetterStructures.jar` | `Chunky` 事前生成前に配置・戦利品調整 | [Modrinth](https://modrinth.com/project/KYXglN2M/version/YSf9epa7) |
| 超遠景 | **Voxy Server Side** | `0.24.0` | `voxy-server-side-paper.jar` | Fabric `Voxy` とセット・帯域検証 | [Modrinth](https://modrinth.com/project/84zcagOb/version/YhPamMY9) |
| 共通依存 | **lib-5555ff** | `v1.4.1+plugin` | `lib-5555ff-v1.4.1-paper.jar` | `Bigger Stack Size` 必須＋5555ff 系 7 プラグイン共通 | [Modrinth](https://modrinth.com/project/Lr1LVAwO/version/eXu2I7pp) |
| スタック拡張 | **Bigger Stack Size** | `v2.8.0+plugin` | `bigger-stack-size-v2.8.0-paper.jar` | 建築/生活 64 化＋ポーション上限のみ許可（トーテム/エンチャ本/シュルカー除外） | [Modrinth](https://modrinth.com/project/sypq9eA6/version/Md1Va2Hx) |
| 運搬・肩車 | **SimpleCarryOn** | `1.0.2` | `SimpleCarryOn-1.0.2.jar` | Fugu 施設/商人/ペット/`FuguSignShop`/スポナー厳格除外 | [Modrinth](https://modrinth.com/project/7gLybykX/version/fUKw5vWX) |
| 自動整頓 | **ChestSorter** | `2.1.0-mc26.2` | `ChestSorter-2.1.0-MC26.2.jar` | Fugu カスタム GUI 非干渉検証 | [Modrinth](https://modrinth.com/project/EIZluDTM/version/7Vi6aIMh) |
| エンチェス拡張 | **Simple Enderchest** *(代替)* | `1.0.0` | `Enderchest-1.0.0.jar` | 27→54 枠段階拡張（旧 `EnderVault` 26.2 代替） | [Modrinth](https://modrinth.com/project/4XQvW4XB/version/SgKf7qqh) |
| 睡眠 | **Sleep** | `v4.5.1+plugin` | `sleep-v4.5.1-paper.jar` | Time Warp＋早送り中 tick 加速 | [Modrinth](https://modrinth.com/project/WTzuSu8P/version/N031woYg) |
| 農業 | **FarmAssistReboot** | `1.5.2` | `FarmAssistReboot-1.5.2.jar` | `Jobs` 二重 XP 非発生検証 | [Modrinth](https://modrinth.com/project/ZeuVjy7P/version/Ze889U4X) |
| 繁殖 | **Custom Breed Cooldown** | `v2.7.2+plugin` | `custom-breed-cooldown-v2.7.2-paper.jar` | 動物＆村人の繁殖 CD 短縮 | [Modrinth](https://modrinth.com/project/lp84nZzt/version/xmbwbi7g) |
| 移動 | **Better Boat Movement** *(Paper)* | `3.2.0-26.1+paper` | `better-boat-movement-3.2.0-26.1+paper.jar` | Paper 単体で自動段差越え動作 | [Modrinth](https://modrinth.com/project/wTfH1dkt/version/SG1DyMJk) |
| カメラ | **Freecam (Fair Play)** *(Paper)* | `2.0.0` | `legacyfreecam-paper-2.0.0.jar` | Fabric 版へ公平ルール強制 | [Modrinth](https://modrinth.com/project/tWqI1yhH/version/gH2NxG51) |
| 見た目 | **NotEnoughGlints** *(Paper)* | `1.5.51` | `NotEnoughGlints-1.5.51-mc26.2-Paper.jar` | `B-219` RP・2048LV PDC 非破壊検証 | [Modrinth](https://modrinth.com/project/RRCbhkMA/version/516CHVfU) |
| 省エネ | **Slumber** | `mc26.2-2.0.0` | `Slumber-2.0.0.jar` | 無人時 `/tick freeze` 休止・接続即復帰 | [Modrinth](https://modrinth.com/project/ksm6XRZ9/version/8VNqZydR) |
| 最適化① | **AntiRedstoneClock-Remastered** *(LagAssist 代替)* | `2.10.1` | `AntiRedstoneClock-Remastered-2.10.1.jar` | 高速赤石クロック自動検知・停止 | [Modrinth](https://modrinth.com/project/UWh9tyEa/version/3knc490n) |
| 最適化② | **StackMob** *(LagAssist 代替)* | `5.10.9` | `StackMob-5.10.9.jar` | モブ合体＆過密軽減（Fugu ペット/商人/レイド除外必須） | [Modrinth](https://modrinth.com/project/EqaioisK/version/AwpJJPq0) |
| 最適化③ | **Ultra Chunk Collector** *(LagAssist 代替)* | `3.0.0` | `UltraChunkCollector-3.0.0-Free.jar` | チャンク自動回収ホッパー（StackMob 対応） | [Modrinth](https://modrinth.com/project/H782T6vt/version/wRqm0lZH) |
| 最適化④ | **ClearLaggEnhanced** *(LagAssist 代替)* | `26.12.0` | `ClearLaggEnhanced-26.12.0.jar` | ドロップ定期掃除＆ラグ防止（重要アイテム除外） | [Modrinth](https://modrinth.com/project/KAaZvh09/version/L0SzOOPd) |
| 管理 | **Open Inventory** | `1.5.1` | `Open-inv-1.5.1.jar` | オフライン閲覧編集・履歴は AxInventoryRestore と重複調整 | [Modrinth](https://modrinth.com/project/CJ1sB5q4/version/ArAMvcKT) |
| リプレイ | **AdvancedReplay** | `1.8.20` | `Replay.jar` | 必須依存: [ProtocolLib Dev](https://ci.dmulloy2.net/job/ProtocolLib/lastSuccessfulBuild/)（26.2 互換＆負荷検証要） | [Modrinth](https://modrinth.com/project/QgPMZJP2/version/gzdb23Dz) |

※補足：
- **No Locator Bar** (`v2`, [Modrinth](https://modrinth.com/project/jcppeshF/version/L9HT3ezp)): Paper 26.2 標準 `/gamerule locatorBar false` で足りれば JAR 追加不要。
- **No Enderman Grief** (`v3.1.2`, [Modrinth](https://modrinth.com/project/ss02V75k/version/SNXJs8aB)): `fugu-qol` へ 5 行統合すれば JAR 数を削減可能。

---

## 4. 確定 クライアント Fabric 26.2 追加 Mod 一覧（8 Mod・`B-243d`）

※既存の `FuguCompanion` ＋ `fabric-api 0.156.0+26.2`（`pins.json` は本番明示 OK 時まで未編集）への追加構成：

| 区分 | Mod | Fabric 26.2 版 | ファイル名 | リンク |
|---|---|---:|---|---|
| 機能① | **Swinging Lanterns** | `26.2-2.1.3` | `swinginglanterns-fabric-26.2-2.1.3.jar` | [Modrinth](https://modrinth.com/project/3IOcW74j/version/amQceaOR) |
| 機能② | **Voxy** *(beta)* | `0.2.19-beta` | `voxy-0.2.19-beta.jar` | [Modrinth](https://modrinth.com/project/voxy/version/LzyXnE51) |
| 機能③ | **Better Boat Movement** | `3.2.0-26.1+fabric` | `better-boat-movement-3.2.0-26.1+fabric.jar` | [Modrinth](https://modrinth.com/project/wTfH1dkt/version/YP8ImbNX) |
| 機能④ | **Freecam (Fair Play)** | `2.0.0` | `legacyfreecam-fabric-2.0.0+mc26.2.jar` | [Modrinth](https://modrinth.com/project/tWqI1yhH/version/tW7bXP7o) |
| 機能⑤ | **NotEnoughGlints** | `1.5.5+Fabric+mod` | `NotEnoughGlints-1.5.5-mc26.2-Fabric.jar` | [Modrinth](https://modrinth.com/project/RRCbhkMA/version/NwmPfQRN) |
| 必須依存＆FPS軽量化 | **Sodium** | `mc26.2-0.9.4-fabric` | `sodium-fabric-0.9.4+mc26.2.jar` | [Modrinth](https://modrinth.com/project/AANobbMI/version/ptevCkYt) |
| 必須依存 | **YetAnotherConfigLib (YACL)** | `3.9.12+26.2-fabric` | `yet_another_config_lib_v3-3.9.12+26.2-fabric.jar` | [Modrinth](https://modrinth.com/project/1eAoo2KR/version/xfGPVxlw) |
| 必須依存 | **Fabric Language Kotlin** | `1.14.4+kotlin.2.5.0` | `fabric-language-kotlin-1.14.4+kotlin.2.5.0.jar` | [Modrinth](https://modrinth.com/project/Ha28R6CL/version/5gm6MHc3) |

---

## 5. `B-243a` 正式計画書起票前の最終数値確認（履歴メモ・確定済み）

> **確定済み（上書き済）**: 以下の項目はすべてユーザー確認を完了し、[B-243A-ENCHANT-AND-QOL-REBUILD.md](../batches/B-243A-ENCHANT-AND-QOL-REBUILD.md)（V5）へ確定値として反映済み。以下の旧質問案の数値（15%、5秒、石炭1時間等）へは戻さない。

1. **`BetterMending`**: 消費単位（旧 `20 XP/回 = 耐久40回復` / 満タンまで一括）
2. **`DurabilityAlert`**: 警告閾値（旧 `15%`）・新規プレイヤー初期 ON/OFF
3. **`Attollo` 互換エレベーター**: 対象ブロック（旧 `DAYLIGHT_DETECTOR` 維持 / 変更）
4. **`FuelChunkLoader`（`fugu-qol` 新設）**: 1人設置上限（案: `2 基`）・燃料アイテムと稼働時間（案: 石炭=1時間 / ダイヤ=12時間 / ブレイズロッド=4時間 等）
5. **`Bigger Stack Size` ポーション上限**: 案 `16`（戦闘バランス保護） vs `64`
6. **`CreeperRecover` / `DragonDmg` / `SnowballFight` / `LightningBoost` / `StopDropNRoll`**:
   - クリーパー修復遅延（案 `5秒`）
   - エンドラ討伐順位にふぐコイン報酬を付けるか（旧 OFF）
   - 雪合戦ダメージ（旧 OFF・カラー演出のみ）
   - 雷雨時の落雷倍率（案 `2.0x`）・しゃがみ消火の必要回数/確率（案 `3回しゃがみで確定消火`）

### 独立再読向け R1 追加対照（試験未実施）
- 親のAPPLYINGが0でも子支給表にDISPATCHINGが残る場合はクリーン停止を立てない。
- Q-22は非LODESTONEと完全に解釈された両所有痕跡の消失のANDを維持。片残り、異型、不明を隔離し回収権を解禁しない。
- 移行はバックアップ衝突、原本同時編集、原子置換後のreload失敗／不明を分離。実効値が確認できない限り追加機能OFF。
- 統合の完了状態、実装基線、独立監査出力のSHAを別票化し、提出V6の凍結SHAや当時の判定を書き換えない。
同梱の中心資料: [B-243A計画書の監査作業稿](../batches/B-243A-ENCHANT-AND-QOL-REBUILD.md)
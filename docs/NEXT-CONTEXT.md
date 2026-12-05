# NEXT-CONTEXT — いまの状態・やらないこと（2026-11-02）

更新: 2026-11-02  
対象: B-120 Hunter P1 まで実装・検証済み。B-121 Hunter P2 は計画確定（未着手）。  
役割: コンテキスト圧縮後の引き継ぎ。**このファイルだけ読めば、今の状態と「触らないこと」が分かる**。設計の詳細は各計画書へ。

---

## 0. 最初に読む順番

1. **このファイル**（今の状態、終わったこと、やらないこと）
2. `AGENTS.md`（禁止事項。§6 に再掲）
3. `docs/STATUS.md` の「いまここ」（正本。日付が新しいものを優先）
4. 着手するバッチの計画書（`docs/batches/`）。計画書を書いてから実装する
5. 触るモジュールのコード

ユーザーへの返事・質問・報告・計画書は日本語。ユーザーは英語を読まない。  
このファイルとログ・ユーザーの発言が食い違ったら、**ログとユーザーの最新発言を優先**し、このファイルを直す。

### エージェント

- 長い調査・下書き・レビューはサブエージェントに投げる。2026-10-22 時点では MiniMax M3.1 Flash（`opencode/minimax-m3.1-flash-free`）が使える。
- サブエージェントには読み取り専用の調査をさせ、ファイル編集は親が統合する（同時編集を避ける）。

---

## 1. 結論

- **B-120 Hunter P1 は実装・検証済み（2026-11-01）。** 自然湧きのイカれモブ強化、参加者分配、スキルアイテムの郵便フォールバックまで確認済み。2人分配は `fugubot1` 25コイン / `fugubot2` 24コインでPASS。本番未変更。コミット済み（0cecb8d）。詳細は [B-120](batches/B-120-MMO-HUNTER-P1.md)。
- **B-110 Hunt参加者ゲートは実装・検証済み（2026-11-01）。** 全オンラインseed・別ワールドへの強制テレポート・30秒在席だけの報酬を撤去。支援は使用点＋実効（実効×2）、基礎報酬はダメージ/支援必須。Mythic経路と22:00自動開始を削除し、`hunt.enabled` をkill switch化。3ボットの `hunt-participation` がPASS（場外は報酬なし、内側2人にコイン97/82、ダメージ/支援MVP）。ボス周りの死んだコードはボス深掘り用に残す。詳細は [B-110](batches/B-110-HUNT-GATE.md)。
- **B-111 は実装・検証済み（2026-11-01）。B-111bも2026-11-02にCLOSED。** Phase A evidenceを実DBのclaim結果（CLAIMED/FULFILLED、QUARANTINED/AVAILABLE）から生成し、固定文字列とskip時書き込みを廃止。TTL smokeはTTL 8秒を実際に待ち、`ASSET_EXPIRED`、期限後のread-token拒否、DELETEの`ASSET_DELETED`を2回連続PASS。`resetToTable("--all")`を全カタログ（BASE_TABLE 72＋CSV 1,434）へ修正。`:fugu-core-plugin:test` / `:fugu-core-paper:test` / `:fugu-core-api:test` PASS。FuguCoreのPaper jarは次回stage。詳細は [B-111](batches/B-111-EVIDENCE-DOCS.md) / [B-111b](batches/B-111b-CANONICAL-BOM.md)。
- **B-110b は CLOSED（2026-11-02）。** 村人・看板店の取引を reserve→capture→deliver に統一。capture前にアイテムを渡さず、失敗時は材料返却＋hold release。`shops.yml` は atomic保存＋`.bak`＋read-only＋破損退避。`tax` と `villager-integrity` が各2回連続PASS（看板店 buyer -100 / owner +98 / treasury +1 / sink +1、村人 ダイヤ −375 / バーター石炭64＋−247）。検証へ最終jarをステージ済み。詳細は [B-110b](batches/B-110b-TRADE-INTEGRITY.md)。深さは [B-110c](batches/B-110c-FIXED-TRADERS.md)。
- **B-110c-1 / B-110c-2 は実装・検証済み（2026-11-02、目視待ち）。** 固有トレーダー8人を `traders.yml` で定義し、`/fuguvillager spawn <id>` で設置。無敵・AIなし・永続、02:00 JST在庫リセット、固定ラインナップ。`trader-smoke` 2回連続PASS（食料品パン26.40、薬屋ポーション1,500.00）。Sonnet 5.5の仮テクスチャ8枚＋bbmodelを `distribution/spikes/villager-traders/` に作成し、検証BetterModelへ接続。`trader-all` で8人全員のモデル適用を確認。**実クライアントの目視待ち。** 詳細は [B-110c](batches/B-110c-FIXED-TRADERS.md)。
- **B-122 は CLOSED（2026-11-02）。** トレーダー進行。Core V13 `trader_player_state` / `trader_purchase_count`、`TraderStateService`、`DailyChallengeProgressService`。なじみ度はプレイヤー×トレーダーで永続化し、ティア 0/20/60/140/300、割引 0/2/4/6/8%、購入上限 1+ティア、`min-tier` 商品解放。納品は1日1回でコイン＋なじみ度＋ティア別アイテム報酬。デイリーに `deliver_items` / `trader_buy` / `trader_spend`。**品揃えは全トレーダー17〜24品（Tier0は8品以上）へ拡張済み。** 拡張後の `trader-progression` も2回連続PASSし、食料品GUI 20枠（Tier0解放10＋ロック10、Tier2解放18＋ロック2）・納品ボタン最終枠26を確認（Tier0 26.40→上限、Tier1 25.88・上限2、Tier2 なじみ度+10・金リンゴ・上限3）。詳細は [B-122](batches/B-122-TRADER-PROGRESSION.md)。
- **B-123 は CLOSED（2026-11-02）。** 固有トレーダーに売却タブ。GUI下段を購入/売却/納品の3タブにし、`traders.yml` の `buyback` にテーマ別の買取品目を定義。売却は Oracle × 80%、普通アイテムのみ、1クリック1個/Shift+クリック最大16個。売却1回でなじみ度 +1、1日5回まで（購入の +1 は維持）。売却コインは source reward、取引ログは `villager` / `sell`。`trader-progression` 2回連続PASS（売却タブ10品、小麦1.20/個、5回で評価上限、なじみ度72→77）。詳細は [B-123](batches/B-123-TRADER-SELL-TAB.md)。
- **B-124 は CLOSED（2026-11-02）。** 闇市のみ全アイテム買取。`blackmarket: buyback-all: true` で、闇市の売却タブはプレイヤーの普通アイテムをMaterialごとに表示（54枠）。他の7人はテーマ別 `buyback` を評価0から全件表示。売却は Oracle × 80%、評価 +1/日5回はB-123のまま。`trader-progression` 2回連続PASS（食料品Tier0の売却タブ10品、闇市で土4・腐った肉3・ダイヤ2、土0.16/個、評価1/20）。DBで `sell` 行と評価カウンタ1を確認。詳細は [B-124](batches/B-124-BLACKMARKET-SELL-ALL.md)。
- **B-110d-1 は CLOSED（2026-11-02）。** サーバーショップの検索・数量・価格内訳。`/shop search <語>`（Material名・日本語alias・カテゴリ名）、`/shop buy|sell <item> [qty]`（1〜2304）、商品loreに `Oracle → 買値×1.20 / 売値×0.80`。`config.yml` に `redstone` / `nether` / `end` カテゴリを追加し、`NETHER_QUARTZ` を `QUARTZ` に修正。`:fugu-server-shop:test` PASS、`server-shop-search` 2回連続PASS（ダイヤ検索・内訳、鉱石11品、3個購入1,350.00、2個売却600.00、0件検索）。詳細は [B-110d-1](batches/B-110d-1-SERVER-SHOP-SEARCH.md)。
- **B-110d-2 は CLOSED（2026-11-02）。** 看板店の公開一覧・検索・売り切れ通知。`/fugushop browse [page]`、`/fugushop search <語>`、`shops.yml` の `soldOutNotified`。販売=売り切れ、買取=買取枠満杯をオンライン即時／オフライン次ログインで通知。入荷でフラグ解除し、30秒ポーリングでは再通知しない。`sign-shop-browse` 2回連続PASS。詳細は [B-110d-2](batches/B-110d-2-SIGN-SHOP-BROWSE.md)。
- **B-095 は CLOSED。** サーバーが公開 URL を渡し、クライアントが受信するところまで実クライアントで確認済み。
- **B-096 は CLOSED（主要目的）。** チャットサムネの既定 200×72 GUI px、旧キー移行、設定キーは実装・テスト済み。ユーザーが大きくなったことと、プレビューが元画像全体を表示することを確認。
- **B-097 は CLOSED（ローカル・プレビュー）。** プレビューは元画像全体を表示。ローカル接続の upload は同一秒で完了。ユーザーが「かなり早くなった」「表示も改善された」と確認。
- **B-098 は主要目的 CLOSED。** 3.2MB→465KBの自動圧縮、`[画像]`行の即時表示、サムネ/プレビュー、Discord投稿を実クライアントで確認。1.5MB/2秒の厳密計測と東京HTTPSは任意。
- **B-099 は CLOSED（取得フォールバック）。** 死んだローカルGatewayから公開URLへの upload / サムネ / プレビューのフォールバックを実クライアントで確認。1.5MBの厳密計測と東京HTTPSは任意。
- **B-109c は CLOSED。** エンチャント付きのボート/トロッコ、チェスト付きの中身、サンゴ、落下砂、エンチャント土＋クワ、クラフトの合算（255超え・呪い）、食べ物/ポーションの常時エンチャントを実クライアントで確認済み（2026-10-29）。
- **B-109 / B-109b / B-109c はすべて CLOSED。B-110 / B-111 / B-111b / B-110b / B-110c-1 / B-110c-2 / B-110d-1 / B-110d-2 / B-122 / B-123 / B-124 も実装・検証済み（2026-11-02）。** 次は **B-130 P2**（マルチコア生成・バッチ配置）。**B-092 本番配備はユーザーの明示 OK 待ち。**
- **B-136 PoE 級 3 ツリー 458 ノード放射状ルーンツリー＋解放/装備分離＋魂ビルド刷新＋インベントリ横バフ/デバフ表示は検証・2-Bot ライブ・実クライアント Bot テスト＋目視監査まで完了（2026-12-04、PASS）。** 独立 360° フル放射状 3 ツリー（戦闘 85 / 生活 73 / 6 職各 50 ＝ 全 458 ノード・代償キーストーン 74 種）、3 本立て SP/XP（戦闘/生活/職別・個別無料リスペック）、解放 vs 装備分離（1 クリック切替・排他自動入替）、魂共通 MP 刷新（基礎 `+2/秒`＋命中/職行動＋魂 4 流派 `魂枯れの暴君`・`魂燃の過負荷`・`無限の魂泉`・`血魂転換`）、生活ルーン実働＆チャンク PDC 増殖対策、`CombatRuneTreeScreen` PoE 風キャンバス UI、`InventoryRuneBuffOverlay`（1.0x 鮮明日本語・金 `★`/緑 `+`/赤 `-`・ポーション/HUD 非衝突）まで完成。単体テスト **271/271 PASS**（`BOT_HITS=0`）、独立 Patrol 両系統 Round 2 PASS（Patrol A P0:0/P1:0・Patrol B P0:0/P1:0/P2:0）、2-Bot `combat-reborn-p6-runes` **2 回連続 PASS**＋`p5` 回帰 PASS、実クライアント `combat-p6` **2 回連続 PASS（6 枚撮影・`fuguErrors=0`）**＋`p5` 回帰 PASS、目視 Visual QA Round 3 **PASS（P0:0/P1:0/P2:0）**。検証 `26.2` 旧 JAR 退避済み、残留プロセス 0、本番未変更。次は **`B-137`（各職 16 スキル＝全 96 スキル＆ボス/精英ドロップ拡張）**。詳細は [B-136](batches/B-136-RUNE-TREE-SYSTEM.md) / [検証結果](audits/2026-12-04-B-136-verification.md)。
- **B-135 Fugu Combat Reborn Phase 5（全 6 戦闘職体制）＋ B-134b（ウルト全 UI 非表示＆MMO ドラッグ HUD 編集）は検証・2-Bot ライブ・実クライアント Bot テスト＋目視監査まで完了（2026-12-04、PASS）。** ハンター＋新規 5 職（ウォーリアー・メイジ［回復あり］・アサシン・プリースト・ネクロマンサー）の全 6 職・48 スキル・48 進化・96 モーション JSON（96/96 SHA-256 一致）・職別ロードアウト保存・死霊ミニオン隔離＆`FuguMobBridge` 連携・Paper 26.2 吸収バリアまで完成。単体テスト **265/265 PASS**（`botHits=0`）、独立パトロール両系統 PASS（Patrol A R2 P0:0/P1:0・Patrol B P0:0/P1:0）、Web Studio 全 96 クリップ PASS、2-Bot `combat-reborn-p5` **2 回連続 PASS**＋`p4` 回帰 PASS、実クライアント `combat-p5` **2 回連続 PASS（7 枚撮影・`fuguErrors=0`）**＋`p4` 回帰 PASS＋Sonnet 5.5 目視 QA **PASS（P0:0/P1:0）**。ユーザー帰宅後の手触り確認手順書: [USER-REAL-CLIENT-TEST-CHECKLIST.md](ops/USER-REAL-CLIENT-TEST-CHECKLIST.md)。本番未変更。詳細は [B-135](batches/B-135-COMBAT-REBORN-P5.md) / [検証結果](audits/2026-12-04-B-135-verification.md)。
- **B-134 Fugu Combat Reborn Phase 4 は検証・2-Bot マルチ同期・実クライアント Bot テスト＋目視監査まで完了（2026-12-04、PASS）。** ハンター全16クリップ 60fps JSON（16/16 SHA-256一致）、独立チャネル `fugu:combat_actor_motion_s2c`（`FCA1` v1、半径48mマルチ同期＋クライアント視覚ヒットストップ）、MC 26.2 3人称/1人称骨格 Mixin（SO(3)整合・特殊姿勢/左利き/オフハンド保護）、3D ワールド空間2層エミッシブ三日月武器軌跡＆5種専用ドットパーティクル（`CombatWorldVfxRenderer` + `pixel_trail.png`/`pixel_particle.png`）、実戦必殺カットイン統合、左下ボタンガイド 0.85x 調整。統一 Clean 単体テスト **347/347 PASS**（`docs/audits/2026-12-04-B-134-gradle-test.log`、`botHits=0`）、独立パトロール両系統 PASS（Patrol A P0:0/P1:0・Patrol B R2 P0:0/P1:0/P2:0）、Web Studio 全16クリップ PASS、2-Bot 検証ライブ `combat-reborn-p4` **2回連続 PASS**＋`combat-reborn-p3` 回帰 PASS、実クライアント `combat-p4` **2回連続 PASS**＋`combat-p3`/`combat-p1` 回帰 PASS＋Sonnet 5.5 目視 QA R2 **PASS（P0:0/P1:0）**（`docs/audits/2026-12-04-B-134-evidence-shots/real-client-p4/`）。次は **Phase 5（`B-135` 新規3職：ウォーリアー・メイジ・アサシン）**。本番未変更。詳細は [B-134](batches/B-134-COMBAT-REBORN-P4.md) / [検証結果](audits/2026-12-04-B-134-verification.md)。
- **B-133 Fugu Combat Reborn Phase 3 は検証・Web 3D Studio・実クライアント Bot テスト＋目視監査まで完了（2026-12-04、PASS）。** 単一ソース 60fps モーション＆VFX タイムライン JSON v1（4種、Web↔Java SHA-256 完全一致）、オフラインローカル Web 3D タイムラインビューア（`distribution/combat-studio/`・`distribution/scripts/combat-studio.ps1`・7視点・オニオンスキン・7トラック M/S・1Fコマ送り・スロー・A-Bループ・構造化指摘1クリックコピー）、`CameraShoulderMixin` 肩越し三人称カメラ（右/左肩滑らか補間・8コーナー壁めり込み防止・照準パララックス補正・メニュー肩距離操作）、独立チャネル `fugu:combat_motion_s2c`（`FCM1` v1）＋再起動不要 JSON ホットリロード＋`/combat studio`＋カットイン＆要所フレーム自動撮影。クリーン単体テスト **323/323 PASS**（`docs/audits/2026-12-04-B-133-gradle-test.log`、`FuguCompanion-0.1.6-S9.jar` 108エントリ中 bot 混入 0件）、独立パトロール両系統 PASS（Java Round 2 P0:0/P1:0/P2:0・Studio P0:0/P1:0）、Web Studio Playwright＆目視 QA PASS、検証ライブ `combat-reborn-p3` **2回連続 PASS（5/5）**＋回帰 PASS、実クライアント Bot `combat-p3` **2回連続 PASS（6/6）**＋`combat-p1` 回帰 PASS＋Sonnet 5.5 目視 QA PASS（`docs/audits/2026-12-04-B-133-evidence-shots/`）。次は **Phase 4（`B-134` ハンター鳴潮風 60fps 骨格モーション・専用ピクセルパーティクル・必殺カットイン本実装）**。本番未変更。詳細は [B-133](batches/B-133-COMBAT-REBORN-P3.md) / [検証結果](audits/2026-12-04-B-133-verification.md)。
- **B-132 Fugu Combat Reborn Phase 2 は検証・実クライアント Bot テスト＋目視監査まで完了（2026-12-04、PASS）。** `fugu-rpg` 攻撃ルーン(`ATK01–11`)＆生涯XP の無損失自動合体・委譲（二重適用ゼロ）、生活職スキル分離（戦闘モード中 `/js1` 遮断）、4系統29ノード統合強化ツリー（排他2択3箇所・キーストーン3種・4タブGUI・戦闘外無料リスペック）、スキル鍛冶拡張（ロック・一括分解・サブステ再抽選・レア昇格天井・エピックUlt鍛造）＆全8スキル進化完成（縛雷網・連環爆矢）、6属性/4反応/バイオームボーナス（ペナルティなし）/かかし反応計測、コンボマクロ（最大5枠・Companion `OPEN:MACRO`）、精英/ハントXP連動。クリーン単体テスト **292/292 PASS**（`docs/audits/2026-12-04-B-132-gradle-test.log`、`FuguCompanion-0.1.6-S9.jar` bot混入 0件）、独立パトロール Round 2 両系統 PASS（P0:0/P1:0）、検証ライブ `combat-reborn-p2` **3回連続 PASS（6/6）**＋既存回帰3本（`combat-reborn-p1` / `hunter-p2-forge` / `hunter-p1-fixes`）全 PASS、実 Minecraft 26.2 クライアント Bot **2回連続 PASS（7/7）**＋Sonnet 5.5 目視QA PASS（`docs/audits/2026-12-04-B-132-evidence-shots/`、P0:0/P1:0）。検証 `26.2\plugins\FuguRpg.jar` 旧版（18:26）は `26.2\plugin-backups\20261204-pre-b132\` に退避済み。次は **Phase 3（`B-133` Web 3D タイムラインビューア＆肩越しカメラ＆`/combat studio`）**。本番未変更。詳細は [B-132](batches/B-132-COMBAT-REBORN-P2.md) / [検証結果](audits/2026-12-04-B-132-verification.md)。
- **B-131 Fugu Combat Reborn Phase 1 は検証・実クライアント Bot テスト＋目視監査まで完了（2026-12-03、PASS）。** バグ17件修正・装備武器火力反映・死にステ6種実装・仮想ストレージ＆紙移行・Fortnite式2モード切替＆回避/重撃・通常インベントリ上辺戦闘タブ＆3D自スキン武器ポーズ・生活/戦闘FOV分離＆視点記憶・ブロック設置型かかし・60fps戦闘HUD。独立パトロール全 PASS、177/177 単体テスト PASS（`docs/audits/2026-12-03-B-131-gradle-test.log`）、サーバーライブ `combat-reborn-p1` 2回連続 PASS、さらに新設の実 Minecraft 26.2 Fabric クライアント自動テスト Bot（`distribution/scripts/real-client-test.ps1` + `:fugu-companion-fabric:runClientBot`）で実機バグ 2 件・UI 重なり 3 点を潰して **2 回連続 PASS（7/7）**＋実 OpenGL スクショ 5 枚（`docs/audits/2026-12-03-B-131-real-client-shots/`）目視監査 PASS。次は **Phase 2（`B-132` `fugu-rpg` 攻撃ルーン合体＋3系統大型パッシブツリー＋鍛冶拡張）**。本番未変更。詳細は [B-131](batches/B-131-COMBAT-REBORN-P1.md) / [検証結果](audits/2026-12-03-B-131-verification.md)。
- **B-130 P1 は CLOSED（2026-11-07）。** 3×4の12モジュール、入口→出口、ドア、出口マーカー、戦利品チェスト2個を実装。`raidmap-p1-layout` 2回連続PASS（seed=12345、modules=12、chests=2）。スクショ `20261107-132920-raidmap-p1-layout-shots/`。検証サーバーはP1入りで再起動（PID 14136）。詳細は [B-130](batches/B-130-MODULAR-RAID.md)。
- **B-121c は実装・検証済み（2026-11-07、GUI目視待ち）。** 狩人の証、Lv5強化、進化6種、`/skillforge` GUIを追加。`hunter-p2-forge` 2回連続PASS（証12→Lv5→連弩→連射100.0→54.4）。検証サーバーは新jarで再起動（PID 18856）。詳細は [B-121](batches/B-121-HUNTER-P2.md)。
- **B-130 P0 は CLOSED（2026-11-07）。** `fugu-raid`、ボイドワールド `fugu_raid`、16×16×4の仮モジュール2つ、日照センサーでジャンプ上／しゃがみ下を実装。`raidmap-p0-spike` 2回連続PASS、スクショ `20261107-130250-raidmap-p0-spike-shots/`。検証サーバーはFuguRaid入りで再起動（PID 18856）。詳細は [B-130](batches/B-130-MODULAR-RAID.md)。
- **B-121b は CLOSED（2026-11-07）。** 投網＋炸裂矢を追加し、通常7＋Ultで6枠から選ぶ形にした。`:fugu-combat:test` PASS、`hunter-p2-skills` 2回連続PASS（投網 health 91.7・拘束amp100・鈍足amp2、炸裂矢 83.4→77.2・周囲11.9・Fire51）。検証サーバーは新jarで再起動（PID 23864）。詳細は [B-121](batches/B-121-HUNTER-P2.md)。
- **B-121 Hunter P2 は B-121a/b CLOSED、B-121c 未着手。** 次は B-121c（狩人の証11証/スキル、Lv5、進化6種）。証はコインなし、分解でレアリティ別1〜4。詳細は [B-121](batches/B-121-HUNTER-P2.md)。
- **外部プレイヤーは同じ速さにならない。** ローカル短絡は loopback 接続のときだけ。外部は公開 playit URL 経由のまま。
- **B-092 の本番配備は、ユーザーの明示的な「本番へ載せてよい」OK 待ち。** それまで本番・playit・秘密・DB は触らない。
- **追加の jar 再差し替えはしない。** 0.1.6-S9 で主要な不満は解消済み。残りは任意確認。

---

## 2. いまの状態

最終確認時点（2026-11-02）。PID は再起動で変わるので、作業前に `Get-Process` で確認する。

| 項目 | 状態 |
|------|------|
| 検証サーバー | PID 14136 / `127.0.0.1:1123` / 起動中（2026-11-07 B-130 P1 / B-121c 最終jar） |
| FuguCombat | `0.1.0-COMBAT` / Hunter P1 + B-121a/b/c / 検証済み・GUI目視待ち |
| FuguRaid | `0.1.0-RAID` / B-130 P1 3×4レイアウト / 検証2回PASS |
| FuguRpg | `0.1.0-S8` / B-110 Hunt参加者ゲート・支援スコア / 検証済み |
| FuguServerShop | `0.1.0-SHOP` / B-110d-1 検索・数量・価格内訳 / 検証2回PASS |
| FuguSignShop | `0.1.0-S6F` / B-110d-2 公開一覧・売り切れ通知 / 検証2回PASS |
| FuguVillagerBridge | `0.1.0-VILLAGER` / B-110b capture後付与 / 検証2回PASS |
| FuguCore | B-111のPhase A/PricOracle修正とB-110bの `SettlementGuard` をPaper jarへ反映済み |
| MediaGateway | PID 2636 / `127.0.0.1:8787` / **production + secret file**（2026-10-25 B-108） |
| 公開 URL | `http://practically-terrier.tun.ply.gg:58136` → `127.0.0.1:8787` |
| `/health` | ローカル 18〜30ms / 公開（Asia）約0.5〜0.7秒 |
| インストール済み Companion | `FuguCompanion-0.1.6-S9.jar`（取得フォールバック、SHA256 `BDBB5E44ED2587B5627A22F15BA341FCC77C92CB1E83C38086F71BFDA948CEA1`）。旧 0.1.5 は `mods-backup` |
| Gateway | 新jarに更新済み（PID 9392、開発モード）。旧jarは `FuguMediaGateway-0.1.0-S9-before-b098.jar` |
| Paper plugin | 新jarを `26.2/plugins/FuguMediaBridge.jar` に差し替え、Paper再起動済み（`FuguMediaBridge enabled`）。旧jarは `plugin-backups` |
| jar の場所 | `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar` |
| ステージ用 | `C:\Users\12100f\Desktop\26.2\client-mods\FuguCompanion.jar` |
| 旧 jar | `mods-backup/FuguCompanion-0.1.5-S9-before-b099.jar` |
| ユーザー確認 | 「かなり早くなった」「表示も改善された」。プレビューは元画像全体（スクショ確認） |
| ローカル upload の実測 | 391,204 bytes、21:37:57、`UPLOAD_OK` が同一秒 |
| 外部の速さ | **ローカルと同じではない**（§3） |
| 本番 | 未変更。B-092 は OK 待ち |

### 確認済み

- B-120: Hunter P1 の1〜3, 5〜8 をユーザーが確認。2人分配は `fugubot1` 25コイン / `fugubot2` 24コインでPASS。Core DBにも2人分の `combat:crazy:...:coins` がCOMMITTED。
- B-120: スキルアイテムはインベントリ優先。満杯時はCore郵便に入り、`/fugu claim` でPDC付きのまま受け取れる。
- プレビューが元画像全体を表示し、左上だけを拡大しない。
- ローカル接続で `media routing localServer=true`、`media upload gateway=http://127.0.0.1:8787`、`media thumb fetch gateway=http://127.0.0.1:8787`、`media preview fetch gateway=http://127.0.0.1:8787`。
- `media config received gateway=<公開URL>` はローカルでも出る。**これは正常**。ローカル選択は `media routing` / `media upload` 側で判断する。
- `media.properties` の `gateway=` は `http://127.0.0.1:8787` のまま。サーバーから書き換えられていない。

### 未確認・既知の制限

- B-111: Phase A evidence は実DBのclaim結果から生成（CLAIMED/FULFILLED、QUARANTINED/AVAILABLE）。TTL smoke はTTL 8秒待ちで2回連続PASS。`resetToTable("--all")` は全カタログに修正。`FuguCore` のPaper jarはB-110bのstageで反映済み。
- B-111: B-111b（test-harness統合テスト、`deploymentId` canonical BOM hash）は2026-11-02にCLOSED。`deploymentId` はサーバーBOMの64桁hex。詳細は [B-111b](batches/B-111b-CANONICAL-BOM.md)。
- B-111b: `distribution/manifests/platform-s0-s3.json` は現行FuguCore hashに固定済み（`ba1ed6aa...`）。FuguCore.jarが変わったらmanifestを再生成する。controller/configのcanonical ID切替はB-092で行う。
- B-110b: capture失敗のライブ注入は未実施。`SettlementGuard` の単体テストとコード経路で確認。reserve後・capture前にサーバーが落ちると、メモリ上の予約アイテムは失われる（永続ジャーナルはB-110c以降）。
- B-110b: `tax.mjs` はプラグインenable行が出るまで最大30秒待つよう修正。従来は起動直後に判定して落ちることがあった。
- B-110c: 名前・価格・在庫は仮。`traders.yml` で変更できる。検証サーバーでは8人ともBetterModelの仮モデルを適用済み。
- B-110c: 02:00 JSTの自動リセットは日付キーの単体テストまで。ライブでは `/fuguvillager restock` の即時リセットを確認した。
- B-110c-2: テクスチャ・bbmodelは仮。`distribution/spikes/villager-traders/` と検証サーバーの `plugins/bettermodel/models/` にあり、本番未投入。実クライアントの目視（大きさ・向き・当たり判定・取引GUI）はまだ。
- B-122: 評価・納品・購入上限は検証済み。デイリーの新目標は個人プールの単体テストまで。当日の既存割当が旧プールのため、ライブでは次回の日付割当から入る。
- B-122: `/fuguvillager repadd <player> <trader> <points>` と `/fuguvillager represet <player> <trader>` は管理・テスト用。評価ポイントを直接足せる／消せるため、本番ではOPのみ。
- B-123: 売却評価は1日5回まで（トレーダーごと）。売却は普通アイテムのみで、エンチャント・ポーション・中身入りコンテナは買取しない。売却価格はOracle × 80%。買取品目は `traders.yml` の `buyback` で変更できる。
- B-124: 闇市だけ `blackmarket: buyback-all: true` で全普通アイテム買取。他の7人はテーマ別 `buyback` を評価0から全件表示。
- B-110d-1: `/shop search <語>` / `/shop buy|sell <item> [qty]`。日本語aliasは `ShopSearch` の内蔵表。カテゴリは `config.yml` の `categories` で追加できる。既存の `NETHER_QUARTZ` は `QUARTZ` に修正済み。
- B-110d-2: `/fugushop browse [page]` / `/fugushop search <語>`。売り切れ通知は `shops.yml` の `soldOutNotified`。オンラインは即時、オフラインは次ログイン。入荷で解除。
- B-110: `-Stage` はGradleの `Note: Some input files use or override a deprecated API.` を外側のPowerShellがエラー扱いして止まる。検証はビルド済み `FuguRpg.jar` を直接コピーした。stageのGradle stderrマージを修正（次回の `-Stage` で確認）。
- B-110: 本番の `hunt.min-players` は4へ変更する（B-092時）。検証は1。
- B-110: ボス周りの死んだコード（`incomingMultiplier` / `hardened` / `HARDEN_TAG` / `stanceSeconds` / `SCAR` / `RIPPLE` など）は意図的に残している。ボス深掘り時に実装/削除を決める。
- B-120: LevelledMobsが `/elite spawn` のテスト個体のHP+50%を後から上書きする（30/30 → 47/47）。自然湧きは処理順が異なる可能性。今回は保留。
- B-120: クリエイティブ／スペクテイターは仕様で報酬対象外。テストはサバイバルで行う。
- B-120: 2人分配のスキル12%は個人抽選のため、今回の1回では確定していない。コイン分配は確認済み。
- B-096 の追加目視: 設定変更（例 240×90）、GUI スケール変更、`inlineThumbnails=false`、行間・幅変更時の二重/縮小。**低優先度。今は再起動してまでやらない。**
- B-097 の取得側フォールバック: B-099 で upload だけでなく、サムネ/プレビュー取得もローカル→公開 URL の再試行を実装済み。HTTP拒否やトークンエラーは再試行しない。
- 送信からサムネ表示まで「厳密に2秒以内」のストップウォッチ計測はしていない。ユーザー体感と同一秒の `UPLOAD_OK` まで。
- Discord の `[画像]` 行は webhook 完了後に出る。送信直後に出す分離は未実装。

---

## 3. 外部プレイヤーも同じ速さ？（重要）

**同じではない。**

- ローカル短絡は、`Minecraft.getCurrentServer().ip` が loopback（`127.0.0.1` / `localhost` / `::1`）のときだけ有効。同じ LAN の `192.168.x.x` も対象外。
- 外部プレイヤーはサーバーが渡す公開 playit URL を使う。upload もサムネ/プレビュー取得も公開トンネル経由なので、画像サイズに比例して遅い。
- プレビューの**表示品質**（元画像全体・縦横比維持）はクライアント描画の修正なので、外部プレイヤーにも効く。
- 2026-10-22 の Mumbai 時代の目安: 公開トンネルは約 88〜129 KB/s。391KB で約4.5秒、1.5MB で約17〜18秒。これに token 取得や Discord webhook が乗る。
- 2026-10-23: 既存の `practically-terrier.tun.ply.gg` を Asia に変更。ホスト名・ポート `58136` は変わらず、A レコードだけ `209.25.142.16`（Singapore）に変わった。ping 78ms、`/health` 200、同じ562KB PNGの upload は **2.73秒（約206KB/s）**。Mumbai 時代の 4.37秒より約1.6倍速い。サーバー設定は旧URLのままでよい。実クライアントを `192.168.11.12:1123`（`localServer=false`）で入れて 468,605 bytes の画像が成功、`UPLOAD_OK` 約3秒、Discord OK 約2秒後、サムネ取得 00:30:23。6MB 画像は2MB上限超過で `SocketException`。preflight サイズ検査が必要。
- 2026-10-22 の実測（歴史）: ゲーム用は Tokyo1（`data_center_id 16`）11〜18ms、媒体用は Mumbai2（`data_center_id 28`）140ms、Asia は Singapore1（`data_center_id 18`）90ms。直接 upload は約40Mbps、媒体は約0.7Mbps。回線ではなく媒体トンネルの経路が濃厚。詳細と実験順は [B-098](batches/B-098-MEDIA-EXTERNAL-SPEED.md)。
- 2MB 上限 + upload timeout 20秒は、公開トンネルでは超えうる。外部の大きい画像は失敗する可能性がある。

### 外部を速くするなら（B-098 で計画済み・実装前）

| 案 | 効果 | 実装量 | リスク |
|----|------|--------|--------|
| Gateway にサムネ用 `?maxEdge=320` 程度の小サイズ endpoint を足す | 高い。サムネ取得が数分の1になる。プレビューはフルサイズのまま | 中 | Gateway の変更・キャッシュ・テストが必要 |
| `[画像]` 行を Discord webhook 完了から切り離す | 体感が大きい。送信直後にチャットへ出る | 小 | Discord の順序・失敗表示の設計変更 |
| クライアントで upload 前に縮小・再圧縮 | 中〜高。通信量が減る | 中 | 画質低下、GIF/透過の扱い、ユーザーの期待値 |
| keep-alive / token 再利用 | 小。往復を1回減らす | 小 | 効果は限定的 |

**推奨:** 外部高速化は「サムネ endpoint」+「`[画像]` 行の分離」を B-098 として計画してから実装。今は ad hoc に Gateway やプロトコルを触らない。

---

## 4. もうやらなくていいこと

- **B-111のPhase A evidence / TTL smoke / resetToTable。** 実結果化・TTL待ち・全カタログ修正済み。戻さない。
- **B-110の全オンラインseed / 別ワールドcontain / 30秒在席報酬。** 撤去済み。戻さない。
- **B-110のMythic経路 / 22:00自動開始 / HuntEncounterCommand。** 削除済み。戻さない（Mythic YAMLは参考として残す）。
- **B-120の専用ボス／2フェーズ／ボスバー／40×40アリーナ。** 撤去済み。自然湧きイカれモブ＋参加者分配で確定。再設計しない。
- **B-120の基本動作（スキル、ソウル、CD、パッシブ、GUI、郵便）。** ユーザー確認済み。再調査しない。
- **B-095 の再調査。** 公開 URL の送信・受信・upload は確認済み。`media config received` の再送順をやり直さない。
- **プレビューの10引数 `blit` の再調査。** 原因は特定済み。`PreviewLayout` + 12引数 `blit` で元画像全体を渡す形に固定。サムネ設定と分離済み。
- **ローカル接続の18秒探し。** loopback のローカル Gateway 短絡で解決済み。公開 URL の遅さをローカルの不具合として追わない。
- **B-096 の既定サイズ変更。** 200×72 GUI px、`inlineThumbWidthPx` / `inlineThumbHeightPx` は完了。旧 `inlineThumbHeightLines=4` は実ファイルに残っていてよい（新高さキーが無いときだけ 72px として読む。新キー 72 が優先）。既定を再変更しない。
- **`RESERVED_ROWS` 方式の再設計。** スペーサー作成時の行数を保存し、描画時に `blockFull` で再分割しない形で修正済み。新しい見た目の不具合が出るまで触らない。
- **0.1.4 後に足した未ビルドの診断ログ。** インストール済み jar とソースを合わせるため外した。再ビルドは不要。
- **B-096 の追加目視（設定変更・GUIスケール・OFF・行間）。** 主要目的は達成。今は再起動・jar 差し替えをしてまでやらない。必要になったときだけ追加確認する。
- **「サムネの設定がプレビューに影響している」という説。** 原因ではなかった。再調査しない。
- **B-098 の圧縮・`[画像]`行・サムネ。** 0.1.6-S9 で実装・実クライアント確認済み。3.2MB→465KB、`[画像]`即時、サムネ/プレビュー表示。再設計しない。
- **Mumbai → Asia のトンネル変更。** `practically-terrier` は Asia で動作確認済み。ホスト名・ポートは変わっていない。Mumbaiに戻さない。
- **B-099 の取得フォールバック。** ローカルGatewayの接続拒否/タイムアウト時だけ公開URLへ再試行する形で実装・確認済み。HTTP拒否やトークンエラーは再試行しない。再設計しない。

---

## 5. いまはやらないこと

1. **本番 `C:\Users\12100f\Desktop\26.2 - コピー` を触らない。** B-092 の明示 OK があるまで、配備・jar 差し替え・設定変更をしない。
2. **playit トンネル、公開 URL、Gateway の本番起動を変えない。** 検証中の公開 URL はそのまま。
3. **B-092 を勝手に進めない。** `distribution/client-installer/pins.json` はまだ `0.1.0-S9` / `FuguCompanion-0.1.0-S9.jar`。B-092 の OK 後に `FuguCompanion-0.1.6-S9.jar` へ更新する。
4. **外部高速化を思いつきで再変更しない。** [B-098](batches/B-098-MEDIA-EXTERNAL-SPEED.md) の主要目的（圧縮・`[画像]`行・サムネ）は完了。HTTPS東京や1.5MBの厳密計測は任意で、必要になったときだけ新しい計画を書く。
5. **プロトコル/握手を変えない。** 握手の mod 版 `0.1.0`、`fugu:media_offer` v1、`fugu:media_config` v1 は固定。
6. **`media.properties` の `gateway=` を公開 URL に書き換えない。** ローカル短絡の設定は `127.0.0.1:8787` のまま。サーバーからも書き換えない。
7. **B-096 の見た目を再調整しない。** サムネの大きさ・行数・幅はユーザー確認済み。デザイン領域にも踏み込まない。
8. **ゲーム起動中に jar を差し替えない。** 差し替えはゲーム終了後、旧 jar を `mods-backup` に退避してから。
9. **秘密・DB・プレイヤーデータを触らない。** キー、webhook URL、`*.secret`、`secrets/`、`ai-worker/` の中身を読まない・出さない・コミットしない。
10. **作業途中で勝手にコミットしない。** バッチ完了時など、ユーザーの指示があるときにコミットする。その場合も `distribution/resourcepack/FuguGachaTickets.zip` を毎回外す。
11. **B-120のLevelledMobsテスト個体のHP上書きを今は直さない。** テスト湧きだけの問題として保留。必要になったら `MobPostLevelEvent` で再適用する計画を書く。
12. **広いテストを走らせない。** 触ったモジュールだけ。既知の環境依存失敗2件はこの環境のワールド前提。
13. **B-110のボス周りの死んだコードを今は消さない。** ボス深掘りで実装/削除を決める。
14. **B-111bは2026-11-02にCLOSED。** test-harness統合テストと `deploymentId` canonical BOM hashは実装・検証済み。

---

## 6. 触ってはいけないもの

- 本番: `C:\Users\12100f\Desktop\26.2 - コピー`
- プレイヤー DB、`playerdata`、`bags.yml` のコピー・上書き
- 秘密: キー、webhook URL、`*.secret`、`secrets/`、`ai-worker/`
- ボット: `fugubot1`〜`fugubot3` 以外
- デザイン: 見た目、`docs/design/` の文言表、サイト、素材
- プロトコル: 握手 `0.1.0`、`fugu:media_offer` v1、`fugu:media_config` v1
- コミット対象: `distribution/resourcepack/FuguGachaTickets.zip` を含めない

---

## 7. 検証とログの読み方

### 場所

- クライアントログ: `%APPDATA%\.minecraft\logs\latest.log`
- インストール済み jar: `%APPDATA%\.minecraft\mods\FuguCompanion-0.1.6-S9.jar`
- 検証用ステージ: `C:\Users\12100f\Desktop\26.2\client-mods\FuguCompanion.jar`
- B-095 の証拠: `distribution/spikes/evidence/live-test/20261022-211529-b095-client/`
- 検証サーバー: `127.0.0.1:1123`、Gateway: `127.0.0.1:8787`

### ローカル接続で見る行

- `media config received gateway=http://practically-terrier.tun.ply.gg:58136`
- `media routing localServer=true localGateway=http://127.0.0.1:8787`
- `media upload gateway=http://127.0.0.1:8787`
- `media thumb fetch gateway=http://127.0.0.1:8787`
- `media preview fetch gateway=http://127.0.0.1:8787`
- `UPLOAD_OK`（upload と同一秒ならローカル短絡が効いている）

`media config received` が公開 URL でも異常ではない。**ローカル判定は `media routing` と実際の `media upload` / `fetch` の gateway で見る。**

### リモート接続で見る行

- `media routing localServer=false`
- `media upload gateway=http://practically-terrier.tun.ply.gg:58136`
- 取得も公開 URL。ローカル短絡は使われない。

### ビルド

- `JAVA_HOME=C:\fugu-work\tools\jdk-25`
- `GRADLE_USER_HOME=C:\gradle-home-fugu`
- リポジトリ根の `gradlew.bat` で、触ったモジュールの `test` と `build` だけ
- 出力は `C:\Users\12100f\AppData\Local\Temp\fugu-build\...`
- テストの既知失敗: `PlayerdataPathsTest.liveWorldFolderUsesModernLayoutWhenPresent`、`PhaseAClaimOrchestrationEvidenceTest.writesClaimedAndNosaveEvidence`（環境依存）

---

## 8. 未コミット・注意

- HEAD は `7596c9e`。B-095/B-096/B-097/B-098 のコード・テスト・docs が未コミット。`AGENTS.md` と新しい docs（`NEXT-CONTEXT.md`、HANDOFF、B-095〜098）は未追跡。`STATUS.md` や `VISUAL-CHECKS.md` などは追跡済みで modified。
- `distribution/resourcepack/FuguGachaTickets.zip` は modified のまま。コミット時に必ず外す。
- 0.1.6-S9 は `ImageCompress` / 取得フォールバック等を入れてビルドし、インストール済み jar とソースは同じビルド。0.1.4 時代の未ビルド診断ログの不一致は解消済み。
- `distribution/client-installer/pins.json` は `0.1.0-S9` / `FuguCompanion-0.1.0-S9.jar` のまま。B-092 の OK 後に `FuguCompanion-0.1.6-S9.jar` へ更新する。今は触らない。
- 本番は未変更。B-092 の OK が出るまで、本番のファイル・playit・Gateway を触らない。
- ゲームが起動中なら jar を差し替えない。ユーザーに閉じてもらう。

---

## 9. 次にやるなら

### A. 外部プレイヤーも速くしたい（B-098 / B-099）

計画書: [B-098](batches/B-098-MEDIA-EXTERNAL-SPEED.md) / [B-099](batches/B-099-MEDIA-FETCH-FALLBACK.md)。

1. **現状**: `practically-terrier.tun.ply.gg` は Asia（Singapore、`209.25.142.16`）。3.2MB→465KB、upload約3秒、`[画像]`即時、サムネ/プレビュー、Discordまで確認済み。
2. **実装・実クライアント確認済み（0.1.6-S9）**: 2MB超のpreflight/PNG・JPEG圧縮、`[画像]`行の即時表示、`maxEdge=512` サムネ、Gatewayの413、取得側の公開URLフォールバック。GatewayはPID 14464、PaperはPID 7316。
3. **残り（任意）**: 1.5MB画像の5秒/391KB 2秒の厳密計測、東京HTTPS + Caddy、GIF/WebPの2MB超の扱い。GIF/WebPはアニメ・透過を壊さないため今回は拒否。
4. **東京**: UDPのJapanはHTTPを運べないので使わない。東京必須ならHTTPS + Caddy（`.playit.plus` ドメインはPremiumに3個含まれる）。Asia + 圧縮後の実測で判断する。

### B. 本番へ載せる（B-092）

ユーザーが明示的に OK したときだけ。`docs/batches/B-092-PROD-DEPLOY.md` の順番どおり。pins / installer manifest / patchnotes の更新、本番 Gateway、目視確認まで。**`companion-required=true` は configuration-phase hello 実装まで使わない（当面 false）**。B-107 の release gate は CLOSED。stage は本番が起動中なら止まり、`artifacts.lock.json` と preflight が通ってから書き換える。既存 `FuguCore/config.yml` は保持される。

### C. 本番前の総点検（B-100）

棚卸し結果: [2026-10-24-module-review.md](audits/2026-10-24-module-review.md)。  
修正済み: ガチャ二重付与、ステージのMobBridge/Companionビルド漏れ、`companion-required=true` の全員キック危険、core claim/playerdata、media forget/Gateway body上限、bags/lotアトミック保存、soundboard/hunt/chat summary、plugin.yml版。  
検証環境に新jarを反映し、Paper PID 7316 / Gateway PID 14464 で再起動済み（`Done`、`companionRequired=false`、エラーなし）。`/menu` に `/craftlevel`（作業台レベル）と `/soundboard`（サウンドボード）を追加し、FuguCommandHub.jar も反映済み。Paper Brigadier コマンドは `Bukkit.getPluginCommand` で見えないため、プラグインが有効なら表示するよう `HubGui` も修正。B-101 の MVP として、Discord の音を Ogg にしてリソースパックで配る仕組み（`custom-pack`、`/soundboard reload`、`/soundboard importdiscord`）も実装。**2026-10-24 ユーザーが実クライアントで「アヒル」を鳴らし、実ギルド24音の取り込み・割り当て・再生まで確認。B-101 は CLOSED**。パックは 524,870 bytes、24 Ogg、公開 URL は 200。第2ラウンド cleanup として、極上/宝箱の保存失敗 fail-closed、preflight の camelCase、hunt の boss-scale/hint、RTP/鏡の実額文言、未使用依存の整理を実施。DiscordSRV もトークン修正後に再接続。**B-102** で価格オラクルを1,434アイテムに拡張（`distribution/prices/oracle-base.csv`、`PriceOracleCore` のCSVシード）。検証DBは **1,435行**、既存72件の価格は維持。看板ORACLE店の価格表示を実クライアントで確認し、**B-102 は CLOSED**。**B-103** でHUD残高を5秒キャッシュ＋非同期取得に変更（`companion-hud-balance-cache-ms: 5000`）。Paper PID 6008。実クライアントで確認し、**B-103 は CLOSED**。**B-105** で浅い実装を6本のサブエージェントで棚卸し。**B-106** でP0 3件（Trade SETTLING cancel / link-required fail-open / LevelledMobs本番）を修正し、Paper PID 7316 で反映。**B-107** で B-092 release gate を実装（stage の停止ガード、Core config 保持、`artifacts.lock.json` 検証、`PreflightMain` による実 manifest + staged jar の preflight、`live-test -Stage` の prune 修正）。temp target で stage/preflight を実走し、実検証サーバーの preflight も PASS。**B-107 は CLOSED**。**B-108** でセキュリティを強化（`/v1/token` の grant/secret 認証、`AssetStore` quota、`/media complete` の所有者確認、`/media forget` の順序、`/fuguai` の op 限定、auto-apply 既定 off + dual approve、proposal TTL/replay、PriceOracle の部分適用防止、Discord snowflake 非表示）。`security-smoke.ps1` 42 checks PASS、公開 playit でも無認証 `/v1/token` 401 と grant 経由 upload を確認。実クライアントで**サムネイルとクリックプレビューを確認**し、**B-108 は CLOSED**。**B-109** で同期DBと表示を修正（`/menu` の mailbox 非同期キャッシュ、`PriceOracle.getQuote` のメモリキャッシュ、DailyChallenge の日次キャッシュ + 1秒合算 flush、税/デスキープ/ログイン/極上/再抽選/HUD の設定値・scale 対応、Soundboard の45音ページング、釣りチケットの絶対確率表示）。`./gradlew test` 成功、`security-smoke.ps1` 42 PASS。検証サーバーに反映済みで、**GUI の実クライアント目視待ち**。次: B-110 コンテンツ、B-111 証拠/docs。B-092 本番配備はユーザーの明示 OK 待ち。

### D. 何もしない

今の 0.1.6-S9 のまま維持する。追加目視はユーザーが「そこも見たい」と言ったときだけ。

---

## 10. 参照ファイル（最小限）

- [AGENTS.md](../AGENTS.md) — 禁止事項の要約
- [OPENCODE-HANDOFF.md](OPENCODE-HANDOFF.md) — 分担・決まり・目標
- [STATUS.md](STATUS.md) — 進捗の正本
- [B-095](batches/B-095-MEDIA-GATEWAY-AUTO.md) — 公開 URL の受け渡し
- [B-096](batches/B-096-MEDIA-THUMB-SIZE.md) — サムネの大きさ
- [B-097](batches/B-097-MEDIA-PREVIEW-PERF.md) — プレビューとローカル短絡
- [B-098](batches/B-098-MEDIA-EXTERNAL-SPEED.md) — 外部プレイヤーの速度（主要目的 CLOSED）
- [B-099](batches/B-099-MEDIA-FETCH-FALLBACK.md) — 取得側の公開URLフォールバック（CLOSED）
- [B-100](batches/B-100-PRE-PROD-CLEANUP.md) — 本番前の総点検（実装中）
- [B-101](batches/B-101-DISCORD-SOUNDBOARD.md) — Discord サウンドボード連携（方針決定待ち）
- [モジュール棚卸し](audits/2026-10-24-module-review.md) — P0/P1/P2 の一覧
- [B-092](batches/B-092-PROD-DEPLOY.md) — 本番配備（OK 待ち）
- [VISUAL-CHECKS.md](ops/VISUAL-CHECKS.md) — 目視手順
- [MEDIA-GATEWAY-PLAYIT.md](ops/MEDIA-GATEWAY-PLAYIT.md) — 公開 URL の運用

---

## 11. このファイルの更新ルール

- 状態が変わったら、まずこのファイルの「結論」「いまの状態」「やらないこと」を直す。
- 詳細な設計・履歴は各バッチ計画書に書き、ここには結論とリンクだけ残す。
- 日付が古い場合は `docs/STATUS.md` と実際のログを優先する。
- ユーザーの目視結果は「確認済み」と「未確認」を分けて書く。推測を確認済みにしない。

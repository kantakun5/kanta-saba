# B-304: 冒険者広場 — 専用チュートリアル・拠点ワールド `fugu_hub` 自動構築 ＋ 全7章トリガー施設網羅

- **作成日**: 2026-12-20
- **状態**: `CLOSED`（2026-12-21 `CLOSED PASS` — 全完了条件 #1〜#5 達成、設定既定 `plaza.enabled: false`）
- **ブランチ / Worktree / レーン**: `feat/b304-adventure-hub-plaza` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\wt-b304-adventure-hub-plaza` / `ses_d6f8cf36bffeMCD6XRPPL5dyvH`
- **基準 `main`**: `7e027be4`（初回提出時 `08ee7d90` から `B-271`・`B-296`・`B-302`・`B-305`・`B-307`・`B-308`・`B-309`・`B-310`・`B-312`・`B-243d-2` を fast-forward 取込済み）
- **技術設計正本**: [docs/audits/2026-12-20-B-304-adventure-hub-plaza-design.md](../audits/2026-12-20-B-304-adventure-hub-plaza-design.md)
- **計画パトロール＆Dot文書監査記録**: [docs/audits/2026-12-20-B-304-plan-patrol.md](../audits/2026-12-20-B-304-plan-patrol.md)
- **参照**: [B-239](B-239-NAVIGATION-WAVE-D-INTERACTION-AND-ONBOARDING.md) / [B-287](B-287-ADVENTURE-GUIDE.md) / [B-312](B-312-NAVIGATION-WAVE-A-FINISH.md) / [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md) / [ENVIRONMENTS-AND-RELEASE-FLOW.md](../ops/ENVIRONMENTS-AND-RELEASE-FLOW.md) / [LIVE-TEST.md](../ops/LIVE-TEST.md) / [VISUAL-CHECKS.md](../ops/VISUAL-CHECKS.md)

---

## 1. 状態・承認境界

- **現在状態**: Dot静的文書監査（受付 `f13a808f78f781fca73702186e6d12ee576216d6f0000836a3ddfe67c66a5e0d`、`final-r3/verdict.md`）の P1/P2・R1〜R3 是正事項を設計正本へ反映済み。全12モジュールの実装＆単体テスト、異種混成独立パトロール、`slot-3` 2-Bot ライブ＆既存回帰、実クライアント OpenGL＆独立 Visual QA、検証記録監査まで完了し、Stage 1 の全完了条件 #1〜#5 を `CLOSED PASS` で達成済み（設定既定 `plaza.enabled: false`）。
- **有効化・環境境界（Dot R1〜R3 反映）**:
  1. **設定既定 OFF**: `FuguPlayerUx` `config.yml` の既定値は `plaza.enabled: false`（および `plaza.trial-kit.enabled: true`, `plaza.regen-practice.enabled: true` は `plaza.enabled` 配下でのみ有効）。JAR 配備のみではワールド生成・ブロック変更・GameRule変更・SPIシード・`/menu` の `/hub` 動作変更を一切起こさない。
  2. **専用所有証明（同名非信頼）**: ワールド作成前の不存在確認と専用所有記録 `plaza-ownership.yml`（`world-uid`, `world-name`, `blueprint-generation`, `config-generation`）が一致した場合のみ建築・GameRule・SPIシード・入場を許可する。既存の同名未知ワールドや世代不一致・部分状態は無変更で Fail-Closed 停止する。
  3. **移動・後方互換・無効化時の安全退出**: `plaza` 実効無効時（既定OFF・所有未確認・ストア破損停止時）は `/hub` は従来の `/menu` へフォールバック委譲し、`/menu`・`/kasegi`・`/guide`・Companion `AdventureGuideScreen` の広場ボタンは非表示／停止表示に縮退する。無効化・ロールバック後に `fugu_hub` 座標で再ログイン・残留したプレイヤーは確認済み帰還先またはメインワールド安全スポーンへ安全退出させる。
  4. **再生資源と通常報酬経路の完全分離**: 広場内の再生資源22箇所は `EventPriority.LOWEST` で常に `BlockBreakEvent` をキャンセルし、外部 `Jobs`・`FuguLife` 採掘報酬・ドロップ・トースト偽装を一切発火させない（上限3回の耐久予約付き視覚練習のみ。権威的な `ch3/life` 達成は東街区釣り堀の実釣 `ANGLER` `ACCEPTED` または通常ワールドで行う）。
  5. **練習キット耐久状態機械（不明時再支給禁止）**: `NONE -> PENDING(opId) -> CLAIMED(opId)`（引渡し前事前検査不成立のみ `CERTAIN_UNDELIVERED`、引渡し中例外・読戻し失敗等の結果不明は `PENDING`/`UNKNOWN_HALTED` 保持で自動再支給しない）。地面ドロップなし、切断カーソル退避＋通常ワールド死亡時 `getItemsToKeep()` 保持、6層経済・変換遮断を適用する。
  6. **9商人・公共設備・牧場の所有安全**: 他ワールド active 商人は常に保護し、自動再バインドや近隣未知エンティティ掃除・未ロード時の誤失効（`revoke`）を禁止する。チャンクロード確認＋所有PDC照合が成立した個体のみ再利用・契約切り離し補充を行う。

---

## 2. ゴール / 非ゴール

### ゴール
1. **専用ワールド `fugu_hub` の所有証明付き自動構築・完全保護（`fugu-player-ux`）**:
   - `plaza.enabled: true` かつ不存在確認（または `plaza-ownership.yml` の `world-uid`・`blueprint-generation` 一致確認）時のみ、空虚チャンクジェネレータ＋純Java建築設計図 `PlazaBlueprint` により中央ロビー（支給台・報酬/郵便ポストキオスク・帰還/初期スポーンゲート・`/rtp` 案内板）＋北（最大9商人商店街・オークション・株）＋東（公共調理台全6種・釣り堀・3秒再生練習資源22箇所・作業台/かまど/燻製器/醸造台/2×2禁断の錬金炉/鍛造金床）＋西（公共訓練かかし×3体・職業/ハント/レイド出発案内台）＋南（公共3Dラウンジ卓全7種・コイントス・ガチャ・JB・物理3区画分離ペット契約体験牧場）を構築する。
   - 広場内の建築破壊/設置（OPであっても通常破壊は既定拒否、空の大鍋＋焚き火含む）・爆発・ピストン・落下ブロック・火災・バケツ・スポーンエッグ・エンダーパール越壁・モブ自然湧き・PvP・落下/空腹ダメージ・畑踏み荒らし・金床劣化を全面防止し、空虚救出3点セット（Move / Teleport・Join / VOIDダメージ無効）を備える。
2. **全公共設備の所有UID照合付きランタイム＆Visual冪等シード（SPI連携 `fugu-core-api` / `fugu-villager-bridge` / `fugu-cooking` / `fugu-lounge` / `fugu-potions`）**:
   - 全 SPI spec に `worldUid` と `blueprintGeneration` を含め、ロード済み所有ワールド一致を必須条件とする。
   - **北街区9商人**: Core `ACTIVE` かつ `principalHandle != null` かつ対象屋台チャンクがロード済みのときのみ処理。別ワールド active は保護スキップ、広場 active はチャンク内生存確認で `bind` せず `applyLoaded` 再利用（未ロードや曖昧状態での `revoke`・未知村人掃除は禁止）、正本未登録確定時のみ排他下で所有PDC付きスポーン→`bind`→`syncAllToCore` を1回実行する。
   - **東街区調理台全6種（`CAULDRON` 含む）・禁断の錬金炉・南街区ラウンジ卓全7種**: DB保存＋ランタイムマップ/`blockIndex` 登録・2×2 `BARRIER` 敷設（`findByFootprint` 冪等）・点火 `CAMPFIRE`＋`WATER_CAULDRON(level=3)`・`spawnVisuals` を一貫実行し、`PLAZA_SYSTEM_OWNER` 所有により一般プレイヤーの回収・撤去・変更を拒否する。
   - **西街区訓練かかし×3体**: `fugu-combat` 無変更で `EntitiesLoadEvent`＋5秒周期監視により `TAG_DUMMY`＋`TAG_STUDIO_DUMMY` かかしを維持（台帳非汚染）。
   - **南街区ペット牧場**: 物理分離3区画（アレイ囲い×2・ウーパールーパー池×1・熱帯魚水槽×1）。所有スロットPDC・`persistent=true`・`setInvulnerable(true)`・アレイ `setCanDuplicate(false)` を付与し、チャンクロード中に追跡個体がプレイヤー契約確定（PDC所有者確定）したときのみスロット切り離し＋1体補充を行う（未ロード・不明時は補充しない）。
3. **手ぶら体験（生涯1回練習キット耐久引渡し＋報酬分離型3秒再生練習）**:
   - `PlazaStore` は破損原本保持＋`.corrupt-<epochMs>.bak` 保全コピー＋`.halted` ラッチで再起動後も永続 Fail-Closed 停止し、同一ディレクトリ `ATOMIC_MOVE`＋読戻し世代照合のみで更新する（非原子的代替・メインスレッド fallback 書込み禁止）。
   - 練習キット7スタックは耐久 `PENDING(opId)` 書込み読戻し後にメインスレッドで同一接続・広場在席・空き7枠を再確認して支給し、結果不明時は再支給しない。6層保護（Table B 全商人/闇市/納品、`fugu-trade` `TradeItemRules`＋`BagSoftDep`、`fugu-auction`、`fugu-sign-shop`、`fugu-enchant-bridge` `ForgeEligibility`、`TrialKitProtectionListener` 加工全枠/醸造/かまど/バンドル/非スニークアレイ/切断カーソル/死亡 `getItemsToKeep()`＋料理全経路・FUGU/バニラ両ポーションへのタグ伝播）を実施する。
4. **`/hub` 切替・実効可用性連動UI＆後方互換**:
   - `PlazaAvailabilitySpi` と `PlayerCommandSendEvent`（`plaza` ルートコマンド公開制御）により、広場実効有効かつ `fugu.plaza.use` 保持時のみ `/guide` スロット50・Companion `AdventureGuideScreen` `hubButton`（`FGS1` ワイヤ不変・サーバー受理前の画面強制閉鎖なし・`360×226` ヒント非重複・`280×200` 自動退避）・`/menu` `adventure_hub`（`88 -> 89` 件、正直な「最大9商人・体験設備と出発案内」表記）・`/kasegi` WALK カードを有効化する。広場 OFF 時は `/hub` は従来の `/menu` を開く。
5. **品質ゲート＆実機証拠**:
   - 変更全12モジュール単体テスト PASS、異種混成4体独立コードパトロール `P0=0/P1=0`、隔離スロット（`slot-3`/`slot-2`）での 2-Bot ライブ `b304-adventure-hub-plaza`（既定OFF互換確認＋有効化後 2 Run 独立合成fixture検証＋`b287`/`b239`/`b135-menu-hub` 回帰）PASS、実クライアント OpenGL `adventure-hub-plaza -RequireCompanion` 2回連続 PASS＋スクリーンショット証跡保存＋独立 Visual QA `P0=0/P1=0`。

### 非ゴール
- 初回ログイン時の強制ワープや未達成プレイヤーの行動制限・機能ロック。
- 既存 `B-239` / `B-287` の報酬額・実績キー・既存経済数値/税率/確率の変更。
- `fugu:guide_s2c`（`FGS1` v1）ワイヤフォーマットの変更。
- 本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・実ベータ環境（`C:\Users\12100f\Desktop\26.2 beta`）・`distribution/client-installer/pins.json`・本番プレイヤーDB・`secrets/`・人OP名5名の接触、および作業ブランチ上での `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 編集。

---

## 3. ロックした判断（Dot R1〜R3 監査反映済み安全契約）

1. **既定OFF＆所有証明ゲート**: `plaza.enabled` 既定は `false`。有効化時も `plaza-ownership.yml`（作成前不存在証明＋`world-uid`＋`blueprint-generation`）が一致しないワールドには一切変更を加えない。
2. **任意コマンド実行・自動外部発火禁止**: キオスク・案内台・GUIボタンはサーバー固定 enum のみを参照し、`/rtp` 出発案内板は料金・CD案内のみを行って無断ワールド遷移や自動課金コマンド発火を行わない。
3. **移動の直前再確認と無効化時安全退出**: 詠唱開始・60 tick完了・`PlazaStore` 保存完了後の効果直前の3時点で同一 `opId`・同一接続 epoch・非移動・無被弾・非交戦・制限ワールド外・行先所有UID・権限を再確認する。無効化後に `fugu_hub` に残ったプレイヤーは Join/監視時に確認済み安全地点へ退避させる。
4. **原本保持型永続化（再起動跨ぎ停止）**: `plaza.yml` 不正時は原本を削除・移動せずその場に残し `.corrupt-<epochMs>.bak` 保全コピーと `.halted` ラッチを作成して再起動後も停止を維持する。書込みは同一ディレクトリ `ATOMIC_MOVE`＋読戻し照合のみとし、結果不明の練習キットは自動再支給しない。
5. **再生資源の報酬リスナー非通過**: 再生資源の破壊は `LOWEST` で常にキャンセルし、一般の破壊報酬経路（外部 `Jobs` / `FuguLife`）へは一切流さない。
6. **未知エンティティ非掃除・既存権威保護**: 商人も牧場個体もチャンク未ロードを消失扱いせず、近隣未知個体の掃除や既存 active 登録の自動 `revoke`・別ワールド強制再バインドを行わない。
7. **4段階リリース規律遵守**: 検証は予約キュー経由の隔離検証スロット（`slot-3` / `slot-2`）および完了時設定 SHA-256 バイト復元で実施し、`Desktop\26.2 beta`・`Desktop\26.2 - コピー`・`pins.json` には一切触れない。

---

## 4. 手順 / レーン分割（B-304 内ファイル完全非重複・自己検証禁止）

`opencode-go/muse-ember-1.1#max` サブエージェントへ以下の2段階・完全非重複レーンで実装を委譲する（実装担当による `gradlew` 自己検証は禁止し、ステージ境界で指揮官が単体テスト一式を実行、完了後に異種混成4体独立パトロールを実施する）。

### Stage 1（基盤契約＆純粋設計図・原本保持ストア：並列2レーン）
1. **Lane A1（共有SPI契約＆Table B 保護キー：`fugu-core-api`）**:
   - `dev.fugu.api.plaza.*`（`AdventurePlazaConstants`, `PlazaAvailabilitySpi`, `PlazaTraderSeeder`, `PlazaCookingSeeder`［`CAULDRON` 含む6種］, `PlazaLoungeSeeder`, `PlazaPotionSeeder` — 全 spec に `worldUid` / `blueprintGeneration` 必須）
   - `EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM`（Table B `PREEXISTING_PROTECTED_KEYS`）＋`EquipmentProtectionPolicyTest`＋`AdventurePlazaApiTest`
2. **Lane C1（純Java設計図・ワールド所有証明・原本保持ストア・空虚生成：`fugu-player-ux` 基盤4クラス）**:
   - `PlazaBlueprint.java`（全施設・3区画分離牧場・4m離隔調理台6基・郵便ポスト含むキオスク座標定義）
   - `PlazaOwnershipStore.java`（作成前不存在確認・`world-uid`/`blueprint-generation` 原子記録・不一致停止）
   - `PlazaStore.java`（原本保持＋`.corrupt-<epochMs>.bak`＋`.halted` ラッチ・`ATOMIC_MOVE`＋読戻し照合・キット `NONE/PENDING/CLAIMED/CERTAIN_UNDELIVERED/UNKNOWN_HALTED`・練習試行耐久予約）
   - `PlazaVoidGenerator.java` ＋ 単体テスト（`PlazaBlueprintTest`, `PlazaOwnershipStoreTest`, `PlazaStorePreservationTest`）

### Stage 2（全モジュール実装：並列6レーン）
3. **Lane A2（4経済/鍛造モジュールの練習キット保護）**:
   - `fugu-trade`（`TradeItemRules.java`＋`BagSoftDep.java`＋`TradeLogicTest`）
   - `fugu-auction`（`AuctionHouseItemInspector.java`＋単体テスト）
   - `fugu-sign-shop`（`ShopItemRules.java`［必要時 `ShopPurchaseService.java` fallback］＋単体テスト）
   - `fugu-enchant-bridge`（`ForgeEligibility.java`＋単体テスト）
4. **Lane B1（商人＆ラウンジ公共設備シードSPI：2モジュール）**:
   - `fugu-villager-bridge`（`PlazaTraderSeederImpl.java`：Core `principalHandle`・チャンクロード確認・所有PDC・未知個体非掃除・曖昧時停止、`FuguVillagerBridgePlugin.java` 登録＋単体テスト）
   - `fugu-lounge`（`PlazaLoungeSeederImpl.java`：7種 `origin` 整合・`blockIndex`・`spawnVisuals`、`LoungeInstallationManager.java` / `FuguLoungePlugin.java`＋単体テスト）
5. **Lane B2（料理＆ポーション公共設備シードSPI＋試作タグ伝播：2モジュール）**:
   - `fugu-cooking`（`PlazaCookingSeederImpl.java`：6種ランタイム＆Visual＆大鍋/焚き火設置・練習食材2種、`FuguCookingPlugin.java`、全調理マネージャ＋燻製保留経路の `fugu:trial_kit_item` 完成品伝播＋単体テスト）
   - `fugu-potions`（`PlazaPotionSeederImpl.java`：`findByFootprint` 冪等・2×2 `BARRIER`・Visual、`FuguPotionsPlugin.java`、`AlchemyCauldronManager.java`＆`AlchemyCompanionBridge.java` 練習空き瓶認識＋FUGU/バニラ両完成ポーションへのタグ伝播＋単体テスト）
6. **Lane C2（冒険者広場ランタイム・コントローラ・保護・コマンド配線：`fugu-player-ux`）**:
   - `PlazaWorldService`, `PlazaTeleportService`（3時点再照合・Move/Damage即時中断・広場内限定 `/hub back`・ペット同伴・無効時安全退出）, `PlazaTrialKit`（耐久 `PENDING` 二相引渡し）, `PlazaRegenResourceController`（`LOWEST` 常時キャンセル練習）, `PlazaDummyController`, `PlazaPetRanchController`（スロットPDC・契約確認後補充）, `PlazaKioskService`, `PlazaProtectionListener`, `TrialKitProtectionListener`（全枠加工/醸造/かまど/バンドル/非スニークアレイ/切断カーソル/死亡 `getItemsToKeep()`）, `PlazaSeederCoordinator`, `PlazaCommand`（OFF時 `/hub`→`/menu` 委譲、`PlayerCommandSendEvent` `plaza` 公開制御）, `FuguPlayerUxPlugin.java` / `plugin.yml` / `config.yml`（既定 `plaza.enabled: false`）＋ランタイム単体テスト一式。
7. **Lane D（ガイド・Companion画面・`/menu`・`/kasegi` 実効可用性連動導線＆案内docs）**:
   - `GuideChestGui.java`＋`guide/` 単体テスト（`PlazaAvailabilitySpi`／実効有効＋権限連動スロット50・再検証・クリック音・非イタリック）
   - `fugu-companion-fabric` `GuideUiLayout.java`・`AdventureGuideScreen.java`・`GuideUiLayoutTest.java`（Brigadier `plaza` 能力確認時かつ `innerW >= 304` のみ `hubButton` 表示・強制閉鎖なし・`renderFooterHint` 非重複）
   - `fugu-command-hub` `plugin.yml`（`menu` から `hub` 別名撤去）・`HubCatalog.java`（`88 -> 89` 件、`adventure` `8 -> 9` 件、正直な最大9商人・出発案内表記）・`HubGui.java`（`PlazaAvailabilitySpi` 可視連動）・`EarningGuideCatalog.java` / `EarningGuideGui.java`（WALK スロット39追加＋実効有効連動）・関連テスト4本
   - `docs/player/01-basics.md`・`docs/player/02-commands.md`・`docs/ops/COMMAND-HUB-SMOKE.md`
8. **Lane E（検証シナリオ・実機撮影ハーネス）**:
   - `distribution/live-test/scenarios/b304-adventure-hub-plaza.mjs`（既定OFF時の `/hub`→`/menu` 互換確認＋有効化後の独立合成fixture 2 Run 検証＋終了時設定復元確認）
   - `fugu-companion-fabric/src/clientBot/.../AdventureHubPlazaBotScenario.java`・`FuguClientBotMod.java`・`distribution/scripts/real-client-test.ps1`

---

## 5. 完了条件

1. **単体テスト・ビルド**: 変更全12モジュールの `:test` 全実行 PASS（既知環境依存2件がある場合は個別理由を明記）、`compileClientJava` / `compileClientBotJava` / 全対象 JAR ビルド PASS、`BOT_HITS=0` / `JIJ_BOT_HITS=0`。候補SHA束縛ログを `docs/audits/2026-12-20-B-304-unit-tests.log` に保存。
2. **独立コードパトロール（異種混成4体並列）**: `opencode-go/muse-ember-1.1#max` ×3 ＋ `opencode-go/subq-savant-1.4-free#max` ×1（新規セッション・Read-Only・対象モジュール分割）で `P0=0 / P1=0`。記録: `docs/audits/2026-12-20-B-304-patrol.md`。
3. **隔離 2-Bot ライブ検証 `b304-adventure-hub-plaza`**: `fugu-coord.ps1 reserve` 予約キュー経由（`slot-3`/`slot-2`）で **2回連続 PASS（`fuguVia=0`）**＋スロット設定 SHA-256 復元一致。既定OFF互換確認と、有効化時の独立合成fixture 2 Run による設計§2の各体験実証項目（期待ID・初期状態・実イベント観測・Run 1/2 裁定）および既存 `b287` / `b239` / `b135-menu-hub` 回帰 PASS を記録（案内のみの項目・未測項目は合格数へ水増しせず正直に分離記録）。
4. **隔離実クライアント OpenGL 検証 `adventure-hub-plaza -RequireCompanion`**: **2回連続 PASS（`fuguErrors=0`）**＋全街区・ガイド直通ボタン（ヒント非重複）・`/menu` 枠のスクリーンショット証拠を `docs/audits/2026-12-20-B-304-evidence/` に保存＋独立 Visual QA（`gemini-4-neon`）`P0=0 / P1=0`。
5. **記録・統合境界**: 検証結果と未測区分を `docs/audits/2026-12-20-B-304-verification.md` に記録。本番・実ベータ（`Desktop\26.2 beta`）・`pins.json`・本番DB・`secrets/`・人OP名5名は完全非接触。

---

## 6. 完了・検証証跡サマリ（2026-12-21 CLOSED PASS）

- **main 統合コミット**: `e7da0c52`（作業ブランチ `4faf6478`）
- **検証記録**: [docs/audits/2026-12-20-B-304-verification.md](../audits/2026-12-20-B-304-verification.md)
- **Visual QA 記録**: [docs/audits/2026-12-20-B-304-visual-qa.md](../audits/2026-12-20-B-304-visual-qa.md)
- **コードパトロール記録**: [docs/audits/2026-12-20-B-304-patrol.md](../audits/2026-12-20-B-304-patrol.md)
- **単体テスト束縛ログ**: [docs/audits/2026-12-20-B-304-unit-tests.log](../audits/2026-12-20-B-304-unit-tests.log)（変更全12モジュール合計 `427 suites / 3,691 tests / failures 0 / errors 0 / skipped 11`）
- **証跡ディレクトリ**: [docs/audits/2026-12-20-B-304-evidence/](../audits/2026-12-20-B-304-evidence/)（2-Bot ライブ Phase 0／Run 1 `fresh`／Run 2 `persisted`・回帰3本・実クライアント Run 1／Run 2 レポート・スクリーンショット全10枚）

完了要点:

1. **単体テスト・ビルド**: 変更全12モジュール PASS、`FuguCompanion-0.1.6-S9.jar` の `BOT_HITS=0` / `JIJ_BOT_HITS=0` を確認。
2. **独立パトロール**: Round 1 の指摘を Fix-1〜Fix-4 で是正し、Round 2 異種混成4体全員 PASS、Round 3 最終差分（`R3班A`〜`R3班I2`）も全班 PASS（`P0=0 / P1=0 / P2=0`）。
3. **隔離 2-Bot ライブ（`slot-3`・予約キュー経由）**: Phase 0 既定OFF互換 PASS、有効化後の `fresh`／`persisted` 2回連続 PASS（`fuguVia=0`・設定 SHA-256 完全復元）、既存回帰3本（`b239`／`b135-menu-hub`／`b287`）すべて PASS。設計 §2 全30項目は ①広場体験実証 20項目／②案内・設備配置＋既存回帰 9項目／③案内のみ・実入場未測 1項目（`ch4/raid_enter`）に厳格分離して記録（`ID_MINING` は広場内キャンセル実証＋`b239` 回帰担保として②に分離）。
4. **隔離実クライアント OpenGL**: `adventure-hub-plaza -RequireCompanion` 2回連続 PASS（`fuguErrors=0`）＋スクリーンショット全10枚を保存し、独立 Visual QA Round 5 が全10枚 PASS（`P0=0 / P1=0 / P2=0 / P3=3`）。
5. **保護境界**: 本番・実ベータ・`pins.json`・本番DB・`secrets/`・人OP名5名は完全非接触。設定既定 `plaza.enabled: false` のまま統合し、Stage 2〜4 はユーザー明示指示時に別段階で実施する。

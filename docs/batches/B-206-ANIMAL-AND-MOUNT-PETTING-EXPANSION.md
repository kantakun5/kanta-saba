# Batch B-206: 全34種動物＆馬・騎乗モブ 144fps 撫でモーション大拡張（案A）

- **Status**: `CLOSED PASS`
- **Date**: 2026-12-07
- **Modules**: `fugu-player-ux`, `fugu-companion-client`, `fugu-companion-fabric`（既存 `B-201` ペット撫で基盤を無破壊拡張・`FPE1`/`FPC1` v1 ワイヤ完全後方互換）
- **Goal**:
  - 既存の契約ペット7種（狼・猫・狐・オウム・アレイ・ウーパールーパー・熱帯魚・成体＆子ども両対応）に加え、**騎乗系11種（馬・ロバ・ラバ・スケルトンホース・ゾンビホース・ラクダ・ラマ・行商人のラマ・ストライダー・ハッピーガスト・オウムガイ）＋野生/牧場16種（パンダ・ウサギ・ハチ・イルカ・アルマジロ・ヤギ・カエル・スニッファー・カメ・シロクマ・ヤマネコ・ヒツジ・ウシ・ムーシュルーム・ブタ・ニワトリ）の合計全34種族（成体＆子ども対応）**を素手右クリック長押しで撫でられるようにする。
  - **操作棲み分け（Spec 1-B 完全統一・誤爆ゼロ）**:
    - 素手・非スニーク短押し（`< 0.25s`）: 従来どおり馬等へ**騎乗**／狼・猫・オウムは**おすわり**。
    - `Shift + 右クリック`: 従来どおり馬・ロバ・ラバ・ラマの**サドル・チェスト画面**／ペットは**装備・管理UI**。
    - 素手・非スニーク長押し（`>= 0.25s`→`1.15s`両手わしわし→`2.20s`大喜びフィニッシュ・騎乗中および敵対中モブは除外）: 撫でモーション開始＋騎乗／おすわり誤爆抑止。
  - **体格適応 3P プレイヤー姿勢（成体・子ども自動適応）**:
    - 対象の `bbHeight` に応じて `TALL`（馬・ラクダ・ラマ・牛・スニッファー・ハッピーガスト等：立位で首・頬へ手を伸ばす）／`MEDIUM`（羊・パンダ・ヤギ・豚・仔馬等：中腰）／`LOW`（狼・猫・ウサギ・ハチ・子ども等：しゃがみ撫で）を 144fps で自動切替。
  - **種族グループ別 144fps モーション＋専用サウンド＋パーティクル＋馬系ご機嫌バフ**:
    - 馬・騎乗系（Equine/Camel/Llama/Strider/HappyGhast）: 首すりすり→前脚パカッ＆喜びのいななき＋**3分間「ご機嫌ダッシュ」（Speed I・粒子非表示）＆+4HP 回復**（60秒CD・コイン/XP/アイテム非発生で経済影響ゼロ）。
    - パンダ（360°ごろーん回転＆くしゃみ音）、ウサギ/カエル/ヤギ（ぴょんぴょん連続ジャンプ）、ハチ（8の字花粉ダンス＆鎮静）、イルカ（360°バレルロール＆水しぶき）、アルマジロ/カメ（ころころ揺れ）、スニッファー/牛/羊/豚/シロクマ/ニワトリ等も各固有リアクション＆鳴き声＋+2HP 回復。
    - 他プレイヤー所有の契約ペット・NPC/ショップ/ボス/敵対中モブ（`mob.getTarget() != null`）・無敵展示エンティティ（`isInvulnerable()`）・騎乗中プレイヤーを厳格除外。
- **Out of Scope / Guardrails**:
  - 本番サーバー（`26.2 - コピー`）・`pins.json`・`secrets/` への非接触。
  - 経済値（コイン・ドロップ・職業XP）の追加なし。
  - `B-201` 既存契約ペット7種の挙動（絆XP・5分ご機嫌バフ・装備・覚醒）を一切壊さない。
- **Verification Plan**:
  1. 単体テスト: `:fugu-player-ux:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `compileClientBotJava` 全 PASS（新規 `PettableAnimalsTest` & `PetEmoteMotionMathTest` 拡張含む）。
  2. JAR 汚染検査: `FuguCompanion-0.1.6-S9.jar` で `BOT_HITS=0 / JIJ_BOT_HITS=0`。
  3. 独立 Read-Only Code Patrol: `P0=0 / P1=0`。
  4. `slot-3` 実クライアント OpenGL テスト（既存 `pet-ui` 回帰＋新規 **馬 3P 立位わしわし→前脚パカッ＆パンダごろーん回転** 実機撮影）2回連続 PASS（`fuguErrors=0`）＋マルチモーダル Visual QA（`gemini-4-neon-high`）`P0=0 / P1=0`。
  5. `main` 統合後、馬撫での実機アニメ WebP も含めて KantaLab へ反映（必要に応じ更新）。
- **Verification Results (2026-12-07)**:
  - Gradle ビルド＆単体テスト（`:fugu-player-ux:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `compileClientBotJava` / `jar`）: **BUILD SUCCESSFUL（全件 PASS・`PettableAnimalsTest` & `PetEmoteAndBuildClientTest` 34種網羅）**。
  - JAR 汚染検査（`FuguCompanion-0.1.6-S9.jar`）: **`BOT_HITS=0`**。
  - 独立 Read-Only コードパトロール R1→R2: **PASS（`P0=0 / P1=0 / P2=2`）**（自前懐き馬 `isOwnedContractPet` 分離・`lastPettingFxAt` バウンド清掃・撫で終了即時騎乗解除・`NAUTILUS` 騎乗分類・敵対狼/殺人ウサギ/乗客/NPC メタデータ除外・`AbstractEquineModel` Mixin `@Final`・`UUID.equals` ゼロ GC 照合を全修正確認）。
  - `slot-3` 実クライアント OpenGL `pet-ui` **2回連続 PASS**:
    - Run #1（`FUGU_BOT_B201_ANIM=1`・`20261207-094727-slot-3-p35360-pet-ui`）: `CLIENT exit=0 timedOut=False reportPass=True screenshots=206 fuguErrors=0`（`properties/ops` SHA-256 一致・馬 3P アニメ WebP `01-b206-horse-3p-petting.webp` `870.6 KB` / `VP8X=0x12` 生成）。
    - Run #2（通常モード）: `CLIENT exit=0 timedOut=False reportPass=True screenshots=20 fuguErrors=0`（`properties/ops` SHA-256 一致）。
  - 独立マルチモーダル Visual QA（`gemini-4-neon-high`）R1→R4（`18/19/20`＋`anim-horse/frame-005/038/058` 計6枚）: **VERDICT: PASS（`P0=0 / P1=0 / P2=0`・残課題 NONE）**。

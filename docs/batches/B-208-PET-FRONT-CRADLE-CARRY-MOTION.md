# Batch B-208: 専用 3D 胸抱き「抱っこ」モーション＆ポーズ（3P 両腕ハグ＋1P 手元覗き＋全7種契約ペット対応）

- **Status**: `CLOSED PASS`
- **Date**: 2026-12-07
- **Modules**: `fugu-player-ux`, `fugu-companion-client`, `fugu-companion-fabric`（既存 `FPB1` v1 ワイヤ `fugu:pet_back_s2c` 完全後方互換拡張・新パケット不要）
- **Goal**:
  - `/pet` の既存「抱っこ（`carryPet`）」をバニラ頭乗せ見た目から、**両腕で胸の前にぎゅっと抱きかかえる専用 3D 胸抱きポーズ＆144fps モーション**へ全面刷新する。
  - **3P（他プレイヤーからも視認可能）**:
    - プレイヤーの両腕が胸の前へ自然に回り込み（呼吸・歩行連動の揺れ・スニーク追従）、戦闘モーション／アイテム使用／攻撃スイング／撫でエモート時は自動譲歩。
    - 契約ペット全7種（狼・猫・狐・オウム・アレイ・ウーパールーパー・熱帯魚）を本物のバニラモデル＆固有色・首輪色で胸元に抱っこ描画（頭乗せ実体エンティティは既存 `EntityRenderDispatcherMixin` で自動非表示化）。
    - 水棲2種（ウーパールーパー・熱帯魚）は両手で抱える**手持ちクリスタルミニ水槽**入りで描画し、サーバー側でも乾燥・窒息・被弾を保護。
  - **1P（一人称視点）**:
    - 素手時のみ、画面下部の左右に抱きかかえる両腕、中央下に相棒の顔・耳・首輪（またはミニ水槽）がひょっこり覗き、中央クロスヘアと前方視界を100%クリアに保つ。ツールや武器を持った瞬間は自動で通常手元表示へ戻る。
  - **安全＆UX**:
    - 抱っこ開始時に種族ごとの優しい鳴き声＆胸元ハート演出、狼の口咥え武器 Display を一時非表示、抱っこ中のペットへの誤被弾・乾燥・窒息保護、`Shift+F`・ログアウト・死亡・テレポート時の即時同期解除を徹底。
    - `F9` 低モーション（`reduceMotion`）対応・経済変更ゼロ・本番 `26.2 - コピー`／`pins.json` 完全非接触。
- **Verification Plan**:
  1. 単体テスト: `:fugu-player-ux:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `compileClientBotJava` 全 PASS（新規 `PetCarryMotionMathTest` + `FPB1` `FRONT_CRADLE` ラウンドトリップ検証含む）。
  2. JAR 汚染検査: `FuguCompanion-0.1.6-S9.jar` で `BOT_HITS=0`。
  3. 独立 Read-Only コードパトロール: `P0=0 / P1=0`。
  4. `slot-3` 実クライアント OpenGL `pet-ui`（既存回帰＋新規 B-207 狼3P正面/側面抱っこ＋1P素手抱っこ＋アレイ抱っこ＋70フレームアニメ WebP 録画）**2回連続 PASS（`fuguErrors=0`）**＋独立マルチモーダル Visual QA（`gemini-4-neon-high`）**`P0=0 / P1=0`**。
  5. `main` 統合後、スマホからすぐ見られるよう KantaLab（`https://knt5.com/progress/`）へアニメ WebP＆実機スクショを公開。
- **Verification Results (2026-12-07)**:
  - Gradle ビルド＆単体テスト（`:fugu-player-ux:test` / `:fugu-companion-client:test` / `:fugu-companion-fabric:test` / `compileClientBotJava` / `jar`）: **BUILD SUCCESSFUL（全件 PASS・`PetCarryMotionMathTest`・`PetBackAccessoryGeometryTest` CCW 外向き法線検証・`PetWireCodecTest` `FPB1` `FRONT_CRADLE` 往復検証含む）**。
  - JAR 汚染検査（`FuguCompanion-0.1.6-S9.jar`）: **`BOT_HITS=0`**。
  - 独立 Read-Only コードパトロール R1→R2: **VERDICT: PASS（`P0=0 / P1=0 / P2=0`）**（左手ミラー sway・ボート漕ぎ `isHandsBusy()`・鍛造ハンマー譲歩・死亡/除去即時解除・スペクテイター除外・クロスワールド通知を全件解消）。
  - `slot-3` 実クライアント OpenGL `pet-ui` **2回連続 PASS**:
    - Run #1（`FUGU_BOT_B201_ANIM=1`・`20261207-125017-slot-3-p13800-pet-ui`）: `CLIENT exit=0 timedOut=False reportPass=True screenshots=258 fuguErrors=0`（`properties/ops` SHA-256 一致・狼 3P 抱っこアニメ WebP `01-b207-wolf-front-cradle.webp` `1824.3 KB` / `VP8X=0x12` 生成）。
    - Run #2（通常モード）: `CLIENT exit=0 timedOut=False reportPass=True screenshots=24 fuguErrors=0`（`properties/ops` SHA-256 一致）。
  - 独立マルチモーダル Visual QA（`gemini-4-neon-high`）R1→R4（`21/22/23/24`＋アニメフレーム）: **VERDICT: PASS（`P0=0 / P1=0 / P2=0`・残課題 NONE）**。

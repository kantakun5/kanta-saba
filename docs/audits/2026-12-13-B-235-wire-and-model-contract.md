# B-235 ワイヤープロトコル（`FLL1`/`FLB1`）＆ 3D モデル契約正本

- **作成日**: 2026-12-13
- **作成者**: 指揮官（Gemini 4 Neon）
- **目的**: Lane A2（3D モデル）、Lane B1（`fugu-lounge` Paper ランタイム＆ブリッジ）、Lane C1（`fugu-companion-client` / `fugu-companion-fabric`）の並列実装間で 1 バイト・1 モデル ID・1mm の座標ズレも起こさないための単一正本契約。

---

## 1. 3D モデル ID・テクスチャ・座標系契約（Lane A2 ↔ `LifeGameTableVisuals`）

- **ベースアイテム素材**: `POLISHED_BLACKSTONE_SLAB`（`LoungeItems` / `LoungeProtectionListener` でクラフト・かまど・ホッパー・オフハンド完全保護）
- **卓サイズ・接合契約（既存 `3×2` 卓と 100% 同一）**:
  - `origin` / `facing` に対し、`LoungeGeometry.billiardFootprint` / `billiardTableCenter` / `billiardLocalToWorld` と同一座標系（床 `y = origin.y`、卓上面 `y = origin.y + 0.88`）。
  - `lifegame_table_west_{green|navy|wine}` をテーブルローカル `(-0.75, +0.50 - 0.88, 0.0)`（既存の `RouletteTableVisuals.spawnTableHalf(..., -0.75, ...)` と完全に同一配置：モデル空間 `y=0.00` が床、`y=14.08` が盤面 `0.88m`、接合面 West `x=20.00` / East `x=-4.00`）。
  - `lifegame_table_east_{green|navy|wine}` をローカル `(+0.75, ...)`。
  - 頭上ランプは既存 `billiard_lamp` を `LAMP_LOCAL_Y` に共用。
- **生成必須モデル ID（全 28 モデル、`fugu_lounge:item/<id>`）**:
  1. 卓本体（6 モデル）：`lifegame_table_west_{green|navy|wine}`, `lifegame_table_east_{green|navy|wine}`
     - マホガニー外枠＋真鍮鋲＋フェルト縁＋手前縁真鍮操作プレート
     - 外周コーナー高台の豪華ジオラマ造形（北西：立体山脈＆滝、南西：赤い深淵レイド門、北東：黄金城ミニチュア、南東：フグ港＆桟橋、街道アーチ）
     - 内側街道マスは低床（`y ≈ 14.08`）＆高コントラスト色分けタイル＋明るい境界線で駒の視認性を最優先
  2. インベントリアイコン（1 モデル）：`lifegame_table_item`
  3. 中央立体ルーレット（2 モデル）：
     - `lifegame_spinner_rotor`（中央 `(lx=0.0, lz=0.0)` の真鍮＆紅白太字 10 分割ローター、中心 `(8, y, 8)` 原点で Y 軸回転可能）
     - `lifegame_spinner_pointer`（固定真鍮針・ベース、ローター外周上端を指す）
  4. 6 色オープンカー車コマ × ピン段階（18 モデル）：
     - 色 6 種：`red`, `blue`, `yellow`, `green`, `purple`, `white`（席番 `0..5` に対応：`0=red, 1=blue, 2=yellow, 3=green, 4=purple, 5=white`）
     - ピン段階 3 種：`p1`（自分ピン 1 本のみ）、`p2`（パートナー／家族ピン 2〜3 本）、`p3`（満員家族＋ペットピン 4〜6 本）
     - モデル ID：`lifegame_car_{color}_{p1|p2|p3}`（例：`lifegame_car_red_p1`, `lifegame_car_blue_p2`, `lifegame_car_white_p3`）
     - 原点 `(8, 0, 8)` で底面 `y=0` が盤面に接地し、高さ約 5〜6 モデル単位（約 `0.32m`）で遠目にも鮮明。
  5. 手番マーカー（1 モデル）：`lifegame_turn_arrow`（手番車頭上で上下微浮遊する金矢印）
- **エンティティ上限契約（計画書 §3.4(1)）**:
  - 未着席時（IDLE）：West/East 卓 2 ＋ ローター 1 ＋ 針 1 ＋ ランプ 1（任意）＋ 頭上 `TextDisplay` 1 ＋ `Interaction` 3（中央ルーレット直スピン / 手前プレート UI / 設定）＝ **計 9（表示体 6 以下）**。
  - 対局中（最大 6 席）：上記＋車コマ最大 6 ＋ 手番金矢印 1 ＝ **表示体最大 13（上限 18 以下を厳守）**。
- **座標対応**: `LifeGameBoardCatalog` の各ノードの 3D ローカル座標 `(lx, lz) ∈ [-0.92, 0.92] × [-0.496, 0.496]` をそのまま `LoungeGeometry.billiardLocalToWorld(origin, facing, lx, ly, lz)` へ渡す。中央ルーレット半径 `0.28m` 以内にノードが無いことは Lane A1 単体テストで証明済み。

---

## 2. バイナリワイヤープロトコル契約（`FLL1` v1 / `FLB1` v1）

### 2.1 チャネル＆制限定数
- S2C チャネル: `fugu:lounge_life_s2c`
  - `S2C_MAGIC = 0x464C4C31` (`"FLL1"`)
  - `PROTOCOL_VERSION = 1`
  - `MAX_S2C_BYTES = 65_536`
- C2S チャネル: `fugu:lounge_life_c2s`
  - `C2S_MAGIC = 0x464C4231` (`"FLB1"`)
  - `PROTOCOL_VERSION = 1`
  - `MAX_C2S_BYTES = 4_096`
- 配列・文字列事前上限（割当て前検証必須）:
  - `MAX_STR_BYTES = 2_048`, `MAX_STR_CHARS = 512`
  - `MAX_NODES = 128`, `MAX_NEXT_IDS = 4`, `MAX_SEATS = 6`, `MAX_PETS = 4`, `MAX_OPTIONS = 16`, `MAX_LOGS = 12`, `MAX_MOVED_PATH = 16`
- 文字列エンコード（`RouletteProtocolCodec` と完全同一）:
  - `writeShort(utf8Bytes.length)` + `write(utf8Bytes)`（`StandardCharsets.UTF_8`、`CodingErrorAction.REPORT` で不正 UTF-8 拒否）。

### 2.2 S2C ペイロード配置（`FLL1` v1 — 正確な書込／読込順）

1. `int` `S2C_MAGIC` (`0x464C4C31`)
2. `byte` `PROTOCOL_VERSION` (`1`)
3. `boolean` `open`
4. `str` `installId`
5. `str` `title`
6. `str` `feltTheme` (`"green"` / `"navy"` / `"wine"`)
7. `boolean` `owner`
8. `str` `course` (`"SHORT_36"` / `"LONG_68"`)
9. `int` `rateTier` (`0..4`)
10. `long` `capMinor`（実効上限額 minor；無料または人間 1 人以下なら `0L`）
11. `boolean` `effectiveFree`
12. `str` `phase`（`LOBBY` / `TURN_READY` / `SPINNING` / `MOVING` / `BRANCH_CHOICE` / `CAREER_CHOICE` / `OPTION_CHOICE` / `PARTY_MINIGAME` / `SETTLEMENT`）
13. `long` `matchGeneration`
14. `long` `stateVersion`
15. `long` `turnSeq`
16. `int` `currentSeatIndex`（`-1` または `0..5`）
17. `int` `viewerSeatIndex`（`-1` または `0..5`）
18. `boolean` `viewerInConfirmedMatch`
19. `int` `revealedRoll`（`0` または `1..10`）
20. `int` `spinElapsedTicks`
21. `int` `spinTotalTicks`
22. `long` `spinSeed`
23. `int` `turnSecondsRemaining`
24. `boolean` `fastBotMode`
25. `boolean` `canStart`
26. `boolean` `canSpin`
27. `boolean` `canPredictHighLow`
28. `long` `nextPredictTurnSeq`
29. `long` `playerBalanceMinor`
30. `str` `statusBanner`
31. `int` `statusBannerSeq`（画面世代照合・イベント音トリガー）
32. `str` `lastEventKind`（`"OPEN"` のみクライアント未表示時の自動オープン許可；他は更新のみ）
33. `str` `lastEventSummary`
34. `long` `lastEventCashDelta`
35. `int` `boardRevision`（コース識別：`1 = SHORT_36`, `2 = LONG_68`）
36. `boolean` `nodesIncluded`
37. `nodesIncluded == true` のときのみ:
    - `short` `nodeCount` (`0..128`)
    - 各ノード:
      - `str` `id`
      - `float` `u` (`0..1`)
      - `float` `v` (`0..1`)
      - `str` `kind` (`SpaceKind.name()`)
      - `str` `label`
      - `str` `tooltip`
      - `byte` `nextCount` (`0..4`)
      - 各次ノード：`str` `nextId`
38. `byte` `seatCount` (`0..6`)
    - 各席:
      - `byte` `seatIndex` (`0..5`)
      - `boolean` `occupied`
      - `boolean` `human`
      - `boolean` `bot`
      - `str` `personality` (`""` または `BotPersonality.name()`)
      - `str` `name`
      - `str` `colorKey` (`red`/`blue`/`yellow`/`green`/`purple`/`white`)
      - `boolean` `ready`
      - `boolean` `connected`
      - `boolean` `forfeited`
      - `boolean` `finished`
      - `byte` `finishRank` (`0..6`)
      - `str` `nodeId`
      - `long` `cash`
      - `int` `promissoryNotes`
      - `str` `jobId` (`JobType.name()`)
      - `str` `jobLabel`
      - `str` `jobRank` (`見習い`/`熟練`/`マスター`)
      - `boolean` `hasPartner`
      - `byte` `childrenCount` (`0..2`)
      - `byte` `petCount` (`0..4`)
      - 各ペット：`str` `petName`
      - `byte` `pinCount` (`1..6`)
      - `long` `assetsValue`
      - `long` `netWorth`
      - `long` `estimatedCoinDeltaMinor`
      - `long` `settledCoinDeltaMinor`
      - `boolean` `hasPrediction`
      - `boolean` `predictionHigh`
39. `byte` `optionCount` (`0..16`)
    - 各選択肢:
      - `int` `index`
      - `str` `id`
      - `str` `title`
      - `str` `subtitle`
      - `long` `costOrReward`
      - `boolean` `enabled`
40. `byte` `logCount` (`0..12`)
    - 各ログ：`str` `line`
41. `byte` `movedPathCount` (`0..16`)
    - 各通過ノード：`str` `nodeId`

### 2.3 C2S ペイロード配置（`FLB1` v1 — 正確な書込／読込順）

1. `int` `C2S_MAGIC` (`0x464C4231`)
2. `byte` `PROTOCOL_VERSION` (`1`)
3. `byte` `actionId` (`1..15`):
   - `1 = JOIN_SEAT`（`intArg`: 希望席 `-1..5`）
   - `2 = LEAVE_SEAT`
   - `3 = ADD_BOT`（`intArg`: personality ordinal `0=STEADY, 1=GAMBLER, 2=RAID_CHARGER`）
   - `4 = REMOVE_BOT`（`intArg`: seatIndex `0..5`）
   - `5 = SET_COURSE`（`intArg`: `0=SHORT_36, 1=LONG_68`）
   - `6 = SET_RATE_TIER`（`intArg`: `0..4`）
   - `7 = READY_TOGGLE`
   - `8 = START_MATCH`
   - `9 = SPIN_WHEEL`
   - `10 = CHOOSE_BRANCH`（`intArg`: optionIndex, `strArg`: optional nextNodeId）
   - `11 = CHOOSE_OPTION`（`intArg`: optionIndex；`CAREER_CHOICE` / `OPTION_CHOICE` / `PARTY_MINIGAME` すべてを統一受理）
   - `12 = GOAL_PREDICT_HIGH_LOW`（`intArg`: `1=HIGH, 0=LOW`）
   - `13 = TOGGLE_FAST_BOT`
   - `14 = FORFEIT_MATCH`
   - `15 = CLOSE_UI`（購読のみ終了；`screenGeneration` 照合で旧世代棄却）
4. `str` `installId`
5. `long` `matchGeneration`
6. `long` `expectedStateVersion`
7. `long` `expectedTurnSeq`
8. `int` `screenGeneration`
9. `int` `intArg`
10. `str` `strArg`

---

## 3. 安全・運用ロック事項（計画書確定済み・全レーン厳守）

1. **購入非公開・試遊公開ロック（`B-238` 未稼働時）**: 一般プレイヤーの `/lounge buy lifegame` および購入 GUI 導線は「建築士トビの解放準備中のため現在は管理者試遊卓のみ利用可能」と明示拒否し課金しない。管理者（`fugu.lounge.admin`）は `/lounge admin give lifegame`（またはテスト/管理設置）で試遊卓を設置でき、設置・3×2 6 マス占有・回収保護・プレイ・精算の全経路を検証可能とする。
2. **`FuguCompanionClient.java` 非接触**: `FLL1`/`FLB1` チャネル登録は `LoungeNetworking.register()` 内のみで完結する。
3. **`B-237` 共通帰還**: `FuguLifeGameScreen` 左スリムドック上端に `← メニュー` を配置。`viewerInConfirmedMatch == true` の確定対局中はボタンを無効化し、ロビー／観戦中のみ `HubClientMod.requestOpenMenuEntry(...)` で帰還要求する（サーバー受理前の座席喪失ゼロ）。
4. **Write-Ahead 精算＆単一参加予約**: `LifeGameManager` は `WagerEscrowCoordinator.lockGroup` / `settleMultiPlayerPayouts` / `cancelAndReleaseGroup` と `LoungeParticipationRegistry`（`GameKind.LIFE_GAME`）を必ず経由し、個別実装で迂回しない。

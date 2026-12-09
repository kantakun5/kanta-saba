# B-201: ペット強化「相棒ビルド刷新」＋クソリッチ「ナデナデ＆ワシワシ」モーション＋一覧非表示（アーカイブ）

- **Batch ID**: `B-201`
- **Branch**: `feat/b201-pet-build-and-petting`
- **Coord Lane**: `ses-b201-pet-build-petting`
- **Scope Modules**: `fugu-player-ux`, `fugu-companion-client`, `fugu-companion-fabric`
- **Status**: `CLOSED` (2026-12-07 PASS)

---

## 1. ゴールと確定仕様（ユーザー合意済み）

既存の B-169 / B-183 ペット基盤を拡張し、以下 4 本柱を 100% 後方互換かつ `companion-required: false` 準拠で実装する。

### 1.1 ナデナデ＆ワシワシ操作（方式 1-B）
- **短押し（< 0.25秒）**: 素手・非 Shift でペット右クリック → 従来通りバニラのおすわり切替を維持。
- **Shift + 素手右クリック**: 従来通りペット装備・管理画面を開く（非表示/アーカイブ済みペットの場合は自動で一覧へ再表示）。
- **長押し（>= 0.25秒）**: 素手・非 Shift で押し続けるとおすわり切替を抑止し **ナデナデ（`SOFT`）** 開始。
  - そのまま長押し継続 **>= 1.15秒（ゲージ 55%）** で **両手わしゃわしゃ（`WASHIWASHI`）** へシームレス昇格。
  - **2.20秒（ゲージ 100%）** で **大喜びフィニッシュ（`CLIMAX`）** を発動し、約 1.4秒の余韻モーション後に終了。
  - クロスヘア下部に非ネオン・MC準拠の控えめなナデナデ進捗バーを表示（画面中央を邪魔しない）。
- **UI ボタン＆非 Mod フォールバック（`companion-required: false`）**:
  - `/pet` Companion 端末と `/pet classic` チェスト UI にワンクリック「ナデナデ」ボタンを設置。
  - 非 Mod クライアントでも GUI ボタン（または短時間の素手連続右クリックフォールバック）から同等のご機嫌バフ・絆 XP・サーバー側パーティクル＆効果音を得られる。

### 1.2 クソリッチ 144 FPS モーション＆ご機嫌バフ（方式 2-A）
- **リアルタイムマルチ同期チャネル**:
  - `fugu:pet_emote_c2s` (`FPC1` v1): クライアント→サーバー（`START_SOFT`, `ESCALATE_WASHI`, `FINISH_CLIMAX`, `STOP`, `QUICK_PET`）。
  - `fugu:pet_emote_s2c` (`FPE1` v1): サーバー→周囲 48m 内の全 Companion プレイヤーへブロードキャスト。他プレイヤーのナデナデ／ワシワシ姿もリアルタイムで見える。
- **プレイヤー 3人称＋1人称（素手両手）144 FPS アニメーション**:
  - `SOFT`: ペットの高さへ軽くしゃがみ前傾＋優しい首傾げ＋右手で頭〜背中を円弧ストローク（1人称も右手が滑らかに撫でる）。
  - `WASHIWASHI`: 深めにしゃがみ前傾＋**両手を前に突き出して左右交互に高速ワシャワシャ**＋上体のリズム揺れ（1人称はオフハンド空でも左右両手が画面内に登場してワシャワシャする）。
  - `CLIMAX`: 満足げに頷く＋両手を開いて喜ぶフィニッシュ。
  - `CombatClientSettings.reduceMotion()` 有効時は振幅を 35% に抑えて酔い防止。
- **全 7 種族ペット専用 144 FPS アニメーション＋パーティクル＋効果音**:
  - `WOLF`: 頭すりすり → 耳伏せ → 超高速尻尾ブンブン → `CLIMAX` **180°仰向けゴロン＆四足パタパタ**。
  - `CAT`: 背中アーチ伸び → ふみふみ → `CLIMAX` **横ゴロンお腹見せ＆ゴロゴロ音**。
  - `FOX`: 丸まり甘え → 耳ピク＆もふ尻尾揺れ → `CLIMAX` ぴょんぴょん跳ね。
  - `PARROT`: 羽ばたき → 首かしげ → `CLIMAX` 360°回転ダンス＋音符・羽。
  - `ALLAY`: キラキラ宙返り → 両手ハグ揺れ → `CLIMAX` アメジスト輝きスピン。
  - `AXOLOTL`: ほっぺすりすり → エラぴくぴく → `CLIMAX` バレルロール水泳＋水しぶき・泡。
  - `TROPICAL_FISH`: ヒレ高速パタパタ → `CLIMAX` 8の字キラキラダンス＋泡。
- **ご褒美＆「ご機嫌 (Happy)」バフ（2-A）**:
  - `SOFT` 完了 / GUI ナデナデ: 絆 XP `+15`（ペットごと CD 60 秒）＋ **「ご機嫌」バフ 5 分**（ペット定期 HP 回復＋ペット攻撃力＆種族パッシブ効果 `+10%`＋頭上小ハート）。
  - `WASHIWASHI` / `CLIMAX` 完了: 絆 XP `+25`（ペットごと CD 60 秒）＋ **「ご機嫌」バフ 5 分（`+10%`）**。

### 1.3 覚醒・限界突破（方式 3-A、100% コイン＋魂の結晶 SINK）
絆 `Lv.20` 到達後、`★0 → ★5` まで覚醒可能（上限 Lv `20 → 25 → 30 → 35 → 40 → 50`）：

| 段階 | 必要コイン (100% SINK) | 必要魂の結晶 | 上限 Lv | 全ステ補正 (HP/ATK/SPD) | 追加解放 |
|---:|---:|---:|---:|---:|---|
| ★1 | 3,000 C | ×1 | Lv.25 | +10% | — |
| ★2 | 8,000 C | ×2 | Lv.30 | +20% | — |
| ★3 | 18,000 C | ×3 | Lv.35 | +30% | アクセサリ枠2解放・Tier4 ビルド解放 |
| ★4 | 35,000 C | ×5 | Lv.40 | +40% | — |
| ★5 | 70,000 C | ×8 | Lv.50 | +50% | ★5 星オーラパーティクル |

- 合計 `134,000C + 魂の結晶 19個`。
- 課金は `EconomyClient.chargeSinkAsync` 経由の 100% SINK。プレイヤー単位の in-flight ロックで二重課金を防止し、結晶不足・オフライン・ペット状態変化など課金後の適用失敗時は必ず `refundSinkAsync` で全額返金する。

### 1.4 性格（固定・リロール無し）＋3系統ビルドツリー＋全7種族アクセサリ（方式 4-A 調整版）
- **性格（6種・契約/初登録時に固定、2,000C リロールは実装しない）**:
  - `BRAVE`（勇敢: 攻撃 +10%）
  - `STURDY`（頑丈: 最大HP +10%）
  - `NIMBLE`（俊敏: 移動速度 +10% / 回避 +5%）
  - `CLEVER`（賢明: 獲得絆XP +15%）
  - `GENTLE`（癒し手: 回復・吸収・ご機嫌効果 +12%）
  - `LUCKY`（強運: ドロップ運・回収範囲・会心 +8%）
  - 既存ペットは `petId` 決定論ハッシュから初回ロード時に自動確定（ロード毎のブレ無し）。
- **3系統ビルドツリー（`STRIKER` 猛攻 / `GUARDIAN` 守護 / `SUPPORT` 支援）**:
  - 初回選択は無料。系統切替は `1,000C` 100% SINK（2クリック確認）。
  - 4段階（`Lv.5`, `Lv.12`, `Lv.20`, `★3`）× 各2択（全24ノード）を実装し、全ノードが実戦闘・回復・回収・ドロップへ実効反映される。
- **全 7 種族専用アクセサリ（最大 2 枠、枠 2 は ★3 解放）**:
  - 8種（`2,500C〜15,000C` 100% SINK、ペットごとに所有・重複装着禁止）:
    - `FANG_COLLAR` (2,500C), `GUARD_BROOCH` (2,500C), `HEALING_BELL` (3,500C), `LUCKY_CHARM` (4,000C),
    - `WIND_ANKLET` (4,000C), `FAIRY_STONE` (6,000C), `FLUFFY_RIBBON` (8,000C), `CROWN_EMBLEM` (15,000C)。

### 1.5 一覧からの非表示（アーカイブ）機能（完全非破壊）
- `/pet` Companion 端末および `/pet classic` チェスト GUI から「一覧から外す（非表示）」を実行可能。
- **完全非破壊**: 実体・手懐け所有権・装備4枠・絆Lv/XP・覚醒★・性格・ビルド・アクセサリ・ご機嫌・名前は一切変更・削除しない。
- 非表示ペットは通常一覧・ミニHUD から隠れ、`max-pets-per-player`（12匹）は活動中（非アーカイブ）ペットに対してカウント（アーカイブ保管上限 64 匹）。抱っこ中・リュック中は非表示ブロック（先に下ろす案内）。
- **簡単再表示**:
  - ワールドのペットに `Shift + 素手右クリック` すると自動で非表示を解除して管理画面を開く。
  - `/pet` 左ペイン＆`/pet classic` 上段の「非表示 (N)」トグルからいつでもワンクリック再表示できる。

---

## 2. アーキテクチャ & 並列レーン競合回避

- **プロトコル互換**:
  - `fugu:pet_s2c` (`FPT1` v1) / `fugu:pet_c2s` (`FPA1` v1) は既存 JSON にオプショナルフィールド＆新アクション種別を追加し、旧データに対するデフォルト補完で完全互換を保つ。
  - `fugu:pet_emote_s2c` (`FPE1` v1) / `fugu:pet_emote_c2s` (`FPC1` v1) を専用チャネルとして独立実装。
- **Zero-Conflict Mixin Isolation**:
  - 他レーン（`ses-b193-combat-motion-aaa`）が編集する既存 Mixin（`PlayerModelMixin`, `AvatarRendererMixin`, `ItemInHandRendererMixin`, `MinecraftCombatInputMixin`）は**一切変更しない**。
  - B-201 専用の新規 Mixin（`PetEmoteAvatarRendererMixin`, `PetEmotePlayerModelMixin`, `PetEmoteItemInHandMixin`, `PetEmoteLivingRendererMixin`, `PetPettingInputMixin`）を独立ファイルとして追加し、`fugu-companion.client.mixins.json` への登録のみ行う。
- **UI デザインシステム準拠**:
  - `docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md` v2（石造り・非ネオン・`McUiPalette`/`McGuiChrome`・1.0x 日本語フォント・WCAG AA）を厳守。
  - `PetTerminalScreen` は既存 4 タブ（`概要 / 装備 / スキル / 魂`）を維持し、`スキル` タブ内に3サブモード（`ビルド / 覚醒★ / アクセ`）を配置することで `PetUiBotScenario` との完全互換とゆとりあるレイアウトを両立する。

---

## 3. 検証計画・品質ゲート

1. **単体テスト**: `:fugu-player-ux:test`, `:fugu-companion-client:test`, `:fugu-companion-fabric:test`, `compileClientBotJava`, `jar`（`BOT_HITS=0`, `JIJ_BOT_HITS=0`）。
   - 性格決定論ハッシュ・Lv21〜50 XP曲線・覚醒★1〜5コストと上限・24ビルドノードと8アクセサリ合算・アーカイブ非破壊永続化・Economy SINK 返金＆二重課金防止・`FPT1`/`FPA1`/`FPE1`/`FPC1` 往復・7種族 144 FPS モーション数学を網羅。
2. **独立 Code Patrol（`harness_bus_call_agy`）**: サーバー/経済/永続化 ＆ クライアント/Mixin/UI の2視点で `P0=0 / P1=0` まで修正・再監査。
3. **実サーバー＋実クライアント OpenGL 検証（2回連続 PASS）**:
   - 既存 `pet-ui` 回帰全ステップ PASS。
   - B-201 新規ショット撮影（3人称 プレイヤー+狼ワシワシ＆仰向けゴロン、1人称 両手ワシワシ、`/pet` ビルド/覚醒★/アクセ各サブ画面、一覧非表示→再表示の非破壊確認）。
4. **独立マルチモーダル Visual QA（`gemini-4-neon-high`）**: 全撮影画像を実検品し `P0=0 / P1=0` 達成後に `main` マージ。

---

## 4. 完了・検証証跡（CLOSED PASS）

- **単体テスト＆ビルド**: `:fugu-player-ux:test`, `:fugu-companion-client:test`, `:fugu-companion-fabric:test`, `:fugu-companion-fabric:compileClientBotJava`, `:fugu-player-ux:jar`, `:fugu-companion-fabric:jar` すべて **BUILD SUCCESSFUL**。
  - `FuguCompanion-0.1.6-S9.jar`: `BOT_HITS=0 / JIJ_BOT_HITS=0` 確認済み。
- **独立 Code Patrol**:
  - サーバー側 Round 3: **PASS (`P0=0 / P1=0 / P2=0`)**
  - クライアント側 Round 2: **PASS (`P0=0 / P1=0`)**（残存 P2 3 件も全修正済み）
  - Visual QA 修正差分パトロール: **PASS (`P0=0 / P1=0`)**（残存 P2 2 件も全修正済み）
- **実サーバー＋実クライアント OpenGL 検証（`real-client-test.ps1 -Scenario pet-ui` / `slot-3`、最終ビルド 2 回連続 PASS）**:
  - Run 1: `20261207-012710-slot-3-p19092-pet-ui` — `CLIENT exit=0 reportPass=True screenshots=17 fuguErrors=0`
  - Run 2: `20261207-012829-slot-3-p39504-pet-ui` — `CLIENT exit=0 reportPass=True screenshots=17 fuguErrors=0`
- **独立マルチモーダル Visual QA（`gemini-4-neon-high`）**:
  - Round 2: UI・HUD・既存回帰 13 枚（`01`〜`08`, `10`〜`14`）全件 **PASS (`P0=0 / P1=0`)**
  - Round 4 最終確認: 3P ワシワシ（`15`）・3P 狼 180° 仰向けヘソ天（`16`）・1P 両素手＆ゲージ（`17`）＋ UI スポット確認すべて **PASS (`P0=0 / P1=0 / P2=0`)**

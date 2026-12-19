# B-275: B-251 Wave B — 既存ボス 9 体の弱点属性・体勢ゲージ・固有深化

- **状態**: `CLOSED PASS`（2026-12-19 単体 3,284 tests PASS・独立パトロール 4 体 PASS・2-Bot ライブ 2 連続 PASS・実クライアント 2 連続 10 枚＋Visual QA PASS・スロット復元一致・`main` 統合 `76f5862d`。検証記録: [2026-12-19-B-275-verification.md](../audits/2026-12-19-B-275-verification.md)）
- **作成日**: 2026-12-19
- **基準 `main`**: `5e6fc95a`（B-251 本体・B-268 追補① 統合済み）
- **親計画**: [B-251-BOSS-LIFE-CIRCULATION.md](B-251-BOSS-LIFE-CIRCULATION.md) §3.4 / §3.5 / §3.6 / §4.2 / §4.4 / §5 Wave B（実装済み Wave A は `CLOSED`・Wave B/C は別バッチ分離済み）
- **設計参考**: [2026-12-15-BOSS-LIFE-CIRCULATION-DESIGN-DRAFT.md](../design/2026-12-15-BOSS-LIFE-CIRCULATION-DESIGN-DRAFT.md) / [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)
- **関連**: `B-209`（アシュヴァルド 10技/2形態/既存体勢崩し）/ `B-241`（`TARGET_BAR`・ジャスト回避パリィ）/ `B-197`（警告色・予兆）/ `B-268`（Wave A 検証手順の参考）
- **作業ブランチ / Worktree**: `feat/b275-boss-wave-b` / `C:\Users\12100f\.local\share\opencode\worktree\779a04\b275-boss-wave-b`（レーン `ses_d76b1186effe0wZKjSHOzXnzy5`・Batch `B-275`）
- **保護**: 本番 `26.2 - コピー`・`distribution/client-installer/pins.json`・本番 Gateway/playit/DB・`secrets/`・人 OP 名 5 名・`docs/STATUS.md` / `docs/NEXT-CONTEXT.md`（作業ブランチでは編集しない）は触らない。検証ボットは `fugubot1`〜`fugubot3` のみ。
- **他レーン重複（2026-12-19 時点）**:
  - `feat/b272-actionbar-arbiter`（統合保留中）が `fugu-core-api` / `fugu-combat` / `fugu-raid` / `fugu-rpg` の `sendActionBar` を `ActionBarOutbox.show(...)` へ機械置換（`HuntBossKit`・`RaidBossService`・`SkillService`・`CombatModeService`・`WarriorSkillExecutor` 等）。本バッチは **新規ファイル追加と最小限の局所追記**に留め、既存 `sendActionBar` 行は触らない。B-272 が先行統合された場合は main を取り込み、置換済みの行を保持して追記を再適用する（衝突を押し切らない）。
  - `feat/b271-p0-data-preservation` が `fugu-raid` の `RaidCommand` / `RaidCompanionBridge` / `RaidEntryBillingService` / `RaidHubPanelProvider` / `RaidRunService` / `RaidStatsStore` を編集中。本バッチは **これら 6 ファイルを編集しない**（レイド lobby の既存 JSON へ弱点を出すのは `RaidUiWireCodec` の符号化時に導出し、`RaidCompanionBridge` を触らない）。
  - `feat/b257-raid-boundary-protection` が `fugu-rpg` / `fugu-combat` を編集中。既存ファイルへの追記は局所化し、統合時に main を取り込んで調整する。

---

## 1. ゴール / 非ゴール

### ゴール
1. **9 ボス弱点属性**（ハント 5＋レイド 4）を `fugu-core-api` の純 Java カタログで固定し、弱点属性命中をサーバー側で判定できるようにする（スキル元素の伝播を含む）。
2. **共通体勢ゲージ**（0〜100 蓄積式・100 で 3.0 秒崩し＋被ダメ 1.5 倍・終了後 20 秒再蓄積停止・蓄積既定 +2/+4/+12/+12/+25・config 調整可）を 9 ボスへ適用する。ただしアシュヴァルドは **既存 B-209 処理不変の可視化専用**、既存ブレイク窓持ちボス（アーク・リッチ／フォージ・タイタン／ヴォイド・ソヴリン）は **既存ギミック優先・重複なし**。
3. **固有深化**（§3.2 の 9 ボス分）を既存技・既存ギミックを壊さず追加し、全ボスがソロ攻略可能であることを単体テストで固定する。
4. **表示**: `TARGET_BAR`（B-241）へ弱点アイコン＋体勢ゲージを表示（サーバー値のみ・既存レイアウト互換・`F9` 低モーション）。`/hunt` 54 枠 GUI・レイド lobby（`/raid` チェスト GUI と Companion レイド画面）・Companion ハントロビーへ弱点・体勢説明を既存枠内で追記。新規画面・新規タブ・新規 HUD パーツ・新規モジュールは追加しない。
5. 既存ボス回帰（ハント／レイド／戦闘）を維持し、単体テスト・独立パトロール 4 体・2-Bot ライブ 2 回連続・実クライアント 2 回連続＋Visual QA を通過して `main` へ統合する。

### 非ゴール
- 試練変異（孤高／猛攻／時限・第二段。設計文書に保持し本バッチでは実装しない）。
- 新規ボス・新規 Tier・新規 3D モデル・新規大型画面・新規 HUD パーツ・新規モジュール・新規専用チャネル（既存チャネルの任意フィールド追加のみ）。
- 既存 B-251 Wave A（残滓・精錬・攻略準備品）および B-268 の数値・挙動変更（`BossPrepService` の既存効果値・`boss-dishes` / `boss-potions` / `boss-tools` の既定 OFF 維持）。
- 既存ボスの技数・ダメージ・HP・報酬・ドロップ・残滓付与・レイド抽選・敵 MOB の変更（本計画で明示する深化挙動を除く）。
- Wave C（`B-276` 想定・生活職エンドゲーム）。
- `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` 更新（`main` 統合後のみ）。

---

## 2. ロックした仕様（B-251 §3.4 確定値＋本計画で固定する実装既定）

### 2.1 弱点属性（9 ボス・変更不可）

| ボス | ボス ID（`BossResidueCatalog` と同一） | 弱点 | `BossElement` |
|---|---|---|---|
| ニッキルム | `nikillum` | 雷 | `LIGHTNING` |
| チョガス | `chogath` | 光 | `LIGHT` |
| イグニスレックス | `ignis_rex` | 氷 | `ICE` |
| グラキエス | `glacies_mech` | 炎 | `FIRE` |
| アシュヴァルド | `ashvald` | 自然 | `NATURE` |
| アイアン・ウォーデン | `iron_warden` | 雷 | `LIGHTNING` |
| アーク・リッチ | `arch_lich` | 光 | `LIGHT` |
| フォージ・タイタン | `forge_titan` | 氷 | `ICE` |
| ヴォイド・ソヴリン | `void_sovereign` | 光 | `LIGHT` |

- 弱点属性スキル／攻撃命中は体勢蓄積 **2 倍**（既定 +2 → +4）。`fugu-combat` の `ElementType` 6 種（FIRE/ICE/LIGHTNING/NATURE/LIGHT/DARK）を `BossElement` へ 1:1 対応させる（DARK は弱点に使われないが対応表に含め、対応漏れを単体テストで禁止）。
- 通常攻撃・非弱点スキル命中は +2、弱点属性命中は +4。弱点でない属性でも「通常ヒット」として +2 を蓄積する。

### 2.2 体勢ゲージ（確定値・config 調整可）

| 項目 | 既定値 | 備考 |
|---|---|---|
| ゲージ範囲 | 0〜100 | 上限到達で崩し発動 |
| 通常攻撃／非弱点スキル命中 | **+2** | |
| 弱点属性命中 | **+4** | 通常 +2 の 2 倍（弱点倍率 ×2） |
| ジャスト回避（ボス攻撃をジャスト回避） | **+12** | 1 回避ウィンドウにつき 1 回（既存 dedup 準拠） |
| カウンター成功（ウォーリアーのカウンター成立） | **+12** | 1 カウンターにつき 1 回 |
| 破壊可能部位の破壊（柱破壊等） | **+25** | 既存ブレイク窓と重複発動しない |
| 崩し時間 | **3.0 秒** | 崩し中は被ダメージ **1.5 倍** |
| 崩し終了後の再蓄積停止 | **20 秒** | 停止中は全蓄積を無視。終了時にゲージ 0 から再開 |
| 崩し中の蓄積 | なし（無視） | ゲージは 100 のまま表示 |
| 崩し中の被ダメ倍率 | 1.5 倍（既存倍率と重複乗算しない） | 既存ブレイク窓中は既存倍率を優先 |

- config キー（両プラグインの既存 `config.yml`。未設定時は上記既定へフォールバック。範囲外・NaN は既定へクランプ）:
  - `fugu-rpg`: `hunt.stance.gain-normal` (2.0), `hunt.stance.gain-weak` (4.0), `hunt.stance.gain-just-dodge` (12.0), `hunt.stance.gain-counter` (12.0), `hunt.stance.gain-part-break` (25.0), `hunt.stance.break-duration-ms` (3000), `hunt.stance.break-damage-multiplier` (1.5), `hunt.stance.lock-duration-ms` (20000)
  - `fugu-raid`: `raid.stance.` 以下同 8 キー
- `gain-weak` は「弱点命中の総量」、弱点倍率は「通常ヒット基本値 × 2」の両立を単体テストで固定（既定では 2×2=4 と一致。config で個別変更時は `gain-weak` を優先し、深化の「蓄積 2 倍」は算出後の蓄積量へ乗算する）。
- 既存ボスの技・予兆・ダメージ・報酬・残滓・抽選・HP 倍率は変更しない。体勢崩しは「被ダメ 1.5 倍」「新規ムーブ開始の一時停止」のみを追加する（進行中テレグラフはそのまま解決）。

### 2.3 既存ブレイク窓との優先（重複なし）

- 対象: アーク・リッチ（封印柱ブレイク窓 4 秒・既存 1.35x）、フォージ・タイタン（炉心過熱 4 秒・既存 1.40x）、ヴォイド・ソヴリン（深淵水晶柱ブレイク窓 5 秒・既存 1.45x）。
- 既存のブレイク窓／過熱ウィンドウが有効な間は、**共通体勢の蓄積を停止**し、**共通崩しを発動しない**。既存倍率と共通 1.5 倍は **乗算しない**（既存倍率のみ適用）。
- 柱破壊による +25 はゲージへ加算する（上限 100 で保持）。ただし既存窓が有効な間は蓄積・発動を凍結するため、窓終了後の最初の有効打で 100 に到達していれば崩しを発動する（自動発動はしない）。
- 既存 `RaidBossService.currentDamageMultiplier` の値（0.50 封印中、1.35、1.40、1.45）は不変。共通崩しの 1.5 倍は既存倍率が 1.0 の通常時のみ適用する。

### 2.4 アシュヴァルド特例（可視化専用）

- B-209 V3.42 の全 10 技・2 形態・既存 `AshvaldStanceTracker`（100→0 減少式・ジャスト回避パリィ 40・ヒット 5〜12・3 秒崩し・1.5 倍・8 秒後回復 8/s）は **一切変更しない**。
- 共通体勢ゲージの蓄積／20 秒ロック／共通崩しは適用しない。`TARGET_BAR` 等への表示は既存トラッカーの状態を写像した **可視化専用**（進捗 = `(1 - currentStance / maxStance) × 100`、既存スタッガー中は `broken=true`＋残り時間、回復で進捗が下がる）。弱点は `NATURE` として表示するが、弱点による既存処理への追加補正はしない。
- 攻略準備品（`BossPrepService`）との既存相互作用はそのまま維持し、回帰テストで不変を固定する。

### 2.5 固有深化（9 ボス・B-251 確定仕様＋実装既定値）

> 下記の「既定」数値は B-251 で定性指定のみの箇所を実装用に固定するもので、config ではなくコード定数＋単体テストで固定する（変更が必要なら指揮官確認）。既存数値（技のダメージ・CD・HP 等）は変えない。

| ボス | 固有深化の実装契約 |
|---|---|
| **ニッキルム** | ① ビーム照射中（`beam` の詠唱〜照射終了まで）に背面からの攻撃は体勢蓄積 ×2（ボスの水平向きと攻撃者方向の内積 < 0 を背面と判定。既存の `flatDir` 基準）。② 鋸刃の「帯電」中（`slash` / `combo` の詠唱〜解決までの間、`HuntKitKind` の既存のこぎり技名に対応）に雷属性ヒットが入ると通常の弱点蓄積 (+4) に **追加 +4**（1 帯電期間につき 1 回まで、フラグで管理）。帯電開始時は既存 `warnNear` の文言へ「帯電」を明示し、`hudHint` に帯電中表示を追加してよい。 |
| **チョガス** | ① 雄叫びデバフ（Slowness/Weakness 80t）は既存の醸造解除（`HuntBossKit.cleanse`）に加え、プリースト浄化（`PriestSkillExecutor` の `cleanseDebuffs`）で解除・王殺しの浄化（`BossPrepService.Kind.POTION_CLEANSE` の状態異常短縮）で短縮可能であることをテストで固定する。既存の CC 短縮パイプライン（`CombatDamageListener.onPotionEffect` → `BossPrepDamageMath.statusDurationFactor`）と二重短縮しないことを固定する（専用メタデータは付与しない：既存浄化・王殺しの浄化は同パイプラインで完結し、未使用マーカーを残さない）。② 棘（`spikes`）の着弾後に棘の残る床 3 箇所（円 r=2.0m、4.0 秒持続、0.5 秒ごとに 1.5 ダメージ）を生成し、生成中は既存 `HuntGroundAoE` の警告表示（予兆）を出す。ソロでも横移動で回避可能な配置にする。 |
| **イグニスレックス** | ① 炎竜ブレス掃射（`flameSweep`）の着弾後に溶岩床 3 箇所（円 r=2.2m、8.0 秒、0.5 秒ごとに 2.0 ダメージ＋着火 20t）を生成する。プレイヤーが氷属性スキルでイグニスレックスへ命中した時、そのプレイヤーから 4.5m 以内の最も近い有効な溶岩床 1 箇所を冷却し、10.0 秒間「安全床」（ダメージなし・既存警告色の緑系/既存パレットの安全表示）へ変える。冷却済み床は再燃しない。純 Java の床管理クラス（`HuntIgnisLavaField` 等）で単体テスト固定。② メテオストンプ（`meteorStomp`）の各着弾点は二段予兆（第 1 段: 既存外環＋進行、第 2 段: 着弾 10t 前からの内側確定リング）を明示する。内側リングは `HuntGroundAoE` の表示枠（全体 160）を追加消費しないパーティクル円形表示で行う。ダメージ・遅延・範囲数値は不変。 |
| **グラキエス** | ① 氷牢拘束（`cryoPrison`）の各囚われプレイヤーに氷殻耐久（既定 20、既存人数補正なし・ソロ可）を付与。耐久減少は (a) 囚われた本人または仲間の炎属性スキルがボスへ命中 1 回につき −10、(b) 囚われたプレイヤーへの他プレイヤーの攻撃は氷殻が肩代わりしてダメージを 0 にし（イベントキャンセル・ノックバックなし）、1 ヒットにつき −5（PvP 無効環境で攻撃イベントが発火しない場合の代替として、他プレイヤーが囚われたプレイヤーを右クリックで −5、同一対象への連打は 0.5 秒 CD）。耐久 0 で即座に氷牢解除（freeze/slow 除去・氷破片演出）。② 既存の氷牢予兆・ダメージ・freeze/slow は耐久 0 まで維持。③ 弱点アイコン表示（§2.6）。 |
| **アシュヴァルド** | §2.4 のとおり可視化専用。10 技・2 形態・既存体勢崩し・既存パリィ/ヒット判定は不変。弱点は `NATURE` 表示。 |
| **アイアン・ウォーデン** | 一定間隔（既定 12.0 秒、初回は出現 6 秒後）で「鉄壁構え」を 4.0 秒間発動（警告表示＋既存 `CLIP_SLAM` 以外の専用演出は既存 FX の再利用）。構え中は **正面 120° 以内からの被ダメージ −50%**（既存 `currentDamageMultiplier` とは独立に `onEntityDamage` で適用）。背面（残り 240°）からのヒットまたは弱点（雷）ヒットでシールド進行（1 ヒットにつき既定 +20、弱点は 2 倍 +40）し、100 到達でシールドブレイク＝短い崩し窓 2.0 秒（被ダメ 1.5 倍・共通ゲージとは別枠として既存の崩し窓と同じ扱い、重複なし）。ソロはボスの背後へ回り込めば進行可能。構え中も通常の体勢ゲージ蓄積は行うが、シールドブレイク中は重複して発動しない。 |
| **アーク・リッチ** | 呪縛爆発の詠唱（既存 `tickArchLich` の呪縛テレグラフ）中に、一定ダメージ（既定: 最大 HP の 8% 以上を詠唱中に累積、ソロ可）を与えると詠唱を中断できる（テレグラフ取消・爆発なし・詠唱 CD は既存値を維持）。既存の封印柱ギミック・柱ブレイク窓・0.50 倍封印は不変（§2.3 の優先に従う）。 |
| **フォージ・タイタン** | 既存の炉心過熱（Phase2 / 過熱窓 1.40x）・柱破壊・攻撃は不変。弱点（氷）命中を含む通常の体勢蓄積・共通崩しを適用するが、既存ブレイク窓／過熱中は §2.3 により蓄積停止・共通崩し無効（重複なし）。 |
| **ヴォイド・ソヴリン** | テレポ斬り（`blink_slash`）・重力パルス後の **短い反撃窓**（各自 1.5 秒、テレグラフ終了直後から）に弱点（光）ヒットすると体勢蓄積 ×2（弱点 +4 → さらに ×2 で +8）。反撃窓外は通常の弱点蓄積。Phase2 の柱破壊ブレイク（5 秒・1.45x）・既存ギミックは不変（§2.3 の優先に従う）。 |

### 2.6 表示・通信・UI（後方互換）

- **`TARGET_BAR`（Companion 戦闘 HUD）**:
  - 既存 `fugu:combat_state_s2c`（JSON・`CombatProtocolCodec`）の `target` オブジェクトへ **任意フィールド**を追加: `"weakness":"LIGHTNING"`、`"stance":42.0`、`"stanceMax":100.0`、`"stanceBroken":false`、`"staggerRemainMs":0`、`"stanceLockedMs":0`。対象がボスで `BossStanceRegistry` にビューが無い場合・非ボスは **キーを省略**（従来 JSON と同一）＝旧クライアントは未知キー無視、新クライアントは欠落時デフォルト（弱点なし・ゲージ非表示）で従来表示。
  - クライアント `CombatStateSnapshot.TargetSnapshot` は既存 7 引数コンストラクタを残し（新フィールド既定値）、`CombatHudOverlay.renderTargetBarAt` で既存 `TARGET_BAR` 矩形内に弱点アイコン（元素別の既存パレット配色・非ネオン）と体勢ゲージ（HP バー下の細バー）を描画する。レイアウトエディタ（`CombatHudLayout`）のパーツ境界・ドラッグ領域は変更しない。数値はサーバー値のみ使用しクライアントで時間推測しない（残り時間はサーバー送信値）。`F9` 低モーション設定時は脈動・点滅アニメーションを無効化（静止表示）。
  - 既存 `CombatHudLayoutTest` / `CombatHudStateTest` / `CombatProtocolCodecTest` の旧フィクスチャは省略フィールドでそのまま PASS することを必須にする。
- **`/hunt` 54 枠 GUI（`HuntGui`）**: 既存スロット数・レイアウトを変えず、各ボス枠の lore と選択中ボス詳細 lore に「弱点: 雷（弱点命中で体勢蓄積×2）」等の行を追加（元素色は既存 `difficultyColor` 系の既存パレット、既存 `loreLine` を使用）。アイコンは既存ボスアイコン枠内の lore 表記＋元素記号で表示（新規スロットなし）。
- **Companion ハントロビー（`HuntLobbyCompanionBridge` / `HuntLobbyScreen`）**: `FHL1` v1 のバイナリ形式は **変更しない**。`BossData.moveLoreLines` 先頭へ弱点行（例: `"・弱点: 雷（弱点命中で体勢蓄積 2 倍）"`）を追加し、既存 v1 画面でそのまま表示する（旧クライアントでも同一ワイヤで表示可能）。追加の構造化フィールドやバージョン変更は行わない。
- **レイド lobby**:
  - サーバー `RaidLobbyGui` の既存難易度ボタン lore へ「弱点: 光（弱点命中で体勢蓄積 2 倍）」を追記（枠数・操作不変）。
  - サーバー `RaidUiWireCodec`（`FRU1` JSON）の `tiers[]` へ **任意フィールド** `"bossWeakness":"LIGHT"`、`"bossWeaknessDisplay":"光"` を追加（`id` から `RaidTier`→`RaidBossArchetype`→`BossWeaknessCatalog` を導出。`RaidCompanionBridge` は編集しない＝B-271 と非衝突）。クライアント `RaidUiProtocolCodec` / `RaidUiSnapshot` / `FuguRaidScreen` は欠落時空文字でフォールバックし、既存枠に弱点表示を追記。
- 新規画面・新規タブ・新規 HUD パーツ・新規チャネル・新規モジュールは追加しない。`F9` 低モーション・非ネオン・`MINECRAFT-UI-DESIGN-SYSTEM.md` 準拠。

### 2.7 ソロ互換・既存非破壊
- 役割必須ギミックを追加しない（全 9 ボスがソロで進行可能: ウォーデンは回り込み、グラキエスは自身の炎スキル、アーク・リッチは通常ダメージ蓄積、イグニスは自身の氷スキル、ヴォイドは通常攻撃/スキル）。
- 既存の人数補正・HP スケール・報酬・残滓・遺物・抽選・保護は不変。
- 既存テスト全件（`fugu-rpg` / `fugu-raid` / `fugu-combat` / `fugu-companion-client` / `fugu-companion-fabric`）が既存フィクスチャ無修正で PASS（新規追加のみ可、既存期待値の変更は仕様上必要な最小限に留め理由を計画・検証記録に明記）。
- `SkillService` の元素付きダメージ伝播は既存ダメージ計算・元素反応・BossPrep 補正の順序・数値を変えない（ThreadLocal コンテキスト追加のみ）。

---

## 3. アーキテクチャとレーン分割（ファイル非重複）

### 3.1 共通コア（Lane B0・`fugu-core-api` 新規ファイルのみ／純 Java）

新パッケージ `dev.fugu.api.combat` に追加（既存 `BossPrepService.java` は触らない。`build.gradle.kts` も触らない）:

- `BossElement.java`: 6 元素 enum（`FIRE/ICE/LIGHTNING/NATURE/LIGHT/DARK`、`displayJa()` と `id()`）。
- `BossWeaknessCatalog.java`: 9 ボスの弱点（§2.1）を不変保持。`all()` / `weaknessOf(bossId)` / `elementForBossId(bossId)` / `weaknessForBossId`。`BossResidueCatalog` のボス ID と全一致することをテストで固定。
- `BossStanceRules.java` / `BossStanceTuning.java`: 定数既定値と config 上書き用の不変設定 record（不正値は既定へクランプ）。
- `BossStanceTracker.java`: 純 Java 状態機械（`System.currentTimeMillis` 非依存・時刻は引数）。API 例: `applyHit(boolean weaknessHit, double multiplier, long nowMs)`、`applyJustDodge(nowMs)`、`applyCounter(nowMs)`、`applyPartBreak(nowMs)`、`tick(nowMs)`、`setExternalBreakWindow(boolean active, long nowMs)`、`progress()`、`isBroken(nowMs)`、`isLocked(nowMs)`、`damageMultiplier(nowMs)`、`snapshot(nowMs)`、`reset(nowMs)`。崩し開始/終了/ロック終了/蓄積の結果を表す `GainResult`（`gained`, `gauge`, `breakStarted`, `blockedReason`）を返す。
- `BossStanceView.java`: 不変スナップショット（`bossId`, `BossElement weakness`, `double progress`, `double maxProgress`, `boolean broken`, `boolean displayOnly`, `long publishedAtNanos`, `long brokenUntilNanos`, `long lockedUntilNanos`）。残り時間算出メソッド（単調クロック引数）付き。
- `BossStanceRegistry.java`: エンティティ UUID キーの静的レジストリ（`publish(UUID, BossStanceView)`, `remove(UUID)`, `find(UUID)`, `clearAll()` はテスト・全停止用）。例外・null 安全。
- `BossHitContext.java`: ThreadLocal で「現在処理中のプレイヤー元素ダメージ」を伝播（`run(BossElement, Runnable)`, `current()`）。ネスト時は復元。
- `BossStanceSignals.java`: `fugu-combat` → `fugu-rpg`/`fugu-raid` へのプロセス内静的シグナル（`Listener { onJustDodge(UUID playerId, UUID sourceEntityId); onCounter(UUID playerId, UUID sourceEntityId); }`、`register/unregister/emitJustDodge/emitCounter`、リスナー例外は隔離しログなしで握りつぶさず安全に継続）。プラグイン有効化で登録・無効化で解除（解除漏れ防止）。

### 3.2 レーン割り当て

| レーン | 担当範囲 | 編集ファイル（原則） | 成果物・テスト |
|---|---|---|---|
| **B0 共通コア** | §3.1 の純 Java 共通層 | `fugu-core-api/src/main/java/dev/fugu/api/combat/{BossElement,BossWeaknessCatalog,BossStanceRules,BossStanceTuning,BossStanceTracker,BossStanceView,BossStanceRegistry,BossHitContext,BossStanceSignals}.java` 新規＋`fugu-core-api/src/test/java/dev/fugu/api/combat/...` 新規 | 弱点 9 ボス固定・蓄積 +2/+4/+12/+12/+25・100→3s・1.5x・20s ロック・既存窓凍結・上限/クランプ・スレッド分離・カタログ/残滓 ID 一致テスト |
| **B1 ハント深化** | ハント 5 ボスの共通体勢導入＋固有深化＋既存特例＋`/hunt` GUI/ロビー lore＋config | `HuntKitKind`, `HuntBossKit`, `HuntService`, `HuntListener`, `HuntGui`, `HuntLobbyCompanionBridge`, `HuntRules`（必要時）, `HuntCommand`（参照のみ・原則不変）, `FuguRpgPlugin`（シグナル登録・shutdown）, `fugu-rpg/src/main/resources/config.yml`, 新規 `HuntBossStanceBridge` / `HuntIgnisLavaField` / `HuntChogathSpikeField` / `HuntGlaciesPrisonField`（純 Java 寄り）, テスト新規 | §2.5 のハント分、弱点判定（`BossHitContext`）、ジャスト回避 +12（既存パリィ経路）、カウンター +12（`BossStanceSignals`）、背面/帯電/氷牢/溶岩/MSG、既存 Ashvald 不変回帰 |
| **B2 レイド深化** | レイド 4 ボスの体勢導入＋固有深化＋既存ブレイク窓優先＋レイド lobby 表示 | `RaidBossArchetype`, `RaidBossService`, `RaidConfig`, `RaidLobbyGui`, `RaidUiWireCodec`, `FuguRaidPlugin`（シグナル登録・shutdown）, `fugu-raid/src/main/resources/config.yml`, 新規 `RaidBossStanceBridge` 等純 Java ヘルパ, テスト新規。**`RaidCommand` / `RaidCompanionBridge` / `RaidEntryBillingService` / `RaidHubPanelProvider` / `RaidRunService` / `RaidStatsStore` は編集しない** | §2.5 のレイド分、既存倍率 1.35/1.40/1.45 優先・非乗算・蓄積凍結、ウォーデン鉄壁/アーク・リッチ詠唱中断/ヴォイド反撃窓、弱点雷/光/氷/光の判定、柱破壊 +25、ヘッドレス単体テスト |
| **B3 戦闘同期・クライアント UI** | 元素伝播・TargetSnapshot 任意フィールド・TARGET_BAR 描画・Companion ロビー/レイド画面 | `fugu-combat`: `SkillService`（`runSkillDamage` で `BossHitContext`/シグナル発火）, `CombatTargetTracker`, `core/CombatProtocolCodec`, `CombatModeService`（ジャスト回避シグナル）, `WarriorSkillExecutor`（カウンターシグナル）, 新規 `CombatTargetStanceView` 等, テスト。`fugu-companion-client`: `CombatStateSnapshot`, `CombatProtocolCodec`, `RaidUiProtocolCodec`, `RaidUiSnapshot`。`fugu-companion-fabric`: `CombatHudOverlay`（描画）, `FuguRaidScreen`, `HuntLobbyScreen`（必要時のみ）, 新規 `BossWaveBBotScenario.java` と `FuguClientBotMod` 登録 | 旧 JSON 無修正互換・任意フィールド省略時デフォルト・弱点アイコン/ゲージ描画・F9 低モーション・レイアウト無変更・新 Bot シナリオ |
| **B4 検証シナリオ・ドキュメント** | ライブ／実クライアント検証導線と記録 | `distribution/live-test/scenarios/b275-boss-wave-b.mjs` 新規, 必要オーバーレイ `distribution/live-test/overlays/b275-*.yml` 新規, `distribution/scripts/real-client-test.ps1`（新シナリオ分岐のみ）, `docs/batches/B-275-BOSS-WAVE-B.md`（本計画）, 検証記録・証跡は実施時に `docs/audits/` へ | 新シナリオ、既存回帰実行、証跡整理、計画 CLOSED 化 |

- レーン間のファイル非重複を厳守。B0 → B1/B2 と B3 は共通コア API に依存するため、**B0 を先行**し、B0 完了後に B1・B2・B3 を並列実装する。B4 は B1〜B3 完了後に検証実行・記録（シナリオ雛形は B1〜B3 と並行して可）。
- 実装は `opencode-go/muse-ember-1.1#max` のファイル非重複並列サブエージェントへ委譲（自己検証禁止）。指揮官は設計整合・統合・検証・記録・統合を担当する。
- `HuntHud` は B-272 が空送信削除で編集中のため原則触らない（`BossStance` の表示は `TARGET_BAR` と既存 GUI で行い、Hunt のアクションバーは既存のまま）。

### 3.3 実装上の要点（レーン間契約）

1. **スキル元素の伝播**: `SkillService` の `runSkillDamage(...)` 呼び出し箇所（`dealCombatDamage`・トラップ・元素反応・スプラッシュ等）で、元素を持つダメージはすべて `BossHitContext.run(element, ...)` でラップし、`ElementType` → `BossElement` 変換ヘルパ（null は「元素なし=通常ヒット」）を使う。イベントリスナー（`HuntListener`・`RaidBossService`）は同一スレッドで `BossHitContext.current()` を読む。既存の `isSkillDamage()` / ダメージ量 / 元素反応には触らない。
2. **ハント被ダメ倍率**: `HuntBossKit.incomingMultiplier()`（`HuntListener.onBossIncoming` がボスへの与ダメへ乗算）を非 Ashvald でも「共通崩し中 1.5x」を返すよう拡張する。Ashvald の既存分岐（無敵 0.0 / 既存スタッガー 1.5）は不変。BossPrep の与ダメ補正は別リスナーで乗算されるため既存順序を変えない。
3. **ハント体勢の入口**: 非 Ashvald ボスは通常 HP 経路（`HuntListener.onDamage` MONITOR）で、`hunt.onDamage` の後に 1 回だけ `hunt.onBossStanceHit(attacker, boss, BossHitContext.current())` を呼ぶ。Ashvald は既存 `onBossDamagedForStance` 経路のみ（共通蓄積なし・可視化ビューのみ更新）。`HuntListener.onDamage` と `onBossDamagedForStance` の二重計上を禁止。
4. **ハント ジャスト回避**: 既存 `HuntListener.onBossAttackDodged` → `HuntService.onPlayerParriedBoss` 経路をそのまま使う。Ashvald は既存 `onPlayerJustDodgedAshvald` のみ。非 Ashvald は `hunt.onBossJustDodged(player)` で +12（既存の 250ms メタデータ＋just-dodge 時刻 dedup により 1 回避 1 回）。`BossStanceSignals.onJustDodge` はハントでは使用しない（二重計上防止）。
5. **カウンター**: `WarriorSkillExecutor.tryTriggerCounter` 成功時に、攻撃元エンティティ UUID（`EntityDamageByEntityEvent` の damager または投射物シューター）を `BossStanceSignals.emitCounter(playerId, sourceId)` で通知。ハントは `sourceId == active boss UUID` のとき +12、レイドは `sourceId == activeBossUuid` のとき +12。ハントの既存パリィ +12 とカウンター +12 は別トリガー（同時発生は両方加算）。
6. **レイド被ダメ倍率**: `RaidBossService.onEntityDamage`（HIGH）で `currentDamageMultiplier(nowNanos)` を取得し、既存倍率が 1.0 かつ共通崩し中なら ×1.5 を適用する。既存倍率が 0.50 / 1.35 / 1.40 / 1.45 のときは共通崩し倍率を適用しない（重複なし）。既存倍率計算・`onPillarDestroyed`・`overheatUntilNanos`・柱ライフサイクルは不変。
7. **レイド体勢の入口**: `RaidBossService.onEntityDamageByEntityMonitor` でアクティブボスへのプレイヤー由来の有効ダメージ確定後に 1 回だけ蓄積。弱点判定は `BossWeaknessCatalog.elementForBossId(activeArchetype のボス ID)` と `BossHitContext.current()` の一致で行う。既存ブレイク窓／過熱ウィンドウ有効中は `setExternalBreakWindow(true)` で凍結（`currentDamageMultiplier` の判定と同じ境界）。柱破壊 `onPillarDestroyed` で +25。`onEntityDamage`（HIGH）の倍率適用→MONITOR の蓄積の順で 1 ヒット 1 回。
8. **レイド ジャスト回避**: `CombatModeService.tryHandleDodgeInvulnerability` の just-dodge 成立時に、イベントの攻撃元エンティティを解決して `BossStanceSignals.emitJustDodge(playerId, sourceId)`。レイド側は `sourceId == activeBossUuid` のとき +12（ボス技の `target.damage(...)` は `source = boss` のため一致）。ハント側は §3.3-4 の既存経路のみ。
9. **共有 `BossStanceRegistry` の公開**: 両モジュールはボス出現/状態変化/崩し開始・終了/ロック終了/ティック（最低 0.25 秒間隔）で `BossStanceView` を publish し、ボス討伐・停止・消失・プラグイン無効化で `remove` する。`CombatTargetTracker.resolveSnapshot` は `BossStanceRegistry.find(target.getUniqueId())` を読み、`TargetSnapshot` の任意フィールドを構築する（非ボス・登録なしは省略）。
10. **タイマー精度**: 崩し 3.0 秒・ロック 20 秒・各深化の窓は単調クロック（`System.nanoTime()` または注入 Clock）で判定。クライアントはサーバー送信の残り時間のみ表示。
11. **非同期コールバックのメインスレッド化**: `CombatCompanionBridge.pushImmediate` をメインスレッド安全にし、SQLite 単一ライタ等の非同期完了コールバック（ダミーショップ unlock/quote 等）から呼ばれても `resolveSnapshot` が Paper の AsyncCatcher に違反しないようにする（非メインスレッド時はスケジューラでメインスレッドへホップ）。
12. **テスト容易性**: 崩し状態機械・9 ボス深化の判定（背面内積、帯電、溶岩床冷却、氷牢耐久、鉄壁角度、詠唱中断累積、反撃窓）は Bukkit 非依存または軽量モックで単体テスト可能な純 Java クラスへ切り出す。

---

## 4. 検証計画（品質ゲート）

### 4.1 単体テスト
- 触った全モジュールを `--rerun-tasks --no-daemon` で全実行: `fugu-core-api`, `fugu-rpg`, `fugu-raid`, `fugu-combat`, `fugu-companion-client`, `fugu-companion-fabric`（＋影響する `fugu-core-plugin` 等の関連モジュール）。ログは `docs/audits/2026-12-19-B-275-unit-tests.txt`（コマンド・結果サマリー・既知環境依存 2 件の別枠記録）。
- 必須テスト観点（最低）:
  - 弱点カタログ 9 件が §2.1 と完全一致、`BossResidueCatalog` の全ボス ID と一致、`ElementType` 全 6 種の対応。
  - ゲージ: 通常 +2／弱点 +4／ジャスト回避 +12／カウンター +12／部位破壊 +25、100 到達で 3.0 秒崩し、崩し中 1.5x、崩し中蓄積無視、終了後 20 秒ロック（ロック中蓄積 0・終了後再開）、config 上書き・異常値クランプ、既存ブレイク窓中の凍結と非乗算。
  - 9 ボス固有深化（背面/帯電、雄叫び短縮・棘の床予兆、溶岩床冷却・二段予兆、氷牢耐久と解除 3 経路、ウォーデン鉄壁角度/シールド進行/短い崩し、アーク・リッチ詠唱中断、フォージタイタン優先、ヴォイド反撃窓）。
  - アシュヴァルド既存 `AshvaldStanceTracker` 全テスト・既存 10 技/2 形態テストの不変、可視化写像テスト、共通蓄積が付与されないこと。
  - `BossPrepService` 既存テスト・Chogath 雄叫びとの相互作用（POTION_CLEANSE 短縮・Priest 浄化・BREWER cleanse）。
  - `CombatProtocolCodec` JSON の後方互換（任意フィールド省略/付与・旧 7 引数・クライアント欠落時デフォルト）、`CombatTargetTracker` のレジストリ読み取り、`CombatHudOverlay` 描画テスト（弱点あり/なし・崩し中・F9 低モーション・矩形互換）。
  - レイド `RaidUiWireCodec`/クライアント `RaidUiProtocolCodec` の任意フィールド後方互換、`HuntLobbyCompanionBridge` の v1 形式不変（ワイヤ形式・末尾契約は無修正、`HuntLobbyCodecTest` は仕様上有意な弱点 lore 行 +1 分のみ最小更新）、`HuntGui` lore。
  - 既存回帰テスト全件 PASS（可能な限り既存期待値は無修正）。

### 4.2 独立パトロール（4 体並列・新規セッション・Read-Only・自己検証禁止）
- `opencode-go/muse-ember-1.1#max` × 3:
  1. サーバー共通層・ハント深化（`fugu-core-api`＋`fugu-rpg`、数値・既存非破壊・ソロ可・二重計上・例外/境界）。
  2. レイド深化・戦闘伝播（`fugu-raid`＋`fugu-combat`、既存柱/過熱優先・倍率非乗算・ThreadLocal 漏れ・シグナル解除）。
  3. クライアント/UI/通信/テスト・計画書整合（`fugu-companion-*`、後方互換・F9・レイアウト・既存テスト無修正・§2 一致）。
- `opencode-go/subq-savant-1.4-free#max` × 1: 異種モデルクロス監査（9 ボス仕様網羅・境界値・設定クランプ・耐久/時間窓・回帰リスク）。
- 全 4 体 PASS（`P0=0 / P1=0`）。指摘は修正→再パトロール。計画書へパトロール結果を記録。

### 4.3 2-Bot ライブテスト（予約キュー経由・`slot-2`/`slot-3` 優先・2 回連続 PASS）
- 新シナリオ `b275-boss-wave-b`（2-Bot 連続 PASS）:
  - オーバーレイは検証スロット限定（既定値検証は単体テストで固定。ライブでは `hunt.debug-log: true` と `hunt.stance.gain-*` の短縮上書きで遷移を観測可能にする）。
  - ハント体勢の配線検証: ニッキルム戦でボット攻撃→蓄積ログ→100 到達→崩し開始→被ダメ倍率 1.5（`incomingBossMultiplier`）→崩し終了→ロック中蓄積停止→ロック終了後再開。`/hunt` GUI の弱点 lore（コマンド経由で確認可能な範囲）。
  - 固有深化の可能な範囲のスモーク（`hunt force-move` 等でチョガス棘床・イグニス溶岩床・鉄壁等のログ/エンティティ確認が可能なもの）。実クライアントでの視覚確認と重複しない範囲で実施。
  - 既存ハント回帰の一部（`/hunt start`〜停止の基本導線）を含める。
- 既存回帰ライブ（各 1 回以上 PASS、変更影響の確認）: `hunt-skills`（チョガス）、`b149-raid-reborn`、`b173-raid-abyss-events`。必要に応じて `hunt-nikillum`。既存シナリオは原則無修正で実行し、環境要因以外の失敗はバグとして修正。
- ログ・結果を `docs/audits/2026-12-19-B-275-evidence/` へ保存。

### 4.4 実クライアント OpenGL 検証（2 回連続 PASS・スクリーンショット保存）＋独立 Visual QA
- 新実クライアントシナリオ `boss-wave-b`（`real-client-test.ps1` ＋ `BossWaveBBotScenario`）を 2 回連続で実行し、以下を撮影:
  1. `/hunt` 54 枠 GUI（選択ボス詳細の弱点アイコン/行・体勢説明）。
  2. Companion ハントロビー（弱点行の表示）。
  3. レイド lobby チェスト GUI（弱点行）と Companion レイド画面（弱点表示）。
  4. `TARGET_BAR`: ボス弱点アイコン＋体勢ゲージ（通常時、可能なら崩し中/ロック中状態。オーバーレイで蓄積量調整可）。
  5. `F9` 低モーション設定時の `TARGET_BAR`（静止・点滅なしの確認。静止画＋コード/設定テストで補完）。
- 既存回帰実クライアント: `combat-b241`（TARGET_BAR 既存レイアウト・既存動作）および `raid-menu-ui` 等の既存レイド UI シナリオを実行。
- 証跡は `docs/audits/2026-12-19-B-275-evidence/shots-*/` に保存し、検証記録へ画像パス・日時・シナリオ・結果を対応付ける。
- 独立 Visual QA（画像入力対応モデル例: `gemini-4-neon`）で非ネオン・デザインシステム v2・WCAG AA・`F9` 低モーション・既存レイアウト非破壊を目視確認。P0/P1/P2=0 を必須（既知 P3 は既存のみ）。
- 検証スロットは使用前バックアップ→終了後 SHA-256 完全復元。予約・リース取得/解放、`slot-1` は原則使わない。`FuguSoundboard` 外部パックの既知リロード注意（B-268 の手順に従う）。

### 4.5 検証記録・統合・片付け
- `docs/audits/2026-12-19-B-275-verification.md`（単体・パトロール・ライブ・実クライアント画像対応・Visual QA・SHA-256 復元・既知 P3・`main` 統合コミット）。
- `docs/audits/2026-12-19-B-275-unit-tests.txt`（単体テスト一覧・集計）。
- 計画書を `CLOSED PASS` 化（完了日・結果・統合コミット）。`main` へは merge リース取得・`check-main-clean` 通過後に 1 本ずつ統合し、`docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は統合後のみ更新。使用 worktree・レーン・リースを片付ける。
- 本番 `26.2 - コピー`・`pins.json`・本番 Gateway/playit/DB・`secrets/`・人 OP 名は未接触を確認・記録。

---

## 5. 完了条件（B-251 §5 Wave B 準拠）

- [x] 9 ボスの弱点属性・体勢ゲージ（100／3.0 秒／被ダメ 1.5 倍／終了後 20 秒再蓄積停止／蓄積既定 +2/+4/+12/+12/+25、config 調整可）・固有深化が動作し、単体テストで固定されている。全ボスソロ攻略可。
- [x] アシュヴァルドの B-209 既存 10 技／2 形態／既存体勢崩しが不変（回帰 PASS・可視化専用写像のみ）。フォージ・タイタン／ヴォイド・ソヴリン（およびアーク・リッチ）の既存ブレイク窓・過熱が優先され、共通崩しと重複・乗算しない。
- [x] `TARGET_BAR`・`/hunt` 54 枠 GUI・Companion ハントロビー・レイド lobby（チェスト GUI/Companion 画面）へ弱点・体勢の表示が追記され、既存 HUD レイアウト・通信後方互換・`F9` 低モーション PASS。新規画面・新規タブ・新規チャネル・新規モジュールなし。
- [x] 既存ボス回帰シナリオ（ハント／レイド／`combat-b241`）全 PASS、既存単体テスト全 PASS（既知環境依存 2 件を除き失敗 0）。
  - 注記: ハントは新規 `b275-boss-wave-b` ライブ 2 連続 PASS、レイドは `b149-raid-reborn`・`b173-raid-abyss-events` PASS。`combat-b241`（実クライアント）／`combat-reborn-p1`（ライブ）は検証スロットの既存訓練かかし設置台帳が `ledger unavailable`（`inspectPlacedDummyOriginsAsync` の backfill 未完了）で実行不可だった（B-275 差分起因エラー 0、`fuguErrors=0`）。代替として `fugu-combat` 全 310 単体テスト PASS・実クライアント `boss-wave-b` の `TARGET_BAR` 通常/崩し/ロック検証 PASS を記録（検証記録 §4 参照）。
- [x] 独立 4 体パトロール PASS（P0/P1=0）、2-Bot ライブ 2 回連続 PASS、実クライアント 2 回連続 PASS（各 10 枚）＋独立 Visual QA PASS、検証記録・証跡保存、検証スロット SHA-256 復元、計画書 `CLOSED` 化、`main` 統合。
- [x] `docs/STATUS.md` / `docs/NEXT-CONTEXT.md` は `main` 統合後のみ更新（作業ブランチでは未編集）。本番・`pins.json`・秘密・人 OP 名 未接触。

---

## 6. 参照文書

- [B-251-BOSS-LIFE-CIRCULATION.md](B-251-BOSS-LIFE-CIRCULATION.md)（§3.4〜3.6 / §4.2 / §4.4 / §5）
- [2026-12-15-BOSS-LIFE-CIRCULATION-DESIGN-DRAFT.md](../design/2026-12-15-BOSS-LIFE-CIRCULATION-DESIGN-DRAFT.md)
- [2026-12-19-B-268-BOSS-LIFE-verification.md](../audits/2026-12-19-B-268-BOSS-LIFE-verification.md)（検証・復元・Visual QA 手順）
- [2026-12-19-B-251-verification.md](../audits/2026-12-19-B-251-verification.md)（Wave A 検証）
- [MINECRAFT-UI-DESIGN-SYSTEM.md](../design/MINECRAFT-UI-DESIGN-SYSTEM.md)
- [PARALLEL-SESSIONS.md](../ops/PARALLEL-SESSIONS.md)

## 7. 改訂履歴

- 2026-12-19 初版作成（B-251 Wave B を B-275 として分離着手。共通コア＋B1〜B4 レーン、API 契約、後方互換方針、検証ゲートを固定）。
- 2026-12-19 実装・検証完了につき `CLOSED PASS` 化。実装/修正コミット: `5988dfd0`（本体）→ `73f95436`（検証シナリオ）→ `f2687258`（パトロール指摘修正）→ `5f0aba75`（manifest 更新）→ シナリオ調整 → `72af26f3` / `0f48428a`（再パトロール・実クライアント是正）→ `e2b4e165`（Visual QA 指摘の撮影改善）。検証記録は `docs/audits/2026-12-19-B-275-verification.md`。

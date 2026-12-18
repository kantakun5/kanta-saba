# ジュークボックス×モブのヘドバン 現行調査メモ（2026-12-18）

- 改番履歴: 2026-12-19 旧 B-259 → B-260（他レーン `feat/b259-cooking-gathering` が B-259 を使用中のため。内容は旧 B-259 修正版と同一、番号表記のみ変更）。
- 目的: ユーザー要望「ジュークボックスとモブのヘドバンをもっと詳しくやりたい」の設計・計画の前提となる現行実装の把握。
- 状態: 現行コード調査完了（2026-12-18 時点の記録）。方向性ヒアリング・計画書作成・数値確定は完了し、B-260 計画書（`docs/batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md`）が正本。本メモは現行コードの初期観察記録であり、実装・承認の根拠ではない。
- 調査対象: `fugu-jukebox` / `fugu-jukebox-core` / `fugu-companion-client` / `fugu-companion-fabric`（現行 `main` `a10a0302`）。

---

## 1. 関係ファイル

| 区分 | ファイル |
|---|---|
| サーバー本体 | `fugu-jukebox/src/main/java/dev/fugu/jukebox/service/MobHeadbangService.java`, `MobHeadbangFilter.java` |
| 実行・登録 | `PlaybackManager.java`（`tickHeadbang20Hz()` が毎tick `tickMainThread` 呼出）, `FuguJukeboxPlugin.java`（20Hz タスク登録・`MobHeadbangService` 生成） |
| 設定 | `fugu-jukebox/src/main/resources/config.yml`（`playback.mob-headbang-*`）, `config/JukeboxConfig.java`（`mobHeadbangDefault/Radius/MaxPerSession/GlobalTickCap`） |
| ビート情報 | `fugu-jukebox-core/.../viz/VizFile.java`（bpm・beatMs 配列・16帯域フレームエネルギー）, `store/LibraryStore.java`（`loadVizFile`） |
| プレイヤー設定 | `fugu-jukebox-core/.../model/PlayerJukeboxSettings.java`（`mobHeadbangEnabled`）, `protocol/JukeboxProtocol.java`（JSON 永続化） |
| コマンド・GUI | `cmd/JukeboxCommand.java`（`/jb headbang [on|off]`・別名 `hb`）, `cmd/JukeboxFallbackGui.java`, `net/JukeboxChannelHandler.java` + `ProtocolAuthRouter.java`（`HEADBANG_TOGGLE`） |
| Companion | `fugu-companion-client/.../jukebox/JukeboxLayoutMath.java`・`JukeboxUiLabels.java`, `fugu-companion-fabric/.../jukebox/JukeboxSettingsScreen.java`・`JukeboxNetworking.java`・`JukeboxClientState.java`（設定トグル） |
| テスト | `fugu-jukebox/src/test/java/dev/fugu/jukebox/service/MobHeadbangFilterTest.java`, `LibraryAndGrabTest.java` ほか、`JukeboxSyncListenClientTest.java`（Companion 側の楽観更新） |
| 実機検証 | `JukeboxV2BotScenario.java` CUT04（ブタ召喚→`|pig.getXRot()| >= 4.0` 確認→スクショ）, B-165 証跡 `04-mob-headbang-world.png` |

---

## 2. 現在の挙動（現行仕様）

### 2.1 実行モデル
- メインスレッド 20Hz（毎tick）。`PlaybackManager.tickHeadbang20Hz()` → `MobHeadbangService.tickMainThread(activeSessions, System.currentTimeMillis())`。
- 対象セッション: `paused` は除外。所有者（`session.ownerUuid()`）の `PlayerJukeboxSettings.mobHeadbangEnabled()` が `false` ならセッション全体のヘドバン停止。ワールド取得不可・対象チャンク未ロードは除外。
- 走査は 4 tick ごと（5Hz）。ジュークボックス位置（`session.x/y/z`）中心に半径 `mob-headbang-radius: 24.0m` の `Mob` を `world.getNearbyEntities(..., e -> e instanceof Mob)` で収集。1tickあたりのスキャン上限は 256 体（`DEFAULT_MAX_SCANNED_ENTITIES_PER_TICK`）。
- 候補選定は `MobHeadbangFilter.selectForTick` が決定論的に実施：重複排除・距離昇順・per-session 上限 32・global tick 上限 64。セッションは `activeSessions()` の順。

### 2.2 対象除外（deny-by-default）
`MobHeadbangFilter.isEligible` で以下をすべて除外：
- 死亡/無効、`Boss` インターフェース持ち、無敵、`hasAI=false`、silent、リード（`isLeashed`）、乗車中、乗客あり、睡眠中、テイム済み（`Tameable.isTamed() || getOwnerUniqueId()!=null`）、座っている（`Sittable.isSitting()`）、カスタム名付き村人/行商人。
- EntityType: `PLAYER`, `ENDER_DRAGON`, `WITHER`, `WARDEN`, `ELDER_GUARDIAN`, `ARMOR_STAND`。
- PDC の namespace/key に含む場合: `fugu-raid`, `fugu_raid`, `fugu-rpg`, `fugu_rpg`, `fugu-villager-bridge`, `fugu_villager_bridge`, `fugu-mob-bridge`, `fugu_mob_bridge`, `citizens`, `npc`。
- スコアボードタグに含む場合: `raid`, `boss`, `npc`, `trader`, `fugu_raid`, `fugu_rpg`, `fugu_villager`。

### 2.3 ビート解析（`BeatSnapshot`）
- `.viz`（`VizFile`、`FGVZ` v1）を `libraryStore.loadVizFile(audioHash)` で取得。VANILLA_DISC は `audioHash()` が空のためフォールバック。
- `.viz` がある場合:
  - `onBeat` = `viz.isBeatNear((int) posMs, 110ms)`（beatMs 配列の±110ms以内）。
  - `bassEnergy01` = 16帯域のうち低域 4 帯域（band 0〜3）の現在フレームの平均 / 255。フレームは 50ms 既定（`frameStepMs`）。
  - `bpm` = `.viz` の値（40 < bpm < 240 の範囲外は 120 扱い）。
- `.viz` 無しの場合: 120BPM・500ms 周期の簡易フォールバック（`posMs % 500 < 110` で onBeat、energy 0.65/0.35）。

### 2.4 動き（`applyHeadbang`）
- `beatPeriodMs = 60000 / max(60, bpm)`、`phase = 2π * (posMs % period) / period`、`energy = max(0.55, bassEnergy01)`。
- `onBeat` 時: `targetPitch = 26 + energy * 14`（26〜40°、下向きヘドバン）。
- 非 onBeat 時: `targetPitch = -24 * sin(phase) * energy`（上向き〜下向きの往復）。
- コードは `lookAt` で視線方向を操作する。頭だけが動くか、体やAIに影響しないかは、この静的調査では確認していない。
- 小ホップ処理は `fallDistance` を直接変更しない。通常の物理挙動や実際の落下ダメージは未検証。

### 2.5 設定・トグル
- `config.yml` `playback`: `mob-headbang-default: true`, `mob-headbang-radius: 24.0`, `mob-headbang-max-per-session: 32`, `mob-headbang-global-tick-cap: 64`（`JukeboxConfig` が clamp: radius 2〜64 / perSession 1〜64 / global 1〜128）。
- 所有者単位トグル: `/jb headbang [on|off]`（別名 `hb`）→ `PlayerJukeboxSettings.mobHeadbangEnabled` を保存。Companion 設定画面のトグル（`HEADBANG_TOGGLE`、楽観更新）、fallback GUI にもトグルあり。既定値は `mob-headbang-default`。
- セッションの所有者設定のみ参照。聴取者（同期聴取・周囲のプレイヤー）ごとの個別設定はない。

### 2.6 検証の現状
- 単体: `MobHeadbangFilterTest`（対象判定・上限・安全ホップ・テイム済み除外・選定）、`LibraryAndGrabTest`（設定永続化）、Companion 側 `JukeboxSyncListenClientTest`（楽観トグル）。
- 実機: `JukeboxV2BotScenario` CUT04 で召喚ブタの `|xRot()| >= 4.0` を確認＋静止画 `04-mob-headbang-world.png` 1 枚（B-165 証跡 14 カット内）。連続フレームでのビート同期検証は現状なし。

---

## 3. 伸びしろ・拡張候補（設計の土台）

1. **モブごとの個性・振り付け**: 現状は全モブ一律の pitch 往復＋小ホップ。種別（四足/二足/クモ/スライム/浮遊等）・サイズ・体型に応じた振幅/周期/動作（左右振り・体揺れ・伸缩・回転等）、群れの位相ずれ（近いモブはシンクロ、少しずつ波をずらす）など。
2. **曲反応の深化**: 現状は onBeat/bass/BPM の3値。16帯域の活用、サビ/静寂/ドロップのエネルギー包絡、BPM 変化、ビート間の補間・イージング、小ホップより大きい「ジャンプ」の条件など。
3. **演出・視覚フィードバック**: ビート同期の音符/パーティクル/足元リング/衝撃波/サウンド/ライト演出。サーバーコスト上限と同居プレイヤー負荷の設計が必要。
4. **参加・遊び要素**: プレイヤーも一緒に踊るエモート、ヘドバン中のモブが集まる、テイム済みペットの参加可否、実績/図鑑/報酬など（新機能は数値・仕様確認が必要）。
5. **設定・UI の詳細化**: 強さ/範囲/モブ種別/曲調別のオンオフ、聴取者側設定、Companion 設定画面・`/jb` サブコマンドの拡充。
6. **検証・証拠の充実**: 実機スクリーンショット/Animated WebP/継続時間・位相の実測、回帰テスト追加。

---

## 4. 基準版の保護・安全面（歴史記録）
- 基準版の除外一覧。B-260で候補となる立ちペット・名前付きの通常村人/行商人は、後続の承認済み仕様だけを適用する。保護タグ付きNPC等の除外は維持する。
- 半径 24m・32/セッション・64/グローバル/チック・スキャン 256 の負荷上限。
- 小ホップは0.18で `fallDistance` を直接変更しない。これだけでは実ゲームで落下ダメージ0や頭だけの回転を保証しない。それらは独立した実機観測が必要。
- 所有者のOFFは自分の再生に由来する処理を止める。他の所有者や聴取者ごとの描画には適用されない。

## 5. 次のステップ
1. 方向性は提出された計画に基づく。現行観察と新仕様を区別する。
2. [B-260計画書](../batches/B-260-JUKEBOX-MOB-HEADBANG-EXPANSION.md) が新仕様の正本。12/19本人が数値一式を確定。着工は引き続き保留。
3. 静的監査と、本人による数値・版/SHAの着工承認は別。検証は非本番予約枠の別承認後。
4. 証跡と独立再監査結果を責任者が確認してから別途CLOSEDを判断する。本メモは実測・承認の証拠ではない。

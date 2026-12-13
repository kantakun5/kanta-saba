# B-217: 3D コイントス対戦（目の前のプレイヤーへ即勝負 /cointoss）

- **Branch / Worktree**: `feat/b217-lounge-cointoss-duel` (`fugu-wt/wt-b217-lounge-cointoss-duel`)
- **Module**: `fugu-lounge` + `distribution/spikes/lounge-models` + `distribution/resourcepack/FuguLounge3D.zip`
- **Status**: `CLOSED`（2026-12-10 `main` 統合 `d7fb7d95`）

## 1. ユーザー確定仕様
1. **仕掛け方**: コマンドのみ（誤爆ゼロ）
   - 独立コマンド `/cointoss`（エイリアス: `/ct`, `/toss`, `/coinflip`）＋ `/lounge cointoss` / `/lounge ct` 委譲
   - `/cointoss`（引数なし）: 目の前（同一ワールド・距離 8.0m 以内・視線方向コーン内・最短優先）のプレイヤーを自動検出し、クイック設定GUI（27枠）を開く
   - `/cointoss <相手>` : 指定プレイヤー宛（同一ワールド・16.0m 以内）にクイック設定GUIを開く
   - `/cointoss <相手> <賭け金> [表|裏|heads|tails] [1|3|bo1|bo3]` : GUI なしで即座に挑戦状を送信（デフォルト: 表・1本勝負）
   - `/cointoss accept [相手]` / `/cointoss decline [相手]` / `/cointoss cancel` : 招待の受諾・辞退・取り消し（チャットにワンクリック `[✔ 受ける]` / `[✖ 断る]` ボタン、30秒タイムアウト）
   - `/cointoss solo [表|裏]` : 1人用お遊びトス（無料・3Dコイン弾き上げ演出＋結果表示）
2. **賭け金・経済ルール**:
   - **0（無料）〜 50,000コイン**（プリセット: `0 / 100 / 500 / 1,000 / 5,000 / 10,000 / 50,000`、任意整数 0〜50,000 も可）
   - 既存 `WagerEscrowCoordinator.lockBoth` / `settleWinner` / `refundBoth` による **PvP 同額ロック・手数料 0%・SOURCE/SINK ゼロ**
   - 6種目クロスゲーム排他（ビリヤード／ダーツ／カード・ポーカー／ルーレット／ブラックジャック／コイントス）＋ `escrow.isSettling` チェック＋禁止ワールド（`fugu_raid` 等）拒否
   - トス開始後に片方が切断してもサーバー側でトスを完遂して正当な勝者へ精算。サーバー停止（`onDisable`）時は未決着エスクローを `refundBoth` で全額返金。
3. **勝負形式**:
   - **1本勝負（BO1）**: 1回トスして当たった方の即勝利
   - **2勝先取（BO3・最大3本）**: 先に2勝した方の勝利（連続トス・頭上スコア表示）
   - `SecureRandom` による厳密 50/50 抽選

## 2. 3Dモデル＆ワールド演出契約（Lane 1A ↔ Lane 1B 共有）
- Resource Pack: `distribution/resourcepack/FuguLounge3D.zip` (`fugu_lounge` namespace)
- Item Model IDs（Paper `ItemMeta.setItemModel(NamespacedKey("fugu_lounge", ...))`）:
  - `fugu_lounge:cointoss_coin` : 両面一体3D厚肉コイン（上面＝黄金フグ紋章「表」、下面＝銀月紋章「裏」、側面＝金ギザギザ縁取り）
  - `fugu_lounge:cointoss_coin_heads` : 表アイコン用モデル（GUI・表表示用）
  - `fugu_lounge:cointoss_coin_tails` : 裏アイコン用モデル（GUI・裏表示用）
- World 3D Visuals (`CoinTossVisuals`):
  - 2人の中間地点（`solo` は前方 2.0m）で `ItemDisplay`（`fugu_lounge:cointoss_coin`）を放物線（最大 +2.2m）で弾き上げ＆高速縦回転→減速→表/裏がピッタリ見える角度で着地静止
  - 頭上 `TextDisplay` で対戦カード・表裏・BO3スコア・勝者＆獲得コインを表示＋サウンド＆パーティクル演出

## 3. 検証・完了基準
- `FuguLounge3D.zip` 検証: Z-fighting 0、バックスラッシュ 0、既存131モデル完全維持＋新3モデル＝計134モデル
- `:fugu-lounge:test :fugu-lounge:jar --no-daemon` 全テスト PASS（既存168件＋新規ユニットテスト）
- 独立 Patrol レビュー PASS（P0=0 / P1=0 / P2=0）
- 実機 OpenGL 連写アニメーション撮影（`b217-cointoss-duel.webp`＋キー静止画）＆視覚確認

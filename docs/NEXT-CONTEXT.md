# NEXT-CONTEXT — いまの状態・やらないこと（2026-12-05）

更新: 2026-12-05  
役割: **このファイルだけ 1 回読めば、いまの状態と「触らないこと」が全部わかる** 引き継ぎサマリー。詳細な設計・履歴は各計画書と [STATUS.md](STATUS.md) へ。

---

## 0. 最初に読む順番

1. **このファイル**（いまの状態・完了済み・やらないこと・次の一手）
2. [AGENTS.md](../AGENTS.md)（絶対禁止事項・UAC 禁止・複数セッション並列ルール）
3. [STATUS.md](STATUS.md) の冒頭「いまここ」（実装進捗の正本）
4. 初回／迷ったときは [OPENCODE-HANDOFF.md](OPENCODE-HANDOFF.md)、着手時は対象バッチ計画書（`docs/batches/`）

返事・質問・報告・計画書はすべて日本語で書く。この文書とログ・ユーザーの最新発言が食い違ったら、**ログとユーザーの最新発言を優先**する。

---

## 1. いまの到達点（2026-12-05 結論）

- **戦闘系（`B-131`〜`B-136` 全 PASS）**:
  - 全 6 職（ハンター・ウォーリアー・メイジ・アサシン・プリースト・ネクロマンサー）・48 スキル・48 進化・96 モーション JSON を実装済み。
  - Web 3D Studio、肩越しカメラ、MMO ドラッグ HUD 編集、458 ノード 3 ツリー放射状ルーンツリー（解放/装備分離・インベントリ横バフ表示）まで実クライアント＆目視 QA 完了。次は **`B-137`**（全 96 スキル拡張）。
- **経済・ショップ系（`B-140`〜`B-145` 全 PASS）**:
  - `B-140` 緊急止血 → `B-141` コア/国庫分離/Oracle 同期/Jobs 累積課税を完了。
  - `B-142` 旧 `fugu-server-shop` を `fugu-villager-bridge`（`/shop` 9 人ハブ）へ完全統合廃止。
  - `B-143` 周辺 13 モジュール堅牢化 → `B-144` `rollback-26.2.ps1`/epoch 安全化＆27 モジュール 1,215/1,215 PASS。
  - `B-145` ショップ専用 3D UI＆AI 自由交渉値切り＆代表 3 商人刷新まで完了。次は目視後に **残り 6 商人 3D Phase 2**。
- **レイド系（`B-130 P0/P1` CLOSED）**:
  - `fugu-raid` ボイドワールド、日照センサー階層移動、3×4 の 12 モジュール生成・戦利品チェストまで検証済み（`raid.enabled: false` 保護）。次は **`B-130 P2`**（マルチコア生成・バッチ配置）。
- **並列開発・検証基盤（`T-PARALLEL-COORD` CLOSED PASS）**:
  - worktree 別 `fugu-build` 自動分離、`distribution/artifacts` 自動リンク、`fugu-coord.ps1` 予約キュー、検証 3 スロット体制を確立し、実 Paper 2 台同時稼働 2/2 PASS。
- **メディア・外部速度の結論（`B-095`〜`B-099` CLOSED）**:
  - `Minecraft.getCurrentServer().ip` が loopback（`127.0.0.1` / `localhost` / `::1`）のときだけ `127.0.0.1:8787` へ短絡し、失敗時は公開 Asia URL `http://practically-terrier.tun.ply.gg:58136` へフォールバック。
  - **外部プレイヤーは公開 URL 経由のためローカルと同じ速さにはならない**（2MB 圧縮と `[画像]` 即時行で実用済み）。

---

## 2. 現行環境と確認済み／未確認

- **本番サーバー**: `C:\Users\12100f\Desktop\26.2 - コピー`（25565 / playit `atoms-buy.tun.ply.gg`）。
  - **完全未変更**。`B-092` 本番配備はその会話でのユーザーの明示 OK 待ち（`companion-required=false` 維持）。
- **検証 3 スロット**（Paper `26.2-87` / JDK `C:\fugu-work\tools\jdk-25` / Gradle `C:\gradle-home-fugu` / Gateway `127.0.0.1:8787`）:
  - `slot-1`: `C:\Users\12100f\Desktop\26.2`（1123 / RCON 25575 / 補助 8165-8167、`priority=9` 人間確認用に温存）
  - `slot-2`: `%LOCALAPPDATA%\fugu-verify\slot-2`（1124 / RCON 25576 / 補助 8265-8267、`priority=1` AI 第 1 候補）
  - `slot-3`: `%LOCALAPPDATA%\fugu-verify\slot-3`（1125 / RCON 25577 / 補助 8365-8367、`priority=2` AI 第 2 候補）
- **Companion**: `FuguCompanion-0.1.6-S9.jar`（検証環境＆`%APPDATA%\.minecraft\mods\` 配置済み、`src/clientBot/` 隔離で本番 JAR 混入 0 件）。
  - `distribution/client-installer/pins.json` は `B-092` OK まで触らない。
- **確認済み／未確認**:
  - 自動単体テスト・2-Bot・実クライアント Bot・独立パトロール・目視 Visual QA まで全通過。
  - **ユーザー帰宅後の実機手触り確認待ち**: [USER-REAL-CLIENT-TEST-CHECKLIST.md](ops/USER-REAL-CLIENT-TEST-CHECKLIST.md)（および `B-145` 代表 3 商人の 3D 目視）。

---

## 3. もうやらなくていいこと（再調査・再設計しない）

- **`fugu-server-shop` の復活**: `B-142` で `fugu-villager-bridge` へ完全統合し廃止済み。戻さない。
- **`B-110` 撤去済み Hunt 経路**: 全オンライン seed・別ワールド強制 TP・30 秒在席報酬・Mythic 経路・22:00 自動開始は削除済み。
- **`B-120` 撤去済み専用ボス案**: 2 フェーズ・ボスバー・40×40 アリーナは撤去。自然湧きイカれモブ＋参加者分配で確定。
- **`B-095`〜`B-099` 確定済みメディア仕様**: 公開 URL 通知・サムネ 200×72 px・12 引数 `blit` 全体プレビュー・loopback 短絡＆公開 URL フォールバック・Asia トンネル・2MB 圧縮は確定済み。
- **`D-066` ルーン他スポーク**: 停止決定済み。再開しない。
- **`B-110` ボス周りの死にコード**: `incomingMultiplier` 等はボス深掘り用に温存。今は消さない。
- **`B-120` LevelledMobs テスト湧き HP 上書き**: `/elite spawn` テスト個体の挙動は保留中。
- **`B-131`〜`B-136` / `B-140`〜`B-145` の確定済み基盤**: PoE 3 ツリー・解放/装備分離・SINK 統一・国庫分離・epoch 管理・`rollback-26.2.ps1` は再設計しない。

---

## 4. いまはやらないこと／触ってはいけないもの

- **本番環境**: `C:\Users\12100f\Desktop\26.2 - コピー`、`pins.json`、本番 Gateway・playit 設定は `B-092` の明示 OK まで不干渉。
- **秘密ファイル**: キー、webhook URL、`*.secret`、`secrets/`、`ai-worker/` の中身を読まない・出さない・コミットしない。
- **プレイヤーデータ**: プレイヤー DB、`playerdata`、`bags.yml` をコピー・上書き・移行しない。
- **デザイン領域**: 見た目、`docs/design/*-COPY.md` の書き換え、サイト、素材の独自変更禁止（仮文を入れたら結果欄に記録）。
- **凍結プロトコル**: `HelloC2S (0.1.0)`、`fugu:media_*` v1、`FCS1`、`FCI1`、`FCM1`、`FCA1`、`FCT1`、`FCR1`、`FSH1`、`FSA1` を互換破壊しない。
- **運用安全**:
  - 稼働中 `.minecraft/mods` の JAR 差し替え禁止
  - コミット時の `distribution/resourcepack/FuguGachaTickets.zip` 除外＆無断 push 禁止
  - **UAC（管理者昇格）絶対禁止**

---

## 5. 次に進める候補

- **`B-137`**: 戦闘拡張（各職 16 スキル＝全 96 スキル＆ボス/精英ドロップ拡張）
- **`B-145` Phase 2**: 代表 3 商人のユーザー目視確認後、残り 6 商人（`weapons` / `armor` / `food` / `ores` / `magic` / `blocks`）の 3D 刷新
- **`B-130 P2`**: モジュール式レイドのマルチコア生成・バッチ配置・抽出ルール
- **`B-092`**: 本番配備（ユーザー実機確認＋その会話での明示 OK 取得後）

---

## 6. 最小参照リンク

- 入口・正本:
  - [AGENTS.md](../AGENTS.md)
  - [OPENCODE-HANDOFF.md](OPENCODE-HANDOFF.md)
  - [STATUS.md](STATUS.md)
- 並列・検証・目視:
  - [PARALLEL-SESSIONS.md](ops/PARALLEL-SESSIONS.md)
  - [LIVE-TEST.md](ops/LIVE-TEST.md)
  - [USER-REAL-CLIENT-TEST-CHECKLIST.md](ops/USER-REAL-CLIENT-TEST-CHECKLIST.md)
- 主な計画書:
  - [B-136](batches/B-136-RUNE-TREE-SYSTEM.md) / [B-145](batches/B-145-SHOP-UI-AI-HAGGLE-TRADER-V2.md) / [B-144](batches/B-144-ECONOMY-WAVE4-DEPLOY-AND-FINAL-VERIFY.md)
  - [B-130](batches/B-130-MODULAR-RAID.md) / [B-092](batches/B-092-PROD-DEPLOY.md) / [T-PARALLEL-COORD](batches/T-PARALLEL-COORD.md)

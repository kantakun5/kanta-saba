# Fugu Platform

Minecraft Java Edition 26.2 / Paper + Fabric Companion monorepo。

サーバー参加には **Fugu Companion（Fabric 26.2 Mod）の導入が必須**（バニラ未導入では参加不可。今後の新機能・UI も Companion 導入前提で設計してよく、非 Mod 向け代替チェスト GUI の新規作成は必須としない）。

## 実装規模（LOC）

最終集計: 2026-12-21（`main` / `fcf26a55` 時点、空行込みの物理行数）

- **テキスト合計: 5,885,115 行**（17,410 ファイル）
- **実装コード: 2,053,680 行**（Java / JavaScript / PowerShell / Python / Kotlin(.kts) / SQL / Shell / Batch / ビルド設定 等）
- 集計方法: Git 追跡テキストファイルを物理行数で集計（画像・音声・3D バイナリ・JAR/ZIP・DB 等は除外、空行込み、UTF-16 BOM 付きテキストは含む）。基準コミット時点のスナップショットで、その後のコミットや作業ツリー差分により再集計値は変動します。再集計は `node distribution/scripts/measure-loc.mjs`（`--markdown` でこの形式を出力）。

| 言語 | ファイル数 | 行数 | 割合 |
|---|---:|---:|---:|
| JSON | 2,877 | 2,784,272 | 47.31% |
| Java | 4,699 | 1,735,579 | 29.49% |
| .bbmodel | 35 | 435,524 | 7.40% |
| .log | 1,301 | 197,213 | 3.35% |
| Markdown | 2,112 | 194,024 | 3.30% |
| JavaScript | 230 | 166,442 | 2.83% |
| XML | 5,257 | 142,573 | 2.42% |
| PowerShell | 140 | 109,317 | 1.86% |
| Python | 24 | 38,321 | 0.65% |
| Text | 277 | 34,183 | 0.58% |
| CSV | 22 | 17,461 | 0.30% |
| YAML | 170 | 12,606 | 0.21% |
| CSS | 8 | 8,972 | 0.15% |
| Kotlin | 59 | 3,198 | 0.05% |
| HTML | 18 | 3,075 | 0.05% |
| その他 | 181 | 2,355 | 0.04% |

※ JSON はモーション・リソースパック・モデル定義・監査データを多く含み、`.bbmodel` は JSON 形式の 3D モデル（Blockbench）です。

## はじめに（入口案内）

AI エージェント・開発者が最初に確認する入口文書です。

1. **[AGENTS.md](AGENTS.md)** — OpenCode 運用ルール・保護ルール（本番/本番DB/秘密/ボット/管理者操作事前確認）・環境＆コマンド・複数セッション並列ルール
2. **[docs/NEXT-CONTEXT.md](docs/NEXT-CONTEXT.md)** — いまの状態、最新完了ライン、やらないこと、次にやること
3. **[docs/STATUS.md](docs/STATUS.md)** — 実装進捗の正本、現行 44 モジュール表、現役残件、ランタイム＆ピン
4. **[docs/ops/PARALLEL-SESSIONS.md](docs/ops/PARALLEL-SESSIONS.md)** — 複数セッション並列開発・worktree 隔離・3 スロット予約キュー運用ガイド

その他の主要案内:

| 層 | 場所 |
|----|------|
| ドキュメント地図・鮮度ルール | [docs/README.md](docs/README.md) |
| 実装計画書（バッチ正本） | [docs/batches/README.md](docs/batches/README.md) |
| 元ルートとの対応 | [docs/progress/ROUTE-VS-NOW.md](docs/progress/ROUTE-VS-NOW.md) |
| S4+ ゲート定義 | [docs/ROADMAP-S4-S10.md](docs/ROADMAP-S4-S10.md) |
| 設計台帳 | [plans/INDEX.md](plans/INDEX.md) |
| 配布・スクリプト・証拠 | `distribution/` |

## Runtime homes（本番・検証 3 スロット）

**本番と検証を絶対に取り違えない。** 本番への配備はユーザーが明示的に OK を出した会話でのみ行う。

| 環境 / スロット | パス | Paper / RCON / 補助ポート | 用途 |
|---|---|---|---|
| **本番**（友達用） | `C:\Users\12100f\Desktop\26.2 - コピー` | `25565` | 本番（予約キュー対象外・絶対保護） |
| **検証 `slot-1`** | `C:\Users\12100f\Desktop\26.2` | `1123` / RCON `25575` / `8165-8167` | `priority=9`（人間確認用に温存。`stage-prod-26.2.ps1` 無指定時既定） |
| **検証 `slot-2`** | `%LOCALAPPDATA%\fugu-verify\slot-2` | `1124` / RCON `25576` / `8265-8267` | `priority=1`（AI `-Target auto` 第 1 候補） |
| **検証 `slot-3`** | `%LOCALAPPDATA%\fugu-verify\slot-3` | `1125` / RCON `25577` / `8365-8367` | `priority=2`（AI `-Target auto` 第 2 候補） |

- 3 スロット初期化・再同期: `distribution/scripts/verify-slots-init.ps1`（初回作成 / `-Refresh` で `slot-1` から再同期）
- 統合リソースパック（`B-219`）: `distribution/scripts/build-unified-resourcepack.ps1` で静的 3 パック（`fugu-gacha` / `fugu-lounge` / `fugu-potions`）を `FuguUnifiedPack.zip` へ統合し、`FuguCore` が単一ポート（`slot-1=8165` / `slot-2=8265` / `slot-3=8365`）で配信（動的 2 パック `FuguRpg=8166/8266/8366`・`FuguSoundboard=8167/8267/8367` は分離維持）
- ステージ配備: `distribution/scripts/stage-prod-26.2.ps1`（事前自動バックアップ・重複 JAR 掃除付き）
- 安全ロールバック: `distribution/scripts/rollback-26.2.ps1`（SHA-256 照合・DB 非接触・`controlEpoch` 安全前進）
- 起動: 各フォルダの `start.bat`（JDK: `C:\fugu-work\tools\jdk-25`）
- Pins: Paper `26.2-87` ほか → `distribution/artifacts.lock.json` と [docs/STATUS.md](docs/STATUS.md)

## Prerequisites & Build

- Temurin JDK 25（`tools/jdk-25` 可）
- Windows では日本語パス回避のため ASCII junction 推奨:

```powershell
cmd /c mklink /J C:\fugu-work "$PWD"
$env:JAVA_HOME = "C:\fugu-work\tools\jdk-25"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$env:GRADLE_USER_HOME = "C:\gradle-home-fugu"
cd C:\fugu-work
.\gradlew.bat check
```

- **ビルド出力先（worktree 自動分離）**: `%LOCALAPPDATA%\Temp\fugu-build\<slug>-<hash8>\<module>`（`build.gradle.kts` と `distribution/scripts/fugu-env.ps1` が同一の決定論アルゴリズムで自動分離するため、複数 worktree で同時ビルドしても成果物が衝突しない）
- **`distribution/artifacts` 自動解決**: `FUGU_ARTIFACTS_DIR` → worktree 内の `distribution/artifacts` → メインリポジトリの `distribution/artifacts` → `C:/fugu-work/distribution/artifacts` の順で自動解決（`fugu-coord.ps1 lane-register` 実行時にも自動準備される）

## Modules（全 44 モジュール）

`settings.gradle.kts` 準拠の現行 44 モジュール構成（旧 `fugu-server-shop` は B-142 で `fugu-villager-bridge` へ完全統合し廃止済み）。

### Core / 基盤・運用（8）

| Module | Role |
|---|---|
| `fugu-contracts` | IDs, Money, state namespaces, codecs |
| `fugu-core-api` | Versioned Bridge → Core service APIs |
| `fugu-core-paper` | `FuguCore` SQLite DB / 経済・Oracle・トレーダー状態サービス |
| `fugu-core-plugin` | Paper 本番プラグイン（報酬・mailbox・日数モブ・`/fuguprice`・統合リソースパック単一ホスト `/fugu pack` 等） |
| `fugu-controller` | External lifecycle / desired-state snapshot (`controlEpoch`) |
| `fugu-identity-registry` | Person correlation |
| `fugu-audit-sink` | External audit sink |
| `fugu-preflight` | Release verifier（BOM / SHA-256 検証） |

### Companion / Media（5）

| Module | Role |
|---|---|
| `fugu-companion-bridge` | Companion handshake (server) |
| `fugu-companion-client` | Companion 共有 HUD / 戦闘・ルーン・ショップ契約 & codec |
| `fugu-companion-fabric` | 参加必須クライアント Mod（Fabric Companion Mod・`src/clientBot/` に実クライアント Bot を隔離） |
| `fugu-media-gateway` | S9 外部 MediaGateway（画像/GIF/WebP 送受信・圧縮） |
| `fugu-media-bridge` | S9 MediaGateway Paper bridge（メタデータのみ） |

### 経済・店舗・取引（12）

| Module | Role |
|---|---|
| `fugu-vault-bridge` | VaultUnlocked 互換ブリッジ |
| `fugu-rewards-bridge` | 報酬 → Core 操作ブリッジ |
| `fugu-jobs-bridge` | Jobs MONEY → Core SOURCE + 日次累進課税（`/tax`） |
| `fugu-villager-bridge` | 統合ショップ（`/shop` 9 人ハブ・3D UI・AI 自由交渉・Oracle/闇市/ポーション） |
| `fugu-sign-shop` | 看板チェストショップ（`/fugushop`、Core hold/capture・2% 税） |
| `fugu-trade` | プレイヤー間直接取引 `/trade` GUI（Core hold/capture） |
| `fugu-auction` | チャット入札オークション `/auction`（Core hold/capture） |
| `fugu-market` | ふぐコイン株式・為替市場（`/market`） |
| `fugu-gacha` | ガチャ（100% SINK） / カジノ（BJ・スロット・Coinflip） |
| `fugu-holdings` | プレイヤー・コンテナアイテム保有量集計（Oracle 用） |
| `fugu-minion-bridge` | AxMinions 連携チェスト自動売却ブリッジ |
| `fugu-bags` | レアリティ別バックパック（仮想スタック） |

### 経済 AI Proposal（3）

| Module | Role |
|---|---|
| `fugu-proposal-contract` | 経済価格提案ドキュメント契約 & バリデーション |
| `fugu-economy-proposal-worker` | 提案ワーカー（Jev / ヒューリスティック、proposal-only） |
| `fugu-proposal-bridge` | 提案取り込み・デュアル承認・Oracle 反映ブリッジ |

### 戦闘・RPG・UX・連携（16）

| Module | Role |
|---|---|
| `fugu-combat` | 6 戦闘職・60fps モーション・458 ノード 3 ツリー放射状ルーン・訓練かかし・精英 |
| `fugu-raid` | モジュール式レイドマップ（`fugu_raid` ワールド・`/raid`） |
| `fugu-rpg` | 生涯 XP / 生活職スキル / ハントボス |
| `fugu-mob-bridge` | 自然湧き強化モブ（イカれモブ）・頭上 HP 名札 |
| `fugu-enchant-bridge` | 非対応アイテムへのバニラエンチャント拡張 & 付与保護 |
| `fugu-potions` | 23 種霊薬＆専用 3D「禁断の錬金炉」（視野・重力・サイズ等） |
| `fugu-crafting` | 作業台レベル・クラフトアフィックス付加 |
| `fugu-soundboard` | ヤギ角笛サウンドボード（`/soundboard`） |
| `fugu-player-ux` | RTP / 魔法の鏡 / ペット / デス座標・デスキープ / 所持金トップ |
| `fugu-command-hub` | `/menu` クリックハブ & `/bukka` 物価かご |
| `fugu-discord-hub` | S4 Discord link gate + chat bridge |
| `fugu-test-harness` | E2E / fault fixtures |
| `fugu-jukebox-core` | Jukebox 純 Java 契約・プロトコル・Ogg/Opus DSP・10 バンド EQ・同期ドリフト・SSRF 防御 |
| `fugu-jukebox` | Paper ジュークボックス（設置/背負い・同期聴取・再生バー 5 デザイン・曲検索＆サブスク連携） |
| `fugu-lounge` | Fugu Lounge（3D ビリヤード・ダーツ・カード・ポーカー・ルーレット・BJ・コイントス・チンチロリン） |
| `fugu-fishing` | Fugu Fishing（56 種魚図鑑・生きている水槽＆魚拓・10 分大会・専用石造り UI） |

## Distribution

- `distribution/artifacts.lock.json` — artifact BOM
- `distribution/manifests/` — platform manifests
- `distribution/scripts/` — coord / verify-slots-init / build-unified-resourcepack / stage / rollback / live-test / real-client-test / preflight / pin
- `distribution/spikes/evidence/` — ライブ・実クライアント・検証証拠
- `distribution/packwiz/` — client pack（Fabric Companion）
- `distribution/client-installer/` — プレイヤー向けワンクリック（`Install.bat`）

## Safety defaults

Production `ACTIVE`（フル D-022）は dual human approval 等を要求。  
現行の薄いサーバー仕上げは **ファイル controller snapshot = ACTIVE** で経済を開く（設計フルセットではない）。  
参加は **Fugu Companion 必須（`companion-required: true` 既定）**。`B-200`（2026-12-07・`main` 統合 `030feea2`）で Paper/Fabric 26.2 の configuration-phase hello ゲートを実装＆実機 2 回連続検証済み。  
本番 `C:\Users\12100f\Desktop\26.2 - コピー` はユーザーの明示 OK がある会話でのみ変更可。

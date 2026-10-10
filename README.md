# Fugu Platform

Minecraft Java Edition 26.2 / Paper + Fabric Companion monorepo.

## いまどこまで？（進捗の正本）

**→ [docs/STATUS.md](docs/STATUS.md)**

S0〜S10 の **縦スライス**は閉じた。フル D-022（Companion 必須・dual approval・完全 FSM）は後回し。  
いまの位置: [docs/progress/ROUTE-VS-NOW.md](docs/progress/ROUTE-VS-NOW.md)。次の作業: [docs/STATUS.md](docs/STATUS.md)。  
進行中の計画: [docs/batches/B-055-AUCTION-SPIKE.md](docs/batches/B-055-AUCTION-SPIKE.md)。  
書類の置き場・鮮度ルールは [docs/README.md](docs/README.md)。

| 層 | 場所 |
|----|------|
| 実装進捗 | `docs/STATUS.md` |
| 実装計画書 | `docs/batches/` |
| 元ルートとの対応 | `docs/progress/ROUTE-VS-NOW.md` |
| バッチ記録 / S5〜S10 ゲート | `docs/progress/` |
| 設計台帳 | `plans/`（入口: `plans/INDEX.md`） |
| S4+ ゲート定義 | `docs/ROADMAP-S4-S10.md` |
| 配布・証拠 | `distribution/` |

## Runtime homes

混同しない。stage 既定は **検証**。

| | パス |
|--|------|
| **本番**（友達） | `C:\Users\12100f\Desktop\26.2 - コピー` |
| **検証**（stage 既定） | `C:\Users\12100f\Desktop\26.2` |
| Stage | `distribution/scripts/stage-prod-26.2.ps1` |
| 起動 | 各フォルダの `start.bat`（JDK: `C:\fugu-work\tools\jdk-25`） |
| Pins | Paper 26.2-87 ほか → `distribution/artifacts.lock.json` と `docs/STATUS.md` |

## Prerequisites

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

Build outputs → `%LOCALAPPDATA%\Temp\fugu-build\<module>`

## Modules

| Module | Role |
|---|---|
| `fugu-contracts` | IDs, Money, state namespaces, codecs |
| `fugu-core-api` | Versioned Bridge → Core service APIs |
| `fugu-core-paper` | `FuguCore` DB / services |
| `fugu-core-plugin` | Paper 本番プラグイン（S0〜S3 仕上げ） |
| `fugu-controller` | External lifecycle / desired-state snapshot |
| `fugu-identity-registry` | Person correlation |
| `fugu-audit-sink` | External audit sink |
| `fugu-preflight` | Release verifier |
| `fugu-companion-bridge` | Companion handshake (server) |
| `fugu-companion-client` | Companion 共有 HUD / protocol |
| `fugu-companion-fabric` | Fabric Companion（packwiz / installer。本番必須は default false） |
| `fugu-vault-bridge` | VaultUnlocked compatibility |
| `fugu-rewards-bridge` | Reward → Core operations |
| `fugu-discord-hub` | S4 Discord link gate + chat bridge |
| `fugu-test-harness` | E2E / fault fixtures |
| `fugu-jobs-bridge` | Jobs MONEY → Core SOURCE |
| `fugu-gacha` | Gacha / casino / slots |
| `fugu-rpg` | Lifetime XP, attack runes, job skills, hunt |
| `fugu-bags` | Rarity backpacks（検証のみ） |
| `fugu-command-hub` | `/menu` click hub |
| `fugu-trade` | Direct `/trade` GUI（Core hold/capture） |

全モジュールは `settings.gradle.kts`。役割の短い表は [docs/STATUS.md](docs/STATUS.md)。

## Distribution

- `distribution/artifacts.lock.json` — artifact BOM
- `distribution/manifests/` — platform manifests
- `distribution/scripts/` — stage / preflight / pin / client installer
- `distribution/spikes/evidence/` — LIVE 証拠
- `distribution/packwiz/` — client pack（Fabric Companion）
- `distribution/client-installer/` — プレイヤー向けワンクリック（`Install.bat`）

## Safety defaults

Production `ACTIVE`（フル D-022）は dual human approval 等を要求。  
現行の薄いサーバー仕上げは **ファイル controller snapshot = ACTIVE** で経済を開く（設計フルセットではない）。

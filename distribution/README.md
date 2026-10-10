# distribution/

本番配布・ピン・ステージ・証拠。

| パス | 内容 |
|------|------|
| `artifacts.lock.json` | アーティファクト SHA 台帳 |
| `artifacts/` | 実 jar（Paper / Vault / DiscordSRV 等） |
| `manifests/` | platform release manifest |
| `scripts/` | `stage-prod-26.2.ps1` ほか |
| `spikes/README.md` | スパイク手順 |
| `spikes/evidence/` | LIVE / 自動検証の証拠（索引: `s0-s3-cleanup/`） |
| `packwiz/` | クライアント pack（`build-client-installer.ps1` が hash を埋める） |
| `client-installer/` | プレイヤー向けワンクリック導入（版付き zip → knt5.com） |
| `scripts/build-client-installer.ps1` | Companion 梱包 + 版バンプ + パッチノートサイトへ公開 |
| `resourcepack/fugu-gacha/` | ガチャチケット CustomModelData 用 pack → `build-gacha-resourcepack.ps1` |
| `progress-report/` | 進捗を Discord（友達向け・開発ログ）へスクショ付きで投稿。文は Kimi。下の段落 |

**進捗の投稿**: 計画書を CLOSED にしたら `distribution\scripts\progress-report.ps1 -Batch B-063 -Scenario potions` を 1 回。`-DryRun` で下書きだけ、`-OnlyDev` で開発ログだけ。秘密はリポジトリ直下の `secrets\progress-report\`（`kimi-api-key.txt`、`discord-webhook-friends.url`、`discord-webhook-dev.url`）。記録は `spikes/evidence/progress-report/`。Kimi の指示文は `progress-report/prompts/`。1 回 1〜3 分。

進捗の文章正本は **[docs/STATUS.md](../docs/STATUS.md)**。  
元ルートとの対応は **[docs/progress/ROUTE-VS-NOW.md](../docs/progress/ROUTE-VS-NOW.md)**。  
本番ホームは `Desktop\26.2 - コピー`。stage 既定 Target は検証 `Desktop\26.2`。

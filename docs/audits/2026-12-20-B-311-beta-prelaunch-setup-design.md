# B-311 設計メモ: みんなでβテスト直前セットアップ（最新main統合パック反映・ショップ初回承認・公開/RP/Gateway/OP事前構成）

- **作成日**: 2026-12-20
- **対象バッチ**: [B-311-BETA-PRELAUNCH-SETUP.md](../batches/B-311-BETA-PRELAUNCH-SETUP.md)
- **基準コミット**: `main` `7e027be4`（`B-312`・`B-243d-2`・`B-310` 統合後最新 `main`。`B-312` / `B-243d-2`〔100 JAR・LP 71 権限・308 DP・βクライアント 12 Mod〕/ `B-310` / `B-308` / `B-243d-1` / `B-309` / `B-243c-e1..e4` / `B-306` / `B-307` / `B-305` / `B-302` すべて反映済み）
- **運用正本**: [ENVIRONMENTS-AND-RELEASE-FLOW.md](../ops/ENVIRONMENTS-AND-RELEASE-FLOW.md) / [MEDIA-GATEWAY-PLAYIT.md](../ops/MEDIA-GATEWAY-PLAYIT.md) / [DISCORD-BOT-CHANNELS.md](../ops/DISCORD-BOT-CHANNELS.md)

---

## 1. 現状調査で判明したギャップ（なぜ事前セットアップが必須か）

実機および `C:\Users\12100f\Desktop\26.2 beta` を読み取り専用で点検した結果、以下の事実を確認した。

1. **実ベータは未起動クリーン状態だが旧コミット（13:37 JST 時点）**:
   - 現在 `173` ファイル（プラグイン `70` JAR）、`world*` / DB / `logs` / `session.lock` / 実秘密 / 外部台帳 `..\fugu-core-ledger-beta\restore-ledger.jsonl` はすべて **0 件**（機械的クリーン判定ゲート＝未起動クリーン）。
   - ただし `fugu-beta-stage.json` の `sourceCommit` は `bb23ee91`（`B-243c-6`、13:37 JST）であり、その後に `main` へ統合された **`B-312`（`/menu` 9カテゴリ最終整理）**、**`B-243d-2`（超遠景 Voxy＆100 JAR β横断統合・LP 71 権限・308 データパック・βクライアント 12 Mod 出力）**、**`B-310`（TV一般販売）**、**`B-309`（村人・3D設備ショップ購入再開＆床落ち全廃・`/shop claim`・初回 `purchase-orders.init-approval`）**、**`B-271`/`B-305`/`B-308`（P0 原本保全 Wave 1〜2B）**、**`B-306`（Discord Webhook 送出ゲート）** 等が未反映。
2. **`server.properties` が外部公開不可の検証既定値**:
   - 現在この PC では本番 Paper（`25565`）・MediaGateway（`8787`）とも停止中で、`playitd-tray` が稼働中。
   - しかし `26.2 beta\server.properties` は `online-mode=false` のままであり、このまま `25565` で起動すると Playit 公開アドレス経由でなりすまし接続が可能になり、`AGENTS.md` の「`offline-mode` は `127.0.0.1` 限定」にも抵触する。
3. **外部の友達へカスタムリソースパック（統合RP・3DボスRP・サウンドRP）が届かない設定**:
   - `FuguCore/config.yml` の `unified-resource-pack.public-base-url` が空（`http-port: 0`＝LAN IP 配信）、`FuguRpg` / `FuguSoundboard` も未シード（LAN `:8166` / `:8167` 既定）のため、Playit 越しの友達クライアントからリソースパックをダウンロードできない。
   - `MediaGateway`（`127.0.0.1:8787` ← Playit TCP `http://practically-terrier.tun.ply.gg:58136`）を有効化し、3 プラグインの `gateway-pack-path` と `public-base-url: "http://practically-terrier.tun.ply.gg:58136/packs"` を結線することで、統合RP・BetterModel 3DボスRP（`nikillum.zip`）・サウンドRP・ゲーム内画像/VC がすべて Playit 越しに機能する。
4. **`B-302` ミニオン新機能が既定 OFF ＆ `B-309` クリーン環境初回承認が未発行**:
   - `FuguMinionBridge` の `minion-overhaul.*` 4 フラグは既定 `false`。
   - `B-309` 後のクリーン環境では初回起動前に `issue-villager-purchase-init-approval.ps1` で `purchase-orders.init-approval` を発行しないと購入ジャーナル DB が開かない。

---

## 2. ユーザー確認済み仕様（Gate 0 確定値）

質問ツール2回で以下の全項目をユーザー確認・確定済み（2026-12-20 20:36〜20:43 JST）。

| 項目 | いまの値 | 確定値 | 理由 |
|---|---|---|---|
| パック世代＆ショップ承認 | `bb23ee91`（13:37版・`init-approval` なし） | 最新 `main`（`7e027be4`）再ステージ（100 JAR）＋ `client-mods-beta`（12 Mod）出力 ＋ `B-309` `purchase-orders.init-approval` 発行 | `/menu` 9カテゴリ・Voxy＆100 JAR統合・P0保全・TV一般販売・村人/3D設備ショップ購入をβ開始時点から有効にするため |
| ポート・認証・WL・休止 | `25565` / `online-mode=false` / WL未設定 | `server-port=25565` / `online-mode=true` / `white-list=false` / `pause-when-empty-seconds=60` | Playit 経由で Mojang 正規認証を強制しつつ、Companion Mod 導入者が WL 登録不要で参加できるようにするため |
| MOTD | `Fugu 26.2` | `Fugu 26.2 Beta` | サーバー一覧で本番と明確に識別するため |
| MediaGateway＆RP外部配信 | 未設定（LAN 配信のみ） | MediaGateway `:8787` 有効（Playit `http://practically-terrier.tun.ply.gg:58136`）＋ Discord Webhook ファイル読込配線 ＋ 統合RP/ハントRP/サウンドRP を `/packs/*` ミラー配信 | 外部参加の友達へ 3D モデル・魚・料理・ボス RP とチャット画像/VC を届けるため |
| MapGateway / AI Worker / DiscordSRV | `.example` のみ | Paper↔Gateway 内部共有鍵 4 種を CSPRNG 32B（64 hex）で自動生成・双方一致配線し、外部鍵（Webhook URL / Map Discord OAuth / AI APIキー / DiscordSRV トークン）は所定パスに置くだけで動く状態に整備 | 本番秘密非接触ルールを厳守しつつ、外部鍵配置のみで全周辺サービスを起動可能にするため |
| Discord リンク必須ゲート | `link-required: true` | `link-required: true`（本番と同条件。DiscordSRV 未接続中は B-106 fail-open 待機、接続後は 120 秒以内 `/discord link` 必須） | 本番と同等の連携ゲート仕様でβ運用するため |
| `B-302` ミニオン総合改修 | 4 フラグとも `false` | 4 フラグとも `true`（`upgrades` / `milestone-rewards` / `life-xp` / `panel-actions`） | βテストでミニオン強化・マイルストーン・生活職XP・`/menu` パネル操作を検証するため |
| 協力ハント最小人数 | `hunt.min-players: 1` | `1` を維持 | 少人数でも 5 大ボスハントを試せるようにするため |
| 事前 OP 登録 | `ops.json` なし | 既存 OP 5 名全員を Mojang 公式 UUID で `ops.json`（`level: 4`）および予備 `whitelist.json` に事前登録 | 起動直後から運営メンバー全員が OP コマンドを使えるようにするため |

### Mojang 公式 API 解決済み UUID（実ベータ専用・自動テストには不使用）

- `kanntakun05`: `3b33299c-4d98-4136-9046-f4af22b4cf34`
- `poterian0818`: `f54e2fc0-2318-4da6-934f-aa18d40245e1`
- `kantatest`: `9091e7a4-c1ca-44df-b9eb-88a4fff28da7`
- `sato`: `9c7d955d-860d-4ecd-b7c9-2f14c43248b9`
- `ttmhs417`: `e860c712-f297-4a59-8489-90eefc1fea68`

> **重要規律**: `AGENTS.md`「人の OP 名 5 名をテストに使わない」に従い、Stage 2 の一時コピー起動スモークおよび単体テストでは `-SkipHumanOps`（既定では実ベータ `-AllowBeta` 時のみ 5 名 OP を出力、非ベータ一時検証先では出力しない）とし、テスト環境へ人間 OP 名を一切書き込まない。

---

## 3. アーキテクチャと他レーン非干渉設計

現在並列稼働中の `B-243d-2`（`stage-beta-26.2.ps1` 更新予定）・`B-304`・`B-310`・`B-297` とファイル競合をゼロにするため、**既存ファイルは 1 行も編集せず、新規スクリプト 2 本＋ドキュメントのみ** で構成する。

### 新規ファイル一覧

1. `distribution/scripts/configure-beta-runtime.ps1`（純粋 7-bit ASCII・PowerShell 5.1）
   - ステージ済みベータフォルダに対し、以下を冪等・Fail-Closed で適用するランタイム構成スクリプト:
     - **対象パス保護ガード**: `-LiteralPath` と正規化フルパス境界判定のみで検査し、本番 `Desktop\26.2 - コピー`（Unicode コードポイント構築）、検証 `slot-1`（`Desktop\26.2`）、`%LOCALAPPDATA%\fugu-verify\*`（`slot-2`/`slot-3`）、リポジトリ/worktree、`distribution\client-installer`、`secrets` を無条件拒否（終了コード 2）。実ベータ `Desktop\26.2 beta` は `-AllowBeta` 明示時のみ許可し、`-AllowBeta` 時は `online-mode=false` を拒否。
     - **ステージ済み検証**: `paper.jar` と `fugu-beta-stage.json` が存在しない任意フォルダへの誤実行を拒否。`session.lock` が 1 件でも存在する稼働中フォルダを拒否。
     - **`server.properties` 更新**（UTF-8 BOM なし・LF）: `online-mode` / `white-list` / `enforce-whitelist` / `max-players` / `spawn-protection` / `motd` / `server-port` / `view-distance` / `simulation-distance` / `pause-when-empty-seconds` を確定値へ更新。
     - **プラグイン設定シード＆確定値パッチ**（すべてリポジトリ内 `src/main/resources/config.yml` 正本をベースに UTF-8 BOM なし・LF で出力し、対象キーの一致件数を検証）:
       - `plugins/FuguCore/config.yml`: `unified-resource-pack.public-base-url: "<PublicMediaGatewayUrl>/packs"`、`gateway-pack-path: "media-gateway/packs/FuguUnifiedPack.zip"`（既存の `external-ledger-path: "../fugu-core-ledger-beta/restore-ledger.jsonl"` と `companion-required: true` を維持検証）。
       - `plugins/FuguMediaBridge/config.yml`: `control-base-url: "http://127.0.0.1:<MediaGatewayPort>"`、`allow-remote-control: false`、`public-gateway-url: "<PublicMediaGatewayUrl>"`、`shared-secret: ""`、`shared-secret-file: "media-gateway.secret"`、`production: true`、`allow-dev-secret: false`。
       - `plugins/FuguRpg/config.yml`: `hunt.enabled: true`、`hunt.min-players: 1`、`hunt.model-pack-enabled: true`、`hunt.model-pack-gateway-path: "media-gateway/packs/nikillum.zip"`、`hunt.model-pack-public-base-url: "<PublicMediaGatewayUrl>/packs"`。
       - `plugins/FuguSoundboard/config.yml`: `custom-pack.enabled: true`、`custom-pack.public-base-url: "<PublicMediaGatewayUrl>/packs"`、`custom-pack.gateway-pack-path: "media-gateway/packs/FuguSoundboardPack.zip"`。
       - `plugins/FuguMap/config.yml`: `gateway.host: 127.0.0.1`、`gateway.internal-port: 8790`、`gateway.deployment-id: dev`、`gateway.secret-file: map-gateway.secret`、`gateway.production: true`。
       - `plugins/FuguProposalBridge/config.yml`: `worker-base-url: "http://127.0.0.1:<WorkerPort>"`、`allow-remote-worker: false`、`shared-secret: ""`、`shared-secret-file: "proposal-secret.txt"`（Paper 実行時の `getDataFolder().toPath()` 相対パスでは `getParent().getParent() == null` となり `plugins/FuguProposalBridge` 基準で解決されることを Stage 2 初回スモークで実測確認したため、`FuguMediaBridge`/`FuguMap` と同じくプラグインディレクトリ直下ペアファイル名を指定）、`allow-dev-secret: false`、`production: true`、`auto-apply-within-guardrail: false`、`require-dual-approve: true`。
       - `plugins/FuguMinionBridge/config.yml`: `minion-overhaul.upgrades-enabled: true`、`milestone-rewards-enabled: true`、`life-xp-enabled: true`、`panel-actions-enabled: true`。
       - `plugins/FuguDiscordHub/config.yml`: `link-required: true`。
       - `plugins/FuguVillagerBridge/config.yml`: `purchases-enabled: true`。
     - **`B-302` `AxMinions` 設定マイグレーション適用**: `$EnableMinionOverhaul` が `true` かつ `plugins/AxMinions/config.yml` と `plugins/AxMinions/minions` が存在する場合、既存の `apply-axminions-minion-config.ps1 -Target <Target>/plugins/AxMinions` を呼び出して `place-permissions: false`（友達のミニオン設置許可）・`hooks.economy: custom`・非 seller 7 種 Lv2-10 階段料金（`money schedule drift` 解消）・`gui.items.upgrade` 除去・`messages.yml` 日本語シードを適用する（再実行時は `all cases new-state` で冪等 no-op）。
     - **`B-309` 初回承認発行**: `purchase-orders.db` 等 5 ファイルおよび `purchase-orders.init-approval` が未作成のとき、既存の `issue-villager-purchase-init-approval.ps1` を呼び出して `purchase-orders.init-approval` を正規発行（既存時は冪等スキップ）。
     - **内部共有シークレット 4 種（計 7 ファイル）の CSPRNG 自動生成・双方同期（画面・ログ・JSON への値出力ゼロ）**:
       - `System.Security.Cryptography.RandomNumberGenerator` で 32 バイト（64 桁 hex）を生成。既存ファイルがある場合は上書きせずそのまま保持（ペア片側のみ存在する場合は既存側から同期、双方存在し不一致時は `SECRET_PAIR_MISMATCH` で Fail-Closed）。
       - ① `media-gateway/media-gateway.secret` ⇔ `plugins/FuguMediaBridge/media-gateway.secret`
       - ② `map-gateway/map-gateway.secret` ⇔ `plugins/FuguMap/map-gateway.secret`
       - ③ `map-gateway/cookie-signing.secret`
       - ④ `ai-worker/proposal-secret.txt` ⇔ `plugins/FuguProposalBridge/proposal-secret.txt`
     - **Map 設定テンプレートと運用補助ランチャー生成**:
       - `map-gateway/map-gateway.properties.example`（`discordClientId` / `discordRedirectUri` / `mediaGatewayBaseUrl` 雛形）
       - `start-gateways.bat`（MediaGateway・AI Worker・外部鍵配置済み時の MapGateway を個別ウィンドウで起動）
       - `check-beta-ready.bat`（秘密値を一切出さずに必須/任意ファイル・LP 71 シード・`client-mods-beta` の有無とポート空き状況を一覧表示）
       - `copy-luckperms-commands.bat`（外部 RCON を開けずに初回 `start.bat` の `Done` 後に LP `default` グループ 71 権限コマンドをワンクリックでクリップボードへコピーして Paper コンソールへ貼付できる補助バッチ）
       - `BETA-SETUP-GUIDE.txt`（起動順 `1. start-gateways.bat` → `2. start.bat` → `3. 初回のみ copy-luckperms-commands.bat 貼付`、友達配布用 `client-mods-beta\` 案内、外部キー配置先一覧）
     - **OP / 予備 WL 生成（`-AllowBeta` 時のみ）**:
       - `ops.json`（5 名、`level: 4`、`bypassesPlayerLimit: false`）と `whitelist.json`（5 名控え）を出力。
2. `distribution/scripts/test-configure-beta-runtime.ps1`（純粋 7-bit ASCII・PowerShell 5.1）
   - 保護パス拒否（本番 / `slot-1` / `slot-2` / リポジトリ / `client-installer` / 未ステージ空フォルダ / `session.lock` あり / `-AllowBeta` なし実ベータ / `-AllowBeta`＋`online-mode=false`）、設定値検証、シークレット非露出・ペア一致・2 回実行冪等性、7-bit ASCII・PS 5.1 構文検証を自動実行する単体テストスクリプト。

---

## 4. 4段階リリースフローに沿った実行・検証手順

1. **単体テスト**: `test-configure-beta-runtime.ps1` を実行し全ケース PASS をログ保存。
2. **Stage 2（一時出力＆一時コピー起動スモーク）**:
   - `%LOCALAPPDATA%\Temp\opencode\b311-stage2-pack`（サーバー束 543 ファイル / 100 JAR）へ `stage-beta-26.2.ps1`、`%LOCALAPPDATA%\Temp\opencode\b311-stage2-client-mods`（βクライアント束 16 ファイル / 12 Mod JAR）へ `export-beta-client-mods.ps1` を実行し、実秘密ゼロ・両マニフェスト全件 SHA-256 一致・`pins.json` 不変を確認。
   - サーバー束を `%LOCALAPPDATA%\Temp\opencode\b311-stage2-smoke` へコピーし、高番ループバックポート＆人間 OP なしで `configure-beta-runtime.ps1` を適用。
   - **Paper 2 回連続ヘッドレス起動スモーク**: 1 回目で 100 プラグイン有効化・308 データパック読込・`init-approval` 消費→`purchase-orders.db` 初期化・`BetterModel/build.zip` 生成・`media-gateway/packs/FuguUnifiedPack.zip` & `nikillum.zip` ミラー出力・`FuguCore state=ACTIVE`・`FuguMediaBridge`/`FuguProposalBridge` 秘密読込成功・`AxMinions` B-302 設定検証、2 回目で `openExisting` 再起動成功・想定外 ERROR/SEVERE 0 件を確認。
   - **Gateway ループバック疎通スモーク**: 一時コピー内の `FuguMediaGateway.jar` と `FuguEconomyProposalWorker.jar` を高番ループバックポートで起動し、`/health` 200 および `/packs/FuguUnifiedPack.zip`・`/packs/nikillum.zip`・`/packs/FuguLounge3D.zip`・`/packs/FuguPotions3D.zip` の HTTP 200＆SHA-256 一致配信を確認後（`FuguSoundboardPack.zip` はカスタム音声取込時のみ動的生成）、全プロセス停止と一時ディレクトリ掃除を行う。
3. **Stage 3 手順A（実 `C:\Users\12100f\Desktop\26.2 beta` への退避付き再ステージ＆事前構成）**:
   - `fugu-coord.ps1 status` と稼働プロセス確認、機械的クリーン判定ゲート（全件 0・既存 173 ファイル全件 SHA-256 一致）を再確認。
   - 既存 `Desktop\26.2 beta`（173 ファイル）を `%LOCALAPPDATA%\fugu-beta-backups\prestage-<timestamp>\` へ完全退避し SHA-256 台帳照合。
   - 元フォルダを空にして最新 `main`（`7e027be4`）で `stage-beta-26.2.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta" -SkipBuild`（543 ファイル）および `export-beta-client-mods.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta\client-mods-beta" -SkipBuild`（16 ファイル）を実行し、両マニフェスト全件 SHA-256 一致と `pins.json` 不変を確認。
   - `configure-beta-runtime.ps1 -Target "C:\Users\12100f\Desktop\26.2 beta" -AllowBeta` を実行し、全設定・5 名 OP・`init-approval`・内部共有鍵 4 種（計 7 ファイル）・`AxMinions` B-302 マイグレーション・補助バッチ 5 点を反映。
   - **実ベータは一切起動せず**、ワールド/DB/ログ/外部台帳 0 件のクリーン未起動状態でユーザーへ引き渡す。
4. **独立パトロール 4 体**: `opencode-go/muse-ember-1.1#max` × 3 ＋ `opencode-go/subq-savant-1.4-free#max` × 1（Read-Only・秘密値非出力厳守）でスクリプト安全性・Stage 2 スモーク証跡・実ベータ構成結果・文書整合を監査する。

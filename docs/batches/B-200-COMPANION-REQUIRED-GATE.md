# B-200 — Companion MOD 必須ゲート実効化（`companion-required: true` ＋ configuration-phase hello 実装 ＋ 文書更新）

状態: **CLOSED（PASS）**（2026-12-07）  
担当レーン: `ses-b200-companion-required` / ブランチ: `feat/b200-companion-required-gate`

---

## 1. 目的と背景

- ユーザー方針: **「Companion MOD を入れていないプレイヤーはサーバーに参加できないようにする（`companion-required: true`）。あわせて文書の記述も更新する」**。
- 従来の制約: `FuguCompanion` が `fugu:hello_c2s` を PLAY フェーズ入場後に送信していたのに対し、`FuguCore` の `CompanionHandshakeListener` は Paper の `AsyncPlayerConnectionConfigureEvent`（CONFIGURATION フェーズ）で待機していたため、`companion-required: true` にすると Companion 利用者まで `MISSING_MOD` で切断される問題があった（`B-100` で一時 fail-open 化）。
- Paper 26.2（`paper-api-26.2.build.87-stable` / `ServerCommonPacketListenerImpl#handleCustomPayload` → `Messenger#dispatchIncomingMessage(PlayerConnection, String, byte[])`）および Fabric 26.2（`fabric-networking-api-v1-6.3.3` `PayloadTypeRegistry.clientboundConfiguration/serverboundConfiguration`・`ClientConfigurationNetworking`・`ClientConfigurationConnectionEvents.START`）の実バイトコード検証により、公開 API のみで CONFIGURATION フェーズ双方向ハンドシェイクが成立することを確認済み。

---

## 2. スコープ・触るモジュール

| モジュール / 領域 | 変更内容 |
|---|---|
| `fugu-companion-bridge` | `HandshakeRejectReason` に `NONCE_MISMATCH`・`MALFORMED_PAYLOAD` を追加。`ConfigurationHandshakeGate#evaluateHello(HelloC2S, String, Long expectedNonce)` を追加（既存オーバーロード 100% 互換）。 |
| `fugu-core-plugin` | ① `FuguCorePlugin` の `companion-required=true` fail-open 抑止を撤去し、実効化（`config.yml` 既定値も `companion-required: true` へ変更・`companion-kick-guide` 設定追加）。② `CompanionHandshakeListener` に `PluginMessageListener`（`onPluginMessageReceived(String, PlayerConnection, byte[])`）・`PlayerConnectionInitialConfigureEvent`・`PlayerConnectionCloseEvent`・`fugu:hello_s2c` チャレンジ送信（クライアントが `fugu:hello_s2c` を購読中の場合 nonce 照合）・早期到着 `fugu:hello_c2s` バッファリング・切断即時解除・日本語キック案内（末尾に `[Fugu Companion required: <REASON>]` 保持）を実装。③ `onDisable()` で確実にチャネル解除＆待機セッション解放。④ 単体テスト拡充。 |
| `fugu-companion-fabric` | `CompanionNetworking`（`FuguCompanionClient` 無変更）に CONFIGURATION フェーズの `fugu:hello_s2c`（`HelloChallengePayload`・nonce エコー返信）および `fugu:hello_c2s`（`ClientConfigurationConnectionEvents.START` での即時送信）を実装。既存 PLAY フェーズ `sendHello()`（`CompanionHudPublisher` 互換）を維持。単体テスト追加。 |
| `distribution` | ① `distribution/live-test/overlays/companion-required-true.yml`・`companion-required-false.yml` および新シナリオ `distribution/live-test/scenarios/b200-companion-required.mjs` を追加（`companion-required: true` 稼働時に非 MOD クライアントがワールド入場前に `MISSING_MOD` 切断されることを実 Paper で検証）。② `live-test.ps1` は `companion-required: true` の検証スロットでも既存の非 MOD Mineflayer シナリオが壊れないよう、対象シナリオが `FuguCore/config.yml` スワップを指定しない場合のみ自動退避→一時 `false`→終了時 SHA-256 バイト一致復元を行う。③ `real-client-test.ps1` に `-RequireCompanion` オプション（`FuguCore/config.yml` を一時 `companion-required: true` 化し SHA-256 復元）を追加し、実 Fabric Companion クライアントの CONFIGURATION 通過を検証可能にする。④ `smoke-companion-required.ps1` コメント最新化。 |
| `docs` / `AGENTS.md` | `AGENTS.md`（技術制約・`B-092` 手順）・`docs/batches/B-092-PROD-DEPLOY.md`・`docs/ops/LIVE-TEST.md`・`distribution/spikes/README.md` の古い `companion-required: false 維持（未実装）` 記述を最新仕様へ更新。`docs/STATUS.md` と `docs/NEXT-CONTEXT.md` は `main` マージ時に更新。 |

---

## 3. 非ゴール・安全境界

- **本番サーバー（`C:\Users\12100f\Desktop\26.2 - コピー`）・`distribution/client-installer/pins.json`・本番 Gateway/playit・本番プレイヤー DB には一切触れない**（本番適用は別会話またはユーザーの明示 OK 後）。
- ユーザー名や IP による本番バイパスは一切作らない（検証 Mineflayer 用の切替は `live-test.ps1` 側の設定退避・復元に限定）。
- 並列作業中の他ブランチに影響が出ないよう、`FuguCompanionClient.java` や検証スロットの恒久 `config.yml` を破壊しない（`live-test.ps1` / `real-client-test.ps1` は終了時に SHA-256 バイト一致復元）。
- 既存機能内の `/menu chest`・`/shop classic`・`/loot classic` 等のクラシック画面コマンド自体は任意UI切替として壊さず残す。

---

## 4. 受け入れ基準（品質ゲート）

1. **単体テスト全 PASS（`--rerun-tasks`）**: `fugu-companion-bridge`・`fugu-core-plugin`（既知環境依存 2 件除く）・`fugu-companion-fabric` 全 PASS、`BOT_HITS=0` / `JIJ_BOT_HITS=0`。
2. **独立コードパトロール PASS**: `P0: 0 / P1: 0 / P2: 0`。
3. **実 Paper 26.2 ライブ検証（2 回連続 PASS）**:
   - `live-test.ps1 -Scenario b200-companion-required`: `companion-required: true` 有効化、非 MOD `fugubot1` が CONFIGURATION 段階で `MISSING_MOD` 切断され `joined the game` 0 件・`fuguVia=0`・復元 SHA-256 一致を **2 回連続 PASS**。
   - 既存 2-Bot 回帰（`smoke`）も PASS。
4. **実 Fabric 26.2 クライアント検証（2 回連続 PASS）**:
   - `real-client-test.ps1 -Scenario workbench-panel -RequireCompanion`: `companion-required: true` 有効下で実 Companion MOD クライアントが `CONFIGURE accept` で通過・ワールド入場・パネル操作まで完了し、`fuguErrors=0`・復元 SHA-256 一致を **2 回連続 PASS**。
5. **統合＆ローカル配備**: `main` 統合後、`STATUS.md` / `NEXT-CONTEXT.md` 更新、最新統合 `FuguCompanion-0.1.6-S9.jar` を `%APPDATA%\.minecraft\mods\` へ配置。

---

## 5. 完了サマリー（2026-12-07 CLOSED PASS）

- **単体テスト（`--rerun-tasks`）**: 3 モジュール計 **65 スイート 280 テスト全 PASS（0 fail / 0 error / 既知 skip 1）**、`BOT_HITS=0` / `JIJ_BOT_HITS=0`。
- **独立コードパトロール（`agy-neon-xhigh`）**: Round 1（P0:1/P1:2/P2:3）全修正 → **Round 2 `VERDICT: PASS`（P0:0/P1:0/P2:0）**（[パトロール記録](../audits/2026-12-06-B-200-patrol.md)）。
- **実 Paper 26.2 ライブ検証（`slot-2`）**: `b200-companion-required` **2 回連続 5/5 PASS（`fuguVia=0`・非 MOD 2 体とも `MISSING_MOD` 事前切断・設定 SHA-256 完全復元）**。
- **実 Fabric 26.2 クライアント検証（`slot-2`）**: `real-client-test.ps1 -Scenario workbench-panel -RequireCompanion` **2 回連続 PASS（`COMPANION_GATE verified=True`・`CONFIGURE accept`・`reportPass=True`・`fuguErrors=0`・設定 SHA-256 完全復元）**。
- **検証レポート**: [2026-12-06-B-200-verification.md](../audits/2026-12-06-B-200-verification.md)。
- **本番サーバー（`26.2 - コピー`）・`pins.json`・本番プレイヤー DB**: 完全未変更（本番適用はユーザー明示 OK 後）。

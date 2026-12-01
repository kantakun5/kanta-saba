# B-131 音楽ジュークボックスプラグイン 検証台帳（CLOSED — 自動検証完了・実クライアント目視確認未実施）

- 実施日: 2026-11-30
- 対象ワークツリー: `C:\Users\12100f\.local\share\opencode\worktree\779a04\quiet-wolf`
- 設計書: [B-131-JUKEBOX-MUSIC.md](../batches/B-131-JUKEBOX-MUSIC.md)
- パトロール監査: [B-131-PATROL.md](B-131-PATROL.md)（Kimi K3.1 Pro 単独セッション Round 1〜4）
- Cloudflare 運用ガイド: [MEDIA-GATEWAY-CLOUDFLARE.md](../ops/MEDIA-GATEWAY-CLOUDFLARE.md)
- 最終判定: **自動検証 2 連続 PASS＋Cloudflare Tunnel 移行完了（人間の実クライアント目視・聴取確認は未実施）**

---

## 1. 独立パトロール結果（Kimi K3.1 Pro）

| Round | 対象 | 判定 | 概要 |
|---|---|---|---|
| Round 1（設計パトロール） | 設計書・Gateway・Companion | P0=2 / P1=11 / P2=3（16 件） | `B-131-JUKEBOX-MUSIC.md` 第 7 節へ全 16 件反映 |
| Round 2A / 2B（実装パトロール） | 全 4 モジュール実コード | P0=2 / P1=15 / P2=10（29 件）＋クロスモジュール配線 9 件 | 背負い MONITOR 確定・バンドル再帰防止・合算バイト予算・ImageReader 事前検査・streaming Range 検証・OpenAL 3 バッファ先読み・`action`/world key 配線整合を全修正 |
| Round 3（最終再監査） | 全 29 件 | P0=0 / P1=1 (`JB-21`) / P2=0 | 28/29 CLOSED。残 1 件（`publishStagedArtifacts` の `jobBudget` 合算控除）を即修正 |
| Round 4（マイクロパトロール） | `JB-21` | **P0 = 0 / P1 = 0 / P2 = 0（全件 CLOSED、GO）** | 退行テスト含め完全クローズ |

---

## 2. 公式 Gradle ビルド＆単体テスト（全 4 モジュール）

- ログ（UTF-8）: [b131-gradle-test.log](b131-gradle-test.log)
- 実行コマンド: `$env:JAVA_HOME='C:\fugu-work\tools\jdk-25'; $env:GRADLE_USER_HOME='C:\gradle-home-fugu'; .\gradlew.bat :fugu-jukebox-core:test :fugu-jukebox:test :fugu-jukebox:jar :fugu-media-gateway:test :fugu-companion-fabric:test --rerun-tasks`
- 結果: **BUILD SUCCESSFUL（全 47 スイート / 210+ テスト 100% PASS・失敗 0・エラー 0）**
  - `:fugu-jukebox-core`: 8 スイート / 39 PASS（10 バンド Biquad EQ・ステレオ連動ソフトリミッタ・Concentus Opus・16 バンド FFT/`.viz`・カバー照合・EQ/音量状態機械・`SafeEgressProxy`・`RangeParser`・`StrictJson`・プロトコル）
  - `:fugu-jukebox`: 13 スイート / 37+ PASS（`JukeboxRegistry`・イベントキャンセル安全性・バンドル再帰・ホットバー満杯 `「ホットバーを開けてください」`・バニラレコード状態機械・モブヘドバン除外・合算 Quota/ロールバック・`ImageReader` 事前検査・`ProtocolAuthRouter`・クロスモジュール配線互換）
  - `:fugu-media-gateway`: 12 スイート / 63 PASS（制御/配信/Jukebox 3 系統スレッド分離・Header-only 鍵分離 HMAC・厳密 Range/suffix クランプ・symlink/NTFS junction 遮断・slow-client 絶対期限・`/packs/` クライアント別公平制御）
  - `:fugu-companion-fabric`: 14 スイート / 71 PASS（既存 48＋新規 23: streaming Range 検証・LRU キャッシュ・双方向音量同期・バニラレコード一致判定・クライアントライフサイクル・Wire 整合）

---

## 3. 検証サーバー `26.2` 配備記録（本番 `26.2 - コピー` は未接触）

| 成果物 | 配備先 | サイズ | SHA-256（ビルド元＝配備先一致） |
|---|---|---:|---|
| `FuguJukebox-0.1.0-JUKEBOX.jar` | `26.2\plugins\FuguJukebox.jar` | 857,889 B | `D8656B4C9092795AC0D0F54C7006841409102BB56472C21C9F757079899EE73A` |
| `FuguMediaGateway-0.1.0-S9.jar` | `26.2\media-gateway\FuguMediaGateway.jar` | 328,885 B | `BE34063542E7E48284EFA59F2487537D754C875628CF7D444AC36498A93D7E56` |
| `FuguCompanion-0.1.6-S9.jar` | `26.2\client-mods\FuguCompanion.jar` | 987,349 B | `89E2D16233A46C4DBD67E9682784B5AB4CCC300A2B437C25C8E90BD5FB870A90` |

- 旧試作の退避バックアップ: `26.2\plugin-backups\JukeboxMusic-before-b131.jar`、`26.2\plugin-backups\jukebox-companion-before-b131.jar`、`26.2\plugin-backups\FuguCompanion-before-b131.jar`、`26.2\media-gateway\FuguMediaGateway-before-b131.jar`。
- 検証設定: `26.2\plugins\FuguJukebox\config.yml` 新規配置、`26.2\plugins\FuguMediaBridge\config.yml`（バックアップ `config.yml.before-b131`）および `start-gateway.bat`（`--jukebox-root` 追加）を更新。

---

## 4. ライブ検証 2 回連続 PASS（`jukebox-music`）＋ `media-gateway-config` PASS

初回 2 連続検証の 2 回目で「Bukkit スケジューラ直後に Paper `LookControl#tick()` が `mob.setRotation()` を `0.0°` へ戻す実機競合」を検出し、Paper 正規 `Mob#lookAt(tx, ty, tz, 60f, 45f)` による 20Hz ビート同期駆動へ根本修正した上で、最終 JAR にて **2 回連続 10/10 PASS** を達成した。

| シナリオ / 回 | レポート JSON | 結果 | 所要時間 | 主要実測値 | エラー |
|---|---|---|---|---|---|
| `jukebox-music` 1 回目 | `distribution/spikes/evidence/live-test/20261130-170232-jukebox-music.json` | **PASS (10/10)** | 192.5s | `audio(ffmpeg)=193685B`, `grab=5ms`, `pig pitch=[-16.8..33.7] fall=0`, `hotbar-full` 拒否, 0 orphans | `fuguOrVia=0` |
| `jukebox-music` 2 回目 | `distribution/spikes/evidence/live-test/20261130-170644-jukebox-music.json` | **PASS (10/10)** | 192.7s | `audio(ffmpeg)=193685B`, `grab=5ms`, `pig pitch=[-16.8..38.4] fall=0`, `hotbar-full` 拒否, 0 orphans | `fuguOrVia=0` |
| `media-gateway-config` | `distribution/spikes/evidence/live-test/20261130-171037-media-gateway-config.json` | **PASS (2/2)** | ~36s | `MediaGateway probe… (https://media.knt5.com) \| gateway=UP noted=0` | `fuguOrVia=0` |

- 全 3 回とも `server.properties` / `ops.json` SHA-256 完全一致、`ViaVersion`/`ViaBackwards` 後片付け完了。

### 保存スクリーンショット（`docs/audits/b131-shots/`）

| ファイル | サイズ | 内容 |
|---|---:|---|
| [01-jukebox-placed-playing.png](b131-shots/01-jukebox-placed-playing.png) | 133,612 B | 設置ジュークボックス再生・ワールドホログラム・SSRF/アルバム応答 |
| [02-jukebox-headbang.png](b131-shots/02-jukebox-headbang.png) | 138,322 B | ビート同期モブヘドバン（ブタ首振り・無敵村人無傷）＋EQ CoW 応答 |
| [03-jukebox-backpack.png](b131-shots/03-jukebox-backpack.png) | 134,622 B | 背負いジュークボックス（`fugubot2` 視点の背中 `ItemDisplay`）＋他人用 EQ/音量同期 |
| [04-jukebox-fallback-gui.png](b131-shots/04-jukebox-fallback-gui.png) | 117,856 B | 非 MOD フォールバック GUI（`Jukebox — ライブラリ`）＋`「ホットバーを開けてください」` |
| [05-media-gateway-cloudflare.png](b131-shots/05-media-gateway-cloudflare.png) | — | `/media status` での `https://media.knt5.com` `gateway=UP` 確認 |

---

## 5. Cloudflare Tunnel 移行実測（`fugu-media` → `https://media.knt5.com`）

- トンネル ID: `d4559ec6-f4ae-411b-9341-5c9e15812836`（`fugu-media`、専用設定 `26.2\media-gateway\cloudflared-media.yml`、他トンネル・ゲーム用 `playit` `atoms-buy.tun.ply.gg` 完全無変更）。
- 実測（2026-11-30、日本エッジ `KIX`）:
  - `/health`: `200 OK`、ウォーム応答 **60〜71ms**（旧 Singapore playit 490〜550ms 比約 8 倍高速）、`"jukebox":true`。
  - `/v1/inspect`: **404**（管理系エンドポイントのエッジ遮断確認）。
  - `/v1/jukebox/audio/<hash>?token=fake`: **401**、`Cache-Control: private, no-store` / `CDN-Cache-Control: no-store`。
  - 1 MiB 署名付き Range 配信: 先頭 64 KiB `206` **115ms**、1 MiB 連続 `206` **102ms（10,039 KB/s、SHA-256 一致、`CF-Cache-Status: DYNAMIC`）** — 旧 Singapore playit（206 KB/s）比 **約 49 倍高速**。

---

## 6. 人間の実クライアント目視・聴取確認（**未実施**）

以下は実 Minecraft 26.2 クライアントへ `26.2\client-mods\FuguCompanion.jar` を導入して人間が確認すべき残項目:

1. Minecraft オーディオ設定画面に「自分のジュークボックス」「他人のジュークボックス」の 2 本のスライダーが表示され、Jukebox UI・音量キーバインド・`/jb volume` と双方向同期すること。
2. 設置ジュークボックスへの `Ctrl+Shift+右クリック` で Notion ホワイト 4 タブ設定画面が開き、`Ctrl+Shift+左クリック` で背負い／満杯時 `「ホットバーを開けてください」` が動作すること。
3. 画面中央左の Notion ホワイト HUD（ミニジャケット・曲名/アーティスト・進捗バー・16 バンドリアルタイムビジュアライザー）が音と同期して滑らかに動き、EQ スライダー操作が即座に音質とビジュアライザーへ反映されること。
4. 実 URL（YouTube 等）の取り込みで公式正方形カバーアート（iTunes / MusicBrainz）またはサムネが取得され、ジュークボックス上部で 3D 回転表示されること。
5. 48kHz ステレオ OpenAL 再生の 3D 距離減衰・左右定位、背負い追従、バニラレコード割り込み時の EQ 適用、TAB のミニジャケット＋8 本ミニビジュアライザー表示、5 種キーバインド（Controls 登録）の実感確認。

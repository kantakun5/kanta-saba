# ネットワーク安定化 運用ガイド（B-254）

- 更新: 2026-12-18
- 関連: [B-254 計画書](../batches/B-254-NETWORK-STABILITY-RESILIENCE.md) / [設計メモ](../audits/2026-12-18-B-254-design.md) / [検証レポート](../audits/2026-12-18-B-254-verification.md)
- 前提: **更新頻度（tick・マップ 10Hz・HUD・パケットレート）は下げない**。プレイヤー（友達）を困らせる要因を先回りで潰すための計測・PC 側最適化手順。

---

## 1. まず計測する（network-soak.ps1）

管理者不要・読み取り専用（ICMP ping と DNS 解決、任意ログの件数集計のみ）。

```powershell
# 1) 変更前の基準計測（読み取り専用・60 秒）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\network-soak.ps1 `
  -Label baseline -DurationSeconds 60 `
  -OutputDirectory docs\audits\2026-12-18-B-254-evidence\soak-baseline

# 出力先省略時は distribution\artifacts\network-soak\<yyyyMMdd-HHmmss>-<label> へ自動保存
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\network-soak.ps1 -Label baseline -DurationSeconds 60

# サーバー/playit ログの警告件数も集計（生ログは保存しない）
... -PaperLogPath C:\Users\12100f\Desktop\26.2\logs\latest.log -PlayitLogPath "$env:LOCALAPPDATA\playit_gg\playit-agent.log"
```

- 既定ターゲット: IPv4 デフォルトゲートウェイ（自動）、`1.1.1.1`、`8.8.8.8`、`atoms-buy.tun.ply.gg`（ゲーム用 playit/Tokyo）、`practically-terrier.tun.ply.gg`（メディア用 playit/Singapore）。
- 出力: `summary.json`（環境・集計・警告・exitCode）、`samples.csv`（時刻・目標・解決IP・RTT・状態）、`report.md`（日本語サマリ）。出力先に同名ファイルが既にある場合は無言上書きせずエラー終了する（新しい `-OutputDirectory` を指定）。
- 終了コード: `0` = 完了・全ターゲット loss 0（PASS）／`2` = 完了したが loss>0 または未解決あり（WARN）／`1` = 引数・実行エラー。
- 見方: `lossPercent > 0`、`jitterMs` が大きい、`spikeCount > 0`、`atoms-buy` だけ悪い（トンネル要因）、`gateway` から悪い（PC/ルーター要因）で切り分ける。

---

## 2. PC 側 NIC 省電力の監査・無効化・復元（fugu-nic-tune.ps1）

対象キーワード: `*EEE`、`EnableGreenEthernet`、`GigaLite`、`PowerSavingMode`（Realtek PCIe GbE の省電力 4 機能）。

変更前後の実施順序は **audit-before → soak-baseline → apply → audit-after → soak-after**。

```powershell
# 2) 監査 変更前（読み取り専用・既定動作。-OutputDirectory 指定時のみ nic-audit-*.json を保存、省略時は画面のみ）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-nic-tune.ps1 `
  -Audit -OutputDirectory docs\audits\2026-12-18-B-254-evidence\nic-audit-before

# 3) 適用（管理者 PowerShell で実行。事前スナップショット nic-apply-*.json を保存してから 4 項目を無効化。数秒リンクが切れる場合あり）
# -OutputDirectory 省略時は distribution\artifacts\nic-tune に保存。-WhatIf で変更せず計画表示のみ。
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-nic-tune.ps1 `
  -Apply -OutputDirectory docs\audits\2026-12-18-B-254-evidence\nic-apply

# 4) 監査 変更後
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-nic-tune.ps1 `
  -Audit -OutputDirectory docs\audits\2026-12-18-B-254-evidence\nic-audit-after

# 5) 変更後の soak
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\network-soak.ps1 `
  -Label after-nic-tune -DurationSeconds 60 `
  -OutputDirectory docs\audits\2026-12-18-B-254-evidence\soak-after

# 復元（管理者 PowerShell。適用時に保存された nic-apply-*.json を指定。結果は nic-restore-*.json に保存）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-nic-tune.ps1 `
  -Restore -SnapshotPath <nic-apply-YYYYMMDD-HHmmssfff.json>
```

- `-Apply` / `-Restore` は管理者権限が必要（非管理者では exit 1、自動昇格しない）。`-WhatIf` 指定時は非管理者でも変更・書込なしで計画表示のみ（exit 0。対象キーワード 0 件時は exit 1）。
- `-SnapshotPath` は `-Restore` とセットでのみ指定可能（単独指定は exit 1）。
- アダプタ自動選定: Status=Up・HardwareInterface・IPv4 デフォルトルートの NextHop が非空・除外パターン（Wi-Fi/仮想/トンネル等）非該当のアダプタから有線候補を優先。有線候補がない場合は物理候補 1 台にフォールバック。0 件または曖昧な場合は exit 1 になるため `-AdapterName "<名前>"` を明示指定する（明示時は自動選定条件を迂回するが存在確認は必須）。
- `-Restore` はスナップショットのアダプタ（Name/MacAddress/InterfaceDescription）と現在のアダプタが一致しなければ exit 1（自動選定へのフォールバックなし）。スナップショットの対象キーワードは 4 キーワードのみ許可。
- スナップショットには変更前の `RegistryKeyword` / `RegistryValue` / `DisplayValue` を保存。復元はその値に戻す。Apply が部分失敗した場合は exit 1 でスナップショットパスと復元コマンド案内が表示される。

---

## 3. NIC ドライバ更新（未実施・別途手順）

現行: Realtek PCIe GbE Family Controller / `10.53.1001.2021`（2021-10-01）— 古いため更新候補。

1. 管理者 PowerShell でドライバをバックアップ:
   ```powershell
   pnputil /enum-drivers
   pnputil /export-driver <oemXX.inf> C:\fugu-work\driver-backup\realtek-lan
   ```
2. システムの復元ポイントを作成する。
3. MSI PRO A620M-E 公式（または Realtek 公式）の最新 LAN ドライバを適用し、再起動・リンク確認。
4. `network-soak.ps1` で変更前後を比較。問題があればエクスポート済みドライバを `pnputil /add-driver ... /install` で戻す。

※ ドライバ更新は本バッチでは実施していない（未検証）。実施時は必ず UAC 承認と実機確認を行う。

---

## 4. 背景トラフィック・ルーター確認

- 常駐: `cloudflared`（knt5.com）、Tailscale、Discord、ブラウザ。Tailscale は exit node / 中継を使っていないこと（管理画面で確認）。
- ルーターが QoS / 優先度設定に対応していれば、この PC の上りを優先する。
- この PC は CGNAT 配下（`100.64.x.x`）のためポート開放は不可。playit トンネル前提。
- Windows Update の配信最適化 P2P 上りが有効な場合は無効化を検討（設定 → Windows Update → 配信の最適化）。
- DNS は現状 ISP の DHCP 値。名前解決の不安定がある場合のみ `1.1.1.1` / `8.8.8.8` を検討（効果は限定的）。

---

## 5. 証跡の残し方

- 証跡フォルダ: `docs/audits/2026-12-18-B-254-evidence/`（soak-baseline / soak-after / nic-audit-before / nic-audit-after / nic-apply）。証跡を残す場合は `-OutputDirectory` に上記サブフォルダを明示指定する。復元時は `nic-restore-*.json` も保存される。
- secret・token・Webhook URL・生の playit ログ行は保存しない。
- 結果は `docs/audits/2026-12-18-B-254-verification.md` に日時・コマンド・結果を記録する。
- ゲーム内検証を伴わない変更では「ゲーム内検証: 対象外・未検証」と明記する。

---

## 6. 症状別の切り分け

| 症状 | 最初に見るもの | 候補 |
|---|---|---|
| 入室時だけ固まる/落ちる | soak の `practically-terrier` + パック DL 時間 | 14MB パックを新加坡トンネル経由で取得（§7 の配信経路分離） |
| 全員が同時にカクつく | Paper ログの `Can't keep up` / tick 警告、soak の全ターゲット | サーバー JVM/GC・autosave・`sync-chunk-writes`（§7） |
| 特定プレイヤーだけ遅い | そのプレイヤー側の回線、`atoms-buy` の RTT | トンネル経路・相手の回線 |
| 不定期に一瞬止まる | NIC 省電力の適用状態、イベントログ、soak の spike | NIC 省電力・ドライバ・ルーター |
| 画像/Jukebox で重い | 上り帯域、cloudflared ログ | 配信経路分離（B-221b） |

---

## 7. 本バッチ外の要相談項目（実施していない）

1. **サーバー JVM / Paper チューニング**（数値確認後）: `-Xms2G -Xmx4G` + G1GC フラグ、autosave 分散（例: `player-auto-save.max-per-tick: 4`）。`sync-chunk-writes=false`・view/simulation distance 変更はトレードオフのため保留。
2. **配信経路の分離**: `/packs/*` とメディア配信を Cloudflare Tunnel HTTPS（B-221b 設計）または実測で速い playit Global へ。本番 Gateway/playit 設定は保護対象のため別途明示 OK が必要。
3. **Companion / Map**: 更新頻度は不変。計測で輻輳が証明された場合のみバッチ化・差分圧縮・TCP_NODELAY 等を検討。

# B-137: `/menu` Companion 2ペインUI完結化（チャット系全17項目インライン表示＆操作）

- **ステータス**: `CLOSED`（2026-12-03 — 検証台帳: `docs/audits/B-137-VERIFICATION.md` / パトロール: `docs/audits/B-137-PATROL.md`）
- **前提バッチ**: B-135（`/menu` 全面改修・`CLOSED`）、B-136（実クライアント GameTest 撮影基盤・`CLOSED`）
- **目的**: Companion `/menu` 画面を「コマンドを発射してチャットを見に行くランチャー」から、**左右2ペイン常時表示で結果閲覧・状態切替・受取操作まで画面内で完結するダッシュボードUI**へ進化させる。
- **ユーザー確定要件**:
  1. **対象範囲**: チャット出力系（`keepOpen=true`）全17項目をすべて UI 内で取得・構造化表示・インライン操作まで完結させる（既存チェストGUI/アクション系35項目は既存画面・実行導線を維持）。
  2. **レイアウト**: **左右2ペイン常時表示**（左＝スクロール可能な項目一覧、右＝選択中項目のリアルタイム構造化ビュー＆操作フッター）。狭幅画面（例: `640x360` @ GUI Scale 2 = `320x180`）では重なりゼロの1ペイン自動切替（一覧 ⇄ 詳細）へフォールバックする。
  3. **メールアイコン仕様継続**: 既存差分テクスチャ（`mailbox.png` / `mailbox_pending.png`）をヘッダー・カード・右ペインヘッダーすべてでバイト一致のまま継続利用する。

---

## 1. アーキテクチャ（`HubPanelProvider` SPI）

`Player` 動的プロキシによるチャット横取りは Paper 非同期送信・`CraftPlayer` キャスト・副作用コマンド誤爆のリスクがあるため不採用とし、`fugu-core-api` に純粋 Java の構造化パネル SPI（`dev.fugu.api.hub`）を定義する。

### 1.1 確定 SPI シグネチャ（`fugu-core-api` / `dev.fugu.api.hub`）

`fugu-core-api` は `java-library`（Bukkit 非依存）を維持するため、プレイヤー識別には `UUID` + `playerName` を使用する。Paper プラグイン側プロバイダはメインスレッド上で `Bukkit.getPlayer(request.playerId())` を安全に参照できる。

```java
package dev.fugu.api.hub;

import java.util.Objects;
import java.util.UUID;

public record HubPanelRequest(UUID playerId, String playerName, String entryId, String actionId) {
    public HubPanelRequest {
        Objects.requireNonNull(playerId, "playerId");
        playerName = playerName == null ? "" : playerName;
        entryId = entryId == null ? "" : entryId;
        actionId = actionId == null ? "" : actionId;
    }
    public static HubPanelRequest inspect(UUID playerId, String playerName, String entryId) {
        return new HubPanelRequest(playerId, playerName, entryId, "");
    }
    public static HubPanelRequest action(UUID playerId, String playerName, String entryId, String actionId) {
        return new HubPanelRequest(playerId, playerName, entryId, actionId);
    }
    public boolean hasAction() {
        return !actionId.isEmpty();
    }
}
```

```java
package dev.fugu.api.hub;

import java.util.List;

public record HubPanelView(
        String entryId,
        String title,
        String subtitle,
        String statusBadge,
        String statusTone,
        List<Metric> metrics,
        List<Section> sections,
        List<Action> actions,
        String notice,
        String noticeTone,
        boolean refreshDashboard) {

    public static final String TONE_INFO = "info";
    public static final String TONE_OK = "ok";
    public static final String TONE_WARN = "warn";
    public static final String TONE_DANGER = "danger";

    public static final String STYLE_PRIMARY = "primary";
    public static final String STYLE_SECONDARY = "secondary";
    public static final String STYLE_DANGER = "danger";

    public static final int MAX_METRICS = 4;
    public static final int MAX_SECTIONS = 6;
    public static final int MAX_ROWS_PER_SECTION = 24;
    public static final int MAX_ACTIONS = 6;

    public record Metric(String label, String value, String tone) {
        public Metric(String label, String value) { this(label, value, TONE_INFO); }
    }
    public record Row(String label, String value, String subtext, String tone) {
        public Row(String label, String value, String tone) { this(label, value, "", tone); }
    }
    public record Section(String heading, List<Row> rows) {}
    public record Action(String id, String label, String style, boolean enabled) {
        public Action(String id, String label, String style) { this(id, label, style, true); }
    }

    public static String normalizeTone(String raw) { ... }   // ok|warn|danger -> raw, else info
    public static String normalizeStyle(String raw) { ... }  // primary|danger -> raw, else secondary
    public static HubPanelView message(
            String entryId, String title, String subtitle,
            String statusBadge, String statusTone,
            String heading, String rowLabel, String rowValue, String rowSubtext) { ... }
    public HubPanelView withNotice(String notice, String noticeTone, boolean refreshDashboard) { ... }
}
```

```java
package dev.fugu.api.hub;

import java.util.Set;
import java.util.concurrent.CompletableFuture;

public interface HubPanelProvider {
    Set<String> supportedEntryIds();
    CompletableFuture<HubPanelView> inspect(HubPanelRequest request);
    default CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        return inspect(request);
    }
}
```

- 各プラグインは `onEnable()` で `Bukkit.getServicesManager().register(HubPanelProvider.class, provider, this, ServicePriority.Normal)` を登録し、`onDisable()` で確実に `unregister` する。
- `fugu-command-hub` の `HubPanelService` はビルトイン（`fugu_balance` / `bukka`）を優先参照し、それ以外は `ServicesManager#getRegistrations(HubPanelProvider.class)` を動的解決する（プラグインロード順非依存）。

---

## 2. 対象17項目とプロバイダ・スレッド安全・アクション設計

| # | entryId | カテゴリ | 実装モジュール | 実行スレッド制約 | インライン操作 (`actionId`) | 備考 |
|---|---|---|---|---|---|---|
| 1 | `fugu_claim` | rewards | `fugu-core-plugin` | inspect: SQLite非同期 / act: メインスレッド | `claim_all` | 選択のみでは受取しない。`claim_all` で既存安全経路（保存バリア込み）実行＋`refreshDashboard=true` |
| 2 | `fugu_mailbox` | rewards | `fugu-core-plugin` | inspect: SQLite非同期 / act: メインスレッド | `claim_all` | `fugu_claim` と同じ最新一覧＋一括受取ボタン |
| 3 | `fugu_packs` | settings | `fugu-core-plugin` | inspect/act: メインスレッド軽量 | `reapply` | 登録済みパック一覧・状態表示、`reapply` で再送信（メンテ中でも許可） |
| 4 | `fugu_balance` | economy | `fugu-command-hub` | inspect: SQLite非同期 | なし（再読込） | 所持金・利用可能額・オープンHold一覧 |
| 5 | `bukka` | economy | `fugu-command-hub` | inspect: 非同期（Oracle＋履歴ファイル） | なし（再読込） | 物価指数KPI・5品目価格＆前日比・職業時給目安 |
| 6 | `baltop` | economy | `fugu-player-ux` | `CashTopService`非同期→メインで名前解決 | なし（再読込） | 自分の順位KPI・Top15（自身強調）・国庫/非表示除外継承 |
| 7 | `tax` | economy | `fugu-jobs-bridge` | `JobsDailyIncomeService`非同期 | なし（再読込） | 本日収入・現在税率・02:00 JSTカウントダウン・累進税率表 |
| 8 | `fugushop_list` | shop | `fugu-sign-shop` | メインスレッド（ブロック/在庫参照） | `page_prev`, `page_next` | 自分のショップ一覧（在庫・価格・座標、8件/頁） |
| 9 | `fugushop_browse` | shop | `fugu-sign-shop` | メインスレッド（チャンクロード安全判定） | `page_prev`, `page_next` | 公開ショップ一覧（オーナー・品目・価格・在庫、8件/頁） |
| 10 | `villager_prices` | shop | `fugu-villager-bridge` | メインスレッド（5m視線レイトレース＋カタログ） | `view_all`, `view_target` | 視線先の村人価格＋ユニーク行商人8名カタログ（どこから開いても有用） |
| 11 | `minionsell` | economy | `fugu-minion-bridge` | メインスレッド（`OwnerBook`） | `toggle_on`, `toggle_off` (+OP限定`run_now`) | 自動売却ON/OFF・本日売却額/上限・レート表示。`run_now` は `fugu.minion.admin` のみ表示＆許可 |
| 12 | `progress` | rpg | `fugu-rpg` | メインスレッド軽量（オンメモリ） | なし（再読込） | 累計XP・SP・習得ノード・キャッチアップ倍率 |
| 13 | `raid_status` | combat | `fugu-raid` | メインスレッド軽量（オンメモリ） | なし（再読込） | レイド状態・参加者数・残り時間・残存Mob・自身参加状況 |
| 14 | `slot_odds` | casino | `fugu-gacha` | 純粋計算（スレッド安全） | `stake_1`, `stake_10`, `stake_100`, `stake_1000`, `stake_10000` | ベット額切替で当選確率・配当・RTPを即時更新 |
| 15 | `matome` | social | `fugu-discord-hub` | inspect: オンメモリ確認 / act: 非同期LLM | `generate` | **選択時にLLM自動発火禁止**。キャッシュ表示＋明示ボタンで手動要約生成 |
| 16 | `chatsound` | settings | `fugu-discord-hub` | メインスレッド（原子YAML保存） | `mode_off`, `mode_discord`, `mode_minecraft`, `mode_both` | 4モード即時切替＆状態バッジ更新 |
| 17 | `media_status` | settings | `fugu-media-bridge` | `GatewayClient.healthAsync()` 非同期 | `recheck` | Gateway疎通・登録アセット数・公開URL設定を表示 |

---

## 3. Wire Protocol 拡張（`fugu:hub_c2s` / `fugu:hub_s2c`, `v=1`）

### 3.1 C2S（最大 4096 UTF-8 bytes / 閉じたキー集合 / 生コマンド禁止）
- 既存: `HELLO`, `OPEN_REQUEST`, `REFRESH_REQUEST`, `EXECUTE(id)`
- 追加:
  - `INSPECT`: `{"v":1,"type":"INSPECT","id":"<entryId>"}`（cooldown `100ms`、`fugu_raid` 内はサイレント拒否）
  - `PANEL_ACTION`: `{"v":1,"type":"PANEL_ACTION","id":"<entryId>","action":"<actionId>"}`（cooldown `250ms`、`action` は `[a-z0-9_]{1,32}` かつ `/`, ` `, `:` 禁止、`fugu_raid` 内は `RAID_DENIED` 通知＋cooldown）
- 権限・可視性・`keepOpen==true` を毎回サーバー側で再検証する（fail-closed）。
- 非同期応答の追い越し対策としてプレイヤー単位の単調増加シーケンス `requestSeq` を保持し、完了時にメインスレッドへ戻してオンライン・非レイド・最新シーケンスを確認してから送信する。例外発生時はクライアントがローディング固定にならないようエラー `PANEL_VIEW` を返す。

### 3.2 S2C（最大 32000 UTF-8 bytes）
- `OPEN_MENU`: 各 `entry` オブジェクトに `"inlineView": <boolean>`（サーバーでは `entry.keepOpen()`）を追加。クライアントは `ENTRY_KEYS` に `"inlineView"` を許可し、省略時は `keepOpen` へフォールバック。
- 追加 `PANEL_VIEW`:
  ```json
  {
    "v": 1,
    "type": "PANEL_VIEW",
    "view": {
      "entryId": "...",
      "title": "...",
      "subtitle": "...",
      "statusBadge": "...",
      "statusTone": "info|ok|warn|danger",
      "metrics": [{"label":"...","value":"...","tone":"..."}],
      "sections": [{"heading":"...","rows":[{"label":"...","value":"...","subtext":"...","tone":"..."}]}],
      "actions": [{"id":"...","label":"...","style":"primary|secondary|danger","enabled":true}],
      "notice": "...",
      "noticeTone": "info|ok|warn|danger"
    }
  }
  ```
- **サイズ超過防止**: `HubWireCodec.panelView(view)` は UTF-8 バイト数が `MAX_S2C_BYTES (32000)` を超える場合、セクション末尾行から決定的にトリミングし省略注記を付与して確実に 32000B 以下でエンコードする（`null` 黙殺でローディング固着させない）。

---

## 4. Companion 2ペインUI設計（`fugu-companion-fabric`）

- **レイアウト (`HubLayoutMath`)**:
  - `iw >= 420`（例: `1280x720` @ GUI Scale 2 = `640x360`）: **左右2ペイン常時表示**（左 `listPane` 約42%・1列コンパクトカード、右 `inspectorPane` 約56%・ヘッダー＋スクロール可能KPI/テーブル領域＋固定アクションフッター）。
  - `iw < 420`（例: `640x360` @ GUI Scale 2 = `320x180`）: **狭幅1ペイン自動切替**（一覧 ⇄ 右ペイン詳細、詳細ヘッダーに `[← 一覧]` ボタン表示）。
  - `320x200` 〜 `1920x1080` の全解像度で非重複・完全内包を単体テストで数学的に保証する。
- **インタラクション (`HubMenuScreen` / `HubMenuState`)**:
  - 左ペインで `inlineView=true` 項目を選択すると即時 `INSPECT(id)` を送信し、右ペインへライブ結果を表示（`OPEN_MENU` 初期選択が `inlineView=true` の場合も自動 `INSPECT`）。
  - ヘッダーのメールボックスボタンは `rewards` タブへ移動し `fugu_mailbox`（未受取あり時は `fugu_claim`）を選択して即 `INSPECT` する（チャット誤爆なし）。
  - 右ペインのスクロールは `enableScissor` + `try/finally` で確実にクリップし、マウス座標に応じて左一覧／右インスペクタを独立スクロール。
  - 既存 `mailbox.png` / `mailbox_pending.png` 差分テクスチャをヘッダー・左カード・右ペインヘッダーすべてで使用。
  - 非インライン35項目を選択したときは右ペインに説明・コマンドヒント・カテゴリ表示と `[画面を開く]` / `[実行]` ボタン（`EXECUTE(id)`）を表示。

---

## 5. 実装レーン分割（ファイル重複ゼロ・5並列 Hydrogen）

1. **Lane 1 (`fugu-core-api`, `fugu-core-plugin`)**: SPI 3クラス＋単体テスト、`CoreHubPanelProvider`（`fugu_mailbox`, `fugu_claim`, `fugu_packs`）＋安全受取・再送信・単体テスト。
2. **Lane 2 (`fugu-command-hub`)**: `HubWireCodec` / `HubChannelHandler` / `HubPanelService`（`fugu_balance` / `bukka` ビルトイン＋ServicesManager 動的解決・サイズトリミング・`fugu_raid` 制御・単調シーケンス）＋単体テスト。
3. **Lane 3A (`fugu-player-ux`, `fugu-jobs-bridge`, `fugu-sign-shop`, `fugu-villager-bridge`, `fugu-minion-bridge`)**: 各プラグインの `HubPanelProvider` 実装・登録/解除・単体テスト。
4. **Lane 3B (`fugu-rpg`, `fugu-raid`, `fugu-gacha`, `fugu-discord-hub`, `fugu-media-bridge`)**: 各プラグインの `HubPanelProvider` 実装・登録/解除・`fugu-media-bridge` の `fugu-core-api` 依存追加・単体テスト。
5. **Lane 4 (`fugu-companion-fabric`)**: 2ペイン `HubLayoutMath`・`HubMenuModel`・`HubProtocolClient`・`HubMenuState`・`HubNetworking`・`HubClientMod`・`HubMenuScreen`・単体テスト・実クライアント GameTest 7枚撮影 (`docs/audits/b137-shots/`)。

---

## 6. 検証・受け入れ条件（DoD）

1. 全変更15モジュールの公式 Gradle テスト＆ビルド全 PASS（`docs/audits/b137-gradle-test.log`、`GAMETEST_LEAK_COUNT=0`）。
2. 実 Minecraft 26.2 + `FuguCompanion` Client GameTest 実行（`docs/audits/b137-client-gametest.log`）で2ペインインラインUI実機スクショ7枚（`docs/audits/b137-shots/01-*.png`〜`07-*.png`）撮影＆ピクセル差分・マゼンタ0px・メールアイコン反転・全角スペース耐性検証 PASS。
3. 独立パトロール（Gemini 4 Neon agy）による `docs/audits/B-137-PATROL.md` が **GO（P0=0 / P1=0 / P2=0）**。
4. `FuguCompanion-0.1.7-S9.jar` をインストーラー（`1.0.6`）＋packwiz＋verify `26.2` へ同期し `test-b134-installer.ps1` 全 PASS。
5. `FuguCore.jar` 変更に伴う `distribution/manifests/platform-s0-s3.json` 更新（SHA-256＋`compute-deployment-id.ps1` 正規 `deploymentId`）・verify `26.2` ステージング（`controlEpoch` 更新・`preflight passed=true`）・必要時 MediaGateway 再起動＋`/health` 200確認。
6. verify `26.2` で `b135-menu-hub` 2回連続 PASS ＋ `smoke` PASS（`fuguOrVia=0`・`server.properties`/`ops.json` 復元確認）。
7. `docs/audits/B-137-VERIFICATION.md`・`docs/STATUS.md`・`docs/NEXT-CONTEXT.md` 更新、`git diff --check` EXIT=0、本番 `26.2 - コピー` 未接触。

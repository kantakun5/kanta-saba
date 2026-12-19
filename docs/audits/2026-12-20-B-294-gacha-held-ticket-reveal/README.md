# B-294 実機メディア: 手持ちチケット開封演出（B-292）

すべて実機クライアント（Fabric Companion ClientBot の OpenGL 描画）のキャプチャです。
仕様再現プレビューは含みません。

- 実機シナリオ: `gacha-held-ticket-reveal`（`GachaHeldTicketRevealBotScenario`）
- 実行: `distribution/scripts/real-client-test.ps1 -Scenario gacha-held-ticket-reveal -Target <slot-3> -RequireCompanion`
- 連続フレーム: `FrameCaptureRecorder`（`FUGU_BOT_FRAMES_DIR`、15fps 指定・実効約10fps）
- 連続 PASS（最終コード）: run9（`20261220-010125-slot-3-p48192-gacha-held-ticket-reveal`）・run10（`20261220-010300-slot-3-p16500-gacha-held-ticket-reveal`）
- 証跡: `docs/audits/2026-12-20-B-294-evidence/run9|run10/`（report.json・done.flag・ログ・frames-capture-summary）
- 出所: 本フォルダのアニメーション・静止画は run10 から生成（`media-manifest.json` に SHA-256・フレーム範囲・fps）
- クライアント HUD: 正規の HUD 配置機能でスキルバーを左上へ小さく退避（チャット可読性のため）。再抽選メニューは結果タイトル・アクションバー要約が消えてから開く。

## 収録内容
- `anim/01-common-reveal.webp`: コモン開封（フレーム 134〜159、26フレーム、960×638、9.441fps、2.754秒、ループ、461,842B）
- `anim/02-legendary-result-reroll.webp`: レジェンダリー開封→結果→再抽選メニュー（フレーム 165〜231、67フレーム、960×638、10.235fps、6.546秒、ループ、1,816,860B）
- `01-common-item.png` 〜 `11-reroll-menu.png`: 実機静止画 11 枚（1084×720、run10）
  - 登録7枚: 01（①アイテム: 色あせた垂れ苔）、02（②エンチャント: 落下耐性）、03（③レベル抽選中…）、04（③レベル確定: Lv.6）、05（コモン結果）、10（レジェンダリー結果: 鞍／火炎耐性 Lv.620）、11（再抽選メニュー）
- 生成スクリプト: `tools/process_media.py`
- 検証スクリプト: `tools/verify_kantalab.py`（カタログ/メディア/AI検索）、`tools/kantalab-e2e-b292.mjs`（Playwright/CDP E2E）
- コンタクトシート: `contacts/contact-b292.jpg`

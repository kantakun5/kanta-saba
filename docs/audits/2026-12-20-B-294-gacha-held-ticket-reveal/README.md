# B-294 実機メディア: 手持ちチケット開封演出（B-292）

すべて実機クライアント（Fabric Companion ClientBot の OpenGL 描画）のキャプチャです。
仕様再現プレビューは含みません。

- 実機シナリオ: `gacha-held-ticket-reveal`（`GachaHeldTicketRevealBotScenario`）
- 実行: `distribution/scripts/real-client-test.ps1 -Scenario gacha-held-ticket-reveal -Target <slot-3> -RequireCompanion`
- 連続フレーム: `FrameCaptureRecorder`（`FUGU_BOT_FRAMES_DIR`、15fps 指定・実効約10fps）
- 連続 PASS: run4（`20261220-001844-slot-3-p37352-gacha-held-ticket-reveal`）・run5（`20261220-002026-slot-3-p17520-gacha-held-ticket-reveal`）
- 証跡: `docs/audits/2026-12-20-B-294-evidence/run4|run5/`（report.json・capture-summary・ログ）
- 出所: 本フォルダのアニメーション・静止画は run5 から生成（`media-manifest.json` に SHA-256・フレーム範囲・fps）

## 収録内容
- `anim/01-common-reveal.webp`: コモン開封（フレーム 135〜162、960×638、約10.268fps、2.727秒、ループ）
- `anim/02-legendary-result-reroll.webp`: レジェンダリー開封→結果→再抽選メニュー（フレーム 168〜207、960×638、約10.493fps、3.812秒、ループ）
- `01-common-item.png` 〜 `11-reroll-menu.png`: 実機静止画 11 枚（1084×720、run5）
- 生成スクリプト: `tools/process_media.py`
- コンタクトシート: `contacts/contact-b292.jpg`

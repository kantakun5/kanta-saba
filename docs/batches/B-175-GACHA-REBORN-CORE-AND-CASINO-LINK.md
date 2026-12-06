# B-175 ガチャ豪華刷新 Phase 1（サーバーコア・双方向 Companion 通信 FGC1/FGK1・最大10連・昇格演出・/gacha カジノ導線統一）

- **作成日**: 2026-12-06
- **状態**: CLOSED (PASS) — 2026-12-06
- **検証レポート**: [2026-12-06-B-175-verification.md](../audits/2026-12-06-B-175-verification.md)
- **対象モジュール**: `fugu-gacha`
- **ブランチ / 隔離 worktree**: `feat/b175-gacha-reborn-core` (`C:\fugu-work\wt-b175-gacha-reborn-core`)
- **関連バッチ**: `B-167`（カジノ Phase 1）, `B-170`（カジノ Phase 2 UI）, `B-176`（Companion `FuguGachaScreen` + `FuguAuctionScreen`）

## 1. スコープ

1. **A-2a (`/gacha` メニューのカジノ導線統一)**:
   - `GachaMenuGui` 下段の旧個別ボタン（`/blackjack`・`/coinflip`・`/slot odds`）を刷新し、中央下段へ VIP **「カジノラウンジ（/casino）」**（5大ゲーム＆共有JACKPOT直通）＋クイック起動ボタンを配置。バニラ参加でも即座に新カジノハブへ遷移。
2. **B-5a (`fugu-gacha` 双方向 Companion 演出コア `FGC1`/`FGK1` v1 + 最大10連開封 + 昇格フェイクアウト演出)**:
   - `GachaWireCodec`（`fugu:gacha_s2c` マジック `FGC1` v1 / `fugu:gacha_c2s` マジック `FGK1` v1、256KB/4KB 上限、既存全チャンネルと非衝突）。
   - `GachaCompanionBridge`: `/gacha` 起動時（Companion 接続中かつ非 `/gacha classic`）に双方向スナップショットを即配信（所持金・全レアリティチケット所持数・天井カウンター `pity/threshold`・日次コモン購入枠 `bought/5`・未受取件数・中断セッション有無・最新演出イベント `eventId`・リール演出ストリップ・当選景品リスト・昇格フェイクアウトフラグ・天井発動フラグ・無料スピンフラグ・再抽選モード＆価格）。
   - 1回引き（コイン or チケット）・**まとめて連続開封（最大 10 連・同一レアリティの所持チケットを一括消費して個別抽選＋天井更新＋PDC 保護付与＋未受取フォールバック安全交付）**・チケット購入（×1/×5）・再抽選（アイテム/エンチャ/Lv）・未受取回収・中断再開・`/gacha classic` チェスト切替に対応。
   - 既存バニラチェストリール (`GachaReelGui`)、チケット右クリック開封、クラフト9枚変換、極上チケット、釣り/宝箱ドロップ、全単体テスト＆ライブテストシナリオは 100% 下位互換維持。

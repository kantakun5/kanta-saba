# B-188: Dedicated Sign-Shop & Tax/Treasury Companion UIs (Minecraft Native Stone & Wood v2)

- **Status**: **CLOSED** (2026-12-06 — 実装・単体 480/480・独立パトロール・ライブ 2 連続・実クライアント 2 連続・独立 Visual QA Round 3 全 6 カット PASS 完了)
- **Date**: 2026-12-06
- **Branch**: `feat/b188-signshop-treasury-ui`
- **Modules**: `fugu-companion-client`, `fugu-sign-shop`, `fugu-jobs-bridge`, `fugu-companion-fabric`
- **Locked User Decisions**:
  - **Scope (`1-A`)**: Build BOTH dedicated Companion UIs — Sign-Shop (`SignShopScreen`, `/fugushop`) AND Tax & Treasury (`TreasuryTaxScreen`, `/tax` & `/treasury`), plus sync `/menu` inline `tax` panel with live treasury balance, goal progress, and active boost.
  - **Design (`2-A`)**: Minecraft Native Stone & Wood v2 (`docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md`) — `442x256` Plan C floating 2-container window (`McGuiChrome.drawTexturedContainerPanel`, `drawWoodHeaderBar`, `McCreativeTabButton`, `McLightDisabledButton`, `drawDenseSlotTile`, `drawMicroPriceTag`, `drawBalancePillWithEmerald`, `drawParchmentSpeechBox`, `drawProgressBar`, Mojang purple tooltips), 1.0x crisp Japanese font, zero neon, WCAG AA >= 4.5:1.
  - **Vanilla Compatibility**: `companion-required: false`. Non-modded clients and players who opt into classic mode (`/fugushop classic`, `/tax classic`, `/treasury classic`, or the in-screen `旧GUI` / `チャット` button) receive the existing B-180 chest GUI / chat output.

## Wire Protocols

### 1. Sign-Shop (`fugu:signshop_s2c` / `fugu:signshop_c2s`)
- **S2C Magic**: `FSS1` v1 (max 256 KiB)
  - Tabs: `BROWSE`（「お店をさがす」）, `MANAGE`（「マイ店舗管理」）, `CREATE`（ワンタッチ出店モード）
  - Includes filtered browse shelf (5x4 dense slot grid, 20/page), owner shop roster, active create/manage draft with live oracle quote, owner sales totals & recent 25 sales, player coin balance, tax percent (uniform 2%), server-side high-risk trade arming token, and terms fingerprint for bait-and-switch protection.
- **C2S Magic**: `FSA1` v1 (max 4 KiB)
  - Actions: `OPEN_TAB`, `QUERY_UPDATE`, `TRADE_REMOTE`, `LOCATE_SHOP`, `MANAGE_SELECT`, `MANAGE_SAVE`, `MANAGE_SWAP_HAND`, `MANAGE_DELETE`, `CREATE_CONFIRM`, `OPEN_CLASSIC`, `CLOSE`
  - Server enforces: 150ms per-player rate limit, bait-and-switch terms verification (`mode|pricingMode|unitPriceMinor|templateHash`), server-authoritative 2-step confirmation (300ms..5s) on high-risk items, 6m reach + `BlockPlaceEvent` protection on Quick Create, ownership/`fugu.signshop.admin` + `loadShopChunks` on Manage Save/Delete.

### 2. Tax & Treasury (`fugu:treasury_s2c` / `fugu:treasury_c2s`)
- **S2C Magic**: `FTR1` v1 (max 128 KiB)
  - Tabs: `OVERVIEW`（「今日の税・国庫」）, `HISTORY`（「還元履歴」）, `ADMIN`（「国庫管理」, visible only when `fugu.treasury.admin`)
  - Includes player daily Jobs gross/tax/bracket/next-stage/reset countdown, progressive bracket table (`0~15,000: 0%` / `15,000超~50,000: 5%` / `50,000超: 10%`), live treasury balance & goal progress, active cashback boost details, auto-trigger settings, server tax summary, recent 20 redemption records, and online player roster (OP only).
- **C2S Magic**: `FTA1` v1 (max 4 KiB)
  - Actions: `OPEN_TAB`, `REFRESH`, `ADMIN_DIVIDEND`, `ADMIN_BOOST_START`, `ADMIN_BOOST_STOP`, `ADMIN_GRANT`, `ADMIN_BURN`, `ADMIN_AUTO_SET`, `OPEN_CLASSIC`, `CLOSE`
  - Server enforces: 150ms per-player rate limit, strict `fugu.treasury.admin` check on every `ADMIN_*` action and `ADMIN` tab, off-main-thread SQLite/balance snapshot assembly, and strict zero-inflation invariant (transfers & sink burns only, never coin minting).

## Verification Gates (ALL PASSED — 2026-12-06)
1. **PASS**: Pure-Java unit tests — **480/480 PASS** (`fugu-companion-client` 244, `fugu-sign-shop` 73, `fugu-jobs-bridge` 36, `fugu-companion-fabric` 127; 0 fail/error/skip).
2. **PASS**: `BOT_HITS=0` and `JIJ_BOT_HITS=0` on `FuguCompanion-0.1.6-S9.jar` (`compileClientBotJava` PASS).
3. **PASS**: Independent Read-Only Patrol — Server R5 `P0=0, P1=0, P2=0` / Client R5 `P0=0, P1=0, P2=1` ([2026-12-06-B-188-patrol.md](../audits/2026-12-06-B-188-patrol.md)).
4. **PASS**: Isolated verify slot (`slot-3`) — `live-test.ps1 -Scenario b180-tax-treasury-signshop` 2x consecutive PASS (`fuguVia=0`) + `real-client-test.ps1 -Scenario b188-ui` 2x consecutive PASS (`fuguErrors=0`, `screenshots=6`, `properties/ops match=True`) ([2026-12-06-B-188-verification.md](../audits/2026-12-06-B-188-verification.md)).
5. **PASS**: Independent Multimodal Visual QA (`gemini-4-neon-high`) — Round 3 FINAL **6/6 PASS (`P0=0, P1=0, P2=0`)** ([2026-12-06-B-188-visual-qa.md](../audits/2026-12-06-B-188-visual-qa.md), `docs/audits/2026-12-06-B-188-evidence-shots/`).

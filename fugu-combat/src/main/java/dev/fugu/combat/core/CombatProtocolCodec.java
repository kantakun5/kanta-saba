package dev.fugu.combat.core;

import dev.fugu.api.combat.BossElement;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Binary framing + JSON codec for Companion independent combat channels.
 *
 * <p>S2C {@code fugu:combat_state_s2c}: 4B magic FCS1 + 2B uint16 v1 + 4B int32 length (<=32768) + UTF-8 JSON.
 * C2S {@code fugu:combat_input_c2s}: 4B magic FCI1 + 2B uint16 v1 + 2B uint16 length (<=256) + UTF-8 action.
 */
public final class CombatProtocolCodec {
    public static final String CHANNEL_STATE_S2C = "fugu:combat_state_s2c";
    public static final String CHANNEL_INPUT_C2S = "fugu:combat_input_c2s";

    public static final int MAGIC_S2C = 0x46435331; // FCS1
    public static final int MAGIC_C2S = 0x46434931; // FCI1
    public static final int PROTOCOL_VERSION = 1;
    public static final int MAX_S2C_JSON_BYTES = 32_768;
    public static final int MAX_C2S_ACTION_BYTES = 256;
    public static final int MAX_TARGET_DEBUFFS = 6;
    public static final int MAX_PEERS = 24;

    private static final Set<String> ALLOWED_ACTIONS =
            Set.of(
                    "MODE:TOGGLE",
                    "MODE:COMBAT",
                    "MODE:LIFE",
                    "SKILL:0",
                    "SKILL:1",
                    "SKILL:2",
                    "SKILL:3",
                    "SKILL:4",
                    "SKILL:5",
                    "DODGE",
                    "HEAVY",
                    "MACRO",
                    "OPEN:HUB",
                    "OPEN:LOADOUT",
                    "OPEN:FORGE",
                    "OPEN:PASSIVES",
                    "OPEN:CLASS",
                    "OPEN:MACRO",
                    "MIGRATE_PAPER",
                    "AUTO_EQUIP");

    /**
     * B-238 equipment purchase action (design §6.1): {@code
     * BUY_DUMMY:v2:<quoteId>:<orderOpId>:<expectedPriceMinor>:<catalogGeneration>:<viewEpoch>}.
     * The legacy {@code GIVE_DUMMY} free-grant action is intentionally not valid anymore.
     */
    public static final Pattern BUY_DUMMY_PATTERN =
            Pattern.compile(
                    "^BUY_DUMMY:v2:([a-zA-Z0-9_-]{8,48}):([a-zA-Z0-9_-]{8,48}):([1-9][0-9]{0,9}):([0-9]{1,18}):([0-9]{1,18})$");

    public record BuyDummyAction(
            String quoteId, String orderOpId, long expectedPriceMinor, long catalogGeneration, long viewEpoch) {}

    public static Optional<BuyDummyAction> parseBuyDummyAction(String action) {
        if (action == null) {
            return Optional.empty();
        }
        Matcher matcher = BUY_DUMMY_PATTERN.matcher(action);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(
                    new BuyDummyAction(
                            matcher.group(1),
                            matcher.group(2),
                            Long.parseLong(matcher.group(3)),
                            Long.parseLong(matcher.group(4)),
                            Long.parseLong(matcher.group(5))));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    public static String encodeBuyDummyAction(
            String quoteId,
            String orderOpId,
            long expectedPriceMinor,
            long catalogGeneration,
            long viewEpoch) {
        String action =
                "BUY_DUMMY:v2:"
                        + quoteId
                        + ":"
                        + orderOpId
                        + ":"
                        + expectedPriceMinor
                        + ":"
                        + catalogGeneration
                        + ":"
                        + viewEpoch;
        if (action.getBytes(StandardCharsets.UTF_8).length > MAX_C2S_ACTION_BYTES
                || parseBuyDummyAction(action).isEmpty()) {
            throw new IllegalArgumentException("invalid BUY_DUMMY action");
        }
        return action;
    }

    private CombatProtocolCodec() {}

    public record SlotState(
            int slot,
            String id,
            String name,
            boolean evolved,
            int level,
            String rarity,
            String element,
            int soulCost,
            long cdMs,
            long cdMaxMs,
            boolean ult,
            boolean ready) {}

    public record StatsSnapshot(
            int damagePct,
            int skillDamagePct,
            double critChancePct,
            double critDamagePct,
            int cooldownPct,
            int maxHealthPct,
            int moveSpeedPct,
            int damageReductionPct,
            int soulDamagePct,
            int elementDamagePct,
            double skillRange,
            int castSpeedPct,
            int healingPct,
            int ccResistPct) {}

    public record DummySnapshot(
            boolean active,
            double dps5s,
            double total,
            double maxHit,
            int hits,
            String profile) {
        public static DummySnapshot inactive() {
            return new DummySnapshot(false, 0.0, 0.0, 0.0, 0, "");
        }
    }

    /**
     * B-238 training-dummy shop row (design §6.1). {@code quoteId} stays empty until a durable
     * quote exists; the client must keep the purchase action disabled while it is empty.
     */
    public record DummyShop(
            boolean enabled,
            boolean unlocked,
            String itemKey,
            String optionArg,
            long priceMinor,
            String quoteId,
            long catalogGeneration,
            long providerRegEpoch,
            long viewEpoch,
            int placedCount,
            int maxPlaced,
            int ownedCount,
            int maxOwned,
            boolean eligible,
            String reason,
            String traderLocationHint) {
        public DummyShop {
            itemKey = itemKey == null ? "" : itemKey;
            optionArg = optionArg == null ? "" : optionArg;
            quoteId = quoteId == null ? "" : quoteId;
            reason = reason == null ? "" : reason;
            traderLocationHint = traderLocationHint == null ? "" : traderLocationHint;
        }

        public static DummyShop disabled() {
            return new DummyShop(false, false, "", "", 0L, "", 0L, 0L, 0L, 0, 2, 0, 2, false, "", "");
        }
    }

    /**
     * ターゲット情報（B-275 §2.6 で任意フィールドを追加）。
     *
     * <p>末尾 6 フィールド（弱点・体勢）は任意拡張で、既存 7 引数構築は overload として残す。
     * JSON 出力は弱点が非空または体勢上限が正値のときだけ任意キーを付与し、それ以外は
     * 従来 JSON と完全一致させる（旧クライアント互換）。</p>
     */
    public record TargetSnapshot(
            boolean active,
            String name,
            double hp,
            double maxHp,
            double dist,
            boolean boss,
            List<String> debuffs,
            String weakness,
            double stance,
            double stanceMax,
            boolean stanceBroken,
            long staggerRemainMs,
            long stanceLockedMs) {
        /** 体勢上限の正規化上限（0..1000）。 */
        public static final double MAX_STANCE_MAX = 1000.0;

        public TargetSnapshot {
            name = name == null ? "" : name;
            hp = Double.isFinite(hp) ? Math.max(0.0, hp) : 0.0;
            maxHp = Double.isFinite(maxHp) ? Math.max(0.0, maxHp) : 0.0;
            dist = Double.isFinite(dist) ? Math.max(0.0, dist) : 0.0;
            weakness = normalizeWeakness(weakness);
            stanceMax = sanitizeStanceMax(stanceMax);
            stance = sanitizeStance(stance, stanceMax);
            staggerRemainMs = Math.max(0L, staggerRemainMs);
            stanceLockedMs = Math.max(0L, stanceLockedMs);
            if (debuffs == null || debuffs.isEmpty()) {
                debuffs = List.of();
            } else {
                List<String> capped = new ArrayList<>(Math.min(debuffs.size(), MAX_TARGET_DEBUFFS));
                for (String debuff : debuffs) {
                    if (debuff != null && !debuff.isBlank()) {
                        capped.add(debuff);
                        if (capped.size() >= MAX_TARGET_DEBUFFS) {
                            break;
                        }
                    }
                }
                debuffs = capped.isEmpty() ? List.of() : List.copyOf(capped);
            }
        }

        /** 既存 7 引数構築（体勢任意フィールドは既定値）。 */
        public TargetSnapshot(
                boolean active,
                String name,
                double hp,
                double maxHp,
                double dist,
                boolean boss,
                List<String> debuffs) {
            this(active, name, hp, maxHp, dist, boss, debuffs, "", 0.0, 0.0, false, 0L, 0L);
        }

        public static TargetSnapshot inactive() {
            return new TargetSnapshot(false, "", 0.0, 0.0, 0.0, false, List.of());
        }

        private static String normalizeWeakness(String weakness) {
            return BossElement.parse(weakness).map(BossElement::id).orElse("");
        }

        private static double sanitizeStanceMax(double stanceMax) {
            if (!Double.isFinite(stanceMax) || stanceMax <= 0.0) {
                return 0.0;
            }
            return Math.min(stanceMax, MAX_STANCE_MAX);
        }

        private static double sanitizeStance(double stance, double stanceMax) {
            if (!Double.isFinite(stance) || stance <= 0.0 || stanceMax <= 0.0) {
                return 0.0;
            }
            return Math.min(stance, stanceMax);
        }
    }

    public record PeerActorState(String uuid, String job, String mode) {
        public PeerActorState {
            uuid = uuid == null ? "" : uuid;
            job = job == null ? "" : job;
            mode = mode == null ? "" : mode;
        }
    }

    public record StateSnapshot(
            int v,
            String job,
            String jobDisplay,
            String weaponIcon,
            String mode,
            int souls,
            int soulCap,
            int comboIndex,
            long comboRemainMs,
            long comboMaxMs,
            int proofs,
            int passivePoints,
            long dodgeCdMs,
            long dodgeMaxMs,
            long justDodgeMs,
            List<SlotState> slots,
            int storageCount,
            int paperSkillsCount,
            StatsSnapshot stats,
            DummySnapshot dummy,
            String notice,
            TargetSnapshot target,
            List<PeerActorState> peers,
            int equipmentContractVersion,
            DummyShop dummyShop) {
        public StateSnapshot {
            target = target == null ? TargetSnapshot.inactive() : target;
            if (peers == null || peers.isEmpty()) {
                peers = List.of();
            } else {
                List<PeerActorState> capped = new ArrayList<>(Math.min(peers.size(), MAX_PEERS));
                for (PeerActorState peer : peers) {
                    if (peer != null) {
                        capped.add(peer);
                        if (capped.size() >= MAX_PEERS) {
                            break;
                        }
                    }
                }
                peers = capped.isEmpty() ? List.of() : List.copyOf(capped);
            }
        }

        public StateSnapshot(
                int v,
                String job,
                String jobDisplay,
                String weaponIcon,
                String mode,
                int souls,
                int soulCap,
                int comboIndex,
                long comboRemainMs,
                long comboMaxMs,
                int proofs,
                int passivePoints,
                long dodgeCdMs,
                long dodgeMaxMs,
                long justDodgeMs,
                List<SlotState> slots,
                int storageCount,
                int paperSkillsCount,
                StatsSnapshot stats,
                DummySnapshot dummy,
                String notice) {
            this(
                    v,
                    job,
                    jobDisplay,
                    weaponIcon,
                    mode,
                    souls,
                    soulCap,
                    comboIndex,
                    comboRemainMs,
                    comboMaxMs,
                    proofs,
                    passivePoints,
                    dodgeCdMs,
                    dodgeMaxMs,
                    justDodgeMs,
                    slots,
                    storageCount,
                    paperSkillsCount,
                    stats,
                    dummy,
                    notice,
                    TargetSnapshot.inactive(),
                    List.of());
        }

        /**
         * Pre-B-238 extended construction (with target/peers). Kept source-compatible for
         * out-of-scope callers: equipment fields default to {@code 0} / {@code null}.
         */
        public StateSnapshot(
                int v,
                String job,
                String jobDisplay,
                String weaponIcon,
                String mode,
                int souls,
                int soulCap,
                int comboIndex,
                long comboRemainMs,
                long comboMaxMs,
                int proofs,
                int passivePoints,
                long dodgeCdMs,
                long dodgeMaxMs,
                long justDodgeMs,
                List<SlotState> slots,
                int storageCount,
                int paperSkillsCount,
                StatsSnapshot stats,
                DummySnapshot dummy,
                String notice,
                TargetSnapshot target,
                List<PeerActorState> peers) {
            this(
                    v,
                    job,
                    jobDisplay,
                    weaponIcon,
                    mode,
                    souls,
                    soulCap,
                    comboIndex,
                    comboRemainMs,
                    comboMaxMs,
                    proofs,
                    passivePoints,
                    dodgeCdMs,
                    dodgeMaxMs,
                    justDodgeMs,
                    slots,
                    storageCount,
                    paperSkillsCount,
                    stats,
                    dummy,
                    notice,
                    target,
                    peers,
                    0,
                    null);
        }
    }

    public static boolean isValidAction(String action) {
        return action != null
                && (ALLOWED_ACTIONS.contains(action) || BUY_DUMMY_PATTERN.matcher(action).matches());
    }

    public static byte[] encodeStateS2C(StateSnapshot state) {
        if (state == null) {
            throw new IllegalArgumentException("state");
        }
        String json = toJson(state);
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_S2C_JSON_BYTES) {
            // Trim notice first, then gracefully trim peers list if payload approaches 32 KiB limit.
            List<PeerActorState> peers = state.peers() == null ? List.of() : state.peers();
            StateSnapshot trimmed = copyTrimmed(state, "", peers);
            utf8 = toJson(trimmed).getBytes(StandardCharsets.UTF_8);
            while (utf8.length > MAX_S2C_JSON_BYTES && !peers.isEmpty()) {
                int nextCount = peers.size() == 1 ? 0 : peers.size() / 2;
                peers = nextCount == 0 ? List.of() : peers.subList(0, nextCount);
                trimmed = copyTrimmed(state, "", peers);
                utf8 = toJson(trimmed).getBytes(StandardCharsets.UTF_8);
            }
            if (utf8.length > MAX_S2C_JSON_BYTES) {
                throw new IllegalArgumentException("S2C JSON exceeds max bytes: " + utf8.length);
            }
        }
        ByteBuffer buf = ByteBuffer.allocate(4 + 2 + 4 + utf8.length).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(MAGIC_S2C);
        buf.putShort((short) PROTOCOL_VERSION);
        buf.putInt(utf8.length);
        buf.put(utf8);
        return buf.array();
    }

    private static StateSnapshot copyTrimmed(
            StateSnapshot state, String notice, List<PeerActorState> peers) {
        return new StateSnapshot(
                state.v(),
                state.job(),
                state.jobDisplay(),
                state.weaponIcon(),
                state.mode(),
                state.souls(),
                state.soulCap(),
                state.comboIndex(),
                state.comboRemainMs(),
                state.comboMaxMs(),
                state.proofs(),
                state.passivePoints(),
                state.dodgeCdMs(),
                state.dodgeMaxMs(),
                state.justDodgeMs(),
                state.slots(),
                state.storageCount(),
                state.paperSkillsCount(),
                state.stats(),
                state.dummy(),
                notice,
                state.target(),
                peers,
                state.equipmentContractVersion(),
                state.dummyShop());
    }

    public static String decodeStateJsonS2C(byte[] payload) {
        if (payload == null || payload.length < 10) {
            throw new IllegalArgumentException("S2C payload too short");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        int magic = buf.getInt();
        if (magic != MAGIC_S2C) {
            throw new IllegalArgumentException("Invalid S2C magic: " + Integer.toHexString(magic));
        }
        int version = Short.toUnsignedInt(buf.getShort());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("Unsupported S2C version: " + version);
        }
        int len = buf.getInt();
        if (len < 0 || len > MAX_S2C_JSON_BYTES || buf.remaining() != len) {
            throw new IllegalArgumentException("Invalid S2C JSON length: " + len);
        }
        byte[] jsonBytes = new byte[len];
        buf.get(jsonBytes);
        return new String(jsonBytes, StandardCharsets.UTF_8);
    }

    public static byte[] encodeInputC2S(String action) {
        if (action == null || action.isEmpty()) {
            throw new IllegalArgumentException("action");
        }
        byte[] utf8 = action.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_C2S_ACTION_BYTES) {
            throw new IllegalArgumentException("C2S action exceeds max bytes: " + utf8.length);
        }
        ByteBuffer buf = ByteBuffer.allocate(4 + 2 + 2 + utf8.length).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(MAGIC_C2S);
        buf.putShort((short) PROTOCOL_VERSION);
        buf.putShort((short) utf8.length);
        buf.put(utf8);
        return buf.array();
    }

    public static String decodeInputC2S(byte[] payload) {
        if (payload == null || payload.length < 8) {
            throw new IllegalArgumentException("C2S payload too short");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        int magic = buf.getInt();
        if (magic != MAGIC_C2S) {
            throw new IllegalArgumentException("Invalid C2S magic: " + Integer.toHexString(magic));
        }
        int version = Short.toUnsignedInt(buf.getShort());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("Unsupported C2S version: " + version);
        }
        int len = Short.toUnsignedInt(buf.getShort());
        if (len <= 0 || len > MAX_C2S_ACTION_BYTES || buf.remaining() != len) {
            throw new IllegalArgumentException("Invalid C2S action length: " + len);
        }
        byte[] bytes = new byte[len];
        buf.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public static String toJson(StateSnapshot s) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append('{');
        field(sb, "v", s.v()).append(',');
        field(sb, "equipmentContractVersion", s.equipmentContractVersion()).append(',');
        field(sb, "job", nonNull(s.job())).append(',');
        field(sb, "jobDisplay", nonNull(s.jobDisplay())).append(',');
        field(sb, "weaponIcon", nonNull(s.weaponIcon())).append(',');
        field(sb, "mode", nonNull(s.mode())).append(',');
        field(sb, "souls", s.souls()).append(',');
        field(sb, "soulCap", s.soulCap()).append(',');
        field(sb, "comboIndex", s.comboIndex()).append(',');
        field(sb, "comboRemainMs", s.comboRemainMs()).append(',');
        field(sb, "comboMaxMs", s.comboMaxMs()).append(',');
        field(sb, "proofs", s.proofs()).append(',');
        field(sb, "passivePoints", s.passivePoints()).append(',');
        field(sb, "dodgeCdMs", s.dodgeCdMs()).append(',');
        field(sb, "dodgeMaxMs", s.dodgeMaxMs()).append(',');
        field(sb, "justDodgeMs", s.justDodgeMs()).append(',');
        sb.append("\"slots\":[");
        List<SlotState> slots = s.slots() == null ? List.of() : s.slots();
        for (int i = 0; i < slots.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendSlot(sb, slots.get(i));
        }
        sb.append("],");
        field(sb, "storageCount", s.storageCount()).append(',');
        field(sb, "paperSkillsCount", s.paperSkillsCount()).append(',');
        sb.append("\"stats\":");
        appendStats(sb, s.stats() == null ? new StatsSnapshot(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) : s.stats());
        sb.append(',');
        sb.append("\"dummy\":");
        appendDummy(sb, s.dummy() == null ? DummySnapshot.inactive() : s.dummy());
        sb.append(',');
        field(sb, "notice", nonNull(s.notice())).append(',');
        sb.append("\"target\":");
        appendTarget(sb, s.target() == null ? TargetSnapshot.inactive() : s.target());
        sb.append(',');
        sb.append("\"peers\":[");
        List<PeerActorState> peers = s.peers() == null ? List.of() : s.peers();
        int peerCount = Math.min(peers.size(), MAX_PEERS);
        for (int i = 0; i < peerCount; i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendPeer(sb, peers.get(i));
        }
        sb.append(']');
        sb.append(",\"dummyShop\":");
        if (s.dummyShop() == null) {
            sb.append("null");
        } else {
            appendDummyShop(sb, s.dummyShop());
        }
        sb.append('}');
        return sb.toString();
    }

    private static void appendSlot(StringBuilder sb, SlotState slot) {
        sb.append('{');
        field(sb, "slot", slot.slot()).append(',');
        field(sb, "id", nonNull(slot.id())).append(',');
        field(sb, "name", nonNull(slot.name())).append(',');
        field(sb, "evolved", slot.evolved()).append(',');
        field(sb, "level", slot.level()).append(',');
        field(sb, "rarity", nonNull(slot.rarity())).append(',');
        field(sb, "element", nonNull(slot.element())).append(',');
        field(sb, "soulCost", slot.soulCost()).append(',');
        field(sb, "cdMs", slot.cdMs()).append(',');
        field(sb, "cdMaxMs", slot.cdMaxMs()).append(',');
        field(sb, "ult", slot.ult()).append(',');
        field(sb, "ready", slot.ready());
        sb.append('}');
    }

    private static void appendStats(StringBuilder sb, StatsSnapshot st) {
        sb.append('{');
        field(sb, "damagePct", st.damagePct()).append(',');
        field(sb, "skillDamagePct", st.skillDamagePct()).append(',');
        field(sb, "critChancePct", st.critChancePct()).append(',');
        field(sb, "critDamagePct", st.critDamagePct()).append(',');
        field(sb, "cooldownPct", st.cooldownPct()).append(',');
        field(sb, "maxHealthPct", st.maxHealthPct()).append(',');
        field(sb, "moveSpeedPct", st.moveSpeedPct()).append(',');
        field(sb, "damageReductionPct", st.damageReductionPct()).append(',');
        field(sb, "soulDamagePct", st.soulDamagePct()).append(',');
        field(sb, "elementDamagePct", st.elementDamagePct()).append(',');
        field(sb, "skillRange", st.skillRange()).append(',');
        field(sb, "castSpeedPct", st.castSpeedPct()).append(',');
        field(sb, "healingPct", st.healingPct()).append(',');
        field(sb, "ccResistPct", st.ccResistPct());
        sb.append('}');
    }

    private static void appendDummy(StringBuilder sb, DummySnapshot d) {
        sb.append('{');
        field(sb, "active", d.active()).append(',');
        field(sb, "dps5s", d.dps5s()).append(',');
        field(sb, "total", d.total()).append(',');
        field(sb, "maxHit", d.maxHit()).append(',');
        field(sb, "hits", d.hits()).append(',');
        field(sb, "profile", nonNull(d.profile()));
        sb.append('}');
    }

    private static void appendDummyShop(StringBuilder sb, DummyShop shop) {
        sb.append('{');
        field(sb, "enabled", shop.enabled()).append(',');
        field(sb, "unlocked", shop.unlocked()).append(',');
        field(sb, "itemKey", nonNull(shop.itemKey())).append(',');
        field(sb, "optionArg", nonNull(shop.optionArg())).append(',');
        field(sb, "priceMinor", shop.priceMinor()).append(',');
        field(sb, "quoteId", nonNull(shop.quoteId())).append(',');
        field(sb, "catalogGeneration", shop.catalogGeneration()).append(',');
        field(sb, "providerRegEpoch", shop.providerRegEpoch()).append(',');
        field(sb, "viewEpoch", shop.viewEpoch()).append(',');
        field(sb, "placedCount", shop.placedCount()).append(',');
        field(sb, "maxPlaced", shop.maxPlaced()).append(',');
        field(sb, "ownedCount", shop.ownedCount()).append(',');
        field(sb, "maxOwned", shop.maxOwned()).append(',');
        field(sb, "eligible", shop.eligible()).append(',');
        field(sb, "reason", nonNull(shop.reason())).append(',');
        field(sb, "traderLocationHint", nonNull(shop.traderLocationHint()));
        sb.append('}');
    }

    private static void appendTarget(StringBuilder sb, TargetSnapshot t) {
        sb.append('{');
        field(sb, "active", t.active()).append(',');
        field(sb, "name", nonNull(t.name())).append(',');
        field(sb, "hp", t.hp()).append(',');
        field(sb, "maxHp", t.maxHp()).append(',');
        field(sb, "dist", t.dist()).append(',');
        field(sb, "boss", t.boss()).append(',');
        sb.append("\"debuffs\":[");
        List<String> debuffs = t.debuffs() == null ? List.of() : t.debuffs();
        int count = Math.min(debuffs.size(), MAX_TARGET_DEBUFFS);
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendEscapedString(sb, nonNull(debuffs.get(i)));
        }
        sb.append(']');
        // B-275 §2.6: 弱点/体勢の任意キーは情報があるときだけ付与する（省略時は従来 JSON と完全一致）。
        if (!t.weakness().isEmpty() || t.stanceMax() > 0.0) {
            sb.append(',');
            field(sb, "weakness", t.weakness()).append(',');
            field(sb, "stance", t.stance()).append(',');
            field(sb, "stanceMax", t.stanceMax()).append(',');
            field(sb, "stanceBroken", t.stanceBroken()).append(',');
            field(sb, "staggerRemainMs", t.staggerRemainMs()).append(',');
            field(sb, "stanceLockedMs", t.stanceLockedMs());
        }
        sb.append('}');
    }

    private static void appendPeer(StringBuilder sb, PeerActorState p) {
        sb.append('{');
        field(sb, "u", nonNull(p.uuid())).append(',');
        field(sb, "j", nonNull(p.job())).append(',');
        field(sb, "m", nonNull(p.mode()));
        sb.append('}');
    }

    private static StringBuilder field(StringBuilder sb, String key, String value) {
        sb.append('"').append(key).append("\":");
        appendEscapedString(sb, value);
        return sb;
    }

    private static StringBuilder field(StringBuilder sb, String key, int value) {
        return sb.append('"').append(key).append("\":").append(value);
    }

    private static StringBuilder field(StringBuilder sb, String key, long value) {
        return sb.append('"').append(key).append("\":").append(value);
    }

    private static StringBuilder field(StringBuilder sb, String key, boolean value) {
        return sb.append('"').append(key).append("\":").append(value);
    }

    private static StringBuilder field(StringBuilder sb, String key, double value) {
        double clean = Double.isFinite(value) ? value : 0.0;
        String formatted = String.format(Locale.ROOT, "%.2f", clean);
        return sb.append('"').append(key).append("\":").append(formatted);
    }

    private static void appendEscapedString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    /** Per-player C2S rate limiter: >=40ms interval and <=20 messages per 1000ms. */
    public static final class C2sRateLimiter {
        public static final long MIN_INTERVAL_MS = 40L;
        public static final long WINDOW_MS = 1_000L;
        public static final int MAX_PER_WINDOW = 20;

        private static final class Bucket {
            long lastAtMs;
            final Deque<Long> timestamps = new ArrayDeque<>();
        }

        private final Map<UUID, Bucket> buckets = new ConcurrentHashMap<>();

        public boolean allow(UUID playerId, long nowMs) {
            if (playerId == null) {
                return false;
            }
            Bucket bucket = buckets.computeIfAbsent(playerId, ignored -> new Bucket());
            synchronized (bucket) {
                if (bucket.lastAtMs > 0L && nowMs - bucket.lastAtMs < MIN_INTERVAL_MS) {
                    return false;
                }
                long cutoff = nowMs - WINDOW_MS;
                while (!bucket.timestamps.isEmpty() && bucket.timestamps.peekFirst() <= cutoff) {
                    bucket.timestamps.removeFirst();
                }
                if (bucket.timestamps.size() >= MAX_PER_WINDOW) {
                    return false;
                }
                bucket.lastAtMs = nowMs;
                bucket.timestamps.addLast(nowMs);
                return true;
            }
        }

        public void remove(UUID playerId) {
            if (playerId != null) {
                buckets.remove(playerId);
            }
        }
    }
}

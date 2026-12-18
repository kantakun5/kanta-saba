package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.contracts.error.FuguErrorCode;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * P1-2（WAL順序）／P2-1／P2-4／P2-5／P2-6 の検証。
 * メールボックス配送の確定後にローカル確定、失敗時は保留トークン先行永続化、
 * 旧形式保留の移行、復元不能保留の退避、encounter ID長、飽和加算を固定する。
 */
class HuntResidueWalMailboxTest {
    private static final Logger LOGGER = Logger.getLogger(HuntResidueWalMailboxTest.class.getName());
    private static final String ENC = "0123456789abcdef01234567";

    static final class FakeGateway implements HuntResidueMailbox.MailGateway {
        private HuntResidueMailbox.DeliveryOutcome outcome;
        private final List<String> keys = new ArrayList<>();
        private final List<String> payloads = new ArrayList<>();

        FakeGateway(HuntResidueMailbox.DeliveryOutcome outcome) {
            this.outcome = outcome;
        }

        @Override
        public HuntResidueMailbox.DeliveryOutcome send(
                UUID playerId, String idempotencyKey, String itemB64, int count) {
            keys.add(idempotencyKey);
            payloads.add(itemB64);
            return outcome;
        }
    }

    // Paper の Registry を初期化しないよう no-arg super() + オーバーライドで代用する（他モジュールの前例どおり）。
    static final class FakeStack extends ItemStack {
        FakeStack() {
            super();
        }

        @Override
        public Material getType() {
            return Material.IRON_INGOT;
        }

        @Override
        public int getAmount() {
            return 1;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public byte[] serializeAsBytes() {
            return "fake-item".getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public FakeStack clone() {
            return this;
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0d;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (Optional.class.isAssignableFrom(type)) {
            return Optional.empty();
        }
        if (Map.class.isAssignableFrom(type)) {
            return Map.of();
        }
        if (List.class.isAssignableFrom(type)) {
            return List.of();
        }
        return null;
    }

    private static Player fakePlayer(UUID id, List<String> messages, PlayerInventory inventory) {
        return (Player)
                Proxy.newProxyInstance(
                        HuntResidueWalMailboxTest.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getUniqueId" -> {
                                    return id;
                                }
                                case "isOnline" -> {
                                    return true;
                                }
                                case "isDead" -> {
                                    return false;
                                }
                                case "getName" -> {
                                    return "Tester";
                                }
                                case "getInventory" -> {
                                    return inventory;
                                }
                                case "sendMessage" -> {
                                    if (args != null && args.length > 0 && args[0] != null) {
                                        messages.add(String.valueOf(args[0]));
                                    }
                                    return null;
                                }
                                default -> {
                                    return defaultValue(method.getReturnType());
                                }
                            }
                        });
    }

    private static HuntResidueService service(
            Path dir, HuntResidueStore store, HuntResidueMailbox mailbox, Player player) {
        return new HuntResidueService(
                LOGGER, store, mailbox, dir, id -> player, residue -> Optional.of(new FakeStack()));
    }

    private static String residueId(String bossId) {
        return BossResidueCatalog.byBossId(bossId).orElseThrow().residueId();
    }

    @Test
    void grantViaMailboxDeliveredMarksAwardAndNotifiesMail(@TempDir Path dir) {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        FakeGateway gateway = new FakeGateway(HuntResidueMailbox.DeliveryOutcome.DELIVERED);
        UUID playerId = UUID.randomUUID();
        List<String> messages = new ArrayList<>();
        HuntResidueService service =
                service(dir, store, new HuntResidueMailbox(LOGGER, gateway), fakePlayer(playerId, messages, null));

        service.grantOnDefeat(ENC, "nikillum", List.of(playerId), Optional.empty(), Optional.empty());

        String expectedMailKey =
                "hunt-residue-mail:" + ENC + ":" + playerId + ":" + residueId("nikillum") + ":base";
        assertEquals(List.of(expectedMailKey), gateway.keys);
        HuntResidueStore reloaded = new HuntResidueStore(file, LOGGER);
        assertTrue(reloaded.pendingEncoded(playerId).isEmpty());
        assertTrue(
                reloaded.hasAwarded(
                        playerId,
                        HuntResidueMailbox.awardKey(ENC, playerId, residueId("nikillum"), "base")));
        assertEquals(
                1,
                reloaded.grantedToday(playerId, "nikillum", HuntResidueDayKey.currentDayKey()));
        assertTrue(messages.stream().anyMatch(m -> m.contains("/fugu claim")), messages.toString());
    }

    @Test
    void grantViaMailboxUnavailablePersistsPendingTokenFirst(@TempDir Path dir) {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        FakeGateway gateway = new FakeGateway(HuntResidueMailbox.DeliveryOutcome.CORE_UNAVAILABLE);
        UUID playerId = UUID.randomUUID();
        List<String> messages = new ArrayList<>();
        HuntResidueService service =
                service(dir, store, new HuntResidueMailbox(LOGGER, gateway), fakePlayer(playerId, messages, null));

        service.grantOnDefeat(ENC, "nikillum", List.of(playerId), Optional.empty(), Optional.empty());

        HuntResidueStore reloaded = new HuntResidueStore(file, LOGGER);
        List<String> pending = reloaded.pendingEncoded(playerId);
        assertEquals(1, pending.size());
        String mailKey =
                HuntResidueMailbox.mailKey(ENC, playerId, residueId("nikillum"), "base");
        assertTrue(pending.get(0).startsWith(residueId("nikillum") + "|" + mailKey + "|"), pending.toString());
        assertTrue(
                reloaded.hasAwarded(
                        playerId,
                        HuntResidueMailbox.awardKey(ENC, playerId, residueId("nikillum"), "base")));
        assertEquals(
                1,
                reloaded.grantedToday(playerId, "nikillum", HuntResidueDayKey.currentDayKey()));
        assertTrue(messages.stream().anyMatch(m -> m.contains("保留")), messages.toString());
        assertFalse(messages.stream().anyMatch(m -> m.contains("/fugu claim")));
    }

    @Test
    void grantMailboxOutcomeUnknownIsPendingNotSuccess(@TempDir Path dir) {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        FakeGateway gateway = new FakeGateway(HuntResidueMailbox.DeliveryOutcome.OUTCOME_UNKNOWN);
        UUID playerId = UUID.randomUUID();
        List<String> messages = new ArrayList<>();
        HuntResidueService service =
                service(dir, store, new HuntResidueMailbox(LOGGER, gateway), fakePlayer(playerId, messages, null));

        service.grantOnDefeat(ENC, "chogath", List.of(playerId), Optional.empty(), Optional.empty());

        HuntResidueStore reloaded = new HuntResidueStore(file, LOGGER);
        assertEquals(1, reloaded.pendingEncoded(playerId).size());
        assertFalse(messages.stream().anyMatch(m -> m.contains("/fugu claim")));
    }

    // P2-1: 保留の永続化自体が失敗したら確定せず、日次枠も消費せず、成功通知もしない
    @Test
    void grantPendingSaveFailureDoesNotMarkAwardOrGrantFrame(@TempDir Path dir) throws Exception {
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "not a directory");
        Path file = blocker.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        FakeGateway gateway = new FakeGateway(HuntResidueMailbox.DeliveryOutcome.CORE_UNAVAILABLE);
        UUID playerId = UUID.randomUUID();
        List<String> messages = new ArrayList<>();
        HuntResidueService service =
                service(dir, store, new HuntResidueMailbox(LOGGER, gateway), fakePlayer(playerId, messages, null));

        service.grantOnDefeat(ENC, "nikillum", List.of(playerId), Optional.empty(), Optional.empty());

        assertEquals(1, gateway.keys.size());
        assertFalse(
                store.hasAwarded(
                        playerId,
                        HuntResidueMailbox.awardKey(ENC, playerId, residueId("nikillum"), "base")));
        assertEquals(
                0,
                store.grantedToday(playerId, "nikillum", HuntResidueDayKey.currentDayKey()));
        assertTrue(store.pendingEncoded(playerId).isEmpty(), "保存失敗時は保留もメモリへ残さないこと");
        assertTrue(messages.isEmpty(), messages.toString());
    }

    // B-251 P1: 保留保存失敗時は保留・確定・日次枠をすべて巻き戻し、回復後の同一 encounter は
    // 1回だけ成功し、同一日の追加試行で日次上限（3）を超えないこと。
    @Test
    void pendingSaveFailureRollsBackThenSameEncounterSucceedsOnceWithinDailyCap(@TempDir Path dir)
            throws Exception {
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "not a directory");
        Path file = blocker.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        FakeGateway gateway = new FakeGateway(HuntResidueMailbox.DeliveryOutcome.CORE_UNAVAILABLE);
        UUID playerId = UUID.randomUUID();
        List<String> messages = new ArrayList<>();
        Player player = fakePlayer(playerId, messages, null);
        HuntResidueService service =
                service(dir, store, new HuntResidueMailbox(LOGGER, gateway), player);
        String today = HuntResidueDayKey.currentDayKey();
        String awardBase = HuntResidueMailbox.awardKey(ENC, playerId, residueId("nikillum"), "base");

        // 保存先が書けない状態で付与を試みる（MVP でも base+mvp 2件とも失敗する）。
        service.grantOnDefeat(
                ENC, "nikillum", List.of(playerId), Optional.of(playerId), Optional.empty());
        assertTrue(store.pendingEncoded(playerId).isEmpty(), "失敗後はメモリに保留が残らないこと");
        assertFalse(store.hasAwarded(playerId, awardBase));
        assertEquals(0, store.grantedToday(playerId, "nikillum", today));

        // 保存先を回復し、失敗状態を flush しても何も残らないこと（後続保存でのリーク防止）。
        Files.delete(blocker);
        Files.createDirectories(blocker);
        assertTrue(store.flush());
        HuntResidueStore afterFailure = new HuntResidueStore(file, LOGGER);
        assertTrue(afterFailure.pendingEncoded(playerId).isEmpty());
        assertFalse(afterFailure.hasAwarded(playerId, awardBase));
        assertEquals(0, afterFailure.grantedToday(playerId, "nikillum", today));

        // 回復後は同一 encounterId で1回だけ成功する（MVP のため base+mvp = 2件）。
        messages.clear();
        service.grantOnDefeat(
                ENC, "nikillum", List.of(playerId), Optional.of(playerId), Optional.empty());
        assertEquals(2, store.pendingEncoded(playerId).size());
        assertEquals(2, store.grantedToday(playerId, "nikillum", today));
        assertTrue(store.hasAwarded(playerId, awardBase));

        // 同一 encounterId の再試行では増えない（冪等）。
        service.grantOnDefeat(
                ENC, "nikillum", List.of(playerId), Optional.of(playerId), Optional.empty());
        assertEquals(2, store.pendingEncoded(playerId).size());
        assertEquals(2, store.grantedToday(playerId, "nikillum", today));

        // 別 encounter の MVP 付与で上限3に達し、それ以上は増えない（上限超過なし）。
        service.grantOnDefeat(
                "fedcba9876543210fedcba98",
                "nikillum",
                List.of(playerId),
                Optional.of(playerId),
                Optional.empty());
        assertEquals(3, store.grantedToday(playerId, "nikillum", today));
        assertEquals(3, store.pendingEncoded(playerId).size());
        service.grantOnDefeat(
                "00112233445566778899aabb",
                "nikillum",
                List.of(playerId),
                Optional.of(playerId),
                Optional.empty());
        assertEquals(3, store.grantedToday(playerId, "nikillum", today), "日次上限3を超えないこと");
        assertEquals(3, store.pendingEncoded(playerId).size());

        // ディスク再読込でも確定・枠・保留が一致する（保存失敗分の残留なし）。
        HuntResidueStore reloaded = new HuntResidueStore(file, LOGGER);
        assertEquals(3, reloaded.pendingEncoded(playerId).size());
        assertEquals(3, reloaded.grantedToday(playerId, "nikillum", today));
        assertTrue(reloaded.hasAwarded(playerId, awardBase));
    }

    @Test
    void deliverPendingViaMailboxRemovesTokenAfterSyncSave(@TempDir Path dir) {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        UUID playerId = UUID.randomUUID();
        String mailKey = HuntResidueMailbox.mailKey(ENC, playerId, residueId("nikillum"), "base");
        String token = HuntResidueService.PendingToken.encode(residueId("nikillum"), mailKey, "Zm9v");
        store.addPending(playerId, token);
        assertTrue(store.save());

        FakeGateway gateway = new FakeGateway(HuntResidueMailbox.DeliveryOutcome.DELIVERED);
        List<String> messages = new ArrayList<>();
        HuntResidueService service =
                service(dir, store, new HuntResidueMailbox(LOGGER, gateway), fakePlayer(playerId, messages, null));

        int delivered = service.deliverPending(fakePlayer(playerId, messages, null));
        assertEquals(1, delivered);
        assertEquals(List.of(mailKey), gateway.keys);
        assertEquals(List.of("Zm9v"), gateway.payloads);
        assertTrue(new HuntResidueStore(file, LOGGER).pendingEncoded(playerId).isEmpty());
        assertTrue(messages.stream().anyMatch(m -> m.contains("配布")), messages.toString());
    }

    // B-251 P2: メール利用不可時は直接配布せず、同一メールキーのまま保留を維持すること。
    // メールボックス復旧後の再ログイン配送で1回だけ届くこと。
    @Test
    void deliverPendingCoreUnavailableKeepsPendingThenMailboxDeliversOnRetry(@TempDir Path dir) {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        UUID playerId = UUID.randomUUID();
        String mailKey = HuntResidueMailbox.mailKey(ENC, playerId, residueId("nikillum"), "base");
        String token = HuntResidueService.PendingToken.encode(residueId("nikillum"), mailKey, "");
        store.addPending(playerId, token);
        assertTrue(store.save());

        AtomicBoolean addItemCalled = new AtomicBoolean(false);
        PlayerInventory inventory =
                (PlayerInventory)
                        Proxy.newProxyInstance(
                                HuntResidueWalMailboxTest.class.getClassLoader(),
                                new Class<?>[] {PlayerInventory.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("addItem")) {
                                        addItemCalled.set(true);
                                        return new java.util.HashMap<>();
                                    }
                                    return defaultValue(method.getReturnType());
                                });
        FakeGateway gateway = new FakeGateway(HuntResidueMailbox.DeliveryOutcome.CORE_UNAVAILABLE);
        List<String> messages = new ArrayList<>();
        Player player = fakePlayer(playerId, messages, inventory);
        HuntResidueService service =
                service(dir, store, new HuntResidueMailbox(LOGGER, gateway), player);

        int delivered = service.deliverPending(player);
        assertEquals(0, delivered, "CORE_UNAVAILABLE では成功通知・delivered 加算をしない");
        assertFalse(addItemCalled.get(), "直接インベントリ配布は廃止されたこと");
        assertEquals(1, store.pendingEncoded(playerId).size(), "同一メールキーのまま保留維持");
        assertTrue(store.pendingEncoded(playerId).get(0).contains(mailKey));
        HuntResidueStore reloaded = new HuntResidueStore(file, LOGGER);
        assertEquals(1, reloaded.pendingEncoded(playerId).size(), "再起動後も保留が維持されること");
        assertFalse(messages.stream().anyMatch(m -> m.contains("配布しました")), messages.toString());

        // メールボックス復旧後の再配送で1回だけ届く。
        FakeGateway recovered = new FakeGateway(HuntResidueMailbox.DeliveryOutcome.DELIVERED);
        HuntResidueService retryService =
                service(dir, store, new HuntResidueMailbox(LOGGER, recovered), player);
        assertEquals(1, retryService.deliverPending(player));
        assertEquals(List.of(mailKey), recovered.keys);
        assertFalse(addItemCalled.get());
        assertTrue(store.pendingEncoded(playerId).isEmpty());
        assertTrue(new HuntResidueStore(file, LOGGER).pendingEncoded(playerId).isEmpty());
    }

    // P2-4: 復元不能な保留は3回で退避され、無限リトライしない
    @Test
    void undecodablePendingRetiresAfterThreeAttempts(@TempDir Path dir) {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        UUID playerId = UUID.randomUUID();
        store.addPending(playerId, "not-base64!!!");
        assertTrue(store.save());

        FakeGateway gateway = new FakeGateway(HuntResidueMailbox.DeliveryOutcome.DELIVERED);
        List<String> messages = new ArrayList<>();
        Player player = fakePlayer(playerId, messages, null);
        HuntResidueService service =
                service(dir, store, new HuntResidueMailbox(LOGGER, gateway), player);

        assertEquals(0, service.deliverPending(player));
        assertTrue(store.pendingEncoded(playerId).get(0).startsWith("corrupt:1:"));
        assertEquals(0, service.deliverPending(player));
        assertTrue(store.pendingEncoded(playerId).get(0).startsWith("corrupt:2:"));
        assertEquals(0, service.deliverPending(player));
        assertTrue(store.pendingEncoded(playerId).isEmpty());
        assertTrue(messages.stream().anyMatch(m -> m.contains("サポートに連絡")), messages.toString());

        List<Path> retireFiles;
        try (var stream = Files.list(dir)) {
            retireFiles =
                    stream.filter(p -> p.getFileName().toString().contains("corrupt-pending"))
                            .toList();
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
        assertEquals(1, retireFiles.size());
        String body;
        try {
            body = Files.readString(retireFiles.get(0));
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
        assertTrue(body.contains("not-base64!!!"), body);
    }

    @Test
    void legacyMailKeyIsDeterministicPerToken() {
        UUID playerId = UUID.randomUUID();
        String first = HuntResidueService.legacyMailKey(playerId, "legacy-token");
        assertEquals(first, HuntResidueService.legacyMailKey(playerId, "legacy-token"));
        assertFalse(first.equals(HuntResidueService.legacyMailKey(playerId, "other-token")));
        assertTrue(first.startsWith("hunt-residue-mail:legacy:" + playerId + ":"));
    }

    // P2-3: EXPLICIT_REJECTED は5回で専用ファイルへ退避し、サポート連絡を出す
    @Test
    void explicitRejectedRetiresAfterFiveAttempts(@TempDir Path dir) {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        UUID playerId = UUID.randomUUID();
        String mailKey = HuntResidueMailbox.mailKey(ENC, playerId, residueId("nikillum"), "base");
        store.addPending(
                playerId, HuntResidueService.PendingToken.encode(residueId("nikillum"), mailKey, "Zm9v"));
        assertTrue(store.save());

        FakeGateway gateway = new FakeGateway(HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);
        List<String> messages = new ArrayList<>();
        Player player = fakePlayer(playerId, messages, null);
        HuntResidueService service =
                service(dir, store, new HuntResidueMailbox(LOGGER, gateway), player);

        for (int i = 1; i <= 4; i++) {
            assertEquals(0, service.deliverPending(player));
            assertTrue(
                    store.pendingEncoded(playerId).get(0).startsWith("rejected:" + i + ":"),
                    store.pendingEncoded(playerId).toString());
        }
        assertTrue(messages.stream().noneMatch(m -> m.contains("サポートに連絡")));

        assertEquals(0, service.deliverPending(player));
        assertTrue(store.pendingEncoded(playerId).isEmpty());
        assertTrue(messages.stream().anyMatch(m -> m.contains("サポートに連絡")), messages.toString());
        List<Path> rejectedFiles;
        try (var stream = Files.list(dir)) {
            rejectedFiles = stream.filter(p -> p.getFileName().toString().contains(".rejected-")).toList();
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
        assertEquals(1, rejectedFiles.size());
        String body;
        try {
            body = Files.readString(rejectedFiles.get(0));
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
        assertTrue(body.contains(mailKey), body);
    }

    // P2-3: 一時障害（OUTCOME_UNKNOWN）は5回を超えても退避せず再試行可能に残る
    @Test
    void transientUnknownOutcomeIsNotRetired(@TempDir Path dir) {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        UUID playerId = UUID.randomUUID();
        String mailKey = HuntResidueMailbox.mailKey(ENC, playerId, residueId("nikillum"), "base");
        store.addPending(
                playerId, HuntResidueService.PendingToken.encode(residueId("nikillum"), mailKey, "Zm9v"));
        assertTrue(store.save());

        FakeGateway gateway = new FakeGateway(HuntResidueMailbox.DeliveryOutcome.OUTCOME_UNKNOWN);
        List<String> messages = new ArrayList<>();
        Player player = fakePlayer(playerId, messages, null);
        HuntResidueService service =
                service(dir, store, new HuntResidueMailbox(LOGGER, gateway), player);

        for (int i = 0; i < 6; i++) {
            assertEquals(0, service.deliverPending(player));
        }
        assertEquals(1, store.pendingEncoded(playerId).size());
        assertFalse(store.pendingEncoded(playerId).get(0).startsWith("rejected:"));
        assertFalse(messages.stream().anyMatch(m -> m.contains("サポートに連絡")));
        try (var stream = Files.list(dir)) {
            assertTrue(
                    stream.noneMatch(
                            p -> p.getFileName().toString().contains(".rejected-")
                                    || p.getFileName().toString().contains("corrupt-pending")));
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    // B-251 P2: mapErrorCode の明示分類を全列挙で固定する。
    // 一時系は OUTCOME_UNKNOWN（拒否回数を増やさず再試行）、恒久系のみ EXPLICIT_REJECTED。
    // 将来 enum が追加されたらこのテストが失敗し、分類の見直しを強制する（default は安全側）。
    @Test
    void mapErrorCodeClassifiesTransientPermanentAndUnknown() {
        Map<FuguErrorCode, HuntResidueMailbox.DeliveryOutcome> expected =
                new java.util.EnumMap<>(FuguErrorCode.class);
        expected.put(FuguErrorCode.OK, HuntResidueMailbox.DeliveryOutcome.DELIVERED);
        // 結果不明 / 一時系: 同一キーで再試行し、拒否回数を数えない
        expected.put(FuguErrorCode.COMMIT_UNKNOWN, HuntResidueMailbox.DeliveryOutcome.OUTCOME_UNKNOWN);
        expected.put(FuguErrorCode.QUEUE_FULL, HuntResidueMailbox.DeliveryOutcome.OUTCOME_UNKNOWN);
        expected.put(FuguErrorCode.CORE_BACKPRESSURE, HuntResidueMailbox.DeliveryOutcome.OUTCOME_UNKNOWN);
        expected.put(FuguErrorCode.STALE_CONTROL_EPOCH, HuntResidueMailbox.DeliveryOutcome.OUTCOME_UNKNOWN);
        expected.put(FuguErrorCode.MAINTENANCE_REQUIRED, HuntResidueMailbox.DeliveryOutcome.OUTCOME_UNKNOWN);
        expected.put(FuguErrorCode.INTERNAL, HuntResidueMailbox.DeliveryOutcome.OUTCOME_UNKNOWN);
        expected.put(FuguErrorCode.ADMISSION_REJECTED, HuntResidueMailbox.DeliveryOutcome.OUTCOME_UNKNOWN);
        // 恒久系: 拒否回数を数え、5回で退避する
        expected.put(FuguErrorCode.INVALID_ARGUMENT, HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);
        expected.put(FuguErrorCode.VALIDATION_FAILED, HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);
        expected.put(FuguErrorCode.UNAUTHENTICATED, HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);
        expected.put(FuguErrorCode.PERMISSION_DENIED, HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);
        expected.put(FuguErrorCode.NOT_FOUND, HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);
        expected.put(FuguErrorCode.ALREADY_EXISTS, HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);
        expected.put(FuguErrorCode.IDEMPOTENCY_CONFLICT, HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);
        expected.put(FuguErrorCode.INVARIANT_VIOLATION, HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);
        expected.put(FuguErrorCode.SCHEMA_REJECTED, HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);
        expected.put(FuguErrorCode.UNKNOWN_SCHEMA, HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);
        expected.put(FuguErrorCode.POLICY_MISSING, HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);
        expected.put(FuguErrorCode.PREFLIGHT_FAILED, HuntResidueMailbox.DeliveryOutcome.EXPLICIT_REJECTED);

        assertEquals(
                HuntResidueMailbox.DeliveryOutcome.OUTCOME_UNKNOWN,
                HuntResidueMailbox.mapErrorCode(null));
        for (FuguErrorCode code : FuguErrorCode.values()) {
            HuntResidueMailbox.DeliveryOutcome want = expected.get(code);
            assertTrue(want != null, "分類表に未登録の FuguErrorCode: " + code);
            assertEquals(want, HuntResidueMailbox.mapErrorCode(code), code.name());
        }
    }

    // B-251 P2: 一時系エラーコード（QUEUE_FULL 等）は5回を超えても拒否回数が増えず退避されず、
    // 同一メールキーで再試行でき、復旧後の配送で1回だけ届くこと。
    @Test
    void transientErrorCodesAreNeverRetiredAndRetrySameKey(@TempDir Path dir) {
        Path file = dir.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        UUID playerId = UUID.randomUUID();
        String mailKey = HuntResidueMailbox.mailKey(ENC, playerId, residueId("nikillum"), "base");
        store.addPending(
                playerId, HuntResidueService.PendingToken.encode(residueId("nikillum"), mailKey, "Zm9v"));
        assertTrue(store.save());

        FuguErrorCode[] transientCodes = {
            FuguErrorCode.QUEUE_FULL,
            FuguErrorCode.CORE_BACKPRESSURE,
            FuguErrorCode.STALE_CONTROL_EPOCH,
            FuguErrorCode.MAINTENANCE_REQUIRED,
            FuguErrorCode.INTERNAL,
            FuguErrorCode.ADMISSION_REJECTED,
            FuguErrorCode.COMMIT_UNKNOWN,
        };
        AtomicInteger idx = new AtomicInteger();
        List<String> keys = new ArrayList<>();
        HuntResidueMailbox.MailGateway transientGateway =
                (pid, key, b64, count) -> {
                    keys.add(key);
                    return HuntResidueMailbox.mapErrorCode(
                            transientCodes[idx.getAndIncrement() % transientCodes.length]);
                };
        List<String> messages = new ArrayList<>();
        Player player = fakePlayer(playerId, messages, null);
        HuntResidueService service =
                service(dir, store, new HuntResidueMailbox(LOGGER, transientGateway), player);

        // 退避ライン（5回）を超えても拒否回数は増えず、同一キーのまま保留が残る。
        for (int i = 0; i < 7; i++) {
            assertEquals(0, service.deliverPending(player));
            assertEquals(1, store.pendingEncoded(playerId).size());
            assertEquals(
                    0,
                    HuntResidueService.rejectedAttempts(store.pendingEncoded(playerId).get(0)),
                    "一時エラーで拒否回数が増えないこと");
            assertFalse(store.pendingEncoded(playerId).get(0).startsWith("rejected:"));
            assertTrue(store.pendingEncoded(playerId).get(0).contains(mailKey));
        }
        assertEquals(7, keys.size());
        assertTrue(keys.stream().allMatch(mailKey::equals), keys.toString());
        assertFalse(messages.stream().anyMatch(m -> m.contains("サポートに連絡")));
        try (var stream = Files.list(dir)) {
            assertTrue(
                    stream.noneMatch(
                            p -> p.getFileName().toString().contains(".rejected-")
                                    || p.getFileName().toString().contains("corrupt-pending")));
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }

        // 復旧後は同一キーで1回だけ届く。
        FakeGateway recovered = new FakeGateway(HuntResidueMailbox.DeliveryOutcome.DELIVERED);
        HuntResidueService retryService =
                service(dir, store, new HuntResidueMailbox(LOGGER, recovered), player);
        assertEquals(1, retryService.deliverPending(player));
        assertEquals(List.of(mailKey), recovered.keys);
        assertTrue(store.pendingEncoded(playerId).isEmpty());
    }

    // P2-4: 第2保存の失敗時はダーティが保持され、復旧後のflushで確定マーク/枠が永続化される
    @Test
    void failedSecondSaveKeepsDirtyAndFlushRetries(@TempDir Path dir) throws Exception {
        Path sub = dir.resolve("sub");
        Files.createDirectories(sub);
        Path file = sub.resolve("hunt-residue.yml");
        HuntResidueStore store = new HuntResidueStore(file, LOGGER);
        UUID playerId = UUID.randomUUID();
        store.addPending(playerId, "durable-token");
        assertTrue(store.save());
        assertFalse(store.isDirty());

        // 保存先を書けない状態にして第2保存を失敗させる。
        Files.delete(file);
        Files.delete(sub);
        Files.writeString(sub, "blocker");
        store.markAwarded(playerId, "enc-award", "2026-12-15");
        store.addGranted(playerId, "nikillum", "2026-12-15", 1);
        assertFalse(store.save());
        assertTrue(store.isDirty(), "保存失敗時はダーティが保持されること");

        // 復旧後にflushすれば確定マークと枠が永続化される。
        Files.delete(sub);
        Files.createDirectories(sub);
        assertTrue(store.flush());
        assertFalse(store.isDirty());
        HuntResidueStore reloaded = new HuntResidueStore(file, LOGGER);
        assertTrue(reloaded.hasAwarded(playerId, "enc-award"));
        assertEquals(1, reloaded.grantedToday(playerId, "nikillum", "2026-12-15"));
        assertEquals(List.of("durable-token"), reloaded.pendingEncoded(playerId));
    }

    @Test
    void plannerPlanSplitsBaseAndMvpWithinCap() {
        BossResidueCatalog.Residue ashvald = BossResidueCatalog.byBossId("ashvald").orElseThrow();
        assertEquals(
                new HuntResidueGrantPlanner.Plan(1, 0),
                HuntResidueGrantPlanner.plan(ashvald, 1, true, 0));
        BossResidueCatalog.Residue nikillum = BossResidueCatalog.byBossId("nikillum").orElseThrow();
        assertEquals(
                new HuntResidueGrantPlanner.Plan(0, 1),
                HuntResidueGrantPlanner.plan(nikillum, 1, true, 99));
        assertEquals(
                new HuntResidueGrantPlanner.Plan(1, 1),
                HuntResidueGrantPlanner.plan(nikillum, 0, true, 99));
        assertEquals(
                new HuntResidueGrantPlanner.Plan(0, 0),
                HuntResidueGrantPlanner.plan(nikillum, 3, true, 0));
    }

    // P2-6: 飽和加算で負値化しない
    @Test
    void addGrantedSaturatesAtIntegerMax(@TempDir Path dir) {
        HuntResidueStore store = new HuntResidueStore(dir.resolve("hunt-residue.yml"), LOGGER);
        UUID playerId = UUID.randomUUID();
        store.addGranted(playerId, "nikillum", "2026-12-15", Integer.MAX_VALUE);
        store.addGranted(playerId, "nikillum", "2026-12-15", 1);
        assertEquals(Integer.MAX_VALUE, store.grantedToday(playerId, "nikillum", "2026-12-15"));
    }

    // P2-5: encounter ID は24hex以上
    @Test
    void encounterIdIsTwentyFourHexChars() {
        String id = HuntService.newEncounterId();
        assertEquals(24, id.length());
        assertTrue(id.matches("[0-9a-f]{24}"), id);
        assertFalse(id.equals(HuntService.newEncounterId()));
    }
}

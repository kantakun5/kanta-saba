package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ForgetPolicyTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @Test
    void ownerCanForgetOwnAsset() {
        assertEquals(
                ForgetPolicy.Decision.ALLOW,
                ForgetPolicy.decide(false, owner, owner));
    }

    @Test
    void otherPlayerCannotForget() {
        assertEquals(
                ForgetPolicy.Decision.NOT_OWNER,
                ForgetPolicy.decide(false, owner, other));
    }

    @Test
    void unknownAssetIsRejectedForNonAdmin() {
        assertEquals(ForgetPolicy.Decision.UNKNOWN, ForgetPolicy.decide(false, null, owner));
    }

    @Test
    void adminCanForgetAnyOrUnknownAsset() {
        assertEquals(ForgetPolicy.Decision.ALLOW, ForgetPolicy.decide(true, owner, other));
        assertEquals(ForgetPolicy.Decision.ALLOW, ForgetPolicy.decide(true, null, other));
    }
}

package net.naive.zoomode.control;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * Generates the per-run bearer token for the single local AI client.
 */
public final class ControlTokens {
    private static final SecureRandom RANDOM = new SecureRandom();

    private ControlTokens() {
    }

    /**
     * @return 256 bits of randomness encoded as unpadded base64url (43 characters)
     */
    public static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}

package com.xhhao.clawbotnotify.cs;

import com.xhhao.clawbotnotify.support.StableIds;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Opaque browser token that identifies an anonymous customer-service visitor.
 *
 * <p>The token is 32 random bytes rendered as unpadded URL-safe base64, so it survives cookies without escaping and
 * carries 256 bits of entropy. Only its hash is ever persisted: the plaintext never reaches storage, logs or URLs.
 * Signing is unnecessary because the value is looked up by hash, and revoking is just rotating the token.
 */
public final class CsVisitorToken {
    /** Cookie carrying the token; path-scoped to the site root and never readable by scripts. */
    public static final String COOKIE_NAME = "clawbot_cs";

    /** 32 bytes rendered as unpadded base64url. */
    public static final int LENGTH = 43;

    /** Distinguishes anonymous hashes from account keys in the same unique index. */
    static final String ANONYMOUS_PREFIX = "anon:";

    static final String USER_PREFIX = "user:";

    private static final Pattern SHAPE = Pattern.compile("[A-Za-z0-9_-]{" + LENGTH + "}");
    private static final int MAX_USERNAME = 253;
    private static final SecureRandom RANDOM = new SecureRandom();

    private CsVisitorToken() {}

    /** Issues a fresh token. Called once per session, so a returning visitor gets a new identity. */
    public static String issue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static boolean wellFormed(String token) {
        return token != null && SHAPE.matcher(token).matches();
    }

    /**
     * Key for an anonymous token, or empty when the cookie is absent, truncated or tampered with. Callers treat empty
     * as "no session" and never as an error.
     */
    public static Optional<String> anonymousKeyOf(String token) {
        return wellFormed(token) ? Optional.of(ANONYMOUS_PREFIX + StableIds.hash(token)) : Optional.empty();
    }

    /** Key for a signed-in visitor; the account name is authoritative and needs no hash. */
    public static Optional<String> userKeyOf(String username) {
        if (username == null) return Optional.empty();
        String name = username.strip();
        if (name.isEmpty() || name.length() > MAX_USERNAME || name.codePoints().anyMatch(Character::isISOControl))
            return Optional.empty();
        return Optional.of(USER_PREFIX + name);
    }
}

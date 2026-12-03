package cn.mcsqbot;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;

/** One active, short-lived group enrollment code for this server's bot. */
final class GroupLink {
    enum Result { IGNORED, EXPIRED, LINKED, ALREADY_LINKED, SAVE_FAILED }
    private static final long LIFETIME_MS = 300_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Store store;
    private Pending pending;

    private record Pending(String provider, String code, long expiresAt) { }

    GroupLink(Store store) { this.store = store; }

    synchronized String issue(String provider) {
        byte[] random = new byte[18];
        RANDOM.nextBytes(random);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        pending = new Pending(provider, code, System.currentTimeMillis() + LIFETIME_MS);
        return code;
    }

    synchronized void cancel() { pending = null; }

    synchronized Result claim(String provider, String group, String qqNumber, String code) {
        if (pending == null || !pending.provider().equals(provider) || group == null || group.isBlank()
                || qqNumber == null || !qqNumber.matches("[0-9]{5,20}")
                || code == null || !pending.code().equals(code)) return Result.IGNORED;
        if (System.currentTimeMillis() >= pending.expiresAt()) {
            pending = null;
            return Result.EXPIRED;
        }
        try {
            boolean added = store.addGroup(provider, group, qqNumber);
            pending = null;
            return added ? Result.LINKED : Result.ALREADY_LINKED;
        } catch (IOException | RuntimeException e) {
            McsqBotMod.LOGGER.warn("Could not save QQ group enrollment", e);
            return Result.SAVE_FAILED;
        }
    }
}

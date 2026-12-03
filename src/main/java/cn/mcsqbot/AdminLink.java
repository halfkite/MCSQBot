package cn.mcsqbot;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;

/** One-time code for adding a QQ member to commands.adminIds. */
final class AdminLink {
    enum Result { IGNORED, EXPIRED, LINKED, ALREADY_LINKED, SAVE_FAILED }
    private static final long LIFETIME_MS = 300_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Store store;
    private Pending pending;

    private record Pending(String provider, String code, long expiresAt) { }

    AdminLink(Store store) { this.store = store; }

    synchronized String issue(String provider) {
        byte[] random = new byte[18];
        RANDOM.nextBytes(random);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        pending = new Pending(provider, code, System.currentTimeMillis() + LIFETIME_MS);
        return code;
    }

    synchronized void cancel() { pending = null; }

    synchronized Result claim(String provider, String group, String sender, String qqNumber, String code) {
        if (pending == null || !pending.provider().equals(provider) || code == null || !pending.code().equals(code))
            return Result.IGNORED;
        if (qqNumber == null || !qqNumber.matches("[0-9]{5,20}")) return Result.IGNORED;
        if (System.currentTimeMillis() >= pending.expiresAt()) {
            pending = null;
            return Result.EXPIRED;
        }
        try {
            boolean added = store.addAdminId(provider, group, sender, qqNumber);
            pending = null;
            return added ? Result.LINKED : Result.ALREADY_LINKED;
        } catch (IOException | RuntimeException e) {
            McsqBotMod.LOGGER.warn("Could not save QQ administrator enrollment", e);
            return Result.SAVE_FAILED;
        }
    }
}

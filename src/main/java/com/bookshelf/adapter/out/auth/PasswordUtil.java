package com.bookshelf.adapter.out.auth;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

public class PasswordUtil {

    private static final int ITERATIONS = 310_000;
    private static final int KEY_LENGTH = 256;
    private static final int SALT_LENGTH = 16;

    public static String generateSalt() {
        byte[] salt = new byte[SALT_LENGTH];
        new SecureRandom().nextBytes(salt);
        return Base64.getEncoder().encodeToString(salt);
    }

    public static String hashPassword(String password, String salt) {
        try {
            byte[] saltBytes = Base64.getDecoder().decode(salt);
            KeySpec spec = new PBEKeySpec(password.toCharArray(), saltBytes, ITERATIONS, KEY_LENGTH);
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] hash = factory.generateSecret(spec).getEncoded();
            return Base64.getEncoder().encodeToString(hash);
        } catch (Exception e) {
            throw new RuntimeException("Failed to hash password", e);
        }
    }

    /** Used when there is no real salt, so a failed check costs the same as a real one. */
    private static final String DUMMY_SALT = generateSalt();

    /**
     * Constant-cost check. If {@code salt} or {@code expectedHash} is null (unknown user, or a
     * Google-only account with no password), a full hash is still computed against a dummy salt
     * and {@code false} is returned, so response time doesn't reveal which usernames exist.
     */
    public static boolean verifyPassword(String password, String salt, String expectedHash) {
        if (salt == null || expectedHash == null) {
            hashPassword(password, DUMMY_SALT);
            return false;
        }
        String actualHash = hashPassword(password, salt);
        return MessageDigest.isEqual(
            actualHash.getBytes(StandardCharsets.UTF_8),
            expectedHash.getBytes(StandardCharsets.UTF_8));
    }
}

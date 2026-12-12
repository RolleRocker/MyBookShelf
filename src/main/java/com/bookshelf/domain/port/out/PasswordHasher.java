package com.bookshelf.domain.port.out;

/** Salted, deliberately slow password hashing (PBKDF2 in production). */
public interface PasswordHasher {

    String newSalt();

    String hash(String password, String salt);

    /**
     * Constant-cost check. When {@code salt} or {@code expectedHash} is null (unknown user,
     * or an account without a password) it still hashes once and returns false, so timing
     * doesn't reveal which usernames exist.
     */
    boolean matches(String password, String salt, String expectedHash);
}

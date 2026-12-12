package com.bookshelf.adapter.out.auth;

import com.bookshelf.domain.port.out.PasswordHasher;

/** {@link PasswordHasher} backed by {@link PasswordUtil} (PBKDF2-HMAC-SHA256). */
public class Pbkdf2PasswordHasher implements PasswordHasher {

    @Override
    public String newSalt() {
        return PasswordUtil.generateSalt();
    }

    @Override
    public String hash(String password, String salt) {
        return PasswordUtil.hashPassword(password, salt);
    }

    @Override
    public boolean matches(String password, String salt, String expectedHash) {
        return PasswordUtil.verifyPassword(password, salt, expectedHash);
    }
}

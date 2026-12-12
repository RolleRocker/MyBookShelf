package com.bookshelf.domain.port.out;

import com.bookshelf.domain.model.GoogleIdentity;

/** Verifies a "Sign in with Google" ID token. */
public interface GoogleIdentityVerifier {

    /** @return the signed-in identity, or null if the token is invalid, expired or not for us */
    GoogleIdentity verify(String idToken);
}

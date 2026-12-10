package com.bookshelf;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.out.auth.JwtUtil;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/** Issuer and audience are mandatory: a correctly signed token without them is rejected. */
public class JwtClaimsTest {

    private static final String SECRET = "test-secret";
    private final JwtUtil jwt = new JwtUtil(SECRET);
    private final UUID userId = UUID.randomUUID();

    /** Signs an arbitrary payload with the real secret, as an attacker with an old token format would have. */
    private static String sign(JsonObject payload) throws Exception {
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String input = enc.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8))
            + "." + enc.encodeToString(payload.toString().getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return input + "." + enc.encodeToString(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)));
    }

    private JsonObject payload(String iss, String aud) {
        JsonObject p = new JsonObject();
        p.addProperty("sub", userId.toString());
        p.addProperty("username", "u");
        if (iss != null) p.addProperty("iss", iss);
        if (aud != null) p.addProperty("aud", aud);
        p.addProperty("exp", System.currentTimeMillis() / 1000 + 3600);
        return p;
    }

    @Test
    void handBuiltTokenWithBothClaimsIsAccepted() throws Exception {
        assertEquals(userId, jwt.validateToken(sign(payload("mybookshelf", "mybookshelf"))), "sanity check of the helper");
    }

    @Test
    void missingIssuerIsRejected() throws Exception {
        assertNull(jwt.validateToken(sign(payload(null, "mybookshelf"))));
    }

    @Test
    void missingAudienceIsRejected() throws Exception {
        assertNull(jwt.validateToken(sign(payload("mybookshelf", null))));
    }

    @Test
    void legacyTokenWithNeitherClaimIsRejected() throws Exception {
        assertNull(jwt.validateToken(sign(payload(null, null))));
    }

    @Test
    void wrongIssuerOrAudienceIsRejected() throws Exception {
        assertNull(jwt.validateToken(sign(payload("someone-else", "mybookshelf"))));
        assertNull(jwt.validateToken(sign(payload("mybookshelf", "someone-else"))));
    }

    @Test
    void issuedTokensCarryBothClaims() {
        assertEquals(userId, jwt.validateToken(jwt.createToken(userId, "u")));
    }
}

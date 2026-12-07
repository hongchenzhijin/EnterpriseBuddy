package com.enterprisebuddy.server;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Space;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Only a token Google signed for this project, and only our own cookie, may open an account. */
class LoginTest {
    private static String part(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String token(KeyPair key, String alg, Object... changes) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        D body = D.of("aud", "shop", "iss", "https://securetoken.google.com/shop", "sub", "abc", "iat", now, "exp", now + 3600, "email", "a@example.com", "email_verified", true,
                "firebase", D.of("sign_in_provider", "google.com")).set(changes);
        String text = part(Json.dumps(D.of("alg", alg, "kid", "k1")).getBytes(StandardCharsets.UTF_8)) + "." + part(Json.dumps(body).getBytes(StandardCharsets.UTF_8));
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(key.getPrivate());
        s.update(text.getBytes(StandardCharsets.UTF_8));
        return text + "." + part(s.sign());
    }

    @Test
    void acceptsOnlyValidGoogleTokens() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair google = g.generateKeyPair(), thief = g.generateKeyPair();
        Login.Keys keys = id -> id.equals("k1") ? google.getPublic() : null;
        assertEquals("a@example.com", Login.verify(token(google, "RS256"), "shop", keys).s("email"));
        for (String bad : List.of("", "a.b.c", token(thief, "RS256"), token(google, "none"), token(google, "RS256", "aud", "other"), token(google, "RS256", "iss", "https://evil.example"), token(google, "RS256", "exp", 1000),
                token(google, "RS256", "sub", ""), token(google, "RS256", "email_verified", false), token(google, "RS256", "firebase", D.of("sign_in_provider", "password")))) {
            assertThrows(IllegalArgumentException.class, () -> Login.verify(bad, "shop", keys));
        }
        assertThrows(IllegalArgumentException.class, () -> Login.verify(token(google, "RS256"), "", keys), "not set up");
    }

    @Test
    void cookiesCannotBeForged() {
        String c = Login.session(new Space("u1", Path.of("."), false));
        assertEquals("u1", Login.who(List.of("x=1; __session=" + c)));
        assertNull(Login.who(List.of("__session=" + c.replace("u1", "u2"))));
        assertNull(Login.who(List.of("__session=", "__session=u1.9999999999.", "other=" + c)));
    }
}

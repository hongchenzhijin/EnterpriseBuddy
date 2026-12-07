package com.enterprisebuddy.server;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Env;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Space;
import com.enterprisebuddy.util.Web;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Sign-in. The login page signs in with Google through Firebase Authentication and sends the resulting ID token; this checks
 * Google's signature and starts a session. The session is a signed cookie naming the user's space.
 */
final class Login {
    private Login() {}

    /** Firebase Hosting passes on only the cookie with this name. */
    static final String COOKIE = "__session";
    private static final String KEYS = "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";
    private static final long ACCOUNT_S = 14 * 86400, GUEST_S = 86400;
    private static byte[] secret = new byte[32];

    static {
        new SecureRandom().nextBytes(secret);
    }

    /** Keeps the signing key in this folder, so people stay signed in across restarts. */
    static void keepKey(Path dir) throws IOException {
        Path p = dir.resolve("session.key");
        if (Files.exists(p) && Files.size(p) == 32) secret = Files.readAllBytes(p);
        else {
            Files.createDirectories(dir);
            Files.write(p, secret);
        }
    }

    /** What the login page needs for the Google button (public values); empty when Google sign-in is not set up. */
    static D config() {
        String project = Env.get("FIREBASE_PROJECT"), key = Env.get("FIREBASE_API_KEY");
        return project.isEmpty() || key.isEmpty() ? new D() : D.of("projectId", project, "apiKey", key, "authDomain", project + ".firebaseapp.com");
    }

    // ------------------------------------------------------------ session cookie
    private static String sign(String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return Py.toHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String session(Space s) {
        String text = s.id + "." + (System.currentTimeMillis() / 1000 + (s.demo ? GUEST_S : ACCOUNT_S));
        return text + "." + sign(text);
    }

    /** The Set-Cookie value; null signs out. A guest's cookie ends with the browser session. */
    static String cookie(Space s, boolean https) {
        return COOKIE + "=" + (s == null ? "" : session(s)) + "; Path=/; HttpOnly; SameSite=Lax" + (s == null ? "; Max-Age=0" : s.demo ? "" : "; Max-Age=" + ACCOUNT_S) + (https ? "; Secure" : "");
    }

    /** The space id in a valid session, or null. */
    static String who(List<String> cookieHeaders) {
        for (String line : cookieHeaders) {
            for (String c : line.split(";")) {
                if (!c.trim().startsWith(COOKIE + "=")) continue;
                String[] p = c.trim().substring(COOKIE.length() + 1).split("\\.");
                if (p.length == 3 && MessageDigest.isEqual(sign(p[0] + "." + p[1]).getBytes(StandardCharsets.UTF_8), p[2].getBytes(StandardCharsets.UTF_8))
                        && Long.parseLong(p[1]) > System.currentTimeMillis() / 1000) return p[0];
            }
        }
        return null;
    }

    // ------------------------------------------------------------ Google
    interface Keys {
        PublicKey get(String id) throws IOException, GeneralSecurityException;
    }

    private static Map<String, PublicKey> known = Map.of();
    private static long fetched;

    private static synchronized PublicKey googleKey(String id) throws IOException, GeneralSecurityException {
        long age = System.currentTimeMillis() - fetched;
        if (age > 3_600_000 || !known.containsKey(id) && age > 60_000) {
            try {
                HttpResponse<String> r = Web.CLIENT.send(HttpRequest.newBuilder(URI.create(KEYS)).timeout(Duration.ofSeconds(15)).build(), HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() != 200) throw new IOException("Google's sign-in keys: HTTP " + r.statusCode());
                Map<String, PublicKey> keys = new HashMap<>();
                for (D k : Json.obj(r.body()).ds("keys")) {
                    keys.put(k.s("kid"), KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(new BigInteger(1, b64(k.s("n"))), new BigInteger(1, b64(k.s("e"))))));
                }
                known = keys;
                fetched = System.currentTimeMillis();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            }
        }
        return known.get(id);
    }

    private static byte[] b64(String t) {
        return Base64.getUrlDecoder().decode(t);
    }

    /** The token's contents if Google signed it for this Firebase project and it is still valid; otherwise an error. */
    static D verify(String token, String project, Keys keys) throws IOException {
        try {
            String[] p = token.split("\\.");
            if (p.length != 3 || project.isEmpty()) throw new GeneralSecurityException("not a token");
            D head = Json.obj(new String(b64(p[0]), StandardCharsets.UTF_8)), body = Json.obj(new String(b64(p[1]), StandardCharsets.UTF_8));
            PublicKey key = head.s("alg").equals("RS256") ? keys.get(head.s("kid")) : null;
            if (key == null) throw new GeneralSecurityException("unknown key");
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initVerify(key);
            s.update((p[0] + "." + p[1]).getBytes(StandardCharsets.UTF_8));
            long now = System.currentTimeMillis() / 1000;
            if (!s.verify(b64(p[2])) || !body.s("aud").equals(project) || !body.s("iss").equals("https://securetoken.google.com/" + project) || body.lng("exp") <= now || body.lng("iat") > now + 300
                    || body.s("sub").isEmpty() || !body.b("email_verified") || !body.d("firebase").s("sign_in_provider").equals("google.com")) throw new GeneralSecurityException("not valid here");
            return body;
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IllegalArgumentException("Google sign-in could not be confirmed. Please try again.");
        }
    }

    /** Opens the account of the person in the token; the first time, it is created. */
    static Space google(String token) throws IOException {
        D who;
        try {
            who = verify(token, Env.get("FIREBASE_PROJECT"), Login::googleKey);
        } catch (IOException e) {
            throw new IllegalStateException("Could not reach Google to confirm the sign-in. Please try again.");
        }
        Space s = Spaces.account("u" + Py.hash("SHA-256", who.s("sub").getBytes(StandardCharsets.UTF_8)).substring(0, 32));
        s.seen = s.noted = System.currentTimeMillis();
        s.run(() -> Spaces.saveMe("email", who.s("email"), "name", Py.cut(who.s("name", who.s("email")), 80), "seen", s.seen));
        return s;
    }
}

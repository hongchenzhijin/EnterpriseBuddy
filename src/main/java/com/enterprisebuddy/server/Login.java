package com.enterprisebuddy.server;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Space;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;

/** Sign-in with a user ID and password. The session is a signed cookie naming the user's space. */
final class Login {
    private Login() {}

    static final String COOKIE = "eb_session";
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
    static String cookie(Space s) {
        return COOKIE + "=" + (s == null ? "" : session(s)) + "; Path=/; HttpOnly; SameSite=Lax" + (s == null ? "; Max-Age=0" : s.demo ? "" : "; Max-Age=" + ACCOUNT_S);
    }

    /** The space id in a valid session, or null. */
    static String who(Iterable<String> cookieHeaders) {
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

    // ------------------------------------------------------------ accounts
    private static Accounts accounts;

    static void load(Path usersFile) {
        accounts = new Accounts(usersFile);
    }

    /** Signs up or logs in, and opens the person's workspace. */
    static Space enter(boolean signUp, D form) throws AccountException {
        Account a = signUp ? accounts.signUp(form.s("user_id"), form.s("password")) : accounts.logIn(form.s("user_id"), form.s("password"));
        Space s = Spaces.account("u" + Py.hash("SHA-256", a.userId.getBytes(StandardCharsets.UTF_8)).substring(0, 32));
        s.seen = s.noted = System.currentTimeMillis();
        s.run(() -> Spaces.saveMe("user_id", a.userId, "name", a.userId, "seen", s.seen));
        return s;
    }
}

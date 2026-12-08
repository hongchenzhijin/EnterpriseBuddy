package com.enterprisebuddy.server;

import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Py;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;

/** The people who signed up on this computer: a plain array with a counter, saved in users.txt. */
final class Accounts {
    private static final int ROUNDS = 600_000, MAX_WRONG = 5, PAUSE_S = 30;

    private final Path file;
    private Account[] accounts = new Account[10];
    private int accountCount;

    /** Reloads everybody from the file. */
    Accounts(Path file) {
        this.file = file;
        if (!Disk.exists(file)) return;
        for (String line : Disk.text(file).split("\n")) if (!line.isBlank()) add(Account.fromLine(line));
    }

    private void add(Account a) {
        if (accountCount == accounts.length) accounts = Arrays.copyOf(accounts, accountCount * 2);
        accounts[accountCount++] = a;
    }

    private void save() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < accountCount; i++) b.append(accounts[i].toLine()).append('\n');
        Disk.write(file, b.toString());
    }

    private Account find(String userId) {
        for (int i = 0; i < accountCount; i++) if (accounts[i].userId.equals(userId)) return accounts[i];
        return null;
    }

    int size() {
        return accountCount;
    }

    synchronized Account signUp(String userId, String password) throws InvalidSignUpException, UserIdTakenException {
        String id = clean(userId);
        if (!Py.full("[a-z0-9][a-z0-9._-]{2,19}", id)) throw new InvalidSignUpException("The user ID needs 3 to 20 letters or numbers (. _ - are fine after the first one).");
        if (password.length() < 8) throw new InvalidSignUpException("The password needs at least 8 characters.");
        if (password.length() > 200) throw new InvalidSignUpException("The password is too long.");
        if (find(id) != null) throw new UserIdTakenException(id);
        String salt = Py.hex(32);
        Account a = new Account(id, salt, hash(password, salt), Py.iso());
        add(a);
        try {
            save();
        } catch (RuntimeException e) {  // not on the disk, so not signed up
            accounts[--accountCount] = null;
            throw e;
        }
        return a;
    }

    synchronized Account logIn(String userId, String password) throws WrongLoginException, TooManyAttemptsException {
        Account a = find(clean(userId));
        if (a == null || password.length() > 200) throw new WrongLoginException();
        long now = System.currentTimeMillis();
        if (now < a.pausedUntil) throw new TooManyAttemptsException((a.pausedUntil - now + 999) / 1000);
        if (!MessageDigest.isEqual(hash(password, a.salt).getBytes(StandardCharsets.UTF_8), a.hash.getBytes(StandardCharsets.UTF_8))) {
            if (++a.wrong >= MAX_WRONG) {
                a.wrong = 0;
                a.pausedUntil = now + PAUSE_S * 1000;
            }
            throw new WrongLoginException();
        }
        a.wrong = 0;
        return a;
    }

    /** Capital letters do not matter in a user ID. */
    private static String clean(String userId) {
        return userId.trim().toLowerCase(Locale.ROOT);
    }

    /** Slow on purpose, so that a stolen users.txt does not give the passwords away. */
    private static String hash(String password, String salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), HexFormat.of().parseHex(salt), ROUNDS, 256);
            return Py.toHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}

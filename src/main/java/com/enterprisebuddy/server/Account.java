package com.enterprisebuddy.server;

/** One line of users.txt. The password itself is never saved, only a salted hash of it. */
final class Account {
    final String userId, salt, hash, createdAt;
    /** Wrong passwords in a row, and until when logging in is paused. Forgotten at a restart. */
    int wrong;
    long pausedUntil;

    Account(String userId, String salt, String hash, String createdAt) {
        this.userId = userId;
        this.salt = salt;
        this.hash = hash;
        this.createdAt = createdAt;
    }

    static Account fromLine(String line) {
        String[] p = line.split(",");
        if (p.length != 4) throw new IllegalArgumentException("unreadable line in users.txt");
        return new Account(p[0], p[1], p[2], p[3]);
    }

    String toLine() {
        return userId + "," + salt + "," + hash + "," + createdAt;
    }
}

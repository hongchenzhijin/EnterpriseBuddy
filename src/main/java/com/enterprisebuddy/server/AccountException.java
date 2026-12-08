package com.enterprisebuddy.server;

/** Signing up or logging in failed. Each subclass is one reason and says which HTTP status the browser gets. */
abstract class AccountException extends Exception {
    AccountException(String message) {
        super(message);
    }

    abstract int status();
}

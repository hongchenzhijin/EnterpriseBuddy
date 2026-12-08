package com.enterprisebuddy.server;

/** Too many wrong passwords in a row. */
final class TooManyAttemptsException extends AccountException {
    TooManyAttemptsException(long seconds) {
        super("Too many wrong passwords. Try again in " + seconds + " seconds.");
    }

    @Override
    int status() {
        return 429;
    }
}

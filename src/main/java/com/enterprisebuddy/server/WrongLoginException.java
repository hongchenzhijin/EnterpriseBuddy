package com.enterprisebuddy.server;

/** The user ID does not exist or the password is wrong; the message does not say which. */
final class WrongLoginException extends AccountException {
    WrongLoginException() {
        super("Wrong user ID or password.");
    }

    @Override
    int status() {
        return 401;
    }
}

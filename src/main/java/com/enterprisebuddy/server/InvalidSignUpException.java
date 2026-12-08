package com.enterprisebuddy.server;

/** The user ID or password does not follow the rules. */
final class InvalidSignUpException extends AccountException {
    InvalidSignUpException(String why) {
        super(why);
    }

    @Override
    int status() {
        return 400;
    }
}

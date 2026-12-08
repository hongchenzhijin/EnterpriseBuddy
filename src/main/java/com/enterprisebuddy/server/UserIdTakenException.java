package com.enterprisebuddy.server;

/** Somebody already has this user ID. */
final class UserIdTakenException extends AccountException {
    UserIdTakenException(String userId) {
        super("The user ID \"" + userId + "\" is taken. Choose another one, or log in.");
    }

    @Override
    int status() {
        return 409;
    }
}

package com.enterprisebuddy.server;

import com.enterprisebuddy.arrays.Seq;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Space;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Signing up, logging in and the custom exceptions; only our own cookie opens an account. */
class LoginTest {
    @Test
    void accountsAreReloadedFromTheFile(@TempDir Path tmp) throws Exception {
        Path file = tmp.resolve("users.txt");
        Accounts first = new Accounts(file);
        for (int i = 0; i < 12; i++) first.signUp("Student" + i, "secret-pass-" + i);  // more than the array starts with
        assertFalse(Disk.text(file).contains("secret-pass"), "passwords are never saved");

        Accounts again = new Accounts(file);
        assertEquals(12, again.size());
        assertEquals("student11", again.logIn(" STUDENT11 ", "secret-pass-11").userId);
        assertThrows(WrongLoginException.class, () -> again.logIn("student11", "secret-pass-1"));
        assertThrows(WrongLoginException.class, () -> again.logIn("nobody", "secret-pass-1"));
        assertThrows(UserIdTakenException.class, () -> again.signUp("student3", "another-pass"));
    }

    @Test
    void refusesBadSignUps(@TempDir Path tmp) {
        Accounts a = new Accounts(tmp.resolve("users.txt"));
        for (String id : Seq.of("", "ab", "a,b,c", "line\nbreak", "../../x", "a-very-long-user-id-indeed")) assertThrows(InvalidSignUpException.class, () -> a.signUp(id, "long enough"), id);
        assertThrows(InvalidSignUpException.class, () -> a.signUp("aisha", "short"));
        assertEquals(0, a.size());
    }

    @Test
    void pausesAfterFiveWrongPasswords(@TempDir Path tmp) throws Exception {
        Accounts a = new Accounts(tmp.resolve("users.txt"));
        a.signUp("aisha", "right-password");
        for (int i = 0; i < 5; i++) assertThrows(WrongLoginException.class, () -> a.logIn("aisha", "wrong-password"));
        assertThrows(TooManyAttemptsException.class, () -> a.logIn("aisha", "right-password"));
    }

    @Test
    void cookiesCannotBeForged() {
        String c = Login.session(new Space("u1", Path.of("."), false));
        assertEquals("u1", Login.who(Seq.of("x=1; eb_session=" + c)));
        assertNull(Login.who(Seq.of("eb_session=" + c.replace("u1", "u2"))));
        assertNull(Login.who(Seq.of("eb_session=", "eb_session=u1.9999999999.", "other=" + c)));
    }
}

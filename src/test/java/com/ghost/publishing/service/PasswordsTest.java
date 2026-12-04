package com.ghost.publishing.service;

import com.ghost.publishing.util.Passwords;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PasswordsTest {

    @Test
    void generatedPasswordsAlwaysSatisfyThePolicyAndDiffer() {
        String prev = "";
        for (int i = 0; i < 500; i++) {
            String p = Passwords.generate();
            assertEquals(12, p.length());
            Passwords.validate(p);
            assertNotEquals(prev, p);
            prev = p;
        }
    }

    @Test
    void policyRejectsWeakPasswords() {
        for (String weak : new String[]{null, "", "short1", "onlyletters", "12345678"})
            assertThrows(IllegalArgumentException.class, () -> Passwords.validate(weak));
        Passwords.validate("Ghost#2026");
        Passwords.validate("пароль2026");
    }
}

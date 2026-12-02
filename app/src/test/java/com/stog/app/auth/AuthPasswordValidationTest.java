package com.stog.app.auth;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AuthPasswordValidationTest {
    @Test public void newPasswordsAreEightTo32CodePoints() {
        assertFalse(AuthViewModel.isValidPassword("J7!q2V#"));
        assertTrue(AuthViewModel.isValidPassword("J7!q2V#x"));
        assertTrue(AuthViewModel.isValidPassword("x".repeat(32)));
        assertFalse(AuthViewModel.isValidPassword("x".repeat(33)));
    }

    @Test public void loginStillAcceptsStoredPasswordsUpTo128CodePoints() {
        assertTrue(AuthViewModel.isValidPassword("x".repeat(128), AuthViewModel.STORED_PASSWORD_MAX));
        assertFalse(AuthViewModel.isValidPassword("x".repeat(129), AuthViewModel.STORED_PASSWORD_MAX));
    }
}

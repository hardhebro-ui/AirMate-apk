package com.example.authentication

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthValidationTest {

    @Test
    fun normalizeEmail_trimsAndLowercases() {
        assertEquals("alex@example.com", AuthValidation.normalizeEmail("  Alex@Example.COM  "))
    }

    @Test
    fun validateEmail_acceptsValidAndRejectsInvalid() {
        assertTrue(AuthValidation.validateEmail("user.name+tag@airmate.app").isValid)
        assertFalse(AuthValidation.validateEmail("").isValid)
        assertFalse(AuthValidation.validateEmail("not-an-email").isValid)
        assertFalse(AuthValidation.validateEmail("missing@domain").isValid)
        assertFalse(AuthValidation.validateEmail("${"a".repeat(250)}@x.com").isValid)
    }

    @Test
    fun validateLoginPassword_checksNonEmptyAndMaxLength() {
        assertFalse(AuthValidation.validateLoginPassword("").isValid)
        assertTrue(AuthValidation.validateLoginPassword("secret").isValid)
        assertFalse(AuthValidation.validateLoginPassword("a".repeat(129)).isValid)
    }

    @Test
    fun validateNewPassword_enforcesMinAndMaxLength() {
        assertFalse(AuthValidation.validateNewPassword("").isValid)
        assertFalse(AuthValidation.validateNewPassword("12345").isValid)
        assertTrue(AuthValidation.validateNewPassword("123456").isValid)
        assertFalse(AuthValidation.validateNewPassword("x".repeat(129)).isValid)
    }

    @Test
    fun validateConfirmPassword_requiresExactMatch() {
        assertFalse(AuthValidation.validateConfirmPassword("secret1", "").isValid)
        assertFalse(AuthValidation.validateConfirmPassword("secret1", "secret2").isValid)
        assertTrue(AuthValidation.validateConfirmPassword("secret1", "secret1").isValid)
    }

    @Test
    fun validateDisplayName_checksBounds() {
        assertFalse(AuthValidation.validateDisplayName("   ").isValid)
        assertFalse(AuthValidation.validateDisplayName("A").isValid)
        assertTrue(AuthValidation.validateDisplayName("Aarav Patel").isValid)
        assertFalse(AuthValidation.validateDisplayName("N".repeat(81)).isValid)
    }

    @Test
    fun passwordStrengthLabel_classifiesAccurately() {
        assertEquals("", AuthValidation.passwordStrengthLabel(""))
        assertEquals("Too short", AuthValidation.passwordStrengthLabel("Ab1!"))
        assertEquals("Weak", AuthValidation.passwordStrengthLabel("abcdef"))
        assertEquals("Fair", AuthValidation.passwordStrengthLabel("abcdefgh1"))
        assertEquals("Good", AuthValidation.passwordStrengthLabel("Abcdefgh1"))
        assertEquals("Strong", AuthValidation.passwordStrengthLabel("Abcdefgh1!"))
    }
}

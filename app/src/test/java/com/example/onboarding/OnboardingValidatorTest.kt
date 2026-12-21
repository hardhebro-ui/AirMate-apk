package com.example.onboarding

import com.example.models.UserAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingValidatorTest {

    @Test
    fun determineDestination_routesFirstTimeAndIncompleteUsersToProfileSetup() {
        assertEquals(
            OnboardingRoute.PROFILE_SETUP,
            OnboardingValidator.determineDestination(null)
        )
        assertEquals(
            OnboardingRoute.PROFILE_SETUP,
            OnboardingValidator.determineDestination(
                UserAccount(userId = "u1", displayName = "Alex", profileCompleted = false)
            )
        )
    }

    @Test
    fun determineDestination_routesCompletedReturningUserDirectlyToHomeMap() {
        val completed = UserAccount(
            userId = "u2",
            displayName = "Priya Sharma",
            username = "priya_s",
            dateOfBirth = "1996-08-21",
            city = "Mumbai",
            profileCompleted = true
        )
        assertEquals(
            OnboardingRoute.HOME_MAP,
            OnboardingValidator.determineDestination(completed)
        )
    }

    @Test
    fun validateUsername_enforcesFormatAndLength() {
        assertTrue(OnboardingValidator.validateUsername("air_mate_99").isValid)
        assertTrue(OnboardingValidator.validateUsername("  Alice_01 ").isValid)
        assertFalse(OnboardingValidator.validateUsername("ab").isValid)
        assertFalse(OnboardingValidator.validateUsername("bad name!").isValid)
        assertFalse(OnboardingValidator.validateUsername("a".repeat(21)).isValid)
        assertFalse(OnboardingValidator.validateUsername("").isValid)
    }

    @Test
    fun validateFullNameAndCity_enforceRequiredValues() {
        assertTrue(OnboardingValidator.validateFullName("Aarav Patel").isValid)
        assertFalse(OnboardingValidator.validateFullName(" ").isValid)
        assertFalse(OnboardingValidator.validateFullName("A").isValid)

        assertTrue(OnboardingValidator.validateCity("Austin").isValid)
        assertFalse(OnboardingValidator.validateCity("").isValid)
        assertFalse(OnboardingValidator.validateCity("X").isValid)
    }

    @Test
    fun validateDateOfBirth_enforces18PlusAndRejectsFutureOrInvalidDates() {
        val today = "2026-12-21"
        // Exactly 18th birthday -> valid
        assertTrue(OnboardingValidator.validateDateOfBirth("2008-12-21", today).isValid)
        // One day before 18th birthday -> invalid
        assertFalse(OnboardingValidator.validateDateOfBirth("2008-12-22", today).isValid)
        // 17 years old -> invalid
        assertFalse(OnboardingValidator.validateDateOfBirth("2009-05-01", today).isValid)
        // Adult -> valid
        assertTrue(OnboardingValidator.validateDateOfBirth("1995-03-10", today).isValid)
        // Future date -> invalid
        assertFalse(OnboardingValidator.validateDateOfBirth("2027-01-01", today).isValid)
        // Invalid calendar date -> invalid
        assertFalse(OnboardingValidator.validateDateOfBirth("2000-02-31", today).isValid)
        // Empty -> invalid
        assertFalse(OnboardingValidator.validateDateOfBirth("", today).isValid)
    }

    @Test
    fun suggestUsername_normalizesGoogleDisplayName() {
        assertEquals("priya_sharma", OnboardingValidator.suggestUsername("Priya Sharma", null))
        assertEquals("alex_k", OnboardingValidator.suggestUsername(null, "alex.k@example.com"))
    }
}

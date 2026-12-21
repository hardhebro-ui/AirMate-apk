package com.example.onboarding

import com.example.models.UserAccount
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

enum class OnboardingStep(val stepNumber: Int, val title: String, val subtitle: String) {
    IDENTITY(1, "Your Identity", "Set how people recognize you on AirMate."),
    ABOUT(2, "About You", "Help us verify eligibility and show nearby plans."),
    PERSONALIZE(3, "Personalize", "Optional details to tailor your recommendations.")
}

enum class OnboardingRoute {
    PROFILE_SETUP,
    HOME_MAP
}

data class ValidationResult(
    val isValid: Boolean,
    val error: String? = null
)

object OnboardingOptions {
    val genders: List<String> = listOf(
        "Female",
        "Male",
        "Non-binary",
        "Prefer not to say"
    )

    val interests: List<String> = listOf(
        "Coffee",
        "Events",
        "Food",
        "Movies",
        "Music",
        "Gaming",
        "Sports",
        "Travel",
        "Walking",
        "Photography",
        "Art",
        "Fitness"
    )
}

object OnboardingValidator {
    const val MIN_AGE_YEARS = 18
    const val MAX_NAME_LENGTH = 80
    const val MIN_USERNAME_LENGTH = 3
    const val MAX_USERNAME_LENGTH = 20
    const val MAX_CITY_LENGTH = 80
    const val MAX_BIO_LENGTH = 240
    const val MAX_INTERESTS = 12

    private val usernameRegex = Regex("^[a-z0-9_]{3,20}$")
    private val isoDateRegex = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    fun determineDestination(account: UserAccount?): OnboardingRoute =
        if (account != null && account.profileCompleted) {
            OnboardingRoute.HOME_MAP
        } else {
            OnboardingRoute.PROFILE_SETUP
        }

    fun normalizeUsername(raw: String): String =
        raw.trim().lowercase(Locale.US)

    fun suggestUsername(displayName: String?, email: String?): String {
        val seed = displayName?.takeIf { it.isNotBlank() }
            ?: email?.substringBefore('@')
            ?: "explorer"
        val cleaned = seed
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9_]+"), "_")
            .trim('_')
        return if (cleaned.length >= MIN_USERNAME_LENGTH) {
            cleaned.take(MAX_USERNAME_LENGTH)
        } else {
            ""
        }
    }

    fun validateFullName(raw: String): ValidationResult {
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() -> ValidationResult(false, "Please enter your full name.")
            trimmed.length < 2 -> ValidationResult(false, "Name must be at least 2 characters.")
            trimmed.length > MAX_NAME_LENGTH -> ValidationResult(false, "Name must be $MAX_NAME_LENGTH characters or fewer.")
            else -> ValidationResult(true)
        }
    }

    fun validateUsername(raw: String): ValidationResult {
        val normalized = normalizeUsername(raw)
        return when {
            normalized.isEmpty() -> ValidationResult(false, "Please choose a username.")
            normalized.length < MIN_USERNAME_LENGTH -> ValidationResult(false, "Use at least $MIN_USERNAME_LENGTH characters.")
            normalized.length > MAX_USERNAME_LENGTH -> ValidationResult(false, "Use $MAX_USERNAME_LENGTH characters or fewer.")
            !usernameRegex.matches(normalized) -> ValidationResult(false, "Use lowercase letters, numbers, and underscores only.")
            else -> ValidationResult(true)
        }
    }

    fun validateCity(raw: String): ValidationResult {
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() -> ValidationResult(false, "Please enter your city.")
            trimmed.length < 2 -> ValidationResult(false, "City must be at least 2 characters.")
            trimmed.length > MAX_CITY_LENGTH -> ValidationResult(false, "City must be $MAX_CITY_LENGTH characters or fewer.")
            else -> ValidationResult(true)
        }
    }

    fun validateBio(raw: String): ValidationResult {
        val trimmed = raw.trim()
        return if (trimmed.length > MAX_BIO_LENGTH) {
            ValidationResult(false, "Bio must be $MAX_BIO_LENGTH characters or fewer.")
        } else {
            ValidationResult(true)
        }
    }

    fun formatUtcMillisToIso(millis: Long): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = millis
        }
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        return String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
    }

    fun formatIsoForDisplay(isoDate: String): String {
        if (!isoDateRegex.matches(isoDate)) return isoDate
        val parts = isoDate.split("-")
        val year = parts[0].toIntOrNull() ?: return isoDate
        val month = parts[1].toIntOrNull() ?: return isoDate
        val day = parts[2].toIntOrNull() ?: return isoDate
        val monthNames = arrayOf(
            "Jan", "Feb", "Mar", "Apr", "May", "Jun",
            "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
        )
        val monthLabel = monthNames.getOrNull(month - 1) ?: return isoDate
        return "$monthLabel $day, $year"
    }

    fun calculateAgeYears(isoDate: String, todayIso: String = currentUtcIsoDate()): Int? {
        val birth = parseIsoDate(isoDate) ?: return null
        val today = parseIsoDate(todayIso) ?: return null
        val (bYear, bMonth, bDay) = birth
        val (tYear, tMonth, tDay) = today
        if (bYear > tYear || (bYear == tYear && bMonth > tMonth) || (bYear == tYear && bMonth == tMonth && bDay > tDay)) {
            return -1
        }
        var age = tYear - bYear
        if (tMonth < bMonth || (tMonth == bMonth && tDay < bDay)) {
            age -= 1
        }
        return age
    }

    fun validateDateOfBirth(isoDate: String, todayIso: String = currentUtcIsoDate()): ValidationResult {
        val trimmed = isoDate.trim()
        if (trimmed.isEmpty()) {
            return ValidationResult(false, "Please select your date of birth.")
        }
        if (!isoDateRegex.matches(trimmed)) {
            return ValidationResult(false, "Invalid date format.")
        }
        val age = calculateAgeYears(trimmed, todayIso)
            ?: return ValidationResult(false, "Invalid date of birth.")
        return when {
            age < 0 -> ValidationResult(false, "Date of birth cannot be in the future.")
            age < MIN_AGE_YEARS -> ValidationResult(false, "You must be at least $MIN_AGE_YEARS years old to join AirMate.")
            age > 120 -> ValidationResult(false, "Please enter a valid date of birth.")
            else -> ValidationResult(true)
        }
    }

    fun currentUtcIsoDate(): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        return formatUtcMillisToIso(cal.timeInMillis)
    }

    private fun parseIsoDate(iso: String): Triple<Int, Int, Int>? {
        if (!isoDateRegex.matches(iso)) return null
        val parts = iso.split("-")
        val y = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        val d = parts[2].toIntOrNull() ?: return null
        if (m !in 1..12 || d !in 1..31) return null
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            isLenient = false
            clear()
            set(y, m - 1, d)
        }
        return try {
            cal.time
            Triple(y, m, d)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

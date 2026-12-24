package com.example.authentication

data class AuthFieldValidation(
    val isValid: Boolean,
    val error: String? = null
)

object AuthValidation {
    const val MIN_PASSWORD_LENGTH = 6
    const val RECOMMENDED_PASSWORD_LENGTH = 8
    const val MAX_PASSWORD_LENGTH = 128
    const val MAX_DISPLAY_NAME_LENGTH = 80

    private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    fun normalizeEmail(raw: String): String = raw.trim().lowercase()

    fun validateEmail(raw: String): AuthFieldValidation {
        val normalized = normalizeEmail(raw)
        return when {
            normalized.isEmpty() -> AuthFieldValidation(false, "Please enter your email address.")
            normalized.length > 254 -> AuthFieldValidation(false, "Email address is too long.")
            !EMAIL_REGEX.matches(normalized) -> AuthFieldValidation(false, "Enter a valid email address.")
            else -> AuthFieldValidation(true)
        }
    }

    fun validateLoginPassword(raw: String): AuthFieldValidation = when {
        raw.isEmpty() -> AuthFieldValidation(false, "Please enter your password.")
        raw.length > MAX_PASSWORD_LENGTH -> AuthFieldValidation(false, "Password is too long.")
        else -> AuthFieldValidation(true)
    }

    fun validateNewPassword(raw: String): AuthFieldValidation = when {
        raw.isEmpty() -> AuthFieldValidation(false, "Please create a password.")
        raw.length < MIN_PASSWORD_LENGTH -> AuthFieldValidation(
            false,
            "Password must be at least $MIN_PASSWORD_LENGTH characters."
        )
        raw.length > MAX_PASSWORD_LENGTH -> AuthFieldValidation(false, "Password is too long.")
        else -> AuthFieldValidation(true)
    }

    fun validateConfirmPassword(password: String, confirm: String): AuthFieldValidation = when {
        confirm.isEmpty() -> AuthFieldValidation(false, "Please confirm your password.")
        password != confirm -> AuthFieldValidation(false, "Passwords do not match.")
        else -> AuthFieldValidation(true)
    }

    fun validateDisplayName(raw: String): AuthFieldValidation {
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() -> AuthFieldValidation(false, "Please enter your display name.")
            trimmed.length < 2 -> AuthFieldValidation(false, "Display name must be at least 2 characters.")
            trimmed.length > MAX_DISPLAY_NAME_LENGTH -> AuthFieldValidation(
                false,
                "Display name must be $MAX_DISPLAY_NAME_LENGTH characters or fewer."
            )
            else -> AuthFieldValidation(true)
        }
    }

    fun passwordStrengthLabel(password: String): String {
        if (password.isEmpty()) return ""
        var score = 0
        if (password.length >= RECOMMENDED_PASSWORD_LENGTH) score++
        if (password.any { it.isUpperCase() } && password.any { it.isLowerCase() }) score++
        if (password.any { it.isDigit() }) score++
        if (password.any { !it.isLetterOrDigit() }) score++
        return when {
            password.length < MIN_PASSWORD_LENGTH -> "Too short"
            score <= 1 -> "Weak"
            score == 2 -> "Fair"
            score == 3 -> "Good"
            else -> "Strong"
        }
    }
}

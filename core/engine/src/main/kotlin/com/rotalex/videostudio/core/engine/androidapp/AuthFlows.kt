package com.rotalex.videostudio.core.engine.androidapp

/**
 * Sign-in / sign-up flow model: form validation, password strength, OTP
 * entry, OAuth provider selection and onboarding steps. Credential Manager
 * (passkeys/Google sign-in) is the shell implementation; validation and
 * flow state live here.
 */
public enum class AuthProvider { EMAIL_PASSWORD, GOOGLE, APPLE, PASSKEY }

public data class SignInForm(
    public val email: String = "",
    public val password: String = "",
    public val showPassword: Boolean = false,
    public val submitting: Boolean = false,
    public val error: AppError? = null,
    public val attempts: Int = 0,
) {
    public val emailError: String? get() =
        validateEmail(email).errorOrNull()?.let {
            (it as? AppError.Validation)?.reason
        }
    public val canSubmit: Boolean
        get() = !submitting && validateEmail(email).isOk && password.isNotEmpty()

    public fun onEmailChanged(value: String): SignInForm = copy(email = value, error = null)

    public fun onPasswordChanged(value: String): SignInForm = copy(password = value, error = null)

    public fun onSubmitStarted(): SignInForm = copy(submitting = true, attempts = attempts + 1, error = null)

    public fun onSubmitFailed(error: AppError): SignInForm = copy(submitting = false, error = error, password = "")

    /** Exponential lockout hint after repeated failures (server enforces). */
    public fun lockoutSeconds(): Int =
        when {
            attempts < 5 -> 0
            attempts < 8 -> 30
            attempts < 11 -> 120
            else -> 600
        }
}

public fun validateEmail(email: String): AppResult<String> {
    val trimmed = email.trim()
    if (trimmed.isEmpty()) return err(AppError.Validation("email", "email is required"))
    if (trimmed.length > 254) return err(AppError.Validation("email", "email too long"))
    val at = trimmed.indexOf('@')
    if (at <= 0 || at != trimmed.lastIndexOf('@')) {
        return err(AppError.Validation("email", "enter a valid email"))
    }
    val local = trimmed.substring(0, at)
    val domain = trimmed.substring(at + 1)
    if (local.startsWith('.') || local.endsWith('.') || local.contains("..")) {
        return err(AppError.Validation("email", "enter a valid email"))
    }
    if (!domain.contains('.') ||
        domain.startsWith('.') ||
        domain.endsWith('.') ||
        domain.contains("..") ||
        domain.any { it.isWhitespace() }
    ) {
        return err(AppError.Validation("email", "enter a valid email"))
    }
    val tld = domain.substringAfterLast('.')
    if (tld.length < 2 || !tld.all { it.isLetter() }) {
        return err(AppError.Validation("email", "enter a valid email"))
    }
    return ok(trimmed.lowercase())
}

public enum class PasswordStrength { TOO_WEAK, WEAK, FAIR, STRONG, EXCELLENT }

public data class PasswordAssessment(
    public val strength: PasswordStrength,
    public val score: Int,
    public val issues: List<String>,
) {
    public val acceptable: Boolean get() = strength >= PasswordStrength.FAIR
}

/**
 * Password scoring aligned with NIST guidance: length dominates, variety
 * helps, common patterns hurt. No composition rules that force symbols.
 */
public fun assessPassword(
    password: String,
    email: String = "",
): PasswordAssessment {
    val issues = ArrayList<String>()
    var score = 0
    when {
        password.length < 8 -> issues += "Use at least 8 characters"
        password.length < 12 -> score += 1
        password.length < 16 -> score += 2
        else -> score += 3
    }
    val classes =
        listOf(
            password.any { it.isLowerCase() },
            password.any { it.isUpperCase() },
            password.any { it.isDigit() },
            password.any { !it.isLetterOrDigit() },
        ).count { it }
    score += (classes - 1).coerceAtLeast(0)
    if (classes < 2 && password.length < 16) {
        issues += "Mix letters, numbers or symbols"
    }
    val lowered = password.lowercase()
    val common =
        listOf(
            "password",
            "123456",
            "qwerty",
            "letmein",
            "admin",
            "videostudio",
        )
    if (common.any { lowered.contains(it) }) {
        score -= 2
        issues += "Avoid common words and sequences"
    }
    if (password.isNotEmpty() && password.all { it == password.first() }) {
        score -= 2
        issues += "Avoid repeated characters"
    }
    val emailLocal = email.substringBefore('@').lowercase()
    if (emailLocal.length >= 3 && lowered.contains(emailLocal)) {
        score -= 1
        issues += "Do not reuse your email name"
    }
    val strength =
        when {
            password.length < 8 -> PasswordStrength.TOO_WEAK
            score <= 1 -> PasswordStrength.WEAK
            score == 2 -> PasswordStrength.FAIR
            score == 3 -> PasswordStrength.STRONG
            else -> PasswordStrength.EXCELLENT
        }
    return PasswordAssessment(strength, score.coerceAtLeast(0), issues)
}

public data class SignUpForm(
    public val displayName: String = "",
    public val email: String = "",
    public val password: String = "",
    public val acceptedTerms: Boolean = false,
    public val submitting: Boolean = false,
    public val error: AppError? = null,
) {
    public val passwordAssessment: PasswordAssessment
        get() = assessPassword(password, email)

    public val canSubmit: Boolean
        get() =
            !submitting &&
                displayName.trim().length in 2..80 &&
                validateEmail(email).isOk &&
                passwordAssessment.acceptable &&
                acceptedTerms
}

/** Six-digit one-time code entry with paste support and resend cooldown. */
public data class OtpState(
    public val digits: List<Char?> = List(CODE_LENGTH) { null },
    public val sentAtMs: EpochMs = 0,
    public val expiresAtMs: EpochMs = 0,
    public val attempts: Int = 0,
    public val resends: Int = 0,
) {
    public val code: String get() = digits.filterNotNull().joinToString("")
    public val isComplete: Boolean get() = digits.all { it != null }
    public val isExpired: Boolean get() = false // caller compares with now

    public fun expiredAt(nowMs: EpochMs): Boolean = nowMs > expiresAtMs

    public fun input(digit: Char): OtpState {
        if (!digit.isDigit()) return this
        val index = digits.indexOfFirst { it == null }
        if (index < 0) return this
        return copy(digits = digits.mapIndexed { i, d -> if (i == index) digit else d })
    }

    public fun backspace(): OtpState {
        val index = digits.indexOfLast { it != null }
        if (index < 0) return this
        return copy(digits = digits.mapIndexed { i, d -> if (i == index) null else d })
    }

    /** Paste: extracts digits from arbitrary clipboard text. */
    public fun paste(text: String): OtpState {
        val extracted = text.filter { it.isDigit() }.take(CODE_LENGTH)
        return copy(
            digits = List(CODE_LENGTH) { index -> extracted.getOrNull(index) },
        )
    }

    /** Resend cooldown grows with each resend: 30s, 60s, 120s, 240s. */
    public fun resendAvailableAtMs(): EpochMs = sentAtMs + (30_000L shl resends.coerceAtMost(3))

    public fun canResend(nowMs: EpochMs): Boolean = nowMs >= resendAvailableAtMs()

    public fun onResent(
        nowMs: EpochMs,
        ttlMs: Long = 10 * 60_000,
    ): OtpState =
        copy(
            digits = List(CODE_LENGTH) { null },
            sentAtMs = nowMs,
            expiresAtMs = nowMs + ttlMs,
            resends = resends + 1,
            attempts = 0,
        )

    public companion object {
        public const val CODE_LENGTH: Int = 6
        public const val MAX_ATTEMPTS: Int = 5
    }
}

/** Onboarding flow: value props, permission priming, account creation. */
public enum class OnboardingStep {
    WELCOME,
    CREATE_OR_SIGN_IN,
    NOTIFICATION_PRIMING,
    FIRST_PROJECT,
    DONE,
}

public data class OnboardingState(
    public val step: OnboardingStep = OnboardingStep.WELCOME,
    public val skippedNotifications: Boolean = false,
    public val createdFirstProject: Boolean = false,
) {
    public val progress: Progress
        get() =
            Progress(
                step.ordinal.toDouble() / OnboardingStep.DONE.ordinal,
            )

    public fun next(): OnboardingState =
        copy(
            step =
                OnboardingStep.entries[
                    (step.ordinal + 1).coerceAtMost(OnboardingStep.DONE.ordinal),
                ],
        )

    public fun skip(): OnboardingState =
        when (step) {
            OnboardingStep.NOTIFICATION_PRIMING ->
                copy(step = OnboardingStep.FIRST_PROJECT, skippedNotifications = true)
            OnboardingStep.FIRST_PROJECT -> copy(step = OnboardingStep.DONE)
            else -> next()
        }

    public val isDone: Boolean get() = step == OnboardingStep.DONE
}

/**
 * Which auth providers to offer: passkey first when available, Google on
 * Android, email always. Apple only matters for cross-platform accounts.
 */
public fun offeredProviders(
    passkeyAvailable: Boolean,
    googleAvailable: Boolean,
): List<AuthProvider> {
    val providers = ArrayList<AuthProvider>()
    if (passkeyAvailable) providers += AuthProvider.PASSKEY
    if (googleAvailable) providers += AuthProvider.GOOGLE
    providers += AuthProvider.EMAIL_PASSWORD
    return providers
}

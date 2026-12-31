package com.rotalex.videostudio.core.engine.web

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Extra auth flows (#90): TOTP second factor, OAuth/OIDC authorization-code
 *  with PKCE (model + validation; the HTTP exchange is the adapter's job),
 *  magic links, and session elevation policy. */
object Totp {
    const val DIGITS = 6
    const val PERIOD_SECONDS = 30L

    fun code(
        secret: ByteArray,
        atSeconds: Long,
        digits: Int = DIGITS,
    ): String {
        val counter = atSeconds / PERIOD_SECONDS
        val msg = ByteArray(8) { i -> (counter shr (56 - 8 * i)).toByte() }
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(secret, "HmacSHA1"))
        val hash = mac.doFinal(msg)
        val offset = hash[hash.lastIndex].toInt() and 0x0F
        val binary =
            ((hash[offset].toInt() and 0x7F) shl 24) or
                ((hash[offset + 1].toInt() and 0xFF) shl 16) or
                ((hash[offset + 2].toInt() and 0xFF) shl 8) or
                (hash[offset + 3].toInt() and 0xFF)
        val mod = Math.pow(10.0, digits.toDouble()).toInt()
        return "%0${digits}d".format(binary % mod)
    }

    /** Accepts ±1 period for clock skew; caller must rate-limit attempts. */
    fun verify(
        secret: ByteArray,
        presented: String,
        atSeconds: Long,
    ): Boolean {
        val cleaned = presented.replace(" ", "")
        if (cleaned.length != DIGITS || !cleaned.all { it.isDigit() }) return false
        return (-1..1).any { step ->
            ETags.constantTimeEquals(code(secret, atSeconds + step * PERIOD_SECONDS), cleaned)
        }
    }

    fun otpauthUrl(
        issuer: String,
        account: String,
        secretBase32: String,
    ): String =
        "otpauth://totp/${PercentCodec.encode("$issuer:$account")}" +
            "?secret=$secretBase32&issuer=${PercentCodec.encode(issuer)}" +
            "&digits=$DIGITS&period=$PERIOD_SECONDS"

    private const val BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun base32Encode(bytes: ByteArray): String {
        val sb = StringBuilder()
        var buffer = 0
        var bits = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                sb.append(BASE32[(buffer shr bits) and 31])
            }
        }
        if (bits > 0) sb.append(BASE32[(buffer shl (5 - bits)) and 31])
        return sb.toString()
    }

    fun base32Decode(text: String): ByteArray? {
        val cleaned = text.uppercase().replace(" ", "").trimEnd('=')
        val out = mutableListOf<Byte>()
        var buffer = 0
        var bits = 0
        for (c in cleaned) {
            val value = BASE32.indexOf(c)
            if (value < 0) return null
            buffer = (buffer shl 5) or value
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out += ((buffer shr bits) and 0xFF).toByte()
            }
        }
        return out.toByteArray()
    }

    /** Recovery codes: shown once, stored hashed, each usable once. */
    fun recoveryCodes(
        rng: SeededRandom,
        count: Int = 8,
    ): List<String> = (1..count).map { rng.hex(4) + "-" + rng.hex(4) }

    fun hashRecoveryCode(code: String): String = ETags.sha256Hex(code.lowercase().replace("-", "").replace(" ", ""))
}

data class OAuthProvider(
    val id: String,
    val displayName: String,
    val authorizationUrl: String,
    val tokenUrl: String,
    val userInfoUrl: String,
    val scopes: List<String>,
)

object OAuth {
    val PROVIDERS =
        listOf(
            OAuthProvider(
                "google",
                "Google",
                "https://accounts.google.com/o/oauth2/v2/auth",
                "https://oauth2.googleapis.com/token",
                "https://openidconnect.googleapis.com/v1/userinfo",
                listOf("openid", "email", "profile"),
            ),
            OAuthProvider(
                "github",
                "GitHub",
                "https://github.com/login/oauth/authorize",
                "https://github.com/login/oauth/access_token",
                "https://api.github.com/user",
                listOf("read:user", "user:email"),
            ),
        )

    fun provider(id: String) = PROVIDERS.firstOrNull { it.id == id }

    data class AuthorizationRequest(
        val url: String,
        val state: String,
        val codeVerifier: String,
        val nonce: String,
    )

    fun begin(
        provider: OAuthProvider,
        clientId: String,
        redirectUri: String,
        rng: SeededRandom,
    ): AuthorizationRequest {
        val state = rng.token("", 24)
        val nonce = rng.token("", 24)
        val verifier = rng.token("", 48)
        val challenge =
            SeededRandom.base64Url(
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(verifier.toByteArray(Charsets.UTF_8)),
            )
        val query =
            QueryParams.of(
                "client_id" to clientId,
                "redirect_uri" to redirectUri,
                "response_type" to "code",
                "scope" to provider.scopes.joinToString(" "),
                "state" to state,
                "nonce" to nonce,
                "code_challenge" to challenge,
                "code_challenge_method" to "S256",
            )
        return AuthorizationRequest(
            provider.authorizationUrl + "?" + query.encode(),
            state,
            verifier,
            nonce,
        )
    }

    /** Validates the callback before any token exchange happens. */
    fun validateCallback(
        expectedState: String,
        query: QueryParams,
    ): String {
        query["error"]?.let { throw Problems.badRequest("provider error: $it", "oauth-error") }
        val state = query["state"] ?: throw Problems.badRequest("missing state", "oauth-state")
        if (!ETags.constantTimeEquals(state, expectedState)) {
            throw Problems.badRequest("state mismatch", "oauth-state")
        }
        return query["code"] ?: throw Problems.badRequest("missing code", "oauth-code")
    }

    fun validateRedirectUri(
        uri: String,
        allowed: List<String>,
    ): Boolean = uri in allowed // exact match only; no prefix/wildcard matching
}

object ElevationPolicy {
    val SENSITIVE_ACTIONS =
        setOf(
            "account.delete",
            "billing.change",
            "api-key.create",
            "member.remove",
            "password.change",
            "webhook.create",
            "export.data",
        )
    const val ELEVATION_TTL_MS = 10 * 60_000L

    fun requiresElevation(action: String): Boolean = action in SENSITIVE_ACTIONS

    fun check(
        session: Session?,
        action: String,
        nowMs: Long,
    ) {
        if (!requiresElevation(action)) return
        if (session == null || !session.isElevated(nowMs)) {
            throw ApiException(
                HttpStatus.FORBIDDEN,
                "elevation-required",
                "confirm your password to continue",
            )
        }
    }

    fun elevate(
        session: Session,
        nowMs: Long,
    ): Session {
        session.elevatedUntilMs = nowMs + ELEVATION_TTL_MS
        return session
    }
}

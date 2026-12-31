package com.rotalex.videostudio.core.engine.plugins

/** Outcome of verifying a manifest signature. */
public sealed interface SignatureResult {
    /** Signature valid under a trusted, non-revoked key. */
    public data class Valid(
        val keyId: String,
    ) : SignatureResult

    /** Signature present but does not match. */
    public data class Invalid(
        val reason: String,
    ) : SignatureResult

    /** Publisher key id is not in the keyring. */
    public data class UnknownKey(
        val keyId: String,
    ) : SignatureResult

    /** Publisher key was revoked; even valid signatures are refused. */
    public data class RevokedKey(
        val keyId: String,
    ) : SignatureResult
}

/**
 * Publisher keyring with rotation and revocation. Multiple keys may be
 * trusted at once (rotation window); revoking a key immediately invalidates
 * every bundle signed with it, which is the incident-response lever.
 */
public class PublisherKeyring {
    private val keys = HashMap<String, ByteArray>()
    private val revoked = HashSet<String>()
    private val addedAt = HashMap<String, Long>()

    /** Number of trusted (non-revoked) keys. */
    public val trustedCount: Int get() = keys.keys.count { it !in revoked }

    /** Adds or replaces a publisher key. Keys must be at least 16 bytes. */
    public fun addKey(
        keyId: String,
        key: ByteArray,
        nowNanos: Long = 0L,
    ) {
        require(keyId.isNotBlank()) { "keyId must not be blank" }
        require(key.size >= 16) { "publisher keys must be at least 16 bytes" }
        keys[keyId] = key.copyOf()
        revoked.remove(keyId)
        addedAt[keyId] = nowNanos
    }

    /** Revokes [keyId]; returns false when unknown. */
    public fun revoke(keyId: String): Boolean {
        if (keyId !in keys) return false
        revoked.add(keyId)
        return true
    }

    /** Removes a key entirely; returns false when unknown. */
    public fun removeKey(keyId: String): Boolean {
        revoked.remove(keyId)
        addedAt.remove(keyId)
        return keys.remove(keyId) != null
    }

    /** True when [keyId] is known and not revoked. */
    public fun isTrusted(keyId: String): Boolean = keyId in keys && keyId !in revoked

    /** True when [keyId] is known but revoked. */
    public fun isRevoked(keyId: String): Boolean = keyId in revoked

    /** True when [keyId] is known at all. */
    public fun knows(keyId: String): Boolean = keyId in keys

    /** Key material for [keyId], or null when unknown/revoked. */
    public fun keyFor(keyId: String): ByteArray? = if (isTrusted(keyId)) keys[keyId]?.copyOf() else null

    /** Trusted key ids, sorted. */
    public fun trustedKeyIds(): List<String> = keys.keys.filter { it !in revoked }.sorted()

    /** Revoked key ids, sorted. */
    public fun revokedKeyIds(): List<String> = revoked.sorted()
}

/**
 * Verifies HMAC-SHA256 signatures over [PluginManifest.canonicalBytes].
 * The signature is exactly 32 bytes; anything else is invalid, never an
 * exception, so hostile bundles cannot crash admission.
 */
public class SignatureVerifier(
    private val keyring: PublisherKeyring,
) {
    /** Verifies [signature] for [manifest]. */
    public fun verify(
        manifest: PluginManifest,
        signature: ByteArray,
    ): SignatureResult {
        val keyId = manifest.publisherKeyId
        if (!keyring.knows(keyId)) return SignatureResult.UnknownKey(keyId)
        if (keyring.isRevoked(keyId)) return SignatureResult.RevokedKey(keyId)
        if (signature.size != Sha256.DIGEST_BYTES) {
            return SignatureResult.Invalid("signature must be 32 bytes, was ${signature.size}")
        }
        val key =
            keyring.keyFor(keyId)
                ?: return SignatureResult.UnknownKey(keyId)
        val ok = HmacSha256.verify(key, manifest.canonicalBytes(), signature)
        return if (ok) {
            SignatureResult.Valid(keyId)
        } else {
            SignatureResult.Invalid("HMAC mismatch over canonical manifest")
        }
    }

    /** Signs [manifest] with [key] (publisher-side helper). */
    public fun sign(
        manifest: PluginManifest,
        key: ByteArray,
    ): ByteArray = HmacSha256.mac(key, manifest.canonicalBytes())
}

/**
 * Capability sandbox for one plugin invocation: granted capabilities,
 * budgets and an audit trail. Every host call goes through [require] or a
 * budgeted helper; denial is an exception the host converts to a plugin
 * error, never a host crash.
 */
public class CapabilitySandbox(
    public val manifest: PluginManifest,
    granted: Set<Capability>,
    public val limits: PluginLimits,
) {
    private val granted: Set<Capability> = granted.toSet()
    private val audit = ArrayList<AuditEntry>()
    private var fuelUsed: Long = 0L
    private var logLines: Int = 0
    private var outputBytes: Int = 0
    private var displayCommands: Int = 0

    /** One audited host interaction. */
    public data class AuditEntry(
        val capability: Capability,
        val allowed: Boolean,
        val detail: String,
    )

    /** Capabilities granted to this invocation. */
    public val grantedCapabilities: Set<Capability> get() = granted

    /** Fuel consumed so far. */
    public val fuelConsumed: Long get() = fuelUsed

    /** Fuel remaining. */
    public val fuelRemaining: Long get() = limits.maxFuel - fuelUsed

    /** Audit trail in order. */
    public fun auditTrail(): List<AuditEntry> = audit.toList()

    /** Denied attempts recorded in the audit trail. */
    public fun deniedCount(): Int = audit.count { !it.allowed }

    /** True when [capability] is granted. */
    public fun has(capability: Capability): Boolean = capability in granted

    /**
     * Requires [capability], recording the attempt. Throws
     * [CapabilityDeniedException] when not granted.
     */
    public fun require(
        capability: Capability,
        detail: String = "",
    ) {
        val allowed = capability in granted
        audit.add(AuditEntry(capability, allowed, detail))
        if (!allowed) {
            throw CapabilityDeniedException(manifest.id, capability)
        }
    }

    /** Burns [amount] fuel; throws [FuelExhaustedException] past the limit. */
    public fun burnFuel(amount: Long) {
        require(amount >= 0L) { "fuel amount must be >= 0" }
        fuelUsed += amount
        if (fuelUsed > limits.maxFuel) {
            throw FuelExhaustedException(manifest.id, limits.maxFuel)
        }
    }

    /** Records one log line under the LOG capability and line budget. */
    public fun log(line: String): Boolean {
        require(Capability.LOG, "log")
        if (logLines >= limits.maxLogLines) return false
        logLines++
        return true
    }

    /** Accounts [bytes] of output; throws past the output budget. */
    public fun accountOutput(bytes: Int) {
        require(bytes >= 0) { "bytes must be >= 0" }
        outputBytes += bytes
        if (outputBytes > limits.maxOutputBytes) {
            throw OutputBudgetExceededException(manifest.id, limits.maxOutputBytes)
        }
    }

    /** Accounts one display command under its capability and budget. */
    public fun accountDisplayCommand() {
        require(Capability.EMIT_DISPLAY_LIST, "display command")
        displayCommands++
        if (displayCommands > limits.maxDisplayCommands) {
            throw OutputBudgetExceededException(manifest.id, limits.maxDisplayCommands)
        }
    }

    /** Display commands emitted so far. */
    public val displayCommandCount: Int get() = displayCommands

    /** Output bytes accounted so far. */
    public val outputByteCount: Int get() = outputBytes

    /** Log lines accepted so far. */
    public val logLineCount: Int get() = logLines
}

/** Plugin attempted a capability it was not granted. */
public class CapabilityDeniedException(
    public val pluginId: String,
    public val capability: Capability,
) : RuntimeException("plugin $pluginId denied capability $capability")

/** Plugin exhausted its fuel budget. */
public class FuelExhaustedException(
    public val pluginId: String,
    public val limit: Long,
) : RuntimeException("plugin $pluginId exhausted fuel limit $limit")

/** Plugin exceeded an output budget. */
public class OutputBudgetExceededException(
    public val pluginId: String,
    public val limit: Int,
) : RuntimeException("plugin $pluginId exceeded output budget $limit")

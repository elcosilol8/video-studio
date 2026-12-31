package com.rotalex.videostudio.core.engine.platform

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Number 101 — cryptographic primitives behind own interfaces.
 *
 * Library-first note (declared in docs/numero-101.md): Tink (Apache-2.0,
 * Java/Android + C++/Go/Python, no Kotlin Multiplatform target) is the
 * recommended production AEAD/keyset library on JVM/Android; Bouncy Castle
 * is the fallback for Argon2. This file therefore exposes [AeadCipher] and
 * [PasswordKdf] interfaces with a JDK-only implementation (AES-256-GCM,
 * PBKDF2-HMAC-SHA256) so the package compiles standalone and a Tink adapter
 * can replace it without touching callers. No home-grown cipher is invented:
 * only standard JCA algorithms with standard parameters are used.
 */

/** SHA-256 digest of [bytes]. */
public fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

/** SHA-256 of the UTF-8 encoding of [text], hex encoded. */
public fun sha256Hex(text: String): String = sha256(text.encodeToByteArray()).toHex()

/** SHA-512 digest of [bytes]. */
public fun sha512(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(bytes)

/** SHA-1 digest. Legacy checksums only; never for security decisions. */
public fun sha1Legacy(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(bytes)

/** Incremental SHA-256 for streaming large assets without loading them whole. */
public class Sha256Stream {
    private val digest: MessageDigest = MessageDigest.getInstance("SHA-256")
    public var bytesSeen: Long = 0L
        private set

    public fun update(
        chunk: ByteArray,
        offset: Int = 0,
        length: Int = chunk.size - offset,
    ): Sha256Stream {
        platformRequire(offset >= 0 && length >= 0 && offset + length <= chunk.size, "hash.slice", "slice out of bounds")
        digest.update(chunk, offset, length)
        bytesSeen += length
        return this
    }

    public fun updateText(text: String): Sha256Stream = update(text.encodeToByteArray())

    /** Final digest; the stream resets and can be reused. */
    public fun finish(): ByteArray {
        val result = digest.digest()
        bytesSeen = 0L
        return result
    }

    public fun finishHex(): String = finish().toHex()
}

/**
 * Merkle root over leaf hashes. Odd levels duplicate the last node (the
 * Bitcoin convention) so proofs stay simple; an empty tree hashes the empty
 * string, a single leaf is its own root.
 */
public fun merkleRoot(leafHashes: List<ByteArray>): ByteArray {
    if (leafHashes.isEmpty()) return sha256(ByteArray(0))
    var level = leafHashes.map { it.copyOf() }
    while (level.size > 1) {
        val next = ArrayList<ByteArray>((level.size + 1) / 2)
        var i = 0
        while (i < level.size) {
            val left = level[i]
            val right = if (i + 1 < level.size) level[i + 1] else left
            next.add(sha256(left + right))
            i += 2
        }
        level = next
    }
    return level[0]
}

/** One step of a Merkle inclusion proof: sibling hash and which side it sits on. */
public data class MerkleStep(
    public val siblingHex: String,
    public val siblingIsLeft: Boolean,
)

/** Builds the inclusion proof for the leaf at [index]. */
public fun merkleProof(
    leafHashes: List<ByteArray>,
    index: Int,
): List<MerkleStep> {
    platformRequire(index in leafHashes.indices, "merkle.index", "index $index out of range")
    val proof = ArrayList<MerkleStep>()
    var level = leafHashes.map { it.copyOf() }
    var position = index
    while (level.size > 1) {
        val siblingIndex = if (position % 2 == 0) minOf(position + 1, level.lastIndex) else position - 1
        proof.add(MerkleStep(level[siblingIndex].toHex(), siblingIndex < position))
        val next = ArrayList<ByteArray>((level.size + 1) / 2)
        var i = 0
        while (i < level.size) {
            val left = level[i]
            val right = if (i + 1 < level.size) level[i + 1] else left
            next.add(sha256(left + right))
            i += 2
        }
        level = next
        position /= 2
    }
    return proof
}

/** Verifies [leafHash] against [rootHex] using [proof], in constant time at the end. */
public fun merkleVerify(
    leafHash: ByteArray,
    proof: List<MerkleStep>,
    rootHex: String,
): Boolean {
    var current = leafHash
    for (step in proof) {
        val sibling = hexToBytes(step.siblingHex)
        current = if (step.siblingIsLeft) sha256(sibling + current) else sha256(current + sibling)
    }
    return constantTimeEquals(current.toHex(), rootHex.lowercase())
}

/** HMAC-SHA256 of [data] under [key]. Keys shorter than 16 bytes are rejected. */
public fun hmacSha256(
    key: ByteArray,
    data: ByteArray,
): ByteArray {
    platformRequire(key.size >= 16, "hmac.key", "HMAC key must be at least 16 bytes, was ${key.size}")
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    return mac.doFinal(data)
}

/** Verifies an HMAC-SHA256 tag in constant time. */
public fun hmacSha256Verify(
    key: ByteArray,
    data: ByteArray,
    expectedTag: ByteArray,
): Boolean = constantTimeEquals(hmacSha256(key, data), expectedTag)

/** HKDF-SHA256 (RFC 5869) extract+expand, for deriving per-purpose subkeys. */
public fun hkdfSha256(
    inputKeyMaterial: ByteArray,
    salt: ByteArray,
    info: ByteArray,
    outputLength: Int,
): ByteArray {
    platformRequire(outputLength in 1..(255 * 32), "hkdf.length", "output length $outputLength out of range")
    val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
    val prk = hmacSha256(effectiveSalt, inputKeyMaterial)
    val out = ArrayList<Byte>(outputLength)
    var previous = ByteArray(0)
    var counter = 1
    while (out.size < outputLength) {
        previous = hmacSha256(prk, previous + info + byteArrayOf(counter.toByte()))
        for (byte in previous) {
            if (out.size < outputLength) out.add(byte)
        }
        counter++
    }
    return ByteArray(out.size) { out[it] }
}

/** Password key-derivation contract; Argon2id via Bouncy Castle can implement it later. */
public interface PasswordKdf {
    public val algorithmId: String

    public fun derive(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int,
    ): ByteArray
}

/** PBKDF2-HMAC-SHA256 from the JDK. OWASP floor is enforced by callers' policy. */
public object Pbkdf2Sha256 : PasswordKdf {
    override val algorithmId: String = "pbkdf2-sha256"

    override fun derive(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int,
    ): ByteArray {
        platformRequire(salt.size >= 8, "kdf.salt", "salt must be at least 8 bytes")
        platformRequire(iterations >= 1, "kdf.iterations", "iterations must be positive")
        platformRequire(keyLengthBytes in 16..64, "kdf.length", "key length must be 16..64 bytes")
        val spec = PBEKeySpec(password, salt, iterations, keyLengthBytes * 8)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}

/** A stored password verifier: algorithm, parameters, salt and derived key, never the password. */
public data class PasswordVerifier(
    public val algorithmId: String,
    public val iterations: Int,
    public val saltHex: String,
    public val derivedKeyHex: String,
) {
    /** Serializes as `algorithm$iterations$saltHex$derivedKeyHex` for storage. */
    public fun encode(): String = "$algorithmId\$$iterations\$$saltHex\$$derivedKeyHex"

    public companion object {
        public fun decode(encoded: String): PasswordVerifier {
            val parts = encoded.split('$')
            platformRequire(parts.size == 4, "verifier.format", "expected 4 fields, got ${parts.size}")
            val iterations =
                parts[1].toIntOrNull()
                    ?: throw PlatformException("verifier.iterations", "iterations '${parts[1]}' is not a number")
            platformRequire(iterations >= 1, "verifier.iterations", "iterations must be positive")
            hexToBytes(parts[2])
            hexToBytes(parts[3])
            return PasswordVerifier(parts[0], iterations, parts[2].lowercase(), parts[3].lowercase())
        }
    }
}

/** Creates a verifier. [salt] must come from a CSPRNG in production wiring. */
public fun createPasswordVerifier(
    password: CharArray,
    salt: ByteArray,
    iterations: Int = 600_000,
    kdf: PasswordKdf = Pbkdf2Sha256,
): PasswordVerifier {
    platformRequire(password.isNotEmpty(), "password.empty", "password must not be empty")
    val derived = kdf.derive(password, salt, iterations, 32)
    return PasswordVerifier(kdf.algorithmId, iterations, salt.toHex(), derived.toHex())
}

/** Checks [password] against [verifier] in constant time. */
public fun verifyPassword(
    password: CharArray,
    verifier: PasswordVerifier,
    kdf: PasswordKdf = Pbkdf2Sha256,
): Boolean {
    if (verifier.algorithmId != kdf.algorithmId) return false
    val expected = hexToBytes(verifier.derivedKeyHex)
    val actual = kdf.derive(password, hexToBytes(verifier.saltHex), verifier.iterations, expected.size)
    return constantTimeEquals(actual, expected)
}

/** True when [verifier] should be re-created with stronger parameters at next login. */
public fun passwordVerifierNeedsUpgrade(
    verifier: PasswordVerifier,
    targetIterations: Int = 600_000,
): Boolean = verifier.algorithmId != Pbkdf2Sha256.algorithmId || verifier.iterations < targetIterations

/** Authenticated-encryption contract; a Tink adapter implements this in production. */
public interface AeadCipher {
    public val algorithmId: String

    public fun encrypt(
        key: ByteArray,
        nonce: ByteArray,
        plaintext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray

    public fun decrypt(
        key: ByteArray,
        nonce: ByteArray,
        ciphertext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray
}

/**
 * AES-256-GCM via JCA. Nonce is always caller-supplied (12 bytes, unique per
 * key+message) so this package stays deterministic and testable; production
 * wiring supplies CSPRNG nonces or a counter, never a reused one.
 */
public object Aes256Gcm : AeadCipher {
    override val algorithmId: String = "aes-256-gcm"
    public const val KEY_BYTES: Int = 32
    public const val NONCE_BYTES: Int = 12
    public const val TAG_BITS: Int = 128

    override fun encrypt(
        key: ByteArray,
        nonce: ByteArray,
        plaintext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        checkKeyAndNonce(key, nonce)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
        return cipher.doFinal(plaintext)
    }

    override fun decrypt(
        key: ByteArray,
        nonce: ByteArray,
        ciphertext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        checkKeyAndNonce(key, nonce)
        platformRequire(ciphertext.size >= TAG_BITS / 8, "aead.short", "ciphertext shorter than the auth tag")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
        return try {
            cipher.doFinal(ciphertext)
        } catch (failure: Exception) {
            throw PlatformException("aead.decrypt", "authentication failed: ${failure.javaClass.simpleName}")
        }
    }

    private fun checkKeyAndNonce(
        key: ByteArray,
        nonce: ByteArray,
    ) {
        platformRequire(key.size == KEY_BYTES, "aead.key", "key must be $KEY_BYTES bytes, was ${key.size}")
        platformRequire(nonce.size == NONCE_BYTES, "aead.nonce", "nonce must be $NONCE_BYTES bytes, was ${nonce.size}")
    }
}

/** One encrypted blob with everything needed to decrypt it except the key itself. */
public data class SealedBox(
    public val algorithmId: String,
    public val keyId: String,
    public val nonceHex: String,
    public val ciphertextHex: String,
    public val associatedDataHex: String,
) {
    /** Compact `v1.algorithm.keyId.nonce.ciphertext.aad` text form. */
    public fun encode(): String = listOf("v1", algorithmId, keyId, nonceHex, ciphertextHex, associatedDataHex).joinToString(".")

    public companion object {
        public fun decode(encoded: String): SealedBox {
            val parts = encoded.split('.')
            platformRequire(parts.size == 6 && parts[0] == "v1", "sealed.format", "expected v1 sealed box")
            PlatformIds.requireValid(parts[2], "key")
            hexToBytes(parts[3])
            hexToBytes(parts[4])
            if (parts[5].isNotEmpty()) hexToBytes(parts[5])
            return SealedBox(parts[1], parts[2], parts[3].lowercase(), parts[4].lowercase(), parts[5].lowercase())
        }
    }
}

/** Source of named keys; production wiring backs this with an OS keystore or KMS. */
public interface KeyProvider {
    public fun keyById(keyId: String): ByteArray?

    public fun activeKeyId(): String
}

/** In-memory [KeyProvider] for tests and local single-user installs. */
public class InMemoryKeyProvider(
    keys: Map<String, ByteArray>,
    activeKeyId: String,
) : KeyProvider {
    private val keys: Map<String, ByteArray> = keys.mapValues { it.value.copyOf() }
    private var active: String = activeKeyId

    init {
        platformRequire(keys.isNotEmpty(), "keys.empty", "at least one key is required")
        platformRequire(activeKeyId in keys, "keys.active", "active key '$activeKeyId' not present")
        for ((id, key) in keys) {
            PlatformIds.requireValid(id, "key")
            platformRequire(key.size == Aes256Gcm.KEY_BYTES, "keys.size", "key '$id' must be 32 bytes")
        }
    }

    override fun keyById(keyId: String): ByteArray? = keys[keyId]?.copyOf()

    override fun activeKeyId(): String = active

    /** Adds a key and optionally makes it active (rotation step 1). */
    public fun withKey(
        keyId: String,
        key: ByteArray,
        makeActive: Boolean,
    ): InMemoryKeyProvider {
        val next = keys.toMutableMap()
        next[keyId] = key.copyOf()
        return InMemoryKeyProvider(next, if (makeActive) keyId else active)
    }

    /** Drops a retired key once nothing references it (rotation step 3). */
    public fun withoutKey(keyId: String): InMemoryKeyProvider {
        platformRequire(keyId != active, "keys.active", "cannot drop the active key")
        platformRequire(keyId in keys, "keys.unknown", "unknown key '$keyId'")
        return InMemoryKeyProvider(keys - keyId, active)
    }

    public fun keyIds(): Set<String> = keys.keys
}

/** Seals [plaintext] under the provider's active key. */
public fun seal(
    provider: KeyProvider,
    nonce: ByteArray,
    plaintext: ByteArray,
    associatedData: ByteArray = ByteArray(0),
    cipher: AeadCipher = Aes256Gcm,
): SealedBox {
    val keyId = provider.activeKeyId()
    val key = provider.keyById(keyId) ?: throw PlatformException("keys.missing", "active key '$keyId' unavailable")
    val ciphertext = cipher.encrypt(key, nonce, plaintext, associatedData)
    return SealedBox(cipher.algorithmId, keyId, nonce.toHex(), ciphertext.toHex(), associatedData.toHex())
}

/** Opens a [SealedBox]; fails when the key is retired/unknown or data was tampered with. */
public fun open(
    provider: KeyProvider,
    box: SealedBox,
    cipher: AeadCipher = Aes256Gcm,
): ByteArray {
    platformRequire(box.algorithmId == cipher.algorithmId, "sealed.algorithm", "unsupported algorithm '${box.algorithmId}'")
    val key =
        provider.keyById(box.keyId)
            ?: throw PlatformException("keys.missing", "key '${box.keyId}' is not available (retired?)")
    return cipher.decrypt(key, hexToBytes(box.nonceHex), hexToBytes(box.ciphertextHex), hexToBytes(box.associatedDataHex))
}

/**
 * Re-seals [box] under the active key with a fresh [newNonce] (rotation step 2).
 * Returns the box unchanged when it already uses the active key.
 */
public fun reseal(
    provider: KeyProvider,
    box: SealedBox,
    newNonce: ByteArray,
    cipher: AeadCipher = Aes256Gcm,
): SealedBox {
    if (box.keyId == provider.activeKeyId()) return box
    val plaintext = open(provider, box, cipher)
    return seal(provider, newNonce, plaintext, hexToBytes(box.associatedDataHex), cipher)
}

/** Envelope encryption: a per-object data key wrapped by a key-encryption key. */
public data class Envelope(
    public val wrappedDataKey: SealedBox,
    public val payload: SealedBox,
)

/** Encrypts [plaintext] under [dataKey], wrapping [dataKey] with the provider's active key. */
public fun envelopeSeal(
    provider: KeyProvider,
    dataKey: ByteArray,
    wrapNonce: ByteArray,
    payloadNonce: ByteArray,
    plaintext: ByteArray,
    associatedData: ByteArray = ByteArray(0),
): Envelope {
    platformRequire(dataKey.size == Aes256Gcm.KEY_BYTES, "envelope.key", "data key must be 32 bytes")
    val wrapped = seal(provider, wrapNonce, dataKey, "wrapped-data-key".encodeToByteArray())
    val payloadCiphertext = Aes256Gcm.encrypt(dataKey, payloadNonce, plaintext, associatedData)
    val payload =
        SealedBox(
            Aes256Gcm.algorithmId,
            "data-key",
            payloadNonce.toHex(),
            payloadCiphertext.toHex(),
            associatedData.toHex(),
        )
    return Envelope(wrapped, payload)
}

/** Opens an [Envelope]: unwraps the data key, then decrypts the payload. */
public fun envelopeOpen(
    provider: KeyProvider,
    envelope: Envelope,
): ByteArray {
    val dataKey = open(provider, envelope.wrappedDataKey)
    return Aes256Gcm.decrypt(
        dataKey,
        hexToBytes(envelope.payload.nonceHex),
        hexToBytes(envelope.payload.ciphertextHex),
        hexToBytes(envelope.payload.associatedDataHex),
    )
}

/** Short human-checkable fingerprint of a key or digest, grouped for reading aloud. */
public fun fingerprint(
    bytes: ByteArray,
    groups: Int = 4,
): String {
    platformRequire(groups in 1..16, "fingerprint.groups", "groups must be 1..16")
    val hex = sha256(bytes).toHex().uppercase()
    return (0 until groups).joinToString("-") { hex.substring(it * 4, it * 4 + 4) }
}

/** Metadata for one cryptographic algorithm the platform may encounter. */
public data class CryptoAlgorithm(
    public val id: String,
    public val displayName: String,
    public val kind: String,
    public val keyBits: Int,
    public val status: String,
    public val approvedUse: String,
    public val avoidWhen: String,
)

/**
 * Algorithm registry: importers and verifiers consult this before accepting
 * foreign data, so a bundle claiming MD5 checksums or RSA-1024 signatures is
 * rejected by policy, not by accident.
 */
public object CryptoAlgorithms {
    public val all: List<CryptoAlgorithm> =
        listOf(
            CryptoAlgorithm(
                id = "sha-256",
                displayName = "SHA-256",
                kind = "hash",
                keyBits = 0,
                status = "approved",
                approvedUse = "content addressing, checksums, audit chains",
                avoidWhen = "password storage (too fast)",
            ),
            CryptoAlgorithm(
                id = "sha-512",
                displayName = "SHA-512",
                kind = "hash",
                keyBits = 0,
                status = "approved",
                approvedUse = "long-lived signatures input, fingerprints",
                avoidWhen = "space-constrained tags",
            ),
            CryptoAlgorithm(
                id = "sha-1",
                displayName = "SHA-1",
                kind = "hash",
                keyBits = 0,
                status = "legacy",
                approvedUse = "reading legacy checksums only",
                avoidWhen = "any security decision",
            ),
            CryptoAlgorithm(
                id = "md5",
                displayName = "MD5",
                kind = "hash",
                keyBits = 0,
                status = "forbidden",
                approvedUse = "nothing; detect and reject on import",
                avoidWhen = "everything",
            ),
            CryptoAlgorithm(
                id = "hmac-sha256",
                displayName = "HMAC-SHA256",
                kind = "mac",
                keyBits = 256,
                status = "approved",
                approvedUse = "tokens, update manifests, webhooks",
                avoidWhen = "password storage",
            ),
            CryptoAlgorithm(
                id = "hkdf-sha256",
                displayName = "HKDF-SHA256",
                kind = "kdf",
                keyBits = 256,
                status = "approved",
                approvedUse = "per-purpose subkeys from a master key",
                avoidWhen = "passwords (not memory-hard)",
            ),
            CryptoAlgorithm(
                id = "pbkdf2-sha256",
                displayName = "PBKDF2-HMAC-SHA256",
                kind = "password-kdf",
                keyBits = 256,
                status = "approved",
                approvedUse = "password verifiers, 600k iterations floor",
                avoidWhen = "new designs where Argon2id is available",
            ),
            CryptoAlgorithm(
                id = "argon2id",
                displayName = "Argon2id",
                kind = "password-kdf",
                keyBits = 256,
                status = "preferred-external",
                approvedUse = "password verifiers via Bouncy Castle/libsodium",
                avoidWhen = "pure-JDK-only builds",
            ),
            CryptoAlgorithm(
                id = "scrypt",
                displayName = "scrypt",
                kind = "password-kdf",
                keyBits = 256,
                status = "acceptable",
                approvedUse = "password verifiers where Argon2 unavailable",
                avoidWhen = "memory-constrained devices",
            ),
            CryptoAlgorithm(
                id = "bcrypt",
                displayName = "bcrypt",
                kind = "password-kdf",
                keyBits = 184,
                status = "acceptable",
                approvedUse = "existing verifier compatibility",
                avoidWhen = "inputs over 72 bytes",
            ),
            CryptoAlgorithm(
                id = "aes-256-gcm",
                displayName = "AES-256-GCM",
                kind = "aead",
                keyBits = 256,
                status = "approved",
                approvedUse = "backup/bundle encryption, sealed secrets",
                avoidWhen = "nonce reuse (catastrophic)",
            ),
            CryptoAlgorithm(
                id = "aes-128-gcm",
                displayName = "AES-128-GCM",
                kind = "aead",
                keyBits = 128,
                status = "acceptable",
                approvedUse = "interop with constrained peers",
                avoidWhen = "new at-rest encryption",
            ),
            CryptoAlgorithm(
                id = "chacha20-poly1305",
                displayName = "ChaCha20-Poly1305",
                kind = "aead",
                keyBits = 256,
                status = "approved-external",
                approvedUse = "devices without AES acceleration, via Tink",
                avoidWhen = "pure-JDK-only builds",
            ),
            CryptoAlgorithm(
                id = "xchacha20-poly1305",
                displayName = "XChaCha20-Poly1305",
                kind = "aead",
                keyBits = 256,
                status = "approved-external",
                approvedUse = "random-nonce AEAD via libsodium/Tink",
                avoidWhen = "pure-JDK-only builds",
            ),
            CryptoAlgorithm(
                id = "aes-256-ctr-hmac",
                displayName = "AES-256-CTR + HMAC-SHA256",
                kind = "aead-composite",
                keyBits = 256,
                status = "legacy",
                approvedUse = "reading old encrypted exports",
                avoidWhen = "new encryption (prefer GCM)",
            ),
            CryptoAlgorithm(
                id = "ed25519",
                displayName = "Ed25519",
                kind = "signature",
                keyBits = 256,
                status = "preferred-external",
                approvedUse = "update manifest signing via Tink/JCA 15+",
                avoidWhen = "verifying with old JREs",
            ),
            CryptoAlgorithm(
                id = "ecdsa-p256",
                displayName = "ECDSA P-256",
                kind = "signature",
                keyBits = 256,
                status = "acceptable",
                approvedUse = "platform keystore signatures",
                avoidWhen = "deterministic-signature requirements",
            ),
            CryptoAlgorithm(
                id = "rsa-3072",
                displayName = "RSA-3072",
                kind = "signature",
                keyBits = 3072,
                status = "legacy",
                approvedUse = "interop with existing PKI",
                avoidWhen = "new signing keys",
            ),
            CryptoAlgorithm(
                id = "x25519",
                displayName = "X25519",
                kind = "key-agreement",
                keyBits = 256,
                status = "preferred-external",
                approvedUse = "device pairing key exchange via Tink",
                avoidWhen = "pure-JDK-only builds",
            ),
            CryptoAlgorithm(
                id = "ml-kem-768",
                displayName = "ML-KEM-768",
                kind = "key-encapsulation",
                keyBits = 768,
                status = "watch",
                approvedUse = "post-quantum hybrid key exchange later",
                avoidWhen = "production today without a vetted library",
            ),
        )

    private val byId: Map<String, CryptoAlgorithm> = all.associateBy { it.id }

    public fun find(id: String): CryptoAlgorithm? = byId[id.lowercase()]

    public fun requireKnown(id: String): CryptoAlgorithm =
        find(id) ?: throw PlatformException("crypto.unknown_algorithm", "unknown algorithm '$id'")

    /** True when [id] may be used for new data (not merely read for compatibility). */
    public fun approvedForNewData(id: String): Boolean = find(id)?.status in setOf("approved", "preferred-external", "approved-external")

    /** True when [id] must be rejected even when reading foreign data. */
    public fun forbidden(id: String): Boolean = find(id)?.status == "forbidden"

    public fun byKind(kind: String): List<CryptoAlgorithm> = all.filter { it.kind == kind }

    /** Rejects a foreign-data algorithm claim that policy does not allow. */
    public fun requireAcceptableForImport(id: String): CryptoAlgorithm {
        val algorithm = requireKnown(id)
        platformRequire(algorithm.status != "forbidden", "crypto.forbidden", "algorithm '$id' is forbidden")
        return algorithm
    }
}

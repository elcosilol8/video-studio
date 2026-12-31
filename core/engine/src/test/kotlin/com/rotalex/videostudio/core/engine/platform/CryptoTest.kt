package com.rotalex.videostudio.core.engine.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CryptoTest {
    @Test
    fun sha256KnownVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sha256Hex("abc"),
        )
        assertEquals(64, sha512("abc".encodeToByteArray()).size)
    }

    @Test
    fun sha256StreamMatchesOneShot() {
        val stream = Sha256Stream()
        stream.updateText("ab").updateText("c")
        assertEquals(3, stream.bytesSeen)
        assertEquals(sha256Hex("abc"), stream.finishHex())
        assertEquals(0, stream.bytesSeen)
    }

    @Test
    fun merkleRootAndProofs() {
        val leaves = (0 until 7).map { sha256("leaf-$it".encodeToByteArray()) }
        val root = merkleRoot(leaves).toHex()
        for (index in leaves.indices) {
            val proof = merkleProof(leaves, index)
            assertTrue(merkleVerify(leaves[index], proof, root), "proof $index")
            assertFalse(merkleVerify(sha256("evil".encodeToByteArray()), proof, root))
        }
        assertEquals(leaves[0].toHex(), merkleRoot(listOf(leaves[0])).toHex())
    }

    @Test
    fun hmacVerifyAndKeyFloor() {
        val key = ByteArray(32) { it.toByte() }
        val tag = hmacSha256(key, "data".encodeToByteArray())
        assertTrue(hmacSha256Verify(key, "data".encodeToByteArray(), tag))
        assertFalse(hmacSha256Verify(key, "data!".encodeToByteArray(), tag))
        assertThrows(PlatformException::class.java) { hmacSha256(ByteArray(8), ByteArray(0)) }
    }

    @Test
    fun hkdfDeterministicAndSeparated() {
        val ikm = ByteArray(32) { 7 }
        val a = hkdfSha256(ikm, ByteArray(0), "backup".encodeToByteArray(), 32)
        val b = hkdfSha256(ikm, ByteArray(0), "backup".encodeToByteArray(), 32)
        val c = hkdfSha256(ikm, ByteArray(0), "tokens".encodeToByteArray(), 32)
        assertArrayEquals(a, b)
        assertFalse(a.contentEquals(c))
        assertEquals(64, hkdfSha256(ikm, ByteArray(0), "x".encodeToByteArray(), 64).size)
    }

    @Test
    fun passwordVerifierRoundTrip() {
        val salt = ByteArray(16) { it.toByte() }
        val verifier = createPasswordVerifier("correct horse".toCharArray(), salt, iterations = 1000)
        assertTrue(verifyPassword("correct horse".toCharArray(), verifier))
        assertFalse(verifyPassword("wrong horse".toCharArray(), verifier))
        val decoded = PasswordVerifier.decode(verifier.encode())
        assertEquals(verifier, decoded)
        assertTrue(passwordVerifierNeedsUpgrade(verifier, targetIterations = 600_000))
        assertFalse(passwordVerifierNeedsUpgrade(verifier, targetIterations = 1000))
    }

    @Test
    fun aesGcmRoundTripAndTamper() {
        val key = ByteArray(32) { (it * 3).toByte() }
        val nonce = ByteArray(12) { it.toByte() }
        val plaintext = "secreto de backup".encodeToByteArray()
        val ciphertext = Aes256Gcm.encrypt(key, nonce, plaintext, "aad".encodeToByteArray())
        assertFalse(ciphertext.contentEquals(plaintext))
        assertArrayEquals(plaintext, Aes256Gcm.decrypt(key, nonce, ciphertext, "aad".encodeToByteArray()))
        val tampered = ciphertext.copyOf()
        tampered[0] = (tampered[0].toInt() xor 1).toByte()
        assertThrows(PlatformException::class.java) {
            Aes256Gcm.decrypt(key, nonce, tampered, "aad".encodeToByteArray())
        }
        assertThrows(PlatformException::class.java) {
            Aes256Gcm.decrypt(key, nonce, ciphertext, "other".encodeToByteArray())
        }
    }

    @Test
    fun sealedBoxAndKeyRotation() {
        val keyA = ByteArray(32) { 1 }
        val keyB = ByteArray(32) { 2 }
        val provider = InMemoryKeyProvider(mapOf("key-a" to keyA), "key-a")
        val box = seal(provider, ByteArray(12) { 3 }, "hola".encodeToByteArray())
        assertEquals("hola", open(provider, box).decodeToString())
        assertEquals(box, SealedBox.decode(box.encode()))
        val rotated = provider.withKey("key-b", keyB, makeActive = true)
        val resealed = reseal(rotated, box, ByteArray(12) { 4 })
        assertEquals("key-b", resealed.keyId)
        assertEquals("hola", open(rotated, resealed).decodeToString())
        val retired = rotated.withoutKey("key-a")
        assertThrows(PlatformException::class.java) { open(retired, box) }
        assertEquals("hola", open(retired, resealed).decodeToString())
    }

    @Test
    fun envelopeEncryption() {
        val provider = InMemoryKeyProvider(mapOf("kek" to ByteArray(32) { 9 }), "kek")
        val envelope =
            envelopeSeal(
                provider,
                dataKey = ByteArray(32) { 5 },
                wrapNonce = ByteArray(12) { 1 },
                payloadNonce = ByteArray(12) { 2 },
                plaintext = "payload".encodeToByteArray(),
                associatedData = "project-1".encodeToByteArray(),
            )
        assertEquals("payload", envelopeOpen(provider, envelope).decodeToString())
    }

    @Test
    fun algorithmRegistryPolicy() {
        assertTrue(CryptoAlgorithms.approvedForNewData("aes-256-gcm"))
        assertFalse(CryptoAlgorithms.approvedForNewData("sha-1"))
        assertTrue(CryptoAlgorithms.forbidden("md5"))
        assertThrows(PlatformException::class.java) { CryptoAlgorithms.requireAcceptableForImport("md5") }
        assertThrows(PlatformException::class.java) { CryptoAlgorithms.requireKnown("rot13") }
        assertTrue(CryptoAlgorithms.byKind("aead").isNotEmpty())
    }

    @Test
    fun fingerprintStable() {
        val key = ByteArray(32) { 4 }
        assertEquals(fingerprint(key), fingerprint(key.copyOf()))
        assertEquals(4, fingerprint(key).split('-').size)
        assertNotEquals(fingerprint(key), fingerprint(ByteArray(32) { 5 }))
    }
}

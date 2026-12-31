package com.rotalex.videostudio.core.engine.segments
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class Sha256Test {
    @Test fun knownVector0() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sha256.hex(""))
    }

    @Test fun knownVector1() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Sha256.hex("abc"))
    }

    @Test fun knownVector2() {
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Sha256.hex("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"),
        )
    }

    @Test fun knownVector3() {
        assertEquals(
            "d7a8fbb307d7809469ca9abcb0082e4f8d5651e46d3cdb762d02d0bf37c9e592",
            Sha256.hex("The quick brown fox jumps over the lazy dog"),
        )
    }

    @Test fun streamingSplit1() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 1)
        hasher.update(data, 1, data.size - 1)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit2() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 2)
        hasher.update(data, 2, data.size - 2)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit3() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 3)
        hasher.update(data, 3, data.size - 3)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit5() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 5)
        hasher.update(data, 5, data.size - 5)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit7() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 7)
        hasher.update(data, 7, data.size - 7)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit13() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 13)
        hasher.update(data, 13, data.size - 13)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit31() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 31)
        hasher.update(data, 31, data.size - 31)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit55() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 55)
        hasher.update(data, 55, data.size - 55)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit56() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 56)
        hasher.update(data, 56, data.size - 56)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit57() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 57)
        hasher.update(data, 57, data.size - 57)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit63() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 63)
        hasher.update(data, 63, data.size - 63)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit64() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 64)
        hasher.update(data, 64, data.size - 64)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit65() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 65)
        hasher.update(data, 65, data.size - 65)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit100() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 100)
        hasher.update(data, 100, data.size - 100)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit127() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 127)
        hasher.update(data, 127, data.size - 127)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit128() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 128)
        hasher.update(data, 128, data.size - 128)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun streamingSplit200() {
        val data = ByteArray(300) { (it * 31 + 7).toByte() }
        val hasher = Sha256.Hasher()
        hasher.update(data, 0, 200)
        hasher.update(data, 200, data.size - 200)
        assertEquals(Sha256.hex(data), hasher.hexDigest())
    }

    @Test fun hexRoundTrip() {
        val bytes = Sha256.digest("videostudio".encodeToByteArray())
        assertArrayEquals(bytes, Sha256.fromHex(Sha256.toHex(bytes)))
        assertTrue(Sha256.isDigestHex(Sha256.toHex(bytes)))
        assertFalse(Sha256.isDigestHex("xyz"))
        assertFalse(Sha256.isDigestHex("abcd"))
    }

    @Test fun fieldFramingIsUnambiguous() {
        val a =
            Sha256
                .Hasher()
                .updateField("ab")
                .updateField("c")
                .hexDigest()
        val b =
            Sha256
                .Hasher()
                .updateField("a")
                .updateField("bc")
                .hexDigest()
        assertNotEquals(a, b)
    }

    @Test fun constantTimeEqualsWorks() {
        assertTrue(Sha256.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 2)))
        assertFalse(Sha256.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 3)))
        assertFalse(Sha256.constantTimeEquals(byteArrayOf(1), byteArrayOf(1, 2)))
    }

    @Test fun hasherIsSingleUse() {
        val hasher = Sha256.Hasher().update("x")
        hasher.digest()
        assertThrows(IllegalStateException::class.java) { hasher.update("y") }
    }

    @Test fun intAndLongEncodingDiffer() {
        assertNotEquals(Sha256.Hasher().updateInt(1).hexDigest(), Sha256.Hasher().updateLong(1L).hexDigest())
    }
}

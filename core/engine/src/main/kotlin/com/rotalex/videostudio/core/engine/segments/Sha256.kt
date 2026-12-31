package com.rotalex.videostudio.core.engine.segments

/**
 * Self-contained SHA-256 (FIPS 180-4) used for CAS keys so segment identity
 * never depends on a provider, a native library, or platform availability.
 * Pure stdlib, deterministic, allocation-light streaming implementation.
 */
public object Sha256 {
    private val K: IntArray =
        intArrayOf(
            0x428a2f98,
            0x71374491,
            0xb5c0fbcf.toInt(),
            0xe9b5dba5.toInt(),
            0x3956c25b,
            0x59f111f1,
            0x923f82a4.toInt(),
            0xab1c5ed5.toInt(),
            0xd807aa98.toInt(),
            0x12835b01,
            0x243185be,
            0x550c7dc3,
            0x72be5d74,
            0x80deb1fe.toInt(),
            0x9bdc06a7.toInt(),
            0xc19bf174.toInt(),
            0xe49b69c1.toInt(),
            0xefbe4786.toInt(),
            0x0fc19dc6,
            0x240ca1cc,
            0x2de92c6f,
            0x4a7484aa,
            0x5cb0a9dc,
            0x76f988da,
            0x983e5152.toInt(),
            0xa831c66d.toInt(),
            0xb00327c8.toInt(),
            0xbf597fc7.toInt(),
            0xc6e00bf3.toInt(),
            0xd5a79147.toInt(),
            0x06ca6351,
            0x14292967,
            0x27b70a85,
            0x2e1b2138,
            0x4d2c6dfc,
            0x53380d13,
            0x650a7354,
            0x766a0abb,
            0x81c2c92e.toInt(),
            0x92722c85.toInt(),
            0xa2bfe8a1.toInt(),
            0xa81a664b.toInt(),
            0xc24b8b70.toInt(),
            0xc76c51a3.toInt(),
            0xd192e819.toInt(),
            0xd6990624.toInt(),
            0xf40e3585.toInt(),
            0x106aa070,
            0x19a4c116,
            0x1e376c08,
            0x2748774c,
            0x34b0bcb5,
            0x391c0cb3,
            0x4ed8aa4a,
            0x5b9cca4f,
            0x682e6ff3,
            0x748f82ee,
            0x78a5636f,
            0x84c87814.toInt(),
            0x8cc70208.toInt(),
            0x90befffa.toInt(),
            0xa4506ceb.toInt(),
            0xbef9a3f7.toInt(),
            0xc67178f2.toInt(),
        )
    private val INITIAL: IntArray =
        intArrayOf(
            0x6a09e667,
            0xbb67ae85.toInt(),
            0x3c6ef372,
            0xa54ff53a.toInt(),
            0x510e527f,
            0x9b05688c.toInt(),
            0x1f83d9ab,
            0x5be0cd19,
        )

    /** Streaming hasher; not thread-safe, one instance per digest. */
    public class Hasher {
        private val state: IntArray = INITIAL.copyOf()
        private val block: ByteArray = ByteArray(64)
        private var blockLength: Int = 0
        private var totalLength: Long = 0L
        private var finished: Boolean = false

        /** Feeds [length] bytes of [data] starting at [offset]. */
        public fun update(
            data: ByteArray,
            offset: Int = 0,
            length: Int = data.size - offset,
        ): Hasher {
            check(!finished) { "hasher already finished" }
            require(offset >= 0 && length >= 0 && offset + length <= data.size) { "range out of bounds" }
            var pos = offset
            var remaining = length
            totalLength += length.toLong()
            if (blockLength > 0) {
                val take = minOf(64 - blockLength, remaining)
                data.copyInto(block, blockLength, pos, pos + take)
                blockLength += take
                pos += take
                remaining -= take
                if (blockLength == 64) {
                    compress(block, 0)
                    blockLength = 0
                }
            }
            while (remaining >= 64) {
                compress(data, pos)
                pos += 64
                remaining -= 64
            }
            if (remaining > 0) {
                data.copyInto(block, 0, pos, pos + remaining)
                blockLength = remaining
            }
            return this
        }

        /** Feeds one byte. */
        public fun update(byte: Byte): Hasher = update(byteArrayOf(byte))

        /** Feeds a UTF-8 string. */
        public fun update(text: String): Hasher = update(text.encodeToByteArray())

        /** Feeds a 32-bit integer big-endian (canonical CAS encoding). */
        public fun updateInt(value: Int): Hasher {
            val b = ByteArray(4)
            for (i in 0 until 4) b[i] = (value ushr (24 - 8 * i)).toByte()
            return update(b)
        }

        /** Feeds a 64-bit integer big-endian (canonical CAS encoding). */
        public fun updateLong(value: Long): Hasher {
            val b = ByteArray(8)
            for (i in 0 until 8) b[i] = (value ushr (56 - 8 * i)).toByte()
            return update(b)
        }

        /** Length-prefixed UTF-8: unambiguous field framing for CAS keys. */
        public fun updateField(text: String): Hasher {
            val bytes = text.encodeToByteArray()
            updateInt(bytes.size)
            return update(bytes)
        }

        /** Length-prefixed bytes: unambiguous field framing for CAS keys. */
        public fun updateField(bytes: ByteArray): Hasher {
            updateInt(bytes.size)
            return update(bytes)
        }

        /** Finalizes and returns the 32-byte digest. Single use. */
        public fun digest(): ByteArray {
            check(!finished) { "hasher already finished" }
            finished = true
            val bitLength = totalLength * 8L
            val padZeros = if (blockLength < 56) 55 - blockLength else 119 - blockLength
            val tail = ByteArray(1 + padZeros + 8)
            tail[0] = 0x80.toByte()
            for (i in 0 until 8) tail[1 + padZeros + i] = (bitLength ushr (56 - 8 * i)).toByte()
            // Feed padding through the block machinery without touching totalLength.
            var pos = 0
            while (pos < tail.size) {
                val take = minOf(64 - blockLength, tail.size - pos)
                tail.copyInto(block, blockLength, pos, pos + take)
                blockLength += take
                pos += take
                if (blockLength == 64) {
                    compress(block, 0)
                    blockLength = 0
                }
            }
            val out = ByteArray(32)
            for (i in 0 until 8) {
                for (j in 0 until 4) {
                    out[i * 4 + j] = (state[i] ushr (24 - 8 * j)).toByte()
                }
            }
            return out
        }

        /** Finalizes and returns lowercase hex. Single use. */
        public fun hexDigest(): String = toHex(digest())

        private fun compress(
            data: ByteArray,
            offset: Int,
        ) {
            val w = IntArray(64)
            for (i in 0 until 16) {
                val o = offset + i * 4
                w[i] = ((data[o].toInt() and 0xff) shl 24) or ((data[o + 1].toInt() and 0xff) shl 16) or
                    ((data[o + 2].toInt() and 0xff) shl 8) or (data[o + 3].toInt() and 0xff)
            }
            for (i in 16 until 64) {
                val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = state[0]
            var b = state[1]
            var c = state[2]
            var d = state[3]
            var e = state[4]
            var f = state[5]
            var g = state[6]
            var h = state[7]
            for (i in 0 until 64) {
                val sum1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                val choice = (e and f) xor (e.inv() and g)
                val temp1 = h + sum1 + choice + K[i] + w[i]
                val sum0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                val majority = (a and b) xor (a and c) xor (b and c)
                val temp2 = sum0 + majority
                h = g
                g = f
                f = e
                e = d + temp1
                d = c
                c = b
                b = a
                a = temp1 + temp2
            }
            state[0] += a
            state[1] += b
            state[2] += c
            state[3] += d
            state[4] += e
            state[5] += f
            state[6] += g
            state[7] += h
        }
    }

    /** One-shot digest of [data]. */
    public fun digest(data: ByteArray): ByteArray = Hasher().update(data).digest()

    /** One-shot lowercase hex digest of [data]. */
    public fun hex(data: ByteArray): String = toHex(digest(data))

    /** One-shot lowercase hex digest of a UTF-8 string. */
    public fun hex(text: String): String = hex(text.encodeToByteArray())

    /** Lowercase hex encoding, no separators. */
    public fun toHex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val sb = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val v = byte.toInt() and 0xff
            sb.append(digits[v ushr 4])
            sb.append(digits[v and 0x0f])
        }
        return sb.toString()
    }

    /** Parses hex (either case); rejects odd length and non-hex input. */
    public fun fromHex(text: String): ByteArray {
        require(text.length % 2 == 0) { "hex length must be even" }
        val out = ByteArray(text.length / 2)
        for (i in out.indices) {
            val hi = hexValue(text[i * 2])
            val lo = hexValue(text[i * 2 + 1])
            require(hi >= 0 && lo >= 0) { "invalid hex at ${i * 2}" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /** True when [text] is exactly 64 lowercase/uppercase hex characters. */
    public fun isDigestHex(text: String): Boolean = text.length == 64 && text.all { hexValue(it) >= 0 }

    /** Constant-time equality for digest comparison. */
    public fun constantTimeEquals(
        a: ByteArray,
        b: ByteArray,
    ): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }

    private fun hexValue(c: Char): Int =
        when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }
}

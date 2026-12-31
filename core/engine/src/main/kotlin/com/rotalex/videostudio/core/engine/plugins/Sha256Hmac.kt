package com.rotalex.videostudio.core.engine.plugins

/**
 * Pure-Kotlin SHA-256 (FIPS 180-4). Implemented here so the plugin trust
 * chain does not depend on platform crypto availability and behaves
 * identically on every target, including Wasm hosts.
 */
public object Sha256 {
    /** Digest size in bytes. */
    public const val DIGEST_BYTES: Int = 32

    private val K: IntArray =
        intArrayOf(
            0x428a2f98,
            0x71374491.toInt(),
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
            0x682e6ff3.toInt(),
            0x748f82ee,
            0x78a5636f,
            0x84c87814.toInt(),
            0x8cc70208.toInt(),
            0x90befffa.toInt(),
            0xa4506ceb.toInt(),
            0xbef9a3f7.toInt(),
            0xc67178f2.toInt(),
        )

    /** Computes the SHA-256 digest of [data]. */
    public fun digest(data: ByteArray): ByteArray {
        val state = State()
        state.update(data)
        return state.finish()
    }

    /** Lowercase hex digest of [data]. */
    public fun hex(data: ByteArray): String = digest(data).toHex()

    /** Streaming SHA-256 state. */
    public class State {
        private var h0 = 0x6a09e667
        private var h1 = 0xbb67ae85.toInt()
        private var h2 = 0x3c6ef372
        private var h3 = 0xa54ff53a.toInt()
        private var h4 = 0x510e527f
        private var h5 = 0x9b05688c.toInt()
        private var h6 = 0x1f83d9ab
        private var h7 = 0x5be0cd19
        private val block = ByteArray(64)
        private var blockLen = 0
        private var totalLen = 0L
        private var finished = false

        /** Feeds [data] into the hash. */
        public fun update(data: ByteArray) {
            check(!finished) { "state already finished" }
            totalLen += data.size
            var offset = 0
            if (blockLen > 0) {
                val take = minOf(64 - blockLen, data.size)
                data.copyInto(block, blockLen, 0, take)
                blockLen += take
                offset += take
                if (blockLen == 64) {
                    compress(block, 0)
                    blockLen = 0
                }
            }
            while (offset + 64 <= data.size) {
                compress(data, offset)
                offset += 64
            }
            if (offset < data.size) {
                data.copyInto(block, 0, offset, data.size)
                blockLen = data.size - offset
            }
        }

        /** Finalizes and returns the 32-byte digest. */
        public fun finish(): ByteArray {
            check(!finished) { "state already finished" }
            finished = true
            val bitLen = totalLen * 8
            val padLen = if (blockLen < 56) 56 - blockLen else 120 - blockLen
            val tail = ByteArray(padLen + 8)
            tail[0] = 0x80.toByte()
            for (i in 0 until 8) {
                tail[padLen + i] = (bitLen ushr (56 - 8 * i)).toByte()
            }
            // Feed padding without counting it in totalLen again.
            var offset = 0
            while (offset < tail.size) {
                val take = minOf(64 - blockLen, tail.size - offset)
                tail.copyInto(block, blockLen, offset, offset + take)
                blockLen += take
                offset += take
                if (blockLen == 64) {
                    compress(block, 0)
                    blockLen = 0
                }
            }
            val out = ByteArray(32)
            writeInt(out, 0, h0)
            writeInt(out, 4, h1)
            writeInt(out, 8, h2)
            writeInt(out, 12, h3)
            writeInt(out, 16, h4)
            writeInt(out, 20, h5)
            writeInt(out, 24, h6)
            writeInt(out, 28, h7)
            return out
        }

        private fun writeInt(
            out: ByteArray,
            offset: Int,
            value: Int,
        ) {
            out[offset] = (value ushr 24).toByte()
            out[offset + 1] = (value ushr 16).toByte()
            out[offset + 2] = (value ushr 8).toByte()
            out[offset + 3] = value.toByte()
        }

        private fun compress(
            data: ByteArray,
            offset: Int,
        ) {
            val w = IntArray(64)
            for (i in 0 until 16) {
                val j = offset + i * 4
                w[i] = ((data[j].toInt() and 0xFF) shl 24) or
                    ((data[j + 1].toInt() and 0xFF) shl 16) or
                    ((data[j + 2].toInt() and 0xFF) shl 8) or
                    (data[j + 3].toInt() and 0xFF)
            }
            for (i in 16 until 64) {
                val s0 = rotr(w[i - 15], 7) xor rotr(w[i - 15], 18) xor (w[i - 15] ushr 3)
                val s1 = rotr(w[i - 2], 17) xor rotr(w[i - 2], 19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4
            var f = h5
            var g = h6
            var h = h7
            for (i in 0 until 64) {
                val s1 = rotr(e, 6) xor rotr(e, 11) xor rotr(e, 25)
                val ch = (e and f) xor (e.inv() and g)
                val temp1 = h + s1 + ch + K[i] + w[i]
                val s0 = rotr(a, 2) xor rotr(a, 13) xor rotr(a, 22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val temp2 = s0 + maj
                h = g
                g = f
                f = e
                e = d + temp1
                d = c
                c = b
                b = a
                a = temp1 + temp2
            }
            h0 += a
            h1 += b
            h2 += c
            h3 += d
            h4 += e
            h5 += f
            h6 += g
            h7 += h
        }

        private fun rotr(
            value: Int,
            bits: Int,
        ): Int = (value ushr bits) or (value shl (32 - bits))
    }
}

/**
 * HMAC-SHA256 (RFC 2104) used as the bundle signature scheme. Keys are
 * publisher secrets held by the store; verification is constant-time.
 */
public object HmacSha256 {
    private const val BLOCK_BYTES: Int = 64

    /** Computes HMAC-SHA256 of [message] under [key]. */
    public fun mac(
        key: ByteArray,
        message: ByteArray,
    ): ByteArray {
        val effectiveKey = if (key.size > BLOCK_BYTES) Sha256.digest(key) else key
        val innerPad = ByteArray(BLOCK_BYTES)
        val outerPad = ByteArray(BLOCK_BYTES)
        for (i in 0 until BLOCK_BYTES) {
            val k = if (i < effectiveKey.size) effectiveKey[i].toInt() else 0
            innerPad[i] = (k xor 0x36).toByte()
            outerPad[i] = (k xor 0x5C).toByte()
        }
        val inner = Sha256.State()
        inner.update(innerPad)
        inner.update(message)
        val outer = Sha256.State()
        outer.update(outerPad)
        outer.update(inner.finish())
        return outer.finish()
    }

    /** Lowercase hex MAC. */
    public fun hex(
        key: ByteArray,
        message: ByteArray,
    ): String = mac(key, message).toHex()

    /** Constant-time verification of [expectedMac] for [message]. */
    public fun verify(
        key: ByteArray,
        message: ByteArray,
        expectedMac: ByteArray,
    ): Boolean = constantTimeEquals(mac(key, message), expectedMac)
}

/** Constant-time byte equality; length mismatch still scans [a]. */
public fun constantTimeEquals(
    a: ByteArray,
    b: ByteArray,
): Boolean {
    var diff = a.size xor b.size
    for (i in a.indices) {
        val other = if (i < b.size) b[i].toInt() else 0
        diff = diff or (a[i].toInt() xor other)
    }
    return diff == 0
}

/** Lowercase hex encoding. */
public fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val out = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        out[i * 2] = digits[v ushr 4]
        out[i * 2 + 1] = digits[v and 0x0F]
    }
    return out.concatToString()
}

/** Decodes lowercase/uppercase hex; null on odd length or bad digits. */
public fun hexToBytes(text: String): ByteArray? {
    if (text.length % 2 != 0) return null
    val out = ByteArray(text.length / 2)
    for (i in out.indices) {
        val hi = hexDigit(text[i * 2]) ?: return null
        val lo = hexDigit(text[i * 2 + 1]) ?: return null
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}

private fun hexDigit(c: Char): Int? =
    when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> null
    }

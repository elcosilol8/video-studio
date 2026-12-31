package com.rotalex.videostudio.core.engine.segments

/**
 * Content-addressed segment identity (idea 54).
 *
 * A segment key hashes everything that can change its encoded bytes: the
 * scene/preset fingerprint, frame range, GOP size, encode profile identity,
 * canvas, frame rate, color description and engine version. Fields are
 * length-prefixed before hashing, so no two distinct field tuples can ever
 * produce the same preimage by concatenation ambiguity.
 */

/** Kind of object stored in the CAS. Prefix keeps namespaces disjoint. */
public enum class CasObjectKind(
    public val prefix: String,
) {
    ENCODED_SEGMENT("seg"),
    DRAFT_SEGMENT("draft"),
    MANIFEST("man"),
    AUDIO_SEGMENT("aud"),
    PROXY_SEGMENT("proxy"),
    MASTER_SEGMENT("master"),
    FRAME_STRIP("strip"),
    SUBTITLE_SEGMENT("sub"),
}

/** Immutable CAS key: kind + SHA-256 hex of the canonical preimage. */
public data class CasKey(
    public val kind: CasObjectKind,
    public val digestHex: String,
) {
    init {
        require(Sha256.isDigestHex(digestHex)) { "digestHex must be 64 hex chars" }
    }

    /** Canonical text form, e.g. `seg:9f2c...`. Safe as a file name stem. */
    public val text: String get() = kind.prefix + ":" + digestHex

    /** Two-level shard path `ab/cd/<digest>` to bound directory fan-out. */
    public fun shardPath(extension: String): String {
        require(extension.isNotBlank() && extension.none { it == '/' || it == '.' }) { "bad extension" }
        return digestHex.substring(0, 2) + "/" + digestHex.substring(2, 4) + "/" + digestHex + "." + extension
    }

    override fun toString(): String = text

    public companion object {
        /** Parses `prefix:hex`; returns null instead of throwing on bad input. */
        public fun parse(text: String): CasKey? {
            val sep = text.indexOf(':')
            if (sep <= 0) return null
            val kind = CasObjectKind.entries.firstOrNull { it.prefix == text.substring(0, sep) } ?: return null
            val hex = text.substring(sep + 1)
            if (!Sha256.isDigestHex(hex)) return null
            return CasKey(kind, hex.lowercase())
        }
    }
}

/** Everything about the canvas/color that changes encoded bytes. */
public data class CanvasIdentity(
    public val width: Int,
    public val height: Int,
    public val frameRate: FrameRate,
    public val pixelFormat: String,
    public val colorPrimaries: Int,
    public val transferCharacteristics: Int,
    public val matrixCoefficients: Int,
    public val fullRange: Boolean,
) {
    init {
        require(width > 0 && height > 0) { "canvas must be positive" }
        require(pixelFormat.isNotBlank()) { "pixelFormat required" }
        require(colorPrimaries in 0..255 && transferCharacteristics in 0..255 && matrixCoefficients in 0..255) {
            "CICP values are bytes"
        }
    }

    /** Pixel count, for bandwidth/estimation reuse. */
    public val pixels: Long get() = width.toLong() * height.toLong()

    /** True for portrait canvases such as 1080x1920 reels. */
    public val isPortrait: Boolean get() = height > width
}

/** Encode-side identity: codec, profile string and rate control. */
public data class EncodeIdentity(
    public val codec: String,
    public val profileFingerprint: String,
    public val gopSize: Int,
    public val bFrames: Int,
    public val rateControl: String,
    public val qualityValue: Int,
) {
    init {
        require(codec.isNotBlank()) { "codec required" }
        require(profileFingerprint.isNotBlank()) { "profileFingerprint required" }
        require(gopSize > 0) { "gopSize must be positive" }
        require(bFrames >= 0) { "bFrames must not be negative" }
        require(rateControl.isNotBlank()) { "rateControl required" }
    }
}

/** Full preimage of one encoded segment key. */
public data class SegmentKeyInputs(
    public val kind: CasObjectKind = CasObjectKind.ENCODED_SEGMENT,
    public val projectFingerprint: String,
    public val sceneFingerprint: String,
    public val range: FrameRange,
    public val canvas: CanvasIdentity,
    public val encode: EncodeIdentity,
    public val engineVersion: String,
    public val audioFingerprint: String = "",
    public val extraFields: Map<String, String> = emptyMap(),
) {
    init {
        require(projectFingerprint.isNotBlank()) { "projectFingerprint required" }
        require(sceneFingerprint.isNotBlank()) { "sceneFingerprint required" }
        require(engineVersion.isNotBlank()) { "engineVersion required" }
        require(encode.gopSize > 0) { "gopSize must be positive" }
    }
}

/** Canonical key derivation. Versioned: bump [KEY_SCHEMA_VERSION] on layout change. */
public object CasKeys {
    /** Preimage layout version; old CAS entries stay addressable under their version. */
    public const val KEY_SCHEMA_VERSION: Int = 1

    /** Derives the CAS key for one segment from its full input identity. */
    public fun segmentKey(inputs: SegmentKeyInputs): CasKey {
        val hasher = Sha256.Hasher()
        hasher.updateField("videostudio-cas")
        hasher.updateInt(KEY_SCHEMA_VERSION)
        hasher.updateField(inputs.kind.prefix)
        hasher.updateField(inputs.projectFingerprint)
        hasher.updateField(inputs.sceneFingerprint)
        hasher.updateLong(inputs.range.startFrame)
        hasher.updateLong(inputs.range.endFrameExclusive)
        hasher.updateInt(inputs.canvas.width)
        hasher.updateInt(inputs.canvas.height)
        hasher.updateInt(inputs.canvas.frameRate.numerator)
        hasher.updateInt(inputs.canvas.frameRate.denominator)
        hasher.updateField(inputs.canvas.pixelFormat)
        hasher.updateInt(inputs.canvas.colorPrimaries)
        hasher.updateInt(inputs.canvas.transferCharacteristics)
        hasher.updateInt(inputs.canvas.matrixCoefficients)
        hasher.updateInt(if (inputs.canvas.fullRange) 1 else 0)
        hasher.updateField(inputs.encode.codec)
        hasher.updateField(inputs.encode.profileFingerprint)
        hasher.updateInt(inputs.encode.gopSize)
        hasher.updateInt(inputs.encode.bFrames)
        hasher.updateField(inputs.encode.rateControl)
        hasher.updateInt(inputs.encode.qualityValue)
        hasher.updateField(inputs.engineVersion)
        hasher.updateField(inputs.audioFingerprint)
        // Extra fields sorted by name: map iteration order never affects identity.
        for ((name, value) in inputs.extraFields.toSortedMap()) {
            hasher.updateField(name)
            hasher.updateField(value)
        }
        return CasKey(inputs.kind, hasher.hexDigest())
    }

    /** Key for raw content bytes (manifests, strips): hash of the bytes themselves. */
    public fun contentKey(
        kind: CasObjectKind,
        bytes: ByteArray,
    ): CasKey {
        val hasher = Sha256.Hasher()
        hasher.updateField("videostudio-cas-content")
        hasher.updateInt(KEY_SCHEMA_VERSION)
        hasher.updateField(kind.prefix)
        hasher.updateField(bytes)
        return CasKey(kind, hasher.hexDigest())
    }

    /** Fingerprint of an arbitrary ordered field list (scene/preset identity). */
    public fun fingerprint(
        domain: String,
        fields: List<String>,
    ): String {
        require(domain.isNotBlank()) { "domain required" }
        val hasher = Sha256.Hasher()
        hasher.updateField(domain)
        hasher.updateInt(fields.size)
        for (field in fields) hasher.updateField(field)
        return hasher.hexDigest()
    }

    /** Fingerprint of named fields, order-insensitive. */
    public fun fingerprint(
        domain: String,
        fields: Map<String, String>,
    ): String {
        require(domain.isNotBlank()) { "domain required" }
        val hasher = Sha256.Hasher()
        hasher.updateField(domain)
        hasher.updateInt(fields.size)
        for ((name, value) in fields.toSortedMap()) {
            hasher.updateField(name)
            hasher.updateField(value)
        }
        return hasher.hexDigest()
    }

    /**
     * Merkle-style root over segment keys: order matters, so the root commits
     * to the exact timeline sequence, not just the set of segments.
     */
    public fun manifestRoot(keys: List<CasKey>): String {
        if (keys.isEmpty()) return Sha256.hex("videostudio-empty-manifest")
        var level: List<ByteArray> = keys.map { Sha256.fromHex(it.digestHex) }
        while (level.size > 1) {
            val next = mutableListOf<ByteArray>()
            var i = 0
            while (i < level.size) {
                val left = level[i]
                val right = if (i + 1 < level.size) level[i + 1] else left
                val hasher = Sha256.Hasher()
                hasher.updateField("videostudio-merkle-node")
                hasher.updateField(left)
                hasher.updateField(right)
                next.add(hasher.digest())
                i += 2
            }
            level = next
        }
        return Sha256.toHex(level[0])
    }

    /** Inclusion proof for [index]: sibling digests from leaf to root. */
    public fun inclusionProof(
        keys: List<CasKey>,
        index: Int,
    ): List<String> {
        require(index in keys.indices) { "index out of bounds" }
        var level: List<ByteArray> = keys.map { Sha256.fromHex(it.digestHex) }
        var cursor = index
        val proof = mutableListOf<String>()
        while (level.size > 1) {
            val sibling = if (cursor % 2 == 0) minOf(cursor + 1, level.size - 1) else cursor - 1
            proof.add(Sha256.toHex(level[sibling]))
            val next = mutableListOf<ByteArray>()
            var i = 0
            while (i < level.size) {
                val left = level[i]
                val right = if (i + 1 < level.size) level[i + 1] else left
                val hasher = Sha256.Hasher()
                hasher.updateField("videostudio-merkle-node")
                hasher.updateField(left)
                hasher.updateField(right)
                next.add(hasher.digest())
                i += 2
            }
            level = next
            cursor /= 2
        }
        return proof
    }

    /** Verifies an inclusion proof produced by [inclusionProof]. */
    public fun verifyInclusion(
        key: CasKey,
        index: Int,
        leafCount: Int,
        proof: List<String>,
        rootHex: String,
    ): Boolean {
        if (leafCount <= 0 || index !in 0 until leafCount) return false
        var node = Sha256.fromHex(key.digestHex)
        var cursor = index
        var levelSize = leafCount
        var proofIndex = 0
        while (levelSize > 1) {
            if (proofIndex >= proof.size) return false
            val siblingHex = proof[proofIndex++]
            if (!Sha256.isDigestHex(siblingHex)) return false
            val sibling = Sha256.fromHex(siblingHex)
            val hasher = Sha256.Hasher()
            hasher.updateField("videostudio-merkle-node")
            if (cursor % 2 == 0) {
                hasher.updateField(node)
                hasher.updateField(sibling)
            } else {
                hasher.updateField(sibling)
                hasher.updateField(node)
            }
            node = hasher.digest()
            cursor /= 2
            levelSize = (levelSize + 1) / 2
        }
        return proofIndex == proof.size && Sha256.constantTimeEquals(node, Sha256.fromHex(rootHex))
    }
}

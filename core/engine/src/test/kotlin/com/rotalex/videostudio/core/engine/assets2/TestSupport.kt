package com.rotalex.videostudio.core.engine.assets2

/** Shared fixtures for the assets2 tests. All times are fixed constants. */
object Fixtures {
    const val NOW: Long = 1_767_225_600_000L // 2026-01-01T00:00:00Z-ish anchor
    const val DAY: Long = DAY_MS

    fun hash(seed: Int): ContentHash = Hashing.sha256OfText("fixture-$seed")

    fun asset(
        id: String = "asset-1",
        name: String = "sunset.mp4",
        kind: MediaKind = MediaKind.VIDEO,
        mime: String = "video/mp4",
        sizeBytes: Long = 50_000_000,
        hashSeed: Int = 1,
        status: AssetStatus = AssetStatus.ACTIVE,
        accountId: String = "acc-1",
        tags: Set<String> = emptySet(),
        durationMs: Long? = 60_000,
        dimensions: Dimensions? = Dimensions.FHD,
        createdAtMs: Long = NOW - 10 * DAY,
        lastAccessedAtMs: Long = NOW - DAY,
        accessCount: Long = 5,
        licenseId: LicenseId? = null,
        parentId: AssetId? = null,
        role: AssetRole = AssetRole.ORIGINAL,
        projectIds: Set<String> = emptySet(),
        pinned: Boolean = false,
        legalHold: Boolean = false,
        ownerId: String = "jessica",
        description: String = "",
    ): AssetRecord =
        AssetRecord(
            id = AssetId(id),
            accountId = accountId,
            name = name,
            kind = kind,
            mime = MimeType.parse(mime)!!,
            sizeBytes = sizeBytes,
            hash = hash(hashSeed),
            status = status,
            ownerId = ownerId,
            description = description,
            tags = tags,
            projectIds = projectIds,
            licenseId = licenseId,
            durationMs = durationMs,
            dimensions = dimensions,
            createdAtMs = createdAtMs,
            updatedAtMs = createdAtMs,
            lastAccessedAtMs = lastAccessedAtMs,
            accessCount = accessCount,
            pinned = pinned,
            legalHold = legalHold,
            parentId = parentId,
            role = role,
        )

    fun videoProbe(
        durationMs: Long = 120_000,
        sizeBytes: Long = 120_000_000,
        dimensions: Dimensions = Dimensions.FHD,
        fps: Rational = Rational.FPS_30,
        videoBitrate: Long = 8_000_000,
        audioBitrate: Long = 128_000,
        codec: String = "h264",
    ): MediaProbe =
        MediaProbe(
            containerFormat = "mp4",
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            overallBitrateBps = videoBitrate + audioBitrate,
            streams =
                listOf(
                    VideoStream(
                        index = 0,
                        codec = codec,
                        dimensions = dimensions,
                        frameRate = fps,
                        bitrateBps = videoBitrate,
                    ),
                    AudioStream(
                        index = 1,
                        codec = "aac",
                        sampleRateHz = 48000,
                        channels = 2,
                        bitrateBps = audioBitrate,
                    ),
                ),
            probedWith = "fixture",
            probedAtMs = NOW,
        )

    fun audioProbe(durationMs: Long = 180_000): MediaProbe =
        MediaProbe(
            containerFormat = "mp3",
            durationMs = durationMs,
            sizeBytes = 4_320_000,
            overallBitrateBps = 192_000,
            streams =
                listOf(
                    AudioStream(
                        index = 0,
                        codec = "mp3",
                        sampleRateHz = 44100,
                        channels = 2,
                        bitrateBps = 192_000,
                    ),
                ),
            probedWith = "fixture",
            probedAtMs = NOW,
        )

    fun imageProbe(dimensions: Dimensions = Dimensions(4000, 3000)): MediaProbe =
        MediaProbe(
            containerFormat = "jpeg",
            durationMs = null,
            sizeBytes = 3_000_000,
            image = ImageInfo(dimensions = dimensions, format = "jpeg"),
            probedWith = "fixture",
            probedAtMs = NOW,
        )

    fun license(
        id: String = "lic-1",
        templateId: String = "cc-by-4.0",
        licensor: String = "Ana Perez",
    ): LicenseRecord =
        LicenseCatalog
            .instantiate(
                templateId = templateId,
                newId = LicenseId(id),
                licensor = licensor,
                attributionName = licensor,
                sourceUrl = "https://example.org/asset",
            ).getOrNull()!!

    /** Minimal valid PNG header bytes. */
    fun pngHeader(): ByteArray =
        byteArrayOf(
            0x89.toByte(),
            0x50,
            0x4E,
            0x47,
            0x0D,
            0x0A,
            0x1A,
            0x0A,
            0,
            0,
            0,
            0x0D,
            0x49,
            0x48,
            0x44,
            0x52,
        )

    /** Minimal MP4 ftyp header bytes. */
    fun mp4Header(brand: String = "isom"): ByteArray {
        val header = ByteArray(24)
        header[3] = 24
        "ftyp".toByteArray(Charsets.US_ASCII).copyInto(header, 4)
        brand.toByteArray(Charsets.US_ASCII).copyInto(header, 8)
        return header
    }

    fun jpegHeader(): ByteArray =
        byteArrayOf(
            0xFF.toByte(),
            0xD8.toByte(),
            0xFF.toByte(),
            0xE0.toByte(),
            0,
            0x10,
        )
}

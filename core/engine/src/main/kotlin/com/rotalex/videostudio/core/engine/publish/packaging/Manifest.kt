package com.rotalex.videostudio.core.engine.publish.packaging

import com.rotalex.videostudio.core.engine.publish.captions.AdaptedCaption
import com.rotalex.videostudio.core.engine.publish.compliance.AssetCredit
import com.rotalex.videostudio.core.engine.publish.compliance.SubtitleTrack
import com.rotalex.videostudio.core.engine.publish.core.StableHash
import com.rotalex.videostudio.core.engine.publish.core.slugify
import com.rotalex.videostudio.core.engine.publish.core.textDigest
import com.rotalex.videostudio.core.engine.publish.platforms.MediaSpec
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import java.security.MessageDigest

/**
 * Publish package: everything one release needs, as one verifiable bundle.
 * The manifest is the contract between production (render, captions, covers,
 * subtitles, credits) and distribution; its checksum makes "what exactly was
 * approved" answerable after the fact.
 */

enum class AssetKind {
    VIDEO,
    COVER,
    SUBTITLES,
    CAPTION_TEXT,
    CREDITS,
    AUDIO,
    THUMBNAIL_VARIANT,
}

data class PackageAsset(
    val id: String,
    val kind: AssetKind,
    val fileName: String,
    val sizeBytes: Long,
    val sha256Hex: String,
    val platform: Platform? = null,
    val language: String? = null,
) {
    init {
        require(id.isNotBlank()) { "asset id must not be blank" }
        require(fileName.isNotBlank()) { "fileName must not be blank" }
        require(sizeBytes >= 0) { "sizeBytes must not be negative" }
        require(sha256Hex.length == 64 && sha256Hex.all { it in "0123456789abcdef" }) {
            "sha256Hex must be 64 lowercase hex characters"
        }
    }
}

object Checksums {
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { byte -> "%02x".format(byte) }

    fun sha256Hex(text: String): String = sha256Hex(text.encodeToByteArray())

    /** Short human-checkable fingerprint for reports and file names. */
    fun fingerprint(text: String): String = StableHash.shortCode(text, 10)

    fun verify(
        bytes: ByteArray,
        expectedSha256Hex: String,
    ): Boolean = sha256Hex(bytes).equals(expectedSha256Hex, ignoreCase = true)
}

/** Cover image specification and grid-safety checks. */
data class CoverSpec(
    val pixelWidth: Int,
    val pixelHeight: Int,
    val fileSizeBytes: Long,
    val format: String,
    val titleText: String,
    val safeZoneRespected: Boolean,
) {
    val aspectIsVertical: Boolean get() = pixelHeight > pixelWidth

    fun issues(): List<String> {
        val problems = mutableListOf<String>()
        if (pixelWidth < 1080 || pixelHeight < 1920) {
            problems += "cover is ${pixelWidth}x$pixelHeight, expected at least 1080x1920"
        }
        if (!aspectIsVertical) problems += "cover is not vertical"
        if (fileSizeBytes > 8_000_000) problems += "cover exceeds 8 MB"
        if (format.lowercase() !in setOf("jpg", "jpeg", "png", "webp")) {
            problems += "unsupported cover format: $format"
        }
        if (titleText.isBlank()) problems += "cover has no title text"
        if (titleText.length > 60) problems += "cover title is longer than 60 characters"
        if (!safeZoneRespected) {
            problems += "cover text intrudes into the grid/UI safe zone"
        }
        return problems
    }
}

/** One release bundle ready for approval. */
data class PublishPackage(
    val packageId: String,
    val videoId: String,
    val accountId: String,
    val media: MediaSpec,
    val captions: Map<Platform, AdaptedCaption>,
    val assets: List<PackageAsset>,
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    val credits: List<AssetCredit> = emptyList(),
    val cover: CoverSpec? = null,
    val createdAtEpochSecond: Long,
) {
    init {
        require(captions.isNotEmpty()) { "a package needs at least one platform caption" }
    }

    val platforms: Set<Platform> get() = captions.keys

    fun asset(
        kind: AssetKind,
        platform: Platform? = null,
    ): PackageAsset? = assets.firstOrNull { it.kind == kind && (platform == null || it.platform == platform) }

    /**
     * Content checksum over everything that affects what gets published.
     * Approving a package approves this checksum; any later edit changes it
     * and invalidates the approval.
     */
    fun contentChecksum(): String {
        val material =
            buildString {
                appendLine(videoId)
                appendLine(accountId)
                appendLine("${media.pixelWidth}x${media.pixelHeight}@${media.durationSeconds}")
                for ((platform, caption) in captions.entries.sortedBy { it.key.id }) {
                    appendLine("${platform.id}:${textDigest(caption.text)}:${caption.title ?: ""}")
                }
                for (asset in assets.sortedBy { it.id }) {
                    appendLine("${asset.id}:${asset.sha256Hex}")
                }
                for (track in subtitleTracks.sortedBy { it.language }) {
                    appendLine("subs:${track.language}:${track.cues.size}")
                }
                appendLine("cover:${cover?.titleText ?: ""}")
            }
        return Checksums.sha256Hex(material)
    }

    /** Structural completeness problems; empty means ready for gates. */
    fun completenessIssues(): List<String> {
        val problems = mutableListOf<String>()
        if (asset(AssetKind.VIDEO) == null) problems += "no video asset"
        for (platform in platforms) {
            val profile =
                com.rotalex.videostudio.core.engine.publish.platforms
                    .PlatformProfiles
                    .of(platform)
            if (profile.supportsCustomCover &&
                cover == null &&
                asset(AssetKind.COVER, platform) == null &&
                asset(AssetKind.COVER) == null
            ) {
                problems += "no cover for ${platform.id}"
            }
        }
        val duplicateIds = assets.groupBy { it.id }.filter { it.value.size > 1 }.keys
        if (duplicateIds.isNotEmpty()) problems += "duplicate asset ids: $duplicateIds"
        val duplicateNames = assets.groupBy { it.fileName }.filter { it.value.size > 1 }.keys
        if (duplicateNames.isNotEmpty()) problems += "duplicate file names: $duplicateNames"
        cover?.let { problems += it.issues() }
        return problems
    }

    /** Manifest as stable text: one asset per line, checksum last. */
    fun manifestText(): String =
        buildString {
            appendLine("package=$packageId")
            appendLine("video=$videoId")
            appendLine("account=$accountId")
            appendLine("created=$createdAtEpochSecond")
            appendLine("platforms=" + platforms.map { it.id }.sorted().joinToString(","))
            for (asset in assets.sortedBy { it.id }) {
                appendLine(
                    "asset=${asset.id} kind=${asset.kind.name.lowercase()} " +
                        "file=${asset.fileName} bytes=${asset.sizeBytes} sha256=${asset.sha256Hex}",
                )
            }
            appendLine("checksum=" + contentChecksum())
        }.trimEnd()
}

object PackageNaming {
    /**
     * Deterministic file naming: date, account, slug, platform, fingerprint.
     * The same package always produces the same names, so re-exports diff
     * cleanly and duplicates are visible.
     */
    fun fileName(
        dateIso: String,
        accountHandle: String,
        title: String,
        platform: Platform?,
        kind: AssetKind,
        extension: String,
    ): String {
        val parts = mutableListOf(dateIso, slugify(accountHandle.removePrefix("@"), 24))
        parts += slugify(title, 40)
        if (platform != null) parts += platform.id.replace('_', '-')
        parts += kind.name.lowercase().replace('_', '-')
        parts += Checksums.fingerprint("$dateIso|$accountHandle|$title|${platform?.id}|$kind")
        return parts.filter { it.isNotBlank() }.joinToString("_") +
            "." + extension.lowercase().removePrefix(".")
    }

    fun isSafeFileName(name: String): Boolean = name.isNotBlank() && name.none { it in "/\\:*?\"<>|" } && !name.startsWith(".")
}

/** Thumbnail/cover variant scoring from measurable image facts. */
data class CoverCandidate(
    val id: String,
    val contrastRatio: Double,
    val textCoverageRatio: Double,
    val facePresent: Boolean,
    val brightnessMean: Double,
    val sharpnessScore: Double,
)

object CoverScorer {
    /**
     * Scores cover candidates for grid legibility: contrast and sharpness
     * dominate, text coverage has a sweet spot (too little is vague, too much
     * is noise at thumbnail size).
     */
    fun score(candidate: CoverCandidate): Double {
        val contrast = (candidate.contrastRatio / 7.0).coerceIn(0.0, 1.0) * 0.35
        val sharpness = candidate.sharpnessScore.coerceIn(0.0, 1.0) * 0.25
        val coverage = coverageScore(candidate.textCoverageRatio) * 0.20
        val brightness = brightnessScore(candidate.brightnessMean) * 0.10
        val face = if (candidate.facePresent) 0.10 else 0.0
        return (contrast + sharpness + coverage + brightness + face).coerceIn(0.0, 1.0)
    }

    fun rank(candidates: List<CoverCandidate>): List<Pair<CoverCandidate, Double>> =
        candidates
            .map { it to score(it) }
            .sortedWith(compareByDescending<Pair<CoverCandidate, Double>> { it.second }.thenBy { it.first.id })

    private fun coverageScore(ratio: Double): Double =
        when {
            ratio <= 0.0 -> 0.0
            ratio < 0.08 -> ratio / 0.08 * 0.7
            ratio <= 0.30 -> 1.0
            ratio <= 0.50 -> 1.0 - (ratio - 0.30) / 0.20 * 0.6
            else -> 0.4
        }

    private fun brightnessScore(mean: Double): Double {
        val distance = kotlin.math.abs(mean - 0.55)
        return (1.0 - distance * 1.6).coerceIn(0.0, 1.0)
    }
}

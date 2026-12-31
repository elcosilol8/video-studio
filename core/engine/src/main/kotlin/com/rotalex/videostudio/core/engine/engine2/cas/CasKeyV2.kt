package com.rotalex.videostudio.core.engine.engine2.cas

import com.rotalex.videostudio.core.engine.engine2.core.CanonicalReader
import com.rotalex.videostudio.core.engine.engine2.core.CanonicalWriter
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.Ids
import com.rotalex.videostudio.core.engine.engine2.core.InvalidInput
import com.rotalex.videostudio.core.engine.engine2.core.LegacyKeyRejected
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.Rational
import com.rotalex.videostudio.core.engine.engine2.core.Validator

/**
 * CAS key v2 — the residue fix for the strict engine.
 *
 * The v1 key identified a rendered chunk only by (preset, params, frames),
 * which silently collided across accounts and across output densities: the
 * same preset rendered for account A at density 1.0 could be served to
 * account B, or a 2.0-density render could satisfy a 1.0 request. V2 makes
 * account and density first-class, mandatory components of the key, plus
 * every other input that can change the bytes:
 *
 *   account, project, density (exact rational), canvas size, frame range,
 *   frame rate (exact rational), color space, alpha mode, preset identity,
 *   parameter digest, asset digest, engine version, encoder profile.
 *
 * There is NO legacy fallback: a v1-shaped key is rejected with a typed
 * error (see LegacyCutover). Serving stale-identity bytes is treated as a
 * correctness bug, not a cache miss.
 */

@JvmInline
value class AccountId(
    val value: String,
) {
    init {
        require(Ids.isSlug(value)) { "invalid account id: $value" }
    }

    override fun toString(): String = value

    companion object {
        fun parse(raw: String): Outcome<AccountId> =
            if (Ids.isSlug(raw)) {
                Outcome.ok(AccountId(raw))
            } else {
                Outcome.err(InvalidInput("account", "'$raw' is not a slug"))
            }
    }
}

@JvmInline
value class ProjectId(
    val value: String,
) {
    init {
        require(Ids.isSlug(value)) { "invalid project id: $value" }
    }

    override fun toString(): String = value

    companion object {
        fun parse(raw: String): Outcome<ProjectId> =
            if (Ids.isSlug(raw)) {
                Outcome.ok(ProjectId(raw))
            } else {
                Outcome.err(InvalidInput("project", "'$raw' is not a slug"))
            }
    }
}

/**
 * Output density as an exact rational (e.g. 3/2 for 1.5x). Float densities
 * are rejected at the boundary because 0.1-style values have no exact binary
 * form and would fragment the cache across producers.
 */
data class Density(
    val scale: Rational,
) : Comparable<Density> {
    init {
        require(scale > Rational.ZERO) { "density must be positive: $scale" }
        require(scale <= MAX) { "density above maximum $MAX: $scale" }
    }

    override fun compareTo(other: Density): Int = scale.compareTo(other.scale)

    /** Pixel size of a logical dimension at this density, rounded half-up, min 1. */
    fun scaleDimension(logical: Int): Int {
        require(logical > 0)
        val scaled = (Rational.of(logical.toLong()) * scale).roundToLong()
        return scaled.coerceAtLeast(1).toInt()
    }

    /** Canonical bucket name used in storage layout, e.g. "d3_2". */
    fun bucket(): String {
        val n = scale.normalized()
        return "d${n.numerator}_${n.denominator}"
    }

    companion object {
        val MAX: Rational = Rational(8, 1)
        val X1 = Density(Rational(1, 1))
        val X2 = Density(Rational(2, 1))
        val X3 = Density(Rational(3, 1))

        fun of(
            numerator: Long,
            denominator: Long,
        ): Density = Density(Rational(numerator, denominator).normalized())

        /** Parse "2", "3/2" or a decimal string with at most 3 places, exactly. */
        fun parse(raw: String): Outcome<Density> {
            val text = raw.trim()
            Rational.parse(text)?.let {
                return runCatching { Outcome.ok(Density(it)) }
                    .getOrElse { e -> Outcome.err(InvalidInput("density", e.message ?: text)) }
            }
            val dot = text.indexOf('.')
            if (dot > 0) {
                val whole = text.substring(0, dot).toLongOrNull()
                val fracText = text.substring(dot + 1)
                val frac = fracText.toLongOrNull()
                if (whole != null && frac != null && fracText.length in 1..3 && whole >= 0) {
                    var denom = 1L
                    repeat(fracText.length) { denom *= 10 }
                    return runCatching { Outcome.ok(Density(Rational(whole * denom + frac, denom).normalized())) }
                        .getOrElse { e -> Outcome.err(InvalidInput("density", e.message ?: text)) }
                }
            }
            return Outcome.err(InvalidInput("density", "cannot parse '$raw' as exact rational"))
        }

        /**
         * Snap an arbitrary requested density to the nearest supported bucket
         * so producers do not fragment the cache with 1.99 vs 2.0. Snapping is
         * explicit and reported; the key always stores the snapped value.
         */
        fun snap(
            requested: Density,
            supported: List<Density>,
        ): Density {
            require(supported.isNotEmpty())
            return supported.minWithOrNull(
                compareBy<Density> { kotlin.math.abs(it.scale.toDouble() - requested.scale.toDouble()) }
                    .thenBy { it.scale },
            )!!
        }
    }
}

enum class ColorSpace(
    val code: String,
) {
    SRGB("srgb"),
    DISPLAY_P3("p3"),
    REC709("709"),
    REC2020("2020"),
    LINEAR_SRGB("linsrgb"),
    ;

    companion object {
        fun fromCode(code: String): ColorSpace? = entries.firstOrNull { it.code == code }
    }
}

enum class AlphaMode(
    val code: String,
) {
    OPAQUE("opaque"),
    PREMULTIPLIED("premul"),
    STRAIGHT("straight"),
    ;

    companion object {
        fun fromCode(code: String): AlphaMode? = entries.firstOrNull { it.code == code }
    }
}

enum class ChunkKind(
    val code: String,
) {
    FRAMES("frames"),
    AUDIO("audio"),
    ENCODED_SEGMENT("segment"),
    THUMBNAIL("thumb"),
    WAVEFORM("wave"),
    SUBTITLE_TRACK("subs"),
    METADATA("meta"),
    ;

    companion object {
        fun fromCode(code: String): ChunkKind? = entries.firstOrNull { it.code == code }
    }
}

/** Canvas in logical units; pixel size derives from density. */
data class Canvas(
    val width: Int,
    val height: Int,
) {
    init {
        require(width in 16..16384) { "canvas width out of range: $width" }
        require(height in 16..16384) { "canvas height out of range: $height" }
    }

    fun pixelWidth(density: Density): Int = density.scaleDimension(width)

    fun pixelHeight(density: Density): Int = density.scaleDimension(height)

    fun pixelCount(density: Density): Long = pixelWidth(density).toLong() * pixelHeight(density)

    val aspect: Rational get() = Rational(width.toLong(), height.toLong()).normalized()
    val isVertical: Boolean get() = height > width
    val isSquare: Boolean get() = width == height

    companion object {
        val VERTICAL_1080 = Canvas(1080, 1920)
        val SQUARE_1080 = Canvas(1080, 1080)
        val HORIZONTAL_1080 = Canvas(1920, 1080)
    }
}

/** Frame rate as exact rational: 30000/1001 stays 30000/1001, never 29.97. */
data class FrameRate(
    val rate: Rational,
) {
    init {
        require(rate > Rational.ZERO) { "frame rate must be positive" }
        require(rate <= Rational(240, 1)) { "frame rate above 240: $rate" }
    }

    /** Exact microseconds of a frame index (floor). */
    fun frameToMicros(frame: Long): Long = (Rational(frame * 1_000_000L, 1) / rate).floorToLong()

    fun microsToFrame(micros: Long): Long = (Rational(micros, 1) * rate / Rational(1_000_000L, 1)).floorToLong()

    fun durationMicros(frames: Long): Long = frameToMicros(frames)

    companion object {
        val FPS_24 = FrameRate(Rational(24, 1))
        val FPS_25 = FrameRate(Rational(25, 1))
        val FPS_30 = FrameRate(Rational(30, 1))
        val FPS_60 = FrameRate(Rational(60, 1))
        val NTSC_29_97 = FrameRate(Rational(30000, 1001))
        val NTSC_23_976 = FrameRate(Rational(24000, 1001))
    }
}

/**
 * Every input that can change rendered bytes. Adding a field here is a key
 * version bump; removing one would reintroduce collisions.
 */
data class CasKeyComponents(
    val account: AccountId,
    val project: ProjectId,
    val kind: ChunkKind,
    val density: Density,
    val canvas: Canvas,
    val frameStart: Long,
    val frameEndExclusive: Long,
    val frameRate: FrameRate,
    val colorSpace: ColorSpace,
    val alpha: AlphaMode,
    val presetId: String,
    val presetVersion: Int,
    val paramsDigest: String,
    val assetsDigest: String,
    val engineVersion: String,
    val encoderProfile: String,
) {
    init {
        require(frameStart >= 0) { "frameStart negative" }
        require(frameEndExclusive > frameStart) { "empty frame range" }
        require(presetVersion >= 1) { "presetVersion must be >= 1" }
        require(Hashing.isHex(paramsDigest, 64)) { "paramsDigest must be sha256 hex" }
        require(Hashing.isHex(assetsDigest, 64)) { "assetsDigest must be sha256 hex" }
        require(Ids.isSlug(presetId)) { "invalid presetId: $presetId" }
        require(Ids.isSlug(encoderProfile)) { "invalid encoderProfile: $encoderProfile" }
        require(engineVersion.isNotBlank()) { "engineVersion blank" }
    }

    val frameCount: Long get() = frameEndExclusive - frameStart

    fun canonical(): String =
        CanonicalWriter()
            .field("v", CasKeyV2.VERSION)
            .field("account", account.value)
            .field("project", project.value)
            .field("kind", kind.code)
            .field("density", density.scale.normalized().toString())
            .field("canvas", "${canvas.width}x${canvas.height}")
            .field("frames", "$frameStart-$frameEndExclusive")
            .field("fps", frameRate.rate.normalized().toString())
            .field("color", colorSpace.code)
            .field("alpha", alpha.code)
            .field("preset", presetId)
            .field("preset_v", presetVersion)
            .field("params", paramsDigest)
            .field("assets", assetsDigest)
            .field("engine", engineVersion)
            .field("encoder", encoderProfile)
            .build()

    fun digest(): String = Hashing.sha256Hex(canonical())

    /** Same render identity at another density: a different key, by design. */
    fun atDensity(other: Density): CasKeyComponents = copy(density = other)

    fun forAccount(other: AccountId): CasKeyComponents = copy(account = other)

    fun withFrameRange(
        start: Long,
        endExclusive: Long,
    ): CasKeyComponents = copy(frameStart = start, frameEndExclusive = endExclusive)
}

/**
 * The key as stored/transported: `cas2/<account>/<density-bucket>/<digest>`
 * plus the full canonical components for audit. The digest is over the
 * canonical components, so tampering with the readable parts is detectable.
 */
data class CasKeyV2(
    val components: CasKeyComponents,
) {
    val digest: String = components.digest()

    fun storagePath(): String = "cas2/${components.account.value}/${components.density.bucket()}/${digest.substring(0, 2)}/$digest"

    fun toTransportString(): String = "cas2:" + components.canonical()

    /** Short human reference for logs; never used for identity. */
    fun shortRef(): String =
        "${components.account.value}/${components.kind.code}/${components.frameStart}-${components.frameEndExclusive}" +
            "@${components.density.scale}#" + digest.substring(0, 8)

    override fun toString(): String = shortRef()

    companion object {
        const val VERSION = 2
        const val TRANSPORT_PREFIX = "cas2:"

        fun of(components: CasKeyComponents): CasKeyV2 = CasKeyV2(components)

        /**
         * Parse a transport string. Anything not exactly v2 is rejected:
         * legacy v1 strings get LegacyKeyRejected, garbage gets InvalidInput.
         * There is deliberately no "best effort" path.
         */
        fun parse(raw: String): Outcome<CasKeyV2> {
            val text = raw.trim()
            if (LegacyKeyDetector.looksLegacy(text)) {
                return Outcome.err(LegacyKeyRejected(text, LegacyKeyDetector.describe(text)))
            }
            if (!text.startsWith(TRANSPORT_PREFIX)) {
                return Outcome.err(InvalidInput("cas_key", "missing '$TRANSPORT_PREFIX' prefix"))
            }
            val parsed =
                CanonicalReader.parse(text.substring(TRANSPORT_PREFIX.length))
                    ?: return Outcome.err(InvalidInput("cas_key", "malformed canonical body"))
            val f = parsed.fields

            fun req(name: String): String? = f[name]
            val version =
                req("v")?.toIntOrNull()
                    ?: return Outcome.err(InvalidInput("cas_key", "missing version"))
            if (version != VERSION) {
                return Outcome.err(LegacyKeyRejected(text, "unsupported key version $version"))
            }
            val account =
                req("account")?.let { AccountId.parse(it).valueOrNull() }
                    ?: return Outcome.err(InvalidInput("cas_key", "bad account"))
            val project =
                req("project")?.let { ProjectId.parse(it).valueOrNull() }
                    ?: return Outcome.err(InvalidInput("cas_key", "bad project"))
            val kind =
                req("kind")?.let { ChunkKind.fromCode(it) }
                    ?: return Outcome.err(InvalidInput("cas_key", "bad kind"))
            val density =
                req("density")?.let { Density.parse(it).valueOrNull() }
                    ?: return Outcome.err(InvalidInput("cas_key", "bad density"))
            val canvasParts = req("canvas")?.split('x')
            val canvas =
                if (canvasParts?.size == 2) {
                    val w = canvasParts[0].toIntOrNull()
                    val h = canvasParts[1].toIntOrNull()
                    if (w != null && h != null) runCatching { Canvas(w, h) }.getOrNull() else null
                } else {
                    null
                }
            canvas ?: return Outcome.err(InvalidInput("cas_key", "bad canvas"))
            val frameParts = req("frames")?.split('-')
            val frameStart = frameParts?.getOrNull(0)?.toLongOrNull()
            val frameEnd = frameParts?.getOrNull(1)?.toLongOrNull()
            if (frameStart == null || frameEnd == null) {
                return Outcome.err(InvalidInput("cas_key", "bad frame range"))
            }
            val fps =
                req("fps")?.let { Rational.parse(it) }?.let { runCatching { FrameRate(it) }.getOrNull() }
                    ?: return Outcome.err(InvalidInput("cas_key", "bad fps"))
            val color =
                req("color")?.let { ColorSpace.fromCode(it) }
                    ?: return Outcome.err(InvalidInput("cas_key", "bad color space"))
            val alpha =
                req("alpha")?.let { AlphaMode.fromCode(it) }
                    ?: return Outcome.err(InvalidInput("cas_key", "bad alpha mode"))
            val preset = req("preset") ?: return Outcome.err(InvalidInput("cas_key", "missing preset"))
            val presetV =
                req("preset_v")?.toIntOrNull()
                    ?: return Outcome.err(InvalidInput("cas_key", "bad preset version"))
            val params = req("params") ?: return Outcome.err(InvalidInput("cas_key", "missing params digest"))
            val assets = req("assets") ?: return Outcome.err(InvalidInput("cas_key", "missing assets digest"))
            val engine = req("engine") ?: return Outcome.err(InvalidInput("cas_key", "missing engine version"))
            val encoder = req("encoder") ?: return Outcome.err(InvalidInput("cas_key", "missing encoder profile"))
            val components =
                runCatching {
                    CasKeyComponents(
                        account,
                        project,
                        kind,
                        density,
                        canvas,
                        frameStart,
                        frameEnd,
                        fps,
                        color,
                        alpha,
                        preset,
                        presetV,
                        params,
                        assets,
                        engine,
                        encoder,
                    )
                }.getOrElse { return Outcome.err(InvalidInput("cas_key", it.message ?: "invalid components")) }
            // Round-trip check: re-encoding must reproduce the input exactly,
            // which rejects non-canonical spellings (e.g. density 2/2).
            val key = CasKeyV2(components)
            if (key.toTransportString() != text) {
                return Outcome.err(InvalidInput("cas_key", "non-canonical encoding"))
            }
            return Outcome.ok(key)
        }
    }
}

/**
 * Recognizes v1-shaped keys so they can be rejected (and audited) instead of
 * silently served. V1 forms seen in the strict-engine residues:
 *  - "cas1:..." transport strings
 *  - "preset/params/frames" slash paths without account or density
 *  - bare 64-hex digests with no identity envelope
 */
object LegacyKeyDetector {
    fun looksLegacy(raw: String): Boolean {
        val text = raw.trim()
        if (text.startsWith("cas1:") || text.startsWith("cas0:") || text.startsWith("v1:")) return true
        if (Hashing.isHex(text, 64)) return true
        if (!text.startsWith(CasKeyV2.TRANSPORT_PREFIX) && text.contains('/') && !text.contains('=')) return true
        return false
    }

    fun describe(raw: String): String {
        val text = raw.trim()
        return when {
            text.startsWith("cas1:") || text.startsWith("cas0:") -> "v1 transport string without account/density"
            text.startsWith("v1:") -> "v1 prefixed key without account/density"
            Hashing.isHex(text, 64) -> "bare digest without identity envelope"
            text.contains('/') -> "slash path key without account/density"
            else -> "unrecognized legacy shape"
        }
    }
}

/** Builder that forces account and density to be supplied explicitly. */
class CasKeyBuilder {
    private var account: AccountId? = null
    private var project: ProjectId? = null
    private var kind: ChunkKind = ChunkKind.FRAMES
    private var density: Density? = null
    private var canvas: Canvas = Canvas.VERTICAL_1080
    private var frameStart: Long = 0
    private var frameEnd: Long = 0
    private var frameRate: FrameRate = FrameRate.FPS_30
    private var colorSpace: ColorSpace = ColorSpace.SRGB
    private var alpha: AlphaMode = AlphaMode.OPAQUE
    private var presetId: String = ""
    private var presetVersion: Int = 1
    private var paramsDigest: String = ""
    private var assetsDigest: String = Hashing.sha256Hex("")
    private var engineVersion: String = ""
    private var encoderProfile: String = "h264-default"

    fun account(v: AccountId) = apply { account = v }

    fun project(v: ProjectId) = apply { project = v }

    fun kind(v: ChunkKind) = apply { kind = v }

    fun density(v: Density) = apply { density = v }

    fun canvas(v: Canvas) = apply { canvas = v }

    fun frames(
        start: Long,
        endExclusive: Long,
    ) = apply {
        frameStart = start
        frameEnd = endExclusive
    }

    fun frameRate(v: FrameRate) = apply { frameRate = v }

    fun colorSpace(v: ColorSpace) = apply { colorSpace = v }

    fun alpha(v: AlphaMode) = apply { alpha = v }

    fun preset(
        id: String,
        version: Int,
    ) = apply {
        presetId = id
        presetVersion = version
    }

    fun paramsDigest(v: String) = apply { paramsDigest = v }

    fun assetsDigest(v: String) = apply { assetsDigest = v }

    fun engineVersion(v: String) = apply { engineVersion = v }

    fun encoderProfile(v: String) = apply { encoderProfile = v }

    fun build(): Outcome<CasKeyV2> {
        val v =
            Validator()
                .check(account != null, "account is mandatory in key v2")
                .check(project != null, "project is mandatory in key v2")
                .check(density != null, "density is mandatory in key v2")
                .check(frameEnd > frameStart, "frame range must be non-empty")
                .checkNonBlank("presetId", presetId)
                .checkNonBlank("engineVersion", engineVersion)
                .check(Hashing.isHex(paramsDigest, 64), "paramsDigest must be sha256 hex")
        return v.outcome {
            CasKeyV2(
                CasKeyComponents(
                    account!!,
                    project!!,
                    kind,
                    density!!,
                    canvas,
                    frameStart,
                    frameEnd,
                    frameRate,
                    colorSpace,
                    alpha,
                    presetId,
                    presetVersion,
                    paramsDigest,
                    assetsDigest,
                    engineVersion,
                    encoderProfile,
                ),
            )
        }
    }
}

/** Digest helpers for parameter/asset identity, canonical by construction. */
object IdentityDigests {
    /** Order-independent digest of string parameters. */
    fun paramsDigest(params: Map<String, String>): String {
        val w = CanonicalWriter()
        params.toSortedMap().entries.forEachIndexed { i, (k, v) ->
            w.field("pk_$i", k).field("pv_$i", v)
        }
        w.field("n", params.size)
        return w.digestHex()
    }

    /** Digest of an ordered asset list (order matters: z-order changes bytes). */
    fun assetsDigest(assetDigests: List<String>): String {
        require(assetDigests.all { Hashing.isHex(it, 64) }) { "asset digests must be sha256 hex" }
        return CanonicalWriter().list("asset", assetDigests).digestHex()
    }
}

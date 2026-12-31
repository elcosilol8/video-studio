package com.rotalex.videostudio.core.engine.scene.ir

/**
 * Identificadores y tiempo del IR (idea 80).
 *
 * Todo el motor trabaja en frames enteros: el tiempo en segundos es una
 * vista derivada ([Fps]), nunca la fuente de verdad. Eso hace la
 * evaluación determinista y el hash de contenido estable entre máquinas.
 */

@JvmInline
value class NodeId(
    val value: String,
) : Comparable<NodeId> {
    init {
        require(value.isNotBlank()) { "NodeId vacío" }
    }

    override fun compareTo(other: NodeId): Int = value.compareTo(other.value)

    override fun toString(): String = value
}

@JvmInline
value class CompId(
    val value: String,
) {
    init {
        require(value.isNotBlank()) { "CompId vacío" }
    }

    override fun toString(): String = value
}

@JvmInline
value class LayerId(
    val value: String,
) : Comparable<LayerId> {
    init {
        require(value.isNotBlank()) { "LayerId vacío" }
    }

    override fun compareTo(other: LayerId): Int = value.compareTo(other.value)

    override fun toString(): String = value
}

@JvmInline
value class TrackId(
    val value: String,
) {
    init {
        require(value.isNotBlank()) { "TrackId vacío" }
    }

    override fun toString(): String = value
}

@JvmInline
value class CueId(
    val value: String,
) {
    init {
        require(value.isNotBlank()) { "CueId vacío" }
    }

    override fun toString(): String = value
}

/** Nombre de puerto dentro de un nodo, p. ej. "in", "base", "over", "matte". */
@JvmInline
value class PortName(
    val value: String,
) : Comparable<PortName> {
    init {
        require(value.matches(PORT_NAME_REGEX)) { "nombre de puerto inválido: '$value'" }
    }

    override fun compareTo(other: PortName): Int = value.compareTo(other.value)

    override fun toString(): String = value

    companion object {
        val PORT_NAME_REGEX = Regex("[a-zA-Z][a-zA-Z0-9_]*")
        val IN = PortName("in")
        val OUT = PortName("out")
        val BASE = PortName("base")
        val OVER = PortName("over")
        val MATTE = PortName("matte")
    }
}

/** Frame absoluto dentro de una composición. Puede ser negativo en pre-roll. */
@JvmInline
value class Frame(
    val index: Int,
) : Comparable<Frame> {
    operator fun plus(frames: Int): Frame = Frame(index + frames)

    operator fun minus(frames: Int): Frame = Frame(index - frames)

    operator fun minus(other: Frame): Int = index - other.index

    override fun compareTo(other: Frame): Int = index.compareTo(other.index)

    override fun toString(): String = "f$index"

    companion object {
        val ZERO = Frame(0)
    }
}

/** Rango de frames semiabierto [start, endExclusive). */
data class FrameRange(
    val start: Frame,
    val endExclusive: Frame,
) {
    init {
        require(endExclusive >= start) { "rango invertido: $start..$endExclusive" }
    }

    val length: Int get() = endExclusive - start
    val isEmpty: Boolean get() = length == 0
    val last: Frame? get() = if (isEmpty) null else endExclusive - 1

    operator fun contains(frame: Frame): Boolean = frame >= start && frame < endExclusive

    fun overlaps(other: FrameRange): Boolean = start < other.endExclusive && other.start < endExclusive

    fun intersect(other: FrameRange): FrameRange? {
        val s = maxOf(start, other.start)
        val e = minOf(endExclusive, other.endExclusive)
        return if (e > s) FrameRange(s, e) else null
    }

    fun shift(frames: Int): FrameRange = FrameRange(start + frames, endExclusive + frames)

    fun clamp(frame: Frame): Frame =
        when {
            isEmpty -> start
            frame < start -> start
            frame >= endExclusive -> endExclusive - 1
            else -> frame
        }

    /** Frames del rango como secuencia perezosa (no materializa rangos largos). */
    fun frames(): Sequence<Frame> =
        generateSequence(start) { if (it + 1 < endExclusive) it + 1 else null }
            .take(length)

    companion object {
        fun of(
            start: Int,
            length: Int,
        ): FrameRange {
            require(length >= 0) { "longitud negativa: $length" }
            return FrameRange(Frame(start), Frame(start + length))
        }

        fun inclusive(
            start: Int,
            endInclusive: Int,
        ): FrameRange = FrameRange(Frame(start), Frame(endInclusive + 1))
    }
}

/**
 * Frames por segundo como racional exacto (30000/1001 para 29.97, etc.).
 * Evita deriva de punto flotante al convertir frame <-> segundos/audio.
 */
data class Fps(
    val numerator: Int,
    val denominator: Int = 1,
) {
    init {
        require(numerator > 0 && denominator > 0) { "fps inválido: $numerator/$denominator" }
    }

    val asDouble: Double get() = numerator.toDouble() / denominator.toDouble()
    val frameDurationSeconds: Double get() = denominator.toDouble() / numerator.toDouble()

    fun frameToSeconds(frame: Frame): Double = frame.index * frameDurationSeconds

    /** Redondeo al frame más cercano; los empates van hacia +infinito. */
    fun secondsToFrame(seconds: Double): Frame = Frame(kotlin.math.floor(seconds * asDouble + 0.5).toInt())

    /** Muestra de audio exacta (racional) del inicio de un frame. */
    fun frameToSample(
        frame: Frame,
        sampleRate: Int,
    ): Long {
        require(sampleRate > 0) { "sampleRate inválido: $sampleRate" }
        // index * sampleRate * denominator / numerator, redondeo al más cercano.
        val num = frame.index.toLong() * sampleRate.toLong() * denominator.toLong()
        val den = numerator.toLong()
        return if (num >= 0) (num + den / 2) / den else -((-num + den / 2) / den)
    }

    fun durationSeconds(frames: Int): Double = frames * frameDurationSeconds

    override fun toString(): String = if (denominator == 1) "$numerator fps" else "$numerator/$denominator fps"

    companion object {
        val FPS_24 = Fps(24)
        val FPS_25 = Fps(25)
        val FPS_30 = Fps(30)
        val FPS_50 = Fps(50)
        val FPS_60 = Fps(60)
        val FPS_23_976 = Fps(24000, 1001)
        val FPS_29_97 = Fps(30000, 1001)
        val FPS_59_94 = Fps(60000, 1001)
    }
}

/** Resolución de salida de una composición. */
data class Size(
    val width: Int,
    val height: Int,
) {
    init {
        require(width > 0 && height > 0) { "tamaño inválido: ${width}x$height" }
    }

    val aspect: Double get() = width.toDouble() / height.toDouble()
    val pixels: Long get() = width.toLong() * height.toLong()

    override fun toString(): String = "${width}x$height"

    companion object {
        val VERTICAL_1080x1920 = Size(1080, 1920)
        val SQUARE_1080 = Size(1080, 1080)
        val HD_1920x1080 = Size(1920, 1080)
    }
}

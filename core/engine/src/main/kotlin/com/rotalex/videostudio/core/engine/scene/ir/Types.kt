package com.rotalex.videostudio.core.engine.scene.ir

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Sistema de tipos de puerto del IR.
 *
 * Reglas de compatibilidad (sin conversiones implícitas silenciosas):
 *  - un puerto acepta exactamente su tipo, salvo las coerciones declaradas
 *    en [PortType.coercibleTo]: MASK -> IMAGE (máscara como alfa visual) y
 *    SCALAR -> VEC2 (broadcast). Todo lo demás es error de compilación.
 *  - ANY solo existe para puertos de inspección/debug; nunca en producción.
 */
enum class PortType(
    val channels: Int,
    val isImageLike: Boolean,
) {
    IMAGE(4, true), // RGBA lineal F16 en producción; referencia opaca en el IR
    MASK(1, true), // alfa/cobertura, un canal
    AUDIO(2, false), // bloque estéreo por frame
    SCALAR(1, false),
    VEC2(2, false),
    VEC3(3, false),
    COLOR(4, false), // RGBA lineal, componentes sin clamp en el IR
    TRANSFORM(6, false), // afín 2D: a b c d tx ty
    TEXT(0, false),
    BOOL(1, false),
    POSE(0, false), // esqueleto/pose de personaje (rig)
    ANY(0, false),
    ;

    /** ¿Un valor de este tipo puede alimentar un puerto que espera [target]? */
    fun coercibleTo(target: PortType): Boolean =
        when {
            this == target -> true
            target == ANY -> true
            this == MASK && target == IMAGE -> true
            this == SCALAR && target == VEC2 -> true
            this == SCALAR && target == COLOR -> true
            else -> false
        }

    /** Nombre canónico para hash/diagnósticos. */
    val canonical: String get() = name.lowercase()
}

/** Valor tipado que viaja por un puerto o vive en un parámetro. */
sealed interface Value {
    val type: PortType

    fun canonical(): String

    data class Scalar(
        val x: Double,
    ) : Value {
        override val type get() = PortType.SCALAR

        override fun canonical(): String = "s(${fmt(x)})"
    }

    data class Vec2(
        val x: Double,
        val y: Double,
    ) : Value {
        override val type get() = PortType.VEC2

        operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)

        operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)

        operator fun times(k: Double) = Vec2(x * k, y * k)

        fun length(): Double = sqrt(x * x + y * y)

        fun normalized(): Vec2 {
            val l = length()
            return if (l == 0.0) ZERO else Vec2(x / l, y / l)
        }

        fun dot(o: Vec2): Double = x * o.x + y * o.y

        override fun canonical(): String = "v2(${fmt(x)},${fmt(y)})"

        companion object {
            val ZERO = Vec2(0.0, 0.0)
            val ONE = Vec2(1.0, 1.0)
        }
    }

    data class Vec3(
        val x: Double,
        val y: Double,
        val z: Double,
    ) : Value {
        override val type get() = PortType.VEC3

        operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)

        operator fun times(k: Double) = Vec3(x * k, y * k, z * k)

        override fun canonical(): String = "v3(${fmt(x)},${fmt(y)},${fmt(z)})"

        companion object {
            val ZERO = Vec3(0.0, 0.0, 0.0)
        }
    }

    /** Color RGBA en lineal (sin clamp: valores >1 son HDR válido). */
    data class Color(
        val r: Double,
        val g: Double,
        val b: Double,
        val a: Double = 1.0,
    ) : Value {
        override val type get() = PortType.COLOR

        operator fun plus(o: Color) = Color(r + o.r, g + o.g, b + o.b, a + o.a)

        operator fun times(k: Double) = Color(r * k, g * k, b * k, a * k)

        fun clamped(): Color =
            Color(
                r.coerceIn(0.0, 1.0),
                g.coerceIn(0.0, 1.0),
                b.coerceIn(0.0, 1.0),
                a.coerceIn(0.0, 1.0),
            )

        fun luminance(): Double = 0.2126 * r + 0.7152 * g + 0.0722 * b

        override fun canonical(): String = "c(${fmt(r)},${fmt(g)},${fmt(b)},${fmt(a)})"

        companion object {
            val BLACK = Color(0.0, 0.0, 0.0, 1.0)
            val WHITE = Color(1.0, 1.0, 1.0, 1.0)
            val TRANSPARENT = Color(0.0, 0.0, 0.0, 0.0)

            /** sRGB 0xRRGGBB -> lineal (IEC 61966-2-1). */
            fun fromSrgbHex(
                hex: Int,
                alpha: Double = 1.0,
            ): Color {
                fun lin(c8: Int): Double {
                    val c = c8 / 255.0
                    return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
                }
                return Color(lin(hex shr 16 and 0xFF), lin(hex shr 8 and 0xFF), lin(hex and 0xFF), alpha)
            }
        }
    }

    /**
     * Transform afín 2D: [a c tx; b d ty]. Composición: `this * other`
     * aplica primero [other] y después `this` (convención columna-vector).
     */
    data class Transform(
        val a: Double,
        val b: Double,
        val c: Double,
        val d: Double,
        val tx: Double,
        val ty: Double,
    ) : Value {
        override val type get() = PortType.TRANSFORM

        operator fun times(o: Transform): Transform =
            Transform(
                a = a * o.a + c * o.b,
                b = b * o.a + d * o.b,
                c = a * o.c + c * o.d,
                d = b * o.c + d * o.d,
                tx = a * o.tx + c * o.ty + tx,
                ty = b * o.tx + d * o.ty + ty,
            )

        fun apply(p: Vec2): Vec2 = Vec2(a * p.x + c * p.y + tx, b * p.x + d * p.y + ty)

        val determinant: Double get() = a * d - b * c
        val isInvertible: Boolean get() = abs(determinant) > 1e-12

        fun inverse(): Transform? {
            val det = determinant
            if (abs(det) <= 1e-12) return null
            val inv = 1.0 / det
            return Transform(
                a = d * inv,
                b = -b * inv,
                c = -c * inv,
                d = a * inv,
                tx = (c * ty - d * tx) * inv,
                ty = (b * tx - a * ty) * inv,
            )
        }

        override fun canonical(): String = "t(${fmt(a)},${fmt(b)},${fmt(c)},${fmt(d)},${fmt(tx)},${fmt(ty)})"

        companion object {
            val IDENTITY = Transform(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

            fun translate(
                x: Double,
                y: Double,
            ) = Transform(1.0, 0.0, 0.0, 1.0, x, y)

            fun scale(
                sx: Double,
                sy: Double = sx,
            ) = Transform(sx, 0.0, 0.0, sy, 0.0, 0.0)

            fun rotate(radians: Double): Transform {
                val cos = kotlin.math.cos(radians)
                val sin = kotlin.math.sin(radians)
                return Transform(cos, sin, -sin, cos, 0.0, 0.0)
            }

            /** TRS: traslación * rotación * escala (escala en espacio local). */
            fun trs(
                tx: Double,
                ty: Double,
                rotationRad: Double,
                sx: Double,
                sy: Double,
            ): Transform = translate(tx, ty) * rotate(rotationRad) * scale(sx, sy)
        }
    }

    data class Text(
        val s: String,
    ) : Value {
        override val type get() = PortType.TEXT

        override fun canonical(): String = "txt(${s.length}:${escape(s)})"
    }

    data class Bool(
        val b: Boolean,
    ) : Value {
        override val type get() = PortType.BOOL

        override fun canonical(): String = "b($b)"
    }

    /** Referencia opaca a imagen producida por otro nodo/asset (no píxeles). */
    data class ImageRef(
        val assetId: String,
        val size: Size,
    ) : Value {
        override val type get() = PortType.IMAGE

        override fun canonical(): String = "img($assetId,${size.width}x${size.height})"
    }

    data class MaskRef(
        val assetId: String,
        val size: Size,
    ) : Value {
        override val type get() = PortType.MASK

        override fun canonical(): String = "mask($assetId,${size.width}x${size.height})"
    }

    data class AudioRef(
        val assetId: String,
        val sampleRate: Int,
        val channels: Int = 2,
    ) : Value {
        override val type get() = PortType.AUDIO

        override fun canonical(): String = "aud($assetId,$sampleRate,$channels)"
    }

    /** Pose: ángulos por hueso (radianes), orden = orden del rig. */
    class Pose(
        val boneNames: List<String>,
        val angles: DoubleArray,
    ) : Value {
        init {
            require(boneNames.size == angles.size) { "pose: huesos != ángulos" }
        }

        override val type get() = PortType.POSE

        fun angle(bone: String): Double? {
            val i = boneNames.indexOf(bone)
            return if (i >= 0) angles[i] else null
        }

        override fun canonical(): String = "pose(" + boneNames.indices.joinToString(",") { "${boneNames[it]}=${fmt(angles[it])}" } + ")"

        override fun equals(other: Any?): Boolean = other is Pose && boneNames == other.boneNames && angles.contentEquals(other.angles)

        override fun hashCode(): Int = 31 * boneNames.hashCode() + angles.contentHashCode()

        override fun toString(): String = canonical()
    }

    companion object {
        /** Formato numérico canónico: estable entre JVMs, sin -0.0 ni notación científica corta. */
        fun fmt(x: Double): String =
            when {
                x.isNaN() -> "NaN"
                x.isInfinite() -> if (x > 0) "Inf" else "-Inf"
                x == 0.0 -> "0"
                else -> {
                    // 17 dígitos significativos garantizan round-trip exacto.
                    val s = String.format(java.util.Locale.ROOT, "%.17g", x)
                    s.trimEnd('0').trimEnd('.')
                }
            }

        fun escape(s: String): String =
            buildString(s.length) {
                for (ch in s) {
                    when (ch) {
                        '\\' -> append("\\\\")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\t' -> append("\\t")
                        else -> append(ch)
                    }
                }
            }
    }
}

/** Interpolación lineal por tipo; null si el tipo no es interpolable (texto, refs). */
fun lerpValue(
    a: Value,
    b: Value,
    t: Double,
): Value? {
    if (a.type != b.type) return null
    val u = 1.0 - t
    return when {
        a is Value.Scalar && b is Value.Scalar -> Value.Scalar(a.x * u + b.x * t)
        a is Value.Vec2 && b is Value.Vec2 -> Value.Vec2(a.x * u + b.x * t, a.y * u + b.y * t)
        a is Value.Vec3 && b is Value.Vec3 ->
            Value.Vec3(a.x * u + b.x * t, a.y * u + b.y * t, a.z * u + b.z * t)
        a is Value.Color && b is Value.Color ->
            Value.Color(a.r * u + b.r * t, a.g * u + b.g * t, a.b * u + b.b * t, a.a * u + b.a * t)
        a is Value.Transform && b is Value.Transform ->
            Value.Transform(
                a.a * u + b.a * t,
                a.b * u + b.b * t,
                a.c * u + b.c * t,
                a.d * u + b.d * t,
                a.tx * u + b.tx * t,
                a.ty * u + b.ty * t,
            )
        a is Value.Pose && b is Value.Pose && a.boneNames == b.boneNames ->
            Value.Pose(
                a.boneNames,
                DoubleArray(a.angles.size) { a.angles[it] * u + b.angles[it] * t },
            )
        else -> null
    }
}

/** ¿El tipo admite keyframes interpolados (vs. hold)? */
fun PortType.isInterpolable(): Boolean =
    when (this) {
        PortType.SCALAR, PortType.VEC2, PortType.VEC3,
        PortType.COLOR, PortType.TRANSFORM, PortType.POSE,
        -> true
        else -> false
    }

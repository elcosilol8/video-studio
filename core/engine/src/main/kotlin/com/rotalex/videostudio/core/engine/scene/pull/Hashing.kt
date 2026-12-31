package com.rotalex.videostudio.core.engine.scene.pull

import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Hash de contenido canónico para claves CAS.
 *
 * Reglas que evitan colisiones tontas entre claves distintas:
 *  - cada campo lleva prefijo de longitud o tamaño fijo (nada de concatenar
 *    strings con separadores que un parámetro pueda falsificar);
 *  - los mapas se ordenan por clave (el orden de inserción no cambia la clave);
 *  - Double se codifica por bits crudos, con -0.0 normalizado a 0.0 y NaN
 *    canonicalizado, para que valores iguales den la misma clave.
 */
class HashBuilder {
    private val digest: MessageDigest = MessageDigest.getInstance("SHA-256")
    private val scratch = ByteBuffer.allocate(8)

    private fun raw(bytes: ByteArray): HashBuilder {
        digest.update(bytes)
        return this
    }

    fun int(v: Int): HashBuilder {
        scratch.clear()
        scratch.putInt(v)
        scratch.flip()
        val b = ByteArray(4)
        scratch.get(b)
        return raw(b)
    }

    fun long(v: Long): HashBuilder {
        scratch.clear()
        scratch.putLong(v)
        scratch.flip()
        val b = ByteArray(8)
        scratch.get(b)
        return raw(b)
    }

    fun double(v: Double): HashBuilder {
        val canonical =
            when {
                v.isNaN() -> Double.NaN
                v == 0.0 -> 0.0 // -0.0 y 0.0 son el mismo parámetro
                else -> v
            }
        return long(canonical.toRawBits())
    }

    fun bool(v: Boolean): HashBuilder = int(if (v) 1 else 0)

    fun string(s: String): HashBuilder {
        val bytes = s.toByteArray(Charsets.UTF_8)
        int(bytes.size)
        return raw(bytes)
    }

    fun bytes(b: ByteArray): HashBuilder {
        int(b.size)
        return raw(b)
    }

    fun roi(r: Roi): HashBuilder = int(r.x).int(r.y).int(r.w).int(r.h)

    /** Mapa ordenado por clave: {a=1,b=2} y {b=2,a=1} hashean igual. */
    fun stringMap(m: Map<String, String>): HashBuilder {
        int(m.size)
        for ((k, v) in m.toSortedMap()) {
            string(k)
            string(v)
        }
        return this
    }

    fun build(): String = digest.digest().joinToString("") { "%02x".format(it) }
}

fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Hash de píxeles: dimensiones + ARGB en orden de filas, big-endian. */
fun hashImage(img: ImageBuffer): String {
    val h = HashBuilder().string("image-v1").int(img.w).int(img.h)
    // En bloques para no materializar una copia gigante de la imagen.
    val block = ByteBuffer.allocate(8192)
    for (px in img.argb) {
        if (block.remaining() < 4) {
            h.bytes(block.array().copyOf(block.position()))
            block.clear()
        }
        block.putInt(px)
    }
    if (block.position() > 0) h.bytes(block.array().copyOf(block.position()))
    return h.build()
}

/**
 * Contexto de evaluación que FORMA PARTE de la clave CAS.
 *
 * El prototipo original omitía account/density (residuo R1): dos cuentas o dos
 * densidades compartían entradas y se servían píxeles ajenos. Acá todo lo que
 * puede cambiar el resultado sin cambiar el grafo va en la clave.
 */
data class EvalContext(
    val accountId: String,
    val density: Double = 1.0,
    val colorSpace: String = "sRGB",
    val engineVersion: Int = 1,
) {
    init {
        require(accountId.isNotBlank()) { "accountId vacío: la clave CAS quedaría compartida" }
        require(density > 0.0 && density.isFinite()) { "density inválida: $density" }
    }

    fun writeTo(h: HashBuilder): HashBuilder =
        h
            .string("ctx-v1")
            .string(accountId)
            .double(density)
            .string(colorSpace)
            .int(engineVersion)
}

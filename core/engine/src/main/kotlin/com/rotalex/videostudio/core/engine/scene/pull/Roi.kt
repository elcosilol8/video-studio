package com.rotalex.videostudio.core.engine.scene.pull

import kotlin.math.max
import kotlin.math.min

/**
 * Idea 81 (expandida) — región de interés en píxeles de canvas.
 *
 * Invariantes: `w,h >= 0`; una ROI vacía (área 0) es válida y no produce tiles.
 * Las coordenadas pueden ser negativas (una ROI expandida por halo puede salir
 * del canvas); [clampTo] la recorta contra un límite explícito.
 */
data class Roi(
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
) {
    init {
        require(w >= 0 && h >= 0) { "ROI con tamaño negativo: ${w}x$h" }
    }

    val right: Int get() = x + w
    val bottom: Int get() = y + h
    val area: Long get() = w.toLong() * h.toLong()
    val isEmpty: Boolean get() = w == 0 || h == 0

    fun contains(
        px: Int,
        py: Int,
    ): Boolean = px in x until right && py in y until bottom

    fun contains(o: Roi): Boolean = o.isEmpty || (o.x >= x && o.y >= y && o.right <= right && o.bottom <= bottom)

    /** Intersección; ROI vacía en el origen de la intersección si no se tocan. */
    fun intersect(o: Roi): Roi {
        val nx = max(x, o.x)
        val ny = max(y, o.y)
        val nr = min(right, o.right)
        val nb = min(bottom, o.bottom)
        return if (nr <= nx || nb <= ny) Roi(nx, ny, 0, 0) else Roi(nx, ny, nr - nx, nb - ny)
    }

    fun intersects(o: Roi): Boolean = !intersect(o).isEmpty

    /** Caja envolvente mínima de ambas (aunque no se toquen). */
    fun union(o: Roi): Roi {
        if (isEmpty) return o
        if (o.isEmpty) return this
        val nx = min(x, o.x)
        val ny = min(y, o.y)
        return Roi(nx, ny, max(right, o.right) - nx, max(bottom, o.bottom) - ny)
    }

    fun expand(margin: Int): Roi {
        require(margin >= 0) { "margen negativo: $margin" }
        return Roi(x - margin, y - margin, w + 2 * margin, h + 2 * margin)
    }

    fun expand(
        left: Int,
        top: Int,
        rightM: Int,
        bottomM: Int,
    ): Roi {
        require(left >= 0 && top >= 0 && rightM >= 0 && bottomM >= 0) { "margen negativo" }
        return Roi(x - left, y - top, w + left + rightM, h + top + bottomM)
    }

    fun translate(
        dx: Int,
        dy: Int,
    ): Roi = Roi(x + dx, y + dy, w, h)

    /** Recorta contra [bounds]; el resultado siempre está contenido en bounds. */
    fun clampTo(bounds: Roi): Roi = intersect(bounds)

    /**
     * Tiles relativos a esta ROI: el primer tile empieza en (x,y).
     * Útil para trocear una sola vez; NO reutilizable entre ROIs desplazadas.
     */
    fun tiles(
        tileW: Int,
        tileH: Int = tileW,
    ): List<Roi> {
        require(tileW > 0 && tileH > 0) { "tile debe ser positivo: ${tileW}x$tileH" }
        if (isEmpty) return emptyList()
        val out = ArrayList<Roi>(((w + tileW - 1) / tileW) * ((h + tileH - 1) / tileH))
        var ty = y
        while (ty < bottom) {
            var tx = x
            while (tx < right) {
                out += Roi(tx, ty, min(tileW, right - tx), min(tileH, bottom - ty))
                tx += tileW
            }
            ty += tileH
        }
        return out
    }

    /**
     * Tiles alineados a la grilla global (múltiplos de tile): dos ROIs que se
     * solapan comparten exactamente los mismos tiles interiores, así el CAS
     * reutiliza trabajo aunque la ROI pedida se desplace unos píxeles.
     * Los tiles de borde vienen recortados a esta ROI.
     */
    fun tilesAligned(
        tileW: Int,
        tileH: Int = tileW,
    ): List<Roi> {
        require(tileW > 0 && tileH > 0) { "tile debe ser positivo: ${tileW}x$tileH" }
        if (isEmpty) return emptyList()
        val out = ArrayList<Roi>()
        var ty = Math.floorDiv(y, tileH) * tileH
        while (ty < bottom) {
            var tx = Math.floorDiv(x, tileW) * tileW
            while (tx < right) {
                val t = Roi(tx, ty, tileW, tileH).intersect(this)
                if (!t.isEmpty) out += t
                tx += tileW
            }
            ty += tileH
        }
        return out
    }

    /** Tiles con halo: núcleo (lo que se ensambla) + ROI expandida (lo que se calcula). */
    fun tilesWithHalo(
        tile: Int,
        halo: Int,
        bounds: Roi? = null,
    ): List<Tile> {
        require(halo >= 0) { "halo negativo: $halo" }
        return tilesAligned(tile).mapIndexed { i, core ->
            val expanded = core.expand(halo).let { if (bounds != null) it.clampTo(bounds) else it }
            Tile(index = i, core = core, expanded = expanded)
        }
    }

    companion object {
        fun ofSize(
            w: Int,
            h: Int,
        ): Roi = Roi(0, 0, w, h)

        val EMPTY = Roi(0, 0, 0, 0)
    }
}

/** Un tile de cálculo: [core] se copia al destino, [expanded] incluye el halo de lectura. */
data class Tile(
    val index: Int,
    val core: Roi,
    val expanded: Roi,
)

/**
 * Imagen ARGB mínima del prototipo. Inmutable por convención: [argb] no debe
 * mutarse tras entregarla al CAS (su hash ya fue calculado).
 */
class ImageBuffer(
    val w: Int,
    val h: Int,
    val argb: IntArray,
) {
    init {
        require(w >= 0 && h >= 0) { "imagen con tamaño negativo: ${w}x$h" }
        require(argb.size == w * h) { "argb.size=${argb.size} != $w*$h" }
    }

    /** Bytes que ocupa en el CAS (cabecera + píxeles). */
    val byteSize: Long get() = HEADER_BYTES + argb.size.toLong() * 4L

    operator fun get(
        px: Int,
        py: Int,
    ): Int {
        require(px in 0 until w && py in 0 until h) { "píxel fuera de imagen: ($px,$py) en ${w}x$h" }
        return argb[py * w + px]
    }

    fun copy(): ImageBuffer = ImageBuffer(w, h, argb.copyOf())

    /** Recorta una sub-ROI en coordenadas de esta imagen. */
    fun crop(roi: Roi): ImageBuffer {
        require(roi.x >= 0 && roi.y >= 0 && roi.right <= w && roi.bottom <= h) {
            "crop $roi fuera de ${w}x$h"
        }
        val out = IntArray(roi.w * roi.h)
        for (row in 0 until roi.h) {
            System.arraycopy(argb, (roi.y + row) * w + roi.x, out, row * roi.w, roi.w)
        }
        return ImageBuffer(roi.w, roi.h, out)
    }

    override fun equals(other: Any?): Boolean = other is ImageBuffer && w == other.w && h == other.h && argb.contentEquals(other.argb)

    override fun hashCode(): Int = 31 * (31 * w + h) + argb.contentHashCode()

    override fun toString(): String = "ImageBuffer(${w}x$h)"

    companion object {
        const val HEADER_BYTES: Long = 16L

        fun solid(
            w: Int,
            h: Int,
            color: Int,
        ): ImageBuffer = ImageBuffer(w, h, IntArray(w * h) { color })

        /**
         * Ensambla tiles (clave = ROI en coordenadas del destino [dest]) en una
         * imagen del tamaño de [dest]. Exige cobertura exacta: ni huecos ni
         * solapes; si falta o sobra un píxel, falla ruidosamente.
         */
        fun assemble(
            dest: Roi,
            tiles: Map<Roi, ImageBuffer>,
        ): ImageBuffer {
            val out = IntArray(dest.w * dest.h)
            val covered = BooleanArray(dest.w * dest.h)
            for ((roi, img) in tiles) {
                require(img.w == roi.w && img.h == roi.h) {
                    "tile $roi trae imagen ${img.w}x${img.h}"
                }
                require(dest.contains(roi)) { "tile $roi fuera del destino $dest" }
                for (row in 0 until roi.h) {
                    val dy = roi.y - dest.y + row
                    val dx = roi.x - dest.x
                    for (col in 0 until roi.w) {
                        val idx = dy * dest.w + dx + col
                        require(!covered[idx]) { "tiles solapados en (${roi.x + col},${roi.y + row})" }
                        covered[idx] = true
                        out[idx] = img.argb[row * roi.w + col]
                    }
                }
            }
            require(covered.all { it }) { "ensamble con huecos: ${covered.count { !it }} píxeles sin cubrir" }
            return ImageBuffer(dest.w, dest.h, out)
        }
    }
}

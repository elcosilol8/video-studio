package com.rotalex.videostudio.core.engine.scene.pull

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class RoiTest {
    @Test fun `tiles relativos cubren sin huecos`() {
        val roi = Roi(0, 0, 130, 70)
        val tiles = roi.tiles(64)
        assertEquals(6, tiles.size)
        assertEquals(roi.area, tiles.sumOf { it.area })
    }

    @Test fun `tiles alineados comparten grilla entre ROIs desplazadas`() {
        val a = Roi(0, 0, 128, 64).tilesAligned(64).toSet()
        val b = Roi(10, 0, 128, 64).tilesAligned(64).toSet()
        // El tile interior [64,128) es idéntico en ambas: reutilizable en CAS.
        assertTrue(Roi(64, 0, 64, 64) in a)
        assertTrue(Roi(64, 0, 64, 64) in b)
    }

    @Test fun `tiles alineados con origen negativo`() {
        val tiles = Roi(-10, -10, 20, 20).tilesAligned(64)
        assertEquals(4, tiles.size)
        assertEquals(400L, tiles.sumOf { it.area })
    }

    @Test fun `roi vacia no produce tiles`() {
        assertTrue(Roi(0, 0, 0, 10).tiles(64).isEmpty())
        assertTrue(Roi.EMPTY.tilesAligned(64).isEmpty())
    }

    @Test fun `interseccion union y contencion`() {
        val a = Roi(0, 0, 100, 100)
        val b = Roi(50, 50, 100, 100)
        assertEquals(Roi(50, 50, 50, 50), a.intersect(b))
        assertEquals(Roi(0, 0, 150, 150), a.union(b))
        assertTrue(a.contains(Roi(10, 10, 10, 10)))
        assertFalse(a.contains(b))
        assertTrue(Roi(0, 0, 10, 10).intersect(Roi(20, 20, 5, 5)).isEmpty)
    }

    @Test fun `expand y clamp`() {
        assertEquals(Roi(-8, -8, 116, 116), Roi(0, 0, 100, 100).expand(8))
        assertEquals(Roi(0, 0, 100, 100), Roi(-8, -8, 116, 116).clampTo(Roi(0, 0, 100, 100)))
        assertThrows(IllegalArgumentException::class.java) { Roi(0, 0, 10, 10).expand(-1) }
    }

    @Test fun `tiles con halo recortan contra bounds`() {
        val tiles = Roi(0, 0, 128, 64).tilesWithHalo(64, halo = 8, bounds = Roi(0, 0, 128, 64))
        assertEquals(2, tiles.size)
        assertEquals(Roi(0, 0, 72, 64), tiles[0].expanded) // halo izquierdo recortado
        assertEquals(Roi(56, 0, 72, 64), tiles[1].expanded)
        assertEquals(Roi(64, 0, 64, 64), tiles[1].core)
    }

    @Test fun `tamano negativo rechazado`() {
        assertThrows(IllegalArgumentException::class.java) { Roi(0, 0, -1, 10) }
    }
}

class ImageBufferTest {
    @Test fun `crop y assemble son inversos`() {
        val img = ImageBuffer(4, 4, IntArray(16) { it })
        val tiles = Roi(0, 0, 4, 4).tiles(2).associateWith { img.crop(it) }
        assertEquals(img, ImageBuffer.assemble(Roi(0, 0, 4, 4), tiles))
    }

    @Test fun `assemble detecta huecos y solapes`() {
        val one = mapOf(Roi(0, 0, 2, 2) to ImageBuffer.solid(2, 2, 1))
        assertThrows(IllegalArgumentException::class.java) {
            ImageBuffer.assemble(Roi(0, 0, 4, 4), one)
        }
        val overlap =
            mapOf(
                Roi(0, 0, 4, 4) to ImageBuffer.solid(4, 4, 1),
                Roi(0, 0, 2, 2) to ImageBuffer.solid(2, 2, 2),
            )
        assertThrows(IllegalArgumentException::class.java) {
            ImageBuffer.assemble(Roi(0, 0, 4, 4), overlap)
        }
    }

    @Test fun `byteSize y validacion`() {
        assertEquals(16L + 4 * 100, ImageBuffer.solid(10, 10, 0).byteSize)
        assertThrows(IllegalArgumentException::class.java) { ImageBuffer(2, 2, IntArray(3)) }
        assertThrows(IllegalArgumentException::class.java) { ImageBuffer.solid(2, 2, 0)[5, 0] }
    }
}

class HashingTest {
    @Test fun `hash de imagen estable y sensible a un pixel`() {
        val a = ImageBuffer.solid(8, 8, 0xFF112233.toInt())
        val b = a.copy()
        b.argb[0] = 0
        assertEquals(hashImage(a), hashImage(a.copy()))
        assertNotEquals(hashImage(a), hashImage(b))
        assertEquals(64, hashImage(a).length)
    }

    @Test fun `dimensiones forman parte del hash`() {
        // Mismos píxeles, distinta forma: no deben colisionar.
        val a = ImageBuffer(4, 1, intArrayOf(1, 2, 3, 4))
        val b = ImageBuffer(2, 2, intArrayOf(1, 2, 3, 4))
        assertNotEquals(hashImage(a), hashImage(b))
    }

    @Test fun `mapa ordenado hashea igual sin importar insercion`() {
        val h1 = HashBuilder().stringMap(mapOf("a" to "1", "b" to "2")).build()
        val h2 = HashBuilder().stringMap(mapOf("b" to "2", "a" to "1")).build()
        assertEquals(h1, h2)
    }

    @Test fun `prefijo de longitud evita falsificar campos`() {
        // Sin prefijos, ("ab","c") y ("a","bc") concatenarían igual.
        val h1 = HashBuilder().string("ab").string("c").build()
        val h2 = HashBuilder().string("a").string("bc").build()
        assertNotEquals(h1, h2)
    }

    @Test fun `double normaliza menos cero y NaN`() {
        assertEquals(
            HashBuilder().double(-0.0).build(),
            HashBuilder().double(0.0).build(),
        )
        assertEquals(
            HashBuilder().double(Double.NaN).build(),
            HashBuilder().double(Double.NaN).build(),
        )
        assertNotEquals(
            HashBuilder().double(1.0).build(),
            HashBuilder().double(1.0000001).build(),
        )
    }

    @Test fun `contexto exige account y density valida`() {
        assertThrows(IllegalArgumentException::class.java) { EvalContext("") }
        assertThrows(IllegalArgumentException::class.java) { EvalContext("a", density = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { EvalContext("a", density = Double.NaN) }
    }
}

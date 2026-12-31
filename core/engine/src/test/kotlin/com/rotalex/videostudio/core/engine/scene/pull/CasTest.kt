package com.rotalex.videostudio.core.engine.scene.pull

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class CasStoreTest {
    private fun img(bytesApprox: Int): ImageBuffer {
        // byteSize = 16 + 4*w*h ; w=1 => h=(bytes-16)/4
        val h = (bytesApprox - 16) / 4
        return ImageBuffer.solid(1, h, 7)
    }

    @Test fun `lru desaloja el menos reciente`() {
        val cas = imageCas(quotaBytes = 1000)
        cas.put("a", img(416))
        cas.put("b", img(416))
        cas.get("a") // a pasa a ser el más reciente
        cas.put("c", img(416)) // debe salir b
        assertNotNull(cas.peek("a"))
        assertNull(cas.peek("b"))
        assertNotNull(cas.peek("c"))
        assertEquals(1, cas.stats().evictions)
        assertTrue(cas.stats().bytes <= 1000)
    }

    @Test fun `peek no toca el orden lru`() {
        val cas = imageCas(1000)
        cas.put("a", img(416))
        cas.put("b", img(416))
        cas.peek("a")
        cas.put("c", img(416))
        assertNull(cas.peek("a")) // a seguía siendo el LRU
    }

    @Test fun `pin protege del desalojo y unpin libera`() {
        val cas = imageCas(1000)
        cas.put("a", img(416))
        cas.put("b", img(416))
        assertTrue(cas.pin("a"))
        cas.put("c", img(416)) // sale b, no a
        assertNotNull(cas.peek("a"))
        assertNull(cas.peek("b"))
        assertTrue(cas.unpin("a"))
        cas.put("d", img(416))
        assertNull(cas.peek("a"))
    }

    @Test fun `refcount de pins`() {
        val cas = imageCas(1000)
        cas.put("a", img(416))
        cas.pin("a")
        cas.pin("a")
        assertEquals(2, cas.pinCount("a"))
        cas.unpin("a")
        assertEquals(1, cas.pinCount("a"))
        assertFalse(cas.remove("a")) // sigue pineada
        cas.unpin("a")
        assertFalse(cas.unpin("a")) // ya no había pin
        assertTrue(cas.remove("a"))
    }

    @Test fun `rechaza mas grande que la cuota`() {
        val cas = imageCas(1000)
        assertEquals(PutResult.REJECTED_TOO_LARGE, cas.put("big", img(2016)))
        assertEquals(0, cas.stats().entries)
        assertEquals(1, cas.stats().rejections)
    }

    @Test fun `rechaza si los pins ocupan la cuota sin desalojar pineados`() {
        val cas = imageCas(1000)
        cas.put("a", img(816))
        cas.pin("a")
        assertEquals(PutResult.REJECTED_PINNED_QUOTA, cas.put("b", img(416)))
        assertNotNull(cas.peek("a"))
        assertTrue(cas.stats().bytes <= 1000)
    }

    @Test fun `reemplazo ajusta bytes y conserva pins`() {
        val cas = imageCas(2000)
        cas.put("a", img(416))
        cas.pin("a")
        val before = cas.stats().bytes
        cas.put("a", img(816))
        assertEquals(before + 400, cas.stats().bytes)
        assertEquals(1, cas.pinCount("a"))
        assertEquals(1, cas.stats().entries)
    }

    @Test fun `bajar cuota desaloja lru pero no pineados`() {
        val cas = imageCas(5000)
        cas.put("a", img(816))
        cas.put("b", img(816))
        cas.put("c", img(816))
        cas.pin("a")
        cas.setQuota(900)
        assertNotNull(cas.peek("a"))
        assertNull(cas.peek("b"))
        assertNull(cas.peek("c"))
        assertTrue(cas.stats().bytes <= 900)
    }

    @Test fun `cuota por debajo de lo pineado no rompe pins`() {
        val cas = imageCas(5000)
        cas.put("a", img(816))
        cas.pin("a")
        cas.setQuota(100) // imposible sin desalojar el pin: se conserva
        assertNotNull(cas.peek("a"))
        assertEquals(816, cas.stats().pinnedBytes)
        cas.unpin("a") // al soltar, el trim aplica la cuota
        assertNull(cas.peek("a"))
    }

    @Test fun `clearUnpinned conserva pineados y stats cuentan`() {
        val cas = imageCas(5000)
        cas.put("a", img(416))
        cas.put("b", img(416))
        cas.pin("b")
        assertEquals(1, cas.clearUnpinned())
        assertNull(cas.get("a"))
        assertNotNull(cas.get("b"))
        val s = cas.stats()
        assertEquals(1, s.hits)
        assertEquals(1, s.misses)
        assertEquals(1, s.pinnedEntries)
    }

    @Test fun `pin de clave inexistente es false`() {
        val cas = imageCas(1000)
        assertFalse(cas.pin("nope"))
        assertFalse(cas.remove("nope"))
    }
}

class DiskCasTest {
    @TempDir lateinit var tmp: File

    private fun key(n: Int): String = "%064x".format(n)

    private fun img(
        color: Int,
        w: Int = 8,
        h: Int = 8,
    ) = ImageBuffer.solid(w, h, color)

    @Test fun `roundtrip disco y persistencia entre instancias`() {
        val dir = File(tmp, "cas")
        val cas = DiskCas(dir, 1_000_000)
        assertEquals(PutResult.STORED, cas.put(key(1), img(0xFF0000)))
        assertEquals(img(0xFF0000), cas.get(key(1)))
        val reopened = DiskCas(dir, 1_000_000)
        assertEquals(img(0xFF0000), reopened.get(key(1)))
        assertEquals(1, reopened.stats().entries)
    }

    @Test fun `escritura atomica no deja temporales`() {
        val dir = File(tmp, "cas")
        val cas = DiskCas(dir, 1_000_000)
        repeat(10) { cas.put(key(it), img(it)) }
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".tmp") })
        assertEquals(10, dir.listFiles()!!.count { it.name.endsWith(".img") })
    }

    @Test fun `temporal huerfano se limpia al abrir`() {
        val dir = File(tmp, "cas").apply { mkdirs() }
        File(dir, "${key(9)}.1234.tmp").writeText("basura de un corte")
        DiskCas(dir, 1_000_000)
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun `corrupcion se detecta por checksum y se borra`() {
        val dir = File(tmp, "cas")
        val cas = DiskCas(dir, 1_000_000)
        cas.put(key(1), img(123))
        val f = File(dir, "${key(1)}.img")
        val data = f.readBytes()
        data[20] = (data[20] + 1).toByte()
        f.writeBytes(data)
        assertNull(cas.get(key(1)))
        assertEquals(1, cas.stats().corrupt)
        assertFalse(f.exists())
        assertEquals(0, cas.stats().entries)
    }

    @Test fun `cuota en disco desaloja lru`() {
        val dir = File(tmp, "cas")
        val entryBytes = DiskCas.encode(img(1)).size.toLong()
        val cas = DiskCas(dir, entryBytes * 2 + 10)
        cas.put(key(1), img(1))
        Thread.sleep(5)
        cas.put(key(2), img(2))
        Thread.sleep(5)
        cas.get(key(1)) // 1 pasa a reciente
        cas.put(key(3), img(3)) // sale 2
        assertTrue(cas.contains(key(1)))
        assertFalse(cas.contains(key(2)))
        assertTrue(cas.contains(key(3)))
        assertTrue(cas.stats().bytes <= entryBytes * 2 + 10)
    }

    @Test fun `pins en disco persisten y protegen`() {
        val dir = File(tmp, "cas")
        val entryBytes = DiskCas.encode(img(1)).size.toLong()
        val cas = DiskCas(dir, entryBytes * 2 + 10)
        cas.put(key(1), img(1))
        cas.pin(key(1))
        cas.pin(key(1))
        val reopened = DiskCas(dir, entryBytes * 2 + 10)
        assertEquals(2, reopened.pinCount(key(1)))
        reopened.put(key(2), img(2))
        reopened.put(key(3), img(3)) // sale 2 (1 pineada)
        assertTrue(reopened.contains(key(1)))
        assertFalse(reopened.contains(key(2)))
        assertFalse(reopened.remove(key(1)))
        reopened.unpin(key(1))
        reopened.unpin(key(1))
        assertTrue(reopened.remove(key(1)))
    }

    @Test fun `rechazos por cuota y clave invalida`() {
        val cas = DiskCas(File(tmp, "cas"), 100)
        assertEquals(PutResult.REJECTED_TOO_LARGE, cas.put(key(1), img(1, 64, 64)))
        assertThrows(IllegalArgumentException::class.java) { cas.put("../escape", img(1)) }
        assertThrows(IllegalArgumentException::class.java) { cas.get("no-es-hex") }
    }

    @Test fun `encode decode validan formato`() {
        val data = DiskCas.encode(img(42, 4, 3))
        assertEquals(img(42, 4, 3), DiskCas.decode(data))
        assertNull(DiskCas.decode(data.copyOf(data.size - 5))) // truncado
        assertNull(DiskCas.decode(ByteArray(10))) // basura corta
        val badMagic = data.copyOf()
        badMagic[0] = 0
        assertNull(DiskCas.decode(badMagic))
    }
}

package com.rotalex.videostudio.core.engine.scene.pull

import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/**
 * CAS (content-addressed store) idea 81: memoria LRU con pins y cuota,
 * y disco atómico con checksum. Invariante central: `bytes <= quotaBytes`
 * siempre, salvo que bajar la cuota deje entradas pineadas por encima
 * (nunca se desaloja una entrada pineada).
 */

enum class PutResult { STORED, REJECTED_TOO_LARGE, REJECTED_PINNED_QUOTA }

data class CasStats(
    val hits: Long = 0,
    val misses: Long = 0,
    val puts: Long = 0,
    val evictions: Long = 0,
    val rejections: Long = 0,
    val corrupt: Long = 0,
    val entries: Int = 0,
    val bytes: Long = 0,
    val pinnedEntries: Int = 0,
    val pinnedBytes: Long = 0,
)

/** CAS en memoria: LRU por acceso, pins con refcount, cuota en bytes. */
class CasStore<V>(
    quotaBytes: Long,
    private val sizeOf: (V) -> Long,
) {
    var quotaBytes: Long = quotaBytes
        private set

    init {
        require(quotaBytes > 0) { "cuota debe ser positiva: $quotaBytes" }
    }

    private class Entry<V>(
        var value: V,
        var bytes: Long,
        var pins: Int = 0,
    )

    // accessOrder=true: iterar = de menos a más recientemente usado.
    private val map = LinkedHashMap<String, Entry<V>>(16, 0.75f, true)
    private var bytes = 0L
    private var hits = 0L
    private var misses = 0L
    private var puts = 0L
    private var evictions = 0L
    private var rejections = 0L

    @Synchronized fun get(key: String): V? {
        val e = map[key] // toca el orden LRU
        if (e == null) {
            misses++
            return null
        }
        hits++
        return e.value
    }

    /** Lee sin tocar LRU ni contadores (inspección/tests). */
    @Synchronized fun peek(key: String): V? =
        map.entries
            .firstOrNull { it.key == key }
            ?.value
            ?.value

    @Synchronized fun contains(key: String): Boolean = map.containsKey(key)

    @Synchronized
    fun put(
        key: String,
        value: V,
    ): PutResult {
        val size = sizeOf(value)
        require(size >= 0) { "sizeOf negativo: $size" }
        if (size > quotaBytes) {
            rejections++
            return PutResult.REJECTED_TOO_LARGE
        }
        val existing = map[key]
        val freedByReplace = existing?.bytes ?: 0L
        // ¿Cabe desalojando todo lo no pineado (excepto la propia clave)?
        val pinnedBytes =
            map.entries
                .filter { it.value.pins > 0 && it.key != key }
                .sumOf { it.value.bytes }
        if (pinnedBytes + size > quotaBytes) {
            rejections++
            return PutResult.REJECTED_PINNED_QUOTA
        }
        // Desalojar LRU no pineados hasta que quepa.
        var projected = bytes - freedByReplace + size
        if (projected > quotaBytes) {
            val it = map.entries.iterator()
            while (it.hasNext() && projected > quotaBytes) {
                val (k, e) = it.next()
                if (k == key || e.pins > 0) continue
                projected -= e.bytes
                bytes -= e.bytes
                it.remove()
                evictions++
            }
        }
        if (existing != null) {
            bytes += size - existing.bytes
            existing.value = value
            existing.bytes = size
        } else {
            map[key] = Entry(value, size)
            bytes += size
        }
        puts++
        return PutResult.STORED
    }

    /** Pinea: la entrada no se desaloja hasta el último unpin. false si no existe. */
    @Synchronized fun pin(key: String): Boolean {
        val e = map.entries.firstOrNull { it.key == key }?.value ?: return false
        e.pins++
        return true
    }

    @Synchronized fun unpin(key: String): Boolean {
        val e = map.entries.firstOrNull { it.key == key }?.value ?: return false
        if (e.pins == 0) return false
        e.pins--
        trimToQuotaLocked()
        return true
    }

    @Synchronized fun pinCount(key: String): Int =
        map.entries
            .firstOrNull { it.key == key }
            ?.value
            ?.pins ?: 0

    /** Borra si no está pineada (o con force). Devuelve si borró. */
    @Synchronized fun remove(
        key: String,
        force: Boolean = false,
    ): Boolean {
        val e = map.entries.firstOrNull { it.key == key }?.value ?: return false
        if (e.pins > 0 && !force) return false
        map.remove(key)
        bytes -= e.bytes
        return true
    }

    /** Limpia todo lo no pineado. Devuelve cuántas entradas borró. */
    @Synchronized fun clearUnpinned(): Int {
        var n = 0
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val e = it.next().value
            if (e.pins == 0) {
                bytes -= e.bytes
                it.remove()
                n++
            }
        }
        return n
    }

    /** Cambia la cuota y desaloja LRU no pineados hasta cumplirla (si se puede). */
    @Synchronized fun setQuota(newQuota: Long) {
        require(newQuota > 0) { "cuota debe ser positiva: $newQuota" }
        quotaBytes = newQuota
        trimToQuotaLocked()
    }

    private fun trimToQuotaLocked() {
        if (bytes <= quotaBytes) return
        val it = map.entries.iterator()
        while (it.hasNext() && bytes > quotaBytes) {
            val e = it.next().value
            if (e.pins > 0) continue
            bytes -= e.bytes
            it.remove()
            evictions++
        }
    }

    /** Claves de menos a más recientemente usada (para verificar LRU). */
    @Synchronized fun keysLruFirst(): List<String> = map.keys.toList()

    @Synchronized fun stats(): CasStats =
        CasStats(
            hits = hits,
            misses = misses,
            puts = puts,
            evictions = evictions,
            rejections = rejections,
            entries = map.size,
            bytes = bytes,
            pinnedEntries = map.values.count { it.pins > 0 },
            pinnedBytes = map.values.filter { it.pins > 0 }.sumOf { it.bytes },
        )
}

/** CAS de imágenes en memoria con la contabilidad de bytes de [ImageBuffer]. */
fun imageCas(quotaBytes: Long): CasStore<ImageBuffer> = CasStore(quotaBytes) { it.byteSize }

/**
 * CAS en disco atómico.
 *
 * Formato de archivo `<sha256>.img`: magic "PCAS", versión, w, h, píxeles
 * ARGB big-endian y SHA-256 de todo lo anterior al final. Escritura:
 * temporal único en el mismo directorio + fsync + rename atómico, así un
 * corte nunca deja una entrada a medias visible. Al abrir se borran
 * temporales huérfanos y se reconstruye el índice; una entrada corrupta
 * (checksum o tamaño) se detecta al leer, se borra y cuenta como miss.
 * Pins persistidos en `<key>.pin` (refcount en texto, escritura atómica).
 * LRU por mtime del archivo, actualizado en cada get.
 */
class DiskCas(
    val dir: File,
    quotaBytes: Long,
) {
    var quotaBytes: Long = quotaBytes
        private set

    private class Meta(
        var bytes: Long,
        var lastAccess: Long,
    )

    private val index = HashMap<String, Meta>()
    private var bytes = 0L
    private var hits = 0L
    private var misses = 0L
    private var puts = 0L
    private var evictions = 0L
    private var rejections = 0L
    private var corrupt = 0L

    init {
        require(quotaBytes > 0) { "cuota debe ser positiva: $quotaBytes" }
        dir.mkdirs()
        require(dir.isDirectory) { "no es directorio: $dir" }
        // Temporales de escrituras interrumpidas: nunca fueron entradas.
        dir.listFiles()?.filter { it.name.endsWith(TMP_SUFFIX) }?.forEach { it.delete() }
        rebuildIndex()
    }

    private fun fileFor(key: String): File {
        require(KEY_REGEX.matches(key)) { "clave CAS inválida (se espera sha256 hex): $key" }
        return File(dir, "$key.img")
    }

    private fun pinFileFor(key: String): File = File(dir, "$key.pin")

    @Synchronized
    private fun rebuildIndex() {
        index.clear()
        bytes = 0
        dir.listFiles()?.filter { it.name.endsWith(".img") }?.forEach { f ->
            val key = f.name.removeSuffix(".img")
            if (!KEY_REGEX.matches(key)) return@forEach
            index[key] = Meta(f.length(), f.lastModified())
            bytes += f.length()
        }
        trimToQuotaLocked()
    }

    @Synchronized
    fun get(key: String): ImageBuffer? {
        val f = fileFor(key)
        if (!index.containsKey(key) || !f.isFile) {
            misses++
            return null
        }
        val img =
            try {
                decode(Files.readAllBytes(f.toPath()))
            } catch (e: Exception) {
                null
            }
        if (img == null) {
            corrupt++
            misses++
            deleteEntryLocked(key)
            return null
        }
        hits++
        val now = System.currentTimeMillis()
        f.setLastModified(now)
        index[key]?.lastAccess = now
        return img
    }

    @Synchronized
    fun put(
        key: String,
        img: ImageBuffer,
    ): PutResult {
        fileFor(key) // valida formato antes que la cuota: clave mala nunca se acepta
        val data = encode(img)
        if (data.size.toLong() > quotaBytes) {
            rejections++
            return PutResult.REJECTED_TOO_LARGE
        }
        val pinnedBytes =
            index.entries
                .filter { it.key != key && pinCount(it.key) > 0 }
                .sumOf { it.value.bytes }
        if (pinnedBytes + data.size > quotaBytes) {
            rejections++
            return PutResult.REJECTED_PINNED_QUOTA
        }

        val target = fileFor(key)
        val tmp = File(dir, "$key.${UUID.randomUUID()}$TMP_SUFFIX")
        try {
            FileChannel.open(tmp.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { ch ->
                val buf = ByteBuffer.wrap(data)
                while (buf.hasRemaining()) ch.write(buf)
                ch.force(true) // fsync antes del rename: el rename no publica basura
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (e: Exception) {
                // Filesystem sin rename atómico: fallback a move común.
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        val old = index.put(key, Meta(data.size.toLong(), System.currentTimeMillis()))
        bytes += data.size - (old?.bytes ?: 0L)
        puts++
        trimToQuotaLocked(except = key)
        return PutResult.STORED
    }

    @Synchronized fun contains(key: String): Boolean = index.containsKey(key)

    @Synchronized fun pin(key: String): Boolean {
        fileFor(key) // valida formato
        if (!index.containsKey(key)) return false
        writePinCount(key, pinCount(key) + 1)
        return true
    }

    @Synchronized fun unpin(key: String): Boolean {
        fileFor(key)
        val n = pinCount(key)
        if (n == 0) return false
        if (n == 1) pinFileFor(key).delete() else writePinCount(key, n - 1)
        trimToQuotaLocked()
        return true
    }

    @Synchronized fun pinCount(key: String): Int {
        val f = pinFileFor(key)
        if (!f.isFile) return 0
        return f
            .readText()
            .trim()
            .toIntOrNull()
            ?.coerceAtLeast(0) ?: 0
    }

    private fun writePinCount(
        key: String,
        n: Int,
    ) {
        val tmp = File(dir, "$key.pin.${UUID.randomUUID()}$TMP_SUFFIX")
        tmp.writeText(n.toString())
        try {
            Files.move(
                tmp.toPath(),
                pinFileFor(key).toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (e: Exception) {
            Files.move(tmp.toPath(), pinFileFor(key).toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    @Synchronized fun remove(
        key: String,
        force: Boolean = false,
    ): Boolean {
        fileFor(key)
        if (!index.containsKey(key)) return false
        if (pinCount(key) > 0 && !force) return false
        deleteEntryLocked(key)
        return true
    }

    @Synchronized fun setQuota(newQuota: Long) {
        require(newQuota > 0) { "cuota debe ser positiva: $newQuota" }
        quotaBytes = newQuota
        trimToQuotaLocked()
    }

    private fun deleteEntryLocked(key: String) {
        index.remove(key)?.let { bytes -= it.bytes }
        fileFor(key).delete()
        pinFileFor(key).delete()
    }

    private fun trimToQuotaLocked(except: String? = null) {
        if (bytes <= quotaBytes) return
        val lruFirst =
            index.entries
                .filter { it.key != except && pinCount(it.key) == 0 }
                .sortedBy { it.value.lastAccess }
        for ((key, _) in lruFirst) {
            if (bytes <= quotaBytes) break
            deleteEntryLocked(key)
            evictions++
        }
    }

    @Synchronized fun keys(): Set<String> = index.keys.toSet()

    @Synchronized fun stats(): CasStats =
        CasStats(
            hits = hits,
            misses = misses,
            puts = puts,
            evictions = evictions,
            rejections = rejections,
            corrupt = corrupt,
            entries = index.size,
            bytes = bytes,
            pinnedEntries = index.keys.count { pinCount(it) > 0 },
            pinnedBytes = index.entries.filter { pinCount(it.key) > 0 }.sumOf { it.value.bytes },
        )

    companion object {
        private const val TMP_SUFFIX = ".tmp"
        private val KEY_REGEX = Regex("[0-9a-f]{64}")
        private const val MAGIC = 0x50434153 // "PCAS"
        private const val VERSION = 1
        private const val HEADER = 4 + 4 + 4 + 4 // magic, versión, w, h
        private const val CHECKSUM = 32

        fun encode(img: ImageBuffer): ByteArray {
            val buf = ByteBuffer.allocate(HEADER + img.argb.size * 4 + CHECKSUM)
            buf.putInt(MAGIC)
            buf.putInt(VERSION)
            buf.putInt(img.w)
            buf.putInt(img.h)
            for (px in img.argb) buf.putInt(px)
            val body = buf.array().copyOf(HEADER + img.argb.size * 4)
            val sum =
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(body)
            buf.put(sum)
            return buf.array()
        }

        /** null si magic/versión/tamaño/checksum no cierran. */
        fun decode(data: ByteArray): ImageBuffer? {
            if (data.size < HEADER + CHECKSUM) return null
            val buf = ByteBuffer.wrap(data)
            if (buf.int != MAGIC || buf.int != VERSION) return null
            val w = buf.int
            val h = buf.int
            if (w < 0 || h < 0 || w.toLong() * h.toLong() > Int.MAX_VALUE / 4) return null
            if (data.size != HEADER + w * h * 4 + CHECKSUM) return null
            val body = data.copyOf(data.size - CHECKSUM)
            val expected =
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(body)
            val actual = data.copyOfRange(data.size - CHECKSUM, data.size)
            if (!expected.contentEquals(actual)) return null
            val argb = IntArray(w * h) { buf.int }
            return ImageBuffer(w, h, argb)
        }
    }
}

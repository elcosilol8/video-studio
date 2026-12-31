package com.rotalex.videostudio.core.engine.libs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryRegistryTest {
    @Test
    fun `catalog entries are complete and unique`() {
        val ids = LibraryCatalog.ALL.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        for (library in LibraryCatalog.ALL) {
            assertTrue(library.group.isNotBlank(), library.id)
            assertTrue(library.artifact.isNotBlank(), library.id)
            assertTrue(library.notes.isNotBlank(), library.id)
            assertTrue(library.repositoryUrl.startsWith("https://"), library.id)
            assertEquals(LibraryCatalog.INVESTIGATED_ON, library.investigatedOnIso)
        }
    }

    @Test
    fun `chosen libraries match documented decisions`() {
        assertEquals("compottie", LibraryCatalog.CHOSEN[LibraryRole.LOTTIE_RENDERER]?.id)
        assertEquals("quickjs-kt", LibraryCatalog.CHOSEN[LibraryRole.JS_ENGINE]?.id)
        assertEquals("chicory", LibraryCatalog.CHOSEN[LibraryRole.WASM_RUNTIME]?.id)
        assertEquals("coil", LibraryCatalog.CHOSEN[LibraryRole.IMAGE_LOADER]?.id)
        // Rejected candidates stay in the catalog with reasons.
        assertTrue(LibraryCatalog.byId("korau")!!.notes.contains("Rejected"))
        assertTrue(LibraryCatalog.byId("kwasm")!!.notes.contains("Rejected"))
        assertTrue(LibraryCatalog.byId("lottie-android")!!.notes.contains("Rejected"))
    }

    @Test
    fun `selector ranking per role is sane`() {
        val lottie =
            LibrarySelector.rank(
                LibraryCatalog.byRole(LibraryRole.LOTTIE_RENDERER),
                allowMissingTargets = setOf(LibTarget.LINUX_X64, LibTarget.MINGW_X64),
            )
        assertTrue(
            lottie
                .first()
                .library.id
                .startsWith("compottie"),
        )
        assertTrue(lottie.first().acceptable)
        val androidOnly = lottie.first { it.library.id == "lottie-android" }
        assertFalse(androidOnly.acceptable)

        val audio = LibrarySelector.rank(LibraryCatalog.byRole(LibraryRole.AUDIO_CODEC))
        assertFalse(audio.first().acceptable, "korau must be blocked as dormant")

        val wasm = LibrarySelector.rank(LibraryCatalog.byRole(LibraryRole.WASM_RUNTIME))
        val kwasm = wasm.first { it.library.id == "kwasm" }
        assertFalse(kwasm.acceptable)
    }

    @Test
    fun `audit flags stale and unverified`() {
        val fresh = LibraryAudit.audit(todayIso = "2026-12-30")
        assertTrue(fresh.stale.isEmpty())
        assertTrue(fresh.ok, fresh.blockers.toString())
        assertTrue(fresh.findings.any { it.contains("harfbuzz-kmp") && it.contains("license") })
        assertTrue(fresh.findings.any { it.contains("korau") })

        val stale = LibraryAudit.audit(todayIso = "2027-12-30", maxAgeDays = 180)
        assertEquals(LibraryCatalog.ALL.size, stale.stale.size)
    }

    @Test
    fun `ranking markdown renders table`() {
        val markdown = LibraryAudit.rankingMarkdown(LibraryRole.JS_ENGINE)
        assertTrue(markdown.contains("| Library |"))
        assertTrue(markdown.contains("quickjs-kt"))
        assertTrue(markdown.contains("Zipline"))
    }

    @Test
    fun `version catalog generation and drift`() {
        val chosen = LibraryCatalog.CHOSEN.values.toList()
        val toml = VersionCatalog.generate(chosen)
        assertTrue(toml.contains("[versions]"))
        assertTrue(toml.contains("compottie = \"2.4.0\""))
        assertTrue(toml.contains("io.github.dokar3:quickjs-kt"))
        assertTrue(VersionCatalog.drift(chosen, toml).isEmpty())

        val drifted = toml.replace("2.4.0", "2.3.0")
        val drift = VersionCatalog.drift(chosen, drifted)
        assertEquals(1, drift.size)
        assertTrue(drift[0].contains("compottie"))

        val missing = VersionCatalog.drift(chosen, "[versions]\n")
        assertEquals(chosen.size, missing.size)
    }

    @Test
    fun `sbom and notices`() {
        val chosen = LibraryCatalog.CHOSEN.values.toList()
        val sbom = Sbom.generate(chosen, "video-studio", "0.1.0", "2026-12-30")
        assertEquals("CycloneDX", sbom.str("bomFormat"))
        val components = sbom.arr("components")!!
        assertEquals(chosen.size, components.items.size)
        val rendered = sbom.render(pretty = true)
        assertTrue(rendered.contains("pkg:maven/io.github.alexzhirkevich/compottie@2.4.0"))
        assertTrue(rendered.contains("\"id\": \"MIT\""))
        // Round-trips through our own parser.
        assertEquals(sbom, JsonParser.parseOrThrow(rendered))

        val notices = Sbom.notices(chosen)
        assertTrue(notices.contains("Compottie"))
        assertTrue(notices.contains("Apache License 2.0"))
        assertTrue(notices.contains("NOTICE file must be preserved"))

        val summary = Sbom.licenseSummary(chosen)
        assertEquals(1, summary["MIT"])
        assertEquals(3, summary["Apache-2.0"])
    }

    @Test
    fun `adapter set fakes are usable and degraded honestly`() {
        val adapters = AdapterSet.fakes(seed = 1, timeSeconds = 0.5, frame = 15)
        assertTrue(adapters.allUsable())
        val degraded = adapters.degradedAdapters().map { it.adapterId }
        assertTrue("js-fake" in degraded)
        assertTrue("wasm-fake" in degraded)
        assertFalse("lottie-fake" in degraded)
        adapters.close()
        assertFalse(adapters.allUsable())
    }

    @Test
    fun `adapter resolver preference behavior`() {
        val fakeOnly = AdapterResolver(BackendPreference.FAKE_ONLY)
        val resolved = fakeOnly.resolve(LibraryRole.JS_ENGINE) { FakeJsEngine() } as LibResult.Ok
        assertTrue(resolved.value.isFake)

        val realRequired = AdapterResolver(BackendPreference.REAL_REQUIRED)
        assertTrue(realRequired.resolve(LibraryRole.JS_ENGINE) { FakeJsEngine() } is LibResult.Err)

        val fallback = AdapterResolver(BackendPreference.REAL_IF_AVAILABLE)
        val fallbackResult = fallback.resolve(LibraryRole.WASM_RUNTIME) { FakeWasmRuntime() } as LibResult.Ok
        assertTrue(fallbackResult.value.isFake)
        assertTrue(fallbackResult.value.note.contains("degraded"))

        val withReal =
            AdapterResolver(BackendPreference.REAL_IF_AVAILABLE)
                .registerReal(LibraryRole.LOTTIE_RENDERER, FakeLottieRenderer())
        val realResult = withReal.resolve(LibraryRole.LOTTIE_RENDERER) { FakeLottieRenderer() } as LibResult.Ok
        assertFalse(realResult.value.isFake)
    }

    /** Minimal zip writer (stored + deflate) for reader tests. */
    private fun zipOf(
        entries: List<Pair<String, ByteArray>>,
        deflate: Boolean,
    ): ByteArray {
        val writer = ByteWriter()

        data class Central(
            val name: String,
            val method: Int,
            val crc: Long,
            val compressed: Int,
            val size: Int,
            val offset: Int,
        )
        val centrals = mutableListOf<Central>()
        for ((name, data) in entries) {
            val offset = writer.size
            val crc = Deterministic.crc32(data).toLong() and 0xFFFFFFFFL
            val compressed =
                if (deflate) {
                    val deflater = java.util.zip.Deflater(java.util.zip.Deflater.DEFAULT_COMPRESSION, true)
                    deflater.setInput(data)
                    deflater.finish()
                    val buffer = ByteArray(data.size + 64)
                    val count = deflater.deflate(buffer)
                    deflater.end()
                    buffer.copyOf(count)
                } else {
                    data
                }
            val method = if (deflate) 8 else 0
            writer.u32le(0x04034b50)
            writer.u16le(20)
            writer.u16le(0)
            writer.u16le(method)
            writer.u16le(0)
            writer.u16le(0)
            writer.u32le(crc)
            writer.u32le(compressed.size.toLong())
            writer.u32le(data.size.toLong())
            writer.u16le(name.length)
            writer.u16le(0)
            writer.ascii(name)
            writer.bytes(compressed)
            centrals += Central(name, method, crc, compressed.size, data.size, offset)
        }
        val directoryOffset = writer.size
        for (central in centrals) {
            writer.u32le(0x02014b50)
            writer.u16le(20)
            writer.u16le(20)
            writer.u16le(0)
            writer.u16le(central.method)
            writer.u16le(0)
            writer.u16le(0)
            writer.u32le(central.crc)
            writer.u32le(central.compressed.toLong())
            writer.u32le(central.size.toLong())
            writer.u16le(central.name.length)
            writer.u16le(0)
            writer.u16le(0)
            writer.u16le(0)
            writer.u16le(0)
            writer.u32le(0)
            writer.u32le(central.offset.toLong())
            writer.ascii(central.name)
        }
        val directorySize = writer.size - directoryOffset
        writer.u32le(0x06054b50)
        writer.u16le(0)
        writer.u16le(0)
        writer.u16le(centrals.size)
        writer.u16le(centrals.size)
        writer.u32le(directorySize.toLong())
        writer.u32le(directoryOffset.toLong())
        writer.u16le(0)
        return writer.toByteArray()
    }

    @Test
    fun `zip reader stored and deflated with crc`() {
        for (deflate in listOf(false, true)) {
            val zip =
                zipOf(
                    listOf(
                        "manifest.json" to """{"version":"1.0","animations":[{"id":"main"}]}""".encodeToByteArray(),
                        "animations/main.json" to
                            """{"v":"5.7","fr":30,"ip":0,"op":30,"w":100,"h":100,"layers":[]}"""
                                .encodeToByteArray(),
                        "images/logo.png" to ByteArray(64) { it.toByte() },
                    ),
                    deflate = deflate,
                )
            val entries = (ZipReader.listEntries(zip) as LibResult.Ok).value
            assertEquals(3, entries.size)
            val manifest = (ZipReader.readEntry(zip, "manifest.json") as LibResult.Ok).value
            assertTrue(manifest.decodeToString().contains("main"))
            assertTrue(ZipReader.readEntry(zip, "nope.txt") is LibResult.Err)

            val loaded = (DotLottieLoader.load(zip) as LibResult.Ok).value
            assertEquals(1, loaded.compositions.size)
            assertEquals(100, loaded.compositions.getValue("main").width)
            assertEquals(listOf("images/logo.png"), loaded.imageEntries)
        }
    }

    @Test
    fun `zip slip entries are rejected`() {
        val zip = zipOf(listOf("../evil.txt" to "x".encodeToByteArray()), deflate = false)
        assertTrue(ZipReader.listEntries(zip) is LibResult.Err)
        assertTrue(ZipReader.listEntries("not a zip".encodeToByteArray()) is LibResult.Err)
    }

    @Test
    fun `end to end preset script drives lottie frame`() {
        // The factory flow in miniature: JS computes progress, Lottie
        // samples at that frame, image/audio fakes probe assets.
        val adapters = AdapterSet.fakes(seed = 3, timeSeconds = 1.0, frame = 30)
        val progress =
            adapters.js.evaluate(
                JsEvalRequest("host.easeInOut(host.clamp(host.time() / 2, 0, 1))"),
            ) as LibResult.Ok
        val progressValue = (progress.value.value as JsValue.Num).value
        assertEquals(0.5, progressValue, 1e-9)

        val comp =
            (
                adapters.lottie.load(
                    """{"v":"5.7","fr":30,"ip":0,"op":60,"w":100,"h":100,"layers":[
              {"ind":1,"nm":"bg","ty":1,"ip":0,"op":60,"sc":"#112233","sw":100,"sh":100,
               "ks":{"o":{"a":0,"k":100},"r":{"a":0,"k":0},"p":{"a":0,"k":[50,50,0]},
                     "a":{"a":0,"k":[50,50,0]},"s":{"a":0,"k":[100,100,100]}}}]}""",
                ) as LibResult.Ok
            ).value
        val frame = comp.frameAt(progressValue)
        assertEquals(30.0, frame, 1e-9)
        val rendered = adapters.lottie.render(LottieRenderRequest(comp, frame, 100, 100)) as LibResult.Ok
        assertEquals(1, rendered.value.commands.size)
        adapters.close()
    }
}

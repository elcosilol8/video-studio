package com.rotalex.videostudio.core.engine.plugins

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Sha256Test {
    @Test
    fun `known vectors`() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Sha256.hex(ByteArray(0)),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256.hex("abc".encodeToByteArray()),
        )
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Sha256.hex(
                "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"
                    .encodeToByteArray(),
            ),
        )
    }

    @Test
    fun `streaming equals one shot at block boundaries`() {
        val data = ByteArray(200) { (it * 37).toByte() }
        for (split in listOf(0, 1, 55, 56, 63, 64, 65, 119, 120, 128, 199)) {
            val state = Sha256.State()
            state.update(data.copyOfRange(0, split))
            state.update(data.copyOfRange(split, data.size))
            assertEquals(Sha256.hex(data), state.finish().toHex(), "split $split")
        }
    }

    @Test
    fun `hmac rfc4231 vectors`() {
        val key1 = ByteArray(20) { 0x0b }
        assertEquals(
            "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7",
            HmacSha256.hex(key1, "Hi There".encodeToByteArray()),
        )
        assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            HmacSha256.hex(
                "Jefe".encodeToByteArray(),
                "what do ya want for nothing?".encodeToByteArray(),
            ),
        )
        // Key longer than block size is hashed first.
        val longKey = ByteArray(131) { 0xaa.toByte() }
        assertEquals(
            "60e431591ee0b67f0d8a26aacbf5b77f8e0bc6213728c5140546040f0ee37f54",
            HmacSha256.hex(
                longKey,
                "Test Using Larger Than Block-Size Key - Hash Key First"
                    .encodeToByteArray(),
            ),
        )
    }

    @Test
    fun `hex round trip and constant time equals`() {
        val bytes = byteArrayOf(0, 1, 15, 16, 127, -128, -1)
        assertTrue(bytes.contentEquals(hexToBytes(bytes.toHex())!!))
        assertNull(hexToBytes("abc"))
        assertNull(hexToBytes("zz"))
        assertTrue(constantTimeEquals(bytes, bytes.copyOf()))
        assertFalse(constantTimeEquals(bytes, byteArrayOf(0, 1)))
    }
}

private fun manifest(
    level: PluginLevel = PluginLevel.L1_PURE_FUNCTION,
    capabilities: Set<Capability> = setOf(Capability.DETERMINISTIC_MATH),
    moduleBytes: ByteArray = byteArrayOf(0, 97, 115, 109),
    keyId: String = "publisher.main",
): PluginManifest =
    PluginManifest(
        id = "com.example.effect",
        name = "Effect",
        version = PluginVersion(1, 2, 3),
        level = level,
        entryPoint = "run",
        requestedCapabilities = capabilities,
        limits = PluginLimits.forLevel(level),
        publisherKeyId = keyId,
        moduleSha256Hex = Sha256.hex(moduleBytes),
    )

class PluginModelTest {
    @Test
    fun `version parsing and compatibility`() {
        assertEquals(PluginVersion(1, 2, 3), PluginVersion.parse("1.2.3"))
        assertNull(PluginVersion.parse("1.2"))
        assertNull(PluginVersion.parse("a.b.c"))
        assertTrue(PluginVersion(1, 3, 0).isCompatibleWith(PluginVersion(1, 2, 0)))
        assertFalse(PluginVersion(2, 0, 0).isCompatibleWith(PluginVersion(1, 2, 0)))
        assertTrue(PluginVersion(1, 2, 3) < PluginVersion(1, 2, 4))
    }

    @Test
    fun `level capability ceilings`() {
        assertTrue(PluginLevel.L1_PURE_FUNCTION.allows(Capability.LOG))
        assertFalse(PluginLevel.L1_PURE_FUNCTION.allows(Capability.NETWORK_FETCH))
        assertFalse(PluginLevel.L2_DISPLAY_LIST.allows(Capability.WRITE_EXPORT_FILE))
        assertTrue(PluginLevel.L0_SIGNED.allows(Capability.NETWORK_FETCH))
        assertTrue(PluginLevel.L0_SIGNED.requiresSignature)
        assertTrue(PluginLevel.L2_DISPLAY_LIST.sandboxed)
    }

    @Test
    fun `limits intersect takes tighter`() {
        val a = PluginLimits(maxFuel = 10L, maxMemoryPages = 4)
        val b = PluginLimits(maxFuel = 5L, maxMemoryPages = 8)
        val both = a.intersect(b)
        assertEquals(5L, both.maxFuel)
        assertEquals(4, both.maxMemoryPages)
        assertEquals(4L * 65_536L, both.maxMemoryBytes)
    }

    @Test
    fun `canonical manifest is deterministic and field sensitive`() {
        val a = manifest()
        assertTrue(a.canonicalBytes().contentEquals(manifest().canonicalBytes()))
        val renamed = a.copy(name = "Other")
        assertFalse(a.canonicalBytes().contentEquals(renamed.canonicalBytes()))
        val moreCaps =
            a.copy(
                requestedCapabilities = a.requestedCapabilities + Capability.LOG,
            )
        assertFalse(a.canonicalBytes().contentEquals(moreCaps.canonicalBytes()))
    }

    @Test
    fun `manifest rejects bad id and digest`() {
        assertThrows(IllegalArgumentException::class.java) {
            manifest().copy(id = "NoDots")
        }
        assertThrows(IllegalArgumentException::class.java) {
            manifest().copy(moduleSha256Hex = "xyz")
        }
    }
}

class SignatureAndAdmissionTest {
    private val key = ByteArray(32) { (it + 1).toByte() }

    private fun keyring(): PublisherKeyring = PublisherKeyring().apply { addKey("publisher.main", key) }

    @Test
    fun `sign and verify round trip`() {
        val verifier = SignatureVerifier(keyring())
        val m = manifest(PluginLevel.L0_SIGNED, setOf(Capability.LOG))
        val signature = verifier.sign(m, key)
        assertEquals(SignatureResult.Valid("publisher.main"), verifier.verify(m, signature))
        val tampered = m.copy(name = "Tampered")
        assertTrue(verifier.verify(tampered, signature) is SignatureResult.Invalid)
        assertTrue(verifier.verify(m, ByteArray(10)) is SignatureResult.Invalid)
    }

    @Test
    fun `unknown and revoked keys`() {
        val ring = keyring()
        val verifier = SignatureVerifier(ring)
        val unknown = manifest(keyId = "publisher.unknown")
        assertTrue(
            verifier.verify(unknown, ByteArray(32)) is SignatureResult.UnknownKey,
        )
        val m = manifest()
        val signature = verifier.sign(m, key)
        ring.revoke("publisher.main")
        assertTrue(verifier.verify(m, signature) is SignatureResult.RevokedKey)
        assertFalse(ring.isTrusted("publisher.main"))
        ring.addKey("publisher.main", key) // rotation re-adds
        assertTrue(ring.isTrusted("publisher.main"))
    }

    @Test
    fun `admission happy path intersects limits`() {
        val admission = PluginAdmission(SignatureVerifier(keyring()))
        val module = byteArrayOf(0, 97, 115, 109)
        val m = manifest(moduleBytes = module)
        val bundle = PluginBundle(m, module, ByteArray(0))
        val result = admission.admit(bundle, setOf(Capability.DETERMINISTIC_MATH))
        assertTrue(result is AdmissionResult.Admitted)
        val admitted = result as AdmissionResult.Admitted
        assertEquals(setOf(Capability.DETERMINISTIC_MATH), admitted.grantedCapabilities)
        assertTrue(
            admitted.effectiveLimits.maxFuel <=
                PluginLimits.forLevel(PluginLevel.L1_PURE_FUNCTION).maxFuel,
        )
    }

    @Test
    fun `admission reports every failure`() {
        val admission = PluginAdmission(SignatureVerifier(keyring()))
        val module = byteArrayOf(1, 2, 3)
        val m =
            manifest(
                level = PluginLevel.L1_PURE_FUNCTION,
                capabilities = setOf(Capability.NETWORK_FETCH, Capability.LOG),
                moduleBytes = byteArrayOf(9, 9, 9), // digest mismatch
            )
        val result = admission.admit(PluginBundle(m, module, ByteArray(0)), emptySet())
        assertTrue(result is AdmissionResult.Rejected)
        val reasons = (result as AdmissionResult.Rejected).reasons
        assertTrue(reasons.size >= 3, reasons.toString())
    }

    @Test
    fun `l0 requires valid signature`() {
        val verifier = SignatureVerifier(keyring())
        val admission = PluginAdmission(verifier)
        val module = byteArrayOf(0, 97, 115, 109)
        val m = manifest(PluginLevel.L0_SIGNED, setOf(Capability.LOG), module)
        val unsigned =
            admission.admit(
                PluginBundle(m, module, ByteArray(0)),
                setOf(Capability.LOG),
            )
        assertTrue(unsigned is AdmissionResult.Rejected)
        val signed =
            admission.admit(
                PluginBundle(m, module, verifier.sign(m, key)),
                setOf(Capability.LOG),
            )
        assertTrue(signed is AdmissionResult.Admitted)
    }
}

class CapabilitySandboxTest {
    private fun sandbox(
        granted: Set<Capability>,
        limits: PluginLimits =
            PluginLimits(
                maxFuel = 100L,
                maxDisplayCommands = 2,
                maxLogLines = 1,
                maxOutputBytes = 10,
            ),
    ): CapabilitySandbox = CapabilitySandbox(manifest(), granted, limits)

    @Test
    fun `denied capability throws and is audited`() {
        val box = sandbox(setOf(Capability.LOG))
        box.require(Capability.LOG, "ok")
        assertThrows(CapabilityDeniedException::class.java) {
            box.require(Capability.NETWORK_FETCH)
        }
        assertEquals(1, box.deniedCount())
        assertEquals(2, box.auditTrail().size)
    }

    @Test
    fun `fuel budget enforced`() {
        val box = sandbox(emptySet())
        box.burnFuel(60L)
        assertEquals(40L, box.fuelRemaining)
        assertThrows(FuelExhaustedException::class.java) { box.burnFuel(41L) }
    }

    @Test
    fun `log and output budgets`() {
        val box = sandbox(setOf(Capability.LOG, Capability.EMIT_DISPLAY_LIST))
        assertTrue(box.log("one"))
        assertFalse(box.log("two over budget"))
        box.accountOutput(10)
        assertThrows(OutputBudgetExceededException::class.java) {
            box.accountOutput(1)
        }
        box.accountDisplayCommand()
        box.accountDisplayCommand()
        assertThrows(OutputBudgetExceededException::class.java) {
            box.accountDisplayCommand()
        }
    }
}

class DisplayListTest {
    @Test
    fun `color channels and lerp`() {
        val color = ArgbColor.of(255, 10, 20, 30)
        assertEquals(255, color.alpha)
        assertEquals(10, color.red)
        assertTrue(color.isOpaque)
        assertEquals("#FF0A141E", color.toHexString())
        val mid = ArgbColor.BLACK.lerp(ArgbColor.WHITE, 0.5)
        assertEquals(127, mid.red)
        assertTrue(ArgbColor.TRANSPARENT.isTransparent)
    }

    @Test
    fun `rect operations`() {
        val a = RectF(0f, 0f, 10f, 10f)
        val b = RectF(5f, 5f, 20f, 8f)
        assertEquals(RectF(0f, 0f, 20f, 10f), a.union(b))
        assertEquals(RectF(5f, 5f, 10f, 8f), a.intersect(b))
        assertNull(a.intersect(RectF(20f, 20f, 30f, 30f)))
        assertTrue(a.contains(10f, 10f))
        assertEquals(100f, a.area)
    }

    @Test
    fun `command bounds and well formed`() {
        val rect = FillRect(10f, 10f, 100f, 50f, ArgbColor.WHITE)
        assertEquals(RectF(10f, 10f, 110f, 60f), rect.bounds())
        assertTrue(rect.isWellFormed())
        assertFalse(FillCircle(0f, 0f, -1f, ArgbColor.WHITE).isWellFormed())
        assertFalse(FillRect(Float.NaN, 0f, 1f, 1f, ArgbColor.WHITE).isWellFormed())
        assertNull(PopClip.bounds())
        val polyline =
            DrawPolyline(
                listOf(0f, 0f, 10f, 5f, 20f, 0f),
                2f,
                ArgbColor.BLACK,
                false,
            )
        assertTrue(polyline.isWellFormed())
        assertNotNull(polyline.bounds())
    }

    @Test
    fun `validation catches stack imbalance and malformed`() {
        val unbalanced = DisplayList(listOf(PushClip(0f, 0f, 10f, 10f)))
        assertTrue(unbalanced.validate(100).isNotEmpty())
        val popWithoutPush = DisplayList(listOf(PopTransform))
        assertTrue(popWithoutPush.validate(100).isNotEmpty())
        val malformed =
            DisplayList(
                listOf(FillCircle(0f, 0f, Float.POSITIVE_INFINITY, ArgbColor.WHITE)),
            )
        assertTrue(malformed.validate(100).isNotEmpty())
        val tooMany = DisplayList(List(5) { PopClip })
        assertTrue(tooMany.validate(2).any { it.message.contains("too many") })
        val good =
            DisplayList(
                listOf(
                    PushClip(0f, 0f, 100f, 100f),
                    FillRect(0f, 0f, 10f, 10f, ArgbColor.WHITE),
                    PopClip,
                ),
            )
        assertTrue(good.isValid(100))
        assertEquals(RectF(0f, 0f, 10f, 10f), good.paintBounds())
    }

    @Test
    fun `builder enforces capability budget and nesting`() {
        val m =
            manifest(
                PluginLevel.L2_DISPLAY_LIST,
                setOf(Capability.EMIT_DISPLAY_LIST),
            )
        val box =
            CapabilitySandbox(
                m,
                setOf(Capability.EMIT_DISPLAY_LIST),
                PluginLimits(maxDisplayCommands = 10),
            )
        val list =
            DisplayListBuilder(box)
                .rect(0f, 0f, 100f, 100f, ArgbColor.BLACK)
                .clipped(0f, 0f, 50f, 50f) {
                    circle(25f, 25f, 10f, ArgbColor.WHITE)
                    text("hola", 5f, 20f, 12f, ArgbColor.WHITE)
                }.build()
        assertEquals(5, list.size)
        assertTrue(list.serialize().contains("FillRect"))
        assertEquals(64, list.contentHash().length)

        val denied = CapabilitySandbox(m, emptySet(), PluginLimits())
        assertThrows(CapabilityDeniedException::class.java) {
            DisplayListBuilder(denied).rect(0f, 0f, 1f, 1f, ArgbColor.BLACK)
        }
    }
}

package com.rotalex.videostudio.core.engine.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ImportExportTest {
    @Test
    fun jsonRoundTripCanonical() {
        val value = JsonParser().parse("""{"b":[1,2.5,true,null,"x\n"],"a":{"z":1}}""")
        assertEquals("""{"a":{"z":1},"b":[1,2.5,true,null,"x\n"]}""", value.toJsonString())
        val obj = value as JsonValue.Object
        assertEquals(1L, obj.obj("a")?.number("z"))
    }

    @Test
    fun jsonUnicodeEscapesAndSurrogates() {
        val parsed = JsonParser().parse(""""caf\u00e9 \ud83d\ude00"""") as JsonValue.Text
        assertEquals("café 😀", parsed.value)
        assertEquals(parsed.value, (JsonParser().parse(JsonValue.Text(parsed.value).toJsonString()) as JsonValue.Text).value)
    }

    @Test
    fun jsonRejectsMalformed() {
        val bad = listOf("{", "[1,]", "{'a':1}", "{\"a\":1,\"a\":2}", "01", "1.", "+1", "tru", "\"unterminated", "[1] extra")
        for (input in bad) {
            assertThrows(PlatformException::class.java, { JsonParser().parse(input) }, input)
        }
    }

    @Test
    fun jsonDepthLimit() {
        val deep = "[".repeat(100) + "]".repeat(100)
        assertThrows(PlatformException::class.java) { JsonParser(maxDepth = 10).parse(deep) }
    }

    @Test
    fun bundleRoundTripAndValidation() {
        val project =
            BundleEntity.of(
                "project",
                "p1",
                1000,
                JsonValue.Object(mapOf("name" to JsonValue.Text("Demo"))),
                references = listOf("c1"),
            )
        val character =
            BundleEntity.of(
                "character",
                "c1",
                900,
                JsonValue.Object(mapOf("name" to JsonValue.Text("Hache"))),
            )
        val bundle = ExportBundle.build("bundle-1", 20, 2000, "acc-1", "1.0.0", listOf(project, character))
        assertTrue(bundle.hashMatches())
        val parsed = ExportBundle.fromJson(bundle.toJson())
        assertEquals(bundle.bundleHashHex, parsed.bundleHashHex)
        assertEquals(2, parsed.entities.size)
        assertTrue(validateBundle(parsed, appSchemaVersion = 20).ok)
        assertFalse(validateBundle(parsed, appSchemaVersion = 19).ok)
    }

    @Test
    fun bundleTamperDetected() {
        val entity = BundleEntity.of("preset", "pr1", 1, JsonValue.Object(mapOf("x" to JsonValue.Number("1"))))
        val bundle = ExportBundle.build("b1", 20, 1, "acc", "1.0", listOf(entity))
        val tamperedEntity = entity.copy(payloadJson = """{"x":2}""")
        val tampered = bundle.copy(entities = listOf(tamperedEntity))
        val validation = validateBundle(tampered, appSchemaVersion = 20)
        assertFalse(validation.ok)
        assertTrue(validation.problems.any { it.contains("hash") })
    }

    @Test
    fun importStrategies() {
        val entity = BundleEntity.of("project", "p1", 2000, JsonValue.Object(emptyMap()))
        val fresh = BundleEntity.of("project", "p2", 2000, JsonValue.Object(emptyMap()))
        val bundle = ExportBundle.build("b1", 20, 1, "acc", "1.0", listOf(entity, fresh))
        val existing = mapOf(("project" to "p1") to 1000L)
        assertEquals(ImportAction.SKIP, planImport(bundle, existing, ConflictStrategy.SKIP).steps.first { it.entity.id == "p1" }.action)
        assertEquals(
            ImportAction.UPDATE,
            planImport(bundle, existing, ConflictStrategy.OVERWRITE).steps.first { it.entity.id == "p1" }.action,
        )
        assertEquals(
            ImportAction.UPDATE,
            planImport(bundle, existing, ConflictStrategy.NEWER_WINS).steps.first { it.entity.id == "p1" }.action,
        )
        assertEquals(ImportAction.CREATE, planImport(bundle, existing, ConflictStrategy.SKIP).steps.first { it.entity.id == "p2" }.action)
        val duplicate = planImport(bundle, existing, ConflictStrategy.DUPLICATE)
        val duplicatedStep = duplicate.steps.first { it.entity.id == "p1" }
        assertEquals(ImportAction.DUPLICATE_AS, duplicatedStep.action)
        assertNotEquals("p1", duplicatedStep.targetId)
        assertEquals(listOf(duplicatedStep.targetId), remapReferences(listOf("p1"), duplicate.idRemapping))
        assertTrue(planImport(bundle, existing, ConflictStrategy.FAIL).aborted)
    }

    @Test
    fun importOrderDependenciesFirst() {
        val project = BundleEntity.of("project", "p1", 1, JsonValue.Object(emptyMap()), references = listOf("c1"))
        val character = BundleEntity.of("character", "c1", 1, JsonValue.Object(emptyMap()))
        val ordered = importOrder(listOf(project, character))
        assertEquals(listOf("c1", "p1"), ordered.map { it.id })
        val cyclicA = BundleEntity.of("project", "a", 1, JsonValue.Object(emptyMap()), references = listOf("b"))
        val cyclicB = BundleEntity.of("project", "b", 1, JsonValue.Object(emptyMap()), references = listOf("a"))
        assertThrows(PlatformException::class.java) { importOrder(listOf(cyclicA, cyclicB)) }
    }
}

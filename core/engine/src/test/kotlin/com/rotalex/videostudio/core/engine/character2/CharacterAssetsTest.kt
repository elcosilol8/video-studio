package com.rotalex.videostudio.core.engine.character2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CharacterAssetsTest {
    @Test fun videoFrameSelectionLoops() {
        val asset =
            CharacterAsset(
                id = "hair",
                kind = CharacterAssetKind.VIDEO_ALPHA,
                sourcePath = "hair.webm",
                designWidth = 200.0,
                designHeight = 300.0,
                frameCount = 30,
                frameRate = 30.0,
            )
        assertEquals(0, asset.frameAtTime(0.0))
        assertEquals(15, asset.frameAtTime(0.5))
        assertEquals(0, asset.frameAtTime(1.0))
        assertEquals(1.0, asset.loopDurationSeconds(), 1e-9)
    }

    @Test fun pingPongPlayback() {
        val asset =
            CharacterAsset(
                id = "cloth",
                kind = CharacterAssetKind.VIDEO_ALPHA,
                sourcePath = "cloth.webm",
                designWidth = 100.0,
                designHeight = 100.0,
                frameCount = 5,
                frameRate = 10.0,
                loopMode = VideoLoopMode.PING_PONG,
            )
        assertEquals(4, asset.frameAtTime(0.4))
        assertEquals(3, asset.frameAtTime(0.5))
        assertEquals(0, asset.frameAtTime(0.8))
    }

    @Test fun libraryValidationCatchesProblems() {
        val library = CharacterAssetLibrary()
        library.register(
            CharacterAsset(
                id = "body",
                kind = CharacterAssetKind.PNG_ALPHA,
                sourcePath = "",
                designWidth = 400.0,
                designHeight = 800.0,
                alphaMode = AlphaMode.OPAQUE,
            ),
        )
        val issues = library.validate()
        assertTrue(issues.any { it.severity == AssetIssue.Severity.ERROR })
        assertTrue(issues.any { it.message.contains("opaque") })
        assertThrows(IllegalArgumentException::class.java) {
            library.register(
                CharacterAsset(
                    id = "body",
                    kind = CharacterAssetKind.VECTOR,
                    sourcePath = "x.svg",
                    designWidth = 10.0,
                    designHeight = 10.0,
                ),
            )
        }
    }

    @Test fun alphaBoundsAndCoverage() {
        val pixels = IntArray(10 * 10)
        for (y in 2..5) {
            for (x in 3..6) {
                pixels[y * 10 + x] = 0xFF112233.toInt()
            }
        }
        val bounds = AlphaAnalysis.contentBounds(pixels, 10, 10)!!
        assertEquals(Rect2(3.0, 2.0, 4.0, 4.0), bounds)
        val (coverage, meanAlpha) = AlphaAnalysis.coverage(pixels)
        assertEquals(0.16, coverage, 1e-9)
        assertEquals(0.16, meanAlpha, 1e-9)
        val centroid = AlphaAnalysis.centroid(pixels, 10, 10)
        assertEquals(4.5, centroid.x, 1e-9)
        assertEquals(3.5, centroid.y, 1e-9)
        assertNull(AlphaAnalysis.contentBounds(IntArray(100), 10, 10))
    }

    @Test fun premultiplyRoundTrip() {
        val pixels =
            intArrayOf(
                (128 shl 24) or (200 shl 16) or (100 shl 8) or 50,
                0xFF804020.toInt(),
                0,
            )
        val restored = AlphaAnalysis.unpremultiply(AlphaAnalysis.premultiply(pixels))
        assertEquals(200.0, ((restored[0] shr 16) and 0xFF).toDouble(), 2.0)
        assertEquals(pixels[1], restored[1])
        assertEquals(0, restored[2])
    }

    @Test fun colorKeyRemovesGreen() {
        val green = 0xFF00FF00.toInt()
        val red = 0xFFFF0000.toInt()
        val keyed = AlphaAnalysis.applyColorKey(intArrayOf(green, red), green)
        assertEquals(0, (keyed[0] ushr 24) and 0xFF)
        assertEquals(255, (keyed[1] ushr 24) and 0xFF)
    }

    @Test fun vectorAssetPaletteAndRecolor() {
        val data =
            VectorAssetData(
                "shirt",
                listOf(
                    VectorShape(
                        commands =
                            listOf(
                                VectorCommand.MoveTo(Point2(0.0, 0.0)),
                                VectorCommand.LineTo(Point2(10.0, 0.0)),
                                VectorCommand.LineTo(Point2(10.0, 10.0)),
                                VectorCommand.Close,
                            ),
                        fillArgb = 0xFFFF0000.toInt(),
                    ),
                ),
            )
        assertEquals(setOf(0xFFFF0000.toInt()), data.palette())
        val recolored = data.recolored(0xFFFF0000.toInt(), 0xFF0000FF.toInt())
        assertEquals(setOf(0xFF0000FF.toInt()), recolored.palette())
        assertNotNull(data.bounds())
    }
}

class SkinsTest {
    private fun library(): CharacterAssetLibrary {
        val library = CharacterAssetLibrary()
        for (id in listOf("body_base", "shirt_red", "shirt_blue", "hat")) {
            library.register(
                CharacterAsset(
                    id = id,
                    kind = CharacterAssetKind.PNG_ALPHA,
                    sourcePath = "$id.png",
                    designWidth = 200.0,
                    designHeight = 300.0,
                ),
            )
        }
        return library
    }

    private val slots =
        listOf(
            CharacterSlot("torso", defaultAssetId = "body_base", required = true, drawOrder = 1),
            CharacterSlot("shirt", drawOrder = 2),
            CharacterSlot("head", required = true, drawOrder = 3),
        )

    @Test fun skinStackOverridesAndHides() {
        val base =
            CharacterSkin(
                "base",
                "Base",
                attachments =
                    mapOf(
                        "torso" to SlotAttachment("torso", "body_base"),
                        "shirt" to SlotAttachment("shirt", "shirt_red"),
                    ),
            )
        val outfit =
            CharacterSkin(
                "outfit",
                "Outfit",
                attachments = mapOf("shirt" to SlotAttachment("shirt", "shirt_blue")),
            )
        val noShirt = CharacterSkin("bare", "Bare", hiddenSlots = setOf("shirt"))
        assertEquals(
            "shirt_blue",
            SkinStack(listOf(base, outfit)).attachment("shirt")!!.assetId,
        )
        assertNull(SkinStack(listOf(base, noShirt)).attachment("shirt"))
    }

    @Test fun validationFindsMissingRequiredAndUnknownAsset() {
        val skin =
            CharacterSkin(
                "broken",
                "Broken",
                attachments = mapOf("shirt" to SlotAttachment("shirt", "nope")),
            )
        val issues = SkinValidator.validate(skin, slots, library())
        assertTrue(issues.any { it.message.contains("not in library") })
        assertTrue(issues.any { it.slotName == "head" && it.isError })
    }

    @Test fun defaultsFillMissingSlots() {
        val skin = CharacterSkin("s", "S")
        val filled = SkinValidator.withDefaults(skin, slots)
        assertEquals("body_base", filled.attachments["torso"]!!.assetId)
    }

    @Test fun paletteSwapAndTint() {
        val pixels = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt())
        val swapped =
            SkinColor.applyPaletteSwap(
                pixels,
                mapOf(0xFFFF0000.toInt() to 0xFF0000FF.toInt()),
            )
        assertEquals(0xFF0000FF.toInt(), swapped[0])
        assertEquals(pixels[1], swapped[1])
        val tinted =
            SkinColor.applyTint(
                intArrayOf(0xFFFFFFFF.toInt()),
                0xFF808080.toInt(),
            )
        assertEquals(128, (tinted[0] shr 16) and 0xFF)
    }

    @Test fun hueRotationCycles() {
        val red = 0xFFFF0000.toInt()
        val green = SkinColor.rotateHuePixel(red, 120.0)
        assertTrue(((green shr 8) and 0xFF) > 200)
        val back = SkinColor.rotateHuePixel(red, 360.0)
        assertEquals(255.0, ((back shr 16) and 0xFF).toDouble(), 2.0)
    }

    @Test fun resolvePartsDrawOrder() {
        val library = library()
        library.register(
            CharacterAsset(
                id = "head_base",
                kind = CharacterAssetKind.PNG_ALPHA,
                sourcePath = "head.png",
                designWidth = 150.0,
                designHeight = 150.0,
            ),
        )
        val skin =
            CharacterSkin(
                "full",
                "Full",
                attachments =
                    mapOf(
                        "head" to SlotAttachment("head", "head_base"),
                        "shirt" to SlotAttachment("shirt", "shirt_red"),
                        "torso" to SlotAttachment("torso", "body_base"),
                    ),
            )
        val parts = resolveSkinParts(SkinStack(listOf(skin)), slots, library)
        assertEquals(listOf("torso", "shirt", "head"), parts.map { it.slot.name })
        val bounds =
            characterBounds(
                parts,
                mapOf(
                    "torso" to Point2(100.0, 200.0),
                    "shirt" to Point2(100.0, 200.0),
                    "head" to Point2(100.0, 80.0),
                ),
            )
        assertNotNull(bounds)
        assertTrue(bounds!!.height > 200.0)
    }
}

class AtlasTest {
    @Test fun packsWithoutOverlap() {
        val sprites =
            (0 until 40).map { i ->
                SpriteSpec("sprite$i", 20 + (i * 37) % 90, 20 + (i * 53) % 70)
            }
        val result = AtlasPacker(maxWidth = 512, maxHeight = 512).pack(sprites)
        assertEquals(40, result.entries.size)
        assertTrue(result.unpacked.isEmpty())
        for (i in result.entries.indices) {
            for (j in i + 1 until result.entries.size) {
                assertFalse(
                    result.entries[i].rect.intersects(result.entries[j].rect),
                    "entries $i and $j overlap",
                )
            }
        }
        assertTrue(result.occupancy > 0.3)
    }

    @Test fun packingIsDeterministic() {
        val sprites = (0 until 25).map { SpriteSpec("s$it", 30 + it * 3, 40) }
        val first = AtlasPacker().pack(sprites)
        val second = AtlasPacker().pack(sprites.reversed())
        assertEquals(first.entries, second.entries)
    }

    @Test fun oversizedSpriteIsUnpacked() {
        val result =
            AtlasPacker(maxWidth = 128, maxHeight = 128)
                .pack(listOf(SpriteSpec("huge", 500, 500), SpriteSpec("small", 10, 10)))
        assertEquals(listOf("huge"), result.unpacked)
        assertEquals(1, result.entries.size)
    }

    @Test fun multiAtlasSplits() {
        val sprites = (0 until 30).map { SpriteSpec("s$it", 100, 100) }
        val atlases = AtlasPacker(maxWidth = 256, maxHeight = 256).packMulti(sprites)
        assertTrue(atlases.size > 1)
        assertEquals(30, atlases.sumOf { it.entries.size })
    }

    @Test fun trimAndBuildPixels() {
        val pixels = IntArray(20 * 20)
        for (y in 5..14) for (x in 5..14) pixels[y * 20 + x] = 0xFFFF0000.toInt()
        val spec = trimSprite("part", pixels, 20, 20)!!
        assertEquals(10, spec.width)
        assertEquals(5, spec.trimOffsetX)
        val result = AtlasPacker(powerOfTwo = false).pack(listOf(spec))
        val atlas =
            buildAtlasPixels(
                result,
                mapOf("part" to pixels),
                mapOf("part" to (20 to 20)),
            )
        val entry = result.entries[0]
        val center =
            atlas[
                (entry.rect.y + 5) * result.atlasWidth + entry.rect.x + 5,
            ]
        assertEquals(0xFFFF0000.toInt(), center)
    }

    @Test fun powerOfTwoSizing() {
        assertEquals(1, nextPowerOfTwo(1))
        assertEquals(128, nextPowerOfTwo(100))
        assertEquals(256, nextPowerOfTwo(256))
    }
}

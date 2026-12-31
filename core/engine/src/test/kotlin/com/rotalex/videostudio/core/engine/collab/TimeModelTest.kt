package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TimeModelTest {
    @Test fun `frame rate conversions round trip`() {
        val rate = FrameRate.FPS_29_97
        assertEquals(30, rate.nominalFps)
        for (frame in listOf(0L, 1L, 30L, 1798L, 107_892L)) {
            assertEquals(frame, rate.microsToFrames(rate.framesToMicros(frame)), "frame $frame")
        }
        assertEquals(1_000_000L, FrameRate.FPS_25.framesToMicros(25))
        assertEquals(25L, FrameRate.FPS_25.microsToFrames(1_000_000L))
    }

    @Test fun `micros to frame floor is the visible frame`() {
        val rate = FrameRate.FPS_25 // 40ms per frame
        assertEquals(0L, rate.microsToFrameFloor(0))
        assertEquals(0L, rate.microsToFrameFloor(39_999))
        assertEquals(1L, rate.microsToFrameFloor(40_000))
        assertEquals(24L, rate.microsToFrameFloor(999_999))
    }

    @Test fun `timecode format and parse`() {
        val rate = FrameRate.FPS_25
        assertEquals("00:00:00:00", rate.timecode(0))
        assertEquals("00:01:02:03", rate.timecode((62 * 25 + 3).toLong()))
        assertEquals("01:00:00:00", rate.timecode(3600L * 25))
        assertEquals(62L * 25 + 3, rate.parseTimecode("00:01:02:03"))
        assertEquals(62L * 25 + 3, rate.parseTimecode("01:02:03"))
        assertNull(rate.parseTimecode("00:00:60:00"))
        assertNull(rate.parseTimecode("00:00:00:25"))
        assertNull(rate.parseTimecode("not-a-timecode"))
        assertNull(rate.parseTimecode("1:2"))
    }

    @Test fun `ofFps snaps broadcast rates`() {
        assertEquals(FrameRate.FPS_29_97, FrameRate.ofFps(29.97))
        assertEquals(FrameRate.FPS_23_976, FrameRate.ofFps(23.976))
        assertEquals(FrameRate.FPS_30, FrameRate.ofFps(30.0))
        assertEquals(FrameRate(48, 1), FrameRate.ofFps(48.0).reduced())
    }

    @Test fun `convert frame between rates preserves time`() {
        val frame25 = FrameRate.FPS_25.convertFrame(250, FrameRate.FPS_50)
        assertEquals(500L, frame25)
        val back = FrameRate.FPS_50.convertFrame(frame25, FrameRate.FPS_25)
        assertEquals(250L, back)
    }

    @Test fun `frame range algebra`() {
        val a = FrameRange(10, 20)
        val b = FrameRange(15, 30)
        assertEquals(11L, a.lengthFrames)
        assertTrue(15L in a)
        assertFalse(21L in a)
        assertEquals(FrameRange(15, 20), a.intersect(b))
        assertEquals(FrameRange(10, 30), a.union(b))
        assertNull(a.union(FrameRange(25, 30)))
        assertEquals(FrameRange(10, 30), a.span(FrameRange(25, 30)))
        assertTrue(a.isAdjacentTo(FrameRange(21, 25)))
        assertEquals(FrameRange(10, 25), a.union(FrameRange(21, 25)))
        assertEquals(5L, a.distanceTo(25))
        assertEquals(0L, a.distanceTo(12))
        assertEquals(20L, a.nearestFrame(99))
        assertEquals(545, a.overlapPermille(b)) // 6/11
    }

    @Test fun `range split and subtract`() {
        val range = FrameRange(10, 30)
        val (left, right) = range.splitAt(20)
        assertEquals(FrameRange(10, 19), left)
        assertEquals(FrameRange(20, 30), right)
        assertEquals(null to range, range.splitAt(10))
        assertEquals(range to null, range.splitAt(31))
        assertEquals(
            listOf(FrameRange(10, 14), FrameRange(21, 30)),
            range.subtract(FrameRange(15, 20)),
        )
        assertEquals(emptyList<FrameRange>(), range.subtract(FrameRange(0, 100)))
        assertEquals(listOf(range), range.subtract(FrameRange(40, 50)))
    }

    @Test fun `mergeAll and covered frames`() {
        val ranges = listOf(FrameRange(30, 40), FrameRange(0, 10), FrameRange(5, 20), FrameRange(41, 50))
        assertEquals(listOf(FrameRange(0, 20), FrameRange(30, 50)), FrameRange.mergeAll(ranges))
        assertEquals(42L, FrameRange.coveredFrames(ranges))
        assertEquals(0L, FrameRange.coveredFrames(emptyList()))
    }

    @Test fun `shift clamped never goes negative`() {
        assertEquals(FrameRange(0, 10), FrameRange(5, 15).shiftClamped(-20))
        assertThrows(IllegalArgumentException::class.java) { FrameRange(5, 15).shift(-20) }
        assertEquals(FrameRange(0, 30), FrameRange(10, 20).expand(50, 10))
    }

    @Test fun `invalid ranges and rates rejected`() {
        assertThrows(IllegalArgumentException::class.java) { FrameRange(10, 5) }
        assertThrows(IllegalArgumentException::class.java) { FrameRange(-1, 5) }
        assertThrows(IllegalArgumentException::class.java) { FrameRate(0, 1) }
        assertThrows(IllegalArgumentException::class.java) { Anchor.FrameAnchor(-1) }
        assertThrows(IllegalArgumentException::class.java) {
            Anchor.ElementAnchor("el", xPermille = 1001)
        }
    }

    @Test fun `anchor ordering puts global last`() {
        val anchors =
            listOf(
                Anchor.GlobalAnchor,
                Anchor.FrameAnchor(50),
                Anchor.RangeAnchor(FrameRange(10, 20)),
                Anchor.FrameAnchor(10),
            )
        val sorted = anchors.sortedWith(AnchorOrdering)
        assertEquals(Anchor.FrameAnchor(10), sorted[0])
        assertEquals(Anchor.GlobalAnchor, sorted.last())
    }

    @Test fun `ids validated`() {
        assertThrows(IllegalArgumentException::class.java) { UserId("") }
        assertThrows(IllegalArgumentException::class.java) { UserId("has space") }
        assertThrows(IllegalArgumentException::class.java) { UserId("-leading") }
        assertEquals("a.b_c-1", UserId("a.b_c-1").value)
    }

    @Test fun `role capability matrix`() {
        assertTrue(RolePermissions.can(Role.REVIEWER, Capability.POST_COMMENT))
        assertFalse(RolePermissions.can(Role.REVIEWER, Capability.EDIT_TIMELINE))
        assertTrue(RolePermissions.can(Role.EDITOR, Capability.EDIT_TIMELINE))
        assertFalse(RolePermissions.can(Role.ADMIN, Capability.FORCE_MERGE))
        assertTrue(RolePermissions.can(Role.OWNER, Capability.FORCE_MERGE))
        assertEquals(Role.REVIEWER, RolePermissions.minimumRole(Capability.APPROVE_GATE))
        assertEquals(Role.GUEST, RolePermissions.minimumRole(Capability.VIEW_VIDEO))
        assertTrue(Role.EDITOR.atLeast(Role.REVIEWER))
        assertEquals(Role.ADMIN, Role.EDITOR.max(Role.ADMIN))
    }

    @Test fun `outcome combinators`() {
        val okOutcome: Outcome<Int> = ok(2)
        assertEquals(4, okOutcome.map { it * 2 }.valueOrNull())
        val errOutcome: Outcome<Int> = err(CollabError.Validation("x", "bad"))
        assertNull(errOutcome.map { it * 2 }.valueOrNull())
        assertEquals(-1, errOutcome.getOrElse { -1 })
        assertEquals(listOf(1, 2), listOf(ok(1), ok(2)).sequence().valueOrNull())
        assertTrue(listOf(ok(1), errOutcome).sequence() is Outcome.Err)
    }

    @Test fun `stable hash and seeded random are deterministic`() {
        assertEquals(StableHash.hex("editor"), StableHash.hex("editor"))
        assertNotEquals(StableHash.hex("editor"), StableHash.hex("reviewer"))
        assertTrue(StableHash.bucket("x", 12) in 0..11)
        val a = SeededRandom(42)
        val b = SeededRandom(42)
        assertEquals((1..10).map { a.nextInt(1000) }, (1..10).map { b.nextInt(1000) })
        val shuffled = SeededRandom(7).shuffled(listOf("a", "b", "c", "d"))
        assertEquals(setOf("a", "b", "c", "d"), shuffled.toSet())
    }

    @Test fun `humanize durations`() {
        assertEquals("30s", TimeUnits.humanize(TimeUnits.minutes(0) + 30_000_000L))
        assertEquals("45m", TimeUnits.humanize(TimeUnits.minutes(45)))
        assertEquals("2h 15m", TimeUnits.humanize(TimeUnits.hours(2) + TimeUnits.minutes(15)))
        assertEquals("3d", TimeUnits.humanize(TimeUnits.days(3)))
        assertEquals("-1h", TimeUnits.humanize(-TimeUnits.hours(1)))
    }
}

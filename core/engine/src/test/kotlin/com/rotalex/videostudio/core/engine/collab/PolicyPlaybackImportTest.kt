package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PolicyPlaybackImportTest {
    @Test fun `token bucket limits and refills`() {
        val bucket =
            TokenBucket(
                capacity = 3,
                refillTokens = 1,
                refillPeriodMicros = TimeUnits.MICROS_PER_MINUTE,
                startMicros = Fixtures.T0,
            )
        repeat(3) { assertTrue(bucket.tryAcquire(Fixtures.T0)) }
        assertFalse(bucket.tryAcquire(Fixtures.T0))
        assertTrue(bucket.waitMicros(Fixtures.T0) > 0)
        assertTrue(bucket.tryAcquire(Fixtures.T0 + TimeUnits.minutes(1)))
        assertEquals(3, bucket.available(Fixtures.T0 + TimeUnits.minutes(10)))
    }

    @Test fun `rate limiter per user`() {
        val limiter = RateLimiter(commentCapacity = 2, commentRefillPerMinute = 1)
        assertTrue(limiter.allowComment(Fixtures.editor, Fixtures.T0))
        assertTrue(limiter.allowComment(Fixtures.editor, Fixtures.T0))
        assertFalse(limiter.allowComment(Fixtures.editor, Fixtures.T0))
        assertTrue(limiter.allowComment(Fixtures.reviewer, Fixtures.T0))
    }

    @Test fun `content policy checks`() {
        val okCheck = ContentPolicy.checkComment("please fix https://example.com/ref", emptyList())
        assertTrue(okCheck.allowed)
        val badAttachment =
            Attachment(
                AttachmentId("a"),
                "evil.exe",
                "application/x-msdownload",
                100,
                "hash",
            )
        assertFalse(ContentPolicy.checkComment("hi", listOf(badAttachment)).allowed)
        val huge =
            Attachment(
                AttachmentId("b"),
                "big.png",
                "image/png",
                ContentPolicy.MAX_ATTACHMENT_BYTES + 1,
                "hash",
            )
        assertFalse(ContentPolicy.checkComment("hi", listOf(huge)).allowed)
        assertFalse(
            ContentPolicy
                .checkComment(
                    "THIS IS ALL CAPS AND IT IS VERY LONG INDEED YES",
                    emptyList(),
                ).allowed,
        )
        assertEquals(
            listOf("https://example.com/a"),
            ContentPolicy.extractLinks("see https://example.com/a."),
        )
    }

    @Test fun `duplicate detection`() {
        val thread = Fixtures.thread(body = "Fix the audio please")
        assertTrue(
            ContentPolicy.isDuplicate(
                "fix the audio please!",
                Fixtures.reviewer,
                thread,
                Fixtures.T0 + TimeUnits.minutes(1),
            ),
        )
        assertFalse(
            ContentPolicy.isDuplicate(
                "fix the audio please",
                Fixtures.editor,
                thread,
                Fixtures.T0 + TimeUnits.minutes(1),
            ),
        )
        assertFalse(
            ContentPolicy.isDuplicate(
                "fix the audio please",
                Fixtures.reviewer,
                thread,
                Fixtures.T0 + TimeUnits.hours(2),
            ),
        )
        assertEquals(1000, ContentPolicy.similarityPermille("audio dip", "audio dip"))
        assertTrue(ContentPolicy.similarityPermille("audio dip", "color grade") < 300)
        val candidates =
            ContentPolicy.duplicateCandidates(
                "Fix the audio dip",
                Anchor.RangeAnchor(FrameRange(110, 150)),
                listOf(Fixtures.thread(title = "Fix the audio dip")),
            )
        assertEquals(1, candidates.size)
    }

    @Test fun `markers cluster and navigate`() {
        val threads =
            listOf(
                Fixtures.thread(id = "a", anchor = Anchor.FrameAnchor(100)),
                Fixtures.thread(
                    id = "b",
                    anchor = Anchor.FrameAnchor(110),
                    kind = CommentKind.BLOCKER,
                ),
                Fixtures.thread(
                    id = "c",
                    anchor = Anchor.FrameAnchor(500),
                    status = ThreadStatus.RESOLVED,
                ),
                Fixtures.thread(id = "d", anchor = Anchor.GlobalAnchor),
            )
        val markers = MarkerBuilder.build(threads, clusterWindowFrames = 25)
        assertEquals(2, markers.size)
        assertTrue(markers.first().hasBlocker)
        assertEquals(2, markers.first().openCount)
        assertEquals(1, markers.last().resolvedCount)
        assertEquals(500L, MarkerBuilder.nextMarker(markers, 200)!!.frame)
        assertEquals(100L, MarkerBuilder.previousMarker(markers, 200)!!.frame)
        assertNotNull(MarkerBuilder.markerAt(markers, 105, toleranceFrames = 10))
    }

    @Test fun `review playlist navigation`() {
        val threads =
            listOf(
                Fixtures.thread(id = "b", anchor = Anchor.FrameAnchor(300)),
                Fixtures.thread(id = "a", anchor = Anchor.FrameAnchor(100)),
                Fixtures.thread(
                    id = "done",
                    anchor = Anchor.FrameAnchor(200),
                    status = ThreadStatus.RESOLVED,
                ),
            )
        val playlist = ReviewPlaylist(threads)
        assertEquals(2, playlist.size)
        assertEquals("a", playlist.next()!!.id.value)
        assertEquals("b", playlist.next()!!.id.value)
        assertNull(playlist.next())
        assertEquals("a", playlist.previous()!!.id.value)
        assertEquals("b", playlist.seek(250)!!.id.value)
        assertEquals(1000, playlist.progressPermille())
        assertEquals(listOf(100L, 300L), playlist.frames())
    }

    @Test fun `chapters and padded ranges`() {
        val threads =
            listOf(
                Fixtures.thread(id = "a", anchor = Anchor.FrameAnchor(50)),
                Fixtures.thread(id = "b", anchor = Anchor.FrameAnchor(150)),
            )
        val chapters = ChapterBuilder.equalChapters(200, 100, threads)
        assertEquals(2, chapters.size)
        assertEquals(1, chapters[0].threadCount)
        val ranges = ReviewRanges.paddedRanges(threads, contextFrames = 60, timelineFrames = 200)
        assertEquals(1, ranges.size) // padded ranges merge
        assertEquals(200L, ReviewRanges.totalReviewFrames(threads, 60, 200))
    }

    @Test fun `version diff`() {
        val before =
            VersionSnapshot(
                "v1",
                "h1",
                listOf(
                    Fixtures.thread(id = "a", kind = CommentKind.BLOCKER),
                    Fixtures.thread(id = "b"),
                    Fixtures.thread(id = "c", status = ThreadStatus.RESOLVED),
                ),
            )
        val after =
            VersionSnapshot(
                "v2",
                "h2",
                listOf(
                    Fixtures.thread(id = "a", kind = CommentKind.BLOCKER, status = ThreadStatus.RESOLVED),
                    Fixtures.thread(id = "b"),
                    Fixtures.thread(id = "c", status = ThreadStatus.REOPENED),
                    Fixtures.thread(id = "d"),
                ),
            )
        val diff = VersionDiffer.diff(before, after)
        assertEquals(listOf(ThreadId("a")), diff.resolvedBetween)
        assertEquals(listOf(ThreadId("c")), diff.reopenedBetween)
        assertEquals(listOf(ThreadId("d")), diff.newThreads)
        assertEquals(listOf(ThreadId("b")), diff.carriedOpen)
        assertEquals(1, diff.blockersBefore)
        assertEquals(0, diff.blockersAfter)
        assertTrue(diff.summary().contains("v1 -> v2"))
        assertEquals(1000, VersionDiffer.readinessPermille(emptyList(), emptyList()))
        assertTrue(VersionDiffer.readinessPermille(before.threads, emptyList()) < 800)
    }

    @Test fun `working hours math`() {
        // 2023-11-14T22:13:20Z is Fixtures.T0; use epoch-day arithmetic:
        // day 0 = Thursday 1970-01-01.
        assertEquals(Weekday.THURSDAY, Weekday.ofEpochDay(0))
        assertEquals(Weekday.MONDAY, Weekday.ofEpochDay(4))
        val hours = WorkingHours(utcOffsetMinutes = 0)
        val monday9am = 4 * TimeUnits.MICROS_PER_DAY + TimeUnits.hours(9)
        assertTrue(hours.isWorkingTime(monday9am))
        val saturday = 2 * TimeUnits.MICROS_PER_DAY + TimeUnits.hours(10)
        assertFalse(hours.isWorkingTime(saturday))
        // Friday 17:00 + 2 working hours = Monday 10:00.
        val friday17 = 1 * TimeUnits.MICROS_PER_DAY + TimeUnits.hours(17)
        val result = hours.addWorkingMinutes(friday17, 120)
        assertEquals(4 * TimeUnits.MICROS_PER_DAY + TimeUnits.hours(10), result)
        assertEquals(120L, hours.workingMinutesBetween(friday17, result))
        assertEquals(0L, hours.workingMinutesBetween(result, friday17))
    }

    @Test fun `deadline planner and overload`() {
        val hours = WorkingHours()
        val monday9am = 4 * TimeUnits.MICROS_PER_DAY + TimeUnits.hours(9)
        val reviewers =
            listOf(
                ReviewerAvailability(Fixtures.reviewer, hours),
                ReviewerAvailability(
                    Fixtures.client,
                    hours,
                    awayEpochDays = setOf(4L),
                ), // away Monday
            )
        val deadline = DeadlinePlanner.suggestDeadline(reviewers, monday9am, 60)
        // Client starts Tuesday 09:00, needs 1h -> Tuesday 10:00.
        assertEquals(5 * TimeUnits.MICROS_PER_DAY + TimeUnits.hours(10), deadline)

        val rounds = (1..4).map { Fixtures.round(id = "r$it") }
        val overloaded =
            DeadlinePlanner.overloaded(
                rounds,
                listOf(
                    ReviewerAvailability(Fixtures.reviewer, hours, maxConcurrentRounds = 3),
                ),
            )
        assertEquals(listOf(Fixtures.reviewer), overloaded)
    }

    @Test fun `csv parser handles quotes and newlines`() {
        val csv = "a,b\n\"x,y\",\"line1\nline2\"\nplain,\"say \"\"hi\"\"\""
        val rows = CsvParser.parse(csv)
        assertEquals(3, rows.size)
        assertEquals(listOf("x,y", "line1\nline2"), rows[1])
        assertEquals("say \"hi\"", rows[2][1])
        assertEquals("\"x,y\",plain", CsvParser.writeRow(listOf("x,y", "plain")))
    }

    @Test fun `csv import maps columns and statuses`() {
        val csv =
            """
            title,comment,author,timecode,status,assignee
            Audio dip,"Dip at intro, please fix",Jane Doe,00:00:04:00,open,editor
            Color,Too warm,jane@example.com,00:00:08:00,resolved,
            ,,ghost,,open,
            """.trimIndent()
        val report =
            ReviewImporter.importCsv(
                csv,
                Fixtures.video,
                FrameRate.FPS_25,
                Fixtures.T0,
                SequentialIdGenerator(),
            )
        assertEquals(2, report.importedCount)
        assertEquals(1, report.skipped.size)
        val first = report.threads[0]
        assertEquals(100L, first.anchor.range!!.start)
        assertEquals(UserId("jane-doe"), first.createdBy)
        assertEquals(Fixtures.editor, first.assigneeId)
        assertEquals(ThreadStatus.RESOLVED, report.threads[1].status)
        assertEquals(UserId("jane"), report.threads[1].createdBy)
    }

    @Test fun `webhook signing retry and dispatch`() {
        val secret = "0123456789abcdef-secret"
        val payload =
            WebhookPayloads.forThread(
                WebhookEventKind.THREAD_CREATED,
                Fixtures.thread(),
                Fixtures.T0,
            )
        val signature = WebhookSigner.sign(secret, payload)
        assertTrue(WebhookSigner.verify(secret, payload, signature))
        assertFalse(WebhookSigner.verify(secret, payload + "x", signature))
        assertFalse(WebhookSigner.verify("wrong-secret-0123456", payload, signature))

        val dispatcher = WebhookDispatcher()
        assertTrue(
            dispatcher
                .subscribe(
                    WebhookSubscription(
                        "sub-1",
                        Fixtures.video,
                        "https://example.com/hook",
                        secret,
                    ),
                ).isOk,
        )
        assertThrows(IllegalArgumentException::class.java) {
            WebhookSubscription("sub-2", null, "http://example.com/hook", secret)
        }
        val planned =
            dispatcher.plan(
                WebhookEventKind.THREAD_CREATED,
                Fixtures.video,
                payload,
                Fixtures.T0,
            )
        assertEquals(1, planned.size)
        assertEquals(signature, planned.first().signatureHex)
        // Failure schedules a retry; success does not.
        dispatcher.recordResult(planned.first().id, 500, Fixtures.T0)
        val dueLater = dispatcher.dueDeliveries(Fixtures.T0 + TimeUnits.hours(1))
        assertEquals(1, dueLater.size)
        assertEquals(2, dueLater.first().attempt)
        dispatcher.recordResult(dueLater.first().id, 200, Fixtures.T0 + TimeUnits.hours(1))
        assertTrue(dispatcher.dueDeliveries(Fixtures.T0 + TimeUnits.days(1)).isEmpty())

        assertNotNull(RetrySchedule.delayMicros("d1", 1))
        assertNull(RetrySchedule.delayMicros("d1", RetrySchedule.MAX_ATTEMPTS + 1))
        // Deterministic jitter.
        assertEquals(RetrySchedule.delayMicros("d1", 2), RetrySchedule.delayMicros("d1", 2))
    }
}

package com.rotalex.videostudio.core.engine.encode
import com.rotalex.videostudio.core.engine.segments.FrameRate
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PipeAndDecisionTest {
    private fun plan(frames: Long = 900L): RawVideoPipePlan = RawVideoPipePlan(1080, 1920, PixelFormats.YUV420P, FrameRate.FPS_30, frames)

    @Test fun pipeSizes() {
        assertEquals(3110400L, plan().frameBytes)
        assertEquals(3110400L * 900L, plan().totalBytes)
        assertEquals(3110400.0 * 30.0, plan().realtimeBytesPerSecond(), 1.0)
        assertTrue(plan().isExportLegal)
    }

    @Test fun pipeArguments() {
        val args = plan().ffmpegInputArguments()
        assertEquals(listOf("-f", "rawvideo"), args.take(2))
        assertTrue(args.contains("yuv420p"))
        assertTrue(args.contains("1080x1920"))
        assertTrue(args.contains("30/1"))
        assertEquals("pipe:0", args.last())
    }

    @Test fun dropFramesNotExportLegal() {
        val preview = plan().copy(backpressure = PipeBackpressure.DROP_FRAMES_PREVIEW_ONLY)
        assertFalse(preview.isExportLegal)
    }

    @Test fun queueMemoryBounded() {
        val queued = plan().copy(queueFrames = 4, backpressure = PipeBackpressure.BOUNDED_QUEUE)
        assertEquals(queued.frameBytes * 5L, queued.queueBytes)
        val blocking = plan().copy(backpressure = PipeBackpressure.BLOCK_RENDERER)
        assertEquals(blocking.frameBytes, blocking.queueBytes)
    }

    @Test fun frameValidation() {
        assertEquals(RawFrameValidation.Result.Ok, RawFrameValidation.check(plan(), plan().frameBytes))
        assertTrue(RawFrameValidation.check(plan(), 10L) is RawFrameValidation.Result.WrongSize)
        val (frames, leftover) = RawFrameValidation.framesInStream(plan(), plan().frameBytes * 10L + 5L)
        assertEquals(10L, frames)
        assertEquals(5L, leftover)
    }

    @Test fun bandwidthReport() {
        val report = PipeBandwidth.report(plan())
        assertEquals(plan().frameBytes, report.frameBytes)
        assertTrue(report.mebibytesPerSecond > 80.0)
        assertEquals(report.pngSequenceBytesEstimate * 2L, report.diskTrafficAvoidedBytes)
        assertTrue(report.pngCompressionRatio in 0.0..1.0)
    }

    @Test fun bandwidthHelpers() {
        assertEquals(3110400L * 60L, PipeBandwidth.bytesForFrames(PixelFormats.YUV420P, 1080, 1920, 60L))
        assertTrue(PipeBandwidth.maxQueueFrames(plan(), plan().frameBytes * 3L) == 3)
        assertEquals("1.0 KiB", PipeBandwidth.formatBytes(1024L))
        assertEquals("512 B", PipeBandwidth.formatBytes(512L))
        assertTrue(PipeBandwidth.fitsMemoryBandwidth(plan(), 20_000_000_000.0))
        assertFalse(PipeBandwidth.fitsMemoryBandwidth(plan(), 100_000_000.0))
    }

    private fun measurements(
        pngMillis: Long,
        freeDisk: Long = 10_000_000_000L,
    ): TransportMeasurements = TransportMeasurements(60, 1000L, pngMillis, pngMillis, 1000L, 200_000L, 900L, freeDisk)

    @Test fun decisionChoosesPipeWhenPngExpensive() {
        val decision = PipeDecision.decide(measurements(500L))
        assertEquals(FrameTransport.RAWVIDEO_PIPE, decision.transport)
        assertTrue(decision.pngTimeFraction >= PipeDecision.DEFAULT_PNG_FRACTION_THRESHOLD)
    }

    @Test fun decisionKeepsPngWhenCheap() {
        val decision = PipeDecision.decide(measurements(10L))
        assertEquals(FrameTransport.PNG_SEQUENCE, decision.transport)
    }

    @Test fun decisionChoosesPipeWhenDiskTooSmall() {
        val decision = PipeDecision.decide(measurements(10L, freeDisk = 1000L))
        assertEquals(FrameTransport.RAWVIDEO_PIPE, decision.transport)
        assertTrue(decision.reason.contains("disk"))
    }

    @Test fun decisionForcedPngForDebugging() {
        val decision = PipeDecision.decide(measurements(500L), forcePngForDebugging = true)
        assertEquals(FrameTransport.PNG_SEQUENCE, decision.transport)
    }

    @Test fun writerMachineHappyPath() {
        val events = mutableListOf<PipeWriterEvent>(PipeWriterEvent.Opened)
        repeat(3) { events.add(PipeWriterEvent.FrameWritten(100L)) }
        events.add(PipeWriterEvent.CloseRequested)
        events.add(PipeWriterEvent.Closed)
        events.add(PipeWriterEvent.EncoderExited(0))
        val snapshot = PipeWriterMachine.run(3L, 100L, events)
        assertTrue(snapshot.isSuccess)
        assertEquals(300L, snapshot.bytesWritten)
    }

    @Test fun writerMachineRejectsWrongFrameSize() {
        val snapshot =
            PipeWriterMachine.run(
                3L,
                100L,
                listOf(
                    PipeWriterEvent.Opened,
                    PipeWriterEvent.FrameWritten(99L),
                ),
            )
        assertEquals(PipeWriterState.FAILED, snapshot.state)
        assertTrue(snapshot.failureReason.contains("frame size"))
    }

    @Test fun writerMachineBrokenPipeAndExtraFrames() {
        val broken =
            PipeWriterMachine.run(
                3L,
                100L,
                listOf(
                    PipeWriterEvent.Opened,
                    PipeWriterEvent.FrameWritten(100L),
                    PipeWriterEvent.BrokenPipe(1L),
                ),
            )
        assertEquals(PipeWriterState.FAILED, broken.state)
        val extra =
            PipeWriterMachine.run(
                1L,
                100L,
                listOf(
                    PipeWriterEvent.Opened,
                    PipeWriterEvent.FrameWritten(100L),
                    PipeWriterEvent.FrameWritten(100L),
                ),
            )
        assertEquals(PipeWriterState.FAILED, extra.state)
    }

    @Test fun writerMachineEncoderFailure() {
        val snapshot =
            PipeWriterMachine.run(
                3L,
                100L,
                listOf(
                    PipeWriterEvent.Opened,
                    PipeWriterEvent.FrameWritten(100L),
                    PipeWriterEvent.EncoderExited(1),
                ),
            )
        assertEquals(PipeWriterState.FAILED, snapshot.state)
        assertEquals(1, snapshot.encoderExitCode)
        assertFalse(snapshot.isSuccess)
    }
}

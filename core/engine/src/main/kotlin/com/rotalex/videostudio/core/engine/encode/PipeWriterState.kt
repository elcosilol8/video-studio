package com.rotalex.videostudio.core.engine.encode

/**
 * Rawvideo pipe writer state machine (idea 57). The writer thread owns
 * ffmpeg stdin; this pure state machine decides what is legal at each
 * point: frames only while open, EOF exactly once, a broken pipe is a
 * distinct failure from an encoder exit, and frame accounting must match
 * the plan before success is declared.
 */

/** Writer lifecycle states. */
public enum class PipeWriterState { NEW, OPEN, CLOSING, CLOSED, FAILED }

/** Events the writer can receive. */
public sealed interface PipeWriterEvent {
    /** Process spawned, stdin ready. */
    public data object Opened : PipeWriterEvent

    /** One frame fully written. */
    public data class FrameWritten(
        public val bytes: Long,
    ) : PipeWriterEvent

    /** All frames written, closing stdin to signal EOF. */
    public data object CloseRequested : PipeWriterEvent

    /** Stdin closed cleanly. */
    public data object Closed : PipeWriterEvent

    /** Write hit a broken pipe (encoder died or closed stdin). */
    public data class BrokenPipe(
        public val atFrame: Long,
    ) : PipeWriterEvent

    /** Encoder exited with [exitCode] before/after EOF. */
    public data class EncoderExited(
        public val exitCode: Int,
    ) : PipeWriterEvent
}

/** Immutable writer snapshot; transitions return new snapshots. */
public data class PipeWriterSnapshot(
    public val state: PipeWriterState = PipeWriterState.NEW,
    public val framesWritten: Long = 0L,
    public val bytesWritten: Long = 0L,
    public val expectedFrames: Long,
    public val frameBytes: Long,
    public val failureReason: String = "",
    public val encoderExitCode: Int? = null,
) {
    init {
        require(expectedFrames >= 0L && frameBytes > 0L) { "bad pipe expectations" }
        require(framesWritten >= 0L && bytesWritten >= 0L) { "counters must not be negative" }
    }

    /** True when all expected frames were written. */
    public val allFramesWritten: Boolean get() = framesWritten == expectedFrames

    /** True only for a clean, complete, successful encode. */
    public val isSuccess: Boolean
        get() =
            state == PipeWriterState.CLOSED &&
                allFramesWritten &&
                (encoderExitCode == null || encoderExitCode == 0)

    /** Frames still owed to the encoder. */
    public val framesRemaining: Long get() = (expectedFrames - framesWritten).coerceAtLeast(0L)
}

/** Pure transitions. Illegal transitions fail the snapshot with a reason. */
public object PipeWriterMachine {
    /** Applies [event] to [snapshot]. */
    public fun transition(
        snapshot: PipeWriterSnapshot,
        event: PipeWriterEvent,
    ): PipeWriterSnapshot {
        if (snapshot.state == PipeWriterState.FAILED) return snapshot
        return when (event) {
            PipeWriterEvent.Opened ->
                if (snapshot.state == PipeWriterState.NEW) {
                    snapshot.copy(state = PipeWriterState.OPEN)
                } else {
                    fail(snapshot, "opened from state ${snapshot.state}")
                }
            is PipeWriterEvent.FrameWritten ->
                when {
                    snapshot.state != PipeWriterState.OPEN -> fail(snapshot, "frame written while ${snapshot.state}")
                    event.bytes != snapshot.frameBytes ->
                        fail(snapshot, "frame size ${event.bytes} != expected ${snapshot.frameBytes}")
                    snapshot.framesWritten >= snapshot.expectedFrames ->
                        fail(snapshot, "more frames than planned (${snapshot.expectedFrames})")
                    else ->
                        snapshot.copy(
                            framesWritten = snapshot.framesWritten + 1L,
                            bytesWritten = snapshot.bytesWritten + event.bytes,
                        )
                }
            PipeWriterEvent.CloseRequested ->
                if (snapshot.state == PipeWriterState.OPEN) {
                    snapshot.copy(state = PipeWriterState.CLOSING)
                } else {
                    fail(snapshot, "close requested while ${snapshot.state}")
                }
            PipeWriterEvent.Closed ->
                if (snapshot.state == PipeWriterState.CLOSING) {
                    snapshot.copy(state = PipeWriterState.CLOSED)
                } else {
                    fail(snapshot, "closed while ${snapshot.state}")
                }
            is PipeWriterEvent.BrokenPipe ->
                fail(snapshot, "broken pipe at frame ${event.atFrame} of ${snapshot.expectedFrames}")
            is PipeWriterEvent.EncoderExited ->
                when {
                    event.exitCode == 0 -> snapshot.copy(encoderExitCode = 0)
                    snapshot.state == PipeWriterState.CLOSED && snapshot.allFramesWritten ->
                        fail(snapshot.copy(encoderExitCode = event.exitCode), "encoder exited ${event.exitCode} after EOF")
                    else ->
                        fail(
                            snapshot.copy(encoderExitCode = event.exitCode),
                            "encoder exited ${event.exitCode} at frame ${snapshot.framesWritten} of ${snapshot.expectedFrames}",
                        )
                }
        }
    }

    private fun fail(
        snapshot: PipeWriterSnapshot,
        reason: String,
    ): PipeWriterSnapshot = snapshot.copy(state = PipeWriterState.FAILED, failureReason = reason)

    /** Folds an event sequence; used by tests and replay diagnostics. */
    public fun run(
        expectedFrames: Long,
        frameBytes: Long,
        events: List<PipeWriterEvent>,
    ): PipeWriterSnapshot =
        events.fold(PipeWriterSnapshot(expectedFrames = expectedFrames, frameBytes = frameBytes)) { acc, event ->
            transition(acc, event)
        }
}

package com.rotalex.videostudio.tui

import com.rotalex.videostudio.core.domain.Account
import com.rotalex.videostudio.core.domain.AccountBundle
import com.rotalex.videostudio.core.domain.AccountValidation
import com.rotalex.videostudio.core.domain.BoardReport
import com.rotalex.videostudio.core.domain.HardwareProfile
import com.rotalex.videostudio.core.domain.LegacyImportResult
import com.rotalex.videostudio.core.domain.TandaStatusReport
import com.rotalex.videostudio.core.domain.ports.AccountStore
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TuiSnapshotFailureTest {
    @TempDir
    lateinit var root: Path

    private class FakeAccountStore(
        private val accounts: List<Account> = emptyList(),
        private val failure: RuntimeException? = null,
    ) : AccountStore {
        override fun list(): List<Account> = failure?.let { throw it } ?: accounts

        override fun get(id: String): AccountBundle? = null

        override fun create(bundle: AccountBundle): Unit = throw UnsupportedOperationException()

        override fun update(
            id: String,
            bundle: AccountBundle,
        ): Unit = throw UnsupportedOperationException()

        override fun delete(id: String): Unit = throw UnsupportedOperationException()

        override fun validate(bundle: AccountBundle): AccountValidation = AccountValidation(true)

        override fun exportBundle(id: String): ByteArray = byteArrayOf()

        override fun importBundle(
            bytes: ByteArray,
            force: Boolean,
        ): AccountBundle = throw UnsupportedOperationException()

        override fun importLegacy(
            payload: Path,
            force: Boolean,
        ): LegacyImportResult = throw UnsupportedOperationException()
    }

    private fun account(id: String): Account =
        Account(
            id = id,
            label = "Label $id",
            seed = "seed",
            variant = "main",
            voiceId = "voice-1",
        )

    private fun failingBoardProvider(): () -> BoardReport = { throw IllegalStateException("board down") }

    private fun failingTandaProvider(): () -> TandaStatusReport = { throw IllegalStateException("tanda down") }

    private fun failingHardwareProvider(): () -> HardwareProfile = { throw IllegalStateException() }

    private fun failingJobsProvider(): () -> List<TuiJob> = { throw IllegalStateException("jobs down") }

    @Test
    fun `every provider failure degrades to a recorded error line`() {
        val service =
            TuiSnapshotService(
                workspaceRoot = root,
                accountStore =
                    FakeAccountStore(failure = IllegalStateException("store down")),
                boardProvider = failingBoardProvider(),
                tandaProvider = failingTandaProvider(),
                hardwareProvider = failingHardwareProvider(),
                jobsProvider = failingJobsProvider(),
                clock = { 7L },
            )

        val snapshot = service.snapshot()

        assertEquals(7L, snapshot.generatedAtEpochMs)
        assertTrue(snapshot.accounts.isEmpty())
        assertNull(snapshot.board)
        assertNull(snapshot.tanda)
        assertNull(snapshot.hardware)
        assertTrue(snapshot.jobs.isEmpty())
        assertTrue(snapshot.gateAlerts.isEmpty())
        assertEquals(
            listOf(
                "accounts: store down",
                "board: board down",
                "tanda: tanda down",
                "jobs: jobs down",
            ),
            snapshot.errors.dropLast(1),
        )
        assertTrue(snapshot.errors.last().startsWith("hardware: "), snapshot.errors.toString())
        val openJob = snapshot.actions.single { it.id == "open-job" }
        assertEquals(false, openJob.enabled)
        assertEquals("no jobs recorded", openJob.detail)
    }

    @Test
    fun `default wiring builds a snapshot from a real workspace directory`() {
        val service =
            TuiSnapshotService(
                workspaceRoot = root,
                accountStore = FakeAccountStore(accounts = listOf(account("acc-a"))),
            )

        val snapshot = service.snapshot()

        assertEquals(root.toString(), snapshot.workspaceRoot)
        assertEquals(listOf("acc-a"), snapshot.accounts.map { it.id })
        assertTrue(snapshot.jobs.isEmpty())
        assertEquals(
            listOf("pipeline-daily", "board", "open-job", "cancel-job", "open-studio"),
            snapshot.actions.map { it.id },
        )
    }

    @Test
    fun `default wiring executes pipeline and board actions`() {
        val executor =
            TuiActionExecutor(
                workspaceRoot = root,
                accountStore = FakeAccountStore(accounts = listOf(account("acc-a"))),
            )

        val pipeline = executor.execute("pipeline-daily")
        assertEquals("pipeline-daily", pipeline.actionId)
        assertTrue(pipeline.ok, pipeline.message)
        assertTrue(pipeline.message.contains("Pipeline plan (dry-run, nothing run)"), pipeline.message)
        assertTrue(pipeline.message.contains("1 accounts"), pipeline.message)

        val board = executor.execute("board")
        assertEquals("board", board.actionId)
        assertTrue(board.message.isNotBlank(), board.message)
    }

    @Test
    fun `job reader tolerates missing directories and missing records`() {
        assertEquals(emptyList(), TuiJobReader.read(root))

        val jobsDir = root.resolve("jobs")
        Files.createDirectories(jobsDir.resolve("no-record"))
        Files.writeString(jobsDir.resolve("a-file"), "not a directory")

        assertEquals(emptyList(), TuiJobReader.read(root))
    }

    @Test
    fun `job reader defaults missing and blank fields and skips non objects`() {
        val jobsDir = root.resolve("jobs")
        val bareDir = jobsDir.resolve("bare-1")
        Files.createDirectories(bareDir)
        Files.writeString(bareDir.resolve("job.json"), """{"id":"  ","state":""}""")
        val arrayDir = jobsDir.resolve("array-1")
        Files.createDirectories(arrayDir)
        Files.writeString(arrayDir.resolve("job.json"), """["not", "an", "object"]""")
        val fullDir = jobsDir.resolve("full-1")
        Files.createDirectories(fullDir)
        Files.writeString(
            fullDir.resolve("job.json"),
            """{"id":"full-1","status":"queued","target":"colab","session":"s9"}""",
        )

        val jobs = TuiJobReader.read(root)

        assertEquals(
            listOf(
                TuiJob(id = "bare-1", state = "unknown", target = "local"),
                TuiJob(id = "full-1", state = "queued", target = "colab", session = "s9"),
            ),
            jobs,
        )
    }
}

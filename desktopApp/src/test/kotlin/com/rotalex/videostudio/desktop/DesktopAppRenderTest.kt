package com.rotalex.videostudio.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import com.rotalex.videostudio.core.domain.Account
import com.rotalex.videostudio.core.domain.SceneCue
import com.rotalex.videostudio.core.domain.StudioProject
import com.rotalex.videostudio.shared.StudioState
import org.jetbrains.skia.EncodedImageFormat
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertTrue

/**
 * Headless renders of the Material 3 studio shell. Every scene
 * also writes its PNG under `build/screenshots/` so CI artifacts
 * carry the exact frames a human reviews: connection first,
 * projects grouped by account, create dialog, editor, settings
 * (overflow destination), dark theme and the expanded drawer.
 */
class DesktopAppRenderTest {
    private fun demoProject(
        id: String,
        name: String,
        account: String,
    ) = StudioProject(
        id = id,
        name = name,
        account = account,
        cues =
            listOf(
                SceneCue(
                    beatId = "definicion",
                    onScreen = "narrative/definition-card",
                    onText = "EL 92",
                    startFrame = 0,
                    endFrame = 59,
                ),
                SceneCue(
                    beatId = "porque",
                    onScreen = "text/keyword-pop",
                    onText = "NO ES CAPACIDAD",
                    startFrame = 60,
                    endFrame = 119,
                ),
            ),
    )

    private fun loadedState(): StudioState = StudioState().load(demoProject("demo", "Demo", "riqueza_mental"))

    private fun seedAccounts() =
        listOf(
            Account(
                id = "riqueza_mental",
                label = "Riqueza Mental",
                seed = "#7C3AED",
                variant = "dark",
                voiceId = "helio",
            ),
            Account(
                id = "hazlo_ahora",
                label = "Hazlo Ahora",
                seed = "#B45309",
                variant = "dark",
                voiceId = "helio",
            ),
            Account(
                id = "estoico_diario",
                label = "Estoico Diario",
                seed = "#0F766E",
                variant = "dark",
                voiceId = "helio",
            ),
        )

    private fun seedProjects() =
        listOf(
            demoProject("demo", "Demo", "riqueza_mental"),
            demoProject("habitos", "Hábitos que sí duran", "riqueza_mental"),
            demoProject("estoico-1", "Lo que controlás", "estoico_diario"),
        )

    @Test
    fun `desktop app renders headlessly with a loaded project`() {
        assertTrue(captureMeanBrightness(loadedState()) > 5.0, "capture stayed blank")
    }

    @Test
    fun `desktop app renders the stage at double zoom`() {
        val zoomed = loadedState().copy(zoom = 2f)

        assertTrue(captureMeanBrightness(zoomed) > 5.0, "zoomed capture stayed blank")
    }

    @Test
    fun `compact projects grouped by account screenshot`() {
        capture("projects-compact.png", 412, 915) {
            DesktopStudioApp(
                initialState = loadedState(),
                loadOnStart = false,
                initialProjects = seedProjects(),
                initialAccounts = seedAccounts(),
            )
        }
    }

    @Test
    fun `compact connection screenshot`() {
        capture("connection-compact.png", 412, 915) {
            DesktopStudioApp(loadOnStart = false, initialShowConnection = true)
        }
    }

    @Test
    fun `compact create project screenshot`() {
        capture("create-project-compact.png", 412, 915) {
            DesktopStudioApp(
                loadOnStart = false,
                initialProjects = seedProjects(),
                initialAccounts = seedAccounts(),
                openCreateProject = true,
            )
        }
    }

    @Test
    fun `compact editor screenshot`() {
        capture("editor-compact.png", 412, 915) {
            DesktopStudioApp(
                initialState = loadedState(),
                loadOnStart = false,
                initialProjects = seedProjects(),
                initialAccounts = seedAccounts(),
                initialSectionName = "Editor",
            )
        }
    }

    @Test
    fun `compact settings screenshot`() {
        capture("settings-compact.png", 412, 915) {
            DesktopStudioApp(
                initialState = loadedState(),
                loadOnStart = false,
                initialShowSettings = true,
            )
        }
    }

    @Test
    fun `compact accounts screenshot`() {
        capture("accounts-compact.png", 412, 915) {
            DesktopStudioApp(
                loadOnStart = false,
                initialProjects = seedProjects(),
                initialAccounts = seedAccounts(),
                initialSectionName = "Accounts",
            )
        }
    }

    @Test
    fun `dark projects screenshot`() {
        capture("projects-dark.png", 412, 915) {
            DesktopStudioApp(
                loadOnStart = false,
                darkTheme = true,
                initialProjects = seedProjects(),
                initialAccounts = seedAccounts(),
            )
        }
    }

    @Test
    fun `expanded projects screenshot`() {
        capture("projects-expanded.png", 1280, 860) {
            DesktopStudioApp(
                initialState = loadedState(),
                loadOnStart = false,
                initialProjects = seedProjects(),
                initialAccounts = seedAccounts(),
            )
        }
    }

    @Test
    fun `expanded editor screenshot`() {
        capture("editor-expanded.png", 1280, 860) {
            DesktopStudioApp(
                initialState = loadedState(),
                loadOnStart = false,
                initialProjects = seedProjects(),
                initialAccounts = seedAccounts(),
                initialSectionName = "Editor",
            )
        }
    }

    private fun capture(
        fileName: String,
        width: Int,
        height: Int,
        content: @Composable () -> Unit,
    ) {
        val scene = ImageComposeScene(width = width, height = height, content = content)
        var png: ByteArray? = null
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline && png == null) {
            val bytes = scene.render().encodeToData(EncodedImageFormat.PNG)?.bytes
            if (bytes != null && meanBrightness(bytes) > 5.0) png = bytes
            Thread.sleep(100)
        }
        // Settle animations (search bar, FAB, drawer) before the
        // frame that gets reviewed.
        repeat(10) {
            scene.render(System.nanoTime())
            Thread.sleep(50)
        }
        val settled = scene.render().encodeToData(EncodedImageFormat.PNG)?.bytes
        if (settled != null && meanBrightness(settled) > 5.0) png = settled
        scene.close()
        assertTrue(png != null, "$fileName capture stayed blank")
        val out = File("build/screenshots/$fileName")
        out.parentFile.mkdirs()
        out.writeBytes(png)
    }

    private fun captureMeanBrightness(state: StudioState): Double {
        val scene =
            ImageComposeScene(width = 1280, height = 860) {
                DesktopStudioApp(initialState = state, loadOnStart = false)
            }
        var brightness = 0.0
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline && brightness <= 5.0) {
            val png = scene.render().encodeToData(EncodedImageFormat.PNG)?.bytes
            if (png != null && png.isNotEmpty()) {
                brightness = meanBrightness(png)
            }
            Thread.sleep(100)
        }
        scene.close()
        return brightness
    }

    private fun meanBrightness(png: ByteArray): Double {
        val image = ImageIO.read(ByteArrayInputStream(png)) ?: return 0.0
        var total = 0L
        var sum = 0L
        var y = 0
        while (y < image.height) {
            var x = 0
            while (x < image.width) {
                val pixel = image.getRGB(x, y)
                sum += ((pixel shr 16) and 0xFF) + ((pixel shr 8) and 0xFF) + (pixel and 0xFF)
                total++
                x += 16
            }
            y += 16
        }
        return if (total == 0L) 0.0 else sum.toDouble() / total / 3.0
    }
}

package com.rotalex.videostudio.core.engine.androidapp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoreTypesTest {
    @Test
    fun `id validation rejects path tricks and accepts normal ids`() {
        assertTrue(isValidId("prj-abc_123.v2"))
        assertFalse(isValidId(""))
        assertFalse(isValidId("../etc"))
        assertFalse(isValidId("-leading"))
        assertFalse(isValidId("has space"))
        assertFalse(isValidId("a".repeat(129)))
        assertNull(projectIdOrNull("bad id"))
        assertEquals(ProjectId("prj-1"), projectIdOrNull("prj-1"))
    }

    @Test
    fun `id sequence mints unique deterministic ids`() {
        var sequence = IdSequence(Fixtures.deviceId, 0)
        val ids = ArrayList<String>()
        repeat(5) {
            val (id, next) = sequence.mintProject()
            ids += id.value
            sequence = next
        }
        assertEquals(5, ids.distinct().size)
        assertEquals("prj-pixel-8-0", ids.first())
        assertEquals(5, sequence.next)
    }

    @Test
    fun `seeded rng is reproducible`() {
        val a = SeededRng(42)
        val b = SeededRng(42)
        repeat(100) { assertEquals(a.nextLong(), b.nextLong()) }
        val c = SeededRng(43)
        assertNotEquals(SeededRng(42).nextLong(), c.nextLong())
    }

    @Test
    fun `rng bounds hold`() {
        val rng = SeededRng(7)
        repeat(1_000) {
            assertTrue(rng.nextInt(10) in 0..9)
            val d = rng.nextDouble()
            assertTrue(d >= 0.0 && d < 1.0)
        }
        assertEquals(listOf(1, 2, 3).sorted(), rng.shuffled(listOf(1, 2, 3)).sorted())
    }

    @Test
    fun `backoff grows, caps and respects retryability`() {
        val policy = BackoffPolicy(baseMs = 1_000, factor = 2.0, maxMs = 8_000, jitterFraction = 0.0)
        val rng = SeededRng(1)
        assertEquals(1_000, policy.delayMs(1, rng))
        assertEquals(2_000, policy.delayMs(2, rng))
        assertEquals(4_000, policy.delayMs(3, rng))
        assertEquals(8_000, policy.delayMs(4, rng))
        assertEquals(8_000, policy.delayMs(20, rng))
        assertTrue(policy.shouldRetry(1, AppError.Network(500, "")))
        assertFalse(policy.shouldRetry(1, AppError.Network(404, "")))
        assertFalse(policy.shouldRetry(policy.maxAttempts, AppError.Network(500, "")))
    }

    @Test
    fun `backoff jitter stays inside the fraction`() {
        val policy = BackoffPolicy(baseMs = 10_000, jitterFraction = 0.25)
        val rng = SeededRng(99)
        repeat(200) {
            val delay = policy.delayMs(1, rng)
            assertTrue(delay in 7_500..12_500, "delay $delay outside jitter band")
        }
    }

    @Test
    fun `result combinators short circuit`() {
        val okValue: AppResult<Int> = ok(2)
        assertEquals(4, okValue.map { it * 2 }.valueOrNull())
        val failed: AppResult<Int> = err(AppError.Offline(queued = true))
        assertTrue(failed.map { it * 2 }.isErr)
        assertEquals(-1, failed.getOrElse { -1 })
        assertTrue(listOf(ok(1), ok(2)).collect().isOk)
        assertTrue(listOf(ok(1), err(AppError.Internal("x"))).collect().isErr)
    }

    @Test
    fun `bytes formatting`() {
        assertEquals("500 B", Bytes.format(500))
        assertEquals("1.5 KB", Bytes.format(1_500))
        assertEquals("2 MB", Bytes.format(2_000_000))
        assertEquals("1.5 GB", Bytes.format(1_500_000_000))
        assertEquals(125_000, Bytes.forBitrate(1_000_000, 1.0))
    }

    @Test
    fun `progress and weighted progress`() {
        assertEquals(50, Progress.of(1, 2).percent)
        assertEquals(0, Progress.of(5, 0).percent)
        assertEquals(100, Progress(1.7).percent)
        val weighted = WeightedProgress(listOf("frames" to 3.0, "encode" to 1.0))
        weighted.set("frames", 1.0)
        assertEquals(75, weighted.overall().percent)
        assertEquals("encode", weighted.currentPhase())
        weighted.set("encode", 0.5)
        assertEquals(87, weighted.overall().percent)
    }

    @Test
    fun `semver ordering and parsing`() {
        assertTrue(SemVer(1, 2, 0) > SemVer(1, 1, 9))
        assertTrue(SemVer(2, 0, 0) > SemVer(2, 0, 0, "beta"))
        assertEquals(SemVer(1, 2, 3), SemVer.parse("v1.2.3"))
        assertEquals(SemVer(1, 2, 0), SemVer.parse("1.2"))
        assertNull(SemVer.parse("not-a-version"))
        assertNull(SemVer.parse("1.x.0"))
    }

    @Test
    fun `url codec round trips unicode and reserved chars`() {
        val original = "Título con espacios & símbolos = 100%"
        val encoded = UrlCodec.encode(original)
        assertFalse(encoded.contains(' '))
        assertEquals(original, UrlCodec.decode(encoded))
        assertNull(UrlCodec.decode("%ZZ"))
        val query = UrlCodec.parseQuery("a=1&b=two+words&broken=%ZZ&c=")
        assertEquals("1", query["a"])
        assertEquals("two words", query["b"])
        assertFalse(query.containsKey("broken"))
    }

    @Test
    fun `line codec round trips maps with escapes`() {
        val map =
            mapOf(
                "key=with" to "value\nwith\ttabs\\and",
                "plain" to "simple",
                "empty" to "",
            )
        assertEquals(map, LineCodec.decodeMap(LineCodec.encodeMap(map)))
        assertEquals(emptyMap<String, String>(), LineCodec.decodeMap(""))
        assertNull(LineCodec.decodeMap("no-equals-here"))
    }

    @Test
    fun `stable hash is stable and distinct`() {
        assertEquals(stableHash("render-1"), stableHash("render-1"))
        assertNotEquals(stableHash("render-1"), stableHash("render-2"))
        assertEquals(16, stableHashHex("x").length)
    }

    @Test
    fun `time window math`() {
        val a = TimeWindow(0, 100)
        val b = TimeWindow(50, 150)
        assertTrue(a.contains(50))
        assertFalse(a.contains(100))
        assertTrue(a.overlaps(b))
        assertEquals(TimeWindow(50, 100), a.intersect(b))
        assertNull(a.intersect(TimeWindow(200, 300)))
    }
}

class NavigationTest {
    @Test
    fun `navigate pushes and back pops within tab`() {
        var state = Fixtures.navSignedIn()
        state =
            (
                state.navigate(Destination.ProjectDetail(Fixtures.projectId))
                    as NavResult.Applied
            ).state
        assertEquals(Tab.PROJECTS, state.selectedTab)
        assertEquals(2, state.depth)
        state = (state.goBack() as NavResult.Applied).state
        assertEquals(1, state.depth)
    }

    @Test
    fun `back from tab root falls back to home then exits`() {
        var state = Fixtures.navSignedIn()
        state = state.selectTab(Tab.RENDERS, Fixtures.accountId)
        assertEquals(Tab.RENDERS, state.selectedTab)
        state = (state.goBack() as NavResult.Applied).state
        assertEquals(Tab.HOME, state.selectedTab)
        assertTrue(state.goBack() is NavResult.ExitApp)
    }

    @Test
    fun `unauthenticated navigation redirects and resumes after sign in`() {
        val state = NavState.initial(signedIn = false, onboardingDone = true)
        val result = state.navigate(Destination.Editor(Fixtures.projectId, Fixtures.videoId))
        assertTrue(result is NavResult.RedirectedToSignIn)
        val redirected = (result as NavResult.RedirectedToSignIn).state
        assertTrue(redirected.current is Destination.SignIn)
        val signedIn = redirected.onSignedIn(Fixtures.accountId)
        assertTrue(signedIn.current is Destination.Editor)
        assertNull(signedIn.pendingAfterSignIn)
    }

    @Test
    fun `single top replaces arguments instead of stacking`() {
        var state = Fixtures.navSignedIn()
        state = (state.navigate(Destination.RenderQueue()) as NavResult.Applied).state
        val depth = state.depth
        state =
            (
                state.navigate(
                    Destination.RenderQueue(Fixtures.jobId),
                    LaunchMode.SINGLE_TOP,
                ) as NavResult.Applied
            ).state
        assertEquals(depth, state.depth)
        assertEquals(
            Fixtures.jobId,
            (state.current as Destination.RenderQueue).highlightJobId,
        )
    }

    @Test
    fun `single task pops to existing route`() {
        var state = Fixtures.navSignedIn()
        state =
            (
                state.navigate(Destination.ProjectDetail(Fixtures.projectId))
                    as NavResult.Applied
            ).state
        state =
            (
                state.navigate(
                    Destination.Editor(Fixtures.projectId, Fixtures.videoId),
                ) as NavResult.Applied
            ).state
        assertEquals(3, state.depth)
        state =
            (
                state.navigate(
                    Destination.ProjectDetail(Fixtures.projectId2),
                    LaunchMode.SINGLE_TASK,
                ) as NavResult.Applied
            ).state
        assertEquals(2, state.depth)
        assertEquals(
            Fixtures.projectId2,
            (state.current as Destination.ProjectDetail).projectId,
        )
    }

    @Test
    fun `reselecting tab pops to root, other tabs keep stacks`() {
        var state = Fixtures.navSignedIn()
        state =
            (
                state.navigate(Destination.ProjectDetail(Fixtures.projectId))
                    as NavResult.Applied
            ).state
        state = state.selectTab(Tab.HOME, Fixtures.accountId)
        state = state.selectTab(Tab.PROJECTS, Fixtures.accountId)
        assertEquals(2, state.depth) // stack preserved
        state = state.selectTab(Tab.PROJECTS, Fixtures.accountId)
        assertEquals(1, state.depth) // reselection pops to root
    }

    @Test
    fun `sign out clears account stacks`() {
        var state = Fixtures.navSignedIn()
        state =
            (
                state.navigate(Destination.ProjectDetail(Fixtures.projectId))
                    as NavResult.Applied
            ).state
        val signedOut = state.onSignedOut()
        assertFalse(signedOut.signedIn)
        assertFalse(signedOut.containsRoute("project"))
        assertTrue(signedOut.current is Destination.SignIn)
    }

    @Test
    fun `popTo respects inclusive flag and missing routes`() {
        var state = Fixtures.navSignedIn()
        state =
            (
                state.navigate(Destination.ProjectDetail(Fixtures.projectId))
                    as NavResult.Applied
            ).state
        state =
            (
                state.navigate(
                    Destination.Editor(Fixtures.projectId, Fixtures.videoId),
                ) as NavResult.Applied
            ).state
        val popped = (state.popTo("project") as NavResult.Applied).state
        assertTrue(popped.current is Destination.ProjectDetail)
        assertTrue(state.popTo("nope") is NavResult.Blocked)
        assertTrue(state.popTo("projects", inclusive = true) is NavResult.Blocked)
    }

    @Test
    fun `route codec round trips every destination kind`() {
        val destinations: List<Destination> =
            listOf(
                Destination.Home,
                Destination.ProjectList(Fixtures.accountId, ProjectFilter.FAVORITES, "launch"),
                Destination.ProjectDetail(Fixtures.projectId, ProjectSection.ACTIVITY),
                Destination.Editor(Fixtures.projectId, Fixtures.videoId, 12_000),
                Destination.PresetGallery(Fixtures.projectId, "kinetic"),
                Destination.RenderQueue(Fixtures.jobId),
                Destination.RenderDetail(Fixtures.jobId),
                Destination.VideoPlayer(Fixtures.videoId, 5_000, autoplay = false),
                Destination.AssetLibrary(Fixtures.accountId, AssetKindFilter.AUDIO),
                Destination.SettingsSection(SettingsSectionId.RENDER),
                Destination.PublishComposer(Fixtures.videoId, "tiktok"),
                Destination.ShareSheet(Fixtures.videoId),
                Destination.PermissionRationale(AppPermission.NOTIFICATIONS),
                Destination.WebView("https://example.com/help", "Help"),
            )
        for (destination in destinations) {
            assertEquals(
                destination,
                RouteCodec.decode(RouteCodec.encode(destination)),
                "round trip failed for $destination",
            )
        }
        assertNull(RouteCodec.decode("unknown-route"))
        assertNull(RouteCodec.decode("editor?projectId=bad id&videoId=vid-1"))
        assertNull(RouteCodec.decode("web?url=http://insecure.example"))
    }

    @Test
    fun `nav state codec round trips stacks and pending`() {
        var state = Fixtures.navSignedIn()
        state =
            (
                state.navigate(Destination.ProjectDetail(Fixtures.projectId))
                    as NavResult.Applied
            ).state
        state = state.selectTab(Tab.RENDERS, Fixtures.accountId)
        val restored = NavStateCodec.decode(NavStateCodec.encode(state))
        assertEquals(state, restored)
        assertNull(NavStateCodec.decode("garbage"))
        assertNull(NavStateCodec.decode("version=99"))
    }

    @Test
    fun `leave decision guards dirty editor`() {
        val editor = Destination.Editor(Fixtures.projectId, Fixtures.videoId)
        assertEquals(LeaveDecision.ALLOW, leaveDecision(editor, editorDirty = false, autosaveEnabled = false))
        assertEquals(LeaveDecision.SAVE_FIRST, leaveDecision(editor, editorDirty = true, autosaveEnabled = true))
        assertEquals(LeaveDecision.ASK_DISCARD, leaveDecision(editor, editorDirty = true, autosaveEnabled = false))
        assertEquals(LeaveDecision.ALLOW, leaveDecision(Destination.Home, editorDirty = true, autosaveEnabled = false))
    }

    @Test
    fun `stack depth limit blocks runaway navigation`() {
        var state = Fixtures.navSignedIn()
        repeat(NavState.MAX_STACK_DEPTH + 5) {
            val result = state.navigate(Destination.ProjectDetail(Fixtures.projectId))
            if (result is NavResult.Applied) state = result.state
        }
        assertTrue(state.depth <= NavState.MAX_STACK_DEPTH)
    }
}

class DeepLinksTest {
    @Test
    fun `parses project, editor and player links`() {
        val project = DeepLinks.parse("https://videostudio.app/p/prj-1")
        assertEquals(
            Destination.ProjectDetail(Fixtures.projectId),
            (project as DeepLinkResult.Navigate).destination,
        )
        val editor =
            DeepLinks.parse(
                "https://videostudio.app/p/prj-1/v/vid-1/edit?t=12000",
            )
        assertEquals(
            Destination.Editor(Fixtures.projectId, Fixtures.videoId, 12_000),
            (editor as DeepLinkResult.Navigate).destination,
        )
        val player = DeepLinks.parse("https://videostudio.app/v/vid-1?t=5000")
        assertEquals(
            Destination.VideoPlayer(Fixtures.videoId, 5_000),
            (player as DeepLinkResult.Navigate).destination,
        )
    }

    @Test
    fun `rejects foreign hosts, http and junk`() {
        assertTrue(DeepLinks.parse("https://evil.example/p/prj-1") is DeepLinkResult.Rejected)
        assertTrue(DeepLinks.parse("http://videostudio.app/p/prj-1") is DeepLinkResult.Rejected)
        assertTrue(DeepLinks.parse("not a url") is DeepLinkResult.Rejected)
        assertTrue(DeepLinks.parse("") is DeepLinkResult.Rejected)
        assertTrue(DeepLinks.parse("https://videostudio.app/unknown/path") is DeepLinkResult.Rejected)
    }

    @Test
    fun `invite and auth links are side effects`() {
        assertEquals(
            DeepLinkResult.Invite("ABC-123-xyz"),
            DeepLinks.parse("https://videostudio.app/invite/ABC-123-xyz"),
        )
        assertTrue(DeepLinks.parse("https://videostudio.app/invite/x") is DeepLinkResult.Rejected)
        val auth = DeepLinks.parse("https://videostudio.app/auth/callback?code=abc&state=xyz")
        assertEquals(DeepLinkResult.AuthCallback("abc", "xyz"), auth)
        val reset = DeepLinks.parse("https://videostudio.app/auth/reset?token=tok123")
        assertEquals(DeepLinkResult.PasswordReset("tok123"), reset)
    }

    @Test
    fun `custom scheme links route through route codec`() {
        val result =
            DeepLinks.parse(
                "videostudio://editor?projectId=prj-1&videoId=vid-1",
            )
        assertTrue(result is DeepLinkResult.Navigate)
        assertTrue(
            (result as DeepLinkResult.Navigate).destination is Destination.Editor,
        )
    }

    @Test
    fun `build and parse are inverses for shareable destinations`() {
        val destinations =
            listOf(
                Destination.ProjectDetail(Fixtures.projectId),
                Destination.Editor(Fixtures.projectId, Fixtures.videoId, 3_000),
                Destination.VideoPlayer(Fixtures.videoId),
                Destination.RenderDetail(Fixtures.jobId),
                Destination.RenderQueue(),
            )
        for (destination in destinations) {
            val url = DeepLinks.build(destination)
            assertTrue(url != null, "no url for $destination")
            val parsed = DeepLinks.parse(url!!)
            assertEquals(
                destination,
                (parsed as DeepLinkResult.Navigate).destination,
            )
        }
        assertNull(DeepLinks.build(Destination.Settings))
    }

    @Test
    fun `applyDeepLink gates on sign in`() {
        val signedOut = NavState.initial(signedIn = false, onboardingDone = true)
        val outcome = applyDeepLink(signedOut, "https://videostudio.app/p/prj-1")
        assertTrue(outcome is DeepLinkOutcome.NeedsSignIn)
        val signedIn = Fixtures.navSignedIn()
        val navigated = applyDeepLink(signedIn, "https://videostudio.app/renders/job-1")
        assertTrue(navigated is DeepLinkOutcome.Navigated)
        val ignored = applyDeepLink(signedIn, "https://evil.example/x")
        assertTrue(ignored is DeepLinkOutcome.Ignored)
    }

    @Test
    fun `app link config validates fingerprints`() {
        val fingerprint = (1..32).joinToString(":") { "AB" }
        assertTrue(AppLinkConfig.isFingerprint(fingerprint))
        assertFalse(AppLinkConfig.isFingerprint("AB:CD"))
        val config = AppLinkConfig("com.rotalex.videostudio", listOf(fingerprint))
        assertTrue(config.assetLinksJson().contains("com.rotalex.videostudio"))
        assertTrue(config.handlesPath("/p/prj-1"))
        assertFalse(config.handlesPath("/admin"))
    }
}

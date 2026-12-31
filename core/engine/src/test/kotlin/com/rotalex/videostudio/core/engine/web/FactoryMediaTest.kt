package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class FactoryVideosTest {
    private lateinit var f: Fixture
    private lateinit var projectId: String

    @BeforeEach fun setup() {
        f = Fixture()
        f.register()
        f.repo.updateAccount(f.repo.accountById(f.accountId)!!.copy(plan = PlanTier.STUDIO))
        projectId = f.createProject()
    }

    @Test fun videoCrudAndDocumentVersions() {
        val videoId = f.createVideo(projectId, "Hook", ""","width":1080,"height":1920,"fps":30""")
        val get = f.get("/api/v1/accounts/${f.accountId}/videos/$videoId")
        assertEquals("draft", get.json().string("status"))
        val document = """{"document":{"durationMs":45000,"tracks":[]},"note":"v2"}"""
        val put =
            f.put(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/document",
                document,
                Headers.of("If-Match" to get.headers["ETag"]!!),
            )
        assertStatus(200, put)
        assertEquals(45000, put.json().int("durationMs"))
        val versions = f.get("/api/v1/accounts/${f.accountId}/videos/$videoId/versions")
        assertEquals(
            2,
            versions
                .json()
                .arr("items")!!
                .items.size,
        )
        assertEquals(
            2,
            versions
                .json()
                .arr("items")!!
                .items[0]
                .asObject()!!
                .int("number"),
        )
        // merge-patch the document
        val patched =
            f.patch(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/document",
                """{"background":"#000000"}""",
            )
        assertStatus(200, patched)
        assertEquals("#000000", patched.json().obj("document")!!.string("background"))
        assertEquals(45000, patched.json().obj("document")!!.int("durationMs"))
    }

    @Test fun videoValidation() {
        val badFps =
            f.post(
                "/api/v1/accounts/${f.accountId}/projects/$projectId/videos",
                """{"title":"X","fps":13}""",
            )
        assertProblem(badFps, 422, "validation-failed")
        val badSize =
            f.post(
                "/api/v1/accounts/${f.accountId}/projects/$projectId/videos",
                """{"title":"X","width":4}""",
            )
        assertProblem(badSize, 422, "validation-failed")
        val videoId = f.createVideo(projectId)
        val managed =
            f.patch(
                "/api/v1/accounts/${f.accountId}/videos/$videoId",
                """{"status":"rendered"}""",
            )
        assertProblem(managed, 422, "validation-failed")
        val hashtags =
            f.patch(
                "/api/v1/accounts/${f.accountId}/videos/$videoId",
                """{"hashtags":["#Ciencia","reels","ciencia"],"caption":"Hola"}""",
            )
        assertStatus(200, hashtags)
        assertEquals(
            listOf("ciencia", "reels"),
            hashtags
                .json()
                .arr("hashtags")!!
                .items
                .map { it.asString() },
        )
    }

    @Test fun duplicateMoveDeleteVideo() {
        val videoId = f.createVideo(projectId)
        val otherProject = f.createProject("Otro")
        val copy = f.post("/api/v1/accounts/${f.accountId}/videos/$videoId/duplicate", "{}")
        assertStatus(201, copy)
        val moved =
            f.post(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/move",
                """{"projectId":"$otherProject"}""",
            )
        assertStatus(200, moved)
        assertEquals(otherProject, moved.json().string("projectId"))
        assertStatus(204, f.delete("/api/v1/accounts/${f.accountId}/videos/$videoId"))
        assertProblem(
            f.get("/api/v1/accounts/${f.accountId}/videos/$videoId"),
            404,
            "not-found",
        )
    }

    @Test fun bulkOperations() {
        val ids = (1..3).map { f.createVideo(projectId, "V$it") }
        val archive =
            f.post(
                "/api/v1/accounts/${f.accountId}/videos/bulk",
                """{"action":"archive","ids":["${ids[0]}","${ids[1]}","vid_missing"]}""",
            )
        assertStatus(200, archive)
        val results =
            archive
                .json()
                .arr("results")!!
                .items
                .map { it.asObject()!! }
        assertEquals(true, results[0].bool("ok"))
        assertEquals(false, results[2].bool("ok"))
        assertEquals(
            "archived",
            f.get("/api/v1/accounts/${f.accountId}/videos/${ids[0]}").json().string("status"),
        )
        val badAction =
            f.post(
                "/api/v1/accounts/${f.accountId}/videos/bulk",
                """{"action":"explode","ids":["${ids[2]}"]}""",
            )
        assertProblem(badAction, 422, "validation-failed")
    }

    @Test fun templatesAndPresets() {
        val template =
            f.post(
                "/api/v1/accounts/${f.accountId}/templates",
                """{"name":"Hook ciencia","category":"educacion","document":{"durationMs":30000}}""",
            )
        assertStatus(201, template)
        val templateId = template.json().string("id")!!
        val videoId =
            f.createVideo(
                projectId,
                "Desde plantilla",
                ""","templateId":"$templateId" """.trim(),
            )
        val video = f.get("/api/v1/accounts/${f.accountId}/videos/$videoId")
        assertEquals(30000, video.json().int("durationMs"))
        val preset =
            f.post(
                "/api/v1/accounts/${f.accountId}/presets",
                """{"name":"Neón","family":"kinetic","params":{"glow":80}}""",
            )
        assertStatus(201, preset)
        val presets = f.get("/api/v1/accounts/${f.accountId}/presets?family=kinetic")
        assertEquals(
            1,
            presets
                .json()
                .arr("items")!!
                .items.size,
        )
        assertStatus(
            204,
            f.delete(
                "/api/v1/accounts/${f.accountId}/templates/$templateId",
            ),
        )
        val fromDeleted =
            f.post(
                "/api/v1/accounts/${f.accountId}/projects/$projectId/videos",
                """{"title":"X","templateId":"$templateId"}""",
            )
        assertProblem(fromDeleted, 404, "not-found")
    }

    @Test fun searchAcrossKinds() {
        f.createVideo(projectId, "Ciencia del hábito")
        f.createVideo(projectId, "Otro tema")
        val search = f.get("/api/v1/accounts/${f.accountId}/search?q=ciencia")
        assertStatus(200, search)
        assertEquals(
            1,
            search
                .json()
                .arr("videos")!!
                .items.size,
        )
        assertProblem(
            f.get("/api/v1/accounts/${f.accountId}/search"),
            422,
            "validation-failed",
        )
    }
}

class FactoryRendersTest {
    private lateinit var f: Fixture
    private lateinit var projectId: String
    private lateinit var videoId: String

    @BeforeEach fun setup() {
        f = Fixture()
        f.register()
        f.repo.updateAccount(f.repo.accountById(f.accountId)!!.copy(plan = PlanTier.STUDIO))
        projectId = f.createProject()
        videoId = f.createVideo(projectId, "Render me")
        f.put(
            "/api/v1/accounts/${f.accountId}/videos/$videoId/document",
            """{"document":{"durationMs":60000}}""",
        )
    }

    @Test fun renderLifecycleAndSse() {
        val created =
            f.post(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/renders",
                """{"format":"mp4"}""",
            )
        assertStatus(202, created)
        val jobId = created.json().string("id")!!
        assertEquals("queued", created.json().string("status"))
        assertEquals(1800, created.json().int("framesTotal"))
        assertEquals(
            "rendering",
            f.get("/api/v1/accounts/${f.accountId}/videos/$videoId").json().string("status"),
        )
        // SSE snapshot contains ready + initial progress frames
        val events = f.get("/api/v1/accounts/${f.accountId}/renders/$jobId/events")
        assertStatus(200, events)
        assertEquals("text/event-stream", events.headers["Content-Type"])
        assertTrue(events.bodyText.contains("stream.ready"))
        assertTrue(events.bodyText.contains("render.progress"))
        // cancel
        val cancelled = f.post("/api/v1/accounts/${f.accountId}/renders/$jobId/cancel")
        assertStatus(200, cancelled)
        assertEquals("cancelled", cancelled.json().string("status"))
        assertEquals(
            "ready",
            f.get("/api/v1/accounts/${f.accountId}/videos/$videoId").json().string("status"),
        )
        val cancelAgain = f.post("/api/v1/accounts/${f.accountId}/renders/$jobId/cancel")
        assertProblem(cancelAgain, 409, "already-terminal")
        // retry creates a fresh job with attempts+1
        val retry = f.post("/api/v1/accounts/${f.accountId}/renders/$jobId/retry")
        assertStatus(202, retry)
        assertEquals(1, retry.json().int("attempts"))
        assertNotEquals(jobId, retry.json().string("id"))
    }

    @Test fun renderQuotaAndValidation() {
        f.repo.updateAccount(
            f.repo.accountById(f.accountId)!!.copy(
                plan = PlanTier.FREE,
                renderMinutesUsed = 30,
            ),
        )
        val quota = f.post("/api/v1/accounts/${f.accountId}/videos/$videoId/renders", "{}")
        assertProblem(quota, 402, "quota-exceeded")
        f.repo.updateAccount(
            f.repo.accountById(f.accountId)!!.copy(
                plan = PlanTier.STUDIO,
                renderMinutesUsed = 0,
            ),
        )
        val badFormat =
            f.post(
                "/api/v1/accounts/${f.accountId}/videos/$videoId/renders",
                """{"format":"avi"}""",
            )
        assertProblem(badFormat, 422, "validation-failed")
    }

    @Test fun concurrentRenderLimit() {
        f.repo.updateAccount(
            f.repo.accountById(f.accountId)!!.copy(
                plan = PlanTier.FREE,
                renderMinutesUsed = 0,
            ),
        )
        assertStatus(202, f.post("/api/v1/accounts/${f.accountId}/videos/$videoId/renders", "{}"))
        val second = f.post("/api/v1/accounts/${f.accountId}/videos/$videoId/renders", "{}")
        assertProblem(second, 402, "quota-exceeded")
    }

    @Test fun deleteVideoWithActiveRenderRejected() {
        assertStatus(202, f.post("/api/v1/accounts/${f.accountId}/videos/$videoId/renders", "{}"))
        val delete = f.delete("/api/v1/accounts/${f.accountId}/videos/$videoId")
        assertProblem(delete, 409, "render-active")
    }

    @Test fun renderListFilters() {
        val job = f.post("/api/v1/accounts/${f.accountId}/videos/$videoId/renders", "{}")
        val jobId = job.json().string("id")!!
        f.post("/api/v1/accounts/${f.accountId}/renders/$jobId/cancel")
        f.post("/api/v1/accounts/${f.accountId}/videos/$videoId/renders", "{}")
        val queued = f.get("/api/v1/accounts/${f.accountId}/renders?status=queued")
        assertEquals(
            1,
            queued
                .json()
                .arr("items")!!
                .items.size,
        )
        val all = f.get("/api/v1/accounts/${f.accountId}/renders")
        assertEquals(
            2,
            all
                .json()
                .arr("items")!!
                .items.size,
        )
        val accountEvents = f.get("/api/v1/accounts/${f.accountId}/renders/events")
        assertStatus(200, accountEvents)
        assertTrue(accountEvents.bodyText.contains("stream.ready"))
    }
}

class FactoryAssetsTest {
    private lateinit var f: Fixture

    @BeforeEach fun setup() {
        f = Fixture()
        f.register()
        f.repo.updateAccount(f.repo.accountById(f.accountId)!!.copy(plan = PlanTier.STUDIO))
    }

    private fun uploadPng(name: String = "cover.png"): String {
        // 1x1 PNG header bytes + payload; sniffing only needs the magic
        val bytes =
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
                ByteArray(100) { it.toByte() }
        val sha = ETags.sha256Hex(bytes)
        val begin =
            f.post(
                "/api/v1/accounts/${f.accountId}/assets/uploads",
                """{"name":"$name","mimeType":"image/png","sizeBytes":${bytes.size},"sha256":"$sha"}""",
            )
        assertStatus(201, begin)
        val uploadId = begin.json().string("id")!!
        val chunk =
            f.request(
                HttpMethod.PUT,
                "/api/v1/accounts/${f.accountId}/assets/uploads/$uploadId/chunks/0",
                null,
                Headers.of("X-Chunk-Sha256" to sha),
                authenticated = true,
            )
        // body must be the raw bytes: use dispatch directly
        val raw =
            f.api.dispatch(
                f.router,
                HttpRequest(
                    HttpMethod.PUT,
                    "/api/v1/accounts/${f.accountId}/assets/uploads/$uploadId/chunks/0",
                    headers =
                        Headers.of(
                            "Cookie" to "${f.sessions.config.cookieName}=${f.cookie}",
                            "X-CSRF-Token" to f.csrf,
                            "X-Chunk-Sha256" to sha,
                        ),
                    body = bytes,
                ),
                f.nowMs,
            )
        assertStatus(200, raw)
        assertEquals(422, chunk.status.code) // empty chunk rejected by length validation
        val complete =
            f.post(
                "/api/v1/accounts/${f.accountId}/assets/uploads/$uploadId/complete",
            )
        assertStatus(201, complete)
        assertEquals("image", complete.json().string("kind"))
        return complete.json().string("id")!!
    }

    @Test fun chunkedUploadFlow() {
        val assetId = uploadPng()
        val get = f.get("/api/v1/accounts/${f.accountId}/assets/$assetId")
        assertStatus(200, get)
        assertEquals(108, get.json().int("sizeBytes"))
        val account = f.repo.accountById(f.accountId)!!
        assertEquals(108, account.storageUsedBytes)
        val patched =
            f.patch(
                "/api/v1/accounts/${f.accountId}/assets/$assetId",
                """{"name":"portada.png","folder":"covers","tags":["reels"]}""",
            )
        assertStatus(200, patched)
        assertEquals("covers", patched.json().string("folder"))
        assertStatus(204, f.delete("/api/v1/accounts/${f.accountId}/assets/$assetId"))
        assertEquals(0, f.repo.accountById(f.accountId)!!.storageUsedBytes)
    }

    @Test fun uploadValidation() {
        val badMime =
            f.post(
                "/api/v1/accounts/${f.accountId}/assets/uploads",
                """{"name":"x.exe","mimeType":"application/x-msdownload","sizeBytes":10}""",
            )
        assertProblem(badMime, 415, "unsupported-media-type")
        val tooBig =
            f.post(
                "/api/v1/accounts/${f.accountId}/assets/uploads",
                """{"name":"x.mp4","mimeType":"video/mp4","sizeBytes":${3L shl 30}}""",
            )
        assertProblem(tooBig, 422, "validation-failed")
        val begin =
            f.post(
                "/api/v1/accounts/${f.accountId}/assets/uploads",
                """{"name":"x.png","mimeType":"image/png","sizeBytes":10}""",
            )
        val uploadId = begin.json().string("id")!!
        val incomplete =
            f.post(
                "/api/v1/accounts/${f.accountId}/assets/uploads/$uploadId/complete",
            )
        assertProblem(incomplete, 409, "upload-incomplete")
        assertStatus(
            204,
            f.delete(
                "/api/v1/accounts/${f.accountId}/assets/uploads/$uploadId",
            ),
        )
    }

    @Test fun mimeSniffing() {
        assertEquals(
            "image/png",
            UploadManager.sniffMime(
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0, 0, 0, 0),
            ),
        )
        assertEquals(
            "image/jpeg",
            UploadManager.sniffMime(
                byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0),
            ),
        )
        assertEquals(
            "video/mp4",
            UploadManager.sniffMime(
                "....ftypisom".toByteArray(),
            ),
        )
        assertEquals("audio/mpeg", UploadManager.sniffMime("ID3....".toByteArray()))
        assertEquals("font/woff2", UploadManager.sniffMime("wOF2....".toByteArray()))
        assertNull(UploadManager.sniffMime(byteArrayOf(1, 2, 3, 4)))
        assertTrue(UploadManager.mimeCompatible("video/quicktime", "video/mp4"))
        assertFalse(UploadManager.mimeCompatible("image/png", "video/mp4"))
        assertTrue(UploadManager.mimeAllowed("image/webp"))
        assertFalse(UploadManager.mimeAllowed("text/html"))
    }

    @Test fun uploadManagerChunks() {
        val manager = UploadManager(chunkSize = 4)
        val session = manager.begin("acc", "f.bin", "image/png", 10, null, 0, SeededRandom(1))
        assertEquals(3, session.chunkCount)
        assertEquals(listOf(0, 1, 2), session.missingChunks)
        manager.putChunk(session.id, 2, byteArrayOf(8, 9), null, 0)
        manager.putChunk(session.id, 0, byteArrayOf(0, 1, 2, 3), null, 0)
        // idempotent re-put of same chunk
        manager.putChunk(session.id, 0, byteArrayOf(0, 1, 2, 3), null, 0)
        assertThrows(ApiException::class.java) {
            manager.putChunk(session.id, 0, byteArrayOf(9, 9, 9, 9), null, 0)
        }
        assertThrows(ApiException::class.java) { manager.assemble(session.id, 0) }
        manager.putChunk(session.id, 1, byteArrayOf(4, 5, 6, 7), null, 0)
        assertArrayEquals(ByteArray(10) { it.toByte() }, manager.assemble(session.id, 0))
        assertThrows(ApiException::class.java) {
            manager.putChunk(session.id, 5, ByteArray(4), null, 0)
        }
    }

    @Test fun multipartParsing() {
        val boundary = "----test-boundary"
        val body =
            (
                "--$boundary\r\nContent-Disposition: form-data; name=\"title\"\r\n\r\n" +
                    "Hola\r\n--$boundary\r\nContent-Disposition: form-data; name=\"file\"; " +
                    "filename=\"a.png\"\r\nContent-Type: image/png\r\n\r\n" +
                    "PNGDATA\r\n--$boundary--\r\n"
            ).toByteArray()
        val parts = Multipart.parse(body, boundary)
        assertEquals(2, parts.size)
        assertEquals("Hola", parts[0].text)
        assertEquals("a.png", parts[1].filename)
        assertEquals("PNGDATA", parts[1].text)
        assertThrows(IllegalArgumentException::class.java) {
            Multipart.parse("garbage".toByteArray(), boundary)
        }
    }

    @Test fun staticAssetsServing() {
        val assets =
            StaticAssets(
                listOf(
                    StaticFile("index.html", "<html>app</html>".toByteArray(), 0),
                    StaticFile("assets/app-1a2b3c4d.js", "console.log(1)".toByteArray(), 0),
                    StaticFile("assets/logo.png", ByteArray(100) { it.toByte() }, 0),
                ),
            )
        val index =
            assets.serve(
                HttpRequest(
                    HttpMethod.GET,
                    "/",
                    headers = Headers.of("Accept" to "text/html"),
                ),
                0,
            )
        // root path normalizes to "" and falls back to index for navigation
        assertNotNull(index)
        val spa =
            assets.serve(
                HttpRequest(
                    HttpMethod.GET,
                    "/projects/123/editor",
                    headers = Headers.of("Accept" to "text/html"),
                ),
                0,
            )!!
        assertEquals("<html>app</html>", spa.bodyText)
        assertTrue(spa.headers["Cache-Control"]!!.contains("no-cache"))
        val js = assets.serve(HttpRequest(HttpMethod.GET, "/assets/app-1a2b3c4d.js"), 0)!!
        assertTrue(js.headers["Cache-Control"]!!.contains("immutable"))
        val etag = js.headers["ETag"]!!
        val cached =
            assets.serve(
                HttpRequest(
                    HttpMethod.GET,
                    "/assets/app-1a2b3c4d.js",
                    headers = Headers.of("If-None-Match" to etag),
                ),
                0,
            )!!
        assertEquals(304, cached.status.code)
        val ranged =
            assets.serve(
                HttpRequest(
                    HttpMethod.GET,
                    "/assets/logo.png",
                    headers = Headers.of("Range" to "bytes=10-19"),
                ),
                0,
            )!!
        assertEquals(206, ranged.status.code)
        assertEquals(10, ranged.body.size)
        assertEquals("bytes 10-19/100", ranged.headers["Content-Range"])
        val traversal =
            assets.serve(
                HttpRequest(
                    HttpMethod.GET,
                    "/../secret.txt",
                    headers = Headers.of("Accept" to "application/json"),
                ),
                0,
            )
        assertNull(traversal)
        val missingFile =
            assets.serve(
                HttpRequest(
                    HttpMethod.GET,
                    "/assets/nope.js",
                    headers = Headers.of("Accept" to "text/html"),
                ),
                0,
            )
        assertNull(missingFile)
        assertFalse(StaticAssets.isSafeRelative("../etc/passwd"))
        assertTrue(StaticAssets.isSafeRelative("assets/app.js"))
    }

    @Test fun renderQueueFairnessAndLeases() {
        val queue = RenderQueue { account -> if (account == "acc_a") 1 else 2 }
        queue.enqueue(QueueEntry("job_1", "acc_a", 0, 0, 100))
        queue.enqueue(QueueEntry("job_2", "acc_a", 10, 0, 100))
        queue.enqueue(QueueEntry("job_3", "acc_b", 0, 0, 100))
        assertEquals("job_2", queue.next(0)!!.jobId) // priority first
        assertEquals("job_3", queue.next(0)!!.jobId) // acc_a at cap, acc_b runs
        assertNull(queue.next(0))
        assertTrue(queue.heartbeat("job_2", 6000))
        assertEquals(listOf("job_3"), queue.expiredLeases(10_000, 5000))
        queue.finish("job_2")
        assertEquals("job_1", queue.next(10_000)!!.jobId)
        // aging lets old low-priority work win
        val aging = RenderQueue { 1 }
        aging.enqueue(QueueEntry("old", "a", 0, 0, 1))
        aging.enqueue(QueueEntry("new", "a", 5, 600_000, 1))
        assertEquals("old", aging.next(600_000)!!.jobId)
    }

    @Test fun chunkPlanner() {
        val chunks = ChunkPlanner.plan(1000, workers = 4)
        assertEquals(4, chunks.size)
        assertEquals(1000, chunks.sumOf { it.frames })
        assertEquals(0, chunks.first().frameStart)
        assertEquals(1000, chunks.last().frameEndExclusive)
        assertTrue(chunks.zipWithNext().all { (a, b) -> a.frameEndExclusive == b.frameStart })
        val uneven = ChunkPlanner.plan(100, workers = 3, minChunkFrames = 1)
        assertEquals(listOf(34L, 33L, 33L), uneven.map { it.frames })
        assertTrue(ChunkPlanner.plan(0, 4).isEmpty())
        val (done, total) =
            ChunkPlanner.aggregateProgress(
                chunks,
                mapOf(0 to 250L, 1 to 125L),
            )
        assertEquals(375, done)
        assertEquals(1000, total)
    }

    @Test fun fakeServerLifecycle() {
        val server = FakeHttpServer()
        val f2 = Fixture(21)
        server.start(ServerConfig(port = 0)) { request ->
            f2.api.dispatch(f2.router, request, f2.nowMs)
        }
        assertTrue(server.isRunning)
        assertEquals(49152, server.boundPort)
        val health = server.get("/api/v1/health")
        assertEquals(200, health.status.code)
        assertEquals(1, server.requestsServed)
        server.stop(100)
        assertFalse(server.isRunning)
        assertThrows(IllegalStateException::class.java) { server.get("/api/v1/health") }
        val (config, warnings) =
            ServerConfig.fromEnv(
                mapOf(
                    "VS_PORT" to "9090",
                    "VS_ENGINE" to "cio",
                    "VS_UNKNOWN" to "x",
                ),
            )
        assertEquals(9090, config.port)
        assertEquals("cio", config.engine)
        assertEquals(1, warnings.size)
        assertTrue(
            ServerConfig(publicBaseUrl = "http://example.com")
                .validate()
                .any { it.contains("https") },
        )
    }
}

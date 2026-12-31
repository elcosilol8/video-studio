package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class FactoryClientTest {
    private val account = "acc_1"

    /** Every client request must match a real server route: client and
     *  server cannot drift apart. */
    @Test fun clientPathsMatchServerRoutes() {
        val router = Fixture().router
        val requests =
            listOf(
                FactoryClient.register("a@b.co", "password123", "Ana"),
                FactoryClient.login("a@b.co", "password123"),
                FactoryClient.logout(),
                FactoryClient.me(),
                FactoryClient.sessions(),
                FactoryClient.revokeSession("ses_1"),
                FactoryClient.changePassword("old123456", "new123456"),
                FactoryClient.forgotPassword("a@b.co"),
                FactoryClient.resetPassword("tok", "new123456"),
                FactoryClient.account(account),
                FactoryClient.usage(account),
                FactoryClient.members(account),
                FactoryClient.inviteMember(account, "b@c.co", "editor"),
                FactoryClient.removeMember(account, "usr_2"),
                FactoryClient.apiKeys(account),
                FactoryClient.createApiKey(account, "ci", listOf("renders:read"), "idem1"),
                FactoryClient.revokeApiKey(account, "key_1"),
                FactoryClient.audit(account),
                FactoryClient.projects(account, query = "reel"),
                FactoryClient.createProject(account, "Proyecto", "idem2"),
                FactoryClient.project(account, "prj_1"),
                FactoryClient.renameProject(account, "prj_1", "Nuevo"),
                FactoryClient.deleteProject(account, "prj_1"),
                FactoryClient.duplicateProject(account, "prj_1", "idem3"),
                FactoryClient.videos(account, "prj_1"),
                FactoryClient.createVideo(
                    account,
                    "prj_1",
                    "Video",
                    sampleDocument().toJson(),
                    "idem4",
                ),
                FactoryClient.video(account, "vid_1"),
                FactoryClient.saveDocument(account, "vid_1", sampleDocument().toJson()),
                FactoryClient.patchDocument(account, "vid_1", jsonObj { "fps" to 24 }),
                FactoryClient.videoVersions(account, "vid_1"),
                FactoryClient.deleteVideo(account, "vid_1"),
                FactoryClient.duplicateVideo(account, "vid_1", "idem5"),
                FactoryClient.bulkVideos(account, "delete", listOf("vid_1")),
                FactoryClient.createRender(account, "vid_1", "reel-1080x1920", "idem6"),
                FactoryClient.renders(account),
                FactoryClient.render(account, "job_1"),
                FactoryClient.cancelRender(account, "job_1"),
                FactoryClient.retryRender(account, "job_1", "idem7"),
                FactoryClient.assets(account, kind = "video"),
                FactoryClient.startUpload(account, "clip.mp4", 1000, "video/mp4", "idem8"),
                FactoryClient.completeUpload(account, "upl_1", "idem9"),
                FactoryClient.uploadStatus(account, "upl_1"),
                FactoryClient.abortUpload(account, "upl_1"),
                FactoryClient.deleteAsset(account, "ast_1"),
                FactoryClient.templates(account),
                FactoryClient.presets(account),
                FactoryClient.search(account, "hola"),
                FactoryClient.comments(account, "vid_1"),
                FactoryClient.addComment(account, "vid_1", "bien", 90),
                FactoryClient.notifications(),
                FactoryClient.markNotificationRead("ntf_1"),
                FactoryClient.shareLinks(account, "vid_1"),
                FactoryClient.createShareLink(account, "vid_1", 7, "idem10"),
                FactoryClient.webhooks(account),
                FactoryClient.health(),
                FactoryClient.openApi(),
            )
        for (request in requests) {
            val path =
                request.path
                    .substringBefore('?')
                    .removePrefix("/api/v1")
            val match = router.match(request.method, path)
            assertTrue(
                match is MatchResult.Found,
                "${request.method} ${request.path} -> $match",
            )
        }
        val chunkPath =
            FactoryClient
                .uploadChunkPath(account, "upl_1", 3)
                .removePrefix("/api/v1")
        assertTrue(router.match(HttpMethod.PUT, chunkPath) is MatchResult.Found)
        val events = FactoryClient.eventsPath(account).removePrefix("/api/v1")
        assertTrue(router.match(HttpMethod.GET, events) is MatchResult.Found)
    }

    @Test fun encodingAndBodies() {
        val request = FactoryClient.projects(account, query = "a b&c")
        assertTrue(request.path.contains("q=a%20b%26c"), request.path)
        val login = FactoryClient.login("a@b.co", "secret123", rememberMe = true)
        val body = JsonParser.parse(login.bodyJson!!).asObject()!!
        assertEquals("a@b.co", body.string("email"))
        assertEquals(true, body.bool("rememberMe"))
        assertEquals(
            "idem",
            FactoryClient
                .createProject(account, "P", "idem")
                .idempotencyKey,
        )
    }

    @Test fun responseParsingAndErrors() {
        val page =
            ClientResponse(
                200,
                """{"items":[{"id":"prj_1"},{"id":"prj_2"}],"nextCursor":"abc"}""",
            )
        val (items, cursor) = FactoryClient.parsePage(page)
        assertEquals(2, items.size)
        assertEquals("abc", cursor)
        val quota =
            ClientResponse(
                402,
                """{"code":"quota_exceeded","detail":"projects"}""",
            )
        assertTrue(FactoryClient.errorMessage(quota, "es").contains("Límite"))
        assertTrue(FactoryClient.errorMessage(quota, "en").contains("Plan limit"))
        val unknown = ClientResponse(500, "not json")
        assertTrue(FactoryClient.errorMessage(unknown, "es").contains("inesperado"))
    }
}

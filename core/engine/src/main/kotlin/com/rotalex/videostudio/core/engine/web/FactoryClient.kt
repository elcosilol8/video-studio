package com.rotalex.videostudio.core.engine.web

/** Typed client for the factory API (#91 shell side of #90): every endpoint
 *  the webapp calls, as request builders over [ClientRequest] plus response
 *  unwrapping. Paths mirror FactoryApi routes exactly; a test cross-checks
 *  them against the server router so client and server cannot drift. */
object FactoryClient {
    private fun enc(segment: String): String = PercentCodec.encode(segment)

    private fun body(build: JsonObjectBuilder.() -> Unit): String = jsonObj(build).render()

    // Auth
    fun register(
        email: String,
        password: String,
        displayName: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/auth/register",
        body {
            "email" to email
            "password" to password
            "displayName" to displayName
        },
    )

    fun login(
        email: String,
        password: String,
        rememberMe: Boolean = false,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/auth/login",
        body {
            "email" to email
            "password" to password
            "rememberMe" to rememberMe
        },
    )

    fun logout() = ClientRequest(HttpMethod.POST, "/api/v1/auth/logout")

    fun me() = ClientRequest(HttpMethod.GET, "/api/v1/auth/me")

    fun sessions() = ClientRequest(HttpMethod.GET, "/api/v1/auth/sessions")

    fun revokeSession(sessionId: String) =
        ClientRequest(
            HttpMethod.DELETE,
            "/api/v1/auth/sessions/${enc(sessionId)}",
        )

    fun changePassword(
        current: String,
        next: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/auth/password",
        body {
            "currentPassword" to current
            "newPassword" to next
        },
    )

    fun forgotPassword(email: String) = ClientRequest(HttpMethod.POST, "/api/v1/auth/password/forgot", body { "email" to email })

    fun resetPassword(
        token: String,
        newPassword: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/auth/password/reset",
        body {
            "token" to token
            "newPassword" to newPassword
        },
    )

    // Accounts & members
    fun account(accountId: String) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}")

    fun usage(accountId: String) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/usage")

    fun members(accountId: String) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/members")

    fun inviteMember(
        accountId: String,
        email: String,
        role: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/members/invites",
        body {
            "email" to email
            "role" to role
        },
    )

    fun removeMember(
        accountId: String,
        userId: String,
    ) = ClientRequest(
        HttpMethod.DELETE,
        "/api/v1/accounts/${enc(accountId)}/members/${enc(userId)}",
    )

    fun apiKeys(accountId: String) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/api-keys")

    fun createApiKey(
        accountId: String,
        name: String,
        scopes: List<String>,
        idempotencyKey: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/api-keys",
        body {
            "name" to name
            "scopes" to jsonArr(scopes.map { JsonString(it) })
        },
        idempotencyKey,
    )

    fun revokeApiKey(
        accountId: String,
        keyId: String,
    ) = ClientRequest(
        HttpMethod.DELETE,
        "/api/v1/accounts/${enc(accountId)}/api-keys/${enc(keyId)}",
    )

    fun audit(
        accountId: String,
        cursor: String? = null,
    ) = ClientRequest(
        HttpMethod.GET,
        "/api/v1/accounts/${enc(accountId)}/audit" +
            (cursor?.let { "?cursor=${enc(it)}" } ?: ""),
    )

    // Projects & videos
    fun projects(
        accountId: String,
        query: String? = null,
        cursor: String? = null,
        sort: String? = null,
    ): ClientRequest {
        val params = mutableListOf<String>()
        query?.let { params += "q=${enc(it)}" }
        cursor?.let { params += "cursor=${enc(it)}" }
        sort?.let { params += "sort=${enc(it)}" }
        val qs = if (params.isEmpty()) "" else "?" + params.joinToString("&")
        return ClientRequest(
            HttpMethod.GET,
            "/api/v1/accounts/${enc(accountId)}/projects$qs",
        )
    }

    fun createProject(
        accountId: String,
        name: String,
        idempotencyKey: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/projects",
        body { "name" to name },
        idempotencyKey,
    )

    fun project(
        accountId: String,
        projectId: String,
    ) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/projects/${enc(projectId)}")

    fun renameProject(
        accountId: String,
        projectId: String,
        name: String,
    ) = ClientRequest(
        HttpMethod.PATCH,
        "/api/v1/accounts/${enc(accountId)}/projects/${enc(projectId)}",
        body { "name" to name },
    )

    fun deleteProject(
        accountId: String,
        projectId: String,
    ) = ClientRequest(HttpMethod.DELETE, "/api/v1/accounts/${enc(accountId)}/projects/${enc(projectId)}")

    fun duplicateProject(
        accountId: String,
        projectId: String,
        idempotencyKey: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/projects/${enc(projectId)}/duplicate",
        null,
        idempotencyKey,
    )

    fun videos(
        accountId: String,
        projectId: String,
        cursor: String? = null,
    ) = ClientRequest(
        HttpMethod.GET,
        "/api/v1/accounts/${enc(accountId)}/projects/${enc(projectId)}/videos" +
            (cursor?.let { "?cursor=${enc(it)}" } ?: ""),
    )

    fun createVideo(
        accountId: String,
        projectId: String,
        title: String,
        document: JsonObject,
        idempotencyKey: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/projects/${enc(projectId)}/videos",
        body {
            "title" to title
            "document" to document
        },
        idempotencyKey,
    )

    fun video(
        accountId: String,
        videoId: String,
    ) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/videos/${enc(videoId)}")

    fun saveDocument(
        accountId: String,
        videoId: String,
        document: JsonObject,
    ) = ClientRequest(
        HttpMethod.PUT,
        "/api/v1/accounts/${enc(accountId)}/videos/${enc(videoId)}/document",
        document.render(),
    )

    fun patchDocument(
        accountId: String,
        videoId: String,
        mergePatch: JsonObject,
    ) = ClientRequest(
        HttpMethod.PATCH,
        "/api/v1/accounts/${enc(accountId)}/videos/${enc(videoId)}/document",
        mergePatch.render(),
    )

    fun videoVersions(
        accountId: String,
        videoId: String,
    ) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/videos/${enc(videoId)}/versions")

    fun deleteVideo(
        accountId: String,
        videoId: String,
    ) = ClientRequest(HttpMethod.DELETE, "/api/v1/accounts/${enc(accountId)}/videos/${enc(videoId)}")

    fun duplicateVideo(
        accountId: String,
        videoId: String,
        idempotencyKey: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/videos/${enc(videoId)}/duplicate",
        null,
        idempotencyKey,
    )

    fun bulkVideos(
        accountId: String,
        action: String,
        videoIds: List<String>,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/videos/bulk",
        body {
            "action" to action
            "videoIds" to jsonArr(videoIds.map { JsonString(it) })
        },
    )

    // Renders & assets
    fun createRender(
        accountId: String,
        videoId: String,
        presetId: String,
        idempotencyKey: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/videos/${enc(videoId)}/renders",
        body { "presetId" to presetId },
        idempotencyKey,
    )

    fun renders(accountId: String) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/renders")

    fun render(
        accountId: String,
        jobId: String,
    ) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/renders/${enc(jobId)}")

    fun cancelRender(
        accountId: String,
        jobId: String,
    ) = ClientRequest(HttpMethod.POST, "/api/v1/accounts/${enc(accountId)}/renders/${enc(jobId)}/cancel")

    fun retryRender(
        accountId: String,
        jobId: String,
        idempotencyKey: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/renders/${enc(jobId)}/retry",
        null,
        idempotencyKey,
    )

    fun assets(
        accountId: String,
        kind: String? = null,
        query: String? = null,
    ): ClientRequest {
        val params = mutableListOf<String>()
        kind?.let { params += "kind=${enc(it)}" }
        query?.let { params += "q=${enc(it)}" }
        val qs = if (params.isEmpty()) "" else "?" + params.joinToString("&")
        return ClientRequest(
            HttpMethod.GET,
            "/api/v1/accounts/${enc(accountId)}/assets$qs",
        )
    }

    fun startUpload(
        accountId: String,
        fileName: String,
        sizeBytes: Long,
        contentType: String,
        idempotencyKey: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/assets/uploads",
        body {
            "fileName" to fileName
            "sizeBytes" to sizeBytes
            "contentType" to contentType
        },
        idempotencyKey,
    )

    fun uploadChunkPath(
        accountId: String,
        uploadId: String,
        index: Int,
    ): String = "/api/v1/accounts/${enc(accountId)}/assets/uploads/${enc(uploadId)}/chunks/$index"

    fun completeUpload(
        accountId: String,
        uploadId: String,
        idempotencyKey: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/assets/uploads/${enc(uploadId)}/complete",
        null,
        idempotencyKey,
    )

    fun uploadStatus(
        accountId: String,
        uploadId: String,
    ) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/assets/uploads/${enc(uploadId)}")

    fun abortUpload(
        accountId: String,
        uploadId: String,
    ) = ClientRequest(HttpMethod.DELETE, "/api/v1/accounts/${enc(accountId)}/assets/uploads/${enc(uploadId)}")

    fun deleteAsset(
        accountId: String,
        assetId: String,
    ) = ClientRequest(HttpMethod.DELETE, "/api/v1/accounts/${enc(accountId)}/assets/${enc(assetId)}")

    // Discovery & collaboration
    fun templates(accountId: String) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/templates")

    fun presets(accountId: String) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/presets")

    fun search(
        accountId: String,
        query: String,
    ) = ClientRequest(
        HttpMethod.GET,
        "/api/v1/accounts/${enc(accountId)}/search?q=${enc(query)}",
    )

    fun comments(
        accountId: String,
        videoId: String,
    ) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/videos/${enc(videoId)}/comments")

    fun addComment(
        accountId: String,
        videoId: String,
        text: String,
        atFrame: Long?,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/videos/${enc(videoId)}/comments",
        body {
            "text" to text
            putIf("atFrame", atFrame?.let { JsonNumber.of(it) })
        },
    )

    fun notifications() = ClientRequest(HttpMethod.GET, "/api/v1/notifications")

    fun markNotificationRead(id: String) = ClientRequest(HttpMethod.POST, "/api/v1/notifications/${enc(id)}/read")

    fun shareLinks(
        accountId: String,
        videoId: String,
    ) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/videos/${enc(videoId)}/share-links")

    fun createShareLink(
        accountId: String,
        videoId: String,
        expiresInDays: Int?,
        idempotencyKey: String,
    ) = ClientRequest(
        HttpMethod.POST,
        "/api/v1/accounts/${enc(accountId)}/videos/${enc(videoId)}/share-links",
        body { putIf("expiresInDays", expiresInDays?.let { JsonNumber.of(it.toLong()) }) },
        idempotencyKey,
    )

    fun webhooks(accountId: String) = ClientRequest(HttpMethod.GET, "/api/v1/accounts/${enc(accountId)}/webhooks")

    fun health() = ClientRequest(HttpMethod.GET, "/health")

    fun openApi() = ClientRequest(HttpMethod.GET, "/openapi.json")

    fun eventsPath(accountId: String): String = "/api/v1/accounts/${enc(accountId)}/events"

    // Response unwrapping
    fun parseObject(response: ClientResponse): JsonObject? = JsonParser.parseOrNull(response.bodyJson)?.asObject()

    fun parsePage(response: ClientResponse): Pair<List<JsonObject>, String?> {
        val obj = parseObject(response) ?: return emptyList<JsonObject>() to null
        val items = obj.arr("items")?.items?.mapNotNull { it.asObject() } ?: emptyList()
        return items to obj.string("nextCursor")
    }

    fun errorMessage(
        response: ClientResponse,
        locale: String = "es",
    ): String {
        val problem = parseObject(response)
        val code = problem?.string("code")?.replace('_', '-')
        val detail = problem?.string("detail") ?: problem?.string("title")
        val es = locale.startsWith("es")
        return when (code) {
            "validation-failed" -> detail ?: if (es) "Revisá los datos" else "Check the data"
            "unauthorized" -> if (es) "Iniciá sesión de nuevo" else "Sign in again"
            "forbidden" -> if (es) "No tenés permiso" else "No permission"
            "not-found" -> if (es) "No se encontró" else "Not found"
            "quota-exceeded" -> if (es) "Límite del plan alcanzado" else "Plan limit reached"
            "rate-limited" ->
                if (es) {
                    "Demasiadas solicitudes, esperá un poco"
                } else {
                    "Too many requests, wait a bit"
                }
            "precondition-failed" ->
                if (es) {
                    "Otra persona guardó cambios; recargá"
                } else {
                    "Someone else saved changes; reload"
                }
            else -> detail ?: (if (es) "Error inesperado" else "Unexpected error")
        }
    }
}

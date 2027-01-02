package com.rotalex.videostudio.tui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URI

/**
 * Outcome of one create-project request. [projectId] is the id
 * the server derived from the name, present only on success so
 * the host can move the cursor onto the new row.
 */
data class TuiProjectCreateOutcome(
    val result: TuiActionResult,
    val projectId: String? = null,
)

/**
 * Lists the projects of the connected studio server through
 * `GET /api/projects`, the same token-protected route the
 * connection probe checks. Throws [IllegalStateException] with
 * a user-facing message on any failure; the token is sent as a
 * header only and never appears in messages.
 */
fun fetchTuiProjects(
    connection: TuiConnection,
    timeoutMs: Int = PROJECT_TIMEOUT_MS,
): List<TuiProject> {
    val response = request(connection, "GET", "/api/projects", null, timeoutMs)
    if (response.status !in HTTP_SUCCESS) {
        error(projectsError("list projects", response))
    }
    val root =
        runCatching { Json.parseToJsonElement(response.body) as? JsonArray }
            .getOrNull()
            ?: error("Server returned a malformed project list")
    return root.mapNotNull { element -> parseProject(element as? JsonObject) }
}

/**
 * Creates one project on the connected studio server through
 * `POST /api/projects` with a `StudioProjectDraft` body (name
 * plus account; the server derives the id). Every failure is a
 * failed [TuiActionResult] carrying the server message, never
 * an exception, so the form can reopen with the drafts intact.
 */
fun createTuiProject(
    connection: TuiConnection,
    name: String,
    account: String,
    timeoutMs: Int = PROJECT_TIMEOUT_MS,
): TuiProjectCreateOutcome {
    val body =
        buildJsonObject {
            put("name", name)
            put("account", account)
        }.toString()
    val response =
        runCatching {
            request(connection, "POST", "/api/projects", body, timeoutMs)
        }
    val project =
        response
            .getOrNull()
            ?.takeIf { it.status in HTTP_SUCCESS }
            ?.let { ok ->
                runCatching {
                    parseProject(Json.parseToJsonElement(ok.body) as? JsonObject)
                }.getOrNull()
            }
    return when {
        response.isFailure -> {
            failedCreate(
                response.exceptionOrNull()?.message ?: "Server unreachable",
            )
        }

        response.getOrThrow().status !in HTTP_SUCCESS -> {
            failedCreate(projectsError("create project", response.getOrThrow()))
        }

        project == null -> {
            failedCreate("Server returned a malformed created project")
        }

        else -> {
            TuiProjectCreateOutcome(
                result =
                    TuiActionResult(
                        actionId = "create-project",
                        ok = true,
                        message = "Project created: ${project.id} · ${project.name}",
                        detail = "account ${project.account}",
                    ),
                projectId = project.id,
            )
        }
    }
}

private fun failedCreate(message: String): TuiProjectCreateOutcome =
    TuiProjectCreateOutcome(
        result =
            TuiActionResult(
                actionId = "create-project",
                ok = false,
                message = message,
            ),
    )

private fun parseProject(root: JsonObject?): TuiProject? =
    root?.stringField("id")?.let { id ->
        TuiProject(
            id = id,
            name = root.stringField("name") ?: id,
            account = root.stringField("account") ?: "",
            cueCount = (root["cues"] as? JsonArray)?.size ?: 0,
        )
    }

private fun JsonObject.stringField(name: String): String? {
    return ((this[name]) as? JsonPrimitive)
        ?.contentOrNull
        ?.takeIf { it.isNotBlank() }
}

private data class ProjectResponse(
    val status: Int,
    val body: String,
)

private fun request(
    connection: TuiConnection,
    method: String,
    path: String,
    body: String?,
    timeoutMs: Int,
): ProjectResponse {
    val url = connection.serverUrl.trim().trimEnd('/') + path
    val http = URI(url).toURL().openConnection() as HttpURLConnection
    http.connectTimeout = timeoutMs
    http.readTimeout = timeoutMs
    http.requestMethod = method
    connection.token?.trim()?.takeIf { it.isNotEmpty() }?.let { token ->
        http.setRequestProperty("X-Studio-Token", token)
    }
    try {
        if (body != null) {
            http.doOutput = true
            http.setRequestProperty("Content-Type", "application/json")
            http.outputStream.use { stream ->
                stream.write(body.toByteArray(Charsets.UTF_8))
            }
        }
        val status = http.responseCode
        val stream = if (status in HTTP_SUCCESS) http.inputStream else http.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        return ProjectResponse(status, text)
    } finally {
        http.disconnect()
    }
}

private fun projectsError(
    action: String,
    response: ProjectResponse,
): String =
    when (response.status) {
        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> {
            "Token rejected. Press c and enter the token printed by serve."
        }

        else -> {
            val serverMessage =
                runCatching {
                    val root = Json.parseToJsonElement(response.body) as? JsonObject
                    root?.stringField("error") ?: root?.stringField("message")
                }.getOrNull()
            if (serverMessage != null) {
                "Could not $action: $serverMessage"
            } else {
                "Could not $action: server answered HTTP ${response.status}"
            }
        }
    }

private const val PROJECT_TIMEOUT_MS: Int = 5_000
private const val HTTP_OK: Int = 200
private const val HTTP_SUCCESS_MAX: Int = 299
private val HTTP_SUCCESS = HTTP_OK..HTTP_SUCCESS_MAX
private const val HTTP_UNAUTHORIZED: Int = 401
private const val HTTP_FORBIDDEN: Int = 403

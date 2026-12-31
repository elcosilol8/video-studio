package com.rotalex.videostudio.core.engine.mcp2

/**
 * MCP resources: application-controlled context addressed by URI.
 *
 * Resources expose factory state as readable documents (project overview,
 * video timeline, preset catalog, audit summary, skill guide) without
 * spending tool calls. Every read is grant-scoped exactly like a tool call:
 * the URI names an account implicitly through the session grant, never
 * through a parameter a model can forge.
 */
data class ResourceTemplate(
    val uriTemplate: String,
    val name: String,
    val title: String,
    val description: String,
    val mimeType: String = "application/json",
    val requiredScope: Scope,
) {
    fun toJson(): JsonObject =
        jObj(
            "uriTemplate" to jStr(uriTemplate),
            "name" to jStr(name),
            "title" to jStr(title),
            "description" to jStr(description),
            "mimeType" to jStr(mimeType),
        )

    /** Variable names in the template, e.g. {projectId}. */
    fun variables(): List<String> = Regex("\\{([A-Za-z][A-Za-z0-9_]*)}").findAll(uriTemplate).map { it.groupValues[1] }.toList()

    /** Matches a concrete URI, returning variable bindings or null. */
    fun match(uri: String): Map<String, String>? {
        val pattern = StringBuilder("^")
        var index = 0
        val regex = Regex("\\{([A-Za-z][A-Za-z0-9_]*)}")
        for (match in regex.findAll(uriTemplate)) {
            pattern.append(Regex.escape(uriTemplate.substring(index, match.range.first)))
            pattern.append("(?<").append(match.groupValues[1]).append(">[^/]+)")
            index = match.range.last + 1
        }
        pattern.append(Regex.escape(uriTemplate.substring(index))).append("$")
        val matched = Regex(pattern.toString()).matchEntire(uri) ?: return null
        return variables().associateWith { name ->
            matched.groups[name]?.value ?: return null
        }
    }

    fun expand(bindings: Map<String, String>): String {
        var uri = uriTemplate
        for ((name, value) in bindings) {
            uri = uri.replace("{$name}", value)
        }
        return uri
    }
}

data class ResourceDescriptor(
    val uri: String,
    val name: String,
    val title: String,
    val description: String,
    val mimeType: String = "application/json",
    val sizeBytes: Long? = null,
) {
    fun toJson(): JsonObject {
        val fields =
            linkedMapOf<String, JsonValue>(
                "uri" to jStr(uri),
                "name" to jStr(name),
                "title" to jStr(title),
                "description" to jStr(description),
                "mimeType" to jStr(mimeType),
            )
        sizeBytes?.let { fields["size"] = jNum(it) }
        return JsonObject(fields)
    }
}

class ResourceRegistry(
    private val executor: OperationExecutor,
    private val templates: List<ResourceTemplate> = defaultTemplates(),
) {
    fun templatesList(): Outcome<JsonValue> =
        Outcome.ok(
            jObj("resourceTemplates" to JsonArray(templates.map { it.toJson() })),
        )

    fun list(
        session: McpSession,
        params: JsonObject,
    ): Outcome<JsonValue> {
        val grant = session.grant
        val resources = ArrayList<ResourceDescriptor>()
        resources.add(
            ResourceDescriptor(
                uri = "videostudio://account/overview",
                name = "account-overview",
                title = "Account overview",
                description = "Account profile, plan and collection counts.",
            ),
        )
        resources.add(
            ResourceDescriptor(
                uri = "videostudio://factory/capabilities",
                name = "factory-capabilities",
                title = "Factory capabilities",
                description = "Engine version, formats and feature flags.",
            ),
        )
        resources.add(
            ResourceDescriptor(
                uri = "videostudio://factory/skill",
                name = "factory-skill",
                title = "Factory skill guide",
                description = "Generated SKILL.md describing every tool this grant can call.",
                mimeType = "text/markdown",
            ),
        )
        if (grant.coversScope(Scopes.PROJECTS_READ)) {
            for (project in executor.state.list(Collection.PROJECTS, grant.accountId)) {
                resources.add(
                    ResourceDescriptor(
                        uri = "videostudio://projects/${project.id}",
                        name = "project-${project.id}",
                        title = project.string("name") ?: project.id,
                        description = project.string("description") ?: "Project overview",
                    ),
                )
            }
        }
        val page = Pagination.paginate(resources, params.string("cursor"), 100)
        return page.map { paged ->
            val fields =
                linkedMapOf<String, JsonValue>(
                    "resources" to JsonArray(paged.items.map { it.toJson() }),
                )
            paged.nextCursor?.let { fields["nextCursor"] = jStr(it) }
            JsonObject(fields) as JsonValue
        }
    }

    fun read(
        session: McpSession,
        params: JsonObject,
    ): Outcome<JsonValue> {
        val uri =
            params.string("uri")
                ?: return Outcome.err(McpFailure.invalidParams("resources/read requires a uri"))
        val grant = session.grant
        val content: Outcome<Pair<String, String>> =
            when {
                uri == "videostudio://account/overview" -> readAccountOverview(grant)
                uri == "videostudio://factory/capabilities" ->
                    Outcome.ok(
                        "application/json" to
                            jObj(
                                "engineVersion" to jStr(McpProtocol.SERVER_VERSION),
                                "tools" to jNum(executor.registry.size),
                                "namespaces" to
                                    executor.registry
                                        .namespaces()
                                        .toList()
                                        .toJsonArray(),
                            ).pretty(),
                    )
                uri == "videostudio://factory/skill" ->
                    Outcome.ok(
                        "text/markdown" to SkillGenerator.generate(executor.registry, grant),
                    )
                uri == "videostudio://audit/summary" -> readAuditSummary(grant)
                uri == "videostudio://quota" -> readQuota(grant)
                else -> readTemplated(session, uri)
            }
        return content.map { (mimeType, text) ->
            jObj(
                "contents" to
                    jArr(
                        jObj(
                            "uri" to jStr(uri),
                            "mimeType" to jStr(mimeType),
                            "text" to jStr(text),
                        ),
                    ),
            ) as JsonValue
        }
    }

    private fun readAccountOverview(grant: Grant): Outcome<Pair<String, String>> {
        val account =
            executor.state.get(Collection.ACCOUNTS, grant.accountId, grant.accountId)
                ?: return Outcome.err(McpFailure.notFound("account", grant.accountId))
        val overview =
            account
                .toJson()
                .with("projects", jNum(executor.state.count(Collection.PROJECTS, grant.accountId)))
                .with("videos", jNum(executor.state.count(Collection.VIDEOS, grant.accountId)))
                .with("renders", jNum(executor.state.count(Collection.RENDERS, grant.accountId)))
                .with("publications", jNum(executor.state.count(Collection.PUBLICATIONS, grant.accountId)))
        return Outcome.ok("application/json" to overview.pretty())
    }

    private fun readAuditSummary(grant: Grant): Outcome<Pair<String, String>> {
        if (!grant.coversScope(Scopes.AUDIT_READ)) {
            return Outcome.err(
                McpFailure.permissionDenied("read audit summary", "missing scope audit:read", "audit:read"),
            )
        }
        val summary = executor.audit.summarize(grant.accountId, 0, Long.MAX_VALUE)
        return Outcome.ok("application/json" to summary.toJson().pretty())
    }

    private fun readQuota(grant: Grant): Outcome<Pair<String, String>> {
        val usage = executor.quotas.allUsage(grant.accountId, grant.principalId, 0)
        return Outcome.ok(
            "application/json" to
                jObj(
                    "quotas" to JsonArray(usage.map { it.toJson(0) }),
                ).pretty(),
        )
    }

    private fun readTemplated(
        session: McpSession,
        uri: String,
    ): Outcome<Pair<String, String>> {
        val grant = session.grant
        for (template in templates) {
            val bindings = template.match(uri) ?: continue
            if (!grant.coversScope(template.requiredScope)) {
                return Outcome.err(
                    McpFailure.permissionDenied(
                        "read resource $uri",
                        "missing scope ${template.requiredScope}",
                        template.requiredScope.toString(),
                    ),
                )
            }
            return when (template.name) {
                "project" -> {
                    val project =
                        executor.state.get(
                            Collection.PROJECTS,
                            grant.accountId,
                            bindings.getValue("projectId"),
                        ) ?: return Outcome.err(McpFailure.notFound("project", bindings.getValue("projectId")))
                    val videos =
                        executor.state.list(Collection.VIDEOS, grant.accountId) {
                            it.string("projectId") == project.id
                        }
                    Outcome.ok(
                        "application/json" to
                            project
                                .toJson()
                                .with("videos", JsonArray(videos.map { it.toJson() }))
                                .pretty(),
                    )
                }
                "video" -> {
                    val video =
                        executor.state.get(
                            Collection.VIDEOS,
                            grant.accountId,
                            bindings.getValue("videoId"),
                        ) ?: return Outcome.err(McpFailure.notFound("video", bindings.getValue("videoId")))
                    val scenes =
                        executor.state
                            .list(Collection.SCENES, grant.accountId) {
                                it.string("videoId") == video.id
                            }.sortedBy { it.long("order") ?: 0 }
                    Outcome.ok(
                        "application/json" to
                            video
                                .toJson()
                                .with("scenes", JsonArray(scenes.map { it.toJson() }))
                                .pretty(),
                    )
                }
                "video-script" -> {
                    val video =
                        executor.state.get(
                            Collection.VIDEOS,
                            grant.accountId,
                            bindings.getValue("videoId"),
                        ) ?: return Outcome.err(McpFailure.notFound("video", bindings.getValue("videoId")))
                    Outcome.ok("text/plain" to (video.string("script") ?: ""))
                }
                "preset" -> {
                    val preset =
                        executor.state.get(
                            Collection.PRESETS,
                            grant.accountId,
                            bindings.getValue("presetId"),
                        ) ?: return Outcome.err(McpFailure.notFound("preset", bindings.getValue("presetId")))
                    Outcome.ok("application/json" to preset.toJson().pretty())
                }
                "recipe" -> {
                    val recipe =
                        executor.state.get(
                            Collection.RECIPES,
                            grant.accountId,
                            bindings.getValue("recipeId"),
                        ) ?: return Outcome.err(McpFailure.notFound("recipe", bindings.getValue("recipeId")))
                    Outcome.ok("application/json" to recipe.toJson().pretty())
                }
                else -> Outcome.err(McpFailure.notFound("resource", uri))
            }
        }
        return Outcome.err(
            McpFailure(
                ErrorKind.NOT_FOUND,
                "resource_not_found",
                "resource '$uri' does not exist",
                hint = "Call resources/list or resources/templates/list to discover URIs.",
            ),
        )
    }

    fun subscribe(
        session: McpSession,
        params: JsonObject,
    ): Outcome<JsonValue> {
        val uri =
            params.string("uri")
                ?: return Outcome.err(McpFailure.invalidParams("resources/subscribe requires a uri"))
        session.subscribe(uri)
        return Outcome.ok(JsonObject.EMPTY)
    }

    fun unsubscribe(
        session: McpSession,
        params: JsonObject,
    ): Outcome<JsonValue> {
        val uri =
            params.string("uri")
                ?: return Outcome.err(McpFailure.invalidParams("resources/unsubscribe requires a uri"))
        session.unsubscribe(uri)
        return Outcome.ok(JsonObject.EMPTY)
    }

    /** notifications/resources/updated payload for a changed resource. */
    fun updatedNotification(uri: String): JsonObject = JsonRpc.notification("notifications/resources/updated", jObj("uri" to jStr(uri)))

    fun completeArgument(
        uriTemplate: String,
        argumentName: String,
        partial: String,
        session: McpSession,
    ): List<String> {
        val grant = session.grant
        val candidates =
            when (argumentName) {
                "projectId" -> executor.state.list(Collection.PROJECTS, grant.accountId).map { it.id }
                "videoId" -> executor.state.list(Collection.VIDEOS, grant.accountId).map { it.id }
                "presetId" -> executor.state.list(Collection.PRESETS, grant.accountId).map { it.id }
                "recipeId" -> executor.state.list(Collection.RECIPES, grant.accountId).map { it.id }
                else -> emptyList()
            }
        return candidates.filter { it.startsWith(partial) }.sorted()
    }

    companion object {
        fun default(executor: OperationExecutor): ResourceRegistry = ResourceRegistry(executor)

        fun defaultTemplates(): List<ResourceTemplate> =
            listOf(
                ResourceTemplate(
                    "videostudio://projects/{projectId}",
                    "project",
                    "Project",
                    "Project overview with its videos.",
                    requiredScope = Scopes.PROJECTS_READ,
                ),
                ResourceTemplate(
                    "videostudio://videos/{videoId}",
                    "video",
                    "Video",
                    "Video detail with its scene timeline.",
                    requiredScope = Scopes.VIDEOS_READ,
                ),
                ResourceTemplate(
                    "videostudio://videos/{videoId}/script",
                    "video-script",
                    "Video script",
                    "Narration script as plain text.",
                    mimeType = "text/plain",
                    requiredScope = Scopes.VIDEOS_READ,
                ),
                ResourceTemplate(
                    "videostudio://presets/{presetId}",
                    "preset",
                    "Preset",
                    "Visual preset parameters.",
                    requiredScope = Scopes.PRESETS_READ,
                ),
                ResourceTemplate(
                    "videostudio://recipes/{recipeId}",
                    "recipe",
                    "Recipe",
                    "Recipe definition as JSON.",
                    requiredScope = Scopes.RECIPES_READ,
                ),
            )
    }
}

/** MCP prompts: user-controlled templates that start common workflows. */
data class PromptArgument(
    val name: String,
    val description: String,
    val required: Boolean = true,
    val completions: List<String> = emptyList(),
)

data class PromptTemplate(
    val name: String,
    val title: String,
    val description: String,
    val arguments: List<PromptArgument>,
    /** Message template with {{argument}} placeholders. */
    val messageTemplate: String,
) {
    fun toJson(): JsonObject =
        jObj(
            "name" to jStr(name),
            "title" to jStr(title),
            "description" to jStr(description),
            "arguments" to
                JsonArray(
                    arguments.map {
                        jObj(
                            "name" to jStr(it.name),
                            "description" to jStr(it.description),
                            "required" to jBool(it.required),
                        )
                    },
                ),
        )

    fun render(provided: JsonObject): Outcome<JsonObject> {
        val missing = arguments.filter { it.required && provided.string(it.name) == null }
        if (missing.isNotEmpty()) {
            return Outcome.err(
                McpFailure.invalidParams(
                    "missing prompt arguments: ${missing.map { it.name }}",
                ),
            )
        }
        var text = messageTemplate
        for (argument in arguments) {
            val value = provided.string(argument.name) ?: ""
            text = text.replace("{{${argument.name}}}", value)
        }
        return Outcome.ok(
            jObj(
                "description" to jStr(description),
                "messages" to
                    jArr(
                        jObj(
                            "role" to jStr("user"),
                            "content" to jObj("type" to jStr("text"), "text" to jStr(text)),
                        ),
                    ),
            ),
        )
    }
}

class PromptRegistry(
    private val prompts: List<PromptTemplate>,
) {
    fun list(params: JsonObject): Outcome<JsonValue> {
        val page = Pagination.paginate(prompts, params.string("cursor"), 100)
        return page.map { paged ->
            val fields =
                linkedMapOf<String, JsonValue>(
                    "prompts" to JsonArray(paged.items.map { it.toJson() }),
                )
            paged.nextCursor?.let { fields["nextCursor"] = jStr(it) }
            JsonObject(fields) as JsonValue
        }
    }

    fun get(params: JsonObject): Outcome<JsonValue> {
        val name =
            params.string("name")
                ?: return Outcome.err(McpFailure.invalidParams("prompts/get requires a name"))
        val prompt =
            prompts.firstOrNull { it.name == name }
                ?: return Outcome.err(McpFailure.notFound("prompt", name))
        return prompt.render(params.obj("arguments") ?: JsonObject.EMPTY).map { it as JsonValue }
    }

    fun completeArgument(
        promptName: String,
        argumentName: String,
        partial: String,
    ): List<String> {
        val prompt = prompts.firstOrNull { it.name == promptName } ?: return emptyList()
        val argument = prompt.arguments.firstOrNull { it.name == argumentName } ?: return emptyList()
        return argument.completions.filter { it.startsWith(partial) }
    }

    fun all(): List<PromptTemplate> = prompts

    companion object {
        fun default(): PromptRegistry =
            PromptRegistry(
                listOf(
                    PromptTemplate(
                        name = "create-reel",
                        title = "Create a reel",
                        description = "Plan and create a short-form video from a topic, with dry-run before writing.",
                        arguments =
                            listOf(
                                PromptArgument("topic", "What the reel is about"),
                                PromptArgument("projectId", "Project to create it in"),
                                PromptArgument("durationSeconds", "Target duration", required = false),
                            ),
                        messageTemplate =
                            "Create a reel about {{topic}} in project {{projectId}}" +
                                " (target {{durationSeconds}} seconds). First list presets and pick one that fits, " +
                                "then dry-run videos.create and scenes.add, show me the plan, and only apply after I confirm. " +
                                "Structure: hook, problem, evidence, one micro-action at the end.",
                    ),
                    PromptTemplate(
                        name = "weekly-batch",
                        title = "Weekly batch",
                        description = "Produce a week of videos from a list of topics using the weekly-batch recipe.",
                        arguments =
                            listOf(
                                PromptArgument("projectId", "Project to fill"),
                                PromptArgument("topics", "Comma-separated topics"),
                            ),
                        messageTemplate =
                            "Run the weekly-batch recipe in project {{projectId}} for these topics: {{topics}}. " +
                                "Dry-run the whole recipe first and report estimated cost and any step that needs approval.",
                    ),
                    PromptTemplate(
                        name = "review-before-publish",
                        title = "Review before publishing",
                        description = "Validate a video and summarize risks before scheduling publication.",
                        arguments =
                            listOf(
                                PromptArgument("projectId", "Project id"),
                                PromptArgument("videoId", "Video id"),
                            ),
                        messageTemplate =
                            "Review video {{videoId}} in project {{projectId}} before publishing: " +
                                "run videos.validate, check the timeline for gaps, confirm a succeeded render exists, " +
                                "and summarize caption, cover and schedule. Do not publish; report only.",
                    ),
                    PromptTemplate(
                        name = "audit-my-agent",
                        title = "Audit my agent",
                        description = "Summarize what AI agents did on this account and verify the audit chain.",
                        arguments =
                            listOf(
                                PromptArgument("windowDays", "Days to look back", required = false),
                            ),
                        messageTemplate =
                            "Verify the audit chain with audit.verify, then list the last {{windowDays}} days " +
                                "of agent activity: denied calls, destructive calls, approvals and total cost. Flag anything unusual.",
                    ),
                    PromptTemplate(
                        name = "fix-failed-render",
                        title = "Fix a failed render",
                        description = "Diagnose a failed render and propose the smallest fix.",
                        arguments =
                            listOf(
                                PromptArgument("renderId", "Failed render id"),
                            ),
                        messageTemplate =
                            "Diagnose render {{renderId}}: read its status, validate the video, " +
                                "identify the failing scene or parameter, and propose a fix. Retry only after I confirm.",
                    ),
                ),
            )
    }
}

/**
 * Elicitation: asking the human, through the client, for structured input
 * mid-call. Used for approval confirmations and missing choices. Sensitive
 * fields (passwords, tokens) are refused by construction, per MCP guidance.
 */
object Elicitation {
    data class Field(
        val name: String,
        val title: String,
        val type: String, // string | number | boolean | enum
        val required: Boolean = true,
        val enumValues: List<String> = emptyList(),
        val description: String = "",
    )

    private val FORBIDDEN_FIELD_NAMES =
        setOf(
            "password",
            "passwd",
            "secret",
            "token",
            "api_key",
            "apikey",
            "credential",
            "private_key",
            "otp",
            "pin",
        )

    fun buildRequest(
        message: String,
        fields: List<Field>,
    ): Outcome<JsonObject> {
        for (field in fields) {
            if (field.name.lowercase() in FORBIDDEN_FIELD_NAMES) {
                return Outcome.err(
                    McpFailure.unsupported(
                        "elicitation must never request '${field.name}'; use a secure credential flow instead",
                    ),
                )
            }
        }
        val properties = LinkedHashMap<String, JsonValue>()
        for (field in fields) {
            properties[field.name] =
                when (field.type) {
                    "enum" ->
                        jObj(
                            "type" to jStr("string"),
                            "title" to jStr(field.title),
                            "description" to jStr(field.description),
                            "enum" to field.enumValues.toJsonArray(),
                        )
                    else ->
                        jObj(
                            "type" to jStr(field.type),
                            "title" to jStr(field.title),
                            "description" to jStr(field.description),
                        )
                }
        }
        return Outcome.ok(
            jObj(
                "message" to jStr(message),
                "requestedSchema" to
                    jObj(
                        "type" to jStr("object"),
                        "properties" to JsonObject(properties),
                        "required" to fields.filter { it.required }.map { it.name }.toJsonArray(),
                    ),
            ),
        )
    }

    /** Validates an elicitation response against the fields that were asked. */
    fun validateResponse(
        fields: List<Field>,
        response: JsonObject,
    ): Outcome<JsonObject> {
        val action = response.string("action")
        if (action != "accept") {
            return Outcome.err(
                McpFailure(
                    ErrorKind.CANCELLED,
                    "elicitation_declined",
                    "user did not accept the elicitation (action=$action)",
                ),
            )
        }
        val content = response.obj("content") ?: JsonObject.EMPTY
        val problems = ArrayList<String>()
        for (field in fields) {
            val value = content[field.name]
            if (value == null) {
                if (field.required) problems.add("missing field '${field.name}'")
                continue
            }
            val typeOk =
                when (field.type) {
                    "string", "enum" -> value is JsonString
                    "number" -> value is JsonNumber
                    "boolean" -> value is JsonBool
                    else -> true
                }
            if (!typeOk) problems.add("field '${field.name}' must be ${field.type}")
            if (field.type == "enum" && value is JsonString && value.value !in field.enumValues) {
                problems.add("field '${field.name}' must be one of ${field.enumValues}")
            }
        }
        if (problems.isNotEmpty()) {
            return Outcome.err(McpFailure.invalidParams(problems.joinToString("; ")))
        }
        return Outcome.ok(content)
    }

    /** Approval confirmation elicitation for a frozen approval request. */
    fun approvalConfirmation(approval: ApprovalRequest): Outcome<JsonObject> =
        buildRequest(
            message = "Approve this operation?\n\n${approval.summaryForHuman()}",
            fields =
                listOf(
                    Field(
                        name = "decision",
                        title = "Decision",
                        type = "enum",
                        enumValues = listOf("approved", "rejected"),
                        description = "Approving executes exactly the planned call.",
                    ),
                    Field(
                        name = "note",
                        title = "Note",
                        type = "string",
                        required = false,
                        description = "Optional note recorded in the audit log.",
                    ),
                ),
        )
}

/**
 * Sampling guard: the server asking the client's model to generate text.
 * Denied by default; when enabled, bounded by token budget and redaction,
 * because sampling spends the user's model budget from server initiative.
 */
data class SamplingPolicy(
    val enabled: Boolean = false,
    val maxTokensPerRequest: Int = 1_000,
    val maxRequestsPerSession: Int = 10,
    val allowedPurposes: Set<String> = setOf("caption_draft", "title_suggestions", "script_polish"),
) {
    fun check(
        purpose: String,
        maxTokens: Int,
        requestsSoFar: Int,
        clientSupportsSampling: Boolean,
    ): Outcome<Unit> {
        if (!enabled) {
            return Outcome.err(McpFailure.unsupported("sampling is disabled on this server"))
        }
        if (!clientSupportsSampling) {
            return Outcome.err(McpFailure.unsupported("client did not declare sampling capability"))
        }
        if (purpose !in allowedPurposes) {
            return Outcome.err(McpFailure.unsupported("sampling purpose '$purpose' is not allowed"))
        }
        if (maxTokens > maxTokensPerRequest) {
            return Outcome.err(
                McpFailure.invalidParams("maxTokens $maxTokens exceeds policy limit $maxTokensPerRequest"),
            )
        }
        if (requestsSoFar >= maxRequestsPerSession) {
            return Outcome.err(
                McpFailure(
                    ErrorKind.QUOTA_EXCEEDED,
                    "sampling_quota",
                    "sampling request limit for this session reached",
                ),
            )
        }
        return Outcome.ok(Unit)
    }

    /** Builds a sampling/createMessage request with redacted prompt text. */
    fun buildRequest(
        purpose: String,
        prompt: String,
        maxTokens: Int,
    ): JsonObject =
        jObj(
            "messages" to
                jArr(
                    jObj(
                        "role" to jStr("user"),
                        "content" to
                            jObj(
                                "type" to jStr("text"),
                                "text" to jStr(Redactor.redactText(prompt).text),
                            ),
                    ),
                ),
            "maxTokens" to jNum(maxTokens),
            "_meta" to jObj("purpose" to jStr(purpose)),
        )
}

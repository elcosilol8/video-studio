package com.rotalex.videostudio.core.engine.mcp2

/**
 * Reference handlers for the operation catalog, against [FactoryState].
 *
 * These are the semantics the real factory adapters must preserve: account
 * isolation on every lookup, optimistic concurrency on updates, explicit
 * preconditions with model-actionable errors, declared effects for dry-run
 * and approval prompts, and untrusted content fenced on the way out.
 * External side effects (actual publishing, notifications) are represented
 * as state transitions plus effects; the distribution package performs them.
 */
object FactoryHandlers {
    private fun pageJson(
        items: List<JsonObject>,
        cursor: String?,
        limit: Int,
    ): JsonObject {
        val page = Pagination.paginate(items, cursor, limit).getOrThrow()
        return jObj(
            "items" to JsonArray(page.items),
            "total" to jNum(page.total),
            "nextCursor" to page.nextCursor.toJson(),
        )
    }

    private fun effect(
        kind: EffectKind,
        type: String,
        id: String?,
        summary: String,
        reversible: Boolean = true,
        compensation: String? = null,
    ) = PlannedEffect(kind, type, id, summary, reversible = reversible, compensationTool = compensation)

    private fun videoInProject(
        state: FactoryState,
        ctx: CallContext,
        args: JsonObject,
    ): Record {
        val video = state.require(Collection.VIDEOS, ctx.accountId, args.string("videoId")!!)
        val projectId = args.string("projectId")
        if (projectId != null && video.string("projectId") != projectId) {
            throw McpFailure.notFound("video", video.id)
        }
        return video
    }

    private fun scenesOf(
        state: FactoryState,
        ctx: CallContext,
        videoId: String,
    ): List<Record> =
        state
            .list(Collection.SCENES, ctx.accountId) { it.string("videoId") == videoId }
            .sortedWith(compareBy({ it.long("order") ?: 0L }, { it.long("startMs") ?: 0L }, { it.id }))

    private fun hasSucceededRender(
        state: FactoryState,
        ctx: CallContext,
        videoId: String,
    ): Boolean =
        state
            .list(Collection.RENDERS, ctx.accountId) {
                it.string("videoId") == videoId && it.string("status") == "succeeded"
            }.isNotEmpty()

    /** Simulated render worker: queued renders finish after a deterministic delay. */
    private fun advanceRenders(
        state: FactoryState,
        ctx: CallContext,
    ) {
        for (render in state.list(Collection.RENDERS, ctx.accountId)) {
            val status = render.string("status")
            if ((status == "queued" || status == "running") &&
                ctx.nowMs - render.createdAtMs >= RENDER_SIMULATION_MS
            ) {
                state.update(
                    Collection.RENDERS,
                    ctx.accountId,
                    render.id,
                    jObj(
                        "status" to jStr("succeeded"),
                        "progress" to jNum(100),
                        "outputPath" to jStr("renders/${render.id}.mp4"),
                        "finishedAtMs" to jNum(ctx.nowMs),
                    ),
                    ctx.nowMs,
                )
                val videoId = render.string("videoId")
                if (videoId != null) {
                    state.get(Collection.VIDEOS, ctx.accountId, videoId)?.let { video ->
                        if (video.string("status") == "rendering") {
                            state.update(
                                Collection.VIDEOS,
                                ctx.accountId,
                                video.id,
                                jObj("status" to jStr("ready")),
                                ctx.nowMs,
                            )
                        }
                    }
                }
            }
        }
    }

    const val RENDER_SIMULATION_MS: Long = 30_000

    val handlers: Map<String, OperationHandler> =
        mapOf(
            "account.get" to
                OperationHandler { ctx, state, args ->
                    val account =
                        state.get(Collection.ACCOUNTS, ctx.accountId, ctx.accountId)
                            ?: throw McpFailure.notFound("account", ctx.accountId)
                    var payload = account.toJson()
                    if (args.bool("includeUsage") == true) {
                        payload =
                            payload.with(
                                "usage",
                                jObj(
                                    "projects" to jNum(state.count(Collection.PROJECTS, ctx.accountId)),
                                    "videos" to jNum(state.count(Collection.VIDEOS, ctx.accountId)),
                                    "renders" to jNum(state.count(Collection.RENDERS, ctx.accountId)),
                                    "publications" to jNum(state.count(Collection.PUBLICATIONS, ctx.accountId)),
                                ),
                            )
                    }
                    HandlerResult(payload)
                },
            "account.update" to
                OperationHandler { ctx, state, args ->
                    val patch = JsonObject(args.fields.filterKeys { it in setOf("name", "locale") })
                    if (patch.fields.isEmpty()) throw McpFailure.invalidParams("nothing to update: pass name and/or locale")
                    val updated = state.update(Collection.ACCOUNTS, ctx.accountId, ctx.accountId, patch, ctx.nowMs)
                    HandlerResult(
                        updated.toJson(),
                        listOf(effect(EffectKind.UPDATE, "account", updated.id, "Update account settings")),
                    )
                },
            "members.list" to
                OperationHandler { ctx, state, args ->
                    val members = state.list(Collection.MEMBERS, ctx.accountId).map { it.toJson() }
                    HandlerResult(pageJson(members, args.string("cursor"), args.int("limit") ?: 50))
                },
            "members.invite" to
                OperationHandler { ctx, state, args ->
                    val email = args.string("email")!!
                    val existing = state.list(Collection.MEMBERS, ctx.accountId) { it.string("email") == email }
                    if (existing.isNotEmpty()) throw McpFailure.conflict("'$email' is already a member or invitee")
                    val member =
                        state.insert(
                            Collection.MEMBERS,
                            ctx.accountId,
                            jObj(
                                "email" to jStr(email),
                                "role" to jStr(args.string("role")!!),
                                "status" to jStr("invited"),
                                "invitedBy" to jStr(ctx.principalId),
                                "expiresAtMs" to jNum(ctx.nowMs + 7 * 24 * 60 * 60 * 1_000L),
                            ),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        member.toJson(),
                        listOf(
                            effect(EffectKind.CREATE, "member", member.id, "Invite $email as ${args.string("role")}"),
                            effect(EffectKind.NOTIFY, "member", member.id, "Send invitation email to $email"),
                        ),
                    )
                },
            "members.remove" to
                OperationHandler { ctx, state, args ->
                    val member = state.require(Collection.MEMBERS, ctx.accountId, args.string("memberId")!!)
                    if (member.string("role") == "owner") {
                        val owners = state.list(Collection.MEMBERS, ctx.accountId) { it.string("role") == "owner" }
                        if (owners.size <= 1) {
                            throw McpFailure(
                                ErrorKind.PRECONDITION_FAILED,
                                "last_owner",
                                "the last owner of an account cannot be removed",
                            )
                        }
                    }
                    state.delete(Collection.MEMBERS, ctx.accountId, member.id)
                    HandlerResult(
                        jObj("removed" to jStr(member.id)),
                        listOf(
                            effect(EffectKind.DELETE, "member", member.id, "Remove member ${member.string("email")}", reversible = false),
                        ),
                    )
                },
            "quota.get" to
                OperationHandler { ctx, _, _ ->
                    HandlerResult(
                        jObj(
                            "quotas" to
                                JsonArray(
                                    ctx.quotas.allUsage(ctx.accountId, ctx.principalId, ctx.nowMs).map { it.toJson(ctx.nowMs) },
                                ),
                        ),
                    )
                },
            "factory.health" to
                OperationHandler { ctx, state, _ ->
                    advanceRenders(state, ctx)
                    val queued = state.list(Collection.RENDERS, ctx.accountId) { it.string("status") == "queued" }.size
                    val running = state.list(Collection.RENDERS, ctx.accountId) { it.string("status") == "running" }.size
                    HandlerResult(
                        jObj(
                            "status" to jStr("ok"),
                            "engineVersion" to jStr("1.0.0"),
                            "queuedRenders" to jNum(queued),
                            "runningRenders" to jNum(running),
                            "integrityProblems" to state.integrityProblems().toJsonArray(),
                        ),
                    )
                },
            "factory.capabilities" to
                OperationHandler { _, _, _ ->
                    HandlerResult(
                        jObj(
                            "engineVersion" to jStr("1.0.0"),
                            "protocolVersions" to listOf("2025-06-18", "2025-03-26").toJsonArray(),
                            "videoFormats" to listOf("mp4", "webm", "mov").toJsonArray(),
                            "codecs" to listOf("h264", "h265", "vp9", "av1").toJsonArray(),
                            "maxWidth" to jNum(3840),
                            "maxHeight" to jNum(3840),
                            "maxFps" to jNum(60),
                            "features" to
                                jObj(
                                    "dryRun" to jBool(true),
                                    "approvals" to jBool(true),
                                    "recipes" to jBool(true),
                                    "structuredContent" to jBool(true),
                                    "elicitation" to jBool(true),
                                ),
                        ),
                    )
                },
            "search.global" to
                OperationHandler { ctx, state, args ->
                    val query = args.string("query")!!
                    val limit = args.int("limit") ?: 20
                    val collections =
                        listOf(
                            Collection.PROJECTS,
                            Collection.VIDEOS,
                            Collection.ASSETS,
                            Collection.PRESETS,
                            Collection.TEMPLATES,
                        )
                    val results =
                        collections
                            .flatMap { collection ->
                                RecordSearch
                                    .search(
                                        state.list(collection, ctx.accountId),
                                        query,
                                        listOf("name", "title", "slug", "description"),
                                        limit,
                                    ).map { record ->
                                        jObj(
                                            "type" to jStr(collection.label),
                                            "id" to jStr(record.id),
                                            "title" to (record.string("title") ?: record.string("name") ?: record.id).toJson(),
                                        )
                                    }
                            }.take(limit)
                    HandlerResult(jObj("query" to jStr(query), "results" to JsonArray(results)))
                },
            "projects.list" to
                OperationHandler { ctx, state, args ->
                    val status = args.string("status")
                    val projects =
                        state
                            .list(Collection.PROJECTS, ctx.accountId) {
                                status == null || it.string("status") == status
                            }.map { it.toJson() }
                    HandlerResult(pageJson(projects, args.string("cursor"), args.int("limit") ?: 50))
                },
            "projects.get" to
                OperationHandler { ctx, state, args ->
                    val project = state.require(Collection.PROJECTS, ctx.accountId, args.string("projectId")!!)
                    val videos = state.list(Collection.VIDEOS, ctx.accountId) { it.string("projectId") == project.id }
                    HandlerResult(
                        project
                            .toJson()
                            .with("videoCount", jNum(videos.size))
                            .with("publishedCount", jNum(videos.count { it.string("status") == "published" })),
                    )
                },
            "projects.create" to
                OperationHandler { ctx, state, args ->
                    val slug = args.string("slug")!!
                    val clash = state.list(Collection.PROJECTS, ctx.accountId) { it.string("slug") == slug }
                    if (clash.isNotEmpty()) throw McpFailure.conflict("project slug '$slug' is already used")
                    val project =
                        state.insert(
                            Collection.PROJECTS,
                            ctx.accountId,
                            jObj(
                                "name" to jStr(args.string("name")!!),
                                "slug" to jStr(slug),
                                "description" to (args.string("description") ?: "").toJson(),
                                "status" to jStr("active"),
                            ),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        project.toJson(),
                        listOf(
                            effect(
                                EffectKind.CREATE,
                                "project",
                                project.id,
                                "Create project '${args.string("name")}'",
                                compensation = "projects.archive",
                            ),
                        ),
                    )
                },
            "projects.update" to
                OperationHandler { ctx, state, args ->
                    val patch = JsonObject(args.fields.filterKeys { it in setOf("name", "description") })
                    if (patch.fields.isEmpty()) throw McpFailure.invalidParams("nothing to update")
                    val updated =
                        state.update(
                            Collection.PROJECTS,
                            ctx.accountId,
                            args.string("projectId")!!,
                            patch,
                            ctx.nowMs,
                            expectedVersion = args.long("expectedVersion"),
                        )
                    HandlerResult(
                        updated.toJson(),
                        listOf(effect(EffectKind.UPDATE, "project", updated.id, "Update project metadata")),
                    )
                },
            "projects.duplicate" to
                OperationHandler { ctx, state, args ->
                    val source = state.require(Collection.PROJECTS, ctx.accountId, args.string("projectId")!!)
                    val slug = args.string("slug")!!
                    if (state.list(Collection.PROJECTS, ctx.accountId) { it.string("slug") == slug }.isNotEmpty()) {
                        throw McpFailure.conflict("project slug '$slug' is already used")
                    }
                    val copy =
                        state.insert(
                            Collection.PROJECTS,
                            ctx.accountId,
                            source.fields
                                .with("name", jStr(args.string("name")!!))
                                .with("slug", jStr(slug))
                                .with("status", jStr("active"))
                                .with("duplicatedFrom", jStr(source.id)),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        copy.toJson(),
                        listOf(effect(EffectKind.CREATE, "project", copy.id, "Duplicate project ${source.id} as '${args.string("name")}'")),
                    )
                },
            "projects.archive" to
                OperationHandler { ctx, state, args ->
                    val project = state.require(Collection.PROJECTS, ctx.accountId, args.string("projectId")!!)
                    val activeRenders =
                        state.list(Collection.RENDERS, ctx.accountId) {
                            it.string("projectId") == project.id && it.string("status") in setOf("queued", "running")
                        }
                    if (activeRenders.isNotEmpty()) {
                        throw McpFailure(
                            ErrorKind.PRECONDITION_FAILED,
                            "renders_active",
                            "project has ${activeRenders.size} active renders; cancel them before archiving",
                        )
                    }
                    val updated =
                        state.update(
                            Collection.PROJECTS,
                            ctx.accountId,
                            project.id,
                            jObj("status" to jStr("archived")),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        updated.toJson(),
                        listOf(effect(EffectKind.UPDATE, "project", project.id, "Archive project '${project.string("name")}'")),
                    )
                },
            "projects.delete" to
                OperationHandler { ctx, state, args ->
                    val project = state.require(Collection.PROJECTS, ctx.accountId, args.string("projectId")!!)
                    if (project.string("status") != "archived") {
                        throw McpFailure(
                            ErrorKind.PRECONDITION_FAILED,
                            "project_not_archived",
                            "only archived projects can be deleted",
                            hint = "Call projects.archive first, review, then delete.",
                        )
                    }
                    if (args.string("confirmSlug") != project.string("slug")) {
                        throw McpFailure(
                            ErrorKind.PRECONDITION_FAILED,
                            "confirm_slug_mismatch",
                            "confirmSlug does not match the project slug",
                        )
                    }
                    val videos = state.list(Collection.VIDEOS, ctx.accountId) { it.string("projectId") == project.id }
                    videos.forEach { video ->
                        scenesOf(state, ctx, video.id).forEach { state.delete(Collection.SCENES, ctx.accountId, it.id) }
                        state.delete(Collection.VIDEOS, ctx.accountId, video.id)
                    }
                    state.delete(Collection.PROJECTS, ctx.accountId, project.id)
                    HandlerResult(
                        jObj("deleted" to jStr(project.id), "videosDeleted" to jNum(videos.size)),
                        listOf(
                            effect(
                                EffectKind.DELETE,
                                "project",
                                project.id,
                                "Permanently delete project '${project.string("name")}' and ${videos.size} videos",
                                reversible = false,
                            ),
                        ),
                    )
                },
            "videos.list" to
                OperationHandler { ctx, state, args ->
                    val projectId = args.string("projectId")!!
                    state.require(Collection.PROJECTS, ctx.accountId, projectId)
                    val status = args.string("status")
                    val videos =
                        state
                            .list(Collection.VIDEOS, ctx.accountId) {
                                it.string("projectId") == projectId && (status == null || it.string("status") == status)
                            }.map { it.toJson() }
                    HandlerResult(pageJson(videos, args.string("cursor"), args.int("limit") ?: 50))
                },
            "videos.get" to
                OperationHandler { ctx, state, args ->
                    advanceRenders(state, ctx)
                    val video = videoInProject(state, ctx, args)
                    val scenes = scenesOf(state, ctx, video.id)
                    HandlerResult(
                        video
                            .toJson()
                            .with("sceneCount", jNum(scenes.size))
                            .with("hasSucceededRender", jBool(hasSucceededRender(state, ctx, video.id))),
                    )
                },
            "videos.create" to
                OperationHandler { ctx, state, args ->
                    val project = state.require(Collection.PROJECTS, ctx.accountId, args.string("projectId")!!)
                    if (project.string("status") == "archived") {
                        throw McpFailure(
                            ErrorKind.PRECONDITION_FAILED,
                            "project_archived",
                            "cannot create videos in an archived project",
                        )
                    }
                    args.string("presetId")?.let { state.require(Collection.PRESETS, ctx.accountId, it) }
                    val video =
                        state.insert(
                            Collection.VIDEOS,
                            ctx.accountId,
                            jObj(
                                "projectId" to jStr(project.id),
                                "title" to jStr(args.string("title")!!),
                                "status" to jStr("draft"),
                                "durationMs" to jNum(args.long("durationMs") ?: 45_000L),
                                "width" to jNum(args.int("width") ?: 1080),
                                "height" to jNum(args.int("height") ?: 1920),
                                "fps" to jNum(args.int("fps") ?: 30),
                                "language" to jStr(args.string("language") ?: "es-AR"),
                                "presetId" to args.string("presetId").toJson(),
                            ),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        video.toJson(),
                        listOf(
                            effect(
                                EffectKind.CREATE,
                                "video",
                                video.id,
                                "Create draft video '${args.string("title")}'",
                                compensation = "videos.delete",
                            ),
                        ),
                    )
                },
            "videos.update" to
                OperationHandler { ctx, state, args ->
                    val video = videoInProject(state, ctx, args)
                    val patch =
                        JsonObject(
                            args.fields.filterKeys { it in setOf("title", "durationMs", "presetId") },
                        )
                    if (patch.fields.isEmpty()) throw McpFailure.invalidParams("nothing to update")
                    val updated =
                        state.update(
                            Collection.VIDEOS,
                            ctx.accountId,
                            video.id,
                            patch,
                            ctx.nowMs,
                            expectedVersion = args.long("expectedVersion"),
                        )
                    HandlerResult(
                        updated.toJson(),
                        listOf(effect(EffectKind.UPDATE, "video", video.id, "Update video metadata")),
                    )
                },
            "videos.duplicate" to
                OperationHandler { ctx, state, args ->
                    val source = videoInProject(state, ctx, args)
                    val copy =
                        state.insert(
                            Collection.VIDEOS,
                            ctx.accountId,
                            source.fields
                                .with("title", jStr(args.string("title") ?: (source.string("title") + " (copia)")))
                                .with("status", jStr("draft"))
                                .with("duplicatedFrom", jStr(source.id)),
                            ctx.nowMs,
                        )
                    val scenes = scenesOf(state, ctx, source.id)
                    scenes.forEach { scene ->
                        state.insert(
                            Collection.SCENES,
                            ctx.accountId,
                            scene.fields.with("videoId", jStr(copy.id)),
                            ctx.nowMs,
                        )
                    }
                    HandlerResult(
                        copy.toJson().with("scenesCopied", jNum(scenes.size)),
                        listOf(effect(EffectKind.CREATE, "video", copy.id, "Duplicate video ${source.id} with ${scenes.size} scenes")),
                    )
                },
            "videos.delete" to
                OperationHandler { ctx, state, args ->
                    val video = videoInProject(state, ctx, args)
                    if (video.string("status") == "published") {
                        throw McpFailure(
                            ErrorKind.PRECONDITION_FAILED,
                            "video_published",
                            "published videos cannot be deleted; cancel publications first",
                        )
                    }
                    val scenes = scenesOf(state, ctx, video.id)
                    scenes.forEach { state.delete(Collection.SCENES, ctx.accountId, it.id) }
                    state.delete(Collection.VIDEOS, ctx.accountId, video.id)
                    HandlerResult(
                        jObj("deleted" to jStr(video.id), "scenesDeleted" to jNum(scenes.size)),
                        listOf(
                            effect(
                                EffectKind.DELETE,
                                "video",
                                video.id,
                                "Delete video '${video.string("title")}' and ${scenes.size} scenes",
                                reversible = false,
                            ),
                        ),
                    )
                },
            "videos.validate" to
                OperationHandler { ctx, state, args ->
                    val video = videoInProject(state, ctx, args)
                    val scenes = scenesOf(state, ctx, video.id)
                    val problems = ArrayList<String>()
                    val warnings = ArrayList<String>()
                    if (scenes.isEmpty()) problems.add("video has no scenes")
                    val durationMs = video.long("durationMs") ?: 0
                    var cursor = 0L
                    for (scene in scenes) {
                        val start = scene.long("startMs") ?: 0
                        val end = scene.long("endMs") ?: 0
                        if (end <= start) problems.add("scene ${scene.id} ends before it starts")
                        if (start > cursor) warnings.add("gap of ${start - cursor}ms before scene ${scene.id}")
                        if (start < cursor) problems.add("scene ${scene.id} overlaps the previous scene")
                        cursor = maxOf(cursor, end)
                    }
                    if (scenes.isNotEmpty() && cursor != durationMs) {
                        warnings.add("scenes end at ${cursor}ms but video duration is ${durationMs}ms")
                    }
                    if (video.string("script").isNullOrBlank()) warnings.add("no narration script set")
                    if (video.string("presetId") == null) warnings.add("no preset selected")
                    val width = video.long("width") ?: 0
                    val height = video.long("height") ?: 0
                    if (height > 0 && width * 16 != height * 9 && width * 4 != height * 5 && width != height) {
                        warnings.add("aspect ratio ${width}x$height is not 9:16, 4:5 or 1:1")
                    }
                    HandlerResult(
                        jObj(
                            "videoId" to jStr(video.id),
                            "valid" to jBool(problems.isEmpty()),
                            "problems" to problems.toJsonArray(),
                            "warnings" to warnings.toJsonArray(),
                            "sceneCount" to jNum(scenes.size),
                            "timelineEndMs" to jNum(cursor),
                        ),
                        preconditions =
                            listOf(
                                PreconditionResult("has_scenes", scenes.isNotEmpty(), "${scenes.size} scenes"),
                                PreconditionResult("timeline_contiguous", problems.none { "overlap" in it }, "no overlaps"),
                            ),
                    )
                },
            "videos.timeline" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    val scenes = scenesOf(state, ctx, video.id)
                    HandlerResult(
                        jObj(
                            "videoId" to jStr(video.id),
                            "durationMs" to jNum(video.long("durationMs") ?: 0),
                            "scenes" to JsonArray(scenes.map { it.toJson() }),
                        ),
                    )
                },
            "videos.set_script" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    val script = args.string("script")!!
                    val words = script.split(Regex("\\s+")).filter { it.isNotBlank() }.size
                    // ~150 wpm narration pace for Spanish short-form voice-over.
                    val estimatedMs = words * 400L
                    val updated =
                        state.update(
                            Collection.VIDEOS,
                            ctx.accountId,
                            video.id,
                            jObj(
                                "script" to jStr(script),
                                "scriptWords" to jNum(words),
                                "scriptEstimatedMs" to jNum(estimatedMs),
                                "language" to jStr(args.string("language") ?: video.string("language") ?: "es-AR"),
                            ),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        updated.toJson().without("script").with("scriptWords", jNum(words)),
                        listOf(effect(EffectKind.UPDATE, "video", video.id, "Replace narration script ($words words, ~${estimatedMs}ms)")),
                    )
                },
            "videos.generate_captions" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    val script =
                        video.string("script")
                            ?: throw McpFailure(
                                ErrorKind.PRECONDITION_FAILED,
                                "no_script",
                                "video has no script; call videos.set_script first",
                            )
                    val style = args.string("style") ?: "karaoke"
                    val words = script.split(Regex("\\s+")).filter { it.isNotBlank() }
                    val durationMs = video.long("durationMs") ?: (words.size * 400L)
                    val perWord = if (words.isEmpty()) 0 else durationMs / words.size
                    val cues =
                        when (style) {
                            "word" ->
                                words.mapIndexed { index, word ->
                                    jObj(
                                        "startMs" to jNum(index * perWord),
                                        "endMs" to jNum((index + 1) * perWord),
                                        "text" to jStr(word),
                                    )
                                }
                            else ->
                                words.chunked(6).mapIndexed { index, chunk ->
                                    jObj(
                                        "startMs" to jNum(index * 6 * perWord),
                                        "endMs" to jNum(minOf(durationMs, (index + 1) * 6 * perWord)),
                                        "text" to jStr(chunk.joinToString(" ")),
                                        "words" to chunk.toJsonArray(),
                                    )
                                }
                        }
                    state.update(
                        Collection.VIDEOS,
                        ctx.accountId,
                        video.id,
                        jObj("captionStyle" to jStr(style), "captionCues" to jNum(cues.size)),
                        ctx.nowMs,
                    )
                    HandlerResult(
                        jObj(
                            "videoId" to jStr(video.id),
                            "style" to jStr(style),
                            "cueCount" to jNum(cues.size),
                            "cues" to JsonArray(cues.take(200)),
                        ),
                        listOf(effect(EffectKind.UPDATE, "video", video.id, "Generate $style captions (${cues.size} cues)")),
                    )
                },
            "scenes.list" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    HandlerResult(
                        jObj(
                            "videoId" to jStr(video.id),
                            "items" to JsonArray(scenesOf(state, ctx, video.id).map { it.toJson() }),
                        ),
                    )
                },
            "scenes.add" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    val start = args.long("startMs")!!
                    val end = args.long("endMs")!!
                    if (end <= start) {
                        throw McpFailure.validation(
                            listOf(SchemaViolation("/endMs", "endMs must be greater than startMs", "range")),
                        )
                    }
                    val existing = scenesOf(state, ctx, video.id)
                    val overlap =
                        existing.firstOrNull {
                            start < (it.long("endMs") ?: 0) && end > (it.long("startMs") ?: 0)
                        }
                    if (overlap != null) {
                        throw McpFailure.conflict("scene overlaps existing scene ${overlap.id} (${overlap.string("name")})")
                    }
                    val scene =
                        state.insert(
                            Collection.SCENES,
                            ctx.accountId,
                            jObj(
                                "videoId" to jStr(video.id),
                                "name" to jStr(args.string("name")!!),
                                "kind" to jStr(args.string("kind")!!),
                                "order" to jNum(existing.size),
                                "startMs" to jNum(start),
                                "endMs" to jNum(end),
                                "presetId" to args.string("presetId").toJson(),
                            ),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        scene.toJson(),
                        listOf(
                            effect(
                                EffectKind.CREATE,
                                "scene",
                                scene.id,
                                "Add ${args.string("kind")} scene '${args.string("name")}'",
                                compensation = "scenes.remove",
                            ),
                        ),
                    )
                },
            "scenes.update" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    val scene = state.require(Collection.SCENES, ctx.accountId, args.string("sceneId")!!)
                    if (scene.string("videoId") != video.id) throw McpFailure.notFound("scene", scene.id)
                    val patch = JsonObject(args.fields.filterKeys { it in setOf("name", "startMs", "endMs") })
                    if (patch.fields.isEmpty()) throw McpFailure.invalidParams("nothing to update")
                    val newStart = patch.long("startMs") ?: scene.long("startMs") ?: 0
                    val newEnd = patch.long("endMs") ?: scene.long("endMs") ?: 0
                    if (newEnd <= newStart) {
                        throw McpFailure.validation(
                            listOf(SchemaViolation("/endMs", "endMs must be greater than startMs", "range")),
                        )
                    }
                    val updated =
                        state.update(
                            Collection.SCENES,
                            ctx.accountId,
                            scene.id,
                            patch,
                            ctx.nowMs,
                            expectedVersion = args.long("expectedVersion"),
                        )
                    HandlerResult(
                        updated.toJson(),
                        listOf(effect(EffectKind.UPDATE, "scene", scene.id, "Update scene '${scene.string("name")}'")),
                    )
                },
            "scenes.remove" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    val scene = state.require(Collection.SCENES, ctx.accountId, args.string("sceneId")!!)
                    if (scene.string("videoId") != video.id) throw McpFailure.notFound("scene", scene.id)
                    state.delete(Collection.SCENES, ctx.accountId, scene.id)
                    HandlerResult(
                        jObj("removed" to jStr(scene.id)),
                        listOf(effect(EffectKind.DELETE, "scene", scene.id, "Remove scene '${scene.string("name")}'")),
                    )
                },
            "scenes.reorder" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    val sceneIds = args.stringList("sceneIds")!!
                    val existing = scenesOf(state, ctx, video.id)
                    if (sceneIds.toSet() != existing.map { it.id }.toSet()) {
                        throw McpFailure.validation(
                            listOf(
                                SchemaViolation(
                                    "/sceneIds",
                                    "sceneIds must list every scene of the video exactly once",
                                    "set",
                                ),
                            ),
                        )
                    }
                    var cursor = 0L
                    val reordered =
                        sceneIds.mapIndexed { index, sceneId ->
                            val scene = existing.first { it.id == sceneId }
                            val duration = (scene.long("endMs") ?: 0) - (scene.long("startMs") ?: 0)
                            val updated =
                                state.update(
                                    Collection.SCENES,
                                    ctx.accountId,
                                    sceneId,
                                    jObj(
                                        "order" to jNum(index),
                                        "startMs" to jNum(cursor),
                                        "endMs" to jNum(cursor + duration),
                                    ),
                                    ctx.nowMs,
                                )
                            cursor += duration
                            updated
                        }
                    HandlerResult(
                        jObj(
                            "videoId" to jStr(video.id),
                            "items" to JsonArray(reordered.map { it.toJson() }),
                            "timelineEndMs" to jNum(cursor),
                        ),
                        listOf(effect(EffectKind.UPDATE, "video", video.id, "Reorder ${sceneIds.size} scenes")),
                    )
                },
            "scenes.split" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    val scene = state.require(Collection.SCENES, ctx.accountId, args.string("sceneId")!!)
                    if (scene.string("videoId") != video.id) throw McpFailure.notFound("scene", scene.id)
                    val atMs = args.long("atMs")!!
                    val start = scene.long("startMs") ?: 0
                    val end = scene.long("endMs") ?: 0
                    if (atMs <= start || atMs >= end) {
                        throw McpFailure.validation(
                            listOf(SchemaViolation("/atMs", "atMs must fall strictly inside the scene ($start..$end)", "range")),
                        )
                    }
                    val first =
                        state.update(
                            Collection.SCENES,
                            ctx.accountId,
                            scene.id,
                            jObj("endMs" to jNum(atMs)),
                            ctx.nowMs,
                        )
                    val second =
                        state.insert(
                            Collection.SCENES,
                            ctx.accountId,
                            scene.fields
                                .with("name", jStr((scene.string("name") ?: "Scene") + " (2)"))
                                .with("startMs", jNum(atMs))
                                .with("order", jNum((scene.long("order") ?: 0) + 1)),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        jObj("first" to first.toJson(), "second" to second.toJson()),
                        listOf(effect(EffectKind.CREATE, "scene", second.id, "Split scene '${scene.string("name")}' at ${atMs}ms")),
                    )
                },
            "assets.list" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val kind = args.string("kind")
                    val projectId = args.string("projectId")
                    val assets =
                        state
                            .list(Collection.ASSETS, ctx.accountId) {
                                (kind == null || it.string("kind") == kind) &&
                                    (projectId == null || it.string("projectId") == projectId)
                            }.map { it.toJson() }
                    HandlerResult(pageJson(assets, args.string("cursor"), args.int("limit") ?: 50))
                },
            "assets.register" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val kind = args.string("kind")!!
                    val extensions =
                        when (kind) {
                            "image" -> setOf("png", "jpg", "jpeg", "webp", "svg")
                            "audio" -> setOf("mp3", "wav", "ogg", "m4a", "flac")
                            "video" -> setOf("mp4", "webm", "mov")
                            "font" -> setOf("ttf", "otf", "woff2")
                            else -> null
                        }
                    val path = PathGuard.normalizeRelative(args.string("path")!!, extensions).getOrThrow()
                    val asset =
                        state.insert(
                            Collection.ASSETS,
                            ctx.accountId,
                            jObj(
                                "path" to jStr(path),
                                "kind" to jStr(kind),
                                "license" to (args.string("license") ?: "unknown").toJson(),
                                "projectId" to args.string("projectId").toJson(),
                                "source" to jStr("upload"),
                            ),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        asset.toJson(),
                        listOf(effect(EffectKind.CREATE, "asset", asset.id, "Register $kind asset $path", compensation = "assets.delete")),
                    )
                },
            "assets.import_url" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val parsed = UrlGuard().check(args.string("url")!!).getOrThrow()
                    val asset =
                        state.insert(
                            Collection.ASSETS,
                            ctx.accountId,
                            jObj(
                                "path" to jStr("imports/${parsed.host}${parsed.path}"),
                                "kind" to jStr(args.string("kind")!!),
                                "license" to jStr(args.string("license")!!),
                                "projectId" to args.string("projectId").toJson(),
                                "source" to jStr("url"),
                                "sourceUrl" to jStr(args.string("url")!!),
                            ),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        asset.toJson(),
                        listOf(
                            effect(EffectKind.CREATE, "asset", asset.id, "Import ${args.string("kind")} from ${parsed.origin()}"),
                            effect(EffectKind.CHARGE, "asset", asset.id, "Download and store remote asset"),
                        ),
                    )
                },
            "assets.update" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val asset = state.require(Collection.ASSETS, ctx.accountId, args.string("assetId")!!)
                    val patch = JsonObject(args.fields.filterKeys { it in setOf("license", "attribution", "tags") })
                    if (patch.fields.isEmpty()) throw McpFailure.invalidParams("nothing to update")
                    val updated = state.update(Collection.ASSETS, ctx.accountId, asset.id, patch, ctx.nowMs)
                    HandlerResult(
                        updated.toJson(),
                        listOf(effect(EffectKind.UPDATE, "asset", asset.id, "Update asset metadata")),
                    )
                },
            "assets.delete" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val asset = state.require(Collection.ASSETS, ctx.accountId, args.string("assetId")!!)
                    val referencing =
                        state.list(Collection.VIDEOS, ctx.accountId) {
                            it.string("coverAssetId") == asset.id
                        }
                    if (referencing.isNotEmpty()) {
                        throw McpFailure.conflict(
                            "asset is referenced as cover by ${referencing.size} videos",
                            jObj("videoIds" to referencing.map { it.id }.toJsonArray()),
                        )
                    }
                    state.delete(Collection.ASSETS, ctx.accountId, asset.id)
                    HandlerResult(
                        jObj("deleted" to jStr(asset.id)),
                        listOf(effect(EffectKind.DELETE, "asset", asset.id, "Delete asset ${asset.string("path")}", reversible = false)),
                    )
                },
            "presets.list" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val family = args.string("family")
                    val presets =
                        state
                            .list(Collection.PRESETS, ctx.accountId) {
                                family == null || it.string("family") == family
                            }.map { it.toJson() }
                    HandlerResult(pageJson(presets, args.string("cursor"), args.int("limit") ?: 100))
                },
            "presets.get" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val preset = state.require(Collection.PRESETS, ctx.accountId, args.string("presetId")!!)
                    HandlerResult(preset.toJson())
                },
            "presets.create" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val slug = args.string("slug")!!
                    if (state.list(Collection.PRESETS, ctx.accountId) { it.string("slug") == slug }.isNotEmpty()) {
                        throw McpFailure.conflict("preset slug '$slug' is already used")
                    }
                    val preset =
                        state.insert(
                            Collection.PRESETS,
                            ctx.accountId,
                            jObj(
                                "name" to jStr(args.string("name")!!),
                                "slug" to jStr(slug),
                                "family" to jStr(args.string("family")!!),
                                "background" to (args.string("background") ?: "#0A1128").toJson(),
                                "accent" to (args.string("accent") ?: "#FFC300").toJson(),
                            ),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        preset.toJson(),
                        listOf(
                            effect(
                                EffectKind.CREATE,
                                "preset",
                                preset.id,
                                "Create ${args.string("family")} preset '${args.string("name")}'",
                            ),
                        ),
                    )
                },
            "presets.update" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val preset = state.require(Collection.PRESETS, ctx.accountId, args.string("presetId")!!)
                    val patch = JsonObject(args.fields.filterKeys { it in setOf("name", "background", "accent") })
                    if (patch.fields.isEmpty()) throw McpFailure.invalidParams("nothing to update")
                    val updated = state.update(Collection.PRESETS, ctx.accountId, preset.id, patch, ctx.nowMs)
                    HandlerResult(
                        updated.toJson(),
                        listOf(effect(EffectKind.UPDATE, "preset", preset.id, "Update preset '${preset.string("name")}'")),
                    )
                },
            "templates.list" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val templates = state.list(Collection.TEMPLATES, ctx.accountId).map { it.toJson() }
                    HandlerResult(pageJson(templates, args.string("cursor"), args.int("limit") ?: 50))
                },
            "templates.apply" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val project = state.require(Collection.PROJECTS, ctx.accountId, args.string("projectId")!!)
                    val template = state.require(Collection.TEMPLATES, ctx.accountId, args.string("templateId")!!)
                    val video =
                        state.insert(
                            Collection.VIDEOS,
                            ctx.accountId,
                            jObj(
                                "projectId" to jStr(project.id),
                                "title" to jStr(args.string("title")!!),
                                "status" to jStr("draft"),
                                "durationMs" to jNum(template.long("durationMs") ?: 45_000L),
                                "width" to jNum(1080),
                                "height" to jNum(1920),
                                "fps" to jNum(30),
                                "language" to jStr("es-AR"),
                                "templateId" to jStr(template.id),
                                "presetId" to template.string("presetId").toJson(),
                            ),
                            ctx.nowMs,
                        )
                    val sceneNames =
                        template.fields.stringList("sceneNames")
                            ?: listOf("Hook", "Problema", "Evidencia", "Micro-acción")
                    val duration = video.long("durationMs") ?: 45_000L
                    val slice = duration / sceneNames.size
                    sceneNames.forEachIndexed { index, name ->
                        state.insert(
                            Collection.SCENES,
                            ctx.accountId,
                            jObj(
                                "videoId" to jStr(video.id),
                                "name" to jStr(name),
                                "kind" to jStr("card"),
                                "order" to jNum(index),
                                "startMs" to jNum(index * slice),
                                "endMs" to jNum(if (index == sceneNames.lastIndex) duration else (index + 1) * slice),
                            ),
                            ctx.nowMs,
                        )
                    }
                    HandlerResult(
                        video.toJson().with("scenesCreated", jNum(sceneNames.size)),
                        listOf(effect(EffectKind.CREATE, "video", video.id, "Create video from template '${template.string("name")}'")),
                    )
                },
            "templates.create_from_video" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    val scenes = scenesOf(state, ctx, video.id)
                    val template =
                        state.insert(
                            Collection.TEMPLATES,
                            ctx.accountId,
                            jObj(
                                "name" to jStr(args.string("name")!!),
                                "durationMs" to jNum(video.long("durationMs") ?: 45_000L),
                                "presetId" to video.string("presetId").toJson(),
                                "sceneNames" to scenes.map { it.string("name") ?: "Scene" }.toJsonArray(),
                                "sourceVideoId" to jStr(video.id),
                            ),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        template.toJson(),
                        listOf(effect(EffectKind.CREATE, "template", template.id, "Save template '${args.string("name")}'")),
                    )
                },
            "renders.enqueue" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    val scenes = scenesOf(state, ctx, video.id)
                    if (scenes.isEmpty()) {
                        throw McpFailure(
                            ErrorKind.PRECONDITION_FAILED,
                            "no_scenes",
                            "video has no scenes to render",
                            hint = "Add scenes first, then validate with videos.validate.",
                        )
                    }
                    val render =
                        state.insert(
                            Collection.RENDERS,
                            ctx.accountId,
                            jObj(
                                "projectId" to jStr(video.string("projectId")!!),
                                "videoId" to jStr(video.id),
                                "status" to jStr("queued"),
                                "progress" to jNum(0),
                                "width" to jNum(args.int("width") ?: 1080),
                                "height" to jNum(args.int("height") ?: 1920),
                                "fps" to jNum(args.int("fps") ?: 30),
                                "durationMs" to jNum(args.long("durationMs") ?: video.long("durationMs") ?: 45_000L),
                                "quality" to jStr(args.string("quality") ?: "standard"),
                                "deterministicSeed" to jStr(Sha256.shortFingerprint(video.toJson())),
                            ),
                            ctx.nowMs,
                        )
                    state.update(
                        Collection.VIDEOS,
                        ctx.accountId,
                        video.id,
                        jObj("status" to jStr("rendering")),
                        ctx.nowMs,
                    )
                    HandlerResult(
                        render.toJson(),
                        listOf(
                            effect(
                                EffectKind.ENQUEUE,
                                "render",
                                render.id,
                                "Enqueue render of '${video.string("title")}'",
                                compensation = "renders.cancel",
                            ),
                            effect(EffectKind.CHARGE, "render", render.id, "Render compute charge"),
                        ),
                        preconditions = listOf(PreconditionResult("has_scenes", true, "${scenes.size} scenes")),
                    )
                },
            "renders.get" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    advanceRenders(state, ctx)
                    val render = state.require(Collection.RENDERS, ctx.accountId, args.string("renderId")!!)
                    HandlerResult(render.toJson())
                },
            "renders.list" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    advanceRenders(state, ctx)
                    val projectId = args.string("projectId")
                    val videoId = args.string("videoId")
                    val status = args.string("status")
                    val renders =
                        state
                            .list(Collection.RENDERS, ctx.accountId) {
                                (projectId == null || it.string("projectId") == projectId) &&
                                    (videoId == null || it.string("videoId") == videoId) &&
                                    (status == null || it.string("status") == status)
                            }.sortedByDescending { it.createdAtMs }
                            .take(args.int("limit") ?: 50)
                            .map { it.toJson() }
                    HandlerResult(jObj("items" to JsonArray(renders), "total" to jNum(renders.size)))
                },
            "renders.cancel" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val render = state.require(Collection.RENDERS, ctx.accountId, args.string("renderId")!!)
                    if (render.string("status") !in setOf("queued", "running")) {
                        throw McpFailure.conflict("render ${render.id} is ${render.string("status")} and cannot be cancelled")
                    }
                    val updated =
                        state.update(
                            Collection.RENDERS,
                            ctx.accountId,
                            render.id,
                            jObj("status" to jStr("cancelled")),
                            ctx.nowMs,
                        )
                    render.string("videoId")?.let { videoId ->
                        state.get(Collection.VIDEOS, ctx.accountId, videoId)?.let { video ->
                            if (video.string("status") == "rendering") {
                                state.update(
                                    Collection.VIDEOS,
                                    ctx.accountId,
                                    video.id,
                                    jObj("status" to jStr("draft")),
                                    ctx.nowMs,
                                )
                            }
                        }
                    }
                    HandlerResult(
                        updated.toJson(),
                        listOf(effect(EffectKind.UPDATE, "render", render.id, "Cancel render ${render.id}")),
                    )
                },
            "renders.retry" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val render = state.require(Collection.RENDERS, ctx.accountId, args.string("renderId")!!)
                    if (render.string("status") != "failed") {
                        throw McpFailure(
                            ErrorKind.PRECONDITION_FAILED,
                            "render_not_failed",
                            "only failed renders can be retried (this one is ${render.string("status")})",
                        )
                    }
                    val retry =
                        state.insert(
                            Collection.RENDERS,
                            ctx.accountId,
                            render.fields
                                .with("status", jStr("queued"))
                                .with("progress", jNum(0))
                                .with("retryOf", jStr(render.id)),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        retry.toJson(),
                        listOf(effect(EffectKind.ENQUEUE, "render", retry.id, "Retry render ${render.id}")),
                    )
                },
            "renders.batch_enqueue" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val projectId = args.string("projectId")!!
                    state.require(Collection.PROJECTS, ctx.accountId, projectId)
                    val videoIds = args.stringList("videoIds")!!
                    // Validate everything before enqueueing anything: atomic batch.
                    val videos =
                        videoIds.map { videoId ->
                            val video = state.require(Collection.VIDEOS, ctx.accountId, videoId)
                            if (video.string("projectId") != projectId) throw McpFailure.notFound("video", videoId)
                            if (scenesOf(state, ctx, videoId).isEmpty()) {
                                throw McpFailure(
                                    ErrorKind.PRECONDITION_FAILED,
                                    "no_scenes",
                                    "video $videoId has no scenes; batch aborted, nothing enqueued",
                                )
                            }
                            video
                        }
                    val renders =
                        videos.map { video ->
                            state.insert(
                                Collection.RENDERS,
                                ctx.accountId,
                                jObj(
                                    "projectId" to jStr(projectId),
                                    "videoId" to jStr(video.id),
                                    "status" to jStr("queued"),
                                    "progress" to jNum(0),
                                    "width" to jNum(video.long("width") ?: 1080),
                                    "height" to jNum(video.long("height") ?: 1920),
                                    "fps" to jNum(video.long("fps") ?: 30),
                                    "durationMs" to jNum(video.long("durationMs") ?: 45_000L),
                                    "quality" to jStr(args.string("quality") ?: "standard"),
                                ),
                                ctx.nowMs,
                            )
                        }
                    HandlerResult(
                        jObj(
                            "renderIds" to renders.map { it.id }.toJsonArray(),
                            "count" to jNum(renders.size),
                        ),
                        renders.map {
                            effect(EffectKind.ENQUEUE, "render", it.id, "Enqueue render ${it.id}", compensation = "renders.cancel")
                        },
                    )
                },
            "channels.list" to
                OperationHandler {
                    ctx,
                    state,
                    _,
                    ->
                    val channels = state.list(Collection.CHANNELS, ctx.accountId).map { it.toJson() }
                    HandlerResult(jObj("items" to JsonArray(channels), "total" to jNum(channels.size)))
                },
            "publish.schedule" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    advanceRenders(state, ctx)
                    val video = videoInProject(state, ctx, args)
                    val channel = state.require(Collection.CHANNELS, ctx.accountId, args.string("channelId")!!)
                    if (channel.string("status") != "connected") {
                        throw McpFailure(
                            ErrorKind.PRECONDITION_FAILED,
                            "channel_not_connected",
                            "channel ${channel.id} is ${channel.string("status")}",
                        )
                    }
                    if (!hasSucceededRender(state, ctx, video.id)) {
                        throw McpFailure(
                            ErrorKind.PRECONDITION_FAILED,
                            "no_succeeded_render",
                            "video has no succeeded render to publish",
                            hint = "Enqueue a render and wait for it to succeed first.",
                        )
                    }
                    val publishAt = args.long("publishAtMs")!!
                    if (publishAt <= ctx.nowMs) {
                        throw McpFailure.validation(
                            listOf(SchemaViolation("/publishAtMs", "publishAtMs must be in the future", "range")),
                        )
                    }
                    args.string("coverAssetId")?.let { state.require(Collection.ASSETS, ctx.accountId, it) }
                    val publication =
                        state.insert(
                            Collection.PUBLICATIONS,
                            ctx.accountId,
                            jObj(
                                "projectId" to jStr(video.string("projectId")!!),
                                "videoId" to jStr(video.id),
                                "channelId" to jStr(channel.id),
                                "platform" to (channel.string("platform") ?: "").toJson(),
                                "status" to jStr("scheduled"),
                                "publishAtMs" to jNum(publishAt),
                                "caption" to (args.string("caption") ?: "").toJson(),
                                "coverAssetId" to args.string("coverAssetId").toJson(),
                            ),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        publication.toJson(),
                        listOf(
                            effect(
                                EffectKind.PUBLISH,
                                "publication",
                                publication.id,
                                "Schedule '${video.string("title")}' on ${channel.string("platform")} at $publishAt",
                                compensation = "publish.cancel",
                            ),
                        ),
                        preconditions =
                            listOf(
                                PreconditionResult("has_succeeded_render", true, "render available"),
                                PreconditionResult("channel_connected", true, channel.string("handle") ?: channel.id),
                            ),
                    )
                },
            "publish.now" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    advanceRenders(state, ctx)
                    val video = videoInProject(state, ctx, args)
                    val channel = state.require(Collection.CHANNELS, ctx.accountId, args.string("channelId")!!)
                    if (!hasSucceededRender(state, ctx, video.id)) {
                        throw McpFailure(
                            ErrorKind.PRECONDITION_FAILED,
                            "no_succeeded_render",
                            "video has no succeeded render to publish",
                        )
                    }
                    val publication =
                        state.insert(
                            Collection.PUBLICATIONS,
                            ctx.accountId,
                            jObj(
                                "projectId" to jStr(video.string("projectId")!!),
                                "videoId" to jStr(video.id),
                                "channelId" to jStr(channel.id),
                                "platform" to (channel.string("platform") ?: "").toJson(),
                                "status" to jStr("published"),
                                "publishAtMs" to jNum(ctx.nowMs),
                                "caption" to (args.string("caption") ?: "").toJson(),
                            ),
                            ctx.nowMs,
                        )
                    state.update(
                        Collection.VIDEOS,
                        ctx.accountId,
                        video.id,
                        jObj("status" to jStr("published")),
                        ctx.nowMs,
                    )
                    HandlerResult(
                        publication.toJson(),
                        listOf(
                            effect(
                                EffectKind.PUBLISH,
                                "publication",
                                publication.id,
                                "Publish '${video.string("title")}' now on ${channel.string("platform")}",
                                reversible = false,
                            ),
                        ),
                    )
                },
            "publish.list" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val projectId = args.string("projectId")
                    val status = args.string("status")
                    val publications =
                        state
                            .list(Collection.PUBLICATIONS, ctx.accountId) {
                                (projectId == null || it.string("projectId") == projectId) &&
                                    (status == null || it.string("status") == status)
                            }.sortedBy { it.long("publishAtMs") ?: 0 }
                            .take(args.int("limit") ?: 50)
                            .map { it.toJson() }
                    HandlerResult(jObj("items" to JsonArray(publications), "total" to jNum(publications.size)))
                },
            "publish.cancel" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val publication = state.require(Collection.PUBLICATIONS, ctx.accountId, args.string("publicationId")!!)
                    if (publication.string("status") != "scheduled") {
                        throw McpFailure.conflict(
                            "publication is ${publication.string("status")} and cannot be cancelled",
                        )
                    }
                    val updated =
                        state.update(
                            Collection.PUBLICATIONS,
                            ctx.accountId,
                            publication.id,
                            jObj("status" to jStr("cancelled")),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        updated.toJson(),
                        listOf(effect(EffectKind.UPDATE, "publication", publication.id, "Cancel scheduled publication")),
                    )
                },
            "publish.update_caption" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val publication = state.require(Collection.PUBLICATIONS, ctx.accountId, args.string("publicationId")!!)
                    if (publication.string("status") !in setOf("scheduled", "published")) {
                        throw McpFailure.conflict("caption cannot be edited while ${publication.string("status")}")
                    }
                    val caption = args.string("caption")!!
                    val platform = publication.string("platform")
                    val limit =
                        when (platform) {
                            "threads" -> 500
                            "instagram" -> 2200
                            else -> 2200
                        }
                    if (caption.length > limit) {
                        throw McpFailure.validation(
                            listOf(SchemaViolation("/caption", "caption exceeds $limit characters for $platform", "maxLength")),
                        )
                    }
                    val updated =
                        state.update(
                            Collection.PUBLICATIONS,
                            ctx.accountId,
                            publication.id,
                            jObj("caption" to jStr(caption)),
                            ctx.nowMs,
                        )
                    HandlerResult(
                        updated.toJson(),
                        listOf(effect(EffectKind.UPDATE, "publication", publication.id, "Update caption")),
                    )
                },
            "analytics.summary" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val projectId = args.string("projectId")!!
                    state.require(Collection.PROJECTS, ctx.accountId, projectId)
                    val windowDays = args.int("windowDays") ?: 7
                    val since = ctx.nowMs - windowDays * 24L * 60 * 60 * 1_000
                    val publications =
                        state.list(Collection.PUBLICATIONS, ctx.accountId) {
                            it.string("projectId") == projectId &&
                                it.string("status") == "published" &&
                                (it.long("publishAtMs") ?: 0) >= since
                        }
                    val views = publications.sumOf { it.long("views") ?: 0 }
                    val interactions = publications.sumOf { it.long("interactions") ?: 0 }
                    HandlerResult(
                        jObj(
                            "projectId" to jStr(projectId),
                            "windowDays" to jNum(windowDays),
                            "publishedCount" to jNum(publications.size),
                            "views" to jNum(views),
                            "interactions" to jNum(interactions),
                            "interactionRate" to jNum(if (views == 0L) 0.0 else interactions.toDouble() / views),
                            "note" to
                                jStr(
                                    if (views == 0L) {
                                        "No views recorded in this window yet."
                                    } else {
                                        "Metrics as reported by connected channels."
                                    },
                                ),
                        ),
                    )
                },
            "analytics.video" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    val publications =
                        state.list(Collection.PUBLICATIONS, ctx.accountId) {
                            it.string("videoId") == video.id
                        }
                    HandlerResult(
                        jObj(
                            "videoId" to jStr(video.id),
                            "status" to (video.string("status") ?: "").toJson(),
                            "publications" to JsonArray(publications.map { it.toJson() }),
                            "views" to jNum(publications.sumOf { it.long("views") ?: 0 }),
                            "interactions" to jNum(publications.sumOf { it.long("interactions") ?: 0 }),
                        ),
                    )
                },
            "recipes.list" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val recipes =
                        state.list(Collection.RECIPES, ctx.accountId).map { record ->
                            record.toJson().without("definition")
                        }
                    HandlerResult(pageJson(recipes, args.string("cursor"), args.int("limit") ?: 50))
                },
            "recipes.get" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val recipe = state.require(Collection.RECIPES, ctx.accountId, args.string("recipeId")!!)
                    HandlerResult(recipe.toJson())
                },
            "recipes.save" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val definition = args.obj("definition") ?: JsonObject.EMPTY
                    val parsed = RecipeCodec.decode(definition, args.string("name")!!)
                    val recipe = parsed.getOrThrow()
                    val validation = RecipeValidator.validate(recipe, OperationCatalog.registry)
                    if (validation.isNotEmpty()) {
                        throw McpFailure.validation(
                            validation.map { SchemaViolation("/definition", it, "recipe") },
                        )
                    }
                    val existingId = args.string("recipeId")
                    val record =
                        if (existingId != null) {
                            state.update(
                                Collection.RECIPES,
                                ctx.accountId,
                                existingId,
                                jObj(
                                    "name" to jStr(recipe.name),
                                    "definition" to RecipeCodec.encode(recipe),
                                    "stepCount" to jNum(recipe.steps.size),
                                ),
                                ctx.nowMs,
                            )
                        } else {
                            state.insert(
                                Collection.RECIPES,
                                ctx.accountId,
                                jObj(
                                    "name" to jStr(recipe.name),
                                    "definition" to RecipeCodec.encode(recipe),
                                    "stepCount" to jNum(recipe.steps.size),
                                ),
                                ctx.nowMs,
                            )
                        }
                    HandlerResult(
                        record.toJson().without("definition"),
                        listOf(effect(EffectKind.CREATE, "recipe", record.id, "Save recipe '${recipe.name}' (${recipe.steps.size} steps)")),
                    )
                },
            "recipes.run" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val record = state.require(Collection.RECIPES, ctx.accountId, args.string("recipeId")!!)
                    val definition = record.fields.obj("definition") ?: JsonObject.EMPTY
                    val recipe = RecipeCodec.decode(definition, record.string("name") ?: "recipe").getOrThrow()
                    val variables = args.obj("variables") ?: JsonObject.EMPTY
                    // The executor intercepts recipes.run for real execution; this
                    // handler is the dry-run/planning view of the same call.
                    val plan = RecipePlanner.plan(recipe, variables, OperationCatalog.registry)
                    HandlerResult(
                        jObj(
                            "recipeId" to jStr(record.id),
                            "status" to jStr(if (ctx.dryRun) "planned" else "queued"),
                            "stepCount" to jNum(recipe.steps.size),
                            "estimatedCostUnits" to jNum(plan.estimatedCostUnits),
                            "steps" to JsonArray(plan.steps.map { it.toJson() }),
                        ),
                        plan.steps.map {
                            effect(EffectKind.ENQUEUE, "recipe_step", it.stepId, "Step ${it.stepId}: ${it.toolName}")
                        },
                    )
                },
            "approvals.list" to
                OperationHandler {
                    ctx,
                    _,
                    args,
                    ->
                    val status = args.string("status")?.let { ApprovalStatus.fromLabel(it) }
                    val approvals = ctx.approvals.list(ctx.accountId, status, ctx.nowMs, args.int("limit") ?: 50)
                    HandlerResult(
                        jObj(
                            "items" to JsonArray(approvals.map { it.toJson(ctx.nowMs) }),
                            "total" to jNum(approvals.size),
                            "pendingCount" to jNum(ctx.approvals.pendingCount(ctx.accountId, ctx.nowMs)),
                        ),
                    )
                },
            "approvals.get" to
                OperationHandler {
                    ctx,
                    _,
                    args,
                    ->
                    val approval =
                        ctx.approvals.get(ctx.accountId, args.string("approvalId")!!)
                            ?: throw McpFailure.notFound("approval", args.string("approvalId")!!)
                    HandlerResult(approval.toJson(ctx.nowMs))
                },
            "approvals.decide" to
                OperationHandler {
                    ctx,
                    _,
                    args,
                    ->
                    val decided =
                        ctx.approvals
                            .decide(
                                ctx.accountId,
                                args.string("approvalId")!!,
                                ctx.principalId,
                                approved = args.string("decision") == "approved",
                                note = args.string("note") ?: "",
                                nowMs = ctx.nowMs,
                            ).getOrThrow()
                    HandlerResult(
                        decided.toJson(ctx.nowMs),
                        listOf(
                            effect(
                                EffectKind.UPDATE,
                                "approval",
                                decided.id,
                                "${args.string("decision")} approval for ${decided.toolName}",
                            ),
                        ),
                    )
                },
            "audit.list" to
                OperationHandler {
                    ctx,
                    _,
                    args,
                    ->
                    val outcome = args.string("outcome")?.let { AuditOutcome.fromLabel(it) }
                    val entries =
                        ctx.audit.query(
                            ctx.accountId,
                            toolName = args.string("toolName"),
                            outcome = outcome,
                            limit = args.int("limit") ?: 100,
                        )
                    HandlerResult(
                        jObj(
                            "items" to JsonArray(entries.map { it.toJson() }),
                            "total" to jNum(entries.size),
                        ),
                    )
                },
            "audit.verify" to
                OperationHandler {
                    ctx,
                    _,
                    _,
                    ->
                    // The chain is global; verifying a filtered view would break links.
                    val verification = ctx.audit.verify()
                    HandlerResult(verification.toJson())
                },
            "comments.list" to
                OperationHandler {
                    ctx,
                    state,
                    args,
                    ->
                    val video = videoInProject(state, ctx, args)
                    val comments =
                        state
                            .list(Collection.COMMENTS, ctx.accountId) {
                                it.string("videoId") == video.id
                            }.take(args.int("limit") ?: 50)
                    val rendered =
                        comments.joinToString("\n") { comment ->
                            "- ${comment.string("author") ?: "anon"}: ${comment.string("text") ?: ""}"
                        }
                    HandlerResult(
                        jObj(
                            "videoId" to jStr(video.id),
                            "count" to jNum(comments.size),
                            "comments" to
                                jStr(
                                    UntrustedContent.fence("comments:${video.id}", rendered.ifEmpty { "(no comments)" }),
                                ),
                            "injectionSignals" to UntrustedContent.injectionSignals(rendered).toJsonArray(),
                        ),
                    )
                },
        )

    /** Catalog/handler parity check used by conformance tests. */
    fun parityProblems(registry: OperationRegistry = OperationCatalog.registry): List<String> {
        val problems = ArrayList<String>()
        val catalogNames = registry.all().map { it.name }.toSet()
        for (name in catalogNames - handlers.keys) problems.add("catalog operation $name has no handler")
        for (name in handlers.keys - catalogNames) problems.add("handler $name is not in the catalog")
        return problems
    }
}

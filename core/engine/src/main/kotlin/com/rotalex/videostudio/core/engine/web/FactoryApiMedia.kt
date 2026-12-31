package com.rotalex.videostudio.core.engine.web

/** Videos, versions, renders, assets, templates, presets, system routes (#90). */

internal fun FactoryApi.registerVideos(r: Router) {
    r.get("videos.list", "/accounts/:accountId<id>/projects/:projectId<id>/videos") { ctx ->
        val project = project(ctx, Permission.VIDEO_READ)
        val spec =
            ListQuery.parse(
                ctx.request.query,
                setOf("createdAt", "updatedAt", "title", "durationMs"),
                "updatedAt",
                setOf("status"),
            )
        val sorted =
            ListQuery.apply(
                repo.videosOf(project.id),
                spec,
                key = { v, s ->
                    when (s) {
                        "title" -> v.title.lowercase()
                        "durationMs" -> v.durationMs
                        "createdAt" -> v.createdAtMs
                        else -> v.updatedAtMs
                    }
                },
                searchable = { it.title + " " + it.caption + " " + it.hashtags.joinToString(" ") },
                filterValue = { v, f -> if (f == "status") v.status.name.lowercase() else null },
            )
        val page =
            ListQuery.page(
                sorted,
                ctx.request.query,
                spec,
                secret,
                sortValue = { it.updatedAtMs.toString().padStart(16, '0') },
                id = { it.id },
            )
        json(HttpStatus.OK, page.toJson { it.toJson() })
    }
    r.post("videos.create", "/accounts/:accountId<id>/projects/:projectId<id>/videos") { ctx ->
        val project = project(ctx, Permission.VIDEO_WRITE)
        val body = ctx.jsonBody()
        val v = Validator()
        val title = v.required("title", body.string("title"))
        v.length("title", title, 1, 200)
        val width = body.int("width") ?: 1080
        val height = body.int("height") ?: 1920
        val fps = body.int("fps") ?: 30
        v.range("width", width.toLong(), 16, 7680)
        v.range("height", height.toLong(), 16, 7680)
        v.check(
            "fps",
            fps in setOf(12, 15, 24, 25, 30, 48, 50, 60),
            "one-of",
            "fps must be one of 12,15,24,25,30,48,50,60",
        )
        val templateId = body.string("templateId")
        var document = body.obj("document") ?: JsonObject(linkedMapOf())
        if (templateId != null) {
            val template = repo.templateById(templateId)
            if (template == null ||
                (
                    template.accountId != null &&
                        template.accountId != project.accountId
                )
            ) {
                throw Problems.notFound("template", templateId)
            }
            if (body.obj("document") == null) document = JsonPatch.deepCopy(template.document) as JsonObject
        }
        v.noUnknownFields(
            body,
            setOf(
                "title",
                "width",
                "height",
                "fps",
                "templateId",
                "presetId",
                "document",
                "caption",
                "hashtags",
            ),
        )
        v.throwIfAny()
        val video =
            repo.saveVideo(
                VideoDto(
                    rng.token("vid_", 12),
                    project.accountId,
                    project.id,
                    title!!,
                    VideoStatus.DRAFT,
                    width,
                    height,
                    fps,
                    durationMs = document.long("durationMs") ?: 0,
                    presetId = body.string("presetId"),
                    templateId = templateId,
                    createdAtMs = ctx.nowMs,
                    updatedAtMs = ctx.nowMs,
                    document = document,
                    caption = body.string("caption") ?: "",
                    hashtags = parseHashtags(body),
                ),
            )
        repo.addVersion(
            VideoVersionDto(
                rng.token("ver_", 12),
                video.id,
                1,
                ctx.nowMs,
                ctx.principal!!.userId,
                "created",
                JsonPatch.fingerprint(document),
            ),
        )
        audit(ctx, project.accountId, "video.created", "video", video.id, title)
        publish(project.accountId, "video.created", video.toJson(), ctx.nowMs)
        json(
            HttpStatus.CREATED,
            video.toJson(includeDocument = true),
            video.etag,
            "/api/v1/accounts/${project.accountId}/videos/${video.id}",
        )
    }
    r.get("videos.get", "/accounts/:accountId<id>/videos/:videoId<id>") { ctx ->
        val video = video(ctx, Permission.VIDEO_READ)
        if (ctx.etagMatches(video.etag)) {
            HttpResponse.notModified(video.etag)
        } else {
            json(HttpStatus.OK, video.toJson(includeDocument = true), video.etag)
        }
    }
    r.patch("videos.update", "/accounts/:accountId<id>/videos/:videoId<id>") { ctx ->
        val video = video(ctx, Permission.VIDEO_WRITE)
        ctx.requireIfMatch(video.etag)
        val body = ctx.jsonBody()
        val v = Validator()
        v.noUnknownFields(
            body,
            setOf(
                "title",
                "caption",
                "hashtags",
                "status",
                "presetId",
                "thumbnailAssetId",
                "width",
                "height",
                "fps",
            ),
        )
        v.throwIfAny()
        var updated = video.copy(updatedAtMs = ctx.nowMs, version = video.version + 1)
        body.string("title")?.let {
            val vv = Validator()
            vv.length("title", it, 1, 200)
            vv.throwIfAny()
            updated = updated.copy(title = it.trim())
        }
        body.string("caption")?.let { updated = updated.copy(caption = it.take(2200)) }
        if (body.fields.containsKey("hashtags")) updated = updated.copy(hashtags = parseHashtags(body))
        body.string("status")?.let { s ->
            val status =
                VideoStatus.entries.firstOrNull { it.name.equals(s, true) }
                    ?: throw Problems.validation("status", "one-of", "unknown status")
            if (status in setOf(VideoStatus.RENDERING, VideoStatus.RENDERED)) {
                throw Problems.validation(
                    "status",
                    "managed",
                    "render statuses are managed by render jobs",
                )
            }
            updated = updated.copy(status = status)
        }
        body.int("width")?.let { updated = updated.copy(width = it) }
        body.int("height")?.let { updated = updated.copy(height = it) }
        body.int("fps")?.let { updated = updated.copy(fps = it) }
        if (body.fields.containsKey("presetId")) updated = updated.copy(presetId = body.string("presetId"))
        if (body.fields.containsKey("thumbnailAssetId")) {
            updated = updated.copy(thumbnailAssetId = body.string("thumbnailAssetId"))
        }
        repo.saveVideo(updated)
        publish(video.accountId, "video.updated", updated.toJson(), ctx.nowMs)
        json(HttpStatus.OK, updated.toJson(), updated.etag)
    }
    r.put("videos.document", "/accounts/:accountId<id>/videos/:videoId<id>/document") { ctx ->
        val video = video(ctx, Permission.VIDEO_WRITE)
        ctx.requireIfMatch(video.etag)
        val body = ctx.jsonBody()
        val document = body.obj("document") ?: body
        validateDocument(document)
        val updated =
            repo.saveVideo(
                video.copy(
                    document = document,
                    durationMs = document.long("durationMs") ?: video.durationMs,
                    updatedAtMs = ctx.nowMs,
                    version = video.version + 1,
                    status = if (video.status == VideoStatus.RENDERED) VideoStatus.READY else video.status,
                ),
            )
        val number = (repo.versionsOf(video.id).maxOfOrNull { it.number } ?: 0) + 1
        repo.addVersion(
            VideoVersionDto(
                rng.token("ver_", 12),
                video.id,
                number,
                ctx.nowMs,
                ctx.principal!!.userId,
                body.string("note") ?: "",
                JsonPatch.fingerprint(document),
            ),
        )
        publish(
            video.accountId,
            "video.document",
            jsonObj {
                "id" to video.id
                "version" to updated.version
            },
            ctx.nowMs,
        )
        json(HttpStatus.OK, updated.toJson(includeDocument = true), updated.etag)
    }
    r.patch("videos.document.patch", "/accounts/:accountId<id>/videos/:videoId<id>/document") { ctx ->
        val video = video(ctx, Permission.VIDEO_WRITE)
        ctx.requireIfMatch(video.etag)
        val patch = ctx.jsonBody()
        val merged = JsonPatch.mergePatch(video.document, patch) as JsonObject
        validateDocument(merged)
        val updated =
            repo.saveVideo(
                video.copy(
                    document = merged,
                    durationMs = merged.long("durationMs") ?: video.durationMs,
                    updatedAtMs = ctx.nowMs,
                    version = video.version + 1,
                ),
            )
        json(HttpStatus.OK, updated.toJson(includeDocument = true), updated.etag)
    }
    r.get("videos.versions", "/accounts/:accountId<id>/videos/:videoId<id>/versions") { ctx ->
        val video = video(ctx, Permission.VIDEO_READ)
        json(
            HttpStatus.OK,
            jsonObj {
                "items" to jsonArr(repo.versionsOf(video.id).map { it.toJson() })
            },
        )
    }
    r.post("videos.duplicate", "/accounts/:accountId<id>/videos/:videoId<id>/duplicate") { ctx ->
        val video = video(ctx, Permission.VIDEO_WRITE)
        val copy =
            repo.saveVideo(
                video.copy(
                    id = rng.token("vid_", 12),
                    title = ctx.jsonBody().string("title") ?: (video.title + " copy"),
                    status = VideoStatus.DRAFT,
                    createdAtMs = ctx.nowMs,
                    updatedAtMs = ctx.nowMs,
                    version = 1,
                    document = JsonPatch.deepCopy(video.document) as JsonObject,
                ),
            )
        audit(ctx, video.accountId, "video.duplicated", "video", copy.id, video.id)
        json(HttpStatus.CREATED, copy.toJson())
    }
    r.post("videos.move", "/accounts/:accountId<id>/videos/:videoId<id>/move") { ctx ->
        val video = video(ctx, Permission.VIDEO_WRITE)
        val targetId =
            ctx.jsonBody().string("projectId")
                ?: throw Problems.validation("projectId", "required", "projectId is required")
        val target = repo.projectById(targetId)
        if (target == null || target.accountId != video.accountId) {
            throw Problems.notFound("project", targetId)
        }
        val moved =
            repo.saveVideo(
                video.copy(
                    projectId = target.id,
                    updatedAtMs = ctx.nowMs,
                    version = video.version + 1,
                ),
            )
        json(HttpStatus.OK, moved.toJson(), moved.etag)
    }
    r.delete("videos.delete", "/accounts/:accountId<id>/videos/:videoId<id>") { ctx ->
        val video = video(ctx, Permission.VIDEO_DELETE)
        if (repo.jobsOf(video.accountId).any { it.videoId == video.id && !it.isTerminal }) {
            throw Problems.conflict("video has an active render job", "render-active")
        }
        repo.deleteVideo(video.id)
        audit(ctx, video.accountId, "video.deleted", "video", video.id)
        publish(video.accountId, "video.deleted", jsonObj { "id" to video.id }, ctx.nowMs)
        HttpResponse.noContent()
    }
    r.post("videos.bulk", "/accounts/:accountId<id>/videos/bulk") { ctx ->
        val account = account(ctx, Permission.VIDEO_WRITE)
        val body = ctx.jsonBody()
        val action =
            body.string("action")
                ?: throw Problems.validation("action", "required", "action is required")
        val ids = body.arr("ids")?.items?.mapNotNull { it.asString() } ?: emptyList()
        if (ids.isEmpty() || ids.size > 100) {
            throw Problems.validation("ids", "length", "ids must contain 1..100 entries")
        }
        if (action !in setOf("archive", "delete", "render")) {
            throw Problems.validation("action", "one-of", "action must be archive, delete or render")
        }
        if (action == "delete") ctx.principal!!.require(account.id, Permission.VIDEO_DELETE)
        val results =
            ids.map { id ->
                val video = repo.videoById(id)
                when {
                    video == null || video.accountId != account.id ->
                        jsonObj {
                            "id" to id
                            "ok" to false
                            "error" to "not-found"
                        }
                    action == "archive" -> {
                        repo.saveVideo(
                            video.copy(
                                status = VideoStatus.ARCHIVED,
                                updatedAtMs = ctx.nowMs,
                                version = video.version + 1,
                            ),
                        )
                        jsonObj {
                            "id" to id
                            "ok" to true
                        }
                    }
                    action == "delete" -> {
                        repo.deleteVideo(id)
                        jsonObj {
                            "id" to id
                            "ok" to true
                        }
                    }
                    else -> {
                        val job = enqueueRender(ctx, account, video, body)
                        jsonObj {
                            "id" to id
                            "ok" to true
                            "jobId" to job.id
                        }
                    }
                }
            }
        audit(ctx, account.id, "video.bulk.$action", "video", ids.joinToString(",").take(120))
        json(HttpStatus.OK, jsonObj { "results" to jsonArr(results) })
    }
}

internal fun FactoryApi.parseHashtags(body: JsonObject): List<String> {
    val raw = body.arr("hashtags")?.items?.mapNotNull { it.asString() } ?: return emptyList()
    val tags =
        raw
            .map { it.trim().trimStart('#').lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
    if (tags.size > 30) throw Problems.validation("hashtags", "length", "at most 30 hashtags")
    tags.forEach {
        if (!it.matches(Regex("[a-z0-9_]{1,50}"))) {
            throw Problems.validation("hashtags", "pattern", "invalid hashtag '$it'")
        }
    }
    return tags
}

internal fun validateDocument(document: JsonObject) {
    val v = Validator()
    document.long("durationMs")?.let { v.range("document.durationMs", it, 0, 3600_000) }
    val tracks = document.arr("tracks")
    if (tracks != null) {
        if (tracks.items.size > 64) {
            v.errors +=
                FieldError(
                    "document.tracks",
                    "length",
                    "at most 64 tracks",
                )
        }
        var clips = 0
        for (track in tracks.items) {
            val t = track.asObject() ?: continue
            clips += t.arr("clips")?.items?.size ?: 0
        }
        if (clips > 5000) {
            v.errors +=
                FieldError(
                    "document.tracks",
                    "length",
                    "at most 5000 clips per video",
                )
        }
    }
    if (document.render().length > 4 * 1024 * 1024) {
        v.errors += FieldError("document", "length", "document exceeds 4 MiB")
    }
    v.throwIfAny()
}

internal fun FactoryApi.enqueueRender(
    ctx: RequestContext,
    account: AccountDto,
    video: VideoDto,
    body: JsonObject,
): RenderJobDto {
    ctx.principal!!.require(account.id, Permission.RENDER_CREATE)
    val active = repo.jobsOf(account.id).count { !it.isTerminal }
    if (active >= account.plan.maxConcurrentRenders) {
        throw Problems.quotaExceeded(
            "concurrentRenders",
            account.plan.maxConcurrentRenders.toLong(),
            active.toLong(),
        )
    }
    val minutes = (video.durationMs + 59_999) / 60_000
    if (account.renderMinutesUsed + minutes > account.plan.renderMinutesPerMonth) {
        throw Problems.quotaExceeded(
            "renderMinutes",
            account.plan.renderMinutesPerMonth,
            account.renderMinutesUsed,
        )
    }
    val width = body.int("width") ?: video.width
    val height = body.int("height") ?: video.height
    val fps = body.int("fps") ?: video.fps
    val format = (body.string("format") ?: "mp4").lowercase()
    val v = Validator()
    v.range("width", width.toLong(), 16, 7680)
    v.range("height", height.toLong(), 16, 7680)
    v.check(
        "format",
        format in setOf("mp4", "webm", "mov", "gif"),
        "one-of",
        "format must be mp4, webm, mov or gif",
    )
    v.range("priority", (body.int("priority") ?: 0).toLong(), -10, 10)
    v.throwIfAny()
    val frames = if (video.durationMs > 0) video.durationMs * fps / 1000 else 0
    val job =
        repo.saveJob(
            RenderJobDto(
                rng.token("job_", 12),
                account.id,
                video.id,
                RenderStatus.QUEUED,
                body.int("priority") ?: 0,
                width,
                height,
                fps,
                format,
                framesTotal = frames,
                createdAtMs = ctx.nowMs,
                requestedBy = ctx.principal!!.userId,
            ),
        )
    repo.saveVideo(video.copy(status = VideoStatus.RENDERING, updatedAtMs = ctx.nowMs))
    audit(ctx, account.id, "render.created", "render", job.id, video.id)
    hub.publish(
        SseHub.jobsTopic(account.id),
        "render.progress",
        job.progress(ctx.nowMs).toJson(),
        ctx.nowMs,
    )
    hub.publish(
        SseHub.jobTopic(account.id, job.id),
        "render.progress",
        job.progress(ctx.nowMs).toJson(),
        ctx.nowMs,
    )
    return job
}

internal fun FactoryApi.registerRenders(r: Router) {
    r.post("renders.create", "/accounts/:accountId<id>/videos/:videoId<id>/renders") { ctx ->
        val video = video(ctx, Permission.RENDER_CREATE)
        val account = repo.accountById(video.accountId)!!
        val job = enqueueRender(ctx, account, video, ctx.jsonBody())
        json(
            HttpStatus.ACCEPTED,
            job.toJson(),
            location = "/api/v1/accounts/${account.id}/renders/${job.id}",
        ).withHeader("Retry-After", "2")
    }
    r.get("renders.list", "/accounts/:accountId<id>/renders") { ctx ->
        val account = account(ctx, Permission.VIDEO_READ)
        val spec =
            ListQuery.parse(
                ctx.request.query,
                setOf("createdAt", "priority"),
                "createdAt",
                setOf("status", "videoId"),
            )
        val sorted =
            ListQuery.apply(
                repo.jobsOf(account.id),
                spec,
                key = { j, s -> if (s == "priority") j.priority else j.createdAtMs },
                searchable = { it.id + " " + it.videoId },
                filterValue = { j, f ->
                    when (f) {
                        "status" -> j.status.name.lowercase()
                        "videoId" -> j.videoId
                        else -> null
                    }
                },
            )
        val page =
            ListQuery.page(
                sorted,
                ctx.request.query,
                spec,
                secret,
                sortValue = { it.createdAtMs.toString().padStart(16, '0') },
                id = { it.id },
            )
        json(HttpStatus.OK, page.toJson { it.toJson() })
    }
    r.get("renders.get", "/accounts/:accountId<id>/renders/:jobId<id>") { ctx ->
        val account = account(ctx, Permission.VIDEO_READ)
        val job = repo.jobById(ctx.param("jobId"))
        if (job == null || job.accountId != account.id) {
            throw Problems.notFound("render", ctx.param("jobId"))
        }
        json(HttpStatus.OK, job.toJson())
    }
    r.post("renders.cancel", "/accounts/:accountId<id>/renders/:jobId<id>/cancel") { ctx ->
        val account = account(ctx, Permission.RENDER_CANCEL)
        val job = repo.jobById(ctx.param("jobId"))
        if (job == null || job.accountId != account.id) {
            throw Problems.notFound("render", ctx.param("jobId"))
        }
        if (job.isTerminal) throw Problems.conflict("render already finished", "already-terminal")
        val cancelled =
            repo.saveJob(
                job.copy(
                    status = RenderStatus.CANCELLED,
                    finishedAtMs = ctx.nowMs,
                ),
            )
        repo.videoById(job.videoId)?.let {
            if (it.status == VideoStatus.RENDERING) {
                repo.saveVideo(it.copy(status = VideoStatus.READY, updatedAtMs = ctx.nowMs))
            }
        }
        audit(ctx, account.id, "render.cancelled", "render", job.id)
        hub.publish(
            SseHub.jobTopic(account.id, job.id),
            "render.progress",
            cancelled.progress(ctx.nowMs).toJson(),
            ctx.nowMs,
        )
        json(HttpStatus.OK, cancelled.toJson())
    }
    r.post("renders.retry", "/accounts/:accountId<id>/renders/:jobId<id>/retry") { ctx ->
        val account = account(ctx, Permission.RENDER_CREATE)
        val job = repo.jobById(ctx.param("jobId"))
        if (job == null || job.accountId != account.id) {
            throw Problems.notFound("render", ctx.param("jobId"))
        }
        if (job.status !in setOf(RenderStatus.FAILED, RenderStatus.CANCELLED)) {
            throw Problems.conflict("only failed or cancelled renders can retry", "not-retryable")
        }
        if (job.attempts >= 5) throw Problems.conflict("retry limit reached", "retry-limit")
        val video = repo.videoById(job.videoId) ?: throw Problems.notFound("video", job.videoId)
        val fresh =
            enqueueRender(
                ctx,
                account,
                video,
                jsonObj {
                    "width" to job.width
                    "height" to job.height
                    "fps" to job.fps
                    "format" to job.format
                    "priority" to job.priority
                },
            )
        json(
            HttpStatus.ACCEPTED,
            fresh
                .copy(attempts = job.attempts + 1)
                .also { repo.saveJob(it) }
                .toJson(),
        )
    }
    r.get(
        "renders.events",
        "/accounts/:accountId<id>/renders/events",
        description = "SSE stream of all render progress in the account",
    ) { ctx ->
        val account = account(ctx, Permission.VIDEO_READ)
        sseResponse(ctx, SseHub.jobsTopic(account.id), account.id)
    }
    r.get(
        "renders.jobEvents",
        "/accounts/:accountId<id>/renders/:jobId<id>/events",
        description = "SSE stream for one render job",
    ) { ctx ->
        val account = account(ctx, Permission.VIDEO_READ)
        val job = repo.jobById(ctx.param("jobId"))
        if (job == null || job.accountId != account.id) {
            throw Problems.notFound("render", ctx.param("jobId"))
        }
        sseResponse(
            ctx,
            SseHub.jobTopic(account.id, job.id),
            account.id,
            initial = SseEvent.json("render.progress", job.progress(ctx.nowMs).toJson()),
        )
    }
    r.get(
        "accounts.events",
        "/accounts/:accountId<id>/events",
        description = "SSE stream of account activity",
    ) { ctx ->
        val account = account(ctx, Permission.ACCOUNT_READ)
        sseResponse(ctx, SseHub.accountTopic(account.id), account.id)
    }
}

/** In the fake/standalone dispatch the SSE response is the already-queued frames;
 *  the Ktor adapter keeps the subscription open and streams [SseSubscription.drain]. */
internal fun FactoryApi.sseResponse(
    ctx: RequestContext,
    topic: String,
    accountId: String,
    initial: SseEvent? = null,
): HttpResponse {
    val lastEventId =
        ctx.request.header("Last-Event-ID")?.toLongOrNull()
            ?: ctx.request.query.long("lastEventId")
    val sub = hub.subscribe(topic, accountId, ctx.principal!!.userId, ctx.nowMs, lastEventId)
    ctx.attributes["sseSubscription"] = sub
    val frames =
        buildString {
            append(SseEvent.comment("connected topic=$topic"))
            append(
                SseEvent(
                    "stream.ready",
                    jsonObj {
                        "topic" to topic
                        "subscriptionId" to sub.id
                    }.render(),
                ).encode(),
            )
            initial?.let { append(it.encode()) }
            sub.drain().forEach { append(it.encode()) }
        }
    return HttpResponse(
        HttpStatus.OK,
        SseHub.responseHeaders(),
        frames.toByteArray(Charsets.UTF_8),
    )
}

internal fun FactoryApi.registerAssets(r: Router) {
    r.get("assets.list", "/accounts/:accountId<id>/assets") { ctx ->
        val account = account(ctx, Permission.ASSET_READ)
        val spec =
            ListQuery.parse(
                ctx.request.query,
                setOf("createdAt", "name", "sizeBytes"),
                "createdAt",
                setOf("kind", "folder"),
            )
        val sorted =
            ListQuery.apply(
                repo.assetsOf(account.id),
                spec,
                key = { a, s ->
                    when (s) {
                        "name" -> a.name.lowercase()
                        "sizeBytes" -> a.sizeBytes
                        else -> a.createdAtMs
                    }
                },
                searchable = { it.name + " " + it.tags.joinToString(" ") },
                filterValue = { a, f ->
                    when (f) {
                        "kind" -> a.kind.name.lowercase()
                        "folder" -> a.folder
                        else -> null
                    }
                },
            )
        val page =
            ListQuery.page(
                sorted,
                ctx.request.query,
                spec,
                secret,
                sortValue = { it.createdAtMs.toString().padStart(16, '0') },
                id = { it.id },
            )
        json(HttpStatus.OK, page.toJson { it.toJson() })
    }
    r.post("assets.uploads.create", "/accounts/:accountId<id>/assets/uploads") { ctx ->
        val account = account(ctx, Permission.ASSET_WRITE)
        val body = ctx.jsonBody()
        val v = Validator()
        val name = v.required("name", body.string("name"))
        v.length("name", name, 1, 255)
        val size = body.long("sizeBytes") ?: -1
        v.range("sizeBytes", size, 1, UploadManager.MAX_ASSET_BYTES)
        val mime = body.string("mimeType") ?: "application/octet-stream"
        val sha = body.string("sha256")
        if (sha != null && !sha.matches(Regex("[0-9a-f]{64}"))) {
            v.errors += FieldError("sha256", "pattern", "sha256 must be 64 lowercase hex chars")
        }
        v.throwIfAny()
        if (account.storageUsedBytes + size > account.plan.storageBytes) {
            throw Problems.quotaExceeded(
                "storageBytes",
                account.plan.storageBytes,
                account.storageUsedBytes,
            )
        }
        if (!UploadManager.mimeAllowed(mime)) {
            throw Problems.unsupportedMedia("image, video, audio, font or subtitle asset")
        }
        val session =
            uploads.begin(
                account.id,
                name!!,
                mime,
                size,
                sha,
                ctx.nowMs,
                rng,
                folder = body.string("folder") ?: "",
            )
        json(HttpStatus.CREATED, session.toJson())
    }
    r.put(
        "assets.uploads.chunk",
        "/accounts/:accountId<id>/assets/uploads/:uploadId<id>/chunks/:index<int>",
    ) { ctx ->
        val account = account(ctx, Permission.ASSET_WRITE)
        val session = uploads.get(ctx.param("uploadId"))
        if (session == null || session.accountId != account.id) {
            throw Problems.notFound("upload", ctx.param("uploadId"))
        }
        val index = ctx.param("index").toInt()
        val expectedHash = ctx.request.header("X-Chunk-Sha256")
        val updated = uploads.putChunk(session.id, index, ctx.request.body, expectedHash, ctx.nowMs)
        json(HttpStatus.OK, updated.toJson())
    }
    r.get("assets.uploads.get", "/accounts/:accountId<id>/assets/uploads/:uploadId<id>") { ctx ->
        val account = account(ctx, Permission.ASSET_WRITE)
        val session = uploads.get(ctx.param("uploadId"))
        if (session == null || session.accountId != account.id) {
            throw Problems.notFound("upload", ctx.param("uploadId"))
        }
        json(HttpStatus.OK, session.toJson())
    }
    r.post(
        "assets.uploads.complete",
        "/accounts/:accountId<id>/assets/uploads/:uploadId<id>/complete",
    ) { ctx ->
        val account = account(ctx, Permission.ASSET_WRITE)
        val session = uploads.get(ctx.param("uploadId"))
        if (session == null || session.accountId != account.id) {
            throw Problems.notFound("upload", ctx.param("uploadId"))
        }
        val bytes = uploads.assemble(session.id, ctx.nowMs)
        val sniffed = UploadManager.sniffMime(bytes)
        if (sniffed != null && !UploadManager.mimeCompatible(session.mimeType, sniffed)) {
            throw Problems.validation(
                "mimeType",
                "mismatch",
                "declared ${session.mimeType} but content looks like $sniffed",
            )
        }
        val asset =
            repo.saveAsset(
                AssetDto(
                    rng.token("ast_", 12),
                    account.id,
                    session.name,
                    AssetDto.kindForMime(session.mimeType),
                    session.mimeType,
                    bytes.size.toLong(),
                    ETags.sha256Hex(bytes),
                    createdAtMs = ctx.nowMs,
                    folder = session.folder,
                ),
            )
        repo.updateAccount(
            account.copy(
                storageUsedBytes = account.storageUsedBytes + bytes.size,
            ),
        )
        uploads.discard(session.id)
        audit(ctx, account.id, "asset.created", "asset", asset.id, asset.name)
        publish(account.id, "asset.created", asset.toJson(), ctx.nowMs)
        json(HttpStatus.CREATED, asset.toJson())
    }
    r.delete("assets.uploads.abort", "/accounts/:accountId<id>/assets/uploads/:uploadId<id>") { ctx ->
        val account = account(ctx, Permission.ASSET_WRITE)
        val session = uploads.get(ctx.param("uploadId"))
        if (session == null || session.accountId != account.id) {
            throw Problems.notFound("upload", ctx.param("uploadId"))
        }
        uploads.discard(session.id)
        HttpResponse.noContent()
    }
    r.get("assets.get", "/accounts/:accountId<id>/assets/:assetId<id>") { ctx ->
        val account = account(ctx, Permission.ASSET_READ)
        val asset = repo.assetById(ctx.param("assetId"))
        if (asset == null || asset.accountId != account.id) {
            throw Problems.notFound("asset", ctx.param("assetId"))
        }
        json(HttpStatus.OK, asset.toJson(), "\"ast-${asset.id}-${asset.sha256.take(12)}\"")
    }
    r.patch("assets.update", "/accounts/:accountId<id>/assets/:assetId<id>") { ctx ->
        val account = account(ctx, Permission.ASSET_WRITE)
        val asset = repo.assetById(ctx.param("assetId"))
        if (asset == null || asset.accountId != account.id) {
            throw Problems.notFound("asset", ctx.param("assetId"))
        }
        val body = ctx.jsonBody()
        val v = Validator()
        v.noUnknownFields(body, setOf("name", "folder", "tags"))
        val tags = if (body.fields.containsKey("tags")) parseTags(body, v) else asset.tags
        v.throwIfAny()
        var updated = asset.copy(tags = tags)
        body.string("name")?.let { updated = updated.copy(name = it.trim()) }
        body.string("folder")?.let { updated = updated.copy(folder = it.trim('/')) }
        repo.saveAsset(updated)
        json(HttpStatus.OK, updated.toJson())
    }
    r.delete("assets.delete", "/accounts/:accountId<id>/assets/:assetId<id>") { ctx ->
        val account = account(ctx, Permission.ASSET_DELETE)
        val asset = repo.assetById(ctx.param("assetId"))
        if (asset == null || asset.accountId != account.id) {
            throw Problems.notFound("asset", ctx.param("assetId"))
        }
        repo.deleteAsset(asset.id)
        repo.updateAccount(
            account.copy(
                storageUsedBytes =
                    maxOf(0, account.storageUsedBytes - asset.sizeBytes),
            ),
        )
        audit(ctx, account.id, "asset.deleted", "asset", asset.id)
        HttpResponse.noContent()
    }
}

internal fun FactoryApi.registerTemplatesPresets(r: Router) {
    r.get("templates.list", "/accounts/:accountId<id>/templates") { ctx ->
        val account = account(ctx, Permission.TEMPLATE_READ)
        val spec =
            ListQuery.parse(
                ctx.request.query,
                setOf("createdAt", "name"),
                "name",
                setOf("category"),
            )
        val sorted =
            ListQuery.apply(
                repo.templatesOf(account.id),
                spec,
                key = { t, s -> if (s == "name") t.name.lowercase() else t.createdAtMs },
                searchable = { it.name + " " + it.description },
                filterValue = { t, f -> if (f == "category") t.category else null },
            )
        val page =
            ListQuery.page(
                sorted,
                ctx.request.query,
                spec,
                secret,
                sortValue = { it.name.lowercase() },
                id = { it.id },
            )
        json(HttpStatus.OK, page.toJson { it.toJson() })
    }
    r.post("templates.create", "/accounts/:accountId<id>/templates") { ctx ->
        val account = account(ctx, Permission.TEMPLATE_WRITE)
        val body = ctx.jsonBody()
        val v = Validator()
        val name = v.required("name", body.string("name"))
        v.length("name", name, 1, 120)
        v.throwIfAny()
        val document = body.obj("document") ?: JsonObject(linkedMapOf())
        validateDocument(document)
        val template =
            repo.saveTemplate(
                TemplateDto(
                    rng.token("tpl_", 12),
                    account.id,
                    name!!,
                    body.string("description") ?: "",
                    body.string("category") ?: "general",
                    body.int("width") ?: 1080,
                    body.int("height") ?: 1920,
                    document,
                    ctx.nowMs,
                ),
            )
        audit(ctx, account.id, "template.created", "template", template.id, name)
        json(HttpStatus.CREATED, template.toJson(includeDocument = true))
    }
    r.get("templates.get", "/accounts/:accountId<id>/templates/:templateId<id>") { ctx ->
        val account = account(ctx, Permission.TEMPLATE_READ)
        val template = repo.templateById(ctx.param("templateId"))
        if (template == null || (template.accountId != null && template.accountId != account.id)) {
            throw Problems.notFound("template", ctx.param("templateId"))
        }
        json(HttpStatus.OK, template.toJson(includeDocument = true))
    }
    r.delete("templates.delete", "/accounts/:accountId<id>/templates/:templateId<id>") { ctx ->
        val account = account(ctx, Permission.TEMPLATE_WRITE)
        val template = repo.templateById(ctx.param("templateId"))
        if (template == null || template.accountId != account.id) {
            throw Problems.notFound("template", ctx.param("templateId"))
        }
        repo.deleteTemplate(template.id)
        HttpResponse.noContent()
    }
    r.get("presets.list", "/accounts/:accountId<id>/presets") { ctx ->
        val account = account(ctx, Permission.PRESET_READ)
        val spec =
            ListQuery.parse(
                ctx.request.query,
                setOf("createdAt", "name"),
                "name",
                setOf("family"),
            )
        val sorted =
            ListQuery.apply(
                repo.presetsOf(account.id),
                spec,
                key = { p, s -> if (s == "name") p.name.lowercase() else p.createdAtMs },
                searchable = { it.name + " " + it.family + " " + it.description },
                filterValue = { p, f -> if (f == "family") p.family else null },
            )
        val page =
            ListQuery.page(
                sorted,
                ctx.request.query,
                spec,
                secret,
                sortValue = { it.name.lowercase() },
                id = { it.id },
            )
        json(HttpStatus.OK, page.toJson { it.toJson() })
    }
    r.post("presets.create", "/accounts/:accountId<id>/presets") { ctx ->
        val account = account(ctx, Permission.PRESET_WRITE)
        val body = ctx.jsonBody()
        val v = Validator()
        val name = v.required("name", body.string("name"))
        v.length("name", name, 1, 120)
        val family = v.required("family", body.string("family"))
        v.slug("family", family)
        v.throwIfAny()
        val preset =
            repo.savePreset(
                PresetDto(
                    rng.token("pst_", 12),
                    account.id,
                    name!!,
                    family!!,
                    body.string("description") ?: "",
                    body.obj("params") ?: JsonObject(linkedMapOf()),
                    ctx.nowMs,
                ),
            )
        audit(ctx, account.id, "preset.created", "preset", preset.id, name)
        json(HttpStatus.CREATED, preset.toJson())
    }
    r.delete("presets.delete", "/accounts/:accountId<id>/presets/:presetId<id>") { ctx ->
        val account = account(ctx, Permission.PRESET_WRITE)
        val preset = repo.presetById(ctx.param("presetId"))
        if (preset == null || preset.accountId != account.id) {
            throw Problems.notFound("preset", ctx.param("presetId"))
        }
        repo.deletePreset(preset.id)
        HttpResponse.noContent()
    }
}

internal fun FactoryApi.registerSystem(r: Router) {
    r.get("system.health", "/health", AuthRequirement.PUBLIC) { ctx ->
        json(
            HttpStatus.OK,
            jsonObj {
                "status" to "ok"
                "at" to ctx.nowMs
                "sseSubscribers" to hub.subscriberCount()
            },
        )
    }
    r.get("system.ready", "/ready", AuthRequirement.PUBLIC) { ctx ->
        json(
            HttpStatus.OK,
            jsonObj {
                "status" to "ready"
                "at" to ctx.nowMs
            },
        )
    }
    r.get(
        "system.openapi",
        "/openapi.json",
        AuthRequirement.PUBLIC,
        description = "Generated OpenAPI document for this API",
    ) { ctx ->
        val router =
            ctx.attributes["router"] as? Router
                ?: throw Problems.unavailable("openapi not wired")
        json(HttpStatus.OK, OpenApiGenerator.generate(router, "Video Studio Factory API", "1.0.0"))
    }
    r.get("accounts.search", "/accounts/:accountId<id>/search") { ctx ->
        val account = account(ctx, Permission.PROJECT_READ)
        val q =
            ctx.request.query["q"]
                ?.trim()
                ?.lowercase()
                ?: throw Problems.validation("q", "required", "q is required")
        val limit = Pagination.limit(ctx.request.query)
        val projects =
            repo
                .projectsOf(account.id)
                .filter { it.name.lowercase().contains(q) }
                .take(limit)
        val videos =
            repo
                .projectsOf(account.id)
                .flatMap { repo.videosOf(it.id) }
                .filter { it.title.lowercase().contains(q) }
                .take(limit)
        val assets =
            repo
                .assetsOf(account.id)
                .filter { it.name.lowercase().contains(q) }
                .take(limit)
        json(
            HttpStatus.OK,
            jsonObj {
                "projects" to jsonArr(projects.map { it.toJson() })
                "videos" to jsonArr(videos.map { it.toJson() })
                "assets" to jsonArr(assets.map { it.toJson() })
            },
        )
    }
}

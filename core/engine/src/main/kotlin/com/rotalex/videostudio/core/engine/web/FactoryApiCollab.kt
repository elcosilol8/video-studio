package com.rotalex.videostudio.core.engine.web

/** Webhooks, comments, notifications, share links routes (#90). */
internal fun FactoryApi.registerCollaboration(r: Router) {
    r.get("webhooks.list", "/accounts/:accountId<id>/webhooks") { ctx ->
        val account = account(ctx, Permission.API_KEY_MANAGE)
        json(
            HttpStatus.OK,
            jsonObj {
                "items" to
                    jsonArr(
                        webhooks
                            .filter { it.accountId == account.id }
                            .map { it.toJson() },
                    )
            },
        )
    }
    r.post("webhooks.create", "/accounts/:accountId<id>/webhooks") { ctx ->
        val account = account(ctx, Permission.API_KEY_MANAGE)
        val body = ctx.jsonBody()
        val v = Validator()
        val url = v.required("url", body.string("url"))
        WebhookEndpoint.validateUrl(url ?: "")?.let {
            v.errors += FieldError("url", "url", it)
        }
        val events =
            body
                .arr("events")
                ?.items
                ?.mapNotNull { it.asString() }
                ?.toSet()
                ?: setOf("render.done", "render.failed")
        val unknown = events - WebhookEndpoint.KNOWN_EVENTS - "*"
        if (unknown.isNotEmpty()) {
            v.errors +=
                FieldError(
                    "events",
                    "unknown-event",
                    "unknown events: ${unknown.sorted().joinToString(", ")}",
                )
        }
        v.throwIfAny()
        if (webhooks.count { it.accountId == account.id } >= 20) {
            throw Problems.conflict("webhook limit reached", "webhook-limit")
        }
        val endpoint =
            WebhookEndpoint(
                rng.token("whk_", 12),
                account.id,
                url!!,
                events,
                rng.token("whsec_", 24),
                createdAtMs = ctx.nowMs,
            )
        webhooks += endpoint
        audit(ctx, account.id, "webhook.created", "webhook", endpoint.id, url)
        json(
            HttpStatus.CREATED,
            jsonObj {
                "webhook" to endpoint.toJson()
                "secret" to endpoint.secret
                "warning" to "store this secret now; it will not be shown again"
            },
        )
    }
    r.delete("webhooks.delete", "/accounts/:accountId<id>/webhooks/:webhookId<id>") { ctx ->
        val account = account(ctx, Permission.API_KEY_MANAGE)
        val endpoint =
            webhooks.firstOrNull {
                it.id == ctx.param("webhookId") && it.accountId == account.id
            }
                ?: throw Problems.notFound("webhook", ctx.param("webhookId"))
        webhooks.remove(endpoint)
        audit(ctx, account.id, "webhook.deleted", "webhook", endpoint.id)
        HttpResponse.noContent()
    }
    r.post("webhooks.test", "/accounts/:accountId<id>/webhooks/:webhookId<id>/test") { ctx ->
        val account = account(ctx, Permission.API_KEY_MANAGE)
        val endpoint =
            webhooks.firstOrNull {
                it.id == ctx.param("webhookId") && it.accountId == account.id
            }
                ?: throw Problems.notFound("webhook", ctx.param("webhookId"))
        val payload =
            Webhooks.payload(
                "webhook.test",
                account.id,
                jsonObj { "message" to "test delivery" },
                ctx.nowMs,
                rng.token("evt_", 12),
            )
        val body = payload.render()
        json(
            HttpStatus.OK,
            jsonObj {
                "url" to endpoint.url
                "payload" to payload
                "signature" to Webhooks.sign(endpoint.secret, body, ctx.nowMs / 1000)
            },
        )
    }
    r.get("comments.list", "/accounts/:accountId<id>/videos/:videoId<id>/comments") { ctx ->
        val video = video(ctx, Permission.VIDEO_READ)
        val includeResolved = ctx.request.query.bool("includeResolved", true)
        val threads =
            ReviewThreads.threads(
                comments.filter { it.videoId == video.id },
                includeResolved,
            )
        json(
            HttpStatus.OK,
            jsonObj {
                "openCount" to ReviewThreads.openCount(comments.filter { it.videoId == video.id })
                "threads" to
                    jsonArr(
                        threads.map { thread ->
                            jsonObj {
                                "root" to thread.root.toJson()
                                "replies" to jsonArr(thread.replies.map { it.toJson() })
                            }
                        },
                    )
            },
        )
    }
    r.post("comments.create", "/accounts/:accountId<id>/videos/:videoId<id>/comments") { ctx ->
        val video = video(ctx, Permission.VIDEO_READ)
        val body = ctx.jsonBody()
        val text = body.string("body") ?: ""
        ReviewComment.validate(text)?.let {
            throw Problems.validation("body", "length", it)
        }
        val parentId = body.string("parentId")
        if (parentId != null && comments.none { it.id == parentId && it.videoId == video.id }) {
            throw Problems.notFound("comment", parentId)
        }
        val comment =
            ReviewComment(
                rng.token("cmt_", 12),
                video.id,
                ctx.principal!!.userId,
                ctx.principal!!.displayName,
                text.trim(),
                body.long("frame"),
                ctx.nowMs,
                parentId = parentId,
                mentions = ReviewComment.extractMentions(text),
            )
        comments += comment
        publish(video.accountId, "comment.created", comment.toJson(), ctx.nowMs)
        json(HttpStatus.CREATED, comment.toJson())
    }
    r.post(
        "comments.resolve",
        "/accounts/:accountId<id>/videos/:videoId<id>/comments/:commentId<id>/resolve",
    ) { ctx ->
        val video = video(ctx, Permission.VIDEO_WRITE)
        val index =
            comments.indexOfFirst {
                it.id == ctx.param("commentId") && it.videoId == video.id
            }
        if (index < 0) throw Problems.notFound("comment", ctx.param("commentId"))
        val resolved =
            comments[index].copy(
                resolvedAtMs = ctx.nowMs,
                resolvedBy = ctx.principal!!.userId,
            )
        comments[index] = resolved
        json(HttpStatus.OK, resolved.toJson())
    }
    r.delete(
        "comments.delete",
        "/accounts/:accountId<id>/videos/:videoId<id>/comments/:commentId<id>",
    ) { ctx ->
        val video = video(ctx, Permission.VIDEO_WRITE)
        val comment =
            comments.firstOrNull {
                it.id == ctx.param("commentId") && it.videoId == video.id
            }
                ?: throw Problems.notFound("comment", ctx.param("commentId"))
        if (comment.authorId != ctx.principal!!.userId &&
            !ctx.principal!!.can(video.accountId, Permission.PROJECT_WRITE)
        ) {
            throw Problems.forbidden("only the author or an editor can delete")
        }
        comments.removeAll { it.id == comment.id || it.parentId == comment.id }
        HttpResponse.noContent()
    }
    r.get("notifications.list", "/notifications") { ctx ->
        val principal = ctx.requirePrincipal()
        val unreadOnly = ctx.request.query.bool("unreadOnly")
        json(
            HttpStatus.OK,
            jsonObj {
                "unreadCount" to notifications.unreadCount(principal.userId)
                "items" to
                    jsonArr(
                        notifications
                            .list(principal.userId, unreadOnly)
                            .map { it.toJson() },
                    )
            },
        )
    }
    r.post("notifications.read", "/notifications/:notificationId<id>/read") { ctx ->
        val principal = ctx.requirePrincipal()
        if (!notifications.markRead(principal.userId, ctx.param("notificationId"), ctx.nowMs)) {
            throw Problems.notFound("notification", ctx.param("notificationId"))
        }
        HttpResponse.noContent()
    }
    r.post("notifications.readAll", "/notifications/read-all") { ctx ->
        val principal = ctx.requirePrincipal()
        json(
            HttpStatus.OK,
            jsonObj {
                "marked" to notifications.markAllRead(principal.userId, ctx.nowMs)
            },
        )
    }
    r.post("share.create", "/accounts/:accountId<id>/videos/:videoId<id>/share-links") { ctx ->
        val video = video(ctx, Permission.PUBLISH)
        val body = ctx.jsonBody()
        val access =
            ShareAccess.entries.firstOrNull {
                it.name.equals(body.string("access") ?: "view", true)
            }
                ?: throw Problems.validation("access", "one-of", "access must be view, comment or edit")
        val expires = body.long("expiresInDays")?.let { ctx.nowMs + it * 24 * 3600_000L }
        val (link, token) =
            Sharing.mint(
                this,
                video.accountId,
                video.id,
                access,
                ctx.principal!!.userId,
                ctx.nowMs,
                expires,
                body.string("password"),
                body.bool("allowDownload") ?: false,
            )
        audit(ctx, video.accountId, "share.created", "share-link", link.id, access.name)
        json(
            HttpStatus.CREATED,
            jsonObj {
                "shareLink" to link.toJson()
                "token" to token
                "url" to "/share/$token"
            },
        )
    }
    r.get("share.list", "/accounts/:accountId<id>/videos/:videoId<id>/share-links") { ctx ->
        val video = video(ctx, Permission.VIDEO_READ)
        json(
            HttpStatus.OK,
            jsonObj {
                "items" to
                    jsonArr(
                        shareLinks
                            .filter { it.videoId == video.id }
                            .map { it.toJson() },
                    )
            },
        )
    }
    r.delete(
        "share.revoke",
        "/accounts/:accountId<id>/videos/:videoId<id>/share-links/:linkId<id>",
    ) { ctx ->
        val video = video(ctx, Permission.PUBLISH)
        val link =
            shareLinks.firstOrNull {
                it.id == ctx.param("linkId") && it.videoId == video.id
            }
                ?: throw Problems.notFound("share-link", ctx.param("linkId"))
        link.revoked = true
        HttpResponse.noContent()
    }
    r.get(
        "share.resolve",
        "/share/:token",
        AuthRequirement.PUBLIC,
        description = "Resolve a public share link",
    ) { ctx ->
        val link =
            Sharing.resolve(
                this,
                ctx.param("token"),
                ctx.nowMs,
                ctx.request.query["password"],
            )
                ?: throw Problems.notFound("share link", "expired or revoked")
        val video =
            repo.videoById(link.videoId)
                ?: throw Problems.notFound("video", link.videoId)
        json(
            HttpStatus.OK,
            jsonObj {
                "access" to link.access.name.lowercase()
                "allowDownload" to link.allowDownload
                "video" to video.toJson()
            },
        )
    }
    r.get(
        "share.oembed",
        "/oembed",
        AuthRequirement.PUBLIC,
        description = "oEmbed discovery for share links",
    ) { ctx ->
        val url =
            ctx.request.query["url"]
                ?: throw Problems.validation("url", "required", "url is required")
        val token = url.substringAfterLast('/')
        val link =
            Sharing.resolve(this, token, ctx.nowMs)
                ?: throw Problems.notFound("share link", "expired or revoked")
        val video =
            repo.videoById(link.videoId)
                ?: throw Problems.notFound("video", link.videoId)
        json(
            HttpStatus.OK,
            Sharing.oEmbed(
                "",
                token,
                video.title,
                video.width / 2,
                video.height / 2,
                null,
            ),
        )
    }
    r.get("features.list", "/accounts/:accountId<id>/features") { ctx ->
        val account = account(ctx, Permission.ACCOUNT_READ)
        json(
            HttpStatus.OK,
            jsonObj {
                "features" to
                    FeatureFlags.DEFAULTS
                        .enabledFor(account.id)
                        .sorted()
                        .toJsonArray()
            },
        )
    }
}

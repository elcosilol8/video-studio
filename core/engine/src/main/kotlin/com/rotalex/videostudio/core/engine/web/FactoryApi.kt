package com.rotalex.videostudio.core.engine.web

/** Factory HTTP API (#90): auth, accounts, members, projects. Videos/renders/assets
 *  live in FactoryApiMedia.kt as extensions registering into the same router.
 *  Every handler: resolve principal -> scope to account -> permission -> validate
 *  -> repository -> audit + SSE where relevant. Cross-account ids answer 404. */
class FactoryApi(
    val repo: FactoryRepository,
    val sessions: SessionStore,
    val apiKeys: ApiKeyStore,
    val hub: SseHub,
    val secret: String,
    val rng: SeededRandom,
    val throttle: LoginThrottle = LoginThrottle(),
    val tokens: SignedTokens = SignedTokens(secret),
    val uploads: UploadManager = UploadManager(),
    val webhooks: MutableList<WebhookEndpoint> = mutableListOf(),
    val comments: MutableList<ReviewComment> = mutableListOf(),
    val notifications: NotificationCenter = NotificationCenter(),
    val shareLinks: MutableList<ShareLink> = mutableListOf(),
) {
    fun principalFor(ctx: RequestContext): Principal? {
        val bearer = ctx.request.bearerToken()
        if (bearer != null && bearer.startsWith("vsk_")) {
            val key = apiKeys.authenticate(bearer, ctx.nowMs) ?: return null
            val creator = repo.userById(key.createdBy)
            return Principal(
                key.createdBy,
                creator?.email ?: "",
                creator?.displayName ?: key.name,
                listOf(Membership(key.accountId, Role.ADMIN)),
                viaApiKeyId = key.id,
                scopes = key.scopes,
            )
        }
        val session =
            sessions.resolve(ctx.request.cookies[sessions.config.cookieName], ctx.nowMs)
                ?: return null
        ctx.attributes["session"] = session
        val user = repo.userById(session.userId) ?: return null
        return Principal(user.id, user.email, user.displayName, repo.membershipsOf(user.id))
    }

    fun sessionOf(ctx: RequestContext): Session? = ctx.attributes["session"] as? Session

    fun account(
        ctx: RequestContext,
        permission: Permission,
    ): AccountDto {
        val principal = ctx.requirePrincipal()
        val accountId = ctx.param("accountId")
        principal.require(accountId, permission)
        val account = repo.accountById(accountId) ?: throw Problems.notFound("account", accountId)
        if (account.suspended && permission != Permission.ACCOUNT_READ) {
            throw Problems.forbidden("account is suspended", "account-suspended")
        }
        return account
    }

    fun project(
        ctx: RequestContext,
        permission: Permission,
    ): ProjectDto {
        val account = account(ctx, permission)
        val project = repo.projectById(ctx.param("projectId"))
        if (project == null || project.accountId != account.id) {
            throw Problems.notFound("project", ctx.param("projectId"))
        }
        return project
    }

    fun video(
        ctx: RequestContext,
        permission: Permission,
    ): VideoDto {
        val account = account(ctx, permission)
        val video = repo.videoById(ctx.param("videoId"))
        if (video == null || video.accountId != account.id) {
            throw Problems.notFound("video", ctx.param("videoId"))
        }
        return video
    }

    fun audit(
        ctx: RequestContext,
        accountId: String,
        action: String,
        targetType: String,
        targetId: String,
        detail: String = "",
    ) {
        repo.addAudit(
            AuditEntryDto(
                rng.token("aud_", 12),
                accountId,
                ctx.principal?.userId ?: "anonymous",
                action,
                targetType,
                targetId,
                ctx.nowMs,
                detail,
            ),
        )
    }

    fun publish(
        accountId: String,
        type: String,
        payload: JsonObject,
        nowMs: Long,
    ) {
        hub.publish(SseHub.accountTopic(accountId), type, payload, nowMs)
    }

    fun json(
        status: HttpStatus,
        body: JsonValue,
        etag: String? = null,
        location: String? = null,
    ): HttpResponse {
        var r = HttpResponse.json(body.render(), status)
        etag?.let { r = r.withEtag(it) }
        location?.let { r = r.withHeader("Location", it) }
        return r
    }

    fun buildRouter(): Router {
        val r = Router()
        registerAuth(r)
        registerAccounts(r)
        registerProjects(r)
        registerVideos(r)
        registerRenders(r)
        registerAssets(r)
        registerTemplatesPresets(r)
        registerSystem(r)
        registerCollaboration(r)
        return r
    }

    /** Full dispatch: routing + auth requirement + CSRF + problem rendering. */
    fun dispatch(
        router: Router,
        request: HttpRequest,
        nowMs: Long,
    ): HttpResponse {
        val versioning = ApiVersioning(1, listOf(ApiVersion(1)))
        val (version, path) = versioning.extract(Router.normalizePath(request.path))
        val effectivePath =
            if (request.path.startsWith("/api/")) {
                if (version == null) return Problems.notFound("api version", request.path).toResponse(request.path)
                path
            } else {
                request.path
            }
        return try {
            when (val match = router.match(request.method, effectivePath)) {
                is MatchResult.NotFound -> Problems.notFound("route", effectivePath).toResponse(request.path)
                is MatchResult.MethodNotAllowed ->
                    Problems
                        .methodNotAllowed(match.allowed)
                        .toResponse(request.path)
                        .withHeader("Allow", match.allowed.joinToString(", ") { it.wire })
                is MatchResult.Found -> {
                    val ctx =
                        RequestContext(
                            request.copy(path = effectivePath),
                            match.params,
                            nowMs = nowMs,
                            requestId = rng.token("req_", 10),
                        )
                    ctx.principal = principalFor(ctx)
                    when (match.route.auth) {
                        AuthRequirement.PUBLIC -> Unit
                        AuthRequirement.SESSION, AuthRequirement.SESSION_OR_API_KEY ->
                            if (ctx.principal == null) throw Problems.unauthorized()
                        AuthRequirement.API_KEY ->
                            if (ctx.principal?.viaApiKeyId == null) throw Problems.unauthorized("API key required")
                        AuthRequirement.ADMIN ->
                            if (ctx.principal?.isPlatformAdmin != true) throw Problems.forbidden()
                    }
                    if (match.route.scopes.isNotEmpty() && ctx.principal?.viaApiKeyId != null) {
                        val scopes = ctx.principal!!.scopes
                        if ("*" !in scopes && !match.route.scopes.all { it in scopes }) {
                            throw Problems.forbidden("API key lacks required scope", "insufficient-scope")
                        }
                    }
                    if (ctx.principal?.viaApiKeyId == null) Csrf.check(request, sessionOf(ctx))
                    val response = match.route.handler(ctx)
                    val withId = response.withHeader("X-Request-Id", ctx.requestId)
                    if (version != null) versioning.decorate(withId, version) else withId
                }
            }
        } catch (e: ApiException) {
            e.toResponse(request.path)
        }
    }

    private fun registerAuth(r: Router) {
        r.post(
            "auth.register",
            "/auth/register",
            AuthRequirement.PUBLIC,
            description = "Create user + first account, start session",
        ) { ctx ->
            val body = ctx.jsonBody()
            val v = Validator()
            val email = v.required("email", body.string("email"))?.lowercase()
            v.email("email", email)
            val password = body.string("password") ?: ""
            if (password.length < 10) {
                v.errors +=
                    FieldError(
                        "password",
                        "length",
                        "password must be at least 10 characters",
                    )
            }
            val displayName = v.required("displayName", body.string("displayName"))
            v.length("displayName", displayName, 1, 80)
            val accountName =
                body.string("accountName")?.trim()?.ifEmpty { null }
                    ?: displayName?.let { "$it studio" }
            v.noUnknownFields(body, setOf("email", "password", "displayName", "accountName", "locale"))
            v.throwIfAny()
            val user =
                repo.createUser(
                    UserDto(
                        rng.token("usr_", 12),
                        email!!,
                        displayName!!,
                        ctx.nowMs,
                        locale = body.string("locale") ?: "es",
                    ),
                    Passwords.hash(password, rng.nextBytes(16)),
                )
            val slug =
                Slugs.unique(Slugs.fromName(accountName ?: "studio")) {
                    repo.accountBySlug(it) != null
                }
            val account =
                repo.createAccount(
                    AccountDto(
                        rng.token("acc_", 12),
                        slug,
                        accountName ?: "Studio",
                        PlanTier.FREE,
                        ctx.nowMs,
                        user.id,
                    ),
                )
            repo.addMember(
                MemberDto(
                    account.id,
                    user.id,
                    user.email,
                    user.displayName,
                    Role.OWNER,
                    ctx.nowMs,
                ),
            )
            val session =
                sessions.create(
                    user.id,
                    ctx.nowMs,
                    rng,
                    ctx.request.header("User-Agent") ?: "",
                    ctx.request.remoteAddress,
                )
            audit(ctx, account.id, "account.created", "account", account.id)
            json(
                HttpStatus.CREATED,
                jsonObj {
                    "user" to user.toJson()
                    "account" to account.toJson(Role.OWNER)
                    "csrfToken" to session.csrfToken
                },
            ).withCookie(sessions.cookieFor(session, ctx.nowMs))
        }
        r.post(
            "auth.login",
            "/auth/login",
            AuthRequirement.PUBLIC,
            description = "Password login with lockout",
        ) { ctx ->
            val body = ctx.jsonBody()
            val email =
                body.string("email")?.trim()?.lowercase()
                    ?: throw Problems.validation("email", "required", "email is required")
            val password = body.string("password") ?: ""
            val throttleKey = email + "|" + ctx.request.remoteAddress
            val locked = throttle.lockedForMs(throttleKey, ctx.nowMs)
            if (locked > 0) {
                throw ApiException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "login-locked",
                    "too many failed attempts",
                    retryAfterSeconds = (locked + 999) / 1000,
                )
            }
            val user = repo.userByEmail(email)
            val record = user?.let { repo.passwordRecord(it.id) }
            // Verify against a dummy record for unknown users: no timing oracle for existence.
            val ok =
                if (user != null && record != null) {
                    Passwords.verify(password, record)
                } else {
                    Passwords.verify(password, DUMMY_RECORD)
                    false
                }
            if (!ok || user == null) {
                throttle.recordFailure(throttleKey, ctx.nowMs)
                throw ApiException(
                    HttpStatus.UNAUTHORIZED,
                    "invalid-credentials",
                    "email or password is incorrect",
                )
            }
            throttle.recordSuccess(throttleKey)
            if (record != null && Passwords.needsRehash(record)) {
                repo.updatePassword(user.id, Passwords.hash(password, rng.nextBytes(16)))
            }
            val remember = body.bool("rememberMe") ?: false
            val session =
                sessions.create(
                    user.id,
                    ctx.nowMs,
                    rng,
                    ctx.request.header("User-Agent") ?: "",
                    ctx.request.remoteAddress,
                    rememberMe = remember,
                )
            val accounts =
                repo.membershipsOf(user.id).mapNotNull { m ->
                    repo.accountById(m.accountId)?.toJson(m.role)
                }
            json(
                HttpStatus.OK,
                jsonObj {
                    "user" to user.toJson()
                    "accounts" to jsonArr(accounts)
                    "csrfToken" to session.csrfToken
                },
            ).withCookie(sessions.cookieFor(session, ctx.nowMs))
        }
        r.post("auth.logout", "/auth/logout", description = "Revoke current session") { ctx ->
            sessionOf(ctx)?.let { sessions.revoke(it.id) }
            HttpResponse.noContent().withCookie(sessions.clearCookie())
        }
        r.get("auth.me", "/auth/me", description = "Current user, accounts, CSRF token") { ctx ->
            val principal = ctx.requirePrincipal()
            val user =
                repo.userById(principal.userId)
                    ?: throw Problems.unauthorized()
            json(
                HttpStatus.OK,
                jsonObj {
                    "user" to user.toJson()
                    "accounts" to
                        jsonArr(
                            repo.membershipsOf(user.id).mapNotNull { m ->
                                repo.accountById(m.accountId)?.toJson(m.role)
                            },
                        )
                    putIf("csrfToken", sessionOf(ctx)?.csrfToken?.let { JsonString(it) })
                },
            )
        }
        r.post("auth.password.change", "/auth/password", description = "Change password, revoke other sessions") { ctx ->
            val principal = ctx.requirePrincipal()
            val body = ctx.jsonBody()
            val current = body.string("currentPassword") ?: ""
            val next = body.string("newPassword") ?: ""
            val record =
                repo.passwordRecord(principal.userId)
                    ?: throw Problems.unauthorized()
            if (!Passwords.verify(current, record)) {
                throw ApiException(
                    HttpStatus.UNAUTHORIZED,
                    "invalid-credentials",
                    "current password is incorrect",
                )
            }
            val v = Validator()
            if (next.length < 10) {
                v.errors +=
                    FieldError(
                        "newPassword",
                        "length",
                        "password must be at least 10 characters",
                    )
            }
            if (next == current) {
                v.errors +=
                    FieldError(
                        "newPassword",
                        "same",
                        "new password must differ",
                    )
            }
            v.throwIfAny()
            repo.updatePassword(principal.userId, Passwords.hash(next, rng.nextBytes(16)))
            sessions.revokeAllForUser(principal.userId, exceptId = sessionOf(ctx)?.id)
            HttpResponse.noContent()
        }
        r.post(
            "auth.password.forgot",
            "/auth/password/forgot",
            AuthRequirement.PUBLIC,
            description = "Request reset token (always 202)",
        ) { ctx ->
            val email =
                ctx
                    .jsonBody()
                    .string("email")
                    ?.trim()
                    ?.lowercase()
            val user = email?.let { repo.userByEmail(it) }
            // Token is returned only via the mailer seam in production; here it is
            // exposed in a header-free field solely when the caller is the test fake.
            val token = user?.let { tokens.mint("password-reset", it.id, ctx.nowMs, 3600_000) }
            ctx.attributes["resetTokenForMailer"] = token
            json(HttpStatus.ACCEPTED, jsonObj { "accepted" to true })
        }
        r.post(
            "auth.password.reset",
            "/auth/password/reset",
            AuthRequirement.PUBLIC,
            description = "Reset password with one-time token",
        ) { ctx ->
            val body = ctx.jsonBody()
            val claims =
                tokens.verify(body.string("token") ?: "", "password-reset", ctx.nowMs)
                    ?: throw Problems.badRequest("reset token invalid or expired", "token-invalid")
            val next = body.string("newPassword") ?: ""
            if (next.length < 10) {
                throw Problems.validation(
                    "newPassword",
                    "length",
                    "password must be at least 10 characters",
                )
            }
            repo.updatePassword(claims.subject, Passwords.hash(next, rng.nextBytes(16)))
            sessions.revokeAllForUser(claims.subject)
            HttpResponse.noContent()
        }
        r.get("auth.sessions", "/auth/sessions", description = "List my sessions") { ctx ->
            val principal = ctx.requirePrincipal()
            val current = sessionOf(ctx)?.id
            json(
                HttpStatus.OK,
                jsonObj {
                    "items" to
                        jsonArr(
                            sessions
                                .listForUser(principal.userId, ctx.nowMs)
                                .map { it.toJson(current) },
                        )
                },
            )
        }
        r.delete("auth.sessions.revoke", "/auth/sessions/:sessionId<id>") { ctx ->
            val principal = ctx.requirePrincipal()
            val target =
                sessions
                    .listForUser(principal.userId, ctx.nowMs)
                    .firstOrNull { it.id.startsWith(ctx.param("sessionId")) }
                    ?: throw Problems.notFound("session", ctx.param("sessionId"))
            sessions.revoke(target.id)
            HttpResponse.noContent()
        }
        r.post("auth.sessions.revokeAll", "/auth/sessions/revoke-all") { ctx ->
            val principal = ctx.requirePrincipal()
            val n = sessions.revokeAllForUser(principal.userId, exceptId = sessionOf(ctx)?.id)
            json(HttpStatus.OK, jsonObj { "revoked" to n })
        }
    }

    private fun registerAccounts(r: Router) {
        r.get("accounts.list", "/accounts") { ctx ->
            val principal = ctx.requirePrincipal()
            json(
                HttpStatus.OK,
                jsonObj {
                    "items" to
                        jsonArr(
                            repo.membershipsOf(principal.userId).mapNotNull { m ->
                                repo.accountById(m.accountId)?.toJson(m.role)
                            },
                        )
                },
            )
        }
        r.post("accounts.create", "/accounts") { ctx ->
            val principal = ctx.requirePrincipal()
            val body = ctx.jsonBody()
            val v = Validator()
            val name = v.required("name", body.string("name"))
            v.length("name", name, 1, 80)
            var slug = body.string("slug")?.trim()?.lowercase()
            if (slug != null) v.slug("slug", slug)
            v.noUnknownFields(body, setOf("name", "slug"))
            v.throwIfAny()
            slug = slug ?: Slugs.unique(Slugs.fromName(name!!)) { repo.accountBySlug(it) != null }
            val account =
                repo.createAccount(
                    AccountDto(
                        rng.token("acc_", 12),
                        slug,
                        name!!,
                        PlanTier.FREE,
                        ctx.nowMs,
                        principal.userId,
                    ),
                )
            repo.addMember(
                MemberDto(
                    account.id,
                    principal.userId,
                    principal.email,
                    principal.displayName,
                    Role.OWNER,
                    ctx.nowMs,
                ),
            )
            audit(ctx, account.id, "account.created", "account", account.id)
            json(
                HttpStatus.CREATED,
                account.toJson(Role.OWNER),
                location = "/api/v1/accounts/${account.id}",
            )
        }
        r.get("accounts.get", "/accounts/:accountId<id>") { ctx ->
            val account = account(ctx, Permission.ACCOUNT_READ)
            json(HttpStatus.OK, account.toJson(ctx.principal!!.roleIn(account.id)))
        }
        r.patch("accounts.update", "/accounts/:accountId<id>") { ctx ->
            val account = account(ctx, Permission.ACCOUNT_WRITE)
            val body = ctx.jsonBody()
            val v = Validator()
            v.noUnknownFields(body, setOf("name", "slug"))
            v.throwIfAny()
            var updated = account
            body.string("name")?.let {
                val vv = Validator()
                vv.length("name", it, 1, 80)
                vv.throwIfAny()
                updated = updated.copy(name = it.trim())
            }
            body.string("slug")?.let {
                val vv = Validator()
                vv.slug("slug", it)
                vv.throwIfAny()
                val clash = repo.accountBySlug(it)
                if (clash != null && clash.id != account.id) {
                    throw Problems.conflict("slug already taken", "slug-taken")
                }
                updated = updated.copy(slug = it)
            }
            repo.updateAccount(updated)
            audit(ctx, account.id, "account.updated", "account", account.id)
            json(HttpStatus.OK, updated.toJson(ctx.principal!!.roleIn(account.id)))
        }
        r.get("accounts.usage", "/accounts/:accountId<id>/usage") { ctx ->
            val account = account(ctx, Permission.BILLING_READ)
            json(
                HttpStatus.OK,
                jsonObj {
                    "plan" to account.plan.name.lowercase()
                    "projects" to
                        jsonObj {
                            "used" to repo.projectsOf(account.id).count { it.status != ProjectStatus.TRASHED }
                            "limit" to account.plan.maxProjects
                        }
                    "members" to
                        jsonObj {
                            "used" to repo.membersOf(account.id).size
                            "limit" to account.plan.maxMembers
                        }
                    "storageBytes" to
                        jsonObj {
                            "used" to account.storageUsedBytes
                            "limit" to account.plan.storageBytes
                        }
                    "renderMinutes" to
                        jsonObj {
                            "used" to account.renderMinutesUsed
                            "limit" to account.plan.renderMinutesPerMonth
                        }
                    "concurrentRenders" to
                        jsonObj {
                            "used" to repo.jobsOf(account.id).count { !it.isTerminal }
                            "limit" to account.plan.maxConcurrentRenders
                        }
                },
            )
        }
        r.get("members.list", "/accounts/:accountId<id>/members") { ctx ->
            val account = account(ctx, Permission.ACCOUNT_READ)
            json(
                HttpStatus.OK,
                jsonObj {
                    "items" to jsonArr(repo.membersOf(account.id).map { it.toJson() })
                    "invites" to
                        jsonArr(
                            repo
                                .invitesOf(account.id)
                                .filter { it.isPending(ctx.nowMs) }
                                .map { it.toJson() },
                        )
                },
            )
        }
        r.post("members.invite", "/accounts/:accountId<id>/members/invites") { ctx ->
            val account = account(ctx, Permission.MEMBER_INVITE)
            val body = ctx.jsonBody()
            val v = Validator()
            val email = v.required("email", body.string("email"))?.lowercase()
            v.email("email", email)
            val role = Role.entries.firstOrNull { it.name.equals(body.string("role") ?: "editor", true) }
            if (role == null || role == Role.OWNER) {
                v.errors += FieldError("role", "one-of", "role must be viewer, editor or admin")
            }
            v.throwIfAny()
            if (repo.membersOf(account.id).size >= account.plan.maxMembers) {
                throw Problems.quotaExceeded(
                    "members",
                    account.plan.maxMembers.toLong(),
                    repo.membersOf(account.id).size.toLong(),
                )
            }
            if (repo.membersOf(account.id).any { it.email.equals(email, true) }) {
                throw Problems.conflict("already a member", "already-member")
            }
            val invite =
                repo.saveInvite(
                    InviteDto(
                        rng.token("inv_", 12),
                        account.id,
                        email!!,
                        role!!,
                        ctx.principal!!.userId,
                        ctx.nowMs,
                        ctx.nowMs + 7 * 24 * 3600_000L,
                    ),
                )
            ctx.attributes["inviteTokenForMailer"] =
                tokens.mint("invite", invite.id, ctx.nowMs, 7 * 24 * 3600_000L, account.id)
            audit(ctx, account.id, "member.invited", "invite", invite.id, email)
            json(HttpStatus.CREATED, invite.toJson())
        }
        r.post("members.accept", "/invites/accept", AuthRequirement.SESSION) { ctx ->
            val principal = ctx.requirePrincipal()
            val claims =
                tokens.verify(ctx.jsonBody().string("token") ?: "", "invite", ctx.nowMs)
                    ?: throw Problems.badRequest("invite token invalid or expired", "token-invalid")
            val invite =
                repo.inviteById(claims.subject)
                    ?: throw Problems.notFound("invite", claims.subject)
            if (!invite.isPending(ctx.nowMs)) throw Problems.conflict("invite no longer pending")
            if (!invite.email.equals(principal.email, true)) {
                throw Problems.forbidden("invite was issued to another email", "invite-email-mismatch")
            }
            repo.addMember(
                MemberDto(
                    invite.accountId,
                    principal.userId,
                    principal.email,
                    principal.displayName,
                    invite.role,
                    ctx.nowMs,
                ),
            )
            repo.saveInvite(invite.copy(acceptedAtMs = ctx.nowMs))
            audit(ctx, invite.accountId, "member.joined", "user", principal.userId)
            json(
                HttpStatus.OK,
                jsonObj {
                    "accountId" to invite.accountId
                    "role" to invite.role.name.lowercase()
                },
            )
        }
        r.delete("members.invite.revoke", "/accounts/:accountId<id>/members/invites/:inviteId<id>") { ctx ->
            val account = account(ctx, Permission.MEMBER_INVITE)
            val invite = repo.inviteById(ctx.param("inviteId"))
            if (invite == null || invite.accountId != account.id) {
                throw Problems.notFound("invite", ctx.param("inviteId"))
            }
            repo.deleteInvite(invite.id)
            HttpResponse.noContent()
        }
        r.patch("members.role", "/accounts/:accountId<id>/members/:userId<id>") { ctx ->
            val account = account(ctx, Permission.MEMBER_INVITE)
            val member =
                repo.membersOf(account.id).firstOrNull { it.userId == ctx.param("userId") }
                    ?: throw Problems.notFound("member", ctx.param("userId"))
            val role =
                Role.entries.firstOrNull {
                    it.name.equals(ctx.jsonBody().string("role"), true)
                }
                    ?: throw Problems.validation("role", "one-of", "unknown role")
            if (member.role == Role.OWNER &&
                role != Role.OWNER &&
                repo.membersOf(account.id).count { it.role == Role.OWNER } == 1
            ) {
                throw Problems.conflict("account must keep at least one owner", "last-owner")
            }
            if (role == Role.OWNER && ctx.principal!!.roleIn(account.id) != Role.OWNER) {
                throw Problems.forbidden("only an owner can grant ownership")
            }
            repo.addMember(member.copy(role = role))
            audit(ctx, account.id, "member.role", "user", member.userId, role.name)
            json(HttpStatus.OK, member.copy(role = role).toJson())
        }
        r.delete("members.remove", "/accounts/:accountId<id>/members/:userId<id>") { ctx ->
            val account = account(ctx, Permission.MEMBER_REMOVE)
            val member =
                repo.membersOf(account.id).firstOrNull { it.userId == ctx.param("userId") }
                    ?: throw Problems.notFound("member", ctx.param("userId"))
            if (member.role == Role.OWNER &&
                repo.membersOf(account.id).count { it.role == Role.OWNER } == 1
            ) {
                throw Problems.conflict("account must keep at least one owner", "last-owner")
            }
            repo.removeMember(account.id, member.userId)
            audit(ctx, account.id, "member.removed", "user", member.userId)
            HttpResponse.noContent()
        }
        r.post("accounts.leave", "/accounts/:accountId<id>/leave") { ctx ->
            val account = account(ctx, Permission.ACCOUNT_READ)
            val principal = ctx.requirePrincipal()
            val me =
                repo.membersOf(account.id).firstOrNull { it.userId == principal.userId }
                    ?: throw Problems.notFound("member", principal.userId)
            if (me.role == Role.OWNER &&
                repo.membersOf(account.id).count { it.role == Role.OWNER } == 1
            ) {
                throw Problems.conflict("transfer ownership before leaving", "last-owner")
            }
            repo.removeMember(account.id, principal.userId)
            HttpResponse.noContent()
        }
        r.get("apiKeys.list", "/accounts/:accountId<id>/api-keys") { ctx ->
            val account = account(ctx, Permission.API_KEY_MANAGE)
            json(
                HttpStatus.OK,
                jsonObj {
                    "items" to jsonArr(apiKeys.listForAccount(account.id).map { it.toJson() })
                },
            )
        }
        r.post("apiKeys.create", "/accounts/:accountId<id>/api-keys") { ctx ->
            val account = account(ctx, Permission.API_KEY_MANAGE)
            val body = ctx.jsonBody()
            val v = Validator()
            val name = v.required("name", body.string("name"))
            v.length("name", name, 1, 60)
            val scopes =
                body
                    .arr("scopes")
                    ?.items
                    ?.mapNotNull { it.asString() }
                    ?.toSet()
                    ?: setOf("project_read", "video_read", "render_create")
            v.throwIfAny()
            ApiKeyStore.validateScopes(scopes)
            val expires = body.long("expiresInDays")?.let { ctx.nowMs + it * 24 * 3600_000L }
            val (key, plaintext) =
                apiKeys.mint(
                    account.id,
                    name!!,
                    scopes,
                    ctx.nowMs,
                    rng,
                    expires,
                    createdBy = ctx.principal!!.userId,
                )
            audit(ctx, account.id, "api-key.created", "api-key", key.id, name)
            json(
                HttpStatus.CREATED,
                jsonObj {
                    "apiKey" to key.toJson()
                    "plaintext" to plaintext
                    "warning" to "store this now; it will not be shown again"
                },
            )
        }
        r.delete("apiKeys.revoke", "/accounts/:accountId<id>/api-keys/:keyId<id>") { ctx ->
            val account = account(ctx, Permission.API_KEY_MANAGE)
            val key = apiKeys.get(ctx.param("keyId"))
            if (key == null || key.accountId != account.id) {
                throw Problems.notFound("api-key", ctx.param("keyId"))
            }
            apiKeys.revoke(key.id)
            audit(ctx, account.id, "api-key.revoked", "api-key", key.id)
            HttpResponse.noContent()
        }
        r.get("audit.list", "/accounts/:accountId<id>/audit") { ctx ->
            val account = account(ctx, Permission.AUDIT_READ)
            val spec = ListQuery.parse(ctx.request.query, setOf("at", "action"), "at")
            val sorted =
                ListQuery.apply(
                    repo.auditOf(account.id),
                    spec,
                    key = { a, s -> if (s == "action") a.action else a.atMs },
                    searchable = { it.action + " " + it.targetType },
                    filterValue = { a, f -> if (f == "action") a.action else null },
                )
            val page =
                ListQuery.page(
                    sorted,
                    ctx.request.query,
                    spec,
                    secret,
                    sortValue = { it.atMs.toString().padStart(16, '0') },
                    id = { it.id },
                )
            json(HttpStatus.OK, page.toJson { it.toJson() })
        }
    }

    private fun registerProjects(r: Router) {
        r.get("projects.list", "/accounts/:accountId<id>/projects") { ctx ->
            val account = account(ctx, Permission.PROJECT_READ)
            val spec =
                ListQuery.parse(
                    ctx.request.query,
                    setOf("createdAt", "updatedAt", "name"),
                    "updatedAt",
                    setOf("status", "tag"),
                )
            var items = repo.projectsOf(account.id)
            if (spec.filters["status"] == null && ctx.request.query["includeTrashed"] != "true") {
                items = items.filter { it.status != ProjectStatus.TRASHED }
            }
            val tag = spec.filters["tag"]
            if (tag != null) items = items.filter { tag in it.tags }
            val sorted =
                ListQuery.apply(
                    items,
                    spec,
                    key = { p, s ->
                        when (s) {
                            "name" -> p.name.lowercase()
                            "createdAt" -> p.createdAtMs
                            else -> p.updatedAtMs
                        }
                    },
                    searchable = { it.name + " " + it.description + " " + it.tags.joinToString(" ") },
                    filterValue = { p, f -> if (f == "status") p.status.name.lowercase() else null },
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
        r.post("projects.create", "/accounts/:accountId<id>/projects") { ctx ->
            val account = account(ctx, Permission.PROJECT_CREATE)
            val body = ctx.jsonBody()
            val v = Validator()
            val name = v.required("name", body.string("name"))
            v.length("name", name, 1, 120)
            val description = body.string("description") ?: ""
            v.length("description", description, 0, 2000)
            val tags = parseTags(body, v)
            v.noUnknownFields(body, setOf("name", "description", "tags", "slug"))
            v.throwIfAny()
            val active = repo.projectsOf(account.id).count { it.status != ProjectStatus.TRASHED }
            if (active >= account.plan.maxProjects) {
                throw Problems.quotaExceeded("projects", account.plan.maxProjects.toLong(), active.toLong())
            }
            var slug = body.string("slug")?.trim()?.lowercase()
            if (slug != null) {
                val vv = Validator()
                vv.slug("slug", slug)
                vv.throwIfAny()
            }
            slug = slug ?: Slugs.unique(Slugs.fromName(name!!)) { s ->
                repo.projectsOf(account.id).any { it.slug == s }
            }
            val project =
                repo.saveProject(
                    ProjectDto(
                        rng.token("prj_", 12),
                        account.id,
                        name!!,
                        slug,
                        description,
                        ProjectStatus.ACTIVE,
                        ctx.nowMs,
                        ctx.nowMs,
                        tags = tags,
                    ),
                )
            audit(ctx, account.id, "project.created", "project", project.id, name)
            publish(account.id, "project.created", project.toJson(), ctx.nowMs)
            json(
                HttpStatus.CREATED,
                project.toJson(),
                project.etag,
                "/api/v1/accounts/${account.id}/projects/${project.id}",
            )
        }
        r.get("projects.get", "/accounts/:accountId<id>/projects/:projectId<id>") { ctx ->
            val project = project(ctx, Permission.PROJECT_READ)
            if (ctx.etagMatches(project.etag)) {
                HttpResponse.notModified(project.etag)
            } else {
                json(HttpStatus.OK, project.toJson(), project.etag)
            }
        }
        r.patch("projects.update", "/accounts/:accountId<id>/projects/:projectId<id>") { ctx ->
            val project = project(ctx, Permission.PROJECT_WRITE)
            ctx.requireIfMatch(project.etag)
            val body = ctx.jsonBody()
            val v = Validator()
            v.noUnknownFields(body, setOf("name", "description", "tags", "status", "coverAssetId"))
            val tags = if (body.fields.containsKey("tags")) parseTags(body, v) else project.tags
            v.throwIfAny()
            var updated =
                project.copy(
                    tags = tags,
                    updatedAtMs = ctx.nowMs,
                    version = project.version + 1,
                )
            body.string("name")?.let { updated = updated.copy(name = it.trim()) }
            body.string("description")?.let { updated = updated.copy(description = it) }
            body.string("status")?.let { s ->
                val status =
                    ProjectStatus.entries.firstOrNull { it.name.equals(s, true) }
                        ?: throw Problems.validation("status", "one-of", "unknown status")
                updated = updated.copy(status = status)
            }
            if (body.fields.containsKey("coverAssetId")) {
                updated = updated.copy(coverAssetId = body.string("coverAssetId"))
            }
            repo.saveProject(updated)
            audit(ctx, project.accountId, "project.updated", "project", project.id)
            publish(project.accountId, "project.updated", updated.toJson(), ctx.nowMs)
            json(HttpStatus.OK, updated.toJson(), updated.etag)
        }
        r.post("projects.duplicate", "/accounts/:accountId<id>/projects/:projectId<id>/duplicate") { ctx ->
            val project = project(ctx, Permission.PROJECT_CREATE)
            val account = repo.accountById(project.accountId)!!
            val active = repo.projectsOf(account.id).count { it.status != ProjectStatus.TRASHED }
            if (active >= account.plan.maxProjects) {
                throw Problems.quotaExceeded("projects", account.plan.maxProjects.toLong(), active.toLong())
            }
            val copyName = ctx.jsonBody().string("name") ?: (project.name + " copy")
            val slug =
                Slugs.unique(Slugs.fromName(copyName)) { s ->
                    repo.projectsOf(account.id).any { it.slug == s }
                }
            val copy =
                repo.saveProject(
                    project.copy(
                        id = rng.token("prj_", 12),
                        name = copyName,
                        slug = slug,
                        createdAtMs = ctx.nowMs,
                        updatedAtMs = ctx.nowMs,
                        version = 1,
                        videoCount = 0,
                    ),
                )
            if (ctx.jsonBody().bool("includeVideos") != false) {
                for (video in repo.videosOf(project.id)) {
                    repo.saveVideo(
                        video.copy(
                            id = rng.token("vid_", 12),
                            projectId = copy.id,
                            status = VideoStatus.DRAFT,
                            createdAtMs = ctx.nowMs,
                            updatedAtMs = ctx.nowMs,
                            version = 1,
                        ),
                    )
                }
            }
            audit(ctx, account.id, "project.duplicated", "project", copy.id, project.id)
            json(HttpStatus.CREATED, repo.projectById(copy.id)!!.toJson())
        }
        r.delete("projects.delete", "/accounts/:accountId<id>/projects/:projectId<id>") { ctx ->
            val project = project(ctx, Permission.PROJECT_DELETE)
            val permanent = ctx.request.query.bool("permanent")
            if (permanent) {
                if (project.status != ProjectStatus.TRASHED) {
                    throw Problems.conflict(
                        "trash the project before permanent deletion",
                        "not-trashed",
                    )
                }
                repo.videosOf(project.id).forEach { repo.deleteVideo(it.id) }
                repo.deleteProject(project.id)
            } else {
                repo.saveProject(
                    project.copy(
                        status = ProjectStatus.TRASHED,
                        updatedAtMs = ctx.nowMs,
                        version = project.version + 1,
                    ),
                )
            }
            audit(
                ctx,
                project.accountId,
                "project.deleted",
                "project",
                project.id,
                if (permanent) "permanent" else "trashed",
            )
            publish(
                project.accountId,
                "project.deleted",
                jsonObj {
                    "id" to project.id
                    "permanent" to permanent
                },
                ctx.nowMs,
            )
            HttpResponse.noContent()
        }
        r.post("projects.restore", "/accounts/:accountId<id>/projects/:projectId<id>/restore") { ctx ->
            val project = project(ctx, Permission.PROJECT_WRITE)
            val restored =
                repo.saveProject(
                    project.copy(
                        status = ProjectStatus.ACTIVE,
                        updatedAtMs = ctx.nowMs,
                        version = project.version + 1,
                    ),
                )
            json(HttpStatus.OK, restored.toJson(), restored.etag)
        }
    }

    fun parseTags(
        body: JsonObject,
        v: Validator,
    ): List<String> {
        val raw = body.arr("tags")?.items?.mapNotNull { it.asString() } ?: return emptyList()
        val tags = raw.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        if (tags.size > 20) v.errors += FieldError("tags", "length", "at most 20 tags")
        tags.forEach {
            if (it.length > 32 || !Validator.SLUG_RE.matches(it)) {
                v.errors += FieldError("tags", "pattern", "tag '$it' must be a slug of at most 32 chars")
            }
        }
        return tags
    }

    companion object {
        // Precomputed-shape dummy so unknown-email logins cost the same PBKDF2 work.
        val DUMMY_RECORD: String =
            Passwords.hash(
                "dummy-password-for-timing",
                ByteArray(16) { it.toByte() },
            )
    }
}

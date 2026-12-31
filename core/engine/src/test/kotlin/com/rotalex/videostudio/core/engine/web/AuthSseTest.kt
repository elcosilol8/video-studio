package com.rotalex.videostudio.core.engine.web

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SessionsAuthTest {
    @Test fun passwordHashVerifyAndRehash() {
        val record = Passwords.hash("una-clave-larga", ByteArray(16) { 1 }, iterations = 1000)
        assertTrue(record.startsWith("pbkdf2$1000$"))
        assertTrue(Passwords.verify("una-clave-larga", record))
        assertFalse(Passwords.verify("otra-clave-larga", record))
        assertFalse(Passwords.verify("una-clave-larga", "garbage"))
        assertTrue(Passwords.needsRehash(record, iterations = 2000))
        assertFalse(Passwords.needsRehash(record, iterations = 1000))
        val otherSalt = Passwords.hash("una-clave-larga", ByteArray(16) { 2 }, iterations = 1000)
        assertNotEquals(record, otherSalt)
    }

    @Test fun passwordStrength() {
        assertEquals(0, Passwords.strength("password").score)
        assertTrue(Passwords.strength("Correct-Horse-42!").score >= 4)
        assertTrue(
            Passwords
                .strength("jessica2026!", "jessica@example.com")
                .issues
                .any { it.contains("email") },
        )
        assertTrue(
            Passwords
                .strength("aaaBBB111!!!")
                .issues
                .any { it.contains("repeated") },
        )
    }

    @Test fun loginThrottleLockout() {
        val throttle = LoginThrottle(maxFailures = 3, baseLockMs = 1000)
        assertEquals(0, throttle.recordFailure("k", 0))
        assertEquals(0, throttle.recordFailure("k", 0))
        assertEquals(1000, throttle.recordFailure("k", 0))
        assertEquals(1000, throttle.lockedForMs("k", 0))
        assertEquals(0, throttle.lockedForMs("k", 1000))
        assertEquals(2000, throttle.recordFailure("k", 1000))
        throttle.recordSuccess("k")
        assertEquals(0, throttle.failures("k"))
        // window expiry resets the count
        throttle.recordFailure("w", 0)
        throttle.recordFailure("w", 10_000_000)
        assertEquals(1, throttle.failures("w"))
    }

    @Test fun sessionLifecycle() {
        val store =
            SessionStore(
                SessionConfig(
                    idleTimeoutMs = 1000,
                    absoluteTimeoutMs = 10_000,
                ),
                "secret",
            )
        val rng = SeededRandom(5)
        val session = store.create("usr_1", 0, rng, "agent", "10.0.0.1")
        val cookie = store.cookieFor(session, 0)
        assertTrue(cookie.serialize().contains("__Host-vs_session="))
        assertEquals(session.id, store.resolve(cookie.value, 500)?.id)
        // idle timeout
        assertNull(store.resolve(cookie.value, 5000))
        // tampered signature
        val session2 = store.create("usr_1", 0, rng)
        val good = store.sign(session2.id)
        assertNull(store.resolve(good.dropLast(2) + "AA", 100))
        assertNull(store.resolve("ses_forged.deadbeef", 100))
        assertNull(store.resolve(null, 100))
    }

    @Test fun sessionRotationAndRevocation() {
        val store = SessionStore(secret = "secret")
        val rng = SeededRandom(6)
        val original = store.create("usr_1", 0, rng)
        val rotated = store.rotate(original, 1000, rng)
        assertNotEquals(original.id, rotated.id)
        assertNotEquals(original.csrfToken, rotated.csrfToken)
        assertNull(store.resolve(store.sign(original.id), 1000))
        assertNotNull(store.resolve(store.sign(rotated.id), 1000))
        val other = store.create("usr_1", 0, rng)
        assertEquals(1, store.revokeAllForUser("usr_1", exceptId = rotated.id))
        assertNull(store.resolve(store.sign(other.id), 1000))
        assertEquals(1, store.listForUser("usr_1", 1000).size)
    }

    @Test fun sessionCapEvictsOldest() {
        val store = SessionStore(SessionConfig(maxSessionsPerUser = 3), "secret")
        val rng = SeededRandom(7)
        val sessions = (0..3).map { store.create("usr_1", it * 1000L, rng) }
        assertEquals(3, store.listForUser("usr_1", 4000).size)
        assertNull(store.resolve(store.sign(sessions[0].id), 4000))
        assertNotNull(store.resolve(store.sign(sessions[3].id), 4000))
    }

    @Test fun csrfChecks() {
        val store = SessionStore(secret = "secret")
        val session = store.create("usr_1", 0, SeededRandom(8))

        fun request(
            method: HttpMethod,
            headers: Headers,
        ) = HttpRequest(method, "/x", headers = headers, host = "app.example.com")
        Csrf.check(request(HttpMethod.GET, Headers()), session)
        Csrf.check(
            request(
                HttpMethod.POST,
                Headers.of("X-CSRF-Token" to session.csrfToken),
            ),
            session,
        )
        assertThrows(ApiException::class.java) {
            Csrf.check(request(HttpMethod.POST, Headers()), session)
        }
        assertThrows(ApiException::class.java) {
            Csrf.check(
                request(
                    HttpMethod.POST,
                    Headers.of("X-CSRF-Token" to "wrong"),
                ),
                session,
            )
        }
        assertThrows(ApiException::class.java) {
            Csrf.check(
                request(
                    HttpMethod.POST,
                    Headers.of(
                        "X-CSRF-Token" to session.csrfToken,
                        "Origin" to "https://evil.example.com",
                        "Host" to "app.example.com",
                    ),
                ),
                session,
            )
        }
        // API-key requests have no session: exempt
        Csrf.check(request(HttpMethod.POST, Headers()), null)
    }

    @Test fun apiKeyLifecycle() {
        val store = ApiKeyStore()
        val (key, plaintext) =
            store.mint(
                "acc_1",
                "ci",
                setOf("render_create"),
                0,
                SeededRandom(9),
                createdBy = "usr_1",
            )
        assertTrue(plaintext.startsWith("vsk_live_"))
        assertFalse(key.toJson().render().contains(plaintext))
        assertEquals(key.id, store.authenticate(plaintext, 100)?.id)
        assertEquals(100, store.get(key.id)!!.lastUsedAtMs)
        assertNull(store.authenticate("vsk_live_wrong", 100))
        assertNull(store.authenticate(null, 100))
        store.revoke(key.id)
        assertNull(store.authenticate(plaintext, 200))
        val (expiring, expPlain) =
            store.mint(
                "acc_1",
                "tmp",
                setOf("*"),
                0,
                SeededRandom(10),
                expiresAtMs = 1000,
            )
        assertNotNull(store.authenticate(expPlain, 999))
        assertNull(store.authenticate(expPlain, 1000))
        assertThrows(ApiException::class.java) {
            ApiKeyStore.validateScopes(setOf("render_create", "fly_to_moon"))
        }
        ApiKeyStore.validateScopes(setOf("*", "project_read"))
    }

    @Test fun signedTokens() {
        val tokens = SignedTokens("secret")
        val token = tokens.mint("invite", "inv_1", 0, 60_000, "acc_1")
        val claims = tokens.verify(token, "invite", 1000)!!
        assertEquals("inv_1", claims.subject)
        assertEquals("acc_1", claims.extra)
        assertNull(tokens.verify(token, "password-reset", 1000))
        assertNull(tokens.verify(token, "invite", 60_000))
        assertNull(tokens.verify(token.dropLast(2) + "AA", "invite", 1000))
        assertNull(SignedTokens("other").verify(token, "invite", 1000))
    }

    @Test fun oneTimeCodes() {
        val codes = OneTimeCodes()
        val code = codes.issue("usr_1", 0, SeededRandom(11))
        assertEquals(6, code.length)
        assertFalse(
            codes.verify("usr_1", "000000", 1000).also {
                if (code == "000000") return@also
            },
        )
        assertTrue(codes.verify("usr_1", code, 1000))
        assertFalse(codes.verify("usr_1", code, 1000)) // single use
        val expiring = codes.issue("usr_2", 0, SeededRandom(12))
        assertFalse(codes.verify("usr_2", expiring, 600_001))
    }

    @Test fun permissionsByRole() {
        val viewer = Principal("u", "e", "n", listOf(Membership("acc", Role.VIEWER)))
        assertTrue(viewer.can("acc", Permission.PROJECT_READ))
        assertFalse(viewer.can("acc", Permission.PROJECT_CREATE))
        val editor = Principal("u", "e", "n", listOf(Membership("acc", Role.EDITOR)))
        assertTrue(editor.can("acc", Permission.RENDER_CREATE))
        assertFalse(editor.can("acc", Permission.MEMBER_INVITE))
        val owner = Principal("u", "e", "n", listOf(Membership("acc", Role.OWNER)))
        assertTrue(Permission.entries.all { owner.can("acc", it) })
        // unknown account looks like 404, known-but-forbidden is 403
        val notFound =
            assertThrows(ApiException::class.java) {
                viewer.require("other", Permission.PROJECT_READ)
            }
        assertEquals(404, notFound.status.code)
        val forbidden =
            assertThrows(ApiException::class.java) {
                viewer.require("acc", Permission.PROJECT_DELETE)
            }
        assertEquals(403, forbidden.status.code)
        // API key scopes narrow the role
        val scoped =
            Principal(
                "u",
                "e",
                "n",
                listOf(Membership("acc", Role.ADMIN)),
                viaApiKeyId = "key_1",
                scopes = setOf("project_read"),
            )
        assertTrue(scoped.can("acc", Permission.PROJECT_READ))
        assertFalse(scoped.can("acc", Permission.PROJECT_DELETE))
    }

    @Test fun totpRfcVectors() {
        // RFC 4226/6238 test secret "12345678901234567890"
        val secret = "12345678901234567890".toByteArray()
        assertEquals("755224", Totp.code(secret, 0))
        assertEquals("287082", Totp.code(secret, 30))
        assertEquals("359152", Totp.code(secret, 60))
        assertTrue(Totp.verify(secret, Totp.code(secret, 90), 90))
        assertTrue(Totp.verify(secret, Totp.code(secret, 60), 90)) // skew window
        assertFalse(Totp.verify(secret, "000000", 90))
        assertFalse(Totp.verify(secret, "12345", 90))
    }

    @Test fun base32RoundTrip() {
        val rng = SeededRandom(13)
        repeat(20) {
            val bytes = rng.nextBytes(20)
            assertArrayEquals(bytes, Totp.base32Decode(Totp.base32Encode(bytes)))
        }
        assertNull(Totp.base32Decode("not!base32"))
        assertTrue(
            Totp
                .otpauthUrl("Video Studio", "jessica@example.com", "ABC")
                .startsWith("otpauth://totp/"),
        )
    }

    @Test fun oauthPkceFlow() {
        val provider = OAuth.provider("google")!!
        val request =
            OAuth.begin(
                provider,
                "client-1",
                "https://app.example.com/auth/callback",
                SeededRandom(14),
            )
        assertTrue(request.url.contains("code_challenge_method=S256"))
        assertTrue(request.url.contains("state=" + request.state))
        val query = QueryParams.of("code" to "authcode", "state" to request.state)
        assertEquals("authcode", OAuth.validateCallback(request.state, query))
        assertThrows(ApiException::class.java) {
            OAuth.validateCallback(
                request.state,
                QueryParams.of("code" to "x", "state" to "forged"),
            )
        }
        assertThrows(ApiException::class.java) {
            OAuth.validateCallback(
                request.state,
                QueryParams.of("error" to "access_denied", "state" to request.state),
            )
        }
        assertTrue(
            OAuth.validateRedirectUri(
                "https://app.example.com/cb",
                listOf("https://app.example.com/cb"),
            ),
        )
        assertFalse(
            OAuth.validateRedirectUri(
                "https://app.example.com/cb.evil",
                listOf("https://app.example.com/cb"),
            ),
        )
    }

    @Test fun elevationPolicy() {
        val store = SessionStore(secret = "s")
        val session = store.create("usr_1", 0, SeededRandom(15))
        ElevationPolicy.check(session, "project.create", 0)
        assertThrows(ApiException::class.java) {
            ElevationPolicy.check(session, "api-key.create", 0)
        }
        ElevationPolicy.elevate(session, 0)
        ElevationPolicy.check(session, "api-key.create", 1000)
        assertThrows(ApiException::class.java) {
            ElevationPolicy.check(
                session,
                "api-key.create",
                ElevationPolicy.ELEVATION_TTL_MS + 1,
            )
        }
    }

    @Test fun webhookSigning() {
        val body = """{"type":"render.done"}"""
        val header = Webhooks.sign("whsec", body, 1000)
        assertTrue(Webhooks.verify("whsec", body, header, 1100))
        assertFalse(Webhooks.verify("whsec", body + " ", header, 1100))
        assertFalse(Webhooks.verify("whsec", body, header, 2000)) // stale
        assertFalse(Webhooks.verify("other", body, header, 1100))
        assertEquals(60_000, Webhooks.retryDelayMs(0))
        assertNull(Webhooks.retryDelayMs(5))
        assertNotNull(WebhookEndpoint.validateUrl("http://evil.example.com/hook"))
        assertNull(WebhookEndpoint.validateUrl("https://example.com/hook"))
        assertNull(WebhookEndpoint.validateUrl("http://127.0.0.1:9000/hook"))
    }
}

class SseTest {
    @Test fun eventEncoding() {
        val event = SseEvent("render.progress", "{\"a\":1}", id = 42)
        assertEquals("id: 42\nevent: render.progress\ndata: {\"a\":1}\n\n", event.encode())
        val multiline = SseEvent("message", "line1\nline2")
        assertEquals("data: line1\ndata: line2\n\n", multiline.encode())
        assertEquals(": ping\n\n", SseEvent.comment("ping"))
    }

    @Test fun parserHandlesChunksAndCrlf() {
        val parser = SseParser()
        assertTrue(parser.feed("id: 1\r\nevent: render.progress\r\nda").isEmpty())
        val events = parser.feed("ta: {\"x\":1}\r\n\r\n: comment\n\ndata: second\n\n")
        assertEquals(2, events.size)
        assertEquals("render.progress", events[0].type)
        assertEquals(1, events[0].id)
        assertEquals("second", events[1].data)
        assertEquals(1, parser.lastEventId())
    }

    @Test fun hubPublishSubscribeReplay() {
        val hub = SseHub()
        val topic = SseHub.jobsTopic("acc_1")
        val sub = hub.subscribe(topic, "acc_1", "usr_1", 0)
        hub.publish(
            topic,
            "render.progress",
            RenderProgress("job_1", ProgressPhase.RENDERING, 10, 100, atMs = 0).toJson(),
            0,
        )
        hub.publish(
            SseHub.jobTopic("acc_1", "job_1"),
            "render.progress",
            RenderProgress("job_1", ProgressPhase.RENDERING, 20, 100, atMs = 200).toJson(),
            200,
        )
        val received = sub.drain()
        // progress for the same job coalesces in the queue: latest wins
        assertEquals(1, received.size)
        assertEquals(2, received[0].id)
        // replay from Last-Event-ID
        val late = hub.subscribe(topic, "acc_1", "usr_2", 1000, lastEventId = 1)
        val replayed = late.drain()
        assertTrue(replayed.isEmpty() || replayed.all { (it.id ?: 0) > 1 })
        val fromScratch = hub.subscribe(topic, "acc_1", "usr_3", 1000, lastEventId = 0)
        assertEquals(1, fromScratch.drain().size)
    }

    @Test fun hubTopicIsolation() {
        val hub = SseHub()
        val subA = hub.subscribe(SseHub.jobsTopic("acc_a"), "acc_a", "usr_1", 0)
        val subB = hub.subscribe(SseHub.jobsTopic("acc_b"), "acc_b", "usr_2", 0)
        hub.publish(
            SseHub.jobTopic("acc_a", "job_1"),
            "render.progress",
            RenderProgress("job_1", ProgressPhase.DONE, 100, 100).toJson(),
            0,
        )
        assertEquals(1, subA.drain().size)
        assertEquals(0, subB.drain().size)
        assertFalse(
            hub.topicMatches(
                SseHub.jobsTopic("acc_b"),
                SseHub.jobTopic("acc_a", "job_1"),
            ),
        )
    }

    @Test fun progressCoalescingInQueue() {
        val hub = SseHub()
        val topic = SseHub.jobTopic("acc_1", "job_1")
        val sub = hub.subscribe(topic, "acc_1", "usr_1", 0)
        for (frame in listOf(10L, 20L, 30L)) {
            hub.publish(
                topic,
                "render.progress",
                RenderProgress("job_1", ProgressPhase.RENDERING, frame, 100).toJson(),
                frame * 100,
            )
        }
        val drained = sub.drain()
        assertEquals(1, drained.size)
        val progress =
            RenderProgress.fromJson(
                JsonParser.parse(drained[0].data).asObject()!!,
            )!!
        assertEquals(30, progress.framesDone)
    }

    @Test fun subscriptionCapAndQueueBounds() {
        val hub = SseHub(maxSubscriptionsPerUser = 2, maxQueuePerSubscription = 3)
        val first = hub.subscribe("account:a", "a", "usr_1", 0)
        hub.subscribe("account:a", "a", "usr_1", 1)
        hub.subscribe("account:a", "a", "usr_1", 2)
        assertEquals(2, hub.subscriberCount("account:a"))
        assertTrue(first.closed)
        val sub = hub.subscribe("account:b", "b", "usr_9", 0)
        repeat(10) { i ->
            hub.publish("account:b", "notice", jsonObj { "i" to i }, i.toLong())
        }
        assertTrue(sub.pending() <= 3)
        assertTrue(sub.dropped > 0)
    }

    @Test fun replayGapSignalsResync() {
        val hub = SseHub(replayCapacityPerTopic = 2)
        val topic = "account:acc_1"
        repeat(5) { i -> hub.publish(topic, "notice", jsonObj { "i" to i }, i.toLong()) }
        val sub = hub.subscribe(topic, "acc_1", "usr_1", 100, lastEventId = 1)
        val events = sub.drain()
        assertEquals("stream.resync", events.first().type)
    }

    @Test fun etaEstimator() {
        val eta = EtaEstimator()
        assertNull(eta.etaMs(0, 1000))
        eta.observe(0, 0)
        eta.observe(100, 1000)
        eta.observe(200, 2000)
        eta.observe(300, 3000)
        val estimate = eta.etaMs(300, 1000)!!
        assertTrue(estimate in 6000..8000, "eta=$estimate")
        eta.reset()
        assertNull(eta.etaMs(300, 1000))
    }

    @Test fun reconnectPolicy() {
        val policy = SseReconnectPolicy()
        val rng = SeededRandom(3)
        val first = policy.delayMs(0, null, rng)
        val later = policy.delayMs(4, null, rng)
        assertTrue(later > first)
        assertTrue(policy.delayMs(0, 5000, rng) >= 5000)
        val capped = SseReconnectPolicy(maxAttempts = 3)
        assertEquals(-1, capped.delayMs(3, null, rng))
        assertTrue(policy.shouldReset(2, 61_000))
        assertFalse(policy.shouldReset(2, 1000))
    }

    @Test fun renderProgressJsonRoundTrip() {
        val progress =
            RenderProgress(
                "job_1",
                ProgressPhase.ENCODING,
                450,
                900,
                chunkIndex = 2,
                chunksTotal = 4,
                etaMs = 5000,
                atMs = 123,
            )
        val parsed = RenderProgress.fromJson(progress.toJson())!!
        assertEquals(progress, parsed)
        assertEquals(0.5, progress.fraction, 0.001)
        assertFalse(progress.isTerminal)
        assertTrue(progress.copy(phase = ProgressPhase.DONE).isTerminal)
    }
}

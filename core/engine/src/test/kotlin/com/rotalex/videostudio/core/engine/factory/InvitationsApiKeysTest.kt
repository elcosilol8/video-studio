package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InvitationsApiKeysTest {
    private val now = TestFixtures.NOW

    @Test
    fun `invite and accept flow`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val (invitation, rawToken) =
            world.accountService.inviteMember(
                created.account.id,
                created.owner.id,
                "new@example.com",
                Role.CREATOR,
                nowEpochSec = now,
            )
        assertEquals(InvitationStatus.PENDING, invitation.status)
        assertTrue(invitation.matchesToken(rawToken))
        assertFalse(invitation.matchesToken("wrong-token"))
        val membership =
            world.accountService.acceptInvitation(
                rawToken,
                "new@example.com",
                "New Person",
                now + 3600,
            )
        assertEquals(Role.CREATOR, membership.role)
        assertTrue(membership.isActive)
        // Second accept must fail.
        assertThrows(FactoryException::class.java) {
            world.accountService.acceptInvitation(
                rawToken,
                "new@example.com",
                "New Person",
                now + 7200,
            )
        }
    }

    @Test
    fun `invitation expiry and wrong email`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val (invitation, _) =
            world.accountService.inviteMember(
                created.account.id,
                created.owner.id,
                "late@example.com",
                Role.VIEWER,
                nowEpochSec = now,
            )
        assertEquals(
            InvitationStatus.EXPIRED,
            invitation.effectiveStatus(now + 8 * 86_400L),
        )
        val error =
            assertThrows(FactoryException::class.java) {
                invitation.accept("usr_x", "late@example.com", now + 8 * 86_400L)
            }
        assertEquals(FactoryErrorCode.INVITATION_EXPIRED, error.code)
        assertThrows(IllegalArgumentException::class.java) {
            invitation.accept("usr_x", "other@example.com", now + 60)
        }
    }

    @Test
    fun `duplicate pending invitation rejected`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        world.accountService.inviteMember(
            created.account.id,
            created.owner.id,
            "dup@example.com",
            Role.VIEWER,
            nowEpochSec = now,
        )
        val error =
            assertThrows(FactoryException::class.java) {
                world.accountService.inviteMember(
                    created.account.id,
                    created.owner.id,
                    "DUP@example.com",
                    Role.VIEWER,
                    nowEpochSec = now,
                )
            }
        assertEquals(FactoryErrorCode.DUPLICATE, error.code)
    }

    @Test
    fun `seat limit blocks invites on free plan`() {
        val world = TestFixtures.World()
        val created = world.createAccount(PlanTier.FREE)
        val error =
            assertThrows(FactoryException::class.java) {
                world.accountService.inviteMember(
                    created.account.id,
                    created.owner.id,
                    "second@example.com",
                    Role.CREATOR,
                    nowEpochSec = now,
                )
            }
        assertEquals(FactoryErrorCode.PLAN_LIMIT, error.code)
        // Guests do not consume seats.
        val (guestInvite, _) =
            world.accountService.inviteMember(
                created.account.id,
                created.owner.id,
                "guest@example.com",
                Role.GUEST,
                nowEpochSec = now,
            )
        assertEquals(Role.GUEST, guestInvite.role)
    }

    @Test
    fun `only owner can invite owner`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val admin =
            world.addMember(
                created.account.id,
                created.owner.id,
                "admin@example.com",
                Role.ADMIN,
            )
        val error =
            assertThrows(FactoryException::class.java) {
                world.accountService.inviteMember(
                    created.account.id,
                    admin.userId,
                    "boss@example.com",
                    Role.OWNER,
                    nowEpochSec = now,
                )
            }
        assertEquals(FactoryErrorCode.FORBIDDEN, error.code)
    }

    @Test
    fun `resend cooldown and cap`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val (invitation, _) =
            world.accountService.inviteMember(
                created.account.id,
                created.owner.id,
                "slow@example.com",
                Role.VIEWER,
                nowEpochSec = now,
            )
        assertThrows(FactoryException::class.java) {
            invitation.resend(now + 60)
        }
        val resent = invitation.resend(now + 3700)
        assertEquals(1, resent.resendCount)
        var current = resent
        repeat(4) { current = current.resend(now + 3700L * (it + 2)) }
        assertThrows(FactoryException::class.java) {
            current.resend(now + 3700L * 10)
        }
    }

    @Test
    fun `api key lifecycle and authentication`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val actor =
            world.accounts
                .actorContext(
                    created.account.id,
                    created.owner.id,
                ).copy(sessionElevatedUntilEpochSec = now + 3600)
        val (key, rawSecret) =
            ApiKeyService.create(
                world.ids,
                world.rng,
                created.account,
                actor,
                "cli",
                ApiKeyService.SCOPE_PRESETS.getValue("render-bot"),
                now,
            )
        assertTrue(rawSecret.startsWith("vs_"))
        assertTrue(key.matchesSecret(rawSecret))
        val auth =
            ApiKeyService.authenticate(
                listOf(key),
                rawSecret,
                null,
                now + 10,
            )
        assertTrue(auth.ok)
        assertEquals(1L, auth.key!!.useCount)
        val revoked = key.revoke()
        val revokedAuth =
            ApiKeyService.authenticate(
                listOf(revoked),
                rawSecret,
                null,
                now + 20,
            )
        assertFalse(revokedAuth.ok)
        assertEquals(FactoryErrorCode.TOKEN_REVOKED, revokedAuth.failure)
        val unknown =
            ApiKeyService.authenticate(
                listOf(key),
                "vs_nope",
                null,
                now,
            )
        assertEquals(FactoryErrorCode.UNAUTHENTICATED, unknown.failure)
    }

    @Test
    fun `api key scopes cannot exceed creator`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val editor =
            world.addMember(
                created.account.id,
                created.owner.id,
                "editor@example.com",
                Role.EDITOR,
            )
        val actor =
            world.accounts
                .actorContext(
                    created.account.id,
                    editor.userId,
                ).copy(sessionElevatedUntilEpochSec = now + 3600)
        // Editor lacks API_KEY_CREATE, so creation itself is forbidden.
        assertThrows(FactoryException::class.java) {
            ApiKeyService.create(
                world.ids,
                world.rng,
                created.account,
                actor,
                "nope",
                setOf(Permission.PROJECT_READ),
                now,
            )
        }
    }

    @Test
    fun `api key ip allowlist and rotation`() {
        assertTrue(ApiKey.isValidCidrOrIp("192.168.1.0/24"))
        assertFalse(ApiKey.isValidCidrOrIp("999.1.1.1"))
        assertTrue(ApiKey.ipMatches("192.168.1.0/24", "192.168.1.55"))
        assertFalse(ApiKey.ipMatches("192.168.1.0/24", "192.168.2.55"))
        assertTrue(ApiKey.ipMatches("10.0.0.1", "10.0.0.1"))

        val world = TestFixtures.World()
        val created = world.createAccount()
        val actor =
            world.accounts
                .actorContext(
                    created.account.id,
                    created.owner.id,
                ).copy(sessionElevatedUntilEpochSec = now + 3600)
        val (key, _) =
            ApiKeyService.create(
                world.ids,
                world.rng,
                created.account,
                actor,
                "rotate-me",
                setOf(Permission.PROJECT_READ),
                now,
                ipAllowlist = listOf("192.168.0.0/16"),
            )
        assertTrue(key.allowsIp("192.168.9.9"))
        assertFalse(key.allowsIp("8.8.8.8"))
        val (fresh, retired) =
            ApiKeyService.rotate(
                world.ids,
                world.rng,
                key,
                now + 100,
            )
        assertEquals(key.id, fresh.rotatedFromKeyId)
        assertEquals(ApiKeyStatus.REVOKED, retired.effectiveStatus(now + 100))
        assertEquals(key.scopes, fresh.scopes)
        assertNotNull(fresh.prefix)
    }

    @Test
    fun `teams respect plan limit and membership`() {
        val world = TestFixtures.World()
        val created = world.createAccount(PlanTier.CREATOR)
        val member =
            world.addMember(
                created.account.id,
                created.owner.id,
                "mate@example.com",
                Role.CREATOR,
            )
        val team =
            world.accountService.createTeam(
                created.account.id,
                created.owner.id,
                "Contenido",
                memberUserIds = setOf(created.owner.id, member.userId),
                nowEpochSec = now,
            )
        assertEquals(2, team.size)
        assertEquals("contenido", team.slug)
        assertThrows(IllegalArgumentException::class.java) {
            world.accountService.createTeam(
                created.account.id,
                created.owner.id,
                "Extraños",
                memberUserIds = setOf("usr_stranger"),
                nowEpochSec = now,
            )
        }
        // Creator plan allows 3 teams.
        world.accountService.createTeam(
            created.account.id,
            created.owner.id,
            "Diseño",
            nowEpochSec = now,
        )
        world.accountService.createTeam(
            created.account.id,
            created.owner.id,
            "Datos",
            nowEpochSec = now,
        )
        assertThrows(FactoryException::class.java) {
            world.accountService.createTeam(
                created.account.id,
                created.owner.id,
                "Cuarto",
                nowEpochSec = now,
            )
        }
    }

    @Test
    fun `remove member cleans teams and guards owner`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val member =
            world.addMember(
                created.account.id,
                created.owner.id,
                "gone@example.com",
                Role.CREATOR,
            )
        val team =
            world.accountService.createTeam(
                created.account.id,
                created.owner.id,
                "Equipo",
                memberUserIds = setOf(member.userId),
                nowEpochSec = now,
            )
        val removed =
            world.accountService.removeMember(
                created.account.id,
                created.owner.id,
                member.userId,
                now,
            )
        assertEquals(MembershipStatus.REMOVED, removed.status)
        assertEquals(0, world.accounts.team(team.id)!!.size)
        // The last owner cannot be removed.
        assertThrows(FactoryException::class.java) {
            world.accountService.removeMember(
                created.account.id,
                created.owner.id,
                created.owner.id,
                now,
            )
        }
    }
}

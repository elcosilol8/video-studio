package com.rotalex.videostudio.core.engine.factory

data class RegionInfo(
    val countryCode: String,
    val displayName: String,
    val defaultLocale: String,
    val timezoneOffsetMinutes: Int,
    val currency: String,
) {
    fun offset(): FactoryTime.FixedOffset = FactoryTime.FixedOffset(defaultLocale, timezoneOffsetMinutes)
}

object Regions {
    val ALL: List<RegionInfo> =
        listOf(
            RegionInfo("AR", "Argentina", "es-AR", -180, "ARS"),
            RegionInfo("MX", "México", "es-MX", -360, "MXN"),
            RegionInfo("CO", "Colombia", "es-CO", -300, "COP"),
            RegionInfo("CL", "Chile", "es-CL", -180, "CLP"),
            RegionInfo("PE", "Perú", "es-PE", -300, "PEN"),
            RegionInfo("ES", "España", "es-ES", 60, "EUR"),
            RegionInfo("US", "United States", "en-US", -300, "USD"),
            RegionInfo("BR", "Brasil", "pt-BR", -180, "BRL"),
            RegionInfo("UY", "Uruguay", "es-UY", -180, "UYU"),
            RegionInfo("PY", "Paraguay", "es-PY", -180, "PYG"),
            RegionInfo("BO", "Bolivia", "es-BO", -240, "BOB"),
            RegionInfo("EC", "Ecuador", "es-EC", -300, "USD"),
            RegionInfo("VE", "Venezuela", "es-VE", -240, "VES"),
            RegionInfo("GT", "Guatemala", "es-GT", -360, "GTQ"),
            RegionInfo("CR", "Costa Rica", "es-CR", -360, "CRC"),
            RegionInfo("PA", "Panamá", "es-PA", -300, "USD"),
            RegionInfo("DO", "República Dominicana", "es-DO", -240, "DOP"),
            RegionInfo("GB", "United Kingdom", "en-GB", 0, "GBP"),
            RegionInfo("DE", "Deutschland", "de-DE", 60, "EUR"),
            RegionInfo("FR", "France", "fr-FR", 60, "EUR"),
            RegionInfo("IT", "Italia", "it-IT", 60, "EUR"),
            RegionInfo("PT", "Portugal", "pt-PT", 0, "EUR"),
            RegionInfo("CA", "Canada", "en-CA", -300, "CAD"),
            RegionInfo("AU", "Australia", "en-AU", 600, "AUD"),
            RegionInfo("JP", "日本", "ja-JP", 540, "JPY"),
            RegionInfo("IN", "India", "en-IN", 330, "INR"),
        )

    fun byCode(code: String): RegionInfo? = ALL.firstOrNull { it.countryCode == code.uppercase() }

    fun byLocale(locale: String): RegionInfo? = ALL.firstOrNull { it.defaultLocale.equals(locale, ignoreCase = true) }

    fun spanishSpeaking(): List<RegionInfo> = ALL.filter { it.defaultLocale.startsWith("es") }
}

enum class ConsentKind {
    TERMS_OF_SERVICE,
    PRIVACY_POLICY,
    MARKETING_EMAIL,
    ANALYTICS_COOKIES,
    AI_TRAINING_OPT_OUT,
    DATA_PROCESSING,
}

data class ConsentRecord(
    val userId: String,
    val kind: ConsentKind,
    val version: String,
    val granted: Boolean,
    val atEpochSec: Long,
    val source: String = "web",
)

/** Consent ledger: latest record per kind wins, history is append-only. */
class ConsentLedger {
    private val records = mutableListOf<ConsentRecord>()

    fun record(record: ConsentRecord) {
        records += record
    }

    fun current(
        userId: String,
        kind: ConsentKind,
    ): ConsentRecord? =
        records
            .filter { it.userId == userId && it.kind == kind }
            .maxByOrNull { it.atEpochSec }

    fun hasConsent(
        userId: String,
        kind: ConsentKind,
        minVersion: String? = null,
    ): Boolean {
        val current = current(userId, kind) ?: return false
        if (!current.granted) return false
        return minVersion == null || current.version >= minVersion
    }

    fun history(userId: String): List<ConsentRecord> = records.filter { it.userId == userId }.sortedBy { it.atEpochSec }

    fun missingConsents(
        userId: String,
        required: Map<ConsentKind, String>,
    ): List<ConsentKind> =
        required.entries
            .filter { (kind, version) -> !hasConsent(userId, kind, version) }
            .map { it.key }
}

enum class DataRequestKind { EXPORT, DELETE, RECTIFY, RESTRICT }

enum class DataRequestStatus { RECEIVED, IN_PROGRESS, COMPLETED, REJECTED }

data class DataSubjectRequest(
    val id: String,
    val accountId: String,
    val userId: String,
    val kind: DataRequestKind,
    val status: DataRequestStatus = DataRequestStatus.RECEIVED,
    val receivedAtEpochSec: Long,
    val completedAtEpochSec: Long? = null,
    val note: String = "",
) {
    /** Regulatory deadline: 30 days from receipt. */
    fun deadlineEpochSec(): Long = receivedAtEpochSec + 30 * 86_400L

    fun isOverdue(nowEpochSec: Long): Boolean =
        status != DataRequestStatus.COMPLETED &&
            status != DataRequestStatus.REJECTED &&
            nowEpochSec > deadlineEpochSec()

    fun complete(
        nowEpochSec: Long,
        note: String = "",
    ): DataSubjectRequest =
        copy(
            status = DataRequestStatus.COMPLETED,
            completedAtEpochSec = nowEpochSec,
            note = note,
        )

    fun reject(
        nowEpochSec: Long,
        reason: String,
    ): DataSubjectRequest {
        require(reason.isNotBlank()) { "rejection needs a reason" }
        return copy(
            status = DataRequestStatus.REJECTED,
            completedAtEpochSec = nowEpochSec,
            note = reason,
        )
    }
}

/** SSO / SCIM provisioning model for enterprise accounts. */
data class SsoConfiguration(
    val accountId: String,
    val protocol: String,
    val issuerUrl: String,
    val clientId: String,
    val emailDomains: Set<String>,
    val defaultRole: Role = Role.CREATOR,
    val enforceSso: Boolean = false,
    val autoProvision: Boolean = true,
    val groupRoleMapping: Map<String, Role> = emptyMap(),
) {
    init {
        require(protocol in setOf("oidc", "saml")) { "unsupported SSO protocol" }
        require(issuerUrl.startsWith("https://")) { "issuer must be https" }
        require(clientId.isNotBlank()) { "client id required" }
        require(
            emailDomains.isNotEmpty() &&
                emailDomains.all { it.contains('.') && !it.contains('@') },
        ) {
            "invalid email domains"
        }
        require(defaultRole != Role.OWNER && defaultRole != Role.ADMIN) {
            "SSO default role cannot be ADMIN/OWNER"
        }
    }

    fun coversEmail(email: String): Boolean = TextRules.emailDomain(email) in emailDomains

    fun roleForGroups(groups: Set<String>): Role =
        groups
            .mapNotNull { groupRoleMapping[it] }
            .maxByOrNull { it.power } ?: defaultRole
}

data class ScimUser(
    val externalId: String,
    val email: String,
    val displayName: String,
    val active: Boolean,
    val groups: Set<String> = emptySet(),
)

object ScimSync {
    data class SyncPlan(
        val toCreate: List<ScimUser>,
        val toDeactivate: List<Membership>,
        val toUpdateRole: List<Pair<Membership, Role>>,
    ) {
        val isEmpty: Boolean
            get() =
                toCreate.isEmpty() &&
                    toDeactivate.isEmpty() &&
                    toUpdateRole.isEmpty()
    }

    /**
     * Diffs an IdP user list against current memberships. Owners are never
     * deactivated by sync; that always needs a human decision.
     */
    fun plan(
        scimUsers: List<ScimUser>,
        memberships: List<Membership>,
        usersById: Map<String, UserProfile>,
        sso: SsoConfiguration,
    ): SyncPlan {
        val membershipByEmail =
            memberships
                .mapNotNull { membership ->
                    usersById[membership.userId]?.let {
                        it.normalizedEmail() to membership
                    }
                }.toMap()
        val scimByEmail =
            scimUsers.associateBy {
                TextRules.normalizeEmail(it.email)
            }
        val toCreate =
            scimUsers.filter {
                it.active &&
                    TextRules.normalizeEmail(it.email) !in membershipByEmail
            }
        val toDeactivate =
            memberships.filter { membership ->
                if (!membership.isActive || membership.role == Role.OWNER) {
                    false
                } else {
                    val email = usersById[membership.userId]?.normalizedEmail()
                    val scim = email?.let { scimByEmail[it] }
                    scim == null || !scim.active
                }
            }
        val toUpdateRole =
            memberships.mapNotNull { membership ->
                val email =
                    usersById[membership.userId]?.normalizedEmail()
                        ?: return@mapNotNull null
                val scim = scimByEmail[email] ?: return@mapNotNull null
                if (!scim.active || membership.role == Role.OWNER) {
                    return@mapNotNull null
                }
                val desired = sso.roleForGroups(scim.groups)
                if (desired != membership.role) membership to desired else null
            }
        return SyncPlan(toCreate, toDeactivate, toUpdateRole)
    }
}

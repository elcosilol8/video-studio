package com.rotalex.videostudio.core.engine.mcp2

/**
 * In-memory factory state: the reference implementation behind the operation
 * handlers, and the fake used by every test in this package.
 *
 * The real factory persists these collections in its own store (packages
 * `factory`, `web`, `cli2` own that); this model exists so the MCP surface —
 * permissions, dry-run, recipes, audit — can be exercised end to end without
 * a database, and so dry-run can run against a snapshot and diff it. Records
 * are JSON objects with a uniform envelope (id, accountId, version,
 * createdAtMs, updatedAtMs) which keeps handlers small and snapshots trivial.
 *
 * Account isolation is enforced here as well as in policy: every lookup is
 * account-scoped, so a handler bug cannot leak another account's record —
 * it can only fail to find it.
 */
enum class Collection(
    val label: String,
    val idPrefix: String,
) {
    ACCOUNTS("accounts", "acc"),
    MEMBERS("members", "mem"),
    PROJECTS("projects", "prj"),
    VIDEOS("videos", "vid"),
    SCENES("scenes", "scn"),
    ASSETS("assets", "ast"),
    PRESETS("presets", "pre"),
    TEMPLATES("templates", "tpl"),
    RENDERS("renders", "ren"),
    PUBLICATIONS("publications", "pub"),
    RECIPES("recipes", "rcp"),
    CHANNELS("channels", "chn"),
    COMMENTS("comments", "cmt"),
    ;

    companion object {
        fun fromLabel(label: String): Collection? = entries.firstOrNull { it.label == label }
    }
}

data class Record(
    val collection: Collection,
    val id: String,
    val accountId: String,
    val version: Long,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val fields: JsonObject,
) {
    fun toJson(): JsonObject =
        fields
            .with("id", jStr(id))
            .with("accountId", jStr(accountId))
            .with("version", jNum(version))
            .with("createdAtMs", jNum(createdAtMs))
            .with("updatedAtMs", jNum(updatedAtMs))

    fun string(field: String): String? = fields.string(field)

    fun long(field: String): Long? = fields.long(field)

    fun bool(field: String): Boolean? = fields.bool(field)
}

class FactoryState(
    seed: Long = 42L,
) {
    private val tables: MutableMap<Collection, LinkedHashMap<String, Record>> =
        Collection.entries.associateWith { LinkedHashMap<String, Record>() }.toMutableMap()
    private val rng = SeededRng(seed)
    private var sequence: Long = 0

    /** Deterministic id: prefix + monotonic sequence + seeded suffix. */
    fun nextId(collection: Collection): String {
        sequence++
        return "${collection.idPrefix}_${sequence.toString(36).padStart(4, '0')}${rng.nextHex(6)}"
    }

    fun insert(
        collection: Collection,
        accountId: String,
        fields: JsonObject,
        nowMs: Long,
        explicitId: String? = null,
    ): Record {
        val id = explicitId ?: nextId(collection)
        require(id !in tables.getValue(collection)) { "duplicate id $id in ${collection.label}" }
        val record = Record(collection, id, accountId, version = 1, createdAtMs = nowMs, updatedAtMs = nowMs, fields = fields)
        tables.getValue(collection)[id] = record
        return record
    }

    /** Account-scoped lookup; returns null for other accounts' records. */
    fun get(
        collection: Collection,
        accountId: String,
        id: String,
    ): Record? {
        val record = tables.getValue(collection)[id] ?: return null
        return if (record.accountId == accountId) record else null
    }

    fun require(
        collection: Collection,
        accountId: String,
        id: String,
    ): Record =
        get(collection, accountId, id)
            ?: throw McpFailure.notFound(collection.label.removeSuffix("s"), id)

    /**
     * Optimistic-concurrency update. When [expectedVersion] is given and does
     * not match, the caller is working from stale state and must re-read —
     * exactly the failure a model needs spelled out instead of silently
     * overwriting a human's edit.
     */
    fun update(
        collection: Collection,
        accountId: String,
        id: String,
        patch: JsonObject,
        nowMs: Long,
        expectedVersion: Long? = null,
    ): Record {
        val current = require(collection, accountId, id)
        if (expectedVersion != null && expectedVersion != current.version) {
            throw McpFailure.conflict(
                "${collection.label} '$id' is at version ${current.version}, not $expectedVersion",
                jObj(
                    "id" to jStr(id),
                    "currentVersion" to jNum(current.version),
                    "expectedVersion" to jNum(expectedVersion),
                ),
            )
        }
        val merged = JsonDiff.mergePatch(current.fields, patch) as JsonObject
        val updated =
            current.copy(
                version = current.version + 1,
                updatedAtMs = nowMs,
                fields = merged,
            )
        tables.getValue(collection)[id] = updated
        return updated
    }

    fun delete(
        collection: Collection,
        accountId: String,
        id: String,
    ): Record {
        val current = require(collection, accountId, id)
        tables.getValue(collection).remove(id)
        return current
    }

    fun list(
        collection: Collection,
        accountId: String,
        filter: (Record) -> Boolean = { true },
    ): List<Record> =
        tables
            .getValue(collection)
            .values
            .filter { it.accountId == accountId && filter(it) }
            .sortedWith(compareBy({ it.createdAtMs }, { it.id }))

    fun count(
        collection: Collection,
        accountId: String,
    ): Int = tables.getValue(collection).values.count { it.accountId == accountId }

    /** Deep copy for dry-run: mutations on the copy never touch the original. */
    fun snapshot(): FactoryState {
        val copy = FactoryState()
        copy.sequence = sequence
        for ((collection, table) in tables) {
            copy.tables[collection] = LinkedHashMap(table)
        }
        return copy
    }

    /** Replaces this state's contents with [other]'s (used to commit a plan). */
    fun absorb(other: FactoryState) {
        for ((collection, table) in other.tables) {
            tables[collection] = LinkedHashMap(table)
        }
        sequence = maxOf(sequence, other.sequence)
    }

    /** Whole-state JSON for diffing; account-scoped when [accountId] is given. */
    fun toJson(accountId: String? = null): JsonObject {
        val fields = LinkedHashMap<String, JsonValue>()
        for (collection in Collection.entries) {
            val records =
                tables
                    .getValue(collection)
                    .values
                    .filter { accountId == null || it.accountId == accountId }
                    .sortedBy { it.id }
            fields[collection.label] = JsonArray(records.map { it.toJson() })
        }
        return JsonObject(fields)
    }

    fun fingerprint(accountId: String? = null): String = Sha256.fingerprint(toJson(accountId))

    /** Referential-integrity scan; returns human-readable problems. */
    fun integrityProblems(): List<String> {
        val problems = ArrayList<String>()

        fun checkRef(
            collection: Collection,
            record: Record,
            field: String,
            target: Collection,
            required: Boolean = true,
        ) {
            val ref = record.string(field)
            if (ref == null) {
                if (required) problems.add("${collection.label}/${record.id}: missing $field")
                return
            }
            if (get(target, record.accountId, ref) == null) {
                problems.add("${collection.label}/${record.id}: $field '$ref' does not resolve")
            }
        }
        for (accountId in tables
            .getValue(Collection.ACCOUNTS)
            .values
            .map { it.accountId }
            .toSet()) {
            list(Collection.VIDEOS, accountId).forEach { checkRef(Collection.VIDEOS, it, "projectId", Collection.PROJECTS) }
            list(Collection.SCENES, accountId).forEach { checkRef(Collection.SCENES, it, "videoId", Collection.VIDEOS) }
            list(Collection.RENDERS, accountId).forEach { checkRef(Collection.RENDERS, it, "videoId", Collection.VIDEOS) }
            list(Collection.PUBLICATIONS, accountId).forEach {
                checkRef(Collection.PUBLICATIONS, it, "videoId", Collection.VIDEOS)
                checkRef(Collection.PUBLICATIONS, it, "channelId", Collection.CHANNELS, required = false)
            }
            list(Collection.PROJECTS, accountId).forEach {
                checkRef(Collection.PROJECTS, it, "templateId", Collection.TEMPLATES, required = false)
            }
        }
        return problems
    }

    /** Seeds a small but realistic factory for demos, recipes and tests. */
    fun seedDemo(nowMs: Long): DemoSeed {
        val account =
            insert(
                Collection.ACCOUNTS,
                "acc_demo",
                jObj("name" to jStr("Hazlo Ahora"), "plan" to jStr("creator"), "locale" to jStr("es-AR")),
                nowMs,
                explicitId = "acc_demo",
            )
        val project =
            insert(
                Collection.PROJECTS,
                account.id,
                jObj(
                    "name" to jStr("Reels anti-procrastinación"),
                    "slug" to jStr("hazlo-ahora"),
                    "description" to jStr("Mini-historias de 45 segundos con una micro-acción al final."),
                    "status" to jStr("active"),
                ),
                nowMs,
                explicitId = "prj_hazlo",
            )
        val video =
            insert(
                Collection.VIDEOS,
                account.id,
                jObj(
                    "projectId" to jStr(project.id),
                    "title" to jStr("La regla de los dos minutos"),
                    "status" to jStr("draft"),
                    "durationMs" to jNum(45_000),
                    "width" to jNum(1080),
                    "height" to jNum(1920),
                    "fps" to jNum(30),
                    "language" to jStr("es-AR"),
                    "presetId" to jStr("pre_neon_night"),
                ),
                nowMs,
                explicitId = "vid_dos_minutos",
            )
        val scenes =
            listOf(
                Triple("Hook", 0L, 5_000L),
                Triple("Problema", 5_000L, 15_000L),
                Triple("Evidencia", 15_000L, 32_000L),
                Triple("Micro-acción", 32_000L, 45_000L),
            ).mapIndexed { index, (name, start, end) ->
                insert(
                    Collection.SCENES,
                    account.id,
                    jObj(
                        "videoId" to jStr(video.id),
                        "name" to jStr(name),
                        "order" to jNum(index),
                        "startMs" to jNum(start),
                        "endMs" to jNum(end),
                        "kind" to jStr("card"),
                    ),
                    nowMs,
                    explicitId = "scn_${index + 1}",
                )
            }
        val preset =
            insert(
                Collection.PRESETS,
                account.id,
                jObj(
                    "name" to jStr("Neon night"),
                    "slug" to jStr("neon-night"),
                    "family" to jStr("background"),
                    "background" to jStr("#0A1128"),
                    "accent" to jStr("#FFC300"),
                ),
                nowMs,
                explicitId = "pre_neon_night",
            )
        val channel =
            insert(
                Collection.CHANNELS,
                account.id,
                jObj(
                    "platform" to jStr("instagram"),
                    "handle" to jStr("hazlo.ahora._"),
                    "status" to jStr("connected"),
                ),
                nowMs,
                explicitId = "chn_instagram",
            )
        return DemoSeed(account.id, project.id, video.id, scenes.map { it.id }, preset.id, channel.id)
    }
}

data class DemoSeed(
    val accountId: String,
    val projectId: String,
    val videoId: String,
    val sceneIds: List<String>,
    val presetId: String,
    val channelId: String,
)

/** Cursor pagination shared by list operations and tools/list. */
object Pagination {
    data class Page<T>(
        val items: List<T>,
        val nextCursor: String?,
        val total: Int,
    )

    /**
     * Offset cursor encoded opaquely (base64 of the offset) so clients treat
     * it as a token, not arithmetic. Deterministic given a stable sort.
     */
    fun <T> paginate(
        items: List<T>,
        cursor: String?,
        limit: Int,
    ): Outcome<Page<T>> {
        require(limit in 1..500) { "limit must be 1..500" }
        val offset =
            if (cursor == null) {
                0
            } else {
                decodeCursor(cursor)
                    ?: return Outcome.err(McpFailure.invalidParams("invalid pagination cursor"))
            }
        if (offset > items.size) {
            return Outcome.err(McpFailure.invalidParams("pagination cursor is past the end of the list"))
        }
        val page = items.drop(offset).take(limit)
        val nextOffset = offset + page.size
        val nextCursor = if (nextOffset < items.size) encodeCursor(nextOffset) else null
        return Outcome.ok(Page(page, nextCursor, items.size))
    }

    fun encodeCursor(offset: Int): String =
        java.util.Base64
            .getUrlEncoder()
            .withoutPadding()
            .encodeToString("offset:$offset".encodeToByteArray())

    fun decodeCursor(cursor: String): Int? =
        try {
            val decoded =
                String(
                    java.util.Base64
                        .getUrlDecoder()
                        .decode(cursor),
                )
            decoded.removePrefix("offset:").toIntOrNull()?.takeIf { decoded.startsWith("offset:") && it >= 0 }
        } catch (e: IllegalArgumentException) {
            null
        }
}

/** Simple full-text-ish search over record fields, ranked deterministically. */
object RecordSearch {
    fun search(
        records: List<Record>,
        query: String,
        fields: List<String>,
        limit: Int = 20,
    ): List<Record> {
        val terms = query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (terms.isEmpty()) return records.take(limit)
        return records
            .map { record -> record to score(record, terms, fields) }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Record, Int>> { it.second }.thenBy { it.first.id })
            .take(limit)
            .map { it.first }
    }

    private fun score(
        record: Record,
        terms: List<String>,
        fields: List<String>,
    ): Int {
        var total = 0
        for (field in fields) {
            val value = record.string(field)?.lowercase() ?: continue
            for (term in terms) {
                total +=
                    when {
                        value == term -> 10
                        value.startsWith(term) -> 5
                        value.contains(term) -> 2
                        else -> 0
                    }
            }
        }
        return total
    }
}

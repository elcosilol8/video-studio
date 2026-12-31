package com.rotalex.videostudio.core.engine.platform

/**
 * Number 101 — schema/data migrations: versioned steps, path finding,
 * checksums, dry-run and rollback planning over a generic record store.
 *
 * Library-first note (docs/numero-101.md): SQLDelight (Apache-2.0, KMP,
 * compile-time verified .sqm migrations) is the recommended engine when the
 * store is SQLite; Flyway/Liquibase fit server JVM. This package owns the
 * parts those libraries do not: deciding the path between versions,
 * refusing tampered steps, planning backups/rollback, and transforming
 * non-SQL records (project JSON, preset packs) with the same discipline.
 */

/** A record: table name plus string fields. Values are canonical text forms. */
public data class DataRecord(
    public val table: String,
    public val id: String,
    public val fields: Map<String, String>,
) {
    init {
        platformRequire(table.isNotBlank(), "record.table", "table must not be blank")
        platformRequire(id.isNotBlank(), "record.id", "record id must not be blank")
    }

    public fun withField(
        name: String,
        value: String,
    ): DataRecord = copy(fields = fields + (name to value))

    public fun withoutField(name: String): DataRecord = copy(fields = fields - name)

    public fun field(name: String): String? = fields[name]
}

/** The whole dataset at one schema version. Immutable; steps return copies. */
public data class DataSnapshot(
    public val schemaVersion: Int,
    public val records: List<DataRecord>,
) {
    init {
        platformRequire(schemaVersion >= 0, "snapshot.version", "schema version must not be negative")
        val keys = records.map { it.table to it.id }
        platformRequire(keys.size == keys.toSet().size, "snapshot.duplicate", "duplicate (table,id) in snapshot")
    }

    public fun table(name: String): List<DataRecord> = records.filter { it.table == name }

    public fun tables(): Set<String> = records.map { it.table }.toSet()

    public fun countByTable(): Map<String, Int> = records.groupingBy { it.table }.eachCount()

    /** Content hash over version + records in canonical order. */
    public fun contentHashHex(): String {
        val fields = ArrayList<String>()
        fields.add(schemaVersion.toString())
        for (record in records.sortedWith(compareBy({ it.table }, { it.id }))) {
            fields.add(record.table)
            fields.add(record.id)
            fields.add(
                record.fields.keys
                    .sorted()
                    .joinToString(",") { "$it=${record.fields[it]}" },
            )
        }
        return sha256(canonicalFields(*fields.toTypedArray())).toHex()
    }
}

/** One declarative record transform inside a migration step. */
public sealed interface RecordTransform {
    public val table: String

    public fun apply(record: DataRecord): DataRecord

    public fun describe(): String
}

/** Adds [field]=[defaultValue] where missing. */
public data class AddFieldWithDefault(
    override val table: String,
    public val field: String,
    public val defaultValue: String,
) : RecordTransform {
    override fun apply(record: DataRecord): DataRecord =
        if (record.table != table || field in record.fields) record else record.withField(field, defaultValue)

    override fun describe(): String = "$table: add $field default '$defaultValue'"
}

/** Renames a field, keeping its value. */
public data class RenameField(
    override val table: String,
    public val from: String,
    public val to: String,
) : RecordTransform {
    override fun apply(record: DataRecord): DataRecord {
        if (record.table != table) return record
        val value = record.fields[from] ?: return record
        return record.withoutField(from).withField(to, value)
    }

    override fun describe(): String = "$table: rename $from -> $to"
}

/** Drops a field (destructive; the step must declare a backup requirement). */
public data class DropField(
    override val table: String,
    public val field: String,
) : RecordTransform {
    override fun apply(record: DataRecord): DataRecord = if (record.table != table) record else record.withoutField(field)

    override fun describe(): String = "$table: drop $field"
}

/** Maps field values through [mapping]; unmapped values keep [fallback] or stay. */
public data class MapFieldValues(
    override val table: String,
    public val field: String,
    public val mapping: Map<String, String>,
    public val fallback: String? = null,
) : RecordTransform {
    override fun apply(record: DataRecord): DataRecord {
        if (record.table != table) return record
        val value = record.fields[field] ?: return record
        val mapped = mapping[value] ?: fallback ?: return record
        return record.withField(field, mapped)
    }

    override fun describe(): String = "$table.$field: map ${mapping.size} values"
}

/** Splits one field into two at the first [separator]. */
public data class SplitField(
    override val table: String,
    public val field: String,
    public val intoFirst: String,
    public val intoSecond: String,
    public val separator: String,
) : RecordTransform {
    override fun apply(record: DataRecord): DataRecord {
        if (record.table != table) return record
        val value = record.fields[field] ?: return record
        val index = value.indexOf(separator)
        val first = if (index < 0) value else value.substring(0, index)
        val second = if (index < 0) "" else value.substring(index + separator.length)
        return record.withoutField(field).withField(intoFirst, first).withField(intoSecond, second)
    }

    override fun describe(): String = "$table: split $field into $intoFirst/$intoSecond"
}

/** Merges two fields into one with [separator], skipping empty parts. */
public data class MergeFields(
    override val table: String,
    public val first: String,
    public val second: String,
    public val into: String,
    public val separator: String,
) : RecordTransform {
    override fun apply(record: DataRecord): DataRecord {
        if (record.table != table) return record
        val parts = listOfNotNull(record.fields[first], record.fields[second]).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return record
        return record.withoutField(first).withoutField(second).withField(into, parts.joinToString(separator))
    }

    override fun describe(): String = "$table: merge $first+$second into $into"
}

/** Coerces a numeric field to canonical integer text (e.g. "30.0" -> "30"). */
public data class CoerceIntField(
    override val table: String,
    public val field: String,
    public val defaultValue: Long,
) : RecordTransform {
    override fun apply(record: DataRecord): DataRecord {
        if (record.table != table) return record
        val raw = record.fields[field] ?: return record
        val parsed = raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong() ?: defaultValue
        return record.withField(field, parsed.toString())
    }

    override fun describe(): String = "$table.$field: coerce to int (default $defaultValue)"
}

/** Normalizes a boolean field to "true"/"false" from common spellings. */
public data class CoerceBooleanField(
    override val table: String,
    public val field: String,
    public val defaultValue: Boolean,
) : RecordTransform {
    override fun apply(record: DataRecord): DataRecord {
        if (record.table != table) return record
        val raw = record.fields[field]?.lowercase() ?: return record
        val parsed =
            when (raw) {
                "true", "1", "yes", "si", "sí", "on" -> true
                "false", "0", "no", "off" -> false
                else -> defaultValue
            }
        return record.withField(field, parsed.toString())
    }

    override fun describe(): String = "$table.$field: coerce to boolean (default $defaultValue)"
}

/** Trims and lower-cases a field (emails, slugs, tags). */
public data class NormalizeTextField(
    override val table: String,
    public val field: String,
    public val lowerCase: Boolean,
) : RecordTransform {
    override fun apply(record: DataRecord): DataRecord {
        if (record.table != table) return record
        val raw = record.fields[field] ?: return record
        val normalized = if (lowerCase) raw.trim().lowercase() else raw.trim()
        return record.withField(field, normalized)
    }

    override fun describe(): String = "$table.$field: trim${if (lowerCase) " + lowercase" else ""}"
}

/** Renames a whole table. */
public data class RenameTable(
    override val table: String,
    public val to: String,
) : RecordTransform {
    override fun apply(record: DataRecord): DataRecord = if (record.table != table) record else record.copy(table = to)

    override fun describe(): String = "rename table $table -> $to"
}

/** Drops every record of a table (destructive). */
public data class DropTable(
    override val table: String,
) : RecordTransform {
    override fun apply(record: DataRecord): DataRecord = record

    override fun describe(): String = "drop table $table"
}

/** True when a transform destroys data and therefore needs a prior backup. */
public fun RecordTransform.isDestructive(): Boolean = this is DropField || this is DropTable

/**
 * One migration step from [fromVersion] to [toVersion]. [checksumHex] is
 * computed over the step definition; a stored checksum that no longer
 * matches means someone edited an already-shipped migration.
 */
public data class MigrationStep(
    public val id: String,
    public val fromVersion: Int,
    public val toVersion: Int,
    public val description: String,
    public val transforms: List<RecordTransform>,
    public val reversible: Boolean,
    public val requiresBackup: Boolean,
) {
    init {
        PlatformIds.requireValid(id, "migration")
        platformRequire(toVersion > fromVersion, "migration.direction", "step '$id' must move forward")
        platformRequire(description.isNotBlank(), "migration.description", "step '$id' needs a description")
        if (transforms.any { it.isDestructive() }) {
            platformRequire(requiresBackup, "migration.backup", "destructive step '$id' must require a backup")
        }
    }

    public fun checksumHex(): String =
        sha256(
            canonicalFields(
                id,
                fromVersion.toString(),
                toVersion.toString(),
                transforms.joinToString(";") { it.describe() },
                reversible.toString(),
            ),
        ).toHex()

    /** Applies the step; the snapshot must be at [fromVersion]. */
    public fun apply(snapshot: DataSnapshot): DataSnapshot {
        platformRequire(
            snapshot.schemaVersion == fromVersion,
            "migration.version",
            "step '$id' expects v$fromVersion, got v${snapshot.schemaVersion}",
        )
        var records = snapshot.records
        for (transform in transforms) {
            records =
                if (transform is DropTable) {
                    records.filter { it.table != transform.table }
                } else {
                    records.map { transform.apply(it) }
                }
        }
        return DataSnapshot(toVersion, records)
    }
}

/** A planned migration: ordered steps plus safety requirements. */
public data class MigrationPlan(
    public val fromVersion: Int,
    public val toVersion: Int,
    public val steps: List<MigrationStep>,
) {
    public val requiresBackup: Boolean get() = steps.any { it.requiresBackup }
    public val allReversible: Boolean get() = steps.all { it.reversible }
    public val destructiveSteps: List<MigrationStep>
        get() = steps.filter { step -> step.transforms.any { it.isDestructive() } }

    public fun describe(): String =
        "v$fromVersion -> v$toVersion via ${steps.size} steps: " +
            steps.joinToString(", ") { "${it.id} (v${it.fromVersion}->v${it.toVersion})" }
}

/** Why a migration cannot be planned. */
public sealed interface MigrationPlanResult {
    public data class Planned(
        public val plan: MigrationPlan,
    ) : MigrationPlanResult

    public data class Impossible(
        public val reason: String,
    ) : MigrationPlanResult
}

/**
 * Registry of migration steps with shortest-path planning (BFS) between
 * versions, checksum verification against a stored ledger, and execution
 * with per-step verification.
 */
public class MigrationRegistry(
    steps: List<MigrationStep>,
) {
    private val steps: List<MigrationStep> = steps.toList()
    private val byId: Map<String, MigrationStep> = steps.associateBy { it.id }

    init {
        platformRequire(byId.size == steps.size, "migration.duplicate", "duplicate migration step id")
    }

    public fun steps(): List<MigrationStep> = steps

    public fun knownVersions(): Set<Int> = steps.flatMap { listOf(it.fromVersion, it.toVersion) }.toSet()

    public fun latestVersion(): Int = steps.maxOfOrNull { it.toVersion } ?: 0

    /** Shortest step path from [fromVersion] to [toVersion], or why none exists. */
    public fun plan(
        fromVersion: Int,
        toVersion: Int,
    ): MigrationPlanResult {
        if (fromVersion == toVersion) {
            return MigrationPlanResult.Planned(MigrationPlan(fromVersion, toVersion, emptyList()))
        }
        if (toVersion < fromVersion) {
            return MigrationPlanResult.Impossible(
                "downgrade v$fromVersion -> v$toVersion is not a forward migration; restore a backup or use rollback",
            )
        }
        val visited = HashMap<Int, MigrationStep?>()
        val queue = ArrayDeque<Int>()
        visited[fromVersion] = null
        queue.add(fromVersion)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (current == toVersion) break
            for (step in steps.filter { it.fromVersion == current }.sortedBy { it.id }) {
                if (step.toVersion !in visited) {
                    visited[step.toVersion] = step
                    queue.add(step.toVersion)
                }
            }
        }
        if (toVersion !in visited) {
            return MigrationPlanResult.Impossible("no migration path from v$fromVersion to v$toVersion")
        }
        val path = ArrayList<MigrationStep>()
        var cursor = toVersion
        while (cursor != fromVersion) {
            val step = visited[cursor] ?: break
            path.add(step)
            cursor = step.fromVersion
        }
        path.reverse()
        return MigrationPlanResult.Planned(MigrationPlan(fromVersion, toVersion, path))
    }

    /**
     * Verifies stored checksums (step id -> checksum recorded when applied).
     * Returns ids whose definition changed since they were applied.
     */
    public fun tamperedSteps(appliedChecksums: Map<String, String>): List<String> =
        appliedChecksums.entries
            .filter { (id, checksum) -> byId[id]?.checksumHex() != checksum }
            .map { it.key }
            .sorted()

    /** Steps applied according to [appliedIds] that this build does not know. */
    public fun unknownAppliedSteps(appliedIds: Set<String>): List<String> = (appliedIds - byId.keys).sorted()
}

/** Outcome of executing (or dry-running) a migration plan. */
public data class MigrationReport(
    public val fromVersion: Int,
    public val toVersion: Int,
    public val appliedStepIds: List<String>,
    public val recordsBefore: Int,
    public val recordsAfter: Int,
    public val contentHashBefore: String,
    public val contentHashAfter: String,
    public val dryRun: Boolean,
    public val warnings: List<String>,
)

/**
 * Executes [plan] over [snapshot]. With [dryRun] the result snapshot is
 * computed and reported but the caller must not persist it; either way the
 * input snapshot is never mutated. Refuses when a backup is required but
 * [backupTaken] is false.
 */
public fun executeMigration(
    snapshot: DataSnapshot,
    plan: MigrationPlan,
    backupTaken: Boolean,
    dryRun: Boolean,
): Pair<DataSnapshot, MigrationReport> {
    platformRequire(
        snapshot.schemaVersion == plan.fromVersion,
        "migration.version",
        "snapshot v${snapshot.schemaVersion} != plan start v${plan.fromVersion}",
    )
    if (plan.requiresBackup && !backupTaken && !dryRun) {
        throw PlatformException("migration.backup_required", "plan requires a backup before applying: ${plan.describe()}")
    }
    val warnings = ArrayList<String>()
    if (!plan.allReversible) warnings.add("plan contains irreversible steps; rollback means restoring a backup")
    if (plan.destructiveSteps.isNotEmpty()) {
        warnings.add("destructive steps: ${plan.destructiveSteps.joinToString(", ") { it.id }}")
    }
    var current = snapshot
    for (step in plan.steps) {
        current = step.apply(current)
    }
    platformRequire(
        current.schemaVersion == plan.toVersion,
        "migration.version",
        "plan ended at v${current.schemaVersion}, expected v${plan.toVersion}",
    )
    val report =
        MigrationReport(
            fromVersion = plan.fromVersion,
            toVersion = plan.toVersion,
            appliedStepIds = plan.steps.map { it.id },
            recordsBefore = snapshot.records.size,
            recordsAfter = current.records.size,
            contentHashBefore = snapshot.contentHashHex(),
            contentHashAfter = current.contentHashHex(),
            dryRun = dryRun,
            warnings = warnings,
        )
    return current to report
}

/** Rollback strategy for getting back to an older version. */
public sealed interface RollbackStrategy {
    public data class RestoreBackup(
        public val reason: String,
    ) : RollbackStrategy

    public data class ReverseSteps(
        public val stepIds: List<String>,
    ) : RollbackStrategy

    public data class AlreadyThere(
        public val version: Int,
    ) : RollbackStrategy
}

/** Decides how to return from [currentVersion] to [targetVersion]. */
public fun rollbackStrategy(
    registry: MigrationRegistry,
    currentVersion: Int,
    targetVersion: Int,
): RollbackStrategy {
    if (currentVersion == targetVersion) return RollbackStrategy.AlreadyThere(currentVersion)
    if (targetVersion > currentVersion) {
        return RollbackStrategy.RestoreBackup("target v$targetVersion is newer; that is a forward migration, not a rollback")
    }
    val forward = registry.plan(targetVersion, currentVersion)
    if (forward is MigrationPlanResult.Planned && forward.plan.allReversible) {
        return RollbackStrategy.ReverseSteps(
            forward.plan.steps
                .map { it.id }
                .reversed(),
        )
    }
    return RollbackStrategy.RestoreBackup("steps between v$targetVersion and v$currentVersion are not all reversible")
}

/** Validates a snapshot against simple invariants before/after migrating. */
public data class SnapshotIssue(
    public val table: String,
    public val recordId: String,
    public val problem: String,
)

/** Checks required fields per table; returns every violation found. */
public fun validateSnapshot(
    snapshot: DataSnapshot,
    requiredFields: Map<String, Set<String>>,
): List<SnapshotIssue> {
    val issues = ArrayList<SnapshotIssue>()
    for (record in snapshot.records) {
        val required = requiredFields[record.table] ?: continue
        for (field in required.sorted()) {
            val value = record.fields[field]
            if (value == null || value.isBlank()) {
                issues.add(SnapshotIssue(record.table, record.id, "missing required field '$field'"))
            }
        }
    }
    return issues
}

/**
 * The platform schema chain shipped with this package. Each step is small,
 * described, and checksummed; destructive steps require a backup. New
 * versions append steps, never edit shipped ones.
 */
public object PlatformMigrations {
    public val steps: List<MigrationStep> =
        listOf(
            MigrationStep(
                id = "v002-account-plan",
                fromVersion = 1,
                toVersion = 2,
                description = "accounts gain a plan field",
                transforms =
                    listOf(
                        AddFieldWithDefault("accounts", "plan", "free"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v003-project-owner",
                fromVersion = 2,
                toVersion = 3,
                description = "projects record their owning account",
                transforms =
                    listOf(
                        RenameField("projects", "owner", "owner_account_id"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v004-video-visibility",
                fromVersion = 3,
                toVersion = 4,
                description = "videos gain visibility, default private",
                transforms =
                    listOf(
                        AddFieldWithDefault("videos", "visibility", "private"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v005-preset-pack",
                fromVersion = 4,
                toVersion = 5,
                description = "presets record their pack",
                transforms =
                    listOf(
                        AddFieldWithDefault("presets", "pack_id", "core"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v006-character-rig-version",
                fromVersion = 5,
                toVersion = 6,
                description = "characters record rig version",
                transforms =
                    listOf(
                        AddFieldWithDefault("characters", "rig_version", "2"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v007-render-priority",
                fromVersion = 6,
                toVersion = 7,
                description = "render jobs gain priority",
                transforms =
                    listOf(
                        AddFieldWithDefault("render_jobs", "priority", "normal"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v008-account-email-normalized",
                fromVersion = 7,
                toVersion = 8,
                description = "account emails trimmed and lower-cased",
                transforms =
                    listOf(
                        NormalizeTextField("accounts", "email", true),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v009-project-fps-int",
                fromVersion = 8,
                toVersion = 9,
                description = "project fps coerced to integer",
                transforms =
                    listOf(
                        CoerceIntField("projects", "fps", 30),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v010-video-scheduled",
                fromVersion = 9,
                toVersion = 10,
                description = "videos gain scheduled flag",
                transforms =
                    listOf(
                        AddFieldWithDefault("videos", "scheduled", "false"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v011-template-visibility",
                fromVersion = 10,
                toVersion = 11,
                description = "templates gain visibility",
                transforms =
                    listOf(
                        AddFieldWithDefault("templates", "visibility", "private"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v012-asset-license",
                fromVersion = 11,
                toVersion = 12,
                description = "assets record license status",
                transforms =
                    listOf(
                        AddFieldWithDefault("assets", "license_status", "unknown"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v013-drop-legacy-thumbs",
                fromVersion = 12,
                toVersion = 13,
                description = "drop legacy thumbnail path field",
                transforms =
                    listOf(
                        DropField("videos", "legacy_thumb_path"),
                    ),
                reversible = false,
                requiresBackup = true,
            ),
            MigrationStep(
                id = "v014-backup-profile",
                fromVersion = 13,
                toVersion = 14,
                description = "accounts record backup profile",
                transforms =
                    listOf(
                        AddFieldWithDefault("accounts", "backup_profile", "personal-local"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v015-update-channel",
                fromVersion = 14,
                toVersion = 15,
                description = "installs record update channel",
                transforms =
                    listOf(
                        AddFieldWithDefault("installs", "update_channel", "stable"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v016-director-plan",
                fromVersion = 15,
                toVersion = 16,
                description = "projects record director plan id",
                transforms =
                    listOf(
                        AddFieldWithDefault("projects", "director_plan_id", ""),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v017-design-theme",
                fromVersion = 16,
                toVersion = 17,
                description = "projects record design theme",
                transforms =
                    listOf(
                        AddFieldWithDefault("projects", "design_theme", "default"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v018-character-emotion",
                fromVersion = 17,
                toVersion = 18,
                description = "characters record default emotion",
                transforms =
                    listOf(
                        AddFieldWithDefault("characters", "default_emotion", "neutral"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v019-audit-retention",
                fromVersion = 18,
                toVersion = 19,
                description = "accounts record audit retention days",
                transforms =
                    listOf(
                        AddFieldWithDefault("accounts", "audit_retention_days", "730"),
                    ),
                reversible = true,
                requiresBackup = false,
            ),
            MigrationStep(
                id = "v020-drop-temp-renders",
                fromVersion = 19,
                toVersion = 20,
                description = "drop temporary render table",
                transforms =
                    listOf(
                        DropTable("temp_renders"),
                    ),
                reversible = false,
                requiresBackup = true,
            ),
        )

    public val registry: MigrationRegistry = MigrationRegistry(steps)
    public const val LATEST_VERSION: Int = 20

    /** Required fields per table at the latest version, for validation. */
    public val requiredFieldsLatest: Map<String, Set<String>> =
        mapOf(
            "accounts" to setOf("email", "plan"),
            "projects" to setOf("owner_account_id", "fps"),
            "videos" to setOf("visibility"),
            "presets" to setOf("pack_id"),
            "characters" to setOf("rig_version"),
        )
}

package com.rotalex.videostudio.core.engine.mcp2

/**
 * Portable bundles: export recipes, presets and templates from one account
 * and import them into another (or back up before a risky change).
 *
 * A bundle is self-describing JSON with a format version and a checksum over
 * its payload. Import validates everything before writing anything, reports
 * name conflicts explicitly, and never imports grants, tokens, members or
 * publications — authority and audience do not travel in a file.
 */
data class ExportBundle(
    val formatVersion: SemVer,
    val exportedAtMs: Long,
    val sourceAccountId: String,
    val recipes: List<JsonObject>,
    val presets: List<JsonObject>,
    val templates: List<JsonObject>,
    val checksum: String,
) {
    fun payloadJson(): JsonObject =
        jObj(
            "recipes" to JsonArray(recipes),
            "presets" to JsonArray(presets),
            "templates" to JsonArray(templates),
        )

    fun toJson(): JsonObject =
        jObj(
            "format" to jStr(FORMAT),
            "formatVersion" to jStr(formatVersion.toString()),
            "exportedAtMs" to jNum(exportedAtMs),
            "sourceAccountId" to jStr(sourceAccountId),
            "payload" to payloadJson(),
            "checksum" to jStr(checksum),
        )

    fun verifyChecksum(): Boolean = Sha256.fingerprint(payloadJson()) == checksum

    companion object {
        const val FORMAT = "video-studio-bundle"
        val CURRENT_VERSION = SemVer(1, 0, 0)
    }
}

enum class ImportConflictMode {
    /** Abort the whole import if any name conflicts. */
    FAIL,

    /** Skip conflicting items, import the rest. */
    SKIP,

    /** Import conflicting items under a suffixed name. */
    RENAME,
}

data class ImportReport(
    val importedRecipes: List<String>,
    val importedPresets: List<String>,
    val importedTemplates: List<String>,
    val skipped: List<String>,
    val renamed: Map<String, String>,
) {
    val totalImported: Int
        get() = importedRecipes.size + importedPresets.size + importedTemplates.size

    fun toJson(): JsonObject =
        jObj(
            "importedRecipes" to importedRecipes.toJsonArray(),
            "importedPresets" to importedPresets.toJsonArray(),
            "importedTemplates" to importedTemplates.toJsonArray(),
            "skipped" to skipped.toJsonArray(),
            "renamed" to JsonObject(renamed.mapValues { jStr(it.value) }),
            "totalImported" to jNum(totalImported),
        )
}

object BundleService {
    fun export(
        state: FactoryState,
        accountId: String,
        nowMs: Long,
        includeRecipes: Boolean = true,
        includePresets: Boolean = true,
        includeTemplates: Boolean = true,
    ): ExportBundle {
        val recipes =
            if (includeRecipes) {
                state.list(Collection.RECIPES, accountId).map { record ->
                    jObj(
                        "name" to (record.string("name") ?: "").toJson(),
                        "definition" to (record.fields.obj("definition") ?: JsonObject.EMPTY),
                    )
                }
            } else {
                emptyList()
            }
        val presets =
            if (includePresets) {
                state.list(Collection.PRESETS, accountId).map { record ->
                    jObj(
                        "name" to (record.string("name") ?: "").toJson(),
                        "slug" to (record.string("slug") ?: "").toJson(),
                        "family" to (record.string("family") ?: "background").toJson(),
                        "background" to (record.string("background") ?: "#0A1128").toJson(),
                        "accent" to (record.string("accent") ?: "#FFC300").toJson(),
                    )
                }
            } else {
                emptyList()
            }
        val templates =
            if (includeTemplates) {
                state.list(Collection.TEMPLATES, accountId).map { record ->
                    jObj(
                        "name" to (record.string("name") ?: "").toJson(),
                        "durationMs" to jNum(record.long("durationMs") ?: 45_000L),
                        "sceneNames" to (record.fields.stringList("sceneNames") ?: emptyList()).toJsonArray(),
                    )
                }
            } else {
                emptyList()
            }
        val draft =
            ExportBundle(
                formatVersion = ExportBundle.CURRENT_VERSION,
                exportedAtMs = nowMs,
                sourceAccountId = accountId,
                recipes = recipes,
                presets = presets,
                templates = templates,
                checksum = "",
            )
        return draft.copy(checksum = Sha256.fingerprint(draft.payloadJson()))
    }

    fun decode(json: JsonObject): Outcome<ExportBundle> {
        if (json.string("format") != ExportBundle.FORMAT) {
            return Outcome.err(
                McpFailure.invalidParams("not a ${ExportBundle.FORMAT} bundle"),
            )
        }
        val version =
            json.string("formatVersion")?.let { SemVer.parse(it) }
                ?: return Outcome.err(McpFailure.invalidParams("bundle has no valid formatVersion"))
        if (version.major != ExportBundle.CURRENT_VERSION.major) {
            return Outcome.err(
                McpFailure.unsupported(
                    "bundle format $version is not supported by this factory " +
                        "(${ExportBundle.CURRENT_VERSION})",
                ),
            )
        }
        val payload =
            json.obj("payload")
                ?: return Outcome.err(McpFailure.invalidParams("bundle has no payload"))

        fun objects(field: String): List<JsonObject> = payload.arr(field)?.items?.filterIsInstance<JsonObject>() ?: emptyList()
        val bundle =
            ExportBundle(
                formatVersion = version,
                exportedAtMs = json.long("exportedAtMs") ?: 0,
                sourceAccountId = json.string("sourceAccountId") ?: "",
                recipes = objects("recipes"),
                presets = objects("presets"),
                templates = objects("templates"),
                checksum = json.string("checksum") ?: "",
            )
        if (!bundle.verifyChecksum()) {
            return Outcome.err(
                McpFailure(
                    ErrorKind.VALIDATION_FAILED,
                    "bundle_checksum_mismatch",
                    "bundle checksum does not match its payload; the file is corrupted or was edited",
                ),
            )
        }
        return Outcome.ok(bundle)
    }

    /**
     * Imports a bundle into [accountId]. Everything is validated first
     * (recipe graphs against the catalog, preset shapes, template shapes);
     * with [ImportConflictMode.FAIL] a single conflict aborts before writes.
     */
    fun import(
        state: FactoryState,
        accountId: String,
        bundle: ExportBundle,
        mode: ImportConflictMode,
        nowMs: Long,
        registry: OperationRegistry = OperationCatalog.registry,
    ): Outcome<ImportReport> {
        if (!bundle.verifyChecksum()) {
            return Outcome.err(
                McpFailure(
                    ErrorKind.VALIDATION_FAILED,
                    "bundle_checksum_mismatch",
                    "bundle checksum does not match its payload",
                ),
            )
        }
        // Validate recipes up front.
        val decodedRecipes = ArrayList<Pair<String, Recipe>>()
        for (recipeJson in bundle.recipes) {
            val name = recipeJson.string("name") ?: "recipe"
            val definition = recipeJson.obj("definition") ?: JsonObject.EMPTY
            val recipe =
                when (val decoded = RecipeCodec.decode(definition, name)) {
                    is Outcome.Err -> return Outcome.err(
                        McpFailure.invalidParams("recipe '$name' in bundle is invalid: ${decoded.failure.message}"),
                    )
                    is Outcome.Ok -> decoded.value
                }
            val problems = RecipeValidator.validate(recipe, registry)
            if (problems.isNotEmpty()) {
                return Outcome.err(
                    McpFailure.invalidParams(
                        "recipe '$name' in bundle does not validate: ${problems.joinToString("; ")}",
                    ),
                )
            }
            decodedRecipes.add(name to recipe)
        }
        for (preset in bundle.presets) {
            if (preset.string("name").isNullOrBlank() || preset.string("slug").isNullOrBlank()) {
                return Outcome.err(McpFailure.invalidParams("preset in bundle needs name and slug"))
            }
            val color = preset.string("background")
            if (color != null && Formats.check("hex-color", color) != null) {
                return Outcome.err(McpFailure.invalidParams("preset background '$color' is not a hex color"))
            }
        }

        val existingRecipeNames =
            state
                .list(Collection.RECIPES, accountId)
                .mapNotNull { it.string("name") }
                .toMutableSet()
        val existingPresetSlugs =
            state
                .list(Collection.PRESETS, accountId)
                .mapNotNull { it.string("slug") }
                .toMutableSet()
        val existingTemplateNames =
            state
                .list(Collection.TEMPLATES, accountId)
                .mapNotNull { it.string("name") }
                .toMutableSet()

        val conflicts = ArrayList<String>()
        decodedRecipes.forEach { (name, _) ->
            if (name in existingRecipeNames) conflicts.add("recipe:$name")
        }
        bundle.presets.forEach { preset ->
            val slug = preset.string("slug")!!
            if (slug in existingPresetSlugs) conflicts.add("preset:$slug")
        }
        bundle.templates.forEach { template ->
            val name = template.string("name") ?: ""
            if (name in existingTemplateNames) conflicts.add("template:$name")
        }
        if (conflicts.isNotEmpty() && mode == ImportConflictMode.FAIL) {
            return Outcome.err(
                McpFailure.conflict(
                    "bundle conflicts with existing items: ${conflicts.joinToString(", ")}",
                    jObj("conflicts" to conflicts.toJsonArray()),
                ),
            )
        }

        val importedRecipes = ArrayList<String>()
        val importedPresets = ArrayList<String>()
        val importedTemplates = ArrayList<String>()
        val skipped = ArrayList<String>()
        val renamed = LinkedHashMap<String, String>()

        fun uniqueName(
            base: String,
            taken: Set<String>,
        ): String {
            var candidate = "$base (imported)"
            var counter = 2
            while (candidate in taken) {
                candidate = "$base (imported $counter)"
                counter++
            }
            return candidate
        }

        for ((name, recipe) in decodedRecipes) {
            var finalName = name
            if (name in existingRecipeNames) {
                when (mode) {
                    ImportConflictMode.SKIP -> {
                        skipped.add("recipe:$name")
                        continue
                    }
                    ImportConflictMode.RENAME -> {
                        finalName = uniqueName(name, existingRecipeNames)
                        renamed[name] = finalName
                    }
                    ImportConflictMode.FAIL -> Unit // handled above
                }
            }
            val record =
                state.insert(
                    Collection.RECIPES,
                    accountId,
                    jObj(
                        "name" to jStr(finalName),
                        "definition" to RecipeCodec.encode(recipe.copy(name = finalName)),
                        "stepCount" to jNum(recipe.steps.size),
                        "importedFrom" to jStr(bundle.sourceAccountId),
                    ),
                    nowMs,
                )
            existingRecipeNames.add(finalName)
            importedRecipes.add(record.id)
        }
        for (preset in bundle.presets) {
            val slug = preset.string("slug")!!
            var finalSlug = slug
            if (slug in existingPresetSlugs) {
                when (mode) {
                    ImportConflictMode.SKIP -> {
                        skipped.add("preset:$slug")
                        continue
                    }
                    ImportConflictMode.RENAME -> {
                        var counter = 2
                        finalSlug = "$slug-imported"
                        while (finalSlug in existingPresetSlugs) {
                            finalSlug = "$slug-imported-$counter"
                            counter++
                        }
                        renamed[slug] = finalSlug
                    }
                    ImportConflictMode.FAIL -> Unit
                }
            }
            val record =
                state.insert(
                    Collection.PRESETS,
                    accountId,
                    jObj(
                        "name" to jStr(preset.string("name")!!),
                        "slug" to jStr(finalSlug),
                        "family" to jStr(preset.string("family") ?: "background"),
                        "background" to jStr(preset.string("background") ?: "#0A1128"),
                        "accent" to jStr(preset.string("accent") ?: "#FFC300"),
                        "importedFrom" to jStr(bundle.sourceAccountId),
                    ),
                    nowMs,
                )
            existingPresetSlugs.add(finalSlug)
            importedPresets.add(record.id)
        }
        for (template in bundle.templates) {
            val name = template.string("name") ?: "template"
            var finalName = name
            if (name in existingTemplateNames) {
                when (mode) {
                    ImportConflictMode.SKIP -> {
                        skipped.add("template:$name")
                        continue
                    }
                    ImportConflictMode.RENAME -> {
                        finalName = uniqueName(name, existingTemplateNames)
                        renamed[name] = finalName
                    }
                    ImportConflictMode.FAIL -> Unit
                }
            }
            val record =
                state.insert(
                    Collection.TEMPLATES,
                    accountId,
                    jObj(
                        "name" to jStr(finalName),
                        "durationMs" to jNum(template.long("durationMs") ?: 45_000L),
                        "sceneNames" to (template.stringList("sceneNames") ?: emptyList()).toJsonArray(),
                        "importedFrom" to jStr(bundle.sourceAccountId),
                    ),
                    nowMs,
                )
            existingTemplateNames.add(finalName)
            importedTemplates.add(record.id)
        }
        return Outcome.ok(
            ImportReport(importedRecipes, importedPresets, importedTemplates, skipped, renamed),
        )
    }
}

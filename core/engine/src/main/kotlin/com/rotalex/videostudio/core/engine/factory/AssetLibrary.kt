package com.rotalex.videostudio.core.engine.factory

/** License compliance and organization over the account asset library. */
object AssetLibrary {
    enum class LicenseClass { OWNED, PUBLIC_DOMAIN, ATTRIBUTION, RESTRICTED, UNKNOWN }

    fun classifyLicense(license: String): LicenseClass {
        val normalized = license.trim().uppercase()
        return when {
            normalized in setOf("OWNED", "PROPIA", "PROPIO") -> LicenseClass.OWNED
            normalized.startsWith("CC0") ||
                normalized == "PUBLIC DOMAIN" ||
                normalized == "DOMINIO PÚBLICO" -> LicenseClass.PUBLIC_DOMAIN
            normalized.contains("NC") ||
                normalized.contains("ND") ||
                normalized.contains("EDITORIAL") -> LicenseClass.RESTRICTED
            normalized.startsWith("CC BY") -> LicenseClass.ATTRIBUTION
            normalized.isBlank() -> LicenseClass.UNKNOWN
            else -> LicenseClass.UNKNOWN
        }
    }

    data class LicenseReport(
        val total: Int,
        val byClass: Map<LicenseClass, Int>,
        val missingAttribution: List<CatalogAsset>,
        val restrictedForCommercial: List<CatalogAsset>,
        val unknownLicense: List<CatalogAsset>,
    ) {
        val isClean: Boolean
            get() = missingAttribution.isEmpty() && unknownLicense.isEmpty()

        fun describe(): String =
            "$total assets, ${missingAttribution.size} missing attribution, " +
                "${restrictedForCommercial.size} restricted, " +
                "${unknownLicense.size} unknown license"
    }

    fun licenseReport(assets: List<CatalogAsset>): LicenseReport =
        LicenseReport(
            total = assets.size,
            byClass =
                assets
                    .groupingBy { classifyLicense(it.license) }
                    .eachCount(),
            missingAttribution = assets.filter { it.needsAttribution() },
            restrictedForCommercial =
                assets.filter {
                    classifyLicense(it.license) == LicenseClass.RESTRICTED
                },
            unknownLicense =
                assets.filter {
                    classifyLicense(it.license) == LicenseClass.UNKNOWN
                },
        )

    /** Credits file content for a video, from the assets it uses. */
    fun creditsMarkdown(
        videoTitle: String,
        assets: List<CatalogAsset>,
    ): String =
        buildString {
            appendLine("# Créditos — $videoTitle")
            appendLine()
            val needingCredit =
                assets.filter {
                    classifyLicense(it.license) == LicenseClass.ATTRIBUTION ||
                        it.attribution != null
                }
            if (needingCredit.isEmpty()) {
                appendLine("Sin material de terceros que requiera atribución.")
            } else {
                for (asset in needingCredit.sortedBy { it.name }) {
                    appendLine(
                        "- ${asset.name}: ${asset.attribution ?: "autor no registrado"}" +
                            " (${asset.license})",
                    )
                }
            }
        }

    data class FontAsset(
        val asset: CatalogAsset,
        val family: String,
        val weight: Int,
        val italic: Boolean,
    )

    /** Parses "Inter-BoldItalic.ttf" style names into family/weight/style. */
    fun parseFont(asset: CatalogAsset): FontAsset? {
        if (asset.kind != AssetKind.FONT) return null
        val base = asset.name.substringBeforeLast('.')
        val parts = base.split('-', '_', ' ').filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        val styleToken = parts.last().lowercase()
        val weight =
            when {
                "thin" in styleToken -> 100
                "light" in styleToken -> 300
                "medium" in styleToken -> 500
                "semibold" in styleToken || "demibold" in styleToken -> 600
                "extrabold" in styleToken -> 800
                "bold" in styleToken -> 700
                "black" in styleToken || "heavy" in styleToken -> 900
                else -> 400
            }
        val familyParts =
            if (parts.size > 1 &&
                styleToken.any { it.isLetter() } &&
                listOf(
                    "thin",
                    "light",
                    "regular",
                    "medium",
                    "semibold",
                    "bold",
                    "extrabold",
                    "black",
                    "italic",
                ).any { it in styleToken }
            ) {
                parts.dropLast(1)
            } else {
                parts
            }
        return FontAsset(
            asset = asset,
            family = familyParts.joinToString(" "),
            weight = weight,
            italic = "italic" in styleToken || "oblique" in styleToken,
        )
    }

    fun fontFamilies(assets: List<CatalogAsset>): Map<String, List<FontAsset>> =
        assets
            .mapNotNull { parseFont(it) }
            .groupBy { it.family }
            .mapValues { (_, fonts) -> fonts.sortedBy { it.weight } }

    /** Assets not referenced by any video/template, safe cleanup candidates. */
    fun unreferenced(
        assets: List<CatalogAsset>,
        referencedAssetIds: Set<String>,
        nowEpochSec: Long,
        minAgeDays: Long = 30,
    ): List<CatalogAsset> =
        assets
            .filter { it.id !in referencedAssetIds }
            .filter {
                nowEpochSec - it.createdAtEpochSec > minAgeDays * 86_400L
            }.sortedByDescending { it.sizeBytes }
}

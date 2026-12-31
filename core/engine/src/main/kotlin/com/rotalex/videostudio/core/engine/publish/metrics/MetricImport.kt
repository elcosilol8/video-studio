package com.rotalex.videostudio.core.engine.publish.metrics

import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import com.rotalex.videostudio.core.engine.publish.reporting.Csv
import com.rotalex.videostudio.core.engine.publish.reporting.JsonParser
import com.rotalex.videostudio.core.engine.publish.reporting.asDouble
import com.rotalex.videostudio.core.engine.publish.reporting.asList
import com.rotalex.videostudio.core.engine.publish.reporting.asString
import com.rotalex.videostudio.core.engine.publish.reporting.objField

/**
 * Import of platform analytics exports. Creators download CSV/JSON from each
 * platform's studio; column names differ per platform and locale, so import
 * maps known aliases onto catalog metric ids and reports every column it
 * could not map instead of silently dropping data.
 */

data class ImportResult(
    val snapshots: List<MetricSnapshot>,
    val unmappedColumns: List<String>,
    val skippedRows: Int,
    val warnings: List<String>,
)

object MetricImport {
    /** Column aliases per metric id, English and Spanish studio exports. */
    val columnAliases: Map<String, List<String>> =
        mapOf(
            "views" to listOf("views", "video views", "vistas", "visualizaciones", "plays", "reproducciones"),
            "likes" to listOf("likes", "me gusta", "like count"),
            "comments" to listOf("comments", "comentarios", "comment count"),
            "shares" to listOf("shares", "compartidos", "share count", "sends", "enviados"),
            "saves" to listOf("saves", "guardados", "bookmarks", "save count"),
            "follows" to listOf("follows", "seguidores nuevos", "new followers", "subscribers gained"),
            "profile_visits" to listOf("profile visits", "visitas al perfil", "profile views"),
            "reach" to listOf("reach", "alcance", "accounts reached", "cuentas alcanzadas"),
            "impressions" to listOf("impressions", "impresiones"),
            "watch_time_seconds" to listOf("watch time (seconds)", "tiempo de visualización (segundos)", "total watch time"),
            "average_view_duration_seconds" to listOf("average view duration", "duración media de visualización", "avg. view duration"),
            "completion_rate" to listOf("completion rate", "tasa de finalización", "watched full video %"),
            "engagement_rate" to listOf("engagement rate", "tasa de interacción"),
            "link_clicks" to listOf("link clicks", "clics en el enlace"),
            "non_follower_view_share" to listOf("non-follower %", "no seguidores %", "non-followers"),
        )

    private val identityColumns =
        mapOf(
            "post_id" to listOf("post id", "video id", "id", "content id", "id del video"),
            "observed_at" to listOf("date", "fecha", "observed at", "timestamp", "day"),
            "video_id" to listOf("factory video id", "video", "title", "título"),
        )

    /**
     * Imports a CSV export. Required identity: a post id column and a date
     * column (epoch seconds or ISO date). Percent values ("12.3%") and
     * thousands separators are normalised; ratio metrics given as percents
     * are converted to fractions.
     */
    fun importCsv(
        content: String,
        platform: Platform,
        accountId: String,
        defaultObservedAtEpochSecond: Long? = null,
    ): ImportResult {
        val rows = Csv.parse(content)
        if (rows.size < 2) {
            return ImportResult(emptyList(), emptyList(), 0, listOf("export has no data rows"))
        }
        val header = rows.first().map { it.trim().lowercase() }
        val columnMetric = mutableMapOf<Int, String>()
        val columnIdentity = mutableMapOf<Int, String>()
        val unmapped = mutableListOf<String>()
        for ((index, column) in header.withIndex()) {
            val metric =
                columnAliases.entries
                    .firstOrNull { entry ->
                        column in entry.value || column == entry.key
                    }?.key
            val identity =
                identityColumns.entries
                    .firstOrNull { entry ->
                        column in entry.value || column == entry.key
                    }?.key
            when {
                metric != null -> columnMetric[index] = metric
                identity != null -> columnIdentity[index] = identity
                else -> unmapped += rows.first()[index]
            }
        }
        val warnings = mutableListOf<String>()
        val snapshots = mutableListOf<MetricSnapshot>()
        var skipped = 0
        for (row in rows.drop(1)) {
            val identity =
                columnIdentity.entries.associate { (index, name) ->
                    name to row.getOrElse(index) { "" }.trim()
                }
            val postId = identity["post_id"].orEmpty()
            if (postId.isBlank()) {
                skipped++
                continue
            }
            val observedAt =
                parseObservedAt(identity["observed_at"])
                    ?: defaultObservedAtEpochSecond
            if (observedAt == null) {
                skipped++
                warnings += "row for $postId has no usable date"
                continue
            }
            val values = mutableMapOf<String, Double>()
            for ((index, metricId) in columnMetric) {
                val raw = row.getOrElse(index) { "" }
                val parsed = parseNumber(raw) ?: continue
                values[metricId] = normaliseValue(metricId, raw, parsed)
            }
            if (values.isEmpty()) {
                skipped++
                continue
            }
            snapshots +=
                MetricSnapshot(
                    platform = platform,
                    remotePostId = postId,
                    videoId = identity["video_id"]?.ifBlank { postId } ?: postId,
                    accountId = accountId,
                    observedAtEpochSecond = observedAt,
                    values = values,
                )
        }
        return ImportResult(snapshots, unmapped.distinct(), skipped, warnings)
    }

    /** Imports the factory's own JSON snapshot format (array of objects). */
    fun importJson(content: String): ImportResult {
        val parsed =
            JsonParser.parse(content)
                ?: return ImportResult(emptyList(), emptyList(), 0, listOf("invalid JSON"))
        val items = parsed.asList()
        val snapshots = mutableListOf<MetricSnapshot>()
        var skipped = 0
        for (item in items) {
            val platform =
                item
                    .objField("platform")
                    ?.asString()
                    ?.let { Platform.fromId(it) }
            val postId = item.objField("remote_post_id")?.asString()
            val observedAt = item.objField("observed_at")?.asDouble()?.toLong()
            if (platform == null || postId == null || observedAt == null) {
                skipped++
                continue
            }
            val metricsObject = item.objField("metrics")
            val values = mutableMapOf<String, Double>()
            if (metricsObject is com.rotalex.videostudio.core.engine.publish.reporting.JsonValue.Obj) {
                for ((metricId, value) in metricsObject.fields) {
                    val number = value.asDouble() ?: continue
                    if (MetricCatalog.of(metricId) != null) values[metricId] = number
                }
            }
            snapshots +=
                MetricSnapshot(
                    platform = platform,
                    remotePostId = postId,
                    videoId = item.objField("video_id")?.asString() ?: postId,
                    accountId = item.objField("account_id")?.asString() ?: "",
                    observedAtEpochSecond = observedAt,
                    values = values,
                )
        }
        return ImportResult(snapshots, emptyList(), skipped, emptyList())
    }

    /** Parses numbers with thousands separators, decimal commas and %. */
    fun parseNumber(raw: String): Double? {
        var text = raw.trim().removeSuffix("%").trim()
        if (text.isEmpty() || text == "-" || text == "—") return null
        // "1.234,5" (es) and "1,234.5" (en) both appear in studio exports.
        text =
            when {
                text.contains('.') && text.contains(',') && text.lastIndexOf(',') > text.lastIndexOf('.') ->
                    text.replace(".", "").replace(',', '.')
                text.contains(',') && !text.contains('.') -> {
                    val parts = text.split(',')
                    if (parts.last().length == 3 && parts.size > 1) {
                        text.replace(",", "")
                    } else {
                        text.replace(',', '.')
                    }
                }
                text.contains('.') && !text.contains(',') -> {
                    // "5.400" / "1.234.567" (es thousands) vs "45.5" / "0.123" (decimal).
                    val parts = text.split('.')
                    val thousands =
                        parts.size > 1 &&
                            parts.first().isNotEmpty() &&
                            parts.first() != "0" &&
                            parts.drop(1).all { it.length == 3 }
                    if (thousands) text.replace(".", "") else text
                }
                else -> text.replace(",", "")
            }
        val multiplier =
            when {
                text.endsWith("k", ignoreCase = true) -> 1_000.0
                text.endsWith("m", ignoreCase = true) -> 1_000_000.0
                else -> 1.0
            }
        val numeric = text.trimEnd('k', 'K', 'm', 'M').toDoubleOrNull() ?: return null
        return numeric * multiplier
    }

    private fun normaliseValue(
        metricId: String,
        raw: String,
        parsed: Double,
    ): Double {
        val definition = MetricCatalog.of(metricId) ?: return parsed
        return if (definition.unit == MetricUnit.RATIO && raw.trim().endsWith("%")) {
            parsed / 100.0
        } else {
            parsed
        }
    }

    private fun parseObservedAt(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        raw.toLongOrNull()?.let { return it }
        com.rotalex.videostudio.core.engine.publish.core
            .parseIsoInstant(raw)
            ?.let { return it }
        val date =
            com.rotalex.videostudio.core.engine.publish.core.CivilDate
                .parse(raw)
                ?: return null
        return date.epochDay * 86400
    }
}

package com.rotalex.videostudio.core.engine.publish.metrics

import com.rotalex.videostudio.core.engine.publish.calendar.ContentPillar
import com.rotalex.videostudio.core.engine.publish.calendar.PillarRotation
import com.rotalex.videostudio.core.engine.publish.calendar.PlannedPost
import com.rotalex.videostudio.core.engine.publish.calendar.SeasonalCalendar
import com.rotalex.videostudio.core.engine.publish.calendar.SeriesPlan
import com.rotalex.videostudio.core.engine.publish.calendar.SeriesPlanner
import com.rotalex.videostudio.core.engine.publish.captions.CaptionDraft
import com.rotalex.videostudio.core.engine.publish.captions.CaptionQualityScorer
import com.rotalex.videostudio.core.engine.publish.captions.HookScorer
import com.rotalex.videostudio.core.engine.publish.core.CivilDate
import com.rotalex.videostudio.core.engine.publish.decision.AccountGoal
import com.rotalex.videostudio.core.engine.publish.decision.Forecaster
import com.rotalex.videostudio.core.engine.publish.decision.FormatPlaybooks
import com.rotalex.videostudio.core.engine.publish.decision.GoalTracker
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MetricImportBenchmarkTest {
    @Test
    fun `csv import maps english and spanish columns`() {
        val csv =
            """
            Video ID,Date,Views,Likes,Shares,Completion Rate,Unknown Column
            post-1,2026-12-30,12000,800,60,45.5%,x
            post-2,2026-12-30,3000,120,10,30.0%,y
            """.trimIndent()
        val result = MetricImport.importCsv(csv, Platform.INSTAGRAM_REELS, "acc-1")
        assertEquals(2, result.snapshots.size)
        assertEquals(listOf("Unknown Column"), result.unmappedColumns)
        val first = result.snapshots.first()
        assertEquals(12000.0, first.value("views"))
        assertEquals(0.455, first.value("completion_rate")!!, 1e-9)
        assertEquals(CivilDate(2026, 12, 30).epochDay * 86400, first.observedAtEpochSecond)
    }

    @Test
    fun `csv import handles locale numbers`() {
        assertEquals(1234.5, MetricImport.parseNumber("1.234,5"))
        assertEquals(1234.5, MetricImport.parseNumber("1,234.5"))
        assertEquals(12000.0, MetricImport.parseNumber("12k"))
        assertEquals(45.5, MetricImport.parseNumber("45.5%"))
        assertNull(MetricImport.parseNumber("-"))
        assertNull(MetricImport.parseNumber(""))
        val spanish =
            """
            ID del video,Fecha,Vistas,Me gusta,Guardados
            post-9,2026-12-30,"5.400",320,45
            """.trimIndent()
        val result = MetricImport.importCsv(spanish, Platform.TIKTOK, "acc")
        assertEquals(5400.0, result.snapshots.first().value("views"))
        assertEquals(45.0, result.snapshots.first().value("saves"))
    }

    @Test
    fun `csv import skips rows without identity`() {
        val csv =
            """
            Video ID,Date,Views
            ,2026-12-30,100
            post-1,,200
            post-2,2026-12-30,300
            """.trimIndent()
        val result = MetricImport.importCsv(csv, Platform.TIKTOK, "acc")
        assertEquals(1, result.snapshots.size)
        assertEquals(2, result.skippedRows)
        val withDefault =
            MetricImport.importCsv(
                csv,
                Platform.TIKTOK,
                "acc",
                defaultObservedAtEpochSecond = 999,
            )
        assertEquals(2, withDefault.snapshots.size)
    }

    @Test
    fun `json import round trips factory format`() {
        val json =
            """
            [
              {"platform":"instagram_reels","remote_post_id":"p1","video_id":"v1",
               "account_id":"acc","observed_at":1800000000,
               "metrics":{"views":5000,"likes":300,"bogus_metric":1}},
              {"platform":"nope","remote_post_id":"p2","observed_at":1,"metrics":{}}
            ]
            """.trimIndent()
        val result = MetricImport.importJson(json)
        assertEquals(1, result.snapshots.size)
        assertEquals(1, result.skippedRows)
        assertEquals(5000.0, result.snapshots.first().value("views"))
        assertNull(result.snapshots.first().value("bogus_metric"))
        assertTrue(MetricImport.importJson("not json").warnings.isNotEmpty())
    }

    @Test
    fun `benchmark bands contextualise values`() {
        val band = Benchmarks.band("completion_rate")!!
        assertEquals("top quartile", band.quartileLabel(0.7))
        assertEquals("bottom quartile", band.quartileLabel(0.1))
        assertTrue(band.percentileOf(0.4) in 49.0..51.0)
        assertTrue(band.percentileOf(0.9) > 75.0)
        val aggregate =
            MetricAggregate(
                "acc",
                mapOf("views" to 5000.0, "completion_rate" to 0.7, "share_rate" to 0.0005),
                snapshotCount = 10,
            )
        val scores = Benchmarks.score(aggregate, followers = 10000)
        assertEquals("completion_rate", scores.first().metricId)
        assertEquals("share_rate", Benchmarks.weakest(aggregate, 10000)?.metricId)
        assertEquals(AccountTier.SEED, AccountTier.of(500))
        assertEquals(AccountTier.ESTABLISHED, AccountTier.of(50000))
        assertEquals(AccountTier.MEGA, AccountTier.of(5_000_000))
    }

    @Test
    fun `series validation catches missing duplicate and spacing`() {
        val plan = SeriesPlan("s1", "Serie", totalParts = 3, platforms = setOf(Platform.TIKTOK))
        val day = 86400L
        val posts =
            listOf(
                PlannedPost("p1", "acc", "v1", setOf(Platform.TIKTOK), 0, seriesId = "s1", seriesPart = 1),
                PlannedPost("p2", "acc", "v2", setOf(Platform.TIKTOK), 3600, seriesId = "s1", seriesPart = 2),
                PlannedPost("p2b", "acc", "v2", setOf(Platform.TIKTOK), day, seriesId = "s1", seriesPart = 2),
            )
        val codes = SeriesPlanner.validate(plan, posts).map { it.code }
        assertTrue("series.part.missing" in codes, codes.toString())
        assertTrue("series.part.duplicate" in codes)
        assertTrue("series.gap.short" in codes)
        assertEquals(3, SeriesPlanner.nextPartToProduce(plan, setOf(1, 2)))
        assertNull(SeriesPlanner.nextPartToProduce(plan, setOf(1, 2, 3)))
        assertEquals(2.0 / 3, SeriesPlanner.completionRatio(plan, setOf(1, 2)), 1e-9)
    }

    @Test
    fun `pillar rotation balances shares without repeats`() {
        val pillars =
            listOf(
                ContentPillar("habitos", "Hábitos", 0.5),
                ContentPillar("foco", "Foco", 0.3),
                ContentPillar("descanso", "Descanso", 0.2),
            )
        val planned = PillarRotation.planAhead(pillars, emptyList(), 14)
        assertEquals(14, planned.size)
        for ((a, b) in planned.zipWithNext()) {
            assertTrue(a.id != b.id, "pillar repeated: ${a.id}")
        }
        val counts = planned.groupingBy { it.id }.eachCount()
        assertTrue((counts["habitos"] ?: 0) >= (counts["descanso"] ?: 0))
        val deviations = PillarRotation.deviations(pillars, planned.map { it.id })
        assertTrue(deviations.values.all { kotlin.math.abs(it) < 0.2 }, deviations.toString())
    }

    @Test
    fun `seasonal themes activate with lead time`() {
        val christmas = SeasonalCalendar.defaultThemes.first { it.id == "christmas" }
        assertTrue(christmas.isActiveOn(CivilDate(2026, 12, 20)))
        assertTrue(christmas.isActiveOn(CivilDate(2026, 11, 15)))
        assertFalse(christmas.isActiveOn(CivilDate(2026, 6, 15)))
        val active = SeasonalCalendar.activeThemes(CivilDate(2026, 12, 28))
        assertTrue(active.any { it.id == "year-review" })
    }

    @Test
    fun `hook scorer rewards specificity and punishes greetings`() {
        val strong = HookScorer.score("3 errores que arruinan tu foco en 10 minutos")
        val weak = HookScorer.score("Hola, en este video les voy a contar algo increíble")
        assertTrue(strong.total > weak.total, "${strong.total} vs ${weak.total}")
        assertTrue(weak.suggestions.isNotEmpty())
        val ranked = HookScorer.rank(listOf(weak.let { "Hola a todos" }, "¿Por qué postergás?"))
        assertEquals("¿Por qué postergás?", ranked.first().first)
    }

    @Test
    fun `caption quality combines components`() {
        val good =
            CaptionDraft(
                hook = "3 formas de empezar sin fuerza de voluntad",
                body = "La primera es achicar la tarea. La segunda es preparar el entorno.",
                callToAction = "Guardalo para hoy",
                hashtags = listOf("#habitos"),
            )
        val poor = CaptionDraft(hook = "Hola")
        assertTrue(
            CaptionQualityScorer.score(good).total > CaptionQualityScorer.score(poor).total,
        )
        assertTrue(CaptionQualityScorer.score(poor).suggestions.isNotEmpty())
    }

    @Test
    fun `forecast projects growth with widening band`() {
        val daily = (0 until 30).map { 1000.0 * Math.pow(1.02, it.toDouble()) }
        val forecast = Forecaster.forecast("views", daily, listOf(7, 30))
        assertTrue(forecast.isGrowing)
        assertTrue(forecast.dailyGrowthRate in 0.015..0.025)
        val week = forecast.points.first { it.daysAhead == 7 }
        val month = forecast.points.first { it.daysAhead == 30 }
        assertTrue(month.projected > week.projected)
        assertTrue(month.highBand - month.lowBand >= week.highBand - week.lowBand)
        val days = Forecaster.daysToTarget(forecast, daily.last() * 2)
        assertTrue(days != null && days in 30..40, "days=$days")
        val flat = Forecaster.forecast("views", List(30) { 1000.0 })
        assertNull(Forecaster.daysToTarget(flat, 2000.0))
    }

    @Test
    fun `goal tracker computes pace and projection`() {
        val start = 1_800_000_000L
        val goal =
            AccountGoal(
                id = "g1",
                metricId = "followers",
                targetValue = 10000.0,
                deadlineEpochSecond = start + 100 * 86400,
                startedAtEpochSecond = start,
                startValue = 0.0,
            )
        val ahead = GoalTracker.progress(goal, currentValue = 6000.0, nowEpochSecond = start + 50 * 86400)
        assertEquals(0.6, ahead.progressRatio, 1e-9)
        assertTrue(ahead.paceRatio > 1.0)
        assertTrue(ahead.onTrack)
        val behind = GoalTracker.progress(goal, currentValue = 1000.0, nowEpochSecond = start + 50 * 86400)
        assertFalse(behind.onTrack)
        assertTrue(behind.projectedValueAtDeadline < 10000.0)
    }

    @Test
    fun `format playbooks rotate without immediate repeats`() {
        val rotation =
            FormatPlaybooks.rotation(
                preferredIds = listOf("mini-story", "listicle", "mistake"),
                count = 9,
                minGap = 2,
            )
        assertEquals(9, rotation.size)
        for (index in 2 until rotation.size) {
            assertTrue(rotation[index].id != rotation[index - 1].id)
            assertTrue(rotation[index].id != rotation[index - 2].id)
        }
        assertTrue(FormatPlaybooks.fittingDuration(35).all { it.targetDurationSeconds <= 35 })
        assertEquals("Mini historia", FormatPlaybooks.of("mini-story")?.name)
        assertNull(FormatPlaybooks.of("nope"))
    }
}

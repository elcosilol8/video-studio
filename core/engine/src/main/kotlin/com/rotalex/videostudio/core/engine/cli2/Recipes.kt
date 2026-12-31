package com.rotalex.videostudio.core.engine.cli2

/**
 * Factory recipes: deterministic generators that turn a plan (30 days x
 * 3 reels, a weekly cadence, a launch sequence) into videos, schedule
 * entries and a reviewable batch script. This is the CLI side of the
 * content-plan workflow: generate, inspect the plan, then apply.
 */
data class RecipeSlot(
    val day: Int,
    val indexInDay: Int,
    val date: String,
    val timeMinutes: Int,
    val platform: String,
    val slug: String,
    val title: String,
    val preset: String,
    val caption: String,
    val tags: List<String>,
) {
    fun toJson(): JsonValue =
        jsonObj {
            "day" to day
            "index" to indexInDay
            "date" to date
            "time" to Validate.formatTimeOfDay(timeMinutes)
            "platform" to platform
            "slug" to slug
            "title" to title
            "preset" to preset
            "caption" to caption
            "tags" to jsonArr(tags)
        }
}

data class RecipePlan(
    val name: String,
    val projectSlug: String,
    val slots: List<RecipeSlot>,
    val warnings: List<String> = emptyList(),
) {
    fun toJson(): JsonValue =
        jsonObj {
            "name" to name
            "project" to projectSlug
            "total" to slots.size
            "days" to (slots.maxOfOrNull { it.day } ?: 0)
            "items" to JsonValue.Arr(slots.map { it.toJson() })
            "warnings" to jsonArr(warnings)
        }

    /** Batch script that creates every video and schedules it. */
    fun toBatchScript(): String {
        val sb = StringBuilder()
        sb.append("# recipe: $name (${slots.size} videos)\n")
        sb.append("set project = $projectSlug\n")
        for (slot in slots) {
            sb.append(
                "video create ${slot.slug} --project \$project " +
                    "--preset ${slot.preset} --title " +
                    TextUtil.shellQuote(slot.title) +
                    " --caption " + TextUtil.shellQuote(slot.caption),
            )
            for (tag in slot.tags) sb.append(" --tag $tag")
            sb.append('\n')
            sb.append(
                "schedule add ${slot.slug} --platform ${slot.platform} " +
                    "--date ${slot.date} --time " +
                    Validate.formatTimeOfDay(slot.timeMinutes) + "\n",
            )
        }
        return sb.toString()
    }
}

object DateMath {
    /** Add days to an ISO date without java.time (pure, testable). */
    fun addDays(
        isoDate: String,
        days: Int,
    ): String {
        require(Validate.isValidDate(isoDate)) { "invalid date $isoDate" }
        var (y, m, d) = isoDate.split('-').map { it.toInt() }
        var remaining = days
        while (remaining > 0) {
            val dim = daysInMonth(y, m)
            val step = minOf(remaining, dim - d)
            d += step
            remaining -= step
            if (remaining > 0) {
                d = 1
                remaining--
                m++
                if (m > 12) {
                    m = 1
                    y++
                }
            }
        }
        while (remaining < 0) {
            val step = minOf(-remaining, d - 1)
            d -= step
            remaining += step
            if (remaining < 0) {
                m--
                if (m < 1) {
                    m = 12
                    y--
                }
                d = daysInMonth(y, m)
                remaining++
            }
        }
        return "%04d-%02d-%02d".format(y, m, d)
    }

    fun daysInMonth(
        year: Int,
        month: Int,
    ): Int {
        val leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
        return listOf(
            31,
            if (leap) 29 else 28,
            31,
            30,
            31,
            30,
            31,
            31,
            30,
            31,
            30,
            31,
        )[month - 1]
    }

    /** Weekday 0=Sunday..6=Saturday via Zeller's congruence. */
    fun weekday(isoDate: String): Int {
        var (y, m, d) = isoDate.split('-').map { it.toInt() }
        if (m < 3) {
            m += 12
            y--
        }
        val k = y % 100
        val j = y / 100
        val h = (d + (13 * (m + 1)) / 5 + k + k / 4 + j / 4 + 5 * j) % 7
        // Zeller h: 0=Saturday; convert to 0=Sunday.
        return (h + 6) % 7
    }

    fun weekdayName(isoDate: String): String =
        listOf(
            "sunday",
            "monday",
            "tuesday",
            "wednesday",
            "thursday",
            "friday",
            "saturday",
        )[weekday(isoDate)]

    /** Inclusive date range. */
    fun range(
        from: String,
        to: String,
    ): List<String> {
        val out = mutableListOf<String>()
        var current = from
        var guard = 0
        while (current <= to && guard++ < 3660) {
            out.add(current)
            current = addDays(current, 1)
        }
        return out
    }
}

object RecipeGenerator {
    data class Spec(
        val name: String = "plan",
        val projectSlug: String,
        val startDate: String,
        val days: Int = 30,
        val perDay: Int = 3,
        val timesMinutes: List<Int> = listOf(9 * 60, 13 * 60, 19 * 60),
        val platforms: List<String> = listOf("instagram"),
        val presets: List<String> = listOf("story-arc"),
        val titlePattern: String = "Día {day}.{n}: {topic}",
        val captionPattern: String = "{title} #hazloahora",
        val topics: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
        val skipWeekdays: Set<Int> = emptySet(),
        val slugPrefix: String = "dia",
    )

    fun generate(spec: Spec): RecipePlan {
        val warnings = mutableListOf<String>()
        require(Validate.isValidDate(spec.startDate)) { "invalid start date" }
        require(spec.days in 1..365) { "days must be 1..365" }
        require(spec.perDay in 1..12) { "perDay must be 1..12" }
        require(spec.presets.isNotEmpty()) { "at least one preset" }
        require(spec.platforms.isNotEmpty()) { "at least one platform" }
        if (spec.timesMinutes.size < spec.perDay) {
            warnings.add(
                "only ${spec.timesMinutes.size} times for " +
                    "${spec.perDay} posts/day; times repeat with +2h offsets",
            )
        }
        val slots = mutableListOf<RecipeSlot>()
        var producedDays = 0
        var calendarOffset = 0
        var globalIndex = 0
        while (producedDays < spec.days) {
            val date = DateMath.addDays(spec.startDate, calendarOffset)
            calendarOffset++
            if (DateMath.weekday(date) in spec.skipWeekdays) continue
            producedDays++
            for (n in 1..spec.perDay) {
                globalIndex++
                val baseTime =
                    spec.timesMinutes
                        .getOrElse(n - 1) { spec.timesMinutes.last() + (n - 1) * 120 }
                val time = ((baseTime % 1440) + 1440) % 1440
                val topic =
                    spec.topics.getOrNull(
                        (globalIndex - 1) %
                            maxOf(1, spec.topics.size),
                    ) ?: "micro-acción $globalIndex"
                val title =
                    expand(
                        spec.titlePattern,
                        producedDays,
                        n,
                        globalIndex,
                        date,
                        topic,
                    )
                val caption =
                    expand(
                        spec.captionPattern,
                        producedDays,
                        n,
                        globalIndex,
                        date,
                        topic,
                    ).replace("{title}", title)
                val platform =
                    spec.platforms[
                        (globalIndex - 1) %
                            spec.platforms.size,
                    ]
                val fitted = CaptionRules.fit(platform, caption)
                if (fitted != caption) {
                    warnings.add(
                        "caption for day $producedDays.$n trimmed " +
                            "to fit $platform",
                    )
                }
                slots.add(
                    RecipeSlot(
                        day = producedDays,
                        indexInDay = n,
                        date = date,
                        timeMinutes = time,
                        platform = platform,
                        slug = "${spec.slugPrefix}-$producedDays-$n",
                        title = title,
                        preset = spec.presets[(globalIndex - 1) % spec.presets.size],
                        caption = fitted,
                        tags = spec.tags,
                    ),
                )
            }
        }
        // Conflict self-check: same platform within 30 minutes.
        for (i in slots.indices) {
            for (j in i + 1 until slots.size) {
                val a = slots[i]
                val b = slots[j]
                if (a.platform == b.platform &&
                    a.date == b.date &&
                    kotlin.math.abs(a.timeMinutes - b.timeMinutes) < 30
                ) {
                    warnings.add(
                        "slots ${a.slug} and ${b.slug} are within " +
                            "30 minutes on ${a.platform}",
                    )
                }
            }
        }
        return RecipePlan(spec.name, spec.projectSlug, slots, warnings.distinct())
    }

    private fun expand(
        pattern: String,
        day: Int,
        n: Int,
        index: Int,
        date: String,
        topic: String,
    ): String =
        pattern
            .replace("{day}", day.toString())
            .replace("{n}", n.toString())
            .replace("{index}", index.toString())
            .replace("{date}", date)
            .replace("{topic}", topic)
            .replace("{weekday}", DateMath.weekdayName(date))

    /**
     * Apply a plan through the service; returns per-slot outcomes so a
     * partial failure is visible instead of aborting the whole plan.
     */
    fun apply(
        plan: RecipePlan,
        service: FactoryService,
    ): JsonValue {
        var created = 0
        var scheduled = 0
        val failures = mutableListOf<String>()
        for (slot in plan.slots) {
            val video =
                service.createVideo(
                    plan.projectSlug,
                    slot.slug,
                    slot.title,
                    slot.preset,
                    null,
                    45_000,
                    Resolution.REEL,
                    30.0,
                    slot.caption,
                    slot.tags,
                )
            when (video) {
                is ServiceResult.Err ->
                    failures.add("${slot.slug}: ${video.error.message}")
                is ServiceResult.Ok -> {
                    created++
                    val entry =
                        service.schedule(
                            slot.slug,
                            slot.platform,
                            slot.date,
                            slot.timeMinutes,
                            slot.caption,
                        )
                    if (entry is ServiceResult.Ok) {
                        scheduled++
                    } else {
                        failures.add(
                            "${slot.slug} schedule: " +
                                (entry as ServiceResult.Err).error.message,
                        )
                    }
                }
            }
        }
        return jsonObj {
            "plan" to plan.name
            "created" to created
            "scheduled" to scheduled
            "failed" to failures.size
            "failures" to jsonArr(failures)
        }
    }
}

/** Slot optimizer: spread posts across a day avoiding existing entries. */
object SlotOptimizer {
    fun suggest(
        existing: List<ScheduleEntry>,
        date: String,
        platform: String,
        count: Int,
        windowStart: Int = 8 * 60,
        windowEnd: Int = 22 * 60,
        minGap: Int = 120,
    ): List<Int> {
        val taken =
            existing
                .filter {
                    it.date == date &&
                        it.platform == platform &&
                        it.status == PublishStatus.SCHEDULED
                }.map { it.timeMinutes }
                .sorted()
        val suggestions = mutableListOf<Int>()
        var candidate = windowStart
        while (suggestions.size < count && candidate <= windowEnd) {
            val blocked =
                (taken + suggestions).any {
                    kotlin.math.abs(it - candidate) < minGap
                }
            if (!blocked) suggestions.add(candidate)
            candidate += 30
        }
        return suggestions
    }

    /** Best historical hour by average views, from metric points. */
    fun bestHours(
        entries: List<ScheduleEntry>,
        metrics: List<MetricPoint>,
    ): List<Pair<Int, Double>> {
        val viewsByVideo =
            metrics
                .groupBy { it.videoId }
                .mapValues { (_, pts) -> pts.sumOf { it.views }.toDouble() }
        val byHour = entries.groupBy { it.timeMinutes / 60 }
        return byHour.entries
            .map { (hour, hourEntries) ->
                val views = hourEntries.mapNotNull { viewsByVideo[it.videoId] }
                hour to if (views.isEmpty()) 0.0 else views.average()
            }.sortedByDescending { it.second }
    }
}

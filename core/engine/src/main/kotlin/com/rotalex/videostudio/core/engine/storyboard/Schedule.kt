package com.rotalex.videostudio.core.engine.storyboard

import kotlin.math.ceil
import kotlin.math.max

/**
 * Production / render scheduling from a shot list.
 *
 * The scheduler groups shots to minimize company moves and setup changes
 * (location first, then day/night, then lens), packs them into days with
 * a capacity in setup-cost units, and reports the saving versus shooting
 * in script order. It is a deterministic greedy heuristic, not an exact
 * optimizer: same input, same schedule, with the cost model declared.
 *
 * For a deterministic video factory the same model schedules render
 * batches: location = background/preset family, lens = render profile,
 * day = batch window.
 */

/** Cost model for scheduling decisions. */
data class ScheduleCosts(
    /** Cost of moving to a different location. */
    val locationMove: Double = 6.0,
    /** Cost of switching day <-> night lighting. */
    val lightingChange: Double = 2.0,
    /** Cost of a lens / render-profile change. */
    val lensChange: Double = 0.35,
    /** Capacity of one day/batch in setup units. */
    val dayCapacity: Double = 40.0,
) {
    init {
        require(locationMove >= 0 && lightingChange >= 0 && lensChange >= 0) {
            "costs must be >= 0"
        }
        require(dayCapacity > 0) { "dayCapacity must be > 0" }
    }
}

/** One scheduled day/batch. */
data class ScheduleDay(
    val day: Int,
    val shotIds: List<String>,
    val locations: List<String>,
    val setupUnits: Double,
    val screenSeconds: Double,
)

/** A complete schedule with comparison against script order. */
data class Schedule(
    val days: List<ScheduleDay>,
    val orderedShotIds: List<String>,
    val totalSetupUnits: Double,
    val scriptOrderSetupUnits: Double,
    val locationMoves: Int,
    val scriptOrderLocationMoves: Int,
) {
    /** Setup saving versus script order, 0..1 (negative if worse). */
    val savingRatio: Double
        get() =
            if (scriptOrderSetupUnits <= 0) {
                0.0
            } else {
                StoryboardMath.roundTo(
                    (scriptOrderSetupUnits - totalSetupUnits) /
                        scriptOrderSetupUnits,
                    4,
                )
            }

    val dayCount: Int get() = days.size
}

object ProductionScheduler {
    /** Night flag per scene, from headings. */
    fun nightScenes(script: Script): Set<Int> =
        script.scenes
            .filter { it.heading.timeOfDay.isNightLike }
            .map { it.number }
            .toSet()

    /**
     * Orders shots for production: group by location (largest group
     * first), inside a location day before night, then by lens, then
     * script order. Stable and deterministic.
     */
    fun productionOrder(
        shots: List<Shot>,
        nightScenes: Set<Int> = emptySet(),
    ): List<Shot> {
        val groupSizes = shots.groupingBy { it.locationKey }.eachCount()
        return shots.sortedWith(
            compareByDescending<Shot> { groupSizes[it.locationKey] ?: 0 }
                .thenBy { it.locationKey }
                .thenBy { if (it.sceneNumber in nightScenes) 1 else 0 }
                .thenBy { it.lensMm }
                .thenBy { it.sceneNumber }
                .thenBy { it.indexInScene },
        )
    }

    /** Setup units of shooting [shots] in the given order. */
    fun setupUnits(
        shots: List<Shot>,
        nightScenes: Set<Int> = emptySet(),
        costs: ScheduleCosts = ScheduleCosts(),
    ): Double {
        var total = 0.0
        var prev: Shot? = null
        for (shot in shots) {
            total += shot.movement.setupCost
            val p = prev
            if (p != null) {
                if (shot.locationKey != p.locationKey) {
                    total += costs.locationMove
                }
                val nightNow = shot.sceneNumber in nightScenes
                val nightPrev = p.sceneNumber in nightScenes
                if (nightNow != nightPrev) total += costs.lightingChange
                if (shot.lensMm != p.lensMm) total += costs.lensChange
            }
            prev = shot
        }
        return StoryboardMath.roundTo(total, 3)
    }

    /** Number of location moves in an ordering. */
    fun locationMoves(shots: List<Shot>): Int {
        var moves = 0
        for (i in 1 until shots.size) {
            if (shots[i].locationKey != shots[i - 1].locationKey) moves++
        }
        return moves
    }

    /**
     * Builds a day-packed schedule. Days are filled greedily in
     * production order; a shot that alone exceeds capacity still gets
     * its own day (declared via setupUnits > capacity).
     */
    fun schedule(
        shots: List<Shot>,
        nightScenes: Set<Int> = emptySet(),
        costs: ScheduleCosts = ScheduleCosts(),
    ): Schedule {
        val ordered = productionOrder(shots, nightScenes)
        val days = mutableListOf<ScheduleDay>()
        var current = mutableListOf<Shot>()
        var currentUnits = 0.0
        var prev: Shot? = null

        fun incrementalCost(
            shot: Shot,
            previous: Shot?,
        ): Double {
            var cost = shot.movement.setupCost
            if (previous != null) {
                if (shot.locationKey != previous.locationKey) {
                    cost += costs.locationMove
                }
                val nightNow = shot.sceneNumber in nightScenes
                val nightPrev = previous.sceneNumber in nightScenes
                if (nightNow != nightPrev) cost += costs.lightingChange
                if (shot.lensMm != previous.lensMm) cost += costs.lensChange
            }
            return cost
        }

        fun flush() {
            if (current.isEmpty()) return
            days.add(
                ScheduleDay(
                    day = days.size + 1,
                    shotIds = current.map { it.id },
                    locations = current.map { it.locationKey }.distinct(),
                    setupUnits = StoryboardMath.roundTo(currentUnits, 3),
                    screenSeconds =
                        StoryboardMath.seconds3(
                            current.sumOf { it.durationSeconds },
                        ),
                ),
            )
            current = mutableListOf()
            currentUnits = 0.0
            prev = null
        }

        for (shot in ordered) {
            val cost = incrementalCost(shot, prev)
            if (current.isNotEmpty() &&
                currentUnits + cost > costs.dayCapacity
            ) {
                flush()
                val freshCost = incrementalCost(shot, null)
                current.add(shot)
                currentUnits = freshCost
                prev = shot
            } else {
                current.add(shot)
                currentUnits += cost
                prev = shot
            }
        }
        flush()

        val scriptOrder =
            shots.sortedWith(
                compareBy({ it.sceneNumber }, { it.indexInScene }),
            )
        return Schedule(
            days = days,
            orderedShotIds = ordered.map { it.id },
            totalSetupUnits = setupUnits(ordered, nightScenes, costs),
            scriptOrderSetupUnits = setupUnits(scriptOrder, nightScenes, costs),
            locationMoves = locationMoves(ordered),
            scriptOrderLocationMoves = locationMoves(scriptOrder),
        )
    }

    /** Days needed at a given capacity, without building the schedule. */
    fun estimateDays(
        shots: List<Shot>,
        nightScenes: Set<Int> = emptySet(),
        costs: ScheduleCosts = ScheduleCosts(),
    ): Int {
        if (shots.isEmpty()) return 0
        val units =
            setupUnits(
                productionOrder(shots, nightScenes),
                nightScenes,
                costs,
            )
        return max(1, ceil(units / costs.dayCapacity).toInt())
    }

    /**
     * Call sheet rows: day, location, scenes, shots, screen time.
     * Returned as structured rows for CSV/Markdown export by the caller.
     */
    fun callSheetRows(
        schedule: Schedule,
        shots: List<Shot>,
    ): List<List<String>> {
        val byId = shots.associateBy { it.id }
        return schedule.days.map { day ->
            val dayShots = day.shotIds.mapNotNull { byId[it] }
            listOf(
                day.day.toString(),
                day.locations.joinToString("; "),
                dayShots
                    .map { it.sceneNumber }
                    .distinct()
                    .joinToString(", "),
                day.shotIds.size.toString(),
                StoryboardMath.formatTimecode(day.screenSeconds),
                JsonWriter.formatNumber(day.setupUnits),
            )
        }
    }

    /** Call sheet as CSV. */
    fun callSheetCsv(
        schedule: Schedule,
        shots: List<Shot>,
    ): String =
        Csv.write(
            listOf(
                "day",
                "locations",
                "scenes",
                "shots",
                "screen_time",
                "setup_units",
            ),
            callSheetRows(schedule, shots),
        )

    /** Schedule findings: overloaded days, many moves, tiny days. */
    fun scheduleFindings(
        schedule: Schedule,
        costs: ScheduleCosts = ScheduleCosts(),
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        for (day in schedule.days) {
            if (day.setupUnits > costs.dayCapacity) {
                findings.add(
                    Finding(
                        "day-over-capacity",
                        Severity.WARNING,
                        "Day ${day.day} needs ${day.setupUnits} setup units, " +
                            "over the ${costs.dayCapacity} capacity",
                        0,
                    ),
                )
            }
            if (day.locations.size > 2) {
                findings.add(
                    Finding(
                        "many-locations-one-day",
                        Severity.INFO,
                        "Day ${day.day} covers ${day.locations.size} " +
                            "locations: ${day.locations.joinToString(", ")}",
                        0,
                    ),
                )
            }
        }
        if (schedule.days.size >= 3) {
            val last = schedule.days.last()
            if (last.setupUnits < costs.dayCapacity * 0.25) {
                findings.add(
                    Finding(
                        "tiny-last-day",
                        Severity.INFO,
                        "Last day uses only ${last.setupUnits} of " +
                            "${costs.dayCapacity} setup units; consider " +
                            "rebalancing",
                        0,
                    ),
                )
            }
        }
        return findings
    }
}

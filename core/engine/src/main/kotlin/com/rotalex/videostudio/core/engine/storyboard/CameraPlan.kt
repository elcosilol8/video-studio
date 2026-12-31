package com.rotalex.videostudio.core.engine.storyboard

import kotlin.math.atan
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Camera planning geometry: field of view from focal length and sensor,
 * subject framing distance for a shot size, axis-of-action placement for
 * two-character coverage, and depth-of-field approximation.
 *
 * Sensor model defaults to full frame 36x24mm; vertical video uses the
 * portrait crop (24 wide x 36 tall before the 9:16 crop). All formulas
 * are standard thin-lens approximations, declared as planning aids.
 */

/** Sensor dimensions in millimetres. */
data class SensorFormat(
    val widthMm: Double,
    val heightMm: Double,
    val name: String,
) {
    init {
        require(widthMm > 0 && heightMm > 0) { "sensor size must be > 0" }
    }

    val diagonalMm: Double get() = sqrt(widthMm * widthMm + heightMm * heightMm)
    val aspect: AspectRatio
        get() =
            AspectRatio(
                (widthMm * 100).toInt(),
                (heightMm * 100).toInt(),
            )

    companion object {
        val FULL_FRAME = SensorFormat(36.0, 24.0, "full-frame")
        val FULL_FRAME_VERTICAL = SensorFormat(24.0, 36.0, "full-frame-vertical")
        val APS_C = SensorFormat(23.5, 15.6, "aps-c")
        val MICRO_FOUR_THIRDS = SensorFormat(17.3, 13.0, "mft")
        val SUPER_35 = SensorFormat(24.89, 18.67, "super35")
    }
}

/** Framing result for a subject at a distance. */
data class Framing(
    val horizontalFovDegrees: Double,
    val verticalFovDegrees: Double,
    val frameWidthAtSubjectM: Double,
    val frameHeightAtSubjectM: Double,
    val subjectHeightRatio: Double,
)

object CameraGeometry {
    /** Horizontal field of view in degrees. */
    fun horizontalFov(
        lensMm: Double,
        sensor: SensorFormat,
    ): Double {
        require(lensMm > 0) { "lensMm must be > 0" }
        return Math.toDegrees(2 * atan(sensor.widthMm / (2 * lensMm)))
    }

    /** Vertical field of view in degrees. */
    fun verticalFov(
        lensMm: Double,
        sensor: SensorFormat,
    ): Double {
        require(lensMm > 0) { "lensMm must be > 0" }
        return Math.toDegrees(2 * atan(sensor.heightMm / (2 * lensMm)))
    }

    /** Diagonal field of view in degrees. */
    fun diagonalFov(
        lensMm: Double,
        sensor: SensorFormat,
    ): Double {
        require(lensMm > 0) { "lensMm must be > 0" }
        return Math.toDegrees(2 * atan(sensor.diagonalMm / (2 * lensMm)))
    }

    /**
     * Frame size at the subject plane and how much of the frame height a
     * subject of [subjectHeightM] fills.
     */
    fun framing(
        lensMm: Double,
        distanceM: Double,
        sensor: SensorFormat = SensorFormat.FULL_FRAME_VERTICAL,
        subjectHeightM: Double = 1.7,
    ): Framing {
        require(distanceM > 0) { "distanceM must be > 0" }
        val hFov = horizontalFov(lensMm, sensor)
        val vFov = verticalFov(lensMm, sensor)
        val frameWidth = 2 * distanceM * tan(Math.toRadians(hFov / 2))
        val frameHeight = 2 * distanceM * tan(Math.toRadians(vFov / 2))
        return Framing(
            horizontalFovDegrees = StoryboardMath.roundTo(hFov, 2),
            verticalFovDegrees = StoryboardMath.roundTo(vFov, 2),
            frameWidthAtSubjectM = StoryboardMath.roundTo(frameWidth, 3),
            frameHeightAtSubjectM = StoryboardMath.roundTo(frameHeight, 3),
            subjectHeightRatio =
                StoryboardMath.roundTo(
                    subjectHeightM / frameHeight,
                    4,
                ),
        )
    }

    /**
     * Target subject-height ratio per shot size (fraction of frame
     * height the subject should fill). Planning convention.
     */
    fun targetSubjectRatio(size: ShotSize): Double =
        when (size) {
            ShotSize.EXTREME_WIDE -> 0.12
            ShotSize.WIDE -> 0.30
            ShotSize.FULL -> 0.85
            ShotSize.MEDIUM_WIDE -> 1.05
            ShotSize.MEDIUM -> 1.35
            ShotSize.MEDIUM_CLOSE_UP -> 1.90
            ShotSize.CLOSE_UP -> 2.80
            ShotSize.EXTREME_CLOSE_UP -> 4.50
            ShotSize.INSERT -> 1.20
            ShotSize.CUTAWAY -> 1.90
        }

    /**
     * Camera distance (metres) so a subject of [subjectHeightM] fills
     * the target ratio for [size] with [lensMm] on [sensor].
     */
    fun distanceForShotSize(
        size: ShotSize,
        lensMm: Double,
        sensor: SensorFormat = SensorFormat.FULL_FRAME_VERTICAL,
        subjectHeightM: Double = 1.7,
    ): Double {
        val ratio = targetSubjectRatio(size)
        val frameHeight = subjectHeightM / ratio
        val vFovRad = Math.toRadians(verticalFov(lensMm, sensor))
        val distance = frameHeight / (2 * tan(vFovRad / 2))
        return StoryboardMath.roundTo(distance, 3)
    }

    /**
     * Focal length needed to frame [size] from a fixed [distanceM]
     * (inverse of [distanceForShotSize]).
     */
    fun lensForDistance(
        size: ShotSize,
        distanceM: Double,
        sensor: SensorFormat = SensorFormat.FULL_FRAME_VERTICAL,
        subjectHeightM: Double = 1.7,
    ): Double {
        require(distanceM > 0) { "distanceM must be > 0" }
        val frameHeight = subjectHeightM / targetSubjectRatio(size)
        // frameHeight = distance * sensorHeight / lens  (thin lens)
        val lens = distanceM * sensor.heightMm / frameHeight
        return StoryboardMath.roundTo(lens, 1)
    }

    /**
     * Approximate depth of field (metres) via the hyperfocal formula.
     * [aperture] is the f-number, [circleOfConfusionMm] defaults to
     * 0.029mm (full frame convention).
     */
    fun depthOfField(
        lensMm: Double,
        aperture: Double,
        distanceM: Double,
        circleOfConfusionMm: Double = 0.029,
    ): Pair<Double, Double> {
        require(lensMm > 0 && aperture > 0 && distanceM > 0) {
            "lens, aperture and distance must be > 0"
        }
        val hyperfocalMm =
            lensMm * lensMm /
                (aperture * circleOfConfusionMm) + lensMm
        val distanceMm = distanceM * 1000
        val nearMm =
            distanceMm * (hyperfocalMm - lensMm) /
                (hyperfocalMm + distanceMm - 2 * lensMm)
        val farDenominator = hyperfocalMm - distanceMm
        val farMm =
            if (farDenominator <= 0) {
                Double.POSITIVE_INFINITY
            } else {
                distanceMm * (hyperfocalMm - lensMm) / farDenominator
            }
        return StoryboardMath.roundTo(nearMm / 1000, 3) to
            if (farMm.isInfinite()) {
                Double.POSITIVE_INFINITY
            } else {
                StoryboardMath.roundTo(farMm / 1000, 3)
            }
    }

    /** Hyperfocal distance in metres. */
    fun hyperfocalM(
        lensMm: Double,
        aperture: Double,
        circleOfConfusionMm: Double = 0.029,
    ): Double {
        require(lensMm > 0 && aperture > 0) { "lens/aperture must be > 0" }
        val mm = lensMm * lensMm / (aperture * circleOfConfusionMm) + lensMm
        return StoryboardMath.roundTo(mm / 1000, 3)
    }
}

/** 2D point in metres on the set floor plan (x right, y away). */
data class FloorPoint(
    val x: Double,
    val y: Double,
) {
    fun distanceTo(other: FloorPoint): Double = sqrt((x - other.x) * (x - other.x) + (y - other.y) * (y - other.y))
}

/** A planned camera position for one shot. */
data class CameraPosition(
    val shotId: String,
    val position: FloorPoint,
    val lookAt: FloorPoint,
    val lensMm: Int,
    val sideOfAxis: Int,
) {
    /** Bearing from camera to subject, degrees (0 = +y, clockwise). */
    val bearingDegrees: Double
        get() {
            val dx = lookAt.x - position.x
            val dy = lookAt.y - position.y
            var deg = Math.toDegrees(kotlin.math.atan2(dx, dy))
            if (deg < 0) deg += 360
            return StoryboardMath.roundTo(deg, 1)
        }

    val distanceM: Double
        get() = StoryboardMath.roundTo(position.distanceTo(lookAt), 3)
}

object AxisPlanner {
    /**
     * Side of the axis a point lies on: sign of the cross product
     * (b-a) x (p-a). 0 when collinear.
     */
    fun sideOfAxis(
        a: FloorPoint,
        b: FloorPoint,
        p: FloorPoint,
    ): Int {
        val cross = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
        return when {
            cross > 1e-9 -> 1
            cross < -1e-9 -> -1
            else -> 0
        }
    }

    /**
     * Classic two-character coverage positions: master wide on one side
     * of the axis, over-shoulder singles, and close-ups, all keeping the
     * camera on the same side ([side] = +1 or -1).
     *
     * Characters stand at [a] and [b]; positions are computed from the
     * axis geometry, not hard-coded, so any set layout works.
     */
    fun twoCharacterCoverage(
        sceneNumber: Int,
        a: FloorPoint,
        b: FloorPoint,
        side: Int = 1,
        sensor: SensorFormat = SensorFormat.FULL_FRAME_VERTICAL,
    ): List<CameraPosition> {
        require(side == 1 || side == -1) { "side must be +1 or -1" }
        val axisLength = a.distanceTo(b)
        require(axisLength > 0.1) { "characters too close for an axis" }
        // Unit vectors along and perpendicular to the axis.
        val ux = (b.x - a.x) / axisLength
        val uy = (b.y - a.y) / axisLength
        val px = -uy * side
        val py = ux * side
        val mid = FloorPoint((a.x + b.x) / 2, (a.y + b.y) / 2)

        fun offset(
            base: FloorPoint,
            alongAxis: Double,
            perpendicular: Double,
        ): FloorPoint =
            FloorPoint(
                StoryboardMath.roundTo(
                    base.x + ux * alongAxis + px * perpendicular,
                    3,
                ),
                StoryboardMath.roundTo(
                    base.y + uy * alongAxis + py * perpendicular,
                    3,
                ),
            )

        val masterDistance =
            CameraGeometry.distanceForShotSize(
                ShotSize.WIDE,
                24.0,
                sensor,
            )
        val otsDistance =
            CameraGeometry.distanceForShotSize(
                ShotSize.MEDIUM_CLOSE_UP,
                40.0,
                sensor,
            )
        val cuDistance =
            CameraGeometry.distanceForShotSize(
                ShotSize.CLOSE_UP,
                50.0,
                sensor,
            )

        val positions =
            listOf(
                // Master two-shot, perpendicular to the axis midpoint.
                CameraPosition(
                    shotId = StoryboardIds.shotId(sceneNumber, 1),
                    position = offset(mid, 0.0, masterDistance),
                    lookAt = mid,
                    lensMm = 24,
                    sideOfAxis = side,
                ),
                // Over B's shoulder onto A.
                CameraPosition(
                    shotId = StoryboardIds.shotId(sceneNumber, 2),
                    position = offset(b, axisLength * 0.18, otsDistance * 0.55),
                    lookAt = a,
                    lensMm = 40,
                    sideOfAxis = side,
                ),
                // Over A's shoulder onto B.
                CameraPosition(
                    shotId = StoryboardIds.shotId(sceneNumber, 3),
                    position = offset(a, -axisLength * 0.18, otsDistance * 0.55),
                    lookAt = b,
                    lensMm = 40,
                    sideOfAxis = side,
                ),
                // Close-up A.
                CameraPosition(
                    shotId = StoryboardIds.shotId(sceneNumber, 4),
                    position = offset(a, axisLength * 0.30, cuDistance),
                    lookAt = a,
                    lensMm = 50,
                    sideOfAxis = side,
                ),
                // Close-up B.
                CameraPosition(
                    shotId = StoryboardIds.shotId(sceneNumber, 5),
                    position = offset(b, -axisLength * 0.30, cuDistance),
                    lookAt = b,
                    lensMm = 50,
                    sideOfAxis = side,
                ),
            )
        // Verify the plan never crosses the axis (construction guarantee,
        // checked so a future edit cannot silently break the rule).
        for (position in positions) {
            val actual = sideOfAxis(a, b, position.position)
            require(actual == side || actual == 0) {
                "coverage position crossed the axis"
            }
        }
        return positions
    }

    /**
     * Validates a set of camera positions against the axis: all cameras
     * must stay on one side (collinear neutral shots allowed).
     */
    fun validateAxis(
        a: FloorPoint,
        b: FloorPoint,
        positions: List<CameraPosition>,
    ): List<Finding> {
        val findings = mutableListOf<Finding>()
        var establishedSide = 0
        for (position in positions) {
            val side = sideOfAxis(a, b, position.position)
            if (side == 0) continue
            if (establishedSide == 0) {
                establishedSide = side
            } else if (side != establishedSide) {
                findings.add(
                    Finding(
                        "axis-crossed",
                        Severity.WARNING,
                        "Camera for ${position.shotId} is on the opposite " +
                            "side of the axis of action",
                        0,
                        -1,
                        position.shotId,
                    ),
                )
            }
        }
        return findings
    }

    /**
     * Screen direction implied by a camera position relative to the axis:
     * looking from the +side, A->B movement reads left-to-right when the
     * axis points +x; the general rule uses the cross product sign.
     */
    fun impliedDirection(
        a: FloorPoint,
        b: FloorPoint,
        camera: FloorPoint,
    ): ScreenDirection {
        val side = sideOfAxis(a, b, camera)
        if (side == 0) return ScreenDirection.TOWARD_CAMERA
        // View direction vs axis direction determines screen order.
        val viewX = (a.x + b.x) / 2 - camera.x
        val viewY = (a.y + b.y) / 2 - camera.y
        val axisX = b.x - a.x
        val axisY = b.y - a.y
        val cross = viewX * axisY - viewY * axisX
        return if (cross > 0) {
            ScreenDirection.RIGHT_TO_LEFT
        } else {
            ScreenDirection.LEFT_TO_RIGHT
        }
    }
}

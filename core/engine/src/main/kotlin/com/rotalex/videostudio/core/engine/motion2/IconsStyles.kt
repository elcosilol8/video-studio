package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Drawn icons, stroke styles, fake isometric and a vector presenter,
 * ideas 29-32. Icons are path data in a 24x24 grid (own drawings in the
 * Lucide/Feather idiom, not copied path data) revealed with draw-on + pop.
 */

sealed interface PathSeg {
    data class Move(
        val to: Vec2,
    ) : PathSeg

    data class Line(
        val to: Vec2,
    ) : PathSeg

    data class Quad(
        val control: Vec2,
        val to: Vec2,
    ) : PathSeg

    data class Cubic(
        val c1: Vec2,
        val c2: Vec2,
        val to: Vec2,
    ) : PathSeg

    data class ArcSeg(
        val center: Vec2,
        val radius: Double,
        val start: Double,
        val sweep: Double,
    ) : PathSeg

    data object Close : PathSeg
}

class PathBuilder {
    private val segs = ArrayList<PathSeg>()

    fun move(
        x: Double,
        y: Double,
    ): PathBuilder {
        segs.add(PathSeg.Move(Vec2(x, y)))
        return this
    }

    fun line(
        x: Double,
        y: Double,
    ): PathBuilder {
        segs.add(PathSeg.Line(Vec2(x, y)))
        return this
    }

    fun quad(
        cx: Double,
        cy: Double,
        x: Double,
        y: Double,
    ): PathBuilder {
        segs.add(PathSeg.Quad(Vec2(cx, cy), Vec2(x, y)))
        return this
    }

    fun cubic(
        c1x: Double,
        c1y: Double,
        c2x: Double,
        c2y: Double,
        x: Double,
        y: Double,
    ): PathBuilder {
        segs.add(PathSeg.Cubic(Vec2(c1x, c1y), Vec2(c2x, c2y), Vec2(x, y)))
        return this
    }

    fun circle(
        cx: Double,
        cy: Double,
        r: Double,
    ): PathBuilder {
        segs.add(PathSeg.Move(Vec2(cx + r, cy)))
        segs.add(PathSeg.ArcSeg(Vec2(cx, cy), r, 0.0, TAU))
        return this
    }

    fun arc(
        cx: Double,
        cy: Double,
        r: Double,
        start: Double,
        sweep: Double,
    ): PathBuilder {
        segs.add(PathSeg.Move(Vec2(cx + cos(start) * r, cy + sin(start) * r)))
        segs.add(PathSeg.ArcSeg(Vec2(cx, cy), r, start, sweep))
        return this
    }

    fun rect(
        x: Double,
        y: Double,
        w: Double,
        h: Double,
    ): PathBuilder {
        move(x, y)
        line(x + w, y)
        line(x + w, y + h)
        line(x, y + h)
        close()
        return this
    }

    fun close(): PathBuilder {
        segs.add(PathSeg.Close)
        return this
    }

    fun build(): List<PathSeg> = segs.toList()
}

/** Flattens path segments to polylines (one per subpath). */
fun flattenPath(
    segs: List<PathSeg>,
    curveSamples: Int = 20,
): List<List<Vec2>> {
    val subpaths = ArrayList<List<Vec2>>()
    var current = ArrayList<Vec2>()
    var cursor = Vec2.ZERO
    var start = Vec2.ZERO

    fun flush() {
        if (current.size >= 2) subpaths.add(current)
        current = ArrayList()
    }
    for (seg in segs) {
        when (seg) {
            is PathSeg.Move -> {
                flush()
                cursor = seg.to
                start = seg.to
                current.add(cursor)
            }
            is PathSeg.Line -> {
                cursor = seg.to
                current.add(cursor)
            }
            is PathSeg.Quad -> {
                val from = cursor
                for (i in 1..curveSamples) {
                    val t = i.toDouble() / curveSamples
                    val a = from.lerpTo(seg.control, t)
                    val b = seg.control.lerpTo(seg.to, t)
                    current.add(a.lerpTo(b, t))
                }
                cursor = seg.to
            }
            is PathSeg.Cubic -> {
                val curve = CubicBezier(cursor, seg.c1, seg.c2, seg.to)
                current.addAll(curve.sample(curveSamples + 1).drop(1))
                cursor = seg.to
            }
            is PathSeg.ArcSeg -> {
                val steps = max(6, (abs(seg.sweep) / TAU * 48).toInt())
                for (i in 1..steps) {
                    val a = seg.start + seg.sweep * i / steps
                    current.add(seg.center + Vec2.fromPolar(a, seg.radius))
                }
                cursor = current.last()
            }
            PathSeg.Close -> {
                if (current.isNotEmpty() && current.last() != start) current.add(start)
                flush()
                cursor = start
            }
        }
    }
    flush()
    return subpaths
}

data class IconDef(
    val name: String,
    val segments: List<PathSeg>,
)

object IconSet {
    private fun icon(
        name: String,
        block: PathBuilder.() -> Unit,
    ): IconDef {
        val b = PathBuilder()
        b.block()
        return IconDef(name, b.build())
    }

    val PLAY =
        icon("play") {
            move(7.0, 4.5)
            line(19.0, 12.0)
            line(7.0, 19.5)
            close()
        }
    val PAUSE =
        icon("pause") {
            move(7.0, 4.5)
            line(7.0, 19.5)
            move(17.0, 4.5)
            line(17.0, 19.5)
        }
    val CHECK =
        icon("check") {
            move(4.5, 12.5)
            line(9.5, 17.5)
            line(19.5, 6.5)
        }
    val X =
        icon("x") {
            move(5.5, 5.5)
            line(18.5, 18.5)
            move(18.5, 5.5)
            line(5.5, 18.5)
        }
    val HEART =
        icon("heart") {
            move(12.0, 20.0)
            cubic(5.0, 15.5, 3.0, 11.5, 3.0, 8.2)
            cubic(3.0, 5.2, 5.2, 3.5, 7.6, 3.5)
            cubic(9.6, 3.5, 11.2, 4.6, 12.0, 6.0)
            cubic(12.8, 4.6, 14.4, 3.5, 16.4, 3.5)
            cubic(18.8, 3.5, 21.0, 5.2, 21.0, 8.2)
            cubic(21.0, 11.5, 19.0, 15.5, 12.0, 20.0)
            close()
        }
    val STAR =
        icon("star") {
            val pts = PathMath.star(Vec2(12.0, 12.0), 9.0, 3.8, 5, -PI / 2.0)
            move(pts[0].x, pts[0].y)
            pts.drop(1).forEach { line(it.x, it.y) }
            close()
        }
    val BELL =
        icon("bell") {
            move(6.0, 16.5)
            line(18.0, 16.5)
            move(12.0, 4.0)
            cubic(8.4, 4.0, 6.4, 6.6, 6.4, 10.0)
            cubic(6.4, 13.4, 5.4, 15.2, 4.6, 16.5)
            line(19.4, 16.5)
            cubic(18.6, 15.2, 17.6, 13.4, 17.6, 10.0)
            cubic(17.6, 6.6, 15.6, 4.0, 12.0, 4.0)
            move(9.8, 19.6)
            quad(12.0, 21.4, 14.2, 19.6)
        }
    val CLOCK =
        icon("clock") {
            circle(12.0, 12.0, 8.6)
            move(12.0, 7.0)
            line(12.0, 12.2)
            line(15.6, 14.2)
        }
    val CALENDAR =
        icon("calendar") {
            rect(3.6, 5.2, 16.8, 15.2)
            move(3.6, 10.0)
            line(20.4, 10.0)
            move(8.0, 3.2)
            line(8.0, 7.0)
            move(16.0, 3.2)
            line(16.0, 7.0)
        }
    val CHART =
        icon("chart") {
            move(4.0, 3.6)
            line(4.0, 20.4)
            line(20.6, 20.4)
            move(8.2, 20.4)
            line(8.2, 13.6)
            move(12.4, 20.4)
            line(12.4, 9.2)
            move(16.6, 20.4)
            line(16.6, 5.8)
        }
    val TRENDING =
        icon("trending") {
            move(3.4, 17.2)
            line(9.0, 11.4)
            line(13.0, 14.6)
            line(20.4, 6.4)
            move(14.8, 6.2)
            line(20.6, 6.2)
            line(20.6, 12.0)
        }
    val LIGHTBULB =
        icon("lightbulb") {
            move(9.2, 18.2)
            line(14.8, 18.2)
            move(10.0, 21.0)
            line(14.0, 21.0)
            move(12.0, 3.2)
            cubic(8.4, 3.2, 5.8, 5.9, 5.8, 9.4)
            cubic(5.8, 12.0, 7.4, 13.6, 8.6, 15.2)
            line(15.4, 15.2)
            cubic(16.6, 13.6, 18.2, 12.0, 18.2, 9.4)
            cubic(18.2, 5.9, 15.6, 3.2, 12.0, 3.2)
        }
    val TARGET =
        icon("target") {
            circle(12.0, 12.0, 9.0)
            circle(12.0, 12.0, 5.4)
            circle(12.0, 12.0, 1.7)
        }
    val ZAP =
        icon("zap") {
            move(13.2, 2.8)
            line(5.2, 13.4)
            line(11.2, 13.4)
            line(10.6, 21.2)
            line(18.8, 10.4)
            line(12.8, 10.4)
            close()
        }
    val BOOK =
        icon("book") {
            move(5.0, 3.6)
            line(17.6, 3.6)
            quad(19.4, 3.6, 19.4, 5.6)
            line(19.4, 20.4)
            line(6.8, 20.4)
            quad(5.0, 20.4, 5.0, 18.4)
            close()
            move(5.0, 17.4)
            line(19.4, 17.4)
        }
    val MUSIC =
        icon("music") {
            circle(7.4, 17.8, 3.1)
            circle(17.4, 15.8, 3.1)
            move(10.5, 17.8)
            line(10.5, 5.4)
            line(20.5, 3.6)
            line(20.5, 15.8)
            move(10.5, 9.2)
            line(20.5, 7.4)
        }
    val CAMERA =
        icon("camera") {
            rect(3.2, 7.2, 17.6, 12.6)
            move(8.6, 7.2)
            line(10.2, 4.4)
            line(13.8, 4.4)
            line(15.4, 7.2)
            circle(12.0, 13.4, 3.6)
        }
    val MESSAGE =
        icon("message") {
            move(4.2, 4.6)
            line(19.8, 4.6)
            quad(21.0, 4.6, 21.0, 6.0)
            line(21.0, 15.2)
            quad(21.0, 16.6, 19.8, 16.6)
            line(10.4, 16.6)
            line(5.2, 20.6)
            line(5.2, 16.6)
            line(4.2, 16.6)
            quad(3.0, 16.6, 3.0, 15.2)
            line(3.0, 6.0)
            quad(3.0, 4.6, 4.2, 4.6)
            close()
        }
    val HOME =
        icon("home") {
            move(4.0, 11.2)
            line(12.0, 3.8)
            line(20.0, 11.2)
            move(6.2, 9.6)
            line(6.2, 20.2)
            line(17.8, 20.2)
            line(17.8, 9.6)
            move(9.8, 20.2)
            line(9.8, 14.6)
            line(14.2, 14.6)
            line(14.2, 20.2)
        }
    val USER =
        icon("user") {
            circle(12.0, 8.2, 3.9)
            move(4.8, 20.4)
            cubic(5.6, 16.4, 8.6, 14.6, 12.0, 14.6)
            cubic(15.4, 14.6, 18.4, 16.4, 19.2, 20.4)
        }
    val SEARCH =
        icon("search") {
            circle(10.8, 10.8, 6.6)
            move(15.8, 15.8)
            line(20.8, 20.8)
        }
    val SETTINGS =
        icon("settings") {
            circle(12.0, 12.0, 3.2)
            for (i in 0 until 8) {
                val a = i * PI / 4.0
                val inner = Vec2(12.0, 12.0) + Vec2.fromPolar(a, 6.2)
                val outer = Vec2(12.0, 12.0) + Vec2.fromPolar(a, 9.2)
                move(inner.x, inner.y)
                line(outer.x, outer.y)
            }
        }
    val DOWNLOAD =
        icon("download") {
            move(12.0, 3.6)
            line(12.0, 15.4)
            move(6.8, 10.4)
            line(12.0, 15.8)
            line(17.2, 10.4)
            move(4.2, 19.8)
            line(19.8, 19.8)
        }
    val SHARE =
        icon("share") {
            circle(6.2, 12.0, 2.9)
            circle(17.6, 5.6, 2.9)
            circle(17.6, 18.4, 2.9)
            move(8.8, 10.6)
            line(15.0, 7.0)
            move(8.8, 13.4)
            line(15.0, 17.0)
        }
    val FLAME =
        icon("flame") {
            move(12.0, 21.2)
            cubic(7.8, 21.2, 5.2, 18.2, 5.2, 14.6)
            cubic(5.2, 11.4, 7.0, 9.0, 8.8, 6.6)
            cubic(9.0, 9.2, 10.0, 10.6, 11.2, 11.4)
            cubic(11.6, 8.2, 13.2, 5.2, 16.0, 2.8)
            cubic(16.2, 6.4, 18.8, 8.8, 18.8, 13.4)
            cubic(18.8, 17.8, 16.0, 21.2, 12.0, 21.2)
            close()
        }
    val MOON =
        icon("moon") {
            move(19.6, 15.4)
            cubic(17.8, 19.0, 14.6, 20.8, 11.2, 20.8)
            cubic(6.4, 20.8, 3.2, 17.2, 3.2, 12.4)
            cubic(3.2, 7.8, 6.2, 4.2, 10.8, 3.4)
            cubic(8.8, 5.6, 7.8, 8.2, 7.8, 11.0)
            cubic(7.8, 15.8, 11.4, 19.0, 15.8, 19.0)
            cubic(17.2, 19.0, 18.6, 18.4, 19.6, 15.4)
            close()
        }
    val SUN =
        icon("sun") {
            circle(12.0, 12.0, 4.2)
            for (i in 0 until 8) {
                val a = i * PI / 4.0
                val inner = Vec2(12.0, 12.0) + Vec2.fromPolar(a, 6.6)
                val outer = Vec2(12.0, 12.0) + Vec2.fromPolar(a, 9.4)
                move(inner.x, inner.y)
                line(outer.x, outer.y)
            }
        }
    val THUMBS_UP =
        icon("thumbs-up") {
            move(7.2, 20.6)
            line(7.2, 10.8)
            move(7.2, 11.4)
            cubic(9.6, 10.8, 11.0, 8.6, 11.8, 5.2)
            quad(12.1, 3.8, 13.4, 3.9)
            quad(14.8, 4.0, 14.6, 5.8)
            line(14.0, 9.2)
            line(19.2, 9.2)
            quad(20.6, 9.2, 20.3, 10.8)
            line(18.8, 18.6)
            quad(18.5, 20.6, 16.6, 20.6)
            line(7.2, 20.6)
        }
    val EYE =
        icon("eye") {
            move(2.8, 12.0)
            cubic(5.6, 6.8, 8.8, 4.6, 12.0, 4.6)
            cubic(15.2, 4.6, 18.4, 6.8, 21.2, 12.0)
            cubic(18.4, 17.2, 15.2, 19.4, 12.0, 19.4)
            cubic(8.8, 19.4, 5.6, 17.2, 2.8, 12.0)
            close()
            circle(12.0, 12.0, 3.3)
        }
    val LOCK =
        icon("lock") {
            rect(5.2, 10.6, 13.6, 9.6)
            move(8.2, 10.6)
            line(8.2, 7.6)
            cubic(8.2, 5.0, 9.9, 3.4, 12.0, 3.4)
            cubic(14.1, 3.4, 15.8, 5.0, 15.8, 7.6)
            line(15.8, 10.6)
            circle(12.0, 15.4, 1.6)
        }
    val GIFT =
        icon("gift") {
            rect(4.0, 10.4, 16.0, 4.0)
            move(5.6, 14.4)
            line(5.6, 20.4)
            line(18.4, 20.4)
            line(18.4, 14.4)
            move(12.0, 10.4)
            line(12.0, 20.4)
            move(12.0, 10.4)
            cubic(9.0, 10.4, 6.8, 8.8, 6.8, 6.8)
            cubic(6.8, 5.0, 8.2, 3.8, 9.6, 4.2)
            cubic(11.4, 4.7, 12.0, 7.2, 12.0, 10.4)
            cubic(12.0, 7.2, 12.6, 4.7, 14.4, 4.2)
            cubic(15.8, 3.8, 17.2, 5.0, 17.2, 6.8)
            cubic(17.2, 8.8, 15.0, 10.4, 12.0, 10.4)
        }
    val ROCKET =
        icon("rocket") {
            move(12.0, 2.8)
            cubic(15.6, 5.6, 17.2, 9.6, 16.8, 14.2)
            line(12.0, 17.4)
            line(7.2, 14.2)
            cubic(6.8, 9.6, 8.4, 5.6, 12.0, 2.8)
            close()
            circle(12.0, 9.6, 2.2)
            move(7.2, 13.4)
            cubic(5.0, 15.0, 4.2, 17.6, 4.4, 20.2)
            line(8.2, 17.8)
            move(16.8, 13.4)
            cubic(19.0, 15.0, 19.8, 17.6, 19.6, 20.2)
            line(15.8, 17.8)
            move(10.2, 18.6)
            quad(12.0, 21.6, 13.8, 18.6)
        }
    val SHIELD =
        icon("shield") {
            move(12.0, 3.0)
            line(19.0, 5.4)
            line(19.0, 11.4)
            cubic(19.0, 16.2, 16.0, 19.4, 12.0, 21.2)
            cubic(8.0, 19.4, 5.0, 16.2, 5.0, 11.4)
            line(5.0, 5.4)
            close()
            move(8.8, 11.8)
            line(11.2, 14.2)
            line(15.4, 9.6)
        }
    val COFFEE =
        icon("coffee") {
            move(4.6, 9.2)
            line(17.4, 9.2)
            line(16.4, 19.6)
            line(5.6, 19.6)
            close()
            move(17.4, 11.0)
            cubic(20.2, 11.0, 21.2, 12.6, 20.6, 14.4)
            cubic(20.0, 16.2, 18.2, 16.8, 16.9, 16.6)
            move(8.2, 5.8)
            quad(7.2, 4.4, 8.2, 3.0)
            move(12.2, 5.8)
            quad(11.2, 4.4, 12.2, 3.0)
        }
    val BRAIN =
        icon("brain") {
            move(12.0, 4.2)
            line(12.0, 19.8)
            move(12.0, 4.2)
            cubic(9.4, 2.8, 6.2, 4.4, 6.0, 7.2)
            cubic(4.0, 8.2, 3.4, 11.0, 4.8, 12.8)
            cubic(3.8, 15.4, 5.6, 18.2, 8.2, 18.4)
            cubic(9.2, 20.0, 11.0, 20.2, 12.0, 19.8)
            move(12.0, 4.2)
            cubic(14.6, 2.8, 17.8, 4.4, 18.0, 7.2)
            cubic(20.0, 8.2, 20.6, 11.0, 19.2, 12.8)
            cubic(20.2, 15.4, 18.4, 18.2, 15.8, 18.4)
            cubic(14.8, 20.0, 13.0, 20.2, 12.0, 19.8)
        }
    val LEAF =
        icon("leaf") {
            move(5.2, 18.8)
            cubic(5.2, 10.4, 10.4, 4.8, 19.6, 4.4)
            cubic(19.4, 13.6, 14.6, 19.0, 7.6, 19.2)
            line(5.2, 18.8)
            close()
            move(5.2, 18.8)
            cubic(8.0, 14.0, 12.0, 10.0, 16.4, 7.4)
        }
    val CLOCK_ALARM =
        icon("alarm") {
            circle(12.0, 13.2, 7.4)
            move(12.0, 9.2)
            line(12.0, 13.4)
            line(15.0, 15.2)
            move(4.6, 3.4)
            line(7.2, 6.2)
            move(19.4, 3.4)
            line(16.8, 6.2)
        }
    val FOOTPRINTS =
        icon("footprints") {
            move(8.4, 4.2)
            cubic(6.6, 4.2, 5.4, 6.2, 5.6, 9.0)
            cubic(5.8, 11.8, 7.2, 13.2, 8.6, 13.0)
            cubic(10.0, 12.8, 10.8, 10.6, 10.6, 7.8)
            cubic(10.4, 5.4, 9.8, 4.2, 8.4, 4.2)
            close()
            move(15.8, 10.8)
            cubic(14.0, 10.8, 12.8, 12.8, 13.0, 15.6)
            cubic(13.2, 18.4, 14.6, 19.8, 16.0, 19.6)
            cubic(17.4, 19.4, 18.2, 17.2, 18.0, 14.4)
            cubic(17.8, 12.0, 17.2, 10.8, 15.8, 10.8)
            close()
        }

    val ALL: List<IconDef> =
        listOf(
            PLAY,
            PAUSE,
            CHECK,
            X,
            HEART,
            STAR,
            BELL,
            CLOCK,
            CALENDAR,
            CHART,
            TRENDING,
            LIGHTBULB,
            TARGET,
            ZAP,
            BOOK,
            MUSIC,
            CAMERA,
            MESSAGE,
            HOME,
            USER,
            SEARCH,
            SETTINGS,
            DOWNLOAD,
            SHARE,
            FLAME,
            MOON,
            SUN,
            THUMBS_UP,
            EYE,
            LOCK,
            GIFT,
            ROCKET,
            SHIELD,
            COFFEE,
            BRAIN,
            LEAF,
            CLOCK_ALARM,
            FOOTPRINTS,
        )

    fun byName(name: String): IconDef? = ALL.firstOrNull { it.name == name }
}

/** Animated icon: draw-on reveal + pop scale + optional idle bob. */
class AnimatedIcon(
    private val icon: IconDef,
    private val center: Vec2,
    private val size: Double = 72.0,
    private val color: Rgba = Rgba.WHITE,
    private val strokeWidth: Double = 2.4,
) {
    private val subpaths: List<List<Vec2>> = flattenPath(icon.segments)
    private val totalLength: Double = subpaths.sumOf { PathMath.length(it) }

    fun commandsAt(
        t: Double,
        revealSeconds: Double = 0.7,
        delay: Double = 0.0,
    ): List<DrawCommand> {
        val local = t - delay
        if (local < 0.0) return emptyList()
        val reveal = Easing.OUT_CUBIC.apply(windowProgress(local, 0.0, revealSeconds))
        val pop = SpringSpec.SNAPPY.valueAt(local, 0.72, 1.0)
        val bob = if (local > revealSeconds) sin((local - revealSeconds) * 2.2) * 1.6 else 0.0
        val scale = size / 24.0 * pop

        fun map(p: Vec2): Vec2 = center + Vec2((p.x - 12.0) * scale, (p.y - 12.0) * scale + bob)
        var budget = totalLength * reveal
        val out = ArrayList<DrawCommand>()
        for (sub in subpaths) {
            val len = PathMath.length(sub)
            if (budget <= 0.0) break
            val frac = min(1.0, budget / max(1e-9, len))
            val visible = PathMath.prefix(sub, frac).map(::map)
            if (visible.size >= 2) {
                out.add(
                    DrawCommand.Polyline(
                        visible,
                        false,
                        Paint(color, strokeWidth = strokeWidth * pop, filled = false),
                    ),
                )
            }
            budget -= len
        }
        return out
    }

    fun frameAt(t: Double): MotionFrame = MotionFrame(t, commandsAt(t), "icon-${icon.name}")
}

/** Icon grid entrance: staggered pop-in, used for feature lists. */
fun iconGridFrame(
    icons: List<IconDef>,
    box: Rect2,
    columns: Int,
    t: Double,
    color: Rgba = Rgba.WHITE,
    iconSize: Double = 54.0,
): MotionFrame {
    val b = FrameBuilder()
    val rows = (icons.size + columns - 1) / columns
    val cellW = box.width / columns
    val cellH = box.height / max(1, rows)
    icons.forEachIndexed { i, icon ->
        val col = i % columns
        val row = i / columns
        val center = Vec2(box.left + cellW * (col + 0.5), box.top + cellH * (row + 0.5))
        val animated = AnimatedIcon(icon, center, iconSize, color)
        b.addAll(animated.commandsAt(t, delay = i * 0.09))
    }
    return b.build(t, "icon-grid")
}

/**
 * Idea 30: stroke styles over the same geometry. Chalk (jitter + broken
 * alpha + dust), line-art (clean thin), comic (thick outline, halftone
 * fill, speed lines). Jitter is seeded noise, never wall-clock random.
 */
enum class StrokeStyle { CHALK, LINE_ART, COMIC, NEON, PENCIL, MARKER }

data class StyleSpec(
    val style: StrokeStyle,
    val strokeWidth: Double,
    val jitter: Double,
    val alpha: Double,
    val passes: Int,
    val glow: Boolean,
)

fun styleSpec(style: StrokeStyle): StyleSpec =
    when (style) {
        StrokeStyle.CHALK -> StyleSpec(style, 3.0, 1.5, 0.88, 2, false)
        StrokeStyle.LINE_ART -> StyleSpec(style, 1.6, 0.0, 1.0, 1, false)
        StrokeStyle.COMIC -> StyleSpec(style, 4.2, 0.5, 1.0, 1, false)
        StrokeStyle.NEON -> StyleSpec(style, 2.6, 0.0, 1.0, 3, true)
        StrokeStyle.PENCIL -> StyleSpec(style, 1.8, 0.9, 0.78, 3, false)
        StrokeStyle.MARKER -> StyleSpec(style, 5.2, 0.25, 0.92, 1, false)
    }

/** Applies a stroke style to a polyline, returning layered commands. */
fun styledStroke(
    points: List<Vec2>,
    color: Rgba,
    style: StrokeStyle,
    seed: Long = 4L,
    boilFrame: Int = 0,
): List<DrawCommand> {
    val spec = styleSpec(style)
    if (points.size < 2) return emptyList()
    val out = ArrayList<DrawCommand>()
    // Resample so jitter has vertices to displace.
    val dense = PathMath.resample(points, max(points.size, min(160, points.size * 4)))
    for (pass in 0 until spec.passes) {
        val noise = Noise2D(seed + pass * 977L + boilFrame * 131L)
        val jittered =
            dense.mapIndexed { i, p ->
                if (spec.jitter <= 0.0) {
                    p
                } else {
                    val n = noise.value(i * 0.32, pass * 7.0)
                    val m = noise.value(pass * 3.0, i * 0.32)
                    p + Vec2(n, m) * spec.jitter
                }
            }
        val alpha =
            when (style) {
                StrokeStyle.NEON ->
                    if (pass == 0) {
                        0.22
                    } else if (pass == 1) {
                        0.45
                    } else {
                        1.0
                    }
                StrokeStyle.PENCIL -> spec.alpha / spec.passes * 1.7
                StrokeStyle.CHALK -> spec.alpha - pass * 0.24
                else -> spec.alpha
            }
        val width =
            when (style) {
                StrokeStyle.NEON -> spec.strokeWidth * (3.2 - pass * 1.05)
                StrokeStyle.CHALK -> spec.strokeWidth - pass * 0.9
                else -> spec.strokeWidth
            }
        val passColor =
            if (style == StrokeStyle.NEON && pass == spec.passes - 1) {
                Rgba.WHITE.scaleAlpha(alpha)
            } else {
                color.scaleAlpha(alpha)
            }
        if (style == StrokeStyle.CHALK) {
            // Broken chalk: draw only seeded segments of the stroke.
            var i = 0
            while (i < jittered.size - 1) {
                val runLength = 3 + (hash01(seed, i.toLong(), pass.toLong()) * 7).toInt()
                val end = min(jittered.size - 1, i + runLength)
                if (hash01(seed + 55, i.toLong()) > 0.16) {
                    out.add(
                        DrawCommand.Polyline(
                            jittered.subList(i, end + 1),
                            false,
                            Paint(passColor, width, filled = false),
                        ),
                    )
                }
                i = end + 1
            }
        } else {
            out.add(
                DrawCommand.Polyline(
                    jittered,
                    false,
                    Paint(passColor, max(0.6, width), filled = false),
                ),
            )
        }
    }
    if (style == StrokeStyle.CHALK) {
        // Chalk dust specks along the stroke.
        val rng = Rng(seed + boilFrame)
        repeat(min(48, dense.size)) {
            val p = dense[rng.rangeInt(0, dense.size)]
            val dust = p + Vec2(rng.gaussian(0.0, 3.4), rng.gaussian(0.0, 3.4))
            out.add(
                DrawCommand.Circle(
                    dust,
                    0.7 + rng.nextDouble() * 1.1,
                    Paint(color.scaleAlpha(0.16 + rng.nextDouble() * 0.2)),
                ),
            )
        }
    }
    return out
}

/** Halftone dot fill inside a polygon (comic style), clipped by point-in-poly. */
fun halftoneFill(
    polygon: List<Vec2>,
    color: Rgba,
    spacing: Double = 11.0,
    dotRadius: Double = 2.6,
    angle: Double = 0.42,
): List<DrawCommand> {
    val bounds = PathMath.bounds(polygon) ?: return emptyList()
    val out = ArrayList<DrawCommand>()
    val diag = max(bounds.width, bounds.height) * 1.5
    val center = bounds.center
    var row = 0
    var v = -diag / 2.0
    while (v <= diag / 2.0) {
        var u = -diag / 2.0 + if (row % 2 == 0) 0.0 else spacing / 2.0
        while (u <= diag / 2.0) {
            val p = center + Vec2(u, v).rotate(angle)
            if (PathMath.pointInPolygon(p, polygon)) {
                val shade = 0.55 + 0.45 * clamp01((p.y - bounds.top) / max(1.0, bounds.height))
                out.add(
                    DrawCommand.Circle(
                        p,
                        dotRadius * shade,
                        Paint(color.scaleAlpha(0.5)),
                    ),
                )
            }
            u += spacing
        }
        v += spacing * 0.87
        row++
    }
    return out
}

/** Cross-hatch fill for pencil/chalk shading. */
fun hatchFill(
    polygon: List<Vec2>,
    color: Rgba,
    spacing: Double = 8.0,
    angle: Double = 0.7,
    cross: Boolean = false,
): List<DrawCommand> {
    val bounds = PathMath.bounds(polygon) ?: return emptyList()
    val out = ArrayList<DrawCommand>()

    fun hatch(angleRad: Double) {
        val dir = Vec2.fromPolar(angleRad, 1.0)
        val normal = dir.perpendicular()
        val diag = max(bounds.width, bounds.height) * 1.6
        var offset = -diag / 2.0
        while (offset <= diag / 2.0) {
            val mid = bounds.center + normal * offset
            val a = mid - dir * diag / 2.0
            val b = mid + dir * diag / 2.0
            // Sample along the line, keep runs inside the polygon.
            val steps = 90
            var runStart: Vec2? = null
            for (i in 0..steps) {
                val p = a.lerpTo(b, i.toDouble() / steps)
                val inside = PathMath.pointInPolygon(p, polygon)
                if (inside && runStart == null) runStart = p
                if ((!inside || i == steps) && runStart != null) {
                    out.add(
                        DrawCommand.Line(
                            runStart,
                            p,
                            Paint(color.scaleAlpha(0.55), 1.2, false),
                        ),
                    )
                    runStart = null
                }
            }
            offset += spacing
        }
    }
    hatch(angle)
    if (cross) hatch(angle + PI / 2.0)
    return out
}

/** Comic panel frame: thick border, corner burst, speed lines. */
fun comicPanelFrame(
    box: Rect2,
    t: Double,
    burstText: String = "",
    seed: Long = 6L,
): MotionFrame {
    val b = FrameBuilder()
    val border = PathMath.roundedRect(box, 10.0)
    b.addAll(styledStroke(border + border.first(), Rgba.WHITE, StrokeStyle.COMIC, seed))
    // Speed lines converging to center, length pulsing.
    val rng = Rng(seed)
    repeat(26) { i ->
        val angle = i / 26.0 * TAU + hashSigned(seed, i.toLong()) * 0.08
        val outer =
            box.center +
                Vec2.fromPolar(
                    angle,
                    max(box.width, box.height) * 0.62,
                )
        val pulse = 0.72 + 0.28 * sin(t * 6.0 + i * 1.3)
        val inner =
            box.center +
                Vec2.fromPolar(
                    angle,
                    max(box.width, box.height) * 0.62 * (1.0 - 0.34 * pulse),
                )
        b.line(inner, outer, Paint(Rgba.WHITE.scaleAlpha(0.35), 2.0, false))
    }
    if (burstText.isNotEmpty()) {
        val pop = SpringSpec.BOUNCY.valueAt(t, 0.0, 1.0)
        val burstCenter = Vec2(box.right - 52.0, box.top + 46.0)
        val burst = PathMath.star(burstCenter, 46.0 * pop, 30.0 * pop, 9, t * 0.15)
        b.polygon(burst, Paint(Rgba.fromHex("#FFC300")))
        b.polyline(burst, Paint(Rgba.BLACK, 2.6, false), closed = true)
        b.text(
            burstText,
            burstCenter - Vec2(burstText.length * 5.4, -6.0),
            19.0,
            Paint(Rgba.BLACK),
            rotation = -0.10,
            bold = true,
        )
    }
    return b.build(t, "comic-panel")
}

/** Chalkboard scene helper: dark board, chalk title underline, dust. */
fun chalkboardFrame(
    box: Rect2,
    title: String,
    t: Double,
    seed: Long = 12L,
): MotionFrame {
    val b = FrameBuilder()
    b.rect(box, Paint(Rgba.fromHex("#20342B")))
    val frame = PathMath.roundedRect(box.inset(7.0, 7.0), 8.0)
    b.addAll(
        styledStroke(
            frame + frame.first(),
            Rgba(1.0, 1.0, 1.0, 0.5),
            StrokeStyle.CHALK,
            seed,
            boilFrame = (t * 9.0).toInt(),
        ),
    )
    val reveal = clamp01(t / 0.8)
    b.text(
        title,
        Vec2(box.center.x - title.length * 11.0, box.top + 74.0),
        38.0,
        Paint(Rgba.WHITE.scaleAlpha(reveal)),
        bold = true,
    )
    val underline =
        listOf(
            Vec2(box.center.x - title.length * 11.0, box.top + 90.0),
            Vec2(box.center.x + title.length * 11.0, box.top + 90.0),
        )
    b.addAll(
        styledStroke(
            PathMath.prefix(underline, windowProgress(t, 0.5, 0.6)),
            Rgba.fromHex("#FFC300"),
            StrokeStyle.CHALK,
            seed + 1,
        ),
    )
    return b.build(t, "chalkboard")
}

/**
 * Idea 31: fake isometric. Projection + painter's algorithm + 3-tone
 * shading. Cubes, stacked bars, little city that builds up.
 */
data class IsoPoint(
    val x: Double,
    val y: Double,
    val z: Double,
) {
    operator fun plus(o: IsoPoint): IsoPoint = IsoPoint(x + o.x, y + o.y, z + o.z)
}

class IsoProjector(
    private val origin: Vec2,
    private val tileW: Double = 34.0,
    private val tileH: Double = 17.0,
    private val unitZ: Double = 30.0,
) {
    fun project(p: IsoPoint): Vec2 =
        Vec2(
            origin.x + (p.x - p.y) * tileW / 2.0,
            origin.y + (p.x + p.y) * tileH / 2.0 - p.z * unitZ,
        )

    /** Cube faces (top, left, right) as polygons with tone factors. */
    fun cubeFaces(
        at: IsoPoint,
        size: Double = 1.0,
        height: Double = 1.0,
    ): List<Pair<List<Vec2>, Double>> {
        val x = at.x
        val y = at.y
        val z = at.z
        val s = size
        val h = height
        val top =
            listOf(
                project(IsoPoint(x, y, z + h)),
                project(IsoPoint(x + s, y, z + h)),
                project(IsoPoint(x + s, y + s, z + h)),
                project(IsoPoint(x, y + s, z + h)),
            )
        val left =
            listOf(
                project(IsoPoint(x, y + s, z + h)),
                project(IsoPoint(x + s, y + s, z + h)),
                project(IsoPoint(x + s, y + s, z)),
                project(IsoPoint(x, y + s, z)),
            )
        val right =
            listOf(
                project(IsoPoint(x + s, y, z + h)),
                project(IsoPoint(x + s, y + s, z + h)),
                project(IsoPoint(x + s, y + s, z)),
                project(IsoPoint(x + s, y, z)),
            )
        return listOf(top to 1.0, left to 0.68, right to 0.84)
    }

    fun depthKey(p: IsoPoint): Double = p.x + p.y + p.z * 0.01
}

data class IsoBox(
    val at: IsoPoint,
    val height: Double,
    val color: Rgba,
    val label: String = "",
)

class IsoSceneEngine(
    private val origin: Vec2,
    private val boxes: List<IsoBox>,
    private val tileW: Double = 34.0,
) {
    fun frameAt(t: Double): MotionFrame {
        val projector = IsoProjector(origin, tileW, tileW / 2.0, tileW * 0.88)
        val b = FrameBuilder()
        // Ground grid.
        val extent = 6
        for (i in 0..extent) {
            b.line(
                projector.project(IsoPoint(i.toDouble(), 0.0, 0.0)),
                projector.project(IsoPoint(i.toDouble(), extent.toDouble(), 0.0)),
                Paint(Rgba(1.0, 1.0, 1.0, 0.12), 1.0, false),
            )
            b.line(
                projector.project(IsoPoint(0.0, i.toDouble(), 0.0)),
                projector.project(IsoPoint(extent.toDouble(), i.toDouble(), 0.0)),
                Paint(Rgba(1.0, 1.0, 1.0, 0.12), 1.0, false),
            )
        }
        val sorted = boxes.sortedBy { projector.depthKey(it.at) }
        sorted.forEachIndexed { index, box ->
            val grow = Easing.OUT_BACK.apply(windowProgress(t, index * 0.07, 0.65))
            if (grow <= 0.0) return@forEachIndexed
            val height = box.height * grow
            for ((face, tone) in projector.cubeFaces(box.at, 1.0, height)) {
                val shaded =
                    Rgba(
                        box.color.r * tone,
                        box.color.g * tone,
                        box.color.b * tone,
                        box.color.a,
                    )
                b.polygon(face, Paint(shaded))
                b.polyline(face, Paint(Rgba(0.0, 0.0, 0.0, 0.22), 1.1, false), closed = true)
            }
            if (box.label.isNotEmpty() && grow >= 1.0) {
                val topCenter =
                    projector.project(
                        IsoPoint(box.at.x + 0.5, box.at.y + 0.5, height),
                    )
                b.text(
                    box.label,
                    topCenter - Vec2(box.label.length * 4.0, 8.0),
                    14.0,
                    Paint(Rgba.WHITE),
                    bold = true,
                )
            }
        }
        return b.build(t, "iso-scene")
    }

    companion object {
        /** Isometric bar chart from data. */
        fun bars(
            data: List<Datum>,
            origin: Vec2,
            maxHeight: Double = 3.4,
            style: ChartStyle = ChartStyle(),
        ): IsoSceneEngine {
            val maxValue = max(1e-9, data.maxOfOrNull { it.value } ?: 1.0)
            val boxes =
                data.mapIndexed { i, d ->
                    IsoBox(
                        at = IsoPoint(i * 1.35, 0.6, 0.0),
                        height = max(0.12, d.value / maxValue * maxHeight),
                        color = style.colorFor(i, d),
                        label = formatCompact(d.value),
                    )
                }
            return IsoSceneEngine(origin, boxes)
        }

        /** Seeded little city: grid of buildings with lit windows. */
        fun cityFrame(
            origin: Vec2,
            t: Double,
            seed: Long = 18L,
            gridSize: Int = 5,
        ): MotionFrame {
            val rng = Rng(seed)
            val palette =
                listOf(
                    Rgba.fromHex("#4361EE"),
                    Rgba.fromHex("#3A0CA3"),
                    Rgba.fromHex("#4CC9F0"),
                    Rgba.fromHex("#7209B7"),
                    Rgba.fromHex("#560BAD"),
                )
            val boxes = ArrayList<IsoBox>()
            for (gx in 0 until gridSize) {
                for (gy in 0 until gridSize) {
                    if (rng.nextDouble() < 0.16) continue
                    boxes.add(
                        IsoBox(
                            at = IsoPoint(gx * 1.25, gy * 1.25, 0.0),
                            height = 0.5 + rng.nextDouble().pow(1.6) * 3.1,
                            color = palette[rng.rangeInt(0, palette.size)],
                        ),
                    )
                }
            }
            val scene = IsoSceneEngine(origin, boxes, tileW = 30.0)
            val frame = scene.frameAt(t)
            // Lit windows flicker deterministically on front faces.
            val b = FrameBuilder()
            b.addAll(frame.commands)
            val projector = IsoProjector(origin, 30.0, 15.0, 26.4)
            boxes.forEachIndexed { bi, box ->
                val grow = Easing.OUT_BACK.apply(windowProgress(t, bi * 0.07, 0.65))
                if (grow < 1.0) return@forEachIndexed
                val floors = max(1, (box.height * 2.2).toInt())
                for (floor in 0 until floors) {
                    for (col in 0 until 2) {
                        val lit = hash01(seed, (bi * 100 + floor * 10 + col).toLong()) > 0.45
                        if (!lit) continue
                        val flicker = 0.75 + 0.25 * sin(t * 2.0 + bi + floor * 1.7)
                        val p =
                            projector.project(
                                IsoPoint(
                                    box.at.x + 0.24 + col * 0.42,
                                    box.at.y + 1.0,
                                    0.28 + floor * 0.42,
                                ),
                            )
                        b.rect(
                            Rect2(p.x - 2.2, p.y - 2.8, 4.4, 5.6),
                            Paint(Rgba.fromHex("#FFC300").scaleAlpha(0.85 * flicker)),
                            cornerRadius = 1.0,
                        )
                    }
                }
            }
            return b.build(t, "iso-city")
        }
    }
}

private fun Double.pow(e: Double): Double = Math.pow(this, e)

/**
 * Idea 32: vector presenter with pivots, expressions and gestures as data.
 * Deliberately generic (round head, simple body) so accounts skin it;
 * the full character system lives in its own package (ideas 64-67).
 */
enum class Expression { NEUTRAL, HAPPY, SURPRISED, THINKING, EXCITED, SLEEPY, WINK }

enum class Gesture { IDLE, WAVE, POINT_UP, POINT_SIDE, THUMBS_UP, SHRUG, CLAP, THINK }

data class PresenterPose(
    val headCenter: Vec2,
    val headRadius: Double,
    val shoulderL: Vec2,
    val shoulderR: Vec2,
    val elbowL: Vec2,
    val elbowR: Vec2,
    val handL: Vec2,
    val handR: Vec2,
    val hipCenter: Vec2,
    val blink: Double, // 0 open .. 1 closed
    val mouthOpen: Double,
    val browRaise: Double,
)

class PresenterEngine(
    private val center: Vec2,
    private val height: Double = 230.0,
    private val bodyColor: Rgba = Rgba.fromHex("#4361EE"),
    private val skinColor: Rgba = Rgba.fromHex("#FFD6B3"),
    private val accentColor: Rgba = Rgba.fromHex("#FFC300"),
) {
    fun poseAt(
        t: Double,
        gesture: Gesture = Gesture.IDLE,
        expression: Expression = Expression.NEUTRAL,
        talkAmount: Double = 0.0,
    ): PresenterPose {
        val bob = sin(t * 1.9) * height * 0.008
        val breathe = sin(t * 1.25) * height * 0.006
        val headR = height * 0.16
        val headCenter = center + Vec2(sin(t * 0.8) * 2.0, -height * 0.34 + bob)
        val shoulderY = center.y - height * 0.13 + bob + breathe
        val shoulderL = Vec2(center.x - height * 0.17, shoulderY)
        val shoulderR = Vec2(center.x + height * 0.17, shoulderY)
        val hipCenter = Vec2(center.x, center.y + height * 0.20)
        val upperArm = height * 0.17
        val foreArm = height * 0.16

        fun arm(
            shoulder: Vec2,
            upperAngle: Double,
            foreAngle: Double,
        ): Pair<Vec2, Vec2> {
            val elbow = shoulder + Vec2.fromPolar(upperAngle, upperArm)
            val hand = elbow + Vec2.fromPolar(foreAngle, foreArm)
            return elbow to hand
        }
        val sway = sin(t * 1.9) * 0.06
        val (elbowL, handL, elbowR, handR) =
            when (gesture) {
                Gesture.IDLE -> {
                    val l = arm(shoulderL, PI * 0.62 + sway, PI * 0.55 + sway)
                    val r = arm(shoulderR, PI * 0.38 - sway, PI * 0.45 - sway)
                    Quad(l.first, l.second, r.first, r.second)
                }
                Gesture.WAVE -> {
                    val l = arm(shoulderL, PI * 0.62, PI * 0.55)
                    val waveAngle = -PI * 0.42 + sin(t * 9.0) * 0.42
                    val r = arm(shoulderR, -PI * 0.38, waveAngle)
                    Quad(l.first, l.second, r.first, r.second)
                }
                Gesture.POINT_UP -> {
                    val l = arm(shoulderL, PI * 0.62, PI * 0.55)
                    val r = arm(shoulderR, -PI * 0.34, -PI * 0.50)
                    Quad(l.first, l.second, r.first, r.second)
                }
                Gesture.POINT_SIDE -> {
                    val l = arm(shoulderL, PI * 0.62, PI * 0.55)
                    val r = arm(shoulderR, -0.08, -0.05 + sin(t * 3.2) * 0.05)
                    Quad(l.first, l.second, r.first, r.second)
                }
                Gesture.THUMBS_UP -> {
                    val l = arm(shoulderL, PI * 0.62, PI * 0.55)
                    val r = arm(shoulderR, PI * 0.30, -PI * 0.42)
                    Quad(l.first, l.second, r.first, r.second)
                }
                Gesture.SHRUG -> {
                    val lift = 0.5 + 0.5 * sin(t * 2.6)
                    val l = arm(shoulderL, PI * (0.72 - lift * 0.16), PI * (0.95 - lift * 0.2))
                    val r = arm(shoulderR, PI * (0.28 + lift * 0.16), PI * (0.05 + lift * 0.2))
                    Quad(l.first, l.second, r.first, r.second)
                }
                Gesture.CLAP -> {
                    val clap = abs(sin(t * 7.5)) * 0.30
                    val l = arm(shoulderL, PI * 0.45, PI * (0.08 + clap))
                    val r = arm(shoulderR, PI * 0.55, PI * (0.92 - clap))
                    Quad(l.first, l.second, r.first, r.second)
                }
                Gesture.THINK -> {
                    val l = arm(shoulderL, PI * 0.58, PI * 0.30)
                    val r = arm(shoulderR, PI * 0.42, -PI * 0.72)
                    Quad(l.first, l.second, r.first, r.second)
                }
            }
        // Blink every ~3.4s, 140ms closure, seeded phase.
        val blinkPhase = wrap01(t / 3.4 + 0.31)
        val blink =
            if (expression == Expression.SLEEPY) {
                0.82
            } else if (blinkPhase < 0.045) {
                sin(blinkPhase / 0.045 * PI)
            } else {
                0.0
            }
        val mouth =
            when (expression) {
                Expression.SURPRISED -> 0.85
                Expression.EXCITED -> 0.55 + 0.3 * abs(sin(t * 6.0))
                else -> clamp01(talkAmount) * (0.35 + 0.65 * abs(sin(t * 11.0)))
            }
        val brow =
            when (expression) {
                Expression.SURPRISED, Expression.EXCITED -> 1.0
                Expression.THINKING -> 0.45
                Expression.SLEEPY -> -0.5
                else -> 0.0
            }
        return PresenterPose(
            headCenter = headCenter,
            headRadius = headR,
            shoulderL = shoulderL,
            shoulderR = shoulderR,
            elbowL = elbowL,
            elbowR = elbowR,
            handL = handL,
            handR = handR,
            hipCenter = hipCenter,
            blink = blink,
            mouthOpen = mouth,
            browRaise = brow,
        )
    }

    private data class Quad(
        val a: Vec2,
        val b: Vec2,
        val c: Vec2,
        val d: Vec2,
    )

    fun frameAt(
        t: Double,
        gesture: Gesture = Gesture.IDLE,
        expression: Expression = Expression.NEUTRAL,
        talkAmount: Double = 0.0,
    ): MotionFrame {
        val pose = poseAt(t, gesture, expression, talkAmount)
        val b = FrameBuilder()
        // Ground shadow.
        b.add(
            DrawCommand.Ellipse(
                Vec2(center.x, center.y + height * 0.52),
                height * 0.30,
                height * 0.045,
                0.0,
                Paint(Rgba(0.0, 0.0, 0.0, 0.28)),
            ),
        )
        // Legs + shoes.
        val legSpread = height * 0.10
        val footY = center.y + height * 0.50
        for (sign in listOf(-1.0, 1.0)) {
            val hip = pose.hipCenter + Vec2(sign * legSpread * 0.55, 0.0)
            val knee = Vec2(center.x + sign * legSpread, center.y + height * 0.36)
            val foot = Vec2(center.x + sign * legSpread * 1.15, footY)
            b.polyline(
                listOf(hip, knee, foot),
                Paint(bodyColor.darken(0.35), strokeWidth = height * 0.055, filled = false),
            )
            b.add(
                DrawCommand.Ellipse(
                    foot + Vec2(sign * 4.0, 1.0),
                    height * 0.045,
                    height * 0.020,
                    0.0,
                    Paint(Rgba.fromHex("#14161F")),
                ),
            )
        }
        // Torso (rounded trapezoid).
        val torso =
            listOf(
                pose.shoulderL + Vec2(-height * 0.035, -height * 0.02),
                pose.shoulderR + Vec2(height * 0.035, -height * 0.02),
                pose.hipCenter + Vec2(height * 0.15, height * 0.05),
                pose.hipCenter + Vec2(-height * 0.15, height * 0.05),
            )
        b.polygon(torso, Paint(bodyColor))
        // Chest accent stripe + badge.
        b.line(
            pose.shoulderL.lerpTo(pose.hipCenter, 0.34) + Vec2(-height * 0.02, 0.0),
            pose.shoulderR.lerpTo(pose.hipCenter, 0.34) + Vec2(height * 0.02, 0.0),
            Paint(accentColor, strokeWidth = height * 0.022, filled = false),
        )
        b.circle(
            Vec2(center.x, center.y - height * 0.02),
            height * 0.035,
            Paint(accentColor),
        )

        // Arms (sleeve + hand).
        fun drawArm(
            shoulder: Vec2,
            elbow: Vec2,
            hand: Vec2,
        ) {
            b.polyline(
                listOf(shoulder, elbow),
                Paint(bodyColor.darken(0.12), strokeWidth = height * 0.052, filled = false),
            )
            b.polyline(
                listOf(elbow, hand),
                Paint(skinColor, strokeWidth = height * 0.040, filled = false),
            )
            b.circle(hand, height * 0.034, Paint(skinColor))
        }
        drawArm(pose.shoulderL, pose.elbowL, pose.handL)
        drawArm(pose.shoulderR, pose.elbowR, pose.handR)
        // Neck + head.
        b.rect(
            Rect2(
                pose.headCenter.x - height * 0.035,
                pose.headCenter.y + pose.headRadius * 0.72,
                height * 0.07,
                height * 0.09,
            ),
            Paint(skinColor.darken(0.08)),
        )
        b.circle(pose.headCenter, pose.headRadius, Paint(skinColor))
        // Hair cap.
        val hair =
            (0..28).map { i ->
                val a = PI + i / 28.0 * PI
                pose.headCenter + Vec2.fromPolar(a, pose.headRadius * 1.01) +
                    Vec2(0.0, -pose.headRadius * 0.10)
            }
        b.polygon(
            hair +
                listOf(
                    pose.headCenter + Vec2(pose.headRadius * 0.9, -pose.headRadius * 0.28),
                    pose.headCenter + Vec2(-pose.headRadius * 0.9, -pose.headRadius * 0.28),
                ),
            Paint(Rgba.fromHex("#23202B")),
        )
        // Headphones (presenter staple): band + cups.
        val band =
            (0..30).map { i ->
                val a = PI * 0.96 + i / 30.0 * PI * 1.08
                pose.headCenter + Vec2.fromPolar(a, pose.headRadius * 1.10)
            }
        b.polyline(band, Paint(accentColor, strokeWidth = height * 0.020, filled = false))
        for (sign in listOf(-1.0, 1.0)) {
            val cup = pose.headCenter + Vec2(sign * pose.headRadius * 1.02, pose.headRadius * 0.05)
            b.add(
                DrawCommand.Ellipse(
                    cup,
                    height * 0.030,
                    height * 0.052,
                    0.0,
                    Paint(accentColor),
                ),
            )
        }
        // Face: brows, eyes, nose, mouth, blush.
        val eyeY = pose.headCenter.y + pose.headRadius * 0.02
        val eyeDx = pose.headRadius * 0.38
        for (sign in listOf(-1.0, 1.0)) {
            val browY = eyeY - pose.headRadius * (0.34 + pose.browRaise * 0.12)
            val tilt =
                if (expression == Expression.THINKING && sign > 0) {
                    -pose.headRadius * 0.10
                } else {
                    0.0
                }
            b.line(
                Vec2(pose.headCenter.x + sign * eyeDx - pose.headRadius * 0.17, browY + tilt),
                Vec2(pose.headCenter.x + sign * eyeDx + pose.headRadius * 0.17, browY - tilt),
                Paint(Rgba.fromHex("#23202B"), strokeWidth = height * 0.013, filled = false),
            )
            val wink = expression == Expression.WINK && sign > 0
            val eyeOpen = if (wink) 0.08 else 1.0 - pose.blink
            b.add(
                DrawCommand.Ellipse(
                    Vec2(pose.headCenter.x + sign * eyeDx, eyeY),
                    pose.headRadius * 0.105,
                    max(0.8, pose.headRadius * 0.145 * eyeOpen),
                    0.0,
                    Paint(Rgba.fromHex("#1B1B24")),
                ),
            )
            if (eyeOpen > 0.4) {
                b.circle(
                    Vec2(
                        pose.headCenter.x + sign * eyeDx + pose.headRadius * 0.04,
                        eyeY - pose.headRadius * 0.05,
                    ),
                    pose.headRadius * 0.035,
                    Paint(Rgba.WHITE),
                )
            }
            b.add(
                DrawCommand.Ellipse(
                    Vec2(
                        pose.headCenter.x + sign * pose.headRadius * 0.62,
                        pose.headCenter.y + pose.headRadius * 0.34,
                    ),
                    pose.headRadius * 0.17,
                    pose.headRadius * 0.10,
                    0.0,
                    Paint(Rgba.fromHex("#FF9E9E").scaleAlpha(0.45)),
                ),
            )
        }
        // Freckles.
        val freckleRng = Rng(31L)
        repeat(9) {
            val fx = pose.headCenter.x + (freckleRng.nextDouble() - 0.5) * pose.headRadius * 1.15
            val fy = pose.headCenter.y + pose.headRadius * (0.20 + freckleRng.nextDouble() * 0.18)
            b.circle(Vec2(fx, fy), 1.15, Paint(Rgba.fromHex("#C97B4A").scaleAlpha(0.65)))
        }
        // Mouth by expression + talk.
        val mouthCenter = pose.headCenter + Vec2(0.0, pose.headRadius * 0.42)
        when {
            pose.mouthOpen > 0.12 -> {
                b.add(
                    DrawCommand.Ellipse(
                        mouthCenter,
                        pose.headRadius * 0.20,
                        pose.headRadius * (0.06 + pose.mouthOpen * 0.20),
                        0.0,
                        Paint(Rgba.fromHex("#7A2E2E")),
                    ),
                )
            }
            expression == Expression.HAPPY ||
                expression == Expression.EXCITED ||
                expression == Expression.WINK -> {
                val smile =
                    (0..20).map { i ->
                        val a = PI * 0.18 + i / 20.0 * PI * 0.64
                        mouthCenter + Vec2(cos(a), sin(a)) * pose.headRadius * 0.34 -
                            Vec2(0.0, pose.headRadius * 0.16)
                    }
                b.polyline(
                    smile,
                    Paint(Rgba.fromHex("#7A2E2E"), strokeWidth = height * 0.014, filled = false),
                )
            }
            expression == Expression.THINKING -> {
                b.line(
                    mouthCenter + Vec2(-pose.headRadius * 0.16, pose.headRadius * 0.05),
                    mouthCenter + Vec2(pose.headRadius * 0.18, -pose.headRadius * 0.03),
                    Paint(Rgba.fromHex("#7A2E2E"), strokeWidth = height * 0.013, filled = false),
                )
            }
            else -> {
                val smile =
                    (0..16).map { i ->
                        val a = PI * 0.28 + i / 16.0 * PI * 0.44
                        mouthCenter + Vec2(cos(a), sin(a)) * pose.headRadius * 0.28 -
                            Vec2(0.0, pose.headRadius * 0.13)
                    }
                b.polyline(
                    smile,
                    Paint(Rgba.fromHex("#7A2E2E"), strokeWidth = height * 0.013, filled = false),
                )
            }
        }
        return b.build(t, "presenter")
    }
}

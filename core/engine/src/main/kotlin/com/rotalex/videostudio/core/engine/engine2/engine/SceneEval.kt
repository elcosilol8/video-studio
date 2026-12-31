package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.clock.Easing
import com.rotalex.videostudio.core.engine.engine2.clock.Easings
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.SeededRng

/**
 * Seek(t) scene evaluation model: a scene is a pure function of frame
 * index. Layers have in/out ranges, keyframed properties and seeded
 * particle systems whose state at frame f is computed directly (no
 * simulation from frame 0), so any frame renders independently — the
 * property canonical chunking and CAS reuse rely on.
 */

data class Keyframe(
    val frame: Long,
    val value: Double,
    val easingToNext: Easing = Easings.LINEAR,
)

class PropertyTrack(
    private val keyframes: List<Keyframe>,
    private val defaultValue: Double,
) {
    init {
        require(keyframes.zipWithNext().all { (a, b) -> b.frame > a.frame })
    }

    fun valueAt(frame: Long): Double {
        if (keyframes.isEmpty()) return defaultValue
        if (frame <= keyframes.first().frame) return keyframes.first().value
        if (frame >= keyframes.last().frame) return keyframes.last().value
        val segment = keyframes.zipWithNext().first { (a, b) -> frame in a.frame..b.frame }
        val (a, b) = segment
        val t = (frame - a.frame).toDouble() / (b.frame - a.frame)
        val eased = a.easingToNext.apply(t)
        return a.value + (b.value - a.value) * eased
    }

    fun isAnimated(): Boolean = keyframes.size > 1

    fun keyframeCount(): Int = keyframes.size
}

data class LayerSpec(
    val id: String,
    val range: FrameRange,
    val opacity: PropertyTrack,
    val translateX: PropertyTrack,
    val translateY: PropertyTrack,
    val scale: PropertyTrack,
    val rotationDegrees: PropertyTrack,
) {
    fun isVisibleAt(frame: Long): Boolean = frame in range && opacity.valueAt(frame) > 0.0

    data class State(
        val opacity: Double,
        val translateX: Double,
        val translateY: Double,
        val scale: Double,
        val rotationDegrees: Double,
    )

    fun stateAt(frame: Long): State =
        State(
            opacity = opacity.valueAt(frame).coerceIn(0.0, 1.0),
            translateX = translateX.valueAt(frame),
            translateY = translateY.valueAt(frame),
            scale = scale.valueAt(frame),
            rotationDegrees = rotationDegrees.valueAt(frame),
        )

    companion object {
        fun static(
            id: String,
            range: FrameRange,
        ): LayerSpec =
            LayerSpec(
                id = id,
                range = range,
                opacity = PropertyTrack(listOf(Keyframe(range.start, 1.0)), 1.0),
                translateX = PropertyTrack(emptyList(), 0.0),
                translateY = PropertyTrack(emptyList(), 0.0),
                scale = PropertyTrack(emptyList(), 1.0),
                rotationDegrees = PropertyTrack(emptyList(), 0.0),
            )

        fun fadeInOut(
            id: String,
            range: FrameRange,
            fadeFrames: Long,
        ): LayerSpec {
            require(fadeFrames > 0 && fadeFrames * 2 < range.length)
            return static(id, range).copy(
                opacity =
                    PropertyTrack(
                        listOf(
                            Keyframe(range.start, 0.0, Easings.EASE_OUT_QUAD),
                            Keyframe(range.start + fadeFrames, 1.0),
                            Keyframe(range.endExclusive - fadeFrames, 1.0, Easings.EASE_IN_QUAD),
                            Keyframe(range.endExclusive - 1, 0.0),
                        ),
                        1.0,
                    ),
            )
        }
    }
}

data class SceneSpec(
    val id: String,
    val range: FrameRange,
    val layers: List<LayerSpec>,
) {
    fun visibleLayersAt(frame: Long): List<LayerSpec> = layers.filter { it.isVisibleAt(frame) }

    /** Frames where the visible layer set changes (cut points). */
    fun changePoints(): List<Long> {
        val points = sortedSetOf<Long>()
        for (layer in layers) {
            points += layer.range.start
            points += layer.range.endExclusive
        }
        return points.filter { it in range.start..range.endExclusive }
    }
}

/**
 * Seeded particle system evaluated in closed form: particle i has
 * pseudo-random birth parameters from (seed, i); its position at frame f
 * is ballistic motion from birth. No state, no accumulation, any frame
 * independent.
 */
class ParticleSystem(
    private val seed: Long,
    val count: Int,
    private val originX: Double,
    private val originY: Double,
    private val spread: Double,
    private val gravityPerFrame: Double,
    private val lifeFrames: Long,
    private val startFrame: Long,
) {
    init {
        require(count >= 0 && lifeFrames > 0)
    }

    data class Particle(
        val index: Int,
        val x: Double,
        val y: Double,
        val size: Double,
        val alpha: Double,
        val ageFrames: Long,
    )

    private data class Birth(
        val birthFrame: Long,
        val vx: Double,
        val vy: Double,
        val size: Double,
    )

    private fun birthOf(index: Int): Birth {
        val rng = SeededRng(seed).fork(index.toLong())
        val birthOffset = (rng.nextDouble() * lifeFrames).toLong()
        val angle = rng.nextDouble() * 2 * Math.PI
        val speed = spread * (0.3 + rng.nextDouble() * 0.7)
        return Birth(
            birthFrame = startFrame + birthOffset,
            vx = kotlin.math.cos(angle) * speed,
            vy = kotlin.math.sin(angle) * speed - spread * 0.5,
            size = 2.0 + rng.nextDouble() * 6.0,
        )
    }

    fun particleAt(
        index: Int,
        frame: Long,
    ): Particle? {
        require(index in 0 until count)
        val birth = birthOf(index)
        // Particles recycle every lifeFrames after their first birth.
        if (frame < birth.birthFrame) return null
        val age = (frame - birth.birthFrame) % lifeFrames
        val t = age.toDouble()
        val x = originX + birth.vx * t
        val y = originY + birth.vy * t + 0.5 * gravityPerFrame * t * t
        val lifeFraction = age.toDouble() / lifeFrames
        val alpha =
            when {
                lifeFraction < 0.1 -> lifeFraction / 0.1
                lifeFraction > 0.8 -> (1.0 - lifeFraction) / 0.2
                else -> 1.0
            }
        return Particle(index, x, y, birth.size, alpha.coerceIn(0.0, 1.0), age)
    }

    fun particlesAt(frame: Long): List<Particle> = (0 until count).mapNotNull { particleAt(it, frame) }
}

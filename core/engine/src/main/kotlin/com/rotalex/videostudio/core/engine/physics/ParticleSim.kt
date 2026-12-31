package com.rotalex.videostudio.core.engine.physics

import kotlin.math.max
import kotlin.math.min

/** One simulated particle. */
public data class Particle(
    var position: Vec2,
    var velocity: Vec2,
    var age: Double = 0.0,
    var lifetime: Double = Double.POSITIVE_INFINITY,
    var size: Double = 1.0,
    var seedValue: Double = 0.0,
) {
    /** True while age < lifetime. */
    public val alive: Boolean get() = age < lifetime

    /** Normalized age in [0, 1]; 0 for immortal particles. */
    public val lifeFraction: Double
        get() = if (lifetime.isInfinite()) 0.0 else (age / lifetime).coerceIn(0.0, 1.0)
}

/** Emission shape for a particle emitter. */
public sealed interface EmitterShape {
    /** Sample a spawn offset using [rng]. */
    public fun sample(rng: SeededRng): Vec2

    /** Single point. */
    public data object Point : EmitterShape {
        override fun sample(rng: SeededRng): Vec2 = Vec2.ZERO
    }

    /** Uniform disk. */
    public data class Disk(
        val radius: Double,
    ) : EmitterShape {
        override fun sample(rng: SeededRng): Vec2 = rng.nextInDisk(radius)
    }

    /** Ring outline. */
    public data class Ring(
        val radius: Double,
    ) : EmitterShape {
        override fun sample(rng: SeededRng): Vec2 = rng.nextUnitVec2() * radius
    }

    /** Axis-aligned box. */
    public data class Box(
        val halfExtents: Vec2,
    ) : EmitterShape {
        override fun sample(rng: SeededRng): Vec2 = rng.nextInBox(-halfExtents, halfExtents)
    }

    /** Line segment from -half to +half along [direction]. */
    public data class Line(
        val direction: Vec2,
        val halfLength: Double,
    ) : EmitterShape {
        override fun sample(rng: SeededRng): Vec2 = direction.normalized() * rng.nextDouble(-halfLength, halfLength)
    }
}

/** Particle emitter configuration. */
public data class Emitter(
    val position: Vec2,
    val shape: EmitterShape = EmitterShape.Point,
    val ratePerSecond: Double = 100.0,
    val initialVelocity: Vec2 = Vec2.ZERO,
    val velocitySpread: Double = 0.0,
    val speedJitter: Double = 0.0,
    val lifetimeSeconds: Double = 2.0,
    val lifetimeJitter: Double = 0.0,
    val size: Double = 1.0,
) {
    init {
        require(ratePerSecond >= 0.0) { "ratePerSecond must be >= 0" }
        require(lifetimeSeconds > 0.0) { "lifetimeSeconds must be positive" }
    }
}

/** Boundary behavior for particles leaving the bounds box. */
public enum class BoundsMode {
    NONE,
    BOUNCE,
    WRAP,
    KILL,
}

/** Integration scheme. */
public enum class Integrator {
    SEMI_IMPLICIT_EULER,
    RK2_MIDPOINT,
}

/** Simulation configuration. */
public data class ParticleSimConfig(
    val gravity: Vec2 = Vec2(0.0, 9.81),
    val drag: Double = 0.0,
    val integrator: Integrator = Integrator.SEMI_IMPLICIT_EULER,
    val boundsMin: Vec2? = null,
    val boundsMax: Vec2? = null,
    val boundsMode: BoundsMode = BoundsMode.NONE,
    val restitution: Double = 0.5,
    val maxParticles: Int = 100_000,
) {
    init {
        require(drag >= 0.0) { "drag must be >= 0" }
        require(restitution in 0.0..1.0) { "restitution must be in [0, 1]" }
        require(maxParticles > 0) { "maxParticles must be positive" }
    }
}

/**
 * Deterministic particle simulation with seeded emission. Given the same
 * seed, config, emitters and step sequence, every run produces identical
 * state (verified by [stateHash]), which is what GOP checkpoint seeking
 * relies on: restore the nearest checkpoint and re-simulate forward.
 */
public class ParticleSim(
    public val config: ParticleSimConfig = ParticleSimConfig(),
    seed: Long = 0L,
) {
    private val rng = SeededRng(seed)
    private val particles = ArrayList<Particle>()
    private val emitters = ArrayList<Emitter>()
    private val emissionAccumulators = ArrayList<Double>()
    private var field: Vec2Field? = null

    /** Simulation time in seconds. */
    public var timeSeconds: Double = 0.0
        private set

    /** Number of steps taken. */
    public var stepCount: Long = 0L
        private set

    /** Live particle count. */
    public val particleCount: Int get() = particles.size

    /** Total particles ever emitted. */
    public var totalEmitted: Long = 0L
        private set

    /** Adds an emitter; returns its index. */
    public fun addEmitter(emitter: Emitter): Int {
        emitters.add(emitter)
        emissionAccumulators.add(0.0)
        return emitters.size - 1
    }

    /** Sets the external force field (curl wind, vortex, ...). */
    public fun setField(field: Vec2Field?) {
        this.field = field
    }

    /** Directly adds a particle (bursts, tests). */
    public fun addParticle(particle: Particle) {
        if (particles.size < config.maxParticles) {
            particles.add(particle)
            totalEmitted++
        }
    }

    /** Emits [count] particles from emitter [index] immediately. */
    public fun burst(
        index: Int,
        count: Int,
    ) {
        require(index in emitters.indices) { "emitter index out of range" }
        repeat(count) { emitOne(emitters[index]) }
    }

    /** Live particles (view copy of references; treat as read-only). */
    public fun particlesSnapshot(): List<Particle> = particles.toList()

    /** Advances by [dt]. */
    public fun step(dt: Double) {
        require(dt > 0.0) { "dt must be positive" }
        emit(dt)
        integrate(dt)
        ageAndCull(dt)
        timeSeconds += dt
        stepCount++
    }

    /** Advances [steps] fixed steps of [dt]. */
    public fun stepMany(
        steps: Int,
        dt: Double,
    ) {
        repeat(steps) { step(dt) }
    }

    private fun emit(dt: Double) {
        for ((index, emitter) in emitters.withIndex()) {
            emissionAccumulators[index] += emitter.ratePerSecond * dt
            while (emissionAccumulators[index] >= 1.0) {
                emissionAccumulators[index] -= 1.0
                emitOne(emitter)
            }
        }
    }

    private fun emitOne(emitter: Emitter) {
        if (particles.size >= config.maxParticles) return
        val position = emitter.position + emitter.shape.sample(rng)
        var velocity = emitter.initialVelocity
        if (emitter.velocitySpread > 0.0) {
            velocity = velocity.rotated(rng.nextGaussian(0.0, emitter.velocitySpread))
        }
        if (emitter.speedJitter > 0.0) {
            velocity *= 1.0 + rng.nextGaussian(0.0, emitter.speedJitter)
        }
        val lifetime =
            emitter.lifetimeSeconds *
                (1.0 + rng.nextGaussian(0.0, emitter.lifetimeJitter))
        particles.add(
            Particle(
                position = position,
                velocity = velocity,
                lifetime = max(lifetime, 1e-6),
                size = emitter.size,
                seedValue = rng.nextDouble(),
            ),
        )
        totalEmitted++
    }

    private fun acceleration(
        particle: Particle,
        position: Vec2,
        time: Double,
    ): Vec2 {
        var result = config.gravity
        field?.let { result += it.sample(position, time) }
        if (config.drag > 0.0) {
            result -= particle.velocity * config.drag
        }
        return result
    }

    private fun integrate(dt: Double) {
        for (particle in particles) {
            when (config.integrator) {
                Integrator.SEMI_IMPLICIT_EULER -> {
                    particle.velocity += acceleration(particle, particle.position, timeSeconds) * dt
                    particle.position += particle.velocity * dt
                }
                Integrator.RK2_MIDPOINT -> {
                    val a1 = acceleration(particle, particle.position, timeSeconds)
                    val midVelocity = particle.velocity + a1 * (dt / 2.0)
                    val midPosition = particle.position + particle.velocity * (dt / 2.0)
                    val a2 = acceleration(particle, midPosition, timeSeconds + dt / 2.0)
                    particle.position += midVelocity * dt
                    particle.velocity += a2 * dt
                }
            }
            applyBounds(particle)
        }
    }

    private fun applyBounds(particle: Particle) {
        val minBound = config.boundsMin ?: return
        val maxBound = config.boundsMax ?: return
        when (config.boundsMode) {
            BoundsMode.NONE -> Unit
            BoundsMode.KILL -> {
                if (particle.position.x < minBound.x ||
                    particle.position.x > maxBound.x ||
                    particle.position.y < minBound.y ||
                    particle.position.y > maxBound.y
                ) {
                    particle.age = particle.lifetime
                }
            }
            BoundsMode.WRAP -> {
                val width = maxBound.x - minBound.x
                val height = maxBound.y - minBound.y
                var x = particle.position.x
                var y = particle.position.y
                if (x < minBound.x) x += width
                if (x > maxBound.x) x -= width
                if (y < minBound.y) y += height
                if (y > maxBound.y) y -= height
                particle.position = Vec2(x, y)
            }
            BoundsMode.BOUNCE -> {
                var x = particle.position.x
                var y = particle.position.y
                var vx = particle.velocity.x
                var vy = particle.velocity.y
                if (x < minBound.x) {
                    x = minBound.x + (minBound.x - x)
                    vx = -vx * config.restitution
                }
                if (x > maxBound.x) {
                    x = maxBound.x - (x - maxBound.x)
                    vx = -vx * config.restitution
                }
                if (y < minBound.y) {
                    y = minBound.y + (minBound.y - y)
                    vy = -vy * config.restitution
                }
                if (y > maxBound.y) {
                    y = maxBound.y - (y - maxBound.y)
                    vy = -vy * config.restitution
                }
                particle.position =
                    Vec2(
                        x.coerceIn(minBound.x, maxBound.x),
                        y.coerceIn(minBound.y, maxBound.y),
                    )
                particle.velocity = Vec2(vx, vy)
            }
        }
    }

    private fun ageAndCull(dt: Double) {
        val iterator = particles.iterator()
        while (iterator.hasNext()) {
            val particle = iterator.next()
            particle.age += dt
            if (!particle.alive) iterator.remove()
        }
    }

    /** FNV hash over particle state; equal iff states are identical. */
    public fun stateHash(): Long {
        var h = -3750763034362895579L

        fun mix(value: Long) {
            var bits = value
            repeat(8) {
                h = (h xor (bits and 0xFFL)) * 1099511628211L
                bits = bits ushr 8
            }
        }
        mix(stepCount)
        mix(particles.size.toLong())
        for (particle in particles) {
            mix(particle.position.x.toRawBits())
            mix(particle.position.y.toRawBits())
            mix(particle.velocity.x.toRawBits())
            mix(particle.velocity.y.toRawBits())
            mix(particle.age.toRawBits())
        }
        return h
    }

    /** Full snapshot including RNG state and emission accumulators. */
    public fun snapshot(): ParticleSimSnapshot =
        ParticleSimSnapshot(
            particles = particles.map { it.copy() },
            rngState = rng.snapshotState(),
            accumulators = emissionAccumulators.toList(),
            timeSeconds = timeSeconds,
            stepCount = stepCount,
            totalEmitted = totalEmitted,
        )

    /** Restores a snapshot exactly (deterministic continuation). */
    public fun restore(snapshot: ParticleSimSnapshot) {
        particles.clear()
        particles.addAll(snapshot.particles.map { it.copy() })
        rng.restoreState(snapshot.rngState)
        for (i in emissionAccumulators.indices) {
            emissionAccumulators[i] = snapshot.accumulators.getOrElse(i) { 0.0 }
        }
        timeSeconds = snapshot.timeSeconds
        stepCount = snapshot.stepCount
        totalEmitted = snapshot.totalEmitted
    }
}

/** Checkpointable particle simulation state. */
public data class ParticleSimSnapshot(
    val particles: List<Particle>,
    val rngState: LongArray,
    val accumulators: List<Double>,
    val timeSeconds: Double,
    val stepCount: Long,
    val totalEmitted: Long,
) {
    override fun equals(other: Any?): Boolean =
        other is ParticleSimSnapshot &&
            particles == other.particles &&
            rngState.contentEquals(other.rngState) &&
            accumulators == other.accumulators &&
            timeSeconds == other.timeSeconds &&
            stepCount == other.stepCount

    override fun hashCode(): Int = stepCount.hashCode()
}

/**
 * GOP-style checkpoint ring for scrubbing a deterministic simulation:
 * snapshots every [gopSize] frames, seek restores the nearest checkpoint
 * at or before the target and re-simulates the remainder (at most
 * gopSize - 1 steps). Memory is bounded by [maxCheckpoints] with oldest
 * eviction, like a video decoder's reference frame buffer.
 */
public class CheckpointRing(
    public val gopSize: Long = 30L,
    public val maxCheckpoints: Int = 16,
) {
    init {
        require(gopSize > 0L) { "gopSize must be positive" }
        require(maxCheckpoints >= 1) { "maxCheckpoints must be >= 1" }
    }

    private val checkpoints = sortedMapOf<Long, ParticleSimSnapshot>()

    /** Frames with stored checkpoints, ascending. */
    public fun checkpointFrames(): List<Long> = checkpoints.keys.toList()

    /** Number of stored checkpoints. */
    public val size: Int get() = checkpoints.size

    /** True when [frame] is a checkpoint frame boundary. */
    public fun isCheckpointFrame(frame: Long): Boolean = frame % gopSize == 0L

    /**
     * Stores [snapshot] for [frame] when it is a boundary (or forced).
     * Returns true when stored.
     */
    public fun maybeStore(
        frame: Long,
        snapshot: ParticleSimSnapshot,
        force: Boolean = false,
    ): Boolean {
        if (!force && !isCheckpointFrame(frame)) return false
        checkpoints[frame] = snapshot
        while (checkpoints.size > maxCheckpoints) {
            checkpoints.remove(checkpoints.keys.first())
        }
        return true
    }

    /** Nearest checkpoint at or before [frame], as frame to snapshot. */
    public fun nearestAtOrBefore(frame: Long): Pair<Long, ParticleSimSnapshot>? {
        val key = checkpoints.keys.lastOrNull { it <= frame } ?: return null
        return key to checkpoints.getValue(key)
    }

    /** Steps of re-simulation needed to reach [frame], or null if no checkpoint. */
    public fun resimSteps(frame: Long): Long? {
        val nearest = nearestAtOrBefore(frame) ?: return null
        return frame - nearest.first
    }

    /**
     * Seeks [sim] to [targetFrame] assuming it steps at fixed [dt] and
     * [currentFrame] is its present frame. Restores the nearest
     * checkpoint when that is closer than simulating from current, then
     * steps forward. Returns steps actually simulated.
     */
    public fun seek(
        sim: ParticleSim,
        currentFrame: Long,
        targetFrame: Long,
        dt: Double,
    ): Long {
        require(targetFrame >= 0L) { "targetFrame must be >= 0" }
        var fromFrame = currentFrame
        val nearest = nearestAtOrBefore(targetFrame)
        val costFromCurrent =
            if (targetFrame >= currentFrame) {
                targetFrame - currentFrame
            } else {
                Long.MAX_VALUE
            }
        if (nearest != null && targetFrame - nearest.first < costFromCurrent) {
            sim.restore(nearest.second)
            fromFrame = nearest.first
        } else if (targetFrame < currentFrame && nearest == null) {
            throw IllegalStateException(
                "cannot seek backwards to $targetFrame without a checkpoint",
            )
        }
        var simulated = 0L
        var frame = fromFrame
        while (frame < targetFrame) {
            sim.step(dt)
            frame++
            simulated++
            maybeStore(frame, sim.snapshot())
        }
        return simulated
    }

    /** Drops all checkpoints. */
    public fun clear() {
        checkpoints.clear()
    }

    /** Drops checkpoints after [frame] (timeline edited). */
    public fun invalidateAfter(frame: Long): Int {
        val stale = checkpoints.keys.filter { it > frame }
        for (key in stale) checkpoints.remove(key)
        return stale.size
    }
}

/** Easing helpers for particle size/alpha over life. */
public object LifeCurves {
    /** Linear fade in/out. */
    public fun fadeInOut(
        fraction: Double,
        fadeIn: Double = 0.1,
        fadeOut: Double = 0.3,
    ): Double {
        val t = fraction.coerceIn(0.0, 1.0)
        val inPart = if (fadeIn <= 0.0) 1.0 else min(t / fadeIn, 1.0)
        val outPart = if (fadeOut <= 0.0) 1.0 else min((1.0 - t) / fadeOut, 1.0)
        return min(inPart, outPart).coerceIn(0.0, 1.0)
    }

    /** Grow then shrink (sinusoidal). */
    public fun growShrink(fraction: Double): Double = kotlin.math.sin(fraction.coerceIn(0.0, 1.0) * kotlin.math.PI)

    /** Exponential decay. */
    public fun decay(
        fraction: Double,
        rate: Double = 3.0,
    ): Double = kotlin.math.exp(-rate * fraction.coerceIn(0.0, 1.0))
}

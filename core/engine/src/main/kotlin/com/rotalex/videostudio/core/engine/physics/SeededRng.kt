package com.rotalex.videostudio.core.engine.physics

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deterministic seeded RNG (xoshiro256** seeded via SplitMix64).
 * Same seed produces the same stream on every platform and run, which is
 * what makes particle simulations reproducible and checkpointable: the
 * full state is four longs and can be snapshotted/restored.
 */
public class SeededRng(
    seed: Long,
) {
    private val state = LongArray(4)

    init {
        var z = seed
        for (i in 0 until 4) {
            z += GOLDEN_GAMMA
            state[i] = splitMix64(z)
        }
        if (state.all { it == 0L }) state[0] = GOLDEN_GAMMA
    }

    private constructor(state: LongArray) : this(0L) {
        state.copyInto(this.state)
    }

    /** Next 64 random bits. */
    public fun nextLong(): Long {
        val result = rotateLeft(state[1] * 5, 7) * 9
        val t = state[1] shl 17
        state[2] = state[2] xor state[0]
        state[3] = state[3] xor state[1]
        state[1] = state[1] xor state[2]
        state[0] = state[0] xor state[3]
        state[2] = state[2] xor t
        state[3] = rotateLeft(state[3], 45)
        return result
    }

    /** Next 32 random bits. */
    public fun nextInt(): Int = (nextLong() ushr 32).toInt()

    /** Uniform int in [0, bound). */
    public fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive" }
        // Rejection sampling to avoid modulo bias.
        val limit = Int.MAX_VALUE - (Int.MAX_VALUE % bound)
        while (true) {
            val value = nextInt() ushr 1
            if (value < limit) return value % bound
        }
    }

    /** Uniform int in [from, until). */
    public fun nextInt(
        from: Int,
        until: Int,
    ): Int {
        require(until > from) { "until must be > from" }
        return from + nextInt(until - from)
    }

    /** Uniform double in [0, 1) with 53 bits of precision. */
    public fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()

    /** Uniform double in [from, until). */
    public fun nextDouble(
        from: Double,
        until: Double,
    ): Double {
        require(until > from) { "until must be > from" }
        return from + nextDouble() * (until - from)
    }

    /** Uniform float in [0, 1). */
    public fun nextFloat(): Float = nextDouble().toFloat()

    /** True with probability [p]. */
    public fun nextBoolean(p: Double = 0.5): Boolean {
        require(p in 0.0..1.0) { "p must be in [0, 1]" }
        return nextDouble() < p
    }

    /** Standard normal sample (Box-Muller, one value per call). */
    public fun nextGaussian(): Double {
        var u: Double
        do {
            u = nextDouble()
        } while (u <= 1e-12)
        val v = nextDouble()
        return sqrt(-2.0 * ln(u)) * cos(2.0 * PI * v)
    }

    /** Normal sample with [mean] and [stdDev]. */
    public fun nextGaussian(
        mean: Double,
        stdDev: Double,
    ): Double = mean + nextGaussian() * stdDev

    /** Random unit vector in 2D. */
    public fun nextUnitVec2(): Vec2 {
        val angle = nextDouble() * 2.0 * PI
        return Vec2(cos(angle), sin(angle))
    }

    /** Random point in the disk of [radius] (uniform by area). */
    public fun nextInDisk(radius: Double): Vec2 = nextUnitVec2() * (radius * sqrt(nextDouble()))

    /** Random point in the annulus [innerRadius, outerRadius]. */
    public fun nextInAnnulus(
        innerRadius: Double,
        outerRadius: Double,
    ): Vec2 {
        require(innerRadius >= 0.0 && outerRadius >= innerRadius) { "bad radii" }
        val t = nextDouble()
        val radius =
            sqrt(
                innerRadius * innerRadius +
                    t * (outerRadius * outerRadius - innerRadius * innerRadius),
            )
        return nextUnitVec2() * radius
    }

    /** Random point in the axis-aligned box. */
    public fun nextInBox(
        min: Vec2,
        max: Vec2,
    ): Vec2 =
        Vec2(
            nextDouble(min.x, max.x),
            nextDouble(min.y, max.y),
        )

    /** Picks a random element, or null when empty. */
    public fun <T> pick(items: List<T>): T? = if (items.isEmpty()) null else items[nextInt(items.size)]

    /** Fisher-Yates shuffle in place. */
    public fun <T> shuffle(items: MutableList<T>) {
        for (i in items.size - 1 downTo 1) {
            val j = nextInt(i + 1)
            val tmp = items[i]
            items[i] = items[j]
            items[j] = tmp
        }
    }

    /** Independent child stream derived from this one. */
    public fun fork(): SeededRng = SeededRng(nextLong())

    /** Full state snapshot for checkpoints. */
    public fun snapshotState(): LongArray = state.copyOf()

    /** Restores a snapshot taken by [snapshotState]. */
    public fun restoreState(snapshot: LongArray) {
        require(snapshot.size == 4) { "state must have 4 longs" }
        snapshot.copyInto(state)
    }

    public companion object {
        private const val GOLDEN_GAMMA: Long = -7046029254386353131L

        /** SplitMix64 finalizer; also a good integer hash. */
        public fun splitMix64(input: Long): Long {
            var z = input
            z = (z xor (z ushr 30)) * -4658895280553007687L
            z = (z xor (z ushr 27)) * -7723592293110705685L
            return z xor (z ushr 31)
        }

        /** Hashes two ints into a well-mixed long (spatial hashing). */
        public fun hash2(
            a: Int,
            b: Int,
        ): Long = splitMix64((a.toLong() shl 32) xor (b.toLong() and 0xFFFFFFFFL))

        /** Hashes three ints into a well-mixed long. */
        public fun hash3(
            a: Int,
            b: Int,
            c: Int,
        ): Long = splitMix64(hash2(a, b) xor c.toLong())

        /** Restores an RNG from a state snapshot. */
        public fun fromState(state: LongArray): SeededRng {
            require(state.size == 4) { "state must have 4 longs" }
            return SeededRng(state.copyOf())
        }

        private fun rotateLeft(
            value: Long,
            bits: Int,
        ): Long = (value shl bits) or (value ushr (64 - bits))
    }
}
